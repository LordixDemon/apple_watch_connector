package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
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
 * Bounded wire protobuf and JSON/IPC codec for Phase M2 Watch Storage usage breakdown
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
    private static final int MAX_RAW_MERGE_BUNDLES = 2048;
    private static final int MAX_RAW_MERGE_CATEGORIES = 256;

    static final long MAX_SAFE_JSON_INT = 9_007_199_254_740_992L;
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;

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

    /** Encodes {@code NSSUsagePurgeBundleReqMsg} (tag 1: {@code bundleIdentifier}). */
    static byte[] encodePurgeBundleRequest(String bundleId) {
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid NSS purge bundle identifier");
        }
        byte[] idBytes = bundleId.getBytes(StandardCharsets.UTF_8);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(idBytes.length + 4);
            out.write(0x0A); // field 1, wire type 2
            writeVarint(out, idBytes.length);
            out.write(idBytes, 0, idBytes.length);
            return out.toByteArray();
        } finally {
            Arrays.fill(idBytes, (byte) 0);
        }
    }

    /**
     * Strictly validates {@code NSSUsagePurgeBundleReqMsg}: exact single field tag 1
     * carrying a valid {@code bundleId}, rejecting extra, duplicate, or trailing fields.
     */
    static String decodePurgeBundleRequest(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PURGE_REQUEST_BYTES) {
            throw new IllegalArgumentException("Invalid NSS purge request size");
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PURGE_REQUEST_BYTES, 4, 2);
        String bundleId = null;
        while (reader.hasNext()) {
            int tag = reader.tag();
            if (tag != 10 || bundleId != null) {
                throw new IllegalArgumentException("Invalid or duplicate NSS purge request field");
            }
            bundleId = reader.utf8String(255);
        }
        if (bundleId == null || !AppSyncConduitCodec.validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid NSS purge bundle identifier");
        }
        return bundleId;
    }

    /**
     * Decodes {@code NSSUsagePurgeBundleRespMsg} (type 4).
     *
     * <p>An empty 0-byte payload or absent tag 1 indicates purge success. Present tag 1
     * bytes ({@code <= 32 KiB}) indicate purge failure and are safely parsed as a bounded
     * {@code NSKeyedArchiver} {@code NSError}, falling back to {@code (NSSErrorDomain, 2)}.</p>
     */
    static PurgeBundleResponse decodePurgeBundleResponse(byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid NSS purge response size");
        }
        if (payload.length == 0) {
            return new PurgeBundleResponse(true, null, 0L);
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        boolean sawError = false;
        byte[] errorBytes = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                if (field == 1) {
                    if ((tag & 7) != 2 || sawError) {
                        throw new IllegalArgumentException("Invalid or duplicate NSS purge response error field");
                    }
                    sawError = true;
                    errorBytes = reader.bytes(MAX_PURGE_ERROR_BYTES);
                } else {
                    reader.skip(tag);
                }
            }
            if (!sawError) {
                return new PurgeBundleResponse(true, null, 0L);
            }
            return extractArchivedNsError(errorBytes);
        } finally {
            if (errorBytes != null) {
                Arrays.fill(errorBytes, (byte) 0);
            }
        }
    }

    /** Decodes {@code NSSUsageRespMsg} (type 2, tags 1..28) with strict bounds and bundle deduplication. */
    static UsageResponse decodeUsageResponse(byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid NSS usage response size");
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        long usedBytes = 0L;
        long availableBytes = 0L;
        long capacityBytes = 0L;
        boolean hasCapacity = false;
        Long usageTimeSeconds = null;
        Long standbyTimeSeconds = null;
        boolean trusted = false;
        boolean partiallyCharged = false;

        List<RawBundle> modernBundles = new ArrayList<>();
        List<RawBundle> legacyBundles = new ArrayList<>();
        LinkedHashMap<String, MergedCategory> mergedCategories = new LinkedHashMap<>();

        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wireType, 0);
                    usedBytes = clampUnsignedBytes(reader.varint());
                }
                case 2 -> {
                    requireWireType(wireType, 0);
                    availableBytes = clampUnsignedBytes(reader.varint());
                }
                case 3 -> {
                    requireWireType(wireType, 5);
                    usageTimeSeconds = parseOptionalDurationSeconds(reader.fixed32Float());
                }
                case 4 -> {
                    requireWireType(wireType, 5);
                    standbyTimeSeconds = parseOptionalDurationSeconds(reader.fixed32Float());
                }
                case 5 -> {
                    requireWireType(wireType, 0);
                    trusted = reader.bool();
                }
                case 6 -> {
                    requireWireType(wireType, 0);
                    partiallyCharged = reader.bool();
                }
                case 7 -> {
                    requireWireType(wireType, 2);
                    RawBundle legacyApp = decodeLegacyAppUsage(reader.message());
                    if (legacyApp != null && legacyBundles.size() < MAX_RAW_MERGE_BUNDLES) {
                        legacyBundles.add(legacyApp);
                    }
                }
                case 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21 -> {
                    requireWireType(wireType, 0);
                    reader.varint();
                }
                case 22 -> {
                    requireWireType(wireType, 2);
                    RawBundle legacyBundle = decodeLegacyBundleUsage(reader.message());
                    if (legacyBundle != null && legacyBundles.size() < MAX_RAW_MERGE_BUNDLES) {
                        legacyBundles.add(legacyBundle);
                    }
                }
                case 23, 24, 25 -> {
                    requireWireType(wireType, 2);
                    reader.skip(tag);
                }
                case 26 -> {
                    requireWireType(wireType, 2);
                    RawBundle modernApp = decodeModernAppBundle(reader.message());
                    if (modernApp != null && modernBundles.size() < MAX_RAW_MERGE_BUNDLES) {
                        modernBundles.add(modernApp);
                    }
                }
                case 27 -> {
                    requireWireType(wireType, 2);
                    decodeModernSizeCategory(reader.message(), mergedCategories);
                }
                case 28 -> {
                    requireWireType(wireType, 0);
                    hasCapacity = true;
                    capacityBytes = clampUnsignedBytes(reader.varint());
                }
                default -> reader.skip(tag);
            }
        }

        if (!hasCapacity) {
            capacityBytes = satAdd(usedBytes, availableBytes);
        }

        List<CategoryEntry> categories = new ArrayList<>(Math.min(mergedCategories.size(), MAX_CATEGORIES));
        for (MergedCategory cat : mergedCategories.values()) {
            if (categories.size() >= MAX_CATEGORIES) {
                break;
            }
            String displayName = cat.name != null ? cat.name : cat.id;
            categories.add(new CategoryEntry(
                    cat.id,
                    displayName,
                    cat.fixedBytes,
                    cat.docsAndDataBytes,
                    cat.purgeableBytes));
        }

        List<RawBundle> chosenBundles = !modernBundles.isEmpty() ? modernBundles : legacyBundles;
        LinkedHashMap<String, MergedBundle> deduped = new LinkedHashMap<>();
        for (RawBundle raw : chosenBundles) {
            MergedBundle merged = deduped.get(raw.bundleId);
            if (merged == null) {
                if (deduped.size() >= MAX_RAW_MERGE_BUNDLES) {
                    continue;
                }
                merged = new MergedBundle(raw.bundleId);
                deduped.put(raw.bundleId, merged);
            }
            if (merged.name == null && raw.name != null) {
                merged.name = raw.name;
            }
            if (merged.bundleVersion == null && raw.bundleVersion != null) {
                merged.bundleVersion = raw.bundleVersion;
            }
            if (merged.vendor == null && raw.vendor != null) {
                merged.vendor = raw.vendor;
            }
            merged.fixedBytes = satAdd(merged.fixedBytes, raw.fixedBytes);
            merged.docsAndDataBytes = satAdd(merged.docsAndDataBytes, raw.docsAndDataBytes);
            merged.purgeableBytes = satAdd(merged.purgeableBytes, raw.purgeableBytes);
            // NEVER infer supportsManualPurge from purgeableBytes > 0.
            merged.supportsManualPurge = merged.supportsManualPurge || raw.supportsManualPurge;
        }

        List<AppUsageEntry> apps = new ArrayList<>(deduped.size());
        for (MergedBundle merged : deduped.values()) {
            String displayName = merged.name != null ? merged.name : merged.bundleId;
            apps.add(new AppUsageEntry(
                    merged.bundleId,
                    displayName,
                    merged.bundleVersion,
                    merged.vendor,
                    merged.fixedBytes,
                    merged.docsAndDataBytes,
                    merged.purgeableBytes,
                    merged.supportsManualPurge,
                    merged.supportsManualPurge));
        }
        apps.sort((a, b) -> {
            int cmp = Long.compare(b.totalBytes(), a.totalBytes());
            return cmp != 0 ? cmp : a.bundleId().compareTo(b.bundleId());
        });
        if (apps.size() > MAX_APPS) {
            apps = new ArrayList<>(apps.subList(0, MAX_APPS));
        }

        return new UsageResponse(
                capacityBytes,
                usedBytes,
                availableBytes,
                usageTimeSeconds,
                standbyTimeSeconds,
                trusted,
                partiallyCharged,
                categories,
                apps);
    }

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
        for (Object key : root.keySet()) {
            if (!(key instanceof String name) || !ROOT_KEYS.contains(name)) {
                throw new IllegalArgumentException("Unexpected Watch storage field");
            }
        }
        int version = requireInt(root, "version");
        UUID pair = requireCanonicalUuid(root, "pair");
        UUID epoch = requireCanonicalUuid(root, "epoch");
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

    private static final class RawBundle {
        final String bundleId;
        final String name;
        final String bundleVersion;
        final String vendor;
        final long fixedBytes;
        final long docsAndDataBytes;
        final long purgeableBytes;
        final boolean supportsManualPurge;

        RawBundle(
                String bundleId,
                String name,
                String bundleVersion,
                String vendor,
                long fixedBytes,
                long docsAndDataBytes,
                long purgeableBytes,
                boolean supportsManualPurge) {
            this.bundleId = bundleId;
            this.name = name;
            this.bundleVersion = bundleVersion;
            this.vendor = vendor;
            this.fixedBytes = fixedBytes;
            this.docsAndDataBytes = docsAndDataBytes;
            this.purgeableBytes = purgeableBytes;
            this.supportsManualPurge = supportsManualPurge;
        }
    }

    private static final class MergedBundle {
        final String bundleId;
        String name;
        String bundleVersion;
        String vendor;
        long fixedBytes;
        long docsAndDataBytes;
        long purgeableBytes;
        boolean supportsManualPurge;

        MergedBundle(String bundleId) {
            this.bundleId = bundleId;
        }
    }

    private static final class MergedCategory {
        final String id;
        String name;
        long fixedBytes;
        long docsAndDataBytes;
        long purgeableBytes;

        MergedCategory(String id) {
            this.id = id;
        }
    }

    private static RawBundle decodeModernAppBundle(ProtoReader reader) {
        String name = null;
        String bundleId = null;
        String bundleVersion = null;
        String vendor = null;
        boolean supportsManualPurge = false;
        long[] size = new long[3];
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wireType, 2);
                    name = AppSyncConduitCodec.sanitizeOptional(reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
                }
                case 2 -> {
                    requireWireType(wireType, 2);
                    bundleId = reader.utf8String(MAX_PROTO_STRING_BYTES);
                }
                case 3 -> {
                    requireWireType(wireType, 2);
                    bundleVersion = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_VERSION_CHARS);
                }
                case 4 -> {
                    requireWireType(wireType, 2);
                    vendor = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_VENDOR_CHARS);
                }
                case 5 -> {
                    requireWireType(wireType, 0);
                    supportsManualPurge = reader.bool();
                }
                case 6 -> {
                    requireWireType(wireType, 2);
                    decodeUsageSize(reader.message(), size);
                }
                default -> reader.skip(tag);
            }
        }
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            return null;
        }
        return new RawBundle(bundleId, name, bundleVersion, vendor, size[0], size[1], size[2], supportsManualPurge);
    }

    private static void decodeModernSizeCategory(
            ProtoReader reader,
            LinkedHashMap<String, MergedCategory> categories) {
        String name = null;
        String categoryId = null;
        long[] size = new long[3];
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wireType, 2);
                    name = AppSyncConduitCodec.sanitizeOptional(reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
                }
                case 2 -> {
                    requireWireType(wireType, 2);
                    categoryId = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_CATEGORY_ID_CHARS);
                }
                case 3 -> {
                    requireWireType(wireType, 2);
                    decodeUsageSize(reader.message(), size);
                }
                default -> reader.skip(tag);
            }
        }
        if (categoryId == null) {
            return;
        }
        MergedCategory merged = categories.get(categoryId);
        if (merged == null) {
            if (categories.size() >= MAX_RAW_MERGE_CATEGORIES) {
                return;
            }
            merged = new MergedCategory(categoryId);
            categories.put(categoryId, merged);
        }
        if (merged.name == null && name != null) {
            merged.name = name;
        }
        merged.fixedBytes = satAdd(merged.fixedBytes, size[0]);
        merged.docsAndDataBytes = satAdd(merged.docsAndDataBytes, size[1]);
        merged.purgeableBytes = satAdd(merged.purgeableBytes, size[2]);
    }

    private static RawBundle decodeLegacyBundleUsage(ProtoReader reader) {
        String name = null;
        String bundleId = null;
        long totalUsageBytes = 0L;
        boolean purgeable = false;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wireType, 2);
                    name = AppSyncConduitCodec.sanitizeOptional(reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
                }
                case 2 -> {
                    requireWireType(wireType, 2);
                    bundleId = reader.utf8String(MAX_PROTO_STRING_BYTES);
                }
                case 3 -> {
                    requireWireType(wireType, 2);
                    totalUsageBytes = satAdd(totalUsageBytes, decodeLegacyBundleCategoryBytes(reader.message()));
                }
                case 4 -> {
                    requireWireType(wireType, 0);
                    purgeable = reader.bool();
                }
                default -> reader.skip(tag);
            }
        }
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            return null;
        }
        return new RawBundle(bundleId, name, null, null, 0L, totalUsageBytes, 0L, purgeable);
    }

    private static long decodeLegacyBundleCategoryBytes(ProtoReader reader) {
        long usageBytes = 0L;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            if (field == 1) {
                requireWireType(wireType, 2);
                reader.skip(tag);
            } else if (field == 2) {
                requireWireType(wireType, 0);
                usageBytes = clampUnsignedBytes(reader.varint());
            } else {
                reader.skip(tag);
            }
        }
        return usageBytes;
    }

    private static RawBundle decodeLegacyAppUsage(ProtoReader reader) {
        String name = null;
        String bundleId = null;
        String bundleVersion = null;
        long staticBytes = 0L;
        long dynamicBytes = 0L;
        long sharedBytes = 0L;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wireType, 2);
                    name = AppSyncConduitCodec.sanitizeOptional(reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
                }
                case 2 -> {
                    requireWireType(wireType, 2);
                    bundleId = reader.utf8String(MAX_PROTO_STRING_BYTES);
                }
                case 3 -> {
                    requireWireType(wireType, 2);
                    bundleVersion = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_VERSION_CHARS);
                }
                case 4 -> {
                    requireWireType(wireType, 0);
                    staticBytes = clampUnsignedBytes(reader.varint());
                }
                case 5 -> {
                    requireWireType(wireType, 0);
                    dynamicBytes = clampUnsignedBytes(reader.varint());
                }
                case 6 -> {
                    requireWireType(wireType, 0);
                    sharedBytes = clampUnsignedBytes(reader.varint());
                }
                default -> reader.skip(tag);
            }
        }
        if (!AppSyncConduitCodec.validBundleId(bundleId)) {
            return null;
        }
        return new RawBundle(
                bundleId,
                name,
                bundleVersion,
                null,
                staticBytes,
                satAdd(dynamicBytes, sharedBytes),
                0L,
                false);
    }

    private static void decodeUsageSize(ProtoReader reader, long[] outSize) {
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            if (field >= 1 && field <= 3) {
                requireWireType(wireType, 0);
                outSize[field - 1] = clampUnsignedBytes(reader.varint());
            } else {
                reader.skip(tag);
            }
        }
    }

    private static PurgeBundleResponse extractArchivedNsError(byte[] errorBytes) {
        if (errorBytes == null || errorBytes.length < 40 || errorBytes.length > MAX_PURGE_ERROR_BYTES) {
            return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
        }
        Object decoded = null;
        try {
            decoded = AppleBinaryPropertyList.decodeBounded(
                    errorBytes, MAX_PURGE_ERROR_BYTES, MAX_PURGE_ERROR_OBJECTS);
            if (!(decoded instanceof Map<?, ?> root)) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            if (!"NSKeyedArchiver".equals(root.get("$archiver"))) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            Long version = readSignedInteger(root.get("$version"));
            if (version == null || version != 100_000L) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            if (!(root.get("$objects") instanceof List<?> objects)
                    || objects.size() < 2
                    || !"$null".equals(objects.get(0))) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            if (!(root.get("$top") instanceof Map<?, ?> top)
                    || !(top.get("root") instanceof AppleBinaryPropertyList.Uid rootUid)) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            int rootIdx = rootUid.value();
            if (rootIdx < 1 || rootIdx >= objects.size()
                    || !(objects.get(rootIdx) instanceof Map<?, ?> errDict)) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            if (!(errDict.get("$class") instanceof AppleBinaryPropertyList.Uid classUid)) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            int classIdx = classUid.value();
            if (classIdx < 1 || classIdx >= objects.size()
                    || !(objects.get(classIdx) instanceof Map<?, ?> classDict)
                    || !isNsErrorClass(classDict)) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            Object rawDomain = resolveKeyedArchiveObject(errDict.get("NSDomain"), objects);
            String domain = rawDomain instanceof String s
                    ? AppSyncConduitCodec.sanitizeOptional(s, MAX_ERROR_DOMAIN_CHARS)
                    : null;
            Object rawCode = resolveKeyedArchiveObject(errDict.get("NSCode"), objects);
            Long code = readSignedInteger(rawCode);
            if (domain == null || code == null) {
                return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
            }
            return new PurgeBundleResponse(false, domain, clampSafeSignedInt(code));
        } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException malformed) {
            return new PurgeBundleResponse(false, DEFAULT_ERROR_DOMAIN, DEFAULT_ERROR_CODE);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static boolean isNsErrorClass(Map<?, ?> classDict) {
        if ("NSError".equals(classDict.get("$classname"))) {
            return true;
        }
        if (classDict.get("$classes") instanceof List<?> classes) {
            for (Object item : classes) {
                if ("NSError".equals(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object resolveKeyedArchiveObject(Object raw, List<?> objects) {
        if (raw instanceof AppleBinaryPropertyList.Uid uid) {
            int idx = uid.value();
            if (idx == 0) {
                return null;
            }
            if (idx < 1 || idx >= objects.size()) {
                throw new IllegalArgumentException("Keyed archive UID out of bounds");
            }
            return objects.get(idx);
        }
        return raw;
    }

    private static Long readSignedInteger(Object raw) {
        if (raw instanceof Long value) {
            return value;
        }
        if (raw instanceof Integer value) {
            return value.longValue();
        }
        if (raw instanceof Short value) {
            return value.longValue();
        }
        if (raw instanceof Byte value) {
            return value.longValue();
        }
        return null;
    }

    private static Long parseOptionalDurationSeconds(float value) {
        if (!Float.isFinite(value) || value < 0.0f) {
            return null;
        }
        double d = value;
        if (d >= (double) MAX_SAFE_JSON_INT) {
            return MAX_SAFE_JSON_INT;
        }
        return Math.round(d);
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

    private static String truncateCodePointsToJsonBytes(String text, int maxJsonBytes) {
        if (text == null || text.isEmpty() || maxJsonBytes <= 0) {
            return null;
        }
        StringBuilder out = new StringBuilder(Math.min(text.length(), maxJsonBytes));
        int usedBytes = 0;
        for (int i = 0; i < text.length(); ) {
            char c = text.charAt(i);
            int cpBytes;
            int step = 1;
            if (Character.isHighSurrogate(c)
                    && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                cpBytes = 4;
                step = 2;
            } else {
                cpBytes = jsonCharUtf8Bytes(c);
            }
            if (usedBytes + cpBytes > maxJsonBytes) {
                break;
            }
            out.append(c);
            if (step == 2) {
                out.append(text.charAt(i + 1));
            }
            usedBytes += cpBytes;
            i += step;
        }
        int end = out.length();
        while (end > 0 && AppSyncConduitCodec.isUnicodeTrimWhitespace(out.charAt(end - 1))) {
            end--;
        }
        return end > 0 ? out.substring(0, end) : null;
    }

    private static int jsonCharUtf8Bytes(char c) {
        if (c == '"' || c == '\\' || c == '\b' || c == '\f' || c == '\n' || c == '\r' || c == '\t') {
            return 2;
        }
        if (c < 0x20) {
            return 6;
        }
        if (c < 0x80) {
            return 1;
        }
        if (c < 0x800) {
            return 2;
        }
        return 3;
    }

    private static List<CategoryEntry> parseCategoryList(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_CATEGORIES) {
            throw new IllegalArgumentException("Invalid categories list");
        }
        List<CategoryEntry> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Invalid category entry");
            }
            for (Object key : map.keySet()) {
                if (!(key instanceof String name) || !CATEGORY_KEYS.contains(name)) {
                    throw new IllegalArgumentException("Unexpected category field");
                }
            }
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
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Invalid app usage entry");
            }
            for (Object key : map.keySet()) {
                if (!(key instanceof String name) || !APP_KEYS.contains(name)) {
                    throw new IllegalArgumentException("Unexpected app usage field");
                }
            }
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
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Invalid lastPurgeError object");
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String name) || !LAST_PURGE_ERROR_KEYS.contains(name)) {
                throw new IllegalArgumentException("Unexpected lastPurgeError field");
            }
        }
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

    private static boolean requireBoolean(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Missing boolean field: " + key);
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

    private static Long optionalLong(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return requireLong(map, key);
    }

    private static int requireInt(Map<?, ?> map, String key) {
        long value = requireLong(map, key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer out of range: " + key);
        }
        return (int) value;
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

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        while ((current & ~0x7fL) != 0L) {
            out.write(((int) current & 0x7f) | 0x80);
            current >>>= 7;
        }
        out.write((int) current);
    }

    private static void requireWireType(int actual, int expected) {
        if (actual != expected) {
            throw new IllegalArgumentException("Invalid NSS usage protobuf wire type");
        }
    }

    private static final class ProtoReader {
        private final byte[] data;
        private final int end;
        private final int[] fields;
        private final int maxFields;
        private final int depth;
        private final int maxDepth;
        private int offset;

        ProtoReader(byte[] data, int maxBytes, int maxFields, int maxDepth) {
            if (data == null || data.length > maxBytes) {
                throw new IllegalArgumentException("Invalid NSS protobuf size");
            }
            this.data = data;
            this.offset = 0;
            this.end = data.length;
            this.fields = new int[]{0};
            this.maxFields = maxFields;
            this.depth = 0;
            this.maxDepth = maxDepth;
        }

        private ProtoReader(byte[] data, int offset, int end, int[] fields, int maxFields, int depth, int maxDepth) {
            this.data = data;
            this.offset = offset;
            this.end = end;
            this.fields = fields;
            this.maxFields = maxFields;
            this.depth = depth;
            this.maxDepth = maxDepth;
        }

        boolean hasNext() {
            return offset < end;
        }

        int tag() {
            if (++fields[0] > maxFields) {
                throw new IllegalArgumentException("Too many NSS protobuf fields");
            }
            long raw = varint();
            if (raw <= 0L || raw > 0xffff_ffffL || (raw >>> 3) == 0L) {
                throw new IllegalArgumentException("Invalid NSS protobuf tag");
            }
            return (int) raw;
        }

        long varint() {
            long result = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int value = data[offset++] & 0xff;
                if (shift == 63 && (value & 254) != 0) {
                    throw new IllegalArgumentException("NSS varint overflow");
                }
                result |= (long) (value & 127) << shift;
                if ((value & 128) == 0) {
                    return result;
                }
            }
            throw new IllegalArgumentException("Invalid NSS varint");
        }

        boolean bool() {
            long value = varint();
            if (value != 0L && value != 1L) {
                throw new IllegalArgumentException("Invalid NSS bool scalar");
            }
            return value == 1L;
        }

        float fixed32Float() {
            require(4);
            int bits = (data[offset] & 0xff)
                    | ((data[offset + 1] & 0xff) << 8)
                    | ((data[offset + 2] & 0xff) << 16)
                    | ((data[offset + 3] & 0xff) << 24);
            offset += 4;
            return Float.intBitsToFloat(bits);
        }

        int length() {
            long len = varint();
            if (len < 0L || len > (long) (end - offset)) {
                throw new IllegalArgumentException("Truncated NSS length-delimited field");
            }
            return (int) len;
        }

        ProtoReader message() {
            if (depth >= maxDepth) {
                throw new IllegalArgumentException("NSS protobuf recursion depth exceeded");
            }
            int len = length();
            ProtoReader sub = new ProtoReader(data, offset, offset + len, fields, maxFields, depth + 1, maxDepth);
            offset += len;
            return sub;
        }

        byte[] bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("NSS bytes field exceeds bound");
            }
            byte[] copy = Arrays.copyOfRange(data, offset, offset + len);
            offset += len;
            return copy;
        }

        String utf8String(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("NSS string field exceeds bound");
            }
            try {
                String result = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, offset, len))
                        .toString();
                offset += len;
                return result;
            } catch (CharacterCodingException invalid) {
                throw new IllegalArgumentException("Invalid NSS UTF-8 string", invalid);
            }
        }

        void skip(int tag) {
            switch (tag & 7) {
                case 0 -> varint();
                case 1 -> {
                    require(8);
                    offset += 8;
                }
                case 2 -> {
                    int len = length();
                    offset += len;
                }
                case 5 -> {
                    require(4);
                    offset += 4;
                }
                default -> throw new IllegalArgumentException("Unsupported NSS wire type");
            }
        }

        private void require(int size) {
            if (end - offset < size) {
                throw new IllegalArgumentException("Truncated NSS protobuf");
            }
        }
    }
}
