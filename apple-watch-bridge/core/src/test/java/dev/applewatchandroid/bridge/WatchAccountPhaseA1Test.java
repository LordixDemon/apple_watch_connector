package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

/**
 * Unit tests for Phase A1: {@link KeyedArchiverCodec}, {@link AppleBinaryPropertyList}
 * 16-byte {@code 0x14} wide integers, {@link IdsApplicationRoute},
 * {@link NanoSystemSettingsDiagnostics}, {@link WatchAccountsInfoCodec},
 * {@link WatchAnisetteCodec}, {@link WatchAccountSession},
 * {@link OperationalRequestTracker}, and {@link BridgeIpcDispatcher}.
 */
public final class WatchAccountPhaseA1Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long HIGH_BIT_ROUTING_BITS = 0x9A8B_7C6D_5E4F_3A2BL; // 11136131312779213355
    private static final long MAX_UINT64_BITS = 0xFFFF_FFFF_FFFF_FFFFL; // 18446744073709551615

    // -------------------------------------------------------------------------
    // 1. AppleBinaryPropertyList & KeyedArchiverCodec (including 16-byte 0x14 uint64 >= 2^63)
    // -------------------------------------------------------------------------

    @Test
    public void keyedArchiverBuilderRoundTripBudgetsCyclesExactClassAndWiping() {
        KeyedArchiverCodec.Builder builder = new KeyedArchiverCodec.Builder();
        UUID sampleUuid = UUID.fromString("12345678-9abc-4def-8012-3456789abcde");
        AppleBinaryPropertyList.Uid urlUid = builder.addUrl(URI.create("https://example.apple.test/path"));
        AppleBinaryPropertyList.Uid uuidUid = builder.addUuid(sampleUuid);
        AppleBinaryPropertyList.Uid dateUid = builder.addDate(700_000_000.5);
        Map<String, String> strDict = new LinkedHashMap<>();
        strDict.put("z-key", "z-val");
        strDict.put("A-key", "a-val");
        AppleBinaryPropertyList.Uid strDictUid = builder.addStringDictionary(strDict, false);
        Map<String, Object> objDict = new LinkedHashMap<>();
        objDict.put("url", urlUid);
        objDict.put("uuid", uuidUid);
        objDict.put("date", dateUid);
        objDict.put("strings", strDictUid);
        objDict.put("raw", new byte[] {1, 2, 3, 4});
        objDict.put("empty", null);
        AppleBinaryPropertyList.Uid rootUid = builder.addObjectDictionary(objDict, true);
        byte[] encoded = builder.finish(rootUid);

        KeyedArchiverCodec.Archive archive = KeyedArchiverCodec.decodeArchive(encoded);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    archive.objects(), archive.topReference(), "root");
            KeyedArchiverCodec.requireExactClass(archive.objects(), root.get("$class"), "NSMutableDictionary");
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireExactClass(archive.objects(), root.get("$class"), "NSDictionary"));

            // Verify canonical key sorting inside NSDictionary
            List<Object> keys = KeyedArchiverCodec.requireList(root.get("NS.keys"), "keys");
            List<Object> vals = KeyedArchiverCodec.requireList(root.get("NS.objects"), "values");
            assertEquals("date", KeyedArchiverCodec.resolveObject(archive.objects(), keys.get(0), "k0"));
            assertEquals("empty", KeyedArchiverCodec.resolveObject(archive.objects(), keys.get(1), "k1"));
            assertEquals("raw", KeyedArchiverCodec.resolveObject(archive.objects(), keys.get(2), "k2"));
            assertTrue(KeyedArchiverCodec.isNullReference(archive.objects(), vals.get(1)));

            // Verify node budget & cycle detection throw ArchiveBudgetException
            KeyedArchiverCodec.DecodeBudget tinyNodes = new KeyedArchiverCodec.DecodeBudget(1, 1024);
            tinyNodes.consumeNode();
            assertThrows(KeyedArchiverCodec.ArchiveBudgetException.class, tinyNodes::consumeNode);
            tinyNodes.enterUid(7);
            assertThrows(KeyedArchiverCodec.ArchiveBudgetException.class, () -> tinyNodes.enterUid(7));
            tinyNodes.exitUid(7);

            // Verify byte budget exhaustion
            KeyedArchiverCodec.DecodeBudget tinyBytes = new KeyedArchiverCodec.DecodeBudget(10, 2);
            assertThrows(KeyedArchiverCodec.ArchiveBudgetException.class,
                    () -> KeyedArchiverCodec.requireDataObject(archive.objects(), vals.get(2), "raw", tinyBytes));

            // Verify Archive.wipeByteArrays zeroes raw bytes inside $objects
            byte[] internalRaw = (byte[]) KeyedArchiverCodec.resolveObject(archive.objects(), vals.get(2), "raw");
            assertArrayEquals(new byte[] {1, 2, 3, 4}, internalRaw);
            archive.wipeByteArrays();
            assertArrayEquals(new byte[] {0, 0, 0, 0}, internalRaw);
        } finally {
            archive.wipeByteArrays();
        }

        // Max-bytes rejection
        assertThrows(IllegalArgumentException.class,
                () -> KeyedArchiverCodec.decodeArchive(encoded, encoded.length - 1));

        // Bad metadata archive rejects cleanly (and wipes decoded byte arrays internally)
        Map<String, Object> badRoot = new LinkedHashMap<>();
        badRoot.put("$version", 99999L);
        badRoot.put("$archiver", "NSKeyedArchiver");
        badRoot.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        badRoot.put("$objects", List.of("$null", new byte[] {9, 8, 7}));
        byte[] badArchiveBytes = AppleBinaryPropertyList.encode(badRoot);
        assertThrows(IllegalArgumentException.class, () -> KeyedArchiverCodec.decodeArchive(badArchiveBytes));
    }

    @Test
    public void wideInteger0x14AndRequireUnsigned64SupportHighBitAndRejectInvalid() {
        // Real 16-byte 0x14 bplist uint64 >= 2^63 (direct scalar and Uid-referenced)
        byte[] directHighBitArchive = encodeKeyedArchiveWith0x14(
                new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0x9A, (byte) 0x8B, 0x7C, 0x6D, 0x5E, 0x4F, 0x3A, 0x2B},
                false);
        byte[] uidHighBitArchive = encodeKeyedArchiveWith0x14(
                new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                true);

        // Default decode / 3-arg decodeBounded MUST still reject 0x14 (allowWideIntegers = false)
        assertThrows(IllegalArgumentException.class, () -> AppleBinaryPropertyList.decode(directHighBitArchive));
        assertThrows(IllegalArgumentException.class,
                () -> AppleBinaryPropertyList.decodeBounded(directHighBitArchive, 16_384, 64));
        assertThrows(IllegalArgumentException.class, () -> KeyedArchiverCodec.decodeArchive(directHighBitArchive));

        // 4-arg decodeBounded(..., true) & KeyedArchiverCodec(..., true) accept real 16-byte 0x14!
        KeyedArchiverCodec.Archive a1 = KeyedArchiverCodec.decodeArchive(directHighBitArchive, 16_384, 64, true);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    a1.objects(), a1.topReference(), "test");
            assertTrue("Expected BigInteger for 0x14 uint64 >= 2^63", root.get("val") instanceof BigInteger);
            long parsed = KeyedArchiverCodec.requireUnsigned64(a1.objects(), root.get("val"), "val");
            assertEquals(HIGH_BIT_ROUTING_BITS, parsed);
            assertEquals("11136131312779213355", Long.toUnsignedString(parsed));
        } finally {
            a1.wipeByteArrays();
        }

        KeyedArchiverCodec.Archive a2 = KeyedArchiverCodec.decodeArchive(uidHighBitArchive, 16_384, 64, true);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    a2.objects(), a2.topReference(), "test");
            assertTrue(root.get("val") instanceof AppleBinaryPropertyList.Uid);
            long parsed = KeyedArchiverCodec.requireUnsigned64(a2.objects(), root.get("val"), "val");
            assertEquals(MAX_UINT64_BITS, parsed);
            assertEquals("18446744073709551615", Long.toUnsignedString(parsed));
        } finally {
            a2.wipeByteArrays();
        }

        // 8-byte 0x13 Long (direct and Uid-referenced)
        KeyedArchiverCodec.Builder b8 = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid r8 = b8.reserve();
        AppleBinaryPropertyList.Uid numUid = b8.add(Long.valueOf(1_234_567_890_123_456L));
        AppleBinaryPropertyList.Uid clsUid = b8.addClass("TestObj", List.of("TestObj", "NSObject"));
        Map<String, Object> obj8 = new LinkedHashMap<>();
        obj8.put("$class", clsUid);
        obj8.put("direct", Long.valueOf(0x1234_5678_9ABC_DEF0L));
        obj8.put("ref", numUid);
        obj8.put("str", b8.add("not-a-number"));
        obj8.put("dbl", Double.valueOf(3.14));
        b8.set(r8, obj8);
        KeyedArchiverCodec.Archive a8 = KeyedArchiverCodec.decodeArchive(b8.finish(r8), 16_384, 64, true);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    a8.objects(), a8.topReference(), "test");
            assertEquals(0x1234_5678_9ABC_DEF0L,
                    KeyedArchiverCodec.requireUnsigned64(a8.objects(), root.get("direct"), "direct"));
            assertEquals(1_234_567_890_123_456L,
                    KeyedArchiverCodec.requireUnsigned64(a8.objects(), root.get("ref"), "ref"));
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireUnsigned64(a8.objects(), root.get("str"), "str"));
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireUnsigned64(a8.objects(), root.get("dbl"), "dbl"));
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireUnsigned64(a8.objects(), BigInteger.valueOf(-1), "neg"));
        } finally {
            a8.wipeByteArrays();
        }

        // Reject negative 16-byte 0x14 (-2^63 - 1) and > 64-bit 16-byte 0x14 (+2^64)
        byte[] negative0x14 = encodeKeyedArchiveWith0x14(
                new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                        (byte) 0xFF, (byte) 0xFF, 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                false);
        KeyedArchiverCodec.Archive aNeg = KeyedArchiverCodec.decodeArchive(negative0x14, 16_384, 64, true);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    aNeg.objects(), aNeg.topReference(), "test");
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireUnsigned64(aNeg.objects(), root.get("val"), "val"));
        } finally {
            aNeg.wipeByteArrays();
        }

        byte[] over64Bit0x14 = encodeKeyedArchiveWith0x14(
                new byte[] {0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0},
                false);
        KeyedArchiverCodec.Archive aOver = KeyedArchiverCodec.decodeArchive(over64Bit0x14, 16_384, 64, true);
        try {
            Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                    aOver.objects(), aOver.topReference(), "test");
            assertThrows(IllegalArgumentException.class,
                    () -> KeyedArchiverCodec.requireUnsigned64(aOver.objects(), root.get("val"), "val"));
        } finally {
            aOver.wipeByteArrays();
        }
    }

    // -------------------------------------------------------------------------
    // 2. IdsApplicationRoute & NanoSystemSettingsDiagnostics
    // -------------------------------------------------------------------------

    @Test
    public void idsApplicationRoutesMapAnisetteAndAccountsSyncCorrectly() {
        IdsApplicationRoute anisette = IdsApplicationRoute.forTopic(IdsApplicationRoute.ANISETTE_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, anisette.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, anisette.idsPriority);
        assertEquals("UTunDelivery-Default-Urgent-C", anisette.utunConnectionName);

        IdsApplicationRoute accountsSync = IdsApplicationRoute.forTopic(IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, accountsSync.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, accountsSync.idsPriority);
        assertEquals("UTunDelivery-Default-Default-C", accountsSync.utunConnectionName);
    }

    @Test
    public void nssDiagnosticsValidatesAccountsInfoRequestAndPreservesExistingRules() {
        // Type 9: empty & valid accountType allowed
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST, new byte[0]);
        byte[] filtered = WatchAccountsInfoCodec.encodeAccountsInfoRequest("com.apple.account.AppleAccount");
        assertTrue(WatchAccountsInfoCodec.isValidAccountsInfoRequest(filtered));
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST, filtered);

        // Type 9: reject unknown field, duplicate field, non-ASCII, oversize, truncated
        assertFalse(WatchAccountsInfoCodec.isValidAccountsInfoRequest(new byte[] {0x12, 1, 'a'})); // field 2
        assertFalse(WatchAccountsInfoCodec.isValidAccountsInfoRequest(new byte[] {0x0a, 1, 'a', 0x0a, 1, 'b'}));
        assertFalse(WatchAccountsInfoCodec.isValidAccountsInfoRequest(new byte[] {0x0a, 3, 'a', ' ', 'b'}));
        assertFalse(WatchAccountsInfoCodec.isValidAccountsInfoRequest(new byte[] {0x0a, 5, 'a'}));
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST, new byte[] {0x12, 1, 'a'}));
        assertThrows(IllegalArgumentException.class, () ->
                WatchAccountsInfoCodec.encodeAccountsInfoRequest("a".repeat(129)));
        assertThrows(IllegalArgumentException.class, () ->
                WatchAccountsInfoCodec.encodeAccountsInfoRequest("bad type!"));

        // Existing {1, 5, 24} remain empty-only
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.USAGE_REQUEST, new byte[0]);
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.ABOUT_REQUEST, new byte[0]);
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.LOGS_REQUEST, new byte[0]);
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.ABOUT_REQUEST, new byte[] {1}));
    }

    // -------------------------------------------------------------------------
    // 3. WatchAccountsInfoCodec (protobuf, RFC 3629 UTF-8, 13-key AKDevice, wiping, JSON)
    // -------------------------------------------------------------------------

    @Test
    public void accountsInfoCodecDecodesZeroAccountsMultipleAccounts13KeyAkDeviceAndZeroesSecrets() throws Exception {
        // 0 accounts, no watchAKDevice (normal on freshly paired Watch)
        try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse empty =
                     WatchAccountsInfoCodec.decodeAccountsInfoResponse(new byte[0])) {
            assertTrue(empty.accounts().isEmpty());
            assertNull(empty.watchDevice());
        }

        // Pure byte-level RFC 3629 UTF-8 validator checks
        assertTrue(WatchAccountsInfoCodec.isValidUtf8("user@icloud.test".getBytes(StandardCharsets.UTF_8), 0, 16));
        byte[] multibyte = "Тест時計😀".getBytes(StandardCharsets.UTF_8);
        assertTrue(WatchAccountsInfoCodec.isValidUtf8(multibyte, 0, multibyte.length));
        assertFalse(WatchAccountsInfoCodec.isValidUtf8(new byte[] {(byte) 0xC0, (byte) 0xAF}, 0, 2)); // overlong
        assertFalse(WatchAccountsInfoCodec.isValidUtf8(new byte[] {(byte) 0xED, (byte) 0xA0, (byte) 0x80}, 0, 3)); // surrogate
        assertFalse(WatchAccountsInfoCodec.isValidUtf8(new byte[] {(byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80}, 0, 4)); // > U+10FFFF
        assertFalse(WatchAccountsInfoCodec.isValidUtf8(new byte[] {(byte) 0xE2, (byte) 0x82}, 0, 2)); // truncated

        // Full response with 2 accounts (one valid type, one weird type -> "unknown") + 13-key AKDevice
        String secretEmail = "alice.secret@icloud.test";
        String secretId = "ACCT-ID-SECRET-999";
        String secretDsid = "1029384756";
        String secretAltDsid = "001122-33-4455-ALTDSID-SECRET";
        String secretUdid = "00008310-0011223344556677";
        String secretProvId = "PROV-DEVICE-ID-SECRET";
        String secretDesc = "<Watch7,5> <watchOS;26.0;23S303> <com.apple.AuthKit/1>";
        String secretRom = "AA:BB:CC:DD:EE:FF";
        String secretMlb = "C02SECRETMLB99999";
        String secretModel = "MREG3LL/A";

        byte[] akDeviceArchive = encode13KeyAkDevice(
                secretUdid, secretProvId, secretDesc, secretRom, secretMlb, secretModel,
                "1", "2", "en_US", 10L, 20L, 30L, 2L);

        ByteArrayOutputStream resp = new ByteArrayOutputStream();
        ByteArrayOutputStream acc1 = new ByteArrayOutputStream();
        writeFieldString(acc1, 1, secretId);
        writeFieldString(acc1, 2, secretEmail);
        writeFieldString(acc1, 3, secretDsid);
        writeFieldVarint(acc1, 4, 1L);
        writeFieldString(acc1, 5, secretAltDsid);
        writeFieldString(acc1, 6, "com.apple.account.AppleAccount");
        writeFieldVarint(acc1, 7, 1L);
        writeFieldVarint(acc1, 8, 0L);
        writeFieldVarint(acc1, 99, 12345L); // unknown field safely skipped
        writeFieldBytes(resp, 1, acc1.toByteArray());

        ByteArrayOutputStream acc2 = new ByteArrayOutputStream();
        writeFieldString(acc2, 2, "second@icloud.test");
        writeFieldString(acc2, 6, "invalid type with spaces & symbols!");
        writeFieldVarint(acc2, 4, 0L);
        writeFieldVarint(acc2, 8, 1L);
        writeFieldBytes(resp, 1, acc2.toByteArray());
        writeFieldBytes(resp, 2, akDeviceArchive);
        writeFieldVarint(resp, 42, 7L); // unknown outer field skipped

        try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse parsed =
                     WatchAccountsInfoCodec.decodeAccountsInfoResponse(resp.toByteArray())) {
            assertEquals(2, parsed.accounts().size());
            WatchAccountsInfoCodec.AccountRecord r0 = parsed.accounts().get(0);
            assertEquals("com.apple.account.AppleAccount", r0.type());
            assertTrue(r0.authenticated());
            assertTrue(r0.primaryAccount());
            assertFalse(r0.managed());
            assertArrayEquals(secretId.getBytes(StandardCharsets.UTF_8), r0.identifierUtf8());
            assertArrayEquals(secretEmail.getBytes(StandardCharsets.UTF_8), r0.usernameUtf8());
            assertArrayEquals(secretDsid.getBytes(StandardCharsets.UTF_8), r0.dsidUtf8());
            assertArrayEquals(secretAltDsid.getBytes(StandardCharsets.UTF_8), r0.altDsidUtf8());
            assertFalse(r0.toString().contains(secretEmail));
            assertFalse(r0.toString().contains(secretDsid));

            WatchAccountsInfoCodec.AccountRecord r1 = parsed.accounts().get(1);
            assertEquals("unknown", r1.type());
            assertFalse(r1.authenticated());
            assertTrue(r1.managed());

            WatchAccountsInfoCodec.WatchAkDevice dev = parsed.watchDevice();
            assertNotNull(dev);
            assertArrayEquals(secretUdid.getBytes(StandardCharsets.UTF_8), dev.uniqueDeviceIdentifierUtf8());
            assertArrayEquals(secretProvId.getBytes(StandardCharsets.UTF_8), dev.provisioningDeviceIdentifierUtf8());
            assertArrayEquals(secretDesc.getBytes(StandardCharsets.UTF_8), dev.serverFriendlyDescriptionUtf8());
            assertArrayEquals(secretRom.getBytes(StandardCharsets.UTF_8), dev.romAddressUtf8());
            assertArrayEquals(secretMlb.getBytes(StandardCharsets.UTF_8), dev.mlbSerialNumberUtf8());
            assertArrayEquals(secretModel.getBytes(StandardCharsets.UTF_8), dev.modelNumberUtf8());
            assertEquals("1", dev.color());
            assertEquals("2", dev.enclosureColor());
            assertEquals("en_US", dev.localeIdentifier());
            assertEquals(Long.valueOf(10L), dev.coverGlassColor());
            assertEquals(Long.valueOf(20L), dev.housingColor());
            assertEquals(Long.valueOf(30L), dev.backingColor());
            assertEquals(Long.valueOf(2L), dev.linkType());
            assertEquals("WatchAkDevice[values withheld]", dev.toString());

            // Sanitized Snapshot JSON round-trip MUST contain ZERO PII or hardware secrets!
            WatchAccountsInfoCodec.Snapshot snap = new WatchAccountsInfoCodec.Snapshot(
                    1, PAIR, EPOCH, 4L, 1_750_000_001_000L,
                    List.of(r0.toSummary(), r1.toSummary()),
                    true, 1_750_000_001_000L,
                    true, 1_750_000_001_000L, 1_750_000_061_000L,
                    null);
            String json = WatchAccountsInfoCodec.encodeJson(snap);
            for (String secret : new String[] {
                    secretEmail, secretId, secretDsid, secretAltDsid, secretUdid,
                    secretProvId, secretDesc, secretRom, secretMlb, secretModel, "second@icloud.test"}) {
                assertFalse("Snapshot JSON leaked secret: " + secret, json.contains(secret));
            }
            WatchAccountsInfoCodec.Snapshot decoded = WatchAccountsInfoCodec.decodeJson(json);
            assertEquals(snap, decoded);

            // Verify destroy() zeroes every internal byte[] in AccountRecord and WatchAkDevice!
            byte[] internalUser = readByteField(r0, "usernameUtf8");
            byte[] internalUdid = readByteField(dev, "uniqueDeviceIdentifierUtf8");
            byte[] internalMlb = readByteField(dev, "mlbSerialNumberUtf8");
            byte[] internalRom = readByteField(dev, "romAddressUtf8");
            parsed.destroy();
            assertAllZero(internalUser);
            assertAllZero(internalUdid);
            assertAllZero(internalMlb);
            assertAllZero(internalRom);
            assertNull(r0.usernameUtf8());
            assertNull(dev.uniqueDeviceIdentifierUtf8());
            assertTrue(dev.isDestroyed());
        }

        // Reject duplicate field 2 (watchAKDevice)
        ByteArrayOutputStream dupDev = new ByteArrayOutputStream();
        writeFieldBytes(dupDev, 2, akDeviceArchive);
        writeFieldBytes(dupDev, 2, akDeviceArchive);
        assertThrows(IllegalArgumentException.class,
                () -> WatchAccountsInfoCodec.decodeAccountsInfoResponse(dupDev.toByteArray()));

        // Reject non-{0,1} boolean varint
        ByteArrayOutputStream badBool = new ByteArrayOutputStream();
        ByteArrayOutputStream badAcc = new ByteArrayOutputStream();
        writeFieldVarint(badAcc, 4, 2L);
        writeFieldBytes(badBool, 1, badAcc.toByteArray());
        assertThrows(IllegalArgumentException.class,
                () -> WatchAccountsInfoCodec.decodeAccountsInfoResponse(badBool.toByteArray()));

        // Reject invalid UTF-8 in PII field
        ByteArrayOutputStream badUtf8 = new ByteArrayOutputStream();
        ByteArrayOutputStream badUtf8Acc = new ByteArrayOutputStream();
        writeFieldBytes(badUtf8Acc, 2, new byte[] {(byte) 0xFF, (byte) 0xFE});
        writeFieldBytes(badUtf8, 1, badUtf8Acc.toByteArray());
        assertThrows(IllegalArgumentException.class,
                () -> WatchAccountsInfoCodec.decodeAccountsInfoResponse(badUtf8.toByteArray()));
    }

    // -------------------------------------------------------------------------
    // 4. WatchAnisetteCodec (including real 16-byte 0x14 _routingInfo >= 2^63)
    // -------------------------------------------------------------------------

    @Test
    public void anisetteCodecEncodesFetchDecodesHighBit0x14HandlesErrorsAndZeroesSecrets() throws Exception {
        UUID akid = UUID.fromString("aaaaaaaa-1111-4222-8333-444444444444");
        byte[] cmd = WatchAnisetteCodec.encodeFetchAnisetteCommand(akid, true);
        Object decodedCmd = AppleBinaryPropertyList.decode(cmd);
        assertTrue(decodedCmd instanceof Map<?, ?>);
        Map<?, ?> cmdMap = (Map<?, ?>) decodedCmd;
        assertEquals(0L, cmdMap.get("aktyp"));
        assertEquals(akid.toString().toUpperCase(Locale.ROOT), cmdMap.get("akid"));
        assertEquals(1L, cmdMap.get("akcmd"));
        assertEquals(Boolean.TRUE, cmdMap.get("akarg"));

        // Watch-initiated aktyp == 0 MUST be rejected with static message
        IllegalArgumentException cmdRejected = assertThrows(
                IllegalArgumentException.class, () -> WatchAnisetteCodec.decodeReply(cmd));
        assertFalse(cmdRejected.getMessage().contains(akid.toString().toUpperCase(Locale.ROOT)));

        // Success reply with real 16-byte 0x14 high-bit _routingInfo (direct AND Uid-referenced)
        String secretMid = "MID-SECRET-BASE64-TOKEN==";
        String secretOtp = "OTP-SECRET-9988776655==";
        UUID replyId = UUID.randomUUID();
        for (boolean refViaUid : new boolean[] {false, true}) {
            byte[] akAnisetteArchive = encodeArchivedAnisetteWith0x14(
                    secretMid, secretOtp,
                    new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0x9A, (byte) 0x8B, 0x7C, 0x6D, 0x5E, 0x4F, 0x3A, 0x2B},
                    refViaUid);
            Map<String, Object> replyDict = new LinkedHashMap<>();
            replyDict.put("aktyp", 1L);
            replyDict.put("akid", replyId.toString().toUpperCase(Locale.ROOT));
            replyDict.put("akrid", akid.toString().toUpperCase(Locale.ROOT));
            replyDict.put("aksuc", Boolean.TRUE);
            replyDict.put("akret", akAnisetteArchive);
            byte[] replyBytes = AppleBinaryPropertyList.encode(replyDict);

            try (WatchAnisetteCodec.Reply reply = WatchAnisetteCodec.decodeReply(replyBytes)) {
                assertTrue(reply.success());
                assertEquals(replyId, reply.akid());
                assertEquals(akid, reply.akrid());
                assertNotNull(reply.anisetteData());
                assertArrayEquals(secretMid.getBytes(StandardCharsets.UTF_8), reply.anisetteData().machineIdUtf8());
                assertArrayEquals(secretOtp.getBytes(StandardCharsets.UTF_8), reply.anisetteData().oneTimePasswordUtf8());
                assertEquals(HIGH_BIT_ROUTING_BITS, reply.anisetteData().routingInfo());
                assertEquals("11136131312779213355", reply.anisetteData().routingInfoUnsignedString());
                assertEquals("AnisetteData[values withheld]", reply.anisetteData().toString());
                assertFalse(reply.toString().contains(secretMid));
                assertFalse(reply.toString().contains(secretOtp));

                byte[] internalMid = readByteField(reply.anisetteData(), "machineIdUtf8");
                byte[] internalOtp = readByteField(reply.anisetteData(), "oneTimePasswordUtf8");
                reply.destroy();
                assertAllZero(internalMid);
                assertAllZero(internalOtp);
                assertEquals(0L, reply.anisetteData().routingInfo());
                assertNull(reply.anisetteData().machineIdUtf8());
                assertNull(reply.anisetteData().routingInfoUnsignedString());
                assertTrue(reply.anisetteData().isDestroyed());
            }
        }

        // Non-byte[] non-null akret MUST be rejected (even when aksuc == false)
        Map<String, Object> badAkret = new LinkedHashMap<>();
        badAkret.put("aktyp", 1L);
        badAkret.put("akid", replyId.toString().toUpperCase(Locale.ROOT));
        badAkret.put("akrid", akid.toString().toUpperCase(Locale.ROOT));
        badAkret.put("aksuc", Boolean.FALSE);
        badAkret.put("akret", "unexpected-string");
        assertThrows(IllegalArgumentException.class,
                () -> WatchAnisetteCodec.decodeReply(AppleBinaryPropertyList.encode(badAkret)));

        // Failure with valid NSError archive (extracts ONLY domain & code, ignores NSLocalizedDescription)
        byte[] nsErrorArchive = NsurlSessionArchiveCodec.encodeError(
                new NsurlSessionArchiveCodec.ArchivedError(
                        "AKAnisetteErrorDomain", -8004L, "Secret user info description", null));
        Map<String, Object> errReply = new LinkedHashMap<>();
        errReply.put("aktyp", 1L);
        errReply.put("akid", replyId.toString().toUpperCase(Locale.ROOT));
        errReply.put("akrid", akid.toString().toUpperCase(Locale.ROOT));
        errReply.put("aksuc", Boolean.FALSE);
        errReply.put("akerd", nsErrorArchive);
        try (WatchAnisetteCodec.Reply reply = WatchAnisetteCodec.decodeReply(AppleBinaryPropertyList.encode(errReply))) {
            assertFalse(reply.success());
            assertNull(reply.anisetteData());
            assertEquals("AKAnisetteErrorDomain", reply.errorDomain());
            assertEquals(Long.valueOf(-8004L), reply.errorCode());
        }

        // Failure with malformed akerd bytes MUST NOT mask aksuc == false!
        Map<String, Object> corruptErrReply = new LinkedHashMap<>();
        corruptErrReply.put("aktyp", 1L);
        corruptErrReply.put("akid", replyId.toString().toUpperCase(Locale.ROOT));
        corruptErrReply.put("akrid", akid.toString().toUpperCase(Locale.ROOT));
        corruptErrReply.put("aksuc", Boolean.FALSE);
        corruptErrReply.put("akerd", new byte[] {1, 2, 3, 4, 5});
        try (WatchAnisetteCodec.Reply reply =
                     WatchAnisetteCodec.decodeReply(AppleBinaryPropertyList.encode(corruptErrReply))) {
            assertFalse(reply.success());
            assertNull(reply.anisetteData());
            assertNull(reply.errorDomain());
            assertNull(reply.errorCode());
        }
    }

    // -------------------------------------------------------------------------
    // 5. WatchAccountSession, OperationalRequestTracker & BridgeIpcDispatcher
    // -------------------------------------------------------------------------

    @Test
    public void watchAccountSessionCoalescingCorrelationTtlTimeoutAndDestroy() {
        try (WatchAccountSession session = new WatchAccountSession(PAIR, EPOCH)) {
            long mono = 10_000L;
            long wall = 1_750_000_000_000L;

            // Accounts coalescing up to MAX_COALESCED_WAITERS (16), 17th rejected
            UUID req0 = UUID.randomUUID();
            assertTrue(session.prepareAccountsRefresh(req0, mono) instanceof WatchAccountSession.PrepareOutcome.SendNew);
            String msgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            session.markAccountsRequestSent(req0, msgUuid, mono);

            List<UUID> allWaiters = new ArrayList<>();
            allWaiters.add(req0);
            for (int i = 1; i < WatchAccountSession.MAX_COALESCED_WAITERS; i++) {
                UUID next = UUID.randomUUID();
                WatchAccountSession.PrepareOutcome outcome = session.prepareAccountsRefresh(next, mono + i);
                assertTrue(outcome instanceof WatchAccountSession.PrepareOutcome.Coalesced);
                assertEquals(msgUuid, ((WatchAccountSession.PrepareOutcome.Coalesced) outcome).messageUuid());
                allWaiters.add(next);
            }
            assertThrows(IllegalStateException.class,
                    () -> session.prepareAccountsRefresh(UUID.randomUUID(), mono + 100));

            // Unsolicited/mismatched response ignored without clearing pending slot
            try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse empty =
                         WatchAccountsInfoCodec.decodeAccountsInfoResponse(new byte[0])) {
                WatchAccountSession.AccountsOutcome unmatched =
                        session.recordAccountsInfoResponse(UUID.randomUUID().toString(), empty, wall);
                assertFalse(unmatched.matched());
                assertTrue(unmatched.completedRequestIds().isEmpty());

                // Unsolicited malformed also ignored without mutating lastErrorCode
                assertFalse(session.recordAccountsInfoMalformed(UUID.randomUUID().toString(), wall).matched());
                assertNull(session.snapshot().lastErrorCode());

                // Matched response completes all 16 waiters
                WatchAccountSession.AccountsOutcome matched =
                        session.recordAccountsInfoResponse(msgUuid.toLowerCase(Locale.ROOT), empty, wall);
                assertTrue(matched.matched());
                assertEquals(allWaiters, matched.completedRequestIds());
                assertEquals(1L, session.snapshot().revision());
            }

            // Anisette correlation, TTL expiry, copyFreshAnisette before poll(), and poll() wiping
            UUID anisetteReq = UUID.randomUUID();
            UUID akid = UUID.randomUUID();
            String anisetteMsgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            assertTrue(session.prepareAnisetteFetch(anisetteReq, mono + 500)
                    instanceof WatchAccountSession.PrepareOutcome.SendNew);
            session.markAnisetteRequestSent(anisetteReq, akid, anisetteMsgUuid, mono + 500);

            try (WatchAnisetteCodec.AnisetteData rawData = new WatchAnisetteCodec.AnisetteData(
                    "MID-1".getBytes(StandardCharsets.UTF_8),
                    "OTP-1".getBytes(StandardCharsets.UTF_8),
                    HIGH_BIT_ROUTING_BITS);
                 WatchAnisetteCodec.Reply wrongAkrid = new WatchAnisetteCodec.Reply(
                         UUID.randomUUID(), UUID.randomUUID(), true, rawData.copy(), null, null);
                 WatchAnisetteCodec.Reply goodReply = new WatchAnisetteCodec.Reply(
                         UUID.randomUUID(), akid, true, rawData.copy(), null, null)) {
                assertFalse(session.recordAnisetteReply(wrongAkrid, mono + 600, wall + 600).matched());

                WatchAccountSession.AnisetteOutcome matched =
                        session.recordAnisetteReply(goodReply, mono + 600, wall + 600);
                assertTrue(matched.matched());
                assertTrue(matched.success());
                assertEquals(List.of(anisetteReq), matched.completedRequestIds());

                try (WatchAnisetteCodec.AnisetteData fresh = session.copyFreshAnisette(mono + 600 + 59_999L)) {
                    assertNotNull(fresh);
                    assertEquals("11136131312779213355", fresh.routingInfoUnsignedString());
                }
                // Directly expired BEFORE poll()!
                assertNull(session.copyFreshAnisette(mono + 600 + WatchAccountSession.ANISETTE_TTL_MS));
                assertNull(session.copyFreshAnisette(mono + 599L)); // negative clock delta

                // poll() wipes Anisette and zeroes BOTH timestamps!
                WatchAccountSession.PollOutcome expired = session.poll(
                        mono + 600 + WatchAccountSession.ANISETTE_TTL_MS,
                        wall + 600 + WatchAccountSession.ANISETTE_TTL_MS);
                assertTrue(expired.snapshotChanged());
                WatchAccountsInfoCodec.Snapshot afterExpiry = session.snapshot();
                assertFalse(afterExpiry.anisettePresent());
                assertEquals(0L, afterExpiry.anisetteObservedAtMs());
                assertEquals(0L, afterExpiry.anisetteExpiresAtMs());
            }

            // RPC timeouts for both accounts and Anisette
            UUID tAcct = UUID.randomUUID();
            UUID tAnis = UUID.randomUUID();
            session.markAccountsRequestSent(tAcct, UUID.randomUUID().toString(), mono + 100_000L);
            session.markAnisetteRequestSent(tAnis, UUID.randomUUID(), UUID.randomUUID().toString(), mono + 100_000L);
            WatchAccountSession.PollOutcome timedOut = session.poll(
                    mono + 100_000L + WatchAccountSession.RPC_TIMEOUT_MS,
                    wall + 100_000L + WatchAccountSession.RPC_TIMEOUT_MS);
            assertTrue(timedOut.snapshotChanged());
            assertEquals(List.of(tAcct), timedOut.timedOutAccountsRequestIds());
            assertEquals(List.of(tAnis), timedOut.timedOutAnisetteRequestIds());
            assertEquals("ANISETTE_TIMEOUT", session.snapshot().lastErrorCode());

            session.destroy();
            assertTrue(session.isDestroyed());
            assertNull(session.copyWatchAkDevice());
            assertNull(session.copyFreshAnisette(mono + 200_000L));
        }
    }

    @Test
    public void operationalRequestTrackerAndDispatcherHandleWatchAccountsLifecycle() {
        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(8, statuses::add);
        UUID epoch = tracker.newEpoch();
        UUID reqAcct = UUID.randomUUID();
        UUID reqAnis = UUID.randomUUID();
        long now = 5_000L;

        BridgeCommandCodec.Request r1 = new BridgeCommandCodec.Request(
                reqAcct, epoch, now + 60_000L, WatchAccountsInfoCodec.COMMAND_REFRESH);
        BridgeCommandCodec.Request r2 = new BridgeCommandCodec.Request(
                reqAnis, epoch, now + 60_000L, WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE);
        assertTrue(tracker.accept(r1, now, () -> true));
        assertTrue(tracker.accept(r2, now, () -> true));
        tracker.idsQueued(r1, NanoSystemSettingsDiagnostics.TOPIC, UUID.randomUUID().toString(),
                NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE);
        tracker.idsQueued(r2, IdsApplicationRoute.ANISETTE_SERVICE, UUID.randomUUID().toString(), 0);

        // Wrong epoch is ignored
        tracker.completeNssAccountsRequest(reqAcct, UUID.randomUUID(), true, now + 100);
        tracker.completeAnisetteRequest(reqAnis, UUID.randomUUID(), true, now + 100);
        assertEquals(4, statuses.size()); // 2 HAL_ACCEPTED + 2 IDS_QUEUED

        // Matching epoch completes
        tracker.completeNssAccountsRequest(reqAcct, epoch, true, now + 200);
        tracker.completeAnisetteRequest(reqAnis, epoch, false, now + 200);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(4).stage());
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(5).stage());

        // BridgeIpcDispatcher monotonic revision + disconnect clear
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] notified = new int[] {0};
        BridgeIpcDispatcher.OnWatchAccountsListener listener = () -> notified[0]++;
        dispatcher.addWatchAccountsListener(listener);
        try {
            dispatcher.updateConnectionState(true, "Watch");
            WatchAccountsInfoCodec.Snapshot s2 = new WatchAccountsInfoCodec.Snapshot(
                    1, PAIR, epoch, 2L, 1_750_000_002_000L, List.of(), true, 1_750_000_002_000L,
                    false, 0L, 0L, null);
            WatchAccountsInfoCodec.Snapshot s1Stale = new WatchAccountsInfoCodec.Snapshot(
                    1, PAIR, epoch, 1L, 1_750_000_001_000L, List.of(), false, 0L,
                    false, 0L, 0L, null);
            dispatcher.observeWatchAccounts(s2);
            assertEquals(s2, dispatcher.watchAccounts(PAIR, epoch));
            dispatcher.observeWatchAccounts(s1Stale); // stale revision ignored
            assertEquals(s2, dispatcher.watchAccounts(PAIR, epoch));
            assertEquals(1, notified[0]);
            dispatcher.clearWatchAccounts();
            assertNull(dispatcher.watchAccounts(PAIR, epoch));
            assertEquals(2, notified[0]);
            dispatcher.observeWatchAccounts(s2);
            dispatcher.updateConnectionState(false, "Watch");
            assertNull(dispatcher.watchAccounts(PAIR, epoch));
        } finally {
            dispatcher.removeWatchAccountsListener(listener);
            dispatcher.clearWatchAccounts();
            dispatcher.updateConnectionState(false, null);
        }
    }

    // -------------------------------------------------------------------------
    // Test fixture helpers (including real 16-byte 0x14 CFBinaryPList writer)
    // -------------------------------------------------------------------------

    static byte[] encode13KeyAkDevice(
            String udid, String provId, String desc, String rom, String mlb, String model,
            String color, String enclosureColor, String localeId,
            Long coverGlass, Long housing, Long backing, Long linkType) {
        KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid rootUid = b.reserve();
        AppleBinaryPropertyList.Uid localeUid = b.reserve();
        AppleBinaryPropertyList.Uid localeIdUid = b.add(localeId);
        AppleBinaryPropertyList.Uid localeClassUid = b.addClass(
                "__NSCFLocale", List.of("__NSCFLocale", "NSLocale", "NSObject"));
        Map<String, Object> localeMap = new LinkedHashMap<>();
        localeMap.put("$class", localeClassUid);
        localeMap.put("NS.identifier", localeIdUid);
        b.set(localeUid, localeMap);

        AppleBinaryPropertyList.Uid akClassUid = b.addClass("AKDevice", List.of("AKDevice", "NSObject"));
        Map<String, Object> dev = new LinkedHashMap<>();
        dev.put("$class", akClassUid);
        dev.put("_uniqueDeviceIdentifier", b.add(udid));
        dev.put("_provisioningDeviceIdentifier", b.add(provId));
        dev.put("_serverFriendlyDescription", b.add(desc));
        dev.put("_ROMAddress", b.add(rom));
        dev.put("_MLBSerialNumber", b.add(mlb));
        dev.put("_modelNumber", b.add(model));
        dev.put("_color", b.add(color));
        dev.put("_enclosureColor", b.add(enclosureColor));
        dev.put("_locale", localeUid);
        // Mix direct scalar Long and Uid-referenced NSNumber Long!
        dev.put("_coverGlassColor", coverGlass);
        dev.put("_housingColor", housing);
        dev.put("_backingColor", b.add(backing));
        dev.put("_linkType", b.add(linkType));
        b.set(rootUid, dev);
        return b.finish(rootUid);
    }

    /**
     * Patches a real 16-byte {@code 0x14} CFBinaryPList integer into a valid
     * {@code NSKeyedArchiver} bplist00 containing a single {@code TestObj.val}.
     */
    static byte[] encodeKeyedArchiveWith0x14(byte[] sixteenBytes, boolean viaUid) {
        assertEquals(16, sixteenBytes.length);
        long sentinel = 0x1122_3344_5566_7788L;
        KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid rootUid = b.reserve();
        AppleBinaryPropertyList.Uid clsUid = b.addClass("TestObj", List.of("TestObj", "NSObject"));
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("$class", clsUid);
        obj.put("val", viaUid ? b.add(Long.valueOf(sentinel)) : Long.valueOf(sentinel));
        b.set(rootUid, obj);
        return replace0x13SentinelWith0x14(b.finish(rootUid), sentinel, sixteenBytes);
    }

    /**
     * Builds a real {@code NSKeyedArchiver} {@code AKAnisetteData} archive whose
     * {@code _routingInfo} is encoded on the wire as a genuine 16-byte {@code 0x14} integer.
     */
    static byte[] encodeArchivedAnisetteWith0x14(
            String machineId, String oneTimePassword, byte[] sixteenBytes, boolean viaUid) {
        assertEquals(16, sixteenBytes.length);
        long sentinel = 0x1122_3344_5566_7788L;
        KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid rootUid = b.reserve();
        AppleBinaryPropertyList.Uid midUid = b.add(machineId);
        AppleBinaryPropertyList.Uid otpUid = b.add(oneTimePassword);
        AppleBinaryPropertyList.Uid clsUid = b.addClass("AKAnisetteData", List.of("AKAnisetteData", "NSObject"));
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("$class", clsUid);
        obj.put("_machineID", midUid);
        obj.put("_oneTimePassword", otpUid);
        obj.put("_routingInfo", viaUid ? b.add(Long.valueOf(sentinel)) : Long.valueOf(sentinel));
        b.set(rootUid, obj);
        return replace0x13SentinelWith0x14(b.finish(rootUid), sentinel, sixteenBytes);
    }

    /**
     * Rewrites the 9-byte {@code 0x13 <sentinel>} integer object in a bplist00 into a
     * genuine 17-byte {@code 0x14 <16-byte-big-endian>} object, updating all offset-table
     * entries and trailer fields cleanly.
     */
    private static byte[] replace0x13SentinelWith0x14(byte[] bplist, long sentinel, byte[] sixteenBytes) {
        byte[] needle = new byte[9];
        needle[0] = 0x13;
        for (int i = 0; i < 8; i++) {
            needle[1 + i] = (byte) (sentinel >>> ((7 - i) * 8));
        }
        int trailer = bplist.length - 32;
        int offsetSize = bplist[trailer + 6] & 0xff;
        int refSize = bplist[trailer + 7] & 0xff;
        int objCount = (int) readBigEndian(bplist, trailer + 8, 8);
        long topObj = readBigEndian(bplist, trailer + 16, 8);
        int offsetTableStart = (int) readBigEndian(bplist, trailer + 24, 8);

        int matchPos = -1;
        for (int i = 8; i <= offsetTableStart - needle.length; i++) {
            boolean ok = true;
            for (int j = 0; j < needle.length; j++) {
                if (bplist[i + j] != needle[j]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                matchPos = i;
                break;
            }
        }
        assertTrue("Expected sentinel 0x13 object in bplist", matchPos >= 8);

        int delta = 17 - 9; // +8 bytes
        int newOffsetTableStart = offsetTableStart + delta;
        int newOffsetSize = AppleBinaryPropertyList.bytesRequired(newOffsetTableStart);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(bplist, 0, matchPos);
        out.write(0x14);
        out.write(sixteenBytes, 0, 16);
        out.write(bplist, matchPos + 9, offsetTableStart - (matchPos + 9));

        for (int idx = 0; idx < objCount; idx++) {
            long off = readBigEndian(bplist, offsetTableStart + idx * offsetSize, offsetSize);
            if (off > matchPos) {
                off += delta;
            }
            writeBigEndian(out, off, newOffsetSize);
        }
        for (int i = 0; i < 6; i++) out.write(0);
        out.write(newOffsetSize);
        out.write(refSize);
        writeBigEndian(out, objCount, 8);
        writeBigEndian(out, topObj, 8);
        writeBigEndian(out, newOffsetTableStart, 8);
        return out.toByteArray();
    }

    private static long readBigEndian(byte[] buf, int off, int width) {
        long val = 0L;
        for (int i = 0; i < width; i++) {
            val = (val << 8) | (buf[off + i] & 0xffL);
        }
        return val;
    }

    private static void writeBigEndian(ByteArrayOutputStream out, long val, int width) {
        for (int i = width - 1; i >= 0; i--) {
            out.write((int) (val >>> (i * 8)) & 0xff);
        }
    }

    private static byte[] readByteField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (byte[]) f.get(target);
    }

    private static void assertAllZero(byte[] bytes) {
        assertNotNull(bytes);
        for (byte b : bytes) {
            assertEquals("Expected zeroed secret byte", 0, b);
        }
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static void writeFieldVarint(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeFieldBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeFieldString(ByteArrayOutputStream out, int field, String value) {
        writeFieldBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }
}
