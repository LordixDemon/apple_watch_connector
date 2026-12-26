package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ASM-verified {@code PizBuf} + raw {@code LZ4} block dictionary codec matching
 * Apple {@code WatchConnectivity.framework} ({@code 0x147d4..0x16ab4}).
 *
 * <p>All multi-byte integers, counts, indices, floats, and dates are little-endian.
 * Dictionaries serialize all keys first followed by all values. Inline strings populate
 * a 0-based deduplication table.</p>
 */
final class PizBufCodec {
    static final int MAX_DECOMPRESSED_BYTES = 512 * 1024;
    static final int MAX_DEPTH = 32;
    static final int MAX_NODES = 16_384;
    static final double APPLE_EPOCH_OFFSET_SECONDS = 978_307_200.0;
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;

    static final String SENTINEL_TYPE_KEY = "$wcType";
    static final String SENTINEL_TYPE_DATA = "data";
    static final String SENTINEL_DATA_B64_KEY = "b64";
    static final String SENTINEL_TYPE_DATE = "date";
    static final String SENTINEL_DATE_EPOCH_MS_KEY = "epochMs";

    private PizBufCodec() {
    }

    /** Represents an Apple {@code NSDate} encoded as PizBuf tag {@code 0x60} (CFAbsoluteTime). */
    record DateValue(long epochMs) {
        DateValue {
            if (epochMs < 0L || epochMs > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("PizBuf date epochMs out of range");
            }
        }
    }

    static byte[] encode(Object root) {
        if (root == null) {
            throw new IllegalArgumentException("PizBuf root value cannot be null");
        }
        byte[] raw = null;
        byte[] compressed = null;
        try {
            raw = encodeRaw(root);
            if (raw.length > MAX_DECOMPRESSED_BYTES) {
                throw new IllegalArgumentException("Encoded PizBuf exceeds maximum size");
            }
            if (raw.length > 0) {
                compressed = Lz4BlockCodec.compress(raw);
            }
            return framePayload(raw, compressed);
        } finally {
            wipe(raw);
            wipe(compressed);
        }
    }

    static byte[] framePayload(byte[] raw, byte[] compressed) {
        // WatchOS allocates (r + 1) * compLen bytes where r fits in u8 (<= 255).
        // Fall back to uncompressed 0x00 if rawLen > 256 * compLen or if projectedMax exceeds limit.
        if (compressed != null
                && compressed.length > 0
                && compressed.length < raw.length
                && (long) raw.length <= 256L * (long) compressed.length) {
            long ceilRatio = ((long) raw.length + compressed.length - 1L) / compressed.length;
            int r = (int) Math.min(255L, Math.max(1L, ceilRatio));
            long projectedMax = ((long) r + 1L) * (long) compressed.length;
            if (projectedMax > 0L && projectedMax <= MAX_DECOMPRESSED_BYTES) {
                if (r <= 0x0e) {
                    byte[] frame = new byte[1 + compressed.length];
                    frame[0] = (byte) r;
                    System.arraycopy(compressed, 0, frame, 1, compressed.length);
                    return frame;
                } else {
                    byte[] frame = new byte[2 + compressed.length];
                    frame[0] = 0x0f;
                    frame[1] = (byte) r;
                    System.arraycopy(compressed, 0, frame, 2, compressed.length);
                    return frame;
                }
            }
        }
        byte[] frame = new byte[1 + raw.length];
        frame[0] = 0x00;
        System.arraycopy(raw, 0, frame, 1, raw.length);
        return frame;
    }

