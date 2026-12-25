package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bounded binary-plist, NPS command, and JSON/IPC codec for Phase M3 App Store settings,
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

    static final long MAX_SAFE_JSON_INT = 9_007_199_254_740_992L;
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;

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

    private static final int MAX_PLIST_COPY_DEPTH = 64;
    private static final Pattern STING_ACTION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern STRICT_BASE64 = Pattern.compile("^[A-Za-z0-9+/]+={0,2}$");

    private static final Set<String> ROOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAt",
            "canEdit",
            "truncated",
            "appStore",
            "iconPositions",
            "favorites",
            "liveActivities",
            "backlightPrivacy",
            "returnToApp",
            "depthAutoLaunch",
            "stingQuickSwitch");

    private static final Set<String> APP_STORE_KEYS = Set.of(
            "observed",
            "activeDsidPresent",
            "autoDownloadsEnabled",
            "autoUpdatesEnabled");

    private static final Set<String> ICON_POSITIONS_KEYS = Set.of(
            "observed",
            "verticalOnly",
            "lastReason",
            "nodes");

    private static final Set<String> ICON_NODE_KEYS = Set.of(
            "bundleId",
            "q",
            "r");

    private static final Set<String> FAVORITES_KEYS = Set.of(
            "observed",
            "maxFavorites",
            "bundleIds");

    private static final Set<String> LIVE_ACTIVITIES_KEYS = Set.of(
            "observed",
            "globalAllow",
            "globalAutoLaunch",
            "apps");

    private static final Set<String> LIVE_ACTIVITIES_APP_KEYS = Set.of(
            "bundleId",
            "allow",
            "autoLaunchBehavior");

    private static final Set<String> BACKLIGHT_PRIVACY_KEYS = Set.of(
            "observed",
            "globalPrivateForApp",
            "globalPrivateForNotification",
            "globalPrivateForLiveActivities",
            "apps");

    private static final Set<String> BACKLIGHT_PRIVACY_APP_KEYS = Set.of(
            "bundleId",
            "privateForApp",
            "privateForNotification",
            "privateForLiveActivities");

    private static final Set<String> RETURN_TO_APP_KEYS = Set.of(
            "observed",
            "apps");

    private static final Set<String> RETURN_TO_APP_ENTRY_KEYS = Set.of(
            "bundleId",
            "customTimeoutSeconds",
            "sessionCapable",
            "alwaysReturnInSession");

    private static final Set<String> DEPTH_AUTO_LAUNCH_KEYS = Set.of(
            "observed",
            "behavior",
            "bundleId",
            "threshold");

    private static final Set<String> STING_QUICK_SWITCH_KEYS = Set.of(
            "observed",
            "enabled",
            "actionAvailability");

    private static final Set<String> DELTA_APP_STORE_KEYS = Set.of(
            "kind", "autoDownloadsEnabled", "autoUpdatesEnabled");
    private static final Set<String> DELTA_ICON_POSITIONS_KEYS = Set.of(
            "kind", "orderedBundleIds", "moveBundleId", "toIndex");
    private static final Set<String> DELTA_FAVORITES_KEYS = Set.of(
            "kind", "bundleIds");
    private static final Set<String> DELTA_LIVE_GLOBAL_KEYS = Set.of(
            "kind", "allow", "autoLaunch");
    private static final Set<String> DELTA_LIVE_APP_KEYS = Set.of(
            "kind", "bundleId", "resetToDefault", "allow", "autoLaunchBehavior");
    private static final Set<String> DELTA_PRIVACY_GLOBAL_KEYS = Set.of(
            "kind", "privateForApp", "privateForNotification", "privateForLiveActivities");
    private static final Set<String> DELTA_PRIVACY_APP_KEYS = Set.of(
            "kind", "bundleId", "resetToDefault", "privateForApp",
            "privateForNotification", "privateForLiveActivities");
    private static final Set<String> DELTA_RETURN_TO_APP_KEYS = Set.of(
            "kind", "bundleId", "resetToDefault", "customTimeoutSeconds", "alwaysReturnInSession");
    private static final Set<String> DELTA_DEPTH_KEYS = Set.of(
            "kind", "behavior", "bundleId", "threshold");
    private static final Set<String> DELTA_STING_KEYS = Set.of(
            "kind", "enabled", "actionAvailability");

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

    // --- Command wire helpers ---

    static boolean isCommand(String command) {
        if (command == null || !command.startsWith(COMMAND_UPDATE_PREFIX)) {
            return false;
        }
        try {
            parseUpdateCommand(command);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String encodeUpdateCommand(String payloadJson) {
        if (payloadJson == null || payloadJson.isEmpty()) {
            throw new IllegalArgumentException("Missing Watch app preference update JSON");
        }
        byte[] utf8 = payloadJson.getBytes(StandardCharsets.UTF_8);
        try {
            parseUpdateUtf8(utf8);
            String b64 = Base64.getEncoder().encodeToString(utf8);
            if (b64.length() > MAX_COMMAND_BASE64_CHARS) {
                throw new IllegalArgumentException("Encoded Watch app preference command exceeds limit");
            }
            return COMMAND_UPDATE_PREFIX + b64;
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static UpdateDelta parseUpdateCommand(String command) {
        if (command == null || !command.startsWith(COMMAND_UPDATE_PREFIX)) {
            throw new IllegalArgumentException("Not a Watch app preference update command");
        }
        if (command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0 || command.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Control character in Watch app preference command");
        }
        String encoded = command.substring(COMMAND_UPDATE_PREFIX.length());
        if (encoded.isEmpty() || encoded.length() > MAX_COMMAND_BASE64_CHARS
                || !STRICT_BASE64.matcher(encoded).matches()) {
            throw new IllegalArgumentException("Invalid Base64 Watch app preference command");
        }
        byte[] decoded = null;
        try {
            decoded = Base64.getDecoder().decode(encoded);
            return parseUpdateUtf8(decoded);
        } finally {
            if (decoded != null) {
                Arrays.fill(decoded, (byte) 0);
            }
        }
    }

    static UpdateDelta parseUpdateJson(String payloadJson) {
        if (payloadJson == null || payloadJson.isEmpty()) {
            throw new IllegalArgumentException("Missing Watch app preference update JSON");
        }
        byte[] raw = payloadJson.getBytes(StandardCharsets.UTF_8);
        try {
            return parseUpdateUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static UpdateDelta parseUpdateUtf8(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_COMMAND_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid Watch app preference update payload size");
        }
        Object decoded = BoundedJson.decode(raw, MAX_COMMAND_JSON_BYTES, 4096);
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Watch app preference update must be a JSON object");
        }
        DeltaKind kind = DeltaKind.fromWireName(requireString(map, "kind"));
        return switch (kind) {
            case APP_STORE -> {
                requireAllowedKeys(map, DELTA_APP_STORE_KEYS);
                Boolean downloads = optionalBoolean(map, "autoDownloadsEnabled");
                Boolean updates = optionalBoolean(map, "autoUpdatesEnabled");
                if (downloads == null && updates == null) {
                    throw new IllegalArgumentException("appStore update requires at least one setting");
                }
                yield new UpdateDelta(kind, downloads, updates,
                        null, null, null, null, null, false,
                        null, null, null, null, null, null,
                        false, null, null, null, null, null, null);
            }
            case ICON_POSITIONS -> {
                requireAllowedKeys(map, DELTA_ICON_POSITIONS_KEYS);
                boolean hasOrdered = map.containsKey("orderedBundleIds") && map.get("orderedBundleIds") != null;
                boolean hasMove = map.containsKey("moveBundleId") || map.containsKey("toIndex");
                if (hasOrdered == hasMove) {
                    throw new IllegalArgumentException("iconPositions update must specify orderedBundleIds OR moveBundleId+toIndex");
                }
                if (hasOrdered) {
                    List<String> ordered = parseUniqueBundleIdList(map.get("orderedBundleIds"), 1, MAX_ICON_NODES);
                    yield new UpdateDelta(kind, null, null, ordered, null, null,
                            null, null, false, null, null, null, null, null, null,
                            false, null, null, null, null, null, null);
                } else {
                    String moveBundleId = requireValidBundleId(map, "moveBundleId");
                    int toIndex = requireInt(map, "toIndex");
                    if (toIndex < 0 || toIndex >= MAX_ICON_NODES) {
                        throw new IllegalArgumentException("iconPositions toIndex out of bounds");
                    }
                    yield new UpdateDelta(kind, null, null, null, moveBundleId, toIndex,
                            null, null, false, null, null, null, null, null, null,
                            false, null, null, null, null, null, null);
                }
            }
            case FAVORITE_APPLICATIONS -> {
                requireAllowedKeys(map, DELTA_FAVORITES_KEYS);
                List<String> ids = parseUniqueBundleIdList(map.get("bundleIds"), 0, MAX_FAVORITES_LIMIT);
                yield new UpdateDelta(kind, null, null, null, null, null, ids,
                        null, false, null, null, null, null, null, null,
                        false, null, null, null, null, null, null);
            }
            case LIVE_ACTIVITIES_GLOBAL -> {
                requireAllowedKeys(map, DELTA_LIVE_GLOBAL_KEYS);
                boolean allow = requireBoolean(map, "allow");
                boolean autoLaunch = requireBoolean(map, "autoLaunch");
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        null, false, allow, autoLaunch, null, null, null, null,
                        false, null, null, null, null, null, null);
            }
            case LIVE_ACTIVITIES_APP -> {
                requireAllowedKeys(map, DELTA_LIVE_APP_KEYS);
                String bundleId = requireNonGlobalBundleId(map, "bundleId");
                boolean reset = Boolean.TRUE.equals(optionalBoolean(map, "resetToDefault"));
                Boolean allow = optionalBoolean(map, "allow");
                Integer behavior = optionalInt(map, "autoLaunchBehavior");
                if (behavior != null && (behavior < 0 || behavior > 2)) {
                    throw new IllegalArgumentException("Invalid Live Activities autoLaunchBehavior");
                }
                if (!reset && allow == null && behavior == null) {
                    throw new IllegalArgumentException("liveActivitiesApp update requires allow or autoLaunchBehavior");
                }
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        bundleId, reset, allow, null, behavior, null, null, null,
                        false, null, null, null, null, null, null);
            }
            case BACKLIGHT_PRIVACY_GLOBAL -> {
                requireAllowedKeys(map, DELTA_PRIVACY_GLOBAL_KEYS);
                boolean forApp = requireBoolean(map, "privateForApp");
                boolean forNotif = requireBoolean(map, "privateForNotification");
                boolean forLive = requireBoolean(map, "privateForLiveActivities");
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        null, false, null, null, null, forApp, forNotif, forLive,
                        false, null, null, null, null, null, null);
            }
            case BACKLIGHT_PRIVACY_APP -> {
                requireAllowedKeys(map, DELTA_PRIVACY_APP_KEYS);
                String bundleId = requireNonGlobalBundleId(map, "bundleId");
                boolean reset = Boolean.TRUE.equals(optionalBoolean(map, "resetToDefault"));
                Boolean forApp = optionalBoolean(map, "privateForApp");
                Boolean forNotif = optionalBoolean(map, "privateForNotification");
                Boolean forLive = optionalBoolean(map, "privateForLiveActivities");
                if (!reset && forApp == null && forNotif == null && forLive == null) {
                    throw new IllegalArgumentException("backlightPrivacyApp update requires at least one flag");
                }
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        bundleId, reset, null, null, null, forApp, forNotif, forLive,
                        false, null, null, null, null, null, null);
            }
            case RETURN_TO_APP -> {
                requireAllowedKeys(map, DELTA_RETURN_TO_APP_KEYS);
                String bundleId = requireNonGlobalBundleId(map, "bundleId");
                boolean reset = Boolean.TRUE.equals(optionalBoolean(map, "resetToDefault"));
                boolean hasTimeout = map.containsKey("customTimeoutSeconds");
                Integer timeout = null;
                if (hasTimeout && map.get("customTimeoutSeconds") != null) {
                    int val = requireInt(map, "customTimeoutSeconds");
                    if (val != -1 && val != 120 && val != 3600) {
                        throw new IllegalArgumentException("Unsupported ReturnToApp write timeout");
                    }
                    timeout = val;
                }
                Boolean alwaysInSession = optionalBoolean(map, "alwaysReturnInSession");
                if (!reset && !hasTimeout && alwaysInSession == null) {
                    throw new IllegalArgumentException("returnToApp update requires a setting or resetToDefault");
                }
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        bundleId, reset, null, null, null, null, null, null,
                        hasTimeout, timeout, alwaysInSession, null, null, null, null);
            }
            case DEPTH_AUTO_LAUNCH -> {
                requireAllowedKeys(map, DELTA_DEPTH_KEYS);
                int behavior = requireInt(map, "behavior");
                int threshold = requireInt(map, "threshold");
                if (behavior < 0 || behavior > 2 || threshold < 0 || threshold > 1) {
                    throw new IllegalArgumentException("Invalid depthAutoLaunch behavior or threshold");
                }
                String bundleId = optionalString(map, "bundleId");
                if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
                    throw new IllegalArgumentException("Invalid depthAutoLaunch bundleId");
                }
                if (behavior == 1 && bundleId == null) {
                    throw new IllegalArgumentException("depthAutoLaunch behavior=1 requires bundleId");
                }
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        bundleId, false, null, null, null, null, null, null,
                        false, null, null, behavior, threshold, null, null);
            }
            case STING_QUICK_SWITCH -> {
                requireAllowedKeys(map, DELTA_STING_KEYS);
                Boolean enabled = optionalBoolean(map, "enabled");
                Map<String, Boolean> actions = null;
                if (map.containsKey("actionAvailability") && map.get("actionAvailability") != null) {
                    actions = parseStingActionMap(map.get("actionAvailability"));
                }
                if (enabled == null && (actions == null || actions.isEmpty())) {
                    throw new IllegalArgumentException("stingQuickSwitch update requires enabled or actionAvailability");
                }
                yield new UpdateDelta(kind, null, null, null, null, null, null,
                        null, false, null, null, null, null, null, null,
                        false, null, null, null, null, enabled, actions);
            }
        };
    }

    // --- Binary plist decoders (NPS value bytes) ---

    static ParsedAppStore decodeAutoSettingsData(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> dict)) {
                throw new IllegalArgumentException("AutoSettingsData must be a dictionary");
            }
            Long activeDsid = readOptionalInteger(dict.get("ActiveDSID"));
            if (activeDsid == null) {
                return new ParsedAppStore(null, false, true);
            }
            Object accountObj = dict.get(Long.toString(activeDsid));
            if (accountObj == null && activeDsid < 0L) {
                accountObj = dict.get(Long.toUnsignedString(activeDsid));
            }
            boolean autoDownloads = false;
            boolean autoUpdates = true;
            if (accountObj instanceof Map<?, ?> account) {
                autoDownloads = readBoolean(account.get("AutoDownloadsEnabled"), false);
                autoUpdates = readBoolean(account.get("AutoUpdatesEnabled"), true);
            }
            return new ParsedAppStore(activeDsid, autoDownloads, autoUpdates);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static ParsedIconPositions decodeIconPositions(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (decoded instanceof byte[] innerArchiveBytes) {
                Object innerDecoded = decodeBoundedPlist(innerArchiveBytes);
                try {
                    if (!(innerDecoded instanceof Map<?, ?> archiveMap)) {
                        throw new IllegalArgumentException("Archived IconPositions must be a dictionary");
                    }
                    return decodeKeyedArchiveIconPositions(archiveMap);
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(innerDecoded);
                }
            }
            if (!(decoded instanceof Map<?, ?> dict)) {
                throw new IllegalArgumentException("IconPositions must be a dictionary or keyed archive data");
            }
            if ("NSKeyedArchiver".equals(dict.get("$archiver"))) {
                return decodeKeyedArchiveIconPositions(dict);
            }
            if (dict.containsKey("nodes")) {
                return decodeModernIconPositions(dict);
            }
            return decodeLegacyFlatIconPositions(dict);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static ParsedIconPositions decodeModernIconPositions(Map<?, ?> dict) {
        Object rawNodes = dict.get("nodes");
        if (!(rawNodes instanceof List<?> nodeList) || nodeList.size() > MAX_ICON_NODES) {
            throw new IllegalArgumentException("Invalid modern IconPositions nodes");
        }
        long lastReason = readNonNegativeSafeLong(dict.get("lastReason"), 0L);
        boolean verticalOnly = readBoolean(dict.get("verticalOnly"), true);
        List<InternalIconNode> parsed = new ArrayList<>(nodeList.size());
        Set<String> seen = new HashSet<>(nodeList.size() * 2);
        for (Object item : nodeList) {
            if (!(item instanceof Map<?, ?> nodeMap)) {
                throw new IllegalArgumentException("Invalid IconPositions node entry");
            }
            if (!(nodeMap.get("Bundle") instanceof String bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid IconPositions node Bundle");
            }
            if (!seen.add(bundleId)) {
                throw new IllegalArgumentException("Duplicate IconPositions node Bundle");
            }
            int[] qr = readHexPair(nodeMap.get("Hex"));
            long reason = readNonNegativeSafeLong(nodeMap.get("Reason"), 0L);
            long directReason = readNonNegativeSafeLong(nodeMap.get("DirectReason"), 0L);
            parsed.add(new InternalIconNode(bundleId, qr[0], qr[1], reason, directReason));
        }
        return new ParsedIconPositions(verticalOnly, lastReason, parsed);
    }

    private static ParsedIconPositions decodeLegacyFlatIconPositions(Map<?, ?> dict) {
        if (dict.size() > MAX_ICON_NODES) {
            throw new IllegalArgumentException("Legacy flat IconPositions exceeds bound");
        }
        List<InternalIconNode> parsed = new ArrayList<>(dict.size());
        Set<String> seen = new HashSet<>(dict.size() * 2);
        for (Map.Entry<?, ?> entry : dict.entrySet()) {
            if (!(entry.getKey() instanceof String bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid legacy flat IconPositions bundleId");
            }
            if (!seen.add(bundleId)) {
                throw new IllegalArgumentException("Duplicate legacy flat IconPositions bundleId");
            }
            int[] qr = readHexPair(entry.getValue());
            parsed.add(new InternalIconNode(bundleId, qr[0], qr[1], 0L, 0L));
        }
        parsed.sort(Comparator.comparingInt(InternalIconNode::r)
                .thenComparingInt(InternalIconNode::q)
                .thenComparing(InternalIconNode::bundleId));
        return new ParsedIconPositions(false, 0L, parsed);
    }

    private static ParsedIconPositions decodeKeyedArchiveIconPositions(Map<?, ?> root) {
        if (!"NSKeyedArchiver".equals(root.get("$archiver"))) {
            throw new IllegalArgumentException("Invalid IconPositions archiver");
        }
        Long version = readOptionalInteger(root.get("$version"));
        if (version == null || version != 100_000L) {
            throw new IllegalArgumentException("Invalid IconPositions archive version");
        }
        if (!(root.get("$objects") instanceof List<?> objects)
                || objects.size() < 2
                || !"$null".equals(objects.get(0))) {
            throw new IllegalArgumentException("Invalid IconPositions archive objects");
        }
        if (!(root.get("$top") instanceof Map<?, ?> top)
                || !(top.get("root") instanceof AppleBinaryPropertyList.Uid rootUid)) {
            throw new IllegalArgumentException("Invalid IconPositions archive root");
        }
        Object graphObj = resolveArchiveUid(rootUid, objects);
        if (!(graphObj instanceof Map<?, ?> graphDict) || !hasArchiveClass(graphDict, objects, "CSLHexAppGraph")) {
            throw new IllegalArgumentException("Invalid CSLHexAppGraph archive root");
        }
        long lastReason = readNonNegativeSafeLong(resolveArchiveObject(graphDict.get("lastReason"), objects), 0L);
        boolean verticalOnly = readBoolean(resolveArchiveObject(graphDict.get("verticalOnly"), objects), false);

        Object nodesContainer = resolveArchiveObject(
                graphDict.containsKey("Nodes") ? graphDict.get("Nodes") : graphDict.get("nodes"), objects);
        List<?> rawNodes;
        if (nodesContainer instanceof List<?> list) {
            rawNodes = list;
        } else if (nodesContainer instanceof Map<?, ?> setDict && setDict.get("NS.objects") instanceof List<?> nsList) {
            rawNodes = nsList;
        } else {
            throw new IllegalArgumentException("Invalid CSLHexAppGraph Nodes collection");
        }
        if (rawNodes.size() > MAX_ICON_NODES) {
            throw new IllegalArgumentException("Archived IconPositions exceeds node bound");
        }
        List<InternalIconNode> parsed = new ArrayList<>(rawNodes.size());
        Set<String> seen = new HashSet<>(rawNodes.size() * 2);
        for (Object itemRef : rawNodes) {
            Object nodeObj = resolveArchiveObject(itemRef, objects);
            if (!(nodeObj instanceof Map<?, ?> nodeDict) || !hasArchiveClass(nodeDict, objects, "CSLHexAppNode")) {
                throw new IllegalArgumentException("Invalid CSLHexAppNode entry");
            }
            Object rawBundle = resolveArchiveObject(
                    nodeDict.containsKey("Bundle") ? nodeDict.get("Bundle") : nodeDict.get("bundleIdentifier"),
                    objects);
            if (!(rawBundle instanceof String bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid CSLHexAppNode Bundle");
            }
            if (!seen.add(bundleId)) {
                throw new IllegalArgumentException("Duplicate CSLHexAppNode Bundle");
            }
            Object rawHex = resolveArchiveObject(
                    nodeDict.containsKey("Hex") ? nodeDict.get("Hex") : nodeDict.get("hex"), objects);
            int[] qr = readArchivedHex(rawHex, objects);
            long reason = readNonNegativeSafeLong(
                    resolveArchiveObject(nodeDict.containsKey("Reason") ? nodeDict.get("Reason") : nodeDict.get("reason"), objects),
                    0L);
            long directReason = readNonNegativeSafeLong(
                    resolveArchiveObject(
                            nodeDict.containsKey("DirectReason") ? nodeDict.get("DirectReason") : nodeDict.get("directReason"),
                            objects),
                    0L);
            parsed.add(new InternalIconNode(bundleId, qr[0], qr[1], reason, directReason));
        }
        parsed.sort(Comparator.comparingInt(InternalIconNode::r)
                .thenComparingInt(InternalIconNode::q)
                .thenComparing(InternalIconNode::bundleId));
        return new ParsedIconPositions(verticalOnly, lastReason, parsed);
    }

    static List<String> decodeFavoriteApplications(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof List<?> list)) {
                throw new IllegalArgumentException("FavoriteApplications must be an array");
            }
            List<String> result = new ArrayList<>(Math.min(list.size(), MAX_FAVORITES_LIMIT));
            Set<String> seen = new HashSet<>();
            for (Object item : list) {
                if (!(item instanceof String bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
                    throw new IllegalArgumentException("Invalid FavoriteApplications bundleId");
                }
                if (seen.add(bundleId)) {
                    if (result.size() >= MAX_FAVORITES_LIMIT) {
                        break;
                    }
                    result.add(bundleId);
                }
            }
            return List.copyOf(result);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static int decodeMaximumFavoriteApplications(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            Long value = readOptionalInteger(decoded);
            if (value == null) {
                throw new IllegalArgumentException("MaximumFavoriteApplications must be an integer");
            }
            if (value < MIN_MAX_FAVORITES) {
                return MIN_MAX_FAVORITES;
            }
            if (value > MAX_FAVORITES_LIMIT) {
                return MAX_FAVORITES_LIMIT;
            }
            return value.intValue();
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static LiveActivitiesState decodeLiveActivities(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> outer)) {
                throw new IllegalArgumentException("LiveActivitiesAppSettings must be a dictionary");
            }
            boolean globalAllow = true;
            boolean globalAutoLaunch = true;
            Object globalObj = outer.get(GLOBAL_ALL_APPS);
            if (globalObj != null) {
                if (!(globalObj instanceof Map<?, ?> globalMap)) {
                    throw new IllegalArgumentException("Invalid LiveActivitiesAppSettings global entry");
                }
                globalAllow = readBoolean(globalMap.get("GlobalAllowLiveActivities"), true);
                globalAutoLaunch = readBoolean(globalMap.get("GlobalAutoLaunchLiveActivities"), true);
            }
            List<LiveActivitiesAppEntry> apps = new ArrayList<>();
            for (Map.Entry<?, ?> entry : outer.entrySet()) {
                if (!(entry.getKey() instanceof String bundleId)) {
                    throw new IllegalArgumentException("Non-string LiveActivitiesAppSettings key");
                }
                if (GLOBAL_ALL_APPS.equals(bundleId)) {
                    continue;
                }
                if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                    continue;
                }
                if (!(entry.getValue() instanceof Map<?, ?> appMap)) {
                    throw new IllegalArgumentException("Invalid LiveActivitiesAppSettings app entry");
                }
                boolean allow = readBoolean(appMap.get("AllowLiveActivitiesForApp"), true);
                int behavior = 1;
                Object rawBehavior = appMap.get("LiveActivitiesAutoLaunchBehaviorForApp");
                if (rawBehavior != null) {
                    Long num = readOptionalInteger(rawBehavior);
                    if (num == null || num < 0L || num > 2L) {
                        throw new IllegalArgumentException("Invalid LiveActivitiesAutoLaunchBehaviorForApp");
                    }
                    behavior = num.intValue();
                }
                if (apps.size() >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("LiveActivitiesAppSettings exceeds entry bound");
                }
                apps.add(new LiveActivitiesAppEntry(bundleId, allow, behavior));
            }
            apps.sort(Comparator.comparing(LiveActivitiesAppEntry::bundleId));
            return new LiveActivitiesState(true, globalAllow, globalAutoLaunch, apps);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static BacklightPrivacyState decodeBacklightPrivacy(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> outer)) {
                throw new IllegalArgumentException("AppBacklightPrivacySettings must be a dictionary");
            }
            boolean globalApp = false;
            boolean globalNotif = false;
            boolean globalLive = false;
            Object globalObj = outer.get(GLOBAL_ALL_APPS);
            if (globalObj != null) {
                if (!(globalObj instanceof Map<?, ?> globalMap)) {
                    throw new IllegalArgumentException("Invalid AppBacklightPrivacySettings global entry");
                }
                globalApp = readBoolean(globalMap.get("AppPrivateDuringAOTForApp"), false);
                globalNotif = readBoolean(globalMap.get("AppPrivateDuringAOTForNotification"), false);
                globalLive = readBoolean(globalMap.get("AppPrivateDuringAOTForLiveActivities"), false);
            }
            List<BacklightPrivacyAppEntry> apps = new ArrayList<>();
            for (Map.Entry<?, ?> entry : outer.entrySet()) {
                if (!(entry.getKey() instanceof String bundleId)) {
                    throw new IllegalArgumentException("Non-string AppBacklightPrivacySettings key");
                }
                if (GLOBAL_ALL_APPS.equals(bundleId)) {
                    continue;
                }
                if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                    continue;
                }
                if (!(entry.getValue() instanceof Map<?, ?> appMap)) {
                    throw new IllegalArgumentException("Invalid AppBacklightPrivacySettings app entry");
                }
                boolean forApp = readBoolean(appMap.get("AppPrivateDuringAOTForApp"), false);
                boolean forNotif = readBoolean(appMap.get("AppPrivateDuringAOTForNotification"), false);
                boolean forLive = readBoolean(appMap.get("AppPrivateDuringAOTForLiveActivities"), false);
                if (apps.size() >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("AppBacklightPrivacySettings exceeds entry bound");
                }
                apps.add(new BacklightPrivacyAppEntry(bundleId, forApp, forNotif, forLive));
            }
            apps.sort(Comparator.comparing(BacklightPrivacyAppEntry::bundleId));
            return new BacklightPrivacyState(true, globalApp, globalNotif, globalLive, apps);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static ReturnToAppState decodeReturnToApp(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> outer)) {
                throw new IllegalArgumentException("ReturnToAppSettings must be a dictionary");
            }
            List<ReturnToAppEntry> apps = new ArrayList<>();
            for (Map.Entry<?, ?> entry : outer.entrySet()) {
                if (!(entry.getKey() instanceof String bundleId)) {
                    throw new IllegalArgumentException("Non-string ReturnToAppSettings key");
                }
                if (GLOBAL_ALL_APPS.equals(bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
                    continue;
                }
                if (!(entry.getValue() instanceof Map<?, ?> appMap)) {
                    throw new IllegalArgumentException("Invalid ReturnToAppSettings app entry");
                }
                Integer timeout = decodeReturnToAppTimeout(appMap.get("ReturnToAppTimeout"));
                boolean sessionCapable = readBoolean(appMap.get("SessionCapable"), false);
                boolean alwaysInSession = readBoolean(appMap.get("AlwaysReturnToAppInSession"), false);
                if (apps.size() >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("ReturnToAppSettings exceeds entry bound");
                }
                apps.add(new ReturnToAppEntry(bundleId, timeout, sessionCapable, alwaysInSession));
            }
            apps.sort(Comparator.comparing(ReturnToAppEntry::bundleId));
            return new ReturnToAppState(true, apps);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static Integer decodeReturnToAppTimeout(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Number num)) {
            throw new IllegalArgumentException("ReturnToAppTimeout must be numeric");
        }
        double d = num.doubleValue();
        if (!Double.isFinite(d) || d < -1.0 || d > (double) MAX_RETURN_TO_APP_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("ReturnToAppTimeout out of range");
        }
        if (Math.abs(d - (-1.0)) < 1e-6) {
            return -1;
        }
        if (d < 0.0) {
            throw new IllegalArgumentException("ReturnToAppTimeout negative fractional value rejected");
        }
        long rounded = Math.round(d);
        if (rounded < 0L || rounded > MAX_RETURN_TO_APP_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("ReturnToAppTimeout rounded out of range");
        }
        return (int) rounded;
    }

    static ParsedDepthAutoLaunch decodeAutoLaunchDepthSettings(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> dict)) {
                throw new IllegalArgumentException("AutoLaunchDepthSettings must be a dictionary");
            }
            Object rawVersion = dict.get("version");
            if (!(rawVersion instanceof Number num)
                    || !Double.isFinite(num.doubleValue())
                    || Math.abs(num.doubleValue() - 1.0) >= 1e-6) {
                throw new IllegalArgumentException("Unsupported AutoLaunchDepthSettings version");
            }
            long behavior = readNonNegativeSafeLong(dict.get("behavior"), 0L);
            long threshold = readNonNegativeSafeLong(dict.get("threshold"), 0L);
            if (behavior > 2L || threshold > 1L) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings behavior or threshold");
            }
            long changeSource = readNonNegativeSafeLong(dict.get("changeSource"), 0L);
            String bundleId = null;
            Object rawBundle = dict.get("bundleID");
            if (rawBundle != null) {
                if (!(rawBundle instanceof String s) || !AppSyncConduitCodec.validBundleId(s)) {
                    throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings bundleID");
                }
                bundleId = s;
            }
            if (behavior == 1L && bundleId == null) {
                throw new IllegalArgumentException("AutoLaunchDepthSettings behavior=1 requires bundleID");
            }
            return new ParsedDepthAutoLaunch((int) behavior, bundleId, (int) threshold, changeSource);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static String decodeLegacyAutoLaunchDepthApp(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof String s) || !AppSyncConduitCodec.validBundleId(s)) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthApp value");
            }
            return s;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static boolean decodeLegacyAutoLaunchDepthEnabled(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Boolean b)) {
                throw new IllegalArgumentException("Invalid AutoLaunchDepthEnabled value");
            }
            return b;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static StingQuickSwitchState decodeStingQuickSwitch(byte[] raw) {
        Object decoded = decodeBoundedPlist(raw);
        try {
            if (!(decoded instanceof Map<?, ?> dict)) {
                throw new IllegalArgumentException("StingQuickSwitchSettings must be a dictionary");
            }
            boolean enabled = readBoolean(dict.get("isEnabled"), true);
            TreeMap<String, Boolean> actions = new TreeMap<>();
            Object rawActions = dict.get("actionAvailability");
            if (rawActions != null) {
                if (!(rawActions instanceof Map<?, ?> actionMap)) {
                    throw new IllegalArgumentException("Invalid StingQuickSwitchSettings actionAvailability");
                }
                if (actionMap.size() > MAX_STING_ACTIONS) {
                    throw new IllegalArgumentException("StingQuickSwitchSettings actionAvailability exceeds bound");
                }
                for (Map.Entry<?, ?> entry : actionMap.entrySet()) {
                    if (!(entry.getKey() instanceof String key) || !validStingActionKey(key)
                            || !(entry.getValue() instanceof Boolean flag)) {
                        throw new IllegalArgumentException("Invalid StingQuickSwitchSettings action entry");
                    }
                    actions.put(key, flag);
                }
            }
            return new StingQuickSwitchState(true, enabled, actions);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    // --- Binary plist merge-encoders ---

    static byte[] encodeAutoSettingsData(
            byte[] rawObserved,
            Long activeDsid,
            Boolean autoDownloadsEnabled,
            Boolean autoUpdatesEnabled) {
        if (activeDsid == null) {
            throw new IllegalArgumentException("AutoSettingsData write requires observed ActiveDSID");
        }
        if (autoDownloadsEnabled == null && autoUpdatesEnabled == null) {
            throw new IllegalArgumentException("AutoSettingsData write requires at least one flag");
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m
                    ? deepCopyDict(m, 0)
                    : new LinkedHashMap<>();
            root.put("ActiveDSID", activeDsid);
            String dsidKey = Long.toString(activeDsid);
            if (!root.containsKey(dsidKey) && activeDsid < 0L
                    && root.containsKey(Long.toUnsignedString(activeDsid))) {
                dsidKey = Long.toUnsignedString(activeDsid);
            }
            Object existingAcct = root.get(dsidKey);
            LinkedHashMap<String, Object> acct = existingAcct instanceof Map<?, ?> m
                    ? deepCopyDict(m, 0)
                    : new LinkedHashMap<>();
            if (autoDownloadsEnabled != null) {
                acct.put("AutoDownloadsEnabled", autoDownloadsEnabled);
            } else if (!acct.containsKey("AutoDownloadsEnabled")) {
                acct.put("AutoDownloadsEnabled", Boolean.FALSE);
            }
            if (autoUpdatesEnabled != null) {
                acct.put("AutoUpdatesEnabled", autoUpdatesEnabled);
            } else if (!acct.containsKey("AutoUpdatesEnabled")) {
                acct.put("AutoUpdatesEnabled", Boolean.TRUE);
            }
            root.put(dsidKey, acct);
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeIconPositionsReorder(
            byte[] rawObserved,
            ParsedIconPositions observed,
            UpdateDelta delta) {
        if (observed == null || observed.nodes().isEmpty()) {
            throw new IllegalArgumentException("IconPositions reorder requires observed non-empty nodes");
        }
        if (delta == null || delta.kind() != DeltaKind.ICON_POSITIONS) {
            throw new IllegalArgumentException("Expected ICON_POSITIONS update delta");
        }
        List<InternalIconNode> existingNodes = observed.nodes();
        Map<String, Integer> oldIndexByBundle = new HashMap<>(existingNodes.size() * 2);
        for (int i = 0; i < existingNodes.size(); i++) {
            oldIndexByBundle.put(existingNodes.get(i).bundleId(), i);
        }

        List<String> newOrder;
        if (delta.moveBundleId() != null) {
            Integer fromIdx = oldIndexByBundle.get(delta.moveBundleId());
            Integer toIdx = delta.toIndex();
            if (fromIdx == null || toIdx == null || toIdx < 0 || toIdx >= existingNodes.size()) {
                throw new IllegalArgumentException("Invalid IconPositions single-move target");
            }
            newOrder = new ArrayList<>(existingNodes.size());
            for (InternalIconNode node : existingNodes) {
                newOrder.add(node.bundleId());
            }
            String moved = newOrder.remove(fromIdx.intValue());
            newOrder.add(toIdx, moved);
        } else {
            List<String> requested = delta.orderedBundleIds();
            if (requested == null || requested.size() != existingNodes.size()) {
                throw new IllegalArgumentException("IconPositions reorder must be a strict permutation");
            }
            Set<String> seen = new HashSet<>(requested.size() * 2);
            for (String id : requested) {
                if (!oldIndexByBundle.containsKey(id) || !seen.add(id)) {
                    throw new IllegalArgumentException("IconPositions reorder contains unknown or duplicate bundleId");
                }
            }
            newOrder = requested;
        }

        List<Map<String, Object>> encodedNodes = new ArrayList<>(existingNodes.size());
        for (int i = 0; i < existingNodes.size(); i++) {
            String bundleId = newOrder.get(i);
            int oldIdx = oldIndexByBundle.get(bundleId);
            InternalIconNode slotNode = existingNodes.get(i);
            InternalIconNode originalNode = existingNodes.get(oldIdx);
            boolean moved = oldIdx != i;
            long reason = moved ? MANUAL_USER_MOVE_REASON : originalNode.reason();
            long directReason = moved ? MANUAL_USER_MOVE_REASON : originalNode.directReason();
            LinkedHashMap<String, Object> nodeDict = new LinkedHashMap<>();
            nodeDict.put("Bundle", bundleId);
            nodeDict.put("Hex", List.of((long) slotNode.q(), (long) slotNode.r()));
            nodeDict.put("DirectReason", directReason);
            nodeDict.put("Reason", reason);
            encodedNodes.add(nodeDict);
        }

        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            if (decoded instanceof Map<?, ?> m && m.containsKey("nodes") && !"NSKeyedArchiver".equals(m.get("$archiver"))) {
                root = deepCopyDict(m, 0);
            } else {
                root = new LinkedHashMap<>();
            }
            root.put("lastReason", MANUAL_USER_MOVE_REASON);
            root.put("verticalOnly", Boolean.TRUE);
            root.put("nodes", encodedNodes);
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeFavoriteApplications(List<String> bundleIds, int maxFavorites) {
        if (bundleIds == null) {
            throw new IllegalArgumentException("Missing favorite applications list");
        }
        int effectiveMax = Math.max(MIN_MAX_FAVORITES, Math.min(MAX_FAVORITES_LIMIT, maxFavorites));
        if (bundleIds.size() > effectiveMax) {
            throw new IllegalArgumentException("Favorite applications exceed maximumFavorites limit");
        }
        Set<String> seen = new HashSet<>(bundleIds.size() * 2);
        List<String> clean = new ArrayList<>(bundleIds.size());
        for (String id : bundleIds) {
            if (!AppSyncConduitCodec.validBundleId(id) || !seen.add(id)) {
                throw new IllegalArgumentException("Invalid or duplicate favorite bundleId");
            }
            clean.add(id);
        }
        return AppleBinaryPropertyList.encodeBounded(clean, MAX_NPS_VALUE_BYTES);
    }

    static byte[] encodeLiveActivitiesGlobal(byte[] rawObserved, boolean allow, boolean autoLaunch) {
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            LinkedHashMap<String, Object> globalDict = root.get(GLOBAL_ALL_APPS) instanceof Map<?, ?> gm
                    ? deepCopyDict(gm, 0)
                    : new LinkedHashMap<>();
            globalDict.put("GlobalAllowLiveActivities", allow);
            globalDict.put("GlobalAutoLaunchLiveActivities", autoLaunch);
            root.put(GLOBAL_ALL_APPS, globalDict);
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeLiveActivitiesApp(
            byte[] rawObserved,
            String bundleId,
            boolean resetToDefault,
            Boolean allow,
            Integer autoLaunchBehavior) {
        if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
            throw new IllegalArgumentException("Invalid Live Activities app bundleId");
        }
        if (autoLaunchBehavior != null && (autoLaunchBehavior < 0 || autoLaunchBehavior > 2)) {
            throw new IllegalArgumentException("Invalid Live Activities autoLaunchBehavior");
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            if (resetToDefault) {
                root.remove(bundleId);
            } else {
                if (allow == null && autoLaunchBehavior == null) {
                    throw new IllegalArgumentException("Live Activities app update requires a value");
                }
                if (!root.containsKey(bundleId) && countNonGlobalApps(root) >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("Live Activities app count exceeds bound");
                }
                LinkedHashMap<String, Object> appDict = root.get(bundleId) instanceof Map<?, ?> am
                        ? deepCopyDict(am, 0)
                        : new LinkedHashMap<>();
                if (allow != null) {
                    appDict.put("AllowLiveActivitiesForApp", allow);
                }
                if (autoLaunchBehavior != null) {
                    appDict.put("LiveActivitiesAutoLaunchBehaviorForApp", Long.valueOf(autoLaunchBehavior));
                }
                root.put(bundleId, appDict);
            }
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeBacklightPrivacyGlobal(
            byte[] rawObserved,
            boolean privateForApp,
            boolean privateForNotification,
            boolean privateForLiveActivities) {
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            LinkedHashMap<String, Object> globalDict = root.get(GLOBAL_ALL_APPS) instanceof Map<?, ?> gm
                    ? deepCopyDict(gm, 0)
                    : new LinkedHashMap<>();
            globalDict.put("AppPrivateDuringAOTForApp", privateForApp);
            globalDict.put("AppPrivateDuringAOTForNotification", privateForNotification);
            globalDict.put("AppPrivateDuringAOTForLiveActivities", privateForLiveActivities);
            root.put(GLOBAL_ALL_APPS, globalDict);
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeBacklightPrivacyApp(
            byte[] rawObserved,
            String bundleId,
            boolean resetToDefault,
            Boolean privateForApp,
            Boolean privateForNotification,
            Boolean privateForLiveActivities) {
        if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
            throw new IllegalArgumentException("Invalid Backlight Privacy app bundleId");
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            if (resetToDefault) {
                root.remove(bundleId);
            } else {
                if (privateForApp == null && privateForNotification == null && privateForLiveActivities == null) {
                    throw new IllegalArgumentException("Backlight Privacy app update requires at least one flag");
                }
                if (!root.containsKey(bundleId) && countNonGlobalApps(root) >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("Backlight Privacy app count exceeds bound");
                }
                LinkedHashMap<String, Object> appDict = root.get(bundleId) instanceof Map<?, ?> am
                        ? deepCopyDict(am, 0)
                        : new LinkedHashMap<>();
                if (privateForApp != null) {
                    appDict.put("AppPrivateDuringAOTForApp", privateForApp);
                }
                if (privateForNotification != null) {
                    appDict.put("AppPrivateDuringAOTForNotification", privateForNotification);
                }
                if (privateForLiveActivities != null) {
                    appDict.put("AppPrivateDuringAOTForLiveActivities", privateForLiveActivities);
                }
                root.put(bundleId, appDict);
            }
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeReturnToApp(
            byte[] rawObserved,
            ReturnToAppState observed,
            String bundleId,
            boolean resetToDefault,
            boolean hasCustomTimeout,
            Integer customTimeoutSeconds,
            Boolean alwaysReturnInSession) {
        if (!AppSyncConduitCodec.validBundleId(bundleId) || GLOBAL_ALL_APPS.equals(bundleId)) {
            throw new IllegalArgumentException("Invalid ReturnToApp bundleId");
        }
        boolean sessionCapable = observed != null && observed.isSessionCapable(bundleId);
        if (!resetToDefault && Boolean.TRUE.equals(alwaysReturnInSession) && !sessionCapable) {
            throw new IllegalArgumentException("alwaysReturnInSession requires Watch-observed SessionCapable");
        }
        if (!resetToDefault && hasCustomTimeout && customTimeoutSeconds != null) {
            int val = customTimeoutSeconds;
            if (val != -1 && val != 120 && val != 3600) {
                throw new IllegalArgumentException("Unsupported ReturnToApp write timeout");
            }
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            LinkedHashMap<String, Object> appDict = root.get(bundleId) instanceof Map<?, ?> am
                    ? deepCopyDict(am, 0)
                    : new LinkedHashMap<>();
            if (resetToDefault) {
                appDict.remove("ReturnToAppTimeout");
                appDict.remove("AlwaysReturnToAppInSession");
            } else {
                if (!root.containsKey(bundleId) && countNonGlobalApps(root) >= MAX_PER_APP_ENTRIES) {
                    throw new IllegalArgumentException("ReturnToApp app count exceeds bound");
                }
                if (hasCustomTimeout) {
                    if (customTimeoutSeconds == null) {
                        appDict.remove("ReturnToAppTimeout");
                    } else {
                        appDict.put("ReturnToAppTimeout", Double.valueOf(customTimeoutSeconds));
                    }
                }
                if (alwaysReturnInSession != null) {
                    if (alwaysReturnInSession) {
                        appDict.put("AlwaysReturnToAppInSession", Boolean.TRUE);
                    } else {
                        appDict.remove("AlwaysReturnToAppInSession");
                    }
                }
            }
            if (appDict.isEmpty()) {
                root.remove(bundleId);
            } else {
                root.put(bundleId, appDict);
            }
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeAutoLaunchDepth(
            byte[] rawObserved,
            ParsedDepthAutoLaunch observed,
            int behavior,
            String bundleId,
            int threshold) {
        if (behavior < 0 || behavior > 2 || threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings values");
        }
        if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid AutoLaunchDepthSettings bundleId");
        }
        if (behavior == 1 && bundleId == null) {
            throw new IllegalArgumentException("AutoLaunchDepthSettings behavior=1 requires bundleId");
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            root.put("version", Double.valueOf(1.0));
            root.put("behavior", Long.valueOf(behavior));
            root.put("threshold", Long.valueOf(threshold));
            long changeSource = observed != null ? observed.changeSource()
                    : readNonNegativeSafeLong(root.get("changeSource"), 0L);
            root.put("changeSource", Long.valueOf(changeSource));
            if (bundleId != null) {
                root.put("bundleID", bundleId);
            } else {
                root.remove("bundleID");
            }
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    static byte[] encodeStingQuickSwitch(
            byte[] rawObserved,
            Boolean enabled,
            Map<String, Boolean> actionAvailability) {
        if (enabled == null && (actionAvailability == null || actionAvailability.isEmpty())) {
            throw new IllegalArgumentException("StingQuickSwitchSettings write requires a change");
        }
        Object decoded = rawObserved != null ? decodeBoundedPlist(rawObserved) : null;
        LinkedHashMap<String, Object> root = null;
        try {
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
            if (enabled != null) {
                root.put("isEnabled", enabled);
            } else if (!root.containsKey("isEnabled")) {
                root.put("isEnabled", Boolean.TRUE);
            }
            LinkedHashMap<String, Object> mergedActions = root.get("actionAvailability") instanceof Map<?, ?> am
                    ? deepCopyDict(am, 0)
                    : new LinkedHashMap<>();
            if (actionAvailability != null) {
                for (Map.Entry<String, Boolean> entry : actionAvailability.entrySet()) {
                    if (!validStingActionKey(entry.getKey()) || entry.getValue() == null) {
                        throw new IllegalArgumentException("Invalid Sting actionAvailability entry");
                    }
                    mergedActions.put(entry.getKey(), entry.getValue());
                }
            }
            if (mergedActions.size() > MAX_STING_ACTIONS) {
                throw new IllegalArgumentException("Merged Sting actionAvailability exceeds bound");
            }
            root.put("actionAvailability", mergedActions);
            return AppleBinaryPropertyList.encodeBounded(root, MAX_NPS_VALUE_BYTES);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    // --- JSON IPC snapshot encode/decode ---

    static String encodeJson(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Watch app preferences snapshot");
        }
        int totalReturn = snapshot.returnToApp().apps().size();
        int totalPrivacy = snapshot.backlightPrivacy().apps().size();
        int totalLive = snapshot.liveActivities().apps().size();

        String full = renderJson(snapshot, totalReturn, totalPrivacy, totalLive, snapshot.truncated());
        if (utf8Fits(full)) {
            return full;
        }

        // Deterministic <= 256 KiB budget shedding:
        // Always keep appStore, favorites, depthAutoLaunch, stingQuickSwitch, and full iconPositions.nodes intact;
        // allocate remaining UTF-8 bytes proportionally (round-robin) across sorted per-app arrays.
        String skeleton = renderJson(snapshot, 0, 0, 0, true);
        int baseBytes = utf8Length(skeleton);
        if (baseBytes > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Watch app preferences base snapshot exceeds 256 KiB bound");
        }
        int remaining = MAX_JSON_BYTES - baseBytes;

        int[] returnCosts = new int[totalReturn];
        for (int i = 0; i < totalReturn; i++) {
            StringBuilder sb = new StringBuilder(128);
            appendReturnToAppEntry(sb, snapshot.returnToApp().apps().get(i));
            returnCosts[i] = utf8Length(sb.toString()) + (i > 0 ? 1 : 0);
        }
        int[] privacyCosts = new int[totalPrivacy];
        for (int i = 0; i < totalPrivacy; i++) {
            StringBuilder sb = new StringBuilder(128);
            appendBacklightPrivacyEntry(sb, snapshot.backlightPrivacy().apps().get(i));
            privacyCosts[i] = utf8Length(sb.toString()) + (i > 0 ? 1 : 0);
        }
        int[] liveCosts = new int[totalLive];
        for (int i = 0; i < totalLive; i++) {
            StringBuilder sb = new StringBuilder(128);
            appendLiveActivitiesEntry(sb, snapshot.liveActivities().apps().get(i));
            liveCosts[i] = utf8Length(sb.toString()) + (i > 0 ? 1 : 0);
        }

        int keepReturn = 0;
        int keepPrivacy = 0;
        int keepLive = 0;
        int used = 0;
        boolean progress = true;
        while (progress) {
            progress = false;
            if (keepReturn < totalReturn && used + returnCosts[keepReturn] <= remaining) {
                used += returnCosts[keepReturn++];
                progress = true;
            }
            if (keepPrivacy < totalPrivacy && used + privacyCosts[keepPrivacy] <= remaining) {
                used += privacyCosts[keepPrivacy++];
                progress = true;
            }
            if (keepLive < totalLive && used + liveCosts[keepLive] <= remaining) {
                used += liveCosts[keepLive++];
                progress = true;
            }
        }

        String trimmed = renderJson(snapshot, keepReturn, keepPrivacy, keepLive, true);
        if (!utf8Fits(trimmed)) {
            throw new IllegalArgumentException("Watch app preferences trimmed JSON exceeds 256 KiB bound");
        }
        return trimmed;
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        byte[] bytes = encodeJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_JSON_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            throw new IllegalArgumentException("Watch app preferences JSON exceeds 256 KiB bound");
        }
        return bytes;
    }

    static Snapshot decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing Watch app preferences JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static Snapshot decodeUtf8(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid Watch app preferences JSON length");
        }
        Object decoded = BoundedJson.decode(raw, MAX_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("Watch app preferences root must be an object");
        }
        requireAllowedKeys(root, ROOT_KEYS);
        int version = requireInt(root, "version");
        UUID pair = requireCanonicalUuid(root, "pair");
        UUID epoch = requireCanonicalUuid(root, "epoch");
        long revision = requireLong(root, "revision");
        long observedAt = requireLong(root, "observedAt");
        boolean canEdit = requireBoolean(root, "canEdit");
        boolean truncated = Boolean.TRUE.equals(optionalBoolean(root, "truncated"));

        AppStoreState appStore = parseAppStoreState(root.get("appStore"));
        IconPositionsState iconPositions = parseIconPositionsState(root.get("iconPositions"));
        FavoritesState favorites = parseFavoritesState(root.get("favorites"));
        LiveActivitiesState liveActivities = parseLiveActivitiesState(root.get("liveActivities"));
        BacklightPrivacyState backlightPrivacy = parseBacklightPrivacyState(root.get("backlightPrivacy"));
        ReturnToAppState returnToApp = parseReturnToAppState(root.get("returnToApp"));
        DepthAutoLaunchState depthAutoLaunch = parseDepthAutoLaunchState(root.get("depthAutoLaunch"));
        StingQuickSwitchState stingQuickSwitch = parseStingQuickSwitchState(root.get("stingQuickSwitch"));

        return new Snapshot(
                version, pair, epoch, revision, observedAt, canEdit, truncated,
                appStore, iconPositions, favorites, liveActivities,
                backlightPrivacy, returnToApp, depthAutoLaunch, stingQuickSwitch);
    }

    private static String renderJson(
            Snapshot snapshot,
            int returnLimit,
            int privacyLimit,
            int liveLimit,
            boolean truncated) {
        StringBuilder out = new StringBuilder(1024);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"pair\":");
        appendJsonString(out, snapshot.pair().toString());
        out.append(",\"epoch\":");
        appendJsonString(out, snapshot.epoch().toString());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"observedAt\":").append(snapshot.observedAt());
        out.append(",\"canEdit\":").append(snapshot.canEdit());
        if (truncated) {
            out.append(",\"truncated\":true");
        }

        AppStoreState appStore = snapshot.appStore();
        out.append(",\"appStore\":{\"observed\":").append(appStore.observed())
                .append(",\"activeDsidPresent\":").append(appStore.activeDsidPresent())
                .append(",\"autoDownloadsEnabled\":").append(appStore.autoDownloadsEnabled())
                .append(",\"autoUpdatesEnabled\":").append(appStore.autoUpdatesEnabled())
                .append('}');

        IconPositionsState icons = snapshot.iconPositions();
        out.append(",\"iconPositions\":{\"observed\":").append(icons.observed())
                .append(",\"verticalOnly\":").append(icons.verticalOnly())
                .append(",\"lastReason\":").append(icons.lastReason())
                .append(",\"nodes\":[");
        List<IconNode> nodes = icons.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) out.append(',');
            IconNode node = nodes.get(i);
            out.append("{\"bundleId\":");
            appendJsonString(out, node.bundleId());
            out.append(",\"q\":").append(node.q())
                    .append(",\"r\":").append(node.r())
                    .append('}');
        }
        out.append("]}");

        FavoritesState favs = snapshot.favorites();
        out.append(",\"favorites\":{\"observed\":").append(favs.observed())
                .append(",\"maxFavorites\":").append(favs.maxFavorites())
                .append(",\"bundleIds\":[");
        List<String> favIds = favs.bundleIds();
        for (int i = 0; i < favIds.size(); i++) {
            if (i > 0) out.append(',');
            appendJsonString(out, favIds.get(i));
        }
        out.append("]}");

        LiveActivitiesState live = snapshot.liveActivities();
        out.append(",\"liveActivities\":{\"observed\":").append(live.observed())
                .append(",\"globalAllow\":").append(live.globalAllow())
                .append(",\"globalAutoLaunch\":").append(live.globalAutoLaunch())
                .append(",\"apps\":[");
        List<LiveActivitiesAppEntry> liveApps = live.apps();
        for (int i = 0; i < liveLimit; i++) {
            if (i > 0) out.append(',');
            appendLiveActivitiesEntry(out, liveApps.get(i));
        }
        out.append("]}");

        BacklightPrivacyState privacy = snapshot.backlightPrivacy();
        out.append(",\"backlightPrivacy\":{\"observed\":").append(privacy.observed())
                .append(",\"globalPrivateForApp\":").append(privacy.globalPrivateForApp())
                .append(",\"globalPrivateForNotification\":").append(privacy.globalPrivateForNotification())
                .append(",\"globalPrivateForLiveActivities\":").append(privacy.globalPrivateForLiveActivities())
                .append(",\"apps\":[");
        List<BacklightPrivacyAppEntry> privacyApps = privacy.apps();
        for (int i = 0; i < privacyLimit; i++) {
            if (i > 0) out.append(',');
            appendBacklightPrivacyEntry(out, privacyApps.get(i));
        }
        out.append("]}");

        ReturnToAppState ret = snapshot.returnToApp();
        out.append(",\"returnToApp\":{\"observed\":").append(ret.observed())
                .append(",\"apps\":[");
        List<ReturnToAppEntry> retApps = ret.apps();
        for (int i = 0; i < returnLimit; i++) {
            if (i > 0) out.append(',');
            appendReturnToAppEntry(out, retApps.get(i));
        }
        out.append("]}");

        DepthAutoLaunchState depth = snapshot.depthAutoLaunch();
        out.append(",\"depthAutoLaunch\":{\"observed\":").append(depth.observed())
                .append(",\"behavior\":").append(depth.behavior());
        if (depth.bundleId() != null) {
            out.append(",\"bundleId\":");
            appendJsonString(out, depth.bundleId());
        }
        out.append(",\"threshold\":").append(depth.threshold()).append('}');

        StingQuickSwitchState sting = snapshot.stingQuickSwitch();
        out.append(",\"stingQuickSwitch\":{\"observed\":").append(sting.observed())
                .append(",\"enabled\":").append(sting.enabled())
                .append(",\"actionAvailability\":{");
        boolean firstAction = true;
        for (Map.Entry<String, Boolean> entry : sting.actionAvailability().entrySet()) {
            if (!firstAction) out.append(',');
            firstAction = false;
            appendJsonString(out, entry.getKey());
            out.append(':').append(entry.getValue());
        }
        out.append("}}}");
        return out.toString();
    }

    private static void appendLiveActivitiesEntry(StringBuilder out, LiveActivitiesAppEntry app) {
        out.append("{\"bundleId\":");
        appendJsonString(out, app.bundleId());
        out.append(",\"allow\":").append(app.allow())
                .append(",\"autoLaunchBehavior\":").append(app.autoLaunchBehavior())
                .append('}');
    }

    private static void appendBacklightPrivacyEntry(StringBuilder out, BacklightPrivacyAppEntry app) {
        out.append("{\"bundleId\":");
        appendJsonString(out, app.bundleId());
        out.append(",\"privateForApp\":").append(app.privateForApp())
                .append(",\"privateForNotification\":").append(app.privateForNotification())
                .append(",\"privateForLiveActivities\":").append(app.privateForLiveActivities())
                .append('}');
    }

    private static void appendReturnToAppEntry(StringBuilder out, ReturnToAppEntry app) {
        out.append("{\"bundleId\":");
        appendJsonString(out, app.bundleId());
        if (app.customTimeoutSeconds() != null) {
            out.append(",\"customTimeoutSeconds\":").append(app.customTimeoutSeconds());
        }
        out.append(",\"sessionCapable\":").append(app.sessionCapable())
                .append(",\"alwaysReturnInSession\":").append(app.alwaysReturnInSession())
                .append('}');
    }

    // --- JSON object parsers ---

    private static AppStoreState parseAppStoreState(Object raw) {
        Map<?, ?> map = requireObject(raw, "appStore");
        requireAllowedKeys(map, APP_STORE_KEYS);
        return new AppStoreState(
                requireBoolean(map, "observed"),
                requireBoolean(map, "activeDsidPresent"),
                requireBoolean(map, "autoDownloadsEnabled"),
                requireBoolean(map, "autoUpdatesEnabled"));
    }

    private static IconPositionsState parseIconPositionsState(Object raw) {
        Map<?, ?> map = requireObject(raw, "iconPositions");
        requireAllowedKeys(map, ICON_POSITIONS_KEYS);
        boolean observed = requireBoolean(map, "observed");
        boolean verticalOnly = requireBoolean(map, "verticalOnly");
        long lastReason = requireLong(map, "lastReason");
        Object rawNodes = map.get("nodes");
        if (!(rawNodes instanceof List<?> list) || list.size() > MAX_ICON_NODES) {
            throw new IllegalArgumentException("Invalid iconPositions nodes list");
        }
        List<IconNode> nodes = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> nodeMap = requireObject(item, "iconNode");
            requireAllowedKeys(nodeMap, ICON_NODE_KEYS);
            nodes.add(new IconNode(
                    requireValidBundleId(nodeMap, "bundleId"),
                    requireInt(nodeMap, "q"),
                    requireInt(nodeMap, "r")));
        }
        return new IconPositionsState(observed, verticalOnly, lastReason, nodes);
    }

    private static FavoritesState parseFavoritesState(Object raw) {
        Map<?, ?> map = requireObject(raw, "favorites");
        requireAllowedKeys(map, FAVORITES_KEYS);
        boolean observed = requireBoolean(map, "observed");
        int maxFavorites = requireInt(map, "maxFavorites");
        List<String> bundleIds = parseUniqueBundleIdList(map.get("bundleIds"), 0, MAX_FAVORITES_LIMIT);
        return new FavoritesState(observed, maxFavorites, bundleIds);
    }

    private static LiveActivitiesState parseLiveActivitiesState(Object raw) {
        Map<?, ?> map = requireObject(raw, "liveActivities");
        requireAllowedKeys(map, LIVE_ACTIVITIES_KEYS);
        boolean observed = requireBoolean(map, "observed");
        boolean globalAllow = requireBoolean(map, "globalAllow");
        boolean globalAutoLaunch = requireBoolean(map, "globalAutoLaunch");
        Object rawApps = map.get("apps");
        if (!(rawApps instanceof List<?> list) || list.size() > MAX_PER_APP_ENTRIES) {
            throw new IllegalArgumentException("Invalid liveActivities apps list");
        }
        List<LiveActivitiesAppEntry> apps = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> appMap = requireObject(item, "liveActivitiesApp");
            requireAllowedKeys(appMap, LIVE_ACTIVITIES_APP_KEYS);
            apps.add(new LiveActivitiesAppEntry(
                    requireNonGlobalBundleId(appMap, "bundleId"),
                    requireBoolean(appMap, "allow"),
                    requireInt(appMap, "autoLaunchBehavior")));
        }
        return new LiveActivitiesState(observed, globalAllow, globalAutoLaunch, apps);
    }

    private static BacklightPrivacyState parseBacklightPrivacyState(Object raw) {
        Map<?, ?> map = requireObject(raw, "backlightPrivacy");
        requireAllowedKeys(map, BACKLIGHT_PRIVACY_KEYS);
        boolean observed = requireBoolean(map, "observed");
        boolean globalApp = requireBoolean(map, "globalPrivateForApp");
        boolean globalNotif = requireBoolean(map, "globalPrivateForNotification");
        boolean globalLive = requireBoolean(map, "globalPrivateForLiveActivities");
        Object rawApps = map.get("apps");
        if (!(rawApps instanceof List<?> list) || list.size() > MAX_PER_APP_ENTRIES) {
            throw new IllegalArgumentException("Invalid backlightPrivacy apps list");
        }
        List<BacklightPrivacyAppEntry> apps = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> appMap = requireObject(item, "backlightPrivacyApp");
            requireAllowedKeys(appMap, BACKLIGHT_PRIVACY_APP_KEYS);
            apps.add(new BacklightPrivacyAppEntry(
                    requireNonGlobalBundleId(appMap, "bundleId"),
                    requireBoolean(appMap, "privateForApp"),
                    requireBoolean(appMap, "privateForNotification"),
                    requireBoolean(appMap, "privateForLiveActivities")));
        }
        return new BacklightPrivacyState(observed, globalApp, globalNotif, globalLive, apps);
    }

    private static ReturnToAppState parseReturnToAppState(Object raw) {
        Map<?, ?> map = requireObject(raw, "returnToApp");
        requireAllowedKeys(map, RETURN_TO_APP_KEYS);
        boolean observed = requireBoolean(map, "observed");
        Object rawApps = map.get("apps");
        if (!(rawApps instanceof List<?> list) || list.size() > MAX_PER_APP_ENTRIES) {
            throw new IllegalArgumentException("Invalid returnToApp apps list");
        }
        List<ReturnToAppEntry> apps = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> appMap = requireObject(item, "returnToAppEntry");
            requireAllowedKeys(appMap, RETURN_TO_APP_ENTRY_KEYS);
            apps.add(new ReturnToAppEntry(
                    requireNonGlobalBundleId(appMap, "bundleId"),
                    optionalInt(appMap, "customTimeoutSeconds"),
                    requireBoolean(appMap, "sessionCapable"),
                    requireBoolean(appMap, "alwaysReturnInSession")));
        }
        return new ReturnToAppState(observed, apps);
    }

    private static DepthAutoLaunchState parseDepthAutoLaunchState(Object raw) {
        Map<?, ?> map = requireObject(raw, "depthAutoLaunch");
        requireAllowedKeys(map, DEPTH_AUTO_LAUNCH_KEYS);
        boolean observed = requireBoolean(map, "observed");
        int behavior = requireInt(map, "behavior");
        String bundleId = optionalString(map, "bundleId");
        int threshold = requireInt(map, "threshold");
        return new DepthAutoLaunchState(observed, behavior, bundleId, threshold);
    }

    private static StingQuickSwitchState parseStingQuickSwitchState(Object raw) {
        Map<?, ?> map = requireObject(raw, "stingQuickSwitch");
        requireAllowedKeys(map, STING_QUICK_SWITCH_KEYS);
        boolean observed = requireBoolean(map, "observed");
        boolean enabled = requireBoolean(map, "enabled");
        Map<String, Boolean> actions = parseStingActionMap(map.get("actionAvailability"));
        return new StingQuickSwitchState(observed, enabled, actions);
    }

    private static Map<String, Boolean> parseStingActionMap(Object raw) {
        Map<?, ?> map = requireObject(raw, "actionAvailability");
        if (map.size() > MAX_STING_ACTIONS) {
            throw new IllegalArgumentException("actionAvailability exceeds bound");
        }
        TreeMap<String, Boolean> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("Non-string actionAvailability key");
            }
            rejectIsoControl(key, "actionAvailability");
            if (!validStingActionKey(key) || !(entry.getValue() instanceof Boolean flag)) {
                throw new IllegalArgumentException("Invalid actionAvailability entry");
            }
            result.put(key, flag);
        }
        return result;
    }

    // --- Shared plist & JSON helpers ---

    private static Object decodeBoundedPlist(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_NPS_VALUE_BYTES) {
            throw new IllegalArgumentException("Binary plist value length out of bounds");
        }
        return AppleBinaryPropertyList.decodeBounded(raw, MAX_NPS_VALUE_BYTES, MAX_NPS_OBJECTS);
    }

    private static LinkedHashMap<String, Object> deepCopyDict(Map<?, ?> source, int depth) {
        if (depth > MAX_PLIST_COPY_DEPTH) {
            throw new IllegalArgumentException("Plist nesting depth exceeds limit");
        }
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>(source.size() * 2);
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("Non-string plist dictionary key");
            }
            copy.put(key, deepCopyPlistValue(entry.getValue(), depth + 1));
        }
        return copy;
    }

    private static Object deepCopyPlistValue(Object value, int depth) {
        if (depth > MAX_PLIST_COPY_DEPTH) {
            throw new IllegalArgumentException("Plist nesting depth exceeds limit");
        }
        if (value == null || value instanceof Boolean || value instanceof String
                || value instanceof Number || value instanceof AppleBinaryPropertyList.CocoaDate
                || value instanceof AppleBinaryPropertyList.Uid) {
            return value;
        }
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(deepCopyPlistValue(item, depth + 1));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map) {
            return deepCopyDict(map, depth);
        }
        throw new IllegalArgumentException("Unsupported plist value type");
    }

    private static int countNonGlobalApps(Map<String, Object> outer) {
        int count = 0;
        for (String key : outer.keySet()) {
            if (!GLOBAL_ALL_APPS.equals(key)) {
                count++;
            }
        }
        return count;
    }

    private static Long readOptionalInteger(Object raw) {
        if (raw instanceof Long l) return l;
        if (raw instanceof Integer i) return i.longValue();
        if (raw instanceof Short s) return s.longValue();
        if (raw instanceof Byte b) return b.longValue();
        return null;
    }

    private static long readNonNegativeSafeLong(Object raw, long defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        Long val = readOptionalInteger(raw);
        if (val == null || val < 0L || val > MAX_SAFE_JSON_INT) {
            throw new IllegalArgumentException("Invalid non-negative integer plist field");
        }
        return val;
    }

    private static boolean readBoolean(Object raw, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        Long num = readOptionalInteger(raw);
        if (num != null && (num == 0L || num == 1L)) {
            return num == 1L;
        }
        throw new IllegalArgumentException("Invalid boolean plist field");
    }

    private static int[] readHexPair(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() != 2) {
            throw new IllegalArgumentException("Hex coordinate must be a 2-element list");
        }
        Long q = readOptionalInteger(list.get(0));
        Long r = readOptionalInteger(list.get(1));
        if (q == null || r == null
                || q < MIN_HEX_COORD || q > MAX_HEX_COORD
                || r < MIN_HEX_COORD || r > MAX_HEX_COORD) {
            throw new IllegalArgumentException("Hex coordinate out of range");
        }
        return new int[]{q.intValue(), r.intValue()};
    }

    private static int[] readArchivedHex(Object rawHex, List<?> objects) {
        if (rawHex instanceof List<?> list) {
            if (list.size() != 2) {
                throw new IllegalArgumentException("Archived Hex list must have 2 elements");
            }
            Long q = readOptionalInteger(resolveArchiveObject(list.get(0), objects));
            Long r = readOptionalInteger(resolveArchiveObject(list.get(1), objects));
            if (q == null || r == null
                    || q < MIN_HEX_COORD || q > MAX_HEX_COORD
                    || r < MIN_HEX_COORD || r > MAX_HEX_COORD) {
                throw new IllegalArgumentException("Archived Hex list coordinate out of range");
            }
            return new int[]{q.intValue(), r.intValue()};
        }
        if (rawHex instanceof Map<?, ?> hexDict) {
            Long q = readOptionalInteger(resolveArchiveObject(hexDict.get("q"), objects));
            Long r = readOptionalInteger(resolveArchiveObject(hexDict.get("r"), objects));
            if (q == null || r == null
                    || q < MIN_HEX_COORD || q > MAX_HEX_COORD
                    || r < MIN_HEX_COORD || r > MAX_HEX_COORD) {
                throw new IllegalArgumentException("Archived CSLObjCHex coordinate out of range");
            }
            return new int[]{q.intValue(), r.intValue()};
        }
        throw new IllegalArgumentException("Unsupported archived Hex value");
    }

    private static Object resolveArchiveUid(AppleBinaryPropertyList.Uid uid, List<?> objects) {
        int idx = uid.value();
        if (idx == 0) {
            return null;
        }
        if (idx < 1 || idx >= objects.size()) {
            throw new IllegalArgumentException("Keyed archive UID out of bounds");
        }
        return objects.get(idx);
    }

    private static Object resolveArchiveObject(Object raw, List<?> objects) {
        if (raw instanceof AppleBinaryPropertyList.Uid uid) {
            return resolveArchiveUid(uid, objects);
        }
        return raw;
    }

    private static boolean hasArchiveClass(Map<?, ?> objDict, List<?> objects, String expectedClass) {
        Object classRef = objDict.get("$class");
        if (!(classRef instanceof AppleBinaryPropertyList.Uid classUid)) {
            return false;
        }
        Object classObj = resolveArchiveUid(classUid, objects);
        if (!(classObj instanceof Map<?, ?> classDict)) {
            return false;
        }
        if (expectedClass.equals(classDict.get("$classname"))) {
            return true;
        }
        if (classDict.get("$classes") instanceof List<?> classes) {
            for (Object cls : classes) {
                if (expectedClass.equals(cls)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean utf8Fits(String text) {
        return utf8Length(text) <= MAX_JSON_BYTES;
    }

    private static int utf8Length(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        try {
            return bytes.length;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static Map<?, ?> requireObject(Object raw, String label) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected object field: " + label);
        }
        return map;
    }

    private static void requireAllowedKeys(Map<?, ?> map, Set<String> allowed) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw new IllegalArgumentException("Unexpected Watch app preferences field");
            }
        }
    }

    private static void rejectIsoControl(String text, String label) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                throw new IllegalArgumentException("Control character in field: " + label);
            }
        }
    }

    private static String requireString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Missing string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    private static String optionalString(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Invalid optional string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    private static String requireValidBundleId(Map<?, ?> map, String key) {
        String id = requireString(map, key);
        if (!AppSyncConduitCodec.validBundleId(id)) {
            throw new IllegalArgumentException("Invalid bundleId field: " + key);
        }
        return id;
    }

    private static String requireNonGlobalBundleId(Map<?, ?> map, String key) {
        String id = requireValidBundleId(map, key);
        if (GLOBAL_ALL_APPS.equals(id)) {
            throw new IllegalArgumentException("Global key is not allowed as per-app bundleId");
        }
        return id;
    }

    private static List<String> parseUniqueBundleIdList(Object raw, int minSize, int maxSize) {
        if (!(raw instanceof List<?> list) || list.size() < minSize || list.size() > maxSize) {
            throw new IllegalArgumentException("Invalid bundleId list size");
        }
        List<String> out = new ArrayList<>(list.size());
        Set<String> seen = new HashSet<>(list.size() * 2);
        for (Object item : list) {
            if (!(item instanceof String id)) {
                throw new IllegalArgumentException("Non-string bundleId list entry");
            }
            rejectIsoControl(id, "bundleIds");
            if (!AppSyncConduitCodec.validBundleId(id) || !seen.add(id)) {
                throw new IllegalArgumentException("Invalid or duplicate bundleId list entry");
            }
            out.add(id);
        }
        return out;
    }

    private static boolean requireBoolean(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Missing boolean field: " + key);
        }
        return flag;
    }

    private static Boolean optionalBoolean(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Invalid optional boolean field: " + key);
        }
        return flag;
    }

    private static long requireLong(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Double number) || !Double.isFinite(number) || Math.rint(number) != number
                || number < -(double) MAX_SAFE_JSON_INT || number > (double) MAX_SAFE_JSON_INT) {
            throw new IllegalArgumentException("Missing integer field: " + key);
        }
        return number.longValue();
    }

    private static int requireInt(Map<?, ?> map, String key) {
        long value = requireLong(map, key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer out of range: " + key);
        }
        return (int) value;
    }

    private static Integer optionalInt(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return requireInt(map, key);
    }

    private static UUID requireCanonicalUuid(Map<?, ?> map, String key) {
        String text = requireString(map, key);
        UUID parsed;
        try {
            parsed = UUID.fromString(text);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid UUID field: " + key, invalid);
        }
        if (!parsed.toString().equals(text)) {
            throw new IllegalArgumentException("Non-canonical UUID field: " + key);
        }
        return parsed;
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u00");
                        out.append("0123456789abcdef".charAt((c >>> 4) & 0xf));
                        out.append("0123456789abcdef".charAt(c & 0xf));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
