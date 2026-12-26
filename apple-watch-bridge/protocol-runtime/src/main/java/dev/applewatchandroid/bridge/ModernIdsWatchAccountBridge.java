package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Phase A1 Watch {@code NSSAccountsInfo} ({@code AKDevice} + accounts inventory) and
 * {@code com.apple.private.alloy.anisette} hardware Anisette bridge.
 *
 * <p>Never logs account PII, device identifiers, or Anisette values. Catches malformed
 * inbound responses/replies internally so Watch-initiated commands or corrupt frames
 * never tear down the active IDS session. Strictly Android API 33 compatible.</p>
 */
final class ModernIdsWatchAccountBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    ModernIdsWatchAccountBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void handleAccountsCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        requireActiveTransport(msg);
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession acct = runner.ensureWatchAccountSession(pair, epoch);
        pollWatchAccount();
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
        pollWatchAccount();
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
        pollWatchAccount(BridgeClock.elapsedRealtime(), System.currentTimeMillis());
    }

    void pollWatchAccount(long nowElapsed, long nowWall) {
        if (runner.watchAccountSession == null
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchAccountSession.PollOutcome outcome = runner.watchAccountSession.poll(nowElapsed, nowWall);
        for (UUID reqId : outcome.timedOutAccountsRequestIds()) {
            OPERATIONAL_REQUESTS.completeNssAccountsRequest(reqId, epoch, false, nowElapsed);
        }
        for (UUID reqId : outcome.timedOutAnisetteRequestIds()) {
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
