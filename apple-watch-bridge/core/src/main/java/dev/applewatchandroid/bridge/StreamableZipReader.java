package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Pull-mode Apple Streamable ZIP ({@code SZExtractor} / {@code StreamingUnzipService.privileged})
 * emitter for WatchKit app installs, using constant memory ({@code <= 32 KiB} per read).
 *
 * <p>Format verified directly from watchOS 26.2 {@code StreamingZip.framework} ASM:</p>
 * <ol>
 *   <li>Record 0: {@code META-INF/} directory LFH (method 0, 0 bytes, flags 0, no extra fields).</li>
 *   <li>Record 1: {@code META-INF/com.apple.ZipMetadata.plist} (method 0, {@code bplist00}:
 *       {@code Version=2}, payload-only {@code RecordCount}, payload-only {@code TotalUncompressedBytes},
 *       {@code StandardFilePerms=0x81A4}, {@code StandardDirectoryPerms=0x41ED},
 *       {@code IncludesAppleDouble=false}).</li>
 *   <li>Payload records ({@code Payload/<WatchApp>.app/...}) with missing parent dirs synthesized in
 *       strict parent-before-child order, LFH bit 3 cleared ({@code flags &= ~0x0008}), exact CD
 *       {@code crc32}/{@code compressedSize}/{@code uncompressedSize} written directly into each LFH,
 *       Apple 6-byte {@code "SZ"} extra field {@code [0x53, 0x5A, 0x02, 0x00, mode_lo, mode_hi]}
 *       whenever POSIX {@code st_mode} differs from standard (including {@code 0x81ED} for Mach-O
 *       executables), and raw Store/Deflate payload bytes streamed verbatim from source
 *       {@link FileChannel}.</li>
 *   <li>Terminating 4-byte sentinel {@code 50 4B 01 02} ({@code PK\x01\x02}).</li>
 * </ol>
 */
final class StreamableZipReader implements AutoCloseable {
    static final int STANDARD_FILE_PERMS = 0x81A4; // 33188 (S_IFREG | 0644)
    static final int STANDARD_DIRECTORY_PERMS = 0x41ED; // 16877 (S_IFDIR | 0755)
    static final int EXECUTABLE_FILE_PERMS = 0x81ED; // 33261 (S_IFREG | 0755)
    private static final byte[] SENTINEL = new byte[] {0x50, 0x4B, 0x01, 0x02};

    private static final class PlannedEntry {
        final String targetPath;
        final boolean directory;
        int method;
        int flags;
        long crc32;
        long compressedSize;
        long uncompressedSize;
        int posixMode;
        int dosTime;
        int dosDate;
        WatchAppPackageValidator.ZipCentralEntry sourceEntry;
        byte[] inlineBytes;

        PlannedEntry(String targetPath, boolean directory, int posixMode) {
            this.targetPath = targetPath;
            this.directory = directory;
            this.posixMode = posixMode;
        }

        byte[] buildExtraField() {
            if (inlineBytes != null || "META-INF/".equals(targetPath)) {
                return new byte[0];
            }
            int standard = directory ? STANDARD_DIRECTORY_PERMS : STANDARD_FILE_PERMS;
            if (posixMode == standard) {
                return new byte[0];
            }
            return new byte[] {
                    0x53, 0x5A,
                    0x02, 0x00,
                    (byte) (posixMode & 0xFF),
                    (byte) ((posixMode >>> 8) & 0xFF)
            };
        }

        byte[] buildLocalFileHeader() {
            byte[] nameUtf8 = targetPath.getBytes(StandardCharsets.UTF_8);
            byte[] extra = buildExtraField();
            byte[] lfh = new byte[30 + nameUtf8.length + extra.length];
            writeU32Le(lfh, 0, 0x04034B50);
            writeU16Le(lfh, 4, 20); // version needed to extract (2.0)
            writeU16Le(lfh, 6, flags & ~0x0008); // clear data-descriptor bit 3
            writeU16Le(lfh, 8, method);
            writeU16Le(lfh, 10, dosTime);
            writeU16Le(lfh, 12, dosDate);
            writeU32Le(lfh, 14, (int) crc32);
            writeU32Le(lfh, 18, (int) compressedSize);
            writeU32Le(lfh, 22, (int) uncompressedSize);
            writeU16Le(lfh, 26, nameUtf8.length);
            writeU16Le(lfh, 28, extra.length);
            System.arraycopy(nameUtf8, 0, lfh, 30, nameUtf8.length);
            if (extra.length > 0) {
                System.arraycopy(extra, 0, lfh, 30 + nameUtf8.length, extra.length);
            }
            return lfh;
        }
    }

