package dev.applewatchandroid.bridge;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Central event bus and dispatcher bridging Android OS services, UI layers,
 * and the low-level Apple IDS transport session.
 */
public final class BridgeIpcDispatcher {
    private static final BridgeIpcDispatcher INSTANCE = new BridgeIpcDispatcher();

    public static BridgeIpcDispatcher getInstance() {
        return INSTANCE;
    }

    private volatile String notificationReplyLabel = "Reply";
    private volatile String notificationSendLabel = "Send";
    /** Android supplies localized UI labels; protocol identifiers remain stable. */
    public void setNotificationActionLabels(String reply, String send) {
        if (reply == null || send == null || reply.length() > 256 || send.length() > 256) {
            throw new IllegalArgumentException("Invalid notification action labels");
        }
        notificationReplyLabel = reply;
        notificationSendLabel = send;
    }

    public interface OnNotificationActionListener {
        void onDismiss(String publisherBulletinId, String recordId, String sectionId);
        void onReply(String publisherBulletinId, String recordId, String sectionId, String identifier, String replyText);
        void onLightsObserved(String publisherBulletinId, String sectionId, String replyToken, Boolean played);
        default void onSupplementaryAction(String publisherBulletinId, String recordId, String sectionId, String identifier) { }
        default void onAcknowledge(String publisherBulletinId, String recordId, String sectionId) { }
        default void onSnooze(String publisherBulletinId, String recordId, String sectionId) { }
        default void onRemoveBulletin(String publisherBulletinId, String recordId, String sectionId) { }
    }

    public interface OnNotificationSettingsListener {
        default void onSetSectionInfoResponse() { }
        default void onSectionInfoUpdated(BulletinDistributorCodec.SectionInfo sectionInfo) { }
        default void onSectionRemoved(String sectionId) { }
        default void onAlertLevelChanged(String sectionId, int level, boolean mirror) { }
        default void onGroupingChanged(String sectionId, int grouping) { }
        default void onSoundChanged(String sectionId, int sound) { }
        default void onCriticalAlertChanged(String sectionId, int criticalAlertSetting) { }
    }

