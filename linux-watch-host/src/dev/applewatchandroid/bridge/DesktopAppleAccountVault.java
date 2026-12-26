package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Shared desktop (Linux and Windows) sealed persistence for {@link AppleAccountVaultCodec.VaultRecord}.
 *
 * <p>Delegates encryption-at-rest to {@link DesktopSecretStore} ({@link LinuxSecretStore} AES-GCM
 * with owner-only key file on Linux, {@link WindowsSecretStore} per-user DPAPI on Windows) under
 * record name {@value #RECORD_NAME}, wiping plaintext binary plist buffers unconditionally in
 * {@code finally}.</p>
 */
final class DesktopAppleAccountVault {
    static final String RECORD_NAME = "apple-account.sealed";

    private final DesktopSecretStore store;

    DesktopAppleAccountVault(DesktopSecretStore store) {
        if (store == null) {
            throw new IllegalArgumentException("DesktopSecretStore is required");
        }
        this.store = store;
    }

    void save(AppleAccountVaultCodec.VaultRecord record) throws Exception {
        if (record == null || record.isDestroyed()) {
            throw new IllegalArgumentException("VaultRecord is absent or destroyed");
        }
        byte[] plaintext = AppleAccountVaultCodec.encodePlaintext(record);
        try {
            store.store(RECORD_NAME, plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    AppleAccountVaultCodec.VaultRecord load() throws Exception {
        if (!store.contains(RECORD_NAME)) {
            return null;
        }
        byte[] plaintext = store.load(RECORD_NAME);
        try {
            return AppleAccountVaultCodec.decodePlaintext(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    AppleAccountVaultCodec.SanitizedStatus loadSanitizedStatus() throws Exception {
        try (AppleAccountVaultCodec.VaultRecord record = load()) {
            return record == null
                    ? AppleAccountVaultCodec.SanitizedStatus.signedOut()
                    : record.sanitizedStatus();
        }
    }

    boolean clear() throws Exception {
        return store.delete(RECORD_NAME);
    }
}
