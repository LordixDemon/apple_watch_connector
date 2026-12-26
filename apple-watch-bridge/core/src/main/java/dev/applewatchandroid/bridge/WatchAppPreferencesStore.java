package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Pair-scoped private disk cache for Watch App Preferences ({@code watch_app_prefs.json}).
 *
 * <p>Uses {@link PairScopedJsonStore} and {@link DurableFileIo} atomic owner-only file operations
 * and remains strictly compatible with Android API 33.</p>
 */
final class WatchAppPreferencesStore {
    static final String FILE_NAME = "watch_app_prefs.json";

    private WatchAppPreferencesStore() {
    }

    static void save(Path dir, WatchAppPreferencesCodec.Snapshot snapshot) throws IOException {
        PairScopedJsonStore.save(
                dir, FILE_NAME, ".watch_app_prefs.", "App preferences", snapshot, WatchAppPreferencesCodec::encodeUtf8);
    }

    static WatchAppPreferencesCodec.Snapshot load(Path dir, UUID expectedPair) {
        return PairScopedJsonStore.load(
                dir,
                FILE_NAME,
                WatchAppPreferencesCodec.MAX_JSON_BYTES,
                expectedPair,
                WatchAppPreferencesCodec::decodeUtf8,
                WatchAppPreferencesCodec.Snapshot::pair);
    }

    static void clearAll(Path dir) {
        PairScopedJsonStore.clear(dir, FILE_NAME);
    }
}
