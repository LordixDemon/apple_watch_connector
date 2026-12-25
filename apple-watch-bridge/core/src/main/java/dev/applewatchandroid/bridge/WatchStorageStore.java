package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.UUID;

/**
 * Pair-scoped private disk cache for Watch Storage usage ({@code watch_storage_usage.json}).
 *
 * <p>Uses {@link DurableFileIo} atomic owner-only file operations and stays strictly
 * compatible with Android API 33 (no {@code Path.of}, {@code Files.readString},
 * {@code Files.writeString}, or {@code Files.getFileStore}).</p>
 */
final class WatchStorageStore {
    static final String FILE_NAME = "watch_storage_usage.json";

    private WatchStorageStore() {
    }

    static void save(Path dir, WatchStorageCodec.Snapshot snapshot) throws IOException {
        if (dir == null || snapshot == null) {
            throw new IllegalArgumentException("Directory and snapshot are required");
        }
        if (Files.isSymbolicLink(dir)) {
            throw new IOException("Storage directory must not be a symlink");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(dir);
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Storage path is not a directory");
        }
        Path target = dir.resolve(FILE_NAME);
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Storage file must not be a symlink");
        }
        Path temp = dir.resolve(".watch_storage_usage." + UUID.randomUUID() + ".tmp");
        byte[] payload = WatchStorageCodec.encodeUtf8(snapshot);
        boolean moved = false;
        try {
            DurableFileIo.createPrivateFile(temp);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(payload);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            DurableFileIo.atomicMove(temp, target, true);
            moved = true;
            DurableFileIo.syncDirectory(dir);
        } finally {
            Arrays.fill(payload, (byte) 0);
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    static WatchStorageCodec.Snapshot load(Path dir, UUID expectedPair) {
        if (dir == null || expectedPair == null) {
            return null;
        }
        Path target = dir.resolve(FILE_NAME);
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        byte[] bytes = null;
        try {
            Path realDir = dir.toRealPath();
            Path realTarget = target.toRealPath();
            if (!realDir.equals(realTarget.getParent())) {
                return null;
            }
            long size = Files.size(target);
            if (size <= 0L || size > WatchStorageCodec.MAX_JSON_BYTES) {
                return null;
            }
            try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(WatchStorageCodec.MAX_JSON_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > WatchStorageCodec.MAX_JSON_BYTES) {
                return null;
            }
            WatchStorageCodec.Snapshot snapshot = WatchStorageCodec.decodeUtf8(bytes);
            return expectedPair.equals(snapshot.pair()) ? snapshot : null;
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        } finally {
            if (bytes != null) {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    static void clearAll(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Path target = dir.resolve(FILE_NAME);
            if (!Files.isSymbolicLink(target) && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException ignored) {
        }
    }
}
