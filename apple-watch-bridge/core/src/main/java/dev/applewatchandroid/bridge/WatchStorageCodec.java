package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.BridgeCodecSupport.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded wire protobuf facade and JSON/IPC codec for Phase M2 Watch Storage usage breakdown
 * and safe cache purge ({@code com.apple.private.alloy.systemsettings}, {@code NSSUsage}
 * message types {@code 1..4}).
 *
 * <p>Enforces fail-closed capability invariants: {@code supportsManualPurge} is NEVER
 * inferred from {@code purgeableBytes > 0} (only explicit wire tag 5 on modern
 * {@code NSSUsageRespMsgAppBundle} or tag 4 on legacy {@code NSSUsageRespMsgBundleUsage}),
 * and {@code canPurge} may only be {@code true} when {@code supportsManualPurge} is
 * {@code true}.</p>
 */
final class WatchStorageCodec {
    static final String BRIDGE_PREFIX = "BRIDGE_STORAGE_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_STORAGE_V1:";
    static final int VERSION = 1;

    static final int MAX_JSON_BYTES = 256 * 1024;
    static final int MAX_JSON_NODES = 32_768;
    static final int MAX_PROTO_BYTES = 512 * 1024;
    static final int MAX_PROTO_FIELDS = 16_384;
    static final int MAX_PROTO_DEPTH = 6;
    static final int MAX_PROTO_STRING_BYTES = 4096;
    static final int MAX_PURGE_REQUEST_BYTES = 512;
    static final int MAX_PURGE_ERROR_BYTES = 32 * 1024;
    static final int MAX_PURGE_ERROR_OBJECTS = 2048;

    static final int MAX_APPS = 512;
    static final int MAX_CATEGORIES = 32;

    static final long MAX_SAFE_JSON_INT = BridgeCodecSupport.MAX_SAFE_JSON_INT;
    static final long MAX_EPOCH_MS = BridgeCodecSupport.MAX_EPOCH_MS;

    static final int MAX_NAME_CHARS = AppSyncConduitCodec.MAX_DISPLAY_NAME_CHARS;
    static final int MAX_CATEGORY_ID_CHARS = 128;
    static final int MAX_VERSION_CHARS = AppSyncConduitCodec.MAX_VERSION_CHARS;
    static final int MAX_VENDOR_CHARS = 128;
    static final int MAX_ERROR_DOMAIN_CHARS = AppSyncConduitCodec.MAX_ERROR_DOMAIN_CHARS;

    static final String DEFAULT_ERROR_DOMAIN = "NSSErrorDomain";
    static final long DEFAULT_ERROR_CODE = 2L;

    static final String COMMAND_REFRESH = "REQUEST_WATCH_STORAGE";
    static final String COMMAND_PURGE_PREFIX = "PURGE_WATCH_STORAGE_CACHE:";

    private static final int[] STAGE2_NAME_JSON_BYTE_CAPS = {96, 48, 24, 12, 4, 1};

