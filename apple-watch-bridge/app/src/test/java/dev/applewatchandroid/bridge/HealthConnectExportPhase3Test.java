package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectManager;
import android.os.Bundle;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class HealthConnectExportPhase3Test {
    @Test
    public void permissionsForSdkGatesApi36MindfulnessAndHasNoDuplicates() {
        assertEquals(0, HealthConnectExport.permissionsForSdk(33).length);

        String[] api34 = HealthConnectExport.permissionsForSdk(34);
        String[] api35 = HealthConnectExport.permissionsForSdk(35);
        String[] api36 = HealthConnectExport.permissionsForSdk(36);

        assertEquals(23, api34.length);
        assertArrayEquals(api34, api35);
        assertEquals(24, api36.length);

        var set34 = new HashSet<>(Arrays.asList(api34));
        var set36 = new HashSet<>(Arrays.asList(api36));
        assertEquals(api34.length, set34.size());
        assertEquals(api36.length, set36.size());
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
        verify(state34).putInt("healthConnectTotalCount", 23);

        // On API 36, total count is 24
        Bundle state36 = mock(Bundle.class);
        HealthConnectExportApi34.appendState(context, state36, 36);
        verify(state36).putInt("healthConnectGrantedCount", 5);
        verify(state36).putInt("healthConnectTotalCount", 24);
        verify(state36).putBoolean("healthConnectNeedsPermissions", true);

        // All 24 granted on API 36 -> needsPermissions == false
        when(context.checkSelfPermission(anyString())).thenReturn(PackageManager.PERMISSION_GRANTED);
        Bundle full36 = mock(Bundle.class);
        HealthConnectExportApi34.appendState(context, full36, 36);
        verify(full36).putInt("healthConnectGrantedCount", 24);
        verify(full36).putInt("healthConnectTotalCount", 24);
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
    }
}
