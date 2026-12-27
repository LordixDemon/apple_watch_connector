package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.BufferedWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.mockito.Mockito;

public final class AndroidAlarmSyncWatchActionTest {
    private static final String REV_1 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String ALARM_UUID = "00000000-0000-4000-8000-0000000000A1";
    private static final String WATCH_ID = "x-apple-clock:alarm?id=" + ALARM_UUID;

    private record RecordedAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue value) {}

    private static OperationalSessionAccess fakeSession(
            Context context, Handler handler, AtomicBoolean connected) {
        return new OperationalSessionAccess() {
            @Override public Context context() { return context; }
            @Override public Handler handler() { return handler; }
            @Override public Executor commands() { return Runnable::run; }
            @Override public boolean stopping() { return false; }
            @Override public boolean connected() { return connected.get(); }
            @Override public UUID epoch() { return connected.get() ? EPOCH : null; }
            @Override public String pairing() { return PAIR.toString(); }
            @Override public BufferedWriter input() { return null; }
            @Override public BridgeIdentityStore identities() { return null; }
            @Override public void log(String line) { }
        };
    }

    private static InMemorySharedPreferences seedLedger(AlarmValue value, long phoneId, String watchId) {
        InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        prefs.edit().putBoolean("enabled", true).commit();
        AlarmMirrorLedger ledger = new AlarmMirrorLedger(PAIR);
        ledger.links.put(phoneId, new AlarmMirrorLedger.Link(phoneId, watchId, value));
        // Uses java.util.Base64 (pure JVM, never android.util.Base64).
        prefs.edit()
                .putString(PAIR + ".ledger", Base64.getEncoder().encodeToString(ledger.encode()))
                .commit();
        return prefs;
    }

    private static void drainWorker(AndroidAlarmSync sync) throws Exception {
        // Queue a benign watch action barrier? Even simpler: reflect worker or wait via a small probe
        // executed on the serial worker.
        var field = AndroidAlarmSync.class.getDeclaredField("worker");
        field.setAccessible(true);
        Executor worker = (Executor) field.get(sync);
        CountDownLatch barrier = new CountDownLatch(1);
        worker.execute(barrier::countDown);
        assertTrue("Worker did not drain in time", barrier.await(3, TimeUnit.SECONDS));
    }

    @Test
    public void watchSnoozedFiresOnlyOnRingingState5AndNotOnSnoozedState4() throws Exception {
        AlarmValue value = new AlarmValue(7, 30, 0x1F, true, "Work");
        InMemorySharedPreferences prefs = seedLedger(value, 42L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);

        AtomicReference<AndroidAlarmCodec.Alarm> phoneAlarm = new AtomicReference<>(
                new AndroidAlarmCodec.Alarm(42L, value, REV_1, true, false)); // state 4 = snoozed (firing, NOT ringing)
        List<RecordedAction> relayed = new ArrayList<>();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) {
                return new AndroidAlarmCodec.Reply(true, List.of(phoneAlarm.get()));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                relayed.add(new RecordedAction(kind, v));
                return true;
            }
        };
        AndroidAlarmSync.WatchAlarmClient watchClient = mock(AndroidAlarmSync.WatchAlarmClient.class);

        try (var sync = new AndroidAlarmSync(fakeSession(context, handler, connected), clock, watchClient, wallNow::get)) {
            var snooze = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.SNOOZED,
                    ALARM_UUID,
                    wallNow.get() + 9 * 60_000L);

            // State 4 (firing=true, ringing=false): MUST NOT relay SNOOZED!
            sync.deliverWatchAlarmAction(snooze);
            drainWorker(sync);
            assertTrue("SNOOZED must not fire when phone alarm is already snoozed (state=4)", relayed.isEmpty());

            // Transition to State 5 (firing=true, ringing=true): MUST relay SNOOZED (dedup was NOT poisoned!).
            phoneAlarm.set(new AndroidAlarmCodec.Alarm(42L, value, REV_1, true, true));
            sync.deliverWatchAlarmAction(snooze);
            drainWorker(sync);
            assertEquals(1, relayed.size());
            assertEquals(WatchAlarmChangeHint.ActionKind.SNOOZED, relayed.get(0).kind());
            assertEquals(value, relayed.get(0).value());
        }
    }

    @Test
    public void watchDismissedFiresOnFiringStates4Through6AndNotWhenIdle() throws Exception {
        AlarmValue value = new AlarmValue(6, 45, 0, true, "Morning");
        InMemorySharedPreferences prefs = seedLedger(value, 7L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);

        AtomicReference<AndroidAlarmCodec.Alarm> phoneAlarm = new AtomicReference<>(
                new AndroidAlarmCodec.Alarm(7L, value, REV_1, false, false)); // idle
        List<RecordedAction> relayed = new ArrayList<>();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) {
                return new AndroidAlarmCodec.Reply(true, List.of(phoneAlarm.get()));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                relayed.add(new RecordedAction(kind, v));
                return true;
            }
        };

        try (var sync = new AndroidAlarmSync(
                fakeSession(context, handler, connected), clock, mock(AndroidAlarmSync.WatchAlarmClient.class), wallNow::get)) {
            var dismiss = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get() - 500L);

            // Idle (firing=false): skipped, dedup not poisoned.
            sync.deliverWatchAlarmAction(dismiss);
            drainWorker(sync);
            assertTrue(relayed.isEmpty());

            // Snoozed state 4 (firing=true, ringing=false): DISMISSED MUST fire!
            phoneAlarm.set(new AndroidAlarmCodec.Alarm(7L, value, REV_1, true, false));
            sync.deliverWatchAlarmAction(dismiss);
            drainWorker(sync);
            assertEquals(1, relayed.size());
            assertEquals(WatchAlarmChangeHint.ActionKind.DISMISSED, relayed.get(0).kind());

            // Exact duplicate within window: deduplicated!
            sync.deliverWatchAlarmAction(dismiss);
            drainWorker(sync);
            assertEquals(1, relayed.size());
        }
    }

    @Test
    public void transientReadErrorDoesNotPoisonDedupAndNotMirroredSkipsPhoneRead() throws Exception {
        AlarmValue value = new AlarmValue(8, 0, 0, true, "Alarm");
        InMemorySharedPreferences prefs = seedLedger(value, 10L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);

        AtomicBoolean failRead = new AtomicBoolean(true);
        AtomicInteger readCalls = new AtomicInteger();
        AtomicInteger relayCalls = new AtomicInteger();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) throws Exception {
                readCalls.incrementAndGet();
                if (failRead.get()) {
                    throw new IOException("Transient root broker read failure");
                }
                return new AndroidAlarmCodec.Reply(
                        true, List.of(new AndroidAlarmCodec.Alarm(10L, value, REV_1, true, true)));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                relayCalls.incrementAndGet();
                return true;
            }
        };

        try (var sync = new AndroidAlarmSync(
                fakeSession(context, handler, connected), clock, mock(AndroidAlarmSync.WatchAlarmClient.class), wallNow::get)) {
            // Unmirrored alarm: deduped as NOT_MIRRORED without calling clock.alarms(READ)!
            var unmirrored = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED,
                    "99999999-0000-4000-8000-000000000099",
                    wallNow.get());
            sync.deliverWatchAlarmAction(unmirrored);
            drainWorker(sync);
            assertEquals("Unmirrored alarm must not trigger phone read", 0, readCalls.get());

            // Mirrored alarm with transient read failure: NOT poisoned!
            var mirrored = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get());
            sync.deliverWatchAlarmAction(mirrored);
            drainWorker(sync);
            assertEquals(1, readCalls.get());
            assertEquals(0, relayCalls.get());

            // Recovery: retry succeeds!
            failRead.set(false);
            sync.deliverWatchAlarmAction(mirrored);
            drainWorker(sync);
            assertEquals(2, readCalls.get());
            assertEquals(1, relayCalls.get());
        }
    }

    @Test
    public void dedupPruningRetainsFreshEntriesPastSize64AndExpiresOldEntries() throws Exception {
        AlarmValue value = new AlarmValue(9, 0, 0, true, "Daily");
        InMemorySharedPreferences prefs = seedLedger(value, 1L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);
        AtomicInteger relayCalls = new AtomicInteger();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) {
                return new AndroidAlarmCodec.Reply(
                        true, List.of(new AndroidAlarmCodec.Alarm(1L, value, REV_1, true, true)));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                relayCalls.incrementAndGet();
                return true;
            }
        };

        try (var sync = new AndroidAlarmSync(
                fakeSession(context, handler, connected), clock, mock(AndroidAlarmSync.WatchAlarmClient.class), wallNow::get)) {
            WatchAlarmChangeHint.Action firstAction = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get());
            sync.deliverWatchAlarmAction(firstAction);
            drainWorker(sync);
            assertEquals(1, relayCalls.get());

            // Insert 70 distinct unmirrored actions at +1s..+70s (exceeding 64, all within 90s).
            for (int i = 1; i <= 70; i++) {
                wallNow.set(1_700_000_000_000L + i * 1_000L);
                String otherId = String.format("00000000-0000-4000-8000-%012x", i + 0x1000);
                sync.deliverWatchAlarmAction(new WatchAlarmChangeHint.Action(
                        WatchAlarmChangeHint.ActionKind.DISMISSED, otherId, wallNow.get()));
                if (i % 4 == 0) {
                    drainWorker(sync);
                }
            }
            drainWorker(sync);

            // At t = +70s (< 90s), firstAction MUST STILL be deduplicated (never blindly cleared at > 64!).
            sync.deliverWatchAlarmAction(firstAction);
            drainWorker(sync);
            assertEquals("Fresh dedup entry must not be wiped at size > 64", 1, relayCalls.get());

            // Advance past WATCH_ACTION_WINDOW_MS: old entries prune cleanly.
            wallNow.set(1_700_000_000_000L + AndroidAlarmSync.WATCH_ACTION_WINDOW_MS + 5_000L);
            WatchAlarmChangeHint.Action laterAction = new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get());
            sync.deliverWatchAlarmAction(laterAction);
            drainWorker(sync);
            assertEquals(2, relayCalls.get());
        }
    }

    @Test
    public void disconnectedClearsQueuedWatchActions() throws Exception {
        AlarmValue value = new AlarmValue(7, 0, 0, true, "Wake");
        InMemorySharedPreferences prefs = seedLedger(value, 5L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);
        AtomicInteger relayCalls = new AtomicInteger();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) {
                return new AndroidAlarmCodec.Reply(
                        true, List.of(new AndroidAlarmCodec.Alarm(5L, value, REV_1, true, true)));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                relayCalls.incrementAndGet();
                return true;
            }
        };

        try (var sync = new AndroidAlarmSync(
                fakeSession(context, handler, connected), clock, mock(AndroidAlarmSync.WatchAlarmClient.class), wallNow::get)) {
            // Block serial worker so queued watch action stays pending until disconnected().
            var field = AndroidAlarmSync.class.getDeclaredField("worker");
            field.setAccessible(true);
            Executor worker = (Executor) field.get(sync);
            CountDownLatch workerEntered = new CountDownLatch(1);
            CountDownLatch releaseWorker = new CountDownLatch(1);
            worker.execute(() -> {
                workerEntered.countDown();
                try {
                    releaseWorker.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            assertTrue(workerEntered.await(3, TimeUnit.SECONDS));

            sync.deliverWatchAlarmAction(new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get()));
            sync.disconnected();
            releaseWorker.countDown();
            drainWorker(sync);

            assertEquals("Queued Watch actions must be cleared by disconnected()", 0, relayCalls.get());
        }
    }

    @Test
    public void loopFreeConvergenceAfterWatchSnoozeAndDismiss() throws Exception {
        AlarmValue value = new AlarmValue(7, 15, 0x1F, true, "Weekday");
        InMemorySharedPreferences prefs = seedLedger(value, 3L, WATCH_ID);
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicLong wallNow = new AtomicLong(1_700_000_000_000L);

        // Phone alarm starts ringing (state 5), transitions to snoozed (state 4) on SNOOZED, then idle on DISMISSED.
        AtomicReference<AndroidAlarmCodec.Alarm> phoneState = new AtomicReference<>(
                new AndroidAlarmCodec.Alarm(3L, value, REV_1, true, true));
        AtomicReference<NativeAlarmIntentCodec.Alarm> watchState = new AtomicReference<>(
                new NativeAlarmIntentCodec.Alarm(WATCH_ID, value, true));
        AtomicInteger phoneWrites = new AtomicInteger();
        AtomicInteger watchWrites = new AtomicInteger();

        ClockAppProvider clock = new ClockAppProvider() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsAlarms() { return true; }
            @Override public boolean ownsPackage(String p) { return true; }
            @Override public List<AndroidTimerPreferences.Timer> readTimers(UUID e) { return List.of(); }
            @Override public void controlTimer(UUID e, AndroidTimerControlCodec.Request r) { }
            @Override public List<NativeWorldClockCodec.City> readCities(UUID e) { return List.of(); }
            @Override public AndroidAlarmCodec.Reply alarms(UUID e, AndroidAlarmCodec.Request r) {
                if (r.action() != AndroidAlarmCodec.Action.READ) phoneWrites.incrementAndGet();
                return new AndroidAlarmCodec.Reply(true, List.of(phoneState.get()));
            }
            @Override public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue v) {
                if (kind == WatchAlarmChangeHint.ActionKind.SNOOZED) {
                    phoneState.set(new AndroidAlarmCodec.Alarm(3L, value, REV_1, true, false));
                } else {
                    phoneState.set(new AndroidAlarmCodec.Alarm(3L, value, REV_1, false, false));
                }
                return true;
            }
        };
        AndroidAlarmSync.WatchAlarmClient watchClient = new AndroidAlarmSync.WatchAlarmClient() {
            @Override public void bind(String p, UUID e) { }
            @Override public void current() { }
            @Override public NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request req) {
                if (req.action() != NativeAlarmIntentCodec.Action.SEARCH) watchWrites.incrementAndGet();
                return new NativeAlarmIntentCodec.Reply(true, List.of(watchState.get()), List.of());
            }
        };

        try (var sync = new AndroidAlarmSync(
                fakeSession(context, handler, connected), clock, watchClient, wallNow::get)) {
            // 1. Watch snoozes -> phone becomes state 4 (firing=true, ringing=false); sync cycle makes 0 writes.
            sync.deliverWatchAlarmAction(new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.SNOOZED, ALARM_UUID, wallNow.get() + 9 * 60_000L));
            sync.refresh();
            drainWorker(sync);
            assertFalse(phoneState.get().ringing());
            assertTrue(phoneState.get().firing());
            assertEquals(0, phoneWrites.get());
            assertEquals(0, watchWrites.get());

            // 2. Watch dismisses -> phone and watch both idle with identical schedule; sync converges with 0 writes.
            watchState.set(new NativeAlarmIntentCodec.Alarm(WATCH_ID, value, false));
            sync.deliverWatchAlarmAction(new WatchAlarmChangeHint.Action(
                    WatchAlarmChangeHint.ActionKind.DISMISSED, ALARM_UUID, wallNow.get()));
            sync.refresh();
            drainWorker(sync);
            assertFalse(phoneState.get().firing());
            assertEquals(0, phoneWrites.get());
            assertEquals(0, watchWrites.get());
        }
    }

    @Test
    public void rootlessViewingReceivesDeliverWatchAlarmHint() throws Exception {
        InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        Context context = mock(Context.class);
        PowerManager power = mock(PowerManager.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        when(context.getSystemService(PowerManager.class)).thenReturn(power);
        when(power.isInteractive()).thenReturn(true);
        Handler handler = mock(Handler.class);
        AtomicBoolean connected = new AtomicBoolean(true);

        // Rootless: clock.available() == false!
        ClockAppProvider rootlessClock = mock(ClockAppProvider.class);
        when(rootlessClock.available()).thenReturn(false);

        CountDownLatch searchCalled = new CountDownLatch(2); // 1 from viewing(), 1 from deliverWatchAlarmHint()
        AndroidAlarmSync.WatchAlarmClient watchClient = new AndroidAlarmSync.WatchAlarmClient() {
            @Override public void bind(String p, UUID e) { }
            @Override public void current() { }
            @Override public NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request req) {
                if (req.action() == NativeAlarmIntentCodec.Action.SEARCH) {
                    searchCalled.countDown();
                }
                return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
            }
        };

        var session = fakeSession(context, handler, connected);
        try (var sysClock = Mockito.mockStatic(SystemClock.class)) {
            sysClock.when(SystemClock::elapsedRealtime).thenReturn(20_000L);
            try (var alarms = new AndroidAlarmSync(session, rootlessClock, watchClient);
                 var clockSync = new OperationalClockSync(session, rootlessClock, alarms)) {
                clockSync.viewing("alarms");
                drainWorker(alarms);
                // Advance within viewing window and deliver Watch alarm hint without root.
                sysClock.when(SystemClock::elapsedRealtime).thenReturn(25_000L);
                clockSync.deliverWatchAlarmHint();
                drainWorker(alarms);
                assertTrue("Rootless viewing must refresh on deliverWatchAlarmHint()",
                        searchCalled.await(3, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    public void aospClockAppProviderCommandValidationAll24HoursAndZeroLabelInterpolation() {
        String maliciousLabel = "\"; rm -rf / $(id) `whoami` & echo pwned";
        for (String pkg : AospClockAppProvider.PACKAGES) {
            // SNOOZED command: --user 0, SKIP_UI, package, never includes label.
            String snoozeCmd = AospClockAppProvider.buildWatchAlarmActionCommand(
                    WatchAlarmChangeHint.ActionKind.SNOOZED,
                    pkg,
                    new AlarmValue(7, 30, 0, true, maliciousLabel));
            assertTrue(snoozeCmd.startsWith("/system/bin/am start --user 0 -a android.intent.action.SNOOZE_ALARM"));
            assertTrue(snoozeCmd.contains("--ez android.intent.extra.alarm.SKIP_UI true"));
            assertTrue(snoozeCmd.endsWith("-p " + pkg));
            assertFalse(snoozeCmd.contains("rm -rf"));
            assertFalse(snoozeCmd.contains("whoami"));

            // DISMISSED command across ALL 24 hours (0..23): compatible with AOSP DeskClock FetchMatchingAlarmsAction!
            for (int hour = 0; hour <= 23; hour++) {
                int minute = (hour * 2) % 60;
                String dismissCmd = AospClockAppProvider.buildWatchAlarmActionCommand(
                        WatchAlarmChangeHint.ActionKind.DISMISSED,
                        pkg,
                        new AlarmValue(hour, minute, 0, true, maliciousLabel));
                assertTrue(dismissCmd.startsWith("/system/bin/am start --user 0 -a android.intent.action.DISMISS_ALARM"));
                assertTrue(dismissCmd.contains("--es android.intent.extra.alarm.SEARCH_MODE android.time"));
                assertTrue(dismissCmd.contains("--ei android.intent.extra.alarm.MINUTES " + minute));
                assertTrue(dismissCmd.contains("--ez android.intent.extra.alarm.SKIP_UI true"));
                assertTrue(dismissCmd.endsWith("-p " + pkg));
                assertFalse("Label must NEVER be interpolated into shell command", dismissCmd.contains("rm -rf"));
                assertFalse("Label must NEVER be interpolated into shell command", dismissCmd.contains("pwned"));

                // Extract HOUR and IS_PM and verify AOSP DeskClock validation + exact 24h roundtrip!
                int expectedExtraHour = hour > 12 ? hour - 12 : hour;
                boolean expectedIsPm = hour >= 12;
                assertTrue(dismissCmd.contains("--ei android.intent.extra.alarm.HOUR " + expectedExtraHour));
                assertTrue(dismissCmd.contains("--ez android.intent.extra.alarm.IS_PM " + expectedIsPm));
                // Verify AOSP DeskClock badInput is ALWAYS false: !(isPm && extraHour > 12)
                assertFalse(expectedIsPm && expectedExtraHour > 12);
                int reconstructed24 = (expectedIsPm && expectedExtraHour < 12)
                        ? expectedExtraHour + 12
                        : expectedExtraHour;
                assertEquals("AOSP hour24 roundtrip mismatch for hour=" + hour, hour, reconstructed24);
            }
        }

        // Strict package and argument validation
        AlarmValue okAlarm = new AlarmValue(8, 15, 0, true, "OK");
        assertThrows(IllegalArgumentException.class, () ->
                AospClockAppProvider.buildWatchAlarmActionCommand(
                        WatchAlarmChangeHint.ActionKind.DISMISSED, "com.evil.clock", okAlarm));
        assertThrows(IllegalArgumentException.class, () ->
                AospClockAppProvider.buildWatchAlarmActionCommand(
                        WatchAlarmChangeHint.ActionKind.DISMISSED, "com.android.deskclock; id", okAlarm));
        assertThrows(IllegalArgumentException.class, () ->
                AospClockAppProvider.buildWatchAlarmActionCommand(null, "com.android.deskclock", okAlarm));
        assertThrows(IllegalArgumentException.class, () ->
                AospClockAppProvider.buildWatchAlarmActionCommand(
                        WatchAlarmChangeHint.ActionKind.SNOOZED, "com.android.deskclock", null));
    }
}
