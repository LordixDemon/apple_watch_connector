package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

public final class HealthObservationAndCipherTest {

    // --- HealthObservationCipherTest ---

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static HealthObservationCipher cipher(int salt) {
        byte[] enc = BridgeTestBytes.repeated(salt, 32);
        byte[] index = BridgeTestBytes.repeated(salt + 1, 32);
        return new HealthObservationCipher(new SecretKeySpec(enc, "AES"), new SecretKeySpec(index, "HmacSHA256"));
    }

    private static byte[] aad() {
        return HealthObservationCipher.aad("1".repeat(64), "QUANTITY", "2".repeat(64), "3".repeat(64));
    }

    @Test
    public void encryptedRowRoundTripsWithoutPlaintextAndRandomizesNonce() throws Exception {
        var cipher = cipher(1);
        byte[] body = utf8("original sample UUID/value/source/metadata");
        byte[] first = cipher.seal(body, aad());
        byte[] second = cipher.seal(body, aad());
        assertFalse(Arrays.equals(first, second));
        assertArrayEquals(body, cipher.open(first, aad()));
        assertArrayEquals(body, cipher.open(second, aad()));
        assertFalse(new String(first, StandardCharsets.ISO_8859_1).contains("original sample"));
        assertEquals(body.length + 29, first.length);
        assertEquals(1, first[0]);
    }

    @Test
    public void everyAuthenticatedIndexComponentRejectsRowRelocation() throws Exception {
        var cipher = cipher(1);
        byte[] sealed = cipher.seal(utf8("record"), aad());
        for (byte[] target : new byte[][]{
                HealthObservationCipher.aad("0".repeat(64), "QUANTITY", "2".repeat(64), "3".repeat(64)),
                HealthObservationCipher.aad("1".repeat(64), "CATEGORY", "2".repeat(64), "3".repeat(64)),
                HealthObservationCipher.aad("1".repeat(64), "QUANTITY", "0".repeat(64), "3".repeat(64)),
                HealthObservationCipher.aad("1".repeat(64), "QUANTITY", "2".repeat(64), "0".repeat(64))}) {
            assertThrows(GeneralSecurityException.class, () -> cipher.open(sealed, target));
        }
    }

