package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
    private static final long PROACTIVE_HELLO_DELAY_MS = 400L;
    private static final long PROACTIVE_SETUP_CHANNELS_DELAY_MS = 800L;
    private static final long DATA_ACTIVE_SYN_DELAY_MS = 300L;
    private static final long TCP_RETRANSMIT_INTERVAL_MS = 1_000L;
    private static final long KEEP_ALIVE_INTERVAL_MS = 15_000L;
    private static final int FIRST_LOCAL_DATA_PORT = 1025;
    private static final int MAX_LOCAL_DATA_PORT = 65_000;
    private static final int MAX_DATA_LANES = 32;
    private static final double APPLE_REFERENCE_UNIX_SECONDS = 978_307_200.0;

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
        NANOREGISTRY_PROPERTIES_SENT,
        NANOREGISTRY_WATCH_PROPERTIES_RX,
        ALLOY_MESSAGE_RX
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

    private static final class DataLane implements AutoCloseable {
        final int localPort;
        final String localGuid;
        final int protocol;
        final String account;
        final String service;
        final String name;
        final String laneKey;
        final IdsSocketPairCodec.StreamDecoder decoder = new IdsSocketPairCodec.StreamDecoder();
        final IdsSocketPairCodec.FragmentReassembler fragments = new IdsSocketPairCodec.FragmentReassembler();

        int remotePort;
        String remoteGuid;
        boolean setupCompleted;
        long setupRepliedAtMs;
        Ipv6TcpStream tcp;
        boolean tcpEstablished;
        boolean handshakeSent;
        boolean handshakeReceived;
        long lastRetransmitMs;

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

        boolean isUrgent() {
            return name != null && name.toLowerCase(Locale.ROOT).contains("urgent");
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

        @Override
        public void close() {
            if (tcp != null) {
                tcp.close();
                tcp = null;
            }
            decoder.close();
            fragments.close();
        }
    }

    private final SecureRandom random;
    private final UUID localInstanceId;
    private final UUID localIdsDeviceUuid;
    private final byte[] localBluetoothAddressLe6;
    private final boolean reconnectMode;
    private final long createdAtMs;

    private Ipv6TcpStream controlStream;
    private IdsControlChannelCodec.StreamDecoder controlDecoder =
            IdsControlChannelCodec.StreamDecoder.legacyLenient();
    private IdsServiceMapState serviceMap =
            new IdsServiceMapState(IdsServiceMapState.APPLE_FIRST_STREAM_ID);
    private final NanoRegistryReachabilityProbe reachabilityProbe = new NanoRegistryReachabilityProbe();

    private final Map<Integer, DataLane> lanesByLocalPort = new HashMap<>();
    private final Map<String, DataLane> lanesByLocalGuid = new HashMap<>();
    private final Map<String, DataLane> lanesByKey = new HashMap<>();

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

    private IdsControlChannelCodec.HelloMessage peerHello;
    private boolean localHelloSent;
    private long helloCompletedAtMs;
    private boolean proactiveChannelsRequested;

    private boolean classDReady;
    private boolean classCReady;
    private boolean compatibilityCheckSent;
    private boolean compatibilityConfigureSent;
    private boolean phoneSnapshotSent;
    private boolean watchPropertiesReceived;
    private String observedWatchProductType;
    private String observedWatchBuildVersion;

    private int utunTcpFramesRx;
    private int utunUdpFramesRx;
    private int lmCommandFramesRx;
    private int compressedFramesRx;
    private int encryptedLinkFramesRx;
    private int bareHelloFramesRx;
    private int unknownFramesRx;

    private boolean closed;

    private IdsUtunSession(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            boolean reconnectMode,
            long nowMs) {
        this.random = random == null ? new SecureRandom() : random;
        this.localInstanceId = UUID.randomUUID();
        this.localIdsDeviceUuid = localIdsDeviceUuid == null ? UUID.randomUUID() : localIdsDeviceUuid;
        this.localBluetoothAddressLe6 =
                localBluetoothAddressLe6 == null ? null : localBluetoothAddressLe6.clone();
        this.reconnectMode = reconnectMode;
        this.createdAtMs = nowMs;
        this.lastKeepAliveAtMs = nowMs;
    }

    public static IdsUtunSession create(
            SecureRandom random,
            UUID localIdsDeviceUuid,
            byte[] localBluetoothAddressLe6,
            boolean reconnectMode,
            long nowMs) {
        return new IdsUtunSession(random, localIdsDeviceUuid, localBluetoothAddressLe6, reconnectMode, nowMs);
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
                && (nowMs - controlEstablishedAtMs) >= PROACTIVE_HELLO_DELAY_MS) {
            sendLocalHello(peerHello, nowMs, outbound, events);
        }

        // 4. Proactively request default NanoRegistry Class-D & Class-C channels if Watch hasn't opened any.
        if (controlTcpEstablished
                && peerHello != null
                && localHelloSent
                && !proactiveChannelsRequested
                && lanesByLocalPort.isEmpty()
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

        // 5. Data lanes: active SYN fallback if Watch didn't initiate SYN after SetupChannel, plus retransmits.
        for (DataLane lane : lanesByLocalPort.values()) {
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
                List<byte[]> retransmits = lane.tcp.retransmitOutstanding();
                if (!retransmits.isEmpty()) {
                    addEncodedTcpPackets(retransmits, outbound);
                    lane.lastRetransmitMs = nowMs;
                }
            }
        }

        // 6. Periodic IDSSocketPair KeepAlive on established data lanes.
        if ((nowMs - lastKeepAliveAtMs) >= KEEP_ALIVE_INTERVAL_MS) {
            boolean sentAny = false;
            for (DataLane lane : lanesByLocalPort.values()) {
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
        for (DataLane lane : lanesByLocalPort.values()) {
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

    public synchronized String diagnosticSummary() {
        String ctrlState = controlStream == null ? "NONE" : controlStream.state().name();
        return String.format(
                Locale.US,
                "utunTcp=%d udp=%d lmCmd=%d comp=%d enc=%d bareHello=%d ctrlTcp=%s "
                        + "peerHello=%s localHello=%s dataLanes=%d readyLanes=%d nrProbe=%s watchProps=%s",
                utunTcpFramesRx,
                utunUdpFramesRx,
                lmCommandFramesRx,
                compressedFramesRx,
                encryptedLinkFramesRx,
                bareHelloFramesRx,
                ctrlState,
                peerHello != null,
                localHelloSent,
                lanesByLocalPort.size(),
                readyDataLaneCount(),
                reachabilityProbe.status().name(),
                watchPropertiesReceived);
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
        for (DataLane lane : lanesByLocalPort.values()) {
            lane.close();
        }
        lanesByLocalPort.clear();
        lanesByLocalGuid.clear();
        lanesByKey.clear();
        if (localBluetoothAddressLe6 != null) {
            Arrays.fill(localBluetoothAddressLe6, (byte) 0);
        }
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
                || (srcPort == IdsUtunPacketCodec.CONTROL_PORT && !lanesByLocalPort.containsKey(dstPort));
        if (isControlPort) {
            handleControlTcp(srcPort, dstPort, flags, checksumValid, ipv6, nowMs, outbound, events);
            return;
        }
        DataLane lane = lanesByLocalPort.get(dstPort);
        if (lane == null) {
            for (DataLane candidate : lanesByLocalPort.values()) {
                if (candidate.remotePort == srcPort && candidate.tcp == null) {
                    lane = candidate;
                    break;
                }
            }
        }
        if (lane == null) {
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
        proactiveChannelsRequested = false;
    }

    private void processControlStreamBytes(
            byte[] chunk,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (chunk == null || chunk.length == 0) {
            return;
        }
        List<IdsControlChannelCodec.Message> messages = controlDecoder.push(chunk);
        try {
            for (IdsControlChannelCodec.Message msg : messages) {
                if (msg instanceof IdsControlChannelCodec.HelloMessage hello) {
                    recordPeerHello(hello, false, nowMs, outbound, events);
                } else if (msg instanceof IdsControlChannelCodec.SetupChannelMessage setup) {
                    handleSetupChannelMessage(setup, nowMs, outbound, events);
                } else if (msg instanceof IdsControlChannelCodec.GenericControlMessage generic) {
                    handleGenericControlMessage(generic, events);
                } else {
                    events.add(new Event(
                            EventKind.CONTROL_MESSAGE_RX,
                            "Control msg type=" + IdsControlChannelCodec.typeName(msg.type)));
                }
            }
        } finally {
            for (IdsControlChannelCodec.Message msg : messages) {
                if (msg != peerHello) {
                    msg.destroy();
                }
            }
        }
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
                        "product=%s version=%s build=%s model=%s ctrlVer=%s pairingProto=%d compat=%d..%d bare=%s",
                        hello.productName,
                        hello.productVersion,
                        hello.productBuildVersion,
                        hello.model,
                        hello.controlChannelVersion,
                        hello.pairingProtocolVersion,
                        hello.minCompatibilityVersion,
                        hello.maxCompatibilityVersion,
                        bareFrame)));
        if (!bareFrame && controlTcpEstablished && !localHelloSent) {
            sendLocalHello(this.peerHello, nowMs, outbound, events);
        }
        helloCompletedAtMs = nowMs;
    }

    private void sendLocalHello(
            IdsControlChannelCodec.HelloMessage peer,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (controlStream == null || controlStream.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return;
        }
        IdsControlChannelCodec.HelloMessage localHello = buildPeerCompatibleHello(peer);
        byte[] framed = null;
        try {
            framed = IdsControlChannelCodec.encodeFramed(localHello);
            addEncodedTcpPackets(controlStream.send(framed), outbound);
            localHelloSent = true;
            if (peerHello != null) {
                helloCompletedAtMs = nowMs;
            }
            events.add(new Event(
                    EventKind.LOCAL_HELLO_SENT,
                    String.format(
                            Locale.US,
                            "ctrlVer=%s ios=%s(%s) model=%s pairingProto=%d compat=%d..%d",
                            localHello.controlChannelVersion,
                            localHello.productVersion,
                            localHello.productBuildVersion,
                            localHello.model,
                            localHello.pairingProtocolVersion,
                            localHello.minCompatibilityVersion,
                            localHello.maxCompatibilityVersion)));
        } finally {
            if (framed != null) {
                Arrays.fill(framed, (byte) 0);
            }
            localHello.destroy();
        }
    }

    private IdsControlChannelCodec.HelloMessage buildPeerCompatibleHello(
            IdsControlChannelCodec.HelloMessage peer) {
        String ctrlVer = (peer != null && peer.controlChannelVersion != null && !peer.controlChannelVersion.isBlank())
                ? peer.controlChannelVersion
                : "1";
        String iosVer = "12.4";
        String iosBuild = "16G77";
        String iosModel = "iPhone10,6";
        if (peer != null && peer.productVersion != null) {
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
            }
        }
        long pairingProto = peer != null ? Math.max(1L, peer.pairingProtocolVersion) : 11L;
        long minCompat = peer != null ? Math.min(1L, peer.minCompatibilityVersion) : 1L;
        long maxCompat = peer != null
                ? Math.max(peer.maxCompatibilityVersion, Math.max(pairingProto, 11L))
                : 11L;
        int svcMin = peer != null ? peer.serviceMinCompatibilityVersion : 0;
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
                0L,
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

        // Watch-initiated SetupChannel request: allocate local port, reply with swapped ports!
        String key = setup.account + "/" + setup.service + "/" + setup.name;
        DataLane lane = lanesByKey.get(key);
        if (lane == null) {
            if (lanesByLocalPort.size() >= MAX_DATA_LANES) {
                return;
            }
            int localPort = allocateLocalDataPort();
            String localGuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            lane = new DataLane(localPort, localGuid, setup.protocol, setup.account, setup.service, setup.name);
            lanesByLocalPort.put(localPort, lane);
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
        sendControlMessage(reply, outbound);
        events.add(new Event(
                EventKind.SETUP_CHANNEL_SENT,
                String.format(
                        Locale.US,
                        "reply localPort=%d remotePort=%d service=%s name=%s",
                        lane.localPort,
                        lane.remotePort,
                        lane.service,
                        lane.name)));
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
                || lanesByLocalPort.size() >= MAX_DATA_LANES) {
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
        lanesByLocalPort.put(localPort, lane);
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
        sendControlMessage(req, outbound);
        events.add(new Event(
                EventKind.SETUP_CHANNEL_SENT,
                String.format(
                        Locale.US,
                        "request localPort=%d service=%s name=%s",
                        localPort,
                        service,
                        name)));
    }

    private void sendControlMessage(IdsControlChannelCodec.Message message, List<byte[]> outbound) {
        byte[] framed = null;
        try {
            if (controlStream != null && controlStream.state() == Ipv6TcpStream.State.ESTABLISHED) {
                framed = IdsControlChannelCodec.encodeFramed(message);
                addEncodedTcpPackets(controlStream.send(framed), outbound);
            }
        } finally {
            if (framed != null) {
                Arrays.fill(framed, (byte) 0);
            }
            message.destroy();
        }
    }

    private void handleGenericControlMessage(
            IdsControlChannelCodec.GenericControlMessage generic,
            List<Event> events) {
        String name = IdsControlChannelCodec.typeName(generic.type);
        if (generic.type == IdsControlChannelCodec.TYPE_ENCRYPT_CONTROL_CHANNEL && generic.rawPayload.length >= 2) {
            int flags = generic.rawPayload[1] & 0xFF;
            events.add(new Event(
                    EventKind.CONTROL_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "type=%s flags=0x%02X bytes=%d",
                            name,
                            flags,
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
            lane.handshakeReceived = false;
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
            byte[] hs = IdsSocketPairCodec.encodeHandshake(1L);
            try {
                addEncodedTcpPackets(lane.tcp.send(hs), outbound);
                lane.handshakeSent = true;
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
                    IdsSocketPairCodec.Message reassembled = lane.fragments.accept(frag);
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
        if (message instanceof IdsSocketPairCodec.HandshakeMessage hs) {
            if (!lane.handshakeSent) {
                byte[] reply = IdsSocketPairCodec.encodeHandshake(1L);
                try {
                    addEncodedTcpPackets(lane.tcp.send(reply), outbound);
                    lane.handshakeSent = true;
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
                                "name=%s localPort=%d remotePort=%d handshakeVer=%d",
                                lane.name,
                                lane.localPort,
                                lane.remotePort,
                                hs.version)));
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
            try {
                serviceMap.acceptServiceMap(sm);
            } catch (IllegalArgumentException ignored) {
                // Keep session resilient if a legacy peer re-advertises a changed mapping.
                serviceMap.close();
                serviceMap = new IdsServiceMapState(IdsServiceMapState.APPLE_FIRST_STREAM_ID);
                serviceMap.acceptServiceMap(sm);
            }
            events.add(new Event(
                    EventKind.SERVICE_MAP_RX,
                    String.format(Locale.US, "lane=%s service=%s streamId=%d", lane.name, sm.serviceName, sm.streamId)));
            return;
        }
        if (message instanceof IdsSocketPairCodec.AckMessage ack) {
            if (reachabilityProbe.onAcknowledgement(lane.name, ack.sequence)) {
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROBE_UPDATED,
                        "status=" + reachabilityProbe.status() + " seq=" + ack.sequence));
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.AppAckMessage appAck) {
            String topic = resolveIncomingTopic(lane, appAck, outbound);
            if (reachabilityProbe.onClientAcknowledgement(lane.name, topic, appAck.peerResponseIdentifier)) {
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROBE_UPDATED,
                        "status=" + reachabilityProbe.status() + " topic=" + topic));
            }
            return;
        }
        if (message instanceof IdsSocketPairCodec.ProtobufMessage pb) {
            String topic = resolveIncomingTopic(lane, pb, outbound);
            sendAckAndOptionalAppAck(lane, pb.sequence, pb.flags, pb.messageUuid, topic, outbound);
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "lane=%s topic=%s pbType=%d response=%s bytes=%d",
                            lane.name,
                            topic,
                            pb.protobufType,
                            pb.response,
                            pb.payload.length)));
            routeAlloyProtobuf(lane, topic, pb, nowMs, outbound, events);
            return;
        }
        if (message instanceof IdsSocketPairCodec.DataMessage data) {
            String topic = resolveIncomingTopic(lane, data, outbound);
            sendAckAndOptionalAppAck(lane, data.sequence, data.flags, data.messageUuid, topic, outbound);
            events.add(new Event(
                    EventKind.ALLOY_MESSAGE_RX,
                    String.format(
                            Locale.US,
                            "lane=%s topic=%s cmd=0x%02X bytes=%d",
                            lane.name,
                            topic,
                            data.command,
                            data.payload.length)));
        }
    }

    private void onDataLaneReady(
            DataLane lane,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        if (lane.isClassD()) {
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
                sendCompatibilityState(lane, NanoRegistryClassDCodec.COMPATIBILITY_STATE_CHECK, outbound, events);
            }
        }
        if (lane.isClassC()) {
            classCReady = true;
            if (!phoneSnapshotSent) {
                phoneSnapshotSent = true;
                sendPhonePropertyRequest(lane, outbound, events);
                sendPhonePropertiesSnapshot(lane, null, nowMs, outbound, events);
            }
        }
    }

    private void routeAlloyProtobuf(
            DataLane lane,
            String topic,
            IdsSocketPairCodec.ProtobufMessage pb,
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
                double refSeconds = System.currentTimeMillis() / 1000.0 - APPLE_REFERENCE_UNIX_SECONDS;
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
            }
            return;
        }
        if (NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(topic)) {
            if (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && !pb.response) {
                sendPhonePropertiesSnapshot(lane, pb.messageUuid, nowMs, outbound, events);
            } else if (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                    || (pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && pb.response)) {
                try {
                    NanoRegistryPropertyCodec.ApplicationMessage decoded = NanoRegistryPropertyCodec.decode(pb);
                    try {
                        List<NanoRegistryPropertyCodec.Property> props =
                                decoded instanceof NanoRegistryPropertyCodec.PropertiesChanged changed
                                        ? changed.properties
                                        : decoded instanceof NanoRegistryPropertyCodec.PropertyResponse resp
                                                ? resp.properties
                                                : List.of();
                        boolean full = decoded instanceof NanoRegistryPropertyCodec.PropertiesChanged changed
                                && changed.thisIsAllOfThem;
                        String watchProduct = null;
                        String watchBuild = null;
                        for (NanoRegistryPropertyCodec.Property prop : props) {
                            if (prop == null || prop.value == null) {
                                continue;
                            }
                            if ("productType".equals(prop.name) && prop.value.stringValue != null) {
                                watchProduct = prop.value.stringValue;
                            } else if ("systemBuildVersion".equals(prop.name) && prop.value.stringValue != null) {
                                watchBuild = prop.value.stringValue;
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
                                        "count=%d full=%s productType=%s build=%s",
                                        props.size(),
                                        full,
                                        watchProduct != null ? watchProduct : "unknown",
                                        watchBuild != null ? watchBuild : "unknown")));
                        if (!reconnectMode && !compatibilityConfigureSent && peerHello != null) {
                            DataLane classDLane = findReadyClassDLane();
                            if (classDLane != null) {
                                compatibilityConfigureSent = true;
                                sendCompatibilityState(
                                        classDLane,
                                        NanoRegistryClassDCodec.COMPATIBILITY_STATE_CONFIGURE,
                                        outbound,
                                        events);
                            }
                        }
                    } finally {
                        decoded.destroy();
                    }
                } catch (IllegalArgumentException ignored) {
                    events.add(new Event(
                            EventKind.ALLOY_MESSAGE_RX,
                            "Class-C NanoRegistry decode skipped (legacy schema variant)"));
                }
            }
        }
    }

    private void sendCompatibilityState(
            DataLane lane,
            int compatibilityState,
            List<byte[]> outbound,
            List<Event> events) {
        int watchVer = peerHello != null ? (int) Math.max(1L, Math.min(Integer.MAX_VALUE, peerHello.pairingProtocolVersion)) : 2;
        int minVer = peerHello != null ? (int) Math.min(1L, peerHello.minCompatibilityVersion) : 1;
        int maxVer = peerHello != null
                ? (int) Math.max(peerHello.maxCompatibilityVersion, Math.max(watchVer, 11L))
                : Math.max(watchVer, 11);
        NanoRegistryClassDCodec.PairingModeRequest req = new NanoRegistryClassDCodec.PairingModeRequest(
                compatibilityState, maxVer, watchVer, minVer);
        try {
            sendAlloyProtobuf(
                    lane,
                    NanoRegistryClassDCodec.SERVICE,
                    nextSocketPairSequence++,
                    IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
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
                IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                null,
                UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST,
                false,
                NanoRegistryPropertyCodec.encode(req),
                outbound);
        events.add(new Event(EventKind.NANOREGISTRY_PROPERTIES_SENT, "kind=PropertyRequest"));
    }

    private void sendPhonePropertiesSnapshot(
            DataLane lane,
            String responseToUuid,
            long nowMs,
            List<byte[]> outbound,
            List<Event> events) {
        List<NanoRegistryPropertyCodec.Property> properties = buildLegacyPhoneProperties();
        if (responseToUuid != null) {
            NanoRegistryPropertyCodec.PropertyResponse response =
                    new NanoRegistryPropertyCodec.PropertyResponse(properties);
            try {
                sendAlloyProtobuf(
                        lane,
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                        nextSocketPairSequence++,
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
            } finally {
                response.destroy();
            }
        } else {
            double bornOn = nowMs / 1000.0 - APPLE_REFERENCE_UNIX_SECONDS;
            NanoRegistryPropertyCodec.PropertiesChanged snapshot =
                    new NanoRegistryPropertyCodec.PropertiesChanged(true, properties, bornOn);
            try {
                sendAlloyProtobuf(
                        lane,
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                        nextSocketPairSequence++,
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED,
                        false,
                        NanoRegistryPropertyCodec.encode(snapshot),
                        outbound);
                events.add(new Event(
                        EventKind.NANOREGISTRY_PROPERTIES_SENT,
                        "kind=PropertiesChanged full=true count=" + properties.size()));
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
            props.add(new NanoRegistryPropertyCodec.Property(
                    "hwModelStr", NanoRegistryPropertyCodec.PropertyValue.string("D22AP")));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "marketingProductName", NanoRegistryPropertyCodec.PropertyValue.string("iPhone X")));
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
                    "screenScale",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofInt32(3, false, null))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "greenTea",
                    NanoRegistryPropertyCodec.PropertyValue.number(
                            NanoRegistryPropertyCodec.NumberValue.ofBoolean(false))));
            props.add(new NanoRegistryPropertyCodec.Property(
                    "hasSEP",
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

    private void sendAlloyProtobuf(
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
            return;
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
            sendSocketPairFrame(lane, encoded, outbound);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            pb.destroy();
        }
    }

    private void sendSocketPairFrame(DataLane lane, byte[] frame, List<byte[]> outbound) {
        if (frame.length <= IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT) {
            addEncodedTcpPackets(lane.tcp.send(frame), outbound);
            return;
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
    }

    private String resolveIncomingTopic(
            DataLane lane,
            IdsSocketPairCodec.Message msg,
            List<byte[]> outbound) {
        try {
            IdsServiceMapState.IncomingRoute route = serviceMap.acceptIncoming(msg, lane.fallbackTopic());
            if (route.advertisement != null && lane.tcp != null && lane.tcp.state() == Ipv6TcpStream.State.ESTABLISHED) {
                byte[] adv = IdsSocketPairCodec.encodeServiceMap(route.advertisement);
                try {
                    addEncodedTcpPackets(lane.tcp.send(adv), outbound);
                } finally {
                    Arrays.fill(adv, (byte) 0);
                }
            }
            return route.serviceName;
        } catch (IllegalArgumentException recovered) {
            serviceMap.close();
            serviceMap = new IdsServiceMapState(IdsServiceMapState.APPLE_FIRST_STREAM_ID);
            if (msg instanceof IdsSocketPairCodec.ProtobufMessage pb && pb.topic != null) {
                return pb.topic;
            }
            if (msg instanceof IdsSocketPairCodec.DataMessage data && data.topic != null) {
                return data.topic;
            }
            if (msg instanceof IdsSocketPairCodec.AppAckMessage appAck && appAck.topic != null) {
                return appAck.topic;
            }
            return lane.fallbackTopic();
        }
    }

    private void sendAckAndOptionalAppAck(
            DataLane lane,
            long sequence,
            int flags,
            String messageUuid,
            String resolvedTopic,
            List<byte[]> outbound) {
        if (lane.tcp == null || lane.tcp.state() != Ipv6TcpStream.State.ESTABLISHED) {
            return;
        }
        byte[] ack = IdsSocketPairCodec.encodeAck(sequence, false);
        try {
            addEncodedTcpPackets(lane.tcp.send(ack), outbound);
        } finally {
            Arrays.fill(ack, (byte) 0);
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
            addEncodedTcpPackets(lane.tcp.send(encoded), outbound);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            appAck.destroy();
        }
    }

    private DataLane findReadyClassDLane() {
        DataLane fallback = null;
        for (DataLane lane : lanesByLocalPort.values()) {
            if (lane.isClassD() && lane.tcpEstablished && lane.handshakeReceived) {
                if (lane.isUrgent()) {
                    return lane;
                }
                fallback = lane;
            }
        }
        return fallback;
    }

    private int allocateLocalDataPort() {
        for (int attempt = 0; attempt < (MAX_LOCAL_DATA_PORT - FIRST_LOCAL_DATA_PORT + 1); attempt++) {
            int candidate = nextLocalDataPort;
            nextLocalDataPort = candidate >= MAX_LOCAL_DATA_PORT ? FIRST_LOCAL_DATA_PORT : candidate + 1;
            if (!lanesByLocalPort.containsKey(candidate)) {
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

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("IdsUtunSession is closed");
        }
    }
}
