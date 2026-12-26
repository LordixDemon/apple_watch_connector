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
 * Phase A1/A3 Watch {@code NSSAccountsInfo} ({@code AKDevice} + accounts inventory),
 * {@code com.apple.private.alloy.anisette} hardware Anisette, and
 * {@code com.apple.private.alloy.accountssync} ({@code ACRemoteDeviceMessage}) bridge.
 *
 * <p>Never logs account PII, device identifiers, tokens, passwords, or Anisette values.
 * Catches malformed inbound responses/replies internally so Watch-initiated commands or
 * corrupt frames never tear down the active IDS session. Strictly Android API 33 compatible.</p>
 */
final class ModernIdsWatchAccountBridge {
    private static final int MAX_PENDING_MATERIAL_REQUESTS = 16;
    private static final byte[] MATERIAL_PREFIX_BYTES =
            WatchAnisetteMaterialIpcCodec.PREFIX.getBytes(StandardCharsets.US_ASCII);

    private record PendingMaterialContext(UUID pair, UUID epoch) { }

    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;
    private final Map<UUID, PendingMaterialContext> pendingMaterialRequests = new LinkedHashMap<>();

    ModernIdsWatchAccountBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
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
            OPERATIONAL_REQUESTS.failed(msg.request);
            deliverAuthMaterial(reqId, ctx, false, "ANISETTE_BUSY", null, null);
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
        if (msg == null || msg.accountSync == null) {
            return;
        }
        UUID requestId = null;
        UUID epoch = null;
        boolean accepted = false;
        try (WatchAccountSyncIpcCodec.Request req = msg.accountSync) {
            requestId = req.requestId();
            if (!isActiveAccountsSyncTransport(req)) {
                publishCommandStatus(new BridgeCommandCodec.Status(
                        req.requestId(), req.epoch(), BridgeCommandCodec.Stage.REJECTED));
                log("WATCH ACCOUNT SYNC rejected outside active transport; values logged=false.");
                return;
            }
            UUID pair = UUID.fromString(session.operationalPairingId);
            epoch = runner.clockFaceObservationEpoch;
            WatchAccountSession acct = runner.ensureWatchAccountSession(pair, epoch);
            WatchAccountSyncSession sync = runner.ensureWatchAccountSyncSession(pair, epoch);
            pollWatchAccount(remoteCid);
            long nowElapsed = BridgeClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            if (!OPERATIONAL_REQUESTS.acceptAccountsSync(
                    req.requestId(), epoch, req.deadlineMs(), nowElapsed)) {
                log("WATCH ACCOUNT SYNC request not accepted by tracker; values logged=false.");
                return;
            }
            accepted = true;
            switch (req.operation()) {
                case PUSH_ITUNES_STORE, PUSH_APPLE_ACCOUNT ->
                        handleAccountsSyncPush(acct, sync, req, epoch, remoteCid, nowElapsed, nowWall);
                case DELETE_ACCOUNT ->
                        handleAccountsSyncDelete(acct, sync, req, epoch, remoteCid, nowElapsed, nowWall);
                case RESPOND_PROMPT, CANCEL_PROMPT ->
                        handleAccountsSyncPromptReply(sync, req, epoch, remoteCid, nowWall);
            }
        } catch (RuntimeException unexpected) {
            if (accepted && requestId != null && epoch != null) {
                OPERATIONAL_REQUESTS.failAccountsSync(requestId, epoch);
            }
            log("WATCH ACCOUNT SYNC command failed cleanly; values logged=false.");
        }
    }

    private void handleAccountsSyncPush(
            WatchAccountSession acct,
            WatchAccountSyncSession sync,
            WatchAccountSyncIpcCodec.Request req,
            UUID epoch,
            int remoteCid,
            long nowElapsed,
            long nowWall) {
        try (WatchAccountSyncSession.PushResolution resolution = sync.resolvePushAction(acct, req)) {
            if (resolution.action() == WatchAccountSyncSession.PushResolution.Action.INVENTORY_REQUIRED) {
                sync.recordLocalFailure(req.operation(), req.accountType(), "INVENTORY_REQUIRED", nowWall);
                OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
                publishWatchAccountSync();
                sendInternalAccountsRefresh(remoteCid);
                log("WATCH ACCOUNT SYNC deferred: inventory required; auto-refresh triggered; values logged=false.");
                return;
            }
            if (resolution.action() == WatchAccountSyncSession.PushResolution.Action.CONFLICT) {
                sync.recordLocalFailure(req.operation(), req.accountType(), "ACCOUNT_CONFLICT", nowWall);
                OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC blocked: Watch already holds a different account of this type; values logged=false.");
                return;
            }
            String command = resolution.action() == WatchAccountSyncSession.PushResolution.Action.NEW_ACCOUNT
                    ? WatchAccountSyncCodec.CMD_NEW
                    : WatchAccountSyncCodec.CMD_AUTH;
            UUID idn = UUID.randomUUID();
            if (!sync.tryBeginOutbound(
                    req.requestId(), idn, req.operation(), req.accountType(), command, nowElapsed, nowWall)) {
                sync.recordLocalFailure(req.operation(), req.accountType(), "SYNC_IN_PROGRESS", nowWall);
                OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC rejected: another sync is already in flight; values logged=false.");
                return;
            }
            byte[] archiveBytes = null;
            try {
                archiveBytes = encodePushArchive(idn, command, resolution, req);
                String sentUuid = sendAccountsSyncData(archiveBytes, remoteCid, "WATCH ACCOUNT SYNC PUSH");
                if (sentUuid == null) {
                    throw new IllegalStateException("Watch account sync push produced no IDS message UUID");
                }
                OPERATIONAL_REQUESTS.idsQueuedAccountsSync(req.requestId(), epoch, sentUuid);
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC queued: op=" + req.operation()
                        + " cmd=" + command + "; values logged=false.");
            } catch (Exception sendFailure) {
                sync.recordSendFailure(idn, "SEND_FAILED", System.currentTimeMillis());
                OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC send failed: op=" + req.operation() + "; values logged=false.");
            } finally {
                HalTransportSession.wipe(archiveBytes);
            }
        }
    }

    private void handleAccountsSyncDelete(
            WatchAccountSession acct,
            WatchAccountSyncSession sync,
            WatchAccountSyncIpcCodec.Request req,
            UUID epoch,
            int remoteCid,
            long nowElapsed,
            long nowWall) {
        byte[] targetId = null;
        byte[] appleId = null;
        byte[] altDsid = null;
        byte[] dsid = null;
        byte[] archiveBytes = null;
        UUID idn = null;
        try {
            targetId = sync.resolveDeleteIdentifier(acct, req);
            idn = UUID.randomUUID();
            if (!sync.tryBeginOutbound(
                    req.requestId(),
                    idn,
                    req.operation(),
                    req.accountType(),
                    WatchAccountSyncCodec.CMD_DELETED,
                    nowElapsed,
                    nowWall)) {
                idn = null;
                sync.recordLocalFailure(req.operation(), req.accountType(), "SYNC_IN_PROGRESS", nowWall);
                OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC delete rejected: sync already in flight; values logged=false.");
                return;
            }
            appleId = req.appleIdUtf8();
            altDsid = req.altDsidUtf8();
            dsid = req.dsidUtf8();
            try (WatchAccountSyncCodec.DeleteAccountParams params =
                         new WatchAccountSyncCodec.DeleteAccountParams(
                                 req.accountType(), targetId, appleId, altDsid, dsid)) {
                archiveBytes = WatchAccountSyncCodec.encodeDeleteAccountMessage(idn, params);
            }
            String sentUuid = sendAccountsSyncData(archiveBytes, remoteCid, "WATCH ACCOUNT SYNC DELETE");
            if (sentUuid == null) {
                throw new IllegalStateException("Watch account sync delete produced no IDS message UUID");
            }
            OPERATIONAL_REQUESTS.idsQueuedAccountsSync(req.requestId(), epoch, sentUuid);
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC queued: op=DELETE_ACCOUNT cmd=deleted; values logged=false.");
        } catch (Exception sendFailure) {
            if (idn != null) {
                sync.recordSendFailure(idn, "SEND_FAILED", System.currentTimeMillis());
            } else {
                sync.recordLocalFailure(req.operation(), req.accountType(), "SEND_FAILED", System.currentTimeMillis());
            }
            OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC delete send failed; values logged=false.");
        } finally {
            HalTransportSession.wipe(targetId);
            HalTransportSession.wipe(appleId);
            HalTransportSession.wipe(altDsid);
            HalTransportSession.wipe(dsid);
            HalTransportSession.wipe(archiveBytes);
        }
    }

    private void handleAccountsSyncPromptReply(
            WatchAccountSyncSession sync,
            WatchAccountSyncIpcCodec.Request req,
            UUID epoch,
            int remoteCid,
            long nowWall) {
        UUID activePrompt = sync.pendingPromptIdn();
        if (activePrompt == null) {
            sync.recordLocalFailure(req.operation(), req.accountType(), "NO_PENDING_PROMPT", nowWall);
            OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC prompt reply rejected: no pending prompt; values logged=false.");
            return;
        }
        if (!activePrompt.equals(req.promptIdn())) {
            sync.recordLocalFailure(req.operation(), req.accountType(), "PROMPT_ID_MISMATCH", nowWall);
            OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC prompt reply rejected: prompt id mismatch; values logged=false.");
            return;
        }
        byte[] cred = null;
        byte[] replyArchive = null;
        try {
            UUID replyIdn = UUID.randomUUID();
            if (req.operation() == WatchAccountSyncIpcCodec.Operation.RESPOND_PROMPT) {
                cred = req.promptCredentialUtf8();
                replyArchive = WatchAccountSyncCodec.encodePromptSuccessReply(
                        replyIdn, req.promptIdn(), cred);
            } else {
                replyArchive = WatchAccountSyncCodec.encodeFailureReply(
                        replyIdn,
                        req.promptIdn(),
                        WatchAccountSyncCodec.AC_ERROR_DOMAIN,
                        WatchAccountSyncCodec.AC_ERROR_UNKNOWN);
            }
            String sentUuid = sendAccountsSyncData(replyArchive, remoteCid, "WATCH ACCOUNT SYNC PROMPT REPLY");
            if (sentUuid == null) {
                throw new IllegalStateException("Watch account prompt reply produced no IDS message UUID");
            }
            sync.consumePendingPrompt(req.promptIdn(), System.currentTimeMillis());
            OPERATIONAL_REQUESTS.idsQueuedAccountsSync(req.requestId(), epoch, sentUuid);
            OPERATIONAL_REQUESTS.completeAccountsSyncRequest(
                    req.requestId(), epoch, true, BridgeClock.elapsedRealtime());
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC prompt reply sent: op=" + req.operation() + "; values logged=false.");
        } catch (Exception sendFailure) {
            sync.recordLocalFailure(req.operation(), req.accountType(), "SEND_FAILED", System.currentTimeMillis());
            OPERATIONAL_REQUESTS.failAccountsSync(req.requestId(), epoch);
            publishWatchAccountSync();
            log("WATCH ACCOUNT SYNC prompt reply send failed; values logged=false.");
        } finally {
            HalTransportSession.wipe(cred);
            HalTransportSession.wipe(replyArchive);
        }
    }

    private byte[] encodePushArchive(
            UUID idn,
            String command,
            WatchAccountSyncSession.PushResolution resolution,
            WatchAccountSyncIpcCodec.Request req) {
        byte[] identifier = null;
        byte[] appleId = null;
        byte[] altDsid = null;
        byte[] dsid = null;
        byte[] pet = null;
        byte[] plt = null;
        byte[] idmsData = null;
        byte[] rawPassword = null;
        byte[] storefront = null;
        try {
            identifier = resolution.identifierUtf8();
            appleId = req.appleIdUtf8();
            altDsid = req.altDsidUtf8();
            dsid = req.dsidUtf8();
            pet = req.petOrPasswordUtf8();
            plt = req.pltUtf8();
            idmsData = req.idmsDataUtf8();
            rawPassword = req.rawPasswordUtf8();
            storefront = req.storefrontUtf8();
            try (WatchAccountSyncCodec.AccountPushParams params =
                         new WatchAccountSyncCodec.AccountPushParams(
                                 identifier,
                                 appleId,
                                 altDsid,
                                 dsid,
                                 pet,
                                 plt,
                                 idmsData,
                                 rawPassword,
                                 storefront)) {
                if (req.operation() == WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE) {
                    return WatchAccountSyncCodec.encodeITunesStoreSyncMessage(idn, command, params);
                }
                return WatchAccountSyncCodec.encodeAppleAccountSyncMessage(idn, command, params);
            }
        } finally {
            HalTransportSession.wipe(identifier);
            HalTransportSession.wipe(appleId);
            HalTransportSession.wipe(altDsid);
            HalTransportSession.wipe(dsid);
            HalTransportSession.wipe(pet);
            HalTransportSession.wipe(plt);
            HalTransportSession.wipe(idmsData);
            HalTransportSession.wipe(rawPassword);
            HalTransportSession.wipe(storefront);
        }
    }

    void handleAccountsSyncDataEvent(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        if (event == null) {
            return;
        }
        byte[] payload = event.payload();
        try {
            if (!runner.operationalSnapshotPublished
                    || session.operationalPairingId == null
                    || runner.clockFaceObservationEpoch == null) {
                log("WATCH ACCOUNT SYNC RX ignored outside operational session; values logged=false.");
                return;
            }
            UUID pair = UUID.fromString(session.operationalPairingId);
            UUID epoch = runner.clockFaceObservationEpoch;
            WatchAccountSyncSession sync = runner.ensureWatchAccountSyncSession(pair, epoch);
            WatchAccountSyncCodec.DecodedMessage decoded;
            try {
                decoded = WatchAccountSyncCodec.decodeMessage(payload);
            } catch (IllegalArgumentException invalid) {
                log("WATCH ACCOUNT SYNC RX REJECTED: malformed archive; values logged=false.");
                return;
            }
            long nowElapsed = BridgeClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            if (decoded.isReply()) {
                WatchAccountSyncSession.ReplyOutcome outcome = sync.recordReply(decoded, nowWall);
                if (outcome.matched()) {
                    if (outcome.completedRequestId() != null) {
                        OPERATIONAL_REQUESTS.completeAccountsSyncRequest(
                                outcome.completedRequestId(), epoch, outcome.success(), nowElapsed);
                    }
                    publishWatchAccountSync();
                    if (outcome.shouldRefreshAccounts()) {
                        sendInternalAccountsRefresh(remoteCid);
                    }
                }
                log("WATCH ACCOUNT SYNC REPLY RX: matched=" + outcome.matched()
                        + " success=" + outcome.success()
                        + "; values logged=false.");
                return;
            }

            if (WatchAccountSyncCodec.CMD_PROMPT.equals(decoded.command())) {
                WatchAccountSyncSession.PromptRegistration reg = sync.recordIncomingPrompt(
                        decoded.idn(), decoded.accountType(), decoded.needsReply(), nowElapsed, nowWall);
                if (reg.supersededPromptIdn() != null) {
                    sendDefensiveFailureReply(
                            reg.supersededPromptIdn(),
                            WatchAccountSyncCodec.AC_ERROR_DOMAIN,
                            WatchAccountSyncCodec.AC_ERROR_UNKNOWN,
                            remoteCid);
                }
                publishWatchAccountSync();
                log("WATCH ACCOUNT SYNC PROMPT RX: type=" + decoded.accountType()
                        + " needsReply=" + decoded.needsReply()
                        + " hasProxiedData=" + decoded.hasProxiedDeviceData()
                        + "; values logged=false.");
            } else if (WatchAccountSyncCodec.CMD_FETCH_ACCOUNTS.equals(decoded.command())) {
                if (decoded.needsReply()) {
                    byte[] reply = null;
                    try {
                        reply = WatchAccountSyncCodec.encodeFetchAccountsReply(
                                UUID.randomUUID(), decoded.idn());
                        sendAccountsSyncDataDefensively(
                                reply, remoteCid, "WATCH ACCOUNT SYNC FETCH-ACCOUNTS REPLY");
                    } finally {
                        HalTransportSession.wipe(reply);
                    }
                }
                log("WATCH ACCOUNT SYNC FETCH-ACCOUNTS RX: needsReply=" + decoded.needsReply()
                        + "; values logged=false.");
            } else {
                if (decoded.needsReply()) {
                    sendDefensiveFailureReply(
                            decoded.idn(),
                            WatchAccountSyncCodec.AC_ERROR_DOMAIN,
                            WatchAccountSyncCodec.AC_ERROR_UNSUPPORTED_COMMAND,
                            remoteCid);
                }
                log("WATCH ACCOUNT SYNC CMD RX: cmd=" + decoded.command()
                        + " needsReply=" + decoded.needsReply()
                        + "; values logged=false.");
            }
        } catch (RuntimeException failure) {
            log("WATCH ACCOUNT SYNC RX error ignored; values logged=false.");
        } finally {
            HalTransportSession.wipe(payload);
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
                if (runner.watchAccountSyncSession != null
                        && runner.watchAccountSyncSession.onAccountsInventoryRefreshed(nowWall)) {
                    publishWatchAccountSync();
                }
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
                    PendingMaterialContext ctx = removePendingMaterial(reqId);
                    if (ctx != null) {
                        deliverAuthMaterial(reqId, ctx, false, "ANISETTE_MALFORMED", null, null);
                    }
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
        if (!runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
        if (runner.watchAccountSession != null) {
            WatchAccountSession.PollOutcome outcome =
                    runner.watchAccountSession.poll(nowElapsed, nowWall);
            for (UUID reqId : outcome.timedOutAccountsRequestIds()) {
                OPERATIONAL_REQUESTS.completeNssAccountsRequest(reqId, epoch, false, nowElapsed);
            }
            for (UUID reqId : outcome.timedOutAnisetteRequestIds()) {
                OPERATIONAL_REQUESTS.completeAnisetteRequest(reqId, epoch, false, nowElapsed);
                PendingMaterialContext ctx = removePendingMaterial(reqId);
                if (ctx != null) {
                    deliverAuthMaterial(reqId, ctx, false, "ANISETTE_TIMEOUT", null, null);
                }
            }
            if (outcome.snapshotChanged()) {
                publishWatchAccounts();
            }
        }
        if (runner.watchAccountSyncSession != null) {
            WatchAccountSyncSession.PollOutcome syncOutcome =
                    runner.watchAccountSyncSession.poll(nowElapsed, nowWall);
            if (syncOutcome.timedOutRequestId() != null) {
                OPERATIONAL_REQUESTS.failAccountsSync(syncOutcome.timedOutRequestId(), epoch);
            }
            if (syncOutcome.timedOutPromptIdn() != null) {
                sendDefensiveFailureReply(
                        syncOutcome.timedOutPromptIdn(),
                        WatchAccountSyncCodec.AC_ERROR_DOMAIN,
                        WatchAccountSyncCodec.AC_ERROR_UNKNOWN,
                        remoteCid);
            }
            if (syncOutcome.snapshotChanged()) {
                publishWatchAccountSync();
            }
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
        if (runner.watchAccountSyncSession == null
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        byte[] utf8 = WatchAccountSyncCodec.encodeUtf8(runner.watchAccountSyncSession.snapshot());
        try {
            System.out.println(WatchAccountSyncCodec.BRIDGE_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    private void sendInternalAccountsRefresh(int remoteCid) {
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

    private String sendAccountsSyncData(byte[] archiveBytes, int remoteCid, String label) throws Exception {
        boolean processed = false;
        try (NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendApplicationData(
                IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, archiveBytes)) {
            String sentUuid = ModernIdsAppServiceBridge.extractDataSentUuid(
                    sent, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            if (sentUuid == null) {
                return null;
            }
            runner.outputProcessor.processModernIdsOutput(sent, remoteCid, label);
            processed = true;
            return sentUuid;
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    private void sendAccountsSyncDataDefensively(byte[] archiveBytes, int remoteCid, String label) {
        if (remoteCid <= 0
                || runner.activeIdsBridge == null
                || !runner.activeIdsBridge.dataLanesReadyForApplication()) {
            return;
        }
        try {
            sendAccountsSyncData(archiveBytes, remoteCid, label);
        } catch (Exception ignored) {
            log("WATCH ACCOUNT SYNC defensive reply skipped; values logged=false.");
        }
    }

    private void sendDefensiveFailureReply(
            UUID originalRequestIdn,
            String errorDomain,
            long errorCode,
            int remoteCid) {
        if (originalRequestIdn == null
                || remoteCid <= 0
                || runner.activeIdsBridge == null
                || !runner.activeIdsBridge.dataLanesReadyForApplication()) {
            return;
        }
        byte[] reply = null;
        try {
            reply = WatchAccountSyncCodec.encodeFailureReply(
                    UUID.randomUUID(), originalRequestIdn, errorDomain, errorCode);
            sendAccountsSyncData(reply, remoteCid, "WATCH ACCOUNT SYNC FAILURE REPLY");
        } catch (Exception ignored) {
            log("WATCH ACCOUNT SYNC defensive failure reply skipped; values logged=false.");
        } finally {
            HalTransportSession.wipe(reply);
        }
    }

    private boolean isActiveAccountsSyncTransport(WatchAccountSyncIpcCodec.Request req) {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || runner.activeIdsBridge == null
                || !runner.activeIdsBridge.dataLanesReadyForApplication()) {
            return false;
        }
        try {
            OperationalSessionPolicy.requireMatchingActivatedPair(
                    session.activePairingSessionRecord, session.operationalPairingId);
            UUID activePair = UUID.fromString(session.operationalPairingId);
            return activePair.equals(req.pair())
                    && runner.clockFaceObservationEpoch.equals(req.epoch());
        } catch (RuntimeException mismatch) {
            return false;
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
