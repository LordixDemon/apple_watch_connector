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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Persistent phone-side forwarding policy, per-app Watch notification preferences, and content-free Companion projection. */
final class NotificationRelaySettings {
    static final String COMPANION_PACKAGE = "dev.applewatchandroid.companion.apple_watch_companion";
    private static final String KEY_ALERT_LEVEL_PREFIX = "alert_level.";
    private static final String KEY_GROUPING_PREFIX = "grouping.";
    private static final String KEY_SOUND_PREFIX = "sound.";
    private static final String KEY_CUSTOMIZED_APPS = "customized_apps";
    private static final String KEY_SCREEN_ON_MODE = "screen_on_mode";
    private static final long APP_CACHE_TTL_MS = 60_000L;
    private static final String MISSING_LABEL = "";
    private static final Object PREFS_LOCK = new Object();
    private static final Object APP_CACHE_LOCK = new Object();
    private static long mutationSeq = 0L;
    private static long lastGlobalPhoneMutationSeq = 0L;
    private static final Map<String, Long> lastPackagePhoneMutationSeq = new HashMap<>();
    private static Map<String, String> cachedLauncherApps = Collections.emptyMap();
    private static final Map<String, String> cachedPackageLabels = new HashMap<>();
    private static long launcherCacheUpdatedAtMs = -APP_CACHE_TTL_MS;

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

    private final Context context;
    private final SharedPreferences preferences;
    private final String bridgePackageName;

    NotificationRelaySettings(Context context) {
        this(context.getApplicationContext(),
                context.getApplicationContext().getSharedPreferences("notification_relay", Context.MODE_PRIVATE),
                context.getApplicationContext().getPackageName());
    }

    NotificationRelaySettings(Context context, SharedPreferences preferences, String bridgePackageName) {
        this.context = context;
        this.preferences = preferences;
        this.bridgePackageName = bridgePackageName;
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
                preferences.getBoolean("notificationImages", true));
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
            if (lastPackagePhoneMutationSeq.size() >= NotificationRelayPolicy.MAX_APPS
                    && !lastPackagePhoneMutationSeq.containsKey(packageName)) {
                lastPackagePhoneMutationSeq.clear();
                lastGlobalPhoneMutationSeq = mutationSeq;
            } else {
                lastPackagePhoneMutationSeq.put(packageName, mutationSeq);
            }
            return updated;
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
            changed = true;
        }
        if (changed) {
            CompanionSessionState.notificationRelayChanged();
        }
    }

    void appendState(Bundle state) {
        var manager = context.getSystemService(NotificationManager.class);
        boolean access = manager != null && manager.isNotificationListenerAccessGranted(
                new ComponentName(context, AppleWatchNotificationListenerService.class));
        PackageManager pm = context.getPackageManager();
        Map<String, String> resolvedNames = launcherAppsSnapshot(pm);

        boolean enabled;
        NotificationRelayPolicy.ScreenOnMode screenOnMode;
        boolean nowPlaying;
        boolean images;
        boolean weather;
        Set<String> blocked;
        Set<String> seen;
        Map<String, String> storedNames = new HashMap<>();
        Map<String, AppWatchPreferences> appPrefs = new HashMap<>();
        synchronized (PREFS_LOCK) {
            enabled = preferences.getBoolean("enabled", true);
            screenOnMode = screenOnModeLocked();
            nowPlaying = preferences.getBoolean("nowPlayingEnabled", true);
            images = preferences.getBoolean("notificationImages", true);
            weather = preferences.getBoolean("weatherMapsCompass", true);
            blocked = new HashSet<>(preferences.getStringSet("blocked", Set.of()));
            seen = new HashSet<>(preferences.getStringSet("applications", Set.of()));
            Set<String> packages = new HashSet<>(seen);
            packages.addAll(blocked);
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

        state.putBoolean("notificationAccessGranted", access);
        state.putBoolean("nowPlayingEnabled", nowPlaying);
        state.putBoolean("notificationImages", images);
        state.putBoolean("weatherMapsCompass", weather);
        state.putBoolean("notificationRelayEnabled", enabled);
        state.putBoolean("notificationOnlyWhenScreenOff", screenOnMode == NotificationRelayPolicy.ScreenOnMode.SKIP);
        state.putInt("notificationScreenOnMode", screenOnMode.code());
        state.putBoolean("notificationListenerConnected", AppleWatchNotificationListenerService.listenerConnected());
        state.putBoolean("notificationRelayReady", access && enabled && AppleWatchNotificationListenerService.relayReady());
        state.putInt("notificationPendingCount", AppleWatchNotificationListenerService.pendingCount());

        ArrayList<Bundle> applications = new ArrayList<>();
        for (Map.Entry<String, AppWatchPreferences> entry : appPrefs.entrySet()) {
            String pkg = entry.getKey();
            AppWatchPreferences prefs = entry.getValue();
            String label = resolvedNames.get(pkg);
            if (label == null || label.isBlank() || label.equals(pkg)) label = resolvePackageLabelCached(pm, pkg);
            if (label == null || label.isBlank()) label = storedNames.getOrDefault(pkg, pkg);
            Bundle row = new Bundle();
            row.putString("packageName", pkg);
            row.putString("name", label);
            row.putBoolean("enabled", !blocked.contains(pkg));
            row.putBoolean("observed", seen.contains(pkg));
            row.putInt("alertLevel", prefs.alertLevel());
            row.putInt("grouping", prefs.grouping());
            row.putBoolean("soundEnabled", prefs.soundEnabled());
            applications.add(row);
        }
        applications.sort((a, b) -> a.getString("name", "").compareToIgnoreCase(b.getString("name", "")));
        state.putParcelableArrayList("notificationApps", applications);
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