    @Test
    public void everyCiphertextByteIsAuthenticatedIncludingNonce() throws Exception {
        var cipher = cipher(1);
        byte[] sealed = cipher.seal(utf8("record"), aad());
        for (int i = 0; i < sealed.length; i++) {
            byte[] changed = sealed.clone();
            changed[i] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> cipher.open(changed, aad()));
        }
    }

    private static HealthObservationCipher envelope(int salt, int dataSalt) {
        return cipher(salt).withDataKey(new SecretKeySpec(BridgeTestBytes.repeated(dataSalt, 32), "AES"));
    }

    @Test
    public void envelopeRowsUseDataKeyAndStillReadLegacyRows() throws Exception {
        var legacy = cipher(1);
        var current = envelope(1, 9);
        byte[] body = utf8("record");
        byte[] old = null;
        byte[] sealed = null;
        try {
            old = legacy.seal(body, aad());
            sealed = current.seal(body, aad());
            assertEquals(2, sealed[0]);
            assertEquals(body.length + 29, sealed.length);
            assertArrayEquals(body, current.open(sealed, aad()));
            assertArrayEquals(body, current.open(old, aad()));
            assertTrue(current.needsReseal(old));
            assertFalse(current.needsReseal(sealed));
            assertFalse(legacy.needsReseal(old));
            final byte[] sealedFinal = sealed;
            final byte[] oldFinal = old;
            assertThrows(GeneralSecurityException.class, () -> legacy.open(sealedFinal, aad()));
            assertThrows(GeneralSecurityException.class, () -> envelope(1, 10).open(sealedFinal, aad()));
            byte[] moved = sealed.clone();
            moved[0] = 1;
            assertThrows(GeneralSecurityException.class, () -> current.open(moved, aad()));
            byte[] oldAsEnvelope = old.clone();
            oldAsEnvelope[0] = 2;
            assertThrows(GeneralSecurityException.class, () -> current.open(oldAsEnvelope, aad()));
            assertThrows(IllegalArgumentException.class, () -> current.seal(body, null));
            assertThrows(IllegalArgumentException.class, () -> current.open(sealedFinal, null));
            assertThrows(GeneralSecurityException.class, () -> current.open(null, aad()));
            assertFalse(current.needsReseal(null));
            assertFalse(current.needsReseal(new byte[0]));
            assertArrayEquals(body, current.open(oldFinal, aad()));
            for (int i = 1; i < sealed.length; i++) {
                byte[] changed = sealed.clone();
                changed[i] ^= 1;
                assertThrows(GeneralSecurityException.class, () -> current.open(changed, aad()));
            }
        } finally {
            Arrays.fill(body, (byte) 0);
            if (old != null) Arrays.fill(old, (byte) 0);
            if (sealed != null) Arrays.fill(sealed, (byte) 0);
        }
    }

    @Test
    public void dataKeyWrapsOnlyUnderItsStorageKey() throws Exception {
        byte[] raw = null;
        byte[] wrapped = null;
        byte[] rowBlob = null;
        byte[] unwrapped = null;
        try {
            raw = HealthObservationCipher.newDataKey();
            wrapped = cipher(1).wrapDataKey(raw);
            assertEquals(HealthObservationCipher.WRAPPED_DATA_KEY_LENGTH, wrapped.length);
            assertEquals(61, wrapped.length);
            assertFalse(Arrays.equals(raw, Arrays.copyOfRange(wrapped, 13, 45)));
            unwrapped = cipher(1).unwrapDataKey(wrapped);
            assertArrayEquals(raw, unwrapped);
            final byte[] wrappedFinal = wrapped;
            assertThrows(GeneralSecurityException.class, () -> cipher(2).unwrapDataKey(wrappedFinal));
            byte[] changed = wrapped.clone();
            changed[20] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> cipher(1).unwrapDataKey(changed));
            byte[] wrongVersion = wrapped.clone();
            wrongVersion[0] = HealthObservationCipher.ENVELOPE;
            assertThrows(GeneralSecurityException.class, () -> cipher(1).unwrapDataKey(wrongVersion));
            assertThrows(GeneralSecurityException.class, () -> cipher(1).unwrapDataKey(null));
            assertThrows(GeneralSecurityException.class, () -> cipher(1).unwrapDataKey(Arrays.copyOf(wrappedFinal, 60)));
            // A wrapped key is not a valid observation row, and a row is not a valid wrapped key.
            assertThrows(GeneralSecurityException.class, () -> cipher(1).open(wrappedFinal, aad()));
            rowBlob = cipher(1).seal(new byte[32], aad());
            final byte[] rowFinal = rowBlob;
            assertThrows(GeneralSecurityException.class, () -> cipher(1).unwrapDataKey(rowFinal));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).wrapDataKey(null));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).wrapDataKey(new byte[16]));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).wrapDataKey(new byte[33]));
        } finally {
            if (raw != null) Arrays.fill(raw, (byte) 0);
            if (wrapped != null) Arrays.fill(wrapped, (byte) 0);
            if (rowBlob != null) Arrays.fill(rowBlob, (byte) 0);
            if (unwrapped != null) Arrays.fill(unwrapped, (byte) 0);
        }
    }

    @Test
    public void dataKeyValidationAndDestroyBehavior() throws Exception {
        byte[] raw = null;
        byte[] body = utf8("destroyable");
        byte[] oldRow = null;
        byte[] envRow = null;
        try {
            assertThrows(IllegalArgumentException.class, () -> cipher(1).withDataKey(null));
            assertThrows(IllegalArgumentException.class,
                    () -> cipher(1).withDataKey(new SecretKeySpec(new byte[32], "HmacSHA256")));
            assertThrows(IllegalArgumentException.class,
                    () -> cipher(1).withDataKey(new SecretKeySpec(new byte[16], "AES")));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).withRawDataKey(null));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).withRawDataKey(new byte[16]));
            assertThrows(IllegalArgumentException.class, () -> cipher(1).withRawDataKey(new byte[33]));

            SecretKey alreadyDestroyed = new SecretKey() {
                @Override public String getAlgorithm() { return "AES"; }
                @Override public String getFormat() { return "RAW"; }
                @Override public byte[] getEncoded() { return null; }
                @Override public boolean isDestroyed() { return true; }
            };
            assertThrows(IllegalStateException.class, () -> cipher(1).withDataKey(alreadyDestroyed));

            raw = HealthObservationCipher.newDataKey();
            HealthObservationCipher current = cipher(1).withRawDataKey(raw);
            Arrays.fill(raw, (byte) 0);
            oldRow = cipher(1).seal(body, aad());
            envRow = current.seal(body, aad());
            assertArrayEquals(body, current.open(envRow, aad()));
            assertTrue(current.needsReseal(oldRow));

            String tokenBefore = current.token(utf8("domain"), utf8("content"));
            current.destroyDataKey();
            assertFalse(current.needsReseal(oldRow));
            final byte[] oldFinal = oldRow;
            final byte[] envFinal = envRow;
            assertThrows(GeneralSecurityException.class, () -> current.seal(body, aad()));
            assertThrows(GeneralSecurityException.class, () -> current.open(envFinal, aad()));
            assertArrayEquals(body, current.open(oldFinal, aad()));
            assertEquals(tokenBefore, current.token(utf8("domain"), utf8("content")));
        } finally {
            if (raw != null) Arrays.fill(raw, (byte) 0);
            Arrays.fill(body, (byte) 0);
            if (oldRow != null) Arrays.fill(oldRow, (byte) 0);
            if (envRow != null) Arrays.fill(envRow, (byte) 0);
        }
    }

    @Test
    public void wrongStorageKeyCannotReadExistingRows() throws Exception {
        byte[] sealed = cipher(1).seal(utf8("record"), aad());
        assertThrows(GeneralSecurityException.class, () -> cipher(2).open(sealed, aad()));
    }

    @Test
    public void stableSecretTokensSeparateScopeAndObjectWithoutRawUuid() throws Exception {
        var cipher = cipher(1);
        String token = cipher.token(utf8("scope/QUANTITY"), utf8("00010203-0405-0607-0809-0a0b0c0d0e0f"));
        assertTrue(token.matches("[0-9a-f]{64}"));
        assertEquals(token, cipher.token(utf8("scope/QUANTITY"), utf8("00010203-0405-0607-0809-0a0b0c0d0e0f")));
        assertNotEquals(token, cipher.token(utf8("other/QUANTITY"), utf8("00010203-0405-0607-0809-0a0b0c0d0e0f")));
        assertNotEquals(token, cipher.token(utf8("scope/CATEGORY"), utf8("00010203-0405-0607-0809-0a0b0c0d0e0f")));
        assertNotEquals(token, cipher(2).token(utf8("scope/QUANTITY"), utf8("00010203-0405-0607-0809-0a0b0c0d0e0f")));
    }

    @Test
    public void lengthPrefixPreventsDomainContentConcatenationCollision() throws Exception {
        var cipher = cipher(1);
        assertNotEquals(cipher.token(utf8("a"), utf8("bc")), cipher.token(utf8("ab"), utf8("c")));
    }

    @Test
    public void protectedDefaultsHaveDifferentAuthenticatedNamespace() {
        assertFalse(Arrays.equals(HealthObservationCipher.aad("1".repeat(64), "DEFAULTS", "2".repeat(64), "3".repeat(64)),
                HealthObservationCipher.aad("1".repeat(64), "PROTECTED_DEFAULTS", "2".repeat(64), "3".repeat(64))));
    }

    @Test
    public void truncationExtensionVersionAndOversizeAreRefused() throws Exception {
        var cipher = cipher(1);
        byte[] sealed = cipher.seal(utf8("record"), aad());
        for (int length : new int[]{0, 1, 12, 28, sealed.length - 1, sealed.length + 1}) {
            byte[] wrong = Arrays.copyOf(sealed, length);
            assertThrows(GeneralSecurityException.class, () -> cipher.open(wrong, aad()));
        }
        assertThrows(IllegalArgumentException.class, () -> cipher.seal(new byte[NativeHealthSyncCodec.MAX_BYTES + 9], aad()));
        assertThrows(GeneralSecurityException.class, () -> cipher.open(new byte[NativeHealthSyncCodec.MAX_BYTES + 38], aad()));
    }

    @Test
    public void invalidIndexOrKindCannotBecomeAuthenticatedAssociatedData() {
        for (String scope : new String[]{"", "1".repeat(63), "A".repeat(64), "1\n".repeat(32)}) {
            assertThrows(IllegalArgumentException.class, () -> HealthObservationCipher.aad(scope, "QUANTITY", "2".repeat(64), "3".repeat(64)));
        }
        assertThrows(IllegalArgumentException.class, () -> HealthObservationCipher.aad("1".repeat(64), "QUANTITY\n", "2".repeat(64), "3".repeat(64)));
    }

    @Test
    public void indexTokenCheckMatchesTheOriginalRegexWithoutCompilingOne() {
        var random = new Random(7);
        String alphabet = "0123456789abcdefABCDEFgz\n -";
        var samples = new ArrayList<String>(List.of("", "0".repeat(64), "f".repeat(64), "a".repeat(65),
                "1".repeat(63) + "\n", "1".repeat(63) + "G", "\u0660".repeat(64), "\uff10".repeat(64)));
        for (int i = 0; i < 20_000; i++) {
            var token = new StringBuilder();
            int length = random.nextInt(4) == 0 ? random.nextInt(70) : 64;
            for (int c = 0; c < length; c++) {
                token.append(random.nextInt(8) == 0 ? alphabet.charAt(random.nextInt(alphabet.length())) : "0123456789abcdef".charAt(random.nextInt(16)));
            }
            samples.add(token.toString());
        }
        for (String token : samples) {
            boolean legacy = token.matches("[0-9a-f]{64}");
            assertEquals(token, legacy, HealthObservationCipher.isIndexToken(token));
            boolean accepted;
            try {
                HealthObservationCipher.aad(token, "QUANTITY", "2".repeat(64), "3".repeat(64));
                accepted = true;
            } catch (IllegalArgumentException refused) {
                accepted = false;
            }
            assertEquals(token, legacy, accepted);
            try {
                HealthDefaultsRecord.aad("1".repeat(64), "DEFAULTS", token, "3".repeat(64));
                accepted = true;
            } catch (IllegalArgumentException refused) {
                accepted = false;
            }
            assertEquals(token, legacy, accepted);
        }
        assertFalse(HealthObservationCipher.isIndexToken(null));
    }

    @Test
    public void kindCheckMatchesTheOriginalRegex() {
        String legacy = "SOURCE|DEVICE|DEFAULTS|PROTECTED_DEFAULTS|CATEGORY|QUANTITY|WORKOUT|ACTIVITY_CACHE|ROUTE|ECG|DELETED";
        var kinds = new ArrayList<String>(List.of(legacy.split("\\|")));
        kinds.addAll(List.of("", "quantity", "QUANTITY ", "SOURCE|DEVICE", "PROTECTED_", "DEFAULTSX", "ECG\n", "ROUTES", legacy));
        for (String kind : kinds) {
            boolean accepted;
            try {
                HealthObservationCipher.aad("1".repeat(64), kind, "2".repeat(64), "3".repeat(64));
                accepted = true;
            } catch (IllegalArgumentException refused) {
                accepted = false;
            }
            assertEquals(kind, kind.matches(legacy), accepted);
            if (accepted) {
                assertTrue(new String(HealthObservationCipher.aad("1".repeat(64), kind, "2".repeat(64), "3".repeat(64)),
                        StandardCharsets.US_ASCII).contains("\n" + kind + "\n"));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> HealthObservationCipher.aad("1".repeat(64), null, "2".repeat(64), "3".repeat(64)));
    }

    @Test
    public void maximalNativePayloadIsSupportedAndOwnedByCaller() throws Exception {
        var cipher = cipher(1);
        byte[] body = BridgeTestBytes.repeated(0x92, NativeHealthSyncCodec.MAX_BYTES + 8);
        byte[] sealed = cipher.seal(body, aad());
        assertArrayEquals(body, cipher.open(sealed, aad()));
        body[0] = 0;
        assertEquals((byte) 0x92, cipher.open(sealed, aad())[0]);
    }

    // --- HealthObservationRecordTest ---

    private static final String UUID_HEX = "000102030405060708090a0b0c0d0e0f";
    private static final String SAMPLE = "0a120a10" + UUID_HEX + "100719000000000000000021000000000000f03f";
    // Independent PB literal: two quantity samples sharing their header, values 0 and 2.
    private static final String COLLECTION = "22330a28" + SAMPLE + "110000000000000000"
            + "22330a28" + SAMPLE + "110000000000000040";

    private static byte[] cell(int field, int item, String wire) {
        byte[] pb = BridgeTestBytes.hex(wire);
        return ByteBuffer.allocate(8 + pb.length).putInt(field).putInt(item).put(pb).array();
    }

    @Test
    public void selectsExactOriginalItemAndPreservesZeroInsteadOfMissing() {
        byte[] input = cell(4, 1, COLLECTION);
        try (var record = HealthObservationRecord.decode("QUANTITY", input)) {
            BridgeTestBytes.wipe(input);
            assertEquals(Double.valueOf(2), record.canonicalValue());
            assertNull(record.originalValue());
            assertNull(record.originalUnit());
            assertNull(record.categoryValue());
            assertArrayEquals(BridgeTestBytes.hex(UUID_HEX), record.objectKey());
            assertEquals("HKQuantityTypeIdentifierStepCount", record.definition("23S303").identifier());
            assertEquals("count", record.definition("23S303").canonicalUnit());
            assertEquals(2, record.collection().children(4).size());
            assertEquals(Long.valueOf(7), record.header().dataType());
        }
        try (var zero = HealthObservationRecord.decode("QUANTITY", cell(4, 0, COLLECTION))) {
            assertEquals(Double.valueOf(0), zero.canonicalValue());
        }
    }

    @Test
    public void kindFieldIndexAndPayloadBudgetsCannotSelectDifferentRecords() {
        for (byte[] bytes : new byte[][]{cell(3, 0, COLLECTION), cell(4, -1, COLLECTION), cell(4, 2, COLLECTION), new byte[7],
                new byte[NativeHealthSyncCodec.MAX_BYTES + 9]}) {
            assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode("QUANTITY", bytes));
        }
        assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode("UNKNOWN", cell(4, 0, COLLECTION)));
        assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode(null, cell(4, 0, COLLECTION)));
        assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode("SOURCE", cell(0, 1, "2a10" + UUID_HEX)));
    }

    @Test
    public void sourceDeviceAndDefaultsKeysUseExactStoredPresenceAndWidth() {
        try (var source = HealthObservationRecord.decode("SOURCE", cell(0, 0, "2a10" + UUID_HEX));
             var device = HealthObservationRecord.decode("DEVICE", cell(0, 0, "4a10" + UUID_HEX));
             var nil = HealthObservationRecord.decode("DEFAULTS", cell(0, 0, ""));
             var zero = HealthObservationRecord.decode("PROTECTED_DEFAULTS", cell(0, 0, "08001200"))) {
            assertArrayEquals(BridgeTestBytes.hex(UUID_HEX), source.objectKey());
            assertArrayEquals(source.objectKey(), device.objectKey());
            assertArrayEquals(new byte[]{0, 0}, nil.objectKey());
            assertFalse(Arrays.equals(nil.objectKey(), zero.objectKey()));
            assertNull(source.header());
            assertNull(device.definition("23S303"));
            assertNull(nil.canonicalValue());
        }
        for (String kind : new String[]{"SOURCE", "DEVICE"}) {
            assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode(kind, cell(0, 0, "")));
        }
    }

    @Test
    public void wrongBuildClassFullWidthCodeAndReservedTypesStayUnknown() {
        try (var record = HealthObservationRecord.decode("QUANTITY", cell(4, 0, COLLECTION));
             var mismatch = HealthObservationRecord.decode("CATEGORY", cell(3, 0, "1a2c0a28" + SAMPLE + "1000"));
             var wide = HealthObservationRecord.decode("QUANTITY", cell(4, 0, "222e0a2c" + SAMPLE.replace("1007", "108780808010")))) {
            assertNull(record.definition("24R365"));
            assertNull(record.definition(null));
            assertNull(mismatch.definition("23S303"));
            assertEquals(Long.valueOf(0), mismatch.categoryValue());
            assertEquals(Long.valueOf(4294967303L), wide.header().dataType());
            assertNull(wide.definition("23S303"));
        }
    }

    @Test
    public void missingValuesAndNonfiniteNumbersArePreservedWithoutFabrication() {
        try (var absent = HealthObservationRecord.decode("QUANTITY", cell(4, 0, "222a0a28" + SAMPLE));
             var nan = HealthObservationRecord.decode("QUANTITY", cell(4, 0, "22330a28" + SAMPLE + "11000000000000f87f"))) {
            assertNull(absent.canonicalValue());
            assertNull(absent.originalValue());
            assertTrue(Double.isNaN(nan.canonicalValue()));
        }
    }

    @Test
    public void malformedHeaderAndUnknownSchemaNeverBecomeTypedRecords() {
        String noDates = "0a120a10" + UUID_HEX + "1007";
        for (String wire : new String[]{"22180a16" + noDates, "222c0a28" + SAMPLE + "7800"}) {
            assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode("QUANTITY", cell(4, 0, wire)));
        }
        assertThrows(IllegalArgumentException.class, () -> HealthObservationRecord.decode("SOURCE", cell(0, 0, "2a01ff")));
    }

    @Test
    public void closeInvalidatesParentChildAndTypedAccessButNeverLogsValues() {
        var record = HealthObservationRecord.decode("QUANTITY", cell(4, 0, COLLECTION));
        var selected = record.selected();
        var root = record.collection();
        assertEquals("Original Health observation (values withheld)", record.toString());
        record.close();
        record.close();
        assertThrows(IllegalStateException.class, record::canonicalValue);
        assertThrows(IllegalStateException.class, record::objectKey);
        assertThrows(IllegalStateException.class, () -> record.definition("23S303"));
        assertThrows(IllegalStateException.class, () -> selected.doubleValue(2));
        assertThrows(IllegalStateException.class, () -> root.children(4));
    }
}
