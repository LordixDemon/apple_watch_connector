package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeSmsOutgoingCodecTest {
    private static final UUID ID = new UUID(0x4000L, Long.MIN_VALUE | 0x643L);
    @Test public void decodesWatchGeneratedDummyReplyWithNativeRecipientRecords() throws Exception {
        var message = NativeSmsOutgoingCodec.request(fixture());
        assertEquals(ID, message.identifier()); assertEquals("5550100", message.recipient());
        assertEquals("bridge", message.body().strip().toLowerCase(java.util.Locale.ROOT));
        assertEquals(new UUID(0x4000L, Long.MIN_VALUE | 0x600L), message.replyTo());
        assertFalse(message.toString().contains("5550100"));
    }
    @Test public void sentReflectionKeepsNativeRecipientShapeAndCannotBeExecutedAsNewSend() throws Exception {
        var source = NativeSmsOutgoingCodec.request(fixture());
        byte[] reflected = NativeSmsOutgoingCodec.reflectSent(source);
        assertNull(NativeSmsOutgoingCodec.request(reflected));
        var value = body(reflected); assertEquals(Boolean.TRUE, value.get("fR")); assertEquals(2L, value.get("ic"));
        var recipients = (List<?>) value.get("re"); var recipient = (Map<?, ?>) recipients.get(0);
        assertEquals("5550100", recipient.get("id")); assertEquals("5550100", recipient.get("uID"));
        assertEquals(source.country(), recipient.get("n"));
        assertEquals(body(fixture()).get("mD"), value.get("mD"));
    }
    @Test public void rejectsFlatRecipientsGroupsAddressMismatchesAndNonSmsModels() throws Exception {
        var body = body(fixture()); body.put("re", List.of("5550100")); rejected(body);
        body = body(fixture()); body.put("re", List.of(((List<?>) body.get("re")).get(0), Map.of("id", "5550199", "n", "ca"))); rejected(body);
        body = body(fixture()); body.put("re", List.of(Map.of("id", "5550199", "n", "ca"))); rejected(body);
        body = body(fixture()); var model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD")); model.put("service", "iMessage"); body.put("mD", model); rejected(body);
        body = body(fixture()); body.put("ic", 0L); rejected(body);
        body = body(fixture()); body.put("fR", false); assertNull(NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(body)));
        body = body(fixture()); model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD")); model.put("plain-body", "x".repeat(17000)); body.put("mD", model); rejected(body);
        // watchOS 11/26 benign metadata keys are accepted while rich/attachment keys are rejected with extractable GUID.
        body = body(fixture()); model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("threadOriginatorGuid", "p:0/" + ID); body.put("mD", model);
        assertEquals(ID, NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(body)).identifier());
        body = body(fixture()); model = new LinkedHashMap<Object, Object>((Map<?, ?>) body.get("mD"));
        model.put("attachments", List.of("a")); body.put("mD", model);
        byte[] withAttachment = AppleBinaryPropertyList.encode(body);
        assertThrows(IllegalArgumentException.class, () -> NativeSmsOutgoingCodec.request(withAttachment));
        assertEquals(ID, NativeSmsOutgoingCodec.extractMessageGuid(withAttachment));
    }
    @Test public void resultsUseNativeSeparateSentAndErrorCommandsWithOnlyMessageIdentity() throws Exception {
        for (boolean success : new boolean[]{true, false}) {
            String command = NativeSmsOutgoingCodec.resultCommand(ID, success);
            assertTrue(OperationalCommandPolicy.isAllowed(command));
            var envelope = (Map<?, ?>) AppleBinaryPropertyList.decode(NativeSmsOutgoingCodec.resultPayload(command));
            assertEquals(success ? "local-message-sent" : "local-message-error", envelope.get("local-type"));
            assertEquals(Map.of("message-guid", ID.toString().toUpperCase(java.util.Locale.ROOT)), inner(envelope));
            assertNull(NativeSmsOutgoingCodec.request(NativeSmsOutgoingCodec.resultPayload(command)));
            assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
            assertThrows(IllegalArgumentException.class, () -> NativeSmsOutgoingCodec.resultPayload(command + "0"));
        }
    }
    private static byte[] fixture() throws Exception { return Files.readAllBytes(Path.of("src/test/resources/sms/outgoing-watch10-synthetic.bplist")); }
    private static Map<?, ?> inner(Map<?, ?> outer) throws Exception {
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream((byte[]) outer.get("dict")))) {
            return (Map<?, ?>) AppleBinaryPropertyList.decode(gzip.readAllBytes());
        }
    }
    private static LinkedHashMap<Object, Object> body(byte[] payload) throws Exception {
        return new LinkedHashMap<>((Map<?, ?>) inner((Map<?, ?>) AppleBinaryPropertyList.decode(payload)).get("outgoing-message"));
    }
    private static void rejected(Map<?, ?> values) { assertThrows(IllegalArgumentException.class, () -> NativeSmsOutgoingCodec.request(AppleBinaryPropertyList.encode(values))); }
}
