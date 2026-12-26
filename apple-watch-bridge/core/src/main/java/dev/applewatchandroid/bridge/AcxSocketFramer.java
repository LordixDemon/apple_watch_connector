package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Wire framer and bounded incremental decoder for Apple Watch {@code ACXSocket}
 * over the dedicated {@code com.apple.private.alloy.appconduit.v2} raw stream.
 *
 * <p>Exact 5-byte packed header verified from {@code appconduitd} ASM:
 * {@code [uint8 type][uint32_le length]}:</p>
 * <ul>
 *   <li>{@code 0x01}: bplist {@code NSDictionary} ({@code <= 256 KiB})</li>
 *   <li>{@code 0x02}: raw StreamingZip data chunk ({@code <= 256 KiB}; 0-byte writes are no-ops)</li>
 *   <li>{@code 0x03}: Ping ({@code 03 00 00 00 00}; silently discarded on read, no pong)</li>
 *   <li>{@code 0x04}: Orderly Shutdown ({@code 04 00 00 00 00})</li>
 * </ul>
 */
final class AcxSocketFramer {
    static final int HEADER_LENGTH = 5;
    static final int TYPE_PLIST = 0x01;
    static final int TYPE_DATA = 0x02;
    static final int TYPE_PING = 0x03;
    static final int TYPE_SHUTDOWN = 0x04;
    static final int MAX_PAYLOAD_BYTES = 256 * 1024;

    private AcxSocketFramer() {
    }

