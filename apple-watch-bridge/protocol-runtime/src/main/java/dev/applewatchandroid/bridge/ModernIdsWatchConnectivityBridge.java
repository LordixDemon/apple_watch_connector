package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/**
 * Phase M5 WatchConnectivity ({@code wcd}) command drain, poll, step application, and IPC
 * publisher extracted from {@link ModernIdsAppServiceBridge}.
 * Strictly Android API 33 compatible.
 */
final class ModernIdsWatchConnectivityBridge {
    private static final int MAX_WC_COMMANDS_PER_TICK = 4;

    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    ModernIdsWatchConnectivityBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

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
                    Set<String> allowlist = WatchConnectivityCodec.parseSetAllowlistCommand(cmd);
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
                        String msgUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                                sent, proto.topic, proto.protobufType);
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
