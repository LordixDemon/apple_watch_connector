package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Stateful provisioning-profiles manager ({@code T=6/7} install, {@code T=8/9} fetch,
 * {@code T=12/13} remove) over {@code com.apple.private.alloy.appsyncconduit.v2}
 * ({@code Urgent-C}, {@code ttl=120s}, {@code expectReply=true}) bound to one
 * {@code (pairId, epoch)} session.
 */
final class AppConduitProfileSession {
    private static final int MAX_PENDING_RPCS = 32;
    private static final long PENDING_RPC_TTL_MS = 180_000L;

    enum RpcKind {
        FETCH_PROFILES,
        INSTALL_PROFILE,
        REMOVE_PROFILE
    }

    static final class OutboundFrame {
        private final byte[] payload;
        final RpcKind kind;
        final UUID requestId;
        final String targetProfileUuid;

        OutboundFrame(byte[] payload, RpcKind kind, UUID requestId, String targetProfileUuid) {
            this.payload = Objects.requireNonNull(payload, "Missing payload").clone();
            this.kind = Objects.requireNonNull(kind, "Missing kind");
            this.requestId = requestId;
            this.targetProfileUuid = targetProfileUuid;
        }

        byte[] payload() {
            return payload.clone();
        }

        long ttlSeconds() {
            return AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS;
        }

        void destroy() {
            Arrays.fill(payload, (byte) 0);
        }
    }

    record CompletedRequest(UUID requestId, boolean success) {
        CompletedRequest {
            Objects.requireNonNull(requestId, "Missing requestId");
        }
    }

    record ReceiveResult(
            List<OutboundFrame> followUps,
            boolean snapshotChanged,
            List<CompletedRequest> completedRequests) {
        ReceiveResult {
            followUps = followUps == null ? List.of() : List.copyOf(followUps);
            completedRequests = completedRequests == null ? List.of() : List.copyOf(completedRequests);
        }

        void destroy() {
            for (OutboundFrame frame : followUps) {
                frame.destroy();
            }
        }
    }

    private static final class PendingRpc {
        final RpcKind kind;
        final String messageUuid;
        final String targetProfileUuid;
        final List<UUID> waiterRequestIds = new ArrayList<>();
        final long sentAtMs;

        PendingRpc(RpcKind kind, String messageUuid, String targetProfileUuid, UUID requestId, long sentAtMs) {
            this.kind = kind;
            this.messageUuid = messageUuid;
            this.targetProfileUuid = targetProfileUuid;
            if (requestId != null) {
                this.waiterRequestIds.add(requestId);
            }
            this.sentAtMs = sentAtMs;
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private long revision;
    private long observedAt;
    private final LinkedHashMap<String, WatchAppInstallCodec.ProvisioningProfileSummary> profiles =
            new LinkedHashMap<>();
    private final LinkedHashMap<String, PendingRpc> pendingRpcs = new LinkedHashMap<>();
    private WatchAppInstallCodec.ProfilesError lastError;

    AppConduitProfileSession(UUID pairId, UUID epoch) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
    }

    UUID pairId() {
        return pairId;
    }

    UUID epoch() {
        return epoch;
    }

