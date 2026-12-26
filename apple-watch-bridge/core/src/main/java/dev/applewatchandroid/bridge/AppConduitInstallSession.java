package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Stateful two-stage ({@code P=true} placeholder -> {@code P=false} full app) WatchKit app
 * installer over {@code com.apple.private.alloy.appconduit.v2} ({@code ACXSocket} framing)
 * bound to one {@code (pairId, epoch)} session.
 */
final class AppConduitInstallSession {
    static final IdsServiceConnectorName CONNECTOR_NAME = IdsServiceConnectorName.of(
            "account", IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, "domain");
    static final String CONNECTOR_SERVICE = CONNECTOR_NAME.encode();
    static final IdsServiceConnectorName LEGACY_CONNECTOR_NAME = IdsServiceConnectorName.of(
            "account", IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE, "domain");
    static final String LEGACY_CONNECTOR_SERVICE = LEGACY_CONNECTOR_NAME.encode();

    static IdsServiceConnectorName connectorNameForService(String service) {
        if (!IdsEncryptedChannelPolicy.isAppConduitService(service)) {
            throw new IllegalArgumentException("Unsupported AppConduit service: " + service);
        }
        return IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE.equals(service)
                ? LEGACY_CONNECTOR_NAME
                : CONNECTOR_NAME;
    }

    static final long CHANNEL_SETUP_TIMEOUT_MS = 130_000L;
    static final long ACTIVE_INSTALL_TIMEOUT_MS = 900_000L;
    static final long CANCEL_ACK_TIMEOUT_MS = 10_000L;
    static final long CLOSE_DRAIN_TIMEOUT_MS = 5_000L;
    static final int STREAM_CHUNK_BYTES = 16 * 1024;
    private static final long PROGRESS_THROTTLE_MS = 250L;
    private static final double PROGRESS_THROTTLE_DELTA = 0.02;
    private static final int MAX_IE_ARCHIVE_BYTES = 32 * 1024;
    private static final int MAX_IE_ARCHIVE_OBJECTS = 2048;

    private enum Phase {
        AWAITING_CHANNEL_JOIN,
        STAGE1_AWAITING_T2,
        STAGE1_STREAMING,
        STAGE1_AWAITING_T3,
        STAGE1_AWAITING_T6,
        STAGE2_AWAITING_T2,
        STAGE2_STREAMING,
        STAGE2_AWAITING_T3,
        STAGE2_AWAITING_T6,
        CANCELLING,
        DRAINING_CLOSE,
        TERMINAL
    }

    static final class StepOutput implements AutoCloseable {
        private final List<byte[]> rawFramesToSend;
        final boolean closeChannel;
        final boolean abortChannel;
        final boolean snapshotChanged;
        private boolean closed;

        StepOutput(
                List<byte[]> rawFramesToSend,
                boolean closeChannel,
                boolean abortChannel,
                boolean snapshotChanged) {
            List<byte[]> copies = new ArrayList<>(rawFramesToSend.size());
            for (byte[] frame : rawFramesToSend) {
                copies.add(frame.clone());
            }
            this.rawFramesToSend = copies;
            this.closeChannel = closeChannel;
            this.abortChannel = abortChannel;
            this.snapshotChanged = snapshotChanged;
        }

        static StepOutput noOp() {
            return new StepOutput(List.of(), false, false, false);
        }

