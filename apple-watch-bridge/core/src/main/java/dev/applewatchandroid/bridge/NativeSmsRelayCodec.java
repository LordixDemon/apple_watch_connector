package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/** Watch 21S71 SMSRelayPushHandler single-recipient incoming SMS dictionary. */
final class NativeSmsRelayCodec {
    static final String TOPIC = IdsApplicationRoute.WATCH_SMS_SERVICE;
    static final String COMMAND = "SMS_SYNC_V1:";
    static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_COMMAND_BYTES = 72 * 1024;
    private static final long COCOA_EPOCH_SECONDS = 978307200L;

    record Incoming(UUID identifier, String sender, String receivingAddress, long receivedAtMs,
                    String countryCode, String body) {
        @Override public String toString() { return "IncomingSms[details withheld]"; }
    }

    static String command(Incoming message) {
        // Validate before serializing the app-to-worker input. The worker builds the native envelope.
        byte[] wire = incoming(message);
        Arrays.fill(wire, (byte) 0);
        byte[] body = message.body().getBytes(StandardCharsets.UTF_8), input = null;
        try {
            input = AppleBinaryPropertyList.encode(Map.of("id", message.identifier().toString(),
                    "sender", message.sender(), "receiver", message.receivingAddress(),
                    "time", message.receivedAtMs(), "country", message.countryCode(), "body", body));
            if (input.length > MAX_COMMAND_BYTES) throw invalid();
            return COMMAND + java.util.Base64.getEncoder().encodeToString(input);
        } finally { Arrays.fill(body, (byte) 0); if (input != null) Arrays.fill(input, (byte) 0); }
    }

    static byte[] commandPayload(String command) {
        if (command == null || !command.startsWith(COMMAND)
                || command.length() > COMMAND.length() + (MAX_COMMAND_BYTES + 2) / 3 * 4) throw invalid();
        byte[] input = java.util.Base64.getDecoder().decode(command.substring(COMMAND.length()));
        Object decoded = null;
        try {
            decoded = AppleBinaryPropertyList.decode(input);
            if (!(decoded instanceof Map<?, ?> values)
                    || !values.keySet().equals(java.util.Set.of("id", "sender", "receiver", "time", "country", "body"))
                    || !(values.get("id") instanceof String id) || id.length() != 36
                    || !(values.get("sender") instanceof String sender)
                    || !(values.get("receiver") instanceof String receiver)
                    || !(values.get("time") instanceof Long time)
                    || !(values.get("country") instanceof String country)
                    || !(values.get("body") instanceof byte[] body) || body.length > MAX_BODY_BYTES) throw invalid();
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString();
            return incoming(new Incoming(UUID.fromString(id), sender, receiver, time, country, text));
        } catch (java.nio.charset.CharacterCodingException invalidUtf8) { throw invalid(); }
        finally { Arrays.fill(input, (byte) 0); IdsMessageProtectionIdentity.wipeValues(decoded); }
    }

    static byte[] incoming(Incoming message) {
        if (message == null || message.identifier() == null || !address(message.sender())
                || !address(message.receivingAddress()) || message.receivedAtMs() < 0
                || message.countryCode() == null || !message.countryCode().matches("[a-z]{2}")
                || message.body() == null || message.body().isEmpty()
                || message.body().length() > MAX_BODY_BYTES) throw invalid();
        byte[] body = message.body().getBytes(StandardCharsets.UTF_8);
        byte[] inner = null, compressed = null;
        try {
            if (body.length > MAX_BODY_BYTES) throw invalid();
            var value = new LinkedHashMap<String, Object>();
            value.put("sV", "1");
            value.put("m", "sms");
            value.put("h", message.sender());
            // Missing co with populated re crashes Watch's group-conversation matcher.
            value.put("co", message.receivingAddress());
            value.put("re", List.of());
            value.put("w", new AppleBinaryPropertyList.CocoaDate(
                    message.receivedAtMs() / 1000.0 - COCOA_EPOCH_SECONDS));
            value.put("n", message.countryCode());
            value.put("r", true);
            value.put("g", message.identifier().toString().toUpperCase(Locale.ROOT));
            value.put("k", List.of(Map.of("type", "text/plain", "data", body)));
            // Apple's protocol spells both native keys "incomming".
            inner = AppleBinaryPropertyList.encode(Map.of("incomming-message", value));
            var output = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(output)) { gzip.write(inner); }
            compressed = output.toByteArray();
            return AppleBinaryPropertyList.encode(Map.of(
                    "local-type", "local-incomming-message", "dict", compressed));
        } catch (IOException impossible) {
            throw new IllegalStateException("Unable to encode SMS relay dictionary", impossible);
        } finally {
            Arrays.fill(body, (byte) 0);
            if (inner != null) Arrays.fill(inner, (byte) 0);
            if (compressed != null) Arrays.fill(compressed, (byte) 0);
        }
    }

    private static boolean address(String value) {
        return value != null && !value.isBlank() && value.length() <= 256
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid incoming Android SMS record");
    }
}
