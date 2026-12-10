package dev.applewatchandroid.bridge;

import java.util.*;

/**
 * Pair-scoped links. Persist SENT before creating; an uncertain creation is recovered, never
 * replayed.
 */
final class AlarmMirrorLedger {
    record Link(long phone, String watch, AlarmValue previous) {}

    static final class Pending {
        final boolean toWatch;
        final String source, tag;
        final List<String> before;
        boolean sent;
        String candidate = "";

        Pending(boolean toWatch, String source, String tag, List<String> before) {
            this.toWatch = toWatch;
            this.source = source;
            this.tag = tag;
            this.before = List.copyOf(before);
        }
    }

    final UUID pair;
    final Map<Long, Link> links = new LinkedHashMap<>();
    Pending pending;

    AlarmMirrorLedger(UUID pair) {
        this.pair = Objects.requireNonNull(pair);
    }

    byte[] encode() {
        if (links.size() > 100) throw invalid();
        var root = new LinkedHashMap<String, Object>();
        root.put("version", 1L);
        root.put("pair", pair.toString());
        var rows = new ArrayList<Object>();
        for (var link : links.values())
            rows.add(
                    Map.of(
                            "phone",
                            link.phone,
                            "watch",
                            link.watch,
                            "previous",
                            link.previous.fields()));
        root.put("links", rows);
        if (pending != null)
            root.put(
                    "pending",
                    Map.of(
                            "toWatch",
                            pending.toWatch,
                            "source",
                            pending.source,
                            "tag",
                            pending.tag,
                            "before",
                            pending.before,
                            "sent",
                            pending.sent,
                            "candidate",
                            pending.candidate));
        byte[] bytes = AppleBinaryPropertyList.encode(root);
        if (bytes.length > 131072) throw invalid();
        return bytes;
    }

    static AlarmMirrorLedger decode(UUID pair, byte[] bytes) {
        if (bytes == null || bytes.length > 131072) throw invalid();
        Object value = AppleBinaryPropertyList.decode(bytes);
        try {
            Map<?, ?> root = map(value);
            if (!Long.valueOf(1).equals(root.get("version"))
                    || !pair.toString().equals(root.get("pair"))
                    || !Set.of("version", "pair", "links", "pending").containsAll(root.keySet()))
                throw invalid();
            var ledger = new AlarmMirrorLedger(pair);
            Set<String> watches = new HashSet<>();
            for (Object row : list(root.get("links"))) {
                Map<?, ?> m = map(row);
                if (!m.keySet().equals(Set.of("phone", "watch", "previous"))
                        || !(m.get("phone") instanceof Long id)
                        || id < 0) throw invalid();
                String watch = NativeAlarmIntentCodec.identifier(m.get("watch"));
                if (!watches.add(watch)
                        || ledger.links.put(
                                        id, new Link(id, watch, AlarmValue.read(m.get("previous"))))
                                != null) throw invalid();
            }
            if (root.containsKey("pending")) {
                Map<?, ?> m = map(root.get("pending"));
                if (!m.keySet()
                                .equals(
                                        Set.of(
                                                "toWatch",
                                                "source",
                                                "tag",
                                                "before",
                                                "sent",
                                                "candidate"))
                        || !(m.get("toWatch") instanceof Boolean toWatch)
                        || !(m.get("sent") instanceof Boolean sent)) throw invalid();
                String source = (String) m.get("source"),
                        tag = (String) m.get("tag"),
                        candidate = (String) m.get("candidate");
                target(source, !toWatch);
                if (!candidate.isEmpty()) target(candidate, toWatch);
                if (!tag.matches("Bridge alarm [0-9a-f-]{36}")) throw invalid();
                var before = new ArrayList<String>();
                for (Object id : list(m.get("before"))) {
                    if (!(id instanceof String text)) throw invalid();
                    target(text, toWatch);
                    if (before.contains(text)) throw invalid();
                    before.add(text);
                }
                ledger.pending = new Pending(toWatch, source, tag, before);
                ledger.pending.sent = sent;
                ledger.pending.candidate = candidate;
            }
            return ledger;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    enum Change {
        NONE,
        UNLINK,
        DELETE_PHONE,
        DELETE_WATCH,
        UPDATE_PHONE,
        UPDATE_WATCH
    }

    static Change decide(AlarmValue previous, AlarmValue phone, AlarmValue watch) {
        if (phone == null) return watch == null ? Change.UNLINK : Change.DELETE_WATCH;
        if (watch == null) return Change.DELETE_PHONE;
        if (!phone.equals(previous)) return phone.equals(watch) ? Change.NONE : Change.UPDATE_WATCH;
        return !watch.equals(previous) ? Change.UPDATE_PHONE : Change.NONE;
    }

    private static void target(String id, boolean watch) {
        if (id == null) throw invalid();
        if (watch) NativeAlarmIntentCodec.identifier(id);
        else {
            if (!id.matches("0|[1-9][0-9]{0,17}")) throw invalid();
            Long.parseLong(id);
        }
    }

    private static Map<?, ?> map(Object value) {
        if (value instanceof Map<?, ?> m) return m;
        throw invalid();
    }

    private static List<?> list(Object value) {
        if (value instanceof List<?> l && l.size() <= 100) return l;
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid alarm mirror checkpoint");
    }
}
