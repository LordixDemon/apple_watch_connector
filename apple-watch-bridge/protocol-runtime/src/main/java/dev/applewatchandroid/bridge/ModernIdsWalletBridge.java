package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Phase A5 {@code com.apple.private.alloy.passbook.general} ({@code NPKPassSyncService}) and
 * {@code com.apple.private.alloy.passbook.provisioning} (Type {@code 109} passcode readiness)
 * sub-bridge inside {@link ModernIdsAppServiceBridge}.
 *
 * <p>Catches lane-unavailable {@link RuntimeException} (e.g. legacy S3 or unjoined
 * {@code Default-C}) without ever tearing down the active IDS session, passively observes
 * {@link NativePairedUnlockStatus} Type {@code 4} without swallowing it, and never logs pass PII
 * or raw {@code .pkpass} bytes. Strictly Android API 33 compatible.</p>
 */
final class ModernIdsWalletBridge {
    static final String WALLET_STAGING_DIR_NAME = "wallet-pass-staging";

    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    private WatchWalletSyncSession walletSession;
    private UUID walletSessionPair;
    private UUID walletSessionEpoch;

    private long readinessRevision;
    private boolean passcodeKnown;
    private Boolean hasPasscodeSet;
    private Boolean isPasscodeLocked;
    private Boolean unlockWithPhoneEnabled;
    private String passcodeSource = WatchWalletSyncCodec.PASSCODE_SOURCE_NONE;
    private boolean autoReadinessQueried;
    private boolean lastPublishedProxyAck;
    private boolean lastPublishedRelayEnabled;
    private boolean lastPublishedRelayLegacyS3;

    ModernIdsWalletBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void handleWalletCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (msg == null || msg.request == null) {
            return;
        }
        if (!isOperationalActive() || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            OPERATIONAL_REQUESTS.failed(msg.request);
            log("WATCH WALLET command rejected outside active transport; values logged=false.");
            return;
        }
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        String command = msg.request.command();
        if (WatchWalletSyncCodec.COMMAND_READINESS_REFRESH.equals(command)) {
            handleReadinessRefresh(msg.request, pair, epoch, remoteCid);
            return;
        }
        WatchWalletSyncSession ws = ensureWalletSession(pair, epoch);
        long monoNow = BridgeClock.elapsedRealtime();
        long wallNow = System.currentTimeMillis();
        if (WatchWalletSyncCodec.COMMAND_SYNC.equals(command)) {
            try (WatchWalletSyncSession.StepOutput step = ws.startSync(msg.request.id(), monoNow, wallNow)) {
                applyWalletStep(ws, msg.request, step, remoteCid);
            }
            return;
        }
        if (command.startsWith(WatchWalletSyncCodec.COMMAND_ADD_PREFIX)) {
            handleAddPassCommand(ws, msg.request, command, remoteCid, monoNow, wallNow);
            return;
        }
        if (command.startsWith(WatchWalletSyncCodec.COMMAND_REMOVE_PREFIX)) {
            String uniqueId = WatchWalletSyncCodec.parseRemoveCommand(command);
            try (WatchWalletSyncSession.StepOutput step =
                         ws.startRemovePass(msg.request.id(), uniqueId, monoNow, wallNow)) {
                applyWalletStep(ws, msg.request, step, remoteCid);
            }
            return;
        }
        OPERATIONAL_REQUESTS.failed(msg.request);
    }

    void onOperationalReady(int remoteCid) {
        if (autoReadinessQueried || remoteCid <= 0 || !isOperationalActive()) {
            return;
        }
        autoReadinessQueried = true;
        try {
            UUID pair = UUID.fromString(session.operationalPairingId);
            UUID epoch = runner.clockFaceObservationEpoch;
            handleReadinessRefresh(null, pair, epoch, remoteCid);
        } catch (Exception ignored) {
            log("WATCH READINESS initial query deferred; IDS session retained.");
        }
    }

    void handlePassbookGeneralEvent(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        if (event == null
                || event.type != IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                || !isOperationalActive()) {
            return;
        }
        byte[] payload = event.payload();
        try {
            UUID pair = UUID.fromString(session.operationalPairingId);
            UUID epoch = runner.clockFaceObservationEpoch;
            WatchWalletSyncSession ws = ensureWalletSession(pair, epoch);
            try (WatchWalletSyncSession.StepOutput step = ws.onInboundProtobuf(
                    event.protobufType, payload, BridgeClock.elapsedRealtime(), System.currentTimeMillis())) {
                applyWalletStep(ws, null, step, remoteCid);
            }
            log("WATCH WALLET RX: type=" + event.protobufType
                    + " bytes=" + payload.length + "; pass contents logged=false.");
        } catch (Exception invalid) {
            log("WATCH WALLET RX ignored: type=" + event.protobufType
                    + " reason=" + invalid.getClass().getSimpleName()
                    + "; pass contents logged=false.");
        } finally {
            HalTransportSession.wipe(payload);
        }
    }

    void handlePassbookProvisioningEvent(IdsModernSessionCoordinator.SessionEvent event) {
        if (event == null
                || event.type != IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                || !event.response
                || event.protobufType != WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE
                || !isOperationalActive()) {
            return;
        }
        byte[] payload = event.payload();
        try {
            WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse decoded =
                    WatchWalletSyncCodec.decodeRemotePasscodeStateResponse(payload);
            if (!decoded.hasErrorData()) {
                passcodeKnown = true;
                hasPasscodeSet = Boolean.valueOf(decoded.hasPasscodeSet());
                isPasscodeLocked = Boolean.valueOf(decoded.isPasscodeLocked());
                passcodeSource = WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING;
                publishReadinessSnapshot();
            }
            log("WATCH READINESS PASSCODE RX: hasPasscodeSet=" + decoded.hasPasscodeSet()
                    + " isLocked=" + decoded.isPasscodeLocked()
                    + " hasError=" + decoded.hasErrorData() + "; errorData logged=false.");
        } catch (IllegalArgumentException malformed) {
            log("WATCH READINESS PASSCODE RX rejected: malformed protobuf; values logged=false.");
        } finally {
            HalTransportSession.wipe(payload);
        }
    }

    /**
     * Passively observes {@link NativePairedUnlockStatus} Type {@code 4} without swallowing or
     * short-circuiting so Android {@code WatchUnlockStatusRead} keeps receiving every event.
     */
    void observePairedUnlockStatusEvent(IdsModernSessionCoordinator.SessionEvent event) {
        if (event == null
                || event.type != IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                || !event.response
                || !NativePairedUnlockStatus.TOPIC.equals(event.topic)
                || event.protobufType != NativePairedUnlockStatus.RESPONSE
                || !isOperationalActive()) {
            return;
        }
        byte[] payload = event.payload();
        try {
            NativePairedUnlockStatus.State state = NativePairedUnlockStatus.response(payload);
            unlockWithPhoneEnabled = Boolean.valueOf(state.unlockWithPhoneEnabled());
            if (!passcodeKnown || WatchWalletSyncCodec.PASSCODE_SOURCE_CONTINUITY_AUTH.equals(passcodeSource)) {
                passcodeKnown = true;
                hasPasscodeSet = Boolean.valueOf(state.passcodeEnabled());
                passcodeSource = WatchWalletSyncCodec.PASSCODE_SOURCE_CONTINUITY_AUTH;
            }
            publishReadinessSnapshot();
        } catch (IllegalArgumentException ignored) {
            // Passive observer must never disrupt unlock status forwarding.
        } finally {
            HalTransportSession.wipe(payload);
        }
    }

    void tick(int remoteCid) {
        if (!isOperationalActive()) {
            return;
        }
        if (walletSession != null) {
            try (WatchWalletSyncSession.StepOutput step =
                         walletSession.tick(BridgeClock.elapsedRealtime(), System.currentTimeMillis())) {
                if (!step.outboundMessages().isEmpty()
                        || !step.completedRequests().isEmpty()
                        || step.snapshotChanged()) {
                    applyWalletStep(walletSession, null, step, remoteCid);
                }
            } catch (Exception ignored) {
                log("WATCH WALLET tick warning; IDS session retained.");
            }
        }
        WatchInternetRelaySession.TelemetrySnapshot relay = runner.activeIdsBridge.internetRelayTelemetry();
        if (relay.proxyAnnouncementAcknowledged() != lastPublishedProxyAck
                || relay.enabled() != lastPublishedRelayEnabled
                || relay.legacyS3() != lastPublishedRelayLegacyS3) {
            publishReadinessSnapshot();
        }
    }

    boolean hasActiveTransfer() {
        return walletSession != null && walletSession.hasActiveTransfer();
    }

    void reset() {
        if (walletSession != null) {
            walletSession.close();
            walletSession = null;
        }
        walletSessionPair = null;
        walletSessionEpoch = null;
        readinessRevision = 0L;
        passcodeKnown = false;
        hasPasscodeSet = null;
        isPasscodeLocked = null;
        unlockWithPhoneEnabled = null;
        passcodeSource = WatchWalletSyncCodec.PASSCODE_SOURCE_NONE;
        autoReadinessQueried = false;
        lastPublishedProxyAck = false;
        lastPublishedRelayEnabled = false;
        lastPublishedRelayLegacyS3 = false;
    }

    // -------------------------------------------------------------------------
    // Internal Implementation
    // -------------------------------------------------------------------------

    private void handleAddPassCommand(
            WatchWalletSyncSession ws,
            BridgeCommandCodec.Request request,
            String command,
            int remoteCid,
            long monoNow,
            long wallNow) throws Exception {
        WatchWalletSyncCodec.StagedPassCommand parsed = WatchWalletSyncCodec.parseAddCommand(command);
        Path stagingDir = BridgePaths.files().resolve(WALLET_STAGING_DIR_NAME);
        Path stagedFile = null;
        WatchWalletPassPackage.WireSyncInput input = null;
        boolean handedOff = false;
        try {
            stagedFile = DurableFileIo.resolveSafeStagedFile(
                    stagingDir,
                    parsed.tokenUuid() + ".pkpass",
                    1L,
                    WatchWalletPassPackage.MAX_PKPASS_BYTES,
                    "Staged wallet pass");
            input = WatchWalletPassPackage.inspectFile(stagedFile, parsed.sha256Hex());
        } catch (WatchWalletPassPackage.ValidationException invalid) {
            OPERATIONAL_REQUESTS.failed(request);
            if (ws.recordExternalFailure(invalid.errorCode, wallNow)) {
                publishWalletSnapshot(ws);
            }
            log("WATCH WALLET ADD rejected: code=" + invalid.errorCode + "; pass contents logged=false.");
            return;
        } catch (IOException | RuntimeException stagingUnavailable) {
            OPERATIONAL_REQUESTS.failed(request);
            if (ws.recordExternalFailure("STAGING_UNAVAILABLE", wallNow)) {
                publishWalletSnapshot(ws);
            }
            log("WATCH WALLET ADD unavailable: staged .pkpass could not be read; pass contents logged=false.");
            return;
        } finally {
            if (stagedFile != null) {
                DurableFileIo.deleteRegularFileWindowsSafe(stagedFile);
            }
        }
        try (WatchWalletSyncSession.StepOutput step =
                     ws.startAddPass(request.id(), input, monoNow, wallNow)) {
            handedOff = true;
            applyWalletStep(ws, request, step, remoteCid);
        } finally {
            if (!handedOff && input != null) {
                input.close();
            }
        }
    }

    private void handleReadinessRefresh(
            BridgeCommandCodec.Request request,
            UUID pair,
            UUID epoch,
            int remoteCid) throws Exception {
        publishReadinessSnapshot();
        NormalLinkIdsSessionBridge.Output sent = null;
        try {
            sent = runner.activeIdsBridge.sendApplicationProtobuf(
                    IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE,
                    WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE,
                    new byte[0]);
        } catch (RuntimeException laneUnavailable) {
            if (request != null) {
                OPERATIONAL_REQUESTS.failed(request);
            }
            log("WATCH READINESS TX UNAVAILABLE: passbook.provisioning lane unavailable ("
                    + laneUnavailable.getClass().getSimpleName() + "); IDS session retained.");
        }
        if (sent != null) {
            String sentUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                    sent,
                    IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE,
                    WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE);
            if (request != null) {
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE,
                        sentUuid,
                        WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE);
            }
            runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WATCH READINESS PASSCODE TX");
            runner.flushPendingIdsFrames(remoteCid);
            log("WATCH READINESS TX: passbook.provisioning type=109 empty; values logged=false.");
        }
        // Fallback continuity.auth T=3 ONLY when passcode is still unknown AND unlock channel is encrypted.
        if (!passcodeKnown && session.watchUnlock.encrypted()) {
            byte[] unlockReq = NativePairedUnlockStatus.request();
            try {
                NormalLinkIdsSessionBridge.Output unlockOut = runner.activeIdsBridge.sendApplicationProtobuf(
                        NativePairedUnlockStatus.TOPIC,
                        NativePairedUnlockStatus.REQUEST,
                        unlockReq);
                runner.outputProcessor.processModernIdsOutput(
                        unlockOut, remoteCid, "WATCH READINESS UNLOCK FALLBACK TX");
                runner.flushPendingIdsFrames(remoteCid);
                log("WATCH READINESS TX: continuity.auth T=3 fallback queued.");
            } catch (Exception unavailable) {
                log("WATCH READINESS continuity.auth T=3 fallback unavailable; IDS session retained.");
            } finally {
                HalTransportSession.wipe(unlockReq);
            }
        }
    }

    private void applyWalletStep(
            WatchWalletSyncSession ws,
            BridgeCommandCodec.Request activeRequest,
            WatchWalletSyncSession.StepOutput step,
            int remoteCid) throws Exception {
        boolean queuedActive = false;
        for (WatchWalletSyncSession.OutboundMessage outMsg : step.outboundMessages()) {
            byte[] payload = outMsg.payload();
            try {
                NormalLinkIdsSessionBridge.Output sent;
                try {
                    sent = runner.activeIdsBridge.sendApplicationProtobuf(
                            IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                            outMsg.protobufType,
                            payload);
                } catch (RuntimeException laneUnavailable) {
                    long monoNow = BridgeClock.elapsedRealtime();
                    long wallNow = System.currentTimeMillis();
                    try (WatchWalletSyncSession.StepOutput failStep =
                                 ws.onSendFailed("WALLET_LANE_UNAVAILABLE", wallNow)) {
                        if (activeRequest != null && !queuedActive) {
                            OPERATIONAL_REQUESTS.failed(activeRequest);
                        } else {
                            completeTrackedRequests(failStep.completedRequests(), monoNow);
                        }
                        if (failStep.snapshotChanged()) {
                            publishWalletSnapshot(ws);
                        }
                    }
                    log("WATCH WALLET TX UNAVAILABLE: passbook.general lane unavailable ("
                            + laneUnavailable.getClass().getSimpleName()
                            + "); IDS session retained; pass contents logged=false.");
                    return;
                }
                String sentUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                        sent,
                        IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                        outMsg.protobufType);
                if (activeRequest != null && !queuedActive) {
                    OPERATIONAL_REQUESTS.idsQueued(
                            activeRequest,
                            IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                            sentUuid,
                            -1);
                    queuedActive = true;
                }
                runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WATCH WALLET TX");
                runner.flushPendingIdsFrames(remoteCid);
            } finally {
                HalTransportSession.wipe(payload);
            }
        }

        long monoNow = BridgeClock.elapsedRealtime();
        for (WatchWalletSyncSession.CompletedRequest completed : step.completedRequests()) {
            if (activeRequest != null && !queuedActive && activeRequest.id().equals(completed.requestId())) {
                OPERATIONAL_REQUESTS.failed(activeRequest);
            } else {
                OPERATIONAL_REQUESTS.completeWalletRequest(
                        completed.requestId(),
                        runner.clockFaceObservationEpoch,
                        completed.success(),
                        monoNow);
            }
        }
        if (step.snapshotChanged()) {
            publishWalletSnapshot(ws);
        }
    }

    private void completeTrackedRequests(
            List<WatchWalletSyncSession.CompletedRequest> completedRequests,
            long monoNow) {
        if (runner.clockFaceObservationEpoch == null) {
            return;
        }
        for (WatchWalletSyncSession.CompletedRequest completed : completedRequests) {
            OPERATIONAL_REQUESTS.completeWalletRequest(
                    completed.requestId(),
                    runner.clockFaceObservationEpoch,
                    completed.success(),
                    monoNow);
        }
    }

    private WatchWalletSyncSession ensureWalletSession(UUID pair, UUID epoch) {
        if (walletSession == null || !pair.equals(walletSessionPair) || !epoch.equals(walletSessionEpoch)) {
            if (walletSession != null) {
                walletSession.close();
            }
            walletSession = new WatchWalletSyncSession(pair, epoch);
            walletSessionPair = pair;
            walletSessionEpoch = epoch;
        }
        return walletSession;
    }

    private void publishWalletSnapshot(WatchWalletSyncSession ws) {
        if (ws == null || !isOperationalActive()) {
            return;
        }
        byte[] utf8 = WatchWalletSyncCodec.encodeWalletUtf8(ws.snapshot());
        try {
            System.out.println(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX
                    + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    private void publishReadinessSnapshot() {
        if (!isOperationalActive()) {
            return;
        }
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchInternetRelaySession.TelemetrySnapshot relay = runner.activeIdsBridge.internetRelayTelemetry();
        readinessRevision++;
        lastPublishedProxyAck = relay.proxyAnnouncementAcknowledged();
        lastPublishedRelayEnabled = relay.enabled();
        lastPublishedRelayLegacyS3 = relay.legacyS3();
        WatchWalletSyncCodec.ReadinessSnapshot snapshot = new WatchWalletSyncCodec.ReadinessSnapshot(
                WatchWalletSyncCodec.SCHEMA_VERSION,
                pair,
                epoch,
                readinessRevision,
                BridgeCodecSupport.clampEpochMs(System.currentTimeMillis()),
                passcodeKnown,
                passcodeKnown ? hasPasscodeSet : null,
                passcodeKnown ? isPasscodeLocked : null,
                passcodeKnown ? unlockWithPhoneEnabled : null,
                passcodeKnown ? passcodeSource : WatchWalletSyncCodec.PASSCODE_SOURCE_NONE,
                relay.enabled(),
                relay.legacyS3(),
                relay.proxyAnnouncementAcknowledged(),
                relay.activeFlows(),
                relay.totalFlowsConnected(),
                relay.totalFlowsFailed(),
                relay.socksProxyConfigured(),
                relay.socksProxyHostRulesCount(),
                0L,
                null,
                null,
                null,
                null,
                false,
                null);
        byte[] utf8 = WatchWalletSyncCodec.encodeReadinessUtf8(snapshot);
        try {
            System.out.println(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX
                    + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    private boolean isOperationalActive() {
        return runner.operationalSnapshotPublished
                && session.operationalPairingId != null
                && runner.clockFaceObservationEpoch != null
                && runner.activeIdsBridge != null;
    }
}
