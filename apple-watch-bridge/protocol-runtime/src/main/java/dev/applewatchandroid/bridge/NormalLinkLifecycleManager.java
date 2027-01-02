package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.discovery.CompositeDiscoveryEngine;
import dev.applewatchandroid.bridge.spi.DiscoveredWatch;
import dev.applewatchandroid.bridge.spi.DiscoveryEventCodec;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import dev.applewatchandroid.bridge.spi.WatchAdvertisedProfile;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/**
 * Watch BLE setup/paired scanning, LE connection establishment, {@code BT_CL} normal handoff,
 * and paired reconnect lifecycle.
 */
final class NormalLinkLifecycleManager {
    private final java.util.ArrayDeque<PendingNormalFrame> pendingNormalFrames = new java.util.ArrayDeque<>();
    final java.util.concurrent.atomic.AtomicLong controllerConnectionGeneration = new java.util.concurrent.atomic.AtomicLong();
    private record PendingNormalFrame(int handle,long generation,NormalLinkIdsSessionBridge owner,int cid,byte[] bytes,String label,boolean paced) { }
    private final HalTransportSession session;
    /** Peer addresses that answered BT_CL but published no terminusPairing. */
    final java.util.Set<String> rejectedSetupCandidates = new java.util.HashSet<>();
    long modernRegistrationDeadlineMs = -1;
    long normalFramePaceMs = 15L;
    int normalBtClVersion = HciCodec.BT_CL_CURRENT_VERSION;
    long normalBtClFeatures;
    final BluetoothLinkMaintenance.AttServer normalAttServer =
            new BluetoothLinkMaintenance.AttServer(HalGattServer::handleRequest);
    final BluetoothFixedChannelRouter fixedChannelRouter = new BluetoothFixedChannelRouter();

    private final PairedWatchReconnectFlow reconnectFlow;

