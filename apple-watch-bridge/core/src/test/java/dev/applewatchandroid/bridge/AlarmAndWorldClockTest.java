package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class AlarmAndWorldClockTest {
    private static final String ID = "x-apple-clock:alarm?id=00000000-0000-4000-8000-000000000001";
    private final NativeWorldClockCodec.City city =
            new NativeWorldClockCodec.City("Test City", "UTC", "ZZ", "Test Region");

    private static AlarmValue value(boolean enabled) {
        return new AlarmValue(13, 17, 5, enabled, "Fixture \" café");
    }

    private static String json(byte[] payload) {
        return (String) ((Map<?, ?>) ClockIntentEnvelope.decode(payload)).get("jsonEncodedIntent");
    }

    private static byte[] response(UUID id, String json) {
        return ClockIntentEnvelope.encode(
                AppleBinaryPropertyList.encode(
                        Map.of(
                                "$class", "ResolveIntentSlotCompleted",
                                "$group", "com.apple.ace.command.assistant.intent",
                                "refId", id.toString(),
                                "jsonEncodedIntentSlotResolutionResult", json)));
    }

    // --- NativeAlarmSync ---

    @Test
    public void nativeRequestsKeepExactUnsignedHashesAndTargetOnlyTheSelectedAlarm() {
        var request = new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.TIME, ID, value(false));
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
                () -> new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.DELETE, "all", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.CREATE, ID, value(false)));
    }

    @Test
    public void alarmSearchUsesNativeResolutionAndDoesNotSelectOnlyTheSleepAlarm() {
        var request = new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.SEARCH, null, null);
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
        var request = new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.SEARCH, null, null);
        String alarm = "{\"identifier\":\""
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
        assertTrue(NativeAlarmIntentCodec.reply(
                        id,
                        request,
                        response(
                                id,
                                "{\"resolutionResults\":[{\"keyPath\":\"alarms\",\"status\":\"Unsupported\",\"reason\":\"notFound\"}]}"))
                .orElseThrow()
                .alarms()
                .isEmpty());
        String sleep = row.replace("\"enabled\":false", "\"sleepAlarmAttribute\":{},\"enabled\":false");
        assertTrue(NativeAlarmIntentCodec.reply(
                        id, request, response(id, "{\"resolutionResults\":[" + sleep + "]}"))
                .orElseThrow()
                .alarms()
                .isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeAlarmIntentCodec.reply(id, request, response(id, "{\"resolutionResults\":[]}")));
        var disambiguation = NativeAlarmIntentCodec.reply(
                        id,
                        request,
                        response(id, "{\"resolutionResults\":[{\"keyPath\":\"alarms\",\"status\":\"Disambiguation\"}]}"))
                .orElseThrow();
        assertFalse(disambiguation.success());
    }

    @Test
    public void changesAndDeletionsPropagateAndSimultaneousEditsPreferThePhone() {
        AlarmValue old = value(false);
        AlarmValue changed = value(true);
        AlarmValue watch = new AlarmValue(14, 0, 0, false, "Changed");
        assertEquals(AlarmMirrorLedger.Change.UPDATE_WATCH, AlarmMirrorLedger.decide(old, changed, watch));
        assertEquals(AlarmMirrorLedger.Change.UPDATE_PHONE, AlarmMirrorLedger.decide(old, old, watch));
        assertEquals(AlarmMirrorLedger.Change.DELETE_PHONE, AlarmMirrorLedger.decide(old, old, null));
        assertEquals(AlarmMirrorLedger.Change.DELETE_WATCH, AlarmMirrorLedger.decide(old, null, old));
        assertEquals(AlarmMirrorLedger.Change.NONE, AlarmMirrorLedger.decide(old, changed, changed));
        assertEquals(AlarmMirrorLedger.Change.UNLINK, AlarmMirrorLedger.decide(old, null, null));
    }

    @Test
    public void advancingTheAcknowledgedBaselinePreservesAnotherFastEditFromTheSource() {
        var first = value(true);
        var second = new AlarmValue(14, 0, 20, true, "Second edit");
        // Phone has received the first Watch edit, while Watch already has its next edit.
        assertEquals(AlarmMirrorLedger.Change.UPDATE_PHONE, AlarmMirrorLedger.decide(first, first, second));
        // The symmetric case must continue forwarding a second Android edit to Watch.
        assertEquals(AlarmMirrorLedger.Change.UPDATE_WATCH, AlarmMirrorLedger.decide(first, second, first));
    }

    @Test
    public void reconnectRestoresUncertainCreationAndRejectsAnotherPair() {
        UUID pair = UUID.randomUUID();
        var ledger = new AlarmMirrorLedger(pair);
        ledger.links.put(7L, new AlarmMirrorLedger.Link(7, ID, value(false)));
        ledger.pending = new AlarmMirrorLedger.Pending(
                true, "8", "Bridge alarm " + UUID.randomUUID(), List.of(ID));
        ledger.pending.sent = true;
        ledger.pending.candidate = ID;
        byte[] bytes = ledger.encode();
        var restored = AlarmMirrorLedger.decode(pair, bytes);
        assertTrue(restored.pending.sent);
        assertEquals(ID, restored.pending.candidate);
        assertEquals(List.of(ID), restored.pending.before);
        assertEquals(value(false), restored.links.get(7L).previous());
        assertThrows(IllegalArgumentException.class, () -> AlarmMirrorLedger.decode(UUID.randomUUID(), bytes));
    }

    @Test
    public void localWritesRequireRevisionAndReceiptsRequireEpoch() {
        var request = new AndroidAlarmCodec.Request(
                AndroidAlarmCodec.Action.UPDATE, 7, value(false), "a".repeat(64));
        assertEquals(request, AndroidAlarmCodec.parseCommand(AndroidAlarmCodec.command(request)));
        assertTrue(OperationalCommandPolicy.isAllowed(AndroidAlarmCodec.command(request)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AndroidAlarmCodec.Request(AndroidAlarmCodec.Action.UPDATE, 7, value(false), null));
        var alarm = new AndroidAlarmCodec.Alarm(7, value(false), "b".repeat(64), false);
        assertFalse(alarm.ringing());
        byte[] bytes = AndroidAlarmCodec.result(new AndroidAlarmCodec.Reply(true, List.of(alarm)));
        assertEquals(alarm, AndroidAlarmCodec.result(bytes).alarms().get(0));

        // Explicit ringing flag: firing=true, ringing=false (snoozed) and ringing=true both round-trip.
        var snoozed = new AndroidAlarmCodec.Alarm(8, value(true), "c".repeat(64), true, false);
        var ringing = new AndroidAlarmCodec.Alarm(9, value(true), "d".repeat(64), true, true);
        byte[] twoBytes = AndroidAlarmCodec.result(new AndroidAlarmCodec.Reply(true, List.of(snoozed, ringing)));
        var decoded = AndroidAlarmCodec.result(twoBytes).alarms();
        assertEquals(snoozed, decoded.get(0));
        assertFalse(decoded.get(0).ringing());
        assertTrue(decoded.get(0).firing());
        assertEquals(ringing, decoded.get(1));
        assertTrue(decoded.get(1).ringing());

        // ringing=true with firing=false is rejected.
        assertThrows(
                IllegalArgumentException.class,
                () -> new AndroidAlarmCodec.Alarm(10, value(true), "e".repeat(64), false, true));

        // Legacy 4-key map (without "ringing") defaults ringing to firing.
        byte[] legacyV1 = AppleBinaryPropertyList.encode(Map.of(
                "success", true,
                "alarms", List.of(Map.of(
                        "id", 11L,
                        "value", value(true).fields(),
                        "revision", "f".repeat(64),
                        "firing", true))));
        var legacyDecoded = AndroidAlarmCodec.result(legacyV1).alarms().get(0);
        assertTrue(legacyDecoded.firing());
        assertTrue(legacyDecoded.ringing());
        UUID epoch = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var ipc = new BridgeCommandCodec.Request(id, epoch, 1000, AndroidAlarmCodec.command(request));
        byte[] receipt = AndroidAlarmCodec.receipt(ipc, bytes);
        assertTrue(AndroidAlarmCodec.receipt(receipt, id, epoch).success());
        assertThrows(
                IllegalArgumentException.class,
                () -> AndroidAlarmCodec.receipt(receipt, id, UUID.randomUUID()));
    }

    @Test
    public void nativeAlarmReplyIsForwardedOnlyForItsTrackedRequest() {
        var tracker = new OperationalRequestTracker(8, s -> { });
        UUID epoch = tracker.newEpoch();
        var request = new BridgeCommandCodec.Request(
                UUID.randomUUID(),
                epoch,
                1000,
                NativeAlarmIntentCodec.command(
                        new NativeAlarmIntentCodec.Request(NativeAlarmIntentCodec.Action.SEARCH, null, null)));
        assertTrue(tracker.accept(request, 1, () -> true));
        tracker.idsQueued(request, NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0);
        assertTrue(tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0, true, 2));
        assertFalse(tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "other", 0, true, 2));
        tracker.newEpoch();
        assertFalse(tracker.isClockResponse(NativeAlarmIntentCodec.TOPIC, "owned-alarm", 0, true, 3));
    }

    // --- NativeWorldClockCodec ---

    @Test
    public void cityInputContainsNativeResolverFields() {
        var expected = List.of(
                0.0, 0.0, 0L, "UTC", "en_US", "Test City", "Test Region",
                "Test City", "Test Region", "Test City:Test Region");
        assertEquals(
                List.of(expected),
                AppleBinaryPropertyList.decode(NativeWorldClockCodec.encodeCities(List.of(city))));
    }

    @Test
    public void oldCustomRecordCannotBeReimported() {
        byte[] list = AppleBinaryPropertyList.encode(List.of(Map.of("name", "Test City")));
        String command = NativeWorldClockCodec.COMMAND + Base64.getEncoder().encodeToString(list);
        assertFalse(OperationalCommandPolicy.isAllowed(command));
    }

    @Test
    public void commandOnlyWritesNativeCityListAndModificationDate() {
        long now = 1793750400125L;
        var command = NativeWorldClockCodec.command(List.of(city));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        var message = PairedSyncCodec.decodeInbound(NativeWorldClockCodec.commandPayload(command, now));
        var keys = message.keys();
        try {
            assertEquals("com.apple.mobiletimer", message.domain);
            assertEquals(
                    List.of("cities", "citiesLastModified", "DefaultCityAdded"),
                    keys.stream().map(x -> x.key).toList());
            assertEquals(1, ((List<?>) AppleBinaryPropertyList.decode(keys.get(0).value())).size());
            assertEquals(
                    new AppleBinaryPropertyList.CocoaDate(now / 1000.0 - 978307200),
                    AppleBinaryPropertyList.decode(keys.get(1).value()));
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertEquals(Boolean.TRUE, AppleBinaryPropertyList.decode(keys.get(2).value()));
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    @Test
    public void malformedListsCannotSmugglePreferenceWrites() {
        assertThrows(IllegalArgumentException.class, () -> NativeWorldClockCodec.command(List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeWorldClockCodec.command(
                        List.of(new NativeWorldClockCodec.City("City", "Not/A_Timezone", "ZZ", "Test Region"))));
        String smuggled = NativeWorldClockCodec.COMMAND
                + Base64.getEncoder()
                        .encodeToString(AppleBinaryPropertyList.encode(
                                Map.of("domain", "com.apple.nanoprefsyncd", "past-initial-sync", true)));
        assertFalse(OperationalCommandPolicy.isAllowed(smuggled));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeWorldClockCodec.command(List.of(city)) + "\nERASE"));
    }

    @Test
    public void unscopedPreferenceCacheCannotReplayCitiesToAnotherPair() throws Exception {
        var directory = Files.createTempDirectory("world-clock-pair");
        var file = directory.resolve("prefs.v1");
        PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
        var message = PairedSyncCodec.decodeInbound(
                NativeWorldClockCodec.commandPayload(NativeWorldClockCodec.command(List.of(city)), 1793750400125L));
        try {
            PairedSyncPreferenceStore.merge(message);
            PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
            assertTrue(PairedSyncPreferenceStore.twoWayPayloads().isEmpty());
        } finally {
            message.destroy();
            PairedSyncPreferenceStore.setStoreFileForTesting(null);
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    // --- WorldClockSourceIpc ---

    @Test
    public void sourceOnlyAcceptsTheRequestedReadInTheCurrentEpoch() {
        var request = new BridgeCommandCodec.Request(
                UUID.randomUUID(), UUID.randomUUID(), 10000, WorldClockSourceIpc.COMMAND);
        byte[] xml = "<map><int name=\"number_of_cities\" value=\"0\"/></map>".getBytes(StandardCharsets.UTF_8);
        byte[] reply = WorldClockSourceIpc.encode(request, xml);
        assertArrayEquals(xml, WorldClockSourceIpc.decode(reply, request.id(), request.epoch()));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldClockSourceIpc.decode(reply, UUID.randomUUID(), request.epoch()));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldClockSourceIpc.decode(reply, request.id(), UUID.randomUUID()));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldClockSourceIpc.encode(request, new byte[WorldClockSourceIpc.MAX_XML + 1]));
        assertFalse(OperationalCommandPolicy.isAllowed(WorldClockSourceIpc.COMMAND + ":/data/other-app"));
    }

    @Test
    public void localCompletionCannotClaimWatchDeliveryOrCompleteAnotherCommand() {
        var statuses = new ArrayList<BridgeCommandCodec.Status>();
        var tracker = new OperationalRequestTracker(4, statuses::add);
        var epoch = tracker.newEpoch();
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 10000, WorldClockSourceIpc.COMMAND);
        assertTrue(tracker.accept(request, 0, () -> true));
        tracker.clockLocalConsumed(request);
        assertEquals(BridgeCommandCodec.Stage.HAL_CONSUMED, statuses.get(statuses.size() - 1).stage());
        assertFalse(tracker.canSend(request, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> tracker.clockLocalConsumed(
                        new BridgeCommandCodec.Request(request.id(), epoch, 10000, "PING_WATCH")));
    }
}
