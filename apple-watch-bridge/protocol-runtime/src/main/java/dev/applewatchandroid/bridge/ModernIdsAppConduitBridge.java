package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Phase M1/M4/M6 AppConduit catalog, provisioning profile, and WatchKit app installer
 * orchestration extracted from {@link ModernIdsAppServiceBridge}.
 * Strictly Android API 33 compatible.
 */
final class ModernIdsAppConduitBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    ModernIdsAppConduitBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void handleInstallCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Watch app install command outside active transport");
        }
        OperationalSessionPolicy.requireMatchingActivatedPair(
                session.activePairingSessionRecord, session.operationalPairingId);
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        String cmd = msg.request.command();
        if (WatchAppInstallCodec.COMMAND_CANCEL_INSTALL.equals(cmd)) {
            OPERATIONAL_REQUESTS.completeAppInstallConsumed(msg.request);
            AppConduitInstallSession activeInstall = runner.appConduitInstall;
            if (activeInstall != null && activeInstall.isActive()) {
                applyInstallStep(
                        activeInstall,
                        activeInstall.requestCancel(
                                BridgeClock.elapsedRealtime(), System.currentTimeMillis()),
                        remoteCid);
            }
            log("APPCONDUIT INSTALL CANCEL requested; identifiers logged=false.");
        } else {
            handleStartWatchAppInstall(pair, epoch, msg.request, remoteCid);
        }
    }

    void handleAppSyncCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("AppSync command outside active transport");
        }
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        String cmd = msg.request.command();
        if (WatchAppInstallCodec.isProfileCommand(cmd)) {
            handleProfileCommand(pair, epoch, msg.request, remoteCid);
            return;
        }
        if (WatchAppCatalogCodec.isCommand(cmd)) {
            handleCatalogCommand(pair, epoch, msg.request, cmd, remoteCid);
            return;
        }
        if (WeatherCompanionCatalog.COMMAND.equals(cmd)
                || WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND.equals(cmd)) {
            String wireTopic = runner.resolveAppSyncTopic();
            boolean fullCatalog = WeatherCompanionCatalog.COMMAND.equals(cmd);
            runner.counterpartCatalog = fullCatalog
                    ? new WeatherCompanionCatalog(pair)
                    : WeatherCompanionCatalog.calendarOnly(pair);
            byte[] announcement = runner.counterpartCatalog.announce();
            List<AppConduitCatalogSession.OutboundFrame> followUps = List.of();
            try {
                NormalLinkIdsSessionBridge.Output sent =
                        runner.activeIdsBridge.sendCounterpartCatalog(wireTopic, announcement, null);
                String reunionUuid = ModernIdsAppServiceBridge.extractDataSentUuid(sent, wireTopic);
                runner.outputProcessor.processModernIdsOutput(
                        sent, remoteCid,
                        fullCatalog ? "WEATHER COUNTERPART ANNOUNCE" : "CALENDAR COUNTERPART ANNOUNCE");
                runner.flushPendingIdsFrames(remoteCid);
                AppConduitCatalogSession catalog = runner.ensureAppConduitCatalog(pair, epoch);
                followUps = catalog.recordExternalReunionSync(reunionUuid, System.currentTimeMillis());
                if (!followUps.isEmpty()) {
                    sendCatalogFrames(
                            catalog, followUps, null, wireTopic, remoteCid, "APPSYNC INITIAL CATALOG TX");
                }
            } finally {
                HalTransportSession.wipe(announcement);
                for (AppConduitCatalogSession.OutboundFrame followUp : followUps) {
                    followUp.destroy();
                }
            }
        } else if (WeatherCompanionCatalog.DISABLE.equals(cmd)) {
            runner.counterpartCatalog = null;
        } else {
            throw new IllegalArgumentException("Unsupported AppSync counterpart command");
        }
        OPERATIONAL_REQUESTS.counterpartConsumed(msg.request);
    }

    private void handleCatalogCommand(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            String cmd,
            int remoteCid) throws Exception {
        AppConduitCatalogSession catalog = runner.ensureAppConduitCatalog(pair, epoch);
        String wireTopic = runner.resolveAppSyncTopic();
        long nowMs = System.currentTimeMillis();
        if (WatchAppCatalogCodec.COMMAND_REFRESH.equals(cmd)) {
            String phoneDbUuid = runner.counterpartCatalog != null
                    ? runner.counterpartCatalog.databaseUuid()
                    : AppSyncConduitCodec.emptyCatalogDatabaseUuid(pair);
            long phoneDbSeq = runner.counterpartCatalog != null
                    ? runner.counterpartCatalog.sequenceNumber()
                    : 0L;
            AppConduitCatalogSession.RefreshPlan plan =
                    catalog.beginRefresh(phoneDbUuid, phoneDbSeq, request.id(), nowMs);
            try {
                String msgUuid = sendCatalogFrames(
                        catalog, plan.frames(), request.id(), wireTopic,
                        remoteCid, "APPSYNC CATALOG REFRESH TX");
                String trackUuid = msgUuid != null ? msgUuid : plan.coalescedMessageUuid();
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        wireTopic,
                        trackUuid,
                        (int) AppSyncConduitCodec.TYPE_REUNION_SYNC_RESPONSE);
                log("APPSYNC CATALOG REFRESH queued: frames=" + plan.frames().size()
                        + " coalesced=" + (plan.coalescedMessageUuid() != null)
                        + "; app names logged=false.");
            } finally {
                plan.destroy();
            }
        } else if (cmd.startsWith(WatchAppCatalogCodec.COMMAND_UNINSTALL_PREFIX)) {
            String bundleId = WatchAppCatalogCodec.parseUninstallBundleId(cmd);
            AppConduitCatalogSession.OutboundFrame frame =
                    catalog.prepareUninstall(bundleId, request.id(), nowMs);
            try {
                String msgUuid = sendCatalogFrames(
                        catalog, List.of(frame), request.id(), wireTopic,
                        remoteCid, "APPSYNC UNINSTALL TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        wireTopic,
                        msgUuid,
                        (int) AppSyncConduitCodec.TYPE_UNINSTALL_RESPONSE);
                log("APPSYNC UNINSTALL queued: urgent=true; bundleId logged=false.");
            } finally {
                frame.destroy();
            }
        } else if (cmd.startsWith(WatchAppCatalogCodec.COMMAND_INSTALL_SYSTEM_PREFIX)) {
            String bundleId = WatchAppCatalogCodec.parseInstallSystemBundleId(cmd);
            AppConduitCatalogSession.OutboundFrame frame =
                    catalog.prepareInstallSystemApp(bundleId, request.id(), nowMs);
            try {
                String msgUuid = sendCatalogFrames(
                        catalog, List.of(frame), request.id(), wireTopic,
                        remoteCid, "APPSYNC INSTALL SYSTEM TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        wireTopic,
                        msgUuid,
                        (int) AppSyncConduitCodec.TYPE_INSTALL_SYSTEM_APP_RESPONSE);
                log("APPSYNC INSTALL SYSTEM queued: urgent=true; bundleId logged=false.");
            } finally {
                frame.destroy();
            }
        } else {
            throw new IllegalArgumentException("Unsupported AppSync command");
        }
    }

    void handleStartWatchAppInstall(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            int remoteCid) throws Exception {
        WatchAppInstallCodec.StagedFileCommand parsed =
                WatchAppInstallCodec.parseInstallAppCommand(request.command());
        if (runner.appConduitInstall != null && !runner.appConduitInstall.isFinishedPublicly()) {
            throw new IllegalStateException("Watch app installation already in progress");
        }
        if (runner.appConduitInstall != null) {
            boolean wasActive = runner.appConduitInstall.isActive();
            String oldConnectorService = runner.appConduitInstall.connectorService();
            runner.appConduitInstall.destroy();
            runner.appConduitInstall = null;
            if (wasActive && runner.activeIdsBridge != null) {
                try (NormalLinkIdsSessionBridge.Output closedOld =
                             runner.activeIdsBridge.closeDedicatedRawStream(
                                     oldConnectorService, true)) {
                    runner.outputProcessor.processModernIdsOutput(closedOld, remoteCid, "APPCONDUIT RESET OLD");
                    runner.flushPendingIdsFrames(remoteCid);
                }
            }
        }
        Path stagingDir = BridgePaths.files().resolve("app-install-staging");
        Path stagedFile = null;
        AppConduitInstallSession installSession = null;
        try {
            stagedFile = DurableFileIo.resolveSafeStagedFile(
                    stagingDir,
                    parsed.tokenUuid() + ".ipa",
                    1L,
                    WatchAppPackageValidator.MAX_COMPRESSED_IPA_BYTES,
                    "Staged");
            String actualHash = DurableFileIo.computeFileSha256Hex(
                    stagedFile, WatchAppPackageValidator.MAX_COMPRESSED_IPA_BYTES);
            if (!parsed.sha256Hex().equals(actualHash)) {
                throw new WatchAppPackageValidator.ValidationException(
                        "SHA256_MISMATCH", "Staged Watch app digest mismatch");
            }
            WatchAppPackageValidator.InspectionResult inspection =
                    WatchAppPackageValidator.inspect(stagedFile, runner.observedWatchUdid, System.currentTimeMillis());
            IdsServiceConnectorName connectorName =
                    AppConduitInstallSession.connectorNameForService(runner.resolveAppConduitSocketService());
            long initialRev = ++runner.appConduitInstallRevision;
            installSession = new AppConduitInstallSession(
                    pair,
                    epoch,
                    parsed.tokenUuid(),
                    stagedFile,
                    inspection,
                    initialRev,
                    BridgeClock.elapsedRealtime(),
                    System.currentTimeMillis(),
                    connectorName);
            runner.appConduitInstall = installSession;
            OPERATIONAL_REQUESTS.completeAppInstallConsumed(request);
            publishInstall(installSession.snapshot());
            try (NormalLinkIdsSessionBridge.Output opened =
                         runner.activeIdsBridge.openDedicatedRawStream(installSession.connectorName())) {
                runner.outputProcessor.processModernIdsOutput(opened, remoteCid, "APPCONDUIT OPEN TX");
            }
            runner.flushPendingIdsFrames(remoteCid);
            log("APPCONDUIT INSTALL STARTED: watchKit2=" + inspection.watchKit2()
                    + " udidStatus=" + inspection.profileUdidStatus()
                    + " entries=" + inspection.entries().size()
                    + "; bundleId/names logged=false.");
        } catch (Exception validationError) {
            if (validationError instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (installSession != null) {
                if (installSession.revision() > runner.appConduitInstallRevision) {
                    runner.appConduitInstallRevision = installSession.revision();
                }
                installSession.destroy();
                if (runner.appConduitInstall == installSession) {
                    runner.appConduitInstall = null;
                }
                if (runner.activeIdsBridge != null) {
                    try (NormalLinkIdsSessionBridge.Output closed =
                                 runner.activeIdsBridge.closeDedicatedRawStream(
                                         installSession.connectorService(), true)) {
                        runner.outputProcessor.processModernIdsOutput(closed, remoteCid, "APPCONDUIT OPEN ROLLBACK");
                        runner.flushPendingIdsFrames(remoteCid);
                    } catch (Exception ignored) {
                        // Best-effort rollback must not mask the failure snapshot or original error.
                    }
                }
            }
            DurableFileIo.deleteRegularFileWindowsSafe(stagedFile);
            long failedRev = ++runner.appConduitInstallRevision;
            String domain = validationError instanceof WatchAppPackageValidator.ValidationException ve
                    ? ve.errorCode
                    : (installSession != null ? "AppConduit" : "WatchAppPackageValidator");
            WatchAppInstallCodec.InstallSnapshot failed = new WatchAppInstallCodec.InstallSnapshot(
                    WatchAppInstallCodec.VERSION,
                    pair,
                    epoch,
                    failedRev,
                    BridgeCodecSupport.clampEpochMs(System.currentTimeMillis()),
                    parsed.tokenUuid(),
                    null,
                    null,
                    null,
                    WatchAppInstallCodec.State.FAILED,
                    0.0,
                    0L,
                    0L,
                    WatchAppPackageValidator.ProfileUdidStatus.NONE,
                    -1L,
                    domain,
                    null,
                    safeMessage(validationError));
            publishInstall(failed);
            throw validationError;
        }
    }

    void pollCatalog() {
        AppConduitCatalogSession catalog = runner.appConduitCatalog;
        if (catalog != null) {
            catalog.poll(System.currentTimeMillis());
        }
    }

    void pollInstall(int remoteCid) {
        AppConduitInstallSession install = runner.appConduitInstall;
        if (install == null || !install.isActive() || runner.activeIdsBridge == null) {
            return;
        }
        String connectorService = install.connectorService();
        boolean canSendChunk =
                runner.activeIdsBridge.isRawStreamJoined(connectorService)
                        && runner.activeIdsBridge.ertmOutstandingCount() < L2capErtmSession.TARGET_TX_WINDOW - 8
                        && !runner.activeIdsBridge.ertmTransmitBlocked()
                        && runner.activeIdsBridge.deferredIpv6Count() == 0
                        && runner.activeIdsBridge.rawStreamUnacknowledgedSendBytes(connectorService) < 64L * 1024L;
        long unackBytes = runner.activeIdsBridge.rawStreamUnacknowledgedSendBytes(connectorService);
        try {
            applyInstallStep(
                    install,
                    install.poll(BridgeClock.elapsedRealtime(), System.currentTimeMillis(), canSendChunk, unackBytes),
                    remoteCid);
        } catch (Exception err) {
            log("APPCONDUIT INSTALL POLL WARNING: " + safeMessage(err));
        }
    }

    void applyInstallStep(
            AppConduitInstallSession install,
            AppConduitInstallSession.StepOutput step,
            int remoteCid) throws Exception {
        if (step == null) {
            return;
        }
        try (step) {
            if (install == null) {
                return;
            }
            String connectorService = install.connectorService();
            boolean sentAny = false;
            List<byte[]> frames = step.rawFramesToSend();
            try {
                for (byte[] frame : frames) {
                    if (frame.length == 0 || runner.activeIdsBridge == null) {
                        continue;
                    }
                    NormalLinkIdsSessionBridge.Output sent =
                            runner.activeIdsBridge.sendRawStreamBytes(connectorService, frame);
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "APPCONDUIT RAW TX");
                    sentAny = true;
                }
            } finally {
                for (byte[] frame : frames) {
                    HalTransportSession.wipe(frame);
                }
            }
            if (step.snapshotChanged && runner.appConduitInstall == install) {
                WatchAppInstallCodec.InstallSnapshot snap = install.snapshot();
                if (snap.revision() > runner.appConduitInstallRevision) {
                    runner.appConduitInstallRevision = snap.revision();
                }
                publishInstall(snap);
            }
            if ((step.closeChannel || step.abortChannel) && runner.activeIdsBridge != null) {
                NormalLinkIdsSessionBridge.Output closed =
                        runner.activeIdsBridge.closeDedicatedRawStream(
                                connectorService, step.abortChannel);
                runner.outputProcessor.processModernIdsOutput(closed, remoteCid, "APPCONDUIT CLOSE TX");
                sentAny = true;
            }
            if (sentAny) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void publishInstall(WatchAppInstallCodec.InstallSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        byte[] utf8 = null;
        try {
            utf8 = WatchAppInstallCodec.encodeInstallUtf8(snapshot);
            System.out.println(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
            log("APPCONDUIT INSTALL STATE: state=" + snapshot.state()
                    + " rev=" + snapshot.revision()
                    + " progress=" + String.format(Locale.US, "%.2f", snapshot.progress())
                    + " udidStatus=" + snapshot.profileUdidStatus()
                    + "; names/bundleId logged=false.");
        } catch (IllegalArgumentException invalid) {
            log("APPCONDUIT INSTALL publish skipped: snapshot encoding rejected; names logged=false.");
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    void handleProfileCommand(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            int remoteCid) throws Exception {
        AppConduitProfileSession profiles = runner.ensureAppConduitProfiles(pair, epoch);
        String wireTopic = runner.resolveAppSyncTopic();
        String cmd = request.command();
        long nowMono = BridgeClock.elapsedRealtime();
        if (WatchAppInstallCodec.COMMAND_REQUEST_PROFILES.equals(cmd)) {
            AppConduitProfileSession.OutboundFrame frame = profiles.prepareFetch(request.id(), nowMono);
            try {
                String msgUuid = sendProfileFrames(
                        profiles, List.of(frame), request.id(), wireTopic, remoteCid, "APPSYNC PROFILES FETCH TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        wireTopic,
                        msgUuid,
                        (int) AppSyncConduitCodec.TYPE_FETCH_PROFILES_RESPONSE);
                log("APPSYNC PROFILES FETCH queued: urgent=true; profile data logged=false.");
            } finally {
                frame.destroy();
            }
        } else if (cmd.startsWith(WatchAppInstallCodec.COMMAND_INSTALL_PROFILE_PREFIX)) {
            WatchAppInstallCodec.StagedFileCommand parsed =
                    WatchAppInstallCodec.parseInstallProfileCommand(cmd);
            Path stagingDir = BridgePaths.files().resolve("app-install-staging");
            Path stagedFile = null;
            byte[] profileBytes = null;
            try {
                stagedFile = DurableFileIo.resolveSafeStagedFile(
                        stagingDir,
                        parsed.tokenUuid() + ".mobileprovision",
                        1L,
                        AppSyncConduitCodec.MAX_PROFILE_BYTES,
                        "Staged profile");
                profileBytes = DurableFileIo.readFileBytesBounded(
                        stagedFile, 1, AppSyncConduitCodec.MAX_PROFILE_BYTES, "Staged profile file");
                String actualHash = DurableFileIo.computeBytesSha256Hex(profileBytes);
                if (!parsed.sha256Hex().equals(actualHash)) {
                    throw new IllegalArgumentException("Staged provisioning profile digest mismatch");
                }
                AppConduitProfileSession.OutboundFrame frame =
                        profiles.prepareInstall(
                                profileBytes,
                                request.id(),
                                BridgeClock.elapsedRealtime(),
                                System.currentTimeMillis());
                try {
                    String msgUuid = sendProfileFrames(
                            profiles, List.of(frame), request.id(), wireTopic, remoteCid, "APPSYNC PROFILE INSTALL TX");
                    OPERATIONAL_REQUESTS.idsQueued(
                            request,
                            wireTopic,
                            msgUuid,
                            (int) AppSyncConduitCodec.TYPE_INSTALL_PROFILE_RESPONSE);
                    log("APPSYNC PROFILE INSTALL queued: urgent=true; profile data logged=false.");
                } finally {
                    frame.destroy();
                }
            } finally {
                HalTransportSession.wipe(profileBytes);
                DurableFileIo.deleteRegularFileWindowsSafe(stagedFile);
            }
        } else if (cmd.startsWith(WatchAppInstallCodec.COMMAND_REMOVE_PROFILE_PREFIX)) {
            String profileUuid = WatchAppInstallCodec.parseRemoveProfileCommand(cmd);
            AppConduitProfileSession.OutboundFrame frame =
                    profiles.prepareRemove(profileUuid, request.id(), nowMono);
            try {
                String msgUuid = sendProfileFrames(
                        profiles, List.of(frame), request.id(), wireTopic, remoteCid, "APPSYNC PROFILE REMOVE TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        wireTopic,
                        msgUuid,
                        (int) AppSyncConduitCodec.TYPE_REMOVE_PROFILE_RESPONSE);
                log("APPSYNC PROFILE REMOVE queued: urgent=true; profile UUID logged=false.");
            } finally {
                frame.destroy();
            }
        } else {
            throw new IllegalArgumentException("Unsupported AppSync profile command");
        }
    }

    String sendProfileFrames(
            AppConduitProfileSession profiles,
            List<AppConduitProfileSession.OutboundFrame> frames,
            UUID trackedRequestId,
            String wireTopic,
            int remoteCid,
            String label) throws Exception {
        if (!AppSyncConduitCodec.isTopic(wireTopic)) {
            throw new IllegalArgumentException("Invalid AppSyncConduit topic: " + wireTopic);
        }
        String trackedMessageUuid = null;
        boolean sentAny = false;
        try {
            for (AppConduitProfileSession.OutboundFrame frame : frames) {
                byte[] payload = frame.payload();
                try {
                    long nowWall = System.currentTimeMillis();
                    long expiry = AppSyncConduitCodec.expiryForUnixMillis(nowWall, frame.ttlSeconds());
                    NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendAppSyncConduit(
                            wireTopic, true, payload, expiry, true, null);
                    String messageUuid = ModernIdsAppServiceBridge.extractDataSentUuid(sent, wireTopic);
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, label);
                    sentAny = true;
                    profiles.registerSent(frame, messageUuid, BridgeClock.elapsedRealtime());
                    if (trackedRequestId != null && trackedRequestId.equals(frame.requestId)) {
                        trackedMessageUuid = messageUuid;
                    }
                } finally {
                    HalTransportSession.wipe(payload);
                }
            }
            return trackedMessageUuid;
        } finally {
            if (sentAny) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void publishProfiles(WatchAppInstallCodec.ProfilesSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        byte[] utf8 = null;
        try {
            utf8 = WatchAppInstallCodec.encodeProfilesUtf8(snapshot);
            System.out.println(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
            log("APPSYNC PROFILES PUBLISHED: rev=" + snapshot.revision()
                    + " count=" + snapshot.profiles().size()
                    + "; profile names/UUIDs logged=false.");
        } catch (IllegalArgumentException invalid) {
            log("APPSYNC PROFILES publish skipped: snapshot encoding rejected; names logged=false.");
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    String sendCatalogFrames(
            AppConduitCatalogSession catalog,
            List<AppConduitCatalogSession.OutboundFrame> frames,
            UUID trackedRequestId,
            String wireTopic,
            int remoteCid,
            String label) throws Exception {
        if (!AppSyncConduitCodec.isTopic(wireTopic)) {
            throw new IllegalArgumentException("Invalid AppSyncConduit topic: " + wireTopic);
        }
        String trackedMessageUuid = null;
        boolean sentAny = false;
        try {
            for (int index = 0; index < frames.size(); index++) {
                AppConduitCatalogSession.OutboundFrame frame = frames.get(index);
                byte[] payload = frame.payload();
                boolean registered = false;
                try {
                    long nowMs = System.currentTimeMillis();
                    long expiry = frame.expectReply()
                            ? AppSyncConduitCodec.expiryForUnixMillis(nowMs, frame.ttlSeconds())
                            : 0L;
                    NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendAppSyncConduit(
                            wireTopic, frame.urgent(), payload, expiry, frame.expectReply(), null);
                    String messageUuid = ModernIdsAppServiceBridge.extractDataSentUuid(sent, wireTopic);
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, label);
                    sentAny = true;
                    if (messageUuid != null) {
                        catalog.registerSent(frame, messageUuid, nowMs);
                        registered = true;
                        if (trackedRequestId != null && trackedRequestId.equals(frame.requestId())) {
                            trackedMessageUuid = messageUuid;
                        }
                    } else {
                        catalog.rollbackFailedSend(frame);
                    }
                } catch (Exception failure) {
                    if (!registered) {
                        catalog.rollbackFailedSend(frame);
                    }
                    for (int remaining = index + 1; remaining < frames.size(); remaining++) {
                        catalog.rollbackFailedSend(frames.get(remaining));
                    }
                    throw failure;
                } finally {
                    HalTransportSession.wipe(payload);
                }
            }
        } finally {
            if (sentAny) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
        return trackedMessageUuid;
    }
}
