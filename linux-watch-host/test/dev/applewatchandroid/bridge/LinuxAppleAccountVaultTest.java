package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;

/**
 * Standalone regression runner (no JUnit) for {@link LinuxSecretStore#delete(String)} and
 * {@link DesktopAppleAccountVault}.
 */
public final class LinuxAppleAccountVaultTest {
    public static void main(String[] args) throws Exception {
        testLinuxSecretStoreDeleteContract();
        testDesktopAppleAccountVaultRoundTripTamperAndClear();
        System.out.println("Linux Apple account vault: PASS");
    }

    private static void testLinuxSecretStoreDeleteContract() throws Exception {
        Path dir = Files.createTempDirectory("watch-secret-delete-test-");
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);

            // Idempotent delete on absent file returns false.
            assertFalse(store.delete("apple-account.sealed"), "Deleting absent record must return false");

            // Invalid / null / traversal names rejected.
            assertThrows(IllegalArgumentException.class, () -> store.delete(null), "Null name must fail");
            assertThrows(IllegalArgumentException.class, () -> store.delete("../escape.sealed"),
                    "Traversal name must fail");
            assertThrows(IllegalArgumentException.class, () -> store.delete("BadName.sealed"),
                    "Uppercase name must fail");

            // Regular file delete zeroes & unlinks and returns true; second delete returns false.
            byte[] payload = "secret-bytes-12345".getBytes(StandardCharsets.UTF_8);
            store.store("apple-account.sealed", payload);
            assertTrue(store.contains("apple-account.sealed"), "Stored record must exist");
            assertTrue(store.delete("apple-account.sealed"), "Delete of existing record must return true");
            assertFalse(store.contains("apple-account.sealed"), "Deleted record must not exist");
            assertFalse(Files.exists(dir.resolve("apple-account.sealed"), LinkOption.NOFOLLOW_LINKS),
                    "Deleted file must be unlinked");
            assertFalse(store.delete("apple-account.sealed"), "Second delete must return false");

            // Symlink rejection leaves symlink target intact.
            Path externalTarget = dir.resolve("external-target.txt");
            Files.write(externalTarget, "preserve-me".getBytes(StandardCharsets.UTF_8));
            Path symlinkRecord = dir.resolve("symlink-test.sealed");
            Files.createSymbolicLink(symlinkRecord, externalTarget);
            assertThrows(IOException.class, () -> store.delete("symlink-test.sealed"),
                    "Symlink delete must fail closed");
            assertEquals("preserve-me",
                    new String(Files.readAllBytes(externalTarget), StandardCharsets.UTF_8),
                    "Symlink target must remain untouched");
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void testDesktopAppleAccountVaultRoundTripTamperAndClear() throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-account-vault-");
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            DesktopAppleAccountVault vault = new DesktopAppleAccountVault(store);

            assertNull(vault.load(), "Absent vault must load as null");
            assertFalse(vault.loadSanitizedStatus().signedIn(), "Absent vault status must be signed out");
            assertFalse(vault.clear(), "Clearing absent vault must return false");

            byte[] sk = new byte[32];
            Arrays.fill(sk, (byte) 0x4E);
            Map<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
            tokens.put(AppleAccountVaultCodec.TOKEN_PLT, new AppleAccountVaultCodec.TokenEntry(
                    "desktop-plt".getBytes(StandardCharsets.UTF_8), Long.valueOf(86400L), null));
            tokens.put(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH, new AppleAccountVaultCodec.TokenEntry(
                    "desktop-pb".getBytes(StandardCharsets.UTF_8), Long.valueOf(3600L), null));

            try (AppleAccountVaultCodec.VaultRecord record = new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_760_000_000_000L,
                    "COMPANION_PROXIED",
                    "hsa2",
                    false,
                    "desktop@example.com".getBytes(StandardCharsets.UTF_8),
                    "001-DESKTOP-ADSID".getBytes(StandardCharsets.UTF_8),
                    "555444333".getBytes(StandardCharsets.UTF_8),
                    "desktop-master-token".getBytes(StandardCharsets.UTF_8),
                    sk,
                    null,
                    new byte[]{0x01, 0x02, 0x03},
                    "desktop-pet".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null,
                    "desktop-idms".getBytes(StandardCharsets.UTF_8),
                    "DESKTOP-UUID".getBytes(StandardCharsets.UTF_8),
                    "https://anisette.example.org/v1".getBytes(StandardCharsets.UTF_8),
                    tokens)) {
                vault.save(record);
            } finally {
                for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                    e.destroy();
                }
            }

            // Re-open with a fresh LinuxSecretStore instance to verify disk persistence.
            DesktopAppleAccountVault reopened = new DesktopAppleAccountVault(new LinuxSecretStore(dir));
            try (AppleAccountVaultCodec.VaultRecord loaded = reopened.load()) {
                assertNotNull(loaded, "Persisted vault must load");
                assertEquals("desktop@example.com", new String(loaded.appleIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("001-DESKTOP-ADSID", new String(loaded.altDsidUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(sk, loaded.sessionKeySk());
                assertFalse(loaded.sessionCookieIsString(), "Binary cookie flag must round-trip");
                assertArrayEquals(new byte[]{0x01, 0x02, 0x03}, loaded.sessionCookieC());
            }

            AppleAccountVaultCodec.SanitizedStatus status = reopened.loadSanitizedStatus();
            assertTrue(status.signedIn(), "Status must report signedIn");
            assertTrue(status.hasPet(), "Status must report PET");
            assertTrue(status.hasPlt(), "Status must report PLT");
            assertTrue(status.hasIdmsData(), "Status must report idmsdata");
            assertTrue(status.hasPassbookAuth(), "Status must report Passbook auth");
            assertNotContains(status.toString(), "desktop@example.com", "Status must not leak email");
            assertNotContains(status.toString(), "desktop-pet", "Status must not leak PET");

            // Tampering sealed file must fail closed on load.
            Path sealedPath = dir.resolve(DesktopAppleAccountVault.RECORD_NAME);
            byte[] raw = Files.readAllBytes(sealedPath);
            raw[raw.length - 1] ^= 1;
            Files.write(sealedPath, raw);
            assertThrowsAny(reopened::load, "Tampered sealed vault must fail closed");

            // Clear zeroes and deletes the sealed file idempotently.
            assertTrue(reopened.clear(), "Clear must return true when vault existed");
            assertFalse(reopened.clear(), "Second clear must return false");
            assertNull(reopened.load(), "Vault must be null after clear");
        } finally {
            deleteRecursively(dir);
        }
    }
}
