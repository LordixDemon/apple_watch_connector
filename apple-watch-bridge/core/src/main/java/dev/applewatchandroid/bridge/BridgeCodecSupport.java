package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Shared JSON escaping, truncation, field-extraction, UUID, SHA-256, and control-character
 * validation helpers for M1–M6 bridge codecs. Strictly Android API 33 compatible.
 */
final class BridgeCodecSupport {
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;
    static final long MAX_SAFE_JSON_INT = 9_007_199_254_740_992L;

    private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();

    private BridgeCodecSupport() {
    }

    static long clampEpochMs(long ms) {
        return Math.max(0L, Math.min(ms, MAX_EPOCH_MS));
    }

    static void appendJsonString(StringBuilder out, String value) {
        appendJsonString(out, value, false);
    }

    static void appendJsonStringEscapingIsoControl(StringBuilder out, String value) {
        appendJsonString(out, value, true);
    }

    static void appendJsonString(StringBuilder out, String value, boolean escapeC1Controls) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || (escapeC1Controls && c >= 0x7F && c <= 0x9F)) {
                        out.append("\\u00");
                        out.append(LOWER_HEX[(c >>> 4) & 0x0f]);
                        out.append(LOWER_HEX[c & 0x0f]);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    static int jsonCharUtf8Bytes(char c) {
        if (c == '"' || c == '\\' || c == '\b' || c == '\f' || c == '\n' || c == '\r' || c == '\t') {
            return 2;
        }
        if (c < 0x20) {
            return 6;
        }
        if (c < 0x80) {
            return 1;
        }
        if (c < 0x800) {
            return 2;
        }
        return 3;
    }

    static String truncateCodePointsToJsonBytes(String text, int maxJsonBytes) {
        if (text == null || text.isEmpty() || maxJsonBytes <= 0) {
            return null;
        }
        StringBuilder out = new StringBuilder(Math.min(text.length(), maxJsonBytes));
        int usedBytes = 0;
        for (int i = 0; i < text.length(); ) {
            char c = text.charAt(i);
            int cpBytes;
            int step = 1;
            if (Character.isHighSurrogate(c)
                    && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                cpBytes = 4;
                step = 2;
            } else {
                cpBytes = jsonCharUtf8Bytes(c);
            }
            if (usedBytes + cpBytes > maxJsonBytes) {
                break;
            }
            out.append(c);
            if (step == 2) {
                out.append(text.charAt(i + 1));
            }
            usedBytes += cpBytes;
            i += step;
        }
        int end = out.length();
        while (end > 0 && AppSyncConduitCodec.isUnicodeTrimWhitespace(out.charAt(end - 1))) {
            end--;
        }
        return end > 0 ? out.substring(0, end) : null;
    }

    static Map<?, ?> requireObject(Object raw, String label) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected object field: " + label);
        }
        return map;
    }

    static void requireAllowedKeys(Map<?, ?> map, Set<String> allowed, String label) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw new IllegalArgumentException("Unexpected field in " + label);
            }
        }
    }

    static boolean hasControlChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) {
                return true;
            }
        }
        return false;
    }

    static void rejectIsoControl(String text, String fieldName) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                throw new IllegalArgumentException("Control character in field: " + fieldName);
            }
        }
    }

    static String requireString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Missing string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    static String optionalString(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Invalid optional string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    static String requireStrictString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text) || text.isEmpty()) {
            throw new IllegalArgumentException("Missing string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    static String optionalStrictString(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Invalid string field: " + key);
        }
        rejectIsoControl(text, key);
        return text;
    }

    static boolean requireBoolean(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Missing boolean field: " + key);
        }
        return flag;
    }

    static Boolean optionalBoolean(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Invalid optional boolean field: " + key);
        }
        return flag;
    }

    static long requireLong(Map<?, ?> map, String key) {
        Long value = optionalLong(map, key);
        if (value == null) {
            throw new IllegalArgumentException("Missing integer field: " + key);
        }
        return value;
    }

    static Long optionalLong(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (value instanceof Long l) {
            if (l < -MAX_SAFE_JSON_INT || l > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Integer out of safe JSON range: " + key);
            }
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || Math.rint(d) != d
                    || d < -(double) MAX_SAFE_JSON_INT || d > (double) MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid integer field: " + key);
            }
            return d.longValue();
        }
        throw new IllegalArgumentException("Invalid integer field: " + key);
    }

    static int requireInt(Map<?, ?> map, String key) {
        long value = requireLong(map, key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer out of range: " + key);
        }
        return (int) value;
    }

    static Integer optionalInt(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return requireInt(map, key);
    }

    static UUID requireLowercaseCanonicalUuid(Map<?, ?> map, String key) {
        String text = requireString(map, key);
        UUID parsed;
        try {
            parsed = UUID.fromString(text);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid UUID field: " + key, invalid);
        }
        if (!parsed.toString().equals(text)) {
            throw new IllegalArgumentException("Non-canonical UUID field: " + key);
        }
        return parsed;
    }

    static boolean isCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean isLowercaseCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static UUID parseCanonicalUuid(String value) {
        if (!isCanonicalUuid(value)) {
            throw new IllegalArgumentException("Invalid canonical UUID");
        }
        return UUID.fromString(value);
    }

    static boolean isLowercaseSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    static boolean isUppercaseIdentifier(String value, int maxLen) {
        if (value == null || value.isEmpty() || value.length() > maxLen) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    static UUID optionalLowercaseCanonicalUuid(Map<?, ?> map, String key) {
        String text = optionalString(map, key);
        if (text == null) {
            return null;
        }
        if (!isLowercaseCanonicalUuid(text)) {
            throw new IllegalArgumentException("Invalid UUID field: " + key);
        }
        return UUID.fromString(text);
    }

    static void appendNullableJsonString(StringBuilder out, String value) {
        if (value == null) {
            out.append("null");
        } else {
            appendJsonString(out, value);
        }
    }

    static byte[] encodeBoundedJsonUtf8(String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > maxBytes) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException(label + " exceeds maximum size");
        }
        return utf8;
    }

    static <T> T decodeJsonString(String json, int maxBytes, Function<byte[], T> decoder) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty JSON payload");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length > maxBytes) {
                throw new IllegalArgumentException("JSON payload exceeds maximum size");
            }
            return decoder.apply(utf8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static void requireValidEpochMs(long ms, String label) {
        if (ms < 0L || ms > MAX_EPOCH_MS) {
            throw new IllegalArgumentException("Invalid " + label);
        }
    }

    static UUID requireCanonicalUuidObject(Object raw, String label) {
        if (!(raw instanceof String text) || !isCanonicalUuid(text)) {
            throw new IllegalArgumentException("Invalid UUID field: " + label);
        }
        return UUID.fromString(text);
    }

    static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static void wipe(char[] chars) {
        if (chars != null) {
            Arrays.fill(chars, '\0');
        }
    }

    static void putNonEmptyBytesOrWipe(Map<String, Object> target, String key, byte[] value) {
        if (value != null && value.length > 0) {
            target.put(key, value);
        } else {
            wipe(value);
        }
    }
}
