package dev.applewatchandroid.bridge;

/**
 * Operational TCP retransmission timer (RFC 6298 shape) for the IDS streams carried over the normal link.
 *
 * <p>A fixed one-second pass retransmits every outstanding segment whenever any byte is unacknowledged,
 * regardless of the segment's age: a request queued a few milliseconds before such a pass is re-sent before
 * the Watch's ACK can arrive, doubling the airtime of every outbound message. This timer only fires once the
 * oldest unacknowledged data has waited a full RTO without acknowledgement progress, and backs off while the
 * Watch stays silent.</p>
 */
final class TcpRetransmitTimer {
    static final long INITIAL_RTO_MS = 1_000L;
    static final long MAX_RTO_MS = 4_000L;

    private long armedAtMs = -1L;
    private long lastProgress;
    private long rtoMs = INITIAL_RTO_MS;

    /**
     * Records the current unacknowledged byte count and the streams' acknowledgement-progress token
     * (changes whenever any SND.UNA advances). Zero bytes disarm; progress restarts the timer at the initial
     * RTO; new data queued behind still-unacknowledged bytes keeps the existing deadline.
     */
    void observe(long nowMs, long unacknowledged, long acknowledgementProgress) {
        if (unacknowledged <= 0) {
            armedAtMs = -1L;
            rtoMs = INITIAL_RTO_MS;
        } else if (armedAtMs < 0 || acknowledgementProgress != lastProgress) {
            armedAtMs = nowMs;
            rtoMs = INITIAL_RTO_MS;
        }
        lastProgress = acknowledgementProgress;
    }

    /** True when the oldest unacknowledged data has been outstanding for a full RTO. */
    boolean due(long nowMs) {
        return armedAtMs >= 0 && nowMs - armedAtMs >= rtoMs;
    }

    /** Call after a retransmission: restarts the timer with a doubled RTO (capped). */
    void retransmitted(long nowMs) {
        armedAtMs = nowMs;
        rtoMs = Math.min(MAX_RTO_MS, rtoMs * 2);
    }

    void reset() {
        armedAtMs = -1L;
        rtoMs = INITIAL_RTO_MS;
    }

    long rtoMs() { return rtoMs; }
}
