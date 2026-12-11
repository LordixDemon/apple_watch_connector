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

    @Test public void schedulerCoalescesInFlightArrivalsAndSpacesFollowUpByMinInterval() {
        var scheduler = new HealthProjectionThrottle.Scheduler();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(1_000));
        assertEquals(-1L, scheduler.requestSchedule(1_100));
        long token = scheduler.onTimerFired();
        assertTrue(token >= 0);
        // Arrivals during an in-flight projection must not start a parallel 250ms refresh.
        assertEquals(-1L, scheduler.requestSchedule(1_500));
        assertEquals(-1L, scheduler.requestSchedule(1_900));
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS, scheduler.onFinish(token, 2_000));
        // Duplicate arrivals while the 5s follow-up timer is armed stay coalesced.
        assertEquals(-1L, scheduler.requestSchedule(3_000));
        long nextToken = scheduler.onTimerFired();
        assertEquals(token, nextToken);
        // No new arrivals during the second pass -> idle after completion.
        assertEquals(-1L, scheduler.onFinish(nextToken, 7_500));
    }

    @Test public void schedulerRetriesWhenQueueRejectsAndIgnoresStaleFinishAfterReset() {
        var scheduler = new HealthProjectionThrottle.Scheduler();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(100));
        long token = scheduler.onTimerFired();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.onSubmitRejected(token));
        long retried = scheduler.onTimerFired();
        assertEquals(token, retried);

        // Disconnect resets the scheduler while the projection is still in flight.
        scheduler.reset();
        // The stale worker completion must not pollute the next session's first projection delay.
        assertEquals(-1L, scheduler.onFinish(retried, 5_000));
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(5_010));
    }
}
