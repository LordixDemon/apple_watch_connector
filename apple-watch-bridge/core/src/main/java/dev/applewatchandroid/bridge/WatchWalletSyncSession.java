package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java {@code NPKPassSyncService} reconciliation, full-metadata 1 MiB segmentation,
 * version-fallback ({@code 1 -> 0}), and pass transfer state machine.
 *
 * <p>Binary-verified against {@code watchOS 26.2 (23S303)} {@code NanoPassKit}:
 * <ul>
 *   <li>Every segment {@code 0..N-1} of a segmented Type {@code 40} repeats ALL metadata fields
 *       ({@code changeUUID}, {@code lastKnownReconciledPassSyncStateHash},
 *       {@code lastKnownReconciledPassSyncStateHashVersion}, {@code changeType}, {@code uniqueID},
 *       {@code syncStateItem}), replacing only {@code passData}, {@code passSegmentIndex}, and
 *       {@code passSegmentTotal}.</li>
 *   <li>Handles Type {@code 42} with {@code libraryPassSyncState == null} cleanly: retries empty
 *       {@code {}} at current version, then falls back from {@code syncStateVersion = 1} to
 *       {@code 0} before failing with {@code WALLET_RECONCILE_FAILED}.</li>
 *   <li>Wipes all in-flight {@link WatchWalletPassPackage.WireSyncInput}, segment buffers, and
 *       {@link WatchWalletSyncCodec.PassSyncStateItem} serial/hash buffers on completion and
 *       {@link #close()}.</li>
 * </ul>
 * Strictly Android API 33 compatible.</p>
 */
final class WatchWalletSyncSession implements AutoCloseable {
    static final int SEGMENT_BYTES = 1024 * 1024;
    static final int MAX_REASSEMBLED_PASS_BYTES = WatchWalletPassPackage.MAX_PKPASS_BYTES;
    static final int MAX_INBOUND_SEGMENTS = 16;
    static final long OP_TIMEOUT_MS = 60_000L;
    static final int MAX_RECONCILE_RETRIES = 3;
    static final int DEFAULT_SYNC_STATE_VERSION = 1;

    static final class OutboundMessage implements AutoCloseable {
        final int protobufType;
        private final byte[] payload;

        OutboundMessage(int protobufType, byte[] payload) {
            this.protobufType = protobufType;
            this.payload = Objects.requireNonNull(payload, "Missing payload").clone();
        }

        byte[] payload() {
            return payload.clone();
        }

        int payloadLength() {
            return payload.length;
        }

        @Override
        public void close() {
            Arrays.fill(payload, (byte) 0);
        }
    }

    record CompletedRequest(UUID requestId, boolean success, String errorCode) {
    }

    static final class StepOutput implements AutoCloseable {
        private final List<OutboundMessage> outboundMessages;
        private final List<CompletedRequest> completedRequests;
        private final boolean snapshotChanged;

        StepOutput(
                List<OutboundMessage> outboundMessages,
                List<CompletedRequest> completedRequests,
                boolean snapshotChanged) {
            this.outboundMessages = Collections.unmodifiableList(new ArrayList<>(outboundMessages));
            this.completedRequests = Collections.unmodifiableList(new ArrayList<>(completedRequests));
            this.snapshotChanged = snapshotChanged;
        }

        static StepOutput empty() {
            return new StepOutput(List.of(), List.of(), false);
        }

        List<OutboundMessage> outboundMessages() {
            return outboundMessages;
        }

        List<CompletedRequest> completedRequests() {
            return completedRequests;
        }

        boolean snapshotChanged() {
            return snapshotChanged;
        }

        @Override
        public void close() {
            for (OutboundMessage msg : outboundMessages) {
                msg.close();
            }
        }
    }

    private enum OpKind {
        SYNC,
        ADD,
        REMOVE
    }

    private static final class TrackedPass implements AutoCloseable {
        final String uniqueId;
        final WatchWalletSyncCodec.PassSyncStateItem syncStateItem;
        final WatchWalletSyncCodec.PassItem uiSummary;

        TrackedPass(
                String uniqueId,
                WatchWalletSyncCodec.PassSyncStateItem syncStateItem,
                WatchWalletSyncCodec.PassItem uiSummary) {
            this.uniqueId = uniqueId;
            this.syncStateItem = syncStateItem;
            this.uiSummary = uiSummary;
        }

        @Override
        public void close() {
            if (syncStateItem != null) {
                syncStateItem.close();
            }
        }
    }

    private static final class ActiveOp implements AutoCloseable {
        final UUID requestId;
        final OpKind kind;
        final long startedMonoMs;
        boolean awaitingReconcile;
        UUID changeUuid;
        WatchWalletPassPackage.WireSyncInput addInput;
        String targetUniqueId;
        int changeType;

        ActiveOp(
                UUID requestId,
                OpKind kind,
                long startedMonoMs,
                boolean awaitingReconcile,
                WatchWalletPassPackage.WireSyncInput addInput,
                String targetUniqueId,
                int changeType) {
            this.requestId = requestId;
            this.kind = kind;
            this.startedMonoMs = startedMonoMs;
            this.awaitingReconcile = awaitingReconcile;
            this.addInput = addInput;
            this.targetUniqueId = targetUniqueId;
            this.changeType = changeType;
        }

        @Override
        public void close() {
            if (addInput != null) {
                addInput.close();
                addInput = null;
            }
        }
    }

    private static final class IncomingSegmentBuffer {
        final UUID changeUuid;
        final String uniqueId;
        final int changeType;
        final int segmentTotal;
        final List<byte[]> chunks = new ArrayList<>();
        int totalBytes;
        int nextExpectedIndex;
        long lastSegmentMonoMs;

        IncomingSegmentBuffer(UUID changeUuid, String uniqueId, int changeType, int segmentTotal, long nowMonoMs) {
            this.changeUuid = changeUuid;
            this.uniqueId = uniqueId;
            this.changeType = changeType;
            this.segmentTotal = segmentTotal;
            this.lastSegmentMonoMs = nowMonoMs;
        }

        void append(byte[] segBytes) {
            if (segBytes != null && segBytes.length > 0) {
                chunks.add(segBytes.clone());
                totalBytes += segBytes.length;
            }
        }

        byte[] assemble() {
            byte[] assembled = new byte[totalBytes];
            int offset = 0;
            for (byte[] c : chunks) {
                System.arraycopy(c, 0, assembled, offset, c.length);
                offset += c.length;
            }
            return assembled;
        }

        void reset() {
            for (byte[] c : chunks) {
                Arrays.fill(c, (byte) 0);
            }
            chunks.clear();
            totalBytes = 0;
        }
    }

    private final UUID pair;
    private final UUID epoch;
    private final SecureRandom random;
    private final LinkedHashMap<String, TrackedPass> reconciledPasses = new LinkedHashMap<>();

    private long revision;
    private long updatedAtMs;
    private WatchWalletSyncCodec.SyncPhase syncPhase = WatchWalletSyncCodec.SyncPhase.IDLE;
    private boolean reconciled;
    private int syncStateVersion = DEFAULT_SYNC_STATE_VERSION;
    private boolean lastProposedEmpty;
    private int reconcileRetries;
    private String lastErrorCode;
    private String activeTransferUniqueId;
    private int activeTransferProgressPct;
    private ActiveOp activeOp;
    private IncomingSegmentBuffer incomingSegments;
    private boolean closed;

    WatchWalletSyncSession(UUID pair, UUID epoch) {
        this(pair, epoch, new SecureRandom());
    }

    WatchWalletSyncSession(UUID pair, UUID epoch, SecureRandom random) {
        this.pair = Objects.requireNonNull(pair, "Missing pair");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
        this.random = Objects.requireNonNull(random, "Missing SecureRandom");
    }

    synchronized boolean hasActiveTransfer() {
        return !closed && (activeOp != null || incomingSegments != null);
    }

    synchronized int syncStateVersion() {
        return syncStateVersion;
    }

    synchronized boolean isReconciled() {
        return reconciled;
    }

    synchronized byte[] currentSyncStateHash() {
        if (reconciledPasses.isEmpty()) {
            return null;
        }
        Map<String, byte[]> hashes = new LinkedHashMap<>(reconciledPasses.size() * 2);
        try {
            for (Map.Entry<String, TrackedPass> entry : reconciledPasses.entrySet()) {
                hashes.put(entry.getKey(), entry.getValue().syncStateItem.manifestHash());
            }
            return WatchWalletSyncCodec.computeSyncStateHash(hashes);
        } finally {
            for (byte[] h : hashes.values()) {
                Arrays.fill(h, (byte) 0);
            }
        }
    }

    synchronized WatchWalletSyncCodec.WalletSnapshot snapshot() {
        List<WatchWalletSyncCodec.PassItem> items = new ArrayList<>();
        for (TrackedPass tracked : reconciledPasses.values()) {
            if (tracked.uiSummary != null && items.size() < WatchWalletSyncCodec.MAX_PASSES) {
                items.add(tracked.uiSummary);
            }
        }
        return new WatchWalletSyncCodec.WalletSnapshot(
                WatchWalletSyncCodec.SCHEMA_VERSION,
                pair,
                epoch,
                revision,
                BridgeCodecSupport.clampEpochMs(updatedAtMs),
                syncPhase,
                reconciled,
                syncStateVersion,
                items.size(),
                lastErrorCode,
                activeTransferUniqueId,
                activeTransferProgressPct,
                items);
    }

    /** Initiates reconciliation with Watch via Type 43 ({@code NPKProtoPassSyncProposedReconciledState}). */
    synchronized StepOutput startSync(UUID requestId, long nowMonoMs, long nowWallMs) {
        requireOpen();
        if (activeOp != null) {
            return new StepOutput(
                    List.of(),
                    requestId != null ? List.of(new CompletedRequest(requestId, false, "BUSY")) : List.of(),
                    false);
        }
        activeOp = new ActiveOp(requestId, OpKind.SYNC, nowMonoMs, true, null, null, -1);
        reconcileRetries = 0;
        lastErrorCode = null;
        activeTransferUniqueId = null;
        activeTransferProgressPct = 0;
        syncPhase = WatchWalletSyncCodec.SyncPhase.RECONCILING;
        OutboundMessage propose = buildProposedReconciledStateMessage();
        bumpRevision(nowWallMs);
        return new StepOutput(List.of(propose), List.of(), true);
    }

    /**
     * Takes ownership of {@code input} (closing it unconditionally on completion, rejection, or
     * session close) and starts adding or updating the pass on Watch.
     */
    synchronized StepOutput startAddPass(
            UUID requestId,
            WatchWalletPassPackage.WireSyncInput input,
            long nowMonoMs,
            long nowWallMs) {
        Objects.requireNonNull(input, "Missing WireSyncInput");
        if (closed) {
            input.close();
            throw new IllegalStateException("WatchWalletSyncSession is closed");
        }
        if (activeOp != null) {
            input.close();
            return new StepOutput(
                    List.of(),
                    requestId != null ? List.of(new CompletedRequest(requestId, false, "BUSY")) : List.of(),
                    false);
        }
        String uniqueId = input.uniqueId();
        boolean exists = reconciledPasses.containsKey(uniqueId);
        if (!exists && reconciledPasses.size() >= WatchWalletSyncCodec.MAX_PASSES) {
            input.close();
            lastErrorCode = "OVERSIZED";
            syncPhase = WatchWalletSyncCodec.SyncPhase.ERROR;
            bumpRevision(nowWallMs);
            return new StepOutput(
                    List.of(),
                    requestId != null ? List.of(new CompletedRequest(requestId, false, "OVERSIZED")) : List.of(),
                    true);
        }
        int changeType = exists
                ? WatchWalletSyncCodec.CHANGE_TYPE_UPDATE
                : WatchWalletSyncCodec.CHANGE_TYPE_ADD;
        reconcileRetries = 0;
        lastErrorCode = null;
        activeTransferUniqueId = uniqueId;

        if (!reconciled) {
            activeOp = new ActiveOp(requestId, OpKind.ADD, nowMonoMs, true, input, uniqueId, changeType);
            activeTransferProgressPct = 0;
            syncPhase = WatchWalletSyncCodec.SyncPhase.RECONCILING;
            OutboundMessage propose = buildProposedReconciledStateMessage();
            bumpRevision(nowWallMs);
            return new StepOutput(List.of(propose), List.of(), true);
        }

        activeOp = new ActiveOp(requestId, OpKind.ADD, nowMonoMs, false, input, uniqueId, changeType);
        List<OutboundMessage> segments = prepareOutboundAddSegments(activeOp);
        activeTransferProgressPct = 50;
        syncPhase = WatchWalletSyncCodec.SyncPhase.PUSHING;
        bumpRevision(nowWallMs);
        return new StepOutput(segments, List.of(), true);
    }

    synchronized StepOutput startRemovePass(
            UUID requestId,
            String uniqueId,
            long nowMonoMs,
            long nowWallMs) {
        requireOpen();
        if (!WatchWalletSyncCodec.isValidCanonicalUniqueId(uniqueId)) {
            return new StepOutput(
                    List.of(),
                    requestId != null ? List.of(new CompletedRequest(requestId, false, "INVALID_ARGUMENT")) : List.of(),
                    false);
        }
        if (activeOp != null) {
            return new StepOutput(
                    List.of(),
                    requestId != null ? List.of(new CompletedRequest(requestId, false, "BUSY")) : List.of(),
                    false);
        }
        reconcileRetries = 0;
        lastErrorCode = null;
        activeTransferUniqueId = uniqueId;
        activeTransferProgressPct = 0;

        if (!reconciled) {
            activeOp = new ActiveOp(
                    requestId, OpKind.REMOVE, nowMonoMs, true, null, uniqueId, WatchWalletSyncCodec.CHANGE_TYPE_REMOVE);
            syncPhase = WatchWalletSyncCodec.SyncPhase.RECONCILING;
            OutboundMessage propose = buildProposedReconciledStateMessage();
            bumpRevision(nowWallMs);
            return new StepOutput(List.of(propose), List.of(), true);
        }

        activeOp = new ActiveOp(
                requestId, OpKind.REMOVE, nowMonoMs, false, null, uniqueId, WatchWalletSyncCodec.CHANGE_TYPE_REMOVE);
        OutboundMessage removeMsg = prepareOutboundRemoveMessage(activeOp);
        syncPhase = WatchWalletSyncCodec.SyncPhase.REMOVING;
        bumpRevision(nowWallMs);
        return new StepOutput(List.of(removeMsg), List.of(), true);
    }

    /** Processes an inbound {@code com.apple.private.alloy.passbook.general} protobuf message. */
    synchronized StepOutput onInboundProtobuf(
            int protobufType,
            byte[] payload,
            long nowMonoMs,
            long nowWallMs) {
        requireOpen();
        return switch (protobufType) {
            case WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE ->
                    handleInboundStateChange(payload, nowMonoMs, nowWallMs);
            case WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED ->
                    handleInboundChangeProcessed(payload, nowWallMs);
            case WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED ->
                    handleInboundReconciledUnrecognized(payload, nowWallMs);
            case WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE ->
                    handleInboundProposedReconciledState(payload, nowWallMs);
            case WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED ->
                    handleInboundReconciledAccepted(payload, nowWallMs);
            case WatchWalletSyncCodec.TYPE_CATALOG_CHANGED,
                    WatchWalletSyncCodec.TYPE_PASS_SETTINGS_CHANGED,
                    WatchWalletSyncCodec.TYPE_ASSOCIATED_DATA_REQUEST ->
                    StepOutput.empty();
            default -> StepOutput.empty();
        };
    }

    synchronized StepOutput tick(long nowMonoMs, long nowWallMs) {
        if (closed) {
            return StepOutput.empty();
        }
        if (incomingSegments != null && nowMonoMs - incomingSegments.lastSegmentMonoMs >= OP_TIMEOUT_MS) {
            incomingSegments.reset();
            incomingSegments = null;
        }
        if (activeOp != null && nowMonoMs - activeOp.startedMonoMs >= OP_TIMEOUT_MS) {
            return failActiveOp("WALLET_SYNC_TIMEOUT", nowWallMs);
        }
        return StepOutput.empty();
    }

    synchronized StepOutput onSendFailed(String errorCode, long nowWallMs) {
        if (closed) {
            return StepOutput.empty();
        }
        String safeCode = WatchWalletSyncCodec.sanitizeOptionalErrorCode(errorCode);
        if (safeCode == null) {
            safeCode = "WALLET_LANE_UNAVAILABLE";
        }
        return failActiveOp(safeCode, nowWallMs);
    }

    synchronized boolean recordExternalFailure(String errorCode, long nowWallMs) {
        if (closed || activeOp != null) {
            return false;
        }
        String safeCode = WatchWalletSyncCodec.sanitizeOptionalErrorCode(errorCode);
        lastErrorCode = safeCode != null ? safeCode : "INVALID_PKPASS";
        syncPhase = WatchWalletSyncCodec.SyncPhase.ERROR;
        activeTransferUniqueId = null;
        activeTransferProgressPct = 0;
        bumpRevision(nowWallMs);
        return true;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (activeOp != null) {
            activeOp.close();
            activeOp = null;
        }
        if (incomingSegments != null) {
            incomingSegments.reset();
            incomingSegments = null;
        }
        for (TrackedPass tracked : reconciledPasses.values()) {
            tracked.close();
        }
        reconciledPasses.clear();
    }

    // -------------------------------------------------------------------------
    // Inbound Message Handlers
    // -------------------------------------------------------------------------

    private StepOutput handleInboundReconciledAccepted(byte[] payload, long nowWallMs) {
        try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted msg =
                     WatchWalletSyncCodec.decodePassSyncReconciledStateAccepted(payload)) {
            byte[] expected = currentSyncStateHash();
            byte[] accepted = msg.reconciledStateHash();
            try {
                boolean matches = (expected == null)
                        ? (accepted == null || accepted.length == 0)
                        : (accepted != null && Arrays.equals(expected, accepted));
                if (!matches) {
                    return StepOutput.empty();
                }
            } finally {
                if (expected != null) Arrays.fill(expected, (byte) 0);
                if (accepted != null) Arrays.fill(accepted, (byte) 0);
            }
            reconciled = true;
            reconcileRetries = 0;
            return resumeAfterReconciled(nowWallMs, List.of());
        }
    }

    private StepOutput handleInboundReconciledUnrecognized(byte[] payload, long nowWallMs) {
        try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized msg =
                     WatchWalletSyncCodec.decodePassSyncReconciledStateUnrecognized(payload)) {
            reconciled = false;
            if (reconcileRetries >= MAX_RECONCILE_RETRIES) {
                return failActiveOp("WALLET_RECONCILE_FAILED", nowWallMs);
            }
            reconcileRetries++;

            if (msg.libraryPassSyncState != null) {
                adoptSyncState(msg.libraryPassSyncState);
            } else {
                // Binary-verified recovery for Watch rejecting Type 43 with libraryPassSyncState == null:
                // 1) If we proposed a non-empty state, drop to empty {} at current version.
                // 2) If we already proposed empty {} at version > 0, fall back to syncStateVersion = 0.
                // 3) If empty {} at version 0 also failed, give up with WALLET_RECONCILE_FAILED.
                if (!reconciledPasses.isEmpty() || !lastProposedEmpty) {
                    clearReconciledPasses();
                } else if (syncStateVersion > 0) {
                    syncStateVersion = 0;
                } else {
                    return failActiveOp("WALLET_RECONCILE_FAILED", nowWallMs);
                }
            }

            if (activeOp != null) {
                activeOp.awaitingReconcile = true;
                activeOp.changeUuid = null;
            }
            syncPhase = WatchWalletSyncCodec.SyncPhase.RECONCILING;
            OutboundMessage propose = buildProposedReconciledStateMessage();
            bumpRevision(nowWallMs);
            return new StepOutput(List.of(propose), List.of(), true);
        }
    }

    private StepOutput handleInboundProposedReconciledState(byte[] payload, long nowWallMs) {
        try (WatchWalletSyncCodec.PassSyncProposedReconciledState msg =
                     WatchWalletSyncCodec.decodePassSyncProposedReconciledState(payload)) {
            if (msg.proposedReconciledState != null) {
                adoptSyncState(msg.proposedReconciledState);
            } else {
                clearReconciledPasses();
            }
            reconciled = true;
            reconcileRetries = 0;
            lastProposedEmpty = reconciledPasses.isEmpty();

            byte[] acceptedHash = currentSyncStateHash();
            byte[] encodedAccepted;
            try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted reply =
                         new WatchWalletSyncCodec.PassSyncReconciledStateAccepted(acceptedHash)) {
                encodedAccepted = WatchWalletSyncCodec.encodePassSyncReconciledStateAccepted(reply);
            } finally {
                if (acceptedHash != null) Arrays.fill(acceptedHash, (byte) 0);
            }
            OutboundMessage acceptMsg = new OutboundMessage(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED, encodedAccepted);
            Arrays.fill(encodedAccepted, (byte) 0);

            return resumeAfterReconciled(nowWallMs, List.of(acceptMsg));
        }
    }

    private StepOutput handleInboundChangeProcessed(byte[] payload, long nowWallMs) {
        WatchWalletSyncCodec.PassSyncStateChangeProcessed msg =
                WatchWalletSyncCodec.decodePassSyncStateChangeProcessed(payload);
        if (activeOp == null || activeOp.changeUuid == null
                || !activeOp.changeUuid.equals(msg.acceptedChangeUuid())) {
            return StepOutput.empty();
        }
        ActiveOp completed = activeOp;
        activeOp = null;
        try {
            if (msg.changeAccepted()) {
                if (completed.kind == OpKind.ADD && completed.addInput != null) {
                    WatchWalletSyncCodec.PassSyncStateItem item = completed.addInput.toSyncStateItem();
                    WatchWalletSyncCodec.PassItem summary =
                            completed.addInput.summary().toPassItem(WatchWalletSyncCodec.SOURCE_COMPANION);
                    putTrackedPass(completed.targetUniqueId, item, summary);
                } else if (completed.kind == OpKind.REMOVE && completed.targetUniqueId != null) {
                    removeTrackedPass(completed.targetUniqueId);
                }
                syncPhase = WatchWalletSyncCodec.SyncPhase.SYNCED;
                lastErrorCode = null;
                activeTransferUniqueId = null;
                activeTransferProgressPct = 100;
                bumpRevision(nowWallMs);
                return new StepOutput(
                        List.of(),
                        completed.requestId != null
                                ? List.of(new CompletedRequest(completed.requestId, true, null))
                                : List.of(),
                        true);
            } else {
                String errorCode = msg.fullPassRequired()
                        ? "FULL_PASS_REQUIRED"
                        : "WATCH_REJECTED_CHANGE";
                syncPhase = WatchWalletSyncCodec.SyncPhase.ERROR;
                lastErrorCode = errorCode;
                activeTransferUniqueId = null;
                activeTransferProgressPct = 0;
                bumpRevision(nowWallMs);
                return new StepOutput(
                        List.of(),
                        completed.requestId != null
                                ? List.of(new CompletedRequest(completed.requestId, false, errorCode))
                                : List.of(),
                        true);
            }
        } finally {
            completed.close();
        }
    }

    private static final class ReassembledPassData implements AutoCloseable {
        final StepOutput earlyReturn;
        final byte[] passData;

        private ReassembledPassData(StepOutput earlyReturn, byte[] passData) {
            this.earlyReturn = earlyReturn;
            this.passData = passData;
        }

        static ReassembledPassData stop(StepOutput output) {
            return new ReassembledPassData(output, null);
        }

        static ReassembledPassData ready(byte[] passData) {
            return new ReassembledPassData(null, passData);
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(passData);
        }
    }

    private ReassembledPassData reassembleInboundPassData(
            WatchWalletSyncCodec.PassSyncStateChange msg,
            long nowMonoMs) {
        if (msg.passSegmentTotal == null || msg.passSegmentTotal.intValue() <= 1) {
            return ReassembledPassData.ready(msg.passData());
        }
        int total = msg.passSegmentTotal.intValue();
        if (msg.passSegmentIndex == null
                || msg.passSegmentIndex.intValue() < 0
                || msg.passSegmentIndex.intValue() >= total
                || total > MAX_INBOUND_SEGMENTS) {
            clearIncomingSegments();
            return ReassembledPassData.stop(rejectInboundChange(msg.changeUuid));
        }
        int idx = msg.passSegmentIndex.intValue();
        if (idx == 0) {
            clearIncomingSegments();
            incomingSegments = new IncomingSegmentBuffer(
                    msg.changeUuid, msg.uniqueId, msg.changeType, total, nowMonoMs);
        } else if (incomingSegments == null
                || !incomingSegments.changeUuid.equals(msg.changeUuid)
                || !incomingSegments.uniqueId.equals(msg.uniqueId)
                || incomingSegments.changeType != msg.changeType
                || incomingSegments.segmentTotal != total
                || incomingSegments.nextExpectedIndex != idx) {
            clearIncomingSegments();
            return ReassembledPassData.stop(rejectInboundChange(msg.changeUuid));
        }
        byte[] segBytes = msg.passData();
        try {
            if (segBytes != null && segBytes.length > 0) {
                if (segBytes.length > MAX_REASSEMBLED_PASS_BYTES - incomingSegments.totalBytes) {
                    clearIncomingSegments();
                    return ReassembledPassData.stop(rejectInboundChange(msg.changeUuid));
                }
                incomingSegments.append(segBytes);
            }
        } finally {
            BridgeCodecSupport.wipe(segBytes);
        }
        incomingSegments.nextExpectedIndex = idx + 1;
        incomingSegments.lastSegmentMonoMs = nowMonoMs;
        if (idx < total - 1) {
            // Await remaining segments; watchOS applies using final segment metadata.
            return ReassembledPassData.stop(StepOutput.empty());
        }
        try {
            return ReassembledPassData.ready(incomingSegments.assemble());
        } finally {
            clearIncomingSegments();
        }
    }

    private StepOutput handleInboundStateChange(byte[] payload, long nowMonoMs, long nowWallMs) {
        try (WatchWalletSyncCodec.PassSyncStateChange msg =
                     WatchWalletSyncCodec.decodePassSyncStateChange(payload);
             ReassembledPassData reassembled = reassembleInboundPassData(msg, nowMonoMs)) {
            if (reassembled.earlyReturn != null) {
                return reassembled.earlyReturn;
            }
            byte[] effectivePassData = reassembled.passData;

            // If reconciled and Watch's base hash diverges from ours, reply with Type 42.
            if (reconciled) {
                byte[] expected = currentSyncStateHash();
                byte[] peerBase = msg.lastKnownReconciledHash();
                boolean hashMatches;
                try {
                    hashMatches = (expected == null)
                            ? (peerBase == null || peerBase.length == 0)
                            : (peerBase != null && Arrays.equals(expected, peerBase));
                } finally {
                    BridgeCodecSupport.wipe(expected);
                    BridgeCodecSupport.wipe(peerBase);
                }
                if (!hashMatches) {
                    return sendReconciledUnrecognizedReply(msg.lastKnownReconciledHash());
                }
            }

            if (msg.changeType == WatchWalletSyncCodec.CHANGE_TYPE_REMOVE) {
                removeTrackedPass(msg.uniqueId);
                bumpRevision(nowWallMs);
                return acceptInboundChange(msg.changeUuid, true);
            }

            // ADD or UPDATE from Watch.
            boolean alreadyTracked = reconciledPasses.containsKey(msg.uniqueId);
            if (!alreadyTracked && reconciledPasses.size() >= WatchWalletSyncCodec.MAX_PASSES) {
                return rejectInboundChange(msg.changeUuid);
            }
            WatchWalletSyncCodec.PassItem uiSummary = existingUiSummary(msg.uniqueId);
            // Gracefully skip UI summary for non-canonical Watch uniqueIDs without aborting.
            if (WatchWalletSyncCodec.isValidCanonicalUniqueId(msg.uniqueId)
                    && effectivePassData != null
                    && effectivePassData.length > 0) {
                try (WatchWalletPassPackage.WireSyncInput parsed =
                             WatchWalletPassPackage.parseBytes(effectivePassData)) {
                    if (msg.uniqueId.equals(parsed.uniqueId())) {
                        uiSummary = parsed.summary().toPassItem(WatchWalletSyncCodec.SOURCE_WATCH);
                    }
                } catch (WatchWalletPassPackage.ValidationException ignoredNonStandard) {
                    // Keep existing UI summary (or omit from UI) without tearing down sync.
                }
            }
            if (msg.syncStateItem != null) {
                putTrackedPass(msg.uniqueId, msg.syncStateItem.copy(), uiSummary);
            } else if (uiSummary != null && alreadyTracked) {
                TrackedPass prev = reconciledPasses.get(msg.uniqueId);
                if (prev != null) {
                    putTrackedPass(msg.uniqueId, prev.syncStateItem.copy(), uiSummary);
                }
            }
            bumpRevision(nowWallMs);
            return acceptInboundChange(msg.changeUuid, true);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private StepOutput resumeAfterReconciled(long nowWallMs, List<OutboundMessage> prefixOutbound) {
        List<OutboundMessage> outbound = new ArrayList<>(prefixOutbound);
        List<CompletedRequest> completed = new ArrayList<>();
        if (activeOp != null && activeOp.awaitingReconcile) {
            if (activeOp.kind == OpKind.SYNC) {
                ActiveOp done = activeOp;
                activeOp = null;
                done.close();
                if (done.requestId != null) {
                    completed.add(new CompletedRequest(done.requestId, true, null));
                }
                syncPhase = WatchWalletSyncCodec.SyncPhase.SYNCED;
                lastErrorCode = null;
                activeTransferUniqueId = null;
                activeTransferProgressPct = 0;
            } else if (activeOp.kind == OpKind.ADD) {
                activeOp.awaitingReconcile = false;
                activeOp.changeType = reconciledPasses.containsKey(activeOp.targetUniqueId)
                        ? WatchWalletSyncCodec.CHANGE_TYPE_UPDATE
                        : WatchWalletSyncCodec.CHANGE_TYPE_ADD;
                outbound.addAll(prepareOutboundAddSegments(activeOp));
                syncPhase = WatchWalletSyncCodec.SyncPhase.PUSHING;
                activeTransferProgressPct = 50;
            } else if (activeOp.kind == OpKind.REMOVE) {
                activeOp.awaitingReconcile = false;
                outbound.add(prepareOutboundRemoveMessage(activeOp));
                syncPhase = WatchWalletSyncCodec.SyncPhase.REMOVING;
            }
        } else if (activeOp == null && syncPhase != WatchWalletSyncCodec.SyncPhase.ERROR) {
            syncPhase = WatchWalletSyncCodec.SyncPhase.SYNCED;
        }
        bumpRevision(nowWallMs);
        return new StepOutput(outbound, completed, true);
    }

    private List<OutboundMessage> prepareOutboundAddSegments(ActiveOp op) {
        UUID changeUuid = nextRandomUuid();
        op.changeUuid = changeUuid;
        byte[] reconciledHash = currentSyncStateHash();
        byte[] rawPass = op.addInput.rawPassBytes();
        WatchWalletSyncCodec.PassSyncStateItem stateItem = op.addInput.toSyncStateItem();
        try {
            if (rawPass.length <= SEGMENT_BYTES) {
                byte[] encoded;
                try (WatchWalletSyncCodec.PassSyncStateChange change =
                             new WatchWalletSyncCodec.PassSyncStateChange(
                                     changeUuid,
                                     reconciledHash,
                                     Integer.valueOf(syncStateVersion),
                                     op.changeType,
                                     op.targetUniqueId,
                                     stateItem,
                                     rawPass,
                                     null,
                                     null,
                                     null)) {
                    encoded = WatchWalletSyncCodec.encodePassSyncStateChange(change);
                }
                OutboundMessage msg = new OutboundMessage(
                        WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, encoded);
                Arrays.fill(encoded, (byte) 0);
                return List.of(msg);
            }

            // Full-metadata 1 MiB segmentation: EVERY segment 0..N-1 repeats ALL metadata fields!
            int totalSegments = (rawPass.length + SEGMENT_BYTES - 1) / SEGMENT_BYTES;
            List<OutboundMessage> segments = new ArrayList<>(totalSegments);
            for (int idx = 0; idx < totalSegments; idx++) {
                int start = idx * SEGMENT_BYTES;
                int end = Math.min(rawPass.length, start + SEGMENT_BYTES);
                byte[] chunk = Arrays.copyOfRange(rawPass, start, end);
                byte[] encoded = null;
                try (WatchWalletSyncCodec.PassSyncStateChange change =
                             new WatchWalletSyncCodec.PassSyncStateChange(
                                     changeUuid,
                                     reconciledHash,
                                     Integer.valueOf(syncStateVersion),
                                     op.changeType,
                                     op.targetUniqueId,
                                     stateItem,
                                     chunk,
                                     Integer.valueOf(idx),
                                     Integer.valueOf(totalSegments),
                                     null)) {
                    encoded = WatchWalletSyncCodec.encodePassSyncStateChange(change);
                    segments.add(new OutboundMessage(
                            WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, encoded));
                } finally {
                    Arrays.fill(chunk, (byte) 0);
                    if (encoded != null) Arrays.fill(encoded, (byte) 0);
                }
            }
            return segments;
        } finally {
            stateItem.close();
            Arrays.fill(rawPass, (byte) 0);
            if (reconciledHash != null) Arrays.fill(reconciledHash, (byte) 0);
        }
    }

    private OutboundMessage prepareOutboundRemoveMessage(ActiveOp op) {
        UUID changeUuid = nextRandomUuid();
        op.changeUuid = changeUuid;
        byte[] reconciledHash = currentSyncStateHash();
        byte[] encoded = null;
        try (WatchWalletSyncCodec.PassSyncStateChange change =
                     new WatchWalletSyncCodec.PassSyncStateChange(
                             changeUuid,
                             reconciledHash,
                             Integer.valueOf(syncStateVersion),
                             WatchWalletSyncCodec.CHANGE_TYPE_REMOVE,
                             op.targetUniqueId,
                             null,
                             null,
                             null,
                             null,
                             null)) {
            encoded = WatchWalletSyncCodec.encodePassSyncStateChange(change);
            return new OutboundMessage(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, encoded);
        } finally {
            if (reconciledHash != null) Arrays.fill(reconciledHash, (byte) 0);
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
        }
    }

    private OutboundMessage buildProposedReconciledStateMessage() {
        lastProposedEmpty = reconciledPasses.isEmpty();
        try (WatchWalletSyncCodec.PassSyncState state = buildCurrentPassSyncState();
             WatchWalletSyncCodec.PassSyncProposedReconciledState proposed =
                     new WatchWalletSyncCodec.PassSyncProposedReconciledState(state)) {
            byte[] encoded = WatchWalletSyncCodec.encodePassSyncProposedReconciledState(proposed);
            try {
                return new OutboundMessage(
                        WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE, encoded);
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    private StepOutput sendReconciledUnrecognizedReply(byte[] unrecognizedHash) {
        try (WatchWalletSyncCodec.PassSyncState library = buildCurrentPassSyncState();
             WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized reply =
                     new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(
                             unrecognizedHash, library, Integer.valueOf(syncStateVersion))) {
            byte[] encoded = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(reply);
            try {
                return new StepOutput(
                        List.of(new OutboundMessage(
                                WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED, encoded)),
                        List.of(),
                        false);
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            if (unrecognizedHash != null) Arrays.fill(unrecognizedHash, (byte) 0);
        }
    }

    private WatchWalletSyncCodec.PassSyncState buildCurrentPassSyncState() {
        List<WatchWalletSyncCodec.PassSyncStateItem> items = new ArrayList<>(reconciledPasses.size());
        for (TrackedPass tracked : reconciledPasses.values()) {
            items.add(tracked.syncStateItem);
        }
        return new WatchWalletSyncCodec.PassSyncState(items, Integer.valueOf(syncStateVersion));
    }

    private void adoptSyncState(WatchWalletSyncCodec.PassSyncState incoming) {
        if (incoming.version() != null) {
            int version = incoming.version().intValue();
            if (version >= 0 && version <= WatchWalletSyncCodec.MAX_SYNC_STATE_VERSION) {
                syncStateVersion = version;
            }
        }
        Map<String, WatchWalletSyncCodec.PassItem> priorSummaries = new LinkedHashMap<>();
        for (Map.Entry<String, TrackedPass> entry : reconciledPasses.entrySet()) {
            if (entry.getValue().uiSummary != null) {
                priorSummaries.put(entry.getKey(), entry.getValue().uiSummary);
            }
        }
        clearReconciledPasses();
        for (WatchWalletSyncCodec.PassSyncStateItem item : incoming.items()) {
            String uniqueId;
            try {
                uniqueId = item.computeUniqueId();
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            if (!WatchWalletSyncCodec.isSafeWireUniqueId(uniqueId)) {
                continue;
            }
            WatchWalletSyncCodec.PassItem summary =
                    WatchWalletSyncCodec.isValidCanonicalUniqueId(uniqueId)
                            ? priorSummaries.get(uniqueId) : null;
            putTrackedPass(uniqueId, item.copy(), summary);
        }
    }

    private StepOutput acceptInboundChange(UUID changeUuid, boolean snapshotChanged) {
        byte[] encoded = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                new WatchWalletSyncCodec.PassSyncStateChangeProcessed(changeUuid, true, false));
        try {
            return new StepOutput(
                    List.of(new OutboundMessage(
                            WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED, encoded)),
                    List.of(),
                    snapshotChanged);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    private StepOutput rejectInboundChange(UUID changeUuid) {
        byte[] encoded = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                new WatchWalletSyncCodec.PassSyncStateChangeProcessed(changeUuid, false, false));
        try {
            return new StepOutput(
                    List.of(new OutboundMessage(
                            WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED, encoded)),
                    List.of(),
                    false);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    private StepOutput failActiveOp(String errorCode, long nowWallMs) {
        ActiveOp failed = activeOp;
        activeOp = null;
        UUID reqId = failed != null ? failed.requestId : null;
        if (failed != null) {
            failed.close();
        }
        syncPhase = WatchWalletSyncCodec.SyncPhase.ERROR;
        lastErrorCode = errorCode;
        activeTransferUniqueId = null;
        activeTransferProgressPct = 0;
        bumpRevision(nowWallMs);
        return new StepOutput(
                List.of(),
                reqId != null ? List.of(new CompletedRequest(reqId, false, errorCode)) : List.of(),
                true);
    }

    private void putTrackedPass(
            String uniqueId,
            WatchWalletSyncCodec.PassSyncStateItem item,
            WatchWalletSyncCodec.PassItem summary) {
        TrackedPass prev = reconciledPasses.put(uniqueId, new TrackedPass(uniqueId, item, summary));
        if (prev != null) {
            prev.close();
        }
        lastProposedEmpty = false;
    }

    private void removeTrackedPass(String uniqueId) {
        TrackedPass removed = reconciledPasses.remove(uniqueId);
        if (removed != null) {
            removed.close();
        }
    }

    private void clearReconciledPasses() {
        for (TrackedPass tracked : reconciledPasses.values()) {
            tracked.close();
        }
        reconciledPasses.clear();
    }

    private WatchWalletSyncCodec.PassItem existingUiSummary(String uniqueId) {
        TrackedPass existing = reconciledPasses.get(uniqueId);
        return existing != null ? existing.uiSummary : null;
    }

    private void clearIncomingSegments() {
        if (incomingSegments != null) {
            incomingSegments.reset();
            incomingSegments = null;
        }
    }

    private UUID nextRandomUuid() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        bytes[6] = (byte) ((bytes[6] & 0x0F) | 0x40);
        bytes[8] = (byte) ((bytes[8] & 0x3F) | 0x80);
        try {
            return WatchWalletSyncCodec.bytesToUuid(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private void bumpRevision(long nowWallMs) {
        revision++;
        updatedAtMs = BridgeCodecSupport.clampEpochMs(nowWallMs);
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("WatchWalletSyncSession is closed");
        }
    }
}
