package dev.applewatchandroid.bridge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Backup-excluded, AndroidKeyStore-backed persistent vault for Apple Account GSA/HSA2 tokens.
 *
 * <p>Uses {@link DurableFileIo} exclusively (no {@code AtomicFile} or {@code Os.fchmod}) so the
 * exact same atomic persistence, symlink fail-closed checks, and zero-overwrite deletion logic run
 * both on Android API 33+ and under JVM unit tests. Never logs secrets or PII and never silently
 * replaces a corrupted vault or missing Keystore key.</p>
 */
final class AppleAccountVaultStore {
    static final String KEY_ALIAS = "apple-watch-bridge.apple-account.vault.v1";
    static final String VAULT_SCOPE = AppleAccountVaultCodec.DEFAULT_SCOPE;
    static final String VAULT_DIR_NAME = "apple-account";
    static final String VAULT_FILE_NAME = "vault.v1.aesgcm";

    private static final Object LOCK = new Object();

    interface KeyProvider {
        SecretKey loadOrCreate() throws GeneralSecurityException, IOException;

        SecretKey loadExistingOrNull() throws GeneralSecurityException, IOException;

        void deleteKey() throws GeneralSecurityException, IOException;
    }

    private final Path vaultFile;
    private final KeyProvider keyProvider;

    AppleAccountVaultStore(Context context) {
        this(resolveVaultFile(context), new AndroidKeyStoreKeyProvider());
    }

    AppleAccountVaultStore(Path vaultFile, KeyProvider keyProvider) {
        if (vaultFile == null || keyProvider == null) {
            throw new IllegalArgumentException("Vault file and key provider are required");
        }
        this.vaultFile = vaultFile;
        this.keyProvider = keyProvider;
    }

    Path vaultFile() {
        return vaultFile;
    }