    private static final Set<String> ROOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAt",
            "capacityBytes",
            "usedBytes",
            "availableBytes",
            "usageTimeSeconds",
            "standbyTimeSeconds",
            "trusted",
            "partiallyCharged",
            "categories",
            "apps",
            "lastPurgeError");

    private static final Set<String> CATEGORY_KEYS = Set.of(
            "id",
            "name",
            "fixedBytes",
            "docsAndDataBytes",
            "purgeableBytes");

    private static final Set<String> APP_KEYS = Set.of(
            "bundleId",
            "name",
            "bundleVersion",
            "vendor",
            "fixedBytes",
            "docsAndDataBytes",
            "purgeableBytes",
            "supportsManualPurge",
            "canPurge");

    private static final Set<String> LAST_PURGE_ERROR_KEYS = Set.of(
            "bundleId",
            "code",
            "domain");

    record CategoryEntry(
            String id,
            String name,
            long fixedBytes,
            long docsAndDataBytes,
            long purgeableBytes) {
        CategoryEntry {
            String cleanId = AppSyncConduitCodec.sanitizeOptional(id, MAX_CATEGORY_ID_CHARS);
            if (cleanId == null) {
                throw new IllegalArgumentException("Missing storage category identifier");
            }
            id = cleanId;
            String cleanName = AppSyncConduitCodec.sanitizeOptional(name, MAX_NAME_CHARS);
            if (cleanName == null) {
                throw new IllegalArgumentException("Missing storage category display name");
            }
            name = cleanName;
            requireSafeByteCount(fixedBytes, "fixedBytes");
            requireSafeByteCount(docsAndDataBytes, "docsAndDataBytes");
            requireSafeByteCount(purgeableBytes, "purgeableBytes");
        }

        long totalBytes() {
            return satAdd(satAdd(fixedBytes, docsAndDataBytes), purgeableBytes);
        }

        @Override
        public String toString() {
            return "CategoryEntry[redacted]";
        }
    }

    record AppUsageEntry(
            String bundleId,
            String name,
            String bundleVersion,
            String vendor,
            long fixedBytes,
            long docsAndDataBytes,
            long purgeableBytes,
            boolean supportsManualPurge,
            boolean canPurge) {
        AppUsageEntry {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid storage app bundle identifier");
            }
            String cleanName = AppSyncConduitCodec.sanitizeOptional(name, MAX_NAME_CHARS);
            if (cleanName == null) {
                throw new IllegalArgumentException("Missing storage app display name");
            }
            name = cleanName;
            bundleVersion = validateOptionalField(bundleVersion, MAX_VERSION_CHARS, "bundleVersion");
            vendor = validateOptionalField(vendor, MAX_VENDOR_CHARS, "vendor");
            requireSafeByteCount(fixedBytes, "fixedBytes");
            requireSafeByteCount(docsAndDataBytes, "docsAndDataBytes");
            requireSafeByteCount(purgeableBytes, "purgeableBytes");
            if (canPurge && !supportsManualPurge) {
                throw new IllegalArgumentException("Non-purgeable app cannot set canPurge");
            }
        }

        long userTotalBytes() {
            return satAdd(fixedBytes, docsAndDataBytes);
        }

        long totalBytes() {
            return satAdd(satAdd(fixedBytes, docsAndDataBytes), purgeableBytes);
        }

        AppUsageEntry asOfflineReadOnly() {
            if (!canPurge) {
                return this;
            }
            return new AppUsageEntry(
                    bundleId,
                    name,
                    bundleVersion,
                    vendor,
                    fixedBytes,
                    docsAndDataBytes,
                    purgeableBytes,
                    supportsManualPurge,
                    false);
        }

        @Override
        public String toString() {
            return "AppUsageEntry[redacted]";
        }
    }

    record PurgeError(String bundleId, long code, String domain) {
        PurgeError {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid lastPurgeError bundleId");
            }
            if (code < -MAX_SAFE_JSON_INT || code > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("lastPurgeError code exceeds safe JSON integer range");
            }
            String cleanDomain = AppSyncConduitCodec.sanitizeOptional(domain, MAX_ERROR_DOMAIN_CHARS);
            if (cleanDomain == null) {
                throw new IllegalArgumentException("Missing lastPurgeError domain");
            }
            domain = cleanDomain;
        }

        @Override
        public String toString() {
            return "PurgeError[code=" + code + "]";
        }
    }

    record UsageResponse(
            long capacityBytes,
            long usedBytes,
            long availableBytes,
            Long usageTimeSeconds,
            Long standbyTimeSeconds,
            boolean trusted,
            boolean partiallyCharged,
            List<CategoryEntry> categories,
            List<AppUsageEntry> apps) {
        UsageResponse {
            requireSafeByteCount(capacityBytes, "capacityBytes");
            requireSafeByteCount(usedBytes, "usedBytes");
            requireSafeByteCount(availableBytes, "availableBytes");
            if (usageTimeSeconds != null) {
                requireSafeByteCount(usageTimeSeconds, "usageTimeSeconds");
            }
            if (standbyTimeSeconds != null) {
                requireSafeByteCount(standbyTimeSeconds, "standbyTimeSeconds");
            }
            Objects.requireNonNull(categories, "Missing categories");
            Objects.requireNonNull(apps, "Missing apps");
            if (categories.size() > MAX_CATEGORIES || apps.size() > MAX_APPS) {
                throw new IllegalArgumentException("UsageResponse list exceeds bound");
            }
            categories = List.copyOf(categories);
            apps = List.copyOf(apps);
        }

        @Override
        public String toString() {
            return "UsageResponse[capacity=" + capacityBytes
                    + ", used=" + usedBytes
                    + ", available=" + availableBytes
                    + ", categories=" + categories.size()
                    + ", apps=" + apps.size() + "]";
        }
    }

    record PurgeBundleResponse(boolean succeeded, String errorDomain, long errorCode) {
        PurgeBundleResponse {
            if (succeeded) {
                errorDomain = null;
                errorCode = 0L;
            } else {
                String clean = AppSyncConduitCodec.sanitizeOptional(errorDomain, MAX_ERROR_DOMAIN_CHARS);
                errorDomain = clean != null ? clean : DEFAULT_ERROR_DOMAIN;
                errorCode = clampSafeSignedInt(errorCode);
            }
        }

        boolean hasError() {
            return !succeeded;
        }

        PurgeError toPurgeError(String bundleId) {
            return succeeded ? null : new PurgeError(bundleId, errorCode, errorDomain);
        }

        @Override
        public String toString() {
            return "PurgeBundleResponse[succeeded=" + succeeded
                    + (succeeded ? "" : ", code=" + errorCode) + "]";
        }
    }

    record Snapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            long capacityBytes,
            long usedBytes,
            long availableBytes,
            Long usageTimeSeconds,
            Long standbyTimeSeconds,
            boolean trusted,
            boolean partiallyCharged,
            List<CategoryEntry> categories,
            List<AppUsageEntry> apps,
            PurgeError lastPurgeError) {
        Snapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch storage snapshot version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid storage snapshot revision");
            }
            if (observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid storage snapshot observedAt");
            }
            requireSafeByteCount(capacityBytes, "capacityBytes");
            requireSafeByteCount(usedBytes, "usedBytes");
            requireSafeByteCount(availableBytes, "availableBytes");
            if (usageTimeSeconds != null) {
                requireSafeByteCount(usageTimeSeconds, "usageTimeSeconds");
            }
            if (standbyTimeSeconds != null) {
                requireSafeByteCount(standbyTimeSeconds, "standbyTimeSeconds");
            }
            Objects.requireNonNull(categories, "Missing categories");
            Objects.requireNonNull(apps, "Missing apps");
            if (categories.size() > MAX_CATEGORIES || apps.size() > MAX_APPS) {
                throw new IllegalArgumentException("Watch storage list exceeds bound");
            }
            categories = List.copyOf(categories);
            apps = List.copyOf(apps);

            Set<String> categoryIds = new HashSet<>(categories.size() * 2);
            for (CategoryEntry category : categories) {
                Objects.requireNonNull(category, "Null storage category entry");
                if (!categoryIds.add(category.id())) {
                    throw new IllegalArgumentException("Duplicate storage category identifier");
                }
            }
            Set<String> appIds = new HashSet<>(apps.size() * 2);
            for (AppUsageEntry app : apps) {
                Objects.requireNonNull(app, "Null storage app entry");
                if (!appIds.add(app.bundleId())) {
                    throw new IllegalArgumentException("Duplicate storage app bundle identifier");
                }
                if (app.canPurge() && !app.supportsManualPurge()) {
                    throw new IllegalArgumentException("Non-purgeable app cannot set canPurge");
                }
            }
        }

        boolean canPurge(String bundleId) {
            if (!AppSyncConduitCodec.validBundleId(bundleId)) {
                return false;
            }
            for (AppUsageEntry app : apps) {
                if (bundleId.equals(app.bundleId())) {
                    return app.canPurge() && app.supportsManualPurge();
                }
            }
            return false;
        }

        Snapshot asOfflineReadOnly() {
            List<AppUsageEntry> readOnlyApps = new ArrayList<>(apps.size());
            for (AppUsageEntry app : apps) {
                readOnlyApps.add(app.asOfflineReadOnly());
            }
            return new Snapshot(
                    version,
                    pair,
                    epoch,
                    revision,
                    observedAt,
                    capacityBytes,
                    usedBytes,
                    availableBytes,
                    usageTimeSeconds,
                    standbyTimeSeconds,
                    trusted,
                    partiallyCharged,
                    categories,
                    readOnlyApps,
                    lastPurgeError);
        }

        @Override
        public String toString() {
            return "WatchStorageSnapshot[rev=" + revision
                    + ", capacity=" + capacityBytes
                    + ", used=" + usedBytes
                    + ", available=" + availableBytes
                    + ", categories=" + categories.size()
                    + ", apps=" + apps.size() + "]";
        }
    }

    private WatchStorageCodec() {
    }

    static boolean isCommand(String command) {
        if (command == null || command.isEmpty()) {
            return false;
        }
        if (COMMAND_REFRESH.equals(command)) {
            return true;
        }
        if (command.startsWith(COMMAND_PURGE_PREFIX)) {
            return AppSyncConduitCodec.validBundleId(command.substring(COMMAND_PURGE_PREFIX.length()));
        }
        return false;
    }

    static String purgeCommand(String bundleId) {
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid Watch storage purge bundle identifier");
        }
        return COMMAND_PURGE_PREFIX + bundleId;
    }

    static String parsePurgeBundleId(String command) {
        if (command == null || !command.startsWith(COMMAND_PURGE_PREFIX)) {
            throw new IllegalArgumentException("Not a Watch storage purge command");
        }
        String bundleId = command.substring(COMMAND_PURGE_PREFIX.length());
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid Watch storage purge bundle identifier");
        }
        return bundleId;
    }

    static long clampUnsignedBytes(long raw) {
        return Long.compareUnsigned(raw, MAX_SAFE_JSON_INT) > 0 ? MAX_SAFE_JSON_INT : raw;
    }

    static long clampSafeSignedInt(long value) {
        if (value < -MAX_SAFE_JSON_INT) {
            return -MAX_SAFE_JSON_INT;
        }
        if (value > MAX_SAFE_JSON_INT) {
            return MAX_SAFE_JSON_INT;
        }
        return value;
    }

    static long satAdd(long a, long b) {
        long safeA = a <= 0L ? 0L : Math.min(a, MAX_SAFE_JSON_INT);
        long safeB = b <= 0L ? 0L : Math.min(b, MAX_SAFE_JSON_INT);
        long sum = safeA + safeB;
        return sum > MAX_SAFE_JSON_INT ? MAX_SAFE_JSON_INT : sum;
    }

    // --- NSSUsage protobuf delegates ---

    static byte[] encodePurgeBundleRequest(String bundleId) {
        return WatchStorageProtoCodec.encodePurgeBundleRequest(bundleId);
    }

    static String decodePurgeBundleRequest(byte[] payload) {
        return WatchStorageProtoCodec.decodePurgeBundleRequest(payload);
    }

    static PurgeBundleResponse decodePurgeBundleResponse(byte[] payload) {
        return WatchStorageProtoCodec.decodePurgeBundleResponse(payload);
    }

    static UsageResponse decodeUsageResponse(byte[] payload) {
        return WatchStorageProtoCodec.decodeUsageResponse(payload);
    }

    // --- JSON snapshot encode/decode ---

    static String encodeJson(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Watch storage snapshot");
        }
        // Stage 0: full fields.
        String candidate = renderJson(snapshot, true, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 1: drop vendor + bundleVersion.
        candidate = renderJson(snapshot, false, Integer.MAX_VALUE);
        if (utf8Fits(candidate)) {
            return candidate;
        }
        // Stage 2: progressively truncate rendered app/category names within UTF-8 JSON byte budget.
        for (int maxNameJsonBytes : STAGE2_NAME_JSON_BYTE_CAPS) {
            candidate = renderJson(snapshot, false, maxNameJsonBytes);
            if (utf8Fits(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Watch storage JSON exceeds 256 KiB bound");
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        byte[] bytes = encodeJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_JSON_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            throw new IllegalArgumentException("Watch storage JSON exceeds 256 KiB bound");
        }
        return bytes;
    }

    static Snapshot decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing Watch storage JSON");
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
            throw new IllegalArgumentException("Invalid Watch storage JSON length");
        }
        Object decoded = BoundedJson.decode(raw, MAX_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("Watch storage root must be an object");
        }
        requireAllowedKeys(root, ROOT_KEYS, "Watch storage");
        int version = requireInt(root, "version");
        UUID pair = requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = requireLowercaseCanonicalUuid(root, "epoch");
        long revision = requireLong(root, "revision");
        long observedAt = requireLong(root, "observedAt");
        long capacityBytes = requireLong(root, "capacityBytes");
        long usedBytes = requireLong(root, "usedBytes");
        long availableBytes = requireLong(root, "availableBytes");
        Long usageTimeSeconds = optionalLong(root, "usageTimeSeconds");
        Long standbyTimeSeconds = optionalLong(root, "standbyTimeSeconds");
        boolean trusted = requireBoolean(root, "trusted");
        boolean partiallyCharged = requireBoolean(root, "partiallyCharged");
        List<CategoryEntry> categories = parseCategoryList(root.get("categories"));
        List<AppUsageEntry> apps = parseAppList(root.get("apps"));
        PurgeError lastPurgeError = root.containsKey("lastPurgeError") && root.get("lastPurgeError") != null
                ? parsePurgeError(root.get("lastPurgeError"))
                : null;

        return new Snapshot(
                version,
                pair,
                epoch,
                revision,
                observedAt,
                capacityBytes,
                usedBytes,
                availableBytes,
                usageTimeSeconds,
                standbyTimeSeconds,
                trusted,
                partiallyCharged,
                categories,
                apps,
                lastPurgeError);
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
            boolean includeOptionalMetadata,
            int maxNameJsonBytes) {
        StringBuilder out = new StringBuilder(1024);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"pair\":");
        appendJsonString(out, snapshot.pair().toString());
        out.append(",\"epoch\":");
        appendJsonString(out, snapshot.epoch().toString());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"observedAt\":").append(snapshot.observedAt());
        out.append(",\"capacityBytes\":").append(snapshot.capacityBytes());
        out.append(",\"usedBytes\":").append(snapshot.usedBytes());
        out.append(",\"availableBytes\":").append(snapshot.availableBytes());
        if (snapshot.usageTimeSeconds() != null) {
            out.append(",\"usageTimeSeconds\":").append(snapshot.usageTimeSeconds());
        }
        if (snapshot.standbyTimeSeconds() != null) {
            out.append(",\"standbyTimeSeconds\":").append(snapshot.standbyTimeSeconds());
        }
        out.append(",\"trusted\":").append(snapshot.trusted());
        out.append(",\"partiallyCharged\":").append(snapshot.partiallyCharged());

        out.append(",\"categories\":[");
        List<CategoryEntry> categories = snapshot.categories();
        for (int i = 0; i < categories.size(); i++) {
            if (i > 0) out.append(',');
            CategoryEntry cat = categories.get(i);
            out.append("{\"id\":");
            appendJsonString(out, cat.id());
            out.append(",\"name\":");
            appendJsonString(out, truncateNameForJsonBytes(cat.name(), cat.id(), maxNameJsonBytes));
            out.append(",\"fixedBytes\":").append(cat.fixedBytes());
            out.append(",\"docsAndDataBytes\":").append(cat.docsAndDataBytes());
            out.append(",\"purgeableBytes\":").append(cat.purgeableBytes());
            out.append('}');
        }
        out.append(']');

        out.append(",\"apps\":[");
        List<AppUsageEntry> apps = snapshot.apps();
        for (int i = 0; i < apps.size(); i++) {
            if (i > 0) out.append(',');
            AppUsageEntry app = apps.get(i);
            out.append("{\"bundleId\":");
            appendJsonString(out, app.bundleId());
            out.append(",\"name\":");
            appendJsonString(out, truncateNameForJsonBytes(app.name(), app.bundleId(), maxNameJsonBytes));
            if (includeOptionalMetadata && app.bundleVersion() != null) {
                out.append(",\"bundleVersion\":");
                appendJsonString(out, app.bundleVersion());
            }
            if (includeOptionalMetadata && app.vendor() != null) {
                out.append(",\"vendor\":");
                appendJsonString(out, app.vendor());
            }
            out.append(",\"fixedBytes\":").append(app.fixedBytes());
            out.append(",\"docsAndDataBytes\":").append(app.docsAndDataBytes());
            out.append(",\"purgeableBytes\":").append(app.purgeableBytes());
            out.append(",\"supportsManualPurge\":").append(app.supportsManualPurge());
            out.append(",\"canPurge\":").append(app.canPurge());
            out.append('}');
        }
        out.append(']');

        PurgeError error = snapshot.lastPurgeError();
        if (error != null) {
            out.append(",\"lastPurgeError\":{\"bundleId\":");
            appendJsonString(out, error.bundleId());
            out.append(",\"code\":").append(error.code());
            out.append(",\"domain\":");
            appendJsonString(out, error.domain());
            out.append('}');
        }
        out.append('}');
        return out.toString();
    }

    static String truncateNameForJsonBytes(String name, String fallbackId, int maxJsonBytes) {
        if (maxJsonBytes == Integer.MAX_VALUE) {
            return name;
        }
        String primary = truncateCodePointsToJsonBytes(name, maxJsonBytes);
        if (primary != null) {
            return primary;
        }
        String fallback = truncateCodePointsToJsonBytes(fallbackId, maxJsonBytes);
        return fallback != null ? fallback : "-";
    }

    private static List<CategoryEntry> parseCategoryList(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_CATEGORIES) {
            throw new IllegalArgumentException("Invalid categories list");
        }
        List<CategoryEntry> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> map = requireObject(item, "category entry");
            requireAllowedKeys(map, CATEGORY_KEYS, "category");
            String rawId = requireString(map, "id");
            if (rawId.isEmpty() || rawId.length() > MAX_CATEGORY_ID_CHARS) {
                throw new IllegalArgumentException("Invalid category id length");
            }
            String cleanId = AppSyncConduitCodec.sanitizeOptional(rawId, MAX_CATEGORY_ID_CHARS);
            if (cleanId == null || !cleanId.equals(rawId)) {
                throw new IllegalArgumentException("Invalid untrimmed or malformed category id");
            }
            entries.add(new CategoryEntry(
                    rawId,
                    requireString(map, "name"),
                    requireLong(map, "fixedBytes"),
                    requireLong(map, "docsAndDataBytes"),
                    requireLong(map, "purgeableBytes")));
        }
        return entries;
    }

    private static List<AppUsageEntry> parseAppList(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_APPS) {
            throw new IllegalArgumentException("Invalid apps list");
        }
        List<AppUsageEntry> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<?, ?> map = requireObject(item, "app usage entry");
            requireAllowedKeys(map, APP_KEYS, "app usage");
            entries.add(new AppUsageEntry(
                    requireString(map, "bundleId"),
                    requireString(map, "name"),
                    optionalString(map, "bundleVersion"),
                    optionalString(map, "vendor"),
                    requireLong(map, "fixedBytes"),
                    requireLong(map, "docsAndDataBytes"),
                    requireLong(map, "purgeableBytes"),
                    requireBoolean(map, "supportsManualPurge"),
                    requireBoolean(map, "canPurge")));
        }
        return entries;
    }

    private static PurgeError parsePurgeError(Object raw) {
        Map<?, ?> map = requireObject(raw, "lastPurgeError");
        requireAllowedKeys(map, LAST_PURGE_ERROR_KEYS, "lastPurgeError");
        return new PurgeError(
                requireString(map, "bundleId"),
                requireLong(map, "code"),
                requireString(map, "domain"));
    }

    private static void requireSafeByteCount(long value, String label) {
        if (value < 0L || value > MAX_SAFE_JSON_INT) {
            throw new IllegalArgumentException("Invalid byte count: " + label);
        }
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
}
