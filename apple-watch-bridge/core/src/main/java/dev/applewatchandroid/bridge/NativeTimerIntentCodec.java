package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Watch 21S71 modern TimerIntentsExtension. Empty replies require state reconciliation. */
final class NativeTimerIntentCodec {
    static final String TOPIC = IdsApplicationRoute.SIRI_DEVICE_SERVICE;
    static final int REQUEST_TYPE = 4, RESPONSE_TYPE = 0, MAX_BYTES = 64 * 1024;
    static final String COMMAND = "NATIVE_TIMER_V1:";
    private static final String EXTENSION = "com.apple.siri.SiriTimeInternal.TimerIntentsExtension";
    private static final String GROUP = "com.apple.ace.command.assistant.intent";
    private static final double MAX_SECONDS = 366 * 86400.0;

    enum Action {
        SEARCH("Search", 7466229947062676215L),
        CREATE("Create", 6627792292987970399L),
        PAUSE("Pause", 569502352838654082L),
        RESUME("Resume", 8831639454891899113L),
        DELETE("Delete", 4088469221458152710L);
        final String verb;
        final long version;

        Action(String verb, long version) {
            this.verb = verb;
            this.version = version;
        }

        String intent() {
            return verb + "TimerIntent";
        }
    }

    record Request(Action action, UUID target, double seconds, String label) {
        Request {
            if (action == null || !Double.isFinite(seconds)) throw invalid();
            if (label != null) text(label, 256);
            if (action == Action.CREATE) {
                if (target != null || seconds <= 0 || seconds > MAX_SECONDS) throw invalid();
            } else if (seconds != 0
                    || label != null
                    || (action == Action.SEARCH) != (target == null)) throw invalid();
        }

        @Override
        public String toString() {
            return "NativeTimerRequest[details withheld]";
        }
    }

    record Timer(UUID identifier, String label, double duration, double remaining, String state) {
        @Override
        public String toString() {
            return "NativeTimer[details withheld]";
        }
    }

    record Reply(String status, List<Timer> timers, List<UUID> changed) {
        boolean success() {
            return "Success".equals(status);
        }

        @Override
        public String toString() {
            return "NativeTimerReply[details withheld]";
        }
    }

