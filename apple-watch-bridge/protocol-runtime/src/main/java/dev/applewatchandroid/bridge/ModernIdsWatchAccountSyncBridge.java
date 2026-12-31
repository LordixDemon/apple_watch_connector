package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * Phase A3 Watch {@code com.apple.private.alloy.accountssync} ({@code ACRemoteDeviceMessage})
 * push, delete, prompt-reply, and inbound event bridge.
 *
 * <p>Never logs account PII, device identifiers, tokens, or passwords. Invokes Phase A1 internal
 * {@code NSSAccountsInfo} refresh via {@code internalAccountsRefresh}. Strictly Android API 33
 * compatible.</p>
 */
final class ModernIdsWatchAccountSyncBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;
    private final IntConsumer internalAccountsRefresh;
    private final IntConsumer pollWatchAccounts;

    ModernIdsWatchAccountSyncBridge(
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            IntConsumer internalAccountsRefresh,
            IntConsumer pollWatchAccounts) {
        this.session = session;
        this.runner = runner;
        this.internalAccountsRefresh = internalAccountsRefresh;
        this.pollWatchAccounts = pollWatchAccounts;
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
            pollWatchAccounts.accept(remoteCid);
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
                        internalAccountsRefresh.accept(remoteCid);
                    }
                }
                StringBuilder replyLog = new StringBuilder(128);
                replyLog.append("WATCH ACCOUNT SYNC REPLY RX: matched=").append(outcome.matched())
                        .append(" success=").append(outcome.success());
                if (decoded.errorDomain() != null) {
                    replyLog.append(" domain=").append(decoded.errorDomain());
                }
                if (decoded.errorCode() != null) {
                    replyLog.append(" code=").append(decoded.errorCode());
                }
                if (decoded.underlyingErrorChain() != null) {
                    replyLog.append(" underlying=").append(decoded.underlyingErrorChain());
                }
                if (decoded.proxiedAuthRequested()) {
                    replyLog.append(" proxiedAuth=true");
                }
                replyLog.append("; values logged=false.");
                log(replyLog.toString());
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

    void onAccountsInventoryRefreshed(long nowWall) {
        if (runner.watchAccountSyncSession != null
                && runner.watchAccountSyncSession.onAccountsInventoryRefreshed(nowWall)) {
            publishWatchAccountSync();
        }
    }

    void pollWatchAccountSync(long nowElapsed, long nowWall, int remoteCid) {
        if (!runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || runner.watchAccountSyncSession == null) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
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

    // -------------------------------------------------------------------------
    // Outbound Push, Delete & Prompt Reply Helpers
    // -------------------------------------------------------------------------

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
                internalAccountsRefresh.accept(remoteCid);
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
}
