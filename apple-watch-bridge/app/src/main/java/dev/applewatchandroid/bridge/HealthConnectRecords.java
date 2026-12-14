package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord;
import android.health.connect.datatypes.BasalBodyTemperatureRecord;
import android.health.connect.datatypes.BloodGlucoseRecord;
import android.health.connect.datatypes.BloodPressureRecord;
import android.health.connect.datatypes.BodyFatRecord;
import android.health.connect.datatypes.BodyTemperatureMeasurementLocation;
import android.health.connect.datatypes.BodyTemperatureRecord;
import android.health.connect.datatypes.CyclingPedalingCadenceRecord;
import android.health.connect.datatypes.Device;
import android.health.connect.datatypes.DistanceRecord;
import android.health.connect.datatypes.ExerciseRoute;
import android.health.connect.datatypes.ExerciseSessionRecord;
import android.health.connect.datatypes.ExerciseSessionType;
import android.health.connect.datatypes.FloorsClimbedRecord;
import android.health.connect.datatypes.HeartRateRecord;
import android.health.connect.datatypes.HeightRecord;
import android.health.connect.datatypes.HydrationRecord;
import android.health.connect.datatypes.LeanBodyMassRecord;
import android.health.connect.datatypes.MealType;
import android.health.connect.datatypes.MenstruationFlowRecord;
import android.health.connect.datatypes.Metadata;
import android.health.connect.datatypes.OxygenSaturationRecord;
import android.health.connect.datatypes.PowerRecord;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.RespiratoryRateRecord;
import android.health.connect.datatypes.RestingHeartRateRecord;
import android.health.connect.datatypes.SleepSessionRecord;
import android.health.connect.datatypes.SpeedRecord;
import android.health.connect.datatypes.StepsRecord;
import android.health.connect.datatypes.Vo2MaxRecord;
import android.health.connect.datatypes.WeightRecord;
import android.health.connect.datatypes.WheelchairPushesRecord;
import android.health.connect.datatypes.units.BloodGlucose;
import android.health.connect.datatypes.units.Energy;
import android.health.connect.datatypes.units.Length;
import android.health.connect.datatypes.units.Mass;
import android.health.connect.datatypes.units.Percentage;
import android.health.connect.datatypes.units.Power;
import android.health.connect.datatypes.units.Pressure;
import android.health.connect.datatypes.units.Temperature;
import android.health.connect.datatypes.units.Velocity;
import android.health.connect.datatypes.units.Volume;

import java.time.Instant;
import java.util.List;

/** Maps received Watch observations into platform Health Connect records (API 34+). */
@TargetApi(34)
final class HealthConnectRecords {
    private HealthConnectRecords() { }

    static Metadata watchMetadata(String clientId, long version, boolean active) {
        return new Metadata.Builder().setClientRecordId(clientId).setClientRecordVersion(version)
                .setDevice(new Device.Builder().setManufacturer("Apple").setModel("Apple Watch")
                        .setType(Device.DEVICE_TYPE_WATCH).build())
                .setRecordingMethod(active ? Metadata.RECORDING_METHOD_ACTIVELY_RECORDED
                        : Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED).build();
    }

