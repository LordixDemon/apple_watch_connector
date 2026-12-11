package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One worker owns timer RPCs, pair-scoped links, readback and uncertain-create recovery. */
final class AndroidTimerSync implements AutoCloseable {
    private static volatile AndroidTimerSync active;
    private final OperationalSessionAccess session;
    private final NativeTimerClient client;
    private final ClockAppProvider clock;
    private final ExecutorService worker =
            new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
    private final Runnable poll = () -> schedule(true);
    private volatile boolean closed, scheduled;
    private volatile long viewingUntil;
    private volatile Bundle cached = new Bundle();
    private TimerMirrorLedger ledger;
    private UUID boundEpoch;
    private volatile Snapshot latest;
    private volatile Map<Integer, UUID> alertLinks = Map.of();
    private boolean shortPaused;

    private record Snapshot(
            Map<Integer, AndroidTimerPreferences.Timer> phone,
            Map<UUID, NativeTimerIntentCodec.Timer> watch,
            long observed,
            UUID epoch) {}

    AndroidTimerSync(OperationalSessionAccess session, ClockAppProvider clock) {
        this.session = session;
        this.clock = clock;
        client = new NativeTimerClient(session);
        active = this;
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("watch-timers-v1", Context.MODE_PRIVATE);
    }

    static void enabled(Context c, boolean value) {
        prefs(c).edit().putBoolean("enabled", value).apply();
    }

    static Bundle status(Context c) {
        var instance = active;
        boolean enabled = prefs(c).getBoolean("enabled", false);
        Bundle result = instance == null ? new Bundle() : new Bundle(instance.cached);
        if (instance != null
                && !Objects.equals(result.getString("timerPair"), instance.session.pairing()))
            result = new Bundle();
        result.putBoolean("timersEnabled", enabled);
        if (!AospClockAppProvider.isInstalled(c))
            result.putString("phoneSupport", "CLOCK_APP_UNAVAILABLE");
        boolean connected = instance != null && instance.session.connected();
        result.putBoolean("timersConnected", connected);
        if (!connected) result.putString("status", "WAITING_FOR_WATCH");
        else if (!result.containsKey("status")) result.putString("status", "READING");
        return result;
    }

    static boolean hasNativeAlert(
            Context context, android.service.notification.StatusBarNotification notification) {
        var instance = active;
        if (instance == null
                || !instance.enabled()
                || !instance.session.connected()
                || notification.getId() != 2147483644
                || !instance.clock.ownsPackage(notification.getPackageName())) return false;
        var snapshot = instance.latest;
        if (snapshot == null
                || !snapshot.epoch.equals(instance.session.epoch())
                || !Objects.equals(
                        instance.cached.getString("timerPair"), instance.session.pairing()))
            return false;
        long age = SystemClock.elapsedRealtime() - snapshot.observed;
        if (age < 0 || age > 15000) return false;
        var expiring = new ArrayList<AndroidTimerPreferences.Timer>();
        for (var phone : snapshot.phone.values())
            if ((phone.state() == 1 || phone.state() == 3 || phone.state() == 5)
                    && phone.remaining() <= age + 1000) {
                UUID id = instance.alertLinks.get(phone.id());
                var watch = id == null ? null : snapshot.watch.get(id);
                if (watch == null
                        || !("expired".equals(watch.state())
                                || "firing".equals(watch.state())
                                || "running".equals(watch.state())
                                        && watch.remaining() - age / 1000.0 <= 1)) return false;
                expiring.add(phone);
            }
        if (expiring.isEmpty()) return false;
        try {
            String clockPackage = AospClockAppProvider.installedPackage(context);
            if (clockPackage == null) return false;
            var resources =
                    context.getPackageManager()
                            .getResourcesForApplication(clockPackage);
            String expected;
            if (expiring.size() == 1 && !expiring.get(0).label().isEmpty())
                expected = expiring.get(0).label();
            else {
                int resource =
                        resources.getIdentifier(
                                expiring.size() == 1 ? "timer_times_up" : "timer_multi_times_up",
                                "string",
                                clockPackage);
                if (resource == 0) return false;
                expected =
                        expiring.size() == 1
                                ? resources.getString(resource)
                                : resources.getString(resource, expiring.size());
            }
            return android.text.TextUtils.equals(
                    expected,
                    notification
                            .getNotification()
                            .extras
                            .getCharSequence(android.app.Notification.EXTRA_TITLE));
        } catch (Exception unavailable) {
            return false;
        }
    }

