package dev.applewatchandroid.bridge.strategy.legacy;

import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.transport.BtClControlPlane;
import dev.applewatchandroid.bridge.transport.SmpBondResult;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Shared Strategy 3 ({@code NRPairingStrategySequentialDirectIPSec}) {@code terminusLink}
 * ({@code 0x0002}) ERTM prelude handshake and OOBK/IDS-key IKEv2 extension point.
 */
public final class LegacyOobkIkeHandshake {
    public record PreludeOutcome(int reconciledStateWireValue, String reconciledStateName, String localRole) {}

    private LegacyOobkIkeHandshake() {
    }

    public static PreludeOutcome runFreshPrelude(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel) throws Exception {
        return runFreshPrelude(ctx, channel, null);
    }

    public static PreludeOutcome runFreshPrelude(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel,
            SmpBondResult bond) throws Exception {
        int localState = ctx.hasOpticalOobKey()
                ? BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY
                : BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY_OR_IDS_KEYS;
        return runPrelude(ctx, channel, localState, bond);
    }

    public static PreludeOutcome runReconnectPrelude(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel) throws Exception {
        return runPrelude(ctx, channel, BridgeCoreCodecs.PRELUDE_STATE_HAS_COMPLETED_PAIRING, null);
    }

    private static PreludeOutcome runPrelude(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel,
            int localState,
            SmpBondResult bond) throws Exception {
        byte[] localUuid = new byte[16];
        ctx.random().nextBytes(localUuid);
        // Prefer Responder role deterministically so the Watch initiates OOBK + Class D/C IKEv2.
        localUuid[0] = (byte) 0xFF;
        byte[] remoteUuid = null;
        byte[] prelude = null;
        byte[] preludeFrame = null;
        try (BridgeCoreCodecs.ErtmLink ertm = new BridgeCoreCodecs.ErtmLink(
                channel.localCid(), channel.remoteCid(), channel.fcs())) {
            // 2026-12-03: a real iPhone (iOS 27) also sets PRELUDE_FLAG_MULTIPLEXED_AS_FOR_NWSC
            // on its initial Strategy 3 OOBK prelude (wire-fidelity fix, confirmed live against
            // Watch5,11 — docs/live-20261203-iphone-capture/IKEV2_COC_DEEP_REPORT.md). The flag
            // is bilateral (only takes effect if the Watch also advertises it), and the real
            // Watch does not, so this is a safe no-op for negotiated behavior either way.
            int localFlags = BridgeCoreCodecs.PRELUDE_FLAG_COMPANION_APL
                    | BridgeCoreCodecs.PRELUDE_FLAG_MULTIPLEXED_AS_FOR_NWSC;
            prelude = BridgeCoreCodecs.encodePrelude(localState, localUuid, localFlags);
            preludeFrame = ertm.sendInformation(prelude);
            ctx.mux().sendL2cap(channel.remoteCid(), preludeFrame,
                    "[EXPERIMENTAL LEGACY] TERMINUS PRELUDE state=" + localState);

            long deadline = BridgeClock.elapsedRealtime() + ctx.gattTimeoutMs();
            byte[] remotePreludeBytes = null;
            while (remotePreludeBytes == null) {
                long remaining = deadline - BridgeClock.elapsedRealtime();
                if (remaining <= 0) {
                    throw new HostException("[EXPERIMENTAL LEGACY] Timed out waiting for terminusLink prelude");
                }
                byte[] l2capPayload = ctx.mux().pollDynamicCidPdu(channel.localCid(), remaining, "terminusLink prelude");
                if (l2capPayload == null) {
                    throw new HostException("[EXPERIMENTAL LEGACY] Timed out waiting for terminusLink prelude");
                }
                try (BridgeCoreCodecs.ErtmInbound inbound = ertm.accept(l2capPayload)) {
                    List<byte[]> immediate = inbound.immediateOutboundFrames();
                    try {
                        for (byte[] ctrl : immediate) {
                            ctx.mux().sendL2cap(channel.remoteCid(), ctrl, "[EXPERIMENTAL LEGACY] TERMINUS PRELUDE CONTROL");
                        }
                    } finally {
                        for (byte[] ctrl : immediate) {
                            Arrays.fill(ctrl, (byte) 0);
                        }
                    }
                    if (inbound.acknowledgementRecommended()) {
                        byte[] ack = ertm.buildAcknowledgementFrame();
                        try {
                            ctx.mux().sendL2cap(channel.remoteCid(), ack, "[EXPERIMENTAL LEGACY] TERMINUS PRELUDE RR ACK");
                        } finally {
                            Arrays.fill(ack, (byte) 0);
                        }
                    }
                    List<byte[]> sdus = inbound.deliveredSdus();
                    try {
                        if (!sdus.isEmpty()) {
                            remotePreludeBytes = sdus.get(0).clone();
                        }
                    } finally {
                        for (byte[] sdu : sdus) {
                            Arrays.fill(sdu, (byte) 0);
                        }
                    }
                } finally {
                    Arrays.fill(l2capPayload, (byte) 0);
                }
            }

            try {
                ctx.ui().log("[EXPERIMENTAL LEGACY] TERMINUS PRELUDE RX STRUCTURE: "
                        + BridgeCoreCodecs.describePreludeStructure(remotePreludeBytes)
                        + "; UUID bytes logged=false.");
                BridgeCoreCodecs.PreludeParsed remote = BridgeCoreCodecs.parsePrelude(remotePreludeBytes);
                int reconciledWire = BridgeCoreCodecs.reconcilePreludeStates(localState, remote.stateWireValue());
                remoteUuid = remote.uuid();
                String role = BridgeCoreCodecs.electPreludeRole(localUuid, remoteUuid);
                String reconciledName = preludeStateName(reconciledWire);
                ctx.ui().log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] TERMINUS PRELUDE PASS: local=%d remote=%s reconciled=%s role=%s fcs=%s; "
                                + "UUID bytes logged=false.",
                        localState, remote.stateName(), reconciledName, role, channel.fcs()));
                try (BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial oobkMaterial =
                             buildOobkMaterial(ctx, bond)) {
                    observePostPreludeFrames(
                            ctx, channel, ertm, prelude, remotePreludeBytes,
                            ctx.terminusPostPreludeWindowMs(), oobkMaterial);
                }
                return new PreludeOutcome(reconciledWire, reconciledName, role);
            } finally {
                Arrays.fill(remotePreludeBytes, (byte) 0);
            }
        } finally {
            Arrays.fill(localUuid, (byte) 0);
            if (remoteUuid != null) Arrays.fill(remoteUuid, (byte) 0);
            if (prelude != null) Arrays.fill(prelude, (byte) 0);
            if (preludeFrame != null) Arrays.fill(preludeFrame, (byte) 0);
        }
    }

    private static BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial buildOobkMaterial(
            StrategySessionContext ctx,
            SmpBondResult bond) {
        byte[] ltk = bond != null && !bond.isClosed() ? bond.longTermKey() : null;
        byte[] opticalOob = ctx.copyOpticalOobKey16();
        try {
            return new BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial(ltk, opticalOob);
        } finally {
            if (ltk != null) Arrays.fill(ltk, (byte) 0);
            if (opticalOob != null) Arrays.fill(opticalOob, (byte) 0);
        }
    }

    private static void observePostPreludeFrames(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel,
            BridgeCoreCodecs.ErtmLink ertm,
            byte[] localPrelude,
            byte[] remotePrelude,
            long windowMs,
            BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial oobkMaterial) throws Exception {
        if (ctx.postSmpWindowMs() <= 0L || windowMs <= 0L) {
            return;
        }
        long overallCap = BridgeClock.elapsedRealtime() + Math.min(20_000L, ctx.postSmpWindowMs());
        long deadline = BridgeClock.elapsedRealtime() + Math.min(windowMs, ctx.postSmpWindowMs());
        try (BridgeCoreCodecs.LegacyS3Pipe pipe = new BridgeCoreCodecs.LegacyS3Pipe(
                ctx.random(), localPrelude, remotePrelude, "iPhone", "24A435", ctx.localIdsDeviceUuid())) {
            while (BridgeClock.elapsedRealtime() < Math.min(deadline, overallCap)) {
                long remaining = Math.min(deadline, overallCap) - BridgeClock.elapsedRealtime();
                if (remaining <= 0) {
                    break;
                }
                byte[] l2capPayload;
                try {
                    l2capPayload = ctx.mux().pollDynamicCidPdu(channel.localCid(), remaining, "terminusLink post-prelude");
                } catch (Exception e) {
                    ctx.transport().checkStop();
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                    break;
                }
                if (l2capPayload == null) {
                    break;
                }
                try (BridgeCoreCodecs.ErtmInbound inbound = ertm.accept(l2capPayload)) {
                    List<byte[]> immediate = inbound.immediateOutboundFrames();
                    try {
                        for (byte[] ctrl : immediate) {
                            ctx.mux().sendL2cap(channel.remoteCid(), ctrl, "[EXPERIMENTAL LEGACY] TERMINUS POST-PRELUDE CONTROL");
                        }
                    } finally {
                        for (byte[] ctrl : immediate) {
                            Arrays.fill(ctrl, (byte) 0);
                        }
                    }
                    boolean sentInformation = false;
                    List<byte[]> sdus = inbound.deliveredSdus();
                    try {
                        for (byte[] sdu : sdus) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] TERMINUS POST-PRELUDE SDU: "
                                    + describeRelayHeader(sdu)
                                    + "; secret bytes logged=false.");
                            boolean wasKeysReady = pipe.pairingKeysReady();
                            BridgeCoreCodecs.LegacyS3Pipe.StepOutcome outcome =
                                    pipe.acceptInboundSdu(sdu, oobkMaterial);
                            if (handleLegacyS3Outcome(ctx, channel, ertm, outcome)) {
                                sentInformation = true;
                                deadline = BridgeClock.elapsedRealtime() + 6_000L;
                            }
                            if (!wasKeysReady && pipe.pairingKeysReady()) {
                                List<BridgeCoreCodecs.LegacyS3Pipe.StepOutcome> drained =
                                        pipe.drainDeferredOrdinaryAuth();
                                int nextIndex = 0;
                                try {
                                    for (; nextIndex < drained.size(); nextIndex++) {
                                        if (handleLegacyS3Outcome(ctx, channel, ertm, drained.get(nextIndex))) {
                                            sentInformation = true;
                                            deadline = BridgeClock.elapsedRealtime() + 6_000L;
                                        }
                                    }
                                } finally {
                                    for (int rem = nextIndex; rem < drained.size(); rem++) {
                                        BridgeCoreCodecs.LegacyS3Pipe.StepOutcome remainingOutcome = drained.get(rem);
                                        if (remainingOutcome != null) {
                                            remainingOutcome.wipeResponse();
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        for (byte[] sdu : sdus) {
                            Arrays.fill(sdu, (byte) 0);
                        }
                    }
                    if (inbound.acknowledgementRecommended() && !sentInformation) {
                        byte[] ack = ertm.buildAcknowledgementFrame();
                        try {
                            ctx.mux().sendL2cap(channel.remoteCid(), ack, "[EXPERIMENTAL LEGACY] TERMINUS POST-PRELUDE RR ACK");
                        } finally {
                            Arrays.fill(ack, (byte) 0);
                        }
                    }
                    if (pipe.pairingKeysReady() && pipe.classDEstablished() && pipe.classCEstablished()) {
                        ctx.ui().log("[EXPERIMENTAL LEGACY] TERMINUS S3 READY: pairingKeys=true classD=true classC=true; handing off to NormalLink+IDS.");
                        ctx.setLegacyS3NormalLinkHandoff(
                                pipe.detachForNormalLink(ertm, channel.localCid(), channel.remoteCid()));
                        return;
                    }
                } catch (Exception e) {
                    ctx.transport().checkStop();
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                    ctx.ui().log("[EXPERIMENTAL LEGACY] TERMINUS POST-PRELUDE ERR: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage()
                            + "; secret bytes logged=false.");
                    break;
                } finally {
                    Arrays.fill(l2capPayload, (byte) 0);
                }
            }
        }
    }

    private static boolean handleLegacyS3Outcome(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel,
            BridgeCoreCodecs.ErtmLink ertm,
            BridgeCoreCodecs.LegacyS3Pipe.StepOutcome outcome) throws Exception {
        if (outcome == null) {
            return false;
        }
        try {
            ctx.ui().log("[EXPERIMENTAL LEGACY] TERMINUS S3 STEP: "
                    + outcome.summary()
                    + " [keys=" + outcome.pairingKeysReady()
                    + ",D=" + outcome.classDEstablished()
                    + ",C=" + outcome.classCEstablished()
                    + "]; secret bytes logged=false.");
            if (outcome.relayResponseFrame() != null) {
                byte[] respErtm = ertm.sendInformation(outcome.relayResponseFrame());
                try {
                    ctx.mux().sendL2cap(channel.remoteCid(), respErtm,
                            "[EXPERIMENTAL LEGACY] TERMINUS S3 RSP");
                    return true;
                } finally {
                    Arrays.fill(respErtm, (byte) 0);
                }
            }
            return false;
        } finally {
            outcome.wipeResponse();
        }
    }

    private static boolean isRelayIkePacket(byte[] sdu) {
        return sdu != null && sdu.length >= 3 + 28 && (sdu[0] & 0xff) == 4;
    }

    private static boolean isIkeSaInitRequest(byte[] sdu) {
        return isRelayIkePacket(sdu)
                && (sdu[3 + 18] & 0xff) == 34
                && (sdu[3 + 19] & 0xff & 0x08) != 0;
    }

    private static String describeRelayHeader(byte[] sdu) {
        if (sdu == null || sdu.length < 3) {
            return "len=" + (sdu == null ? 0 : sdu.length);
        }
        int relayType = sdu[0] & 0xff;
        int relayLen = ((sdu[1] & 0xff) << 8) | (sdu[2] & 0xff);
        if (relayType == 4 && sdu.length >= 3 + 28) {
            int ikeStart = 3;
            int ikeEnd = Math.min(sdu.length - 2, ikeStart + relayLen);
            int nextPayload = sdu[ikeStart + 16] & 0xff;
            int version = sdu[ikeStart + 17] & 0xff;
            int exchange = sdu[ikeStart + 18] & 0xff;
            int flags = sdu[ikeStart + 19] & 0xff;
            long msgId = ((sdu[ikeStart + 20] & 0xffL) << 24)
                    | ((sdu[ikeStart + 21] & 0xffL) << 16)
                    | ((sdu[ikeStart + 22] & 0xffL) << 8)
                    | (sdu[ikeStart + 23] & 0xffL);
            StringBuilder detail = new StringBuilder();
            int payloadType = nextPayload;
            int off = ikeStart + 28;
            while (payloadType != 0 && off + 4 <= ikeEnd) {
                int np = sdu[off] & 0xff;
                int plen = ((sdu[off + 2] & 0xff) << 8) | (sdu[off + 3] & 0xff);
                if (plen < 4 || off + plen > ikeEnd) {
                    if (detail.length() > 0) detail.append(' ');
                    detail.append("BAD_PAYLOAD(type=").append(payloadType).append(",len=").append(plen).append(')');
                    break;
                }
                if (detail.length() > 0) detail.append(' ');
                if (payloadType == 33) {
                    detail.append("SA(").append(describeSaPayload(sdu, off + 4, off + plen)).append(')');
                } else if (payloadType == 34 && plen >= 8) {
                    int dhGroup = ((sdu[off + 4] & 0xff) << 8) | (sdu[off + 5] & 0xff);
                    detail.append("KE(group=").append(dhGroup).append(",pubBytes=").append(plen - 8).append(')');
                } else if (payloadType == 40) {
                    detail.append("NONCE(bytes=").append(plen - 4).append(')');
                } else if (payloadType == 41 && plen >= 8) {
                    int proto = sdu[off + 4] & 0xff;
                    int spiSz = sdu[off + 5] & 0xff;
                    int ntype = ((sdu[off + 6] & 0xff) << 8) | (sdu[off + 7] & 0xff);
                    detail.append(String.format(Locale.US, "NOTIFY(0x%04X,proto=%d,spi=%d,data=%d)",
                            ntype, proto, spiSz, Math.max(0, plen - 8 - spiSz)));
                } else {
                    detail.append("P").append(payloadType).append("(len=").append(plen).append(')');
                }
                off += plen;
                payloadType = np;
            }
            return String.format(
                    Locale.US,
                    "len=%d relayType=%d relayLen=%d ikeVer=0x%02X exchange=%d flags=0x%02X msgId=%d payloads=[%s]",
                    sdu.length, relayType, relayLen, version, exchange, flags, msgId, detail);
        }
        return String.format(Locale.US, "len=%d relayType=%d relayLen=%d", sdu.length, relayType, relayLen);
    }

    private static String describeSaPayload(byte[] buf, int start, int end) {
        StringBuilder sb = new StringBuilder();
        int off = start;
        while (off + 8 <= end) {
            int last = buf[off] & 0xff;
            int plen = ((buf[off + 2] & 0xff) << 8) | (buf[off + 3] & 0xff);
            int pnum = buf[off + 4] & 0xff;
            int proto = buf[off + 5] & 0xff;
            int spiSz = buf[off + 6] & 0xff;
            int numTx = buf[off + 7] & 0xff;
            if (plen < 8 + spiSz || off + plen > end) break;
            if (sb.length() > 0) sb.append(';');
            sb.append('#').append(pnum).append("(proto=").append(proto).append(",tx=[");
            int toff = off + 8 + spiSz;
            for (int i = 0; i < numTx && toff + 8 <= off + plen; i++) {
                int tlen = ((buf[toff + 2] & 0xff) << 8) | (buf[toff + 3] & 0xff);
                int ttype = buf[toff + 4] & 0xff;
                int tid = ((buf[toff + 6] & 0xff) << 8) | (buf[toff + 7] & 0xff);
                if (tlen < 8 || toff + tlen > off + plen) break;
                if (i > 0) sb.append(',');
                sb.append(ttype).append(':').append(tid);
                if (tlen >= 12) {
                    int attr = ((buf[toff + 8] & 0xff) << 8) | (buf[toff + 9] & 0xff);
                    int aval = ((buf[toff + 10] & 0xff) << 8) | (buf[toff + 11] & 0xff);
                    sb.append('(').append(String.format(Locale.US, "0x%04X=%d", attr, aval)).append(')');
                }
                toff += tlen;
            }
            sb.append("])");
            off += plen;
            if (last == 0) break;
        }
        return sb.toString();
    }

    private static String preludeStateName(int wireValue) {
        return switch (wireValue) {
            case 10 -> "PAIR_WITH_OOB_KEY";
            case 11 -> "PAIR_WITH_IDS_KEYS";
            case 12 -> "PAIR_WITH_OOB_KEY_OR_IDS_KEYS";
            case 13 -> "MODERN_PAIRING_KEY_CONFIRMATION";
            case 20 -> "HAS_COMPLETED_PAIRING";
            default -> "STATE_" + wireValue;
        };
    }
}
