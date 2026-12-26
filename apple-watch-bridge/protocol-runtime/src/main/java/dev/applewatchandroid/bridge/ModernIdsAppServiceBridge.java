package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import static dev.applewatchandroid.bridge.ProtocolHost.*;


/** Outbound/inbound IDS application services: Wi-Fi, Health, ClockFace, Pigment/Monogram, FindMy, OTA, Sysdiagnose. */
final class ModernIdsAppServiceBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    /** WatchOS 10 peers (max <= 21) use resumable image transfers and may alias session replies. */
    boolean usesCompatibility21Bulletins() {
        Integer observed = runner.activeIdsBridge != null
                ? runner.activeIdsBridge.observedPeerMaxPairingVersion()
                : null;
        if ((observed == null || observed <= 0) && session.activePairingSessionRecord != null) {
            observed = session.activePairingSessionRecord.observedPeerMaximum();
        }
        if (observed != null && observed > 0) {
            return observed <= 21;
        }
        return session.companionProfile().usesCompatibility21Bulletins();
    }

    ModernIdsAppServiceBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void processNowPlaying(NowPlayingSession.Output output, int remoteCid) throws Exception {
        for (byte[] dictionary : output.dictionaries()) {
            try (var sent = runner.activeIdsBridge.sendApplicationDictionary(NowPlayingCodec.TOPIC, dictionary)) {
                runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "NOW PLAYING TX");
            } finally { HalTransportSession.wipe(dictionary); }
        }
        for (byte[] control : output.controls()) {
            byte[] frame = null;
            try (var event = new BridgeApplicationEventCodec.Event(NowPlayingCodec.TOPIC, 1, false, control)) {
                frame = BridgeApplicationEventCodec.encode(event);
                System.out.println(BridgeApplicationEventCodec.PREFIX + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                System.out.flush();
            } finally { HalTransportSession.wipe(frame); HalTransportSession.wipe(control); }
        }
        runner.flushPendingIdsFrames(remoteCid);
        log("NOW PLAYING native: sent=" + output.dictionaries().size() + " controls=" + output.controls().size()
                + " receivedTypes=" + output.receivedTypes() + " last=" + runner.nowPlaying.describeLastMessage() + "; metadata logged=false.");
    }

    void pollInitialWifiSync(int remoteCid) {
        if (session.stopRequested.get() || session.operationalPairingId != null || runner.activeIdsBridge == null
                || session.postCommit.activePostCommitCoordinator == null || session.activePairingSessionRecord == null) return;
        var setup = session.postCommit.activePostCommitCoordinator.snapshot();
        var context = new InitialWifiSyncWorker.Context(UUID.fromString(session.activePairingSessionRecord.nrUuid()),
                setup.generation, setup.activationConfirmed
                    && session.activePairingSessionRecord.state().wireValue() >= PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED.wireValue(),
                setup.initialSyncPrepared && setup.pbBridgeNormalSent && setup.languageAndLocaleComplete,
                runner.modernIdsReady && session.connectionHandle != -1, false);
        long now = BridgeClock.elapsedRealtime();
        if (runner.initialWifiSync.request(context, now)) {
            log("WIFI SETUP AUTO: reading current validated phone network asynchronously; attempt="
                    + runner.initialWifiSync.attempts() + "; credentials logged=false.");
        }
        if (runner.activeIdsBridge.hasPendingApplicationFrames() || runner.activeIdsBridge.hasDeferredIpv6()) return;
        byte[] archive = runner.initialWifiSync.take(context, now);
        if (archive != null) {
            try {
                NormalLinkIdsSessionBridge.Output output = runner.activeIdsBridge.sendApplicationData(WifiNetworkSyncCodec.TOPIC, archive);
                try (output) {
                    for (var event : output.idsEvents()) {
                        if (event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                                && WifiNetworkSyncCodec.TOPIC.equals(event.topic)) runner.initialWifiMessageUuid = event.messageUuid;
                    }
                    if (runner.initialWifiMessageUuid == null) throw new IllegalStateException("No initial Wi-Fi IDS message allocated");
                    runner.initialWifiSync.sent();
                    log("WIFI SETUP AUTO IDS QUEUED: current validated Wi-Fi network, V2 ADD; Watch apply unconfirmed; credentials logged=false.");
                    runner.outputProcessor.processModernIdsOutput(output, remoteCid, "WIFI SETUP AUTO TX");
                    runner.flushPendingIdsFrames(remoteCid);
                }
            } catch (Exception failure) {
                runner.initialWifiSync.failed();
                log("WIFI SETUP AUTO unavailable: delivery failed; manual retry remains available after connection; credentials logged=false.");
            } finally { HalTransportSession.wipe(archive); }
        }
        if (!runner.initialWifiUnavailableLogged && runner.initialWifiSync.phase() == InitialWifiSyncWorker.Phase.UNAVAILABLE) {
            runner.initialWifiUnavailableLogged = true;
            log("WIFI SETUP AUTO unavailable: no supported validated current network or delivery failed; setup continues; credentials logged=false.");
        }
    }

    private OutboundAppMessage pollNextOutboundAppMessage() {
        OutboundAppMessage priority = session.priorityOutboundAppMessages.poll();
        return priority != null ? priority : session.outboundAppMessages.poll();
    }

    void queuePrioritySequenceAck(String topic, byte[] acknowledgement) {
        OutboundAppMessage ack = new OutboundAppMessage(
                topic, BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE, acknowledgement);
        if (session.priorityOutboundAppMessages.offer(ack)) return;
        OutboundAppMessage victim = null;
        for (OutboundAppMessage existing : session.priorityOutboundAppMessages) {
            if (topic.equals(existing.topic)) {
                victim = existing;
                break;
            }
        }
        if (victim == null) victim = session.priorityOutboundAppMessages.poll();
        else session.priorityOutboundAppMessages.remove(victim);
        if (victim != null) HalTransportSession.wipe(victim.payload);
        if (!session.priorityOutboundAppMessages.offer(ack)) {
            HalTransportSession.wipe(ack.payload);
            log("BULLETIN SESSION ACK rejected: priority queue full.");
        }
    }

    void drainOutboundAppMessages(int remoteCid) {
        OPERATIONAL_REQUESTS.expire(BridgeClock.elapsedRealtime());
        runner.callRelay.poll(remoteCid);
        drainPhonePingReplies(remoteCid);
        advanceClockFaceDelta(remoteCid);
        drainPendingFaceSelect(remoteCid);
        if (runner.activeIdsBridge == null
                || (session.priorityOutboundAppMessages.isEmpty() && session.outboundAppMessages.isEmpty())) {
            return;
        }
        OutboundAppMessage msg;
        while ((msg = pollNextOutboundAppMessage()) != null) {
            byte[] preparedBulletin = null;
            byte[] preparedPing = null;
            byte[] preparedFace = null;
            byte[] preparedWifi = null;
            byte[] preparedPigments = null;
            byte[] preparedMonogram = null;
            byte[] preparedUpdate = null;
            boolean retained=false;
            try {
                if(msg.health!=null) {
                    if(BridgeClock.elapsedRealtime()>=msg.health.deadline()) {
                        publishHealthSendStatus(msg.health,BridgeCommandCodec.Stage.EXPIRED);continue;
                    }
                    if(session.activePairingSessionRecord==null || session.operationalPairingId==null || !runner.operationalSnapshotPublished) {
                        throw new IllegalArgumentException("No activated Health sender context");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord,session.operationalPairingId);
                    String healthLocalIdsId = session.activePairingSessionRecord.localIdsDeviceUuid();
                    String healthPeerIdsId = session.activePairingSessionRecord.peerIdsDeviceId();
                    if (healthLocalIdsId == null || healthLocalIdsId.isBlank()
                            || healthPeerIdsId == null || healthPeerIdsId.isBlank()) {
                        throw new IllegalArgumentException("No activated Health endpoint identity");
                    }
                    msg.health.requireContext(UUID.fromString(session.operationalPairingId),
                            UUID.fromString(healthLocalIdsId),
                            UUID.fromString(healthPeerIdsId),runner.clockFaceObservationEpoch,BridgeClock.elapsedRealtime());
                    if(runner.idsDeviceInfoExchange==null || !runner.idsDeviceInfoExchange.ready()) {
                        retained=session.outboundAppMessages.offer(msg);
                        if(retained)return;
                        publishHealthSendStatus(msg.health,BridgeCommandCodec.Stage.REJECTED);continue;
                    }
                }
                if (msg.request != null && !OPERATIONAL_REQUESTS.canSend(msg.request, BridgeClock.elapsedRealtime())) continue;
                if (msg.request != null && NowPlayingCodec.TOPIC.equals(msg.topic)) {
                    if (!runner.operationalSnapshotPublished || session.activePairingSessionRecord == null
                            || !msg.request.epoch().equals(runner.clockFaceObservationEpoch))
                        throw new IllegalArgumentException("Media outside active transport");
                    if (runner.nowPlaying == null) {
                        runner.nowPlaying = new NowPlayingSession(UUID.fromString(session.activePairingSessionRecord.localIdsDeviceUuid()),
                                msg.request.epoch(), session.companionProfile());
                        processNowPlaying(runner.nowPlaying.start(), remoteCid);
                    }
                    var result = msg.request.command().startsWith(NowPlayingCodec.SNAPSHOT)
                            ? runner.nowPlaying.update(NowPlayingCodec.State.decode(msg.payload))
                            : runner.nowPlaying.result(msg.payload, BridgeClock.elapsedRealtime());
                    processNowPlaying(result, remoteCid);
                    OPERATIONAL_REQUESTS.mediaConsumed(msg.request);
                    continue;
                }
                if (msg.request != null
                        && IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE.equals(msg.topic)
                        && WatchAppInstallCodec.isAppInstallCommand(msg.request.command())) {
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
                        if (runner.appConduitInstall != null && runner.appConduitInstall.isActive()) {
                            applyAppConduitInstallStep(
                                    runner.appConduitInstall.requestCancel(
                                            BridgeClock.elapsedRealtime(), System.currentTimeMillis()),
                                    remoteCid);
                        }
                        log("APPCONDUIT INSTALL CANCEL requested; identifiers logged=false.");
                    } else {
                        handleStartWatchAppInstall(pair, epoch, msg.request, remoteCid);
                    }
                    continue;
                }
                if (msg.request != null && AppSyncConduitCodec.TOPIC.equals(msg.topic)) {
                    if (!runner.operationalSnapshotPublished || session.operationalPairingId == null
                            || runner.clockFaceObservationEpoch == null
                            || !msg.request.epoch().equals(runner.clockFaceObservationEpoch))
                        throw new IllegalArgumentException("AppSync command outside active transport");
                    UUID pair = UUID.fromString(session.operationalPairingId);
                    UUID epoch = runner.clockFaceObservationEpoch;
                    String cmd = msg.request.command();
                    if (WatchAppInstallCodec.isProfileCommand(cmd)) {
                        handleAppConduitProfileCommand(pair, epoch, msg.request, remoteCid);
                        continue;
                    }
                    if (WatchAppCatalogCodec.isCommand(cmd)) {
                        AppConduitCatalogSession catalog = runner.ensureAppConduitCatalog(pair, epoch);
                        long nowMs = System.currentTimeMillis();
                        if (WatchAppCatalogCodec.COMMAND_REFRESH.equals(cmd)) {
                            String phoneDbUuid = runner.counterpartCatalog != null
                                    ? runner.counterpartCatalog.databaseUuid()
                                    : AppSyncConduitCodec.emptyCatalogDatabaseUuid(pair);
                            long phoneDbSeq = runner.counterpartCatalog != null
                                    ? runner.counterpartCatalog.sequenceNumber()
                                    : 0L;
                            AppConduitCatalogSession.RefreshPlan plan =
                                    catalog.beginRefresh(phoneDbUuid, phoneDbSeq, msg.request.id(), nowMs);
                            try {
                                String msgUuid = sendAppConduitFrames(
                                        catalog, plan.frames(), msg.request.id(), remoteCid, "APPSYNC CATALOG REFRESH TX");
                                String trackUuid = msgUuid != null ? msgUuid : plan.coalescedMessageUuid();
                                OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        AppSyncConduitCodec.TOPIC,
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
                                    catalog.prepareUninstall(bundleId, msg.request.id(), nowMs);
                            try {
                                String msgUuid = sendAppConduitFrames(
                                        catalog, List.of(frame), msg.request.id(), remoteCid, "APPSYNC UNINSTALL TX");
                                OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        AppSyncConduitCodec.TOPIC,
                                        msgUuid,
                                        (int) AppSyncConduitCodec.TYPE_UNINSTALL_RESPONSE);
                                log("APPSYNC UNINSTALL queued: urgent=true; bundleId logged=false.");
                            } finally {
                                frame.destroy();
                            }
                        } else if (cmd.startsWith(WatchAppCatalogCodec.COMMAND_INSTALL_SYSTEM_PREFIX)) {
                            String bundleId = WatchAppCatalogCodec.parseInstallSystemBundleId(cmd);
                            AppConduitCatalogSession.OutboundFrame frame =
                                    catalog.prepareInstallSystemApp(bundleId, msg.request.id(), nowMs);
                            try {
                                String msgUuid = sendAppConduitFrames(
                                        catalog, List.of(frame), msg.request.id(), remoteCid, "APPSYNC INSTALL SYSTEM TX");
                                OPERATIONAL_REQUESTS.idsQueued(
                                        msg.request,
                                        AppSyncConduitCodec.TOPIC,
                                        msgUuid,
                                        (int) AppSyncConduitCodec.TYPE_INSTALL_SYSTEM_APP_RESPONSE);
                                log("APPSYNC INSTALL SYSTEM queued: urgent=true; bundleId logged=false.");
                            } finally {
                                frame.destroy();
                            }
                        } else {
                            throw new IllegalArgumentException("Unsupported AppSync command");
                        }
                        continue;
                    }
                    if (WeatherCompanionCatalog.COMMAND.equals(cmd)) {
                        runner.counterpartCatalog = new WeatherCompanionCatalog(pair);
                        byte[] announcement = runner.counterpartCatalog.announce();
                        List<AppConduitCatalogSession.OutboundFrame> followUps = List.of();
                        try {
                            NormalLinkIdsSessionBridge.Output sent =
                                    runner.activeIdsBridge.sendCounterpartCatalog(announcement, null);
                            String reunionUuid = extractDataSentUuid(sent, AppSyncConduitCodec.TOPIC);
                            runner.outputProcessor.processModernIdsOutput(
                                    sent, remoteCid, "WEATHER COUNTERPART ANNOUNCE");
                            runner.flushPendingIdsFrames(remoteCid);
                            AppConduitCatalogSession catalog = runner.ensureAppConduitCatalog(pair, epoch);
                            followUps = catalog.recordExternalReunionSync(reunionUuid, System.currentTimeMillis());
                            if (!followUps.isEmpty()) {
                                sendAppConduitFrames(catalog, followUps, null, remoteCid, "APPSYNC INITIAL CATALOG TX");
                            }
                        } finally {
                            HalTransportSession.wipe(announcement);
                            for (AppConduitCatalogSession.OutboundFrame followUp : followUps) {
                                followUp.destroy();
                            }
                        }
                    } else {
                        runner.counterpartCatalog = null;
                    }
                    OPERATIONAL_REQUESTS.counterpartConsumed(msg.request);
                    continue;
                }
                if (msg.request != null
                        && NanoSystemSettingsDiagnostics.TOPIC.equals(msg.topic)
                        && WatchStorageCodec.isCommand(msg.request.command())) {
                    if (!runner.operationalSnapshotPublished
                            || session.activePairingSessionRecord == null
                            || session.operationalPairingId == null
                            || runner.clockFaceObservationEpoch == null
                            || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
                        throw new IllegalArgumentException("Watch storage command outside active transport");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(
                            session.activePairingSessionRecord, session.operationalPairingId);
                    UUID pair = UUID.fromString(session.operationalPairingId);
                    UUID epoch = runner.clockFaceObservationEpoch;
                    WatchStorageSession storage = runner.ensureWatchStorageSession(pair, epoch);
                    String cmd = msg.request.command();
                    long elapsedMs = BridgeClock.elapsedRealtime();
                    if (WatchStorageCodec.COMMAND_REFRESH.equals(cmd)) {
                        WatchStorageSession.RefreshPlan plan = storage.prepareRefresh(msg.request.id(), elapsedMs);
                        if (!plan.shouldSend()) {
                            OPERATIONAL_REQUESTS.idsQueued(
                                    msg.request,
                                    NanoSystemSettingsDiagnostics.TOPIC,
                                    plan.coalescedMessageUuid(),
                                    NanoSystemSettingsDiagnostics.USAGE_RESPONSE);
                            log("WATCH STORAGE REFRESH coalesced onto in-flight NSSUsage scan; app names logged=false.");
                        } else {
                            sendWatchStorageProtobuf(
                                    storage,
                                    WatchStorageSession.Kind.USAGE_REQUEST,
                                    new byte[0],
                                    msg.request,
                                    null,
                                    remoteCid,
                                    "WATCH STORAGE REFRESH TX");
                            log("WATCH STORAGE REFRESH queued: NSS type=1 empty; app names logged=false.");
                        }
                    } else if (cmd.startsWith(WatchStorageCodec.COMMAND_PURGE_PREFIX)) {
                        String bundleId = WatchStorageCodec.parsePurgeBundleId(cmd);
                        byte[] purgePayload = storage.preparePurge(bundleId, elapsedMs);
                        try {
                            sendWatchStorageProtobuf(
                                    storage,
                                    WatchStorageSession.Kind.PURGE_BUNDLE,
                                    purgePayload,
                                    msg.request,
                                    bundleId,
                                    remoteCid,
                                    "WATCH STORAGE PURGE TX");
                            log("WATCH STORAGE PURGE queued: NSS type=3; bundleId logged=false.");
                        } finally {
                            HalTransportSession.wipe(purgePayload);
                        }
                    } else {
                        throw new IllegalArgumentException("Unsupported Watch storage command");
                    }
                    continue;
                }
                if (msg.request != null
                        && IdsApplicationRoute.PREFERENCE_SYNC_SERVICE.equals(msg.topic)
                        && WatchAppPreferencesCodec.isCommand(msg.request.command())) {
                    if (!runner.operationalSnapshotPublished
                            || session.activePairingSessionRecord == null
                            || session.operationalPairingId == null
                            || runner.clockFaceObservationEpoch == null
                            || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
                        throw new IllegalArgumentException("Watch app preferences command outside active transport");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(
                            session.activePairingSessionRecord, session.operationalPairingId);
                    UUID pair = UUID.fromString(session.operationalPairingId);
                    WatchAppPreferencesCodec.UpdateDelta delta =
                            WatchAppPreferencesCodec.parseUpdateCommand(msg.request.command());
                    WatchAppPreferencesMirror mirror = appPreferencesMirror(pair);
                    boolean processed = false;
                    try (WatchAppPreferencesMirror.StagedUpdate staged =
                                 mirror.stageUpdate(delta, runner.clockFaceObservationEpoch, System.currentTimeMillis())) {
                        byte[] payload = staged.npsProtobufPayload();
                        NormalLinkIdsSessionBridge.Output out;
                        try {
                            out = runner.activeIdsBridge.sendApplicationProtobuf(
                                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                                    payload);
                        } finally {
                            HalTransportSession.wipe(payload);
                        }
                        String messageUuid;
                        try {
                            messageUuid = extractProtobufSentUuid(
                                    out,
                                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
                            if (messageUuid == null) {
                                throw new IllegalStateException("Watch app preferences protobuf had no IDS message UUID");
                            }
                        } catch (RuntimeException earlyFailure) {
                            out.close();
                            throw earlyFailure;
                        }
                        runner.outputProcessor.processModernIdsOutput(out, remoteCid, "WATCH APP PREFS TX");
                        processed = true;
                        OPERATIONAL_REQUESTS.idsQueued(
                                msg.request,
                                IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                                messageUuid,
                                OperationalRequestTracker.TERMINAL_AT_APP_ACK);
                        try {
                            mirror.commitStagedUpdate(staged);
                            publishAppPreferencesMirror();
                        } catch (IOException localPersistFailure) {
                            log("WATCH APP PREFS mirror commit/publish warning; IDS request remains queued; values logged=false.");
                        }
                        log("WATCH APP PREFS TX queued: kind=" + delta.kind() + "; values logged=false.");
                    } finally {
                        if (processed) {
                            runner.flushPendingIdsFrames(remoteCid);
                        }
                    }
                    continue;
                }
                if (msg.request != null && CallRelayCodec.TOPIC.equals(msg.topic)) {
                    runner.callRelay.snapshot(msg.request, msg.payload, remoteCid);
                    continue;
                }
                if (msg.request != null && ClockFaceDeltaCommand.matches(msg.request.command())) {
                    if (maybeParkFaceSelect(msg.request)) continue;
                    beginClockFaceDelta(msg.request, remoteCid);
                    continue;
                }
                if (NativeAutoUnlockWire.topic(msg.topic) && (msg.request == null
                        || !runner.operationalSnapshotPublished || !session.watchUnlock.encrypted()
                        || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)))
                    throw new IllegalStateException("Inactive Watch unlock channel");
                byte[] outgoingPayload = msg.payload;
                if (SoftwareUpdateCodec.TOPIC.equals(msg.topic)) {
                    if (!runner.operationalSnapshotPublished || runner.softwareUpdate == null || session.activePairingSessionRecord == null)
                        throw new IllegalStateException("No authenticated update session");
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord, session.operationalPairingId);
                    if (msg.request != null && !msg.request.epoch().equals(runner.clockFaceObservationEpoch))
                        throw new IllegalArgumentException("Update session changed");
                    String updateCommand = new String(msg.payload, java.nio.charset.StandardCharsets.US_ASCII);
                    preparedUpdate = runner.softwareUpdate.prepare(updateCommand, System.currentTimeMillis());
                    outgoingPayload = preparedUpdate;
                }
                if (msg.request != null && MonogramPreferenceCommand.matches(msg.request.command())) {
                    if (session.activePairingSessionRecord == null || session.operationalPairingId == null || !runner.operationalSnapshotPublished)
                        throw new IllegalArgumentException("No activated monogram sender context");
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord, session.operationalPairingId);
                    if (!msg.request.epoch().equals(runner.clockFaceObservationEpoch)) throw new IllegalArgumentException("Monogram session changed");
                    preparedMonogram = monogramMirror(UUID.fromString(session.operationalPairingId)).prepare(
                        MonogramPreferenceCommand.parse(msg.request.command()), runner.clockFaceObservationEpoch,
                        msg.request.id(), System.currentTimeMillis());
                    outgoingPayload = preparedMonogram;
                    publishMonogramMirror();
                    if (!OPERATIONAL_REQUESTS.canSend(msg.request, BridgeClock.elapsedRealtime())) continue;
                }
                if (msg.request != null && PigmentPreferenceCommand.matches(msg.request.command())) {
                    if (session.activePairingSessionRecord == null || session.operationalPairingId == null || !runner.operationalSnapshotPublished) {
                        throw new IllegalArgumentException("No activated pigment sender context");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord, session.operationalPairingId);
                    UUID pair = UUID.fromString(session.operationalPairingId);
                    if (!msg.request.epoch().equals(runner.clockFaceObservationEpoch)) throw new IllegalArgumentException("Pigment session changed");
                    if (!OPERATIONAL_REQUESTS.canSend(msg.request, BridgeClock.elapsedRealtime())) continue;
                    preparedPigments = pigmentMirror().prepare(
                            PigmentPreferenceCommand.parse(msg.request.command()), runner.clockFaceObservationEpoch,
                            msg.request.id(), System.currentTimeMillis());
                    outgoingPayload = preparedPigments;
                    publishPigmentMirror();
                    if (!OPERATIONAL_REQUESTS.canSend(msg.request, BridgeClock.elapsedRealtime())) continue;
                }
                boolean rebootRequest = msg.request != null
                        && NativeWatchReboot.COMMAND.equals(msg.request.command());
                if (rebootRequest) {
                    if (session.activePairingSessionRecord == null || session.operationalPairingId == null
                            || !runner.operationalSnapshotPublished) {
                        throw new IllegalStateException("No activated operational reboot context");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord, session.operationalPairingId);
                    runner.watchReboot.begin(true, runner.clockFaceDelta != null && !runner.clockFaceDelta.terminal());
                    log("WATCH REBOOT TX: native NSS type=19 empty; ordinary reboot; no erase/setup; no automatic retry; completion unverified.");
                }
                if (msg.request != null && WifiNetworkSyncCodec.COMMAND.equals(msg.request.command())) {
                    if (session.activePairingSessionRecord == null || session.operationalPairingId == null || !runner.operationalSnapshotPublished) {
                        throw new IllegalArgumentException("No activated Wi-Fi sender context");
                    }
                    OperationalSessionPolicy.requireMatchingActivatedPair(session.activePairingSessionRecord, session.operationalPairingId);
                    preparedWifi = RootWifiNetworkReader.currentArchive();
                    if (!OPERATIONAL_REQUESTS.canSend(msg.request, BridgeClock.elapsedRealtime())) continue;
                    outgoingPayload = preparedWifi;
                    log("WIFI SYNC TX: current validated Wi-Fi network; V2 ADD only; credentials logged=false; Watch apply unconfirmed.");
                }
                boolean faceRequest = msg.request != null && msg.request.command().equals("REQUEST_FACE_COLLECTION");
                if (faceRequest) {
                    if (runner.clockFaceDelta != null && !runner.clockFaceDelta.terminal()) throw new IllegalStateException("Native face delta is busy");
                    if (session.activePairingSessionRecord == null) throw new IllegalStateException("No durable clockface pair");
                    byte[] header = clockFaceClient().reserveHeader(System.currentTimeMillis(), true);
                    try {
                        String unfinished = clockFaceReceiver().unfinishedSessionForRecovery();
                        preparedFace = ClockFaceSyncHeaderCodec.fullRequest(header, unfinished);
                        log("CLOCKFACE COLLECTION REQUEST: knownUnfinishedSession=" + (unfinished != null)
                                + "; native synchronization cancellation only, Watch data retained.");
                    }
                    finally { HalTransportSession.wipe(header); }
                    outgoingPayload = preparedFace;
                }
                if (!msg.dataFrame && IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(msg.topic)) {
                    if (!runner.findMySession.canQueue(BridgeClock.elapsedRealtime())) {
                        if (msg.request != null) OPERATIONAL_REQUESTS.failed(msg.request);
                        log("FIND MY LOCAL TX REJECTED: bounded reply window full; not sent.");
                        continue;
                    }
                    FindMyLocalDeviceCodec.requireSoundType(msg.protobufType);
                    preparedPing = new FindMyLocalDeviceCodec.PlaySoundRequest(
                            System.currentTimeMillis() / 1000.0, null).encode();
                    outgoingPayload = preparedPing;
                }
                if (!msg.dataFrame && IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(msg.topic)) {
                    try (var image = msg.protobufType == BulletinDistributorCodec.TYPE_ADD_BULLETIN
                            ? BulletinDistributorCodec.prepareImageTransfer(msg.payload, runner.bulletinTransport,
                                    usesCompatibility21Bulletins()) : null) {
                        if (image != null) {
                            runner.outputProcessor.processModernIdsOutput(runner.activeIdsBridge.sendBulletinImageResource(image.resource()),
                                    remoteCid, "BULLETIN IMAGE RESOURCE TX");
                            runner.flushPendingIdsFrames(remoteCid);
                        }
                        preparedBulletin = runner.bulletinTransport.wrap(image == null ? msg.payload : image.request());
                    }
                    outgoingPayload = preparedBulletin;
                }
                if (!msg.dataFrame && IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(msg.topic)) {
                    preparedBulletin = runner.bulletinSettingsTransport.wrap(msg.payload);
                    outgoingPayload = preparedBulletin;
                }
                log(String.format(
                        Locale.US,
                        "[OUTBOUND APP TX] sending topic=%s type=%d len=%d",
                        msg.topic,
                        msg.protobufType,
                        outgoingPayload != null ? outgoingPayload.length : 0));
                NormalLinkIdsSessionBridge.Output out =
                        msg.health!=null ? runner.activeIdsBridge.sendHealthSyncRequest(outgoingPayload,msg.health.message())
                                : preparedUpdate != null ? runner.activeIdsBridge.sendSoftwareUpdateRequest(outgoingPayload)
                                : rebootRequest ? runner.activeIdsBridge.sendWatchReboot()
                                : faceRequest ? runner.activeIdsBridge.sendClockFaceCollectionRequest(outgoingPayload)
                                : NativeCallHistorySyncCodec.TOPIC.equals(msg.topic) || IdsApplicationRoute.isSmsTopic(msg.topic)
                                    ? runner.activeIdsBridge.sendApplicationDictionary(msg.topic, outgoingPayload)
                                : msg.dataFrame ? runner.activeIdsBridge.sendApplicationData(msg.topic, outgoingPayload)
                                : runner.activeIdsBridge.sendApplicationProtobuf(
                                msg.topic,
                                msg.protobufType,
                                outgoingPayload);
                if (preparedUpdate != null) {
                    for (var event : out.idsEvents()) {
                        if (event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                                && SoftwareUpdateCodec.TOPIC.equals(event.topic))
                            runner.softwareUpdate.queued(event.messageUuid, preparedUpdate);
                    }
                    publishSoftwareUpdate();
                }
                if(msg.health!=null) {
                    boolean allocated=false;
                    for(var event:out.idsEvents()) {
                        if(event.type==IdsModernSessionCoordinator.EventType.DATA_SENT
                                && IdsApplicationRoute.HEALTH_SYNC_SERVICE.equals(event.topic)
                                && msg.health.message().equals(UUID.fromString(event.messageUuid))) { allocated=true;break; }
                    }
                    if(!allocated)throw new IllegalStateException("Health IDS UUID not allocated");
                    publishHealthSendStatus(msg.health,BridgeCommandCodec.Stage.IDS_QUEUED);
                    log("HEALTH SEND IDS queued: encrypted native request; ciphertext only; samples/anchors not committed.");
                }
                if (msg.request != null) {
                    String messageUuid = null;
                    for (IdsModernSessionCoordinator.SessionEvent event : out.idsEvents()) {
                        if (msg.topic.equals(event.topic)
                                && (msg.dataFrame && event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                                || event.type == IdsModernSessionCoordinator.EventType.PROTOBUF_SENT
                                && event.protobufType == msg.protobufType)) {
                            messageUuid = event.messageUuid;
                            break;
                        }
                    }
                    OPERATIONAL_REQUESTS.idsQueued(msg.request, msg.topic, messageUuid,
                            msg.request.command().equals("REQUEST_REGISTRY")
                                    ? NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                                    : msg.request.command().equals("REQUEST_DEVICE_ABOUT")
                                    ? NanoSystemSettingsDiagnostics.ABOUT_RESPONSE
                                    : msg.request.command().equals(SysdiagnoseArchiveInventory.COMMAND)
                                    ? SysdiagnoseArchiveInventory.LIST_RESULT
                                    : msg.request.command().equals("PING_WATCH")
                                    ? FindMyLocalDeviceCodec.TYPE_PLAY_SOUND
                                    : NativeAddressBookSyncCodec.TOPIC.equals(msg.topic) ? 0
                                    : NativeTimerIntentCodec.TOPIC.equals(msg.topic) ? NativeTimerIntentCodec.RESPONSE_TYPE
                                    : faceRequest ? ClockFaceSyncHeaderCodec.FULL_REQUEST
                                    : (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(msg.topic)
                                            || IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(msg.topic)
                                            || NativeCallHistorySyncCodec.TOPIC.equals(msg.topic)
                                            || IdsApplicationRoute.isSmsTopic(msg.topic)
                                            || NativeAutoUnlockWire.terminalAtAppAck(msg.topic, msg.protobufType)
                                            || msg.request.command().startsWith(NativeWorldClockCodec.COMMAND)
                                            || msg.request.command().startsWith(WatchSettingsCodec.COMMAND_PREFIX))
                                    ? OperationalRequestTracker.TERMINAL_AT_APP_ACK : -1);
                }
                runner.outputProcessor.processModernIdsOutput(
                        out,
                        remoteCid,
                        "NORMAL OUTBOUND APP TX");
                runner.flushPendingIdsFrames(remoteCid);
            } catch (Exception err) {
                if(msg.health!=null)publishHealthSendStatus(msg.health,BridgeCommandCodec.Stage.FAILED);
                if (msg.request != null) OPERATIONAL_REQUESTS.failed(msg.request);
                log("[OUTBOUND APP TX ERROR] failed to send " + msg.topic + ": " + err.getMessage());
            } finally {
                HalTransportSession.wipe(preparedBulletin);
                HalTransportSession.wipe(preparedPing);
                HalTransportSession.wipe(preparedFace);
                HalTransportSession.wipe(preparedWifi);
                HalTransportSession.wipe(preparedPigments);
                HalTransportSession.wipe(preparedMonogram);
                HalTransportSession.wipe(preparedUpdate);
                if(!retained)HalTransportSession.wipe(msg.payload);
            }
        }
    }

    static String extractDataSentUuid(NormalLinkIdsSessionBridge.Output sent, String topic) {
        if (sent == null || topic == null) {
            return null;
        }
        for (IdsModernSessionCoordinator.SessionEvent event : sent.idsEvents()) {
            if (event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                    && topic.equals(event.topic)
                    && event.messageUuid != null
                    && !event.messageUuid.isEmpty()) {
                return event.messageUuid;
            }
        }
        return null;
    }

    static String extractProtobufSentUuid(
            NormalLinkIdsSessionBridge.Output sent,
            String topic,
            int protobufType) {
        if (sent == null || topic == null) {
            return null;
        }
        for (IdsModernSessionCoordinator.SessionEvent event : sent.idsEvents()) {
            if (event.type == IdsModernSessionCoordinator.EventType.PROTOBUF_SENT
                    && topic.equals(event.topic)
                    && event.protobufType == protobufType
                    && event.messageUuid != null
                    && !event.messageUuid.isEmpty()) {
                return event.messageUuid;
            }
        }
        return null;
    }

    void sendWatchStorageProtobuf(
            WatchStorageSession storage,
            WatchStorageSession.Kind kind,
            byte[] payload,
            BridgeCommandCodec.Request request,
            String bundleId,
            int remoteCid,
            String label) throws Exception {
        int expectedType = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST
                : NanoSystemSettingsDiagnostics.USAGE_REQUEST;
        int responseType = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE
                : NanoSystemSettingsDiagnostics.USAGE_RESPONSE;
        boolean processed = false;
        NormalLinkIdsSessionBridge.Output out = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? runner.activeIdsBridge.sendWatchStoragePurge(payload)
                : runner.activeIdsBridge.sendApplicationProtobuf(
                        NanoSystemSettingsDiagnostics.TOPIC,
                        NanoSystemSettingsDiagnostics.USAGE_REQUEST,
                        payload);
        try {
            String messageUuid;
            try {
                messageUuid = extractProtobufSentUuid(out, NanoSystemSettingsDiagnostics.TOPIC, expectedType);
                if (messageUuid == null) {
                    throw new IllegalStateException("Watch storage protobuf had no IDS message UUID");
                }
            } catch (RuntimeException earlyFailure) {
                out.close();
                throw earlyFailure;
            }
            runner.outputProcessor.processModernIdsOutput(out, remoteCid, label);
            processed = true;
            storage.registerSent(
                    kind,
                    messageUuid,
                    request != null ? request.id() : null,
                    bundleId,
                    BridgeClock.elapsedRealtime());
            if (request != null) {
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        NanoSystemSettingsDiagnostics.TOPIC,
                        messageUuid,
                        responseType);
            }
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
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
            runner.appConduitInstall.destroy();
            runner.appConduitInstall = null;
            if (wasActive && runner.activeIdsBridge != null) {
                try (NormalLinkIdsSessionBridge.Output closedOld =
                             runner.activeIdsBridge.closeDedicatedRawStream(
                                     AppConduitInstallSession.CONNECTOR_SERVICE, true)) {
                    runner.outputProcessor.processModernIdsOutput(closedOld, remoteCid, "APPCONDUIT RESET OLD");
                    runner.flushPendingIdsFrames(remoteCid);
                }
            }
        }
        Path stagingDir = BridgePaths.files().resolve("app-install-staging");
        Path stagedFile = null;
        AppConduitInstallSession installSession = null;
        try {
            stagedFile = resolveSafeStagedFile(
                    stagingDir,
                    parsed.tokenUuid() + ".ipa",
                    WatchAppPackageValidator.MAX_COMPRESSED_IPA_BYTES);
            String actualHash = computeFileSha256Streaming(stagedFile, WatchAppPackageValidator.MAX_COMPRESSED_IPA_BYTES);
            if (!parsed.sha256Hex().equals(actualHash)) {
                throw new WatchAppPackageValidator.ValidationException(
                        "SHA256_MISMATCH", "Staged Watch app digest mismatch");
            }
            WatchAppPackageValidator.InspectionResult inspection =
                    WatchAppPackageValidator.inspect(stagedFile, runner.observedWatchUdid, System.currentTimeMillis());
            long initialRev = ++runner.appConduitInstallRevision;
            installSession = new AppConduitInstallSession(
                    pair,
                    epoch,
                    parsed.tokenUuid(),
                    stagedFile,
                    inspection,
                    initialRev,
                    BridgeClock.elapsedRealtime(),
                    System.currentTimeMillis());
            runner.appConduitInstall = installSession;
            OPERATIONAL_REQUESTS.completeAppInstallConsumed(request);
            publishWatchAppInstall(installSession.snapshot());
            try (NormalLinkIdsSessionBridge.Output opened =
                         runner.activeIdsBridge.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME)) {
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
                                         AppConduitInstallSession.CONNECTOR_SERVICE, true)) {
                        runner.outputProcessor.processModernIdsOutput(closed, remoteCid, "APPCONDUIT OPEN ROLLBACK");
                        runner.flushPendingIdsFrames(remoteCid);
                    } catch (Exception ignored) {
                        // Best-effort rollback must not mask the failure snapshot or original error.
                    }
                }
            }
            AppConduitInstallSession.deleteFileWindowsSafe(stagedFile);
            long failedRev = ++runner.appConduitInstallRevision;
            String domain = validationError instanceof WatchAppPackageValidator.ValidationException ve
                    ? ve.errorCode
                    : (installSession != null ? "AppConduit" : "WatchAppPackageValidator");
            WatchAppInstallCodec.InstallSnapshot failed = new WatchAppInstallCodec.InstallSnapshot(
                    WatchAppInstallCodec.VERSION,
                    pair,
                    epoch,
                    failedRev,
                    Math.max(0L, Math.min(System.currentTimeMillis(), WatchAppInstallCodec.MAX_EPOCH_MS)),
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
            publishWatchAppInstall(failed);
            throw validationError;
        }
    }

    void pollAppConduitInstall(int remoteCid) {
        AppConduitInstallSession install = runner.appConduitInstall;
        if (install == null || !install.isActive() || runner.activeIdsBridge == null) {
            return;
        }
        boolean canSendChunk =
                runner.activeIdsBridge.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE)
                        && runner.activeIdsBridge.ertmOutstandingCount() < L2capErtmSession.TARGET_TX_WINDOW - 8
                        && !runner.activeIdsBridge.ertmTransmitBlocked()
                        && runner.activeIdsBridge.deferredIpv6Count() == 0
                        && runner.activeIdsBridge.rawStreamUnacknowledgedSendBytes(
                                AppConduitInstallSession.CONNECTOR_SERVICE) < 64L * 1024L;
        long unackBytes = runner.activeIdsBridge.rawStreamUnacknowledgedSendBytes(
                AppConduitInstallSession.CONNECTOR_SERVICE);
        try {
            applyAppConduitInstallStep(
                    install.poll(BridgeClock.elapsedRealtime(), System.currentTimeMillis(), canSendChunk, unackBytes),
                    remoteCid);
        } catch (Exception err) {
            log("APPCONDUIT INSTALL POLL WARNING: " + safeMessage(err));
        }
    }

    void applyAppConduitInstallStep(AppConduitInstallSession.StepOutput step, int remoteCid) throws Exception {
        if (step == null) {
            return;
        }
        try (step) {
            boolean sentAny = false;
            List<byte[]> frames = step.rawFramesToSend();
            try {
                for (byte[] frame : frames) {
                    if (frame.length == 0 || runner.activeIdsBridge == null) {
                        continue;
                    }
                    NormalLinkIdsSessionBridge.Output sent =
                            runner.activeIdsBridge.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, frame);
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "APPCONDUIT RAW TX");
                    sentAny = true;
                }
            } finally {
                for (byte[] frame : frames) {
                    HalTransportSession.wipe(frame);
                }
            }
            if (step.snapshotChanged && runner.appConduitInstall != null) {
                WatchAppInstallCodec.InstallSnapshot snap = runner.appConduitInstall.snapshot();
                if (snap.revision() > runner.appConduitInstallRevision) {
                    runner.appConduitInstallRevision = snap.revision();
                }
                publishWatchAppInstall(snap);
            }
            if ((step.closeChannel || step.abortChannel) && runner.activeIdsBridge != null) {
                NormalLinkIdsSessionBridge.Output closed =
                        runner.activeIdsBridge.closeDedicatedRawStream(
                                AppConduitInstallSession.CONNECTOR_SERVICE, step.abortChannel);
                runner.outputProcessor.processModernIdsOutput(closed, remoteCid, "APPCONDUIT CLOSE TX");
                sentAny = true;
            }
            if (sentAny) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void publishWatchAppInstall(WatchAppInstallCodec.InstallSnapshot snapshot) {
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

    void handleAppConduitProfileCommand(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            int remoteCid) throws Exception {
        AppConduitProfileSession profiles = runner.ensureAppConduitProfiles(pair, epoch);
        String cmd = request.command();
        long nowMono = BridgeClock.elapsedRealtime();
        if (WatchAppInstallCodec.COMMAND_REQUEST_PROFILES.equals(cmd)) {
            AppConduitProfileSession.OutboundFrame frame = profiles.prepareFetch(request.id(), nowMono);
            try {
                String msgUuid = sendAppConduitProfileFrames(
                        profiles, List.of(frame), request.id(), remoteCid, "APPSYNC PROFILES FETCH TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        AppSyncConduitCodec.TOPIC,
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
                stagedFile = resolveSafeStagedFile(
                        stagingDir,
                        parsed.tokenUuid() + ".mobileprovision",
                        AppSyncConduitCodec.MAX_PROFILE_BYTES);
                profileBytes = readFileBytesBounded(stagedFile, AppSyncConduitCodec.MAX_PROFILE_BYTES);
                String actualHash = computeBytesSha256(profileBytes);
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
                    String msgUuid = sendAppConduitProfileFrames(
                            profiles, List.of(frame), request.id(), remoteCid, "APPSYNC PROFILE INSTALL TX");
                    OPERATIONAL_REQUESTS.idsQueued(
                            request,
                            AppSyncConduitCodec.TOPIC,
                            msgUuid,
                            (int) AppSyncConduitCodec.TYPE_INSTALL_PROFILE_RESPONSE);
                    log("APPSYNC PROFILE INSTALL queued: urgent=true; profile data logged=false.");
                } finally {
                    frame.destroy();
                }
            } finally {
                HalTransportSession.wipe(profileBytes);
                AppConduitInstallSession.deleteFileWindowsSafe(stagedFile);
            }
        } else if (cmd.startsWith(WatchAppInstallCodec.COMMAND_REMOVE_PROFILE_PREFIX)) {
            String profileUuid = WatchAppInstallCodec.parseRemoveProfileCommand(cmd);
            AppConduitProfileSession.OutboundFrame frame =
                    profiles.prepareRemove(profileUuid, request.id(), nowMono);
            try {
                String msgUuid = sendAppConduitProfileFrames(
                        profiles, List.of(frame), request.id(), remoteCid, "APPSYNC PROFILE REMOVE TX");
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        AppSyncConduitCodec.TOPIC,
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

    String sendAppConduitProfileFrames(
            AppConduitProfileSession profiles,
            List<AppConduitProfileSession.OutboundFrame> frames,
            UUID trackedRequestId,
            int remoteCid,
            String label) throws Exception {
        String trackedMessageUuid = null;
        boolean sentAny = false;
        try {
            for (AppConduitProfileSession.OutboundFrame frame : frames) {
                byte[] payload = frame.payload();
                try {
                    long nowWall = System.currentTimeMillis();
                    long expiry = AppSyncConduitCodec.expiryForUnixMillis(nowWall, frame.ttlSeconds());
                    NormalLinkIdsSessionBridge.Output sent = runner.activeIdsBridge.sendAppSyncConduit(
                            true, payload, expiry, true, null);
                    String messageUuid = extractDataSentUuid(sent, AppSyncConduitCodec.TOPIC);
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

    void publishWatchProfiles(WatchAppInstallCodec.ProfilesSnapshot snapshot) {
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

    static Path resolveSafeStagedFile(Path stagingDir, String fileName, long maxBytes) throws IOException {
        if (stagingDir == null || fileName == null || fileName.isEmpty()
                || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0 || fileName.contains("..")) {
            throw new IllegalArgumentException("Invalid staged filename");
        }
        if (Files.isSymbolicLink(stagingDir) || !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("App install staging directory is absent or invalid");
        }
        Path candidate = stagingDir.resolve(fileName);
        if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Staged file is absent or not a regular file");
        }
        Path realDir = stagingDir.toRealPath();
        Path realFile = candidate.toRealPath();
        if (!realDir.equals(realFile.getParent())) {
            throw new IOException("Staged file escapes app-install-staging directory");
        }
        long size = Files.size(realFile);
        if (size <= 0L || size > maxBytes) {
            throw new IOException("Staged file size out of bounds");
        }
        return realFile;
    }

    static String computeFileSha256Streaming(Path file, long maxBytes) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
        byte[] buf = new byte[64 * 1024];
        long total = 0L;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Staged file exceeded maximum size while hashing");
                }
                if (n > 0) {
                    digest.update(buf, 0, n);
                }
            }
        } finally {
            Arrays.fill(buf, (byte) 0);
        }
        return toLowerHex(digest.digest());
    }

    private static byte[] readFileBytesBounded(Path file, int maxBytes) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(maxBytes + 1);
        }
        if (bytes.length == 0 || bytes.length > maxBytes) {
            Arrays.fill(bytes, (byte) 0);
            throw new IOException("Staged profile file size out of bounds");
        }
        return bytes;
    }

    private static String computeBytesSha256(byte[] data) {
        try {
            return toLowerHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    String sendAppConduitFrames(
            AppConduitCatalogSession catalog,
            List<AppConduitCatalogSession.OutboundFrame> frames,
            UUID trackedRequestId,
            int remoteCid,
            String label) throws Exception {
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
                            frame.urgent(), payload, expiry, frame.expectReply(), null);
                    String messageUuid = extractDataSentUuid(sent, AppSyncConduitCodec.TOPIC);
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

    void publishSoftwareUpdate() {
        if (runner.softwareUpdate != null) {
            System.out.println(SoftwareUpdateSession.PREFIX + runner.softwareUpdate.json());
            System.out.flush();
        }
    }

    void publishClockFaceObservation(UUID epoch) {
        if (session.operationalPairingId == null || epoch == null) return;
        byte[] frame = null;
        try {
            ClockFaceCollection collection = clockFaceReceiver().snapshot();
            if (collection.observedAt <= 0) return;
            try {
                NativeFacePackageAccess.prepare(BridgePaths.files(), session.operationalPairingId);
            } catch (Exception unavailable) {
                log("CLOCKFACE EXPORT ACCESS unavailable; collection facts are still published.");
            }
            frame = ClockFaceObservationCodec.encode(ClockFaceObservationCodec.fromCollection(
                    UUID.fromString(session.operationalPairingId), epoch, collection));
            System.out.println(ClockFaceObservationCodec.PREFIX
                    + java.util.Base64.getEncoder().encodeToString(frame));
            System.out.flush();
            log("CLOCKFACE OBSERVATION published: faces=" + collection.configurations.size()
                    + " complete=" + collection.complete() + " observedAt=" + collection.observedAt);
        } catch (Exception invalid) {
            log("CLOCKFACE OBSERVATION unavailable; native session acceptance unchanged.");
        } finally { HalTransportSession.wipe(frame); }
    }

    private boolean isClockFaceDeltaActive() {
        return runner.clockFaceDelta != null && !runner.clockFaceDelta.terminal();
    }

    private boolean hasUnfinishedClockFaceReceive() throws IOException {
        return session.activePairingSessionRecord != null
                && clockFaceReceiver().unfinishedSessionForRecovery() != null;
    }

    private void expirePendingSelect(BridgeCommandCodec.Request request) {
        publishCommandStatus(new BridgeCommandCodec.Status(
                request.id(), request.epoch(), BridgeCommandCodec.Stage.EXPIRED));
    }

    private boolean maybeParkFaceSelect(BridgeCommandCodec.Request request) {
        if (request == null || !request.command().startsWith(ClockFaceDeltaCommand.SELECT)) {
            return false;
        }
        try {
            boolean busyDelta = isClockFaceDeltaActive();
            boolean receiving = hasUnfinishedClockFaceReceive();
            if (!busyDelta && !receiving) {
                return false;
            }
            if (busyDelta && runner.clockFaceDelta.kind() != ClockFaceDeltaPlan.Kind.SELECT) {
                return false;
            }
            BridgeCommandCodec.Request superseded = runner.pendingSelectRequest;
            runner.pendingSelectRequest = request;
            if (superseded != null && !superseded.id().equals(request.id())) {
                expirePendingSelect(superseded);
            }
            log("CLOCKFACE SELECT queued (latest-wins): awaiting current "
                    + (busyDelta ? "face switch" : "incoming Watch sync") + ".");
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void drainPendingFaceSelect(int remoteCid) {
        BridgeCommandCodec.Request pending = runner.pendingSelectRequest;
        if (pending == null || runner.activeIdsBridge == null || isClockFaceDeltaActive()) return;
        try {
            if (hasUnfinishedClockFaceReceive()) return;
        } catch (Exception ignored) {
            return;
        }
        runner.pendingSelectRequest = null;
        if (!OPERATIONAL_REQUESTS.canSend(pending, BridgeClock.elapsedRealtime())) return;
        try {
            beginClockFaceDelta(pending, remoteCid);
        } catch (Exception err) {
            OPERATIONAL_REQUESTS.failed(pending);
            log("[OUTBOUND APP TX ERROR] failed queued face select: " + err.getMessage());
        }
    }

    void beginClockFaceDelta(BridgeCommandCodec.Request request, int remoteCid) throws Exception {
        if (session.operationalPairingId == null || runner.clockFaceObservationEpoch == null
                || !runner.clockFaceObservationEpoch.equals(request.epoch()) || runner.activeIdsBridge == null
                || isClockFaceDeltaActive()) throw new IllegalStateException("Native face delta is unavailable or busy");
        ClockFaceSyncReceiver receiver = clockFaceReceiver();
        if (receiver.unfinishedSessionForRecovery() != null) throw new IllegalStateException("Native collection receive is unfinished");
        ClockFaceCollection baseline = receiver.snapshot();
        ClockFaceDeltaCommand.Command parsed = ClockFaceDeltaCommand.parse(request.command());
        boolean fastStructural = ClockFaceDeltaPlan.isFastStructuralCommit(parsed.kind());
        long unixMs = System.currentTimeMillis();
        long maxAgeMs = ClockFaceDeltaPlan.maxBaselineAgeMs(fastStructural);
        if (baseline.observedAt > unixMs + ClockFaceDeltaPlan.BASELINE_FUTURE_SKEW_MS
                || unixMs - baseline.observedAt > maxAgeMs) {
            throw new IllegalStateException("Refresh the native face collection before a mutation");
        }
        ClockFaceDeltaPlan plan = parsed.plan(baseline,
                BridgePaths.files().resolve("face-imports"));
        try {
            String deltaSession = java.time.format.DateTimeFormatter.ofPattern("'P'uuuu-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT)
                    .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(unixMs));
            runner.clockFaceDelta = new ClockFaceDeltaSession(UUID.fromString(session.operationalPairingId), request.epoch(),
                    clockFaceClient().remotePeerForDelta(), deltaSession, plan, BridgeClock.elapsedRealtime());
            runner.clockFaceDeltaRequest = request; runner.clockFaceDeltaReadRequested = false;
            log("CLOCKFACE DELTA begin: kind=" + plan.kind + " nativeSession=" + deltaSession
                    + "; delta only, application requires committed readback.");
            advanceClockFaceDelta(remoteCid);
        } catch (Exception failure) { plan.close(); clearClockFaceDeltaOnDisconnect(); throw failure; }
    }

    void advanceClockFaceDelta(int remoteCid) {
        if (runner.clockFaceDelta == null) return;
        runner.clockFaceDelta.tick(BridgeClock.elapsedRealtime());
        if (runner.activeIdsBridge == null || !runner.clockFaceDelta.epoch.equals(runner.clockFaceObservationEpoch)
                || !runner.clockFaceDelta.pair.toString().equals(session.operationalPairingId)) runner.clockFaceDelta.disconnected();
        try {
            var stage = runner.clockFaceDelta.stage();
            if (stage == ClockFaceDeltaSession.Stage.START_READY || stage == ClockFaceDeltaSession.Stage.BATCH_READY
                    || stage == ClockFaceDeltaSession.Stage.END_READY) {
                byte[] header = clockFaceClient().reserveHeader(System.currentTimeMillis(), false);
                byte[] packet = null;
                try {
                    packet = runner.clockFaceDelta.prepare(header, BridgeClock.elapsedRealtime());
                    try (var out = runner.activeIdsBridge.sendClockFaceDeltaRequest(packet)) {
                        String identifier = null;
                        for (var event : out.idsEvents()) if (event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                                && IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE.equals(event.topic)) { identifier = event.messageUuid; break; }
                        if (identifier == null) throw new IllegalStateException("Native delta has no IDS response identifier");
                        runner.clockFaceDelta.sent(UUID.fromString(identifier), BridgeClock.elapsedRealtime());
                        if (stage == ClockFaceDeltaSession.Stage.START_READY) OPERATIONAL_REQUESTS.idsQueued(runner.clockFaceDeltaRequest,
                                IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, identifier, ClockFaceSyncAccept.START);
                        log("CLOCKFACE DELTA TX: stage=" + runner.clockFaceDelta.stage() + " bytes=" + packet.length);
                        runner.outputProcessor.processModernIdsOutput(out, remoteCid, "CLOCKFACE DELTA TX"); runner.flushPendingIdsFrames(remoteCid);
                    }
                } finally { HalTransportSession.wipe(header); HalTransportSession.wipe(packet); }
            } else if (stage == ClockFaceDeltaSession.Stage.READBACK_WAIT && !runner.clockFaceDeltaReadRequested
                    && clockFaceReceiver().unfinishedSessionForRecovery() == null) {
                byte[] header = clockFaceClient().reserveMutationReadbackHeader(
                        System.currentTimeMillis(), runner.clockFaceDelta, BridgeClock.elapsedRealtime());
                byte[] packet = null;
                try {
                    packet = ClockFaceSyncHeaderCodec.fullRequest(header);
                    try (var out = runner.activeIdsBridge.sendClockFaceCollectionRequest(packet)) {
                        runner.clockFaceDeltaReadRequested = true;
                        runner.outputProcessor.processModernIdsOutput(out, remoteCid, "CLOCKFACE DELTA READBACK"); runner.flushPendingIdsFrames(remoteCid);
                        log("CLOCKFACE DELTA READBACK requested: no cancellation; current facts require native END.");
                    }
                } finally { HalTransportSession.wipe(header); HalTransportSession.wipe(packet); }
            }
        } catch (Exception failure) {
            if (runner.clockFaceDelta != null) runner.clockFaceDelta.disconnected();
            log("CLOCKFACE DELTA outcome unknown: " + safeMessage(failure));
        }
        finishClockFaceDeltaIfTerminal();
    }

    void commitAndPublishFastClockFaceDelta() {
        ClockFaceDeltaSession delta = runner.clockFaceDelta;
        if (delta == null || !delta.fastStructuralCommit()
                || delta.stage() != ClockFaceDeltaSession.Stage.APPLIED) {
            return;
        }
        try {
            clockFaceReceiver().commitFastStructuralDelta(
                    delta.kind(),
                    delta.face(),
                    delta.expectedOrder(),
                    delta.expectedSelected(),
                    Math.max(System.currentTimeMillis(), delta.endUnixMs()));
            publishClockFaceObservation(runner.clockFaceObservationEpoch);
            log("CLOCKFACE DELTA FAST COMMIT: kind=" + delta.kind()
                    + " applied on Watch END acceptance; full ZIP readback skipped.");
        } catch (Exception failure) {
            log("CLOCKFACE DELTA FAST COMMIT warning: " + safeMessage(failure));
        }
    }

    void finishClockFaceDeltaIfTerminal() {
        if (runner.clockFaceDelta == null || !runner.clockFaceDelta.terminal()) return;
        log("CLOCKFACE DELTA result: kind=" + runner.clockFaceDelta.kind() + " stage=" + runner.clockFaceDelta.stage()
                + (runner.clockFaceDelta.fastStructuralCommit()
                ? "; committed on authenticated Watch END response."
                : "; APPLIED is emitted only after matching committed native collection."));
        if (runner.clockFaceDeltaRequest != null) {
            publishCommandStatus(new BridgeCommandCodec.Status(runner.clockFaceDeltaRequest.id(), runner.clockFaceDeltaRequest.epoch(),
                    runner.clockFaceDelta.stage() == ClockFaceDeltaSession.Stage.APPLIED
                            ? BridgeCommandCodec.Stage.NATIVE_FACE_APPLIED
                            : runner.clockFaceDelta.stage() == ClockFaceDeltaSession.Stage.REJECTED
                            ? BridgeCommandCodec.Stage.REJECTED : BridgeCommandCodec.Stage.UNKNOWN));
        }
        runner.clockFaceDelta.close(); runner.clockFaceDelta = null; runner.clockFaceDeltaRequest = null; runner.clockFaceDeltaReadRequested = false;
    }

    void clearClockFaceDeltaOnDisconnect() {
        if (runner.pendingSelectRequest != null) {
            expirePendingSelect(runner.pendingSelectRequest);
            runner.pendingSelectRequest = null;
        }
        if (runner.clockFaceDelta != null) { runner.clockFaceDelta.disconnected(); finishClockFaceDeltaIfTerminal(); }
    }

    ClockFaceSyncClient clockFaceClient() {
        if (session.activePairingSessionRecord == null) throw new IllegalStateException("No durable clockface pair");
        return new ClockFaceSyncClient(BridgePaths.files().resolve("clockface-client"),
                OperationalSessionPolicy.pairingId(session.activePairingSessionRecord));
    }

    ClockFaceSyncReceiver clockFaceReceiver() {
        if (session.activePairingSessionRecord == null) throw new IllegalStateException("No durable clockface pair");
        String pair = OperationalSessionPolicy.pairingId(session.activePairingSessionRecord);
        if (runner.retainedClockFaceReceiver != null && pair.equals(runner.retainedClockFacePair)) return runner.retainedClockFaceReceiver;
        ClockFaceSyncReceiver receiver = new ClockFaceSyncReceiver(
                BridgePaths.files().resolve("clockface-journal"),
                BridgePaths.files().resolve("clockface-receiver"),
                pair);
        try { log("CLOCKFACE JOURNAL: retired=" + receiver.compactJournal()); }
        catch (IOException | IllegalArgumentException failure) { log("CLOCKFACE JOURNAL: maintenance deferred; durable records preserved"); }
        runner.retainedClockFaceReceiver = receiver;
        runner.retainedClockFacePair = pair;
        return receiver;
    }

    void forwardEncryptedHealthData(IdsModernSessionCoordinator.SessionEvent event) {
        if (session.operationalPairingId == null || runner.clockFaceObservationEpoch == null
                || !runner.operationalSnapshotPublished
                || !IdsUtunConnectionName.isClassCIdentifier(event.service)
                || event.command != IdsSocketPairCodec.COMMAND_DATA) {
            log("HEALTH DATA ignored: pair/epoch/Class-C data unavailable; no native reply or anchors.");
            return;
        }
        byte[] payload = event.payload(), key = null, frame = null;
        try {
            if (runner.idsDeviceInfoExchange != null && runner.idsDeviceInfoExchange.hasVerifiedPeerIdentity()) {
                key = runner.idsDeviceInfoExchange.peerClassAPublicKey();
            }
            try (var incoming = new HealthDataEventCodec.Event(UUID.fromString(session.operationalPairingId),
                    runner.clockFaceObservationEpoch, UUID.fromString(event.messageUuid),
                    event.peerResponseIdentifier == null || event.peerResponseIdentifier.isEmpty()
                            ? null : UUID.fromString(event.peerResponseIdentifier),
                    event.streamId, event.flags, key, payload)) {
                frame = HealthDataEventCodec.encode(incoming);
                System.out.println(HealthDataEventCodec.PREFIX + BridgeBase64.encodeToString(frame,BridgeBase64.NO_WRAP));
                System.out.flush();
                log("HEALTH DATA forwarded: encryptedBytes=" + incoming.encryptedSize()
                        + " verifiedPeerKey=" + (key != null)
                        + "; no plaintext/sample/anchor publication; payload logged=false.");
            }
        } catch (IllegalArgumentException invalid) {
            log("HEALTH DATA rejected: invalid or oversized encrypted native dictionary; payload logged=false.");
        } finally { HalTransportSession.wipe(payload); HalTransportSession.wipe(key); HalTransportSession.wipe(frame); }
    }

    void publishHealthPeerIdentity() {
        if (runner.healthPeerIdentityPublished || session.operationalPairingId == null || !runner.operationalSnapshotPublished
                || runner.clockFaceObservationEpoch == null || runner.idsDeviceInfoExchange == null
                || !runner.idsDeviceInfoExchange.hasVerifiedPeerIdentity()) return;
        byte[] key = runner.idsDeviceInfoExchange.peerClassAPublicKey(), frame = null;
        try (var identity = new HealthPeerIdentityCodec.Identity(UUID.fromString(session.operationalPairingId),
                runner.clockFaceObservationEpoch, UUID.fromString(session.activePairingSessionRecord.localIdsDeviceUuid()),
                UUID.fromString(runner.idsDeviceInfoExchange.verifiedPeerIdentifier()), key)) {
            frame = HealthPeerIdentityCodec.encode(identity);
            System.out.println(HealthPeerIdentityCodec.PREFIX + BridgeBase64.encodeToString(frame,BridgeBase64.NO_WRAP));
            System.out.flush();
            runner.healthPeerIdentityPublished = true;
            log("HEALTH PEER forwarded: correlated IDS command-12 public identity; key values logged=false.");
        } finally { HalTransportSession.wipe(key); HalTransportSession.wipe(frame); }
    }

    PigmentPreferenceMirror pigmentMirror() throws IOException {
        return pigmentMirror(UUID.fromString(session.operationalPairingId));
    }

    MonogramPreferenceMirror monogramMirror(UUID pair) throws IOException {
        if (runner.monogramMirror == null || !runner.monogramMirror.available() || !pair.equals(runner.monogramMirrorPair)) {
            runner.monogramMirror = new MonogramPreferenceMirror(BridgePaths.files().resolve("monogram-mirrors"), pair);
            runner.monogramMirrorPair = pair;
        }
        return runner.monogramMirror;
    }

    void publishMonogramMirror() throws IOException {
        if (!runner.operationalSnapshotPublished || session.operationalPairingId == null || runner.clockFaceObservationEpoch == null) return;
        byte[] frame = MonogramMirrorIpcCodec.encode(monogramMirror(UUID.fromString(session.operationalPairingId)).snapshot(runner.clockFaceObservationEpoch));
        try {
            System.out.println(MonogramMirrorIpcCodec.PREFIX + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            System.out.flush();
        } finally { HalTransportSession.wipe(frame); }
    }

    PigmentPreferenceMirror pigmentMirror(UUID pair) throws IOException {
        if (runner.pigmentMirror == null || !runner.pigmentMirror.available() || !pair.equals(runner.pigmentMirrorPair)) {
            var next = new PigmentPreferenceMirror(BridgePaths.files().resolve("pigment-mirrors"), pair);
            runner.pigmentMirror = next;
            runner.pigmentMirrorPair = pair;
        }
        return runner.pigmentMirror;
    }

    void publishPigmentMirror() throws IOException {
        if (!runner.operationalSnapshotPublished || session.operationalPairingId == null || runner.clockFaceObservationEpoch == null) return;
        var snapshot = pigmentMirror().snapshot(runner.clockFaceObservationEpoch);
        if (snapshot == null) return;
        byte[] frame = PigmentMirrorIpcCodec.encode(snapshot);
        try {
            System.out.println(PigmentMirrorIpcCodec.PREFIX + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            System.out.flush();
        } finally { HalTransportSession.wipe(frame); }
    }

    WatchAppPreferencesMirror appPreferencesMirror(UUID pair) throws IOException {
        if (runner.appPreferencesMirror == null
                || !runner.appPreferencesMirror.available()
                || !pair.equals(runner.appPreferencesMirrorPair)) {
            if (runner.appPreferencesMirror != null) {
                runner.appPreferencesMirror.destroy();
                runner.appPreferencesMirror = null;
                runner.appPreferencesMirrorPair = null;
            }
            WatchAppPreferencesMirror next = new WatchAppPreferencesMirror(BridgePaths.files(), pair);
            runner.appPreferencesMirror = next;
            runner.appPreferencesMirrorPair = pair;
        }
        return runner.appPreferencesMirror;
    }

    void publishAppPreferencesMirror() throws IOException {
        if (!runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        WatchAppPreferencesMirror mirror = appPreferencesMirror(UUID.fromString(session.operationalPairingId));
        if (!mirror.hasState()) {
            return;
        }
        WatchAppPreferencesCodec.Snapshot snapshot = mirror.snapshot(runner.clockFaceObservationEpoch, true);
        byte[] utf8 = WatchAppPreferencesCodec.encodeUtf8(snapshot);
        try {
            System.out.println(WatchAppPreferencesCodec.BRIDGE_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    void publishApplicationEvent(String topic, int type, boolean response, byte[] payload) {
        byte[] frame = null;
        try (var application = new BridgeApplicationEventCodec.Event(topic, type, response, payload)) {
            frame = BridgeApplicationEventCodec.encode(application);
            System.out.println(BridgeApplicationEventCodec.PREFIX
                    + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            System.out.flush();
        } finally { HalTransportSession.wipe(frame); }
    }

    void handleIncomingProtobufEvent(
            IdsModernSessionCoordinator.SessionEvent event) {
        if (event == null || event.topic == null) {
            return;
        }
        publishHealthRegistryObservation(event);
        UUID prefOwner = runner.activeIdsBridge == null
                || event.response
                || !PairedSyncCodec.isService(event.topic)
                || !PairedSyncCodec.isInboundUserDefaults(event.protobufType)
                ? null : PigmentPreferenceOwnerPolicy.owner(
                        session.activePairingSessionRecord, session.operationalPairingId, runner.idsControlReadyObserved);
        UUID pigmentOwner = prefOwner != null
                && PigmentPreferenceCodec.isObservationEnvelope(event.topic, event.protobufType, event.response)
                ? prefOwner : null;
        if (pigmentOwner != null) {
            byte[] payload = event.payload();
            try (var envelope = NtkPreferenceEnvelope.decode(payload, System.currentTimeMillis())) {
                long now = System.currentTimeMillis();
                var lists = PigmentPreferenceCodec.decodeObservedLists(envelope);
                try { if (pigmentMirror(pigmentOwner).observe(lists.getOrDefault(PigmentPreferenceCodec.KEY, List.of()),
                        lists.getOrDefault(PigmentPreferenceCodec.AUTO_KEY, List.of()), now)) {
                    // Setup has no operational epoch yet. Its durable paired
                    // value is published only when the same pair becomes READY.
                    publishPigmentMirror();
                } } catch (IOException invalid) { log("PIGMENT MIRROR update unavailable; values logged=false."); }
                try { if (monogramMirror(pigmentOwner).observe(MonogramPreferenceCodec.decodeObserved(envelope), now)) publishMonogramMirror(); }
                catch (IOException invalid) { log("MONOGRAM MIRROR update unavailable; values logged=false."); }
                try { if (appPreferencesMirror(pigmentOwner).observe(envelope.message, false, now)) publishAppPreferencesMirror(); }
                catch (IOException invalid) { log("APP PREFERENCES MIRROR update unavailable; values logged=false."); }
            } catch (IllegalArgumentException invalid) {
                log("NATIVE PREFERENCE MIRROR receipt refused; values logged=false.");
            }
            finally { HalTransportSession.wipe(payload); }
        } else if (prefOwner != null && event.protobufType == PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP) {
            byte[] backupPayload = event.payload();
            PairedSyncCodec.UserDefaultsMessage backup = null;
            try {
                backup = PairedSyncCodec.decodeBackup(backupPayload);
                long now = System.currentTimeMillis();
                try {
                    if (appPreferencesMirror(prefOwner).observe(backup, true, now)) {
                        publishAppPreferencesMirror();
                    }
                } catch (IOException invalid) {
                    log("APP PREFERENCES MIRROR backup update unavailable; values logged=false.");
                }
            } catch (IllegalArgumentException invalid) {
                log("APP PREFERENCES MIRROR backup receipt refused; values logged=false.");
            } finally {
                if (backup != null) {
                    backup.destroy();
                }
                HalTransportSession.wipe(backupPayload);
            }
        }
        String bulletinTopic = event.topic;
        if (event.protobufType == BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE && !event.response
                && runner.operationalSnapshotPublished && session.activePairingSessionRecord != null
                && usesCompatibility21Bulletins()) {
            // A Watch can echo a stale stream alias. Only an exact live native session ID overrides it.
            byte[] candidate = event.payload();
            try {
                if (runner.bulletinTransport.isAcknowledgementForLocalSession(event.protobufType, false, candidate))
                    bulletinTopic = IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE;
                else if (runner.bulletinSettingsTransport.isAcknowledgementForLocalSession(event.protobufType, false, candidate))
                    bulletinTopic = IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE;
            } finally { HalTransportSession.wipe(candidate); }
        }
        if (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(bulletinTopic)
                || IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(bulletinTopic)) {
            boolean settingsTopic = IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(bulletinTopic);
            BulletinTransportSession transport = settingsTopic
                    ? runner.bulletinSettingsTransport : runner.bulletinTransport;
            byte[] payload = event.payload();
            byte[] acknowledgement = null;
            try {
                BulletinTransportSession.Received received = transport.receive(event.protobufType, event.response, payload);
                if (!received.fresh()) {
                    log((settingsTopic ? "BULLETIN SETTINGS" : "BULLETIN") + " RX DUPLICATE: action not forwarded; identifiers/content logged=false.");
                    return;
                }
                acknowledgement = received.acknowledgement();
                if (acknowledgement != null) {
                    queuePrioritySequenceAck(bulletinTopic, acknowledgement);
                }
                log((settingsTopic ? "BULLETIN SETTINGS" : "BULLETIN") + " SESSION RX: type=" + event.protobufType
                        + " localState=" + received.localState() + "; handshake state is not notification delivery.");
            } catch (IllegalArgumentException malformed) {
                log("BULLETIN RX rejected: invalid native session envelope; content logged=false.");
                return;
            } finally { HalTransportSession.wipe(payload); HalTransportSession.wipe(acknowledgement); }
        }
        if (!bulletinTopic.equals(event.topic)) return; // A recovered handshake carries no application action.
        boolean clockResponse = NativeTimerIntentCodec.TOPIC.equals(event.topic)
                && event.payloadLength() <= NativeTimerIntentCodec.MAX_BYTES
                && OPERATIONAL_REQUESTS.isClockResponse(event.topic, event.peerResponseIdentifier,
                        event.protobufType, event.response, BridgeClock.elapsedRealtime());
        if (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(event.topic)
                || IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(event.topic)
                || clockResponse
                || IdsApplicationRoute.HEALTH_SYNC_SERVICE.equals(event.topic)
                || (NativeAutoUnlockWire.topic(event.topic) && runner.operationalSnapshotPublished
                        && session.watchUnlock.encrypted())
                || IdsApplicationRoute.TELEPHONY_SERVICE.equals(event.topic)
                || PigmentPreferenceCodec.isObservationEnvelope(event.topic, event.protobufType, event.response)) {
            byte[] payload = event.payload();
            byte[] frame = null;
            try (BridgeApplicationEventCodec.Event applicationEvent =
                         new BridgeApplicationEventCodec.Event(event.topic, event.protobufType, event.response, payload)) {
                frame = BridgeApplicationEventCodec.encode(applicationEvent);
                System.out.println(BridgeApplicationEventCodec.PREFIX + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                System.out.flush();
            } catch (IllegalArgumentException rejected) {
                log("APPLICATION IPC REJECTED: invalid or oversized event; payload logged=false.");
            } finally {
                HalTransportSession.wipe(payload);
                HalTransportSession.wipe(frame);
            }
        }
        if (IdsApplicationRoute.FIND_MY_LOCAL_SERVICE.equals(event.topic)) {
            if (!event.response) {
                byte[] payload = event.payload();
                byte[] frame = null;
                try {
                    var incoming = runner.findMyPhone.receive(event.protobufType, false, event.messageUuid,
                            payload, System.currentTimeMillis(), BridgeClock.elapsedRealtime());
                    if (incoming != null && incoming.request() != null) {
                        frame = FindMyPhoneIpcCodec.encode(incoming.request());
                        System.out.println(FindMyPhoneIpcCodec.REQUEST_PREFIX
                                + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                        System.out.flush();
                        log("FIND MY PHONE REQUEST forwarded: type=" + event.protobufType
                                + " fresh=true; waiting for APK effect result; identifiers logged=false.");
                    } else if (incoming != null && incoming.cached() != null) {
                        queuePhonePingReply(incoming.cached());
                        log("FIND MY PHONE duplicate: cached reply only; effect not replayed.");
                    } else log("FIND MY PHONE request ignored: stale/duplicate/unsupported/unready.");
                } catch (IllegalArgumentException malformed) {
                    log("FIND MY PHONE request rejected: malformed native request; no effect.");
                } finally { HalTransportSession.wipe(payload); HalTransportSession.wipe(frame); }
            }
        } else if (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(event.topic)) {
            if (event.protobufType == BulletinDistributorCodec.TYPE_DISMISS_ACTION) {
                log("WATCH ACTION: Notification dismissed on Apple Watch");
            } else if (event.protobufType == BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION) {
                log("WATCH ACTION: Notification supplementary action from Apple Watch");
            } else if (event.protobufType == BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION) {
                log("WATCH ACTION: Notification acknowledged on Apple Watch");
            } else if (event.protobufType == BulletinDistributorCodec.TYPE_SNOOZE_ACTION) {
                log("WATCH ACTION: Notification snoozed on Apple Watch");
            } else if (event.protobufType == BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH) {
                log("WATCH ACTION: Notification removed on Apple Watch");
            }
        } else if (IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(event.topic)) {
            log("WATCH BULLETIN SETTINGS RX: type=" + event.protobufType + " response=" + event.response
                    + "; identifiers/content logged=false.");
        } else if (IdsApplicationRoute.HEALTH_SYNC_SERVICE.equals(event.topic)) {
            log("WATCH TELEMETRY: Health sync packet received from Apple Watch");
            System.out.println("EVENT:HEALTH_UPDATE");
            System.out.flush();
        }
        logWatchTelemetryEvent(event);
    }

    void publishHealthRegistryObservation(IdsModernSessionCoordinator.SessionEvent event) {
        if(session.operationalPairingId==null || runner.clockFaceObservationEpoch==null || !runner.operationalSnapshotPublished
                || session.activePairingSessionRecord==null || !NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(event.topic)
                || event.protobufType!=NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                || !IdsUtunConnectionName.isClassCIdentifier(event.service))return;
        byte[] payload=event.payload(),frame=null;
        NanoRegistryPropertyCodec.PropertiesChanged snapshot=null;
        try {
            snapshot=NanoRegistryPropertyCodec.decodePropertiesChanged(payload);
            publishWatchDeviceProperties(snapshot);
            // A health observation needs both endpoint UUIDs. Legacy S3 pairs
            // may carry no peer IDS identifier on the record (it lives in the
            // strategy extension or the IDS device-info exchange); calling
            // UUID.fromString(null) throws an NPE that aborts the entire paired
            // reconnect. Skip this optional observation instead of crashing.
            String localIdsId = session.activePairingSessionRecord.localIdsDeviceUuid();
            String peerIdsId = session.activePairingSessionRecord.peerIdsDeviceId();
            if (localIdsId == null || localIdsId.isBlank()
                    || peerIdsId == null || peerIdsId.isBlank()) {
                log("HEALTH registry observation unavailable: endpoint IDS identity unknown; values logged=false.");
                return;
            }
            var observation=HealthRegistryObservationCodec.fromSnapshot(UUID.fromString(session.operationalPairingId),
                    runner.clockFaceObservationEpoch,UUID.fromString(localIdsId),
                    UUID.fromString(peerIdsId),snapshot);
            frame=HealthRegistryObservationCodec.encode(observation);
            System.out.println(HealthRegistryObservationCodec.PREFIX+BridgeBase64.encodeToString(frame,BridgeBase64.NO_WRAP));System.out.flush();
        } catch(IllegalArgumentException invalid) {
            log("HEALTH registry observation unavailable: "+(snapshot==null?"snapshot malformed":HealthRegistryObservationCodec.describe(snapshot))
                    +"; values logged=false.");
        } finally { if(snapshot!=null)snapshot.destroy();HalTransportSession.wipe(payload);HalTransportSession.wipe(frame); }
    }

    private void publishWatchDeviceProperties(NanoRegistryPropertyCodec.PropertiesChanged snapshot) {
        try {
            WatchHardwareProperties.Properties props = WatchHardwareProperties.fromSnapshot(snapshot);
            if (props.udid() != null) {
                runner.observedWatchUdid = props.udid();
            }
            if (!props.isEmpty()) {
                System.out.println(WatchHardwareProperties.PREFIX + WatchHardwareProperties.encodeJson(props));
                System.out.flush();
            }
        } catch (IllegalArgumentException ignored) {
            // Never log serial numbers, UDIDs, or MAC addresses; ignore malformed optional hardware properties.
        }
    }

    void queuePhonePingReply(FindMyPhoneIpcCodec.Result result) {
        if (runner.pendingPhoneReplies.size() >= 16) {
            log("FIND MY PHONE reply queue full; delivery unconfirmed.");
        } else runner.pendingPhoneReplies.add(result);
    }

    void drainPhonePingReplies(int remoteCid) {
        FindMyPhoneIpcCodec.Result result;
        while ((result = FIND_MY_PHONE_RESULTS.poll()) != null) {
            var request = runner.findMyPhone.complete(result, BridgeClock.elapsedRealtime());
            if (request != null) queuePhonePingReply(new FindMyPhoneIpcCodec.Result(
                    request.epoch(), request.messageId(), request.type(), result.didPlay()));
            else log("FIND MY PHONE result ignored: wrong epoch/id/type, expired or already completed.");
        }
        if (runner.activeIdsBridge == null) return;
        while ((result = runner.pendingPhoneReplies.poll()) != null) {
            if (!runner.findMyPhone.current(result.epoch())) continue;
            byte[] payload = new FindMyLocalDeviceCodec.PlaySoundResponse(result.didPlay()).encode();
            try {
                runner.outputProcessor.processModernIdsOutput(runner.activeIdsBridge.sendFindMyLocalResponse(
                        result.type(), payload, result.messageId()), remoteCid, "FIND MY PHONE RESULT");
                runner.flushPendingIdsFrames(remoteCid);
                log("FIND MY PHONE RESULT sent: type=" + result.type() + " didPlay=" + result.didPlay()
                        + " response=true; actual phone effect, not a transport ACK.");
            } catch (Exception failure) {
                log("FIND MY PHONE reply send failed: " + failure.getClass().getSimpleName()
                        + "; effect will not be replayed.");
            } finally { HalTransportSession.wipe(payload); }
        }
    }

    private static void logWatchUnpairRequest(IdsModernSessionCoordinator.SessionEvent event) {
        byte[] payload = event.payload();
        try {
            NanoRegistryClassDCodec.DeviceWillUnpairRequest request =
                    NanoRegistryClassDWireCodec.decodeDeviceWillUnpairRequest(payload);
            String reason = request.abortReason == null
                    ? "none" : request.abortReason.replaceAll("\\p{Cntrl}", " ");
            log("WATCH UNPAIR REQUEST RX: the Watch says it will unpair; obliterate="
                    + request.shouldObliterate
                    + " pairingFailureCode=" + request.pairingFailureCode
                    + " brick=" + request.shouldBrick
                    + " abortReason=" + reason.substring(0, Math.min(200, reason.length()))
                    + "; advertised name logged=false.");
        } catch (IllegalArgumentException rejected) {
            log("WATCH UNPAIR REQUEST RX: decode failed: " + rejected.getMessage());
        } finally {
            HalTransportSession.wipe(payload);
        }
    }

    void logWatchRegistryState(IdsModernSessionCoordinator.SessionEvent event) {
        if (NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(event.topic)
                && event.protobufType == NanoRegistryClassDCodec.TYPE_DEVICE_WILL_UNPAIR
                && !event.response) {
            logWatchUnpairRequest(event);
            return;
        }
        if (NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(event.topic)
                && event.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE) {
            log("WATCH PAIRING MODE RX: response=" + event.response + "; payload logged=false.");
            return;
        }
        if (!NanoRegistryPropertyCodec.CLASS_C_SERVICE.equals(event.topic)
                && !NanoRegistryPropertyCodec.CLASS_D_SERVICE.equals(event.topic)) return;
        if (event.protobufType != NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                && !(event.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST
                && event.response)) return;
        byte[] payload = event.payload();
        NanoRegistryPropertyCodec.ApplicationMessage decoded = null;
        try {
            decoded = event.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED
                    ? NanoRegistryPropertyCodec.decodePropertiesChanged(payload)
                    : NanoRegistryPropertyCodec.decodePropertyResponse(payload);
            List<NanoRegistryPropertyCodec.Property> properties =
                    decoded instanceof NanoRegistryPropertyCodec.PropertiesChanged changed
                            ? changed.properties
                            : ((NanoRegistryPropertyCodec.PropertyResponse) decoded).properties;
            StringBuilder state = new StringBuilder();
            int matchingKeys = 0;
            int numberValues = 0;
            int stringValues = 0;
            int dataValues = 0;
            for (NanoRegistryPropertyCodec.Property property : properties) {
                if (property.value != null) {
                    if (property.value.numberValue != null) numberValues++;
                    if (property.value.stringValue != null) stringValues++;
                    if (property.value.dataValue != null) dataValues++;
                }
                if (!List.of("isSetup", "isPaired", "compatibilityState", "pairingMode",
                        "status", "isActive", "isConnected").contains(property.name)) continue;
                matchingKeys++;
                if (property.value == null || property.value.isError
                        || (property.value.hasIsSet && !property.value.isSet)
                        || property.value.numberValue == null) {
                    state.append(' ').append(property.name).append("=unavailable");
                    continue;
                }
                NanoRegistryPropertyCodec.NumberValue value = property.value.numberValue;
                Object scalar = null;
                if (value.boolValue != null) scalar = value.boolValue;
                else if (value.int32Value != null) scalar = value.int32Value;
                else if (value.int64Value != null) scalar = value.int64Value;
                state.append(' ').append(property.name).append('=').append(
                        scalar != null ? scalar : "unsupported-number");
            }
            log("WATCH REGISTRY RX: type=" + event.protobufType + " response=" + event.response
                    + " properties=" + properties.size() + " setupKeys=" + matchingKeys
                    + " numberValues=" + numberValues + " stringValues=" + stringValues
                    + " dataValues=" + dataValues + state
                    + " names=" + properties.stream().map(property -> property.name)
                            .collect(java.util.stream.Collectors.toList())
                    + "; other values logged=false.");
        } catch (IllegalArgumentException rejected) {
            log("WATCH REGISTRY RX: decode failed: " + rejected.getMessage());
        } finally {
            if (decoded != null) decoded.destroy();
            HalTransportSession.wipe(payload);
        }
    }

    void logWatchTelemetryEvent(
            IdsModernSessionCoordinator.SessionEvent event) {
        if (event == null || event.topic == null) {
            return;
        }
        if (event.type != IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                && event.type != IdsModernSessionCoordinator.EventType.DATA_RECEIVED) {
            return;
        }
        if (event.topic.endsWith("sharing.paireddevice")) {
            byte[] statePayload = event.payload();
            try {
                Object state = OpackDecoder.decode(statePayload);
                log("WATCH STATE RX: sharing.paireddevice type=" + event.protobufType
                        + " " + OpackDecoder.summarize(state));
            } catch (IllegalArgumentException undecodable) {
                log("WATCH STATE RX: sharing.paireddevice type=" + event.protobufType
                        + " not OPACK; " + ProtobufTelemetry.describe(statePayload));
            } finally { HalTransportSession.wipe(statePayload); }
        } else if (event.topic.endsWith("ct.commcenter.sim")
                || event.topic.endsWith("pushproxy")
                || event.topic.endsWith("phonecontinuity")) {
            byte[] telemetryPayload = event.payload();
            try {
                log("WATCH TELEMETRY RX: topic=" + ModernIdsOutputProcessor.idsTopicLogLabel(event.topic)
                        + " type=" + event.protobufType + " "
                        + ProtobufTelemetry.describe(telemetryPayload));
            } finally { HalTransportSession.wipe(telemetryPayload); }
        }
    }

    private static final int MAX_WC_COMMANDS_PER_TICK = 4;

    void drainWatchConnectivityCommands(int remoteCid) {
        if (runner.activeIdsBridge == null
                || !runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || session.wcOutboundCommands.isEmpty()) {
            return;
        }
        UUID pair;
        try {
            pair = UUID.fromString(session.operationalPairingId);
        } catch (IllegalArgumentException invalid) {
            return;
        }
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchConnectivitySession wc = runner.ensureWatchConnectivitySession(pair, epoch);
        for (int drained = 0; drained < MAX_WC_COMMANDS_PER_TICK; drained++) {
            String cmd = session.wcOutboundCommands.poll();
            if (cmd == null) {
                break;
            }
            try {
                long nowMono = BridgeClock.elapsedRealtime();
                long nowWall = System.currentTimeMillis();
                if (cmd.startsWith(WatchConnectivityCodec.CMD_SET_ALLOWLIST_PREFIX)) {
                    java.util.Set<String> allowlist = WatchConnectivityCodec.parseSetAllowlistCommand(cmd);
                    runner.activeIdsBridge.enableWatchConnectivity(wc.resourceDir(), allowlist);
                    applyWatchConnectivityStep(wc.setAllowlist(allowlist, true, nowWall), remoteCid);
                    log("WC ALLOWLIST UPDATED: count=" + allowlist.size() + "; bundleIds logged=false.");
                } else if (cmd.startsWith(WatchConnectivityCodec.CMD_SEND_STAGED_PREFIX)) {
                    WatchConnectivityCodec.StagedRef ref = WatchConnectivityCodec.parseSendStagedCommand(cmd);
                    applyWatchConnectivityStep(
                            wc.handleSendStagedCommand(
                                    ref,
                                    runner.activeIdsBridge::allocateResourceTransfer,
                                    nowMono,
                                    nowWall),
                            remoteCid);
                } else if (cmd.startsWith(WatchConnectivityCodec.CMD_CANCEL_TRANSFER_PREFIX)) {
                    String transferId = WatchConnectivityCodec.parseCancelTransferCommand(cmd);
                    applyWatchConnectivityStep(wc.handleCancelTransferCommand(transferId, nowWall), remoteCid);
                }
            } catch (Exception err) {
                log("WC COMMAND ERROR: " + err.getClass().getSimpleName() + "; payload logged=false.");
            }
        }
    }

    void pollWatchConnectivity(int remoteCid) {
        WatchConnectivitySession wc = runner.watchConnectivity;
        if (wc == null || runner.activeIdsBridge == null || !runner.operationalSnapshotPublished) {
            return;
        }
        boolean canSendChunk =
                runner.activeIdsBridge.ertmOutstandingCount() < L2capErtmSession.TARGET_TX_WINDOW - 8
                        && !runner.activeIdsBridge.ertmTransmitBlocked()
                        && runner.activeIdsBridge.deferredIpv6Count() == 0
                        && runner.activeIdsBridge.tcpUnacknowledgedSendBytes() < 64L * 1024L
                        && runner.activeIdsBridge.watchConnectivityPendingFrameCount() < 64;
        try {
            applyWatchConnectivityStep(
                    wc.poll(BridgeClock.elapsedRealtime(), System.currentTimeMillis(), canSendChunk),
                    remoteCid);
        } catch (Exception err) {
            log("WC POLL WARNING: " + err.getClass().getSimpleName() + "; payload logged=false.");
        }
    }

    void applyWatchConnectivityStep(WatchConnectivitySession.StepOutput step, int remoteCid) throws Exception {
        if (step == null) {
            return;
        }
        WatchConnectivitySession wc = runner.watchConnectivity;
        try (step) {
            boolean sentAny = false;
            if (runner.activeIdsBridge != null) {
                for (WatchConnectivitySession.AppAckToSend ack : step.appAcks) {
                    NormalLinkIdsSessionBridge.Output sent =
                            runner.activeIdsBridge.sendWatchConnectivityAppAck(ack.topic(), ack.messageUuid());
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WC APP ACK TX");
                    sentAny = true;
                }
                for (WatchConnectivitySession.ProtobufToSend proto : step.protobufs) {
                    byte[] payload = proto.payload();
                    try {
                        long nowWall = System.currentTimeMillis();
                        NormalLinkIdsSessionBridge.Output sent =
                                runner.activeIdsBridge.sendWatchConnectivityProtobuf(
                                        proto.topic,
                                        proto.protobufType,
                                        payload,
                                        proto.expectsPeerResponse,
                                        proto.wantsAppAck,
                                        proto.peerResponseIdentifier,
                                        proto.timeoutSeconds,
                                        nowWall);
                        String msgUuid = extractProtobufSentUuid(sent, proto.topic, proto.protobufType);
                        if (wc != null && msgUuid != null) {
                            wc.registerOutboundMessageUuid(proto, msgUuid, BridgeClock.elapsedRealtime());
                        }
                        runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WC PROTOBUF TX");
                        sentAny = true;
                    } finally {
                        HalTransportSession.wipe(payload);
                    }
                }
                for (IdsResourceTransferSender.OutboundFrame frame : step.resourceFrames) {
                    NormalLinkIdsSessionBridge.Output sent =
                            runner.activeIdsBridge.sendWatchConnectivityResourceFrame(frame);
                    runner.outputProcessor.processModernIdsOutput(sent, remoteCid, "WC RESOURCE TX");
                    sentAny = true;
                }
            }
            if (sentAny) {
                runner.flushPendingIdsFrames(remoteCid);
            }
            if (session.operationalPairingId != null) {
                for (Path file : step.filesToPrepareAccess) {
                    try {
                        WatchConnectivityResourceAccess.prepareWcResource(
                                BridgePaths.files(), session.operationalPairingId, file);
                    } catch (Exception unavailable) {
                        log("WC RESOURCE ACCESS preparation warning: "
                                + unavailable.getClass().getSimpleName() + "; path logged=false.");
                    }
                }
            }
            for (WatchConnectivityCodec.Event ev : step.events) {
                publishWatchConnectivityEvent(ev);
            }
            if (step.stateChanged && wc != null) {
                publishWatchConnectivityState(wc.snapshot(System.currentTimeMillis()));
            }
        }
    }

    void publishWatchConnectivityState(WatchConnectivityCodec.LiveState state) {
        if (state == null) {
            return;
        }
        byte[] utf8 = null;
        try {
            utf8 = WatchConnectivityCodec.encodeStateUtf8(state);
            System.out.println(WatchConnectivityCodec.BRIDGE_STATE_PREFIX
                    + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } catch (IllegalArgumentException invalid) {
            log("WC STATE publish skipped: encoding rejected; payload logged=false.");
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }

    void publishWatchConnectivityEvent(WatchConnectivityCodec.Event event) {
        if (event == null) {
            return;
        }
        byte[] utf8 = null;
        try {
            utf8 = WatchConnectivityCodec.encodeEventUtf8(event);
            System.out.println(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX
                    + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } catch (IllegalArgumentException invalid) {
            log("WC EVENT publish skipped: encoding rejected; payload logged=false.");
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }
}