    /** Synchronous listeners must copy payloads retained beyond this call. */
    public interface OnApplicationMessageListener {
        void onApplicationMessage(BridgeApplicationEventCodec.Event event);
    }
    interface OnOperationStatusListener { void onOperationStatus(BridgeCommandCodec.Status status); }
    private final CopyOnWriteArrayList<OnOperationStatusListener> operationListeners = new CopyOnWriteArrayList<>();
    void addOperationListener(OnOperationStatusListener listener) { operationListeners.addIfAbsent(listener); }
    void removeOperationListener(OnOperationStatusListener listener) { operationListeners.remove(listener); }
    void dispatchOperationStatus(BridgeCommandCodec.Status status) {
        for (OnOperationStatusListener listener : operationListeners) {
            try { listener.onOperationStatus(status); } catch (RuntimeException ignored) { }
        }
    }
    private final CopyOnWriteArrayList<OnApplicationMessageListener> applicationListeners = new CopyOnWriteArrayList<>();
    interface OnMonogramPreferencesListener { void onMonogramPreferencesChanged(); }
    private final CopyOnWriteArrayList<OnMonogramPreferencesListener> monogramListeners = new CopyOnWriteArrayList<>();
    private final MonogramPreferenceObservation monograms = new MonogramPreferenceObservation();
    void addMonogramPreferencesListener(OnMonogramPreferencesListener listener) { monogramListeners.addIfAbsent(listener); }
    void removeMonogramPreferencesListener(OnMonogramPreferencesListener listener) { monogramListeners.remove(listener); }
    MonogramPreferenceObservation.Value monogramPreferences(UUID pair, UUID epoch) { return monograms.snapshot(pair, epoch); }
    private volatile MonogramPreferenceMirror.Snapshot monogramMirror;
    MonogramPreferenceMirror.Snapshot monogramMirror(UUID pair, UUID epoch) {
        var value = monogramMirror;
        return value != null && value.pair().equals(pair) && value.epoch().equals(epoch) ? value : null;
    }
    void observeMonogramMirror(MonogramPreferenceMirror.Snapshot next) {
        if (!isConnected || !next.writable(System.currentTimeMillis())) return;
        var old = monogramMirror;
        if (Objects.equals(old, next)) return;
        if (old != null && old.pair().equals(next.pair()) && old.epoch().equals(next.epoch()) && old.value() != null) {
            if (next.value() == null || next.value().sourceTimestamp() < old.value().sourceTimestamp()) return;
            if (next.value().sourceTimestamp() == old.value().sourceTimestamp()
                && (!Objects.equals(next.value().text(), old.value().text())
                    || old.value().origin() == MonogramPreferenceMirror.Origin.REMOTE
                    && next.value().origin() == MonogramPreferenceMirror.Origin.LOCAL)) return;
        }
        monogramMirror = next;
        for (var listener : monogramListeners) {
            try { listener.onMonogramPreferencesChanged(); } catch (RuntimeException ignored) { }
        }
    }
    interface OnPigmentPreferencesListener { void onPigmentPreferencesChanged(); }
    private final CopyOnWriteArrayList<OnPigmentPreferencesListener> pigmentListeners = new CopyOnWriteArrayList<>();
    private final PigmentPreferenceObservation pigments = new PigmentPreferenceObservation();
    private volatile PigmentPreferenceMirror.Snapshot pigmentMirror;
    PigmentPreferenceMirror.Snapshot pigmentMirror(UUID pair, UUID epoch) {
        var value = pigmentMirror;
        return value != null && value.pair().equals(pair) && value.epoch().equals(epoch) ? value : null;
    }
    void observePigmentMirror(PigmentPreferenceMirror.Snapshot next) {
        if (!isConnected) return;
        var old = pigmentMirror;
        if (Objects.equals(old, next)) return;
        if (old != null && old.pair().equals(next.pair()) && old.epoch().equals(next.epoch())) {
            if (next.value().sourceTimestamp() < old.value().sourceTimestamp()) return;
            if (old.automatic() != null && (next.automatic() == null
                    || next.automatic().sourceTimestamp() < old.automatic().sourceTimestamp())) return;
        }
        pigmentMirror = next;
        for (var listener : pigmentListeners) {
            try { listener.onPigmentPreferencesChanged(); } catch (RuntimeException ignored) { }
        }
    }
    void addPigmentPreferencesListener(OnPigmentPreferencesListener listener) { pigmentListeners.addIfAbsent(listener); }
    void removePigmentPreferencesListener(OnPigmentPreferencesListener listener) { pigmentListeners.remove(listener); }
    PigmentPreferenceObservation.Value pigmentPreferences(UUID pair, UUID epoch) { return pigments.snapshot(pair, epoch); }
    void observeNativePreferences(BridgeApplicationEventCodec.Event event, UUID pair, UUID epoch, long now) {
        if (!isConnected || pair == null || epoch == null ||
                !PigmentPreferenceCodec.isObservationEnvelope(event.topic, event.protobufType, event.response)) return;
        // Type 2 is NPSUserDefaultsBackupMsg: no source timestamp/two-way fields.
        // It cannot be treated as an ordered current preference/write baseline.
        byte[] payload = event.payload();
        try (var envelope = NtkPreferenceEnvelope.decode(payload, now)) {
            var colorReports = PigmentPreferenceCodec.decodeObservedLists(envelope);
            var textReports = MonogramPreferenceCodec.decodeObserved(envelope);
            boolean colorsChanged = pigments.observe(pair, epoch,
                    colorReports.getOrDefault(PigmentPreferenceCodec.KEY, List.of()), now);
            boolean textChanged = monograms.observe(pair, epoch, textReports, now);
            // Publish only after both projections have consumed the same owned receipt.
            if (colorsChanged) {
                for (var listener : pigmentListeners) {
                    try { listener.onPigmentPreferencesChanged(); } catch (RuntimeException ignored) { }
                }
            }
            if (textChanged) {
                for (var listener : monogramListeners) {
                    try { listener.onMonogramPreferencesChanged(); } catch (RuntimeException ignored) { }
                }
            }
        } catch (IllegalArgumentException invalid) { /* Keep the prior complete observation. */ }
        finally { java.util.Arrays.fill(payload, (byte) 0); }
    }
    public void addApplicationListener(OnApplicationMessageListener listener) {
        if (listener != null) applicationListeners.addIfAbsent(listener);
    }
    public void removeApplicationListener(OnApplicationMessageListener listener) {
        applicationListeners.remove(listener);
    }
    public void dispatchApplicationMessage(BridgeApplicationEventCodec.Event event) {
        if (PairedSyncCodec.isService(event.topic)
                && event.protobufType == 0 && !event.response && isConnected) {
            byte[] payload = event.payload();
            try {
                long now = System.currentTimeMillis();
                if (watchSettings.observe(WatchSettingsCodec.decodeObserved(payload, now), now)) {
                    for (OnWatchSettingsListener listener : watchSettingsListeners) {
                        try { listener.onWatchSettingsChanged(); } catch (RuntimeException ignored) { }
                    }
                }
            } catch (IllegalArgumentException invalid) { /* Keep prior valid reports. */ }
            finally { java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (NanoSystemSettingsDiagnostics.TOPIC.equals(event.topic)
                && event.protobufType == NanoSystemSettingsDiagnostics.ABOUT_RESPONSE && event.response) {
            // OperationalWatchService accepts this only from its child HAL. The HAL
            // forwards About only after exact peer-response UUID/type correlation.
            byte[] payload = event.payload();
            try { observeAbout(NanoSystemSettingsDiagnostics.decodeAbout(payload), System.currentTimeMillis()); }
            catch (IllegalArgumentException invalid) { /* Retain the previous valid observation. */ }
            finally { java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(event.topic)) {
            byte[] payload = event.payload();
            try {
                BulletinActionDecoder.Action action = BulletinActionDecoder.decode(event.protobufType, event.response, payload);
                if (action != null) {
                    switch (action.kind()) {
                        case DISMISS -> dispatchNotificationDismiss(action.publisherId(), action.recordId(), action.sectionId());
                        case REPLY -> dispatchNotificationReply(action.publisherId(), action.recordId(), action.sectionId(), action.identifier(), action.replyText());
                        case ACTION -> dispatchNotificationSupplementaryAction(action.publisherId(), action.recordId(), action.sectionId(), action.identifier());
                        case ACKNOWLEDGE -> dispatchNotificationAcknowledge(action.publisherId(), action.recordId(), action.sectionId());
                        case SNOOZE -> dispatchNotificationSnooze(action.publisherId(), action.recordId(), action.sectionId());
                        case REMOVE_BULLETIN -> dispatchNotificationRemoveBulletin(action.publisherId(), action.recordId(), action.sectionId());
                        case LIGHTS_OBSERVED -> {
                            if (action.played() != null) {
                                dispatchLightsObserved(action.publisherId(), action.sectionId(), action.replyToken(), action.played());
                            }
                        }
                    }
                }
            } catch (IllegalArgumentException invalid) {
                // Never execute an Android effect from malformed or unrecognized native data.
            } finally { java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(event.topic)) {
            byte[] payload = event.payload();
            try {
                BulletinSettingsDecoder.SettingEvent setting = BulletinSettingsDecoder.decode(
                        event.protobufType, event.response, payload);
                if (setting != null) {
                    switch (setting.kind()) {
                        case SET_SECTION_INFO_RESPONSE -> dispatchSectionInfoResponse();
                        case SET_SECTION_INFO -> dispatchSectionInfoUpdated(setting.sectionInfo());
                        case REMOVE_SECTION -> dispatchSectionRemoved(setting.sectionId());
                        case SET_ALERT_LEVEL -> dispatchAlertLevelChanged(
                                setting.sectionId(), setting.value(), Boolean.TRUE.equals(setting.mirror()));
                        case SET_GROUPING -> dispatchGroupingChanged(setting.sectionId(), setting.value());
                        case SET_SOUND -> dispatchSoundChanged(setting.sectionId(), setting.value());
                        case SET_CRITICAL_ALERT -> dispatchCriticalAlertChanged(setting.sectionId(), setting.value());
                    }
                }
            } catch (IllegalArgumentException invalid) {
                // Never apply Android settings changes from malformed or unrecognized native data.
            } finally { java.util.Arrays.fill(payload, (byte) 0); }
        }
        for (OnApplicationMessageListener listener : applicationListeners) {
            try { listener.onApplicationMessage(event); }
            catch (Exception ignored) { /* Keep independent consumers alive. */ }
        }
    }

    public interface OnFindMyPhoneListener {
        void onPingPhoneRequested();
    }

    public interface OnCallActionListener {
        void onCallAction(String callId, int action);
    }

    public interface OnDeviceStateListener {
        void onConnectionStateChanged(boolean connected, String deviceName);
        void onBatteryChanged(int percentage, boolean isCharging);
        void onActiveFaceChanged(String faceId);
    }

    private final List<OnNotificationActionListener> notificationListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnNotificationSettingsListener> notificationSettingsListeners = new CopyOnWriteArrayList<>();
    private final List<OnFindMyPhoneListener> findMyPhoneListeners = new CopyOnWriteArrayList<>();
    private final List<OnCallActionListener> callActionListeners = new CopyOnWriteArrayList<>();
    private final List<OnDeviceStateListener> stateListeners = new CopyOnWriteArrayList<>();

    private volatile boolean isConnected = false;
    record BatteryObservation(Integer percentage, Boolean charging, long observedAt) { }
    record DeviceObservation(NanoSystemSettingsDiagnostics.About about, BatteryObservation battery) { }
    private volatile DeviceObservation deviceObservation = new DeviceObservation(null,
            new BatteryObservation(null, null, 0));
    private volatile WatchHardwareProperties.Properties watchDeviceProperties;
    private volatile SysdiagnoseArchiveInventory.Snapshot sysdiagnoseInventory;
    private volatile WatchAppCatalogCodec.Snapshot watchApps;
    private volatile WatchStorageCodec.Snapshot watchStorage;
    private volatile WatchAccountsInfoCodec.Snapshot watchAccounts;
    private volatile WatchAccountSyncCodec.SyncSnapshot watchAccountSync;
    private volatile WatchAppPreferencesCodec.Snapshot watchAppPreferences;
    private volatile WatchAppInstallCodec.InstallSnapshot watchAppInstall;
    private volatile WatchAppInstallCodec.ProfilesSnapshot watchProfiles;
    private volatile WatchConnectivityCodec.LiveState watchConnectivity;
    private volatile WatchWalletSyncCodec.WalletSnapshot watchWallet;
    private volatile WatchWalletSyncCodec.ReadinessSnapshot watchReadinessLive;
    private volatile WatchReadinessProbe.ProbeResult watchReadinessProbe;
    private final AtomicLong watchReadinessRevision = new AtomicLong();
    interface OnWatchDevicePropertiesListener { void onWatchDevicePropertiesChanged(); }
    interface OnSysdiagnoseInventoryListener { void onSysdiagnoseInventoryChanged(); }
    interface OnWatchAppsListener { void onWatchAppsChanged(); }
    interface OnWatchStorageListener { void onWatchStorageChanged(); }
    interface OnWatchAccountsListener { void onWatchAccountsChanged(); }
    interface OnWatchAccountSyncListener { void onWatchAccountSyncChanged(); }
    interface OnAppleAccountVaultResetListener { void onAppleAccountVaultReset(); }
    interface OnWatchAppPreferencesListener { void onWatchAppPreferencesChanged(); }
    interface OnWatchAppInstallListener { void onWatchAppInstallChanged(); }
    interface OnWatchProfilesListener { void onWatchProfilesChanged(); }
    interface OnWatchConnectivityListener { void onWatchConnectivityChanged(); }
    interface OnWatchConnectivityEventListener { void onWatchConnectivityEvent(WatchConnectivityCodec.Event event); }
    interface OnWatchWalletListener { void onWatchWalletChanged(); }
    interface OnWatchReadinessListener { void onWatchReadinessChanged(); }
    private final CopyOnWriteArrayList<OnWatchDevicePropertiesListener> watchDevicePropertiesListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnSysdiagnoseInventoryListener> sysdiagnoseInventoryListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchAppsListener> watchAppsListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchStorageListener> watchStorageListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchAccountsListener> watchAccountsListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchAccountSyncListener> watchAccountSyncListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnAppleAccountVaultResetListener> appleAccountVaultResetListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchAppPreferencesListener> watchAppPreferencesListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchAppInstallListener> watchAppInstallListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchProfilesListener> watchProfilesListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchConnectivityListener> watchConnectivityListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchConnectivityEventListener> watchConnectivityEventListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchWalletListener> watchWalletListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnWatchReadinessListener> watchReadinessListeners = new CopyOnWriteArrayList<>();
    WatchHardwareProperties.Properties watchDeviceProperties() { return isConnected ? watchDeviceProperties : null; }
    SysdiagnoseArchiveInventory.Snapshot sysdiagnoseInventory() { return isConnected ? sysdiagnoseInventory : null; }
    WatchAppCatalogCodec.Snapshot watchApps(UUID pair, UUID epoch) {
        var value = watchApps;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchStorageCodec.Snapshot watchStorage(UUID pair, UUID epoch) {
        var value = watchStorage;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchAccountsInfoCodec.Snapshot watchAccounts(UUID pair, UUID epoch) {
        var value = watchAccounts;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchAccountSyncCodec.SyncSnapshot watchAccountSync(UUID pair, UUID epoch) {
        var value = watchAccountSync;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchAppPreferencesCodec.Snapshot watchAppPreferences(UUID pair, UUID epoch) {
        var value = watchAppPreferences;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchAppInstallCodec.InstallSnapshot watchAppInstall(UUID pair, UUID epoch) {
        var value = watchAppInstall;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchAppInstallCodec.ProfilesSnapshot watchProfiles(UUID pair, UUID epoch) {
        var value = watchProfiles;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchConnectivityCodec.LiveState watchConnectivity(UUID pair, UUID epoch) {
        var value = watchConnectivity;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchWalletSyncCodec.WalletSnapshot watchWallet(UUID pair, UUID epoch) {
        var value = watchWallet;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchWalletSyncCodec.ReadinessSnapshot watchReadinessLive(UUID pair, UUID epoch) {
        var value = watchReadinessLive;
        return isConnected && pair != null && epoch != null && value != null
                && value.pair() != null && value.epoch() != null
                && value.pair().equals(pair) && value.epoch().equals(epoch)
                ? value : null;
    }
    WatchReadinessProbe.ProbeResult watchReadinessProbe() {
        return watchReadinessProbe;
    }
    WatchWalletSyncCodec.ReadinessSnapshot mergedWatchReadinessSnapshot(UUID pair, UUID epoch) {
        WatchWalletSyncCodec.ReadinessSnapshot live = watchReadinessLive(pair, epoch);
        return WatchWalletSyncCodec.mergeReadinessSnapshots(
                live, watchReadinessProbe, watchReadinessRevision.get(), System.currentTimeMillis());
    }
    void addWatchDevicePropertiesListener(OnWatchDevicePropertiesListener listener) {
        if (listener != null) watchDevicePropertiesListeners.addIfAbsent(listener);
    }
    void removeWatchDevicePropertiesListener(OnWatchDevicePropertiesListener listener) {
        watchDevicePropertiesListeners.remove(listener);
    }
    void addSysdiagnoseInventoryListener(OnSysdiagnoseInventoryListener listener) {
        if (listener != null) sysdiagnoseInventoryListeners.addIfAbsent(listener);
    }
    void removeSysdiagnoseInventoryListener(OnSysdiagnoseInventoryListener listener) {
        sysdiagnoseInventoryListeners.remove(listener);
    }
    void addWatchAppsListener(OnWatchAppsListener listener) {
        if (listener != null) watchAppsListeners.addIfAbsent(listener);
    }
    void removeWatchAppsListener(OnWatchAppsListener listener) {
        watchAppsListeners.remove(listener);
    }
    void addWatchStorageListener(OnWatchStorageListener listener) {
        if (listener != null) watchStorageListeners.addIfAbsent(listener);
    }
    void removeWatchStorageListener(OnWatchStorageListener listener) {
        watchStorageListeners.remove(listener);
    }
    void addWatchAccountsListener(OnWatchAccountsListener listener) {
        if (listener != null) watchAccountsListeners.addIfAbsent(listener);
    }
    void removeWatchAccountsListener(OnWatchAccountsListener listener) {
        watchAccountsListeners.remove(listener);
    }
    void addWatchAccountSyncListener(OnWatchAccountSyncListener listener) {
        if (listener != null) watchAccountSyncListeners.addIfAbsent(listener);
    }
    void removeWatchAccountSyncListener(OnWatchAccountSyncListener listener) {
        watchAccountSyncListeners.remove(listener);
    }
    void addAppleAccountVaultResetListener(OnAppleAccountVaultResetListener listener) {
        if (listener != null) appleAccountVaultResetListeners.addIfAbsent(listener);
    }
    void removeAppleAccountVaultResetListener(OnAppleAccountVaultResetListener listener) {
        appleAccountVaultResetListeners.remove(listener);
    }
    void notifyAppleAccountVaultReset() {
        notifyAll(appleAccountVaultResetListeners, OnAppleAccountVaultResetListener::onAppleAccountVaultReset);
    }
    void addWatchAppPreferencesListener(OnWatchAppPreferencesListener listener) {
        if (listener != null) watchAppPreferencesListeners.addIfAbsent(listener);
    }
    void removeWatchAppPreferencesListener(OnWatchAppPreferencesListener listener) {
        watchAppPreferencesListeners.remove(listener);
    }
    void addWatchAppInstallListener(OnWatchAppInstallListener listener) {
        if (listener != null) watchAppInstallListeners.addIfAbsent(listener);
    }
    void removeWatchAppInstallListener(OnWatchAppInstallListener listener) {
        watchAppInstallListeners.remove(listener);
    }
    void addWatchProfilesListener(OnWatchProfilesListener listener) {
        if (listener != null) watchProfilesListeners.addIfAbsent(listener);
    }
    void removeWatchProfilesListener(OnWatchProfilesListener listener) {
        watchProfilesListeners.remove(listener);
    }
    void addWatchConnectivityListener(OnWatchConnectivityListener listener) {
        if (listener != null) watchConnectivityListeners.addIfAbsent(listener);
    }
    void removeWatchConnectivityListener(OnWatchConnectivityListener listener) {
        watchConnectivityListeners.remove(listener);
    }
    void addWatchConnectivityEventListener(OnWatchConnectivityEventListener listener) {
        if (listener != null) watchConnectivityEventListeners.addIfAbsent(listener);
    }
    void removeWatchConnectivityEventListener(OnWatchConnectivityEventListener listener) {
        watchConnectivityEventListeners.remove(listener);
    }
    void addWatchWalletListener(OnWatchWalletListener listener) {
        if (listener != null) watchWalletListeners.addIfAbsent(listener);
    }
    void removeWatchWalletListener(OnWatchWalletListener listener) {
        watchWalletListeners.remove(listener);
    }
    void addWatchReadinessListener(OnWatchReadinessListener listener) {
        if (listener != null) watchReadinessListeners.addIfAbsent(listener);
    }
    void removeWatchReadinessListener(OnWatchReadinessListener listener) {
        watchReadinessListeners.remove(listener);
    }
    private static <T> void notifyAll(CopyOnWriteArrayList<T> listeners, Consumer<T> action) {
        for (T listener : listeners) {
            try { action.accept(listener); } catch (RuntimeException ignored) { }
        }
    }
    void observeWatchConnectivity(WatchConnectivityCodec.LiveState state) {
        if (!isConnected || state == null) return;
        var previous = watchConnectivity;
        if (previous != null
                && previous.pair().equals(state.pair())
                && previous.epoch().equals(state.epoch())
                && state.revision() < previous.revision()) {
            return;
        }
        watchConnectivity = state;
        notifyAll(watchConnectivityListeners, OnWatchConnectivityListener::onWatchConnectivityChanged);
    }
    void dispatchWatchConnectivityEvent(WatchConnectivityCodec.Event event) {
        if (!isConnected || event == null) return;
        notifyAll(watchConnectivityEventListeners, listener -> listener.onWatchConnectivityEvent(event));
    }
    void clearWatchConnectivity() {
        boolean changed = watchConnectivity != null;
        watchConnectivity = null;
        if (changed) {
            notifyAll(watchConnectivityListeners, OnWatchConnectivityListener::onWatchConnectivityChanged);
        }
    }
    private static boolean isStaleRevision(
            UUID prevPair, UUID prevEpoch, long prevRev,
            UUID nextPair, UUID nextEpoch, long nextRev) {
        return prevPair != null && prevEpoch != null
                && prevPair.equals(nextPair)
                && prevEpoch.equals(nextEpoch)
                && nextRev < prevRev;
    }
    void observeWatchWallet(WatchWalletSyncCodec.WalletSnapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchWallet;
        if (previous != null && isStaleRevision(
                previous.pair(), previous.epoch(), previous.revision(),
                snapshot.pair(), snapshot.epoch(), snapshot.revision())) {
            return;
        }
        watchWallet = snapshot;
        notifyAll(watchWalletListeners, OnWatchWalletListener::onWatchWalletChanged);
    }
    void clearWatchWallet() {
        boolean changed = watchWallet != null;
        watchWallet = null;
        if (changed) {
            notifyAll(watchWalletListeners, OnWatchWalletListener::onWatchWalletChanged);
        }
    }
    void observeWatchReadinessLive(WatchWalletSyncCodec.ReadinessSnapshot snapshot) {
        if (!isConnected || snapshot == null || snapshot.pair() == null || snapshot.epoch() == null) return;
        var previous = watchReadinessLive;
        if (previous != null && isStaleRevision(
                previous.pair(), previous.epoch(), previous.revision(),
                snapshot.pair(), snapshot.epoch(), snapshot.revision())) {
            return;
        }
        watchReadinessLive = snapshot;
        watchReadinessRevision.incrementAndGet();
        notifyAll(watchReadinessListeners, OnWatchReadinessListener::onWatchReadinessChanged);
    }
    void observeWatchReadinessProbe(WatchReadinessProbe.ProbeResult probe) {
        if (probe == null) return;
        watchReadinessProbe = probe;
        watchReadinessRevision.incrementAndGet();
        notifyAll(watchReadinessListeners, OnWatchReadinessListener::onWatchReadinessChanged);
    }
    void clearWatchReadinessLive() {
        boolean changed = watchReadinessLive != null;
        watchReadinessLive = null;
        if (changed) {
            watchReadinessRevision.incrementAndGet();
            notifyAll(watchReadinessListeners, OnWatchReadinessListener::onWatchReadinessChanged);
        }
    }
    void clearWatchReadinessAll() {
        boolean changed = watchReadinessLive != null || watchReadinessProbe != null;
        watchReadinessLive = null;
        watchReadinessProbe = null;
        if (changed) {
            watchReadinessRevision.incrementAndGet();
            notifyAll(watchReadinessListeners, OnWatchReadinessListener::onWatchReadinessChanged);
        }
    }
    void observeWatchAppInstall(WatchAppInstallCodec.InstallSnapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchAppInstall;
        if (previous != null
                && previous.pair().equals(snapshot.pair())
                && previous.epoch().equals(snapshot.epoch())
                && previous.installId().equals(snapshot.installId())
                && snapshot.revision() < previous.revision()) {
            return;
        }
        watchAppInstall = snapshot;
        notifyAll(watchAppInstallListeners, OnWatchAppInstallListener::onWatchAppInstallChanged);
    }
    void clearWatchAppInstall() {
        boolean changed = watchAppInstall != null;
        watchAppInstall = null;
        if (changed) {
            notifyAll(watchAppInstallListeners, OnWatchAppInstallListener::onWatchAppInstallChanged);
        }
    }
    void observeWatchProfiles(WatchAppInstallCodec.ProfilesSnapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchProfiles;
        if (previous != null
                && previous.pair().equals(snapshot.pair())
                && previous.epoch().equals(snapshot.epoch())
                && snapshot.revision() < previous.revision()) {
            return;
        }
        watchProfiles = snapshot;
        notifyAll(watchProfilesListeners, OnWatchProfilesListener::onWatchProfilesChanged);
    }
    void clearWatchProfiles() {
        boolean changed = watchProfiles != null;
        watchProfiles = null;
        if (changed) {
            notifyAll(watchProfilesListeners, OnWatchProfilesListener::onWatchProfilesChanged);
        }
    }
    void observeWatchApps(WatchAppCatalogCodec.Snapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchApps;
        if (previous != null
                && previous.pair().equals(snapshot.pair())
                && previous.epoch().equals(snapshot.epoch())
                && snapshot.revision() < previous.revision()) {
            return;
        }
        watchApps = snapshot;
        notifyAll(watchAppsListeners, OnWatchAppsListener::onWatchAppsChanged);
    }
    void clearWatchApps() {
        boolean changed = watchApps != null;
        watchApps = null;
        if (changed) {
            notifyAll(watchAppsListeners, OnWatchAppsListener::onWatchAppsChanged);
        }
    }
    void observeWatchStorage(WatchStorageCodec.Snapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchStorage;
        if (previous != null
                && previous.pair().equals(snapshot.pair())
                && previous.epoch().equals(snapshot.epoch())
                && snapshot.revision() < previous.revision()) {
            return;
        }
        watchStorage = snapshot;
        notifyAll(watchStorageListeners, OnWatchStorageListener::onWatchStorageChanged);
    }
    void clearWatchStorage() {
        boolean changed = watchStorage != null;
        watchStorage = null;
        if (changed) {
            notifyAll(watchStorageListeners, OnWatchStorageListener::onWatchStorageChanged);
        }
    }
    void observeWatchAccounts(WatchAccountsInfoCodec.Snapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchAccounts;
        if (previous != null && isStaleRevision(
                previous.pair(), previous.epoch(), previous.revision(),
                snapshot.pair(), snapshot.epoch(), snapshot.revision())) {
            return;
        }
        watchAccounts = snapshot;
        notifyAll(watchAccountsListeners, OnWatchAccountsListener::onWatchAccountsChanged);
    }
    void clearWatchAccounts() {
        boolean changed = watchAccounts != null;
        watchAccounts = null;
        if (changed) {
            notifyAll(watchAccountsListeners, OnWatchAccountsListener::onWatchAccountsChanged);
        }
    }
    void observeWatchAccountSync(WatchAccountSyncCodec.SyncSnapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchAccountSync;
        if (previous != null && isStaleRevision(
                previous.pair(), previous.epoch(), previous.revision(),
                snapshot.pair(), snapshot.epoch(), snapshot.revision())) {
            return;
        }
        watchAccountSync = snapshot;
        notifyAll(watchAccountSyncListeners, OnWatchAccountSyncListener::onWatchAccountSyncChanged);
    }
    void clearWatchAccountSync() {
        boolean changed = watchAccountSync != null;
        watchAccountSync = null;
        if (changed) {
            notifyAll(watchAccountSyncListeners, OnWatchAccountSyncListener::onWatchAccountSyncChanged);
        }
    }
    void observeWatchAppPreferences(WatchAppPreferencesCodec.Snapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        var previous = watchAppPreferences;
        if (previous != null
                && previous.pair().equals(snapshot.pair())
                && previous.epoch().equals(snapshot.epoch())
                && snapshot.revision() < previous.revision()) {
            return;
        }
        watchAppPreferences = snapshot;
        notifyAll(watchAppPreferencesListeners, OnWatchAppPreferencesListener::onWatchAppPreferencesChanged);
    }
    void clearWatchAppPreferences() {
        boolean changed = watchAppPreferences != null;
        watchAppPreferences = null;
        if (changed) {
            notifyAll(watchAppPreferencesListeners, OnWatchAppPreferencesListener::onWatchAppPreferencesChanged);
        }
    }
    void observeWatchDeviceProperties(WatchHardwareProperties.Properties next) {
        if (!isConnected || next == null || next.isEmpty()) return;
        WatchHardwareProperties.Properties previous = watchDeviceProperties;
        WatchHardwareProperties.Properties merged = previous == null ? next : previous.merge(next);
        if (Objects.equals(previous, merged)) return;
        watchDeviceProperties = merged;
        for (var listener : watchDevicePropertiesListeners) {
            try { listener.onWatchDevicePropertiesChanged(); } catch (RuntimeException ignored) { }
        }
    }
    void observeSysdiagnoseInventory(SysdiagnoseArchiveInventory.Snapshot snapshot) {
        if (!isConnected || snapshot == null) return;
        sysdiagnoseInventory = snapshot;
        for (var listener : sysdiagnoseInventoryListeners) {
            try { listener.onSysdiagnoseInventoryChanged(); } catch (RuntimeException ignored) { }
        }
    }
    private volatile String currentFaceId;
    private volatile ClockFaceObservationCodec.Observation clockFaces;
    interface OnClockFacesListener { void onClockFacesChanged(); }
    private final CopyOnWriteArrayList<OnClockFacesListener> clockFaceListeners = new CopyOnWriteArrayList<>();
    ClockFaceObservationCodec.Observation clockFaces() { return clockFaces; }
    void addClockFacesListener(OnClockFacesListener listener) { clockFaceListeners.addIfAbsent(listener); }
    void removeClockFacesListener(OnClockFacesListener listener) { clockFaceListeners.remove(listener); }
    void observeClockFaces(ClockFaceObservationCodec.Observation value) {
        if (!isConnected) return;
        var previous = clockFaces;
        if (previous != null && previous.pair().equals(value.pair()) && previous.epoch().equals(value.epoch())
                && value.observedAt() < previous.observedAt()) return;
        clockFaces = value;
        updateActiveFace(value.selectionKnown() ? value.selected() : null);
        for (OnClockFacesListener listener : clockFaceListeners) {
            try { listener.onClockFacesChanged(); } catch (RuntimeException ignored) { }
        }
    }
    interface OnWatchSettingsListener { void onWatchSettingsChanged(); }
    private final CopyOnWriteArrayList<OnWatchSettingsListener> watchSettingsListeners = new CopyOnWriteArrayList<>();
    private final WatchSettingsObservation watchSettings = new WatchSettingsObservation();
    java.util.Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> watchSettings() {
        return watchSettings.snapshot();
    }
    void addWatchSettingsListener(OnWatchSettingsListener listener) { watchSettingsListeners.addIfAbsent(listener); }
    void removeWatchSettingsListener(OnWatchSettingsListener listener) { watchSettingsListeners.remove(listener); }
    interface OnPhoneFindStateListener { void onPhoneFindStateChanged(); }
    private final CopyOnWriteArrayList<OnPhoneFindStateListener> phoneFindListeners = new CopyOnWriteArrayList<>();
    private volatile PhoneFindObservation phoneFindObservation;
    PhoneFindObservation phoneFindObservation() { return phoneFindObservation; }
    void addPhoneFindListener(OnPhoneFindStateListener listener) { phoneFindListeners.addIfAbsent(listener); }
    void removePhoneFindListener(OnPhoneFindStateListener listener) { phoneFindListeners.remove(listener); }
    void observePhoneFind(PhoneFindObservation observation) {
        phoneFindObservation = observation;
        refreshPhoneFindState();
    }
    void refreshPhoneFindState() {
        for (OnPhoneFindStateListener listener : phoneFindListeners) {
            try { listener.onPhoneFindStateChanged(); } catch (RuntimeException ignored) { }
        }
    }
    record HealthSummaryObservation(UUID pair, UUID epoch, long observedAt,
                                    HealthObservationSummary.Snapshot snapshot,
                                    HealthDashboardProjector.Snapshot dashboard,
                                    String dashboardJson) {
        @Override public String toString() { return "Health summary observation (values withheld)"; }
    }
    record LiveHeartRateObservation(UUID pair, UUID epoch, double bpm, long sampleTimestampMs,
                                    long receivedAtMs, boolean speculative) {
        @Override public String toString() { return "Live heart rate observation (values withheld)"; }
    }
    interface OnHealthSummaryListener { void onHealthSummaryChanged(); }
    private final CopyOnWriteArrayList<OnHealthSummaryListener> healthSummaryListeners = new CopyOnWriteArrayList<>();
    private volatile HealthSummaryObservation healthSummary;
    private volatile LiveHeartRateObservation liveHeartRate;
    private volatile boolean liveHeartRateMonitorActive = false;
    private volatile String watchWorkoutTriggerStatus = "IDLE";
    private volatile long healthSyncCompletedAtMs = 0L;

    HealthSummaryObservation healthSummary(UUID pair, UUID epoch) {
        var value = healthSummary;
        return isConnected && value != null && value.pair().equals(pair) && value.epoch().equals(epoch) ? value : null;
    }
    LiveHeartRateObservation liveHeartRate(UUID pair, UUID epoch) {
        var value = liveHeartRate;
        return isConnected && value != null && value.pair().equals(pair) && value.epoch().equals(epoch) ? value : null;
    }
    boolean isLiveHeartRateMonitorActive() { return isConnected && liveHeartRateMonitorActive; }
    String watchWorkoutTriggerStatus() { return isConnected ? watchWorkoutTriggerStatus : "IDLE"; }
    long healthSyncCompletedAtMs() { return healthSyncCompletedAtMs; }

    void addHealthSummaryListener(OnHealthSummaryListener listener) { healthSummaryListeners.addIfAbsent(listener); }
    void removeHealthSummaryListener(OnHealthSummaryListener listener) { healthSummaryListeners.remove(listener); }
    private void notifyHealthListeners() {
        for (OnHealthSummaryListener listener : healthSummaryListeners) {
            try { listener.onHealthSummaryChanged(); } catch (RuntimeException ignored) { }
        }
    }
    void observeHealthSummary(UUID pair, UUID epoch, HealthObservationSummary.Snapshot snapshot) {
        if (!isConnected || pair == null || epoch == null || snapshot == null) return;
        healthSummary = new HealthSummaryObservation(pair, epoch, System.currentTimeMillis(), snapshot, null, null);
        healthSyncCompletedAtMs = System.currentTimeMillis();
        notifyHealthListeners();
    }
    void observeHealthDashboard(UUID pair, UUID epoch, HealthDashboardProjector.Snapshot dashboard) {
        if (!isConnected || pair == null || epoch == null || dashboard == null) return;
        String json = HealthDashboardJsonCodec.encode(dashboard);
        long now = System.currentTimeMillis();
        healthSummary = new HealthSummaryObservation(
                pair, epoch, now, dashboard.observationSummary(), dashboard, json);
        healthSyncCompletedAtMs = now;
        notifyHealthListeners();
    }
    void observeLiveHeartRate(UUID pair, UUID epoch, double bpm, long sampleTimestampMs, boolean speculative) {
        if (!isConnected || pair == null || epoch == null || !Double.isFinite(bpm) || bpm < 20.0 || bpm > 250.0) return;
        long now = System.currentTimeMillis();
        var prev = liveHeartRate;
        if (prev != null && prev.pair().equals(pair) && prev.epoch().equals(epoch)
                && sampleTimestampMs < prev.sampleTimestampMs()) {
            return;
        }
        liveHeartRate = new LiveHeartRateObservation(pair, epoch, bpm, sampleTimestampMs, now, speculative);
        notifyHealthListeners();
    }
    void setLiveHeartRateMonitorActive(boolean active) {
        if (liveHeartRateMonitorActive == active) return;
        liveHeartRateMonitorActive = active;
        notifyHealthListeners();
    }
    void setWatchWorkoutTriggerStatus(String status) {
        String safe = status == null ? "IDLE" : status;
        if (safe.equals(watchWorkoutTriggerStatus)) return;
        watchWorkoutTriggerStatus = safe;
        notifyHealthListeners();
    }
    void markHealthSyncCompleted() {
        healthSyncCompletedAtMs = System.currentTimeMillis();
        notifyHealthListeners();
    }
    void clearHealthSummary() {
        boolean changed = healthSummary != null || liveHeartRate != null || liveHeartRateMonitorActive
                || !"IDLE".equals(watchWorkoutTriggerStatus);
        healthSummary = null;
        liveHeartRate = null;
        liveHeartRateMonitorActive = false;
        watchWorkoutTriggerStatus = "IDLE";
        if (changed) notifyHealthListeners();
    }

    private BridgeIpcDispatcher() {
    }

    // --- Listener Registration ---

    public void addNotificationListener(OnNotificationActionListener listener) {
        if (listener != null) notificationListeners.add(listener);
    }

    public void removeNotificationListener(OnNotificationActionListener listener) {
        notificationListeners.remove(listener);
    }

    public void addNotificationSettingsListener(OnNotificationSettingsListener listener) {
        if (listener != null) notificationSettingsListeners.addIfAbsent(listener);
    }

    public void removeNotificationSettingsListener(OnNotificationSettingsListener listener) {
        notificationSettingsListeners.remove(listener);
    }

    public void addFindMyPhoneListener(OnFindMyPhoneListener listener) {
        if (listener != null) findMyPhoneListeners.add(listener);
    }

    public void removeFindMyPhoneListener(OnFindMyPhoneListener listener) {
        findMyPhoneListeners.remove(listener);
    }

    public void addCallActionListener(OnCallActionListener listener) {
        if (listener != null) callActionListeners.add(listener);
    }

    public void removeCallActionListener(OnCallActionListener listener) {
        callActionListeners.remove(listener);
    }

    public void addStateListener(OnDeviceStateListener listener) {
        if (listener != null) {
            stateListeners.add(listener);
        listener.onConnectionStateChanged(isConnected, "Apple Watch");
            BatteryObservation snapshot = deviceObservation.battery();
            if (snapshot.percentage() != null) listener.onBatteryChanged(snapshot.percentage(), Boolean.TRUE.equals(snapshot.charging()));
            if (currentFaceId != null) listener.onActiveFaceChanged(currentFaceId);
        }
    }

    public void removeStateListener(OnDeviceStateListener listener) {
        stateListeners.remove(listener);
    }

    // --- Dispatch incoming events from Watch ---

    public void dispatchNotificationDismiss(String publisherBulletinId, String recordId, String sectionId) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onDismiss(publisherBulletinId, recordId, sectionId);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchNotificationReply(String publisherBulletinId, String recordId, String sectionId, String identifier, String replyText) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onReply(publisherBulletinId, recordId, sectionId, identifier, replyText);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchNotificationSupplementaryAction(String publisherBulletinId, String recordId, String sectionId, String identifier) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onSupplementaryAction(publisherBulletinId, recordId, sectionId, identifier);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchNotificationAcknowledge(String publisherBulletinId, String recordId, String sectionId) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onAcknowledge(publisherBulletinId, recordId, sectionId);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchNotificationSnooze(String publisherBulletinId, String recordId, String sectionId) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onSnooze(publisherBulletinId, recordId, sectionId);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchNotificationRemoveBulletin(String publisherBulletinId, String recordId, String sectionId) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onRemoveBulletin(publisherBulletinId, recordId, sectionId);
            } catch (Exception ignored) {}
        }
    }

    public void dispatchLightsObserved(String publisherBulletinId, String sectionId, String replyToken, Boolean played) {
        for (OnNotificationActionListener l : notificationListeners) {
            try {
                l.onLightsObserved(publisherBulletinId, sectionId, replyToken, played);
            } catch (Exception ignored) {}
        }
    }

    private void dispatchSectionInfoResponse() {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onSetSectionInfoResponse(); } catch (Exception ignored) {}
        }
    }

    private void dispatchSectionInfoUpdated(BulletinDistributorCodec.SectionInfo sectionInfo) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onSectionInfoUpdated(sectionInfo); } catch (Exception ignored) {}
        }
    }

    private void dispatchSectionRemoved(String sectionId) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onSectionRemoved(sectionId); } catch (Exception ignored) {}
        }
    }

    private void dispatchAlertLevelChanged(String sectionId, int level, boolean mirror) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onAlertLevelChanged(sectionId, level, mirror); } catch (Exception ignored) {}
        }
    }

    private void dispatchGroupingChanged(String sectionId, int grouping) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onGroupingChanged(sectionId, grouping); } catch (Exception ignored) {}
        }
    }

    private void dispatchSoundChanged(String sectionId, int sound) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onSoundChanged(sectionId, sound); } catch (Exception ignored) {}
        }
    }

    private void dispatchCriticalAlertChanged(String sectionId, int criticalAlertSetting) {
        for (OnNotificationSettingsListener l : notificationSettingsListeners) {
            try { l.onCriticalAlertChanged(sectionId, criticalAlertSetting); } catch (Exception ignored) {}
        }
    }

    public void dispatchPingPhone() {
        for (OnFindMyPhoneListener l : findMyPhoneListeners) {
            try {
                l.onPingPhoneRequested();
            } catch (Exception ignored) {}
        }
    }

    public void dispatchCallAction(String callId, int action) {
        for (OnCallActionListener l : callActionListeners) {
            try {
                l.onCallAction(callId, action);
            } catch (Exception ignored) {}
        }
    }

    public void updateConnectionState(boolean connected, String deviceName) {
        if (!connected) deviceObservation = new DeviceObservation(null, new BatteryObservation(null, null, 0));
        if (!connected) { clockFaces = null; currentFaceId = null; }
        if (!connected) {
            watchDeviceProperties = null; sysdiagnoseInventory = null; watchApps = null; watchStorage = null;
            watchAccounts = null; watchAccountSync = null; watchAppPreferences = null; watchAppInstall = null;
            watchProfiles = null; watchConnectivity = null; watchWallet = null;
            if (watchReadinessLive != null) {
                watchReadinessLive = null;
                watchReadinessRevision.incrementAndGet();
            }
        }
        this.isConnected = connected;
        if (!connected) watchSettings.clear();
        if (!connected) { pigments.clear(); pigmentMirror = null; }
        if (!connected) { monograms.clear(); monogramMirror = null; }
        if (!connected) {
            healthSummary = null;
            liveHeartRate = null;
            liveHeartRateMonitorActive = false;
            watchWorkoutTriggerStatus = "IDLE";
        }
        for (OnDeviceStateListener l : stateListeners) {
            try {
                l.onConnectionStateChanged(connected, deviceName);
            } catch (Exception ignored) {}
        }
    }

    public void updateBattery(int percent, boolean charging) {
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("Invalid battery percentage");
        publishDevice(new DeviceObservation(null, new BatteryObservation(percent, charging, System.currentTimeMillis())));
    }

    void observeAbout(NanoSystemSettingsDiagnostics.About about, long observedAt) {
        Long capacity = about.batteryCapacity();
        // Exact MobileGestalt uses IOPSGetPercentRemaining; 101 is its failure sentinel.
        Integer percent = capacity != null && capacity >= 0 && capacity <= 100 ? capacity.intValue() : null;
        publishDevice(new DeviceObservation(about, new BatteryObservation(percent, about.charging(), observedAt)));
    }

    BatteryObservation batteryObservation() { return deviceObservation.battery(); }
    DeviceObservation deviceObservation() { return deviceObservation; }

    private void publishDevice(DeviceObservation device) {
        deviceObservation = device;
        BatteryObservation observation = device.battery();
        for (OnDeviceStateListener l : stateListeners) {
            try {
                l.onBatteryChanged(observation.percentage() == null ? -1 : observation.percentage(),
                        Boolean.TRUE.equals(observation.charging()));
            } catch (Exception ignored) {}
        }
    }

    public void updateActiveFace(String faceId) {
        this.currentFaceId = faceId;
        for (OnDeviceStateListener l : stateListeners) {
            try {
                l.onActiveFaceChanged(faceId);
            } catch (Exception ignored) {}
        }
    }

    // --- Outgoing Commands from Android / Companion to Watch ---

    public synchronized byte[] createBulletinPayload(
            String title,
            String message,
            String sectionId,
            String sectionDisplayName,
            boolean sound) {
        return createBulletinPayload(title, message, sectionId, sectionDisplayName, sound, null, null, null);
    }

    public synchronized byte[] createBulletinPayload(String title, String message, String sectionId,
            String sectionDisplayName, boolean sound, String publisherId, String recordId, String replyToken) {
        return createBulletinPayload(title, message, sectionId, sectionDisplayName, sound, publisherId, recordId, replyToken, null);
    }
    public synchronized byte[] createBulletinPayload(String title, String message, String sectionId,
            String sectionDisplayName, boolean sound, String publisherId, String recordId, String replyToken, String replyActionId) {
        return createBulletinPayload(title, null, message, sectionId, sectionDisplayName, sound, sound,
                BulletinDistributorCodec.UPDATE_TYPE_ADD, publisherId, recordId, replyToken, replyActionId, List.of());
    }

    public synchronized byte[] createBulletinPayload(
            String title,
            String subtitle,
            String message,
            String sectionId,
            String sectionDisplayName,
            boolean sound,
            boolean turnsOnDisplay,
            int updateType,
            String publisherId,
            String recordId,
            String replyToken,
            String replyActionId,
            List<BulletinDistributorCodec.SupplementaryAction> actions) {
        return createBulletinPayload(title, subtitle, message, sectionId, sectionDisplayName, sound,
                turnsOnDisplay, updateType, publisherId, recordId, replyToken, replyActionId, actions, null);
    }

    /** Extended verified {@code BLTPBBulletin} and request delivery options. */
    public record BulletinOptions(
            boolean shouldPlayLightsAndSirens,
            boolean includesSound,
            boolean turnsOnDisplay,
            Double publicationDate,
            String dismissalId,
            String threadId,
            boolean suppressDelayForForwardedBulletins,
            BulletinDistributorCodec.SectionIcon icon,
            Integer interruptionLevel,
            BulletinDistributorCodec.CommunicationContext communicationContext,
            boolean hasSubordinateIcon) { }

    public synchronized byte[] createBulletinPayload(
            String title,
            String subtitle,
            String message,
            String sectionId,
            String sectionDisplayName,
            boolean sound,
            boolean turnsOnDisplay,
            int updateType,
            String publisherId,
            String recordId,
            String replyToken,
            String replyActionId,
            List<BulletinDistributorCodec.SupplementaryAction> actions, byte[] image) {
        return createBulletinPayload(title, subtitle, message, sectionId, sectionDisplayName,
                updateType, publisherId, recordId, replyToken, replyActionId, actions, image,
                new BulletinOptions(sound, sound, turnsOnDisplay, null, null, null, false, null, null, null, false));
    }

    public synchronized byte[] createBulletinPayload(
            String title,
            String subtitle,
            String message,
            String sectionId,
            String sectionDisplayName,
            int updateType,
            String publisherId,
            String recordId,
            String replyToken,
            String replyActionId,
            List<BulletinDistributorCodec.SupplementaryAction> actions,
            byte[] image,
            BulletinOptions options) {
        if (options == null) {
            throw new IllegalArgumentException("Missing bulletin options");
        }
        String resolvedPublisherId = publisherId != null ? publisherId : UUID.randomUUID().toString();
        String resolvedRecordId = recordId != null ? recordId : UUID.randomUUID().toString();
        String resolvedReplyToken = replyToken != null ? replyToken : UUID.randomUUID().toString();
        BulletinDistributorCodec.Bulletin bulletin = new BulletinDistributorCodec.Bulletin(
                UUID.randomUUID().toString(),
                sectionId,
                sectionDisplayName,
                title,
                subtitle,
                message,
                resolvedPublisherId,
                resolvedRecordId,
                resolvedReplyToken,
                options.includesSound(),
                2,
                System.currentTimeMillis())
                .withTurnsOnDisplay(options.turnsOnDisplay());
        if (options.publicationDate() != null) bulletin.withPublicationDate(options.publicationDate());
        if (options.dismissalId() != null) bulletin.withDismissalId(options.dismissalId());
        if (options.threadId() != null) bulletin.withThreadId(options.threadId());
        if (options.suppressDelayForForwardedBulletins()) bulletin.withSuppressDelayForForwardedBulletins(true);
        if (options.icon() != null) bulletin.withIcon(options.icon());
        if (options.interruptionLevel() != null) bulletin.withInterruptionLevel(options.interruptionLevel());
        if (options.communicationContext() != null) bulletin.withCommunicationContext(options.communicationContext());
        if (options.hasSubordinateIcon()) bulletin.withHasSubordinateIcon(true);
        if (image != null) bulletin.withImage(image);
        if (replyActionId != null) bulletin.withTextInputAction(new BulletinDistributorCodec.TextInputAction(
                replyActionId, notificationReplyLabel, notificationSendLabel));
        if (actions != null) {
            for (BulletinDistributorCodec.SupplementaryAction action : actions) {
                bulletin.addSupplementaryAction(action);
            }
        }

        BulletinDistributorCodec.BulletinRequest request = new BulletinDistributorCodec.BulletinRequest(
                bulletin, options.shouldPlayLightsAndSirens(), System.currentTimeMillis(), updateType);

        // HAL owns the native session UUID/state/sequence and appends its trailer at send time.
        return request.encode();
    }

    public byte[] createActiveFaceSyncPayload(String faceId) {
        PreferencesSyncCodec.UserDefaultsMessage msg =
                PreferencesSyncCodec.createActiveFaceSync(faceId);
        return msg.encode();
    }

    public byte[] createPingWatchPayload() {
        return new FindMyLocalDeviceCodec.PlaySoundRequest(System.currentTimeMillis() / 1000.0, null).encode();
    }

    public byte[] createIncomingCallPayload(String callId, String callerName, String callerNumber, boolean isVideo) {
        TelephonyRelayCodec.IncomingCallAlert alert =
                new TelephonyRelayCodec.IncomingCallAlert(callId, callerName, callerNumber, isVideo);
        return alert.encode();
    }

    public boolean isConnected() {
        return isConnected;
    }

    public int getBatteryPercentage() {
        Integer value = deviceObservation.battery().percentage();
        return value == null ? -1 : value;
    }

    public boolean isCharging() {
        return Boolean.TRUE.equals(deviceObservation.battery().charging());
    }

    public interface OutboundTransportSink {
        void sendApplicationProtobuf(String topic, int protobufType, byte[] payload);
    }

    private OutboundTransportSink outboundSink;

    public void setOutboundSink(OutboundTransportSink sink) {
        this.outboundSink = sink;
    }

    public OutboundTransportSink getOutboundSink() {
        return outboundSink;
    }

    public boolean sendBulletin(
            String title,
            String message,
            String sectionId,
            String sectionDisplayName,
            boolean sound) {
        byte[] payload = createBulletinPayload(title, message, sectionId, sectionDisplayName, sound);
        if (outboundSink != null) {
            outboundSink.sendApplicationProtobuf(
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_ADD_BULLETIN,
                    payload);
            return true;
        }
        return false;
    }

    public boolean sendPingWatch() {
        byte[] payload = createPingWatchPayload();
        if (outboundSink != null) {
            outboundSink.sendApplicationProtobuf(
                    IdsApplicationRoute.FIND_MY_LOCAL_SERVICE,
                    FindMyLocalDeviceCodec.TYPE_PLAY_SOUND,
                    payload);
            return true;
        }
        return false;
    }

    public boolean sendActiveFace(String faceId) {
        byte[] payload = createActiveFaceSyncPayload(faceId);
        if (outboundSink != null) {
            outboundSink.sendApplicationProtobuf(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    0,
                    payload);
            return true;
        }
        return false;
    }

    public boolean sendIncomingCall(String callId, String callerName, String callerNumber, boolean isVideo) {
        byte[] payload = createIncomingCallPayload(callId, callerName, callerNumber, isVideo);
        if (outboundSink != null) {
            outboundSink.sendApplicationProtobuf(
                    IdsApplicationRoute.TELEPHONY_SERVICE,
                    1,
                    payload);
            return true;
        }
        return false;
    }

    public String getCurrentFaceId() {
        return currentFaceId;
    }
}
