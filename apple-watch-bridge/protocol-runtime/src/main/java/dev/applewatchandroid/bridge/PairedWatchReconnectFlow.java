package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.strategy.PairingStrategy;
import dev.applewatchandroid.bridge.strategy.ReconnectOutcome;
import dev.applewatchandroid.bridge.strategy.StrategyRegistry;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.transport.L2capChannelMux;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/**
 * Paired Watch direct/scanned LE reconnection, BT_CL negotiation, and
 * link-layer setup recovery for {@link NormalLinkLifecycleManager}.
 */
final class PairedWatchReconnectFlow {
    private static final long FAST_IRK_SCAN_TIMEOUT_MS = 4_000L;
    private static final long DIRECT_CONNECT_TIMEOUT_MS = 2_500L;
    private static final long FULL_SCAN_TIMEOUT_MS = 30_000L;
    private static final long PRE_ENCRYPT_SETTLE_MS = 25L;
    /**
     * The root shared-HCI broker grants the Watch the controller's initiator
     * for about 3 s per attempt, then cancels so Android's background
     * connections continue; each attempt waits slightly longer than that.
     */
    private static final long SHARED_DIRECT_ATTEMPT_MS = 5_000L;
    private static final long SHARED_RETRY_PAUSE_MS = 250L;

    private final HalTransportSession session;
    private final NormalLinkLifecycleManager normalLink;

    PairedWatchReconnectFlow(HalTransportSession session, NormalLinkLifecycleManager normalLink) {
        this.session = session;
        this.normalLink = normalLink;
    }

