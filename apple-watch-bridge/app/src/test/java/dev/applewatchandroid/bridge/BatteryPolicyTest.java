package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;

public final class BatteryPolicyTest {
    @Test
    public void clockMirrorsNeverScheduleIdleFollowUps() {
        var alarms = new SyncCadence(10_000, -1, 10_000, 30 * 60_000);
        assertEquals(-1, alarms.delay(false, false, false));
        assertEquals(
                -1,
                alarms.delay(
                        false, true, false)); // Screen on alone is not a reason to poll the Watch.
        assertEquals(10_000, alarms.delay(true, false, false));
        assertEquals(10_000, alarms.delay(false, false, true));
        var worldClock = new SyncCadence(60_000, 60_000, -1, 30 * 60_000);
        assertEquals(-1, worldClock.delay(false, false, false));
        assertEquals(60_000, worldClock.delay(false, true, false));
    }

    @Test
    public void repeatedFailuresBackOffExponentiallyAndResetOnSuccess() {
        var alarms = new SyncCadence(10_000, -1, 10_000, 30 * 60_000);
        long[] expected = {
            20_000, 40_000, 80_000, 160_000, 320_000, 640_000, 1_280_000, 1_800_000, 1_800_000
        };
        for (long delay : expected) {
            alarms.failure();
            assertEquals(delay, alarms.delay(true, false, false));
        }
        for (int i = 0; i < 40; i++) alarms.failure();
        assertEquals(1_800_000, alarms.delay(true, false, false));
        assertFalse(alarms.eventAllowed(1_000_000, 999_000));
        assertTrue(alarms.eventAllowed(1_000_000 + 1_800_000, 1_000_000));
        alarms.success();
        assertEquals(10_000, alarms.delay(true, false, false));
        assertTrue(alarms.eventAllowed(5, 4));
    }

    @Test
    public void timerExpiryReadIsAlignedOnceBeforeTheEarliestRunningTimer() {
        var running =
                new AndroidTimerPreferences.Timer(
                        1, AndroidTimerPreferences.RUNNING, 60_000, 60_000, 60_000, "", "r");
        var later =
                new AndroidTimerPreferences.Timer(
                        2, AndroidTimerPreferences.RUNNING, 90_000, 90_000, 90_000, "", "r");
        var paused =
                new AndroidTimerPreferences.Timer(
                        3, AndroidTimerPreferences.PAUSED, 5_000, 5_000, 5_000, "", "r");
        assertEquals(
                60_000 - 1_000 - AndroidTimerSync.EXPIRY_LEAD_MS,
                AndroidTimerSync.expiryDelay(List.of(later, running, paused), 1_000));
        assertEquals(-1, AndroidTimerSync.expiryDelay(List.of(paused), 0));
        var almost =
                new AndroidTimerPreferences.Timer(
                        4, AndroidTimerPreferences.RUNNING, 60_000, 60_000, 2_500, "", "r");
        assertEquals(
                "Inside the lead window the fresh snapshot suffices",
                -1,
                AndroidTimerSync.expiryDelay(List.of(almost), 0));
    }

    @Test
    public void clockWritesOnlyWakeWatchForChangedTimerRevisions() {
        var running = new AndroidTimerPreferences.Timer(1, 1, 60_000, 60_000, 60_000, "", "started");
        var later = new AndroidTimerPreferences.Timer(1, 1, 60_000, 60_000, 55_000, "", "started");
        var paused = new AndroidTimerPreferences.Timer(1, 2, 60_000, 60_000, 55_000, "", "paused");
        var previous = java.util.Map.of(1, running);
        assertTrue(AndroidTimerSync.samePhoneTimers(previous, List.of(later)));
        assertFalse(AndroidTimerSync.samePhoneTimers(previous, List.of(paused)));
        assertFalse(AndroidTimerSync.samePhoneTimers(previous, List.of()));
        assertFalse(AndroidTimerSync.samePhoneTimers(java.util.Map.of(), List.of(running)));
    }

    @Test
    public void clockEventsCoalesceAndUnlockHintsAreLimited() {
        assertEquals(2_000, SyncCadence.clockHintDelay(100_000, 0));
        assertEquals(30_000, SyncCadence.clockHintDelay(100_000, 100_000));
        assertEquals(15_000, SyncCadence.clockHintDelay(115_000, 100_000));
        assertEquals(2_000, SyncCadence.clockHintDelay(130_000, 100_000));
        assertFalse(SyncCadence.unlockHintDue(399_999, 100_000));
        assertTrue(SyncCadence.unlockHintDue(400_000, 100_000));
    }
}
