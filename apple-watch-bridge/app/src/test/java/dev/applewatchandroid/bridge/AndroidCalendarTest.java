package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class AndroidCalendarTest {
    @Test
    public void statusDoesNotKeepStaleSyncingWithoutAReadyWatch() {
        assertEquals("PERMISSION_REQUIRED",
                AndroidCalendarSync.resolveStatus(false, true, "pair", "TRANSFERRED"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, false, null, "TRANSFERRED"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, false, "pair", "SYNCING"));
        assertEquals("TRANSFERRED",
                AndroidCalendarSync.resolveStatus(true, false, "pair", "TRANSFERRED"));
        assertEquals("SYNCING",
                AndroidCalendarSync.resolveStatus(true, true, "pair", "SYNCING"));
        assertEquals("READY",
                AndroidCalendarSync.resolveStatus(true, true, "pair", ""));
        assertEquals("RETRY_NEEDED",
                AndroidCalendarSync.resolveStatus(true, true, "pair", "RETRY_NEEDED"));
    }

    @Test
    public void opensCalendarSettingsOnlyWhenPermanentlyDenied() {
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(true, false));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(true, true));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(false, true));
        assertTrue(BridgePermissionActivity.shouldOpenCalendarSettings(false, false));
    }

    @Test
    public void boundsStringsAtUtf8CodePointBoundaries() {
        String value = "aé日😀";
        assertEquals("aé", AndroidCalendarSource.bounded(value, 3));
        assertEquals("aé日", AndroidCalendarSource.bounded(value, 6));
        assertEquals(value, AndroidCalendarSource.bounded(value, 64));
        assertEquals("", AndroidCalendarSource.bounded(value, 0));
        assertTrue(AndroidCalendarSource.bounded(value, 1).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length <= 1);
        assertEquals("", AndroidCalendarSource.bounded("日", 2));
    }

    @Test
    public void resolvesAndroidAndIsoDurationsWithBounds() {
        long hour = 3_600_000L;
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("", false));
        assertEquals(24 * hour, AndroidCalendarSource.resolveDurationMs("", true));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("3600", false));
        assertEquals(2 * hour + 30 * 60_000L, AndroidCalendarSource.resolveDurationMs("P0DT2H30M", false));
        assertEquals(7 * 24 * hour, AndroidCalendarSource.resolveDurationMs("P1W", false));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("500000000000", false));
        assertEquals(24 * hour, AndroidCalendarSource.resolveDurationMs("0", true));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("P999999999999999999999S", false));
        assertFalse(AndroidCalendarSource.resolveDurationMs("garbage", false) <= 0);
    }
}
