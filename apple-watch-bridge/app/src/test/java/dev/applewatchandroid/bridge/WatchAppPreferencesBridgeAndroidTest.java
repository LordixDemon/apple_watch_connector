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

public final class WatchAppPreferencesBridgeAndroidTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void resolveWatchAppPreferencesForIpcReturnsLiveOrOfflineReadOnlyUtf8Bytes() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-app-prefs-android-");
        try {
            WatchAppPreferencesCodec.Snapshot liveSnap = sampleSnapshot(true, 4L);
            WatchAppPreferencesStore.save(tempDir, liveSnap);

            // Live lookup keeps canEdit=true and live=true.
            CompanionBridgeService.WatchAppPreferencesLookup liveLookup =
                    CompanionBridgeService.resolveWatchAppPreferencesForIpc(liveSnap, tempDir, true, PAIR.toString());
            assertTrue(liveLookup.live());
            assertNotNull(liveLookup.utf8());
            assertTrue(liveLookup.utf8().length <= WatchAppPreferencesCodec.MAX_JSON_BYTES);
            WatchAppPreferencesCodec.Snapshot decodedLive = WatchAppPreferencesCodec.decodeUtf8(liveLookup.utf8());
            assertTrue(decodedLive.canEdit());
            assertTrue(decodedLive.appStore().activeDsidPresent());

            // Offline fallback reads cached snapshot for matching pair and forces canEdit=false.
            CompanionBridgeService.WatchAppPreferencesLookup offlineLookup =
                    CompanionBridgeService.resolveWatchAppPreferencesForIpc(null, tempDir, true, PAIR.toString());
            assertFalse(offlineLookup.live());
            assertNotNull(offlineLookup.utf8());
            WatchAppPreferencesCodec.Snapshot decodedOffline = WatchAppPreferencesCodec.decodeUtf8(offlineLookup.utf8());
            assertFalse(decodedOffline.canEdit());
            assertEquals(4L, decodedOffline.revision());

            // Foreign pair or hasPair=false returns null payload.
            assertNull(CompanionBridgeService.resolveWatchAppPreferencesForIpc(
                    null, tempDir, true, UUID.randomUUID().toString()).utf8());
            assertNull(CompanionBridgeService.resolveWatchAppPreferencesForIpc(
                    null, tempDir, false, PAIR.toString()).utf8());
        } finally {
            WatchAppPreferencesStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void validateWatchAppPreferencesUpdateEnforcesFailClosedPreconditions() {
        WatchAppPreferencesCodec.Snapshot readySnap = sampleSnapshot(true, 3L);
        WatchAppPreferencesCodec.Snapshot noDsidSnap = new WatchAppPreferencesCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true,
                new WatchAppPreferencesCodec.AppStoreState(true, false, false, true),
                WatchAppPreferencesCodec.IconPositionsState.UNOBSERVED,
                new WatchAppPreferencesCodec.FavoritesState(true, 2, List.of()),
                WatchAppPreferencesCodec.LiveActivitiesState.UNOBSERVED,
                WatchAppPreferencesCodec.BacklightPrivacyState.UNOBSERVED,
                WatchAppPreferencesCodec.ReturnToAppState.UNOBSERVED,
                WatchAppPreferencesCodec.DepthAutoLaunchState.UNOBSERVED,
                WatchAppPreferencesCodec.StingQuickSwitchState.UNOBSERVED);

        WatchAppPreferencesCodec.UpdateDelta appStoreDelta = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"appStore\",\"autoDownloadsEnabled\":true}");
        CompanionBridgeService.validateWatchAppPreferencesUpdate(appStoreDelta, readySnap);
        assertThrows(IllegalArgumentException.class,
                () -> CompanionBridgeService.validateWatchAppPreferencesUpdate(appStoreDelta, null));
        assertThrows(IllegalArgumentException.class,
                () -> CompanionBridgeService.validateWatchAppPreferencesUpdate(appStoreDelta, noDsidSnap));

        WatchAppPreferencesCodec.UpdateDelta moveDelta = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"iconPositions\",\"moveBundleId\":\"com.apple.NanoMusic\",\"toIndex\":0}");
        CompanionBridgeService.validateWatchAppPreferencesUpdate(moveDelta, readySnap);
        assertThrows(IllegalArgumentException.class,
                () -> CompanionBridgeService.validateWatchAppPreferencesUpdate(moveDelta, noDsidSnap));

        WatchAppPreferencesCodec.UpdateDelta tooManyFavs = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"favoriteApplications\",\"bundleIds\":[\"com.a\",\"com.b\",\"com.c\"]}");
        assertThrows(IllegalArgumentException.class,
                () -> CompanionBridgeService.validateWatchAppPreferencesUpdate(tooManyFavs, noDsidSnap));

        WatchAppPreferencesCodec.UpdateDelta sessionCapableDelta = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"returnToApp\",\"bundleId\":\"com.apple.SessionTrackerApp\",\"alwaysReturnInSession\":true}");
        CompanionBridgeService.validateWatchAppPreferencesUpdate(sessionCapableDelta, readySnap);
        assertThrows(IllegalArgumentException.class,
                () -> CompanionBridgeService.validateWatchAppPreferencesUpdate(sessionCapableDelta, noDsidSnap));
    }

    @Test
    public void clearWatchSettingsForNewGenerationHandlesNullDirAndClearsStoreAndMirror() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-app-prefs-clear-");
        try {
            WatchAppPreferencesStore.save(tempDir, sampleSnapshot(true, 1L));
            WatchAppPreferencesMirror mirror = new WatchAppPreferencesMirror(tempDir, PAIR);
            try {
                double appleNow = NOW_MS / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
                PairedSyncCodec.UserDefaultsKey key = new PairedSyncCodec.UserDefaultsKey(
                        WatchAppPreferencesCodec.KEY_MAX_FAVORITE_APPLICATIONS,
                        AppleBinaryPropertyList.encode(10L), Boolean.TRUE, appleNow);
                PairedSyncCodec.UserDefaultsMessage msg = new PairedSyncCodec.UserDefaultsMessage(
                        appleNow, WatchAppPreferencesCodec.DOMAIN_CAROUSEL, List.of(key), false);
                assertTrue(mirror.observe(msg, false, NOW_MS));
                msg.destroy();
                key.destroy();
            } finally {
                mirror.destroy();
            }
            assertNotNull(WatchAppPreferencesStore.load(tempDir, PAIR));
            assertTrue(Files.exists(tempDir.resolve(WatchAppPreferencesMirror.DIR_NAME)));

            WeatherLocationsMirror weatherMirror = new WeatherLocationsMirror(tempDir, PAIR);
            try (WeatherLocationsMirror.StagedPublish staged = weatherMirror.stagePublish(
                    List.of(new NativeWeatherLocationsCodec.City("Chicago", 41.8781, -87.6298, "America/Chicago")),
                    NOW_MS)) {
                weatherMirror.commitStagedPublish(staged);
            } finally {
                weatherMirror.destroy();
            }
            assertTrue(Files.exists(tempDir.resolve(WeatherLocationsMirror.DIR_NAME)));

            SharedPreferences mockPrefs = mock(SharedPreferences.class);
            SharedPreferences.Editor mockEditor = mock(SharedPreferences.Editor.class, RETURNS_SELF);
            when(mockPrefs.edit()).thenReturn(mockEditor);
            when(mockEditor.commit()).thenReturn(true);

            Context nullDirContext = mock(Context.class);
            when(nullDirContext.getApplicationContext()).thenReturn(nullDirContext);
            when(nullDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(nullDirContext.getFilesDir()).thenReturn(null);
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(nullDirContext);
            assertNotNull(WatchAppPreferencesStore.load(tempDir, PAIR));
            assertTrue(Files.exists(tempDir.resolve(WeatherLocationsMirror.DIR_NAME)));

            Context realDirContext = mock(Context.class);
            when(realDirContext.getApplicationContext()).thenReturn(realDirContext);
            when(realDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(realDirContext.getFilesDir()).thenReturn(tempDir.toFile());
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(realDirContext);
            assertNull(WatchAppPreferencesStore.load(tempDir, PAIR));
            assertFalse(Files.exists(tempDir.resolve(WatchAppPreferencesMirror.DIR_NAME)));
            assertFalse(Files.exists(tempDir.resolve(WeatherLocationsMirror.DIR_NAME)));
        } finally {
            WatchAppPreferencesStore.clearAll(tempDir);
            WatchAppPreferencesMirror.clearAll(tempDir);
            WeatherLocationsMirror.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void dispatcherTracksRevisionAndClearsOnDisconnect() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] notifications = {0};
        BridgeIpcDispatcher.OnWatchAppPreferencesListener listener = () -> notifications[0]++;
        dispatcher.updateConnectionState(false, "test");
        dispatcher.addWatchAppPreferencesListener(listener);
        try {
            dispatcher.observeWatchAppPreferences(sampleSnapshot(true, 1L));
            assertNull(dispatcher.watchAppPreferences(PAIR, EPOCH));
            assertEquals(0, notifications[0]);

            dispatcher.updateConnectionState(true, "test");
            dispatcher.observeWatchAppPreferences(sampleSnapshot(true, 2L));
            assertEquals(2L, dispatcher.watchAppPreferences(PAIR, EPOCH).revision());
            assertEquals(1, notifications[0]);

            // Regressing revision ignored.
            dispatcher.observeWatchAppPreferences(sampleSnapshot(true, 1L));
            assertEquals(2L, dispatcher.watchAppPreferences(PAIR, EPOCH).revision());
            assertEquals(1, notifications[0]);

            dispatcher.updateConnectionState(false, "test");
            assertNull(dispatcher.watchAppPreferences(PAIR, EPOCH));
        } finally {
            dispatcher.removeWatchAppPreferencesListener(listener);
            dispatcher.updateConnectionState(false, "test");
        }
    }

    private static WatchAppPreferencesCodec.Snapshot sampleSnapshot(boolean canEdit, long revision) {
        return new WatchAppPreferencesCodec.Snapshot(
                1, PAIR, EPOCH, revision, NOW_MS, canEdit,
                new WatchAppPreferencesCodec.AppStoreState(true, true, false, true),
                new WatchAppPreferencesCodec.IconPositionsState(true, true, 2L, List.of(
                        new WatchAppPreferencesCodec.IconNode("com.apple.NanoClock", 0, 0),
                        new WatchAppPreferencesCodec.IconNode("com.apple.NanoMusic", 1, 0))),
                new WatchAppPreferencesCodec.FavoritesState(true, 10, List.of("com.apple.NanoClock")),
                WatchAppPreferencesCodec.LiveActivitiesState.UNOBSERVED,
                WatchAppPreferencesCodec.BacklightPrivacyState.UNOBSERVED,
                new WatchAppPreferencesCodec.ReturnToAppState(true, List.of(
                        new WatchAppPreferencesCodec.ReturnToAppEntry(
                                "com.apple.SessionTrackerApp", 3600, true, true))),
                new WatchAppPreferencesCodec.DepthAutoLaunchState(true, 1, "com.apple.Depth", 0),
                new WatchAppPreferencesCodec.StingQuickSwitchState(true, true, Map.of("StartWorkout", true)));
    }
}
