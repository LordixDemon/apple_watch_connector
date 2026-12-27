package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/**
 * Unit tests for Track A1 shared {@code :core} building blocks:
 * {@link WatchAuthMaterialAwaiter}, {@link AppleAccountSignOutSupport},
 * {@link DurableFileIo#zeroOverwriteAndDeleteRegularFile(Path, long)}, and
 * {@link BoundedProtobufWire}.
 */
public final class WatchAuthMaterialAndSignOutSupportTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID OTHER_PAIR = UUID.fromString("22222222-3333-4444-8555-666666666666");
    private static final UUID OTHER_EPOCH = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");

    private static final class TrackedResource implements AutoCloseable {
        final boolean ok;
        final String errorCode;
        final AtomicBoolean closed = new AtomicBoolean(false);

        TrackedResource(boolean ok, String errorCode) {
            this.ok = ok;
            this.errorCode = errorCode;
        }

        @Override
        public void close() {
            closed.set(true);
        }
    }

    // -------------------------------------------------------------------------
    // WatchAuthMaterialAwaiter
    // -------------------------------------------------------------------------

    @Test
    public void awaiterClampsTimeoutAndComputesDeviceWaitBudget() {
        assertEquals(1_000L, WatchAuthMaterialAwaiter.clampTimeoutMs(-500L));
        assertEquals(1_000L, WatchAuthMaterialAwaiter.clampTimeoutMs(0L));
        assertEquals(12_345L, WatchAuthMaterialAwaiter.clampTimeoutMs(12_345L));
        assertEquals(60_000L, WatchAuthMaterialAwaiter.clampTimeoutMs(999_999L));

        assertEquals(1_000L, WatchAuthMaterialAwaiter.deviceWaitBudgetMs(500L));
        assertEquals(5_000L, WatchAuthMaterialAwaiter.deviceWaitBudgetMs(10_000L));
        assertEquals(15_000L, WatchAuthMaterialAwaiter.deviceWaitBudgetMs(60_000L));
    }

    @Test
    public void awaitResultDeliversSuccessAndRemovesPendingEntry() throws Exception {
        Object lock = new Object();
        Map<UUID, CompletableFuture<TrackedResource>> pending = new HashMap<>();
        UUID reqId = UUID.randomUUID();
        TrackedResource expected = new TrackedResource(true, null);

        TrackedResource got = WatchAuthMaterialAwaiter.awaitResult(
                lock,
                pending,
                4,
                () -> true,
                reqId,
                5_000L,
                () -> {
                    WatchAuthMaterialAwaiter.completeOrClose(lock, pending, reqId, expected);
                    return true;
                },
                r -> r.ok,
                r -> r.errorCode);
        assertEquals(expected, got);
        assertFalse(expected.closed.get());
        assertTrue(pending.isEmpty());
    }

    @Test
    public void awaitResultGatesReadinessCapacityAndCommandSend() {
        Object lock = new Object();
        Map<UUID, CompletableFuture<TrackedResource>> pending = new HashMap<>();
        UUID reqId = UUID.randomUUID();

        IOException notReady = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 4, () -> false, reqId, 500L, () -> true,
                        r -> r.ok, r -> r.errorCode));
        assertEquals("WATCH_NOT_CONNECTED", notReady.getMessage());
        assertTrue(pending.isEmpty());

        pending.put(UUID.randomUUID(), new CompletableFuture<>());
        IOException busy = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 1, () -> true, reqId, 500L, () -> true,
                        r -> r.ok, r -> r.errorCode));
        assertEquals("ANISETTE_BUSY", busy.getMessage());
        pending.clear();

        IOException sendFailed = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 4, () -> true, reqId, 500L, () -> false,
                        r -> r.ok, r -> r.errorCode));
        assertEquals("WATCH_NOT_CONNECTED", sendFailed.getMessage());
        assertTrue(pending.isEmpty());
    }

    @Test
    public void awaitResultClosesNonOkResponseAndHandlesTimeoutAndErrors() {
        Object lock = new Object();
        Map<UUID, CompletableFuture<TrackedResource>> pending = new HashMap<>();
        UUID reqId = UUID.randomUUID();
        TrackedResource bad = new TrackedResource(false, "ANISETTE_MALFORMED");

        IOException nonOk = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 4, () -> true, reqId, 1_000L,
                        () -> {
                            WatchAuthMaterialAwaiter.completeOrClose(lock, pending, reqId, bad);
                            return true;
                        },
                        r -> r.ok, r -> r.errorCode));
        assertEquals("ANISETTE_MALFORMED", nonOk.getMessage());
        assertTrue("Non-ok response must be closed before throwing", bad.closed.get());
        assertTrue(pending.isEmpty());

        UUID req2 = UUID.randomUUID();
        IOException timeout = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 4, () -> true, req2, 15L, () -> true,
                        r -> r.ok, r -> r.errorCode));
        assertEquals("ANISETTE_TIMEOUT", timeout.getMessage());
        assertTrue(pending.isEmpty());

        UUID req3 = UUID.randomUUID();
        IOException propagated = assertThrows(IOException.class, () ->
                WatchAuthMaterialAwaiter.awaitResult(
                        lock, pending, 4, () -> true, req3, 1_000L,
                        () -> {
                            WatchAuthMaterialAwaiter.failPendingOrClose(
                                    lock, pending, req3, new IOException("SESSION_RESET"));
                            return true;
                        },
                        r -> r.ok, r -> r.errorCode));
        assertEquals("SESSION_RESET", propagated.getMessage());
        assertTrue(pending.isEmpty());
    }

    @Test
    public void completeOrCloseAndDrainCloseOrphanedResources() {
        Object lock = new Object();
        Map<UUID, CompletableFuture<TrackedResource>> pending = new HashMap<>();

        TrackedResource orphan = new TrackedResource(true, null);
        WatchAuthMaterialAwaiter.completeOrClose(lock, pending, UUID.randomUUID(), orphan);
        assertTrue(orphan.closed.get());

        CompletableFuture<TrackedResource> openFuture = new CompletableFuture<>();
        CompletableFuture<TrackedResource> doneFuture = new CompletableFuture<>();
        TrackedResource alreadyDoneVal = new TrackedResource(true, null);
        doneFuture.complete(alreadyDoneVal);
        pending.put(UUID.randomUUID(), openFuture);
        pending.put(UUID.randomUUID(), doneFuture);

        WatchAuthMaterialAwaiter.drainAndFailAll(lock, pending, "WATCH_NOT_CONNECTED");
        assertTrue(pending.isEmpty());
        assertTrue(openFuture.isCompletedExceptionally());
        assertTrue(alreadyDoneVal.closed.get());
    }

    // -------------------------------------------------------------------------
    // AppleAccountSignOutSupport
    // -------------------------------------------------------------------------

    @Test
    public void signOutSupportResolvesAccountTypesAndTerminalSyncUpdates() {
        assertEquals(15_000L, AppleAccountSignOutSupport.SEQUENCED_DELETE_TIMEOUT_MS);

        assertEquals(
                List.of(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                        WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT),
                AppleAccountSignOutSupport.resolveAccountTypesToDelete(null));

        WatchAccountsInfoCodec.Snapshot emptySnap = new WatchAccountsInfoCodec.Snapshot(
                WatchAccountsInfoCodec.VERSION, PAIR, EPOCH, 1L, 1_000L,
                List.of(), false, 0L, false, 0L, 0L, null);
        assertEquals(List.of(), AppleAccountSignOutSupport.resolveAccountTypesToDelete(emptySnap));

        WatchAccountsInfoCodec.Snapshot appleOnly = new WatchAccountsInfoCodec.Snapshot(
                WatchAccountsInfoCodec.VERSION, PAIR, EPOCH, 2L, 2_000L,
                List.of(new WatchAccountsInfoCodec.AccountSummary(
                        WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                        true, true, false, true, true, true, true)),
                false, 0L, false, 0L, 0L, null);
        assertEquals(
                List.of(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT),
                AppleAccountSignOutSupport.resolveAccountTypesToDelete(appleOnly));

        WatchAccountSyncCodec.SyncSnapshot syncing = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION, PAIR, EPOCH, 5L, 5_000L,
                WatchAccountSyncCodec.SyncState.SYNCING, null, null, null, null,
                null, null, null, null, null, 0L, false);
        WatchAccountSyncCodec.SyncSnapshot synced = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION, PAIR, EPOCH, 5L, 5_000L,
                WatchAccountSyncCodec.SyncState.SYNCED, null, null, null, Boolean.TRUE,
                null, null, null, null, null, 0L, false);

        assertFalse(AppleAccountSignOutSupport.isTerminalSyncUpdate(null, PAIR, EPOCH, 1L));
        assertFalse(AppleAccountSignOutSupport.isTerminalSyncUpdate(syncing, PAIR, EPOCH, 4L));
        assertFalse(AppleAccountSignOutSupport.isTerminalSyncUpdate(synced, PAIR, EPOCH, 5L));
        assertFalse(AppleAccountSignOutSupport.isTerminalSyncUpdate(synced, OTHER_PAIR, EPOCH, 4L));
        assertFalse(AppleAccountSignOutSupport.isTerminalSyncUpdate(synced, PAIR, OTHER_EPOCH, 4L));
        assertTrue(AppleAccountSignOutSupport.isTerminalSyncUpdate(synced, PAIR, EPOCH, 4L));
        assertTrue(AppleAccountSignOutSupport.isTerminalSyncUpdate(synced, null, null, 4L));
    }

    @Test
    public void signOutWithPreClearVaultHandsOffOwnedCopyAndClosesOnCompletionAndRejection()
            throws Exception {
        List<String> events = new ArrayList<>();
        AtomicReference<AppleAccountVaultCodec.VaultRecord> loadedRecord = new AtomicReference<>();
        CountDownLatch doneLatch = new CountDownLatch(1);
        AppleAccountAuthCoordinator.VaultBackend backend = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override
            public AppleAccountVaultCodec.VaultRecord load() {
                events.add("load");
                AppleAccountVaultCodec.VaultRecord rec = createSampleVaultRecord();
                loadedRecord.set(rec);
                return rec;
            }

            @Override
            public void save(AppleAccountVaultCodec.VaultRecord record) {
            }

            @Override
            public void clear() {
                events.add("clear");
            }
        };
        AppleAccountAuthCoordinator.WatchMaterialProvider provider =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override public boolean isWatchConnected() { return false; }
                    @Override public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long t) {
                        throw new UnsupportedOperationException();
                    }
                    @Override public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long t) {
                        throw new UnsupportedOperationException();
                    }
                };

        AppleAccountAuthCoordinator coordinator = new AppleAccountAuthCoordinator(
                backend, provider, snap -> { });
        try {
            Executor directExecutor = Runnable::run;
            AppleAccountAuthCoordinator.CommandReceipt receipt =
                    AppleAccountSignOutSupport.signOutWithPreClearVault(
                            coordinator,
                            backend::load,
                            directExecutor,
                            () -> true,
                            owned -> {
                                assertFalse("Owned vault must still be open inside callback",
                                        owned.isDestroyed());
                                events.add("delete");
                                doneLatch.countDown();
                            });
            assertTrue(receipt.accepted());
            assertTrue("Expected sequenced delete callback to complete",
                    doneLatch.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("load", "clear", "delete"), events);
            assertNotNull(loadedRecord.get());
            assertTrue("Vault record must be destroyed after callback returns",
                    loadedRecord.get().isDestroyed());

            // Rejecting executor must still close the vault copy cleanly.
            CountDownLatch clearedLatch = new CountDownLatch(1);
            AtomicReference<AppleAccountVaultCodec.VaultRecord> rejectedRec = new AtomicReference<>();
            AppleAccountAuthCoordinator.CommandReceipt receipt2 =
                    AppleAccountSignOutSupport.signOutWithPreClearVault(
                            coordinator,
                            () -> {
                                AppleAccountVaultCodec.VaultRecord rec = createSampleVaultRecord();
                                rejectedRec.set(rec);
                                return rec;
                            },
                            cmd -> {
                                clearedLatch.countDown();
                                throw new RejectedExecutionException("shutdown");
                            },
                            () -> true,
                            owned -> {
                                throw new AssertionError("Should not execute when rejected");
                            });
            assertTrue(receipt2.accepted());
            assertTrue(clearedLatch.await(5, TimeUnit.SECONDS));
            // Give the coordinator worker a moment to finish its finally block.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((rejectedRec.get() == null || !rejectedRec.get().isDestroyed())
                    && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertNotNull(rejectedRec.get());
            assertTrue("Vault copy must be closed when syncExecutor rejects",
                    rejectedRec.get().isDestroyed());
        } finally {
            coordinator.close();
        }

        // Closed coordinator returns rejected receipt without running hooks.
        AppleAccountAuthCoordinator.CommandReceipt rejectedReceipt =
                AppleAccountSignOutSupport.signOutWithPreClearVault(
                        coordinator,
                        this::createSampleVaultRecord,
                        Runnable::run,
                        () -> true,
                        owned -> { });
        assertFalse(rejectedReceipt.accepted());
        assertEquals("CLOSED", rejectedReceipt.errorCode());
    }

    // -------------------------------------------------------------------------
    // DurableFileIo.zeroOverwriteAndDeleteRegularFile
    // -------------------------------------------------------------------------

    @Test
    public void zeroOverwriteAndDeleteRegularFileHandlesRegularAbsentAndSymlink() throws Exception {
        Path tempDir = DurableFileIo.createPrivateTempDirectory(
                Path.of(System.getProperty("java.io.tmpdir")), "durable-zero-test-");
        try {
            assertFalse(DurableFileIo.zeroOverwriteAndDeleteRegularFile(null, 1024L));
            Path missing = tempDir.resolve("missing.bin");
            assertFalse(DurableFileIo.zeroOverwriteAndDeleteRegularFile(missing, 1024L));

            Path regular = tempDir.resolve("secret.bin");
            byte[] secret = new byte[5000];
            for (int i = 0; i < secret.length; i++) {
                secret[i] = (byte) (0x41 + (i % 26));
            }
            Files.write(regular, secret);
            assertTrue(DurableFileIo.zeroOverwriteAndDeleteRegularFile(regular, 8192L));
            assertFalse(Files.exists(regular, LinkOption.NOFOLLOW_LINKS));

            Path empty = tempDir.resolve("empty.bin");
            Files.write(empty, new byte[0]);
            assertTrue(DurableFileIo.zeroOverwriteAndDeleteRegularFile(empty, 1024L));
            assertFalse(Files.exists(empty, LinkOption.NOFOLLOW_LINKS));

            assertThrows(IllegalArgumentException.class, () ->
                    DurableFileIo.zeroOverwriteAndDeleteRegularFile(missing, -1L));

            Path subdir = tempDir.resolve("dir");
            Files.createDirectory(subdir);
            assertThrows(IOException.class, () ->
                    DurableFileIo.zeroOverwriteAndDeleteRegularFile(subdir, 1024L));
            assertTrue(Files.isDirectory(subdir, LinkOption.NOFOLLOW_LINKS));

            Path target = tempDir.resolve("target.bin");
            byte[] untouched = "KEEP_ME".getBytes(StandardCharsets.UTF_8);
            Files.write(target, untouched);
            Path link = tempDir.resolve("link.bin");
            try {
                Files.createSymbolicLink(link, target);
                assertThrows(IOException.class, () ->
                        DurableFileIo.zeroOverwriteAndDeleteRegularFile(link, 1024L));
                assertTrue(Files.isSymbolicLink(link));
                assertArrayEquals(untouched, Files.readAllBytes(target));
            } catch (UnsupportedOperationException | IOException symlinkUnsupported) {
                // Skip symlink sub-assertion on platforms without symlink creation permission.
            }
        } finally {
            DurableFileIo.deleteTreeWindowsSafe(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // BoundedProtobufWire
    // -------------------------------------------------------------------------

    @Test
    public void boundedProtobufWireDistinguishesEmptyUtf8AndEnforcesBounds() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BoundedProtobufWire.writeBytesField(out, 1, new byte[0]);
        BoundedProtobufWire.writeStringField(out, 2, "ok");
        byte[] encoded = out.toByteArray();

        BoundedProtobufWire.Reader r1 = new BoundedProtobufWire.Reader(encoded, 128, 16, 4);
        assertEquals((1 << 3) | 2, r1.tag());
        byte[] nonNullEmpty = r1.utf8Bytes(64);
        assertNotNull(nonNullEmpty);
        assertEquals(0, nonNullEmpty.length);
        assertEquals((2 << 3) | 2, r1.tag());
        assertEquals("ok", r1.utf8String(64));

        BoundedProtobufWire.Reader r2 = new BoundedProtobufWire.Reader(encoded, 128, 16, 4);
        assertEquals((1 << 3) | 2, r2.tag());
        assertNull(r2.nullableUtf8Bytes(64));

        ByteArrayOutputStream badUtf8 = new ByteArrayOutputStream();
        BoundedProtobufWire.writeBytesField(badUtf8, 1, new byte[] {(byte) 0xFF, (byte) 0xFE});
        BoundedProtobufWire.Reader r3 = new BoundedProtobufWire.Reader(badUtf8.toByteArray(), 64, 16, 4);
        r3.tag();
        assertThrows(IllegalArgumentException.class, () -> r3.nullableUtf8Bytes(16));
    }

    private AppleAccountVaultCodec.VaultRecord createSampleVaultRecord() {
        byte[] appleId = "user@example.test".getBytes(StandardCharsets.UTF_8);
        byte[] altDsid = "001234-5678".getBytes(StandardCharsets.UTF_8);
        byte[] dsid = "123456789".getBytes(StandardCharsets.UTF_8);
        byte[] gsToken = "gs-token".getBytes(StandardCharsets.UTF_8);
        byte[] localUuid = "11111111-2222-3333-4444-555555555555".getBytes(StandardCharsets.US_ASCII);
        return new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_700_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                true,
                appleId,
                altDsid,
                dsid,
                gsToken,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                localUuid,
                null,
                Map.of());
    }
}
