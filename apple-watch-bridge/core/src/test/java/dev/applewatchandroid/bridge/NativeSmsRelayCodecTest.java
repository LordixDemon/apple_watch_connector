package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeSmsRelayCodecTest {
    private static final UUID ID = new UUID(0x4000L, Long.MIN_VALUE | 0x640L);
    private static final long TIME = 1793750400125L;

    @Test public void matchesNativeSmsShapeWithReceivingAddressAndNoGroupParticipants() throws Exception {
        byte[] payload = NativeSmsRelayCodec.incoming(message("Bridge message check"));
        var envelope = (Map<?, ?>) AppleBinaryPropertyList.decode(payload);
        assertEquals(Set.of("local-type", "dict"), envelope.keySet());
        assertEquals("local-incomming-message", envelope.get("local-type"));
        byte[] inner;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream((byte[]) envelope.get("dict")))) {
            inner = gzip.readAllBytes();
        }
        var decoded = (Map<?, ?>) AppleBinaryPropertyList.decode(inner);
        var expected = (Map<?, ?>) AppleBinaryPropertyList.decode(Files.readAllBytes(
                Path.of("src/test/resources/sms/incoming-single-plistlib.bplist")));
        assertEquals(Set.of("incomming-message"), decoded.keySet());
        var actualMessage = (Map<?, ?>) decoded.get("incomming-message");
        var expectedMessage = (Map<?, ?>) expected.get("incomming-message");
        assertEquals(expectedMessage.keySet(), actualMessage.keySet());
        for (Object key : expectedMessage.keySet()) {
            if (!key.equals("k")) assertEquals(expectedMessage.get(key), actualMessage.get(key));
        }
        assertEquals("5550199", actualMessage.get("co"));
        assertEquals(List.of(), actualMessage.get("re"));
        var part = (Map<?, ?>) ((List<?>) actualMessage.get("k")).get(0);
        var expectedPart = (Map<?, ?>) ((List<?>) expectedMessage.get("k")).get(0);
        assertEquals(expectedPart.keySet(), part.keySet());
        assertEquals(expectedPart.get("type"), part.get("type"));
        assertArrayEquals((byte[]) expectedPart.get("data"), (byte[]) part.get("data"));
        assertFalse(message("Private contents").toString().contains("Private contents"));
    }

    @Test public void receivingAddressIsMandatoryAndUtf8ByteLimitIsEnforced() {
        var valid = message("hello");
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(
                new NativeSmsRelayCodec.Incoming(ID, "5550100", "", TIME, "ca", "hello")));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(
                new NativeSmsRelayCodec.Incoming(ID, "5550100\n", "5550199", TIME, "ca", "hello")));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(
                new NativeSmsRelayCodec.Incoming(ID, "5550100", "5550199", TIME, "CA", "hello")));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(
                new NativeSmsRelayCodec.Incoming(ID, "5550100", "5550199", -1, "ca", "hello")));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(message("\u00e9".repeat(32769))));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(message("")));
        assertTrue(NativeSmsRelayCodec.incoming(message("\u00e9".repeat(32768))).length > 0);
        assertNotNull(NativeSmsRelayCodec.incoming(valid));
    }

    private static NativeSmsRelayCodec.Incoming message(String body) {
        return new NativeSmsRelayCodec.Incoming(ID, "5550100", "5550199", TIME, "ca", body);
    }

    @Test public void operationalInputCannotInjectNativeSmsCommandsOrDropReceiverIdentity() {
        String command = NativeSmsRelayCodec.command(message("Line one\nLine two"));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(NativeSmsRelayCodec.incoming(message("Line one\nLine two")), NativeSmsRelayCodec.commandPayload(command));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
        var values = new java.util.LinkedHashMap<String, Object>();
        values.put("id", ID.toString()); values.put("sender", "5550100"); values.put("receiver", "5550199");
        values.put("time", TIME); values.put("country", "ca"); values.put("body", new byte[]{(byte) 0xff});
        assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        values.put("body", "hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        values.remove("receiver"); assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        values.put("receiver", "5550199"); values.put("local-type", "local-outgoing-message");
        assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.commandPayload(
                NativeSmsRelayCodec.COMMAND + "A".repeat(100000)));
    }

    private static String input(Map<String, Object> values) {
        return NativeSmsRelayCodec.COMMAND + java.util.Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(values));
    }
}
