package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Native Watch 21S71 one-recipient SMS requests and carrier-result reflection. */
final class NativeSmsOutgoingCodec {
    static final String RESULT = "SMS_SEND_RESULT_V1:";
    static final int REQUEST_EVENT = 16;
    static final int MAX_FRAME = 96 * 1024;
    static final int MAX_BODY_BYTES = 16 * 1024;

    private static final Set<String> UNSUPPORTED_MODEL_KEYS = Set.of(
            "file-transfer-guids", "attachments", "balloonBundleID", "payloadData",
            "associatedMessageGUID", "associatedMessageType", "expressiveSendStyleID"
    );

    record Outgoing(UUID identifier, String recipient, String country, String body, UUID replyTo) {
        @Override public String toString() { return "OutgoingSms[details withheld]"; }
    }

    /** Best-effort extraction of message-guid from an unsupported outgoing SMS so Watch gets local-message-error. */
    static UUID extractMessageGuid(byte[] payload) {
        Object outer = null, inner = null;
        try {
            outer = dictionary(payload);
            var value = (Map<?, ?>) outer;
            if (value.containsKey("local-type")) {
                if (!"local-outgoing-message".equals(value.get("local-type"))) return null;
                if (!(value.get("dict") instanceof byte[] encoded)) return null;
                inner = dictionary(encoded);
                var decoded = (Map<?, ?>) inner;
                if (decoded.get("message-guid") instanceof String text && text.length() == 36) {
                    return identifier(text);
                }
                if (decoded.get("outgoing-message") instanceof Map<?, ?> body) {
                    value = body;
                }
            }
            if (value.containsKey("fR")) return null;
            if (value.get("mD") instanceof Map<?, ?> model && model.get("guid") instanceof String text && text.length() == 36) {
                return identifier(text);
            }
            return null;
        } catch (RuntimeException ignored) {
            return null;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(outer);
            IdsMessageProtectionIdentity.wipeValues(inner);
        }
    }

    /** Returns null for other local commands and reflect-only records; those must never send an SMS. */
    static Outgoing request(byte[] payload) {
        Object outer = null, inner = null;
        try {
            outer = dictionary(payload);
            var value = (Map<?, ?>) outer;
            UUID envelopeId = null;
            if (value.containsKey("local-type")) {
                if (!"local-outgoing-message".equals(value.get("local-type"))) return null;
                if (!(value.get("dict") instanceof byte[] encoded)) throw invalid();
                inner = dictionary(encoded);
                var decoded = (Map<?, ?>) inner;
                envelopeId = identifier(decoded.get("message-guid"));
                if (!(decoded.get("outgoing-message") instanceof Map<?, ?> body)) throw invalid();
                value = body;
            }
            if (value.containsKey("fR")) return null;
            if (!Long.valueOf(2).equals(value.get("ic")) || !"im".equals(value.get("chat-style"))
                    || !(value.get("re") instanceof List<?> recipients) || recipients.size() != 1
                    || !(recipients.get(0) instanceof Map<?, ?> recipient)
                    || !(recipient.get("n") instanceof String country)
                    || !country.matches("[a-zA-Z]{2}") || !(value.get("mD") instanceof Map<?, ?> model)
                    || model.size() > 32
                    || model.keySet().stream().anyMatch(UNSUPPORTED_MODEL_KEYS::contains)
                    || !"SMS".equals(model.get("service")) || !"1".equals(model.get("sV"))
                    || !(model.get("plain-body") instanceof String text) || text.isEmpty()
                    || text.length() > MAX_BODY_BYTES || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BODY_BYTES
                    || Boolean.TRUE.equals(value.get("sO")) || Boolean.TRUE.equals(value.get("rO"))) throw invalid();
            String address = address(recipient.get("id"));
            if (!address.equals(address(model.get("handle")))) throw invalid();
            UUID id = identifier(model.get("guid"));
            if (envelopeId != null && !envelopeId.equals(id)) throw invalid();
            return new Outgoing(id, address, country.toLowerCase(Locale.ROOT), text,
                    model.containsKey("replyToGUID") ? identifier(model.get("replyToGUID")) : null);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(outer); IdsMessageProtectionIdentity.wipeValues(inner);
        }
    }

