package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Android :app unit tests for Phase M4:
 * WatchAppTransferDispatcher chunked upload lifecycle (long byteOffset/totalBytes, incremental SHA-256,
 * detach + background completeDetachedFinish, profile staging + profileBytes wipe, clearAll safety),
 * BridgeIdentityStore cleanup hooks, BridgeIpcDispatcher snapshots, and CompanionBridgeService IPC lookups.
 */
public final class WatchAppInstallerBridgeAndroidTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String WATCH_UDID = "00008310-001A2B3C4D5E6F78";
    private static final String PROFILE_UUID = "11223344-5566-4777-8888-9900aabbccdd";
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void chunkedUploadDetachFinishValidatesStagesAtomicallyAndQueuesInstallCommand() throws Exception {
        Path filesDir = Files.createTempDirectory("watch-m4-android-upload-");
        try {
            Path srcIpa = filesDir.resolve("source.ipa");
            writeStandaloneIpa(srcIpa, buildMobileProvision(WATCH_UDID, "2099-01-01T00:00:00Z"), 75 * 1024);
            byte[] ipaBytes = Files.readAllBytes(srcIpa);
            assertTrue("Test IPA must span multiple 64 KiB chunks", ipaBytes.length > WatchAppTransferDispatcher.CHUNK_BYTES);
            String sha = sha256Hex(ipaBytes);

            List<String> sentCommands = new ArrayList<>();
            AtomicLong mono = new AtomicLong(1_000L);
            WatchAppTransferDispatcher.SessionContext ctx = activeSession(WATCH_UDID);
            try (WatchAppTransferDispatcher dispatcher = new WatchAppTransferDispatcher(
                    filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME),
                    ctx,
                    (cmd, reqId, epoch) -> {
                        sentCommands.add(cmd);
                        assertEquals(EPOCH, epoch);
                        return true;
                    },
                    mono::get,
                    () -> NOW_MS,
                    WatchAppInstallerBridgeAndroidTest::mockBundle)) {

                String uploadId = "11111111-2222-4333-8444-aaaaaaaaaaaa";
                Bundle beginReq = mockBundle();
                beginReq.putString("pairId", PAIR.toString());
                beginReq.putString("epoch", EPOCH.toString());
                beginReq.putLong("totalBytes", ipaBytes.length);
                beginReq.putString("sha256", sha);

                Bundle beginResp = dispatcher.handleSync("beginWatchAppUpload", beginReq, uploadId);
                assertEquals("UPLOADING", beginResp.getString("status"));
                assertEquals(uploadId, beginResp.getString("uploadId"));
                assertEquals(0L, beginResp.getLong("byteOffset"));
                assertEquals((long) ipaBytes.length, beginResp.getLong("totalBytes"));

                // Out-of-order byteOffset must be rejected without corrupting state.
                Bundle badOffset = mockBundle();
                badOffset.putString("pairId", PAIR.toString());
                badOffset.putString("epoch", EPOCH.toString());
                badOffset.putString("uploadId", uploadId);
                badOffset.putLong("byteOffset", 4096L);
                badOffset.putByteArray("chunk", new byte[] {1, 2, 3, 4});
                assertThrows(IllegalArgumentException.class,
                        () -> dispatcher.handleSync("appendWatchAppUpload", badOffset, UUID.randomUUID().toString()));

                // Upload sequential 64 KiB chunks.
                long offset = 0L;
                while (offset < ipaBytes.length) {
                    int len = (int) Math.min(WatchAppTransferDispatcher.CHUNK_BYTES, ipaBytes.length - offset);
                    byte[] chunk = Arrays.copyOfRange(ipaBytes, (int) offset, (int) offset + len);
                    Bundle appendReq = mockBundle();
                    appendReq.putString("pairId", PAIR.toString());
                    appendReq.putString("epoch", EPOCH.toString());
                    appendReq.putString("uploadId", uploadId);
                    appendReq.putLong("byteOffset", offset);
                    appendReq.putByteArray("chunk", chunk);
                    Bundle appendResp = dispatcher.handleSync(
                            "appendWatchAppUpload", appendReq, UUID.randomUUID().toString());
                    offset += len;
                    assertEquals("UPLOADING", appendResp.getString("status"));
                    assertEquals(offset, appendResp.getLong("byteOffset"));
                    assertEquals((long) ipaBytes.length, appendResp.getLong("totalBytes"));
                }

                // Detach on main thread, then finish on worker thread.
                String finishReqId = UUID.randomUUID().toString();
                Bundle finishReq = mockBundle();
                finishReq.putString("pairId", PAIR.toString());
                finishReq.putString("epoch", EPOCH.toString());
                finishReq.putString("uploadId", uploadId);
                finishReq.putString("sha256", sha);
                WatchAppTransferDispatcher.DetachedUpload detached =
                        dispatcher.detachForFinish(finishReq, finishReqId);
                Bundle finishResp = dispatcher.completeDetachedFinish(detached);

                assertEquals("QUEUED", finishResp.getString("status"));
                assertEquals(uploadId, finishResp.getString("uploadId"));
                assertEquals("com.example.standalone.watch", finishResp.getString("bundleId"));
                assertEquals("Standalone Watch", finishResp.getString("displayName"));
                assertEquals("1.0", finishResp.getString("shortVersion"));
                assertEquals("MATCHED", finishResp.getString("profileUdidStatus"));
                assertEquals(List.of(WatchAppInstallCodec.installAppCommand(uploadId, sha)), sentCommands);

                Path stagedIpa = filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(uploadId + ".ipa");
                assertTrue("Staged .ipa must exist after atomic move", Files.exists(stagedIpa));
                assertTrue("Staged .ipa must remain writable (no DOS setReadOnly)", stagedIpa.toFile().canWrite());
                assertFalse("Partial file must no longer exist",
                        Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                                .resolve(uploadId + ".partial")));
            }
        } finally {
            WatchAppTransferDispatcher.clearAll(filesDir);
            deleteRecursively(filesDir);
        }
    }

    @Test
    public void uploadRejectsBadSha256InvalidPackageConcurrentLimitAndDeletesOnCancel() throws Exception {
        Path filesDir = Files.createTempDirectory("watch-m4-android-reject-");
        try {
            byte[] invalidZipBytes = "not-a-valid-ipa-archive-payload-bytes".getBytes(StandardCharsets.UTF_8);
            String invalidSha = sha256Hex(invalidZipBytes);
            String wrongSha = "0000000000000000000000000000000000000000000000000000000000000000";

            AtomicLong mono = new AtomicLong(1_000L);
            try (WatchAppTransferDispatcher dispatcher = new WatchAppTransferDispatcher(
                    filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME),
                    activeSession(WATCH_UDID),
                    (cmd, reqId, epoch) -> true,
                    mono::get,
                    () -> NOW_MS,
                    WatchAppInstallerBridgeAndroidTest::mockBundle)) {

                // 1. Mismatched SHA-256 at finish returns REJECTED and deletes partial!
                String u1 = "11111111-2222-4333-8444-bbbbbbbbbbbb";
                Bundle b1 = mockBundle();
                b1.putString("pairId", PAIR.toString());
                b1.putString("epoch", EPOCH.toString());
                b1.putLong("totalBytes", invalidZipBytes.length);
                b1.putString("sha256", wrongSha);
                dispatcher.handleSync("beginWatchAppUpload", b1, u1);

                Bundle a1 = mockBundle();
                a1.putString("pairId", PAIR.toString());
                a1.putString("epoch", EPOCH.toString());
                a1.putString("uploadId", u1);
                a1.putLong("byteOffset", 0L);
                a1.putByteArray("chunk", invalidZipBytes);
                dispatcher.handleSync("appendWatchAppUpload", a1, UUID.randomUUID().toString());

                Bundle f1 = mockBundle();
                f1.putString("pairId", PAIR.toString());
                f1.putString("epoch", EPOCH.toString());
                f1.putString("uploadId", u1);
                f1.putString("sha256", wrongSha);
                Bundle f1Resp = dispatcher.completeDetachedFinish(
                        dispatcher.detachForFinish(f1, UUID.randomUUID().toString()));
                assertEquals("REJECTED", f1Resp.getString("status"));
                assertEquals("SHA256_MISMATCH", f1Resp.getString("errorCode"));
                assertFalse(Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(u1 + ".partial")));

                // 2. Matching SHA-256 of invalid ZIP fails WatchAppPackageValidator and deletes partial!
                String u2 = "11111111-2222-4333-8444-cccccccccccc";
                Bundle b2 = mockBundle();
                b2.putString("pairId", PAIR.toString());
                b2.putString("epoch", EPOCH.toString());
                b2.putLong("totalBytes", invalidZipBytes.length);
                b2.putString("sha256", invalidSha);
                dispatcher.handleSync("beginWatchAppUpload", b2, u2);
                Bundle a2 = mockBundle();
                a2.putString("pairId", PAIR.toString());
                a2.putString("epoch", EPOCH.toString());
                a2.putString("uploadId", u2);
                a2.putLong("byteOffset", 0L);
                a2.putByteArray("chunk", invalidZipBytes);
                dispatcher.handleSync("appendWatchAppUpload", a2, UUID.randomUUID().toString());
                Bundle f2 = mockBundle();
                f2.putString("pairId", PAIR.toString());
                f2.putString("epoch", EPOCH.toString());
                f2.putString("uploadId", u2);
                f2.putString("sha256", invalidSha);
                Bundle f2Resp = dispatcher.completeDetachedFinish(
                        dispatcher.detachForFinish(f2, UUID.randomUUID().toString()));
                assertEquals("REJECTED", f2Resp.getString("status"));
                assertEquals("INVALID_ZIP", f2Resp.getString("errorCode"));
                assertFalse(Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(u2 + ".partial")));

                // 3. Concurrent upload cap (MAX_CONCURRENT_UPLOADS == 2) + cancel deletes .partial.
                String c1 = "11111111-2222-4333-8444-ddddddddddd1";
                String c2 = "11111111-2222-4333-8444-ddddddddddd2";
                String c3 = "11111111-2222-4333-8444-ddddddddddd3";
                for (String cid : List.of(c1, c2)) {
                    Bundle req = mockBundle();
                    req.putString("pairId", PAIR.toString());
                    req.putString("epoch", EPOCH.toString());
                    req.putLong("totalBytes", 1024L);
                    req.putString("sha256", invalidSha);
                    dispatcher.handleSync("beginWatchAppUpload", req, cid);
                }
                Bundle over = mockBundle();
                over.putString("pairId", PAIR.toString());
                over.putString("epoch", EPOCH.toString());
                over.putLong("totalBytes", 1024L);
                over.putString("sha256", invalidSha);
                assertThrows(IllegalArgumentException.class,
                        () -> dispatcher.handleSync("beginWatchAppUpload", over, c3));

                Bundle cancelReq = mockBundle();
                cancelReq.putString("uploadId", c1);
                Bundle cancelResp = dispatcher.handleSync("cancelWatchAppUpload", cancelReq, UUID.randomUUID().toString());
                assertEquals("CANCELLED", cancelResp.getString("status"));
                assertFalse(Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(c1 + ".partial")));
            }
        } finally {
            WatchAppTransferDispatcher.clearAll(filesDir);
            deleteRecursively(filesDir);
        }
    }

    @Test
    public void installWatchProfileStagesValidProfileAndRemovesProfileBytesFromBundle() throws Exception {
        Path filesDir = Files.createTempDirectory("watch-m4-android-prof-");
        try {
            byte[] profile = buildMobileProvision(WATCH_UDID, "2099-01-01T00:00:00Z");
            String sha = sha256Hex(profile);
            List<String> sent = new ArrayList<>();
            try (WatchAppTransferDispatcher dispatcher = new WatchAppTransferDispatcher(
                    filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME),
                    activeSession(WATCH_UDID),
                    (cmd, reqId, epoch) -> {
                        sent.add(cmd);
                        return true;
                    },
                    () -> 1_000L,
                    () -> NOW_MS,
                    WatchAppInstallerBridgeAndroidTest::mockBundle)) {

                String reqId = "11111111-2222-4333-8444-eeeeeeeeeeee";
                Bundle data = mockBundle();
                data.putString("pairId", PAIR.toString());
                data.putString("epoch", EPOCH.toString());
                data.putString("sha256", sha);
                data.putByteArray("profileBytes", profile);

                Bundle resp = dispatcher.handleSync("installWatchProfile", data, reqId);
                assertEquals("QUEUED", resp.getString("status"));
                assertNull("profileBytes must be removed from input Bundle in finally",
                        data.getByteArray("profileBytes"));
                assertEquals(List.of(WatchAppInstallCodec.installProfileCommand(reqId, sha)), sent);
                assertTrue(Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(reqId + ".mobileprovision")));

                // Malformed profile rejected without staging a file.
                String badReqId = "11111111-2222-4333-8444-eeeeeeeeeee2";
                byte[] garbage = "not-a-profile".getBytes(StandardCharsets.UTF_8);
                Bundle badData = mockBundle();
                badData.putString("pairId", PAIR.toString());
                badData.putString("epoch", EPOCH.toString());
                badData.putString("sha256", sha256Hex(garbage));
                badData.putByteArray("profileBytes", garbage);
                Bundle badResp = dispatcher.handleSync("installWatchProfile", badData, badReqId);
                assertEquals("REJECTED", badResp.getString("status"));
                assertEquals("INVALID_PROFILE", badResp.getString("errorCode"));
                assertNull(badData.getByteArray("profileBytes"));
                assertFalse(Files.exists(filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(badReqId + ".mobileprovision")));

                // Oversized profileBytes rejection MUST still zero raw bytes and remove profileBytes from Bundle!
                String overReqId = "11111111-2222-4333-8444-eeeeeeeeeee3";
                byte[] oversized = new byte[WatchAppTransferDispatcher.MAX_PROFILE_BYTES + 1];
                Arrays.fill(oversized, (byte) 0x5A);
                Bundle overData = mockBundle();
                overData.putString("pairId", PAIR.toString());
                overData.putString("epoch", EPOCH.toString());
                overData.putString("sha256", sha256Hex(oversized));
                overData.putByteArray("profileBytes", oversized);
                assertThrows(IllegalArgumentException.class,
                        () -> dispatcher.handleSync("installWatchProfile", overData, overReqId));
                assertNull("profileBytes must be removed from Bundle even on oversized rejection",
                        overData.getByteArray("profileBytes"));
                for (byte b : oversized) {
                    assertEquals("Oversized profileBytes array must be zeroed in finally", 0, b);
                }
            }
        } finally {
            WatchAppTransferDispatcher.clearAll(filesDir);
            deleteRecursively(filesDir);
        }
    }

    @Test
    public void clearAllAndClearWatchSettingsForNewGenerationWipeStagingSafelyEvenIfReadOnly() throws Exception {
        WatchAppTransferDispatcher.clearAll(null);

        Path filesDir = Files.createTempDirectory("watch-m4-clear-");
        try {
            Path staging = filesDir.resolve(WatchAppTransferDispatcher.STAGING_DIR_NAME);
            Files.createDirectories(staging);
            Path readOnlyIpa = staging.resolve("11111111-2222-4333-8444-ffffffffffff.ipa");
            Files.write(readOnlyIpa, new byte[] {1, 2, 3, 4});
            readOnlyIpa.toFile().setReadOnly();

            SharedPreferences mockPrefs = mock(SharedPreferences.class);
            SharedPreferences.Editor mockEditor = mock(SharedPreferences.Editor.class, RETURNS_SELF);
            when(mockPrefs.edit()).thenReturn(mockEditor);
            when(mockEditor.commit()).thenReturn(true);

            Context nullDirContext = mock(Context.class);
            when(nullDirContext.getApplicationContext()).thenReturn(nullDirContext);
            when(nullDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(nullDirContext.getFilesDir()).thenReturn(null);
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(nullDirContext);
            assertTrue(Files.exists(readOnlyIpa));

            Context realDirContext = mock(Context.class);
            when(realDirContext.getApplicationContext()).thenReturn(realDirContext);
            when(realDirContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mockPrefs);
            when(realDirContext.getFilesDir()).thenReturn(filesDir.toFile());
            BridgeIdentityStore.clearWatchSettingsForNewGeneration(realDirContext);
            assertFalse("Staged .ipa must be cleared even when read-only", Files.exists(readOnlyIpa));
            assertFalse("Staging directory must be deleted once empty", Files.exists(staging));
        } finally {
            WatchAppTransferDispatcher.clearAll(filesDir);
            deleteRecursively(filesDir);
        }
    }

    @Test
    public void ipcLookupsAndDispatcherTrackInstallAndProfilesAndClearOnDisconnect() {
        WatchAppInstallCodec.InstallSnapshot installSnap = new WatchAppInstallCodec.InstallSnapshot(
                WatchAppInstallCodec.VERSION,
                PAIR,
                EPOCH,
                3L,
                NOW_MS,
                "11111111-2222-4333-8444-aaaaaaaaaaaa",
                "com.example.standalone.watch",
                "Standalone Watch",
                "1.0",
                WatchAppInstallCodec.State.STAGE2_TRANSFERRING,
                0.45,
                16_384L,
                32_768L,
                WatchAppPackageValidator.ProfileUdidStatus.MATCHED,
                null,
                null,
                null,
                null);
        CompanionBridgeService.WatchAppInstallLookup liveInstall =
                CompanionBridgeService.resolveWatchAppInstallForIpc(installSnap);
        assertTrue(liveInstall.live());
        assertNotNull(liveInstall.utf8());
        assertTrue(liveInstall.utf8().length <= WatchAppInstallCodec.MAX_INSTALL_JSON_BYTES);
        assertEquals(installSnap, WatchAppInstallCodec.decodeInstallUtf8(liveInstall.utf8()));
        assertFalse(CompanionBridgeService.resolveWatchAppInstallForIpc(null).live());
        assertNull(CompanionBridgeService.resolveWatchAppInstallForIpc(null).utf8());

        WatchAppInstallCodec.ProfilesSnapshot profilesSnap = new WatchAppInstallCodec.ProfilesSnapshot(
                WatchAppInstallCodec.VERSION,
                PAIR,
                EPOCH,
                2L,
                NOW_MS,
                true,
                List.of(new WatchAppInstallCodec.ProvisioningProfileSummary(
                        PROFILE_UUID,
                        "Test Watch Profile",
                        "Example Dev Team",
                        "ABCDE12345",
                        "ABCDE12345.com.example.standalone.watch",
                        NOW_MS + 86_400_000L,
                        false,
                        false)),
                null);
        CompanionBridgeService.WatchProfilesLookup liveProfiles =
                CompanionBridgeService.resolveWatchProfilesForIpc(profilesSnap);
        assertTrue(liveProfiles.live());
        assertNotNull(liveProfiles.utf8());
        assertTrue(liveProfiles.utf8().length <= WatchAppInstallCodec.MAX_PROFILES_JSON_BYTES);
        assertEquals(profilesSnap, WatchAppInstallCodec.decodeProfilesUtf8(liveProfiles.utf8()));
        assertFalse(CompanionBridgeService.resolveWatchProfilesForIpc(null).live());

        // Dispatcher listener & disconnect clearing.
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] installEvents = {0};
        int[] profileEvents = {0};
        BridgeIpcDispatcher.OnWatchAppInstallListener il = () -> installEvents[0]++;
        BridgeIpcDispatcher.OnWatchProfilesListener pl = () -> profileEvents[0]++;
        dispatcher.updateConnectionState(false, "test");
        dispatcher.addWatchAppInstallListener(il);
        dispatcher.addWatchProfilesListener(pl);
        try {
            dispatcher.observeWatchAppInstall(installSnap);
            dispatcher.observeWatchProfiles(profilesSnap);
            assertNull(dispatcher.watchAppInstall(PAIR, EPOCH));
            assertNull(dispatcher.watchProfiles(PAIR, EPOCH));

            dispatcher.updateConnectionState(true, "test");
            dispatcher.observeWatchAppInstall(installSnap);
            dispatcher.observeWatchProfiles(profilesSnap);
            assertEquals(3L, dispatcher.watchAppInstall(PAIR, EPOCH).revision());
            assertEquals(2L, dispatcher.watchProfiles(PAIR, EPOCH).revision());
            assertEquals(1, installEvents[0]);
            assertEquals(1, profileEvents[0]);

            dispatcher.updateConnectionState(false, "test");
            assertNull(dispatcher.watchAppInstall(PAIR, EPOCH));
            assertNull(dispatcher.watchProfiles(PAIR, EPOCH));
        } finally {
            dispatcher.removeWatchAppInstallListener(il);
            dispatcher.removeWatchProfilesListener(pl);
            dispatcher.updateConnectionState(false, "test");
        }
    }

    // --- Helpers ---

    private static WatchAppTransferDispatcher.SessionContext activeSession(String udid) {
        return new WatchAppTransferDispatcher.SessionContext() {
            @Override public boolean isConnected() { return true; }
            @Override public String currentPairing() { return PAIR.toString(); }
            @Override public UUID readyEpoch() { return EPOCH; }
            @Override public String observedWatchUdid() { return udid; }
        };
    }

    @SuppressWarnings("deprecation")
    private static Bundle mockBundle() {
        Map<String, Object> store = new LinkedHashMap<>();
        Bundle b = mock(Bundle.class);
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(b).putString(anyString(), any());
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(b).putInt(anyString(), anyInt());
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(b).putLong(anyString(), anyLong());
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(b).putBoolean(anyString(), anyBoolean());
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(b).putByteArray(anyString(), any());
        doAnswer(inv -> { store.remove(inv.getArgument(0)); return null; })
                .when(b).remove(anyString());
        when(b.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(b.getString(anyString())).thenAnswer(inv -> {
            Object v = store.get(inv.getArgument(0));
            return v instanceof String s ? s : null;
        });
        when(b.getLong(anyString())).thenAnswer(inv -> {
            Object v = store.get(inv.getArgument(0));
            return v instanceof Number n ? n.longValue() : 0L;
        });
        when(b.getInt(anyString())).thenAnswer(inv -> {
            Object v = store.get(inv.getArgument(0));
            return v instanceof Number n ? n.intValue() : 0;
        });
        when(b.getByteArray(anyString())).thenAnswer(inv -> {
            Object v = store.get(inv.getArgument(0));
            return v instanceof byte[] arr ? arr : null;
        });
        return b;
    }

    private static void writeStandaloneIpa(Path path, byte[] profileBytes, int extraAssetBytes) throws IOException {
        String infoXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>CFBundleIdentifier</key><string>com.example.standalone.watch</string>\n"
                + "<key>CFBundleDisplayName</key><string>Standalone Watch</string>\n"
                + "<key>CFBundleShortVersionString</key><string>1.0</string>\n"
                + "<key>CFBundleExecutable</key><string>StandaloneWatch</string>\n"
                + "<key>WKApplication</key><true/>\n"
                + "</dict></plist>";
        byte[] machO = new byte[64];
        machO[0] = (byte) 0xCF; machO[1] = (byte) 0xFA; machO[2] = (byte) 0xED; machO[3] = (byte) 0xFE;
        machO[4] = 0x0C; machO[5] = 0x00; machO[6] = 0x00; machO[7] = 0x01;
        byte[] incompressibleAsset = new byte[extraAssetBytes];
        for (int i = 0; i < extraAssetBytes; i++) {
            incompressibleAsset[i] = (byte) ((i * 31 + (i >>> 8) * 17) ^ 0xA5);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            putEntry(zos, "Payload/StandaloneWatch.app/Info.plist", infoXml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/StandaloneWatch.app/StandaloneWatch", machO);
            putEntry(zos, "Payload/StandaloneWatch.app/_CodeSignature/CodeResources", "<plist/>".getBytes(StandardCharsets.UTF_8));
            if (extraAssetBytes > 0) {
                ZipEntry asset = new ZipEntry("Payload/StandaloneWatch.app/asset.bin");
                asset.setMethod(ZipEntry.STORED);
                asset.setSize(incompressibleAsset.length);
                asset.setCompressedSize(incompressibleAsset.length);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(incompressibleAsset);
                asset.setCrc(crc.getValue());
                zos.putNextEntry(asset);
                zos.write(incompressibleAsset);
                zos.closeEntry();
            }
            if (profileBytes != null) {
                putEntry(zos, "Payload/StandaloneWatch.app/embedded.mobileprovision", profileBytes);
            }
        }
    }

    private static byte[] buildMobileProvision(String udid, String expIso) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>UUID</key><string>" + PROFILE_UUID + "</string>\n"
                + "<key>Name</key><string>Test Watch Profile</string>\n"
                + "<key>TeamName</key><string>Example Dev Team</string>\n"
                + "<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n"
                + "<key>Entitlements</key><dict><key>application-identifier</key><string>ABCDE12345.com.example.standalone.watch</string></dict>\n"
                + "<key>ExpirationDate</key><date>" + expIso + "</date>\n"
                + "<key>ProvisionedDevices</key><array><string>" + udid + "</string></array>\n"
                + "</dict></plist>";
        byte[] prefix = new byte[] {0x30, (byte) 0x82, 0x01, 0x00};
        byte[] body = xml.getBytes(StandardCharsets.UTF_8);
        byte[] suffix = new byte[] {0x00, 0x00, 0x31, 0x00};
        byte[] out = new byte[prefix.length + body.length + suffix.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(body, 0, out, prefix.length, body.length);
        System.arraycopy(suffix, 0, out, prefix.length + body.length, suffix.length);
        return out;
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            List<Path> paths = new ArrayList<>();
            walk.forEach(paths::add);
            for (int i = paths.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(paths.get(i));
            }
        }
    }
}
