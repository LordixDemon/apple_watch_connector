package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class HealthDashboardProjectorTest {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final Instant NOW = Instant.parse("2026-12-01T15:00:00Z");
    private static final double TODAY_START_REF =
            Instant.parse("2026-12-01T00:00:00Z").getEpochSecond()
                    - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;

    @Test
    public void normalizesAllVitalsUnitsAndRetiresTombstonedMetrics() {
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);

        // Heart rate: count/s -> bpm (1.2 count/s = 72 bpm, 1.5 count/s = 90 bpm)
        UUID hr1 = UUID.randomUUID();
        UUID hr2 = UUID.randomUUID();
        UUID hrDeleted = UUID.randomUUID();
        builder.addQuantity(hr1, 5L, TODAY_START_REF + 3600, TODAY_START_REF + 3605, 1.2, null, null);
        builder.addQuantity(hr2, 5L, TODAY_START_REF + 7200, TODAY_START_REF + 7205, 1.5, null, null);
        // Tombstoned newer HR (180 bpm) MUST NOT appear as latest or affect today max!
        builder.addQuantity(hrDeleted, 5L, TODAY_START_REF + 10800, TODAY_START_REF + 10805, 3.0, null, null);
        builder.addDeleted(hrDeleted, 5L);

        // Resting HR (118) is already count/min -> MUST NOT multiply by 60!
        builder.addQuantity(UUID.randomUUID(), 118L, TODAY_START_REF + 3600, TODAY_START_REF + 3600, 56.0, null, null);
        // Walking HR avg (137) is already count/min
        builder.addQuantity(UUID.randomUUID(), 137L, TODAY_START_REF + 5000, TODAY_START_REF + 5000, 98.0, null, null);
        // HR recovery (266) is count/min
        builder.addQuantity(UUID.randomUUID(), 266L, TODAY_START_REF + 6000, TODAY_START_REF + 6000, 34.0, null, null);
        // HRV SDNN (139) is ms
        builder.addQuantity(UUID.randomUUID(), 139L, TODAY_START_REF + 4000, TODAY_START_REF + 4000, 64.5, null, null);
        // SpO2 (14) stored 0..1 -> x100 = 98%
        builder.addQuantity(UUID.randomUUID(), 14L, TODAY_START_REF + 3600, TODAY_START_REF + 3600, 0.96, null, null);
        builder.addQuantity(UUID.randomUUID(), 14L, TODAY_START_REF + 7200, TODAY_START_REF + 7200, 0.98, null, null);
        // Respiratory rate (61) stored count/s -> x60 = 15 breaths/min
        builder.addQuantity(UUID.randomUUID(), 61L, TODAY_START_REF + 3600, TODAY_START_REF + 3600, 0.25, null, null);
        // Wrist temp (256) degC, VO2Max (124), BP (16/17), Breathing Disturbances (275), Audio (172)
        builder.addQuantity(UUID.randomUUID(), 256L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 36.4, null, null);
        builder.addQuantity(UUID.randomUUID(), 124L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 48.2, null, null);
        builder.addQuantity(UUID.randomUUID(), 16L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 118.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 17L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 76.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 275L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 3.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 172L, TODAY_START_REF + 3000, TODAY_START_REF + 3000, 62.5, null, null);
        // Body mass (3) kg & body fat (1) fraction 0.175 -> 17.5%
        builder.addQuantity(UUID.randomUUID(), 3L, TODAY_START_REF + 2000, TODAY_START_REF + 2000, 78.4, null, null);
        builder.addQuantity(UUID.randomUUID(), 1L, TODAY_START_REF + 2000, TODAY_START_REF + 2000, 0.175, null, null);
        // Alerts: 1 High HR event today
        builder.addCategory(UUID.randomUUID(), 140L, TODAY_START_REF + 8000, TODAY_START_REF + 8600, 0L);

        HealthDashboardProjector.Snapshot snap = builder.build();
        HealthDashboardProjector.VitalsSummary v = snap.vitals();

        assertEquals(90.0, v.heartRateLatest().value(), 1e-6);
        assertEquals(72.0, v.heartRateTodayMin(), 1e-6);
        assertEquals(90.0, v.heartRateTodayMax(), 1e-6);
        assertEquals(81.0, v.heartRateTodayAvg(), 1e-6);
        assertEquals(2, v.heartRateRecentSeries().size());
        assertEquals(56.0, v.restingHeartRateBpm().value(), 1e-6);
        assertEquals(98.0, v.walkingHeartRateAvgBpm().value(), 1e-6);
        assertEquals(34.0, v.heartRateRecoveryBpm().value(), 1e-6);
        assertEquals(64.5, v.hrvSdnnMs().value(), 1e-6);
        assertEquals(98.0, v.oxygenSaturationPct().value(), 1e-6);
        assertEquals(96.0, v.oxygenSaturationTodayMin(), 1e-6);
        assertEquals(98.0, v.oxygenSaturationTodayMax(), 1e-6);
        assertEquals(15.0, v.respiratoryRateBpm().value(), 1e-6);
        assertEquals(36.4, v.wristTemperatureC().value(), 1e-6);
        assertEquals(48.2, v.vo2Max().value(), 1e-6);
        assertEquals(118.0, v.bloodPressureSystolicMmHg().value(), 1e-6);
        assertEquals(76.0, v.bloodPressureDiastolicMmHg().value(), 1e-6);
        assertEquals(3.0, v.breathingDisturbances().value(), 1e-6);
        assertEquals(62.5, v.environmentalAudioDb().value(), 1e-6);
        assertEquals(78.4, v.bodyMassKg().value(), 1e-6);
        assertEquals(17.5, v.bodyFatPct().value(), 1e-6);
        assertEquals(1, v.highHeartRateEvents7d());
        assertEquals(0, v.sleepApneaEvents7d());

        // Compatibility latestMetrics must NOT contain the tombstoned 180 bpm sample
        assertEquals(90.0, snap.meta().latestMetrics().get("HKQuantityTypeIdentifierHeartRate").value(), 1e-6);
        assertEquals(1, snap.meta().retiredSamples());
    }

    @Test
    public void projectsActivityRingsDistinctStandHoursObservedOnlyGoalsAndSevenDayTrend() {
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S303", UTC, NOW);

        // Today cumulative samples (with a duplicate UUID that must collapse)
        UUID stepsDup = UUID.randomUUID();
        builder.addQuantity(stepsDup, 7L, TODAY_START_REF + 3600, TODAY_START_REF + 3900, 1200.0, null, null);
        builder.addQuantity(stepsDup, 7L, TODAY_START_REF + 3600, TODAY_START_REF + 3900, 1200.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 7L, TODAY_START_REF + 7200, TODAY_START_REF + 7500, 3300.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 10L, TODAY_START_REF + 3600, TODAY_START_REF + 7200, 420.5, null, null);
        builder.addQuantity(UUID.randomUUID(), 9L, TODAY_START_REF + 0, TODAY_START_REF + 3600, 950.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 75L, TODAY_START_REF + 3600, TODAY_START_REF + 5400, 28.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 8L, TODAY_START_REF + 3600, TODAY_START_REF + 7200, 3450.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 12L, TODAY_START_REF + 3600, TODAY_START_REF + 3900, 6.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 279L, TODAY_START_REF + 3600, TODAY_START_REF + 5400, 35.0, null, null);
        builder.addCategory(UUID.randomUUID(), 99L, TODAY_START_REF + 10000, TODAY_START_REF + 10600, 0L); // 10 min mindful

        // AppleStandHour (70): 0 = Stood, 1 = Idle. Duplicate stood rows in hour 8 count once!
        builder.addCategory(UUID.randomUUID(), 70L, TODAY_START_REF + 8 * 3600, TODAY_START_REF + 9 * 3600, 0L);
        builder.addCategory(UUID.randomUUID(), 70L, TODAY_START_REF + 8 * 3600 + 60, TODAY_START_REF + 9 * 3600, 0L);
        builder.addCategory(UUID.randomUUID(), 70L, TODAY_START_REF + 9 * 3600, TODAY_START_REF + 10 * 3600, 1L); // Idle
        builder.addCategory(UUID.randomUUID(), 70L, TODAY_START_REF + 11 * 3600, TODAY_START_REF + 12 * 3600, 0L);

        // Yesterday activity for 7-day trend
        double yesterdayRef = TODAY_START_REF - 86400.0;
        builder.addQuantity(UUID.randomUUID(), 10L, yesterdayRef + 3600, yesterdayRef + 7200, 610.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 7L, yesterdayRef + 3600, yesterdayRef + 7200, 8200.0, null, null);

        // Observed goals: calorie (67) + sleep duration (197 in seconds -> min). Exercise/Stand goals intentionally absent!
        builder.addQuantity(UUID.randomUUID(), 67L, yesterdayRef, yesterdayRef, 600.0, null, null);
        builder.addQuantity(UUID.randomUUID(), 197L, yesterdayRef, yesterdayRef, 28800.0, null, null); // 8h = 480m

        HealthDashboardProjector.Snapshot snap = builder.build();
        HealthDashboardProjector.ActivitySummary a = snap.activity();

        assertEquals("2026-12-01", a.dateIso());
        assertEquals(4500.0, a.steps(), 1e-6);
        assertEquals(420.5, a.activeEnergyKcal(), 1e-6);
        assertEquals(950.0, a.basalEnergyKcal(), 1e-6);
        assertEquals(28.0, a.exerciseMinutes(), 1e-6);
        assertEquals(3450.0, a.distanceWalkingRunningMeters(), 1e-6);
        assertEquals(6.0, a.flightsClimbed(), 1e-6);
        assertEquals(35.0, a.timeInDaylightMinutes(), 1e-6);
        assertEquals(10.0, a.mindfulMinutes(), 1e-6);
        assertEquals(Integer.valueOf(2), a.standHours());
        assertEquals(List.of(8, 11), a.stoodHourIndices());

        // Observed goals present; unobserved goals MUST stay null
        assertEquals(600.0, a.activeEnergyGoalKcal(), 1e-6);
        assertEquals(480.0, a.sleepDurationGoalMinutes(), 1e-6);
        assertNull(a.exerciseGoalMinutes());
        assertNull(a.standHourGoal());
        assertNull(a.moveTimeGoalMinutes());

        assertEquals(7, a.sevenDayTrend().size());
        assertEquals("2026-11-30", a.sevenDayTrend().get(5).dateIso());
        assertEquals(610.0, a.sevenDayTrend().get(5).activeEnergyKcal(), 1e-6);
        assertEquals(8200.0, a.sevenDayTrend().get(5).steps(), 1e-6);
        assertEquals("2026-12-01", a.sevenDayTrend().get(6).dateIso());
        assertEquals(2, a.sevenDayTrend().get(6).standHours());
    }

    @Test
    public void decodesWorkoutsViaRecordCorrelatesHeartRateAndProducesSleepHypnogramSegments() {
        UUID workoutUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        UUID retiredWorkoutUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        double wStart = TODAY_START_REF + 9 * 3600;
        double wEnd = TODAY_START_REF + 9 * 3600 + 1800; // 30m

        byte[] workoutCollection = encodeWorkoutCollection(workoutUuid, 52L, wStart, wEnd, 1800.0, 210.5, 2850.0, true);
        byte[] cell = ByteBuffer.allocate(8 + workoutCollection.length)
                .putInt(5).putInt(0).put(workoutCollection).array();

        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);
        try (HealthObservationRecord record = HealthObservationRecord.decode("WORKOUT", cell)) {
            assertEquals("WORKOUT", record.kind());
            assertTrue(record.definition("23S620").workout());
            assertEquals("Indoor Walk", record.workoutSummary().activityLabel());
            builder.accept(record);
        }

        // Retired workout must not appear
        builder.addWorkout(retiredWorkoutUuid, 79L, wStart - 7200, wStart - 5400, 37L, "Running",
                1800.0, 320.0, 5000.0, null);
        builder.addDeleted(retiredWorkoutUuid, 79L);

        // Heart rate points: two inside workout (120 bpm, 150 bpm) and one outside (60 bpm)
        builder.addQuantity(UUID.randomUUID(), 5L, wStart + 300, wStart + 305, 2.0, null, null);   // 120 bpm
        builder.addQuantity(UUID.randomUUID(), 5L, wStart + 900, wStart + 905, 2.5, null, null);   // 150 bpm
        builder.addQuantity(UUID.randomUUID(), 5L, wEnd + 600, wEnd + 605, 1.0, null, null);       // 60 bpm outside

        // Sleep stages producing hypnogram segments: Core (30m) -> Deep (20m) -> Awake (5m) -> REM (25m)
        double nightStart = TODAY_START_REF + 3600;
        builder.addCategory(UUID.randomUUID(), 63L, nightStart, nightStart + 30 * 60, 3L);
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 30 * 60, nightStart + 50 * 60, 4L);
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 50 * 60, nightStart + 55 * 60, 2L);
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 55 * 60, nightStart + 80 * 60, 5L);

        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(1, snap.workouts().size());
        HealthDashboardProjector.WorkoutItem w = snap.workouts().get(0);
        assertEquals(Long.valueOf(52L), w.activityType());
        assertEquals("Indoor Walk", w.activityLabel());
        assertEquals(1800.0, w.durationSeconds(), 1e-6);
        assertEquals(210.5, w.totalEnergyBurnedKcal(), 1e-6);
        assertEquals(2850.0, w.totalDistanceMeters(), 1e-6);
        assertEquals(135.0, w.avgHeartRateBpm(), 1e-6);
        assertEquals(150.0, w.maxHeartRateBpm(), 1e-6);

        assertTrue(snap.sleep().sleepPresent());
        assertEquals(4, snap.sleep().segments().size());
        assertEquals(3, snap.sleep().segments().get(0).stageCode());
        assertEquals(4, snap.sleep().segments().get(1).stageCode());
        assertEquals(2, snap.sleep().segments().get(2).stageCode());
        assertEquals(5, snap.sleep().segments().get(3).stageCode());

        // Encode JSON & verify size cap and privacy (no UUIDs ever emitted!)
        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= HealthDashboardJsonCodec.MAX_JSON_BYTES);
        assertTrue(json.contains("\"schemaVersion\":2"));
        assertTrue(json.contains("\"activityLabel\":\"Indoor Walk\""));
        assertTrue(json.contains("\"avgHeartRateBpm\":135"));
        assertTrue(json.contains("\"segments\":["));
        assertFalse(json.contains(workoutUuid.toString()));
        assertFalse(json.contains("totalSwimmingStrokeCount"));
        assertFalse(json.contains("totalFlightsClimbed"));
        assertFalse(snap.toString().contains("Indoor Walk"));
        assertFalse(snap.toLogLine().contains("210.5"));
        assertTrue(snap.toLogLine().contains("values/UUIDs logged=false"));
    }

    @Test
    public void normalizesAllAddedOriginalUnitsAndPropagatesSwimStrokesAndFlightsClimbed() {
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);

        // Energy: kJ -> kcal (/ 4.184)
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_ACTIVE_ENERGY,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 418.4, "kJ");
        // Distance: mi, yd, ft, in -> m
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_WALKING_RUNNING,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 1.0, "mi");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_CYCLING,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 100.0, "yd");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_SIX_MINUTE_WALK,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 1000.0, "ft");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HEIGHT,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 70.0, "in");
        // Water: fl_oz_us -> mL
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DIETARY_WATER,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 10.0, "fl_oz_us");
        // HRV & Ground Contact Time: s -> ms (* 1000)
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HRV_SDNN,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.065, "s");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_GROUND_CONTACT_TIME,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.245, "s");
        // Vertical oscillation: m -> cm and mm -> cm
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.085, "m");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 200, TODAY_START_REF + 200, null, 92.0, "mm");
        // Blood glucose (code 15): mmol<180.15588000005408>/L and mmol/L -> mg/dL
        builder.addQuantity(UUID.randomUUID(), 15L,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 5.5, "mmol<180.15588000005408>/L");
        builder.addQuantity(UUID.randomUUID(), 15L,
                TODAY_START_REF + 200, TODAY_START_REF + 200, null, 6.0, "mmol/L");

        // Workout decoded via HealthObservationRecord carrying totalSwimmingStrokeCount (field 10) & totalFlightsClimbed (field 11)
        UUID swimUuid = UUID.randomUUID();
        double wStart = TODAY_START_REF + 3600;
        double wEnd = wStart + 1800;
        byte[] swimCollection = encodeWorkoutCollection(swimUuid, 46L, wStart, wEnd, 1800.0, 350.0, 1500.0, false, 420.0, 18.0);
        byte[] cell = ByteBuffer.allocate(8 + swimCollection.length).putInt(5).putInt(0).put(swimCollection).array();
        try (HealthObservationRecord record = HealthObservationRecord.decode("WORKOUT", cell)) {
            builder.accept(record);
        }

        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(100.0, snap.activity().activeEnergyKcal(), 1e-6);
        assertEquals(1609.344, snap.activity().distanceWalkingRunningMeters(), 1e-6);
        assertEquals(91.44, snap.activity().distanceCyclingMeters(), 1e-6);
        assertEquals(304.8, snap.performance().sixMinuteWalkDistanceM().value(), 1e-6);
        assertEquals(1.778, snap.vitals().heightM().value(), 1e-6);
        assertEquals(295.735295625, snap.activity().dietaryWaterMl(), 1e-6);
        assertEquals(65.0, snap.vitals().hrvSdnnMs().value(), 1e-6);
        assertEquals(245.0, snap.performance().runningGroundContactTimeMs().value(), 1e-6);
        assertEquals(9.2, snap.performance().runningVerticalOscillationCm().value(), 1e-6);
        assertEquals(6.0 * 18.015588, snap.meta().latestMetrics().get("HKQuantityTypeIdentifierBloodGlucose").value(), 1e-6);
        assertEquals("mg/dL", snap.meta().latestMetrics().get("HKQuantityTypeIdentifierBloodGlucose").unit());

        // Separate builder check for mmol<180.15588000005408>/L and "m" -> "cm" vertical oscillation
        HealthDashboardProjector.Builder altBuilder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);
        altBuilder.addQuantity(UUID.randomUUID(), 15L,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 5.5, "mmol<180.15588000005408>/L");
        altBuilder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.085, "m");
        HealthDashboardProjector.Snapshot altSnap = altBuilder.build();
        assertEquals(5.5 * 18.015588, altSnap.meta().latestMetrics().get("HKQuantityTypeIdentifierBloodGlucose").value(), 1e-6);
        assertEquals("mg/dL", altSnap.meta().latestMetrics().get("HKQuantityTypeIdentifierBloodGlucose").unit());
        assertEquals(8.5, altSnap.performance().runningVerticalOscillationCm().value(), 1e-6);
        assertEquals("cm", altSnap.meta().latestMetrics().get("HKQuantityTypeIdentifierRunningVerticalOscillation").unit());

        assertEquals(1, snap.workouts().size());
        HealthDashboardProjector.WorkoutItem w = snap.workouts().get(0);
        assertEquals(Double.valueOf(420.0), w.totalSwimmingStrokeCount());
        assertEquals(Double.valueOf(18.0), w.totalFlightsClimbed());
        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.contains("\"totalSwimmingStrokeCount\":420"));
        assertTrue(json.contains("\"totalFlightsClimbed\":18"));
    }

    @Test
    public void normalizeQuantityGuardsVerticalOscillationDistanceSleepGoalAndVolumeUnits() {
        // CODE_RUNNING_VERTICAL_OSCILLATION: imperial "in", "ft", "yd" must convert to "cm" (NOT "m"!)
        NativeHealthTypeCatalog.Definition vertOscDef =
                NativeHealthTypeCatalog.lookup("23S620", NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION);
        var vertOscIn = new HealthSampleDeduplicator.QuantityObservation(
                UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 3.5, "in", 0);
        var normVertOscIn = HealthDashboardProjector.normalizeQuantity(vertOscIn, vertOscDef);
        assertNotNull(normVertOscIn);
        assertEquals(8.89, normVertOscIn.value(), 1e-6);
        assertEquals("cm", normVertOscIn.unit());

        var vertOscFt = new HealthSampleDeduplicator.QuantityObservation(
                UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.25, "ft", 1);
        var normVertOscFt = HealthDashboardProjector.normalizeQuantity(vertOscFt, vertOscDef);
        assertEquals(7.62, normVertOscFt.value(), 1e-6);
        assertEquals("cm", normVertOscFt.unit());

        var vertOscYd = new HealthSampleDeduplicator.QuantityObservation(
                UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 0.1, "yd", 2);
        var normVertOscYd = HealthDashboardProjector.normalizeQuantity(vertOscYd, vertOscDef);
        assertEquals(9.144, normVertOscYd.value(), 1e-6);
        assertEquals("cm", normVertOscYd.unit());

        // End-to-end projection check for imperial vertical oscillation ("in" -> "cm")
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_VERTICAL_OSCILLATION,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 3.5, "in");
        // Distance in "m" must stay "m"
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_WALKING_RUNNING,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 1500.0, "m");
        // Sleep duration goal in "s" must become "min" (never "ms")
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_SLEEP_DURATION_GOAL,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 28800.0, "s");
        // Dietary water ("mL") converts "fl_oz_us" -> "mL"
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DIETARY_WATER,
                TODAY_START_REF + 100, TODAY_START_REF + 200, null, 8.0, "fl_oz_us");
        // ForcedVitalCapacity (code 71, canonicalUnit "L") must NOT have "fl_oz_us" converted to "mL"
        builder.addQuantity(UUID.randomUUID(), 71L,
                TODAY_START_REF + 100, TODAY_START_REF + 100, null, 10.0, "fl_oz_us");

        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(8.89, snap.performance().runningVerticalOscillationCm().value(), 1e-6);
        assertEquals("cm", snap.meta().latestMetrics().get("HKQuantityTypeIdentifierRunningVerticalOscillation").unit());
        assertEquals(1500.0, snap.activity().distanceWalkingRunningMeters(), 1e-6);
        assertEquals("m", snap.meta().latestMetrics().get("HKQuantityTypeIdentifierDistanceWalkingRunning").unit());
        assertEquals(480.0, snap.activity().sleepDurationGoalMinutes(), 1e-6);
        assertEquals("min", snap.meta().latestMetrics().get("HKDataTypeSleepDurationGoal").unit());
        assertEquals(8.0 * 29.5735295625, snap.activity().dietaryWaterMl(), 1e-6);
        assertEquals("mL", snap.meta().latestMetrics().get("HKQuantityTypeIdentifierDietaryWater").unit());
        var fvc = snap.meta().latestMetrics().get("HKQuantityTypeIdentifierForcedVitalCapacity");
        assertNotNull(fvc);
        assertEquals(10.0, fvc.value(), 1e-6);
        assertEquals("fl_oz_us", fvc.unit());
    }

    @Test
    public void workoutAadAcceptedByCipherAndJsonBudgetStaysBoundedUnderHighCardinality() {
        byte[] aad = HealthObservationCipher.aad("1".repeat(64), "WORKOUT", "2".repeat(64), "3".repeat(64));
        assertNotNull(aad);

        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);
        for (int i = 0; i < 400; i++) {
            builder.addQuantity(UUID.randomUUID(), 5L, TODAY_START_REF + i * 60.0, TODAY_START_REF + i * 60.0 + 5,
                    1.1 + (i % 40) * 0.02, null, null);
        }
        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(HealthDashboardProjector.MAX_HR_SERIES_POINTS, snap.vitals().heartRateRecentSeries().size());
        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= HealthDashboardJsonCodec.MAX_JSON_BYTES);
    }

    @Test
    public void projectsPhase5QuantitiesWellnessCategoriesSevenDayVitalsTrendAndJsonRoundTrip() {
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);

        // Vitals & Body: blood glucose (mmol/L -> mg/dL), basal body temp (degF -> degC),
        // env sound reduction (dBASPL), waist circumference (in -> m)
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_BLOOD_GLUCOSE,
                TODAY_START_REF + 3600, TODAY_START_REF + 3600, null, 5.5, "mmol/L");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_BASAL_BODY_TEMPERATURE,
                TODAY_START_REF + 3600, TODAY_START_REF + 3600, null, 98.6, "degF");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_ENV_SOUND_REDUCTION,
                TODAY_START_REF + 3600, TODAY_START_REF + 3600, 18.5, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WAIST_CIRCUMFERENCE,
                TODAY_START_REF + 3600, TODAY_START_REF + 3600, null, 32.0, "in");

        // Mobility & Sports speeds (m/s, km/hr, mi/hr) + physical effort
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_STAIR_ASCENT_SPEED,
                TODAY_START_REF + 4000, TODAY_START_REF + 4060, 0.42, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_STAIR_DESCENT_SPEED,
                TODAY_START_REF + 4100, TODAY_START_REF + 4160, null, 1.8, "km/hr");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_ROWING_SPEED,
                TODAY_START_REF + 4200, TODAY_START_REF + 4260, null, 10.0, "mi/hr");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_CROSS_COUNTRY_SKIING_SPEED,
                TODAY_START_REF + 4300, TODAY_START_REF + 4360, 4.1, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_PADDLE_SPORTS_SPEED,
                TODAY_START_REF + 4400, TODAY_START_REF + 4460, 2.3, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_PHYSICAL_EFFORT,
                TODAY_START_REF + 4500, TODAY_START_REF + 4560, 6.2, null, null);

        // Today cumulative sports & nutrition: swimming strokes, pushes, wheelchair/snow/paddle/rowing/xc-ski/skating distances,
        // dietary energy (kJ -> kcal), dietary caffeine (canonical g -> mg + original mg)
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_SWIMMING_STROKE_COUNT,
                TODAY_START_REF + 5000, TODAY_START_REF + 5600, 320.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_SWIMMING_STROKE_COUNT,
                TODAY_START_REF + 5700, TODAY_START_REF + 6000, 180.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_PUSH_COUNT,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 1450.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_WHEELCHAIR,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, null, 1.5, "km");
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_DOWNHILL_SNOW_SPORTS,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 4200.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_PADDLE_SPORTS,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 2100.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_ROWING,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 3500.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_CROSS_COUNTRY_SKIING,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 5000.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DISTANCE_SKATING_SPORTS,
                TODAY_START_REF + 6000, TODAY_START_REF + 6600, 2800.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DIETARY_ENERGY_CONSUMED,
                TODAY_START_REF + 7000, TODAY_START_REF + 7000, null, 2092.0, "kJ"); // 500 kcal
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DIETARY_CAFFEINE,
                TODAY_START_REF + 7100, TODAY_START_REF + 7100, 0.095, null, null); // 95 mg from canonical g
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_DIETARY_CAFFEINE,
                TODAY_START_REF + 7200, TODAY_START_REF + 7200, null, 65.0, "mg");  // +65 mg -> 160 mg

        // 7d & 30d alerts
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HYPERTENSION_EVENT,
                TODAY_START_REF - 10 * 86400.0, TODAY_START_REF - 10 * 86400.0 + 60, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_LOW_CARDIO_FITNESS_EVENT,
                TODAY_START_REF - 15 * 86400.0, TODAY_START_REF - 15 * 86400.0 + 60, 1L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_AUDIO_EXPOSURE_EVENT,
                TODAY_START_REF - 2 * 86400.0, TODAY_START_REF - 2 * 86400.0 + 60, 1L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HEADPHONE_AUDIO_EXPOSURE_EVENT,
                TODAY_START_REF - 86400.0, TODAY_START_REF - 86400.0 + 60, 1L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WALKING_STEADINESS_EVENT,
                TODAY_START_REF - 20 * 86400.0, TODAY_START_REF - 20 * 86400.0 + 60, 2L);

        // Wellness: handwashing (2x today: 20s and 30s -> avg 25s), toothbrushing (2x today), cycle & symptoms
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HANDWASHING_EVENT,
                TODAY_START_REF + 8 * 3600, TODAY_START_REF + 8 * 3600 + 20, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HANDWASHING_EVENT,
                TODAY_START_REF + 12 * 3600, TODAY_START_REF + 12 * 3600 + 30, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_TOOTHBRUSHING_EVENT,
                TODAY_START_REF + 7 * 3600, TODAY_START_REF + 7 * 3600 + 120, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_TOOTHBRUSHING_EVENT,
                TODAY_START_REF + 14 * 3600, TODAY_START_REF + 14 * 3600 + 120, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_MENSTRUAL_FLOW,
                TODAY_START_REF - 86400.0, TODAY_START_REF - 86400.0 + 3600, 3L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_INTERMENSTRUAL_BLEEDING,
                TODAY_START_REF - 5 * 86400.0, TODAY_START_REF - 5 * 86400.0 + 60, 0L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_OVULATION_TEST,
                TODAY_START_REF - 2 * 86400.0, TODAY_START_REF - 2 * 86400.0 + 60, 2L);
        builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_CERVICAL_MUCUS,
                TODAY_START_REF - 2 * 86400.0, TODAY_START_REF - 2 * 86400.0 + 60, 5L);
        // Symptoms (7d): Headache (2x), Fatigue (1x), plus an older one (>7d) that must NOT count
        builder.addCategory(UUID.randomUUID(), 160L, TODAY_START_REF - 86400.0, TODAY_START_REF - 86400.0 + 60, 2L);
        builder.addCategory(UUID.randomUUID(), 160L, TODAY_START_REF + 3600, TODAY_START_REF + 3660, 3L);
        builder.addCategory(UUID.randomUUID(), 167L, TODAY_START_REF + 7200, TODAY_START_REF + 7260, 1L);
        builder.addCategory(UUID.randomUUID(), 167L, TODAY_START_REF - 10 * 86400.0, TODAY_START_REF - 10 * 86400.0 + 60, 1L);

        // 9 days of vitals -> vitalsSevenDayTrend keeps the 7 most recent days oldest -> newest
        for (int dayOffset = 8; dayOffset >= 0; dayOffset--) {
            double ref = TODAY_START_REF - dayOffset * 86400.0 + 3600.0;
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RESTING_HEART_RATE,
                    ref, ref, 50.0 + dayOffset, null, null);
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_HRV_SDNN,
                    ref, ref, 60.0 + dayOffset, null, null);
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_OXYGEN_SATURATION,
                    ref, ref, 0.97, null, null);
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RESPIRATORY_RATE,
                    ref, ref, 0.25, null, null); // 15 breaths/min
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WRIST_TEMPERATURE,
                    ref, ref, 36.2 + dayOffset * 0.05, null, null);
        }

        HealthDashboardProjector.Snapshot snap = builder.build();
        var a = snap.activity();
        var v = snap.vitals();
        var p = snap.performance();
        var w = snap.wellness();

        // Vitals & body assertions
        assertEquals(5.5 * 18.015588, v.bloodGlucoseMgDl().value(), 1e-6);
        assertEquals(37.0, v.basalBodyTemperatureC().value(), 1e-6);
        assertEquals(18.5, v.environmentalSoundReductionDb().value(), 1e-6);
        assertEquals(32.0 * 0.0254, v.waistCircumferenceM().value(), 1e-6);
        assertEquals(1, v.hypertensionEvents30d());
        assertEquals(1, v.lowCardioFitnessEvents30d());
        assertEquals(1, v.audioExposureEvents7d());
        assertEquals(1, v.headphoneAudioExposureEvents7d());
        assertEquals(1, v.walkingSteadinessEvents30d());

        // 7-day vitals trend (7 most recent days: Nov 25 .. Dec 01, oldest -> newest)
        assertEquals(7, v.vitalsSevenDayTrend().size());
        assertEquals("2026-11-25", v.vitalsSevenDayTrend().get(0).dateIso());
        assertEquals("2026-12-01", v.vitalsSevenDayTrend().get(6).dateIso());
        assertEquals(50.0, v.vitalsSevenDayTrend().get(6).restingHeartRateBpm(), 1e-6);
        assertEquals(97.0, v.vitalsSevenDayTrend().get(6).oxygenSaturationPct(), 1e-6);
        assertEquals(15.0, v.vitalsSevenDayTrend().get(6).respiratoryRateBpm(), 1e-6);
        assertEquals("Health daily vitals (values withheld)", v.vitalsSevenDayTrend().get(0).toString());

        // Activity & dietary assertions
        assertEquals(500.0, a.swimmingStrokeCount(), 1e-6);
        assertEquals(1450.0, a.pushCount(), 1e-6);
        assertEquals(1500.0, a.distanceWheelchairMeters(), 1e-6);
        assertEquals(4200.0, a.distanceSnowSportsMeters(), 1e-6);
        assertEquals(2100.0, a.distancePaddleMeters(), 1e-6);
        assertEquals(3500.0, a.distanceRowingMeters(), 1e-6);
        assertEquals(5000.0, a.distanceCrossCountrySkiingMeters(), 1e-6);
        assertEquals(2800.0, a.distanceSkatingMeters(), 1e-6);
        assertEquals(500.0, a.dietaryEnergyKcal(), 1e-6);
        assertEquals(160.0, a.dietaryCaffeineMg(), 1e-6);
        assertEquals("mg", snap.meta().latestMetrics().get("HKQuantityTypeIdentifierDietaryCaffeine").unit());

        // Performance speeds & effort assertions
        assertEquals(0.42, p.stairAscentSpeedMps().value(), 1e-6);
        assertEquals(0.5, p.stairDescentSpeedMps().value(), 1e-6);
        assertEquals(4.4704, p.rowingSpeedMps().value(), 1e-6);
        assertEquals(4.1, p.crossCountrySkiingSpeedMps().value(), 1e-6);
        assertEquals(2.3, p.paddleSportsSpeedMps().value(), 1e-6);
        assertEquals(6.2, p.physicalEffort().value(), 1e-6);

        // Wellness assertions & privacy-safe toString()
        assertTrue(w.hasAnyData());
        assertEquals(2, w.handwashingEventsToday());
        assertEquals(25.0, w.handwashingAvgDurationSec(), 1e-6);
        assertEquals(2, w.toothbrushingEventsToday());
        assertEquals(3L, w.menstrualFlowLatest().value());
        assertEquals(1, w.intermenstrualBleedingEvents30d());
        assertEquals(2L, w.ovulationTestLatest().value());
        assertEquals(5L, w.cervicalMucusLatest().value());
        assertEquals(Integer.valueOf(2), w.recentSymptoms7d().get("Headache"));
        assertEquals(Integer.valueOf(1), w.recentSymptoms7d().get("Fatigue"));
        assertEquals("Health wellness summary (values withheld)", w.toString());
        assertEquals("Health timed category (values withheld)", w.menstrualFlowLatest().toString());
        assertTrue(snap.toLogLine().contains("wellnessPresent=true"));
        assertFalse(snap.toLogLine().contains("Headache"));

        // JSON encoding check
        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= HealthDashboardJsonCodec.MAX_JSON_BYTES);
        assertTrue(json.contains("\"bloodGlucoseMgDl\":"));
        assertTrue(json.contains("\"basalBodyTemperatureC\":"));
        assertTrue(json.contains("\"environmentalSoundReductionDb\":"));
        assertTrue(json.contains("\"waistCircumferenceM\":"));
        assertTrue(json.contains("\"dietaryCaffeineMg\":160"));
        assertTrue(json.contains("\"stairAscentSpeedMps\":"));
        assertTrue(json.contains("\"physicalEffort\":"));
        assertTrue(json.contains("\"vitalsSevenDayTrend\":["));
        assertTrue(json.contains("\"wellness\":{"));
        assertTrue(json.contains("\"handwashingEventsToday\":2"));
        assertTrue(json.contains("\"Headache\":2"));
        assertFalse(json.contains("NaN"));
        assertFalse(json.contains("Infinity"));
    }

    @Test
    public void jsonCodecShedsMultiDayTrendsBeforeCoreMetricsUnder128KibBudget() {
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);

        // Core today metric that must survive shedding
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_STEP_COUNT,
                TODAY_START_REF + 3600, TODAY_START_REF + 3900, 9876.0, null, null);
        // 7 days of vitals + 30 days of activity + 7 nights of sleep
        for (int d = 0; d < 25; d++) {
            double ref = TODAY_START_REF - d * 86400.0 + 3600.0;
            builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_ACTIVE_ENERGY,
                    ref, ref + 600, 450.0 + d, null, null);
            if (d < 7) {
                builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RESTING_HEART_RATE,
                        ref, ref, 56.0, null, null);
                builder.addCategory(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_SLEEP_ANALYSIS,
                        ref, ref + 6 * 3600.0, 3L);
            }
        }
        // Heavy ECG waveforms + GPS routes across 50 workouts to force > 128 KiB before shedding
        float[] largeWave = new float[NativeHealthEcgCodec.MAX_PREVIEW_POINTS];
        for (int i = 0; i < largeWave.length; i++) largeWave[i] = 123.456f + (i % 17);
        for (int e = 0; e < HealthDashboardProjector.MAX_ECG_RECORDS; e++) {
            double t = TODAY_START_REF - e * 7200.0;
            var header = new NativeHealthObjectCodec.SampleHeader(
                    UUID.randomUUID(), NativeHealthTypeCatalog.CODE_ECG, t, t + 30.0);
            builder.addEcg(new NativeHealthEcgCodec.EcgSample(
                    header, 3, "Sinus Rhythm", 68.0, 1, 512.0, 15360, largeWave));
        }
        List<NativeHealthLocationSeriesCodec.RoutePoint> routePts = new java.util.ArrayList<>();
        for (int i = 0; i < NativeHealthLocationSeriesCodec.MAX_ROUTE_POINTS; i++) {
            routePts.add(new NativeHealthLocationSeriesCodec.RoutePoint(
                    1796137200000L + i * 1000L, 37.3318 + i * 0.0001, -122.0312 - i * 0.0001, 25.5 + i * 0.1));
        }
        for (int w = 0; w < HealthDashboardProjector.MAX_WORKOUTS; w++) {
            double wStart = TODAY_START_REF - w * 40000.0;
            double wEnd = wStart + 1800.0;
            builder.addWorkout(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WORKOUT,
                    wStart, wEnd, 37L, "Running", 1800.0, 320.0, 5000.0, null);
            var rHeader = new NativeHealthObjectCodec.SampleHeader(
                    UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, wStart, wEnd);
            builder.addRoute(new NativeHealthLocationSeriesCodec.LocationSeries(
                    rHeader, true, true, routePts.size(), 50.0, 10.0, 60.0, routePts));
        }

        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(7, snap.vitals().vitalsSevenDayTrend().size());
        assertEquals(7, snap.sleepSevenDayTrend().size());
        assertEquals(30, snap.activity().thirtyDayTrend().size());

        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= HealthDashboardJsonCodec.MAX_JSON_BYTES);
        // Trends shed first while today's core metrics remain intact!
        assertFalse(json.contains("\"vitalsSevenDayTrend\""));
        assertFalse(json.contains("\"sleepSevenDayTrend\""));
        assertTrue(json.contains("\"thirtyDayTrend\":[]"));
        assertTrue(json.contains("\"steps\":9876"));
    }

    // --- Minimal protobuf fixture builder for WORKOUT in OBJECT_COLLECTION (field 5) ---

    private static byte[] encodeWorkoutCollection(UUID uuid, long activityType,
                                                  double startRef, double endRef,
                                                  double durationSec, double kcal, double distanceM,
                                                  boolean indoor) {
        return encodeWorkoutCollection(uuid, activityType, startRef, endRef, durationSec, kcal, distanceM, indoor, null, null);
    }

    private static byte[] encodeWorkoutCollection(UUID uuid, long activityType,
                                                  double startRef, double endRef,
                                                  double durationSec, double kcal, double distanceM,
                                                  boolean indoor, Double swimmingStrokes, Double flightsClimbed) {
        byte[] uuidBytes = ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
        byte[] pair = concat(
                encodeBytesField(1, "HKIndoorWorkout".getBytes(StandardCharsets.UTF_8)),
                encodeVarintField(4, indoor ? 1L : 0L)
        );
        byte[] metaDict = encodeBytesField(1, pair);
        byte[] healthObj = concat(
                encodeBytesField(1, uuidBytes),
                encodeBytesField(2, metaDict)
        );
        byte[] sample = concat(
                encodeBytesField(1, healthObj),
                encodeVarintField(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                encodeDoubleField(3, startRef),
                encodeDoubleField(4, endRef)
        );
        byte[] workout = concat(
                encodeBytesField(1, sample),
                encodeVarintField(2, activityType),
                encodeDoubleField(4, durationSec),
                encodeDoubleField(5, kcal),
                encodeDoubleField(6, distanceM)
        );
        if (swimmingStrokes != null) {
            workout = concat(workout, encodeDoubleField(10, swimmingStrokes));
        }
        if (flightsClimbed != null) {
            workout = concat(workout, encodeDoubleField(11, flightsClimbed));
        }
        return encodeBytesField(5, workout);
    }

    private static byte[] encodeVarintField(int field, long value) {
        return concat(encodeVarint((long) field << 3), encodeVarint(value));
    }

    private static byte[] encodeBytesField(int field, byte[] bytes) {
        return concat(encodeVarint(((long) field << 3) | 2), encodeVarint(bytes.length), bytes);
    }

    private static byte[] encodeDoubleField(int field, double value) {
        byte[] raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array();
        return concat(encodeVarint(((long) field << 3) | 1), raw);
    }

    private static byte[] encodeVarint(long value) {
        byte[] tmp = new byte[10];
        int pos = 0;
        long v = value;
        while ((v & ~0x7FL) != 0) {
            tmp[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        tmp[pos++] = (byte) v;
        return Arrays.copyOf(tmp, pos);
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
