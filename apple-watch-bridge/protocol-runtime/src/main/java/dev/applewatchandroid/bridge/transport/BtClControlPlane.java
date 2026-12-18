package dev.applewatchandroid.bridge.transport;

import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Modular {@code BT_CL} ({@code 0x003A}) control plane over {@link L2capChannelMux}.
 *
 * <p>Supports both companion-initiated and Watch-initiated {@code REMOTE_SERVICES} /
 * {@code SERVICE_ADDED} / {@code CREATE_CHANNEL} negotiation, tracks per-service ERTM and FCS
 * capabilities, and automatically answers Watch {@code TIME_SYNC_REQUEST} and
 * {@code SERVICE_REMOVED} signaling PDUs.</p>
 */
public final class BtClControlPlane {
    public record OpenedChannel(
            int serviceId,
            int localCid,
            int remoteCid,
            boolean ertm,
            boolean fcs,
            int peerVersion,
            long peerFeatures) {}

    private record ServiceNegotiation(boolean ertm, boolean fcs) {}

    public static final long DEFAULT_RETRANSMIT_INTERVAL_MS = 800L;
    private static final int SIGNALING_ERR_RETRY_CODE = 0x05;
    private static final int MAX_PLAUSIBLE_BT_CL_VERSION = 0x40;

    private final L2capChannelMux mux;
    private final long retransmitIntervalMs;
    private final Map<Integer, ServiceNegotiation> peerNegotiatedServices = new HashMap<>();
    private final Set<Integer> removedPeerServices = new HashSet<>();

    private int peerVersion = BridgeCoreCodecs.BT_CL_CURRENT_VERSION;
    private long peerFeatures;
    private boolean versionExchanged;
    private boolean replyToPipeCapability;
    private boolean pipeCapabilitySent;

    public BtClControlPlane(L2capChannelMux mux) {
        this(mux, DEFAULT_RETRANSMIT_INTERVAL_MS);
    }

    BtClControlPlane(L2capChannelMux mux, long retransmitIntervalMs) {
        this.mux = Objects.requireNonNull(mux, "mux");
        this.retransmitIntervalMs = retransmitIntervalMs > 0L
                ? retransmitIntervalMs : DEFAULT_RETRANSMIT_INTERVAL_MS;
    }

    public int peerVersion() {
        return peerVersion;
    }

    public long peerFeatures() {
        return peerFeatures;
    }

    /** Returns true if the Watch sent {@code BT_CL SERVICE_REMOVED} for {@code serviceId}. */
    public boolean isServiceRemoved(int serviceId) {
        return removedPeerServices.contains(serviceId);
    }

    /** Enables or disables single-shot auto-reply to inbound {@code BT_CL} {@code 0x90} PDUs. */
    public void enablePipeCapabilityReply(boolean enabled) {
        this.replyToPipeCapability = enabled;
    }

