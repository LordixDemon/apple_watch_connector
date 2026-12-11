package dev.applewatchandroid.bridge;

/**
 * Follow-up schedule for a clock mirror (alarms, timers, world clock). iOS ground truth shows
 * change-driven CompanionSync deltas, not periodic polling, so this never schedules a background
 * follow-up while the phone is idle: only while the owner is viewing the mirror, optionally while
 * the screen is on, or while an unconfirmed change must be resolved. Failures back off
 * exponentially.
 */
final class SyncCadence {
    static final long VIEWING_WINDOW_MS = 15_000;
    static final long CLOCK_EVENT_MIN_INTERVAL_MS = 30_000;
    private static final long COALESCE_MS = 2_000;
    static final long UNLOCK_MIN_INTERVAL_MS = 5 * 60_000L;

    static long clockHintDelay(long now, long lastHint) {
        return Math.max(COALESCE_MS, lastHint + CLOCK_EVENT_MIN_INTERVAL_MS - now);
    }

    static boolean unlockHintDue(long now, long lastUnlock) {
        return now - lastUnlock >= UNLOCK_MIN_INTERVAL_MS;
    }

    private final long viewingMs, interactiveMs, pendingMs, maxBackoffMs;
    private int failures;

    /** {@code interactiveMs} or {@code pendingMs} of -1 disables that follow-up source. */
    SyncCadence(long viewingMs, long interactiveMs, long pendingMs, long maxBackoffMs) {
        if (viewingMs < 1 || maxBackoffMs < viewingMs)
            throw new IllegalArgumentException("Invalid cadence");
        this.viewingMs = viewingMs;
        this.interactiveMs = interactiveMs;
        this.pendingMs = pendingMs;
        this.maxBackoffMs = maxBackoffMs;
    }

    synchronized void success() {
        failures = 0;
    }

    synchronized void failure() {
        if (failures < 30) failures++;
    }

    synchronized int failures() {
        return failures;
    }

    /** Delay before the next follow-up cycle, or -1 when nothing should be scheduled. */
    synchronized long delay(boolean viewing, boolean interactive, boolean pending) {
        long base =
                viewing
                        ? viewingMs
                        : pending && pendingMs > 0
                                ? pendingMs
                                : interactive && interactiveMs > 0 ? interactiveMs : -1;
        if (base < 0) return -1;
        if (failures == 0) return base;
        long backoff = base;
        for (int i = 0; i < failures && backoff < maxBackoffMs; i++) backoff *= 2;
        return Math.max(base, Math.min(maxBackoffMs, backoff));
    }

    /** Whether an event-driven (non-owner) trigger should run now, given failures in backoff. */
    synchronized boolean eventAllowed(long nowMs, long lastAttemptMs) {
        if (failures == 0 || lastAttemptMs <= 0) return true;
        long backoff = viewingMs;
        for (int i = 0; i < failures && backoff < maxBackoffMs; i++) backoff *= 2;
        return nowMs - lastAttemptMs >= Math.min(maxBackoffMs, backoff);
    }
}