    private final FileChannel channel;
    private final List<PlannedEntry> allRecords;
    private final long payloadRecordCount;
    private final long payloadTotalUncompressedBytes;
    private final long totalStreamBytes;

    private int recordIndex;
    private byte[] currentHeader;
    private int currentHeaderOffset;
    private byte[] currentInline;
    private int currentInlineOffset;
    private long currentFilePos;
    private long currentFileRemaining;
    private int sentinelOffset;
    private boolean sentinelActive;
    private boolean eof;
    private long bytesEmitted;
    private boolean closed;

    private StreamableZipReader(
            FileChannel channel,
            List<PlannedEntry> payloadEntries) {
        this.channel = channel;
        this.payloadRecordCount = payloadEntries.size();
        long uncompressedSum = 0L;
        for (PlannedEntry entry : payloadEntries) {
            uncompressedSum += entry.uncompressedSize;
        }
        this.payloadTotalUncompressedBytes = uncompressedSum;

        // Record 0: META-INF/
        PlannedEntry metaInfDir = new PlannedEntry("META-INF/", true, STANDARD_DIRECTORY_PERMS);

        // Record 1: META-INF/com.apple.ZipMetadata.plist (Version=2, bplist00)
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("Version", 2L);
        metadata.put("RecordCount", payloadRecordCount);
        metadata.put("TotalUncompressedBytes", payloadTotalUncompressedBytes);
        metadata.put("StandardFilePerms", (long) STANDARD_FILE_PERMS);
        metadata.put("StandardDirectoryPerms", (long) STANDARD_DIRECTORY_PERMS);
        metadata.put("IncludesAppleDouble", Boolean.FALSE);
        byte[] plistBytes = AppleBinaryPropertyList.encode(metadata);
        CRC32 crc = new CRC32();
        crc.update(plistBytes);
        PlannedEntry metaPlist = new PlannedEntry(
                "META-INF/com.apple.ZipMetadata.plist", false, STANDARD_FILE_PERMS);
        metaPlist.method = 0;
        metaPlist.flags = 0;
        metaPlist.crc32 = crc.getValue();
        metaPlist.compressedSize = plistBytes.length;
        metaPlist.uncompressedSize = plistBytes.length;
        metaPlist.inlineBytes = plistBytes;

        List<PlannedEntry> combined = new ArrayList<>(payloadEntries.size() + 2);
        combined.add(metaInfDir);
        combined.add(metaPlist);
        combined.addAll(payloadEntries);
        this.allRecords = combined;

        long streamTotal = SENTINEL.length;
        for (PlannedEntry rec : combined) {
            byte[] lfh = rec.buildLocalFileHeader();
            streamTotal += lfh.length + rec.compressedSize;
        }
        this.totalStreamBytes = streamTotal;
    }

    static StreamableZipReader forPlaceholder(
            Path ipaPath,
            WatchAppPackageValidator.InspectionResult inspection) throws IOException {
        Objects.requireNonNull(ipaPath, "Missing ipaPath");
        Objects.requireNonNull(inspection, "Missing inspection");
        List<PlannedEntry> payload = planEntries(inspection, true);
        FileChannel ch = FileChannel.open(ipaPath, StandardOpenOption.READ);
        try {
            return new StreamableZipReader(ch, payload);
        } catch (RuntimeException failure) {
            ch.close();
            throw failure;
        }
    }

    static StreamableZipReader forFullApp(
            Path ipaPath,
            WatchAppPackageValidator.InspectionResult inspection) throws IOException {
        Objects.requireNonNull(ipaPath, "Missing ipaPath");
        Objects.requireNonNull(inspection, "Missing inspection");
        List<PlannedEntry> payload = planEntries(inspection, false);
        FileChannel ch = FileChannel.open(ipaPath, StandardOpenOption.READ);
        try {
            return new StreamableZipReader(ch, payload);
        } catch (RuntimeException failure) {
            ch.close();
            throw failure;
        }
    }

