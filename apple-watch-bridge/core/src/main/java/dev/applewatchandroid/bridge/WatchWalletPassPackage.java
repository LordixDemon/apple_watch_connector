package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Strict, zip-slip-hardened Apple Wallet {@code .pkpass} archive validator and parser.
 *
 * <p>Implements binary-verified PassKitCore {@code _PKGeneratePassUniqueID} and
 * {@code _PKManifestHash} algorithms, enforces strict compressed/uncompressed/entry bounds by
 * counting actual decompressed bytes during streaming (never trusting {@link ZipEntry#getSize()}),
 * rejects ZIP symlinks, path traversal, duplicate entries, missing/tampered manifest entries, and
 * keeps all PII ({@code serialNumber}, {@code authenticationToken}, barcode/NFC payloads) out of
 * {@link PassSummary}. Strictly Android API 33 compatible.</p>
 */
final class WatchWalletPassPackage {
    static final int MAX_PKPASS_BYTES = 8 * 1024 * 1024;
    static final long MAX_UNCOMPRESSED_BYTES = 16L * 1024L * 1024L;
    static final int MAX_SINGLE_ENTRY_BYTES = 8 * 1024 * 1024;
    static final int MAX_ENTRIES = 128;
    static final int MAX_PASS_JSON_BYTES = 256 * 1024;
    static final int MAX_MANIFEST_JSON_BYTES = 256 * 1024;
    static final int MAX_JSON_NODES = 16_384;

    private static final int EOCD_SIG = 0x06054B50;
    private static final int CDH_SIG = 0x02014B50;
    private static final int ZIP64_EOCD_LOCATOR_SIG = 0x07064B50;
    private static final int MAX_EOCD_SEARCH_BYTES = 65_535 + 22;
    private static final int STREAM_BUF_BYTES = 16 * 1024;

    private static final int MAX_PASS_TYPE_ID_CHARS = 180;
    private static final int MAX_SERIAL_CHARS = 256;
    private static final int MAX_ORG_NAME_CHARS = 160;
    private static final int MAX_DESCRIPTION_CHARS = 256;
    private static final int MAX_LOGO_TEXT_CHARS = 160;
    private static final int MAX_EXPIRATION_CHARS = 64;

    private static final Pattern CANONICAL_UNIQUE_ID_PATTERN =
            Pattern.compile("^[A-Za-z0-9+\\-]{27}=$");
    private static final Pattern SHA1_HEX_40_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{40}$");
    private static final List<String> PASS_STYLE_KEYS = List.of(
            "boardingPass", "coupon", "eventTicket", "storeCard", "generic");

    static final class ValidationException extends IllegalArgumentException {
        final String errorCode;

        ValidationException(String errorCode, String message) {
            super(message);
            this.errorCode = Objects.requireNonNull(errorCode, "Missing errorCode");
        }

        ValidationException(String errorCode, String message, Throwable cause) {
            super(message, cause);
            this.errorCode = Objects.requireNonNull(errorCode, "Missing errorCode");
        }
    }

    /**
     * Zero-PII pass summary safe for IPC/UI projection. Never carries {@code serialNumber},
     * {@code authenticationToken}, {@code barcode}/{@code barcodes}, or {@code nfc} payloads.
     */
    record PassSummary(
            String uniqueId,
            String passTypeIdentifier,
            String organizationName,
            String description,
            String logoText,
            String passStyle,
            String expirationDate,
            boolean hasBarcode,
            boolean hasNfc,
            long fileSizeBytes) {
        PassSummary {
            if (!isValidCanonicalUniqueId(uniqueId)) {
                throw new ValidationException("INVALID_PKPASS", "Invalid canonical pass uniqueId");
            }
            if (!isSafeNonEmptyText(passTypeIdentifier, MAX_PASS_TYPE_ID_CHARS)) {
                throw new ValidationException("INVALID_PKPASS", "Invalid passTypeIdentifier");
            }
            String cleanOrg = AppSyncConduitCodec.sanitizeOptional(organizationName, MAX_ORG_NAME_CHARS);
            if (cleanOrg == null) {
                throw new ValidationException("INVALID_PKPASS", "Missing organizationName");
            }
            organizationName = cleanOrg;
            String cleanDesc = AppSyncConduitCodec.sanitizeOptional(description, MAX_DESCRIPTION_CHARS);
            if (cleanDesc == null) {
                throw new ValidationException("INVALID_PKPASS", "Missing description");
            }
            description = cleanDesc;
            logoText = AppSyncConduitCodec.sanitizeOptional(logoText, MAX_LOGO_TEXT_CHARS);
            if (passStyle == null || !PASS_STYLE_KEYS.contains(passStyle)) {
                throw new ValidationException("INVALID_PKPASS", "Invalid passStyle");
            }
            expirationDate = AppSyncConduitCodec.sanitizeOptional(expirationDate, MAX_EXPIRATION_CHARS);
            if (fileSizeBytes < 0L || fileSizeBytes > MAX_PKPASS_BYTES) {
                throw new ValidationException("INVALID_PKPASS", "Invalid pass fileSizeBytes");
            }
        }

        WatchWalletSyncCodec.PassItem toPassItem(String source) {
            return new WatchWalletSyncCodec.PassItem(
                    uniqueId,
                    passTypeIdentifier,
                    organizationName,
                    description,
                    logoText,
                    passStyle,
                    expirationDate,
                    hasBarcode,
                    hasNfc,
                    fileSizeBytes,
                    source);
        }

        @Override
        public String toString() {
            return "PassSummary[style=" + passStyle
                    + ", hasBarcode=" + hasBarcode
                    + ", hasNfc=" + hasNfc
                    + ", bytes=" + fileSizeBytes + "]";
        }
    }

    /**
     * Wipeable container holding wire-only pass sync fields ({@code serialNumberUtf8} and
     * {@code rawPassBytes}) alongside {@link PassSummary}. Must be closed after handoff/send.
     */
    static final class WireSyncInput implements AutoCloseable {
        private final PassSummary summary;
        private final byte[] serialNumberUtf8;
        private final byte[] manifestHash;
        private final Map<String, String> manifestEntries;
        private final byte[] rawPassBytes;
        private boolean destroyed;

        WireSyncInput(
                PassSummary summary,
                byte[] serialNumberUtf8,
                byte[] manifestHash,
                Map<String, String> manifestEntries,
                byte[] rawPassBytes) {
            Objects.requireNonNull(summary, "Missing PassSummary");
            if (serialNumberUtf8 == null || serialNumberUtf8.length == 0) {
                throw new ValidationException("INVALID_PKPASS", "Missing serialNumber");
            }
            if (manifestHash == null || manifestHash.length != 20) {
                throw new ValidationException("INVALID_PKPASS", "manifestHash must be 20 bytes");
            }
            if (manifestEntries == null || manifestEntries.isEmpty()) {
                throw new ValidationException("INVALID_PKPASS", "Missing manifestEntries");
            }
            if (rawPassBytes == null || rawPassBytes.length == 0 || rawPassBytes.length > MAX_PKPASS_BYTES) {
                throw new ValidationException("INVALID_PKPASS", "Invalid rawPassBytes length");
            }
            this.summary = summary;
            this.serialNumberUtf8 = serialNumberUtf8.clone();
            this.manifestHash = manifestHash.clone();
            this.manifestEntries = Collections.unmodifiableMap(new LinkedHashMap<>(manifestEntries));
            this.rawPassBytes = rawPassBytes.clone();
        }

        PassSummary summary() {
            requireOpen();
            return summary;
        }

        String uniqueId() {
            requireOpen();
            return summary.uniqueId();
        }

        String passTypeIdentifier() {
            requireOpen();
            return summary.passTypeIdentifier();
        }

        byte[] serialNumberUtf8() {
            requireOpen();
            return serialNumberUtf8.clone();
        }

        byte[] manifestHash() {
            requireOpen();
            return manifestHash.clone();
        }

        Map<String, String> manifestEntries() {
            requireOpen();
            return manifestEntries;
        }

        byte[] rawPassBytes() {
            requireOpen();
            return rawPassBytes.clone();
        }

        WatchWalletSyncCodec.PassSyncStateItem toSyncStateItem() {
            requireOpen();
            List<WatchWalletSyncCodec.ManifestEntry> entries = new ArrayList<>(manifestEntries.size());
            for (Map.Entry<String, String> entry : manifestEntries.entrySet()) {
                entries.add(new WatchWalletSyncCodec.ManifestEntry(entry.getKey(), entry.getValue()));
            }
            return new WatchWalletSyncCodec.PassSyncStateItem(
                    summary.passTypeIdentifier(),
                    serialNumberUtf8,
                    null,
                    manifestHash,
                    entries);
        }

        boolean isDestroyed() {
            return destroyed;
        }

        @Override
        public void close() {
            destroyed = true;
            Arrays.fill(serialNumberUtf8, (byte) 0);
            Arrays.fill(manifestHash, (byte) 0);
            Arrays.fill(rawPassBytes, (byte) 0);
        }

        private void requireOpen() {
            if (destroyed) {
                throw new IllegalStateException("WireSyncInput is closed");
            }
        }

        @Override
        public String toString() {
            return "WireSyncInput[values withheld]";
        }
    }

    private WatchWalletPassPackage() {
    }

    static boolean isValidCanonicalUniqueId(String value) {
        return value != null
                && value.length() == 28
                && CANONICAL_UNIQUE_ID_PATTERN.matcher(value).matches();
    }

    /**
     * Binary-verified {@code _PKGeneratePassUniqueID} ({@code PassKitCore} {@code 0x167c94..0x167d64}):
     * {@code Base64(SHA1(UTF8(passTypeIdentifier) || 0x1E || UTF8(serialNumber))).replace('/', '-')}.
     */
    static String computeUniqueId(String passTypeIdentifier, String serialNumber) {
        if (serialNumber == null || serialNumber.isEmpty()) {
            throw new ValidationException("INVALID_PKPASS", "Missing serialNumber");
        }
        byte[] serialUtf8 = serialNumber.getBytes(StandardCharsets.UTF_8);
        try {
            return computeUniqueId(passTypeIdentifier, serialUtf8);
        } finally {
            Arrays.fill(serialUtf8, (byte) 0);
        }
    }

    static String computeUniqueId(String passTypeIdentifier, byte[] serialNumberUtf8) {
        if (passTypeIdentifier == null || passTypeIdentifier.isEmpty()
                || serialNumberUtf8 == null || serialNumberUtf8.length == 0) {
            throw new ValidationException("INVALID_PKPASS", "passTypeIdentifier and serialNumber are required");
        }
        byte[] typeUtf8 = passTypeIdentifier.getBytes(StandardCharsets.UTF_8);
        byte[] digest = null;
        try {
            MessageDigest sha1 = newSha1();
            sha1.update(typeUtf8);
            sha1.update((byte) 0x1E);
            sha1.update(serialNumberUtf8);
            digest = sha1.digest();
            String encoded = Base64.getEncoder().encodeToString(digest).replace('/', '-');
            if (!isValidCanonicalUniqueId(encoded)) {
                throw new ValidationException("INVALID_PKPASS", "Generated uniqueID failed format check");
            }
            return encoded;
        } finally {
            Arrays.fill(typeUtf8, (byte) 0);
            if (digest != null) {
                Arrays.fill(digest, (byte) 0);
            }
        }
    }

    /**
     * Binary-verified {@code _PKManifestHash} ({@code PassKitCore} {@code 0x165fd4..0x166214}):
     * sort manifest keys via {@link String#compareTo} (UTF-16 code unit order), concatenate ONLY
     * the verbatim string values (preserving exact original casing), UTF-8 encode, and return the
     * 20-byte SHA-1 digest.
     */
    static byte[] computeManifestHash(Map<String, String> manifestEntries) {
        if (manifestEntries == null || manifestEntries.isEmpty()) {
            throw new ValidationException("INVALID_PKPASS", "Manifest entries are required");
        }
        List<String> sortedKeys = new ArrayList<>(manifestEntries.keySet());
        Collections.sort(sortedKeys);
        MessageDigest sha1 = newSha1();
        for (String key : sortedKeys) {
            String value = manifestEntries.get(key);
            if (value == null) {
                throw new ValidationException("INVALID_PKPASS", "Manifest entry value is null");
            }
            byte[] valBytes = value.getBytes(StandardCharsets.UTF_8);
            try {
                sha1.update(valBytes);
            } finally {
                Arrays.fill(valBytes, (byte) 0);
            }
        }
        return sha1.digest();
    }

    static WireSyncInput inspectFile(Path filePath, String expectedSha256) throws IOException {
        if (filePath == null) {
            throw new ValidationException("INVALID_PKPASS", "Pass file path is absent");
        }
        if (Files.isSymbolicLink(filePath)) {
            throw new ValidationException("SYMLINK_REJECTED", "Pass file must not be a symlink");
        }
        if (!Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
            throw new ValidationException("INVALID_PKPASS", "Pass path is not a regular file");
        }
        long size = Files.size(filePath);
        if (size <= 0L) {
            throw new ValidationException("EMPTY_FILE", "Pass file is empty");
        }
        if (size > MAX_PKPASS_BYTES) {
            throw new ValidationException("OVERSIZED", "Pass file exceeds 8 MiB limit");
        }
        byte[] raw = null;
        try {
            try (InputStream in = Files.newInputStream(filePath, LinkOption.NOFOLLOW_LINKS)) {
                raw = in.readNBytes(MAX_PKPASS_BYTES + 1);
            }
            if (raw.length == 0) {
                throw new ValidationException("EMPTY_FILE", "Pass file is empty");
            }
            if (raw.length > MAX_PKPASS_BYTES) {
                throw new ValidationException("OVERSIZED", "Pass file exceeds 8 MiB limit");
            }
            if (expectedSha256 != null) {
                if (!BridgeCodecSupport.isLowercaseSha256Hex(expectedSha256)) {
                    throw new ValidationException("SHA256_MISMATCH", "Invalid expected SHA-256 hex");
                }
                String actualSha256 = DurableFileIo.computeBytesSha256Hex(raw);
                byte[] expectedBytes = expectedSha256.getBytes(StandardCharsets.US_ASCII);
                byte[] actualBytes = actualSha256.getBytes(StandardCharsets.US_ASCII);
                boolean matched = MessageDigest.isEqual(expectedBytes, actualBytes);
                if (!matched) {
                    throw new ValidationException("SHA256_MISMATCH", "Pass file SHA-256 mismatch");
                }
            }
            return parseBytes(raw);
        } finally {
            if (raw != null) {
                Arrays.fill(raw, (byte) 0);
            }
        }
    }

    static WireSyncInput parseBytes(byte[] rawPassBytes) {
        if (rawPassBytes == null || rawPassBytes.length == 0) {
            throw new ValidationException("EMPTY_FILE", "Pass payload is empty");
        }
        if (rawPassBytes.length > MAX_PKPASS_BYTES) {
            throw new ValidationException("OVERSIZED", "Pass payload exceeds 8 MiB limit");
        }

        // First validate Central Directory to reject ZIP64, encrypted entries, symlinks,
        // duplicate entries, and path traversal before streaming decompression.
        int cdEntryCount = validateCentralDirectory(rawPassBytes);

        byte[] passJsonRaw = null;
        byte[] manifestJsonRaw = null;
        byte[] serialUtf8 = null;
        byte[] manifestHash = null;
        byte[] buf = new byte[STREAM_BUF_BYTES];
        Map<String, String> actualSha1ByPath = new HashMap<>();
        Set<String> seenEntries = new HashSet<>();
        long totalUncompressed = 0L;
        long signatureBytes = 0L;
        int streamedEntries = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(rawPassBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                streamedEntries++;
                if (streamedEntries > MAX_ENTRIES) {
                    throw new ValidationException("INVALID_PKPASS", "Too many ZIP entries in pass");
                }
                String name = validateSafeZipEntryPath(entry.getName());
                if (!seenEntries.add(name)) {
                    throw new ValidationException("INVALID_PKPASS", "Duplicate ZIP entry in pass");
                }
                if (entry.isDirectory() || name.endsWith("/")) {
                    // Reject directory entries carrying unexpected payload bytes.
                    int extra = zis.read(buf);
                    if (extra > 0) {
                        throw new ValidationException("INVALID_PKPASS", "Directory entry carries payload data");
                    }
                    zis.closeEntry();
                    continue;
                }

                boolean isPassJson = "pass.json".equals(name);
                boolean isManifestJson = "manifest.json".equals(name);
                boolean isSignature = "signature".equals(name);
                int captureLimit = isPassJson
                        ? MAX_PASS_JSON_BYTES
                        : (isManifestJson ? MAX_MANIFEST_JSON_BYTES : 0);
                WipeableByteArrayOutputStream captured =
                        captureLimit > 0 ? new WipeableByteArrayOutputStream() : null;
                try {
                    MessageDigest entrySha1 = newSha1();
                    long entryUncompressed = 0L;
                    int n;
                    while ((n = zis.read(buf)) >= 0) {
                        if (n == 0) {
                            continue;
                        }
                        entryUncompressed += n;
                        totalUncompressed += n;
                        if (entryUncompressed > MAX_SINGLE_ENTRY_BYTES
                                || totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                            throw new ValidationException("OVERSIZED", "Pass uncompressed size exceeds limit");
                        }
                        if (captured != null) {
                            if (captured.size() + n > captureLimit) {
                                throw new ValidationException("OVERSIZED", "Pass JSON metadata exceeds 256 KiB cap");
                            }
                            captured.write(buf, 0, n);
                        }
                        entrySha1.update(buf, 0, n);
                    }
                    zis.closeEntry();

                    if (isPassJson) {
                        passJsonRaw = captured.toByteArray();
                    } else if (isManifestJson) {
                        manifestJsonRaw = captured.toByteArray();
                    } else if (isSignature) {
                        signatureBytes = entryUncompressed;
                    }
                    actualSha1ByPath.put(name, DurableFileIo.toLowerHex(entrySha1.digest()));
                } finally {
                    if (captured != null) {
                        captured.wipe();
                    }
                }
            }

            if (streamedEntries == 0 || streamedEntries != cdEntryCount) {
                throw new ValidationException("INVALID_PKPASS", "ZIP Central Directory and stream entry count mismatch");
            }
            if (passJsonRaw == null || passJsonRaw.length == 0) {
                throw new ValidationException("INVALID_PKPASS", "Pass is missing pass.json");
            }
            if (manifestJsonRaw == null || manifestJsonRaw.length == 0) {
                throw new ValidationException("INVALID_PKPASS", "Pass is missing manifest.json");
            }
            if (signatureBytes <= 0L) {
                throw new ValidationException("INVALID_PKPASS", "Pass is missing non-empty signature");
            }

            Map<String, String> manifestEntries = parseAndVerifyManifest(manifestJsonRaw, actualSha1ByPath);
            manifestHash = computeManifestHash(manifestEntries);

            ParsedPassFields passFields = parsePassJson(passJsonRaw, rawPassBytes.length);
            serialUtf8 = passFields.serialNumberUtf8;
            return new WireSyncInput(
                    passFields.summary,
                    serialUtf8,
                    manifestHash,
                    manifestEntries,
                    rawPassBytes);
        } catch (ValidationException invalid) {
            throw invalid;
        } catch (IOException | IllegalArgumentException malformed) {
            throw new ValidationException("INVALID_PKPASS", "Malformed .pkpass archive", malformed);
        } finally {
            Arrays.fill(buf, (byte) 0);
            if (passJsonRaw != null) {
                Arrays.fill(passJsonRaw, (byte) 0);
            }
            if (manifestJsonRaw != null) {
                Arrays.fill(manifestJsonRaw, (byte) 0);
            }
            if (serialUtf8 != null) {
                Arrays.fill(serialUtf8, (byte) 0);
            }
            if (manifestHash != null) {
                Arrays.fill(manifestHash, (byte) 0);
            }
        }
    }

    private static final class WipeableByteArrayOutputStream extends ByteArrayOutputStream {
        WipeableByteArrayOutputStream() {
            super(4096);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (len > 0 && count + len > buf.length) {
                int newCap = Math.max(buf.length << 1, count + len);
                byte[] next = Arrays.copyOf(buf, newCap);
                Arrays.fill(buf, (byte) 0);
                buf = next;
            }
            super.write(b, off, len);
        }

        void wipe() {
            Arrays.fill(buf, (byte) 0);
            reset();
        }
    }

    private record ParsedPassFields(PassSummary summary, byte[] serialNumberUtf8) {
    }

    private static Map<String, String> parseAndVerifyManifest(
            byte[] manifestJsonRaw,
            Map<String, String> actualSha1ByPath) {
        byte[] stripped = stripSingleUtf8Bom(manifestJsonRaw);
        try {
            Object decoded = BoundedJson.decode(stripped, MAX_MANIFEST_JSON_BYTES, MAX_JSON_NODES);
            if (!(decoded instanceof Map<?, ?> rawMap) || rawMap.isEmpty() || rawMap.size() > MAX_ENTRIES) {
                throw new ValidationException("INVALID_PKPASS", "Invalid manifest.json object");
            }
            TreeMap<String, String> manifest = new TreeMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String hash)) {
                    throw new ValidationException("INVALID_PKPASS", "manifest.json must map strings to strings");
                }
                String safeKey = validateSafeZipEntryPath(key);
                if (safeKey.endsWith("/")) {
                    throw new ValidationException("INVALID_PKPASS", "manifest.json key must not be a directory");
                }
                if ("manifest.json".equals(safeKey) || "signature".equals(safeKey)) {
                    throw new ValidationException("INVALID_PKPASS", "manifest.json must not list manifest.json or signature");
                }
                if (!SHA1_HEX_40_PATTERN.matcher(hash).matches()) {
                    throw new ValidationException("INVALID_PKPASS", "manifest.json hash must be 40-char SHA-1 hex");
                }
                String actual = actualSha1ByPath.get(safeKey);
                if (actual == null || !actual.equalsIgnoreCase(hash)) {
                    throw new ValidationException("INVALID_PKPASS", "manifest.json SHA-1 verification failed");
                }
                // Preserve exact verbatim string casing for _PKManifestHash and manifestEntrys.
                manifest.put(safeKey, hash);
            }
            if (!manifest.containsKey("pass.json")) {
                throw new ValidationException("INVALID_PKPASS", "manifest.json must include pass.json");
            }
            return manifest;
        } finally {
            if (stripped != manifestJsonRaw) {
                Arrays.fill(stripped, (byte) 0);
            }
        }
    }

    private static ParsedPassFields parsePassJson(byte[] passJsonRaw, long fileSizeBytes) {
        byte[] stripped = stripSingleUtf8Bom(passJsonRaw);
        byte[] serialUtf8 = null;
        boolean ok = false;
        try {
            Object decoded = BoundedJson.decode(stripped, MAX_PASS_JSON_BYTES, MAX_JSON_NODES);
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new ValidationException("INVALID_PKPASS", "pass.json root must be a JSON object");
            }
            int formatVersion = BridgeCodecSupport.requireInt(map, "formatVersion");
            if (formatVersion != 1) {
                throw new ValidationException("INVALID_PKPASS", "Unsupported pass.json formatVersion");
            }
            String passTypeIdentifier = BridgeCodecSupport.requireStrictString(map, "passTypeIdentifier");
            if (passTypeIdentifier.length() > MAX_PASS_TYPE_ID_CHARS) {
                throw new ValidationException("INVALID_PKPASS", "passTypeIdentifier exceeds bound");
            }
            String serialNumber = BridgeCodecSupport.requireStrictString(map, "serialNumber");
            if (serialNumber.length() > MAX_SERIAL_CHARS) {
                throw new ValidationException("INVALID_PKPASS", "serialNumber exceeds bound");
            }
            String organizationName = BridgeCodecSupport.requireStrictString(map, "organizationName");
            String description = BridgeCodecSupport.requireStrictString(map, "description");
            String logoText = BridgeCodecSupport.optionalString(map, "logoText");
            String expirationDate = BridgeCodecSupport.optionalString(map, "expirationDate");

            String passStyle = "generic";
            for (String candidateStyle : PASS_STYLE_KEYS) {
                if (map.get(candidateStyle) instanceof Map<?, ?>) {
                    passStyle = candidateStyle;
                    break;
                }
            }
            boolean hasBarcode = (map.get("barcode") instanceof Map<?, ?>)
                    || (map.get("barcodes") instanceof List<?> list && !list.isEmpty());
            boolean hasNfc = map.get("nfc") instanceof Map<?, ?>;

            serialUtf8 = serialNumber.getBytes(StandardCharsets.UTF_8);
            String uniqueId = computeUniqueId(passTypeIdentifier, serialUtf8);
            PassSummary summary = new PassSummary(
                    uniqueId,
                    passTypeIdentifier,
                    organizationName,
                    description,
                    logoText,
                    passStyle,
                    expirationDate,
                    hasBarcode,
                    hasNfc,
                    fileSizeBytes);
            ok = true;
            return new ParsedPassFields(summary, serialUtf8);
        } finally {
            if (stripped != passJsonRaw) {
                Arrays.fill(stripped, (byte) 0);
            }
            if (!ok && serialUtf8 != null) {
                Arrays.fill(serialUtf8, (byte) 0);
            }
        }
    }

    private static int validateCentralDirectory(byte[] zipBytes) {
        if (zipBytes.length < 22) {
            throw new ValidationException("INVALID_PKPASS", "Archive too small to be a ZIP");
        }
        int searchLen = Math.min(zipBytes.length, MAX_EOCD_SEARCH_BYTES);
        int searchStart = zipBytes.length - searchLen;
        int eocdPos = -1;
        for (int i = zipBytes.length - 22; i >= searchStart; i--) {
            if (readU32Le(zipBytes, i) == EOCD_SIG) {
                int commentLen = readU16Le(zipBytes, i + 20);
                if (i + 22 + commentLen == zipBytes.length) {
                    eocdPos = i;
                    break;
                }
            }
        }
        if (eocdPos < 0) {
            throw new ValidationException("INVALID_PKPASS", "Archive is missing ZIP End of Central Directory");
        }
        if (eocdPos >= 20 && readU32Le(zipBytes, eocdPos - 20) == ZIP64_EOCD_LOCATOR_SIG) {
            throw new ValidationException("INVALID_PKPASS", "ZIP64 archives are not supported");
        }
        int diskNumber = readU16Le(zipBytes, eocdPos + 4);
        int cdStartDisk = readU16Le(zipBytes, eocdPos + 6);
        int entriesOnDisk = readU16Le(zipBytes, eocdPos + 8);
        int totalEntries = readU16Le(zipBytes, eocdPos + 10);
        long cdSize = readU32LeUnsigned(zipBytes, eocdPos + 12);
        long cdOffset = readU32LeUnsigned(zipBytes, eocdPos + 16);

        if (diskNumber != 0 || cdStartDisk != 0 || entriesOnDisk != totalEntries) {
            throw new ValidationException("INVALID_PKPASS", "Multi-disk ZIP archives are not supported");
        }
        if (totalEntries == 0xFFFF || cdSize == 0xFFFF_FFFFL || cdOffset == 0xFFFF_FFFFL) {
            throw new ValidationException("INVALID_PKPASS", "ZIP64 archives are not supported");
        }
        if (totalEntries <= 0 || totalEntries > MAX_ENTRIES) {
            throw new ValidationException("INVALID_PKPASS", "Pass entry count out of bounds");
        }
        if (cdOffset + cdSize > eocdPos) {
            throw new ValidationException("INVALID_PKPASS", "Central Directory bounds are invalid");
        }

        Set<String> seen = new HashSet<>(totalEntries * 2);
        long pos = cdOffset;
        long cdEnd = cdOffset + cdSize;
        for (int i = 0; i < totalEntries; i++) {
            if (pos + 46L > cdEnd) {
                throw new ValidationException("INVALID_PKPASS", "Truncated Central Directory entry");
            }
            int off = (int) pos;
            if (readU32Le(zipBytes, off) != CDH_SIG) {
                throw new ValidationException("INVALID_PKPASS", "Invalid Central Directory signature");
            }
            int versionMadeBy = readU16Le(zipBytes, off + 4);
            int flags = readU16Le(zipBytes, off + 8);
            int method = readU16Le(zipBytes, off + 10);
            long compSize = readU32LeUnsigned(zipBytes, off + 20);
            long uncompSize = readU32LeUnsigned(zipBytes, off + 24);
            int nameLen = readU16Le(zipBytes, off + 28);
            int extraLen = readU16Le(zipBytes, off + 30);
            int commentLen = readU16Le(zipBytes, off + 32);
            long extAttrs = readU32LeUnsigned(zipBytes, off + 38);
            long localOffset = readU32LeUnsigned(zipBytes, off + 42);

            if ((flags & 0x0001) != 0) {
                throw new ValidationException("INVALID_PKPASS", "Encrypted ZIP entries are not supported");
            }
            if (method != 0 && method != 8) {
                throw new ValidationException("INVALID_PKPASS", "Unsupported ZIP compression method");
            }
            if (compSize == 0xFFFF_FFFFL || uncompSize == 0xFFFF_FFFFL || localOffset == 0xFFFF_FFFFL) {
                throw new ValidationException("INVALID_PKPASS", "ZIP64 entries are not supported");
            }
            if (nameLen <= 0 || nameLen > 1024 || pos + 46L + nameLen + extraLen + commentLen > cdEnd) {
                throw new ValidationException("INVALID_PKPASS", "Invalid Central Directory entry length");
            }
            if (localOffset + 30L + compSize > cdOffset) {
                throw new ValidationException("INVALID_PKPASS", "ZIP entry data bounds exceed archive");
            }
            String rawName = new String(zipBytes, off + 46, nameLen, StandardCharsets.UTF_8);
            String safeName = validateSafeZipEntryPath(rawName);
            if (!seen.add(safeName)) {
                throw new ValidationException("INVALID_PKPASS", "Duplicate ZIP entry path in Central Directory");
            }
            if (extraLen > 0) {
                int extraStart = off + 46 + nameLen;
                int extraEnd = extraStart + extraLen;
                int ePos = extraStart;
                while (ePos + 4 <= extraEnd) {
                    int headerId = readU16Le(zipBytes, ePos);
                    int dataSize = readU16Le(zipBytes, ePos + 2);
                    if (headerId == 0x0001) {
                        throw new ValidationException("INVALID_PKPASS", "ZIP64 extra field is not supported");
                    }
                    ePos += 4 + dataSize;
                }
            }
            int hostOs = versionMadeBy >>> 8;
            boolean isPosix = hostOs == 3 || hostOs == 19;
            int posixMode = isPosix ? (int) ((extAttrs >>> 16) & 0xFFFFL) : 0;
            if (isPosix && (posixMode & 0170000) == 0120000) {
                throw new ValidationException("INVALID_PKPASS", "Symbolic links are not permitted in .pkpass");
            }
            pos += 46L + nameLen + extraLen + commentLen;
        }
        return totalEntries;
    }

    static String validateSafeZipEntryPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.length() > 1024) {
            throw new ValidationException("INVALID_PKPASS", "Invalid pass entry path");
        }
        if (rawPath.startsWith("/") || rawPath.indexOf('\\') >= 0 || rawPath.indexOf('\0') >= 0) {
            throw new ValidationException("INVALID_PKPASS", "Unsafe pass entry path");
        }
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) {
                throw new ValidationException("INVALID_PKPASS", "Control character in pass entry path");
            }
        }
        boolean trailingSlash = rawPath.endsWith("/");
        String body = trailingSlash ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        if (body.isEmpty() || body.contains("//")) {
            throw new ValidationException("INVALID_PKPASS", "Empty segment in pass entry path");
        }
        String[] segments = body.split("/", -1);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new ValidationException("INVALID_PKPASS", "Path traversal segment in pass entry path");
            }
        }
        return rawPath;
    }

    private static byte[] stripSingleUtf8Bom(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return Arrays.copyOfRange(bytes, 3, bytes.length);
        }
        return bytes;
    }

    private static boolean isSafeNonEmptyText(String text, int maxLen) {
        return text != null
                && !text.isEmpty()
                && text.length() <= maxLen
                && !BridgeCodecSupport.hasControlChar(text);
    }

    private static MessageDigest newSha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-1 unavailable", unavailable);
        }
    }

    private static int readU16Le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readU32Le(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static long readU32LeUnsigned(byte[] b, int off) {
        return readU32Le(b, off) & 0xFFFF_FFFFL;
    }
}
