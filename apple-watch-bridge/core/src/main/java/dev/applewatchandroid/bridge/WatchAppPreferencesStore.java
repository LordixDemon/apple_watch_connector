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
 * Pair-scoped private disk cache for Watch App Preferences ({@code watch_app_prefs.json}).
 *
 * <p>Uses {@link DurableFileIo} atomic owner-only file operations and remains strictly
 * compatible with Android API 33.</p>
 */
final class WatchAppPreferencesStore {
    static final String FILE_NAME = "watch_app_prefs.json";

    private WatchAppPreferencesStore() {
    }

    static void save(Path dir, WatchAppPreferencesCodec.Snapshot snapshot) throws IOException {
        if (dir == null || snapshot == null) {
            throw new IllegalArgumentException("Directory and snapshot are required");
        }
        if (Files.isSymbolicLink(dir)) {
            throw new IOException("App preferences directory must not be a symlink");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(dir);
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("App preferences path is not a directory");
        }
        Path target = dir.resolve(FILE_NAME);
        if (Files.isSymbolicLink(target)) {
            throw new IOException("App preferences file must not be a symlink");
        }
        Path temp = dir.resolve(".watch_app_prefs." + UUID.randomUUID() + ".tmp");
        byte[] payload = WatchAppPreferencesCodec.encodeUtf8(snapshot);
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

    static WatchAppPreferencesCodec.Snapshot load(Path dir, UUID expectedPair) {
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
            if (size <= 0L || size > WatchAppPreferencesCodec.MAX_JSON_BYTES) {
                return null;
            }
            try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(WatchAppPreferencesCodec.MAX_JSON_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > WatchAppPreferencesCodec.MAX_JSON_BYTES) {
                return null;
            }
            WatchAppPreferencesCodec.Snapshot snapshot = WatchAppPreferencesCodec.decodeUtf8(bytes);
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
