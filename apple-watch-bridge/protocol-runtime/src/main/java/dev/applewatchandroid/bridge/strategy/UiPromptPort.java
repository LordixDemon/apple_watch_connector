package dev.applewatchandroid.bridge.strategy;

import dev.applewatchandroid.bridge.IdsControlChannelCrypto;
import dev.applewatchandroid.bridge.PairingSessionRecord;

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

    /** Outbound operational Alloy envelope prepared by the runtime host for legacy IDSBTLink TX. */
    final class OperationalAppEnvelope implements AutoCloseable {
        private final String topic;
        private final boolean dataMessage;
        private final int protobufType;
        private final boolean isResponse;
        private final String peerResponseIdentifier;
        private final boolean wantsAppAck;
        private final boolean expectsPeerResponse;
        private final String messageUuid;
        private final String laneName;
        private final Integer protectionClass;
        private final int idsPriority;
        private byte[] payload;
        private boolean closed;

        public OperationalAppEnvelope(
                String topic,
                boolean dataMessage,
                int protobufType,
                boolean expectsPeerResponse,
                String messageUuid,
                byte[] payload) {
            this(topic, dataMessage, protobufType, false, null, true, expectsPeerResponse,
                    messageUuid, null, null, -1, payload);
        }

        public OperationalAppEnvelope(
                String topic,
                boolean dataMessage,
                int protobufType,
                boolean isResponse,
                String peerResponseIdentifier,
                boolean wantsAppAck,
                boolean expectsPeerResponse,
                String messageUuid,
                String laneName,
                Integer protectionClass,
                byte[] payload) {
            this(topic, dataMessage, protobufType, isResponse, peerResponseIdentifier, wantsAppAck,
                    expectsPeerResponse, messageUuid, laneName, protectionClass, -1, payload);
        }

        public OperationalAppEnvelope(
                String topic,
                boolean dataMessage,
                int protobufType,
                boolean isResponse,
                String peerResponseIdentifier,
                boolean wantsAppAck,
                boolean expectsPeerResponse,
                String messageUuid,
                String laneName,
                Integer protectionClass,
                int idsPriority,
                byte[] payload) {
            if (protectionClass != null
                    && protectionClass != IdsControlChannelCrypto.PROTECTION_CLASS_C
                    && protectionClass != IdsControlChannelCrypto.PROTECTION_CLASS_A
                    && protectionClass != IdsControlChannelCrypto.PROTECTION_CLASS_D) {
                throw new IllegalArgumentException("Invalid IDS protection class: " + protectionClass);
            }
            if (idsPriority != -1 && idsPriority != 100 && idsPriority != 200 && idsPriority != 300) {
                throw new IllegalArgumentException("Invalid IDS priority: " + idsPriority);
            }
            this.topic = topic;
            this.dataMessage = dataMessage;
            this.protobufType = protobufType;
            this.isResponse = isResponse;
            this.peerResponseIdentifier = peerResponseIdentifier;
            this.wantsAppAck = wantsAppAck;
            this.expectsPeerResponse = expectsPeerResponse;
            this.messageUuid = messageUuid;
            this.laneName = laneName;
            this.protectionClass = protectionClass;
            this.idsPriority = idsPriority;
            this.payload = payload == null ? new byte[0] : payload.clone();
        }

        public String topic() {
            return topic;
        }

        public boolean isDataMessage() {
            return dataMessage;
        }

        public int protobufType() {
            return protobufType;
        }

        public boolean isResponse() {
            return isResponse;
        }

        public String peerResponseIdentifier() {
            return peerResponseIdentifier;
        }

        public boolean wantsAppAck() {
            return wantsAppAck;
        }

        public boolean expectsPeerResponse() {
            return expectsPeerResponse;
        }

        public String messageUuid() {
            return messageUuid;
        }

        public String laneName() {
            return laneName;
        }

        public Integer protectionClass() {
            return protectionClass;
        }

        public int idsPriority() {
            return idsPriority;
        }

        public byte[] copyPayload() {
            if (closed || payload == null) {
                return new byte[0];
            }
            return payload.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
                payload = null;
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

    /**
     * Publishes operational transport readiness ({@code BRIDGE_TRANSPORT_V1:READY:<epoch>} +
     * {@code OPERATIONAL IDS READY}) for a verified operational legacy reconnect once both peer
     * {@code Hello} and at least one IDS data lane are ready. Returns {@code true} if published.
     */
    default boolean publishOperationalIdsReady(
            PairingSessionRecord record,
            String peerProductVersion,
            String peerBuildVersion) {
        return false;
    }

    /** Overload carrying live peer model and optional Class-A key for Health NanoSync bootstrap. */
    default boolean publishOperationalIdsReady(
            PairingSessionRecord record,
            String peerProductType,
            String peerProductVersion,
            String peerBuildVersion,
            byte[] livePeerClassAPublicKey) {
        return publishOperationalIdsReady(record, peerProductVersion, peerBuildVersion);
    }

    /** Clears operational transport readiness ({@code BRIDGE_TRANSPORT_V1:DOWN}) when the link ends. */
    default void publishOperationalIdsDown() {
    }

    /** Polls the next queued operational outbound command prepared for legacy IDSBTLink TX, or {@code null}. */
    default OperationalAppEnvelope pollOperationalOutboundMessage() {
        return null;
    }

    /** Delivers an inbound operational Alloy payload (e.g. Software Update or FindMy reply) to the host. */
    default void deliverOperationalInboundMessage(
            String topic,
            boolean isDataMessage,
            int protobufType,
            String peerResponseIdentifier,
            byte[] payload) {
    }

    /** Full-metadata overload forwarding Health/NSS/OTA message UUID, response flag, streamId, and flags. */
    default void deliverOperationalInboundMessage(
            String topic,
            boolean isDataMessage,
            int protobufType,
            boolean response,
            String peerResponseIdentifier,
            String messageUuid,
            int streamId,
            int flags,
            byte[] payload) {
        deliverOperationalInboundMessage(topic, isDataMessage, protobufType, peerResponseIdentifier, payload);
    }

    /** Full-metadata overload also forwarding inbound UTun lane name, priority, and SecOTR protection class. */
    default void deliverOperationalInboundMessage(
            String topic,
            boolean isDataMessage,
            int protobufType,
            boolean response,
            String peerResponseIdentifier,
            String messageUuid,
            int streamId,
            int flags,
            String laneName,
            int priority,
            int otrProtectionClass,
            byte[] payload) {
        deliverOperationalInboundMessage(
                topic, isDataMessage, protobufType, response, peerResponseIdentifier, messageUuid, streamId, flags, payload);
    }

    /** Reports an inbound IDS {@code AppAck} for an operational legacy topic (e.g. OTA or Health). */
    default void deliverOperationalAppAck(String topic, String peerResponseIdentifier) {
    }

    /** Reports an inbound IDS SocketPair transport ACK ({@code 0x01}/{@code 0x15}) for an operational legacy message. */
    default void deliverOperationalTransportAck(String topic, String messageUuid, boolean expired) {
    }
}
