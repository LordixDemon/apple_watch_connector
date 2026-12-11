package dev.applewatchandroid.bridge;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Supported Health Connect quantities projected from verified Watch observations. */
final class HealthSampleProjection {
    enum Kind { HEART_RATE, STEPS, WALKING_DISTANCE, ACTIVE_ENERGY, RESTING_HEART_RATE }

    record Sample(UUID id, Kind kind, long start, long end, double value) {
        @Override public String toString() { return "Received Health sample (values withheld)"; }
    }

    private final String build;
    private final long now;
    private final Map<UUID, Sample> samples = new HashMap<>();
    private final Set<UUID> seen = new HashSet<>();
    private final Set<UUID> excluded = new HashSet<>();

    HealthSampleProjection(String build, long now) {
        this.build = build;
        this.now = now;
    }

    void add(HealthObservationRecord record) {
        String recordKind = record.kind();
        if (!"QUANTITY".equals(recordKind) && !"DELETED".equals(recordKind)) return;
        var header = record.header();
        UUID id = header.uuid();
        if (!seen.add(id) || "DELETED".equals(recordKind)) {
            excluded.add(id);
            samples.remove(id);
            return;
        }
        var definition = record.definition(build);
        if (definition == null) return;
        Kind kind = switch (definition.identifier()) {
            case "HKQuantityTypeIdentifierHeartRate" -> Kind.HEART_RATE;
            case "HKQuantityTypeIdentifierRestingHeartRate" -> Kind.RESTING_HEART_RATE;
            case "HKQuantityTypeIdentifierStepCount" -> Kind.STEPS;
            case "HKQuantityTypeIdentifierDistanceWalkingRunning" -> Kind.WALKING_DISTANCE;
            case "HKQuantityTypeIdentifierActiveEnergyBurned" -> Kind.ACTIVE_ENERGY;
            default -> null;
        };
        Double nativeValue = record.canonicalValue();
        if (kind == null || nativeValue == null || !Double.isFinite(nativeValue)) return;

        String unit = switch (kind) {
            case HEART_RATE, RESTING_HEART_RATE -> "count/s";
            case STEPS -> "count";
            case WALKING_DISTANCE -> "m";
            case ACTIVE_ENERGY -> "kcal";
        };
        if (!unit.equals(definition.canonicalUnit())) return;
        boolean rate = kind == Kind.HEART_RATE || kind == Kind.RESTING_HEART_RATE;
        double value = rate ? nativeValue * 60 : nativeValue;
        long start = unixMillis(header.startReferenceSeconds()), end = unixMillis(header.endReferenceSeconds());
        if (start < 978307200000L || end < start || end > now + 300_000 || value < 0
                || rate && (value <= 0 || value > 300) || !rate && start == end
                || kind == Kind.STEPS && (value != Math.rint(value) || value > 1_000_000)) return;
        samples.put(id, new Sample(id, kind, start, end, value));
    }

    static long unixMillis(double seconds) {
        double millis = (seconds + 978307200d) * 1000d;
        return Double.isFinite(millis) && millis >= 0 && millis <= Long.MAX_VALUE ? Math.round(millis) : -1;
    }

    List<Sample> samples() {
        var ordered = new java.util.ArrayList<>(samples.values());
        ordered.sort(Comparator.comparingLong(Sample::end).thenComparing(Sample::id));
        return List.copyOf(ordered);
    }

    Set<UUID> excluded() { return Set.copyOf(excluded); }
}
