package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded JSON/IPC codec and command validator for the Phase M1 Watch Apps catalog.
 *
 * <p>Enforces fail-closed capability invariants: {@code canUninstall} may only be
 * {@code true} when live {@code IXAppRemovability == 1} has been observed on a
 * non-placeholder app, and {@code canReinstall} may only be {@code true} when
 * available built-in system apps have been observed and the app is not currently
 * installed or installing as a placeholder.</p>
 */
final class WatchAppCatalogCodec {
    static final String BRIDGE_PREFIX = "BRIDGE_APPS_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_APPS_V1:";
    static final int VERSION = 1;
    static final int MAX_JSON_BYTES = 256 * 1024;
    static final int MAX_JSON_NODES = 32_768;
    static final long MAX_SAFE_JSON_INT = BridgeCodecSupport.MAX_SAFE_JSON_INT;
    private static final int[] STAGE4_NAME_JSON_BYTE_CAPS = {96, 48, 24, 12, 4, 1};
    static final int MAX_INSTALLED = 512;
    static final int MAX_AVAILABLE_SYSTEM = 128;
    static final int MAX_LOCALIZED_NAMES = AppSyncConduitCodec.MAX_LOCALIZED_NAMES;
    static final int MAX_NAME_CHARS = AppSyncConduitCodec.MAX_DISPLAY_NAME_CHARS;
    static final int MAX_VERSION_CHARS = AppSyncConduitCodec.MAX_VERSION_CHARS;
    static final int MAX_ERROR_DOMAIN_CHARS = AppSyncConduitCodec.MAX_ERROR_DOMAIN_CHARS;

    static final String COMMAND_REFRESH = "REQUEST_WATCH_APPS";
    static final String COMMAND_UNINSTALL_PREFIX = "UNINSTALL_WATCH_APP:";
    static final String COMMAND_INSTALL_SYSTEM_PREFIX = "INSTALL_SYSTEM_WATCH_APP:";

