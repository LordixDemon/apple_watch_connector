package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * Native IDSFoundation command {@code 0x16} resource-transfer receiver store:
 * one {@code (sequence, messageUuid)} for the entire transfer.
 *
 * <p>Supports modern {@code resumeResourceTransfers = YES} headers
 * ({@code [0x01][gzip|raw bplist00]} with raw first chunk and optional/empty
 * {@code ids-message-resource-transfer-data} and preserved
 * {@code ids-message-resource-transfer-metadata}), legacy native bplist headers
 * with embedded BE64 offsets, {@code [0x00][BE56]} continuation chunks,
 * idempotent retries (retaining {@code .meta} upon completion), and Windows-safe
 * cancellation cleanup.</p>
 */
final class IdsResourceTransferStore {
    static final long MAX_FILE_BYTES = 512L * 1024 * 1024;
    static final int MAX_HEADER_BYTES = 1024 * 1024;
    static final int MAX_METADATA_BYTES = 128 * 1024;
    private static final String PREFIX = "ids-message-resource-transfer-";
    private static final byte[] BPLIST_MAGIC =
            "bplist00".getBytes(StandardCharsets.US_ASCII);

    private IdsResourceTransferStore() {
    }

    static final class AppendResult implements AutoCloseable {
        final int chunkBytes;
        final long totalBytes;
        final long expectedTotalBytes;
        final String savedName;
        final String fileName;
        private byte[] metadataBplist;
        private boolean closed;

        AppendResult(
                int chunkBytes,
                long totalBytes,
                long expectedTotalBytes,
                String savedName,
                String fileName,
                byte[] metadataBplist) {
            this.chunkBytes = chunkBytes;
            this.totalBytes = totalBytes;
            this.expectedTotalBytes = expectedTotalBytes;
            this.savedName = savedName;
            this.fileName = fileName;
            this.metadataBplist = metadataBplist == null ? null : metadataBplist.clone();
        }

        byte[] metadataBplist() {
            if (closed) {
                throw new IllegalStateException("Resource append result is closed");
            }
            return metadataBplist == null ? null : metadataBplist.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (metadataBplist != null) {
                Arrays.fill(metadataBplist, (byte) 0);
                metadataBplist = null;
            }
        }
    }

    static PairedSyncResourceStore.Result append(
            IdsSocketPairCodec.DataMessage message,
            Path parent) throws IOException {
        try (AppendResult result = appendResource(message, parent, MAX_FILE_BYTES)) {
            if (result == null) {
                return null;
            }
            return new PairedSyncResourceStore.Result(
                    result.chunkBytes,
                    result.totalBytes,
                    result.savedName);
        }
    }

