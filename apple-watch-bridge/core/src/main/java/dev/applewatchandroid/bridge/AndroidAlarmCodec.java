package dev.applewatchandroid.bridge;

import java.util.*;

/**
 * Root-local exact-ID alarm operations. Writes require the revision observed before the operation.
 */
final class AndroidAlarmCodec {
    static final String COMMAND = "ANDROID_ALARM_V1:",
            TOPIC = "dev.applewatchandroid.bridge.alarm-control",
            OUTPUT = "CLOCK_ALARM_RESULT:";

    enum Action {
        READ,
        CREATE,
        UPDATE,
        DELETE
    }

    record Alarm(long id, AlarmValue value, String revision, boolean firing, boolean ringing) {
        Alarm {
            if (id < 0 || value == null || revision == null || !revision.matches("[0-9a-f]{64}")
                    || (ringing && !firing))
                throw invalid();
        }

        Alarm(long id, AlarmValue value, String revision, boolean firing) {
            this(id, value, revision, firing, firing);
        }

        @Override
        public String toString() {
            return "AndroidAlarm[details withheld]";
        }
    }

    record Request(Action action, long id, AlarmValue value, String expected) {
        Request {
            if (action == null
                    || ((action == Action.READ || action == Action.CREATE) ? id != -1 : id < 0)
                    || (action == Action.CREATE || action == Action.UPDATE) != (value != null)
                    || (action == Action.UPDATE || action == Action.DELETE) != (expected != null))
                throw invalid();
            if (expected != null && !expected.matches("[0-9a-f]{64}")) throw invalid();
        }

        @Override
        public String toString() {
            return "AndroidAlarmRequest[details withheld]";
        }
    }

    record Reply(boolean success, List<Alarm> alarms) {}

    static String command(Request r) {
        return COMMAND + Base64.getEncoder().encodeToString(encode(r));
    }

    static byte[] encode(Request r) {
        var m = new LinkedHashMap<String, Object>();
        m.put("action", r.action.name());
        m.put("id", r.id);
        if (r.value != null) m.put("value", r.value.fields());
        if (r.expected != null) m.put("expected", r.expected);
        return AppleBinaryPropertyList.encode(m);
    }

    static Request parseCommand(String line) {
        if (line == null || !line.startsWith(COMMAND) || line.length() > 6000) throw invalid();
        byte[] bytes = Base64.getDecoder().decode(line.substring(COMMAND.length()));
        try {
            return decode(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Request decode(byte[] bytes) {
        if (bytes == null || bytes.length > 4096) throw invalid();
        Object value = AppleBinaryPropertyList.decode(bytes);
        try {
            if (!(value instanceof Map<?, ?> m)
                    || !(m.get("action") instanceof String action)
                    || !(m.get("id") instanceof Long id)
                    || m.containsKey("expected") && !(m.get("expected") instanceof String))
                throw invalid();
            var r =
                    new Request(
                            Action.valueOf(action),
                            id,
                            m.containsKey("value") ? AlarmValue.read(m.get("value")) : null,
                            m.containsKey("expected") ? (String) m.get("expected") : null);
            if (m.size() != 2 + (r.value == null ? 0 : 1) + (r.expected == null ? 0 : 1))
                throw invalid();
            return r;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    private static final Set<String> ALARM_KEYS_V1 = Set.of("id", "value", "revision", "firing");
    private static final Set<String> ALARM_KEYS_V2 =
            Set.of("id", "value", "revision", "firing", "ringing");

    static byte[] result(Reply r) {
        if (r.alarms.size() > 100) throw invalid();
        var rows = new ArrayList<Object>();
        for (var a : r.alarms)
            rows.add(
                    Map.of(
                            "id",
                            a.id,
                            "value",
                            a.value.fields(),
                            "revision",
                            a.revision,
                            "firing",
                            a.firing,
                            "ringing",
                            a.ringing));
        return AppleBinaryPropertyList.encode(Map.of("success", r.success, "alarms", rows));
    }

    static Reply result(byte[] bytes) {
        if (bytes == null || bytes.length > 65536) throw invalid();
        Object value = AppleBinaryPropertyList.decode(bytes);
        try {
            if (!(value instanceof Map<?, ?> m)
                    || !m.keySet().equals(Set.of("success", "alarms"))
                    || !(m.get("success") instanceof Boolean ok)
                    || !(m.get("alarms") instanceof List<?> rows)
                    || rows.size() > 100) throw invalid();
            var alarms = new ArrayList<Alarm>();
            var ids = new HashSet<Long>();
            for (Object row : rows) {
                if (!(row instanceof Map<?, ?> a)
                        || !(a.keySet().equals(ALARM_KEYS_V1) || a.keySet().equals(ALARM_KEYS_V2))
                        || !(a.get("id") instanceof Long id)
                        || !(a.get("revision") instanceof String rev)
                        || !(a.get("firing") instanceof Boolean firing)
                        || (a.containsKey("ringing") && !(a.get("ringing") instanceof Boolean))
                        || !ids.add(id)) throw invalid();
                boolean ringing = a.containsKey("ringing") ? (Boolean) a.get("ringing") : firing;
                alarms.add(new Alarm(id, AlarmValue.read(a.get("value")), rev, firing, ringing));
            }
            return new Reply(ok, List.copyOf(alarms));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    static byte[] receipt(BridgeCommandCodec.Request r, byte[] result) {
        if (result.length > 65536) throw invalid();
        return AppleBinaryPropertyList.encode(
                Map.of(
                        "request",
                        r.id().toString(),
                        "epoch",
                        r.epoch().toString(),
                        "result",
                        result));
    }

    static Reply receipt(byte[] payload, UUID request, UUID epoch) {
        if (payload.length > 66560) throw invalid();
        Object value = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(value instanceof Map<?, ?> m)
                    || !m.keySet().equals(Set.of("request", "epoch", "result"))
                    || !request.toString().equals(m.get("request"))
                    || !epoch.toString().equals(m.get("epoch"))
                    || !(m.get("result") instanceof byte[] bytes)) throw invalid();
            return result(bytes);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes)
            out.append("0123456789abcdef".charAt((b & 255) >>> 4))
                    .append("0123456789abcdef".charAt(b & 15));
        return out.toString();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid local alarm operation");
    }
}