    private static List<PlannedEntry> planEntries(
            WatchAppPackageValidator.InspectionResult inspection,
            boolean placeholderOnly) {
        String sourcePrefix = inspection.watchAppSourcePrefix();
        String targetAppPrefix = "Payload/" + inspection.watchAppBundleDirName() + "/";
        Set<String> execPaths = inspection.executablePaths();

        LinkedHashMap<String, PlannedEntry> planned = new LinkedHashMap<>();
        ensureDirectoryHierarchy(planned, "Payload/");
        ensureDirectoryHierarchy(planned, targetAppPrefix);

        Set<String> selectedPlaceholderFiles = placeholderOnly
                ? selectPlaceholderFiles(inspection, sourcePrefix)
                : null;
        for (WatchAppPackageValidator.ZipCentralEntry entry : inspection.entries()) {
            String srcPath = entry.normalizedPath();
            if (!srcPath.startsWith(sourcePrefix)) {
                continue;
            }
            String rel = srcPath.substring(sourcePrefix.length());
            if (rel.isEmpty()) {
                // Update root .app dir attributes from source if present.
                PlannedEntry appDir = planned.get(targetAppPrefix);
                if (appDir != null) {
                    appDir.dosTime = entry.dosTime();
                    appDir.dosDate = entry.dosDate();
                    appDir.posixMode = effectivePosixMode(entry, true, false);
                }
                continue;
            }
            if (rel.startsWith("__MACOSX/") || rel.contains("/__MACOSX/") || rel.startsWith("META-INF/")) {
                continue;
            }
            if (placeholderOnly) {
                if (entry.directory()) {
                    if (!isPlaceholderDirectory(rel)) {
                        continue;
                    }
                } else if (!selectedPlaceholderFiles.contains(srcPath)) {
                    continue;
                }
            }
            String targetPath = targetAppPrefix + rel;
            ensureParentDirectories(planned, targetPath);
            if (entry.directory()) {
                PlannedEntry dir = planned.get(targetPath);
                if (dir == null) {
                    dir = new PlannedEntry(targetPath, true, effectivePosixMode(entry, true, false));
                    planned.put(targetPath, dir);
                } else {
                    dir.posixMode = effectivePosixMode(entry, true, false);
                }
                dir.dosTime = entry.dosTime();
                dir.dosDate = entry.dosDate();
            } else {
                boolean isExec = execPaths.contains(srcPath);
                PlannedEntry file = new PlannedEntry(targetPath, false, effectivePosixMode(entry, false, isExec));
                file.method = entry.method();
                file.flags = entry.flags() & ~0x0008;
                file.crc32 = entry.crc32();
                file.compressedSize = entry.compressedSize();
                file.uncompressedSize = entry.uncompressedSize();
                file.dosTime = entry.dosTime();
                file.dosDate = entry.dosDate();
                file.sourceEntry = entry;
                planned.put(targetPath, file);
            }
        }
        return new ArrayList<>(planned.values());
    }

    private static boolean isPlaceholderDirectory(String rel) {
        int slash = rel.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String top = rel.substring(0, slash);
        return top.toLowerCase(Locale.ROOT).endsWith(".lproj") && rel.indexOf('/', slash + 1) < 0;
    }

