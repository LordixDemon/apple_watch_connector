package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.strategy.PersistencePort;
import dev.applewatchandroid.bridge.strategy.SessionConfig;
import dev.applewatchandroid.bridge.strategy.StrategyRegistry;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.strategy.UiPromptPort;
import dev.applewatchandroid.bridge.strategy.s1.SimultaneousLegacyStrategy;
import dev.applewatchandroid.bridge.strategy.s2.SequentialLegacyStrategy;
import dev.applewatchandroid.bridge.strategy.s3.DirectIpsecLegacyStrategy;
import dev.applewatchandroid.bridge.strategy.s4.NetworkRelayStrategy;
import dev.applewatchandroid.bridge.transport.HciTransport;
import dev.applewatchandroid.bridge.transport.L2capChannelMux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Package-private adapter bridging {@link HalTransportSession} to the modular
 * {@code transport} and {@code strategy} packages.
 *
 * <p>Hooks {@link #openAttClientScope()} directly into
 * {@link BluetoothFixedChannelRouter#setAttClientActive(boolean)} so local GATT ATT client
 * transactions receive Server-to-Client PDUs on a live {@link HalTransportSession} without
 * disabling concurrent Watch-initiated GATT server servicing.</p>
 */
final class HalHciTransportAdapter implements HciTransport {
    private final HalTransportSession session;

    static boolean isSupportedLegacyNssRequest(ProtocolHost.OutboundAppMessage msg) {
        return msg != null
                && !msg.dataFrame
                && NanoSystemSettingsDiagnostics.TOPIC.equals(msg.topic)
                && msg.protobufType == NanoSystemSettingsDiagnostics.ABOUT_REQUEST;
    }

    HalHciTransportAdapter(HalTransportSession session) {
        this.session = session;
    }

    @Override
    public int connectionHandle() {
        return session.connectionHandle;
    }

    @Override
    public int peerAddressType() {
        return session.peerConnectionAddressType;
    }

    @Override
    public byte[] peerAddress() {
        return session.peerConnectionAddress == null ? null : session.peerConnectionAddress.clone();
    }

    @Override
    public String watchAdvertisingName() {
        HciCodec.AdvertisingReport t = session.experimentalTarget();
        return (t != null && t.legacySetup != null) ? t.legacySetup.localName : null;
    }

    @Override
    public int watchAdvertisingId() {
        HciCodec.AdvertisingReport t = session.experimentalTarget();
        return (t != null && t.legacySetup != null) ? t.legacySetup.advertisingIdentifier : -1;
    }

    @Override
    public byte[] watchRawAdvertisement() {
        HciCodec.AdvertisingReport t = session.experimentalTarget();
        return (t != null && t.data != null) ? t.data.clone() : null;
    }

    @Override
    public byte[] watchSetupData() {
        HciCodec.AdvertisingReport t = session.experimentalTarget();
        return (t != null && t.setup != null && t.setup.watchSetupData != null)
                ? t.setup.watchSetupData.clone()
                : null;
    }

    @Override
    public BluetoothLocalIdentity localIdentity() {
        return session.localIdentity;
    }

    @Override
    public void checkStop() throws Exception {
        session.checkStop();
    }

    @Override
    public void sendL2cap(int cid, byte[] payload, String label) throws Exception {
        try {
            session.sendL2cap(cid, payload, label);
        } catch (IllegalStateException disconnectedRace) {
            if (disconnectedRace.getMessage() != null
                    && disconnectedRace.getMessage().contains("without configured live connection")) {
                throw new HostException("Watch disconnected before L2CAP send (" + label + ")", disconnectedRace);
            }
            throw disconnectedRace;
        }
    }

    @Override
    public Packet nextPacket(long deadlineMs) throws Exception {
        byte[] deferredSmp = session.deferredSmpPdus.poll();
        if (deferredSmp != null) {
            try {
                List<byte[]> fragments = HciCodec.buildLeAclL2capFragments(
                        session.connectionHandle,
                        BluetoothSmpCodec.FIXED_CID,
                        deferredSmp,
                        251);
                return new Packet(PacketKind.ACL, fragments.get(0));
            } finally {
                Arrays.fill(deferredSmp, (byte) 0);
            }
        }
        HalTransportSession.Packet p = session.nextPacket(deadlineMs);
        if (p == null) {
            throw new TimeoutException("packet deadline elapsed");
        }
        return new Packet(
                p.kind == HalTransportSession.PacketKind.EVENT ? PacketKind.EVENT : PacketKind.ACL,
                p.bytes);
    }

    @Override
    public void startLeEncryption(byte[] rand, int ediv, byte[] longTermKey) throws Exception {
        session.startLeEncryption(rand, ediv, longTermKey);
    }

    @Override
    public void negotiateLeLinkParameters() throws Exception {
        if (session.connectionHandle >= 0) {
            session.negotiateLeLinkParameters(session.connectionHandle);
        }
    }

    @Override
    public AutoCloseable openAttClientScope() {
        boolean previous = session.normalLink.fixedChannelRouter.isAttClientActive();
        session.normalLink.fixedChannelRouter.setAttClientActive(true);
        return () -> session.normalLink.fixedChannelRouter.setAttClientActive(previous);
    }

    @Override
    public byte[] handlePeerAttRequest(byte[] request) throws Exception {
        return session.normalLink.normalAttServer.accept(session.connectionHandle, request);
    }

    @Override
    public void log(String message) {
        ProtocolHost.log(message);
    }

    static PersistencePort persistencePort(HalTransportSession session) {
        return new PersistencePort() {
            @Override
            public void persistBondSecretOrFail(byte[] bondSecretRecord) throws Exception {
                session.persistBondSecretOrFail(bondSecretRecord);
            }

            @Override
            public void persistPairingSessionOrFail(PairingSessionRecord record) throws Exception {
                session.persistPairingSessionOrFail(record);
                byte[] serialized = record.serialize();
                try {
                    PairingSessionRecord copy = PairingSessionRecord.parse(serialized);
                    if (session.activePairingSessionRecord != null) {
                        session.activePairingSessionRecord.destroy();
                    }
                    session.activePairingSessionRecord = copy;
                } finally {
                    Arrays.fill(serialized, (byte) 0);
                }
            }

            @Override
            public void persistAndReplaceActivePairingSession(PairingSessionRecord replacement) throws Exception {
                session.persistAndReplaceActivePairingSession(replacement);
            }
        };
    }

    static UiPromptPort uiPromptPort(HalTransportSession session) {
        return new UiPromptPort() {
            private static final int MAX_CONSECUTIVE_APP_OUTBOUND = 4;
            private static final int MAX_CONSECUTIVE_PROXY_OUTBOUND = 4;
            private boolean legacyOperationalReady;
            private UUID legacyOperationalEpoch;
            private volatile SoftwareUpdateSession legacySoftwareUpdate;
            private final Object legacySoftwareUpdatePublishLock = new Object();
            private final java.util.Set<String> inFlightTermsFetches =
                    java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            private final Map<String, Long> lastTermsFetchAttemptMs =
                    java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());
            private static final long TERMS_FETCH_RETRY_COOLDOWN_MS = 60_000L;
            private volatile NsurlSessionProxySession legacyNsurlSessionProxy;
            private int consecutiveAppOutbound;
            private int consecutiveProxyOutbound;
            private byte[] legacyPeerClassAKey;
            private UUID legacyHealthLocalIdsUuid;
            private UUID legacyHealthPeerIdsUuid;
            private final Map<String, HealthOutboundIpcCodec.Header> pendingLegacyHealthHeaders = new LinkedHashMap<>();

            @Override
            public char[] awaitSixDigitPin(long timeoutMs) throws Exception {
                ProtocolHost.log("PIN_REQUIRED: enter the six-digit code displayed on the Watch.");
                long deadline = BridgeClock.elapsedRealtime() + Math.max(1L, timeoutMs);
                while (BridgeClock.elapsedRealtime() < deadline) {
                    session.checkStop();
                    long remaining = Math.min(250L, Math.max(1L, deadline - BridgeClock.elapsedRealtime()));
                    char[] pin = session.pinInputs.poll(remaining, TimeUnit.MILLISECONDS);
                    if (pin != null) {
                        return pin;
                    }
                }
                throw new HostException("Timed out waiting for six-digit Watch PIN input");
            }

            @Override
            public void log(String message) {
                ProtocolHost.log(message);
            }

            @Override
            public void emitSetupPhase(String phase) {
                if (phase != null && !phase.isBlank()) {
                    System.out.println("WATCH_SETUP_PHASE_V1:" + phase);
                    System.out.flush();
                }
            }

            @Override
            public void reportLegacyIdsStatus(String nanoRegistryProbeStatus, boolean watchPropertiesObserved) {
                if (nanoRegistryProbeStatus != null && !nanoRegistryProbeStatus.isBlank()) {
                    session.legacyNanoRegistryProbeStatus = nanoRegistryProbeStatus;
                }
                if (watchPropertiesObserved) {
                    session.legacyWatchPropertiesObserved = true;
                }
            }

            @Override
            public void attachActivationChallenge() {
                ActivationChallengeManager.attach(
                        line -> {
                            System.out.println(line);
                            System.out.flush();
                        },
                        ProtocolHost::log);
            }

            @Override
            public void detachActivationChallenge() {
                ActivationChallengeManager.detach();
            }

            @Override
            public boolean offerActivationChallenge(byte[] responseBody, long generation, int attempt) {
                if (responseBody == null || responseBody.length == 0) {
                    return false;
                }
                ActivationChallengeCodec.PageInfo page = ActivationChallengeCodec.classify(responseBody);
                ActivationChallengeManager.offerPage(page, generation, attempt);
                return true;
            }

            @Override
            public ActivationChallengeOutcome pollActivationChallenge() {
                ActivationChallengeManager.Resolution res = ActivationChallengeManager.pollResolution();
                if (res == null) {
                    return null;
                }
                try {
                    if (res.isSuccess()) {
                        return new ActivationChallengeOutcome(
                                true,
                                false,
                                res.statusCode,
                                res.body,
                                res.archivedHeaders,
                                null);
                    }
                    return new ActivationChallengeOutcome(
                            false,
                            res.cancelled,
                            res.statusCode,
                            null,
                            null,
                            res.failure);
                } finally {
                    res.destroy();
                }
            }

            @Override
            public boolean publishOperationalIdsReady(
                    PairingSessionRecord record,
                    String peerProductVersion,
                    String peerBuildVersion) {
                return publishOperationalIdsReady(record, null, peerProductVersion, peerBuildVersion, null);
            }

            @Override
            public boolean publishOperationalIdsReady(
                    PairingSessionRecord record,
                    String peerProductType,
                    String peerProductVersion,
                    String peerBuildVersion,
                    byte[] livePeerClassAPublicKey) {
                if (legacyOperationalReady || session.operationalPairingId == null) {
                    return legacyOperationalReady;
                }
                PairingSessionRecord effectiveRecord =
                        record != null ? record : session.activePairingSessionRecord;
                OperationalSessionPolicy.requireMatchingActivatedPair(
                        effectiveRecord, session.operationalPairingId);
                UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
                legacyOperationalEpoch = epoch;
                legacyOperationalReady = true;
                System.out.println("BRIDGE_TRANSPORT_V1:READY:" + epoch);
                System.out.flush();
                ProtocolHost.log("OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled.");
                publishLegacyHealthBootstrap(effectiveRecord, epoch, peerProductType, peerBuildVersion, livePeerClassAPublicKey);
                try {
                    SoftwareUpdateSession fresh = new SoftwareUpdateSession(
                            UUID.fromString(session.operationalPairingId),
                            epoch,
                            peerProductVersion,
                            peerBuildVersion,
                            BridgePaths.files());
                    SoftwareUpdateSession previousUpdate;
                    synchronized (legacySoftwareUpdatePublishLock) {
                        previousUpdate = legacySoftwareUpdate;
                        legacySoftwareUpdate = fresh;
                    }
                    lastTermsFetchAttemptMs.clear();
                    if (previousUpdate != null) {
                        previousUpdate.close();
                    }
                    publishLegacySoftwareUpdateIfActive(fresh);
                    ProtocolHost.offerOutbound(
                            session.outboundAppMessages,
                            new ProtocolHost.OutboundAppMessage(
                                    SoftwareUpdateCodec.TOPIC,
                                    0,
                                    SoftwareUpdateSession.ADD_CLIENT_COMMAND.getBytes(StandardCharsets.US_ASCII),
                                    true));
                    ProtocolHost.offerOutbound(
                            session.outboundAppMessages,
                            new ProtocolHost.OutboundAppMessage(
                                    SoftwareUpdateCodec.TOPIC,
                                    0,
                                    SoftwareUpdateSession.QUERY_COMMAND.getBytes(StandardCharsets.US_ASCII),
                                    true));
                } catch (IOException | IllegalArgumentException unavailable) {
                    ProtocolHost.log("SOFTWARE UPDATE unavailable: authenticated system version/checkpoint required.");
                }
                NsurlSessionProxySession previousProxy = legacyNsurlSessionProxy;
                if (previousProxy != null) {
                    previousProxy.close();
                }
                legacyNsurlSessionProxy = new NsurlSessionProxySession(ProtocolHost::log);
                consecutiveAppOutbound = 0;
                consecutiveProxyOutbound = 0;
                return true;
            }

            private void publishLegacyHealthBootstrap(
                    PairingSessionRecord effectiveRecord,
                    UUID epoch,
                    String peerProductType,
                    String peerBuildVersion,
                    byte[] livePeerClassAPublicKey) {
                if (effectiveRecord == null || session.operationalPairingId == null || epoch == null) {
                    return;
                }
                byte[] ext = effectiveRecord.strategyExtension();
                byte[] classAKey = null;
                String peerIdsId = effectiveRecord.peerIdsDeviceId();
                byte[] peerFrame = null;
                byte[] regFrame = null;
                try (LegacyIdsPeerKeysCodec.PeerKeys savedKeys = LegacyIdsPeerKeysCodec.decodeOrNull(ext)) {
                    if (savedKeys != null) {
                        classAKey = savedKeys.copyClassAPublicKey();
                        if ((peerIdsId == null || peerIdsId.isBlank()) && savedKeys.peerIdsDeviceId() != null) {
                            peerIdsId = savedKeys.peerIdsDeviceId();
                        }
                    }
                    if (classAKey == null && livePeerClassAPublicKey != null && livePeerClassAPublicKey.length > 0) {
                        IdsMessageProtectionIdentity.validatePublic(livePeerClassAPublicKey);
                        classAKey = livePeerClassAPublicKey.clone();
                    }
                    String localIdsId = effectiveRecord.localIdsDeviceUuid();
                    if (classAKey == null || localIdsId == null || peerIdsId == null) {
                        ProtocolHost.log(String.format(
                                Locale.US,
                                "[EXPERIMENTAL LEGACY] HEALTH bootstrap skipped: hasClassAKey=%s hasLocalIds=%s hasPeerIds=%s; keys logged=false.",
                                classAKey != null,
                                localIdsId != null,
                                peerIdsId != null));
                        return;
                    }
                    UUID pairUuid = UUID.fromString(session.operationalPairingId);
                    UUID localUuid = UUID.fromString(localIdsId);
                    UUID peerUuid = UUID.fromString(peerIdsId);
                    if (localUuid.equals(peerUuid)) {
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] HEALTH bootstrap skipped: local and peer IDS identifiers match.");
                        return;
                    }
                    HalTransportSession.wipe(legacyPeerClassAKey);
                    legacyPeerClassAKey = classAKey.clone();
                    legacyHealthLocalIdsUuid = localUuid;
                    legacyHealthPeerIdsUuid = peerUuid;
                    try (var identity = new HealthPeerIdentityCodec.Identity(
                            pairUuid, epoch, localUuid, peerUuid, classAKey)) {
                        peerFrame = HealthPeerIdentityCodec.encode(identity);
                        System.out.println(HealthPeerIdentityCodec.PREFIX
                                + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                        System.out.flush();
                    }
                    String effectiveProduct = (peerProductType != null && peerProductType.matches("Watch[0-9]{1,3},[0-9]{1,3}"))
                            ? peerProductType
                            : effectiveRecord.peerProductType();
                    String effectiveBuild = (peerBuildVersion != null && peerBuildVersion.matches("[0-9]{1,3}[A-Z][0-9]{1,6}[a-z]?"))
                            ? peerBuildVersion
                            : (effectiveRecord.peerBuildVersion() != null
                                    && effectiveRecord.peerBuildVersion().matches("[0-9]{1,3}[A-Z][0-9]{1,6}[a-z]?")
                                    ? effectiveRecord.peerBuildVersion()
                                    : null);
                    if (effectiveProduct != null && effectiveProduct.matches("Watch[0-9]{1,3},[0-9]{1,3}")) {
                        var obs = new HealthRegistryObservationCodec.Observation(
                                pairUuid, epoch, localUuid, peerUuid, effectiveProduct, effectiveBuild, null);
                        regFrame = HealthRegistryObservationCodec.encode(obs);
                        System.out.println(HealthRegistryObservationCodec.PREFIX
                                + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP));
                        System.out.flush();
                        ProtocolHost.log(String.format(
                                Locale.US,
                                "[EXPERIMENTAL LEGACY] HEALTH bootstrap published: product=%s build=%s protoVer=%d; keys logged=false.",
                                effectiveProduct,
                                effectiveBuild != null ? effectiveBuild : "unknown",
                                HealthSyncStateStore.protocolVersionForBuild(effectiveBuild)));
                    } else {
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] HEALTH registry bootstrap skipped: Watch productType unavailable.");
                    }
                } catch (Exception failure) {
                    ProtocolHost.log("[EXPERIMENTAL LEGACY] HEALTH bootstrap unavailable: "
                            + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                } finally {
                    HalTransportSession.wipe(ext);
                    HalTransportSession.wipe(classAKey);
                    HalTransportSession.wipe(peerFrame);
                    HalTransportSession.wipe(regFrame);
                }
            }

            @Override
            public void publishOperationalIdsDown() {
                NsurlSessionProxySession proxy = legacyNsurlSessionProxy;
                legacyNsurlSessionProxy = null;
                if (proxy != null) {
                    proxy.close();
                }
                consecutiveAppOutbound = 0;
                consecutiveProxyOutbound = 0;
                if (!legacyOperationalReady) {
                    return;
                }
                legacyOperationalReady = false;
                legacyOperationalEpoch = null;
                HalTransportSession.wipe(legacyPeerClassAKey);
                legacyPeerClassAKey = null;
                legacyHealthLocalIdsUuid = null;
                legacyHealthPeerIdsUuid = null;
                pendingLegacyHealthHeaders.clear();
                SoftwareUpdateSession closingUpdate;
                synchronized (legacySoftwareUpdatePublishLock) {
                    closingUpdate = legacySoftwareUpdate;
                    legacySoftwareUpdate = null;
                }
                lastTermsFetchAttemptMs.clear();
                if (closingUpdate != null) {
                    closingUpdate.close();
                }
                ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
                System.out.println("BRIDGE_TRANSPORT_V1:DOWN");
                System.out.flush();
            }

            @Override
            public OperationalAppEnvelope pollOperationalOutboundMessage() {
                if (!legacyOperationalReady) {
                    return null;
                }
                ProtocolHost.OPERATIONAL_REQUESTS.expire(BridgeClock.elapsedRealtime());
                NsurlSessionProxySession proxy = legacyNsurlSessionProxy;
                if (proxy != null
                        && proxy.hasPendingOutbound()
                        && consecutiveAppOutbound >= MAX_CONSECUTIVE_APP_OUTBOUND) {
                    OperationalAppEnvelope proxyEnv = pollProxyOutboundEnvelope(proxy);
                    if (proxyEnv != null) {
                        consecutiveAppOutbound = 0;
                        consecutiveProxyOutbound++;
                        return proxyEnv;
                    }
                }
                OperationalAppEnvelope appEnv = pollAppOutboundEnvelope();
                if (appEnv != null) {
                    consecutiveProxyOutbound = 0;
                    consecutiveAppOutbound++;
                    return appEnv;
                }
                if (proxy != null
                        && (consecutiveProxyOutbound < MAX_CONSECUTIVE_PROXY_OUTBOUND
                                || session.outboundAppMessages.isEmpty())) {
                    OperationalAppEnvelope proxyEnv = pollProxyOutboundEnvelope(proxy);
                    if (proxyEnv != null) {
                        consecutiveAppOutbound = 0;
                        consecutiveProxyOutbound++;
                        return proxyEnv;
                    }
                }
                consecutiveAppOutbound = 0;
                consecutiveProxyOutbound = 0;
                return null;
            }

            private OperationalAppEnvelope pollProxyOutboundEnvelope(NsurlSessionProxySession proxy) {
                NsurlSessionProxySession.OutboundMessage next = proxy.pollOutbound();
                if (next == null) {
                    return null;
                }
                try (NsurlSessionProxySession.OutboundMessage proxyOut = next) {
                    byte[] proxyPayload = proxyOut.copyPayload();
                    try {
                        ProtocolHost.log(String.format(
                                Locale.US,
                                "[EXPERIMENTAL LEGACY] NSURLSESSIONPROXY TX: pbType=%d resp=%s expectReply=%s lane=%s prio=%d protClass=%s corr=%s peerResp=%s%s bytes=%d; payload logged=false.",
                                proxyOut.pbType(),
                                proxyOut.isResponse(),
                                proxyOut.expectsPeerResponse(),
                                proxyOut.laneName() != null ? proxyOut.laneName() : "default",
                                proxyOut.idsPriority(),
                                proxyOut.protectionClass() != null ? proxyOut.protectionClass().toString() : "default",
                                corrPrefix(proxyOut.messageUuid()),
                                corrPrefix(proxyOut.peerResponseIdentifier()),
                                proxyOut.proxySeq() >= 0L ? (" proxySeq=" + proxyOut.proxySeq()) : "",
                                proxyPayload.length));
                        return new OperationalAppEnvelope(
                                IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                                false,
                                proxyOut.pbType(),
                                proxyOut.isResponse(),
                                proxyOut.peerResponseIdentifier(),
                                proxyOut.wantsAppAck(),
                                proxyOut.expectsPeerResponse(),
                                proxyOut.messageUuid(),
                                proxyOut.laneName(),
                                proxyOut.protectionClass(),
                                proxyOut.idsPriority(),
                                proxyPayload);
                    } finally {
                        HalTransportSession.wipe(proxyPayload);
                    }
                }
            }

            private OperationalAppEnvelope pollAppOutboundEnvelope() {
                ProtocolHost.OutboundAppMessage msg;
                while ((msg = session.outboundAppMessages.poll()) != null) {
                    byte[] preparedUpdate = null;
                    byte[] preparedPing = null;
                    try {
                        if (msg.health != null) {
                            if (session.operationalPairingId == null
                                    || legacyOperationalEpoch == null
                                    || legacyHealthLocalIdsUuid == null
                                    || legacyHealthPeerIdsUuid == null) {
                                ProtocolHost.publishHealthSendStatus(msg.health, BridgeCommandCodec.Stage.REJECTED);
                                continue;
                            }
                            msg.health.requireContext(
                                    UUID.fromString(session.operationalPairingId),
                                    legacyHealthLocalIdsUuid,
                                    legacyHealthPeerIdsUuid,
                                    legacyOperationalEpoch,
                                    BridgeClock.elapsedRealtime());
                            HealthDataEventCodec.requireEncryptedDictionary(msg.payload);
                            String healthUuid = msg.health.message().toString().toUpperCase(Locale.ROOT);
                            if (pendingLegacyHealthHeaders.size() >= 64) {
                                String oldest = pendingLegacyHealthHeaders.keySet().iterator().next();
                                pendingLegacyHealthHeaders.remove(oldest);
                            }
                            pendingLegacyHealthHeaders.put(healthUuid, msg.health);
                            ProtocolHost.publishHealthSendStatus(msg.health, BridgeCommandCodec.Stage.IDS_QUEUED);
                            ProtocolHost.log("HEALTH SEND IDS queued (legacy S2): encrypted native request bytes="
                                    + msg.payload.length + "; ciphertext only; samples/anchors not committed.");
                            return new OperationalAppEnvelope(
                                    IdsApplicationRoute.HEALTH_SYNC_SERVICE,
                                    true,
                                    0,
                                    true,
                                    healthUuid,
                                    msg.payload);
                        }
                        if (msg.request != null
                                && !ProtocolHost.OPERATIONAL_REQUESTS.canSend(
                                        msg.request, BridgeClock.elapsedRealtime())) {
                            continue;
                        }
                        if (SoftwareUpdateCodec.TOPIC.equals(msg.topic)) {
                            SoftwareUpdateSession su = legacySoftwareUpdate;
                            if (su == null || session.operationalPairingId == null) {
                                throw new IllegalStateException("No authenticated update session");
                            }
                            if (msg.request != null
                                    && legacyOperationalEpoch != null
                                    && !msg.request.epoch().equals(legacyOperationalEpoch)) {
                                throw new IllegalArgumentException("Update session changed");
                            }
                            String updateCommand = new String(msg.payload, StandardCharsets.US_ASCII);
                            if (SoftwareUpdateSession.QUERY_COMMAND.equals(updateCommand)
                                    || SoftwareUpdateSession.SCAN_COMMAND.equals(updateCommand)
                                    || SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND.equals(updateCommand)) {
                                lastTermsFetchAttemptMs.clear();
                            }
                            boolean isAddClient = SoftwareUpdateSession.ADD_CLIENT_COMMAND.equals(updateCommand);
                            preparedUpdate = isAddClient
                                    ? su.prepareAddClient()
                                    : su.prepare(updateCommand, System.currentTimeMillis());
                            String messageUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                            if (!isAddClient) {
                                su.queued(messageUuid, preparedUpdate);
                                publishLegacySoftwareUpdateIfActive(su);
                            }
                            if (msg.request != null) {
                                ProtocolHost.OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request, SoftwareUpdateCodec.TOPIC, messageUuid, -1);
                            }
                            ProtocolHost.log(String.format(
                                    Locale.US,
                                    "SOFTWARE UPDATE TX (legacy S2): command=%s bytes=%d corr=%s; payload values logged=false.",
                                    updateCommand,
                                    preparedUpdate.length,
                                    messageUuid.substring(0, 8)));
                            return new OperationalAppEnvelope(
                                    SoftwareUpdateCodec.TOPIC,
                                    true,
                                    0,
                                    !isAddClient,
                                    messageUuid,
                                    preparedUpdate);
                        }
                        if (isSupportedLegacyNssRequest(msg)) {
                            String messageUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                            if (msg.request != null) {
                                ProtocolHost.OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        NanoSystemSettingsDiagnostics.TOPIC,
                                        messageUuid,
                                        NanoSystemSettingsDiagnostics.ABOUT_RESPONSE);
                            }
                            ProtocolHost.log(String.format(
                                    Locale.US,
                                    "NSS ABOUT TX (legacy S2): pbType=%d bytes=%d corr=%s; values logged=false.",
                                    msg.protobufType,
                                    msg.payload == null ? 0 : msg.payload.length,
                                    messageUuid.substring(0, 8)));
                            return new OperationalAppEnvelope(
                                    NanoSystemSettingsDiagnostics.TOPIC,
                                    false,
                                    msg.protobufType,
                                    true,
                                    messageUuid,
                                    msg.payload);
                        }
                        if (!msg.dataFrame
                                && PairedSyncCodec.isService(msg.topic)
                                && msg.payload != null
                                && msg.payload.length > 0) {
                            String messageUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                            if (msg.request != null) {
                                ProtocolHost.OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        msg.topic,
                                        messageUuid,
                                        OperationalRequestTracker.TERMINAL_AT_APP_ACK);
                            }
                            ProtocolHost.log(String.format(
                                    Locale.US,
                                    "WATCH SETTINGS TX (legacy S2): pbType=%d bytes=%d corr=%s; values logged=false.",
                                    msg.protobufType,
                                    msg.payload.length,
                                    messageUuid.substring(0, 8)));
                            return new OperationalAppEnvelope(
                                    msg.topic,
                                    false,
                                    msg.protobufType,
                                    false,
                                    messageUuid,
                                    msg.payload);
                        }
                        if (!msg.dataFrame && IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(msg.topic)) {
                            FindMyLocalDeviceCodec.requireSoundType(msg.protobufType);
                            preparedPing = new FindMyLocalDeviceCodec.PlaySoundRequest(
                                    System.currentTimeMillis() / 1000.0, null).encode();
                            String messageUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                            if (msg.request != null) {
                                ProtocolHost.OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        IdsApplicationRoute.FIND_MY_LOCAL_SERVICE,
                                        messageUuid,
                                        FindMyLocalDeviceCodec.TYPE_PLAY_SOUND);
                            }
                            return new OperationalAppEnvelope(
                                    IdsApplicationRoute.FIND_MY_LOCAL_SERVICE,
                                    false,
                                    msg.protobufType,
                                    true,
                                    messageUuid,
                                    preparedPing);
                        }
                        if (msg.accountSync != null) {
                            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                    msg.accountSync.requestId(),
                                    msg.accountSync.epoch(),
                                    BridgeCommandCodec.Stage.REJECTED));
                        }
                        if (msg.request != null) {
                            ProtocolHost.OPERATIONAL_REQUESTS.failed(msg.request);
                        }
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] Operational command topic="
                                + msg.topic + " pbType=" + msg.protobufType + " is not supported on legacy IDSBTLink; ignored.");
                    } catch (Exception err) {
                        if (msg.health != null) {
                            ProtocolHost.publishHealthSendStatus(msg.health, BridgeCommandCodec.Stage.FAILED);
                        }
                        if (msg.accountSync != null) {
                            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                    msg.accountSync.requestId(),
                                    msg.accountSync.epoch(),
                                    BridgeCommandCodec.Stage.REJECTED));
                        }
                        if (msg.request != null) {
                            ProtocolHost.OPERATIONAL_REQUESTS.failed(msg.request);
                        }
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] Operational TX error for "
                                + msg.topic + ": " + err.getMessage());
                    } finally {
                        HalTransportSession.wipe(preparedUpdate);
                        HalTransportSession.wipe(preparedPing);
                        msg.destroy();
                    }
                }
                return null;
            }

            @Override
            public void deliverOperationalInboundMessage(
                    String topic,
                    boolean isDataMessage,
                    int protobufType,
                    String peerResponseIdentifier,
                    byte[] payload) {
                deliverOperationalInboundMessage(
                        topic, isDataMessage, protobufType, peerResponseIdentifier != null,
                        peerResponseIdentifier, null, 1, 0, payload);
            }

            @Override
            public void deliverOperationalInboundMessage(
                    String topic,
                    boolean isDataMessage,
                    int protobufType,
                    boolean response,
                    String peerResponseIdentifier,
                    String messageUuid,
                    int streamId,
                    int flags,
                    byte[] payload) {
                deliverOperationalInboundMessage(
                        topic, isDataMessage, protobufType, response, peerResponseIdentifier,
                        messageUuid, streamId, flags, null, -1, -1, payload);
            }

            @Override
            public void deliverOperationalInboundMessage(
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
                if (!legacyOperationalReady || topic == null || payload == null) {
                    return;
                }
                if (!isDataMessage && IdsUtunSession.NSURL_SESSION_PROXY_TOPIC.equals(topic)) {
                    ProtocolHost.log(String.format(
                            Locale.US,
                            "[EXPERIMENTAL LEGACY] NSURLSESSIONPROXY RX: pbType=%d resp=%s lane=%s prio=%d protClass=%d corr=%s peerResp=%s bytes=%d; payload logged=false.",
                            protobufType,
                            response,
                            laneName != null ? laneName : "unknown",
                            priority,
                            otrProtectionClass,
                            corrPrefix(messageUuid),
                            corrPrefix(peerResponseIdentifier),
                            payload.length));
                    NsurlSessionProxySession proxy = legacyNsurlSessionProxy;
                    if (proxy != null) {
                        proxy.onInboundMessage(
                                protobufType,
                                response,
                                peerResponseIdentifier,
                                messageUuid,
                                laneName,
                                priority,
                                otrProtectionClass,
                                payload);
                    }
                    return;
                }
                SoftwareUpdateSession su = legacySoftwareUpdate;
                if (isDataMessage && SoftwareUpdateCodec.TOPIC.equals(topic) && su != null) {
                    try {
                        ProtocolHost.log("SOFTWARE UPDATE MESSAGE RX: isReply="
                                + (peerResponseIdentifier != null)
                                + SoftwareUpdateCodec.describe(payload)
                                + "; other values logged=false.");
                        if (su.receive(
                                payload, peerResponseIdentifier, System.currentTimeMillis())) {
                            if (su.errorCode() != null) {
                                ProtocolHost.log("SOFTWARE UPDATE ERROR: domain="
                                        + su.errorDomain()
                                        + " code=" + su.errorCode()
                                        + (su.errorDiagnostic() != null
                                                ? " diagnostic=" + su.errorDiagnostic()
                                                : "")
                                        + "; native payload logged=false.");
                            }
                            publishLegacySoftwareUpdateIfActive(su);
                            maybeFetchLegacySoftwareUpdateTerms(su);
                        }
                    } catch (IllegalArgumentException invalid) {
                        ProtocolHost.log("SOFTWARE UPDATE observation rejected: reason="
                                + invalid.getMessage() + "; native payload logged=false.");
                    }
                    return;
                }
                if (isDataMessage && topic.startsWith("com.apple.private.alloy.health.sync")) {
                    byte[] healthFrame = null;
                    try {
                        UUID pairUuid = UUID.fromString(session.operationalPairingId);
                        UUID msgId = parseUuidOrRandom(messageUuid);
                        UUID respId = parseUuidOrNull(peerResponseIdentifier);
                        int safeStream = streamId >= 1 && streamId <= 65535 ? streamId : 1;
                        try (var healthEvent = new HealthDataEventCodec.Event(
                                pairUuid,
                                legacyOperationalEpoch,
                                msgId,
                                respId,
                                safeStream,
                                flags & 0xFF,
                                legacyPeerClassAKey,
                                payload)) {
                            healthFrame = HealthDataEventCodec.encode(healthEvent);
                            System.out.println(HealthDataEventCodec.PREFIX
                                    + BridgeBase64.encodeToString(healthFrame, BridgeBase64.NO_WRAP));
                            System.out.flush();
                            ProtocolHost.log(String.format(
                                    Locale.US,
                                    "HEALTH DATA RX (legacy S2): topic=%s isReply=%s bytes=%d hasPeerA=%s; ciphertext/values logged=false.",
                                    topic,
                                    respId != null,
                                    payload.length,
                                    legacyPeerClassAKey != null));
                        }
                    } catch (IllegalArgumentException nonEncryptedOrMalformed) {
                        ProtocolHost.log(String.format(
                                Locale.US,
                                "HEALTH DATA RX (legacy S2) skipped (%s): topic=%s isReply=%s bytes=%d bplist=%s; payload logged=false.",
                                nonEncryptedOrMalformed.getMessage(),
                                topic,
                                peerResponseIdentifier != null,
                                payload.length,
                                payload.length >= 8 && payload[0] == 'b' && payload[1] == 'p' && payload[2] == 'l'));
                    } finally {
                        HalTransportSession.wipe(healthFrame);
                    }
                    return;
                }
                if (!isDataMessage && NanoSystemSettingsDiagnostics.TOPIC.equals(topic)) {
                    ProtocolHost.OPERATIONAL_REQUESTS.appResponse(
                            topic,
                            peerResponseIdentifier,
                            protobufType,
                            response,
                            BridgeClock.elapsedRealtime());
                    byte[] appFrame = null;
                    try (var appEvent = new BridgeApplicationEventCodec.Event(
                            topic, protobufType, response, payload)) {
                        appFrame = BridgeApplicationEventCodec.encode(appEvent);
                        System.out.println(BridgeApplicationEventCodec.PREFIX
                                + BridgeBase64.encodeToString(appFrame, BridgeBase64.NO_WRAP));
                        System.out.flush();
                    } catch (IllegalArgumentException ignored) {
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] NSS application event rejected; payload logged=false.");
                    } finally {
                        HalTransportSession.wipe(appFrame);
                    }
                    return;
                }
                if (!isDataMessage && PairedSyncCodec.isService(topic)
                        && protobufType == 0 && !response) {
                    byte[] appFrame = null;
                    try (var appEvent = new BridgeApplicationEventCodec.Event(
                            topic, protobufType, false, payload)) {
                        appFrame = BridgeApplicationEventCodec.encode(appEvent);
                        System.out.println(BridgeApplicationEventCodec.PREFIX
                                + BridgeBase64.encodeToString(appFrame, BridgeBase64.NO_WRAP));
                        System.out.flush();
                    } catch (IllegalArgumentException ignored) {
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] Watch settings event rejected; payload logged=false.");
                    } finally {
                        HalTransportSession.wipe(appFrame);
                    }
                    return;
                }
                if (!isDataMessage && IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(topic)) {
                    ProtocolHost.OPERATIONAL_REQUESTS.appResponse(
                            topic,
                            peerResponseIdentifier,
                            protobufType,
                            true,
                            BridgeClock.elapsedRealtime());
                }
            }

            @Override
            public void deliverOperationalTransportAck(String topic, String messageUuid, boolean expired) {
                if (!legacyOperationalReady || topic == null || messageUuid == null) {
                    return;
                }
                if (IdsUtunSession.NSURL_SESSION_PROXY_TOPIC.equals(topic)) {
                    NsurlSessionProxySession proxy = legacyNsurlSessionProxy;
                    if (proxy != null) {
                        proxy.onTransportAck(messageUuid, expired);
                    }
                }
            }

            @Override
            public void deliverOperationalAppAck(String topic, String peerResponseIdentifier) {
                if (!legacyOperationalReady || topic == null || peerResponseIdentifier == null) {
                    return;
                }
                String normalized = peerResponseIdentifier.toUpperCase(Locale.ROOT);
                ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                        topic, normalized, BridgeClock.elapsedRealtime());
                if (SoftwareUpdateCodec.TOPIC.equals(topic)) {
                    String corr = normalized.length() >= 8 ? normalized.substring(0, 8) : normalized;
                    ProtocolHost.log("SOFTWARE UPDATE APP ACK RX (legacy S2): corr=" + corr + ".");
                    return;
                }
                if (NanoSystemSettingsDiagnostics.TOPIC.equals(topic)) {
                    String corr = normalized.length() >= 8 ? normalized.substring(0, 8) : normalized;
                    ProtocolHost.log("NSS APP ACK RX (legacy S2): corr=" + corr + ".");
                    return;
                }
                if (PairedSyncCodec.isService(topic)) {
                    String corr = normalized.length() >= 8 ? normalized.substring(0, 8) : normalized;
                    ProtocolHost.log("WATCH SETTINGS APP ACK RX (legacy S2): corr=" + corr + ".");
                    return;
                }
                if (topic.startsWith("com.apple.private.alloy.health.sync")) {
                    HealthOutboundIpcCodec.Header header = pendingLegacyHealthHeaders.remove(normalized);
                    if (header != null) {
                        ProtocolHost.publishHealthSendStatus(header, BridgeCommandCodec.Stage.APP_ACK_RECEIVED);
                        ProtocolHost.log("HEALTH SEND APP ACK RX (legacy S2): acknowledged by Watch.");
                    }
                }
            }

            private UUID parseUuidOrRandom(String text) {
                UUID parsed = parseUuidOrNull(text);
                return parsed != null ? parsed : UUID.randomUUID();
            }

            private UUID parseUuidOrNull(String text) {
                if (text == null || text.isBlank()) {
                    return null;
                }
                try {
                    return UUID.fromString(text.trim());
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }

            private void publishLegacySoftwareUpdateIfActive(SoftwareUpdateSession expected) {
                if (expected == null) {
                    return;
                }
                synchronized (legacySoftwareUpdatePublishLock) {
                    if (expected != legacySoftwareUpdate) {
                        return;
                    }
                    String json = expected.jsonIfOpen();
                    if (json != null) {
                        System.out.println(SoftwareUpdateSession.PREFIX + json);
                        System.out.flush();
                    }
                }
            }

            private void maybeFetchLegacySoftwareUpdateTerms(SoftwareUpdateSession su) {
                if (su == null || su != legacySoftwareUpdate || su.isClosed()) {
                    return;
                }
                SoftwareUpdateSession.TermsFetchRequest req = su.pendingTermsFetch();
                if (req == null) {
                    return;
                }
                String key = req.build() + ":" + req.documentationId();
                long nowMs = BridgeClock.elapsedRealtime();
                synchronized (lastTermsFetchAttemptMs) {
                    Long prev = lastTermsFetchAttemptMs.get(key);
                    if (prev != null && nowMs >= prev && nowMs - prev < TERMS_FETCH_RETRY_COOLDOWN_MS) {
                        return;
                    }
                    if (lastTermsFetchAttemptMs.size() >= 32) {
                        lastTermsFetchAttemptMs.clear();
                    }
                    lastTermsFetchAttemptMs.put(key, nowMs);
                }
                if (!inFlightTermsFetches.add(key)) {
                    return;
                }
                Thread worker = new Thread(() -> {
                    try {
                        WatchSoftwareUpdateDocumentationFetcher fetcher =
                                new WatchSoftwareUpdateDocumentationFetcher();
                        String terms = fetcher.fetchLicenseTerms(
                                req.documentationId(), Locale.getDefault());
                        if (su.attachFetchedTerms(req.build(), req.documentationId(), terms)) {
                            ProtocolHost.log("SOFTWARE UPDATE TERMS FETCHED: build=" + req.build()
                                    + " docId=" + req.documentationId()
                                    + " chars=" + terms.length()
                                    + "; text logged=false.");
                            publishLegacySoftwareUpdateIfActive(su);
                        }
                    } catch (IOException | RuntimeException failure) {
                        ProtocolHost.log("SOFTWARE UPDATE TERMS FETCH FAILED: build=" + req.build()
                                + " docId=" + req.documentationId()
                                + " reason=" + failure.getClass().getSimpleName()
                                + "; text logged=false.");
                    } finally {
                        inFlightTermsFetches.remove(key);
                    }
                }, "watch-ota-terms-fetch");
                worker.setDaemon(true);
                try {
                    worker.start();
                } catch (Throwable failedStart) {
                    inFlightTermsFetches.remove(key);
                    throw failedStart;
                }
            }
        };
    }

    static String corrPrefix(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < uuid.length() && sb.length() < 8; i++) {
            char ch = uuid.charAt(i);
            if (ch >= 'a' && ch <= 'z') {
                ch = (char) (ch - ('a' - 'A'));
            }
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z') || ch == '-') {
                sb.append(ch);
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    static StrategyRegistry createSessionRegistry() {
        return new StrategyRegistry(List.of(
                new NetworkRelayStrategy(
                        ctx -> {
                            throw new UnsupportedOperationException(
                                    "Strategy 4 fresh pairing executes directly in HalTransportSession");
                        },
                        (ctx, restored) -> {
                            throw new UnsupportedOperationException(
                                    "Strategy 4 reconnect executes directly in PairedWatchReconnectFlow");
                        }),
                new DirectIpsecLegacyStrategy(),
                new SequentialLegacyStrategy(),
                new SimultaneousLegacyStrategy()));
    }

    static StrategySessionContext createContext(
            HalTransportSession session,
            PairingStrategyId strategyId,
            L2capChannelMux mux,
            byte[] legacyOpticalOobKey,
            String productType,
            String watchOsVersion,
            long idsObserveTimeoutMs) {
        return createContext(
                session,
                strategyId,
                mux,
                legacyOpticalOobKey,
                productType,
                watchOsVersion,
                null,
                idsObserveTimeoutMs);
    }

    static StrategySessionContext createContext(
            HalTransportSession session,
            PairingStrategyId strategyId,
            L2capChannelMux mux,
            byte[] legacyOpticalOobKey,
            String productType,
            String watchOsVersion,
            String fallbackLocalIdsDeviceUuid,
            long idsObserveTimeoutMs) {
        SessionConfig config = new SessionConfig(
                ProtocolHost.effectiveStrategyPolicy(),
                session.commitIsPairedAuthorized,
                ProtocolHost.COMPANION_DISCOVERY.get(),
                session.operationalPairingId);
        if (session.localIdsPublicBundle == null) {
            byte[] queuedBundle = session.localIdsPublicRecords.poll();
            if (queuedBundle == null) {
                try {
                    queuedBundle = session.localIdsPublicRecords.poll(
                            session.localIdsPublicPollMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            if (queuedBundle != null && queuedBundle.length > 0) {
                session.localIdsPublicBundle = queuedBundle;
            }
        }
        String localIdsDeviceUuid =
                (fallbackLocalIdsDeviceUuid != null && !fallbackLocalIdsDeviceUuid.isBlank())
                        ? fallbackLocalIdsDeviceUuid
                        : UUID.randomUUID().toString();
        if (session.localIdsPublicBundle != null) {
            try {
                localIdsDeviceUuid = IdsMessageProtectionIdentity.publicBundleIdentifier(session.localIdsPublicBundle);
            } catch (RuntimeException ignored) {
                // Keep fallback restored UUID or freshly generated UUID if bundle lacks an installation identifier.
            }
        }
        return new StrategySessionContext(
                strategyId,
                mux.transport(),
                mux,
                persistencePort(session),
                uiPromptPort(session),
                config,
                new SecureRandom(),
                legacyOpticalOobKey,
                session.localIdsPublicBundle,
                ProtocolHost.controlChannelCrypto(),
                productType,
                watchOsVersion,
                localIdsDeviceUuid,
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                ProtocolHost.LEGACY_GATT_TIMEOUT_MS,
                ProtocolHost.SMP_RESPONSE_TIMEOUT_MS,
                ProtocolHost.PIN_INPUT_TIMEOUT_MS,
                ProtocolHost.BT_CL_TIMEOUT_MS,
                idsObserveTimeoutMs)
                .withTimings(
                        session.gattDefaultSettleMs,
                        session.gattS2PasscodeSettleMs,
                        session.preEncryptSettleMs,
                        session.terminusPostPreludeWindowMs);
    }
}