    static void validateQuantity(HealthSampleProjection.Sample sample) {
        if (sample.end() < sample.start()) {
            throw new IllegalArgumentException("Record end precedes start");
        }
        double value = sample.value();
        switch (sample.kind()) {
            case HEART_RATE -> {
                if (resolveHeartRatePoints(sample).isEmpty()) {
                    throw new IllegalArgumentException("Heart rate outside supported range");
                }
            }
            case RESTING_HEART_RATE -> {
                if (roundValidBpm(value) < 0L) {
                    throw new IllegalArgumentException("Resting heart rate outside supported range");
                }
            }
            case STEPS -> {
                requirePositiveInterval(sample);
                if (!Double.isFinite(value) || value < 0.0 || value > 1_000_000.0 || value != Math.rint(value)) {
                    throw new IllegalArgumentException("Steps outside supported range");
                }
            }
            case WALKING_DISTANCE -> {
                requirePositiveInterval(sample);
                requireOpenClosedRange(value, 0.0, 1_000_000.0, "Distance");
            }
            case ACTIVE_ENERGY -> {
                requirePositiveInterval(sample);
                requireClosedRange(value, 0.0, 1_000_000.0, "Active energy");
            }
            case OXYGEN_SATURATION -> requireOpenClosedRange(value, 0.0, 100.0, "Oxygen saturation");
            case RESPIRATORY_RATE -> requireOpenClosedRange(value, 0.0, 120.0, "Respiratory rate");
            case VO2_MAX -> requireOpenClosedRange(value, 0.0, 100.0, "VO2 max");
            case FLOORS_CLIMBED -> {
                requirePositiveInterval(sample);
                requireOpenClosedRange(value, 0.0, 10_000.0, "Floors climbed");
            }
            case BODY_TEMPERATURE -> requireClosedRange(value, 25.0, 45.0, "Body temperature");
            case BASAL_BODY_TEMPERATURE -> requireClosedRange(value, 25.0, 45.0, "Basal body temperature");
            case BODY_MASS -> requireOpenClosedRange(value, 0.0, 500.0, "Body mass");
            case HEIGHT -> requireOpenClosedRange(value, 0.2, 3.0, "Height");
            case BODY_FAT -> requireOpenClosedRange(value, 0.0, 100.0, "Body fat");
            case LEAN_BODY_MASS -> requireOpenClosedRange(value, 0.0, 500.0, "Lean body mass");
            case HYDRATION -> {
                requirePositiveInterval(sample);
                requireOpenClosedRange(value, 0.0, 20_000.0, "Hydration");
            }
            case WHEELCHAIR_PUSHES -> {
                requirePositiveInterval(sample);
                if (!Double.isFinite(value) || value <= 0.0 || value > 1_000_000.0 || value != Math.rint(value)) {
                    throw new IllegalArgumentException("Wheelchair pushes outside supported range");
                }
            }
            case POWER -> {
                if (resolveSeriesPoints(sample, 0.0, 5_000.0).isEmpty()) {
                    throw new IllegalArgumentException("Power outside supported range");
                }
            }
            case SPEED -> {
                if (resolveSeriesPoints(sample, 0.0, 100.0).isEmpty()) {
                    throw new IllegalArgumentException("Speed outside supported range");
                }
            }
            case CYCLING_CADENCE -> {
                if (resolveSeriesPoints(sample, 0.0, 300.0).isEmpty()) {
                    throw new IllegalArgumentException("Cycling cadence outside supported range");
                }
            }
            case BLOOD_GLUCOSE -> {
                if (!Double.isFinite(value)) throw new IllegalArgumentException("Blood glucose outside supported range");
                double mmolPerL = value / HealthSampleProjection.BLOOD_GLUCOSE_MG_DL_PER_MMOL_L;
                requireOpenClosedRange(mmolPerL, 0.0, HealthSampleProjection.MAX_BLOOD_GLUCOSE_MMOL_L, "Blood glucose");
            }
        }
    }