    /**
     * Reconnects only after a completed Hello on an already-committed
     * pairing. POLICY (0x40) and unpaired identity {@code 0x13} must not
     * open a new control SYN.
     */
    boolean tryReconnectAfterWatchDisconnect(
            String context,
            HostException disconnectError)
            throws Exception {
        if (disconnectError.getMessage() == null
                || !disconnectError.getMessage().contains("Watch disconnected")
                || session.activePairingSessionRecord == null
                || session.activePairingSessionRecord.state().wireValue()
                        < PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED.wireValue()) {
            return false;
        }
        if (!IdsPairedReconnectPolicy.allowReconnectAfterDisconnect(
                session.idsSession.idsControlRejectedByPolicy,
                session.idsSession.idsControlReadyObserved,
                session.activePairingSessionRecord.state().wireValue()
                        >= PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED.wireValue())) {
            log("[WatchHal] SKIP PAIRED RECONNECT after "
                    + context
                    + ": policy="
                    + session.idsSession.idsControlRejectedByPolicy
                    + " hello="
                    + session.idsSession.idsControlReadyObserved
                    + " pairedCommit="
                    + (session.activePairingSessionRecord.state().wireValue()
                        >= PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED.wireValue())
                    + "; "
                    + disconnectError.getMessage());
            return false;
        }
        if (session.activePairingSessionRecord != null
                && session.activePairingSessionRecord.state()
                        == PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED
                && session.postCommit.watchDrivenActivationObserved) {
            log("[WatchHal] ACTIVATION DELIVERED BEFORE DISCONNECT: advancing state to ACTIVATION_CONFIRMED.");
            try {
                PairingSessionRecord confirmed =
                        session.activePairingSessionRecord.advanceTo(
                                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
                session.persistAndReplaceActivePairingSession(confirmed);
            } catch (Exception advErr) {
                log("[WatchHal] Failed to persist ACTIVATION_CONFIRMED checkpoint: "
                        + safeMessage(advErr));
            }
        }
        log("[WatchHal] PAIRED RECONNECT TRIGGERED: Watch disconnected during "
                + context
                + ": "
                + disconnectError.getMessage()
                + "; requesting paired reconnection...");
        session.reconnectRequested = true;
        return true;
    }

    boolean reconnectPairedWatch() throws Exception {
        while (true) {
            if (session.activePairingSessionRecord == null) {
                return false;
            }
        byte[] targetAddress = session.peerConnectionAddress != null ? session.peerConnectionAddress.clone() : null;
        int targetAddressType = session.peerConnectionAddressType;
        session.connectionHandle = -1;

        int ownAddressType = session.localIdentity.addressType();
        if (session.hci.sharesController()) {
            connectThroughSharedController(targetAddress, targetAddressType, ownAddressType);
        }
        boolean preferScanFirst = !session.hci.sharesController()
                && targetAddressType == 1 && hasPeerIrk();
        if (preferScanFirst) {
            tryScanAndConnect(ownAddressType, FAST_IRK_SCAN_TIMEOUT_MS, true);
        }

        if (session.connectionHandle == -1
                && targetAddress != null
                && (targetAddressType == 0 || targetAddressType == 1)) {
            log(String.format(
                    Locale.US,
                    "[WatchHal] PAIRED RECONNECT: initiating direct LE connection to Watch (type=%d ownType=%d)...",
                    targetAddressType, ownAddressType));
            session.resetObservedLeLinkState();
            session.createPending = true;
            session.sendLeCreateConnection(
                    targetAddress,
                    targetAddressType,
                    ownAddressType);
            try {
                HciCodec.LeConnectionComplete connection =
                        normalLink.awaitConnectionComplete(targetAddress, targetAddressType, DIRECT_CONNECT_TIMEOUT_MS);
                recordLeConnection(connection, "PAIRED DIRECT LE ACL CONNECTED");
            } catch (HalTransportSession.StopRequested stopped) {
                throw stopped;
            } catch (Exception directFailed) {
                session.createPending = false;
                log("[WatchHal] Direct LE connection failed: "
                        + safeMessage(directFailed)
                        + "; scanning for Watch...");
                try {
                    session.sendCommandComplete(
                            HciCodec.OPCODE_LE_CREATE_CONNECTION_CANCEL,
                            new byte[0]);
                } catch (Exception ignored) {
                }
            }
        }

        if (session.connectionHandle == -1) {
            tryScanAndConnect(ownAddressType, FULL_SCAN_TIMEOUT_MS, false);
        }

        boolean isDirectIpsecLegacyS3 =
                session.activePairingSessionRecord != null
                        && session.activePairingSessionRecord.pairingStrategy()
                                == dev.applewatchandroid.bridge.spi.PairingStrategyId.DIRECT_IPSEC_S3
                        && session.activePairingSessionRecord.idsLinkKind()
                                == dev.applewatchandroid.bridge.spi.IdsLinkKind.DIRECT_IPSEC_OOBK
                        && session.activePairingSessionRecord.addressesConfirmed()
                        && session.activePairingSessionRecord.state().wireValue()
                                >= PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED.wireValue();
        if (session.activePairingSessionRecord != null
                && session.activePairingSessionRecord.isLegacyStrategy()
                && !isDirectIpsecLegacyS3) {
            return reconnectLegacyWatch(session.activePairingSessionRecord);
        }

        byte[] ltk = session.activeLongTermKey;
        if (ltk == null && session.activePairingSessionRecord != null && session.activePairingSessionRecord.bluetoothBond() != null) {
            try {
                ltk = BluetoothBondSecretRecord.extractLongTermKey(session.activePairingSessionRecord.bluetoothBond());
            } catch (Exception extractErr) {
                log("[WatchHal] Could not extract LTK from bond record: " + safeMessage(extractErr));
            }
        }

        if (ltk != null) {
            try {
                Thread.sleep(PRE_ENCRYPT_SETTLE_MS);
            } catch (InterruptedException ignored) {}
            log("[WatchHal] PAIRED RECONNECT: starting LE link encryption with stored LTK...");
            try {
                byte[] rand = session.activePairingSessionRecord != null
                        && !session.activePairingSessionRecord.smpSecureConnections()
                        ? session.activePairingSessionRecord.smpRand()
                        : new byte[8];
                int ediv = session.activePairingSessionRecord != null
                        && !session.activePairingSessionRecord.smpSecureConnections()
                        ? session.activePairingSessionRecord.smpEdiv()
                        : 0;
                try {
                    session.startLeEncryption(rand, ediv, ltk);
                } finally {
                    HalTransportSession.wipe(rand);
                }
                log("[WatchHal] PAIRED RECONNECT: LE link encryption active!");
            } catch (HostException encErr) {
                log("[WatchHal] PAIRED RECONNECT: Encryption failed on candidate ("
                        + safeMessage(encErr)
                        + "); candidate was not the bonded Watch, retrying scan...");
                if (session.connectionHandle != -1) {
                    try {
                        session.sendCommandStatus(HciCodec.OPCODE_DISCONNECT, HciCodec.buildDisconnectParameters(session.connectionHandle));
                        long disconnDeadline = BridgeClock.elapsedRealtime() + 1500;
                        while (BridgeClock.elapsedRealtime() < disconnDeadline) {
                            try {
                                HalTransportSession.Packet p = session.nextPacket(disconnDeadline);
                                if (p.kind == HalTransportSession.PacketKind.EVENT) {
                                    HciCodec.DisconnectionComplete dc = HciCodec.parseDisconnectionComplete(p.bytes);
                                    if (dc != null && dc.connectionHandle == session.connectionHandle) {
                                        break;
                                    }
                                }
                            } catch (Exception ignored) {
                                break;
                            }
                        }
                    } catch (Exception ignored) {}
                    session.connectionHandle = -1;
                }
                session.peerConnectionAddress = null;
                return false;
            }
        }

        session.negotiateLeLinkParameters(session.connectionHandle);

        byte[] versionPduTx = isDirectIpsecLegacyS3
                ? HciCodec.buildBtClVersionPdu(HciCodec.APPLE_IOS_BT_CL_FEATURES)
                : HciCodec.buildBtClVersionPdu();
        try {
            session.sendL2cap(
                    HciCodec.BT_CL_SIGNALING_CID,
                    versionPduTx,
                    "BT_CL VERSION");
        } finally {
            HalTransportSession.wipe(versionPduTx);
        }
        HciCodec.BtClPdu versionPdu =
                session.awaitBtClOpcode(
                        HciCodec.BT_CL_SIGNALING_CID,
                        HciCodec.BT_CL_VERSION_INFO,
                        HciCodec.BT_CL_CURRENT_VERSION);
        HciCodec.VersionInfo peerVersion =
                HciCodec.parseVersionInfo(versionPdu);
        normalLink.normalBtClVersion = peerVersion.version;
        normalLink.normalBtClFeatures = peerVersion.features;
        log(String.format(
                Locale.US,
                "[WatchHal] PAIRED BT_CL VERSION RX: version=%d features=0x%08X.",
                peerVersion.version,
                peerVersion.features));

        if (isDirectIpsecLegacyS3) {
            announceCompanionServices(peerVersion.version, peerVersion.features);
            byte[] pipeCapPdu = HciCodec.buildPipeCapabilityExchangePdu(
                    peerVersion.version,
                    peerVersion.features);
            try {
                session.sendL2cap(
                        HciCodec.BT_CL_SIGNALING_CID,
                        pipeCapPdu,
                        "BT_CL PIPE CAPABILITY EXCHANGE");
            } finally {
                HalTransportSession.wipe(pipeCapPdu);
            }
        }

        HciCodec.BtClPdu commonPdu;
        if (isDirectIpsecLegacyS3) {
            // The capture shows terminusLink about 1.5 s after the other registrations.
            logCommonServiceReplies(peerVersion.version, peerVersion.features, 1_500L);
            // Encrypted Watch5,11 post-pair links in iOS 24A435 register terminusLink via
            // SERVICE_ADDED (0x05) alongside 0x90 pipe capability exchange; fall back to
            // REMOTE_SERVICES if the Watch does not respond to SERVICE_ADDED.
            byte[] serviceAddedPdu = HciCodec.buildServiceAddedPdu(
                    peerVersion.version,
                    peerVersion.features,
                    HciCodec.terminusLinkService());
            try {
                commonPdu = sendAndAwaitCommonServices(
                        peerVersion.version,
                        peerVersion.features,
                        serviceAddedPdu,
                        "BT_CL SERVICE_ADDED com.apple.terminusLink",
                        4_000L,
                        true);
            } catch (HostException serviceAddedTimedOut) {
                if (serviceAddedTimedOut.getMessage() == null
                        || !serviceAddedTimedOut.getMessage().contains("Timed out waiting for BT_CL opcode")) {
                    throw serviceAddedTimedOut;
                }
                byte[] remoteServicesPdu = HciCodec.buildRemoteServicesPdu(
                        peerVersion.version,
                        peerVersion.features,
                        List.of(
                                HciCodec.terminusLinkService(),
                                HciCodec.terminusPairingService()));
                commonPdu = sendAndAwaitCommonServices(
                        peerVersion.version,
                        peerVersion.features,
                        remoteServicesPdu,
                        "BT_CL REMOTE_SERVICES com.apple.terminusLink / terminusPairing",
                        4_000L,
                        true);
            }
        } else {
            byte[] remoteServicesPdu = HciCodec.buildRemoteServicesPdu(
                    peerVersion.version,
                    peerVersion.features,
                    List.of(
                            HciCodec.terminusLinkService(),
                            HciCodec.terminusPairingService()));
            commonPdu = sendAndAwaitCommonServices(
                    peerVersion.version,
                    peerVersion.features,
                    remoteServicesPdu,
                    "BT_CL REMOTE_SERVICES com.apple.terminusLink / terminusPairing",
                    ProtocolHost.BT_CL_TIMEOUT_MS,
                    false);
        }
        List<Integer> services = HciCodec.parseCommonServices(commonPdu);
        IdsPairedReconnectPolicy.AdvertisedMode mode =
                IdsPairedReconnectPolicy.advertisedMode(services);
        if (mode == IdsPairedReconnectPolicy.AdvertisedMode.SETUP_ONLY) {
            if (session.operationalPairingId != null) {
                throw new HostException("Confirmed pair advertises setup only; preserving keys and refusing automatic fresh PIN pairing");
            }
            log("PAIRED RECONNECT: Watch advertises setup only; fresh PIN pairing required.");
            session.disconnectBeforeFreshPairing();
            session.activePairingSessionRecord.destroy();
            session.activePairingSessionRecord = null;
            return false;
        }
        if (mode != IdsPairedReconnectPolicy.AdvertisedMode.NORMAL) {
            throw new HostException("Watch did not advertise terminusLink on reconnect; common=" + services);
        }
        int selectedServiceId = HciCodec.TERMINUS_LINK_SERVICE_ID;

        session.sendL2cap(
                HciCodec.BT_CL_SIGNALING_CID,
                HciCodec.buildCreateChannelPdu(
                        peerVersion.version,
                        peerVersion.features,
                        HciCodec.TERMINUS_LOCAL_CID,
                        selectedServiceId),
                "BT_CL CREATE_CHANNEL localCID=0x0040 service=0x"
                        + Integer.toHexString(selectedServiceId));

        normalLink.sendNormalTimeSync();
        HciCodec.BtClPdu acceptPdu =
                session.awaitBtClOpcode(
                        HciCodec.BT_CL_SIGNALING_CID,
                        HciCodec.BT_CL_ACCEPT_CHANNEL,
                        peerVersion.version,
                        peerVersion.features);
        HciCodec.AcceptChannel accept =
                HciCodec.parseAcceptChannel(acceptPdu);
        log(String.format(
                Locale.US,
                "[WatchHal] PAIRED TERMINUS PIPE REOPENED: localCID=0x%04X remoteCID=0x%04X service=0x%04X.",
                HciCodec.TERMINUS_LOCAL_CID,
                accept.responderLocalCid,
                selectedServiceId));

        BtClNormalLinkHandoff normalHandoff =
                BtClNormalLinkHandoff.fromReconnectedChannel(
                        peerVersion.version,
                        HciCodec.TERMINUS_LOCAL_CID,
                        accept.responderLocalCid,
                        true);

        if (isDirectIpsecLegacyS3) {
            if (session.activePairingSessionRecord.localRole() != NrLinkBluetoothPrelude.LocalRole.RESPONDER) {
                PairingSessionRecord pinned =
                        session.activePairingSessionRecord.pinLocalRole(
                                NrLinkBluetoothPrelude.LocalRole.RESPONDER);
                try {
                    session.persistAndReplaceActivePairingSession(pinned);
                    pinned = null;
                } finally {
                    if (pinned != null) {
                        pinned.destroy();
                    }
                }
            }
        } else if (session.activePairingSessionRecord != null
                && session.activePairingSessionRecord.addressesConfirmed()
                && session.activePairingSessionRecord.localRole()
                == NrLinkBluetoothPrelude.LocalRole.RESPONDER
                && session.activePairingSessionRecord.state().wireValue()
                >= PairingSessionRecord.DurableState
                .ACTIVATION_CONFIRMED.wireValue()) {
            PairingSessionRecord pinned =
                    session.activePairingSessionRecord.pinLocalRole(
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            try {
                session.persistAndReplaceActivePairingSession(pinned);
                pinned = null;
                log("NORMAL PRELUDE: pinned stored role to INITIATOR. "
                        + "The responder projection answered the setup "
                        + "control socket from the Watch address, and "
                        + "the Watch kernel reset that acknowledgement.");
            } finally {
                if (pinned != null) {
                    pinned.destroy();
                }
            }
        }
        NrLinkBluetoothPrelude.PairingState preludeState =
                NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING;
        NrLinkBluetoothPrelude.LocalRole preferredReconnectRole =
                isDirectIpsecLegacyS3
                        ? NrLinkBluetoothPrelude.LocalRole.RESPONDER
                        : (session.activePairingSessionRecord != null
                                ? session.activePairingSessionRecord.localRole()
                                : NrLinkBluetoothPrelude.LocalRole.INITIATOR);
        NrLinkBluetoothPipeBootstrap bootstrap =
                NrLinkBluetoothPipeBootstrap.beginPaired(
                        normalHandoff,
                        preferredReconnectRole,
                        preludeState,
                        new SecureRandom());
        byte[] localPrelude =
                bootstrap.buildOutboundPreludeFrame();
        try {
            session.sendL2cap(
                    accept.responderLocalCid,
                    localPrelude,
                    "PAIRED NORMAL ERTM LOCAL PRELUDE");
        } finally {
            HalTransportSession.wipe(localPrelude);
        }

        NrLinkBluetoothSession.Negotiated negotiated = null;
        long preludeDeadline = BridgeClock.elapsedRealtime() + 10_000;
        while (negotiated == null) {
            HciCodec.L2capPdu l2cap =
                    normalLink.awaitNormalL2cap(
                            HciCodec.TERMINUS_LOCAL_CID,
                            preludeDeadline,
                            "paired normal prelude");
            L2capErtmCodec.Frame decoded = null;
            try {
                decoded =
                        L2capErtmCodec.decode(
                                HciCodec.TERMINUS_LOCAL_CID,
                                l2cap.payload,
                                normalHandoff.fcsEnabled());
                if (decoded.supervisory) {
                    try (L2capErtmSession.InboundResult control =
                                 bootstrap.acceptPeerControlFrame(l2cap.payload)) {
                        List<byte[]> immediate = control.immediateOutboundFrames();
                        normalLink.sendNormalFrames(
                                accept.responderLocalCid,
                                immediate,
                                "PAIRED NORMAL ERTM PRELUDE CONTROL");
                    }
                    continue;
                }
                negotiated =
                        bootstrap.acceptInboundPreludeFrame(l2cap.payload);
            } catch (IllegalArgumentException error) {
                throw new HostException(
                        "Paired normal prelude ERTM validation failed: "
                                + error.getMessage(),
                        error);
            } finally {
                if (decoded != null) {
                    HalTransportSession.wipe(decoded.information);
                }
                HalTransportSession.wipe(l2cap.payload);
            }
        }

        byte[] remotePreludeAck =
                bootstrap.buildRemotePreludeAcknowledgementFrame();
        try {
            session.sendL2cap(
                    accept.responderLocalCid,
                    remotePreludeAck,
                    "PAIRED NORMAL ERTM REMOTE PRELUDE RR");
        } finally {
            HalTransportSession.wipe(remotePreludeAck);
        }

        String remoteFlagsSummary =
                NormalLinkLifecycleManager.formatRemotePreludeFlags(
                        negotiated.remoteFlags);
        if (negotiated.localRole != session.activePairingSessionRecord.localRole()) {
            log("NORMAL PRELUDE: elected role="
                    + negotiated.localRole
                    + " stored role="
                    + session.activePairingSessionRecord.localRole()
                    + " ("
                    + remoteFlagsSummary
                    + "); a confirmed quartet keeps the stored role.");
        } else {
            log("NORMAL PRELUDE: role="
                    + negotiated.localRole
                    + " matches the stored quartet projection ("
                    + remoteFlagsSummary
                    + ").");
        }
        PairingSessionRecord negotiatedRecord =
                session.activePairingSessionRecord
                        .withPreludeNegotiated(
                                negotiated.localRole);
        try {
            session.persistAndReplaceActivePairingSession(
                    negotiatedRecord);
            negotiatedRecord = null;
        } finally {
            if (negotiatedRecord != null) {
                negotiatedRecord.destroy();
            }
        }

        NrLinkBluetoothPipeBootstrap.PreludeHandoff preludeHandoff =
                bootstrap.detach();
        if (DiagnosticLogPolicy.verbose()) {
            NormalLinkPipeSession.diagnosticLogger =
                    ProtocolHost::log;
        } else {
            NormalLinkPipeSession.diagnosticLogger = null;
        }
        NormalLinkPipeSession pipe =
                NormalLinkPipeSession.resumeFromPairingRecord(
                        new SecureRandom(),
                        preludeHandoff,
                        session.activePairingSessionRecord,
                        session.companionProfile().normalLink(
                                session.activePairingSessionRecord.localIdsDeviceUuid()));
        log(session.postCommit.addressProjection("provisional", pipe));
        pipe.enableLinkDirectorAnnouncements(LinkDirectorMessageCodec.sequenceSeed(
                System.currentTimeMillis(), BridgeClock.elapsedRealtimeNanos()), ProtocolHost::log);
        List<byte[]> initialOrdinary =
                pipe.continueAfterPrelude();
        normalLink.sendNormalFrames(
                accept.responderLocalCid,
                initialOrdinary,
                "PAIRED NORMAL CLASS-D START");

        long modernRegistrationDeadlineMs =
                BridgeClock.elapsedRealtime() + 15_000;
        while (BridgeClock.elapsedRealtime()
                < modernRegistrationDeadlineMs) {
            session.postCommit.checkpointOrdinaryRegistration(
                    pipe);
            if (pipe.registrationBarrierSatisfied()) {
                log(session.postCommit.addressProjection("after-ike", pipe));
                log("PAIRED NORMAL REGISTRATION BARRIER PASS: "
                        + "Class D connected=true, "
                        + "Class C connected=true; physical "
                        + "Watch confirmKeysForClass(D/C) "
                        + "prerequisites delivered.");
                session.idsSession.attachModernIdsSession(
                        pipe);
                pipe = null;
                log("PAIRED NORMAL PIPE RESUMED: ready for modern IDS hold and proxy activation!");
                // Post-commit starts inside the bootstrap below, once the IDS
                // control channel is up. Sending here would race it: the Watch
                // rejects every service connector opened before its control
                // Hello, so the setup messages would only queue.
                session.idsSession.fireProactiveStaleFlowResets(
                        accept.responderLocalCid);
                session.reconnectRequested = false;
                session.idsSession.runModernIdsBootstrapAndHold(
                        HciCodec.TERMINUS_LOCAL_CID,
                        accept.responderLocalCid);
                if (!session.reconnectRequested) {
                    return true;
                }
                log("[WatchHal] PAIRED RECONNECT LOOP: re-establishing connection without call stack recursion...");
                continue;
            }

            HciCodec.L2capPdu l2cap =
                    normalLink.awaitNormalL2cap(
                            HciCodec.TERMINUS_LOCAL_CID,
                            modernRegistrationDeadlineMs,
                            "paired ordinary Class D/Class C");
            try (NormalLinkPipeSession.InboundResult
                    result =
                    pipe.acceptErtmFrame(
                            l2cap.payload)) {
                if (result.ertmSupervisory()) {
                    log(String.format(
                            Locale.US,
                            "PAIRED NORMAL ERTM RX: kind=S function=%d "
                                    + "reqSeq=%d informationBytes=%d; "
                                    + "packet bytes logged=false.",
                            result.ertmSupervisoryFunction(),
                            result.ertmRequestSequence(),
                            result.ertmInformationLength()));
                } else {
                    log(String.format(
                            Locale.US,
                            "PAIRED NORMAL ERTM RX: kind=I txSeq=%d "
                                    + "reqSeq=%d informationBytes=%d; "
                                    + "packet bytes logged=false.",
                            result.ertmTxSequence(),
                            result.ertmRequestSequence(),
                            result.ertmInformationLength()));
                }
                List<byte[]> immediate =
                        result.immediateErtmFrames();
                normalLink.sendNormalFrames(
                        accept.responderLocalCid,
                        immediate,
                        "PAIRED NORMAL ORDINARY IKE/ERTM");

                List<NormalLinkPipeSession.DeliveredIp>
                        delivered =
                        result.deliveredIp();
                try {
                    if (!delivered.isEmpty()) {
                        boolean registrationBarrier =
                                pipe.registrationBarrierSatisfied();
                        if (registrationBarrier) {
                            log("PAIRED NORMAL REGISTRATION BARRIER PASS: "
                                    + "Class D connected=true, "
                                    + "Class C connected=true; physical "
                                    + "Watch confirmKeysForClass(D/C) "
                                    + "prerequisites delivered (early IP).");
                            session.idsSession.attachModernIdsSession(
                                    pipe);
                            pipe = null;
                            session.reconnectRequested = false;
                            session.idsSession.runModernIdsBootstrapWithInitialIp(
                                    HciCodec.TERMINUS_LOCAL_CID,
                                    accept.responderLocalCid,
                                    delivered);
                            if (!session.reconnectRequested) {
                                return true;
                            }
                            log("[WatchHal] PAIRED RECONNECT LOOP: re-establishing connection without call stack recursion (early IP)...");
                            continue;
                        }
                        if (pipe.classDEstablished()) {
                            log("PAIRED NORMAL CLASS-D EARLY IP: "
                                    + delivered.size()
                                    + " packet(s) received before Class C settled; safe early drop/settle.");
                        } else if (!NormalLinkPipeSession
                                .canDiscardBeforeIdsAttachment(
                                        delivered)) {
                            throw new HostException(
                                    "Unexpected unicast IP before ordinary "
                                            + "registration barrier satisfied");
                        }
                    }
                } finally {
                    if (pipe != null) {
                        for (NormalLinkPipeSession.DeliveredIp
                                packet : delivered) {
                            packet.destroy();
                        }
                        delivered.clear();
                    }
                }
            } finally {
                HalTransportSession.wipe(l2cap.payload);
            }
        }
        throw new HostException(
                "Timed out waiting for paired ordinary Class-D/Class-C registration");
        }
    }

    private boolean reconnectLegacyWatch(PairingSessionRecord restored) throws Exception {
        StrategyRegistry registry = HalHciTransportAdapter.createSessionRegistry();
        PairingStrategy strategy = registry.forRecord(restored);
        HalHciTransportAdapter hciAdapter = new HalHciTransportAdapter(session);
        log("PAIRING_STRATEGY_V1:" + restored.pairingStrategy().wireId());
        try (L2capChannelMux mux = new L2capChannelMux(hciAdapter);
             StrategySessionContext ctx = HalHciTransportAdapter.createContext(
                     session,
                     restored.pairingStrategy(),
                     mux,
                     null,
                     restored.peerProductType(),
                     restored.peerBuildVersion(),
                     restored.localIdsDeviceUuid(),
                     LEGACY_UTUN_BRINGUP_WINDOW_MS)) {
            ReconnectOutcome outcome;
            try {
                outcome = strategy.reconnect(ctx, restored);
            } catch (HostException encOrLinkFailure) {
                String msg = encOrLinkFailure.getMessage();
                if (msg != null && msg.contains("LEGACY_RECONNECT_ENCRYPT_FAILED")) {
                    log("[EXPERIMENTAL LEGACY] PAIRED RECONNECT: Encryption failed on candidate ("
                            + safeMessage(encOrLinkFailure)
                            + "); clearing stale peer address and retrying scan...");
                    if (session.connectionHandle != -1) {
                        try {
                            session.sendCommandStatus(
                                    HciCodec.OPCODE_DISCONNECT,
                                    HciCodec.buildDisconnectParameters(session.connectionHandle));
                            long disconnDeadline = BridgeClock.elapsedRealtime() + 1500;
                            while (BridgeClock.elapsedRealtime() < disconnDeadline) {
                                try {
                                    HalTransportSession.Packet p = session.nextPacket(disconnDeadline);
                                    if (p.kind == HalTransportSession.PacketKind.EVENT) {
                                        HciCodec.DisconnectionComplete dc =
                                                HciCodec.parseDisconnectionComplete(p.bytes);
                                        if (dc != null && dc.connectionHandle == session.connectionHandle) {
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                    break;
                                }
                            }
                        } catch (Exception ignored) {
                        }
                        session.connectionHandle = -1;
                    }
                    session.peerConnectionAddress = null;
                    return false;
                }
                throw encOrLinkFailure;
            }
            if (mux.wasDisconnected()) {
                session.connectionHandle = -1;
            }
            if (outcome.nanoRegistryProbeStatus() != null && !outcome.nanoRegistryProbeStatus().isBlank()) {
                session.legacyNanoRegistryProbeStatus = outcome.nanoRegistryProbeStatus();
            }
            if (outcome.watchPropertiesObserved()) {
                session.legacyWatchPropertiesObserved = true;
            }
            if (outcome.reconnected()) {
                session.legacyPairingCompleted = true;
                log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] PAIRED RECONNECT PASS: strategy=S%d link=%s detail=%s.",
                        outcome.strategyId().wireId(),
                        outcome.idsLinkKind(),
                        outcome.detail()));
                return true;
            }
            if (outcome.setupOnly()) {
                if (session.operationalPairingId != null) {
                    throw new HostException(
                            "Confirmed legacy pair advertises setup only; preserving keys and refusing automatic fresh pairing");
                }
                log("[EXPERIMENTAL LEGACY] PAIRED RECONNECT: Watch advertises setup only; clearing stale record.");
                session.disconnectBeforeFreshPairing();
                if (session.activePairingSessionRecord != null) {
                    session.activePairingSessionRecord.destroy();
                    session.activePairingSessionRecord = null;
                }
                return false;
            }
            log(String.format(
                    Locale.US,
                    "[EXPERIMENTAL LEGACY] PAIRED RECONNECT INCOMPLETE: strategy=S%d detail=%s.",
                    outcome.strategyId().wireId(),
                    outcome.detail()));
            return false;
        }
    }

    /**
     * SERVICE_ADDED records an iOS 24A435 capture shows ahead of the 0x90 exchange
     * on an encrypted Watch5,11 link (a pairing link; no paired reconnect with this
     * Watch was captured). IDs are offset so none collides with terminusLink.
     */
    private void announceCompanionServices(int peerVersion, long peerFeatures)
            throws Exception {
        announceService(peerVersion, peerFeatures, 0x11, 2, "com.apple.BT.TS\0", 1);
        announceService(peerVersion, peerFeatures, 0x12, 0, "CBProxy\0", 1);
        announceService(peerVersion, peerFeatures, 0x13, 0, "com.apple.sharing.pautounlock\0", 1);
        announceService(peerVersion, peerFeatures, 0x15, 1, "com.apple.BTLEServer.classic\0", 1);
        announceService(peerVersion, peerFeatures, 0x16, 2, "wp.continuity\0", 0);
        announceService(peerVersion, peerFeatures, 0x17, 0, "CLink\0", 1);
        announceService(peerVersion, peerFeatures, 0x18, 0, "CLinkHP\0", 1);
        announceService(peerVersion, peerFeatures, 0x19, 1, "com.apple.ep\0", 1);
    }

    private void announceService(
            int peerVersion, long peerFeatures, int id, int type, String name, int flags)
            throws Exception {
        session.sendL2cap(
                HciCodec.BT_CL_SIGNALING_CID,
                HciCodec.buildServiceAddedPdu(
                        peerVersion,
                        peerFeatures,
                        new HciCodec.BtClServiceRecord(
                                id,
                                type,
                                name.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                flags)),
                "BT_CL SERVICE_ADDED companion id=0x" + Integer.toHexString(id));
    }

    /** Drains COMMON_SERVICES replies for the companion registrations. */
    private void logCommonServiceReplies(int peerVersion, long peerFeatures, long windowMs)
            throws Exception {
        long deadline = BridgeClock.elapsedRealtime() + windowMs;
        long remaining;
        while ((remaining = deadline - BridgeClock.elapsedRealtime()) > 0) {
            try {
                HciCodec.BtClPdu reply = session.awaitBtClOpcode(
                        HciCodec.BT_CL_SIGNALING_CID,
                        HciCodec.BT_CL_COMMON_SERVICES,
                        peerVersion,
                        peerFeatures,
                        null,
                        remaining);
                log("BT_CL COMPANION COMMON_SERVICES: ids=" + HciCodec.parseCommonServices(reply));
            } catch (HostException windowElapsed) {
                if (windowElapsed.getMessage() == null
                        || !windowElapsed.getMessage().contains("Timed out waiting for BT_CL opcode")) {
                    throw windowElapsed;
                }
                return;
            }
        }
    }

    private HciCodec.BtClPdu sendAndAwaitCommonServices(
            int peerVersion,
            long peerFeatures,
            byte[] offerPdu,
            String label,
            long timeoutMs,
            boolean ignoreEmptyCompanionReplies) throws Exception {
        try {
            session.sendL2cap(HciCodec.BT_CL_SIGNALING_CID, offerPdu, label);
            long deadline = BridgeClock.elapsedRealtime() + timeoutMs;
            while (true) {
                long remaining = deadline - BridgeClock.elapsedRealtime();
                if (remaining <= 0L) {
                    throw new HostException("Timed out waiting for BT_CL opcode 0x02");
                }
                HciCodec.BtClPdu reply = session.awaitBtClOpcode(
                        HciCodec.BT_CL_SIGNALING_CID,
                        HciCodec.BT_CL_COMMON_SERVICES,
                        peerVersion,
                        peerFeatures,
                        offerPdu,
                        remaining);
                List<Integer> ids = HciCodec.parseCommonServices(reply);
                // A late reply for a companion registration (including an empty rejection)
                // is not our answer when companion services were just announced.
                if (ids.contains(HciCodec.TERMINUS_LINK_SERVICE_ID)
                        || ids.contains(HciCodec.TERMINUS_PAIRING_SERVICE_ID)
                        || (!ignoreEmptyCompanionReplies && ids.isEmpty())) {
                    return reply;
                }
                log("BT_CL COMPANION COMMON_SERVICES: ids=" + ids);
            }
        } finally {
            HalTransportSession.wipe(offerPdu);
        }
    }

    /**
     * Shared-HCI reconnect: Android owns scanning and advertising on the
     * physical controller, so the Watch session never scans. It issues a legacy
     * directed LE Create Connection to the bonded peer; the broker turns that
     * into an extended create through the controller resolving list (the Watch
     * entry is installed at server bootstrap) and reports a legacy connection
     * complete carrying this target address.
     */
    private void connectThroughSharedController(
            byte[] targetAddress,
            int targetAddressType,
            int ownAddressType) throws Exception {
        if (targetAddress == null || (targetAddressType != 0 && targetAddressType != 1)) {
            throw new HostException("Shared controller reconnect requires the saved Watch address");
        }
        long deadline = BridgeClock.elapsedRealtime() + FULL_SCAN_TIMEOUT_MS;
        String lastFailure = "no attempt";
        int attempts = 0;
        while (session.connectionHandle == -1 && BridgeClock.elapsedRealtime() < deadline) {
            session.checkStop();
            attempts++;
            session.resetObservedLeLinkState();
            try {
                session.createPending = true;
                session.sendCommandStatus(
                        HciCodec.OPCODE_LE_CREATE_CONNECTION,
                        HciCodec.buildLeCreateConnectionParameters(
                                targetAddress, targetAddressType, ownAddressType));
                HciCodec.LeConnectionComplete connection = normalLink.awaitConnectionComplete(
                        targetAddress, targetAddressType, SHARED_DIRECT_ATTEMPT_MS);
                recordLeConnection(connection, "SHARED CONTROLLER PAIRED LE ACL CONNECTED");
                return;
            } catch (HalTransportSession.StopRequested stopped) {
                throw stopped;
            } catch (HostException attemptFailed) {
                session.createPending = false;
                lastFailure = safeMessage(attemptFailed);
                BridgeClock.sleep(SHARED_RETRY_PAUSE_MS);
            }
        }
        throw new HostException("Shared controller reconnect did not connect after "
                + attempts + " directed attempt(s): " + lastFailure);
    }

    private boolean hasPeerIrk() {
        if (session.activePairingSessionRecord == null
                || session.activePairingSessionRecord.bluetoothBond() == null) {
            return false;
        }
        byte[] irk = null;
        try {
            irk = BluetoothBondSecretRecord.extractPeerIdentityResolvingKey(
                    session.activePairingSessionRecord.bluetoothBond());
            return irk != null && irk.length == 16;
        } catch (Exception ignored) {
            return false;
        } finally {
            HalTransportSession.wipe(irk);
        }
    }

    private void tryScanAndConnect(
            int ownAddressType,
            long timeoutMs,
            boolean allowTimeoutFallback) throws Exception {
        log(allowTimeoutFallback
                ? "[WatchHal] PAIRED RECONNECT: fast IRK scan for Watch advertisement..."
                : "[WatchHal] PAIRED RECONNECT: scanning for Watch advertisement after respring/restart...");
        session.setLeScanEnabled(true);
        HciCodec.AdvertisingReport target = null;
        try {
            target = normalLink.awaitPairedTarget(timeoutMs);
        } catch (HalTransportSession.StopRequested stopped) {
            throw stopped;
        } catch (HostException | java.util.concurrent.TimeoutException scanFailed) {
            if (!allowTimeoutFallback) {
                throw scanFailed;
            }
            log("[WatchHal] Fast IRK scan did not match within "
                    + timeoutMs + " ms (" + safeMessage(scanFailed) + "); falling back to direct LE connection...");
            return;
        } finally {
            try {
                session.setLeScanEnabled(false);
            } catch (Exception ignored) {
            }
        }
        if (target != null && session.connectionHandle == -1) {
            if (target.setup != null) {
                if (target.setup.decodedIdentifier != null) {
                    session.activeWatchSetupIdentifier = target.setup.decodedIdentifier;
                }
                if (target.setup.decodedMetadata != null) {
                    session.activeWatchSetupMetadata = target.setup.decodedMetadata;
                }
            }
            session.resetObservedLeLinkState();
            session.createPending = true;
            session.sendLeCreateConnection(target, ownAddressType);
            HciCodec.LeConnectionComplete connection =
                    normalLink.awaitConnectionComplete(target);
            recordLeConnection(connection, "PAIRED LE ACL CONNECTED");
        }
    }

    private void recordLeConnection(HciCodec.LeConnectionComplete connection, String logLabel) {
        session.createPending = false;
        session.connectionHandle = connection.connectionHandle;
        session.peerConnectionAddressType = connection.peerAddressType;
        session.peerConnectionAddress = connection.peerAddress.clone();
        log(String.format(
                Locale.US,
                "[WatchHal] %s: handle=0x%04X",
                logLabel,
                session.connectionHandle));
    }

}
