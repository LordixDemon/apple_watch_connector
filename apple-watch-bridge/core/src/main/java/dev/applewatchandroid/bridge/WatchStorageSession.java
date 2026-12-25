package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Stateful Phase M2 Watch Storage usage and cache-purge correlation session bound to
 * one {@code (pairId, epoch)} operational transport.
 *
 * <p>Uses monotonic {@code elapsedMs} strictly for the 180s {@link PendingRpc} TTL window
 * and wall-clock {@code wallClockMs} (clamped monotonically) strictly for
 * {@link WatchStorageCodec.Snapshot#observedAt()}.</p>
 */
final class WatchStorageSession {
    static final int MAX_PENDING_RPCS = 32;
    static final long PENDING_RPC_TTL_MS = 180_000L;

    enum Kind {
        USAGE_REQUEST,
        PURGE_BUNDLE
    }

    record CompletedRequest(UUID requestId, boolean success) {
        CompletedRequest {
            Objects.requireNonNull(requestId, "Missing requestId");
        }
    }

    record RefreshPlan(boolean shouldSend, String coalescedMessageUuid) {
    }

    record ReceiveResult(
            boolean snapshotChanged,
            List<CompletedRequest> completedRequests,
            boolean followUpRefresh) {
        ReceiveResult {
            completedRequests = completedRequests == null ? List.of() : List.copyOf(completedRequests);
        }
    }

    private static final class PendingRpc {
        final Kind kind;
        final String messageUuid;
        final String targetBundleId;
        final List<UUID> waiterRequestIds;
        final long sentElapsedMs;

        PendingRpc(
                Kind kind,
                String messageUuid,
                String targetBundleId,
                UUID initialRequestId,
                long sentElapsedMs) {
            this.kind = kind;
            this.messageUuid = messageUuid;
            this.targetBundleId = targetBundleId;
            this.waiterRequestIds = new ArrayList<>();
            if (initialRequestId != null) {
                this.waiterRequestIds.add(initialRequestId);
            }
            this.sentElapsedMs = sentElapsedMs;
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private long revision;
    private long observedAtMs;
    private WatchStorageCodec.UsageResponse latestUsage;
    private WatchStorageCodec.PurgeError lastPurgeError;
    private final LinkedHashMap<String, PendingRpc> pendingRpcs = new LinkedHashMap<>();

    WatchStorageSession(UUID pairId, UUID epoch) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
    }

    UUID pairId() {
        return pairId;
    }

    UUID epoch() {
        return epoch;
    }

    boolean hasLiveSnapshot() {
        return latestUsage != null;
    }

    /**
     * Plans a storage refresh without mutating pending state when a fresh send is needed.
     * When a {@code USAGE_REQUEST} is already in flight, attaches non-null {@code requestId}
     * to its waiter list and returns {@code shouldSend=false}.
     */
    RefreshPlan prepareRefresh(UUID requestId, long elapsedMs) {
        pruneExpired(elapsedMs);
        PendingRpc existing = findInFlight(Kind.USAGE_REQUEST);
        if (existing != null) {
            if (requestId != null && !existing.waiterRequestIds.contains(requestId)) {
                existing.waiterRequestIds.add(requestId);
            }
            return new RefreshPlan(false, existing.messageUuid);
        }
        return new RefreshPlan(true, null);
    }

    /**
     * Strictly fail-closed, non-mutating preparation of a cache purge request.
     * Requires a live observed snapshot confirming {@code canPurge(bundleId)} and no
     * concurrent in-flight purge for the same {@code bundleId}.
     */
    byte[] preparePurge(String bundleId, long elapsedMs) {
        pruneExpired(elapsedMs);
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid Watch storage bundle identifier");
        }
        WatchStorageCodec.Snapshot current = snapshot();
        if (current == null || !current.canPurge(bundleId)) {
            throw new IllegalArgumentException("Watch app cache is not confirmed purgeable");
        }
        if (hasInFlightPurge(bundleId)) {
            throw new IllegalArgumentException("Watch app cache purge already in flight");
        }
        return WatchStorageCodec.encodePurgeBundleRequest(bundleId);
    }

    /**
     * Registers a successfully transmitted NSS storage request. Must be called ONLY AFTER
     * outbound IDS processing succeeds so failed sends never leave orphaned pending entries.
     */
    void registerSent(
            Kind kind,
            String messageUuid,
            UUID requestId,
            String targetBundleId,
            long elapsedMs) {
        pruneExpired(elapsedMs);
        if (kind == null || messageUuid == null || messageUuid.isEmpty()) {
            throw new IllegalArgumentException("Invalid NSS storage sent metadata");
        }
        if (kind == Kind.PURGE_BUNDLE && !AppSyncConduitCodec.validBundleId(targetBundleId)) {
            throw new IllegalArgumentException("Invalid NSS storage purge target");
        }
        String key = normalizeUuidKey(messageUuid);
        if (!pendingRpcs.containsKey(key) && pendingRpcs.size() >= MAX_PENDING_RPCS) {
            Iterator<String> it = pendingRpcs.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        pendingRpcs.put(key, new PendingRpc(kind, messageUuid, targetBundleId, requestId, elapsedMs));
    }

    ReceiveResult receiveUsageResponse(
            byte[] payload,
            String peerResponseIdentifier,
            long elapsedMs,
            long wallClockMs) {
        pruneExpired(elapsedMs);
        if (peerResponseIdentifier == null || peerResponseIdentifier.isEmpty()) {
            return new ReceiveResult(false, List.of(), false);
        }
        String key = normalizeUuidKey(peerResponseIdentifier);
        PendingRpc matched = pendingRpcs.get(key);
        if (matched == null || matched.kind != Kind.USAGE_REQUEST) {
            return new ReceiveResult(false, List.of(), false);
        }
        WatchStorageCodec.UsageResponse decoded = WatchStorageCodec.decodeUsageResponse(payload);
        pendingRpcs.remove(key);
        latestUsage = decoded;
        lastPurgeError = null;
        revision++;
        advanceObservedAt(wallClockMs);
        List<CompletedRequest> completed = new ArrayList<>(matched.waiterRequestIds.size());
        for (UUID reqId : matched.waiterRequestIds) {
            completed.add(new CompletedRequest(reqId, true));
        }
        return new ReceiveResult(true, completed, false);
    }

    ReceiveResult receivePurgeResponse(
            byte[] payload,
            String peerResponseIdentifier,
            long elapsedMs,
            long wallClockMs) {
        pruneExpired(elapsedMs);
        if (peerResponseIdentifier == null || peerResponseIdentifier.isEmpty()) {
            return new ReceiveResult(false, List.of(), false);
        }
        String key = normalizeUuidKey(peerResponseIdentifier);
        PendingRpc matched = pendingRpcs.get(key);
        if (matched == null || matched.kind != Kind.PURGE_BUNDLE) {
            return new ReceiveResult(false, List.of(), false);
        }
        WatchStorageCodec.PurgeBundleResponse decoded = WatchStorageCodec.decodePurgeBundleResponse(payload);
        pendingRpcs.remove(key);
        List<CompletedRequest> completed = new ArrayList<>(matched.waiterRequestIds.size());
        for (UUID reqId : matched.waiterRequestIds) {
            completed.add(new CompletedRequest(reqId, decoded.succeeded()));
        }
        if (decoded.succeeded()) {
            boolean errorCleared = lastPurgeError != null;
            lastPurgeError = null;
            boolean snapshotChanged = errorCleared && latestUsage != null;
            if (snapshotChanged) {
                revision++;
                advanceObservedAt(wallClockMs);
            }
            return new ReceiveResult(snapshotChanged, completed, true);
        }
        lastPurgeError = decoded.toPurgeError(matched.targetBundleId);
        boolean snapshotChanged = latestUsage != null;
        if (snapshotChanged) {
            revision++;
            advanceObservedAt(wallClockMs);
        }
        return new ReceiveResult(snapshotChanged, completed, false);
    }

    WatchStorageCodec.Snapshot snapshot() {
        if (latestUsage == null) {
            return null;
        }
        return new WatchStorageCodec.Snapshot(
                WatchStorageCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAtMs,
                latestUsage.capacityBytes(),
                latestUsage.usedBytes(),
                latestUsage.availableBytes(),
                latestUsage.usageTimeSeconds(),
                latestUsage.standbyTimeSeconds(),
                latestUsage.trusted(),
                latestUsage.partiallyCharged(),
                latestUsage.categories(),
                latestUsage.apps(),
                lastPurgeError);
    }

    private PendingRpc findInFlight(Kind kind) {
        for (PendingRpc rpc : pendingRpcs.values()) {
            if (rpc.kind == kind) {
                return rpc;
            }
        }
        return null;
    }

    private boolean hasInFlightPurge(String bundleId) {
        for (PendingRpc rpc : pendingRpcs.values()) {
            if (rpc.kind == Kind.PURGE_BUNDLE && bundleId.equals(rpc.targetBundleId)) {
                return true;
            }
        }
        return false;
    }

    private void pruneExpired(long elapsedMs) {
        Iterator<Map.Entry<String, PendingRpc>> it = pendingRpcs.entrySet().iterator();
        while (it.hasNext()) {
            PendingRpc rpc = it.next().getValue();
            if (elapsedMs - rpc.sentElapsedMs >= PENDING_RPC_TTL_MS) {
                it.remove();
            }
        }
    }

    private void advanceObservedAt(long wallClockMs) {
        long safe = Math.max(0L, Math.min(wallClockMs, WatchStorageCodec.MAX_EPOCH_MS));
        if (safe > observedAtMs) {
            observedAtMs = safe;
        }
    }

    private static String normalizeUuidKey(String uuid) {
        return uuid.toUpperCase(Locale.ROOT);
    }
}
