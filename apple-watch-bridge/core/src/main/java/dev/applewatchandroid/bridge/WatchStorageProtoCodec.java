package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.WatchStorageCodec.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded NSSUsage protobuf wire encoder/decoder and archived {@code NSError} extractor for
 * {@link WatchStorageCodec}. Strictly Android API 33 compatible.
 */
final class WatchStorageProtoCodec {
    private static final int MAX_RAW_MERGE_BUNDLES = 2048;
    private static final int MAX_RAW_MERGE_CATEGORIES = 256;

    private WatchStorageProtoCodec() {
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

        List<CategoryEntry> categories = buildCategoryEntries(mergedCategories);
        List<RawBundle> chosenBundles = !modernBundles.isEmpty() ? modernBundles : legacyBundles;
        List<AppUsageEntry> apps = buildSortedAppEntries(mergeRawBundles(chosenBundles));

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

    private static List<CategoryEntry> buildCategoryEntries(
            LinkedHashMap<String, MergedCategory> mergedCategories) {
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
        return categories;
    }

    private static LinkedHashMap<String, MergedBundle> mergeRawBundles(List<RawBundle> chosenBundles) {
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
        return deduped;
    }

    private static List<AppUsageEntry> buildSortedAppEntries(LinkedHashMap<String, MergedBundle> deduped) {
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
            return new ArrayList<>(apps.subList(0, MAX_APPS));
        }
        return apps;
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
                    name = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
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
                    name = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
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
                    name = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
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
                    name = AppSyncConduitCodec.sanitizeOptional(
                            reader.utf8String(MAX_PROTO_STRING_BYTES), MAX_NAME_CHARS);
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
