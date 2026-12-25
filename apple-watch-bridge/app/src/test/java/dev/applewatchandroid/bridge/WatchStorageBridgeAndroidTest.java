package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class WatchStorageBridgeAndroidTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void resolveWatchStorageForIpcTransfersBoundedUtf8BytesAndForcesOfflineReadOnly() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-storage-android-");
        try {
            WatchStorageCodec.Snapshot liveSnap = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 5L, NOW_MS,
                    34_359_738_368L, 12_884_901_888L, 21_474_836_480L,
                    14_400L, 43_200L, true, false,
                    List.of(new WatchStorageCodec.CategoryEntry("CAT_APPS", "Apps", 5_000_000L, 100_000_000L, 50_000_000L)),
                    List.of(new WatchStorageCodec.AppUsageEntry(
                            "com.apple.NanoMusic", "Music", "1.0", "Apple Inc.",
                            5_000_000L, 100_000_000L, 50_000_000L, true, true)),
                    null);
            WatchStorageStore.save(tempDir, liveSnap);

            // Live lookup keeps canPurge=true and sets live=true.
            CompanionBridgeService.WatchStorageLookup liveLookup =
                    CompanionBridgeService.resolveWatchStorageForIpc(liveSnap, tempDir, true, PAIR.toString());
            assertTrue(liveLookup.live());
            assertNotNull(liveLookup.utf8());
            assertTrue(liveLookup.utf8().length <= WatchStorageCodec.MAX_JSON_BYTES);
            WatchStorageCodec.Snapshot decodedLive = WatchStorageCodec.decodeUtf8(liveLookup.utf8());
            assertTrue(decodedLive.canPurge("com.apple.NanoMusic"));

            // Offline fallback reads cached snapshot for matching pair and forces canPurge=false!
            CompanionBridgeService.WatchStorageLookup offlineLookup =
                    CompanionBridgeService.resolveWatchStorageForIpc(null, tempDir, true, PAIR.toString());
            assertFalse(offlineLookup.live());
            assertNotNull(offlineLookup.utf8());
            WatchStorageCodec.Snapshot decodedOffline = WatchStorageCodec.decodeUtf8(offlineLookup.utf8());
            assertFalse(decodedOffline.canPurge("com.apple.NanoMusic"));
            assertTrue(decodedOffline.apps().get(0).supportsManualPurge());
            assertEquals(1, decodedOffline.apps().size());

            // Foreign pair or hasPair=false returns null payload.
            assertNull(CompanionBridgeService.resolveWatchStorageForIpc(
                    null, tempDir, true, UUID.randomUUID().toString()).utf8());
            assertNull(CompanionBridgeService.resolveWatchStorageForIpc(
                    null, tempDir, false, PAIR.toString()).utf8());

            // Worst-case 512 CJK apps + 32 categories resolves cleanly in offline read-only mode <= 256 KiB.
            String cjkName = "時計ストレージ".repeat(20);
            List<WatchStorageCodec.AppUsageEntry> bigApps = new ArrayList<>(512);
            for (int i = 0; i < 512; i++) {
                bigApps.add(new WatchStorageCodec.AppUsageEntry(
                        "com.example.cjk.storage" + i, cjkName, "1.0", "Apple Inc.",
                        10_000L, 20_000L, 30_000L, true, true));
            }
            List<WatchStorageCodec.CategoryEntry> bigCats = new ArrayList<>(32);
            for (int i = 0; i < 32; i++) {
                bigCats.add(new WatchStorageCodec.CategoryEntry("CAT_" + i, cjkName, 1_000L, 2_000L, 3_000L));
            }
            WatchStorageCodec.Snapshot bigSnap = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 10L, NOW_MS,
                    34_359_738_368L, 12_884_901_888L, 21_474_836_480L,
                    null, null, true, false, bigCats, bigApps, null);
            WatchStorageStore.save(tempDir, bigSnap);
            CompanionBridgeService.WatchStorageLookup bigOffline =
                    CompanionBridgeService.resolveWatchStorageForIpc(null, tempDir, true, PAIR.toString());
            assertFalse(bigOffline.live());
            assertNotNull(bigOffline.utf8());
            assertTrue(bigOffline.utf8().length <= WatchStorageCodec.MAX_JSON_BYTES);
            WatchStorageCodec.Snapshot decodedBigOffline = WatchStorageCodec.decodeUtf8(bigOffline.utf8());
            assertEquals(512, decodedBigOffline.apps().size());
            assertEquals(32, decodedBigOffline.categories().size());
            assertFalse(decodedBigOffline.canPurge("com.example.cjk.storage0"));
        } finally {
            WatchStorageStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void clearWatchSettingsForNewGenerationHandlesNullFilesDirAndClearsStorageFile() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-storage-clear-");
        try {
            WatchStorageCodec.Snapshot snap = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 1L, NOW_MS, 1000L, 400L, 600L, null, null, true, false,
                    List.of(), List.of(), null);
            WatchStorageStore.save(tempDir, snap);
            assertNotNull(WatchStorageStore.load(tempDir, PAIR));

            SharedPreferences mockPrefs = mock(SharedPreferences.class);
            SharedPreferences.Editor mockEditor = mock(SharedPreferences.Editor.class, RETURNS_SELF);
            when(mockPrefs.edit()).thenReturn(mockEditor);
            when(mockEditor.commit()).thenReturn(true);

            // Null getFilesDir() must not throw NPE.
            Context nullDirContext = mock(Context.class);
            when(nullDirContext.getApplicationContext()).thenReturn(nullDirContext);
            when(nullDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(nullDirContext.getFilesDir()).thenReturn(null);
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(nullDirContext);
            assertNotNull(WatchStorageStore.load(tempDir, PAIR));

            // Real filesDir clears watch_storage_usage.json.
            Context realDirContext = mock(Context.class);
            when(realDirContext.getApplicationContext()).thenReturn(realDirContext);
            when(realDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(realDirContext.getFilesDir()).thenReturn(tempDir.toFile());
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(realDirContext);
            assertNull(WatchStorageStore.load(tempDir, PAIR));
        } finally {
            WatchStorageStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }
}
