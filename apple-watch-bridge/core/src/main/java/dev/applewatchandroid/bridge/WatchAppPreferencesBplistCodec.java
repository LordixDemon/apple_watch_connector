package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.WatchAppPreferencesCodec.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * NPS binary-plist decoders, merge-encoders, and keyed-archive helpers for
 * {@link WatchAppPreferencesCodec}. Strictly Android API 33 compatible.
 */
final class WatchAppPreferencesBplistCodec {
    private static final int MAX_PLIST_COPY_DEPTH = 64;

    private WatchAppPreferencesBplistCodec() {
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
                if (GLOBAL_ALL_APPS.equals(bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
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
                if (GLOBAL_ALL_APPS.equals(bundleId) || !AppSyncConduitCodec.validBundleId(bundleId)) {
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
            root = decoded instanceof Map<?, ?> m ? deepCopyDict(m, 0) : new LinkedHashMap<>();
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

        List<String> newOrder = resolveNewIconOrder(existingNodes, oldIndexByBundle, delta);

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

    private static List<String> resolveNewIconOrder(
            List<InternalIconNode> existingNodes,
            Map<String, Integer> oldIndexByBundle,
            UpdateDelta delta) {
        if (delta.moveBundleId() != null) {
            Integer fromIdx = oldIndexByBundle.get(delta.moveBundleId());
            Integer toIdx = delta.toIndex();
            if (fromIdx == null || toIdx == null || toIdx < 0 || toIdx >= existingNodes.size()) {
                throw new IllegalArgumentException("Invalid IconPositions single-move target");
            }
            List<String> newOrder = new ArrayList<>(existingNodes.size());
            for (InternalIconNode node : existingNodes) {
                newOrder.add(node.bundleId());
            }
            String moved = newOrder.remove(fromIdx.intValue());
            newOrder.add(toIdx, moved);
            return newOrder;
        }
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
        return requested;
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

    // --- Shared plist & keyed-archive helpers ---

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
}
