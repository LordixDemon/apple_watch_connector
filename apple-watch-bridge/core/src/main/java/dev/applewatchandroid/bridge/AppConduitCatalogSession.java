package dev.applewatchandroid.bridge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Stateful Phase M1 AppConduit catalog, removability, uninstall, and built-in system
 * app reinstall state machine bound to one {@code (pairId, epoch)} session.
 */
final class AppConduitCatalogSession {
    private static final int MAX_PENDING_RPCS = 64;
    private static final long PENDING_RPC_TTL_MS = 180_000L;
    static final long REMOVABILITY_RPC_TTL_MS = 120_000L;
    private static final long AUXILIARY_FETCH_COOLDOWN_MS = 5_000L;

    enum RpcKind {
        REUNION_SYNC,
        FETCH_APP_INFO,
        FETCH_BUNDLE_IDS,
        FETCH_AVAILABLE_SYSTEM_APPS,
        FETCH_REMOVABILITY,
        UNINSTALL,
        INSTALL_SYSTEM_APP
    }

    static final class OutboundFrame {
        private final boolean urgent;
        private final byte[] payload;
        private final long ttlSeconds;
        private final boolean expectReply;
        private final RpcKind kind;
        private final UUID requestId;
        private final String targetBundleId;
        private final List<String> targetBundleIds;

        OutboundFrame(
                boolean urgent,
                byte[] payload,
                long ttlSeconds,
                boolean expectReply,
                RpcKind kind,
                UUID requestId,
                String targetBundleId) {
            this(urgent, payload, ttlSeconds, expectReply, kind, requestId, targetBundleId, List.of());
        }

        OutboundFrame(
                boolean urgent,
                byte[] payload,
                long ttlSeconds,
                boolean expectReply,
                RpcKind kind,
                UUID requestId,
                String targetBundleId,
                List<String> targetBundleIds) {
            this.kind = Objects.requireNonNull(kind, "Missing RpcKind");
            this.urgent = urgent;
            this.ttlSeconds = ttlSeconds;
            this.expectReply = expectReply;
            this.requestId = requestId;
            this.targetBundleId = targetBundleId;
            this.targetBundleIds = targetBundleIds == null ? List.of() : List.copyOf(targetBundleIds);
            this.payload = Objects.requireNonNull(payload, "Missing payload").clone();
        }

        boolean urgent() {
            return urgent;
        }

        byte[] payload() {
            return payload.clone();
        }

        long ttlSeconds() {
            return ttlSeconds;
        }

        boolean expectReply() {
            return expectReply;
        }

        RpcKind kind() {
            return kind;
        }

        UUID requestId() {
            return requestId;
        }

        String targetBundleId() {
            return targetBundleId;
        }

        List<String> targetBundleIds() {
            return targetBundleIds;
        }

        void destroy() {
            Arrays.fill(payload, (byte) 0);
        }

        @Override
        public String toString() {
            return "OutboundFrame[kind=" + kind + ", urgent=" + urgent + ", bytes=" + payload.length + "]";
        }
    }

    record CompletedRequest(UUID requestId, boolean success) {
        CompletedRequest {
            Objects.requireNonNull(requestId, "Missing requestId");
        }
    }

    record RefreshPlan(List<OutboundFrame> frames, String coalescedMessageUuid) {
        RefreshPlan {
            frames = frames == null ? List.of() : List.copyOf(frames);
        }

        void destroy() {
            for (OutboundFrame frame : frames) {
                frame.destroy();
            }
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
        final String targetBundleId;
        final List<UUID> waiterRequestIds;
        final long sentAtMs;

        PendingRpc(RpcKind kind, String messageUuid, String targetBundleId, UUID initialRequestId, long sentAtMs) {
            this.kind = kind;
            this.messageUuid = messageUuid;
            this.targetBundleId = targetBundleId;
            this.waiterRequestIds = new ArrayList<>();
            if (initialRequestId != null) {
                this.waiterRequestIds.add(initialRequestId);
            }
            this.sentAtMs = sentAtMs;
        }
    }

    private static final class InstalledState {
        final String bundleId;
        AppSyncConduitCodec.CompactAppRecord compact;
        AppSyncConduitCodec.AppInfoRecord info;

        InstalledState(String bundleId) {
            this.bundleId = bundleId;
        }

        int appType() {
            if (info != null && info.appType() != AppSyncConduitCodec.APP_TYPE_UNKNOWN) {
                return info.appType();
            }
            return compact != null ? compact.appType() : AppSyncConduitCodec.APP_TYPE_UNKNOWN;
        }

        int appMode() {
            if (info != null && info.appMode() != AppSyncConduitCodec.APP_MODE_UNKNOWN) {
                return info.appMode();
            }
            return compact != null ? compact.appMode() : AppSyncConduitCodec.APP_MODE_UNKNOWN;
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private long revision;
    private long observedAt;
    private boolean reunionComplete;
    private boolean appInfoComplete;
    private boolean removabilitySupported = true;
    private boolean removabilityTimedOut;
    private boolean removabilityObserved;
    private boolean fullRemovabilityFetched;
    private boolean availableSystemAppsObserved;
    private boolean fallbackBundleIdListSent;
    private String watchDbUuid;
    private Long watchDbSeq;
    private String removabilityUuid;
    private Long removabilitySeq;
    private boolean appInfoBatchInFlight;
    private long appInfoBatchDispatchedAtMs = Long.MIN_VALUE;
    private List<String> inFlightAppInfoBatch = List.of();
    private long lastSystemAppsEmitMs = Long.MIN_VALUE;
    private long lastRemovabilityEmitMs = Long.MIN_VALUE;
    private WatchAppCatalogCodec.LastError lastError;

    private final LinkedHashMap<String, InstalledState> installedApps = new LinkedHashMap<>();
    private final LinkedHashSet<String> placeholders = new LinkedHashSet<>();
    private final LinkedHashMap<String, AppSyncConduitCodec.AppInfoRecord> systemAppTemplates = new LinkedHashMap<>();
    private final LinkedHashMap<String, AppSyncConduitCodec.AppInfoRecord> availableSystemApps = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> removabilityByBundleId = new LinkedHashMap<>();
    private final ArrayDeque<String> pendingAppInfoQueue = new ArrayDeque<>();
    private final LinkedHashSet<String> pendingAppInfoSet = new LinkedHashSet<>();
    private final LinkedHashMap<String, PendingRpc> pendingRpcs = new LinkedHashMap<>();

    AppConduitCatalogSession(UUID pairId, UUID epoch) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
    }

