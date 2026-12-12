package dev.applewatchandroid.bridge;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Persistent phone-side forwarding policy, per-app Watch notification preferences, and content-free Companion projection. */
final class NotificationRelaySettings {
    static final String COMPANION_PACKAGE = "dev.applewatchandroid.companion.apple_watch_companion";
    static final int MAX_ICON_BATCH_PACKAGES = 32;
    private static final String KEY_ALERT_LEVEL_PREFIX = "alert_level.";
    private static final String KEY_GROUPING_PREFIX = "grouping.";
    private static final String KEY_SOUND_PREFIX = "sound.";
    private static final String KEY_CUSTOMIZED_APPS = "customized_apps";
    private static final String KEY_SCREEN_ON_MODE = "screen_on_mode";
    private static final String KEY_MIRROR_DND = "mirror_dnd";
    private static final String KEY_WATCH_NOTIF_PHONE_WRITE_MS_PREFIX = "watch_notif_phone_write_ms.";
    private static final long APP_CACHE_TTL_MS = 60_000L;
    private static final String MISSING_LABEL = "";
    private static final Object PREFS_LOCK = new Object();
    private static final Object APP_CACHE_LOCK = new Object();
    private static long mutationSeq = 0L;
    private static long catalogRevision = 1L;
    private static long lastGlobalPhoneMutationSeq = 0L;
    private static final Map<String, Long> lastPackagePhoneMutationSeq = new HashMap<>();
    private static Map<String, String> cachedLauncherApps = Collections.emptyMap();
    private static final Map<String, String> cachedPackageLabels = new HashMap<>();
    private static long launcherCacheUpdatedAtMs = -APP_CACHE_TTL_MS;

    /**
     * Binary-verified native watchOS notification settings synced via {@code NanoPreferencesSync}
     * ({@code SET_WATCH_SETTING:}) and persisted locally for Companion UI projection.
     */
    enum WatchNotificationSetting {
        NOTIFICATION_INDICATOR(
                "notificationIndicator",
                "watch_notif_indicator",
                "watchNotificationIndicator",
                WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR,
                true),
        SHOW_SUMMARY_WHEN_LOCKED(
                "showSummaryWhenLocked",
                "watch_notif_show_summary_when_locked",
                "watchShowSummaryWhenLocked",
                WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS,
                true),
        TAP_TO_SHOW_FULL_NOTIFICATION(
                "tapToShowFullNotification",
                "watch_notif_tap_to_show_full",
                "watchTapToShowFullNotification",
                WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY,
                false),
        COVER_TO_MUTE(
                "coverToMute",
                "watch_notif_cover_to_mute",
                "watchCoverToMute",
                WatchSettingsCodec.Setting.COVER_TO_MUTE,
                true);

        private final String ipcName;
        private final String prefKey;
        private final String stateKey;
        private final WatchSettingsCodec.Setting codecSetting;
        private final boolean defaultValue;

        WatchNotificationSetting(
                String ipcName,
                String prefKey,
                String stateKey,
                WatchSettingsCodec.Setting codecSetting,
                boolean defaultValue) {
            this.ipcName = ipcName;
            this.prefKey = prefKey;
            this.stateKey = stateKey;
            this.codecSetting = codecSetting;
            this.defaultValue = defaultValue;
        }

        String ipcName() { return ipcName; }
        String prefKey() { return prefKey; }
        String stateKey() { return stateKey; }
        WatchSettingsCodec.Setting codecSetting() { return codecSetting; }
        boolean defaultValue() { return defaultValue; }

