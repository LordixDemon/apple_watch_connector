package dev.applewatchandroid.bridge;

import java.util.ArrayList;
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

    record SeriesPoint(long timestampMs, double value) {
        @Override public String toString() { return "Received Health series point (values withheld)"; }
    }

    record Sample(UUID id, Kind kind, long start, long end, double value, List<SeriesPoint> points) {
        Sample {
            points = points == null ? List.of() : List.copyOf(points);
        }

        Sample(UUID id, Kind kind, long start, long end, double value) {
            this(id, kind, start, end, value, List.of());
        }

        @Override public String toString() { return "Received Health sample (values withheld)"; }
    }

    private record ExtractedSeries(List<SeriesPoint> points, Double latestValue) { }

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
        if (kind == null) return;

        String expectedCanonicalUnit = switch (kind) {
            case HEART_RATE -> "count/s";
            case RESTING_HEART_RATE -> "count/min";
            case STEPS -> "count";
            case WALKING_DISTANCE -> "m";
            case ACTIVE_ENERGY -> "kcal";
        };
        if (!expectedCanonicalUnit.equals(definition.canonicalUnit())) return;

        boolean rate = kind == Kind.HEART_RATE || kind == Kind.RESTING_HEART_RATE;
        long start = unixMillis(header.startReferenceSeconds()), end = unixMillis(header.endReferenceSeconds());
        if (start < 978307200000L || end < start || end > now + 300_000 || (!rate && start == end)) return;

        List<SeriesPoint> points = List.of();
        Double resolvedValue = null;

        Double canonical = record.canonicalValue();
        if (canonical != null && Double.isFinite(canonical)) {
            resolvedValue = convertUnit(kind, canonical, expectedCanonicalUnit);
        } else {
            Double original = record.originalValue();
            if (original != null && Double.isFinite(original)) {
                String unit = record.originalUnit() != null ? record.originalUnit() : expectedCanonicalUnit;
                resolvedValue = convertUnit(kind, original, unit);
            }
        }

        if (kind == Kind.HEART_RATE) {
            var extracted = extractHeartRateSeries(record.quantitySeriesData(), expectedCanonicalUnit, start, end);
            if (!extracted.points.isEmpty()) {
                points = extracted.points;
            }
            if (resolvedValue == null) {
                resolvedValue = extracted.latestValue;
            }
        } else if (resolvedValue == null) {
            Double seriesValue = switch (kind) {
                case STEPS, WALKING_DISTANCE, ACTIVE_ENERGY ->
                        extractCumulativeSeriesSum(record.quantitySeriesData(), start, end);
                case RESTING_HEART_RATE ->
                        extractRestingHeartRateSeriesValue(record.quantitySeriesData(), expectedCanonicalUnit, start, end);
                case HEART_RATE -> null;
            };
            if (seriesValue != null && Double.isFinite(seriesValue)) {
                resolvedValue = kind == Kind.RESTING_HEART_RATE
                        ? seriesValue
                        : convertUnit(kind, seriesValue, expectedCanonicalUnit);
            }
        }

        if (resolvedValue == null || !Double.isFinite(resolvedValue)) return;
        double value = resolvedValue;
        if (value < 0
                || rate && !isValidBpm(value)
                || kind == Kind.STEPS && (value != Math.rint(value) || value > 1_000_000)) return;
        samples.put(id, new Sample(id, kind, start, end, value, points));
    }

    private static boolean isValidBpm(double bpm) {
        if (!Double.isFinite(bpm) || bpm <= 0.0 || bpm > 300.0) return false;
        long rounded = Math.round(bpm);
        return rounded >= 1L && rounded <= 300L;
    }

    private static long datumTimestampMs(HealthObservationRecord.SeriesDatum datum, long start, long end) {
        Double startRef = datum.startReferenceSeconds();
        Double endRef = datum.endReferenceSeconds();
        long startMs = -1L;
        if (startRef != null) {
            if (!Double.isFinite(startRef)) return -1L;
            startMs = unixMillis(startRef);
            if (startMs < start || startMs > end) return -1L;
        }
        if (endRef != null) {
            if (!Double.isFinite(endRef)) return -1L;
            long endMs = unixMillis(endRef);
            if (endMs < start || endMs > end) return -1L;
            if (startMs != -1L && startMs > endMs) return -1L;
            return endMs;
        }
        return startMs;
    }

    private static ExtractedSeries extractHeartRateSeries(
            List<HealthObservationRecord.SeriesDatum> series, String canonicalUnit, long start, long end) {
        if (series.isEmpty()) return new ExtractedSeries(List.of(), null);
        var validPoints = new ArrayList<SeriesPoint>(series.size());
        Double lastValidScalar = null;
        for (var datum : series) {
            Double rawVal = datum.value();
            if (rawVal == null || !Double.isFinite(rawVal)) continue;
            Double bpm = convertUnit(Kind.HEART_RATE, rawVal, canonicalUnit);
            if (bpm == null || !isValidBpm(bpm)) continue;
            if (datum.endReferenceSeconds() == null && datum.startReferenceSeconds() == null) {
                lastValidScalar = bpm;
                continue;
            }
            long tsMs = datumTimestampMs(datum, start, end);
            if (tsMs < 0L) continue;
            validPoints.add(new SeriesPoint(tsMs, bpm));
        }
        if (!validPoints.isEmpty()) {
            validPoints.sort(Comparator.comparingLong(SeriesPoint::timestampMs));
            var deduped = new ArrayList<SeriesPoint>(validPoints.size());
            for (var pt : validPoints) {
                if (!deduped.isEmpty() && deduped.get(deduped.size() - 1).timestampMs() == pt.timestampMs()) {
                    deduped.set(deduped.size() - 1, pt);
                } else {
                    deduped.add(pt);
                }
            }
            return new ExtractedSeries(List.copyOf(deduped), deduped.get(deduped.size() - 1).value());
        }
        return new ExtractedSeries(List.of(), lastValidScalar);
    }

    private static Double extractCumulativeSeriesSum(
            List<HealthObservationRecord.SeriesDatum> series, long start, long end) {
        if (series.isEmpty()) return null;
        double sum = 0.0;
        for (var datum : series) {
            Double rawVal = datum.value();
            if (rawVal == null || !Double.isFinite(rawVal) || rawVal < 0.0) return null;
            if (datum.endReferenceSeconds() != null || datum.startReferenceSeconds() != null) {
                if (datumTimestampMs(datum, start, end) < 0L) return null;
            }
            sum += rawVal;
            if (!Double.isFinite(sum)) return null;
        }
        return sum;
    }

    private static Double extractRestingHeartRateSeriesValue(
            List<HealthObservationRecord.SeriesDatum> series, String canonicalUnit, long start, long end) {
        if (series.isEmpty()) return null;
        long latestTs = Long.MIN_VALUE;
        Double latestTimedBpm = null;
        Double lastUntimedBpm = null;
        for (var datum : series) {
            Double rawVal = datum.value();
            if (rawVal == null || !Double.isFinite(rawVal)) continue;
            Double bpm = convertUnit(Kind.RESTING_HEART_RATE, rawVal, canonicalUnit);
            if (bpm == null || !isValidBpm(bpm)) continue;
            if (datum.endReferenceSeconds() == null && datum.startReferenceSeconds() == null) {
                lastUntimedBpm = bpm;
                continue;
            }
            long tsMs = datumTimestampMs(datum, start, end);
            if (tsMs < 0L) continue;
            if (tsMs >= latestTs) {
                latestTs = tsMs;
                latestTimedBpm = bpm;
            }
        }
        return latestTimedBpm != null ? latestTimedBpm : lastUntimedBpm;
    }

    private static Double convertUnit(Kind kind, double rawValue, String unit) {
        if (unit == null || !Double.isFinite(rawValue)) return null;
        return switch (kind) {
            case HEART_RATE, RESTING_HEART_RATE -> switch (unit) {
                case "count/s" -> rawValue * 60.0;
                case "count/min" -> rawValue;
                default -> null;
            };
            case STEPS -> "count".equals(unit) ? rawValue : null;
            case WALKING_DISTANCE -> switch (unit) {
                case "m" -> rawValue;
                case "km" -> rawValue * 1000.0;
                case "mi" -> rawValue * 1609.344;
                case "yd" -> rawValue * 0.9144;
                case "ft" -> rawValue * 0.3048;
                case "in" -> rawValue * 0.0254;
                case "cm" -> rawValue / 100.0;
                default -> null;
            };
            case ACTIVE_ENERGY -> switch (unit) {
                case "kcal" -> rawValue;
                case "cal" -> rawValue / 1000.0;
                case "kJ" -> rawValue / 4.184;
                case "J" -> rawValue / 4184.0;
                default -> null;
            };
        };
    }

    static long unixMillis(double seconds) {
        double millis = (seconds + 978307200d) * 1000d;
        return Double.isFinite(millis) && millis >= 0 && millis <= Long.MAX_VALUE ? Math.round(millis) : -1;
    }

    List<Sample> samples() {
        var ordered = new ArrayList<>(samples.values());
        ordered.sort(Comparator.comparingLong(Sample::end).thenComparing(Sample::id));
        return List.copyOf(ordered);
    }

    Set<UUID> excluded() { return Set.copyOf(excluded); }
}
