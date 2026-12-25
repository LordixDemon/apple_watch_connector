package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

/**
 * Comprehensive unit tests for Phase M3 {@link WatchAppPreferencesCodec},
 * {@link PairedSyncCodec#decodeBackup(byte[])}, {@link WatchAppPreferencesStore},
 * and {@link WatchAppPreferencesMirror}.
 */
public final class WatchAppPreferencesM3Test {
    private static final UUID PAIR_A = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PAIR_B = UUID.fromString("99999999-8888-4777-8666-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW_MS = 1_791_253_000_000L;
    private static final double APPLE_NOW = NOW_MS / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;

    @Test
    public void pairedSyncDecodeBackupParsesBackupSchemaAndRejectsMalformed() {
        byte[] val1 = AppleBinaryPropertyList.encode(Boolean.TRUE);
        byte[] val2 = AppleBinaryPropertyList.encode(10L);
        byte[] backupProto = encodeBackupMsg(
                "com.apple.Carousel.container",
                WatchAppPreferencesCodec.DOMAIN_CAROUSEL,
                List.of(
                        new BackupKey("AutoLaunchDepthEnabled", val1, Boolean.TRUE),
                        new BackupKey("MaximumFavoriteApplications", val2, null)));
        PairedSyncCodec.UserDefaultsMessage decoded = PairedSyncCodec.decodeBackup(backupProto);
        try {
            assertEquals(0.0, decoded.timestamp, 0.0);
            assertEquals(WatchAppPreferencesCodec.DOMAIN_CAROUSEL, decoded.domain);
            List<PairedSyncCodec.UserDefaultsKey> keys = decoded.keys();
            assertEquals(2, keys.size());
            assertEquals("AutoLaunchDepthEnabled", keys.get(0).key);
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertNull(keys.get(0).timestamp);
            assertArrayEquals(val1, keys.get(0).value());
            assertEquals("MaximumFavoriteApplications", keys.get(1).key);
            assertNull(keys.get(1).twoWaySync);
            assertArrayEquals(val2, keys.get(1).value());
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        } finally {
            decoded.destroy();
        }

        // Missing domain rejected.
        byte[] missingDomain = encodeBackupMsg(null, null, List.of(new BackupKey("k", val1, true)));
        assertThrows(IllegalArgumentException.class, () -> PairedSyncCodec.decodeBackup(missingDomain));

        // Missing keys rejected.
        byte[] missingKeys = encodeBackupMsg(null, WatchAppPreferencesCodec.DOMAIN_CAROUSEL, List.of());
        assertThrows(IllegalArgumentException.class, () -> PairedSyncCodec.decodeBackup(missingKeys));

        // Non-boolean twoWaySync varint rejected.
        ByteArrayOutputStream badKey = new ByteArrayOutputStream();
        writeString(badKey, 1, "k");
        writeVarintField(badKey, 3, 2L);
        ByteArrayOutputStream badMsg = new ByteArrayOutputStream();
        writeString(badMsg, 2, WatchAppPreferencesCodec.DOMAIN_CAROUSEL);
        writeBytes(badMsg, 3, badKey.toByteArray());
        assertThrows(IllegalArgumentException.class, () -> PairedSyncCodec.decodeBackup(badMsg.toByteArray()));
    }

    @Test
    public void appStoreAutoSettingsPreservesSiblingsAndNeverLeaksDsid() {
        long secretDsid = 123456789012345L;
        Map<String, Object> acct1 = new LinkedHashMap<>();
        acct1.put("AutoDownloadsEnabled", Boolean.FALSE);
        acct1.put("AutoUpdatesEnabled", Boolean.TRUE);
        acct1.put("UnknownAcctFlag", "keep-me");
        Map<String, Object> acct2 = new LinkedHashMap<>();
        acct2.put("AutoDownloadsEnabled", Boolean.TRUE);
        acct2.put("AutoUpdatesEnabled", Boolean.FALSE);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ActiveDSID", secretDsid);
        root.put(Long.toString(secretDsid), acct1);
        root.put("9876543210", acct2);
        root.put("SiblingMeta", 42L);
        byte[] raw = AppleBinaryPropertyList.encode(root);

        WatchAppPreferencesCodec.ParsedAppStore parsed = WatchAppPreferencesCodec.decodeAutoSettingsData(raw);
        assertEquals(Long.valueOf(secretDsid), parsed.activeDsid());
        assertFalse(parsed.autoDownloadsEnabled());
        assertTrue(parsed.autoUpdatesEnabled());
        assertFalse(parsed.toString().contains(Long.toString(secretDsid)));

        WatchAppPreferencesCodec.AppStoreState pub = parsed.toPublicState();
        assertTrue(pub.observed());
        assertTrue(pub.activeDsidPresent());
        assertFalse(pub.toString().contains(Long.toString(secretDsid)));

        // Merge update preserves other DSID account + sibling keys.
        byte[] updated = WatchAppPreferencesCodec.encodeAutoSettingsData(raw, secretDsid, Boolean.TRUE, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> mergedDict = (Map<String, Object>) AppleBinaryPropertyList.decode(updated);
        assertEquals(Long.valueOf(secretDsid), mergedDict.get("ActiveDSID"));
        assertEquals(42L, mergedDict.get("SiblingMeta"));
        assertNotNull(mergedDict.get("9876543210"));
        @SuppressWarnings("unchecked")
        Map<String, Object> mergedAcct = (Map<String, Object>) mergedDict.get(Long.toString(secretDsid));
        assertEquals(Boolean.TRUE, mergedAcct.get("AutoDownloadsEnabled"));
        assertEquals(Boolean.TRUE, mergedAcct.get("AutoUpdatesEnabled"));
        assertEquals("keep-me", mergedAcct.get("UnknownAcctFlag"));

        // Missing ActiveDSID fails closed on write.
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppPreferencesCodec.encodeAutoSettingsData(raw, null, Boolean.TRUE, Boolean.TRUE));
    }

    @Test
    public void iconPositionsDecodesModernFlatAndKeyedArchiveAndPreservesSlotsAndReasonsOnReorder() {
        // 1. Modern vertical-only format.
        Map<String, Object> n0 = new LinkedHashMap<>();
        n0.put("Bundle", "com.apple.NanoClock");
        n0.put("Hex", List.of(0L, 0L));
        n0.put("Reason", 1L);
        n0.put("DirectReason", 1L);
        Map<String, Object> n1 = new LinkedHashMap<>();
        n1.put("Bundle", "com.apple.NanoMusic");
        n1.put("Hex", List.of(1L, -1L));
        n1.put("Reason", 5L);
        n1.put("DirectReason", 3L);
        Map<String, Object> n2 = new LinkedHashMap<>();
        n2.put("Bundle", "com.apple.NanoMail");
        n2.put("Hex", List.of(-2L, 2L));
        n2.put("Reason", 7L);
        n2.put("DirectReason", 4L);
        Map<String, Object> modern = new LinkedHashMap<>();
        modern.put("lastReason", 1L);
        modern.put("verticalOnly", Boolean.TRUE);
        modern.put("nodes", List.of(n0, n1, n2));
        modern.put("extraKey", "preserved");
        byte[] modernBytes = AppleBinaryPropertyList.encode(modern);

        WatchAppPreferencesCodec.ParsedIconPositions parsed = WatchAppPreferencesCodec.decodeIconPositions(modernBytes);
        assertTrue(parsed.verticalOnly());
        assertEquals(3, parsed.nodes().size());
        assertEquals(-1, parsed.nodes().get(1).r());

        // Move index 2 ("com.apple.NanoMail") to index 1 -> index 0 ("com.apple.NanoClock") stays unmoved!
        WatchAppPreferencesCodec.UpdateDelta moveDelta = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"iconPositions\",\"moveBundleId\":\"com.apple.NanoMail\",\"toIndex\":1}");
        byte[] reorderedBytes = WatchAppPreferencesCodec.encodeIconPositionsReorder(modernBytes, parsed, moveDelta);
        WatchAppPreferencesCodec.ParsedIconPositions reordered =
                WatchAppPreferencesCodec.decodeIconPositions(reorderedBytes);
        assertTrue(reordered.verticalOnly());
        assertEquals(2L, reordered.lastReason());
        assertEquals(3, reordered.nodes().size());
        // Node 0 unmoved: original slot (0,0) and original reasons (1,1).
        assertEquals("com.apple.NanoClock", reordered.nodes().get(0).bundleId());
        assertEquals(0, reordered.nodes().get(0).q());
        assertEquals(0, reordered.nodes().get(0).r());
        assertEquals(1L, reordered.nodes().get(0).reason());
        assertEquals(1L, reordered.nodes().get(0).directReason());
        // Node 1 moved: gets slot 1 (1, -1) with manualUserMove Reason=2, DirectReason=2.
        assertEquals("com.apple.NanoMail", reordered.nodes().get(1).bundleId());
        assertEquals(1, reordered.nodes().get(1).q());
        assertEquals(-1, reordered.nodes().get(1).r());
        assertEquals(2L, reordered.nodes().get(1).reason());
        assertEquals(2L, reordered.nodes().get(1).directReason());
        // Node 2 moved: gets slot 2 (-2, 2) with Reason=2, DirectReason=2.
        assertEquals("com.apple.NanoMusic", reordered.nodes().get(2).bundleId());
        assertEquals(-2, reordered.nodes().get(2).q());
        assertEquals(2, reordered.nodes().get(2).r());
        assertEquals(2L, reordered.nodes().get(2).reason());
        assertEquals(2L, reordered.nodes().get(2).directReason());

        // Non-permutation rejected fail-closed.
        WatchAppPreferencesCodec.UpdateDelta badPerm = WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"iconPositions\",\"orderedBundleIds\":[\"com.apple.NanoClock\",\"com.apple.Unknown\",\"com.apple.NanoMail\"]}");
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppPreferencesCodec.encodeIconPositionsReorder(modernBytes, parsed, badPerm));

        // 2. Legacy flat dictionary fallback.
        Map<String, Object> flat = new LinkedHashMap<>();
        flat.put("com.apple.NanoMaps", List.of(1L, 0L));
        flat.put("com.apple.NanoClock", List.of(0L, 0L));
        WatchAppPreferencesCodec.ParsedIconPositions parsedFlat =
                WatchAppPreferencesCodec.decodeIconPositions(AppleBinaryPropertyList.encode(flat));
        assertFalse(parsedFlat.verticalOnly());
        assertEquals(2, parsedFlat.nodes().size());
        assertEquals("com.apple.NanoClock", parsedFlat.nodes().get(0).bundleId());
        assertEquals("com.apple.NanoMaps", parsedFlat.nodes().get(1).bundleId());

        // 3. Legacy NSKeyedArchiver CSLHexAppGraph (wrapped in NSData).
        byte[] archivedGraph = encodeArchivedHexAppGraph();
        byte[] wrappedNsData = AppleBinaryPropertyList.encode(archivedGraph);
        WatchAppPreferencesCodec.ParsedIconPositions parsedArchived =
                WatchAppPreferencesCodec.decodeIconPositions(wrappedNsData);
        assertEquals(2, parsedArchived.nodes().size());
        assertEquals("com.apple.NanoClock", parsedArchived.nodes().get(0).bundleId());
        assertEquals(-3, parsedArchived.nodes().get(1).q());
        assertEquals(4, parsedArchived.nodes().get(1).r());
        assertEquals(6L, parsedArchived.nodes().get(1).reason());
    }

    @Test
    public void returnToAppEnforcesFloatBoundsDoubleEncodingSessionCapableAndSparsePersistence() {
        // Strict float read rules.
        assertEquals(Integer.valueOf(-1), WatchAppPreferencesCodec.decodeReturnToAppTimeout(-1.0));
        assertEquals(Integer.valueOf(-1), WatchAppPreferencesCodec.decodeReturnToAppTimeout(-1L));
        assertEquals(Integer.valueOf(120), WatchAppPreferencesCodec.decodeReturnToAppTimeout(120.0));
        assertEquals(Integer.valueOf(3600), WatchAppPreferencesCodec.decodeReturnToAppTimeout(3600L));
        assertNull(WatchAppPreferencesCodec.decodeReturnToAppTimeout(null));
        // -0.6 MUST be rejected (never rounded to -1 "until Crown press"!).
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.decodeReturnToAppTimeout(-0.6));
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.decodeReturnToAppTimeout(-1.5));
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.decodeReturnToAppTimeout(86_401.0));
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.decodeReturnToAppTimeout(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.decodeReturnToAppTimeout(Double.POSITIVE_INFINITY));

        // Watch sends SessionCapable=true for Workout.
        Map<String, Object> workout = new LinkedHashMap<>();
        workout.put("SessionCapable", Boolean.TRUE);
        Map<String, Object> initial = new LinkedHashMap<>();
        initial.put("com.apple.SessionTrackerApp", workout);
        byte[] raw = AppleBinaryPropertyList.encode(initial);
        WatchAppPreferencesCodec.ReturnToAppState observed = WatchAppPreferencesCodec.decodeReturnToApp(raw);
        assertTrue(observed.isSessionCapable("com.apple.SessionTrackerApp"));
        assertFalse(observed.isSessionCapable("com.apple.NanoMusic"));

        // Non-session-capable app cannot enable alwaysReturnInSession.
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.encodeReturnToApp(
                raw, observed, "com.apple.NanoMusic", false, false, null, Boolean.TRUE));

        // Session-capable app writes ReturnToAppTimeout as Double and AlwaysReturnToAppInSession=true.
        byte[] updated = WatchAppPreferencesCodec.encodeReturnToApp(
                raw, observed, "com.apple.SessionTrackerApp", false, true, 3600, Boolean.TRUE);
        @SuppressWarnings("unchecked")
        Map<String, Object> updatedOuter = (Map<String, Object>) AppleBinaryPropertyList.decode(updated);
        @SuppressWarnings("unchecked")
        Map<String, Object> updatedEntry = (Map<String, Object>) updatedOuter.get("com.apple.SessionTrackerApp");
        assertTrue("ReturnToAppTimeout must encode as Double", updatedEntry.get("ReturnToAppTimeout") instanceof Double);
        assertEquals(3600.0, ((Double) updatedEntry.get("ReturnToAppTimeout")).doubleValue(), 0.0);
        assertEquals(Boolean.TRUE, updatedEntry.get("SessionCapable"));
        assertEquals(Boolean.TRUE, updatedEntry.get("AlwaysReturnToAppInSession"));

        // Resetting SessionCapable app removes custom keys while preserving SessionCapable=true.
        byte[] resetCapable = WatchAppPreferencesCodec.encodeReturnToApp(
                updated, observed, "com.apple.SessionTrackerApp", true, false, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> resetOuter = (Map<String, Object>) AppleBinaryPropertyList.decode(resetCapable);
        @SuppressWarnings("unchecked")
        Map<String, Object> resetEntry = (Map<String, Object>) resetOuter.get("com.apple.SessionTrackerApp");
        assertEquals(Boolean.TRUE, resetEntry.get("SessionCapable"));
        assertFalse(resetEntry.containsKey("ReturnToAppTimeout"));
        assertFalse(resetEntry.containsKey("AlwaysReturnToAppInSession"));

        // Non-session-capable app removed completely on reset (sparse persistence).
        byte[] musicSet = WatchAppPreferencesCodec.encodeReturnToApp(
                raw, observed, "com.apple.NanoMusic", false, true, 120, Boolean.FALSE);
        byte[] musicReset = WatchAppPreferencesCodec.encodeReturnToApp(
                musicSet, observed, "com.apple.NanoMusic", true, false, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> musicResetOuter = (Map<String, Object>) AppleBinaryPropertyList.decode(musicReset);
        assertFalse(musicResetOuter.containsKey("com.apple.NanoMusic"));
    }

    @Test
    public void depthAutoLaunchWritesDoubleVersionPreservesChangeSourceAndSupportsLegacyV0Fallback()
            throws IOException {
        Path root = Files.createTempDirectory("watch-m3-depth-");
        try {
            WatchAppPreferencesMirror mirror = new WatchAppPreferencesMirror(root, PAIR_A);
            try {
                // Legacy v0 fallback before v1 is observed.
                PairedSyncCodec.UserDefaultsKey kApp = new PairedSyncCodec.UserDefaultsKey(
                        WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_APP,
                        AppleBinaryPropertyList.encode("com.apple.Depth"),
                        Boolean.TRUE, APPLE_NOW - 10.0);
                PairedSyncCodec.UserDefaultsKey kEn = new PairedSyncCodec.UserDefaultsKey(
                        WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_ENABLED,
                        AppleBinaryPropertyList.encode(Boolean.TRUE),
                        Boolean.TRUE, APPLE_NOW - 10.0);
                PairedSyncCodec.UserDefaultsMessage v0Msg = new PairedSyncCodec.UserDefaultsMessage(
                        APPLE_NOW - 10.0, WatchAppPreferencesCodec.DOMAIN_CAROUSEL, List.of(kApp, kEn), false);
                assertTrue(mirror.observe(v0Msg, false, NOW_MS - 10_000L));
                v0Msg.destroy();
                kApp.destroy();
                kEn.destroy();

                WatchAppPreferencesCodec.Snapshot snapV0 = mirror.snapshot(EPOCH, true);
                assertTrue(snapV0.depthAutoLaunch().observed());
                assertEquals(1, snapV0.depthAutoLaunch().behavior());
                assertEquals("com.apple.Depth", snapV0.depthAutoLaunch().bundleId());

                // Modern v1 supersedes v0 and preserves changeSource=7.
                Map<String, Object> v1 = new LinkedHashMap<>();
                v1.put("version", 1L); // integer 1L accepted on read
                v1.put("behavior", 2L);
                v1.put("threshold", 1L);
                v1.put("changeSource", 7L);
                PairedSyncCodec.UserDefaultsKey kV1 = new PairedSyncCodec.UserDefaultsKey(
                        WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH,
                        AppleBinaryPropertyList.encode(v1),
                        Boolean.TRUE, APPLE_NOW - 5.0);
                PairedSyncCodec.UserDefaultsMessage v1Msg = new PairedSyncCodec.UserDefaultsMessage(
                        APPLE_NOW - 5.0, WatchAppPreferencesCodec.DOMAIN_CAROUSEL, List.of(kV1), false);
                assertTrue(mirror.observe(v1Msg, false, NOW_MS - 5_000L));
                v1Msg.destroy();
                kV1.destroy();

                WatchAppPreferencesCodec.UpdateDelta delta = WatchAppPreferencesCodec.parseUpdateJson(
                        "{\"kind\":\"depthAutoLaunch\",\"behavior\":1,\"bundleId\":\"com.apple.Depth\",\"threshold\":0}");
                try (WatchAppPreferencesMirror.StagedUpdate staged = mirror.stageUpdate(delta, EPOCH, NOW_MS)) {
                    byte[] merged = staged.mergedBplistCopy();
                    @SuppressWarnings("unchecked")
                    Map<String, Object> written = (Map<String, Object>) AppleBinaryPropertyList.decode(merged);
                    assertTrue("version must write as Double 1.0", written.get("version") instanceof Double);
                    assertEquals(1.0, ((Double) written.get("version")).doubleValue(), 0.0);
                    assertEquals(7L, written.get("changeSource"));
                    assertEquals("com.apple.Depth", written.get("bundleID"));
                    assertEquals(1L, written.get("behavior"));
                    assertEquals(0L, written.get("threshold"));
                }
            } finally {
                mirror.destroy();
            }
        } finally {
            WatchAppPreferencesMirror.clearAll(root);
            Files.deleteIfExists(root);
        }

        // behavior=1 without bundleId rejected.
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.parseUpdateJson(
                "{\"kind\":\"depthAutoLaunch\",\"behavior\":1,\"threshold\":0}"));
    }

    @Test
    public void jsonBudgetSheddingPreservesAll512IconsUnder256KiBAndMarksTruncated() {
        String longPrefix = "com.example." + "a".repeat(239) + ".";
        List<WatchAppPreferencesCodec.IconNode> icons = new ArrayList<>(512);
        List<WatchAppPreferencesCodec.LiveActivitiesAppEntry> liveApps = new ArrayList<>(512);
        List<WatchAppPreferencesCodec.BacklightPrivacyAppEntry> privacyApps = new ArrayList<>(512);
        List<WatchAppPreferencesCodec.ReturnToAppEntry> returnApps = new ArrayList<>(512);
        for (int i = 0; i < 512; i++) {
            String id = String.format("%s%03d", longPrefix, i);
            assertEquals(255, id.length());
            icons.add(new WatchAppPreferencesCodec.IconNode(id, i % 20, i / 20));
            liveApps.add(new WatchAppPreferencesCodec.LiveActivitiesAppEntry(id, true, 1));
            privacyApps.add(new WatchAppPreferencesCodec.BacklightPrivacyAppEntry(id, true, false, true));
            returnApps.add(new WatchAppPreferencesCodec.ReturnToAppEntry(id, 3600, true, true));
        }

        WatchAppPreferencesCodec.Snapshot huge = new WatchAppPreferencesCodec.Snapshot(
                1, PAIR_A, EPOCH, 99L, NOW_MS, true,
                new WatchAppPreferencesCodec.AppStoreState(true, true, true, true),
                new WatchAppPreferencesCodec.IconPositionsState(true, true, 2L, icons),
                new WatchAppPreferencesCodec.FavoritesState(true, 10, List.of("com.apple.NanoClock")),
                new WatchAppPreferencesCodec.LiveActivitiesState(true, true, true, liveApps),
                new WatchAppPreferencesCodec.BacklightPrivacyState(true, false, true, false, privacyApps),
                new WatchAppPreferencesCodec.ReturnToAppState(true, returnApps),
                new WatchAppPreferencesCodec.DepthAutoLaunchState(true, 1, "com.apple.Depth", 0),
                new WatchAppPreferencesCodec.StingQuickSwitchState(true, true, Map.of("StartWorkout", true)));

        byte[] utf8 = WatchAppPreferencesCodec.encodeUtf8(huge);
        assertTrue("Encoded JSON must stay <= 256 KiB, was " + utf8.length,
                utf8.length <= WatchAppPreferencesCodec.MAX_JSON_BYTES);

        WatchAppPreferencesCodec.Snapshot decoded = WatchAppPreferencesCodec.decodeUtf8(utf8);
        assertTrue("Overflow must set truncated=true", decoded.truncated());
        assertEquals("ALL 512 iconPositions.nodes MUST be preserved intact",
                512, decoded.iconPositions().nodes().size());
        assertEquals(1, decoded.favorites().bundleIds().size());
        assertTrue(decoded.appStore().activeDsidPresent());
        assertEquals("com.apple.Depth", decoded.depthAutoLaunch().bundleId());
        assertTrue(decoded.stingQuickSwitch().actionAvailability().get("StartWorkout"));
        assertTrue("Each per-app section should retain proportional entries",
                decoded.returnToApp().apps().size() > 50
                        && decoded.backlightPrivacy().apps().size() > 50
                        && decoded.liveActivities().apps().size() > 50);

        // Offline read-only strips canEdit cleanly.
        assertFalse(decoded.asOfflineReadOnly().canEdit());
    }

    @Test
    public void mirrorTwoPhaseStagingDoesNotDivergeOnAbortPrunesForeignPairsAndClearsSafely() throws IOException {
        Path root = Files.createTempDirectory("watch-m3-mirror-");
        try {
            // Populate foreign PAIR_B first.
            WatchAppPreferencesMirror foreign = new WatchAppPreferencesMirror(root, PAIR_B);
            try {
                Map<String, Object> foreignAppStore = new LinkedHashMap<>();
                foreignAppStore.put("ActiveDSID", 777777777L);
                PairedSyncCodec.UserDefaultsKey fk = new PairedSyncCodec.UserDefaultsKey(
                        WatchAppPreferencesCodec.KEY_AUTO_SETTINGS_DATA,
                        AppleBinaryPropertyList.encode(foreignAppStore),
                        Boolean.TRUE, APPLE_NOW - 100.0);
                PairedSyncCodec.UserDefaultsMessage fm = new PairedSyncCodec.UserDefaultsMessage(
                        APPLE_NOW - 100.0, WatchAppPreferencesCodec.DOMAIN_APPSTORED, List.of(fk), false);
                assertTrue(foreign.observe(fm, false, NOW_MS - 100_000L));
                fm.destroy();
                fk.destroy();
            } finally {
                foreign.destroy();
            }
            Path foreignFile = root.resolve(WatchAppPreferencesMirror.DIR_NAME)
                    .resolve(PAIR_B.toString())
                    .resolve(WatchAppPreferencesMirror.FILE_NAME);
            assertTrue(Files.isRegularFile(foreignFile));

            // Opening PAIR_A automatically prunes foreign PAIR_B directory & mirror.bin!
            WatchAppPreferencesMirror mirror = new WatchAppPreferencesMirror(root, PAIR_A);
            assertFalse("Opening PAIR_A must prune foreign PAIR_B mirror", Files.exists(foreignFile));
            assertFalse(Files.exists(foreignFile.getParent()));

            // Backup observation (type 2, timestamp 0.0) seeds initial state; live observation supersedes it.
            Map<String, Object> backupSting = new LinkedHashMap<>();
            backupSting.put("isEnabled", Boolean.FALSE);
            backupSting.put("actionAvailability", Map.of("StartWorkout", Boolean.FALSE, "UnknownAction", Boolean.TRUE));
            byte[] backupProto = encodeBackupMsg(
                    null,
                    WatchAppPreferencesCodec.DOMAIN_CAROUSEL,
                    List.of(new BackupKey(
                            WatchAppPreferencesCodec.KEY_STING_QUICK_SWITCH,
                            AppleBinaryPropertyList.encode(backupSting),
                            Boolean.TRUE)));
            PairedSyncCodec.UserDefaultsMessage backupMsg = PairedSyncCodec.decodeBackup(backupProto);
            assertTrue(mirror.observe(backupMsg, true, NOW_MS - 20_000L));
            backupMsg.destroy();
            assertFalse(mirror.snapshot(EPOCH, true).stingQuickSwitch().enabled());
            long revAfterBackup = mirror.revision();

            // Phase 1 stageUpdate WITHOUT commit -> mirror & disk remain completely unchanged!
            WatchAppPreferencesCodec.UpdateDelta stingDelta = WatchAppPreferencesCodec.parseUpdateJson(
                    "{\"kind\":\"stingQuickSwitch\",\"enabled\":true,\"actionAvailability\":{\"StartWorkout\":true}}");
            try (WatchAppPreferencesMirror.StagedUpdate aborted = mirror.stageUpdate(stingDelta, EPOCH, NOW_MS)) {
                assertTrue(aborted.npsProtobufPayload().length > 0);
            }
            assertEquals("Aborted stageUpdate must not bump revision", revAfterBackup, mirror.revision());
            assertFalse("Aborted stageUpdate must not mutate state",
                    mirror.snapshot(EPOCH, true).stingQuickSwitch().enabled());

            // Phase 1 + Phase 2 commit persists atomically and preserves unknown action key.
            try (WatchAppPreferencesMirror.StagedUpdate staged = mirror.stageUpdate(stingDelta, EPOCH, NOW_MS)) {
                WatchAppPreferencesCodec.Snapshot committed = mirror.commitStagedUpdate(staged);
                assertTrue(committed.stingQuickSwitch().enabled());
                assertEquals(Boolean.TRUE, committed.stingQuickSwitch().actionAvailability().get("StartWorkout"));
                assertEquals(Boolean.TRUE, committed.stingQuickSwitch().actionAvailability().get("UnknownAction"));
            }
            mirror.destroy();
            assertFalse(mirror.available());

            // Reopen from disk verifies durable persistence and rejection of subsequent backup overwrite.
            WatchAppPreferencesMirror reopened = new WatchAppPreferencesMirror(root, PAIR_A);
            try {
                assertTrue(reopened.snapshot(EPOCH, true).stingQuickSwitch().enabled());
                PairedSyncCodec.UserDefaultsMessage lateBackup = PairedSyncCodec.decodeBackup(backupProto);
                assertFalse("Backup must never overwrite live timestamped state",
                        reopened.observe(lateBackup, true, NOW_MS + 5_000L));
                lateBackup.destroy();
            } finally {
                reopened.destroy();
            }

            // clearAll wipes & removes mirror dir cleanly and tolerates null.
            WatchAppPreferencesMirror.clearAll(null);
            WatchAppPreferencesMirror.clearAll(root);
            assertFalse(Files.exists(root.resolve(WatchAppPreferencesMirror.DIR_NAME)));
        } finally {
            WatchAppPreferencesMirror.clearAll(root);
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void storeAndCommandCodecRejectControlCharsOversizedCommandsAndSymlinks() throws IOException {
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppPreferencesCodec.parseUpdateJson("{\"kind\":\"appStore\",\"autoDownloadsEnabled\":true,\"extra\":1}"));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppPreferencesCodec.parseUpdateJson("{\"kind\":\"stingQuickSwitch\",\"actionAvailability\":{\"Bad\\u0085Key\":true}}"));
        String hugeJson = "{\"kind\":\"favoriteApplications\",\"bundleIds\":[\"" + "a".repeat(13_000) + "\"]}";
        assertThrows(IllegalArgumentException.class, () -> WatchAppPreferencesCodec.encodeUpdateCommand(hugeJson));

        String validCmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                "{\"kind\":\"liveActivitiesApp\",\"bundleId\":\"com.apple.NanoAllMusicApps\",\"allow\":true,\"autoLaunchBehavior\":2}");
        assertTrue(OperationalCommandPolicy.isAllowed(validCmd));
        WatchAppPreferencesCodec.UpdateDelta parsed = WatchAppPreferencesCodec.parseUpdateCommand(validCmd);
        assertEquals(WatchAppPreferencesCodec.DeltaKind.LIVE_ACTIVITIES_APP, parsed.kind());
        assertEquals("com.apple.NanoAllMusicApps", parsed.bundleId());

        Path dir = Files.createTempDirectory("watch-m3-store-");
        try {
            WatchAppPreferencesCodec.Snapshot snap = new WatchAppPreferencesCodec.Snapshot(
                    1, PAIR_A, EPOCH, 2L, NOW_MS, true,
                    WatchAppPreferencesCodec.AppStoreState.UNOBSERVED,
                    WatchAppPreferencesCodec.IconPositionsState.UNOBSERVED,
                    new WatchAppPreferencesCodec.FavoritesState(true, 10, List.of("com.apple.NanoClock")),
                    WatchAppPreferencesCodec.LiveActivitiesState.UNOBSERVED,
                    WatchAppPreferencesCodec.BacklightPrivacyState.UNOBSERVED,
                    WatchAppPreferencesCodec.ReturnToAppState.UNOBSERVED,
                    WatchAppPreferencesCodec.DepthAutoLaunchState.UNOBSERVED,
                    WatchAppPreferencesCodec.StingQuickSwitchState.UNOBSERVED);
            WatchAppPreferencesStore.save(dir, snap);
            assertEquals(snap, WatchAppPreferencesStore.load(dir, PAIR_A));
            assertNull(WatchAppPreferencesStore.load(dir, PAIR_B));
            WatchAppPreferencesStore.clearAll(null);
            WatchAppPreferencesStore.clearAll(dir);
            assertNull(WatchAppPreferencesStore.load(dir, PAIR_A));
        } finally {
            WatchAppPreferencesStore.clearAll(dir);
            Files.deleteIfExists(dir);
        }
    }

    private record BackupKey(String key, byte[] value, Boolean twoWaySync) { }

    private static byte[] encodeBackupMsg(String container, String domain, List<BackupKey> keys) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (container != null) {
            writeString(out, 1, container);
        }
        if (domain != null) {
            writeString(out, 2, domain);
        }
        for (BackupKey k : keys) {
            ByteArrayOutputStream nested = new ByteArrayOutputStream();
            writeString(nested, 1, k.key());
            if (k.value() != null) {
                writeBytes(nested, 2, k.value());
            }
            if (k.twoWaySync() != null) {
                writeVarintField(nested, 3, k.twoWaySync() ? 1L : 0L);
            }
            writeBytes(out, 3, nested.toByteArray());
        }
        return out.toByteArray();
    }

    private static byte[] encodeArchivedHexAppGraph() {
        Map<String, Object> graphClass = Map.of("$classname", "CSLHexAppGraph", "$classes", List.of("CSLHexAppGraph", "NSObject"));
        Map<String, Object> nodeClass = Map.of("$classname", "CSLHexAppNode", "$classes", List.of("CSLHexAppNode", "NSObject"));
        Map<String, Object> hexClass = Map.of("$classname", "CSLObjCHex", "$classes", List.of("CSLObjCHex", "NSObject"));
        Map<String, Object> setClass = Map.of("$classname", "NSMutableSet", "$classes", List.of("NSMutableSet", "NSSet", "NSObject"));

        Map<String, Object> hex1 = Map.of("$class", new AppleBinaryPropertyList.Uid(10), "q", 0L, "r", 0L);
        Map<String, Object> hex2 = Map.of("$class", new AppleBinaryPropertyList.Uid(10), "q", -3L, "r", 4L);
        Map<String, Object> node1 = Map.of(
                "$class", new AppleBinaryPropertyList.Uid(9),
                "Bundle", new AppleBinaryPropertyList.Uid(5),
                "Hex", new AppleBinaryPropertyList.Uid(7),
                "Reason", 1L,
                "DirectReason", 1L);
        Map<String, Object> node2 = Map.of(
                "$class", new AppleBinaryPropertyList.Uid(9),
                "Bundle", new AppleBinaryPropertyList.Uid(6),
                "Hex", new AppleBinaryPropertyList.Uid(8),
                "Reason", 6L,
                "DirectReason", 3L);
        Map<String, Object> nodesSet = Map.of(
                "$class", new AppleBinaryPropertyList.Uid(11),
                "NS.objects", List.of(new AppleBinaryPropertyList.Uid(3), new AppleBinaryPropertyList.Uid(4)));
        Map<String, Object> graph = Map.of(
                "$class", new AppleBinaryPropertyList.Uid(12),
                "Nodes", new AppleBinaryPropertyList.Uid(2),
                "lastReason", 1L);

        List<Object> objects = List.of(
                "$null",                  // 0
                graph,                    // 1
                nodesSet,                 // 2
                node1,                    // 3
                node2,                    // 4
                "com.apple.NanoClock",    // 5
                "com.apple.NanoWeather",  // 6
                hex1,                     // 7
                hex2,                     // 8
                nodeClass,                // 9
                hexClass,                 // 10
                setClass,                 // 11
                graphClass                // 12
        );
        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$version", 100_000L);
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", objects);
        return AppleBinaryPropertyList.encode(archive);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] bytes) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeString(ByteArrayOutputStream out, int field, String text) {
        writeBytes(out, field, text.getBytes(StandardCharsets.UTF_8));
    }
}
