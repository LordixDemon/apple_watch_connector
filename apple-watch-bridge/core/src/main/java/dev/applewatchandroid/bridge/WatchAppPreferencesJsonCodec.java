package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.BridgeCodecSupport.*;
import static dev.applewatchandroid.bridge.WatchAppPreferencesCodec.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Command wire helpers and bounded JSON IPC snapshot serializer/parser for
 * {@link WatchAppPreferencesCodec}. Strictly Android API 33 compatible.
 */
final class WatchAppPreferencesJsonCodec {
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

    private WatchAppPreferencesJsonCodec() {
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
            case APP_STORE -> parseAppStoreDelta(kind, map);
            case ICON_POSITIONS -> parseIconPositionsDelta(kind, map);
            case FAVORITE_APPLICATIONS -> parseFavoritesDelta(kind, map);
            case LIVE_ACTIVITIES_GLOBAL -> parseLiveActivitiesGlobalDelta(kind, map);
            case LIVE_ACTIVITIES_APP -> parseLiveActivitiesAppDelta(kind, map);
            case BACKLIGHT_PRIVACY_GLOBAL -> parseBacklightPrivacyGlobalDelta(kind, map);
            case BACKLIGHT_PRIVACY_APP -> parseBacklightPrivacyAppDelta(kind, map);
            case RETURN_TO_APP -> parseReturnToAppDelta(kind, map);
            case DEPTH_AUTO_LAUNCH -> parseDepthAutoLaunchDelta(kind, map);
            case STING_QUICK_SWITCH -> parseStingQuickSwitchDelta(kind, map);
        };
    }

    private static UpdateDelta parseAppStoreDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_APP_STORE_KEYS, "Watch app preferences");
        Boolean downloads = optionalBoolean(map, "autoDownloadsEnabled");
        Boolean updates = optionalBoolean(map, "autoUpdatesEnabled");
        if (downloads == null && updates == null) {
            throw new IllegalArgumentException("appStore update requires at least one setting");
        }
        return new UpdateDelta(kind, downloads, updates,
                null, null, null, null, null, false,
                null, null, null, null, null, null,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseIconPositionsDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_ICON_POSITIONS_KEYS, "Watch app preferences");
        boolean hasOrdered = map.containsKey("orderedBundleIds") && map.get("orderedBundleIds") != null;
        boolean hasMove = map.containsKey("moveBundleId") || map.containsKey("toIndex");
        if (hasOrdered == hasMove) {
            throw new IllegalArgumentException(
                    "iconPositions update must specify orderedBundleIds OR moveBundleId+toIndex");
        }
        if (hasOrdered) {
            List<String> ordered = parseUniqueBundleIdList(map.get("orderedBundleIds"), 1, MAX_ICON_NODES);
            return new UpdateDelta(kind, null, null, ordered, null, null,
                    null, null, false, null, null, null, null, null, null,
                    false, null, null, null, null, null, null);
        }
        String moveBundleId = requireValidBundleId(map, "moveBundleId");
        int toIndex = requireInt(map, "toIndex");
        if (toIndex < 0 || toIndex >= MAX_ICON_NODES) {
            throw new IllegalArgumentException("iconPositions toIndex out of bounds");
        }
        return new UpdateDelta(kind, null, null, null, moveBundleId, toIndex,
                null, null, false, null, null, null, null, null, null,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseFavoritesDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_FAVORITES_KEYS, "Watch app preferences");
        List<String> ids = parseUniqueBundleIdList(map.get("bundleIds"), 0, MAX_FAVORITES_LIMIT);
        return new UpdateDelta(kind, null, null, null, null, null, ids,
                null, false, null, null, null, null, null, null,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseLiveActivitiesGlobalDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_LIVE_GLOBAL_KEYS, "Watch app preferences");
        boolean allow = requireBoolean(map, "allow");
        boolean autoLaunch = requireBoolean(map, "autoLaunch");
        return new UpdateDelta(kind, null, null, null, null, null, null,
                null, false, allow, autoLaunch, null, null, null, null,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseLiveActivitiesAppDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_LIVE_APP_KEYS, "Watch app preferences");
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
        return new UpdateDelta(kind, null, null, null, null, null, null,
                bundleId, reset, allow, null, behavior, null, null, null,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseBacklightPrivacyGlobalDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_PRIVACY_GLOBAL_KEYS, "Watch app preferences");
        boolean forApp = requireBoolean(map, "privateForApp");
        boolean forNotif = requireBoolean(map, "privateForNotification");
        boolean forLive = requireBoolean(map, "privateForLiveActivities");
        return new UpdateDelta(kind, null, null, null, null, null, null,
                null, false, null, null, null, forApp, forNotif, forLive,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseBacklightPrivacyAppDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_PRIVACY_APP_KEYS, "Watch app preferences");
        String bundleId = requireNonGlobalBundleId(map, "bundleId");
        boolean reset = Boolean.TRUE.equals(optionalBoolean(map, "resetToDefault"));
        Boolean forApp = optionalBoolean(map, "privateForApp");
        Boolean forNotif = optionalBoolean(map, "privateForNotification");
        Boolean forLive = optionalBoolean(map, "privateForLiveActivities");
        if (!reset && forApp == null && forNotif == null && forLive == null) {
            throw new IllegalArgumentException("backlightPrivacyApp update requires at least one flag");
        }
        return new UpdateDelta(kind, null, null, null, null, null, null,
                bundleId, reset, null, null, null, forApp, forNotif, forLive,
                false, null, null, null, null, null, null);
    }

    private static UpdateDelta parseReturnToAppDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_RETURN_TO_APP_KEYS, "Watch app preferences");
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
        return new UpdateDelta(kind, null, null, null, null, null, null,
                bundleId, reset, null, null, null, null, null, null,
                hasTimeout, timeout, alwaysInSession, null, null, null, null);
    }

    private static UpdateDelta parseDepthAutoLaunchDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_DEPTH_KEYS, "Watch app preferences");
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
        return new UpdateDelta(kind, null, null, null, null, null, null,
                bundleId, false, null, null, null, null, null, null,
                false, null, null, behavior, threshold, null, null);
    }

    private static UpdateDelta parseStingQuickSwitchDelta(DeltaKind kind, Map<?, ?> map) {
        requireAllowedKeys(map, DELTA_STING_KEYS, "Watch app preferences");
        Boolean enabled = optionalBoolean(map, "enabled");
        Map<String, Boolean> actions = null;
        if (map.containsKey("actionAvailability") && map.get("actionAvailability") != null) {
            actions = parseStingActionMap(map.get("actionAvailability"));
        }
        if (enabled == null && (actions == null || actions.isEmpty())) {
            throw new IllegalArgumentException("stingQuickSwitch update requires enabled or actionAvailability");
        }
        return new UpdateDelta(kind, null, null, null, null, null, null,
                null, false, null, null, null, null, null, null,
                false, null, null, null, null, enabled, actions);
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
        requireAllowedKeys(root, ROOT_KEYS, "Watch app preferences");
        int version = requireInt(root, "version");
        UUID pair = requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = requireLowercaseCanonicalUuid(root, "epoch");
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
        appendAppStoreSection(out, snapshot.appStore());
        appendIconPositionsSection(out, snapshot.iconPositions());
        appendFavoritesSection(out, snapshot.favorites());
        appendLiveActivitiesSection(out, snapshot.liveActivities(), liveLimit);
        appendBacklightPrivacySection(out, snapshot.backlightPrivacy(), privacyLimit);
        appendReturnToAppSection(out, snapshot.returnToApp(), returnLimit);
        appendDepthAutoLaunchSection(out, snapshot.depthAutoLaunch());
        appendStingQuickSwitchSection(out, snapshot.stingQuickSwitch());
        out.append('}');
        return out.toString();
    }

    private static void appendAppStoreSection(StringBuilder out, AppStoreState appStore) {
        out.append(",\"appStore\":{\"observed\":").append(appStore.observed())
                .append(",\"activeDsidPresent\":").append(appStore.activeDsidPresent())
                .append(",\"autoDownloadsEnabled\":").append(appStore.autoDownloadsEnabled())
                .append(",\"autoUpdatesEnabled\":").append(appStore.autoUpdatesEnabled())
                .append('}');
    }

    private static void appendIconPositionsSection(StringBuilder out, IconPositionsState icons) {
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
    }

    private static void appendFavoritesSection(StringBuilder out, FavoritesState favs) {
        out.append(",\"favorites\":{\"observed\":").append(favs.observed())
                .append(",\"maxFavorites\":").append(favs.maxFavorites())
                .append(",\"bundleIds\":[");
        List<String> favIds = favs.bundleIds();
        for (int i = 0; i < favIds.size(); i++) {
            if (i > 0) out.append(',');
            appendJsonString(out, favIds.get(i));
        }
        out.append("]}");
    }

    private static void appendLiveActivitiesSection(
            StringBuilder out, LiveActivitiesState live, int liveLimit) {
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
    }

    private static void appendBacklightPrivacySection(
            StringBuilder out, BacklightPrivacyState privacy, int privacyLimit) {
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
    }

    private static void appendReturnToAppSection(
            StringBuilder out, ReturnToAppState ret, int returnLimit) {
        out.append(",\"returnToApp\":{\"observed\":").append(ret.observed())
                .append(",\"apps\":[");
        List<ReturnToAppEntry> retApps = ret.apps();
        for (int i = 0; i < returnLimit; i++) {
            if (i > 0) out.append(',');
            appendReturnToAppEntry(out, retApps.get(i));
        }
        out.append("]}");
    }

    private static void appendDepthAutoLaunchSection(StringBuilder out, DepthAutoLaunchState depth) {
        out.append(",\"depthAutoLaunch\":{\"observed\":").append(depth.observed())
                .append(",\"behavior\":").append(depth.behavior());
        if (depth.bundleId() != null) {
            out.append(",\"bundleId\":");
            appendJsonString(out, depth.bundleId());
        }
        out.append(",\"threshold\":").append(depth.threshold()).append('}');
    }

    private static void appendStingQuickSwitchSection(StringBuilder out, StingQuickSwitchState sting) {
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
        out.append("}}");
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
        requireAllowedKeys(map, APP_STORE_KEYS, "appStore");
        return new AppStoreState(
                requireBoolean(map, "observed"),
                requireBoolean(map, "activeDsidPresent"),
                requireBoolean(map, "autoDownloadsEnabled"),
                requireBoolean(map, "autoUpdatesEnabled"));
    }

    private static IconPositionsState parseIconPositionsState(Object raw) {
        Map<?, ?> map = requireObject(raw, "iconPositions");
        requireAllowedKeys(map, ICON_POSITIONS_KEYS, "iconPositions");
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
            requireAllowedKeys(nodeMap, ICON_NODE_KEYS, "iconNode");
            nodes.add(new IconNode(
                    requireValidBundleId(nodeMap, "bundleId"),
                    requireInt(nodeMap, "q"),
                    requireInt(nodeMap, "r")));
        }
        return new IconPositionsState(observed, verticalOnly, lastReason, nodes);
    }

    private static FavoritesState parseFavoritesState(Object raw) {
        Map<?, ?> map = requireObject(raw, "favorites");
        requireAllowedKeys(map, FAVORITES_KEYS, "favorites");
        boolean observed = requireBoolean(map, "observed");
        int maxFavorites = requireInt(map, "maxFavorites");
        List<String> bundleIds = parseUniqueBundleIdList(map.get("bundleIds"), 0, MAX_FAVORITES_LIMIT);
        return new FavoritesState(observed, maxFavorites, bundleIds);
    }

    private static LiveActivitiesState parseLiveActivitiesState(Object raw) {
        Map<?, ?> map = requireObject(raw, "liveActivities");
        requireAllowedKeys(map, LIVE_ACTIVITIES_KEYS, "liveActivities");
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
            requireAllowedKeys(appMap, LIVE_ACTIVITIES_APP_KEYS, "liveActivitiesApp");
            apps.add(new LiveActivitiesAppEntry(
                    requireNonGlobalBundleId(appMap, "bundleId"),
                    requireBoolean(appMap, "allow"),
                    requireInt(appMap, "autoLaunchBehavior")));
        }
        return new LiveActivitiesState(observed, globalAllow, globalAutoLaunch, apps);
    }

    private static BacklightPrivacyState parseBacklightPrivacyState(Object raw) {
        Map<?, ?> map = requireObject(raw, "backlightPrivacy");
        requireAllowedKeys(map, BACKLIGHT_PRIVACY_KEYS, "backlightPrivacy");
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
            requireAllowedKeys(appMap, BACKLIGHT_PRIVACY_APP_KEYS, "backlightPrivacyApp");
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
        requireAllowedKeys(map, RETURN_TO_APP_KEYS, "returnToApp");
        boolean observed = requireBoolean(map, "observed");
        Object rawApps = map.get("apps");
        if (!(rawApps instanceof List<?> list) || list.size() > MAX_PER_APP_ENTRIES) {
            throw new IllegalArgumentException("Invalid returnToApp apps list");
        }
        List<ReturnToAppEntry> apps = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> appMap = requireObject(item, "returnToAppEntry");
            requireAllowedKeys(appMap, RETURN_TO_APP_ENTRY_KEYS, "returnToAppEntry");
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
        requireAllowedKeys(map, DEPTH_AUTO_LAUNCH_KEYS, "depthAutoLaunch");
        boolean observed = requireBoolean(map, "observed");
        int behavior = requireInt(map, "behavior");
        String bundleId = optionalString(map, "bundleId");
        int threshold = requireInt(map, "threshold");
        return new DepthAutoLaunchState(observed, behavior, bundleId, threshold);
    }

    private static StingQuickSwitchState parseStingQuickSwitchState(Object raw) {
        Map<?, ?> map = requireObject(raw, "stingQuickSwitch");
        requireAllowedKeys(map, STING_QUICK_SWITCH_KEYS, "stingQuickSwitch");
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
}
