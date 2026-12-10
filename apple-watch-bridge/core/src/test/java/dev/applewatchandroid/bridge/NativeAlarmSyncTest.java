package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.*;

public final class NativeAlarmSyncTest {
    private static final String ID = "x-apple-clock:alarm?id=00000000-0000-4000-8000-000000000001";

    private static AlarmValue value(boolean enabled) {
        return new AlarmValue(13, 17, 5, enabled, "Fixture \" café");
    }

    private static String json(byte[] payload) {
        return (String) ((Map<?, ?>) ClockIntentEnvelope.decode(payload)).get("jsonEncodedIntent");
    }

    @Test
    public void nativeRequestsKeepExactUnsignedHashesAndTargetOnlyTheSelectedAlarm() {
        var request =
                new NativeAlarmIntentCodec.Request(
                        NativeAlarmIntentCodec.Action.TIME, ID, value(false));
        String command = NativeAlarmIntentCodec.command(request);
        assertEquals(request, NativeAlarmIntentCodec.parseCommand(command));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        String json = json(NativeAlarmIntentCodec.encode(UUID.randomUUID(), request));
        assertTrue(json.contains("10985320643980595624"));
        assertTrue(json.contains("\"proposedMeridiemSetByUser\":true"));
        assertTrue(json.contains("\"operation\":\"updateTime\""));
        assertTrue(json.contains(ID));
        assertTrue(json.contains("\"repeatSchedule\":\"monday\""));
        assertTrue(json.contains("\"repeatSchedule\":\"wednesday\""));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nERASE"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeAlarmIntentCodec.Request(
                                NativeAlarmIntentCodec.Action.DELETE, "all", null));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeAlarmIntentCodec.Request(
                                NativeAlarmIntentCodec.Action.CREATE, ID, value(false)));
    }

    @Test
    public void alarmSearchUsesNativeResolutionAndDoesNotSelectOnlyTheSleepAlarm() {
        var request =
                new NativeAlarmIntentCodec.Request(
                        NativeAlarmIntentCodec.Action.SEARCH, null, null);
        byte[] payload = NativeAlarmIntentCodec.encode(UUID.randomUUID(), request);
        var command = (Map<?, ?>) ClockIntentEnvelope.decode(payload);
        assertEquals("ResolveIntentSlot", command.get("$class"));
        assertEquals("alarms", command.get("intentSlotKeyPath"));
        assertTrue(json(payload).contains("\"alarmSearchStatus\":\"unknown\""));
        assertTrue(json(payload).contains("\"includeSleepAlarm\":false"));
    }

    @Test
    public void searchFiltersSleepAlarmsAndRequiresCorrelatedFullState() {
        UUID id = UUID.randomUUID();
        var request =
                new NativeAlarmIntentCodec.Request(
                        NativeAlarmIntentCodec.Action.SEARCH, null, null);
        String alarm =
                "{\"identifier\":\""
                        + ID
                        + "\",\"dateTime\":{\"hour\":13,\"minute\":17},\"enabled\":false,\"firing\":false,\"label\":\"Fixture\",\"repeatSchedule\":[{\"repeatSchedule\":\"friday\"}]}";
        String row = "{\"keyPath\":\"alarms\",\"status\":\"Success\",\"value\":" + alarm + "}";
        byte[] reply = response(id, "{\"resolutionResults\":[" + row + "]}");
        var parsed = NativeAlarmIntentCodec.reply(id, request, reply).orElseThrow();
        assertTrue(parsed.success());
        assertEquals(1, parsed.alarms().size());
        assertEquals(16, parsed.alarms().get(0).value().days());
        assertFalse(parsed.alarms().get(0).value().enabled());
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeAlarmIntentCodec.reply(UUID.randomUUID(), request, reply));
        assertTrue(
                NativeAlarmIntentCodec.reply(
                                id,
                                request,
                                response(
                                        id,
                                        "{\"resolutionResults\":[{\"keyPath\":\"alarms\",\"status\":\"Unsupported\",\"reason\":\"notFound\"}]}"))
                        .orElseThrow()
                        .alarms()
                        .isEmpty());
        String sleep =
                row.replace("\"enabled\":false", "\"sleepAlarmAttribute\":{},\"enabled\":false");
        assertTrue(
                NativeAlarmIntentCodec.reply(
                                id,
                                request,
                                response(id, "{\"resolutionResults\":[" + sleep + "]}"))
                        .orElseThrow()
                        .alarms()
                        .isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeAlarmIntentCodec.reply(
                                id, request, response(id, "{\"resolutionResults\":[]}")));
        var disambiguation =
                NativeAlarmIntentCodec.reply(
                                id,
                                request,
                                response(
                                        id,
                                        "{\"resolutionResults\":[{\"keyPath\":\"alarms\",\"status\":\"Disambiguation\"}]}"))
                        .orElseThrow();
        assertFalse(disambiguation.success());
    }

    @Test
    public void changesAndDeletionsPropagateAndSimultaneousEditsPreferThePhone() {
        AlarmValue old = value(false),
                changed = value(true),
                watch = new AlarmValue(14, 0, 0, false, "Changed");
        assertEquals(
                AlarmMirrorLedger.Change.UPDATE_WATCH,
                AlarmMirrorLedger.decide(old, changed, watch));
        assertEquals(
                AlarmMirrorLedger.Change.UPDATE_PHONE, AlarmMirrorLedger.decide(old, old, watch));
        assertEquals(
                AlarmMirrorLedger.Change.DELETE_PHONE, AlarmMirrorLedger.decide(old, old, null));
        assertEquals(
                AlarmMirrorLedger.Change.DELETE_WATCH, AlarmMirrorLedger.decide(old, null, old));
        assertEquals(
                AlarmMirrorLedger.Change.NONE, AlarmMirrorLedger.decide(old, changed, changed));
        assertEquals(AlarmMirrorLedger.Change.UNLINK, AlarmMirrorLedger.decide(old, null, null));
    }

    @Test
    public void advancingTheAcknowledgedBaselinePreservesAnotherFastEditFromTheSource() {
        var initial = value(false);
        var first = value(true);
        var second = new AlarmValue(14, 0, 20, true, "Second edit");
        // Phone has received the first Watch edit, while Watch already has its next edit.
        assertEquals(
                AlarmMirrorLedger.Change.UPDATE_PHONE,
                AlarmMirrorLedger.decide(first, first, second));
        // The symmetric case must continue forwarding a second Android edit to Watch.
        assertEquals(
                AlarmMirrorLedger.Change.UPDATE_WATCH,
                AlarmMirrorLedger.decide(first, second, first));
    }

    @Test
    public void reconnectRestoresUncertainCreationAndRejectsAnotherPair() {
        UUID pair = UUID.randomUUID();
        var ledger = new AlarmMirrorLedger(pair);
        ledger.links.put(7L, new AlarmMirrorLedger.Link(7, ID, value(false)));
        ledger.pending =
                new AlarmMirrorLedger.Pending(
                        true, "8", "Bridge alarm " + UUID.randomUUID(), List.of(ID));
        ledger.pending.sent = true;
        ledger.pending.candidate = ID;
        byte[] bytes = ledger.encode();
        var restored = AlarmMirrorLedger.decode(pair, bytes);
        assertTrue(restored.pending.sent);
        assertEquals(ID, restored.pending.candidate);
        assertEquals(List.of(ID), restored.pending.before);
        assertEquals(value(false), restored.links.get(7L).previous());
        assertThrows(
                IllegalArgumentException.class,
                () -> AlarmMirrorLedger.decode(UUID.randomUUID(), bytes));
    }

    @Test
    public void localWritesRequireRevisionAndReceiptsRequireEpoch() {
        var request =
                new AndroidAlarmCodec.Request(
                        AndroidAlarmCodec.Action.UPDATE, 7, value(false), "a".repeat(64));
        assertEquals(request, AndroidAlarmCodec.parseCommand(AndroidAlarmCodec.command(request)));
        assertTrue(OperationalCommandPolicy.isAllowed(AndroidAlarmCodec.command(request)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AndroidAlarmCodec.Request(
                                AndroidAlarmCodec.Action.UPDATE, 7, value(false), null));
        var alarm = new AndroidAlarmCodec.Alarm(7, value(false), "b".repeat(64), false);
        byte[] bytes = AndroidAlarmCodec.result(new AndroidAlarmCodec.Reply(true, List.of(alarm)));
        assertEquals(alarm, AndroidAlarmCodec.result(bytes).alarms().get(0));
        UUID epoch = UUID.randomUUID(), id = UUID.randomUUID();
        var ipc =
                new BridgeCommandCodec.Request(id, epoch, 1000, AndroidAlarmCodec.command(request));
        byte[] receipt = AndroidAlarmCodec.receipt(ipc, bytes);
        assertTrue(AndroidAlarmCodec.receipt(receipt, id, epoch).success());
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidAlarmCodec.receipt(receipt, id, UUID.randomUUID()));
    }

    @Test
    public void nativeAlarmReplyIsForwardedOnlyForItsTrackedRequest() {
        var tracker = new OperationalRequestTracker(8, s -> {});
        UUID epoch = tracker.newEpoch();
        var request =
                new BridgeCommandCodec.Request(
                        UUID.randomUUID(),
                        epoch,
                        1000,
                        NativeAlarmIntentCodec.command(
                                new NativeAlarmIntentCodec.Request(
                                        NativeAlarmIntentCodec.Action.SEARCH, null, null)));
        assertTrue(tracker.accept(request, 1, () -> true));
        tracker.idsQueued(request, NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0);
        assertTrue(
                tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0, true, 2));
        assertFalse(tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "other", 0, true, 2));
        tracker.newEpoch();
        assertFalse(
                tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0, true, 3));
    }

    private static byte[] response(UUID id, String json) {
        return ClockIntentEnvelope.encode(
                AppleBinaryPropertyList.encode(
                        Map.of(
                                "$class",
                                "ResolveIntentSlotCompleted",
                                "$group",
                                "com.apple.ace.command.assistant.intent",
                                "refId",
                                id.toString(),
                                "jsonEncodedIntentSlotResolutionResult",
                                json)));
    }
}
