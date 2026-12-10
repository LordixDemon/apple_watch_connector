package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Watch 21S71 native AlarmIntentsExtension. Sleep alarms are never synchronized. */
final class NativeAlarmIntentCodec {
    static final String COMMAND = "NATIVE_ALARM_V1:", TOPIC = NativeTimerIntentCodec.TOPIC;
    private static final String EXT = "com.apple.siri.SiriTimeInternal.AlarmIntentsExtension",
            GROUP = "com.apple.ace.command.assistant.intent";
    private static final List<String> DAYS =
            List.of("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday");

    enum Action {
        SEARCH("SearchAlarmIntent", "9471793933456929253"),
        CREATE("CreateAlarmIntent", "6616629561030917261"),
        ENABLE("ChangeAlarmStatusIntent", "3087849563407530270"),
        DISABLE("ChangeAlarmStatusIntent", "3087849563407530270"),
        TIME("UpdateAlarmIntent", "10985320643980595624"),
        LABEL("UpdateAlarmIntent", "10985320643980595624"),
        DELETE("DeleteAlarmIntent", "7933795124400904293");
        final String intent, version;

        Action(String intent, String version) {
            this.intent = intent;
            this.version = version;
        }
    }

    record Request(Action action, String target, AlarmValue value) {
        Request {
            if (action == null
                    || (action == Action.CREATE || action == Action.SEARCH) != (target == null)
                    || (action == Action.CREATE || action == Action.TIME || action == Action.LABEL)
                            != (value != null)) throw invalid();
            if (target != null) identifier(target);
        }

        @Override
        public String toString() {
            return "NativeAlarmRequest[details withheld]";
        }
    }

    record Alarm(String id, AlarmValue value, boolean firing) {
        @Override
        public String toString() {
            return "NativeAlarm[details withheld]";
        }
    }

    record Reply(boolean success, List<Alarm> alarms, List<String> changed) {}

