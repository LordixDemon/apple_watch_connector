package dev.applewatchandroid.bridge;

/**
 * Spacing policy for dashboard projections. A projection re-reads (and, after a disconnect wipes the
 * verified cache, re-authenticates through AndroidKeyStore) every stored observation, so a bulk sync
 * that inserts rows in hundreds of consecutive batches must not trigger one full read per batch.
 * The first projection after a quiet period still runs after the short coalescing window.
 */
final class HealthProjectionThrottle {
    static final long COALESCE_MS = 250L;
    static final long MIN_INTERVAL_MS = 5_000L;
    /** Sentinel for "no projection has finished in this session". */
    static final long NEVER = Long.MIN_VALUE;

    private HealthProjectionThrottle() { }

    /** Delay before the next projection, measured from when the previous one finished. */
    static long delay(long lastEndElapsedMs, long nowElapsedMs) {
        if (lastEndElapsedMs == NEVER) return COALESCE_MS;
        return Math.max(COALESCE_MS, lastEndElapsedMs + MIN_INTERVAL_MS - nowElapsedMs);
    }

    /**
     * Thread-safe coalescing/throttling gate shared between observation writers, the UI/main handler,
     * and the single-threaded projection worker. Prevents overlapping projections, preserves pending
     * updates when the observation queue rejects a submission, and isolates disconnect/reconnect
     * generations so an in-flight read cannot delay or reschedule the next session.
     */
    static final class Scheduler {
        private boolean timerScheduled;
        private boolean running;
        private boolean dirty;
        private long lastEndElapsedMs = NEVER;
        private long generation;

        /** Returns delay >= 0 to schedule the timer, or -1 if already scheduled or running. */
        synchronized long requestSchedule(long nowElapsedMs) {
            dirty = true;
            if (timerScheduled || running) return -1L;
            timerScheduled = true;
            return delay(lastEndElapsedMs, nowElapsedMs);
        }

        /** Returns generation token >= 0 to start a projection pass, or -1 if nothing to run. */
        synchronized long onTimerFired() {
            timerScheduled = false;
            if (!dirty || running) return -1L;
            dirty = false;
            running = true;
            return generation;
        }

        /** Re-arms after a full queue rejected submission. Returns retry delay >= 0, or -1 if stale. */
        synchronized long onSubmitRejected(long token) {
            if (token != generation) return -1L;
            running = false;
            dirty = true;
            if (timerScheduled) return -1L;
            timerScheduled = true;
            return COALESCE_MS;
        }

        /** Records completion of a projection pass. Returns follow-up delay >= 0 if more data arrived, or -1. */
        synchronized long onFinish(long token, long nowElapsedMs) {
            if (token != generation) return -1L;
            running = false;
            lastEndElapsedMs = nowElapsedMs;
            if (dirty && !timerScheduled) {
                timerScheduled = true;
                return delay(lastEndElapsedMs, nowElapsedMs);
            }
            return -1L;
        }

        /** Cancels all pending state and advances the generation across disconnect/close boundaries. */
        synchronized void reset() {
            generation++;
            timerScheduled = false;
            running = false;
            dirty = false;
            lastEndElapsedMs = NEVER;
        }
    }
}
