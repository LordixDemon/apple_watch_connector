package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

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
 * Phase A3 unit tests for {@link AppleBinaryPropertyList.WipeableUtf8String},
 * {@link KeyedArchiverCodec}, {@link WatchAccountSyncCodec}, {@link WatchAccountSyncIpcCodec},
 * {@link WatchAccountSyncSession}, {@link WatchAccountSession} A3 helpers, and
 * {@link OperationalRequestTracker} accounts-sync lifecycle.
 */
public final class WatchAccountSyncPhaseA3Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

    @Test
    public void wipeableUtf8StringRoundTripsAsciiAndUnicodeRejectsMalformedAndWipes() {
        byte[] asciiBytes = "secret-ascii-token-0123456789".getBytes(StandardCharsets.UTF_8);
        String unicodeText = "Пароль-秘密-🔐-café";
        byte[] unicodeBytes = unicodeText.getBytes(StandardCharsets.UTF_8);

        try (AppleBinaryPropertyList.WipeableUtf8String ascii =
                     new AppleBinaryPropertyList.WipeableUtf8String(asciiBytes);
             AppleBinaryPropertyList.WipeableUtf8String unicode =
                     new AppleBinaryPropertyList.WipeableUtf8String(unicodeBytes);
             AppleBinaryPropertyList.WipeableUtf8String empty =
                     new AppleBinaryPropertyList.WipeableUtf8String(new byte[0])) {
            assertEquals("WipeableUtf8String[values withheld]", ascii.toString());
            assertEquals("WipeableUtf8String[values withheld]", unicode.toString());

            // Verify raw bplist tag markers: 0x50 (ASCII) vs 0x60 (UTF-16BE)
            byte[] encodedAsciiSingle = AppleBinaryPropertyList.encodeBounded(ascii, 256);
            byte[] encodedUnicodeSingle = AppleBinaryPropertyList.encodeBounded(unicode, 256);
            assertEquals("ASCII WipeableUtf8String must encode as bplist 0x50 marker",
                    0x50, encodedAsciiSingle[8] & 0xF0);
            assertEquals("Non-ASCII WipeableUtf8String must encode as bplist 0x60 marker",
                    0x60, encodedUnicodeSingle[8] & 0xF0);

            Map<String, Object> map = new LinkedHashMap<>();
            map.put("ascii", ascii);
            map.put("unicode", unicode);
            map.put("empty", empty);
            byte[] encoded = AppleBinaryPropertyList.encodeBounded(map, 4096);
            @SuppressWarnings("unchecked")
            Map<String, Object> decoded = (Map<String, Object>) AppleBinaryPropertyList.decode(encoded);
            assertEquals("secret-ascii-token-0123456789", decoded.get("ascii"));
            assertEquals(unicodeText, decoded.get("unicode"));
            assertEquals("", decoded.get("empty"));

            byte[] asciiBacking = ascii.rawBytesRef();
            ascii.destroy();
            assertTrue(ascii.isDestroyed());
            assertArrayEquals("destroy() must zero internal UTF-8 bytes",
                    new byte[asciiBacking.length], asciiBacking);
            assertThrows(IllegalStateException.class, ascii::rawBytesRef);
            assertThrows(IllegalStateException.class, () -> AppleBinaryPropertyList.encode(ascii));
        }

        // Byte-level RFC 3629 rejection: overlong, surrogate, >U+10FFFF, truncated, bad continuation
        byte[][] malformedCases = new byte[][] {
                new byte[] {(byte) 0xC0, (byte) 0xAF},
                new byte[] {(byte) 0xE0, (byte) 0x80, (byte) 0xAF},
                new byte[] {(byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0xAF},
                new byte[] {(byte) 0xED, (byte) 0xA0, (byte) 0x80},
                new byte[] {(byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80},
                new byte[] {(byte) 0xE2, (byte) 0x82},
                new byte[] {(byte) 0xC2, 0x20},
                new byte[] {(byte) 0x80}
        };
        for (byte[] bad : malformedCases) {
            assertThrows(IllegalArgumentException.class,
                    () -> new AppleBinaryPropertyList.WipeableUtf8String(bad));
        }

        // Overflow-safe bounds checking on isValidUtf8
        byte[] singleByte = new byte[] {'a'};
        assertFalse(AppleBinaryPropertyList.isValidUtf8(singleByte, 1, Integer.MAX_VALUE));
        assertFalse(AppleBinaryPropertyList.isValidUtf8(singleByte, Integer.MAX_VALUE, 1));
        assertFalse(AppleBinaryPropertyList.isValidUtf8(singleByte, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertFalse(AppleBinaryPropertyList.isValidUtf8(singleByte, 2, 0));
        assertTrue(AppleBinaryPropertyList.isValidUtf8(singleByte, 1, 0));

        // Direct encodeData sizing across <15, >=15, and >255 lengths + encodeBounded limit check
        byte[] small = new byte[] {1, 2, 3, 4};
        byte[] medium = new byte[40];
        Arrays.fill(medium, (byte) 0x5A);
        byte[] large = new byte[300];
        Arrays.fill(large, (byte) 0x7B);
        Map<String, Object> dataMap = new LinkedHashMap<>();
        dataMap.put("s", small);
        dataMap.put("m", medium);
        dataMap.put("l", large);
        byte[] encodedData = AppleBinaryPropertyList.encodeBounded(dataMap, 4096);
        @SuppressWarnings("unchecked")
        Map<String, Object> decodedData = (Map<String, Object>) AppleBinaryPropertyList.decode(encodedData);
        assertArrayEquals(small, (byte[]) decodedData.get("s"));
        assertArrayEquals(medium, (byte[]) decodedData.get("m"));
        assertArrayEquals(large, (byte[]) decodedData.get("l"));
        assertThrows(IllegalArgumentException.class,
                () -> AppleBinaryPropertyList.encodeBounded(dataMap, 128));
    }

    @Test
    public void keyedArchiverBuilderExtensionsWipeFailClosedAndSanitizeErrors() {
        byte[] secretRaw = "top-secret-builder-value".getBytes(StandardCharsets.UTF_8);
        byte[] secretBin = new byte[] {9, 8, 7, 6, 5};
        byte[] archived;
        KeyedArchiverCodec.Builder builder = new KeyedArchiverCodec.Builder();
        try (builder) {
            AppleBinaryPropertyList.Uid secretStrUid = builder.addSecretUtf8(secretRaw);
            AppleBinaryPropertyList.Uid existingElem = builder.add("reused-elem");
            AppleBinaryPropertyList.Uid msetUid = builder.addSet(List.of(existingElem, "inline-elem"), true);
            AppleBinaryPropertyList.Uid isetUid = builder.addSet(List.of("immutable-elem"), false);
            AppleBinaryPropertyList.Uid arrUid = builder.addArray(List.of(existingElem, "arr-inline"), false);
            AppleBinaryPropertyList.Uid null1 = builder.addNsNull();
            AppleBinaryPropertyList.Uid null2 = builder.addNsNull();
            assertEquals("addNsNull must reuse cached NSNull UID", null1, null2);

            AppleBinaryPropertyList.Uid errUid = builder.addError("ACErrorDomain", 5L, null);

            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("secret", secretStrUid);
            root.put("bin", secretBin);
            root.put("mset", msetUid);
            root.put("iset", isetUid);
            root.put("arr", arrUid);
            root.put("nsnull", null1);
            root.put("err", errUid);
            root.put("flag", builder.add(Boolean.TRUE));
            AppleBinaryPropertyList.Uid rootUid = builder.addObjectDictionary(root, true);

            assertThrows(IllegalArgumentException.class, () -> builder.finishBounded(rootUid, 64));
            archived = builder.finishBounded(rootUid, 8192);
        }

        // Builder must have wiped the byte[] it held and must fail closed post-close
        assertArrayEquals(new byte[secretBin.length], secretBin);
        assertThrows(IllegalStateException.class, () -> builder.add("after-close"));
        assertThrows(IllegalStateException.class, () -> builder.addSecretUtf8(secretRaw));
        assertThrows(IllegalStateException.class, () -> builder.addSet(List.of(), true));
        assertThrows(IllegalStateException.class, () -> builder.addArray(List.of(), false));
        assertThrows(IllegalStateException.class, builder::addNsNull);
        assertThrows(IllegalStateException.class, () -> builder.addError("ACErrorDomain", 1L, null));
        assertThrows(IllegalStateException.class, builder::reserve);

        KeyedArchiverCodec.Archive decoded = KeyedArchiverCodec.decodeArchive(archived, 8192, 256, true);
        try {
            List<Object> objects = decoded.objects();
            KeyedArchiverCodec.DecodeBudget budget = new KeyedArchiverCodec.DecodeBudget();
            Map<String, Object> dict = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, decoded.topReference(), "root", budget);

            assertEquals("top-secret-builder-value",
                    KeyedArchiverCodec.requireStringObject(objects, dict.get("secret"), "secret", budget));
            assertEquals(Boolean.TRUE,
                    KeyedArchiverCodec.optionalBooleanField(objects, dict.get("flag"), "flag"));
            assertNull(KeyedArchiverCodec.optionalBooleanField(objects, dict.get("nsnull"), "nsnull"));

            // Verify NSMutableSet, immutable NSSet, and existing-UID passthrough
            Map<String, Object> msetMap = KeyedArchiverCodec.requireObjectDictionary(
                    objects, dict.get("mset"), "mset");
            KeyedArchiverCodec.requireExactClass(objects, msetMap.get("$class"), "NSMutableSet");
            List<Object> msetObjs = KeyedArchiverCodec.requireList(msetMap.get("NS.objects"), "mset objs");
            Map<String, Object> isetMap = KeyedArchiverCodec.requireObjectDictionary(
                    objects, dict.get("iset"), "iset");
            KeyedArchiverCodec.requireExactClass(objects, isetMap.get("$class"), "NSSet");
            List<Object> isetObjs = KeyedArchiverCodec.requireList(isetMap.get("NS.objects"), "iset objs");
            assertEquals(1, isetObjs.size());
            assertEquals("immutable-elem",
                    KeyedArchiverCodec.requireStringObject(objects, isetObjs.get(0), "iset0", budget));
            Map<String, Object> arrMap = KeyedArchiverCodec.requireObjectDictionary(
                    objects, dict.get("arr"), "arr");
            List<Object> arrObjs = KeyedArchiverCodec.requireList(arrMap.get("NS.objects"), "arr objs");
            assertEquals("Existing Uid must be passed through without duplicating object",
                    msetObjs.get(0), arrObjs.get(0));

            // Verify NSError inline NSCode and sanitized decoding
            Map<String, Object> errRaw = KeyedArchiverCodec.requireObjectDictionary(
                    objects, dict.get("err"), "err");
            assertEquals("NSCode must be inline Long matching encodeInteger:forKey:",
                    Long.valueOf(5L), errRaw.get("NSCode"));
            assertEquals(new AppleBinaryPropertyList.Uid(0), errRaw.get("NSUserInfo"));

            KeyedArchiverCodec.ErrorInfo errInfo = KeyedArchiverCodec.decodeSanitizedError(
                    objects, dict.get("err"), budget);
            assertNotNull(errInfo);
            assertEquals("ACErrorDomain", errInfo.domain());
            assertEquals(Long.valueOf(5L), errInfo.code());
        } finally {
            decoded.wipeByteArrays();
        }

        // Malformed/PII NSError domain must be rejected by decodeSanitizedError
        byte[] badErrArchive;
        try (KeyedArchiverCodec.Builder bad = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid errUid = bad.addError("user@icloud.com bad domain", 99L, null);
            badErrArchive = bad.finishBounded(errUid, 4096);
        }
        KeyedArchiverCodec.Archive badDecoded = KeyedArchiverCodec.decodeArchive(badErrArchive);
        try {
            assertThrows(IllegalArgumentException.class, () -> KeyedArchiverCodec.decodeSanitizedError(
                    badDecoded.objects(), badDecoded.topReference(), new KeyedArchiverCodec.DecodeBudget()));
        } finally {
            badDecoded.wipeByteArrays();
        }
    }

    @Test
    public void parseDecimalLongParsesSigned64BitAndRejectsInvalidOrOverflow() {
        assertEquals(0L, WatchAccountSyncCodec.parseDecimalLong("0".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(1234567890123L,
                WatchAccountSyncCodec.parseDecimalLong("1234567890123".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(42L, WatchAccountSyncCodec.parseDecimalLong("+42".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(-42L, WatchAccountSyncCodec.parseDecimalLong("-42".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Long.MAX_VALUE, WatchAccountSyncCodec.parseDecimalLong(
                "9223372036854775807".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Long.MIN_VALUE, WatchAccountSyncCodec.parseDecimalLong(
                "-9223372036854775808".getBytes(StandardCharsets.US_ASCII)));

        String[] bad = new String[] {
                "", "+", "-", "12a3", " 123", "123 ",
                "9223372036854775808", "-9223372036854775809", "999999999999999999999"
        };
        for (String s : bad) {
            assertThrows("Expected rejection for " + s, IllegalArgumentException.class,
                    () -> WatchAccountSyncCodec.parseDecimalLong(s.getBytes(StandardCharsets.US_ASCII)));
        }
    }

    @Test
    public void wireSchemaITunesStoreMatchesWatchOs262ExactStructure() {
        UUID idn = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
        byte[] archive;
        try (WatchAccountSyncCodec.AccountPushParams params = new WatchAccountSyncCodec.AccountPushParams(
                "ACCT-ITUNES-ID-1".getBytes(StandardCharsets.UTF_8),
                "buyer@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-ITUNES-001".getBytes(StandardCharsets.UTF_8),
                "9876543210".getBytes(StandardCharsets.UTF_8),
                "PET-SECRET-TOKEN".getBytes(StandardCharsets.UTF_8),
                "PLT-OPTIONAL-TOKEN".getBytes(StandardCharsets.UTF_8),
                null,
                null,
                "143441-1,29".getBytes(StandardCharsets.UTF_8))) {
            archive = WatchAccountSyncCodec.encodeITunesStoreSyncMessage(
                    idn, WatchAccountSyncCodec.CMD_NEW, params);
        }

        KeyedArchiverCodec.Archive decoded = KeyedArchiverCodec.decodeArchive(
                archive, WatchAccountSyncCodec.MAX_ARCHIVE_BYTES, WatchAccountSyncCodec.MAX_ARCHIVE_OBJECTS, true);
        try {
            List<Object> objects = decoded.objects();
            KeyedArchiverCodec.DecodeBudget budget = new KeyedArchiverCodec.DecodeBudget();

            // Root must be NSMutableDictionary
            Map<String, Object> rootObj = KeyedArchiverCodec.requireObjectDictionary(
                    objects, decoded.topReference(), "root");
            KeyedArchiverCodec.requireExactClass(objects, rootObj.get("$class"), "NSMutableDictionary");
            Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, decoded.topReference(), "root", budget);
            assertEquals(idn.toString().toUpperCase(Locale.ROOT),
                    KeyedArchiverCodec.requireStringObject(objects, root.get("idn"), "idn", budget));
            assertEquals(Boolean.TRUE, KeyedArchiverCodec.optionalBooleanField(objects, root.get("nrp"), "nrp"));
            assertEquals(Boolean.FALSE, KeyedArchiverCodec.optionalBooleanField(objects, root.get("irp"), "irp"));

            Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(objects, root.get("pld"), "pld", budget);
            assertEquals("new", KeyedArchiverCodec.requireStringObject(objects, pld.get("cmd"), "cmd", budget));

            // ACAccount assertions
            Map<String, Object> acc = KeyedArchiverCodec.requireObjectDictionary(objects, pld.get("acc"), "acc");
            KeyedArchiverCodec.requireExactClass(objects, acc.get("$class"), "ACAccount");
            assertTrue("authenticated must be UID to Boolean.FALSE",
                    acc.get("authenticated") instanceof AppleBinaryPropertyList.Uid);
            assertEquals(Boolean.FALSE, KeyedArchiverCodec.resolveObject(objects, acc.get("authenticated"), "auth"));
            assertEquals("wasProvisionedDataclassesReset must be inline Boolean.FALSE",
                    Boolean.FALSE, acc.get("wasProvisionedDataclassesReset"));
            assertEquals("wasEnabledDataclassesReset must be inline Boolean.FALSE",
                    Boolean.FALSE, acc.get("wasEnabledDataclassesReset"));
            assertEquals("ACCT-ITUNES-ID-1",
                    KeyedArchiverCodec.requireStringObject(objects, acc.get("identifier"), "id", budget));
            assertEquals("buyer@icloud.test",
                    KeyedArchiverCodec.requireStringObject(objects, acc.get("username"), "user", budget));

            // ACAccountType: visibility MUST be UID to Long(1L), NOT inline!
            Map<String, Object> accType = KeyedArchiverCodec.requireObjectDictionary(
                    objects, acc.get("accountType"), "accountType");
            KeyedArchiverCodec.requireExactClass(objects, accType.get("$class"), "ACAccountType");
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    KeyedArchiverCodec.requireStringObject(objects, accType.get("identifier"), "typeId", budget));
            assertTrue("ACAccountType.visibility MUST be UID to NSNumber, NOT inline",
                    accType.get("visibility") instanceof AppleBinaryPropertyList.Uid);
            assertEquals(Long.valueOf(1L),
                    KeyedArchiverCodec.resolveObject(objects, accType.get("visibility"), "visibility"));

            // accountProperties: dsid is signed Long UID (NOT string, NOT DSPersonID!)
            Map<String, Object> props = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, acc.get("accountProperties"), "props", budget);
            assertEquals(Boolean.TRUE,
                    KeyedArchiverCodec.optionalBooleanField(objects, props.get("isRemoteDeviceChange"), "remote"));
            assertEquals("ALT-ITUNES-001",
                    KeyedArchiverCodec.requireStringObject(objects, props.get("altDSID"), "altDSID", budget));
            assertEquals(Long.valueOf(9876543210L),
                    KeyedArchiverCodec.resolveObject(objects, props.get("dsid"), "dsid"));
            assertFalse("Must never emit DSPersonID", props.containsKey("DSPersonID"));
            assertEquals("143441-1,29",
                    KeyedArchiverCodec.requireStringObject(objects, props.get("storefrontID"), "sf", budget));

            // ACAccountCredential: EXACTLY 4 keys (+ $class), plain NSString, dirtyProperties = NSMutableSet!
            Map<String, Object> cred = KeyedArchiverCodec.requireObjectDictionary(
                    objects, acc.get("credential"), "cred");
            KeyedArchiverCodec.requireExactClass(objects, cred.get("$class"), "ACAccountCredential");
            assertEquals("ACAccountCredential must have $class + exactly 4 keys", 5, cred.size());
            assertTrue(cred.containsKey("credentialItems"));
            assertTrue(cred.containsKey("credentialType"));
            assertTrue(cred.containsKey("dirtyProperties"));
            assertTrue(cred.containsKey("_requiresTouchID"));

            Map<String, Object> credItems = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, cred.get("credentialItems"), "credItems", budget);
            Object pwdVal = KeyedArchiverCodec.resolveObject(objects, credItems.get("password"), "pwd");
            assertTrue("credentialItems value must be plain NSString, NEVER ACZeroingString",
                    pwdVal instanceof String);
            assertEquals("PET-SECRET-TOKEN", pwdVal);

            Map<String, Object> dirtySet = KeyedArchiverCodec.requireObjectDictionary(
                    objects, cred.get("dirtyProperties"), "dirtyProperties");
            KeyedArchiverCodec.requireExactClass(objects, dirtySet.get("$class"), "NSMutableSet");
            List<Object> dirtyObjs = KeyedArchiverCodec.requireList(dirtySet.get("NS.objects"), "dirtyObjs");
            assertEquals(1, dirtyObjs.size());
            assertEquals("credentialItems",
                    KeyedArchiverCodec.requireStringObject(objects, dirtyObjs.get(0), "dirty0", budget));

            // opt: ACAskForReply=@YES, optional PLT, ZERO companion device options!
            Map<String, Object> opt = KeyedArchiverCodec.decodeKeyedDictionary(objects, pld.get("opt"), "opt", budget);
            assertEquals(Boolean.TRUE,
                    KeyedArchiverCodec.optionalBooleanField(objects, opt.get(WatchAccountSyncCodec.OPT_ASK_FOR_REPLY), "ask"));
            assertEquals("PLT-OPTIONAL-TOKEN", KeyedArchiverCodec.requireStringObject(
                    objects, opt.get(WatchAccountSyncCodec.OPT_PASSWORDLESS_TOKEN), "plt", budget));
            assertFalse(opt.containsKey(WatchAccountSyncCodec.OPT_COMPANION_UDID));
            assertFalse(opt.containsKey(WatchAccountSyncCodec.OPT_COMPANION_CLIENT_INFO));
        } finally {
            decoded.wipeByteArrays();
        }

        // Omitted dsidUtf8 omits "dsid"; non-numeric dsidUtf8 fails closed
        try (WatchAccountSyncCodec.AccountPushParams noDsid = new WatchAccountSyncCodec.AccountPushParams(
                "ID-2".getBytes(StandardCharsets.UTF_8),
                "buyer@icloud.test".getBytes(StandardCharsets.UTF_8),
                null, null,
                "PET".getBytes(StandardCharsets.UTF_8), null, null, null, null)) {
            byte[] encoded = WatchAccountSyncCodec.encodeITunesStoreSyncMessage(idn, WatchAccountSyncCodec.CMD_AUTH, noDsid);
            KeyedArchiverCodec.Archive a = KeyedArchiverCodec.decodeArchive(encoded);
            try {
                KeyedArchiverCodec.DecodeBudget b = new KeyedArchiverCodec.DecodeBudget();
                Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(a.objects(), a.topReference(), "r", b);
                Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(a.objects(), root.get("pld"), "p", b);
                Map<String, Object> acc = KeyedArchiverCodec.requireObjectDictionary(a.objects(), pld.get("acc"), "a");
                Map<String, Object> props = KeyedArchiverCodec.decodeKeyedDictionary(a.objects(), acc.get("accountProperties"), "pr", b);
                assertFalse("dsid must be omitted when dsidUtf8 is null", props.containsKey("dsid"));
            } finally {
                a.wipeByteArrays();
            }
        }
        try (WatchAccountSyncCodec.AccountPushParams badDsid = new WatchAccountSyncCodec.AccountPushParams(
                "ID-3".getBytes(StandardCharsets.UTF_8),
                "buyer@icloud.test".getBytes(StandardCharsets.UTF_8),
                null, "NOT_A_NUMBER".getBytes(StandardCharsets.UTF_8),
                "PET".getBytes(StandardCharsets.UTF_8), null, null, null, null)) {
            assertThrows(IllegalArgumentException.class,
                    () -> WatchAccountSyncCodec.encodeITunesStoreSyncMessage(idn, WatchAccountSyncCodec.CMD_NEW, badDsid));
        }
    }

    @Test
    public void wireSchemaAppleAccountYorktownFallbackDeleteAndReplies() {
        UUID idn = UUID.randomUUID();

        // 1. Yorktown primary mode (PLT + idmsdata, no rawPassword)
        byte[] yorktownBytes;
        try (WatchAccountSyncCodec.AccountPushParams params = new WatchAccountSyncCodec.AccountPushParams(
                "ICLOUD-ID-1".getBytes(StandardCharsets.UTF_8),
                "owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-ICLOUD-001".getBytes(StandardCharsets.UTF_8),
                "123456789".getBytes(StandardCharsets.UTF_8),
                null,
                "PLT-YORKTOWN".getBytes(StandardCharsets.UTF_8),
                "IDMSDATA-YORKTOWN".getBytes(StandardCharsets.UTF_8),
                null,
                null)) {
            yorktownBytes = WatchAccountSyncCodec.encodeAppleAccountSyncMessage(
                    idn, WatchAccountSyncCodec.CMD_NEW, params);
        }
        KeyedArchiverCodec.Archive yArch = KeyedArchiverCodec.decodeArchive(yorktownBytes);
        try {
            List<Object> objs = yArch.objects();
            KeyedArchiverCodec.DecodeBudget b = new KeyedArchiverCodec.DecodeBudget();
            Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(objs, yArch.topReference(), "r", b);
            Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(objs, root.get("pld"), "p", b);
            Map<String, Object> acc = KeyedArchiverCodec.requireObjectDictionary(objs, pld.get("acc"), "acc");
            assertTrue("AppleAccount authenticated must be UID to Boolean.FALSE",
                    acc.get("authenticated") instanceof AppleBinaryPropertyList.Uid);
            assertEquals(Boolean.FALSE, KeyedArchiverCodec.resolveObject(objs, acc.get("authenticated"), "auth"));
            assertFalse("Yorktown mode without rawPassword omits credential", acc.containsKey("credential"));
            assertFalse("Yorktown mode without rawPassword omits credentialType", acc.containsKey("credentialType"));

            Map<String, Object> props = KeyedArchiverCodec.decodeKeyedDictionary(
                    objs, acc.get("accountProperties"), "props", b);
            assertEquals("primary", KeyedArchiverCodec.requireStringObject(objs, props.get("accountClass"), "cls", b));
            assertEquals(Boolean.TRUE, KeyedArchiverCodec.optionalBooleanField(objs, props.get("primaryAccount"), "pa"));
            assertEquals("owner@icloud.test", KeyedArchiverCodec.requireStringObject(objs, props.get("primaryEmail"), "pe", b));
            assertEquals("owner@icloud.test", KeyedArchiverCodec.requireStringObject(objs, props.get("appleId"), "ai", b));
            assertEquals("ALT-ICLOUD-001", KeyedArchiverCodec.requireStringObject(objs, props.get("altDSID"), "alt", b));
            assertEquals("123456789", KeyedArchiverCodec.requireStringObject(objs, props.get("personID"), "pid", b));
            assertFalse("AppleAccount must use personID NSString, NOT dsid", props.containsKey("dsid"));

            Map<String, Object> opt = KeyedArchiverCodec.decodeKeyedDictionary(objs, pld.get("opt"), "opt", b);
            assertEquals(Boolean.TRUE, KeyedArchiverCodec.optionalBooleanField(
                    objs, opt.get(WatchAccountSyncCodec.OPT_ASK_FOR_REPLY), "ask"));
            assertEquals("PLT-YORKTOWN", KeyedArchiverCodec.requireStringObject(
                    objs, opt.get(WatchAccountSyncCodec.OPT_PASSWORDLESS_TOKEN), "plt", b));
            assertEquals("IDMSDATA-YORKTOWN", KeyedArchiverCodec.requireStringObject(
                    objs, opt.get(WatchAccountSyncCodec.OPT_IDMS_DATA_TOKEN), "idms", b));
            assertFalse(opt.containsKey(WatchAccountSyncCodec.OPT_COMPANION_UDID));
            assertFalse(opt.containsKey(WatchAccountSyncCodec.OPT_COMPANION_CLIENT_INFO));
        } finally {
            yArch.wipeByteArrays();
        }

        // 2. Raw password fallback mode (unpaired plt ignored, credentialItems has rpassword + password)
        byte[] fallbackBytes;
        try (WatchAccountSyncCodec.AccountPushParams params = new WatchAccountSyncCodec.AccountPushParams(
                "ICLOUD-ID-2".getBytes(StandardCharsets.UTF_8),
                "owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-ICLOUD-001".getBytes(StandardCharsets.UTF_8),
                "123456789".getBytes(StandardCharsets.UTF_8),
                null,
                "UNPAIRED-PLT".getBytes(StandardCharsets.UTF_8),
                null,
                "RAW-PASS-123".getBytes(StandardCharsets.UTF_8),
                null)) {
            fallbackBytes = WatchAccountSyncCodec.encodeAppleAccountSyncMessage(
                    idn, WatchAccountSyncCodec.CMD_AUTH, params);
        }
        KeyedArchiverCodec.Archive fArch = KeyedArchiverCodec.decodeArchive(fallbackBytes);
        try {
            List<Object> objs = fArch.objects();
            KeyedArchiverCodec.DecodeBudget b = new KeyedArchiverCodec.DecodeBudget();
            Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(objs, fArch.topReference(), "r", b);
            Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(objs, root.get("pld"), "p", b);
            Map<String, Object> acc = KeyedArchiverCodec.requireObjectDictionary(objs, pld.get("acc"), "acc");
            assertEquals("password", KeyedArchiverCodec.requireStringObject(objs, acc.get("credentialType"), "ct", b));
            Map<String, Object> cred = KeyedArchiverCodec.requireObjectDictionary(objs, acc.get("credential"), "cred");
            Map<String, Object> items = KeyedArchiverCodec.decodeKeyedDictionary(objs, cred.get("credentialItems"), "ci", b);
            assertEquals("RAW-PASS-123", KeyedArchiverCodec.requireStringObject(objs, items.get("rpassword"), "rp", b));
            assertEquals("RAW-PASS-123", KeyedArchiverCodec.requireStringObject(objs, items.get("password"), "p", b));
            Map<String, Object> dirty = KeyedArchiverCodec.requireObjectDictionary(objs, cred.get("dirtyProperties"), "dp");
            KeyedArchiverCodec.requireExactClass(objs, dirty.get("$class"), "NSMutableSet");

            Map<String, Object> opt = KeyedArchiverCodec.decodeKeyedDictionary(objs, pld.get("opt"), "opt", b);
            assertEquals(1, opt.size());
            assertTrue(opt.containsKey(WatchAccountSyncCodec.OPT_ASK_FOR_REPLY));
        } finally {
            fArch.wipeByteArrays();
        }

        // 3. Fail closed when neither Yorktown pair nor raw password is supplied
        try (WatchAccountSyncCodec.AccountPushParams missing = new WatchAccountSyncCodec.AccountPushParams(
                "ID".getBytes(StandardCharsets.UTF_8), "owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                null, null, null, "PLT-ONLY".getBytes(StandardCharsets.UTF_8), null, null, null)) {
            assertThrows(IllegalArgumentException.class,
                    () -> WatchAccountSyncCodec.encodeAppleAccountSyncMessage(idn, WatchAccountSyncCodec.CMD_NEW, missing));
        }

        // 4. Delete message encode + sanitized decode
        byte[] delBytes;
        try (WatchAccountSyncCodec.DeleteAccountParams del = new WatchAccountSyncCodec.DeleteAccountParams(
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                "DEL-UUID-1".getBytes(StandardCharsets.UTF_8),
                "buyer@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-1".getBytes(StandardCharsets.UTF_8),
                "555666".getBytes(StandardCharsets.UTF_8))) {
            delBytes = WatchAccountSyncCodec.encodeDeleteAccountMessage(idn, del);
        }
        WatchAccountSyncCodec.DecodedMessage decodedDel = WatchAccountSyncCodec.decodeMessage(delBytes);
        assertFalse(decodedDel.isReply());
        assertTrue(decodedDel.needsReply());
        assertEquals(WatchAccountSyncCodec.CMD_DELETED, decodedDel.command());
        assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, decodedDel.accountType());
        assertFalse(decodedDel.toString().contains("buyer@icloud.test"));

        // 5. Replies: prompt success, failure NSError, fetch-accounts empty NSArray
        UUID replyId = UUID.randomUUID();
        byte[] promptOk = WatchAccountSyncCodec.encodePromptSuccessReply(
                replyId, idn, "USER-PROMPT-CRED".getBytes(StandardCharsets.UTF_8));
        WatchAccountSyncCodec.DecodedMessage dPromptOk = WatchAccountSyncCodec.decodeMessage(promptOk);
        assertTrue(dPromptOk.isReply());
        assertEquals(replyId, dPromptOk.idn());
        assertEquals(idn, dPromptOk.sentMessageId());
        assertEquals(Boolean.TRUE, dPromptOk.success());
        assertTrue(dPromptOk.hasResult());
        assertFalse(dPromptOk.toString().contains("USER-PROMPT-CRED"));

        byte[] failReply = WatchAccountSyncCodec.encodeFailureReply(
                replyId, idn, WatchAccountSyncCodec.AC_ERROR_DOMAIN, WatchAccountSyncCodec.AC_ERROR_ACCOUNT_ALREADY_EXISTS);
        WatchAccountSyncCodec.DecodedMessage dFail = WatchAccountSyncCodec.decodeMessage(failReply);
        assertTrue(dFail.isReply());
        assertEquals(Boolean.FALSE, dFail.success());
        assertEquals(WatchAccountSyncCodec.AC_ERROR_DOMAIN, dFail.errorDomain());
        assertEquals(Long.valueOf(5L), dFail.errorCode());
        assertFalse(dFail.hasResult());

        byte[] fetchReply = WatchAccountSyncCodec.encodeFetchAccountsReply(replyId, idn);
        WatchAccountSyncCodec.DecodedMessage dFetch = WatchAccountSyncCodec.decodeMessage(fetchReply);
        assertTrue(dFetch.isReply());
        assertEquals(Boolean.TRUE, dFetch.success());
        assertTrue(dFetch.hasResult());
        KeyedArchiverCodec.Archive fetchArch = KeyedArchiverCodec.decodeArchive(fetchReply);
        try {
            KeyedArchiverCodec.DecodeBudget fb = new KeyedArchiverCodec.DecodeBudget();
            Map<String, Object> fRoot = KeyedArchiverCodec.decodeKeyedDictionary(
                    fetchArch.objects(), fetchArch.topReference(), "r", fb);
            Map<String, Object> fPld = KeyedArchiverCodec.decodeKeyedDictionary(
                    fetchArch.objects(), fRoot.get("pld"), "p", fb);
            Map<String, Object> fRes = KeyedArchiverCodec.requireObjectDictionary(
                    fetchArch.objects(), fPld.get("res"), "res");
            KeyedArchiverCodec.requireExactClass(fetchArch.objects(), fRes.get("$class"), "NSArray");
            assertTrue("fetch-accounts reply res must be empty NSArray",
                    KeyedArchiverCodec.requireList(fRes.get("NS.objects"), "NS.objects").isEmpty());
        } finally {
            fetchArch.wipeByteArrays();
        }

        // 5b. Watch-initiated commands (irp=false): prompt (with proxied device data, zero PII),
        //     fetch-accounts, and malformed archive rejection
        UUID watchPromptId = UUID.randomUUID();
        byte[] watchPromptArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid typeUid = b.reserve();
            LinkedHashMap<String, Object> typeMap = new LinkedHashMap<>();
            typeMap.put("$class", b.addClass("ACAccountType", List.of("ACAccountType", "NSObject")));
            typeMap.put("identifier", b.add(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE));
            b.set(typeUid, typeMap);

            AppleBinaryPropertyList.Uid accUid = b.reserve();
            LinkedHashMap<String, Object> accMap = new LinkedHashMap<>();
            accMap.put("$class", b.addClass("ACAccount", List.of("ACAccount", "NSObject")));
            accMap.put("accountType", typeUid);
            accMap.put("username", b.add("watch-prompt-pii@icloud.test"));
            b.set(accUid, accMap);

            LinkedHashMap<String, Object> opt = new LinkedHashMap<>();
            opt.put(WatchAccountSyncCodec.OPT_PROXIED_DEVICE_DATA, b.add(new byte[] {7, 8, 9}));
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("cmd", b.add(WatchAccountSyncCodec.CMD_PROMPT));
            pld.put("acc", accUid);
            pld.put("opt", b.addObjectDictionary(opt, false));
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(watchPromptId.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.TRUE));
            root.put("irp", b.add(Boolean.FALSE));
            root.put("pld", b.addObjectDictionary(pld, true));
            watchPromptArchive = b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }
        WatchAccountSyncCodec.DecodedMessage dWatchPrompt = WatchAccountSyncCodec.decodeMessage(watchPromptArchive);
        assertFalse(dWatchPrompt.isReply());
        assertTrue(dWatchPrompt.needsReply());
        assertEquals(watchPromptId, dWatchPrompt.idn());
        assertEquals(WatchAccountSyncCodec.CMD_PROMPT, dWatchPrompt.command());
        assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, dWatchPrompt.accountType());
        assertTrue(dWatchPrompt.hasProxiedDeviceData());
        assertFalse(dWatchPrompt.toString().contains("watch-prompt-pii@icloud.test"));

        UUID watchFetchId = UUID.randomUUID();
        byte[] watchFetchArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("cmd", b.add(WatchAccountSyncCodec.CMD_FETCH_ACCOUNTS));
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(watchFetchId.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.TRUE));
            root.put("irp", b.add(Boolean.FALSE));
            root.put("pld", b.addObjectDictionary(pld, true));
            watchFetchArchive = b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }
        WatchAccountSyncCodec.DecodedMessage dWatchFetch = WatchAccountSyncCodec.decodeMessage(watchFetchArchive);
        assertFalse(dWatchFetch.isReply());
        assertTrue(dWatchFetch.needsReply());
        assertEquals(WatchAccountSyncCodec.CMD_FETCH_ACCOUNTS, dWatchFetch.command());
        assertEquals("unknown", dWatchFetch.accountType());
        assertFalse(dWatchFetch.hasProxiedDeviceData());

        assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncCodec.decodeMessage(null));
        assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncCodec.decodeMessage(new byte[] {1, 2, 3, 4}));

        // 6. SyncSnapshot JSON round-trip & strict key rejection
        UUID promptUuid = UUID.randomUUID();
        WatchAccountSyncCodec.SyncSnapshot snap = new WatchAccountSyncCodec.SyncSnapshot(
                1, PAIR, EPOCH, 4L, 1_760_000_000_123L,
                WatchAccountSyncCodec.SyncState.PROMPT_PENDING,
                "PUSH_APPLE_ACCOUNT",
                WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                "new",
                Boolean.FALSE,
                "ACErrorDomain",
                5L,
                "ACCOUNT_ALREADY_EXISTS",
                promptUuid,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                1_760_000_000_100L,
                true);
        String json = WatchAccountSyncCodec.encodeJson(snap);
        assertEquals(snap, WatchAccountSyncCodec.decodeJson(json));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAccountSyncCodec.decodeJson(json.replace("}", ",\"email\":\"leak@icloud.test\"}")));
    }

    @Test
    public void ipcCodecVaultFactoriesExcludeSessionSecretsAndRoundTrip() {
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x51);
        byte[] cookie = "SECRET-SESSION-COOKIE-C".getBytes(StandardCharsets.UTF_8);
        byte[] contKey = "SECRET-CONTINUATION-KEY".getBytes(StandardCharsets.UTF_8);
        byte[] resetKey = "SECRET-RESET-KEY".getBytes(StandardCharsets.UTF_8);
        byte[] pbToken = "SECRET-PASSBOOK-TOKEN".getBytes(StandardCharsets.UTF_8);

        Map<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
        tokens.put(AppleAccountVaultCodec.TOKEN_PLT, new AppleAccountVaultCodec.TokenEntry(
                "VAULT-PLT-1".getBytes(StandardCharsets.UTF_8), 86400L, null));
        tokens.put(AppleAccountVaultCodec.TOKEN_IDMSDATA, new AppleAccountVaultCodec.TokenEntry(
                "VAULT-IDMS-FALLBACK".getBytes(StandardCharsets.UTF_8), 86400L, null));
        tokens.put(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH, new AppleAccountVaultCodec.TokenEntry(
                pbToken, 3600L, null));
        tokens.put(AppleAccountVaultCodec.TOKEN_PET, new AppleAccountVaultCodec.TokenEntry(
                "VAULT-PET-SERVICE".getBytes(StandardCharsets.UTF_8), 3600L, null));

        // 1. Vault with idmsDataUtf8 null -> must fall back to TOKEN_IDMSDATA; petTokenUtf8 null -> TOKEN_PET
        try (AppleAccountVaultCodec.VaultRecord vault = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_PROXIED",
                "hsa2",
                true,
                "vault.user@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-VAULT-1".getBytes(StandardCharsets.UTF_8),
                "11223344".getBytes(StandardCharsets.UTF_8),
                "MASTER-GS-TOKEN".getBytes(StandardCharsets.UTF_8),
                sk,
                "ENC-SK".getBytes(StandardCharsets.UTF_8),
                cookie,
                null,
                "HB-TOKEN".getBytes(StandardCharsets.UTF_8),
                null,
                contKey,
                resetKey,
                null,
                "LOCAL-DEV-UUID".getBytes(StandardCharsets.UTF_8),
                null,
                tokens)) {
            UUID reqId = UUID.randomUUID();
            long deadline = 90_000L;

            try (WatchAccountSyncIpcCodec.Request itunesReq =
                         WatchAccountSyncIpcCodec.fromVaultForITunesStore(
                                 PAIR, EPOCH, reqId, deadline, vault, null,
                                 "143441".getBytes(StandardCharsets.UTF_8), false)) {
                assertEquals("WatchAccountSyncIpcRequest[values withheld]", itunesReq.toString());
                byte[] frame = itunesReq.encode();
                String rawFrameLatin1 = new String(frame, StandardCharsets.ISO_8859_1);
                assertFalse("Session key sk must never enter IPC frame",
                        rawFrameLatin1.contains(new String(sk, StandardCharsets.ISO_8859_1)));
                assertFalse("Encrypted session key must never enter IPC frame",
                        rawFrameLatin1.contains("ENC-SK"));
                assertFalse(rawFrameLatin1.contains("SECRET-SESSION-COOKIE-C"));
                assertFalse(rawFrameLatin1.contains("SECRET-CONTINUATION-KEY"));
                assertFalse(rawFrameLatin1.contains("SECRET-RESET-KEY"));
                assertFalse(rawFrameLatin1.contains("SECRET-PASSBOOK-TOKEN"));
                assertFalse(rawFrameLatin1.contains("MASTER-GS-TOKEN"));
                try (WatchAccountSyncIpcCodec.Request decoded = WatchAccountSyncIpcCodec.decode(frame)) {
                    assertEquals(WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE, decoded.operation());
                    assertArrayEquals("VAULT-PET-SERVICE".getBytes(StandardCharsets.UTF_8), decoded.petOrPasswordUtf8());
                    assertArrayEquals("VAULT-PLT-1".getBytes(StandardCharsets.UTF_8), decoded.pltUtf8());
                    assertArrayEquals("143441".getBytes(StandardCharsets.UTF_8), decoded.storefrontUtf8());
                }
            }

            try (WatchAccountSyncIpcCodec.Request appleReq =
                         WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                                 PAIR, EPOCH, reqId, deadline, vault, null, false)) {
                byte[] frame = appleReq.encode();
                try (WatchAccountSyncIpcCodec.Request decoded = WatchAccountSyncIpcCodec.decode(frame)) {
                    assertEquals(WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT, decoded.operation());
                    assertArrayEquals("VAULT-PLT-1".getBytes(StandardCharsets.UTF_8), decoded.pltUtf8());
                    assertArrayEquals("VAULT-IDMS-FALLBACK".getBytes(StandardCharsets.UTF_8), decoded.idmsDataUtf8());
                }
            }

            try (WatchAccountSyncIpcCodec.Request delReq =
                         WatchAccountSyncIpcCodec.fromVaultForDelete(
                                 PAIR, EPOCH, reqId, deadline, vault,
                                 WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT, null)) {
                byte[] frame = delReq.encode();
                try (WatchAccountSyncIpcCodec.Request decoded = WatchAccountSyncIpcCodec.decode(frame)) {
                    assertEquals(WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT, decoded.operation());
                    assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT, decoded.accountType());
                    assertArrayEquals("vault.user@icloud.test".getBytes(StandardCharsets.UTF_8), decoded.appleIdUtf8());
                }
            }
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                e.destroy();
            }
        }

        // 2. fromVaultForAppleAccount uses TOKEN_IDMSDATA ONLY (never vault.idmsDataUtf8() 2FA blob):
        //    (a) When ONLY vault.idmsDataUtf8() + TOKEN_PLT are present (no TOKEN_IDMSDATA), Yorktown pair is NOT sent.
        Map<String, AppleAccountVaultCodec.TokenEntry> pltOnly = Map.of(
                AppleAccountVaultCodec.TOKEN_PLT,
                new AppleAccountVaultCodec.TokenEntry("DIRECT-PLT".getBytes(StandardCharsets.UTF_8), 100L, null));
        try (AppleAccountVaultCodec.VaultRecord vault2 = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION, 1_760_000_000_000L, "LOCAL", "hsa2", false,
                "direct@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-2".getBytes(StandardCharsets.UTF_8),
                "999".getBytes(StandardCharsets.UTF_8),
                "MASTER".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null,
                "CONTINUATION-IDMS-BLOB".getBytes(StandardCharsets.UTF_8),
                null, null, pltOnly)) {
            assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    PAIR, EPOCH, UUID.randomUUID(), 50_000L, vault2, null, false));
            try (WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    PAIR, EPOCH, UUID.randomUUID(), 50_000L, vault2,
                    "FALLBACK-RAW-PWD-2".getBytes(StandardCharsets.UTF_8), false)) {
                assertNull("Continuation idmsDataUtf8 must NOT pair with PLT", req.pltUtf8());
                assertNull("Continuation idmsDataUtf8 must NOT be sent as idmsdata token", req.idmsDataUtf8());
                assertArrayEquals("FALLBACK-RAW-PWD-2".getBytes(StandardCharsets.UTF_8), req.rawPasswordUtf8());
            }
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : pltOnly.values()) {
                e.destroy();
            }
        }

        //    (b) When BOTH vault.idmsDataUtf8() and TOKEN_IDMSDATA are present, TOKEN_IDMSDATA is used.
        Map<String, AppleAccountVaultCodec.TokenEntry> yorktownPair = new LinkedHashMap<>();
        yorktownPair.put(AppleAccountVaultCodec.TOKEN_PLT,
                new AppleAccountVaultCodec.TokenEntry("YORKTOWN-PLT".getBytes(StandardCharsets.UTF_8), 100L, null));
        yorktownPair.put(AppleAccountVaultCodec.TOKEN_IDMSDATA,
                new AppleAccountVaultCodec.TokenEntry("YORKTOWN-IDMS-TOKEN".getBytes(StandardCharsets.UTF_8), 100L, null));
        try (AppleAccountVaultCodec.VaultRecord vault2b = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION, 1_760_000_000_000L, "LOCAL", "hsa2", false,
                "yorktown@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-2B".getBytes(StandardCharsets.UTF_8),
                "998".getBytes(StandardCharsets.UTF_8),
                "MASTER".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null,
                "STALE-2FA-CONTINUATION-BLOB".getBytes(StandardCharsets.UTF_8),
                null, null, yorktownPair)) {
            try (WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    PAIR, EPOCH, UUID.randomUUID(), 50_000L, vault2b, null, false)) {
                assertArrayEquals("YORKTOWN-PLT".getBytes(StandardCharsets.UTF_8), req.pltUtf8());
                assertArrayEquals("YORKTOWN-IDMS-TOKEN".getBytes(StandardCharsets.UTF_8), req.idmsDataUtf8());
            }
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : yorktownPair.values()) {
                e.destroy();
            }
        }

        UUID promptId = UUID.randomUUID();
        try (WatchAccountSyncIpcCodec.Request pr = WatchAccountSyncIpcCodec.forPromptResponse(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L, promptId,
                "PROMPT-SECRET".getBytes(StandardCharsets.UTF_8));
             WatchAccountSyncIpcCodec.Request pc = WatchAccountSyncIpcCodec.forPromptCancel(
                     PAIR, EPOCH, UUID.randomUUID(), 50_000L, promptId)) {
            byte[] prBytes = pr.encode();
            byte[] pcBytes = pc.encode();
            try (WatchAccountSyncIpcCodec.Request dPr = WatchAccountSyncIpcCodec.decode(prBytes);
                 WatchAccountSyncIpcCodec.Request dPc = WatchAccountSyncIpcCodec.decode(pcBytes)) {
                assertEquals(promptId, dPr.promptIdn());
                assertArrayEquals("PROMPT-SECRET".getBytes(StandardCharsets.UTF_8), dPr.promptCredentialUtf8());
                assertEquals(promptId, dPc.promptIdn());
                assertNull(dPc.promptCredentialUtf8());
            }
            pr.close();
            assertTrue(pr.isDestroyed());
            assertNull(pr.promptCredentialUtf8());
            assertThrows(IllegalStateException.class, pr::encode);
        }

        // 3. Unpaired PLT without idmsData in fromVaultForAppleAccount drops unpaired PLT and
        //    falls back to rawPassword (or fails closed without rawPassword), plus strict IPC validation
        Map<String, AppleAccountVaultCodec.TokenEntry> unpairedPlt = Map.of(
                AppleAccountVaultCodec.TOKEN_PLT,
                new AppleAccountVaultCodec.TokenEntry("UNPAIRED-PLT-VAL".getBytes(StandardCharsets.UTF_8), 100L, null));
        try (AppleAccountVaultCodec.VaultRecord vault3 = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION, 1_760_000_000_000L, "LOCAL", "hsa2", false,
                "fallback@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-3".getBytes(StandardCharsets.UTF_8),
                "333".getBytes(StandardCharsets.UTF_8),
                "MASTER".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null, null, null, null, unpairedPlt)) {
            assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    PAIR, EPOCH, UUID.randomUUID(), 50_000L, vault3, null, false));
            try (WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    PAIR, EPOCH, UUID.randomUUID(), 50_000L, vault3,
                    "FALLBACK-RAW-PWD".getBytes(StandardCharsets.UTF_8), false)) {
                assertNull("Unpaired PLT must not be carried without idmsData", req.pltUtf8());
                assertNull(req.idmsDataUtf8());
                assertArrayEquals("FALLBACK-RAW-PWD".getBytes(StandardCharsets.UTF_8), req.rawPasswordUtf8());
            }
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : unpairedPlt.values()) {
                e.destroy();
            }
        }

        // Operation-specific strict validation failures
        assertThrows(IllegalArgumentException.class, () -> new WatchAccountSyncIpcCodec.Request(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L,
                WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                false, null, "u@icloud.test".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new WatchAccountSyncIpcCodec.Request(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L,
                WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT,
                WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                true, null, null, null, null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncIpcCodec.forPromptResponse(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L, null, "CRED".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncIpcCodec.forPromptResponse(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L, promptId, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncIpcCodec.forPromptCancel(
                PAIR, EPOCH, UUID.randomUUID(), 50_000L, null));
    }

    @Test
    public void syncSessionCollisionMatrixRepliesPromptsAndTimeouts() {
        try (WatchAccountSession acct = new WatchAccountSession(PAIR, EPOCH);
             WatchAccountSyncSession sync = new WatchAccountSyncSession(PAIR, EPOCH)) {
            assertFalse(acct.hasObservedAccounts());

            // 1. Before inventory observed -> INVENTORY_REQUIRED (unless skipInventoryCheck=true)
            try (WatchAccountSyncIpcCodec.Request req = new WatchAccountSyncIpcCodec.Request(
                    PAIR, EPOCH, UUID.randomUUID(), 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    false, null,
                    "Owner@iCloud.Test".getBytes(StandardCharsets.UTF_8),
                    "alt-001".getBytes(StandardCharsets.UTF_8),
                    "12345".getBytes(StandardCharsets.UTF_8),
                    null,
                    "PLT".getBytes(StandardCharsets.UTF_8),
                    "IDMS".getBytes(StandardCharsets.UTF_8),
                    null, null, null)) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.INVENTORY_REQUIRED, res.action());
                }
            }

            // 2. Observe empty inventory -> NEW_ACCOUNT with fresh uppercase UUID
            recordAccounts(acct, "REQ-1", List.of());
            assertTrue(acct.hasObservedAccounts());
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("Owner@iCloud.Test", "alt-001", "12345")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.NEW_ACCOUNT, res.action());
                    String idStr = new String(res.identifierUtf8(), StandardCharsets.US_ASCII);
                    assertEquals(idStr.toUpperCase(Locale.ROOT), idStr);
                    assertNotNull(UUID.fromString(idStr));
                }
            }

            // 3. Matching altDsid (case-insensitive) -> AUTH_EXISTING reusing Watch UUID
            recordAccounts(acct, "REQ-2", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, true, false,
                            "WATCH-EXISTING-UUID".getBytes(StandardCharsets.UTF_8),
                            "other@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "99999".getBytes(StandardCharsets.UTF_8),
                            "ALT-001".getBytes(StandardCharsets.UTF_8))));
            assertTrue(acct.hasIdentifier("watch-existing-uuid".getBytes(StandardCharsets.UTF_8)));
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("Owner@iCloud.Test", "alt-001", "12345")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.AUTH_EXISTING, res.action());
                    assertArrayEquals("WATCH-EXISTING-UUID".getBytes(StandardCharsets.UTF_8), res.identifierUtf8());
                }
            }

            // 4. Different altDsid MUST fail with CONFLICT (no fallthrough to matching dsid/username!)
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("other@icloud.test", "ALT-DIFFERENT", "99999")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.CONFLICT, res.action());
                }
            }

            // 4b. Matching dsid (when altDsid absent) -> AUTH_EXISTING reusing Watch UUID;
            //     different dsid -> CONFLICT (no fallthrough to matching username!)
            recordAccounts(acct, "REQ-2B", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, true, false,
                            "WATCH-DSID-UUID".getBytes(StandardCharsets.UTF_8),
                            "other@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "555444".getBytes(StandardCharsets.UTF_8),
                            null)));
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("Owner@iCloud.Test", null, "555444")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.AUTH_EXISTING, res.action());
                    assertArrayEquals("WATCH-DSID-UUID".getBytes(StandardCharsets.UTF_8), res.identifierUtf8());
                }
            }
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("other@icloud.test", null, "999888")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.CONFLICT, res.action());
                }
            }

            // 4c. Matching case-insensitive username (when altDsid and dsid absent) -> AUTH_EXISTING reusing Watch UUID
            recordAccounts(acct, "REQ-2C", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, true, false,
                            "WATCH-USER-UUID".getBytes(StandardCharsets.UTF_8),
                            "Case.User@iCloud.Test".getBytes(StandardCharsets.UTF_8),
                            null,
                            null)));
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("case.user@icloud.test", null, null)) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.AUTH_EXISTING, res.action());
                    assertArrayEquals("WATCH-USER-UUID".getBytes(StandardCharsets.UTF_8), res.identifierUtf8());
                }
            }

            // 5. Matching record with empty/null identifier -> AUTH_EXISTING with fresh UUID (NEVER NEW_ACCOUNT!)
            recordAccounts(acct, "REQ-3", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, true, false,
                            null,
                            "owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "12345".getBytes(StandardCharsets.UTF_8),
                            null)));
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("OWNER@ICLOUD.TEST", null, "12345")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.AUTH_EXISTING, res.action());
                    assertNotNull(res.identifierUtf8());
                    assertTrue(res.identifierUtf8().length == 36);
                }
            }

            // 6. Mixed matching + non-matching records of same type -> CONFLICT
            recordAccounts(acct, "REQ-4", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, true, false,
                            "ID-MATCH".getBytes(StandardCharsets.UTF_8),
                            "owner@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "12345".getBytes(StandardCharsets.UTF_8),
                            "ALT-001".getBytes(StandardCharsets.UTF_8)),
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                            true, false, false,
                            "ID-OTHER".getBytes(StandardCharsets.UTF_8),
                            "stranger@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "77777".getBytes(StandardCharsets.UTF_8),
                            "ALT-STRANGER".getBytes(StandardCharsets.UTF_8))));
            try (WatchAccountSyncIpcCodec.Request req = pushAppleReq("owner@icloud.test", "ALT-001", "12345")) {
                try (WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                    assertEquals(WatchAccountSyncSession.PushResolution.Action.CONFLICT, res.action());
                }
            }

            // 7. Outbound + reply correlation + ACErrorDomain:5 mapping + verificationPending clearing
            UUID req1 = UUID.randomUUID();
            UUID idn1 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(req1, idn1,
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.CMD_NEW, 1_000L, 1_760_000_000_000L));
            assertFalse("Second concurrent outbound must be rejected",
                    sync.tryBeginOutbound(UUID.randomUUID(), UUID.randomUUID(),
                            WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                            WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                            WatchAccountSyncCodec.CMD_NEW, 1_500L, 1_760_000_000_500L));
            assertEquals(WatchAccountSyncCodec.SyncState.SYNCING, sync.snapshot().state());

            // Wrong sid ignored
            assertFalse(sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), UUID.randomUUID(), true, null, null, false),
                    1_760_000_001_000L).matched());

            // Matching failure with ACErrorDomain:5
            WatchAccountSyncSession.ReplyOutcome errOutcome = sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), idn1, false,
                            WatchAccountSyncCodec.AC_ERROR_DOMAIN,
                            WatchAccountSyncCodec.AC_ERROR_ACCOUNT_ALREADY_EXISTS, false),
                    1_760_000_002_000L);
            assertTrue(errOutcome.matched());
            assertEquals(req1, errOutcome.completedRequestId());
            assertFalse(errOutcome.success());
            assertEquals("ACCOUNT_ALREADY_EXISTS", sync.snapshot().lastErrorReason());
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, sync.snapshot().state());

            // Matching success sets verificationPending=true, cleared by onAccountsInventoryRefreshed
            UUID req2 = UUID.randomUUID();
            UUID idn2 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(req2, idn2,
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.CMD_AUTH, 5_000L, 1_760_000_005_000L));
            WatchAccountSyncSession.ReplyOutcome okOutcome = sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), idn2, true, null, null, false),
                    1_760_000_006_000L);
            assertTrue(okOutcome.matched() && okOutcome.success() && okOutcome.shouldRefreshAccounts());
            assertTrue(sync.snapshot().verificationPending());
            assertTrue(sync.onAccountsInventoryRefreshed(1_760_000_007_000L));
            assertFalse(sync.snapshot().verificationPending());
            assertFalse(sync.onAccountsInventoryRefreshed(1_760_000_008_000L));

            // 8. Prompt supersede, consume, and timeout
            UUID p1 = UUID.randomUUID();
            UUID p2 = UUID.randomUUID();
            assertNull(sync.recordIncomingPrompt(p1, WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    true, 10_000L, 1_760_000_010_000L).supersededPromptIdn());
            assertEquals(WatchAccountSyncCodec.SyncState.PROMPT_PENDING, sync.snapshot().state());
            assertEquals(p1, sync.recordIncomingPrompt(p2, WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    true, 12_000L, 1_760_000_012_000L).supersededPromptIdn());
            assertFalse(sync.consumePendingPrompt(p1, 1_760_000_013_000L));
            assertTrue(sync.consumePendingPrompt(p2, 1_760_000_013_000L));
            assertNull(sync.pendingPromptIdn());

            // Timeout both outbound and prompt via poll
            UUID req3 = UUID.randomUUID();
            UUID idn3 = UUID.randomUUID();
            UUID p3 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(req3, idn3,
                    WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_DELETED, 20_000L, 1_760_000_020_000L));
            sync.recordIncomingPrompt(p3, WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    true, 20_000L, 1_760_000_020_000L);
            WatchAccountSyncSession.PollOutcome poll =
                    sync.poll(20_000L + WatchAccountSyncSession.SYNC_TIMEOUT_MS, 1_760_000_080_000L);
            assertTrue(poll.snapshotChanged());
            assertEquals(req3, poll.timedOutRequestId());
            assertEquals(p3, poll.timedOutPromptIdn());
            assertEquals("SYNC_TIMEOUT", sync.snapshot().lastErrorReason());
        }
    }

    @Test
    public void syncSessionClamps64BitNsErrorCodesToSafeJsonIntRange() {
        try (WatchAccountSyncSession sync = new WatchAccountSyncSession(PAIR, EPOCH)) {
            // NSNotFound = Long.MAX_VALUE clamps to +MAX_SAFE_JSON_INT
            UUID reqMax = UUID.randomUUID();
            UUID idnMax = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(
                    reqMax, idnMax,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW,
                    1_000L, 1_760_000_000_000L));
            WatchAccountSyncSession.ReplyOutcome maxOutcome = sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), idnMax, false,
                            "NSCocoaErrorDomain", Long.valueOf(Long.MAX_VALUE), false),
                    1_760_000_001_000L);
            assertTrue(maxOutcome.matched());
            assertEquals(reqMax, maxOutcome.completedRequestId());
            assertFalse(maxOutcome.success());
            WatchAccountSyncCodec.SyncSnapshot maxSnap = sync.snapshot();
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, maxSnap.state());
            assertEquals("NSCocoaErrorDomain", maxSnap.lastErrorDomain());
            assertEquals(Long.valueOf(BridgeCodecSupport.MAX_SAFE_JSON_INT), maxSnap.lastErrorCode());
            assertEquals("WATCH_REJECTED", maxSnap.lastErrorReason());
            assertEquals(maxSnap, WatchAccountSyncCodec.decodeJson(WatchAccountSyncCodec.encodeJson(maxSnap)));

            // Long.MIN_VALUE clamps to -MAX_SAFE_JSON_INT
            UUID reqMin = UUID.randomUUID();
            UUID idnMin = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(
                    reqMin, idnMin,
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.CMD_AUTH,
                    2_000L, 1_760_000_002_000L));
            WatchAccountSyncSession.ReplyOutcome minOutcome = sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), idnMin, false,
                            WatchAccountSyncCodec.AC_ERROR_DOMAIN, Long.valueOf(Long.MIN_VALUE), false),
                    1_760_000_003_000L);
            assertTrue(minOutcome.matched());
            assertEquals(reqMin, minOutcome.completedRequestId());
            assertFalse(minOutcome.success());
            WatchAccountSyncCodec.SyncSnapshot minSnap = sync.snapshot();
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, minSnap.state());
            assertEquals(WatchAccountSyncCodec.AC_ERROR_DOMAIN, minSnap.lastErrorDomain());
            assertEquals(Long.valueOf(-BridgeCodecSupport.MAX_SAFE_JSON_INT), minSnap.lastErrorCode());
            assertEquals("WATCH_REJECTED", minSnap.lastErrorReason());
            assertEquals(minSnap, WatchAccountSyncCodec.decodeJson(WatchAccountSyncCodec.encodeJson(minSnap)));
        }
    }

    @Test
    public void syncSessionRestoresInFlightMetadataAfterConcurrentLocalFailure() {
        try (WatchAccountSyncSession sync = new WatchAccountSyncSession(PAIR, EPOCH)) {
            // Case 1: Sync A completes via recordReply after concurrent PUSH_APPLE_ACCOUNT fails locally
            UUID reqA1 = UUID.randomUUID();
            UUID idnA1 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(
                    reqA1, idnA1,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW,
                    1_000L, 1_760_000_000_000L));
            sync.recordLocalFailure(
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    "SYNC_IN_PROGRESS",
                    1_760_000_000_500L);
            assertEquals("In-flight sync must remain SYNCING on concurrent local rejection",
                    WatchAccountSyncCodec.SyncState.SYNCING, sync.snapshot().state());

            WatchAccountSyncSession.ReplyOutcome replyOutcome = sync.recordReply(
                    WatchAccountSyncCodec.DecodedMessage.reply(
                            UUID.randomUUID(), idnA1, true, null, null, false),
                    1_760_000_001_000L);
            assertTrue(replyOutcome.matched() && replyOutcome.success());
            WatchAccountSyncCodec.SyncSnapshot snap1 = sync.snapshot();
            assertEquals(WatchAccountSyncCodec.SyncState.SYNCED, snap1.state());
            assertEquals("PUSH_ITUNES_STORE", snap1.lastOperation());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, snap1.lastAccountType());
            assertEquals(WatchAccountSyncCodec.CMD_NEW, snap1.lastCommand());

            // Case 2: Sync A times out via poll after concurrent local failure
            UUID reqA2 = UUID.randomUUID();
            UUID idnA2 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(
                    reqA2, idnA2,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW,
                    10_000L, 1_760_000_010_000L));
            sync.recordLocalFailure(
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    "SYNC_IN_PROGRESS",
                    1_760_000_011_000L);
            assertEquals(WatchAccountSyncCodec.SyncState.SYNCING, sync.snapshot().state());

            WatchAccountSyncSession.PollOutcome timeoutOutcome = sync.poll(
                    10_000L + WatchAccountSyncSession.SYNC_TIMEOUT_MS,
                    1_760_000_070_000L);
            assertTrue(timeoutOutcome.snapshotChanged());
            assertEquals(reqA2, timeoutOutcome.timedOutRequestId());
            WatchAccountSyncCodec.SyncSnapshot snap2 = sync.snapshot();
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, snap2.state());
            assertEquals("SYNC_TIMEOUT", snap2.lastErrorReason());
            assertEquals("PUSH_ITUNES_STORE", snap2.lastOperation());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, snap2.lastAccountType());
            assertEquals(WatchAccountSyncCodec.CMD_NEW, snap2.lastCommand());

            // Case 3: Sync A fails via recordSendFailure after concurrent local failure
            UUID reqA3 = UUID.randomUUID();
            UUID idnA3 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(
                    reqA3, idnA3,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW,
                    80_000L, 1_760_000_080_000L));
            sync.recordLocalFailure(
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    "SYNC_IN_PROGRESS",
                    1_760_000_081_000L);
            assertEquals(WatchAccountSyncCodec.SyncState.SYNCING, sync.snapshot().state());

            sync.recordSendFailure(idnA3, "SEND_FAILED", 1_760_000_082_000L);
            WatchAccountSyncCodec.SyncSnapshot snap3 = sync.snapshot();
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, snap3.state());
            assertEquals("SEND_FAILED", snap3.lastErrorReason());
            assertEquals("PUSH_ITUNES_STORE", snap3.lastOperation());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, snap3.lastAccountType());
            assertEquals(WatchAccountSyncCodec.CMD_NEW, snap3.lastCommand());
        }
    }

    @Test
    public void operationalRequestTrackerAccountsSyncLifecycle() {
        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(2, statuses::add);
        UUID epoch = tracker.newEpoch();

        // Null guards return false without emitting
        assertFalse(tracker.acceptAccountsSync(null, epoch, 10_000L, 1_000L));
        assertFalse(tracker.acceptAccountsSync(UUID.randomUUID(), null, 10_000L, 1_000L));
        assertTrue(statuses.isEmpty());

        // Foreign epoch -> REJECTED; expired -> EXPIRED; >60s deadline -> REJECTED
        UUID foreignReq = UUID.randomUUID();
        assertFalse(tracker.acceptAccountsSync(foreignReq, UUID.randomUUID(), 10_000L, 1_000L));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, statuses.get(statuses.size() - 1).stage());

        UUID expiredReq = UUID.randomUUID();
        assertFalse(tracker.acceptAccountsSync(expiredReq, epoch, 1_000L, 1_000L));
        assertEquals(BridgeCommandCodec.Stage.EXPIRED, statuses.get(statuses.size() - 1).stage());

        UUID tooLongReq = UUID.randomUUID();
        assertFalse(tracker.acceptAccountsSync(tooLongReq, epoch, 70_000L, 1_000L));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, statuses.get(statuses.size() - 1).stage());

        // Accept + duplicate rejection + idsQueued + complete success
        UUID r1 = UUID.randomUUID();
        assertTrue(tracker.acceptAccountsSync(r1, epoch, 50_000L, 1_000L));
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, statuses.get(statuses.size() - 1).stage());
        assertFalse(tracker.acceptAccountsSync(r1, epoch, 50_000L, 1_000L));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, statuses.get(statuses.size() - 1).stage());

        tracker.idsQueuedAccountsSync(r1, epoch, "IDS-MSG-1");
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, statuses.get(statuses.size() - 1).stage());
        tracker.completeAccountsSyncRequest(r1, epoch, true, 2_000L);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(statuses.size() - 1).stage());

        // Empty messageUuid -> UNKNOWN; failAccountsSync transitions HAL_ACCEPTED -> FAILED
        UUID r2 = UUID.randomUUID();
        assertTrue(tracker.acceptAccountsSync(r2, epoch, 50_000L, 2_000L));
        tracker.idsQueuedAccountsSync(r2, epoch, "");
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, statuses.get(statuses.size() - 1).stage());

        // Capacity=2: both r1 & r2 are terminal, so r3 evicts terminal entry and succeeds!
        UUID r3 = UUID.randomUUID();
        assertTrue(tracker.acceptAccountsSync(r3, epoch, 50_000L, 3_000L));
        tracker.failAccountsSync(r3, epoch);
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(statuses.size() - 1).stage());

        // Complete with success=false transitions IDS_QUEUED -> FAILED, and capacity-full pending rejects
        UUID r4 = UUID.randomUUID();
        UUID r5 = UUID.randomUUID();
        UUID r6 = UUID.randomUUID();
        assertTrue(tracker.acceptAccountsSync(r4, epoch, 50_000L, 4_000L));
        tracker.idsQueuedAccountsSync(r4, epoch, "IDS-MSG-4");
        assertTrue(tracker.acceptAccountsSync(r5, epoch, 50_000L, 4_000L));
        assertFalse("All capacity=2 slots pending must reject 3rd concurrent request",
                tracker.acceptAccountsSync(r6, epoch, 50_000L, 4_000L));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, statuses.get(statuses.size() - 1).stage());

        tracker.completeAccountsSyncRequest(r4, epoch, false, 5_000L);
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(statuses.size() - 1).stage());
    }

    @Test
    public void keyedArchiverExtractsSanitizedUnderlyingErrorChainSafelyAndEnforcesBounds() {
        // 1. Nested NSUnderlyingError + NSUnderlyingErrors + subclass $classes + >64B ASCII clamp + PII skip
        byte[] archived;
        String longValidDomain = "com.apple.very.long.error.domain.identifier.exceeding.sixty.four.characters.total";
        assertTrue(longValidDomain.length() > KeyedArchiverCodec.MAX_UNDERLYING_ERROR_DOMAIN_LEN);
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            // Deep leaf error with >64 char valid ASCII domain
            AppleBinaryPropertyList.Uid leafUid = b.addError(longValidDomain, -7001L, null);
            // Mid error with NSUnderlyingError -> leaf and PII NSLocalizedDescription (must never be read)
            LinkedHashMap<String, Object> midInfo = new LinkedHashMap<>();
            midInfo.put("NSUnderlyingError", leafUid);
            midInfo.put("NSLocalizedDescription", "Secret user@icloud.com failed");
            AppleBinaryPropertyList.Uid midUid = b.addError("AKAuthenticationError", -7022L, midInfo);
            // Sibling error with custom NSError subclass hierarchy ($classes contains NSError & NSObject)
            AppleBinaryPropertyList.Uid subUid = b.reserve();
            LinkedHashMap<String, Object> subMap = new LinkedHashMap<>();
            subMap.put("$class", b.addClass("AKCustomError", List.of("AKCustomError", "NSError", "NSObject")));
            subMap.put("NSDomain", b.add("NSURLErrorDomain"));
            subMap.put("NSCode", Long.valueOf(-1009L));
            subMap.put("NSUserInfo", b.nullUid());
            b.set(subUid, subMap);
            // Sibling error with PII domain (must be skipped entirely, never substringed!)
            AppleBinaryPropertyList.Uid piiSibling = b.addError(
                    "com.apple.prefix user@icloud.com", 42L, null);
            AppleBinaryPropertyList.Uid arrUid = b.addArray(List.of(midUid, piiSibling, subUid), false);
            LinkedHashMap<String, Object> topInfo = new LinkedHashMap<>();
            topInfo.put("NSUnderlyingErrors", arrUid);
            topInfo.put("NSDebugDescription", "PII token=secret-do-not-read");
            AppleBinaryPropertyList.Uid topUid = b.addError("ACErrorDomain", 1L, topInfo);
            archived = b.finishBounded(topUid, 16384);
        }

        KeyedArchiverCodec.Archive decoded = KeyedArchiverCodec.decodeArchive(archived, 16384, 512, true);
        try {
            KeyedArchiverCodec.DecodeBudget tightOuter = new KeyedArchiverCodec.DecodeBudget(2, 4096);
            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    decoded.objects(), decoded.topReference(), tightOuter);
            assertNotNull(info);
            assertEquals("ACErrorDomain", info.domain());
            assertEquals(Long.valueOf(1L), info.code());
            String chain = info.formatUnderlyingChain();
            assertNotNull(chain);
            String expectedClamped = longValidDomain.substring(0, KeyedArchiverCodec.MAX_UNDERLYING_ERROR_DOMAIN_LEN);
            assertEquals(
                    "AKAuthenticationError:-7022 -> " + expectedClamped + ":-7001; NSURLErrorDomain:-1009",
                    chain);
            assertTrue(KeyedArchiverCodec.isValidErrorChain(chain));
            assertFalse("PII must never leak into error chain", chain.contains("icloud"));
            assertFalse("NSLocalizedDescription must never leak", chain.contains("Secret"));
        } finally {
            decoded.wipeByteArrays();
        }

        // 2. Self-loop & cycle in NSUserInfo must never fail outer decodeSanitizedError
        byte[] cyclicArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid topUid = b.reserve();
            LinkedHashMap<String, Object> ui = new LinkedHashMap<>();
            ui.put("NSUnderlyingError", topUid);
            AppleBinaryPropertyList.Uid uiUid = b.addObjectDictionary(ui, false);
            LinkedHashMap<String, Object> topMap = new LinkedHashMap<>();
            topMap.put("$class", b.addClass("NSError", List.of("NSError", "NSObject")));
            topMap.put("NSDomain", b.add("ACErrorDomain"));
            topMap.put("NSCode", Long.valueOf(7L));
            topMap.put("NSUserInfo", uiUid);
            b.set(topUid, topMap);
            cyclicArchive = b.finishBounded(topUid, 8192);
        }
        KeyedArchiverCodec.Archive cycDec = KeyedArchiverCodec.decodeArchive(cyclicArchive);
        try {
            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    cycDec.objects(), cycDec.topReference(), new KeyedArchiverCodec.DecodeBudget());
            assertNotNull(info);
            assertEquals("ACErrorDomain", info.domain());
            assertEquals(Long.valueOf(7L), info.code());
            assertNull("Self-loop must produce null underlying chain without failing outer decode",
                    info.formatUnderlyingChain());
        } finally {
            cycDec.wipeByteArrays();
        }

        // 3. formatUnderlyingChain length cap (<= 256, whole nodes only, no trailing spaces/separators)
        List<KeyedArchiverCodec.ErrorInfo> manyLong = new ArrayList<>();
        String sixty = "a".repeat(60);
        for (int i = 0; i < 6; i++) {
            manyLong.add(new KeyedArchiverCodec.ErrorInfo(sixty, Long.valueOf(i)));
        }
        KeyedArchiverCodec.ErrorInfo parent = new KeyedArchiverCodec.ErrorInfo("Top", 1L, manyLong);
        String boundedChain = parent.formatUnderlyingChain();
        assertNotNull(boundedChain);
        assertTrue(boundedChain.length() <= KeyedArchiverCodec.MAX_ERROR_CHAIN_LEN);
        assertTrue(KeyedArchiverCodec.isValidErrorChain(boundedChain));
        assertFalse(boundedChain.endsWith(" ") || boundedChain.endsWith(";"));
    }

    @Test
    public void decodeErrorAndReplyDetectProxiedDeviceDataWithoutLeakingPayloadBytes() {
        String secretPayloadMarker = "SECRET-AKDEVICE-PAYLOAD-DO-NOT-LOG";

        // 1. Standalone NSError(com.apple.appleaccount, -7, @{ AAErrorDetailsProxiedDeviceData: <data> })
        //    wrapped in ACRemoteDeviceMessage reply.
        UUID replyId = UUID.randomUUID();
        UUID sentId = UUID.randomUUID();
        byte[] replyArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> userInfo = new LinkedHashMap<>();
            userInfo.put("AAErrorDetailsProxiedDeviceData",
                    b.add(secretPayloadMarker.getBytes(StandardCharsets.UTF_8)));
            AppleBinaryPropertyList.Uid errUid = b.addError("com.apple.appleaccount", -7L, userInfo);

            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("sid", b.add(sentId.toString().toUpperCase(Locale.ROOT)));
            pld.put("suc", b.add(Boolean.FALSE));
            pld.put("err", errUid);
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(replyId.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.FALSE));
            root.put("irp", b.add(Boolean.TRUE));
            root.put("pld", b.addObjectDictionary(pld, true));
            replyArchive = b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }

        WatchAccountSyncCodec.DecodedMessage decodedReply = WatchAccountSyncCodec.decodeMessage(replyArchive);
        assertTrue(decodedReply.isReply());
        assertEquals(Boolean.FALSE, decodedReply.success());
        assertEquals("com.apple.appleaccount", decodedReply.errorDomain());
        assertEquals(Long.valueOf(-7L), decodedReply.errorCode());
        assertNull(decodedReply.underlyingErrorChain());
        assertTrue(decodedReply.proxiedAuthRequested());
        assertFalse("Proxied device data payload must never appear in DecodedMessage.toString()",
                decodedReply.toString().contains(secretPayloadMarker));

        // 2. AAErrorDetailsProxiedDeviceData placed AFTER 4 NSUnderlyingErrors is still detected,
        //    and all 4 underlying errors remain preserved.
        //    Build NSUserInfo NSDictionary explicitly with unsorted NS.keys so "NSUnderlyingErrors"
        //    genuinely precedes "AAErrorDetailsProxiedDeviceData" (Builder.addObjectDictionary sorts keys).
        byte[] fourUnderlyingPlusProxied;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            List<Object> errs = new ArrayList<>();
            for (int i = 0; i < KeyedArchiverCodec.MAX_UNDERLYING_ERRORS_PER_NODE; i++) {
                errs.add(b.addError("AKAuthenticationError", -7000L - i, null));
            }
            AppleBinaryPropertyList.Uid arrUid = b.addArray(errs, false);
            AppleBinaryPropertyList.Uid dataUid =
                    b.add(secretPayloadMarker.getBytes(StandardCharsets.UTF_8));

            AppleBinaryPropertyList.Uid uiUid = b.reserve();
            AppleBinaryPropertyList.Uid dictClassUid =
                    b.addClass("NSDictionary", List.of("NSDictionary", "NSObject"));
            LinkedHashMap<String, Object> uiDict = new LinkedHashMap<>();
            uiDict.put("NS.keys", List.of(
                    b.add("NSUnderlyingErrors"),
                    b.add("AAErrorDetailsProxiedDeviceData")));
            uiDict.put("NS.objects", List.of(arrUid, dataUid));
            uiDict.put("$class", dictClassUid);
            b.set(uiUid, uiDict);

            AppleBinaryPropertyList.Uid topErr = b.reserve();
            AppleBinaryPropertyList.Uid domainUid = b.add("com.apple.appleaccount");
            AppleBinaryPropertyList.Uid errClassUid =
                    b.addClass("NSError", List.of("NSError", "NSObject"));
            LinkedHashMap<String, Object> errMap = new LinkedHashMap<>();
            errMap.put("NSCode", Long.valueOf(-7L));
            errMap.put("NSDomain", domainUid);
            errMap.put("NSUserInfo", uiUid);
            errMap.put("$class", errClassUid);
            b.set(topErr, errMap);

            fourUnderlyingPlusProxied = b.finishBounded(topErr, 16384);
        }
        KeyedArchiverCodec.Archive dec4 = KeyedArchiverCodec.decodeArchive(fourUnderlyingPlusProxied);
        try {
            Map<String, Object> decodedRootErr = KeyedArchiverCodec.requireObjectDictionary(
                    dec4.objects(), dec4.topReference(), "top NSError");
            Map<String, Object> decodedUi = KeyedArchiverCodec.requireObjectDictionary(
                    dec4.objects(), decodedRootErr.get("NSUserInfo"), "NSUserInfo");
            List<Object> decodedUiKeys = KeyedArchiverCodec.requireList(
                    decodedUi.get("NS.keys"), "NSUserInfo NS.keys");
            assertEquals(2, decodedUiKeys.size());
            assertEquals("NSUnderlyingErrors",
                    KeyedArchiverCodec.resolveObject(dec4.objects(), decodedUiKeys.get(0), "NSUserInfo key[0]"));
            assertEquals("AAErrorDetailsProxiedDeviceData",
                    KeyedArchiverCodec.resolveObject(dec4.objects(), decodedUiKeys.get(1), "NSUserInfo key[1]"));

            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    dec4.objects(), dec4.topReference(), new KeyedArchiverCodec.DecodeBudget());
            assertNotNull(info);
            assertEquals("com.apple.appleaccount", info.domain());
            assertEquals(Long.valueOf(-7L), info.code());
            assertEquals(4, info.underlying().size());
            assertTrue("AAErrorDetailsProxiedDeviceData after 4 NSUnderlyingErrors must still be detected",
                    info.proxiedAuthRequested());
            assertFalse(info.toString().contains(secretPayloadMarker));
        } finally {
            dec4.wipeByteArrays();
        }

        // 3. $null and NSNull values for AAErrorDetailsProxiedDeviceData MUST NOT set proxiedAuthRequested.
        byte[] nullValArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> ui = new LinkedHashMap<>();
            ui.put("AAErrorDetailsProxiedDeviceData", b.nullUid());
            AppleBinaryPropertyList.Uid topErr = b.addError("com.apple.appleaccount", -7L, ui);
            nullValArchive = b.finishBounded(topErr, 8192);
        }
        KeyedArchiverCodec.Archive decNull = KeyedArchiverCodec.decodeArchive(nullValArchive);
        try {
            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    decNull.objects(), decNull.topReference(), new KeyedArchiverCodec.DecodeBudget());
            assertNotNull(info);
            assertFalse("$null value must not set proxiedAuthRequested", info.proxiedAuthRequested());
        } finally {
            decNull.wipeByteArrays();
        }

        byte[] nsNullValArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> ui = new LinkedHashMap<>();
            ui.put("AAErrorDetailsProxiedDeviceData", b.addNsNull());
            AppleBinaryPropertyList.Uid topErr = b.addError("com.apple.appleaccount", -7L, ui);
            nsNullValArchive = b.finishBounded(topErr, 8192);
        }
        KeyedArchiverCodec.Archive decNsNull = KeyedArchiverCodec.decodeArchive(nsNullValArchive);
        try {
            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    decNsNull.objects(), decNsNull.topReference(), new KeyedArchiverCodec.DecodeBudget());
            assertNotNull(info);
            assertFalse("NSNull value must not set proxiedAuthRequested", info.proxiedAuthRequested());
        } finally {
            decNsNull.wipeByteArrays();
        }

        // 4. AAErrorDetailsProxiedDeviceData inside a nested underlying error (depth == 2)
        //    must NOT set root proxiedAuthRequested.
        byte[] nestedOnlyArchive;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> childUi = new LinkedHashMap<>();
            childUi.put("AAErrorDetailsProxiedDeviceData", b.add(new byte[]{1, 2, 3}));
            AppleBinaryPropertyList.Uid childErr = b.addError("AKAuthenticationError", -7022L, childUi);
            LinkedHashMap<String, Object> rootUi = new LinkedHashMap<>();
            rootUi.put("NSUnderlyingError", childErr);
            AppleBinaryPropertyList.Uid topErr = b.addError("com.apple.appleaccount", -7L, rootUi);
            nestedOnlyArchive = b.finishBounded(topErr, 8192);
        }
        KeyedArchiverCodec.Archive decNested = KeyedArchiverCodec.decodeArchive(nestedOnlyArchive);
        try {
            KeyedArchiverCodec.ErrorInfo info = KeyedArchiverCodec.decodeSanitizedError(
                    decNested.objects(), decNested.topReference(), new KeyedArchiverCodec.DecodeBudget());
            assertNotNull(info);
            assertEquals("AKAuthenticationError:-7022", info.formatUnderlyingChain());
            assertFalse("Depth-2 AAErrorDetailsProxiedDeviceData must not set root proxiedAuthRequested",
                    info.proxiedAuthRequested());
        } finally {
            decNested.wipeByteArrays();
        }
    }

    @Test
    public void syncSnapshotAndSessionPropagateAndClearLastErrorChainAcrossAllResetSites() {
        String validChain = "AKAuthenticationError:-7022 -> NSURLErrorDomain:-1009";
        WatchAccountSyncCodec.SyncSnapshot withChain = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION, PAIR, EPOCH, 3L, 1_760_000_000_000L,
                WatchAccountSyncCodec.SyncState.FAILED, "PUSH_ITUNES_STORE",
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, WatchAccountSyncCodec.CMD_NEW,
                Boolean.FALSE, "ACErrorDomain", Long.valueOf(1L), "WATCH_REJECTED",
                null, null, 0L, false, validChain);
        String json = WatchAccountSyncCodec.encodeJson(withChain);
        assertTrue(json.contains("\"lastErrorChain\":\"" + validChain + "\""));
        assertEquals(withChain, WatchAccountSyncCodec.decodeJson(json));

        WatchAccountSyncCodec.SyncSnapshot withoutChain = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION, PAIR, EPOCH, 4L, 1_760_000_000_100L,
                WatchAccountSyncCodec.SyncState.SYNCED, null, null, null,
                Boolean.TRUE, null, null, null, null, null, 0L, false);
        assertFalse(WatchAccountSyncCodec.encodeJson(withoutChain).contains("lastErrorChain"));
        assertEquals(withoutChain, WatchAccountSyncCodec.decodeJson(WatchAccountSyncCodec.encodeJson(withoutChain)));

        // Reject invalid / PII / whitespace-padded / >256B chains in both constructor and decodeJson
        for (String bad : new String[]{"", " leading", "trailing ", "user@icloud.com", "a".repeat(257)}) {
            assertThrows(IllegalArgumentException.class, () -> new WatchAccountSyncCodec.SyncSnapshot(
                    WatchAccountSyncCodec.VERSION, PAIR, EPOCH, 1L, 1_760_000_000_000L,
                    WatchAccountSyncCodec.SyncState.FAILED, null, null, null,
                    Boolean.FALSE, "ACErrorDomain", 1L, "WATCH_REJECTED",
                    null, null, 0L, false, bad));
            String badJson = json.replace(validChain, bad);
            assertThrows(IllegalArgumentException.class, () -> WatchAccountSyncCodec.decodeJson(badJson));
        }

        // Verify all 6 clear sites in WatchAccountSyncSession
        try (WatchAccountSyncSession sync = new WatchAccountSyncSession(PAIR, EPOCH)) {
            UUID idn1 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn1,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 1_000L, 1_760_000_001_000L));
            sync.recordReply(WatchAccountSyncCodec.DecodedMessage.reply(
                    UUID.randomUUID(), idn1, false, "ACErrorDomain", 1L, false, validChain),
                    1_760_000_002_000L);
            assertEquals(validChain, sync.snapshot().lastErrorChain());

            // 1) tryBeginOutbound clears lastErrorChain
            UUID idn2 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn2,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 2_000L, 1_760_000_003_000L));
            assertNull(sync.snapshot().lastErrorChain());
            // Re-seed chain then verify 2) recordLocalFailure clears it
            sync.recordReply(WatchAccountSyncCodec.DecodedMessage.reply(
                    UUID.randomUUID(), idn2, false, "ACErrorDomain", 1L, false, validChain),
                    1_760_000_004_000L);
            assertEquals(validChain, sync.snapshot().lastErrorChain());
            sync.recordLocalFailure(WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, "INVENTORY_REQUIRED", 1_760_000_005_000L);
            assertNull(sync.snapshot().lastErrorChain());

            // 3) recordSendFailure clears lastErrorChain
            UUID idn3 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn3,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 3_000L, 1_760_000_006_000L));
            sync.recordSendFailure(idn3, "SEND_FAILED", 1_760_000_007_000L);
            assertNull(sync.snapshot().lastErrorChain());

            // 4) recordReply success clears lastErrorChain
            UUID idn4 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn4,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 4_000L, 1_760_000_008_000L));
            sync.recordReply(WatchAccountSyncCodec.DecodedMessage.reply(
                    UUID.randomUUID(), idn4, true, null, null, false),
                    1_760_000_009_000L);
            assertNull(sync.snapshot().lastErrorChain());

            // 5) poll timeout clears lastErrorChain
            UUID idn5 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn5,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 5_000L, 1_760_000_010_000L));
            sync.poll(5_000L + WatchAccountSyncSession.SYNC_TIMEOUT_MS, 1_760_000_070_000L);
            assertNull(sync.snapshot().lastErrorChain());

            // 6) destroy clears lastErrorChain
            UUID idn6 = UUID.randomUUID();
            assertTrue(sync.tryBeginOutbound(UUID.randomUUID(), idn6,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    WatchAccountSyncCodec.CMD_NEW, 70_000L, 1_760_000_071_000L));
            sync.recordReply(WatchAccountSyncCodec.DecodedMessage.reply(
                    UUID.randomUUID(), idn6, false, "ACErrorDomain", 1L, false, validChain),
                    1_760_000_072_000L);
            assertEquals(validChain, sync.snapshot().lastErrorChain());
            sync.destroy();
            assertNull(sync.snapshot().lastErrorChain());
        }
    }

    @Test
    public void fromVaultForITunesStoreFallsBackToVaultStorefrontWithoutWipingCallerBuffer() {
        byte[] vaultSf = "143441-1,29".getBytes(StandardCharsets.UTF_8);
        byte[] callerSf = "143444-2,32".getBytes(StandardCharsets.UTF_8);
        byte[] callerSfExpected = callerSf.clone();
        try (AppleAccountVaultCodec.VaultRecord vault = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                false,
                "buyer@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-SF-1".getBytes(StandardCharsets.UTF_8),
                "123456789".getBytes(StandardCharsets.UTF_8),
                "master-sf".getBytes(StandardCharsets.UTF_8),
                null, null, null,
                "pet-sf-secret".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null,
                Map.of(),
                vaultSf)) {
            try (WatchAccountSyncIpcCodec.Request fallbackReq = WatchAccountSyncIpcCodec.fromVaultForITunesStore(
                    PAIR, EPOCH, UUID.randomUUID(), 60_000L, vault, null, null, true)) {
                assertArrayEquals(vaultSf, fallbackReq.storefrontUtf8());
            }
            try (WatchAccountSyncIpcCodec.Request explicitReq = WatchAccountSyncIpcCodec.fromVaultForITunesStore(
                    PAIR, EPOCH, UUID.randomUUID(), 60_000L, vault, null, callerSf, true)) {
                assertArrayEquals(callerSfExpected, explicitReq.storefrontUtf8());
                assertArrayEquals("Caller-owned optionalStorefrontUtf8 must NEVER be wiped",
                        callerSfExpected, callerSf);
            }
        }
    }

    private static void recordAccounts(
            WatchAccountSession session,
            String msgUuid,
            List<WatchAccountsInfoCodec.AccountRecord> records) {
        UUID reqId = UUID.randomUUID();
        session.markAccountsRequestSent(reqId, msgUuid, 100L);
        try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse parsed =
                     new WatchAccountsInfoCodec.ParsedAccountsInfoResponse(records, null)) {
            assertTrue(session.recordAccountsInfoResponse(msgUuid, parsed, 1_760_000_000_000L).matched());
        }
    }

    private static WatchAccountSyncIpcCodec.Request pushAppleReq(
            String email, String altDsid, String dsid) {
        return new WatchAccountSyncIpcCodec.Request(
                PAIR, EPOCH, UUID.randomUUID(), 60_000L,
                WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                false, null,
                email.getBytes(StandardCharsets.UTF_8),
                altDsid == null ? null : altDsid.getBytes(StandardCharsets.UTF_8),
                dsid == null ? null : dsid.getBytes(StandardCharsets.UTF_8),
                null,
                "PLT".getBytes(StandardCharsets.UTF_8),
                "IDMS".getBytes(StandardCharsets.UTF_8),
                null, null, null);
    }
}