    NormalLinkLifecycleManager(HalTransportSession session) {
        this.session = session;
        this.reconnectFlow = new PairedWatchReconnectFlow(session, this);
    }
    void completeModernNormalRegistration(
            int peerVersion)
            throws Exception {
        if (session.activePairingSessionRecord == null
                || session.activePairingSessionRecord.state()
                != PairingSessionRecord.DurableState
                .SMP_BONDED_RAW
                || modernRegistrationDeadlineMs <= 0) {
            throw new HostException(
                    "Bonded pairing generation is unavailable for "
                            + "modern registration");
        }
        requireModernRegistrationTime(
                "BT_CL normal handoff");

        BtClNormalLinkHandoff normalHandoff =
                BtClNormalLinkHandoff.begin(
                        peerVersion,
                        true);
        NrLinkBluetoothPipeBootstrap bootstrap = null;
        NrLinkBluetoothPipeBootstrap.PreludeHandoff
                preludeHandoff = null;
        NormalLinkPipeSession pipe = null;
        try {
            byte[] serviceAdded =
                    normalHandoff.advertise();
            try {
                session.sendL2cap(
                        HciCodec.BT_CL_SIGNALING_CID,
                        serviceAdded,
                        "NORMAL BT_CL SERVICE_ADDED terminusLink");
            } finally {
                HalTransportSession.wipe(
                        serviceAdded);
            }

            HciCodec.BtClPdu commonServices =
                    session.awaitBtClOpcode(
                            HciCodec.BT_CL_SIGNALING_CID,
                            HciCodec.BT_CL_COMMON_SERVICES,
                            peerVersion,
                            normalHandoff);
            byte[] createChannel =
                    normalHandoff.acceptCommonServices(
                            commonServices);
            try {
                session.sendL2cap(
                        HciCodec.BT_CL_SIGNALING_CID,
                        createChannel,
                        "NORMAL BT_CL CREATE_CHANNEL "
                                + "localCID=0x0041 service=0x0002");
            } finally {
                HalTransportSession.wipe(
                        createChannel);
            }

            sendNormalTimeSync();

            HciCodec.BtClPdu acceptedChannel =
                    session.awaitBtClOpcode(
                            HciCodec.BT_CL_SIGNALING_CID,
                            HciCodec.BT_CL_ACCEPT_CHANNEL,
                            peerVersion);
            normalHandoff.acceptChannel(
                    acceptedChannel);
            int localCid =
                    normalHandoff.requesterLocalCid();
            int remoteCid =
                    normalHandoff.responderLocalCid();
            log(String.format(
                    Locale.US,
                    "NORMAL PIPE OPEN: localCID=0x%04X "
                            + "remoteCID=0x%04X ERTM=true FCS=%s; "
                            + "same encrypted ACL=true.",
                    localCid,
                    remoteCid,
                    normalHandoff.fcsEnabled()));

            bootstrap =
                    NrLinkBluetoothPipeBootstrap.begin(
                            normalHandoff,
                            new SecureRandom());
            byte[] localPrelude =
                    bootstrap.buildOutboundPreludeFrame();
            try {
                session.sendL2cap(
                        remoteCid,
                        localPrelude,
                        "NORMAL ERTM LOCAL PRELUDE");
            } finally {
                HalTransportSession.wipe(
                        localPrelude);
            }

            NrLinkBluetoothSession.Negotiated negotiated =
                    null;
            while (negotiated == null) {
                HciCodec.L2capPdu l2cap =
                        awaitNormalL2cap(
                                localCid,
                                modernRegistrationDeadlineMs,
                                "normal prelude");
                L2capErtmCodec.Frame decoded = null;
                try {
                    decoded =
                            L2capErtmCodec.decode(
                                    localCid,
                                    l2cap.payload,
                                    normalHandoff
                                            .fcsEnabled());
                    if (decoded.supervisory) {
                        try (L2capErtmSession.InboundResult
                                control =
                                bootstrap
                                        .acceptPeerControlFrame(
                                                l2cap.payload)) {
                            List<byte[]> immediate =
                                    control
                                            .immediateOutboundFrames();
                            sendNormalFrames(
                                    remoteCid,
                                    immediate,
                                    "NORMAL ERTM PRELUDE CONTROL");
                        }
                        continue;
                    }
                    negotiated =
                            bootstrap
                                    .acceptInboundPreludeFrame(
                                            l2cap.payload);
                } catch (IllegalArgumentException error) {
                    throw new HostException(
                            "Normal prelude ERTM validation failed: "
                                    + error.getMessage(),
                            error);
                } finally {
                    if (decoded != null) {
                        HalTransportSession.wipe(
                                decoded.information);
                    }
                    HalTransportSession.wipe(
                            l2cap.payload);
                }
            }

            byte[] remotePreludeAck =
                    bootstrap
                            .buildRemotePreludeAcknowledgementFrame();
            try {
                session.sendL2cap(
                        remoteCid,
                        remotePreludeAck,
                        "NORMAL ERTM REMOTE PRELUDE RR");
            } finally {
                HalTransportSession.wipe(
                        remotePreludeAck);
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
            log("NORMAL PRELUDE PASS: state=13, flags accepted, "
                    + "ordinary role="
                    + negotiated.localRole
                    + ", "
                    + formatRemotePreludeFlags(negotiated.remoteFlags)
                    + "; UUID bytes logged=false; durable role "
                    + "checkpointed.");

            preludeHandoff =
                    bootstrap.detach();
            pipe =
                    NormalLinkPipeSession
                            .resumeFromPairingRecord(
                                    new SecureRandom(),
                                    preludeHandoff,
                                    session.activePairingSessionRecord,
                                    session.companionProfile().normalLink(
                                                    session.activePairingSessionRecord
                                                            .localIdsDeviceUuid()));
            preludeHandoff = null;

            pipe.enableLinkDirectorAnnouncements(LinkDirectorMessageCodec.sequenceSeed(
                    System.currentTimeMillis(), BridgeClock.elapsedRealtimeNanos()), ProtocolHost::log);

            List<byte[]> initialOrdinary =
                    pipe.continueAfterPrelude();
            sendNormalFrames(
                    remoteCid,
                    initialOrdinary,
                    "NORMAL CLASS-D START");

            while (BridgeClock.elapsedRealtime()
                    < modernRegistrationDeadlineMs) {
                session.postCommit.checkpointOrdinaryRegistration(
                        pipe);
                if (pipe.registrationBarrierSatisfied()) {
                    log("NORMAL REGISTRATION BARRIER PASS: "
                            + "Class D connected=true, "
                            + "Class C connected=true; physical "
                            + "Watch confirmKeysForClass(D/C) "
                            + "prerequisites delivered.");
                    session.idsSession.attachModernIdsSession(
                            pipe);
                    pipe = null;
                    session.reconnectRequested = false;
                    session.idsSession.runModernIdsBootstrapAndHold(
                            localCid,
                            remoteCid);
                    if (session.reconnectRequested) {
                        reconnectPairedWatch();
                    }
                    return;
                }

                HciCodec.L2capPdu l2cap =
                        awaitNormalL2cap(
                                localCid,
                                modernRegistrationDeadlineMs,
                                "ordinary Class D/Class C");
                try (NormalLinkPipeSession.InboundResult
                        result =
                        pipe.acceptErtmFrame(
                                l2cap.payload)) {
                    if (result.ertmSupervisory()) {
                        log(String.format(
                                Locale.US,
                                "NORMAL ERTM RX: kind=S function=%d "
                                        + "reqSeq=%d informationBytes=%d; "
                                        + "packet bytes logged=false.",
                                result.ertmSupervisoryFunction(),
                                result.ertmRequestSequence(),
                                result.ertmInformationLength()));
                    } else {
                        log(String.format(
                                Locale.US,
                                "NORMAL ERTM RX: kind=I txSeq=%d "
                                        + "reqSeq=%d informationBytes=%d; "
                                        + "packet bytes logged=false.",
                                result.ertmTxSequence(),
                                result.ertmRequestSequence(),
                                result.ertmInformationLength()));
                    }
                    if (result.ikeRetransmissions() > 0) {
                        log("NORMAL IKE RETRANSMISSION: count="
                                + result.ikeRetransmissions()
                                + "; exact prior request matched and "
                                + "cached byte-identical response reused; "
                                + "packet bytes logged=false.");
                    }
                    if (result.ikeSaInitCapabilityFlags() != 0) {
                        int capabilities =
                                result.ikeSaInitCapabilityFlags();
                        log("NORMAL IKE_SA_INIT PEER CAPABILITIES: "
                                + "childless="
                                + ((capabilities
                                & OrdinaryIkeSaInit
                                .CAPABILITY_CHILDLESS) != 0)
                                + " usePpk="
                                + ((capabilities
                                & OrdinaryIkeSaInit
                                .CAPABILITY_USE_PPK) != 0)
                                + "; capability booleans only; "
                                + "packet/key bytes logged=false; "
                                + "pairing PPK reused=false.");
                    }
                    if (result.preSaStaleEspDrops() > 0) {
                        log("NORMAL PRE-SA STALE ESP DROP: count="
                                + result.preSaStaleEspDrops()
                                + "; responder has no fresh Child SA; "
                                + "link-local multicast "
                                + "packet authenticated=false, "
                                + "delivered=false; address/SPI/packet "
                                + "bytes logged=false.");
                    }
                    for (String observation
                            : result.linkDirectorObservations()) {
                        log("NORMAL LINK DIRECTOR RX: "
                                + observation
                                + "; protected request authenticated=true, "
                                + "empty INFORMATIONAL ACK queued=true, "
                                + "Class-C unlock changed=false.");
                    }
                    List<byte[]> immediate =
                            result.immediateErtmFrames();
                    sendNormalFrames(
                            remoteCid,
                            immediate,
                            "NORMAL ORDINARY IKE/ERTM");

                    List<NormalLinkPipeSession.DeliveredIp>
                            delivered =
                            result.deliveredIp();
                    try {
                        if (!delivered.isEmpty()) {
                            boolean registrationBarrier =
                                    pipe.registrationBarrierSatisfied();
                            if (registrationBarrier) {
                                log("NORMAL REGISTRATION BARRIER PASS: "
                                        + "Class D connected=true, "
                                        + "Class C connected=true; physical "
                                        + "Watch confirmKeysForClass(D/C) "
                                        + "prerequisites delivered (early IP).");
                                session.idsSession.attachModernIdsSession(
                                        pipe);
                                pipe = null;
                                session.idsSession.runModernIdsBootstrapWithInitialIp(
                                        localCid,
                                        remoteCid,
                                        delivered);
                                return;
                            }
                            if (!NormalLinkPipeSession
                                    .canDiscardBeforeIdsAttachment(
                                            delivered)) {
                                throw new HostException(
                                        "Normal IP payload is not eligible "
                                                + "for pre-IDS discard: "
                                                + "count="
                                                + delivered.size()
                                                + " first={"
                                                + delivered.get(0)
                                                .safeStructure()
                                                + "}");
                            }
                            log("NORMAL PRE-IDS CLASS-D LINK-LOCAL "
                                    + "MULTICAST DROP: "
                                    + "count="
                                    + delivered.size()
                                    + " first={"
                                    + delivered.get(0)
                                    .safeStructure()
                                    + "}; registration barrier="
                                    + registrationBarrier
                                    + "; ERTM acknowledged=true; "
                                    + "consumer attached=false; "
                                    + "payload destroyed=true.");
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

                    List<byte[]> controls =
                            result.controlMessages();
                    try {
                        if (!controls.isEmpty()) {
                            log("NORMAL CONTROL RX: count="
                                    + controls.size()
                                    + "; bytes logged=false.");
                        }
                    } finally {
                        for (byte[] control : controls) {
                            HalTransportSession.wipe(
                                    control);
                        }
                        controls.clear();
                    }
                } catch (IllegalArgumentException
                        | IllegalStateException error) {
                    throw new HostException(
                            "Ordinary normal-link validation failed: "
                                    + error.getMessage(),
                            error);
                } finally {
                    HalTransportSession.wipe(
                            l2cap.payload);
                }
            }
            throw new HostException(
                    "Modern registration exceeded the "
                            + MODERN_REGISTRATION_TIMEOUT_MS
                            + " ms post-SMP local deadline");
        } finally {
            if (pipe != null) {
                pipe.close();
            }
            if (preludeHandoff != null) {
                preludeHandoff.close();
            }
            if (bootstrap != null) {
                bootstrap.close();
            }
        }
    }

    boolean tryReconnectAfterWatchDisconnect(
            String context,
            HostException disconnectError)
            throws Exception {
        return reconnectFlow.tryReconnectAfterWatchDisconnect(
                context,
                disconnectError);
    }

    boolean reconnectPairedWatch() throws Exception {
        return reconnectFlow.reconnectPairedWatch();
    }

    HciCodec.L2capPdu awaitNormalL2cap(
            int destinationCid,
            long deadline,
            String label)
            throws Exception {
        while (BridgeClock.elapsedRealtime() < deadline) {
            HalTransportSession.Packet packet;
            try {
                packet =
                        session.nextPacket(
                                deadline);
            } catch (TimeoutException complete) {
                break;
            }
            if (packet.kind == HalTransportSession.PacketKind.EVENT) {
                HciCodec.DisconnectionComplete disconnected =
                        HciCodec.parseDisconnectionComplete(
                                packet.bytes);
                if (disconnected != null
                        && disconnected.connectionHandle
                        == session.connectionHandle) {
                    normalAttServer.reset();
                    session.connectionHandle = -1;
                    throw new HostException(String.format(
                            Locale.US,
                            "Watch disconnected during %s; "
                                    + "status=0x%02X reason=0x%02X",
                            label,
                            disconnected.status,
                            disconnected.reason));
                }
                if (packet.bytes.length >= 2 && (packet.bytes[0] & 255) != 0x13) {
                    log(String.format(Locale.US, "NORMAL HCI EVENT RX: event=0x%02X subevent=0x%02X bytes=%d; values logged=false.",
                            packet.bytes[0] & 255,
                            packet.bytes[0] == 0x3e && packet.bytes.length > 2 ? packet.bytes[2] & 255 : 0,
                            packet.bytes.length));
                }
                continue;
            }
            HciCodec.L2capPdu l2cap;
            try {
                l2cap =
                        session.aclReassembler.accept(
                                packet.bytes);
            } catch (IllegalArgumentException error) {
                log("NORMAL ACL DROP: "
                        + error.getMessage()
                        + "; bytes logged=false.");
                continue;
            }
            if (l2cap == null) {
                continue;
            }
            if (l2cap.connectionHandle != session.connectionHandle) {
                HalTransportSession.wipe(
                        l2cap.payload);
                continue;
            }
            if (l2cap.destinationCid != destinationCid) {
                try { serviceNormalFixedChannel(l2cap); }
                finally { HalTransportSession.wipe(l2cap.payload); }
                continue;
            }
            if (DiagnosticLogPolicy.verbose()) {
                log(String.format(
                        Locale.US,
                        "NORMAL RX: cid=0x%04X payloadBytes=%d; "
                                + "bytes logged=false.",
                        destinationCid,
                        l2cap.payload.length));
            }
            return l2cap;
        }
        throw new HostException(
                "Timed out awaiting "
                        + label
                        + " on normal CID");
    }

    void sendNormalTimeSync() throws Exception {
        byte[] information = HciCodec.buildTimeSyncInformation(
                normalBtClVersion, normalBtClFeatures);
        try {
            session.sendL2cap(HciCodec.BT_CL_SIGNALING_CID, information,
                    "NORMAL BT_CL TIME_SYNC_INFO unixNanos");
        } finally { HalTransportSession.wipe(information); }
        byte[] correction = HciCodec.buildTimeSyncCorrection(
                normalBtClVersion, normalBtClFeatures, System.nanoTime());
        try {
            session.sendL2cap(HciCodec.BT_CL_SIGNALING_CID, correction,
                    "NORMAL BT_CL TIME_SYNC_CORRECTION timebase=1/1");
        } finally { HalTransportSession.wipe(correction); }
    }

    void serviceNormalFixedChannel(HciCodec.L2capPdu l2cap) throws Exception {
        if (session.watchUnlock.receive(l2cap)) return;
        int cid = l2cap.destinationCid;
        int opcode = l2cap.payload.length == 0 ? -1 : l2cap.payload[0] & 255;
        log(String.format(Locale.US, "NORMAL OTHER CID RX: cid=0x%04X opcode=0x%02X bytes=%d; values logged=false.",
                cid, opcode, l2cap.payload.length));
        if (cid == HciCodec.BT_CL_SIGNALING_CID && opcode == HciCodec.BT_CL_TIME_SYNC_REQUEST) {
            HciCodec.BtClPdu request = HciCodec.parseBtCl(
                    normalBtClVersion, normalBtClFeatures, l2cap.payload);
            if (request.payload.length != 0) {
                log("NORMAL BT_CL TIME_SYNC_REQUEST rejected: nonempty payload.");
                return;
            }
            sendNormalTimeSync();
            log("NORMAL BT_CL TIME_SYNC_REQUEST answered with information and correction.");
        } else if (cid == BluetoothLinkMaintenance.ATT_CID) {
            byte[] response = normalAttServer.accept(session.connectionHandle, l2cap.payload);
            try {
                if (response != null) {
                    session.sendL2cap(cid, response, "NORMAL ATT RESPONSE");
                    log("NORMAL ATT TRANSACTION REPLIED: requestOpcode=" + opcode
                            + " responseOpcode=" + (response[0] & 255));
                }
            } finally { HalTransportSession.wipe(response); }
        } else if (cid == BluetoothLinkMaintenance.LE_SIGNALING_CID) {
            List<WatchLinkPowerPolicy.LeParameters> acceptedUpdates = new ArrayList<>();
            List<byte[]> responses = BluetoothLinkMaintenance.leSignalingReplies(l2cap.payload,
                    session.linkPowerMode().acceptsPeerUpdates() ? acceptedUpdates::add : null);
            try {
                for (byte[] response : responses) session.sendL2cap(cid, response, "NORMAL LE SIGNALING RESPONSE");
            } finally { responses.forEach(response -> HalTransportSession.wipe(response)); }
            for (WatchLinkPowerPolicy.LeParameters requested : acceptedUpdates) {
                int handle = session.connectionHandle;
                if (handle < 0) continue;
                long nowMs = BridgeClock.elapsedRealtime();
                if (session.leLinkScheduler.hasPendingUpdate(nowMs) || session.hasDeferredLeConnUpdate()) {
                    log("LE PARAMETERS: Watch L2CAP update request accepted while an update is already pending; deferring HCI 0x2013.");
                    continue;
                }
                if (session.hciCommandInFlightDepth > 0) {
                    session.deferLeConnUpdate(handle, requested);
                    log("LE PARAMETERS: Watch L2CAP update request accepted while HCI command is in flight; deferring HCI 0x2013.");
                    continue;
                }
                // As central, an accepted L2CAP request is applied with LE Connection Update.
                session.leLinkScheduler.peerAccepted(handle, requested, nowMs);
                byte[] update = WatchLinkPowerPolicy.connectionUpdateCommand(handle, requested);
                try {
                    session.hci.sendHciCommand(update);
                    log("LE PARAMETERS: Watch L2CAP update request accepted (iOS rules): " + requested + ".");
                } catch (Exception failed) {
                    session.leLinkScheduler.onCommandSendFailed(BridgeClock.elapsedRealtime());
                    log("LE PARAMETERS: Watch L2CAP update HCI 0x2013 failed: "
                            + failed.getClass().getSimpleName() + ".");
                } finally {
                    HalTransportSession.wipe(update);
                }
            }
        } else if (cid == HciCodec.BT_CL_SIGNALING_CID && opcode == HciCodec.BT_CL_SERVICE_REMOVED) {
            HciCodec.BtClPdu removed = HciCodec.parseBtCl(HciCodec.BT_CL_CURRENT_VERSION, l2cap.payload);
            int service = HciCodec.parseServiceRemoved(removed);
            byte[] confirmation = HciCodec.buildRemoveConfirmationPdu(HciCodec.BT_CL_CURRENT_VERSION, service, 0);
            try { session.sendL2cap(cid, confirmation, "BT_CL BACKGROUND REMOVE_CONFIRMATION"); }
            finally { HalTransportSession.wipe(confirmation); }
            log("BT_CL BACKGROUND SERVICE REMOVAL ACK: service=" + service);
            if (service == HciCodec.TERMINUS_LINK_SERVICE_ID) {
                log("BT_CL BACKGROUND SERVICE REMOVAL WARNING: Watch withdrew com.apple.terminusLink (service=2); Watch may have torn down pairing/setup graduation.");
            }
        } else if (cid == BluetoothSmpCodec.FIXED_CID && opcode == BluetoothSmpCodec.PAIRING_FAILED) {
            session.failOnPostSmpPdu(l2cap.payload, "normal-link fixed channel");
        }
    }

    void sendNormalFrames(
            int remoteCid,
            List<byte[]> frames,
            String label)
            throws Exception {
        if (frames == null) {
            return;
        }
        try {
            if(session.operationalPairingId!=null && session.idsSession.operationalSnapshotPublished) {
                discardStaleNormalFrames();
                if(pendingNormalFrames.size()+frames.size()>256)throw new HostException("Normal output queue exceeded capacity");
                long generation=controllerConnectionGeneration.get();
                for(int index=0;index<frames.size();index++)
                    pendingNormalFrames.addLast(new PendingNormalFrame(session.connectionHandle,generation,session.idsSession.activeIdsBridge,remoteCid,
                            frames.get(index).clone(),label+" "+(index+1)+"/"+frames.size(),index>0));
                return;
            }
            for (int index = 0;
                    index < frames.size();
                    index++) {
                if (index > 0 && normalFramePaceMs > 0L) {
                    try {
                        Thread.sleep(normalFramePaceMs);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                session.sendL2cap(
                        remoteCid,
                        frames.get(index),
                        label
                                + " "
                                + (index + 1)
                                + "/"
                                + frames.size());
            }
        } finally {
            for (byte[] frame : frames) {
                HalTransportSession.wipe(
                        frame);
            }
        }
    }

    /** Yield bulk output to the receive loop; complete HCI fragment trains remain atomic. */
    void flushNormalFrameBatch() throws Exception {
        for(int sent=0;sent<4 && !pendingNormalFrames.isEmpty();sent++) {
            discardStaleNormalFrames();
            if(pendingNormalFrames.isEmpty())return;
            var frame=pendingNormalFrames.peekFirst();
            if(frame.paced() && normalFramePaceMs > 0L)Thread.sleep(normalFramePaceMs);
            discardStaleNormalFrames();
            if(pendingNormalFrames.isEmpty())return;
            session.sendL2cap(frame.cid(),frame.bytes(),frame.label());
            HalTransportSession.wipe(pendingNormalFrames.removeFirst().bytes());
        }
    }

    private void discardStaleNormalFrames() {
        if(!pendingNormalFrames.isEmpty() && (pendingNormalFrames.peekFirst().handle()!=session.connectionHandle
                || pendingNormalFrames.peekFirst().generation()!=controllerConnectionGeneration.get()
                || pendingNormalFrames.peekFirst().owner()!=session.idsSession.activeIdsBridge)) {
            clearNormalFrames();
        }
    }

    void clearNormalFrames() {
        while(!pendingNormalFrames.isEmpty())HalTransportSession.wipe(pendingNormalFrames.removeFirst().bytes());
    }

    void requireModernRegistrationTime(
            String label)
            throws HostException {
        if (BridgeClock.elapsedRealtime()
                >= modernRegistrationDeadlineMs) {
            throw new HostException(
                    "Modern registration deadline elapsed before "
                            + label);
        }
    }

    /**
     * Separates "no advertising reports reach the host" from "the Watch is not
     * advertising setup data" when a scan finds no target; logs counts only.
     * Contributed by Muggles001.
     */
    static final class ScanDiagnostics {
        private static final long INTERVAL_MS = 10_000;
        private final java.util.TreeMap<Integer, Integer> leSubevents = new java.util.TreeMap<>();
        private long nextLog;
        private int events;
        private int legacyReports;
        private int setupPayloads;
        private int setupUnavailableRssi;
        private int bestSetupRssi = Integer.MIN_VALUE;
        private final java.util.TreeMap<Integer, Integer> fe25Subtypes = new java.util.TreeMap<>();
        private final java.util.TreeMap<Integer, Integer> appleTypes = new java.util.TreeMap<>();
        private final java.util.LinkedHashMap<String, Integer> fe25Samples = new java.util.LinkedHashMap<>();

        ScanDiagnostics(long now) {
            nextLog = now + INTERVAL_MS;
        }

        void observe(byte[] event, List<HciCodec.AdvertisingReport> reports) {
            events++;
            if (event.length > 2 && (event[0] & 0xff) == 0x3E) {
                leSubevents.merge(event[2] & 0xff, 1, Integer::sum);
            }
            legacyReports += reports.size();
            for (HciCodec.AdvertisingReport report : reports) {
                inspectAppleFields(report);
                if (report.setup == null) continue;
                setupPayloads++;
                if (HciCodec.isValidRssi(report.rssi)) {
                    bestSetupRssi = Math.max(bestSetupRssi, report.rssi);
                } else {
                    setupUnavailableRssi++;
                }
            }
        }

        // Walks AD structures directly so FE25 subtypes and Apple manufacturer
        // types the setup parser rejects are still counted.
        private void inspectAppleFields(HciCodec.AdvertisingReport report) {
            byte[] data = report.data;
            if (data == null) return;
            int offset = 0;
            while (offset < data.length) {
                int length = data[offset] & 0xff;
                if (length == 0 || offset + 1 + length > data.length) return;
                int type = data[offset + 1] & 0xff;
                int value = offset + 2;
                int end = offset + 1 + length;
                if (type == 0x16 && end - value >= 3
                        && (data[value] & 0xff) == 0x25 && (data[value + 1] & 0xff) == 0xFE) {
                    fe25Subtypes.merge(data[value + 2] & 0x7F, 1, Integer::sum);
                    String field = HciCodec.toHex(java.util.Arrays.copyOfRange(data, offset, end));
                    Integer prev = fe25Samples.get(field);
                    if (prev == null && fe25Samples.size() < 4) {
                        fe25Samples.put(field, report.rssi);
                    } else if (prev != null && !HciCodec.isValidRssi(prev) && HciCodec.isValidRssi(report.rssi)) {
                        fe25Samples.put(field, report.rssi);
                    }
                } else if (type == 0xFF && end - value >= 3
                        && (data[value] & 0xff) == 0x4C && data[value + 1] == 0) {
                    appleTypes.merge(data[value + 2] & 0xff, 1, Integer::sum);
                }
                offset = end;
            }
        }

        void maybeLog(long now) {
            if (now < nextLog) return;
            nextLog = now + INTERVAL_MS;
            write("SCAN SUMMARY");
        }

        void write(String label) {
            String bestRssiSummary = "";
            if (setupPayloads > 0) {
                bestRssiSummary = " bestSetupRssi="
                        + (bestSetupRssi != Integer.MIN_VALUE ? Integer.toString(bestSetupRssi) : "unavailable");
                if (setupUnavailableRssi > 0) {
                    bestRssiSummary += " unavailableSetupRssi=" + setupUnavailableRssi;
                }
            }
            ProtocolHost.log(label + ": events=" + events + " leSubevents=" + leSubevents
                    + " legacyReports=" + legacyReports + " fe25SetupPayloads=" + setupPayloads
                    + bestRssiSummary
                    + " fe25Subtypes=" + fe25Subtypes + " appleMfgTypes=" + appleTypes
                    + "; addresses logged=false.");
            if (label.endsWith("FINAL")) {
                for (java.util.Map.Entry<String, Integer> sample : fe25Samples.entrySet()) {
                    ProtocolHost.log("SCAN FE25 SAMPLE: field=" + sample.getKey() + " rssi=" + sample.getValue());
                }
            }
        }
    }

    private static final long EXTENDED_SCAN_PROBE_MS = 15_000;

    /**
     * Diagnostic only, run after the legacy scan has already failed: Watch
     * setup advertisements sent as Bluetooth 5 extended PDUs never reach a
     * legacy scan. Extended scan commands make later legacy scan/connect
     * commands invalid until reset, so the session must end after this probe.
     */
    private void probeExtendedScan() throws HalTransportSession.StopRequested {
        if (session.stopRequested.get() || session.localIdentity == null) {
            return;
        }
        byte[] address = null;
        try {
            // Controllers reject extended scan commands (status 0x0C) once
            // legacy scanning has been used, until the next HCI Reset.
            session.sendCommandComplete(HciCodec.OPCODE_RESET, new byte[0]);
            session.scanEnabled = false;
            session.sendCommandComplete(HciCodec.OPCODE_SET_EVENT_MASK, HciCodec.classicEventMask());
            // LE event mask bits 0, 1 and 12: connection complete, advertising
            // report and extended advertising report.
            session.sendCommandComplete(HciCodec.OPCODE_LE_SET_EVENT_MASK,
                    new byte[]{0x03, 0x10, 0, 0, 0, 0, 0, 0});
            address = session.localIdentity.address();
            session.sendCommandComplete(HciCodec.OPCODE_LE_SET_RANDOM_ADDRESS,
                    HciCodec.buildLeSetRandomAddressParameters(address));
            session.sendCommandComplete(
                    HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_PARAMETERS,
                    HciCodec.extendedActiveScanParameters(session.localIdentity.addressType()));
            session.sendCommandComplete(
                    HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_ENABLE,
                    HciCodec.extendedScanEnableParameters(true));
        } catch (HalTransportSession.StopRequested stopped) {
            throw stopped;
        } catch (Exception unsupported) {
            log("EXTENDED SCAN PROBE: could not start: " + unsupported.getMessage());
            return;
        } finally {
            HalTransportSession.wipe(address);
        }
        log("EXTENDED SCAN PROBE: active on LE 1M for " + EXTENDED_SCAN_PROBE_MS + " ms.");
        ScanDiagnostics diagnostics = new ScanDiagnostics(BridgeClock.elapsedRealtime());
        int nonLegacy = 0;
        long deadline = BridgeClock.elapsedRealtime() + EXTENDED_SCAN_PROBE_MS;
        try {
            while (BridgeClock.elapsedRealtime() < deadline) {
                session.checkStop();
                diagnostics.maybeLog(BridgeClock.elapsedRealtime());
                HalTransportSession.Packet packet;
                try { packet = session.nextPacket(Math.min(deadline, BridgeClock.elapsedRealtime() + 250)); }
                catch (TimeoutException elapsed) { continue; }
                if (packet.kind != HalTransportSession.PacketKind.EVENT) continue;
                List<HciCodec.AdvertisingReport> reports = parseExtendedAdvertisingReports(packet.bytes);
                for (HciCodec.AdvertisingReport report : reports) {
                    if ((report.eventType & 0x10) == 0) nonLegacy++;
                }
                diagnostics.observe(packet.bytes, reports);
            }
        } catch (HalTransportSession.StopRequested stopped) {
            throw stopped;
        } catch (Exception interrupted) {
            log("EXTENDED SCAN PROBE: stopped early: " + interrupted.getMessage());
        } finally {
            log("EXTENDED SCAN PROBE: nonLegacyReports=" + nonLegacy + ".");
            diagnostics.write("EXTENDED SCAN SUMMARY FINAL");
            try {
                if (!session.stopRequested.get()) {
                    session.sendCommandComplete(
                            HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_ENABLE,
                            HciCodec.extendedScanEnableParameters(false));
                }
            } catch (Exception ignored) {
                log("EXTENDED SCAN PROBE: disable was not confirmed; HAL close follows.");
            }
        }
    }

    // LE Extended Advertising Report (subevent 0x0D); delegated to HciCodec.
    static List<HciCodec.AdvertisingReport> parseExtendedAdvertisingReports(byte[] event) {
        return HciCodec.parseExtendedAdvertisingReports(event);
    }

    HciCodec.AdvertisingReport awaitTarget() throws Exception {
        long deadline = BridgeClock.elapsedRealtime() + SCAN_TIMEOUT_MS;
        StrategyPolicy policy = effectiveStrategyPolicy();
        CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                WatchDiscoveryEngines.forPolicy(policy);
        java.util.Map<String, AnnouncedWatch> announced = new java.util.HashMap<>();
        int incomplete = 0;
        ScanDiagnostics diagnostics = new ScanDiagnostics(BridgeClock.elapsedRealtime());
        try {
            while (BridgeClock.elapsedRealtime() < deadline) {
                long now = BridgeClock.elapsedRealtime();
                diagnostics.maybeLog(now);
                if (COMPANION_DISCOVERY.get()) {
                    WatchAdvertisedProfile<HciCodec.AdvertisingReport> selected =
                            engine.select(COMPANION_WATCH_SELECTIONS.poll(), now);
                    if (selected != null) {
                        session.activeSelectedStrategy = selected.strategyId;
                        return selected.payload;
                    }
                }
                for (WatchAdvertisedProfile<HciCodec.AdvertisingReport> ready : engine.pollReady(now)) {
                    HciCodec.AdvertisingReport accepted =
                            handleDiscoveredProfile(ready, engine, announced, false);
                    if (accepted != null) {
                        return accepted;
                    }
                }
                HalTransportSession.Packet packet;
                try {
                    packet = session.nextPacket(Math.min(deadline, BridgeClock.elapsedRealtime() + 250));
                } catch (TimeoutException elapsed) {
                    continue;
                }
                if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                    continue;
                }
                List<HciCodec.AdvertisingReport> reports = HciCodec.parseAdvertisingReports(packet.bytes);
                diagnostics.observe(packet.bytes, reports);
                for (HciCodec.AdvertisingReport report : reports) {
                    if (report.address != null && rejectedSetupCandidates.contains(HciCodec.toHex(report.address))) {
                        continue;
                    }
                    WatchAdvertisedProfile<HciCodec.AdvertisingReport> matched =
                            engine.accept(report, BridgeClock.elapsedRealtime());
                    if (matched != null) {
                        HciCodec.AdvertisingReport accepted =
                                handleDiscoveredProfile(matched, engine, announced, report.isScanResponse());
                        if (accepted != null) {
                            return accepted;
                        }
                        continue;
                    }
                    if (report.setup != null && incomplete++ < 4) {
                        StringBuilder skip = new StringBuilder();
                        skip.append("WATCH SETUP SKIP: incomplete or non-target advertisement; setupBytes=")
                                .append(report.setup.watchSetupData.length)
                                .append(" eventType=").append(report.eventType)
                                .append(" rssi=").append(report.rssi);
                        if (report.setup.decodedIdentifier != null) {
                            skip.append(" strategy=").append(report.setup.decodedIdentifier.pairingStrategy);
                        }
                        if (report.setup.decodedMetadata != null) {
                            skip.append(" pv=").append(report.setup.decodedMetadata.pairingVersion)
                                    .append(" pad=").append(report.setup.decodedMetadata.trailingFlags());
                        }
                        skip.append("; identifiers logged=false.");
                        log(skip.toString());
                    }
                }
            }
        } finally {
            engine.reset();
        }
        diagnostics.write("SCAN SUMMARY FINAL");
        if (!session.leExtendedMode) {
            probeExtendedScan();
        }
        throw new HostException("Complete target Watch setup advertisement not found in "
                + SCAN_TIMEOUT_MS + " ms; return the Watch to new-pair animation");
    }

    private HciCodec.AdvertisingReport handleDiscoveredProfile(
            WatchAdvertisedProfile<HciCodec.AdvertisingReport> profile,
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine,
            java.util.Map<String, AnnouncedWatch> announced,
            boolean scanResponse) {
        HciCodec.AdvertisingReport target = profile.payload;
        if (profile.strategyId == PairingStrategyId.NETWORK_RELAY_S4) {
            if (session.pairingIke.opticalPairing != null) {
                if (!session.pairingIke.opticalPairing.matches(
                        target.setup.decodedIdentifier, target.setup.decodedMetadata)) {
                    profile.close();
                    return null;
                }
                session.activeSelectedStrategy = PairingStrategyId.NETWORK_RELAY_S4;
                log("OPTICAL TARGET MATCHED: fresh setup advertisement; name/key/address logged=false.");
                return target;
            }
            if (session.pairingIke.legacyOpticalPairing != null) {
                profile.close();
                return null;
            }
            if (COMPANION_DISCOVERY.get()) {
                if (!announceDiscoveredWatch(
                        profile, engine, announced, BridgeClock.elapsedRealtime(), ProtocolHost::log)) {
                    profile.close();
                }
                return null;
            }
            session.activeSelectedStrategy = PairingStrategyId.NETWORK_RELAY_S4;
            log("WATCH SETUP TARGET MATCHED: complete 12-byte setup data; scanResponse="
                    + scanResponse + " rssi=" + target.rssi + "; identifiers logged=false.");
            return target;
        }

        // Experimental legacy Strategies 1–3
        if (session.pairingIke.legacyOpticalPairing != null) {
            if (target.legacySetup == null
                    || !target.legacySetup.matchesOpticalCode(session.pairingIke.legacyOpticalPairing)) {
                profile.close();
                return null;
            }
            session.activeSelectedStrategy = profile.strategyId;
            log("[EXPERIMENTAL LEGACY] OPTICAL TARGET MATCHED: strategy="
                    + profile.strategyId.wireId() + " inferred=" + profile.strategyInferred
                    + "; name/key/address logged=false.");
            return target;
        }
        if (session.pairingIke.opticalPairing != null) {
            profile.close();
            return null;
        }
        if (COMPANION_DISCOVERY.get()) {
            if (!announceDiscoveredWatch(
                    profile, engine, announced, BridgeClock.elapsedRealtime(), ProtocolHost::log)) {
                profile.close();
            }
            return null;
        }
        session.activeSelectedStrategy = profile.strategyId;
        log("[EXPERIMENTAL LEGACY] WATCH TARGET MATCHED: strategy="
                + profile.strategyId.wireId()
                + " inferred=" + profile.strategyInferred
                + " hasUuid9AA4730F=" + (target.legacySetup != null && target.legacySetup.hasExtensiblePairServiceUuid)
                + " rssi=" + target.rssi + "; identifiers logged=false.");
        return target;
    }

    record AnnouncedWatch(long timestampMs, PairingStrategyId strategyId) {}

    static boolean announceDiscoveredWatch(
            WatchAdvertisedProfile<HciCodec.AdvertisingReport> profile,
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine,
            java.util.Map<String, AnnouncedWatch> announced,
            long now,
            java.util.function.Consumer<String> logSink) {
        String token = engine.observeSelection(profile, now);
        WatchAdvertisedProfile<HciCodec.AdvertisingReport> effective = engine.select(token, now);
        if (effective != profile) {
            return false;
        }
        AnnouncedWatch prev = announced.get(token);
        if (prev == null
                || prev.strategyId() != profile.strategyId
                || now < prev.timestampMs()
                || now - prev.timestampMs() >= 1_000L) {
            announced.put(token, new AnnouncedWatch(now, profile.strategyId));
            DiscoveredWatch observation = profile.toPublicObservation(token);
            logSink.accept(DiscoveryEventCodec.encodeV2(observation));
            if (profile.strategyId == PairingStrategyId.NETWORK_RELAY_S4) {
                logSink.accept(DiscoveryEventCodec.encodeV1(observation));
            }
        }
        return true;
    }

    /**
     * Records a peer that is reachable over BT_CL but is not the Watch, then
     * drops the link so the scan can move to the next Apple device.
     */
    void rejectSetupCandidate(
            HciCodec.AdvertisingReport candidate,
            String reason)
            throws Exception {
        if (candidate != null && candidate.address != null) {
            rejectedSetupCandidates.add(
                    HciCodec.toHex(candidate.address));
        }
        log("SETUP CANDIDATE REJECTED: "
                + reason
                + "; rssi="
                + (candidate != null ? candidate.rssi : 0)
                + "; probing the next Apple device.");
        session.createPending = false;
        if (session.connectionHandle != -1) {
            try {
                session.sendCommandStatus(
                        HciCodec.OPCODE_DISCONNECT,
                        HciCodec.buildDisconnectParameters(session.connectionHandle));
                long disconnectDeadline =
                        BridgeClock.elapsedRealtime() + 1_500;
                while (BridgeClock.elapsedRealtime() < disconnectDeadline) {
                    HalTransportSession.Packet packet = session.nextPacket(disconnectDeadline);
                    if (packet.kind == HalTransportSession.PacketKind.EVENT) {
                        HciCodec.DisconnectionComplete done =
                                HciCodec.parseDisconnectionComplete(
                                        packet.bytes);
                        if (done != null
                                && done.connectionHandle == session.connectionHandle) {
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
                // A lost Disconnection Complete must not abort the probe.
            }
            session.connectionHandle = -1;
        }
        session.aclReassembler.reset();
        session.peerConnectionAddress = null;
    }

    private static final long DEFAULT_PAIRED_SCAN_TIMEOUT_MS = 30_000L;

    HciCodec.AdvertisingReport awaitPairedTarget() throws Exception {
        return awaitPairedTarget(DEFAULT_PAIRED_SCAN_TIMEOUT_MS);
    }

    HciCodec.AdvertisingReport awaitPairedTarget(long timeoutMs) throws Exception {
        byte[] peerIrk = null;
        byte[] peerIdentityAddr = null;
        if (session.activePairingSessionRecord != null && session.activePairingSessionRecord.bluetoothBond() != null) {
            try {
                peerIrk = BluetoothBondSecretRecord.extractPeerIdentityResolvingKey(session.activePairingSessionRecord.bluetoothBond());
                peerIdentityAddr = BluetoothBondSecretRecord.extractPeerIdentityAddress(session.activePairingSessionRecord.bluetoothBond());
            } catch (Exception ignored) {
            }
        }

        long deadline = BridgeClock.elapsedRealtime() + timeoutMs;
        try {
            while (BridgeClock.elapsedRealtime() < deadline) {
                HalTransportSession.Packet packet = session.nextPacket(deadline);
                if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                    continue;
                }
                HciCodec.LeConnectionComplete incoming =
                        HciCodec.parseLeConnectionComplete(packet.bytes);
                if (incoming != null && incoming.status == 0) {
                    session.connectionHandle = incoming.connectionHandle;
                    session.peerConnectionAddressType = incoming.peerAddressType;
                    session.peerConnectionAddress = incoming.peerAddress.clone();
                    log(String.format(
                            Locale.US,
                            "[WatchHal] PAIRED INCOMING LE ACL CONNECTED: handle=0x%04X",
                            session.connectionHandle));
                    return null;
                }
                for (HciCodec.AdvertisingReport report
                        : HciCodec.parseAdvertisingReports(packet.bytes)) {
                    if (!report.isConnectable()) {
                        continue;
                    }
                    if (session.peerConnectionAddress != null
                            && Arrays.equals(report.address, session.peerConnectionAddress)) {
                        log("[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by peer address.");
                        return report;
                    }
                    if (peerIdentityAddr != null
                            && Arrays.equals(report.address, peerIdentityAddr)) {
                        log("[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by peer identity address.");
                        return report;
                    }
                    if (peerIrk != null) {
                        if (BleSecureConnectionsCrypto.matchesRpa(report.address, peerIrk)) {
                            log("[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by IRK-resolved RPA (rssi=" + report.rssi + ").");
                            return report;
                        }
                    } else if (hasAppleManufacturerData(report.data)
                            && HciCodec.isValidRssi(report.rssi)
                            && report.rssi >= -50) {
                        log("[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by Apple 0x004C connectable beacon (rssi=" + report.rssi + ").");
                        return report;
                    }
                    if (report.setup != null && report.isExpectedTarget()) {
                        log("[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by setup target.");
                        return report;
                    }
                    if (session.activePairingSessionRecord != null
                            && session.activePairingSessionRecord.isLegacyStrategy()
                            && report.legacySetup != null
                            && report.legacySetup.effectiveStrategy()
                                    == session.activePairingSessionRecord.pairingStrategy().wireId()
                            && HciCodec.isValidRssi(report.rssi)
                            && report.rssi >= -70) {
                        log(String.format(
                                Locale.US,
                                "[WatchHal] PAIRED WATCH ADVERTISEMENT MATCHED by legacy S%d setup beacon (rssi=%d).",
                                report.legacySetup.effectiveStrategy(),
                                report.rssi));
                        return report;
                    }
                }
            }
            throw new HostException(
                    "Paired Watch advertisement not found in " + timeoutMs + " ms");
        } finally {
            HalTransportSession.wipe(peerIrk);
            HalTransportSession.wipe(peerIdentityAddr);
        }
    }

    static boolean hasAppleManufacturerData(byte[] data) {
        if (data == null || data.length < 4) {
            return false;
        }
        int offset = 0;
        while (offset < data.length) {
            int len = data[offset] & 0xff;
            if (len == 0 || offset + 1 + len > data.length) {
                break;
            }
            int type = data[offset + 1] & 0xff;
            if (type == 0xff && len >= 3) {
                int companyId = ((data[offset + 3] & 0xff) << 8) | (data[offset + 2] & 0xff);
                if (companyId == 0x004c) {
                    return true;
                }
            }
            offset += 1 + len;
        }
        return false;
    }

    static boolean isNearbyWatchBeacon(byte[] data) {
        if (data == null || data.length < 5) {
            return false;
        }
        int offset = 0;
        while (offset < data.length) {
            int len = data[offset] & 0xff;
            if (len == 0 || offset + 1 + len > data.length) {
                break;
            }
            int type = data[offset + 1] & 0xff;
            if (type == 0xff && len >= 4) {
                int companyId = ((data[offset + 3] & 0xff) << 8) | (data[offset + 2] & 0xff);
                if (companyId == 0x004c) {
                    int appleType = data[offset + 4] & 0xff;
                    if (appleType == 0x10 || appleType == 0x0B || appleType == 0x01) {
                        return true;
                    }
                }
            }
            offset += 1 + len;
        }
        return false;
    }

    HciCodec.LeConnectionComplete awaitConnectionComplete(
            byte[] expectedAddress,
            int expectedAddressType) throws Exception {
        return awaitConnectionComplete(expectedAddress, expectedAddressType, CONNECT_TIMEOUT_MS);
    }

    HciCodec.LeConnectionComplete awaitConnectionComplete(
            byte[] expectedAddress,
            int expectedAddressType,
            long timeoutMs) throws Exception {
        long deadline = BridgeClock.elapsedRealtime() + timeoutMs;
        while (BridgeClock.elapsedRealtime() < deadline) {
            HalTransportSession.Packet packet = session.nextPacket(deadline);
            if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                continue;
            }
            HciCodec.LeConnectionComplete complete =
                    HciCodec.parseLeConnectionComplete(packet.bytes);
            if (complete == null) {
                continue;
            }
            session.createPending = false;
            if (complete.status != 0) {
                throw new HostException(String.format(
                        Locale.US,
                        "LE Connection Complete status=0x%02X",
                        complete.status));
            }
            session.connectionHandle = complete.connectionHandle;
            if (expectedAddress != null && expectedAddress.length == 6) {
                if (!Arrays.equals(complete.peerAddress, expectedAddress)) {
                    continue;
                }
            }
            return complete;
        }
        throw new HostException("LE direct connection timed out");
    }

    HciCodec.LeConnectionComplete awaitConnectionComplete(
            HciCodec.AdvertisingReport target) throws Exception {
        long deadline = BridgeClock.elapsedRealtime() + CONNECT_TIMEOUT_MS;
        while (BridgeClock.elapsedRealtime() < deadline) {
            HalTransportSession.Packet packet = session.nextPacket(deadline);
            if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                continue;
            }
            HciCodec.LeConnectionComplete complete =
                    HciCodec.parseLeConnectionComplete(packet.bytes);
            if (complete == null) {
                continue;
            }
            session.createPending = false;
            if (complete.status != 0) {
                throw new HostException(String.format(
                        Locale.US,
                        "LE Connection Complete status=0x%02X",
                        complete.status));
            }
            // Record every successful live handle before validating its
            // peer, so even a surprising connection is disconnected.
            session.connectionHandle = complete.connectionHandle;
            if (complete.peerAddressType != target.addressType
                    || !Arrays.equals(complete.peerAddress, target.address)) {
                throw new HostException(
                        "LE Connection Complete peer does not match selected target");
            }
            return complete;
        }
        throw new HostException("LE connection timed out");
    }

    static String formatRemotePreludeFlags(int negotiatedRemoteFlags) {
        int remoteFlags = negotiatedRemoteFlags & 0xFFFF;
        int unknownFlags = (remoteFlags & ~NrLinkBluetoothPrelude.KNOWN_REMOTE_FLAGS) & 0xFFFF;
        if (unknownFlags != 0) {
            return String.format(
                    Locale.US,
                    "remoteFlags=0x%04X unknownFlags=0x%04X",
                    remoteFlags,
                    unknownFlags);
        }
        return String.format(Locale.US, "remoteFlags=0x%04X", remoteFlags);
    }
}
