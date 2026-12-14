package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.Test;

public final class NativeSmsRelayCodecsTest {
    private static final UUID OUTGOING_ID = new UUID(0x4000L, Long.MIN_VALUE | 0x643L);
    private static final UUID INCOMING_ID = new UUID(0x4000L, Long.MIN_VALUE | 0x640L);
    private static final long TIME = 1793750400125L;

    // --- NativeSmsOutgoingCodec ---

    @Test
    public void decodesWatchGeneratedDummyReplyWithNativeRecipientRecords() throws Exception {
        var message = NativeSmsOutgoingCodec.request(outgoingFixture());
        assertEquals(OUTGOING_ID, message.identifier());
        assertEquals("5550100", message.recipient());
        assertEquals("bridge", message.body().strip().toLowerCase(Locale.ROOT));
        assertEquals(new UUID(0x4000L, Long.MIN_VALUE | 0x600L), message.replyTo());
        assertFalse(message.toString().contains("5550100"));
    }

    @Test
    public void sentReflectionKeepsNativeRecipientShapeAndCannotBeExecutedAsNewSend() throws Exception {
        var source = NativeSmsOutgoingCodec.request(outgoingFixture());
        byte[] reflected = NativeSmsOutgoingCodec.reflectSent(source);
        assertNull(NativeSmsOutgoingCodec.request(reflected));
        var value = body(reflected);
        assertEquals(Boolean.TRUE, value.get("fR"));
        assertEquals(2L, value.get("ic"));
        var recipients = (List<?>) value.get("re");
        var recipient = (Map<?, ?>) recipients.get(0);
        assertEquals("5550100", recipient.get("id"));
        assertEquals("5550100", recipient.get("uID"));
        assertEquals(source.country(), recipient.get("n"));
        assertEquals(body(outgoingFixture()).get("mD"), value.get("mD"));
    }

