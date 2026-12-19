package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;

/**
 * JVM unit tests for HealthObservationDatabase wrapped-DEK durability, fail-closed guards,
 * per-path key caching, destroy lifecycle, envelope-row probing, and bounded ResealBuffer wiping.
 */
public final class HealthObservationDatabaseKeyAndResealTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    @After
    public void resetStaticCaches() {
        HealthObservationDatabase.clearMemoryCacheAndKeys();
    }

    private static byte[] repeated(int value, int length) {
        byte[] out = new byte[length];
        Arrays.fill(out, (byte) value);
        return out;
    }

    private static HealthObservationCipher cipher(int salt) {
        byte[] enc = repeated(salt, 32);
        byte[] idx = repeated(salt + 1, 32);
        try {
            return new HealthObservationCipher(
                    new SecretKeySpec(enc, "AES"),
                    new SecretKeySpec(idx, "HmacSHA256"));
        } finally {
            Arrays.fill(enc, (byte) 0);
            Arrays.fill(idx, (byte) 0);
        }
    }

    private static byte[] sampleAad() {
        return HealthObservationCipher.aad("1".repeat(64), "QUANTITY", "2".repeat(64), "3".repeat(64));
    }

    @Test
    public void loadOrCreateDataKeyCreatesPrivateDurableFileAndReloadsWithoutProbe() throws Exception {
        File keyFile = tempFolder.getRoot().toPath()
                .resolve("nested/dbs/health-observations-v1.datakey").toFile();
        HealthObservationCipher keystore = cipher(1);
        byte[] first = null;
        byte[] reloaded = null;
        try {
            AtomicBoolean probeCalled = new AtomicBoolean();
            first = HealthObservationDatabase.loadOrCreateDataKey(keyFile, keystore, () -> {
                probeCalled.set(true);
                return false;
            });
            assertTrue(probeCalled.get());
            assertEquals(HealthObservationCipher.DATA_KEY_LENGTH, first.length);
            assertEquals(HealthObservationCipher.WRAPPED_DATA_KEY_LENGTH, Files.size(keyFile.toPath()));
            if (DurableFileIo.supportsPosix(keyFile.toPath())) {
                assertEquals("rw-------",
                        PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile.toPath())));
            }
            try (Stream<Path> listing = Files.list(keyFile.getParentFile().toPath())) {
                assertTrue(listing.noneMatch(p -> p.getFileName().toString().contains(".tmp-")));
            }

            AtomicBoolean reloadProbeCalled = new AtomicBoolean();
            reloaded = HealthObservationDatabase.loadOrCreateDataKey(keyFile, keystore, () -> {
                reloadProbeCalled.set(true);
                return true;
            });
            assertFalse(reloadProbeCalled.get());
            assertArrayEquals(first, reloaded);
        } finally {
            if (first != null) Arrays.fill(first, (byte) 0);
            if (reloaded != null) Arrays.fill(reloaded, (byte) 0);
        }
    }

    @Test
    public void loadOrCreateDataKeyRefusesMissingKeyWhenEnvelopeRowsExist() {
        File keyFile = tempFolder.getRoot().toPath().resolve("missing.datakey").toFile();
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(keyFile, cipher(1), () -> true));
        assertFalse(keyFile.exists());
    }

    @Test
    public void loadOrCreateDataKeyRefusesCorruptWrongKeyWrongSizeDirectoryAndSymlinkWithoutReplacing()
            throws Exception {
        HealthObservationCipher keystore = cipher(1);
        File root = tempFolder.getRoot();

        // Corrupt ciphertext byte
        File corrupt = new File(root, "corrupt.datakey");
        byte[] valid = null;
        try {
            valid = HealthObservationDatabase.loadOrCreateDataKey(corrupt, keystore, () -> false);
        } finally {
            if (valid != null) Arrays.fill(valid, (byte) 0);
        }
        byte[] intactBytes = Files.readAllBytes(corrupt.toPath());
        File intact = new File(root, "intact.datakey");
        Files.write(intact.toPath(), intactBytes);
        byte[] tampered = intactBytes.clone();
        tampered[20] ^= 1;
        Files.write(corrupt.toPath(), tampered);
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(corrupt, keystore, () -> false));
        assertArrayEquals(tampered, Files.readAllBytes(corrupt.toPath()));

        // Wrong wrapping key against an untampered wrapped key file
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(intact, cipher(2), () -> false));
        assertArrayEquals(intactBytes, Files.readAllBytes(intact.toPath()));

        // Wrong file sizes
        for (int badSize : new int[]{0, 60, 62, 1024}) {
            File bad = new File(root, "size-" + badSize + ".datakey");
            byte[] content = repeated(0x5A, badSize);
            Files.write(bad.toPath(), content);
            assertThrows(GeneralSecurityException.class,
                    () -> HealthObservationDatabase.loadOrCreateDataKey(bad, keystore, () -> false));
            assertArrayEquals(content, Files.readAllBytes(bad.toPath()));
        }

        // Directory at key path
        File dirKey = tempFolder.newFolder("dir.datakey");
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(dirKey, keystore, () -> false));
        assertTrue(dirKey.isDirectory());

        // Regular symlink and dangling symlink at key path
        File target = new File(root, "real.datakey");
        byte[] targetKey = null;
        try {
            targetKey = HealthObservationDatabase.loadOrCreateDataKey(target, keystore, () -> false);
        } finally {
            if (targetKey != null) Arrays.fill(targetKey, (byte) 0);
        }
        Path regularLink = root.toPath().resolve("link.datakey");
        Files.createSymbolicLink(regularLink, target.toPath());
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(regularLink.toFile(), keystore, () -> false));
        assertTrue(Files.isSymbolicLink(regularLink));

        Path danglingLink = root.toPath().resolve("dangling.datakey");
        Files.createSymbolicLink(danglingLink, root.toPath().resolve("nonexistent.datakey"));
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(danglingLink.toFile(), keystore, () -> false));
        assertTrue(Files.isSymbolicLink(danglingLink));
    }

    @Test
    public void loadOrCreateDataKeyRejectsInvalidInputsAndParentsAndCleansUpTempFileOnWrapFailure()
            throws Exception {
        File root = tempFolder.getRoot();
        HealthObservationCipher keystore = cipher(1);

        assertThrows(IllegalArgumentException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(null, keystore, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(new File(root, "a.datakey"), null, () -> false));
        assertThrows(IllegalStateException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(new File("orphan.datakey"), keystore, () -> false));

        File regularParent = new File(root, "not-a-dir");
        Files.write(regularParent.toPath(), new byte[]{1});
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(
                        new File(regularParent, "k.datakey"), keystore, () -> false));

        File realParent = tempFolder.newFolder("real-parent");
        Path symlinkParent = root.toPath().resolve("symlink-parent");
        Files.createSymbolicLink(symlinkParent, realParent.toPath());
        assertThrows(GeneralSecurityException.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(
                        symlinkParent.resolve("k.datakey").toFile(), keystore, () -> false));

        SecretKey failingEnc = mock(SecretKey.class);
        when(failingEnc.getAlgorithm()).thenReturn("AES");
        when(failingEnc.getFormat()).thenReturn("RAW");
        when(failingEnc.getEncoded()).thenThrow(new RuntimeException("wrap boom"));
        byte[] idx = repeated(2, 32);
        HealthObservationCipher failingCipher;
        try {
            failingCipher = new HealthObservationCipher(
                    failingEnc, new SecretKeySpec(idx, "HmacSHA256"));
        } finally {
            Arrays.fill(idx, (byte) 0);
        }
        File failDir = tempFolder.newFolder("wrap-fail");
        File failKey = new File(failDir, "k.datakey");
        assertThrows(Exception.class,
                () -> HealthObservationDatabase.loadOrCreateDataKey(failKey, failingCipher, () -> false));
        assertFalse(failKey.exists());
        try (Stream<Path> listing = Files.list(failDir.toPath())) {
            assertEquals(0L, listing.count());
        }

        File moveFailDir = tempFolder.newFolder("move-fail");
        File moveFailKey = new File(moveFailDir, "k.datakey");
        AtomicReference<Path> createdPending = new AtomicReference<>();
        try (MockedStatic<DurableFileIo> io = mockStatic(DurableFileIo.class, CALLS_REAL_METHODS)) {
            io.when(() -> DurableFileIo.atomicMove(any(), eq(moveFailKey.toPath()), eq(false)))
                    .thenAnswer(inv -> {
                        Path src = inv.getArgument(0);
                        createdPending.set(src);
                        assertTrue(Files.isRegularFile(src));
                        assertEquals(HealthObservationCipher.WRAPPED_DATA_KEY_LENGTH, Files.size(src));
                        throw new IOException("simulated move failure");
                    });
            assertThrows(IOException.class,
                    () -> HealthObservationDatabase.loadOrCreateDataKey(moveFailKey, keystore, () -> false));
        }
        assertNotNull(createdPending.get());
        assertFalse(Files.exists(createdPending.get()));
        assertFalse(moveFailKey.exists());
        try (Stream<Path> listing = Files.list(moveFailDir.toPath())) {
            assertEquals(0L, listing.count());
        }
    }

    @Test
    public void loadOrGetCachedKeysCachesByNormalizedPathAndDestroysOnSwapOrClear() throws Exception {
        File dirA = tempFolder.newFolder("cache-a");
        File dirB = tempFolder.newFolder("cache-b");
        File pathA = new File(dirA, "k.datakey");
        File pathANonNorm = new File(dirA, "../cache-a/k.datakey");
        File pathB = new File(dirB, "k.datakey");
        AtomicInteger loads = new AtomicInteger();
        HealthObservationDatabase.KeystoreProvider provider = () -> {
            loads.incrementAndGet();
            return cipher(1);
        };
        assertThrows(IllegalArgumentException.class,
                () -> HealthObservationDatabase.loadOrGetCachedKeys(null, provider, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> HealthObservationDatabase.loadOrGetCachedKeys(pathA, null, () -> false));

        HealthObservationCipher first = HealthObservationDatabase.loadOrGetCachedKeys(pathA, provider, () -> false);
        HealthObservationCipher second = HealthObservationDatabase.loadOrGetCachedKeys(pathANonNorm, provider, () -> false);
        assertEquals(1, loads.get());
        assertTrue(first == second);

        byte[] body = "cached".getBytes(StandardCharsets.UTF_8);
        try {
            HealthObservationDatabase.putCacheForTest("k1", body);
            assertEquals(1, HealthObservationDatabase.verifiedCacheSizeForTest());
            assertEquals(body.length, HealthObservationDatabase.verifiedCacheBytesForTest());

            // clearMemoryCache wipes plaintext cache while keeping cached DEK usable.
            HealthObservationDatabase.clearMemoryCache();
            assertEquals(0, HealthObservationDatabase.verifiedCacheSizeForTest());
            assertEquals(0, HealthObservationDatabase.verifiedCacheBytesForTest());
            byte[] sealed = first.seal(body, sampleAad());
            assertArrayEquals(body, first.open(sealed, sampleAad()));

            // Switching to a second normalized path destroys the previous cached DEK.
            HealthObservationCipher other = HealthObservationDatabase.loadOrGetCachedKeys(pathB, provider, () -> false);
            assertEquals(2, loads.get());
            assertThrows(GeneralSecurityException.class, () -> first.seal(body, sampleAad()));
            assertThrows(GeneralSecurityException.class, () -> first.open(sealed, sampleAad()));
            byte[] otherSealed = other.seal(body, sampleAad());
            assertArrayEquals(body, other.open(otherSealed, sampleAad()));

            // clearMemoryCacheAndKeys wipes cache AND destroys current DEK so next load hits provider again.
            HealthObservationDatabase.putCacheForTest("k2", body);
            HealthObservationDatabase.clearMemoryCacheAndKeys();
            assertEquals(0, HealthObservationDatabase.verifiedCacheSizeForTest());
            assertEquals(0, HealthObservationDatabase.verifiedCacheBytesForTest());
            assertThrows(GeneralSecurityException.class, () -> other.seal(body, sampleAad()));
            HealthObservationDatabase.loadOrGetCachedKeys(pathB, provider, () -> false);
            assertEquals(3, loads.get());
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    @Test
    public void tableHasEnvelopeRowValidatesTableNameAndChecksFormatTwoPrefix() {
        SQLiteDatabase db = mock(SQLiteDatabase.class);
        Cursor present = mock(Cursor.class);
        Cursor absent = mock(Cursor.class);
        when(present.moveToFirst()).thenReturn(true);
        when(absent.moveToFirst()).thenReturn(false);

        assertThrows(IllegalArgumentException.class,
                () -> HealthObservationDatabase.tableHasEnvelopeRow(db, "sqlite_master"));

        when(db.rawQuery(contains("FROM observations "), isNull())).thenReturn(present);
        when(db.rawQuery(contains("FROM export_pending "), isNull())).thenReturn(absent);
        assertTrue(HealthObservationDatabase.tableHasEnvelopeRow(db, "observations"));
        assertFalse(HealthObservationDatabase.tableHasEnvelopeRow(db, "export_pending"));
        verify(db, times(2)).rawQuery(contains("substr(sealed,1,1)=x'02'"), isNull());
        verify(present).close();
        verify(absent).close();
    }

    @Test
    public void resealBufferTriggersFlushWithoutOverflowAndWipesOnEveryOutcome() {
        HealthObservationDatabase.ResealBuffer buffer = new HealthObservationDatabase.ResealBuffer();
        AtomicInteger calls = new AtomicInteger();
        assertTrue(buffer.flush(rows -> {
            calls.incrementAndGet();
            return true;
        }));
        assertEquals(0, calls.get());
        assertThrows(IllegalArgumentException.class, () -> buffer.add(null));
        assertThrows(IllegalArgumentException.class,
                () -> buffer.add(new HealthObservationDatabase.Reseal("observations", "s", "QUANTITY", "o", "v", null)));

        // canAccept: negative rejected, oversize single row accepted when empty, no int overflow.
        assertFalse(buffer.canAccept(-1));
        assertTrue(buffer.canAccept(HealthObservationDatabase.RESEAL_BATCH_BYTES + 10));
        byte[] oneByte = new byte[]{0x02, 0x11};
        buffer.add(new HealthObservationDatabase.Reseal("observations", "s", "QUANTITY", "o", "v", oneByte));
        assertFalse(buffer.canAccept(Integer.MAX_VALUE));
        assertFalse(buffer.canAccept(HealthObservationDatabase.RESEAL_BATCH_BYTES));
        assertTrue(buffer.canAccept(HealthObservationDatabase.RESEAL_BATCH_BYTES - oneByte.length));
        assertTrue(buffer.flush(rows -> rows.size() == 1));
        assertArrayEquals(new byte[]{0, 0}, oneByte);
        assertTrue(buffer.isEmpty());

        // Row threshold flush + wipe on writer returning false.
        List<byte[]> rowArrays = new ArrayList<>();
        for (int i = 0; i < HealthObservationDatabase.RESEAL_BATCH_ROWS; i++) {
            byte[] blob = repeated(0x33, 4);
            rowArrays.add(blob);
            buffer.add(new HealthObservationDatabase.Reseal("observations", "s", "QUANTITY", "o", "v" + i, blob));
        }
        assertTrue(buffer.shouldFlush());
        assertFalse(buffer.flush(rows -> false));
        assertTrue(buffer.isEmpty());
        for (byte[] blob : rowArrays) assertArrayEquals(new byte[4], blob);

        // Byte threshold flush + wipe when writer throws RuntimeException.
        byte[] big = repeated(0x44, HealthObservationDatabase.RESEAL_BATCH_BYTES);
        buffer.add(new HealthObservationDatabase.Reseal("observations", "s", "QUANTITY", "o", "big", big));
        assertTrue(buffer.shouldFlush());
        assertThrows(RuntimeException.class, () -> buffer.flush(rows -> {
            throw new RuntimeException("sqlite busy");
        }));
        assertTrue(buffer.isEmpty());
        assertEquals(0, big[0]);
        assertEquals(0, big[big.length - 1]);

        // clearAndWipe zeroes pending rows without calling writer.
        byte[] pending = repeated(0x55, 8);
        buffer.add(new HealthObservationDatabase.Reseal("observations", "s", "QUANTITY", "o", "p", pending));
        buffer.clearAndWipe();
        assertTrue(buffer.isEmpty());
        assertArrayEquals(new byte[8], pending);
    }
}
