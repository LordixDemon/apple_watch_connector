package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import android.content.pm.ApplicationInfo;
import org.junit.Test;

public final class ClockProviderGeneralizationTest {
    @Test
    public void brokerReusesFixedServiceSlotAndAcceptsPrivilegedAndUserBridgeApks() {
        assertEquals("awc.clock.alarm.broker", ClockProviderBroker.BROKER_SERVICE);
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/data/app/~~hash==/dev.applewatchandroid.bridge-abc==/base.apk"));
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/system/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/product/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertFalse(ClockProviderBroker.isTrustedApkClasspath("/data/local/tmp/evil.apk"));
        assertFalse(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/system/priv-app/../../data/local/tmp/evil.apk"));
    }

    @Test
    public void deskClockEligibilityWorksAcrossRomsWithoutSingleHashPinning() {
        var systemClock = new ApplicationInfo();
        systemClock.sourceDir = "/product/app/DeskClock/DeskClock.apk";
        systemClock.flags = ApplicationInfo.FLAG_SYSTEM;
        assertTrue(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", systemClock));

        var updatedClock = new ApplicationInfo();
        updatedClock.sourceDir = "/data/app/~~123==/com.android.deskclock-abc==/base.apk";
        updatedClock.flags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        assertTrue(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", updatedClock));

        assertFalse(ClockProviderBroker.isEligibleClockApp("com.evil.clock", systemClock));
        assertFalse(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", null));
    }

    @Test
    public void alarmCreateRowDynamicallyAdaptsToStockAospAndCustomRomSchemas() {
        var alarm = new AlarmValue(7, 30, 0x1F, true, "Morning");
        String[] stockAosp9 = {
            "_id", "hour", "minutes", "daysofweek", "enabled", "vibrate", "label", "ringtone",
            "delete_after_use"
        };
        Object[] row9 = ClockNativeAlarms.buildCreateRow(stockAosp9, alarm, "content://ring");
        assertEquals(9, row9.length);
        assertEquals(-1L, row9[0]);
        assertEquals(7, row9[1]);
        assertEquals(30, row9[2]);
        assertEquals(0x1F, row9[3]);
        assertEquals(0, row9[4]); // inserted disabled before registration
        assertEquals("Morning", row9[6]);
        assertEquals("content://ring", row9[7]);

        String[] lineage11 = {
            "_id", "hour", "minutes", "daysofweek", "enabled", "vibrate", "label", "ringtone",
            "delete_after_use", "incvol", "pre_alarm"
        };
        Object[] row11 = ClockNativeAlarms.buildCreateRow(lineage11, alarm, "content://ring");
        assertEquals(11, row11.length);
        assertEquals(0, row11[9]);
        assertEquals(0, row11[10]);
    }

    @Test
    public void allowedAuthorityAcceptsDeskClockWithoutDuplicateSetFailure() {
        assertTrue(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "com.android.deskclock"));
        assertTrue(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "settings"));
        assertFalse(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "contacts"));
        assertFalse(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", null));
    }
}
