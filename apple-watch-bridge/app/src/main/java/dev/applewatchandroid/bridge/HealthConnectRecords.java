package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord;
import android.health.connect.datatypes.Device;
import android.health.connect.datatypes.DistanceRecord;
import android.health.connect.datatypes.ExerciseRoute;
import android.health.connect.datatypes.ExerciseSessionRecord;
import android.health.connect.datatypes.ExerciseSessionType;
import android.health.connect.datatypes.HeartRateRecord;
import android.health.connect.datatypes.Metadata;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.RestingHeartRateRecord;
import android.health.connect.datatypes.SleepSessionRecord;
import android.health.connect.datatypes.StepsRecord;
import android.health.connect.datatypes.units.Energy;
import android.health.connect.datatypes.units.Length;

import java.time.Instant;
import java.util.List;

/** Maps received Watch observations into platform Health Connect records. */
@TargetApi(34)
final class HealthConnectRecords {
    private HealthConnectRecords() { }

    private static Metadata metadata(String clientId, long version, boolean active) {
        return new Metadata.Builder().setClientRecordId(clientId).setClientRecordVersion(version)
                .setDevice(new Device.Builder().setManufacturer("Apple").setModel("Apple Watch")
                        .setType(Device.DEVICE_TYPE_WATCH).build())
                .setRecordingMethod(active ? Metadata.RECORDING_METHOD_ACTIVELY_RECORDED
                        : Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED).build();
    }

    static Record quantity(String id, long version, HealthSampleProjection.Sample sample) {
        var metadata = metadata(id, version, false);
        Instant start = at(sample.start()), end = at(sample.end());
        return switch (sample.kind()) {
            case HEART_RATE -> {
                var resolved = resolveHeartRatePoints(sample);
                if (resolved.isEmpty()) throw new IllegalArgumentException("Heart rate outside supported range");
                var hrSamples = new java.util.ArrayList<HeartRateRecord.HeartRateSample>(resolved.size());
                for (var pt : resolved) {
                    hrSamples.add(new HeartRateRecord.HeartRateSample(Math.round(pt.value()), at(pt.timestampMs())));
                }
                yield new HeartRateRecord.Builder(metadata, start, end, hrSamples)
                        .clearStartZoneOffset().clearEndZoneOffset().build();
            }
            case RESTING_HEART_RATE -> {
                long bpm = roundValidBpm(sample.value());
                if (bpm < 0L) throw new IllegalArgumentException("Resting heart rate outside supported range");
                yield new RestingHeartRateRecord.Builder(metadata, end, bpm)
                        .clearZoneOffset().build();
            }
            case STEPS -> new StepsRecord.Builder(metadata, start, end, (long) sample.value())
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case WALKING_DISTANCE -> new DistanceRecord.Builder(metadata, start, end, Length.fromMeters(sample.value()))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
            case ACTIVE_ENERGY -> new ActiveCaloriesBurnedRecord.Builder(metadata, start, end,
                    Energy.fromCalories(sample.value() * 1000))
                    .clearStartZoneOffset().clearEndZoneOffset().build();
        };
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
        return new SleepSessionRecord.Builder(metadata(id, version, false), at(sleep.start()), at(sleep.end()))
                .clearStartZoneOffset().clearEndZoneOffset().setStages(stages).build();
    }

    static Record workout(String id, long version, HealthSessionProjection.Workout workout,
                          List<NativeHealthLocationSeriesCodec.RoutePoint> points) {
        var builder = new ExerciseSessionRecord.Builder(metadata(id, version, true), at(workout.start()),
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
