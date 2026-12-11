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
}