    private static Set<String> selectPlaceholderFiles(
            WatchAppPackageValidator.InspectionResult inspection,
            String sourcePrefix) {
        List<WatchAppPackageValidator.ZipCentralEntry> infoPlists = new ArrayList<>();
        List<WatchAppPackageValidator.ZipCentralEntry> lprojStrings = new ArrayList<>();
        List<WatchAppPackageValidator.ZipCentralEntry> appIcons = new ArrayList<>();
        List<WatchAppPackageValidator.ZipCentralEntry> assetsCars = new ArrayList<>();

        for (WatchAppPackageValidator.ZipCentralEntry entry : inspection.entries()) {
            if (entry.directory()) {
                continue;
            }
            String srcPath = entry.normalizedPath();
            if (!srcPath.startsWith(sourcePrefix)) {
                continue;
            }
            String rel = srcPath.substring(sourcePrefix.length());
            if (rel.isEmpty() || rel.startsWith("__MACOSX/") || rel.contains("/__MACOSX/") || rel.startsWith("META-INF/")) {
                continue;
            }
            switch (placeholderPriority(rel)) {
                case 0 -> infoPlists.add(entry);
                case 1 -> lprojStrings.add(entry);
                case 2 -> appIcons.add(entry);
                case 3 -> assetsCars.add(entry);
                default -> { }
            }
        }

        Set<String> selected = new HashSet<>();
        long usedBytes = 0L;
        // Tier 0: Info.plist is mandatory and always included unconditionally (capped <= 1 MiB by validator).
        for (WatchAppPackageValidator.ZipCentralEntry entry : infoPlists) {
            selected.add(entry.normalizedPath());
            usedBytes += entry.uncompressedSize();
        }
        // Tier 1: Localized *.lproj/*.strings before optional icons/asset catalogs.
        for (WatchAppPackageValidator.ZipCentralEntry entry : lprojStrings) {
            if (usedBytes <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES
                    && entry.uncompressedSize()
                    <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES - usedBytes) {
                selected.add(entry.normalizedPath());
                usedBytes += entry.uncompressedSize();
            }
        }
        // Tier 2: Optional AppIcon*.png.
        for (WatchAppPackageValidator.ZipCentralEntry entry : appIcons) {
            if (usedBytes <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES
                    && entry.uncompressedSize()
                    <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES - usedBytes) {
                selected.add(entry.normalizedPath());
                usedBytes += entry.uncompressedSize();
            }
        }
        // Tier 3: Optional Assets.car.
        for (WatchAppPackageValidator.ZipCentralEntry entry : assetsCars) {
            if (usedBytes <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES
                    && entry.uncompressedSize()
                    <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES - usedBytes) {
                selected.add(entry.normalizedPath());
                usedBytes += entry.uncompressedSize();
            }
        }
        return selected;
    }

    private static int placeholderPriority(String rel) {
        if ("Info.plist".equals(rel)) {
            return 0;
        }
        int slash = rel.indexOf('/');
        if (slash > 0 && rel.indexOf('/', slash + 1) < 0) {
            String dir = rel.substring(0, slash).toLowerCase(Locale.ROOT);
            String file = rel.substring(slash + 1).toLowerCase(Locale.ROOT);
            if (dir.endsWith(".lproj") && file.endsWith(".strings")) {
                return 1;
            }
            return -1;
        }
        if (slash < 0) {
            if ("Assets.car".equals(rel)) {
                return 3;
            }
            String lower = rel.toLowerCase(Locale.ROOT);
            if (lower.startsWith("appicon") && lower.endsWith(".png")) {
                return 2;
            }
        }
        return -1;
    }

    private static void ensureParentDirectories(LinkedHashMap<String, PlannedEntry> planned, String targetPath) {
        String withoutTrailing = targetPath.endsWith("/")
                ? targetPath.substring(0, targetPath.length() - 1)
                : targetPath;
        int lastSlash = withoutTrailing.lastIndexOf('/');
        if (lastSlash > 0) {
            ensureDirectoryHierarchy(planned, withoutTrailing.substring(0, lastSlash + 1));
        }
    }

    private static void ensureDirectoryHierarchy(LinkedHashMap<String, PlannedEntry> planned, String dirPath) {
        int pos = 0;
        while (pos < dirPath.length()) {
            int nextSlash = dirPath.indexOf('/', pos);
            if (nextSlash < 0) {
                break;
            }
            String prefix = dirPath.substring(0, nextSlash + 1);
            if (!planned.containsKey(prefix)) {
                planned.put(prefix, new PlannedEntry(prefix, true, STANDARD_DIRECTORY_PERMS));
            }
            pos = nextSlash + 1;
        }
    }

    private static int effectivePosixMode(
            WatchAppPackageValidator.ZipCentralEntry entry,
            boolean directory,
            boolean executable) {
        if (directory) {
            if (entry.hasExplicitPosixMode() && (entry.posixMode() & 0170000) == 0040000) {
                return entry.posixMode();
            }
            return STANDARD_DIRECTORY_PERMS;
        }
        int mode;
        if (entry.hasExplicitPosixMode() && (entry.posixMode() & 0170000) == 0100000) {
            mode = entry.posixMode();
        } else {
            mode = STANDARD_FILE_PERMS;
        }
        if (executable && (mode & 0111) == 0) {
            mode = EXECUTABLE_FILE_PERMS;
        }
        return mode;
    }

