package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bounded binary-plist, NPS command, and JSON/IPC codec facade for Phase M3 App Store settings,
 * Carousel per-app preferences, and Home Screen app layout.
 *
 * <p>Covers binary-verified keys in {@code com.apple.appstored} ({@code AutoSettingsData})
 * and {@code com.apple.Carousel} ({@code IconPositions}, {@code FavoriteApplications},
 * {@code MaximumFavoriteApplications}, {@code LiveActivitiesAppSettings},
 * {@code AppBacklightPrivacySettings}, {@code ReturnToAppSettings},
 * {@code AutoLaunchDepthSettings} + legacy v0 read fallback, and
 * {@code StingQuickSwitchSettings}). Raw Apple {@code ActiveDSID} values are strictly
 * withheld from IPC JSON, logs, and {@code toString()} output.</p>
 */
final class WatchAppPreferencesCodec {
    static final String BRIDGE_PREFIX = "BRIDGE_APP_PREFS_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_APP_PREFS_V1:";
    static final String COMMAND_UPDATE_PREFIX = "UPDATE_WATCH_APP_PREF:";
    static final int VERSION = 1;

    static final String DOMAIN_APPSTORED = "com.apple.appstored";
    static final String DOMAIN_CAROUSEL = "com.apple.Carousel";

    static final String KEY_AUTO_SETTINGS_DATA = "AutoSettingsData";
    static final String KEY_ICON_POSITIONS = "IconPositions";
    static final String KEY_FAVORITE_APPLICATIONS = "FavoriteApplications";
    static final String KEY_MAX_FAVORITE_APPLICATIONS = "MaximumFavoriteApplications";
    static final String KEY_LIVE_ACTIVITIES = "LiveActivitiesAppSettings";
    static final String KEY_BACKLIGHT_PRIVACY = "AppBacklightPrivacySettings";
    static final String KEY_RETURN_TO_APP = "ReturnToAppSettings";
    static final String KEY_AUTO_LAUNCH_DEPTH = "AutoLaunchDepthSettings";
    static final String KEY_AUTO_LAUNCH_DEPTH_APP = "AutoLaunchDepthApp";
    static final String KEY_AUTO_LAUNCH_DEPTH_ENABLED = "AutoLaunchDepthEnabled";
    static final String KEY_STING_QUICK_SWITCH = "StingQuickSwitchSettings";

    static final String GLOBAL_ALL_APPS = "com.apple.Carousel.AllApps";
    static final String GROUP_ALL_MUSIC_APPS = "com.apple.NanoAllMusicApps";
    static final String GROUP_ALL_WORKOUT_APPS = "com.apple.NanoAllWorkoutApps";

    static final int MAX_JSON_BYTES = 256 * 1024;
    static final int MAX_JSON_NODES = 32_768;
    static final int MAX_COMMAND_JSON_BYTES = 12 * 1024;
    static final int MAX_COMMAND_BASE64_CHARS = 16_384;
    static final int MAX_NPS_VALUE_BYTES = 256 * 1024;
    static final int MAX_NPS_OBJECTS = 8192;

    static final long MAX_SAFE_JSON_INT = BridgeCodecSupport.MAX_SAFE_JSON_INT;
    static final long MAX_EPOCH_MS = BridgeCodecSupport.MAX_EPOCH_MS;

    static final int MAX_ICON_NODES = 512;
    static final int MIN_HEX_COORD = -1000;
    static final int MAX_HEX_COORD = 1000;
    static final long MANUAL_USER_MOVE_REASON = 2L;

    static final int DEFAULT_MAX_FAVORITES = 10;
    static final int MIN_MAX_FAVORITES = 1;
    static final int MAX_FAVORITES_LIMIT = 32;

    static final int MAX_PER_APP_ENTRIES = 512;
    static final int MAX_STING_ACTIONS = 64;
    static final int MAX_RETURN_TO_APP_TIMEOUT_SECONDS = 86_400;