        List<byte[]> rawFramesToSend() {
            if (closed) {
                throw new IllegalStateException("StepOutput is closed");
            }
            List<byte[]> out = new ArrayList<>(rawFramesToSend.size());
            for (byte[] frame : rawFramesToSend) {
                out.add(frame.clone());
            }
            return out;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (byte[] frame : rawFramesToSend) {
                Arrays.fill(frame, (byte) 0);
            }
            rawFramesToSend.clear();
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private final String installId;
    private final Path stagedIpaPath;
    private final WatchAppPackageValidator.InspectionResult inspection;
    private final IdsServiceConnectorName connectorName;
    private final String connectorService;
    private final AcxSocketFramer.Decoder decoder = new AcxSocketFramer.Decoder();
    private final byte[] chunkBuffer = new byte[STREAM_CHUNK_BYTES];

    private final long startedMonoMs;
    private long channelSetupStartedMonoMs;
    private long cancelStartedMonoMs;
    private long drainStartedMonoMs;
    private long lastProgressPublishMonoMs;
    private double lastPublishedProgress;

    private Phase phase = Phase.AWAITING_CHANNEL_JOIN;
    private WatchAppInstallCodec.State publicState = WatchAppInstallCodec.State.OPENING_CHANNEL;
    private StreamableZipReader activeReader;

    private long revision = 1L;
    private long observedAt;
    private double progress;
    private long bytesSent;
    private long totalBytes;
    private Long errorCode;
    private String errorDomain;
    private Long misErrorCode;
    private String errorMessage;
    private boolean destroyed;

    AppConduitInstallSession(
            UUID pairId,
            UUID epoch,
            String installId,
            Path stagedIpaPath,
            WatchAppPackageValidator.InspectionResult inspection,
            long nowMonoMs,
            long nowWallMs) {
        this(pairId, epoch, installId, stagedIpaPath, inspection, 1L, nowMonoMs, nowWallMs);
    }

    AppConduitInstallSession(
            UUID pairId,
            UUID epoch,
            String installId,
            Path stagedIpaPath,
            WatchAppPackageValidator.InspectionResult inspection,
            long initialRevision,
            long nowMonoMs,
            long nowWallMs) {
        this(pairId, epoch, installId, stagedIpaPath, inspection, initialRevision, nowMonoMs, nowWallMs,
                CONNECTOR_NAME);
    }

    AppConduitInstallSession(
            UUID pairId,
            UUID epoch,
            String installId,
            Path stagedIpaPath,
            WatchAppPackageValidator.InspectionResult inspection,
            long initialRevision,
            long nowMonoMs,
            long nowWallMs,
            IdsServiceConnectorName connectorName) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
        if (!WatchAppInstallCodec.isCanonicalUuid(installId)) {
            throw new IllegalArgumentException("Invalid installId");
        }
        this.installId = installId;
        this.stagedIpaPath = Objects.requireNonNull(stagedIpaPath, "Missing stagedIpaPath");
        this.inspection = Objects.requireNonNull(inspection, "Missing inspection");
        Objects.requireNonNull(connectorName, "Missing connectorName");
        if (!IdsEncryptedChannelPolicy.isAppConduitService(connectorName.service)) {
            throw new IllegalArgumentException("Unsupported AppConduit connector service: " + connectorName.service);
        }
        this.connectorName = connectorName;
        this.connectorService = connectorName.encode();
        this.revision = Math.max(1L, initialRevision);
        this.startedMonoMs = nowMonoMs;
        this.channelSetupStartedMonoMs = nowMonoMs;
        this.observedAt = clampWallMs(nowWallMs);
        this.totalBytes = Math.max(0L, inspection.archiveFileSize());
    }

    IdsServiceConnectorName connectorName() {
        return connectorName;
    }

    String connectorService() {
        return connectorService;
    }

    long revision() {
        return revision;
    }

    UUID pairId() {
        return pairId;
    }

    UUID epoch() {
        return epoch;
    }

    String installId() {
        return installId;
    }

    boolean isTerminal() {
        return phase == Phase.TERMINAL;
    }

    boolean isFinishedPublicly() {
        return publicState.isTerminal();
    }

    boolean isActivelyStreaming() {
        return !destroyed && (phase == Phase.STAGE1_STREAMING || phase == Phase.STAGE2_STREAMING);
    }

    boolean isActive() {
        return !destroyed && phase != Phase.TERMINAL;
    }

    WatchAppInstallCodec.InstallSnapshot snapshot() {
        return new WatchAppInstallCodec.InstallSnapshot(
                WatchAppInstallCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAt,
                installId,
                inspection.bundleId(),
                inspection.displayName(),
                inspection.shortVersion(),
                publicState,
                progress,
                bytesSent,
                totalBytes,
                inspection.profileUdidStatus(),
                errorCode,
                errorDomain,
                misErrorCode,
                errorMessage);
    }