    static byte[] reflectSent(Outgoing message) {
        if (message == null || message.identifier() == null || !address(message.recipient()).equals(message.recipient())
                || message.country() == null || !message.country().matches("[a-z]{2}") || message.body() == null
                || message.body().isEmpty() || message.body().length() > MAX_BODY_BYTES
                || message.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BODY_BYTES) throw invalid();
        String id = message.identifier().toString().toUpperCase(Locale.ROOT);
        var model = new LinkedHashMap<String, Object>();
        model.put("handle", message.recipient()); model.put("service", "SMS"); model.put("guid", id);
        model.put("plain-body", message.body()); model.put("sV", "1");
        if (message.replyTo() != null) model.put("replyToGUID", message.replyTo().toString().toUpperCase(Locale.ROOT));
        var body = Map.of("mD", model, "ic", 2L, "chat-style", "im", "fR", true,
                "re", List.of(Map.of("id", message.recipient(), "n", message.country(), "uID", message.recipient())));
        return envelope("local-outgoing-message", Map.of("outgoing-message", body, "message-guid", id));
    }

    static String resultCommand(UUID id, boolean success) {
        if (id == null) throw invalid();
        return RESULT + id + ":" + (success ? "1" : "0");
    }

    static byte[] resultPayload(String command) {
        if (command == null || !command.startsWith(RESULT)) throw invalid();
        String value = command.substring(RESULT.length());
        if (value.length() != 38 || value.charAt(36) != ':' || value.charAt(37) != '0' && value.charAt(37) != '1') throw invalid();
        UUID id = identifier(value.substring(0, 36));
        return envelope(value.charAt(37) == '1' ? "local-message-sent" : "local-message-error",
                Map.of("message-guid", id.toString().toUpperCase(Locale.ROOT)));
    }

    private static UUID identifier(Object value) {
        if (!(value instanceof String text) || text.length() != 36) throw invalid();
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw invalid();
        return id;
    }

    private static String address(Object value) {
        if (!(value instanceof String text) || text.length() > 64) throw invalid();
        if (text.startsWith("tel:")) text = text.substring(4);
        if (!text.matches("[+0-9() .-]+")) throw invalid();
        text = text.replaceAll("[() .-]", "");
        if (!text.matches("\\+?[0-9]{3,20}")) throw invalid();
        return text;
    }

    private static Object dictionary(byte[] encoded) {
        if (encoded == null || encoded.length == 0 || encoded.length > MAX_FRAME) throw invalid();
        byte[] plain = encoded;
        try {
            if (encoded.length >= 2 && (encoded[0] & 255) == 31 && (encoded[1] & 255) == 139) {
                try (var input = new GZIPInputStream(new ByteArrayInputStream(encoded))) { plain = input.readNBytes(MAX_FRAME + 1); }
                if (plain.length > MAX_FRAME) throw invalid();
            }
            Object value = AppleBinaryPropertyList.decode(plain);
            if (!(value instanceof Map<?, ?>)) { IdsMessageProtectionIdentity.wipeValues(value); throw invalid(); }
            return value;
        } catch (IOException invalidCompression) { throw invalid(); }
        finally { if (plain != encoded) Arrays.fill(plain, (byte) 0); }
    }

    private static byte[] envelope(String type, Map<String, ?> values) {
        byte[] inner = AppleBinaryPropertyList.encode(values), compressed = null;
        try {
            var bytes = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(bytes)) { gzip.write(inner); }
            compressed = bytes.toByteArray();
            return AppleBinaryPropertyList.encode(Map.of("local-type", type, "dict", compressed));
        } catch (IOException impossible) { throw new IllegalStateException("SMS encoding unavailable", impossible); }
        finally { Arrays.fill(inner, (byte) 0); if (compressed != null) Arrays.fill(compressed, (byte) 0); }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Unsupported Watch SMS request"); }
}
