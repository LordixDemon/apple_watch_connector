package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Messenger;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;

/**
 * M1–M5 Watch Apps ecosystem IPC command handlers, operational command builders, and state
 * projections extracted from {@link CompanionBridgeService}.
 * Strictly Android API 33 compatible.
 */
final class WatchAppsCompanionIpcHandler {
    @FunctionalInterface
    interface ReplySender {
        void send(Messenger replyTo, Bundle payload);
    }

    record CachedSnapshotLookup(boolean live, byte[] utf8, long revision, long observedAt) { }

    record OperationalCommandSpec(String command, UUID expectedEpoch) { }

    private record ActivePairEpoch(UUID pair, UUID epoch) { }

    private final Context context;
    private final Handler main;
    private final ExecutorService appInstallFinishExecutor;
    private final WatchAppTransferDispatcher appTransfers;
    private final BooleanSupplier destroyed;
    private final ReplySender replySender;
    private final Runnable statePublisher;

    WatchAppsCompanionIpcHandler(
            Context context,
            Handler main,
            ExecutorService appInstallFinishExecutor,
            WatchAppTransferDispatcher appTransfers,
            BooleanSupplier destroyed,
            ReplySender replySender,
            Runnable statePublisher) {
        this.context = context;
        this.main = main;
        this.appInstallFinishExecutor = appInstallFinishExecutor;
        this.appTransfers = appTransfers;
        this.destroyed = destroyed;
        this.replySender = replySender;
        this.statePublisher = statePublisher;
    }

    boolean tryHandleDirectCommand(String method, Bundle data, String requestId, Messenger replyTo) {
        if ("finishWatchAppUpload".equals(method)) {
            handleFinishWatchAppUpload(data, requestId, replyTo);
            return true;
        }
        Bundle appTransfer = appTransfers.handleSync(method, data, requestId);
        if (appTransfer != null) {
            replySender.send(replyTo, appTransfer);
            return true;
        }
        if ("getWatchAppInstallState".equals(method)) {
            handleGetWatchAppInstallState(requestId, replyTo);
            return true;
        }
        if ("getWatchProfiles".equals(method)) {
            handleGetWatchProfiles(requestId, replyTo);
            return true;
        }
        if ("getWatchConnectivityState".equals(method)) {
            handleGetWatchConnectivityState(requestId, replyTo);
            return true;
        }
        if ("approveWatchConnectivityPlugin".equals(method)) {
            handleApproveWatchConnectivityPlugin(data, requestId, replyTo);
            return true;
        }
        if ("revokeWatchConnectivityPlugin".equals(method)) {
            handleRevokeWatchConnectivityPlugin(data, requestId, replyTo);
            return true;
        }
        if ("getWatchApps".equals(method)) {
            handleGetWatchApps(requestId, replyTo);
            return true;
        }
        if ("getWatchStorage".equals(method)) {
            handleGetWatchStorage(requestId, replyTo);
            return true;
        }
        if ("getWatchAppPreferences".equals(method)) {
            handleGetWatchAppPreferences(requestId, replyTo);
            return true;
        }
        return false;
    }