    private static final Set<String> ROOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAt",
            "reunionComplete",
            "appInfoComplete",
            "removabilityObserved",
            "availableSystemAppsObserved",
            "installed",
            "availableSystem",
            "lastError");

    private static final Set<String> INSTALLED_KEYS = Set.of(
            "bundleId",
            "name",
            "localizedNames",
            "shortVersion",
            "bundleVersion",
            "appType",
            "appMode",
            "companionBundleId",
            "removability",
            "canUninstall",
            "placeholder",
            "beta",
            "profileValidated");

    private static final Set<String> AVAILABLE_SYSTEM_KEYS = Set.of(
            "bundleId",
            "name",
            "localizedNames",
            "shortVersion",
            "bundleVersion",
            "appType",
            "appMode",
            "canReinstall");

    private static final Set<String> LAST_ERROR_KEYS = Set.of(
            "bundleId",
            "action",
            "code",
            "domain");

    record AppEntry(
            String bundleId,
            String name,
            Map<String, String> localizedNames,
            String shortVersion,
            String bundleVersion,
            int appType,
            int appMode,
            String companionBundleId,
            int removability,
            boolean canUninstall,
            boolean placeholder,
            boolean beta,
            boolean profileValidated) {
        AppEntry {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid installed app bundle identifier");
            }
            String cleanName = AppSyncConduitCodec.sanitizeOptional(name, MAX_NAME_CHARS);
            if (cleanName == null) {
                throw new IllegalArgumentException("Missing installed app display name");
            }
            name = cleanName;
            localizedNames = Collections.unmodifiableMap(AppSyncConduitCodec.sanitizeLocalizedNames(localizedNames));
            shortVersion = validateOptionalField(shortVersion, MAX_VERSION_CHARS, "shortVersion");
            bundleVersion = validateOptionalField(bundleVersion, MAX_VERSION_CHARS, "bundleVersion");
            if (appType < AppSyncConduitCodec.APP_TYPE_UNKNOWN || appType > AppSyncConduitCodec.APP_TYPE_USER) {
                throw new IllegalArgumentException("Invalid appType");
            }
            if (appMode < AppSyncConduitCodec.APP_MODE_UNKNOWN || appMode > AppSyncConduitCodec.APP_MODE_WATCH_ONLY) {
                throw new IllegalArgumentException("Invalid appMode");
            }
            if (companionBundleId != null && !AppSyncConduitCodec.validBundleId(companionBundleId)) {
                throw new IllegalArgumentException("Invalid companionBundleId");
            }
            if (removability < AppSyncConduitCodec.REMOVABILITY_UNKNOWN
                    || removability > AppSyncConduitCodec.REMOVABILITY_NOT_POSSIBLE) {
                throw new IllegalArgumentException("Invalid removability");
            }
            if (canUninstall && (removability != AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED || placeholder)) {
                throw new IllegalArgumentException("Non-removable or placeholder app cannot set canUninstall");
            }
        }

        AppEntry asOfflineReadOnly() {
            if (!canUninstall) {
                return this;
            }
            return new AppEntry(
                    bundleId,
                    name,
                    localizedNames,
                    shortVersion,
                    bundleVersion,
                    appType,
                    appMode,
                    companionBundleId,
                    removability,
                    false,
                    placeholder,
                    beta,
                    profileValidated);
        }

        @Override
        public String toString() {
            return "AppEntry[redacted]";
        }
    }

    record AvailableSystemApp(
            String bundleId,
            String name,
            Map<String, String> localizedNames,
            String shortVersion,
            String bundleVersion,
            int appType,
            int appMode,
            boolean canReinstall) {
        AvailableSystemApp {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid available system app bundle identifier");
            }
            String cleanName = AppSyncConduitCodec.sanitizeOptional(name, MAX_NAME_CHARS);
            if (cleanName == null) {
                throw new IllegalArgumentException("Missing available system app display name");
            }
            name = cleanName;
            localizedNames = Collections.unmodifiableMap(AppSyncConduitCodec.sanitizeLocalizedNames(localizedNames));
            shortVersion = validateOptionalField(shortVersion, MAX_VERSION_CHARS, "shortVersion");
            bundleVersion = validateOptionalField(bundleVersion, MAX_VERSION_CHARS, "bundleVersion");
            if (appType != AppSyncConduitCodec.APP_TYPE_SYSTEM) {
                throw new IllegalArgumentException("Available system app must have appType=1");
            }
            if (appMode < AppSyncConduitCodec.APP_MODE_UNKNOWN || appMode > AppSyncConduitCodec.APP_MODE_WATCH_ONLY) {
                throw new IllegalArgumentException("Invalid appMode");
            }
        }

        AvailableSystemApp asOfflineReadOnly() {
            if (!canReinstall) {
                return this;
            }
            return new AvailableSystemApp(
                    bundleId,
                    name,
                    localizedNames,
                    shortVersion,
                    bundleVersion,
                    appType,
                    appMode,
                    false);
        }

        @Override
        public String toString() {
            return "AvailableSystemApp[redacted]";
        }
    }

    record LastError(String bundleId, String action, long code, String domain) {
        LastError {
            if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid lastError bundleId");
            }
            if (!"uninstall".equals(action) && !"install".equals(action)) {
                throw new IllegalArgumentException("Invalid lastError action");
            }
            if (code < -MAX_SAFE_JSON_INT || code > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("lastError code exceeds safe JSON integer range");
            }
            String cleanDomain = AppSyncConduitCodec.sanitizeOptional(domain, MAX_ERROR_DOMAIN_CHARS);
            if (cleanDomain == null) {
                throw new IllegalArgumentException("Missing lastError domain");
            }
            domain = cleanDomain;
        }

        @Override
        public String toString() {
            return "LastError[action=" + action + ", code=" + code + "]";
        }
    }

    record Snapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            boolean reunionComplete,
            boolean appInfoComplete,
            boolean removabilityObserved,
            boolean availableSystemAppsObserved,
            List<AppEntry> installed,
            List<AvailableSystemApp> availableSystem,
            LastError lastError) {
        Snapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch app catalog version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT
                    || observedAt < 0L || observedAt > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid catalog revision or observedAt");
            }
            Objects.requireNonNull(installed, "Missing installed list");
            Objects.requireNonNull(availableSystem, "Missing availableSystem list");
            if (installed.size() > MAX_INSTALLED || availableSystem.size() > MAX_AVAILABLE_SYSTEM) {
                throw new IllegalArgumentException("Watch app catalog list exceeds bound");
            }
            installed = List.copyOf(installed);
            availableSystem = List.copyOf(availableSystem);

            Set<String> installedIds = new HashSet<>(installed.size() * 2);
            for (AppEntry entry : installed) {
                Objects.requireNonNull(entry, "Null installed app entry");
                if (!installedIds.add(entry.bundleId())) {
                    throw new IllegalArgumentException("Duplicate installed bundle identifier");
                }
                if (entry.canUninstall()
                        && (!removabilityObserved
                                || entry.removability() != AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED
                                || entry.placeholder())) {
                    throw new IllegalArgumentException("Unconfirmed app cannot set canUninstall");
                }
            }
            Set<String> availableIds = new HashSet<>(availableSystem.size() * 2);
            for (AvailableSystemApp avail : availableSystem) {
                Objects.requireNonNull(avail, "Null available system app entry");
                if (!availableIds.add(avail.bundleId())) {
                    throw new IllegalArgumentException("Duplicate availableSystem bundle identifier");
                }
                if (avail.canReinstall()
                        && (!reunionComplete
                                || !availableSystemAppsObserved
                                || installedIds.contains(avail.bundleId()))) {
                    throw new IllegalArgumentException("Unavailable, pre-reunion, or installed system app cannot set canReinstall");
                }
            }
        }

        boolean complete() {
            return reunionComplete && appInfoComplete;
        }

        boolean canUninstall(String bundleId) {
            if (!removabilityObserved || !AppSyncConduitCodec.validBundleId(bundleId)) {
                return false;
            }
            for (AppEntry entry : installed) {
                if (bundleId.equals(entry.bundleId())) {
                    return entry.canUninstall()
                            && !entry.placeholder()
                            && entry.removability() == AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED;
                }
            }
            return false;
        }

        boolean canReinstall(String bundleId) {
            if (!reunionComplete || !availableSystemAppsObserved || !AppSyncConduitCodec.validBundleId(bundleId)) {
                return false;
            }
            for (AppEntry entry : installed) {
                if (bundleId.equals(entry.bundleId())) {
                    return false;
                }
            }
            for (AvailableSystemApp avail : availableSystem) {
                if (bundleId.equals(avail.bundleId())) {
                    return avail.canReinstall();
                }
            }
            return false;
        }

        Snapshot asOfflineReadOnly() {
            List<AppEntry> readOnlyInstalled = new ArrayList<>(installed.size());
            for (AppEntry entry : installed) {
                readOnlyInstalled.add(entry.asOfflineReadOnly());
            }
            List<AvailableSystemApp> readOnlyAvailable = new ArrayList<>(availableSystem.size());
            for (AvailableSystemApp avail : availableSystem) {
                readOnlyAvailable.add(avail.asOfflineReadOnly());
            }
            return new Snapshot(
                    version,
                    pair,
                    epoch,
                    revision,
                    observedAt,
                    reunionComplete,
                    appInfoComplete,
                    removabilityObserved,
                    availableSystemAppsObserved,
                    readOnlyInstalled,
                    readOnlyAvailable,
                    lastError);
        }

        @Override
        public String toString() {
            return "WatchAppCatalogSnapshot[rev=" + revision
                    + ", installed=" + installed.size()
                    + ", availableSystem=" + availableSystem.size()
                    + ", complete=" + complete() + "]";
        }
    }

    private WatchAppCatalogCodec() {
    }

    static boolean isCommand(String command) {
        if (command == null || command.isEmpty()) {
            return false;
        }
        if (COMMAND_REFRESH.equals(command)) {
            return true;
        }
        if (command.startsWith(COMMAND_UNINSTALL_PREFIX)) {
            return AppSyncConduitCodec.validBundleId(command.substring(COMMAND_UNINSTALL_PREFIX.length()));
        }
        if (command.startsWith(COMMAND_INSTALL_SYSTEM_PREFIX)) {
            return AppSyncConduitCodec.validBundleId(command.substring(COMMAND_INSTALL_SYSTEM_PREFIX.length()));
        }
        return false;
    }

    static String uninstallCommand(String bundleId) {
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid uninstall bundle identifier");
        }
        return COMMAND_UNINSTALL_PREFIX + bundleId;
    }

    static String installSystemCommand(String bundleId) {
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid system app bundle identifier");
        }
        return COMMAND_INSTALL_SYSTEM_PREFIX + bundleId;
    }

    static String parseUninstallBundleId(String command) {
        if (command == null || !command.startsWith(COMMAND_UNINSTALL_PREFIX)) {
            throw new IllegalArgumentException("Not a Watch app uninstall command");
        }
        String bundleId = command.substring(COMMAND_UNINSTALL_PREFIX.length());
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid uninstall bundle identifier");
        }
        return bundleId;
    }

    static String parseInstallSystemBundleId(String command) {
        if (command == null || !command.startsWith(COMMAND_INSTALL_SYSTEM_PREFIX)) {
            throw new IllegalArgumentException("Not a Watch system app install command");
        }
        String bundleId = command.substring(COMMAND_INSTALL_SYSTEM_PREFIX.length());
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid system app bundle identifier");
        }
        return bundleId;
    }

    static long clampSafeJsonInt(long value) {
        if (value < -MAX_SAFE_JSON_INT) {
            return -MAX_SAFE_JSON_INT;
        }
        if (value > MAX_SAFE_JSON_INT) {
            return MAX_SAFE_JSON_INT;
        }
        return value;
    }

    static String encodeJson(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Watch app catalog snapshot");
        }
        // Stage 0: full fields.
        String candidate = renderJson(snapshot, true, true, true, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 1: drop localizedNames.
        candidate = renderJson(snapshot, false, true, true, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 2: drop bundleVersion + companionBundleId.
        candidate = renderJson(snapshot, false, false, true, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 3: drop shortVersion.
        candidate = renderJson(snapshot, false, false, false, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 4: progressively truncate rendered name within safe UTF-8 JSON byte budget
        // (falling back to bundleId prefix if needed while keeping bundleId intact).
        for (int maxNameJsonBytes : STAGE4_NAME_JSON_BYTE_CAPS) {
            candidate = renderJson(snapshot, false, false, false, maxNameJsonBytes);
            if (utf8Fits(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Watch app catalog JSON exceeds 256 KiB bound");
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        byte[] bytes = encodeJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_JSON_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            throw new IllegalArgumentException("Watch app catalog JSON exceeds 256 KiB bound");
        }
        return bytes;
    }

    static Snapshot decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing Watch app catalog JSON");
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
            throw new IllegalArgumentException("Invalid Watch app catalog JSON length");
        }
        Object decoded = BoundedJson.decode(raw, MAX_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("Watch app catalog root must be an object");
        }
        BridgeCodecSupport.requireAllowedKeys(root, ROOT_KEYS, "Watch app catalog");
        int version = BridgeCodecSupport.requireInt(root, "version");
        UUID pair = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long observedAt = BridgeCodecSupport.requireLong(root, "observedAt");
        boolean reunionComplete = BridgeCodecSupport.requireBoolean(root, "reunionComplete");
        boolean appInfoComplete = BridgeCodecSupport.requireBoolean(root, "appInfoComplete");
        boolean removabilityObserved = BridgeCodecSupport.requireBoolean(root, "removabilityObserved");
        boolean availableSystemAppsObserved = BridgeCodecSupport.requireBoolean(root, "availableSystemAppsObserved");

        List<AppEntry> installed = parseInstalledList(root.get("installed"));
        List<AvailableSystemApp> availableSystem = parseAvailableSystemList(root.get("availableSystem"));
        LastError lastError = root.containsKey("lastError") && root.get("lastError") != null
                ? parseLastError(root.get("lastError"))
                : null;

        return new Snapshot(
                version,
                pair,
                epoch,
                revision,
                observedAt,
                reunionComplete,
                appInfoComplete,
                removabilityObserved,
                availableSystemAppsObserved,
                installed,
                availableSystem,
                lastError);
    }

    private static boolean utf8Fits(String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        try {
            return bytes.length <= MAX_JSON_BYTES;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String renderJson(
            Snapshot snapshot,
            boolean includeLocalizedNames,
            boolean includeOptionalMetadata,
            boolean includeShortVersion,
            int maxNameJsonBytes) {
        StringBuilder out = new StringBuilder(1024);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"pair\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.pair().toString());
        out.append(",\"epoch\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.epoch().toString());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"observedAt\":").append(snapshot.observedAt());
        out.append(",\"reunionComplete\":").append(snapshot.reunionComplete());
        out.append(",\"appInfoComplete\":").append(snapshot.appInfoComplete());
        out.append(",\"removabilityObserved\":").append(snapshot.removabilityObserved());
        out.append(",\"availableSystemAppsObserved\":").append(snapshot.availableSystemAppsObserved());

        out.append(",\"installed\":[");
        List<AppEntry> installed = snapshot.installed();
        for (int i = 0; i < installed.size(); i++) {
            if (i > 0) out.append(',');
            appendAppEntry(out, installed.get(i),
                    includeLocalizedNames, includeOptionalMetadata, includeShortVersion, maxNameJsonBytes);
        }
        out.append(']');

        out.append(",\"availableSystem\":[");
        List<AvailableSystemApp> available = snapshot.availableSystem();
        for (int i = 0; i < available.size(); i++) {
            if (i > 0) out.append(',');
            appendAvailableSystemApp(out, available.get(i),
                    includeLocalizedNames, includeOptionalMetadata, includeShortVersion, maxNameJsonBytes);
        }
        out.append(']');

        appendLastError(out, snapshot.lastError());
        out.append('}');
        return out.toString();
    }

    private static void appendAppEntry(
            StringBuilder out,
            AppEntry entry,
            boolean includeLocalizedNames,
            boolean includeOptionalMetadata,
            boolean includeShortVersion,
            int maxNameJsonBytes) {
        out.append("{\"bundleId\":");
        BridgeCodecSupport.appendJsonString(out, entry.bundleId());
        out.append(",\"name\":");
        BridgeCodecSupport.appendJsonString(
                out, truncateNameForJsonBytes(entry.name(), entry.bundleId(), maxNameJsonBytes));
        if (includeLocalizedNames && !entry.localizedNames().isEmpty()) {
            out.append(",\"localizedNames\":");
            appendStringMap(out, entry.localizedNames());
        }
        if (includeShortVersion && entry.shortVersion() != null) {
            out.append(",\"shortVersion\":");
            BridgeCodecSupport.appendJsonString(out, entry.shortVersion());
        }
        if (includeOptionalMetadata && entry.bundleVersion() != null) {
            out.append(",\"bundleVersion\":");
            BridgeCodecSupport.appendJsonString(out, entry.bundleVersion());
        }
        out.append(",\"appType\":").append(entry.appType());
        out.append(",\"appMode\":").append(entry.appMode());
        if (includeOptionalMetadata && entry.companionBundleId() != null) {
            out.append(",\"companionBundleId\":");
            BridgeCodecSupport.appendJsonString(out, entry.companionBundleId());
        }
        out.append(",\"removability\":").append(entry.removability());
        out.append(",\"canUninstall\":").append(entry.canUninstall());
        out.append(",\"placeholder\":").append(entry.placeholder());
        out.append(",\"beta\":").append(entry.beta());
        out.append(",\"profileValidated\":").append(entry.profileValidated());
        out.append('}');
    }

    private static void appendAvailableSystemApp(
            StringBuilder out,
            AvailableSystemApp item,
            boolean includeLocalizedNames,
            boolean includeOptionalMetadata,
            boolean includeShortVersion,
            int maxNameJsonBytes) {
        out.append("{\"bundleId\":");
        BridgeCodecSupport.appendJsonString(out, item.bundleId());
        out.append(",\"name\":");
        BridgeCodecSupport.appendJsonString(
                out, truncateNameForJsonBytes(item.name(), item.bundleId(), maxNameJsonBytes));
        if (includeLocalizedNames && !item.localizedNames().isEmpty()) {
            out.append(",\"localizedNames\":");
            appendStringMap(out, item.localizedNames());
        }
        if (includeShortVersion && item.shortVersion() != null) {
            out.append(",\"shortVersion\":");
            BridgeCodecSupport.appendJsonString(out, item.shortVersion());
        }
        if (includeOptionalMetadata && item.bundleVersion() != null) {
            out.append(",\"bundleVersion\":");
            BridgeCodecSupport.appendJsonString(out, item.bundleVersion());
        }
        out.append(",\"appType\":").append(item.appType());
        out.append(",\"appMode\":").append(item.appMode());
        out.append(",\"canReinstall\":").append(item.canReinstall());
        out.append('}');
    }

    private static void appendLastError(StringBuilder out, LastError error) {
        if (error == null) {
            return;
        }
        out.append(",\"lastError\":{");
        boolean first = true;
        if (error.bundleId() != null) {
            out.append("\"bundleId\":");
            BridgeCodecSupport.appendJsonString(out, error.bundleId());
            first = false;
        }
        if (!first) out.append(',');
        out.append("\"action\":");
        BridgeCodecSupport.appendJsonString(out, error.action());
        out.append(",\"code\":").append(error.code());
        out.append(",\"domain\":");
        BridgeCodecSupport.appendJsonString(out, error.domain());
        out.append('}');
    }

    private static String truncateNameForJsonBytes(String name, String bundleId, int maxJsonBytes) {
        if (maxJsonBytes == Integer.MAX_VALUE) {
            return name;
        }
        String truncated = BridgeCodecSupport.truncateCodePointsToJsonBytes(name, maxJsonBytes);
        if (truncated != null) {
            return truncated;
        }
        int fallbackLen = Math.min(bundleId.length(), Math.max(1, maxJsonBytes));
        return bundleId.substring(0, fallbackLen);
    }

    private static List<AppEntry> parseInstalledList(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_INSTALLED) {
            throw new IllegalArgumentException("Invalid installed list");
        }
        List<AppEntry> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> map = BridgeCodecSupport.requireObject(item, "installed entry");
            BridgeCodecSupport.requireAllowedKeys(map, INSTALLED_KEYS, "installed app");
            entries.add(new AppEntry(
                    BridgeCodecSupport.requireString(map, "bundleId"),
                    BridgeCodecSupport.requireString(map, "name"),
                    optionalStringMap(map, "localizedNames"),
                    BridgeCodecSupport.optionalString(map, "shortVersion"),
                    BridgeCodecSupport.optionalString(map, "bundleVersion"),
                    BridgeCodecSupport.requireInt(map, "appType"),
                    BridgeCodecSupport.requireInt(map, "appMode"),
                    BridgeCodecSupport.optionalString(map, "companionBundleId"),
                    BridgeCodecSupport.requireInt(map, "removability"),
                    BridgeCodecSupport.requireBoolean(map, "canUninstall"),
                    BridgeCodecSupport.requireBoolean(map, "placeholder"),
                    BridgeCodecSupport.requireBoolean(map, "beta"),
                    BridgeCodecSupport.requireBoolean(map, "profileValidated")));
        }
        return entries;
    }

    private static List<AvailableSystemApp> parseAvailableSystemList(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_AVAILABLE_SYSTEM) {
            throw new IllegalArgumentException("Invalid availableSystem list");
        }
        List<AvailableSystemApp> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> map = BridgeCodecSupport.requireObject(item, "availableSystem entry");
            BridgeCodecSupport.requireAllowedKeys(map, AVAILABLE_SYSTEM_KEYS, "availableSystem");
            entries.add(new AvailableSystemApp(
                    BridgeCodecSupport.requireString(map, "bundleId"),
                    BridgeCodecSupport.requireString(map, "name"),
                    optionalStringMap(map, "localizedNames"),
                    BridgeCodecSupport.optionalString(map, "shortVersion"),
                    BridgeCodecSupport.optionalString(map, "bundleVersion"),
                    BridgeCodecSupport.requireInt(map, "appType"),
                    BridgeCodecSupport.requireInt(map, "appMode"),
                    BridgeCodecSupport.requireBoolean(map, "canReinstall")));
        }
        return entries;
    }

    private static LastError parseLastError(Object raw) {
        Map<?, ?> map = BridgeCodecSupport.requireObject(raw, "lastError");
        BridgeCodecSupport.requireAllowedKeys(map, LAST_ERROR_KEYS, "lastError");
        return new LastError(
                BridgeCodecSupport.optionalString(map, "bundleId"),
                BridgeCodecSupport.requireString(map, "action"),
                BridgeCodecSupport.requireLong(map, "code"),
                BridgeCodecSupport.requireString(map, "domain"));
    }

    private static String validateOptionalField(String raw, int maxChars, String label) {
        if (raw == null) {
            return null;
        }
        String clean = AppSyncConduitCodec.sanitizeOptional(raw, maxChars);
        if (clean == null) {
            throw new IllegalArgumentException("Blank optional field: " + label);
        }
        return clean;
    }

    private static Map<String, String> optionalStringMap(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return Map.of();
        }
        Object value = map.get(key);
        if (!(value instanceof Map<?, ?> rawMap) || rawMap.size() > MAX_LOCALIZED_NAMES) {
            throw new IllegalArgumentException("Invalid localizedNames map");
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String k) || !(entry.getValue() instanceof String v)) {
                throw new IllegalArgumentException("Invalid localizedNames entry");
            }
            BridgeCodecSupport.rejectIsoControl(k, key);
            BridgeCodecSupport.rejectIsoControl(v, key);
            out.put(k, v);
        }
        return out;
    }

    private static void appendStringMap(StringBuilder out, Map<String, String> map) {
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (!first) out.append(',');
            BridgeCodecSupport.appendJsonString(out, entry.getKey());
            out.append(':');
            BridgeCodecSupport.appendJsonString(out, entry.getValue());
            first = false;
        }
        out.append('}');
    }
}
