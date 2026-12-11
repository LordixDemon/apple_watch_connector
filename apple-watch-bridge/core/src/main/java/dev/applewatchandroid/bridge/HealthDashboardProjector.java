package dev.applewatchandroid.bridge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Unified, pure HealthKit dashboard projector shared identically by Android and Desktop hosts.
 *
 * <p>Consumes deduplicated HealthKit quantities, categories, workouts, activity caches, ECG
 * recordings, workout GPS routes, and tombstones; normalizes watchOS canonical units; correlates
 * workout heart-rate and GPS routes; merges official {@code ActivityCache} daily rings/goals with
 * 7-day and 30-day trends; projects Ultra running/cycling/diving/mobility metrics; and produces a
 * bounded, privacy-safe {@link Snapshot}.</p>
 */
final class HealthDashboardProjector {
    static final int SCHEMA_VERSION = 2;
    static final int MAX_HR_SERIES_POINTS = 96;
    static final int MAX_WORKOUTS = 50;
    static final int MAX_ECG_RECORDS = 10;
    private static final long TWENTY_FOUR_HOURS_MS = 24L * 3600L * 1000L;
    private static final long SEVEN_DAYS_MS = 7L * TWENTY_FOUR_HOURS_MS;
    private static final long THIRTY_DAYS_MS = 30L * TWENTY_FOUR_HOURS_MS;
    private static final long FIVE_MINUTES_MS = 5L * 60L * 1000L;
    private static final long WORKOUT_HR_PADDING_MS = 5_000L;
    private static final long WORKOUT_ROUTE_PADDING_MS = 60_000L;
    static final int MAX_RECENT_SYMPTOMS = 12;
    static final int MAX_VITALS_TREND_DAYS = 7;

    private static final Set<Long> CUMULATIVE_TODAY_CODES = Set.of(
            NativeHealthTypeCatalog.CODE_STEP_COUNT,
            NativeHealthTypeCatalog.CODE_DISTANCE_WALKING_RUNNING,
            NativeHealthTypeCatalog.CODE_BASAL_ENERGY,
            NativeHealthTypeCatalog.CODE_ACTIVE_ENERGY,
            NativeHealthTypeCatalog.CODE_FLIGHTS_CLIMBED,
            NativeHealthTypeCatalog.CODE_DIETARY_ENERGY_CONSUMED,
            NativeHealthTypeCatalog.CODE_APPLE_EXERCISE_TIME,
            NativeHealthTypeCatalog.CODE_DIETARY_CAFFEINE,
            NativeHealthTypeCatalog.CODE_DISTANCE_CYCLING,
            NativeHealthTypeCatalog.CODE_DIETARY_WATER,
            NativeHealthTypeCatalog.CODE_PUSH_COUNT,
            NativeHealthTypeCatalog.CODE_DISTANCE_SWIMMING,
            NativeHealthTypeCatalog.CODE_SWIMMING_STROKE_COUNT,
            NativeHealthTypeCatalog.CODE_DISTANCE_WHEELCHAIR,
            NativeHealthTypeCatalog.CODE_DISTANCE_DOWNHILL_SNOW_SPORTS,
            NativeHealthTypeCatalog.CODE_APPLE_MOVE_TIME,
            NativeHealthTypeCatalog.CODE_APPLE_STAND_TIME,
            NativeHealthTypeCatalog.CODE_TIME_IN_DAYLIGHT,
            NativeHealthTypeCatalog.CODE_DISTANCE_PADDLE_SPORTS,
            NativeHealthTypeCatalog.CODE_DISTANCE_ROWING,
            NativeHealthTypeCatalog.CODE_DISTANCE_CROSS_COUNTRY_SKIING,
            NativeHealthTypeCatalog.CODE_DISTANCE_SKATING_SPORTS
    );

    record TimedValue(long timestampMs, double value) {
        @Override public String toString() { return "Health timed value (values withheld)"; }
    }

    record TimedCategory(long timestampMs, long value) {
        @Override public String toString() { return "Health timed category (values withheld)"; }
    }

    record DailyVitals(
            String dateIso,
            Double restingHeartRateBpm,
            Double hrvSdnnMs,
            Double oxygenSaturationPct,
            Double respiratoryRateBpm,
            Double wristTemperatureC
    ) {
        boolean hasAnyData() {
            return restingHeartRateBpm != null || hrvSdnnMs != null
                    || oxygenSaturationPct != null || respiratoryRateBpm != null
                    || wristTemperatureC != null;
        }

        @Override public String toString() { return "Health daily vitals (values withheld)"; }
    }

    record WellnessSummary(
            int handwashingEventsToday,
            Double handwashingAvgDurationSec,
            int toothbrushingEventsToday,
            TimedCategory menstrualFlowLatest,
            int intermenstrualBleedingEvents30d,
            TimedCategory ovulationTestLatest,
            TimedCategory cervicalMucusLatest,
            Map<String, Integer> recentSymptoms7d
    ) {
        boolean hasAnyData() {
            return handwashingEventsToday > 0
                    || toothbrushingEventsToday > 0
                    || menstrualFlowLatest != null
                    || intermenstrualBleedingEvents30d > 0
                    || ovulationTestLatest != null
                    || cervicalMucusLatest != null
                    || !recentSymptoms7d.isEmpty();
        }

        @Override public String toString() { return "Health wellness summary (values withheld)"; }
    }

    record MetricSnapshot(String identifier, double value, String unit, long timestampMs) {
        @Override public String toString() { return "Health metric snapshot (values withheld)"; }
    }

    record CategorySnapshot(String identifier, long value, long timestampMs) {
        @Override public String toString() { return "Health category snapshot (values withheld)"; }
    }

    record TodayTotalSnapshot(String identifier, double total, String unit, int sampleCount) {
        @Override public String toString() { return "Health today total (values withheld)"; }
    }

    record DailyActivity(
            String dateIso,
            double activeEnergyKcal,
            double exerciseMinutes,
            int standHours,
            double steps,
            double distanceMeters
    ) {
        @Override public String toString() { return "Health daily activity (values withheld)"; }
    }

    record ActivitySummary(
            String dateIso,
            Double activeEnergyKcal,
            Double basalEnergyKcal,
            Double exerciseMinutes,
            Double moveTimeMinutes,
            Double standTimeMinutes,
            Integer standHours,
            List<Integer> stoodHourIndices,
            Double steps,
            Double distanceWalkingRunningMeters,
            Double distanceCyclingMeters,
            Double distanceSwimmingMeters,
            Double swimmingStrokeCount,
            Double pushCount,
            Double distanceWheelchairMeters,
            Double distanceSnowSportsMeters,
            Double distancePaddleMeters,
            Double distanceRowingMeters,
            Double distanceCrossCountrySkiingMeters,
            Double distanceSkatingMeters,
            Double flightsClimbed,
            Double timeInDaylightMinutes,
            Double mindfulMinutes,
            Double dietaryWaterMl,
            Double dietaryEnergyKcal,
            Double dietaryCaffeineMg,
            Double activeEnergyGoalKcal,
            Double exerciseGoalMinutes,
            Integer standHourGoal,
            Double moveTimeGoalMinutes,
            Double sleepDurationGoalMinutes,
            boolean ringsPaused,
            List<DailyActivity> sevenDayTrend,
            List<DailyActivity> thirtyDayTrend
    ) {
        boolean hasAnyData() {
            return activeEnergyKcal != null || basalEnergyKcal != null || exerciseMinutes != null
                    || moveTimeMinutes != null || standTimeMinutes != null || standHours != null
                    || steps != null || distanceWalkingRunningMeters != null
                    || distanceCyclingMeters != null || distanceSwimmingMeters != null
                    || swimmingStrokeCount != null || pushCount != null
                    || distanceWheelchairMeters != null || distanceSnowSportsMeters != null
                    || distancePaddleMeters != null || distanceRowingMeters != null
                    || distanceCrossCountrySkiingMeters != null || distanceSkatingMeters != null
                    || flightsClimbed != null || timeInDaylightMinutes != null
                    || mindfulMinutes != null || dietaryWaterMl != null
                    || dietaryEnergyKcal != null || dietaryCaffeineMg != null
                    || activeEnergyGoalKcal != null || exerciseGoalMinutes != null
                    || standHourGoal != null || moveTimeGoalMinutes != null
                    || sleepDurationGoalMinutes != null || ringsPaused
                    || !sevenDayTrend.isEmpty() || !thirtyDayTrend.isEmpty();
        }

        @Override public String toString() { return "Health activity summary (values withheld)"; }
    }

