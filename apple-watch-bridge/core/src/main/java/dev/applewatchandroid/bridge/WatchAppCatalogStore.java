package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Pair-scoped private disk cache for the Watch Apps catalog ({@code watch_apps_catalog.json}).
 *
 * <p>Uses {@link PairScopedJsonStore} and {@link DurableFileIo} atomic owner-only file operations
 * and stays strictly compatible with Android API 33.</p>
 */
final class WatchAppCatalogStore {
    static final String FILE_NAME = "watch_apps_catalog.json";

    private WatchAppCatalogStore() {
    }

    static void save(Path dir, WatchAppCatalogCodec.Snapshot snapshot) throws IOException {
        PairScopedJsonStore.save(
                dir, FILE_NAME, ".watch_apps_catalog.", "Catalog", snapshot, WatchAppCatalogCodec::encodeUtf8);
    }

    static WatchAppCatalogCodec.Snapshot load(Path dir, UUID expectedPair) {
        return PairScopedJsonStore.load(
                dir,
                FILE_NAME,
                WatchAppCatalogCodec.MAX_JSON_BYTES,
                expectedPair,
                WatchAppCatalogCodec::decodeUtf8,
                WatchAppCatalogCodec.Snapshot::pair);
    }

    static void clearAll(Path dir) {
        PairScopedJsonStore.clear(dir, FILE_NAME);
    }
}