    static Record quantity(String id, long version, HealthSampleProjection.Sample sample) {
        validateQuantity(sample);
        var metadata = watchMetadata(id, version, false);
        Instant start = at(sample.start()), end = at(sample.end());
        double value = sample.value();
        return switch (sample.kind()) {
            case HEART_RATE -> {
                var resolved = resolveHeartRatePoints(sample);
                var hrSamples = new java.util.ArrayList<HeartRateRecord.HeartRateSample>(resolved.size());
                for (var pt : resolved) {
                    hrSamples.add(new HeartRateRecord.HeartRateSample(Math.round(pt.value()), at(pt.timestampMs())));
                }
                yield new HeartRateRecord.Builder(metadata, start, end, hrSamples)
                        .clearStartZoneOffset().clearEndZoneOffset().build();
            }
            case RESTING_HEART_RATE -> new RestingHeartRateRecord.Builder(metadata, end, roundValidBpm(value))
                    .clearZoneOffset().build();
            case STEPS -> new StepsRecord.Builder(metadata, start, end, Math.round(value))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case WALKING_DISTANCE -> new DistanceRecord.Builder(metadata, start, end, Length.fromMeters(value))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case ACTIVE_ENERGY -> new ActiveCaloriesBurnedRecord.Builder(metadata, start, end,
                    Energy.fromCalories(value * 1000.0))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case OXYGEN_SATURATION -> new OxygenSaturationRecord.Builder(metadata, end, Percentage.fromValue(value))
                    .clearZoneOffset().build();
            case RESPIRATORY_RATE -> new RespiratoryRateRecord.Builder(metadata, end, value)
                    .clearZoneOffset().build();
            case VO2_MAX -> new Vo2MaxRecord.Builder(metadata, end,
                    Vo2MaxRecord.Vo2MaxMeasurementMethod.MEASUREMENT_METHOD_OTHER, value)
                    .clearZoneOffset().build();
            case FLOORS_CLIMBED -> new FloorsClimbedRecord.Builder(metadata, start, end, value)
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case BODY_TEMPERATURE -> new BodyTemperatureRecord.Builder(metadata, end,
                    BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_UNKNOWN,
                    Temperature.fromCelsius(value))
                    .clearZoneOffset().build();
            case BASAL_BODY_TEMPERATURE -> new BasalBodyTemperatureRecord.Builder(metadata, end,
                    BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_UNKNOWN,
                    Temperature.fromCelsius(value))
                    .clearZoneOffset().build();
            case BODY_MASS -> new WeightRecord.Builder(metadata, end, Mass.fromGrams(value * 1000.0))
                    .clearZoneOffset().build();
            case HEIGHT -> new HeightRecord.Builder(metadata, end, Length.fromMeters(value))
                    .clearZoneOffset().build();
            case BODY_FAT -> new BodyFatRecord.Builder(metadata, end, Percentage.fromValue(value))
                    .clearZoneOffset().build();
            case LEAN_BODY_MASS -> new LeanBodyMassRecord.Builder(metadata, end, Mass.fromGrams(value * 1000.0))
                    .clearZoneOffset().build();
            case HYDRATION -> new HydrationRecord.Builder(metadata, start, end, Volume.fromLiters(value / 1000.0))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case WHEELCHAIR_PUSHES -> new WheelchairPushesRecord.Builder(metadata, start, end, Math.round(value))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case POWER -> {
                var resolved = resolveSeriesPoints(sample, 0.0, 5_000.0);
                var powerSamples = new java.util.ArrayList<PowerRecord.PowerRecordSample>(resolved.size());
                for (var pt : resolved) {
                    powerSamples.add(new PowerRecord.PowerRecordSample(
                            Power.fromWatts(pt.value()), at(pt.timestampMs())));
                }
                yield new PowerRecord.Builder(metadata, start, end, powerSamples)
                        .clearStartZoneOffset().clearEndZoneOffset().build();
            }
            case SPEED -> {
                var resolved = resolveSeriesPoints(sample, 0.0, 100.0);
                var speedSamples = new java.util.ArrayList<SpeedRecord.SpeedRecordSample>(resolved.size());
                for (var pt : resolved) {
                    speedSamples.add(new SpeedRecord.SpeedRecordSample(
                            Velocity.fromMetersPerSecond(pt.value()), at(pt.timestampMs())));
                }
                yield new SpeedRecord.Builder(metadata, start, end, speedSamples)
                        .clearStartZoneOffset().clearEndZoneOffset().build();
            }
            case CYCLING_CADENCE -> {
                var resolved = resolveSeriesPoints(sample, 0.0, 300.0);
                var cadenceSamples =
                        new java.util.ArrayList<CyclingPedalingCadenceRecord.CyclingPedalingCadenceRecordSample>(resolved.size());
                for (var pt : resolved) {
                    cadenceSamples.add(new CyclingPedalingCadenceRecord.CyclingPedalingCadenceRecordSample(
                            pt.value(), at(pt.timestampMs())));
                }
                yield new CyclingPedalingCadenceRecord.Builder(metadata, start, end, cadenceSamples)
                        .clearStartZoneOffset().clearEndZoneOffset().build();
            }
            case BLOOD_GLUCOSE -> new BloodGlucoseRecord.Builder(
                    metadata,
                    end,
                    BloodGlucoseRecord.SpecimenSource.SPECIMEN_SOURCE_UNKNOWN,
                    BloodGlucose.fromMillimolesPerLiter(value / HealthSampleProjection.BLOOD_GLUCOSE_MG_DL_PER_MMOL_L),
                    BloodGlucoseRecord.RelationToMealType.RELATION_TO_MEAL_UNKNOWN,
                    MealType.MEAL_TYPE_UNKNOWN)
                    .clearZoneOffset().build();
        };
    }

