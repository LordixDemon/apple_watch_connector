package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectManager;
import android.health.connect.datatypes.ExerciseSessionType;
import android.os.Bundle;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for Health Connect permission gating, route/series resolution, exercise type
 * mapping, pending-kind clearance, state bundle publication, and quantity/mindfulness validation.
 */
public final class HealthConnectExporterTest {

    @Test
    public void canExportIgnoresRoutePermissionRegardlessOfPosition() {
        Context context = mock(Context.class);
        SharedPreferences prefs = mock(SharedPreferences.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        when(prefs.getBoolean("enabled", false)).thenReturn(true);

        // Only ROUTE granted -> cannot export
        for (String perm : HealthConnectExport.PERMISSIONS) {
            when(context.checkSelfPermission(perm)).thenReturn(
                    HealthConnectExport.ROUTE.equals(perm)
                            ? PackageManager.PERMISSION_GRANTED
                            : PackageManager.PERMISSION_DENIED);
        }
        assertFalse(HealthConnectExportApi34.canExport(context));

        // Granting any non-ROUTE permission enables export
        when(context.checkSelfPermission(HealthConnectExport.PREFIX + "RESTING_HEART_RATE"))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        assertTrue(HealthConnectExportApi34.canExport(context));
    }

    @Test
    public void collectRouteSkipsNonFinalChunksBeforeAmbiguityCheck() {
        UUID routeId = UUID.randomUUID();
        var header = new NativeHealthObjectCodec.SampleHeader(
                routeId, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, 700000000d, 700001800d);
        var pts = List.of(
                new NativeHealthLocationSeriesCodec.RoutePoint(1678307200000L, 37.33, -122.03, 10.0),
                new NativeHealthLocationSeriesCodec.RoutePoint(1678307260000L, 37.34, -122.02, 12.0));
        var inProgress = new NativeHealthLocationSeriesCodec.LocationSeries(header, false, false, 2, 2.0, 10.0, 12.0, pts);
        var finalized = new NativeHealthLocationSeriesCodec.LocationSeries(header, false, true, 2, 2.0, 10.0, 12.0, pts);

        Map<UUID, NativeHealthLocationSeriesCodec.LocationSeries> routes = new HashMap<>();
        Set<UUID> ambiguous = new HashSet<>();

        HealthConnectExportApi34.collectRoute(inProgress, routes, ambiguous);
        assertTrue(routes.isEmpty());
        assertTrue(ambiguous.isEmpty());

        HealthConnectExportApi34.collectRoute(finalized, routes, ambiguous);
        assertEquals(1, routes.size());
        assertTrue(ambiguous.isEmpty());

        // A second finalized/frozen variant for the same UUID IS ambiguous
        var duplicateFrozen = new NativeHealthLocationSeriesCodec.LocationSeries(header, true, false, 2, 2.0, 10.0, 12.0, pts);
        HealthConnectExportApi34.collectRoute(duplicateFrozen, routes, ambiguous);
        assertTrue(ambiguous.contains(routeId));
    }

    @Test
    public void matchRoutesAppliesPaddingWindowFiltersPointsAndRejectsAmbiguousOverlaps() {
        long wStart = 1700000000000L;
        long wEnd = wStart + 1_800_000L;
        UUID workoutId = UUID.randomUUID();
        var workout = new HealthSessionProjection.Workout(workoutId, wStart, wEnd, 37L, false, null);

        // Route begins 15s before workout start and ends 10s after workout end (within 60s padding)
        var routeHeader = new NativeHealthObjectCodec.SampleHeader(
                UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, 700000000d, 700001800d);
        var routePts = List.of(
                new NativeHealthLocationSeriesCodec.RoutePoint(wStart - 15_000L, 37.330, -122.030, 10.0),
                new NativeHealthLocationSeriesCodec.RoutePoint(wStart + 5_000L, 37.332, -122.028, 12.0),
                new NativeHealthLocationSeriesCodec.RoutePoint(wEnd - 5_000L, 37.335, -122.025, 15.0),
                new NativeHealthLocationSeriesCodec.RoutePoint(wEnd + 10_000L, 37.336, -122.024, 16.0));
        var route = new NativeHealthLocationSeriesCodec.LocationSeries(routeHeader, true, true, 4, 6.0, 10.0, 16.0, routePts);

        var matched = HealthConnectExportApi34.matchRoutes(List.of(route), List.of(workout));
        assertEquals(1, matched.size());
        var filtered = matched.get(workoutId);
        assertNotNull(filtered);
        assertEquals(2, filtered.size());
        assertEquals(wStart + 5_000L, filtered.get(0).timestampMs());
        assertEquals(wEnd - 5_000L, filtered.get(1).timestampMs());

        // Ambiguous overlap with two workouts within 60s padding -> rejected
        var secondWorkout = new HealthSessionProjection.Workout(UUID.randomUUID(), wEnd + 30_000L, wEnd + 600_000L, 52L);
        assertTrue(HealthConnectExportApi34.matchRoutes(List.of(route), List.of(workout, secondWorkout)).isEmpty());

        // Route with fewer than 2 points strictly inside [workout.start, workout.end] -> rejected
        var sparsePts = List.of(
                new NativeHealthLocationSeriesCodec.RoutePoint(wStart - 10_000L, 37.330, -122.030, 10.0),
                new NativeHealthLocationSeriesCodec.RoutePoint(wStart + 5_000L, 37.332, -122.028, 12.0));
        var sparseRoute = new NativeHealthLocationSeriesCodec.LocationSeries(routeHeader, true, true, 2, 2.0, 10.0, 12.0, sparsePts);
        assertTrue(HealthConnectExportApi34.matchRoutes(List.of(sparseRoute), List.of(workout)).isEmpty());
    }

    @Test
    public void resolveHeartRatePointsEmitsSortedInRangeSeriesOrScalarFallback() {
        long start = 1700000000000L;
        long end = start + 60_000L;
        var multiSample = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.HEART_RATE, start, end, 90.0,
                List.of(
                        new HealthSampleProjection.SeriesPoint(start + 50_000L, 89.6),
                        new HealthSampleProjection.SeriesPoint(start - 1_000L, 70.0), // out of range
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 72.4)
                ));
        var resolved = HealthConnectRecords.resolveHeartRatePoints(multiSample);
        assertEquals(2, resolved.size());
        assertEquals(start + 10_000L, resolved.get(0).timestampMs());
        assertEquals(72.0, resolved.get(0).value(), 0.0);
        assertEquals(start + 50_000L, resolved.get(1).timestampMs());
        assertEquals(90.0, resolved.get(1).value(), 0.0);

