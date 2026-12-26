package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Function;

/**
 * Shared pair-scoped private JSON disk cache helper unifying {@link WatchAppCatalogStore},
 * {@link WatchStorageStore}, and {@link WatchAppPreferencesStore}.
 *
 * <p>Validates non-symlink directory and target paths and ensures private directory creation
 * before invoking the snapshot encoder, wipes encoded/decoded byte buffers in {@code finally},
 * and remains strictly compatible with Android API 33.</p>
 */
final class PairScopedJsonStore {
    private PairScopedJsonStore() {
    }

    static <T> void save(
            Path dir,
            String fileName,
            String tempPrefix,
            String label,
            T snapshot,
            Function<T, byte[]> encoder) throws IOException {
        if (dir == null || snapshot == null) {
            throw new IllegalArgumentException("Directory and snapshot are required");
        }
        if (Files.isSymbolicLink(dir)) {
            throw new IOException(label + " directory must not be a symlink");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(dir);
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(label + " path is not a directory");
        }
        Path target = dir.resolve(fileName);
        if (Files.isSymbolicLink(target)) {
            throw new IOException(label + " file must not be a symlink");
        }
        byte[] payload = encoder.apply(snapshot);
        try {
            DurableFileIo.writePrivateFileAtomic(dir, fileName, tempPrefix, payload);
        } finally {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    static <T> T load(
            Path dir,
            String fileName,
            int maxBytes,
            UUID expectedPair,
            Function<byte[], T> decoder,
            Function<T, UUID> pairGetter) {
        if (dir == null || expectedPair == null) {
            return null;
        }
        Path target = dir.resolve(fileName);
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
            if (size <= 0L || size > maxBytes) {
                return null;
            }
            bytes = DurableFileIo.readFileBytesBounded(target, 1, maxBytes, fileName);
            T snapshot = decoder.apply(bytes);
            return expectedPair.equals(pairGetter.apply(snapshot)) ? snapshot : null;
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        } finally {
            if (bytes != null) {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    static void clear(Path dir, String fileName) {
        if (dir == null) {
            return;
        }
        try {
            Path target = dir.resolve(fileName);
            if (!Files.isSymbolicLink(target) && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException ignored) {
        }
    }
}
