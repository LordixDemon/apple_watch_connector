package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class NativeTimerIntentCodecTest {
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private static NativeTimerIntentCodec.Request request(NativeTimerIntentCodec.Action action) {
        return new NativeTimerIntentCodec.Request(
                action,
                action == NativeTimerIntentCodec.Action.SEARCH
                                || action == NativeTimerIntentCodec.Action.CREATE
                        ? null
                        : TARGET,
                action == NativeTimerIntentCodec.Action.CREATE ? 90 : 0,
                action == NativeTimerIntentCodec.Action.CREATE ? "Bridge native sync check" : null);
    }

    @Test
    public void allFiveRequestsCarryTheTypedIntentAndCorrelationId() {
        for (var action : NativeTimerIntentCodec.Action.values()) {
            var envelope = (Map<?, ?>) ClockIntentEnvelope.decode(
                    NativeTimerIntentCodec.encode(REQUEST, request(action)));
            assertEquals("HandleIntent", envelope.get("$class"));
            assertEquals("com.apple.private.NanoTimer", envelope.get("appId"));
            assertEquals(REQUEST.toString(), envelope.get("aceId"));
            String json = (String) envelope.get("jsonEncodedIntent");
            var intent = (Map<?, ?>) BoundedJson.decode(json.getBytes(StandardCharsets.UTF_8), 65536);
            assertEquals("sirikit.intents.custom.com.apple.siri.SiriTimeInternal.TimerIntentsExtension."
                    + action.intent(), intent.get("typeName"));
            assertTrue(json.contains("\"versioningHash\":" + action.version + ","));
            assertFalse(json.contains("allAvailableTargets"));
        }
    }

    @Test
    public void typedCommandsRoundTripWithoutPermittingArbitrarySiriCommands() {
        for (var action : NativeTimerIntentCodec.Action.values()) {
            String command = NativeTimerIntentCodec.command(request(action));
            assertEquals(request(action), NativeTimerIntentCodec.parseCommand(command));
            assertTrue(OperationalCommandPolicy.isAllowed(command));
            assertFalse(OperationalCommandPolicy.isAllowed(command + "\nERASE"));
        }
        String smuggled =
                NativeTimerIntentCodec.COMMAND
                        + java.util.Base64.getEncoder()
                                .encodeToString(
                                        AppleBinaryPropertyList.encode(
                                                Map.of(
                                                        "action",
                                                        "SEARCH",
                                                        "$class",
                                                        "StartRemoteRequest")));
        assertFalse(OperationalCommandPolicy.isAllowed(smuggled));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.DELETE, null, 0, null));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.CREATE, null, Double.NaN, null));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.CREATE, null, 1, "\ud800"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.SEARCH, TARGET, 0, null));
    }

    @Test
    public void labelsCannotChangeTheIntentStructure() {
        String label = "Tea \"hot\" \\ café ☕\nready";
        var request =
                new NativeTimerIntentCodec.Request(
                        NativeTimerIntentCodec.Action.CREATE, null, 1.5, label);
        var command =
                (Map<?, ?>)
                        ClockIntentEnvelope.decode(NativeTimerIntentCodec.encode(REQUEST, request));
        var json =
                (Map<?, ?>)
                        BoundedJson.decode(
                                ((String) command.get("jsonEncodedIntent"))
                                        .getBytes(StandardCharsets.UTF_8),
                                65536);
        var parameters = (Map<?, ?>) json.get("parameters");
        assertEquals(label, ((Map<?, ?>) parameters.get("label")).get("spokenPhrase"));
        assertEquals(1.5, parameters.get("durationNumber"));
    }

    @Test
    public void localMatchedAndUnmatchedRecordsAreDecodedWithoutRevealingThemInLogs() {
        var request = request(NativeTimerIntentCodec.Action.SEARCH);
        String timer = timer(TARGET.toString(), true);
        var result =
                NativeTimerIntentCodec.reply(
                                REQUEST,
                                request,
                                response(
                                        REQUEST,
                                        "Search",
                                        "Success",
                                        "{\"unmatchedTimers\":[" + timer + "]}"))
                        .orElseThrow();
        assertTrue(result.success());
        assertEquals(1, result.timers().size());
        assertEquals(TARGET, result.timers().get(0).identifier());
        assertEquals("paused", result.timers().get(0).state());
        assertFalse(result.toString().contains(TARGET.toString()));
        assertFalse(result.timers().get(0).toString().contains("Bridge fixture"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST,
                                request,
                                response(
                                        REQUEST,
                                        "Search",
                                        "Success",
                                        "{\"unmatchedTimers\":["
                                                + timer(TARGET.toString(), false)
                                                + "]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST,
                                request,
                                response(
                                        REQUEST,
                                        "Search",
                                        "Success",
                                        "{\"matchedTimers\":["
                                                + timer
                                                + "],\"unmatchedTimers\":["
                                                + timer
                                                + "]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST,
                                request,
                                response(
                                        REQUEST,
                                        "Search",
                                        "Success",
                                        "{\"unknownTimerList\":[" + timer + "]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST,
                                request,
                                response(
                                        REQUEST,
                                        "Search",
                                        "Success",
                                        "{\"unmatchedTimers\":["
                                                + timer.replace("\"default\"", "\"unsupported\"")
                                                + "]}")));
    }

    @Test
    public void emptyRepliesRemainUnknownAndNonemptyResultsRequireTheExactRequestAndAction() {
        var pause = request(NativeTimerIntentCodec.Action.PAUSE);
        assertTrue(NativeTimerIntentCodec.reply(REQUEST, pause, new byte[0]).isEmpty());
        String change = "{\"pausedTimers\":[{\"identifier\":\"" + TARGET + "\"}]}";
        var result =
                NativeTimerIntentCodec.reply(
                                REQUEST, pause, response(REQUEST, "Pause", "Success", change))
                        .orElseThrow();
        assertEquals(List.of(TARGET), result.changed());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                UUID.randomUUID(),
                                pause,
                                response(REQUEST, "Pause", "Success", change)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST, pause, response(REQUEST, "Resume", "Success", change)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeTimerIntentCodec.reply(
                                REQUEST,
                                pause,
                                response(
                                        REQUEST,
                                        "Pause",
                                        "Success",
                                        "{\"pausedTimers\":[{\"identifier\":\""
                                                + UUID.randomUUID()
                                                + "\"}]}")));
        assertFalse(
                NativeTimerIntentCodec.reply(
                                REQUEST, pause, response(REQUEST, "Pause", "Failure", "{}"))
                        .orElseThrow()
                        .success());
    }

    @Test
    public void onlyOwnedCurrentTimerRepliesReachApplicationIpcAfterTransportCompletion() {
        var tracker = new OperationalRequestTracker(4, ignored -> {});
        UUID epoch = tracker.newEpoch();
        var request =
                new BridgeCommandCodec.Request(
                        REQUEST,
                        epoch,
                        1000,
                        NativeTimerIntentCodec.command(
                                request(NativeTimerIntentCodec.Action.SEARCH)));
        assertTrue(tracker.accept(request, 10, () -> true));
        tracker.idsQueued(request, NativeTimerIntentCodec.TOPIC, "owned-message", 0);
        assertTrue(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 20));
        tracker.appResponse(NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 21);
        assertTrue(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 22));
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "other-message", 0, true, 22));
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 5, true, 22));
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, false, 22));
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 1000));
        tracker.disconnect();
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 23));
        tracker.newEpoch();
        assertFalse(
                tracker.isClockResponse(
                        NativeTimerIntentCodec.TOPIC, "owned-message", 0, true, 23));
        UUID nextEpoch = tracker.newEpoch();
        var other =
                new BridgeCommandCodec.Request(
                        UUID.randomUUID(), nextEpoch, 1000, "REQUEST_DEVICE_ABOUT");
        assertTrue(tracker.accept(other, 10, () -> true));
        tracker.idsQueued(other, NativeTimerIntentCodec.TOPIC, "not-a-timer", 0);
        assertFalse(
                tracker.isClockResponse(NativeTimerIntentCodec.TOPIC, "not-a-timer", 0, true, 22));
    }

    private static String timer(String id, boolean local) {
        return "{\"identifier\":\""
                + id
                + "\",\"label\":\"Bridge"
                + " fixture\",\"duration\":180,\"remainingTime\":108,\"state\":\"paused\",\"type\":\"default\",\"device\":{\"isRespondingDevice\":"
                + local
                + "}}";
    }

    private static byte[] response(UUID id, String verb, String status, String properties) {
        String json =
                "{\"typeName\":\"sirikit.intents.custom.com.apple.siri.SiriTimeTimerInternal."
                        + verb
                        + "TimerIntentResponse\",\"status\":\""
                        + status
                        + "\",\"properties\":"
                        + properties
                        + "}";
        byte[] plist =
                AppleBinaryPropertyList.encode(
                        Map.of(
                                "$class",
                                "HandleIntentCompleted",
                                "$group",
                                "com.apple.ace.command.assistant.intent",
                                "refId",
                                id.toString(),
                                "jsonEncodedIntentResponse",
                                json));
        return ClockIntentEnvelope.encode(plist);
    }
}