    private static void requirePositiveInterval(HealthSampleProjection.Sample sample) {
        if (sample.end() <= sample.start()) {
            throw new IllegalArgumentException("Interval record end must be after start");
        }
    }

    private static void requireClosedRange(double value, double minInclusive, double maxInclusive, String label) {
        if (!Double.isFinite(value) || value < minInclusive || value > maxInclusive) {
            throw new IllegalArgumentException(label + " outside supported range");
        }
    }

    private static void requireOpenClosedRange(double value, double minExclusive, double maxInclusive, String label) {
        if (!Double.isFinite(value) || value <= minExclusive || value > maxInclusive) {
            throw new IllegalArgumentException(label + " outside supported range");
        }
    }

    private static long roundValidBpm(double raw) {
        if (!Double.isFinite(raw) || raw <= 0.0 || raw > 300.0) return -1L;
        long bpm = Math.round(raw);
        return bpm >= 1L && bpm <= 300L ? bpm : -1L;
    }

    static List<HealthSampleProjection.SeriesPoint> resolveHeartRatePoints(HealthSampleProjection.Sample sample) {
        if (!sample.points().isEmpty()) {
            var ordered = new java.util.ArrayList<>(sample.points());
            ordered.sort(java.util.Comparator.comparingLong(HealthSampleProjection.SeriesPoint::timestampMs));
            var valid = new java.util.ArrayList<HealthSampleProjection.SeriesPoint>(ordered.size());
            for (var pt : ordered) {
                long ts = pt.timestampMs();
                if (ts < sample.start() || ts > sample.end()) continue;
                long bpm = roundValidBpm(pt.value());
                if (bpm >= 1L) {
                    var normalized = new HealthSampleProjection.SeriesPoint(ts, bpm);
                    if (!valid.isEmpty() && valid.get(valid.size() - 1).timestampMs() == ts) {
                        valid.set(valid.size() - 1, normalized);
                    } else {
                        valid.add(normalized);
                    }
                }
            }
            if (!valid.isEmpty()) return List.copyOf(valid);
        }
        long fallbackBpm = roundValidBpm(sample.value());
        if (fallbackBpm < 1L) return List.of();
        return List.of(new HealthSampleProjection.SeriesPoint(sample.end(), fallbackBpm));
    }