    /**
     * Sends the fire-and-forget iOS {@code BT_CL} {@code 0x90} pipe capability exchange PDU when
     * the peer negotiated {@code BT_CL >= 8}. Explicit calls (such as immediately after SMP
     * encryption) always transmit and set {@link #pipeCapabilitySent} so subsequent inbound
     * {@code 0x90} PDUs do not ping-pong.
     */
    public boolean sendPipeCapabilityExchange() throws Exception {
        if (!versionExchanged || peerVersion < 8) {
            return false;
        }
        byte[] pdu = BridgeCoreCodecs.buildBtClPipeCapabilityExchangePdu(peerVersion, peerFeatures);
        try {
            mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, pdu, "BT_CL PIPE CAPABILITY");
            pipeCapabilitySent = true;
            mux.transport().log(String.format(
                    Locale.US,
                    "BT_CL PIPE CAPABILITY (0x90) TX: peerVer=%d peerFeatures=0x%08X",
                    peerVersion,
                    peerFeatures));
            return true;
        } finally {
            Arrays.fill(pdu, (byte) 0);
        }
    }

    public BridgeCoreCodecs.BtClVersion exchangeVersion(long timeoutMs) throws Exception {
        return exchangeVersionPdu(BridgeCoreCodecs.buildBtClVersionPdu(), timeoutMs);
    }

    public BridgeCoreCodecs.BtClVersion exchangeVersion(int localFeatures, long timeoutMs) throws Exception {
        return exchangeVersionPdu(BridgeCoreCodecs.buildBtClVersionPdu(localFeatures), timeoutMs);
    }

    private BridgeCoreCodecs.BtClVersion exchangeVersionPdu(byte[] versionTx, long timeoutMs) throws Exception {
        try {
            mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, versionTx, "BT_CL VERSION");
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            long nextRetransmitAt = BridgeClock.elapsedRealtime() + retransmitIntervalMs;
            while (true) {
                long now = BridgeClock.elapsedRealtime();
                if (now >= deadline) {
                    throw new HostException("Timed out waiting for BT_CL VERSION_INFO");
                }
                if (now >= nextRetransmitAt) {
                    mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, versionTx, "BT_CL VERSION RETRANSMIT");
                    nextRetransmitAt = now + retransmitIntervalMs;
                }
                long waitMs = Math.max(1L, Math.min(deadline, nextRetransmitAt) - now);
                BridgeCoreCodecs.BtClFrame frame = awaitBtClFrame(waitMs, "BT_CL VERSION_INFO");
                if (frame == null) {
                    continue;
                }
                if (isSignalingRetryError(frame)) {
                    mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, versionTx, "BT_CL VERSION RETRY");
                    nextRetransmitAt = BridgeClock.elapsedRealtime() + retransmitIntervalMs;
                    continue;
                }
                if (handleControlSideChannel(frame)) {
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                    BridgeCoreCodecs.BtClVersion version = BridgeCoreCodecs.parseBtClVersionInfo(frame);
                    if (version.version() <= 0 || version.version() > MAX_PLAUSIBLE_BT_CL_VERSION) {
                        throw new HostException("Implausible Watch BT_CL version " + version.version());
                    }
                    this.peerVersion = version.version();
                    this.peerFeatures = version.features();
                    this.versionExchanged = true;
                    mux.transport().log(String.format(
                            Locale.US,
                            "BT_CL VERSION RX: version=%d features=0x%08X",
                            peerVersion,
                            peerFeatures));
                    return version;
                }
            }
        } finally {
            Arrays.fill(versionTx, (byte) 0);
        }
    }

    public List<Integer> negotiateServices(
            List<BridgeCoreCodecs.BtClService> localServices, long timeoutMs) throws Exception {
        if (localServices == null || localServices.isEmpty()) {
            throw new IllegalArgumentException("localServices must be non-empty");
        }
        Set<Integer> localIds = new HashSet<>();
        for (BridgeCoreCodecs.BtClService s : localServices) {
            localIds.add(s.serviceId());
        }
        byte[] remoteServicesTx =
                BridgeCoreCodecs.buildBtClRemoteServicesPdu(peerVersion, peerFeatures, localServices);
        try {
            mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, remoteServicesTx, "BT_CL REMOTE_SERVICES");
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            long nextRetransmitAt = BridgeClock.elapsedRealtime() + retransmitIntervalMs;
            while (true) {
                long now = BridgeClock.elapsedRealtime();
                if (now >= deadline) {
                    throw new HostException("Timed out waiting for BT_CL COMMON_SERVICES");
                }
                if (now >= nextRetransmitAt) {
                    mux.sendL2cap(
                            BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                            remoteServicesTx,
                            "BT_CL REMOTE_SERVICES RETRANSMIT");
                    nextRetransmitAt = now + retransmitIntervalMs;
                }
                long waitMs = Math.max(1L, Math.min(deadline, nextRetransmitAt) - now);
                BridgeCoreCodecs.BtClFrame frame = awaitBtClFrame(waitMs, "BT_CL COMMON_SERVICES");
                if (frame == null) {
                    continue;
                }
                if (isSignalingRetryError(frame)) {
                    mux.sendL2cap(
                            BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                            remoteServicesTx,
                            "BT_CL REMOTE_SERVICES ERROR RETRY");
                    nextRetransmitAt = BridgeClock.elapsedRealtime() + retransmitIntervalMs;
                    continue;
                }
                if (handleControlSideChannel(frame)) {
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_COMMON_SERVICES) {
                    List<Integer> common = BridgeCoreCodecs.parseBtClCommonServices(frame);
                    removedPeerServices.removeAll(common);
                    mux.transport().log("BT_CL COMMON_SERVICES RX: ids=" + common);
                    return List.copyOf(common);
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                    List<Integer> common = handlePeerRemoteServices(frame, localIds);
                    return common;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                    List<Integer> common = handlePeerServiceAdded(frame, localIds);
                    if (!common.isEmpty()) {
                        return common;
                    }
                }
            }
        } finally {
            Arrays.fill(remoteServicesTx, (byte) 0);
        }
    }

    /**
     * Re-advertises {@code service} via {@code BT_CL SERVICE_ADDED} ({@code 0x05}) and waits up to
     * half of {@code timeoutMs} (capped at 2.5 s) for confirmation, falling back to
     * {@link #negotiateServices} ({@code REMOTE_SERVICES}) if not confirmed in time.
     */
    public List<Integer> renegotiateServiceAfterRemoval(
            BridgeCoreCodecs.BtClService service, long timeoutMs) throws Exception {
        Objects.requireNonNull(service, "service");
        int targetId = service.serviceId();
        long startMs = BridgeClock.elapsedRealtime();
        long totalTimeoutMs = Math.max(0L, timeoutMs);
        long serviceAddedBudgetMs = totalTimeoutMs <= 0L
                ? 0L
                : Math.max(1L, Math.min(totalTimeoutMs / 2L, 2_500L));
        long serviceAddedDeadline = startMs + serviceAddedBudgetMs;
        byte[] serviceAddedTx =
                BridgeCoreCodecs.buildBtClServiceAddedPdu(peerVersion, peerFeatures, service);
        try {
            mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, serviceAddedTx, "BT_CL SERVICE_ADDED");
            while (true) {
                long remaining = serviceAddedDeadline - BridgeClock.elapsedRealtime();
                if (remaining <= 0L) {
                    break;
                }
                BridgeCoreCodecs.BtClFrame frame = awaitBtClFrame(remaining, "BT_CL SERVICE_ADDED confirm");
                if (frame == null) {
                    break;
                }
                if (isSignalingRetryError(frame)) {
                    mux.sendL2cap(
                            BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                            serviceAddedTx,
                            "BT_CL SERVICE_ADDED RETRY");
                    continue;
                }
                if (handleControlSideChannel(frame)) {
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_COMMON_SERVICES) {
                    List<Integer> common = BridgeCoreCodecs.parseBtClCommonServices(frame);
                    removedPeerServices.removeAll(common);
                    mux.transport().log("BT_CL COMMON_SERVICES RX (after SERVICE_ADDED): ids=" + common);
                    if (common.contains(targetId)) {
                        return List.copyOf(common);
                    }
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                    List<Integer> common = handlePeerServiceAdded(frame, Set.of(targetId));
                    if (common.contains(targetId)) {
                        return common;
                    }
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                    List<Integer> common = handlePeerRemoteServices(frame, Set.of(targetId));
                    if (common.contains(targetId)) {
                        return common;
                    }
                }
            }
        } finally {
            Arrays.fill(serviceAddedTx, (byte) 0);
        }
        long elapsed = BridgeClock.elapsedRealtime() - startMs;
        long fallbackTimeoutMs = Math.max(0L, totalTimeoutMs - elapsed);
        mux.transport().log(String.format(
                Locale.US,
                "BT_CL SERVICE_ADDED for 0x%04X unconfirmed; falling back to REMOTE_SERVICES.",
                targetId));
        return negotiateServices(List.of(service), fallbackTimeoutMs);
    }

    public OpenedChannel openChannel(
            int serviceId, int localCid, boolean defaultFcs, long timeoutMs) throws Exception {
        byte[] createTx = BridgeCoreCodecs.buildBtClCreateChannelPdu(
                peerVersion, peerFeatures, localCid, serviceId);
        try {
            mux.sendL2cap(
                    BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                    createTx,
                    String.format(Locale.US, "BT_CL CREATE_CHANNEL localCID=0x%04X service=0x%04X",
                            localCid, serviceId));
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            while (true) {
                long remaining = deadline - BridgeClock.elapsedRealtime();
                if (remaining <= 0) {
                    throw new HostException(String.format(
                            Locale.US,
                            "Timed out waiting for BT_CL channel open on service 0x%04X",
                            serviceId));
                }
                BridgeCoreCodecs.BtClFrame frame = awaitBtClFrame(remaining, "BT_CL ACCEPT/CREATE_CHANNEL");
                if (frame == null) {
                    throw new HostException(String.format(
                            Locale.US,
                            "Timed out waiting for BT_CL channel open on service 0x%04X",
                            serviceId));
                }
                if (isSignalingRetryError(frame)) {
                    mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, createTx, "BT_CL CREATE_CHANNEL RETRY");
                    continue;
                }
                if (handleControlSideChannel(frame)) {
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                    handlePeerRemoteServices(frame, Set.of(serviceId));
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                    handlePeerServiceAdded(frame, Set.of(serviceId));
                    continue;
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_ACCEPT_CHANNEL) {
                    BridgeCoreCodecs.BtClAcceptChannel ac = BridgeCoreCodecs.parseBtClAcceptChannel(frame);
                    if (ac.serviceId() != serviceId) {
                        throw new HostException(String.format(
                                Locale.US,
                                "BT_CL ACCEPT_CHANNEL service mismatch: expected=0x%04X actual=0x%04X",
                                serviceId,
                                ac.serviceId()));
                    }
                    if (ac.status() != 0) {
                        throw new HostException(String.format(
                                Locale.US,
                                "Watch rejected BT_CL channel for service 0x%04X with status=%d",
                                serviceId,
                                ac.status()));
                    }
                    return buildOpenedChannel(serviceId, localCid, ac.responderLocalCid(), defaultFcs);
                }
                if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                    BridgeCoreCodecs.BtClCreateChannel req = BridgeCoreCodecs.parseBtClCreateChannel(frame);
                    if (req.serviceId() != serviceId) {
                        byte[] reject = BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                                peerVersion, peerFeatures, 5, req.serviceId(), 0);
                        try {
                            mux.sendL2cap(
                                    BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                                    reject,
                                    "BT_CL ACCEPT_CHANNEL REJECT");
                        } finally {
                            Arrays.fill(reject, (byte) 0);
                        }
                        continue;
                    }
                    byte[] accept = BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                            peerVersion, peerFeatures, 0, serviceId, localCid);
                    try {
                        mux.sendL2cap(
                                BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                                accept,
                                String.format(Locale.US,
                                        "BT_CL ACCEPT_CHANNEL (reply to Watch CREATE_CHANNEL) localCID=0x%04X",
                                        localCid));
                    } finally {
                        Arrays.fill(accept, (byte) 0);
                    }
                    return buildOpenedChannel(serviceId, localCid, req.requesterLocalCid(), defaultFcs);
                }
            }
        } finally {
            Arrays.fill(createTx, (byte) 0);
        }
    }

    /**
     * Non-blockingly drains any Watch-initiated {@code BT_CL} signaling PDUs queued while an
     * active dynamic data channel ({@code com.apple.ids} / {@code terminusLink}) is running,
     * answering {@code TIME_SYNC_REQUEST}, {@code SERVICE_REMOVED}, {@code REMOTE_SERVICES},
     * and {@code SERVICE_ADDED} so the fixed signaling queue never overflows.
     */
    public void servicePendingSideChannel() throws Exception {
        for (int i = 0; i < 16; i++) {
            BridgeCoreCodecs.BtClFrame frame = awaitBtClFrame(0L, "BT_CL side-channel");
            if (frame == null) {
                return;
            }
            if (handleControlSideChannel(frame)) {
                continue;
            }
            Set<Integer> knownIds = peerNegotiatedServices.isEmpty()
                    ? Set.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)
                    : Set.copyOf(peerNegotiatedServices.keySet());
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                handlePeerRemoteServices(frame, knownIds);
                continue;
            }
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                handlePeerServiceAdded(frame, knownIds);
                continue;
            }
            mux.transport().log(String.format(
                    Locale.US,
                    "BT_CL SIDE-CHANNEL RX: opcode=0x%02X bytes=%d",
                    frame.opcode(),
                    frame.payload().length));
        }
    }

    private OpenedChannel buildOpenedChannel(
            int serviceId, int localCid, int remoteCid, boolean defaultFcs) {
        ServiceNegotiation negotiated = peerNegotiatedServices.get(serviceId);
        boolean ertm = negotiated == null || negotiated.ertm();
        boolean fcs = negotiated != null ? negotiated.fcs() : defaultFcs;
        mux.transport().log(String.format(
                Locale.US,
                "BT_CL CHANNEL OPENED: service=0x%04X localCID=0x%04X remoteCID=0x%04X ertm=%s fcs=%s",
                serviceId,
                localCid,
                remoteCid,
                ertm,
                fcs));
        return new OpenedChannel(serviceId, localCid, remoteCid, ertm, fcs, peerVersion, peerFeatures);
    }

    private List<Integer> handlePeerRemoteServices(
            BridgeCoreCodecs.BtClFrame frame, Set<Integer> localIds) throws Exception {
        List<BridgeCoreCodecs.BtClService> remoteList = BridgeCoreCodecs.parseBtClRemoteServices(frame);
        List<Integer> common = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        StringBuilder desc = new StringBuilder();
        for (BridgeCoreCodecs.BtClService svc : remoteList) {
            if (desc.length() > 0) {
                desc.append(", ");
            }
            desc.append(formatServiceMeta(svc));
            if (localIds.contains(svc.serviceId()) && seen.add(svc.serviceId())) {
                common.add(svc.serviceId());
                removedPeerServices.remove(svc.serviceId());
                peerNegotiatedServices.put(
                        svc.serviceId(), new ServiceNegotiation(svc.ertm(), svc.fcs()));
            }
        }
        sendCommonServicesReply(common);
        mux.transport().log("BT_CL WATCH REMOTE_SERVICES=[" + desc + "] common=" + common);
        return List.copyOf(common);
    }

    private List<Integer> handlePeerServiceAdded(
            BridgeCoreCodecs.BtClFrame frame, Set<Integer> localIds) throws Exception {
        BridgeCoreCodecs.BtClService svc = BridgeCoreCodecs.parseBtClServiceAdded(frame);
        List<Integer> common = localIds.contains(svc.serviceId())
                ? List.of(svc.serviceId())
                : List.of();
        if (!common.isEmpty()) {
            removedPeerServices.remove(svc.serviceId());
            peerNegotiatedServices.put(
                    svc.serviceId(), new ServiceNegotiation(svc.ertm(), svc.fcs()));
        }
        sendCommonServicesReply(common);
        mux.transport().log("BT_CL WATCH SERVICE_ADDED " + formatServiceMeta(svc) + " common=" + common);
        return common;
    }

    private static String formatServiceMeta(BridgeCoreCodecs.BtClService svc) {
        String rawName = svc.name() != null
                ? new String(svc.name(), StandardCharsets.UTF_8).replace("\0", "")
                : "<null>";
        return String.format(
                Locale.US,
                "0x%04X(%s,type=%d,flags=0x%02X,fcs=%s)",
                svc.serviceId(),
                rawName,
                svc.serviceType(),
                svc.flags(),
                svc.fcs());
    }

    private void sendCommonServicesReply(List<Integer> commonIds) throws Exception {
        byte[] reply = BridgeCoreCodecs.buildBtClCommonServicesPdu(peerVersion, peerFeatures, commonIds);
        try {
            mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, reply, "BT_CL COMMON_SERVICES REPLY");
        } finally {
            Arrays.fill(reply, (byte) 0);
        }
    }

    private boolean handleControlSideChannel(BridgeCoreCodecs.BtClFrame frame) throws Exception {
        if (frame.opcode() == BridgeCoreCodecs.BT_CL_TIME_SYNC_REQUEST) {
            if (frame.payload().length != 0) {
                mux.transport().log("BT_CL TIME_SYNC_REQUEST rejected: nonempty payload");
                return true;
            }
            byte[] info = BridgeCoreCodecs.buildBtClTimeSyncInfo(peerVersion, peerFeatures);
            try {
                mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, info, "BT_CL TIME_SYNC_INFO");
            } finally {
                Arrays.fill(info, (byte) 0);
            }
            byte[] corr = BridgeCoreCodecs.buildBtClTimeSyncCorrection(
                    peerVersion, peerFeatures, System.nanoTime());
            try {
                mux.sendL2cap(BridgeCoreCodecs.BT_CL_SIGNALING_CID, corr, "BT_CL TIME_SYNC_CORRECTION");
            } finally {
                Arrays.fill(corr, (byte) 0);
            }
            return true;
        }
        if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_REMOVED) {
            int removedId = BridgeCoreCodecs.parseBtClServiceRemoved(frame);
            peerNegotiatedServices.remove(removedId);
            removedPeerServices.add(removedId);
            mux.transport().log(String.format(
                    Locale.US,
                    "BT_CL SERVICE_REMOVED RX: service=0x%04X; sending REMOVE_CONFIRMATION.",
                    removedId));
            byte[] confirm = BridgeCoreCodecs.buildBtClRemoveConfirmationPdu(
                    peerVersion, peerFeatures, removedId, 0);
            try {
                mux.sendL2cap(
                        BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                        confirm,
                        "BT_CL REMOVE_CONFIRMATION");
            } finally {
                Arrays.fill(confirm, (byte) 0);
            }
            return true;
        }
        if (frame.opcode() == BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE
                || (frame.opcode() >= 0x70 && frame.opcode() <= 0x72)) {
            mux.transport().log(String.format(
                    Locale.US,
                    "BT_CL CONTROL RX: opcode=0x%02X len=%d",
                    frame.opcode(),
                    frame.payload().length));
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE
                    && replyToPipeCapability
                    && versionExchanged
                    && peerVersion >= 8
                    && !pipeCapabilitySent) {
                sendPipeCapabilityExchange();
            }
            return true;
        }
        return false;
    }

    private BridgeCoreCodecs.BtClFrame awaitBtClFrame(long timeoutMs, String label) throws Exception {
        byte[] payload = mux.pollBtClPdu(timeoutMs, label);
        if (payload == null) {
            return null;
        }
        try {
            return BridgeCoreCodecs.parseBtCl(peerVersion, peerFeatures, payload);
        } catch (IllegalArgumentException invalid) {
            throw new HostException("Malformed BT_CL PDU while awaiting " + label, invalid);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static boolean isSignalingRetryError(BridgeCoreCodecs.BtClFrame frame) {
        if (frame.opcode() != BridgeCoreCodecs.BT_CL_SIGNALING_ERROR) {
            return false;
        }
        byte[] p = frame.payload();
        return (p.length == 2 && (p[1] & 0xFF) == SIGNALING_ERR_RETRY_CODE)
                || (p.length == 1 && (p[0] & 0xFF) == SIGNALING_ERR_RETRY_CODE);
    }
}
