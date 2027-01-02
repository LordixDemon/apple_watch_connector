package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/**
 * Comprehensive Phase A4 `:core` tests covering:
 * - {@link WatchAnisetteMaterialIpcCodec} (including uint64 routingInfo >= 2^63 via 0x13 Long and 0x14 BigInteger)
 * - {@link DesktopAppleAccountIpcCodec} ({@code AWA1} binary TLV across all 12 actions)
 * - {@link AppleAccountAuthStatusCodec} (normalization, clamping, zero-PII enforcement)
 * - {@link AppleAccountAuthCoordinator} (WATCH_DIRECT + HSA2 + -21669 retry + SMS fallback +
 *   per-token isolated apptokens with TOKEN_PET -> hasPet=true + mid-flight cancelSignIn generation
 *   guard + signOut + onPairingForgottenSync + COMPANION_PROXIED offline & mid-2FA disconnect
 *   resilience + corrupted vault recovery + fail-closed validation)
 * - {@link OperationalCommandPolicy} allowlisting {@code REQUEST_WATCH_AUTH_MATERIAL}.
 */
public final class AppleAccountPhaseA4CoreTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID REQ = UUID.fromString("99999999-8888-4777-8666-555555555555");

    // -------------------------------------------------------------------------
    // 1. WatchAnisetteMaterialIpcCodec
    // -------------------------------------------------------------------------

    @Test
    public void watchAnisetteMaterialCodecRoundTripsWideRoutingInfoAndWipes() throws Exception {
        // routingInfo >= 2^63 (high bit set, negative as signed Java long, unsigned = 0x800000000000002AL)
        long highBitRinfo = 0x8000_0000_0000_002AL;
        WatchAccountsInfoCodec.WatchAkDevice dev = new WatchAccountsInfoCodec.WatchAkDevice(
                "UDID-WATCH-1".getBytes(StandardCharsets.UTF_8),
                "PROV-WATCH-1".getBytes(StandardCharsets.UTF_8),
                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                "AA:BB:CC:DD:EE:FF".getBytes(StandardCharsets.UTF_8),
                "MLB1234567890".getBytes(StandardCharsets.UTF_8),
                "MREX3LL/A".getBytes(StandardCharsets.UTF_8),
                "1", "2", "en_US", 3L, 4L, 5L, 2L);
        WatchAnisetteCodec.AnisetteData anisette = new WatchAnisetteCodec.AnisetteData(
                "MID-WATCH-SECRET".getBytes(StandardCharsets.UTF_8),
                "OTP-WATCH-SECRET".getBytes(StandardCharsets.UTF_8),
                highBitRinfo);

        byte[] encoded;
        try (WatchAnisetteMaterialIpcCodec.Material mat =
                     WatchAnisetteMaterialIpcCodec.Material.success(PAIR, EPOCH, REQ, dev, anisette)) {
            assertEquals("WatchAnisetteMaterial[values withheld]", mat.toString());
            encoded = WatchAnisetteMaterialIpcCodec.encode(mat);
        } finally {
            dev.destroy();
            anisette.destroy();
        }

        try (WatchAnisetteMaterialIpcCodec.Material decoded = WatchAnisetteMaterialIpcCodec.decode(encoded)) {
            assertTrue(decoded.ok());
            assertNull(decoded.errorCode());
            assertEquals(PAIR, decoded.pair());
            assertEquals(EPOCH, decoded.epoch());
            assertEquals(REQ, decoded.requestId());
            try (WatchAccountsInfoCodec.WatchAkDevice d = decoded.copyWatchDevice();
                 WatchAnisetteCodec.AnisetteData a = decoded.copyAnisette()) {
                assertNotNull(d);
                assertNotNull(a);
                assertEquals("UDID-WATCH-1", new String(d.uniqueDeviceIdentifierUtf8(), StandardCharsets.UTF_8));
                assertEquals("en_US", d.localeIdentifier());
                assertEquals(Long.valueOf(2L), d.linkType());
                assertEquals("MID-WATCH-SECRET", new String(a.machineIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("OTP-WATCH-SECRET", new String(a.oneTimePasswordUtf8(), StandardCharsets.UTF_8));
                assertEquals(highBitRinfo, a.routingInfo());
                assertEquals(Long.toUnsignedString(highBitRinfo), a.routingInfoUnsignedString());
            }
            decoded.destroy();
            assertTrue(decoded.isDestroyed());
            assertNull(decoded.copyWatchDevice());
            assertNull(decoded.copyAnisette());
        }

        // Verify decoder ALSO accepts 16-byte 0x14 CFBinaryPList wide integer (BigInteger >= 2^63).
        byte[] wideFrame = buildWideIntAnisetteMaterialBplist(
                BigInteger.ONE.shiftLeft(63).add(BigInteger.valueOf(77)));
        try (WatchAnisetteMaterialIpcCodec.Material wideDecoded = WatchAnisetteMaterialIpcCodec.decode(wideFrame)) {
            try (WatchAnisetteCodec.AnisetteData a = wideDecoded.copyAnisette()) {
                assertNotNull(a);
                assertEquals(0x8000_0000_0000_004DL, a.routingInfo());
            }
        }

        // Out-of-range uint64 (> 2^64 - 1) and negative BigInteger must be rejected.
        byte[] overflowFrame = buildWideIntAnisetteMaterialBplist(BigInteger.ONE.shiftLeft(64));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAnisetteMaterialIpcCodec.decode(overflowFrame));

        // Failure envelope round-trip & malformed rejection.
        try (WatchAnisetteMaterialIpcCodec.Material failMat =
                     WatchAnisetteMaterialIpcCodec.Material.failure(PAIR, EPOCH, REQ, "ANISETTE_TIMEOUT")) {
            byte[] failBytes = WatchAnisetteMaterialIpcCodec.encode(failMat);
            try (WatchAnisetteMaterialIpcCodec.Material decodedFail =
                         WatchAnisetteMaterialIpcCodec.decode(failBytes)) {
                assertFalse(decodedFail.ok());
                assertEquals("ANISETTE_TIMEOUT", decodedFail.errorCode());
                assertNull(decodedFail.copyWatchDevice());
                assertNull(decodedFail.copyAnisette());
            }
        }

        // Unexpected field in root rejected.
        byte[] badExtra = AppleBinaryPropertyList.encode(Map.of(
                "v", 1L, "pair", PAIR.toString(), "epoch", EPOCH.toString(),
                "requestId", REQ.toString(), "ok", false, "evil", "nope"));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAnisetteMaterialIpcCodec.decode(badExtra));
    }

    // -------------------------------------------------------------------------
    // 2. DesktopAppleAccountIpcCodec (AWA1 Binary TLV)
    // -------------------------------------------------------------------------

    @Test
    public void desktopAppleAccountTlvRoundTripsAll12ActionsRejectsMalformedAndWipes() {
        for (DesktopAppleAccountIpcCodec.Action action : DesktopAppleAccountIpcCodec.Action.values()) {
            UUID promptIdn = UUID.randomUUID();
            UUID reqId = UUID.randomUUID();
            byte[] frame;
            try (DesktopAppleAccountIpcCodec.Command cmd = new DesktopAppleAccountIpcCodec.Command(
                    action,
                    "user@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "p@ssw0rd!".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1".getBytes(StandardCharsets.UTF_8),
                    "123456".getBytes(StandardCharsets.UTF_8),
                    Integer.valueOf(7),
                    true,
                    true,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    "raw-pwd-once".getBytes(StandardCharsets.UTF_8),
                    promptIdn,
                    "prompt-cred".getBytes(StandardCharsets.UTF_8),
                    reqId)) {
                assertEquals("DesktopAppleAccountCommand[values withheld]", cmd.toString());
                frame = DesktopAppleAccountIpcCodec.encode(cmd);
            }
            assertEquals('A', frame[0]);
            assertEquals('W', frame[1]);
            assertEquals('A', frame[2]);
            assertEquals('1', frame[3]);
            assertEquals(1, frame[4]);
            assertEquals(action.code(), frame[5]);
            assertEquals(12, frame[6]);

            try (DesktopAppleAccountIpcCodec.Command decoded = DesktopAppleAccountIpcCodec.decode(frame)) {
                assertEquals(action, decoded.action());
                assertEquals("user@icloud.test", new String(decoded.appleIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("p@ssw0rd!", new String(decoded.passwordUtf8(), StandardCharsets.UTF_8));
                assertEquals("companion_proxied", decoded.anisetteMode());
                assertEquals("https://anisette.example.org/v1",
                        new String(decoded.companionAnisetteUrlUtf8(), StandardCharsets.UTF_8));
                assertEquals("123456", new String(decoded.twoFactorCodeUtf8(), StandardCharsets.UTF_8));
                assertEquals(Integer.valueOf(7), decoded.phoneId());
                assertTrue(decoded.removeFromWatch());
                assertTrue(decoded.skipInventoryCheck());
                assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT, decoded.accountType());
                assertEquals("raw-pwd-once", new String(decoded.rawPasswordUtf8(), StandardCharsets.UTF_8));
                assertEquals(promptIdn, decoded.promptIdn());
                assertEquals("prompt-cred", new String(decoded.credentialUtf8(), StandardCharsets.UTF_8));
                assertEquals(reqId, decoded.requestId());
                decoded.destroy();
                assertTrue(decoded.isDestroyed());
                assertNull(decoded.appleIdUtf8());
                assertNull(decoded.passwordUtf8());
                assertNull(decoded.twoFactorCodeUtf8());
                assertNull(decoded.rawPasswordUtf8());
                assertNull(decoded.credentialUtf8());
            }
        }

        // Duplicate tag rejected.
        byte[] dupTag = new byte[]{
                'A', 'W', 'A', '1', 1, 2, 2,
                0x05, 0, 1, '1',
                0x05, 0, 1, '2'
        };
        assertThrows(IllegalArgumentException.class, () -> DesktopAppleAccountIpcCodec.decode(dupTag));

        // Unknown tag rejected.
        byte[] unknownTag = new byte[]{'A', 'W', 'A', '1', 1, 1, 1, 0x0D, 0, 1, 'x'};
        assertThrows(IllegalArgumentException.class, () -> DesktopAppleAccountIpcCodec.decode(unknownTag));

        // Truncated TLV rejected.
        byte[] truncated = new byte[]{'A', 'W', 'A', '1', 1, 1, 1, 0x05, 0, 6, '1', '2'};
        assertThrows(IllegalArgumentException.class, () -> DesktopAppleAccountIpcCodec.decode(truncated));

        // Trailing bytes rejected.
        byte[] trailing = new byte[]{'A', 'W', 'A', '1', 1, 1, 0, 0x00};
        assertThrows(IllegalArgumentException.class, () -> DesktopAppleAccountIpcCodec.decode(trailing));

        // Unknown flag bits rejected.
        byte[] badFlags = new byte[]{'A', 'W', 'A', '1', 1, 8, 1, 0x07, 0, 1, 0x04};
        assertThrows(IllegalArgumentException.class, () -> DesktopAppleAccountIpcCodec.decode(badFlags));
    }

    // -------------------------------------------------------------------------
    // 3. AppleAccountAuthStatusCodec
    // -------------------------------------------------------------------------

    @Test
    public void authStatusCodecNormalizesModesAuthTypesClampsErrorsAndRejectsPii() {
        AppleAccountAuthStatusCodec.Snapshot snap = new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                4L,
                1_760_000_000_000L,
                AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                false,
                "AppleCustomAuthTypeX",
                "WATCH_DIRECT",
                false,
                true,
                true,
                true,
                false,
                List.of(AppleAccountVaultCodec.TOKEN_PET, AppleAccountVaultCodec.TOKEN_PLT),
                true,
                List.of(new AppleAccountAuthStatusCodec.TrustedPhoneSummary(1, "••• ••• 1234", "sms")),
                "INVALID_SECOND_FACTOR_CODE",
                Long.valueOf(-99_000_000_000_000_000L));

        assertEquals("unknown", snap.authType());
        assertEquals("watch_direct", snap.anisetteMode());
        assertEquals(Long.valueOf(-BridgeCodecSupport.MAX_SAFE_JSON_INT), snap.serverErrorCode());

        String json = AppleAccountAuthStatusCodec.encodeJson(snap);
        AppleAccountAuthStatusCodec.Snapshot decoded = AppleAccountAuthStatusCodec.decodeJson(json);
        assertEquals(snap, decoded);
        assertEquals("hsa2", AppleAccountAuthStatusCodec.normalizeAuthType("HSA2"));
        assertEquals("managed", AppleAccountAuthStatusCodec.normalizeAuthType("managed"));
        assertNull(AppleAccountAuthStatusCodec.normalizeAuthType(null));
        assertEquals("companion_proxied", AppleAccountAuthStatusCodec.normalizeAnisetteMode("COMPANION_PROXIED"));
        assertNull(AppleAccountAuthStatusCodec.normalizeAnisetteMode(null));

        // Unexpected PII field rejected fail-closed.
        String piiJson = json.replace("\"version\":1", "\"version\":1,\"email\":\"leak@icloud.test\"");
        assertThrows(IllegalArgumentException.class,
                () -> AppleAccountAuthStatusCodec.decodeJson(piiJson));
    }

    // -------------------------------------------------------------------------
    // 4. OperationalCommandPolicy
    // -------------------------------------------------------------------------

    @Test
    public void operationalCommandPolicyAllowsRequestWatchAuthMaterial() {
        assertTrue(WatchAccountsInfoCodec.isCommand(WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL));
        assertTrue(OperationalCommandPolicy.isAllowed(WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL));
    }

    // -------------------------------------------------------------------------
    // 5. AppleAccountAuthCoordinator End-to-End Flows
    // -------------------------------------------------------------------------

    @Test
    public void watchDirectSignInHsa2RetrySmsIsolatedAppTokensVaultSaveSignOutAndPairingForget()
            throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("a4-mock-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x51);
        char[] user = "watch.owner@icloud.test".toCharArray();
        char[] pass = "WatchPass#2026!".toCharArray();

        MockA4Backend backend = new MockA4Backend(user, pass, leafCert, sk, true);
        // Simulate Passbook apptokens rejection while TOKEN_PET minting succeeds (verifying per-token
        // isolation AND AppleAccountVaultCodec/AppleGsaAuthSession hasPet == true from TOKEN_PET!).
        backend.omitPetHeader = true;
        backend.rejectPassbookAppToken = true;

        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(true);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();
        AtomicLong clock = new AtomicLong(1_765_000_000_000L);

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault,
                watch,
                snapshots::add,
                backend,
                clock::incrementAndGet,
                new SecureRandom())) {

            // Fail-closed validation checks
            watch.connected.set(false);
            AppleAccountAuthCoordinator.CommandReceipt noWatch = coord.beginSignIn(
                    "watch.owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "WatchPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct",
                    null);
            assertFalse(noWatch.accepted());
            assertEquals("WATCH_NOT_CONNECTED", noWatch.errorCode());

            AppleAccountAuthCoordinator.CommandReceipt badUrl = coord.beginSignIn(
                    "watch.owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "WatchPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "http://anisette.example.org/v1");
            assertFalse(badUrl.accepted());
            assertEquals("INVALID_ANISETTE_URL", badUrl.errorCode());

            // Connect Watch and start WATCH_DIRECT sign-in -> transitions to AWAITING_TWO_FACTOR with phones
            watch.connected.set(true);
            AppleAccountAuthCoordinator.CommandReceipt started = coord.beginSignIn(
                    "watch.owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "WatchPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct",
                    null);
            assertTrue(started.accepted());

            AppleAccountAuthStatusCodec.Snapshot awaiting = awaitSnapshot(
                    snapshots,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.trustedDeviceChallengeSent()
                            && s.trustedPhones().size() == 2);
            assertEquals("watch_direct", awaiting.anisetteMode());
            assertFalse(awaiting.signedIn());

            // Wrong 2FA code (-21669) keeps AWAITING_TWO_FACTOR for instant retry!
            int beforeRetryCount = snapshots.size();
            assertTrue(coord.submitTwoFactorCode("000000".getBytes(StandardCharsets.UTF_8)).accepted());
            AppleAccountAuthStatusCodec.Snapshot wrongCode = awaitSnapshotAfter(
                    snapshots,
                    beforeRetryCount,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && "INVALID_SECOND_FACTOR_CODE".equals(s.errorCode()));
            assertEquals(Long.valueOf(-21669L), wrongCode.serverErrorCode());

            // Request SMS code fallback + submit valid SMS code -> isolated per-token apptokens -> SIGNED_IN!
            int beforeSmsReq = snapshots.size();
            assertTrue(coord.requestSmsCode(1).accepted());
            awaitSnapshotAfter(snapshots, beforeSmsReq,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.errorCode() == null);
            assertEquals("PUT", backend.lastSmsMethod);

            int beforeSmsSubmit = snapshots.size();
            assertTrue(coord.submitSmsCode(1, "654321".getBytes(StandardCharsets.UTF_8)).accepted());
            AppleAccountAuthStatusCodec.Snapshot signedIn = awaitSnapshotAfter(
                    snapshots,
                    beforeSmsSubmit,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);
            assertTrue(signedIn.signedIn());
            assertEquals("hsa2", signedIn.authType());
            assertEquals("watch_direct", signedIn.anisetteMode());
            assertFalse(signedIn.companionAnisetteConfigured());
            assertTrue("TOKEN_PET minted via apptokens must set hasPet=true", signedIn.hasPet());
            assertTrue(signedIn.hasPlt());
            assertTrue(signedIn.hasIdmsData());
            assertFalse("Rejected Passbook token must not abort PET/vault save", signedIn.hasPassbookAuth());
            assertTrue(signedIn.serviceTokenNames().contains(AppleAccountVaultCodec.TOKEN_PET));
            assertNotNull("Vault record must be saved", vault.stored);

            // Verify zero PII in every emitted snapshot JSON
            for (AppleAccountAuthStatusCodec.Snapshot s : snapshots) {
                String json = AppleAccountAuthStatusCodec.encodeJson(s);
                assertFalse(json.contains("watch.owner@icloud.test"));
                assertFalse(json.contains("WatchPass#2026!"));
                assertFalse(json.contains("pet-minted-secret"));
            }

            // Synchronous pairing-forget reset immediately transitions to IDLE without waiting for executor.
            coord.onPairingForgottenSync();
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.IDLE, coord.snapshot().phase());
            assertFalse(coord.snapshot().signedIn());

            // Sign-out clears vault unconditionally even when hook throws.
            int beforeSignOut = snapshots.size();
            assertTrue(coord.signOut(() -> {
                throw new RuntimeException("simulated watch timeout");
            }).accepted());
            awaitSnapshotAfter(snapshots, beforeSignOut,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.IDLE && !s.signedIn());
            assertNull("Vault must be cleared unconditionally on signOut", vault.stored);
        }
    }

    @Test
    public void finalizeAuthenticatedSessionFetchesIdmsDataTokenDespiteContinuationBlobAndLogsZeroSecretSummary()
            throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("a4-idms-summary-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x67);
        char[] user = "idms.summary@icloud.test".toCharArray();
        char[] pass = "IdmsSummary#2026!".toCharArray();

        MockA4Backend backend = new MockA4Backend(user, pass, leafCert, sk, true);
        backend.omitPetHeader = true;
        backend.omitGsTokensInPost2fa = true;
        backend.spdIdmsData = "2fa-continuation-idms-blob";
        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(true);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<String> diagLogs = new CopyOnWriteArrayList<>();

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault,
                watch,
                snapshots::add,
                backend,
                System::currentTimeMillis,
                new SecureRandom(),
                diagLogs::add)) {
            assertTrue(coord.beginSignIn(
                    "idms.summary@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "IdmsSummary#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct",
                    null).accepted());

            awaitSnapshot(
                    snapshots,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.trustedDeviceChallengeSent());

            int beforeSubmit = snapshots.size();
            assertTrue(coord.submitTwoFactorCode("654321".getBytes(StandardCharsets.UTF_8)).accepted());
            AppleAccountAuthStatusCodec.Snapshot signedIn = awaitSnapshotAfter(
                    snapshots,
                    beforeSubmit,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);

            assertTrue(signedIn.signedIn());
            assertTrue(signedIn.hasPet());
            assertTrue(signedIn.hasPlt());
            assertTrue(signedIn.hasIdmsData());
            assertTrue(signedIn.hasPassbookAuth());
            assertTrue("Coordinator MUST fetch TOKEN_IDMSDATA even when 2FA idmsDataUtf8 is set",
                    backend.requestedAppTokens.contains(AppleAccountVaultCodec.TOKEN_IDMSDATA));
            assertTrue(backend.requestedAppTokens.contains(AppleAccountVaultCodec.TOKEN_PLT));
            assertTrue(backend.requestedAppTokens.contains(AppleAccountVaultCodec.TOKEN_PET));
            assertTrue(backend.requestedAppTokens.contains(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));

            try (AppleAccountVaultCodec.VaultRecord saved = vault.load()) {
                assertNotNull(saved);
                try (AppleAccountVaultCodec.TokenEntry idmsTok =
                             saved.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA)) {
                    assertNotNull(idmsTok);
                    assertEquals("2fa-continuation-idms-blob",
                            new String(saved.idmsDataUtf8(), StandardCharsets.UTF_8));
                    assertEquals("minted-" + AppleAccountVaultCodec.TOKEN_IDMSDATA,
                            new String(idmsTok.valueUtf8(), StandardCharsets.UTF_8));
                }
            }

            assertTrue("Expected preAppTokens post2faSummary log",
                    diagLogs.contains(
                            "stage=post2faSummary phase=preAppTokens masterUpgraded=true cookieBinary=true"
                                    + " hasDsid=true hasPet=false hasPlt=false hasIdmsData=false"
                                    + " hasPassbook=false hasStorefront=false"
                                    + " submitMode=validateCode akAction=none; values logged=false."));
            assertTrue("Expected postAppTokens post2faSummary log",
                    diagLogs.contains(
                            "stage=post2faSummary phase=postAppTokens masterUpgraded=true cookieBinary=true"
                                    + " hasDsid=true hasPet=true hasPlt=true hasIdmsData=true"
                                    + " hasPassbook=true hasStorefront=false"
                                    + " submitMode=validateCode akAction=none; values logged=false."));
            for (String line : diagLogs) {
                assertTrue(line.endsWith("; values logged=false."));
                assertFalse(line.contains("idms.summary@icloud.test"));
                assertFalse(line.contains("IdmsSummary#2026!"));
                assertFalse(line.contains("2fa-continuation-idms-blob"));
                assertFalse(line.contains("minted-"));
            }
        }

        // Exception-throwing diagnosticLogger must never disrupt auth completion or vault save.
        MockA4Backend directBackend = new MockA4Backend(user, pass, leafCert, sk, false);
        InMemoryVault vault2 = new InMemoryVault();
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots2 = new CopyOnWriteArrayList<>();
        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault2,
                new FakeWatchProvider(true),
                snapshots2::add,
                directBackend,
                System::currentTimeMillis,
                new SecureRandom(),
                msg -> {
                    throw new RuntimeException("simulated logger failure");
                })) {
            assertTrue(coord.beginSignIn(
                    "idms.summary@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "IdmsSummary#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct",
                    null).accepted());
            AppleAccountAuthStatusCodec.Snapshot signedIn = awaitSnapshot(
                    snapshots2,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);
            assertTrue(signedIn.signedIn());
            assertNotNull(vault2.stored);
        }
    }

    @Test
    public void buddyMlTrustedDevice2faEmitsSafeChallengeAndPost2faDiagnostics() throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("a4-buddyml-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x6B);
        char[] user = "buddyml.diag@icloud.test".toCharArray();
        char[] pass = "BuddyMlPass#2026!".toCharArray();

        MockA4Backend backend = new MockA4Backend(user, pass, leafCert, sk, true);
        backend.buddyMlTrustedChallenge = true;
        backend.omitPetHeader = true;
        backend.omitGsTokensInPost2fa = true;

        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(true);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<String> diagLogs = new CopyOnWriteArrayList<>();

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault,
                watch,
                snapshots::add,
                backend,
                System::currentTimeMillis,
                new SecureRandom(),
                diagLogs::add)) {
            assertTrue(coord.beginSignIn(
                    "buddyml.diag@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "BuddyMlPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct",
                    null).accepted());

            awaitSnapshot(
                    snapshots,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.trustedDeviceChallengeSent());

            assertTrue("Expected trustedDeviceChallenge diagnostic log: " + diagLogs,
                    diagLogs.contains(
                            "stage=trustedDeviceChallenge bodyKind=buddyMlPinView"
                                    + " buddyMlActive=true hasServerInfo=true phones=0; values logged=false."));

            int beforeSubmit = snapshots.size();
            assertTrue(coord.submitTwoFactorCode("654321".getBytes(StandardCharsets.UTF_8)).accepted());
            AppleAccountAuthStatusCodec.Snapshot signedIn = awaitSnapshotAfter(
                    snapshots,
                    beforeSubmit,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);

            assertTrue(signedIn.signedIn());
            assertTrue(signedIn.hasPet());
            assertTrue(signedIn.hasPlt());
            assertTrue(signedIn.hasIdmsData());
            assertTrue(signedIn.hasPassbookAuth());

            assertTrue("Expected BuddyML preAppTokens summary log: " + diagLogs,
                    diagLogs.contains(
                            "stage=post2faSummary phase=preAppTokens masterUpgraded=true cookieBinary=true"
                                    + " hasDsid=true hasPet=false hasPlt=false hasIdmsData=false"
                                    + " hasPassbook=false hasStorefront=false"
                                    + " submitMode=buddyMl akAction=complete; values logged=false."));
            assertTrue("Expected BuddyML postAppTokens summary log: " + diagLogs,
                    diagLogs.contains(
                            "stage=post2faSummary phase=postAppTokens masterUpgraded=true cookieBinary=true"
                                    + " hasDsid=true hasPet=true hasPlt=true hasIdmsData=true"
                                    + " hasPassbook=true hasStorefront=false"
                                    + " submitMode=buddyMl akAction=complete; values logged=false."));

            for (String line : diagLogs) {
                assertTrue(line.endsWith("; values logged=false."));
                assertFalse(line.contains("buddyml.diag@icloud.test"));
                assertFalse(line.contains("BuddyMlPass#2026!"));
                assertFalse(line.contains("654321"));
                assertFalse(line.contains("secret-server-info-tok"));
                assertFalse(line.contains("/auth/verify/trusteddevice/securitycode"));
            }
        }
    }

    @Test
    public void companionProxiedWorksOfflineSurvivesMid2faWatchDisconnectAndRecoversCorruptVault()
            throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("a4-proxied-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x62);
        char[] user = "proxied.owner@icloud.test".toCharArray();
        char[] pass = "ProxiedPass#2026!".toCharArray();

        MockA4Backend backend = new MockA4Backend(user, pass, leafCert, sk, true);
        InMemoryVault vault = new InMemoryVault();
        vault.throwOnLoad.set(true); // Simulate corrupted vault on startup!
        FakeWatchProvider watch = new FakeWatchProvider(false); // Offline / no Watch connected!
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault,
                watch,
                snapshots::add,
                backend,
                System::currentTimeMillis,
                new SecureRandom())) {

            // Corrupted vault emits VAULT_UNAVAILABLE cleanly without crashing executor.
            coord.refreshFromVaultAsync();
            AppleAccountAuthStatusCodec.Snapshot corruptSnap = awaitSnapshot(
                    snapshots,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "VAULT_UNAVAILABLE".equals(s.errorCode()));
            assertFalse(corruptSnap.signedIn());

            // Recover cleanly with COMPANION_PROXIED sign-in while Watch is initially connected,
            // then disconnect Watch BEFORE 2FA code submission — sign-in MUST still succeed!
            watch.connected.set(true);
            int beforeBegin = snapshots.size();
            assertTrue(coord.beginSignIn(
                    "proxied.owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "ProxiedPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1").accepted());
            awaitSnapshotAfter(snapshots, beforeBegin,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.trustedDeviceChallengeSent());

            // Disconnect Watch mid-2FA and fail Watch Anisette fetches!
            watch.connected.set(false);
            watch.failAnisette.set(true);
            vault.throwOnLoad.set(false);

            int beforeSubmit = snapshots.size();
            assertTrue(coord.submitTwoFactorCode("654321".getBytes(StandardCharsets.UTF_8)).accepted());
            AppleAccountAuthStatusCodec.Snapshot signedIn = awaitSnapshotAfter(
                    snapshots,
                    beforeSubmit,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);
            assertTrue(signedIn.signedIn());
            assertEquals("companion_proxied", signedIn.anisetteMode());
            assertTrue(signedIn.companionAnisetteConfigured());
            assertTrue(signedIn.hasPet());
            assertTrue(signedIn.hasPassbookAuth());
        }
    }

    @Test
    public void cancelSignInMidFlightPreventsStaleErrorOverwriteAndRejectsBusy() throws Exception {
        CountDownLatch inFlightStarted = new CountDownLatch(1);
        CountDownLatch releaseNetwork = new CountDownLatch(1);
        AppleGsaHttpClient.HttpTransport blockingTransport = req -> {
            inFlightStarted.countDown();
            try {
                releaseNetwork.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("simulated late network failure");
        };

        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(false);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault,
                watch,
                snapshots::add,
                blockingTransport,
                System::currentTimeMillis,
                new SecureRandom())) {

            assertTrue(coord.beginSignIn(
                    "cancel.test@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "CancelPass#1".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1").accepted());
            assertTrue("Worker must reach blocked network call", inFlightStarted.await(5, TimeUnit.SECONDS));

            // Concurrent sign-in while in flight rejected with BUSY.
            AppleAccountAuthCoordinator.CommandReceipt busy = coord.beginSignIn(
                    "cancel.test@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "CancelPass#1".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1");
            assertFalse(busy.accepted());
            assertEquals("BUSY", busy.errorCode());

            // Immediate non-blocking cancelSignIn() returns IDLE right away while network is still blocked!
            assertTrue(coord.cancelSignIn().accepted());
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.IDLE, coord.snapshot().phase());

            // Release blocked transport so the stale worker unwinds with IOException.
            releaseNetwork.countDown();
            Thread.sleep(100L);
            // Post-cancel snapshot must stay IDLE, NEVER overwritten by stale NETWORK_ERROR!
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.IDLE, coord.snapshot().phase());
            assertNull(coord.snapshot().errorCode());
        }
    }

    @Test
    public void decodeUtf8ToCharsHandlesAsciiAndMultibyteAndRejectsMalformed() throws Exception {
        char[] ascii = AppleAccountAuthCoordinator.decodeUtf8ToChars("Pass123!".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals("Pass123!".toCharArray(), ascii);
        Arrays.fill(ascii, '\0');

        char[] multi = AppleAccountAuthCoordinator.decodeUtf8ToChars("Пароль密码암호".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals("Пароль密码암호".toCharArray(), multi);
        Arrays.fill(multi, '\0');

        assertThrows(IOException.class,
                () -> AppleAccountAuthCoordinator.decodeUtf8ToChars(new byte[]{(byte) 0xFF, (byte) 0xFE}));
    }

    @Test
    public void invalidArgumentCodePublishedRejectedErrorCompanionUrlWipeOnErrorAndGenerationSafeSignOut()
            throws Exception {
        // 1. Standardized singular INVALID_ARGUMENT on missing/invalid UTF-8 credentials.
        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(true);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        CountDownLatch inFlightStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstAttempt = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger();

        byte[] leafCert = DurableFileIo.newSha256().digest("a4-fix-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x73);
        char[] user = "gen.safe@icloud.test".toCharArray();
        char[] pass = "GenSafePass#2026!".toCharArray();
        MockA4Backend realBackend = new MockA4Backend(user, pass, leafCert, sk, false);

        AppleGsaHttpClient.HttpTransport gatedTransport = req -> {
            int n = callCount.incrementAndGet();
            if (n == 1) {
                inFlightStarted.countDown();
                try {
                    releaseFirstAttempt.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("simulated first-attempt failure");
            }
            return realBackend.execute(req);
        };

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault, watch, snapshots::add, gatedTransport, System::currentTimeMillis, new SecureRandom())) {

            AppleAccountAuthCoordinator.CommandReceipt emptyArgs = coord.beginSignIn(
                    new byte[0], "pass".getBytes(StandardCharsets.UTF_8), "watch_direct", null);
            assertFalse(emptyArgs.accepted());
            assertEquals("INVALID_ARGUMENT", emptyArgs.errorCode());

            AppleAccountAuthCoordinator.CommandReceipt badUtf8 = coord.beginSignIn(
                    new byte[]{(byte) 0xFF, (byte) 0xFE},
                    "pass".getBytes(StandardCharsets.UTF_8), "watch_direct", null);
            assertFalse(badUtf8.accepted());
            assertEquals("INVALID_ARGUMENT", badUtf8.errorCode());

            // 2. publishRejectedCommandError in IDLE emits ERROR with bumped revision.
            long revBefore = coord.snapshot().revision();
            coord.publishRejectedCommandError("INVALID_ANISETTE_URL");
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.ERROR, coord.snapshot().phase());
            assertEquals("INVALID_ANISETTE_URL", coord.snapshot().errorCode());
            assertTrue(coord.snapshot().revision() > revBefore);

            // 3. COMPANION_PROXIED failure wipes activeCompanionAnisetteUrlUtf8 and emits
            //    companionAnisetteConfigured=false on ERROR!
            int beforeFirst = snapshots.size();
            assertTrue(coord.beginSignIn(
                    "gen.safe@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "GenSafePass#2026!".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1?token=secret").accepted());
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS));

            // BUSY rejection while SIGNING_IN MUST NOT clobber SIGNING_IN!
            long revDuringSignIn = coord.snapshot().revision();
            coord.publishRejectedCommandError("BUSY");
            coord.publishRejectedCommandError("INVALID_ANISETTE_URL");
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.SIGNING_IN, coord.snapshot().phase());
            assertEquals(revDuringSignIn, coord.snapshot().revision());

            releaseFirstAttempt.countDown();
            AppleAccountAuthStatusCodec.Snapshot errSnap = awaitSnapshotAfter(
                    snapshots,
                    beforeFirst,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "NETWORK_ERROR".equals(s.errorCode()));
            assertFalse("Failed COMPANION_PROXIED sign-in must clear companionAnisetteConfigured",
                    errSnap.companionAnisetteConfigured());

            // 4. Generation-safe signOut(beforeHook, afterHook):
            //    Seed an old vault record, invoke signOut(before, after), and IMMEDIATELY start a
            //    new beginSignIn(). The signOut MUST load & clear the old vault BEFORE the newer
            //    beginSignIn() runs, run afterHook, and NEVER abort or wipe the newer sign-in!
            try (AppleAccountVaultCodec.VaultRecord oldRec = new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_760_000_000_000L,
                    "WATCH_DIRECT", "hsa2", false,
                    "old.user@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "ALT-OLD".getBytes(StandardCharsets.UTF_8),
                    "111".getBytes(StandardCharsets.UTF_8),
                    "old-master".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null, null, null, null, null,
                    "OLD-UUID".getBytes(StandardCharsets.UTF_8), null, Map.of())) {
                vault.save(oldRec);
            }

            CountDownLatch beforeHookRan = new CountDownLatch(1);
            CountDownLatch afterHookRan = new CountDownLatch(1);
            AtomicReference<String> loadedOldEmail = new AtomicReference<>();
            AtomicBoolean vaultWasNullInAfterHook = new AtomicBoolean(false);

            int beforeSignOutAndNewSignIn = snapshots.size();
            assertTrue(coord.signOut(
                    () -> {
                        try (AppleAccountVaultCodec.VaultRecord prev = vault.load()) {
                            if (prev != null) {
                                loadedOldEmail.set(new String(prev.appleIdUtf8(), StandardCharsets.UTF_8));
                            }
                        } catch (Exception ignored) {
                        }
                        beforeHookRan.countDown();
                    },
                    () -> {
                        vaultWasNullInAfterHook.set(vault.stored == null);
                        afterHookRan.countDown();
                    }).accepted());

            // Immediately start a newer sign-in right behind signOut!
            assertTrue(coord.beginSignIn(
                    "gen.safe@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "GenSafePass#2026!".getBytes(StandardCharsets.UTF_8),
                    "companion_proxied",
                    "https://anisette.example.org/v1").accepted());

            assertTrue(beforeHookRan.await(5, TimeUnit.SECONDS));
            assertTrue(afterHookRan.await(5, TimeUnit.SECONDS));
            assertEquals("old.user@icloud.test", loadedOldEmail.get());
            assertTrue("Old vault must be cleared before afterHook runs", vaultWasNullInAfterHook.get());

            AppleAccountAuthStatusCodec.Snapshot newSignedIn = awaitSnapshotAfter(
                    snapshots,
                    beforeSignOutAndNewSignIn,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN);
            assertTrue(newSignedIn.signedIn());
            assertNotNull("New sign-in vault must be persisted and NOT wiped by older signOut", vault.stored);
            try (AppleAccountVaultCodec.VaultRecord persisted = vault.load()) {
                assertEquals("gen.safe@icloud.test",
                        new String(persisted.appleIdUtf8(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void publishRejectedCommandErrorPreservesAwaitingTwoFactorPhase() throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("a4-2fa-rej-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x74);
        MockA4Backend backend = new MockA4Backend(
                "twofa.rej@icloud.test".toCharArray(),
                "TwoFaPass#2026!".toCharArray(),
                leafCert, sk, true);
        InMemoryVault vault = new InMemoryVault();
        FakeWatchProvider watch = new FakeWatchProvider(true);
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault, watch, snapshots::add, backend, System::currentTimeMillis, new SecureRandom())) {
            assertTrue(coord.beginSignIn(
                    "twofa.rej@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "TwoFaPass#2026!".getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            AppleAccountAuthStatusCodec.Snapshot awaiting = awaitSnapshot(
                    snapshots,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && s.trustedDeviceChallengeSent());

            long revBefore = awaiting.revision();
            coord.publishRejectedCommandError("INVALID_TWO_FACTOR_CODE");
            AppleAccountAuthStatusCodec.Snapshot updated = coord.snapshot();
            assertEquals(AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR, updated.phase());
            assertEquals("INVALID_TWO_FACTOR_CODE", updated.errorCode());
            assertTrue(updated.revision() > revBefore);
            assertEquals(2, updated.trustedPhones().size());
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static AppleAccountAuthStatusCodec.Snapshot awaitSnapshot(
            List<AppleAccountAuthStatusCodec.Snapshot> snapshots,
            java.util.function.Predicate<AppleAccountAuthStatusCodec.Snapshot> predicate)
            throws InterruptedException {
        return awaitSnapshotAfter(snapshots, 0, predicate);
    }

    private static AppleAccountAuthStatusCodec.Snapshot awaitSnapshotAfter(
            List<AppleAccountAuthStatusCodec.Snapshot> snapshots,
            int startIndex,
            java.util.function.Predicate<AppleAccountAuthStatusCodec.Snapshot> predicate)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            for (int i = startIndex; i < snapshots.size(); i++) {
                AppleAccountAuthStatusCodec.Snapshot s = snapshots.get(i);
                if (predicate.test(s)) {
                    return s;
                }
            }
            Thread.sleep(10L);
        }
        throw new AssertionError("Timed out awaiting expected snapshot; observed=" + snapshots);
    }

    private static byte[] buildWideIntAnisetteMaterialBplist(BigInteger wideRinfo) {
        // Construct a valid bplist00 using AppleBinaryPropertyList with a marker placeholder,
        // then build a minimal bplist00 directly containing a 0x14 (16-byte) wide integer for rinfo.
        // We encode via a small custom bplist00 builder matching AppleBinaryPropertyList's parser.
        byte[] mid = "MID-WIDE".getBytes(StandardCharsets.UTF_8);
        byte[] otp = "OTP-WIDE".getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes("bplist00".getBytes(StandardCharsets.US_ASCII));
        List<Integer> offsets = new ArrayList<>();

        // 0: root dict (6 entries: v, pair, epoch, requestId, ok, anisette)
        offsets.add(out.size());
        out.write(0xD6);
        // keys: 1..6, vals: 7..12
        for (int i = 1; i <= 6; i++) out.write(i);
        for (int i = 7; i <= 12; i++) out.write(i);

        // 1..6: root keys
        for (String k : new String[]{"v", "pair", "epoch", "requestId", "ok", "anisette"}) {
            offsets.add(out.size());
            writeAsciiStr(out, k);
        }
        // 7: v = 1
        offsets.add(out.size());
        out.write(0x10);
        out.write(1);
        // 8: pair
        offsets.add(out.size());
        writeAsciiStr(out, PAIR.toString());
        // 9: epoch
        offsets.add(out.size());
        writeAsciiStr(out, EPOCH.toString());
        // 10: requestId
        offsets.add(out.size());
        writeAsciiStr(out, REQ.toString());
        // 11: ok = true
        offsets.add(out.size());
        out.write(0x09);
        // 12: anisette dict (3 entries: mid->16, otp->17, rinfo->18)
        offsets.add(out.size());
        out.write(0xD3);
        out.write(13); out.write(14); out.write(15);
        out.write(16); out.write(17); out.write(18);
        // 13..15: anisette keys
        for (String k : new String[]{"mid", "otp", "rinfo"}) {
            offsets.add(out.size());
            writeAsciiStr(out, k);
        }
        // 16: mid data
        offsets.add(out.size());
        out.write(0x40 | mid.length);
        out.writeBytes(mid);
        // 17: otp data
        offsets.add(out.size());
        out.write(0x40 | otp.length);
        out.writeBytes(otp);
        // 18: 16-byte wide integer (0x14 + 16 big-endian bytes)
        offsets.add(out.size());
        out.write(0x14);
        byte[] raw = wideRinfo.toByteArray();
        byte[] padded16 = new byte[16];
        if (raw.length > 16) {
            System.arraycopy(raw, raw.length - 16, padded16, 0, 16);
        } else {
            System.arraycopy(raw, 0, padded16, 16 - raw.length, raw.length);
        }
        out.writeBytes(padded16);

        int offsetTableStart = out.size();
        for (int off : offsets) {
            out.write((off >>> 8) & 0xFF);
            out.write(off & 0xFF);
        }
        // 32-byte trailer: 6 unused, offsetSize=2, refSize=1, numObjects, topObject=0, offsetTableStart
        out.writeBytes(new byte[6]);
        out.write(2);
        out.write(1);
        writeBe64(out, offsets.size());
        writeBe64(out, 0L);
        writeBe64(out, offsetTableStart);
        return out.toByteArray();
    }

    private static void writeAsciiStr(java.io.ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        if (b.length < 15) {
            out.write(0x50 | b.length);
        } else {
            out.write(0x5F);
            out.write(0x10);
            out.write(b.length);
        }
        out.writeBytes(b);
    }

    private static void writeBe64(java.io.ByteArrayOutputStream out, long v) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((v >>> shift) & 0xFF));
        }
    }

    private static final class InMemoryVault implements AppleAccountAuthCoordinator.VaultBackend {
        volatile AppleAccountVaultCodec.VaultRecord stored;
        final AtomicBoolean throwOnLoad = new AtomicBoolean(false);

        @Override
        public synchronized AppleAccountVaultCodec.VaultRecord load() throws Exception {
            if (throwOnLoad.get()) {
                throw new IOException("corrupt vault file");
            }
            return stored == null ? null : stored.copy();
        }

        @Override
        public synchronized void save(AppleAccountVaultCodec.VaultRecord record) {
            if (stored != null) {
                stored.destroy();
            }
            stored = record.copy();
        }

        @Override
        public synchronized void clear() {
            if (stored != null) {
                stored.destroy();
                stored = null;
            }
        }
    }

    private static final class FakeWatchProvider implements AppleAccountAuthCoordinator.WatchMaterialProvider {
        final AtomicBoolean connected;
        final AtomicBoolean failAnisette = new AtomicBoolean(false);

        FakeWatchProvider(boolean connected) {
            this.connected = new AtomicBoolean(connected);
        }

        @Override
        public boolean isWatchConnected() {
            return connected.get();
        }

        @Override
        public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs) throws IOException {
            if (!connected.get()) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            return new WatchAccountsInfoCodec.WatchAkDevice(
                    "WATCH-UDID-A4".getBytes(StandardCharsets.UTF_8),
                    null,
                    "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null, "en_US", null, null, null, 2L);
        }

        @Override
        public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs) throws IOException {
            if (!connected.get() || failAnisette.get()) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            return new WatchAnisetteCodec.AnisetteData(
                    "WATCH-MID-A4".getBytes(StandardCharsets.UTF_8),
                    "WATCH-OTP-A4".getBytes(StandardCharsets.UTF_8),
                    17106176L);
        }
    }

    private static final class MockA4Backend implements AppleGsaHttpClient.HttpTransport {
        final char[] user;
        final char[] pass;
        final byte[] leafCert;
        final byte[] sk;
        final boolean require2fa;
        boolean omitPetHeader;
        boolean omitGsTokensInPost2fa;
        boolean rejectPassbookAppToken;
        boolean buddyMlTrustedChallenge;
        String spdIdmsData;
        final CopyOnWriteArrayList<String> requestedAppTokens = new CopyOnWriteArrayList<>();
        volatile String lastSmsMethod;

        private byte[] salt;
        private BigInteger b;
        private BigInteger bigB;
        private BigInteger v;
        private byte[] uNorm;
        private byte[] lastA2k;

        MockA4Backend(char[] user, char[] pass, byte[] leafCert, byte[] sk, boolean require2fa) {
            this.user = user.clone();
            this.pass = pass.clone();
            this.leafCert = leafCert.clone();
            this.sk = sk.clone();
            this.require2fa = require2fa;
        }

        @Override
        public AppleGsaHttpClient.HttpResponse execute(AppleGsaHttpClient.HttpRequest req) throws IOException {
            if (req.policy() == AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE) {
                byte[] json = ("{\"X-Apple-I-MD\":\"COMP-OTP-A4\",\"X-Apple-I-MD-M\":\"COMP-MID-A4\","
                        + "\"X-Apple-I-MD-RINFO\":\"17106176\"}").getBytes(StandardCharsets.UTF_8);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), json, leafCert);
            }
            String path = req.uri().getPath();
            if (path.startsWith("/grandslam/GsService2/lookup/v2")) {
                byte[] bag = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("urls", Map.of(
                                "gsService", "https://gsa.apple.com/grandslam/GsService2",
                                "validateCode", "https://gsa.apple.com/grandslam/GsService2/validate",
                                "secondaryAuth", "https://gsa.apple.com/auth",
                                "trustedDeviceSecondaryAuth", "https://gsa.apple.com/auth/verify/trusteddevice")),
                        16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bag, leafCert);
            }
            if ("/grandslam/GsService2".equals(path)) {
                return handleGsService(req);
            }
            if ("/auth".equals(path) || "/auth/verify/trusteddevice".equals(path)) {
                if (buddyMlTrustedChallenge) {
                    byte[] xmlui = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                            + "<xmlui><page><pinView id=\"securityCode\" "
                            + "url=\"/auth/verify/trusteddevice/securitycode\" httpMethod=\"POST\"/>"
                            + "</page><serverInfo session=\"secret-server-info-tok\"/></xmlui>")
                            .getBytes(StandardCharsets.UTF_8);
                    return new AppleGsaHttpClient.HttpResponse(
                            200, Map.of("X-Apple-I-Cont-Token", List.of("cont-a4-buddyml")), xmlui, leafCert);
                }
                byte[] json = ("{\"trustedPhoneNumbers\":["
                        + "{\"id\":1,\"numberWithDialCode\":\"••• ••• 1234\",\"pushMode\":\"sms\"},"
                        + "{\"id\":2,\"obfuscatedNumber\":\"••• ••• 5678\",\"pushMode\":\"sms\"}"
                        + "]}").getBytes(StandardCharsets.UTF_8);
                return new AppleGsaHttpClient.HttpResponse(
                        200, Map.of("X-Apple-I-Cont-Token", List.of("cont-a4")), json, leafCert);
            }
            if ("/auth/verify/trusteddevice/securitycode".equals(path)) {
                Map<?, ?> body = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        req.body(), 16 * 1024, 8, 128);
                String code = (String) body.get("securityCode");
                if (!"654321".equals(code)) {
                    byte[] retry = "<xmlui><alert message=\"Wrong code\"/></xmlui>"
                            .getBytes(StandardCharsets.UTF_8);
                    return new AppleGsaHttpClient.HttpResponse(
                            200, Map.of("X-Apple-AK-Action", List.of("continue")), retry, leafCert);
                }
                LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>(post2faHeaders());
                hdrs.put("X-Apple-AK-Action", List.of("complete"));
                return new AppleGsaHttpClient.HttpResponse(200, hdrs, new byte[0], leafCert);
            }
            if ("/grandslam/GsService2/validate".equals(path)) {
                String code = req.headers().get("security-code").get(0);
                if (!"654321".equals(code)) {
                    byte[] err = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", Long.valueOf(-21669L)))),
                            4096, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), err, leafCert);
                }
                return new AppleGsaHttpClient.HttpResponse(200, post2faHeaders(), new byte[0], leafCert);
            }
            if ("/auth/verify/phone".equals(path)) {
                lastSmsMethod = req.method();
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), "{}".getBytes(StandardCharsets.UTF_8), leafCert);
            }
            if ("/auth/verify/phone/securitycode".equals(path)) {
                Map<?, ?> json = (Map<?, ?>) AppleGsaHttpClient.decodeJsonBounded(req.body(), 4096, 64);
                String code = (String) ((Map<?, ?>) json.get("securityCode")).get("code");
                if (!"654321".equals(code)) {
                    return new AppleGsaHttpClient.HttpResponse(
                            400, Map.of(),
                            "{\"serviceErrors\":[{\"code\":-21669}]}".getBytes(StandardCharsets.UTF_8),
                            leafCert);
                }
                return new AppleGsaHttpClient.HttpResponse(200, post2faHeaders(), "{}".getBytes(StandardCharsets.UTF_8), leafCert);
            }
            throw new IOException("Unexpected mock URI: " + req.uri());
        }

        private AppleGsaHttpClient.HttpResponse handleGsService(AppleGsaHttpClient.HttpRequest req)
                throws IOException {
            Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    req.body(), 64 * 1024, 16, 1024);
            Map<?, ?> r = (Map<?, ?>) root.get("Request");
            String op = (String) r.get("o");
            if ("init".equals(op)) {
                lastA2k = (byte[]) r.get("A2k");
                salt = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
                uNorm = AppleGsaSrpClient.normalizeUsername(user, false);
                byte[] derived = AppleGsaSrpClient.derivePasswordKey(pass, "s2k", salt, 1000, false);
                MessageDigest mdX = DurableFileIo.newSha256();
                mdX.update(salt);
                MessageDigest mdInner = DurableFileIo.newSha256();
                mdInner.update((byte) ':');
                mdInner.update(derived);
                mdX.update(mdInner.digest());
                BigInteger x = new BigInteger(1, mdX.digest());
                v = AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N);
                b = BigInteger.valueOf(1337);
                bigB = AppleGsaSrpClient.multiplierK().multiply(v)
                        .add(AppleGsaSrpClient.G.modPow(b, AppleGsaSrpClient.N))
                        .mod(AppleGsaSrpClient.N);
                byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of(
                                "Status", Map.of("ec", 0L, "hsc", 200L),
                                "sp", "s2k",
                                "s", salt,
                                "i", 1000L,
                                "B", AppleGsaSrpClient.pad256(bigB),
                                "c", "neg1-cookie")),
                        16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
            }
            if ("complete".equals(op)) {
                try {
                    byte[] m1 = (byte[]) r.get("M1");
                    BigInteger bigA = new BigInteger(1, lastA2k);
                    byte[] padA = AppleGsaSrpClient.pad256(bigA);
                    byte[] padB = AppleGsaSrpClient.pad256(bigB);
                    MessageDigest mdU = DurableFileIo.newSha256();
                    mdU.update(padA);
                    mdU.update(padB);
                    BigInteger u = new BigInteger(1, mdU.digest());
                    BigInteger sharedS = bigA.multiply(v.modPow(u, AppleGsaSrpClient.N))
                            .mod(AppleGsaSrpClient.N).modPow(b, AppleGsaSrpClient.N);
                    byte[] k = DurableFileIo.newSha256().digest(AppleGsaSrpClient.pad256(sharedS));
                    MessageDigest mdM2 = DurableFileIo.newSha256();
                    mdM2.update(padA);
                    mdM2.update(m1);
                    mdM2.update(k);
                    byte[] m2 = mdM2.digest();

                    LinkedHashMap<String, Object> spdMap = new LinkedHashMap<>();
                    spdMap.put("adsid", "001-A4-ADSID");
                    spdMap.put("dsid", "1122334455");
                    spdMap.put("GsIdmsToken", "gs-master-a4");
                    spdMap.put("sk", sk);
                    spdMap.put("c", "spd-cookie-a4");
                    if (spdIdmsData != null) {
                        spdMap.put("idmsdata", spdIdmsData);
                    }
                    byte[] spdPlain = BoundedXmlPlistParser.encodeXmlPlist(
                            spdMap,
                            16 * 1024, 8, 128);
                    byte[] spd = AppleGsaSrpClient.encryptSpdForTest(k, spdPlain);
                    byte[] np = AppleGsaSrpClient.computeNegotiationProofForTest(
                            k, List.of("s2k", "s2k_fo"), false, "s2k", spd, leafCert);
                    LinkedHashMap<String, Object> status = new LinkedHashMap<>();
                    status.put("ec", 0L);
                    status.put("hsc", require2fa ? 409L : 200L);
                    if (require2fa) status.put("au", "secondaryAuth");
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of(
                                    "Status", status,
                                    "M2", m2,
                                    "np", np,
                                    "spd", spd)),
                            32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("SRP complete failed", gse);
                }
            }
            if ("apptokens".equals(op)) {
                @SuppressWarnings("unchecked")
                List<String> apps = (List<String>) r.get("app");
                String appId = apps.get(0);
                requestedAppTokens.add(appId);
                if (rejectPassbookAppToken && AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH.equals(appId)) {
                    byte[] err = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", -20101L, "hsc", 200L))),
                            4096, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), err, leafCert);
                }
                try {
                    String tokenVal = AppleAccountVaultCodec.TOKEN_PET.equals(appId)
                            ? "pet-minted-secret"
                            : "minted-" + appId;
                    byte[] etPlain = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("t", Map.of(appId, Map.of("token", tokenVal, "duration", 3600L))),
                            16 * 1024, 8, 128);
                    byte[] iv16 = new byte[16];
                    Arrays.fill(iv16, (byte) 0x33);
                    byte[] et = AppleGsaSrpClient.encryptAppTokensEtForTest(sk, iv16, etPlain);
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of(
                                    "Status", Map.of("ec", 0L, "hsc", 200L),
                                    "et", et)),
                            32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("apptokens failed", gse);
                }
            }
            throw new IOException("Unsupported op: " + op);
        }

        private Map<String, List<String>> post2faHeaders() {
            String plt = b64("com.apple.gs.idms.plt:plt-a4-secret:86400");
            String idms = b64("com.apple.gs.idmsdata:idms-a4-secret:3600");
            LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>();
            hdrs.put("X-Apple-Identity-Token", List.of(b64("com.apple.gs.idms:gs-master-upgraded-a4:86400")));
            hdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(sk)));
            hdrs.put("X-Apple-Encrypted-Session-Key", List.of(b64("enc-sk-a4-bytes")));
            if (!omitPetHeader) {
                hdrs.put("X-Apple-PE-Token", List.of(b64("com.apple.gs.idms.pet:pet-header-secret:600")));
            }
            if (!omitGsTokensInPost2fa) {
                hdrs.put("X-Apple-GS-Token", List.of(plt + "," + idms));
            }
            hdrs.put("X-Apple-AK-Auth-Type", List.of("HSA2"));
            return hdrs;
        }

        private static String b64(String s) {
            return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
