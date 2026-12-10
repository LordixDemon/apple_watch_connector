package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeAutoUnlockEnvelopeTest {
    private static final UUID SESSION = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff");
    // 21S71 SDAutoUnlockPairingSession.wrapPayload:withType: + SDAutoUnlockSessionWrapper.writeTo:.
    private static final byte[] VECTOR = HexFormat.of().parseHex("0801121000112233445546778899aabbccddeeff1a0208012065");

    @Test public void nativeDirectIdsFieldLayoutAndUuidByteOrder() {
        assertEquals(2001, NativeAutoUnlockEnvelope.PROTOBUF_TYPE);
        assertArrayEquals(VECTOR, NativeAutoUnlockEnvelope.encode(SESSION, 101, new byte[]{8, 1}));
        try (var message = NativeAutoUnlockEnvelope.decode(VECTOR, SESSION)) {
            assertEquals(101, message.type());
            assertArrayEquals(new byte[]{8, 1}, message.payload());
            assertFalse(message.toString().contains(SESSION.toString()));
        }
    }

    @Test public void reorderedFieldsStillRequireTheExactOutstandingSession() {
        byte[] reordered = HexFormat.of().parseHex("20651a020801121000112233445546778899aabbccddeeff0801");
        try (var message = NativeAutoUnlockEnvelope.decode(reordered, SESSION)) { assertEquals(101, message.type()); }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(reordered, UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(reordered, null));
    }

    @Test public void missingDuplicateWrongVersionAndTruncatedFieldsAreRejected() {
        for (byte[] bytes : new byte[][]{null, {}, Arrays.copyOf(VECTOR, VECTOR.length - 1),
                Arrays.copyOfRange(VECTOR, 2, VECTOR.length),
                append(VECTOR, new byte[]{8, 1}), append(VECTOR, new byte[]{18, 0}),
                append(VECTOR, new byte[]{26, 0}), append(VECTOR, new byte[]{32, 101})}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(bytes, SESSION));
        }
        byte[] wrongVersion = VECTOR.clone(); wrongVersion[1] = 2;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(wrongVersion, SESSION));
        byte[] shortUuid = VECTOR.clone(); shortUuid[3] = 15;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(shortUuid, SESSION));
    }

    @Test public void proxyAndBleCryptoVariantsCannotMasqueradeAsDirectIds() {
        for (byte[] extension : new byte[][]{{42, 16, 0}, {48, 0}, {48, 1}, {56, 1}, {64, 1},
                {74, 0}, {82, 0}, {90, 0}, {96, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(append(VECTOR, extension), SESSION));
        }
    }

    @Test public void nonCanonicalOverflowAndOversizedInputsAreRejected() {
        for (byte[] bytes : new byte[][]{
                append(new byte[]{8, (byte) 129, 0}, Arrays.copyOfRange(VECTOR, 2, VECTOR.length)),
                append(VECTOR, new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128, 16}),
                append(Arrays.copyOf(VECTOR, 21), new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255, 15}),
                new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 65]}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(bytes, SESSION));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(new UUID(0, 0), 101, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(SESSION, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(SESSION, 101, new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 1]));
    }

    @Test public void boundedPayloadIsIsolatedAndDestroyed() {
        byte[] payload = new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD]; Arrays.fill(payload, (byte) 7);
        byte[] encoded = NativeAutoUnlockEnvelope.encode(SESSION, 105, payload);
        var message = NativeAutoUnlockEnvelope.decode(encoded, SESSION);
        Arrays.fill(encoded, (byte) 0);
        byte[] copy = message.payload(); copy[0] = 0;
        assertEquals(7, message.payload()[0]);
        message.close(); message.close();
        assertThrows(IllegalStateException.class, message::payload);
    }

    private static byte[] append(byte[] first, byte[] second) {
        byte[] joined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, joined, first.length, second.length); return joined;
    }
}