    static AppendResult appendResource(
            IdsSocketPairCodec.DataMessage message,
            Path parent,
            long maxFileBytes) throws IOException {
        if (message == null || parent == null) {
            throw new IllegalArgumentException("Resource transfer arguments are absent");
        }
        if (maxFileBytes < 0L || maxFileBytes > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("Invalid maxFileBytes bound");
        }
        String safeUuid = requireSafeUuid(message.messageUuid);
        byte[] payload = message.payload;
        boolean compressedType01 = payload != null
                && payload.length >= 4
                && payload[0] == 1
                && payload[1] == 0x1f
                && (payload[2] & 0xff) == 0x8b;
        boolean uncompressedType01 = !compressedType01
                && payload != null
                && payload.length >= 9
                && payload[0] == 1
                && startsWithBplist(payload, 1);
        boolean type01Header = compressedType01 || uncompressedType01;
        byte[] unwrapped = null;
        byte[] metadataBplist = null;
        byte[] existingMetaBplist = null;
        Object decoded = null;
        try {
            if (compressedType01) {
                try (GZIPInputStream gzip = new GZIPInputStream(
                        new ByteArrayInputStream(payload, 1, payload.length - 1));
                     ByteArrayOutputStream plain = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    try {
                        int count;
                        while ((count = gzip.read(buffer)) > 0) {
                            if (plain.size() + count > MAX_HEADER_BYTES) {
                                throw new IllegalArgumentException("Resource header exceeds limit");
                            }
                            plain.write(buffer, 0, count);
                        }
                    } finally {
                        Arrays.fill(buffer, (byte) 0);
                    }
                    unwrapped = plain.toByteArray();
                    payload = unwrapped;
                }
            } else if (uncompressedType01) {
                unwrapped = Arrays.copyOfRange(payload, 1, payload.length);
                payload = unwrapped;
            }

            boolean initial = payload != null
                    && payload.length >= 8
                    && startsWithBplist(payload, 0);
            Path directory = parent.resolve("native");
            Path metadata = directory.resolve(safeUuid + ".meta");
            if (!initial && !Files.isRegularFile(metadata, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }

            long total;
            String name;
            boolean rawFirstChunk;
            byte[] chunk = payload;

            if (initial) {
                decoded = AppleBinaryPropertyList.decode(payload);
                if (type01Header
                        && decoded instanceof Map<?, ?> old
                        && !old.containsKey(PREFIX + "total-bytes")) {
                    return null;
                }
                if (!(decoded instanceof Map<?, ?> values)
                        || !(values.get(PREFIX + "total-bytes") instanceof Number size)
                        || !(values.get(PREFIX + "url") instanceof String url)) {
                    throw new IllegalArgumentException("Resource header is incomplete");
                }
                total = size.longValue();
                rawFirstChunk = type01Header;
                name = url.substring(url.lastIndexOf('/') + 1);
                if (total < 0L
                        || total > maxFileBytes
                        || (total >>> 56) != 0L
                        || size.doubleValue() != (double) total
                        || !name.matches("[A-Za-z0-9._+\\-]{1,180}")
                        || ".".equals(name)
                        || name.contains("..")) {
                    throw new IllegalArgumentException("Resource file size/name is invalid");
                }
                Object rawMeta = values.get(PREFIX + "metadata");
                if (rawMeta != null) {
                    if (!(rawMeta instanceof Map<?, ?>)) {
                        throw new IllegalArgumentException("Resource metadata must be a dictionary");
                    }
                    metadataBplist = AppleBinaryPropertyList.encodeBounded(rawMeta, MAX_METADATA_BYTES);
                }
                Object rawData = values.get(PREFIX + "data");
                if (rawFirstChunk) {
                    if (rawData == null) {
                        chunk = new byte[0];
                    } else if (rawData instanceof byte[] dataBytes) {
                        chunk = dataBytes;
                    } else {
                        throw new IllegalArgumentException("Resource header data is invalid");
                    }
                } else {
                    if (!(rawData instanceof byte[] dataBytes)) {
                        throw new IllegalArgumentException("Resource header is incomplete");
                    }
                    chunk = dataBytes;
                }
            } else {
                MetaRecord storedMeta = readMetaFile(metadata);
                total = storedMeta.total;
                name = storedMeta.name;
                rawFirstChunk = storedMeta.rawFirstChunk;
                metadataBplist = storedMeta.metadataBplist;
                if (total < 0L || total > maxFileBytes || (total >>> 56) != 0L
                        || !name.matches("[A-Za-z0-9._+\\-]{1,180}")
                        || ".".equals(name)
                        || name.contains("..")) {
                    throw new IllegalArgumentException("Stored resource size/name exceeds store limit");
                }
                if (chunk == null || chunk.length < 8 || chunk[0] != 0) {
                    throw new IllegalArgumentException("Resource continuation chunk header is invalid");
                }
            }

            int prefixBytes = rawFirstChunk && initial ? 0 : 8;
            if (chunk == null || chunk.length < prefixBytes) {
                throw new IllegalArgumentException("Resource offset is missing");
            }
            Path partial = directory.resolve(safeUuid + ".partial");
            Path complete = directory.resolve(safeUuid + "-" + name);
            long offset = rawFirstChunk && initial
                    ? 0L
                    : ByteBuffer.wrap(chunk, 0, 8).getLong();
            int length = chunk.length - prefixBytes;
            if (offset < 0L || (offset >>> 56) != 0L || offset > total || length > total - offset) {
                throw new IllegalArgumentException("Resource chunk exceeds declared file");
            }

            if (Files.isSymbolicLink(parent) || Files.isSymbolicLink(directory)) {
                throw new IOException("Resource transfer directory cannot be a symbolic link");
            }
            DurableFileIo.createPrivateDirectories(directory);
            if (initial) {
                if (Files.exists(metadata, LinkOption.NOFOLLOW_LINKS)) {
                    MetaRecord existing = readMetaFile(metadata);
                    existingMetaBplist = existing.metadataBplist;
                    if (existing.total != total
                            || !existing.name.equals(name)
                            || existing.rawFirstChunk != rawFirstChunk
                            || !Arrays.equals(existing.metadataBplist, metadataBplist)) {
                        throw new IllegalArgumentException("Resource header changed during transfer");
                    }
                } else {
                    if (offset != 0L) {
                        throw new IllegalArgumentException("Initial resource offset is not zero");
                    }
                    DurableFileIo.createPrivateFile(metadata);
                    writeMetaFile(metadata, total, name, rawFirstChunk, metadataBplist);
                }
            }

            Path target = Files.exists(complete, LinkOption.NOFOLLOW_LINKS) ? complete : partial;
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                DurableFileIo.createPrivateFile(target);
            }

            int written = 0;
            long received;
            try (RandomAccessFile file = new RandomAccessFile(target.toFile(), "rw")) {
                received = file.length();
                if (offset > received) {
                    throw new IllegalArgumentException(
                            "Resource chunk leaves a gap: offset=" + offset
                                    + " received=" + received
                                    + " chunkBytes=" + length);
                }
                if (offset < received) {
                    if (length > received - offset) {
                        throw new IllegalArgumentException("Resource chunks overlap partially");
                    }
                    if (length > 0) {
                        file.seek(offset);
                        for (int i = prefixBytes; i < chunk.length; i++) {
                            if (file.readUnsignedByte() != (chunk[i] & 0xff)) {
                                throw new IllegalArgumentException("Repeated resource chunk changed");
                            }
                        }
                    }
                } else if (length > 0) {
                    file.seek(offset);
                    file.write(chunk, prefixBytes, length);
                    file.getFD().sync();
                    written = length;
                    received += length;
                }
            }

            if (received == total && !target.equals(complete)) {
                DurableFileIo.atomicMove(partial, complete, true);
                DurableFileIo.syncDirectory(directory);
            }
            // Retain .meta on completion so idempotent retries of the final chunk remain valid.
            return new AppendResult(
                    written,
                    received,
                    total,
                    received == total ? "native/" + complete.getFileName() : null,
                    name,
                    metadataBplist);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            if (unwrapped != null) {
                Arrays.fill(unwrapped, (byte) 0);
            }
            if (metadataBplist != null) {
                Arrays.fill(metadataBplist, (byte) 0);
            }
            if (existingMetaBplist != null) {
                Arrays.fill(existingMetaBplist, (byte) 0);
            }
        }
    }