    UUID pairId() {
        return pairId;
    }

    UUID epoch() {
        return epoch;
    }

    String watchDbUuid() {
        return watchDbUuid;
    }

    Long watchDbSeq() {
        return watchDbSeq;
    }

    boolean isRemovabilitySupported() {
        return removabilitySupported;
    }

    boolean isRemovabilityTimedOut() {
        return removabilityTimedOut;
    }

    void setRemovabilitySupported(boolean supported) {
        if (!supported) {
            if (removabilityObserved) {
                return;
            }
            removabilitySupported = false;
            removabilityUuid = null;
            removabilitySeq = null;
            lastRemovabilityEmitMs = Long.MIN_VALUE;
            pendingRpcs.values().removeIf(rpc -> rpc.kind == RpcKind.FETCH_REMOVABILITY);
            return;
        }
        if (!removabilitySupported) {
            removabilityTimedOut = false;
            lastRemovabilityEmitMs = Long.MIN_VALUE;
        }
        removabilitySupported = true;
    }

    boolean poll(long nowMs) {
        return pruneExpired(nowMs);
    }

    RefreshPlan beginRefresh(String phoneDbUuid, long phoneDbSeq, UUID requestId, long nowMs) {
        pruneExpired(nowMs);
        List<OutboundFrame> frames = new ArrayList<>(3);
        String coalescedUuid = null;
        try {
            PendingRpc existingReunion = findInFlight(RpcKind.REUNION_SYNC);
            if (existingReunion != null) {
                if (requestId != null && !existingReunion.waiterRequestIds.contains(requestId)) {
                    existingReunion.waiterRequestIds.add(requestId);
                }
                coalescedUuid = existingReunion.messageUuid;
            } else {
                fallbackBundleIdListSent = false;
                byte[] t1 = AppSyncConduitCodec.encodeReunionSync(
                        phoneDbUuid,
                        phoneDbSeq,
                        removabilitySupported ? removabilityUuid : null,
                        removabilitySupported ? removabilitySeq : null);
                try {
                    frames.add(new OutboundFrame(
                            false,
                            t1,
                            AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                            true,
                            RpcKind.REUNION_SYNC,
                            requestId,
                            null));
                } finally {
                    Arrays.fill(t1, (byte) 0);
                }
            }

            if (findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null
                    && (existingReunion == null || !availableSystemAppsObserved)) {
                enqueueFetchAvailableSystemApps(frames, nowMs);
            }
            if (removabilitySupported
                    && !removabilityTimedOut
                    && findInFlight(RpcKind.FETCH_REMOVABILITY) == null
                    && (existingReunion == null || !fullRemovabilityFetched)) {
                enqueueFetchRemovability(frames, nowMs);
            }
            return new RefreshPlan(frames, coalescedUuid);
        } catch (RuntimeException failure) {
            for (OutboundFrame frame : frames) {
                frame.destroy();
            }
            throw failure;
        }
    }

    List<OutboundFrame> recordExternalReunionSync(String messageUuid, long nowMs) {
        pruneExpired(nowMs);
        if (messageUuid != null && !messageUuid.isEmpty()) {
            String key = normalizeUuidKey(messageUuid);
            evictIfFull();
            pendingRpcs.put(key, new PendingRpc(RpcKind.REUNION_SYNC, messageUuid, null, null, nowMs));
        }
        List<OutboundFrame> followUps = new ArrayList<>(2);
        try {
            if (!availableSystemAppsObserved && findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null) {
                enqueueFetchAvailableSystemApps(followUps, nowMs);
            }
            if (removabilitySupported
                    && !removabilityTimedOut
                    && !fullRemovabilityFetched
                    && findInFlight(RpcKind.FETCH_REMOVABILITY) == null) {
                enqueueFetchRemovability(followUps, nowMs);
            }
            return Collections.unmodifiableList(followUps);
        } catch (RuntimeException failure) {
            for (OutboundFrame frame : followUps) {
                frame.destroy();
            }
            throw failure;
        }
    }

    void registerSent(OutboundFrame frame, String messageUuid, long nowMs) {
        pruneExpired(nowMs);
        if (frame == null || messageUuid == null || messageUuid.isEmpty()) {
            return;
        }
        String key = normalizeUuidKey(messageUuid);
        evictIfFull();
        pendingRpcs.put(key, new PendingRpc(
                frame.kind(),
                messageUuid,
                frame.targetBundleId(),
                frame.requestId(),
                nowMs));
        if (frame.kind() == RpcKind.FETCH_APP_INFO) {
            appInfoBatchInFlight = true;
            appInfoBatchDispatchedAtMs = nowMs;
            inFlightAppInfoBatch = frame.targetBundleIds();
        }
    }

