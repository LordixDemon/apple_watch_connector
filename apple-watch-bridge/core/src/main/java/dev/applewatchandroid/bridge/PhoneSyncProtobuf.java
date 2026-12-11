package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Protobuf fields shared by the native AddressBook and CallHistory sync codecs. */
final class PhoneSyncProtobuf {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final byte[] input;
    private int offset;

    PhoneSyncProtobuf() { input = null; }

    private PhoneSyncProtobuf(byte[] input) {
        if (input == null || input.length > 2 * 1024 * 1024) throw invalid();
        this.input = input;
    }

    PhoneSyncProtobuf text(int field, String value) {
        return data(field, value.getBytes(StandardCharsets.UTF_8));
    }

    PhoneSyncProtobuf number(int field, long value) {
        ClockFaceSyncHeaderCodec.integer(out, field, value);
        return this;
    }

    PhoneSyncProtobuf data(int field, byte[] value) {
        ClockFaceSyncHeaderCodec.field(out, field, value);
        return this;
    }

    byte[] bytes() { return out.toByteArray(); }

    static Map<Integer, List<Object>> fields(byte[] bytes) {
        var result = new HashMap<Integer, List<Object>>();
        var reader = new PhoneSyncProtobuf(bytes);
        int count = 0;
        try {
            while (reader.offset < bytes.length) {
                long tag = reader.varint();
                if (++count > 4096 || tag < 8 || tag > 0xffffffffL) throw invalid();
                int wire = (int) tag & 7;
                Object value;
                if (wire == 0) {
                    value = reader.varint();
                } else {
                    long length = switch (wire) {
                        case 1 -> 8;
                        case 2 -> reader.varint();
                        case 5 -> 4;
                        default -> throw invalid();
                    };
                    if (length < 0 || length > bytes.length - reader.offset) throw invalid();
                    int end = reader.offset + (int) length;
                    value = wire == 2 ? Arrays.copyOfRange(bytes, reader.offset, end) : Boolean.FALSE;
                    reader.offset = end;
                }
                result.computeIfAbsent((int) (tag >>> 3), key -> new ArrayList<>()).add(value);
            }
            return result;
        } catch (RuntimeException failure) {
            IdsMessageProtectionIdentity.wipeValues(result);
            throw failure;
        }
    }

    static byte[] data(Map<Integer, List<Object>> fields, int field) {
        var values = fields.get(field);
        if (values == null || values.size() != 1 || !(values.get(0) instanceof byte[] value)) throw invalid();
        return value;
    }

    static long number(Map<Integer, List<Object>> fields, int field) {
        var values = fields.get(field);
        if (values == null || values.size() != 1 || !(values.get(0) instanceof Long value)) throw invalid();
        return value;
    }

    private long varint() {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (offset == input.length) throw invalid();
            int next = input[offset++] & 255;
            if (shift == 63 && next > 1) throw invalid();
            value |= (long) (next & 127) << shift;
            if ((next & 128) == 0) return value;
        }
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid phone sync protobuf");
    }
}