    StepOutput onChannelJoined(long nowMonoMs, long nowWallMs) {
        if (destroyed || phase != Phase.AWAITING_CHANNEL_JOIN) {
            return StepOutput.noOp();
        }
        List<byte[]> outbound = new ArrayList<>(1);
        try {
            closeActiveReader();
            activeReader = StreamableZipReader.forPlaceholder(stagedIpaPath, inspection);
            bytesSent = 0L;
            totalBytes = activeReader.totalStreamBytes();
            outbound.add(buildInstallRequestFrame(true, activeReader.totalUncompressedBytes()));
            phase = Phase.STAGE1_AWAITING_T2;
            publicState = WatchAppInstallCodec.State.STAGE1_PLACEHOLDER;
            progress = 0.02;
            bumpRevision(nowWallMs);
            lastProgressPublishMonoMs = nowMonoMs;
            lastPublishedProgress = progress;
            return new StepOutput(outbound, false, false, true);
        } catch (IOException | RuntimeException failure) {
            return failAndAbort("AppConduit", -1L, null,
                    "Failed to prepare placeholder stream: " + safeMsg(failure), nowWallMs);
        } finally {
            wipeAll(outbound);
        }
    }

    private static final class FrameStepContext {
        final List<byte[]> outbound = new ArrayList<>();
        boolean closeChannel;
        boolean abortChannel;
        boolean snapshotChanged;
        boolean stopLoop;
        StepOutput immediateFailure;
    }

    StepOutput onRawBytes(byte[] bytes, long nowMonoMs, long nowWallMs) {
        if (destroyed || phase == Phase.TERMINAL || phase == Phase.DRAINING_CLOSE
                || bytes == null || bytes.length == 0) {
            return StepOutput.noOp();
        }
        List<AcxSocketFramer.Frame> frames;
        try {
            frames = decoder.push(bytes);
        } catch (RuntimeException malformed) {
            return failAndAbort("ACXSocket", -1L, null,
                    "Malformed ACXSocket frame: " + safeMsg(malformed), nowWallMs);
        }
        FrameStepContext ctx = new FrameStepContext();
        try {
            for (AcxSocketFramer.Frame frame : frames) {
                if (phase == Phase.TERMINAL || phase == Phase.DRAINING_CLOSE || ctx.stopLoop) {
                    break;
                }
                if (frame.type == AcxSocketFramer.TYPE_SHUTDOWN) {
                    if (phase == Phase.CANCELLING) {
                        enterDrainingTerminal(WatchAppInstallCodec.State.CANCELLED, null, null, null, null,
                                nowMonoMs, nowWallMs, ctx.outbound, false);
                        phase = Phase.TERMINAL;
                        ctx.closeChannel = true;
                        ctx.snapshotChanged = true;
                    } else {
                        return failAndAbort("ACXSocket", -1L, null,
                                "Watch closed install socket unexpectedly", nowWallMs);
                    }
                    break;
                }
                if (frame.type != AcxSocketFramer.TYPE_PLIST) {
                    continue;
                }
                byte[] plistBytes = frame.payload();
                Object decoded = null;
                try {
                    decoded = AppleBinaryPropertyList.decodeBounded(
                            plistBytes, AcxSocketFramer.MAX_PAYLOAD_BYTES, 4096);
                    if (!(decoded instanceof Map<?, ?> msg)) {
                        return failAndAbort("ACXSocket", -1L, null,
                                "ACXSocket plist payload is not a dictionary", nowWallMs);
                    }
                    Long rawT = readLong(msg.get("T"));
                    if (rawT == null) {
                        return failAndAbort("ACXSocket", -1L, null,
                                "ACXSocket plist missing T key", nowWallMs);
                    }
                    int t = rawT.intValue();
                    if (t == 2) {
                        handlePreStartFrame(msg, ctx, nowMonoMs, nowWallMs);
                    } else if (t == 3 || t == 5) {
                        handleStreamingFrame(t, msg, ctx, nowMonoMs, nowWallMs);
                    } else if (t == 6 || t == 8 || t == 9) {
                        handleTerminalFrame(t, msg, ctx, nowMonoMs, nowWallMs);
                    }
                    if (ctx.immediateFailure != null) {
                        return ctx.immediateFailure;
                    }
                } catch (IOException | RuntimeException failure) {
                    return failAndAbort("AppConduit", -1L, null,
                            "Install state transition failed: " + safeMsg(failure), nowWallMs);
                } finally {
                    Arrays.fill(plistBytes, (byte) 0);
                    IdsMessageProtectionIdentity.wipeValues(decoded);
                }
            }
            return new StepOutput(ctx.outbound, ctx.closeChannel, ctx.abortChannel, ctx.snapshotChanged);
        } finally {
            for (AcxSocketFramer.Frame frame : frames) {
                frame.close();
            }
            wipeAll(ctx.outbound);
        }
    }

