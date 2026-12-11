package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.health.connect.datatypes.ExerciseSessionType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class HealthConnectExportPhase1Test {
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
        var header = new NativeHealthObjectCodec.SampleHeader(routeId, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, 700000000d, 700001800d);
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
        var routeHeader = new NativeHealthObjectCodec.SampleHeader(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, 700000000d, 700001800d);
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

    private static HealthSessionProjection.Workout workout(long code, Boolean indoor, Integer swimmingLocationType) {
        return new HealthSessionProjection.Workout(UUID.randomUUID(), 1700000000000L, 1700001800000L,
                code, indoor, swimmingLocationType);
    }
}
