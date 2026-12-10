package dev.applewatchandroid.bridge;

import java.util.*;

/**
 * Pair-scoped links and a write-ahead creation record. SENT is recovered by reading, never
 * replayed.
 */
final class TimerMirrorLedger {
    static final int MAX_BYTES = 256 * 1024;

    enum Phase {
        DELETE_OLD,
        PREPARED,
        SENT
    }

    record Link(AndroidTimerPreferences.Timer phone, NativeTimerIntentCodec.Timer watch) {}

    static final class Pending {
        final boolean toWatch;
        final AndroidTimerPreferences.Timer phone;
        final NativeTimerIntentCodec.Timer watch;
        final String oldTarget;
        Phase phase;
        List<String> before = List.of();
        String candidate = "";
        boolean rejected;

        Pending(
                AndroidTimerPreferences.Timer phone,
                NativeTimerIntentCodec.Timer watch,
                String oldTarget) {
            if ((phone == null) == (watch == null)) throw invalid();
            this.toWatch = phone != null;
            this.phone = phone;
            this.watch = watch;
            this.oldTarget = oldTarget;
            phase = oldTarget.isEmpty() ? Phase.PREPARED : Phase.DELETE_OLD;
        }

        String label() {
            return toWatch ? phone.label() : watch.label();
        }

        double seconds() {
            return toWatch ? phone.remaining() / 1000.0 : watch.remaining();
        }

        boolean manual() {
            return toWatch && phone.id() == -1;
        }

        @Override
        public String toString() {
            return "PendingTimer[details withheld]";
        }
    }

    final UUID pair;
    final Map<Integer, Link> links = new LinkedHashMap<>();
    Pending pending;

    TimerMirrorLedger(UUID pair) {
        this.pair = Objects.requireNonNull(pair);
    }

    byte[] encode() {
        if (links.size() > 100) throw invalid();
        var values = new LinkedHashMap<String, Object>();
        values.put("version", 1L);
        values.put("pair", pair.toString());
        var records = new ArrayList<Object>();
        for (var link : links.values())
            records.add(List.of(phone(link.phone()), watch(link.watch())));
        values.put("links", records);
        if (pending != null) {
            var p = new LinkedHashMap<String, Object>();
            p.put("toWatch", pending.toWatch);
            p.put("source", pending.toWatch ? phone(pending.phone) : watch(pending.watch));
            p.put("old", pending.oldTarget);
            p.put("phase", pending.phase.name());
            p.put("before", pending.before);
            p.put("candidate", pending.candidate);
            p.put("rejected", pending.rejected);
            values.put("pending", p);
        }
        byte[] result = AppleBinaryPropertyList.encode(values);
        if (result.length > MAX_BYTES) {
            Arrays.fill(result, (byte) 0);
            throw invalid();
        }
        return result;
    }

    static TimerMirrorLedger decode(UUID pair, byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES) throw invalid();
        Object value = AppleBinaryPropertyList.decode(bytes);
        try {
            Map<?, ?> root = map(value);
            if (!Long.valueOf(1).equals(root.get("version"))
                    || !pair.toString().equals(root.get("pair"))
                    || !Set.of("version", "pair", "links", "pending").containsAll(root.keySet()))
                throw invalid();
            var result = new TimerMirrorLedger(pair);
            var watchIds = new HashSet<UUID>();
            for (Object record : list(root.get("links"))) {
                var entry = list(record);
                if (entry.size() != 2) throw invalid();
                var phone = phone(list(entry.get(0)));
                var watch = watch(list(entry.get(1)));
                if (result.links.put(phone.id(), new Link(phone, watch)) != null
                        || !watchIds.add(watch.identifier())) throw invalid();
            }
            if (root.containsKey("pending")) {
                var p = map(root.get("pending"));
                if (!p.keySet()
                                .equals(
                                        Set.of(
                                                "toWatch",
                                                "source",
                                                "old",
                                                "phase",
                                                "before",
                                                "candidate",
                                                "rejected"))
                        || !(p.get("toWatch") instanceof Boolean toWatch)
                        || !(p.get("rejected") instanceof Boolean rejected)) throw invalid();
                String old = text(p.get("old"));
                var source = list(p.get("source"));
                var pending =
                        new Pending(
                                toWatch ? phone(source, true) : null,
                                toWatch ? null : watch(source),
                                old);
                pending.phase = Phase.valueOf(text(p.get("phase")));
                pending.candidate = text(p.get("candidate"));
                pending.rejected = rejected;
                var before = new ArrayList<String>();
                for (Object id : list(p.get("before"))) {
                    String s = text(id);
                    target(s, toWatch);
                    if (before.contains(s)) throw invalid();
                    before.add(s);
                }
                pending.before = List.copyOf(before);
                if (!old.isEmpty()) target(old, toWatch);
                if (!pending.candidate.isEmpty()) target(pending.candidate, toWatch);
                result.pending = pending;
            }
            return result;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(value);
        }
    }

    private static List<Object> phone(AndroidTimerPreferences.Timer p) {
        return List.of(
                (long) p.id(),
                (long) p.state(),
                p.length(),
                p.total(),
                p.remaining(),
                p.label(),
                p.revision());
    }

    private static AndroidTimerPreferences.Timer phone(List<?> value) {
        return phone(value, false);
    }

    private static AndroidTimerPreferences.Timer phone(List<?> value, boolean pending) {
        if (value.size() != 7) throw invalid();
        long id = integer(value.get(0)),
                state = integer(value.get(1)),
                length = integer(value.get(2)),
                total = integer(value.get(3)),
                remaining = integer(value.get(4));
        String label = text(value.get(5)), revision = text(value.get(6));
        if (id < (pending ? -1 : 0)
                || id > Integer.MAX_VALUE
                || state < 1
                || state > 5
                || length < 1
                || length > 366 * 86400000L
                || total < 0
                || total > 366 * 86400000L
                || remaining < 0
                || remaining > 366 * 86400000L
                || label.length() > 256
                || !revision.matches("[0-9a-f]{64}")) throw invalid();
        return new AndroidTimerPreferences.Timer(
                (int) id, (int) state, length, total, remaining, label, revision);
    }

    private static List<Object> watch(NativeTimerIntentCodec.Timer w) {
        return List.of(
                w.identifier().toString(), w.label(), w.duration(), w.remaining(), w.state());
    }

    private static NativeTimerIntentCodec.Timer watch(List<?> value) {
        if (value.size() != 5) throw invalid();
        String id = text(value.get(0)), label = text(value.get(1)), state = text(value.get(4));
        target(id, true);
        double duration = number(value.get(2)), remaining = number(value.get(3));
        if (label.length() > 256
                || duration < 0
                || duration > 366 * 86400.0
                || Math.abs(remaining) > 366 * 86400.0
                || !Set.of("unknown", "running", "paused", "stopped", "expired", "firing")
                        .contains(state)) throw invalid();
        return new NativeTimerIntentCodec.Timer(
                UUID.fromString(id), label, duration, remaining, state);
    }

    private static void target(String id, boolean watch) {
        if (watch) {
            if (!id.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))
                throw invalid();
            UUID.fromString(id);
        } else {
            if (!id.matches("0|[1-9][0-9]{0,9}")) throw invalid();
            try {
                Integer.parseInt(id);
            } catch (NumberFormatException e) {
                throw invalid();
            }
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

    private static String text(Object value) {
        if (value instanceof String s && s.length() <= 1024) return s;
        throw invalid();
    }

    private static long integer(Object value) {
        if (value instanceof Long n) return n;
        throw invalid();
    }

    private static double number(Object value) {
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid timer mirror ledger");
    }
}