        var scalarSample = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.HEART_RATE, start, end, 74.6);
        var fallback = HealthConnectRecords.resolveHeartRatePoints(scalarSample);
        assertEquals(1, fallback.size());
        assertEquals(end, fallback.get(0).timestampMs());
        assertEquals(75.0, fallback.get(0).value(), 0.0);
    }

    @Test
    public void resolveHeartRatePointsDeduplicatesTimestampsAndHandlesAllInvalidFallbackCleanly() {
        long start = 1700000000000L;
        long end = start + 60_000L;

        // Duplicate timestamps keep the latest valid BPM; invalid points at the same timestamp are ignored
        var dupSample = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.HEART_RATE, start, end, 92.0,
                List.of(
                        new HealthSampleProjection.SeriesPoint(start + 30_000L, 80.2),
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 72.4),
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 76.6),
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 0.2),  // rounds to 0 -> skipped
                        new HealthSampleProjection.SeriesPoint(start + 30_000L, 91.6)
                ));
        var deduped = HealthConnectRecords.resolveHeartRatePoints(dupSample);
        assertEquals(2, deduped.size());
        assertEquals(start + 10_000L, deduped.get(0).timestampMs());
        assertEquals(77.0, deduped.get(0).value(), 0.0);
        assertEquals(start + 30_000L, deduped.get(1).timestampMs());
        assertEquals(92.0, deduped.get(1).value(), 0.0);

        // All-invalid series points with a valid scalar falls back cleanly to rounded scalar at sample.end
        var allInvalidPointsValidScalar = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.HEART_RATE, start, end, 74.6,
                List.of(
                        new HealthSampleProjection.SeriesPoint(start - 5_000L, 70.0),
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 0.2),
                        new HealthSampleProjection.SeriesPoint(start + 20_000L, 300.5),
                        new HealthSampleProjection.SeriesPoint(start + 30_000L, Double.NaN)
                ));
        var fallback = HealthConnectRecords.resolveHeartRatePoints(allInvalidPointsValidScalar);
        assertEquals(1, fallback.size());
        assertEquals(end, fallback.get(0).timestampMs());
        assertEquals(75.0, fallback.get(0).value(), 0.0);

        // All-invalid series points (or empty series) with an invalid scalar (< 0.5, <= 0, > 300, NaN) filters cleanly to empty
        for (double badScalar : new double[]{0.2, 0.0, -5.0, 300.5, Double.NaN}) {
            var badSample = new HealthSampleProjection.Sample(
                    UUID.randomUUID(), HealthSampleProjection.Kind.HEART_RATE, start, end, badScalar,
                    List.of(new HealthSampleProjection.SeriesPoint(start + 10_000L, 0.2)));
            assertTrue(HealthConnectRecords.resolveHeartRatePoints(badSample).isEmpty());
        }
    }

    @Test
    public void exerciseTypeMapsWaterSportsAndIndoorOverrides() {
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SAILING,
                HealthConnectRecords.exerciseType(workout(38, null, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SURFING,
                HealthConnectRecords.exerciseType(workout(45, null, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL,
                HealthConnectRecords.exerciseType(workout(46, null, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL,
                HealthConnectRecords.exerciseType(workout(46, null, 1)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_OPEN_WATER,
                HealthConnectRecords.exerciseType(workout(46, null, 2)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_SCUBA_DIVING,
                HealthConnectRecords.exerciseType(workout(84, null, null)));

        // Indoor vs outdoor overrides
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING,
                HealthConnectRecords.exerciseType(workout(37, false, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING_TREADMILL,
                HealthConnectRecords.exerciseType(workout(37, true, null)));

        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING,
                HealthConnectRecords.exerciseType(workout(13, false, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING_STATIONARY,
                HealthConnectRecords.exerciseType(workout(13, true, null)));

        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING,
                HealthConnectRecords.exerciseType(workout(35, null, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING_MACHINE,
                HealthConnectRecords.exerciseType(workout(35, true, null)));

        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING,
                HealthConnectRecords.exerciseType(workout(44, false, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING_MACHINE,
                HealthConnectRecords.exerciseType(workout(44, true, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING,
                HealthConnectRecords.exerciseType(workout(68, null, null)));
        assertEquals(ExerciseSessionType.EXERCISE_SESSION_TYPE_STAIR_CLIMBING_MACHINE,
                HealthConnectRecords.exerciseType(workout(68, true, null)));
    }

    @Test
    public void permissionsForSdkGatesApi36MindfulnessAndHasNoDuplicates() {
        assertEquals(0, HealthConnectExport.permissionsForSdk(33).length);

        String[] api34 = HealthConnectExport.permissionsForSdk(34);
        String[] api35 = HealthConnectExport.permissionsForSdk(35);
        String[] api36 = HealthConnectExport.permissionsForSdk(36);

        assertEquals(25, api34.length);
        assertArrayEquals(api34, api35);
        assertEquals(26, api36.length);

        var set34 = new HashSet<>(Arrays.asList(api34));
        var set36 = new HashSet<>(Arrays.asList(api36));
        assertEquals(api34.length, set34.size());
        assertEquals(api36.length, set36.size());
        assertTrue(set34.contains(HealthConnectExport.WRITE_BLOOD_PRESSURE));
        assertTrue(set34.contains(HealthConnectExport.WRITE_MENSTRUATION));
        assertFalse(set34.contains(HealthConnectExport.WRITE_MINDFULNESS));
        assertTrue(set36.contains(HealthConnectExport.WRITE_MINDFULNESS));

        // Returned arrays are defensive copies
        api34[0] = "mutated";
        assertNotEquals("mutated", HealthConnectExport.permissionsForSdk(34)[0]);
    }

    @Test
    public void everySampleKindMapsToVerifiedApi34Permission() {
        var api34Set = new HashSet<>(Arrays.asList(HealthConnectExport.PERMISSIONS));
        for (HealthSampleProjection.Kind kind : HealthSampleProjection.Kind.values()) {
            String permission = HealthConnectExportApi34.quantityPermission(kind);
            assertNotNull("Missing permission for " + kind, permission);
            assertTrue("Permission not declared in API 34 set for " + kind + ": " + permission,
                    api34Set.contains(permission));
        }

        // Spot-check non-trivial mappings verified via android-34 SDK
        assertEquals("android.permission.health.WRITE_EXERCISE",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.CYCLING_CADENCE));
        assertEquals("android.permission.health.WRITE_WEIGHT",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.BODY_MASS));
        assertEquals("android.permission.health.WRITE_DISTANCE",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.WALKING_DISTANCE));
        assertEquals("android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.ACTIVE_ENERGY));
        assertEquals("android.permission.health.WRITE_OXYGEN_SATURATION",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.OXYGEN_SATURATION));
        assertEquals("android.permission.health.WRITE_BLOOD_GLUCOSE",
                HealthConnectExportApi34.quantityPermission(HealthSampleProjection.Kind.BLOOD_GLUCOSE));
    }

    @Test
    public void clearablePendingKindsRequiresAllQuantitiesAndGatesApi36Mindfulness() {
        var all34 = new HashSet<>(Arrays.asList(HealthConnectExport.permissionsForSdk(34)));
        var all36 = new HashSet<>(Arrays.asList(HealthConnectExport.permissionsForSdk(36)));

        // Missing even one quantity permission (e.g. WRITE_BLOOD_GLUCOSE) holds back QUANTITY and DELETED
        var missingOneQty = new HashSet<>(all34);
        missingOneQty.remove(HealthConnectExport.PREFIX + "BLOOD_GLUCOSE");
        var clearPartial = HealthConnectExportApi34.clearablePendingKinds(missingOneQty, 34);
        assertFalse(clearPartial.contains("QUANTITY"));
        assertFalse(clearPartial.contains("DELETED"));
        assertTrue(clearPartial.contains("CATEGORY"));
        assertTrue(clearPartial.contains("WORKOUT"));
        assertTrue(clearPartial.contains("ROUTE"));

        // Missing WRITE_EXERCISE also holds back QUANTITY because CYCLING_CADENCE uses WRITE_EXERCISE
        var missingExercise = new HashSet<>(all34);
        missingExercise.remove(HealthConnectExport.PREFIX + "EXERCISE");
        var clearNoExercise = HealthConnectExportApi34.clearablePendingKinds(missingExercise, 34);
        assertFalse(clearNoExercise.contains("QUANTITY"));
        assertFalse(clearNoExercise.contains("WORKOUT"));
        assertFalse(clearNoExercise.contains("ROUTE"));

        // Missing WRITE_BLOOD_PRESSURE holds back QUANTITY and DELETED
        var missingBp = new HashSet<>(all34);
        missingBp.remove(HealthConnectExport.WRITE_BLOOD_PRESSURE);
        var clearNoBp = HealthConnectExportApi34.clearablePendingKinds(missingBp, 34);
        assertFalse(clearNoBp.contains("QUANTITY"));
        assertFalse(clearNoBp.contains("DELETED"));
        assertTrue(clearNoBp.contains("CATEGORY"));

        // Missing WRITE_MENSTRUATION holds back CATEGORY and DELETED even when SLEEP is granted
        var missingMenstruation = new HashSet<>(all34);
        missingMenstruation.remove(HealthConnectExport.WRITE_MENSTRUATION);
        var clearNoMenstruation = HealthConnectExportApi34.clearablePendingKinds(missingMenstruation, 34);
        assertTrue(clearNoMenstruation.contains("QUANTITY"));
        assertFalse(clearNoMenstruation.contains("CATEGORY"));
        assertFalse(clearNoMenstruation.contains("DELETED"));

        // Full API 34 permissions clear everything on API 34
        assertEquals(Set.of("QUANTITY", "CATEGORY", "WORKOUT", "ROUTE", "DELETED"),
                HealthConnectExportApi34.clearablePendingKinds(all34, 34));

        // On API 36, missing WRITE_MINDFULNESS holds back CATEGORY and DELETED (even when SLEEP is granted)
        var clear36WithoutMindfulness = HealthConnectExportApi34.clearablePendingKinds(all34, 36);
        assertTrue(clear36WithoutMindfulness.contains("QUANTITY"));
        assertTrue(clear36WithoutMindfulness.contains("WORKOUT"));
        assertTrue(clear36WithoutMindfulness.contains("ROUTE"));
        assertFalse(clear36WithoutMindfulness.contains("CATEGORY"));
        assertFalse(clear36WithoutMindfulness.contains("DELETED"));

        // Full API 36 permissions clear everything on API 36
        assertEquals(Set.of("QUANTITY", "CATEGORY", "WORKOUT", "ROUTE", "DELETED"),
                HealthConnectExportApi34.clearablePendingKinds(all36, 36));
    }

    @Test
    public void appendStatePublishesGrantedAndTotalPermissionCountsPerSdk() {
        Context context = mock(Context.class);
        SharedPreferences prefs = mock(SharedPreferences.class);
        HealthConnectManager manager = mock(HealthConnectManager.class);
        when(context.getSystemService(HealthConnectManager.class)).thenReturn(manager);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        when(prefs.getBoolean("enabled", false)).thenReturn(true);

        // Grant 5 permissions out of 23 on API 34
        Set<String> granted = Set.of(
                HealthConnectExport.PREFIX + "HEART_RATE",
                HealthConnectExport.PREFIX + "STEPS",
                HealthConnectExport.PREFIX + "OXYGEN_SATURATION",
                HealthConnectExport.PREFIX + "WEIGHT",
                HealthConnectExport.PREFIX + "SLEEP"
        );
        when(context.checkSelfPermission(anyString())).thenAnswer(inv ->
                granted.contains(inv.getArgument(0))
                        ? PackageManager.PERMISSION_GRANTED
                        : PackageManager.PERMISSION_DENIED);

        Bundle state34 = mock(Bundle.class);
        HealthConnectExportApi34.appendState(context, state34, 34);
        verify(state34).putBoolean("healthConnectAvailable", true);
        verify(state34).putBoolean("healthConnectEnabled", true);
        verify(state34).putBoolean("healthConnectNeedsPermissions", true);
        verify(state34).putInt("healthConnectGrantedCount", 5);
        verify(state34).putInt("healthConnectTotalCount", 25);

        // On API 36, total count is 26
        Bundle state36 = mock(Bundle.class);
        HealthConnectExportApi34.appendState(context, state36, 36);
        verify(state36).putInt("healthConnectGrantedCount", 5);
        verify(state36).putInt("healthConnectTotalCount", 26);
        verify(state36).putBoolean("healthConnectNeedsPermissions", true);

        // All 26 granted on API 36 -> needsPermissions == false
        when(context.checkSelfPermission(anyString())).thenReturn(PackageManager.PERMISSION_GRANTED);
        Bundle full36 = mock(Bundle.class);
        HealthConnectExportApi34.appendState(context, full36, 36);
        verify(full36).putInt("healthConnectGrantedCount", 26);
        verify(full36).putInt("healthConnectTotalCount", 26);
        verify(full36).putBoolean("healthConnectNeedsPermissions", false);
    }

    @Test
    public void resolveSeriesPointsSortsDeduplicatesFiltersAndFallsBack() {
        long start = 1700000000000L;
        long end = start + 60_000L;

        var sample = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.POWER, start, end, 250.0,
                List.of(
                        new HealthSampleProjection.SeriesPoint(start + 30_000L, 300.0),
                        new HealthSampleProjection.SeriesPoint(start - 1_000L, 200.0), // before start
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 220.0),
                        new HealthSampleProjection.SeriesPoint(start + 10_000L, 240.0), // duplicate -> keeps latest
                        new HealthSampleProjection.SeriesPoint(start + 20_000L, 6000.0), // out of range
                        new HealthSampleProjection.SeriesPoint(start + 30_000L, Double.NaN) // NaN -> skipped
                ));
        var resolved = HealthConnectRecords.resolveSeriesPoints(sample, 0.0, 5_000.0);
        assertEquals(2, resolved.size());
        assertEquals(start + 10_000L, resolved.get(0).timestampMs());
        assertEquals(240.0, resolved.get(0).value(), 0.0);
        assertEquals(start + 30_000L, resolved.get(1).timestampMs());
        assertEquals(300.0, resolved.get(1).value(), 0.0);

        // Scalar fallback when points are empty
        var scalarOnly = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.SPEED, start, end, 4.5);
        var fallback = HealthConnectRecords.resolveSeriesPoints(scalarOnly, 0.0, 100.0);
        assertEquals(1, fallback.size());
        assertEquals(end, fallback.get(0).timestampMs());
        assertEquals(4.5, fallback.get(0).value(), 0.0);

        // Out-of-range scalar yields empty
        var badScalar = new HealthSampleProjection.Sample(
                UUID.randomUUID(), HealthSampleProjection.Kind.CYCLING_CADENCE, start, end, 350.0);
        assertTrue(HealthConnectRecords.resolveSeriesPoints(badScalar, 0.0, 300.0).isEmpty());
    }

    @Test
    public void quantityBuilderAcceptsAllKindsAndRejectsInvalidIntervalsAndRanges() {
        long start = 1700000000000L;
        long end = start + 60_000L;

        // Valid sample for every single Kind must execute without throwing
        for (HealthSampleProjection.Kind kind : HealthSampleProjection.Kind.values()) {
            double validVal = switch (kind) {
                case HEART_RATE -> 78.0;
                case RESTING_HEART_RATE -> 58.0;
                case STEPS -> 250.0;
                case WALKING_DISTANCE -> 320.0;
                case ACTIVE_ENERGY -> 45.5;
                case OXYGEN_SATURATION -> 98.0;
                case RESPIRATORY_RATE -> 15.0;
                case VO2_MAX -> 48.0;
                case FLOORS_CLIMBED -> 4.0;
                case BODY_TEMPERATURE, BASAL_BODY_TEMPERATURE -> 36.8;
                case BODY_MASS -> 74.0;
                case HEIGHT -> 1.78;
                case BODY_FAT -> 18.5;
                case LEAN_BODY_MASS -> 60.0;
                case HYDRATION -> 350.0;
                case WHEELCHAIR_PUSHES -> 80.0;
                case POWER -> 285.0;
                case SPEED -> 3.6;
                case CYCLING_CADENCE -> 90.0;
                case BLOOD_GLUCOSE -> 95.0;
            };
            var s = new HealthSampleProjection.Sample(UUID.randomUUID(), kind, start, end, validVal);
            HealthConnectRecords.validateQuantity(s);
        }

        // Cumulative interval kinds must reject start == end
        for (var cumulative : new HealthSampleProjection.Kind[]{
                HealthSampleProjection.Kind.STEPS,
                HealthSampleProjection.Kind.WALKING_DISTANCE,
                HealthSampleProjection.Kind.ACTIVE_ENERGY,
                HealthSampleProjection.Kind.FLOORS_CLIMBED,
                HealthSampleProjection.Kind.HYDRATION,
                HealthSampleProjection.Kind.WHEELCHAIR_PUSHES
        }) {
            var zeroLen = new HealthSampleProjection.Sample(UUID.randomUUID(), cumulative, start, start, 10.0);
            assertThrows("Expected start==end rejection for " + cumulative,
                    IllegalArgumentException.class,
                    () -> HealthConnectRecords.quantity("pair/id", 1L, zeroLen));
        }

        // Out-of-range platform caps rejected cleanly before Android builder invocation
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.quantity("pair/id", 1L,
                new HealthSampleProjection.Sample(UUID.randomUUID(), HealthSampleProjection.Kind.VO2_MAX, start, end, 100.5)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.quantity("pair/id", 1L,
                new HealthSampleProjection.Sample(UUID.randomUUID(), HealthSampleProjection.Kind.BLOOD_GLUCOSE, start, end, 905.0)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.quantity("pair/id", 1L,
                new HealthSampleProjection.Sample(UUID.randomUUID(), HealthSampleProjection.Kind.HEIGHT, start, end, 3.1)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.quantity("pair/id", 1L,
                new HealthSampleProjection.Sample(UUID.randomUUID(), HealthSampleProjection.Kind.BODY_TEMPERATURE, start, end, 50.0)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.quantity("pair/id", 1L,
                new HealthSampleProjection.Sample(UUID.randomUUID(), HealthSampleProjection.Kind.POWER, start, end, 5500.0)));

        // API 36 Mindfulness record validation accepts end > start and rejects end <= start
        HealthConnectRecordsApi36.validateMindfulness(
                new HealthSessionProjection.Mindfulness(UUID.randomUUID(), start, end));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecordsApi36.mindfulness("pair/m2", 1L,
                new HealthSessionProjection.Mindfulness(UUID.randomUUID(), start, start)));

        // BloodPressure validation accepts valid 120/80 and rejects invalid bounds or systolic <= diastolic
        HealthConnectRecords.validateBloodPressure(
                new HealthSampleProjection.BloodPressure(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), start, start, 120.0, 80.0));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.validateBloodPressure(
                new HealthSampleProjection.BloodPressure(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), start, start, 80.0, 80.0)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.validateBloodPressure(
                new HealthSampleProjection.BloodPressure(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), start, start, 305.0, 80.0)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.validateBloodPressure(
                new HealthSampleProjection.BloodPressure(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), start, start, 120.0, 5.0)));

        // MenstruationFlow validation accepts 0..3 and rejects 4+ / negative
        for (int flow = 0; flow <= 3; flow++) {
            HealthConnectRecords.validateMenstruationFlow(
                    new HealthSessionProjection.MenstruationFlow(UUID.randomUUID(), start, flow));
        }
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.validateMenstruationFlow(
                new HealthSessionProjection.MenstruationFlow(UUID.randomUUID(), start, 4)));
        assertThrows(IllegalArgumentException.class, () -> HealthConnectRecords.validateMenstruationFlow(
                new HealthSessionProjection.MenstruationFlow(UUID.randomUUID(), start, -1)));
    }

    private static HealthSessionProjection.Workout workout(long code, Boolean indoor, Integer swimmingLocationType) {
        return new HealthSessionProjection.Workout(UUID.randomUUID(), 1700000000000L, 1700001800000L,
                code, indoor, swimmingLocationType);
    }
}
