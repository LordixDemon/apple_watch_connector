package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.Bundle;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Android `:app` JVM unit tests for Phase A5:
 * {@link WatchWalletPassTransferDispatcher} (64 KiB chunking, chunk wiping, SHA-256 mismatch,
 * oversize/symlink rejection, {@code detachForFinish} + exact {@code requestId} handoff,
 * {@code clearAll}) and {@link WatchWalletCompanionIpcHandler} ({@code SESSION_MISMATCH}, exact
 * {@code requestId} correlation, offline readiness merge &amp; 5 s rate limit, canonical
 * {@code uniqueId} validation, flat camelCase §1.4C {@code appendState}).
 */
public final class WatchWalletBridgeAndroidTest {
    private static final UUID PAIR_1 = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PAIR_2 = UUID.fromString("22222222-3333-4444-8555-666666666666");
    private static final UUID EPOCH_1 = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID EPOCH_2 = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void transferDispatcherChunksWipesValidatesPreservesRequestIdAndCleansUp() throws Exception {
        Path filesDir = Files.createTempDirectory("watch-a5-wallet-upload-");
        try {
            byte[] pkpassBytes = buildValidPkpass(75 * 1024); // spans 2x 64 KiB chunks
            assertTrue(pkpassBytes.length > WatchWalletPassTransferDispatcher.CHUNK_BYTES);
            String sha = DurableFileIo.computeBytesSha256Hex(pkpassBytes);

            List<String> sentCommands = new ArrayList<>();
            List<UUID> sentRequestIds = new ArrayList<>();
            AtomicLong mono = new AtomicLong(1_000L);
            WatchWalletPassTransferDispatcher.SessionContext ctx = session(true, PAIR_1.toString(), EPOCH_1);

            try (WatchWalletPassTransferDispatcher dispatcher = new WatchWalletPassTransferDispatcher(
                    filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME),
                    ctx,
                    (cmd, reqId, epoch) -> {
                        sentCommands.add(cmd);
                        sentRequestIds.add(reqId);
                        assertEquals(EPOCH_1, epoch);
                        return true;
                    },
                    mono::get,
                    () -> NOW_MS,
                    WatchWalletBridgeAndroidTest::mockBundle)) {

                String uploadId = "11111111-2222-4333-8444-aaaaaaaaaaaa";
                Bundle beginReq = mockBundle();
                beginReq.putString("pairId", PAIR_1.toString());
                beginReq.putString("epoch", EPOCH_1.toString());
                beginReq.putLong("totalBytes", pkpassBytes.length);
                beginReq.putString("sha256", sha);

                Bundle beginResp = dispatcher.handleSync("beginWatchWalletPassUpload", beginReq, uploadId);
                assertEquals("UPLOADING", beginResp.getString("status"));
                assertTrue(beginResp.getBoolean("accepted"));
                assertEquals(uploadId, beginResp.getString("uploadId"));
                assertEquals(0L, beginResp.getLong("byteOffset"));
                assertEquals((long) pkpassBytes.length, beginResp.getLong("totalBytes"));

                // Out-of-order offset returns REJECTED / OFFSET_MISMATCH and wipes chunk!
                byte[] badChunk = new byte[] {1, 2, 3, 4};
                Bundle badOffset = mockBundle();
                badOffset.putString("pairId", PAIR_1.toString());
                badOffset.putString("epoch", EPOCH_1.toString());
                badOffset.putString("uploadId", uploadId);
                badOffset.putLong("byteOffset", 4096L);
                badOffset.putByteArray("chunk", badChunk);
                Bundle badOffsetResp = dispatcher.handleSync(
                        "appendWatchWalletPassUpload", badOffset, UUID.randomUUID().toString());
                assertEquals("REJECTED", badOffsetResp.getString("status"));
                assertEquals("OFFSET_MISMATCH", badOffsetResp.getString("errorCode"));
                assertArrayEquals("chunk must be wiped in finally", new byte[4], badChunk);

                // Upload sequential 64 KiB chunks and verify each chunk buffer is wiped!
                long offset = 0L;
                while (offset < pkpassBytes.length) {
                    int len = (int) Math.min(WatchWalletPassTransferDispatcher.CHUNK_BYTES, pkpassBytes.length - offset);
                    byte[] chunk = Arrays.copyOfRange(pkpassBytes, (int) offset, (int) offset + len);
                    Bundle appendReq = mockBundle();
                    appendReq.putString("pairId", PAIR_1.toString());
                    appendReq.putString("epoch", EPOCH_1.toString());
                    appendReq.putString("uploadId", uploadId);
                    appendReq.putLong("byteOffset", offset);
                    appendReq.putByteArray("chunk", chunk);
                    Bundle appendResp = dispatcher.handleSync(
                            "appendWatchWalletPassUpload", appendReq, UUID.randomUUID().toString());
                    offset += len;
                    assertEquals("UPLOADING", appendResp.getString("status"));
                    assertTrue(appendResp.getBoolean("accepted"));
                    assertEquals(offset, appendResp.getLong("byteOffset"));
                    assertArrayEquals("chunk must be wiped in finally", new byte[len], chunk);
                }

                // Finish must reuse EXACT incoming Binder finishRequestId!
                String finishRequestId = "99999999-8888-4777-8666-555555555555";
                Bundle finishReq = mockBundle();
                finishReq.putString("pairId", PAIR_1.toString());
                finishReq.putString("epoch", EPOCH_1.toString());
                finishReq.putString("uploadId", uploadId);
                finishReq.putString("sha256", sha);

                WatchWalletPassTransferDispatcher.DetachResult detach =
                        dispatcher.detachForFinish(finishReq, finishRequestId);
                assertNull(detach.errorResponse());
                assertNotNull(detach.detached());
                Bundle finishResp = dispatcher.completeDetachedFinish(detach.detached());

                assertEquals("QUEUED", finishResp.getString("status"));
                assertTrue(finishResp.getBoolean("accepted"));
                assertEquals(finishRequestId, finishResp.getString("requestId"));
                assertEquals(uploadId, finishResp.getString("uploadId"));
                assertEquals(List.of(WatchWalletSyncCodec.addCommand(uploadId, sha)), sentCommands);
                assertEquals("Must reuse exact Binder requestId UUID",
                        List.of(UUID.fromString(finishRequestId)), sentRequestIds);

                Path stagedFile = filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(uploadId + ".pkpass");
                assertTrue(Files.exists(stagedFile));
                assertFalse(Files.exists(filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(uploadId + ".partial")));
            }
            WatchWalletPassTransferDispatcher.clearAll(filesDir);
            assertFalse(Files.exists(filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME)));
        } finally {
            DurableFileIo.deleteTreeWindowsSafe(filesDir);
        }
    }

    @Test
    public void transferDispatcherRejectsOversizeBadShaInvalidPkpassAndSymlink() throws Exception {
        Path filesDir = Files.createTempDirectory("watch-a5-wallet-reject-");
        try {
            byte[] badZip = "not-a-valid-pkpass".getBytes(StandardCharsets.UTF_8);
            String badZipSha = DurableFileIo.computeBytesSha256Hex(badZip);
            String wrongSha = "0".repeat(64);
            AtomicLong mono = new AtomicLong(1_000L);

            try (WatchWalletPassTransferDispatcher dispatcher = new WatchWalletPassTransferDispatcher(
                    filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME),
                    session(true, PAIR_1.toString(), EPOCH_1),
                    (cmd, reqId, epoch) -> true,
                    mono::get,
                    () -> NOW_MS,
                    WatchWalletBridgeAndroidTest::mockBundle)) {

                // Oversized begin rejected with OVERSIZED.
                Bundle oversize = mockBundle();
                oversize.putString("pairId", PAIR_1.toString());
                oversize.putString("epoch", EPOCH_1.toString());
                oversize.putLong("totalBytes", WatchWalletPassPackage.MAX_PKPASS_BYTES + 1L);
                oversize.putString("sha256", badZipSha);
                Bundle overResp = dispatcher.handleSync(
                        "beginWatchWalletPassUpload", oversize, UUID.randomUUID().toString());
                assertEquals("REJECTED", overResp.getString("status"));
                assertEquals("OVERSIZED", overResp.getString("errorCode"));

                // SHA-256 mismatch at finish deletes partial and returns SHA256_MISMATCH.
                String u1 = "11111111-2222-4333-8444-bbbbbbbbbbb1";
                Bundle b1 = mockBundle();
                b1.putString("pairId", PAIR_1.toString());
                b1.putString("epoch", EPOCH_1.toString());
                b1.putLong("totalBytes", badZip.length);
                b1.putString("sha256", wrongSha);
                assertEquals("UPLOADING", dispatcher.handleSync("beginWatchWalletPassUpload", b1, u1).getString("status"));
                Bundle a1 = mockBundle();
                a1.putString("pairId", PAIR_1.toString());
                a1.putString("epoch", EPOCH_1.toString());
                a1.putString("uploadId", u1);
                a1.putLong("byteOffset", 0L);
                a1.putByteArray("chunk", badZip.clone());
                assertEquals("UPLOADING", dispatcher.handleSync("appendWatchWalletPassUpload", a1, UUID.randomUUID().toString()).getString("status"));
                Bundle f1 = mockBundle();
                f1.putString("pairId", PAIR_1.toString());
                f1.putString("epoch", EPOCH_1.toString());
                f1.putString("uploadId", u1);
                f1.putString("sha256", wrongSha);
                Bundle f1Resp = dispatcher.completeDetachedFinish(
                        dispatcher.detachForFinish(f1, UUID.randomUUID().toString()).detached());
                assertEquals("REJECTED", f1Resp.getString("status"));
                assertEquals("SHA256_MISMATCH", f1Resp.getString("errorCode"));

                // Matching SHA-256 of invalid ZIP returns INVALID_PKPASS.
                String u2 = "11111111-2222-4333-8444-bbbbbbbbbbb2";
                Bundle b2 = mockBundle();
                b2.putString("pairId", PAIR_1.toString());
                b2.putString("epoch", EPOCH_1.toString());
                b2.putLong("totalBytes", badZip.length);
                b2.putString("sha256", badZipSha);
                dispatcher.handleSync("beginWatchWalletPassUpload", b2, u2);
                Bundle a2 = mockBundle();
                a2.putString("pairId", PAIR_1.toString());
                a2.putString("epoch", EPOCH_1.toString());
                a2.putString("uploadId", u2);
                a2.putLong("byteOffset", 0L);
                a2.putByteArray("chunk", badZip.clone());
                dispatcher.handleSync("appendWatchWalletPassUpload", a2, UUID.randomUUID().toString());
                Bundle f2 = mockBundle();
                f2.putString("pairId", PAIR_1.toString());
                f2.putString("epoch", EPOCH_1.toString());
                f2.putString("uploadId", u2);
                f2.putString("sha256", badZipSha);
                Bundle f2Resp = dispatcher.completeDetachedFinish(
                        dispatcher.detachForFinish(f2, UUID.randomUUID().toString()).detached());
                assertEquals("REJECTED", f2Resp.getString("status"));
                assertEquals("INVALID_PKPASS", f2Resp.getString("errorCode"));

                // Cancel deletes partial and returns CANCELLED.
                String u3 = "11111111-2222-4333-8444-bbbbbbbbbbb3";
                Bundle b3 = mockBundle();
                b3.putString("pairId", PAIR_1.toString());
                b3.putString("epoch", EPOCH_1.toString());
                b3.putLong("totalBytes", 512L);
                b3.putString("sha256", badZipSha);
                dispatcher.handleSync("beginWatchWalletPassUpload", b3, u3);
                Bundle cancelReq = mockBundle();
                cancelReq.putString("uploadId", u3);
                Bundle cancelResp = dispatcher.handleSync(
                        "cancelWatchWalletPassUpload", cancelReq, UUID.randomUUID().toString());
                assertEquals("CANCELLED", cancelResp.getString("status"));
                assertTrue(cancelResp.getBoolean("accepted"));
                assertFalse(Files.exists(filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME)
                        .resolve(u3 + ".partial")));
            }

            // Symlink staging root rejected with SYMLINK_REJECTED.
            Path realOutside = filesDir.resolve("outside");
            Files.createDirectory(realOutside);
            Path symlinkStaging = filesDir.resolve("symlink-staging");
            Files.createSymbolicLink(symlinkStaging, realOutside);
            try (WatchWalletPassTransferDispatcher symDispatcher = new WatchWalletPassTransferDispatcher(
                    symlinkStaging,
                    session(true, PAIR_1.toString(), EPOCH_1),
                    (cmd, reqId, epoch) -> true,
                    mono::get,
                    () -> NOW_MS,
                    WatchWalletBridgeAndroidTest::mockBundle)) {
                Bundle symBegin = mockBundle();
                symBegin.putString("pairId", PAIR_1.toString());
                symBegin.putString("epoch", EPOCH_1.toString());
                symBegin.putLong("totalBytes", 100L);
                symBegin.putString("sha256", badZipSha);
                Bundle symResp = symDispatcher.handleSync(
                        "beginWatchWalletPassUpload", symBegin, UUID.randomUUID().toString());
                assertEquals("REJECTED", symResp.getString("status"));
                assertEquals("SYMLINK_REJECTED", symResp.getString("errorCode"));
            }
        } finally {
            DurableFileIo.deleteTreeWindowsSafe(filesDir);
        }
    }

    @Test
    public void ipcHandlerEnforcesSessionMismatchRequestIdCorrelationOfflineReadinessAndRateLimit()
            throws Exception {
        Path filesDir = Files.createTempDirectory("watch-a5-ipc-handler-");
        BridgeIpcDispatcher bridgeDispatcher = BridgeIpcDispatcher.getInstance();
        AtomicBoolean connected = new AtomicBoolean(false);
        AtomicReference<String> activePair = new AtomicReference<>(null);
        AtomicReference<UUID> activeEpoch = new AtomicReference<>(null);
        AtomicLong mono = new AtomicLong(10_000L);
        List<String> sentCmds = new ArrayList<>();
        List<UUID> sentReqIds = new ArrayList<>();
        List<Bundle> replies = new ArrayList<>();
        ExecutorService bg = Executors.newSingleThreadExecutor();

        WatchWalletPassTransferDispatcher.SessionContext dynSession =
                new WatchWalletPassTransferDispatcher.SessionContext() {
                    @Override public boolean isConnected() { return connected.get(); }
                    @Override public String currentPairing() { return activePair.get(); }
                    @Override public UUID readyEpoch() { return activeEpoch.get(); }
                };

        try (WatchWalletPassTransferDispatcher transfers = new WatchWalletPassTransferDispatcher(
                     filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME),
                     dynSession,
                     (cmd, reqId, epoch) -> {
                         sentCmds.add(cmd);
                         sentReqIds.add(reqId);
                         return true;
                     },
                     mono::get,
                     () -> NOW_MS,
                     WatchWalletBridgeAndroidTest::mockBundle);
             WatchWalletCompanionIpcHandler handler = new WatchWalletCompanionIpcHandler(
                     transfers,
                     bridgeDispatcher,
                     dynSession,
                     (cmd, reqId, epoch) -> {
                         sentCmds.add(cmd);
                         sentReqIds.add(reqId);
                         return true;
                     },
                     () -> new WatchReadinessProbe.ProbeResult(
                             NOW_MS, true, true, true, true, false, null),
                     bg,
                     Runnable::run,
                     mono::get,
                     () -> false,
                     WatchWalletBridgeAndroidTest::mockBundle,
                     (replyTo, payload) -> replies.add(payload))) {

            bridgeDispatcher.updateConnectionState(false, "Apple Watch");
            bridgeDispatcher.clearWatchWallet();
            bridgeDispatcher.clearWatchReadinessAll();

            // 1. Offline: getWatchWalletState returns UNAVAILABLE / WATCH_NOT_CONNECTED.
            assertTrue(handler.tryHandleDirectCommand(
                    "getWatchWalletState", mockBundle(), UUID.randomUUID().toString(), null));
            Bundle walletOffline = replies.remove(0);
            assertEquals("UNAVAILABLE", walletOffline.getString("status"));
            assertEquals("WATCH_NOT_CONNECTED", walletOffline.getString("errorCode"));

            // 2. Offline: getWatchReadinessState & refreshWatchReadiness MUST WORK!
            String probeReqId = "aaaaaaaa-1111-4222-8333-444444444444";
            assertTrue(handler.tryHandleDirectCommand(
                    "refreshWatchReadiness", mockBundle(), probeReqId, null));
            Bundle refreshOff = replies.remove(0);
            assertEquals("QUEUED", refreshOff.getString("status"));
            assertTrue(refreshOff.getBoolean("accepted"));
            assertEquals(probeReqId, refreshOff.getString("requestId"));
            assertNotNull(refreshOff.getByteArray("watchReadinessUtf8"));

            // Wait for background probe to complete.
            bg.submit(() -> {}).get(5, TimeUnit.SECONDS);

            // Within 5 s cooldown -> REJECTED / RATE_LIMITED!
            mono.set(12_000L);
            assertTrue(handler.tryHandleDirectCommand(
                    "refreshWatchReadiness", mockBundle(), UUID.randomUUID().toString(), null));
            Bundle rateLimited = replies.remove(0);
            assertEquals("REJECTED", rateLimited.getString("status"));
            assertEquals("RATE_LIMITED", rateLimited.getString("errorCode"));

            // Offline getWatchReadinessState returns merged probe results!
            assertTrue(handler.tryHandleDirectCommand(
                    "getWatchReadinessState", mockBundle(), UUID.randomUUID().toString(), null));
            Bundle readyOff = replies.remove(0);
            assertEquals("OK", readyOff.getString("status"));
            assertFalse(readyOff.getBoolean("watchReadinessLive"));
            WatchWalletSyncCodec.ReadinessSnapshot offSnap =
                    WatchWalletSyncCodec.decodeReadinessUtf8(readyOff.getByteArray("watchReadinessUtf8"));
            assertNull(offSnap.pair());
            assertEquals(NOW_MS, offSnap.lastProbeAtMs());
            assertEquals(Boolean.TRUE, offSnap.applePayEndpointReachable());

            // Offline appendState MUST publish watchReadiness* metadata and omit watchWallet*!
            Bundle offlineState = mockBundle();
            handler.appendState(offlineState, bridgeDispatcher, false, null, null);
            assertFalse(offlineState.containsKey("watchWalletSeq"));
            assertTrue(offlineState.containsKey("watchReadinessSeq"));
            assertEquals(NOW_MS, offlineState.getLong("watchReadinessLastProbeAt"));

            // 3. Connected: SESSION_MISMATCH, exact requestId correlation, canonical uniqueId validation!
            connected.set(true);
            activePair.set(PAIR_1.toString());
            activeEpoch.set(EPOCH_1);
            bridgeDispatcher.updateConnectionState(true, "Apple Watch");
            bridgeDispatcher.observeWatchWallet(new WatchWalletSyncCodec.WalletSnapshot(
                    1, PAIR_1, EPOCH_1, 2L, NOW_MS,
                    WatchWalletSyncCodec.SyncPhase.SYNCED, true, 1, 0, null, null, 0, List.of()));
            bridgeDispatcher.observeWatchReadinessLive(new WatchWalletSyncCodec.ReadinessSnapshot(
                    1, PAIR_1, EPOCH_1, 1L, NOW_MS,
                    true, Boolean.TRUE, Boolean.FALSE, null,
                    WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
                    true, false, true, 0, 1L, 0L, false, 0,
                    0L, null, null, null, null, false, null));

            // Stale epoch on refreshWatchWallet -> REJECTED / SESSION_MISMATCH
            Bundle staleArgs = mockBundle();
            staleArgs.putString("pairId", PAIR_1.toString());
            staleArgs.putString("epoch", EPOCH_2.toString());
            assertTrue(handler.tryHandleDirectCommand(
                    "refreshWatchWallet", staleArgs, UUID.randomUUID().toString(), null));
            Bundle staleResp = replies.remove(0);
            assertEquals("REJECTED", staleResp.getString("status"));
            assertEquals("SESSION_MISMATCH", staleResp.getString("errorCode"));

            // Valid refreshWatchWallet reuses exact incoming requestId!
            String syncReqId = "bbbbbbbb-1111-4222-8333-444444444444";
            Bundle validArgs = mockBundle();
            validArgs.putString("pairId", PAIR_1.toString());
            validArgs.putString("epoch", EPOCH_1.toString());
            assertTrue(handler.tryHandleDirectCommand("refreshWatchWallet", validArgs, syncReqId, null));
            Bundle syncResp = replies.remove(0);
            assertEquals("QUEUED", syncResp.getString("status"));
            assertEquals(syncReqId, syncResp.getString("requestId"));
            assertEquals(WatchWalletSyncCodec.COMMAND_SYNC, sentCmds.get(sentCmds.size() - 1));
            assertEquals(UUID.fromString(syncReqId), sentReqIds.get(sentReqIds.size() - 1));

            // removeWatchWalletPass rejects non-canonical uniqueId with INVALID_ARGUMENT
            Bundle badUid = mockBundle();
            badUid.putString("pairId", PAIR_1.toString());
            badUid.putString("epoch", EPOCH_1.toString());
            badUid.putString("uniqueId", "not/a/valid/id");
            assertTrue(handler.tryHandleDirectCommand(
                    "removeWatchWalletPass", badUid, UUID.randomUUID().toString(), null));
            Bundle badUidResp = replies.remove(0);
            assertEquals("REJECTED", badUidResp.getString("status"));
            assertEquals("INVALID_ARGUMENT", badUidResp.getString("errorCode"));

            // removeWatchWalletPass accepts canonical uniqueId with exact requestId
            String remReqId = "cccccccc-1111-4222-8333-444444444444";
            String canonicalUid = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=";
            Bundle goodUid = mockBundle();
            goodUid.putString("pairId", PAIR_1.toString());
            goodUid.putString("epoch", EPOCH_1.toString());
            goodUid.putString("uniqueId", canonicalUid);
            assertTrue(handler.tryHandleDirectCommand("removeWatchWalletPass", goodUid, remReqId, null));
            Bundle remResp = replies.remove(0);
            assertEquals("QUEUED", remResp.getString("status"));
            assertEquals(remReqId, remResp.getString("requestId"));
            assertEquals(WatchWalletSyncCodec.removeCommand(canonicalUid), sentCmds.get(sentCmds.size() - 1));
            assertEquals(UUID.fromString(remReqId), sentReqIds.get(sentReqIds.size() - 1));

            // Connected appendState emits both watchWallet* and watchReadiness* flat camelCase keys!
            Bundle onlineState = mockBundle();
            handler.appendState(onlineState, bridgeDispatcher, true, PAIR_1.toString(), EPOCH_1);
            assertEquals(2L, onlineState.getLong("watchWalletSeq"));
            assertEquals(PAIR_1.toString(), onlineState.getString("watchWalletPair"));
            assertEquals(EPOCH_1.toString(), onlineState.getString("watchWalletEpoch"));
            assertEquals("SYNCED", onlineState.getString("watchWalletSyncPhase"));
            assertTrue(onlineState.getBoolean("watchWalletReconciled"));
            assertTrue(onlineState.getBoolean("watchReadinessPasscodeKnown"));
            assertTrue(onlineState.getBoolean("watchReadinessHasPasscodeSet"));
            assertTrue(onlineState.getBoolean("watchReadinessProxyAck"));
            assertEquals(NOW_MS, onlineState.getLong("watchReadinessLastProbeAt"));
        } finally {
            bg.shutdownNow();
            bridgeDispatcher.updateConnectionState(false, "Apple Watch");
            bridgeDispatcher.clearWatchWallet();
            bridgeDispatcher.clearWatchReadinessAll();
            DurableFileIo.deleteTreeWindowsSafe(filesDir);
        }
    }

    @Test
    public void duplicateUploadIdRejectedWithoutCorruptingActiveUploadAndProbeRuntimeExceptionContained()
            throws Exception {
        Path filesDir = Files.createTempDirectory("watch-a5-dup-and-probe-");
        BridgeIpcDispatcher bridgeDispatcher = BridgeIpcDispatcher.getInstance();
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        ExecutorService probeExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-probe-worker");
            t.setUncaughtExceptionHandler((thread, ex) -> uncaught.set(ex));
            return t;
        });
        List<Bundle> replies = new ArrayList<>();
        AtomicLong mono = new AtomicLong(50_000L);
        WatchWalletPassTransferDispatcher.SessionContext ctx = session(true, PAIR_1.toString(), EPOCH_1);

        try (WatchWalletPassTransferDispatcher transfers = new WatchWalletPassTransferDispatcher(
                     filesDir.resolve(WatchWalletPassTransferDispatcher.STAGING_DIR_NAME),
                     ctx,
                     (cmd, reqId, epoch) -> true,
                     mono::get,
                     () -> NOW_MS,
                     WatchWalletBridgeAndroidTest::mockBundle);
             WatchWalletCompanionIpcHandler handler = new WatchWalletCompanionIpcHandler(
                     transfers,
                     bridgeDispatcher,
                     ctx,
                     (cmd, reqId, epoch) -> true,
                     () -> {
                         throw new RuntimeException("simulated probe failure");
                     },
                     probeExec,
                     Runnable::run,
                     mono::get,
                     () -> false,
                     WatchWalletBridgeAndroidTest::mockBundle,
                     (replyTo, payload) -> replies.add(payload))) {

            // 1. Duplicate uploadId in beginWatchWalletPassUpload returns REJECTED / INVALID_ARGUMENT
            //    without disturbing the in-flight upload or its .partial file.
            byte[] pkpassBytes = buildValidPkpass(4096);
            String sha = DurableFileIo.computeBytesSha256Hex(pkpassBytes);
            int half = pkpassBytes.length / 2;
            String uploadId = "11111111-2222-4333-8444-dddddddddddd";

            Bundle begin1 = mockBundle();
            begin1.putString("pairId", PAIR_1.toString());
            begin1.putString("epoch", EPOCH_1.toString());
            begin1.putLong("totalBytes", pkpassBytes.length);
            begin1.putString("sha256", sha);
            assertEquals("UPLOADING",
                    transfers.handleSync("beginWatchWalletPassUpload", begin1, uploadId).getString("status"));

            Bundle part1 = mockBundle();
            part1.putString("pairId", PAIR_1.toString());
            part1.putString("epoch", EPOCH_1.toString());
            part1.putString("uploadId", uploadId);
            part1.putLong("byteOffset", 0L);
            part1.putByteArray("chunk", Arrays.copyOfRange(pkpassBytes, 0, half));
            assertEquals("UPLOADING",
                    transfers.handleSync("appendWatchWalletPassUpload", part1, UUID.randomUUID().toString())
                            .getString("status"));

            // Duplicate begin with same uploadId must fail cleanly with INVALID_ARGUMENT!
            Bundle dupResp = transfers.handleSync("beginWatchWalletPassUpload", begin1, uploadId);
            assertEquals("REJECTED", dupResp.getString("status"));
            assertEquals("INVALID_ARGUMENT", dupResp.getString("errorCode"));

            // Original upload continues and finishes cleanly!
            Bundle part2 = mockBundle();
            part2.putString("pairId", PAIR_1.toString());
            part2.putString("epoch", EPOCH_1.toString());
            part2.putString("uploadId", uploadId);
            part2.putLong("byteOffset", half);
            part2.putByteArray("chunk", Arrays.copyOfRange(pkpassBytes, half, pkpassBytes.length));
            assertEquals("UPLOADING",
                    transfers.handleSync("appendWatchWalletPassUpload", part2, UUID.randomUUID().toString())
                            .getString("status"));

            Bundle fin = mockBundle();
            fin.putString("pairId", PAIR_1.toString());
            fin.putString("epoch", EPOCH_1.toString());
            fin.putString("uploadId", uploadId);
            fin.putString("sha256", sha);
            WatchWalletPassTransferDispatcher.DetachResult detached =
                    transfers.detachForFinish(fin, UUID.randomUUID().toString());
            assertNull(detached.errorResponse());
            assertEquals("QUEUED", transfers.completeDetachedFinish(detached.detached()).getString("status"));

            // 2. RuntimeException thrown by ProbeRunner inside refreshWatchReadiness worker is contained.
            assertTrue(handler.tryHandleDirectCommand(
                    "refreshWatchReadiness", mockBundle(), UUID.randomUUID().toString(), null));
            assertEquals("QUEUED", replies.remove(0).getString("status"));
            probeExec.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertNull("Probe RuntimeException must be caught inside worker runnable", uncaught.get());
        } finally {
            probeExec.shutdownNow();
            DurableFileIo.deleteTreeWindowsSafe(filesDir);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static WatchWalletPassTransferDispatcher.SessionContext session(
            boolean connected, String pairId, UUID epoch) {
        return new WatchWalletPassTransferDispatcher.SessionContext() {
            @Override public boolean isConnected() { return connected; }
            @Override public String currentPairing() { return pairId; }
            @Override public UUID readyEpoch() { return epoch; }
        };
    }

    private static byte[] buildValidPkpass(int padBytes) throws Exception {
        byte[] passBytes = ("{\"formatVersion\":1,\"passTypeIdentifier\":\"pass.com.android.test\","
                + "\"serialNumber\":\"SER-AND-1\",\"organizationName\":\"Android Air\","
                + "\"description\":\"Test Boarding\",\"boardingPass\":{}}").getBytes(StandardCharsets.UTF_8);
        byte[] assetBytes = new byte[padBytes];
        new SecureRandom().nextBytes(assetBytes);
        String passSha1 = DurableFileIo.toLowerHex(MessageDigest.getInstance("SHA-1").digest(passBytes));
        String assetSha1 = DurableFileIo.toLowerHex(MessageDigest.getInstance("SHA-1").digest(assetBytes));
        byte[] manifestBytes = ("{\"pass.json\":\"" + passSha1 + "\",\"icon.png\":\"" + assetSha1 + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("pass.json"));
            zos.write(passBytes);
            zos.closeEntry();
            ZipEntry assetEntry = new ZipEntry("icon.png");
            assetEntry.setMethod(ZipEntry.STORED);
            assetEntry.setSize(assetBytes.length);
            assetEntry.setCompressedSize(assetBytes.length);
            CRC32 crc = new CRC32();
            crc.update(assetBytes);
            assetEntry.setCrc(crc.getValue());
            zos.putNextEntry(assetEntry);
            zos.write(assetBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifestBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("signature"));
            zos.write(new byte[] {1, 2, 3, 4});
            zos.closeEntry();
        }
        return out.toByteArray();
    }

    @SuppressWarnings("deprecation")
    private static Bundle mockBundle() {
        Map<String, Object> backing = new LinkedHashMap<>();
        Bundle bundle = mock(Bundle.class);
        doAnswer(inv -> { backing.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(bundle).putString(anyString(), any());
        doAnswer(inv -> { backing.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(bundle).putInt(anyString(), anyInt());
        doAnswer(inv -> { backing.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(bundle).putLong(anyString(), anyLong());
        doAnswer(inv -> { backing.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(bundle).putBoolean(anyString(), anyBoolean());
        doAnswer(inv -> { backing.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(bundle).putByteArray(anyString(), any());
        doAnswer(inv -> { backing.remove(inv.getArgument(0)); return null; })
                .when(bundle).remove(anyString());
        when(bundle.containsKey(anyString())).thenAnswer(inv -> backing.containsKey(inv.getArgument(0)));
        when(bundle.get(anyString())).thenAnswer(inv -> backing.get(inv.getArgument(0)));
        when(bundle.getString(anyString())).thenAnswer(inv -> {
            Object v = backing.get(inv.getArgument(0));
            return v instanceof String s ? s : null;
        });
        when(bundle.getInt(anyString())).thenAnswer(inv -> {
            Object v = backing.get(inv.getArgument(0));
            return v instanceof Number n ? n.intValue() : 0;
        });
        when(bundle.getLong(anyString())).thenAnswer(inv -> {
            Object v = backing.get(inv.getArgument(0));
            return v instanceof Number n ? n.longValue() : 0L;
        });
        when(bundle.getBoolean(anyString())).thenAnswer(inv -> {
            Object v = backing.get(inv.getArgument(0));
            return v instanceof Boolean b && b;
        });
        when(bundle.getByteArray(anyString())).thenAnswer(inv -> {
            Object v = backing.get(inv.getArgument(0));
            return v instanceof byte[] bytes ? bytes : null;
        });
        return bundle;
    }
}
