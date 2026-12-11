package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Shared wall-clock fields. Repeat bits run Monday through Sunday. */
record AlarmValue(int hour, int minute, int days, boolean enabled, String label) {
    AlarmValue {
        if (hour < 0
                || hour > 23
                || minute < 0
                || minute > 59
                || days < 0
                || days > 127
                || label == null
                || label.length() > 256
                || !StandardCharsets.UTF_8.newEncoder().canEncode(label))
            throw new IllegalArgumentException("Invalid alarm fields");
    }

    Map<String, Object> fields() {
        return Map.of(
                "hour",
                (long) hour,
                "minute",
                (long) minute,
                "days",
                (long) days,
                "enabled",
                enabled,
                "label",
                label);
    }

    static AlarmValue read(Object object) {
        if (!(object instanceof Map<?, ?> m)
                || !m.keySet().equals(Set.of("hour", "minute", "days", "enabled", "label"))
                || !(m.get("enabled") instanceof Boolean enabled)
                || !(m.get("label") instanceof String label))
            throw new IllegalArgumentException("Invalid alarm fields");
        return new AlarmValue(
                integer(m.get("hour")),
                integer(m.get("minute")),
                integer(m.get("days")),
                enabled,
                label);
    }

    static int integer(Object object) {
        if (!(object instanceof Number n)
                || !Double.isFinite(n.doubleValue())
                || n.doubleValue() != n.intValue())
            throw new IllegalArgumentException("Invalid alarm number");
        return n.intValue();
    }

    @Override
    public String toString() {
        return "AlarmValue[details withheld]";
    }
}