    long payloadRecordCount() {
        return payloadRecordCount;
    }

    long totalUncompressedBytes() {
        return payloadTotalUncompressedBytes;
    }

    long totalStreamBytes() {
        return totalStreamBytes;
    }

    long bytesEmitted() {
        return bytesEmitted;
    }

    /**
     * Pulls up to {@code maxLen} bytes of the Apple Streamable ZIP into {@code dst},
     * returning {@code -1} once the terminating {@code 50 4B 01 02} sentinel has been emitted.
     */
    int read(byte[] dst, int offset, int maxLen) throws IOException {
        if (closed) {
            throw new IllegalStateException("StreamableZipReader is closed");
        }
        if (dst == null || offset < 0 || maxLen < 0 || offset > dst.length - maxLen) {
            throw new IllegalArgumentException("Invalid read buffer bounds");
        }
        if (maxLen == 0) {
            return 0;
        }
        if (eof) {
            return -1;
        }
        int written = 0;
        while (written < maxLen) {
            if (currentHeader != null) {
                int avail = currentHeader.length - currentHeaderOffset;
                int take = Math.min(avail, maxLen - written);
                System.arraycopy(currentHeader, currentHeaderOffset, dst, offset + written, take);
                currentHeaderOffset += take;
                written += take;
                bytesEmitted += take;
                if (currentHeaderOffset == currentHeader.length) {
                    currentHeader = null;
                    currentHeaderOffset = 0;
                }
                continue;
            }
            if (currentInline != null) {
                int avail = currentInline.length - currentInlineOffset;
                int take = Math.min(avail, maxLen - written);
                System.arraycopy(currentInline, currentInlineOffset, dst, offset + written, take);
                currentInlineOffset += take;
                written += take;
                bytesEmitted += take;
                if (currentInlineOffset == currentInline.length) {
                    currentInline = null;
                    currentInlineOffset = 0;
                }
                continue;
            }
            if (currentFileRemaining > 0L) {
                int take = (int) Math.min(currentFileRemaining, maxLen - written);
                ByteBuffer buf = ByteBuffer.wrap(dst, offset + written, take);
                int n = channel.read(buf, currentFilePos);
                if (n <= 0) {
                    throw new IOException("Unexpected EOF while streaming package payload");
                }
                currentFilePos += n;
                currentFileRemaining -= n;
                written += n;
                bytesEmitted += n;
                continue;
            }
            if (sentinelActive) {
                int avail = SENTINEL.length - sentinelOffset;
                int take = Math.min(avail, maxLen - written);
                System.arraycopy(SENTINEL, sentinelOffset, dst, offset + written, take);
                sentinelOffset += take;
                written += take;
                bytesEmitted += take;
                if (sentinelOffset == SENTINEL.length) {
                    sentinelActive = false;
                    eof = true;
                    break;
                }
                continue;
            }
            if (recordIndex < allRecords.size()) {
                PlannedEntry next = allRecords.get(recordIndex++);
                currentHeader = next.buildLocalFileHeader();
                currentHeaderOffset = 0;
                if (next.inlineBytes != null && next.inlineBytes.length > 0) {
                    currentInline = next.inlineBytes;
                    currentInlineOffset = 0;
                } else if (next.sourceEntry != null && next.compressedSize > 0L) {
                    currentFilePos = WatchAppPackageValidator.resolveLocalDataOffset(channel, next.sourceEntry);
                    currentFileRemaining = next.compressedSize;
                }
                continue;
            }
            sentinelActive = true;
            sentinelOffset = 0;
        }
        return written == 0 && eof ? -1 : written;
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        currentHeader = null;
        if (currentInline != null) {
            Arrays.fill(currentInline, (byte) 0);
            currentInline = null;
        }
        for (PlannedEntry rec : allRecords) {
            if (rec.inlineBytes != null) {
                Arrays.fill(rec.inlineBytes, (byte) 0);
                rec.inlineBytes = null;
            }
        }
        channel.close();
    }

    private static void writeU16Le(byte[] dst, int off, int value) {
        dst[off] = (byte) (value & 0xFF);
        dst[off + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void writeU32Le(byte[] dst, int off, int value) {
        dst[off] = (byte) (value & 0xFF);
        dst[off + 1] = (byte) ((value >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((value >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((value >>> 24) & 0xFF);
    }
}