    private void handlePreStartFrame(
            Map<?, ?> msg,
            FrameStepContext ctx,
            long nowMonoMs,
            long nowWallMs) {
        Long er = readLong(msg.get("ER"));
        if (er != null && er != 0L) {
            String rcf = formatRcf(msg.get("RCF"));
            String detail = rcf != null
                    ? "Watch rejected install request (ER=" + er + ", missing=" + rcf + ")"
                    : "Watch rejected install request (ER=" + er + ")";
            enterDrainingTerminal(WatchAppInstallCodec.State.FAILED, er, "AppConduit", null, detail,
                    nowMonoMs, nowWallMs, ctx.outbound, true);
            ctx.snapshotChanged = true;
            ctx.stopLoop = true;
            return;
        }
        if (phase == Phase.STAGE1_AWAITING_T2) {
            phase = Phase.STAGE1_STREAMING;
        } else if (phase == Phase.STAGE2_AWAITING_T2) {
            phase = Phase.STAGE2_STREAMING;
        }
    }

    private void handleStreamingFrame(
            int t,
            Map<?, ?> msg,
            FrameStepContext ctx,
            long nowMonoMs,
            long nowWallMs) throws IOException {
        if (t == 3) {
            Long er = readLong(msg.get("ER"));
            if (er != null && er != 0L) {
                enterDrainingTerminal(WatchAppInstallCodec.State.FAILED, er, "AppConduit", null,
                        "Watch rejected streamed archive (ER=" + er + ")",
                        nowMonoMs, nowWallMs, ctx.outbound, true);
                ctx.snapshotChanged = true;
                ctx.stopLoop = true;
                return;
            }
            if (phase == Phase.STAGE1_AWAITING_T3) {
                ctx.outbound.add(buildInstallMetadataFrame(false));
                phase = Phase.STAGE1_AWAITING_T6;
            } else if (phase == Phase.STAGE2_AWAITING_T3) {
                ctx.outbound.add(buildInstallMetadataFrame(true));
                phase = Phase.STAGE2_AWAITING_T6;
                publicState = WatchAppInstallCodec.State.STAGE2_INSTALLING;
                progress = Math.max(progress, 0.55);
                bumpRevision(nowWallMs);
                lastProgressPublishMonoMs = nowMonoMs;
                lastPublishedProgress = progress;
                ctx.snapshotChanged = true;
            }
            return;
        }
        Long er = readLong(msg.get("ER"));
        if (er != null && er != 0L) {
            enterDrainingTerminal(WatchAppInstallCodec.State.FAILED, er, "AppConduit", null,
                    "Watch reported install progress error (ER=" + er + ")",
                    nowMonoMs, nowWallMs, ctx.outbound, true);
            ctx.snapshotChanged = true;
            ctx.stopLoop = true;
            return;
        }
        Double pg = readDouble(msg.get("PG"));
        if (pg != null && Double.isFinite(pg)) {
            double clamped = Math.max(0.0, Math.min(1.0, pg));
            double mapped = phase == Phase.STAGE2_AWAITING_T6
                    ? (0.55 + 0.44 * clamped)
                    : Math.max(progress, clamped * 0.10);
            if (mapped > progress) {
                progress = Math.min(0.99, mapped);
            }
            if (shouldPublishProgress(nowMonoMs)) {
                bumpRevision(nowWallMs);
                lastProgressPublishMonoMs = nowMonoMs;
                lastPublishedProgress = progress;
                ctx.snapshotChanged = true;
            }
        }
    }

