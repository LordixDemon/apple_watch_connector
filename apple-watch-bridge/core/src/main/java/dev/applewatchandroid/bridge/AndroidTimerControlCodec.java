package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Fixed local Clock service/API actions. An am exit code is not a timer-state receipt. */
final class AndroidTimerControlCodec {
    static final String COMMAND = "ANDROID_TIMER_V1:",
            TOPIC = "dev.applewatchandroid.bridge.timer-control";

    enum Action {
        CREATE,
        START,
        PAUSE,
        RESET,
        ADD_MINUTE
    }

    record Request(Action action, int id, int seconds, String label) {
        Request {
            if (action == null) throw invalid();
            if (action == Action.CREATE) {
                if (id != -1
                        || seconds < 1
                        || seconds > 366 * 86400
                        || label == null
                        || label.length() > 256
                        || !StandardCharsets.UTF_8.newEncoder().canEncode(label)) throw invalid();
            } else if (id < 0 || seconds != 0 || label != null) throw invalid();
        }

        @Override
        public String toString() {
            return "AndroidTimerControl[details withheld]";
        }
    }

    static String command(Request request) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("action", request.action().name());
        if (request.action() == Action.CREATE) {
            fields.put("seconds", (long) request.seconds());
            fields.put("label", request.label());
        } else fields.put("id", (long) request.id());
        byte[] bytes = AppleBinaryPropertyList.encode(fields);
        try {
            return COMMAND + Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Request parse(String command) {
        if (command == null || !command.startsWith(COMMAND) || command.length() > 6000)
            throw invalid();
        byte[] bytes = Base64.getDecoder().decode(command.substring(COMMAND.length()));
        Object value = null;
        try {
            if (bytes.length > 4096) throw invalid();
            value = AppleBinaryPropertyList.decode(bytes);
            if (!(value instanceof Map<?, ?> map) || !(map.get("action") instanceof String action))
                throw invalid();
            Action type = Action.valueOf(action);
            if (type == Action.CREATE) {
                if (!map.keySet().equals(Set.of("action", "seconds", "label"))
                        || !(map.get("seconds") instanceof Long seconds)
                        || seconds < 1
                        || seconds > Integer.MAX_VALUE
                        || !(map.get("label") instanceof String label)) throw invalid();
                return new Request(type, -1, Math.toIntExact(seconds), label);
            }
            if (!map.keySet().equals(Set.of("action", "id"))
                    || !(map.get("id") instanceof Long id)
                    || id > Integer.MAX_VALUE
                    || id < 0) throw invalid();
            return new Request(type, id.intValue(), 0, null);
        } finally {
            Arrays.fill(bytes, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    static List<String> arguments(Request request, String user) {
        return arguments(request, user, "com.android.deskclock");
    }

    static List<String> arguments(Request request, String user, String clockPackage) {
        if (user == null || !user.matches("0|[1-9][0-9]{0,8}")) throw invalid();
        if (!"com.android.deskclock".equals(clockPackage)
                && !"com.google.android.deskclock".equals(clockPackage)) {
            throw invalid();
        }
        if (request.action() == Action.CREATE) {
            if ("com.android.deskclock".equals(clockPackage)) {
                return List.of(
                        "/system/bin/am",
                        "start",
                        "--user",
                        user,
                        "--activity-no-animation",
                        "-n",
                        "com.android.deskclock/.HandleSetAlarmApiCalls",
                        "-a",
                        "android.intent.action.SET_TIMER",
                        "--ei",
                        "android.intent.extra.alarm.LENGTH",
                        Integer.toString(request.seconds()),
                        "--es",
                        "android.intent.extra.alarm.MESSAGE",
                        request.label(),
                        "--ez",
                        "android.intent.extra.alarm.SKIP_UI",
                        "true");
            }
            return List.of(
                    "/system/bin/am",
                    "start",
                    "--user",
                    user,
                    "--activity-no-animation",
                    "-p",
                    clockPackage,
                    "-a",
                    "android.intent.action.SET_TIMER",
                    "--ei",
                    "android.intent.extra.alarm.LENGTH",
                    Integer.toString(request.seconds()),
                    "--es",
                    "android.intent.extra.alarm.MESSAGE",
                    request.label(),
                    "--ez",
                    "android.intent.extra.alarm.SKIP_UI",
                    "true");
        }
        return List.of(
                "/system/bin/am",
                "startservice",
                "--user",
                user,
                "-n",
                clockPackage + "/com.android.deskclock.timer.TimerService",
                "-a",
                "com.android.deskclock.action."
                        + switch (request.action()) {
                            case START -> "START_TIMER";
                            case PAUSE -> "PAUSE_TIMER";
                            case RESET -> "RESET_TIMER";
                            case ADD_MINUTE -> "ADD_MINUTE_TIMER";
                            default -> throw invalid();
                        },
                "--ei",
                "com.android.deskclock.extra.TIMER_ID",
                Integer.toString(request.id()));
    }

    static byte[] result(BridgeCommandCodec.Request request, boolean dispatched) {
        return AppleBinaryPropertyList.encode(
                Map.of(
                        "request",
                        request.id().toString(),
                        "epoch",
                        request.epoch().toString(),
                        "dispatched",
                        dispatched));
    }

    static boolean result(byte[] payload, UUID request, UUID epoch) {
        if (payload == null || payload.length > 1024) throw invalid();
        Object value = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(value instanceof Map<?, ?> fields)
                    || !fields.keySet().equals(Set.of("request", "epoch", "dispatched"))
                    || !request.toString().equals(fields.get("request"))
                    || !epoch.toString().equals(fields.get("epoch"))
                    || !(fields.get("dispatched") instanceof Boolean dispatched)) throw invalid();
            return dispatched;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Android timer control");
    }
}
