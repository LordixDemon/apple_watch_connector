package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class NativeMapsCompanionCodecTest {
    @Test public void readsNativeServiceRequestWithOpaqueCompressedArguments() {
        // NMMessage.type=502, compressedArguments contains opaque bytes.
        assertEquals(502, NativeMapsCompanionCodec.requestType(
                new byte[]{8, (byte) 0xf6, 3, 26, 3, 0, 1, 2}));
        assertEquals(52, NativeMapsCompanionCodec.requestType(new byte[]{8, 52}));
    }

    @Test public void rejectsMalformedOrAmbiguousRequests() {
        for (byte[] input : new byte[][]{new byte[0], {8}, {8, 1, 8, 2}, {10, 0},
                {8, (byte) 0x80}, {8, 1, 18, 3, 1}, {8, 1, 0}, {8, 1, 15},
                {8, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 15},
                new byte[128 * 1024 + 1]}) {
            assertThrows(IllegalArgumentException.class, () -> NativeMapsCompanionCodec.requestType(input));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeMapsCompanionCodec.requestType(null));
    }

    @Test public void replyMatchesNativeErrorArchiveAndNativeNmReplyFieldNumbers() throws Exception {
        UUID sender = UUID.randomUUID();
        ByteBuffer reply = ByteBuffer.wrap(NativeMapsCompanionCodec.networkUnavailableReply(sender));
        assertEquals(10, reply.get() & 255); // NMReply.arguments field 1
        ByteBuffer argument = ByteBuffer.wrap(bytes(reply));
        assertEquals(8, argument.get() & 255); // NMArgument.tag field 1
        assertEquals(3, argument.get() & 255); // error argument
        assertEquals(42, argument.get() & 255); // NMArgument.dataValue field 5
        Object archive = AppleBinaryPropertyList.decode(bytes(argument));
        assertFalse(argument.hasRemaining());
        var objects = (java.util.List<?>) ((Map<?, ?>) archive).get("$objects");
        assertEquals("GEOErrorDomain", objects.get(2));
        var error = (Map<?, ?>) objects.get(1);
        assertEquals(-6L, error.get("NSCode"));
        assertEquals(new AppleBinaryPropertyList.Uid(2), error.get("NSDomain"));
        assertEquals(Map.of("d", new AppleBinaryPropertyList.Uid(1)), ((Map<?, ?>) archive).get("$top"));
        assertEquals(26, reply.get() & 255); // NMReply.senderUUID field 3
        assertEquals(sender.toString().toUpperCase(java.util.Locale.ROOT),
                new String(bytes(reply), StandardCharsets.US_ASCII));
        assertFalse(reply.hasRemaining());
    }

    @Test public void usesNativeDefaultClassCLane() {
        var route = IdsApplicationRoute.forTopic(NativeMapsCompanionCodec.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, route.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, route.idsPriority);
    }

    private static byte[] bytes(ByteBuffer input) {
        int length = 0, shift = 0, next;
        do { next = input.get() & 255; length |= (next & 127) << shift; shift += 7; }
        while ((next & 128) != 0);
        byte[] result = new byte[length]; input.get(result); return result;
    }
}