    private static final Pattern STING_ACTION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    enum DeltaKind {
        APP_STORE("appStore"),
        ICON_POSITIONS("iconPositions"),
        FAVORITE_APPLICATIONS("favoriteApplications"),
        LIVE_ACTIVITIES_GLOBAL("liveActivitiesGlobal"),
        LIVE_ACTIVITIES_APP("liveActivitiesApp"),
        BACKLIGHT_PRIVACY_GLOBAL("backlightPrivacyGlobal"),
        BACKLIGHT_PRIVACY_APP("backlightPrivacyApp"),
        RETURN_TO_APP("returnToApp"),
        DEPTH_AUTO_LAUNCH("depthAutoLaunch"),
        STING_QUICK_SWITCH("stingQuickSwitch");

        final String wireName;

        DeltaKind(String wireName) {
            this.wireName = wireName;
        }

        static DeltaKind fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Missing Watch app preference delta kind");
            }
            for (DeltaKind kind : values()) {
                if (kind.wireName.equals(name)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("Unsupported Watch app preference delta kind");
        }
    }

    /** Private HAL-only parsed App Store state carrying exact ActiveDSID (never exported). */
    record ParsedAppStore(Long activeDsid, boolean autoDownloadsEnabled, boolean autoUpdatesEnabled) {
        AppStoreState toPublicState() {
            return new AppStoreState(true, activeDsid != null, autoDownloadsEnabled, autoUpdatesEnabled);
        }

        @Override
        public String toString() {
            return "ParsedAppStore[redacted]";
        }
    }

    record AppStoreState(
            boolean observed,
            boolean activeDsidPresent,
            boolean autoDownloadsEnabled,
            boolean autoUpdatesEnabled) {
        static final AppStoreState UNOBSERVED = new AppStoreState(false, false, false, true);

        @Override
        public String toString() {
            return "AppStoreState[observed=" + observed + ", dsidPresent=" + activeDsidPresent + "]";
        }
    }

    record IconNode(String bundleId, int q, int r) {
        IconNode {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid icon node bundleId");
            }
            if (q < MIN_HEX_COORD || q > MAX_HEX_COORD || r < MIN_HEX_COORD || r > MAX_HEX_COORD) {
                throw new IllegalArgumentException("Icon node hex coordinate out of range");
            }
        }