    record VitalsSummary(
            TimedValue heartRateLatest,
            Double heartRateTodayMin,
            Double heartRateTodayMax,
            Double heartRateTodayAvg,
            List<TimedValue> heartRateRecentSeries,
            TimedValue restingHeartRateBpm,
            TimedValue walkingHeartRateAvgBpm,
            TimedValue heartRateRecoveryBpm,
            TimedValue hrvSdnnMs,
            TimedValue oxygenSaturationPct,
            Double oxygenSaturationTodayMin,
            Double oxygenSaturationTodayMax,
            TimedValue respiratoryRateBpm,
            Double respiratoryRateTodayMin,
            Double respiratoryRateTodayMax,
            TimedValue wristTemperatureC,
            TimedValue bodyTemperatureC,
            TimedValue basalBodyTemperatureC,
            TimedValue vo2Max,
            TimedValue bloodPressureSystolicMmHg,
            TimedValue bloodPressureDiastolicMmHg,
            TimedValue bloodGlucoseMgDl,
            TimedValue breathingDisturbances,
            TimedValue environmentalAudioDb,
            TimedValue headphoneAudioDb,
            TimedValue environmentalSoundReductionDb,
            TimedValue bodyMassKg,
            TimedValue heightM,
            TimedValue bmi,
            TimedValue bodyFatPct,
            TimedValue leanBodyMassKg,
            TimedValue waistCircumferenceM,
            int highHeartRateEvents7d,
            int lowHeartRateEvents7d,
            int irregularRhythmEvents7d,
            int sleepApneaEvents7d,
            int hypertensionEvents30d,
            int lowCardioFitnessEvents30d,
            int audioExposureEvents7d,
            int headphoneAudioExposureEvents7d,
            int walkingSteadinessEvents30d,
            List<DailyVitals> vitalsSevenDayTrend
    ) {
        boolean hasAnyData() {
            return heartRateLatest != null || restingHeartRateBpm != null
                    || walkingHeartRateAvgBpm != null || heartRateRecoveryBpm != null
                    || hrvSdnnMs != null || oxygenSaturationPct != null
                    || respiratoryRateBpm != null || wristTemperatureC != null
                    || bodyTemperatureC != null || basalBodyTemperatureC != null || vo2Max != null
                    || bloodPressureSystolicMmHg != null || bloodPressureDiastolicMmHg != null
                    || bloodGlucoseMgDl != null
                    || breathingDisturbances != null || environmentalAudioDb != null
                    || headphoneAudioDb != null || environmentalSoundReductionDb != null
                    || bodyMassKg != null || heightM != null
                    || bmi != null || bodyFatPct != null || leanBodyMassKg != null
                    || waistCircumferenceM != null
                    || highHeartRateEvents7d > 0 || lowHeartRateEvents7d > 0
                    || irregularRhythmEvents7d > 0 || sleepApneaEvents7d > 0
                    || hypertensionEvents30d > 0 || lowCardioFitnessEvents30d > 0
                    || audioExposureEvents7d > 0 || headphoneAudioExposureEvents7d > 0
                    || walkingSteadinessEvents30d > 0
                    || !vitalsSevenDayTrend.isEmpty();
        }

        @Override public String toString() { return "Health vitals summary (values withheld)"; }
    }

    /** Apple Watch Ultra running, cycling, diving, mobility, water sports, and workout effort metrics. */
    record PerformanceSummary(
            TimedValue runningPowerW,
            TimedValue runningSpeedMps,
            TimedValue runningStrideLengthM,
            TimedValue runningVerticalOscillationCm,
            TimedValue runningGroundContactTimeMs,
            TimedValue cyclingPowerW,
            TimedValue cyclingSpeedMps,
            TimedValue cyclingCadenceRpm,
            TimedValue cyclingFtpW,
            TimedValue underwaterDepthM,
            TimedValue waterTemperatureC,
            TimedValue walkingSpeedMps,
            TimedValue walkingStepLengthM,
            TimedValue walkingDoubleSupportPct,
            TimedValue walkingAsymmetryPct,
            TimedValue walkingSteadinessPct,
            TimedValue sixMinuteWalkDistanceM,
            TimedValue stairAscentSpeedMps,
            TimedValue stairDescentSpeedMps,
            TimedValue rowingSpeedMps,
            TimedValue crossCountrySkiingSpeedMps,
            TimedValue paddleSportsSpeedMps,
            TimedValue physicalEffort,
            TimedValue afibBurdenPct,
            TimedValue workoutEffortScore
    ) {
        boolean hasAnyData() {
            return runningPowerW != null || runningSpeedMps != null || runningStrideLengthM != null
                    || runningVerticalOscillationCm != null || runningGroundContactTimeMs != null
                    || cyclingPowerW != null || cyclingSpeedMps != null || cyclingCadenceRpm != null
                    || cyclingFtpW != null || underwaterDepthM != null || waterTemperatureC != null
                    || walkingSpeedMps != null || walkingStepLengthM != null
                    || walkingDoubleSupportPct != null || walkingAsymmetryPct != null
                    || walkingSteadinessPct != null || sixMinuteWalkDistanceM != null
                    || stairAscentSpeedMps != null || stairDescentSpeedMps != null
                    || rowingSpeedMps != null || crossCountrySkiingSpeedMps != null
                    || paddleSportsSpeedMps != null || physicalEffort != null
                    || afibBurdenPct != null || workoutEffortScore != null;
        }

        @Override public String toString() { return "Health performance summary (values withheld)"; }
    }

    record EcgItem(
            int classificationCode,
            String classificationLabel,
            long startMs,
            long endMs,
            Double averageHeartRateBpm,
            int symptomsStatus,
            double samplingFrequencyHz,
            int totalVoltageSamples,
            float[] waveformPreviewUv
    ) {
        @Override public String toString() { return "Health ECG item (values withheld)"; }
    }

    record WorkoutRoute(
            int totalPoints,
            Double elevationGainMeters,
            Double minAltitudeMeters,
            Double maxAltitudeMeters,
            List<NativeHealthLocationSeriesCodec.RoutePoint> points
    ) {
        @Override public String toString() { return "Health workout route (values withheld)"; }
    }

    record WorkoutItem(
            Long activityType,
            String activityLabel,
            long startMs,
            long endMs,
            double durationSeconds,
            Double totalEnergyBurnedKcal,
            Double totalBasalEnergyBurnedKcal,
            Double totalDistanceMeters,
            Double totalSwimmingStrokeCount,
            Double totalFlightsClimbed,
            Double avgHeartRateBpm,
            Double maxHeartRateBpm,
            WorkoutRoute route
    ) {
        @Override public String toString() { return "Health workout item (values withheld)"; }
    }

    record Meta(
            int schemaVersion,
            long generatedAtMs,
            String timeZoneId,
            String peerBuild,
            int uniqueQuantitySamples,
            int uniqueCategorySamples,
            int uniqueWorkoutSamples,
            int uniqueActivityCaches,
            int uniqueEcgSamples,
            int uniqueRoutes,
            int retiredSamples,
            int totalTombstones,
            int unrecognizedSamples,
            Map<String, MetricSnapshot> latestMetrics,
            Map<String, CategorySnapshot> latestCategories,
            Map<String, TodayTotalSnapshot> todayTotals
    ) {
        @Override public String toString() { return "Health dashboard metadata (values withheld)"; }
    }

    record Snapshot(
            Meta meta,
            ActivitySummary activity,
            VitalsSummary vitals,
            PerformanceSummary performance,
            WellnessSummary wellness,
            HealthSleepAggregator.SleepSessionSummary sleep,
            List<HealthSleepAggregator.DailySleep> sleepSevenDayTrend,
            List<EcgItem> ecgRecords,
            List<WorkoutItem> workouts,
            HealthObservationSummary.Snapshot observationSummary
    ) {
        boolean hasAnyData() {
            return meta.uniqueQuantitySamples() > 0
                    || meta.uniqueCategorySamples() > 0
                    || meta.uniqueWorkoutSamples() > 0
                    || meta.uniqueActivityCaches() > 0
                    || meta.uniqueEcgSamples() > 0
                    || meta.uniqueRoutes() > 0;
        }

        /** Privacy-safe diagnostic projection line: counts and presence flags only. */
        String toLogLine() {
            return "HEALTH dashboard projection: qty=" + meta.uniqueQuantitySamples()
                    + " cat=" + meta.uniqueCategorySamples()
                    + " workouts=" + workouts.size()
                    + " caches=" + meta.uniqueActivityCaches()
                    + " ecg=" + ecgRecords.size()
                    + " routes=" + meta.uniqueRoutes()
                    + " activityPresent=" + activity.hasAnyData()
                    + " vitalsPresent=" + vitals.hasAnyData()
                    + " perfPresent=" + performance.hasAnyData()
                    + " wellnessPresent=" + wellness.hasAnyData()
                    + " sleepTrendDays=" + sleepSevenDayTrend.size()
                    + " " + sleep.toDiagnosticFields()
                    + " retired=" + meta.retiredSamples()
                    + " tombstones=" + meta.totalTombstones()
                    + " unrecognized=" + meta.unrecognizedSamples()
                    + "; values/UUIDs logged=false.";
        }

        @Override public String toString() { return "Health dashboard snapshot (values withheld)"; }
    }

    static final class Builder {
        private final String build;
        private final ZoneId zone;
        private final Instant now;
        private final HealthSampleDeduplicator deduplicator = new HealthSampleDeduplicator();
        private int unrecognizedSamples = 0;

        Builder(String build, ZoneId zone, Instant now) {
            this.build = build;
            this.zone = zone == null ? ZoneId.of("UTC") : zone;
            this.now = now == null ? Instant.now() : now;
        }