    static String command(Request request) {
        if (request == null) throw invalid();
        var values = new LinkedHashMap<String, Object>();
        values.put("action", request.action().name());
        if (request.target() != null) values.put("target", request.target().toString());
        if (request.action() == Action.CREATE) {
            values.put("seconds", request.seconds());
            if (request.label() != null) values.put("label", request.label());
        }
        byte[] bytes = AppleBinaryPropertyList.encode(values);
        try {
            return COMMAND + java.util.Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Request parseCommand(String command) {
        if (command == null || !command.startsWith(COMMAND) || command.length() > 6000)
            throw invalid();
        byte[] bytes = java.util.Base64.getDecoder().decode(command.substring(COMMAND.length()));
        Object decoded = null;
        try {
            if (bytes.length > 4096) throw invalid();
            decoded = AppleBinaryPropertyList.decode(bytes);
            if (!(decoded instanceof Map<?, ?> values)
                    || !(values.get("action") instanceof String name)) throw invalid();
            Action action = Action.valueOf(name);
            Set<String> keys =
                    action == Action.SEARCH
                            ? Set.of("action")
                            : action == Action.CREATE
                                    ? values.containsKey("label")
                                            ? Set.of("action", "seconds", "label")
                                            : Set.of("action", "seconds")
                                    : Set.of("action", "target");
            if (!values.keySet().equals(keys)) throw invalid();
            return new Request(
                    action,
                    action == Action.SEARCH || action == Action.CREATE
                            ? null
                            : identifier(values.get("target")),
                    action == Action.CREATE ? number(values.get("seconds")) : 0,
                    values.containsKey("label") ? text(values.get("label"), 256) : null);
        } finally {
            Arrays.fill(bytes, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static byte[] commandPayload(UUID requestId, String command) {
        return encode(requestId, parseCommand(command));
    }

    static byte[] encode(UUID requestId, Request request) {
        if (requestId == null || request == null) throw invalid();
        Action action = request.action();
        String metadata =
                "\"launchId\":\"com.apple.mobiletimer\",\"nanoLaunchId\":\"com.apple.private.NanoTimer\","
                    + "\"systemExtensionBundleId\":\""
                        + EXTENSION
                        + "\",\"versioningHash\":"
                        + action.version
                        + ",\"categoryVerb\":\""
                        + (action == Action.SEARCH
                                ? "Find"
                                : action == Action.CREATE ? "Create" : "Do")
                        + "\"";
        if (action == Action.SEARCH || action == Action.CREATE)
            metadata += ",\"intentCategory\":\"CATEGORY_" + action.name() + "\"";
        String parameters;
        if (action == Action.SEARCH) parameters = "\"type\":\"unknown\",\"state\":\"unknown\"";
        else if (action == Action.CREATE) {
            parameters = "\"type\":\"default\",\"durationNumber\":" + request.seconds();
            if (request.label() != null && !request.label().isEmpty()) {
                String label = quote(request.label());
                parameters +=
                        ",\"label\":{\"spokenPhrase\":"
                                + label
                                + ",\"vocabularyIdentifier\":"
                                + label
                                + ",\"alternativeSpeakableMatches\":[]}";
            }
        } else
            parameters =
                    "\"targetTimer\":{\"identifier\":\""
                            + request.target().toString().toUpperCase(Locale.ROOT)
                            + "\",\"type\":\"unknown\",\"state\":\"unknown\"}";
        String json =
                "{\"metadata\":{"
                        + metadata
                        + "},\"parameters\":{"
                        + parameters
                        + "},\"typeName\":\"sirikit.intents.custom."
                        + EXTENSION
                        + "."
                        + action.intent()
                        + "\"}";
        byte[] plist =
                AppleBinaryPropertyList.encode(
                        Map.of(
                                "$class",
                                "HandleIntent",
                                "$group",
                                GROUP,
                                "appId",
                                "com.apple.private.NanoTimer",
                                "aceId",
                                requestId.toString().toUpperCase(Locale.ROOT),
                                "jsonEncodedIntent",
                                json));
        try {
            return ClockIntentEnvelope.encode(plist);
        } finally {
            Arrays.fill(plist, (byte) 0);
        }
    }

    /**
     * No application result in an empty IDS response; never infer that a mutation failed to apply.
     */
    static Optional<Reply> reply(UUID requestId, Request request, byte[] payload) {
        if (requestId == null || request == null || payload == null || payload.length > MAX_BYTES)
            throw invalid();
        if (payload.length == 0) return Optional.empty();
        Object decoded = null;
        try {
            decoded = ClockIntentEnvelope.decode(payload);
            if (!(decoded instanceof Map<?, ?> command)
                    || !"HandleIntentCompleted".equals(command.get("$class"))
                    || !GROUP.equals(command.get("$group"))
                    || !requestId.equals(identifier(command.get("refId")))) throw invalid();
            String json = text(command.get("jsonEncodedIntentResponse"), MAX_BYTES);
            Object value = BoundedJson.decode(json.getBytes(StandardCharsets.UTF_8), MAX_BYTES);
            if (!(value instanceof Map<?, ?> result)) throw invalid();
            String expected = request.action().intent() + "Response";
            if (!Set.of(
                            "sirikit.intents.custom.com.apple.siri.SiriTimeTimerInternal."
                                    + expected,
                            "sirikit.intents.custom." + EXTENSION + "." + expected)
                    .contains(result.get("typeName"))) throw invalid();
            String status = text(result.get("status"), 64);
            if (!status.matches("[A-Za-z]+")) throw invalid();
            if (!"Success".equals(status))
                return Optional.of(new Reply(status, List.of(), List.of()));
            Map<?, ?> properties =
                    result.get("properties") == null ? Map.of() : map(result.get("properties"));
            List<Timer> timers = new ArrayList<>();
            List<UUID> changed = new ArrayList<>();
            if (request.action() == Action.SEARCH) {
                if (!Set.of("matchedTimers", "unmatchedTimers", "remoteTimers")
                        .containsAll(properties.keySet())) throw invalid();
                if (!list(properties.get("remoteTimers")).isEmpty()) throw invalid();
                for (String key : List.of("matchedTimers", "unmatchedTimers"))
                    for (Object entry : list(properties.get(key))) {
                        Map<?, ?> timer = map(entry);
                        if (!"default".equals(timer.get("type"))
                                || !Boolean.TRUE.equals(
                                        map(timer.get("device")).get("isRespondingDevice")))
                            throw invalid();
                        UUID id = identifier(timer.get("identifier"));
                        if (changed.contains(id)) throw invalid();
                        changed.add(id);
                        double duration = number(timer.get("duration")),
                                remaining = number(timer.get("remainingTime"));
                        String state = text(timer.get("state"), 32);
                        if (duration < 0
                                || duration > MAX_SECONDS
                                || Math.abs(remaining) > MAX_SECONDS
                                || !Set.of(
                                                "unknown", "running", "paused", "stopped",
                                                "expired", "firing")
                                        .contains(state)) throw invalid();
                        timers.add(
                                new Timer(
                                        id,
                                        timer.containsKey("label")
                                                ? text(timer.get("label"), 256)
                                                : "",
                                        duration,
                                        remaining,
                                        state));
                    }
            } else {
                String key =
                        switch (request.action()) {
                            case CREATE -> "createdTimer";
                            case PAUSE -> "pausedTimers";
                            case RESUME -> "resumedTimers";
                            case DELETE -> "deletedTimers";
                            default -> throw invalid();
                        };
                List<?> records =
                        request.action() == Action.CREATE
                                ? properties.get(key) == null
                                        ? List.of()
                                        : List.of(properties.get(key))
                                : list(properties.get(key));
                for (Object entry : records) {
                    UUID id = identifier(map(entry).get("identifier"));
                    if (changed.contains(id)
                            || request.target() != null && !request.target().equals(id))
                        throw invalid();
                    changed.add(id);
                }
                if (changed.size() > 1) throw invalid();
            }
            return Optional.of(new Reply(status, List.copyOf(timers), List.copyOf(changed)));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static Map<?, ?> map(Object value) {
        if (value instanceof Map<?, ?> result) return result;
        throw invalid();
    }

    private static List<?> list(Object value) {
        if (value == null) return List.of();
        if (value instanceof List<?> result && result.size() <= 100) return result;
        throw invalid();
    }

    private static double number(Object value) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue()))
            throw invalid();
        return number.doubleValue();
    }

    private static UUID identifier(Object value) {
        String text = text(value, 36);
        if (!text.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw invalid();
        return UUID.fromString(text);
    }

    private static String text(Object value, int limit) {
        if (!(value instanceof String text)
                || text.length() > limit
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw invalid();
        return text;
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid native timer intent");
    }
}
