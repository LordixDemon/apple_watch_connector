package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Bounded, Android API 33–compatible protobuf wire reader and writer primitives shared across
 * bridge wire codecs ({@code WatchAccountsInfoWireCodec}, {@code WatchWalletSyncProtoCodec}).
 */
final class BoundedProtobufWire {
    private BoundedProtobufWire() {
    }

    static void writeVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        while ((current & ~0x7FL) != 0L) {
            out.write(((int) current & 0x7F) | 0x80);
            current >>>= 7;
        }
        out.write((int) current);
    }

    static void writeVarintField(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeVarint(out, ((long) fieldNumber << 3));
        writeVarint(out, value);
    }

    static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] value) {
        writeVarint(out, ((long) fieldNumber << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    static void writeStringField(ByteArrayOutputStream out, int fieldNumber, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        try {
            writeBytesField(out, fieldNumber, utf8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static void requireWireType(int actual, int expected) {
        if (actual != expected) {
            throw new IllegalArgumentException("Unexpected protobuf wire type");
        }
    }

    static final class Reader {
        final byte[] data;
        private final int end;
        private final int[] fields;
        private final int maxFields;
        private final int depth;
        private final int maxDepth;
        int offset;

        Reader(byte[] data, int maxBytes, int maxFields, int maxDepth) {
            if (data == null || data.length > maxBytes) {
                throw new IllegalArgumentException("Invalid protobuf payload size");
            }
            this.data = data;
            this.offset = 0;
            this.end = data.length;
            this.fields = new int[] {0};
            this.maxFields = maxFields;
            this.depth = 0;
            this.maxDepth = maxDepth;
        }

        private Reader(
                byte[] data,
                int offset,
                int end,
                int[] fields,
                int maxFields,
                int depth,
                int maxDepth) {
            this.data = data;
            this.offset = offset;
            this.end = end;
            this.fields = fields;
            this.maxFields = maxFields;
            this.depth = depth;
            this.maxDepth = maxDepth;
        }

        boolean hasNext() {
            return offset < end;
        }

        int tag() {
            if (++fields[0] > maxFields) {
                throw new IllegalArgumentException("Too many protobuf fields");
            }
            long raw = varint();
            if (raw <= 0L || raw > 0xFFFF_FFFFL || (raw >>> 3) == 0L) {
                throw new IllegalArgumentException("Invalid protobuf tag");
            }
            return (int) raw;
        }

        long varint() {
            long result = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int value = data[offset++] & 0xFF;
                if (shift == 63 && (value & 254) != 0) {
                    throw new IllegalArgumentException("Protobuf varint overflow");
                }
                result |= (long) (value & 0x7F) << shift;
                if ((value & 0x80) == 0) {
                    return result;
                }
            }
            throw new IllegalArgumentException("Invalid protobuf varint");
        }

        boolean bool() {
            long value = varint();
            if (value != 0L && value != 1L) {
                throw new IllegalArgumentException("Invalid protobuf boolean value");
            }
            return value == 1L;
        }

        int uint32Bounded(int max) {
            long value = varint();
            if (value < 0L || value > max) {
                throw new IllegalArgumentException("Protobuf uint32 out of bounds");
            }
            return (int) value;
        }

        int length() {
            long len = varint();
            if (len < 0L || len > (long) (end - offset)) {
                throw new IllegalArgumentException("Truncated protobuf length-delimited field");
            }
            return (int) len;
        }

        void advance(int len) {
            require(len);
            offset += len;
        }

        Reader message() {
            if (depth >= maxDepth) {
                throw new IllegalArgumentException("Protobuf nesting depth exceeded");
            }
            int len = length();
            Reader sub = new Reader(data, offset, offset + len, fields, maxFields, depth + 1, maxDepth);
            offset += len;
            return sub;
        }

        byte[] copyBytes(int len) {
            require(len);
            byte[] copy = new byte[len];
            System.arraycopy(data, offset, copy, 0, len);
            offset += len;
            return copy;
        }

        byte[] bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Protobuf bytes field exceeds bound");
            }
            return copyBytes(len);
        }

        /**
         * Reads a validated UTF-8 length-delimited field, returning {@code byte[0]} when length is 0.
         */
        byte[] utf8Bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Protobuf UTF-8 field exceeds bound");
            }
            if (!AppleBinaryPropertyList.isValidUtf8(data, offset, len)) {
                throw new IllegalArgumentException("Invalid UTF-8 in protobuf field");
            }
            return copyBytes(len);
        }

        /**
         * Reads a validated UTF-8 length-delimited field, returning {@code null} when length is 0.
         */
        byte[] nullableUtf8Bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Protobuf UTF-8 field exceeds bound");
            }
            if (!AppleBinaryPropertyList.isValidUtf8(data, offset, len)) {
                throw new IllegalArgumentException("Invalid UTF-8 in protobuf field");
            }
            if (len == 0) {
                return null;
            }
            return copyBytes(len);
        }

        String utf8String(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Protobuf string field exceeds bound");
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, offset, len))
                        .toString();
                offset += len;
                return text;
            } catch (CharacterCodingException badUtf8) {
                throw new IllegalArgumentException("Invalid UTF-8 in protobuf string", badUtf8);
            }
        }

        void skip(int tag) {
            switch (tag & 7) {
                case 0 -> varint();
                case 1 -> advance(8);
                case 2 -> advance(length());
                case 5 -> advance(4);
                default -> throw new IllegalArgumentException("Unsupported protobuf wire type");
            }
        }

        void require(int count) {
            if (count < 0 || end - offset < count) {
                throw new IllegalArgumentException("Truncated protobuf payload");
            }
        }
    }
}