        void accept(HealthObservationRecord record) {
            if (record == null) return;
            String kind = record.kind();
            NativeHealthObjectCodec.SampleHeader header = record.header();
            if (header == null || header.uuid() == null) return;

            if ("DELETED".equals(kind)) {
                deduplicator.addDeleted(header.uuid(), header.dataType());
                return;
            }
            if (!"QUANTITY".equals(kind) && !"CATEGORY".equals(kind) && !"WORKOUT".equals(kind)
                    && !"ACTIVITY_CACHE".equals(kind) && !"ROUTE".equals(kind) && !"ECG".equals(kind)) {
                return;
            }
            NativeHealthTypeCatalog.Definition definition = record.definition(build);
            if (definition == null) {
                unrecognizedSamples++;
                return;
            }
            if (!header.structurallyComplete()) {
                return;
            }
            switch (kind) {
                case "QUANTITY" -> {
                    Double canonical = record.canonicalValue();
                    Double original = record.originalValue();
                    String originalUnit = record.originalUnit();
                    if ((canonical == null || !Double.isFinite(canonical))
                            && (original == null || !Double.isFinite(original))) {
                        boolean cumulative = "HKCumulativeQuantitySample".equals(definition.sampleClass());
                        canonical = cumulative ? record.seriesSumValue() : record.seriesLastValue();
                    }
                    deduplicator.addQuantity(
                            header.uuid(), header.dataType(),
                            header.startReferenceSeconds(), header.endReferenceSeconds(),
                            canonical, original, originalUnit);
                }
                case "CATEGORY" -> deduplicator.addCategory(
                        header.uuid(), header.dataType(),
                        header.startReferenceSeconds(), header.endReferenceSeconds(),
                        record.categoryValue());
                case "WORKOUT" -> {
                    NativeHealthWorkoutCatalog.Summary summary = record.workoutSummary();
                    if (summary != null) {
                        deduplicator.addWorkout(
                                header.uuid(), header.dataType(),
                                header.startReferenceSeconds(), header.endReferenceSeconds(),
                                summary.activityType(), summary.activityLabel(),
                                summary.durationSeconds(), summary.totalEnergyBurnedKcal(),
                                summary.totalDistanceMeters(), summary.totalBasalEnergyBurnedKcal(),
                                summary.totalSwimmingStrokeCount(), summary.totalFlightsClimbed());
                    }
                }
                case "ACTIVITY_CACHE" -> {
                    var ac = record.activityCache();
                    if (ac != null) {
                        deduplicator.addActivityCache(
                                header.uuid(), header.dataType(),
                                header.startReferenceSeconds(), header.endReferenceSeconds(),
                                ac.dateIso(), ac.energyBurnedKcal(), ac.energyBurnedGoalKcal(),
                                ac.briskMinutes(), ac.briskMinutesGoal(),
                                ac.activeHours(), ac.activeHoursGoal(),
                                ac.moveMinutes(), ac.moveMinutesGoal(),
                                ac.stepCount(), ac.walkingAndRunningDistanceMeters(),
                                ac.flightsClimbed(), ac.paused());
                    }
                }
                case "ECG" -> {
                    var ecg = record.ecgSample();
                    if (ecg != null) {
                        deduplicator.addEcg(
                                header.uuid(), header.dataType(),
                                header.startReferenceSeconds(), header.endReferenceSeconds(),
                                ecg.classificationCode(), ecg.classificationLabel(),
                                ecg.averageHeartRateBpm(), ecg.symptomsStatus(),
                                ecg.samplingFrequencyHz(), ecg.totalVoltageSamples(),
                                ecg.waveformPreviewUv());
                    }
                }
                case "ROUTE" -> {
                    var route = record.locationSeries();
                    if (route != null) {
                        deduplicator.addRoute(
                                header.uuid(), header.dataType(),
                                header.startReferenceSeconds(), header.endReferenceSeconds(),
                                route.totalPoints(), route.elevationGainMeters(),
                                route.minAltitudeMeters(), route.maxAltitudeMeters(),
                                route.points());
                    }
                }
                default -> { }
            }
        }