    // No periodic Watch reads while idle (previously every 5 s over the radio). Follow-ups run only
    // while
    // the owner views timers or a creation awaits confirmation, plus one read just before a running
    // phone
    // timer expires so the native-alert duplicate check sees a fresh snapshot. Failures back off.
    private final SyncCadence cadence = new SyncCadence(5_000, -1, 5_000, 5 * 60_000);
    private final Runnable expiry = () -> schedule(true);
    private volatile long lastAttempt;
    private boolean moreWork;
    static final long EXPIRY_LEAD_MS = 3_000;

    void viewing() {
        long now = SystemClock.elapsedRealtime();
        viewingUntil = now + SyncCadence.VIEWING_WINDOW_MS;
        schedule(now - lastAttempt >= 5_000 && cadence.eventAllowed(now, lastAttempt));
    }

    /** Reconnect, enable toggle or explicit refresh. */
    void refresh() {
        schedule(true);
    }

    /**
     * Phone-side Clock change hint (DeskClock notification, screen on): respects failure backoff.
     */
    void changed() {
        schedule(cadence.eventAllowed(SystemClock.elapsedRealtime(), lastAttempt));
    }

    private final AtomicBoolean sourceCheckQueued = new AtomicBoolean();
    private final Runnable sourceHint = this::checkPhoneTimers;

    void sourceChanged() {
        if (!closed && enabled() && !session.handler().hasCallbacks(sourceHint))
            session.handler().postDelayed(sourceHint, 500);
    }

