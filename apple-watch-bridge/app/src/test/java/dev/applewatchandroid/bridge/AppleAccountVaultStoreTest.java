package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * JVM unit tests for {@link AppleAccountVaultStore} covering DurableFileIo atomic save/readback,
 * fail-closed corrupt/missing-key handling, symlink guards, clear() zero-overwrite & exception
 * suppression preservation, and Context null-guards.
 */
public final class AppleAccountVaultStoreTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class InMemoryKeyProvider implements AppleAccountVaultStore.KeyProvider {
        final AtomicReference<SecretKey> key = new AtomicReference<>();
        final AtomicBoolean failDelete = new AtomicBoolean(false);
        final AtomicBoolean deleteCalled = new AtomicBoolean(false);

        @Override
        public SecretKey loadOrCreate() {
            SecretKey existing = key.get();
            if (existing != null) {
                return existing;
            }
            byte[] raw = new byte[32];
            for (int i = 0; i < 32; i++) raw[i] = (byte) (0x41 + i);
            SecretKey created = new SecretKeySpec(raw, "AES");
            key.set(created);
            return created;
        }

        @Override
        public SecretKey loadExistingOrNull() {
            return key.get();
        }

        @Override
        public void deleteKey() throws GeneralSecurityException {
            deleteCalled.set(true);
            if (failDelete.get()) {
                throw new GeneralSecurityException("Simulated Keystore delete failure");
            }
            key.set(null);
        }
    }

    private static AppleAccountVaultCodec.VaultRecord sampleRecord() {
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x5C);
        Map<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
        tokens.put(AppleAccountVaultCodec.TOKEN_PLT, new AppleAccountVaultCodec.TokenEntry(
                "plt-secret".getBytes(StandardCharsets.UTF_8), Long.valueOf(86400L), Long.valueOf(1_760_000_000_000L)));
        tokens.put(AppleAccountVaultCodec.TOKEN_IDMSDATA, new AppleAccountVaultCodec.TokenEntry(
                "idmsdata-token-secret".getBytes(StandardCharsets.UTF_8), Long.valueOf(3600L), null));
        tokens.put(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH, new AppleAccountVaultCodec.TokenEntry(
                "pb-secret".getBytes(StandardCharsets.UTF_8), Long.valueOf(3600L), null));
        try {
            return new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_760_000_000_000L,
                    "WATCH_DIRECT",
                    "hsa2",
                    true,
                    "owner@example.com".getBytes(StandardCharsets.UTF_8),
                    "001-ADSID".getBytes(StandardCharsets.UTF_8),
                    "999888777".getBytes(StandardCharsets.UTF_8),
                    "master-token".getBytes(StandardCharsets.UTF_8),
                    sk,
                    null,
                    "cookie-str".getBytes(StandardCharsets.UTF_8),
                    "pet-secret".getBytes(StandardCharsets.UTF_8),
                    "hb-secret".getBytes(StandardCharsets.UTF_8),
                    null, null, null,
                    "idms-blob".getBytes(StandardCharsets.UTF_8),
                    "LOCAL-DEV-UUID".getBytes(StandardCharsets.UTF_8),
                    null,
                    tokens);
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                e.destroy();
            }
        }
    }

    @Test
    public void saveLoadStatusAndClearRoundTripViaDurableFileIo() throws Exception {
        Path vaultFile = tempFolder.getRoot().toPath()
                .resolve("apple-account").resolve("vault.v1.aesgcm");
        InMemoryKeyProvider keys = new InMemoryKeyProvider();
        AppleAccountVaultStore store = new AppleAccountVaultStore(vaultFile, keys);

        assertNull(store.load());
        assertFalse(store.loadSanitizedStatus().signedIn());

        try (AppleAccountVaultCodec.VaultRecord rec = sampleRecord()) {
            store.save(rec);
        }
        assertTrue(Files.isRegularFile(vaultFile, LinkOption.NOFOLLOW_LINKS));
        if (DurableFileIo.supportsPosix(vaultFile)) {
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(vaultFile));
            assertEquals(PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(vaultFile.getParent()));
        }
        try (Stream<Path> files = Files.list(vaultFile.getParent())) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().startsWith(".vault-")));
        }

        try (AppleAccountVaultCodec.VaultRecord loaded = store.load()) {
            assertNotNull(loaded);
            assertEquals("owner@example.com", new String(loaded.appleIdUtf8(), StandardCharsets.UTF_8));
            assertEquals("001-ADSID", new String(loaded.altDsidUtf8(), StandardCharsets.UTF_8));
            assertEquals("pet-secret", new String(loaded.petTokenUtf8(), StandardCharsets.UTF_8));
            assertTrue(loaded.sessionCookieIsString());
        }

        AppleAccountVaultCodec.SanitizedStatus status = store.loadSanitizedStatus();
        assertTrue(status.signedIn());
        assertTrue(status.hasPet());
        assertTrue(status.hasPlt());
        assertTrue(status.hasIdmsData());
        assertTrue(status.hasPassbookAuth());

        store.clear();
        assertTrue(keys.deleteCalled.get());
        assertNull(keys.loadExistingOrNull());
        assertFalse(Files.exists(vaultFile, LinkOption.NOFOLLOW_LINKS));
        assertNull(store.load());
    }

    @Test
    public void corruptCiphertextAndMissingKeyFailClosedWithoutSilentReplacement() throws Exception {
        Path vaultFile = tempFolder.getRoot().toPath()
                .resolve("apple-account").resolve("vault.v1.aesgcm");
        InMemoryKeyProvider keys = new InMemoryKeyProvider();
        AppleAccountVaultStore store = new AppleAccountVaultStore(vaultFile, keys);

        try (AppleAccountVaultCodec.VaultRecord rec = sampleRecord()) {
            store.save(rec);
        }
        byte[] original = Files.readAllBytes(vaultFile);

        // Corrupt last byte (GCM tag) -> load must fail closed and leave file untouched.
        byte[] tampered = original.clone();
        tampered[tampered.length - 1] ^= 1;
        Files.write(vaultFile, tampered);
        assertThrows(GeneralSecurityException.class, store::load);
        assertArrayEquals(tampered, Files.readAllBytes(vaultFile));

        // Restore valid ciphertext, drop Keystore key -> load must fail closed and NOT mint a new key.
        Files.write(vaultFile, original);
        keys.key.set(null);
        assertThrows(GeneralSecurityException.class, store::load);
        assertNull(keys.loadExistingOrNull());
        assertTrue(Files.isRegularFile(vaultFile, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    public void symlinksRejectedAndClearPreservesPrimaryExceptionWhileDeletingRegularFile() throws Exception {
        Path dir = tempFolder.getRoot().toPath().resolve("apple-account");
        Files.createDirectories(dir);
        Path target = tempFolder.getRoot().toPath().resolve("target.bin");
        Files.write(target, "keep-me".getBytes(StandardCharsets.UTF_8));
        Path symlinkVault = dir.resolve("vault.v1.aesgcm");
        Files.createSymbolicLink(symlinkVault, target);

        InMemoryKeyProvider keys = new InMemoryKeyProvider();
        AppleAccountVaultStore symlinkStore = new AppleAccountVaultStore(symlinkVault, keys);
        try (AppleAccountVaultCodec.VaultRecord rec = sampleRecord()) {
            assertThrows(IOException.class, () -> symlinkStore.save(rec));
        }
        assertThrows(IOException.class, symlinkStore::load);
        assertThrows(IOException.class, symlinkStore::clear);
        assertEquals("keep-me", new String(Files.readAllBytes(target), StandardCharsets.UTF_8));

        // Primary deleteKey() failure + secondary symlink failure: primary preserved, secondary attached.
        keys.failDelete.set(true);
        GeneralSecurityException bothFailed = assertThrows(GeneralSecurityException.class, symlinkStore::clear);
        assertEquals(1, bothFailed.getSuppressed().length);
        assertTrue(bothFailed.getSuppressed()[0] instanceof IOException);

        // Primary deleteKey() failure on a regular file MUST STILL zero-overwrite & unlink the file!
        Path regularVault = tempFolder.getRoot().toPath().resolve("reg-dir").resolve("vault.v1.aesgcm");
        InMemoryKeyProvider keys2 = new InMemoryKeyProvider();
        AppleAccountVaultStore regularStore = new AppleAccountVaultStore(regularVault, keys2);
        try (AppleAccountVaultCodec.VaultRecord rec = sampleRecord()) {
            regularStore.save(rec);
        }
        assertTrue(Files.isRegularFile(regularVault, LinkOption.NOFOLLOW_LINKS));
        keys2.failDelete.set(true);
        assertThrows(GeneralSecurityException.class, regularStore::clear);
        assertFalse("Regular vault file must still be deleted even when deleteKey fails",
                Files.exists(regularVault, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    public void contextConstructorRejectsNullContextAndNullNoBackupDir() {
        assertThrows(IllegalArgumentException.class, () -> new AppleAccountVaultStore((Context) null));
        Context mockCtx = mock(Context.class);
        when(mockCtx.getApplicationContext()).thenReturn(mockCtx);
        when(mockCtx.getNoBackupFilesDir()).thenReturn(null);
        assertThrows(IllegalArgumentException.class, () -> new AppleAccountVaultStore(mockCtx));
    }
}