    private void handleTerminalFrame(
            int t,
            Map<?, ?> msg,
            FrameStepContext ctx,
            long nowMonoMs,
            long nowWallMs) throws IOException {
        if (t == 6) {
            Long er = readLong(msg.get("ER"));
            if (er != null && er != 0L) {
                DecodedError decodedErr = decodeInstallResultError(msg, er);
                enterDrainingTerminal(WatchAppInstallCodec.State.FAILED,
                        decodedErr.errorCode, decodedErr.domain, decodedErr.misErrorCode,
                        decodedErr.message, nowMonoMs, nowWallMs, ctx.outbound, true);
                ctx.snapshotChanged = true;
                ctx.stopLoop = true;
                return;
            }
            if (phase == Phase.STAGE1_AWAITING_T6) {
                // Placeholder installed! Immediately start Stage 2 (P=false) on the SAME ACXSocket.
                closeActiveReader();
                activeReader = StreamableZipReader.forFullApp(stagedIpaPath, inspection);
                bytesSent = 0L;
                totalBytes = activeReader.totalStreamBytes();
                ctx.outbound.add(buildInstallRequestFrame(false, activeReader.totalUncompressedBytes()));
                phase = Phase.STAGE2_AWAITING_T2;
                publicState = WatchAppInstallCodec.State.STAGE2_TRANSFERRING;
                progress = Math.max(progress, 0.10);
                bumpRevision(nowWallMs);
                lastProgressPublishMonoMs = nowMonoMs;
                lastPublishedProgress = progress;
                ctx.snapshotChanged = true;
            } else if (phase == Phase.STAGE2_AWAITING_T6) {
                progress = 1.0;
                bytesSent = totalBytes;
                enterDrainingTerminal(WatchAppInstallCodec.State.COMPLETED,
                        null, null, null, null, nowMonoMs, nowWallMs, ctx.outbound, true);
                ctx.snapshotChanged = true;
                ctx.stopLoop = true;
            }
            return;
        }
        if (t == 8) {
            enterDrainingTerminal(WatchAppInstallCodec.State.CANCELLED,
                    null, null, null, null, nowMonoMs, nowWallMs, ctx.outbound, true);
            ctx.snapshotChanged = true;
            ctx.stopLoop = true;
            return;
        }
        Long er = readLong(msg.get("ER"));
        if (phase == Phase.CANCELLING) {
            enterDrainingTerminal(WatchAppInstallCodec.State.CANCELLED,
                    null, null, null, null, nowMonoMs, nowWallMs, ctx.outbound, false);
            phase = Phase.TERMINAL;
            ctx.abortChannel = true;
            ctx.snapshotChanged = true;
            ctx.stopLoop = true;
        } else {
            ctx.immediateFailure = failAndAbort("AppConduit", er != null ? er : -1L, null,
                    "Watch reset install session (ER=" + (er != null ? er : -1L) + ")", nowWallMs);
        }
    }

    StepOutput poll(long nowMonoMs, long nowWallMs, boolean canSendChunk, long unacknowledgedSendBytes) {
        if (destroyed || phase == Phase.TERMINAL) {
            return StepOutput.noOp();
        }
        if (phase == Phase.DRAINING_CLOSE) {
            if (unacknowledgedSendBytes <= 0L || nowMonoMs - drainStartedMonoMs >= CLOSE_DRAIN_TIMEOUT_MS) {
                phase = Phase.TERMINAL;
                return new StepOutput(List.of(), true, false, false);
            }
            return StepOutput.noOp();
        }
        if (phase == Phase.AWAITING_CHANNEL_JOIN
                && nowMonoMs - channelSetupStartedMonoMs >= CHANNEL_SETUP_TIMEOUT_MS) {
            return failAndAbort("AppConduit", -2L, null,
                    "Timed out opening AppConduit channel on Watch", nowWallMs);
        }
        if (phase == Phase.CANCELLING
                && nowMonoMs - cancelStartedMonoMs >= CANCEL_ACK_TIMEOUT_MS) {
            closeActiveReader();
            deleteStagedFileQuietly();
            publicState = WatchAppInstallCodec.State.CANCELLED;
            phase = Phase.TERMINAL;
            bumpRevision(nowWallMs);
            return new StepOutput(List.of(), false, true, true);
        }
        if (nowMonoMs - startedMonoMs >= ACTIVE_INSTALL_TIMEOUT_MS) {
            return failAndAbort("AppConduit", -3L, null,
                    "Watch app install timed out after 15 minutes", nowWallMs);
        }
        if (!canSendChunk || (phase != Phase.STAGE1_STREAMING && phase != Phase.STAGE2_STREAMING)) {
            return StepOutput.noOp();
        }
        if (activeReader == null) {
            return failAndAbort("AppConduit", -1L, null, "StreamingZip reader unexpectedly closed", nowWallMs);
        }
        List<byte[]> outbound = new ArrayList<>(1);
        boolean snapshotChanged = false;
        try {
            int n = activeReader.read(chunkBuffer, 0, chunkBuffer.length);
            if (n > 0) {
                outbound.add(AcxSocketFramer.encodeData(chunkBuffer, 0, n));
                bytesSent = activeReader.bytesEmitted();
                double ratio = totalBytes > 0L ? Math.min(1.0, (double) bytesSent / (double) totalBytes) : 1.0;
                progress = phase == Phase.STAGE1_STREAMING
                        ? (0.02 + 0.08 * ratio)
                        : (0.10 + 0.45 * ratio);
                if (bytesSent >= totalBytes) {
                    closeActiveReader();
                    phase = phase == Phase.STAGE1_STREAMING
                            ? Phase.STAGE1_AWAITING_T3
                            : Phase.STAGE2_AWAITING_T3;
                    bumpRevision(nowWallMs);
                    lastProgressPublishMonoMs = nowMonoMs;
                    lastPublishedProgress = progress;
                    snapshotChanged = true;
                } else if (shouldPublishProgress(nowMonoMs)) {
                    bumpRevision(nowWallMs);
                    lastProgressPublishMonoMs = nowMonoMs;
                    lastPublishedProgress = progress;
                    snapshotChanged = true;
                }
            } else if (n < 0) {
                closeActiveReader();
                if (phase == Phase.STAGE1_STREAMING) {
                    phase = Phase.STAGE1_AWAITING_T3;
                } else {
                    phase = Phase.STAGE2_AWAITING_T3;
                }
                bumpRevision(nowWallMs);
                snapshotChanged = true;
            }
            return new StepOutput(outbound, false, false, snapshotChanged);
        } catch (IOException | RuntimeException failure) {
            return failAndAbort("AppConduit", -1L, null,
                    "Failed streaming Watch app package: " + safeMsg(failure), nowWallMs);
        } finally {
            Arrays.fill(chunkBuffer, (byte) 0);
            wipeAll(outbound);
        }
    }