    OutboundFrame prepareFetch(UUID requestId, long nowMs) {
        pruneExpired(nowMs);
        byte[] payload = AppSyncConduitCodec.encodeFetchProfiles(null);
        try {
            return new OutboundFrame(payload, RpcKind.FETCH_PROFILES, requestId, null);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    OutboundFrame prepareInstall(byte[] profileBytes, UUID requestId, long nowMonoMs, long nowWallMs) {
        pruneExpired(nowMonoMs);
        // Validate CMS XML structure before transmitting to Watch.
        WatchAppInstallCodec.ProfileInspection inspection =
                WatchAppInstallCodec.inspectMobileProvision(profileBytes, null, nowWallMs);
        byte[] payload = AppSyncConduitCodec.encodeInstallProfile(profileBytes);
        try {
            return new OutboundFrame(payload, RpcKind.INSTALL_PROFILE, requestId, inspection.summary().uuid());
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    OutboundFrame prepareRemove(String profileUuid, UUID requestId, long nowMs) {
        pruneExpired(nowMs);
        if (!AppSyncConduitCodec.validProfileUuid(profileUuid)) {
            throw new IllegalArgumentException("Invalid profile UUID");
        }
        byte[] payload = AppSyncConduitCodec.encodeRemoveProfile(profileUuid);
        try {
            return new OutboundFrame(payload, RpcKind.REMOVE_PROFILE, requestId, profileUuid);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    void registerSent(OutboundFrame frame, String messageUuid, long nowMs) {
        pruneExpired(nowMs);
        if (frame == null || messageUuid == null || messageUuid.isEmpty()) {
            return;
        }
        String key = messageUuid.toUpperCase(Locale.ROOT);
        while (pendingRpcs.size() >= MAX_PENDING_RPCS) {
            Iterator<String> it = pendingRpcs.keySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
        pendingRpcs.put(key, new PendingRpc(
                frame.kind, messageUuid, frame.targetProfileUuid, frame.requestId, nowMs));
    }

    ReceiveResult receive(byte[] payload, String peerResponseIdentifier, long nowMonoMs, long nowWallMs) {
        pruneExpired(nowMonoMs);
        int msgType = AppSyncConduitCodec.peekMessageType(payload);
        PendingRpc matched = peerResponseIdentifier != null && !peerResponseIdentifier.isEmpty()
                ? pendingRpcs.remove(peerResponseIdentifier.toUpperCase(Locale.ROOT))
                : null;
        List<OutboundFrame> followUps = new ArrayList<>();
        List<CompletedRequest> completed = new ArrayList<>();
        boolean changed = false;

        try {
            if (msgType == AppSyncConduitCodec.TYPE_INSTALL_PROFILE_RESPONSE) {
                AppSyncConduitCodec.InstallProfileResponse resp =
                        AppSyncConduitCodec.decodeInstallProfileResponse(payload);
                boolean ok = resp.isSuccess();
                completeWaiters(matched, ok, completed);
                if (ok) {
                    lastError = null;
                    followUps.add(prepareFetch(null, nowMonoMs));
                } else {
                    lastError = new WatchAppInstallCodec.ProfilesError(
                            "install",
                            resp.errorCode() != null ? resp.errorCode() : -1L,
                            resp.misErrorCode());
                }
                changed = true;
            } else if (msgType == AppSyncConduitCodec.TYPE_FETCH_PROFILES_RESPONSE) {
                AppSyncConduitCodec.FetchProfilesResponse resp =
                        AppSyncConduitCodec.decodeFetchProfilesResponse(payload, nowWallMs);
                boolean ok = resp.isSuccess();
                completeWaiters(matched, ok, completed);
                if (ok) {
                    profiles.clear();
                    for (WatchAppInstallCodec.ProvisioningProfileSummary summary : resp.profiles()) {
                        if (profiles.size() >= WatchAppInstallCodec.MAX_PROFILES) {
                            break;
                        }
                        profiles.put(summary.uuid().toUpperCase(Locale.ROOT), summary);
                    }
                    lastError = null;
                } else {
                    lastError = new WatchAppInstallCodec.ProfilesError(
                            "fetch",
                            resp.misErrorCode() != null ? resp.misErrorCode() : -1L,
                            resp.misErrorCode());
                }
                changed = true;
            } else if (msgType == AppSyncConduitCodec.TYPE_REMOVE_PROFILE_RESPONSE) {
                AppSyncConduitCodec.RemoveProfileResponse resp =
                        AppSyncConduitCodec.decodeRemoveProfileResponse(payload);
                boolean ok = resp.isSuccess();
                completeWaiters(matched, ok, completed);
                if (ok) {
                    if (matched != null && matched.targetProfileUuid != null) {
                        profiles.remove(matched.targetProfileUuid.toUpperCase(Locale.ROOT));
                    }
                    lastError = null;
                    followUps.add(prepareFetch(null, nowMonoMs));
                } else {
                    lastError = new WatchAppInstallCodec.ProfilesError(
                            "remove",
                            resp.errorCode() != null ? resp.errorCode() : -1L,
                            resp.misErrorCode());
                }
                changed = true;
            }

            if (changed) {
                revision++;
                long safeNow = Math.max(0L, Math.min(nowWallMs, WatchAppInstallCodec.MAX_EPOCH_MS));
                if (safeNow > observedAt) {
                    observedAt = safeNow;
                }
            }
            return new ReceiveResult(followUps, changed, completed);
        } catch (RuntimeException failure) {
            for (OutboundFrame frame : followUps) {
                frame.destroy();
            }
            throw failure;
        }
    }

    WatchAppInstallCodec.ProfilesSnapshot snapshot() {
        return new WatchAppInstallCodec.ProfilesSnapshot(
                WatchAppInstallCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAt,
                true,
                new ArrayList<>(profiles.values()),
                lastError);
    }

    private static void completeWaiters(PendingRpc matched, boolean success, List<CompletedRequest> completed) {
        if (matched == null) {
            return;
        }
        for (UUID reqId : matched.waiterRequestIds) {
            completed.add(new CompletedRequest(reqId, success));
        }
    }

    private void pruneExpired(long nowMs) {
        Iterator<Map.Entry<String, PendingRpc>> it = pendingRpcs.entrySet().iterator();
        while (it.hasNext()) {
            PendingRpc rpc = it.next().getValue();
            if (nowMs - rpc.sentAtMs >= PENDING_RPC_TTL_MS) {
                it.remove();
            }
        }
    }
}
