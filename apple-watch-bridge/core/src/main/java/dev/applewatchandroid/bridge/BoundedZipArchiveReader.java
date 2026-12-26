package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.WatchAppPackageValidator.ValidationException;
import dev.applewatchandroid.bridge.WatchAppPackageValidator.ZipCentralEntry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Streaming-only bounded ZIP Central Directory and entry reader for
 * {@link WatchAppPackageValidator}. Rejects ZIP64, multi-disk, encrypted, symlink,
 * duplicate, and path-traversal entries without loading the full archive into memory.
 * Strictly Android API 33 compatible.
 */
final class BoundedZipArchiveReader {
    private static final int EOCD_SIG = 0x06054B50;
    private static final int CDH_SIG = 0x02014B50;
    private static final int LFH_SIG = 0x04034B50;
    private static final int ZIP64_EOCD_LOCATOR_SIG = 0x07064B50;
    private static final int MAX_EOCD_SEARCH_BYTES = 65_535 + 22;

    record ParsedCentralDirectory(
            List<ZipCentralEntry> entries,
            Map<String, ZipCentralEntry> entriesByPath,
            long totalUncompressedBytes) {
    }

    private record EocdHeader(int totalEntries, long cdSize, long cdOffset) {
    }

    private BoundedZipArchiveReader() {
    }

    static ParsedCentralDirectory readCentralDirectory(
            FileChannel channel,
            long fileSize,
            int maxEntries,
            long maxUncompressedBytes) throws IOException {
        EocdHeader eocd = readEocdHeader(channel, fileSize, maxEntries);
        List<ZipCentralEntry> entries = new ArrayList<>(eocd.totalEntries);
        Map<String, ZipCentralEntry> byPath = new LinkedHashMap<>(eocd.totalEntries * 2);
        long totalUncompressed = 0L;
        long pos = eocd.cdOffset;
        long cdEnd = eocd.cdOffset + eocd.cdSize;
        byte[] headerBuf = new byte[46];

        for (int i = 0; i < eocd.totalEntries; i++) {
            if (pos + 46L > cdEnd) {
                throw new ValidationException("INVALID_ZIP", "Truncated Central Directory record");
            }
            readFullyAt(channel, pos, headerBuf, 0, 46);
            EntryParseResult parsed = parseCentralDirectoryEntry(
                    channel, headerBuf, pos, cdEnd, eocd.cdOffset);
            ZipCentralEntry entry = parsed.entry;
            totalUncompressed += entry.uncompressedSize();
            if (totalUncompressed > maxUncompressedBytes) {
                throw new ValidationException("UNCOMPRESSED_TOO_LARGE",
                        "Package uncompressed size exceeds 512 MiB limit");
            }
            if (byPath.containsKey(entry.normalizedPath())) {
                throw new ValidationException("DUPLICATE_ENTRY", "Duplicate ZIP entry path");
            }
            entries.add(entry);
            byPath.put(entry.normalizedPath(), entry);
            pos = parsed.nextOffset;
        }
        return new ParsedCentralDirectory(entries, byPath, totalUncompressed);
    }

    private static EocdHeader readEocdHeader(FileChannel channel, long fileSize, int maxEntries)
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
        if (totalEntries <= 0 || totalEntries > maxEntries) {
            throw new ValidationException("TOO_MANY_ENTRIES",
                    "Archive entry count out of bounds: " + totalEntries);
        }
        if (cdOffset + cdSize > searchStart + eocdPos || cdSize > 16L * 1024 * 1024) {
            throw new ValidationException("INVALID_ZIP", "Central Directory bounds are invalid");
        }
        return new EocdHeader(totalEntries, cdSize, cdOffset);
    }

    private record EntryParseResult(ZipCentralEntry entry, long nextOffset) {
    }

    private static EntryParseResult parseCentralDirectoryEntry(
            FileChannel channel,
            byte[] headerBuf,
            long pos,
            long cdEnd,
            long cdOffset) throws IOException {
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
        ZipCentralEntry entry = new ZipCentralEntry(
                normalized, isDir, method, flags, crc32, compSize, uncompSize,
                localOffset, posixMode, hasExplicitPosix, dosTime, dosDate);
        return new EntryParseResult(entry, recordEnd);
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

    static byte[] readEntryPrefixBounded(FileChannel channel, ZipCentralEntry entry, int prefixBytes)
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
