package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Shared protobuf wire-encoding builders for {@code :core} unit tests. */
final class BridgeTestProto {

    private BridgeTestProto() { }

    static void writeVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        while ((current & ~0x7fL) != 0L) {
            out.write(((int) current & 0x7f) | 0x80);
            current >>>= 7;
        }
        out.write((int) current);
    }

    static byte[] varint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(10);
        writeVarint(out, value);
        return out.toByteArray();
    }

    static void writeFieldVarint(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    static byte[] fieldVarint(int field, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeFieldVarint(out, field, value);
        return out.toByteArray();
    }

    static void writeFieldBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    static byte[] fieldBytes(int field, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length + 12);
        writeFieldBytes(out, field, value);
        return out.toByteArray();
    }

    static void writeFieldString(ByteArrayOutputStream out, int field, String value) {
        writeFieldBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] fieldString(int field, String value) {
        return fieldBytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    static void writeFieldDouble(ByteArrayOutputStream out, int field, double value) {
        writeFieldFixed64(out, field, Double.doubleToRawLongBits(value));
    }

    static byte[] fieldDouble(int field, double value) {
        return fieldFixed64(field, Double.doubleToRawLongBits(value));
    }

    static void writeFieldFixed64(ByteArrayOutputStream out, int field, long bits) {
        writeVarint(out, ((long) field << 3) | 1L);
        byte[] encoded = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(bits).array();
        out.write(encoded, 0, encoded.length);
    }

    static byte[] fieldFixed64(int field, long bits) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        writeFieldFixed64(out, field, bits);
        return out.toByteArray();
    }

    static void writeFieldFixed32(ByteArrayOutputStream out, int field, int bits) {
        writeVarint(out, ((long) field << 3) | 5L);
        byte[] encoded = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bits).array();
        out.write(encoded, 0, encoded.length);
    }

    static byte[] fieldFixed32(int field, int bits) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(12);
        writeFieldFixed32(out, field, bits);
        return out.toByteArray();
    }

    static byte[] message(byte[]... fields) {
        return BridgeTestBytes.concat(fields);
    }
}
