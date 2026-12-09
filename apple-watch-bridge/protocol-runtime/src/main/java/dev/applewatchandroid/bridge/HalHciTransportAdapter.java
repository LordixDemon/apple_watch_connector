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
import java.util.List;
import java.util.Locale;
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
            private boolean legacyOperationalReady;
            private UUID legacyOperationalEpoch;
            private SoftwareUpdateSession legacySoftwareUpdate;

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
                try {
                    if (legacySoftwareUpdate != null) {
                        legacySoftwareUpdate.close();
                    }
                    legacySoftwareUpdate = new SoftwareUpdateSession(
                            UUID.fromString(session.operationalPairingId),
                            epoch,
                            peerProductVersion,
                            peerBuildVersion,
                            BridgePaths.files());
                    publishLegacySoftwareUpdate();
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
                return true;
            }

            @Override
            public void publishOperationalIdsDown() {
                if (!legacyOperationalReady) {
                    return;
                }
                legacyOperationalReady = false;
                legacyOperationalEpoch = null;
                if (legacySoftwareUpdate != null) {
                    legacySoftwareUpdate.close();
                    legacySoftwareUpdate = null;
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
                ProtocolHost.OutboundAppMessage msg;
                while ((msg = session.outboundAppMessages.poll()) != null) {
                    byte[] preparedUpdate = null;
                    byte[] preparedPing = null;
                    try {
                        if (msg.request != null
                                && !ProtocolHost.OPERATIONAL_REQUESTS.canSend(
                                        msg.request, BridgeClock.elapsedRealtime())) {
                            continue;
                        }
                        if (SoftwareUpdateCodec.TOPIC.equals(msg.topic)) {
                            if (legacySoftwareUpdate == null || session.operationalPairingId == null) {
                                throw new IllegalStateException("No authenticated update session");
                            }
                            if (msg.request != null
                                    && legacyOperationalEpoch != null
                                    && !msg.request.epoch().equals(legacyOperationalEpoch)) {
                                throw new IllegalArgumentException("Update session changed");
                            }
                            String updateCommand = new String(msg.payload, StandardCharsets.US_ASCII);
                            preparedUpdate = legacySoftwareUpdate.prepare(
                                    updateCommand, System.currentTimeMillis());
                            String messageUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                            legacySoftwareUpdate.queued(messageUuid, preparedUpdate);
                            publishLegacySoftwareUpdate();
                            if (msg.request != null) {
                                ProtocolHost.OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request, SoftwareUpdateCodec.TOPIC, messageUuid, -1);
                            }
                            return new OperationalAppEnvelope(
                                    SoftwareUpdateCodec.TOPIC,
                                    true,
                                    0,
                                    true,
                                    messageUuid,
                                    preparedUpdate);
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
                        if (msg.request != null) {
                            ProtocolHost.OPERATIONAL_REQUESTS.failed(msg.request);
                        }
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] Operational command topic="
                                + msg.topic + " is not supported on legacy IDSBTLink; ignored.");
                    } catch (Exception err) {
                        if (msg.request != null) {
                            ProtocolHost.OPERATIONAL_REQUESTS.failed(msg.request);
                        }
                        ProtocolHost.log("[EXPERIMENTAL LEGACY] Operational TX error for "
                                + msg.topic + ": " + err.getMessage());
                    } finally {
                        HalTransportSession.wipe(preparedUpdate);
                        HalTransportSession.wipe(preparedPing);
                        HalTransportSession.wipe(msg.payload);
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
                if (!legacyOperationalReady || topic == null || payload == null) {
                    return;
                }
                if (isDataMessage && SoftwareUpdateCodec.TOPIC.equals(topic) && legacySoftwareUpdate != null) {
                    try {
                        ProtocolHost.log("SOFTWARE UPDATE MESSAGE RX: isReply="
                                + (peerResponseIdentifier != null)
                                + SoftwareUpdateCodec.describe(payload)
                                + "; other values logged=false.");
                        if (legacySoftwareUpdate.receive(
                                payload, peerResponseIdentifier, System.currentTimeMillis())) {
                            if (legacySoftwareUpdate.errorCode() != null) {
                                ProtocolHost.log("SOFTWARE UPDATE ERROR: domain="
                                        + legacySoftwareUpdate.errorDomain()
                                        + " code=" + legacySoftwareUpdate.errorCode()
                                        + (legacySoftwareUpdate.errorDiagnostic() != null
                                                ? " diagnostic=" + legacySoftwareUpdate.errorDiagnostic()
                                                : "")
                                        + "; native payload logged=false.");
                            }
                            publishLegacySoftwareUpdate();
                        }
                    } catch (IllegalArgumentException invalid) {
                        ProtocolHost.log("SOFTWARE UPDATE observation rejected: reason="
                                + invalid.getMessage() + "; native payload logged=false.");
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

            private void publishLegacySoftwareUpdate() {
                if (legacySoftwareUpdate != null) {
                    System.out.println(SoftwareUpdateSession.PREFIX + legacySoftwareUpdate.json());
                    System.out.flush();
                }
            }
        };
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
                    queuedBundle = session.localIdsPublicRecords.poll(50, TimeUnit.MILLISECONDS);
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
                idsObserveTimeoutMs);
    }
}