        @Override
        public String toString() {
            return "IconNode[redacted]";
        }
    }

    /** Private HAL-only icon node retaining original watchOS Reason/DirectReason for unmoved nodes. */
    record InternalIconNode(String bundleId, int q, int r, long reason, long directReason) {
        InternalIconNode {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid internal icon node bundleId");
            }
            if (q < MIN_HEX_COORD || q > MAX_HEX_COORD || r < MIN_HEX_COORD || r > MAX_HEX_COORD) {
                throw new IllegalArgumentException("Internal icon node hex coordinate out of range");
            }
            if (reason < 0L || reason > MAX_SAFE_JSON_INT || directReason < 0L || directReason > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Internal icon node reason out of range");
            }
        }

        IconNode toPublic() {
            return new IconNode(bundleId, q, r);
        }

        @Override
        public String toString() {
            return "InternalIconNode[redacted]";
        }
    }

    record ParsedIconPositions(boolean verticalOnly, long lastReason, List<InternalIconNode> nodes) {
        ParsedIconPositions {
            if (lastReason < 0L || lastReason > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid icon positions lastReason");
            }
            Objects.requireNonNull(nodes, "Missing icon nodes");
            if (nodes.size() > MAX_ICON_NODES) {
                throw new IllegalArgumentException("Icon positions exceed bound");
            }
            Set<String> seen = new HashSet<>(nodes.size() * 2);
            for (InternalIconNode node : nodes) {
                Objects.requireNonNull(node, "Null icon node");
                if (!seen.add(node.bundleId())) {
                    throw new IllegalArgumentException("Duplicate icon node bundleId");
                }
            }
            nodes = List.copyOf(nodes);
        }

        IconPositionsState toPublicState() {
            List<IconNode> out = new ArrayList<>(nodes.size());
            for (InternalIconNode node : nodes) {
                out.add(node.toPublic());
            }
            return new IconPositionsState(true, verticalOnly, lastReason, out);
        }

        @Override
        public String toString() {
            return "ParsedIconPositions[nodes=" + nodes.size() + "]";
        }
    }

    record IconPositionsState(
            boolean observed,
            boolean verticalOnly,
            long lastReason,
            List<IconNode> nodes) {
        static final IconPositionsState UNOBSERVED = new IconPositionsState(false, true, 0L, List.of());

        IconPositionsState {
            if (lastReason < 0L || lastReason > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid iconPositions lastReason");
            }
            Objects.requireNonNull(nodes, "Missing iconPositions nodes");
            if (nodes.size() > MAX_ICON_NODES) {
                throw new IllegalArgumentException("iconPositions nodes exceed bound");
            }
            Set<String> seen = new HashSet<>(nodes.size() * 2);
            for (IconNode node : nodes) {
                Objects.requireNonNull(node, "Null icon node");
                if (!seen.add(node.bundleId())) {
                    throw new IllegalArgumentException("Duplicate iconPositions bundleId");
                }
            }
            nodes = List.copyOf(nodes);
        }

        @Override
        public String toString() {
            return "IconPositionsState[observed=" + observed + ", nodes=" + nodes.size() + "]";
        }
    }

    record FavoritesState(boolean observed, int maxFavorites, List<String> bundleIds) {
        static final FavoritesState UNOBSERVED = new FavoritesState(false, DEFAULT_MAX_FAVORITES, List.of());

        FavoritesState {
            if (maxFavorites < MIN_MAX_FAVORITES || maxFavorites > MAX_FAVORITES_LIMIT) {
                throw new IllegalArgumentException("Invalid maxFavorites bound");
            }
            Objects.requireNonNull(bundleIds, "Missing favorite bundleIds");
            if (bundleIds.size() > MAX_FAVORITES_LIMIT) {
                throw new IllegalArgumentException("Favorite applications list exceeds bound");
            }
            Set<String> seen = new HashSet<>(bundleIds.size() * 2);
            for (String bundleId : bundleIds) {
                if (!AppSyncConduitCodec.validBundleId(bundleId) || !seen.add(bundleId)) {
                    throw new IllegalArgumentException("Invalid or duplicate favorite bundleId");
                }
            }
            bundleIds = List.copyOf(bundleIds);
        }

        @Override
        public String toString() {
            return "FavoritesState[observed=" + observed + ", count=" + bundleIds.size() + "]";
        }
    }

    record LiveActivitiesAppEntry(String bundleId, boolean allow, int autoLaunchBehavior) {
        LiveActivitiesAppEntry {
            if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
                throw new IllegalArgumentException("Invalid Live Activities app bundleId");
            }
            if (autoLaunchBehavior < 0 || autoLaunchBehavior > 2) {
                throw new IllegalArgumentException("Invalid Live Activities autoLaunchBehavior");
            }
        }

        @Override
        public String toString() {
            return "LiveActivitiesAppEntry[redacted]";
        }
    }

    record LiveActivitiesState(
            boolean observed,
            boolean globalAllow,
            boolean globalAutoLaunch,
            List<LiveActivitiesAppEntry> apps) {
        static final LiveActivitiesState UNOBSERVED = new LiveActivitiesState(false, true, true, List.of());

        LiveActivitiesState {
            Objects.requireNonNull(apps, "Missing Live Activities apps");
            if (apps.size() > MAX_PER_APP_ENTRIES) {
                throw new IllegalArgumentException("Live Activities apps exceed bound");
            }
            Set<String> seen = new HashSet<>(apps.size() * 2);
            for (LiveActivitiesAppEntry app : apps) {
                Objects.requireNonNull(app, "Null Live Activities app entry");
                if (!seen.add(app.bundleId())) {
                    throw new IllegalArgumentException("Duplicate Live Activities app bundleId");
                }
            }
            apps = List.copyOf(apps);
        }

        @Override
        public String toString() {
            return "LiveActivitiesState[observed=" + observed + ", apps=" + apps.size() + "]";
        }
    }

    record BacklightPrivacyAppEntry(
            String bundleId,
            boolean privateForApp,
            boolean privateForNotification,
            boolean privateForLiveActivities) {
        BacklightPrivacyAppEntry {
            if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
                throw new IllegalArgumentException("Invalid Backlight Privacy app bundleId");
            }
        }

        @Override
        public String toString() {
            return "BacklightPrivacyAppEntry[redacted]";
        }
    }

    record BacklightPrivacyState(
            boolean observed,
            boolean globalPrivateForApp,
            boolean globalPrivateForNotification,
            boolean globalPrivateForLiveActivities,
            List<BacklightPrivacyAppEntry> apps) {
        static final BacklightPrivacyState UNOBSERVED =
                new BacklightPrivacyState(false, false, false, false, List.of());

        BacklightPrivacyState {
            Objects.requireNonNull(apps, "Missing Backlight Privacy apps");
            if (apps.size() > MAX_PER_APP_ENTRIES) {
                throw new IllegalArgumentException("Backlight Privacy apps exceed bound");
            }
            Set<String> seen = new HashSet<>(apps.size() * 2);
            for (BacklightPrivacyAppEntry app : apps) {
                Objects.requireNonNull(app, "Null Backlight Privacy app entry");
                if (!seen.add(app.bundleId())) {
                    throw new IllegalArgumentException("Duplicate Backlight Privacy app bundleId");
                }
            }
            apps = List.copyOf(apps);
        }

        @Override
        public String toString() {
            return "BacklightPrivacyState[observed=" + observed + ", apps=" + apps.size() + "]";
        }
    }

    record ReturnToAppEntry(
            String bundleId,
            Integer customTimeoutSeconds,
            boolean sessionCapable,
            boolean alwaysReturnInSession) {
        ReturnToAppEntry {
            if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
                throw new IllegalArgumentException("Invalid ReturnToApp bundleId");
            }
            if (customTimeoutSeconds != null) {
                int t = customTimeoutSeconds;
                if (t != -1 && (t < 0 || t > MAX_RETURN_TO_APP_TIMEOUT_SECONDS)) {
                    throw new IllegalArgumentException("Invalid ReturnToApp customTimeoutSeconds");
                }
            }
        }

        @Override
        public String toString() {
            return "ReturnToAppEntry[redacted]";
        }
    }

    record ReturnToAppState(boolean observed, List<ReturnToAppEntry> apps) {
        static final ReturnToAppState UNOBSERVED = new ReturnToAppState(false, List.of());

        ReturnToAppState {
            Objects.requireNonNull(apps, "Missing ReturnToApp apps");
            if (apps.size() > MAX_PER_APP_ENTRIES) {
                throw new IllegalArgumentException("ReturnToApp apps exceed bound");
            }
            Set<String> seen = new HashSet<>(apps.size() * 2);
            for (ReturnToAppEntry app : apps) {
                Objects.requireNonNull(app, "Null ReturnToApp app entry");
                if (!seen.add(app.bundleId())) {
                    throw new IllegalArgumentException("Duplicate ReturnToApp bundleId");
                }
            }
            apps = List.copyOf(apps);
        }

        boolean isSessionCapable(String bundleId) {
            if (bundleId == null) {
                return false;
            }
            for (ReturnToAppEntry entry : apps) {
                if (bundleId.equals(entry.bundleId())) {
                    return entry.sessionCapable();
                }
            }
            return false;
        }

        @Override
        public String toString() {
            return "ReturnToAppState[observed=" + observed + ", apps=" + apps.size() + "]";
        }
    }

    record DepthAutoLaunchState(boolean observed, int behavior, String bundleId, int threshold) {
        static final DepthAutoLaunchState UNOBSERVED = new DepthAutoLaunchState(false, 0, null, 0);

        DepthAutoLaunchState {
            if (behavior < 0 || behavior > 2) {
                throw new IllegalArgumentException("Invalid depthAutoLaunch behavior");
            }
            if (threshold < 0 || threshold > 1) {
                throw new IllegalArgumentException("Invalid depthAutoLaunch threshold");
            }
            if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid depthAutoLaunch bundleId");
            }
        }

        @Override
        public String toString() {
            return "DepthAutoLaunchState[observed=" + observed + ", behavior=" + behavior + "]";
        }
    }

    record ParsedDepthAutoLaunch(int behavior, String bundleId, int threshold, long changeSource) {
        ParsedDepthAutoLaunch {
            if (behavior < 0 || behavior > 2 || threshold < 0 || threshold > 1) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings values");
            }
            if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings bundleID");
            }
            if (changeSource < 0L || changeSource > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings changeSource");
            }
        }

        DepthAutoLaunchState toPublicState() {
            return new DepthAutoLaunchState(true, behavior, bundleId, threshold);
        }

        @Override
        public String toString() {
            return "ParsedDepthAutoLaunch[behavior=" + behavior + ", threshold=" + threshold + "]";
        }
    }

    record StingQuickSwitchState(
            boolean observed,
            boolean enabled,
            Map<String, Boolean> actionAvailability) {
        static final StingQuickSwitchState UNOBSERVED = new StingQuickSwitchState(false, true, Map.of());

        StingQuickSwitchState {
            Objects.requireNonNull(actionAvailability, "Missing sting actionAvailability");
            if (actionAvailability.size() > MAX_STING_ACTIONS) {
                throw new IllegalArgumentException("Sting actionAvailability exceeds bound");
            }
            TreeMap<String, Boolean> sorted = new TreeMap<>();
            for (Map.Entry<String, Boolean> entry : actionAvailability.entrySet()) {
                String key = entry.getKey();
                Boolean val = entry.getValue();
                if (!validStingActionKey(key) || val == null) {
                    throw new IllegalArgumentException("Invalid Sting actionAvailability entry");
                }
                sorted.put(key, val);
            }
            actionAvailability = Collections.unmodifiableMap(sorted);
        }

        @Override
        public String toString() {
            return "StingQuickSwitchState[observed=" + observed + ", actions=" + actionAvailability.size() + "]";
        }
    }

    record Snapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            boolean canEdit,
            boolean truncated,
            AppStoreState appStore,
            IconPositionsState iconPositions,
            FavoritesState favorites,
            LiveActivitiesState liveActivities,
            BacklightPrivacyState backlightPrivacy,
            ReturnToAppState returnToApp,
            DepthAutoLaunchState depthAutoLaunch,
            StingQuickSwitchState stingQuickSwitch) {

        Snapshot(
                int version,
                UUID pair,
                UUID epoch,
                long revision,
                long observedAt,
                boolean canEdit,
                AppStoreState appStore,
                IconPositionsState iconPositions,
                FavoritesState favorites,
                LiveActivitiesState liveActivities,
                BacklightPrivacyState backlightPrivacy,
                ReturnToAppState returnToApp,
                DepthAutoLaunchState depthAutoLaunch,
                StingQuickSwitchState stingQuickSwitch) {
            this(version, pair, epoch, revision, observedAt, canEdit, false,
                    appStore, iconPositions, favorites, liveActivities,
                    backlightPrivacy, returnToApp, depthAutoLaunch, stingQuickSwitch);
        }

        Snapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch app preferences snapshot version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid Watch app preferences revision");
            }
            if (observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid Watch app preferences observedAt");
            }
            Objects.requireNonNull(appStore, "Missing appStore");
            Objects.requireNonNull(iconPositions, "Missing iconPositions");
            Objects.requireNonNull(favorites, "Missing favorites");
            Objects.requireNonNull(liveActivities, "Missing liveActivities");
            Objects.requireNonNull(backlightPrivacy, "Missing backlightPrivacy");
            Objects.requireNonNull(returnToApp, "Missing returnToApp");
            Objects.requireNonNull(depthAutoLaunch, "Missing depthAutoLaunch");
            Objects.requireNonNull(stingQuickSwitch, "Missing stingQuickSwitch");
        }

        Snapshot asOfflineReadOnly() {
            if (!canEdit) {
                return this;
            }
            return new Snapshot(
                    version, pair, epoch, revision, observedAt, false, truncated,
                    appStore, iconPositions, favorites, liveActivities,
                    backlightPrivacy, returnToApp, depthAutoLaunch, stingQuickSwitch);
        }

        boolean matchesIconPositionsUpdate(UpdateDelta delta) {
            if (delta == null || delta.kind() != DeltaKind.ICON_POSITIONS) {
                return false;
            }
            List<IconNode> nodes = iconPositions.nodes();
            if (nodes.isEmpty()) {
                return false;
            }
            if (delta.moveBundleId() != null) {
                Integer toIndex = delta.toIndex();
                if (toIndex == null || toIndex < 0 || toIndex >= nodes.size()) {
                    return false;
                }
                for (IconNode node : nodes) {
                    if (delta.moveBundleId().equals(node.bundleId())) {
                        return true;
                    }
                }
                return false;
            }
            List<String> ordered = delta.orderedBundleIds();
            if (ordered == null || ordered.size() != nodes.size()) {
                return false;
            }
            Set<String> expected = new HashSet<>(nodes.size() * 2);
            for (IconNode node : nodes) {
                expected.add(node.bundleId());
            }
            return expected.equals(new HashSet<>(ordered));
        }

        @Override
        public String toString() {
            return "WatchAppPreferencesSnapshot[rev=" + revision
                    + ", canEdit=" + canEdit
                    + ", truncated=" + truncated
                    + ", icons=" + iconPositions.nodes().size()
                    + ", favorites=" + favorites.bundleIds().size() + "]";
        }
    }

    record UpdateDelta(
            DeltaKind kind,
            Boolean autoDownloadsEnabled,
            Boolean autoUpdatesEnabled,
            List<String> orderedBundleIds,
            String moveBundleId,
            Integer toIndex,
            List<String> favoriteBundleIds,
            String bundleId,
            boolean resetToDefault,
            Boolean allow,
            Boolean autoLaunch,
            Integer autoLaunchBehavior,
            Boolean privateForApp,
            Boolean privateForNotification,
            Boolean privateForLiveActivities,
            boolean hasCustomTimeout,
            Integer customTimeoutSeconds,
            Boolean alwaysReturnInSession,
            Integer depthBehavior,
            Integer depthThreshold,
            Boolean stingEnabled,
            Map<String, Boolean> stingActionAvailability) {

        UpdateDelta {
            Objects.requireNonNull(kind, "Missing delta kind");
            if (orderedBundleIds != null) {
                orderedBundleIds = List.copyOf(orderedBundleIds);
            }
            if (favoriteBundleIds != null) {
                favoriteBundleIds = List.copyOf(favoriteBundleIds);
            }
            if (stingActionAvailability != null) {
                stingActionAvailability = Collections.unmodifiableMap(new TreeMap<>(stingActionAvailability));
            }
        }

        @Override
        public String toString() {
            return "UpdateDelta[kind=" + kind + "]";
        }
    }

    private WatchAppPreferencesCodec() {
    }

    static boolean isTrackedKey(String domain, String key) {
        if (domain == null || key == null) {
            return false;
        }
        if (DOMAIN_APPSTORED.equals(domain)) {
            return KEY_AUTO_SETTINGS_DATA.equals(key);
        }
        if (DOMAIN_CAROUSEL.equals(domain)) {
            return KEY_ICON_POSITIONS.equals(key)
                    || KEY_FAVORITE_APPLICATIONS.equals(key)
                    || KEY_MAX_FAVORITE_APPLICATIONS.equals(key)
                    || KEY_LIVE_ACTIVITIES.equals(key)
                    || KEY_BACKLIGHT_PRIVACY.equals(key)
                    || KEY_RETURN_TO_APP.equals(key)
                    || KEY_AUTO_LAUNCH_DEPTH.equals(key)
                    || KEY_AUTO_LAUNCH_DEPTH_APP.equals(key)
                    || KEY_AUTO_LAUNCH_DEPTH_ENABLED.equals(key)
                    || KEY_STING_QUICK_SWITCH.equals(key);
        }
        return false;
    }

    static boolean validStingActionKey(String key) {
        return key != null && STING_ACTION_PATTERN.matcher(key).matches();
    }

    // --- Command wire & JSON snapshot delegates ---

    static boolean isCommand(String command) {
        return WatchAppPreferencesJsonCodec.isCommand(command);
    }

    static String encodeUpdateCommand(String payloadJson) {
        return WatchAppPreferencesJsonCodec.encodeUpdateCommand(payloadJson);
    }

    static UpdateDelta parseUpdateCommand(String command) {
        return WatchAppPreferencesJsonCodec.parseUpdateCommand(command);
    }

    static UpdateDelta parseUpdateJson(String payloadJson) {
        return WatchAppPreferencesJsonCodec.parseUpdateJson(payloadJson);
    }

    static UpdateDelta parseUpdateUtf8(byte[] raw) {
        return WatchAppPreferencesJsonCodec.parseUpdateUtf8(raw);
    }

    static String encodeJson(Snapshot snapshot) {
        return WatchAppPreferencesJsonCodec.encodeJson(snapshot);
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        return WatchAppPreferencesJsonCodec.encodeUtf8(snapshot);
    }

    static Snapshot decodeJson(String json) {
        return WatchAppPreferencesJsonCodec.decodeJson(json);
    }

    static Snapshot decodeUtf8(byte[] raw) {
        return WatchAppPreferencesJsonCodec.decodeUtf8(raw);
    }

    // --- Binary plist decoder & merge-encoder delegates ---

    static ParsedAppStore decodeAutoSettingsData(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeAutoSettingsData(raw);
    }

    static ParsedIconPositions decodeIconPositions(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeIconPositions(raw);
    }

    static List<String> decodeFavoriteApplications(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeFavoriteApplications(raw);
    }

    static int decodeMaximumFavoriteApplications(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeMaximumFavoriteApplications(raw);
    }

    static LiveActivitiesState decodeLiveActivities(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeLiveActivities(raw);
    }

    static BacklightPrivacyState decodeBacklightPrivacy(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeBacklightPrivacy(raw);
    }

    static ReturnToAppState decodeReturnToApp(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeReturnToApp(raw);
    }

    static Integer decodeReturnToAppTimeout(Object raw) {
        return WatchAppPreferencesBplistCodec.decodeReturnToAppTimeout(raw);
    }

    static ParsedDepthAutoLaunch decodeAutoLaunchDepthSettings(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeAutoLaunchDepthSettings(raw);
    }

    static String decodeLegacyAutoLaunchDepthApp(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeLegacyAutoLaunchDepthApp(raw);
    }

    static boolean decodeLegacyAutoLaunchDepthEnabled(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeLegacyAutoLaunchDepthEnabled(raw);
    }

    static StingQuickSwitchState decodeStingQuickSwitch(byte[] raw) {
        return WatchAppPreferencesBplistCodec.decodeStingQuickSwitch(raw);
    }

    static byte[] encodeAutoSettingsData(
            byte[] rawObserved,
            Long activeDsid,
            Boolean autoDownloadsEnabled,
            Boolean autoUpdatesEnabled) {
        return WatchAppPreferencesBplistCodec.encodeAutoSettingsData(
                rawObserved, activeDsid, autoDownloadsEnabled, autoUpdatesEnabled);
    }

    static byte[] encodeIconPositionsReorder(
            byte[] rawObserved,
            ParsedIconPositions observed,
            UpdateDelta delta) {
        return WatchAppPreferencesBplistCodec.encodeIconPositionsReorder(rawObserved, observed, delta);
    }

    static byte[] encodeFavoriteApplications(List<String> bundleIds, int maxFavorites) {
        return WatchAppPreferencesBplistCodec.encodeFavoriteApplications(bundleIds, maxFavorites);
    }

    static byte[] encodeLiveActivitiesGlobal(byte[] rawObserved, boolean allow, boolean autoLaunch) {
        return WatchAppPreferencesBplistCodec.encodeLiveActivitiesGlobal(rawObserved, allow, autoLaunch);
    }

    static byte[] encodeLiveActivitiesApp(
            byte[] rawObserved,
            String bundleId,
            boolean resetToDefault,
            Boolean allow,
            Integer autoLaunchBehavior) {
        return WatchAppPreferencesBplistCodec.encodeLiveActivitiesApp(
                rawObserved, bundleId, resetToDefault, allow, autoLaunchBehavior);
    }

    static byte[] encodeBacklightPrivacyGlobal(
            byte[] rawObserved,
            boolean privateForApp,
            boolean privateForNotification,
            boolean privateForLiveActivities) {
        return WatchAppPreferencesBplistCodec.encodeBacklightPrivacyGlobal(
                rawObserved, privateForApp, privateForNotification, privateForLiveActivities);
    }

    static byte[] encodeBacklightPrivacyApp(
            byte[] rawObserved,
            String bundleId,
            boolean resetToDefault,
            Boolean privateForApp,
            Boolean privateForNotification,
            Boolean privateForLiveActivities) {
        return WatchAppPreferencesBplistCodec.encodeBacklightPrivacyApp(
                rawObserved, bundleId, resetToDefault, privateForApp, privateForNotification, privateForLiveActivities);
    }

    static byte[] encodeReturnToApp(
            byte[] rawObserved,
            ReturnToAppState observed,
            String bundleId,
            boolean resetToDefault,
            boolean hasCustomTimeout,
            Integer customTimeoutSeconds,
            Boolean alwaysReturnInSession) {
        return WatchAppPreferencesBplistCodec.encodeReturnToApp(
                rawObserved, observed, bundleId, resetToDefault,
                hasCustomTimeout, customTimeoutSeconds, alwaysReturnInSession);
    }

    static byte[] encodeAutoLaunchDepth(
            byte[] rawObserved,
            ParsedDepthAutoLaunch observed,
            int behavior,
            String bundleId,
            int threshold) {
        return WatchAppPreferencesBplistCodec.encodeAutoLaunchDepth(
                rawObserved, observed, behavior, bundleId, threshold);
    }

    static byte[] encodeStingQuickSwitch(
            byte[] rawObserved,
            Boolean enabled,
            Map<String, Boolean> actionAvailability) {
        return WatchAppPreferencesBplistCodec.encodeStingQuickSwitch(
                rawObserved, enabled, actionAvailability);
    }
}
