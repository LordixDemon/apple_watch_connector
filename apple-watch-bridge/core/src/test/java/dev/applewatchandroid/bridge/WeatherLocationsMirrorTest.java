package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class WeatherLocationsMirrorTest {
    private static final UUID PAIR_A = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PAIR_B = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa");
    private static final long NOW_MS = 1_793_750_400_125L;

    private static NativeWeatherLocationsCodec.City chicago() {
        return new NativeWeatherLocationsCodec.City("Chicago", 41.8781, -87.6298, "America/Chicago");
    }

    private static NativeWeatherLocationsCodec.City cupertino() {
        return new NativeWeatherLocationsCodec.City("Cupertino", 37.323, -122.0, "America/Los_Angeles");
    }

    @Test
    public void twoPhaseStageAbortCommitReopenAndMonotonicClocks() throws IOException {
        Path root = Files.createTempDirectory("weather-mirror-test-");
        try {
            WeatherLocationsMirror mirror = new WeatherLocationsMirror(root, PAIR_A);
            NativeWeatherLocationsCodec.CrdtState initial = mirror.stateCopyForTesting();
            assertEquals(0L, initial.setClock);
            assertEquals(-1L, initial.orderGen);

            // Abort without commit leaves state and disk completely untouched.
            try (WeatherLocationsMirror.StagedPublish aborted =
                         mirror.stagePublish(List.of(chicago()), NOW_MS)) {
                assertTrue(aborted.npsProtobufPayload().length > 0);
                assertTrue(aborted.crdtBlobCopy().length > 0);
            }
            assertEquals(0L, mirror.stateCopyForTesting().setClock);
            assertEquals(-1L, mirror.stateCopyForTesting().orderGen);
            assertFalse(Files.exists(root.resolve(WeatherLocationsMirror.DIR_NAME)));

            // Commit persists mirror.bin and advances clocks.
            try (WeatherLocationsMirror.StagedPublish staged =
                         mirror.stagePublish(List.of(chicago()), NOW_MS)) {
                mirror.commitStagedPublish(staged);
                assertThrows(IllegalArgumentException.class, () -> mirror.commitStagedPublish(staged));
            }
            assertEquals(1L, mirror.stateCopyForTesting().setClock);
            assertEquals(0L, mirror.stateCopyForTesting().orderGen);
            assertTrue(Files.isRegularFile(root.resolve(WeatherLocationsMirror.DIR_NAME)
                    .resolve(PAIR_A.toString()).resolve(WeatherLocationsMirror.FILE_NAME)));

            // Reopen preserves identical 6 UUIDs and advances timestamps/clocks monotonically.
            mirror.destroy();
            assertFalse(mirror.available());
            assertThrows(IllegalStateException.class, () -> mirror.stagePublish(List.of(), NOW_MS));

            WeatherLocationsMirror reopened = new WeatherLocationsMirror(root, PAIR_A);
            try {
                NativeWeatherLocationsCodec.CrdtState loaded = reopened.stateCopyForTesting();
                assertEquals(initial.seqUuid, loaded.seqUuid);
                assertEquals(initial.setVersionUuid, loaded.setVersionUuid);
                assertEquals(1L, loaded.setClock);
                assertEquals(0L, loaded.orderGen);
                double prevTs = reopened.lastSourceTimestampForTesting();

                try (WeatherLocationsMirror.StagedPublish second =
                             reopened.stagePublish(List.of(chicago(), cupertino()), NOW_MS)) {
                    assertTrue("Timestamp must advance monotonically via Math.nextUp",
                            second.sourceTimestamp() > prevTs);
                    reopened.commitStagedPublish(second);
                }
                assertEquals(3L, reopened.stateCopyForTesting().setClock);
                assertEquals(1L, reopened.stateCopyForTesting().orderGen);
            } finally {
                reopened.destroy();
            }
        } finally {
            WeatherLocationsMirror.clearAll(root);
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void observeMergesLiveAndBackupWatchDataIgnoresMetadataOnlyAndPreservesCallerMessage()
            throws IOException {
        Path root = Files.createTempDirectory("weather-mirror-obs-");
        try {
            WeatherLocationsMirror mirror = new WeatherLocationsMirror(root, PAIR_A);
            double appleNow = NOW_MS / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;

            // 1. Non-weather domain or null short-circuits false before timestamp validation.
            assertFalse(mirror.observe(null, false, NOW_MS));
            PairedSyncCodec.UserDefaultsKey otherKey = new PairedSyncCodec.UserDefaultsKey(
                    "SomeKey", BinaryPropertyListCodec.encodeBoolean(true), null, null);
            PairedSyncCodec.UserDefaultsMessage otherMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow + 9999.0, "com.apple.other", List.of(otherKey), false);
            try {
                assertFalse(mirror.observe(otherMsg, false, NOW_MS));
            } finally {
                otherMsg.destroy();
                otherKey.destroy();
            }

            // 2. Backup envelope (timestamp = 0.0) merges Watch causal state without overwriting lastSourceTimestamp.
            NativeWeatherLocationsCodec.CrdtState watchState = NativeWeatherLocationsCodec.CrdtState.freshRandom();
            byte[] watchBlob = NativeWeatherLocationsCodec.encodeStatefulBlob(watchState, List.of(chicago()));
            byte[] watchPlist = BinaryPropertyListCodec.encodeDataRoot(watchBlob);
            PairedSyncCodec.UserDefaultsKey backupKey = new PairedSyncCodec.UserDefaultsKey(
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA, watchPlist, null, null);
            PairedSyncCodec.UserDefaultsMessage backupMsg = new PairedSyncCodec.UserDefaultsMessage(
                    0.0, NativeWeatherLocationsCodec.DOMAIN, List.of(backupKey), false);
            try {
                assertTrue(mirror.observe(backupMsg, true, NOW_MS));
                // Caller-owned message must NOT be destroyed by observe()!
                assertEquals(1, backupMsg.keys().size());
                assertEquals(0.0, mirror.lastSourceTimestampForTesting(), 0.0);
                NativeWeatherLocationsCodec.CrdtState afterBackup = mirror.stateCopyForTesting();
                assertTrue(afterBackup.observedSetVersion.containsKey(watchState.setVersionUuid));
                assertEquals(0L, afterBackup.orderGen);
            } finally {
                backupMsg.destroy();
                backupKey.destroy();
            }

            // 3. Metadata-only (key.value() == null) ignored safely without resetting state.
            PairedSyncCodec.UserDefaultsKey metaKey = new PairedSyncCodec.UserDefaultsKey(
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA, null, null, appleNow - 1.0);
            PairedSyncCodec.UserDefaultsMessage metaMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow - 1.0, NativeWeatherLocationsCodec.DOMAIN, List.of(metaKey), false);
            try {
                assertFalse(mirror.observe(metaMsg, false, NOW_MS));
                assertTrue(mirror.stateCopyForTesting().observedSetVersion.containsKey(watchState.setVersionUuid));
                assertEquals(0.0, mirror.lastSourceTimestampForTesting(), 0.0);
            } finally {
                metaMsg.destroy();
                metaKey.destroy();
            }

            // 4. Live observation advances Watch version, orderGen, and lastSourceTimestamp.
            byte[] watchBlob2 = NativeWeatherLocationsCodec.encodeStatefulBlob(
                    watchState, List.of(chicago(), cupertino()));
            byte[] watchPlist2 = BinaryPropertyListCodec.encodeDataRoot(watchBlob2);
            PairedSyncCodec.UserDefaultsKey liveKey = new PairedSyncCodec.UserDefaultsKey(
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA, watchPlist2, null, appleNow - 2.0);
            PairedSyncCodec.UserDefaultsMessage liveMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow - 2.0, NativeWeatherLocationsCodec.DOMAIN, List.of(liveKey), false);
            try {
                assertTrue(mirror.observe(liveMsg, false, NOW_MS));
                assertEquals(1, liveMsg.keys().size()); // caller message still intact
                assertEquals(1L, mirror.stateCopyForTesting().orderGen);
                assertEquals(appleNow - 2.0, mirror.lastSourceTimestampForTesting(), 0.0);
            } finally {
                liveMsg.destroy();
                liveKey.destroy();
            }

            // 5. Future timestamp > appleNow + 5.0 rejected.
            PairedSyncCodec.UserDefaultsKey futureKey = new PairedSyncCodec.UserDefaultsKey(
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA, watchPlist2, null, appleNow + 10.0);
            PairedSyncCodec.UserDefaultsMessage futureMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow + 10.0, NativeWeatherLocationsCodec.DOMAIN, List.of(futureKey), false);
            try {
                assertThrows(IllegalArgumentException.class, () -> mirror.observe(futureMsg, false, NOW_MS));
            } finally {
                futureMsg.destroy();
                futureKey.destroy();
            }

            // 6. Next phone publish strictly supersedes Watch's orderGen (1 -> 2).
            try (WeatherLocationsMirror.StagedPublish next = mirror.stagePublish(List.of(cupertino()), NOW_MS)) {
                mirror.commitStagedPublish(next);
            }
            assertEquals(2L, mirror.stateCopyForTesting().orderGen);
            mirror.destroy();
        } finally {
            WeatherLocationsMirror.clearAll(root);
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void prunesForeignPairsRejectsSymlinksAndClearAllIsSafe() throws IOException {
        Path root = Files.createTempDirectory("weather-mirror-sec-");
        Path outside = Files.createTempDirectory("weather-mirror-outside-");
        try {
            // Create state for PAIR_B, then open PAIR_A -> PAIR_B must be pruned.
            WeatherLocationsMirror foreign = new WeatherLocationsMirror(root, PAIR_B);
            try (WeatherLocationsMirror.StagedPublish staged = foreign.stagePublish(List.of(chicago()), NOW_MS)) {
                foreign.commitStagedPublish(staged);
            }
            foreign.destroy();
            Path foreignDir = root.resolve(WeatherLocationsMirror.DIR_NAME).resolve(PAIR_B.toString());
            assertTrue(Files.isDirectory(foreignDir));

            WeatherLocationsMirror active = new WeatherLocationsMirror(root, PAIR_A);
            assertFalse("Foreign pair directory must be pruned on open", Files.exists(foreignDir));
            try (WeatherLocationsMirror.StagedPublish staged = active.stagePublish(List.of(chicago()), NOW_MS)) {
                active.commitStagedPublish(staged);
            }
            active.destroy();

            // clearAll removes mirror directory cleanly and is null-safe & idempotent.
            WeatherLocationsMirror.clearAll(null);
            WeatherLocationsMirror.clearAll(root);
            assertFalse(Files.exists(root.resolve(WeatherLocationsMirror.DIR_NAME)));
            WeatherLocationsMirror.clearAll(root);

            // Symlink hardening on baseDir.
            Path outsideFile = outside.resolve("keep.txt");
            Files.write(outsideFile, new byte[] {1, 2, 3});
            Path symlinkBase = root.resolve(WeatherLocationsMirror.DIR_NAME);
            Files.createSymbolicLink(symlinkBase, outside);
            assertThrows(IOException.class, () -> new WeatherLocationsMirror(root, PAIR_A));
            WeatherLocationsMirror.clearAll(root);
            assertTrue("clearAll must not follow symlinked base directory", Files.exists(outsideFile));
            Files.deleteIfExists(symlinkBase);
        } finally {
            WeatherLocationsMirror.clearAll(root);
            Files.deleteIfExists(outside.resolve("keep.txt"));
            Files.deleteIfExists(outside);
            Files.deleteIfExists(root);
        }
    }
}
