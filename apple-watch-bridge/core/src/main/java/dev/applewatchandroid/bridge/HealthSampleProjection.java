package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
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
    static final double BLOOD_GLUCOSE_MG_DL_PER_MMOL_L = 18.015588;
    static final double MAX_BLOOD_GLUCOSE_MMOL_L = 50.0;

    enum Kind {
        HEART_RATE,
        STEPS,
        /** Covers all Watch cumulative distance types (walking/running, cycling, swimming, wheelchair, snow/water/skating) mapped to DistanceRecord. */
        WALKING_DISTANCE,
        ACTIVE_ENERGY,
        RESTING_HEART_RATE,
        OXYGEN_SATURATION,
        RESPIRATORY_RATE,
        VO2_MAX,
        FLOORS_CLIMBED,
        BODY_TEMPERATURE,
        BASAL_BODY_TEMPERATURE,
        BODY_MASS,
        HEIGHT,
        BODY_FAT,
        LEAN_BODY_MASS,
        HYDRATION,
        WHEELCHAIR_PUSHES,
        POWER,
        SPEED,
        CYCLING_CADENCE,
        BLOOD_GLUCOSE
    }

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

    record BloodPressure(UUID id, UUID systolicId, UUID diastolicId, long start, long end,
                         double systolic, double diastolic) {
        @Override public String toString() { return "Watch blood pressure (values withheld)"; }
    }

    private record ExtractedSeries(List<SeriesPoint> points, Double latestValue) { }
    private record BpWindow(long start, long end) { }
    private record BpReading(UUID id, long start, long end, Double mmHg) { }

    private final String build;
    private final long now;
    private final Map<UUID, Sample> samples = new HashMap<>();
    private final Map<UUID, BpReading> bpSystolic = new HashMap<>();
    private final Map<UUID, BpReading> bpDiastolic = new HashMap<>();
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
            bpSystolic.remove(id);
            bpDiastolic.remove(id);
            return;
        }
        var definition = record.definition(build);
        if (definition == null) return;
        if ("HKQuantityTypeIdentifierBloodPressureSystolic".equals(definition.identifier())
                || "HKQuantityTypeIdentifierBloodPressureDiastolic".equals(definition.identifier())) {
            addBloodPressureComponent(id, definition, record);
            return;
        }
        Kind kind = switch (definition.identifier()) {
            case "HKQuantityTypeIdentifierHeartRate" -> Kind.HEART_RATE;
            case "HKQuantityTypeIdentifierRestingHeartRate" -> Kind.RESTING_HEART_RATE;
            case "HKQuantityTypeIdentifierStepCount" -> Kind.STEPS;
            case "HKQuantityTypeIdentifierDistanceWalkingRunning",
                 "HKQuantityTypeIdentifierDistanceCycling",
                 "HKQuantityTypeIdentifierDistanceSwimming",
                 "HKQuantityTypeIdentifierDistanceWheelchair",
                 "HKQuantityTypeIdentifierDistanceDownhillSnowSports",
                 "HKQuantityTypeIdentifierDistancePaddleSports",
                 "HKQuantityTypeIdentifierDistanceRowing",
                 "HKQuantityTypeIdentifierDistanceCrossCountrySkiing",
                 "HKQuantityTypeIdentifierDistanceSkatingSports" -> Kind.WALKING_DISTANCE;
            case "HKQuantityTypeIdentifierActiveEnergyBurned" -> Kind.ACTIVE_ENERGY;
            case "HKQuantityTypeIdentifierOxygenSaturation" -> Kind.OXYGEN_SATURATION;
            case "HKQuantityTypeIdentifierRespiratoryRate" -> Kind.RESPIRATORY_RATE;
            case "HKQuantityTypeIdentifierVO2Max" -> Kind.VO2_MAX;
            case "HKQuantityTypeIdentifierFlightsClimbed" -> Kind.FLOORS_CLIMBED;
            case "HKQuantityTypeIdentifierBodyTemperature" -> Kind.BODY_TEMPERATURE;
            case "HKQuantityTypeIdentifierBasalBodyTemperature" -> Kind.BASAL_BODY_TEMPERATURE;
            case "HKQuantityTypeIdentifierBodyMass" -> Kind.BODY_MASS;
            case "HKQuantityTypeIdentifierHeight" -> Kind.HEIGHT;
            case "HKQuantityTypeIdentifierBodyFatPercentage" -> Kind.BODY_FAT;
            case "HKQuantityTypeIdentifierLeanBodyMass" -> Kind.LEAN_BODY_MASS;
            case "HKQuantityTypeIdentifierDietaryWater" -> Kind.HYDRATION;
            case "HKQuantityTypeIdentifierPushCount" -> Kind.WHEELCHAIR_PUSHES;
            case "HKQuantityTypeIdentifierRunningPower",
                 "HKQuantityTypeIdentifierCyclingPower" -> Kind.POWER;
            case "HKQuantityTypeIdentifierWalkingSpeed",
                 "HKQuantityTypeIdentifierRunningSpeed",
                 "HKQuantityTypeIdentifierCyclingSpeed",
                 "HKQuantityTypeIdentifierRowingSpeed",
                 "HKQuantityTypeIdentifierCrossCountrySkiingSpeed",
                 "HKQuantityTypeIdentifierPaddleSportsSpeed" -> Kind.SPEED;
            case "HKQuantityTypeIdentifierCyclingCadence" -> Kind.CYCLING_CADENCE;
            case "HKQuantityTypeIdentifierBloodGlucose" -> Kind.BLOOD_GLUCOSE;
            default -> null;
        };
        if (kind == null) return;

        String expectedCanonicalUnit = switch (kind) {
            case HEART_RATE, RESPIRATORY_RATE -> "count/s";
            case RESTING_HEART_RATE, CYCLING_CADENCE -> "count/min";
            case STEPS, FLOORS_CLIMBED, WHEELCHAIR_PUSHES -> "count";
            case WALKING_DISTANCE, HEIGHT -> "m";
            case ACTIVE_ENERGY -> "kcal";
            case OXYGEN_SATURATION, BODY_FAT -> "%";
            case VO2_MAX -> "ml/(kg*min)";
            case BODY_TEMPERATURE, BASAL_BODY_TEMPERATURE -> "degC";
            case BODY_MASS, LEAN_BODY_MASS -> "kg";
            case HYDRATION -> "mL";
            case POWER -> "W";
            case SPEED -> "m/s";
            case BLOOD_GLUCOSE -> "mg/dL";
        };
        if (!expectedCanonicalUnit.equals(definition.canonicalUnit())) return;

        boolean cumulative = isCumulative(kind);
        long start = unixMillis(header.startReferenceSeconds()), end = unixMillis(header.endReferenceSeconds());
        if (start < 978307200000L || end < start || end > now + 300_000 || (cumulative && start == end)) return;

        List<SeriesPoint> points = List.of();
        Double resolvedValue = null;

        Double canonical = record.canonicalValue();
        if (canonical != null && Double.isFinite(canonical)) {
            resolvedValue = convertUnit(kind, canonical, expectedCanonicalUnit, true);
        } else {
            Double original = record.originalValue();
            if (original != null && Double.isFinite(original)) {
                String unit = record.originalUnit() != null ? record.originalUnit() : expectedCanonicalUnit;
                resolvedValue = convertUnit(kind, original, unit, false);
            }
        }

        if (isSeries(kind)) {
            var extracted = extractSeriesPoints(kind, record.quantitySeriesData(), expectedCanonicalUnit, start, end);
            if (!extracted.points.isEmpty()) {
                points = extracted.points;
            }
            if (resolvedValue == null) {
                resolvedValue = extracted.latestValue;
            }
        } else if (resolvedValue == null) {
            if (cumulative) {
                Double seriesSum = extractCumulativeSeriesSum(record.quantitySeriesData(), start, end);
                if (seriesSum != null && Double.isFinite(seriesSum)) {
                    resolvedValue = convertUnit(kind, seriesSum, expectedCanonicalUnit, true);
                }
            } else {
                resolvedValue = extractLatestSeriesValue(kind, record.quantitySeriesData(), expectedCanonicalUnit, start, end);
            }
        }

        if (resolvedValue == null || !isValidValue(kind, resolvedValue)) return;
        samples.put(id, new Sample(id, kind, start, end, resolvedValue, points));
    }

    private static boolean isCumulative(Kind kind) {
        return switch (kind) {
            case STEPS, WALKING_DISTANCE, ACTIVE_ENERGY, FLOORS_CLIMBED, HYDRATION, WHEELCHAIR_PUSHES -> true;
            default -> false;
        };
    }

    private static boolean isSeries(Kind kind) {
        return switch (kind) {
            case HEART_RATE, POWER, SPEED, CYCLING_CADENCE -> true;
            default -> false;
        };
    }

    private static boolean isValidBpm(double bpm) {
        if (!Double.isFinite(bpm) || bpm <= 0.0 || bpm > 300.0) return false;
        long rounded = Math.round(bpm);
        return rounded >= 1L && rounded <= 300L;
    }

    private static boolean isValidValue(Kind kind, double value) {
        if (!Double.isFinite(value)) return false;
        return switch (kind) {
            case HEART_RATE, RESTING_HEART_RATE -> isValidBpm(value);
            case STEPS -> value >= 0.0 && value <= 1_000_000.0 && value == Math.rint(value);
            case WALKING_DISTANCE -> value > 0.0 && value <= 1_000_000.0;
            case ACTIVE_ENERGY -> value >= 0.0 && value <= 1_000_000.0;
            case OXYGEN_SATURATION, BODY_FAT -> value > 0.0 && value <= 100.0;
            case RESPIRATORY_RATE -> value > 0.0 && value <= 120.0;
            // Android Health Connect Vo2MaxRecord enforces [0.0, 100.0] mL/(kg*min).
            case VO2_MAX -> value > 0.0 && value <= 100.0;
            case FLOORS_CLIMBED -> value > 0.0 && value <= 10_000.0;
            case BODY_TEMPERATURE, BASAL_BODY_TEMPERATURE -> value >= 25.0 && value <= 45.0;
            case BODY_MASS, LEAN_BODY_MASS -> value > 0.0 && value <= 500.0;
            case HEIGHT -> value > 0.2 && value <= 3.0;
            case HYDRATION -> value > 0.0 && value <= 20_000.0;
            case WHEELCHAIR_PUSHES -> value > 0.0 && value <= 1_000_000.0 && value == Math.rint(value);
            case POWER -> value >= 0.0 && value <= 5_000.0;
            case SPEED -> value >= 0.0 && value <= 100.0;
            case CYCLING_CADENCE -> value >= 0.0 && value <= 300.0;
            // Android Health Connect BloodGlucoseRecord enforces [0.0, 50.0] mmol/L (~900.78 mg/dL).
            case BLOOD_GLUCOSE -> value > 0.0 && (value / BLOOD_GLUCOSE_MG_DL_PER_MMOL_L) <= MAX_BLOOD_GLUCOSE_MMOL_L;
        };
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

    private static ExtractedSeries extractSeriesPoints(
            Kind kind, List<HealthObservationRecord.SeriesDatum> series, String canonicalUnit, long start, long end) {
        if (series.isEmpty()) return new ExtractedSeries(List.of(), null);
        var validPoints = new ArrayList<SeriesPoint>(series.size());
        Double lastValidScalar = null;
        for (var datum : series) {
            Double rawVal = datum.value();
            if (rawVal == null || !Double.isFinite(rawVal)) continue;
            Double converted = convertUnit(kind, rawVal, canonicalUnit, true);
            if (converted == null || !isValidValue(kind, converted)) continue;
            if (datum.endReferenceSeconds() == null && datum.startReferenceSeconds() == null) {
                lastValidScalar = converted;
                continue;
            }
            long tsMs = datumTimestampMs(datum, start, end);
            if (tsMs < 0L) continue;
            validPoints.add(new SeriesPoint(tsMs, converted));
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

    private static Double extractLatestSeriesValue(
            Kind kind, List<HealthObservationRecord.SeriesDatum> series, String canonicalUnit, long start, long end) {
        if (series.isEmpty()) return null;
        long latestTs = Long.MIN_VALUE;
        Double latestTimed = null;
        Double lastUntimed = null;
        for (var datum : series) {
            Double rawVal = datum.value();
            if (rawVal == null || !Double.isFinite(rawVal)) continue;
            Double converted = convertUnit(kind, rawVal, canonicalUnit, true);
            if (converted == null || !isValidValue(kind, converted)) continue;
            if (datum.endReferenceSeconds() == null && datum.startReferenceSeconds() == null) {
                lastUntimed = converted;
                continue;
            }
            long tsMs = datumTimestampMs(datum, start, end);
            if (tsMs < 0L) continue;
            if (tsMs >= latestTs) {
                latestTs = tsMs;
                latestTimed = converted;
            }
        }
        return latestTimed != null ? latestTimed : lastUntimed;
    }

    private static Double convertUnit(Kind kind, double rawValue, String unit, boolean fromCanonical) {
        if (unit == null || !Double.isFinite(rawValue)) return null;
        return switch (kind) {
            case HEART_RATE, RESTING_HEART_RATE, RESPIRATORY_RATE, CYCLING_CADENCE -> switch (unit) {
                case "count/s" -> rawValue * 60.0;
                case "count/min" -> rawValue;
                default -> null;
            };
            case STEPS, FLOORS_CLIMBED, WHEELCHAIR_PUSHES -> "count".equals(unit) ? rawValue : null;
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
            case OXYGEN_SATURATION, BODY_FAT -> {
                if (!"%".equals(unit)) yield null;
                yield fromCanonical
                        ? rawValue * 100.0
                        : ((rawValue >= 0.0 && rawValue <= 1.0) ? rawValue * 100.0 : rawValue);
            }
            case VO2_MAX -> ("ml/(kg*min)".equals(unit) || "mL/(kg*min)".equals(unit)) ? rawValue : null;
            case BODY_TEMPERATURE, BASAL_BODY_TEMPERATURE -> switch (unit) {
                case "degC" -> rawValue;
                case "degF" -> (rawValue - 32.0) * 5.0 / 9.0;
                default -> null;
            };
            case BODY_MASS, LEAN_BODY_MASS -> switch (unit) {
                case "kg" -> rawValue;
                case "lb" -> rawValue * 0.45359237;
                case "g" -> rawValue / 1000.0;
                default -> null;
            };
            case HEIGHT -> switch (unit) {
                case "m" -> rawValue;
                case "cm" -> rawValue / 100.0;
                case "ft" -> rawValue * 0.3048;
                case "in" -> rawValue * 0.0254;
                default -> null;
            };
            case HYDRATION -> switch (unit) {
                case "mL" -> rawValue;
                case "L" -> rawValue * 1000.0;
                case "fl_oz_us" -> rawValue * 29.5735295625;
                default -> null;
            };
            case POWER -> switch (unit) {
                case "W" -> rawValue;
                case "kW" -> rawValue * 1000.0;
                default -> null;
            };
            case SPEED -> switch (unit) {
                case "m/s" -> rawValue;
                case "km/hr", "km/h" -> rawValue / 3.6;
                case "mi/hr", "mi/h" -> rawValue * 0.44704;
                default -> null;
            };
            case BLOOD_GLUCOSE -> switch (unit) {
                case "mg/dL" -> rawValue;
                case "mmol/L", "mmol<180.15588000005408>/L" -> rawValue * BLOOD_GLUCOSE_MG_DL_PER_MMOL_L;
                default -> null;
            };
        };
    }

    static long unixMillis(double seconds) {
        double millis = (seconds + 978307200d) * 1000d;
        return Double.isFinite(millis) && millis >= 0 && millis <= Long.MAX_VALUE ? Math.round(millis) : -1;
    }

    private void addBloodPressureComponent(
            UUID id, NativeHealthTypeCatalog.Definition definition, HealthObservationRecord record) {
        if (!"mmHg".equals(definition.canonicalUnit())) return;
        var header = record.header();
        long start = unixMillis(header.startReferenceSeconds());
        long end = unixMillis(header.endReferenceSeconds());
        if (start < 978307200000L || end < start || end > now + 300_000) return;
        Double mmHg = null;
        Double canonical = record.canonicalValue();
        if (canonical != null && Double.isFinite(canonical)) {
            mmHg = canonical;
        } else {
            Double original = record.originalValue();
            if (original != null && Double.isFinite(original)) {
                String unit = record.originalUnit();
                if (unit == null || "mmHg".equals(unit)) {
                    mmHg = original;
                }
            }
        }
        BpReading reading = new BpReading(id, start, end, mmHg);
        if ("HKQuantityTypeIdentifierBloodPressureSystolic".equals(definition.identifier())) {
            bpSystolic.put(id, reading);
        } else {
            bpDiastolic.put(id, reading);
        }
    }

    List<BloodPressure> bloodPressures() {
        var sysByWindow = new HashMap<BpWindow, List<BpReading>>();
        for (var reading : bpSystolic.values()) {
            sysByWindow.computeIfAbsent(new BpWindow(reading.start, reading.end), ignored -> new ArrayList<>())
                    .add(reading);
        }
        var diaByWindow = new HashMap<BpWindow, List<BpReading>>();
        for (var reading : bpDiastolic.values()) {
            diaByWindow.computeIfAbsent(new BpWindow(reading.start, reading.end), ignored -> new ArrayList<>())
                    .add(reading);
        }
        var paired = new ArrayList<BloodPressure>();
        for (var entry : sysByWindow.entrySet()) {
            var sysList = entry.getValue();
            var diaList = diaByWindow.get(entry.getKey());
            if (sysList.size() != 1 || diaList == null || diaList.size() != 1) continue;
            BpReading sys = sysList.get(0);
            BpReading dia = diaList.get(0);
            if (sys.mmHg == null || dia.mmHg == null) continue;
            double systolic = sys.mmHg;
            double diastolic = dia.mmHg;
            if (!Double.isFinite(systolic) || !Double.isFinite(diastolic)
                    || systolic < 20.0 || systolic > 300.0
                    || diastolic < 10.0 || diastolic > 200.0
                    || systolic <= diastolic) {
                continue;
            }
            UUID id = UUID.nameUUIDFromBytes(
                    ("AppleWatchBloodPressureV1/" + sys.id + "/" + dia.id).getBytes(StandardCharsets.US_ASCII));
            paired.add(new BloodPressure(id, sys.id, dia.id, sys.start, sys.end, systolic, diastolic));
        }
        paired.sort(Comparator.comparingLong(BloodPressure::end).thenComparing(BloodPressure::id));
        return List.copyOf(paired);
    }

    List<Sample> samples() {
        var ordered = new ArrayList<>(samples.values());
        ordered.sort(Comparator.comparingLong(Sample::end).thenComparing(Sample::id));
        return List.copyOf(ordered);
    }

    Set<UUID> excluded() { return Set.copyOf(excluded); }
}
