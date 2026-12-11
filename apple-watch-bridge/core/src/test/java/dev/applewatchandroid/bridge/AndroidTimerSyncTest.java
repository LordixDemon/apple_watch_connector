package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.*;

public final class AndroidTimerSyncTest {
    private static final UUID WATCH = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static AndroidTimerPreferences.Timer phone(int state, String revision) {
        return new AndroidTimerPreferences.Timer(
                7, state, 180000, 180000, 108000, "Fixture", revision.repeat(64));
    }

    private static NativeTimerIntentCodec.Timer watch(String state) {
        return new NativeTimerIntentCodec.Timer(WATCH, "Fixture", 179, 107.8, state);
    }

    @Test
    public void runningClockUsesElapsedTimeAndItsRevisionDoesNotTick() {
        var values = new HashMap<String, Object>();
        values.put("timers_list", Set.of("7"));
        values.put("timer_state_7", 1L);
        values.put("timer_setup_timet_7", 10000L);
        values.put("timer_original_timet_7", 10000L);
        values.put("timer_start_time_7", 1000L);
        values.put("timer_time_left_7", 10000L);
        values.put("timer_label_7", "Fixture");
        var first = AndroidTimerPreferences.decode(values, 3000).get(0);
        var second = AndroidTimerPreferences.decode(values, 4000).get(0);
        assertEquals(8000, first.remaining());
        assertEquals(7000, second.remaining());
        assertEquals(first.revision(), second.revision());
        values.put("timer_state_7", 2L);
        values.put("timer_start_time_7", Long.MIN_VALUE);
        assertEquals(10000, AndroidTimerPreferences.decode(values, 5000).get(0).remaining());
        values.put("timer_state_7", 4294967297L);
        assertThrows(
                IllegalArgumentException.class, () -> AndroidTimerPreferences.decode(values, 5000));
        values.put("timer_state_7", 1L);
        values.put("timer_start_time_7", 6000L);
        assertThrows(
                IllegalArgumentException.class, () -> AndroidTimerPreferences.decode(values, 5000));
        assertTrue(AndroidTimerPreferences.decode(Map.of(), 100).isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidTimerPreferences.decode(Map.of("timers_list", Set.of("8")), 100));
    }