    @Test
    public void rejectsFlatRecipientsGroupsAddressMismatchesAndNonSmsModels() throws Exception {
        var body = body(outgoingFixture());
        body.put("re", List.of("5550100"));
        rejected(body);
        body = body(outgoingFixture());
        body.put("re", List.of(((List<?>) body.get("re")).get(0), Map.of("id", "5550199", "n", "ca")));
        rejected(body);
        body = body(outgoingFixture());
        body.put("re", List.of(Map.of("id", "5550199", "n", "ca")));
        rejected(body);
        body = body(outgoingFixture());
        var model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("service", "iMessage");
        body.put("mD", model);
        rejected(body);
        body = body(outgoingFixture());
        body.put("ic", 0L);
        rejected(body);
        body = body(outgoingFixture());
        body.put("fR", false);
        assertNull(NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(body)));
        body = body(outgoingFixture());
        model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("plain-body", "x".repeat(17000));
        body.put("mD", model);
        rejected(body);
        // watchOS 11/26 benign metadata keys are accepted while rich/attachment keys are rejected with extractable GUID.
        body = body(outgoingFixture());
        model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("threadOriginatorGuid", "p:0/" + OUTGOING_ID);
        body.put("mD", model);
        assertEquals(OUTGOING_ID, NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(body)).identifier());
        body = body(outgoingFixture());
        model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("attachments", List.of("a"));
        body.put("mD", model);
        byte[] withAttachment = AppleBinaryPropertyList.encode(body);
        assertThrows(IllegalArgumentException.class, () -> NativeSmsOutgoingCodec.request(withAttachment));
        assertEquals(OUTGOING_ID, NativeSmsOutgoingCodec.extractMessageGuid(withAttachment));
    }

    @Test
    public void resultsUseNativeSeparateSentAndErrorCommandsWithOnlyMessageIdentity() throws Exception {
        for (boolean success : new boolean[]{true, false}) {
            String command = NativeSmsOutgoingCodec.resultCommand(OUTGOING_ID, success);
            assertTrue(OperationalCommandPolicy.isAllowed(command));
            var envelope = (Map<?, ?>) AppleBinaryPropertyList.decode(NativeSmsOutgoingCodec.resultPayload(command));
            assertEquals(success ? "local-message-sent" : "local-message-error", envelope.get("local-type"));
            assertEquals(Map.of("message-guid", OUTGOING_ID.toString().toUpperCase(Locale.ROOT)), inner(envelope));
            assertNull(NativeSmsOutgoingCodec.request(NativeSmsOutgoingCodec.resultPayload(command)));
            assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
            assertThrows(IllegalArgumentException.class, () -> NativeSmsOutgoingCodec.resultPayload(command + "0"));
        }
    }

    // --- NativeSmsRelayCodec ---

    @Test
    public void matchesNativeSmsShapeWithReceivingAddressAndNoGroupParticipants() throws Exception {
        byte[] payload = NativeSmsRelayCodec.incoming(message("Bridge message check"));
        var envelope = (Map<?, ?>) AppleBinaryPropertyList.decode(payload);
        assertEquals(Set.of("local-type", "dict"), envelope.keySet());
        assertEquals("local-incomming-message", envelope.get("local-type"));
        byte[] inner;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream((byte[]) envelope.get("dict")))) {
            inner = gzip.readAllBytes();
        }
        var decoded = (Map<?, ?>) AppleBinaryPropertyList.decode(inner);
        var expected = (Map<?, ?>) AppleBinaryPropertyList.decode(
                BridgeTestResources.readBytes("sms/incoming-single-plistlib.bplist"));
        assertEquals(Set.of("incomming-message"), decoded.keySet());
        var actualMessage = (Map<?, ?>) decoded.get("incomming-message");
        var expectedMessage = (Map<?, ?>) expected.get("incomming-message");
        assertEquals(expectedMessage.keySet(), actualMessage.keySet());
        for (Object key : expectedMessage.keySet()) {
            if (!key.equals("k")) {
                assertEquals(expectedMessage.get(key), actualMessage.get(key));
            }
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

    @Test
    public void receivingAddressIsMandatoryAndUtf8ByteLimitIsEnforced() {
        var valid = message("hello");
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.incoming(
                        new NativeSmsRelayCodec.Incoming(INCOMING_ID, "5550100", "", TIME, "ca", "hello")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.incoming(
                        new NativeSmsRelayCodec.Incoming(INCOMING_ID, "5550100\n", "5550199", TIME, "ca", "hello")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.incoming(
                        new NativeSmsRelayCodec.Incoming(INCOMING_ID, "5550100", "5550199", TIME, "CA", "hello")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.incoming(
                        new NativeSmsRelayCodec.Incoming(INCOMING_ID, "5550100", "5550199", -1, "ca", "hello")));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.incoming(message("\u00e9".repeat(32769))));
        assertThrows(IllegalArgumentException.class, () -> NativeSmsRelayCodec.incoming(message("")));
        assertTrue(NativeSmsRelayCodec.incoming(message("\u00e9".repeat(32768))).length > 0);
        assertNotNull(NativeSmsRelayCodec.incoming(valid));
    }

    @Test
    public void operationalInputCannotInjectNativeSmsCommandsOrDropReceiverIdentity() {
        String command = NativeSmsRelayCodec.command(message("Line one\nLine two"));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(
                NativeSmsRelayCodec.incoming(message("Line one\nLine two")),
                NativeSmsRelayCodec.commandPayload(command));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
        var values = new LinkedHashMap<String, Object>();
        values.put("id", INCOMING_ID.toString());
        values.put("sender", "5550100");
        values.put("receiver", "5550199");
        values.put("time", TIME);
        values.put("country", "ca");
        values.put("body", new byte[]{(byte) 0xff});
        assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        values.put("body", "hello".getBytes(StandardCharsets.UTF_8));
        values.remove("receiver");
        assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        values.put("receiver", "5550199");
        values.put("local-type", "local-outgoing-message");
        assertFalse(OperationalCommandPolicy.isAllowed(input(values)));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsRelayCodec.commandPayload(NativeSmsRelayCodec.COMMAND + "A".repeat(100000)));
    }

    private static byte[] outgoingFixture() throws Exception {
        return BridgeTestResources.readBytes("sms/outgoing-watch10-synthetic.bplist");
    }

    private static Map<?, ?> inner(Map<?, ?> outer) throws Exception {
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream((byte[]) outer.get("dict")))) {
            return (Map<?, ?>) AppleBinaryPropertyList.decode(gzip.readAllBytes());
        }
    }

    private static LinkedHashMap<Object, Object> body(byte[] payload) throws Exception {
        return new LinkedHashMap<>(
                (Map<?, ?>) inner((Map<?, ?>) AppleBinaryPropertyList.decode(payload)).get("outgoing-message"));
    }

    private static void rejected(Map<?, ?> values) {
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(values)));
    }

    private static NativeSmsRelayCodec.Incoming message(String body) {
        return new NativeSmsRelayCodec.Incoming(INCOMING_ID, "5550100", "5550199", TIME, "ca", body);
    }

    private static String input(Map<String, Object> values) {
        return NativeSmsRelayCodec.COMMAND + Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(values));
    }
}
