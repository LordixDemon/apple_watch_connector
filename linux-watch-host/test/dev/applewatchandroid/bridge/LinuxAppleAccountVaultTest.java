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
        testDesktopAppleAccountAuthControllerTlvAndSequencedSignOut();
        testDesktopAuthMaterialHappyPathReturnsNonDestroyedCopies();
        testDesktopPrivateLanAnisetteUrlEmitsInvalidAnisetteUrlError();
        testDesktopDiagnosticLoggerEmitsSanitizedFetchAppTokensFailure();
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
            tokens.put(AppleAccountVaultCodec.TOKEN_IDMSDATA, new AppleAccountVaultCodec.TokenEntry(
                    "desktop-idms-token".getBytes(StandardCharsets.UTF_8), Long.valueOf(3600L), null));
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
            tokens.put(AppleAccountVaultCodec.TOKEN_IDMSDATA, new AppleAccountVaultCodec.TokenEntry(
                    "desktop-sync-idms".getBytes(StandardCharsets.UTF_8), 3600L, null));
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

    private static void testDesktopAppleAccountAuthControllerTlvAndSequencedSignOut() throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-account-auth-ctrl-");
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            DesktopAppleAccountVault vault = new DesktopAppleAccountVault(store);
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(8);
            UUID pair = UUID.fromString("11111111-2222-4333-8444-555555555555");
            UUID epoch = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

            // Seed signed-in vault record.
            Map<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
            tokens.put(AppleAccountVaultCodec.TOKEN_PET, new AppleAccountVaultCodec.TokenEntry(
                    "ctrl-pet-secret".getBytes(StandardCharsets.UTF_8), 600L, null));
            try (AppleAccountVaultCodec.VaultRecord rec = new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_765_000_000_000L,
                    "WATCH_DIRECT",
                    "hsa2",
                    false,
                    "ctrl.desktop@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "ALT-CTRL-1".getBytes(StandardCharsets.UTF_8),
                    "99887766".getBytes(StandardCharsets.UTF_8),
                    "ctrl-master".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null, null, null, null, null,
                    "CTRL-DEV-UUID".getBytes(StandardCharsets.UTF_8),
                    null,
                    tokens)) {
                vault.save(rec);
            } finally {
                for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                    e.destroy();
                }
            }

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            try (DesktopAppleAccountAuthController ctrl =
                         new DesktopAppleAccountAuthController(store, outbound)) {
                ctrl.onPairObserved(pair);
                ctrl.onTransportReady(epoch);
                ctrl.onWatchAccountsObserved(new WatchAccountsInfoCodec.Snapshot(
                        WatchAccountsInfoCodec.VERSION,
                        pair,
                        epoch,
                        1L,
                        1_765_000_001_000L,
                        java.util.List.of(
                                new WatchAccountsInfoCodec.AccountSummary(
                                        WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                                        true, false, false, true, true, true, true),
                                new WatchAccountsInfoCodec.AccountSummary(
                                        WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                                        true, true, false, true, true, true, true)),
                        true,
                        1_765_000_001_000L,
                        true,
                        1_765_000_001_000L,
                        1_765_000_061_000L,
                        null));

                // GET_STATUS via AWA1 TLV loads vault and emits BRIDGE_APPLE_ACCOUNT_V1: SIGNED_IN.
                sendTlv(ctrl, new DesktopAppleAccountIpcCodec.Command(
                        DesktopAppleAccountIpcCodec.Action.GET_STATUS,
                        null, null, null, null, null, null, false, false, null, null, null, null, null));
                waitForOutput(captured, "\"phase\":\"SIGNED_IN\"", 5_000L);
                assertTrue(captured.toString(StandardCharsets.UTF_8).contains("\"hasPet\":true"),
                        "Expected hasPet=true from TOKEN_PET in emitted status");

                // CANCEL_SIGN_IN via AWA1 TLV is accepted cleanly.
                sendTlv(ctrl, new DesktopAppleAccountIpcCodec.Command(
                        DesktopAppleAccountIpcCodec.Action.CANCEL_SIGN_IN,
                        null, null, null, null, null, null, false, false, null, null, null, null, null));
                waitForOutput(captured, "\"phase\":\"IDLE\"", 5_000L);

                // SIGN_OUT(removeFromWatch = true) clears vault AND sequences delete #1 (iTunesStore),
                // gating delete #2 (AppleAccount) strictly on revision > preSendRevision && state != SYNCING!
                sendTlv(ctrl, new DesktopAppleAccountIpcCodec.Command(
                        DesktopAppleAccountIpcCodec.Action.SIGN_OUT,
                        null, null, null, null, null, null, true, false, null, null, null, null, null));

                ProtocolHost.OutboundAppMessage del1 = outbound.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(del1, "First sequenced delete must enqueue");
                try {
                    assertEquals(WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT, del1.accountSync.operation());
                    assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, del1.accountSync.accountType());
                } finally {
                    del1.destroy();
                }

                // A SYNCING update with higher revision must NOT release delete #2!
                ctrl.onWatchAccountSyncObserved(new WatchAccountSyncCodec.SyncSnapshot(
                        WatchAccountSyncCodec.VERSION, pair, epoch, 1L, 1_765_000_002_000L,
                        WatchAccountSyncCodec.SyncState.SYNCING, "DELETE_ACCOUNT",
                        WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, "deleted",
                        null, null, null, null, null, null, 0L, false));
                assertNull(outbound.poll(150, java.util.concurrent.TimeUnit.MILLISECONDS),
                        "Second delete must wait while state is SYNCING");

                // Terminal SYNCED update with revision > preSendRevision releases delete #2!
                ctrl.onWatchAccountSyncObserved(new WatchAccountSyncCodec.SyncSnapshot(
                        WatchAccountSyncCodec.VERSION, pair, epoch, 2L, 1_765_000_003_000L,
                        WatchAccountSyncCodec.SyncState.SYNCED, "DELETE_ACCOUNT",
                        WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, "deleted",
                        Boolean.TRUE, null, null, null, null, null, 0L, false));
                ProtocolHost.OutboundAppMessage del2 = outbound.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(del2, "Second sequenced delete must enqueue after terminal reply");
                try {
                    assertEquals(WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT, del2.accountSync.operation());
                    assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT, del2.accountSync.accountType());
                } finally {
                    del2.destroy();
                }

                // Persistent vault must be cleared!
                long clearDeadline = System.currentTimeMillis() + 5_000L;
                while (vault.load() != null && System.currentTimeMillis() < clearDeadline) {
                    Thread.sleep(10L);
                }
                assertNull(vault.load(), "Persistent vault must be cleared on signOut");
            }
            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertNotContains(stdout, "ctrl.desktop@icloud.test", "Email leaked on auth controller stdout");
            assertNotContains(stdout, "ctrl-pet-secret", "PET leaked on auth controller stdout");
        } finally {
            System.setOut(savedOut);
            deleteRecursively(dir);
        }
    }

    private static void testDesktopAuthMaterialHappyPathReturnsNonDestroyedCopies() throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-auth-material-");
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(8);
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            UUID pair = UUID.fromString("11111111-2222-4333-8444-555555555555");
            UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
            long highBitRinfo = 0x8000_0000_0000_0077L;

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            try (DesktopAppleAccountAuthController ctrl =
                         new DesktopAppleAccountAuthController(store, outbound)) {
                ctrl.onPairObserved(pair);
                ctrl.onTransportReady(epoch);
                ctrl.onWatchAccountsObserved(new WatchAccountsInfoCodec.Snapshot(
                        WatchAccountsInfoCodec.VERSION, pair, epoch, 1L, 1_765_000_001_000L,
                        java.util.List.of(), true, 1_765_000_001_000L,
                        true, 1_765_000_001_000L, 1_765_000_061_000L, null));

                // Responder thread answers 2 COMMAND_FETCH_AUTH_MATERIAL requests via onAuthMaterial(...).
                Thread responder = new Thread(() -> {
                    for (int i = 0; i < 2; i++) {
                        try {
                            ProtocolHost.OutboundAppMessage msg =
                                    outbound.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                            if (msg == null || msg.request == null) {
                                return;
                            }
                            UUID reqId = msg.request.id();
                            msg.destroy();
                            WatchAccountsInfoCodec.WatchAkDevice dev = new WatchAccountsInfoCodec.WatchAkDevice(
                                    "DESKTOP-UDID-99".getBytes(StandardCharsets.UTF_8),
                                    "DESKTOP-PROV-99".getBytes(StandardCharsets.UTF_8),
                                    "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                                    "11:22:33:44:55:66".getBytes(StandardCharsets.UTF_8),
                                    "MLB-DESKTOP-99".getBytes(StandardCharsets.UTF_8),
                                    "MREX3LL/A".getBytes(StandardCharsets.UTF_8),
                                    "1", "2", "en_US", 3L, 4L, 5L, 2L);
                            WatchAnisetteCodec.AnisetteData anis = new WatchAnisetteCodec.AnisetteData(
                                    "DESKTOP-MID-99".getBytes(StandardCharsets.UTF_8),
                                    "DESKTOP-OTP-99".getBytes(StandardCharsets.UTF_8),
                                    highBitRinfo);
                            ctrl.onAuthMaterial(reqId, true, null, dev, anis);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }, "test-auth-material-responder");
                responder.setDaemon(true);
                responder.start();

                try (WatchAccountsInfoCodec.WatchAkDevice dev = ctrl.fetchWatchAkDevice(5_000L)) {
                    assertNotNull(dev, "fetchWatchAkDevice must return WatchAkDevice");
                    assertFalse(dev.isDestroyed(), "Returned WatchAkDevice must NOT be destroyed");
                    assertEquals("DESKTOP-UDID-99",
                            new String(dev.uniqueDeviceIdentifierUtf8(), StandardCharsets.UTF_8));
                    assertEquals("MLB-DESKTOP-99",
                            new String(dev.mlbSerialNumberUtf8(), StandardCharsets.UTF_8));
                    assertEquals("11:22:33:44:55:66",
                            new String(dev.romAddressUtf8(), StandardCharsets.UTF_8));
                    assertEquals("en_US", dev.localeIdentifier());
                    assertEquals(Long.valueOf(2L), dev.linkType());
                }

                try (WatchAnisetteCodec.AnisetteData anis = ctrl.fetchFreshWatchAnisette(5_000L)) {
                    assertNotNull(anis, "fetchFreshWatchAnisette must return AnisetteData");
                    assertFalse(anis.isDestroyed(), "Returned AnisetteData must NOT be destroyed");
                    assertEquals("DESKTOP-MID-99",
                            new String(anis.machineIdUtf8(), StandardCharsets.UTF_8));
                    assertEquals("DESKTOP-OTP-99",
                            new String(anis.oneTimePasswordUtf8(), StandardCharsets.UTF_8));
                    assertEquals(highBitRinfo, anis.routingInfo());
                }

                responder.join(5_000L);
            }
            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertNotContains(stdout, "DESKTOP-UDID-99", "Watch UDID leaked on stdout");
            assertNotContains(stdout, "DESKTOP-MID-99", "Anisette MID leaked on stdout");
            assertNotContains(stdout, "DESKTOP-OTP-99", "Anisette OTP leaked on stdout");
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) {
                rem.destroy();
            }
            deleteRecursively(dir);
        }
    }

    private static void testDesktopPrivateLanAnisetteUrlEmitsInvalidAnisetteUrlError() throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-lan-url-err-");
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            try (DesktopAppleAccountAuthController ctrl = new DesktopAppleAccountAuthController(store)) {
                sendTlv(ctrl, new DesktopAppleAccountIpcCodec.Command(
                        DesktopAppleAccountIpcCodec.Action.BEGIN_SIGN_IN,
                        "lan.test@icloud.test".getBytes(StandardCharsets.UTF_8),
                        "LanTestPass!2026".getBytes(StandardCharsets.UTF_8),
                        "companion_proxied",
                        "https://192.168.1.10:6969".getBytes(StandardCharsets.UTF_8),
                        null, null, false, false, null, null, null, null, null));
                waitForOutput(captured, "\"errorCode\":\"INVALID_ANISETTE_URL\"", 5_000L);
                String stdout = captured.toString(StandardCharsets.UTF_8);
                assertTrue(stdout.contains(AppleAccountAuthStatusCodec.BRIDGE_PREFIX),
                        "Expected BRIDGE_APPLE_ACCOUNT_V1: status line");
                assertTrue(stdout.contains("\"phase\":\"ERROR\""),
                        "Expected ERROR phase for rejected private LAN URL");
                assertNotContains(stdout, "lan.test@icloud.test", "Email leaked on rejected sign-in");
                assertNotContains(stdout, "LanTestPass!2026", "Password leaked on rejected sign-in");
                assertNotContains(stdout, "192.168.1.10", "Companion URL leaked on rejected sign-in");
            }
        } finally {
            System.setOut(savedOut);
            deleteRecursively(dir);
        }
    }

    private static void testDesktopDiagnosticLoggerEmitsSanitizedFetchAppTokensFailure() throws Exception {
        Path dir = Files.createTempDirectory("watch-desktop-diag-log-");
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            LinuxSecretStore store = new LinuxSecretStore(dir);
            String secretEmail = "diag.desktop.secret@icloud.test";
            String secretPass = "DiagDesktopSecret!2026";
            byte[] certHash = DurableFileIo.newSha256().digest("desktop-diag-cert".getBytes(StandardCharsets.US_ASCII));
            byte[] sk = new byte[32];
            Arrays.fill(sk, (byte) 0x51);
            byte[] salt = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
            byte[] derived = AppleGsaSrpClient.derivePasswordKey(
                    secretPass.toCharArray(), AppleGsaSrpClient.PROTOCOL_S2K, salt, 1000, false);
            java.security.MessageDigest mdInner = DurableFileIo.newSha256();
            mdInner.update((byte) ':');
            mdInner.update(derived);
            java.security.MessageDigest mdX = DurableFileIo.newSha256();
            mdX.update(salt);
            mdX.update(mdInner.digest());
            java.math.BigInteger x = new java.math.BigInteger(1, mdX.digest());
            java.math.BigInteger v = AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N);
            java.math.BigInteger b = java.math.BigInteger.valueOf(1337);
            java.math.BigInteger bigB = AppleGsaSrpClient.multiplierK().multiply(v)
                    .add(AppleGsaSrpClient.G.modPow(b, AppleGsaSrpClient.N))
                    .mod(AppleGsaSrpClient.N);
            byte[][] lastA2k = new byte[1][];

            AppleGsaHttpClient.HttpTransport mockTransport = request -> {
                String path = request.uri().getPath();
                if (path.startsWith("/grandslam/GsService2/lookup/v2")) {
                    byte[] bag = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("urls", Map.of(
                                    "gsService", Map.of("url", "https://gsa.apple.com/grandslam/GsService2"))),
                            16 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bag, certHash);
                }
                if ("/v1".equals(path)) {
                    byte[] anisJson = ("{\"X-Apple-I-MD\":\"DESKTOP-MID-DIAG\","
                            + "\"X-Apple-I-MD-M\":\"DESKTOP-OTP-DIAG\","
                            + "\"X-Apple-I-MD-RINFO\":\"17106176\"}").getBytes(StandardCharsets.UTF_8);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), anisJson, certHash);
                }
                if ("/grandslam/GsService2".equals(path)) {
                    Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                            request.body(), 64 * 1024, 16, 1024);
                    Map<?, ?> req = (Map<?, ?>) root.get("Request");
                    String op = (String) req.get("o");
                    if ("init".equals(op)) {
                        lastA2k[0] = (byte[]) req.get("A2k");
                        byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of(
                                        "Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)),
                                        "sp", "s2k",
                                        "s", salt,
                                        "i", Long.valueOf(1000L),
                                        "B", AppleGsaSrpClient.pad256(bigB),
                                        "c", "cookie-1")),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, certHash);
                    }
                    if ("complete".equals(op)) {
                        try {
                            byte[] padA = AppleGsaSrpClient.pad256(new java.math.BigInteger(1, lastA2k[0]));
                            byte[] padB = AppleGsaSrpClient.pad256(bigB);
                            java.security.MessageDigest mdU = DurableFileIo.newSha256();
                            mdU.update(padA);
                            mdU.update(padB);
                            java.math.BigInteger u = new java.math.BigInteger(1, mdU.digest());
                            java.math.BigInteger s = new java.math.BigInteger(1, lastA2k[0])
                                    .multiply(v.modPow(u, AppleGsaSrpClient.N))
                                    .mod(AppleGsaSrpClient.N)
                                    .modPow(b, AppleGsaSrpClient.N);
                            byte[] sessionK = DurableFileIo.newSha256().digest(AppleGsaSrpClient.pad256(s));
                            byte[] m1 = (byte[]) req.get("M1");
                            java.security.MessageDigest mdM2 = DurableFileIo.newSha256();
                            mdM2.update(padA);
                            mdM2.update(m1);
                            mdM2.update(sessionK);
                            byte[] m2 = mdM2.digest();
                            byte[] spdPlain = BoundedXmlPlistParser.encodeXmlPlist(
                                    Map.of("adsid", "001234-DIAG",
                                            "dsid", "987654321",
                                            "GsIdmsToken", "gs-master-diag",
                                            "sk", sk,
                                            "c", "cookie-1"),
                                    16 * 1024, 8, 128);
                            byte[] spd = AppleGsaSrpClient.encryptSpdForTest(sessionK, spdPlain);
                            byte[] np = AppleGsaSrpClient.computeNegotiationProofForTest(
                                    sessionK, java.util.List.of("s2k", "s2k_fo"), false, "s2k", spd, certHash);
                            byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                                    Map.of("Response", Map.of(
                                            "Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)),
                                            "M2", m2,
                                            "np", np,
                                            "spd", spd)),
                                    32 * 1024, 8, 128);
                            return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, certHash);
                        } catch (java.security.GeneralSecurityException gse) {
                            throw new IOException(gse);
                        }
                    }
                    if ("apptokens".equals(op)) {
                        byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of("Status", Map.of(
                                        "ec", Long.valueOf(-22421L),
                                        "hsc", Long.valueOf(401L)))),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, certHash);
                    }
                }
                throw new IOException("Unexpected mock path: " + path);
            };

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            // 3-arg constructor must wire defaultDiagnosticLog -> ProtocolHost.log("APPLE ACCOUNT AUTH: ...")
            try (DesktopAppleAccountAuthController ctrl =
                         new DesktopAppleAccountAuthController(store, null, mockTransport)) {
                sendTlv(ctrl, new DesktopAppleAccountIpcCodec.Command(
                        DesktopAppleAccountIpcCodec.Action.BEGIN_SIGN_IN,
                        secretEmail.getBytes(StandardCharsets.UTF_8),
                        secretPass.getBytes(StandardCharsets.UTF_8),
                        "companion_proxied",
                        "https://anisette.example.org/v1".getBytes(StandardCharsets.UTF_8),
                        null, null, false, false, null, null, null, null, null));
                waitForOutput(captured, "\"phase\":\"SIGNED_IN\"", 5_000L);
            }

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue(
                    stdout.contains("APPLE ACCOUNT AUTH: stage=fetchAppTokens")
                            && stdout.contains("token=com.apple.gs.idms.pet")
                            && stdout.contains("values logged=false."),
                    "Expected sanitized APPLE ACCOUNT AUTH diagnostic line for fetchAppTokens");
            assertNotContains(stdout, secretEmail, "Email must never leak in diagnostic log");
            assertNotContains(stdout, secretPass, "Password must never leak in diagnostic log");
            assertNotContains(stdout, "gs-master-diag", "Master token must never leak in diagnostic log");
            assertNotContains(stdout, "001234-DIAG", "altDSID must never leak in diagnostic log");
        } finally {
            System.setOut(savedOut);
            deleteRecursively(dir);
        }
    }

    private static void sendTlv(
            DesktopAppleAccountAuthController ctrl, DesktopAppleAccountIpcCodec.Command cmd) {
        try (cmd) {
            byte[] frame = DesktopAppleAccountIpcCodec.encode(cmd);
            try {
                ctrl.handlePrivateAccountLine(BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            } finally {
                Arrays.fill(frame, (byte) 0);
            }
        }
    }

    private static void waitForOutput(ByteArrayOutputStream captured, String needle, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (captured.toString(StandardCharsets.UTF_8).contains(needle)) {
                return;
            }
            Thread.sleep(10L);
        }
        throw new AssertionError("Timed out awaiting output containing " + needle + "; got="
                + captured.toString(StandardCharsets.UTF_8));
    }
}
