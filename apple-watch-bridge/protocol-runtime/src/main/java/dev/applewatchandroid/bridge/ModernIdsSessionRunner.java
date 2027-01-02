package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/**
 * Operational IDS/NanoRegistry/Health/ClockFace/Bulletin/FindMy/SoftwareUpdate transport loop
 * over the authenticated normal-link ERTM pipe.
 */
final class ModernIdsSessionRunner {
    private static final int MAX_STALE_FLOW_SEEDS = 16;

    static boolean isInternetRelayEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty("watch.internet.relay"));
    }

    static void allowLegacyS3InternetRelayFromKnownBuild(
            NormalLinkIdsSessionBridge bridge,
            PairingSessionRecord record) {
        if (bridge == null || !bridge.isLegacyS3()) {
            return;
        }
        if (record != null) {
            bridge.allowLegacyS3InternetRelay(record.peerBuildVersion());
        }
        bridge.allowLegacyS3InternetRelay(bridge.observedPeerBuildVersion());
    }
    private final HalTransportSession session;
    NormalLinkIdsSessionBridge activeIdsBridge;
    IdsBootstrapState activeIdsBootstrap;
    InitialWifiSyncWorker initialWifiSync = new InitialWifiSyncWorker(RootWifiNetworkReader::currentArchive);
    String initialWifiMessageUuid;
    boolean initialWifiReceiptLogged;
    boolean initialWifiUnavailableLogged;
    boolean operationalSnapshotPublished;
    NowPlayingSession nowPlaying;
    WeatherCompanionCatalog counterpartCatalog;
    final UUID mapsSender = UUID.randomUUID();
    volatile SoftwareUpdateSession softwareUpdate;
    final Object softwareUpdatePublishLock = new Object();
    boolean healthPeerIdentityPublished;
    HealthRegistryObservationCodec.UnboundObservation pendingHealthRegistryObservation;
    UUID pendingHealthRegistryEpoch;
    AppConduitCatalogSession appConduitCatalog;
    AppConduitInstallSession appConduitInstall;
    long appConduitInstallRevision;
    AppConduitProfileSession appConduitProfiles;
    volatile String observedAppSyncTopic;
    volatile String observedWatchUdid;
    WatchStorageSession watchStorageSession;
    WatchAccountSession watchAccountSession;
    WatchAccountSyncSession watchAccountSyncSession;
    WatchConnectivitySession watchConnectivity;
    UUID clockFaceObservationEpoch;
    ClockFaceSyncReceiver retainedClockFaceReceiver;
    String retainedClockFacePair;
    PigmentPreferenceMirror pigmentMirror;
    MonogramPreferenceMirror monogramMirror;
    WatchAppPreferencesMirror appPreferencesMirror;
    WeatherLocationsMirror weatherLocationsMirror;
    UUID monogramMirrorPair;
    UUID pigmentMirrorPair;
    UUID appPreferencesMirrorPair;
    UUID weatherLocationsMirrorPair;
    ClockFaceDeltaSession clockFaceDelta;
    BridgeCommandCodec.Request clockFaceDeltaRequest;
    BridgeCommandCodec.Request pendingSelectRequest;
    boolean clockFaceDeltaReadRequested;
    EventKitSyncSession eventKitSync;
    BridgeCommandCodec.Request eventKitSyncRequest;
    final BulletinTransportSession bulletinTransport = new BulletinTransportSession();
    final BulletinTransportSession bulletinSettingsTransport = new BulletinTransportSession();
    IdsDeviceInfoExchange idsDeviceInfoExchange;
    final NanoSystemSettingsDiagnostics nssDiagnostics = new NanoSystemSettingsDiagnostics();
    final FindMyLocalDeviceSession findMySession = new FindMyLocalDeviceSession();
    final FindMyPhoneSession findMyPhone = new FindMyPhoneSession();
    final ArrayDeque<FindMyPhoneIpcCodec.Result> pendingPhoneReplies = new ArrayDeque<>();
    final SysdiagnoseArchiveInventory sysdiagnoseInventory = new SysdiagnoseArchiveInventory();
    final SysdiagnoseCollection sysdiagnoseCollection = new SysdiagnoseCollection();
    final NativeWatchReboot watchReboot = new NativeWatchReboot();
    NanoRegistryReachabilityProbe nanoRegistryProbe = new NanoRegistryReachabilityProbe();
    boolean idsBootstrapBarrierPassed;
    boolean idsControlReadyObserved;
    boolean neighborAdvertised;
    int observedLegacySaGeneration;
    private boolean legacyLinkDirectorAckRecorded;
    private long legacyLinkDirectorAckAtMs;
    boolean legacyDeferredControlGraceLogged;
    private static final long LEGACY_DEFERRED_CONTROL_CLASS_A_GRACE_MS = 15_000L;
    boolean pairedKeyProbesStarted;
    int idsControlSilenceBounces;
    boolean idsControlRejectedByPolicy;
    boolean pendingNanoSetup;
    boolean pendingNanoSetupAtArmed;
    long pendingNanoSetupAtMs;
    boolean nanoSetupWaitLogArmed;
    long lastNanoSetupWaitLogMs;
    boolean deviceInfoWaitLogArmed;
    long lastDeviceInfoWaitLogMs;
    long lastPendingStallLogMs;
    long lastKeepalivePollMs = 0L;
    long lastTcpRetransmitMs;
    /** Effective link-power mode of the attached link; set on attach from the owning strategy. */
    WatchLinkPowerPolicy.Mode linkPowerMode = WatchLinkPowerPolicy.Mode.LEGACY;
    WatchLinkPowerPolicy.ErtmKeepalive ertmKeepalive =
            new WatchLinkPowerPolicy.ErtmKeepalive(WatchLinkPowerPolicy.Mode.LEGACY);
    final TcpRetransmitTimer operationalTcpTimer = new TcpRetransmitTimer();
    long sessionAttachEpochMs;
    int ertmStallTxSeq = -1;
    int ertmStallSends;
    long ertmStallNextMs;
    volatile boolean modernIdsReady;
    AirTrafficSessionController airTrafficSession;

    final ModernIdsAppServiceBridge appServices;
    final ModernCallRelay callRelay;
    final ModernIdsOutputProcessor outputProcessor;
    final ModernIdsMaintenanceController maintenance;

    ModernIdsSessionRunner(HalTransportSession session) {
        this.appServices = new ModernIdsAppServiceBridge(session, this);
        this.outputProcessor = new ModernIdsOutputProcessor(session, this);
        this.callRelay = new ModernCallRelay(session, this);
        this.maintenance = new ModernIdsMaintenanceController(session, this);
        this.session = session;
    }

    void clearPendingHealthRegistryObservation() {
        pendingHealthRegistryObservation = null;
        pendingHealthRegistryEpoch = null;
    }

    void cleanup() {
        clearPendingHealthRegistryObservation();
        outputProcessor.clearTermsFetchCooldown();
        callRelay.reset();
        initialWifiSync.close();
        findMyPhone.reset(null);
        pendingPhoneReplies.clear();
        session.clearPriorityOutboundAppMessages();
        session.clearAccountSyncOutboundMessages();
        String finalProbeStatus =
                nanoRegistryProbe.status() != NanoRegistryReachabilityProbe.Status.NOT_STARTED
                        ? nanoRegistryProbe.status().name()
                        : (session.legacyNanoRegistryProbeStatus != null
                                ? session.legacyNanoRegistryProbeStatus
                                : nanoRegistryProbe.status().name());
        boolean initialPropsObserved =
                session.postCommit.initialPropertiesReceived || session.legacyWatchPropertiesObserved;
        log("NANOREGISTRY PROBE FINAL: " + finalProbeStatus
                + "; initial Watch properties observed=" + initialPropsObserved);
        if (idsDeviceInfoExchange != null) {
            log("IDS DEVICE INFO FINAL: " + idsDeviceInfoExchange.summary());
            idsDeviceInfoExchange.close();
        }
        clearClockFaceDeltaOnDisconnect();
        clearEventKitSyncOnDisconnect();
        if (activeIdsBootstrap != null) {
            activeIdsBootstrap.close();
            activeIdsBootstrap = null;
        }
        appConduitCatalog = null;
        if (appConduitInstall != null) {
            appConduitInstall.destroy();
            appConduitInstall = null;
        }
        appConduitInstallRevision = 0L;
        appConduitProfiles = null;
        observedAppSyncTopic = null;
        observedWatchUdid = null;
        watchStorageSession = null;
        appServices.onWatchAccountSessionReset("SESSION_RESET");
        appServices.resetWatchWallet();
        if (watchAccountSession != null) {
            watchAccountSession.destroy();
            watchAccountSession = null;
        }
        if (watchAccountSyncSession != null) {
            watchAccountSyncSession.destroy();
            watchAccountSyncSession = null;
        }
        if (watchConnectivity != null) {
            watchConnectivity.destroy();
            watchConnectivity = null;
        }
        if (appPreferencesMirror != null) {
            appPreferencesMirror.destroy();
            appPreferencesMirror = null;
        }
        appPreferencesMirrorPair = null;
        if (weatherLocationsMirror != null) {
            weatherLocationsMirror.destroy();
            weatherLocationsMirror = null;
        }
        weatherLocationsMirrorPair = null;
        if (airTrafficSession != null) {
            log("IDS AIRTRAFFIC FINAL: " + airTrafficSession.summary());
            airTrafficSession.close();
            airTrafficSession = null;
        }
        if (activeIdsBridge != null) {
            try {
                long lastSeq = activeIdsBridge.ids().sequenceAllocator().peek();
                NwServiceConnectorSequenceStore.save(NwServiceConnectorSequenceStore.reserveAfter(lastSeq));
            } catch (RuntimeException ignored) {
            }
            try {
                activeIdsBridge.close();
            } catch (RuntimeException error) {
                log("CLEANUP IDS WARNING: " + safeMessage(error));
            }
            activeIdsBridge = null;
        }
        modernIdsReady = false;
        pendingNanoSetup = false;
        pendingNanoSetupAtArmed = false;
        pendingNanoSetupAtMs = 0L;
        nanoSetupWaitLogArmed = false;
        lastNanoSetupWaitLogMs = 0L;
        deviceInfoWaitLogArmed = false;
        lastDeviceInfoWaitLogMs = 0L;
        lastPendingStallLogMs = 0L;
        observedLegacySaGeneration = 0;
        legacyLinkDirectorAckRecorded = false;
        legacyLinkDirectorAckAtMs = 0L;
        legacyDeferredControlGraceLogged = false;
        // Per-packet diagnostic loggers are process-wide statics: reset them so
        // a later session does not inherit a stale logger after cleanup.
        L2capErtmSession.diagnosticLogger = null;
        NormalLinkPipeSession.diagnosticLogger = null;
        NetworkRelayPacketCodec.diagnosticLogger = null;
        IdsIpv6TcpRouter.diagnosticLogger = null;
        Ipv6TcpStream.diagnosticLogger = null;
        IdsPortMap.diagnosticLogger = null;
    }
    /**
     * Transfers the settled normal-link pipe into the long-lived IDS
     * bridge. Every address copy is wiped after the coordinator has
     * cloned it, and no identifier or key material is logged.
     */
    void attachModernIdsSession(
            NormalLinkPipeSession pipe)
            throws HostException {
        if (pipe == null
                || session.activePairingSessionRecord == null) {
            throw new HostException(
                    "IDS normal-link ownership is inconsistent");
        }
        callRelay.reset();
        if (activeIdsBridge != null) {
            try {
                long lastSeq = activeIdsBridge.ids().sequenceAllocator().peek();
                NwServiceConnectorSequenceStore.save(NwServiceConnectorSequenceStore.reserveAfter(lastSeq));
            } catch (RuntimeException ignored) {
            }
            try {
                activeIdsBridge.close();
            } catch (Exception ignored) {
            }
            activeIdsBridge = null;
        }
        clearClockFaceDeltaOnDisconnect();
        clearEventKitSyncOnDisconnect();
        if (airTrafficSession != null) {
            airTrafficSession.close();
            airTrafficSession = null;
        }
        if (session.postCommit.pendingActivationPayload != null) {
            HalTransportSession.wipe(session.postCommit.pendingActivationPayload);
            session.postCommit.pendingActivationPayload = null;
        }
        if (session.postCommit.pendingActivationResponse != null) {
            session.postCommit.pendingActivationResponse.destroy();
            session.postCommit.pendingActivationResponse = null;
        }
        activeIdsBootstrap = null;
        nanoRegistryProbe = new NanoRegistryReachabilityProbe();
        nssDiagnostics.reset();
        findMySession.reset();
        findMyPhone.reset(null);
        pendingPhoneReplies.clear();
        FIND_MY_PHONE_RESULTS.clear();
        sysdiagnoseInventory.reset();
        sysdiagnoseCollection.reset();
        if (idsDeviceInfoExchange != null) idsDeviceInfoExchange.close();
        String installedIdentifier = requireAppIdsDeviceIdentifier();
        if (!installedIdentifier.equalsIgnoreCase(session.activePairingSessionRecord.localIdsDeviceUuid())) {
            throw new HostException("Saved pairing belongs to a different IDS installation identity");
        }
        idsDeviceInfoExchange = new IdsDeviceInfoExchange(session.localIdsPublicBundle,
                installedIdentifier, session.activePairingSessionRecord.peerIdsDeviceId(),
                session.activePairingSessionRecord.hasExchangedIdsDeviceInfo(),
                session.activePairingSessionRecord.isLegacyStrategy());
        idsDeviceInfoExchange.useProfile(session.companionProfile());
        if (session.postCommit.activeInitialSetup != null) session.postCommit.activeInitialSetup.close();
        session.postCommit.activeInitialSetup = null;
        nowPlaying = null;
        counterpartCatalog = null;
        operationalSnapshotPublished = false;
        SoftwareUpdateSession closingUpdate;
        synchronized (softwareUpdatePublishLock) {
            closingUpdate = softwareUpdate;
            softwareUpdate = null;
        }
        if (closingUpdate != null) closingUpdate.close();
        outputProcessor.clearTermsFetchCooldown();
        healthPeerIdentityPublished = false;
        clearPendingHealthRegistryObservation();
        appConduitCatalog = null;
        if (appConduitInstall != null) {
            appConduitInstall.destroy();
            appConduitInstall = null;
        }
        appConduitInstallRevision = 0L;
        appConduitProfiles = null;
        observedAppSyncTopic = null;
        observedWatchUdid = null;
        watchStorageSession = null;
        appServices.onWatchAccountSessionReset("SESSION_RESET");
        appServices.resetWatchWallet();
        if (watchAccountSession != null) {
            watchAccountSession.destroy();
            watchAccountSession = null;
        }
        if (watchAccountSyncSession != null) {
            watchAccountSyncSession.destroy();
            watchAccountSyncSession = null;
        }
        if (watchConnectivity != null) {
            watchConnectivity.destroy();
            watchConnectivity = null;
        }
        if (appPreferencesMirror != null) {
            appPreferencesMirror.destroy();
            appPreferencesMirror = null;
        }
        appPreferencesMirrorPair = null;
        if (weatherLocationsMirror != null) {
            weatherLocationsMirror.destroy();
            weatherLocationsMirror = null;
        }
        weatherLocationsMirrorPair = null;
        bulletinTransport.reset();
        bulletinSettingsTransport.reset();
        session.clearPriorityOutboundAppMessages();
        session.clearAccountSyncOutboundMessages();
        session.postCommit.earlyInitialEvents.forEach(IdsModernSessionCoordinator.SessionEvent::close);
        session.postCommit.earlyInitialEvents.clear();
        session.postCommit.pendingPostCommitSends.close();
        if (session.postCommit.activationProxyWorker != null) session.postCommit.activationProxyWorker.close();
        session.postCommit.activationProxyWorker = null;
        session.postCommit.activePostCommitCoordinator = null;
        session.postCommit.activePostCommitAdapter = null;
        modernIdsReady = false;
        pendingNanoSetup = false;
        pendingNanoSetupAtArmed = false;
        pendingNanoSetupAtMs = 0L;
        nanoSetupWaitLogArmed = false;
        lastNanoSetupWaitLogMs = 0L;
        deviceInfoWaitLogArmed = false;
        lastDeviceInfoWaitLogMs = 0L;
        lastPendingStallLogMs = 0L;
        initialWifiSync.close();
        initialWifiSync = new InitialWifiSyncWorker(RootWifiNetworkReader::currentArchive);
        initialWifiMessageUuid = null;
        initialWifiReceiptLogged = false;
        initialWifiUnavailableLogged = false;
        session.postCommit.readyToCommitIsPaired = false;
        session.postCommit.initialPropertiesReceived = false;
        linkPowerMode = session.linkPowerMode();
        ertmKeepalive = new WatchLinkPowerPolicy.ErtmKeepalive(linkPowerMode);
        WatchLinkPowerPolicy.LeScheduler previousScheduler = session.leLinkScheduler;
        WatchLinkPowerPolicy.LeScheduler nextScheduler = new WatchLinkPowerPolicy.LeScheduler(linkPowerMode);
        nextScheduler.adoptExistingConnection(previousScheduler, session.connectionHandle, BridgeClock.elapsedRealtime());
        session.leLinkScheduler = nextScheduler;
        operationalTcpTimer.reset();
        lastKeepalivePollMs = 0L;
        log("LINK POWER: mode=" + linkPowerMode
                + " (configured=" + (session.configuredLinkPowerMode == null ? "default" : session.configuredLinkPowerMode)
                + "; operational idle ERTM keepalive "
                + (linkPowerMode.silentIdle() ? "off" : "RR every quiet slice / 3 s Poll")
                + ", peer LE updates " + (linkPowerMode.acceptsPeerUpdates() ? "accepted within iOS rules" : "rejected")
                + ", idle LE parameters " + (linkPowerMode.relaxesWhenIdle() ? WatchLinkPowerPolicy.IDLE : "off")
                + ").");
        // Both readiness flags describe the IDS session being replaced, so a
        // stale true would let post-commit send before the new control Hello.
        idsBootstrapBarrierPassed = false;
        idsControlReadyObserved = false;
        neighborAdvertised = false;
        observedLegacySaGeneration = 0;
        legacyLinkDirectorAckRecorded = false;
        legacyLinkDirectorAckAtMs = 0L;
        legacyDeferredControlGraceLogged = false;
        pairedKeyProbesStarted = false;
        idsControlRejectedByPolicy = false;
        session.postCommit.activationPermitSentAtMs = -1L;
        session.postCommit.activationPermitQueuedAtMs = -1L;
        session.postCommit.activationPermitL2capFrames = 0;
        session.postCommit.activationPermitBridgeFramesBaseline = -1L;
        session.postCommit.activationPermitAwaitingFlush = false;
        session.postCommit.activationPermitResendCount = 0;
        session.postCommit.watchDrivenActivationObserved = false;
        session.postCommit.watchProxyActivationObserved = false;
        if (session.postCommit.pendingWatchProxyActivation != null) {
            session.postCommit.pendingWatchProxyActivation.close();
            session.postCommit.pendingWatchProxyActivation = null;
        }
        if (session.postCommit.pendingWatchActivationSucceeded != null) {
            session.postCommit.pendingWatchActivationSucceeded.close();
            session.postCommit.pendingWatchActivationSucceeded = null;
        }

        if (session.activePairingSessionRecord.state().wireValue()
                < PairingSessionRecord.DurableState
                .CLASS_C_ESTABLISHED.wireValue()
                || !session.activePairingSessionRecord
                .addressesConfirmed()
                || !session.activePairingSessionRecord
                .idsAuthenticationAccepted()) {
            throw new HostException(
                    "IDS requires durable Class-D/Class-C addresses "
                            + "and local paired-device registration");
        }

        AppleNetworkRelayInnerAddresses addresses = null;
        byte[] localClassD = null;
        byte[] remoteClassD = null;
        byte[] localClassC = null;
        byte[] remoteClassC = null;
        IdsModernSessionCoordinator ids = null;
        NormalLinkIdsSessionBridge bridge = null;
        try {
            localClassD =
                    pipe.localClassD();
            remoteClassD =
                    pipe.remoteClassD();
            localClassC =
                    pipe.localClassC();
            remoteClassC =
                    pipe.remoteClassC();
            long clockSeed =
                    NwServiceConnectorSequenceAllocator
                            .appleInitialSeed(
                                    System.currentTimeMillis(),
                                    BridgeClock.elapsedRealtimeNanos());
            long persistedSeed =
                    NwServiceConnectorSequenceStore.load();
            long sequenceSeed =
                    NwServiceConnectorSequenceStore.chooseSeed(
                            clockSeed,
                            persistedSeed);
            NwServiceConnectorSequenceStore.save(
                    NwServiceConnectorSequenceStore.reserveAfter(sequenceSeed));
            log("NWSC SEQUENCE SEED: clock="
                    + Long.toUnsignedString(clockSeed)
                    + " persisted="
                    + Long.toUnsignedString(persistedSeed)
                    + " chosen="
                    + Long.toUnsignedString(sequenceSeed));
            byte[] localPrivD = null;
            byte[] remotePubD = null;
            byte[] localPrivC = null;
            byte[] remotePubC = null;
            if (session.activePairingSessionRecord != null) {
                AppleNetworkRelayPairingMaterial localMat =
                        session.activePairingSessionRecord.restoreLocalMaterial();
                if (localMat != null) {
                    try {
                        localPrivD = localMat.classDPrivateEd25519();
                        localPrivC = localMat.classCPrivateEd25519();
                    } finally {
                        localMat.destroy();
                    }
                }
                // NWSC creates ephemeral Ed25519 keypairs and discovers peer keys
                // dynamically via No-Op probes and Feedback frames. Seeding the static
                // NetworkRelay pairing material keys causes signature verification to
                // fail ('bad signature on incoming request' TCP RST). Keeping remotePubD
                // and remotePubC null allows dynamic discovery to run cleanly.
            }

            ids =
                    new IdsModernSessionCoordinator(
                            new SecureRandom(),
                            sequenceSeed,
                            localClassD,
                            remoteClassD,
                            localClassC,
                            remoteClassC,
                            localPrivD,
                            remotePubD,
                            localPrivC,
                            remotePubC,
                            session.activePairingSessionRecord
                                    .localIdsDeviceUuid(),
                            true);
            ids.useProfile(session.companionProfile());
            // A restarted process must not reuse the stale session's
            // 4-tuple: the Watch matches source port 1026 to its
            // still-ESTABLISHED flow and rejects the SYN by policy.
            ids.randomizePortCursor();
            List<IdsStaleFlowRecord> staleFlowSeeds =
                    IdsStaleFlowStore.load();
            byte[] storedLocalD = null;
            byte[] storedRemoteD = null;
            byte[] storedLocalC = null;
            byte[] storedRemoteC = null;
            try {
                storedLocalD = session.activePairingSessionRecord.copyConfirmedLocalAddress(true);
                storedRemoteD = session.activePairingSessionRecord.copyConfirmedRemoteAddress(true);
                storedLocalC = session.activePairingSessionRecord.copyConfirmedLocalAddress(false);
                storedRemoteC = session.activePairingSessionRecord.copyConfirmedRemoteAddress(false);
                List<IdsStaleFlowRecord> matchingSeeds = new ArrayList<>();
                for (IdsStaleFlowRecord seed : staleFlowSeeds) {
                    if (seed.matchesAddresses(localClassD, remoteClassD, localClassC, remoteClassC)
                            || seed.matchesAddresses(storedLocalD, storedRemoteD,
                                    storedLocalC, storedRemoteC)) matchingSeeds.add(seed);
                }
                if (matchingSeeds.size() > MAX_STALE_FLOW_SEEDS) {
                    matchingSeeds.sort((a, b) -> Long.compare(b.lastSeenEpochMs, a.lastSeenEpochMs));
                    matchingSeeds = new ArrayList<>(matchingSeeds.subList(0, MAX_STALE_FLOW_SEEDS));
                }
                sessionAttachEpochMs = System.currentTimeMillis();
                ids.seedStaleFlows(matchingSeeds);
                log("STALE FLOW STORE: seeded " + matchingSeeds.size()
                        + "; excluded incompatible address quartets="
                        + (staleFlowSeeds.size() - matchingSeeds.size()) + ".");
                if (storedLocalD != null && storedRemoteD != null) {
                    // Live 0.2.301: arm stale-control adoption with the
                    // quartet saved with the pair. After an unclean
                    // restart the Watch keeps its old control connection
                    // ESTABLISHED and retransmits its bytes
                    // (4915x->61315); with no stored quartet the router
                    // withheld them ("stale control withheld") and the
                    // reconnect stalled — the new data SYN drew
                    // REJECTED_BY_POLICY (zombie-IDS, 03:23).
                    ids.setStaleFlowAddresses(
                            storedLocalD,
                            storedRemoteD);
                }
                if (!Arrays.equals(storedLocalD, localClassD)
                        || !Arrays.equals(storedRemoteD, remoteClassD)) {
                    log("IDS: this IKE assignment differs from the stored inner quartet; "
                            + "stored "
                            + PostCommitActivationRunner.hostPair(storedLocalD, storedRemoteD)
                            + " ike "
                            + PostCommitActivationRunner.hostPair(localClassD, remoteClassD)
                            + "; persisting the Watch assignment.");
                    AppleNetworkRelayInnerAddresses reconciled = null;
                    PairingSessionRecord updated = null;
                    boolean initiator = session.activePairingSessionRecord.localRole()
                            == NrLinkBluetoothPrelude.LocalRole.INITIATOR;
                    try {
                        reconciled = AppleNetworkRelayInnerAddresses.fromAuthoritative(
                                initiator ? localClassD : remoteClassD,
                                initiator ? remoteClassD : localClassD,
                                initiator ? localClassC : remoteClassC,
                                initiator ? remoteClassC : localClassC);
                        updated = session.activePairingSessionRecord.withReconciledQuartet(reconciled);
                        session.persistAndReplaceActivePairingSession(updated);
                        updated = null;
                    } catch (Exception failure) {
                        throw new IllegalStateException(
                                "Cannot persist the Watch address assignment",
                                failure);
                    } finally {
                        if (reconciled != null) {
                            reconciled.destroy();
                        }
                        if (updated != null) {
                            updated.destroy();
                        }
                    }
                }
            } finally {
                HalTransportSession.wipe(storedLocalD);
                HalTransportSession.wipe(storedRemoteD);
                HalTransportSession.wipe(storedLocalC);
                HalTransportSession.wipe(storedRemoteC);
            }
            try {
                NrOutgoingWireCapture capture = new NrOutgoingWireCapture(
                        BridgePaths.temporary());
                ids.setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                    String issue = capture.record(kind, topic, type, response, frame);
                    if (issue != null) log("NR WIRE CAPTURE DISABLED: " + issue);
                });
                log("NR WIRE CAPTURE: directory=" + capture.directory()
                        + "; owner-only, bounded; encoded Hello/NR frames before fragmentation; delivery not inferred.");
            } catch (Exception unavailable) {
                log("NR WIRE CAPTURE UNAVAILABLE: " + unavailable.getClass().getSimpleName()
                        + "; IDS connection proceeds normally.");
            }
            IdsBootstrapState bootstrapState =
                    new IdsBootstrapState();
            bridge =
                    new NormalLinkIdsSessionBridge(
                            pipe,
                            ids);
            ids = null;
            if (bridge.isLegacyS3() && legacyS3WatchOs6To8Build()) {
                bridge.configureLegacyS3ServiceConnector();
                log("IDS: watchOS 6-8 legacy S3 uses Class C control, a post-handshake NWSC prelude, and uncompressed NetworkRelay IPv6 framing.");
            }
            allowLegacyS3InternetRelayFromKnownBuild(bridge, session.activePairingSessionRecord);
            if (session.operationalPairingId == null
                    && isInternetRelayEnabled()) {
                bridge.enableInternetRelay(ProtocolHost::log);
            }
            if ("true".equalsIgnoreCase(System.getProperty("watch.airtraffic.enabled"))) {
                bridge.enableAirTrafficChannel(ProtocolHost::log);
                airTrafficSession = new AirTrafficSessionController();
            }
            bridge.enableAppConduitChannel(ProtocolHost::log);
            activeIdsBridge =
                    bridge;
            observedLegacySaGeneration = bridge.legacySaReplacementGeneration();
            if (DiagnosticLogPolicy.verbose()) {
                L2capErtmSession.diagnosticLogger =
                        ProtocolHost::log;
                NormalLinkPipeSession.diagnosticLogger =
                        ProtocolHost::log;
                NetworkRelayPacketCodec.diagnosticLogger =
                        ProtocolHost::log;
                IdsIpv6TcpRouter.diagnosticLogger =
                        ProtocolHost::log;
                Ipv6TcpStream.diagnosticLogger =
                        ProtocolHost::log;
                IdsPortMap.diagnosticLogger =
                        ProtocolHost::log;
            } else {
                L2capErtmSession.diagnosticLogger = null;
                NormalLinkPipeSession.diagnosticLogger = null;
                NetworkRelayPacketCodec.diagnosticLogger = null;
                IdsIpv6TcpRouter.diagnosticLogger = null;
                Ipv6TcpStream.diagnosticLogger = null;
                IdsPortMap.diagnosticLogger = null;
            }
            if (bridge.isLegacyS3() && legacyS3WatchOs6To8Build()) {
                if (!pipe.linkDirectorAnnouncementsArmed()) {
                    // The paired reconnect flow arms the sequence when it
                    // creates the pipe; re-arming here with a fresh seed
                    // would desynchronize the running identifiers.
                    pipe.enableLinkDirectorAnnouncements(
                            LinkDirectorMessageCodec.sequenceSeed(
                                    System.currentTimeMillis(),
                                    BridgeClock.elapsedRealtimeNanos()),
                            ProtocolHost::log);
                }
            }
            IdsServiceConnectorCoordinator.diagnosticLogger =
                    ProtocolHost::log;
            PairedSyncCodec.diagnosticLogger =
                    ProtocolHost::log;
            PbBridgeCodec.diagnosticLogger =
                    ProtocolHost::log;
            AppleWatchInitialSetupIdsAdapter.diagnosticLogger =
                    ProtocolHost::log;
            ActivationChallengeManager.attach(
                    line -> {
                        System.out.println(
                                line);
                        System.out.flush();
                    },
                    ProtocolHost::log);
            IdsModernSessionCoordinator.diagnosticLogger =
                    ProtocolHost::log;
            activeIdsBootstrap =
                    bootstrapState;
            bridge = null;
            log("IDS ATTACHED: settled normal-link ownership "
                    + "transferred; NWSC sequence seeded from Apple "
                    + "wall/continuous-clock formula; address/UUID "
                    + "bytes logged=false.");
        } catch (RuntimeException failure) {
            throw new HostException(
                    "Cannot attach IDS to the settled normal link: "
                            + failure.getMessage(),
                    failure);
        } finally {
            if (bridge != null) {
                bridge.close();
            } else if (ids != null) {
                ids.close();
            }
            HalTransportSession.wipe(
                    localClassD);
            HalTransportSession.wipe(
                    remoteClassD);
            HalTransportSession.wipe(
                    localClassC);
            HalTransportSession.wipe(
                    remoteClassC);
            if (addresses != null) {
                addresses.destroy();
            }
        }
    }

    void runModernIdsBootstrapAndHold(
            int localCid,
            int remoteCid)
            throws Exception {
        if (activeIdsBridge == null) {
            throw new HostException(
                    "IDS bridge was not attached");
        }
        long bootstrapDeadline =
                BridgeClock.elapsedRealtime()
                        + IDS_BOOTSTRAP_TIMEOUT_MS;
        activeIdsBootstrap =
                new IdsBootstrapState();
        boolean isPairedReconnect = canResumeIdsData();
        log("IDS BOOTSTRAP MODE: " + (isPairedReconnect ? "resume negotiated data; fresh lane handshakes required" : "fresh control Hello")
                + " durable=" + session.activePairingSessionRecord.state());
        if (isPairedReconnect) {
            log("IDS: Class-D Setup with Hello (0.2.196 wake); NA after LDM; no ids-control SYN.");
        }
        session.normalLink.sendNormalFrames(
                remoteCid,
                activeIdsBridge.pollLinkDirectorAnnouncements(
                        System.nanoTime() / 1_000_000L),
                "NORMAL LINK DIRECTOR AFTER IDS");
        announceLegacyNeighborBeforeControl(remoteCid);
        sendLegacyS3ReachabilityProbes(remoteCid);
        boolean deferControl = !isPairedReconnect
                && activeIdsBridge.isLegacyS3()
                && activeIdsBridge.supportsClassAIdentity()
                && legacyS3WatchOs6To8Build();
        executeIdsBootstrapAction(
                isPairedReconnect
                        ? activeIdsBootstrap.beginPairedListenImmediately()
                        : deferControl
                                ? activeIdsBootstrap.beginDeferredControl()
                                : activeIdsBootstrap.begin(),
                remoteCid);
        if (deferControl) {
            legacyLinkDirectorAckRecorded = false;
            legacyLinkDirectorAckAtMs = 0L;
            legacyDeferredControlGraceLogged = false;
            log("IDS: deferring ids-control-channel until LinkDirector ACK and the Class-A identity IKE_AUTH are answered (watchOS 8 19U512 RSTs an early SYN).");
            // If both barriers were already satisfied before the deferred
            // control action was armed, fire it immediately instead of
            // waiting for the next inbound frame.
            pollDeferredControlStart(remoteCid);
        }
        long idsWaitDeadline = isPairedReconnect
                ? Long.MAX_VALUE
                : bootstrapDeadline;
        long controlSilenceDeadlineMs = -1L;
        while (!modernIdsReady) {
            if (isPairedReconnect
                    && neighborAdvertised
                    && !idsControlReadyObserved
                    && IdsPairedReconnectPolicy.allowControlSilenceBounce(
                            idsControlSilenceBounces,
                            idsControlRejectedByPolicy)) {
                if (controlSilenceDeadlineMs < 0L) {
                    controlSilenceDeadlineMs =
                            BridgeClock.elapsedRealtime()
                                    + IdsPairedReconnectPolicy.CONTROL_SILENCE_BOUNCE_MS;
                } else if (BridgeClock.elapsedRealtime()
                        >= controlSilenceDeadlineMs) {
                    bounceAclForIdsControlSilence();
                    return;
                }
            }
            long frameDeadline = idsWaitDeadline;
            if (isPairedReconnect && controlSilenceDeadlineMs > 0L) {
                frameDeadline = Math.min(
                        controlSilenceDeadlineMs,
                        BridgeClock.elapsedRealtime() + 500L);
            }
            try {
                acceptModernIdsFrame(
                        localCid,
                        remoteCid,
                        frameDeadline,
                        "IDS bootstrap");
            } catch (HostException disconnectError) {
                if (disconnectError.getMessage() != null
                        && disconnectError.getMessage().contains("Timed out awaiting")
                        && isPairedReconnect
                        && !modernIdsReady) {
                    continue;
                }
                if (session.normalLink.tryReconnectAfterWatchDisconnect(
                        "IDS bootstrap",
                        disconnectError)) {
                    return;
                }
                throw disconnectError;
            }
        }
        if (!idsBootstrapBarrierPassed) {
            log("IDS BOOTSTRAP BARRIER PASS: current control Hello="
                    + idsControlReadyObserved + ", resumed=" + isPairedReconnect + ", "
                    + "NanoRegistry Class-D lane joined=true, "
                    + "NanoRegistry Class-C lane joined=true.");
            idsBootstrapBarrierPassed = true;
            session.postCommit.startPostCommitIfAuthorized(
                    remoteCid);
        }
        log("PAIRED IDS LIVE HOLD: session ready; listening for incoming Watch IDS/activation frames...");
        while (true) {
            try {
                acceptModernIdsFrame(
                        localCid,
                        remoteCid,
                        Long.MAX_VALUE,
                        "live IDS hold");
            } catch (HostException disconnectError) {
                if (session.normalLink.tryReconnectAfterWatchDisconnect(
                        "live IDS hold",
                        disconnectError)) {
                    return;
                }
                throw disconnectError;
            }
        }
    }

    void runModernIdsBootstrapWithInitialIp(
            int localCid,
            int remoteCid,
            List<NormalLinkPipeSession.DeliveredIp> initialIp)
            throws Exception {
        if (activeIdsBridge == null) {
            throw new HostException(
                    "IDS bridge was not attached");
        }
        long bootstrapDeadline =
                BridgeClock.elapsedRealtime()
                        + IDS_BOOTSTRAP_TIMEOUT_MS;
        activeIdsBootstrap =
                new IdsBootstrapState();
        boolean isPairedReconnect = canResumeIdsData();
        log("IDS BOOTSTRAP MODE: " + (isPairedReconnect ? "resume negotiated data; fresh lane handshakes required" : "fresh control Hello")
                + " durable=" + session.activePairingSessionRecord.state());
        if (isPairedReconnect) {
            log("IDS: Class-D Setup with Hello (0.2.196 wake); NA after LDM; no ids-control SYN.");
        }
        session.normalLink.sendNormalFrames(
                remoteCid,
                activeIdsBridge.pollLinkDirectorAnnouncements(
                        System.nanoTime() / 1_000_000L),
                "NORMAL LINK DIRECTOR AFTER IDS");
        announceLegacyNeighborBeforeControl(remoteCid);
        sendLegacyS3ReachabilityProbes(remoteCid);
        boolean deferControl = !isPairedReconnect
                && activeIdsBridge.isLegacyS3()
                && activeIdsBridge.supportsClassAIdentity()
                && legacyS3WatchOs6To8Build();
        executeIdsBootstrapAction(
                isPairedReconnect
                        ? activeIdsBootstrap.beginPairedListenImmediately()
                        : deferControl
                                ? activeIdsBootstrap.beginDeferredControl()
                                : activeIdsBootstrap.begin(),
                remoteCid);
        if (deferControl) {
            legacyLinkDirectorAckRecorded = false;
            legacyLinkDirectorAckAtMs = 0L;
            legacyDeferredControlGraceLogged = false;
            log("IDS: deferring ids-control-channel until LinkDirector ACK and the Class-A identity IKE_AUTH are answered (watchOS 8 19U512 RSTs an early SYN).");
            pollDeferredControlStart(remoteCid);
        }
        if (initialIp != null && !initialIp.isEmpty()) {
            try {
                NormalLinkIdsSessionBridge.Output output =
                        activeIdsBridge.acceptDeliveredIp(
                                 initialIp);
                processModernIdsOutput(
                        output,
                        remoteCid,
                        "NORMAL IDS RX (INITIAL)");
            } catch (IllegalArgumentException
                    | IllegalStateException failure) {
                throw new HostException(
                        "IDS normal-link validation failed on initial IP: "
                                + failure.getMessage(),
                        failure);
            }
            if (deferControl) {
                pollDeferredControlStart(remoteCid);
            }
        }
        long idsWaitDeadline = isPairedReconnect
                ? Long.MAX_VALUE
                : bootstrapDeadline;
        long controlSilenceDeadlineMs = -1L;
        while (!modernIdsReady) {
            if (isPairedReconnect
                    && neighborAdvertised
                    && !idsControlReadyObserved
                    && IdsPairedReconnectPolicy.allowControlSilenceBounce(
                            idsControlSilenceBounces,
                            idsControlRejectedByPolicy)) {
                if (controlSilenceDeadlineMs < 0L) {
                    controlSilenceDeadlineMs =
                            BridgeClock.elapsedRealtime()
                                    + IdsPairedReconnectPolicy.CONTROL_SILENCE_BOUNCE_MS;
                } else if (BridgeClock.elapsedRealtime()
                        >= controlSilenceDeadlineMs) {
                    bounceAclForIdsControlSilence();
                    return;
                }
            }
            long frameDeadline = idsWaitDeadline;
            if (isPairedReconnect && controlSilenceDeadlineMs > 0L) {
                frameDeadline = Math.min(
                        controlSilenceDeadlineMs,
                        BridgeClock.elapsedRealtime() + 500L);
            }
            try {
                acceptModernIdsFrame(
                        localCid,
                        remoteCid,
                        frameDeadline,
                        "IDS bootstrap");
            } catch (HostException disconnectError) {
                if (disconnectError.getMessage() != null
                        && disconnectError.getMessage().contains("Timed out awaiting")
                        && isPairedReconnect
                        && !modernIdsReady) {
                    continue;
                }
                if (session.normalLink.tryReconnectAfterWatchDisconnect(
                        "IDS bootstrap",
                        disconnectError)) {
                    return;
                }
                throw disconnectError;
            }
        }
        if (!idsBootstrapBarrierPassed) {
            log("IDS BOOTSTRAP BARRIER PASS: current control Hello="
                    + idsControlReadyObserved + ", resumed=" + isPairedReconnect + ", "
                    + "NanoRegistry Class-D lane joined=true, "
                    + "NanoRegistry Class-C lane joined=true; "
                    + "setup/activation commit attempted=false.");
            idsBootstrapBarrierPassed = true;
            session.postCommit.startPostCommitIfAuthorized(
                    remoteCid);
        }
        log("IDS LIVE HOLD: authenticated normal-link remains open "
                + "until explicit STOP; only the initial Watch "
                + "Class-C full snapshot may advance the durable "
                + "properties barrier; IsPaired/activation/setup "
                + "commit remains disabled.");
        while (true) {
            try {
                acceptModernIdsFrame(
                        localCid,
                        remoteCid,
                        Long.MAX_VALUE,
                        "live IDS hold");
            } catch (HostException disconnectError) {
                if (session.normalLink.tryReconnectAfterWatchDisconnect(
                        "post-commit setup",
                        disconnectError)) {
                    return;
                }
                throw disconnectError;
            }
        }
    }

    boolean durablePairedCommitReady() {
        return session.activePairingSessionRecord != null
                && (session.activePairingSessionRecord.state().wireValue()
                        >= PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED.wireValue()
                        || session.activePairingSessionRecord.isPairedCommitIntentPersisted()
                        || (session.commitIsPairedAuthorized && session.activePairingSessionRecord.state().wireValue()
                                >= PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED.wireValue()));
    }

    boolean canResumeIdsData() {
        return IdsPairedReconnectPolicy.usePairedDataBootstrap(
                session.activePairingSessionRecord != null ? session.activePairingSessionRecord.state() : null);
    }

    void acceptModernIdsFrame(
            int localCid,
            int remoteCid,
            long deadline,
            String label)
            throws Exception {
        long lastHoldRetransmitMs = 0L;
        while (BridgeClock.elapsedRealtime() < deadline) {
            // Handshake SYN/SYN-ACK retransmission runs on its own bounded timer
            // (exponential backoff, capped retries), independent of payload
            // unacknowledged bytes and of the pendingNanoSetup payload hold.
            retryPendingHandshakeOnTimer(remoteCid);
            // Also evaluate the bounded Class-A wait on timer slices so the
            // deferred control SYN fires even if no inbound frame arrives
            // after the LinkDirector ACK.
            pollDeferredControlStart(remoteCid);
            if (!pendingNanoSetup) {
                retryPendingTcpOnTimer(remoteCid);
                retryPendingErtmOnTimer(remoteCid);
            }
            session.postCommit.pollActivationProxy(remoteCid);
            session.postCommit.driveActivationFallbackIfStalled(remoteCid);
            pollInitialWifiSync(remoteCid);
            session.postCommit.pumpStoredTwoWayPreferences(remoteCid);
            drainOutboundAppMessages(remoteCid);
            pollWatchAppSuite(remoteCid);
            if (activeIdsBridge != null) {
                flushPendingIdsFrames(remoteCid);
                List<byte[]> linkDirectorFrames = activeIdsBridge.pollLinkDirectorAnnouncements(
                        System.nanoTime() / 1_000_000L);
                session.normalLink.sendNormalFrames(remoteCid, linkDirectorFrames, "NORMAL LINK DIRECTOR CONTROL");
                if (!linkDirectorFrames.isEmpty()) {
                    session.postCommit.completePendingPostCommitSends(remoteCid);
                }
                if (operationalLink() && linkPowerMode.silentIdle()
                        && (activeIdsBridge.ertmTransmitBlocked() || activeIdsBridge.ertmOutstandingCount() > 0)) {
                    // Run ERTM retransmission/monitor timers even under continuous RX so
                    // transmitBlocked() cannot deadlock waiting for a 500 ms quiet slice.
                    long timerNow = BridgeClock.elapsedRealtime();
                    WatchLinkPowerPolicy.Keepalive duePoll = ertmKeepalive.onQuietSlice(
                            timerNow,
                            activeIdsBridge.ertmOutstandingCount(),
                            activeIdsBridge.ertmOldestTxSequence(),
                            activeIdsBridge.ertmTransmitBlocked());
                    if (duePoll == WatchLinkPowerPolicy.Keepalive.POLL) {
                        lastKeepalivePollMs = timerNow;
                        byte[] pollFrame = activeIdsBridge.buildReceiverReadyPoll();
                        if (pollFrame != null && pollFrame.length > 0) {
                            session.sendL2cap(remoteCid, pollFrame, "NORMAL ERTM MONITOR POLL");
                        }
                    }
                }
            }
            maybeUpdateLeLinkParameters();
            long sliceMs =
                    ((appConduitInstall != null && appConduitInstall.isActivelyStreaming())
                            || (watchConnectivity != null && watchConnectivity.hasActiveFileStreaming())
                            || appServices.watchWalletTransferActive()) ? 15L
                            : callRelay.audioPending() ? 20L : pendingNanoSetup
                            ? 80L
                            : (activeIdsBridge != null && activeIdsBridge.hasActiveInternetRelayFlows()
                            ? 25L
                            : (!session.priorityOutboundAppMessages.isEmpty()
                                    || !session.outboundAppMessages.isEmpty()
                                    || !session.wcOutboundCommands.isEmpty() ? 50L : 500L));
            long sliceDeadline = Math.min(deadline, BridgeClock.elapsedRealtime() + sliceMs);
            HciCodec.L2capPdu l2cap = null;
            try {
                l2cap = session.normalLink.awaitNormalL2cap(
                        localCid,
                        sliceDeadline,
                        label);
                if (WatchLinkPowerPolicy.isInformationFrame(l2cap.payload)) {
                    session.leLinkScheduler.frame(BridgeClock.elapsedRealtime());
                }
            } catch (HostException timeout) {
                if (timeout.getMessage() != null && timeout.getMessage().contains("Timed out awaiting")
                        && BridgeClock.elapsedRealtime() < deadline) {
                    if (pendingNanoSetup) {
                        boolean holding =
                                pendingNanoSetup;
                        maybeFlushPendingNanoSetup(
                                remoteCid);
                        if (holding && !pendingNanoSetup) {
                            continue;
                        }
                    } else if (idsDeviceInfoExchange != null && !idsDeviceInfoExchange.ready()) {
                        maybeProgressIdsDeviceInfo(remoteCid);
                    }
                    if (activeIdsBridge != null) {
                        try {
                            long keepaliveNow = BridgeClock.elapsedRealtime();
                            // Setup and legacy links keep the RR-every-slice / 3 s Poll cadence; an
                            // operational silent-idle link follows the ERTM timers only.
                            boolean silentIdle = operationalLink() && linkPowerMode.silentIdle();
                            WatchLinkPowerPolicy.Keepalive keepalive = silentIdle
                                    ? ertmKeepalive.onQuietSlice(keepaliveNow,
                                            activeIdsBridge.ertmOutstandingCount(),
                                            activeIdsBridge.ertmOldestTxSequence(),
                                            activeIdsBridge.ertmTransmitBlocked())
                                    : (keepaliveNow - lastKeepalivePollMs >= 3_000L
                                            ? WatchLinkPowerPolicy.Keepalive.POLL
                                            : WatchLinkPowerPolicy.Keepalive.RECEIVER_READY);
                            byte[] rr = null;
                            if (keepalive == WatchLinkPowerPolicy.Keepalive.POLL) {
                                lastKeepalivePollMs = keepaliveNow;
                                rr = activeIdsBridge.buildReceiverReadyPoll();
                            } else if (keepalive == WatchLinkPowerPolicy.Keepalive.RECEIVER_READY) {
                                rr = activeIdsBridge.buildReceiverReady();
                            }
                            if (rr != null && rr.length > 0) {
                                session.sendL2cap(remoteCid, rr, silentIdle
                                        ? "NORMAL ERTM RETRANSMISSION POLL" : "NORMAL ERTM KEEPALIVE RR");
                            }
                                                if (pendingNanoSetup) {
                                // Live 0.2.124: pollRetransmissions while the
                                // window was full minted I-frames to 32.
                                // Live PIN 0.2.127: ERTM quiet, tcpUna=27,
                                // hold cloned the oldest empty-ACK I-frame;
                                // Watch ERTM-acked it and the 9-byte
                                // handshake payload never went again.
                                int outstanding =
                                        activeIdsBridge
                                                .ertmOutstandingCount();
                                long tcpUna =
                                        activeIdsBridge
                                                .tcpUnacknowledgedSendBytes();
                                boolean ertmQuiet =
                                        IdsNanoSetupPacer.isErtmQuiet(
                                                outstanding);
                                activeIdsBridge
                                        .setPayloadFastRetransmitEnabled(
                                                ertmQuiet);
                                if (IdsNanoSetupPacer
                                        .shouldRetransmitTcpDuringHold(
                                                ertmQuiet,
                                                tcpUna)) {
                                    log("[TCP TX RETRANSMIT] hold payload "
                                            + "streams="
                                            + activeIdsBridge
                                            .tcpUnacknowledgedSendSummary()
                                            + " outstanding="
                                            + outstanding
                                            + " tcpUna="
                                            + tcpUna);
                                    NormalLinkIdsSessionBridge.Output
                                            tcpRetrans =
                                            activeIdsBridge
                                                    .retransmitTcpOutstanding();
                                    processModernIdsOutput(
                                            tcpRetrans,
                                            remoteCid,
                                            "NORMAL IDS HOLD TCP RETRANSMIT");
                                    flushPendingIdsFrames(remoteCid);
                                } else {
                                    byte[] oldestErtm =
                                            activeIdsBridge
                                                    .copyOldestUnacknowledgedErtmFrame();
                                    if (oldestErtm != null
                                            && oldestErtm.length > 0) {
                                        long now = BridgeClock.elapsedRealtime();
                                        if (now - lastHoldRetransmitMs >= 600L) {
                                            lastHoldRetransmitMs = now;
                                            log("[ERTM TX] hold retransmit: txSeq="
                                                    + activeIdsBridge
                                                    .ertmOldestTxSequence()
                                                    + " retained="
                                                    + outstanding
                                                    + " tcpUna="
                                                    + tcpUna);
                                            session.sendL2cap(
                                                    remoteCid,
                                                    oldestErtm,
                                                    "NORMAL ERTM HOLD RETRANSMIT");
                                        }
                                    }
                                }
                                continue;
                            }
                            java.util.List<byte[]> pendingErtm =
                                    activeIdsBridge.copyUnacknowledgedErtmFrames(4);
                            int oldestTx = activeIdsBridge.ertmOldestTxSequence();
                            long nowMs = BridgeClock.elapsedRealtime();
                            if (oldestTx != ertmStallTxSeq) {
                                ertmStallTxSeq = oldestTx;
                                ertmStallSends = 0;
                                ertmStallNextMs = nowMs + firstErtmRetransmitDelayMs(0L);
                            }
                            if (!pendingErtm.isEmpty() && nowMs >= ertmStallNextMs) {
                                ertmStallSends++;
                                ertmStallNextMs = nowMs + ErtmRetransmitPace.delayMs(ertmStallSends);
                                if (ertmStallSends == 1 || ertmStallSends == 5) {
                                    byte[] sample = pendingErtm.get(0);
                                    int control = sample.length >= 2
                                            ? (sample[0] & 0xff) | ((sample[1] & 0xff) << 8)
                                            : -1;
                                    int wireTx = control < 0 ? -1 : (control >>> 1) & 0x3f;
                                    int wireReq = control < 0 ? -1 : (control >>> 8) & 0x3f;
                                    log("[ERTM TX] stall frame: txSeq="
                                            + oldestTx
                                            + " wireTx="
                                            + wireTx
                                            + " wireReq="
                                            + wireReq
                                            + " bytes="
                                            + sample.length
                                            + " send="
                                            + ertmStallSends
                                            + " retained="
                                            + activeIdsBridge.ertmOutstandingCount());
                                }
                                log("[ERTM TX] timeout retransmit: txSeq="
                                        + oldestTx
                                        + " frames="
                                        + pendingErtm.size()
                                        + " retained="
                                        + activeIdsBridge.ertmOutstandingCount()
                                        + " send="
                                        + ertmStallSends);
                                int index = 0;
                                for (byte[] frame : pendingErtm) {
                                    index++;
                                    session.sendL2cap(
                                            remoteCid,
                                            frame,
                                            "NORMAL ERTM TIMEOUT RETRANSMIT "
                                                    + index
                                                    + "/"
                                                    + pendingErtm.size());
                                }
                            } else if (pendingErtm.isEmpty()
                                    && IdsNanoSetupPacer.isErtmQuiet(activeIdsBridge.ertmOutstandingCount())) {
                                // pollRetransmissions also opens new
                                // service connectors. That burst filled
                                // the ERTM window (live 0.2.211, 19
                                // frames) and left CanBegin held.
                                retryPendingTcpOnTimer(remoteCid);
                            }
                            session.postCommit.driveActivationFallbackIfStalled(remoteCid);
                                            } catch (Exception evidenceFallbackError) {
                            log("INITIAL NANO EVIDENCE FALLBACK WARN: "
                                    + evidenceFallbackError.getMessage());
                        }
                    }
                    drainOutboundAppMessages(remoteCid);
                    appServices.drainWatchConnectivityCommands(remoteCid);
                    appServices.pollWatchConnectivity(remoteCid);
                    appServices.pollWatchAccount(remoteCid);
                    appServices.pollWatchWallet(remoteCid);
                    drainStaleFlowSeeds(remoteCid);
                    continue;
                }
                throw timeout;
            }
            try {
                consumeInboundIdsPayload(remoteCid, l2cap.payload, "NORMAL IDS RX");
                return;
            } catch (IllegalArgumentException
                    | IllegalStateException failure) {
                throw new HostException(
                        "IDS normal-link validation failed: "
                                + failure.getMessage(),
                        failure);
            } finally {
                HalTransportSession.wipe(
                        l2cap.payload);
            }
        }
    }

    void processPreBufferedDynamicPdus(int remoteCid, List<byte[]> pdus) throws Exception {
        if (pdus == null || pdus.isEmpty()) {
            return;
        }
        for (byte[] pdu : pdus) {
            if (pdu == null) {
                continue;
            }
            try {
                consumeInboundIdsPayload(remoteCid, pdu, "NORMAL IDS RX (BUFFERED)");
            } catch (IllegalArgumentException | IllegalStateException failure) {
                throw new HostException(
                        "IDS buffered normal-link validation failed: " + failure.getMessage(),
                        failure);
            } finally {
                HalTransportSession.wipe(pdu);
            }
        }
    }

    private void consumeInboundIdsPayload(int remoteCid, byte[] payload, String label) throws Exception {
        NormalLinkIdsSessionBridge.Output output =
                activeIdsBridge.acceptErtmFrame(payload);
        // Detect a Class-D SA replacement after the frame that triggered it was
        // processed, so the new generation is observed on its own frame.
        checkLegacySaReplacement(remoteCid);
        if (DiagnosticLogPolicy.verbose() || !output.idsEvents().isEmpty() || !output.passthroughIp().isEmpty()) {
            log(String.format(
                    java.util.Locale.US,
                    "[LiveIds] acceptFrame: rxPayload=%d -> ertmFrames=%d idsEvents=%d passthroughIp=%d",
                    payload.length,
                    output.ertmFrames().size(),
                    output.idsEvents().size(),
                    output.passthroughIp().size()));
        }
        processModernIdsOutput(output, remoteCid, label);
        pollDeferredControlStart(remoteCid);
        // NA before Class-D Setup so Watch NDP is warm when the
        // Urgent-D SYN to :61314 lands (live 0.2.196 wake path).
        maybeAnnounceLocalNeighbor(remoteCid);
        sendWatchLinkLocalProbes(remoteCid);
        maybeStartPairedClassDSetup(remoteCid);
        flushPendingIdsFrames(remoteCid);
        drainOutboundAppMessages(remoteCid);
        pollWatchAppSuite(remoteCid);
        drainStaleFlowSeeds(remoteCid);
    }

    private void pollWatchAppSuite(int remoteCid) {
        appServices.drainWatchConnectivityCommands(remoteCid);
        appServices.pollAppConduitCatalog();
        appServices.pollAppConduitInstall(remoteCid);
        appServices.pollWatchConnectivity(remoteCid);
        appServices.pollWatchAccount(remoteCid);
        appServices.pollWatchWallet(remoteCid);
    }

    /**
     * Strategy 3 supersedes the first Class-D SA shortly after the handoff.
     * Neighbor advertisements, reachability probes, and the control SYN sent
     * on the old SA are dead once the Watch invalidates it, so re-announce
     * them on the replacement the same way the bootstrap path did.
     */
    void checkLegacySaReplacement(int remoteCid) throws Exception {
        if (activeIdsBridge == null
                || !activeIdsBridge.isLegacyS3()) {
            return;
        }
        int generation = activeIdsBridge.legacySaReplacementGeneration();
        if (generation == observedLegacySaGeneration) {
            return;
        }
        observedLegacySaGeneration = generation;
        legacyLinkDirectorAckRecorded = false;
        legacyLinkDirectorAckAtMs = 0L;
        activeIdsBridge.onLegacySaReplaced();
        neighborAdvertised = false;
        log("IDS: legacy S3 Class-D SA replaced (generation=" + generation
                + "); re-announcing reachability on the new SA.");
        maybeAnnounceLocalNeighbor(remoteCid);
    }

    /**
     * Fires the deferred {@code ids-control-channel} SYN once LinkDirector
     * has been acknowledged both ways and the Watch's Identity (Class A)
     * IKE_AUTH has been answered — the two live-capture preconditions for
     * the Watch's IDS listener to exist on :61315.
     */
    void pollDeferredControlStart(int remoteCid) throws Exception {
        if (activeIdsBootstrap == null || activeIdsBridge == null) {
            return;
        }
        long nowMs = BridgeClock.elapsedRealtime();
        boolean linkDirectorAcknowledged =
                activeIdsBridge.linkDirectorStateAcknowledged();
        boolean classAIdentityAnswered =
                activeIdsBridge.classAIdentityAnswered();
        if (linkDirectorAcknowledged && !legacyLinkDirectorAckRecorded) {
            legacyLinkDirectorAckRecorded = true;
            legacyLinkDirectorAckAtMs = nowMs;
        }
        boolean classAWaitExpired =
                linkDirectorAcknowledged
                        && legacyLinkDirectorAckRecorded
                        && nowMs - legacyLinkDirectorAckAtMs
                                >= LEGACY_DEFERRED_CONTROL_CLASS_A_GRACE_MS;
        IdsBootstrapState.Action action = activeIdsBootstrap.pollDeferredControl(
                linkDirectorAcknowledged,
                classAIdentityAnswered,
                classAWaitExpired);
        if (action != IdsBootstrapState.Action.NONE) {
            if (classAIdentityAnswered) {
                log("IDS: LinkDirector ACK and Class-A identity answered; opening ids-control-channel now.");
            } else if (!legacyDeferredControlGraceLogged) {
                legacyDeferredControlGraceLogged = true;
                log("IDS: LinkDirector ACK seen; Class-A identity not answered within "
                        + LEGACY_DEFERRED_CONTROL_CLASS_A_GRACE_MS
                        + " ms; opening ids-control-channel without it.");
            }
            executeIdsBootstrapAction(action, remoteCid);
        }
    }

    /** Incoming traffic must not suppress TCP recovery after ERTM has drained. */
    static boolean canRetryTcp(boolean operational, boolean deferredIpv6, int ertmOutstanding, long tcpUnacknowledged) {
        return !deferredIpv6 && (operational || IdsNanoSetupPacer.isErtmQuiet(ertmOutstanding)) && tcpUnacknowledged > 0;
    }

    /** Bounded handshake retries must wait for deferred IPv6 drain and quiet ERTM during setup. */
    static boolean canRetryHandshake(
            boolean hasHandshakeInProgress,
            boolean hasDeferredIpv6,
            boolean operationalLink,
            int ertmOutstanding) {
        return hasHandshakeInProgress
                && !hasDeferredIpv6
                && (operationalLink || IdsNanoSetupPacer.isErtmQuiet(ertmOutstanding));
    }

    /**
     * Bounded retransmission of handshake SYNs (SYN_SENT/SYN_RECEIVED) that
     * have not been acknowledged. Runs independently of payload unacknowledged
     * bytes so modern watchOS setup pacing is not affected by a fresh
     * connector and retries stay capped per stream.
     */
    void retryPendingHandshakeOnTimer(int remoteCid) throws Exception {
        if (activeIdsBridge == null) {
            return;
        }
        long nowMs = BridgeClock.elapsedRealtime();
        activeIdsBridge.observeHandshakeRetransmitTimers(nowMs);
        if (!canRetryHandshake(
                activeIdsBridge.hasHandshakeInProgress(),
                activeIdsBridge.hasDeferredIpv6(),
                operationalLink(),
                activeIdsBridge.ertmOutstandingCount())) {
            return;
        }
        NormalLinkIdsSessionBridge.Output handshake = activeIdsBridge.retransmitDueHandshake(nowMs);
        if (handshake.ertmFrames().isEmpty()) {
            handshake.close();
            return;
        }
        log("[TCP TX RETRANSMIT] handshake retransmit");
        processModernIdsOutput(handshake, remoteCid, "NORMAL IDS TCP HANDSHAKE RETRANSMIT");
        flushPendingIdsFrames(remoteCid);
    }

    void retryPendingTcpOnTimer(int remoteCid) throws Exception {
        if (activeIdsBridge == null) {
            operationalTcpTimer.reset();
            return;
        }
        boolean operational = operationalLink();
        long unacknowledged = activeIdsBridge.tcpUnacknowledgedSendBytes();
        long nowMs = BridgeClock.elapsedRealtime();
        // Operational streams track an independent RFC-6298 timer per TCP flow so activity on one
        // lane can never reset or starve another stalled lane; setup keeps its tuned 1 s pacing.
        if (operational) {
            activeIdsBridge.observeTcpRetransmitTimers(nowMs);
        } else {
            activeIdsBridge.resetTcpRetransmitTimers();
            operationalTcpTimer.reset();
        }
        if (!canRetryTcp(operational, activeIdsBridge.hasDeferredIpv6(),
                activeIdsBridge.ertmOutstandingCount(), unacknowledged)) {
            return;
        }
        if (operational) {
            NormalLinkIdsSessionBridge.Output due = activeIdsBridge.retransmitDueTcpOutstanding(nowMs);
            if (due.ertmFrames().isEmpty()) {
                due.close();
                return;
            }
            lastTcpRetransmitMs = nowMs;
            log("[TCP TX RETRANSMIT] timer streams="
                    + activeIdsBridge.tcpUnacknowledgedSendSummary());
            processModernIdsOutput(due, remoteCid, "NORMAL IDS TCP TIMER RETRANSMIT");
            flushPendingIdsFrames(remoteCid);
            return;
        }
        if (nowMs - lastTcpRetransmitMs < 1_000L) return;
        lastTcpRetransmitMs = nowMs;
        log("[TCP TX RETRANSMIT] timer streams="
                + activeIdsBridge.tcpUnacknowledgedSendSummary());
        processModernIdsOutput(activeIdsBridge.retransmitTcpOutstanding(),
                remoteCid, "NORMAL IDS TCP TIMER RETRANSMIT");
        flushPendingIdsFrames(remoteCid);
    }

    /** Incoming traffic must not suppress retransmission of retained I-frames. */
    void retryPendingErtmOnTimer(int remoteCid) throws Exception {
        if (activeIdsBridge == null) return;
        long nowMs = BridgeClock.elapsedRealtime();
        int oldestTx = activeIdsBridge.ertmOldestTxSequence();
        if (oldestTx != ertmStallTxSeq) {
            ertmStallTxSeq = oldestTx;
            ertmStallSends = 0;
            ertmStallNextMs = nowMs + firstErtmRetransmitDelayMs(600L);
        }
        if (nowMs < ertmStallNextMs) return;
        List<byte[]> frames = activeIdsBridge.copyUnacknowledgedErtmFrames(4);
        try {
            if (frames.isEmpty()) return;
            ertmStallSends++;
            ertmStallNextMs = nowMs + Math.max(600L, ErtmRetransmitPace.delayMs(ertmStallSends));
            log("[ERTM TX] timer retransmit: txSeq=" + oldestTx
                    + " frames=" + frames.size() + " send=" + ertmStallSends);
            for (byte[] frame : frames) {
                session.sendL2cap(remoteCid, frame, "NORMAL ERTM TIMER RETRANSMIT");
            }
        } finally { for (byte[] frame : frames) HalTransportSession.wipe(frame); }
    }

    /** Saved-pair operation after the initial snapshot; Nano setup holds keep their own pacing. */
    boolean operationalLink() {
        return session.operationalPairingId != null && operationalSnapshotPublished && !pendingNanoSetup;
    }

    /**
     * Delay before the first ERTM retransmission of a newly oldest unacknowledged I-frame. On an operational
     * silent-idle link the LE link layer already delivers every PDU, and idle parameters (60 ms, latency 4)
     * need about 1.3 s to drain a 4-frame burst, so an immediate/600 ms copy only duplicates frames still in
     * flight. Wait the ERTM retransmission time-out instead, the same 2 s after which the idle policy polls.
     */
    long firstErtmRetransmitDelayMs(long setupDelayMs) {
        return WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(linkPowerMode, operationalLink(), setupDelayMs);
    }

    /** iOS-like link requirements: fast LE parameters under load, relaxed when idle. */
    void maybeUpdateLeLinkParameters() {
        if (activeIdsBridge == null || session.connectionHandle < 0) return;
        WatchLinkPowerPolicy.LeScheduler scheduler = session.leLinkScheduler;
        boolean forceActive = !operationalLink() || !session.priorityOutboundAppMessages.isEmpty()
                || !session.outboundAppMessages.isEmpty()
                || !session.wcOutboundCommands.isEmpty()
                || activeIdsBridge.hasPendingApplicationFrames()
                || activeIdsBridge.hasActiveInternetRelayFlows()
                || (appConduitInstall != null && appConduitInstall.isActive())
                || (watchConnectivity != null && watchConnectivity.hasActiveFileStreaming())
                || (eventKitSync != null && !eventKitSync.terminal())
                || appServices.watchWalletTransferActive();
        byte[] update = scheduler.poll(BridgeClock.elapsedRealtime(), session.connectionHandle, forceActive);
        if (update == null) return;
        try {
            session.hci.sendHciCommand(update);
            log("LE PARAMETERS: requesting " + scheduler.pending()
                    + (WatchLinkPowerPolicy.ACTIVE.equals(scheduler.pending()) ? " (active)" : " (idle)") + ".");
        } catch (Exception failed) {
            scheduler.onCommandSendFailed(BridgeClock.elapsedRealtime());
            log("LE PARAMETERS: update command not sent: " + safeMessage(failed));
        } finally { HalTransportSession.wipe(update); }
    }

    void maybeStartPairedClassDSetup(int remoteCid) throws Exception {
        if (pairedKeyProbesStarted || activeIdsBootstrap == null
                || activeIdsBridge == null
                || !activeIdsBridge.linkDirectorStateAcknowledged()) {
            return;
        }
        pairedKeyProbesStarted = true;
        executeIdsBootstrapAction(
                activeIdsBootstrap.onLinkDirectorReady(),
                remoteCid);
    }

    void maybeAnnounceLocalNeighbor(int remoteCid) throws Exception {
        if (neighborAdvertised || activeIdsBridge == null
                || (!activeIdsBridge.linkDirectorStateAcknowledged()
                && !activeIdsBridge.isLegacyS3())) {
            return;
        }
        // Paired resume must still advertise Class-D/C reachability.
        // Skipping NA when CLOCK_VISIBLE (0.2.294) left Watch NDP cold:
        // no phone named UTun SYN, no NS→NA on the ERTM path, and no
        // Watch-initiated ids-control-channel after DeviceLinkState ACK.
        session.normalLink.sendNormalFrames(
                remoteCid,
                activeIdsBridge.announceLocalNeighbor(),
                "NORMAL NEIGHBOR ADVERTISEMENT");
        neighborAdvertised = true;
        log(activeIdsBridge.isLegacyS3()
                ? "IDS: unsolicited Class-D/C Neighbor Advertisement for legacy S3."
                : "IDS: unsolicited Class-D/C Neighbor Advertisement after DeviceLinkState ACK.");
    }

    private void announceLegacyNeighborBeforeControl(int remoteCid) throws Exception {
        if (neighborAdvertised || activeIdsBridge == null
                || !activeIdsBridge.isLegacyS3()) {
            return;
        }
        session.normalLink.sendNormalFrames(
                remoteCid,
                activeIdsBridge.announceLocalNeighbor(),
                "NORMAL NEIGHBOR ADVERTISEMENT");
        neighborAdvertised = true;
        log("IDS: unsolicited Class-D/C Neighbor Advertisement before legacy S3 IDS bootstrap.");
    }

    private void sendLegacyS3ReachabilityProbes(int remoteCid) throws Exception {
        if (activeIdsBridge == null || !activeIdsBridge.isLegacyS3()
                || !legacyS3WatchOs6To8Build()) {
            return;
        }
        session.normalLink.sendNormalFrames(
                remoteCid,
                activeIdsBridge.sendLegacyReachabilityProbes(),
                "NORMAL IDS PROBE");
        log("IDS PROBE: sent Class-C/Class-D ICMPv6 Echo Requests and Neighbor Solicitations.");
    }

    private void sendWatchLinkLocalProbes(int remoteCid) throws Exception {
        if (activeIdsBridge == null || !activeIdsBridge.isLegacyS3()
                || !legacyS3WatchOs6To8Build()) {
            return;
        }
        java.util.List<byte[]> frames =
                activeIdsBridge.pollWatchLinkLocalProbes();
        if (frames.isEmpty()) {
            return;
        }
        session.normalLink.sendNormalFrames(
                remoteCid,
                frames,
                "NORMAL IDS LINK-LOCAL PROBE");
        log("IDS PROBE: sent ICMPv6 Echo Request and Neighbor Solicitation to the Watch link-local address.");
    }

    private boolean legacyS3WatchOs6To8Build() {
        if (session.activePairingSessionRecord == null) {
            return false;
        }
        String build = session.activePairingSessionRecord.peerBuildVersion();
        return build != null
                && (build.startsWith("17")
                || build.startsWith("18")
                || build.startsWith("19"));
    }

    /**
     * Watch {@code IDSUTunController::link:didDisconnect} clears
     * {@code linkLayerConnected} but an in-flight control NWSC can leave
     * {@code connecting=YES} until the request fails. HCI Disconnect forces
     * that failure + {@code pipeDidDisconnect}; the paired reconnect loop
     * then re-runs {@code startControlChannelWithDevice:} on connect.
     */
    void bounceAclForIdsControlSilence() throws Exception {
        idsControlSilenceBounces++;
        log("IDS: no Watch ids-control-channel within "
                + IdsPairedReconnectPolicy.CONTROL_SILENCE_BOUNCE_MS
                + " ms after LDM+NA; ACL bounce "
                + idsControlSilenceBounces
                + "/"
                + IdsPairedReconnectPolicy.CONTROL_SILENCE_BOUNCE_MAX
                + " to clear Watch control connecting zombie.");
        if (session.connectionHandle != -1) {
            session.sendCommandStatus(
                    HciCodec.OPCODE_DISCONNECT,
                    HciCodec.buildDisconnectParameters(session.connectionHandle));
            long disconnDeadline = BridgeClock.elapsedRealtime() + 1500L;
            while (BridgeClock.elapsedRealtime() < disconnDeadline) {
                try {
                    HalTransportSession.Packet packet = session.nextPacket(disconnDeadline);
                    if (packet.kind == HalTransportSession.PacketKind.EVENT) {
                        HciCodec.DisconnectionComplete complete =
                                HciCodec.parseDisconnectionComplete(packet.bytes);
                        if (complete != null
                                && complete.connectionHandle == session.connectionHandle) {
                            break;
                        }
                    }
                } catch (Exception ignored) {
                    break;
                }
            }
            session.connectionHandle = -1;
        }
        // Firmware IDSDeviceConnectionInfo::invalidate cancels NWSC
        // listeners; link:didDisconnect alone does not. Longer offline
        // gives pipe teardown a chance to surface a non-EINPROGRESS
        // error into didConnectControlChannel → setConnecting:NO →
        // FUN_10035bdfc retry after the next IKE/LDM.
        try {
            Thread.sleep(8_000L);
        } catch (InterruptedException ignored) {
        }
        session.reconnectRequested = true;
    }


    void pollInitialWifiSync(int remoteCid) { appServices.pollInitialWifiSync(remoteCid); }
    void drainOutboundAppMessages(int remoteCid) { appServices.drainOutboundAppMessages(remoteCid); }
    void publishSoftwareUpdate() { appServices.publishSoftwareUpdate(); }
    String observedPeerProductVersion() {
        NormalLinkIdsSessionBridge bridge = activeIdsBridge;
        if (bridge == null) {
            return null;
        }
        try {
            return bridge.observedPeerProductVersion();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private CompanionProtocolProfile safeCompanionProfile() {
        try {
            return session.companionProfile();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    String resolveAppSyncTopic() {
        String observed = observedAppSyncTopic;
        if (observed != null) {
            return observed;
        }
        return AppSyncConduitCodec.usesLegacyService(
                observedPeerProductVersion(), safeCompanionProfile())
                ? AppSyncConduitCodec.LEGACY_TOPIC
                : AppSyncConduitCodec.TOPIC;
    }

    String resolveAppConduitSocketService() {
        return AppSyncConduitCodec.LEGACY_TOPIC.equals(resolveAppSyncTopic())
                ? IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE
                : IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE;
    }

    boolean peerSupportsAppRemovability() {
        if (AppSyncConduitCodec.LEGACY_TOPIC.equals(observedAppSyncTopic)) {
            return false;
        }
        return AppSyncConduitCodec.supportsRemovability(
                observedPeerProductVersion(), safeCompanionProfile());
    }

    AppConduitCatalogSession ensureAppConduitCatalog(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing AppConduit catalog context");
        }
        if (appConduitCatalog == null
                || !pair.equals(appConduitCatalog.pairId())
                || !epoch.equals(appConduitCatalog.epoch())) {
            appConduitCatalog = new AppConduitCatalogSession(pair, epoch);
        }
        appConduitCatalog.setRemovabilitySupported(peerSupportsAppRemovability());
        return appConduitCatalog;
    }
    AppConduitProfileSession ensureAppConduitProfiles(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing AppConduit profiles context");
        }
        if (appConduitProfiles == null
                || !pair.equals(appConduitProfiles.pairId())
                || !epoch.equals(appConduitProfiles.epoch())) {
            appConduitProfiles = new AppConduitProfileSession(pair, epoch);
        }
        return appConduitProfiles;
    }
    WatchStorageSession ensureWatchStorageSession(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing Watch storage session context");
        }
        if (watchStorageSession == null
                || !pair.equals(watchStorageSession.pairId())
                || !epoch.equals(watchStorageSession.epoch())) {
            watchStorageSession = new WatchStorageSession(pair, epoch);
        }
        return watchStorageSession;
    }

    WatchAccountSession ensureWatchAccountSession(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing Watch account session context");
        }
        if (watchAccountSession == null
                || !pair.equals(watchAccountSession.pairId())
                || !epoch.equals(watchAccountSession.epoch())) {
            if (watchAccountSession != null) {
                appServices.onWatchAccountSessionReset("SESSION_RESET");
                watchAccountSession.destroy();
            }
            watchAccountSession = new WatchAccountSession(pair, epoch);
        }
        return watchAccountSession;
    }

    WatchAccountSyncSession ensureWatchAccountSyncSession(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing Watch account sync session context");
        }
        if (watchAccountSyncSession == null
                || !pair.equals(watchAccountSyncSession.pairId())
                || !epoch.equals(watchAccountSyncSession.epoch())) {
            if (watchAccountSyncSession != null) {
                watchAccountSyncSession.destroy();
            }
            watchAccountSyncSession = new WatchAccountSyncSession(pair, epoch);
        }
        return watchAccountSyncSession;
    }

    WatchConnectivitySession ensureWatchConnectivitySession(UUID pair, UUID epoch) {
        if (pair == null || epoch == null) {
            throw new IllegalArgumentException("Missing WatchConnectivity session context");
        }
        if (watchConnectivity == null
                || !pair.equals(watchConnectivity.pairId())
                || !epoch.equals(watchConnectivity.epoch())) {
            if (watchConnectivity != null) {
                watchConnectivity.destroy();
            }
            watchConnectivity = new WatchConnectivitySession(pair, epoch, BridgePaths.files());
            if (activeIdsBridge != null) {
                activeIdsBridge.enableWatchConnectivity(
                        watchConnectivity.resourceDir(),
                        watchConnectivity.allowlist());
            }
        }
        return watchConnectivity;
    }
    void publishClockFaceObservation(UUID epoch) { appServices.publishClockFaceObservation(epoch); }
    void beginClockFaceDelta(BridgeCommandCodec.Request request, int remoteCid) throws Exception { appServices.beginClockFaceDelta(request, remoteCid); }
    void advanceClockFaceDelta(int remoteCid) { appServices.advanceClockFaceDelta(remoteCid); }
    void clearClockFaceDeltaOnDisconnect() { appServices.clearClockFaceDeltaOnDisconnect(); }
    void advanceEventKitSync(int remoteCid) { appServices.advanceEventKitSync(remoteCid); }
    void clearEventKitSyncOnDisconnect() { appServices.clearEventKitSyncOnDisconnect(); }
    void finishEventKitSyncIfTerminal() { appServices.finishEventKitSyncIfTerminal(); }
    ClockFaceSyncClient clockFaceClient() { return appServices.clockFaceClient(); }
    ClockFaceSyncReceiver clockFaceReceiver() { return appServices.clockFaceReceiver(); }
    void forwardEncryptedHealthData(IdsModernSessionCoordinator.SessionEvent event) { appServices.forwardEncryptedHealthData(event); }
    void publishHealthPeerIdentity() { appServices.publishHealthPeerIdentity(); }
    PigmentPreferenceMirror pigmentMirror(UUID pair) throws IOException { return appServices.pigmentMirror(pair); }
    void publishPigmentMirror() throws IOException { appServices.publishPigmentMirror(); }
    MonogramPreferenceMirror monogramMirror(UUID pair) throws IOException { return appServices.monogramMirror(pair); }
    void publishMonogramMirror() throws IOException { appServices.publishMonogramMirror(); }
    WatchAppPreferencesMirror appPreferencesMirror(UUID pair) throws IOException { return appServices.appPreferencesMirror(pair); }
    void publishAppPreferencesMirror() throws IOException { appServices.publishAppPreferencesMirror(); }
    WeatherLocationsMirror weatherLocationsMirror(UUID pair) throws IOException { return appServices.weatherLocationsMirror(pair); }
    void handleIncomingProtobufEvent(IdsModernSessionCoordinator.SessionEvent event) { appServices.handleIncomingProtobufEvent(event); }
    void publishHealthRegistryObservation(IdsModernSessionCoordinator.SessionEvent event) { appServices.publishHealthRegistryObservation(event); }
    void drainPhonePingReplies(int remoteCid) { appServices.drainPhonePingReplies(remoteCid); }
    void processModernIdsOutput(NormalLinkIdsSessionBridge.Output output, int remoteCid, String label) throws Exception { outputProcessor.processModernIdsOutput(output, remoteCid, label); }
    static String idsServiceLogLabel(String service) { return ModernIdsOutputProcessor.idsServiceLogLabel(service); }
    static String idsTopicLogLabel(String topic) { return ModernIdsOutputProcessor.idsTopicLogLabel(topic); }























    void fireProactiveStaleFlowResets(int remoteCid) throws Exception {
        maintenance.fireProactiveStaleFlowResets(remoteCid);
    }

    void drainStaleFlowSeeds(int remoteCid) throws Exception {
        maintenance.drainStaleFlowSeeds(remoteCid);
    }

    void persistStaleFlowObservations(String reason) {
        maintenance.persistStaleFlowObservations(reason);
    }

    void flushPendingIdsFrames(int remoteCid) throws Exception {
        maintenance.flushPendingIdsFrames(remoteCid);
    }

    void markActivationPermitOnWireIfFlushed() {
        maintenance.markActivationPermitOnWireIfFlushed();
    }

    void markActivationPermitAcknowledgedByPeer() {
        maintenance.markActivationPermitAcknowledgedByPeer();
    }

    void maybeStartNanoRegistryProbe(int remoteCid) throws Exception {
        maintenance.maybeStartNanoRegistryProbe(remoteCid);
    }

    String requireAppIdsDeviceIdentifier() throws HostException {
        return maintenance.requireAppIdsDeviceIdentifier();
    }

    void persistPeerSpsMetadata(IdsSpsCompanionInfo info) throws Exception {
        maintenance.persistPeerSpsMetadata(info);
    }

    void sendIdsDeviceInfo(byte[] payload, boolean response, int remoteCid) throws Exception {
        maintenance.sendIdsDeviceInfo(payload, response, remoteCid);
    }

    void maybeProgressIdsDeviceInfo(int remoteCid) throws Exception {
        maintenance.maybeProgressIdsDeviceInfo(remoteCid);
    }

    boolean deviceInfoAllowsPostCommitResume() {
        return maintenance.deviceInfoAllowsPostCommitResume();
    }

    void maybeFlushPendingNanoSetup(int remoteCid) throws Exception {
        maintenance.maybeFlushPendingNanoSetup(remoteCid);
    }

    void holdControlSynForStaleTcp(int localCid, int remoteCid) throws Exception {
        maintenance.holdControlSynForStaleTcp(localCid, remoteCid);
    }

    void executeIdsBootstrapAction(IdsBootstrapState.Action action, int remoteCid) throws Exception {
        maintenance.executeIdsBootstrapAction(action, remoteCid);
    }
}
