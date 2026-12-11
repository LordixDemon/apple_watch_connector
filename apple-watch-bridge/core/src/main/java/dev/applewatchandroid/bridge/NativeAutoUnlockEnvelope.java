package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;

/** Direct IDS SDAutoUnlockSessionWrapper, Watch 21S71. Decoding is never authorization. */
final class NativeAutoUnlockEnvelope {
    static final String TOPIC = "com.apple.private.alloy.continuity.auth.classa";
    static final int PROTOBUF_TYPE = 2001;
    static final int MAX_PAYLOAD = 64 * 1024;

    static final class Message implements AutoCloseable {
        private final int type;
        private byte[] payload;
        private Message(int type, byte[] payload) { this.type = type; this.payload = payload.clone(); }
        int type() { return type; }
        byte[] payload() {
            if (payload == null) throw new IllegalStateException("Auto Unlock envelope closed");
            return payload.clone();
        }
        @Override public String toString() { return "AutoUnlockEnvelope[valuesRedacted=true]"; }
        @Override public void close() { if (payload != null) Arrays.fill(payload, (byte) 0); payload = null; }
    }

    /** Native wrapPayload:withType: writes fields 1/version, 2/session, 3/payload, 4/type. */
    static byte[] encode(UUID session, int type, byte[] payload) {
        requireSession(session);
        if (type < 1 || type > 65535 || payload == null || payload.length > MAX_PAYLOAD) throw invalid();
        var out = new ByteArrayOutputStream();
        out.write(8); out.write(1);
        out.write(18); out.write(16);
        out.writeBytes(ByteBuffer.allocate(16).putLong(session.getMostSignificantBits()).putLong(session.getLeastSignificantBits()).array());
        out.write(26); write(out, payload.length); out.writeBytes(payload);
        out.write(32); write(out, type);
        return out.toByteArray();
    }

    /** Require our outstanding session before exposing the inner message. No BLE/proxy fallback. */
    static Message decode(byte[] bytes, UUID expectedSession) {
        requireSession(expectedSession);
        if (bytes == null || bytes.length > MAX_PAYLOAD + 64) throw invalid();
        var in = ByteBuffer.wrap(bytes);
        UUID session = null;
        byte[] payload = null;
        int seen = 0, type = 0;
        try {
            while (in.hasRemaining()) {
                long tag = read(in);
                if (tag != 8 && tag != 18 && tag != 26 && tag != 32) throw invalid();
                int field = (int) (tag >>> 3), bit = 1 << field;
                if ((seen & bit) != 0) throw invalid();
                seen |= bit;
                if (field == 1) { if (read(in) != 1) throw invalid(); }
                else if (field == 2) {
                    if (read(in) != 16 || in.remaining() < 16) throw invalid();
                    session = new UUID(in.getLong(), in.getLong());
                } else if (field == 3) {
                    long length = read(in);
                    if (length > MAX_PAYLOAD || length > in.remaining()) throw invalid();
                    payload = new byte[(int) length]; in.get(payload);
                } else {
                    long value = read(in);
                    if (value < 1 || value > 65535) throw invalid();
                    type = (int) value;
                }
            }
            if (seen != 30 || !expectedSession.equals(session)) throw invalid();
            return new Message(type, payload);
        } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
    }

    private static long read(ByteBuffer in) {
        long value = 0;
        for (int i = 0; i < 5; i++) {
            if (!in.hasRemaining()) throw invalid();
            int b = in.get() & 255;
            if (i == 4 && b > 15) throw invalid();
            value |= (long) (b & 127) << (i * 7);
            if ((b & 128) == 0) {
                if (i > 0 && b == 0) throw invalid();
                return value;
            }
        }
        throw invalid();
    }

    private static void write(ByteArrayOutputStream out, int value) {
        while (value > 127) { out.write((value & 127) | 128); value >>>= 7; }
        out.write(value);
    }
    private static void requireSession(UUID session) {
        if (session == null || session.version() != 4 || session.variant() != 2) throw invalid();
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid native Auto Unlock session envelope");
    }
}