    StepOutput requestCancel(long nowMonoMs, long nowWallMs) {
        if (destroyed || phase == Phase.TERMINAL || phase == Phase.DRAINING_CLOSE || phase == Phase.CANCELLING) {
            return StepOutput.noOp();
        }
        closeActiveReader();
        if (phase == Phase.AWAITING_CHANNEL_JOIN) {
            deleteStagedFileQuietly();
            publicState = WatchAppInstallCodec.State.CANCELLED;
            phase = Phase.TERMINAL;
            bumpRevision(nowWallMs);
            return new StepOutput(List.of(), false, true, true);
        }
        phase = Phase.CANCELLING;
        publicState = WatchAppInstallCodec.State.CANCELLING;
        cancelStartedMonoMs = nowMonoMs;
        bumpRevision(nowWallMs);
        byte[] cancelFrame = AcxSocketFramer.encodePlist(Map.of("T", 7L));
        try {
            return new StepOutput(List.of(cancelFrame), false, false, true);
        } finally {
            Arrays.fill(cancelFrame, (byte) 0);
        }
    }

    StepOutput onChannelClosed(long nowMonoMs, long nowWallMs) {
        if (destroyed || phase == Phase.TERMINAL) {
            return StepOutput.noOp();
        }
        closeActiveReader();
        deleteStagedFileQuietly();
        if (phase == Phase.DRAINING_CLOSE) {
            phase = Phase.TERMINAL;
            return StepOutput.noOp();
        }
        if (phase == Phase.CANCELLING) {
            publicState = WatchAppInstallCodec.State.CANCELLED;
        } else {
            publicState = WatchAppInstallCodec.State.FAILED;
            errorCode = -4L;
            errorDomain = "AppConduit";
            errorMessage = "Watch closed AppConduit transfer channel";
        }
        phase = Phase.TERMINAL;
        bumpRevision(nowWallMs);
        return new StepOutput(List.of(), false, false, true);
    }

    void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        phase = Phase.TERMINAL;
        closeActiveReader();
        decoder.close();
        Arrays.fill(chunkBuffer, (byte) 0);
        deleteStagedFileQuietly();
    }

    private byte[] buildInstallRequestFrame(boolean placeholder, long uncompressedBytes) {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("T", 1L);
        req.put("SZ", uncompressedBytes);
        req.put("WI", inspection.bundleId());
        req.put("P", placeholder);
        req.put("UI", Boolean.TRUE);
        if (inspection.requiredCapabilities() != null) {
            req.put("RC", inspection.requiredCapabilities());
        }
        return AcxSocketFramer.encodePlist(req);
    }