    static Object decode(byte[] frame) {
        if (frame == null || frame.length < 2 || frame.length > MAX_DECOMPRESSED_BYTES + 2) {
            throw new IllegalArgumentException("PizBuf frame length is invalid");
        }
        int header = frame[0] & 0xff;
        if ((header >>> 4) != 0) {
            throw new IllegalArgumentException("Unsupported PizBuf version nibble");
        }
        int low = header & 0x0f;
        byte[] raw = null;
        try {
            if (low == 0x00) {
                raw = Arrays.copyOfRange(frame, 1, frame.length);
            } else {
                int r;
                int dataStart;
                if (low <= 0x0e) {
                    r = low;
                    dataStart = 1;
                } else {
                    if (frame.length < 3) {
                        throw new IllegalArgumentException("Truncated extended PizBuf compression header");
                    }
                    r = frame[1] & 0xff;
                    if (r < 15) {
                        throw new IllegalArgumentException("Invalid extended PizBuf ratio");
                    }
                    dataStart = 2;
                }
                int compLen = frame.length - dataStart;
                if (compLen <= 0) {
                    throw new IllegalArgumentException("Empty compressed PizBuf payload");
                }
                long projectedMax = ((long) r + 1L) * (long) compLen;
                if (projectedMax <= 0L || projectedMax > MAX_DECOMPRESSED_BYTES) {
                    throw new IllegalArgumentException("PizBuf decompressed projection exceeds limit");
                }
                raw = Lz4BlockCodec.decompress(
                        frame,
                        dataStart,
                        compLen,
                        (int) Math.min(projectedMax, MAX_DECOMPRESSED_BYTES));
            }
            Decoder decoder = new Decoder(raw);
            Object value = decoder.readValue(0);
            if (decoder.remaining() != 0) {
                wipeDecoded(value);
                throw new IllegalArgumentException("Trailing bytes after PizBuf root value");
            }
            return value;
        } finally {
            wipe(raw);
        }
    }