    OperationalCommandSpec tryBuildOperationalCommand(String method, Bundle data) {
        if ("refreshWatchApps".equals(method)) {
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch apps session changed");
            return new OperationalCommandSpec(WatchAppCatalogCodec.COMMAND_REFRESH, active.epoch);
        }
        if ("uninstallWatchApp".equals(method)) {
            String bundleId = text(data, "bundleId", 255);
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Watch app uninstall session invalid");
            }
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch app uninstall session invalid");
            WatchAppCatalogCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                    .watchApps(active.pair, active.epoch);
            if (live == null || !live.canUninstall(bundleId)) {
                throw new IllegalArgumentException("Watch app is not confirmed removable");
            }
            return new OperationalCommandSpec(WatchAppCatalogCodec.uninstallCommand(bundleId), active.epoch);
        }
        if ("installSystemWatchApp".equals(method)) {
            String bundleId = text(data, "bundleId", 255);
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("System Watch app install session invalid");
            }
            ActivePairEpoch active = requireActivePairEpoch(data, "System Watch app install session invalid");
            WatchAppCatalogCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                    .watchApps(active.pair, active.epoch);
            if (live == null || !live.canReinstall(bundleId)) {
                throw new IllegalArgumentException("System Watch app is not confirmed installable");
            }
            return new OperationalCommandSpec(WatchAppCatalogCodec.installSystemCommand(bundleId), active.epoch);
        }
        if ("refreshWatchStorage".equals(method)) {
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch storage session changed");
            return new OperationalCommandSpec(WatchStorageCodec.COMMAND_REFRESH, active.epoch);
        }
        if ("purgeWatchStorageCache".equals(method)) {
            String bundleId = text(data, "bundleId", 255);
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Watch storage purge session invalid");
            }
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch storage purge session invalid");
            WatchStorageCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                    .watchStorage(active.pair, active.epoch);
            if (live == null || !live.canPurge(bundleId)) {
                throw new IllegalArgumentException("Watch app cache is not confirmed purgeable");
            }
            return new OperationalCommandSpec(WatchStorageCodec.purgeCommand(bundleId), active.epoch);
        }
        if ("cancelWatchAppInstall".equals(method)) {
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch app install session changed");
            return new OperationalCommandSpec(WatchAppInstallCodec.COMMAND_CANCEL_INSTALL, active.epoch);
        }
        if ("refreshWatchProfiles".equals(method)) {
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch profiles session changed");
            return new OperationalCommandSpec(WatchAppInstallCodec.COMMAND_REQUEST_PROFILES, active.epoch);
        }
        if ("removeWatchProfile".equals(method)) {
            String profileUuid = text(data, "profileUuid", 128);
            if (!AppSyncConduitCodec.validProfileUuid(profileUuid)) {
                throw new IllegalArgumentException("Watch profile removal session invalid");
            }
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch profile removal session invalid");
            return new OperationalCommandSpec(WatchAppInstallCodec.removeProfileCommand(profileUuid), active.epoch);
        }
        if ("updateWatchAppPreferences".equals(method)) {
            String payloadJson = text(data, "payloadJson", WatchAppPreferencesCodec.MAX_COMMAND_JSON_BYTES);
            ActivePairEpoch active = requireActivePairEpoch(data, "Watch app preferences session invalid");
            WatchAppPreferencesCodec.UpdateDelta delta = WatchAppPreferencesCodec.parseUpdateJson(payloadJson);
            WatchAppPreferencesCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                    .watchAppPreferences(active.pair, active.epoch);
            validateWatchAppPreferencesUpdate(delta, live);
            return new OperationalCommandSpec(WatchAppPreferencesCodec.encodeUpdateCommand(payloadJson), active.epoch);
        }
        return null;
    }

    void appendWatchConnectivityState(
            Bundle state,
            BridgeIpcDispatcher dispatcher,
            boolean connected,
            String pair,
            UUID epoch) {
        String wcPair = (connected && pair != null)
                ? pair
                : (state.getBoolean("hasPair") ? state.getString("pairId") : null);
        if (wcPair == null || !WatchConnectivityCodec.isCanonicalUuid(wcPair)) {
            return;
        }
        UUID wcPairUuid = UUID.fromString(wcPair);
        File filesDir = context.getFilesDir();
        List<WatchConnectivityAllowlistStore.Binding> wcBindings =
                WatchConnectivityAllowlistStore.loadBindings(filesDir == null ? null : filesDir.toPath(), wcPairUuid);
        List<WatchConnectivityCodec.PendingCallerInfo> wcPending =
                WatchConnectivityAllowlistStore.pendingCallers(wcPairUuid);
        state.putString("watchConnectivityPair", wcPair);
        state.putInt("watchConnectivityBindingCount", wcBindings.size());
        state.putInt("watchConnectivityPendingApprovalCount", wcPending.size());
        if (connected && pair != null && epoch != null && pair.equalsIgnoreCase(wcPair)) {
            WatchConnectivityCodec.LiveState wcLive = dispatcher.watchConnectivity(wcPairUuid, epoch);
            if (wcLive != null) {
                state.putString("watchConnectivityEpoch", wcLive.epoch().toString());
                state.putLong("watchConnectivityRevision", wcLive.revision());
                state.putLong("watchConnectivityObservedAt", wcLive.observedAt());
                state.putBoolean("watchConnectivityDaemonReady", wcLive.daemonReady());
                state.putInt("watchConnectivityReachableCount", wcLive.reachableApps().size());
            }
        }
    }

    void appendConnectedState(
            Bundle state,
            BridgeIpcDispatcher dispatcher,
            UUID pairUuid,
            UUID epoch) {
        WatchAppCatalogCodec.Snapshot watchApps = dispatcher.watchApps(pairUuid, epoch);
        if (watchApps != null) {
            state.putLong("watchAppsObservedAt", watchApps.observedAt());
            state.putLong("watchAppsRevision", watchApps.revision());
            state.putInt("watchAppsCount", watchApps.installed().size());
            state.putInt("watchAppsAvailableSystemCount", watchApps.availableSystem().size());
            state.putBoolean("watchAppsRemovabilityObserved", watchApps.removabilityObserved());
            state.putBoolean("watchAppsComplete", watchApps.complete());
            state.putString("watchAppsPair", watchApps.pair().toString());
            state.putString("watchAppsEpoch", watchApps.epoch().toString());
        }
        WatchStorageCodec.Snapshot watchStorage = dispatcher.watchStorage(pairUuid, epoch);
        if (watchStorage != null) {
            state.putLong("watchStorageObservedAt", watchStorage.observedAt());
            state.putLong("watchStorageRevision", watchStorage.revision());
            state.putLong("watchStorageCapacityBytes", watchStorage.capacityBytes());
            state.putLong("watchStorageUsedBytes", watchStorage.usedBytes());
            state.putLong("watchStorageAvailableBytes", watchStorage.availableBytes());
            state.putInt("watchStorageAppCount", watchStorage.apps().size());
            state.putString("watchStoragePair", watchStorage.pair().toString());
            state.putString("watchStorageEpoch", watchStorage.epoch().toString());
        }
        WatchAppPreferencesCodec.Snapshot watchAppPrefs = dispatcher.watchAppPreferences(pairUuid, epoch);
        if (watchAppPrefs != null) {
            state.putLong("watchAppPrefsObservedAt", watchAppPrefs.observedAt());
            state.putLong("watchAppPrefsRevision", watchAppPrefs.revision());
            state.putInt("watchAppPrefsIconCount", watchAppPrefs.iconPositions().nodes().size());
            state.putInt("watchAppPrefsFavoritesCount", watchAppPrefs.favorites().bundleIds().size());
            state.putBoolean("watchAppPrefsAppStoreReady", watchAppPrefs.appStore().activeDsidPresent());
            state.putString("watchAppPrefsPair", watchAppPrefs.pair().toString());
            state.putString("watchAppPrefsEpoch", watchAppPrefs.epoch().toString());
        }
        WatchAppInstallCodec.InstallSnapshot watchAppInstall = dispatcher.watchAppInstall(pairUuid, epoch);
        if (watchAppInstall != null) {
            state.putString("watchAppInstallPair", watchAppInstall.pair().toString());
            state.putString("watchAppInstallEpoch", watchAppInstall.epoch().toString());
            state.putLong("watchAppInstallRevision", watchAppInstall.revision());
            state.putLong("watchAppInstallObservedAt", watchAppInstall.observedAt());
            state.putString("watchAppInstallState", watchAppInstall.state().name());
            state.putDouble("watchAppInstallProgress", watchAppInstall.progress());
            if (watchAppInstall.bundleId() != null) {
                state.putString("watchAppInstallBundleId", watchAppInstall.bundleId());
            }
            state.putString("watchAppInstallInstallId", watchAppInstall.installId());
        }
        WatchAppInstallCodec.ProfilesSnapshot watchProfiles = dispatcher.watchProfiles(pairUuid, epoch);
        if (watchProfiles != null) {
            state.putString("watchProfilesPair", watchProfiles.pair().toString());
            state.putString("watchProfilesEpoch", watchProfiles.epoch().toString());
            state.putLong("watchProfilesRevision", watchProfiles.revision());
            state.putLong("watchProfilesObservedAt", watchProfiles.observedAt());
            state.putInt("watchProfilesCount", watchProfiles.profiles().size());
        }
    }

    // --- Direct IPC handlers ---

    private void handleGetWatchApps(String requestId, Messenger replyTo) {
        WatchAppCatalogCodec.Snapshot live = queryLiveDomain(BridgeIpcDispatcher::watchApps);
        File filesDir = context.getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        CompanionBridgeService.WatchAppsLookup lookup = resolveWatchAppsForIpc(
                live,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchAppsLive", "watchAppsUtf8", "watchAppsRevision", "watchAppsObservedAt",
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    private void handleGetWatchStorage(String requestId, Messenger replyTo) {
        WatchStorageCodec.Snapshot live = queryLiveDomain(BridgeIpcDispatcher::watchStorage);
        File filesDir = context.getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        CompanionBridgeService.WatchStorageLookup lookup = resolveWatchStorageForIpc(
                live,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchStorageLive", "watchStorageUtf8", "watchStorageRevision", "watchStorageObservedAt",
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    private void handleGetWatchAppPreferences(String requestId, Messenger replyTo) {
        WatchAppPreferencesCodec.Snapshot live = queryLiveDomain(BridgeIpcDispatcher::watchAppPreferences);
        File filesDir = context.getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        CompanionBridgeService.WatchAppPreferencesLookup lookup = resolveWatchAppPreferencesForIpc(
                live,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchAppPrefsLive", "watchAppPrefsUtf8", "watchAppPrefsRevision", "watchAppPrefsObservedAt",
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    private void handleFinishWatchAppUpload(Bundle data, String requestId, Messenger replyTo) {
        WatchAppTransferDispatcher.DetachedUpload detached = appTransfers.detachForFinish(data, requestId);
        if (destroyed.getAsBoolean() || appInstallFinishExecutor.isShutdown()) {
            detached.discardQuietly();
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            appInstallFinishExecutor.execute(() -> {
                try {
                    Bundle result = appTransfers.completeDetachedFinish(detached);
                    main.post(() -> {
                        if (!destroyed.getAsBoolean()) {
                            replySender.send(replyTo, result);
                        }
                    });
                } catch (RuntimeException failed) {
                    detached.discardQuietly();
                    main.post(() -> {
                        if (!destroyed.getAsBoolean()) {
                            replySender.send(replyTo, response(requestId, "REJECTED"));
                        }
                    });
                }
            });
        } catch (RejectedExecutionException unavailable) {
            detached.discardQuietly();
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleGetWatchAppInstallState(String requestId, Messenger replyTo) {
        WatchAppInstallCodec.InstallSnapshot live = queryLiveDomain(BridgeIpcDispatcher::watchAppInstall);
        CompanionBridgeService.WatchAppInstallLookup lookup = resolveWatchAppInstallForIpc(live);
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchAppInstallLive", "watchAppInstallUtf8", null, null,
                lookup.live(), lookup.utf8(), 0L, 0L);
    }

    private void handleGetWatchProfiles(String requestId, Messenger replyTo) {
        WatchAppInstallCodec.ProfilesSnapshot live = queryLiveDomain(BridgeIpcDispatcher::watchProfiles);
        CompanionBridgeService.WatchProfilesLookup lookup = resolveWatchProfilesForIpc(live);
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchProfilesLive", "watchProfilesUtf8", null, null,
                lookup.live(), lookup.utf8(), 0L, 0L);
    }

    private void handleGetWatchConnectivityState(String requestId, Messenger replyTo) {
        WatchConnectivityCodec.LiveState live = queryLiveDomain(BridgeIpcDispatcher::watchConnectivity);
        File filesDir = context.getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        CompanionBridgeService.WatchConnectivityLookup lookup = resolveWatchConnectivityForIpc(
                live,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"),
                WatchConnectivityPluginService::connectedClientCount,
                System.currentTimeMillis());
        sendSnapshotLookupReply(
                requestId, replyTo,
                "watchConnectivityLive", "watchConnectivityUtf8", null, null,
                lookup.live(), lookup.utf8(), 0L, 0L);
    }

    private void handleApproveWatchConnectivityPlugin(Bundle data, String requestId, Messenger replyTo) {
        UUID pairId = requireActiveSavedPairId(data);
        String androidPackage = text(data, "androidPackage", 180);
        String certSha256 = text(data, "certSha256", 64).toLowerCase(Locale.ROOT);
        String watchAppBundleId = text(data, "watchAppBundleId", 180);
        String displayName = parseWatchConnectivityDisplayName(data);
        File filesDir = context.getFilesDir();
        if (filesDir == null) {
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            WatchConnectivityAllowlistStore.Binding saved = WatchConnectivityAllowlistStore.approve(
                    filesDir.toPath(), pairId, androidPackage, certSha256,
                    watchAppBundleId, displayName, System.currentTimeMillis());
            WatchConnectivityPluginService.clearUnknownUidRateLimits();
            if (OperationalWatchService.isConnected()
                    && pairId.toString().equalsIgnoreCase(OperationalWatchService.currentPairing())) {
                OperationalWatchService.syncWatchConnectivityAllowlist(context, pairId.toString());
            }
            Bundle result = response(requestId, "APPROVED");
            result.putString("bindingId", saved.bindingId());
            result.putString("watchAppBundleId", saved.watchAppBundleId());
            replySender.send(replyTo, result);
            statePublisher.run();
        } catch (IOException diskError) {
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleRevokeWatchConnectivityPlugin(Bundle data, String requestId, Messenger replyTo) {
        UUID pairId = requireActiveSavedPairId(data);
        String bindingId = text(data, "bindingId", 36);
        File filesDir = context.getFilesDir();
        if (filesDir == null) {
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            WatchConnectivityAllowlistStore.Binding removed = WatchConnectivityAllowlistStore.revoke(
                    filesDir.toPath(), pairId, bindingId);
            if (removed == null) {
                replySender.send(replyTo, response(requestId, "REJECTED"));
                return;
            }
            WatchConnectivityPluginService.disconnectBinding(bindingId);
            if (OperationalWatchService.isConnected()
                    && pairId.toString().equalsIgnoreCase(OperationalWatchService.currentPairing())) {
                OperationalWatchService.syncWatchConnectivityAllowlist(context, pairId.toString());
            }
            Bundle result = response(requestId, "REVOKED");
            result.putString("bindingId", bindingId);
            replySender.send(replyTo, result);
            statePublisher.run();
        } catch (IOException diskError) {
            replySender.send(replyTo, response(requestId, "UNAVAILABLE"));
        }
    }

    // --- Shared static lookup & validation helpers ---

    static <T> CachedSnapshotLookup resolvePairCachedSnapshot(
            T liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText,
            BiFunction<Path, UUID, T> storeLoader,
            UnaryOperator<T> toOfflineReadOnly,
            Function<T, byte[]> encoder,
            int maxJsonBytes,
            ToLongFunction<T> revisionGetter,
            ToLongFunction<T> observedAtGetter) {
        T resolved = liveSnapshot;
        boolean live = liveSnapshot != null;
        if (resolved == null && hasPair && filesDir != null && savedPairText != null && !savedPairText.isEmpty()) {
            try {
                UUID savedPair = UUID.fromString(savedPairText);
                if (savedPair.toString().equalsIgnoreCase(savedPairText)) {
                    T cached = storeLoader.apply(filesDir, savedPair);
                    if (cached != null) {
                        resolved = toOfflineReadOnly.apply(cached);
                        live = false;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                resolved = null;
            }
        }
        if (resolved == null) {
            return new CachedSnapshotLookup(false, null, 0L, 0L);
        }
        byte[] utf8;
        try {
            utf8 = encoder.apply(resolved);
        } catch (IllegalArgumentException invalid) {
            return new CachedSnapshotLookup(false, null, 0L, 0L);
        }
        if (utf8.length > maxJsonBytes) {
            Arrays.fill(utf8, (byte) 0);
            return new CachedSnapshotLookup(false, null, 0L, 0L);
        }
        return new CachedSnapshotLookup(
                live, utf8, revisionGetter.applyAsLong(resolved), observedAtGetter.applyAsLong(resolved));
    }

    static CompanionBridgeService.WatchAppsLookup resolveWatchAppsForIpc(
            WatchAppCatalogCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        CachedSnapshotLookup lookup = resolvePairCachedSnapshot(
                liveSnapshot, filesDir, hasPair, savedPairText,
                WatchAppCatalogStore::load,
                WatchAppCatalogCodec.Snapshot::asOfflineReadOnly,
                WatchAppCatalogCodec::encodeUtf8,
                WatchAppCatalogCodec.MAX_JSON_BYTES,
                WatchAppCatalogCodec.Snapshot::revision,
                WatchAppCatalogCodec.Snapshot::observedAt);
        return new CompanionBridgeService.WatchAppsLookup(
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    static CompanionBridgeService.WatchStorageLookup resolveWatchStorageForIpc(
            WatchStorageCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        CachedSnapshotLookup lookup = resolvePairCachedSnapshot(
                liveSnapshot, filesDir, hasPair, savedPairText,
                WatchStorageStore::load,
                WatchStorageCodec.Snapshot::asOfflineReadOnly,
                WatchStorageCodec::encodeUtf8,
                WatchStorageCodec.MAX_JSON_BYTES,
                WatchStorageCodec.Snapshot::revision,
                WatchStorageCodec.Snapshot::observedAt);
        return new CompanionBridgeService.WatchStorageLookup(
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    static CompanionBridgeService.WatchAppPreferencesLookup resolveWatchAppPreferencesForIpc(
            WatchAppPreferencesCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        CachedSnapshotLookup lookup = resolvePairCachedSnapshot(
                liveSnapshot, filesDir, hasPair, savedPairText,
                WatchAppPreferencesStore::load,
                WatchAppPreferencesCodec.Snapshot::asOfflineReadOnly,
                WatchAppPreferencesCodec::encodeUtf8,
                WatchAppPreferencesCodec.MAX_JSON_BYTES,
                WatchAppPreferencesCodec.Snapshot::revision,
                WatchAppPreferencesCodec.Snapshot::observedAt);
        return new CompanionBridgeService.WatchAppPreferencesLookup(
                lookup.live(), lookup.utf8(), lookup.revision(), lookup.observedAt());
    }

    static CompanionBridgeService.WatchAppInstallLookup resolveWatchAppInstallForIpc(
            WatchAppInstallCodec.InstallSnapshot liveSnapshot) {
        if (liveSnapshot == null) {
            return new CompanionBridgeService.WatchAppInstallLookup(false, null);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppInstallCodec.encodeInstallUtf8(liveSnapshot);
        } catch (IllegalArgumentException invalid) {
            return new CompanionBridgeService.WatchAppInstallLookup(false, null);
        }
        if (utf8.length > WatchAppInstallCodec.MAX_INSTALL_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new CompanionBridgeService.WatchAppInstallLookup(false, null);
        }
        return new CompanionBridgeService.WatchAppInstallLookup(true, utf8);
    }

    static CompanionBridgeService.WatchProfilesLookup resolveWatchProfilesForIpc(
            WatchAppInstallCodec.ProfilesSnapshot liveSnapshot) {
        if (liveSnapshot == null) {
            return new CompanionBridgeService.WatchProfilesLookup(false, null);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppInstallCodec.encodeProfilesUtf8(liveSnapshot);
        } catch (IllegalArgumentException invalid) {
            return new CompanionBridgeService.WatchProfilesLookup(false, null);
        }
        if (utf8.length > WatchAppInstallCodec.MAX_PROFILES_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new CompanionBridgeService.WatchProfilesLookup(false, null);
        }
        return new CompanionBridgeService.WatchProfilesLookup(true, utf8);
    }

    static CompanionBridgeService.WatchConnectivityLookup resolveWatchConnectivityForIpc(
            WatchConnectivityCodec.LiveState liveState,
            Path filesDir,
            boolean hasPair,
            String savedPairText,
            ToIntFunction<String> connectedClientsLookup,
            long nowWallMs) {
        UUID pairId = null;
        if (liveState != null) {
            pairId = liveState.pair();
        } else if (hasPair && savedPairText != null && WatchConnectivityCodec.isCanonicalUuid(savedPairText)) {
            pairId = UUID.fromString(savedPairText);
        }
        if (pairId == null) {
            return new CompanionBridgeService.WatchConnectivityLookup(false, null);
        }
        List<WatchConnectivityAllowlistStore.Binding> storedBindings =
                WatchConnectivityAllowlistStore.loadBindings(filesDir, pairId);
        List<WatchConnectivityCodec.BindingInfo> bindings = new ArrayList<>(storedBindings.size());
        for (WatchConnectivityAllowlistStore.Binding b : storedBindings) {
            int count = connectedClientsLookup != null
                    ? Math.max(0, connectedClientsLookup.applyAsInt(b.bindingId()))
                    : 0;
            bindings.add(b.toCodecInfo(count));
        }
        List<WatchConnectivityCodec.PendingCallerInfo> pending =
                WatchConnectivityAllowlistStore.pendingCallers(pairId);
        WatchConnectivityCodec.CombinedState combined = liveState != null
                ? new WatchConnectivityCodec.CombinedState(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        liveState.epoch(),
                        liveState.revision(),
                        liveState.observedAt(),
                        liveState.daemonReady(),
                        liveState.firstUnlocked(),
                        liveState.reachableApps(),
                        liveState.discoveredApps(),
                        liveState.activeTransfers(),
                        bindings,
                        pending,
                        null)
                : new WatchConnectivityCodec.CombinedState(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        null,
                        0L,
                        BridgeCodecSupport.clampEpochMs(nowWallMs),
                        false,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        bindings,
                        pending,
                        null);
        byte[] utf8;
        try {
            utf8 = WatchConnectivityCodec.encodeCombinedStateUtf8(combined);
        } catch (IllegalArgumentException invalid) {
            return new CompanionBridgeService.WatchConnectivityLookup(false, null);
        }
        return new CompanionBridgeService.WatchConnectivityLookup(liveState != null, utf8);
    }

    static void validateWatchAppPreferencesUpdate(
            WatchAppPreferencesCodec.UpdateDelta delta,
            WatchAppPreferencesCodec.Snapshot live) {
        if (delta == null) {
            throw new IllegalArgumentException("Missing Watch app preferences delta");
        }
        switch (delta.kind()) {
            case APP_STORE -> {
                if (live == null || !live.appStore().activeDsidPresent()) {
                    throw new IllegalArgumentException("App Store update requires observed ActiveDSID");
                }
            }
            case ICON_POSITIONS -> {
                if (live == null || !live.matchesIconPositionsUpdate(delta)) {
                    throw new IllegalArgumentException("Icon positions update requires matching observed layout");
                }
            }
            case FAVORITE_APPLICATIONS -> {
                if (live != null && delta.favoriteBundleIds().size() > live.favorites().maxFavorites()) {
                    throw new IllegalArgumentException("Favorite applications exceed maximumFavorites");
                }
            }
            case RETURN_TO_APP -> {
                if (!delta.resetToDefault()
                        && Boolean.TRUE.equals(delta.alwaysReturnInSession())
                        && (live == null || !live.returnToApp().isSessionCapable(delta.bundleId()))) {
                    throw new IllegalArgumentException("alwaysReturnInSession requires Watch-observed SessionCapable");
                }
            }
            default -> {
            }
        }
    }

    static String parseWatchConnectivityDisplayName(Bundle data) {
        if (data == null || !data.containsKey("displayName")) {
            return null;
        }
        return WatchConnectivityCodec.sanitizeDisplayString(
                data.getString("displayName"),
                WatchConnectivityCodec.MAX_DISPLAY_NAME_CHARS);
    }

    // --- Internal helpers ---

    @FunctionalInterface
    private interface LiveDomainQuery<T> {
        T query(BridgeIpcDispatcher dispatcher, UUID pair, UUID epoch);
    }

    private static <T> T queryLiveDomain(LiveDomainQuery<T> query) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        if (!dispatcher.isConnected()) {
            return null;
        }
        String activePairText = OperationalWatchService.currentPairing();
        UUID activeEpoch = OperationalWatchService.readyEpoch();
        if (activePairText == null || activeEpoch == null) {
            return null;
        }
        try {
            return query.query(dispatcher, UUID.fromString(activePairText), activeEpoch);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void sendSnapshotLookupReply(
            String requestId,
            Messenger replyTo,
            String liveKey,
            String utf8Key,
            String revisionKey,
            String observedAtKey,
            boolean live,
            byte[] utf8,
            long revision,
            long observedAt) {
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean(liveKey, live);
            if (utf8 != null) {
                result.putByteArray(utf8Key, utf8);
                if (revisionKey != null) {
                    result.putLong(revisionKey, revision);
                }
                if (observedAtKey != null) {
                    result.putLong(observedAtKey, observedAt);
                }
            }
            replySender.send(replyTo, result);
        } finally {
            if (utf8 != null) {
                Arrays.fill(utf8, (byte) 0);
            }
        }
    }

    private static ActivePairEpoch requireActivePairEpoch(Bundle data, String errorMessage) {
        String pair = text(data, "pairId", 36);
        UUID epoch = UUID.fromString(text(data, "epoch", 36));
        if (!BridgeIpcDispatcher.getInstance().isConnected()
                || !pair.equals(OperationalWatchService.currentPairing())
                || !epoch.equals(OperationalWatchService.readyEpoch())) {
            throw new IllegalArgumentException(errorMessage);
        }
        return new ActivePairEpoch(UUID.fromString(pair), epoch);
    }

    private static UUID requireActiveSavedPairId(Bundle data) {
        String requestedPair = text(data, "pairId", 36);
        if (!WatchConnectivityCodec.isCanonicalUuid(requestedPair)) {
            throw new IllegalArgumentException("Invalid pairId");
        }
        String activePair = OperationalWatchService.currentPairing();
        if (activePair == null || activePair.isEmpty()) {
            Bundle snap = CompanionSessionState.snapshot();
            if (snap.getBoolean("hasPair")) {
                activePair = snap.getString("pairId");
            }
        }
        if (activePair == null || !activePair.equalsIgnoreCase(requestedPair)) {
            throw new IllegalArgumentException("pairId does not match active paired watch");
        }
        return UUID.fromString(requestedPair);
    }

    private static String text(Bundle data, String key, int maxBytes) {
        String value = data.getString(key);
        if (value == null || value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalArgumentException("Missing or oversized field");
        }
        return value;
    }

    private static Bundle response(String id, String status) {
        Bundle result = new Bundle();
        result.putInt("version", 1);
        result.putString("requestId", id);
        result.putString("status", status);
        return result;
    }
}