    static List<HealthSampleProjection.SeriesPoint> resolveSeriesPoints(
            HealthSampleProjection.Sample sample, double minInclusive, double maxInclusive) {
        if (!sample.points().isEmpty()) {
            var ordered = new java.util.ArrayList<>(sample.points());
            ordered.sort(java.util.Comparator.comparingLong(HealthSampleProjection.SeriesPoint::timestampMs));
            var valid = new java.util.ArrayList<HealthSampleProjection.SeriesPoint>(ordered.size());
            for (var pt : ordered) {
                long ts = pt.timestampMs();
                if (ts < sample.start() || ts > sample.end()) continue;
                double v = pt.value();
                if (!Double.isFinite(v) || v < minInclusive || v > maxInclusive) continue;
                var normalized = new HealthSampleProjection.SeriesPoint(ts, v);
                if (!valid.isEmpty() && valid.get(valid.size() - 1).timestampMs() == ts) {
                    valid.set(valid.size() - 1, normalized);
                } else {
                    valid.add(normalized);
                }
            }
            if (!valid.isEmpty()) return List.copyOf(valid);
        }
        double fallback = sample.value();
        if (!Double.isFinite(fallback) || fallback < minInclusive || fallback > maxInclusive) return List.of();
        return List.of(new HealthSampleProjection.SeriesPoint(sample.end(), fallback));
    }

    static void validateBloodPressure(HealthSampleProjection.BloodPressure bp) {
        if (bp == null || bp.end() < bp.start()) {
            throw new IllegalArgumentException("Invalid blood pressure interval");
        }
        requireClosedRange(bp.systolic(), 20.0, 300.0, "Blood pressure systolic");
        requireClosedRange(bp.diastolic(), 10.0, 200.0, "Blood pressure diastolic");
        if (bp.systolic() <= bp.diastolic()) {
            throw new IllegalArgumentException("Blood pressure systolic must exceed diastolic");
        }
    }

    static Record bloodPressure(String id, long version, HealthSampleProjection.BloodPressure bp) {
        validateBloodPressure(bp);
        var metadata = watchMetadata(id, version, false);
        return new BloodPressureRecord.Builder(
                metadata,
                at(bp.end()),
                BloodPressureRecord.BloodPressureMeasurementLocation.BLOOD_PRESSURE_MEASUREMENT_LOCATION_UNKNOWN,
                Pressure.fromMillimetersOfMercury(bp.systolic()),
                Pressure.fromMillimetersOfMercury(bp.diastolic()),
                BloodPressureRecord.BodyPosition.BODY_POSITION_UNKNOWN)
                .clearZoneOffset().build();
    }

    static void validateMenstruationFlow(HealthSessionProjection.MenstruationFlow flow) {
        if (flow == null
                || flow.flow() < HealthSessionProjection.FLOW_UNKNOWN
                || flow.flow() > HealthSessionProjection.FLOW_HEAVY) {
            throw new IllegalArgumentException("Unmapped menstruation flow");
        }
    }

    static Record menstruationFlow(String id, long version, HealthSessionProjection.MenstruationFlow flow) {
        validateMenstruationFlow(flow);
        var metadata = watchMetadata(id, version, false);
        int hcFlow = switch (flow.flow()) {
            case HealthSessionProjection.FLOW_UNKNOWN -> MenstruationFlowRecord.MenstruationFlowType.FLOW_UNKNOWN;
            case HealthSessionProjection.FLOW_LIGHT -> MenstruationFlowRecord.MenstruationFlowType.FLOW_LIGHT;
            case HealthSessionProjection.FLOW_MEDIUM -> MenstruationFlowRecord.MenstruationFlowType.FLOW_MEDIUM;
            case HealthSessionProjection.FLOW_HEAVY -> MenstruationFlowRecord.MenstruationFlowType.FLOW_HEAVY;
            default -> throw new IllegalArgumentException("Unmapped menstruation flow");
        };
        return new MenstruationFlowRecord.Builder(metadata, at(flow.time()), hcFlow)
                .clearZoneOffset().build();
    }

    static Record sleep(String id, long version, HealthSessionProjection.Sleep sleep) {
        var stages = new java.util.ArrayList<SleepSessionRecord.Stage>(sleep.stages().size());
        for (var stage : sleep.stages()) {
            stages.add(new SleepSessionRecord.Stage(at(stage.start()), at(stage.end()),
                    switch (stage.value()) {
                        case 1 -> SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING;
                        case 2 -> SleepSessionRecord.StageType.STAGE_TYPE_AWAKE;
                        case 3 -> SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_LIGHT;
                        case 4 -> SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_DEEP;
                        case 5 -> SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_REM;
                        default -> throw new IllegalArgumentException("Unmapped sleep stage");
                    }));
        }
        return new SleepSessionRecord.Builder(watchMetadata(id, version, false), at(sleep.start()), at(sleep.end()))
                .clearStartZoneOffset().clearEndZoneOffset().setStages(stages).build();
    }