    /**
     * Parses a canonical JSON dictionary (with exact 2-key {@code $wcType} sentinels for
     * {@code NSData} and {@code NSDate}) and encodes it as framed {@code PizBuf}.
     */
    static byte[] encodeJsonDictionary(String json, int maxJsonBytes) {
        if (json == null || maxJsonBytes <= 0) {
            throw new IllegalArgumentException("Invalid JSON input");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        Object converted = null;
        try {
            if (utf8.length == 0 || utf8.length > maxJsonBytes) {
                throw new IllegalArgumentException("JSON dictionary size out of bounds");
            }
            Object parsed = ExactJsonParser.parse(utf8, maxJsonBytes, MAX_NODES);
            if (!(parsed instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("WatchConnectivity dictionary payload must be a JSON object");
            }
            converted = fromJsonObject(parsed, 0, true);
            return encode(converted);
        } finally {
            wipe(utf8);
            wipeDecoded(converted);
        }
    }

    /**
     * Decodes a framed {@code PizBuf} payload and serializes it as compact UTF-8 JSON,
     * converting {@code NSData} and {@code NSDate} into exact 2-key {@code $wcType} sentinels.
     */
    static String decodeToJson(byte[] pizBufFrame) {
        Object decoded = null;
        try {
            decoded = decode(pizBufFrame);
            StringBuilder sb = new StringBuilder(128);
            appendJsonValue(sb, decoded, 0);
            return sb.toString();
        } finally {
            wipeDecoded(decoded);
        }
    }

    static String decodeDictionaryToJson(byte[] pizBufFrame) {
        Object decoded = null;
        try {
            decoded = decode(pizBufFrame);
            if (!(decoded instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("Expected PizBuf dictionary root");
            }
            StringBuilder sb = new StringBuilder(128);
            appendJsonValue(sb, decoded, 0);
            return sb.toString();
        } finally {
            wipeDecoded(decoded);
        }
    }

    static void wipeDecoded(Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof byte[] bytes) {
            Arrays.fill(bytes, (byte) 0);
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                wipeDecoded(item);
            }
        } else if (value instanceof Map<?, ?> map) {
            for (Object entryVal : map.values()) {
                wipeDecoded(entryVal);
            }
        }
    }

    // --- Raw PizBuf Encoder ---

    static byte[] encodeRaw(Object root) {
        Encoder encoder = new Encoder();
        encoder.writeValue(root, 0);
        return encoder.toByteArray();
    }

    private static final class Encoder {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        private final Map<String, Integer> stringIndices = new HashMap<>();
        private int nodes;

        byte[] toByteArray() {
            return out.toByteArray();
        }

        private void checkOutputLimit() {
            if (out.size() > MAX_DECOMPRESSED_BYTES) {
                throw new IllegalArgumentException("PizBuf encoded size exceeds limit");
            }
        }

        private void writeValue(Object value, int depth) {
            if (depth > MAX_DEPTH || ++nodes > MAX_NODES) {
                throw new IllegalArgumentException("PizBuf nesting or node limit exceeded");
            }
            if (value == null) {
                throw new IllegalArgumentException("PizBuf does not allow null values");
            }
            if (value instanceof Boolean b) {
                out.write(b ? 0x01 : 0x00);
            } else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
                writeInteger(((Number) value).longValue());
            } else if (value instanceof BigInteger bi) {
                writeBigInteger(bi);
            } else if (value instanceof Float f) {
                float fv = f;
                if (!Float.isFinite(fv)) {
                    throw new IllegalArgumentException("Non-finite float in PizBuf");
                }
                out.write(0x11);
                writeInt32LE(Float.floatToRawIntBits(fv));
            } else if (value instanceof Double d) {
                double dv = d;
                if (!Double.isFinite(dv)) {
                    throw new IllegalArgumentException("Non-finite double in PizBuf");
                }
                out.write(0x12);
                writeInt64LE(Double.doubleToRawLongBits(dv));
            } else if (value instanceof String s) {
                writeString(s);
            } else if (value instanceof byte[] bytes) {
                writeData(bytes);
            } else if (value instanceof DateValue date) {
                out.write(0x60);
                double cfSeconds = (date.epochMs() / 1000.0) - APPLE_EPOCH_OFFSET_SECONDS;
                writeInt64LE(Double.doubleToRawLongBits(cfSeconds));
            } else if (value instanceof List<?> list) {
                int count = list.size();
                writeCountedTag(0x3c, 0x4c, 0x4d, count);
                for (Object item : list) {
                    writeValue(item, depth + 1);
                }
            } else if (value instanceof Map<?, ?> map) {
                int count = map.size();
                writeCountedTag(0x4e, 0x5e, 0x5f, count);
                List<String> keys = new ArrayList<>(count);
                List<Object> vals = new ArrayList<>(count);
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("PizBuf dictionary keys must be strings");
                    }
                    keys.add(key);
                    vals.add(entry.getValue());
                }
                // ASM-verified: ALL keys first, then ALL values.
                for (String key : keys) {
                    writeString(key);
                }
                for (Object val : vals) {
                    writeValue(val, depth + 1);
                }
            } else {
                throw new IllegalArgumentException("Unsupported PizBuf value type: " + value.getClass().getSimpleName());
            }
            checkOutputLimit();
        }

        private void writeInteger(long v) {
            if (v >= -1L && v <= 8L) {
                out.write((int) (v + 3L));
            } else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
                out.write(0x0c);
                out.write((int) (v & 0xff));
            } else if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) {
                out.write(0x0d);
                writeU16LE((int) (v & 0xffff));
            } else if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                out.write(0x0e);
                writeInt32LE((int) v);
            } else {
                out.write(0x0f);
                writeInt64LE(v);
            }
        }

        private void writeBigInteger(BigInteger bi) {
            if (bi.bitLength() <= 63) {
                writeInteger(bi.longValueExact());
                return;
            }
            if (bi.bitLength() > 127) {
                throw new IllegalArgumentException("BigInteger exceeds signed 128-bit range");
            }
            out.write(0x10);
            byte[] be = bi.toByteArray();
            byte fill = bi.signum() < 0 ? (byte) 0xff : 0x00;
            byte[] le16 = new byte[16];
            Arrays.fill(le16, fill);
            for (int i = 0; i < be.length && i < 16; i++) {
                le16[i] = be[be.length - 1 - i];
            }
            out.write(le16, 0, 16);
        }

        private void writeString(String s) {
            Integer existing = stringIndices.get(s);
            if (existing != null) {
                int idx = existing;
                if (idx <= 15) {
                    out.write(0x13 + idx);
                } else if (idx <= 0xff) {
                    out.write(0x23);
                    out.write(idx);
                } else if (idx <= 0xffff) {
                    out.write(0x24);
                    writeU16LE(idx);
                } else {
                    out.write(0x25);
                    writeU48LE(idx);
                }
                return;
            }
            int nextIndex = stringIndices.size();
            stringIndices.put(s, nextIndex);
            if (isPureAscii(s)) {
                int len = s.length();
                writeCountedTag(0x26, 0x36, 0x37, len);
                for (int i = 0; i < len; i++) {
                    out.write(s.charAt(i));
                }
            } else {
                int codeUnits = s.length();
                if (codeUnits <= 0xff) {
                    out.write(0x38);
                    out.write(codeUnits);
                } else {
                    out.write(0x39);
                    writeU48LE(codeUnits);
                }
                for (int i = 0; i < codeUnits; i++) {
                    char ch = s.charAt(i);
                    out.write(ch & 0xff);
                    out.write((ch >>> 8) & 0xff);
                }
            }
        }

        private void writeData(byte[] bytes) {
            if (bytes.length <= 0xff) {
                out.write(0x3a);
                out.write(bytes.length);
            } else {
                out.write(0x3b);
                writeU48LE(bytes.length);
            }
            out.write(bytes, 0, bytes.length);
        }

        private void writeCountedTag(int base0To15, int tagU8, int tagU48, int count) {
            if (count <= 15) {
                out.write(base0To15 + count);
            } else if (count <= 0xff) {
                out.write(tagU8);
                out.write(count);
            } else {
                out.write(tagU48);
                writeU48LE(count);
            }
        }

        private void writeU16LE(int v) {
            out.write(v & 0xff);
            out.write((v >>> 8) & 0xff);
        }

        private void writeInt32LE(int v) {
            out.write(v & 0xff);
            out.write((v >>> 8) & 0xff);
            out.write((v >>> 16) & 0xff);
            out.write((v >>> 24) & 0xff);
        }

        private void writeInt64LE(long v) {
            for (int shift = 0; shift < 64; shift += 8) {
                out.write((int) ((v >>> shift) & 0xff));
            }
        }

        private void writeU48LE(long v) {
            for (int shift = 0; shift < 48; shift += 8) {
                out.write((int) ((v >>> shift) & 0xff));
            }
        }
    }

    // --- Raw PizBuf Decoder ---

    private static final class Decoder {
        private final byte[] raw;
        private int pos;
        private int nodes;
        private final List<String> stringTable = new ArrayList<>();

        Decoder(byte[] raw) {
            this.raw = raw;
        }

        int remaining() {
            return raw.length - pos;
        }

        Object readValue(int depth) {
            if (depth > MAX_DEPTH || ++nodes > MAX_NODES) {
                throw new IllegalArgumentException("PizBuf decode depth or node limit exceeded");
            }
            int tag = readU8();
            if (tag == 0x00) {
                return Boolean.FALSE;
            }
            if (tag == 0x01) {
                return Boolean.TRUE;
            }
            if (tag >= 0x02 && tag <= 0x0b) {
                return Long.valueOf(tag - 3);
            }
            if (tag == 0x0c) {
                // Sign-extended int8
                return Long.valueOf((byte) readU8());
            }
            if (tag == 0x0d) {
                // Sign-extended int16 LE
                return Long.valueOf((short) readU16LE());
            }
            if (tag == 0x0e) {
                return Long.valueOf(readInt32LE());
            }
            if (tag == 0x0f) {
                return Long.valueOf(readInt64LE());
            }
            if (tag == 0x10) {
                long lo = readInt64LE();
                long hi = readInt64LE();
                if ((hi == 0L && lo >= 0L) || (hi == -1L && lo < 0L)) {
                    return Long.valueOf(lo);
                }
                byte[] be = new byte[16];
                for (int i = 0; i < 8; i++) {
                    be[i] = (byte) ((hi >>> (56 - i * 8)) & 0xff);
                    be[8 + i] = (byte) ((lo >>> (56 - i * 8)) & 0xff);
                }
                return new BigInteger(be);
            }
            if (tag == 0x11) {
                float fv = Float.intBitsToFloat(readInt32LE());
                return Double.valueOf(fv);
            }
            if (tag == 0x12) {
                return Double.valueOf(Double.longBitsToDouble(readInt64LE()));
            }
            if (tag >= 0x13 && tag <= 0x22) {
                return resolveStringRef(tag - 0x13);
            }
            if (tag == 0x23) {
                return resolveStringRef(readU8());
            }
            if (tag == 0x24) {
                return resolveStringRef(readU16LE());
            }
            if (tag == 0x25) {
                return resolveStringRef(readBoundedCountU48());
            }
            if (tag >= 0x26 && tag <= 0x35) {
                return readInlineAscii(tag - 0x26);
            }
            if (tag == 0x36) {
                return readInlineAscii(readU8());
            }
            if (tag == 0x37) {
                return readInlineAscii(readBoundedCountU48());
            }
            if (tag == 0x38) {
                return readInlineUtf16Le(readU8());
            }
            if (tag == 0x39) {
                return readInlineUtf16Le(readBoundedCountU48());
            }
            if (tag == 0x3a) {
                return readBytes(readU8());
            }
            if (tag == 0x3b) {
                return readBytes(readBoundedCountU48());
            }
            if (tag >= 0x3c && tag <= 0x4b) {
                return readArray(tag - 0x3c, depth);
            }
            if (tag == 0x4c) {
                return readArray(readU8(), depth);
            }
            if (tag == 0x4d) {
                return readArray(readBoundedCountU48(), depth);
            }
            if (tag >= 0x4e && tag <= 0x5d) {
                return readDictionary(tag - 0x4e, depth);
            }
            if (tag == 0x5e) {
                return readDictionary(readU8(), depth);
            }
            if (tag == 0x5f) {
                return readDictionary(readBoundedCountU48(), depth);
            }
            if (tag == 0x60) {
                double cfSeconds = Double.longBitsToDouble(readInt64LE());
                if (!Double.isFinite(cfSeconds)) {
                    throw new IllegalArgumentException("Non-finite PizBuf NSDate");
                }
                double unixMsDouble = (cfSeconds + APPLE_EPOCH_OFFSET_SECONDS) * 1000.0;
                if (!Double.isFinite(unixMsDouble) || unixMsDouble < 0.0 || unixMsDouble > (double) MAX_EPOCH_MS) {
                    throw new IllegalArgumentException("PizBuf NSDate outside valid range");
                }
                return new DateValue(Math.round(unixMsDouble));
            }
            throw new IllegalArgumentException("Unsupported PizBuf tag: 0x" + Integer.toHexString(tag));
        }

        private String resolveStringRef(int idx) {
            if (idx < 0 || idx >= stringTable.size()) {
                throw new IllegalArgumentException("PizBuf string backreference out of range");
            }
            return stringTable.get(idx);
        }

        private String readInlineAscii(int len) {
            if (len < 0 || len > remaining()) {
                throw new IllegalArgumentException("Truncated PizBuf ASCII string");
            }
            for (int i = 0; i < len; i++) {
                if ((raw[pos + i] & 0x80) != 0) {
                    throw new IllegalArgumentException("Non-ASCII byte in PizBuf ASCII string");
                }
            }
            String value = new String(raw, pos, len, StandardCharsets.US_ASCII);
            pos += len;
            stringTable.add(value);
            return value;
        }

        private String readInlineUtf16Le(int codeUnits) {
            // Bounds check BEFORE multiplying by 2 to avoid integer overflow!
            if (codeUnits < 0 || codeUnits > remaining() / 2) {
                throw new IllegalArgumentException("Truncated PizBuf UTF-16LE string");
            }
            int byteLen = codeUnits * 2;
            try {
                CharBuffer chars = StandardCharsets.UTF_16LE.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw, pos, byteLen));
                pos += byteLen;
                String value = chars.toString();
                stringTable.add(value);
                return value;
            } catch (CharacterCodingException invalidUtf16) {
                throw new IllegalArgumentException("Malformed PizBuf UTF-16LE string", invalidUtf16);
            }
        }

        private byte[] readBytes(int len) {
            if (len < 0 || len > remaining()) {
                throw new IllegalArgumentException("Truncated PizBuf NSData");
            }
            byte[] copy = Arrays.copyOfRange(raw, pos, pos + len);
            pos += len;
            return copy;
        }

        private List<Object> readArray(int count, int depth) {
            if (count < 0 || count > MAX_NODES - nodes) {
                throw new IllegalArgumentException("PizBuf array count exceeds limit");
            }
            List<Object> list = new ArrayList<>(Math.min(count, 64));
            boolean ok = false;
            try {
                for (int i = 0; i < count; i++) {
                    list.add(readValue(depth + 1));
                }
                ok = true;
                return Collections.unmodifiableList(list);
            } finally {
                if (!ok) {
                    wipeDecoded(list);
                }
            }
        }

        private Map<String, Object> readDictionary(int count, int depth) {
            if (count < 0 || count > MAX_NODES - nodes) {
                throw new IllegalArgumentException("PizBuf dictionary count exceeds limit");
            }
            List<String> keys = new ArrayList<>(Math.min(count, 64));
            Map<String, Object> map = new LinkedHashMap<>(Math.min(count * 2, 128));
            boolean ok = false;
            try {
                for (int i = 0; i < count; i++) {
                    Object k = readValue(depth + 1);
                    if (!(k instanceof String key)) {
                        wipeDecoded(k);
                        throw new IllegalArgumentException("PizBuf dictionary key is not a string");
                    }
                    keys.add(key);
                }
                for (int i = 0; i < count; i++) {
                    Object v = readValue(depth + 1);
                    Object previous = map.put(keys.get(i), v);
                    if (previous != null) {
                        wipeDecoded(previous);
                    }
                }
                ok = true;
                return Collections.unmodifiableMap(map);
            } finally {
                if (!ok) {
                    wipeDecoded(map);
                }
            }
        }

        private int readU8() {
            if (remaining() < 1) {
                throw new IllegalArgumentException("Unexpected EOF in PizBuf");
            }
            return raw[pos++] & 0xff;
        }

        private int readU16LE() {
            if (remaining() < 2) {
                throw new IllegalArgumentException("Unexpected EOF reading u16 in PizBuf");
            }
            int v = (raw[pos] & 0xff) | ((raw[pos + 1] & 0xff) << 8);
            pos += 2;
            return v;
        }

        private int readInt32LE() {
            if (remaining() < 4) {
                throw new IllegalArgumentException("Unexpected EOF reading int32 in PizBuf");
            }
            int v = (raw[pos] & 0xff)
                    | ((raw[pos + 1] & 0xff) << 8)
                    | ((raw[pos + 2] & 0xff) << 16)
                    | ((raw[pos + 3] & 0xff) << 24);
            pos += 4;
            return v;
        }

        private long readInt64LE() {
            if (remaining() < 8) {
                throw new IllegalArgumentException("Unexpected EOF reading int64 in PizBuf");
            }
            long v = 0L;
            for (int i = 0; i < 8; i++) {
                v |= ((long) (raw[pos + i] & 0xff)) << (i * 8);
            }
            pos += 8;
            return v;
        }

        private int readBoundedCountU48() {
            if (remaining() < 6) {
                throw new IllegalArgumentException("Unexpected EOF reading u48 in PizBuf");
            }
            long v = 0L;
            for (int i = 0; i < 6; i++) {
                v |= ((long) (raw[pos + i] & 0xff)) << (i * 8);
            }
            pos += 6;
            if (v < 0L || v > MAX_DECOMPRESSED_BYTES) {
                throw new IllegalArgumentException("PizBuf u48 count out of bounds");
            }
            return (int) v;
        }
    }

    // --- JSON <-> PizBuf Conversion ---

    private static Object fromJsonObject(Object node, int depth, boolean rootDict) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("JSON nesting exceeds PizBuf limit");
        }
        if (node == null) {
            throw new IllegalArgumentException("Null values are not allowed in Apple property lists");
        }
        if (node instanceof Boolean || node instanceof Long || node instanceof String) {
            return node;
        }
        if (node instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Non-finite number in JSON");
            }
            return d;
        }
        if (node instanceof List<?> list) {
            List<Object> converted = new ArrayList<>(list.size());
            boolean ok = false;
            try {
                for (Object item : list) {
                    converted.add(fromJsonObject(item, depth + 1, false));
                }
                ok = true;
                return converted;
            } finally {
                if (!ok) {
                    wipeDecoded(converted);
                }
            }
        }
        if (node instanceof Map<?, ?> map) {
            if (!rootDict && map.size() == 2 && map.containsKey(SENTINEL_TYPE_KEY)) {
                Object typeObj = map.get(SENTINEL_TYPE_KEY);
                if (SENTINEL_TYPE_DATA.equals(typeObj) && map.containsKey(SENTINEL_DATA_B64_KEY)) {
                    Object b64Obj = map.get(SENTINEL_DATA_B64_KEY);
                    if (!(b64Obj instanceof String b64)) {
                        throw new IllegalArgumentException("Invalid $wcType data b64 field");
                    }
                    return decodeStrictBase64(b64);
                }
                if (SENTINEL_TYPE_DATE.equals(typeObj) && map.containsKey(SENTINEL_DATE_EPOCH_MS_KEY)) {
                    Object epochObj = map.get(SENTINEL_DATE_EPOCH_MS_KEY);
                    long epochMs = requireExactEpochMs(epochObj);
                    return new DateValue(epochMs);
                }
            }
            Map<String, Object> converted = new LinkedHashMap<>(map.size() * 2);
            boolean ok = false;
            try {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("JSON object key must be string");
                    }
                    converted.put(key, fromJsonObject(entry.getValue(), depth + 1, false));
                }
                ok = true;
                return converted;
            } finally {
                if (!ok) {
                    wipeDecoded(converted);
                }
            }
        }
        throw new IllegalArgumentException("Unsupported JSON value type");
    }

    private static long requireExactEpochMs(Object obj) {
        if (obj instanceof Long l) {
            if (l < 0L || l > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("epochMs out of range");
            }
            return l;
        }
        if (obj instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < 0.0 || d > (double) MAX_EPOCH_MS) {
                throw new IllegalArgumentException("epochMs is not a valid integer");
            }
            return (long) d.doubleValue();
        }
        throw new IllegalArgumentException("epochMs must be a number");
    }

    private static byte[] decodeStrictBase64(String b64) {
        if (b64.isEmpty()) {
            return new byte[0];
        }
        for (int i = 0; i < b64.length(); i++) {
            char c = b64.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '+' || c == '/' || c == '=';
            if (!ok) {
                throw new IllegalArgumentException("Invalid base64 character in $wcType data");
            }
        }
        return java.util.Base64.getDecoder().decode(b64);
    }

    private static void appendJsonValue(StringBuilder sb, Object value, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("PizBuf JSON conversion depth exceeded");
        }
        if (value == null) {
            throw new IllegalArgumentException("Null value cannot be represented in PizBuf JSON");
        }
        if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Long l) {
            sb.append(l.longValue());
        } else if (value instanceof Integer i) {
            sb.append(i.intValue());
        } else if (value instanceof BigInteger) {
            throw new IllegalArgumentException("128-bit integer exceeds JSON 64-bit integer range");
        } else if (value instanceof Double d) {
            double dv = d;
            if (!Double.isFinite(dv)) {
                throw new IllegalArgumentException("Non-finite floating-point value cannot be encoded in JSON");
            }
            sb.append(dv);
        } else if (value instanceof Float f) {
            float fv = f;
            if (!Float.isFinite(fv)) {
                throw new IllegalArgumentException("Non-finite float value cannot be encoded in JSON");
            }
            sb.append(fv);
        } else if (value instanceof String s) {
            appendJsonString(sb, s);
        } else if (value instanceof byte[] bytes) {
            sb.append("{\"$wcType\":\"data\",\"b64\":");
            appendJsonString(sb, java.util.Base64.getEncoder().encodeToString(bytes));
            sb.append('}');
        } else if (value instanceof DateValue date) {
            sb.append("{\"$wcType\":\"date\",\"epochMs\":").append(date.epochMs()).append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendJsonValue(sb, list.get(i), depth + 1);
            }
            sb.append(']');
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("PizBuf dictionary key is not string");
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendJsonString(sb, key);
                sb.append(':');
                appendJsonValue(sb, entry.getValue(), depth + 1);
            }
            sb.append('}');
        } else {
            throw new IllegalArgumentException("Unsupported PizBuf value for JSON");
        }
    }

    static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append("\\u00");
                        sb.append(hexDigit((c >>> 4) & 0x0f));
                        sb.append(hexDigit(c & 0x0f));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static char hexDigit(int nibble) {
        return (char) (nibble < 10 ? ('0' + nibble) : ('a' + nibble - 10));
    }

    private static boolean isPureAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Exact integer-preserving bounded JSON parser (preserves 64-bit {@code Long} vs {@code Double}). */
    private static final class ExactJsonParser {
        private final String src;
        private final int maxNodes;
        private int offset;
        private int nodes;

        private ExactJsonParser(String src, int maxNodes) {
            this.src = src;
            this.maxNodes = maxNodes;
        }

        static Object parse(byte[] utf8, int maxBytes, int maxNodes) {
            if (utf8 == null || utf8.length == 0 || utf8.length > maxBytes) {
                throw new IllegalArgumentException("Invalid JSON bytes");
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(utf8))
                        .toString();
                ExactJsonParser p = new ExactJsonParser(text, maxNodes);
                Object root = p.value(0);
                p.space();
                if (p.offset != text.length()) {
                    throw new IllegalArgumentException("Trailing JSON characters");
                }
                return root;
            } catch (CharacterCodingException badUtf8) {
                throw new IllegalArgumentException("Invalid UTF-8 JSON", badUtf8);
            }
        }

        private Object value(int depth) {
            if (depth > MAX_DEPTH || ++nodes > maxNodes) {
                throw new IllegalArgumentException("JSON depth or node limit exceeded");
            }
            space();
            if (offset >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char next = src.charAt(offset);
            if (next == '"') {
                return string();
            }
            if (next == '{') {
                offset++;
                Map<String, Object> map = new LinkedHashMap<>();
                space();
                if (take('}')) {
                    return map;
                }
                while (true) {
                    space();
                    if (offset >= src.length() || src.charAt(offset) != '"') {
                        throw new IllegalArgumentException("Expected JSON object key");
                    }
                    String key = string();
                    if (map.containsKey(key)) {
                        throw new IllegalArgumentException("Duplicate JSON key");
                    }
                    space();
                    require(':');
                    map.put(key, value(depth + 1));
                    space();
                    if (take('}')) {
                        return map;
                    }
                    require(',');
                }
            }
            if (next == '[') {
                offset++;
                List<Object> list = new ArrayList<>();
                space();
                if (take(']')) {
                    return list;
                }
                while (true) {
                    list.add(value(depth + 1));
                    space();
                    if (take(']')) {
                        return list;
                    }
                    require(',');
                }
            }
            if (src.startsWith("true", offset)) {
                offset += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", offset)) {
                offset += 5;
                return Boolean.FALSE;
            }
            if (src.startsWith("null", offset)) {
                offset += 4;
                return null;
            }
            return number();
        }

        private Object number() {
            int start = offset;
            boolean floating = false;
            take('-');
            if (!take('0')) {
                digits();
            }
            if (take('.')) {
                floating = true;
                digits();
            }
            if (take('e') || take('E')) {
                floating = true;
                if (!take('+')) {
                    take('-');
                }
                digits();
            }
            if (offset == start) {
                throw new IllegalArgumentException("Invalid JSON number");
            }
            String token = src.substring(start, offset);
            if (!floating) {
                try {
                    return Long.valueOf(Long.parseLong(token));
                } catch (NumberFormatException tooBigForLong) {
                    // Fall through to double if out of signed int64 range.
                }
            }
            try {
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) {
                    throw new IllegalArgumentException("Non-finite JSON number");
                }
                return Double.valueOf(d);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Malformed JSON number", invalid);
            }
        }

        private String string() {
            require('"');
            StringBuilder result = new StringBuilder();
            while (offset < src.length()) {
                char next = src.charAt(offset++);
                if (next == '"') {
                    for (int i = 0; i < result.length(); i++) {
                        char unit = result.charAt(i);
                        if (Character.isHighSurrogate(unit)) {
                            if (++i >= result.length() || !Character.isLowSurrogate(result.charAt(i))) {
                                throw new IllegalArgumentException("Unpaired high surrogate in JSON string");
                            }
                        } else if (Character.isLowSurrogate(unit)) {
                            throw new IllegalArgumentException("Unpaired low surrogate in JSON string");
                        }
                    }
                    return result.toString();
                }
                if (next < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char in JSON string");
                }
                if (next == '\\') {
                    if (offset >= src.length()) {
                        throw new IllegalArgumentException("Truncated JSON escape");
                    }
                    char esc = src.charAt(offset++);
                    switch (esc) {
                        case '"', '\\', '/' -> result.append(esc);
                        case 'b' -> result.append('\b');
                        case 'f' -> result.append('\f');
                        case 'n' -> result.append('\n');
                        case 'r' -> result.append('\r');
                        case 't' -> result.append('\t');
                        case 'u' -> {
                            int unit = 0;
                            for (int i = 0; i < 4; i++) {
                                if (offset >= src.length()) {
                                    throw new IllegalArgumentException("Truncated JSON unicode escape");
                                }
                                int d = Character.digit(src.charAt(offset++), 16);
                                if (d < 0) {
                                    throw new IllegalArgumentException("Invalid JSON unicode escape");
                                }
                                unit = (unit << 4) | d;
                            }
                            result.append((char) unit);
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON escape");
                    }
                } else {
                    result.append(next);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private void digits() {
            int start = offset;
            while (offset < src.length() && src.charAt(offset) >= '0' && src.charAt(offset) <= '9') {
                offset++;
            }
            if (offset == start) {
                throw new IllegalArgumentException("Expected digits in JSON number");
            }
        }

        private void space() {
            while (offset < src.length()) {
                char c = src.charAt(offset);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    offset++;
                } else {
                    break;
                }
            }
        }

        private boolean take(char expected) {
            if (offset < src.length() && src.charAt(offset) == expected) {
                offset++;
                return true;
            }
            return false;
        }

        private void require(char expected) {
            if (!take(expected)) {
                throw new IllegalArgumentException("Expected '" + expected + "' in JSON");
            }
        }
    }
}
