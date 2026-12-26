package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

    private static final int MH_MAGIC = 0xFEEDFACE;
    private static final int MH_MAGIC_64 = 0xFEEDFACF;
    private static final int FAT_MAGIC = 0xCAFEBABE;
    private static final int FAT_MAGIC_64 = 0xCAFEBABF;
    private static final int CPU_TYPE_ARM64 = 0x0100000C;
    private static final int CPU_TYPE_ARM64_32 = 0x0200000C;
    private static final int MAX_MACHO_HEADER_READ = 16 * 1024;

    private static final int MAX_XML_PLIST_DEPTH = 32;
    private static final int MAX_XML_PLIST_NODES = 16_384;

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

    private record WatchAppLocation(String sourcePrefix, String bundleDirName) { }

    private record ParsedInfoPlist(
            String bundleId,
            String displayName,
            String shortVersion,
            String bundleVersion,
            String minimumOsVersion,
            String executableName,
            boolean standalone,
            boolean watchKit2,
            Object requiredCapabilities) { }

    private record EmbeddedProfileCheck(ProfileUdidStatus udidStatus, boolean hasEmbeddedProfile) { }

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
            BoundedZipArchiveReader.ParsedCentralDirectory cd =
                    BoundedZipArchiveReader.readCentralDirectory(
                            channel, fileSize, MAX_ENTRIES, MAX_UNCOMPRESSED_BYTES);

            WatchAppLocation location = locateWatchApp(cd.entriesByPath());
            String prefix = location.sourcePrefix;
            String bundleDirName = location.bundleDirName;

            ParsedInfoPlist info = parseWatchInfoPlist(channel, cd.entriesByPath(), prefix, bundleDirName);
            verifyCodeSignatureAndExecutables(channel, cd.entriesByPath(), prefix, info);

            Set<String> executablePaths = collectAndValidateExecutables(channel, cd.entriesByPath(), prefix, info);
            EmbeddedProfileCheck profileCheck = inspectEmbeddedProfile(
                    channel, cd.entriesByPath(), prefix, observedWatchUdid, nowMs);

            return new InspectionResult(
                    info.bundleId,
                    info.displayName,
                    info.shortVersion,
                    info.bundleVersion,
                    info.minimumOsVersion,
                    prefix,
                    bundleDirName,
                    info.watchKit2 && !info.standalone,
                    info.requiredCapabilities,
                    profileCheck.udidStatus,
                    profileCheck.hasEmbeddedProfile,
                    fileSize,
                    cd.totalUncompressedBytes(),
                    cd.entries(),
                    executablePaths);
        }
    }

    private static ParsedInfoPlist parseWatchInfoPlist(
            FileChannel channel,
            Map<String, ZipCentralEntry> entriesByPath,
            String prefix,
            String bundleDirName) throws IOException {
        ZipCentralEntry infoEntry = entriesByPath.get(prefix + "Info.plist");
        if (infoEntry == null || infoEntry.directory()) {
            throw new ValidationException("MISSING_INFO_PLIST", "Watch app is missing Info.plist");
        }
        byte[] infoBytes = BoundedZipArchiveReader.readEntryBytesBounded(channel, infoEntry, MAX_INFO_PLIST_BYTES);
        Object infoRoot = null;
        try {
            infoRoot = parsePlist(infoBytes, MAX_INFO_PLIST_BYTES);
            if (!(infoRoot instanceof Map<?, ?> info)) {
                throw new ValidationException("INVALID_INFO_PLIST", "Info.plist root is not a dictionary");
            }
            Object rawBid = info.get("CFBundleIdentifier");
            if (!(rawBid instanceof String bid) || !AppSyncConduitCodec.validBundleId(bid)) {
                throw new ValidationException("INVALID_BUNDLE_ID", "Invalid or missing CFBundleIdentifier");
            }
            boolean standalone = Boolean.TRUE.equals(info.get("WKApplication"));
            boolean watchKit2 = Boolean.TRUE.equals(info.get("WKWatchKitApp"));
            if (!standalone && !watchKit2) {
                throw new ValidationException("NOT_WATCH_APP",
                        "Package Info.plist declares neither WKApplication nor WKWatchKitApp");
            }
            Object rawExec = info.get("CFBundleExecutable");
            if (!(rawExec instanceof String exec) || !isSafeSingleFileName(exec)) {
                throw new ValidationException("MISSING_EXECUTABLE", "Invalid or missing CFBundleExecutable");
            }
            String rawDisplay = info.get("CFBundleDisplayName") instanceof String s ? s
                    : (info.get("CFBundleName") instanceof String s ? s : null);
            String displayName = AppSyncConduitCodec.sanitizeOptional(rawDisplay, 160);
            if (displayName == null) {
                displayName = bundleDirName.endsWith(".app")
                        ? bundleDirName.substring(0, bundleDirName.length() - 4)
                        : bundleDirName;
            }
            String shortVersion = AppSyncConduitCodec.sanitizeOptional(
                    info.get("CFBundleShortVersionString") instanceof String s ? s : null, 64);
            String bundleVersion = AppSyncConduitCodec.sanitizeOptional(
                    info.get("CFBundleVersion") instanceof String s ? s : null, 64);
            String minimumOsVersion = AppSyncConduitCodec.sanitizeOptional(
                    info.get("MinimumOSVersion") instanceof String s ? s : null, 32);
            Object requiredCapabilities = sanitizeRequiredCapabilities(info.get("UIRequiredDeviceCapabilities"));
            return new ParsedInfoPlist(
                    bid, displayName, shortVersion, bundleVersion, minimumOsVersion,
                    exec, standalone, watchKit2, requiredCapabilities);
        } finally {
            Arrays.fill(infoBytes, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(infoRoot);
        }
    }

    private static void verifyCodeSignatureAndExecutables(
            FileChannel channel,
            Map<String, ZipCentralEntry> entriesByPath,
            String prefix,
            ParsedInfoPlist info) throws IOException {
        ZipCentralEntry codeResources = entriesByPath.get(prefix + "_CodeSignature/CodeResources");
        if (codeResources == null || codeResources.directory() || codeResources.uncompressedSize() <= 0L) {
            throw new ValidationException("UNSIGNED_APP",
                    "Watch app is missing _CodeSignature/CodeResources");
        }
        String mainExecPath = prefix + info.executableName;
        ZipCentralEntry mainExecEntry = entriesByPath.get(mainExecPath);
        if (mainExecEntry == null || mainExecEntry.directory() || mainExecEntry.uncompressedSize() < 28L) {
            throw new ValidationException("MISSING_EXECUTABLE", "Main Watch executable is missing");
        }
        validateMachOEntry(channel, mainExecEntry, "Main Watch executable");
    }

    private static Set<String> collectAndValidateExecutables(
            FileChannel channel,
            Map<String, ZipCentralEntry> entriesByPath,
            String prefix,
            ParsedInfoPlist info) throws IOException {
        Set<String> executablePaths = new LinkedHashSet<>();
        executablePaths.add(prefix + info.executableName);
        if (info.watchKit2) {
            validateWatchKit2Plugins(channel, prefix, entriesByPath, executablePaths, !info.standalone);
        } else {
            validateWatchKit2Plugins(channel, prefix, entriesByPath, executablePaths, false);
        }
        return executablePaths;
    }

    private static EmbeddedProfileCheck inspectEmbeddedProfile(
            FileChannel channel,
            Map<String, ZipCentralEntry> entriesByPath,
            String prefix,
            String observedWatchUdid,
            long nowMs) throws IOException {
        ZipCentralEntry profileEntry = entriesByPath.get(prefix + "embedded.mobileprovision");
        if (profileEntry == null || profileEntry.directory()) {
            return new EmbeddedProfileCheck(ProfileUdidStatus.NONE, false);
        }
        if (profileEntry.uncompressedSize() <= 0L
                || profileEntry.uncompressedSize() > MAX_EMBEDDED_PROFILE_BYTES) {
            throw new ValidationException("INVALID_PROFILE",
                    "Embedded provisioning profile exceeds 192 KiB cap");
        }
        byte[] profileBytes = BoundedZipArchiveReader.readEntryBytesBounded(
                channel, profileEntry, MAX_EMBEDDED_PROFILE_BYTES);
        try {
            WatchAppInstallCodec.ProfileInspection profileInfo =
                    WatchAppInstallCodec.inspectMobileProvision(profileBytes, observedWatchUdid, nowMs);
            if (profileInfo.summary().expired()) {
                throw new ValidationException("PROFILE_EXPIRED",
                        "Embedded provisioning profile has expired");
            }
            return new EmbeddedProfileCheck(profileInfo.udidStatus(), true);
        } catch (ValidationException ve) {
            throw ve;
        } catch (IllegalArgumentException malformedProfile) {
            throw new ValidationException("INVALID_PROFILE",
                    "Embedded provisioning profile is malformed", malformedProfile);
        } finally {
            Arrays.fill(profileBytes, (byte) 0);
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
            return BoundedZipArchiveReader.readEntryBytesBounded(channel, entry, MAX_EMBEDDED_PROFILE_BYTES);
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
            byte[] extInfoBytes = BoundedZipArchiveReader.readEntryBytesBounded(
                    channel, extInfo, MAX_INFO_PLIST_BYTES);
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

    private static WatchAppLocation locateWatchApp(Map<String, ZipCentralEntry> entriesByPath) {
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

        if (!nestedWatchApps.isEmpty()) {
            if (nestedWatchApps.size() > 1) {
                throw new ValidationException("AMBIGUOUS_WATCH_APP",
                        "Multiple nested Watch apps found in Payload/*/Watch/");
            }
            String nested = nestedWatchApps.iterator().next();
            return new WatchAppLocation(nested, extractBundleDirName(nested));
        }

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
        byte[] header = BoundedZipArchiveReader.readEntryPrefixBounded(channel, entry, toRead);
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
    // Preserved package-private facade delegates (ZIP, Plist, LE/BE helpers)
    // -------------------------------------------------------------------------

    static String validateAndNormalizeZipPath(String rawPath) {
        return BoundedZipArchiveReader.validateAndNormalizeZipPath(rawPath);
    }

    static long resolveLocalDataOffset(FileChannel channel, ZipCentralEntry entry) throws IOException {
        return BoundedZipArchiveReader.resolveLocalDataOffset(channel, entry);
    }

    static byte[] readEntryBytesBounded(FileChannel channel, ZipCentralEntry entry, int maxBytes)
            throws IOException {
        return BoundedZipArchiveReader.readEntryBytesBounded(channel, entry, maxBytes);
    }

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
        return BoundedXmlPlistParser.parseXmlPlist(xmlBytes, maxBytes, MAX_XML_PLIST_DEPTH, MAX_XML_PLIST_NODES);
    }

    static void readFullyAt(FileChannel channel, long position, byte[] dst, int offset, int length)
            throws IOException {
        BoundedZipArchiveReader.readFullyAt(channel, position, dst, offset, length);
    }

    static int readU16Le(byte[] b, int off) {
        return BoundedZipArchiveReader.readU16Le(b, off);
    }

    static int readU32Le(byte[] b, int off) {
        return BoundedZipArchiveReader.readU32Le(b, off);
    }

    static long readU32LeUnsigned(byte[] b, int off) {
        return BoundedZipArchiveReader.readU32LeUnsigned(b, off);
    }

    static int readU32Be(byte[] b, int off) {
        return BoundedZipArchiveReader.readU32Be(b, off);
    }
}