    void save(AppleAccountVaultCodec.VaultRecord record)
            throws GeneralSecurityException, IOException {
        if (record == null || record.isDestroyed()) {
            throw new IllegalArgumentException("VaultRecord is absent or destroyed");
        }
        synchronized (LOCK) {
            Path parent = vaultFile.getParent();
            if (parent == null) {
                throw new IOException("Vault parent directory is missing");
            }
            DurableFileIo.createPrivateDirectories(parent);
            if (Files.isSymbolicLink(vaultFile)) {
                throw new IOException("Apple account vault path must not be a symlink");
            }
            if (Files.exists(vaultFile, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(vaultFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Apple account vault path is not a regular file");
            }

            SecretKey key = keyProvider.loadOrCreate();
            if (key == null) {
                throw new GeneralSecurityException("Apple account vault key unavailable");
            }

            byte[] expectedPlain = null;
            byte[] sealed = null;
            byte[] readbackContainer = null;
            byte[] readbackPlain = null;
            try {
                expectedPlain = AppleAccountVaultCodec.encodePlaintext(record);
                sealed = AppleAccountVaultCodec.seal(
                        record, key, VAULT_SCOPE, new SecureRandom());
                DurableFileIo.writePrivateFileAtomic(
                        parent,
                        vaultFile.getFileName().toString(),
                        ".vault-",
                        sealed);

                readbackContainer = DurableFileIo.readFileBytesBounded(
                        vaultFile,
                        AppleAccountVaultCodec.MIN_CONTAINER_BYTES,
                        AppleAccountVaultCodec.MAX_CONTAINER_BYTES,
                        "Apple account vault");
                try (AppleAccountVaultCodec.VaultRecord readbackRecord =
                             AppleAccountVaultCodec.open(readbackContainer, key, VAULT_SCOPE)) {
                    readbackPlain = AppleAccountVaultCodec.encodePlaintext(readbackRecord);
                }
                if (!MessageDigest.isEqual(expectedPlain, readbackPlain)) {
                    throw new IOException("Apple account vault readback verification mismatch");
                }
            } finally {
                wipe(expectedPlain);
                wipe(sealed);
                wipe(readbackContainer);
                wipe(readbackPlain);
            }
        }
    }

    AppleAccountVaultCodec.VaultRecord load() throws GeneralSecurityException, IOException {
        synchronized (LOCK) {
            if (!Files.exists(vaultFile, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (Files.isSymbolicLink(vaultFile)
                    || !Files.isRegularFile(vaultFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Apple account vault path is not a regular file");
            }
            SecretKey key = keyProvider.loadExistingOrNull();
            if (key == null) {
                throw new GeneralSecurityException("Apple account vault key is missing");
            }
            byte[] container = DurableFileIo.readFileBytesBounded(
                    vaultFile,
                    AppleAccountVaultCodec.MIN_CONTAINER_BYTES,
                    AppleAccountVaultCodec.MAX_CONTAINER_BYTES,
                    "Apple account vault");
            try {
                return AppleAccountVaultCodec.open(container, key, VAULT_SCOPE);
            } finally {
                wipe(container);
            }
        }
    }

    AppleAccountVaultCodec.SanitizedStatus loadSanitizedStatus()
            throws GeneralSecurityException, IOException {
        try (AppleAccountVaultCodec.VaultRecord record = load()) {
            return record == null
                    ? AppleAccountVaultCodec.SanitizedStatus.signedOut()
                    : record.sanitizedStatus();
        }
    }

    void clear() throws GeneralSecurityException, IOException {
        synchronized (LOCK) {
            Throwable primary = null;
            try {
                keyProvider.deleteKey();
            } catch (Throwable keyFailure) {
                primary = keyFailure;
            }
            try {
                zeroOverwriteAndDelete(vaultFile);
                syncParentIfPresent(vaultFile.getParent());
            } catch (Throwable fileFailure) {
                if (primary != null) {
                    primary.addSuppressed(fileFailure);
                } else {
                    primary = fileFailure;
                }
            }
            if (primary != null) {
                rethrowClearFailure(primary);
            }
        }
    }

    static void clear(Context context) throws GeneralSecurityException, IOException {
        synchronized (LOCK) {
            AndroidKeyStoreKeyProvider provider = new AndroidKeyStoreKeyProvider();
            Path target = resolveVaultFileOrNull(context);
            if (target == null) {
                provider.deleteKey();
                return;
            }
            new AppleAccountVaultStore(target, provider).clear();
        }
    }

    private static Path resolveVaultFile(Context context) {
        Path resolved = resolveVaultFileOrNull(context);
        if (resolved == null) {
            throw new IllegalArgumentException("Context or no-backup files directory is unavailable");
        }
        return resolved;
    }

    private static Path resolveVaultFileOrNull(Context context) {
        if (context == null) {
            return null;
        }
        Context appContext = context.getApplicationContext();
        Context effective = appContext != null ? appContext : context;
        File noBackupDir = effective.getNoBackupFilesDir();
        if (noBackupDir == null) {
            return null;
        }
        return noBackupDir.toPath().resolve(VAULT_DIR_NAME).resolve(VAULT_FILE_NAME);
    }

    private static void zeroOverwriteAndDelete(Path file) throws IOException {
        if (file == null || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to clear non-regular Apple account vault path");
        }
        long size = Files.size(file);
        long toZero = Math.min(size, (long) AppleAccountVaultCodec.MAX_CONTAINER_BYTES);
        if (toZero > 0L) {
            byte[] zeros = new byte[4096];
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                long remaining = toZero;
                while (remaining > 0L) {
                    int chunk = (int) Math.min((long) zeros.length, remaining);
                    ByteBuffer buf = ByteBuffer.wrap(zeros, 0, chunk);
                    while (buf.hasRemaining()) {
                        channel.write(buf);
                    }
                    remaining -= chunk;
                }
                channel.force(true);
            }
        }
        Files.deleteIfExists(file);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Failed to delete Apple account vault file");
        }
    }

    private static void syncParentIfPresent(Path parent) throws IOException {
        if (parent != null
                && !Files.isSymbolicLink(parent)
                && Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.syncDirectory(parent);
        }
    }

    private static void rethrowClearFailure(Throwable primary)
            throws GeneralSecurityException, IOException {
        if (primary instanceof GeneralSecurityException gse) {
            throw gse;
        }
        if (primary instanceof IOException ioe) {
            throw ioe;
        }
        if (primary instanceof RuntimeException re) {
            throw re;
        }
        if (primary instanceof Error err) {
            throw err;
        }
        throw new IOException("Apple account vault clear failed", primary);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static final class AndroidKeyStoreKeyProvider implements KeyProvider {
        @Override
        public SecretKey loadOrCreate() throws GeneralSecurityException, IOException {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            Key existing = ks.getKey(KEY_ALIAS, null);
            if (existing instanceof SecretKey secretKey) {
                return secretKey;
            }
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            return generator.generateKey();
        }

        @Override
        public SecretKey loadExistingOrNull() throws GeneralSecurityException, IOException {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            Key existing = ks.getKey(KEY_ALIAS, null);
            return existing instanceof SecretKey secretKey ? secretKey : null;
        }

        @Override
        public void deleteKey() throws GeneralSecurityException, IOException {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS);
            }
        }
    }
}