    private byte[] buildInstallMetadataFrame(boolean includeProfile) throws IOException {
        Map<String, Object> pdMap = new LinkedHashMap<>();
        byte[] profileBytes = null;
        try {
            if (includeProfile && inspection.hasEmbeddedProfile()) {
                profileBytes = WatchAppPackageValidator.readEmbeddedProfileBounded(stagedIpaPath, inspection);
                if (profileBytes != null && profileBytes.length > 0
                        && profileBytes.length <= WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES) {
                    pdMap.put("embedded.mobileprovision", profileBytes);
                }
            }
            Map<String, Object> t4 = new LinkedHashMap<>();
            t4.put("T", 4L);
            t4.put("SE", Map.of());
            t4.put("PD", pdMap);
            return AcxSocketFramer.encodePlist(t4);
        } finally {
            if (profileBytes != null) {
                Arrays.fill(profileBytes, (byte) 0);
            }
            IdsMessageProtectionIdentity.wipeValues(pdMap);
        }
    }

    private void enterDrainingTerminal(
            WatchAppInstallCodec.State terminalState,
            Long errCode,
            String errDomain,
            Long misCode,
            String errMsg,
            long nowMonoMs,
            long nowWallMs,
            List<byte[]> outbound,
            boolean sendShutdown) {
        closeActiveReader();
        deleteStagedFileQuietly();
        publicState = terminalState;
        errorCode = errCode;
        errorDomain = errDomain;
        misErrorCode = misCode;
        errorMessage = errMsg;
        bumpRevision(nowWallMs);
        if (sendShutdown) {
            outbound.add(AcxSocketFramer.encodeShutdown());
            phase = Phase.DRAINING_CLOSE;
            drainStartedMonoMs = nowMonoMs;
        } else {
            phase = Phase.TERMINAL;
        }
    }

    private StepOutput failAndAbort(
            String domain,
            Long code,
            Long misCode,
            String message,
            long nowWallMs) {
        closeActiveReader();
        deleteStagedFileQuietly();
        publicState = WatchAppInstallCodec.State.FAILED;
        errorDomain = domain;
        errorCode = code;
        misErrorCode = misCode;
        errorMessage = message;
        phase = Phase.TERMINAL;
        bumpRevision(nowWallMs);
        return new StepOutput(List.of(), false, true, true);
    }

    private boolean shouldPublishProgress(long nowMonoMs) {
        return (nowMonoMs - lastProgressPublishMonoMs >= PROGRESS_THROTTLE_MS)
                || (progress - lastPublishedProgress >= PROGRESS_THROTTLE_DELTA);
    }

    private void bumpRevision(long nowWallMs) {
        revision++;
        long safeNow = clampWallMs(nowWallMs);
        if (safeNow > observedAt) {
            observedAt = safeNow;
        }
    }

    private static long clampWallMs(long nowWallMs) {
        return Math.max(0L, Math.min(nowWallMs, WatchAppInstallCodec.MAX_EPOCH_MS));
    }

    private void closeActiveReader() {
        if (activeReader != null) {
            try {
                activeReader.close();
            } catch (IOException ignored) {
            }
            activeReader = null;
        }
    }

    private void deleteStagedFileQuietly() {
        deleteFileWindowsSafe(stagedIpaPath);
    }

    static void deleteFileWindowsSafe(Path path) {
        DurableFileIo.deleteRegularFileWindowsSafe(path);
    }

    private record DecodedError(Long errorCode, String domain, Long misErrorCode, String message) { }

