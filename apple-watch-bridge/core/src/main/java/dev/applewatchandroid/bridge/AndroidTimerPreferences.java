package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** The installed AOSP Clock TimerModel preferences, in Android elapsed-realtime milliseconds. */
final class AndroidTimerPreferences {
    static final int RUNNING = 1, PAUSED = 2, EXPIRED = 3, RESET = 4, MISSED = 5;

    record Timer(
            int id,
            int state,
            long length,
            long total,
            long remaining,
            String label,
            String revision) {
        boolean active() {
            return remaining > 0 && (state == RUNNING || state == PAUSED);
        }

        @Override
        public String toString() {
            return "AndroidTimer[details withheld]";
        }
    }

    static List<Timer> decode(Map<String, Object> values, long elapsed) {
        if (elapsed < 0) throw invalid();
        Object raw = values.get("timers_list");
        if (raw == null) return List.of();
        if (!(raw instanceof Set<?> ids) || ids.size() > 100) throw invalid();
        List<Timer> result = new ArrayList<>();
        for (Object item : ids) {
            if (!(item instanceof String name) || !name.matches("0|[1-9][0-9]{0,9}"))
                throw invalid();
            int id;
            try {
                id = Integer.parseInt(name);
            } catch (NumberFormatException e) {
                throw invalid();
            }
            long rawState = number(values, "timer_state_" + name);
            if (rawState < 1 || rawState > 5) throw invalid();
            int state = (int) rawState;
            long length = number(values, "timer_setup_timet_" + name),
                    total = number(values, "timer_original_timet_" + name);
            long start = number(values, "timer_start_time_" + name),
                    left = number(values, "timer_time_left_" + name);
            Object label = values.get("timer_label_" + name);
            String text = label == null ? "" : label instanceof String s ? s : null;
            if (state < RUNNING
                    || state > MISSED
                    || length < 1
                    || length > 366 * 86400000L
                    || total < 0
                    || total > 366 * 86400000L
                    || Math.abs((double) left) > 366 * 86400000L
                    || text == null
                    || text.length() > 256
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw invalid();
            long remaining = left;
            if (state == RUNNING || state == EXPIRED || state == MISSED) {
                if (start < 0 || start > elapsed) throw invalid();
                remaining = left - (elapsed - start);
            }
            String revision;
            byte[] bytes =
                    AppleBinaryPropertyList.encode(
                            List.of((long) state, length, total, start, left, text));
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
                StringBuilder hash = new StringBuilder(64);
                for (byte n : digest)
                    hash.append(Character.forDigit((n >>> 4) & 15, 16))
                            .append(Character.forDigit(n & 15, 16));
                revision = hash.toString();
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
            result.add(new Timer(id, state, length, total, Math.max(0, remaining), text, revision));
        }
        result.sort(Comparator.comparingInt(Timer::id));
        return List.copyOf(result);
    }

    private static long number(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof Long n) return n;
        if (value instanceof Integer n) return n.longValue();
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Android Clock timers");
    }
}
