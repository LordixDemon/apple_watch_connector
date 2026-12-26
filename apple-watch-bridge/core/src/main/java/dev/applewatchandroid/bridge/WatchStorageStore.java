package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Pair-scoped private disk cache for Watch Storage usage ({@code watch_storage_usage.json}).
 *
 * <p>Uses {@link PairScopedJsonStore} and {@link DurableFileIo} atomic owner-only file operations
 * and stays strictly compatible with Android API 33.</p>
 */
final class WatchStorageStore {
    static final String FILE_NAME = "watch_storage_usage.json";

    private WatchStorageStore() {
    }

    static void save(Path dir, WatchStorageCodec.Snapshot snapshot) throws IOException {
        PairScopedJsonStore.save(
                dir, FILE_NAME, ".watch_storage_usage.", "Storage", snapshot, WatchStorageCodec::encodeUtf8);
    }

    static WatchStorageCodec.Snapshot load(Path dir, UUID expectedPair) {
        return PairScopedJsonStore.load(
                dir,
                FILE_NAME,
                WatchStorageCodec.MAX_JSON_BYTES,
                expectedPair,
                WatchStorageCodec::decodeUtf8,
                WatchStorageCodec.Snapshot::pair);
    }

    static void clearAll(Path dir) {
        PairScopedJsonStore.clear(dir, FILE_NAME);
    }
}