    static Record workout(String id, long version, HealthSessionProjection.Workout workout,
                          List<NativeHealthLocationSeriesCodec.RoutePoint> points) {
        var builder = new ExerciseSessionRecord.Builder(watchMetadata(id, version, true), at(workout.start()),
                at(workout.end()), exerciseType(workout))
                .clearStartZoneOffset().clearEndZoneOffset();
        if (!points.isEmpty()) {
            var locations = new java.util.ArrayList<ExerciseRoute.Location>(points.size());
            for (var point : points) {
                var location = new ExerciseRoute.Location.Builder(at(point.timestampMs()), point.latitude(), point.longitude());
                if (point.altitudeMeters() != null) location.setAltitude(Length.fromMeters(point.altitudeMeters()));
                locations.add(location.build());
            }
            builder.setRoute(new ExerciseRoute(locations));
        }
        return builder.build();
    }

    private static Instant at(long millis) { return Instant.ofEpochMilli(millis); }

    static int exerciseType(HealthSessionProjection.Workout workout) {
        boolean indoor = Boolean.TRUE.equals(workout.indoor());
        return switch ((int) workout.activity()) {
            case 1 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_FOOTBALL_AMERICAN;
            case 3 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_FOOTBALL_AUSTRALIAN;
            case 4 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_BADMINTON;
            case 5 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_BASEBALL;
            case 6 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_BASKETBALL;
            case 8 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_BOXING;
            case 9 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_ROCK_CLIMBING;
            case 10 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_CRICKET;
            case 13 -> indoor
                    ? ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING_STATIONARY
                    : ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING;
            case 14, 15, 77, 78 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_DANCING;
            case 16 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_ELLIPTICAL;
            case 18 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_FENCING;
            case 20, 50 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_STRENGTH_TRAINING;
            case 21 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_GOLF;
            case 22 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_GYMNASTICS;
            case 23 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_HANDBALL;
            case 24 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_HIKING;
            case 28 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_MARTIAL_ARTS;
            case 31 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_PADDLING;
            case 34 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_RACQUETBALL;
            case 35 -> indoor
                    ? ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING_MACHINE
                    : ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING;
            case 36 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_RUGBY;
            case 37 -> indoor
                    ? ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING_TREADMILL
                    : ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING;
            case 38 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SAILING;
            case 39 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SKATING;
            case 41 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SOCCER;
            case 42 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SOFTBALL;
            case 43 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SQUASH;
            case 44, 68 -> indoor
                    ? ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING_MACHINE
                    : ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING;
            case 45 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SURFING;
            case 46 -> Integer.valueOf(NativeHealthWorkoutCatalog.SWIMMING_LOCATION_OPEN_WATER)
                    .equals(workout.swimmingLocationType())
                    ? ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_OPEN_WATER
                    : ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL;
            case 47 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_TABLE_TENNIS;
            case 48 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_TENNIS;
            case 51 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_VOLLEYBALL;
            case 52 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING;
            case 54 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_WATER_POLO;
            case 57 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_YOGA;
            case 60, 61 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SKIING;
            case 62 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_STRETCHING;
            case 63 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING;
            case 66 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_PILATES;
            case 67 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SNOWBOARDING;
            case 70, 71 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_WHEELCHAIR;
            case 75 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_FRISBEE_DISC;
            case 84 -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SCUBA_DIVING;
            default -> ExerciseSessionType.EXERCISE_SESSION_TYPE_OTHER_WORKOUT;
        };
    }
}