    private static DecodedError decodeInstallResultError(Map<?, ?> msg, Long acxEr) {
        String domain = "AppConduit";
        Long misCode = null;
        String detail = null;

        Object rawIe = msg.get("IE");
        if (rawIe instanceof byte[] ieBytes && ieBytes.length > 0 && ieBytes.length <= MAX_IE_ARCHIVE_BYTES) {
            Object archived = null;
            try {
                archived = AppleBinaryPropertyList.decodeBounded(
                        ieBytes, MAX_IE_ARCHIVE_BYTES, MAX_IE_ARCHIVE_OBJECTS);
                if (archived instanceof Map<?, ?> archiveMap
                        && archiveMap.get("$objects") instanceof List<?> objects
                        && archiveMap.get("$top") instanceof Map<?, ?> top) {
                    Object rootRef = top.get("root");
                    Object rootObj = resolveUid(objects, rootRef);
                    if (rootObj instanceof Map<?, ?> errDict) {
                        Object domObj = resolveUid(objects, errDict.get("NSDomain"));
                        if (domObj instanceof String s && !s.isEmpty()) {
                            domain = s;
                        }
                        Long nsCode = AppSyncConduitCodec.normalizeMisErrorCode(
                                resolveUid(objects, errDict.get("NSCode")));
                        if (nsCode != null && (domain.contains("MIS") || domain.contains("MIInstaller"))) {
                            misCode = nsCode;
                        }
                        Map<String, Object> userInfo = decodeNsDictionary(objects, errDict.get("NSUserInfo"));
                        if (userInfo.get("NSLocalizedDescription") instanceof String desc && !desc.isEmpty()) {
                            detail = desc;
                        } else if (userInfo.get("NSDebugDescription") instanceof String dbg && !dbg.isEmpty()) {
                            detail = dbg;
                        }
                        Object underlying = userInfo.get("NSUnderlyingError");
                        if (underlying instanceof Map<?, ?> underDict) {
                            Object uDom = resolveUid(objects, underDict.get("NSDomain"));
                            Long uCode = AppSyncConduitCodec.normalizeMisErrorCode(
                                    resolveUid(objects, underDict.get("NSCode")));
                            if (uCode != null && uDom instanceof String s && (s.contains("MIS") || misCode == null)) {
                                misCode = uCode;
                            }
                            if (detail == null) {
                                Map<String, Object> uInfo = decodeNsDictionary(objects, underDict.get("NSUserInfo"));
                                if (uInfo.get("NSLocalizedDescription") instanceof String uDesc && !uDesc.isEmpty()) {
                                    detail = uDesc;
                                }
                            }
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall back to ME/MEX/MED below.
            } finally {
                IdsMessageProtectionIdentity.wipeValues(archived);
            }
        }

        String me = msg.get("ME") instanceof String s ? s : null;
        String mex = msg.get("MEX") instanceof String s ? s : null;
        String med = msg.get("MED") instanceof String s ? s : null;
        if (detail == null) {
            if (med != null && !med.isEmpty()) {
                detail = med;
            } else if (me != null && !me.isEmpty()) {
                detail = mex != null && !mex.isEmpty() ? (me + ": " + mex) : me;
            } else {
                detail = "Watch app installation failed (ER=" + acxEr + ")";
            }
        }
        return new DecodedError(acxEr, domain, misCode, detail);
    }

    private static Object resolveUid(List<?> objects, Object value) {
        if (value instanceof AppleBinaryPropertyList.Uid uid) {
            int idx = uid.value();
            if (idx >= 0 && idx < objects.size()) {
                return objects.get(idx);
            }
            return null;
        }
        return value;
    }

    private static Map<String, Object> decodeNsDictionary(List<?> objects, Object ref) {
        Object resolved = resolveUid(objects, ref);
        if (!(resolved instanceof Map<?, ?> dict)) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Object rawKeys = dict.get("NS.keys");
        Object rawVals = dict.get("NS.objects");
        if (rawKeys instanceof List<?> keys && rawVals instanceof List<?> vals) {
            int count = Math.min(keys.size(), vals.size());
            for (int i = 0; i < count && i < 64; i++) {
                Object k = resolveUid(objects, keys.get(i));
                if (k instanceof String keyStr) {
                    out.put(keyStr, resolveUid(objects, vals.get(i)));
                }
            }
        }
        return out;
    }

    private static String formatRcf(Object rawRcf) {
        if (rawRcf instanceof List<?> list && !list.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (Object item : list) {
                if (item instanceof String cap) {
                    String clean = AppSyncConduitCodec.sanitizeOptional(cap, 64);
                    if (clean != null) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(clean);
                        if (++count >= 8) break;
                    }
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static Long readLong(Object raw) {
        if (raw instanceof Long l) return l;
        if (raw instanceof Integer i) return i.longValue();
        if (raw instanceof Short s) return s.longValue();
        if (raw instanceof Byte b) return b.longValue();
        return null;
    }

    private static Double readDouble(Object raw) {
        if (raw instanceof Double d) return d;
        if (raw instanceof Float f) return f.doubleValue();
        if (raw instanceof Number n) return n.doubleValue();
        return null;
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        return (m == null || m.isEmpty()) ? t.getClass().getSimpleName() : m;
    }

    private static void wipeAll(List<byte[]> frames) {
        for (byte[] frame : frames) {
            Arrays.fill(frame, (byte) 0);
        }
        frames.clear();
    }
}