    static byte[] encode(int type, byte[] payload) {
        if (type == TYPE_DATA) {
            if (payload == null || payload.length == 0) {
                return new byte[0];
            }
            return encodeData(payload, 0, payload.length);
        }
        if (type == TYPE_PING || type == TYPE_SHUTDOWN) {
            if (payload != null && payload.length != 0) {
                throw new IllegalArgumentException("ACXSocket control frame must have zero length");
            }
            return new byte[] {(byte) type, 0, 0, 0, 0};
        }
        if (type == TYPE_PLIST) {
            if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("ACXSocket plist frame length out of bounds");
            }
            return buildFrame(TYPE_PLIST, payload, 0, payload.length);
        }
        throw new IllegalArgumentException("Unsupported ACXSocket frame type: " + type);
    }

    static byte[] encodePlist(Map<String, Object> dictionary) {
        if (dictionary == null) {
            throw new IllegalArgumentException("ACXSocket plist dictionary is null");
        }
        byte[] encoded = AppleBinaryPropertyList.encodeBounded(dictionary, MAX_PAYLOAD_BYTES);
        try {
            if (encoded.length == 0 || encoded.length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("ACXSocket plist exceeds 256 KiB cap");
            }
            return buildFrame(TYPE_PLIST, encoded, 0, encoded.length);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    static byte[] encodeData(byte[] source, int offset, int length) {
        if (length == 0) {
            return new byte[0];
        }
        if (source == null || offset < 0 || length < 0
                || offset > source.length - length
                || length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("ACXSocket data chunk bounds invalid");
        }
        return buildFrame(TYPE_DATA, source, offset, length);
    }

    static byte[] encodePing() {
        return new byte[] {(byte) TYPE_PING, 0, 0, 0, 0};
    }

    static byte[] encodeShutdown() {
        return new byte[] {(byte) TYPE_SHUTDOWN, 0, 0, 0, 0};
    }

    private static byte[] buildFrame(int type, byte[] payload, int offset, int length) {
        byte[] frame = new byte[HEADER_LENGTH + length];
        frame[0] = (byte) (type & 0xFF);
        frame[1] = (byte) (length & 0xFF);
        frame[2] = (byte) ((length >>> 8) & 0xFF);
        frame[3] = (byte) ((length >>> 16) & 0xFF);
        frame[4] = (byte) ((length >>> 24) & 0xFF);
        System.arraycopy(payload, offset, frame, HEADER_LENGTH, length);
        return frame;
    }

    static final class Frame implements AutoCloseable {
        final int type;
        private byte[] payload;
        private boolean closed;

        Frame(int type, byte[] payload) {
            this.type = type;
            this.payload = payload == null ? new byte[0] : payload.clone();
        }

        byte[] payload() {
            if (closed) {
                throw new IllegalStateException("ACXSocket frame is closed");
            }
            return payload.clone();
        }

        int payloadLength() {
            if (closed) {
                throw new IllegalStateException("ACXSocket frame is closed");
            }
            return payload.length;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(payload, (byte) 0);
            payload = new byte[0];
        }
    }

    static final class Decoder implements AutoCloseable {
        private static final int MAX_BUFFER_BYTES = HEADER_LENGTH + MAX_PAYLOAD_BYTES + 64 * 1024;
        private byte[] buffer = new byte[0];
        private boolean poisoned;
        private boolean closed;

        List<Frame> push(byte[] incoming) {
            if (closed) {
                throw new IllegalStateException("ACXSocket decoder is closed");
            }
            if (poisoned) {
                throw new IllegalStateException("ACXSocket decoder is poisoned");
            }
            if (incoming == null || incoming.length == 0) {
                return List.of();
            }
            if ((long) buffer.length + incoming.length > MAX_BUFFER_BYTES) {
                poison();
                throw new IllegalArgumentException("ACXSocket receive buffer exceeded limit");
            }
            byte[] merged = new byte[buffer.length + incoming.length];
            System.arraycopy(buffer, 0, merged, 0, buffer.length);
            System.arraycopy(incoming, 0, merged, buffer.length, incoming.length);
            Arrays.fill(buffer, (byte) 0);
            buffer = merged;

            List<Frame> frames = new ArrayList<>();
            int cursor = 0;
            try {
                while (buffer.length - cursor >= HEADER_LENGTH) {
                    int type = buffer[cursor] & 0xFF;
                    long length = (buffer[cursor + 1] & 0xFFL)
                            | ((buffer[cursor + 2] & 0xFFL) << 8)
                            | ((buffer[cursor + 3] & 0xFFL) << 16)
                            | ((buffer[cursor + 4] & 0xFFL) << 24);
                    if (type < TYPE_PLIST || type > TYPE_SHUTDOWN) {
                        throw new IllegalArgumentException("Unknown ACXSocket frame type: " + type);
                    }
                    if (length > MAX_PAYLOAD_BYTES) {
                        throw new IllegalArgumentException("ACXSocket frame exceeds 256 KiB cap");
                    }
                    if ((type == TYPE_PING || type == TYPE_SHUTDOWN) && length != 0L) {
                        throw new IllegalArgumentException("ACXSocket control frame has non-zero length");
                    }
                    if (type == TYPE_PLIST && length == 0L) {
                        throw new IllegalArgumentException("ACXSocket plist frame is empty");
                    }
                    int payloadLen = (int) length;
                    int totalLen = HEADER_LENGTH + payloadLen;
                    if (buffer.length - cursor < totalLen) {
                        break;
                    }
                    if (type == TYPE_PING) {
                        // Silently discard Ping frames without pong per ACXSocket ASM.
                        cursor += totalLen;
                        continue;
                    }
                    if (type == TYPE_DATA && payloadLen == 0) {
                        cursor += totalLen;
                        continue;
                    }
                    byte[] payload = payloadLen == 0
                            ? new byte[0]
                            : Arrays.copyOfRange(buffer, cursor + HEADER_LENGTH, cursor + totalLen);
                    try {
                        frames.add(new Frame(type, payload));
                    } finally {
                        Arrays.fill(payload, (byte) 0);
                    }
                    cursor += totalLen;
                }
                if (cursor > 0) {
                    byte[] remainder = Arrays.copyOfRange(buffer, cursor, buffer.length);
                    Arrays.fill(buffer, (byte) 0);
                    buffer = remainder;
                }
                return frames;
            } catch (RuntimeException failure) {
                for (Frame frame : frames) {
                    frame.close();
                }
                poison();
                throw failure;
            }
        }

        void reset() {
            Arrays.fill(buffer, (byte) 0);
            buffer = new byte[0];
            poisoned = false;
        }

        private void poison() {
            Arrays.fill(buffer, (byte) 0);
            buffer = new byte[0];
            poisoned = true;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(buffer, (byte) 0);
            buffer = new byte[0];
        }
    }
}
