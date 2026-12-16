package dev.applewatchandroid.bridge;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Pure, transport-agnostic state machine for Apple Watch watchOS 1–5 (Strategies 1 &amp; 2)
 * {@code IDSUTunController} sessions running over {@code IDSBTLink} ({@code com.apple.ids},
 * BT_CL service {@code 0x0003}).
 *
 * <p>Implements the binary-verified non-IPsec Bluetooth UTun stack:
 * <ol>
 *   <li>{@link IdsUtunPacketCodec}: strips/adds the 1-byte {@code 0x20} TCP header with
 *       zero-address IPv6 pseudo-header checksum ({@code tcp6checksum(NULL, NULL, ...)}),
 *       while cleanly ignoring {@code IDSLinkManager} LMCommands ({@code 0x40..0x5F}).</li>
 *   <li>Control channel over raw TCP {@code 1024 <-> 1024} (no NWSC): passive, active, and
 *       simultaneous TCP open; lenient watchOS 1–5 {@code Hello (0x01)} exchange with
 *       peer-matched compatibility negotiation; {@code SetupChannel (0x02)} /
 *       {@code SetupChannelForDirectMsg (0x0d)} negotiation.</li>
 *   <li>Data channels over negotiated raw TCP ports ({@code 1025+ <-> watchPort}):
 *       {@code IDSSocketPair} ({@code Handshake}, {@code KeepAlive}, {@code ServiceMap},
 *       {@code Ack}, {@code AppAck}, {@code Fragment}, {@code Protobuf}, {@code Data},
 *       {@code Dictionary}).</li>
 *   <li>NanoRegistry Class-D ({@code com.apple.private.alloy.bluetoothregistry}) reachability
 *       probe ({@code Ping}), pairing-mode compatibility messages, and Class-C
 *       ({@code com.apple.private.alloy.bluetoothregistryclassc}) property exchange.</li>
 * </ol>
 * </p>
 */
public final class IdsUtunSession implements AutoCloseable {
    private static final long CONTROL_ACTIVE_SYN_DELAY_MS = 350L;
    private static final long CONTROL_RESET_RETRY_DELAY_MS = 1_200L;
    private static final int MAX_CONTROL_SYN_RETRIES = 8;
    private static final long PROACTIVE_HELLO_DELAY_MS = 1_000L;
    private static final long CONTROL_HELLO_STALL_DIAG_MS = 3_000L;
    private static final int MAX_QUEUED_INBOUND_APP_MESSAGES = 64;
    private static final int MAX_OUTBOUND_OPERATIONAL_UUID_CORRELATIONS = 512;
    private static final long PROACTIVE_SETUP_CHANNELS_DELAY_MS = 800L;
    private static final long DATA_ACTIVE_SYN_DELAY_MS = 300L;
    private static final int MAX_DATA_SYN_RETRANSMITS = 6;
    private static final long TCP_RETRANSMIT_INTERVAL_MS = 3_000L;
    private static final long TIMESYNC_STATE_DEBOUNCE_MS = 1_000L;
    private static final long KEEP_ALIVE_INTERVAL_MS = 15_000L;
    private static final int FIRST_LOCAL_DATA_PORT = 1025;
    private static final int MAX_LOCAL_DATA_PORT = 65_000;
    private static final int MAX_DATA_LANES = 32;
    private static final double APPLE_REFERENCE_UNIX_SECONDS = 978_307_200.0;
    private static final long PHONE_SNAPSHOT_PACING_FALLBACK_MS = 1_200L;
    private static final long PROPERTY_REQUEST_PACING_FALLBACK_MS = 1_000L;
    private static final long STAGE3_START_DELAY_MS = 1_500L;
    private static final long STAGE3_POST_NORMAL_DELAY_MS = 1_000L;
    private static final long ACTIVATION_PERMIT_RETRY_MS = 15_000L;
    private static final int MAX_ACTIVATION_PERMIT_RETRIES = 2;
    private static final long ALREADY_ACTIVATED_GRACE_MS = 6_000L;
    private static final long LANGUAGE_STATUS_FALLBACK_MS = 6_000L;
    private static final long PB_BRIDGE_NORMAL_ACK_FALLBACK_MS = 1_000L;
    private static final long PREPARE_INITIAL_SYNC_FALLBACK_MS = 10_000L;
    private static final long RESUME_SYNC_WAIT_PROPERTIES_MS = 2_000L;
    private static final long RESUME_SYNC_START_TO_COMPLETION_FALLBACK_MS = 500L;
    private static final int SOCKETPAIR_CMD_ENCRYPTED = 0x05;
    private static final int SOCKETPAIR_CMD_OTR_ENCRYPTED = 0x17;
    private static final int SOCKETPAIR_CMD_OTR = 0x18;
    private static final int OTR_CONTROL_MESSAGE_VERSION = 1;
    private static final long OTR_RENEGOTIATION_COOLDOWN_MS = 2_000L;
    private static final int SOCKETPAIR_CMD_ERROR = 0x26;
    private static final long HELLO_CAP_BASELINE = 0x08DL;
    private static final long HELLO_CAP_LEGACY_V5_DEFAULT = 0x2FFL;
    private static final long HELLO_CAP_DISALLOWED_LEGACY = 0x100L | 0x400L | 0x800L;
    public static final String NSURL_SESSION_PROXY_TOPIC = "com.apple.private.alloy.nsurlsessionproxy";
    static final int OUTBOUND_TCP_BACKPRESSURE_BYTES = 32 * 1024;
    private static final int MAX_PENDING_OTR_FRAMES_PER_TOKEN = 64;
    static final int PENDING_OTR_BACKPRESSURE_FRAMES = MAX_PENDING_OTR_FRAMES_PER_TOKEN / 2;

    public enum ActivationLeg {
        SESSION,
        ACTIVATION
    }

    public static final class PendingActivationRequest implements AutoCloseable {
        private final long generation;
        private final int attempt;
        private final ActivationLeg leg;
        private byte[] archivedRequest;
        private final String watchMessageUuid;
        private boolean closed;

        PendingActivationRequest(
                long generation,
                int attempt,
                ActivationLeg leg,
                byte[] archivedRequest,
                String watchMessageUuid) {
            this.generation = generation;
            this.attempt = attempt;
            this.leg = leg;
            this.archivedRequest = archivedRequest == null ? null : archivedRequest.clone();
            this.watchMessageUuid = watchMessageUuid;
        }

        public long generation() {
            return generation;
        }

        public int attempt() {
            return attempt;
        }

        public ActivationLeg leg() {
            return leg;
        }

        public String watchMessageUuid() {
            return watchMessageUuid;
        }

        public byte[] copyArchivedRequest() {
            if (closed || archivedRequest == null) {
                return null;
            }
            return archivedRequest.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (archivedRequest != null) {
                Arrays.fill(archivedRequest, (byte) 0);
                archivedRequest = null;
            }
        }
    }

    public static final class InboundAppMessage implements AutoCloseable {
        private final String topic;
        private final boolean dataMessage;
        private final int protobufType;
        private final boolean response;
        private final String peerResponseIdentifier;
        private final String messageUuid;
        private final int streamId;
        private final int flags;
        private final String laneName;
        private final int priority;
        private final int otrProtectionClass;
        private byte[] payload;
        private boolean closed;

        InboundAppMessage(
                String topic,
                boolean dataMessage,
                int protobufType,
                String peerResponseIdentifier,
                String messageUuid,
                byte[] payload) {
            this(topic, dataMessage, protobufType, false, peerResponseIdentifier, messageUuid, 1, 0,
                    null, -1, -1, payload);
        }

        InboundAppMessage(
                String topic,
                boolean dataMessage,
                int protobufType,
                boolean response,
                String peerResponseIdentifier,
                String messageUuid,
                int streamId,
                int flags,
                byte[] payload) {
            this(topic, dataMessage, protobufType, response, peerResponseIdentifier, messageUuid, streamId, flags,
                    null, -1, -1, payload);
        }

        InboundAppMessage(
                String topic,
                boolean dataMessage,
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
            this.topic = topic;
            this.dataMessage = dataMessage;
            this.protobufType = protobufType;
            this.response = response;
            this.peerResponseIdentifier = peerResponseIdentifier;
            this.messageUuid = messageUuid;
            this.streamId = streamId > 0 ? streamId : 1;
            this.flags = flags & 0xFF;
            this.laneName = laneName;
            this.priority = priority;
            this.otrProtectionClass = isValidProtectionClass(otrProtectionClass) ? otrProtectionClass : -1;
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
            return response;
        }

        public String peerResponseIdentifier() {
            return peerResponseIdentifier;
        }

        public String messageUuid() {
            return messageUuid;
        }

        public int streamId() {
            return streamId;
        }

        public int flags() {
            return flags;
        }

        public String laneName() {
            return laneName;
        }

        public int priority() {
            return priority;
        }

        public int otrProtectionClass() {
            return otrProtectionClass;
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

    public record InboundAppAck(String topic, String peerResponseIdentifier) {
    }

    public record InboundTransportAck(String topic, String messageUuid, boolean expired) {
    }

    public enum EventKind {
        LM_COMMAND_IGNORED,
        UDP_PACKET_OBSERVED,
        COMPRESSED_PACKET_OBSERVED,
        ENCRYPTED_LINK_OBSERVED,
        UNKNOWN_FRAME_OBSERVED,
        CONTROL_TCP_SYN_SENT,
        CONTROL_TCP_SYN_ACCEPTED,
        CONTROL_TCP_ESTABLISHED,
        CONTROL_TCP_RESET,
        PEER_HELLO_RECEIVED,
        LOCAL_HELLO_SENT,
        SETUP_CHANNEL_RX,
        SETUP_CHANNEL_SENT,
        CONTROL_MESSAGE_RX,
        DATA_TCP_SYN_SENT,
        DATA_TCP_ESTABLISHED,
        DATA_CHANNEL_READY,
        SERVICE_MAP_RX,
        NANOREGISTRY_PROBE_UPDATED,
        NANOREGISTRY_COMPATIBILITY_SENT,
        NANOREGISTRY_COMPATIBILITY_RX,
        NANOREGISTRY_PROPERTIES_SENT,
        NANOREGISTRY_WATCH_PROPERTIES_RX,
        IDS_DEVICE_INFO_TX,
        IDS_DEVICE_INFO_RX,
        TIMESYNC_RX,
        TIMESYNC_TX,
        STAGE3_POST_COMMIT_STARTED,
        STAGE3_PBBRIDGE_TX,
        STAGE3_PBBRIDGE_RX,
        STAGE3_ACTIVATION_PROXY_REQUESTED,
        STAGE3_ACTIVATION_CONFIRMED,
        STAGE3_INITIAL_SYNC_PREPARED,
        STAGE3_PAIRED_SYNC_TX,
        STAGE3_PAIRED_SYNC_RX,
        STAGE3_PAIRED_SYNC_COMPLETE,
        STAGE3_IS_SETUP_OBSERVED,
        SOCKETPAIR_OTR_RX,
        OTR_NEGOTIATION_RX,
        OTR_NEGOTIATION_TX,
        OTR_SESSION_READY,
        OTR_CRYPTO_ERROR,
        SOCKETPAIR_UNKNOWN_RX,
        ALLOY_MESSAGE_RX,
        ALLOY_MESSAGE_TX,
        ALLOY_TRANSPORT_ACK_RX,
        ALLOY_APP_ACK_RX
    }

    public record Event(EventKind kind, String summary) {
        public Event {
            Objects.requireNonNull(kind, "kind");
            summary = summary == null ? "" : summary;
        }
    }

    public static final class StepResult implements AutoCloseable {
        private final List<byte[]> outboundPayloads;
        private final List<Event> events;
        private boolean closed;

        private StepResult(List<byte[]> outboundPayloads, List<Event> events) {
            this.outboundPayloads = outboundPayloads;
            this.events = List.copyOf(events);
        }

        public List<byte[]> outboundPayloads() {
            requireOpen();
            List<byte[]> copies = new ArrayList<>(outboundPayloads.size());
            for (byte[] p : outboundPayloads) {
                copies.add(p.clone());
            }
            return List.copyOf(copies);
        }

        public List<Event> events() {
            requireOpen();
            return events;
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("IdsUtunSession.StepResult is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (byte[] p : outboundPayloads) {
                Arrays.fill(p, (byte) 0);
            }
            outboundPayloads.clear();
        }
    }

    private record FragmentBucketKey(boolean encrypted, int protectionClass, int priority) {
    }

    private static final FragmentBucketKey RAW_SOCKETPAIR_FRAGMENT_KEY =
            new FragmentBucketKey(false, -1, -1);

    private static final class DataLane implements AutoCloseable {
        private static final int MAX_FRAGMENT_BUCKETS = 32;

        int localPort;
        final String localGuid;
        final int protocol;
        final String account;
        final String service;
        final String name;
        final String laneKey;
        final IdsSocketPairCodec.StreamDecoder decoder = new IdsSocketPairCodec.StreamDecoder();
        final Map<FragmentBucketKey, IdsSocketPairCodec.FragmentReassembler> fragmentBuckets = new HashMap<>();

        int remotePort;
        String remoteGuid;
        boolean setupCompleted;
        long setupRepliedAtMs;
        Ipv6TcpStream tcp;
        boolean tcpEstablished;
        boolean handshakeSent;
        long handshakeVersionSent;
        boolean handshakeReceived;
        boolean peerUsesPlaintextOtrEnvelope;
        int otrVersion;
        long lastRetransmitMs;
        int synRetransmits;

        DataLane(int localPort, String localGuid, int protocol, String account, String service, String name) {
            this.localPort = localPort;
            this.localGuid = localGuid;
            this.protocol = protocol;
            this.account = account;
            this.service = service;
            this.name = name;
            this.laneKey = account + "/" + service + "/" + name;
        }

        boolean isClassD() {
            return IdsUtunConnectionName.isClassDIdentifier(name)
                    || NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(service)
                    || NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(name);
        }

        boolean isClassC() {
            return IdsUtunConnectionName.isClassCIdentifier(name)
                    || NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(service)
                    || NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(name);
        }

        boolean isUnifiedNonIpsec() {
            return IdsUtunConnectionName.isUnsuffixedDefaultPaired(name);
        }

        boolean isUrgent() {
            return name != null && name.toLowerCase(Locale.ROOT).contains("urgent");
        }

        int otrPriorityCode() {
            if (isUrgent()) {
                return 3;
            }
            if (name != null && name.toLowerCase(Locale.ROOT).contains("sync")) {
                return 1;
            }
            return 2;
        }

        String fallbackTopic() {
            if (isClassC()) {
                return NanoRegistryPropertyCodec.CLASS_C_SERVICE;
            }
            if (isClassD()) {
                return NanoRegistryPropertyCodec.CLASS_D_SERVICE;
            }
            return service != null && !service.isBlank() ? service : "localdelivery";
        }

        IdsSocketPairCodec.FragmentReassembler fragmentReassemblerFor(FragmentBucketKey key) {
            IdsSocketPairCodec.FragmentReassembler existing = fragmentBuckets.get(key);
            if (existing != null) {
                return existing;
            }
            if (fragmentBuckets.size() >= MAX_FRAGMENT_BUCKETS) {
                clearFragments();
            }
            IdsSocketPairCodec.FragmentReassembler created = new IdsSocketPairCodec.FragmentReassembler();
            fragmentBuckets.put(key, created);
            return created;
        }

        void resetFragmentBucket(FragmentBucketKey key) {
            IdsSocketPairCodec.FragmentReassembler existing = fragmentBuckets.remove(key);
            if (existing != null) {
                existing.close();
            }
        }

        void clearFragments() {
            for (IdsSocketPairCodec.FragmentReassembler reassembler : fragmentBuckets.values()) {
                reassembler.close();
            }
            fragmentBuckets.clear();
        }

        @Override
        public void close() {
            if (tcp != null) {
                tcp.close();
                tcp = null;
            }
            decoder.close();
            clearFragments();
        }
    }

    private final SecureRandom random;
    private final UUID localInstanceId;
    private final UUID localIdsDeviceUuid;
    private final byte[] localBluetoothAddressLe6;
    private byte[] localIdsPublicBundle;
    private IdsMessageProtectionIdentity ephemeralMessageProtection;
    private final boolean reconnectMode;
    private final boolean commitAuthorized;
    private final boolean resumePostActivationSync;
    private final String expectedPeerBuildVersion;
    private final int strategyWireId;
    private final IdsControlChannelCrypto controlChannelCrypto;
    private final boolean expectEncryptedControlChannel;
    private final long createdAtMs;

    private byte[] peerClassDPublicKey;
    private byte[] peerClassCPublicKey;
    private byte[] peerClassAPublicKey;
    private String observedPeerIdsDeviceId;

    private Ipv6TcpStream controlStream;
    private IdsControlChannelCodec.StreamDecoder controlDecoder =
            IdsControlChannelCodec.StreamDecoder.legacyLenient();
    private IdsServiceMapState serviceMap =
            new IdsServiceMapState(IdsServiceMapState.APPLE_FIRST_STREAM_ID);
    private final NanoRegistryReachabilityProbe reachabilityProbe = new NanoRegistryReachabilityProbe();
    private final PairedSyncCapabilityState pairedSyncCapability = new PairedSyncCapabilityState();
    private final PairedSyncPeerProgress peerSyncProgress = new PairedSyncPeerProgress();

    private final List<DataLane> dataLanes = new ArrayList<>();
    private final Map<String, DataLane> lanesByLocalGuid = new HashMap<>();
    private final Map<String, DataLane> lanesByKey = new HashMap<>();
    private final Map<Integer, String> observedPeerStreamTopics = new HashMap<>();
    private record OutboundOperationalMeta(
            String topic, String kind, String protClass, String corr, String messageUuid) {
    }

    private static final class PendingOtrTx implements AutoCloseable {
        final DataLane lane;
        final int protectionClass;
        final int priorityCode;
        final int streamId;
        final long sequence;
        final byte[] payload;

        PendingOtrTx(
                DataLane lane,
                int protectionClass,
                int priorityCode,
                int streamId,
                long sequence,
                byte[] payload) {
            this.lane = lane;
            this.protectionClass = protectionClass;
            this.priorityCode = priorityCode;
            this.streamId = streamId;
            this.sequence = sequence;
            this.payload = payload.clone();
        }

        @Override
        public void close() {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static final class OtrSessionEntry implements AutoCloseable {
        final String token;
        final int protectionClass;
        final int priority;
        final IdsSecOtrSession session;
        final ArrayDeque<PendingOtrTx> pendingOutbound = new ArrayDeque<>();
        long negotiationCount;
        long lastInitiatedAtMs = Long.MIN_VALUE;
        long lastNegotiationRxAtMs = Long.MIN_VALUE;

        OtrSessionEntry(String token, int protectionClass, int priority, IdsSecOtrSession session) {
            this.token = token;
            this.protectionClass = protectionClass;
            this.priority = priority;
            this.session = session;
        }

        @Override
        public void close() {
            while (!pendingOutbound.isEmpty()) {
                PendingOtrTx pending = pendingOutbound.pollFirst();
                if (pending != null) {
                    pending.close();
                }
            }
            session.close();
        }
    }

    private final Map<String, OtrSessionEntry> otrSessionsByToken = new LinkedHashMap<>();
    private final Map<Integer, String> observedOtrTokenSuffixByPriority = new HashMap<>();
    private int otrNegotiationsRx;
    private int otrNegotiationsTx;
    private int otrEncryptedFramesRx;
    private int otrEncryptedFramesTx;
    private int otrDecryptFailures;

    private final ArrayDeque<InboundAppMessage> inboundAppMessages = new ArrayDeque<>();
    private final ArrayDeque<InboundAppAck> inboundAppAcks = new ArrayDeque<>();
    private final ArrayDeque<InboundTransportAck> inboundTransportAcks = new ArrayDeque<>();
    private final Map<String, String> outboundOperationalTopicByUuid = new LinkedHashMap<>();
    private final Map<Long, OutboundOperationalMeta> outboundOperationalBySeq = new LinkedHashMap<>();

    private int nextLocalDataPort = FIRST_LOCAL_DATA_PORT;
    private long nextSocketPairSequence = 1L;
    private long nextFragmentedMessageId = 1L;

    private boolean controlTcpEstablished;
    private boolean localControlSynSent;
    private int controlSynAttempts;
    private long controlRetryNotBeforeMs;
    private long controlEstablishedAtMs;
    private long lastControlRetransmitMs;
    private long lastKeepAliveAtMs;
    private int staleControlRstsSent;
    private int staleDataRstsSent;
    private long controlStreamRxBytes;
    private int controlMessagesRx;
    private int encryptControlChannelRxFlags = -1;
    private boolean controlHelloStallDiagnosticLogged;
    private boolean controlChannelEncrypted;
    private boolean controlChannelEncryptedRxObserved;
    private boolean controlChannelPeerEncryptingMissingPeerKey;
    private boolean controlChannelMissingKeyDiagnosticLogged;
    private int encryptedControlMessagesRx;
    private int encryptedControlMessagesTx;
    private int encryptedControlDecryptFailures;

    private IdsControlChannelCodec.HelloMessage peerHello;
    private boolean localHelloSent;
    private boolean localHelloMatchedPeer;
    private long helloCompletedAtMs;
    private boolean proactiveChannelsRequested;

    // Stage 2 NanoRegistry pacing & observation
    private boolean classDReady;
    private boolean classCReady;
    private long classCReadyAtMs = -1L;
    private boolean compatibilityCheckSent;
    private long compatibilityCheckSequence = -1L;
    private boolean compatibilityCheckAcknowledged;
    private boolean compatibilityConfigureSent;
    private long compatibilityConfigureSequence = -1L;
    private boolean compatibilityConfigureAcknowledged;
    private long compatibilityConfigureSentAtMs = -1L;
    private boolean phoneSnapshotSent;
    private long phoneSnapshotSequence = -1L;
    private boolean phoneSnapshotAcknowledged;
    private long phoneSnapshotSentAtMs = -1L;
    private boolean phonePropertyRequestSent;
    private boolean watchPropertiesReceived;
    private String observedWatchProductType;
    private String observedWatchBuildVersion;
    private List<String> observedWatchLanguages;
    private String observedWatchLocale;
    private boolean watchIsSetupObserved;

    // Stage 3 IDS device info exchange (com.apple.private.alloy.idscredentials)
    private boolean deviceInfoRequestSent;
    private String deviceInfoRequestId;
    private boolean peerDeviceInfoReceived;
    private boolean localDeviceInfoSent;
    private long lastTimeSyncStateReplyMs = Long.MIN_VALUE;

    // Stage 3 Post-commit & PBBridge / Albert activation / PairedSync
    private final long stage3Generation = 1L;
    private boolean stage3Started;
    private long pairingModeNormalSequence = -1L;
    private boolean pairingModeNormalAcknowledged;
    private long pairingModeNormalSentAtMs = -1L;
    private boolean stage3InitialMessagesSent;
    private boolean computedTimeZoneSent;
    private boolean languageAndLocaleSent;
    private long languageAndLocaleSentAtMs = -1L;
    private boolean languageAndLocaleComplete;
    private boolean activationPermitSent;
    private long lastActivationPermitSentAtMs = -1L;
    private int activationPermitRetries;
    private boolean watchBeganActivatingObserved;
    private boolean activationProxySeen;
    private boolean activationSessionLegDelivered;
    private long activationSessionDataSequence = -1L;
    private long activationFinalDataSequence = -1L;
    private int activationAttemptCounter;
    private int activeActivationAttempt;
    private ActivationLeg activeActivationLeg;
    private String activeActivationReplyToUuid;
    private DataLane activeActivationLane;
    private boolean activationProxyInFlight;
    private PendingActivationRequest pendingActivationRequest;
    private long gizmoFinishedWithoutProxyAtMs = -1L;
    private boolean activationConfirmed;
    private boolean pbBridgeNormalSent;
    private long pbBridgeNormalSequence = -1L;
    private boolean pbBridgeNormalAcknowledged;
    private long pbBridgeNormalSentAtMs = -1L;
    private boolean prepareInitialSyncSent;
    private long prepareInitialSyncSentAtMs = -1L;
    private String prepareInitialSyncUuid;
    private boolean initialSyncPrepared;
    private long pushBuddyFinishedSequence = -1L;
    private long updateSyncProgressSequence = -1L;
    private boolean pairedSyncStartedSent;
    private long pairedSyncStartedSentAtMs = -1L;
    private long pairedSyncStartedSequence = -1L;
    private String pairedSyncStartedUuid;
    private String pairedSyncStartedTopic;
    private boolean pairedSyncStartedAcknowledged;
    private boolean pairedSyncCompletionSent;
    private long pairedSyncCompletionSequence = -1L;
    private String pairedSyncCompletionUuid;
    private String pairedSyncCompletionTopic;
    private long nanoPrefSyncCompletionSequence = -1L;
    private String nanoPrefSyncCompletionUuid;
    private boolean pairedSyncCompletionAppAcked;
    private boolean nanoPrefSyncCompletionAppAcked;
    private boolean peerPairedSyncComplete;

    private int utunTcpFramesRx;
    private int utunUdpFramesRx;
    private int lmCommandFramesRx;
    private int compressedFramesRx;
    private int encryptedLinkFramesRx;
    private int bareHelloFramesRx;
    private int unknownFramesRx;
    private int otrFramesRx;
    private int unknownSocketPairFramesRx;

    private boolean closed;

    private IdsUtunSession(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync,
            String expectedPeerBuildVersion,
            int strategyWireId,
            IdsControlChannelCrypto controlChannelCrypto,
            byte[] peerClassDPublicKey,
            byte[] peerClassCPublicKey,
            byte[] peerClassAPublicKey,
            boolean expectEncryptedControlChannel,
            long nowMs) {
        this.random = random == null ? new SecureRandom() : random;
        this.localInstanceId = UUID.randomUUID();
        this.localIdsDeviceUuid = localIdsDeviceUuid == null ? UUID.randomUUID() : localIdsDeviceUuid;
        this.localBluetoothAddressLe6 =
                localBluetoothAddressLe6 == null ? null : localBluetoothAddressLe6.clone();
        this.localIdsPublicBundle =
                localIdsPublicBundle == null ? null : localIdsPublicBundle.clone();
        this.reconnectMode = reconnectMode;
        this.commitAuthorized = commitAuthorized;
        this.resumePostActivationSync = reconnectMode && resumePostActivationSync;
        this.expectedPeerBuildVersion =
                expectedPeerBuildVersion != null && !expectedPeerBuildVersion.isBlank()
                        ? expectedPeerBuildVersion.trim()
                        : null;
        this.strategyWireId = strategyWireId;
        this.controlChannelCrypto = controlChannelCrypto;
        this.expectEncryptedControlChannel = reconnectMode && expectEncryptedControlChannel;
        if (peerClassDPublicKey != null && peerClassDPublicKey.length > 0) {
            IdsMessageProtectionIdentity.validatePublic(peerClassDPublicKey);
            this.peerClassDPublicKey = peerClassDPublicKey.clone();
        }
        if (peerClassCPublicKey != null && peerClassCPublicKey.length > 0) {
            IdsMessageProtectionIdentity.validatePublic(peerClassCPublicKey);
            this.peerClassCPublicKey = peerClassCPublicKey.clone();
        }
        if (peerClassAPublicKey != null && peerClassAPublicKey.length > 0) {
            IdsMessageProtectionIdentity.validatePublic(peerClassAPublicKey);
            this.peerClassAPublicKey = peerClassAPublicKey.clone();
        }
        this.createdAtMs = nowMs;
        this.lastKeepAliveAtMs = nowMs;
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            boolean reconnectMode,
            long nowMs) {
        return new IdsUtunSession(
                random, localIdsDeviceUuid, localBluetoothAddressLe6, null, reconnectMode, false, false, null, 0,
                null, null, null, null, false, nowMs);
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            long nowMs) {
        return new IdsUtunSession(
                random,
                localIdsDeviceUuid,
                localBluetoothAddressLe6,
                localIdsPublicBundle,
                reconnectMode,
                commitAuthorized,
                false,
                null,
                0,
                null,
                null,
                null,
                null,
                false,
                nowMs);
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync,
            long nowMs) {
        return new IdsUtunSession(
                random,
                localIdsDeviceUuid,
                localBluetoothAddressLe6,
                localIdsPublicBundle,
                reconnectMode,
                commitAuthorized,
                resumePostActivationSync,
                null,
                0,
                null,
                null,
                null,
                null,
                false,
                nowMs);
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync,
            String expectedPeerBuildVersion,
            int strategyWireId,
            long nowMs) {
        return new IdsUtunSession(
                random,
                localIdsDeviceUuid,
                localBluetoothAddressLe6,
                localIdsPublicBundle,
                reconnectMode,
                commitAuthorized,
                resumePostActivationSync,
                expectedPeerBuildVersion,
                strategyWireId,
                null,
                null,
                null,
                null,
                false,
                nowMs);
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync,
            String expectedPeerBuildVersion,
            int strategyWireId,
            IdsControlChannelCrypto controlChannelCrypto,
            byte[] peerClassDPublicKey,
            boolean expectEncryptedControlChannel,
            long nowMs) {
        return new IdsUtunSession(
                random,
                localIdsDeviceUuid,
                localBluetoothAddressLe6,
                localIdsPublicBundle,
                reconnectMode,
                commitAuthorized,
                resumePostActivationSync,
                expectedPeerBuildVersion,
                strategyWireId,
                controlChannelCrypto,
                peerClassDPublicKey,
                null,
                null,
                expectEncryptedControlChannel,
                nowMs);
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            byte[] localIdsPublicBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync,
            String expectedPeerBuildVersion,
            int strategyWireId,
            IdsControlChannelCrypto controlChannelCrypto,
            byte[] peerClassDPublicKey,
            byte[] peerClassCPublicKey,
            byte[] peerClassAPublicKey,
            boolean expectEncryptedControlChannel,
            long nowMs) {
        return new IdsUtunSession(
                random,
                localIdsDeviceUuid,
                localBluetoothAddressLe6,
                localIdsPublicBundle,
                reconnectMode,
                commitAuthorized,
                resumePostActivationSync,
                expectedPeerBuildVersion,
                strategyWireId,
                controlChannelCrypto,
                peerClassDPublicKey,
                peerClassCPublicKey,
                peerClassAPublicKey,
                expectEncryptedControlChannel,
                nowMs);
    }

    public synchronized StepResult acceptIdsBtLinkPayload(byte[] idsBtLinkPayload, long nowMs) {
        requireOpen();
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (idsBtLinkPayload == null || idsBtLinkPayload.length == 0) {
            return new StepResult(outbound, events);
        }
        try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(idsBtLinkPayload)) {
            switch (pkt.kind) {
                case LM_COMMAND -> {
                    lmCommandFramesRx++;
                    events.add(new Event(
                            EventKind.LM_COMMAND_IGNORED,
                            String.format(
                                    Locale.US,
                                    "LMCommand header=0x%02X bodyBytes=%d",
                                    pkt.headerByte,
                                    pkt.bodyLength())));
                }
                case ENCRYPTED_LINK -> {
                    encryptedLinkFramesRx++;
                    events.add(new Event(
                            EventKind.ENCRYPTED_LINK_OBSERVED,
                            String.format(
                                    Locale.US,
                                    "EncryptedLink header=0x%02X bodyBytes=%d",
                                    pkt.headerByte,
                                    pkt.bodyLength())));
                }
                case COMPRESSED -> {
                    compressedFramesRx++;
                    events.add(new Event(
                            EventKind.COMPRESSED_PACKET_OBSERVED,
                            String.format(
                                    Locale.US,
                                    "CompressedUTun header=0x%02X bodyBytes=%d",
                                    pkt.headerByte,
                                    pkt.bodyLength())));
                }
                case UDP -> {
                    utunUdpFramesRx++;
                    events.add(new Event(
                            EventKind.UDP_PACKET_OBSERVED,
                            String.format(
                                    Locale.US,
                                    "UDP %d->%d bytes=%d checksumOk=%s",
                                    pkt.sourcePort,
                                    pkt.destinationPort,
                                    pkt.bodyLength(),
                                    pkt.checksumValid)));
                }
                case TCP -> {
                    utunTcpFramesRx++;
                    byte[] ipv6 = pkt.syntheticIpv6Packet();
                    try {
                        handleInboundTcp(
                                pkt.sourcePort,
                                pkt.destinationPort,
                                pkt.tcpFlags,
                                pkt.checksumValid,
                                ipv6,
                                nowMs,
                                outbound,
                                events);
                    } finally {
                        Arrays.fill(ipv6, (byte) 0);
                    }
                }
                case UNKNOWN -> {
                    IdsControlChannelCodec.HelloMessage bareHello = tryDecodeBareHello(idsBtLinkPayload);
                    if (bareHello != null) {
                        bareHelloFramesRx++;
                        recordPeerHello(bareHello, true, nowMs, outbound, events);
                    } else {
                        unknownFramesRx++;
                        events.add(new Event(
                                EventKind.UNKNOWN_FRAME_OBSERVED,
                                String.format(
                                        Locale.US,
                                        "UnknownFrame b0=0x%02X bytes=%d",
                                        pkt.headerByte,
                                        idsBtLinkPayload.length)));
                    }
                }
            }
        } catch (RuntimeException failure) {
            for (byte[] p : outbound) {
                Arrays.fill(p, (byte) 0);
            }
            throw failure;
        }
        coalesceRedundantPureTcpAcks(outbound);
        return new StepResult(outbound, events);
    }

    public synchronized StepResult pollTimers(long nowMs) {
        requireOpen();
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();

        // 1. Active TCP open on control port 1024 if Watch did not send SYN first.
        if (controlStream == null
                && bareHelloFramesRx == 0
                && controlSynAttempts < MAX_CONTROL_SYN_RETRIES
                && nowMs >= controlRetryNotBeforeMs
                && (nowMs - createdAtMs) >= CONTROL_ACTIVE_SYN_DELAY_MS) {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            controlStream = Ipv6TcpStream.active(
                    zero,
                    zero,
                    IdsUtunPacketCodec.CONTROL_PORT,
                    IdsUtunPacketCodec.CONTROL_PORT,
                    nextIsn());
            byte[] synIpv6 = controlStream.startActiveOpen();
            try {
                outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(synIpv6));
            } finally {
                Arrays.fill(synIpv6, (byte) 0);
            }
            localControlSynSent = true;
            controlSynAttempts++;
            lastControlRetransmitMs = nowMs;
            events.add(new Event(
                    EventKind.CONTROL_TCP_SYN_SENT,
                    String.format(Locale.US, "TCP SYN 1024->1024 attempt=%d", controlSynAttempts)));
        }

        // 2. Retransmit outstanding control TCP segments every 1000ms.
        if (controlStream != null
                && controlStream.state() != Ipv6TcpStream.State.RESET
                && controlStream.state() != Ipv6TcpStream.State.CLOSED
                && (nowMs - lastControlRetransmitMs) >= TCP_RETRANSMIT_INTERVAL_MS) {
            List<byte[]> retransmits = controlStream.retransmitOutstanding();
            if (!retransmits.isEmpty()) {
                addEncodedTcpPackets(retransmits, outbound);
                lastControlRetransmitMs = nowMs;
            }
        }

        // 3. Proactive local Hello if TCP 1024 established and Watch waits for Phone to speak first.
        if (controlTcpEstablished
                && !localHelloSent
                && !controlChannelPeerEncryptingMissingPeerKey
                && (nowMs - controlEstablishedAtMs) >= PROACTIVE_HELLO_DELAY_MS) {
            if (expectEncryptedControlChannel
                    && !controlChannelEncrypted
                    && controlChannelCrypto != null
                    && peerClassDPublicKey != null) {
                controlChannelEncrypted = true;
            }
            sendLocalHello(peerHello, nowMs, outbound, events);
        }

        // 3b. Emit one-time stall telemetry if control TCP 1024 is up for >3s with no Watch Hello.
        if (controlTcpEstablished
                && peerHello == null
                && !controlHelloStallDiagnosticLogged
                && (nowMs - controlEstablishedAtMs) >= CONTROL_HELLO_STALL_DIAG_MS) {
            controlHelloStallDiagnosticLogged = true;
            int buffered = 0;
            try {
                buffered = controlDecoder.bufferedLength();
            } catch (RuntimeException ignored) {
                buffered = -1;
            }
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "Control TCP 1024 established %dms with no Watch Hello: ctrlRxBytes=%d ctrlBuffered=%d ctrlMsgs=%d ctrlEnc=%s encRx=%d encTx=%d encFail=%d hasPeerKey=%s encryptCtrlFlags=%s staleCtrlRst=%d staleDataRst=%d utunTcpRx=%d",
                            nowMs - controlEstablishedAtMs,
                            controlStreamRxBytes,
                            buffered,
                            controlMessagesRx,
                            controlChannelEncrypted,
                            encryptedControlMessagesRx,
                            encryptedControlMessagesTx,
                            encryptedControlDecryptFailures,
                            peerClassDPublicKey != null,
                            encryptControlChannelRxFlags >= 0
                                    ? String.format(Locale.US, "0x%02X", encryptControlChannelRxFlags)
                                    : "none",
                            staleControlRstsSent,
                            staleDataRstsSent,
                            utunTcpFramesRx)));
        }

