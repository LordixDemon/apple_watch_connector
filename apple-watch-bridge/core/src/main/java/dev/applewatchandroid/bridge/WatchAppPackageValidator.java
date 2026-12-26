package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Streaming-only Central Directory pre-flight validator for WatchKit {@code .ipa} / {@code .zip}
 * packages. Never loads the full archive into memory.
 *
 * <p>Validates archive limits, path hygiene, WatchKit standalone ({@code WKApplication=true})
 * and WatchKit 2 ({@code WKWatchKitApp=true} + {@code PlugIns/*.appex/}) metadata, both direct
 * {@code Payload/<WatchApp>.app/} and companion-nested
 * {@code Payload/<iOSApp>.app/Watch/<WatchApp>.app/} layouts, Mach-O slice headers
 * ({@code arm64}, {@code arm64_32}, universal {@code FAT_MAGIC}/{@code FAT_MAGIC_64}),
 * {@code _CodeSignature/CodeResources}, and optional embedded {@code .mobileprovision} CMS
 * metadata + Watch UDID matching.</p>
 */
final class WatchAppPackageValidator {
    static final long MAX_COMPRESSED_IPA_BYTES = 128L * 1024 * 1024;
    static final long MAX_UNCOMPRESSED_BYTES = 512L * 1024 * 1024;
    static final int MAX_ENTRIES = 8_192;
    static final int MAX_INFO_PLIST_BYTES = 1024 * 1024;
    static final int MAX_EMBEDDED_PROFILE_BYTES = 192 * 1024;
    static final long MAX_PLACEHOLDER_UNCOMPRESSED_BYTES = 4L * 1024 * 1024;

    private static final int EOCD_SIG = 0x06054B50;
    private static final int CDH_SIG = 0x02014B50;
    private static final int LFH_SIG = 0x04034B50;
    private static final int ZIP64_EOCD_LOCATOR_SIG = 0x07064B50;
    private static final int MAX_EOCD_SEARCH_BYTES = 65_535 + 22;

    private static final int MH_MAGIC = 0xFEEDFACE;
    private static final int MH_MAGIC_64 = 0xFEEDFACF;
    private static final int FAT_MAGIC = 0xCAFEBABE;
    private static final int FAT_MAGIC_64 = 0xCAFEBABF;
    private static final int CPU_TYPE_ARM64 = 0x0100000C;
    private static final int CPU_TYPE_ARM64_32 = 0x0200000C;
    private static final int MAX_MACHO_HEADER_READ = 16 * 1024;

    private static final int MAX_XML_PLIST_DEPTH = 32;
    private static final int MAX_XML_PLIST_NODES = 16_384;
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile(
            "&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|lt|gt|quot|apos|amp);");

    enum ProfileUdidStatus {
        MATCHED,
        MISMATCH,
        ENTERPRISE,
        UNCHECKED,
        NONE
    }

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

    record ZipCentralEntry(
            String normalizedPath,
            boolean directory,
            int method,
            int flags,
            long crc32,
            long compressedSize,
            long uncompressedSize,
            long localHeaderOffset,
            int posixMode,
            boolean hasExplicitPosixMode,
            int dosTime,
            int dosDate) {
    }

    record InspectionResult(
            String bundleId,
            String displayName,
            String shortVersion,
            String bundleVersion,
            String minimumOsVersion,
            String watchAppSourcePrefix,
            String watchAppBundleDirName,
            boolean watchKit2,
            Object requiredCapabilities,
            ProfileUdidStatus profileUdidStatus,
            boolean hasEmbeddedProfile,
            long archiveFileSize,
            long totalUncompressedBytes,
            List<ZipCentralEntry> entries,
            Set<String> executablePaths) {
        InspectionResult {
            entries = List.copyOf(entries);
            executablePaths = Collections.unmodifiableSet(new LinkedHashSet<>(executablePaths));
        }

        @Override
        public String toString() {
            return "InspectionResult[entries=" + entries.size()
                    + ", watchKit2=" + watchKit2
                    + ", udidStatus=" + profileUdidStatus + "]";
        }
    }

    private WatchAppPackageValidator() {
    }

    static InspectionResult inspect(Path ipaPath, String observedWatchUdid) throws IOException {
        return inspect(ipaPath, observedWatchUdid, System.currentTimeMillis());
    }

    static InspectionResult inspect(Path ipaPath, String observedWatchUdid, long nowMs) throws IOException {
        if (ipaPath == null) {
            throw new ValidationException("INVALID_PACKAGE", "Package path is absent");
        }
        if (Files.isSymbolicLink(ipaPath) || !Files.isRegularFile(ipaPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new ValidationException("INVALID_PACKAGE", "Package must be a regular non-symlink file");
        }
        long fileSize = Files.size(ipaPath);
        if (fileSize < 22L || fileSize > MAX_COMPRESSED_IPA_BYTES) {
            throw new ValidationException("PACKAGE_TOO_LARGE",
                    "Package size must be between 22 bytes and 128 MiB");
        }

        try (FileChannel channel = FileChannel.open(ipaPath, StandardOpenOption.READ)) {
            ParsedCentralDirectory cd = readCentralDirectory(channel, fileSize);

            // Locate Watch .app root: either Payload/<WatchApp>.app/ or Payload/<iOSApp>.app/Watch/<WatchApp>.app/
            WatchAppLocation location = locateWatchApp(channel, cd.entriesByPath);
            String prefix = location.sourcePrefix;
            String bundleDirName = location.bundleDirName;

            // Parse Info.plist
            ZipCentralEntry infoEntry = cd.entriesByPath.get(prefix + "Info.plist");
            if (infoEntry == null || infoEntry.directory()) {
                throw new ValidationException("MISSING_INFO_PLIST", "Watch app is missing Info.plist");
            }
            byte[] infoBytes = readEntryBytesBounded(channel, infoEntry, MAX_INFO_PLIST_BYTES);
            Object infoRoot = null;
            String bundleId;
            String displayName;
            String shortVersion;
            String bundleVersion;
            String minimumOsVersion;
            String executableName;
            boolean standalone;
            boolean watchKit2;
            Object requiredCapabilities;
            try {
                infoRoot = parsePlist(infoBytes, MAX_INFO_PLIST_BYTES);
                if (!(infoRoot instanceof Map<?, ?> info)) {
                    throw new ValidationException("INVALID_INFO_PLIST", "Info.plist root is not a dictionary");
                }
                Object rawBid = info.get("CFBundleIdentifier");
                if (!(rawBid instanceof String bid) || !AppSyncConduitCodec.validBundleId(bid)) {
                    throw new ValidationException("INVALID_BUNDLE_ID", "Invalid or missing CFBundleIdentifier");
                }
                bundleId = bid;
                standalone = Boolean.TRUE.equals(info.get("WKApplication"));
                watchKit2 = Boolean.TRUE.equals(info.get("WKWatchKitApp"));
                if (!standalone && !watchKit2) {
                    throw new ValidationException("NOT_WATCH_APP",
                            "Package Info.plist declares neither WKApplication nor WKWatchKitApp");
                }
                Object rawExec = info.get("CFBundleExecutable");
                if (!(rawExec instanceof String exec) || !isSafeSingleFileName(exec)) {
                    throw new ValidationException("MISSING_EXECUTABLE", "Invalid or missing CFBundleExecutable");
                }
                executableName = exec;
                String rawDisplay = info.get("CFBundleDisplayName") instanceof String s ? s
                        : (info.get("CFBundleName") instanceof String s ? s : null);
                displayName = AppSyncConduitCodec.sanitizeOptional(rawDisplay, 160);
                if (displayName == null) {
                    displayName = bundleDirName.endsWith(".app")
                            ? bundleDirName.substring(0, bundleDirName.length() - 4)
                            : bundleDirName;
                }
                shortVersion = AppSyncConduitCodec.sanitizeOptional(
                        info.get("CFBundleShortVersionString") instanceof String s ? s : null, 64);
                bundleVersion = AppSyncConduitCodec.sanitizeOptional(
                        info.get("CFBundleVersion") instanceof String s ? s : null, 64);
                minimumOsVersion = AppSyncConduitCodec.sanitizeOptional(
                        info.get("MinimumOSVersion") instanceof String s ? s : null, 32);
                requiredCapabilities = sanitizeRequiredCapabilities(info.get("UIRequiredDeviceCapabilities"));
            } finally {
                Arrays.fill(infoBytes, (byte) 0);
                IdsMessageProtectionIdentity.wipeValues(infoRoot);
            }

            // Verify _CodeSignature/CodeResources exists and is non-empty.
            ZipCentralEntry codeResources = cd.entriesByPath.get(prefix + "_CodeSignature/CodeResources");
            if (codeResources == null || codeResources.directory() || codeResources.uncompressedSize() <= 0L) {
                throw new ValidationException("UNSIGNED_APP",
                        "Watch app is missing _CodeSignature/CodeResources");
            }

            // Validate main Watch app Mach-O slice (arm64 / arm64_32 / FAT).
            Set<String> executablePaths = new LinkedHashSet<>();
            String mainExecPath = prefix + executableName;
            ZipCentralEntry mainExecEntry = cd.entriesByPath.get(mainExecPath);
            if (mainExecEntry == null || mainExecEntry.directory() || mainExecEntry.uncompressedSize() < 28L) {
                throw new ValidationException("MISSING_EXECUTABLE", "Main Watch executable is missing");
            }
            validateMachOEntry(channel, mainExecEntry, "Main Watch executable");
            executablePaths.add(mainExecPath);

            // For WatchKit 2 apps (WKWatchKitApp=true), validate PlugIns/*.appex/ extension(s).
            if (watchKit2) {
                validateWatchKit2Plugins(channel, prefix, cd.entriesByPath, executablePaths, !standalone);
            } else {
                // Even standalone apps may include optional PlugIns/*.appex extensions; mark their executables too.
                validateWatchKit2Plugins(channel, prefix, cd.entriesByPath, executablePaths, false);
            }

            // Inspect optional embedded.mobileprovision
            ProfileUdidStatus udidStatus = ProfileUdidStatus.NONE;
            boolean hasEmbeddedProfile = false;
            ZipCentralEntry profileEntry = cd.entriesByPath.get(prefix + "embedded.mobileprovision");
            if (profileEntry != null && !profileEntry.directory()) {
                if (profileEntry.uncompressedSize() <= 0L
                        || profileEntry.uncompressedSize() > MAX_EMBEDDED_PROFILE_BYTES) {
                    throw new ValidationException("INVALID_PROFILE",
                            "Embedded provisioning profile exceeds 192 KiB cap");
                }
                byte[] profileBytes = readEntryBytesBounded(channel, profileEntry, MAX_EMBEDDED_PROFILE_BYTES);
                try {
                    WatchAppInstallCodec.ProfileInspection profileInfo =
                            WatchAppInstallCodec.inspectMobileProvision(profileBytes, observedWatchUdid, nowMs);
                    if (profileInfo.summary().expired()) {
                        throw new ValidationException("PROFILE_EXPIRED",
                                "Embedded provisioning profile has expired");
                    }
                    udidStatus = profileInfo.udidStatus();
                    hasEmbeddedProfile = true;
                } catch (ValidationException ve) {
                    throw ve;
                } catch (IllegalArgumentException malformedProfile) {
                    throw new ValidationException("INVALID_PROFILE",
                            "Embedded provisioning profile is malformed", malformedProfile);
                } finally {
                    Arrays.fill(profileBytes, (byte) 0);
                }
            }

            return new InspectionResult(
                    bundleId,
                    displayName,
                    shortVersion,
                    bundleVersion,
                    minimumOsVersion,
                    prefix,
                    bundleDirName,
                    watchKit2 && !standalone,
                    requiredCapabilities,
                    udidStatus,
                    hasEmbeddedProfile,
                    fileSize,
                    cd.totalUncompressedBytes,
                    cd.entries,
                    executablePaths);
        }
    }

    static byte[] readEmbeddedProfileBounded(Path ipaPath, InspectionResult inspection) throws IOException {
        if (ipaPath == null || inspection == null || !inspection.hasEmbeddedProfile()) {
            return null;
        }
        String targetPath = inspection.watchAppSourcePrefix() + "embedded.mobileprovision";
        ZipCentralEntry entry = null;
        for (ZipCentralEntry candidate : inspection.entries()) {
            if (targetPath.equals(candidate.normalizedPath())) {
                entry = candidate;
                break;
            }
        }
        if (entry == null || entry.directory()) {
            return null;
        }
        try (FileChannel channel = FileChannel.open(ipaPath, StandardOpenOption.READ)) {
            return readEntryBytesBounded(channel, entry, MAX_EMBEDDED_PROFILE_BYTES);
        }
    }

    private static void validateWatchKit2Plugins(
            FileChannel channel,
            String watchAppPrefix,
            Map<String, ZipCentralEntry> entriesByPath,
            Set<String> executablePaths,
            boolean requireAtLeastOne) throws IOException {
        String pluginsPrefix = watchAppPrefix + "PlugIns/";
        Set<String> appexPrefixes = new LinkedHashSet<>();
        for (String path : entriesByPath.keySet()) {
            if (!path.startsWith(pluginsPrefix)) {
                continue;
            }
            String rem = path.substring(pluginsPrefix.length());
            int slash = rem.indexOf('/');
            if (slash > 0) {
                String dir = rem.substring(0, slash);
                if (dir.endsWith(".appex") && isSafeSingleFileName(dir)) {
                    appexPrefixes.add(pluginsPrefix + dir + "/");
                }
            }
        }
        if (requireAtLeastOne && appexPrefixes.isEmpty()) {
            throw new ValidationException("MISSING_WATCHKIT_EXTENSION",
                    "WatchKit 2 app is missing PlugIns/*.appex extension");
        }
        for (String appexPrefix : appexPrefixes) {
            ZipCentralEntry extInfo = entriesByPath.get(appexPrefix + "Info.plist");
            if (extInfo == null || extInfo.directory()) {
                if (requireAtLeastOne) {
                    throw new ValidationException("INVALID_WATCHKIT_EXTENSION",
                            "WatchKit extension is missing Info.plist");
                }
                continue;
            }
            byte[] extInfoBytes = readEntryBytesBounded(channel, extInfo, MAX_INFO_PLIST_BYTES);
            Object decoded = null;
            String extExecName;
            try {
                decoded = parsePlist(extInfoBytes, MAX_INFO_PLIST_BYTES);
                if (!(decoded instanceof Map<?, ?> map)
                        || !(map.get("CFBundleExecutable") instanceof String exec)
                        || !isSafeSingleFileName(exec)) {
                    throw new ValidationException("INVALID_WATCHKIT_EXTENSION",
                            "WatchKit extension Info.plist is missing CFBundleExecutable");
                }
                extExecName = exec;
            } finally {
                Arrays.fill(extInfoBytes, (byte) 0);
                IdsMessageProtectionIdentity.wipeValues(decoded);
            }
            String extExecPath = appexPrefix + extExecName;
            ZipCentralEntry extExec = entriesByPath.get(extExecPath);
            if (extExec == null || extExec.directory()) {
                throw new ValidationException("INVALID_WATCHKIT_EXTENSION",
                        "WatchKit extension binary is missing");
            }
            validateMachOEntry(channel, extExec, "WatchKit extension binary");
            executablePaths.add(extExecPath);
        }
    }

    private record WatchAppLocation(String sourcePrefix, String bundleDirName) { }

    private static WatchAppLocation locateWatchApp(
            FileChannel channel,
            Map<String, ZipCentralEntry> entriesByPath) throws IOException {
        Set<String> topLevelApps = new LinkedHashSet<>();
        Set<String> nestedWatchApps = new LinkedHashSet<>();
        for (String path : entriesByPath.keySet()) {
            if (!path.startsWith("Payload/")) {
                continue;
            }
            String rest = path.substring("Payload/".length());
            int firstSlash = rest.indexOf('/');
            if (firstSlash <= 0) {
                continue;
            }
            String topDir = rest.substring(0, firstSlash);
            if (!topDir.endsWith(".app") || !isSafeSingleFileName(topDir)) {
                continue;
            }
            String topPrefix = "Payload/" + topDir + "/";
            topLevelApps.add(topPrefix);
            String inside = rest.substring(firstSlash + 1);
            if (inside.startsWith("Watch/")) {
                String watchRest = inside.substring("Watch/".length());
                int watchSlash = watchRest.indexOf('/');
                if (watchSlash > 0) {
                    String watchDir = watchRest.substring(0, watchSlash);
                    if (watchDir.endsWith(".app") && isSafeSingleFileName(watchDir)) {
                        nestedWatchApps.add(topPrefix + "Watch/" + watchDir + "/");
                    }
                }
            }
        }

        // Prefer companion-nested Payload/<iOSApp>.app/Watch/<WatchApp>.app/ when present.
        if (!nestedWatchApps.isEmpty()) {
            if (nestedWatchApps.size() > 1) {
                throw new ValidationException("AMBIGUOUS_WATCH_APP",
                        "Multiple nested Watch apps found in Payload/*/Watch/");
            }
            String nested = nestedWatchApps.iterator().next();
            String dirName = extractBundleDirName(nested);
            return new WatchAppLocation(nested, dirName);
        }

        // Otherwise check direct Payload/<WatchApp>.app/
        if (topLevelApps.isEmpty()) {
            throw new ValidationException("NO_WATCH_APP", "No Payload/*.app bundle found in archive");
        }
        if (topLevelApps.size() > 1) {
            throw new ValidationException("AMBIGUOUS_WATCH_APP",
                    "Multiple top-level .app bundles found in Payload/");
        }
        String direct = topLevelApps.iterator().next();
        return new WatchAppLocation(direct, extractBundleDirName(direct));
    }

    private static String extractBundleDirName(String prefix) {
        String withoutTrailing = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        int lastSlash = withoutTrailing.lastIndexOf('/');
        return lastSlash >= 0 ? withoutTrailing.substring(lastSlash + 1) : withoutTrailing;
    }

    // -------------------------------------------------------------------------
    // Mach-O slice header verification (arm64, arm64_32, FAT_MAGIC, FAT_MAGIC_64)
    // -------------------------------------------------------------------------

    private static void validateMachOEntry(FileChannel channel, ZipCentralEntry entry, String label)
            throws IOException {
        int toRead = (int) Math.min(entry.uncompressedSize(), MAX_MACHO_HEADER_READ);
        byte[] header = readEntryPrefixBounded(channel, entry, toRead);
        try {
            if (!isValidWatchMachO(header)) {
                throw new ValidationException("INVALID_ARCHITECTURE",
                        label + " does not contain a valid watchOS arm64 or arm64_32 Mach-O slice");
            }
        } finally {
            Arrays.fill(header, (byte) 0);
        }
    }

    static boolean isValidWatchMachO(byte[] header) {
        if (header == null || header.length < 8) {
            return false;
        }
        int magicLe = readU32Le(header, 0);
        if (magicLe == MH_MAGIC_64) {
            int cpuType = readU32Le(header, 4);
            return cpuType == CPU_TYPE_ARM64;
        }
        if (magicLe == MH_MAGIC) {
            int cpuType = readU32Le(header, 4);
            return cpuType == CPU_TYPE_ARM64_32;
        }
        int magicBe = readU32Be(header, 0);
        if (magicBe == FAT_MAGIC || magicBe == FAT_MAGIC_64) {
            int nfatArch = readU32Be(header, 4);
            if (nfatArch < 1 || nfatArch > 16) {
                return false;
            }
            int stride = magicBe == FAT_MAGIC_64 ? 32 : 20;
            if (8L + (long) nfatArch * stride > header.length) {
                return false;
            }
            for (int i = 0; i < nfatArch; i++) {
                int cpuType = readU32Be(header, 8 + i * stride);
                if (cpuType == CPU_TYPE_ARM64 || cpuType == CPU_TYPE_ARM64_32) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Streaming Central Directory & bounded entry reader
    // -------------------------------------------------------------------------

    private record ParsedCentralDirectory(
            List<ZipCentralEntry> entries,
            Map<String, ZipCentralEntry> entriesByPath,
            long totalUncompressedBytes) {
    }

    private static ParsedCentralDirectory readCentralDirectory(FileChannel channel, long fileSize)
            throws IOException {
        int searchLen = (int) Math.min(fileSize, MAX_EOCD_SEARCH_BYTES);
        long searchStart = fileSize - searchLen;
        byte[] tail = new byte[searchLen];
        readFullyAt(channel, searchStart, tail, 0, searchLen);

        int eocdPos = -1;
        for (int i = searchLen - 22; i >= 0; i--) {
            if (readU32Le(tail, i) == EOCD_SIG) {
                int commentLen = readU16Le(tail, i + 20);
                if (i + 22 + commentLen == searchLen) {
                    eocdPos = i;
                    break;
                }
            }
        }
        if (eocdPos < 0) {
            throw new ValidationException("INVALID_ZIP", "Archive is missing End of Central Directory");
        }
        // Reject ZIP64 EOCD locator immediately preceding EOCD.
        if (eocdPos >= 20 && readU32Le(tail, eocdPos - 20) == ZIP64_EOCD_LOCATOR_SIG) {
            throw new ValidationException("UNSUPPORTED_ZIP64", "ZIP64 archives are not supported");
        }
        int diskNumber = readU16Le(tail, eocdPos + 4);
        int cdStartDisk = readU16Le(tail, eocdPos + 6);
        int entriesOnDisk = readU16Le(tail, eocdPos + 8);
        int totalEntries = readU16Le(tail, eocdPos + 10);
        long cdSize = readU32LeUnsigned(tail, eocdPos + 12);
        long cdOffset = readU32LeUnsigned(tail, eocdPos + 16);

        if (diskNumber != 0 || cdStartDisk != 0 || entriesOnDisk != totalEntries) {
            throw new ValidationException("UNSUPPORTED_ZIP", "Multi-disk ZIP archives are not supported");
        }
        if (totalEntries == 0xFFFF || cdSize == 0xFFFF_FFFFL || cdOffset == 0xFFFF_FFFFL) {
            throw new ValidationException("UNSUPPORTED_ZIP64", "ZIP64 archives are not supported");
        }
        if (totalEntries <= 0 || totalEntries > MAX_ENTRIES) {
            throw new ValidationException("TOO_MANY_ENTRIES",
                    "Archive entry count out of bounds: " + totalEntries);
        }
        if (cdOffset + cdSize > searchStart + eocdPos || cdSize > 16L * 1024 * 1024) {
            throw new ValidationException("INVALID_ZIP", "Central Directory bounds are invalid");
        }

        List<ZipCentralEntry> entries = new ArrayList<>(totalEntries);
        Map<String, ZipCentralEntry> byPath = new LinkedHashMap<>(totalEntries * 2);
        long totalUncompressed = 0L;
        long pos = cdOffset;
        long cdEnd = cdOffset + cdSize;
        byte[] headerBuf = new byte[46];

        for (int i = 0; i < totalEntries; i++) {
            if (pos + 46L > cdEnd) {
                throw new ValidationException("INVALID_ZIP", "Truncated Central Directory record");
            }
            readFullyAt(channel, pos, headerBuf, 0, 46);
            if (readU32Le(headerBuf, 0) != CDH_SIG) {
                throw new ValidationException("INVALID_ZIP", "Invalid Central Directory signature");
            }
            int versionMadeBy = readU16Le(headerBuf, 4);
            int flags = readU16Le(headerBuf, 8);
            int method = readU16Le(headerBuf, 10);
            int dosTime = readU16Le(headerBuf, 12);
            int dosDate = readU16Le(headerBuf, 14);
            long crc32 = readU32LeUnsigned(headerBuf, 16);
            long compSize = readU32LeUnsigned(headerBuf, 20);
            long uncompSize = readU32LeUnsigned(headerBuf, 24);
            int nameLen = readU16Le(headerBuf, 28);
            int extraLen = readU16Le(headerBuf, 30);
            int commentLen = readU16Le(headerBuf, 32);
            long extAttrs = readU32LeUnsigned(headerBuf, 38);
            long localOffset = readU32LeUnsigned(headerBuf, 42);

            if ((flags & 0x0001) != 0) {
                throw new ValidationException("ENCRYPTED_ENTRY", "Encrypted ZIP entries are not supported");
            }
            if (method != 0 && method != 8) {
                throw new ValidationException("UNSUPPORTED_COMPRESSION",
                        "Unsupported ZIP compression method: " + method);
            }
            if (compSize == 0xFFFF_FFFFL || uncompSize == 0xFFFF_FFFFL || localOffset == 0xFFFF_FFFFL) {
                throw new ValidationException("UNSUPPORTED_ZIP64", "ZIP64 entries are not supported");
            }
            if (nameLen <= 0 || nameLen > 4096) {
                throw new ValidationException("INVALID_PATH", "Invalid ZIP entry path length");
            }
            long recordEnd = pos + 46L + nameLen + extraLen + commentLen;
            if (recordEnd > cdEnd) {
                throw new ValidationException("INVALID_ZIP", "Central Directory entry extends past end");
            }
            byte[] nameBytes = new byte[nameLen];
            readFullyAt(channel, pos + 46L, nameBytes, 0, nameLen);
            String rawName = new String(nameBytes, StandardCharsets.UTF_8);

            // Check for ZIP64 extra field (header ID 0x0001) even if sizes fit u32.
            if (extraLen > 0) {
                byte[] extraBytes = new byte[extraLen];
                readFullyAt(channel, pos + 46L + nameLen, extraBytes, 0, extraLen);
                if (containsZip64Extra(extraBytes)) {
                    throw new ValidationException("UNSUPPORTED_ZIP64", "ZIP64 extra field is not supported");
                }
            }

            String normalized = validateAndNormalizeZipPath(rawName);
            boolean isUnix = (versionMadeBy >>> 8) == 3;
            int posixMode = isUnix ? (int) ((extAttrs >>> 16) & 0xFFFFL) : 0;
            boolean hasExplicitPosix = isUnix && posixMode != 0;
            if (hasExplicitPosix && (posixMode & 0170000) == 0120000) {
                throw new ValidationException("SYMLINK_NOT_ALLOWED",
                        "Symbolic links are not permitted in Watch app packages");
            }
            boolean isDir = normalized.endsWith("/")
                    || (hasExplicitPosix && (posixMode & 0170000) == 0040000);
            if (isDir && !normalized.endsWith("/")) {
                normalized = normalized + "/";
            }
            if (localOffset + 30L + compSize > cdOffset) {
                throw new ValidationException("INVALID_ZIP", "Entry data bounds exceed archive");
            }
            totalUncompressed += uncompSize;
            if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                throw new ValidationException("UNCOMPRESSED_TOO_LARGE",
                        "Package uncompressed size exceeds 512 MiB limit");
            }
            if (byPath.containsKey(normalized)) {
                throw new ValidationException("DUPLICATE_ENTRY", "Duplicate ZIP entry path");
            }
            ZipCentralEntry entry = new ZipCentralEntry(
                    normalized, isDir, method, flags, crc32, compSize, uncompSize,
                    localOffset, posixMode, hasExplicitPosix, dosTime, dosDate);
            entries.add(entry);
            byPath.put(normalized, entry);
            pos = recordEnd;
        }
        return new ParsedCentralDirectory(entries, byPath, totalUncompressed);
    }

    private static boolean containsZip64Extra(byte[] extra) {
        int off = 0;
        while (off + 4 <= extra.length) {
            int headerId = readU16Le(extra, off);
            int dataSize = readU16Le(extra, off + 2);
            if (headerId == 0x0001) {
                return true;
            }
            off += 4 + dataSize;
        }
        return false;
    }

    static String validateAndNormalizeZipPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.length() > 1024) {
            throw new ValidationException("INVALID_PATH", "Invalid ZIP entry path");
        }
        if (rawPath.startsWith("/") || rawPath.indexOf('\\') >= 0 || rawPath.indexOf('\0') >= 0) {
            throw new ValidationException("UNSAFE_PATH", "Unsafe ZIP entry path");
        }
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new ValidationException("UNSAFE_PATH", "Control character in ZIP entry path");
            }
        }
        boolean trailingSlash = rawPath.endsWith("/");
        String body = trailingSlash ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        if (body.isEmpty() || body.contains("//")) {
            throw new ValidationException("UNSAFE_PATH", "Empty or double-slash segment in ZIP path");
        }
        String[] segments = body.split("/", -1);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new ValidationException("PATH_TRAVERSAL", "Path traversal segment in ZIP path");
            }
        }
        return rawPath;
    }

    private static boolean isSafeSingleFileName(String name) {
        if (name == null || name.isEmpty() || name.length() > 255) {
            return false;
        }
        if (".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    static long resolveLocalDataOffset(FileChannel channel, ZipCentralEntry entry) throws IOException {
        byte[] lfh = new byte[30];
        readFullyAt(channel, entry.localHeaderOffset(), lfh, 0, 30);
        if (readU32Le(lfh, 0) != LFH_SIG) {
            throw new ValidationException("INVALID_ZIP", "Invalid Local File Header signature");
        }
        int nameLen = readU16Le(lfh, 26);
        int extraLen = readU16Le(lfh, 28);
        return entry.localHeaderOffset() + 30L + nameLen + extraLen;
    }

    static byte[] readEntryBytesBounded(FileChannel channel, ZipCentralEntry entry, int maxBytes)
            throws IOException {
        if (entry.uncompressedSize() > maxBytes) {
            throw new ValidationException("ENTRY_TOO_LARGE", "Archive entry exceeds metadata size cap");
        }
        long dataOffset = resolveLocalDataOffset(channel, entry);
        if (entry.method() == 0) {
            if (entry.compressedSize() != entry.uncompressedSize() || entry.compressedSize() > maxBytes) {
                throw new ValidationException("INVALID_ZIP", "Stored entry size mismatch");
            }
            byte[] out = new byte[(int) entry.compressedSize()];
            readFullyAt(channel, dataOffset, out, 0, out.length);
            return out;
        }
        // Deflate (method 8): inflate strictly within maxBytes (preventing ZIP bombs even if CD lies).
        Inflater inflater = new Inflater(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(entry.uncompressedSize(), 32 * 1024));
        byte[] inBuf = new byte[16 * 1024];
        byte[] outBuf = new byte[16 * 1024];
        long remaining = entry.compressedSize();
        long pos = dataOffset;
        try {
            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    if (remaining <= 0L) {
                        break;
                    }
                    int chunk = (int) Math.min(inBuf.length, remaining);
                    readFullyAt(channel, pos, inBuf, 0, chunk);
                    pos += chunk;
                    remaining -= chunk;
                    inflater.setInput(inBuf, 0, chunk);
                }
                int n;
                try {
                    n = inflater.inflate(outBuf);
                } catch (DataFormatException badDeflate) {
                    throw new ValidationException("INVALID_ZIP", "Corrupt deflate stream", badDeflate);
                }
                if (n > 0) {
                    if (out.size() + n > maxBytes) {
                        throw new ValidationException("ENTRY_TOO_LARGE",
                                "Inflated entry exceeded declared/maximum size bound");
                    }
                    out.write(outBuf, 0, n);
                } else if (inflater.needsDictionary()) {
                    throw new ValidationException("INVALID_ZIP", "Unexpected deflate preset dictionary");
                } else if (remaining <= 0L && inflater.needsInput()) {
                    break;
                }
            }
            if (!inflater.finished()) {
                throw new ValidationException("INVALID_ZIP", "Truncated deflate stream");
            }
            return out.toByteArray();
        } finally {
            inflater.end();
            Arrays.fill(inBuf, (byte) 0);
            Arrays.fill(outBuf, (byte) 0);
        }
    }

    private static byte[] readEntryPrefixBounded(FileChannel channel, ZipCentralEntry entry, int prefixBytes)
            throws IOException {
        if (prefixBytes <= 0) {
            return new byte[0];
        }
        long dataOffset = resolveLocalDataOffset(channel, entry);
        if (entry.method() == 0) {
            int take = (int) Math.min(prefixBytes, entry.compressedSize());
            byte[] out = new byte[take];
            readFullyAt(channel, dataOffset, out, 0, take);
            return out;
        }
        Inflater inflater = new Inflater(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream(prefixBytes);
        byte[] inBuf = new byte[8 * 1024];
        byte[] outBuf = new byte[4 * 1024];
        long remaining = entry.compressedSize();
        long pos = dataOffset;
        try {
            while (!inflater.finished() && out.size() < prefixBytes) {
                if (inflater.needsInput()) {
                    if (remaining <= 0L) {
                        break;
                    }
                    int chunk = (int) Math.min(inBuf.length, remaining);
                    readFullyAt(channel, pos, inBuf, 0, chunk);
                    pos += chunk;
                    remaining -= chunk;
                    inflater.setInput(inBuf, 0, chunk);
                }
                int want = Math.min(outBuf.length, prefixBytes - out.size());
                int n;
                try {
                    n = inflater.inflate(outBuf, 0, want);
                } catch (DataFormatException badDeflate) {
                    throw new ValidationException("INVALID_ZIP", "Corrupt deflate stream", badDeflate);
                }
                if (n > 0) {
                    out.write(outBuf, 0, n);
                } else if (inflater.needsDictionary() || (remaining <= 0L && inflater.needsInput())) {
                    break;
                }
            }
            return out.toByteArray();
        } finally {
            inflater.end();
            Arrays.fill(inBuf, (byte) 0);
            Arrays.fill(outBuf, (byte) 0);
        }
    }

    private static Object sanitizeRequiredCapabilities(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (out.size() >= 32) break;
                if (item instanceof String cap) {
                    String clean = AppSyncConduitCodec.sanitizeOptional(cap, 64);
                    if (clean != null) {
                        out.add(clean);
                    }
                }
            }
            return out.isEmpty() ? null : Collections.unmodifiableList(out);
        }
        if (raw instanceof Map<?, ?> map) {
            Map<String, Boolean> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (out.size() >= 32) break;
                if (entry.getKey() instanceof String key && entry.getValue() instanceof Boolean val) {
                    String clean = AppSyncConduitCodec.sanitizeOptional(key, 64);
                    if (clean != null) {
                        out.put(clean, val);
                    }
                }
            }
            return out.isEmpty() ? null : Collections.unmodifiableMap(out);
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Dual bplist00 + zero-DOM XML Plist 1.0 parser (accepts <!DOCTYPE plist>)
    // -------------------------------------------------------------------------

    static Object parsePlist(byte[] bytes, int maxBytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > maxBytes) {
            throw new ValidationException("INVALID_PLIST", "Plist size out of bounds");
        }
        if (bytes.length >= 8
                && bytes[0] == 'b' && bytes[1] == 'p' && bytes[2] == 'l' && bytes[3] == 'i'
                && bytes[4] == 's' && bytes[5] == 't' && bytes[6] == '0' && bytes[7] == '0') {
            return AppleBinaryPropertyList.decodeBounded(bytes, maxBytes, MAX_XML_PLIST_NODES);
        }
        return parseXmlPlist(bytes, maxBytes);
    }

    static Object parseXmlPlist(byte[] xmlBytes, int maxBytes) throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0 || xmlBytes.length > maxBytes) {
            throw new IOException("Invalid XML plist size");
        }
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        if (!xml.isEmpty() && xml.charAt(0) == '\uFEFF') {
            xml = xml.substring(1);
        }
        XmlPlistCursor cursor = new XmlPlistCursor(xml);
        cursor.skipProlog();
        XmlTag rootTag = cursor.readStartTag();
        if (!"plist".equals(rootTag.name()) || rootTag.selfClosing()) {
            throw new IOException("Expected non-empty <plist> root element");
        }
        Object value = cursor.readValue(0);
        cursor.readEndTag("plist");
        return value;
    }

    private record XmlTag(String name, boolean selfClosing) { }

    private static final class XmlPlistCursor {
        private final String xml;
        private int pos;
        private int nodes;

        XmlPlistCursor(String xml) {
            this.xml = xml;
        }

        void skipProlog() throws IOException {
            while (true) {
                skipWhitespace();
                if (pos >= xml.length()) {
                    throw new IOException("Unexpected EOF in XML plist");
                }
                if (xml.startsWith("<?", pos)) {
                    int end = xml.indexOf("?>", pos + 2);
                    if (end < 0) throw new IOException("Unterminated XML processing instruction");
                    pos = end + 2;
                } else if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) throw new IOException("Unterminated XML comment");
                    pos = end + 3;
                } else if (xml.startsWith("<!DOCTYPE", pos) || xml.startsWith("<!doctype", pos)) {
                    int end = xml.indexOf('>', pos + 9);
                    if (end < 0) throw new IOException("Unterminated DOCTYPE");
                    // Reject internal DTD subset `[...]` outright (zero XXE surface).
                    if (xml.substring(pos + 9, end).indexOf('[') >= 0) {
                        throw new IOException("Internal DTD subset is not permitted");
                    }
                    pos = end + 1;
                } else {
                    return;
                }
            }
        }

        XmlTag readStartTag() throws IOException {
            skipWhitespaceAndComments();
            if (pos >= xml.length() || xml.charAt(pos) != '<'
                    || (pos + 1 < xml.length() && xml.charAt(pos + 1) == '/')) {
                throw new IOException("Expected XML start tag");
            }
            int end = xml.indexOf('>', pos + 1);
            if (end < 0) {
                throw new IOException("Unterminated XML tag");
            }
            String inside = xml.substring(pos + 1, end).trim();
            boolean selfClosing = inside.endsWith("/");
            if (selfClosing) {
                inside = inside.substring(0, inside.length() - 1).trim();
            }
            int space = indexOfWhitespace(inside);
            String name = space >= 0 ? inside.substring(0, space) : inside;
            if (name.isEmpty()) {
                throw new IOException("Empty XML start tag");
            }
            pos = end + 1;
            return new XmlTag(name, selfClosing);
        }

        boolean tryConsumeEndTag(String tag) throws IOException {
            skipWhitespaceAndComments();
            if (!xml.startsWith("</", pos)) {
                return false;
            }
            int end = xml.indexOf('>', pos + 2);
            if (end < 0) {
                throw new IOException("Unterminated closing tag </" + tag + ">");
            }
            String name = xml.substring(pos + 2, end).trim();
            if (!tag.equals(name)) {
                return false;
            }
            pos = end + 1;
            return true;
        }

        Object readValue(int depth) throws IOException {
            if (depth > MAX_XML_PLIST_DEPTH) {
                throw new IOException("XML plist nesting limit exceeded");
            }
            if (++nodes > MAX_XML_PLIST_NODES) {
                throw new IOException("XML plist node limit exceeded");
            }
            XmlTag open = readStartTag();
            String tag = open.name();
            boolean selfClosing = open.selfClosing();

            return switch (tag) {
                case "true" -> {
                    if (!selfClosing) readEndTag("true");
                    yield Boolean.TRUE;
                }
                case "false" -> {
                    if (!selfClosing) readEndTag("false");
                    yield Boolean.FALSE;
                }
                case "string", "date" -> selfClosing ? "" : readScalarTextUntilEndTag(tag);
                case "integer" -> {
                    String num = selfClosing ? "0" : readScalarTextUntilEndTag("integer").trim();
                    try {
                        yield Long.valueOf(num);
                    } catch (NumberFormatException bad) {
                        throw new IOException("Invalid plist integer", bad);
                    }
                }
                case "real" -> {
                    String num = selfClosing ? "0" : readScalarTextUntilEndTag("real").trim();
                    try {
                        double parsed = Double.parseDouble(num);
                        if (!Double.isFinite(parsed)) {
                            throw new IOException("Non-finite plist real");
                        }
                        yield Double.valueOf(parsed);
                    } catch (NumberFormatException bad) {
                        throw new IOException("Invalid plist real", bad);
                    }
                }
                case "data" -> {
                    if (selfClosing) {
                        yield new byte[0];
                    }
                    String b64 = WHITESPACE_PATTERN.matcher(readScalarTextUntilEndTag("data")).replaceAll("");
                    try {
                        yield Base64.getDecoder().decode(b64);
                    } catch (IllegalArgumentException bad) {
                        throw new IOException("Invalid plist base64 data", bad);
                    }
                }
                case "dict" -> {
                    Map<String, Object> dict = new LinkedHashMap<>();
                    if (!selfClosing) {
                        while (true) {
                            if (tryConsumeEndTag("dict")) {
                                break;
                            }
                            XmlTag keyTag = readStartTag();
                            if (!"key".equals(keyTag.name())) {
                                throw new IOException("Expected <key> in plist <dict>, got <" + keyTag.name() + ">");
                            }
                            String key = keyTag.selfClosing() ? "" : readScalarTextUntilEndTag("key");
                            Object val = readValue(depth + 1);
                            dict.put(key, val);
                        }
                    }
                    yield dict;
                }
                case "array" -> {
                    List<Object> list = new ArrayList<>();
                    if (!selfClosing) {
                        while (true) {
                            if (tryConsumeEndTag("array")) {
                                break;
                            }
                            list.add(readValue(depth + 1));
                        }
                    }
                    yield list;
                }
                default -> throw new IOException("Unsupported XML plist tag: " + tag);
            };
        }

        private String readScalarTextUntilEndTag(String tag) throws IOException {
            StringBuilder out = new StringBuilder();
            while (pos < xml.length()) {
                int lt = xml.indexOf('<', pos);
                if (lt < 0) {
                    throw new IOException("Missing closing tag </" + tag + ">");
                }
                if (lt > pos) {
                    out.append(decodeXmlEntities(xml.substring(pos, lt)));
                    pos = lt;
                }
                if (xml.startsWith("<![CDATA[", pos)) {
                    int cdataEnd = xml.indexOf("]]>", pos + 9);
                    if (cdataEnd < 0) {
                        throw new IOException("Unterminated CDATA section");
                    }
                    out.append(xml, pos + 9, cdataEnd);
                    pos = cdataEnd + 3;
                } else if (xml.startsWith("<!--", pos)) {
                    int commentEnd = xml.indexOf("-->", pos + 4);
                    if (commentEnd < 0) {
                        throw new IOException("Unterminated XML comment");
                    }
                    pos = commentEnd + 3;
                } else if (xml.startsWith("</", pos)) {
                    int end = xml.indexOf('>', pos + 2);
                    if (end < 0) {
                        throw new IOException("Unterminated closing tag </" + tag + ">");
                    }
                    String closeName = xml.substring(pos + 2, end).trim();
                    if (!tag.equals(closeName)) {
                        throw new IOException("Mismatched closing tag </" + closeName + "> for <" + tag + ">");
                    }
                    pos = end + 1;
                    return out.toString();
                } else {
                    throw new IOException("Unexpected nested tag inside <" + tag + ">");
                }
            }
            throw new IOException("Missing closing tag </" + tag + ">");
        }

        private void readEndTag(String tag) throws IOException {
            if (!tryConsumeEndTag(tag)) {
                throw new IOException("Expected closing tag </" + tag + ">");
            }
        }

        private void skipWhitespaceAndComments() throws IOException {
            while (true) {
                skipWhitespace();
                if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) throw new IOException("Unterminated XML comment");
                    pos = end + 3;
                } else {
                    return;
                }
            }
        }

        private void skipWhitespace() {
            while (pos < xml.length() && Character.isWhitespace(xml.charAt(pos))) {
                pos++;
            }
        }

        private static int indexOfWhitespace(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (Character.isWhitespace(text.charAt(i))) {
                    return i;
                }
            }
            return -1;
        }

        private static String decodeXmlEntities(String raw) {
            if (raw.indexOf('&') < 0) {
                return raw;
            }
            Matcher m = XML_ENTITY_PATTERN.matcher(raw);
            StringBuffer sb = new StringBuffer(raw.length());
            while (m.find()) {
                String token = m.group(1);
                String replacement;
                if (token.startsWith("#x") || token.startsWith("#X")) {
                    int cp = Integer.parseInt(token.substring(2), 16);
                    replacement = Character.isValidCodePoint(cp) && cp != 0 ? new String(Character.toChars(cp)) : "";
                } else if (token.startsWith("#")) {
                    int cp = Integer.parseInt(token.substring(1), 10);
                    replacement = Character.isValidCodePoint(cp) && cp != 0 ? new String(Character.toChars(cp)) : "";
                } else {
                    replacement = switch (token) {
                        case "lt" -> "<";
                        case "gt" -> ">";
                        case "quot" -> "\"";
                        case "apos" -> "'";
                        case "amp" -> "&";
                        default -> m.group(0);
                    };
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(sb);
            return sb.toString();
        }
    }

    // -------------------------------------------------------------------------
    // Low-level FileChannel & endian helpers (API 33 compliant)
    // -------------------------------------------------------------------------

    static void readFullyAt(FileChannel channel, long position, byte[] dst, int offset, int length)
            throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(dst, offset, length);
        long pos = position;
        while (buf.hasRemaining()) {
            int n = channel.read(buf, pos);
            if (n < 0) {
                throw new IOException("Unexpected EOF while reading package");
            }
            pos += n;
        }
    }

    static int readU16Le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    static int readU32Le(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    static long readU32LeUnsigned(byte[] b, int off) {
        return readU32Le(b, off) & 0xFFFF_FFFFL;
    }

    static int readU32Be(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }
}
