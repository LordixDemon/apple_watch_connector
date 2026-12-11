package dev.applewatchandroid.bridge;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Per-pair minimum intervals for reconnect/screen-driven requests whose result rarely changes. */
final class ReconnectSyncGate {
    /** A READY must hold this long before domain resync runs; rapid reconnect flaps coalesce into one. */
    static final long SETTLE_MS = 4_000;
    static final long DEVICE_ABOUT_INTERVAL_MS = 15 * 60_000L;
    static final long SCREEN_CHECK_INTERVAL_MS = 5 * 60_000L;
    private final Map<String, Long> last = new HashMap<>();
    private String pairing;

    /** True (and recorded) when {@code key} has not run for this pairing within {@code intervalMs}. */
    synchronized boolean due(String key, String currentPairing, long nowMs, long intervalMs) {
        if (!Objects.equals(currentPairing, pairing)) { last.clear(); pairing = currentPairing; }
        Long previous = last.get(key);
        if (previous != null && nowMs - previous < intervalMs) return false;
        last.put(key, nowMs);
        return true;
    }
}
