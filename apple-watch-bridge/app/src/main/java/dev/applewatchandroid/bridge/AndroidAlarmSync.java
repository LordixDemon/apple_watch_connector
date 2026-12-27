package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** Opt-in two-way native alarms. One worker owns state reads, checkpoints and exact-ID writes. */
final class AndroidAlarmSync implements AutoCloseable {
    interface WatchAlarmClient {
        void bind(String pair, UUID epoch);
        void current() throws IOException;
        NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request request) throws Exception;
    }

    private record DirectAction(String action, String targetId, AlarmValue desired) { }
    private record MatchedWatchAction(
            WatchAlarmChangeHint.Action action, AlarmMirrorLedger.Link link, String dedupKey) { }

    static final long WATCH_ACTION_WINDOW_MS = 90_000L;
    private static final long MAX_SNOOZE_HORIZON_MS = 30 * 60_000L;
    private static final int MAX_PENDING_WATCH_ACTIONS = 32;
    private static final int MAX_RELAYED_WATCH_ACTIONS = 128;

    private static volatile AndroidAlarmSync active;
    private final OperationalSessionAccess session;
    private final WatchAlarmClient client;
    private final ClockAppProvider clock;
    private final java.util.function.LongSupplier wallClock;
    private final ExecutorService worker =
            new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
    private final Runnable poll = () -> schedule(true);
    private final Object watchActionLock = new Object();
    private final Map<String, WatchAlarmChangeHint.Action> watchActions = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> relayedWatchActions = new LinkedHashMap<>();
    private volatile boolean closed, scheduled;
    private boolean moreWork;
    private volatile long viewingUntil;
    private volatile Bundle cached = new Bundle();
    private AlarmMirrorLedger ledger;
    private UUID boundEpoch;

    private record Snapshot(
            Map<Long, AndroidAlarmCodec.Alarm> phone,
            Map<String, NativeAlarmIntentCodec.Alarm> watch) {}

    AndroidAlarmSync(OperationalSessionAccess session, ClockAppProvider clock) {
        this(session, clock, new NativeAlarmClient(session), System::currentTimeMillis);
    }

    AndroidAlarmSync(OperationalSessionAccess session, ClockAppProvider clock, WatchAlarmClient client) {
        this(session, clock, client, System::currentTimeMillis);
    }

    AndroidAlarmSync(
            OperationalSessionAccess session,
            ClockAppProvider clock,
            WatchAlarmClient client,
            java.util.function.LongSupplier wallClock) {
        this.session = session;
        this.clock = clock;
        this.client = client;
        this.wallClock = wallClock;
        active = this;
    }

    private static android.content.SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("watch-alarms-v1", Context.MODE_PRIVATE);
    }

    static void enabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("enabled", enabled).apply();
    }

    private boolean enabled() {
        return clock.available() && prefs(session.context()).getBoolean("enabled", false);
    }

    static Bundle status(Context context) {
        var instance = active;
        Bundle result = instance == null ? new Bundle() : new Bundle(instance.cached);
        if (instance != null
                && !Objects.equals(result.getString("alarmPair"), instance.session.pairing()))
            result = new Bundle();
        result.putBoolean("alarmsEnabled", prefs(context).getBoolean("enabled", false));
        boolean connected = instance != null && instance.session.connected();
        result.putBoolean("alarmsConnected", connected);
        if (!AospClockAppProvider.isInstalled(context))
            result.putString("phoneSupport", "CLOCK_APP_UNAVAILABLE");
        if (!connected) result.putString("status", "WAITING_FOR_WATCH");
        else if (!result.containsKey("status")) result.putString("status", "READING");
        return result;
    }

    // Event-driven like iOS: no follow-up reads while idle; 10 s only while the owner views alarms
    // or a
    // creation awaits confirmation; failures back off exponentially up to 30 minutes.
    private final SyncCadence cadence = new SyncCadence(10_000, -1, 10_000, 30 * 60_000);
    private volatile long lastAttempt;

    /**
     * Owner is looking at alarms: keep them fresh for the viewing window without re-reading on
     * every status call.
     */
    void viewing() {
        long now = SystemClock.elapsedRealtime();
        viewingUntil = now + SyncCadence.VIEWING_WINDOW_MS;
        schedule(now - lastAttempt >= 10_000 && cadence.eventAllowed(now, lastAttempt));
    }

    /** Reconnect, enable toggle or explicit refresh. */
    void refresh() {
        schedule(true);
    }

    /**
     * Phone-side change hint (next-alarm broadcast, Clock notification, screen on): respects
     * failure backoff.
     */
    void changed() {
        schedule(cadence.eventAllowed(SystemClock.elapsedRealtime(), lastAttempt));
    }

    private synchronized void schedule(boolean run) {
        session.handler().removeCallbacks(poll);
        long now = SystemClock.elapsedRealtime();
        boolean viewing = now <= viewingUntil, pending = hasPending();
        if (closed
                || !session.connected()
                || session.epoch() == null
                || !enabled() && !viewing && !pending) return;
        if (scheduled) return;
        if (!run) {
            long delay = cadence.delay(viewing, false, pending || moreWork);
            if (delay >= 0)
                session.handler().postDelayed(poll, Math.max(0, lastAttempt + delay - now));
            return;
        }
        scheduled = true;
        lastAttempt = now;
        try {
            worker.execute(
                    () -> {
                        try {
                            cycle(null);
                        } finally {
                            scheduled = false;
                            session.handler().post(() -> schedule(false));
                        }
                    });
        } catch (RejectedExecutionException full) {
            scheduled = false;
        }
    }

    /** Direct Watch-side alarm control without requiring root or AOSP Clock. */
    boolean action(
            String pair,
            UUID epoch,
            String action,
            String alarmId,
            int hour,
            int minute,
            int days,
            boolean enabled,
            String label) {
        if (closed
                || pair == null
                || epoch == null
                || !session.connected()
                || !epoch.equals(session.epoch())
                || !pair.equals(session.pairing())) {
            return false;
        }
        if (action == null || !Set.of("create", "enable", "disable", "update", "delete").contains(action)) {
            throw new IllegalArgumentException("Invalid alarm action");
        }
        String validatedId = null;
        AlarmValue desired = null;
        if (!"create".equals(action)) {
            validatedId = NativeAlarmIntentCodec.identifier(alarmId);
        }
        if ("create".equals(action) || "update".equals(action)) {
            desired = new AlarmValue(hour, minute, days, enabled, label == null ? "" : label);
        }
        DirectAction direct = new DirectAction(action, validatedId, desired);
        viewingUntil = SystemClock.elapsedRealtime() + SyncCadence.VIEWING_WINDOW_MS;
        try {
            worker.execute(() -> {
                if (closed
                        || !epoch.equals(session.epoch())
                        || !Objects.equals(pair, session.pairing())) {
                    return;
                }
                lastAttempt = SystemClock.elapsedRealtime();
                try {
                    cycle(direct);
                } finally {
                    session.handler().post(() -> schedule(false));
                }
            });
        } catch (RejectedExecutionException full) {
            return false;
        }
        return true;
    }

    private boolean hasPending() {
        var stored = prefs(session.context());
        String pair = session.pairing();
        return clock.available()
                && pair != null
                && stored.getBoolean(pair + ".pending", stored.getBoolean("pending", false))
                && !"ALARM_CLOCK_UNSUPPORTED".equals(cached.getString("status"));
    }

    private void load(UUID pair) throws IOException {
        if (ledger != null && ledger.pair.equals(pair)) return;
        String encoded = prefs(session.context()).getString(pair + ".ledger", null);
        if (encoded == null) {
            ledger = new AlarmMirrorLedger(pair);
            return;
        }
        byte[] bytes = null;
        try {
            bytes = Base64.getDecoder().decode(encoded);
            ledger = AlarmMirrorLedger.decode(pair, bytes);
        } catch (RuntimeException invalid) {
            throw new IOException("Alarm checkpoint unavailable");
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private void save() throws IOException {
        byte[] bytes = ledger.encode();
        try {
            if (!prefs(session.context())
                    .edit()
                    .putString(
                            ledger.pair + ".ledger",
                            Base64.getEncoder().encodeToString(bytes))
                    .putBoolean(ledger.pair + ".pending", ledger.pending != null)
                    .remove("pending")
                    .commit()) throw new IOException("Alarm checkpoint unavailable");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private boolean pendingOnPhone() {
        return clock.available() && ledger.pending != null;
    }

    private Snapshot read() throws Exception {
        var response =
                client.watch(
                        new NativeAlarmIntentCodec.Request(
                                NativeAlarmIntentCodec.Action.SEARCH, null, null));
        if (!response.success()) throw new IOException("Watch alarms unavailable");
        var phone = new LinkedHashMap<Long, AndroidAlarmCodec.Alarm>();
        var watch = new LinkedHashMap<String, NativeAlarmIntentCodec.Alarm>();
        for (var alarm : response.alarms()) watch.put(alarm.id(), alarm);
        if (enabled() || pendingOnPhone())
            for (var alarm :
                    clock.alarms(
                                    boundEpoch,
                                    new AndroidAlarmCodec.Request(
                                            AndroidAlarmCodec.Action.READ, -1, null, null))
                            .alarms()) phone.put(alarm.id(), alarm);
        return new Snapshot(phone, watch);
    }

    /**
     * Queues a Watch-originated snooze or dismiss action for immediate relay to the phone Clock app
     * on the serial worker without waiting for a Watch alarm search.
     */
    void deliverWatchAlarmAction(WatchAlarmChangeHint.Action action) {
        if (closed || action == null) return;
        String queueKey = action.alarmId().toUpperCase(Locale.ROOT);
        synchronized (watchActionLock) {
            if (!watchActions.containsKey(queueKey) && watchActions.size() >= MAX_PENDING_WATCH_ACTIONS) {
                var oldest = watchActions.entrySet().iterator();
                if (oldest.hasNext()) {
                    oldest.next();
                    oldest.remove();
                }
            }
            watchActions.put(queueKey, action);
        }
        try {
            worker.execute(this::relayWatchActions);
        } catch (RejectedExecutionException full) {
            // Pending action stays queued and will be drained on the next worker cycle.
        }
    }

    private static String watchActionDedupKey(WatchAlarmChangeHint.Action action) {
        return action.kind().name()
                + ":"
                + action.alarmId().toUpperCase(Locale.ROOT)
                + ":"
                + action.atMs();
    }

    private void pruneRelayedWatchActionsLocked(long now) {
        var it = relayedWatchActions.entrySet().iterator();
        while (it.hasNext()) {
            long recordedAt = it.next().getValue();
            if (now - recordedAt > WATCH_ACTION_WINDOW_MS || recordedAt > now + WATCH_ACTION_WINDOW_MS) {
                it.remove();
            }
        }
    }

    private void recordRelayedWatchAction(String key, long now) {
        synchronized (watchActionLock) {
            pruneRelayedWatchActionsLocked(now);
            if (!relayedWatchActions.containsKey(key)
                    && relayedWatchActions.size() >= MAX_RELAYED_WATCH_ACTIONS) {
                var oldest = relayedWatchActions.entrySet().iterator();
                if (oldest.hasNext()) {
                    oldest.next();
                    oldest.remove();
                }
            }
            relayedWatchActions.put(key, now);
        }
    }

    private void relayWatchActions() {
        if (closed) return;
        List<WatchAlarmChangeHint.Action> pending;
        synchronized (watchActionLock) {
            if (watchActions.isEmpty()) return;
            pending = new ArrayList<>(watchActions.values());
            watchActions.clear();
        }
        long now = wallClock.getAsLong();
        List<WatchAlarmChangeHint.Action> due = new ArrayList<>(pending.size());
        synchronized (watchActionLock) {
            pruneRelayedWatchActionsLocked(now);
            for (WatchAlarmChangeHint.Action action : pending) {
                boolean fresh =
                        action.kind() == WatchAlarmChangeHint.ActionKind.DISMISSED
                                ? Math.abs(now - action.atMs()) <= WATCH_ACTION_WINDOW_MS
                                : action.atMs() > now && action.atMs() - now <= MAX_SNOOZE_HORIZON_MS;
                if (!fresh) continue;
                if (relayedWatchActions.containsKey(watchActionDedupKey(action))) continue;
                due.add(action);
            }
        }
        if (due.isEmpty()) return;
        String pairText = session.pairing();
        UUID epoch = session.epoch();
        if (!enabled() || !session.connected() || pairText == null || epoch == null) {
            for (WatchAlarmChangeHint.Action action : due) {
                session.log(
                        "ALARM WATCH "
                                + action.kind().name()
                                + " skipped; reason=SYNC_OFF; alarm details logged=false.");
            }
            return;
        }
        try {
            load(UUID.fromString(pairText));
        } catch (Exception failed) {
            session.log(
                    "ALARM WATCH relay unavailable; errorClass="
                            + failed.getClass().getSimpleName()
                            + "; alarm details logged=false.");
            return;
        }
        List<MatchedWatchAction> matched = new ArrayList<>(due.size());
        for (WatchAlarmChangeHint.Action action : due) {
            String key = watchActionDedupKey(action);
            AlarmMirrorLedger.Link link = null;
            for (AlarmMirrorLedger.Link candidate : ledger.links.values()) {
                if (action.matchesWatchIdentifier(candidate.watch())) {
                    link = candidate;
                    break;
                }
            }
            if (link == null) {
                recordRelayedWatchAction(key, now);
                session.log(
                        "ALARM WATCH "
                                + action.kind().name()
                                + " skipped; reason=NOT_MIRRORED; alarm details logged=false.");
            } else {
                matched.add(new MatchedWatchAction(action, link, key));
            }
        }
        if (matched.isEmpty()) return;
        Map<Long, AndroidAlarmCodec.Alarm> phone = new HashMap<>();
        try {
            for (AndroidAlarmCodec.Alarm alarm :
                    clock.alarms(
                                    epoch,
                                    new AndroidAlarmCodec.Request(
                                            AndroidAlarmCodec.Action.READ, -1, null, null))
                            .alarms()) {
                phone.put(alarm.id(), alarm);
            }
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            for (MatchedWatchAction item : matched) {
                session.log(
                        "ALARM WATCH "
                                + item.action().kind().name()
                                + " not relayed; errorClass="
                                + failed.getClass().getSimpleName()
                                + "; alarm details logged=false.");
            }
            return;
        }
        if (closed || !session.connected() || !epoch.equals(session.epoch())) return;
        for (MatchedWatchAction item : matched) {
            WatchAlarmChangeHint.Action action = item.action();
            AndroidAlarmCodec.Alarm alarm = phone.get(item.link().phone());
            boolean stateReady =
                    action.kind() == WatchAlarmChangeHint.ActionKind.SNOOZED
                            ? alarm != null && alarm.ringing()
                            : alarm != null && alarm.firing();
            if (!stateReady) {
                session.log(
                        "ALARM WATCH "
                                + action.kind().name()
                                + " skipped; reason="
                                + (action.kind() == WatchAlarmChangeHint.ActionKind.SNOOZED
                                        ? "PHONE_NOT_RINGING"
                                        : "PHONE_NOT_FIRING")
                                + "; alarm details logged=false.");
                continue;
            }
            try {
                boolean relayed = clock.watchAlarmAction(action.kind(), alarm.value());
                if (relayed) {
                    recordRelayedWatchAction(item.dedupKey(), now);
                    session.log(
                            "ALARM WATCH "
                                    + action.kind().name()
                                    + " relayed to phone; alarm details logged=false.");
                } else {
                    session.log(
                            "ALARM WATCH "
                                    + action.kind().name()
                                    + " not relayed; reason=PROVIDER_DECLINED; alarm details logged=false.");
                }
            } catch (Exception failed) {
                if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
                session.log(
                        "ALARM WATCH "
                                + action.kind().name()
                                + " not relayed; errorClass="
                                + failed.getClass().getSimpleName()
                                + "; alarm details logged=false.");
            }
        }
    }

    private void cycle(DirectAction direct) {
        relayWatchActions();
        UUID pair = null, epoch = session.epoch();
        String status = "RETRY_NEEDED";
        moreWork = false;
        try {
            pair = UUID.fromString(session.pairing());
            client.bind(pair.toString(), epoch);
            client.current();
            load(pair);
            boundEpoch = epoch;
            if ((enabled() || pendingOnPhone()) && !clock.supportsAlarms()) {
                display("ALARM_CLOCK_UNSUPPORTED", null);
                return;
            }
            display("READING", null);
            Snapshot state = read();
            client.current();
            if (direct != null) {
                if (ledger.pending != null) {
                    throw new IOException("Alarm creation still pending");
                }
                display("UPDATING", state);
                switch (direct.action()) {
                    case "create" -> {
                        var response = client.watch(new NativeAlarmIntentCodec.Request(
                                NativeAlarmIntentCodec.Action.CREATE, null, direct.desired()));
                        if (!response.success()) throw new IOException("Watch alarm creation rejected");
                        if (!direct.desired().enabled()) {
                            if (response.changed().size() != 1) {
                                throw new IOException("Created watch alarm identifier unavailable");
                            }
                            watch(NativeAlarmIntentCodec.Action.DISABLE, response.changed().get(0), null);
                        }
                    }
                    case "enable" -> {
                        var original = state.watch.get(direct.targetId());
                        if (original == null) throw new IOException("Watch alarm no longer present");
                        watch(NativeAlarmIntentCodec.Action.ENABLE, original.id(), null);
                    }
                    case "disable" -> {
                        var original = state.watch.get(direct.targetId());
                        if (original == null) throw new IOException("Watch alarm no longer present");
                        watch(NativeAlarmIntentCodec.Action.DISABLE, original.id(), null);
                    }
                    case "update" -> {
                        var original = state.watch.get(direct.targetId());
                        if (original == null) throw new IOException("Watch alarm no longer present");
                        configure(original, direct.desired());
                    }
                    case "delete" -> {
                        var original = state.watch.get(direct.targetId());
                        if (original == null) throw new IOException("Watch alarm no longer present");
                        if (original.firing()) throw new IOException("Alarm occurrence in progress");
                        watch(NativeAlarmIntentCodec.Action.DELETE, original.id(), null);
                    }
                    default -> throw new IllegalArgumentException("Invalid alarm action");
                }
                state = read();
                client.current();
            }
            for (int step = 0; step < 4; step++) {
                if (closed) throw new IOException("Alarm synchronization stopped");
                client.current();
                if (pendingOnPhone()) {
                    state = finishCreation(state);
                    if (ledger.pending != null) {
                        status = "CONFIRMING";
                        cadence.success();
                        display(status, state);
                        return;
                    }
                } else if (enabled()) {
                    Snapshot changed = synchronize(state);
                    if (changed == null) {
                        status = "SYNCED";
                        cadence.success();
                        display(status, state);
                        return;
                    }
                    state = changed;
                } else {
                    status = "READY";
                    cadence.success();
                    display(status, state);
                    return;
                }
            }
            moreWork = true;
            cadence.success();
            status = "SYNCING";
            display(status, state);
        } catch (Exception unavailable) {
            lastAttempt = SystemClock.elapsedRealtime();
            cadence.failure();
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!session.connected() || epoch == null || !epoch.equals(session.epoch()))
                status = "WAITING_FOR_WATCH";
            else if (ledger != null && ledger.pending != null && ledger.pending.sent)
                status = "CONFIRMING";
            session.log(
                    "ALARM SYNC: incomplete; errorClass="
                            + unavailable.getClass().getSimpleName()
                            + "; failures="
                            + cadence.failures()
                            + "; alarm details logged=false.");
            if (pair != null && pair.toString().equals(session.pairing())) display(status, null);
        }
    }

    private Snapshot synchronize(Snapshot state) throws Exception {
        for (var link : new ArrayList<>(ledger.links.values())) {
            var p = state.phone.get(link.phone());
            var w = state.watch.get(link.watch());
            if (p != null && p.firing() || w != null && w.firing()) continue;
            var change =
                    AlarmMirrorLedger.decide(
                            link.previous(),
                            p == null ? null : p.value(),
                            w == null ? null : w.value());
            if (change == AlarmMirrorLedger.Change.NONE) {
                if (p != null && !p.value().equals(link.previous())) {
                    ledger.links.put(p.id(), new AlarmMirrorLedger.Link(p.id(), w.id(), p.value()));
                    save();
                }
                continue;
            }
            display("UPDATING", state);
            switch (change) {
                case UNLINK -> {
                    ledger.links.remove(link.phone());
                    save();
                    return state;
                }
                case DELETE_PHONE ->
                        clock.alarms(
                                boundEpoch,
                                new AndroidAlarmCodec.Request(
                                        AndroidAlarmCodec.Action.DELETE,
                                        p.id(),
                                        null,
                                        p.revision()));
                case DELETE_WATCH -> watch(NativeAlarmIntentCodec.Action.DELETE, w.id(), null);
                case UPDATE_PHONE ->
                        clock.alarms(
                                boundEpoch,
                                new AndroidAlarmCodec.Request(
                                        AndroidAlarmCodec.Action.UPDATE,
                                        p.id(),
                                        w.value(),
                                        p.revision()));
                case UPDATE_WATCH -> configure(w, p.value());
                default -> throw new IOException("Unknown alarm change");
            }
            var after = read();
            var ap = after.phone.get(link.phone());
            var aw = after.watch.get(link.watch());
            if (change == AlarmMirrorLedger.Change.DELETE_PHONE
                    || change == AlarmMirrorLedger.Change.DELETE_WATCH) {
                if (change == AlarmMirrorLedger.Change.DELETE_PHONE ? ap != null : aw != null)
                    throw new IOException("Alarm deletion unconfirmed");
                ledger.links.remove(link.phone());
            } else {
                AlarmValue expected =
                        change == AlarmMirrorLedger.Change.UPDATE_PHONE ? w.value() : p.value();
                if (change == AlarmMirrorLedger.Change.UPDATE_PHONE
                        ? ap == null || !ap.value().equals(expected)
                        : aw == null || !aw.value().equals(expected))
                    throw new IOException("Alarm change unconfirmed");
                ledger.links.put(
                        link.phone(),
                        new AlarmMirrorLedger.Link(link.phone(), link.watch(), expected));
            }
            save();
            return after;
        }
        if (ledger.links.size() >= 100) throw new IOException("Shared alarm limit reached");
        for (var p : state.phone.values())
            if (!p.firing() && !ledger.links.containsKey(p.id())) {
                prepare(true, Long.toString(p.id()), new ArrayList<>(state.watch.keySet()));
                return finishCreation(state);
            }
        Set<String> linked = new HashSet<>();
        for (var link : ledger.links.values()) linked.add(link.watch());
        for (var w : state.watch.values())
            if (!w.firing() && !linked.contains(w.id())) {
                List<String> phoneIds = new ArrayList<>(state.phone.size());
                for (Long phoneId : state.phone.keySet()) phoneIds.add(String.valueOf(phoneId));
                prepare(false, w.id(), phoneIds);
                return finishCreation(state);
            }
        return null;
    }

    private void prepare(boolean toWatch, String source, List<String> before) throws IOException {
        ledger.pending =
                new AlarmMirrorLedger.Pending(
                        toWatch, source, "Bridge alarm " + UUID.randomUUID(), before);
        save();
    }

    private Snapshot finishCreation(Snapshot state) throws Exception {
        var pending = ledger.pending;
        display("UPDATING", state);
        AlarmValue source =
                pending.toWatch
                        ? state.phone.containsKey(Long.parseLong(pending.source))
                                ? state.phone.get(Long.parseLong(pending.source)).value()
                                : null
                        : state.watch.containsKey(pending.source)
                                ? state.watch.get(pending.source).value()
                                : null;
        if (!pending.sent) {
            if (source == null || !enabled()) {
                ledger.pending = null;
                save();
                return state;
            }
            pending.sent = true;
            save();
            try {
                if (pending.toWatch) {
                    // Creation has no disabled flag. Stage far ahead, disable, then set the real
                    // schedule.
                    Calendar future = Calendar.getInstance();
                    future.add(Calendar.HOUR_OF_DAY, 12);
                    var response =
                            client.watch(
                                    new NativeAlarmIntentCodec.Request(
                                            NativeAlarmIntentCodec.Action.CREATE,
                                            null,
                                            new AlarmValue(
                                                    future.get(Calendar.HOUR_OF_DAY),
                                                    future.get(Calendar.MINUTE),
                                                    0,
                                                    true,
                                                    pending.tag)));
                    if (response.success()
                            && response.changed().size() == 1
                            && pending.before.stream()
                                    .noneMatch(
                                            id -> id.equalsIgnoreCase(response.changed().get(0)))) {
                        pending.candidate = response.changed().get(0);
                        save();
                        watch(NativeAlarmIntentCodec.Action.DISABLE, pending.candidate, null);
                    }
                } else
                    clock.alarms(
                            boundEpoch,
                            new AndroidAlarmCodec.Request(
                                    AndroidAlarmCodec.Action.CREATE,
                                    -1,
                                    new AlarmValue(
                                            source.hour(),
                                            source.minute(),
                                            source.days(),
                                            false,
                                            pending.tag),
                                    null));
            } catch (NativeAlarmClient.NotSent | ClockAppProvider.NotSent rejected) {
                ledger.pending = null;
                save();
                throw rejected;
            }
            state = read();
        }
        if (pending.candidate.isEmpty()) {
            var matches = new ArrayList<String>();
            if (pending.toWatch) {
                for (var w : state.watch.values())
                    if (!pending.before.contains(w.id()) && w.value().label().equals(pending.tag))
                        matches.add(w.id());
            } else
                for (var p : state.phone.values())
                    if (!pending.before.contains(Long.toString(p.id()))
                            && p.value().label().equals(pending.tag))
                        matches.add(Long.toString(p.id()));
            if (matches.size() != 1) return state;
            pending.candidate = matches.get(0);
            save();
        }
        if (source == null || !enabled()) {
            if (pending.toWatch) {
                var w = state.watch.get(pending.candidate);
                if (w != null) {
                    if (w.firing()) return state;
                    watch(NativeAlarmIntentCodec.Action.DELETE, w.id(), null);
                }
            } else {
                var p = state.phone.get(Long.parseLong(pending.candidate));
                if (p != null) {
                    if (p.firing()) return state;
                    clock.alarms(
                            boundEpoch,
                            new AndroidAlarmCodec.Request(
                                    AndroidAlarmCodec.Action.DELETE, p.id(), null, p.revision()));
                }
            }
            var after = read();
            if (pending.toWatch
                    ? after.watch.containsKey(pending.candidate)
                    : after.phone.containsKey(Long.parseLong(pending.candidate)))
                throw new IOException("Pending alarm cleanup unconfirmed");
            ledger.pending = null;
            save();
            return after;
        }
        String watchId = pending.toWatch ? pending.candidate : pending.source;
        long phoneId = Long.parseLong(pending.toWatch ? pending.source : pending.candidate);
        if (pending.toWatch) {
            var w = state.watch.get(watchId);
            if (w == null || w.firing()) return state;
            configure(w, source);
        } else {
            var p = state.phone.get(phoneId);
            if (p == null || p.firing()) return state;
            clock.alarms(
                    boundEpoch,
                    new AndroidAlarmCodec.Request(
                            AndroidAlarmCodec.Action.UPDATE, p.id(), source, p.revision()));
        }
        var after = read();
        var p = after.phone.get(phoneId);
        var w = after.watch.get(watchId);
        if (p == null || w == null || !p.value().equals(source) || !w.value().equals(source))
            throw new IOException("Alarm creation unconfirmed");
        ledger.links.put(phoneId, new AlarmMirrorLedger.Link(phoneId, watchId, source));
        ledger.pending = null;
        save();
        return after;
    }

    private void watch(NativeAlarmIntentCodec.Action action, String id, AlarmValue value)
            throws Exception {
        if (!client.watch(new NativeAlarmIntentCodec.Request(action, id, value)).success())
            throw new IOException("Watch alarm change rejected");
    }

    private void configure(NativeAlarmIntentCodec.Alarm original, AlarmValue desired)
            throws Exception {
        if (original.firing()) throw new IOException("Alarm occurrence in progress");
        var old = original.value();
        boolean time =
                old.hour() != desired.hour()
                        || old.minute() != desired.minute()
                        || old.days() != desired.days();
        if (old.enabled() && (time || !desired.enabled()))
            watch(NativeAlarmIntentCodec.Action.DISABLE, original.id(), null);
        if (time) watch(NativeAlarmIntentCodec.Action.TIME, original.id(), desired);
        if (!old.label().equals(desired.label()))
            watch(NativeAlarmIntentCodec.Action.LABEL, original.id(), desired);
        if (desired.enabled() && (!old.enabled() || time))
            watch(NativeAlarmIntentCodec.Action.ENABLE, original.id(), null);
    }

    private void display(String status, Snapshot snapshot) {
        if (closed) return;
        String pair = session.pairing();
        var result =
                Objects.equals(pair, cached.getString("alarmPair"))
                        ? new Bundle(cached)
                        : new Bundle();
        result.putString("alarmPair", pair);
        result.putString("status", status);
        if (snapshot != null) {
            result.putLong("alarmsObservedAt", System.currentTimeMillis());
            var rows = new ArrayList<Bundle>();
            for (var w : snapshot.watch.values()) {
                var row = new Bundle();
                row.putString("id", w.id());
                row.putString("label", w.value().label());
                row.putInt("hour", w.value().hour());
                row.putInt("minute", w.value().minute());
                row.putInt("days", w.value().days());
                row.putBoolean("enabled", w.value().enabled());
                rows.add(row);
            }
            result.putParcelableArrayList("alarms", rows);
            result.putInt("linkedAlarms", ledger.links.size());
        }
        cached = result;
    }

    void disconnected() {
        session.handler().removeCallbacks(poll);
        synchronized (watchActionLock) {
            watchActions.clear();
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        session.handler().removeCallbacks(poll);
        synchronized (watchActionLock) {
            watchActions.clear();
        }
        worker.shutdownNow();
        if (active == this) active = null;
        cached = new Bundle();
    }
}
