package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Phase A1 Watch {@code NSSAccountsInfo} ({@code AKDevice} + accounts inventory),
 * {@code com.apple.private.alloy.anisette} hardware Anisette, and one-shot AuthMaterial bridge.
 *
 * <p>Phase A3 {@code com.apple.private.alloy.accountssync} push/delete/prompt/inbound handling
 * lives in {@link ModernIdsWatchAccountSyncBridge}. Never logs account PII, device identifiers,
 * tokens, passwords, or Anisette values. Catches malformed inbound responses/replies internally
 * so corrupt frames never tear down the active IDS session. Strictly Android API 33 compatible.</p>
 */
final class ModernIdsWatchAccountBridge {
    private static final int MAX_PENDING_MATERIAL_REQUESTS = 16;
    private static final byte[] MATERIAL_PREFIX_BYTES =
            WatchAnisetteMaterialIpcCodec.PREFIX.getBytes(StandardCharsets.US_ASCII);

    private record PendingMaterialContext(UUID pair, UUID epoch) { }

    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;
    private final Map<UUID, PendingMaterialContext> pendingMaterialRequests = new LinkedHashMap<>();
    private ModernIdsWatchAccountSyncBridge syncBridge;

    ModernIdsWatchAccountBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
        this.syncBridge = new ModernIdsWatchAccountSyncBridge(
                session, runner, this::sendInternalAccountsRefresh, this::pollWatchAccount);
    }

    void attachSyncBridge(ModernIdsWatchAccountSyncBridge syncBridge) {
        if (syncBridge != null) {
            this.syncBridge = syncBridge;
        }
    }

    void handleAuthMaterialCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        UUID reqId = msg != null && msg.request != null ? msg.request.id() : null;
        try {
            requireActiveTransport(msg);
        } catch (RuntimeException notActive) {
            if (reqId != null) {
                ProtocolHost.WatchAccountMaterialListener listener = ProtocolHost.watchAccountMaterialListener();
                if (listener != null) {
                    try {
                        listener.onAuthMaterial(reqId, false, "SESSION_RESET", null, null);
                    } catch (RuntimeException ignored) {
                        // Never mask transport error.
                    }
                }
            }
            throw notActive;
        }
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        runner.ensureWatchAccountSession(pair, epoch);
        PendingMaterialContext ctx = new PendingMaterialContext(pair, epoch);
        boolean rejectedBusy = false;
        synchronized (pendingMaterialRequests) {
            if (!pendingMaterialRequests.containsKey(reqId)
                    && pendingMaterialRequests.size() >= MAX_PENDING_MATERIAL_REQUESTS) {
                rejectedBusy = true;
            } else {
                pendingMaterialRequests.put(reqId, ctx);
            }
        }
        if (rejectedBusy) {
            deliverAuthMaterial(reqId, ctx, false, "ANISETTE_BUSY", null, null);
            OPERATIONAL_REQUESTS.failed(msg.request);
            log("WATCH AUTH MATERIAL rejected: pending limit reached; values logged=false.");
            return;
        }
        try {
            handleAnisetteCommand(msg, remoteCid);
        } catch (Exception failure) {
            PendingMaterialContext removed;
            synchronized (pendingMaterialRequests) {
                removed = pendingMaterialRequests.remove(reqId);
            }
            if (removed != null) {
                deliverAuthMaterial(reqId, removed, false, "ANISETTE_SEND_FAILED", null, null);
            }
            throw failure;
        }
    }

    void onSessionReset(String errorCode) {
        List<Map.Entry<UUID, PendingMaterialContext>> drained;
        synchronized (pendingMaterialRequests) {
            if (pendingMaterialRequests.isEmpty()) {
                return;
            }
            drained = new ArrayList<>(pendingMaterialRequests.entrySet());
            pendingMaterialRequests.clear();
        }
        String safeCode = WatchAnisetteMaterialIpcCodec.isValidErrorCode(errorCode)
                ? errorCode : "SESSION_RESET";
        for (Map.Entry<UUID, PendingMaterialContext> entry : drained) {
            deliverAuthMaterial(entry.getKey(), entry.getValue(), false, safeCode, null, null);
        }
    }

    void handleAccountsCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        requireActiveTransport(msg);
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession acct = runner.ensureWatchAccountSession(pair, epoch);
        pollWatchAccount(remoteCid);
        long nowElapsed = BridgeClock.elapsedRealtime();
        WatchAccountSession.PrepareOutcome plan = acct.prepareAccountsRefresh(msg.request.id(), nowElapsed);
        if (plan instanceof WatchAccountSession.PrepareOutcome.Coalesced coalesced) {
            OPERATIONAL_REQUESTS.idsQueued(
                    msg.request,
                    NanoSystemSettingsDiagnostics.TOPIC,
                    coalesced.messageUuid(),
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE);
            log("WATCH ACCOUNTS REFRESH coalesced onto in-flight NSSAccountsInfo; values logged=false.");
            return;
        }
        boolean processed = false;
        try (NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendApplicationProtobuf(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST,
                new byte[0])) {
            String sentUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                    sent,
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            if (sentUuid == null) {
                throw new IllegalStateException("Watch accounts request produced no IDS message UUID");
            }
            runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WATCH ACCOUNTS INFO");
            processed = true;
            acct.markAccountsRequestSent(msg.request.id(), sentUuid, BridgeClock.elapsedRealtime());
            OPERATIONAL_REQUESTS.idsQueued(
                    msg.request,
                    NanoSystemSettingsDiagnostics.TOPIC,
                    sentUuid,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE);
            log("WATCH ACCOUNTS REFRESH queued: NSS type=9 empty; values logged=false.");
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void handleAnisetteCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        requireActiveTransport(msg);
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession acct = runner.ensureWatchAccountSession(pair, epoch);
        pollWatchAccount(remoteCid);
        long nowElapsed = BridgeClock.elapsedRealtime();
        WatchAccountSession.PrepareOutcome plan = acct.prepareAnisetteFetch(msg.request.id(), nowElapsed);
        if (plan instanceof WatchAccountSession.PrepareOutcome.Coalesced coalesced) {
            OPERATIONAL_REQUESTS.idsQueued(
                    msg.request,
                    IdsApplicationRoute.ANISETTE_SERVICE,
                    coalesced.messageUuid(),
                    0);
            log("WATCH ANISETTE FETCH coalesced onto in-flight request; values logged=false.");
            return;
        }
        UUID akid = UUID.randomUUID();
        byte[] payload = WatchAnisetteCodec.encodeFetchAnisetteCommand(akid, true);
        boolean processed = false;
        try {
            long expirySeconds = AppSyncConduitCodec.expiryForUnixMillis(
                    System.currentTimeMillis(), WatchAccountSession.ANISETTE_IDS_EXPIRY_SECONDS);
            try (NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendApplicationDictionaryWithExpiry(
                    IdsApplicationRoute.ANISETTE_SERVICE, payload, expirySeconds)) {
                String sentUuid = ModernIdsAppServiceBridge.extractDataSentUuid(
                        sent, IdsApplicationRoute.ANISETTE_SERVICE);
                if (sentUuid == null) {
                    throw new IllegalStateException("Watch anisette request produced no IDS message UUID");
                }
                runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WATCH ANISETTE FETCH");
                processed = true;
                acct.markAnisetteRequestSent(msg.request.id(), akid, sentUuid, BridgeClock.elapsedRealtime());
                OPERATIONAL_REQUESTS.idsQueued(
                        msg.request,
                        IdsApplicationRoute.ANISETTE_SERVICE,
                        sentUuid,
                        0);
                log("WATCH ANISETTE FETCH queued: akcmd=1; values logged=false.");
            }
        } finally {
            HalTransportSession.wipe(payload);
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void handleAccountsSyncCommand(OutboundAppMessage msg, int remoteCid) {
        syncBridge.handleAccountsSyncCommand(msg, remoteCid);
    }

    void handleAccountsSyncDataEvent(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        syncBridge.handleAccountsSyncDataEvent(event, remoteCid);
    }

    void handleAccountsInfoResponse(IdsModernSessionCoordinator.SessionEvent event, byte[] nssPayload) {
        if (event == null
                || !event.response
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || runner.watchAccountSession == null) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession acct = runner.watchAccountSession;
        long nowElapsed = BridgeClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse parsed =
                     WatchAccountsInfoCodec.decodeAccountsInfoResponse(nssPayload)) {
            WatchAccountSession.AccountsOutcome outcome =
                    acct.recordAccountsInfoResponse(event.peerResponseIdentifier, parsed, nowWall);
            for (UUID reqId : outcome.completedRequestIds()) {
                OPERATIONAL_REQUESTS.completeNssAccountsRequest(reqId, epoch, true, nowElapsed);
            }
            if (outcome.matched()) {
                publishWatchAccounts();
                syncBridge.onAccountsInventoryRefreshed(nowWall);
            }
            log("WATCH ACCOUNTS RX: matched=" + outcome.matched()
                    + " accounts=" + parsed.accounts().size()
                    + " hasDevice=" + (parsed.watchDevice() != null)
                    + "; values logged=false.");
        } catch (IllegalArgumentException invalid) {
            WatchAccountSession.AccountsOutcome outcome =
                    acct.recordAccountsInfoMalformed(event.peerResponseIdentifier, nowWall);
            for (UUID reqId : outcome.completedRequestIds()) {
                OPERATIONAL_REQUESTS.completeNssAccountsRequest(reqId, epoch, false, nowElapsed);
            }
            if (outcome.matched()) {
                publishWatchAccounts();
            }
            log("WATCH ACCOUNTS RX REJECTED: matched=" + outcome.matched() + "; values logged=false.");
        }
    }

    void handleAnisetteDictionaryEvent(IdsModernSessionCoordinator.SessionEvent event) {
        if (event == null) {
            return;
        }
        byte[] payload = event.payload();
        try {
            if (!runner.operationalSnapshotPublished
                    || session.operationalPairingId == null
                    || runner.clockFaceObservationEpoch == null
                    || runner.watchAccountSession == null) {
                log("WATCH ANISETTE RX ignored outside active account session; values logged=false.");
                return;
            }
            UUID epoch = runner.clockFaceObservationEpoch;
            WatchAccountSession acct = runner.watchAccountSession;
            long nowElapsed = BridgeClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            try (WatchAnisetteCodec.Reply reply = WatchAnisetteCodec.decodeReply(payload)) {
                WatchAccountSession.AnisetteOutcome outcome =
                        acct.recordAnisetteReply(reply, nowElapsed, nowWall);
                for (UUID reqId : outcome.completedRequestIds()) {
                    PendingMaterialContext ctx = removePendingMaterial(reqId);
                    if (ctx != null) {
                        WatchAccountsInfoCodec.WatchAkDevice deviceCopy = null;
                        WatchAnisetteCodec.AnisetteData anisetteCopy = null;
                        boolean delivered = false;
                        try {
                            anisetteCopy = outcome.success() ? acct.copyFreshAnisette(nowElapsed) : null;
                            boolean ok = outcome.success() && anisetteCopy != null;
                            if (ok) {
                                deviceCopy = acct.copyWatchAkDevice();
                            }
                            String err = ok ? null : "ANISETTE_FAILED";
                            deliverAuthMaterial(reqId, ctx, ok, err, deviceCopy, anisetteCopy);
                            delivered = true;
                        } finally {
                            if (!delivered) {
                                if (deviceCopy != null) deviceCopy.destroy();
                                if (anisetteCopy != null) anisetteCopy.destroy();
                            }
                        }
                    }
                    OPERATIONAL_REQUESTS.completeAnisetteRequest(reqId, epoch, outcome.success(), nowElapsed);
                }
                if (outcome.matched()) {
                    publishWatchAccounts();
                }
                log("WATCH ANISETTE RX: matched=" + outcome.matched()
                        + " success=" + outcome.success()
                        + "; values logged=false.");
            } catch (IllegalArgumentException invalid) {
                WatchAccountSession.AnisetteOutcome outcome =
                        acct.recordAnisetteMalformed(event.peerResponseIdentifier, nowWall);
                for (UUID reqId : outcome.completedRequestIds()) {
                    PendingMaterialContext ctx = removePendingMaterial(reqId);
                    if (ctx != null) {
                        deliverAuthMaterial(reqId, ctx, false, "ANISETTE_MALFORMED", null, null);
                    }
                    OPERATIONAL_REQUESTS.completeAnisetteRequest(reqId, epoch, false, nowElapsed);
                }
                if (outcome.matched()) {
                    publishWatchAccounts();
                }
                log("WATCH ANISETTE RX REJECTED: matched=" + outcome.matched() + "; values logged=false.");
            }
        } finally {
            HalTransportSession.wipe(payload);
        }
    }

    void pollWatchAccount() {
        pollWatchAccount(BridgeClock.elapsedRealtime(), System.currentTimeMillis(), -1);
    }

    void pollWatchAccount(int remoteCid) {
        pollWatchAccount(BridgeClock.elapsedRealtime(), System.currentTimeMillis(), remoteCid);
    }

    void pollWatchAccount(long nowElapsed, long nowWall) {
        pollWatchAccount(nowElapsed, nowWall, -1);
    }

    void pollWatchAccount(long nowElapsed, long nowWall, int remoteCid) {
        pollWatchAccountsOnly(nowElapsed, nowWall);
        syncBridge.pollWatchAccountSync(nowElapsed, nowWall, remoteCid);
    }

    void pollWatchAccountsOnly(long nowElapsed, long nowWall) {
        if (!runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || runner.watchAccountSession == null) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession.PollOutcome outcome =
                runner.watchAccountSession.poll(nowElapsed, nowWall);
        for (UUID reqId : outcome.timedOutAccountsRequestIds()) {
            OPERATIONAL_REQUESTS.completeNssAccountsRequest(reqId, epoch, false, nowElapsed);
        }
        for (UUID reqId : outcome.timedOutAnisetteRequestIds()) {
            PendingMaterialContext ctx = removePendingMaterial(reqId);
            if (ctx != null) {
                deliverAuthMaterial(reqId, ctx, false, "ANISETTE_TIMEOUT", null, null);
            }
            OPERATIONAL_REQUESTS.completeAnisetteRequest(reqId, epoch, false, nowElapsed);
        }
        if (outcome.snapshotChanged()) {
            publishWatchAccounts();
        }
    }

    void publishWatchAccounts() {
        if (runner.watchAccountSession == null
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        byte[] utf8 = WatchAccountsInfoCodec.encodeUtf8(runner.watchAccountSession.snapshot());
        try {
            System.out.println(WatchAccountsInfoCodec.BRIDGE_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    void publishWatchAccountSync() {
        syncBridge.publishWatchAccountSync();
    }

    void sendInternalAccountsRefresh(int remoteCid) {
        if (runner.activeIdsBridge == null
                || !runner.activeIdsBridge.dataLanesReadyForApplication()
                || remoteCid <= 0
                || runner.watchAccountSession == null
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        try {
            WatchAccountSession acct = runner.watchAccountSession;
            UUID internalId = UUID.randomUUID();
            long nowElapsed = BridgeClock.elapsedRealtime();
            WatchAccountSession.PrepareOutcome plan = acct.prepareAccountsRefresh(internalId, nowElapsed);
            if (plan instanceof WatchAccountSession.PrepareOutcome.Coalesced) {
                return;
            }
            boolean processed = false;
            try (NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendApplicationProtobuf(
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST,
                    new byte[0])) {
                String sentUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                        sent,
                        NanoSystemSettingsDiagnostics.TOPIC,
                        NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
                if (sentUuid == null) {
                    return;
                }
                runner.outputProcessor.processModernIdsOutput(
                        sent, remoteCid, "WATCH ACCOUNTS INTERNAL REFRESH");
                processed = true;
                acct.markAccountsRequestSent(internalId, sentUuid, BridgeClock.elapsedRealtime());
                log("WATCH ACCOUNTS internal refresh queued: NSS type=9 empty; values logged=false.");
            } finally {
                if (processed) {
                    runner.flushPendingIdsFrames(remoteCid);
                }
            }
        } catch (Exception ignored) {
            log("WATCH ACCOUNTS internal refresh skipped; values logged=false.");
        }
    }

    private PendingMaterialContext removePendingMaterial(UUID requestId) {
        synchronized (pendingMaterialRequests) {
            return pendingMaterialRequests.remove(requestId);
        }
    }

    private static void deliverAuthMaterial(
            UUID requestId,
            PendingMaterialContext ctx,
            boolean ok,
            String errorCode,
            WatchAccountsInfoCodec.WatchAkDevice deviceCopy,
            WatchAnisetteCodec.AnisetteData anisetteCopy) {
        ProtocolHost.WatchAccountMaterialListener listener = ProtocolHost.watchAccountMaterialListener();
        if (listener != null) {
            boolean handedOff = false;
            try {
                listener.onAuthMaterial(requestId, ok, errorCode, deviceCopy, anisetteCopy);
                handedOff = true;
            } catch (RuntimeException ignored) {
                // Never break HAL transport on listener error.
            } finally {
                if (!handedOff) {
                    if (deviceCopy != null) deviceCopy.destroy();
                    if (anisetteCopy != null) anisetteCopy.destroy();
                }
            }
            return;
        }
        // Android child HAL: emit binary-plist envelope directly to stdout byte-by-byte, NEVER via log().
        byte[] frame = null;
        byte[] encoded = null;
        try (WatchAccountsInfoCodec.WatchAkDevice ownedDev = deviceCopy;
             WatchAnisetteCodec.AnisetteData ownedAnis = anisetteCopy;
             WatchAnisetteMaterialIpcCodec.Material material = new WatchAnisetteMaterialIpcCodec.Material(
                     WatchAnisetteMaterialIpcCodec.VERSION,
                     ctx.pair(),
                     ctx.epoch(),
                     requestId,
                     ok,
                     errorCode,
                     ownedDev,
                     ownedAnis)) {
            frame = WatchAnisetteMaterialIpcCodec.encode(material);
            encoded = Base64.getEncoder().encode(frame);
            synchronized (System.out) {
                System.out.write(MATERIAL_PREFIX_BYTES);
                System.out.write(encoded);
                System.out.write('\n');
                System.out.flush();
            }
        } catch (IOException | RuntimeException ignored) {
            log("WATCH AUTH MATERIAL emit failed; values logged=false.");
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            if (frame != null) {
                Arrays.fill(frame, (byte) 0);
            }
        }
    }

    private void requireActiveTransport(OutboundAppMessage msg) {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || msg == null
                || msg.request == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Watch account command outside active transport");
        }
        OperationalSessionPolicy.requireMatchingActivatedPair(
                session.activePairingSessionRecord, session.operationalPairingId);
        if (runner.activeIdsBridge == null || !runner.activeIdsBridge.dataLanesReadyForApplication()) {
            throw new IllegalStateException("Watch account IDS data lanes are not ready");
        }
    }
}