    private void checkPhoneTimers() {
        UUID epoch = session.epoch();
        if (closed || epoch == null || !session.connected() || !enabled()
                || !sourceCheckQueued.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                sourceCheckQueued.set(false);
                if (closed || !epoch.equals(session.epoch()) || !enabled()
                        || !cadence.eventAllowed(SystemClock.elapsedRealtime(), lastAttempt)) return;
                try {
                    Snapshot before = latest;
                    if (before != null && epoch.equals(before.epoch)
                            && samePhoneTimers(before.phone, clock.readTimers(epoch))) return;
                } catch (Exception unavailable) {
                    // The regular sync cycle owns read retries and failure backoff.
                }
                if (closed || !epoch.equals(session.epoch()) || !enabled()) return;
                lastAttempt = SystemClock.elapsedRealtime();
                session.log("TIMER SYNC: phone timer preferences changed; checking Watch.");
                try {
                    cycle(null, null, 0, "");
                } finally {
                    session.handler().post(() -> schedule(false));
                }
            });
        } catch (RejectedExecutionException full) {
            sourceCheckQueued.set(false);
            sourceChanged();
        }
    }

    static boolean samePhoneTimers(Map<Integer, AndroidTimerPreferences.Timer> previous,
            List<AndroidTimerPreferences.Timer> current) {
        if (current.size() != previous.size()) return false;
        for (var timer : current) {
            var old = previous.get(timer.id());
            if (old == null || !old.revision().equals(timer.revision())) return false;
        }
        return true;
    }

    private synchronized void schedule(boolean run) {
        session.handler().removeCallbacks(poll);
        if (closed || !session.connected() || session.epoch() == null || scheduled) return;
        long now = SystemClock.elapsedRealtime();
        boolean viewing = now < viewingUntil;
        boolean pending = hasPending();
        if (!enabled() && !viewing && !pending) return;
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
                            cycle(null, null, 0, "");
                        } finally {
                            scheduled = false;
                            session.handler().post(() -> schedule(false));
                        }
                    });
        } catch (RejectedExecutionException full) {
            scheduled = false;
        }
    }

    /**
     * One-shot read shortly before the earliest running phone timer expires; replaces 5 s polling.
     */
    private void armExpiry(Snapshot snapshot) {
        session.handler().removeCallbacks(expiry);
        if (closed || snapshot == null || !snapshot.epoch.equals(session.epoch()) || !enabled())
            return;
        long delay =
                expiryDelay(
                        snapshot.phone.values(), SystemClock.elapsedRealtime() - snapshot.observed);
        if (delay >= 0) session.handler().postDelayed(expiry, delay);
    }

    static long expiryDelay(Collection<AndroidTimerPreferences.Timer> timers, long ageMs) {
        long earliest = Long.MAX_VALUE;
        for (var timer : timers)
            if (timer.state() == AndroidTimerPreferences.RUNNING && timer.remaining() > 0)
                earliest = Math.min(earliest, timer.remaining() - ageMs);
        // Already inside the lead window: the snapshot just taken is the fresh one; do not re-poll.
        if (earliest == Long.MAX_VALUE || earliest <= EXPIRY_LEAD_MS) return -1;
        return earliest - EXPIRY_LEAD_MS;
    }

    boolean action(
            String pair, UUID epoch, String action, String target, double seconds, String label) {
        if (closed
                || !session.connected()
                || !epoch.equals(session.epoch())
                || !pair.equals(session.pairing())) return false;
        UUID id = target == null ? null : UUID.fromString(target);
        if ("create".equals(action))
            new NativeTimerIntentCodec.Request(
                    NativeTimerIntentCodec.Action.CREATE, null, seconds, label);
        else if (!Set.of("pause", "resume", "stop").contains(action) || id == null)
            throw new IllegalArgumentException("Invalid timer action");
        viewingUntil = SystemClock.elapsedRealtime() + SyncCadence.VIEWING_WINDOW_MS;
        try {
            worker.execute(
                    () -> {
                        if (epoch == null
                                || !epoch.equals(session.epoch())
                                || !Objects.equals(pair, session.pairing())) return;
                        lastAttempt = SystemClock.elapsedRealtime();
                        try {
                            cycle(action, id, seconds, label);
                        } finally {
                            session.handler().post(() -> schedule(false));
                        }
                    });
        } catch (RejectedExecutionException full) {
            return false;
        }
        return true;
    }

    private void context(UUID pair, UUID epoch) throws IOException {
        if (closed
                || session.stopping()
                || !session.connected()
                || !pair.toString().equals(session.pairing())
                || !epoch.equals(session.epoch())) throw new IOException("Timer context changed");
    }

    private boolean hasPending() {
        String pair = session.pairing();
        if (pair == null) return false;
        var stored = prefs(session.context());
        return stored.getBoolean(pair + ".manual", false)
                || clock.available() && stored.getBoolean(pair + ".pending", false);
    }

    private void load(UUID pair) throws IOException {
        if (ledger != null && ledger.pair.equals(pair)) return;
        latest = null;
        String encoded = prefs(session.context()).getString(pair + ".ledger", null);
        if (encoded == null) ledger = new TimerMirrorLedger(pair);
        else {
            byte[] bytes = null;
            try {
                bytes = Base64.decode(encoded, Base64.NO_WRAP);
                ledger = TimerMirrorLedger.decode(pair, bytes);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Timer ledger unavailable");
            } finally {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    private void save() throws IOException {
        byte[] bytes = ledger.encode();
        try {
            if (!prefs(session.context())
                    .edit()
                    .putString(
                            ledger.pair + ".ledger", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .putBoolean(ledger.pair + ".pending", ledger.pending != null)
                    .putBoolean(
                            ledger.pair + ".manual",
                            ledger.pending != null && ledger.pending.manual())
                    .commit()) throw new IOException("Timer checkpoint unavailable");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private boolean enabled() {
        return clock.available() && prefs(session.context()).getBoolean("enabled", false);
    }

    private Snapshot read() throws Exception {
        var watches = client.read();
        long observed = SystemClock.elapsedRealtime();
        var phone = new LinkedHashMap<Integer, AndroidTimerPreferences.Timer>();
        if (clock.available() && (enabled() || ledger.pending != null && !ledger.pending.manual()))
            for (var timer : clock.readTimers(boundEpoch)) phone.put(timer.id(), timer);
        var watch = new LinkedHashMap<UUID, NativeTimerIntentCodec.Timer>();
        for (var timer : watches) watch.put(timer.identifier(), timer);
        latest = new Snapshot(phone, watch, observed, boundEpoch);
        return latest;
    }

    private void cycle(String action, UUID target, double seconds, String label) {
        UUID pair = null, epoch = session.epoch();
        String state = "RETRY_NEEDED";
        moreWork = false;
        try {
            if (session.pairing() == null || epoch == null)
                throw new IOException("Timer connection unavailable");
            pair = UUID.fromString(session.pairing());
            context(pair, epoch);
            client.bind(pair, epoch);
            load(pair);
            boundEpoch = epoch;
            display("READING");
            shortPaused = false;
            Snapshot snapshot = read();
            context(pair, epoch);
            if (action != null) {
                display("UPDATING");
                if ("create".equals(action)) {
                    if (ledger.pending != null)
                        throw new IOException("Timer creation still pending");
                    long millis = (long) Math.ceil(seconds * 1000);
                    ledger.pending =
                            new TimerMirrorLedger.Pending(
                                    new AndroidTimerPreferences.Timer(
                                            -1, 1, millis, millis, millis, label, "0".repeat(64)),
                                    null,
                                    "");
                    save();
                } else {
                    if (!snapshot.watch.containsKey(target))
                        throw new IOException("Timer no longer present");
                    var type =
                            switch (action) {
                                case "pause" -> NativeTimerIntentCodec.Action.PAUSE;
                                case "resume" -> NativeTimerIntentCodec.Action.RESUME;
                                case "stop" -> NativeTimerIntentCodec.Action.DELETE;
                                default -> throw new IllegalArgumentException();
                            };
                    client.call(new NativeTimerIntentCodec.Request(type, target, 0, null));
                    snapshot = read();
                    context(pair, epoch);
                    var changed = snapshot.watch.get(target);
                    if (type == NativeTimerIntentCodec.Action.DELETE
                            ? changed != null
                            : changed == null
                                    || !changed.state()
                                            .equals(
                                                    type == NativeTimerIntentCodec.Action.PAUSE
                                                            ? "paused"
                                                            : "running"))
                        throw new IOException("Timer state not confirmed");
                }
            }
            for (int step = 0; step < 4; step++) {
                context(pair, epoch);
                if (ledger.pending != null && (ledger.pending.manual() || clock.available())) {
                    snapshot = finishCreation(snapshot);
                    context(pair, epoch);
                    if (ledger.pending != null) {
                        state = "CONFIRMING";
                        cadence.success();
                        return;
                    }
                } else if (enabled()) {
                    Snapshot next = synchronize(snapshot);
                    if (next == null) {
                        state = shortPaused ? "SHORT_PAUSED" : "SYNCED";
                        cadence.success();
                        return;
                    }
                    snapshot = next;
                } else {
                    state = "READY";
                    cadence.success();
                    return;
                }
            }
            moreWork = true;
            cadence.success();
            state = "SYNCING";
        } catch (Exception incomplete) {
            lastAttempt = SystemClock.elapsedRealtime();
            cadence.failure();
            if (incomplete instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!session.connected() || epoch == null || !epoch.equals(session.epoch()))
                state = "WAITING_FOR_WATCH";
            else if (ledger != null
                    && ledger.pending != null
                    && ledger.pending.phase == TimerMirrorLedger.Phase.SENT) state = "CONFIRMING";
            session.log(
                    "TIMER SYNC: incomplete; errorClass="
                            + incomplete.getClass().getSimpleName()
                            + "; timer details logged=false.");
        } finally {
            if (pair != null
                    && pair.toString().equals(session.pairing())
                    && epoch != null
                    && epoch.equals(session.epoch())) {
                display(state);
                armExpiry(latest);
            }
        }
    }

    private Snapshot synchronize(Snapshot s) throws Exception {
        for (var entry : new ArrayList<>(ledger.links.entrySet())) {
            var link = entry.getValue();
            var p = s.phone.get(entry.getKey());
            var w = s.watch.get(link.watch().identifier());
            var decision = TimerMirrorDecision.decide(link.phone(), link.watch(), p, w);
            if (decision == TimerMirrorDecision.Change.NONE) {
                if (p != null
                        && w != null
                        && (!p.revision().equals(link.phone().revision())
                                || !w.state().equals(link.watch().state()))) {
                    ledger.links.put(p.id(), new TimerMirrorLedger.Link(p, w));
                    save();
                }
                continue;
            }
            display("UPDATING");
            if (decision == TimerMirrorDecision.Change.REPLACE_WATCH
                    || decision == TimerMirrorDecision.Change.REPLACE_PHONE) {
                ledger.pending =
                        new TimerMirrorLedger.Pending(
                                decision == TimerMirrorDecision.Change.REPLACE_WATCH ? p : null,
                                decision == TimerMirrorDecision.Change.REPLACE_PHONE ? w : null,
                                decision == TimerMirrorDecision.Change.REPLACE_WATCH
                                        ? link.watch().identifier().toString()
                                        : Integer.toString(link.phone().id()));
                save();
                return finishCreation(s);
            }
            if (decision == TimerMirrorDecision.Change.UNLINK) {
                ledger.links.remove(entry.getKey());
                save();
                return s;
            }
            boolean watchAction =
                    Set.of(
                                    TimerMirrorDecision.Change.DELETE_WATCH,
                                    TimerMirrorDecision.Change.PAUSE_WATCH,
                                    TimerMirrorDecision.Change.RESUME_WATCH)
                            .contains(decision);
            if (watchAction) {
                var type =
                        switch (decision) {
                            case DELETE_WATCH -> NativeTimerIntentCodec.Action.DELETE;
                            case PAUSE_WATCH -> NativeTimerIntentCodec.Action.PAUSE;
                            case RESUME_WATCH -> NativeTimerIntentCodec.Action.RESUME;
                            default -> throw new IllegalArgumentException();
                        };
                client.call(
                        new NativeTimerIntentCodec.Request(
                                type, link.watch().identifier(), 0, null));
            } else {
                var type =
                        switch (decision) {
                            case RESET_PHONE -> AndroidTimerControlCodec.Action.RESET;
                            case PAUSE_PHONE -> AndroidTimerControlCodec.Action.PAUSE;
                            case START_PHONE -> AndroidTimerControlCodec.Action.START;
                            default -> throw new IllegalArgumentException();
                        };
                clock.controlTimer(
                        boundEpoch,
                        new AndroidTimerControlCodec.Request(type, link.phone().id(), 0, null));
            }
            var after = read();
            var ap = after.phone.get(link.phone().id());
            var aw = after.watch.get(link.watch().identifier());
            boolean confirmed =
                    switch (decision) {
                        case DELETE_WATCH -> aw == null;
                        case RESET_PHONE ->
                                ap == null || ap.state() == AndroidTimerPreferences.RESET;
                        case PAUSE_WATCH -> aw != null && "paused".equals(aw.state());
                        case RESUME_WATCH -> aw != null && "running".equals(aw.state());
                        case PAUSE_PHONE ->
                                ap != null && ap.state() == AndroidTimerPreferences.PAUSED;
                        case START_PHONE ->
                                ap != null && ap.state() == AndroidTimerPreferences.RUNNING;
                        default -> false;
                    };
            if (!confirmed) throw new IOException("Shared timer change unconfirmed");
            if (decision == TimerMirrorDecision.Change.DELETE_WATCH
                    || decision == TimerMirrorDecision.Change.RESET_PHONE)
                ledger.links.remove(link.phone().id());
            else if (ap != null && aw != null)
                ledger.links.put(ap.id(), new TimerMirrorLedger.Link(ap, aw));
            save();
            return after;
        }
        if (ledger.links.size() >= 100) throw new IOException("Timer link limit reached");
        for (var p : s.phone.values())
            if (p.active()
                    && !ledger.links.containsKey(p.id())
                    && !(p.state() == 2 && p.remaining() < 5000)) {
                ledger.pending = new TimerMirrorLedger.Pending(p, null, "");
                save();
                return finishCreation(s);
            }
        Set<UUID> linked = new HashSet<>();
        for (var link : ledger.links.values()) linked.add(link.watch().identifier());
        shortPaused =
                s.phone.values().stream()
                                .anyMatch(
                                        p ->
                                                p.active()
                                                        && p.state() == 2
                                                        && p.remaining() < 5000
                                                        && !ledger.links.containsKey(p.id()))
                        || s.watch.values().stream()
                                .anyMatch(
                                        w ->
                                                TimerMirrorDecision.active(w)
                                                        && "paused".equals(w.state())
                                                        && w.remaining() < 5
                                                        && !linked.contains(w.identifier()));
        for (var w : s.watch.values())
            if (TimerMirrorDecision.active(w)
                    && !linked.contains(w.identifier())
                    && !("paused".equals(w.state()) && w.remaining() < 5)) {
                ledger.pending = new TimerMirrorLedger.Pending(null, w, "");
                save();
                return finishCreation(s);
            }
        return null;
    }

    private Snapshot finishCreation(Snapshot s) throws Exception {
        var pending = ledger.pending;
        display("UPDATING");
        if (pending.phase == TimerMirrorLedger.Phase.DELETE_OLD) {
            if (pending.toWatch) {
                UUID id = UUID.fromString(pending.oldTarget);
                if (s.watch.containsKey(id)) {
                    client.call(
                            new NativeTimerIntentCodec.Request(
                                    NativeTimerIntentCodec.Action.DELETE, id, 0, null));
                    s = read();
                    if (s.watch.containsKey(id))
                        throw new IOException("Old timer removal unconfirmed");
                }
                ledger.links.remove(pending.phone.id());
            } else {
                int id = Integer.parseInt(pending.oldTarget);
                var timer = s.phone.get(id);
                if (timer != null && timer.state() != AndroidTimerPreferences.RESET) {
                    clock.controlTimer(
                            boundEpoch,
                            new AndroidTimerControlCodec.Request(
                                    AndroidTimerControlCodec.Action.RESET, id, 0, null));
                    s = read();
                    timer = s.phone.get(id);
                    if (timer != null && timer.state() != 4)
                        throw new IOException("Old Clock reset unconfirmed");
                }
                ledger.links.remove(id);
            }
            pending.phase = TimerMirrorLedger.Phase.PREPARED;
            save();
        }
        var sourcePhone =
                pending.toWatch
                        ? (pending.manual() ? pending.phone : s.phone.get(pending.phone.id()))
                        : null;
        var sourceWatch = pending.toWatch ? null : s.watch.get(pending.watch.identifier());
        boolean sourceGone =
                pending.toWatch
                        ? sourcePhone == null || sourcePhone.state() == 4
                        : sourceWatch == null || "stopped".equals(sourceWatch.state());
        if (pending.phase == TimerMirrorLedger.Phase.PREPARED) {
            if (sourceGone
                    || !pending.manual() && !enabled()
                    || (pending.toWatch
                            ? !sourcePhone.active()
                            : !TimerMirrorDecision.active(sourceWatch))) {
                ledger.pending = null;
                save();
                return s;
            }
            pending = new TimerMirrorLedger.Pending(sourcePhone, sourceWatch, "");
            ledger.pending = pending;
            List<String> beforeIds = new ArrayList<>();
            if (pending.toWatch) {
                for (UUID id : s.watch.keySet()) beforeIds.add(id.toString());
            } else {
                for (var p : s.phone.values()) {
                    if (p.state() != 4) beforeIds.add(Integer.toString(p.id()));
                }
            }
            pending.before = beforeIds;
            pending.phase = TimerMirrorLedger.Phase.SENT;
            save();
            try {
                if (pending.toWatch) {
                    var result =
                            client.call(
                                    new NativeTimerIntentCodec.Request(
                                            NativeTimerIntentCodec.Action.CREATE,
                                            null,
                                            pending.seconds(),
                                            pending.label()));
                    if (result.isPresent()) {
                        pending.rejected = !result.get().success();
                        if (result.get().success()
                                && result.get().changed().size() == 1
                                && !pending.before.contains(
                                        result.get().changed().get(0).toString()))
                            pending.candidate = result.get().changed().get(0).toString();
                    }
                } else
                    clock.controlTimer(
                            boundEpoch,
                            new AndroidTimerControlCodec.Request(
                                    AndroidTimerControlCodec.Action.CREATE,
                                    -1,
                                    (int) Math.ceil(pending.seconds()),
                                    pending.label()));
            } catch (NativeTimerClient.NotSent | ClockAppProvider.NotSent rejected) {
                ledger.pending = null;
                save();
                throw rejected;
            }
            save();
            s = read();
        }
        if (pending.candidate.isEmpty()) {
            List<String> candidates = new ArrayList<>();
            if (pending.toWatch) {
                for (var w : s.watch.values())
                    if (!pending.before.contains(w.identifier().toString())
                            && w.label().equals(pending.label())
                            && Math.abs(w.duration() - pending.seconds()) < 2)
                        candidates.add(w.identifier().toString());
            } else
                for (var p : s.phone.values())
                    if (p.state() != 4
                            && !pending.before.contains(Integer.toString(p.id()))
                            && p.label().equals(pending.label())
                            && Math.abs(p.length() / 1000.0 - pending.seconds()) < 2)
                        candidates.add(Integer.toString(p.id()));
            if (candidates.size() != 1) {
                if (candidates.isEmpty() && pending.rejected) {
                    ledger.pending = null;
                    save();
                }
                return s;
            }
            pending.candidate = candidates.get(0);
            save();
        }
        sourcePhone =
                pending.toWatch
                        ? (pending.manual() ? pending.phone : s.phone.get(pending.phone.id()))
                        : null;
        sourceWatch = pending.toWatch ? null : s.watch.get(pending.watch.identifier());
        sourceGone =
                pending.toWatch
                        ? sourcePhone == null || sourcePhone.state() == 4
                        : sourceWatch == null || "stopped".equals(sourceWatch.state());
        if (sourceGone) {
            if (pending.toWatch) {
                UUID id = UUID.fromString(pending.candidate);
                if (s.watch.containsKey(id)) {
                    client.call(
                            new NativeTimerIntentCodec.Request(
                                    NativeTimerIntentCodec.Action.DELETE, id, 0, null));
                    s = read();
                    if (s.watch.containsKey(id)) return s;
                }
            } else {
                int id = Integer.parseInt(pending.candidate);
                var p = s.phone.get(id);
                if (p != null && p.state() != 4) {
                    clock.controlTimer(
                            boundEpoch,
                            new AndroidTimerControlCodec.Request(
                                    AndroidTimerControlCodec.Action.RESET, id, 0, null));
                    s = read();
                    p = s.phone.get(id);
                    if (p != null && p.state() != 4) return s;
                }
            }
            ledger.pending = null;
            save();
            return s;
        }
        if (pending.toWatch) {
            UUID id = UUID.fromString(pending.candidate);
            var w = s.watch.get(id);
            if (w == null) return s;
            if (sourcePhone.state() == 2 && !"paused".equals(w.state())) {
                client.call(
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.PAUSE, id, 0, null));
                s = read();
                w = s.watch.get(id);
                if (w == null || !"paused".equals(w.state())) return s;
            }
            if (!pending.manual())
                ledger.links.put(sourcePhone.id(), new TimerMirrorLedger.Link(pending.phone, w));
        } else {
            int id = Integer.parseInt(pending.candidate);
            var p = s.phone.get(id);
            if (p == null) return s;
            if ("paused".equals(sourceWatch.state()) && p.state() != 2) {
                clock.controlTimer(
                        boundEpoch,
                        new AndroidTimerControlCodec.Request(
                                AndroidTimerControlCodec.Action.PAUSE, id, 0, null));
                s = read();
                p = s.phone.get(id);
                if (p == null || p.state() != 2) return s;
            }
            ledger.links.put(id, new TimerMirrorLedger.Link(p, pending.watch));
        }
        ledger.pending = null;
        save();
        session.log("TIMER SYNC: creation confirmed on " + (pending.toWatch ? "Watch" : "phone"));
        return s;
    }

    private void display(String state) {
        Bundle result = new Bundle();
        result.putString("status", state);
        if (latest != null && ledger != null) {
            result.putString("timerPair", ledger.pair.toString());
            var links = new HashMap<Integer, UUID>();
            for (var link : ledger.links.values())
                links.put(link.phone().id(), link.watch().identifier());
            alertLinks = Map.copyOf(links);
            var timers = new ArrayList<Bundle>();
            Set<UUID> linked = new HashSet<>();
            for (var link : ledger.links.values()) linked.add(link.watch().identifier());
            for (var timer : latest.watch.values()) {
                Bundle value = new Bundle();
                value.putString("timerId", timer.identifier().toString());
                value.putString("label", timer.label());
                value.putString("state", timer.state());
                double remaining =
                        timer.remaining()
                                - ("running".equals(timer.state())
                                        ? (SystemClock.elapsedRealtime() - latest.observed) / 1000.0
                                        : 0);
                value.putLong("remainingMillis", Math.max(0, (long) (remaining * 1000)));
                value.putLong("durationMillis", (long) (timer.duration() * 1000));
                value.putBoolean("shared", enabled() && linked.contains(timer.identifier()));
                timers.add(value);
            }
            result.putParcelableArrayList("timers", timers);
            result.putInt("sharedTimerCount", ledger.links.size());
            result.putLong("timersObservedAt", System.currentTimeMillis());
        }
        cached = result;
    }

    void disconnected() {
        session.handler().removeCallbacks(sourceHint);
        session.handler().removeCallbacks(poll);
        session.handler().removeCallbacks(expiry);
    }

    @Override
    public void close() {
        closed = true;
        session.handler().removeCallbacks(sourceHint);
        session.handler().removeCallbacks(poll);
        session.handler().removeCallbacks(expiry);
        worker.shutdownNow();
        if (active == this) active = null;
    }
}