        // 4. Proactively request default NanoRegistry Class-D & Class-C channels if Watch hasn't opened any.
        if (controlTcpEstablished
                && peerHello != null
                && localHelloSent
                && !controlChannelPeerEncryptingMissingPeerKey
                && !proactiveChannelsRequested
                && dataLanes.isEmpty()
                && (nowMs - helloCompletedAtMs) >= PROACTIVE_SETUP_CHANNELS_DELAY_MS) {
            proactiveChannelsRequested = true;
            sendProactiveSetupChannel(
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_D),
                    nowMs,
                    outbound,
                    events);
            sendProactiveSetupChannel(
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C),
                    nowMs,
                    outbound,
                    events);
        }

        // 5. Data lanes: active SYN fallback if Watch didn't initiate SYN after SetupChannel, plus capped retransmits.
        for (DataLane lane : dataLanes) {
            if (lane.protocol != IdsControlChannelCodec.PROTOCOL_TCP) {
                continue;
            }
            if (lane.tcp == null
                    && lane.setupCompleted
                    && lane.remotePort > 0
                    && (nowMs - lane.setupRepliedAtMs) >= DATA_ACTIVE_SYN_DELAY_MS) {
                openDataLaneActiveTcp(lane, nowMs, outbound, events);
            } else if (lane.tcp != null
                    && lane.tcp.state() != Ipv6TcpStream.State.RESET
                    && lane.tcp.state() != Ipv6TcpStream.State.CLOSED
                    && (nowMs - lane.lastRetransmitMs) >= TCP_RETRANSMIT_INTERVAL_MS) {
                boolean handshakePending = lane.tcp.state() == Ipv6TcpStream.State.SYN_SENT
                        || lane.tcp.state() == Ipv6TcpStream.State.SYN_RECEIVED;
                if (!handshakePending || lane.synRetransmits < MAX_DATA_SYN_RETRANSMITS) {
                    List<byte[]> retransmits = lane.tcp.retransmitOutstanding();
                    if (!retransmits.isEmpty()) {
                        addEncodedTcpPackets(retransmits, outbound);
                        lane.lastRetransmitMs = nowMs;
                        if (handshakePending) {
                            lane.synRetransmits++;
                        }
                    }
                }
            }
        }

        // 6. Stage 2 paced NanoRegistry snapshot/property-request fallback timers.
        maybeAdvanceStage2Pacing(nowMs, outbound, events);

        // 7. Stage 3 post-commit, activation permit retry, and initial-sync progression timers.
        maybeAdvanceStage3(nowMs, outbound, events);

        // 8. Periodic IDSSocketPair KeepAlive on established data lanes.
        if ((nowMs - lastKeepAliveAtMs) >= KEEP_ALIVE_INTERVAL_MS) {
            boolean sentAny = false;
            for (DataLane lane : dataLanes) {
                if (lane.tcp != null
                        && lane.tcpEstablished
                        && lane.handshakeReceived
                        && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED) {
                    byte[] keepAlive = IdsSocketPairCodec.encodeKeepAlive();
                    try {
                        addEncodedTcpPackets(lane.tcp.send(keepAlive), outbound);
                        sentAny = true;
                    } finally {
                        Arrays.fill(keepAlive, (byte) 0);
                    }
                }
            }
            if (sentAny) {
                lastKeepAliveAtMs = nowMs;
            }
        }

        // 9. Retry pending SecOTR negotiation if queued operational frames are still awaiting AKE.
        if (controlStream != null && controlTcpEstablished && !otrSessionsByToken.isEmpty()) {
            for (OtrSessionEntry entry : new ArrayList<>(otrSessionsByToken.values())) {
                if (!entry.session.isReady()
                        && !entry.pendingOutbound.isEmpty()
                        && (entry.lastInitiatedAtMs == Long.MIN_VALUE
                                || (nowMs - entry.lastInitiatedAtMs) >= OTR_RENEGOTIATION_COOLDOWN_MS)
                        && (entry.lastNegotiationRxAtMs == Long.MIN_VALUE
                                || (nowMs - entry.lastNegotiationRxAtMs) >= OTR_RENEGOTIATION_COOLDOWN_MS)) {
                    initiateOtrNegotiationIfAllowed(
                            entry.token, entry.protectionClass, entry.priority, false, nowMs, outbound, events);
                }
            }
        }

        return new StepResult(outbound, events);
    }

    /** Returns and clears the next Watch ProxyActivation request awaiting Albert HTTPS execution. */
    public synchronized PendingActivationRequest pollPendingActivationRequest() {
        if (closed || pendingActivationRequest == null) {
            return null;
        }
        PendingActivationRequest req = pendingActivationRequest;
        pendingActivationRequest = null;
        return req;
    }

    /** Returns and removes the next buffered inbound operational Alloy application message, or {@code null}. */
    public synchronized InboundAppMessage pollInboundAppMessage() {
        if (closed) {
            return null;
        }
        return inboundAppMessages.pollFirst();
    }

    /** Returns and removes the next buffered inbound operational Alloy {@code AppAck}, or {@code null}. */
    public synchronized InboundAppAck pollInboundAppAck() {
        if (closed) {
            return null;
        }
        return inboundAppAcks.pollFirst();
    }

    /** Returns and removes the next buffered inbound IDS SocketPair transport ACK for an operational message, or {@code null}. */
    public synchronized InboundTransportAck pollInboundTransportAck() {
        if (closed) {
            return null;
        }
        return inboundTransportAcks.pollFirst();
    }

    /**
     * Sends an operational Alloy {@code DataMessage} (e.g. {@code com.apple.private.alloy.otaupdate}
     * or {@code com.apple.private.alloy.health.sync.classc}) on the matching ready Class-C/Class-D lane.
     */
    public synchronized StepResult sendApplicationData(
            String topic,
            byte[] payload,
            String customMessageUuid,
            boolean expectsPeerResponse,
            long nowMs) {
        requireOpen();
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (topic == null || topic.isBlank() || payload == null) {
            return new StepResult(outbound, events);
        }
        DataLane lane = selectLaneForTopic(topic, findReadyClassCLane(), findReadyClassDLane());
        if (lane == null || lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_TX,
                    String.format(
                            Locale.US,
                            "topic=%s kind=data dropped=noReadyLane bytes=%d",
                            topic,
                            payload.length)));
            return new StepResult(outbound, events);
        }
        int extraFlags = expectsPeerResponse
                ? (IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE | IdsSocketPairCodec.FLAG_WANTS_APP_ACK)
                : IdsSocketPairCodec.FLAG_WANTS_APP_ACK;
        String msgUuid = (customMessageUuid != null && !customMessageUuid.isBlank())
                ? customMessageUuid
                : UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        long seqBefore = nextSocketPairSequence;
        String protClass = protectionClassName(protectionClassForTopic(topic));
        String corr = correlationPrefix(msgUuid);
        recordOutboundOperational(seqBefore, msgUuid, topic, "data", protClass, corr);
        boolean otrQueued = sendAlloyDataWithUuid(
                lane, topic, payload, extraFlags, msgUuid, true, nowMs, outbound, events);
        events.add(new Event(
                EventKind.ALLOY_MESSAGE_TX,
                String.format(
                        Locale.US,
                        "topic=%s kind=data lane=%s protClass=%s seq=%d corr=%s flags=0x%02X bytes=%d utunPkts=%d otr=%s%s",
                        topic,
                        lane.name,
                        protClass,
                        seqBefore,
                        corr,
                        extraFlags,
                        payload.length,
                        outbound.size(),
                        lane.peerUsesPlaintextOtrEnvelope,
                        otrQueued ? " otrQueued=true" : "")));
        return new StepResult(outbound, events);
    }

    /**
     * Sends an operational Alloy {@code ProtobufMessage} (e.g. {@code com.apple.private.alloy.findmylocaldevice},
     * {@code com.apple.private.alloy.systemsettings}, {@code com.apple.private.alloy.preferencessync}, or
     * {@code com.apple.private.alloy.nsurlsessionproxy}) on the matching ready Class-C/Class-D lane.
     */
    public synchronized StepResult sendApplicationProtobuf(
            String topic,
            int protobufType,
            boolean response,
            byte[] payload,
            String customMessageUuid,
            boolean expectsPeerResponse,
            long nowMs) {
        return sendApplicationProtobuf(
                topic,
                protobufType,
                response,
                payload,
                customMessageUuid,
                null,
                true,
                expectsPeerResponse,
                null,
                null,
                nowMs);
    }

    /**
     * Full-featured overload for operational Alloy {@code ProtobufMessage} sends supporting explicit
     * response correlation, optional {@code AppAck}, preferred UTun data lane, and explicit SecOTR
     * protection class override ({@code 0=C}, {@code 1=A}, {@code 2=D}).
     */
    public synchronized StepResult sendApplicationProtobuf(
            String topic,
            int protobufType,
            boolean isResponse,
            byte[] payload,
            String messageUuid,
            String peerResponseIdentifier,
            boolean wantsAppAck,
            boolean expectsPeerResponse,
            String preferredLaneName,
            Integer preferredProtectionClass,
            long nowMs) {
        return sendApplicationProtobuf(
                topic,
                protobufType,
                isResponse,
                payload,
                messageUuid,
                peerResponseIdentifier,
                wantsAppAck,
                expectsPeerResponse,
                preferredLaneName,
                preferredProtectionClass,
                -1,
                nowMs);
    }

    /**
     * Full-featured overload for operational Alloy {@code ProtobufMessage} sends supporting explicit
     * response correlation, optional {@code AppAck}, preferred UTun data lane, explicit SecOTR
     * protection class override ({@code 0=C}, {@code 1=A}, {@code 2=D}), and explicit IDS priority
     * ({@code 100=Sync}, {@code 200=Default}, {@code 300=Urgent}, or {@code -1} for lane default).
     */
    public synchronized StepResult sendApplicationProtobuf(
            String topic,
            int protobufType,
            boolean isResponse,
            byte[] payload,
            String messageUuid,
            String peerResponseIdentifier,
            boolean wantsAppAck,
            boolean expectsPeerResponse,
            String preferredLaneName,
            Integer preferredProtectionClass,
            int preferredPriority,
            long nowMs) {
        requireOpen();
        if (preferredProtectionClass != null && !isValidProtectionClass(preferredProtectionClass)) {
            throw new IllegalArgumentException(
                    "Invalid IDS protection class: " + preferredProtectionClass);
        }
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (topic == null || topic.isBlank() || payload == null) {
            return new StepResult(outbound, events);
        }
        int effectiveProtClass = preferredProtectionClass != null
                ? preferredProtectionClass
                : protectionClassForTopic(topic);
        DataLane lane = selectLaneForOperationalSend(
                topic, preferredLaneName, effectiveProtClass, preferredPriority);
        if (lane == null || lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_TX,
                    String.format(
                            Locale.US,
                            "topic=%s kind=protobuf pbType=%d dropped=noReadyLane bytes=%d",
                            topic,
                            protobufType,
                            payload.length)));
            return new StepResult(outbound, events);
        }
        int flags = 0;
        if (expectsPeerResponse) {
            flags |= IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE;
        }
        if (wantsAppAck) {
            flags |= IdsSocketPairCodec.FLAG_WANTS_APP_ACK;
        }
        long seq = nextSocketPairSequence++;
        String msgUuid = (messageUuid != null && !messageUuid.isBlank())
                ? messageUuid
                : UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        String normalizedPeerRespId = (peerResponseIdentifier != null && !peerResponseIdentifier.isBlank())
                ? peerResponseIdentifier
                : null;
        String protClass = protectionClassName(effectiveProtClass);
        String corr = correlationPrefix(msgUuid);
        int selectedLanePriority = lanePriority(lane);
        int priorityCode = selectedLanePriority > 0
                ? lane.otrPriorityCode()
                : priorityCodeFromPriority(preferredPriority, lane.otrPriorityCode());
        recordOutboundOperational(seq, msgUuid, topic, "protobuf(" + protobufType + ")", protClass, corr);
        boolean otrQueued = sendAlloyProtobufOperational(
                lane,
                topic,
                effectiveProtClass,
                priorityCode,
                seq,
                flags,
                normalizedPeerRespId,
                msgUuid,
                protobufType,
                isResponse,
                payload,
                nowMs,
                outbound,
                events);
        boolean lanePriorityMismatch = selectedLanePriority > 0
                && preferredPriority > 0
                && selectedLanePriority != preferredPriority;
        events.add(new Event(
                EventKind.ALLOY_MESSAGE_TX,
                String.format(
                        Locale.US,
                        "topic=%s kind=protobuf pbType=%d lane=%s protClass=%s prio=%d seq=%d corr=%s flags=0x%02X resp=%s bytes=%d utunPkts=%d otr=%s%s%s",
                        topic,
                        protobufType,
                        lane.name,
                        protClass,
                        priorityCode * 100,
                        seq,
                        corr,
                        flags,
                        isResponse,
                        payload.length,
                        outbound.size(),
                        lane.peerUsesPlaintextOtrEnvelope,
                        otrQueued ? " otrQueued=true" : "",
                        lanePriorityMismatch ? " laneFallback=true reqPrio=" + preferredPriority : "")));
        return new StepResult(outbound, events);
    }

    /**
     * Returns {@code true} when any established ready data lane has {@code >= 32 KiB} of unacknowledged
     * TCP send bytes or any pending SecOTR negotiation queue has reached {@code >= 32} queued frames.
     */
    public synchronized boolean hasOutboundBackpressure() {
        if (closed) {
            return false;
        }
        for (DataLane lane : dataLanes) {
            if (lane.tcpEstablished
                    && lane.handshakeReceived
                    && lane.tcp != null
                    && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED
                    && lane.tcp.unacknowledgedSendBytes() >= OUTBOUND_TCP_BACKPRESSURE_BYTES) {
                return true;
            }
        }
        for (OtrSessionEntry entry : otrSessionsByToken.values()) {
            if (entry.pendingOutbound.size() >= PENDING_OTR_BACKPRESSURE_FRAMES) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} when {@code preferredLaneName} (or any ready lane if not specified/not found)
     * is currently under TCP send-window or pending-OTR backpressure.
     */
    public synchronized boolean hasOutboundBackpressure(String preferredLaneName) {
        if (closed) {
            return false;
        }
        if (preferredLaneName == null || preferredLaneName.isBlank()) {
            return hasOutboundBackpressure();
        }
        DataLane lane = findReadyLaneByName(preferredLaneName);
        if (lane == null) {
            return hasOutboundBackpressure();
        }
        if (lane.tcp.unacknowledgedSendBytes() >= OUTBOUND_TCP_BACKPRESSURE_BYTES) {
            return true;
        }
        int lanePrio = lane.otrPriorityCode() * 100;
        int pendingForLane = 0;
        for (OtrSessionEntry entry : otrSessionsByToken.values()) {
            if (entry.priority == lanePrio
                    && entry.pendingOutbound.size() >= PENDING_OTR_BACKPRESSURE_FRAMES) {
                return true;
            }
            for (PendingOtrTx pending : entry.pendingOutbound) {
                if (pending.lane == lane) {
                    pendingForLane++;
                    if (pendingForLane >= PENDING_OTR_BACKPRESSURE_FRAMES) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Returns the highest unacknowledged TCP send byte count across all established ready data lanes. */
    public synchronized int maxUnacknowledgedSendBytes() {
        if (closed) {
            return 0;
        }
        long maxBytes = 0L;
        for (DataLane lane : dataLanes) {
            if (lane.tcpEstablished
                    && lane.handshakeReceived
                    && lane.tcp != null
                    && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED) {
                long unacked = lane.tcp.unacknowledgedSendBytes();
                if (unacked > maxBytes) {
                    maxBytes = unacked;
                }
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, maxBytes);
    }

    /** Delivers an Albert HTTPS response back to the Watch as PBBridge type 2 ActivationData. */
    public synchronized StepResult deliverActivationProxyResponse(
            int attempt,
            ActivationLeg leg,
            byte[] responseBody,
            byte[] archivedResponseHeaders,
            long nowMs) {
        requireOpen();
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (!activationProxyInFlight || attempt != activeActivationAttempt) {
            events.add(new Event(
                    EventKind.STAGE3_PBBRIDGE_TX,
                    "Skipped stale ActivationData reply attempt=" + attempt));
            return new StepResult(outbound, events);
        }
        activationProxyInFlight = false;
        DataLane lane = (activeActivationLane != null
                && activeActivationLane.tcp != null
                && activeActivationLane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED)
                ? activeActivationLane
                : findReadyClassCLane();
        String replyTo = activeActivationReplyToUuid;
        activeActivationReplyToUuid = null;
        activeActivationLane = null;
        if (lane == null) {
            events.add(new Event(
                    EventKind.STAGE3_PBBRIDGE_TX,
                    "ActivationData dropped: no ready Class-C/Urgent lane"));
            return new StepResult(outbound, events);
        }
        PbBridgeCodec.ActivationData msg = new PbBridgeCodec.ActivationData(responseBody, archivedResponseHeaders);
        try {
            byte[] payload = PbBridgeCodec.encode(msg);
            long seq = nextSocketPairSequence++;
            int fragments;
            try {
                fragments = sendAlloyProtobuf(
                        lane,
                        PbBridgeCodec.SERVICE,
                        seq,
                        0,
                        replyTo,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        msg.protobufType(),
                        false,
                        payload,
                        outbound);
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
            if (leg == ActivationLeg.SESSION) {
                activationSessionLegDelivered = true;
                activationSessionDataSequence = seq;
            } else {
                activationFinalDataSequence = seq;
            }
            events.add(new Event(
                    EventKind.STAGE3_PBBRIDGE_TX,
                    String.format(
                            Locale.US,
                            "ActivationData leg=%s attempt=%d seq=%d bodyBytes=%d headerBytes=%d correlated=%s otr=%s fragments=%d",
                            leg,
                            attempt,
                            seq,
                            responseBody.length,
                            archivedResponseHeaders.length,
                            replyTo != null,
                            lane.peerUsesPlaintextOtrEnvelope,
                            fragments)));
        } finally {
            msg.destroy();
        }
        return new StepResult(outbound, events);
    }

    /** Clears an in-flight Albert proxy job after failure or owner cancellation so the Watch can retry. */
    public synchronized StepResult onActivationProxyFailed(
            int attempt,
            ActivationLeg leg,
            String reason,
            long nowMs) {
        requireOpen();
        List<byte[]> outbound = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (attempt == activeActivationAttempt) {
            activationProxyInFlight = false;
            activeActivationReplyToUuid = null;
            activeActivationLane = null;
        }
        events.add(new Event(
                EventKind.STAGE3_PBBRIDGE_RX,
                String.format(
                        Locale.US,
                        "ActivationProxy failed leg=%s attempt=%d reason=%s",
                        leg,
                        attempt,
                        reason == null ? "unknown" : reason)));
        return new StepResult(outbound, events);
    }

    public synchronized boolean sawUtunFraming() {
        return utunTcpFramesRx > 0
                || utunUdpFramesRx > 0
                || lmCommandFramesRx > 0
                || compressedFramesRx > 0
                || encryptedLinkFramesRx > 0;
    }

    public synchronized boolean bareLegacyHelloOnly() {
        return bareHelloFramesRx > 0 && !sawUtunFraming();
    }

    public synchronized boolean controlTcpEstablished() {
        return controlTcpEstablished;
    }

    public synchronized IdsControlChannelCodec.HelloMessage peerHello() {
        return peerHello;
    }

    public synchronized boolean localHelloSent() {
        return localHelloSent;
    }

    public synchronized int readyDataLaneCount() {
        int count = 0;
        for (DataLane lane : dataLanes) {
            if (lane.tcpEstablished && lane.handshakeReceived) {
                count++;
            }
        }
        return count;
    }

    public synchronized boolean classDReady() {
        return classDReady;
    }

    public synchronized boolean classCReady() {
        return classCReady;
    }

    public synchronized boolean watchPropertiesReceived() {
        return watchPropertiesReceived;
    }

    public synchronized String observedWatchProductType() {
        return observedWatchProductType;
    }

    public synchronized String observedWatchBuildVersion() {
        return observedWatchBuildVersion;
    }

    public synchronized String reachabilityProbeStatus() {
        return reachabilityProbe.status().name();
    }

    public synchronized boolean stage3Started() {
        return stage3Started;
    }

    public synchronized boolean activationConfirmed() {
        return activationConfirmed;
    }

    public synchronized boolean initialSyncPrepared() {
        return initialSyncPrepared;
    }

    public synchronized boolean pairedSyncSent() {
        return pairedSyncCompletionSent;
    }

    public synchronized String pairedSyncCapabilityStatus() {
        return pairedSyncCapability.status().name();
    }

    public synchronized String resolvedPairedSyncTopic() {
        return pairedSyncCapability.requireService();
    }

    public synchronized boolean pairedSyncCompletionAppAcked() {
        return pairedSyncCompletionAppAcked;
    }

    public synchronized boolean nanoPrefSyncCompletionAppAcked() {
        return nanoPrefSyncCompletionAppAcked;
    }

    public synchronized boolean peerPairedSyncComplete() {
        return peerPairedSyncComplete;
    }

    public synchronized boolean watchIsSetupObserved() {
        return watchIsSetupObserved;
    }

    public synchronized boolean deviceInfoExchanged() {
        return peerDeviceInfoReceived && localDeviceInfoSent;
    }

    public synchronized boolean controlChannelEncrypted() {
        return controlChannelEncrypted;
    }

    public synchronized boolean controlChannelMissingPeerKey() {
        return controlChannelPeerEncryptingMissingPeerKey;
    }

    public synchronized boolean hasPeerClassDPublicKey() {
        return peerClassDPublicKey != null;
    }

    public synchronized String observedPeerIdsDeviceId() {
        return observedPeerIdsDeviceId;
    }

    public synchronized byte[] copyPeerClassAPublicKey() {
        if (closed || peerClassAPublicKey == null) {
            return null;
        }
        return peerClassAPublicKey.clone();
    }

    /** Encodes Watch's observed Class-D/C/A public keys for durable storage in {@code PairingSessionRecord.strategyExtension}. */
    public synchronized byte[] copyPeerIdsKeysExtension() {
        if (closed || peerClassDPublicKey == null) {
            return null;
        }
        return LegacyIdsPeerKeysCodec.encode(
                peerClassDPublicKey,
                peerClassCPublicKey,
                peerClassAPublicKey,
                observedPeerIdsDeviceId);
    }

    public synchronized String diagnosticSummary() {
        String ctrlState = controlStream == null ? "NONE" : controlStream.state().name();
        int readyOtrSessions = 0;
        for (OtrSessionEntry entry : otrSessionsByToken.values()) {
            if (entry.session.isReady()) {
                readyOtrSessions++;
            }
        }
        return String.format(
                Locale.US,
                "utunTcp=%d udp=%d lmCmd=%d comp=%d enc=%d bareHello=%d otrRx=%d unkSpRx=%d "
                        + "otrEncRx=%d otrEncTx=%d otrNeg=%d/%d otrReady=%d otrFail=%d ctrlTcp=%s "
                        + "ctrlRxB=%d ctrlEnc=%s encRx=%d encTx=%d encFail=%d hasPeerKeys=%s/%s/%s encCtrl=%s staleRst=%d/%d "
                        + "peerHello=%s localHello=%s dataLanes=%d readyLanes=%d nrProbe=%s watchProps=%s "
                        + "stage3=%s activated=%s syncPrep=%s psyCap=%s psyTopic=%s psySent=%s psyAppAck=%s/%s isSetup=%s",
                utunTcpFramesRx,
                utunUdpFramesRx,
                lmCommandFramesRx,
                compressedFramesRx,
                encryptedLinkFramesRx,
                bareHelloFramesRx,
                otrFramesRx,
                unknownSocketPairFramesRx,
                otrEncryptedFramesRx,
                otrEncryptedFramesTx,
                otrNegotiationsRx,
                otrNegotiationsTx,
                readyOtrSessions,
                otrDecryptFailures,
                ctrlState,
                controlStreamRxBytes,
                controlChannelEncrypted,
                encryptedControlMessagesRx,
                encryptedControlMessagesTx,
                encryptedControlDecryptFailures,
                peerClassDPublicKey != null,
                peerClassCPublicKey != null,
                peerClassAPublicKey != null,
                encryptControlChannelRxFlags >= 0
                        ? String.format(Locale.US, "0x%02X", encryptControlChannelRxFlags)
                        : "none",
                staleControlRstsSent,
                staleDataRstsSent,
                peerHello != null,
                localHelloSent,
                dataLanes.size(),
                readyDataLaneCount(),
                reachabilityProbe.status().name(),
                watchPropertiesReceived,
                stage3Started,
                activationConfirmed,
                initialSyncPrepared,
                pairedSyncCapability.status().name(),
                pairedSyncCapability.requireService(),
                pairedSyncCompletionSent,
                pairedSyncCompletionAppAcked,
                nanoPrefSyncCompletionAppAcked,
                watchIsSetupObserved);
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (controlStream != null) {
            controlStream.close();
            controlStream = null;
        }
        controlDecoder.close();
        serviceMap.close();
        for (DataLane lane : dataLanes) {
            lane.close();
        }
        dataLanes.clear();
        lanesByLocalGuid.clear();
        lanesByKey.clear();
        observedPeerStreamTopics.clear();
        for (OtrSessionEntry entry : otrSessionsByToken.values()) {
            entry.close();
        }
        otrSessionsByToken.clear();
        observedOtrTokenSuffixByPriority.clear();
        InboundAppMessage queuedApp;
        while ((queuedApp = inboundAppMessages.pollFirst()) != null) {
            queuedApp.close();
        }
        inboundAppAcks.clear();
        inboundTransportAcks.clear();
        outboundOperationalTopicByUuid.clear();
        outboundOperationalBySeq.clear();
        if (localBluetoothAddressLe6 != null) {
            Arrays.fill(localBluetoothAddressLe6, (byte) 0);
        }
        if (localIdsPublicBundle != null) {
            Arrays.fill(localIdsPublicBundle, (byte) 0);
            localIdsPublicBundle = null;
        }
        if (peerClassDPublicKey != null) {
            Arrays.fill(peerClassDPublicKey, (byte) 0);
            peerClassDPublicKey = null;
        }
        if (peerClassCPublicKey != null) {
            Arrays.fill(peerClassCPublicKey, (byte) 0);
            peerClassCPublicKey = null;
        }
        if (peerClassAPublicKey != null) {
            Arrays.fill(peerClassAPublicKey, (byte) 0);
            peerClassAPublicKey = null;
        }
        if (ephemeralMessageProtection != null) {
            ephemeralMessageProtection.close();
            ephemeralMessageProtection = null;
        }
        if (pendingActivationRequest != null) {
            pendingActivationRequest.close();
            pendingActivationRequest = null;
        }
        activeActivationLane = null;
        if (peerHello != null) {
            peerHello.destroy();
            peerHello = null;
        }
    }

    // ---- Inbound TCP routing ----

    private void handleInboundTcp(
            int srcPort,
            int dstPort,
            int flags,
            boolean checksumValid,
            byte[] ipv6,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        boolean isControlPort = dstPort == IdsUtunPacketCodec.CONTROL_PORT
                || (srcPort == IdsUtunPacketCodec.CONTROL_PORT && !hasAnyLaneOnLocalPort(dstPort));
        if (isControlPort) {
            handleControlTcp(srcPort, dstPort, flags, checksumValid, ipv6, nowMs, outbound, events);
            return;
        }
        DataLane lane = matchInboundDataLane(srcPort, dstPort);
        if (lane == null) {
            if (reconnectMode
                    && (flags & Ipv6TcpPacketCodec.FLAG_ACK) != 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_SYN) == 0) {
                long rstSeq = sendStatelessUtunRst(ipv6, dstPort, srcPort, outbound);
                staleDataRstsSent++;
                events.add(new Event(
                        EventKind.UNKNOWN_FRAME_OBSERVED,
                        String.format(
                                Locale.US,
                                "Sent TCP RST for stale reconnect data ACK %d->%d (rstSeq=0x%08X flags=0x%02X checksumOk=%s)",
                                srcPort,
                                dstPort,
                                rstSeq,
                                flags,
                                checksumValid)));
                return;
            }
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    String.format(
                            Locale.US,
                            "Unmatched UTun TCP %d->%d flags=0x%02X checksumOk=%s",
                            srcPort,
                            dstPort,
                            flags,
                            checksumValid)));
            return;
        }
        handleDataTcp(lane, srcPort, dstPort, flags, ipv6, nowMs, outbound, events);
    }

    private DataLane matchInboundDataLane(int srcPort, int dstPort) {
        // 1. Exact 4-tuple match (localPort == dstPort && remotePort == srcPort) — supports multiple
        // Watch data lanes connecting concurrently to the same local listener port (e.g., port 1025).
        for (DataLane candidate : dataLanes) {
            if (candidate.localPort == dstPort && candidate.remotePort == srcPort) {
                return candidate;
            }
        }
        // 2. Peer targeted a different localPort (e.g., Watch advertised remotePort=1025 while a lane
        // had another pending localPort): match by unique remotePort if not yet established and adopt dstPort.
        for (DataLane candidate : dataLanes) {
            if (candidate.remotePort == srcPort && !candidate.tcpEstablished) {
                if (candidate.localPort != dstPort) {
                    if (candidate.tcp != null) {
                        candidate.tcp.close();
                        candidate.tcp = null;
                    }
                    candidate.clearFragments();
                    candidate.localPort = dstPort;
                    candidate.synRetransmits = 0;
                }
                return candidate;
            }
        }
        // 3. Lane with matching localPort whose remotePort hasn't been bound yet.
        for (DataLane candidate : dataLanes) {
            if (candidate.localPort == dstPort && candidate.remotePort == 0) {
                return candidate;
            }
        }
        return null;
    }

    private void handleControlTcp(
            int srcPort,
            int dstPort,
            int flags,
            boolean checksumValid,
            byte[] ipv6,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        boolean pureSyn = (flags & Ipv6TcpPacketCodec.FLAG_SYN) != 0
                && (flags & Ipv6TcpPacketCodec.FLAG_ACK) == 0
                && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0;

        if (controlStream != null
                && (controlStream.state() == Ipv6TcpStream.State.RESET
                || controlStream.state() == Ipv6TcpStream.State.TIME_WAIT
                || controlStream.state() == Ipv6TcpStream.State.CLOSED)) {
            if (!pureSyn) {
                return;
            }
            resetControlStreamState();
        }

        // If we sent SYN 1024->1024 but Watch sent SYN from an ephemeral source port -> 1024, accept passive!
        if (controlStream != null
                && pureSyn
                && controlStream.state() == Ipv6TcpStream.State.SYN_SENT
                && controlStream.remotePort() != srcPort) {
            resetControlStreamState();
        }

        if (controlStream == null) {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            if (pureSyn) {
                try (Ipv6TcpStream.PassiveOpen passive =
                             Ipv6TcpStream.acceptPassive(ipv6, zero, zero, nextIsn())) {
                    controlStream = passive.takeStream();
                    byte[] synAck = passive.synAcknowledgement();
                    try {
                        outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(synAck));
                    } finally {
                        Arrays.fill(synAck, (byte) 0);
                    }
                }
                lastControlRetransmitMs = nowMs;
                events.add(new Event(
                        EventKind.CONTROL_TCP_SYN_ACCEPTED,
                        String.format(
                                Locale.US,
                                "Accepted UTun TCP SYN %d->%d checksumOk=%s",
                                srcPort,
                                dstPort,
                                checksumValid)));
                return;
            }
            if ((flags & Ipv6TcpPacketCodec.FLAG_ACK) != 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_SYN) == 0) {
                if (reconnectMode) {
                    // On paired reconnect watchOS often retains its previous TCP 1024 TCB as ESTABLISHED
                    // across Bluetooth link loss and will never re-send Hello until that stale socket sees
                    // a valid RFC 5961 RST (seq = seg.ack) and tears down with ECONNRESET.
                    long rstSeq = sendStatelessUtunRst(ipv6, dstPort, srcPort, outbound);
                    staleControlRstsSent++;
                    events.add(new Event(
                            EventKind.CONTROL_TCP_RESET,
                            String.format(
                                    Locale.US,
                                    "Sent TCP RST for stale reconnect control ACK %d->%d (rstSeq=0x%08X); awaiting fresh SYN",
                                    srcPort,
                                    dstPort,
                                    rstSeq)));
                    return;
                }
                try (Ipv6TcpStream.AdoptedOpen adopted = Ipv6TcpStream.adoptEstablished(ipv6, zero, zero)) {
                    controlStream = adopted.takeStream();
                    controlTcpEstablished = true;
                    controlEstablishedAtMs = nowMs;
                    byte[] ack = adopted.acknowledgement();
                    try {
                        outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ack));
                    } finally {
                        Arrays.fill(ack, (byte) 0);
                    }
                    events.add(new Event(
                            EventKind.CONTROL_TCP_ESTABLISHED,
                            String.format(Locale.US, "Adopted UTun control TCP %d<->%d", dstPort, srcPort)));
                    byte[] initialBytes = adopted.deliveredPayload();
                    try {
                        if (initialBytes.length > 0) {
                            processControlStreamBytes(initialBytes, nowMs, outbound, events);
                        }
                    } finally {
                        Arrays.fill(initialBytes, (byte) 0);
                    }
                }
                return;
            }
            return;
        }

        boolean wasEstablished = controlTcpEstablished;
        try (Ipv6TcpStream.InboundResult res = controlStream.accept(ipv6)) {
            addEncodedTcpPackets(res.outboundPackets(), outbound);
            if (res.state == Ipv6TcpStream.State.RESET) {
                events.add(new Event(
                        EventKind.CONTROL_TCP_RESET,
                        String.format(
                                Locale.US,
                                "UTun control TCP reset (%d->%d); retriesUsed=%d",
                                srcPort,
                                dstPort,
                                controlSynAttempts)));
                resetControlStreamState();
                controlRetryNotBeforeMs = nowMs + CONTROL_RESET_RETRY_DELAY_MS;
                return;
            }
            if (!wasEstablished && res.state == Ipv6TcpStream.State.ESTABLISHED) {
                controlTcpEstablished = true;
                controlEstablishedAtMs = nowMs;
                events.add(new Event(
                        EventKind.CONTROL_TCP_ESTABLISHED,
                        String.format(
                                Locale.US,
                                "UTun control TCP ESTABLISHED (%d<->%d)",
                                IdsUtunPacketCodec.CONTROL_PORT,
                                controlStream.remotePort())));
            }
            for (byte[] chunk : res.deliveredBytes()) {
                try {
                    processControlStreamBytes(chunk, nowMs, outbound, events);
                } finally {
                    Arrays.fill(chunk, (byte) 0);
                }
            }
        } catch (IllegalArgumentException mismatchedTuple) {
            if (reconnectMode
                    && (flags & Ipv6TcpPacketCodec.FLAG_ACK) != 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_SYN) == 0) {
                long rstSeq = sendStatelessUtunRst(ipv6, dstPort, srcPort, outbound);
                staleControlRstsSent++;
                events.add(new Event(
                        EventKind.CONTROL_TCP_RESET,
                        String.format(
                                Locale.US,
                                "Sent TCP RST for mismatched stale reconnect control ACK %d->%d (rstSeq=0x%08X)",
                                srcPort,
                                dstPort,
                                rstSeq)));
                return;
            }
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    "Control TCP segment ignored: " + mismatchedTuple.getMessage()));
        }
    }

    private void resetControlStreamState() {
        if (controlStream != null) {
            controlStream.close();
            controlStream = null;
        }
        controlDecoder.close();
        controlDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient();
        controlTcpEstablished = false;
        localControlSynSent = false;
        localHelloSent = false;
        localHelloMatchedPeer = false;
        proactiveChannelsRequested = false;
        controlStreamRxBytes = 0L;
        controlHelloStallDiagnosticLogged = false;
    }

    private void processControlStreamBytes(
            byte[] chunk,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (chunk == null || chunk.length == 0) {
            return;
        }
        controlStreamRxBytes += chunk.length;
        List<byte[]> rawFrames;
        try {
            rawFrames = controlDecoder.pushRawFrames(chunk);
        } catch (RuntimeException decodeFailure) {
            int declaredLen = chunk.length >= 2 ? readU16(chunk, 0) : -1;
            int firstPayloadByte = chunk.length >= 3 ? (chunk[2] & 0xFF) : -1;
            boolean bplistEnvelope = startsWithBplistHeader(chunk, 0) || startsWithBplistHeader(chunk, 2);
            controlDecoder.close();
            controlDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient();
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    String.format(
                            Locale.US,
                            "Control stream decode failed (%s): chunkBytes=%d declaredLen=%d firstType=%s encryptedEnvelopeSuspected=%s",
                            safeExceptionReason(decodeFailure),
                            chunk.length,
                            declaredLen,
                            firstPayloadByte >= 0 ? String.format(Locale.US, "0x%02X", firstPayloadByte) : "none",
                            bplistEnvelope)));
            return;
        }
        try {
            for (byte[] wirePayload : rawFrames) {
                byte[] plaintextPayload = wirePayload;
                boolean decryptedCopy = false;
                boolean capsuleDetected = isSecMpV2ControlFrame(wirePayload);
                boolean attemptDecrypt = capsuleDetected || controlChannelEncrypted;
                // If we provisionally enabled encryption before receiving anything, fall back cleanly
                // if the peer actually sends a valid plaintext Hello (e.g., unpaired / watchOS 1–4).
                if (controlChannelEncrypted
                        && !controlChannelEncryptedRxObserved
                        && !capsuleDetected
                        && wirePayload.length >= 2
                        && (wirePayload[0] & 0xFF) == IdsControlChannelCodec.TYPE_HELLO) {
                    try {
                        IdsControlChannelCodec.HelloMessage probe =
                                IdsControlChannelWireCodec.decodeLegacyHelloPayload(wirePayload);
                        probe.destroy();
                        controlChannelEncrypted = false;
                        attemptDecrypt = false;
                    } catch (RuntimeException ignored) {
                        // Not a valid plaintext Hello; continue with encrypted path.
                    }
                }
                if (attemptDecrypt) {
                    if (controlChannelCrypto == null) {
                        controlChannelPeerEncryptingMissingPeerKey = true;
                        encryptedControlDecryptFailures++;
                        if (!controlChannelMissingKeyDiagnosticLogged) {
                            controlChannelMissingKeyDiagnosticLogged = true;
                            events.add(new Event(
                                    EventKind.CONTROL_MESSAGE_RX,
                                    String.format(
                                            Locale.US,
                                            "CONTROL_CHANNEL_CRYPTO_UNAVAILABLE: Watch sent SecMP v2 encrypted control frame (bytes=%d), but local Class-D control-channel crypto is not configured",
                                            wirePayload.length)));
                        }
                        continue;
                    }
                    try {
                        if (peerClassDPublicKey != null) {
                            plaintextPayload = controlChannelCrypto.decryptControlMessage(
                                    wirePayload, peerClassDPublicKey);
                            decryptedCopy = true;
                            boolean newlyEncrypted = !controlChannelEncrypted || !controlChannelEncryptedRxObserved;
                            controlChannelEncrypted = true;
                            controlChannelEncryptedRxObserved = true;
                            encryptedControlMessagesRx++;
                            if (newlyEncrypted) {
                                events.add(new Event(
                                        EventKind.CONTROL_MESSAGE_RX,
                                        "Control channel SecMP v2 encryption ACTIVE (verified with Watch Class-D key)"));
                            }
                        } else {
                            plaintextPayload = controlChannelCrypto.decryptControlMessageUnverified(wirePayload);
                            decryptedCopy = true;
                            controlChannelEncryptedRxObserved = true;
                            controlChannelPeerEncryptingMissingPeerKey = true;
                            encryptedControlMessagesRx++;
                            if (!controlChannelMissingKeyDiagnosticLogged) {
                                controlChannelMissingKeyDiagnosticLogged = true;
                                events.add(new Event(
                                        EventKind.CONTROL_MESSAGE_RX,
                                        "CONTROL_CHANNEL_PEER_KEY_MISSING: Decrypted Watch SecMP v2 control frame with local Class-D key (signer unverified), but Watch Class-D public key was not saved during pre-fix pairing; suppressing plaintext replies — re-pair once with this build to persist Watch Class-D key"));
                            }
                        }
                    } catch (Exception decryptFailure) {
                        encryptedControlDecryptFailures++;
                        events.add(new Event(
                                EventKind.UNKNOWN_FRAME_OBSERVED,
                                String.format(
                                        Locale.US,
                                        "Control SecMP v2 decrypt failed (%s): bytes=%d hasPeerKey=%s",
                                        safeExceptionReason(decryptFailure),
                                        wirePayload.length,
                                        peerClassDPublicKey != null)));
                        continue;
                    }
                }
                IdsControlChannelCodec.Message msg = null;
                try {
                    msg = IdsControlChannelWireCodec.decodePayloadLegacyLenient(plaintextPayload);
                    controlMessagesRx++;
                    if (msg instanceof IdsControlChannelCodec.HelloMessage hello) {
                        recordPeerHello(hello, false, nowMs, outbound, events);
                    } else if (msg instanceof IdsControlChannelCodec.SetupChannelMessage setup) {
                        handleSetupChannelMessage(setup, nowMs, outbound, events);
                    } else if (msg instanceof IdsControlChannelCodec.GenericControlMessage generic) {
                        handleGenericControlMessage(generic, nowMs, outbound, events);
                    } else {
                        events.add(new Event(
                                EventKind.CONTROL_MESSAGE_RX,
                                "Control msg type=" + IdsControlChannelCodec.typeName(msg.type)));
                    }
                } catch (RuntimeException decodePayloadFailure) {
                    events.add(new Event(
                            EventKind.UNKNOWN_FRAME_OBSERVED,
                            String.format(
                                    Locale.US,
                                    "Control payload decode failed (%s): bytes=%d decrypted=%s",
                                    safeExceptionReason(decodePayloadFailure),
                                    plaintextPayload.length,
                                    decryptedCopy)));
                } finally {
                    if (msg != null && msg != peerHello) {
                        msg.destroy();
                    }
                    if (decryptedCopy) {
                        Arrays.fill(plaintextPayload, (byte) 0);
                    }
                }
            }
        } finally {
            for (byte[] wirePayload : rawFrames) {
                Arrays.fill(wirePayload, (byte) 0);
            }
        }
    }

    private static boolean isSecMpV2ControlFrame(byte[] wirePayload) {
        return IdsSecMpV2Codec.looksLikeCapsule(wirePayload)
                && !IdsControlChannelWireCodec.isValidPlaintextSetupChannel(wirePayload);
    }

    private void recordPeerHello(
            IdsControlChannelCodec.HelloMessage hello,
            boolean bareFrame,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (this.peerHello != null && this.peerHello != hello) {
            this.peerHello.destroy();
        }
        this.peerHello = new IdsControlChannelCodec.HelloMessage(
                hello.controlChannelVersion,
                hello.productName,
                hello.productVersion,
                hello.productBuildVersion,
                hello.model,
                hello.pairingProtocolVersion,
                hello.minCompatibilityVersion,
                hello.maxCompatibilityVersion,
                hello.instanceId,
                hello.deviceUniqueId,
                hello.capabilityFlags,
                hello.serviceMinCompatibilityVersion);
        if (hello.model != null && !hello.model.isBlank()) {
            observedWatchProductType = hello.model;
        }
        if (hello.productBuildVersion != null && !hello.productBuildVersion.isBlank()) {
            observedWatchBuildVersion = hello.productBuildVersion;
        }
        if (hello.instanceId != null
                && (hello.instanceId.getMostSignificantBits() != 0L
                || hello.instanceId.getLeastSignificantBits() != 0L)) {
            try {
                serviceMap.observeRemoteInstance(hello.instanceId);
            } catch (IllegalArgumentException instanceChanged) {
                serviceMap.close();
                serviceMap = new IdsServiceMapState(IdsServiceMapState.APPLE_FIRST_STREAM_ID);
                serviceMap.observeRemoteInstance(hello.instanceId);
            }
        }
        events.add(new Event(
                EventKind.PEER_HELLO_RECEIVED,
                String.format(
                        Locale.US,
                        "product=%s version=%s build=%s model=%s ctrlVer=%s pairingProto=%d compat=%d..%d capFlags=0x%X svcMin=%d bare=%s",
                        hello.productName,
                        hello.productVersion,
                        hello.productBuildVersion,
                        hello.model,
                        hello.controlChannelVersion,
                        hello.pairingProtocolVersion,
                        hello.minCompatibilityVersion,
                        hello.maxCompatibilityVersion,
                        hello.capabilityFlags,
                        hello.serviceMinCompatibilityVersion,
                        bareFrame)));
        if (!bareFrame
                && controlTcpEstablished
                && !controlChannelPeerEncryptingMissingPeerKey
                && (!localHelloSent || !localHelloMatchedPeer)) {
            sendLocalHello(this.peerHello, nowMs, outbound, events);
        }
        helloCompletedAtMs = nowMs;
    }

    private void sendLocalHello(
            IdsControlChannelCodec.HelloMessage peer,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (controlStream == null
                || controlStream.state() != Ipv6TcpStream.State.ESTABLISHED
                || controlChannelPeerEncryptingMissingPeerKey) {
            return;
        }
        IdsControlChannelCodec.HelloMessage localHello = buildPeerCompatibleHello(peer);
        byte[] payload = null;
        try {
            payload = IdsControlChannelCodec.encodePayload(localHello);
            if (!sendControlPayload(payload, outbound, events)) {
                return;
            }
            localHelloSent = true;
            if (peer != null) {
                localHelloMatchedPeer = true;
            }
            if (peerHello != null) {
                helloCompletedAtMs = nowMs;
            }
            events.add(new Event(
                    EventKind.LOCAL_HELLO_SENT,
                    String.format(
                            Locale.US,
                            "ctrlVer=%s ios=%s(%s) model=%s pairingProto=%d compat=%d..%d capFlags=0x%X svcMin=%d matchedPeer=%s encrypted=%s",
                            localHello.controlChannelVersion,
                            localHello.productVersion,
                            localHello.productBuildVersion,
                            localHello.model,
                            localHello.pairingProtocolVersion,
                            localHello.minCompatibilityVersion,
                            localHello.maxCompatibilityVersion,
                            localHello.capabilityFlags,
                            localHello.serviceMinCompatibilityVersion,
                            peer != null,
                            controlChannelEncrypted)));
        } finally {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
            localHello.destroy();
        }
    }

    private IdsControlChannelCodec.HelloMessage buildPeerCompatibleHello(
            IdsControlChannelCodec.HelloMessage peer) {
        String ctrlVer;
        String iosVer = "12.4";
        String iosBuild = "16G77";
        String iosModel = "iPhone10,6";
        long pairingProto;
        long minCompat = 1L;
        long maxCompat;
        int svcMin;
        long capFlags;

        if (peer != null) {
            ctrlVer = (peer.controlChannelVersion != null && !peer.controlChannelVersion.isBlank())
                    ? peer.controlChannelVersion
                    : "1";
            if (peer.productVersion != null) {
                if (peer.productVersion.startsWith("1.")) {
                    iosVer = "8.4.1";
                    iosBuild = "12H321";
                    iosModel = "iPhone7,2";
                } else if (peer.productVersion.startsWith("2.")) {
                    iosVer = "9.3.5";
                    iosBuild = "13G36";
                    iosModel = "iPhone8,1";
                } else if (peer.productVersion.startsWith("3.")) {
                    iosVer = "10.3.3";
                    iosBuild = "14G60";
                    iosModel = "iPhone9,3";
                } else if (peer.productVersion.startsWith("4.")) {
                    iosVer = "11.4.1";
                    iosBuild = "15G77";
                    iosModel = "iPhone10,6";
                } else if (peer.productVersion.startsWith("5.")) {
                    iosVer = "12.4";
                    iosBuild = "16G77";
                    iosModel = "iPhone10,6";
                } else if (peer.productVersion.startsWith("6.")) {
                    iosVer = "13.7";
                    iosBuild = "17H35";
                    iosModel = "iPhone11,8";
                } else if (peer.productVersion.startsWith("7.")) {
                    iosVer = "14.8";
                    iosBuild = "18H17";
                    iosModel = "iPhone12,1";
                } else if (peer.productVersion.startsWith("8.")) {
                    iosVer = "15.8";
                    iosBuild = "19H370";
                    iosModel = "iPhone13,2";
                }
            }
            pairingProto = Math.max(1L, peer.pairingProtocolVersion);
            maxCompat = Math.max(peer.maxCompatibilityVersion, Math.max(pairingProto, 11L));
            svcMin = peer.serviceMinCompatibilityVersion;
            capFlags = peer.capabilityFlags != 0L
                    ? ((peer.capabilityFlags & ~HELLO_CAP_DISALLOWED_LEGACY) | HELLO_CAP_BASELINE)
                    : ("5".equals(ctrlVer) ? HELLO_CAP_LEGACY_V5_DEFAULT : HELLO_CAP_BASELINE);
        } else if (expectedPeerBuildVersion != null && expectedPeerBuildVersion.startsWith("17")) {
            // watchOS 6.x (e.g., 17S84 on Series 3)
            ctrlVer = "5";
            iosVer = "13.7";
            iosBuild = "17H35";
            iosModel = "iPhone11,8";
            pairingProto = 13L;
            maxCompat = 13L;
            svcMin = 8;
            capFlags = HELLO_CAP_LEGACY_V5_DEFAULT;
        } else if (expectedPeerBuildVersion != null && expectedPeerBuildVersion.startsWith("16")) {
            // watchOS 5.x (e.g., 16U569 on Series 3)
            ctrlVer = "5";
            iosVer = "12.4";
            iosBuild = "16G77";
            iosModel = "iPhone10,6";
            pairingProto = 12L;
            maxCompat = 12L;
            svcMin = 7;
            capFlags = HELLO_CAP_LEGACY_V5_DEFAULT;
        } else if (expectedPeerBuildVersion != null && expectedPeerBuildVersion.startsWith("15")) {
            // watchOS 4.x (e.g., 15T567)
            ctrlVer = "4";
            iosVer = "11.4.1";
            iosBuild = "15G77";
            iosModel = "iPhone10,6";
            pairingProto = 10L;
            maxCompat = 10L;
            svcMin = 0;
            capFlags = HELLO_CAP_BASELINE;
        } else if (expectedPeerBuildVersion != null && expectedPeerBuildVersion.startsWith("14")) {
            // watchOS 3.x
            ctrlVer = "3";
            iosVer = "10.3.3";
            iosBuild = "14G60";
            iosModel = "iPhone9,3";
            pairingProto = 6L;
            maxCompat = 6L;
            svcMin = 0;
            capFlags = HELLO_CAP_BASELINE;
        } else if ((expectedPeerBuildVersion != null && expectedPeerBuildVersion.startsWith("13"))
                || strategyWireId == 1) {
            // watchOS 1–2 / Strategy 1
            ctrlVer = "1";
            iosVer = "9.3.5";
            iosBuild = "13G36";
            iosModel = "iPhone8,1";
            pairingProto = 3L;
            maxCompat = 6L;
            svcMin = 0;
            capFlags = HELLO_CAP_BASELINE;
        } else if (strategyWireId == 2) {
            // Generic Strategy 2 (watchOS 5–6.1 Series 1–3) when saved build is absent
            ctrlVer = "5";
            iosVer = "12.4";
            iosBuild = "16G77";
            iosModel = "iPhone10,6";
            pairingProto = 12L;
            maxCompat = 13L;
            svcMin = 7;
            capFlags = HELLO_CAP_LEGACY_V5_DEFAULT;
        } else {
            ctrlVer = "1";
            pairingProto = 11L;
            maxCompat = 11L;
            svcMin = 0;
            capFlags = HELLO_CAP_BASELINE;
        }
        return new IdsControlChannelCodec.HelloMessage(
                ctrlVer,
                "iPhone OS",
                iosVer,
                iosBuild,
                iosModel,
                pairingProto,
                minCompat,
                maxCompat,
                localInstanceId,
                localIdsDeviceUuid,
                capFlags,
                svcMin);
    }

    private void handleSetupChannelMessage(
            IdsControlChannelCodec.SetupChannelMessage setup,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        boolean isReply = setup.forLocalGuid != null && lanesByLocalGuid.containsKey(setup.forLocalGuid);
        events.add(new Event(
                EventKind.SETUP_CHANNEL_RX,
                String.format(
                        Locale.US,
                        "type=0x%02X proto=%d ports=%d:%d reply=%s account=%s service=%s name=%s",
                        setup.type,
                        setup.protocol,
                        setup.localPort,
                        setup.remotePort,
                        isReply,
                        setup.account,
                        setup.service,
                        setup.name)));

        if (controlChannelPeerEncryptingMissingPeerKey) {
            return;
        }

        if (isReply) {
            DataLane lane = lanesByLocalGuid.get(setup.forLocalGuid);
            lane.remotePort = setup.localPort;
            lane.remoteGuid = setup.remoteConnectionGuid;
            lane.setupCompleted = true;
            lane.setupRepliedAtMs = nowMs;
            if (lane.protocol == IdsControlChannelCodec.PROTOCOL_TCP
                    && lane.tcp == null
                    && lane.remotePort > 0) {
                openDataLaneActiveTcp(lane, nowMs, outbound, events);
            }
            return;
        }

        // Watch-initiated SetupChannel request: honor Watch's requested remotePort when non-zero and
        // non-colliding on the 4-tuple (localPort, remotePort); tear down stale lanes on reopen.
        String key = setup.account + "/" + setup.service + "/" + setup.name;
        DataLane existing = lanesByKey.get(key);
        boolean portOrGuidChanged = existing != null
                && (existing.remotePort != setup.localPort
                        || (setup.remoteConnectionGuid != null
                                && existing.remoteGuid != null
                                && !setup.remoteConnectionGuid.equals(existing.remoteGuid))
                        || (setup.remotePort > 0 && existing.localPort != setup.remotePort));
        if (portOrGuidChanged) {
            removeDataLane(existing);
            existing = null;
        }
        DataLane lane = existing;
        if (lane == null) {
            if (dataLanes.size() >= MAX_DATA_LANES) {
                return;
            }
            int localPort = (setup.remotePort > 0
                    && !hasOtherLaneWithTuple(setup.remotePort, setup.localPort, key))
                    ? setup.remotePort
                    : allocateLocalDataPort();
            String localGuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            lane = new DataLane(localPort, localGuid, setup.protocol, setup.account, setup.service, setup.name);
            dataLanes.add(lane);
            lanesByLocalGuid.put(localGuid, lane);
            lanesByKey.put(key, lane);
        }
        lane.remotePort = setup.localPort;
        lane.remoteGuid = setup.remoteConnectionGuid;
        lane.setupCompleted = true;
        lane.setupRepliedAtMs = nowMs;

        IdsControlChannelCodec.SetupChannelMessage reply = new IdsControlChannelCodec.SetupChannelMessage(
                setup.type,
                setup.protocol,
                lane.localPort,
                setup.localPort,
                lane.localGuid,
                setup.remoteConnectionGuid,
                setup.account,
                setup.service,
                setup.name,
                setup.directFlags);
        sendControlMessage(reply, outbound, events);
        events.add(new Event(
                EventKind.SETUP_CHANNEL_SENT,
                String.format(
                        Locale.US,
                        "reply localPort=%d remotePort=%d service=%s name=%s encrypted=%s",
                        lane.localPort,
                        lane.remotePort,
                        lane.service,
                        lane.name,
                        controlChannelEncrypted)));
    }

    private void sendProactiveSetupChannel(
            String account,
            String service,
            String name,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (controlStream == null
                || controlStream.state() != Ipv6TcpStream.State.ESTABLISHED
                || controlChannelPeerEncryptingMissingPeerKey
                || dataLanes.size() >= MAX_DATA_LANES) {
            return;
        }
        String key = account + "/" + service + "/" + name;
        if (lanesByKey.containsKey(key)) {
            return;
        }
        int localPort = allocateLocalDataPort();
        String localGuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        DataLane lane = new DataLane(
                localPort, localGuid, IdsControlChannelCodec.PROTOCOL_TCP, account, service, name);
        lane.setupRepliedAtMs = nowMs;
        dataLanes.add(lane);
        lanesByLocalGuid.put(localGuid, lane);
        lanesByKey.put(key, lane);

        IdsControlChannelCodec.SetupChannelMessage req = new IdsControlChannelCodec.SetupChannelMessage(
                IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                IdsControlChannelCodec.PROTOCOL_TCP,
                localPort,
                0,
                localGuid,
                null,
                account,
                service,
                name,
                null);
        sendControlMessage(req, outbound, events);
        events.add(new Event(
                EventKind.SETUP_CHANNEL_SENT,
                String.format(
                        Locale.US,
                        "request localPort=%d service=%s name=%s encrypted=%s",
                        localPort,
                        service,
                        name,
                        controlChannelEncrypted)));
    }

    private void sendControlMessage(
            IdsControlChannelCodec.Message message,
            List<byte[]> outbound,
            List<Event> events) {
        byte[] payload = null;
        try {
            payload = IdsControlChannelCodec.encodePayload(message);
            sendControlPayload(payload, outbound, events);
        } finally {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
            message.destroy();
        }
    }

    private boolean sendControlPayload(
            byte[] plaintextPayload,
            List<byte[]> outbound,
            List<Event> events) {
        if (controlStream == null
                || controlStream.state() != Ipv6TcpStream.State.ESTABLISHED
                || controlChannelPeerEncryptingMissingPeerKey
                || plaintextPayload == null
                || plaintextPayload.length == 0) {
            return false;
        }
        byte[] wirePayload = plaintextPayload;
        byte[] encrypted = null;
        byte[] framed = null;
        try {
            if (controlChannelEncrypted) {
                if (controlChannelCrypto == null || peerClassDPublicKey == null) {
                    return false;
                }
                encrypted = controlChannelCrypto.encryptControlMessage(plaintextPayload, peerClassDPublicKey);
                wirePayload = encrypted;
                encryptedControlMessagesTx++;
            }
            framed = IdsControlChannelCodec.framePayload(wirePayload);
            addEncodedTcpPackets(controlStream.send(framed), outbound);
            return true;
        } catch (Exception encryptFailure) {
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    "Control SecMP v2 encrypt failed (" + safeExceptionReason(encryptFailure) + ")"));
            return false;
        } finally {
            if (encrypted != null) {
                Arrays.fill(encrypted, (byte) 0);
            }
            if (framed != null) {
                Arrays.fill(framed, (byte) 0);
            }
        }
    }

    private void handleGenericControlMessage(
            IdsControlChannelCodec.GenericControlMessage generic,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        String name = IdsControlChannelCodec.typeName(generic.type);
        if (generic.type == IdsControlChannelCodec.TYPE_CLOSE_CHANNEL && generic.rawPayload.length > 1) {
            String ascii = new String(generic.rawPayload, StandardCharsets.ISO_8859_1);
            List<DataLane> toClose = new ArrayList<>();
            for (DataLane lane : dataLanes) {
                boolean matches = (lane.remoteGuid != null && !lane.remoteGuid.isEmpty() && ascii.contains(lane.remoteGuid))
                        || (lane.localGuid != null && !lane.localGuid.isEmpty() && ascii.contains(lane.localGuid))
                        || (lane.name != null && !lane.name.isEmpty() && ascii.contains(lane.name));
                if (matches) {
                    toClose.add(lane);
                }
            }
            for (DataLane lane : toClose) {
                removeDataLane(lane);
            }
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "type=%s(0x%02X) bytes=%d closedLanes=%d",
                            name,
                            generic.type,
                            generic.rawPayload.length,
                            toClose.size())));
            return;
        }
        if (generic.type == IdsControlChannelCodec.TYPE_COMPRESSION_REQUEST && generic.rawPayload.length >= 23) {
            byte[] raw = generic.rawPayload;
            int remoteUuidLen = readU16(raw, 1);
            int localUuidLen = readU16(raw, 3);
            int accLen = readU16(raw, 5);
            int svcLen = readU16(raw, 7);
            int nameLen = readU16(raw, 9);
            int unk = readU16(raw, 11);
            int remoteCid = readU16(raw, 13);
            long seq = readU32(raw, 15);
            long ack = readU32(raw, 19);
            String channelName = "unknown";
            int nameOffset = 23 + remoteUuidLen + localUuidLen + accLen + svcLen;
            if (nameLen > 0 && nameOffset >= 23 && nameOffset + nameLen <= raw.length) {
                channelName = sanitizeAsciiLabel(raw, nameOffset, nameLen);
            }
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "type=%s(0x%02X) bytes=%d unk=%d remoteCid=%d seq=0x%08X ack=0x%08X name=%s",
                            name,
                            generic.type,
                            raw.length,
                            unk,
                            remoteCid,
                            seq,
                            ack,
                            channelName)));
            return;
        }
        if (generic.type == IdsControlChannelCodec.TYPE_OTR_NEGOTIATION) {
            handleOtrNegotiationControlMessage(generic.rawPayload, nowMs, outbound, events);
            return;
        }
        if (generic.type == IdsControlChannelCodec.TYPE_SUSPEND_OTR_NEGOTIATION) {
            int protClass = generic.rawPayload.length >= 2 ? (generic.rawPayload[1] & 0xFF) : -1;
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "type=%s(0x%02X) protClass=%s(%d) bytes=%d",
                            name,
                            generic.type,
                            protectionClassName(protClass),
                            protClass,
                            generic.rawPayload.length)));
            return;
        }
        if (generic.type == IdsControlChannelCodec.TYPE_ENCRYPT_CONTROL_CHANNEL && generic.rawPayload.length >= 2) {
            int flags = generic.rawPayload[1] & 0xFF;
            encryptControlChannelRxFlags = flags;
            boolean peerPairedLocally = (flags & 0x01) != 0;
            boolean peerPairedRemotely = (flags & 0x02) != 0;
            boolean canEncrypt = controlChannelCrypto != null && peerClassDPublicKey != null;
            boolean switchedToEncrypted = false;
            boolean sentAck = false;
            if (!controlChannelEncrypted && canEncrypt) {
                if ((flags & 0x03) == 0x03) {
                    controlChannelEncrypted = true;
                    switchedToEncrypted = true;
                } else if (peerPairedLocally && reconnectMode) {
                    // Match identityservicesd: reply {0x0B, 0x03} in plaintext when both sides are
                    // already paired on reconnect; the peer then resets TCP 1024 and sends SecMP v2
                    // frames, which processControlStreamBytes auto-detects and activates encryption on.
                    byte[] ackFlags = new byte[]{
                            (byte) IdsControlChannelCodec.TYPE_ENCRYPT_CONTROL_CHANNEL,
                            0x03
                    };
                    sentAck = sendControlPayload(ackFlags, outbound, events);
                }
            }
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "type=%s flags=0x%02X peerPairedLocally=%s peerPairedRemotely=%s sentAck=%s switchedToEncrypted=%s bytes=%d",
                            name,
                            flags,
                            peerPairedLocally,
                            peerPairedRemotely,
                            sentAck,
                            switchedToEncrypted,
                            generic.rawPayload.length)));
            return;
        }
        events.add(new Event(
                EventKind.CONTROL_MESSAGE_RX,
                String.format(
                        Locale.US,
                        "type=%s(0x%02X) bytes=%d",
                        name,
                        generic.type,
                        generic.rawPayload.length)));
    }

    // ---- Data Lane TCP & IDSSocketPair ----

    private void openDataLaneActiveTcp(
            DataLane lane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        lane.tcp = Ipv6TcpStream.active(zero, zero, lane.localPort, lane.remotePort, nextIsn());
        byte[] synIpv6 = lane.tcp.startActiveOpen();
        try {
            outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(synIpv6));
        } finally {
            Arrays.fill(synIpv6, (byte) 0);
        }
        lane.lastRetransmitMs = nowMs;
        events.add(new Event(
                EventKind.DATA_TCP_SYN_SENT,
                String.format(
                        Locale.US,
                        "Data TCP SYN %d->%d name=%s",
                        lane.localPort,
                        lane.remotePort,
                        lane.name)));
    }

    private void handleDataTcp(
            DataLane lane,
            int srcPort,
            int dstPort,
            int flags,
            byte[] ipv6,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        boolean pureSyn = (flags & Ipv6TcpPacketCodec.FLAG_SYN) != 0
                && (flags & Ipv6TcpPacketCodec.FLAG_ACK) == 0
                && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0;
        if (lane.tcp != null
                && (lane.tcp.state() == Ipv6TcpStream.State.RESET
                || lane.tcp.state() == Ipv6TcpStream.State.CLOSED
                || lane.tcp.state() == Ipv6TcpStream.State.TIME_WAIT)) {
            if (!pureSyn) {
                return;
            }
            lane.tcp.close();
            lane.tcp = null;
            lane.tcpEstablished = false;
            lane.handshakeSent = false;
            lane.handshakeVersionSent = 0L;
            lane.handshakeReceived = false;
            lane.clearFragments();
        }
        if (lane.tcp == null) {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            if (pureSyn) {
                try (Ipv6TcpStream.PassiveOpen passive =
                             Ipv6TcpStream.acceptPassive(ipv6, zero, zero, nextIsn())) {
                    lane.tcp = passive.takeStream();
                    lane.remotePort = srcPort;
                    lane.lastRetransmitMs = nowMs;
                    byte[] synAck = passive.synAcknowledgement();
                    try {
                        outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(synAck));
                    } finally {
                        Arrays.fill(synAck, (byte) 0);
                    }
                }
                return;
            }
            if ((flags & Ipv6TcpPacketCodec.FLAG_ACK) != 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_RST) == 0
                    && (flags & Ipv6TcpPacketCodec.FLAG_SYN) == 0) {
                try (Ipv6TcpStream.AdoptedOpen adopted = Ipv6TcpStream.adoptEstablished(ipv6, zero, zero)) {
                    lane.tcp = adopted.takeStream();
                    lane.remotePort = srcPort;
                    lane.tcpEstablished = true;
                    byte[] ack = adopted.acknowledgement();
                    try {
                        outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ack));
                    } finally {
                        Arrays.fill(ack, (byte) 0);
                    }
                    onDataTcpEstablished(lane, outbound, events);
                    byte[] payload = adopted.deliveredPayload();
                    try {
                        if (payload.length > 0) {
                            processDataLaneBytes(lane, payload, nowMs, outbound, events);
                        }
                    } finally {
                        Arrays.fill(payload, (byte) 0);
                    }
                }
                return;
            }
            return;
        }

        boolean wasEstablished = lane.tcpEstablished;
        try (Ipv6TcpStream.InboundResult res = lane.tcp.accept(ipv6)) {
            addEncodedTcpPackets(res.outboundPackets(), outbound);
            if (!wasEstablished && res.state == Ipv6TcpStream.State.ESTABLISHED) {
                lane.tcpEstablished = true;
                onDataTcpEstablished(lane, outbound, events);
            }
            for (byte[] chunk : res.deliveredBytes()) {
                try {
                    processDataLaneBytes(lane, chunk, nowMs, outbound, events);
                } finally {
                    Arrays.fill(chunk, (byte) 0);
                }
            }
        } catch (IllegalArgumentException ignored) {
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    String.format(Locale.US, "Data TCP segment ignored on %s (%d->%d)", lane.name, srcPort, dstPort)));
        }
    }

    private long preferredHandshakeVersion() {
        if (peerHello != null && "5".equals(peerHello.controlChannelVersion)) {
            return 4L;
        }
        if (peerHello == null
                && (strategyWireId == 2
                        || (expectedPeerBuildVersion != null
                                && (expectedPeerBuildVersion.startsWith("16")
                                        || expectedPeerBuildVersion.startsWith("17"))))) {
            return 4L;
        }
        return 1L;
    }

    private void onDataTcpEstablished(DataLane lane, List<byte[]> outbound, List<Event> events) {
        events.add(new Event(
                EventKind.DATA_TCP_ESTABLISHED,
                String.format(
                        Locale.US,
                        "Data TCP ESTABLISHED %d<->%d name=%s",
                        lane.localPort,
                        lane.remotePort,
                        lane.name)));
        if (!lane.handshakeSent) {
            long version = preferredHandshakeVersion();
            byte[] hs = IdsSocketPairCodec.encodeHandshake(version);
            try {
                addEncodedTcpPackets(lane.tcp.send(hs), outbound);
                lane.handshakeSent = true;
                lane.handshakeVersionSent = version;
            } finally {
                Arrays.fill(hs, (byte) 0);
            }
        }
    }

    private void processDataLaneBytes(
            DataLane lane,
            byte[] chunk,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (chunk == null || chunk.length == 0) {
            return;
        }
        List<IdsSocketPairCodec.Message> messages = lane.decoder.push(chunk);
        try {
            for (IdsSocketPairCodec.Message message : messages) {
                if (message instanceof IdsSocketPairCodec.FragmentMessage frag) {
                    IdsSocketPairCodec.Message reassembled =
                            acceptLaneFragment(lane, RAW_SOCKETPAIR_FRAGMENT_KEY, frag, events);
                    if (reassembled != null) {
                        try {
                            handleSocketPairMessage(lane, reassembled, nowMs, outbound, events);
                        } finally {
                            reassembled.destroy();
                        }
                    }
                } else {
                    handleSocketPairMessage(lane, message, nowMs, outbound, events);
                }
            }
        } finally {
            for (IdsSocketPairCodec.Message m : messages) {
                m.destroy();
            }
        }
    }

    private void handleSocketPairMessage(
            DataLane lane,
            IdsSocketPairCodec.Message message,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        handleSocketPairMessage(lane, message, nowMs, outbound, events, 0, -1, -1, -1, -1L);
    }

    private void handleSocketPairMessage(
            DataLane lane,
            IdsSocketPairCodec.Message message,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events,
            int depth,
            int topicFallbackProtectionClass,
            int otrProtectionClass,
            int inboundPriority,
            long alreadyAckedSequence) {
        if (message instanceof IdsSocketPairCodec.HandshakeMessage hs) {
            long targetVersion = hs.version > 0L ? hs.version : preferredHandshakeVersion();
            if (!lane.handshakeSent || lane.handshakeVersionSent != targetVersion) {
                byte[] reply = IdsSocketPairCodec.encodeHandshake(targetVersion);
                try {
                    addEncodedTcpPackets(lane.tcp.send(reply), outbound);
                    lane.handshakeSent = true;
                    lane.handshakeVersionSent = targetVersion;
                } finally {
                    Arrays.fill(reply, (byte) 0);
                }
            }
            boolean newlyReady = !lane.handshakeReceived;
            lane.handshakeReceived = true;
            if (newlyReady) {
                events.add(new Event(
                        EventKind.DATA_CHANNEL_READY,
                        String.format(
                                Locale.US,
                                "name=%s localPort=%d remotePort=%d handshakeVer=%d localHandshakeVer=%d",
                                lane.name,
                                lane.localPort,
                                lane.remotePort,
                                hs.version,
                                lane.handshakeVersionSent)));
                onDataLaneReady(lane, nowMs, outbound, events);
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.KeepAliveMessage) {
            byte[] ka = IdsSocketPairCodec.encodeKeepAlive();
            try {
                addEncodedTcpPackets(lane.tcp.send(ka), outbound);
            } finally {
                Arrays.fill(ka, (byte) 0);
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.ServiceMapMessage sm) {
            boolean recovered = false;
            boolean validMeta = sm.reason == IdsServiceMapState.ADVERTISEMENT_REASON
                    && sm.serviceName != null && !sm.serviceName.isEmpty()
                    && sm.streamId > 0 && sm.streamId <= 0xFFFF;
            if (!validMeta) {
                events.add(new Event(
                        EventKind.SERVICE_MAP_RX,
                        String.format(
                                Locale.US,
                                "lane=%s ignoredInvalid=true reason=%d streamId=%d",
                                lane.name,
                                sm.reason,
                                sm.streamId)));
                return;
            }
            try {
                serviceMap.acceptServiceMap(sm);
            } catch (IllegalArgumentException conflict) {
                // Keep session resilient if a legacy peer re-advertises a changed mapping,
                // while preserving monotonic incoming stream IDs so Watch never hits streamIDMismatch.
                int nextStreamId = serviceMap.nextIncomingStreamId();
                serviceMap.close();
                serviceMap = new IdsServiceMapState(nextStreamId);
                serviceMap.acceptServiceMap(sm);
                recovered = true;
            }
            events.add(new Event(
                    EventKind.SERVICE_MAP_RX,
                    String.format(
                            Locale.US,
                            "lane=%s service=%s streamId=%d%s",
                            lane.name,
                            sm.serviceName,
                            sm.streamId,
                            recovered ? " conflictRecovered=true nextStreamId=" + serviceMap.nextIncomingStreamId() : "")));
            return;
        }
        if (message instanceof IdsSocketPairCodec.AckMessage ack) {
            OutboundOperationalMeta opAck = outboundOperationalBySeq.remove(ack.sequence);
            if (opAck != null) {
                boolean expired = ack.command == IdsSocketPairCodec.COMMAND_EXPIRED_ACK;
                if (opAck.messageUuid() != null && !opAck.messageUuid().isBlank()) {
                    if (inboundTransportAcks.size() >= MAX_QUEUED_INBOUND_APP_MESSAGES) {
                        inboundTransportAcks.pollFirst();
                    }
                    inboundTransportAcks.addLast(new InboundTransportAck(opAck.topic(), opAck.messageUuid(), expired));
                }
                events.add(new Event(
                        EventKind.ALLOY_TRANSPORT_ACK_RX,
                        String.format(
                                Locale.US,
                                "lane=%s seq=%d expired=%s topic=%s kind=%s protClass=%s corr=%s",
                                lane.name,
                                ack.sequence,
                                expired,
                                opAck.topic(),
                                opAck.kind(),
                                opAck.protClass(),
                                opAck.corr())));
            }
            if (reachabilityProbe.onAcknowledgement(lane.name, ack.sequence)) {
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROBE_UPDATED,
                        "status=" + reachabilityProbe.status() + " seq=" + ack.sequence));
            }
            if (compatibilityCheckSequence >= 0L && ack.sequence == compatibilityCheckSequence) {
                compatibilityCheckAcknowledged = true;
                maybeAdvanceStage2Pacing(nowMs, outbound, events);
            }
            if (phoneSnapshotSequence >= 0L && ack.sequence == phoneSnapshotSequence) {
                phoneSnapshotAcknowledged = true;
                maybeAdvanceStage2Pacing(nowMs, outbound, events);
            }
            if (compatibilityConfigureSequence >= 0L && ack.sequence == compatibilityConfigureSequence) {
                compatibilityConfigureAcknowledged = true;
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            if (pairingModeNormalSequence >= 0L && ack.sequence == pairingModeNormalSequence) {
                pairingModeNormalAcknowledged = true;
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            if (pbBridgeNormalSequence >= 0L && ack.sequence == pbBridgeNormalSequence) {
                pbBridgeNormalAcknowledged = true;
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            if (activationSessionDataSequence >= 0L && ack.sequence == activationSessionDataSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PBBRIDGE_RX,
                        "Watch ACKed ActivationData leg=SESSION seq=" + ack.sequence));
            }
            if (activationFinalDataSequence >= 0L && ack.sequence == activationFinalDataSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PBBRIDGE_RX,
                        "Watch ACKed ActivationData leg=ACTIVATION seq=" + ack.sequence));
            }
            if (pushBuddyFinishedSequence >= 0L && ack.sequence == pushBuddyFinishedSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PBBRIDGE_RX,
                        "Watch ACKed PushBuddyFinished seq=" + ack.sequence));
            }
            if (updateSyncProgressSequence >= 0L && ack.sequence == updateSyncProgressSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PBBRIDGE_RX,
                        "Watch ACKed UpdateSyncProgress(1.0,3) seq=" + ack.sequence));
            }
            if (pairedSyncStartedSequence >= 0L && ack.sequence == pairedSyncStartedSequence) {
                pairedSyncStartedAcknowledged = true;
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch ACKed PairedSync initialSyncStarted seq=%d topic=%s",
                                ack.sequence,
                                pairedSyncStartedTopic != null ? pairedSyncStartedTopic : "unknown")));
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            if (pairedSyncCompletionSequence >= 0L && ack.sequence == pairedSyncCompletionSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch ACKed PairedSync initialSyncCompletion seq=%d topic=%s",
                                ack.sequence,
                                pairedSyncCompletionTopic != null ? pairedSyncCompletionTopic : "unknown")));
            }
            if (nanoPrefSyncCompletionSequence >= 0L && ack.sequence == nanoPrefSyncCompletionSequence) {
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch ACKed nanoprefsyncd past-initial-sync seq=%d topic=%s",
                                ack.sequence,
                                PairedSyncCodec.FALLBACK_SERVICE)));
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.AppAckMessage appAck) {
            String respId = appAck.peerResponseIdentifier;
            String correlatedTopic = (respId != null && !respId.isBlank())
                    ? outboundOperationalTopicByUuid.get(respId.toUpperCase(Locale.ROOT))
                    : null;
            String topic;
            if (correlatedTopic != null && (appAck.topic == null || appAck.topic.isBlank())) {
                topic = correlatedTopic;
            } else {
                topic = resolveIncomingTopic(lane, appAck, topicFallbackProtectionClass, outbound);
                if (correlatedTopic != null && !isOperationalAppTopic(topic)) {
                    topic = correlatedTopic;
                }
            }
            if (appAck.sequence != alreadyAckedSequence) {
                sendSocketPairAck(lane, appAck.sequence, outbound);
            }
            if (reachabilityProbe.onClientAcknowledgement(lane.name, topic, appAck.peerResponseIdentifier)) {
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROBE_UPDATED,
                        "status=" + reachabilityProbe.status() + " topic=" + topic));
            }
            boolean matchedPairedSync = false;
            if (respId != null && pairedSyncStartedUuid != null && pairedSyncStartedUuid.equalsIgnoreCase(respId)) {
                pairedSyncStartedAcknowledged = true;
                matchedPairedSync = true;
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch AppACKed PairedSync initialSyncStarted lane=%s topic=%s streamId=%d",
                                lane.name,
                                topic,
                                appAck.streamId)));
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            if (respId != null && pairedSyncCompletionUuid != null && pairedSyncCompletionUuid.equalsIgnoreCase(respId)) {
                pairedSyncCompletionAppAcked = true;
                matchedPairedSync = true;
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch AppACKed PairedSync initialSyncCompletion lane=%s topic=%s streamId=%d",
                                lane.name,
                                topic,
                                appAck.streamId)));
            }
            if (respId != null && nanoPrefSyncCompletionUuid != null && nanoPrefSyncCompletionUuid.equalsIgnoreCase(respId)) {
                nanoPrefSyncCompletionAppAcked = true;
                matchedPairedSync = true;
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch AppACKed nanoprefsyncd past-initial-sync lane=%s topic=%s streamId=%d",
                                lane.name,
                                topic,
                                appAck.streamId)));
            }
            boolean matchedOperational = respId != null
                    && !respId.isBlank()
                    && outboundOperationalTopicByUuid.containsKey(respId.toUpperCase(Locale.ROOT));
            if (!matchedPairedSync && !matchedOperational && PairedSyncCodec.isService(topic)) {
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_RX,
                        String.format(
                                Locale.US,
                                "Watch AppAck lane=%s topic=%s streamId=%d correlated=false",
                                lane.name,
                                topic,
                                appAck.streamId)));
            }
            if (isOperationalAppTopic(topic) && !matchedPairedSync) {
                events.add(new Event(
                        EventKind.ALLOY_APP_ACK_RX,
                        String.format(
                                Locale.US,
                                "lane=%s topic=%s streamId=%d corr=%s hasResponseId=%s",
                                lane.name,
                                topic,
                                appAck.streamId,
                                correlationPrefix(respId),
                                respId != null && !respId.isBlank())));
                if (respId != null && !respId.isBlank()) {
                    if (inboundAppAcks.size() >= MAX_QUEUED_INBOUND_APP_MESSAGES) {
                        inboundAppAcks.pollFirst();
                    }
                    inboundAppAcks.addLast(new InboundAppAck(topic, respId));
                }
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.ProtobufMessage pb) {
            String correlatedTopic = (pb.peerResponseIdentifier != null && !pb.peerResponseIdentifier.isBlank())
                    ? outboundOperationalTopicByUuid.get(pb.peerResponseIdentifier.toUpperCase(Locale.ROOT))
                    : null;
            String topic;
            if (correlatedTopic != null && (pb.response || pb.topic == null || pb.topic.isBlank())) {
                // Trust exact UUID correlation for replies / topic-less correlated frames before
                // a possibly-colliding stream-ID lookup; still feed inline-topic frames to serviceMap.
                if (pb.topic != null && !pb.topic.isBlank()) {
                    resolveIncomingTopic(lane, pb, topicFallbackProtectionClass, outbound);
                }
                topic = correlatedTopic;
            } else {
                topic = resolveIncomingTopic(lane, pb, topicFallbackProtectionClass, outbound);
                if (correlatedTopic != null && !isOperationalAppTopic(topic)) {
                    topic = correlatedTopic;
                }
            }
            sendAckAndOptionalAppAck(
                    lane, pb.sequence, pb.flags, pb.messageUuid, topic,
                    topicFallbackProtectionClass, otrProtectionClass, inboundPriority,
                    alreadyAckedSequence, nowMs, outbound, events);
            boolean unmatchedReply = pb.response && correlatedTopic == null && !isOperationalAppTopic(topic);
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "lane=%s topic=%s pbType=%d response=%s bytes=%d%s",
                            lane.name,
                            topic,
                            pb.protobufType,
                            pb.response,
                            pb.payload.length,
                            unmatchedReply
                                    ? " unmatchedReply=true peerResp=" + correlationPrefix(pb.peerResponseIdentifier)
                                    : "")));
            routeAlloyProtobuf(lane, topic, pb, inboundPriority, otrProtectionClass, nowMs, outbound, events);
            return;
        }
        if (message instanceof IdsSocketPairCodec.DataMessage data) {
            String correlatedTopic = (data.peerResponseIdentifier != null && !data.peerResponseIdentifier.isBlank())
                    ? outboundOperationalTopicByUuid.get(data.peerResponseIdentifier.toUpperCase(Locale.ROOT))
                    : null;
            String topic;
            if (correlatedTopic != null && (data.topic == null || data.topic.isBlank())) {
                topic = correlatedTopic;
            } else {
                topic = resolveIncomingTopic(lane, data, topicFallbackProtectionClass, outbound);
                if (correlatedTopic != null && !isOperationalAppTopic(topic)) {
                    topic = correlatedTopic;
                }
            }
            sendAckAndOptionalAppAck(
                    lane, data.sequence, data.flags, data.messageUuid, topic,
                    topicFallbackProtectionClass, otrProtectionClass, inboundPriority,
                    alreadyAckedSequence, nowMs, outbound, events);
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "lane=%s topic=%s cmd=0x%02X bytes=%d",
                            lane.name,
                            topic,
                            data.command,
                            data.payload.length)));
            routeAlloyDataMessage(lane, topic, data, inboundPriority, otrProtectionClass, nowMs, outbound, events);
            return;
        }
        if (message instanceof IdsSocketPairCodec.UnknownMessage unk) {
            handleUnknownSocketPairMessage(lane, unk, nowMs, outbound, events, depth);
        }
    }

    private void handleUnknownSocketPairMessage(
            DataLane lane,
            IdsSocketPairCodec.UnknownMessage unk,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events,
            int depth) {
        byte[] body = unk.copyBody();
        try {
            if (unk.command == SOCKETPAIR_CMD_OTR && body.length >= 8) {
                otrFramesRx++;
                int versionByte = body[0] & 0xFF;
                int version = versionByte & 0x0F;
                boolean shouldEncrypt = ((versionByte >>> 6) & 0x01) != 0;
                boolean encrypted = ((versionByte >>> 7) & 0x01) != 0;
                int prioByte = body[1] & 0xFF;
                int protectionClass = prioByte & 0x03;
                int priority = ((prioByte >>> 6) & 0x03) * 100;
                int streamId = readU16(body, 2);
                long seq = readU32(body, 4);
                byte[] payload = Arrays.copyOfRange(body, 8, body.length);
                lane.peerUsesPlaintextOtrEnvelope = true;
                lane.otrVersion = version;
                try {
                    if (!encrypted) {
                        String innerKind = classifyOtrPayload(payload);
                        events.add(new Event(
                                EventKind.SOCKETPAIR_OTR_RX,
                                String.format(
                                        Locale.US,
                                        "cmd=0x18(OTRMessage) lane=%s ver=%d enc=false shouldEnc=%s protClass=%s(%d) prio=%d streamId=%d seq=%d payloadBytes=%d inner=%s",
                                        lane.name,
                                        version,
                                        shouldEncrypt,
                                        protectionClassName(protectionClass),
                                        protectionClass,
                                        priority,
                                        streamId,
                                        seq,
                                        payload.length,
                                        innerKind)));
                        dispatchPlaintextOtrPayload(
                                lane, payload, seq,
                                false,
                                isValidProtectionClass(protectionClass) ? protectionClass : -1,
                                priority > 0 ? priority : -1,
                                true, version,
                                nowMs, outbound, events, depth);
                    } else {
                        otrEncryptedFramesRx++;
                        handleEncryptedOtrFrame(
                                lane, version, shouldEncrypt, protectionClass, priority,
                                streamId, seq, payload, nowMs, outbound, events, depth);
                    }
                } finally {
                    Arrays.fill(payload, (byte) 0);
                }
                return;
            }
            if (unk.command == SOCKETPAIR_CMD_OTR_ENCRYPTED && body.length >= 10) {
                otrFramesRx++;
                int versionByte = body[0] & 0xFF;
                int version = versionByte & 0x7F;
                boolean encrypted = ((versionByte >>> 7) & 0x01) != 0;
                boolean fileTransfer = (body[1] & 0xFF) != 0;
                int streamId = readU16(body, 2);
                int priority = readU16(body, 4);
                long seq = readU32(body, 6);
                byte[] payload = Arrays.copyOfRange(body, 10, body.length);
                try {
                    String innerKind = classifyOtrPayload(payload);
                    events.add(new Event(
                            EventKind.SOCKETPAIR_OTR_RX,
                            String.format(
                                    Locale.US,
                                    "cmd=0x17(OTREncryptedMessage) lane=%s ver=%d enc=%s fileTransfer=%s streamId=%d prio=%d seq=%d payloadBytes=%d inner=%s",
                                    lane.name,
                                    version,
                                    encrypted,
                                    fileTransfer,
                                    streamId,
                                    priority,
                                    seq,
                                    payload.length,
                                    innerKind)));
                    if (!encrypted) {
                        dispatchPlaintextOtrPayload(
                                lane, payload, seq,
                                false,
                                -1,
                                priority > 0 ? priority : -1,
                                false, 0,
                                nowMs, outbound, events, depth);
                    }
                } finally {
                    Arrays.fill(payload, (byte) 0);
                }
                return;
            }
            unknownSocketPairFramesRx++;
            String cmdName = socketPairCommandName(unk.command);
            long parsedCommonSeq = -1L;
            String detail = "";
            if (unk.command == SOCKETPAIR_CMD_ENCRYPTED && body.length >= 4) {
                long seq = readU32(body, 0);
                detail = String.format(Locale.US, " seq=%d payloadBytes=%d", seq, body.length - 4);
            } else if (isDataSubclassSocketPairCommand(unk.command) && body.length >= 15) {
                long seq = readU32(body, 0);
                int streamId = readU16(body, 4);
                int flags = body[6] & 0xFF;
                parsedCommonSeq = seq;
                String topic = tryExtractCommonTopic(body);
                detail = String.format(
                        Locale.US,
                        " seq=%d streamId=%d flags=0x%02X topic=%s",
                        seq,
                        streamId,
                        flags,
                        topic != null ? topic : "none");
            }
            events.add(new Event(
                    EventKind.SOCKETPAIR_UNKNOWN_RX,
                    String.format(
                            Locale.US,
                            "lane=%s cmd=0x%02X(%s) bodyBytes=%d%s; payload bytes logged=false",
                            lane.name,
                            unk.command,
                            cmdName,
                            body.length,
                            detail)));
            if (unk.command == SOCKETPAIR_CMD_ERROR && parsedCommonSeq >= 0L) {
                sendSocketPairAck(lane, parsedCommonSeq, outbound);
            }
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    private void onDataLaneReady(
            DataLane lane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (!lane.peerUsesPlaintextOtrEnvelope
                && lane.isUnifiedNonIpsec()
                && peerHello != null
                && "5".equals(peerHello.controlChannelVersion)
                && (peerHello.capabilityFlags & 0x02L) != 0L) {
            lane.peerUsesPlaintextOtrEnvelope = true;
            lane.otrVersion = 1;
        }
        boolean unifiedUrgent = lane.isUnifiedNonIpsec() && lane.isUrgent();
        if (lane.isClassD() || unifiedUrgent) {
            classDReady = true;
            if (reachabilityProbe.start()) {
                NanoRegistryClassDCodec.PingRequest ping = reachabilityProbe.request();
                try {
                    long seq = nextSocketPairSequence++;
                    String msgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                    int flags = IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE
                            | IdsSocketPairCodec.FLAG_WANTS_APP_ACK;
                    sendAlloyProtobuf(
                            lane,
                            NanoRegistryClassDCodec.SERVICE,
                            seq,
                            flags,
                            null,
                            msgUuid,
                            ping.protobufType(),
                            false,
                            NanoRegistryClassDCodec.encode(ping),
                            outbound);
                    reachabilityProbe.onQueued(seq, msgUuid);
                    events.add(new Event(
                            EventKind.NANOREGISTRY_PROBE_UPDATED,
                            "status=" + reachabilityProbe.status() + " lane=" + lane.name));
                } finally {
                    ping.destroy();
                }
            }
            if (!reconnectMode && peerHello != null && !compatibilityCheckSent) {
                compatibilityCheckSent = true;
                compatibilityCheckSequence = sendCompatibilityState(
                        lane, NanoRegistryClassDCodec.COMPATIBILITY_STATE_CHECK, outbound, events);
            }
        }
        if (lane.isClassC() || unifiedUrgent) {
            classCReady = true;
            if (classCReadyAtMs < 0L) {
                classCReadyAtMs = nowMs;
            }
            if (!unifiedUrgent) {
                // Separate Class-C lane: already isolated in time from Class-D Handshake.
                if (!phoneSnapshotSent) {
                    phoneSnapshotSent = true;
                    phoneSnapshotSentAtMs = nowMs;
                    phonePropertyRequestSent = true;
                    sendPhonePropertyRequest(lane, outbound, events);
                    phoneSnapshotSequence = sendPhonePropertiesSnapshot(lane, null, nowMs, outbound, events);
                }
            } else if (reconnectMode || !compatibilityCheckSent) {
                // Reconnect or pre-Hello unified lane: pace snapshot on short timer in pollTimers.
                maybeAdvanceStage2Pacing(nowMs, outbound, events);
            }
            // On fresh unified Urgent lane, phone snapshot waits for CHECK ACK or fallback timer
            // so Ping + CHECK + ~1.2 KiB snapshot do not collide in one ERTM transmit window.
        }
    }

    private void maybeAdvanceStage2Pacing(
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (!classCReady) {
            return;
        }
        DataLane classCLane = findReadyClassCLane();
        if (classCLane == null) {
            return;
        }
        boolean checkCleared = !compatibilityCheckSent
                || compatibilityCheckAcknowledged
                || (classCReadyAtMs >= 0L && (nowMs - classCReadyAtMs) >= PHONE_SNAPSHOT_PACING_FALLBACK_MS);
        if (!phoneSnapshotSent && checkCleared) {
            phoneSnapshotSent = true;
            phoneSnapshotSentAtMs = nowMs;
            phoneSnapshotSequence = sendPhonePropertiesSnapshot(classCLane, null, nowMs, outbound, events);
            if (!deviceInfoRequestSent && peerHello != null && peerHello.pairingProtocolVersion >= 3L) {
                DataLane classDLane = findReadyClassDLane();
                if (classDLane != null) {
                    sendIdsDeviceInfoRequest(classDLane, outbound, events);
                }
            }
        }
        boolean snapshotCleared = phoneSnapshotSent
                && (phoneSnapshotAcknowledged
                || (phoneSnapshotSentAtMs >= 0L
                && (nowMs - phoneSnapshotSentAtMs) >= PROPERTY_REQUEST_PACING_FALLBACK_MS));
        if (!phonePropertyRequestSent && !watchPropertiesReceived && snapshotCleared) {
            phonePropertyRequestSent = true;
            sendPhonePropertyRequest(classCLane, outbound, events);
        }
    }

    private void routeAlloyProtobuf(
            DataLane lane,
            String topic,
            IdsSocketPairCodec.ProtobufMessage pb,
            int inboundPriority,
            int otrProtectionClass,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (NanoRegistryClassDCodec.SERVICE.equals(topic)) {
            if (pb.protobufType == NanoRegistryClassDCodec.TYPE_PING && pb.response) {
                try {
                    if (reachabilityProbe.onResponse(topic, pb.protobufType, true, pb.peerResponseIdentifier, pb.payload)) {
                        events.add(new Event(
                                EventKind.NANOREGISTRY_PROBE_UPDATED,
                                "status=" + reachabilityProbe.status()));
                    }
                } catch (IllegalArgumentException ignored) {
                }
            } else if (pb.protobufType == NanoRegistryClassDCodec.TYPE_PING && !pb.response) {
                double refSeconds = currentAppleReferenceSeconds();
                NanoRegistryClassDCodec.PingResponse pong = new NanoRegistryClassDCodec.PingResponse(refSeconds, null);
                try {
                    sendAlloyProtobuf(
                            lane,
                            NanoRegistryClassDCodec.SERVICE,
                            nextSocketPairSequence++,
                            0,
                            pb.messageUuid,
                            UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                            NanoRegistryClassDCodec.TYPE_PING,
                            true,
                            NanoRegistryClassDCodec.encode(pong),
                            outbound);
                } finally {
                    pong.destroy();
                }
            } else if (pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && pb.response) {
                try {
                    NanoRegistryClassDCodec.PairingModeResponse resp =
                            NanoRegistryClassDCodec.decodePairingModeResponse(pb.payload);
                    try {
                        events.add(new Event(
                                EventKind.NANOREGISTRY_COMPATIBILITY_RX,
                                String.format(
                                        Locale.US,
                                        "PairingModeResponse success=%s",
                                        resp.success)));
                        if (compatibilityCheckSent && !compatibilityCheckAcknowledged) {
                            compatibilityCheckAcknowledged = true;
                            maybeAdvanceStage2Pacing(nowMs, outbound, events);
                        }
                        if (compatibilityConfigureSent && !compatibilityConfigureAcknowledged) {
                            compatibilityConfigureAcknowledged = true;
                            maybeAdvanceStage3(nowMs, outbound, events);
                        }
                    } finally {
                        resp.destroy();
                    }
                } catch (IllegalArgumentException malformed) {
                    events.add(new Event(
                            EventKind.NANOREGISTRY_COMPATIBILITY_RX,
                            "PairingModeResponse decode skipped: " + safeExceptionReason(malformed)));
                }
            } else if (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                    || (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && pb.response)) {
                handleInboundWatchProperties(pb.protobufType, pb.response, pb.payload, nowMs, outbound, events);
            }
            return;
        }
        if (NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(topic)) {
            if (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && !pb.response) {
                phoneSnapshotSent = true;
                phoneSnapshotSentAtMs = nowMs;
                sendPhonePropertiesSnapshot(lane, pb.messageUuid, nowMs, outbound, events);
            } else if (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                    || (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && pb.response)) {
                handleInboundWatchProperties(pb.protobufType, pb.response, pb.payload, nowMs, outbound, events);
            }
            return;
        }
        if (PbBridgeCodec.SERVICE.equals(topic)) {
            handleInboundPbBridge(lane, pb, nowMs, outbound, events);
            return;
        }
        if (PairedSyncCodec.isService(topic)) {
            pairedSyncCapability.observeInboundService(topic);
            if (PairedSyncCodec.isInboundUserDefaults(pb.protobufType) && !pb.response) {
                handleInboundPairedSync(pb.payload, nowMs, outbound, events);
            }
            enqueueInboundAppMessage(new InboundAppMessage(
                    topic,
                    false,
                    pb.protobufType,
                    pb.response,
                    pb.peerResponseIdentifier,
                    pb.messageUuid,
                    pb.streamId,
                    pb.flags,
                    lane != null ? lane.name : null,
                    resolveInboundPriority(lane, inboundPriority),
                    otrProtectionClass,
                    pb.payload));
            return;
        }
        if (IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(topic)
                || NanoSystemSettingsDiagnostics.TOPIC.equals(topic)
                || NSURL_SESSION_PROXY_TOPIC.equals(topic)
                || isHealthSyncTopic(topic)) {
            enqueueInboundAppMessage(new InboundAppMessage(
                    topic,
                    false,
                    pb.protobufType,
                    pb.response,
                    pb.peerResponseIdentifier,
                    pb.messageUuid,
                    pb.streamId,
                    pb.flags,
                    lane != null ? lane.name : null,
                    resolveInboundPriority(lane, inboundPriority),
                    otrProtectionClass,
                    pb.payload));
        }
    }

    private void routeAlloyDataMessage(
            DataLane lane,
            String topic,
            IdsSocketPairCodec.DataMessage data,
            int inboundPriority,
            int otrProtectionClass,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (topic == null || data.payload == null || data.payload.length == 0) {
            return;
        }
        if (IdsDeviceInfoExchange.TOPIC.equals(topic)) {
            handleInboundIdsCredentialsData(lane, data.payload, nowMs, outbound, events);
            return;
        }
        if (topic.contains("timesync")) {
            handleInboundTimeSyncData(lane, topic, data.payload, nowMs, outbound, events);
            return;
        }
        if (NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(topic)
                || NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(topic)) {
            handleInboundWatchPropertiesDataMessage(data.payload, nowMs, outbound, events);
            return;
        }
        if (SoftwareUpdateCodec.TOPIC.equals(topic) || isHealthSyncTopic(topic)) {
            enqueueInboundAppMessage(new InboundAppMessage(
                    topic,
                    true,
                    0,
                    data.peerResponseIdentifier != null,
                    data.peerResponseIdentifier,
                    data.messageUuid,
                    data.streamId,
                    data.flags,
                    lane != null ? lane.name : null,
                    resolveInboundPriority(lane, inboundPriority),
                    otrProtectionClass,
                    data.payload));
        }
    }

    private static boolean isHealthSyncTopic(String topic) {
        return IdsApplicationRoute.HEALTH_SYNC_SERVICE.equals(topic)
                || (topic != null && topic.startsWith("com.apple.private.alloy.health.sync"));
    }

    private static boolean isOperationalAppTopic(String topic) {
        return SoftwareUpdateCodec.TOPIC.equals(topic)
                || isHealthSyncTopic(topic)
                || IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(topic)
                || NanoSystemSettingsDiagnostics.TOPIC.equals(topic)
                || PairedSyncCodec.isService(topic)
                || NSURL_SESSION_PROXY_TOPIC.equals(topic);
    }

    private static String correlationPrefix(String msgUuid) {
        if (msgUuid == null || msgUuid.isBlank()) {
            return "none";
        }
        String normalized = msgUuid.toUpperCase(Locale.ROOT);
        return normalized.length() >= 8 ? normalized.substring(0, 8) : normalized;
    }

    private void recordOutboundOperational(
            long sequence,
            String msgUuid,
            String topic,
            String kind,
            String protClass,
            String corr) {
        if (!isOperationalAppTopic(topic)) {
            return;
        }
        if (msgUuid != null && !msgUuid.isBlank()) {
            if (outboundOperationalTopicByUuid.size() >= MAX_OUTBOUND_OPERATIONAL_UUID_CORRELATIONS) {
                String oldest = outboundOperationalTopicByUuid.keySet().iterator().next();
                outboundOperationalTopicByUuid.remove(oldest);
            }
            outboundOperationalTopicByUuid.put(msgUuid.toUpperCase(Locale.ROOT), topic);
        }
        if (outboundOperationalBySeq.size() >= MAX_OUTBOUND_OPERATIONAL_UUID_CORRELATIONS) {
            Long oldestSeq = outboundOperationalBySeq.keySet().iterator().next();
            outboundOperationalBySeq.remove(oldestSeq);
        }
        String normalizedMsgUuid = (msgUuid != null && !msgUuid.isBlank())
                ? msgUuid.toUpperCase(Locale.ROOT)
                : null;
        outboundOperationalBySeq.put(
                sequence,
                new OutboundOperationalMeta(topic, kind, protClass, corr, normalizedMsgUuid));
    }

    private void enqueueInboundAppMessage(InboundAppMessage msg) {
        if (inboundAppMessages.size() >= MAX_QUEUED_INBOUND_APP_MESSAGES) {
            InboundAppMessage evicted = inboundAppMessages.pollFirst();
            if (evicted != null) {
                evicted.close();
            }
        }
        inboundAppMessages.addLast(msg);
    }

    private void handleInboundWatchPropertiesDataMessage(
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        int[] offsets = new int[]{0, 2, 3};
        for (int offset : offsets) {
            if (payload.length <= offset) {
                continue;
            }
            byte[] slice = offset == 0 ? payload : Arrays.copyOfRange(payload, offset, payload.length);
            try {
                try {
                    NanoRegistryPropertyCodec.PropertiesChanged changed =
                            NanoRegistryPropertyCodec.decodePropertiesChanged(slice);
                    try {
                        consumeDecodedWatchProperties(changed.properties, changed.thisIsAllOfThem, nowMs, outbound, events);
                        return;
                    } finally {
                        changed.destroy();
                    }
                } catch (IllegalArgumentException ignoredChanged) {
                    // Try PropertyResponse variant next.
                }
                try {
                    NanoRegistryPropertyCodec.PropertyResponse response =
                            NanoRegistryPropertyCodec.decodePropertyResponse(slice);
                    try {
                        consumeDecodedWatchProperties(response.properties, false, nowMs, outbound, events);
                        return;
                    } finally {
                        response.destroy();
                    }
                } catch (IllegalArgumentException ignoredResp) {
                    // Keep scanning prefix offsets.
                }
            } finally {
                if (offset != 0) {
                    Arrays.fill(slice, (byte) 0);
                }
            }
        }
    }

    private void handleInboundWatchProperties(
            int protobufType,
            boolean isResponse,
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        try {
            NanoRegistryPropertyCodec.ApplicationMessage decoded =
                    protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                            ? NanoRegistryPropertyCodec.decodePropertiesChanged(payload)
                            : NanoRegistryPropertyCodec.decodePropertyResponse(payload);
            try {
                List<NanoRegistryPropertyCodec.Property> props =
                        decoded instanceof NanoRegistryPropertyCodec.PropertiesChanged changed
                                ? changed.properties
                                : decoded instanceof NanoRegistryPropertyCodec.PropertyResponse resp
                                        ? resp.properties
                                        : List.of();
                boolean full = decoded instanceof NanoRegistryPropertyCodec.PropertiesChanged changed
                        && changed.thisIsAllOfThem;
                consumeDecodedWatchProperties(props, full, nowMs, outbound, events);
            } finally {
                decoded.destroy();
            }
        } catch (IllegalArgumentException malformed) {
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_RX,
                    "Class-C NanoRegistry decode skipped: " + safeExceptionReason(malformed)));
        }
    }

    private void consumeDecodedWatchProperties(
            List<NanoRegistryPropertyCodec.Property> props,
            boolean full,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        String watchProduct = null;
        String watchBuild = null;
        boolean newlyObservedIsSetup = false;
        NanoRegistryPropertyCodec.PropertyValue langsValue = null;
        NanoRegistryPropertyCodec.PropertyValue localeValue = null;
        NanoRegistryPropertyCodec.PropertyValue capabilitiesValue = null;
        boolean sawCapabilitiesProperty = false;
        for (NanoRegistryPropertyCodec.Property prop : props) {
            if (prop == null) {
                continue;
            }
            if (PairedSyncCapabilityState.PROPERTY_NAME.equals(prop.name)) {
                sawCapabilitiesProperty = true;
                capabilitiesValue = prop.value;
                continue;
            }
            if (prop.value == null) {
                continue;
            }
            if ("productType".equals(prop.name) && prop.value.stringValue != null) {
                watchProduct = prop.value.stringValue;
            } else if ("systemBuildVersion".equals(prop.name) && prop.value.stringValue != null) {
                watchBuild = prop.value.stringValue;
            } else if ("preferredLanguages".equals(prop.name)) {
                langsValue = prop.value;
            } else if ("currentUserLocale".equals(prop.name)) {
                localeValue = prop.value;
            } else if ("isSetup".equals(prop.name)
                    && !prop.value.isError
                    && (!prop.value.hasIsSet || prop.value.isSet)
                    && prop.value.numberValue != null
                    && Boolean.TRUE.equals(prop.value.numberValue.boolValue)
                    && !watchIsSetupObserved) {
                watchIsSetupObserved = true;
                newlyObservedIsSetup = true;
            }
        }
        observeWatchCapabilities(sawCapabilitiesProperty, capabilitiesValue, full);
        if (langsValue != null && localeValue != null) {
            try {
                WatchLocaleSnapshot snap = WatchLocaleSnapshot.fromProperties(langsValue, localeValue);
                observedWatchLanguages = snap.languages();
                observedWatchLocale = snap.locale();
            } catch (IllegalArgumentException ignored) {
                // Keep safe fallback if legacy watchOS encodes locale differently.
            }
        }
        if (watchProduct != null && !watchProduct.isBlank()) {
            observedWatchProductType = watchProduct;
        }
        if (watchBuild != null && !watchBuild.isBlank()) {
            observedWatchBuildVersion = watchBuild;
        }
        watchPropertiesReceived = true;
        events.add(new Event(
                EventKind.NANOREGISTRY_WATCH_PROPERTIES_RX,
                String.format(
                        Locale.US,
                        "count=%d full=%s productType=%s build=%s locale=%s isSetup=%s pairedSyncCap=%s pairedSyncTopic=%s",
                        props.size(),
                        full,
                        watchProduct != null ? watchProduct : "unknown",
                        watchBuild != null ? watchBuild : "unknown",
                        observedWatchLocale != null ? observedWatchLocale : "unknown",
                        watchIsSetupObserved,
                        pairedSyncCapability.status(),
                        pairedSyncCapability.requireService())));
        if (newlyObservedIsSetup) {
            events.add(new Event(
                    EventKind.STAGE3_IS_SETUP_OBSERVED,
                    "Watch reported NanoRegistry isSetup=true"));
        }
        if (!phoneSnapshotSent) {
            compatibilityCheckAcknowledged = true;
            maybeAdvanceStage2Pacing(nowMs, outbound, events);
        }
        if (!reconnectMode && !compatibilityConfigureSent && peerHello != null) {
            DataLane classDLane = findReadyClassDLane();
            if (classDLane != null) {
                compatibilityConfigureSent = true;
                compatibilityConfigureSentAtMs = nowMs;
                compatibilityConfigureSequence = sendCompatibilityState(
                        classDLane,
                        NanoRegistryClassDCodec.COMPATIBILITY_STATE_CONFIGURE,
                        outbound,
                        events);
            }
        } else if (reconnectMode && resumePostActivationSync) {
            maybeAdvanceStage3(nowMs, outbound, events);
        }
    }

    /**
     * Inspects NanoRegistry {@code capabilities} to determine whether the Watch supports
     * {@code 36A0EB23-E045-4E99-9D71-8FB9A853ADA7} (Apple's {@code nanoprefsyncd} gate for
     * {@code com.apple.private.alloy.preferencessync.pairedsync}). Supports both canonical
     * full-UUID sets and legacy {@code NRMiniUUIDSet} packed 4-byte capability IDs without
     * throwing on unrecognized legacy shapes; watchOS 5.3 predates {@code 36A0EB23} and
     * resolves cleanly to {@code ABSENT} -> {@code com.apple.private.alloy.preferencessync}.
     */
    private void observeWatchCapabilities(
            boolean sawCapabilitiesProperty,
            NanoRegistryPropertyCodec.PropertyValue value,
            boolean fullSnapshot) {
        if (!sawCapabilitiesProperty) {
            if (fullSnapshot && pairedSyncCapability.status() == PairedSyncCapabilityState.Status.UNKNOWN) {
                pairedSyncCapability.setStatus(PairedSyncCapabilityState.Status.ABSENT);
            }
            return;
        }
        if (value == null || value.isError) {
            pairedSyncCapability.setStatus(PairedSyncCapabilityState.Status.ABSENT);
            return;
        }
        if (value.hasIsMiniUuidSet && value.isMiniUuidSet) {
            boolean found = containsPairedSyncMiniUuid(value.dataValue);
            pairedSyncCapability.setStatus(found
                    ? PairedSyncCapabilityState.Status.PRESENT
                    : PairedSyncCapabilityState.Status.ABSENT);
            return;
        }
        try {
            boolean found = NanoRegistryUuidSetCodec.decode(value)
                    .contains("36a0eb23-e045-4e99-9d71-8fb9a853ada7");
            pairedSyncCapability.setStatus(found
                    ? PairedSyncCapabilityState.Status.PRESENT
                    : PairedSyncCapabilityState.Status.ABSENT);
        } catch (IllegalArgumentException legacyOrNonCanonical) {
            if (value.dataValue != null && containsPairedSyncMiniUuid(value.dataValue)) {
                pairedSyncCapability.setStatus(PairedSyncCapabilityState.Status.PRESENT);
            } else {
                pairedSyncCapability.setStatus(PairedSyncCapabilityState.Status.ABSENT);
            }
        }
    }

    private static boolean containsPairedSyncMiniUuid(byte[] data) {
        if (data == null || data.length < 4 || (data.length % 4) != 0) {
            return false;
        }
        for (int i = 0; i <= data.length - 4; i += 4) {
            int b0 = data[i] & 0xFF;
            int b1 = data[i + 1] & 0xFF;
            int b2 = data[i + 2] & 0xFF;
            int b3 = data[i + 3] & 0xFF;
            // Big-endian UUID prefix (36 a0 eb 23) as stored by NRMiniUUIDSet initWithUUIDSet:
            // or little-endian raw capability constant (0x36a0eb23 -> 23 eb a0 36).
            if ((b0 == 0x36 && b1 == 0xA0 && b2 == 0xEB && b3 == 0x23)
                    || (b0 == 0x23 && b1 == 0xEB && b2 == 0xA0 && b3 == 0x36)) {
                return true;
            }
        }
        return false;
    }

    // ---- Stage 3: IDS Device Info & Remote Accounts (com.apple.private.alloy.idscredentials) ----

    private void sendIdsDeviceInfoRequest(
            DataLane lane,
            List<byte[]> outbound,
            List<Event> events) {
        if (deviceInfoRequestSent) {
            return;
        }
        deviceInfoRequestSent = true;
        deviceInfoRequestId = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        byte[] payload = AppleBinaryPropertyList.encode(Map.of(
                "command", IdsDeviceInfoExchange.REQUEST_DEVICE_INFO,
                "unique-id", deviceInfoRequestId));
        try {
            sendAlloyData(lane, IdsDeviceInfoExchange.TOPIC, payload, outbound);
            events.add(new Event(
                    EventKind.IDS_DEVICE_INFO_TX,
                    "Sent idscredentials REQUEST_DEVICE_INFO (cmd=11)"));
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private void handleInboundIdsCredentialsData(
            DataLane lane,
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        Object decoded = null;
        try {
            decoded = AppleBinaryPropertyList.decode(payload);
            if (!(decoded instanceof Map<?, ?> map) || !(map.get("command") instanceof Number cmdNum)) {
                events.add(new Event(EventKind.IDS_DEVICE_INFO_RX, "Non-command idscredentials payload ignored"));
                return;
            }
            long cmd = cmdNum.longValue();
            if (cmd == IdsDeviceInfoExchange.REQUEST_DEVICE_INFO) {
                Object uidObj = map.get("unique-id");
                if (!(uidObj instanceof String uniqueId) || uniqueId.isBlank()) {
                    return;
                }
                byte[] reply = buildLegacyDeviceInfoResponse(uniqueId);
                try {
                    sendAlloyData(lane, IdsDeviceInfoExchange.TOPIC, reply, outbound);
                    localDeviceInfoSent = true;
                    events.add(new Event(
                            EventKind.IDS_DEVICE_INFO_TX,
                            "Answered idscredentials REQUEST_DEVICE_INFO (cmd=12); keys logged=false"));
                } finally {
                    Arrays.fill(reply, (byte) 0);
                }
                if (!deviceInfoRequestSent) {
                    sendIdsDeviceInfoRequest(lane, outbound, events);
                }
                return;
            }
            if (cmd == IdsDeviceInfoExchange.RESPONSE_DEVICE_INFO) {
                boolean success = Boolean.TRUE.equals(map.get("success"))
                        || (!map.containsKey("success") && map.containsKey("encryption-key"));
                boolean capturedClassD = false;
                boolean capturedClassC = false;
                boolean capturedClassA = false;
                if (success) {
                    peerDeviceInfoReceived = true;
                    if (map.get("identifier") instanceof String peerId && !peerId.isBlank()) {
                        try {
                            observedPeerIdsDeviceId = IdsDeviceIdentifier.canonical(peerId);
                        } catch (IllegalArgumentException ignored) {
                            // Keep previously observed peer identifier if legacy format differs.
                        }
                    }
                    byte[] dKey = decodePeerMpPublicKeyOrNull(map.get("encryption-key"));
                    if (dKey != null) {
                        if (peerClassDPublicKey != null) {
                            Arrays.fill(peerClassDPublicKey, (byte) 0);
                        }
                        peerClassDPublicKey = dKey;
                        capturedClassD = true;
                    }
                    byte[] cKey = decodePeerMpPublicKeyOrNull(map.get("encryption-class-c-key"));
                    if (cKey != null) {
                        if (peerClassCPublicKey != null) {
                            Arrays.fill(peerClassCPublicKey, (byte) 0);
                        }
                        peerClassCPublicKey = cKey;
                        capturedClassC = true;
                    }
                    byte[] aKey = decodePeerMpPublicKeyOrNull(map.get("encryption-class-a-key"));
                    if (aKey != null) {
                        if (peerClassAPublicKey != null) {
                            Arrays.fill(peerClassAPublicKey, (byte) 0);
                        }
                        peerClassAPublicKey = aKey;
                        capturedClassA = true;
                    }
                }
                events.add(new Event(
                        EventKind.IDS_DEVICE_INFO_RX,
                        String.format(
                                Locale.US,
                                "Received idscredentials RESPONSE_DEVICE_INFO (cmd=12) success=%s hasClassD=%s hasClassC=%s hasClassA=%s; keys logged=false",
                                success,
                                capturedClassD,
                                capturedClassC,
                                capturedClassA)));
                return;
            }
            if (cmd == IdsRemoteAccountExchange.FETCH_REQUEST || cmd == IdsRemoteAccountExchange.SYNC_REQUEST) {
                try (IdsRemoteAccountExchange.Reply accountReply = IdsRemoteAccountExchange.accept(payload)) {
                    if (accountReply != null) {
                        sendAlloyData(lane, IdsDeviceInfoExchange.TOPIC, accountReply.payload, outbound);
                        events.add(new Event(
                                EventKind.IDS_DEVICE_INFO_TX,
                                "Answered idscredentials account RPC cmd=" + accountReply.command
                                        + " (" + accountReply.summary + ")"));
                    }
                }
            }
        } catch (RuntimeException malformed) {
            events.add(new Event(
                    EventKind.IDS_DEVICE_INFO_RX,
                    "idscredentials decode skipped: " + safeExceptionReason(malformed)));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static byte[] decodePeerMpPublicKeyOrNull(Object value) {
        byte[] key = null;
        try {
            if (value instanceof byte[] bytes) {
                key = bytes.clone();
            } else if (value instanceof String text && text.length() <= 8192) {
                key = java.util.Base64.getDecoder().decode(text);
            } else {
                return null;
            }
            IdsMessageProtectionIdentity.validatePublic(key);
            byte[] validated = key;
            key = null;
            return validated;
        } catch (RuntimeException invalid) {
            return null;
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    private byte[] buildLegacyDeviceInfoResponse(String correlationUniqueId) {
        byte[] bundle = ensureLocalIdsPublicBundle();
        Map<String, byte[]> localKeys = IdsMessageProtectionIdentity.parsePublicBundle(bundle);
        IdsControlChannelCodec.HelloMessage companion = buildPeerCompatibleHello(peerHello);
        try {
            String localId = localIdsDeviceUuid.toString().toUpperCase(Locale.ROOT);
            Map<String, String> privateData = new LinkedHashMap<>(
                    IosCompanionProfile26_6.idsPrivateDeviceData(localId));
            privateData.put("pn", companion.productName);
            privateData.put("pv", companion.productVersion);
            privateData.put("pb", companion.productBuildVersion);
            Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("command", IdsDeviceInfoExchange.RESPONSE_DEVICE_INFO);
            reply.put("unique-id", correlationUniqueId);
            reply.put("identifier", localId);
            reply.put("encryption-key", localKeys.get("D"));
            reply.put("encryption-class-a-key", localKeys.get("A"));
            reply.put("encryption-class-c-key", localKeys.get("C"));
            reply.put("success", true);
            reply.put("private-device-data", privateData);
            reply.put("device-name", IosCompanionProfile26_6.DEVICE_NAME);
            reply.put("hardware-version", companion.model);
            return AppleBinaryPropertyList.encode(reply);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(localKeys);
            companion.destroy();
        }
    }

    private byte[] ensureLocalIdsPublicBundle() {
        if (localIdsPublicBundle != null) {
            return localIdsPublicBundle;
        }
        if (ephemeralMessageProtection == null) {
            ephemeralMessageProtection = IdsMessageProtectionIdentity.generate(random);
        }
        localIdsPublicBundle = ephemeralMessageProtection.publicBundle();
        return localIdsPublicBundle;
    }

    // ---- Stage 3: TimeSync (com.apple.private.alloy.timesync) ----

    private void handleInboundTimeSyncData(
            DataLane lane,
            String topic,
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        int msgType = TimeSyncLinkCodec.messageType(payload);
        events.add(new Event(
                EventKind.TIMESYNC_RX,
                String.format(Locale.US, "topic=%s kTMLSLinkMsgKey=%d bytes=%d", topic, msgType, payload.length)));
        try {
            if (msgType == TimeSyncLinkCodec.MSG_REQUEST_STATE) {
                if (lastTimeSyncStateReplyMs != Long.MIN_VALUE
                        && (nowMs - lastTimeSyncStateReplyMs) < TIMESYNC_STATE_DEBOUNCE_MS) {
                    events.add(new Event(
                            EventKind.TIMESYNC_TX,
                            "Debounced duplicate kTMLSLinkMsgKey=6 within 1000ms"));
                    return;
                }
                lastTimeSyncStateReplyMs = nowMs;
                String tzId = TimeZone.getDefault().getID();
                byte[][] replies = new byte[][]{
                        TimeSyncLinkCodec.automaticTimeEnabled(),
                        TimeSyncLinkCodec.requestAcknowledgement(),
                        TimeSyncLinkCodec.sourceAndTimeZone(tzId)
                };
                for (byte[] reply : replies) {
                    try {
                        sendAlloyData(lane, topic, reply, outbound);
                    } finally {
                        Arrays.fill(reply, (byte) 0);
                    }
                }
                events.add(new Event(
                        EventKind.TIMESYNC_TX,
                        "Answered kTMLSLinkMsgKey=6 with msg=12,7,4 tz=" + tzId));
            } else if (msgType == TimeSyncLinkCodec.MSG_CONVERT_BT_TIME) {
                byte[][] replies = TimeSyncLinkCodec.clockConversionResponses(
                        payload, System.currentTimeMillis(), System.nanoTime());
                for (byte[] reply : replies) {
                    try {
                        sendAlloyData(lane, topic, reply, outbound);
                    } finally {
                        Arrays.fill(reply, (byte) 0);
                    }
                }
                events.add(new Event(
                        EventKind.TIMESYNC_TX,
                        "Answered kTMLSLinkMsgKey=8 with msg=9,1 wallClock"));
            }
        } catch (IllegalArgumentException malformed) {
            events.add(new Event(
                    EventKind.TIMESYNC_RX,
                    "TimeSync reply skipped: " + safeExceptionReason(malformed)));
        }
    }

    // ---- Stage 3: PBBridge + Albert Activation + PairedSync ----

    private void maybeAdvanceStage3(
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (reconnectMode) {
            if (!resumePostActivationSync || pairedSyncCompletionSent) {
                return;
            }
            DataLane classDLane = findReadyClassDLane();
            DataLane classCLane = findReadyClassCLane();
            if (classDLane == null || classCLane == null || !phoneSnapshotSent) {
                return;
            }
            boolean readyToResume = watchPropertiesReceived
                    || (classCReadyAtMs >= 0L && (nowMs - classCReadyAtMs) >= RESUME_SYNC_WAIT_PROPERTIES_MS);
            if (!readyToResume) {
                return;
            }
            if (!pairedSyncStartedSent) {
                pairedSyncStartedSent = true;
                pairedSyncStartedSentAtMs = nowMs;
                sendPairedSyncStarted(classCLane, classDLane, outbound, events);
                return;
            }
            boolean startedSettled = pairedSyncStartedAcknowledged
                    || (pairedSyncStartedSentAtMs >= 0L
                    && (nowMs - pairedSyncStartedSentAtMs) >= RESUME_SYNC_START_TO_COMPLETION_FALLBACK_MS);
            if (startedSettled && !pairedSyncCompletionSent) {
                pairedSyncCompletionSent = true;
                updateSyncProgressSequence = sendPbBridgeMessage(
                        classCLane,
                        new PbBridgeCodec.UpdateSyncProgress(1.0, 3),
                        0,
                        null,
                        "UpdateSyncProgress(1.0,3)",
                        outbound,
                        events);
                sendPairedSyncCompletion(classCLane, classDLane, outbound, events);
            }
            return;
        }
        if (!commitAuthorized) {
            return;
        }
        DataLane classDLane = findReadyClassDLane();
        DataLane classCLane = findReadyClassCLane();
        if (classDLane == null || classCLane == null) {
            return;
        }

        // 3a. Enter Stage 3 after CONFIGURE is acknowledged (or after pacing delay).
        if (!stage3Started
                && compatibilityConfigureSent
                && (compatibilityConfigureAcknowledged
                || (compatibilityConfigureSentAtMs >= 0L
                && (nowMs - compatibilityConfigureSentAtMs) >= STAGE3_START_DELAY_MS))) {
            startStage3PostCommit(classDLane, nowMs, outbound, events);
        }

        if (!stage3Started) {
            return;
        }

        // 3b. After NORMAL is acknowledged (or 1s pacing), send ComputedTimeZone + LanguageAndLocale + CanBeginActivation.
        if (!stage3InitialMessagesSent
                && (pairingModeNormalAcknowledged
                || (pairingModeNormalSentAtMs >= 0L
                && (nowMs - pairingModeNormalSentAtMs) >= STAGE3_POST_NORMAL_DELAY_MS))) {
            stage3InitialMessagesSent = true;
            sendPbBridgeComputedTimeZone(classCLane, outbound, events);
            sendPbBridgeLanguageAndLocale(classCLane, nowMs, outbound, events);
            sendPbBridgeCanBeginActivation(classCLane, nowMs, outbound, events);
        }

        // 3c. Re-assert CanBeginActivation up to 2x if Watch stays silent before starting activation.
        if (activationPermitSent
                && !activationConfirmed
                && !activationProxySeen
                && !watchBeganActivatingObserved
                && gizmoFinishedWithoutProxyAtMs < 0L
                && activationPermitRetries < MAX_ACTIVATION_PERMIT_RETRIES
                && lastActivationPermitSentAtMs >= 0L
                && (nowMs - lastActivationPermitSentAtMs) >= ACTIVATION_PERMIT_RETRY_MS) {
            activationPermitRetries++;
            sendPbBridgeCanBeginActivation(classCLane, nowMs, outbound, events);
        }

        // 3d. Already-activated Watch: Watch replied empty type-4 without starting ProxyActivation.
        if (!activationConfirmed
                && gizmoFinishedWithoutProxyAtMs >= 0L
                && !activationProxySeen
                && (nowMs - gizmoFinishedWithoutProxyAtMs) >= ALREADY_ACTIVATED_GRACE_MS) {
            activationConfirmed = true;
            events.add(new Event(
                    EventKind.STAGE3_ACTIVATION_CONFIRMED,
                    "Watch already activated (empty pbbridge type=4 with no ProxyActivation)"));
        }

        // 3e. Post-activation setup chain: UpdateNanoRegistryNormal (36) -> BuddyFinished+Start+PrepareInitialSync (21) -> Completion.
        if (!activationConfirmed) {
            return;
        }
        boolean localeReady = languageAndLocaleComplete
                || (languageAndLocaleSent
                && languageAndLocaleSentAtMs >= 0L
                && (nowMs - languageAndLocaleSentAtMs) >= LANGUAGE_STATUS_FALLBACK_MS);
        if (!pbBridgeNormalSent && localeReady) {
            pbBridgeNormalSent = true;
            pbBridgeNormalSentAtMs = nowMs;
            pbBridgeNormalSequence = sendPbBridgeMessage(
                    classCLane,
                    new PbBridgeCodec.UpdateNanoRegistryNormal(),
                    0,
                    null,
                    "UpdateNanoRegistryNormal",
                    outbound,
                    events);
        }
        boolean normalReady = pbBridgeNormalSent
                && (pbBridgeNormalAcknowledged
                || (pbBridgeNormalSentAtMs >= 0L
                && (nowMs - pbBridgeNormalSentAtMs) >= PB_BRIDGE_NORMAL_ACK_FALLBACK_MS));
        if (normalReady && !prepareInitialSyncSent) {
            prepareInitialSyncSent = true;
            prepareInitialSyncSentAtMs = nowMs;
            pushBuddyFinishedSequence = sendPbBridgeMessage(
                    classCLane,
                    new PbBridgeCodec.PushBuddyFinished(),
                    0,
                    null,
                    "PushBuddyFinished",
                    outbound,
                    events);
            pairedSyncStartedSent = true;
            pairedSyncStartedSentAtMs = nowMs;
            sendPairedSyncStarted(classCLane, classDLane, outbound, events);
            prepareInitialSyncUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            sendPbBridgeMessage(
                    classCLane,
                    new PbBridgeCodec.PrepareInitialSync(),
                    IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                    prepareInitialSyncUuid,
                    "PrepareInitialSync",
                    outbound,
                    events);
        }
        if (prepareInitialSyncSent
                && !initialSyncPrepared
                && prepareInitialSyncSentAtMs >= 0L
                && (nowMs - prepareInitialSyncSentAtMs) >= PREPARE_INITIAL_SYNC_FALLBACK_MS) {
            initialSyncPrepared = true;
            events.add(new Event(
                    EventKind.STAGE3_INITIAL_SYNC_PREPARED,
                    "PrepareInitialSync fallback elapsed; proceeding to PairedSync completion"));
        }
        if (initialSyncPrepared && !pairedSyncCompletionSent) {
            pairedSyncCompletionSent = true;
            updateSyncProgressSequence = sendPbBridgeMessage(
                    classCLane,
                    new PbBridgeCodec.UpdateSyncProgress(1.0, 3),
                    0,
                    null,
                    "UpdateSyncProgress(1.0,3)",
                    outbound,
                    events);
            sendPairedSyncCompletion(classCLane, classDLane, outbound, events);
        }
    }

    private void startStage3PostCommit(
            DataLane classDLane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (stage3Started) {
            return;
        }
        stage3Started = true;
        pairingModeNormalSentAtMs = nowMs;
        events.add(new Event(
                EventKind.STAGE3_POST_COMMIT_STARTED,
                "Entering Stage 3 post-commit (PairingMode NORMAL + PBBridge + Albert + PairedSync)"));
        pairingModeNormalSequence = sendCompatibilityState(
                classDLane,
                NanoRegistryClassDCodec.COMPATIBILITY_STATE_NORMAL,
                outbound,
                events);
    }

    private void handleInboundPbBridge(
            DataLane lane,
            IdsSocketPairCodec.ProtobufMessage pb,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        // Watch-driven PBBridge can arrive right after TimeSync; enter Stage 3 immediately if authorized.
        if (commitAuthorized && !reconnectMode && !stage3Started) {
            DataLane classDLane = findReadyClassDLane();
            if (classDLane != null) {
                startStage3PostCommit(classDLane, nowMs, outbound, events);
            }
        }
        switch (pb.protobufType) {
            case PbBridgeCodec.TYPE_PROXY_ACTIVATION -> {
                if (pb.response) {
                    return;
                }
                if (activationProxyInFlight || pendingActivationRequest != null) {
                    events.add(new Event(
                            EventKind.STAGE3_PBBRIDGE_RX,
                            "Ignored concurrent ProxyActivation while Albert request is already in flight"));
                    return;
                }
                PbBridgeCodec.ActivationFetchRequest fetch = null;
                byte[] archived = null;
                try {
                    fetch = PbBridgeCodec.decodeActivationFetch(pb.payload);
                    archived = fetch.archivedRequest();
                    ActivationLeg leg = classifyActivationLeg(archived);
                    activationProxySeen = true;
                    gizmoFinishedWithoutProxyAtMs = -1L;
                    activationAttemptCounter++;
                    activeActivationAttempt = activationAttemptCounter;
                    activeActivationLeg = leg;
                    activeActivationLane = lane;
                    activeActivationReplyToUuid =
                            ((pb.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0
                                    && pb.messageUuid != null
                                    && !pb.messageUuid.isBlank())
                                    ? pb.messageUuid
                                    : null;
                    activationProxyInFlight = true;
                    pendingActivationRequest = new PendingActivationRequest(
                            stage3Generation,
                            activeActivationAttempt,
                            leg,
                            archived,
                            activeActivationReplyToUuid);
                    events.add(new Event(
                            EventKind.STAGE3_ACTIVATION_PROXY_REQUESTED,
                            String.format(
                                    Locale.US,
                                    "leg=%s attempt=%d archivedBytes=%d expectsReply=%s",
                                    leg,
                                    activeActivationAttempt,
                                    archived.length,
                                    activeActivationReplyToUuid != null)));
                } catch (IllegalArgumentException malformed) {
                    events.add(new Event(
                            EventKind.STAGE3_PBBRIDGE_RX,
                            "ProxyActivation decode failed: " + safeExceptionReason(malformed)));
                } finally {
                    if (archived != null) {
                        Arrays.fill(archived, (byte) 0);
                    }
                    if (fetch != null) {
                        fetch.destroy();
                    }
                }
            }
            case PbBridgeCodec.TYPE_BEGAN_ACTIVATING -> {
                watchBeganActivatingObserved = true;
                events.add(new Event(EventKind.STAGE3_PBBRIDGE_RX, "Watch reported BeganActivating (type=3)"));
            }
            case PbBridgeCodec.TYPE_ACTIVATION_SUCCEEDED -> {
                events.add(new Event(EventKind.STAGE3_PBBRIDGE_RX, "Watch reported ActivationSucceeded (type=4)"));
                if (!activationConfirmed) {
                    if (activationProxySeen || watchBeganActivatingObserved) {
                        activationConfirmed = true;
                        events.add(new Event(
                                EventKind.STAGE3_ACTIVATION_CONFIRMED,
                                "Watch confirmed MobileActivation succeeded"));
                    } else if (gizmoFinishedWithoutProxyAtMs < 0L) {
                        gizmoFinishedWithoutProxyAtMs = nowMs;
                    }
                }
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            case PbBridgeCodec.TYPE_ACTIVATION_FAILED -> {
                String desc = "unknown";
                try {
                    PbBridgeCodec.ActivationFailed failed = PbBridgeCodec.decodeActivationFailed(pb.payload);
                    desc = failed.failureDescription();
                } catch (IllegalArgumentException ignored) {
                }
                activationProxyInFlight = false;
                activationSessionLegDelivered = false;
                events.add(new Event(
                        EventKind.STAGE3_PBBRIDGE_RX,
                        "Watch reported ActivationFailed (type=12): " + desc));
            }
            case PbBridgeCodec.TYPE_LANGUAGE_AND_LOCALE_STATUS -> {
                try {
                    PbBridgeCodec.LanguageAndLocaleStatus st =
                            PbBridgeCodec.decodeLanguageAndLocaleStatus(pb.payload);
                    events.add(new Event(
                            EventKind.STAGE3_PBBRIDGE_RX,
                            "Watch reported LanguageAndLocaleStatus (type=20) status=" + st.status()));
                    if (st.recognizedCompletion()) {
                        languageAndLocaleComplete = true;
                        if (st.completedAfterRelaunch() && !activationConfirmed) {
                            sendPbBridgeMessage(
                                    lane,
                                    new PbBridgeCodec.UpdateNanoRegistryNormal(),
                                    0,
                                    null,
                                    "UpdateNanoRegistryNormal(post-relaunch)",
                                    outbound,
                                    events);
                            sendPbBridgeCanBeginActivation(lane, nowMs, outbound, events);
                        }
                        maybeAdvanceStage3(nowMs, outbound, events);
                    }
                } catch (IllegalArgumentException malformed) {
                    events.add(new Event(
                            EventKind.STAGE3_PBBRIDGE_RX,
                            "LanguageAndLocaleStatus decode skipped: " + safeExceptionReason(malformed)));
                }
            }
            case PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC_RESPONSE -> {
                initialSyncPrepared = true;
                events.add(new Event(
                        EventKind.STAGE3_INITIAL_SYNC_PREPARED,
                        "Watch answered PrepareInitialSyncResponse (type=18)"));
                maybeAdvanceStage3(nowMs, outbound, events);
            }
            default -> events.add(new Event(
                    EventKind.STAGE3_PBBRIDGE_RX,
                    String.format(
                            Locale.US,
                            "Unhandled PBBridge pbType=%d response=%s bytes=%d",
                            pb.protobufType,
                            pb.response,
                            pb.payload.length)));
        }
    }

    private ActivationLeg classifyActivationLeg(byte[] archivedRequest) {
        try {
            ActivationArchiveCodec.ActivationHttpRequest req =
                    ActivationArchiveCodec.decodeRequest(archivedRequest);
            try {
                URI url = req.url();
                String path = url != null && url.getPath() != null
                        ? url.getPath().toLowerCase(Locale.ROOT)
                        : "";
                if (path.contains("drmhandshake")) {
                    return ActivationLeg.SESSION;
                }
                if (path.contains("deviceactivation") || path.contains("activation")) {
                    return ActivationLeg.ACTIVATION;
                }
            } finally {
                req.destroy();
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to leg ordering if legacy archive layout differs; proxy will diagnose.
        }
        return activationSessionLegDelivered ? ActivationLeg.ACTIVATION : ActivationLeg.SESSION;
    }

    private void handleInboundPairedSync(
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        String summary = PairedSyncCodec.summarizeForLog(payload);
        events.add(new Event(EventKind.STAGE3_PAIRED_SYNC_RX, summary));
        try {
            PairedSyncCodec.UserDefaultsMessage decoded = PairedSyncCodec.decodeInbound(payload);
            try {
                peerSyncProgress.accept(decoded);
                if (!peerPairedSyncComplete && peerSyncProgress.complete()) {
                    peerPairedSyncComplete = true;
                    events.add(new Event(
                            EventKind.STAGE3_PAIRED_SYNC_COMPLETE,
                            "Watch reported PairedSync complete (PSYWatchSyncState=3)"));
                }
            } finally {
                decoded.destroy();
            }
        } catch (IllegalArgumentException ignored) {
            // Non-schema defaults frames are telemetry only.
        }
    }

    private void sendPbBridgeComputedTimeZone(
            DataLane lane,
            List<byte[]> outbound,
            List<Event> events) {
        if (computedTimeZoneSent) {
            return;
        }
        computedTimeZoneSent = true;
        String tzId = TimeZone.getDefault().getID();
        sendPbBridgeMessage(
                lane,
                new PbBridgeCodec.ComputedTimeZone(tzId),
                0,
                null,
                "ComputedTimeZone(" + tzId + ")",
                outbound,
                events);
    }

    private void sendPbBridgeLanguageAndLocale(
            DataLane lane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (languageAndLocaleSent) {
            return;
        }
        languageAndLocaleSent = true;
        languageAndLocaleSentAtMs = nowMs;
        List<String> langs = (observedWatchLanguages != null && !observedWatchLanguages.isEmpty())
                ? observedWatchLanguages
                : List.of("en-US");
        String locale = (observedWatchLocale != null && !observedWatchLocale.isBlank())
                ? observedWatchLocale
                : "en_US";
        byte[] prefs = LocalePreferencesArchiveCodec.encodeSetupPreferences(langs, locale);
        PbBridgeCodec.LanguageAndLocale msg = null;
        try {
            msg = new PbBridgeCodec.LanguageAndLocale(langs, locale, prefs);
            sendPbBridgeMessage(
                    lane,
                    msg,
                    0,
                    null,
                    "LanguageAndLocale(" + locale + ")",
                    outbound,
                    events);
        } finally {
            Arrays.fill(prefs, (byte) 0);
            if (msg != null) {
                msg.destroy();
            }
        }
    }

    private void sendPbBridgeCanBeginActivation(
            DataLane lane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        activationPermitSent = true;
        lastActivationPermitSentAtMs = nowMs;
        sendPbBridgeMessage(
                lane,
                new PbBridgeCodec.CanBeginActivation(),
                0,
                null,
                "CanBeginActivation(attempt=" + (activationPermitRetries + 1) + ")",
                outbound,
                events);
    }

    private long sendPbBridgeMessage(
            DataLane lane,
            PbBridgeCodec.ApplicationMessage msg,
            int flags,
            String customMessageUuid,
            String label,
            List<byte[]> outbound,
            List<Event> events) {
        long seq = nextSocketPairSequence++;
        String msgUuid = customMessageUuid != null
                ? customMessageUuid
                : UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        byte[] payload = PbBridgeCodec.encode(msg);
        try {
            sendAlloyProtobuf(
                    lane,
                    PbBridgeCodec.SERVICE,
                    seq,
                    flags,
                    null,
                    msgUuid,
                    msg.protobufType(),
                    msg.response(),
                    payload,
                    outbound);
            events.add(new Event(
                    EventKind.STAGE3_PBBRIDGE_TX,
                    String.format(Locale.US, "%s pbType=%d bytes=%d", label, msg.protobufType(), payload.length)));
            return seq;
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static DataLane selectLaneForTopic(String topic, DataLane classCLane, DataLane classDLane) {
        if (protectionClassForTopic(topic) == IdsControlChannelCrypto.PROTECTION_CLASS_C) {
            return classCLane != null ? classCLane : classDLane;
        }
        return classDLane != null ? classDLane : classCLane;
    }

    private void sendPairedSyncStarted(
            DataLane classCLane,
            DataLane classDLane,
            List<byte[]> outbound,
            List<Event> events) {
        String topic = pairedSyncCapability.requireService();
        DataLane lane = selectLaneForTopic(topic, classCLane, classDLane);
        if (lane == null) {
            return;
        }
        int protClass = protectionClassForTopic(topic);
        long seq = nextSocketPairSequence++;
        String msgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        double refSec = currentAppleReferenceSeconds();
        PairedSyncCodec.UserDefaultsMessage msg = PairedSyncCodec.initialSyncStarted(refSec);
        try {
            byte[] payload = PairedSyncCodec.encode(msg);
            try {
                sendAlloyProtobuf(
                        lane,
                        topic,
                        seq,
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null,
                        msgUuid,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                        false,
                        payload,
                        outbound);
                pairedSyncStartedSequence = seq;
                pairedSyncStartedUuid = msgUuid;
                pairedSyncStartedTopic = topic;
                events.add(new Event(
                        EventKind.STAGE3_PAIRED_SYNC_TX,
                        String.format(
                                Locale.US,
                                "Published PairedSync initialSyncStarted (syncProgressState=2) topic=%s lane=%s protClass=%s(%d) seq=%d otr=%s cap=%s",
                                topic,
                                lane.name,
                                protectionClassName(protClass),
                                protClass,
                                seq,
                                lane.peerUsesPlaintextOtrEnvelope,
                                pairedSyncCapability.status())));
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
        } finally {
            msg.destroy();
        }
    }

    private void sendPairedSyncCompletion(
            DataLane classCLane,
            DataLane classDLane,
            List<byte[]> outbound,
            List<Event> events) {
        String psyTopic = pairedSyncCapability.requireService();
        DataLane psyLane = selectLaneForTopic(psyTopic, classCLane, classDLane);
        DataLane npsLane = selectLaneForTopic(PairedSyncCodec.FALLBACK_SERVICE, classCLane, classDLane);
        if (psyLane == null || npsLane == null) {
            return;
        }
        int psyProtClass = protectionClassForTopic(psyTopic);
        int npsProtClass = protectionClassForTopic(PairedSyncCodec.FALLBACK_SERVICE);
        double refSec = currentAppleReferenceSeconds();
        long psySeq = nextSocketPairSequence++;
        String psyUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        PairedSyncCodec.UserDefaultsMessage psyDone = PairedSyncCodec.initialSyncCompletion(refSec);
        try {
            byte[] payload = PairedSyncCodec.encode(psyDone);
            try {
                sendAlloyProtobuf(
                        psyLane,
                        psyTopic,
                        psySeq,
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null,
                        psyUuid,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                        false,
                        payload,
                        outbound);
                pairedSyncCompletionSequence = psySeq;
                pairedSyncCompletionUuid = psyUuid;
                pairedSyncCompletionTopic = psyTopic;
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
        } finally {
            psyDone.destroy();
        }
        long npsSeq = nextSocketPairSequence++;
        String npsUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        PairedSyncCodec.UserDefaultsMessage npsDone = PairedSyncCodec.nanoPrefSyncInitialSyncCompletion(refSec);
        try {
            byte[] payload = PairedSyncCodec.encode(npsDone);
            try {
                sendAlloyProtobuf(
                        npsLane,
                        PairedSyncCodec.FALLBACK_SERVICE,
                        npsSeq,
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null,
                        npsUuid,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                        false,
                        payload,
                        outbound);
                nanoPrefSyncCompletionSequence = npsSeq;
                nanoPrefSyncCompletionUuid = npsUuid;
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
        } finally {
            npsDone.destroy();
        }
        events.add(new Event(
                EventKind.STAGE3_PAIRED_SYNC_TX,
                String.format(
                        Locale.US,
                        "Published PairedSync initialSyncCompletion (state=3,100%%) [topic=%s lane=%s protClass=%s(%d) seq=%d] + nanoprefsyncd past-initial-sync=true [topic=%s lane=%s protClass=%s(%d) seq=%d] otr=%s cap=%s",
                        psyTopic,
                        psyLane.name,
                        protectionClassName(psyProtClass),
                        psyProtClass,
                        psySeq,
                        PairedSyncCodec.FALLBACK_SERVICE,
                        npsLane.name,
                        protectionClassName(npsProtClass),
                        npsProtClass,
                        npsSeq,
                        psyLane.peerUsesPlaintextOtrEnvelope,
                        pairedSyncCapability.status())));
    }

    private long sendCompatibilityState(
            DataLane lane,
            int compatibilityState,
            List<byte[]> outbound,
            List<Event> events) {
        int watchVer = peerHello != null ? (int) Math.max(1L, Math.min(Integer.MAX_VALUE, peerHello.pairingProtocolVersion)) : 2;
        int minVer = 1;
        int maxVer = peerHello != null
                ? (int) Math.max(peerHello.maxCompatibilityVersion, Math.max(watchVer, 11L))
                : Math.max(watchVer, 11);
        long seq = nextSocketPairSequence++;
        NanoRegistryClassDCodec.PairingModeRequest req = new NanoRegistryClassDCodec.PairingModeRequest(
                compatibilityState, maxVer, watchVer, minVer);
        try {
            sendAlloyProtobuf(
                    lane,
                    NanoRegistryClassDCodec.SERVICE,
                    seq,
                    0,
                    null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryClassDCodec.TYPE_PAIRING_MODE,
                    false,
                    NanoRegistryClassDCodec.encode(req),
                    outbound);
            events.add(new Event(
                    EventKind.NANOREGISTRY_COMPATIBILITY_SENT,
                    String.format(
                            Locale.US,
                            "state=%d watchVer=%d range=%d..%d",
                            compatibilityState,
                            watchVer,
                            minVer,
                            maxVer)));
            return seq;
        } finally {
            req.destroy();
        }
    }

    private void sendPhonePropertyRequest(DataLane lane, List<byte[]> outbound, List<Event> events) {
        NanoRegistryPropertyCodec.PropertyRequest req = new NanoRegistryPropertyCodec.PropertyRequest();
        sendAlloyProtobuf(
                lane,
                NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                nextSocketPairSequence++,
                IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                null,
                UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST,
                false,
                NanoRegistryPropertyCodec.encode(req),
                outbound);
        events.add(new Event(EventKind.NANOREGISTRY_PROPERTIES_SENT, "kind=PropertyRequest"));
    }

    private long sendPhonePropertiesSnapshot(
            DataLane lane,
            String responseToUuid,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        List<NanoRegistryPropertyCodec.Property> properties = buildLegacyPhoneProperties();
        long seq = nextSocketPairSequence++;
        if (responseToUuid != null) {
            NanoRegistryPropertyCodec.PropertyResponse response =
                    new NanoRegistryPropertyCodec.PropertyResponse(properties);
            try {
                sendAlloyProtobuf(
                        lane,
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                        seq,
                        0,
                        responseToUuid,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST,
                        true,
                        NanoRegistryPropertyCodec.encode(response),
                        outbound);
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROPERTIES_SENT,
                        "kind=PropertyResponse count=" + properties.size()));
                return seq;
            } finally {
                response.destroy();
            }
        } else {
            double bornOn = currentAppleReferenceSeconds();
            NanoRegistryPropertyCodec.PropertiesChanged snapshot =
                    new NanoRegistryPropertyCodec.PropertiesChanged(true, properties, bornOn);
            try {
                sendAlloyProtobuf(
                        lane,
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                        seq,
                        0,
                        null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED,
                        false,
                        NanoRegistryPropertyCodec.encode(snapshot),
                        outbound);
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROPERTIES_SENT,
                        "kind=PropertiesChanged full=true count=" + properties.size()));
                return seq;
            } finally {
                snapshot.destroy();
            }
        }
    }

    private List<NanoRegistryPropertyCodec.Property> buildLegacyPhoneProperties() {
        IdsControlChannelCodec.HelloMessage companion = buildPeerCompatibleHello(peerHello);
        List<NanoRegistryPropertyCodec.Property> props = new ArrayList<>();
        try {
            if (localBluetoothAddressLe6 != null && localBluetoothAddressLe6.length == 6) {
                String mac = String.format(
                        Locale.ROOT,
                        "%02x:%02x:%02x:%02x:%02x:%02x",
                        localBluetoothAddressLe6[5] & 0xFF,
                        localBluetoothAddressLe6[4] & 0xFF,
                        localBluetoothAddressLe6[3] & 0xFF,
                        localBluetoothAddressLe6[2] & 0xFF,
                        localBluetoothAddressLe6[1] & 0xFF,
                        localBluetoothAddressLe6[0] & 0xFF);
                props.add(new NanoRegistryPropertyCodec.Property(
                        "bluetoothMACAddress",
                        NanoRegistryPropertyCodec.PropertyValue.string(mac)));
            }
            props.add(new NanoRegistryPropertyCodec.Property(
                    "productType", NanoRegistryPropertyCodec.PropertyValue.string(companion.model)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "localizedModel", NanoRegistryPropertyCodec.PropertyValue.string("iPhone")));
            String hwModel = "D22AP";
            String marketingName = "iPhone X";
            long chipId = 0x8015L; // A11 Bionic
            if ("iPhone11,8".equals(companion.model)) {
                hwModel = "N841AP";
                marketingName = "iPhone XR";
                chipId = 0x8020L; // A12 Bionic
            } else if ("iPhone12,1".equals(companion.model)) {
                hwModel = "N104AP";
                marketingName = "iPhone 11";
                chipId = 0x8030L; // A13 Bionic
            } else if ("iPhone13,2".equals(companion.model)) {
                hwModel = "D53gAP";
                marketingName = "iPhone 12";
                chipId = 0x8101L; // A14 Bionic
            }
            props.add(new NanoRegistryPropertyCodec.Property(
                    "hwModelStr", NanoRegistryPropertyCodec.PropertyValue.string(hwModel)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "marketingProductName", NanoRegistryPropertyCodec.PropertyValue.string(marketingName)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "class", NanoRegistryPropertyCodec.PropertyValue.string("iPhone")));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "deviceNameString", NanoRegistryPropertyCodec.PropertyValue.string("iPhone")));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "marketingVersion", NanoRegistryPropertyCodec.PropertyValue.string(companion.productVersion)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "systemVersion", NanoRegistryPropertyCodec.PropertyValue.string(companion.productVersion)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "systemBuildVersion", NanoRegistryPropertyCodec.PropertyValue.string(companion.productBuildVersion)));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "buildString",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(0, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "CPUType",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(
                                    IosCompanionProfile26_6.CPU_TYPE_ARM64, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "CPUSubType",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(
                                    IosCompanionProfile26_6.CPU_SUBTYPE_ARM64E, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "chipID",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt64(chipId, true))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "screenScale",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(3, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "greenTea",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(false))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "isAltAccount",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(false))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "hasSEP",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(true))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "hasSecureElement",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(true))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "signingFuse",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(true))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "isInternalInstall",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(false))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "deviceInDemoMode",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(false))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "pairedDeviceCount",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(1, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "_supportedPairingStrategy",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(2, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "currentUserLocale", NanoRegistryPropertyCodec.PropertyValue.string("en_US")));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "preferredLanguages",
                    NanoRegistryPropertyCodec.PropertyValue.array(
                            List.of(NanoRegistryPropertyCodec.PropertyValue.string("en-US")))));
            return props;
        } finally {
            companion.destroy();
        }
    }

    private void sendAlloyData(
            DataLane lane,
            String topic,
            byte[] payload,
            List<byte[]> outbound) {
        sendAlloyDataWithUuid(
                lane,
                topic,
                payload,
                0,
                UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                false,
                0L,
                outbound,
                null);
    }

    private boolean sendAlloyDataWithUuid(
            DataLane lane,
            String topic,
            byte[] payload,
            int extraFlags,
            String messageUuid,
            boolean queueIfOtrNotReady,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (lane == null || lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return false;
        }
        IdsServiceMapState.OutgoingRoute route = serviceMap.routeOutgoing(topic);
        int wireFlags = extraFlags | (route.includeTopic ? IdsSocketPairCodec.FLAG_HAS_TOPIC : 0);
        long dataSeq = nextSocketPairSequence++;
        IdsSocketPairCodec.DataMessage dataMsg = new IdsSocketPairCodec.DataMessage(
                dataSeq,
                route.streamId,
                wireFlags,
                null,
                messageUuid,
                route.wireTopic(),
                payload,
                null);
        byte[] encoded = null;
        try {
            encoded = IdsSocketPairCodec.encodeData(dataMsg);
            return sendAlloySocketPairFrame(
                    lane, topic, route.streamId, dataSeq, encoded, queueIfOtrNotReady, nowMs, outbound, events) < 0;
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            dataMsg.destroy();
        }
    }

    private static double currentAppleReferenceSeconds() {
        return System.currentTimeMillis() / 1000.0 - APPLE_REFERENCE_UNIX_SECONDS;
    }

    private static String safeExceptionReason(Throwable error) {
        if (error == null) {
            return "unknown";
        }
        String msg = error.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : error.getClass().getSimpleName();
    }

    private int sendAlloyProtobuf(
            DataLane lane,
            String topic,
            long sequence,
            int flags,
            String peerResponseIdentifier,
            String messageUuid,
            int protobufType,
            boolean response,
            byte[] payload,
            List<byte[]> outbound) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return 0;
        }
        IdsServiceMapState.OutgoingRoute route = serviceMap.routeOutgoing(topic);
        int wireFlags = route.includeTopic ? (flags | IdsSocketPairCodec.FLAG_HAS_TOPIC) : flags;
        IdsSocketPairCodec.ProtobufMessage pb = new IdsSocketPairCodec.ProtobufMessage(
                sequence,
                route.streamId,
                wireFlags,
                peerResponseIdentifier,
                messageUuid,
                route.wireTopic(),
                protobufType,
                response,
                payload,
                null);
        byte[] encoded = null;
        try {
            encoded = IdsSocketPairCodec.encodeProtobuf(pb);
            return sendAlloySocketPairFrame(lane, topic, route.streamId, sequence, encoded, outbound);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            pb.destroy();
        }
    }

    /**
     * Sends an encoded Alloy SocketPair frame (DataMessage / ProtobufMessage), matching
     * Apple's IDSSocketPairConnection sendDataMessage:canFragment: + _queueNextOutgoingData:
     * when the peer uses plaintext 0x18 (OTRMessage) envelopes, inner frames larger than
     * FRAGMENT_FRAME_LIMIT (8000 bytes) are fragmented into 0x15 (FragmentedMessage) slices
     * first, and each 0x15 fragment is wrapped in its own 0x18 (OTRMessage) carrying the
     * original protectionClass, priority, streamId, and sequenceNumber.
     *
     * Wrapping 0x18 outside each 0x15 fragment is required because Apple's
     * IDSSocketPairConnection _processIncomingMessage: unwraps 0x18 before reassembling
     * 0x15; bare 0x15 chunks carrying an inner 0x18 reassemble into a raw 0x18 frame that
     * IDSUTunConnection never unwraps or ACKs.
     */
    private boolean sendAlloyProtobufOperational(
            DataLane lane,
            String topic,
            int protectionClass,
            int priorityCode,
            long sequence,
            int flags,
            String peerResponseIdentifier,
            String messageUuid,
            int protobufType,
            boolean response,
            byte[] payload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return false;
        }
        IdsServiceMapState.OutgoingRoute route = serviceMap.routeOutgoing(topic);
        int wireFlags = route.includeTopic ? (flags | IdsSocketPairCodec.FLAG_HAS_TOPIC) : flags;
        IdsSocketPairCodec.ProtobufMessage pb = new IdsSocketPairCodec.ProtobufMessage(
                sequence,
                route.streamId,
                wireFlags,
                peerResponseIdentifier,
                messageUuid,
                route.wireTopic(),
                protobufType,
                response,
                payload,
                null);
        byte[] encoded = null;
        try {
            encoded = IdsSocketPairCodec.encodeProtobuf(pb);
            return sendAlloySocketPairFrame(
                    lane, topic, protectionClass, priorityCode, route.streamId, sequence, encoded,
                    true, nowMs, outbound, events) < 0;
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            pb.destroy();
        }
    }

    private int sendAlloySocketPairFrame(
            DataLane lane,
            String topic,
            int streamId,
            long sequence,
            byte[] innerFrame,
            List<byte[]> outbound) {
        return sendAlloySocketPairFrame(lane, topic, streamId, sequence, innerFrame, false, 0L, outbound, null);
    }

    private int sendAlloySocketPairFrame(
            DataLane lane,
            String topic,
            int streamId,
            long sequence,
            byte[] innerFrame,
            boolean queueIfOtrNotReady,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        return sendAlloySocketPairFrame(
                lane,
                topic,
                protectionClassForTopic(topic),
                lane.otrPriorityCode(),
                streamId,
                sequence,
                innerFrame,
                queueIfOtrNotReady,
                nowMs,
                outbound,
                events);
    }

    private int sendAlloySocketPairFrame(
            DataLane lane,
            String topic,
            int protectionClass,
            int priorityCode,
            int streamId,
            long sequence,
            byte[] innerFrame,
            boolean queueIfOtrNotReady,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (!lane.peerUsesPlaintextOtrEnvelope) {
            return sendSocketPairFrame(lane, innerFrame, outbound);
        }
        int effectiveProtectionClass = isValidProtectionClass(protectionClass)
                ? protectionClass
                : protectionClassForTopic(topic);
        if (innerFrame.length <= IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT) {
            boolean queued = sendPlaintextOtrPayload(
                    lane, effectiveProtectionClass, priorityCode, streamId, sequence, innerFrame,
                    queueIfOtrNotReady, nowMs, outbound, events);
            return queued ? -1 : 1;
        }
        long fragId = nextFragmentedMessageId++;
        List<byte[]> fragments = IdsSocketPairCodec.fragment(fragId, innerFrame);
        boolean anyQueued = false;
        try {
            for (byte[] frag : fragments) {
                if (sendPlaintextOtrPayload(
                        lane, effectiveProtectionClass, priorityCode, streamId, sequence, frag,
                        queueIfOtrNotReady, nowMs, outbound, events)) {
                    anyQueued = true;
                }
            }
            return anyQueued ? -fragments.size() : fragments.size();
        } finally {
            for (byte[] frag : fragments) {
                Arrays.fill(frag, (byte) 0);
            }
        }
    }

    private boolean sendPlaintextOtrPayload(
            DataLane lane,
            int protectionClass,
            int priorityCode,
            int streamId,
            long sequence,
            byte[] payload,
            boolean queueIfOtrNotReady,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        int priority = priorityCode * 100;
        OtrSessionEntry entry = findReadyOtrSession(lane, priority, protectionClass);
        if (entry == null
                && queueIfOtrNotReady
                && reconnectMode
                && controlChannelEncrypted
                && controlTcpEstablished
                && controlStream != null
                && peerPublicKeyForProtectionClass(protectionClass) != null) {
            String targetToken = canonicalOtrToken(lane, priority, protectionClass);
            try {
                OtrSessionEntry pendingEntry = getOrCreateOtrSession(targetToken, protectionClass, priority);
                if (pendingEntry != null) {
                    if (pendingEntry.pendingOutbound.size() >= MAX_PENDING_OTR_FRAMES_PER_TOKEN) {
                        PendingOtrTx dropped = pendingEntry.pendingOutbound.pollFirst();
                        if (dropped != null) {
                            dropped.close();
                        }
                    }
                    pendingEntry.pendingOutbound.addLast(new PendingOtrTx(
                            lane, protectionClass, priorityCode, streamId, sequence, payload));
                    initiateOtrNegotiationIfAllowed(
                            targetToken, protectionClass, priority, false, nowMs, outbound, events);
                    return true;
                }
            } catch (Exception ignoredOtrQueueFailure) {
                // Fall through if local OTR signer is unavailable.
            }
        }
        byte[] wirePayload = payload;
        boolean encrypted = false;
        if (entry != null) {
            try {
                wirePayload = entry.session.signAndProtectMessage(payload);
                encrypted = true;
                otrEncryptedFramesTx++;
            } catch (Exception ignoredEncryptFailure) {
                wirePayload = payload;
                encrypted = false;
            }
        }
        byte[] wrapped = encodeOtrMessage(
                lane.otrVersion,
                encrypted,
                encrypted,
                protectionClass,
                priorityCode,
                streamId,
                sequence,
                wirePayload);
        try {
            addEncodedTcpPackets(lane.tcp.send(wrapped), outbound);
        } finally {
            Arrays.fill(wrapped, (byte) 0);
            if (encrypted && wirePayload != payload) {
                Arrays.fill(wirePayload, (byte) 0);
            }
        }
        return false;
    }

    private void dispatchPlaintextOtrPayload(
            DataLane lane,
            byte[] payload,
            long seq,
            boolean inboundOtrEncrypted,
            int headerProtectionClass,
            int inboundPriority,
            boolean markPlaintextOtrEnvelope,
            int otrVersion,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events,
            int depth) {
        if (depth >= 2) {
            return;
        }
        if (!isCompleteSocketPairFrame(payload)) {
            int innerCmd = payload != null && payload.length > 0 ? (payload[0] & 0xFF) : -1;
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(
                            Locale.US,
                            "innerIncomplete lane=%s seq=%d innerCmd=0x%02X plainBytes=%d",
                            lane.name,
                            seq,
                            innerCmd,
                            payload != null ? payload.length : 0)));
            return;
        }
        int validHeaderClass = isValidProtectionClass(headerProtectionClass) ? headerProtectionClass : -1;
        int otrProtectionClass = inboundOtrEncrypted ? validHeaderClass : -1;
        IdsSocketPairCodec.Message inner = null;
        try {
            inner = IdsSocketPairCodec.decode(payload);
            if (markPlaintextOtrEnvelope) {
                lane.peerUsesPlaintextOtrEnvelope = true;
                lane.otrVersion = otrVersion;
            }
            if (inner instanceof IdsSocketPairCodec.FragmentMessage frag) {
                FragmentBucketKey bucketKey = new FragmentBucketKey(
                        inboundOtrEncrypted,
                        inboundOtrEncrypted ? otrProtectionClass : validHeaderClass,
                        normalizeFragmentBucketPriority(inboundPriority));
                IdsSocketPairCodec.Message reassembled = acceptLaneFragment(lane, bucketKey, frag, events);
                if (reassembled != null) {
                    try {
                        ackAndHandleOtrInner(
                                lane, reassembled, seq, validHeaderClass, otrProtectionClass,
                                inboundPriority, nowMs, outbound, events, depth);
                    } finally {
                        reassembled.destroy();
                    }
                }
            } else {
                ackAndHandleOtrInner(
                        lane, inner, seq, validHeaderClass, otrProtectionClass,
                        inboundPriority, nowMs, outbound, events, depth);
            }
        } catch (IllegalArgumentException malformedInner) {
            int innerCmd = payload.length > 0 ? (payload[0] & 0xFF) : -1;
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(
                            Locale.US,
                            "innerDecodeFailed lane=%s seq=%d innerCmd=0x%02X plainBytes=%d reason=%s",
                            lane.name,
                            seq,
                            innerCmd,
                            payload.length,
                            sanitizeShortDiagnostic(malformedInner.getMessage()))));
        } finally {
            if (inner != null) {
                inner.destroy();
            }
        }
    }

    private IdsSocketPairCodec.Message acceptLaneFragment(
            DataLane lane,
            FragmentBucketKey key,
            IdsSocketPairCodec.FragmentMessage frag,
            List<Event> events) {
        IdsSocketPairCodec.FragmentReassembler bucket = lane.fragmentReassemblerFor(key);
        try {
            return bucket.accept(frag);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lane.resetFragmentBucket(key);
            events.add(new Event(
                    EventKind.UNKNOWN_FRAME_OBSERVED,
                    String.format(
                            Locale.US,
                            "lane=%s fragment bucket reset enc=%s protClass=%s(%d) prio=%d (%s); payload bytes logged=false",
                            lane.name,
                            key.encrypted(),
                            key.protectionClass() >= 0 ? protectionClassName(key.protectionClass()) : "none",
                            key.protectionClass(),
                            key.priority(),
                            safeExceptionReason(failure))));
            return null;
        }
    }

    private static int normalizeFragmentBucketPriority(int inboundPriority) {
        if (inboundPriority == IdsUtunConnectionName.PRIORITY_SYNC
                || inboundPriority == IdsUtunConnectionName.PRIORITY_DEFAULT
                || inboundPriority == IdsUtunConnectionName.PRIORITY_URGENT) {
            return inboundPriority;
        }
        return -1;
    }

    private void ackAndHandleOtrInner(
            DataLane lane,
            IdsSocketPairCodec.Message message,
            long seq,
            int topicFallbackProtectionClass,
            int otrProtectionClass,
            int inboundPriority,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events,
            int depth) {
        long ackedSeq = -1L;
        if (seq > 0L && isAckableInnerSocketPair(message)) {
            sendSocketPairAck(lane, seq, outbound);
            ackedSeq = seq;
        }
        handleSocketPairMessage(
                lane, message, nowMs, outbound, events, depth + 1,
                topicFallbackProtectionClass, otrProtectionClass, inboundPriority, ackedSeq);
    }

    private int sendSocketPairFrame(DataLane lane, byte[] frame, List<byte[]> outbound) {
        if (frame.length <= IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT) {
            addEncodedTcpPackets(lane.tcp.send(frame), outbound);
            return 1;
        }
        long fragId = nextFragmentedMessageId++;
        List<byte[]> fragments = IdsSocketPairCodec.fragment(fragId, frame);
        for (byte[] frag : fragments) {
            try {
                addEncodedTcpPackets(lane.tcp.send(frag), outbound);
            } finally {
                Arrays.fill(frag, (byte) 0);
            }
        }
        return fragments.size();
    }

    private String resolveIncomingTopic(
            DataLane lane,
            IdsSocketPairCodec.Message msg,
            int topicFallbackProtectionClass,
            List<byte[]> outbound) {
        int streamId = -1;
        String inlineTopic = null;
        if (msg instanceof IdsSocketPairCodec.ProtobufMessage pb) {
            streamId = pb.streamId;
            inlineTopic = pb.topic;
        } else if (msg instanceof IdsSocketPairCodec.DataMessage data) {
            streamId = data.streamId;
            inlineTopic = data.topic;
        } else if (msg instanceof IdsSocketPairCodec.AppAckMessage appAck) {
            streamId = appAck.streamId;
            inlineTopic = appAck.topic;
        }
        if (streamId > 0 && inlineTopic != null && !inlineTopic.isBlank()) {
            observedPeerStreamTopics.put(streamId, inlineTopic);
        }
        String fallbackByClass = topicFallbackProtectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_D
                ? NanoRegistryPropertyCodec.CLASS_D_SERVICE
                : (topicFallbackProtectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_C
                        ? NanoRegistryPropertyCodec.CLASS_C_SERVICE
                        : lane.fallbackTopic());
        String peerFallback = (streamId > 0 && observedPeerStreamTopics.containsKey(streamId))
                ? observedPeerStreamTopics.get(streamId)
                : fallbackByClass;
        try {
            IdsServiceMapState.IncomingRoute route = serviceMap.acceptIncoming(msg, peerFallback);
            if (route.advertisement != null && lane.tcp != null && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED) {
                byte[] adv = IdsSocketPairCodec.encodeServiceMap(route.advertisement);
                try {
                    sendLaneControlSocketPairFrame(lane, adv, outbound);
                } finally {
                    Arrays.fill(adv, (byte) 0);
                }
            }
            return route.serviceName;
        } catch (IllegalArgumentException recovered) {
            int nextStreamId = serviceMap.nextIncomingStreamId();
            serviceMap.close();
            serviceMap = new IdsServiceMapState(nextStreamId);
            if (inlineTopic != null && !inlineTopic.isBlank()) {
                return inlineTopic;
            }
            return peerFallback;
        }
    }

    private void sendLaneControlSocketPairFrame(DataLane lane, byte[] innerFrame, List<byte[]> outbound) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return;
        }
        if (lane.peerUsesPlaintextOtrEnvelope) {
            byte[] wrapped = encodePlaintextOtrMessage(
                    lane.otrVersion, 0, lane.otrPriorityCode(), 0, 0L, innerFrame);
            try {
                addEncodedTcpPackets(lane.tcp.send(wrapped), outbound);
            } finally {
                Arrays.fill(wrapped, (byte) 0);
            }
            return;
        }
        addEncodedTcpPackets(lane.tcp.send(innerFrame), outbound);
    }

    private void sendSocketPairAck(DataLane lane, long sequence, List<byte[]> outbound) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return;
        }
        byte[] ack = IdsSocketPairCodec.encodeAck(sequence, false);
        try {
            sendLaneControlSocketPairFrame(lane, ack, outbound);
        } finally {
            Arrays.fill(ack, (byte) 0);
        }
    }

    private void sendAckAndOptionalAppAck(
            DataLane lane,
            long sequence,
            int flags,
            String messageUuid,
            String resolvedTopic,
            int topicFallbackProtectionClass,
            int otrProtectionClass,
            int inboundPriority,
            long alreadyAckedSequence,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return;
        }
        if (sequence != alreadyAckedSequence) {
            sendSocketPairAck(lane, sequence, outbound);
        }
        if ((flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) == 0 || messageUuid == null || messageUuid.isBlank()) {
            return;
        }
        IdsServiceMapState.OutgoingRoute route = serviceMap.routeOutgoing(resolvedTopic);
        IdsSocketPairCodec.AppAckMessage appAck = new IdsSocketPairCodec.AppAckMessage(
                nextSocketPairSequence++,
                route.streamId,
                messageUuid,
                route.wireTopic());
        byte[] encoded = null;
        try {
            encoded = IdsSocketPairCodec.encodeAppAck(appAck);
            int priorityCode = priorityCodeFromPriority(inboundPriority, lane.otrPriorityCode());
            if (isValidProtectionClass(otrProtectionClass)) {
                sendAlloySocketPairFrame(
                        lane,
                        resolvedTopic,
                        otrProtectionClass,
                        priorityCode,
                        route.streamId,
                        appAck.sequence,
                        encoded,
                        true,
                        nowMs,
                        outbound,
                        events);
            } else {
                int fallbackProtClass = isValidProtectionClass(topicFallbackProtectionClass)
                        ? topicFallbackProtectionClass
                        : protectionClassForTopic(resolvedTopic);
                sendStrictlyPlaintextOtrFrame(
                        lane,
                        fallbackProtClass,
                        priorityCode,
                        route.streamId,
                        appAck.sequence,
                        encoded,
                        outbound);
            }
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            appAck.destroy();
        }
    }

    private void sendStrictlyPlaintextOtrFrame(
            DataLane lane,
            int protectionClass,
            int priorityCode,
            int streamId,
            long sequence,
            byte[] innerFrame,
            List<byte[]> outbound) {
        if (!lane.peerUsesPlaintextOtrEnvelope) {
            sendSocketPairFrame(lane, innerFrame, outbound);
            return;
        }
        if (innerFrame.length <= IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT) {
            byte[] wrapped = encodePlaintextOtrMessage(
                    lane.otrVersion, protectionClass, priorityCode, streamId, sequence, innerFrame);
            try {
                addEncodedTcpPackets(lane.tcp.send(wrapped), outbound);
            } finally {
                Arrays.fill(wrapped, (byte) 0);
            }
            return;
        }
        long fragId = nextFragmentedMessageId++;
        List<byte[]> fragments = IdsSocketPairCodec.fragment(fragId, innerFrame);
        try {
            for (byte[] frag : fragments) {
                byte[] wrapped = encodePlaintextOtrMessage(
                        lane.otrVersion, protectionClass, priorityCode, streamId, sequence, frag);
                try {
                    addEncodedTcpPackets(lane.tcp.send(wrapped), outbound);
                } finally {
                    Arrays.fill(wrapped, (byte) 0);
                }
            }
        } finally {
            for (byte[] frag : fragments) {
                Arrays.fill(frag, (byte) 0);
            }
        }
    }

    private static boolean isAckableInnerSocketPair(IdsSocketPairCodec.Message inner) {
        return inner instanceof IdsSocketPairCodec.ProtobufMessage
                || inner instanceof IdsSocketPairCodec.DataMessage
                || inner instanceof IdsSocketPairCodec.AppAckMessage;
    }

    private static void coalesceRedundantPureTcpAcks(List<byte[]> outbound) {
        if (outbound.size() < 2) {
            return;
        }
        for (int i = outbound.size() - 2; i >= 0; i--) {
            byte[] pkt = outbound.get(i);
            if (!isPureUtunTcpAck(pkt)) {
                continue;
            }
            int srcPort = readU16(pkt, 1);
            int dstPort = readU16(pkt, 3);
            long ackNum = readU32(pkt, 9);
            boolean coveredByLaterData = false;
            for (int j = i + 1; j < outbound.size(); j++) {
                byte[] later = outbound.get(j);
                if (isUtunTcpDataWithAck(later, srcPort, dstPort, ackNum)) {
                    coveredByLaterData = true;
                    break;
                }
            }
            if (coveredByLaterData) {
                Arrays.fill(pkt, (byte) 0);
                outbound.remove(i);
            }
        }
    }

    private static boolean isPureUtunTcpAck(byte[] pkt) {
        if (pkt == null || pkt.length < 21 || (pkt[0] & 0xFF) != IdsUtunPacketCodec.HEADER_TCP_UNCOMPRESSED) {
            return false;
        }
        int tcpHeaderLen = ((pkt[13] & 0xF0) >>> 4) * 4;
        int flags = pkt[14] & 0xFF;
        return flags == Ipv6TcpPacketCodec.FLAG_ACK && tcpHeaderLen >= 20 && pkt.length == 1 + tcpHeaderLen;
    }

    private static boolean isUtunTcpDataWithAck(byte[] pkt, int srcPort, int dstPort, long ackNum) {
        if (pkt == null || pkt.length < 22 || (pkt[0] & 0xFF) != IdsUtunPacketCodec.HEADER_TCP_UNCOMPRESSED) {
            return false;
        }
        if (readU16(pkt, 1) != srcPort || readU16(pkt, 3) != dstPort) {
            return false;
        }
        int tcpHeaderLen = ((pkt[13] & 0xF0) >>> 4) * 4;
        int flags = pkt[14] & 0xFF;
        return (flags & Ipv6TcpPacketCodec.FLAG_ACK) != 0
                && readU32(pkt, 9) == ackNum
                && tcpHeaderLen >= 20
                && pkt.length > 1 + tcpHeaderLen;
    }

    private static int protectionClassForTopic(String topic) {
        if (NSURL_SESSION_PROXY_TOPIC.equals(topic)) {
            return IdsControlChannelCrypto.PROTECTION_CLASS_D; // 2 = Class D (com.apple.private.alloy.nsurlsessionproxy.plist)
        }
        if (NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(topic)
                || PbBridgeCodec.SERVICE.equals(topic)
                || PairedSyncCodec.PREFERRED_SERVICE.equals(topic)
                || "com.apple.private.alloy.sockpuppet".equals(topic)
                || "com.apple.private.alloy.watchconnectivity".equals(topic)
                || isHealthSyncTopic(topic)) {
            return IdsControlChannelCrypto.PROTECTION_CLASS_C; // 0 = Class C (IDSDataProtectionClassC)
        }
        return IdsControlChannelCrypto.PROTECTION_CLASS_D; // 2 = Class D (IDSDataProtectionClassD)
    }

    private static boolean isValidProtectionClass(int protectionClass) {
        return protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_C
                || protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_A
                || protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_D;
    }

    private static int lanePriority(DataLane lane) {
        if (lane == null || lane.name == null || lane.name.isBlank()) {
            return -1;
        }
        String lower = lane.name.toLowerCase(Locale.ROOT);
        if (lower.contains("-urgent") || lower.equals("urgent")) {
            return IdsUtunConnectionName.PRIORITY_URGENT;
        }
        if (lower.contains("-sync") || lower.equals("sync")) {
            return IdsUtunConnectionName.PRIORITY_SYNC;
        }
        if (lower.contains("-default") || lower.equals("default")) {
            return IdsUtunConnectionName.PRIORITY_DEFAULT;
        }
        return -1;
    }

    private static int resolveInboundPriority(DataLane lane, int inboundPriority) {
        if (inboundPriority == IdsUtunConnectionName.PRIORITY_SYNC
                || inboundPriority == IdsUtunConnectionName.PRIORITY_DEFAULT
                || inboundPriority == IdsUtunConnectionName.PRIORITY_URGENT) {
            return inboundPriority;
        }
        return lanePriority(lane);
    }

    private static int priorityCodeFromPriority(int priority, int fallbackCode) {
        return switch (priority) {
            case IdsUtunConnectionName.PRIORITY_SYNC -> 1;
            case IdsUtunConnectionName.PRIORITY_DEFAULT -> 2;
            case IdsUtunConnectionName.PRIORITY_URGENT -> 3;
            default -> fallbackCode;
        };
    }

    private static long sendStatelessUtunRst(
            byte[] incomingIpv6,
            int localPort,
            int remotePort,
            List<byte[]> outbound) {
        Ipv6TcpPacketCodec.Packet seg = Ipv6TcpPacketCodec.decode(incomingIpv6, false);
        long rstSeq = seg.acknowledgement & 0xFFFF_FFFFL;
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] rstIpv6 = Ipv6TcpPacketCodec.encode(
                zero,
                zero,
                localPort,
                remotePort,
                rstSeq,
                0L,
                Ipv6TcpPacketCodec.FLAG_RST,
                0,
                0,
                new byte[0],
                new byte[0]);
        try {
            outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(rstIpv6));
        } finally {
            Arrays.fill(rstIpv6, (byte) 0);
        }
        return rstSeq;
    }

    private static boolean startsWithBplistHeader(byte[] bytes, int offset) {
        return bytes != null
                && bytes.length >= offset + 8
                && bytes[offset] == 'b'
                && bytes[offset + 1] == 'p'
                && bytes[offset + 2] == 'l'
                && bytes[offset + 3] == 'i'
                && bytes[offset + 4] == 's'
                && bytes[offset + 5] == 't'
                && bytes[offset + 6] == '0'
                && bytes[offset + 7] == '0';
    }

    private static byte[] encodePlaintextOtrMessage(
            int version,
            int protectionClass,
            int priorityCode,
            int streamId,
            long sequence,
            byte[] innerFrame) {
        return encodeOtrMessage(version, false, false, protectionClass, priorityCode, streamId, sequence, innerFrame);
    }

    private static byte[] encodeOtrMessage(
            int version,
            boolean encrypted,
            boolean shouldEncrypt,
            int protectionClass,
            int priorityCode,
            int streamId,
            long sequence,
            byte[] payload) {
        int bodyLen = 8 + payload.length;
        byte[] out = new byte[5 + bodyLen];
        out[0] = (byte) SOCKETPAIR_CMD_OTR;
        out[1] = (byte) ((bodyLen >>> 24) & 0xFF);
        out[2] = (byte) ((bodyLen >>> 16) & 0xFF);
        out[3] = (byte) ((bodyLen >>> 8) & 0xFF);
        out[4] = (byte) (bodyLen & 0xFF);
        int verBits = (version & 0x0F)
                | (encrypted ? 0x80 : 0)
                | (shouldEncrypt ? 0x40 : 0);
        out[5] = (byte) verBits;
        out[6] = (byte) ((protectionClass & 0x03) | ((priorityCode & 0x03) << 6));
        out[7] = (byte) ((streamId >>> 8) & 0xFF);
        out[8] = (byte) (streamId & 0xFF);
        out[9] = (byte) ((sequence >>> 24) & 0xFF);
        out[10] = (byte) ((sequence >>> 16) & 0xFF);
        out[11] = (byte) ((sequence >>> 8) & 0xFF);
        out[12] = (byte) (sequence & 0xFF);
        System.arraycopy(payload, 0, out, 13, payload.length);
        return out;
    }

    // ---- Apple SecOTR Negotiation (0x0A) & Encrypted 0x18 Handling ----

    /**
     * Parses Apple {@code IDSUTunControlChannel} {@code TYPE_OTR_NEGOTIATION (0x0A)}:
     * {@code [0x0A][u8 version=1][u16be tokenLen][token UTF-8][u32be count][u16be dataLen][data]}.
     */
    private void handleOtrNegotiationControlMessage(
            byte[] raw,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (raw == null || raw.length < 4) {
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    "TYPE_OTR_NEGOTIATION(0x0A) too short: bytes=" + (raw == null ? 0 : raw.length)));
            return;
        }
        int version = raw[1] & 0xFF;
        if (version != OTR_CONTROL_MESSAGE_VERSION) {
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(Locale.US, "Unsupported OTR negotiation control version=%d bytes=%d", version, raw.length)));
            return;
        }
        int tokenLen = readU16(raw, 2);
        int offset = 4;
        String token = "";
        if (tokenLen > 0) {
            if (offset + tokenLen > raw.length) {
                events.add(new Event(
                        EventKind.OTR_CRYPTO_ERROR,
                        String.format(Locale.US, "Truncated OTR negotiation token: tokenLen=%d bytes=%d", tokenLen, raw.length)));
                return;
            }
            token = new String(raw, offset, tokenLen, StandardCharsets.UTF_8);
            offset += tokenLen;
        }
        if (raw.length - offset < 6) {
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(Locale.US, "Truncated OTR negotiation header after token=%s remaining=%d", token, raw.length - offset)));
            return;
        }
        long count = readU32(raw, offset);
        int dataLen = readU16(raw, offset + 4);
        offset += 6;
        if (offset + dataLen > raw.length || dataLen == 0) {
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(
                            Locale.US,
                            "Invalid OTR negotiation payload length: token=%s count=0x%08X dataLen=%d remaining=%d",
                            token, count, dataLen, raw.length - offset)));
            return;
        }
        byte[] negotiationData = Arrays.copyOfRange(raw, offset, offset + dataLen);
        otrNegotiationsRx++;
        int akePacketType = (negotiationData.length >= 3 && negotiationData[0] == 0x00 && negotiationData[1] == 0x02)
                ? (negotiationData[2] & 0xFF)
                : -1;
        int protClass = parseProtectionClassFromOtrToken(token);
        int prio = parsePriorityFromOtrToken(token);
        rememberOtrTokenSuffix(token, prio);
        events.add(new Event(
                EventKind.OTR_NEGOTIATION_RX,
                String.format(
                        Locale.US,
                        "token=%s protClass=%s(%d) prio=%d count=0x%08X akeType=0x%02X dataBytes=%d",
                        token,
                        protectionClassName(protClass),
                        protClass,
                        prio,
                        count,
                        akePacketType & 0xFF,
                        dataLen)));
        try {
            OtrSessionEntry entry = getOrCreateOtrSession(token, protClass, prio);
            if (entry == null) {
                events.add(new Event(
                        EventKind.OTR_CRYPTO_ERROR,
                        String.format(
                                Locale.US,
                                "Cannot negotiate SecOTR for token=%s protClass=%s(%d): missing local signer or peer public key",
                                token, protectionClassName(protClass), protClass)));
                return;
            }
            boolean wasReady = entry.session.isReady();
            entry.lastNegotiationRxAtMs = nowMs;
            byte[] replyData = entry.session.processNegotiationPacket(negotiationData);
            try {
                if (replyData != null && replyData.length > 0) {
                    entry.negotiationCount = count;
                    sendOtrNegotiationControlMessage(token, count, replyData, outbound, events);
                }
            } finally {
                if (replyData != null) {
                    Arrays.fill(replyData, (byte) 0);
                }
            }
            if (entry.session.isReady() && (!wasReady || akePacketType == IdsSecOtrSession.MSG_REVEAL_SIGNATURE
                    || akePacketType == IdsSecOtrSession.MSG_SIGNATURE)) {
                entry.negotiationCount = count;
                int flushed = flushPendingOtrOutbound(entry, outbound, events);
                events.add(new Event(
                        EventKind.OTR_SESSION_READY,
                        String.format(
                                Locale.US,
                                "token=%s protClass=%s(%d) prio=%d count=0x%08X flushedQueued=%d",
                                token,
                                protectionClassName(protClass),
                                protClass,
                                prio,
                                count,
                                flushed)));
            }
        } catch (Exception otrFailure) {
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(
                            Locale.US,
                            "SecOTR AKE failed for token=%s protClass=%s(%d): %s",
                            token,
                            protectionClassName(protClass),
                            protClass,
                            safeExceptionReason(otrFailure))));
        } finally {
            Arrays.fill(negotiationData, (byte) 0);
        }
    }

    private void handleEncryptedOtrFrame(
            DataLane lane,
            int version,
            boolean shouldEncrypt,
            int protectionClass,
            int priority,
            int streamId,
            long seq,
            byte[] encryptedPayload,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events,
            int depth) {
        OtrSessionEntry entry = findReadyOtrSession(lane, priority, protectionClass);
        if (entry == null) {
            otrDecryptFailures++;
            String targetToken = canonicalOtrToken(lane, priority, protectionClass);
            events.add(new Event(
                    EventKind.SOCKETPAIR_OTR_RX,
                    String.format(
                            Locale.US,
                            "cmd=0x18(OTRMessage) lane=%s ver=%d enc=true shouldEnc=%s protClass=%s(%d) prio=%d streamId=%d seq=%d payloadBytes=%d decrypted=false(noReadySession token=%s)",
                            lane.name, version, shouldEncrypt,
                            protectionClassName(protectionClass), protectionClass,
                            priority, streamId, seq, encryptedPayload.length, targetToken)));
            initiateOtrNegotiationIfAllowed(targetToken, protectionClass, priority, false, nowMs, outbound, events);
            return;
        }
        byte[] plaintext = null;
        try {
            plaintext = entry.session.verifyAndExposeMessage(encryptedPayload);
            String innerKind = classifyOtrPayload(plaintext);
            events.add(new Event(
                    EventKind.SOCKETPAIR_OTR_RX,
                    String.format(
                            Locale.US,
                            "cmd=0x18(OTRMessage) lane=%s ver=%d enc=true shouldEnc=%s protClass=%s(%d) prio=%d streamId=%d seq=%d payloadBytes=%d decrypted=true plainBytes=%d inner=%s",
                            lane.name, version, shouldEncrypt,
                            protectionClassName(protectionClass), protectionClass,
                            priority, streamId, seq, encryptedPayload.length,
                            plaintext.length, innerKind)));
            dispatchPlaintextOtrPayload(
                    lane, plaintext, seq,
                    true,
                    isValidProtectionClass(protectionClass) ? protectionClass : -1,
                    priority > 0 ? priority : -1,
                    true, version,
                    nowMs, outbound, events, depth);
        } catch (Exception decryptFailure) {
            otrDecryptFailures++;
            events.add(new Event(
                    EventKind.OTR_CRYPTO_ERROR,
                    String.format(
                            Locale.US,
                            "SecOTR decrypt failed for token=%s lane=%s protClass=%s(%d) seq=%d (%s); initiating re-negotiation",
                            entry.token, lane.name,
                            protectionClassName(protectionClass), protectionClass,
                            seq, safeExceptionReason(decryptFailure))));
            initiateOtrNegotiationIfAllowed(entry.token, protectionClass, priority, true, nowMs, outbound, events);
        } finally {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    private int flushPendingOtrOutbound(
            OtrSessionEntry readyEntry,
            List<byte[]> outbound,
            List<Event> events) {
        if (readyEntry == null || !readyEntry.session.isReady()) {
            return 0;
        }
        List<PendingOtrTx> toFlush = new ArrayList<>();
        while (!readyEntry.pendingOutbound.isEmpty()) {
            PendingOtrTx p = readyEntry.pendingOutbound.pollFirst();
            if (p != null) {
                toFlush.add(p);
            }
        }
        // Also drain any sibling token entry for the same (protectionClass, priority) in case
        // Watch negotiated with a slightly different _otrTokenIdentifier suffix.
        for (OtrSessionEntry other : otrSessionsByToken.values()) {
            if (other != readyEntry
                    && other.protectionClass == readyEntry.protectionClass
                    && (other.priority == readyEntry.priority || other.priority < 0 || readyEntry.priority < 0)) {
                while (!other.pendingOutbound.isEmpty()) {
                    PendingOtrTx p = other.pendingOutbound.pollFirst();
                    if (p != null) {
                        toFlush.add(p);
                    }
                }
            }
        }
        int flushed = 0;
        for (PendingOtrTx pending : toFlush) {
            byte[] encrypted = null;
            byte[] wrapped = null;
            try (pending) {
                if (pending.lane == null
                        || pending.lane.tcp == null
                        || pending.lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
                    continue;
                }
                encrypted = readyEntry.session.signAndProtectMessage(pending.payload);
                wrapped = encodeOtrMessage(
                        pending.lane.otrVersion,
                        true,
                        true,
                        pending.protectionClass,
                        pending.priorityCode,
                        pending.streamId,
                        pending.sequence,
                        encrypted);
                addEncodedTcpPackets(pending.lane.tcp.send(wrapped), outbound);
                otrEncryptedFramesTx++;
                flushed++;
            } catch (Exception flushFailure) {
                if (events != null) {
                    events.add(new Event(
                            EventKind.OTR_CRYPTO_ERROR,
                            String.format(
                                    Locale.US,
                                    "SecOTR flush failed for token=%s seq=%d: %s",
                                    readyEntry.token, pending.sequence, safeExceptionReason(flushFailure))));
                }
            } finally {
                if (wrapped != null) {
                    Arrays.fill(wrapped, (byte) 0);
                }
                if (encrypted != null) {
                    Arrays.fill(encrypted, (byte) 0);
                }
            }
        }
        return flushed;
    }

    private void initiateOtrNegotiationIfAllowed(
            String token,
            int protectionClass,
            int priority,
            boolean forceResetOnDecryptFailure,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (controlStream == null || !controlTcpEstablished) {
            return;
        }
        try {
            OtrSessionEntry entry = getOrCreateOtrSession(token, protectionClass, priority);
            if (entry == null) {
                if (events != null) {
                    events.add(new Event(
                            EventKind.OTR_CRYPTO_ERROR,
                            String.format(
                                    Locale.US,
                                    "Cannot initiate SecOTR for token=%s protClass=%s(%d): missing local signer or peer public key",
                                    token, protectionClassName(protectionClass), protectionClass)));
                }
                return;
            }
            if (entry.lastInitiatedAtMs != Long.MIN_VALUE
                    && (nowMs - entry.lastInitiatedAtMs) < OTR_RENEGOTIATION_COOLDOWN_MS) {
                return;
            }
            if (!forceResetOnDecryptFailure
                    && !entry.session.isReady()
                    && entry.lastNegotiationRxAtMs != Long.MIN_VALUE
                    && (nowMs - entry.lastNegotiationRxAtMs) < OTR_RENEGOTIATION_COOLDOWN_MS) {
                return;
            }
            entry.lastInitiatedAtMs = nowMs;
            entry.negotiationCount = (entry.negotiationCount + 1L) & 0xFFFF_FFFFL;
            if (entry.negotiationCount == 0L) {
                entry.negotiationCount = 1L;
            }
            byte[] startPkt = entry.session.createStartPacket();
            try {
                sendOtrNegotiationControlMessage(entry.token, entry.negotiationCount, startPkt, outbound, events);
            } finally {
                Arrays.fill(startPkt, (byte) 0);
            }
        } catch (Exception initFailure) {
            if (events != null) {
                events.add(new Event(
                        EventKind.OTR_CRYPTO_ERROR,
                        String.format(
                                Locale.US,
                                "Failed to initiate SecOTR for token=%s: %s",
                                token, safeExceptionReason(initFailure))));
            }
        }
    }

    private void sendOtrNegotiationControlMessage(
            String token,
            long count,
            byte[] negotiationData,
            List<byte[]> outbound,
            List<Event> events) {
        byte[] encoded = encodeOtrNegotiationControlMessage(token, count, negotiationData);
        int akeType = (negotiationData.length >= 3 && negotiationData[0] == 0x00 && negotiationData[1] == 0x02)
                ? (negotiationData[2] & 0xFF)
                : -1;
        try {
            boolean sent = sendControlPayload(encoded, outbound, events);
            if (sent) {
                otrNegotiationsTx++;
            }
            if (events != null) {
                events.add(new Event(
                        EventKind.OTR_NEGOTIATION_TX,
                        String.format(
                                Locale.US,
                                "token=%s count=0x%08X akeType=0x%02X dataBytes=%d sent=%s ctrlEnc=%s",
                                token, count, akeType & 0xFF, negotiationData.length, sent, controlChannelEncrypted)));
            }
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    static byte[] encodeOtrNegotiationControlMessage(String token, long count, byte[] negotiationData) {
        byte[] tokenBytes = token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
        if (tokenBytes.length > 0xFFFF || negotiationData.length > 0xFFFF) {
            throw new IllegalArgumentException("OTR negotiation message exceeds u16 wire field");
        }
        byte[] out = new byte[1 + 1 + 2 + tokenBytes.length + 4 + 2 + negotiationData.length];
        int p = 0;
        out[p++] = (byte) IdsControlChannelCodec.TYPE_OTR_NEGOTIATION;
        out[p++] = (byte) OTR_CONTROL_MESSAGE_VERSION;
        out[p++] = (byte) ((tokenBytes.length >>> 8) & 0xFF);
        out[p++] = (byte) (tokenBytes.length & 0xFF);
        System.arraycopy(tokenBytes, 0, out, p, tokenBytes.length);
        p += tokenBytes.length;
        out[p++] = (byte) ((count >>> 24) & 0xFF);
        out[p++] = (byte) ((count >>> 16) & 0xFF);
        out[p++] = (byte) ((count >>> 8) & 0xFF);
        out[p++] = (byte) (count & 0xFF);
        out[p++] = (byte) ((negotiationData.length >>> 8) & 0xFF);
        out[p++] = (byte) (negotiationData.length & 0xFF);
        System.arraycopy(negotiationData, 0, out, p, negotiationData.length);
        return out;
    }

    private OtrSessionEntry getOrCreateOtrSession(String token, int protectionClass, int priority) throws Exception {
        OtrSessionEntry existing = otrSessionsByToken.get(token);
        if (existing != null) {
            return existing;
        }
        byte[] peerMpKey = peerPublicKeyForProtectionClass(protectionClass);
        if (peerMpKey == null) {
            return null;
        }
        IdsSecOtrSession.LocalIdentitySigner signer = localOtrSignerForProtectionClass(protectionClass);
        if (signer == null) {
            return null;
        }
        byte[] peerPoint65 = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(peerMpKey);
        try {
            IdsSecOtrSession session = new IdsSecOtrSession(random, signer, peerPoint65, true);
            OtrSessionEntry entry = new OtrSessionEntry(token, protectionClass, priority, session);
            otrSessionsByToken.put(token, entry);
            return entry;
        } finally {
            Arrays.fill(peerPoint65, (byte) 0);
        }
    }

    private OtrSessionEntry findReadyOtrSession(DataLane lane, int priority, int protectionClass) {
        String canonical = canonicalOtrToken(lane, priority, protectionClass);
        OtrSessionEntry direct = otrSessionsByToken.get(canonical);
        if (direct != null && direct.session.isReady()) {
            return direct;
        }
        // Fallback: match by (priority, protectionClass) in case Watch uses a different _otrTokenIdentifier suffix
        for (OtrSessionEntry entry : otrSessionsByToken.values()) {
            if (entry.protectionClass == protectionClass
                    && (entry.priority == priority || entry.priority < 0)
                    && entry.session.isReady()) {
                return entry;
            }
        }
        return null;
    }

    private String canonicalOtrToken(DataLane lane, int priority, int protectionClass) {
        boolean useNamed = peerHello != null && (peerHello.capabilityFlags & 0x40L) != 0L;
        if (useNamed) {
            String suffix = observedOtrTokenSuffixByPriority.get(priority);
            if (suffix == null || suffix.isBlank()) {
                int lanePrio = lanePriority(lane);
                if (lane != null
                        && lane.name != null
                        && !lane.name.isBlank()
                        && (lanePrio <= 0 || lanePrio == priority)) {
                    suffix = lane.name.replace('-', '_');
                } else {
                    suffix = defaultOtrTokenSuffixForPriority(priority);
                }
            }
            return "idsotr-" + priority + "-" + protectionClass + "-" + suffix;
        }
        return "idsotr-" + priority + "-" + protectionClass;
    }

    private static String defaultOtrTokenSuffixForPriority(int priority) {
        return switch (priority) {
            case IdsUtunConnectionName.PRIORITY_SYNC -> "UTunDelivery_Default_Sync";
            case IdsUtunConnectionName.PRIORITY_DEFAULT -> "UTunDelivery_Default_Default";
            default -> "UTunDelivery_Default_Urgent";
        };
    }

    private void rememberOtrTokenSuffix(String token, int priority) {
        if (token == null || priority <= 0) {
            return;
        }
        String[] parts = token.split("-", 4);
        if (parts.length == 4 && "idsotr".equals(parts[0]) && !parts[3].isBlank()) {
            observedOtrTokenSuffixByPriority.put(priority, parts[3]);
        }
    }

    private static int parseProtectionClassFromOtrToken(String token) {
        if (token == null || token.isBlank()) {
            return IdsControlChannelCrypto.PROTECTION_CLASS_C;
        }
        String[] parts = token.split("-");
        if (parts.length >= 3 && "idsotr".equals(parts[0])) {
            try {
                int c = Integer.parseInt(parts[2]);
                if (c >= 0 && c <= 2) {
                    return c;
                }
            } catch (NumberFormatException ignored) {
                // Fall through to topic lookup
            }
        }
        if (parts.length >= 3) {
            // Legacy 0x17 per-topic token: <topic>-<priority>-<fileXfer>
            int lastDash = token.lastIndexOf('-');
            int prevDash = lastDash > 0 ? token.lastIndexOf('-', lastDash - 1) : -1;
            if (prevDash > 0) {
                return protectionClassForTopic(token.substring(0, prevDash));
            }
        }
        return IdsControlChannelCrypto.PROTECTION_CLASS_C;
    }

    private static int parsePriorityFromOtrToken(String token) {
        if (token == null || token.isBlank()) {
            return -1;
        }
        String[] parts = token.split("-");
        if (parts.length >= 3 && "idsotr".equals(parts[0])) {
            try {
                return Integer.parseInt(parts[1]);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        if (parts.length >= 3) {
            try {
                return Integer.parseInt(parts[parts.length - 2]);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    private byte[] peerPublicKeyForProtectionClass(int wireProtectionClass) {
        return switch (wireProtectionClass) {
            case IdsControlChannelCrypto.PROTECTION_CLASS_C -> peerClassCPublicKey;
            case IdsControlChannelCrypto.PROTECTION_CLASS_A -> peerClassAPublicKey;
            case IdsControlChannelCrypto.PROTECTION_CLASS_D -> peerClassDPublicKey;
            default -> null;
        };
    }

    private IdsSecOtrSession.LocalIdentitySigner localOtrSignerForProtectionClass(int wireProtectionClass) {
        if (controlChannelCrypto != null) {
            try {
                byte[] probe = controlChannelCrypto.copyLocalOtrSigningPoint(wireProtectionClass);
                Arrays.fill(probe, (byte) 0);
                return new IdsSecOtrSession.LocalIdentitySigner() {
                    @Override
                    public byte[] copyLocalSigningPoint65() throws Exception {
                        return controlChannelCrypto.copyLocalOtrSigningPoint(wireProtectionClass);
                    }

                    @Override
                    public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                        return controlChannelCrypto.signOtrAkeHash(wireProtectionClass, mbHash32);
                    }
                };
            } catch (UnsupportedOperationException unsupportedByTestStub) {
                // Fall through to ephemeral identity if available
            } catch (Exception ignored) {
                return null;
            }
        }
        if (ephemeralMessageProtection != null) {
            IdsMessageProtectionIdentity eph = ephemeralMessageProtection;
            return new IdsSecOtrSession.LocalIdentitySigner() {
                @Override
                public byte[] copyLocalSigningPoint65() {
                    return eph.copyOtrSigningPoint65(wireProtectionClass);
                }

                @Override
                public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                    return eph.signOtrAkeHash(wireProtectionClass, mbHash32, random);
                }
            };
        }
        return null;
    }

    private static boolean isCompleteSocketPairFrame(byte[] bytes) {
        if (bytes == null || bytes.length < IdsSocketPairCodec.HEADER_LENGTH) {
            return false;
        }
        long declared = readU32(bytes, 1);
        return declared == (bytes.length - IdsSocketPairCodec.HEADER_LENGTH);
    }

    private static String classifyOtrPayload(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return "empty";
        }
        if (isCompleteSocketPairFrame(payload)) {
            int innerCmd = payload[0] & 0xFF;
            if ((innerCmd == IdsSocketPairCodec.COMMAND_ACK
                    || innerCmd == IdsSocketPairCodec.COMMAND_EXPIRED_ACK)
                    && payload.length >= 9) {
                return String.format(
                        Locale.US,
                        "SocketPair(0x%02X/%s seq=%d)",
                        innerCmd,
                        socketPairCommandName(innerCmd),
                        readU32(payload, 5));
            }
            return String.format(Locale.US, "SocketPair(0x%02X/%s)", innerCmd, socketPairCommandName(innerCmd));
        }
        if (payload.length >= 4
                && payload[0] == '?'
                && payload[1] == 'O'
                && payload[2] == 'T'
                && payload[3] == 'R') {
            return "OTR-ASCII";
        }
        if (payload.length >= 8
                && payload[0] == 'b' && payload[1] == 'p' && payload[2] == 'l' && payload[3] == 'i'
                && payload[4] == 's' && payload[5] == 't' && payload[6] == '0' && payload[7] == '0') {
            return "bplist00";
        }
        return "opaque";
    }

    private static String protectionClassName(int protectionClass) {
        return switch (protectionClass) {
            case IdsControlChannelCrypto.PROTECTION_CLASS_C -> "C";
            case IdsControlChannelCrypto.PROTECTION_CLASS_A -> "A";
            case IdsControlChannelCrypto.PROTECTION_CLASS_D -> "D";
            default -> "Unknown";
        };
    }

    private static boolean isDataSubclassSocketPairCommand(int cmd) {
        return (cmd >= 0x08 && cmd <= 0x14)
                || (cmd >= 0x19 && cmd <= 0x24)
                || cmd == 0x26
                || (cmd >= 0x29 && cmd <= 0x32);
    }

    private static String tryExtractCommonTopic(byte[] body) {
        if (body == null || body.length < 15) {
            return null;
        }
        int flags = body[6] & 0xFF;
        if ((flags & IdsSocketPairCodec.FLAG_HAS_TOPIC) == 0) {
            return null;
        }
        int off = 7;
        long respLen = readU32(body, off);
        off += 4;
        if (respLen > body.length - off) {
            return null;
        }
        off += (int) respLen;
        if (off + 4 > body.length) {
            return null;
        }
        long uuidLen = readU32(body, off);
        off += 4;
        if (uuidLen > body.length - off) {
            return null;
        }
        off += (int) uuidLen;
        if (off + 4 > body.length) {
            return null;
        }
        long topicLen = readU32(body, off);
        off += 4;
        if (topicLen <= 0 || topicLen > 256 || topicLen > body.length - off) {
            return null;
        }
        return sanitizeAsciiLabel(body, off, (int) topicLen);
    }

    private static String socketPairCommandName(int cmd) {
        return switch (cmd) {
            case 0x00 -> "DataMessage";
            case 0x01 -> "AckMessage";
            case 0x02 -> "KeepAliveMessage";
            case 0x03 -> "ProtobufMessage";
            case 0x04 -> "Handshake";
            case 0x05 -> "EncryptedMessage";
            case 0x06 -> "DictionaryMessage";
            case 0x07 -> "AppAckMessage";
            case 0x08 -> "SessionInvitationMessage";
            case 0x09 -> "SessionAcceptMessage";
            case 0x0a -> "SessionDeclineMessage";
            case 0x0b -> "SessionCancelMessage";
            case 0x0c -> "SessionMessage";
            case 0x0d -> "SessionEndMessage";
            case 0x0e -> "SMSTextMessage";
            case 0x0f -> "SMSTextDownloadMessage";
            case 0x10 -> "SMSOutgoing";
            case 0x11 -> "SMSDownloadOutgoing";
            case 0x12 -> "SMSDeliveryReceipt";
            case 0x13 -> "SMSReadReceipt";
            case 0x14 -> "SMSFailure";
            case 0x15 -> "FragmentedMessage";
            case 0x16 -> "ResourceTransferMessage";
            case 0x17 -> "OTREncryptedMessage";
            case 0x18 -> "OTRMessage";
            case 0x19 -> "ProxyOutgoingNiceMessage";
            case 0x1a -> "ProxyIncomingNiceMessage";
            case 0x1b -> "TextMessage";
            case 0x1c -> "DeliveryReceipt";
            case 0x1d -> "ReadReceipt";
            case 0x1e -> "AttachmentMessage";
            case 0x1f -> "PlayedReceipt";
            case 0x20 -> "SavedReceipt";
            case 0x21 -> "ReflectedDeliveryReceipt";
            case 0x22 -> "GenericCommandMessage";
            case 0x23 -> "GenericGroupMessageCommand";
            case 0x24 -> "LocationShareOfferCommand";
            case 0x25 -> "ExpiredAckMessage";
            case 0x26 -> "ErrorMessage";
            case 0x27 -> "ServiceMapMessage";
            case 0x29 -> "SessionReinitiateMessage";
            default -> "Unknown";
        };
    }

    private static String sanitizeAsciiLabel(byte[] data, int offset, int length) {
        int clamped = Math.min(length, 128);
        StringBuilder sb = new StringBuilder(clamped);
        for (int i = 0; i < clamped; i++) {
            int b = data[offset + i] & 0xFF;
            if (b >= 0x20 && b <= 0x7E) {
                sb.append((char) b);
            } else {
                sb.append('?');
            }
        }
        return sb.toString();
    }

    private static int readU16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static long readU32(byte[] data, int offset) {
        return ((data[offset] & 0xFFL) << 24)
                | ((data[offset + 1] & 0xFFL) << 16)
                | ((data[offset + 2] & 0xFFL) << 8)
                | (data[offset + 3] & 0xFFL);
    }

    private DataLane findReadyLaneByName(String laneName) {
        if (laneName == null || laneName.isBlank()) {
            return null;
        }
        for (DataLane lane : dataLanes) {
            if (lane.tcpEstablished
                    && lane.handshakeReceived
                    && lane.tcp != null
                    && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED
                    && laneName.equals(lane.name)) {
                return lane;
            }
        }
        return null;
    }

    private DataLane selectLaneForOperationalSend(
            String topic,
            String preferredLaneName,
            int effectiveProtectionClass,
            int preferredPriority) {
        DataLane preferred = findReadyLaneByName(preferredLaneName);
        if (preferred != null) {
            return preferred;
        }
        if (preferredPriority == IdsUtunConnectionName.PRIORITY_SYNC
                || preferredPriority == IdsUtunConnectionName.PRIORITY_DEFAULT
                || preferredPriority == IdsUtunConnectionName.PRIORITY_URGENT) {
            DataLane priorityMatched = findReadyLaneByPriority(effectiveProtectionClass, preferredPriority);
            if (priorityMatched != null) {
                return priorityMatched;
            }
            if (preferredPriority == IdsUtunConnectionName.PRIORITY_SYNC) {
                DataLane defaultFallback = findReadyLaneByPriority(
                        effectiveProtectionClass, IdsUtunConnectionName.PRIORITY_DEFAULT);
                if (defaultFallback != null) {
                    return defaultFallback;
                }
            }
        }
        DataLane classCLane = findReadyClassCLane();
        DataLane classDLane = findReadyClassDLane();
        if (effectiveProtectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_C) {
            return classCLane != null ? classCLane : classDLane;
        }
        return classDLane != null ? classDLane : classCLane;
    }

    private DataLane findReadyLaneByPriority(int effectiveProtectionClass, int preferredPriority) {
        DataLane exactClassMatch = null;
        DataLane unifiedMatch = null;
        DataLane anyPriorityMatch = null;
        for (DataLane lane : dataLanes) {
            if (!lane.tcpEstablished
                    || !lane.handshakeReceived
                    || lane.tcp == null
                    || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
                continue;
            }
            if (lanePriority(lane) != preferredPriority) {
                continue;
            }
            if (anyPriorityMatch == null) {
                anyPriorityMatch = lane;
            }
            if (effectiveProtectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_C) {
                if (lane.isClassC() && exactClassMatch == null) {
                    exactClassMatch = lane;
                } else if (lane.isUnifiedNonIpsec() && unifiedMatch == null) {
                    unifiedMatch = lane;
                }
            } else {
                if (lane.isClassD() && exactClassMatch == null) {
                    exactClassMatch = lane;
                } else if (lane.isUnifiedNonIpsec() && unifiedMatch == null) {
                    unifiedMatch = lane;
                }
            }
        }
        if (exactClassMatch != null) {
            return exactClassMatch;
        }
        return unifiedMatch != null ? unifiedMatch : anyPriorityMatch;
    }

    private DataLane findReadyClassDLane() {
        DataLane fallback = null;
        for (DataLane lane : dataLanes) {
            if ((lane.isClassD() || lane.isUnifiedNonIpsec()) && lane.tcpEstablished && lane.handshakeReceived) {
                if (lane.isUrgent()) {
                    return lane;
                }
                fallback = lane;
            }
        }
        return fallback;
    }

    private DataLane findReadyClassCLane() {
        DataLane fallback = null;
        for (DataLane lane : dataLanes) {
            if (lane.isClassC() && lane.tcpEstablished && lane.handshakeReceived) {
                if (lane.isUrgent()) {
                    return lane;
                }
                fallback = lane;
            }
        }
        if (fallback != null) {
            return fallback;
        }
        for (DataLane lane : dataLanes) {
            if (lane.isUnifiedNonIpsec() && lane.tcpEstablished && lane.handshakeReceived) {
                if (lane.isUrgent()) {
                    return lane;
                }
                fallback = lane;
            }
        }
        return fallback;
    }

    private void removeDataLane(DataLane lane) {
        if (lane == null) {
            return;
        }
        dataLanes.remove(lane);
        lanesByLocalGuid.remove(lane.localGuid);
        if (lanesByKey.get(lane.laneKey) == lane) {
            lanesByKey.remove(lane.laneKey);
        }
        lane.close();
    }

    private boolean hasAnyLaneOnLocalPort(int localPort) {
        for (DataLane lane : dataLanes) {
            if (lane.localPort == localPort) {
                return true;
            }
        }
        return false;
    }

    private boolean hasOtherLaneWithTuple(int localPort, int remotePort, String excludedKey) {
        for (DataLane lane : dataLanes) {
            if (lane.localPort == localPort
                    && lane.remotePort == remotePort
                    && !lane.laneKey.equals(excludedKey)) {
                return true;
            }
        }
        return false;
    }

    private int allocateLocalDataPort() {
        for (int attempt = 0; attempt < (MAX_LOCAL_DATA_PORT - FIRST_LOCAL_DATA_PORT + 1); attempt++) {
            int candidate = nextLocalDataPort;
            nextLocalDataPort = candidate >= MAX_LOCAL_DATA_PORT ? FIRST_LOCAL_DATA_PORT : candidate + 1;
            if (!hasAnyLaneOnLocalPort(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Local UTun TCP data ports exhausted");
    }

    private long nextIsn() {
        return random.nextInt() & 0xFFFF_FFFFL;
    }

    private static void addEncodedTcpPackets(List<byte[]> syntheticIpv6Packets, List<byte[]> outbound) {
        for (byte[] ipv6 : syntheticIpv6Packets) {
            try {
                outbound.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6));
            } finally {
                Arrays.fill(ipv6, (byte) 0);
            }
        }
    }

    private static IdsControlChannelCodec.HelloMessage tryDecodeBareHello(byte[] payload) {
        if (payload == null || payload.length < 2) {
            return null;
        }
        try {
            return IdsControlChannelWireCodec.decodeLegacyHelloPayload(payload);
        } catch (IllegalArgumentException directError) {
            if ((payload[0] & 0xFF) != IdsControlChannelCodec.TYPE_HELLO && payload.length >= 4) {
                int declaredLen = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                if (declaredLen == payload.length - 2
                        && (payload[2] & 0xFF) == IdsControlChannelCodec.TYPE_HELLO) {
                    byte[] inner = Arrays.copyOfRange(payload, 2, payload.length);
                    try {
                        return IdsControlChannelWireCodec.decodeLegacyHelloPayload(inner);
                    } catch (IllegalArgumentException ignored) {
                        return null;
                    } finally {
                        Arrays.fill(inner, (byte) 0);
                    }
                }
            }
            return null;
        }
    }

    private static String sanitizeShortDiagnostic(String text) {
        if (text == null || text.isBlank()) {
            return "invalid";
        }
        StringBuilder sb = new StringBuilder(Math.min(text.length(), 80));
        for (int i = 0; i < text.length() && sb.length() < 80; i++) {
            char ch = text.charAt(i);
            if (ch >= 0x20 && ch < 0x7f) {
                sb.append(ch);
            } else {
                sb.append(' ');
            }
        }
        String clean = sb.toString().trim();
        return clean.isEmpty() ? "invalid" : clean;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("IdsUtunSession is closed");
        }
    }
}
