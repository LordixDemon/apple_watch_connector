package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;

/**
 * Standalone regression runner (no JUnit) for {@link LinuxSecretStore#delete(String)} and
 * {@link DesktopAppleAccountVault}.
 */
public final class LinuxAppleAccountVaultTest {
    public static void main(String[] args) throws Exception {
        testLinuxSecretStoreDeleteContract();
        testDesktopAppleAccountVaultRoundTripTamperAndClear();
        testDesktopWatchAccountSyncControllerInJvmEnqueueAndQueueFullRejection();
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

    private static void testDesktopWatchAccountSyncControllerInJvmEnqueueAndQueueFullRejection()
            throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-account-sync-");
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            DesktopAppleAccountVault vault = new DesktopAppleAccountVault(store);
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(3);
            DesktopWatchAccountSyncController controller =
                    new DesktopWatchAccountSyncController(store, outbound);

            UUID pair = UUID.fromString("11111111-2222-4333-8444-555555555555");
            UUID epoch = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

            // Absent vault returns false cleanly
            assertFalse(controller.enqueuePushITunesStore(pair, epoch, UUID.randomUUID(), null, null, false),
                    "Absent vault must not enqueue");

            Map<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
            tokens.put(AppleAccountVaultCodec.TOKEN_PLT, new AppleAccountVaultCodec.TokenEntry(
                    "desktop-sync-plt".getBytes(StandardCharsets.UTF_8), 86400L, null));
            try (AppleAccountVaultCodec.VaultRecord record = new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_760_000_000_000L,
                    "WATCH_PROXIED",
                    "hsa2",
                    false,
                    "sync.desktop@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "ALT-DESKTOP-SYNC".getBytes(StandardCharsets.UTF_8),
                    "777888999".getBytes(StandardCharsets.UTF_8),
                    "desktop-sync-master".getBytes(StandardCharsets.UTF_8),
                    null, null, null,
                    "desktop-sync-pet".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null,
                    "desktop-sync-idms".getBytes(StandardCharsets.UTF_8),
                    null, null,
                    tokens)) {
                vault.save(record);
            } finally {
                for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                    e.destroy();
                }
            }

            UUID reqItunes = UUID.randomUUID();
            UUID reqApple = UUID.randomUUID();
            UUID reqDelete = UUID.randomUUID();
            UUID reqOverflow = UUID.randomUUID();

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertTrue(controller.enqueuePushITunesStore(pair, epoch, reqItunes, null, null, false),
                    "iTunesStore push must enqueue");
            assertTrue(controller.enqueuePushAppleAccount(pair, epoch, reqApple, null, false),
                    "AppleAccount push must enqueue");
            assertTrue(controller.enqueueDeleteAccount(
                    pair, epoch, reqDelete, WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, null),
                    "Delete account must enqueue");
            // 4th offer overflows 3-slot queue -> returns false and emits REJECTED without leaking secrets
            assertFalse(controller.enqueuePushAppleAccount(pair, epoch, reqOverflow, null, false),
                    "Overflow enqueue must return false");

            ProtocolHost.OutboundAppMessage m1 = outbound.remove();
            ProtocolHost.OutboundAppMessage m2 = outbound.remove();
            ProtocolHost.OutboundAppMessage m3 = outbound.remove();
            try {
                assertEquals(IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, m1.topic);
                assertEquals(WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE, m1.accountSync.operation());
                assertEquals(reqItunes, m1.accountSync.requestId());
                assertEquals("desktop-sync-pet",
                        new String(m1.accountSync.petOrPasswordUtf8(), StandardCharsets.UTF_8));

                assertEquals(WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT, m2.accountSync.operation());
                assertEquals(reqApple, m2.accountSync.requestId());
                assertEquals("desktop-sync-plt",
                        new String(m2.accountSync.pltUtf8(), StandardCharsets.UTF_8));
                assertEquals("desktop-sync-idms",
                        new String(m2.accountSync.idmsDataUtf8(), StandardCharsets.UTF_8));

                assertEquals(WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT, m3.accountSync.operation());
                assertEquals(reqDelete, m3.accountSync.requestId());
            } finally {
                m1.destroy();
                m2.destroy();
                m3.destroy();
            }

            // Prompt response & cancel enqueue cleanly
            UUID promptIdn = UUID.randomUUID();
            assertTrue(controller.enqueuePromptResponse(
                    pair, epoch, UUID.randomUUID(), promptIdn,
                    "prompt-secret-desktop".getBytes(StandardCharsets.UTF_8)),
                    "Prompt response must enqueue");
            assertTrue(controller.enqueuePromptCancel(pair, epoch, UUID.randomUUID(), promptIdn),
                    "Prompt cancel must enqueue");
            while (!outbound.isEmpty()) {
                outbound.remove().destroy();
            }

            String stdout = captured.toString(StandardCharsets.UTF_8);
            boolean sawRejected = false;
            for (String line : stdout.split("\\R")) {
                if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                    byte[] frame = BridgeBase64.decode(
                            line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                    BridgeCommandCodec.Status st = BridgeCommandCodec.decodeStatus(frame);
                    if (reqOverflow.equals(st.id()) && st.stage() == BridgeCommandCodec.Stage.REJECTED) {
                        sawRejected = true;
                    }
                }
            }
            assertTrue(sawRejected, "Overflow enqueue must publish REJECTED command status");
            for (String secret : new String[]{
                    "sync.desktop@icloud.test", "desktop-sync-pet", "desktop-sync-plt",
                    "desktop-sync-idms", "prompt-secret-desktop"}) {
                assertNotContains(stdout, secret, "Secret leaked on desktop controller stdout: " + secret);
            }
        } finally {
            System.setOut(savedOut);
            deleteRecursively(dir);
        }
    }
}