    void rollbackFailedSend(OutboundFrame frame) {
        if (frame == null) {
            return;
        }
        switch (frame.kind()) {
            case FETCH_APP_INFO -> {
                if (findInFlight(RpcKind.FETCH_APP_INFO) == null) {
                    appInfoBatchInFlight = false;
                    appInfoBatchDispatchedAtMs = Long.MIN_VALUE;
                    inFlightAppInfoBatch = List.of();
                }
                requeueAppInfoBatchAtFront(frame.targetBundleIds());
                if (!pendingAppInfoQueue.isEmpty()) {
                    appInfoComplete = false;
                }
            }
            case FETCH_AVAILABLE_SYSTEM_APPS -> {
                if (findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null) {
                    lastSystemAppsEmitMs = Long.MIN_VALUE;
                }
            }
            case FETCH_REMOVABILITY -> {
                if (findInFlight(RpcKind.FETCH_REMOVABILITY) == null) {
                    lastRemovabilityEmitMs = Long.MIN_VALUE;
                }
            }
            case FETCH_BUNDLE_IDS -> {
                if (findInFlight(RpcKind.FETCH_BUNDLE_IDS) == null) {
                    fallbackBundleIdListSent = false;
                }
            }
            default -> { }
        }
    }

    OutboundFrame prepareUninstall(String bundleId, UUID requestId, long nowMs) {
        pruneExpired(nowMs);
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid Watch app bundle identifier");
        }
        if (!reunionComplete
                || !removabilityObserved
                || !installedApps.containsKey(bundleId)
                || placeholders.contains(bundleId)
                || !Integer.valueOf(AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED)
                        .equals(removabilityByBundleId.get(bundleId))) {
            throw new IllegalArgumentException("Watch app is not confirmed removable");
        }
        if (hasInFlightForBundle(RpcKind.UNINSTALL, bundleId)) {
            throw new IllegalArgumentException("Watch app uninstall already in flight");
        }
        byte[] payload = AppSyncConduitCodec.encodeUninstall(bundleId);
        try {
            return new OutboundFrame(
                    true,
                    payload,
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    RpcKind.UNINSTALL,
                    requestId,
                    bundleId);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    OutboundFrame prepareInstallSystemApp(String bundleId, UUID requestId, long nowMs) {
        pruneExpired(nowMs);
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid system Watch app bundle identifier");
        }
        if (!reunionComplete
                || !availableSystemAppsObserved
                || !availableSystemApps.containsKey(bundleId)
                || installedApps.containsKey(bundleId)
                || placeholders.contains(bundleId)) {
            throw new IllegalArgumentException("System Watch app is not confirmed installable");
        }
        if (hasInFlightForBundle(RpcKind.INSTALL_SYSTEM_APP, bundleId)) {
            throw new IllegalArgumentException("System Watch app install already in flight");
        }
        byte[] payload = AppSyncConduitCodec.encodeInstallSystemApps(List.of(bundleId));
        try {
            return new OutboundFrame(
                    true,
                    payload,
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    RpcKind.INSTALL_SYSTEM_APP,
                    requestId,
                    bundleId);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    ReceiveResult receive(byte[] payload, String peerResponseIdentifier, long nowMs) {
        pruneExpired(nowMs);
        AppSyncConduitCodec.InboundMessage msg = AppSyncConduitCodec.decodeInbound(payload);
        PendingRpc matched = peerResponseIdentifier != null && !peerResponseIdentifier.isEmpty()
                ? pendingRpcs.remove(normalizeUuidKey(peerResponseIdentifier))
                : null;
        if (matched != null && matched.kind == RpcKind.FETCH_APP_INFO) {
            clearAppInfoInFlight();
        }

        List<OutboundFrame> followUps = new ArrayList<>();
        List<CompletedRequest> completed = new ArrayList<>();
        boolean changed = false;

        try {
            int type = msg.type();
            if (type == AppSyncConduitCodec.TYPE_FETCH_REMOVABILITY_RESPONSE
                    || (type == AppSyncConduitCodec.TYPE_REMOVABILITY_UPDATE
                            && msg.singleBundleId() != null
                            && msg.singleRemovability() != null)) {
                removabilitySupported = true;
                removabilityTimedOut = false;
            }
            if (msg.databaseUuid() != null) {
                watchDbUuid = msg.databaseUuid();
            }
            if (msg.databaseSequence() != null) {
                watchDbSeq = msg.databaseSequence();
            }
            if (removabilitySupported) {
                if (msg.removabilityUuid() != null) {
                    removabilityUuid = msg.removabilityUuid();
                }
                if (msg.removabilitySequence() != null) {
                    removabilitySeq = msg.removabilitySequence();
                }
            }

            if (type == AppSyncConduitCodec.TYPE_REUNION_SYNC_RESPONSE) {
                changed = handleReunionSyncResponse(msg, matched, followUps, completed, nowMs);
            } else if (type == AppSyncConduitCodec.TYPE_FETCH_BUNDLE_IDS_RESPONSE) {
                changed = handleFetchBundleIdsResponse(msg, followUps, nowMs);
            } else if (type == AppSyncConduitCodec.TYPE_FETCH_APP_INFO_RESPONSE) {
                clearAppInfoInFlight();
                changed = handleFetchAppInfoResponse(msg, followUps, nowMs);
            } else if (type == AppSyncConduitCodec.TYPE_FETCH_AVAILABLE_SYSTEM_APPS_RESPONSE) {
                changed = handleFetchAvailableSystemAppsResponse(msg);
            } else if (type == AppSyncConduitCodec.TYPE_FETCH_REMOVABILITY_RESPONSE) {
                changed = handleFetchRemovabilityResponse(msg);
            } else if (type == AppSyncConduitCodec.TYPE_REMOVABILITY_UPDATE) {
                changed = handleRemovabilityUpdate(msg);
            } else if (type == AppSyncConduitCodec.TYPE_INSTALL_UPDATE) {
                changed = handleInstallUpdate(msg, followUps, nowMs);
            } else if (type == AppSyncConduitCodec.TYPE_UNINSTALL_RESPONSE) {
                changed = handleUninstallResponse(msg, matched, followUps, completed, nowMs);
            } else if (type == AppSyncConduitCodec.TYPE_INSTALL_SYSTEM_APP_RESPONSE) {
                changed = handleInstallSystemAppResponse(msg, matched, completed);
            } else if (type == AppSyncConduitCodec.TYPE_INSTALL_FAILURE) {
                changed = handleInstallFailure(msg);
            }

            if (changed) {
                revision++;
                long safeNow = Math.max(0L, Math.min(nowMs, WatchAppCatalogCodec.MAX_SAFE_JSON_INT));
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

    WatchAppCatalogCodec.Snapshot snapshot() {
        List<WatchAppCatalogCodec.AppEntry> installed = buildInstalledEntries();
        List<WatchAppCatalogCodec.AvailableSystemApp> available = buildAvailableSystemEntries();

        return new WatchAppCatalogCodec.Snapshot(
                WatchAppCatalogCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAt,
                reunionComplete,
                appInfoComplete,
                removabilityObserved,
                availableSystemAppsObserved,
                installed,
                available,
                lastError);
    }

    private List<WatchAppCatalogCodec.AppEntry> buildInstalledEntries() {
        List<WatchAppCatalogCodec.AppEntry> installed = new ArrayList<>(
                Math.min(installedApps.size() + placeholders.size(), WatchAppCatalogCodec.MAX_INSTALLED));

        for (InstalledState state : installedApps.values()) {
            if (installed.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            String bid = state.bundleId;
            boolean isPlaceholder = placeholders.contains(bid);
            int removability = removabilityByBundleId.getOrDefault(bid, AppSyncConduitCodec.REMOVABILITY_UNKNOWN);
            boolean canUninstall = removabilityObserved
                    && removability == AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED
                    && !isPlaceholder;
            AppSyncConduitCodec.AppInfoRecord info = state.info;
            if (info == null) {
                info = systemAppTemplates.get(bid);
            }
            String name = info != null ? info.displayName() : bid;
            Map<String, String> localizedNames = info != null ? info.localizedNames() : Map.of();
            String shortVersion = info != null && info.shortVersion() != null
                    ? info.shortVersion()
                    : (state.compact != null ? state.compact.shortVersion() : null);
            String bundleVersion = info != null && info.bundleVersion() != null
                    ? info.bundleVersion()
                    : (state.compact != null ? state.compact.bundleVersion() : null);
            int appType = state.appType();
            if (appType == AppSyncConduitCodec.APP_TYPE_UNKNOWN && info != null) {
                appType = info.appType();
            }
            int appMode = state.appMode();
            if (appMode == AppSyncConduitCodec.APP_MODE_UNKNOWN && info != null) {
                appMode = info.appMode();
            }
            String companion = info != null && info.companionBundleId() != null
                    ? info.companionBundleId()
                    : (state.compact != null ? state.compact.companionBundleId() : null);
            boolean beta = info != null && info.beta();
            boolean profileValidated = info != null && info.profileValidated();

            installed.add(new WatchAppCatalogCodec.AppEntry(
                    bid,
                    name,
                    localizedNames,
                    shortVersion,
                    bundleVersion,
                    appType,
                    appMode,
                    companion,
                    removability,
                    canUninstall,
                    isPlaceholder,
                    beta,
                    profileValidated));
        }

        for (String placeholderBid : placeholders) {
            if (installedApps.containsKey(placeholderBid)) {
                continue;
            }
            if (installed.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            AppSyncConduitCodec.AppInfoRecord template = availableSystemApps.get(placeholderBid);
            if (template == null) {
                template = systemAppTemplates.get(placeholderBid);
            }
            String name = template != null ? template.displayName() : placeholderBid;
            Map<String, String> localizedNames = template != null ? template.localizedNames() : Map.of();
            String shortVersion = template != null ? template.shortVersion() : null;
            String bundleVersion = template != null ? template.bundleVersion() : null;
            int appType = template != null
                    ? template.appType()
                    : (AppSyncConduitCodec.DEFAULT_WATCH_APPS.contains(placeholderBid)
                            ? AppSyncConduitCodec.APP_TYPE_SYSTEM
                            : AppSyncConduitCodec.APP_TYPE_UNKNOWN);
            int appMode = template != null ? template.appMode() : AppSyncConduitCodec.APP_MODE_UNKNOWN;
            installed.add(new WatchAppCatalogCodec.AppEntry(
                    placeholderBid,
                    name,
                    localizedNames,
                    shortVersion,
                    bundleVersion,
                    appType,
                    appMode,
                    null,
                    AppSyncConduitCodec.REMOVABILITY_UNKNOWN,
                    false,
                    true,
                    false,
                    false));
        }
        return installed;
    }

    private List<WatchAppCatalogCodec.AvailableSystemApp> buildAvailableSystemEntries() {
        List<WatchAppCatalogCodec.AvailableSystemApp> available = new ArrayList<>(
                Math.min(availableSystemApps.size(), WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM));
        for (Map.Entry<String, AppSyncConduitCodec.AppInfoRecord> entry : availableSystemApps.entrySet()) {
            String bid = entry.getKey();
            if (installedApps.containsKey(bid) || placeholders.contains(bid)) {
                continue;
            }
            if (available.size() >= WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM) {
                break;
            }
            AppSyncConduitCodec.AppInfoRecord info = entry.getValue();
            boolean canReinstall = reunionComplete
                    && availableSystemAppsObserved
                    && !installedApps.containsKey(bid)
                    && !placeholders.contains(bid);
            available.add(new WatchAppCatalogCodec.AvailableSystemApp(
                    bid,
                    info.displayName(),
                    info.localizedNames(),
                    info.shortVersion(),
                    info.bundleVersion(),
                    AppSyncConduitCodec.APP_TYPE_SYSTEM,
                    info.appMode(),
                    canReinstall));
        }
        return available;
    }

    private boolean handleReunionSyncResponse(
            AppSyncConduitCodec.InboundMessage msg,
            PendingRpc matched,
            List<OutboundFrame> followUps,
            List<CompletedRequest> completed,
            long nowMs) {
        if (matched != null && matched.kind == RpcKind.REUNION_SYNC) {
            for (UUID reqId : matched.waiterRequestIds) {
                completed.add(new CompletedRequest(reqId, true));
            }
        }
        reunionComplete = true;

        placeholders.clear();
        for (String placeholder : msg.placeholders()) {
            if (placeholders.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            placeholders.add(placeholder);
        }

        if (!msg.compactApps().isEmpty()) {
            Set<String> seen = new LinkedHashSet<>();
            for (AppSyncConduitCodec.CompactAppRecord compact : msg.compactApps()) {
                if (seen.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                    break;
                }
                String bid = compact.bundleId();
                seen.add(bid);
                InstalledState state = installedApps.get(bid);
                boolean needsHydration;
                if (state == null) {
                    state = new InstalledState(bid);
                    installedApps.put(bid, state);
                    needsHydration = true;
                } else {
                    String prevVer = state.compact != null ? state.compact.bundleVersion() : null;
                    needsHydration = state.info == null
                            || (compact.bundleVersion() != null && !compact.bundleVersion().equals(prevVer));
                }
                state.compact = compact;
                if (needsHydration) {
                    enqueueAppInfoFetch(bid);
                }
            }
            installedApps.keySet().retainAll(seen);
            pendingAppInfoSet.retainAll(seen);
            pendingAppInfoQueue.removeIf(bid -> !seen.contains(bid));
            dispatchNextAppInfoBatch(followUps, nowMs);
            if (!appInfoBatchInFlight && pendingAppInfoQueue.isEmpty()) {
                appInfoComplete = true;
            } else {
                appInfoComplete = false;
            }
        } else {
            if (!fallbackBundleIdListSent && findInFlight(RpcKind.FETCH_BUNDLE_IDS) == null) {
                fallbackBundleIdListSent = true;
                appInfoComplete = false;
                byte[] t28 = AppSyncConduitCodec.encodeFetchBundleIdList();
                try {
                    followUps.add(new OutboundFrame(
                            false,
                            t28,
                            AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                            true,
                            RpcKind.FETCH_BUNDLE_IDS,
                            null,
                            null));
                } finally {
                    Arrays.fill(t28, (byte) 0);
                }
            } else if (!appInfoBatchInFlight && pendingAppInfoQueue.isEmpty()) {
                appInfoComplete = true;
            }
        }

        if (!availableSystemAppsObserved
                && findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null
                && !recentlyEmitted(lastSystemAppsEmitMs, nowMs)) {
            enqueueFetchAvailableSystemApps(followUps, nowMs);
        }
        if (removabilitySupported
                && !removabilityTimedOut
                && !fullRemovabilityFetched
                && findInFlight(RpcKind.FETCH_REMOVABILITY) == null
                && !recentlyEmitted(lastRemovabilityEmitMs, nowMs)) {
            enqueueFetchRemovability(followUps, nowMs);
        }
        return true;
    }

    private boolean handleFetchBundleIdsResponse(
            AppSyncConduitCodec.InboundMessage msg,
            List<OutboundFrame> followUps,
            long nowMs) {
        Set<String> seen = new LinkedHashSet<>();
        for (String bid : msg.bundleIds()) {
            if (seen.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            seen.add(bid);
            InstalledState state = installedApps.get(bid);
            if (state == null) {
                state = new InstalledState(bid);
                installedApps.put(bid, state);
            }
            if (state.info == null) {
                enqueueAppInfoFetch(bid);
            }
        }
        installedApps.keySet().retainAll(seen);
        pendingAppInfoSet.retainAll(seen);
        pendingAppInfoQueue.removeIf(bid -> !seen.contains(bid));
        dispatchNextAppInfoBatch(followUps, nowMs);
        appInfoComplete = !appInfoBatchInFlight && pendingAppInfoQueue.isEmpty();
        return true;
    }

    private boolean handleFetchAppInfoResponse(
            AppSyncConduitCodec.InboundMessage msg,
            List<OutboundFrame> followUps,
            long nowMs) {
        boolean failed = msg.errorCode() != null && msg.errorCode() != 0L;
        if (!failed) {
            for (AppSyncConduitCodec.AppInfoRecord info : msg.appInfos()) {
                String bid = info.bundleId();
                InstalledState state = installedApps.get(bid);
                if (state == null) {
                    if (installedApps.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                        continue;
                    }
                    state = new InstalledState(bid);
                    installedApps.put(bid, state);
                }
                state.info = info;
                if (info.appType() == AppSyncConduitCodec.APP_TYPE_SYSTEM) {
                    cacheSystemTemplate(info);
                }
                pendingAppInfoSet.remove(bid);
                pendingAppInfoQueue.remove(bid);
            }
        }
        if (!pendingAppInfoQueue.isEmpty()) {
            dispatchNextAppInfoBatch(followUps, nowMs);
        }
        appInfoComplete = !appInfoBatchInFlight && pendingAppInfoQueue.isEmpty();
        return true;
    }

    private boolean handleFetchAvailableSystemAppsResponse(AppSyncConduitCodec.InboundMessage msg) {
        availableSystemApps.clear();
        for (AppSyncConduitCodec.AppInfoRecord info : msg.appInfos()) {
            AppSyncConduitCodec.AppInfoRecord systemInfo = info.appType() == AppSyncConduitCodec.APP_TYPE_SYSTEM
                    ? info
                    : new AppSyncConduitCodec.AppInfoRecord(
                            info.bundleId(),
                            info.displayName(),
                            info.localizedNames(),
                            info.shortVersion(),
                            info.bundleVersion(),
                            AppSyncConduitCodec.APP_TYPE_SYSTEM,
                            info.appMode(),
                            info.companionBundleId(),
                            info.teamId(),
                            info.watchKitVersion(),
                            info.minimumOsVersion(),
                            info.beta(),
                            info.profileValidated(),
                            info.isDeletable(),
                            info.supportsAlwaysOnDisplay());
            cacheSystemTemplate(systemInfo);
            if (availableSystemApps.size() < WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM) {
                availableSystemApps.put(systemInfo.bundleId(), systemInfo);
            }
        }
        for (String bid : msg.bundleIds()) {
            if (availableSystemApps.containsKey(bid)
                    || availableSystemApps.size() >= WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM) {
                continue;
            }
            AppSyncConduitCodec.AppInfoRecord template = systemAppTemplates.get(bid);
            if (template == null) {
                template = new AppSyncConduitCodec.AppInfoRecord(
                        bid,
                        bid,
                        Map.of(),
                        null,
                        null,
                        AppSyncConduitCodec.APP_TYPE_SYSTEM,
                        AppSyncConduitCodec.APP_MODE_UNKNOWN,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        null);
            }
            availableSystemApps.put(bid, template);
        }
        availableSystemAppsObserved = true;
        return true;
    }

    private boolean handleFetchRemovabilityResponse(AppSyncConduitCodec.InboundMessage msg) {
        removabilityByBundleId.clear();
        removabilityByBundleId.putAll(msg.removabilityByBundleId());
        removabilityObserved = true;
        fullRemovabilityFetched = true;
        return true;
    }

    private boolean handleRemovabilityUpdate(AppSyncConduitCodec.InboundMessage msg) {
        if (msg.singleBundleId() == null || msg.singleRemovability() == null) {
            return false;
        }
        removabilityByBundleId.put(msg.singleBundleId(), msg.singleRemovability());
        removabilityObserved = true;
        return true;
    }

    private boolean handleInstallUpdate(
            AppSyncConduitCodec.InboundMessage msg,
            List<OutboundFrame> followUps,
            long nowMs) {
        boolean changed = false;
        boolean needsRemovability = false;
        Set<String> hydratedNow = new LinkedHashSet<>();

        for (AppSyncConduitCodec.AppInfoRecord info : msg.appInfos()) {
            String bid = info.bundleId();
            InstalledState state = installedApps.get(bid);
            if (state == null) {
                if (installedApps.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                    continue;
                }
                state = new InstalledState(bid);
                installedApps.put(bid, state);
            }
            state.info = info;
            if (info.appType() == AppSyncConduitCodec.APP_TYPE_SYSTEM) {
                cacheSystemTemplate(info);
            }
            placeholders.remove(bid);
            pendingAppInfoSet.remove(bid);
            pendingAppInfoQueue.remove(bid);
            hydratedNow.add(bid);
            clearLastErrorIfMatching(bid);
            if (!removabilityByBundleId.containsKey(bid)) {
                needsRemovability = true;
            }
            changed = true;
        }

        for (AppSyncConduitCodec.CompactAppRecord compact : msg.compactApps()) {
            String bid = compact.bundleId();
            InstalledState state = installedApps.get(bid);
            boolean shouldHydrate = !hydratedNow.contains(bid);
            if (state == null) {
                if (installedApps.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                    continue;
                }
                state = new InstalledState(bid);
                installedApps.put(bid, state);
            }
            state.compact = compact;
            placeholders.remove(bid);
            clearLastErrorIfMatching(bid);
            if (shouldHydrate) {
                enqueueAppInfoFetch(bid);
            }
            if (!removabilityByBundleId.containsKey(bid)) {
                needsRemovability = true;
            }
            changed = true;
        }

        if (!pendingAppInfoQueue.isEmpty()) {
            dispatchNextAppInfoBatch(followUps, nowMs);
            if (appInfoBatchInFlight) {
                appInfoComplete = false;
            }
        }
        if (removabilitySupported
                && !removabilityTimedOut
                && needsRemovability
                && findInFlight(RpcKind.FETCH_REMOVABILITY) == null) {
            enqueueFetchRemovability(followUps, nowMs);
        }
        return changed;
    }

    private boolean handleUninstallResponse(
            AppSyncConduitCodec.InboundMessage msg,
            PendingRpc matched,
            List<OutboundFrame> followUps,
            List<CompletedRequest> completed,
            long nowMs) {
        if (matched != null && matched.kind == RpcKind.UNINSTALL) {
            String target = matched.targetBundleId;
            if (msg.hasUninstallError()) {
                for (UUID reqId : matched.waiterRequestIds) {
                    completed.add(new CompletedRequest(reqId, false));
                }
                lastError = new WatchAppCatalogCodec.LastError(
                        target,
                        "uninstall",
                        WatchAppCatalogCodec.clampSafeJsonInt(msg.errorCode() != null ? msg.errorCode() : -1L),
                        msg.errorDomain() != null ? msg.errorDomain() : "ACXErrorDomain");
                return true;
            }
            for (UUID reqId : matched.waiterRequestIds) {
                completed.add(new CompletedRequest(reqId, true));
            }
            List<String> removedIds = !msg.bundleIds().isEmpty()
                    ? msg.bundleIds()
                    : (target != null ? List.of(target) : List.of());
            boolean deletedSystem = removeInstalledBundleIds(removedIds);
            clearLastErrorIfMatching(target);
            if (deletedSystem && findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null) {
                enqueueFetchAvailableSystemApps(followUps, nowMs);
            }
            return true;
        }

        if (msg.hasUninstallError()) {
            String errorBundle = !msg.bundleIds().isEmpty()
                    ? msg.bundleIds().get(0)
                    : msg.singleBundleId();
            lastError = new WatchAppCatalogCodec.LastError(
                    errorBundle,
                    "uninstall",
                    WatchAppCatalogCodec.clampSafeJsonInt(msg.errorCode() != null ? msg.errorCode() : -1L),
                    msg.errorDomain() != null ? msg.errorDomain() : "ACXErrorDomain");
            return true;
        }

        if (!msg.bundleIds().isEmpty()) {
            boolean deletedSystem = removeInstalledBundleIds(msg.bundleIds());
            if (deletedSystem && findInFlight(RpcKind.FETCH_AVAILABLE_SYSTEM_APPS) == null) {
                enqueueFetchAvailableSystemApps(followUps, nowMs);
            }
            return true;
        }
        return false;
    }

    private boolean handleInstallSystemAppResponse(
            AppSyncConduitCodec.InboundMessage msg,
            PendingRpc matched,
            List<CompletedRequest> completed) {
        if (matched == null || matched.kind != RpcKind.INSTALL_SYSTEM_APP) {
            return false;
        }
        String target = matched.targetBundleId;
        if (msg.hasInstallError()) {
            for (UUID reqId : matched.waiterRequestIds) {
                completed.add(new CompletedRequest(reqId, false));
            }
            lastError = new WatchAppCatalogCodec.LastError(
                    target,
                    "install",
                    WatchAppCatalogCodec.clampSafeJsonInt(msg.errorCode()),
                    msg.errorDomain() != null ? msg.errorDomain() : "ACXErrorDomain");
            return true;
        }
        for (UUID reqId : matched.waiterRequestIds) {
            completed.add(new CompletedRequest(reqId, true));
        }
        List<String> acceptedIds = !msg.bundleIds().isEmpty()
                ? msg.bundleIds()
                : (target != null ? List.of(target) : List.of());
        for (String bid : acceptedIds) {
            if (!installedApps.containsKey(bid)
                    && installedApps.size() + placeholders.size() < WatchAppCatalogCodec.MAX_INSTALLED) {
                placeholders.add(bid);
            }
        }
        clearLastErrorIfMatching(target);
        return true;
    }

    private boolean handleInstallFailure(AppSyncConduitCodec.InboundMessage msg) {
        String bid = msg.singleBundleId();
        if (bid != null) {
            placeholders.remove(bid);
        }
        lastError = new WatchAppCatalogCodec.LastError(
                bid,
                "install",
                WatchAppCatalogCodec.clampSafeJsonInt(msg.errorCode() != null ? msg.errorCode() : -1L),
                msg.errorDomain() != null ? msg.errorDomain() : "ACXErrorDomain");
        return true;
    }

    private boolean removeInstalledBundleIds(List<String> bundleIds) {
        boolean deletedSystem = false;
        for (String bid : bundleIds) {
            InstalledState removed = installedApps.remove(bid);
            placeholders.remove(bid);
            pendingAppInfoSet.remove(bid);
            pendingAppInfoQueue.remove(bid);
            removabilityByBundleId.remove(bid);
            if (removed != null && removed.info != null
                    && removed.appType() == AppSyncConduitCodec.APP_TYPE_SYSTEM) {
                cacheSystemTemplate(removed.info);
                deletedSystem = true;
            } else if ((removed != null && removed.appType() == AppSyncConduitCodec.APP_TYPE_SYSTEM)
                    || AppSyncConduitCodec.DEFAULT_WATCH_APPS.contains(bid)) {
                deletedSystem = true;
            }
        }
        return deletedSystem;
    }

    private void enqueueAppInfoFetch(String bundleId) {
        if (pendingAppInfoSet.add(bundleId)) {
            pendingAppInfoQueue.addLast(bundleId);
        }
    }

    private void requeueAppInfoBatchAtFront(List<String> bundleIds) {
        if (bundleIds == null || bundleIds.isEmpty()) {
            return;
        }
        for (int i = bundleIds.size() - 1; i >= 0; i--) {
            String bid = bundleIds.get(i);
            if (installedApps.containsKey(bid) && pendingAppInfoSet.add(bid)) {
                pendingAppInfoQueue.addFirst(bid);
            }
        }
    }

    private void clearAppInfoInFlight() {
        appInfoBatchInFlight = false;
        appInfoBatchDispatchedAtMs = Long.MIN_VALUE;
        inFlightAppInfoBatch = List.of();
    }

    private void dispatchNextAppInfoBatch(List<OutboundFrame> followUps, long nowMs) {
        if (appInfoBatchInFlight || pendingAppInfoQueue.isEmpty()) {
            return;
        }
        List<String> batch = new ArrayList<>(AppSyncConduitCodec.FETCH_APP_INFO_BATCH_SIZE);
        while (batch.size() < AppSyncConduitCodec.FETCH_APP_INFO_BATCH_SIZE && !pendingAppInfoQueue.isEmpty()) {
            String next = pendingAppInfoQueue.pollFirst();
            pendingAppInfoSet.remove(next);
            if (installedApps.containsKey(next)) {
                batch.add(next);
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        byte[] t23 = AppSyncConduitCodec.encodeFetchAppInfo(batch);
        try {
            followUps.add(new OutboundFrame(
                    false,
                    t23,
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    RpcKind.FETCH_APP_INFO,
                    null,
                    null,
                    batch));
        } finally {
            Arrays.fill(t23, (byte) 0);
        }
        appInfoBatchInFlight = true;
        appInfoBatchDispatchedAtMs = nowMs;
        inFlightAppInfoBatch = List.copyOf(batch);
    }

    private void enqueueFetchAvailableSystemApps(List<OutboundFrame> target, long nowMs) {
        byte[] t30 = AppSyncConduitCodec.encodeFetchAvailableSystemApps(AppSyncConduitCodec.DEFAULT_WATCH_APPS);
        try {
            target.add(new OutboundFrame(
                    false,
                    t30,
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    RpcKind.FETCH_AVAILABLE_SYSTEM_APPS,
                    null,
                    null));
        } finally {
            Arrays.fill(t30, (byte) 0);
        }
        lastSystemAppsEmitMs = nowMs;
    }

    private void enqueueFetchRemovability(List<OutboundFrame> target, long nowMs) {
        byte[] t34 = AppSyncConduitCodec.encodeFetchRemovability();
        try {
            target.add(new OutboundFrame(
                    false,
                    t34,
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    RpcKind.FETCH_REMOVABILITY,
                    null,
                    null));
        } finally {
            Arrays.fill(t34, (byte) 0);
        }
        lastRemovabilityEmitMs = nowMs;
    }

    private void cacheSystemTemplate(AppSyncConduitCodec.AppInfoRecord info) {
        if (systemAppTemplates.size() < WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM
                || systemAppTemplates.containsKey(info.bundleId())) {
            systemAppTemplates.put(info.bundleId(), info);
        }
    }

    private void clearLastErrorIfMatching(String bundleId) {
        if (lastError != null && bundleId != null && bundleId.equals(lastError.bundleId())) {
            lastError = null;
        }
    }

    private boolean recentlyEmitted(long lastEmitMs, long nowMs) {
        return lastEmitMs != Long.MIN_VALUE && nowMs >= lastEmitMs && (nowMs - lastEmitMs) < AUXILIARY_FETCH_COOLDOWN_MS;
    }

    private PendingRpc findInFlight(RpcKind kind) {
        for (PendingRpc rpc : pendingRpcs.values()) {
            if (rpc.kind == kind) {
                return rpc;
            }
        }
        return null;
    }

    private boolean hasInFlightForBundle(RpcKind kind, String bundleId) {
        for (PendingRpc rpc : pendingRpcs.values()) {
            if (rpc.kind == kind && bundleId.equals(rpc.targetBundleId)) {
                return true;
            }
        }
        return false;
    }

    private boolean pruneExpired(long nowMs) {
        boolean removabilityPruned = false;
        Iterator<PendingRpc> iterator = pendingRpcs.values().iterator();
        while (iterator.hasNext()) {
            PendingRpc rpc = iterator.next();
            long ttlMs = rpc.kind == RpcKind.FETCH_REMOVABILITY
                    ? REMOVABILITY_RPC_TTL_MS
                    : PENDING_RPC_TTL_MS;
            if (nowMs - rpc.sentAtMs >= ttlMs) {
                if (rpc.kind == RpcKind.FETCH_APP_INFO) {
                    clearAppInfoInFlight();
                } else if (rpc.kind == RpcKind.FETCH_REMOVABILITY) {
                    removabilityPruned = true;
                    if (!removabilityObserved) {
                        removabilityTimedOut = true;
                    }
                }
                iterator.remove();
            }
        }
        if (appInfoBatchInFlight
                && findInFlight(RpcKind.FETCH_APP_INFO) == null
                && appInfoBatchDispatchedAtMs != Long.MIN_VALUE
                && nowMs - appInfoBatchDispatchedAtMs >= PENDING_RPC_TTL_MS) {
            List<String> orphaned = inFlightAppInfoBatch;
            clearAppInfoInFlight();
            requeueAppInfoBatchAtFront(orphaned);
        }
        return removabilityPruned;
    }

    private void evictIfFull() {
        while (pendingRpcs.size() >= MAX_PENDING_RPCS) {
            Iterator<PendingRpc> iterator = pendingRpcs.values().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            PendingRpc oldest = iterator.next();
            if (oldest.kind == RpcKind.FETCH_APP_INFO) {
                clearAppInfoInFlight();
            }
            iterator.remove();
        }
    }

    private static String normalizeUuidKey(String uuid) {
        return uuid.toUpperCase(Locale.ROOT);
    }
}
