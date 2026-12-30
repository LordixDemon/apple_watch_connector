package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Binds the authenticated Apple normal link to the modern IDS session.
 *
 * <p>The normal-link layer owns IKE, ESP, NetworkRelay, and ERTM. The IDS
 * layer owns clear IPv6/TCP, NWSC, IDS control/data streams, and
 * NanoRegistry payloads. This bridge is the only place where packets cross
 * that boundary:</p>
 *
 * <pre>
 * ERTM -> NetworkRelay -> ESP -> clear IPv6 -> IDS
 * IDS clear IPv6 -> ESP -> NetworkRelay -> ERTM
 * </pre>
 *
 * <p>Unrelated normal-link IP and control traffic is returned untouched.
 * Ownership of both supplied sessions transfers to this bridge.</p>
 */
final class NormalLinkIdsSessionBridge
        implements AutoCloseable {
    /** Reserve 8 ERTM slots so Shoes bulk downloads never starve IDS/Health/Control. */
    private static final int INTERNET_RELAY_ERTM_CEILING =
            L2capErtmSession.TARGET_TX_WINDOW - 8;
    /** Cap per-poll Internet Relay burst so BLE RX and IDS frames interleave smoothly. */
    private static final int INTERNET_RELAY_MAX_BURST_FRAMES = 3;

    private final NormalLinkPipeSession normalLink;
    private final IdsModernSessionCoordinator ids;
    private final List<DeferredIpv6> deferredIpv6 =
            new ArrayList<>();

    private boolean poisoned;
    private boolean closed;
    private long idsIpv6FramesEmitted;
    private List<NativeApplicationServiceDiscovery.Endpoint> nativeSnapshotEndpoints = List.of();
    private NativeQuicSession nativeQuic;
    private WatchInternetRelaySession internetRelay;
    private byte[] watchLinkLocalClassC;
    private byte[] watchLinkLocalClassD;
    private boolean watchLinkLocalProbeSentClassC;
    private boolean watchLinkLocalProbeSentClassD;
    private static final int MAX_LINK_LOCAL_PROBES_PER_GENERATION = 3;
    private int linkLocalProbeGenerationClassC = -1;
    private int linkLocalProbeGenerationClassD = -1;
    private int linkLocalProbesClassC;
    private int linkLocalProbesClassD;

    NormalLinkIdsSessionBridge(
            NormalLinkPipeSession normalLink,
            IdsModernSessionCoordinator ids) {
        if (normalLink == null
                || ids == null) {
            throw new IllegalArgumentException(
                    "Normal-link and IDS sessions are required");
        }
        this.normalLink = normalLink;
        this.ids = ids;
    }

    IdsModernSessionCoordinator ids() {
        return ids;
    }

    void configureLegacyS3ServiceConnector() {
        requireUsable();
        if (!isLegacyS3()) {
            throw new IllegalStateException(
                    "Legacy S3 service-connector settings require a legacy S3 link");
        }
        normalLink.setForceUncompressedIpv6(true);
        ids.configureLegacyS3ServiceConnector(true, true);
    }

    List<byte[]> sendCallMedia(java.util.UUID session, byte[] media) {
        requireUsable();
        byte[] local = normalLink.localClassD(), remote = normalLink.remoteClassD(), packet = null;
        try {
            packet = ids.callMedia.send(session, local, remote, media);
            byte[] frame = normalLink.sendIpv6(OrdinaryIkeAuth.DataClass.CLASS_D, packet);
            // Drop voice under congestion instead of adding it to the application queue.
            return frame == null ? List.of() : List.of(frame);
        } finally { wipe(local); wipe(remote); wipe(packet); }
    }

    Output sendCallSessionData(int command, byte[] payload) {
        requireUsable();
        return route(ids.sendCallSessionData(command, payload));
    }

    Output startControl() {
        requireUsable();
        return route(
                ids.startControl());
    }

    byte[] buildReceiverReady() {
        requireUsable();
        return normalLink.buildReceiverReady();
    }

    List<byte[]> requestIkeDeletes() {
        requireUsable();
        return normalLink.requestIkeDeletes();
    }

    byte[] buildReceiverReadyPoll() {
        requireUsable();
        return normalLink.buildReceiverReadyPoll();
    }

    Output startInitialLane(
            String topic) {
        requireUsable();
        return route(
                ids.startInitialLane(
                        topic));
    }

    Output startOutgoingService(
            IdsServiceConnectorName name) {
        requireUsable();
        return route(
                ids.startOutgoingService(
                        name));
    }

    Output startPairedClassDKeyProbe() {
        requireUsable();
        return route(
                ids.startPairedClassDKeyProbe());
    }

    Output sendClassD(
            NanoRegistryClassDCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendClassD(
                        message));
    }

    Output sendApplicationData(String topic, byte[] payload) {
        requireUsable();
        return route(ids.sendApplicationData(topic, payload));
    }

    String observedPeerProductVersion() { return ids.observedPeerProductVersion(); }
    String observedPeerBuildVersion() { return ids.observedPeerBuildVersion(); }
    Output sendSoftwareUpdateRequest(byte[] payload) { return route(ids.sendSoftwareUpdateRequest(payload)); }

    Output sendHealthSyncRequest(byte[] encrypted,java.util.UUID message) {
        requireUsable();return route(ids.sendHealthSyncRequest(encrypted,message));
    }

    Output sendClockFaceCollectionRequest(byte[] payload) {
        requireUsable();
        return route(ids.sendClockFaceCollectionRequest(payload));
    }

    Output sendClockFaceDeltaRequest(byte[] payload) {
        requireUsable();
        return route(ids.sendClockFaceDeltaRequest(payload));
    }

    Output sendEventKitSyncRequest(byte[] payload) {
        requireUsable();
        return route(ids.sendEventKitSyncRequest(payload));
    }

    Output sendApplicationDataResponse(
            String topic,
            byte[] payload,
            String outgoingResponseIdentifier) {
        requireUsable();
        return route(ids.sendApplicationDataResponse(
                topic, payload, outgoingResponseIdentifier));
    }

    Output sendBulletinImageResource(byte[] payload) {
        requireUsable();
        return route(ids.sendBulletinImageResource(payload));
    }

    Output sendBulletinImageResource(byte[] payload, boolean compressed) {
        requireUsable();
        return route(ids.sendBulletinImageResource(payload, compressed));
    }

    Output sendCounterpartCatalog(byte[] payload, String responseTo) {
        requireUsable();
        return route(ids.sendCounterpartCatalog(payload, responseTo));
    }

    Output sendCounterpartCatalog(String topic, byte[] payload, String responseTo) {
        requireUsable();
        return route(ids.sendCounterpartCatalog(topic, payload, responseTo));
    }

    Output sendAppSyncConduit(
            boolean urgent,
            byte[] payload,
            long absoluteExpirySeconds,
            boolean expectReply,
            String responseTo) {
        requireUsable();
        return route(ids.sendAppSyncConduit(urgent, payload, absoluteExpirySeconds, expectReply, responseTo));
    }

    Output sendAppSyncConduit(
            String topic,
            boolean urgent,
            byte[] payload,
            long absoluteExpirySeconds,
            boolean expectReply,
            String responseTo) {
        requireUsable();
        return route(ids.sendAppSyncConduit(topic, urgent, payload, absoluteExpirySeconds, expectReply, responseTo));
    }

    Output sendApplicationDictionary(String topic, byte[] payload) {
        requireUsable();
        return route(ids.sendApplicationDictionary(topic, payload));
    }

    Output sendApplicationDictionaryResponse(String topic, byte[] payload, String outgoingResponseIdentifier) {
        requireUsable();
        return route(ids.sendApplicationDictionaryResponse(topic, payload, outgoingResponseIdentifier));
    }

    Output sendApplicationDictionaryWithExpiry(String topic, byte[] payload, long expirySeconds) {
        requireUsable();
        return route(ids.sendApplicationDictionaryWithExpiry(topic, payload, expirySeconds));
    }

    Output sendClassDRequestWithClientAcknowledgement(NanoRegistryClassDCodec.ApplicationMessage message) {
        requireUsable();
        return route(ids.sendClassDRequestWithClientAcknowledgement(message));
    }

    Output sendClassDResponse(
            NanoRegistryClassDCodec.ApplicationMessage message,
            String outgoingResponseIdentifier) {
        requireUsable();
        return route(
                ids.sendClassDResponse(
                        message,
                        outgoingResponseIdentifier));
    }

    Output sendClassD(
            IdsModernSessionCoordinator.MessageMetadata metadata,
            NanoRegistryClassDCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendClassD(
                        metadata,
                        message));
    }

    Output sendClassC(
            NanoRegistryPropertyCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendClassC(
                        message));
    }

    Output sendClassCResponse(
            NanoRegistryPropertyCodec.ApplicationMessage message,
            String outgoingResponseIdentifier) {
        requireUsable();
        return route(
                ids.sendClassCResponse(
                        message,
                        outgoingResponseIdentifier));
    }

    Output sendClassC(
            IdsModernSessionCoordinator.MessageMetadata metadata,
            NanoRegistryPropertyCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendClassC(
                        metadata,
                        message));
    }

    Output sendPbBridge(
            PbBridgeCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendPbBridge(
                        message));
    }

    Output sendPbBridgeReplyToFetch(
            PbBridgeCodec.ApplicationMessage message,
            String watchMessageUuid) {
        requireUsable();
        return route(
                ids.sendPbBridgeReplyToFetch(
                        message,
                        watchMessageUuid));
    }

    Output sendPbBridgeResponse(
            PbBridgeCodec.ApplicationMessage message,
            String outgoingResponseIdentifier) {
        requireUsable();
        return route(
                ids.sendPbBridgeResponse(
                        message,
                        outgoingResponseIdentifier));
    }

    Output sendPbBridge(
            IdsModernSessionCoordinator.MessageMetadata metadata,
            PbBridgeCodec.ApplicationMessage message) {
        requireUsable();
        return route(
                ids.sendPbBridge(
                        metadata,
                        message));
    }

    Output sendPairedSync(
            PairedSyncCodec.UserDefaultsMessage message) {
        requireUsable();
        return route(
                ids.sendPairedSync(
                        message));
    }

    String pendingApplicationFramesSummary() {
        if (!deferredIpv6.isEmpty()) {
            return ids.pendingApplicationFramesSummary()
                    + " deferredIpv6=" + deferredIpv6.size();
        }
        return ids.pendingApplicationFramesSummary();
    }

    boolean hasPendingApplicationFrames() {
        return !poisoned
                && !closed
                && (ids.hasPendingApplicationFrames() || !deferredIpv6.isEmpty());
    }

    boolean hasPendingIdsApplicationFrames() {
        return !poisoned
                && !closed
                && ids.hasPendingApplicationFrames();
    }

    Output flushPendingApplicationFrames() {
        requireUsable();
        return route(
                ids.flushPendingApplicationFrames());
    }

    Output sendPairedSync(
            IdsModernSessionCoordinator.MessageMetadata metadata,
            PairedSyncCodec.UserDefaultsMessage message) {
        requireUsable();
        return route(
                ids.sendPairedSync(
                        metadata,
                        message));
    }

    void setPairedSyncCapability(
            PairedSyncCapabilityState.Status status) {
        requireUsable();
        ids.setPairedSyncCapability(status);
    }

    Output sendAppAck(
            String topic,
            String outgoingResponseIdentifier) {
        requireUsable();
        return route(
                ids.sendAppAck(
                        topic,
                        outgoingResponseIdentifier));
    }

    void enableWatchConnectivity(java.nio.file.Path pairResourceRoot, java.util.Set<String> allowlist) {
        requireUsable();
        ids.enableWatchConnectivity(pairResourceRoot, allowlist);
    }

    void updateWatchConnectivityAllowlist(java.util.Set<String> allowlist) {
        requireUsable();
        ids.updateWatchConnectivityAllowlist(allowlist);
    }

    IdsApplicationMessageAllocator.ResourceTransferAllocation allocateResourceTransfer() {
        requireUsable();
        return ids.allocateResourceTransfer();
    }

    int watchConnectivityPendingFrameCount() {
        return poisoned || closed ? 0 : ids.watchConnectivityPendingFrameCount();
    }

    Output sendWatchConnectivityAppAck(String topic, String outgoingResponseIdentifier) {
        requireUsable();
        return route(ids.sendWatchConnectivityAppAck(topic, outgoingResponseIdentifier));
    }

    Output sendWatchConnectivityProtobuf(
            String topic,
            int protobufType,
            byte[] payload,
            boolean expectsPeerResponse,
            boolean wantsAppAck,
            String peerResponseIdentifier,
            long timeoutSeconds,
            long nowWallMs) {
        requireUsable();
        return route(ids.sendWatchConnectivityProtobuf(
                topic, protobufType, payload, expectsPeerResponse, wantsAppAck,
                peerResponseIdentifier, timeoutSeconds, nowWallMs));
    }

    Output sendWatchConnectivityResourceFrame(IdsResourceTransferSender.OutboundFrame frame) {
        requireUsable();
        return route(ids.sendWatchConnectivityResourceFrame(frame));
    }

    Output sendApplicationProtobuf(
            String topic,
            int protobufType,
            byte[] payload) {
        requireUsable();
        return route(
                ids.sendApplicationProtobuf(
                        topic,
                        protobufType,
                        payload));
    }

    Output sendWatchReboot() {
        requireUsable();
        return route(ids.sendWatchReboot());
    }

    Output sendWatchStoragePurge(byte[] payload) {
        requireUsable();
        return route(ids.sendWatchStoragePurge(payload));
    }

    Output pollRetransmissions() {
        requireUsable();
        return route(
                ids.pollRetransmissions());
    }

    Output sendFindMyLocalResponse(int type, byte[] payload, String responseId) {
        requireUsable();
        return route(ids.sendFindMyLocalResponse(type, payload, responseId));
    }

    void setStaleFlowAddresses(
            byte[] localClassD,
            byte[] remoteClassD) {
        requireUsable();
        ids.setStaleFlowAddresses(localClassD, remoteClassD);
    }

    void seedStaleFlows(
            List<IdsStaleFlowRecord> seeds) {
        requireUsable();
        ids.seedStaleFlows(seeds);
    }

    List<IdsStaleFlowRecord> staleFlowObservations() {
        requireUsable();
        return ids.staleFlowObservations();
    }

    Output resetStaleFlows() {
        requireUsable();
        return route(
                ids.resetStaleFlows());
    }

    List<byte[]> pollLinkDirectorAnnouncements(long nowMillis) {
        requireUsable();
        List<byte[]> frames = new ArrayList<>(normalLink.pollLinkDirectorAnnouncements(nowMillis));
        drainDeferredIpv6Into(frames);
        if (nativeQuic != null) frames.addAll(nativeQuic.poll(normalLink));
        pollInternetRelayInto(frames);
        return frames;
    }

    private void pollInternetRelayInto(List<byte[]> ertmFrames) {
        drainDeferredIpv6Into(ertmFrames);
        if (internetRelay == null || !deferredIpv6.isEmpty() || ids.hasPendingApplicationFrames()) {
            return;
        }
        int[] emitted = {0};
        internetRelay.pollPackets((dataClass, clearIpv6) -> {
            if (emitted[0] >= INTERNET_RELAY_MAX_BURST_FRAMES
                    || normalLink.ertmOutstandingCount() >= INTERNET_RELAY_ERTM_CEILING) {
                return false;
            }
            byte[] frame = normalLink.sendIpv6(dataClass, clearIpv6);
            if (frame == null) {
                return false;
            }
            ertmFrames.add(frame);
            emitted[0]++;
            return true;
        });
    }

    /**
     * watchOS 9+ (builds 20 and up) Watches on Strategy 3 use the relay for all internet access
     * while the phone is connected. Unknown and watchOS 6-8 builds keep it off.
     */
    void allowLegacyS3InternetRelay(String peerBuildVersion) {
        requireUsable();
        if (!isLegacyS3() || peerBuildVersion == null
                || !peerBuildVersion.matches("[2-9][0-9][A-Z][0-9]{1,6}[a-z]?")) {
            return;
        }
        normalLink.allowLegacyS3ProxyAnnouncement();
    }

    void enableInternetRelay(java.util.function.Consumer<String> log) {
        requireUsable();
        if (internetRelay != null) {
            return;
        }
        if (!normalLink.proxyAnnouncementSupported()) {
            log.accept("INTERNET RELAY DISABLED: legacy Strategy 3 pairing; Shoes proxy announcement (0xC60D) skipped.");
            return;
        }
        byte[] localD = normalLink.localClassD();
        try {
            internetRelay = WatchInternetRelaySession.create(normalLink, log);
            normalLink.enableProxyAnnouncement(localD, ShoesProxyCodec.PROXY_PORT, log);
            log.accept("INTERNET RELAY: userspace Shoes proxy ready on port="
                    + ShoesProxyCodec.PROXY_PORT + "; announcing 0xC60D on Class C.");
        } finally {
            wipe(localD);
        }
    }

    /** Explicitly opts in to AirTraffic dedicated raw-stream channels (off by default). */
    void enableAirTrafficChannel(java.util.function.Consumer<String> log) {
        requireUsable();
        ids.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.composite(
                ids.encryptedChannelPolicy(),
                IdsEncryptedChannelPolicy.airTraffic()));
        if (log != null) {
            log.accept("IDS AIRTRAFFIC: opted in to com.apple.private.alloy.airtraffic raw-stream channel (off by default).");
        }
    }

    /** Composes the opt-in AppConduit raw-stream install channel policy (V1 + V2). */
    void enableAppConduitChannel(java.util.function.Consumer<String> log) {
        requireUsable();
        ids.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.composite(
                ids.encryptedChannelPolicy(),
                IdsEncryptedChannelPolicy.appConduit()));
        if (log != null) {
            log.accept("IDS APPCONDUIT: opted in to com.apple.private.alloy.appconduit(.v2) raw-stream channel (Class D default, Class C/D admitted).");
        }
    }

    Output openDedicatedRawStream(IdsServiceConnectorName connectorName) {
        requireUsable();
        return route(ids.openDedicatedRawStream(connectorName));
    }

    Output closeDedicatedRawStream(String connectorService, boolean abort) {
        requireUsable();
        return route(ids.closeDedicatedRawStream(connectorService, abort));
    }

    boolean isRawStreamJoined(String connectorService) {
        return !poisoned && !closed && ids.isRawStreamJoined(connectorService);
    }

    long rawStreamUnacknowledgedSendBytes(String connectorService) {
        return poisoned || closed ? 0L : ids.rawStreamUnacknowledgedSendBytes(connectorService);
    }

    Output sendRawStreamBytes(String connectorService, byte[] rawBytes) {
        requireUsable();
        return route(ids.sendRawStreamBytes(connectorService, rawBytes));
    }

    boolean hasActiveInternetRelayFlows() {
        return !poisoned && !closed && internetRelay != null && internetRelay.hasActiveFlows();
    }

    boolean proxyAnnouncementAcknowledged() {
        requireUsable();
        return normalLink.proxyAnnouncementAcknowledged();
    }

    WatchInternetRelaySession.TelemetrySnapshot internetRelayTelemetry() {
        WatchInternetRelaySession.SocksProxyConfig socks =
                WatchInternetRelaySession.SocksProxyConfig.fromSystemProperties();
        boolean legacyS3 = !normalLink.proxyAnnouncementSupported();
        if (poisoned || closed || internetRelay == null) {
            return new WatchInternetRelaySession.TelemetrySnapshot(
                    false,
                    legacyS3,
                    false,
                    0,
                    0L,
                    0L,
                    socks.isEnabled(),
                    socks.hostRulesCount());
        }
        return internetRelay.telemetry(legacyS3, normalLink.proxyAnnouncementAcknowledged());
    }

    void discoverNativeSnapshotService(NativeApplicationServiceDiscovery discovery,
            java.util.function.Consumer<String> log) {
        requireUsable();
        byte[] request = discovery.request();
        try {
            normalLink.requestApplicationService(request, message -> {
                List<NativeApplicationServiceDiscovery.Endpoint> endpoints = discovery.acceptAuthenticated(message);
                if (!endpoints.isEmpty()) {
                    nativeSnapshotEndpoints = endpoints;
                    log.accept("APPLICATION SERVICE DISCOVERY: matched native Replicator endpoint; count="
                        + endpoints.size() + "; port=" + endpoints.get(0).port
                        + "; address/key/token logged=false; QUIC and snapshot transfer not yet established.");
                    try { nativeQuic = NativeQuicSession.create(discovery, endpoints.get(0), normalLink,
                        ids.localApplicationDeviceId(), log); }
                    catch (RuntimeException | UnsatisfiedLinkError unavailable) {
                        log.accept("REPLICATOR QUIC: initialization unavailable: " + unavailable.getMessage()
                            + "; IDS retained; snapshot delivery unconfirmed.");
                    }
                }
            });
        } finally { java.util.Arrays.fill(request, (byte) 0); }
    }

    List<NativeApplicationServiceDiscovery.Endpoint> nativeSnapshotEndpoints() {
        requireUsable();
        return nativeSnapshotEndpoints;
    }

    boolean linkDirectorHelloAcknowledged() {
        requireUsable();
        return normalLink.linkDirectorHelloAcknowledged();
    }

    boolean linkDirectorStateAcknowledged() {
        requireUsable();
        return normalLink.linkDirectorStateAcknowledged();
    }

    int legacySaReplacementGeneration() {
        requireUsable();
        return normalLink.legacySaReplacementGeneration();
    }

    boolean classAIdentityAnswered() {
        requireUsable();
        return normalLink.classAIdentityAnswered();
    }

    boolean supportsClassAIdentity() {
        requireUsable();
        return normalLink.supportsClassAIdentity();
    }

    /** Allows the next Watch link-local probes after a Class-D SA replacement. */
    void onLegacySaReplaced() {
        requireUsable();
        watchLinkLocalProbeSentClassD = false;
        watchLinkLocalProbeSentClassC = false;
        linkLocalProbesClassD = 0;
        linkLocalProbesClassC = 0;
        int generation = normalLink.legacySaReplacementGeneration();
        linkLocalProbeGenerationClassD = generation;
        linkLocalProbeGenerationClassC = generation;
    }

    /**
     * Unsolicited NAs for the inner Class-D and Class-C addresses so Watch
     * can open {@code ids-control-channel} (NREndpoint :61315 over IPsec)
     * without waiting for a phone-initiated named UTun SYN to warm NDP.
     */
    List<byte[]> announceLocalNeighbor() {
        requireUsable();
        List<byte[]> frames = new ArrayList<>();
        appendUnsolicitedNeighbor(
                OrdinaryIkeAuth.DataClass.CLASS_D,
                normalLink.localClassD(),
                normalLink.remoteClassD(),
                frames);
        appendUnsolicitedNeighbor(
                OrdinaryIkeAuth.DataClass.CLASS_C,
                normalLink.localClassC(),
                normalLink.remoteClassC(),
                frames);
        return frames;
    }

    /**
     * Sends an ICMPv6 Echo Request and Neighbor Solicitation on both class
     * SAs so a non-IDS response proves the Watch decrypts host ESP and can
     * reach the configured inner addresses.
     */
    List<byte[]> sendLegacyReachabilityProbes() {
        requireUsable();
        List<byte[]> frames = new ArrayList<>();
        sendReachabilityProbe(
                OrdinaryIkeAuth.DataClass.CLASS_D,
                normalLink.localClassD(),
                normalLink.remoteClassD(),
                frames);
        sendReachabilityProbe(
                OrdinaryIkeAuth.DataClass.CLASS_C,
                normalLink.localClassC(),
                normalLink.remoteClassC(),
                frames);
        return frames;
    }

    /**
     * Uses the Watch link-local source observed in its MLDv2 reports to
     * probe the interface without depending on the Class-C/D unicast address
     * assignment.
     */
    List<byte[]> pollWatchLinkLocalProbes() {
        requireUsable();
        List<byte[]> frames = new ArrayList<>();
        int generation = normalLink.legacySaReplacementGeneration();
        if (watchLinkLocalClassD != null
                && !watchLinkLocalProbeSentClassD
                && linkLocalProbeAllowed(
                        true, generation)
                && sendLinkLocalProbe(
                        OrdinaryIkeAuth.DataClass.CLASS_D,
                        watchLinkLocalClassD,
                        true,
                        frames)) {
            watchLinkLocalProbeSentClassD = true;
            if (linkLocalProbeGenerationClassD != generation) {
                linkLocalProbesClassD = 0;
            }
            linkLocalProbesClassD++;
            linkLocalProbeGenerationClassD = generation;
        }
        if (watchLinkLocalClassC != null
                && !watchLinkLocalProbeSentClassC
                && linkLocalProbeAllowed(
                        false, generation)
                && sendLinkLocalProbe(
                        OrdinaryIkeAuth.DataClass.CLASS_C,
                        watchLinkLocalClassC,
                        false,
                        frames)) {
            watchLinkLocalProbeSentClassC = true;
            if (linkLocalProbeGenerationClassC != generation) {
                linkLocalProbesClassC = 0;
            }
            linkLocalProbesClassC++;
            linkLocalProbeGenerationClassC = generation;
        }
        return frames;
    }

    private boolean linkLocalProbeAllowed(
            boolean classD, int generation) {
        int lastGeneration = classD
                ? linkLocalProbeGenerationClassD
                : linkLocalProbeGenerationClassC;
        int probes = classD
                ? linkLocalProbesClassD
                : linkLocalProbesClassC;
        if (lastGeneration != generation) {
            // New SA generation resets the probe budget.
            return true;
        }
        return probes < MAX_LINK_LOCAL_PROBES_PER_GENERATION;
    }

    private boolean sendLinkLocalProbe(
            OrdinaryIkeAuth.DataClass dataClass,
            byte[] watchLinkLocal,
            boolean classD,
            List<byte[]> frames) {
        byte[] local = classD
                ? normalLink.localClassD()
                : normalLink.localClassC();
        byte[] hostLinkLocal = new byte[16];
        byte[] remote = watchLinkLocal.clone();
        byte[] echo = null;
        byte[] solicitation = null;
        boolean sent = false;
        try {
            hostLinkLocal[0] = (byte) 0xfe;
            hostLinkLocal[1] = (byte) 0x80;
            System.arraycopy(local, 8, hostLinkLocal, 8, 8);
            echo = Ipv6IcmpHandler.echoRequest(
                    hostLinkLocal,
                    remote,
                    0x4c4c,
                    2,
                    new byte[]{8, 7, 6, 5, 4, 3, 2, 1});
            byte[] echoFrame = normalLink.sendIpv6(dataClass, echo);
            if (echoFrame != null) {
                frames.add(echoFrame);
                sent = true;
            }
            solicitation = Ipv6IcmpHandler.neighborSolicitation(
                    hostLinkLocal,
                    remote);
            byte[] solicitationFrame = normalLink.sendIpv6(
                    dataClass,
                    solicitation);
            if (solicitationFrame != null) {
                frames.add(solicitationFrame);
                sent = true;
            }
            return sent;
        } finally {
            wipe(local);
            wipe(remote);
            wipe(hostLinkLocal);
            wipe(echo);
            wipe(solicitation);
        }
    }

    private void sendReachabilityProbe(
            OrdinaryIkeAuth.DataClass dataClass,
            byte[] local,
            byte[] remote,
            List<byte[]> frames) {
        byte[] echo = null;
        byte[] solicitation = null;
        try {
            echo = Ipv6IcmpHandler.echoRequest(
                    local,
                    remote,
                    0x4157,
                    1,
                    new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
            byte[] echoFrame = normalLink.sendIpv6(dataClass, echo);
            if (echoFrame != null) {
                frames.add(echoFrame);
            }
            solicitation = Ipv6IcmpHandler.neighborSolicitation(
                    local,
                    remote);
            byte[] solicitationFrame = normalLink.sendIpv6(
                    dataClass,
                    solicitation);
            if (solicitationFrame != null) {
                frames.add(solicitationFrame);
            }
        } finally {
            wipe(local);
            wipe(remote);
            wipe(echo);
            wipe(solicitation);
        }
    }

    private void appendUnsolicitedNeighbor(
            OrdinaryIkeAuth.DataClass dataClass,
            byte[] local,
            byte[] remote,
            List<byte[]> frames) {
        byte[] advertisement = null;
        try {
            advertisement = Ipv6IcmpHandler.unsolicitedNeighborAdvertisement(
                    local,
                    remote);
            byte[] frame = normalLink.sendIpv6(
                    dataClass,
                    advertisement);
            if (frame != null) {
                frames.add(frame);
            }
        } finally {
            wipe(local);
            wipe(remote);
            wipe(advertisement);
        }
    }

    private void routeNonIdsPacket(
            NormalLinkPipeSession.DeliveredIp packet,
            List<byte[]> ertmFrames,
            List<NormalLinkPipeSession.DeliveredIp> passthroughIp) {
        if (ids.callMedia.hasLanes()) {
            byte[] local = normalLink.localClassD(), remote = normalLink.remoteClassD();
            try { if (ids.callMedia.accept(packet, local, remote)) return; }
            finally { wipe(local); wipe(remote); }
        }
        if (nativeQuic != null && nativeQuic.accept(packet)) {
            ertmFrames.addAll(nativeQuic.poll(normalLink));
            return;
        }
        if (internetRelay != null && internetRelay.accept(packet)) {
            pollInternetRelayInto(ertmFrames);
            return;
        }
        rememberWatchLinkLocal(packet);
        byte[] icmpReply =
                packet.packet != null
                        ? Ipv6IcmpHandler.handle(packet.packet)
                        : null;
        if (icmpReply != null) {
            try {
                byte[] frame = normalLink.sendIpv6(
                        packet.dataClass != null
                                ? packet.dataClass
                                : OrdinaryIkeAuth.DataClass.CLASS_D,
                        icmpReply);
                if (frame != null) {
                    ertmFrames.add(frame);
                }
            } finally {
                wipe(icmpReply);
            }
            return;
        }
        passthroughIp.add(
                packet.copy());
    }

    private void rememberWatchLinkLocal(
            NormalLinkPipeSession.DeliveredIp packet) {
        if (packet == null || packet.packet == null
                || !packet.protectedByEsp
                || packet.packet.length < 40
                || (packet.packet[0] & 0xf0) != 0x60
                || (packet.dataClass != OrdinaryIkeAuth.DataClass.CLASS_C
                && packet.dataClass != OrdinaryIkeAuth.DataClass.CLASS_D)) {
            return;
        }
        int first = packet.packet[8] & 0xff;
        int second = packet.packet[9] & 0xff;
        if (first != 0xfe || (second & 0xc0) != 0x80) {
            return;
        }
        byte[] source = Arrays.copyOfRange(
                packet.packet,
                8,
                24);
        byte[] local = packet.dataClass == OrdinaryIkeAuth.DataClass.CLASS_D
                ? normalLink.localClassD()
                : normalLink.localClassC();
        try {
            if (!isUsableWatchLinkLocal(source, local)) {
                wipe(source);
                return;
            }
        } finally {
            wipe(local);
        }
        if (packet.dataClass == OrdinaryIkeAuth.DataClass.CLASS_D) {
            if (Arrays.equals(watchLinkLocalClassD, source)) {
                wipe(source);
                return;
            }
            wipe(watchLinkLocalClassD);
            watchLinkLocalClassD = source;
            watchLinkLocalProbeSentClassD = false;
            // The probe budget is per SA generation: a changed Watch source
            // only allows probing the new address, it must not refill the
            // generation budget.
        } else {
            if (Arrays.equals(watchLinkLocalClassC, source)) {
                wipe(source);
                return;
            }
            wipe(watchLinkLocalClassC);
            watchLinkLocalClassC = source;
            watchLinkLocalProbeSentClassC = false;
        }
    }

    /**
     * True when {@code source} is a Watch link-local address we may probe:
     * link-local prefix, non-zero interface ID, and not the host's own
     * link-local address.
     */
    static boolean isUsableWatchLinkLocal(byte[] source, byte[] hostAddress) {
        if (source == null || source.length != 16
                || source[0] != (byte) 0xfe
                || (source[1] & 0xc0) != 0x80) {
            return false;
        }
        boolean zeroInterfaceId = true;
        for (int i = 8; i < 16; i++) {
            if (source[i] != 0) {
                zeroInterfaceId = false;
                break;
            }
        }
        if (zeroInterfaceId) {
            return false;
        }
        return hostAddress == null
                || hostAddress.length != 16
                || !Arrays.equals(
                        Arrays.copyOfRange(source, 8, 16),
                        Arrays.copyOfRange(hostAddress, 8, 16));
    }

    Output retransmitTcpOutstanding() {
        requireUsable();
        return route(
                ids.retransmitTcpOutstanding());
    }

    void observeTcpRetransmitTimers(long nowMs) {
        requireUsable();
        ids.observeTcpRetransmitTimers(nowMs);
    }

    void resetTcpRetransmitTimers() {
        requireUsable();
        ids.resetTcpRetransmitTimers();
    }

    Output retransmitDueTcpOutstanding(long nowMs) {
        requireUsable();
        return route(
                ids.retransmitDueTcpOutstanding(nowMs));
    }

    void observeHandshakeRetransmitTimers(long nowMs) {
        requireUsable();
        ids.observeHandshakeRetransmitTimers(nowMs);
    }

    boolean hasHandshakeInProgress() {
        requireUsable();
        return ids.hasHandshakeInProgress();
    }

    Output retransmitDueHandshake(long nowMs) {
        requireUsable();
        return route(
                ids.retransmitDueHandshake(nowMs));
    }

    byte[] copyOldestUnacknowledgedErtmFrame() {
        requireUsable();
        return normalLink.copyOldestUnacknowledgedErtmFrame();
    }

    java.util.List<byte[]> copyUnacknowledgedErtmFrames(int limit) {
        requireUsable();
        return normalLink.copyUnacknowledgedErtmFrames(limit);
    }

    int ertmOldestTxSequence() {
        requireUsable();
        return normalLink.ertmOldestTxSequence();
    }

    /**
     * Consumes one dynamic-L2CAP ERTM frame and routes every authenticated
     * IDS packet back through the matching ordinary data class.
     */
    Output acceptErtmFrame(
            byte[] l2capPayload) {
        requireUsable();
        List<byte[]> ertmFrames =
                new ArrayList<>();
        List<NormalLinkPipeSession.DeliveredIp> passthroughIp =
                new ArrayList<>();
        List<byte[]> normalControlMessages =
                new ArrayList<>();
        List<IdsModernSessionCoordinator.Output> idsOutputs =
                new ArrayList<>();
        List<NormalLinkPipeSession.DeliveredIp> delivered =
                new ArrayList<>();
        boolean transferred = false;
        try (NormalLinkPipeSession.InboundResult normal =
                     normalLink.acceptErtmFrame(
                             l2capPayload)) {
            for (String observation : normal.linkDirectorObservations()) {
                java.util.function.Consumer<String> logger =
                        NormalLinkPipeSession.diagnosticLogger;
                if (logger != null) {
                    logger.accept("NORMAL LINK DIRECTOR RX: " + observation
                            + "; protected request authenticated=true, "
                            + "empty INFORMATIONAL ACK queued=true.");
                }
            }
            ertmFrames.addAll(
                    normal.immediateErtmFrames());
            normalControlMessages.addAll(
                    normal.controlMessages());
            delivered.addAll(
                    normal.deliveredIp());
            drainDeferredIpv6Into(
                    ertmFrames);
            for (NormalLinkPipeSession.DeliveredIp packet :
                    delivered) {
                if (isIdsPacket(
                        packet)) {
                    IdsModernSessionCoordinator.Output idsOutput =
                            ids.accept(
                                    packet.dataClass,
                                    packet.packet);
                    boolean outputTransferred = false;
                    try {
                        appendIdsOutput(
                                idsOutput,
                                ertmFrames);
                        idsOutputs.add(
                                idsOutput);
                        outputTransferred = true;
                    } finally {
                        if (!outputTransferred) {
                            idsOutput.close();
                        }
                    }
                } else {
                    // Same ICMPv6 path as acceptDeliveredIp. Live 0.2.294:
                    // ERTM non-IDS packets (incl. Neighbor Solicitation)
                    // were copied to passthrough and destroyed without NA,
                    // so Watch never learned phone Class-D reachability and
                    // never opened ids-control-channel after DeviceLinkState.
                    routeNonIdsPacket(
                            packet,
                            ertmFrames,
                            passthroughIp);
                }
            }
            drainDeferredIpv6Into(
                    ertmFrames);
            Output output =
                    new Output(
                            ertmFrames,
                            passthroughIp,
                            normalControlMessages,
                            idsOutputs);
            transferred = true;
            return output;
        } catch (RuntimeException failure) {
            poison();
            throw failure;
        } finally {
            destroyDelivered(
                    delivered);
            if (!transferred) {
                wipeAll(
                        ertmFrames);
                destroyDelivered(
                        passthroughIp);
                wipeAll(
                        normalControlMessages);
                closeIdsOutputs(
                        idsOutputs);
            }
        }
    }

    Output acceptDeliveredIp(
            List<NormalLinkPipeSession.DeliveredIp> delivered) {
        requireUsable();
        List<byte[]> ertmFrames =
                new ArrayList<>();
        List<NormalLinkPipeSession.DeliveredIp> passthroughIp =
                new ArrayList<>();
        List<byte[]> normalControlMessages =
                new ArrayList<>();
        List<IdsModernSessionCoordinator.Output> idsOutputs =
                new ArrayList<>();
        boolean transferred = false;
        try {
            if (delivered != null) {
                for (NormalLinkPipeSession.DeliveredIp packet :
                        delivered) {
                    if (isIdsPacket(
                            packet)) {
                        IdsModernSessionCoordinator.Output idsOutput =
                                ids.accept(
                                        packet.dataClass,
                                        packet.packet);
                        boolean outputTransferred = false;
                        try {
                            appendIdsOutput(
                                    idsOutput,
                                    ertmFrames);
                            idsOutputs.add(
                                    idsOutput);
                            outputTransferred = true;
                        } finally {
                            if (!outputTransferred) {
                                idsOutput.close();
                            }
                        }
                    } else {
                        routeNonIdsPacket(
                                packet,
                                ertmFrames,
                                passthroughIp);
                    }
                }
            }
            Output output =
                    new Output(
                            ertmFrames,
                            passthroughIp,
                            normalControlMessages,
                            idsOutputs);
            transferred = true;
            return output;
        } catch (RuntimeException failure) {
            poison();
            throw failure;
        } finally {
            if (!transferred) {
                wipeAll(
                        ertmFrames);
                destroyDelivered(
                        passthroughIp);
                wipeAll(
                        normalControlMessages);
                closeIdsOutputs(
                        idsOutputs);
            }
        }
    }

    IdsModernSessionCoordinator.Snapshot idsSnapshot() {
        requireUsable();
        return ids.snapshot();
    }

    boolean dataLanesReadyForApplication() {
        requireUsable();
        return ids.dataLanesReadyForApplication();
    }

    boolean classDLaneStableForApplication() {
        requireUsable();
        return ids.classDLaneStableForApplication();
    }

    boolean classCLaneStableForApplication() {
        requireUsable();
        return ids.classCLaneStableForApplication();
    }

    int ertmOutstandingCount() {
        requireUsable();
        return normalLink.ertmOutstandingCount();
    }

    boolean ertmTransmitBlocked() {
        requireUsable();
        return normalLink.ertmTransmitBlocked();
    }

    long tcpUnacknowledgedSendBytes() {
        requireUsable();
        return ids.tcpUnacknowledgedSendBytes();
    }

    long tcpAcknowledgementProgress() {
        requireUsable();
        return ids.tcpAcknowledgementProgress();
    }

    String tcpUnacknowledgedSendSummary() {
        requireUsable();
        return ids.tcpUnacknowledgedSendSummary();
    }

    void setPayloadFastRetransmitEnabled(
            boolean enabled) {
        requireUsable();
        ids.setPayloadFastRetransmitEnabled(
                enabled);
    }

    int effectivePeerMaxPairingVersion() {
        requireUsable();
        return ids.effectivePeerMaxPairingVersion();
    }

    Integer observedPeerMaxPairingVersion() {
        if (ids == null) return null;
        return ids.observedPeerMaxPairingVersion();
    }

    NormalLinkPipeSession.Phase normalLinkPhase() {
        requireUsable();
        return normalLink.phase();
    }

    private Output route(
            IdsModernSessionCoordinator.Output idsOutput) {
        List<byte[]> ertmFrames =
                new ArrayList<>();
        List<IdsModernSessionCoordinator.Output> idsOutputs =
                new ArrayList<>();
        boolean transferred = false;
        try {
            appendIdsOutput(
                    idsOutput,
                    ertmFrames);
            idsOutputs.add(
                    idsOutput);
            Output output =
                    new Output(
                            ertmFrames,
                            new ArrayList<>(),
                            new ArrayList<>(),
                            idsOutputs);
            transferred = true;
            return output;
        } catch (RuntimeException failure) {
            poison();
            throw failure;
        } finally {
            if (!transferred) {
                wipeAll(
                        ertmFrames);
                if (idsOutputs.isEmpty()) {
                    idsOutput.close();
                } else {
                    closeIdsOutputs(
                            idsOutputs);
                }
            }
        }
    }

    private void appendIdsOutput(
            IdsModernSessionCoordinator.Output output,
            List<byte[]> ertmFrames) {
        drainDeferredIpv6Into(
                ertmFrames);
        for (IdsModernSessionCoordinator.RoutedPacket packet :
                output.packets()) {
            byte[] clearIpv6 =
                    packet.clearIpv6Packet();
            try {
                // Anything behind an already queued packet has to queue too,
                // otherwise the peer TCP stack sees the stream out of order.
                if (!deferredIpv6.isEmpty()) {
                    deferredIpv6.add(
                            new DeferredIpv6(
                                    packet.dataClass,
                                    clearIpv6.clone()));
                    continue;
                }
                byte[] frame = normalLink.sendIpv6(
                        packet.dataClass,
                        clearIpv6);
                if (frame != null) {
                    ertmFrames.add(frame);
                    idsIpv6FramesEmitted++;
                } else {
                    // The ERTM transmit window is full. The IDS coordinator has
                    // already accounted for this packet as sent, so dropping it
                    // would silently lose an application message; hold it until
                    // the window reopens instead.
                    deferredIpv6.add(
                            new DeferredIpv6(
                                    packet.dataClass,
                                    clearIpv6.clone()));
                }
            } finally {
                wipe(
                        clearIpv6);
            }
        }
    }

    private void drainDeferredIpv6Into(
            List<byte[]> ertmFrames) {
        while (!deferredIpv6.isEmpty()) {
            DeferredIpv6 head =
                    deferredIpv6.get(0);
            byte[] frame = normalLink.sendIpv6(
                    head.dataClass,
                    head.clearIpv6Packet);
            if (frame == null) {
                return;
            }
            ertmFrames.add(frame);
            idsIpv6FramesEmitted++;
            deferredIpv6.remove(0);
            wipe(
                    head.clearIpv6Packet);
        }
    }

    long idsIpv6FramesEmitted() {
        return idsIpv6FramesEmitted;
    }

    boolean hasDeferredIpv6() {
        return !poisoned
                && !closed
                && !deferredIpv6.isEmpty();
    }

    int deferredIpv6Count() {
        return deferredIpv6.size();
    }

    /** Re-sends IPv6 packets that were held back by a full ERTM window. */
    Output drainDeferredIpv6() {
        requireUsable();
        List<byte[]> ertmFrames =
                new ArrayList<>();
        boolean transferred = false;
        try {
            drainDeferredIpv6Into(
                    ertmFrames);
            Output output =
                    new Output(
                            ertmFrames,
                            new ArrayList<>(),
                            new ArrayList<>(),
                            new ArrayList<>());
            transferred = true;
            return output;
        } catch (RuntimeException failure) {
            poison();
            throw failure;
        } finally {
            if (!transferred) {
                wipeAll(
                        ertmFrames);
            }
        }
    }

    private static final class DeferredIpv6 {
        private final OrdinaryIkeAuth.DataClass dataClass;
        private final byte[] clearIpv6Packet;

        private DeferredIpv6(
                OrdinaryIkeAuth.DataClass dataClass,
                byte[] clearIpv6Packet) {
            this.dataClass = dataClass;
            this.clearIpv6Packet = clearIpv6Packet;
        }
    }

    private boolean isIdsPacket(
            NormalLinkPipeSession.DeliveredIp packet) {
        OrdinaryIkeAuth.DataClass dc =
                packet.dataClass != null
                        ? packet.dataClass
                        : OrdinaryIkeAuth.DataClass.CLASS_D;
        return ids.recognizesInbound(
                dc,
                packet.packet);
    }

    boolean isLegacyS3() {
        requireUsable();
        return normalLink.isLegacyS3();
    }

    private void requireUsable() {
        if (poisoned) {
            throw new IllegalStateException(
                    "Normal-link IDS bridge is poisoned");
        }
        if (closed) {
            throw new IllegalStateException(
                    "Normal-link IDS bridge is closed");
        }
    }

    private void poison() {
        if (poisoned
                || closed) {
            return;
        }
        poisoned = true;
        closeOwnedSessions();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        nativeSnapshotEndpoints = List.of();
        if (nativeQuic != null) { nativeQuic.close(); nativeQuic = null; }
        if (internetRelay != null) { internetRelay.close(); internetRelay = null; }
        closeOwnedSessions();
    }

    private void closeOwnedSessions() {
        try {
            for (DeferredIpv6 held : deferredIpv6) {
                wipe(
                        held.clearIpv6Packet);
            }
            deferredIpv6.clear();
            wipe(watchLinkLocalClassC);
            wipe(watchLinkLocalClassD);
            watchLinkLocalClassC = null;
            watchLinkLocalClassD = null;
            ids.close();
        } finally {
            normalLink.close();
        }
    }

    static final class Output
            implements AutoCloseable {
        private final List<byte[]> ertmFrames;
        private final List<NormalLinkPipeSession.DeliveredIp> passthroughIp;
        private final List<byte[]> normalControlMessages;
        private final List<IdsModernSessionCoordinator.Output> idsOutputs;
        private boolean closed;

        private Output(
                List<byte[]> ertmFrames,
                List<NormalLinkPipeSession.DeliveredIp> passthroughIp,
                List<byte[]> normalControlMessages,
                List<IdsModernSessionCoordinator.Output> idsOutputs) {
            this.ertmFrames =
                    new ArrayList<>(
                            ertmFrames);
            this.passthroughIp =
                    new ArrayList<>(
                            passthroughIp);
            this.normalControlMessages =
                    new ArrayList<>(
                            normalControlMessages);
            this.idsOutputs =
                    new ArrayList<>(
                            idsOutputs);
            ertmFrames.clear();
            passthroughIp.clear();
            normalControlMessages.clear();
            idsOutputs.clear();
        }

        List<byte[]> ertmFrames() {
            requireOpen();
            return deepCopy(
                    ertmFrames);
        }

        List<NormalLinkPipeSession.DeliveredIp> passthroughIp() {
            requireOpen();
            return copyDelivered(
                    passthroughIp);
        }

        List<byte[]> normalControlMessages() {
            requireOpen();
            return deepCopy(
                    normalControlMessages);
        }

        List<IdsModernSessionCoordinator.SessionEvent> idsEvents() {
            requireOpen();
            List<IdsModernSessionCoordinator.SessionEvent> events =
                    new ArrayList<>();
            for (IdsModernSessionCoordinator.Output output :
                    idsOutputs) {
                events.addAll(
                        output.events());
            }
            return Collections.unmodifiableList(
                    events);
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException(
                        "Normal-link IDS output is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipeAll(
                    ertmFrames);
            destroyDelivered(
                    passthroughIp);
            wipeAll(
                    normalControlMessages);
            closeIdsOutputs(
                    idsOutputs);
        }
    }

    private static List<byte[]> deepCopy(
            List<byte[]> values) {
        List<byte[]> output =
                new ArrayList<>(
                        values.size());
        for (byte[] value :
                values) {
            output.add(
                    value.clone());
        }
        return output;
    }

    private static List<NormalLinkPipeSession.DeliveredIp> copyDelivered(
            List<NormalLinkPipeSession.DeliveredIp> values) {
        List<NormalLinkPipeSession.DeliveredIp> output =
                new ArrayList<>(
                        values.size());
        for (NormalLinkPipeSession.DeliveredIp value :
                values) {
            output.add(
                    value.copy());
        }
        return output;
    }

    private static void closeIdsOutputs(
            List<IdsModernSessionCoordinator.Output> values) {
        for (IdsModernSessionCoordinator.Output value :
                values) {
            value.close();
        }
        values.clear();
    }

    private static void destroyDelivered(
            List<NormalLinkPipeSession.DeliveredIp> values) {
        for (NormalLinkPipeSession.DeliveredIp value :
                values) {
            value.destroy();
        }
        values.clear();
    }

    private static void wipeAll(
            List<byte[]> values) {
        for (byte[] value :
                values) {
            wipe(
                    value);
        }
        values.clear();
    }

    private static void wipe(
            byte[] value) {
        if (value != null) {
            Arrays.fill(
                    value,
                    (byte) 0);
        }
    }
}