    /**
     * Cancels an in-flight or completed transfer metadata entry, removing {@code .partial}
     * and {@code .meta} safely across POSIX and Windows.
     */
    static boolean cancel(String messageUuid, Path parent) {
        if (messageUuid == null || parent == null) {
            return false;
        }
        String safeUuid;
        try {
            safeUuid = requireSafeUuid(messageUuid);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        Path directory = parent.resolve("native");
        boolean removedPartial = deleteFileWindowsSafe(directory.resolve(safeUuid + ".partial"));
        boolean removedMeta = deleteFileWindowsSafe(directory.resolve(safeUuid + ".meta"));
        return removedPartial || removedMeta;
    }

    static boolean deleteFileWindowsSafe(Path path) {
        if (path == null) {
            return false;
        }
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            if (!Files.isSymbolicLink(path)) {
                path.toFile().setWritable(true);
            }
            return Files.deleteIfExists(path);
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    static void deleteTreeWindowsSafe(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            deleteFileWindowsSafe(root);
            return;
        }
        java.io.File[] children = root.toFile().listFiles();
        if (children != null) {
            for (java.io.File child : children) {
                deleteTreeWindowsSafe(child.toPath());
            }
        }
        deleteFileWindowsSafe(root);
    }

    private static boolean startsWithBplist(byte[] data, int offset) {
        if (data == null || offset < 0 || data.length - offset < BPLIST_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < BPLIST_MAGIC.length; i++) {
            if (data[offset + i] != BPLIST_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    private static String requireSafeUuid(String uuid) {
        if (uuid == null || !uuid.matches("[0-9A-Fa-f\\-]{36}")) {
            throw new IllegalArgumentException("Resource transfer UUID is invalid");
        }
        UUID parsed = UUID.fromString(uuid);
        if (!parsed.toString().equalsIgnoreCase(uuid)) {
            throw new IllegalArgumentException("Resource transfer UUID is not canonical");
        }
        return uuid;
    }

    private static void writeMetaFile(
            Path metadata,
            long total,
            String name,
            boolean rawFirstChunk,
            byte[] metadataBplist) throws IOException {
        try (DataOutputStream output = new DataOutputStream(Files.newOutputStream(metadata))) {
            output.writeLong(total);
            output.writeUTF(name);
            output.writeBoolean(rawFirstChunk);
            if (metadataBplist != null && metadataBplist.length > 0) {
                output.writeInt(metadataBplist.length);
                output.write(metadataBplist);
            } else {
                output.writeInt(0);
            }
        }
    }

    private static MetaRecord readMetaFile(Path metadata) throws IOException {
        try (DataInputStream input = new DataInputStream(Files.newInputStream(metadata))) {
            long total = input.readLong();
            String name = input.readUTF();
            boolean rawFirstChunk = input.readBoolean();
            byte[] metaBplist = null;
            try {
                int metaLen = input.readInt();
                if (metaLen < 0 || metaLen > MAX_METADATA_BYTES) {
                    throw new IllegalArgumentException("Stored resource metadata length is invalid");
                }
                if (metaLen > 0) {
                    metaBplist = new byte[metaLen];
                    input.readFully(metaBplist);
                }
            } catch (EOFException legacyMetaWithoutField) {
                metaBplist = null;
            }
            return new MetaRecord(total, name, rawFirstChunk, metaBplist);
        }
    }

    private static final class MetaRecord {
        final long total;
        final String name;
        final boolean rawFirstChunk;
        final byte[] metadataBplist;

        MetaRecord(long total, String name, boolean rawFirstChunk, byte[] metadataBplist) {
            this.total = total;
            this.name = name;
            this.rawFirstChunk = rawFirstChunk;
            this.metadataBplist = metadataBplist;
        }
    }
}