    static String command(Request r) {
        var m = new LinkedHashMap<String, Object>();
        m.put("action", r.action.name());
        if (r.target != null) m.put("target", r.target);
        if (r.value != null) m.put("value", r.value.fields());
        byte[] bytes = AppleBinaryPropertyList.encode(m);
        try {
            return COMMAND + Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Request parseCommand(String line) {
        if (line == null || !line.startsWith(COMMAND) || line.length() > 6000) throw invalid();
        byte[] bytes = Base64.getDecoder().decode(line.substring(COMMAND.length()));
        Object decoded = null;
        try {
            if (bytes.length > 4096) throw invalid();
            decoded = AppleBinaryPropertyList.decode(bytes);
            if (!(decoded instanceof Map<?, ?> m) || !(m.get("action") instanceof String action))
                throw invalid();
            var r =
                    new Request(
                            Action.valueOf(action),
                            m.containsKey("target") ? identifier(m.get("target")) : null,
                            m.containsKey("value") ? AlarmValue.read(m.get("value")) : null);
            if (m.size() != 1 + (r.target == null ? 0 : 1) + (r.value == null ? 0 : 1))
                throw invalid();
            return r;
        } finally {
            Arrays.fill(bytes, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static byte[] commandPayload(UUID id, String line) {
        return encode(id, parseCommand(line));
    }

    static byte[] encode(UUID id, Request r) {
        String parameters;
        if (r.action == Action.SEARCH)
            parameters =
                    "\"alarmSearch\":{\"alarmSearchStatus\":\"unknown\",\"alarmReferenceType\":\"all\",\"includeSleepAlarm\":false,\"period\":\"unknown\"},\"alarmSearchType\":\"find\"";
        else if (r.action == Action.CREATE)
            parameters =
                    "\"time\":"
                            + time(r.value)
                            + ",\"label\":"
                            + quote(r.value.label())
                            + ",\"isMeridianInferred\":false,\"repeatSchedule\":"
                            + days(r.value.days());
        else if (r.action == Action.TIME)
            parameters =
                    "\"alarm\":{\"identifier\":"
                            + quote(r.target)
                            + "},\"operation\":\"updateTime\",\"proposedTime\":"
                            + time(r.value)
                            + ",\"proposedMeridiemSetByUser\":true,\"proposedRecurrence\":"
                            + days(r.value.days());
        else if (r.action == Action.LABEL)
            parameters =
                    "\"alarm\":{\"identifier\":"
                            + quote(r.target)
                            + "},\"operation\":\"updateLabel\",\"proposedLabel\":"
                            + quote(r.value.label());
        else
            parameters =
                    "\"alarms\":[{\"identifier\":"
                            + quote(r.target)
                            + "}]"
                            + (r.action == Action.DELETE
                                    ? ""
                                    : ",\"operation\":\""
                                            + (r.action == Action.ENABLE ? "enable" : "disable")
                                            + "\",\"handleSilently\":true");
        String json =
                "{\"metadata\":{\"launchId\":\""
                        + (r.action == Action.SEARCH
                                ? "com.apple.mobilealarm"
                                : "com.apple.mobiletimer")
                        + "\",\"nanoLaunchId\":\"com.apple.NanoAlarm\",\"systemExtensionBundleId\":\""
                        + EXT
                        + "\",\"categoryVerb\":\"Do\",\"versioningHash\":"
                        + r.action.version
                        + "},\"typeName\":\"sirikit.intents.custom."
                        + EXT
                        + "."
                        + r.action.intent
                        + "\",\"parameters\":{"
                        + parameters
                        + "}}";
        var m = new LinkedHashMap<String, Object>();
        m.put("$class", r.action == Action.SEARCH ? "ResolveIntentSlot" : "HandleIntent");
        m.put("$group", GROUP);
        m.put("appId", "com.apple.NanoAlarm");
        m.put("aceId", id.toString().toUpperCase(Locale.ROOT));
        m.put("jsonEncodedIntent", json);
        if (r.action == Action.SEARCH) m.put("intentSlotKeyPath", "alarms");
        byte[] bytes = AppleBinaryPropertyList.encode(m);
        try {
            return ClockIntentEnvelope.encode(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Optional<Reply> reply(UUID id, Request r, byte[] payload) {
        if (payload == null || payload.length > 65536) throw invalid();
        if (payload.length == 0) return Optional.empty();
        Object decoded = null;
        try {
            decoded = ClockIntentEnvelope.decode(payload);
            Map<?, ?> ace = map(decoded);
            if (!id.toString().equalsIgnoreCase(text(ace.get("refId"), 36))
                    || !GROUP.equals(ace.get("$group"))
                    || !(r.action == Action.SEARCH
                                    ? "ResolveIntentSlotCompleted"
                                    : "HandleIntentCompleted")
                            .equals(ace.get("$class"))) throw invalid();
            String json =
                    text(
                            ace.get(
                                    r.action == Action.SEARCH
                                            ? "jsonEncodedIntentSlotResolutionResult"
                                            : "jsonEncodedIntentResponse"),
                            65536);
            Map<?, ?> result =
                    map(BoundedJson.decode(json.getBytes(StandardCharsets.UTF_8), 65536));
            var alarms = new ArrayList<Alarm>();
            var changed = new ArrayList<String>();
            if (r.action == Action.SEARCH) {
                List<?> rows = list(result.get("resolutionResults"));
                if (rows.isEmpty()) throw invalid();
                for (Object row : rows) {
                    Map<?, ?> item = map(row);
                    if (!"alarms".equals(item.get("keyPath"))) throw invalid();
                    if ("Unsupported".equals(item.get("status"))
                            && "notFound".equals(item.get("reason"))
                            && rows.size() == 1)
                        return Optional.of(new Reply(true, List.of(), List.of()));
                    if (!"Success".equals(item.get("status")))
                        return Optional.of(new Reply(false, List.of(), List.of()));
                    Map<?, ?> v = map(item.get("value"));
                    if (v.containsKey("sleepAlarmAttribute")) continue;
                    Alarm alarm = alarm(v);
                    if (alarms.stream().anyMatch(x -> x.id.equals(alarm.id))) throw invalid();
                    alarms.add(alarm);
                }
                return Optional.of(new Reply(true, List.copyOf(alarms), List.of()));
            }
            if (!Set.of(
                            "sirikit.intents.custom.com.apple.siri.SiriTimeAlarmInternal."
                                    + r.action.intent
                                    + "Response",
                            "sirikit.intents.custom." + EXT + "." + r.action.intent + "Response")
                    .contains(result.get("typeName"))) throw invalid();
            boolean success = "Success".equals(result.get("status"));
            if (success && r.action == Action.CREATE) {
                Map<?, ?> v = map(map(result.get("properties")).get("createdAlarm"));
                if (v.containsKey("sleepAlarmAttribute")) throw invalid();
                Alarm alarm = alarm(v);
                alarms.add(alarm);
                changed.add(alarm.id);
            }
            return Optional.of(new Reply(success, List.copyOf(alarms), List.copyOf(changed)));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static Alarm alarm(Map<?, ?> m) {
        String id = identifier(m.get("identifier"));
        Map<?, ?> date = map(m.get("dateTime"));
        int days = 0;
        if (m.containsKey("repeatSchedule"))
            for (Object row : list(m.get("repeatSchedule"))) {
                int bit = DAYS.indexOf(text(map(row).get("repeatSchedule"), 16));
                if (bit < 0 || (days & (1 << bit)) != 0) throw invalid();
                days |= 1 << bit;
            }
        if (!(m.get("enabled") instanceof Boolean enabled)
                || !(m.get("firing") instanceof Boolean firing)) throw invalid();
        return new Alarm(
                id,
                new AlarmValue(
                        AlarmValue.integer(date.get("hour")),
                        AlarmValue.integer(date.get("minute")),
                        days,
                        enabled,
                        m.containsKey("label") ? text(m.get("label"), 256) : ""),
                firing);
    }

    static String identifier(Object v) {
        String id = text(v, 64);
        if (!id.matches(
                "x-apple-clock:alarm\\?id=[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}"))
            throw invalid();
        return id;
    }

    private static String days(int mask) {
        var values = new ArrayList<String>();
        for (int i = 0; i < 7; i++)
            if ((mask & (1 << i)) != 0)
                values.add("{\"repeatSchedule\":" + quote(DAYS.get(i)) + "}");
        return "[" + String.join(",", values) + "]";
    }

    private static String time(AlarmValue v) {
        return "{\"hour\":" + v.hour() + ",\"minute\":" + v.minute() + "}";
    }

    private static Map<?, ?> map(Object v) {
        if (v instanceof Map<?, ?> m) return m;
        throw invalid();
    }

    private static List<?> list(Object v) {
        if (v instanceof List<?> l && l.size() <= 100) return l;
        throw invalid();
    }

    private static String text(Object v, int n) {
        if (v instanceof String s
                && s.length() <= n
                && StandardCharsets.UTF_8.newEncoder().canEncode(s)) return s;
        throw invalid();
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 32) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid native alarm intent");
    }
}
