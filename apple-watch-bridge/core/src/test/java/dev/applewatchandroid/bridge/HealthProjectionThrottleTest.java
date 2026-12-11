package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import org.junit.Test;

public final class HealthProjectionThrottleTest {
    @Test public void firstProjectionOnlyWaitsForTheCoalescingWindow() {
        assertEquals(HealthProjectionThrottle.COALESCE_MS, HealthProjectionThrottle.delay(HealthProjectionThrottle.NEVER, 0));
        assertEquals(HealthProjectionThrottle.COALESCE_MS, HealthProjectionThrottle.delay(HealthProjectionThrottle.NEVER, 123_456));
    }

    @Test public void burstsWaitForTheMinimumIntervalSinceTheLastProjectionEnded() {
        long end = 1_000_000;
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS, HealthProjectionThrottle.delay(end, end));
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS - 4_000, HealthProjectionThrottle.delay(end, end + 4_000));
        assertEquals(HealthProjectionThrottle.COALESCE_MS,
                HealthProjectionThrottle.delay(end, end + HealthProjectionThrottle.MIN_INTERVAL_MS));
        assertEquals(HealthProjectionThrottle.COALESCE_MS,
                HealthProjectionThrottle.delay(end, end + 10 * HealthProjectionThrottle.MIN_INTERVAL_MS));
    }

    @Test public void delayIsNeverShorterThanCoalescingOrLongerThanTheInterval() {
        long end = 50_000;
        for (long now = end - 1_000; now < end + 20_000; now += 37) {
            long delay = HealthProjectionThrottle.delay(end, now);
            assertTrue(delay >= HealthProjectionThrottle.COALESCE_MS);
            if (now >= end) assertTrue(delay <= HealthProjectionThrottle.MIN_INTERVAL_MS);
        }
    }
}