        static WatchNotificationSetting fromIpcName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Missing Watch notification setting");
            }
            for (WatchNotificationSetting value : values()) {
                if (value.ipcName.equals(name)) {
                    return value;
                }
            }
            throw new IllegalArgumentException("Unknown Watch notification setting");
        }

        static WatchNotificationSetting fromCodecSetting(WatchSettingsCodec.Setting setting) {
            if (setting == null) {
                return null;
            }
            for (WatchNotificationSetting value : values()) {
                if (value.codecSetting == setting) {
                    return value;
                }
            }
            return null;
        }
    }

    /** Immutable per-app catalog row used by {@code listNotificationApps}. */
    record AppCatalogEntry(
            String packageName,
            String label,
            boolean enabled,
            boolean observed,
            AppWatchPreferences prefs) { }

    /** Atomic snapshot of the app catalog, revision counter, and summary counts. */
    record AppCatalogSnapshot(
            List<AppCatalogEntry> apps,
            long catalogRevision,
            int blockedCount,
            int quietCount) { }

    /** Immutable committed snapshot of per-app Watch settings and phone forwarding permission. */
    record WatchSettingSnapshot(AppWatchPreferences prefs, boolean phoneAllows, long mutationSeq) {
        WatchSettingSnapshot(AppWatchPreferences prefs, boolean phoneAllows) {
            this(prefs, phoneAllows, 0L);
        }

        boolean allowsNotifications() {
            return phoneAllows && prefs.allowsNotifications();
        }
    }

    /**
     * Per-app Watch notification preferences synced bidirectionally over
     * {@code com.apple.private.alloy.bulletindistributor.settings}.
     */
    record AppWatchPreferences(int alertLevel, int grouping, boolean soundEnabled) {
        static final AppWatchPreferences DEFAULT = new AppWatchPreferences(
                BulletinDistributorCodec.ALERT_LEVEL_ALL,
                BulletinDistributorCodec.GROUPING_DEFAULT,
                true);

        AppWatchPreferences {
            if (alertLevel < BulletinDistributorCodec.ALERT_LEVEL_OFF
                    || alertLevel > BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL) {
                throw new IllegalArgumentException("Invalid alertLevel");
            }
            if (grouping < BulletinDistributorCodec.GROUPING_DEFAULT
                    || grouping > BulletinDistributorCodec.GROUPING_OFF) {
                throw new IllegalArgumentException("Invalid grouping");
            }
        }

        boolean allowsNotifications() {
            return alertLevel != BulletinDistributorCodec.ALERT_LEVEL_OFF;
        }

        boolean deliverQuietly() {
            return alertLevel == BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER;
        }

        int authorizationStatus() {
            return allowsNotifications() ? 2 : 1;
        }

        int lockScreenSetting() {
            return (alertLevel == BulletinDistributorCodec.ALERT_LEVEL_ALL
                    || alertLevel == BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL) ? 2 : 1;
        }

        int notificationCenterSetting() {
            return allowsNotifications() ? 2 : 1;
        }

        boolean isCustomized() {
            return alertLevel != BulletinDistributorCodec.ALERT_LEVEL_ALL
                    || grouping != BulletinDistributorCodec.GROUPING_DEFAULT
                    || !soundEnabled;
        }
    }

    private static final List<WatchSettingsCodec.Setting> WATCH_NOTIFICATION_CODEC_SETTINGS = List.of(
            WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR,
            WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS,
            WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY,
            WatchSettingsCodec.Setting.COVER_TO_MUTE);

    private final Context context;
    private final SharedPreferences preferences;
    private final String bridgePackageName;
    private final WatchSettingsStore watchSettingsStore;

    NotificationRelaySettings(Context context) {
        this(context.getApplicationContext(),
                context.getApplicationContext().getSharedPreferences("notification_relay", Context.MODE_PRIVATE),
                context.getApplicationContext().getPackageName(),
                new WatchSettingsStore(context.getApplicationContext()));
    }

    NotificationRelaySettings(Context context, SharedPreferences preferences, String bridgePackageName) {
        this(context, preferences, bridgePackageName,
                context == null ? null : new WatchSettingsStore(context));
    }

    NotificationRelaySettings(
            Context context,
            SharedPreferences preferences,
            String bridgePackageName,
            WatchSettingsStore watchSettingsStore) {
        this.context = context;
        this.preferences = preferences;
        this.bridgePackageName = bridgePackageName;
        this.watchSettingsStore = watchSettingsStore;
    }

    NotificationRelayPolicy policy() {
        synchronized (PREFS_LOCK) {
            return policyLocked();
        }
    }

    private NotificationRelayPolicy policyLocked() {
        return new NotificationRelayPolicy(
                preferences.getBoolean("enabled", true),
                new HashSet<>(preferences.getStringSet("blocked", Set.of())),
                screenOnModeLocked(),
                preferences.getBoolean("notificationImages", true),
                preferences.getBoolean(KEY_MIRROR_DND, false));
    }

    boolean mirrorDnd() {
        synchronized (PREFS_LOCK) {
            return preferences.getBoolean(KEY_MIRROR_DND, false);
        }
    }

    boolean updateMirrorDnd(boolean enabled) {
        synchronized (PREFS_LOCK) {
            return preferences.edit().putBoolean(KEY_MIRROR_DND, enabled).commit();
        }
    }

    boolean watchNotificationSetting(WatchNotificationSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("Missing Watch notification setting");
        }
        if (watchSettingsStore != null) {
            WatchSettingsStore.StoredSetting stored = watchSettingsStore.get(setting.codecSetting());
            Boolean value = stored == null ? null : stored.booleanValue();
            return value != null ? value : setting.defaultValue();
        }
        synchronized (PREFS_LOCK) {
            return preferences.getBoolean(setting.prefKey(), setting.defaultValue());
        }
    }

    boolean setWatchNotificationSetting(WatchNotificationSetting setting, boolean enabled) {
        return setWatchNotificationSetting(setting, enabled, System.currentTimeMillis());
    }

    boolean setWatchNotificationSetting(WatchNotificationSetting setting, boolean enabled, long nowMs) {
        if (setting == null) {
            throw new IllegalArgumentException("Missing Watch notification setting");
        }
        if (watchSettingsStore != null) {
            return watchSettingsStore.recordPhoneWrite(setting.codecSetting(), enabled, nowMs) != null;
        }
        synchronized (PREFS_LOCK) {
            long writeMs = Math.max(0L, nowMs);
            return preferences.edit()
                    .putBoolean(setting.prefKey(), enabled)
                    .putLong(KEY_WATCH_NOTIF_PHONE_WRITE_MS_PREFIX + setting.prefKey(), writeMs)
                    .commit();
        }
    }

    /**
     * Applies an inbound Watch-observed setting change only if the Watch's source timestamp is at
     * or after the most recent local phone write for that setting, preventing stale Watch snapshots
     * arriving at a later local wall-clock time from reverting newer user toggles.
     */
    boolean applyObservedWatchNotificationSetting(
            WatchNotificationSetting setting,
            WatchSettingsObservation.Value observed) {
        Boolean enabled = observed == null ? null : observed.booleanValue();
        if (setting == null || enabled == null) {
            return false;
        }
        if (watchSettingsStore != null) {
            return watchSettingsStore.applyObserved(setting.codecSetting(), observed, System.currentTimeMillis());
        }
        return applyObservedWatchNotificationSetting(
                setting,
                enabled,
                WatchSettingsCodec.sourceTimestampToUnixMs(observed.sourceTimestamp()));
    }

    boolean applyObservedWatchNotificationSetting(
            WatchNotificationSetting setting,
            boolean enabled,
            long sourceTimestampMs) {
        if (setting == null) {
            return false;
        }
        if (watchSettingsStore != null) {
            Double appleTs = sourceTimestampMs > (long) (WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS * 1000.0)
                    ? (sourceTimestampMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS)
                    : null;
            return watchSettingsStore.applyObservedWithUnixSourceMs(
                    setting.codecSetting(),
                    enabled,
                    sourceTimestampMs,
                    appleTs,
                    System.currentTimeMillis());
        }
        synchronized (PREFS_LOCK) {
            long lastPhoneWriteMs = preferences.getLong(
                    KEY_WATCH_NOTIF_PHONE_WRITE_MS_PREFIX + setting.prefKey(), 0L);
            if (sourceTimestampMs < lastPhoneWriteMs) {
                return false;
            }
            boolean current = preferences.getBoolean(setting.prefKey(), setting.defaultValue());
            if (current == enabled && preferences.contains(setting.prefKey())) {
                return false;
            }
            return preferences.edit().putBoolean(setting.prefKey(), enabled).commit();
        }
    }

    /**
     * Clears Watch-scoped notification settings ({@code watch_notif_*}) and their phone-write
     * conflict timestamps upon unpair so state from a previous Watch cannot leak across pairings,
     * while preserving phone-local relay rules and per-app preferences.
     */
    boolean clearWatchNotificationSettings() {
        int clearedFromStore = 0;
        if (watchSettingsStore != null) {
            clearedFromStore = watchSettingsStore.clearSettings(WATCH_NOTIFICATION_CODEC_SETTINGS);
            if (clearedFromStore < 0) {
                return false;
            }
        }
        synchronized (PREFS_LOCK) {
            var edit = preferences.edit();
            boolean hadLegacy = false;
            for (WatchNotificationSetting setting : WatchNotificationSetting.values()) {
                String valueKey = setting.prefKey();
                String writeMsKey = KEY_WATCH_NOTIF_PHONE_WRITE_MS_PREFIX + valueKey;
                if (preferences.contains(valueKey) || preferences.contains(writeMsKey)) {
                    hadLegacy = true;
                }
                edit.remove(valueKey);
                edit.remove(writeMsKey);
            }
            if (!hadLegacy) {
                if (clearedFromStore > 0) {
                    catalogRevision++;
                }
                return true;
            }
            boolean committed = edit.commit();
            if (committed) {
                catalogRevision++;
            }
            return committed;
        }
    }

    long catalogRevision() {
        synchronized (PREFS_LOCK) {
            return catalogRevision;
        }
    }

    NotificationRelayPolicy.ScreenOnMode screenOnMode() {
        synchronized (PREFS_LOCK) {
            return screenOnModeLocked();
        }
    }

    private NotificationRelayPolicy.ScreenOnMode screenOnModeLocked() {
        if (preferences.contains(KEY_SCREEN_ON_MODE)) {
            int raw = preferences.getInt(KEY_SCREEN_ON_MODE, NotificationRelayPolicy.ScreenOnMode.ALWAYS.code());
            if (raw >= NotificationRelayPolicy.ScreenOnMode.ALWAYS.code()
                    && raw <= NotificationRelayPolicy.ScreenOnMode.SKIP.code()) {
                return NotificationRelayPolicy.ScreenOnMode.fromCode(raw);
            }
        }
        return preferences.getBoolean("only_when_screen_off", false)
                ? NotificationRelayPolicy.ScreenOnMode.SKIP
                : NotificationRelayPolicy.ScreenOnMode.ALWAYS;
    }

    WatchSettingSnapshot watchSettingSnapshot(String packageName) {
        synchronized (PREFS_LOCK) {
            NotificationRelayPolicy policy = policyLocked();
            AppWatchPreferences prefs = appPreferencesLocked(packageName);
            return new WatchSettingSnapshot(prefs, policy.allows(packageName), mutationSeq);
        }
    }

    boolean hasPhoneMutationAfter(String packageName, long seq) {
        if (seq <= 0L) {
            return false;
        }
        synchronized (PREFS_LOCK) {
            if (lastGlobalPhoneMutationSeq > seq) {
                return true;
            }
            Long pkgSeq = packageName == null ? null : lastPackagePhoneMutationSeq.get(packageName);
            return pkgSeq != null && pkgSeq > seq;
        }
    }

    boolean update(String packageName, boolean enabled) {
        if (packageName != null) {
            return updatePackage(packageName, enabled) != null;
        }
        synchronized (PREFS_LOCK) {
            boolean committed = preferences.edit().putBoolean("enabled", enabled).commit();
            if (committed) {
                mutationSeq++;
                lastGlobalPhoneMutationSeq = mutationSeq;
            }
            return committed;
        }
    }

    AppWatchPreferences updatePackage(String packageName, boolean enabled) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            throw new IllegalArgumentException("Invalid application");
        }
        synchronized (PREFS_LOCK) {
            Set<String> blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            AppWatchPreferences current = appPreferencesLocked(packageName);
            int nextAlertLevel;
            if (enabled) {
                blocked.remove(packageName);
                nextAlertLevel = current.alertLevel() == BulletinDistributorCodec.ALERT_LEVEL_OFF
                        ? BulletinDistributorCodec.ALERT_LEVEL_ALL
                        : current.alertLevel();
            } else {
                blocked.add(packageName);
                nextAlertLevel = BulletinDistributorCodec.ALERT_LEVEL_OFF;
            }
            new NotificationRelayPolicy(true, blocked);
            AppWatchPreferences updated = new AppWatchPreferences(
                    nextAlertLevel, current.grouping(), current.soundEnabled());
            var edit = preferences.edit();
            edit.putStringSet("blocked", blocked);
            edit.putInt(KEY_ALERT_LEVEL_PREFIX + packageName, nextAlertLevel);
            updateCustomizedSetLocked(edit, packageName, updated);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            recordPackagePhoneMutationLocked(packageName);
            return updated;
        }
    }

    private static void recordPackagePhoneMutationLocked(String packageName) {
        if (lastPackagePhoneMutationSeq.size() >= NotificationRelayPolicy.MAX_APPS
                && !lastPackagePhoneMutationSeq.containsKey(packageName)) {
            lastPackagePhoneMutationSeq.clear();
            lastGlobalPhoneMutationSeq = mutationSeq;
        } else {
            lastPackagePhoneMutationSeq.put(packageName, mutationSeq);
        }
    }

    WatchSettingSnapshot setPhoneAppAlertLevel(String packageName, int alertLevel) {
        return setPhoneAppPreferences(packageName, alertLevel, null, null);
    }

    WatchSettingSnapshot setPhoneAppGrouping(String packageName, int grouping) {
        return setPhoneAppPreferences(packageName, null, grouping, null);
    }

    WatchSettingSnapshot setPhoneAppSoundEnabled(String packageName, boolean soundEnabled) {
        return setPhoneAppPreferences(packageName, null, null, soundEnabled);
    }

    /**
     * Atomically updates one or more per-app preferences on the phone side under {@link #PREFS_LOCK},
     * maintaining the {@code blocked <-> alertLevel == 0} invariant, incrementing {@code mutationSeq}
     * and {@code catalogRevision}, and recording a phone-originated mutation so concurrent Watch
     * callbacks cannot mask the phone's newer edit.
     */
    WatchSettingSnapshot setPhoneAppPreferences(
            String packageName,
            Integer alertLevel,
            Integer grouping,
            Boolean soundEnabled) {
        if (!isValidExternalPackageSectionId(packageName, bridgePackageName)) {
            throw new IllegalArgumentException("Invalid application");
        }
        if (alertLevel == null && grouping == null && soundEnabled == null) {
            throw new IllegalArgumentException("No per-app preference fields provided");
        }
        if (alertLevel != null && (alertLevel < BulletinDistributorCodec.ALERT_LEVEL_OFF
                || alertLevel > BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL)) {
            throw new IllegalArgumentException("Invalid alert level");
        }
        if (grouping != null && (grouping < BulletinDistributorCodec.GROUPING_DEFAULT
                || grouping > BulletinDistributorCodec.GROUPING_OFF)) {
            throw new IllegalArgumentException("Invalid grouping");
        }
        synchronized (PREFS_LOCK) {
            Set<String> blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            AppWatchPreferences current = appPreferencesLocked(packageName);
            int nextAlertLevel = alertLevel != null ? alertLevel : current.alertLevel();
            int nextGrouping = grouping != null ? grouping : current.grouping();
            boolean nextSound = soundEnabled != null ? soundEnabled : current.soundEnabled();
            if (nextAlertLevel == BulletinDistributorCodec.ALERT_LEVEL_OFF) {
                blocked.add(packageName);
            } else {
                blocked.remove(packageName);
            }
            new NotificationRelayPolicy(true, blocked);
            AppWatchPreferences updated = new AppWatchPreferences(nextAlertLevel, nextGrouping, nextSound);
            var edit = preferences.edit();
            edit.putStringSet("blocked", blocked);
            if (alertLevel != null) {
                edit.putInt(KEY_ALERT_LEVEL_PREFIX + packageName, nextAlertLevel);
            }
            if (grouping != null) {
                edit.putInt(KEY_GROUPING_PREFIX + packageName, nextGrouping);
            }
            if (soundEnabled != null) {
                edit.putBoolean(KEY_SOUND_PREFIX + packageName, nextSound);
            }
            updateCustomizedSetLocked(edit, packageName, updated);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            recordPackagePhoneMutationLocked(packageName);
            boolean phoneAllows = policyLocked().allows(packageName);
            return new WatchSettingSnapshot(updated, phoneAllows, mutationSeq);
        }
    }

    /**
     * Atomically enables or disables forwarding for all specified packages (or all known launcher +
     * observed + blocked + customized apps when {@code packages == null}), updating {@code blocked}
     * and {@code alertLevel} while preserving customized grouping/sound and skipping system/self/Apple
     * packages. Returns the list of packages whose state changed, or {@code null} on commit failure.
     */
    List<String> setAllAppsEnabled(boolean enabled, Collection<String> packages) {
        Map<String, String> launcherApps = Collections.emptyMap();
        if (packages == null && context != null) {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                launcherApps = launcherAppsSnapshot(pm);
            }
        }
        synchronized (PREFS_LOCK) {
            Set<String> blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            Set<String> customized = new HashSet<>(preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of()));
            LinkedHashSet<String> targets = new LinkedHashSet<>();
            if (packages == null) {
                for (String pkg : launcherApps.keySet()) {
                    if (isValidExternalPackageSectionId(pkg, bridgePackageName)) targets.add(pkg);
                }
                for (String pkg : preferences.getStringSet("applications", Set.of())) {
                    if (isValidExternalPackageSectionId(pkg, bridgePackageName)) targets.add(pkg);
                }
                for (String pkg : blocked) {
                    if (isValidExternalPackageSectionId(pkg, bridgePackageName)) targets.add(pkg);
                }
                for (String pkg : customized) {
                    if (isValidExternalPackageSectionId(pkg, bridgePackageName)) targets.add(pkg);
                }
            } else {
                for (String pkg : packages) {
                    if (isValidExternalPackageSectionId(pkg, bridgePackageName)) {
                        targets.add(pkg);
                        if (targets.size() >= NotificationRelayPolicy.MAX_APPS) break;
                    }
                }
            }
            var edit = preferences.edit();
            List<String> changed = new ArrayList<>();
            for (String pkg : targets) {
                boolean wasBlocked = blocked.contains(pkg);
                AppWatchPreferences current = appPreferencesLocked(pkg);
                int nextAlertLevel;
                if (enabled) {
                    blocked.remove(pkg);
                    nextAlertLevel = current.alertLevel() == BulletinDistributorCodec.ALERT_LEVEL_OFF
                            ? BulletinDistributorCodec.ALERT_LEVEL_ALL
                            : current.alertLevel();
                } else {
                    if (!wasBlocked && blocked.size() >= NotificationRelayPolicy.MAX_APPS) {
                        continue;
                    }
                    blocked.add(pkg);
                    nextAlertLevel = BulletinDistributorCodec.ALERT_LEVEL_OFF;
                }
                boolean nowBlocked = blocked.contains(pkg);
                if (wasBlocked == nowBlocked && current.alertLevel() == nextAlertLevel) {
                    continue;
                }
                AppWatchPreferences updated = new AppWatchPreferences(
                        nextAlertLevel, current.grouping(), current.soundEnabled());
                edit.putInt(KEY_ALERT_LEVEL_PREFIX + pkg, nextAlertLevel);
                if (updated.isCustomized()) {
                    if (customized.size() < NotificationRelayPolicy.MAX_APPS || customized.contains(pkg)) {
                        customized.add(pkg);
                    }
                } else {
                    customized.remove(pkg);
                }
                changed.add(pkg);
            }
            if (changed.isEmpty()) {
                return List.of();
            }
            new NotificationRelayPolicy(true, blocked);
            edit.putStringSet("blocked", blocked);
            edit.putStringSet(KEY_CUSTOMIZED_APPS, customized);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            lastGlobalPhoneMutationSeq = mutationSeq;
            return List.copyOf(changed);
        }
    }

    AppWatchPreferences appPreferences(String packageName) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            return AppWatchPreferences.DEFAULT;
        }
        synchronized (PREFS_LOCK) {
            return appPreferencesLocked(packageName);
        }
    }

    private AppWatchPreferences appPreferencesLocked(String packageName) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            return AppWatchPreferences.DEFAULT;
        }
        Set<String> blocked = preferences.getStringSet("blocked", Set.of());
        boolean isBlocked = blocked.contains(packageName);
        int storedLevel = preferences.getInt(
                KEY_ALERT_LEVEL_PREFIX + packageName,
                isBlocked ? BulletinDistributorCodec.ALERT_LEVEL_OFF : BulletinDistributorCodec.ALERT_LEVEL_ALL);
        int alertLevel;
        if (isBlocked) {
            alertLevel = BulletinDistributorCodec.ALERT_LEVEL_OFF;
        } else if (storedLevel < BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER
                || storedLevel > BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL) {
            alertLevel = BulletinDistributorCodec.ALERT_LEVEL_ALL;
        } else {
            alertLevel = storedLevel;
        }
        int storedGrouping = preferences.getInt(
                KEY_GROUPING_PREFIX + packageName, BulletinDistributorCodec.GROUPING_DEFAULT);
        int grouping = (storedGrouping < BulletinDistributorCodec.GROUPING_DEFAULT
                || storedGrouping > BulletinDistributorCodec.GROUPING_OFF)
                ? BulletinDistributorCodec.GROUPING_DEFAULT : storedGrouping;
        boolean soundEnabled = preferences.getBoolean(KEY_SOUND_PREFIX + packageName, true);
        return new AppWatchPreferences(alertLevel, grouping, soundEnabled);
    }

    WatchSettingSnapshot setAppAlertLevel(String packageName, int level) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            throw new IllegalArgumentException("Invalid application");
        }
        if (level < BulletinDistributorCodec.ALERT_LEVEL_OFF
                || level > BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL) {
            throw new IllegalArgumentException("Invalid alert level");
        }
        synchronized (PREFS_LOCK) {
            Set<String> blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            if (level == BulletinDistributorCodec.ALERT_LEVEL_OFF) {
                blocked.add(packageName);
            } else {
                blocked.remove(packageName);
            }
            new NotificationRelayPolicy(true, blocked);
            AppWatchPreferences current = appPreferencesLocked(packageName);
            AppWatchPreferences updated = new AppWatchPreferences(level, current.grouping(), current.soundEnabled());
            var edit = preferences.edit();
            edit.putStringSet("blocked", blocked);
            edit.putInt(KEY_ALERT_LEVEL_PREFIX + packageName, level);
            updateCustomizedSetLocked(edit, packageName, updated);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            boolean phoneAllows = policyLocked().allows(packageName);
            return new WatchSettingSnapshot(updated, phoneAllows, mutationSeq);
        }
    }

    WatchSettingSnapshot setAppGrouping(String packageName, int grouping) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            throw new IllegalArgumentException("Invalid application");
        }
        if (grouping < BulletinDistributorCodec.GROUPING_DEFAULT
                || grouping > BulletinDistributorCodec.GROUPING_OFF) {
            throw new IllegalArgumentException("Invalid grouping");
        }
        synchronized (PREFS_LOCK) {
            AppWatchPreferences current = appPreferencesLocked(packageName);
            AppWatchPreferences updated = new AppWatchPreferences(current.alertLevel(), grouping, current.soundEnabled());
            var edit = preferences.edit();
            edit.putInt(KEY_GROUPING_PREFIX + packageName, grouping);
            updateCustomizedSetLocked(edit, packageName, updated);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            boolean phoneAllows = policyLocked().allows(packageName);
            return new WatchSettingSnapshot(updated, phoneAllows, mutationSeq);
        }
    }

    WatchSettingSnapshot setAppSoundEnabled(String packageName, boolean soundEnabled) {
        if (!NotificationRelayPolicy.validPackage(packageName)) {
            throw new IllegalArgumentException("Invalid application");
        }
        synchronized (PREFS_LOCK) {
            AppWatchPreferences current = appPreferencesLocked(packageName);
            AppWatchPreferences updated = new AppWatchPreferences(current.alertLevel(), current.grouping(), soundEnabled);
            var edit = preferences.edit();
            edit.putBoolean(KEY_SOUND_PREFIX + packageName, soundEnabled);
            updateCustomizedSetLocked(edit, packageName, updated);
            if (!edit.commit()) {
                return null;
            }
            mutationSeq++;
            catalogRevision++;
            boolean phoneAllows = policyLocked().allows(packageName);
            return new WatchSettingSnapshot(updated, phoneAllows, mutationSeq);
        }
    }

    private void updateCustomizedSetLocked(SharedPreferences.Editor edit, String packageName, AppWatchPreferences prefs) {
        Set<String> customized = new HashSet<>(preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of()));
        if (prefs.isCustomized()) {
            if (customized.size() < NotificationRelayPolicy.MAX_APPS || customized.contains(packageName)) {
                customized.add(packageName);
            }
        } else {
            customized.remove(packageName);
        }
        edit.putStringSet(KEY_CUSTOMIZED_APPS, customized);
    }

    /**
     * Returns a bounded list of blocked or customized packages suitable for opportunistic
     * {@code SectionInfo} sync on reconnect without flooding the transport.
     */
    List<String> customizedOrBlockedPackages(int maxCount) {
        if (maxCount <= 0) {
            return List.of();
        }
        synchronized (PREFS_LOCK) {
            Set<String> observed = preferences.getStringSet("applications", Set.of());
            Set<String> blocked = preferences.getStringSet("blocked", Set.of());
            Set<String> customized = preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of());
            LinkedHashSet<String> candidates = new LinkedHashSet<>();
            // Prioritize packages that are both observed and blocked/customized.
            for (String pkg : observed) {
                if ((blocked.contains(pkg) || customized.contains(pkg))
                        && isValidExternalPackageSectionId(pkg, bridgePackageName)) {
                    candidates.add(pkg);
                    if (candidates.size() >= maxCount) return List.copyOf(candidates);
                }
            }
            for (String pkg : blocked) {
                if (isValidExternalPackageSectionId(pkg, bridgePackageName)) {
                    candidates.add(pkg);
                    if (candidates.size() >= maxCount) return List.copyOf(candidates);
                }
            }
            for (String pkg : customized) {
                if (isValidExternalPackageSectionId(pkg, bridgePackageName)) {
                    candidates.add(pkg);
                    if (candidates.size() >= maxCount) return List.copyOf(candidates);
                }
            }
            return List.copyOf(candidates);
        }
    }

    /**
     * Fail-closed validator for incoming Watch {@code bulletindistributor.settings} {@code sectionId} values.
     * Must be a valid Android-style package identifier and never an Apple or core Android system section.
     */
    static boolean isValidExternalPackageSectionId(String sectionId, String bridgePackageName) {
        if (!NotificationRelayPolicy.validPackage(sectionId)) {
            return false;
        }
        String lower = sectionId.toLowerCase(Locale.ROOT);
        if (lower.startsWith("com.apple.")) {
            return false;
        }
        if ("android".equals(sectionId) || "com.android.systemui".equals(sectionId)) {
            return false;
        }
        if (COMPANION_PACKAGE.equals(sectionId)) {
            return false;
        }
        if (bridgePackageName != null && bridgePackageName.equals(sectionId)) {
            return false;
        }
        return true;
    }

    boolean isKnownPackageForWatchSettings(String sectionId) {
        if (!isValidExternalPackageSectionId(sectionId, bridgePackageName)) {
            return false;
        }
        synchronized (PREFS_LOCK) {
            if (preferences.getStringSet("applications", Set.of()).contains(sectionId)
                    || preferences.getStringSet("blocked", Set.of()).contains(sectionId)
                    || preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of()).contains(sectionId)) {
                return true;
            }
        }
        if (context == null) {
            return false;
        }
        try {
            PackageManager pm = context.getPackageManager();
            return pm != null && pm.getApplicationInfo(sectionId, 0) != null;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    boolean nowPlayingEnabled() {
        synchronized (PREFS_LOCK) {
            return preferences.getBoolean("nowPlayingEnabled", true);
        }
    }

    boolean setNowPlayingEnabled(boolean enabled) {
        synchronized (PREFS_LOCK) {
            return preferences.edit().putBoolean("nowPlayingEnabled", enabled).commit();
        }
    }

    boolean notificationImages() {
        synchronized (PREFS_LOCK) {
            return preferences.getBoolean("notificationImages", true);
        }
    }

    boolean setNotificationImages(boolean enabled) {
        synchronized (PREFS_LOCK) {
            return preferences.edit().putBoolean("notificationImages", enabled).commit();
        }
    }

    boolean weatherMapsCompass() {
        synchronized (PREFS_LOCK) {
            return preferences.getBoolean("weatherMapsCompass", true);
        }
    }

    boolean setWeatherMapsCompass(boolean enabled) {
        synchronized (PREFS_LOCK) {
            return preferences.edit().putBoolean("weatherMapsCompass", enabled).commit();
        }
    }

    boolean updateOnlyWhenScreenOff(boolean value) {
        return updateScreenOnMode(value
                ? NotificationRelayPolicy.ScreenOnMode.SKIP
                : NotificationRelayPolicy.ScreenOnMode.ALWAYS);
    }

    boolean updateScreenOnMode(int modeCode) {
        return updateScreenOnMode(NotificationRelayPolicy.ScreenOnMode.fromCode(modeCode));
    }

    boolean updateScreenOnMode(NotificationRelayPolicy.ScreenOnMode mode) {
        if (mode == null) {
            throw new IllegalArgumentException("Invalid screenOnMode");
        }
        synchronized (PREFS_LOCK) {
            return preferences.edit()
                    .putInt(KEY_SCREEN_ON_MODE, mode.code())
                    .putBoolean("only_when_screen_off", mode == NotificationRelayPolicy.ScreenOnMode.SKIP)
                    .commit();
        }
    }

    void remember(String packageName, String displayName) {
        if (!NotificationRelayPolicy.validPackage(packageName)) return;
        boolean changed;
        synchronized (PREFS_LOCK) {
            Set<String> seen = new HashSet<>(preferences.getStringSet("applications", Set.of()));
            String name = NotificationTextContent.limitUtf8(displayName, 256);
            if (name.equals(preferences.getString("name." + packageName, "")) && seen.contains(packageName)) return;
            if (!seen.contains(packageName) && seen.size() >= NotificationRelayPolicy.MAX_APPS) return;
            seen.add(packageName);
            preferences.edit().putStringSet("applications", seen).putString("name." + packageName, name).apply();
            catalogRevision++;
            changed = true;
        }
        if (changed) {
            CompanionSessionState.notificationRelayChanged();
        }
    }

    /**
     * Loads the sorted app catalog (launcher + observed + blocked apps) along with its monotonic
     * {@code catalogRevision} and summary counts ({@code blockedCount}, {@code quietCount}).
     */
    AppCatalogSnapshot loadAppCatalog() {
        PackageManager pm = context == null ? null : context.getPackageManager();
        Map<String, String> resolvedNames = pm == null ? Collections.emptyMap() : launcherAppsSnapshot(pm);

        Set<String> blocked;
        Set<String> seen;
        long revision;
        Map<String, String> storedNames = new HashMap<>();
        Map<String, AppWatchPreferences> appPrefs = new HashMap<>();
        synchronized (PREFS_LOCK) {
            revision = catalogRevision;
            blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            seen = new HashSet<>(preferences.getStringSet("applications", Set.of()));
            Set<String> packages = new HashSet<>(seen);
            packages.addAll(blocked);
            for (String pkg : preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of())) {
                if (packages.size() >= NotificationRelayPolicy.MAX_APPS && !packages.contains(pkg)) continue;
                packages.add(pkg);
            }
            for (String pkg : resolvedNames.keySet()) {
                if (packages.size() >= NotificationRelayPolicy.MAX_APPS && !packages.contains(pkg)) continue;
                packages.add(pkg);
            }
            for (String pkg : packages) {
                if (!NotificationRelayPolicy.validPackage(pkg) || excludedPackage(pkg)) continue;
                if (appPrefs.size() >= NotificationRelayPolicy.MAX_APPS) break;
                storedNames.put(pkg, preferences.getString("name." + pkg, pkg));
                appPrefs.put(pkg, appPreferencesLocked(pkg));
            }
        }

        List<AppCatalogEntry> entries = new ArrayList<>(appPrefs.size());
        int blockedCount = 0;
        int quietCount = 0;
        for (Map.Entry<String, AppWatchPreferences> entry : appPrefs.entrySet()) {
            String pkg = entry.getKey();
            AppWatchPreferences prefs = entry.getValue();
            boolean isEnabled = !blocked.contains(pkg);
            if (!isEnabled || !prefs.allowsNotifications()) {
                blockedCount++;
            } else if (prefs.deliverQuietly()) {
                quietCount++;
            }
            String label = resolvedNames.get(pkg);
            if ((label == null || label.isBlank() || label.equals(pkg)) && pm != null) {
                label = resolvePackageLabelCached(pm, pkg);
            }
            if (label == null || label.isBlank()) {
                label = storedNames.getOrDefault(pkg, pkg);
            }
            entries.add(new AppCatalogEntry(pkg, label, isEnabled, seen.contains(pkg), prefs));
        }
        entries.sort((a, b) -> {
            int cmp = a.label().compareToIgnoreCase(b.label());
            return cmp != 0 ? cmp : a.packageName().compareTo(b.packageName());
        });
        return new AppCatalogSnapshot(List.copyOf(entries), revision, blockedCount, quietCount);
    }

    /** Sanitized, deduplicated icon batch plus whether additional unique valid packages were omitted. */
    record IconBatchSelection(List<String> packages, boolean capped) { }

    /**
     * Sanitizes, deduplicates, and caps a {@code getNotificationAppIcons} request batch to
     * {@link #MAX_ICON_BATCH_PACKAGES} (32) valid package names to stay well under Binder limits,
     * rejecting oversized raw requests ({@code > MAX_APPS}) upfront and computing {@code capped}
     * strictly from unique valid packages.
     */
    static IconBatchSelection selectIconBatchPackages(Collection<String> packages) {
        if (packages == null || packages.size() > NotificationRelayPolicy.MAX_APPS) {
            throw new IllegalArgumentException("Invalid packages list");
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        boolean capped = false;
        for (String pkg : packages) {
            if (!NotificationRelayPolicy.validPackage(pkg)) {
                continue;
            }
            if (selected.size() >= MAX_ICON_BATCH_PACKAGES) {
                if (!selected.contains(pkg)) {
                    capped = true;
                    break;
                }
                continue;
            }
            selected.add(pkg);
        }
        return new IconBatchSelection(List.copyOf(selected), capped);
    }

    /**
     * Sanitizes, deduplicates, and caps a {@code getNotificationAppIcons} request batch to
     * {@link #MAX_ICON_BATCH_PACKAGES} (32) valid package names to stay well under Binder limits.
     */
    static List<String> sanitizeIconBatchPackages(Collection<String> packages) {
        return selectIconBatchPackages(packages).packages();
    }

    /**
     * Collects Companion app icons for a sanitized batch (max 32 packages), defensively dropping
     * any missing or oversized ({@code > 8 KiB}) PNG byte arrays.
     */
    static Map<String, byte[]> collectCompanionIcons(
            Collection<String> packages,
            Function<String, byte[]> iconRenderer) {
        if (iconRenderer == null) {
            throw new IllegalArgumentException("Missing icon renderer");
        }
        List<String> batch = sanitizeIconBatchPackages(packages);
        Map<String, byte[]> icons = new LinkedHashMap<>();
        for (String pkg : batch) {
            byte[] png = iconRenderer.apply(pkg);
            if (png != null && png.length >= 1 && png.length <= WatchAppIconRenderer.COMPANION_ICON_MAX_BYTES) {
                icons.put(pkg, png);
            }
        }
        return Collections.unmodifiableMap(icons);
    }

    /** Lightweight summary counts for {@link #appendState(Bundle)} without PackageManager queries or Binder app lists. */
    record CatalogSummary(long catalogRevision, int blockedCount, int quietCount) { }

    /**
     * Computes monotonic {@code catalogRevision} and summary counts ({@code blockedCount},
     * {@code quietCount}) strictly from {@link SharedPreferences} without resolving launcher icons
     * or serializing the app catalog over Binder.
     */
    CatalogSummary loadCatalogSummary() {
        synchronized (PREFS_LOCK) {
            long revision = catalogRevision;
            Set<String> blocked = preferences.getStringSet("blocked", Set.of());
            Set<String> seen = preferences.getStringSet("applications", Set.of());
            Set<String> customized = preferences.getStringSet(KEY_CUSTOMIZED_APPS, Set.of());
            Set<String> packages = new HashSet<>(seen);
            packages.addAll(blocked);
            for (String pkg : customized) {
                if (packages.size() >= NotificationRelayPolicy.MAX_APPS && !packages.contains(pkg)) continue;
                packages.add(pkg);
            }
            int considered = 0;
            int blockedCount = 0;
            int quietCount = 0;
            for (String pkg : packages) {
                if (!NotificationRelayPolicy.validPackage(pkg) || excludedPackage(pkg)) continue;
                if (considered >= NotificationRelayPolicy.MAX_APPS) break;
                considered++;
                AppWatchPreferences prefs = appPreferencesLocked(pkg);
                boolean isEnabled = !blocked.contains(pkg);
                if (!isEnabled || !prefs.allowsNotifications()) {
                    blockedCount++;
                } else if (prefs.deliverQuietly()) {
                    quietCount++;
                }
            }
            return new CatalogSummary(revision, blockedCount, quietCount);
        }
    }

    void appendState(Bundle state) {
        appendState(state, watchSettingsStore == null ? null : watchSettingsStore.snapshotAll());
    }

    void appendState(
            Bundle state,
            Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> watchSettingsSnapshot) {
        var manager = context == null ? null : context.getSystemService(NotificationManager.class);
        boolean access = manager != null && manager.isNotificationListenerAccessGranted(
                new ComponentName(context, AppleWatchNotificationListenerService.class));
        CatalogSummary summary = loadCatalogSummary();

        boolean watchIndicator = WatchNotificationSetting.NOTIFICATION_INDICATOR.defaultValue();
        boolean watchShowSummary = WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED.defaultValue();
        boolean watchTapPrivacy = WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION.defaultValue();
        boolean watchCoverToMute = WatchNotificationSetting.COVER_TO_MUTE.defaultValue();
        if (watchSettingsSnapshot != null) {
            watchIndicator = readWatchNotificationBoolean(
                    watchSettingsSnapshot, WatchNotificationSetting.NOTIFICATION_INDICATOR);
            watchShowSummary = readWatchNotificationBoolean(
                    watchSettingsSnapshot, WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED);
            watchTapPrivacy = readWatchNotificationBoolean(
                    watchSettingsSnapshot, WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION);
            watchCoverToMute = readWatchNotificationBoolean(
                    watchSettingsSnapshot, WatchNotificationSetting.COVER_TO_MUTE);
        }

        boolean enabled;
        NotificationRelayPolicy.ScreenOnMode screenOnMode;
        boolean mirrorDnd;
        boolean nowPlaying;
        boolean images;
        boolean weather;
        synchronized (PREFS_LOCK) {
            enabled = preferences.getBoolean("enabled", true);
            screenOnMode = screenOnModeLocked();
            mirrorDnd = preferences.getBoolean(KEY_MIRROR_DND, false);
            nowPlaying = preferences.getBoolean("nowPlayingEnabled", true);
            images = preferences.getBoolean("notificationImages", true);
            weather = preferences.getBoolean("weatherMapsCompass", true);
            if (watchSettingsSnapshot == null) {
                watchIndicator = preferences.getBoolean(
                        WatchNotificationSetting.NOTIFICATION_INDICATOR.prefKey(),
                        WatchNotificationSetting.NOTIFICATION_INDICATOR.defaultValue());
                watchShowSummary = preferences.getBoolean(
                        WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED.prefKey(),
                        WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED.defaultValue());
                watchTapPrivacy = preferences.getBoolean(
                        WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION.prefKey(),
                        WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION.defaultValue());
                watchCoverToMute = preferences.getBoolean(
                        WatchNotificationSetting.COVER_TO_MUTE.prefKey(),
                        WatchNotificationSetting.COVER_TO_MUTE.defaultValue());
            }
        }

        state.putBoolean("notificationAccessGranted", access);
        state.putBoolean("nowPlayingEnabled", nowPlaying);
        state.putBoolean("notificationImages", images);
        state.putBoolean("weatherMapsCompass", weather);
        state.putBoolean("notificationRelayEnabled", enabled);
        state.putBoolean("notificationOnlyWhenScreenOff", screenOnMode == NotificationRelayPolicy.ScreenOnMode.SKIP);
        state.putInt("notificationScreenOnMode", screenOnMode.code());
        state.putBoolean("notificationMirrorDnd", mirrorDnd);
        state.putBoolean(WatchNotificationSetting.NOTIFICATION_INDICATOR.stateKey(), watchIndicator);
        state.putBoolean(WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED.stateKey(), watchShowSummary);
        state.putBoolean(WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION.stateKey(), watchTapPrivacy);
        state.putBoolean(WatchNotificationSetting.COVER_TO_MUTE.stateKey(), watchCoverToMute);
        state.putBoolean("notificationListenerConnected", AppleWatchNotificationListenerService.listenerConnected());
        state.putBoolean("notificationRelayReady", access && enabled && AppleWatchNotificationListenerService.relayReady());
        state.putInt("notificationPendingCount", AppleWatchNotificationListenerService.pendingCount());
        state.putLong("notificationCatalogRevision", summary.catalogRevision());
        state.putInt("notificationBlockedCount", summary.blockedCount());
        state.putInt("notificationQuietCount", summary.quietCount());
        state.putLong("lastLightsObservedMs", AppleWatchNotificationListenerService.lastLightsObservedMs());
        Boolean lastLightsPlayed = AppleWatchNotificationListenerService.lastLightsPlayed();
        if (lastLightsPlayed != null) {
            state.putBoolean("lastLightsPlayed", lastLightsPlayed);
        }
    }

    static boolean readWatchNotificationBoolean(
            Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> snapshot,
            WatchNotificationSetting setting) {
        WatchSettingsStore.StoredSetting stored = snapshot == null ? null : snapshot.get(setting.codecSetting());
        Boolean value = stored == null ? null : stored.booleanValue();
        return value != null ? value : setting.defaultValue();
    }

    private Map<String, String> launcherAppsSnapshot(PackageManager pm) {
        long now = SystemClock.elapsedRealtime();
        synchronized (APP_CACHE_LOCK) {
            if (now - launcherCacheUpdatedAtMs < APP_CACHE_TTL_MS && !cachedLauncherApps.isEmpty()) {
                return cachedLauncherApps;
            }
        }
        Map<String, String> discovered = new HashMap<>();
        try {
            List<ResolveInfo> launcherApps = pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            for (ResolveInfo info : launcherApps) {
                if (info == null || info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (!NotificationRelayPolicy.validPackage(pkg) || excludedPackage(pkg)) continue;
                if (discovered.size() >= NotificationRelayPolicy.MAX_APPS && !discovered.containsKey(pkg)) continue;
                CharSequence label = info.loadLabel(pm);
                String text = label != null && !label.toString().isBlank()
                        ? NotificationTextContent.limitUtf8(label.toString(), 256)
                        : MISSING_LABEL;
                discovered.put(pkg, text);
            }
        } catch (RuntimeException ignored) { }
        Map<String, String> frozen = Collections.unmodifiableMap(discovered);
        synchronized (APP_CACHE_LOCK) {
            cachedLauncherApps = frozen;
            cachedPackageLabels.clear();
            launcherCacheUpdatedAtMs = SystemClock.elapsedRealtime();
            return cachedLauncherApps;
        }
    }

    private static String resolvePackageLabelCached(PackageManager pm, String pkg) {
        synchronized (APP_CACHE_LOCK) {
            String cached = cachedPackageLabels.get(pkg);
            if (cached != null) return cached.isEmpty() ? null : cached;
        }
        String resolved = resolvePackageLabel(pm, pkg);
        synchronized (APP_CACHE_LOCK) {
            cachedPackageLabels.put(pkg, resolved == null ? MISSING_LABEL : resolved);
        }
        return resolved;
    }

    WatchAppIconRenderer.RenderedIcon renderSectionIcon(String packageName, String watchProductType) {
        return WatchAppIconRenderer.shared().renderForPackage(context, packageName, watchProductType);
    }

    WatchAppIconRenderer.RenderedIcon renderTestSectionIcon(String sectionId, String watchProductType) {
        return WatchAppIconRenderer.shared().renderForTestSection(context, sectionId, watchProductType);
    }

    private boolean excludedPackage(String pkg) {
        return (bridgePackageName != null && bridgePackageName.equals(pkg))
                || COMPANION_PACKAGE.equals(pkg)
                || "android".equals(pkg)
                || "com.android.systemui".equals(pkg);
    }

    private static String resolvePackageLabel(PackageManager pm, String pkg) {
        try {
            return NotificationTextContent.limitUtf8(
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(), 256);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
    }
}
