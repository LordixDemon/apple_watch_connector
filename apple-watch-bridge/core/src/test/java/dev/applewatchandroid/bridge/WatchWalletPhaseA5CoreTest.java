package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Phase A5 `:core` unit tests:
 * <ul>
 *   <li>Golden vectors for {@code _PKGeneratePassUniqueID}, {@code _PKManifestHash} (uppercase hex
 *       preservation + UTF-16 sorting), and {@code syncStateHash} (empty {@code null}/omitted vs
 *       32-byte SHA-256).</li>
 *   <li>{@link WatchWalletPassPackage}: localized subdir + UTF-8 BOM + uppercase hex, zero PII,
 *       {@link WatchWalletPassPackage.WireSyncInput#close()} wiping, tampered SHA-1 / zip-slip /
 *       missing signature / manifest.json-in-manifest / symlink / oversize rejections.</li>
 *   <li>{@link WatchWalletSyncCodec}: protobuf round-trips for Types 40/41/42/43/44/109, IPC JSON
 *       round-trips & {@code mergeReadinessSnapshots}, command validation.</li>
 *   <li>{@link WatchWalletSyncSession}: reconcile -> Add -> Update -> Remove, full-metadata 1 MiB
 *       segmentation, Type 42 {@code libraryPassSyncState == null} fallback ({@code v1 -> v0}),
 *       inbound segmented Type 40 & non-canonical {@code uniqueID} skip, 60 s timeout.</li>
 *   <li>{@link WatchInternetRelaySession} failure/connected telemetry & {@link WatchReadinessProbe}
 *       injectable dialer + {@link BridgeIpcDispatcher} offline readiness persistence.</li>
 * </ul>
 */
public final class WatchWalletPhaseA5CoreTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa");

    @Test
    public void goldenVectorsForUniqueIdManifestHashAndSyncStateHash() throws Exception {
        // 1. _PKGeneratePassUniqueID = Base64(SHA1(UTF8(passTypeId) || 0x1E || UTF8(serial))).replace('/', '-')
        String passTypeId = "pass.com.example.boarding";
        String serial = "SERIAL-2026-0001";
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(passTypeId.getBytes(StandardCharsets.UTF_8));
        sha1.update((byte) 0x1E);
        sha1.update(serial.getBytes(StandardCharsets.UTF_8));
        String expectedUniqueId = Base64.getEncoder().encodeToString(sha1.digest()).replace('/', '-');
        assertEquals(expectedUniqueId, WatchWalletPassPackage.computeUniqueId(passTypeId, serial));
        assertTrue(WatchWalletPassPackage.isValidCanonicalUniqueId(expectedUniqueId));

        // Ensure '/' -> '-' replacement is specifically exercised (find a serial producing '/').
        String slashSerial = null;
        String slashExpected = null;
        for (int i = 0; i < 10_000; i++) {
            String cand = "S-" + i;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(passTypeId.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0x1E);
            md.update(cand.getBytes(StandardCharsets.UTF_8));
            String b64 = Base64.getEncoder().encodeToString(md.digest());
            if (b64.indexOf('/') >= 0) {
                slashSerial = cand;
                slashExpected = b64.replace('/', '-');
                break;
            }
        }
        assertNotNull("Expected to find SHA-1 with '/' in Base64", slashSerial);
        assertEquals(slashExpected, WatchWalletPassPackage.computeUniqueId(passTypeId, slashSerial));
        assertFalse(slashExpected.contains("/"));
        assertTrue(WatchWalletPassPackage.isValidCanonicalUniqueId(slashExpected));

        // 2. _PKManifestHash: sort keys by String.compareTo (UTF-16), concatenate ONLY verbatim values!
        Map<String, String> manifest = new LinkedHashMap<>();
        String hashPass = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"; // UPPERCASE must be preserved!
        String hashIcon = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String hashLoc = "CcCcCcCcCcCcCcCcCcCcCcCcCcCcCcCcCcCcCcCc";
        manifest.put("pass.json", hashPass);
        manifest.put("en.lproj/pass.strings", hashLoc);
        manifest.put("icon.png", hashIcon);
        // Sorted order: "en.lproj/pass.strings" < "icon.png" < "pass.json"
        MessageDigest expectedManifestDigest = MessageDigest.getInstance("SHA-1");
        expectedManifestDigest.update((hashLoc + hashIcon + hashPass).getBytes(StandardCharsets.UTF_8));
        byte[] expectedManifestHash = expectedManifestDigest.digest();
        byte[] actualManifestHash = WatchWalletPassPackage.computeManifestHash(manifest);
        assertArrayEquals(expectedManifestHash, actualManifestHash);
        // Lowercasing values MUST produce a different hash (proving verbatim casing preservation).
        Map<String, String> lowerManifest = new LinkedHashMap<>();
        lowerManifest.put("pass.json", hashPass.toLowerCase(Locale.ROOT));
        lowerManifest.put("en.lproj/pass.strings", hashLoc.toLowerCase(Locale.ROOT));
        lowerManifest.put("icon.png", hashIcon.toLowerCase(Locale.ROOT));
        assertFalse(Arrays.equals(expectedManifestHash, WatchWalletPassPackage.computeManifestHash(lowerManifest)));

        // 3. syncStateHash: null on empty; 32-byte SHA-256 of sorted 20-byte manifestHashes when non-empty.
        assertNull(WatchWalletSyncCodec.computeSyncStateHash(Map.of()));
        byte[] mh1 = new byte[20];
        byte[] mh2 = new byte[20];
        Arrays.fill(mh1, (byte) 0x11);
        Arrays.fill(mh2, (byte) 0x22);
        Map<String, byte[]> unordered = new LinkedHashMap<>();
        unordered.put("BBBBBBBBBBBBBBBBBBBBBBBBBBB=", mh2);
        unordered.put("AAAAAAAAAAAAAAAAAAAAAAAAAAA=", mh1);
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(mh1);
        sha256.update(mh2);
        assertArrayEquals(sha256.digest(), WatchWalletSyncCodec.computeSyncStateHash(unordered));
    }

    @Test
    public void passPackageValidatesLocalizedBomUppercaseAndEnforcesSecurityAndZeroPii() throws Exception {
        String secretSerial = "SECRET-SERIAL-999999";
        String secretAuthToken = "SECRET-AUTH-TOKEN-XYZ";
        String secretBarcode = "SECRET-BARCODE-PAYLOAD-123";
        String secretNfc = "SECRET-NFC-KEY-ABC";

        byte[] pkpass = buildValidPkpass(
                "pass.com.example.air",
                secretSerial,
                "Example Air",
                "Boarding Pass",
                "EX AIR",
                "boardingPass",
                "2027-01-01T00:00:00Z",
                secretAuthToken,
                secretBarcode,
                secretNfc,
                true,   // UTF-8 BOM on pass.json & manifest.json
                true,   // UPPERCASE hex in manifest.json
                true,   // include en.lproj/ directory + en.lproj/pass.strings
                0);

        byte[] wipedSerialCopy;
        try (WatchWalletPassPackage.WireSyncInput parsed = WatchWalletPassPackage.parseBytes(pkpass)) {
            WatchWalletPassPackage.PassSummary summary = parsed.summary();
            assertEquals("pass.com.example.air", summary.passTypeIdentifier());
            assertEquals("Example Air", summary.organizationName());
            assertEquals("Boarding Pass", summary.description());
            assertEquals("EX AIR", summary.logoText());
            assertEquals("boardingPass", summary.passStyle());
            assertEquals("2027-01-01T00:00:00Z", summary.expirationDate());
            assertTrue(summary.hasBarcode());
            assertTrue(summary.hasNfc());
            assertEquals(pkpass.length, summary.fileSizeBytes());
            // Zero PII in PassSummary.toString() or WireSyncInput.toString()!
            for (String secret : List.of(secretSerial, secretAuthToken, secretBarcode, secretNfc)) {
                assertFalse(summary.toString().contains(secret));
                assertFalse(parsed.toString().contains(secret));
            }
            // Uppercase hex preserved verbatim in manifestEntries.
            String passJsonHash = parsed.manifestEntries().get("pass.json");
            assertNotNull(passJsonHash);
            assertEquals(passJsonHash.toUpperCase(Locale.ROOT), passJsonHash);
            assertTrue(parsed.manifestEntries().containsKey("en.lproj/pass.strings"));

            wipedSerialCopy = parsed.serialNumberUtf8();
            assertEquals(secretSerial, new String(wipedSerialCopy, StandardCharsets.UTF_8));
            assertFalse(parsed.isDestroyed());
            parsed.close();
            assertTrue(parsed.isDestroyed());
            assertThrows(IllegalStateException.class, parsed::serialNumberUtf8);
            assertThrows(IllegalStateException.class, parsed::rawPassBytes);
            assertThrows(IllegalStateException.class, parsed::manifestHash);
        }

        // inspectFile verifies SHA-256 and rejects symlinks & SHA-256 mismatch.
        Path tmpDir = Files.createTempDirectory("watch-wallet-pkg-");
        try {
            Path passFile = tmpDir.resolve("valid.pkpass");
            Files.write(passFile, pkpass);
            String sha = DurableFileIo.computeBytesSha256Hex(pkpass);
            try (WatchWalletPassPackage.WireSyncInput fromFile =
                         WatchWalletPassPackage.inspectFile(passFile, sha)) {
                assertEquals("Example Air", fromFile.summary().organizationName());
            }
            WatchWalletPassPackage.ValidationException badSha = assertThrows(
                    WatchWalletPassPackage.ValidationException.class,
                    () -> WatchWalletPassPackage.inspectFile(
                            passFile, "0000000000000000000000000000000000000000000000000000000000000000"));
            assertEquals("SHA256_MISMATCH", badSha.errorCode);

            Path symlink = tmpDir.resolve("link.pkpass");
            Files.createSymbolicLink(symlink, passFile);
            WatchWalletPassPackage.ValidationException symEx = assertThrows(
                    WatchWalletPassPackage.ValidationException.class,
                    () -> WatchWalletPassPackage.inspectFile(symlink, sha));
            assertEquals("SYMLINK_REJECTED", symEx.errorCode);

            Path empty = tmpDir.resolve("empty.pkpass");
            Files.write(empty, new byte[0]);
            WatchWalletPassPackage.ValidationException emptyEx = assertThrows(
                    WatchWalletPassPackage.ValidationException.class,
                    () -> WatchWalletPassPackage.inspectFile(empty, null));
            assertEquals("EMPTY_FILE", emptyEx.errorCode);
        } finally {
            DurableFileIo.deleteTreeWindowsSafe(tmpDir);
        }

        // Rejection cases:
        // 1. Tampered SHA-1 in manifest.json
        byte[] tampered = buildRawZip(Map.of(
                "pass.json", "{\"formatVersion\":1,\"passTypeIdentifier\":\"pass.com.t\",\"serialNumber\":\"1\",\"organizationName\":\"O\",\"description\":\"D\"}".getBytes(StandardCharsets.UTF_8),
                "manifest.json", "{\"pass.json\":\"0000000000000000000000000000000000000000\"}".getBytes(StandardCharsets.UTF_8),
                "signature", new byte[] {1, 2, 3}));
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(tampered)).errorCode);

        // 2. Zip-slip entry "../evil"
        byte[] zipSlip = buildRawZip(Map.of(
                "../evil.txt", "boom".getBytes(StandardCharsets.UTF_8),
                "pass.json", "{}".getBytes(StandardCharsets.UTF_8),
                "manifest.json", "{}".getBytes(StandardCharsets.UTF_8),
                "signature", new byte[] {1}));
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(zipSlip)).errorCode);

        // 3. Missing signature
        byte[] passJsonBytes = "{\"formatVersion\":1,\"passTypeIdentifier\":\"pass.com.t\",\"serialNumber\":\"1\",\"organizationName\":\"O\",\"description\":\"D\"}"
                .getBytes(StandardCharsets.UTF_8);
        String passSha1 = sha1Hex(passJsonBytes);
        byte[] noSig = buildRawZip(Map.of(
                "pass.json", passJsonBytes,
                "manifest.json", ("{\"pass.json\":\"" + passSha1 + "\"}").getBytes(StandardCharsets.UTF_8)));
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(noSig)).errorCode);

        // 4. manifest.json listed inside manifest.json
        byte[] selfRefManifest = buildRawZip(Map.of(
                "pass.json", passJsonBytes,
                "manifest.json", ("{\"pass.json\":\"" + passSha1 + "\",\"manifest.json\":\"" + passSha1 + "\"}")
                        .getBytes(StandardCharsets.UTF_8),
                "signature", new byte[] {1}));
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(selfRefManifest)).errorCode);

        // 5. > 8 MiB compressed payload rejected immediately
        byte[] huge = new byte[WatchWalletPassPackage.MAX_PKPASS_BYTES + 1];
        assertEquals("OVERSIZED",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(huge)).errorCode);

        // 6. POSIX symlink entry inside ZIP rejected via Central Directory inspection (UNIX=3 & Darwin=19)
        byte[] zipWithUnixSymlink = buildSinglePosixSymlinkZip(3, "pass.json");
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(zipWithUnixSymlink)).errorCode);
        byte[] zipWithDarwinSymlink = buildSinglePosixSymlinkZip(19, "pass.json");
        assertEquals("INVALID_PKPASS",
                assertThrows(WatchWalletPassPackage.ValidationException.class,
                        () -> WatchWalletPassPackage.parseBytes(zipWithDarwinSymlink)).errorCode);
    }

    @Test
    public void protobufCodecsAndIpcJsonCodecsRoundTripExactContract() {
        UUID changeUuid = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-111111111111");
        byte[] hash32 = new byte[32];
        Arrays.fill(hash32, (byte) 0x5A);
        byte[] mh20 = new byte[20];
        Arrays.fill(mh20, (byte) 0x33);

        // Type 40 Add with changeType == 0 MUST be written on wire and round-trip cleanly.
        try (WatchWalletSyncCodec.PassSyncStateItem item = new WatchWalletSyncCodec.PassSyncStateItem(
                "pass.com.example.card",
                "SER-42".getBytes(StandardCharsets.UTF_8),
                Integer.valueOf(7),
                mh20,
                List.of(new WatchWalletSyncCodec.ManifestEntry("pass.json", "AABBCCDDEEFF00112233445566778899AABBCCDD")));
             WatchWalletSyncCodec.PassSyncStateChange orig = new WatchWalletSyncCodec.PassSyncStateChange(
                     changeUuid, hash32, Integer.valueOf(1),
                     WatchWalletSyncCodec.CHANGE_TYPE_ADD,
                     item.computeUniqueId(),
                     item, new byte[] {1, 2, 3, 4},
                     Integer.valueOf(0), Integer.valueOf(2), null)) {
            byte[] encoded = WatchWalletSyncCodec.encodePassSyncStateChange(orig);
            try (WatchWalletSyncCodec.PassSyncStateChange dec =
                         WatchWalletSyncCodec.decodePassSyncStateChange(encoded)) {
                assertEquals(changeUuid, dec.changeUuid);
                assertArrayEquals(hash32, dec.lastKnownReconciledHash());
                assertEquals(Integer.valueOf(1), dec.lastKnownReconciledHashVersion);
                assertEquals(WatchWalletSyncCodec.CHANGE_TYPE_ADD, dec.changeType);
                assertEquals(orig.uniqueId, dec.uniqueId);
                assertNotNull(dec.syncStateItem);
                assertEquals(Integer.valueOf(7), dec.syncStateItem.sequenceCounter());
                assertArrayEquals(mh20, dec.syncStateItem.manifestHash());
                assertEquals(1, dec.syncStateItem.manifestEntries().size());
                assertEquals("AABBCCDDEEFF00112233445566778899AABBCCDD",
                        dec.syncStateItem.manifestEntries().get(0).fileHash());
                assertArrayEquals(new byte[] {1, 2, 3, 4}, dec.passData());
                assertEquals(Integer.valueOf(0), dec.passSegmentIndex);
                assertEquals(Integer.valueOf(2), dec.passSegmentTotal);
            }
        }

        // Type 41: absent changeAccepted MUST default to true!
        ByteArrayOutputStream t41Minimal = new ByteArrayOutputStream();
        byte[] uuidRaw = WatchWalletSyncCodec.uuidToBytes(changeUuid);
        t41Minimal.write(0x0A); // field 1 bytes
        t41Minimal.write(16);
        t41Minimal.write(uuidRaw, 0, 16);
        WatchWalletSyncCodec.PassSyncStateChangeProcessed dec41Min =
                WatchWalletSyncCodec.decodePassSyncStateChangeProcessed(t41Minimal.toByteArray());
        assertEquals(changeUuid, dec41Min.acceptedChangeUuid());
        assertTrue("Absent changeAccepted must default to true", dec41Min.changeAccepted());
        assertFalse(dec41Min.fullPassRequired());

        byte[] t41Full = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                new WatchWalletSyncCodec.PassSyncStateChangeProcessed(changeUuid, false, true));
        WatchWalletSyncCodec.PassSyncStateChangeProcessed dec41Full =
                WatchWalletSyncCodec.decodePassSyncStateChangeProcessed(t41Full);
        assertFalse(dec41Full.changeAccepted());
        assertTrue(dec41Full.fullPassRequired());

        // Type 42 with libraryPassSyncState == null
        byte[] t42NullLib;
        try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized u =
                     new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(hash32, null, Integer.valueOf(1))) {
            t42NullLib = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(u);
        }
        try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized dec42 =
                     WatchWalletSyncCodec.decodePassSyncReconciledStateUnrecognized(t42NullLib)) {
            assertArrayEquals(hash32, dec42.unrecognizedReconciledStateHash());
            assertNull(dec42.libraryPassSyncState);
            assertEquals(Integer.valueOf(1), dec42.unrecognizedReconciledStateVersion);
        }

        // Type 43 round-trip
        try (WatchWalletSyncCodec.PassSyncState emptyV0 = new WatchWalletSyncCodec.PassSyncState(List.of(), Integer.valueOf(0));
             WatchWalletSyncCodec.PassSyncProposedReconciledState p43 =
                     new WatchWalletSyncCodec.PassSyncProposedReconciledState(emptyV0)) {
            byte[] encoded43 = WatchWalletSyncCodec.encodePassSyncProposedReconciledState(p43);
            try (WatchWalletSyncCodec.PassSyncProposedReconciledState dec43 =
                         WatchWalletSyncCodec.decodePassSyncProposedReconciledState(encoded43)) {
                assertNotNull(dec43.proposedReconciledState);
                assertTrue(dec43.proposedReconciledState.items().isEmpty());
                assertEquals(Integer.valueOf(0), dec43.proposedReconciledState.version());
            }
        }

        // Type 44: empty 0-byte protobuf when 0 passes, 32-byte hash when non-empty
        try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted empty44 =
                     new WatchWalletSyncCodec.PassSyncReconciledStateAccepted(null)) {
            byte[] encodedEmpty44 = WatchWalletSyncCodec.encodePassSyncReconciledStateAccepted(empty44);
            assertEquals(0, encodedEmpty44.length);
            try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted decEmpty44 =
                         WatchWalletSyncCodec.decodePassSyncReconciledStateAccepted(encodedEmpty44)) {
                assertNull(decEmpty44.reconciledStateHash());
            }
        }
        try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted nonEmpty44 =
                     new WatchWalletSyncCodec.PassSyncReconciledStateAccepted(hash32)) {
            byte[] encoded44 = WatchWalletSyncCodec.encodePassSyncReconciledStateAccepted(nonEmpty44);
            try (WatchWalletSyncCodec.PassSyncReconciledStateAccepted dec44 =
                         WatchWalletSyncCodec.decodePassSyncReconciledStateAccepted(encoded44)) {
                assertArrayEquals(hash32, dec44.reconciledStateHash());
            }
        }

        // Type 109 round-trip
        byte[] t109 = WatchWalletSyncCodec.encodeRemotePasscodeStateResponse(
                new WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse(true, false, false));
        WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse dec109 =
                WatchWalletSyncCodec.decodeRemotePasscodeStateResponse(t109);
        assertTrue(dec109.hasPasscodeSet());
        assertFalse(dec109.isPasscodeLocked());
        assertFalse(dec109.hasErrorData());

        // Wallet IPC JSON round-trip + PII rejection
        WatchWalletSyncCodec.PassItem passItem = new WatchWalletSyncCodec.PassItem(
                "AAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "pass.com.example.boarding",
                "Example Air",
                "Boarding Pass",
                "Example Air",
                "boardingPass",
                "2027-01-01T00:00:00Z",
                true,
                false,
                42_150L,
                WatchWalletSyncCodec.SOURCE_COMPANION);
        WatchWalletSyncCodec.WalletSnapshot walletSnap = new WatchWalletSyncCodec.WalletSnapshot(
                1, PAIR, EPOCH, 3L, 1_735_250_000_000L,
                WatchWalletSyncCodec.SyncPhase.SYNCED, true, 1, 1, null, null, 0, List.of(passItem));
        String walletJson = WatchWalletSyncCodec.encodeWalletJson(walletSnap);
        assertEquals(walletSnap, WatchWalletSyncCodec.decodeWalletJson(walletJson));
        assertThrows(IllegalArgumentException.class, () -> WatchWalletSyncCodec.decodeWalletJson(
                walletJson.replace("\"hasNfc\":false", "\"hasNfc\":false,\"serialNumber\":\"LEAK\"")));

        // Readiness IPC JSON round-trip + mergeReadinessSnapshots
        WatchWalletSyncCodec.ReadinessSnapshot liveReadiness = new WatchWalletSyncCodec.ReadinessSnapshot(
                1, PAIR, EPOCH, 2L, 1_735_250_000_000L,
                true, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE,
                WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
                true, false, true, 1, 4L, 0L, false, 0,
                0L, null, null, null, null, false, null);
        WatchReadinessProbe.ProbeResult probe = new WatchReadinessProbe.ProbeResult(
                1_735_250_000_500L, true, true, true, false, true, "PROBE_FAILED");
        WatchWalletSyncCodec.ReadinessSnapshot merged =
                WatchWalletSyncCodec.mergeReadinessSnapshots(liveReadiness, probe, 5L, 1_735_250_001_000L);
        assertEquals(PAIR, merged.pair());
        assertEquals(Boolean.TRUE, merged.hasPasscodeSet());
        assertEquals(Boolean.TRUE, merged.applePayEndpointReachable());
        assertEquals(Boolean.FALSE, merged.appStoreCdnReachable());
        assertTrue(merged.probeViaSocksProxy());
        assertEquals("PROBE_FAILED", merged.lastProbeErrorCode());
        String readinessJson = WatchWalletSyncCodec.encodeReadinessJson(merged);
        assertEquals(merged, WatchWalletSyncCodec.decodeReadinessJson(readinessJson));

        // Offline merge (live == null) keeps probe results and sets pair/epoch == null.
        WatchWalletSyncCodec.ReadinessSnapshot offlineMerged =
                WatchWalletSyncCodec.mergeReadinessSnapshots(null, probe, 6L, 1_735_250_002_000L);
        assertNull(offlineMerged.pair());
        assertNull(offlineMerged.epoch());
        assertFalse(offlineMerged.passcodeKnown());
        assertNull(offlineMerged.hasPasscodeSet());
        assertEquals(Boolean.TRUE, offlineMerged.applePayEndpointReachable());
        assertEquals(offlineMerged, WatchWalletSyncCodec.decodeReadinessJson(
                WatchWalletSyncCodec.encodeReadinessJson(offlineMerged)));
        assertThrows(IllegalArgumentException.class, () ->
                WatchWalletSyncCodec.decodeLiveReadinessJson(
                        WatchWalletSyncCodec.encodeReadinessJson(offlineMerged)));

        // Command validation + OperationalCommandPolicy
        String token = "11111111-2222-4333-8444-555555555555";
        String sha = "a".repeat(64);
        assertTrue(OperationalCommandPolicy.isAllowed(WatchWalletSyncCodec.COMMAND_SYNC));
        assertTrue(OperationalCommandPolicy.isAllowed(WatchWalletSyncCodec.COMMAND_READINESS_REFRESH));
        assertTrue(OperationalCommandPolicy.isAllowed(WatchWalletSyncCodec.addCommand(token, sha)));
        assertTrue(OperationalCommandPolicy.isAllowed(
                WatchWalletSyncCodec.removeCommand("AAAAAAAAAAAAAAAAAAAAAAAAAAA=")));
        assertFalse(OperationalCommandPolicy.isAllowed("WATCH_WALLET_REMOVE:not-canonical"));
        assertFalse(OperationalCommandPolicy.isAllowed("WATCH_WALLET_ADD:bad:sha"));
    }

    @Test
    public void syncSessionReconcilesAddsUpdatesRemovesSegmentsAndRecoversVersionFallback() throws Exception {
        SecureRandom deterministic = DeterministicSecureRandom.incrementing(42);
        try (WatchWalletSyncSession session = new WatchWalletSyncSession(PAIR, EPOCH, deterministic)) {
            // 1. Start sync -> Type 43 empty at v1
            UUID reqSync = UUID.randomUUID();
            try (WatchWalletSyncSession.StepOutput step1 = session.startSync(reqSync, 1_000L, 10_000L)) {
                assertEquals(1, step1.outboundMessages().size());
                assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE,
                        step1.outboundMessages().get(0).protobufType);
                try (WatchWalletSyncCodec.PassSyncProposedReconciledState p =
                             WatchWalletSyncCodec.decodePassSyncProposedReconciledState(
                                     step1.outboundMessages().get(0).payload())) {
                    assertEquals(Integer.valueOf(1), p.proposedReconciledState.version());
                    assertTrue(p.proposedReconciledState.items().isEmpty());
                }
            }

            // 2. Watch rejects Type 43 with Type 42 libraryPassSyncState == null -> fallback v1 -> v0!
            byte[] t42Null;
            try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized u =
                         new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(null, null, Integer.valueOf(1))) {
                t42Null = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(u);
            }
            try (WatchWalletSyncSession.StepOutput fallbackStep =
                         session.onInboundProtobuf(WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED,
                                 t42Null, 1_100L, 10_100L)) {
                assertEquals(0, session.syncStateVersion());
                assertEquals(1, fallbackStep.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncProposedReconciledState p =
                             WatchWalletSyncCodec.decodePassSyncProposedReconciledState(
                                     fallbackStep.outboundMessages().get(0).payload())) {
                    assertEquals(Integer.valueOf(0), p.proposedReconciledState.version());
                }
            }

            // 3. Watch accepts empty state with 0-byte Type 44 -> SYNC completes!
            try (WatchWalletSyncSession.StepOutput acceptedStep =
                         session.onInboundProtobuf(WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED,
                                 new byte[0], 1_200L, 10_200L)) {
                assertTrue(session.isReconciled());
                assertEquals(1, acceptedStep.completedRequests().size());
                assertEquals(reqSync, acceptedStep.completedRequests().get(0).requestId());
                assertTrue(acceptedStep.completedRequests().get(0).success());
                assertEquals(WatchWalletSyncCodec.SyncPhase.SYNCED, session.snapshot().syncPhase());
            }

            // 4. Add large (> 1 MiB) .pkpass -> verifies FULL-METADATA 1 MiB segmentation across all segments!
            byte[] bigPkpass = buildValidPkpass(
                    "pass.com.example.big", "SER-BIG-1", "Big Org", "Big Event",
                    null, "eventTicket", null, null, null, null,
                    false, false, false, WatchWalletSyncSession.SEGMENT_BYTES + 200_000);
            assertTrue("Expected > 1 MiB .pkpass for segmentation test",
                    bigPkpass.length > WatchWalletSyncSession.SEGMENT_BYTES);
            WatchWalletPassPackage.WireSyncInput bigInput = WatchWalletPassPackage.parseBytes(bigPkpass);
            String bigUniqueId = bigInput.uniqueId();
            UUID reqAddBig = UUID.randomUUID();
            UUID addChangeUuid;
            try (WatchWalletSyncSession.StepOutput addStep =
                         session.startAddPass(reqAddBig, bigInput, 2_000L, 11_000L)) {
                assertEquals("Expected 2 full-metadata 1 MiB segments", 2, addStep.outboundMessages().size());
                assertTrue(session.hasActiveTransfer());
                ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
                addChangeUuid = null;
                for (int i = 0; i < 2; i++) {
                    WatchWalletSyncSession.OutboundMessage segMsg = addStep.outboundMessages().get(i);
                    assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, segMsg.protobufType);
                    try (WatchWalletSyncCodec.PassSyncStateChange seg =
                                 WatchWalletSyncCodec.decodePassSyncStateChange(segMsg.payload())) {
                        if (i == 0) {
                            addChangeUuid = seg.changeUuid;
                        } else {
                            assertEquals(addChangeUuid, seg.changeUuid);
                        }
                        assertNull("Empty baseline must omit lastKnownReconciledPassSyncStateHash",
                                seg.lastKnownReconciledHash());
                        assertEquals(Integer.valueOf(0), seg.lastKnownReconciledHashVersion);
                        assertEquals(WatchWalletSyncCodec.CHANGE_TYPE_ADD, seg.changeType);
                        assertEquals(bigUniqueId, seg.uniqueId);
                        assertNotNull("EVERY segment MUST repeat syncStateItem", seg.syncStateItem);
                        assertEquals(Integer.valueOf(i), seg.passSegmentIndex);
                        assertEquals(Integer.valueOf(2), seg.passSegmentTotal);
                        byte[] part = seg.passData();
                        reassembled.write(part, 0, part.length);
                    }
                }
                assertArrayEquals(bigPkpass, reassembled.toByteArray());
            }

            // Watch ACKs Add with Type 41 (omitted changeAccepted defaults to true).
            byte[] ackAdd = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                    new WatchWalletSyncCodec.PassSyncStateChangeProcessed(addChangeUuid, true, false));
            try (WatchWalletSyncSession.StepOutput ackStep =
                         session.onInboundProtobuf(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                                 ackAdd, 2_500L, 11_500L)) {
                assertEquals(1, ackStep.completedRequests().size());
                assertTrue(ackStep.completedRequests().get(0).success());
                assertEquals(1, session.snapshot().passCount());
                assertEquals(bigUniqueId, session.snapshot().passes().get(0).uniqueId());
                assertNotNull(session.currentSyncStateHash());
                assertTrue("WireSyncInput must be wiped after Add completes", bigInput.isDestroyed());
            }

            // 5. Update same pass -> changeType == UPDATE (1) and carries 32-byte lastKnownReconciledHash!
            byte[] updatedPkpass = buildValidPkpass(
                    "pass.com.example.big", "SER-BIG-1", "Big Org Updated", "Big Event Updated",
                    null, "eventTicket", null, null, null, null,
                    false, false, false, 0);
            UUID reqUpdate = UUID.randomUUID();
            UUID updateChangeUuid;
            byte[] expectedPrevHash = session.currentSyncStateHash();
            try (WatchWalletSyncSession.StepOutput updStep =
                         session.startAddPass(reqUpdate, WatchWalletPassPackage.parseBytes(updatedPkpass),
                                 3_000L, 12_000L)) {
                assertEquals(1, updStep.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncStateChange ch =
                             WatchWalletSyncCodec.decodePassSyncStateChange(updStep.outboundMessages().get(0).payload())) {
                    updateChangeUuid = ch.changeUuid;
                    assertEquals(WatchWalletSyncCodec.CHANGE_TYPE_UPDATE, ch.changeType);
                    assertArrayEquals(expectedPrevHash, ch.lastKnownReconciledHash());
                    assertNull(ch.passSegmentIndex);
                    assertNull(ch.passSegmentTotal);
                }
            }
            byte[] ackUpd = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                    new WatchWalletSyncCodec.PassSyncStateChangeProcessed(updateChangeUuid, true, false));
            try (WatchWalletSyncSession.StepOutput ignored =
                         session.onInboundProtobuf(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                                 ackUpd, 3_200L, 12_200L)) {
                assertEquals("Big Org Updated", session.snapshot().passes().get(0).organizationName());
            }

            // 6. Inbound segmented Type 40 from Watch + unknown non-canonical uniqueID skip!
            byte[] watchPkpass = buildValidPkpass(
                    "pass.com.watch.ticket", "W-SER-1", "Watch Theater", "VIP Ticket",
                    null, "eventTicket", null, null, null, null,
                    false, false, false, 0);
            UUID watchChangeUuid = UUID.randomUUID();
            byte[] baseHash = session.currentSyncStateHash();
            int split = watchPkpass.length / 2;
            try (WatchWalletPassPackage.WireSyncInput watchParsed = WatchWalletPassPackage.parseBytes(watchPkpass);
                 WatchWalletSyncCodec.PassSyncStateItem watchItem = watchParsed.toSyncStateItem();
                 WatchWalletSyncCodec.PassSyncStateChange seg0 = new WatchWalletSyncCodec.PassSyncStateChange(
                         watchChangeUuid, baseHash, Integer.valueOf(0),
                         WatchWalletSyncCodec.CHANGE_TYPE_ADD, watchParsed.uniqueId(),
                         watchItem, Arrays.copyOfRange(watchPkpass, 0, split),
                         Integer.valueOf(0), Integer.valueOf(2), null);
                 WatchWalletSyncCodec.PassSyncStateChange seg1 = new WatchWalletSyncCodec.PassSyncStateChange(
                         watchChangeUuid, baseHash, Integer.valueOf(0),
                         WatchWalletSyncCodec.CHANGE_TYPE_ADD, watchParsed.uniqueId(),
                         watchItem, Arrays.copyOfRange(watchPkpass, split, watchPkpass.length),
                         Integer.valueOf(1), Integer.valueOf(2), null)) {
                try (WatchWalletSyncSession.StepOutput s0 = session.onInboundProtobuf(
                        WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                        WatchWalletSyncCodec.encodePassSyncStateChange(seg0), 4_000L, 13_000L)) {
                    assertTrue(s0.outboundMessages().isEmpty());
                }
                try (WatchWalletSyncSession.StepOutput s1 = session.onInboundProtobuf(
                        WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                        WatchWalletSyncCodec.encodePassSyncStateChange(seg1), 4_100L, 13_100L)) {
                    assertEquals(1, s1.outboundMessages().size());
                    assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                            s1.outboundMessages().get(0).protobufType);
                    assertEquals(2, session.snapshot().passCount());
                    assertEquals(WatchWalletSyncCodec.SOURCE_WATCH, session.snapshot().passes().get(1).source());
                }
            }

            // Unknown/non-canonical Watch uniqueID is skipped in UI summary while keeping syncStateHash parity!
            byte[] beforeUnknownHash = session.currentSyncStateHash();
            byte[] customMh = new byte[20];
            Arrays.fill(customMh, (byte) 0x77);
            try (WatchWalletSyncCodec.PassSyncStateItem sysItem = new WatchWalletSyncCodec.PassSyncStateItem(
                    "pass.com.apple.system", "SYS-1".getBytes(StandardCharsets.UTF_8), null, customMh, List.of());
                 WatchWalletSyncCodec.PassSyncStateChange sysChange = new WatchWalletSyncCodec.PassSyncStateChange(
                         UUID.randomUUID(), beforeUnknownHash, Integer.valueOf(0),
                         WatchWalletSyncCodec.CHANGE_TYPE_ADD, "watch-internal-non-canonical-id",
                         sysItem, null, null, null, null)) {
                try (WatchWalletSyncSession.StepOutput sysOut = session.onInboundProtobuf(
                        WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                        WatchWalletSyncCodec.encodePassSyncStateChange(sysChange), 4_200L, 13_200L)) {
                    assertEquals(1, sysOut.outboundMessages().size());
                    assertEquals(2, session.snapshot().passCount());
                    assertFalse("syncStateHash must incorporate non-canonical item's manifestHash",
                            Arrays.equals(beforeUnknownHash, session.currentSyncStateHash()));
                }
            }

            // No-op types 7, 31, 45 never fail the session.
            for (int noopType : new int[] {
                    WatchWalletSyncCodec.TYPE_CATALOG_CHANGED,
                    WatchWalletSyncCodec.TYPE_PASS_SETTINGS_CHANGED,
                    WatchWalletSyncCodec.TYPE_ASSOCIATED_DATA_REQUEST}) {
                try (WatchWalletSyncSession.StepOutput noop =
                             session.onInboundProtobuf(noopType, new byte[] {1, 2}, 4_300L, 13_300L)) {
                    assertTrue(noop.outboundMessages().isEmpty());
                }
            }

            // 7. Remove pass -> changeType == REMOVE (2), syncStateItem == null, passData == null
            UUID reqRemove = UUID.randomUUID();
            UUID remChangeUuid;
            try (WatchWalletSyncSession.StepOutput remStep =
                         session.startRemovePass(reqRemove, bigUniqueId, 5_000L, 14_000L)) {
                assertEquals(1, remStep.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncStateChange ch =
                             WatchWalletSyncCodec.decodePassSyncStateChange(remStep.outboundMessages().get(0).payload())) {
                    remChangeUuid = ch.changeUuid;
                    assertEquals(WatchWalletSyncCodec.CHANGE_TYPE_REMOVE, ch.changeType);
                    assertNull(ch.syncStateItem);
                    assertNull(ch.passData());
                }
            }
            byte[] ackRem = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                    new WatchWalletSyncCodec.PassSyncStateChangeProcessed(remChangeUuid, true, false));
            try (WatchWalletSyncSession.StepOutput ackRemStep =
                         session.onInboundProtobuf(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                                 ackRem, 5_200L, 14_200L)) {
                assertTrue(ackRemStep.completedRequests().get(0).success());
                assertEquals(1, session.snapshot().passCount());
            }

            // 8. 60-second timeout expiry -> WALLET_SYNC_TIMEOUT
            UUID reqTimeout = UUID.randomUUID();
            try (WatchWalletSyncSession.StepOutput ignored = session.startSync(reqTimeout, 10_000L, 20_000L)) {
                assertTrue(session.hasActiveTransfer());
            }
            try (WatchWalletSyncSession.StepOutput timedOut = session.tick(10_000L + 60_000L, 80_000L)) {
                assertEquals(1, timedOut.completedRequests().size());
                assertEquals(reqTimeout, timedOut.completedRequests().get(0).requestId());
                assertFalse(timedOut.completedRequests().get(0).success());
                assertEquals("WALLET_SYNC_TIMEOUT", timedOut.completedRequests().get(0).errorCode());
                assertEquals("WALLET_SYNC_TIMEOUT", session.snapshot().lastErrorCode());
                assertEquals(WatchWalletSyncCodec.SyncPhase.ERROR, session.snapshot().syncPhase());
            }
        }
    }

    @Test
    public void internetRelayTelemetryReadinessProbeAndDispatcherOfflinePersistence() throws Exception {
        // 1. SocksProxyConfig.hostRulesCount()
        WatchInternetRelaySession.SocksProxyConfig socksDisabled = WatchInternetRelaySession.SocksProxyConfig.DISABLED;
        assertEquals(0, socksDisabled.hostRulesCount());
        WatchInternetRelaySession.SocksProxyConfig socksRules = WatchInternetRelaySession.SocksProxyConfig.parse(
                "socks5://127.0.0.1:1080", "bag.itunes.apple.com,*.mzstatic.com");
        assertTrue(socksRules.isEnabled());
        assertEquals(2, socksRules.hostRulesCount());
        WatchInternetRelaySession.SocksProxyConfig socksAll = WatchInternetRelaySession.SocksProxyConfig.parse(
                "127.0.0.1:1080", "*");
        assertEquals(1, socksAll.hostRulesCount());

        // 2. WatchReadinessProbe: all reachable, APNs 5223 -> 443 fallback, outage, SOCKS flag
        AtomicInteger apns5223Hits = new AtomicInteger();
        AtomicInteger apns443Hits = new AtomicInteger();
        WatchInternetRelaySession.UpstreamDialer fallbackDialer = (host, port, timeoutMs) -> {
            if (WatchReadinessProbe.APNS_HOST.equals(host) && port == WatchReadinessProbe.APNS_PRIMARY_PORT) {
                apns5223Hits.incrementAndGet();
                throw new IOException("Port 5223 blocked");
            }
            if (WatchReadinessProbe.APNS_HOST.equals(host) && port == WatchReadinessProbe.APNS_FALLBACK_PORT) {
                apns443Hits.incrementAndGet();
            }
            return new Socket();
        };
        WatchReadinessProbe.ProbeResult okWithFallback =
                WatchReadinessProbe.probe(fallbackDialer, socksRules, () -> 1_735_250_005_000L);
        assertEquals(1, apns5223Hits.get());
        assertEquals(1, apns443Hits.get());
        assertTrue(okWithFallback.applePayEndpointReachable());
        assertTrue(okWithFallback.apnsEndpointReachable());
        assertTrue(okWithFallback.appStoreBagReachable());
        assertTrue(okWithFallback.appStoreCdnReachable());
        assertTrue("SOCKS matches bag.itunes.apple.com", okWithFallback.probeViaSocksProxy());
        assertNull(okWithFallback.lastProbeErrorCode());

        WatchReadinessProbe.ProbeResult outage = WatchReadinessProbe.probe(
                (host, port, timeoutMs) -> {
                    if (WatchReadinessProbe.APPLE_PAY_HOST.equals(host)) {
                        throw new IOException("Unreachable");
                    }
                    return new Socket();
                },
                WatchInternetRelaySession.SocksProxyConfig.DISABLED,
                () -> 1_735_250_006_000L);
        assertFalse(outage.applePayEndpointReachable());
        assertTrue(outage.apnsEndpointReachable());
        assertFalse(outage.probeViaSocksProxy());
        assertEquals("PROBE_FAILED", outage.lastProbeErrorCode());

        // 3. BridgeIpcDispatcher: disconnect clears live wallet & live readiness, preserves probe!
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        try {
            dispatcher.updateConnectionState(true, "Apple Watch");
            WatchWalletSyncCodec.WalletSnapshot walletSnap = new WatchWalletSyncCodec.WalletSnapshot(
                    1, PAIR, EPOCH, 1L, 1_735_250_000_000L,
                    WatchWalletSyncCodec.SyncPhase.SYNCED, true, 1, 0, null, null, 0, List.of());
            WatchWalletSyncCodec.ReadinessSnapshot liveSnap = new WatchWalletSyncCodec.ReadinessSnapshot(
                    1, PAIR, EPOCH, 1L, 1_735_250_000_000L,
                    true, Boolean.TRUE, Boolean.FALSE, null,
                    WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
                    true, false, true, 0, 2L, 0L, false, 0,
                    0L, null, null, null, null, false, null);
            dispatcher.observeWatchWallet(walletSnap);
            dispatcher.observeWatchReadinessLive(liveSnap);
            dispatcher.observeWatchReadinessProbe(okWithFallback);

            assertNotNull(dispatcher.watchWallet(PAIR, EPOCH));
            WatchWalletSyncCodec.ReadinessSnapshot onlineMerged =
                    dispatcher.mergedWatchReadinessSnapshot(PAIR, EPOCH);
            assertTrue(onlineMerged.passcodeKnown());
            assertTrue(onlineMerged.proxyAnnouncementAcknowledged());
            assertEquals(Boolean.TRUE, onlineMerged.applePayEndpointReachable());

            // Disconnect: wallet cleared, live readiness cleared, probe preserved!
            dispatcher.updateConnectionState(false, "Apple Watch");
            assertNull(dispatcher.watchWallet(PAIR, EPOCH));
            assertNull(dispatcher.watchReadinessLive(PAIR, EPOCH));
            WatchWalletSyncCodec.ReadinessSnapshot offlineMerged =
                    dispatcher.mergedWatchReadinessSnapshot(null, null);
            assertNull(offlineMerged.pair());
            assertFalse(offlineMerged.passcodeKnown());
            assertFalse(offlineMerged.proxyAnnouncementAcknowledged());
            assertEquals(1_735_250_005_000L, offlineMerged.lastProbeAtMs());
            assertEquals(Boolean.TRUE, offlineMerged.applePayEndpointReachable());
        } finally {
            dispatcher.updateConnectionState(false, "Apple Watch");
            dispatcher.clearWatchWallet();
            dispatcher.clearWatchReadinessAll();
        }
    }

    @Test
    public void internetRelaySingleIncrementFailureCounterOnFailedFlow() throws Exception {
        byte[] localD = new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};
        byte[] remoteD = new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2};
        byte[] localC = new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 1};
        byte[] remoteC = new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 2};

        try (WatchInternetRelaySession relay = new WatchInternetRelaySession(
                localD, remoteD, localC, remoteC,
                ShoesProxyCodec.PROXY_PORT,
                DeterministicSecureRandom.incrementing(7),
                (host, port, timeoutMs) -> { throw new IOException("Refused"); },
                msg -> {})) {
            int watchPort = 51000;
            // Send SYN from Watch to Shoes proxy port.
            byte[] syn = Ipv6TcpPacketCodec.encode(
                    remoteD, localD, watchPort, ShoesProxyCodec.PROXY_PORT,
                    1000L, 0L, Ipv6TcpPacketCodec.FLAG_SYN, 65535, 0, new byte[0], new byte[0]);
            assertTrue(relay.accept(new NormalLinkPipeSession.DeliveredIp(
                    OrdinaryIkeAuth.DataClass.CLASS_D, true, syn)));
            List<byte[]> out = new ArrayList<>();
            relay.pollPackets((dc, pkt) -> {
                out.add(pkt.clone());
                return true;
            });
            assertFalse(out.isEmpty());
            long synAckSeq;
            try (Ipv6TcpPacketCodec.Packet synAck = Ipv6TcpPacketCodec.decode(out.get(0))) {
                synAckSeq = synAck.sequence;
            }
            // Send ACK + invalid Shoes header bytes -> triggers header_invalid single-increment failure.
            byte[] badHeader = new byte[] {0x00, 0x02, (byte) 0xFF, (byte) 0xFF};
            byte[] ackWithBad = Ipv6TcpPacketCodec.encode(
                    remoteD, localD, watchPort, ShoesProxyCodec.PROXY_PORT,
                    1001L, (synAckSeq + 1L) & 0xFFFF_FFFFL,
                    Ipv6TcpPacketCodec.FLAG_ACK | Ipv6TcpPacketCodec.FLAG_PSH,
                    65535, 0, new byte[0], badHeader);
            assertTrue(relay.accept(new NormalLinkPipeSession.DeliveredIp(
                    OrdinaryIkeAuth.DataClass.CLASS_D, true, ackWithBad)));
            // Send FIN after failure to confirm failure counter is NOT double-incremented!
            byte[] fin = Ipv6TcpPacketCodec.encode(
                    remoteD, localD, watchPort, ShoesProxyCodec.PROXY_PORT,
                    1001L + badHeader.length, (synAckSeq + 1L) & 0xFFFF_FFFFL,
                    Ipv6TcpPacketCodec.FLAG_ACK | Ipv6TcpPacketCodec.FLAG_FIN,
                    65535, 0, new byte[0], new byte[0]);
            assertTrue(relay.accept(new NormalLinkPipeSession.DeliveredIp(
                    OrdinaryIkeAuth.DataClass.CLASS_D, true, fin)));
            relay.pollPackets((dc, pkt) -> true);

            WatchInternetRelaySession.TelemetrySnapshot telemetry = relay.telemetry(false, true);
            assertTrue(telemetry.enabled());
            assertTrue(telemetry.proxyAnnouncementAcknowledged());
            assertEquals(0L, telemetry.totalFlowsConnected());
            assertEquals(1L, telemetry.totalFlowsFailed());
        }
    }

    @Test
    public void type42NullRecoveryAfterAddingPassProposesEmptyAtV1ThenFallsBackToV0() throws Exception {
        SecureRandom deterministic = DeterministicSecureRandom.incrementing(99);
        try (WatchWalletSyncSession session = new WatchWalletSyncSession(PAIR, EPOCH, deterministic)) {
            // 1. Reconcile empty {} at v1.
            UUID reqSync = UUID.randomUUID();
            try (WatchWalletSyncSession.StepOutput syncOut = session.startSync(reqSync, 1_000L, 10_000L)) {
                assertEquals(1, syncOut.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncProposedReconciledState p =
                             WatchWalletSyncCodec.decodePassSyncProposedReconciledState(
                                     syncOut.outboundMessages().get(0).payload())) {
                    assertEquals(Integer.valueOf(1), p.proposedReconciledState.version());
                    assertTrue(p.proposedReconciledState.items().isEmpty());
                }
            }
            try (WatchWalletSyncSession.StepOutput accepted = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED,
                    new byte[0], 1_100L, 10_100L)) {
                assertTrue(session.isReconciled());
                assertEquals(1, session.syncStateVersion());
            }

            // 2. Add P1 via Type 40 / Type 41 while reconciled at v1.
            byte[] p1Bytes = buildValidPkpass(
                    "pass.com.example.p1", "SER-P1", "Org One", "Pass One",
                    null, "generic", null, null, null, null, false, false, false, 0);
            UUID p1ChangeUuid;
            try (WatchWalletSyncSession.StepOutput addP1 = session.startAddPass(
                    UUID.randomUUID(), WatchWalletPassPackage.parseBytes(p1Bytes), 2_000L, 11_000L)) {
                assertEquals(1, addP1.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncStateChange ch =
                             WatchWalletSyncCodec.decodePassSyncStateChange(addP1.outboundMessages().get(0).payload())) {
                    p1ChangeUuid = ch.changeUuid;
                }
            }
            byte[] ackP1 = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                    new WatchWalletSyncCodec.PassSyncStateChangeProcessed(p1ChangeUuid, true, false));
            try (WatchWalletSyncSession.StepOutput ignored = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                    ackP1, 2_100L, 11_100L)) {
                assertEquals(1, session.snapshot().passCount());
                assertEquals(1, session.syncStateVersion());
            }

            // 3. Send P2 Type 40 (with reconciled state = {P1} at v1).
            byte[] p2Bytes = buildValidPkpass(
                    "pass.com.example.p2", "SER-P2", "Org Two", "Pass Two",
                    null, "generic", null, null, null, null, false, false, false, 0);
            try (WatchWalletSyncSession.StepOutput addP2 = session.startAddPass(
                    UUID.randomUUID(), WatchWalletPassPackage.parseBytes(p2Bytes), 3_000L, 12_000L)) {
                assertEquals(1, addP2.outboundMessages().size());
                assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                        addP2.outboundMessages().get(0).protobufType);
            }

            // 4. First Type 42 (libraryPassSyncState == null) MUST propose empty {} STILL at v1!
            byte[] t42NullV1;
            try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized u =
                         new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(
                                 session.currentSyncStateHash(), null, Integer.valueOf(1))) {
                t42NullV1 = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(u);
            }
            try (WatchWalletSyncSession.StepOutput firstRecovery = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED,
                    t42NullV1, 3_100L, 12_100L)) {
                assertEquals("Must stay at v1 when dropping non-empty state to {}", 1, session.syncStateVersion());
                assertEquals(0, session.snapshot().passCount());
                assertEquals(1, firstRecovery.outboundMessages().size());
                assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE,
                        firstRecovery.outboundMessages().get(0).protobufType);
                try (WatchWalletSyncCodec.PassSyncProposedReconciledState proposed =
                             WatchWalletSyncCodec.decodePassSyncProposedReconciledState(
                                     firstRecovery.outboundMessages().get(0).payload())) {
                    assertNotNull(proposed.proposedReconciledState);
                    assertTrue(proposed.proposedReconciledState.items().isEmpty());
                    assertEquals(Integer.valueOf(1), proposed.proposedReconciledState.version());
                }
            }

            // 5. Second Type 42 (libraryPassSyncState == null) MUST now fall back v1 -> v0!
            byte[] t42NullAgain;
            try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized u =
                         new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(
                                 null, null, Integer.valueOf(1))) {
                t42NullAgain = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(u);
            }
            try (WatchWalletSyncSession.StepOutput secondRecovery = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED,
                    t42NullAgain, 3_200L, 12_200L)) {
                assertEquals("Second Type 42 null must fall back v1 -> v0", 0, session.syncStateVersion());
                assertEquals(1, secondRecovery.outboundMessages().size());
                try (WatchWalletSyncCodec.PassSyncProposedReconciledState proposed =
                             WatchWalletSyncCodec.decodePassSyncProposedReconciledState(
                                     secondRecovery.outboundMessages().get(0).payload())) {
                    assertNotNull(proposed.proposedReconciledState);
                    assertTrue(proposed.proposedReconciledState.items().isEmpty());
                    assertEquals(Integer.valueOf(0), proposed.proposedReconciledState.version());
                }
            }

            // 6. Accepting empty {} at v0 resumes P2 Type 40 at v0 with omitted base hash.
            try (WatchWalletSyncSession.StepOutput resumed = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED,
                    new byte[0], 3_300L, 12_300L)) {
                assertEquals(1, resumed.outboundMessages().size());
                assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                        resumed.outboundMessages().get(0).protobufType);
                try (WatchWalletSyncCodec.PassSyncStateChange ch =
                             WatchWalletSyncCodec.decodePassSyncStateChange(resumed.outboundMessages().get(0).payload())) {
                    assertEquals(Integer.valueOf(0), ch.lastKnownReconciledHashVersion);
                    assertNull(ch.lastKnownReconciledHash());
                }
            }
        }
    }

    @Test
    public void inboundSegmentedType40IsWipedAndClearedOnTimeoutAndClose() throws Exception {
        byte[] pkpass = buildValidPkpass(
                "pass.com.example.seg", "SER-SEG-1", "Seg Org", "Seg Pass",
                null, "eventTicket", null, null, null, null, false, false, false, 0);
        int split = pkpass.length / 2;
        byte[] part0 = Arrays.copyOfRange(pkpass, 0, split);
        byte[] part1 = Arrays.copyOfRange(pkpass, split, pkpass.length);

        Field incomingField = WatchWalletSyncSession.class.getDeclaredField("incomingSegments");
        incomingField.setAccessible(true);

        // 1. Timeout wipes & clears in-flight segmented inbound Type 40.
        try (WatchWalletSyncSession session = new WatchWalletSyncSession(
                PAIR, EPOCH, DeterministicSecureRandom.incrementing(101));
             WatchWalletPassPackage.WireSyncInput parsed = WatchWalletPassPackage.parseBytes(pkpass);
             WatchWalletSyncCodec.PassSyncStateItem item = parsed.toSyncStateItem()) {
            UUID changeUuid = UUID.randomUUID();
            byte[] seg0Wire;
            byte[] seg1Wire;
            try (WatchWalletSyncCodec.PassSyncStateChange seg0 = new WatchWalletSyncCodec.PassSyncStateChange(
                         changeUuid, null, Integer.valueOf(1),
                         WatchWalletSyncCodec.CHANGE_TYPE_ADD, parsed.uniqueId(),
                         item, part0, Integer.valueOf(0), Integer.valueOf(2), null);
                 WatchWalletSyncCodec.PassSyncStateChange seg1 = new WatchWalletSyncCodec.PassSyncStateChange(
                         changeUuid, null, Integer.valueOf(1),
                         WatchWalletSyncCodec.CHANGE_TYPE_ADD, parsed.uniqueId(),
                         item, part1, Integer.valueOf(1), Integer.valueOf(2), null)) {
                seg0Wire = WatchWalletSyncCodec.encodePassSyncStateChange(seg0);
                seg1Wire = WatchWalletSyncCodec.encodePassSyncStateChange(seg1);
            }

            try (WatchWalletSyncSession.StepOutput out0 = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, seg0Wire, 1_000L, 10_000L)) {
                assertTrue(out0.outboundMessages().isEmpty());
            }
            assertTrue(session.hasActiveTransfer());

            Object buf = incomingField.get(session);
            assertNotNull(buf);
            Field chunksField = buf.getClass().getDeclaredField("chunks");
            chunksField.setAccessible(true);
            Field totalBytesField = buf.getClass().getDeclaredField("totalBytes");
            totalBytesField.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<byte[]> chunks = (List<byte[]>) chunksField.get(buf);
            assertEquals(1, chunks.size());
            byte[] bufferedChunk0 = chunks.get(0);
            assertArrayEquals(part0, bufferedChunk0);
            assertEquals(part0.length, totalBytesField.getInt(buf));

            try (WatchWalletSyncSession.StepOutput tickOut =
                         session.tick(1_000L + WatchWalletSyncSession.OP_TIMEOUT_MS, 70_000L)) {
                assertTrue(tickOut.outboundMessages().isEmpty());
            }
            assertFalse(session.hasActiveTransfer());
            assertNull(incomingField.get(session));
            assertArrayEquals("Timed-out segment chunk bytes must be zeroed",
                    new byte[bufferedChunk0.length], bufferedChunk0);
            assertTrue(chunks.isEmpty());
            assertEquals(0, totalBytesField.getInt(buf));

            // Subsequent segment 1 after timeout must be rejected cleanly.
            try (WatchWalletSyncSession.StepOutput rejected = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE, seg1Wire, 71_000L, 71_000L)) {
                assertEquals(1, rejected.outboundMessages().size());
                assertEquals(WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                        rejected.outboundMessages().get(0).protobufType);
                WatchWalletSyncCodec.PassSyncStateChangeProcessed proc =
                        WatchWalletSyncCodec.decodePassSyncStateChangeProcessed(
                                rejected.outboundMessages().get(0).payload());
                assertFalse(proc.changeAccepted());
            }
        }

        // 2. close() wipes & clears in-flight segmented inbound Type 40.
        WatchWalletSyncSession closingSession = new WatchWalletSyncSession(
                PAIR, EPOCH, DeterministicSecureRandom.incrementing(102));
        byte[] closeBufferedChunk;
        List<byte[]> closeChunks;
        Object closeBuf;
        Field closeTotalField;
        try (WatchWalletPassPackage.WireSyncInput parsed = WatchWalletPassPackage.parseBytes(pkpass);
             WatchWalletSyncCodec.PassSyncStateItem item = parsed.toSyncStateItem();
             WatchWalletSyncCodec.PassSyncStateChange seg0 = new WatchWalletSyncCodec.PassSyncStateChange(
                     UUID.randomUUID(), null, Integer.valueOf(1),
                     WatchWalletSyncCodec.CHANGE_TYPE_ADD, parsed.uniqueId(),
                     item, part0, Integer.valueOf(0), Integer.valueOf(2), null)) {
            try (WatchWalletSyncSession.StepOutput out0 = closingSession.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                    WatchWalletSyncCodec.encodePassSyncStateChange(seg0), 2_000L, 20_000L)) {
                assertTrue(out0.outboundMessages().isEmpty());
            }
            assertTrue(closingSession.hasActiveTransfer());
            closeBuf = incomingField.get(closingSession);
            assertNotNull(closeBuf);
            Field chunksField = closeBuf.getClass().getDeclaredField("chunks");
            chunksField.setAccessible(true);
            closeTotalField = closeBuf.getClass().getDeclaredField("totalBytes");
            closeTotalField.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<byte[]> tmpChunks = (List<byte[]>) chunksField.get(closeBuf);
            closeChunks = tmpChunks;
            assertEquals(1, closeChunks.size());
            closeBufferedChunk = closeChunks.get(0);
            assertArrayEquals(part0, closeBufferedChunk);
        } finally {
            closingSession.close();
        }
        assertFalse(closingSession.hasActiveTransfer());
        assertNull(incomingField.get(closingSession));
        assertArrayEquals("close() must zero in-flight segment chunk bytes",
                new byte[closeBufferedChunk.length], closeBufferedChunk);
        assertTrue(closeChunks.isEmpty());
        assertEquals(0, closeTotalField.getInt(closeBuf));
    }

    @Test
    public void syncStateVersionAbove16RejectedByProtobufDecodersWithoutCorruptingSession() throws Exception {
        // 1. version == 16 (upper bound) decodes cleanly across Types 40, 42, and 43.
        byte[] t43v16;
        try (WatchWalletSyncCodec.PassSyncState st16 = new WatchWalletSyncCodec.PassSyncState(List.of(), Integer.valueOf(16));
             WatchWalletSyncCodec.PassSyncProposedReconciledState p16 =
                     new WatchWalletSyncCodec.PassSyncProposedReconciledState(st16)) {
            t43v16 = WatchWalletSyncCodec.encodePassSyncProposedReconciledState(p16);
        }
        try (WatchWalletSyncCodec.PassSyncProposedReconciledState dec16 =
                     WatchWalletSyncCodec.decodePassSyncProposedReconciledState(t43v16)) {
            assertEquals(Integer.valueOf(16), dec16.proposedReconciledState.version());
        }

        // 2. version == 17 is rejected by Type 43, Type 42 (outer & nested), and Type 40 decoders.
        byte[] t43v17;
        try (WatchWalletSyncCodec.PassSyncState st17 = new WatchWalletSyncCodec.PassSyncState(List.of(), Integer.valueOf(17));
             WatchWalletSyncCodec.PassSyncProposedReconciledState p17 =
                     new WatchWalletSyncCodec.PassSyncProposedReconciledState(st17)) {
            t43v17 = WatchWalletSyncCodec.encodePassSyncProposedReconciledState(p17);
        }
        assertThrows(IllegalArgumentException.class,
                () -> WatchWalletSyncCodec.decodePassSyncProposedReconciledState(t43v17));

        byte[] t42OuterV17;
        try (WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized u17 =
                     new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(null, null, Integer.valueOf(17))) {
            t42OuterV17 = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(u17);
        }
        assertThrows(IllegalArgumentException.class,
                () -> WatchWalletSyncCodec.decodePassSyncReconciledStateUnrecognized(t42OuterV17));

        byte[] t42NestedV17;
        try (WatchWalletSyncCodec.PassSyncState st17 = new WatchWalletSyncCodec.PassSyncState(List.of(), Integer.valueOf(17));
             WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized uNested17 =
                     new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(null, st17, Integer.valueOf(1))) {
            t42NestedV17 = WatchWalletSyncCodec.encodePassSyncReconciledStateUnrecognized(uNested17);
        }
        assertThrows(IllegalArgumentException.class,
                () -> WatchWalletSyncCodec.decodePassSyncReconciledStateUnrecognized(t42NestedV17));

        byte[] t40v17;
        try (WatchWalletSyncCodec.PassSyncStateChange c17 = new WatchWalletSyncCodec.PassSyncStateChange(
                UUID.randomUUID(), null, Integer.valueOf(17),
                WatchWalletSyncCodec.CHANGE_TYPE_REMOVE, "AAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                null, null, null, null, null)) {
            t40v17 = WatchWalletSyncCodec.encodePassSyncStateChange(c17);
        }
        assertThrows(IllegalArgumentException.class,
                () -> WatchWalletSyncCodec.decodePassSyncStateChange(t40v17));

        // 3. Delivering version == 17 into an active WatchWalletSyncSession throws cleanly without corrupting state.
        try (WatchWalletSyncSession session = new WatchWalletSyncSession(
                PAIR, EPOCH, DeterministicSecureRandom.incrementing(103))) {
            try (WatchWalletSyncSession.StepOutput ignored = session.startSync(UUID.randomUUID(), 1_000L, 10_000L)) {
            }
            try (WatchWalletSyncSession.StepOutput ignored = session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED,
                    new byte[0], 1_100L, 10_100L)) {
            }
            WatchWalletSyncCodec.WalletSnapshot before = session.snapshot();
            assertTrue(session.isReconciled());
            assertEquals(1, session.syncStateVersion());

            assertThrows(IllegalArgumentException.class, () -> session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE,
                    t43v17, 1_200L, 10_200L));
            assertThrows(IllegalArgumentException.class, () -> session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED,
                    t42NestedV17, 1_300L, 10_300L));
            assertThrows(IllegalArgumentException.class, () -> session.onInboundProtobuf(
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE,
                    t40v17, 1_400L, 10_400L));

            assertEquals(1, session.syncStateVersion());
            assertTrue(session.isReconciled());
            assertEquals(before, session.snapshot());
        }
    }

    @Test
    public void recordExternalFailureIsNoOpWhileOpActiveOrClosed() throws Exception {
        byte[] pkpass = buildValidPkpass(
                "pass.com.example.ext", "SER-EXT-1", "Ext Org", "Ext Pass",
                null, "generic", null, null, null, null, false, false, false, 0);
        WatchWalletSyncSession session = new WatchWalletSyncSession(
                PAIR, EPOCH, DeterministicSecureRandom.incrementing(104));
        try {
            // Idle: records failure and returns true.
            assertTrue(session.recordExternalFailure("INVALID_PKPASS", 5_000L));
            WatchWalletSyncCodec.WalletSnapshot afterIdleErr = session.snapshot();
            assertEquals(WatchWalletSyncCodec.SyncPhase.ERROR, afterIdleErr.syncPhase());
            assertEquals("INVALID_PKPASS", afterIdleErr.lastErrorCode());

            // Start an active ADD transfer: recordExternalFailure must return false and leave state untouched.
            try (WatchWalletSyncSession.StepOutput ignored = session.startAddPass(
                    UUID.randomUUID(), WatchWalletPassPackage.parseBytes(pkpass), 6_000L, 16_000L)) {
            }
            WatchWalletSyncCodec.WalletSnapshot inFlight = session.snapshot();
            assertEquals(WatchWalletSyncCodec.SyncPhase.RECONCILING, inFlight.syncPhase());
            assertNotNull(inFlight.activeTransferUniqueId());

            assertFalse(session.recordExternalFailure("STAGING_UNAVAILABLE", 17_000L));
            assertEquals(inFlight, session.snapshot());
        } finally {
            session.close();
        }
        assertFalse(session.recordExternalFailure("INVALID_PKPASS", 18_000L));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static byte[] buildValidPkpass(
            String passTypeId,
            String serialNumber,
            String organizationName,
            String description,
            String logoText,
            String passStyle,
            String expirationDate,
            String authToken,
            String barcodeMessage,
            String nfcMessage,
            boolean withBom,
            boolean uppercaseManifestHex,
            boolean includeLocalizedSubdir,
            int extraAssetPaddingBytes) throws Exception {
        StringBuilder passJson = new StringBuilder();
        passJson.append("{\"formatVersion\":1");
        passJson.append(",\"passTypeIdentifier\":\"").append(passTypeId).append('"');
        passJson.append(",\"serialNumber\":\"").append(serialNumber).append('"');
        passJson.append(",\"organizationName\":\"").append(organizationName).append('"');
        passJson.append(",\"description\":\"").append(description).append('"');
        if (logoText != null) {
            passJson.append(",\"logoText\":\"").append(logoText).append('"');
        }
        if (expirationDate != null) {
            passJson.append(",\"expirationDate\":\"").append(expirationDate).append('"');
        }
        if (authToken != null) {
            passJson.append(",\"authenticationToken\":\"").append(authToken).append('"');
        }
        if (barcodeMessage != null) {
            passJson.append(",\"barcodes\":[{\"message\":\"").append(barcodeMessage)
                    .append("\",\"format\":\"PKBarcodeFormatQR\"}]");
        }
        if (nfcMessage != null) {
            passJson.append(",\"nfc\":{\"message\":\"").append(nfcMessage).append("\"}");
        }
        passJson.append(",\"").append(passStyle).append("\":{\"primaryFields\":[]}}");

        byte[] passJsonBody = passJson.toString().getBytes(StandardCharsets.UTF_8);
        byte[] passBytes = withBom ? prependBom(passJsonBody) : passJsonBody;

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pass.json", passBytes);
        if (includeLocalizedSubdir) {
            files.put("en.lproj/pass.strings", "\"GATE\" = \"Gate\";".getBytes(StandardCharsets.UTF_8));
        }
        if (extraAssetPaddingBytes > 0) {
            byte[] pad = new byte[extraAssetPaddingBytes];
            new SecureRandom().nextBytes(pad); // incompressible so ZIP stays > 1 MiB!
            files.put("background.png", pad);
        }

        StringBuilder manifest = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            if (!first) manifest.append(',');
            first = false;
            String sha1 = sha1Hex(entry.getValue());
            if (uppercaseManifestHex) {
                sha1 = sha1.toUpperCase(Locale.ROOT);
            }
            manifest.append('"').append(entry.getKey()).append("\":\"").append(sha1).append('"');
        }
        manifest.append('}');
        byte[] manifestBody = manifest.toString().getBytes(StandardCharsets.UTF_8);
        byte[] manifestBytes = withBom ? prependBom(manifestBody) : manifestBody;

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            if (includeLocalizedSubdir) {
                zos.putNextEntry(new ZipEntry("en.lproj/"));
                zos.closeEntry();
            }
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                ZipEntry ze = new ZipEntry(entry.getKey());
                if (extraAssetPaddingBytes > 0 && "background.png".equals(entry.getKey())) {
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(entry.getValue().length);
                    ze.setCompressedSize(entry.getValue().length);
                    CRC32 crc = new CRC32();
                    crc.update(entry.getValue());
                    ze.setCrc(crc.getValue());
                }
                zos.putNextEntry(ze);
                zos.write(entry.getValue());
                zos.closeEntry();
            }
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifestBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("signature"));
            zos.write(new byte[] {0x30, (byte) 0x82, 0x01, 0x02});
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static byte[] prependBom(byte[] body) {
        byte[] out = new byte[body.length + 3];
        out[0] = (byte) 0xEF;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xBF;
        System.arraycopy(body, 0, out, 3, body.length);
        return out;
    }

    private static byte[] buildRawZip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static byte[] buildSinglePosixSymlinkZip(int hostOs, String name) throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        byte[] target = "target".getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        crc.update(target);
        long crcVal = crc.getValue();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Local File Header
        writeU32Le(out, 0x04034B50);
        writeU16Le(out, 20);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU32Le(out, crcVal);
        writeU32Le(out, target.length);
        writeU32Le(out, target.length);
        writeU16Le(out, nameBytes.length);
        writeU16Le(out, 0);
        out.write(nameBytes);
        out.write(target);
        int cdOffset = out.size();

        // Central Directory Header with POSIX symlink external attributes (0120777 << 16)
        writeU32Le(out, 0x02014B50);
        writeU16Le(out, ((hostOs & 0xFF) << 8) | 20);
        writeU16Le(out, 20);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU32Le(out, crcVal);
        writeU32Le(out, target.length);
        writeU32Le(out, target.length);
        writeU16Le(out, nameBytes.length);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU32Le(out, 0120777L << 16);
        writeU32Le(out, 0);
        out.write(nameBytes);
        int cdSize = out.size() - cdOffset;

        // End of Central Directory
        writeU32Le(out, 0x06054B50);
        writeU16Le(out, 0);
        writeU16Le(out, 0);
        writeU16Le(out, 1);
        writeU16Le(out, 1);
        writeU32Le(out, cdSize);
        writeU32Le(out, cdOffset);
        writeU16Le(out, 0);
        return out.toByteArray();
    }

    private static void writeU16Le(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeU32Le(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 24) & 0xFF));
    }

    private static String sha1Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        return DurableFileIo.toLowerHex(md.digest(data));
    }
}
