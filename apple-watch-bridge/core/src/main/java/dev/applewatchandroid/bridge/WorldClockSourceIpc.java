package dev.applewatchandroid.bridge;

import java.util.Map;
import java.util.UUID;

/** Root-local Clock read. This topic and command are never sent to Watch. */
final class WorldClockSourceIpc {
    static final String COMMAND = "READ_ANDROID_WORLD_CLOCK_SOURCE";
    static final String TOPIC = "dev.applewatchandroid.bridge.clock-source";
    static final String PREFERENCES_CHANGED = "ANDROID_CLOCK_PREFERENCES_CHANGED";
    static final int MAX_XML = 96 * 1024;

    static byte[] encode(BridgeCommandCodec.Request request, byte[] xml) {
        if (!COMMAND.equals(request.command()) || xml.length > MAX_XML) throw invalid();
        return AppleBinaryPropertyList.encode(
                Map.of(
                        "request",
                        request.id().toString(),
                        "epoch",
                        request.epoch().toString(),
                        "xml",
                        xml));
    }

    static byte[] decode(byte[] payload, UUID request, UUID epoch) {
        if (payload == null || payload.length > MAX_XML + 1024) throw invalid();
        Object decoded = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(decoded instanceof Map<?, ?> fields)
                    || !fields.keySet().equals(java.util.Set.of("request", "epoch", "xml"))
                    || !request.toString().equals(fields.get("request"))
                    || !epoch.toString().equals(fields.get("epoch"))
                    || !(fields.get("xml") instanceof byte[] xml)
                    || xml.length > MAX_XML) throw invalid();
            return xml.clone();
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid local Clock response");
    }
}
