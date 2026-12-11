package dev.applewatchandroid.bridge;

import android.os.SystemClock;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mockStatic;

public class WatchUnlockClockTest {
    @Test public void nearbyDeadlineAndRssiSampleUseAndroidElapsedTimeAfterSuspend() {
        long elapsedMs = 117_240_000L;
        try (var clock = mockStatic(SystemClock.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(elapsedMs);
            clock.when(SystemClock::elapsedRealtimeNanos).thenReturn(elapsedMs * 1_000_000);
            long deadline = SystemClock.elapsedRealtime() + 13_000;
            assertEquals(13_000L, deadline - BridgeClock.elapsedRealtime());

            var proximity = new BluetoothUnlockProximity(SystemClock.elapsedRealtime());
            byte[] rssiComplete = {14, 7, 1, 5, 20, 0, 1, 0, -50};
            for (long delay : new long[]{0, 250}) {
                clock.when(SystemClock::elapsedRealtime).thenReturn(elapsedMs + delay);
                clock.when(SystemClock::elapsedRealtimeNanos).thenReturn((elapsedMs + delay) * 1_000_000);
                byte[] sample = BluetoothUnlockProximity.sample(rssiComplete, 1, BridgeClock.elapsedRealtime());
                proximity.receive(sample, SystemClock.elapsedRealtime());
            }
            assertTrue(proximity.verified(SystemClock.elapsedRealtime()));
            assertFalse(proximity.verified(SystemClock.elapsedRealtime() + 2_000));
        }
    }
}
