package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import static dev.applewatchandroid.bridge.ProtocolHost.*;


/** Outbound/inbound IDS application services: Wi-Fi, Health, ClockFace, Pigment/Monogram, FindMy, OTA, Sysdiagnose. */
final class ModernIdsAppServiceBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;
    private final ModernIdsAppConduitBridge appConduit;
    private final ModernIdsWatchStorageAndPrefsBridge storageAndPrefs;
    private final ModernIdsWatchConnectivityBridge watchConnectivity;
    private final ModernIdsWatchAccountBridge watchAccount;
    private final ModernIdsWatchAccountSyncBridge watchAccountSync;
    private final ModernIdsWalletBridge wallet;

    /** WatchOS 10 peers (max <= 21) may alias bulletin session replies. */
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
        this.appConduit = new ModernIdsAppConduitBridge(session, runner);
        this.storageAndPrefs = new ModernIdsWatchStorageAndPrefsBridge(session, runner);
        this.watchConnectivity = new ModernIdsWatchConnectivityBridge(session, runner);
        this.watchAccount = new ModernIdsWatchAccountBridge(session, runner);
        this.watchAccountSync = new ModernIdsWatchAccountSyncBridge(
                session, runner, watchAccount::sendInternalAccountsRefresh, watchAccount::pollWatchAccount);
        this.watchAccount.attachSyncBridge(this.watchAccountSync);
        this.wallet = new ModernIdsWalletBridge(session, runner);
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
        advanceEventKitSync(remoteCid);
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
                        && IdsEncryptedChannelPolicy.isAppConduitService(msg.topic)
                        && WatchAppInstallCodec.isAppInstallCommand(msg.request.command())) {
                    appConduit.handleInstallCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null && AppSyncConduitCodec.isTopic(msg.topic)) {
                    appConduit.handleAppSyncCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && NanoSystemSettingsDiagnostics.TOPIC.equals(msg.topic)
                        && WatchStorageCodec.isCommand(msg.request.command())) {
                    storageAndPrefs.handleStorageCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && NanoSystemSettingsDiagnostics.TOPIC.equals(msg.topic)
                        && WatchAccountsInfoCodec.COMMAND_REFRESH.equals(msg.request.command())) {
                    watchAccount.handleAccountsCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && IdsApplicationRoute.ANISETTE_SERVICE.equals(msg.topic)
                        && WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE.equals(msg.request.command())) {
                    watchAccount.handleAnisetteCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && IdsApplicationRoute.ANISETTE_SERVICE.equals(msg.topic)
                        && WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL.equals(msg.request.command())) {
                    watchAccount.handleAuthMaterialCommand(msg, remoteCid);
                    continue;
                }
                if (msg.accountSync != null
                        && IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE.equals(msg.topic)) {
                    watchAccountSync.handleAccountsSyncCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && (IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE.equals(msg.topic)
                                || IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE.equals(msg.topic))
                        && WatchWalletSyncCodec.isCommand(msg.request.command())) {
                    wallet.handleWalletCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && IdsApplicationRoute.PREFERENCE_SYNC_SERVICE.equals(msg.topic)
                        && WatchAppPreferencesCodec.isCommand(msg.request.command())) {
                    storageAndPrefs.handleAppPrefsCommand(msg, remoteCid);
                    continue;
                }
                if (msg.request != null
                        && IdsApplicationRoute.PREFERENCE_SYNC_SERVICE.equals(msg.topic)
                        && NativeWeatherLocationsCodec.matchesCommand(msg.request.command())) {
                    storageAndPrefs.handleWeatherLocationsCommand(msg, remoteCid);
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
                if (msg.request != null && EventKitCalendarCommand.isCommand(msg.request.command())) {
                    beginEventKitCalendarSync(msg.request, remoteCid);
                    continue;
                }
                if ((NativeAutoUnlockWire.topic(msg.topic) || NativePairedUnlockAction.TOPIC.equals(msg.topic))
                        && (msg.request == null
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
                    if (SoftwareUpdateSession.QUERY_COMMAND.equals(updateCommand)
                            || SoftwareUpdateSession.SCAN_COMMAND.equals(updateCommand)
                            || SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND.equals(updateCommand)) {
                        runner.outputProcessor.clearTermsFetchCooldown();
                    }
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
                                    BulletinDistributorCodec.ImageTransferMode.TYPE01_GZIP) : null) {
                        if (image != null) {
                            log("BULLETIN IMAGE TRANSFER: mode=type01_gzip resourceBytes="
                                    + image.resource().length + " compressed=" + image.compressed()
                                    + "; bytes logged=false.");
                            runner.outputProcessor.processModernIdsOutput(
                                    runner.activeIdsBridge.sendBulletinImageResource(
                                            image.resource(), image.compressed()),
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
                                    : NativePairedUnlockAction.TOPIC.equals(msg.topic)
                                    ? NativePairedUnlockAction.REQUEST_COMPLETED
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
                if (!retained) {
                    msg.destroy();
                }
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
        storageAndPrefs.sendWatchStorageProtobuf(storage, kind, payload, request, bundleId, remoteCid, label);
    }

    void handleStartWatchAppInstall(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            int remoteCid) throws Exception {
        appConduit.handleStartWatchAppInstall(pair, epoch, request, remoteCid);
    }

    void pollAppConduitCatalog() {
        appConduit.pollCatalog();
    }

    void onWatchAccountSessionReset(String errorCode) {
        watchAccount.onSessionReset(errorCode);
    }

    void pollAppConduitInstall(int remoteCid) {
        appConduit.pollInstall(remoteCid);
    }

    void applyAppConduitInstallStep(
            AppConduitInstallSession install,
            AppConduitInstallSession.StepOutput step,
            int remoteCid) throws Exception {
        appConduit.applyInstallStep(install, step, remoteCid);
    }

    void publishWatchAppInstall(WatchAppInstallCodec.InstallSnapshot snapshot) {
        appConduit.publishInstall(snapshot);
    }

    void handleAppConduitProfileCommand(
            UUID pair,
            UUID epoch,
            BridgeCommandCodec.Request request,
            int remoteCid) throws Exception {
        appConduit.handleProfileCommand(pair, epoch, request, remoteCid);
    }

    String sendAppConduitProfileFrames(
            AppConduitProfileSession profiles,
            List<AppConduitProfileSession.OutboundFrame> frames,
            UUID trackedRequestId,
            String wireTopic,
            int remoteCid,
            String label) throws Exception {
        return appConduit.sendProfileFrames(profiles, frames, trackedRequestId, wireTopic, remoteCid, label);
    }

    void publishWatchProfiles(WatchAppInstallCodec.ProfilesSnapshot snapshot) {
        appConduit.publishProfiles(snapshot);
    }

    static Path resolveSafeStagedFile(Path stagingDir, String fileName, long maxBytes) throws IOException {
        return DurableFileIo.resolveSafeStagedFile(stagingDir, fileName, 1L, maxBytes, "Staged");
    }

    static String computeFileSha256Streaming(Path file, long maxBytes) throws IOException {
        return DurableFileIo.computeFileSha256Hex(file, maxBytes);
    }

    String sendAppConduitFrames(
            AppConduitCatalogSession catalog,
            List<AppConduitCatalogSession.OutboundFrame> frames,
            UUID trackedRequestId,
            String wireTopic,
            int remoteCid,
            String label) throws Exception {
        return appConduit.sendCatalogFrames(catalog, frames, trackedRequestId, wireTopic, remoteCid, label);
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

    static double eventKitSessionTimeoutSeconds(BridgeCommandCodec.Request request, long now) {
        if (request == null) throw new IllegalArgumentException("Missing EventKit sync request");
        long remainingMs = request.deadlineMs() - now;
        double timeoutSeconds = Math.min(EventKitCalendarCommand.SESSION_TIMEOUT_SECONDS,
                remainingMs / 1000.0 - 2.0);
        if (!Double.isFinite(timeoutSeconds) || timeoutSeconds < EventKitSyncProtocol.MIN_TIMEOUT) {
            throw new IllegalStateException("EventKit sync request has insufficient time remaining");
        }
        return timeoutSeconds;
    }

    void beginEventKitCalendarSync(BridgeCommandCodec.Request request, int remoteCid) throws Exception {
        if (request == null || !EventKitCalendarCommand.isCommand(request.command())) {
            throw new IllegalArgumentException("Expected EventKit calendar sync command");
        }
        if (!OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime())) {
            throw new IllegalStateException("EventKit sync request is no longer active");
        }
        if (session.activePairingSessionRecord == null || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null || runner.activeIdsBridge == null
                || !runner.operationalSnapshotPublished
                || !request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalStateException("EventKit sync outside active operational transport");
        }
        if (runner.eventKitSync != null && !runner.eventKitSync.terminal()) {
            throw new IllegalStateException("EventKit sync is already active");
        }
        long startedAt = BridgeClock.elapsedRealtime();
        double timeoutSeconds = eventKitSessionTimeoutSeconds(request, startedAt);
        UUID pair = UUID.fromString(session.operationalPairingId);
        var snapshot = EventKitCalendarCommand.parse(request.command());
        var changes = EventKitCalendarCommand.changes(pair, snapshot);
        boolean handedOff = false;
        try {
            long unixMs = System.currentTimeMillis();
            String syncSession = java.time.format.DateTimeFormatter.ofPattern("'P'uuuu-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT)
                    .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(unixMs));
            EventKitSyncSession sync = new EventKitSyncSession(pair, request.epoch(), null, syncSession,
                    true, timeoutSeconds, changes, startedAt);
            runner.eventKitSync = sync;
            runner.eventKitSyncRequest = request;
            handedOff = true;
            log("EVENTKIT CALENDAR SYNC begin: session=" + syncSession + " calendars=" + snapshot.calendars().size()
                    + " events=" + snapshot.events().size() + " changes=" + changes.size()
                    + " timeout=" + timeoutSeconds + " reset=true; details logged=false.");
        } finally {
            if (!handedOff) {
                EventKitCalendarCommand.wipeChanges(changes);
            }
        }
        advanceEventKitSync(remoteCid);
    }

    void advanceEventKitSync(int remoteCid) {
        EventKitSyncSession sync = runner.eventKitSync;
        if (sync == null) return;
        try {
            long now = BridgeClock.elapsedRealtime();
            sync.tick(now);
            boolean requestActive = runner.eventKitSyncRequest != null
                    && OPERATIONAL_REQUESTS.isPending(runner.eventKitSyncRequest, now);
            if (!requestActive || runner.activeIdsBridge == null || session.operationalPairingId == null
                    || !sync.pair().toString().equals(session.operationalPairingId)
                    || !sync.epoch().equals(runner.clockFaceObservationEpoch)) {
                sync.disconnected();
            }
            var stage = sync.stage();
            if (stage == EventKitSyncSession.Stage.START_READY
                    || stage == EventKitSyncSession.Stage.BATCH_READY
                    || stage == EventKitSyncSession.Stage.END_READY) {
                byte[] header = eventKitClient().reserveHeader(System.currentTimeMillis(), false);
                byte[] packet = null;
                try {
                    var identity = ClockFaceSyncHeaderCodec.decode(header);
                    log("EVENTKIT SYNC header: stage=" + stage + " seq=" + identity.sequence()
                            + " clocks=" + identity.clocks().size()
                            + " selfClock=" + identity.clocks().get(identity.peer())
                            + " watchPeerKnown=" + (sync.watchPeer() != null)
                            + " ageMs=" + (System.currentTimeMillis()
                            - Math.round(identity.timestamp() * 1000.0 + ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS)));
                    packet = sync.prepare(header, BridgeClock.elapsedRealtime());
                    try (var out = runner.activeIdsBridge.sendEventKitSyncRequest(packet)) {
                        String identifier = null;
                        for (var event : out.idsEvents()) {
                            if (event.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                                    && NativeEventKitSyncCodec.TOPIC.equals(event.topic)) {
                                identifier = event.messageUuid;
                                break;
                            }
                        }
                        if (identifier == null) throw new IllegalStateException("EventKit sync has no IDS response identifier");
                        sync.sent(UUID.fromString(identifier), BridgeClock.elapsedRealtime());
                        if (stage == EventKitSyncSession.Stage.START_READY && runner.eventKitSyncRequest != null) {
                            OPERATIONAL_REQUESTS.idsQueued(runner.eventKitSyncRequest, NativeEventKitSyncCodec.TOPIC,
                                    identifier, EventKitSyncProtocol.START);
                        }
                        log("EVENTKIT SYNC TX: stage=" + sync.stage() + " bytes=" + packet.length
                                + " session=" + sync.session());
                        runner.outputProcessor.processModernIdsOutput(out, remoteCid, "EVENTKIT SYNC TX");
                        runner.flushPendingIdsFrames(remoteCid);
                    }
                } finally {
                    HalTransportSession.wipe(header);
                    HalTransportSession.wipe(packet);
                }
            }
        } catch (Exception failure) {
            boolean sent = sync.hasSentPacket();
            if (runner.eventKitSync != null) runner.eventKitSync.disconnected();
            log((sent ? "EVENTKIT SYNC outcome unknown: " : "EVENTKIT SYNC failed before send: ")
                    + safeMessage(failure));
        }
        finishEventKitSyncIfTerminal();
    }

    void finishEventKitSyncIfTerminal() {
        EventKitSyncSession sync = runner.eventKitSync;
        if (sync == null || !sync.terminal()) return;
        log("EVENTKIT SYNC result: stage=" + sync.stage() + " session=" + sync.session()
                + (sync.stage() == EventKitSyncSession.Stage.APPLIED
                ? "; Watch accepted reset END." : "; not applied."));
        if (runner.eventKitSyncRequest != null) {
            var status = sync.stage() == EventKitSyncSession.Stage.APPLIED
                    ? BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED
                    : sync.stage() == EventKitSyncSession.Stage.REJECTED
                    ? BridgeCommandCodec.Stage.REJECTED
                    : !sync.hasSentPacket()
                    ? BridgeCommandCodec.Stage.FAILED
                    : BridgeCommandCodec.Stage.UNKNOWN;
            if (OPERATIONAL_REQUESTS.complete(runner.eventKitSyncRequest.id(),
                    runner.eventKitSyncRequest.epoch(), status)) {
                publishCommandStatus(new BridgeCommandCodec.Status(runner.eventKitSyncRequest.id(),
                        runner.eventKitSyncRequest.epoch(), status));
            }
        }
        sync.close();
        runner.eventKitSync = null;
        runner.eventKitSyncRequest = null;
    }

    void clearEventKitSyncOnDisconnect() {
        if (runner.eventKitSync != null) {
            runner.eventKitSync.disconnected();
            finishEventKitSyncIfTerminal();
        }
    }

    ClockFaceSyncClient eventKitClient() {
        if (session.activePairingSessionRecord == null) throw new IllegalStateException("No durable eventkit pair");
        return new ClockFaceSyncClient(BridgePaths.files().resolve("eventkit-client"),
                OperationalSessionPolicy.pairingId(session.activePairingSessionRecord));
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
                || !runner.idsDeviceInfoExchange.hasVerifiedPeerIdentity()
                || session.activePairingSessionRecord == null) return;
        String localIdsId = session.activePairingSessionRecord.localIdsDeviceUuid();
        String peerIdsId = session.activePairingSessionRecord.peerIdsDeviceId();
        if (localIdsId == null || localIdsId.isBlank() || peerIdsId == null || peerIdsId.isBlank()) return;
        byte[] key = runner.idsDeviceInfoExchange.peerClassAPublicKey(), frame = null;
        try (var identity = new HealthPeerIdentityCodec.Identity(UUID.fromString(session.operationalPairingId),
                runner.clockFaceObservationEpoch, UUID.fromString(localIdsId),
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
        return storageAndPrefs.appPreferencesMirror(pair);
    }

    void publishAppPreferencesMirror() throws IOException {
        storageAndPrefs.publishAppPreferencesMirror();
    }

    WeatherLocationsMirror weatherLocationsMirror(UUID pair) throws IOException {
        return storageAndPrefs.weatherLocationsMirror(pair);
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
                try {
                    if (weatherLocationsMirror(pigmentOwner).observe(envelope.message, false, now)) {
                        log("WEATHER LOCATIONS WATCH DATA RX: observed=true; names/coords logged=false.");
                    }
                } catch (IOException invalid) {
                    log("WEATHER LOCATIONS MIRROR update unavailable; names/coords logged=false.");
                }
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
                try {
                    if (weatherLocationsMirror(prefOwner).observe(backup, true, now)) {
                        log("WEATHER LOCATIONS WATCH DATA RX: observed=true; names/coords logged=false.");
                    }
                } catch (IOException invalid) {
                    log("WEATHER LOCATIONS MIRROR backup update unavailable; names/coords logged=false.");
                }
                if (runner.operationalSnapshotPublished) {
                    List<WatchAlarmChangeHint.Action> alarmActions = WatchAlarmChangeHint.events(backup, now);
                    if (alarmActions != null) {
                        for (String line : WatchAlarmChangeHint.formatLines(alarmActions)) {
                            System.out.println(line);
                        }
                        System.out.flush();
                        log("WATCH ALARM BACKUP: hint emitted; actions=" + alarmActions.size()
                                + "; labels/times logged=false.");
                    }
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
        if (NativePairedUnlockAction.TOPIC.equals(event.topic)
                && event.protobufType == NativePairedUnlockAction.REQUEST_COMPLETED
                && runner.operationalSnapshotPublished
                && session.watchUnlock.encrypted()) {
            byte[] actionPayload = event.payload();
            try {
                NativePairedUnlockAction.Result result =
                        NativePairedUnlockAction.decodeRequestCompleted(actionPayload);
                boolean ok = result.success() && !result.hasError();
                System.out.println(NativePairedUnlockAction.RESULT_PREFIX + (ok ? "ok" : "failed"));
                System.out.flush();
                log("PAIRED UNLOCK SETUP RESULT: ok=" + ok + " hasError=" + result.hasError()
                        + "; payload logged=false.");
            } catch (IllegalArgumentException malformed) {
                log("PAIRED UNLOCK SETUP RESULT rejected: malformed completion; payload logged=false.");
            } finally {
                HalTransportSession.wipe(actionPayload);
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
            HealthRegistryObservationCodec.UnboundObservation unbound =
                    HealthRegistryObservationCodec.extractUnbound(snapshot);
            // A health observation needs both endpoint UUIDs. Legacy S3 pairs
            // omit 0xBDDF at pairing time and learn the peer IDS UUID from
            // authenticated command 12; defer the validated full snapshot until
            // peerIdsDeviceId is persisted.
            String localIdsId = session.activePairingSessionRecord.localIdsDeviceUuid();
            String peerIdsId = session.activePairingSessionRecord.peerIdsDeviceId();
            if (localIdsId == null || localIdsId.isBlank()) {
                log("HEALTH registry observation unavailable: endpoint IDS identity unknown; values logged=false.");
                return;
            }
            if (peerIdsId == null || peerIdsId.isBlank()) {
                if (session.activePairingSessionRecord.isLegacyStrategy()) {
                    runner.pendingHealthRegistryObservation = unbound;
                    runner.pendingHealthRegistryEpoch = runner.clockFaceObservationEpoch;
                    log("HEALTH registry observation deferred: waiting for Legacy S3 peer IDS identity; values logged=false.");
                } else {
                    log("HEALTH registry observation unavailable: endpoint IDS identity unknown; values logged=false.");
                }
                return;
            }
            runner.clearPendingHealthRegistryObservation();
            var observation = unbound.bind(UUID.fromString(session.operationalPairingId),
                    runner.clockFaceObservationEpoch, UUID.fromString(localIdsId),
                    UUID.fromString(peerIdsId));
            frame=HealthRegistryObservationCodec.encode(observation);
            System.out.println(HealthRegistryObservationCodec.PREFIX+BridgeBase64.encodeToString(frame,BridgeBase64.NO_WRAP));System.out.flush();
        } catch(IllegalArgumentException invalid) {
            log("HEALTH registry observation unavailable: "+(snapshot==null?"snapshot malformed":HealthRegistryObservationCodec.describe(snapshot))
                    +"; values logged=false.");
        } finally { if(snapshot!=null)snapshot.destroy();HalTransportSession.wipe(payload);HalTransportSession.wipe(frame); }
    }

    void publishPendingHealthRegistryObservation() {
        HealthRegistryObservationCodec.UnboundObservation pending = runner.pendingHealthRegistryObservation;
        if (pending == null) return;
        if (runner.clockFaceObservationEpoch == null
                || !runner.clockFaceObservationEpoch.equals(runner.pendingHealthRegistryEpoch)) {
            runner.clearPendingHealthRegistryObservation();
            return;
        }
        if (session.operationalPairingId == null || !runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null) {
            return;
        }
        String localIdsId = session.activePairingSessionRecord.localIdsDeviceUuid();
        String peerIdsId = session.activePairingSessionRecord.peerIdsDeviceId();
        if (localIdsId == null || localIdsId.isBlank() || peerIdsId == null || peerIdsId.isBlank()) {
            return;
        }
        runner.clearPendingHealthRegistryObservation();
        byte[] frame = null;
        try {
            var observation = pending.bind(UUID.fromString(session.operationalPairingId),
                    runner.clockFaceObservationEpoch, UUID.fromString(localIdsId),
                    UUID.fromString(peerIdsId));
            frame = HealthRegistryObservationCodec.encode(observation);
            System.out.println(HealthRegistryObservationCodec.PREFIX
                    + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            System.out.flush();
            log("HEALTH registry observation replayed after Legacy S3 peer IDS identity; values logged=false.");
        } catch (IllegalArgumentException invalid) {
            log("HEALTH registry observation unavailable: deferred snapshot rejected; values logged=false.");
        } finally {
            HalTransportSession.wipe(frame);
        }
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

    void drainWatchConnectivityCommands(int remoteCid) {
        watchConnectivity.drainWatchConnectivityCommands(remoteCid);
    }

    void pollWatchConnectivity(int remoteCid) {
        watchConnectivity.pollWatchConnectivity(remoteCid);
    }

    void applyWatchConnectivityStep(WatchConnectivitySession.StepOutput step, int remoteCid) throws Exception {
        watchConnectivity.applyWatchConnectivityStep(step, remoteCid);
    }

    void publishWatchConnectivityState(WatchConnectivityCodec.LiveState state) {
        watchConnectivity.publishWatchConnectivityState(state);
    }

    void publishWatchConnectivityEvent(WatchConnectivityCodec.Event event) {
        watchConnectivity.publishWatchConnectivityEvent(event);
    }

    void handleAccountsInfoResponse(IdsModernSessionCoordinator.SessionEvent event, byte[] nssPayload) {
        watchAccount.handleAccountsInfoResponse(event, nssPayload);
    }

    void handleAnisetteDictionaryEvent(IdsModernSessionCoordinator.SessionEvent event) {
        watchAccount.handleAnisetteDictionaryEvent(event);
    }

    void handleAccountsSyncDataEvent(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        watchAccountSync.handleAccountsSyncDataEvent(event, remoteCid);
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
        watchAccount.pollWatchAccountsOnly(nowElapsed, nowWall);
        watchAccountSync.pollWatchAccountSync(nowElapsed, nowWall, remoteCid);
    }

    void handlePassbookGeneralEvent(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        wallet.handlePassbookGeneralEvent(event, remoteCid);
    }

    void handlePassbookProvisioningEvent(IdsModernSessionCoordinator.SessionEvent event) {
        wallet.handlePassbookProvisioningEvent(event);
    }

    void observePairedUnlockStatusEvent(IdsModernSessionCoordinator.SessionEvent event) {
        wallet.observePairedUnlockStatusEvent(event);
    }

    void onOperationalReadyForWallet(int remoteCid) {
        wallet.onOperationalReady(remoteCid);
    }

    void pollWatchWallet(int remoteCid) {
        wallet.tick(remoteCid);
    }

    boolean watchWalletTransferActive() {
        return wallet.hasActiveTransfer();
    }

    void resetWatchWallet() {
        wallet.reset();
    }
}