    @Test
    public void controlsTargetOnlyClockWithoutInterpretingLabelAsShell() {
        String label = "Tea '; $(touch /bad) \" café";
        var create =
                new AndroidTimerControlCodec.Request(
                        AndroidTimerControlCodec.Action.CREATE, -1, 90, label);
        var args = AndroidTimerControlCodec.arguments(create, "0");
        assertEquals(label, args.get(args.indexOf("android.intent.extra.alarm.MESSAGE") + 1));
        assertEquals("/system/bin/am", args.get(0));
        assertTrue(args.contains("com.android.deskclock/.HandleSetAlarmApiCalls"));
        assertEquals(
                create, AndroidTimerControlCodec.parse(AndroidTimerControlCodec.command(create)));
        assertTrue(OperationalCommandPolicy.isAllowed(AndroidTimerControlCodec.command(create)));
        assertFalse(
                OperationalCommandPolicy.isAllowed(
                        AndroidTimerControlCodec.command(create) + "\nERASE"));
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidTimerControlCodec.arguments(create, "0; reboot"));
        String smuggled =
                AndroidTimerControlCodec.COMMAND
                        + Base64.getEncoder()
                                .encodeToString(
                                        AppleBinaryPropertyList.encode(
                                                Map.of(
                                                        "action",
                                                        "PAUSE",
                                                        "id",
                                                        7L,
                                                        "component",
                                                        "other/app")));
        assertFalse(OperationalCommandPolicy.isAllowed(smuggled));
        var googleArgs =
                AndroidTimerControlCodec.arguments(create, "0", "com.google.android.deskclock");
        assertTrue(googleArgs.contains("com.google.android.deskclock"));
        assertTrue(googleArgs.contains("android.intent.action.SET_TIMER"));
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidTimerControlCodec.arguments(create, "0", "com.evil.clock"));
    }

    @Test
    public void changesPropagateBothWaysAndPhoneWinsSimultaneousEdits() {
        var old = phone(1, "a");
        var before = watch("running");
        assertEquals(
                TimerMirrorDecision.Change.PAUSE_PHONE,
                TimerMirrorDecision.decide(old, before, old, watch("paused")));
        assertEquals(
                TimerMirrorDecision.Change.PAUSE_WATCH,
                TimerMirrorDecision.decide(old, before, phone(2, "b"), before));
        assertEquals(
                TimerMirrorDecision.Change.DELETE_WATCH,
                TimerMirrorDecision.decide(old, before, phone(4, "b"), before));
        assertEquals(
                TimerMirrorDecision.Change.RESET_PHONE,
                TimerMirrorDecision.decide(old, before, old, null));
        assertEquals(
                TimerMirrorDecision.Change.NONE,
                TimerMirrorDecision.decide(
                        old,
                        before,
                        old,
                        new NativeTimerIntentCodec.Timer(WATCH, "Fixture", 179, 100, "running")));
        assertEquals(
                TimerMirrorDecision.Change.START_PHONE,
                TimerMirrorDecision.decide(
                        phone(2, "a"), watch("paused"), phone(2, "a"), watch("running")));
        assertEquals(
                TimerMirrorDecision.Change.NONE,
                TimerMirrorDecision.decide(
                        old,
                        before,
                        phone(3, "b"),
                        new NativeTimerIntentCodec.Timer(WATCH, "Fixture", 179, .2, "running")));
    }

    @Test
    public void reconnectKeepsExactLinksAndDoesNotReplaySentCreations() {
        UUID pair = UUID.randomUUID();
        var ledger = new TimerMirrorLedger(pair);
        ledger.links.put(7, new TimerMirrorLedger.Link(phone(2, "a"), watch("paused")));
        ledger.pending = new TimerMirrorLedger.Pending(phone(1, "b"), null, "");
        ledger.pending.phase = TimerMirrorLedger.Phase.SENT;
        ledger.pending.before = List.of(WATCH.toString());
        var restored = TimerMirrorLedger.decode(pair, ledger.encode());
        assertEquals(WATCH, restored.links.get(7).watch().identifier());
        assertEquals(TimerMirrorLedger.Phase.SENT, restored.pending.phase);
        assertEquals(ledger.pending.before, restored.pending.before);
        assertEquals("", restored.pending.candidate);
        assertThrows(
                IllegalArgumentException.class,
                () -> TimerMirrorLedger.decode(UUID.randomUUID(), ledger.encode()));
    }

    @Test
    public void expirySkewNeverRestartsPhoneButAnExplicitWatchRestartCan() {
        var old = phone(1, "a");
        var expired = phone(3, "b");
        var running = watch("running");
        assertEquals(
                TimerMirrorDecision.Change.NONE,
                TimerMirrorDecision.decide(old, running, expired, running));
        var finished = new NativeTimerIntentCodec.Timer(WATCH, "Fixture", 179, 0, "expired");
        assertEquals(
                TimerMirrorDecision.Change.REPLACE_PHONE,
                TimerMirrorDecision.decide(expired, finished, expired, running));
    }

    @Test
    public void manualCreationAndItsRecoveryRemainDistinctFromPhoneTimers() {
        UUID pair = UUID.randomUUID();
        var ledger = new TimerMirrorLedger(pair);
        ledger.pending =
                new TimerMirrorLedger.Pending(
                        new AndroidTimerPreferences.Timer(
                                -1, 1, 60000, 60000, 60000, "Fixture", "0".repeat(64)),
                        null,
                        "");
        ledger.pending.phase = TimerMirrorLedger.Phase.SENT;
        ledger.pending.candidate = WATCH.toString();
        var restored = TimerMirrorLedger.decode(pair, ledger.encode());
        assertTrue(restored.pending.manual());
        assertTrue(restored.links.isEmpty());
        assertEquals(WATCH.toString(), restored.pending.candidate);
    }

    @Test
    public void localControlReceiptRequiresBothRequestAndEpochAndNeverClaimsNativeApply() {
        UUID epoch = UUID.randomUUID();
        String command =
                AndroidTimerControlCodec.command(
                        new AndroidTimerControlCodec.Request(
                                AndroidTimerControlCodec.Action.PAUSE, 7, 0, null));
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, command);
        byte[] payload = AndroidTimerControlCodec.result(request, true);
        assertTrue(AndroidTimerControlCodec.result(payload, request.id(), epoch));
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidTimerControlCodec.result(payload, UUID.randomUUID(), epoch));
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidTimerControlCodec.result(payload, request.id(), UUID.randomUUID()));
    }
}
