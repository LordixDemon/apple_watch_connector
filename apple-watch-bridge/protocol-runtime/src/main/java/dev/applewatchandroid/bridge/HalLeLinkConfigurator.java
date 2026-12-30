package dev.applewatchandroid.bridge;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/**
 * Controller LE capability setup, connection data-length/PHY negotiation, and
 * HCI/ACL diagnostic logging for {@link HalTransportSession}.
 */
final class HalLeLinkConfigurator {
    static final String LE_LINK_NEGOTIATION_FILE = "le-link-negotiation";
    static final String LE_LINK_NEGOTIATION_PROPERTY = "watch.le.link.negotiation";
    private static final int MAX_FLAG_FILE_BYTES = 64;

    enum LeEventWait {
        REMOTE_FEATURES,
        PHY_UPDATE,
        DATA_LENGTH_CHANGE
    }

    private record AsyncCommandAck(int status, boolean commandStatusEvent) { }

    private final HalTransportSession session;
    private boolean leLinkNegotiationFallback;

    HalLeLinkConfigurator(HalTransportSession session) {
        this.session = session;
    }

    static boolean isLeLinkNegotiationPropertyEnabled() {
        return isLeLinkNegotiationConfiguredEnabled(ProtocolPaths.files());
    }

    static boolean isLeLinkNegotiationConfiguredEnabled(Path filesDirectory) {
        String prop = System.getProperty(LE_LINK_NEGOTIATION_PROPERTY);
        if (prop != null && !prop.trim().isEmpty()) {
            String value = prop.trim().toLowerCase(Locale.ROOT);
            return !("false".equals(value) || "off".equals(value) || "disabled".equals(value));
        }
        if (filesDirectory != null) {
            try {
                Path file = filesDirectory.resolve(LE_LINK_NEGOTIATION_FILE);
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] buf = new byte[MAX_FLAG_FILE_BYTES + 1];
                    try {
                        int total = 0;
                        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                            int read;
                            while (total < buf.length
                                    && (read = in.read(buf, total, buf.length - total)) != -1) {
                                total += read;
                            }
                        }
                        if (total <= MAX_FLAG_FILE_BYTES) {
                            String value = new String(buf, 0, total, StandardCharsets.US_ASCII)
                                    .trim()
                                    .toLowerCase(Locale.ROOT);
                            if ("false".equals(value) || "off".equals(value) || "disabled".equals(value)) {
                                return false;
                            }
                        }
                    } finally {
                        HalTransportSession.wipe(buf);
                    }
                }
            } catch (Exception ignored) {
                // Fall through to default enabled.
            }
        }
        return true;
    }

    boolean isLeLinkNegotiationEnabled() {
        return isLeLinkNegotiationPropertyEnabled() && !leLinkNegotiationFallback;
    }

    boolean isFallbackArmed() {
        return leLinkNegotiationFallback;
    }

    private void armFallbackOn0x3E(int handle, String context) {
        leLinkNegotiationFallback = true;
        log("LE LINK NEGOTIATION FALLBACK ARMED: " + context
                + " failed with 0x3E; disabling LE 2M PHY and Data Length tuning on retry.");
    }

    void resetControllerLeDefaultsAfterFallback() {
        if (session.hci.sharesController()) {
            return;
        }
        try {
            if (session.localLeDataLengthSupported) {
                sendOptionalCommandComplete(
                        HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH,
                        HciCodec.buildLeWriteSuggestedDefaultDataLengthParameters(
                                HciCodec.LE_MIN_DATA_OCTETS, HciCodec.LE_MIN_DATA_TIME_US),
                        -1);
            }
            if (session.localLe2mPhySupported) {
                sendOptionalCommandComplete(
                        HciCodec.OPCODE_LE_SET_DEFAULT_PHY,
                        HciCodec.buildLeSetDefaultPhyParameters(
                                0, HciCodec.LE_PHY_1M_BIT, HciCodec.LE_PHY_1M_BIT),
                        -1);
            }
        } catch (Exception resetError) {
            log("LE LINK NEGOTIATION FALLBACK: failed to reset controller LE defaults ("
                    + safeMessage(resetError) + "); continuing.");
        }
    }

    void disconnectBeforeFreshPairing() throws Exception {
        if (session.connectionHandle < 0) return;
        int oldHandle = session.connectionHandle;
        session.sendCommandStatus(HciCodec.OPCODE_DISCONNECT, HciCodec.buildDisconnectParameters(oldHandle));
        long deadline = BridgeClock.elapsedRealtime() + 3_000;
        while (BridgeClock.elapsedRealtime() < deadline) {
            HalTransportSession.Packet packet = session.nextPacket(deadline);
            if (packet.kind != HalTransportSession.PacketKind.EVENT) continue;
            HciCodec.DisconnectionComplete disconnected = HciCodec.parseDisconnectionComplete(packet.bytes);
            if (disconnected != null && disconnected.connectionHandle == oldHandle) {
                if (disconnected.status != 0) throw new HostException("Controller did not close the previous Watch connection");
                session.connectionHandle = -1;
                resetObservedLeLinkState();
                session.aclReassembler.reset();
                session.normalLink.fixedChannelRouter.reset();
                session.normalLink.normalAttServer.reset();
                session.clearDeferredSmpPdus();
                session.clearDeferredWhileCommandInFlight();
                session.clearDeferredLeConnUpdate();
                session.finalPairingAckAtMs = -1;
                session.smpRequestSubmittedAtMs = -1;
                session.pairingSmpReceived = 0;
                log("PAIRED TO FRESH: previous HCI connection is closed; new connection may start.");
                return;
            }
        }
        throw new HostException("Previous Watch connection did not close before fresh pairing");
    }

    void configureLocalLeCapabilities() throws Exception {
        session.localLeDataLengthSupported = false;
        session.localLe2mPhySupported = false;
        session.preferredLeTxOctets = HciCodec.LE_MAX_DATA_OCTETS;
        session.preferredLeTxTimeUs = HciCodec.LE_MAX_UNCODED_DATA_TIME_US;

        if (!session.hci.sharesController()) {
            HciCodec.CommandComplete hostSupportComplete = sendOptionalCommandComplete(
                    HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                    HciCodec.buildWriteLeHostSupportParameters(),
                    -1);
            log(String.format(
                    Locale.US,
                    "HCI WRITE LE HOST SUPPORT: status=%s.",
                    hostSupportComplete == null ? "timeout"
                            : String.format(Locale.US, "0x%02X", hostSupportComplete.status)));
        }

        HciCodec.CommandComplete featuresComplete = sendOptionalCommandComplete(
                HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES, new byte[0], -1);
        if (featuresComplete != null && featuresComplete.status == 0) {
            try {
                HciCodec.LeLocalFeatures features =
                        HciCodec.parseLeLocalSupportedFeatures(featuresComplete);
                session.localLeDataLengthSupported = features.dataLengthExtension;
                session.localLe2mPhySupported = features.phy2m;
                log("HCI LE LOCAL FEATURES: edl=" + session.localLeDataLengthSupported
                        + " phy2m=" + session.localLe2mPhySupported + ".");
            } catch (IllegalArgumentException malformed) {
                log("HCI LE LOCAL FEATURES: malformed response ("
                        + safeMessage(malformed) + "); using conservative defaults.");
            }
        } else {
            log(String.format(
                    Locale.US,
                    "HCI LE LOCAL FEATURES: unavailable (status=%s); using conservative defaults.",
                    featuresComplete == null ? "timeout"
                            : String.format(Locale.US, "0x%02X", featuresComplete.status)));
        }

        try {
            session.sendCommandComplete(
                    HciCodec.OPCODE_LE_SET_EVENT_MASK,
                    HciCodec.leEventMask(session.localLeDataLengthSupported, session.localLe2mPhySupported));
        } catch (HostException rejectedMask) {
            log("HCI LE SET EVENT MASK: extended mask rejected ("
                    + safeMessage(rejectedMask) + "); falling back to base mask.");
            session.localLeDataLengthSupported = false;
            session.localLe2mPhySupported = false;
            session.sendCommandComplete(
                    HciCodec.OPCODE_LE_SET_EVENT_MASK,
                    HciCodec.leEventMask());
        }

        if (!isLeLinkNegotiationEnabled()) {
            log("LE CAPABILITIES: LE 2M PHY and Data Length defaults skipped (negotiation disabled).");
            return;
        }

        if (session.localLeDataLengthSupported) {
            HciCodec.CommandComplete maxLengthComplete = sendOptionalCommandComplete(
                    HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH, new byte[0], -1);
            if (maxLengthComplete != null && maxLengthComplete.status == 0) {
                try {
                    HciCodec.LeMaximumDataLength maxLength =
                            HciCodec.parseLeMaximumDataLength(maxLengthComplete);
                    session.preferredLeTxOctets = maxLength.suggestedTxOctets();
                    session.preferredLeTxTimeUs = maxLength.suggestedTxTimeUs();
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (!session.hci.sharesController()) {
                HciCodec.CommandComplete suggestedComplete = sendOptionalCommandComplete(
                        HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH,
                        HciCodec.buildLeWriteSuggestedDefaultDataLengthParameters(
                                session.preferredLeTxOctets, session.preferredLeTxTimeUs),
                        -1);
                log(String.format(
                        Locale.US,
                        "HCI LE SUGGESTED DEFAULT DATA LENGTH: tx=%dB/%dus status=%s.",
                        session.preferredLeTxOctets,
                        session.preferredLeTxTimeUs,
                        suggestedComplete == null ? "timeout"
                                : String.format(Locale.US, "0x%02X", suggestedComplete.status)));
            }
        }

        if (session.localLe2mPhySupported && !session.hci.sharesController()) {
            HciCodec.CommandComplete defaultPhyComplete = sendOptionalCommandComplete(
                    HciCodec.OPCODE_LE_SET_DEFAULT_PHY,
                    HciCodec.buildLeSetDefaultPhyParameters(
                            0,
                            HciCodec.LE_PHY_1M_BIT | HciCodec.LE_PHY_2M_BIT,
                            HciCodec.LE_PHY_1M_BIT | HciCodec.LE_PHY_2M_BIT),
                    -1);
            log(String.format(
                    Locale.US,
                    "HCI LE SET DEFAULT PHY: preferred=1M|2M status=%s.",
                    defaultPhyComplete == null ? "timeout"
                            : String.format(Locale.US, "0x%02X", defaultPhyComplete.status)));
        }
    }

    void negotiateLeLinkParameters(int handle) throws Exception {
        if (handle < 0) {
            return;
        }
        if (!isLeLinkNegotiationEnabled()) {
            log(String.format(
                    Locale.US,
                    "LE LINK NEGOTIATION SKIPPED: handle=0x%04X LE 2M PHY and Data Length tuning disabled.",
                    handle));
            return;
        }
        if (!session.localLe2mPhySupported && !session.localLeDataLengthSupported) {
            log(String.format(
                    Locale.US,
                    "LE LINK NEGOTIATION SKIPPED: handle=0x%04X localControllerEdl=false localController2mPhy=false.",
                    handle));
            return;
        }

        if (session.leObservedHandle == handle
                && ((session.lePhyUpdateObserved && session.leObservedPhyStatus == 0x3E)
                || (session.leRemoteFeaturesObserved && session.leObservedRemoteFeaturesStatus == 0x3E))) {
            String context = session.lePhyUpdateObserved && session.leObservedPhyStatus == 0x3E
                    ? "LE PHY Update Complete"
                    : "LE Read Remote Features Complete";
            armFallbackOn0x3E(handle, context);
            log(String.format(
                    Locale.US,
                    "LE LINK NEGOTIATION DONE: handle=0x%04X fallback=0x3E (unsolicited before negotiation).",
                    handle));
            return;
        }

        boolean needPhy = session.localLe2mPhySupported
                && !(session.leObservedHandle == handle && session.lePhyUpdateObserved);
        boolean needDle = session.localLeDataLengthSupported
                && !(session.leObservedHandle == handle && session.leDataLengthChangeObserved);
        if (!needPhy && !needDle) {
            boolean phyReady = session.leObservedHandle == handle && session.lePhyUpdateObserved;
            boolean dleReady = session.leObservedHandle == handle && session.leDataLengthChangeObserved;
            log(String.format(
                    Locale.US,
                    "LE LINK NEGOTIATION SKIPPED: handle=0x%04X already updated "
                            + "phyObserved=%b(status=%s,tx=%d,rx=%d) dleObserved=%b(tx=%dB,rx=%dB).",
                    handle,
                    phyReady,
                    phyReady ? String.format(Locale.US, "0x%02X", session.leObservedPhyStatus) : "none",
                    phyReady ? session.leObservedTxPhy : -1,
                    phyReady ? session.leObservedRxPhy : -1,
                    dleReady,
                    dleReady ? session.leObservedMaxTxOctets : -1,
                    dleReady ? session.leObservedMaxRxOctets : -1));
            return;
        }

        session.beginHciCommandInFlight();
        try {
            // Step A: HCI_LE_Read_Remote_Features (0x2016)
            if (!(session.leObservedHandle == handle && session.leRemoteFeaturesObserved)) {
                AsyncCommandAck remoteAck = sendOptionalAsyncCommand(
                        HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                        HciCodec.buildLeReadRemoteFeaturesParameters(handle),
                        handle);
                if (remoteAck != null && remoteAck.commandStatusEvent && remoteAck.status == 0) {
                    boolean completed = awaitObservedLeEvent(handle, LeEventWait.REMOTE_FEATURES);
                    if (!completed) {
                        log(String.format(
                                Locale.US,
                                "LE REMOTE FEATURES NEGOTIATION: handle=0x%04X timed out after %d ms; continuing.",
                                handle, HalTransportSession.LE_LINK_NEGOTIATION_TIMEOUT_MS));
                    }
                } else {
                    log(String.format(
                            Locale.US,
                            "LE REMOTE FEATURES NEGOTIATION: LE_Read_Remote_Features status=%s; continuing.",
                            remoteAck == null ? "timeout"
                                    : String.format(Locale.US, "0x%02X", remoteAck.status)));
                }
            }

            if (session.leObservedHandle == handle
                    && session.leRemoteFeaturesObserved
                    && session.leObservedRemoteFeaturesStatus == 0x3E) {
                armFallbackOn0x3E(handle, "LE Read Remote Features Complete");
                log(String.format(
                        Locale.US,
                        "LE LINK NEGOTIATION DONE: handle=0x%04X fallback=0x3E (PHY/DLE skipped).",
                        handle));
                return;
            }

            // Step B: HCI_LE_Set_PHY (0x2032)
            if (session.localLe2mPhySupported) {
                if (session.leObservedHandle == handle && session.lePhyUpdateObserved) {
                    log(String.format(
                            Locale.US,
                            "LE PHY NEGOTIATION: handle=0x%04X already updated (status=0x%02X txPhy=%d rxPhy=%d).",
                            handle, session.leObservedPhyStatus, session.leObservedTxPhy, session.leObservedRxPhy));
                } else if (session.leObservedHandle == handle
                        && session.leRemoteFeaturesObserved
                        && session.leObservedRemoteFeaturesStatus == 0
                        && !session.leObservedRemotePhy2m) {
                    log("LE PHY NEGOTIATION: remote peer does not advertise LE 2M PHY; skipping LE_Set_PHY.");
                } else {
                    AsyncCommandAck phyAck = sendOptionalAsyncCommand(
                            HciCodec.OPCODE_LE_SET_PHY,
                            HciCodec.buildLeSetPhyParameters(
                                    handle, 0, HciCodec.LE_PHY_2M_BIT, HciCodec.LE_PHY_2M_BIT, 0),
                            handle);
                    if (phyAck != null && phyAck.status == 0x11) {
                        log("LE PHY NEGOTIATION: LE_Set_PHY (2M-only) status=0x11; retrying with 1M|2M preference.");
                        phyAck = sendOptionalAsyncCommand(
                                HciCodec.OPCODE_LE_SET_PHY,
                                HciCodec.buildLeSetPhyParameters(
                                        handle,
                                        0,
                                        HciCodec.LE_PHY_1M_BIT | HciCodec.LE_PHY_2M_BIT,
                                        HciCodec.LE_PHY_1M_BIT | HciCodec.LE_PHY_2M_BIT,
                                        0),
                                handle);
                    }
                    if (phyAck != null && phyAck.commandStatusEvent && phyAck.status == 0) {
                        boolean completed = awaitObservedLeEvent(handle, LeEventWait.PHY_UPDATE);
                        if (!completed) {
                            log(String.format(
                                    Locale.US,
                                    "LE PHY NEGOTIATION: handle=0x%04X timed out after %d ms; continuing.",
                                    handle, HalTransportSession.LE_LINK_NEGOTIATION_TIMEOUT_MS));
                        }
                    } else {
                        log(String.format(
                                Locale.US,
                                "LE PHY NEGOTIATION: LE_Set_PHY status=%s; continuing.",
                                phyAck == null ? "timeout"
                                        : String.format(Locale.US, "0x%02X", phyAck.status)));
                    }
                }
            }

            if (session.leObservedHandle == handle
                    && session.lePhyUpdateObserved
                    && session.leObservedPhyStatus == 0x3E) {
                armFallbackOn0x3E(handle, "LE PHY Update Complete");
                log(String.format(
                        Locale.US,
                        "LE LINK NEGOTIATION DONE: handle=0x%04X fallback=0x3E (DLE skipped).",
                        handle));
                return;
            }

            // Step C: HCI_LE_Set_Data_Length (0x2022)
            if (session.localLeDataLengthSupported) {
                if (session.leObservedHandle == handle && session.leDataLengthChangeObserved) {
                    log(String.format(
                            Locale.US,
                            "LE DATA LENGTH NEGOTIATION: handle=0x%04X already updated (tx=%dB rx=%dB).",
                            handle, session.leObservedMaxTxOctets, session.leObservedMaxRxOctets));
                } else if (session.leObservedHandle == handle
                        && session.leRemoteFeaturesObserved
                        && session.leObservedRemoteFeaturesStatus == 0
                        && !session.leObservedRemoteEdl) {
                    log("LE DATA LENGTH NEGOTIATION: remote peer does not advertise LE Data Length Extension; skipping LE_Set_Data_Length.");
                } else {
                    HciCodec.CommandComplete dleComplete = sendOptionalCommandComplete(
                            HciCodec.OPCODE_LE_SET_DATA_LENGTH,
                            HciCodec.buildLeSetDataLengthParameters(
                                    handle, session.preferredLeTxOctets, session.preferredLeTxTimeUs),
                            handle);
                    if (dleComplete != null && dleComplete.status == 0) {
                        boolean completed = awaitObservedLeEvent(handle, LeEventWait.DATA_LENGTH_CHANGE);
                        if (!completed) {
                            log(String.format(
                                    Locale.US,
                                    "LE DATA LENGTH NEGOTIATION: handle=0x%04X timed out after %d ms; continuing.",
                                    handle, HalTransportSession.LE_LINK_NEGOTIATION_TIMEOUT_MS));
                        }
                    } else {
                        log(String.format(
                                Locale.US,
                                "LE DATA LENGTH NEGOTIATION: LE_Set_Data_Length status=%s; continuing.",
                                dleComplete == null ? "timeout"
                                        : String.format(Locale.US, "0x%02X", dleComplete.status)));
                    }
                }
            }

            // Step D: Ground-truth HCI_LE_Read_PHY (0x2030)
            if (session.localLe2mPhySupported
                    && !(session.leObservedHandle == handle && session.lePhyUpdateObserved)) {
                HciCodec.CommandComplete readPhyComplete = sendOptionalCommandComplete(
                        HciCodec.OPCODE_LE_READ_PHY,
                        HciCodec.buildLeReadPhyParameters(handle),
                        handle);
                if (readPhyComplete != null && readPhyComplete.status == 0) {
                    try {
                        HciCodec.LePhyReadResult result = HciCodec.parseLeReadPhy(readPhyComplete);
                        if (result.connectionHandle == handle) {
                            if (session.leObservedHandle != handle) {
                                resetObservedLeLinkState();
                                session.leObservedHandle = handle;
                            }
                            session.leReadPhyObserved = true;
                            session.leReadTxPhy = result.txPhy;
                            session.leReadRxPhy = result.rxPhy;
                            log(String.format(
                                    Locale.US,
                                    "LE READ PHY: handle=0x%04X txPhy=%d rxPhy=%d.",
                                    handle, result.txPhy, result.rxPhy));
                        } else {
                            log(String.format(
                                    Locale.US,
                                    "LE READ PHY: handle=0x%04X mismatched response handle=0x%04X.",
                                    handle, result.connectionHandle));
                        }
                    } catch (IllegalArgumentException malformed) {
                        log(String.format(
                                Locale.US,
                                "LE READ PHY: handle=0x%04X malformed response (%s).",
                                handle, safeMessage(malformed)));
                    }
                } else {
                    log(String.format(
                            Locale.US,
                            "LE READ PHY: handle=0x%04X status=%s.",
                            handle,
                            readPhyComplete == null ? "timeout"
                                    : String.format(Locale.US, "0x%02X", readPhyComplete.status)));
                }
            }

            boolean remoteReady = session.leObservedHandle == handle && session.leRemoteFeaturesObserved;
            boolean phyReady = session.leObservedHandle == handle && session.lePhyUpdateObserved;
            boolean readPhyReady = session.leObservedHandle == handle && session.leReadPhyObserved;
            boolean dleReady = session.leObservedHandle == handle && session.leDataLengthChangeObserved;
            log(String.format(
                    Locale.US,
                    "LE LINK NEGOTIATION DONE: handle=0x%04X remoteObserved=%b(status=%s,edl=%b,phy2m=%b) "
                            + "phyObserved=%b(status=%s,tx=%d,rx=%d) readPhyObserved=%b(tx=%d,rx=%d) "
                            + "dleObserved=%b(tx=%dB,rx=%dB).",
                    handle,
                    remoteReady,
                    remoteReady ? String.format(Locale.US, "0x%02X", session.leObservedRemoteFeaturesStatus) : "none",
                    remoteReady && session.leObservedRemoteEdl,
                    remoteReady && session.leObservedRemotePhy2m,
                    phyReady,
                    phyReady ? String.format(Locale.US, "0x%02X", session.leObservedPhyStatus) : "none",
                    phyReady ? session.leObservedTxPhy : -1,
                    phyReady ? session.leObservedRxPhy : -1,
                    readPhyReady,
                    readPhyReady ? session.leReadTxPhy : -1,
                    readPhyReady ? session.leReadRxPhy : -1,
                    dleReady,
                    dleReady ? session.leObservedMaxTxOctets : -1,
                    dleReady ? session.leObservedMaxRxOctets : -1));
        } finally {
            session.endHciCommandInFlight();
        }
    }

    boolean awaitObservedLeEvent(int handle, boolean waitForPhy) throws Exception {
        return awaitObservedLeEvent(
                handle, waitForPhy ? LeEventWait.PHY_UPDATE : LeEventWait.DATA_LENGTH_CHANGE);
    }

    boolean awaitObservedLeEvent(int handle, LeEventWait waitFor) throws Exception {
        long deadline = BridgeClock.elapsedRealtime() + HalTransportSession.LE_LINK_NEGOTIATION_TIMEOUT_MS;
        List<HalTransportSession.Packet> deferred = new ArrayList<>();
        try {
            while (true) {
                if (session.leObservedHandle == handle) {
                    if (waitFor == LeEventWait.REMOTE_FEATURES && session.leRemoteFeaturesObserved) {
                        return true;
                    }
                    if (waitFor == LeEventWait.PHY_UPDATE && session.lePhyUpdateObserved) {
                        return true;
                    }
                    if (waitFor == LeEventWait.DATA_LENGTH_CHANGE && session.leDataLengthChangeObserved) {
                        return true;
                    }
                }
                if (BridgeClock.elapsedRealtime() >= deadline) {
                    return false;
                }
                HalTransportSession.Packet packet;
                try {
                    packet = session.nextPacket(deadline);
                } catch (TimeoutException timedOut) {
                    return false;
                }
                if (packet.kind == HalTransportSession.PacketKind.ACL) {
                    deferred.add(packet);
                    continue;
                }
                if (packet.kind == HalTransportSession.PacketKind.EVENT) {
                    HciCodec.DisconnectionComplete disconnected =
                            HciCodec.parseDisconnectionComplete(packet.bytes);
                    if (handle >= 0 && disconnected != null && disconnected.connectionHandle == handle) {
                        session.connectionHandle = -1;
                        if (disconnected.reason == 0x3E) {
                            armFallbackOn0x3E(handle, "LE link negotiation");
                            resetControllerLeDefaultsAfterFallback();
                        }
                        throw new HostException(String.format(
                                Locale.US,
                                "Watch disconnected during LE link negotiation (reason=0x%02X)",
                                disconnected.reason));
                    }
                }
            }
        } finally {
            restoreDeferredControllerPackets(deferred);
        }
    }

    HciCodec.CommandComplete sendOptionalCommandComplete(
            int opcode, byte[] parameters, int activeHandle) throws Exception {
        session.checkStop();
        session.hci.sendHciCommand(HciCodec.buildCommand(opcode, parameters));
        session.beginHciCommandInFlight();
        long deadline = BridgeClock.elapsedRealtime() + COMMAND_TIMEOUT_MS;
        List<HalTransportSession.Packet> deferred = new ArrayList<>();
        try {
            while (BridgeClock.elapsedRealtime() < deadline) {
                HalTransportSession.Packet packet;
                try {
                    packet = session.nextPacket(deadline);
                } catch (TimeoutException timedOut) {
                    break;
                }
                if (packet.kind == HalTransportSession.PacketKind.ACL) {
                    deferred.add(packet);
                    continue;
                }
                if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                    continue;
                }
                if (activeHandle >= 0) {
                    HciCodec.DisconnectionComplete disconnected =
                            HciCodec.parseDisconnectionComplete(packet.bytes);
                    if (disconnected != null && disconnected.connectionHandle == activeHandle) {
                        session.connectionHandle = -1;
                        if (disconnected.reason == 0x3E) {
                            armFallbackOn0x3E(
                                    activeHandle,
                                    String.format(Locale.US, "HCI command 0x%04X", opcode));
                            resetControllerLeDefaultsAfterFallback();
                        }
                        throw new HostException(String.format(
                                Locale.US,
                                "Watch disconnected while awaiting HCI command 0x%04X (reason=0x%02X)",
                                opcode,
                                disconnected.reason));
                    }
                }
                HciCodec.CommandComplete complete =
                        HciCodec.parseCommandComplete(packet.bytes);
                if (complete != null && complete.opcode == opcode) {
                    return complete;
                }
                HciCodec.CommandStatus status =
                        HciCodec.parseCommandStatus(packet.bytes);
                if (status != null && status.opcode == opcode && status.status != 0) {
                    return new HciCodec.CommandComplete(
                            opcode, status.status, new byte[]{(byte) status.status});
                }
            }
            return null;
        } finally {
            restoreDeferredControllerPackets(deferred);
            session.endHciCommandInFlight();
        }
    }

    private AsyncCommandAck sendOptionalAsyncCommand(
            int opcode, byte[] parameters, int activeHandle) throws Exception {
        session.checkStop();
        session.hci.sendHciCommand(HciCodec.buildCommand(opcode, parameters));
        session.beginHciCommandInFlight();
        long deadline = BridgeClock.elapsedRealtime() + COMMAND_TIMEOUT_MS;
        List<HalTransportSession.Packet> deferred = new ArrayList<>();
        try {
            while (BridgeClock.elapsedRealtime() < deadline) {
                HalTransportSession.Packet packet;
                try {
                    packet = session.nextPacket(deadline);
                } catch (TimeoutException timedOut) {
                    break;
                }
                if (packet.kind == HalTransportSession.PacketKind.ACL) {
                    deferred.add(packet);
                    continue;
                }
                if (packet.kind != HalTransportSession.PacketKind.EVENT) {
                    continue;
                }
                if (activeHandle >= 0) {
                    HciCodec.DisconnectionComplete disconnected =
                            HciCodec.parseDisconnectionComplete(packet.bytes);
                    if (disconnected != null && disconnected.connectionHandle == activeHandle) {
                        session.connectionHandle = -1;
                        if (disconnected.reason == 0x3E) {
                            armFallbackOn0x3E(
                                    activeHandle,
                                    String.format(Locale.US, "HCI command 0x%04X", opcode));
                            resetControllerLeDefaultsAfterFallback();
                        }
                        throw new HostException(String.format(
                                Locale.US,
                                "Watch disconnected while awaiting HCI command 0x%04X (reason=0x%02X)",
                                opcode,
                                disconnected.reason));
                    }
                }
                HciCodec.CommandStatus status =
                        HciCodec.parseCommandStatus(packet.bytes);
                if (status != null && status.opcode == opcode) {
                    return new AsyncCommandAck(status.status, true);
                }
                HciCodec.CommandComplete complete =
                        HciCodec.parseCommandComplete(packet.bytes);
                if (complete != null && complete.opcode == opcode) {
                    return new AsyncCommandAck(complete.status, false);
                }
            }
            return null;
        } finally {
            restoreDeferredControllerPackets(deferred);
            session.endHciCommandInFlight();
        }
    }

    Integer sendOptionalCommandStatus(
            int opcode, byte[] parameters, int activeHandle) throws Exception {
        AsyncCommandAck ack = sendOptionalAsyncCommand(opcode, parameters, activeHandle);
        return ack == null ? null : ack.status;
    }

    void restoreDeferredControllerPackets(List<HalTransportSession.Packet> deferred) {
        for (int index = deferred.size() - 1; index >= 0; index--) {
            session.deferredControllerPackets.addFirst(deferred.get(index));
        }
    }

    void resetObservedLeLinkState() {
        session.leObservedHandle = -1;
        session.leRemoteFeaturesObserved = false;
        session.leObservedRemoteFeaturesStatus = -1;
        session.leObservedRemoteEdl = false;
        session.leObservedRemotePhy2m = false;
        session.lePhyUpdateObserved = false;
        session.leObservedPhyStatus = -1;
        session.leObservedTxPhy = -1;
        session.leObservedRxPhy = -1;
        session.leReadPhyObserved = false;
        session.leReadTxPhy = -1;
        session.leReadRxPhy = -1;
        session.leDataLengthChangeObserved = false;
        session.leObservedMaxTxOctets = -1;
        session.leObservedMaxRxOctets = -1;
    }

    void logControllerDiagnostics(HalTransportSession.Packet packet) {
        if (packet.kind != HalTransportSession.PacketKind.EVENT) {
            return;
        }
        HciCodec.LeConnectionComplete connected =
                HciCodec.parseLeConnectionComplete(packet.bytes);
        if (connected != null) {
            try {
                if (connected.status == 0) {
                    resetObservedLeLinkState();
                    session.leObservedHandle = connected.connectionHandle;
                }
            } finally {
                HalTransportSession.wipe(connected.peerAddress);
            }
        }
        HciCodec.LeReadRemoteFeaturesComplete remoteFeatures =
                HciCodec.parseLeReadRemoteFeaturesComplete(packet.bytes);
        if (remoteFeatures != null) {
            if (remoteFeatures.connectionHandle != session.leObservedHandle) {
                resetObservedLeLinkState();
                session.leObservedHandle = remoteFeatures.connectionHandle;
            }
            session.leRemoteFeaturesObserved = true;
            session.leObservedRemoteFeaturesStatus = remoteFeatures.status;
            session.leObservedRemoteEdl = remoteFeatures.dataLengthExtension;
            session.leObservedRemotePhy2m = remoteFeatures.phy2m;
            log(String.format(
                    Locale.US,
                    "LE REMOTE FEATURES: handle=0x%04X status=0x%02X edl=%b phy2m=%b.",
                    remoteFeatures.connectionHandle,
                    remoteFeatures.status,
                    remoteFeatures.dataLengthExtension,
                    remoteFeatures.phy2m));
        }
        HciCodec.LePhyUpdateComplete phyUpdate =
                HciCodec.parseLePhyUpdateComplete(packet.bytes);
        if (phyUpdate != null) {
            if (phyUpdate.connectionHandle != session.leObservedHandle) {
                resetObservedLeLinkState();
                session.leObservedHandle = phyUpdate.connectionHandle;
            }
            session.lePhyUpdateObserved = true;
            session.leObservedPhyStatus = phyUpdate.status;
            session.leObservedTxPhy = phyUpdate.txPhy;
            session.leObservedRxPhy = phyUpdate.rxPhy;
            log(String.format(
                    Locale.US,
                    "LE PHY UPDATE COMPLETE: handle=0x%04X status=0x%02X txPhy=%d rxPhy=%d.",
                    phyUpdate.connectionHandle,
                    phyUpdate.status,
                    phyUpdate.txPhy,
                    phyUpdate.rxPhy));
        }
        HciCodec.LeDataLengthChange dataLengthChange =
                HciCodec.parseLeDataLengthChange(packet.bytes);
        if (dataLengthChange != null) {
            if (dataLengthChange.connectionHandle != session.leObservedHandle) {
                resetObservedLeLinkState();
                session.leObservedHandle = dataLengthChange.connectionHandle;
            }
            session.leDataLengthChangeObserved = true;
            session.leObservedMaxTxOctets = dataLengthChange.maxTxOctets;
            session.leObservedMaxRxOctets = dataLengthChange.maxRxOctets;
            log(String.format(
                    Locale.US,
                    "LE DATA LENGTH CHANGE: handle=0x%04X tx=%dB/%dus rx=%dB/%dus.",
                    dataLengthChange.connectionHandle,
                    dataLengthChange.maxTxOctets,
                    dataLengthChange.maxTxTimeUs,
                    dataLengthChange.maxRxOctets,
                    dataLengthChange.maxRxTimeUs));
        }
        HciCodec.DisconnectionComplete disconnected =
                HciCodec.parseDisconnectionComplete(packet.bytes);
        if (disconnected != null) {
            log(String.format(
                    Locale.US,
                    "HCI DISCONNECTION COMPLETE: handle=0x%04X status=0x%02X reason=0x%02X.",
                    disconnected.connectionHandle,
                    disconnected.status,
                    disconnected.reason));
            if (disconnected.connectionHandle == session.leObservedHandle) {
                resetObservedLeLinkState();
            }
        }
        Integer hardwareError =
                HciCodec.parseHardwareError(packet.bytes);
        if (hardwareError != null) {
            log(String.format(
                    Locale.US,
                    "HCI HARDWARE ERROR: code=0x%02X raw=%s.",
                    hardwareError,
                    HciCodec.toHex(packet.bytes)));
        }
        Integer overflow =
                HciCodec.parseDataBufferOverflow(packet.bytes);
        if (overflow != null) {
            log(String.format(
                    Locale.US,
                    "HCI DATA BUFFER OVERFLOW: linkType=0x%02X raw=%s.",
                    overflow,
                    HciCodec.toHex(packet.bytes)));
        }
    }

}
