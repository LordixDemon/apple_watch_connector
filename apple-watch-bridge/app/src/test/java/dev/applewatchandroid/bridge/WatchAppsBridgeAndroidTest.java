package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class WatchAppsBridgeAndroidTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void resolveWatchAppsForIpcTransfersBoundedUtf8BytesAndForcesOfflineReadOnly() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-apps-android-");
        try {
            WatchAppCatalogCodec.Snapshot liveSnap = new WatchAppCatalogCodec.Snapshot(
                    1, PAIR, EPOCH, 5L, NOW_MS, true, true, true, true,
                    List.of(new WatchAppCatalogCodec.AppEntry(
                            "com.example.timer", "Timer", Map.of("en", "Timer"), "1.0", "10",
                            AppSyncConduitCodec.APP_TYPE_USER, AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                            null, AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                            true, false, false, false)),
                    List.of(new WatchAppCatalogCodec.AvailableSystemApp(
                            "com.apple.NanoCalculator.watchkitapp", "Calculator", Map.of("en", "Calculator"),
                            null, null, AppSyncConduitCodec.APP_TYPE_SYSTEM,
                            AppSyncConduitCodec.APP_MODE_WATCH_ONLY, true)),
                    null);
            WatchAppCatalogStore.save(tempDir, liveSnap);

            // Live lookup keeps mutation flags enabled and sets live=true.
            CompanionBridgeService.WatchAppsLookup liveLookup =
                    CompanionBridgeService.resolveWatchAppsForIpc(liveSnap, tempDir, true, PAIR.toString());
            assertTrue(liveLookup.live());
            assertNotNull(liveLookup.utf8());
            assertTrue(liveLookup.utf8().length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
            WatchAppCatalogCodec.Snapshot decodedLive = WatchAppCatalogCodec.decodeUtf8(liveLookup.utf8());
            assertTrue(decodedLive.canUninstall("com.example.timer"));
            assertTrue(decodedLive.canReinstall("com.apple.NanoCalculator.watchkitapp"));

            // Offline fallback reads cached snapshot for matching pair and strips canUninstall/canReinstall!
            CompanionBridgeService.WatchAppsLookup offlineLookup =
                    CompanionBridgeService.resolveWatchAppsForIpc(null, tempDir, true, PAIR.toString());
            assertFalse(offlineLookup.live());
            assertNotNull(offlineLookup.utf8());
            WatchAppCatalogCodec.Snapshot decodedOffline = WatchAppCatalogCodec.decodeUtf8(offlineLookup.utf8());
            assertFalse(decodedOffline.canUninstall("com.example.timer"));
            assertFalse(decodedOffline.canReinstall("com.apple.NanoCalculator.watchkitapp"));
            assertEquals(1, decodedOffline.installed().size());

            // Foreign pair or hasPair=false returns null payload.
            assertNull(CompanionBridgeService.resolveWatchAppsForIpc(
                    null, tempDir, true, UUID.randomUUID().toString()).utf8());
            assertNull(CompanionBridgeService.resolveWatchAppsForIpc(
                    null, tempDir, false, PAIR.toString()).utf8());

            // Worst-case 512-app CJK snapshot saved to disk resolves cleanly in offline read-only mode <= 256 KiB.
            String cjkName = "時計アプリ".repeat(30);
            java.util.List<WatchAppCatalogCodec.AppEntry> bigInstalled = new java.util.ArrayList<>(512);
            for (int i = 0; i < 512; i++) {
                bigInstalled.add(new WatchAppCatalogCodec.AppEntry(
                        "com.example.cjk.app" + i, cjkName, Map.of("zh-Hans", cjkName), "1.0", "10",
                        AppSyncConduitCodec.APP_TYPE_USER, AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                        "com.example.ios.app" + i, AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                        true, false, false, false));
            }
            WatchAppCatalogCodec.Snapshot bigSnap = new WatchAppCatalogCodec.Snapshot(
                    1, PAIR, EPOCH, 10L, NOW_MS, true, true, true, true, bigInstalled, List.of(), null);
            WatchAppCatalogStore.save(tempDir, bigSnap);
            CompanionBridgeService.WatchAppsLookup bigOffline =
                    CompanionBridgeService.resolveWatchAppsForIpc(null, tempDir, true, PAIR.toString());
            assertFalse(bigOffline.live());
            assertNotNull(bigOffline.utf8());
            assertTrue(bigOffline.utf8().length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
            WatchAppCatalogCodec.Snapshot decodedBigOffline = WatchAppCatalogCodec.decodeUtf8(bigOffline.utf8());
            assertEquals(512, decodedBigOffline.installed().size());
            assertFalse(decodedBigOffline.canUninstall("com.example.cjk.app0"));
        } finally {
            WatchAppCatalogStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void clearWatchSettingsForNewGenerationHandlesNullFilesDirAndClearsCatalogFile() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-apps-clear-");
        try {
            WatchAppCatalogCodec.Snapshot snap = new WatchAppCatalogCodec.Snapshot(
                    1, PAIR, EPOCH, 1L, NOW_MS, true, true, true, true, List.of(), List.of(), null);
            WatchAppCatalogStore.save(tempDir, snap);
            assertNotNull(WatchAppCatalogStore.load(tempDir, PAIR));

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
            assertNotNull(WatchAppCatalogStore.load(tempDir, PAIR));

            // Real filesDir clears watch_apps_catalog.json.
            Context realDirContext = mock(Context.class);
            when(realDirContext.getApplicationContext()).thenReturn(realDirContext);
            when(realDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(realDirContext.getFilesDir()).thenReturn(tempDir.toFile());
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(realDirContext);
            assertNull(WatchAppCatalogStore.load(tempDir, PAIR));
        } finally {
            WatchAppCatalogStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }
}