        void addQuantity(UUID uuid, long dataType, double startRefSec, double endRefSec,
                         Double canonicalValue, Double originalValue, String originalUnit) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, dataType);
            if (def == null || !def.quantity()) { unrecognizedSamples++; return; }
            deduplicator.addQuantity(uuid, dataType, startRefSec, endRefSec,
                    canonicalValue, originalValue, originalUnit);
        }

        void addCategory(UUID uuid, long dataType, double startRefSec, double endRefSec, Long categoryValue) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, dataType);
            if (def == null || !def.category()) { unrecognizedSamples++; return; }
            deduplicator.addCategory(uuid, dataType, startRefSec, endRefSec, categoryValue);
        }

        void addWorkout(UUID uuid, long dataType, double startRefSec, double endRefSec,
                        Long activityType, String activityLabel, Double durationSeconds,
                        Double totalEnergyBurnedKcal, Double totalDistanceMeters,
                        Double totalBasalEnergyBurnedKcal) {
            addWorkout(uuid, dataType, startRefSec, endRefSec, activityType, activityLabel,
                    durationSeconds, totalEnergyBurnedKcal, totalDistanceMeters,
                    totalBasalEnergyBurnedKcal, null, null);
        }

        void addWorkout(UUID uuid, long dataType, double startRefSec, double endRefSec,
                        Long activityType, String activityLabel, Double durationSeconds,
                        Double totalEnergyBurnedKcal, Double totalDistanceMeters,
                        Double totalBasalEnergyBurnedKcal, Double totalSwimmingStrokeCount,
                        Double totalFlightsClimbed) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, dataType);
            if (def == null || !def.workout()) { unrecognizedSamples++; return; }
            deduplicator.addWorkout(uuid, dataType, startRefSec, endRefSec,
                    activityType, activityLabel, durationSeconds,
                    totalEnergyBurnedKcal, totalDistanceMeters, totalBasalEnergyBurnedKcal,
                    totalSwimmingStrokeCount, totalFlightsClimbed);
        }

        void addActivityCache(NativeHealthActivityCacheCodec.ActivityCache ac) {
            if (ac == null || ac.sample() == null || !ac.sample().structurallyComplete()) return;
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, ac.sample().dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE) {
                unrecognizedSamples++;
                return;
            }
            deduplicator.addActivityCache(
                    ac.sample().uuid(), ac.sample().dataType(),
                    ac.sample().startReferenceSeconds(), ac.sample().endReferenceSeconds(),
                    ac.dateIso(), ac.energyBurnedKcal(), ac.energyBurnedGoalKcal(),
                    ac.briskMinutes(), ac.briskMinutesGoal(),
                    ac.activeHours(), ac.activeHoursGoal(),
                    ac.moveMinutes(), ac.moveMinutesGoal(),
                    ac.stepCount(), ac.walkingAndRunningDistanceMeters(),
                    ac.flightsClimbed(), ac.paused());
        }

        void addEcg(NativeHealthEcgCodec.EcgSample ecg) {
            if (ecg == null || ecg.sample() == null || !ecg.sample().structurallyComplete()) return;
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, ecg.sample().dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ECG) {
                unrecognizedSamples++;
                return;
            }
            deduplicator.addEcg(
                    ecg.sample().uuid(), ecg.sample().dataType(),
                    ecg.sample().startReferenceSeconds(), ecg.sample().endReferenceSeconds(),
                    ecg.classificationCode(), ecg.classificationLabel(),
                    ecg.averageHeartRateBpm(), ecg.symptomsStatus(),
                    ecg.samplingFrequencyHz(), ecg.totalVoltageSamples(),
                    ecg.waveformPreviewUv());
        }

        void addRoute(NativeHealthLocationSeriesCodec.LocationSeries route) {
            if (route == null || route.sample() == null || !route.sample().structurallyComplete()) return;
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, route.sample().dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE) {
                unrecognizedSamples++;
                return;
            }
            deduplicator.addRoute(
                    route.sample().uuid(), route.sample().dataType(),
                    route.sample().startReferenceSeconds(), route.sample().endReferenceSeconds(),
                    route.totalPoints(), route.elevationGainMeters(),
                    route.minAltitudeMeters(), route.maxAltitudeMeters(),
                    route.points());
        }

        void addDeleted(UUID uuid, Long dataType) {
            deduplicator.addDeleted(uuid, dataType);
        }

        Snapshot build() {
            return project(deduplicator.finish(), build, zone, now, unrecognizedSamples);
        }
    }

    record NormalizedValue(double value, String unit) {
        @Override public String toString() { return "Normalized Health quantity (values withheld)"; }
    }

    private static final class DayAccumulator {
        double activeEnergyKcal = 0.0;
        double exerciseMinutes = 0.0;
        double steps = 0.0;
        double distanceMeters = 0.0;
        int officialStandHours = -1;
        final BitSet stoodHours = new BitSet(24);
        boolean hasData = false;

        int effectiveStandHours() {
            return Math.max(officialStandHours, stoodHours.cardinality());
        }
    }

    private static final class DailyVitalsAccumulator {
        double rhrSum = 0.0; int rhrCount = 0;
        double hrvSum = 0.0; int hrvCount = 0;
        double spo2Sum = 0.0; int spo2Count = 0;
        double respSum = 0.0; int respCount = 0;
        double wristTempSum = 0.0; int wristTempCount = 0;

        DailyVitals toDailyVitals(LocalDate day) {
            return new DailyVitals(
                    day.toString(),
                    rhrCount > 0 ? rhrSum / rhrCount : null,
                    hrvCount > 0 ? hrvSum / hrvCount : null,
                    spo2Count > 0 ? spo2Sum / spo2Count : null,
                    respCount > 0 ? respSum / respCount : null,
                    wristTempCount > 0 ? wristTempSum / wristTempCount : null
            );
        }
    }

    private HealthDashboardProjector() { }

    static Snapshot project(HealthSampleDeduplicator.Result dedup, String build, ZoneId zone, Instant now) {
        return project(dedup, build, zone, now, 0);
    }

    static Snapshot project(HealthSampleDeduplicator.Result dedup, String build, ZoneId zone,
                            Instant now, int initialUnrecognized) {
        ZoneId effectiveZone = zone == null ? ZoneId.of("UTC") : zone;
        Instant effectiveNow = now == null ? Instant.now() : now;
        long nowMs = effectiveNow.toEpochMilli();
        LocalDate today = effectiveNow.atZone(effectiveZone).toLocalDate();
        LocalDate thirtyDayStart = today.minusDays(29);
        LocalDate sevenDayStart = today.minusDays(6);
        long sevenDaysAgoMs = nowMs - SEVEN_DAYS_MS;
        long thirtyDaysAgoMs = nowMs - THIRTY_DAYS_MS;

        int unrecognized = Math.max(0, initialUnrecognized);

        Map<String, MetricSnapshot> latestMetrics = new TreeMap<>();
        Map<String, CategorySnapshot> latestCategories = new TreeMap<>();
        Map<String, double[]> todayTotalsAccum = new TreeMap<>();
        Map<String, String> todayTotalsUnits = new HashMap<>();
        Map<String, Integer> todayTotalsCount = new HashMap<>();
        Map<Long, TimedValue> latestByCode = new HashMap<>();
        Map<Long, Double> todaySumsByCode = new HashMap<>();
        Map<LocalDate, DailyVitalsAccumulator> vitalsByDay = new TreeMap<>();

        // 30-day rolling calendar map (7-day trend is the trailing 7 entries)
        Map<LocalDate, DayAccumulator> thirtyDay = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            thirtyDay.put(thirtyDayStart.plusDays(i), new DayAccumulator());
        }

        List<TimedValue> allHeartRates = new ArrayList<>();
        double hrTodayMin = Double.POSITIVE_INFINITY;
        double hrTodayMax = Double.NEGATIVE_INFINITY;
        double hrTodaySum = 0.0;
        int hrTodayCount = 0;
        double spo2TodayMin = Double.POSITIVE_INFINITY;
        double spo2TodayMax = Double.NEGATIVE_INFINITY;
        double respTodayMin = Double.POSITIVE_INFINITY;
        double respTodayMax = Double.NEGATIVE_INFINITY;

        for (HealthSampleDeduplicator.QuantityObservation q : dedup.quantities()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, q.dataType());
            if (def == null || !def.quantity()) {
                unrecognized++;
                continue;
            }
            NormalizedValue norm = normalizeQuantity(q, def);
            if (norm == null) continue;

            long endMs = NativeHealthSleepCatalog.toEpochMillis(q.endReferenceSeconds());
            double midRefSec = (q.startReferenceSeconds() + q.endReferenceSeconds()) * 0.5;
            LocalDate sampleDay = NativeHealthSleepCatalog.toZonedDateTime(midRefSec, effectiveZone).toLocalDate();

            MetricSnapshot prevMetric = latestMetrics.get(def.identifier());
            if (prevMetric == null || endMs >= prevMetric.timestampMs()) {
                latestMetrics.put(def.identifier(), new MetricSnapshot(def.identifier(), norm.value(), norm.unit(), endMs));
            }
            TimedValue prevTyped = latestByCode.get(q.dataType());
            if (prevTyped == null || endMs >= prevTyped.timestampMs()) {
                latestByCode.put(q.dataType(), new TimedValue(endMs, norm.value()));
            }

            if (q.dataType() == NativeHealthTypeCatalog.CODE_HEART_RATE && norm.value() > 0.0) {
                allHeartRates.add(new TimedValue(endMs, norm.value()));
                if (sampleDay.equals(today)) {
                    if (norm.value() < hrTodayMin) hrTodayMin = norm.value();
                    if (norm.value() > hrTodayMax) hrTodayMax = norm.value();
                    hrTodaySum += norm.value();
                    hrTodayCount++;
                }
            } else if (q.dataType() == NativeHealthTypeCatalog.CODE_OXYGEN_SATURATION && norm.value() > 0.0) {
                DailyVitalsAccumulator va = vitalsByDay.computeIfAbsent(sampleDay, k -> new DailyVitalsAccumulator());
                va.spo2Sum += norm.value();
                va.spo2Count++;
                if (sampleDay.equals(today)) {
                    if (norm.value() < spo2TodayMin) spo2TodayMin = norm.value();
                    if (norm.value() > spo2TodayMax) spo2TodayMax = norm.value();
                }
            } else if (q.dataType() == NativeHealthTypeCatalog.CODE_RESPIRATORY_RATE && norm.value() > 0.0) {
                DailyVitalsAccumulator va = vitalsByDay.computeIfAbsent(sampleDay, k -> new DailyVitalsAccumulator());
                va.respSum += norm.value();
                va.respCount++;
                if (sampleDay.equals(today)) {
                    if (norm.value() < respTodayMin) respTodayMin = norm.value();
                    if (norm.value() > respTodayMax) respTodayMax = norm.value();
                }
            } else if (q.dataType() == NativeHealthTypeCatalog.CODE_RESTING_HEART_RATE && norm.value() > 0.0) {
                DailyVitalsAccumulator va = vitalsByDay.computeIfAbsent(sampleDay, k -> new DailyVitalsAccumulator());
                va.rhrSum += norm.value();
                va.rhrCount++;
            } else if (q.dataType() == NativeHealthTypeCatalog.CODE_HRV_SDNN && norm.value() > 0.0) {
                DailyVitalsAccumulator va = vitalsByDay.computeIfAbsent(sampleDay, k -> new DailyVitalsAccumulator());
                va.hrvSum += norm.value();
                va.hrvCount++;
            } else if (q.dataType() == NativeHealthTypeCatalog.CODE_WRIST_TEMPERATURE) {
                DailyVitalsAccumulator va = vitalsByDay.computeIfAbsent(sampleDay, k -> new DailyVitalsAccumulator());
                va.wristTempSum += norm.value();
                va.wristTempCount++;
            }

            if (CUMULATIVE_TODAY_CODES.contains(q.dataType()) && norm.value() >= 0.0) {
                if (sampleDay.equals(today)) {
                    todaySumsByCode.merge(q.dataType(), norm.value(), Double::sum);
                    todayTotalsAccum.computeIfAbsent(def.identifier(), k -> new double[1])[0] += norm.value();
                    todayTotalsUnits.putIfAbsent(def.identifier(), norm.unit());
                    todayTotalsCount.merge(def.identifier(), 1, Integer::sum);
                }
                DayAccumulator acc = thirtyDay.get(sampleDay);
                if (acc != null) {
                    if (q.dataType() == NativeHealthTypeCatalog.CODE_ACTIVE_ENERGY) {
                        acc.activeEnergyKcal += norm.value(); acc.hasData = true;
                    } else if (q.dataType() == NativeHealthTypeCatalog.CODE_APPLE_EXERCISE_TIME) {
                        acc.exerciseMinutes += norm.value(); acc.hasData = true;
                    } else if (q.dataType() == NativeHealthTypeCatalog.CODE_STEP_COUNT) {
                        acc.steps += norm.value(); acc.hasData = true;
                    } else if (q.dataType() == NativeHealthTypeCatalog.CODE_DISTANCE_WALKING_RUNNING) {
                        acc.distanceMeters += norm.value(); acc.hasData = true;
                    }
                }
            }
        }

        boolean standObservedToday = false;
        BitSet todayStoodHours = new BitSet(24);
        double mindfulMinutesToday = 0.0;
        boolean mindfulObservedToday = false;
        int highHrEvents7d = 0;
        int lowHrEvents7d = 0;
        int irregularRhythmEvents7d = 0;
        int sleepApneaEvents7d = 0;
        int hypertensionEvents30d = 0;
        int lowCardioFitnessEvents30d = 0;
        int audioExposureEvents7d = 0;
        int headphoneAudioExposureEvents7d = 0;
        int walkingSteadinessEvents30d = 0;
        int handwashingEventsToday = 0;
        double handwashingDurationSumSec = 0.0;
        int handwashingDurationCount = 0;
        int toothbrushingEventsToday = 0;
        TimedCategory menstrualFlowLatest = null;
        int intermenstrualBleedingEvents30d = 0;
        TimedCategory ovulationTestLatest = null;
        TimedCategory cervicalMucusLatest = null;
        Map<String, Integer> symptomCounts7d = new HashMap<>();

        for (HealthSampleDeduplicator.CategoryObservation c : dedup.categories()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, c.dataType());
            if (def == null || !def.category()) {
                unrecognized++;
                continue;
            }
            long endMs = NativeHealthSleepCatalog.toEpochMillis(c.endReferenceSeconds());
            if (c.categoryValue() != null) {
                CategorySnapshot prevCat = latestCategories.get(def.identifier());
                if (prevCat == null || endMs >= prevCat.timestampMs()) {
                    latestCategories.put(def.identifier(), new CategorySnapshot(def.identifier(), c.categoryValue(), endMs));
                }
            }
            long type = c.dataType();
            if (type == NativeHealthTypeCatalog.CODE_APPLE_STAND_HOUR && c.categoryValue() != null) {
                ZonedDateTime startZdt = NativeHealthSleepCatalog.toZonedDateTime(c.startReferenceSeconds(), effectiveZone);
                LocalDate standDay = startZdt.toLocalDate();
                int hour = startZdt.getHour();
                if (standDay.equals(today)) {
                    standObservedToday = true;
                    if (c.categoryValue() == 0L && hour >= 0 && hour < 24) todayStoodHours.set(hour);
                }
                DayAccumulator acc = thirtyDay.get(standDay);
                if (acc != null) {
                    acc.hasData = true;
                    if (c.categoryValue() == 0L && hour >= 0 && hour < 24) acc.stoodHours.set(hour);
                }
            } else if (type == NativeHealthTypeCatalog.CODE_MINDFUL_SESSION) {
                double durationMin = (c.endReferenceSeconds() - c.startReferenceSeconds()) / 60.0;
                if (Double.isFinite(durationMin) && durationMin > 0.0) {
                    double midRefSec = (c.startReferenceSeconds() + c.endReferenceSeconds()) * 0.5;
                    LocalDate day = NativeHealthSleepCatalog.toZonedDateTime(midRefSec, effectiveZone).toLocalDate();
                    if (day.equals(today)) {
                        mindfulMinutesToday += durationMin;
                        mindfulObservedToday = true;
                    }
                }
            } else if (type == NativeHealthTypeCatalog.CODE_HANDWASHING_EVENT) {
                double midRefSec = (c.startReferenceSeconds() + c.endReferenceSeconds()) * 0.5;
                LocalDate day = NativeHealthSleepCatalog.toZonedDateTime(midRefSec, effectiveZone).toLocalDate();
                if (day.equals(today)) {
                    handwashingEventsToday++;
                    double durSec = c.endReferenceSeconds() - c.startReferenceSeconds();
                    if (Double.isFinite(durSec) && durSec > 0.0) {
                        handwashingDurationSumSec += durSec;
                        handwashingDurationCount++;
                    }
                }
            } else if (type == NativeHealthTypeCatalog.CODE_TOOTHBRUSHING_EVENT) {
                double midRefSec = (c.startReferenceSeconds() + c.endReferenceSeconds()) * 0.5;
                LocalDate day = NativeHealthSleepCatalog.toZonedDateTime(midRefSec, effectiveZone).toLocalDate();
                if (day.equals(today)) {
                    toothbrushingEventsToday++;
                }
            } else if (type == NativeHealthTypeCatalog.CODE_MENSTRUAL_FLOW && c.categoryValue() != null) {
                if (menstrualFlowLatest == null || endMs >= menstrualFlowLatest.timestampMs()) {
                    menstrualFlowLatest = new TimedCategory(endMs, c.categoryValue());
                }
            } else if (type == NativeHealthTypeCatalog.CODE_OVULATION_TEST && c.categoryValue() != null) {
                if (ovulationTestLatest == null || endMs >= ovulationTestLatest.timestampMs()) {
                    ovulationTestLatest = new TimedCategory(endMs, c.categoryValue());
                }
            } else if (type == NativeHealthTypeCatalog.CODE_CERVICAL_MUCUS && c.categoryValue() != null) {
                if (cervicalMucusLatest == null || endMs >= cervicalMucusLatest.timestampMs()) {
                    cervicalMucusLatest = new TimedCategory(endMs, c.categoryValue());
                }
            } else {
                boolean in7d = endMs >= sevenDaysAgoMs && endMs <= nowMs + FIVE_MINUTES_MS;
                boolean in30d = endMs >= thirtyDaysAgoMs && endMs <= nowMs + FIVE_MINUTES_MS;
                if (in7d) {
                    if (type == NativeHealthTypeCatalog.CODE_HIGH_HR_EVENT) highHrEvents7d++;
                    else if (type == NativeHealthTypeCatalog.CODE_LOW_HR_EVENT) lowHrEvents7d++;
                    else if (type == NativeHealthTypeCatalog.CODE_IRREGULAR_RHYTHM_EVENT) irregularRhythmEvents7d++;
                    else if (type == NativeHealthTypeCatalog.CODE_SLEEP_APNEA_EVENT) sleepApneaEvents7d++;
                    else if (type == NativeHealthTypeCatalog.CODE_AUDIO_EXPOSURE_EVENT) audioExposureEvents7d++;
                    else if (type == NativeHealthTypeCatalog.CODE_HEADPHONE_AUDIO_EXPOSURE_EVENT) headphoneAudioExposureEvents7d++;
                    else if (NativeHealthTypeCatalog.isSymptomCode(type)) {
                        String key = def.identifier().startsWith("HKCategoryTypeIdentifier")
                                ? def.identifier().substring("HKCategoryTypeIdentifier".length())
                                : def.identifier();
                        symptomCounts7d.merge(key, 1, Integer::sum);
                    }
                }
                if (in30d) {
                    if (type == NativeHealthTypeCatalog.CODE_HYPERTENSION_EVENT) hypertensionEvents30d++;
                    else if (type == NativeHealthTypeCatalog.CODE_LOW_CARDIO_FITNESS_EVENT) lowCardioFitnessEvents30d++;
                    else if (type == NativeHealthTypeCatalog.CODE_WALKING_STEADINESS_EVENT) walkingSteadinessEvents30d++;
                    else if (type == NativeHealthTypeCatalog.CODE_INTERMENSTRUAL_BLEEDING) intermenstrualBleedingEvents30d++;
                }
            }
        }

        // Official ActivityCache records (entity 1): merge daily rings, official goals, pause status, and 30d history
        Map<String, HealthSampleDeduplicator.ActivityCacheObservation> newestCacheByDay = new HashMap<>();
        HealthSampleDeduplicator.ActivityCacheObservation latestOverallCache = null;
        int validActivityCaches = 0;
        for (HealthSampleDeduplicator.ActivityCacheObservation ac : dedup.activityCaches()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, ac.dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE) {
                unrecognized++;
                continue;
            }
            validActivityCaches++;
            HealthSampleDeduplicator.ActivityCacheObservation prevDay = newestCacheByDay.get(ac.dateIso());
            if (prevDay == null || ac.endReferenceSeconds() >= prevDay.endReferenceSeconds()) {
                newestCacheByDay.put(ac.dateIso(), ac);
            }
            if (latestOverallCache == null || ac.endReferenceSeconds() >= latestOverallCache.endReferenceSeconds()) {
                latestOverallCache = ac;
            }
        }
        for (Map.Entry<String, HealthSampleDeduplicator.ActivityCacheObservation> e : newestCacheByDay.entrySet()) {
            try {
                LocalDate day = LocalDate.parse(e.getKey());
                DayAccumulator acc = thirtyDay.get(day);
                HealthSampleDeduplicator.ActivityCacheObservation ac = e.getValue();
                if (acc != null) {
                    if (ac.energyBurnedKcal() != null) {
                        acc.activeEnergyKcal = Math.max(acc.activeEnergyKcal, ac.energyBurnedKcal());
                        acc.hasData = true;
                    }
                    if (ac.briskMinutes() != null) {
                        acc.exerciseMinutes = Math.max(acc.exerciseMinutes, ac.briskMinutes());
                        acc.hasData = true;
                    }
                    if (ac.activeHours() != null) {
                        acc.officialStandHours = Math.max(acc.officialStandHours, (int) Math.round(ac.activeHours()));
                        acc.hasData = true;
                    }
                    if (ac.stepCount() != null) {
                        acc.steps = Math.max(acc.steps, ac.stepCount().doubleValue());
                        acc.hasData = true;
                    }
                    if (ac.walkingAndRunningDistanceMeters() != null) {
                        acc.distanceMeters = Math.max(acc.distanceMeters, ac.walkingAndRunningDistanceMeters());
                        acc.hasData = true;
                    }
                }
            } catch (Exception ignored) { }
        }

        HealthSampleDeduplicator.ActivityCacheObservation todayCache = newestCacheByDay.get(today.toString());
        Double activeEnergy = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_ACTIVE_ENERGY),
                todayCache != null ? todayCache.energyBurnedKcal() : null);
        Double exerciseMin = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_APPLE_EXERCISE_TIME),
                todayCache != null ? todayCache.briskMinutes() : null);
        Double moveTimeMin = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_APPLE_MOVE_TIME),
                todayCache != null ? todayCache.moveMinutes() : null);
        Double stepsToday = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_STEP_COUNT),
                todayCache != null && todayCache.stepCount() != null ? todayCache.stepCount().doubleValue() : null);
        Double distWalkRun = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_WALKING_RUNNING),
                todayCache != null ? todayCache.walkingAndRunningDistanceMeters() : null);
        Double flightsToday = preferMax(todaySumsByCode.get(NativeHealthTypeCatalog.CODE_FLIGHTS_CLIMBED),
                todayCache != null && todayCache.flightsClimbed() != null ? todayCache.flightsClimbed().doubleValue() : null);

        Integer standHoursToday = standObservedToday ? todayStoodHours.cardinality() : null;
        if (todayCache != null && todayCache.activeHours() != null) {
            int acStand = (int) Math.round(todayCache.activeHours());
            standHoursToday = standHoursToday == null ? acStand : Math.max(standHoursToday, acStand);
        }
        boolean ringsPaused = todayCache != null && todayCache.paused();

        // Observed-only goals: prefer today's ActivityCache -> latest ActivityCache -> latest Goal quantity sample
        TimedValue calGoal = latestByCode.get(NativeHealthTypeCatalog.CODE_CALORIE_GOAL);
        TimedValue exGoal = latestByCode.get(NativeHealthTypeCatalog.CODE_EXERCISE_GOAL);
        TimedValue standGoal = latestByCode.get(NativeHealthTypeCatalog.CODE_STAND_HOUR_GOAL);
        TimedValue moveTimeGoal = latestByCode.get(NativeHealthTypeCatalog.CODE_MOVE_TIME_GOAL);
        TimedValue sleepGoal = latestByCode.get(NativeHealthTypeCatalog.CODE_SLEEP_DURATION_GOAL);

        Double activeEnergyGoal = firstPositive(
                todayCache != null ? todayCache.energyBurnedGoalKcal() : null,
                latestOverallCache != null ? latestOverallCache.energyBurnedGoalKcal() : null,
                calGoal != null ? calGoal.value() : null);
        Double exerciseGoal = firstPositive(
                todayCache != null ? todayCache.briskMinutesGoal() : null,
                latestOverallCache != null ? latestOverallCache.briskMinutesGoal() : null,
                exGoal != null ? exGoal.value() : null);
        Double standGoalRaw = firstPositive(
                todayCache != null ? todayCache.activeHoursGoal() : null,
                latestOverallCache != null ? latestOverallCache.activeHoursGoal() : null,
                standGoal != null ? standGoal.value() : null);
        Integer standHourGoal = standGoalRaw != null ? (int) Math.round(standGoalRaw) : null;
        Double moveTimeGoalVal = firstPositive(
                todayCache != null ? todayCache.moveMinutesGoal() : null,
                latestOverallCache != null ? latestOverallCache.moveMinutesGoal() : null,
                moveTimeGoal != null ? moveTimeGoal.value() : null);
        Double sleepDurationGoal = (sleepGoal != null && sleepGoal.value() > 0.0) ? sleepGoal.value() : null;

        allHeartRates.sort(Comparator.comparingLong(TimedValue::timestampMs));
        List<TimedValue> hrWindow = new ArrayList<>();
        long cutoff24h = nowMs - TWENTY_FOUR_HOURS_MS;
        for (TimedValue pt : allHeartRates) {
            if (pt.timestampMs() >= cutoff24h && pt.timestampMs() <= nowMs + FIVE_MINUTES_MS) {
                hrWindow.add(pt);
            }
        }
        List<TimedValue> hrSeries = downsampleTimedSeries(
                hrWindow.isEmpty() ? allHeartRates : hrWindow, MAX_HR_SERIES_POINTS);

        List<Integer> stoodHourList = new ArrayList<>();
        for (int h = todayStoodHours.nextSetBit(0); h >= 0; h = todayStoodHours.nextSetBit(h + 1)) {
            stoodHourList.add(h);
        }

        boolean anySevenDayData = false;
        boolean anyThirtyDayData = false;
        for (Map.Entry<LocalDate, DayAccumulator> e : thirtyDay.entrySet()) {
            if (e.getValue().hasData) {
                anyThirtyDayData = true;
                if (!e.getKey().isBefore(sevenDayStart)) anySevenDayData = true;
            }
        }
        List<DailyActivity> sevenDayList = new ArrayList<>(7);
        List<DailyActivity> thirtyDayList = new ArrayList<>(30);
        for (Map.Entry<LocalDate, DayAccumulator> e : thirtyDay.entrySet()) {
            DayAccumulator acc = e.getValue();
            DailyActivity row = new DailyActivity(
                    e.getKey().toString(),
                    acc.activeEnergyKcal,
                    acc.exerciseMinutes,
                    acc.effectiveStandHours(),
                    acc.steps,
                    acc.distanceMeters
            );
            if (anyThirtyDayData) thirtyDayList.add(row);
            if (anySevenDayData && !e.getKey().isBefore(sevenDayStart)) sevenDayList.add(row);
        }

        ActivitySummary activity = new ActivitySummary(
                today.toString(),
                activeEnergy,
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_BASAL_ENERGY),
                exerciseMin,
                moveTimeMin,
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_APPLE_STAND_TIME),
                standHoursToday,
                Collections.unmodifiableList(stoodHourList),
                stepsToday,
                distWalkRun,
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_CYCLING),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_SWIMMING),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_SWIMMING_STROKE_COUNT),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_PUSH_COUNT),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_WHEELCHAIR),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_DOWNHILL_SNOW_SPORTS),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_PADDLE_SPORTS),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_ROWING),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_CROSS_COUNTRY_SKIING),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DISTANCE_SKATING_SPORTS),
                flightsToday,
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_TIME_IN_DAYLIGHT),
                mindfulObservedToday ? mindfulMinutesToday : null,
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DIETARY_WATER),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DIETARY_ENERGY_CONSUMED),
                todaySumsByCode.get(NativeHealthTypeCatalog.CODE_DIETARY_CAFFEINE),
                activeEnergyGoal,
                exerciseGoal,
                standHourGoal,
                moveTimeGoalVal,
                sleepDurationGoal,
                ringsPaused,
                Collections.unmodifiableList(sevenDayList),
                Collections.unmodifiableList(thirtyDayList)
        );

        List<DailyVitals> vitalsTrendAll = new ArrayList<>(vitalsByDay.size());
        for (Map.Entry<LocalDate, DailyVitalsAccumulator> e : vitalsByDay.entrySet()) {
            DailyVitals dv = e.getValue().toDailyVitals(e.getKey());
            if (dv.hasAnyData()) vitalsTrendAll.add(dv);
        }
        List<DailyVitals> vitalsTrend7d = vitalsTrendAll.size() > MAX_VITALS_TREND_DAYS
                ? new ArrayList<>(vitalsTrendAll.subList(vitalsTrendAll.size() - MAX_VITALS_TREND_DAYS, vitalsTrendAll.size()))
                : vitalsTrendAll;

        VitalsSummary vitals = new VitalsSummary(
                latestByCode.get(NativeHealthTypeCatalog.CODE_HEART_RATE),
                hrTodayCount > 0 ? hrTodayMin : null,
                hrTodayCount > 0 ? hrTodayMax : null,
                hrTodayCount > 0 ? (hrTodaySum / hrTodayCount) : null,
                Collections.unmodifiableList(hrSeries),
                latestByCode.get(NativeHealthTypeCatalog.CODE_RESTING_HEART_RATE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_HEART_RATE_AVG),
                latestByCode.get(NativeHealthTypeCatalog.CODE_HR_RECOVERY_1MIN),
                latestByCode.get(NativeHealthTypeCatalog.CODE_HRV_SDNN),
                latestByCode.get(NativeHealthTypeCatalog.CODE_OXYGEN_SATURATION),
                Double.isFinite(spo2TodayMin) ? spo2TodayMin : null,
                Double.isFinite(spo2TodayMax) ? spo2TodayMax : null,
                latestByCode.get(NativeHealthTypeCatalog.CODE_RESPIRATORY_RATE),
                Double.isFinite(respTodayMin) ? respTodayMin : null,
                Double.isFinite(respTodayMax) ? respTodayMax : null,
                latestByCode.get(NativeHealthTypeCatalog.CODE_WRIST_TEMPERATURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BODY_TEMPERATURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BASAL_BODY_TEMPERATURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_VO2_MAX),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BP_SYSTOLIC),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BP_DIASTOLIC),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BLOOD_GLUCOSE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BREATHING_DISTURBANCES),
                latestByCode.get(NativeHealthTypeCatalog.CODE_ENV_AUDIO_EXPOSURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_HEADPHONE_AUDIO_EXPOSURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_ENV_SOUND_REDUCTION),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BODY_MASS),
                latestByCode.get(NativeHealthTypeCatalog.CODE_HEIGHT),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BMI),
                latestByCode.get(NativeHealthTypeCatalog.CODE_BODY_FAT),
                latestByCode.get(NativeHealthTypeCatalog.CODE_LEAN_BODY_MASS),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WAIST_CIRCUMFERENCE),
                highHrEvents7d,
                lowHrEvents7d,
                irregularRhythmEvents7d,
                sleepApneaEvents7d,
                hypertensionEvents30d,
                lowCardioFitnessEvents30d,
                audioExposureEvents7d,
                headphoneAudioExposureEvents7d,
                walkingSteadinessEvents30d,
                Collections.unmodifiableList(vitalsTrend7d)
        );

        TimedValue effortScore = latestByCode.get(NativeHealthTypeCatalog.CODE_WORKOUT_EFFORT);
        if (effortScore == null) effortScore = latestByCode.get(NativeHealthTypeCatalog.CODE_ESTIMATED_WORKOUT_EFFORT);
        PerformanceSummary performance = new PerformanceSummary(
                latestByCode.get(NativeHealthTypeCatalog.CODE_RUNNING_POWER),
                latestByCode.get(NativeHealthTypeCatalog.CODE_RUNNING_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_RUNNING_STRIDE_LENGTH),
                latestByCode.get(NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION),
                latestByCode.get(NativeHealthTypeCatalog.CODE_RUNNING_GROUND_CONTACT_TIME),
                latestByCode.get(NativeHealthTypeCatalog.CODE_CYCLING_POWER),
                latestByCode.get(NativeHealthTypeCatalog.CODE_CYCLING_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_CYCLING_CADENCE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_CYCLING_FTP),
                latestByCode.get(NativeHealthTypeCatalog.CODE_UNDERWATER_DEPTH),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WATER_TEMPERATURE),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_STEP_LENGTH),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_DOUBLE_SUPPORT),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_ASYMMETRY),
                latestByCode.get(NativeHealthTypeCatalog.CODE_WALKING_STEADINESS),
                latestByCode.get(NativeHealthTypeCatalog.CODE_SIX_MINUTE_WALK),
                latestByCode.get(NativeHealthTypeCatalog.CODE_STAIR_ASCENT_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_STAIR_DESCENT_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_ROWING_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_CROSS_COUNTRY_SKIING_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_PADDLE_SPORTS_SPEED),
                latestByCode.get(NativeHealthTypeCatalog.CODE_PHYSICAL_EFFORT),
                latestByCode.get(NativeHealthTypeCatalog.CODE_AFIB_BURDEN),
                effortScore
        );

        List<Map.Entry<String, Integer>> sortedSymptoms = new ArrayList<>(symptomCounts7d.entrySet());
        sortedSymptoms.sort(Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()));
        Map<String, Integer> topSymptoms = new LinkedHashMap<>();
        for (int i = 0; i < sortedSymptoms.size() && i < MAX_RECENT_SYMPTOMS; i++) {
            Map.Entry<String, Integer> entry = sortedSymptoms.get(i);
            topSymptoms.put(entry.getKey(), entry.getValue());
        }
        WellnessSummary wellness = new WellnessSummary(
                handwashingEventsToday,
                handwashingDurationCount > 0 ? (handwashingDurationSumSec / handwashingDurationCount) : null,
                toothbrushingEventsToday,
                menstrualFlowLatest,
                intermenstrualBleedingEvents30d,
                ovulationTestLatest,
                cervicalMucusLatest,
                Collections.unmodifiableMap(topSymptoms)
        );

        // ECG recordings sorted newest-first
        List<HealthSampleDeduplicator.EcgObservation> validEcgs = new ArrayList<>();
        for (HealthSampleDeduplicator.EcgObservation e : dedup.ecgSamples()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, e.dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ECG) { unrecognized++; continue; }
            validEcgs.add(e);
        }
        validEcgs.sort(Comparator.comparingDouble(HealthSampleDeduplicator.EcgObservation::endReferenceSeconds).reversed());
        List<EcgItem> ecgItems = new ArrayList<>(Math.min(validEcgs.size(), MAX_ECG_RECORDS));
        for (int i = 0; i < validEcgs.size() && ecgItems.size() < MAX_ECG_RECORDS; i++) {
            HealthSampleDeduplicator.EcgObservation e = validEcgs.get(i);
            ecgItems.add(new EcgItem(
                    e.classificationCode(),
                    e.classificationLabel() != null ? e.classificationLabel() : NativeHealthEcgCodec.classificationLabel(e.classificationCode()),
                    NativeHealthSleepCatalog.toEpochMillis(e.startReferenceSeconds()),
                    NativeHealthSleepCatalog.toEpochMillis(e.endReferenceSeconds()),
                    e.averageHeartRateBpm(),
                    e.symptomsStatus(),
                    e.samplingFrequencyHz(),
                    e.totalVoltageSamples(),
                    e.waveformPreviewUv() == null ? new float[0] : e.waveformPreviewUv().clone()
            ));
        }

        // Valid GPS routes for workout correlation
        List<HealthSampleDeduplicator.RouteObservation> validRoutes = new ArrayList<>();
        for (HealthSampleDeduplicator.RouteObservation r : dedup.routes()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, r.dataType());
            if (def == null || def.code() != NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE) { unrecognized++; continue; }
            validRoutes.add(r);
        }

        // Workouts sorted newest-first, correlated with active HR + GPS routes
        List<HealthSampleDeduplicator.WorkoutObservation> sortedWorkouts = new ArrayList<>();
        for (HealthSampleDeduplicator.WorkoutObservation w : dedup.workouts()) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, w.dataType());
            if (def == null || !def.workout()) { unrecognized++; continue; }
            sortedWorkouts.add(w);
        }
        sortedWorkouts.sort(Comparator
                .comparingDouble(HealthSampleDeduplicator.WorkoutObservation::endReferenceSeconds).reversed()
                .thenComparing(Comparator.comparingDouble(
                        HealthSampleDeduplicator.WorkoutObservation::startReferenceSeconds).reversed()));

        List<WorkoutItem> workoutItems = new ArrayList<>(Math.min(sortedWorkouts.size(), MAX_WORKOUTS));
        for (int i = 0; i < sortedWorkouts.size() && workoutItems.size() < MAX_WORKOUTS; i++) {
            HealthSampleDeduplicator.WorkoutObservation w = sortedWorkouts.get(i);
            long startMs = NativeHealthSleepCatalog.toEpochMillis(w.startReferenceSeconds());
            long endMs = NativeHealthSleepCatalog.toEpochMillis(w.endReferenceSeconds());
            double fallbackDuration = Math.max(0.0, w.endReferenceSeconds() - w.startReferenceSeconds());
            double durationSec = (w.durationSeconds() != null && Double.isFinite(w.durationSeconds()) && w.durationSeconds() > 0.0)
                    ? w.durationSeconds() : fallbackDuration;
            double[] hrStats = correlateWorkoutHeartRate(allHeartRates, startMs, endMs);
            WorkoutRoute route = correlateWorkoutRoute(validRoutes, startMs, endMs);
            workoutItems.add(new WorkoutItem(
                    w.activityType(),
                    w.activityLabel() != null && !w.activityLabel().isBlank() ? w.activityLabel() : "Workout",
                    startMs,
                    endMs,
                    durationSec,
                    w.totalEnergyBurnedKcal(),
                    w.totalBasalEnergyBurnedKcal(),
                    w.totalDistanceMeters(),
                    w.totalSwimmingStrokeCount(),
                    w.totalFlightsClimbed(),
                    hrStats != null ? hrStats[0] : null,
                    hrStats != null ? hrStats[1] : null,
                    route
            ));
        }

        List<HealthSampleDeduplicator.CategoryObservation> validSleep = NativeHealthTypeCatalog.isSupportedBuild(build)
                ? dedup.sleepCategories() : Collections.emptyList();
        HealthSleepAggregator.SleepSessionSummary sleep = HealthSleepAggregator.aggregate(validSleep, effectiveZone);
        List<HealthSleepAggregator.DailySleep> sleepSevenDayTrend =
                HealthSleepAggregator.aggregateSevenDayTrend(validSleep, effectiveZone);

        Map<String, TodayTotalSnapshot> todayTotals = new TreeMap<>();
        for (Map.Entry<String, double[]> e : todayTotalsAccum.entrySet()) {
            todayTotals.put(e.getKey(), new TodayTotalSnapshot(
                    e.getKey(), e.getValue()[0],
                    todayTotalsUnits.getOrDefault(e.getKey(), ""),
                    todayTotalsCount.getOrDefault(e.getKey(), 0)
            ));
        }

        Meta meta = new Meta(
                SCHEMA_VERSION,
                nowMs,
                effectiveZone.getId(),
                build,
                dedup.quantities().size(),
                dedup.categories().size(),
                workoutItems.size(),
                validActivityCaches,
                ecgItems.size(),
                validRoutes.size(),
                dedup.retiredStoredSamples(),
                dedup.tombstones(),
                unrecognized,
                Collections.unmodifiableMap(latestMetrics),
                Collections.unmodifiableMap(latestCategories),
                Collections.unmodifiableMap(todayTotals)
        );

        HealthObservationSummary.Snapshot observationSummary = new HealthObservationSummary.Snapshot(
                dedup.uniqueActiveSamples(),
                dedup.quantities().size(),
                dedup.categories().size(),
                unrecognized,
                dedup.storedRowDuplicates(),
                dedup.sleepRowDuplicates(),
                dedup.storedVersionedSamples(),
                dedup.sleepVersionedSamples(),
                dedup.tombstones(),
                dedup.tombstoneTypes(),
                dedup.tombstoneSleepRows(),
                dedup.retiredStoredSamples(),
                dedup.retiredSleepSamples(),
                dedup.activeCountsByCode(),
                sleep
        );

        return new Snapshot(
                meta,
                activity,
                vitals,
                performance,
                wellness,
                sleep,
                sleepSevenDayTrend,
                Collections.unmodifiableList(ecgItems),
                Collections.unmodifiableList(workoutItems),
                observationSummary
        );
    }

    static NormalizedValue normalizeQuantity(HealthSampleDeduplicator.QuantityObservation q,
                                             NativeHealthTypeCatalog.Definition def) {
        double rawValue;
        String rawUnit;
        if (q.canonicalValue() != null && Double.isFinite(q.canonicalValue())) {
            rawValue = q.canonicalValue();
            rawUnit = def.canonicalUnit();
        } else if (q.originalValue() != null && Double.isFinite(q.originalValue())) {
            rawValue = q.originalValue();
            rawUnit = q.originalUnit() != null ? q.originalUnit() : def.canonicalUnit();
        } else {
            return null;
        }

        double value = rawValue;
        String unit = rawUnit != null ? rawUnit : "";
        long code = def.code();
        String canonicalUnit = def.canonicalUnit();

        if ("count/s".equals(unit)) {
            value = rawValue * 60.0;
            if (code == NativeHealthTypeCatalog.CODE_HEART_RATE || def.identifier().contains("HeartRate")) {
                unit = "bpm";
            } else if (code == NativeHealthTypeCatalog.CODE_RESPIRATORY_RATE) {
                unit = "breaths/min";
            } else {
                unit = "count/min";
            }
        } else if ("count/min".equals(unit)) {
            if (def.identifier().contains("HeartRate")) unit = "bpm";
            else if (code == NativeHealthTypeCatalog.CODE_RESPIRATORY_RATE) unit = "breaths/min";
        } else if ("%".equals(unit)) {
            if (rawValue >= 0.0 && rawValue <= 1.0) value = rawValue * 100.0;
        } else if (code == NativeHealthTypeCatalog.CODE_SLEEP_DURATION_GOAL && "s".equals(unit)) {
            value = rawValue / 60.0; unit = "min";
        } else if (code == NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION) {
            if ("m".equals(unit)) {
                value = rawValue * 100.0; unit = "cm";
            } else if ("mm".equals(unit)) {
                value = rawValue / 10.0; unit = "cm";
            } else if ("in".equals(unit)) {
                value = rawValue * 2.54; unit = "cm";
            } else if ("ft".equals(unit)) {
                value = rawValue * 30.48; unit = "cm";
            } else if ("yd".equals(unit)) {
                value = rawValue * 91.44; unit = "cm";
            }
        } else if ("m".equals(canonicalUnit)) {
            if ("km".equals(unit)) {
                value = rawValue * 1000.0; unit = "m";
            } else if ("mi".equals(unit)) {
                value = rawValue * 1609.344; unit = "m";
            } else if ("yd".equals(unit)) {
                value = rawValue * 0.9144; unit = "m";
            } else if ("ft".equals(unit)) {
                value = rawValue * 0.3048; unit = "m";
            } else if ("in".equals(unit)) {
                value = rawValue * 0.0254; unit = "m";
            } else if ("cm".equals(unit)) {
                value = rawValue / 100.0; unit = "m";
            } else if ("mm".equals(unit)) {
                value = rawValue / 1000.0; unit = "m";
            }
        } else if ("m/s".equals(canonicalUnit)) {
            if ("km/hr".equals(unit) || "km/h".equals(unit)) {
                value = rawValue / 3.6; unit = "m/s";
            } else if ("mi/hr".equals(unit) || "mi/h".equals(unit) || "mph".equals(unit)) {
                value = rawValue * 0.44704; unit = "m/s";
            } else if ("ft/s".equals(unit)) {
                value = rawValue * 0.3048; unit = "m/s";
            }
        } else if (code == NativeHealthTypeCatalog.CODE_DIETARY_CAFFEINE) {
            if ("g".equals(unit)) {
                value = rawValue * 1000.0; unit = "mg";
            } else if ("mcg".equals(unit) || "ug".equals(unit)) {
                value = rawValue / 1000.0; unit = "mg";
            } else if ("mg".equals(unit)) {
                unit = "mg";
            }
        } else if ("cal".equals(unit)) {
            value = rawValue / 1000.0; unit = "kcal";
        } else if ("kJ".equals(unit)) {
            value = rawValue / 4.184; unit = "kcal";
        } else if ("degF".equals(unit)) {
            value = (rawValue - 32.0) * 5.0 / 9.0; unit = "degC";
        } else if ("lb".equals(unit)) {
            value = rawValue * 0.45359237; unit = "kg";
        } else if ("L".equals(unit) && "mL".equals(canonicalUnit)) {
            value = rawValue * 1000.0; unit = "mL";
        } else if ("fl_oz_us".equals(unit) && "mL".equals(canonicalUnit)) {
            value = rawValue * 29.5735295625; unit = "mL";
        } else if ("hr".equals(unit) && isDurationMinuteCode(code)) {
            value = rawValue * 60.0; unit = "min";
        } else if ("s".equals(unit) && isDurationMinuteCode(code)) {
            value = rawValue / 60.0; unit = "min";
        } else if ("s".equals(unit) && isDurationMillisCode(code)) {
            value = rawValue * 1000.0; unit = "ms";
        } else if (code == NativeHealthTypeCatalog.CODE_BLOOD_GLUCOSE
                && ("mmol<180.15588000005408>/L".equals(unit) || "mmol/L".equals(unit))) {
            value = rawValue * 18.015588; unit = "mg/dL";
        }

        if (!Double.isFinite(value)) return null;
        if (value < 0.0 && !isTemperatureCode(code)) return null;
        return new NormalizedValue(value, unit);
    }

    private static Double preferMax(Double a, Double b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    private static Double firstPositive(Double... candidates) {
        for (Double v : candidates) {
            if (v != null && Double.isFinite(v) && v > 0.0) return v;
        }
        return null;
    }

    private static boolean isDurationMinuteCode(long code) {
        return code == NativeHealthTypeCatalog.CODE_APPLE_EXERCISE_TIME
                || code == NativeHealthTypeCatalog.CODE_APPLE_MOVE_TIME
                || code == NativeHealthTypeCatalog.CODE_APPLE_STAND_TIME
                || code == NativeHealthTypeCatalog.CODE_TIME_IN_DAYLIGHT
                || code == NativeHealthTypeCatalog.CODE_EXERCISE_GOAL
                || code == NativeHealthTypeCatalog.CODE_MOVE_TIME_GOAL
                || code == NativeHealthTypeCatalog.CODE_SLEEP_DURATION_GOAL;
    }

    private static boolean isDurationMillisCode(long code) {
        return code == NativeHealthTypeCatalog.CODE_HRV_SDNN
                || code == NativeHealthTypeCatalog.CODE_RUNNING_GROUND_CONTACT_TIME;
    }

    private static boolean isTemperatureCode(long code) {
        return code == NativeHealthTypeCatalog.CODE_BODY_TEMPERATURE
                || code == NativeHealthTypeCatalog.CODE_WRIST_TEMPERATURE
                || code == NativeHealthTypeCatalog.CODE_BASAL_BODY_TEMPERATURE
                || code == NativeHealthTypeCatalog.CODE_WATER_TEMPERATURE;
    }

    private static List<TimedValue> downsampleTimedSeries(List<TimedValue> sorted, int maxPoints) {
        if (sorted.size() <= maxPoints) return new ArrayList<>(sorted);
        List<TimedValue> out = new ArrayList<>(maxPoints);
        int n = sorted.size();
        for (int i = 0; i < maxPoints; i++) {
            int idx = (int) Math.round((long) i * (n - 1) / (double) (maxPoints - 1));
            out.add(sorted.get(idx));
        }
        return out;
    }

    private static double[] correlateWorkoutHeartRate(List<TimedValue> sortedHeartRates,
                                                      long workoutStartMs, long workoutEndMs) {
        if (sortedHeartRates.isEmpty() || workoutEndMs < workoutStartMs) return null;
        long loMs = workoutStartMs - WORKOUT_HR_PADDING_MS;
        long hiMs = workoutEndMs + WORKOUT_HR_PADDING_MS;
        int lo = 0, hi = sortedHeartRates.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sortedHeartRates.get(mid).timestampMs() < loMs) lo = mid + 1;
            else hi = mid;
        }
        double sum = 0.0, max = Double.NEGATIVE_INFINITY;
        int count = 0;
        for (int i = lo; i < sortedHeartRates.size(); i++) {
            TimedValue pt = sortedHeartRates.get(i);
            if (pt.timestampMs() > hiMs) break;
            sum += pt.value();
            if (pt.value() > max) max = pt.value();
            count++;
        }
        return count > 0 ? new double[]{sum / count, max} : null;
    }

    private static WorkoutRoute correlateWorkoutRoute(
            List<HealthSampleDeduplicator.RouteObservation> routes,
            long workoutStartMs, long workoutEndMs) {
        if (routes.isEmpty() || workoutEndMs < workoutStartMs) return null;
        HealthSampleDeduplicator.RouteObservation best = null;
        long bestOverlap = -1L;
        for (HealthSampleDeduplicator.RouteObservation r : routes) {
            long rStart = NativeHealthSleepCatalog.toEpochMillis(r.startReferenceSeconds());
            long rEnd = NativeHealthSleepCatalog.toEpochMillis(r.endReferenceSeconds());
            long overlapStart = Math.max(workoutStartMs - WORKOUT_ROUTE_PADDING_MS, rStart);
            long overlapEnd = Math.min(workoutEndMs + WORKOUT_ROUTE_PADDING_MS, rEnd);
            long overlap = overlapEnd - overlapStart;
            if (overlap >= 0 && overlap > bestOverlap) {
                bestOverlap = overlap;
                best = r;
            }
        }
        if (best == null) return null;
        return new WorkoutRoute(
                best.totalPoints(),
                best.elevationGainMeters(),
                best.minAltitudeMeters(),
                best.maxAltitudeMeters(),
                best.points()
        );
    }
}
