package dev.applewatchandroid.bridge.strategy;

import java.util.Arrays;

/**
 * Interactive owner prompt & structured diagnostic logging port injected into strategies.
 * Implementations must emit the unified {@code PIN_REQUIRED:} marker for all strategies (S1–S4)
 * and must never log PIN digits, numeric comparison digits, or cryptographic secrets.
 */
public interface UiPromptPort {
    /** Outcome returned when an Activation Lock (buddyml) owner challenge finishes. */
    final class ActivationChallengeOutcome implements AutoCloseable {
        private final boolean resolved;
        private final boolean cancelled;
        private final int statusCode;
        private byte[] body;
        private byte[] archivedHeaders;
        private final String failure;
        private boolean closed;

        public ActivationChallengeOutcome(
                boolean resolved,
                boolean cancelled,
                int statusCode,
                byte[] body,
                byte[] archivedHeaders,
                String failure) {
            this.resolved = resolved;
            this.cancelled = cancelled;
            this.statusCode = statusCode;
            this.body = body == null ? null : body.clone();
            this.archivedHeaders = archivedHeaders == null ? null : archivedHeaders.clone();
            this.failure = failure;
        }

        public boolean isResolved() {
            return resolved;
        }

        public boolean isCancelled() {
            return cancelled;
        }

        public int statusCode() {
            return statusCode;
        }

        public String failure() {
            return failure;
        }

        public byte[] copyBody() {
            return (closed || body == null) ? null : body.clone();
        }

        public byte[] copyArchivedHeaders() {
            return (closed || archivedHeaders == null) ? null : archivedHeaders.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (body != null) {
                Arrays.fill(body, (byte) 0);
                body = null;
            }
            if (archivedHeaders != null) {
                Arrays.fill(archivedHeaders, (byte) 0);
                archivedHeaders = null;
            }
        }
    }

    /** Prompts the owner with {@code PIN_REQUIRED:} and returns a 6-digit {@code char[]} (caller wipes). */
    char[] awaitSixDigitPin(long timeoutMs) throws Exception;

    /** Prompts the owner to confirm a 6-digit LE SC Numeric Comparison value. */
    default boolean confirmNumericComparison(int sixDigitCode, long timeoutMs) throws Exception {
        return false;
    }

    /** Emits a structured, secret-free diagnostic line. */
    void log(String message);

    /** Emits a column-0 {@code WATCH_SETUP_PHASE_V1:<phase>} line for companion UI parsers. */
    default void emitSetupPhase(String phase) {
        if (phase != null && !phase.isBlank()) {
            log("WATCH_SETUP_PHASE_V1:" + phase);
        }
    }

    /** Reports live legacy IDS NanoRegistry probe/property milestones to the hosting session. */
    default void reportLegacyIdsStatus(String nanoRegistryProbeStatus, boolean watchPropertiesObserved) {
    }

    /** Attaches the owner Activation Lock challenge handler for the active pairing session. */
    default void attachActivationChallenge() {
    }

    /** Detaches the owner Activation Lock challenge handler when the pairing session ends. */
    default void detachActivationChallenge() {
    }

    /** Presents an Albert buddyml challenge page to the owner; returns {@code true} if handled. */
    default boolean offerActivationChallenge(byte[] responseBody, long generation, int attempt) {
        return false;
    }

    /** Polls for a completed owner Activation Lock challenge resolution. */
    default ActivationChallengeOutcome pollActivationChallenge() {
        return null;
    }
}
