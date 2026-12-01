package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Bounded wire codec for Apple AirTraffic ({@code com.apple.private.alloy.airtraffic})
 * length-delimited protobuf streams ({@code [unsigned varint32 len][ATMessage protobuf]}).
 *
 * <p>Supports {@code Ping} / {@code Pong}, {@code BeginSyncSession}, {@code EndSyncSession},
 * optional binary-plist parameters, and structured {@code ATError} payloads without any
 * external protobuf runtime dependency. All message buffers and stream decoders wipe bytes
 * on {@link AutoCloseable#close()} and fail closed on malformed framing or size overflow.</p>
 */
final class AirTrafficWireCodec {
    static final int MAX_FRAME_LENGTH = 4 * 1024 * 1024;
    static final int MAX_BUFFER_BYTES = MAX_FRAME_LENGTH + 5;
    static final int MAX_FIELDS = 512;
    static final int MAX_STRING_BYTES = 16 * 1024;

    static final String CMD_PING = "Ping";
    static final String CMD_BEGIN_SYNC_SESSION = "BeginSyncSession";
    static final String CMD_END_SYNC_SESSION = "EndSyncSession";

    enum MessageKind {
        REQUEST(0),
        RESPONSE(1),
        PING(2),
        PONG(3),
        UNKNOWN(-1);

        final int wireValue;

        MessageKind(int wireValue) {
            this.wireValue = wireValue;
        }

        static MessageKind fromWire(int value) {
            return switch (value) {
                case 0 -> REQUEST;
                case 1 -> RESPONSE;
                case 2 -> PING;
                case 3 -> PONG;
                default -> UNKNOWN;
            };
        }
    }

    record ATError(String domain, long code, String localizedDescription) {
        ATError {
            if (domain == null || domain.isEmpty() || domain.length() > 256) {
                throw new IllegalArgumentException("Invalid AirTraffic error domain");
            }
            if (localizedDescription != null && localizedDescription.length() > 1024) {
                throw new IllegalArgumentException("AirTraffic error description exceeds bound");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64);
            writeBytesField(out, 1, domain.getBytes(StandardCharsets.UTF_8));
            writeVarintField(out, 2, code);
            if (localizedDescription != null && !localizedDescription.isEmpty()) {
                writeBytesField(out, 3, localizedDescription.getBytes(StandardCharsets.UTF_8));
            }
            return out.toByteArray();
        }

        static ATError decode(byte[] payload) {
            if (payload == null || payload.length == 0 || payload.length > 64 * 1024) {
                throw new IllegalArgumentException("Invalid AirTraffic error payload size");
            }
            String domain = null;
            long code = 0L;
            String description = null;
            int pos = 0;
            int fields = 0;
            while (pos < payload.length) {
                if (++fields > MAX_FIELDS) {
                    throw new IllegalArgumentException("AirTraffic error field limit exceeded");
                }
                VarintResult tagRes = readVarint64(payload, pos);
                pos = tagRes.nextOffset;
                long tag = tagRes.value;
                int fieldNumber = (int) (tag >>> 3);
                int wireType = (int) (tag & 0x07L);
                if (fieldNumber <= 0) {
                    throw new IllegalArgumentException("Invalid AirTraffic error field number");
                }
                switch (wireType) {
                    case 0 -> {
                        VarintResult val = readVarint64(payload, pos);
                        pos = val.nextOffset;
                        if (fieldNumber == 2) code = val.value;
                    }
                    case 2 -> {
                        BytesResult bytes = readLengthDelimited(payload, pos, MAX_STRING_BYTES);
                        pos = bytes.nextOffset;
                        if (fieldNumber == 1) {
                            domain = new String(bytes.bytes, StandardCharsets.UTF_8);
                        } else if (fieldNumber == 3) {
                            description = new String(bytes.bytes, StandardCharsets.UTF_8);
                        }
                    }
                    case 1 -> pos = skipFixed(payload, pos, 8);
                    case 5 -> pos = skipFixed(payload, pos, 4);
                    default -> throw new IllegalArgumentException("Unsupported AirTraffic error wire type");
                }
            }
            if (domain == null || domain.isEmpty()) {
                throw new IllegalArgumentException("AirTraffic error missing domain");
            }
            return new ATError(domain, code, description);
        }

        @Override
        public String toString() {
            return "ATError(domain=" + domain + ", code=" + code + ")";
        }
    }

    static final class ATMessage implements AutoCloseable {
        final MessageKind kind;
        final int rawKind;
        final int messageId;
        final int sessionId;
        final String command;
        final String dataClass;
        final ATError error;
        private final byte[] parameters;
        private boolean closed;

        ATMessage(
                MessageKind kind,
                int rawKind,
                int messageId,
                int sessionId,
                String command,
                String dataClass,
                byte[] parameters,
                ATError error) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.rawKind = rawKind;
            this.messageId = messageId;
            this.sessionId = sessionId;
            this.command = command;
            this.dataClass = dataClass;
            this.parameters = parameters == null ? null : parameters.clone();
            this.error = error;
        }

        static ATMessage ping(int messageId, int sessionId) {
            return new ATMessage(MessageKind.PING, MessageKind.PING.wireValue,
                    messageId, sessionId, CMD_PING, null, null, null);
        }

        static ATMessage pong(int messageId, int sessionId) {
            return new ATMessage(MessageKind.PONG, MessageKind.PONG.wireValue,
                    messageId, sessionId, CMD_PING, null, null, null);
        }

        static ATMessage beginSyncSession(int messageId, int sessionId, String dataClass, byte[] parametersPlist) {
            return new ATMessage(MessageKind.REQUEST, MessageKind.REQUEST.wireValue,
                    messageId, sessionId, CMD_BEGIN_SYNC_SESSION, dataClass, parametersPlist, null);
        }

        static ATMessage endSyncSession(int messageId, int sessionId, String dataClass, byte[] parametersPlist) {
            return new ATMessage(MessageKind.REQUEST, MessageKind.REQUEST.wireValue,
                    messageId, sessionId, CMD_END_SYNC_SESSION, dataClass, parametersPlist, null);
        }

        static ATMessage response(int messageId, int sessionId, String command,
                                  String dataClass, byte[] parametersPlist, ATError error) {
            return new ATMessage(MessageKind.RESPONSE, MessageKind.RESPONSE.wireValue,
                    messageId, sessionId, command, dataClass, parametersPlist, error);
        }

        boolean isPing() {
            return kind == MessageKind.PING
                    || (kind == MessageKind.REQUEST && CMD_PING.equals(command));
        }

        boolean isPong() {
            return kind == MessageKind.PONG
                    || (kind == MessageKind.RESPONSE && CMD_PING.equals(command));
        }

        boolean isBeginSyncSession() {
            return kind == MessageKind.REQUEST && CMD_BEGIN_SYNC_SESSION.equals(command);
        }

        boolean isEndSyncSession() {
            return kind == MessageKind.REQUEST && CMD_END_SYNC_SESSION.equals(command);
        }

        boolean hasError() {
            return error != null;
        }

        byte[] parameters() {
            if (closed) throw new IllegalStateException("AirTraffic message is closed");
            return parameters == null ? null : parameters.clone();
        }

        int parametersLength() {
            if (closed) throw new IllegalStateException("AirTraffic message is closed");
            return parameters == null ? 0 : parameters.length;
        }

        void destroy() {
            close();
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (parameters != null) {
                Arrays.fill(parameters, (byte) 0);
            }
        }

        @Override
        public String toString() {
            return "ATMessage(kind=" + kind + ", command=" + (command == null ? "none" : command)
                    + ", messageId=" + messageId + ", sessionId=" + sessionId
                    + ", hasError=" + (error != null) + ", paramsWithheld=true)";
        }
    }

    static byte[] encodePayload(ATMessage message) {
        if (message == null) throw new IllegalArgumentException("AirTraffic message is absent");
        if (message.closed) throw new IllegalStateException("AirTraffic message is closed");
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        int wireKind = message.kind == MessageKind.UNKNOWN ? message.rawKind : message.kind.wireValue;
        writeVarintField(out, 1, Integer.toUnsignedLong(wireKind));
        if (message.messageId != 0) {
            writeVarintField(out, 2, Integer.toUnsignedLong(message.messageId));
        }
        if (message.sessionId != 0) {
            writeVarintField(out, 3, Integer.toUnsignedLong(message.sessionId));
        }
        if (message.parameters != null && message.parameters.length > 0) {
            writeBytesField(out, 4, message.parameters);
        }
        if (message.command != null && !message.command.isEmpty()) {
            writeBytesField(out, 5, message.command.getBytes(StandardCharsets.UTF_8));
        }
        if (message.error != null) {
            byte[] encodedError = message.error.encode();
            try {
                writeBytesField(out, 6, encodedError);
            } finally {
                Arrays.fill(encodedError, (byte) 0);
            }
        }
        if (message.dataClass != null && !message.dataClass.isEmpty()) {
            writeBytesField(out, 7, message.dataClass.getBytes(StandardCharsets.UTF_8));
        }
        byte[] payload = out.toByteArray();
        if (payload.length == 0 || payload.length > MAX_FRAME_LENGTH) {
            Arrays.fill(payload, (byte) 0);
            throw new IllegalArgumentException("AirTraffic payload length out of bounds");
        }
        return payload;
    }

    static byte[] encodeFramed(ATMessage message) {
        byte[] payload = encodePayload(message);
        try {
            ByteArrayOutputStream framed = new ByteArrayOutputStream(payload.length + 5);
            writeVarint(framed, payload.length);
            framed.write(payload, 0, payload.length);
            return framed.toByteArray();
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    static ATMessage decodePayload(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_FRAME_LENGTH) {
            throw new IllegalArgumentException("AirTraffic payload size out of bounds");
        }
        int rawKind = 0;
        int messageId = 0;
        int sessionId = 0;
        byte[] parameters = null;
        String command = null;
        ATError error = null;
        String dataClass = null;

        int pos = 0;
        int fields = 0;
        try {
            while (pos < payload.length) {
                if (++fields > MAX_FIELDS) {
                    throw new IllegalArgumentException("AirTraffic message field limit exceeded");
                }
                VarintResult tagRes = readVarint64(payload, pos);
                pos = tagRes.nextOffset;
                long tag = tagRes.value;
                int fieldNumber = (int) (tag >>> 3);
                int wireType = (int) (tag & 0x07L);
                if (fieldNumber <= 0) {
                    throw new IllegalArgumentException("Invalid AirTraffic protobuf field number");
                }
                switch (wireType) {
                    case 0 -> {
                        VarintResult val = readVarint64(payload, pos);
                        pos = val.nextOffset;
                        if (fieldNumber == 1) rawKind = (int) val.value;
                        else if (fieldNumber == 2) messageId = (int) val.value;
                        else if (fieldNumber == 3) sessionId = (int) val.value;
                    }
                    case 2 -> {
                        int limit = (fieldNumber == 4) ? MAX_FRAME_LENGTH : MAX_STRING_BYTES;
                        BytesResult bytes = readLengthDelimited(payload, pos, limit);
                        pos = bytes.nextOffset;
                        if (fieldNumber == 4) {
                            if (parameters != null) Arrays.fill(parameters, (byte) 0);
                            parameters = bytes.bytes;
                        } else if (fieldNumber == 5) {
                            command = new String(bytes.bytes, StandardCharsets.UTF_8);
                        } else if (fieldNumber == 6) {
                            error = ATError.decode(bytes.bytes);
                        } else if (fieldNumber == 7) {
                            dataClass = new String(bytes.bytes, StandardCharsets.UTF_8);
                        }
                    }
                    case 1 -> pos = skipFixed(payload, pos, 8);
                    case 5 -> pos = skipFixed(payload, pos, 4);
                    default -> throw new IllegalArgumentException("Unsupported AirTraffic protobuf wire type");
                }
            }
            ATMessage msg = new ATMessage(
                    MessageKind.fromWire(rawKind),
                    rawKind,
                    messageId,
                    sessionId,
                    command,
                    dataClass,
                    parameters,
                    error);
            return msg;
        } finally {
            if (parameters != null) Arrays.fill(parameters, (byte) 0);
        }
    }

    /** Incremental bounded `[varint32 len][protobuf]` stream decoder for raw TCP chunks. */
    static final class StreamDecoder implements AutoCloseable {
        private byte[] buffer = new byte[256];
        private int length;
        private boolean poisoned;
        private boolean closed;

        List<ATMessage> push(byte[] chunk) {
            if (closed) throw new IllegalStateException("AirTraffic stream decoder is closed");
            if (poisoned) throw new IllegalStateException("AirTraffic stream decoder is poisoned");
            if (chunk == null) throw new IllegalArgumentException("AirTraffic stream chunk is absent");
            if (chunk.length == 0) return List.of();
            if ((long) length + chunk.length > MAX_BUFFER_BYTES) {
                poison();
                throw new IllegalArgumentException("AirTraffic stream buffer limit exceeded");
            }
            ensureCapacity(length + chunk.length);
            System.arraycopy(chunk, 0, buffer, length, chunk.length);
            length += chunk.length;

            List<ATMessage> decoded = new ArrayList<>();
            int offset = 0;
            try {
                while (offset < length) {
                    int frameLen = 0;
                    int shift = 0;
                    int headerPos = offset;
                    boolean completeVarint = false;
                    while (headerPos < length) {
                        int b = buffer[headerPos++] & 0xff;
                        if (shift == 28 && (b & 0xf0) != 0) {
                            poison();
                            throw new IllegalArgumentException("AirTraffic frame length varint overflow");
                        }
                        frameLen |= (b & 0x7f) << shift;
                        if ((b & 0x80) == 0) {
                            completeVarint = true;
                            break;
                        }
                        shift += 7;
                        if (shift > 28) {
                            poison();
                            throw new IllegalArgumentException("AirTraffic frame length varint too long");
                        }
                    }
                    if (!completeVarint) {
                        break;
                    }
                    if (frameLen <= 0 || frameLen > MAX_FRAME_LENGTH) {
                        poison();
                        throw new IllegalArgumentException("AirTraffic frame length out of bounds");
                    }
                    if (length - headerPos < frameLen) {
                        break;
                    }
                    byte[] framePayload = Arrays.copyOfRange(buffer, headerPos, headerPos + frameLen);
                    try {
                        decoded.add(decodePayload(framePayload));
                    } finally {
                        Arrays.fill(framePayload, (byte) 0);
                    }
                    offset = headerPos + frameLen;
                }
            } catch (RuntimeException failure) {
                for (ATMessage msg : decoded) msg.close();
                poison();
                throw failure;
            }
            if (offset > 0) {
                int remaining = length - offset;
                if (remaining > 0) {
                    System.arraycopy(buffer, offset, buffer, 0, remaining);
                }
                Arrays.fill(buffer, remaining, length, (byte) 0);
                length = remaining;
            }
            return decoded;
        }

        void reset() {
            if (closed) return;
            Arrays.fill(buffer, 0, length, (byte) 0);
            length = 0;
            poisoned = false;
        }

        private void poison() {
            poisoned = true;
            Arrays.fill(buffer, 0, length, (byte) 0);
            length = 0;
        }

        private void ensureCapacity(int needed) {
            if (needed <= buffer.length) return;
            int cap = buffer.length;
            while (cap < needed) {
                cap = Math.min(MAX_BUFFER_BYTES, cap * 2);
            }
            byte[] next = new byte[cap];
            System.arraycopy(buffer, 0, next, 0, length);
            Arrays.fill(buffer, 0, length, (byte) 0);
            buffer = next;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            Arrays.fill(buffer, 0, length, (byte) 0);
            length = 0;
        }
    }

    private record VarintResult(long value, int nextOffset) { }
    private record BytesResult(byte[] bytes, int nextOffset) { }

    private static VarintResult readVarint64(byte[] data, int offset) {
        long result = 0L;
        int shift = 0;
        int pos = offset;
        while (pos < data.length) {
            int b = data[pos++] & 0xff;
            if (shift == 63 && b > 1) {
                throw new IllegalArgumentException("AirTraffic varint64 overflow");
            }
            result |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return new VarintResult(result, pos);
            }
            shift += 7;
            if (shift > 63) {
                throw new IllegalArgumentException("AirTraffic varint64 too long");
            }
        }
        throw new IllegalArgumentException("Truncated AirTraffic varint");
    }

    private static BytesResult readLengthDelimited(byte[] data, int offset, int maxLen) {
        VarintResult lenRes = readVarint64(data, offset);
        long len = lenRes.value;
        int start = lenRes.nextOffset;
        if (len < 0 || len > maxLen || start + len > data.length) {
            throw new IllegalArgumentException("AirTraffic length-delimited field out of bounds");
        }
        return new BytesResult(Arrays.copyOfRange(data, start, start + (int) len), start + (int) len);
    }

    private static int skipFixed(byte[] data, int offset, int width) {
        if (offset + width > data.length) {
            throw new IllegalArgumentException("Truncated AirTraffic fixed field");
        }
        return offset + width;
    }

    private static void writeVarintField(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeVarint(out, ((long) fieldNumber << 3));
        writeVarint(out, value);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] bytes) {
        writeVarint(out, ((long) fieldNumber << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private AirTrafficWireCodec() { }
}
