package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.List;

/** Shared byte, hex, sequence, and wiping helpers for {@code :core} unit tests. */
final class BridgeTestBytes {

    private BridgeTestBytes() { }

    static byte[] hex(String value) {
        String normalized = value.replaceAll("\\s+", "");
        if ((normalized.length() & 1) != 0) {
            throw new IllegalArgumentException("Odd hex length: " + normalized.length());
        }
        byte[] output = new byte[normalized.length() / 2];
        for (int index = 0; index < output.length; index++) {
            output[index] = (byte) Integer.parseInt(
                    normalized.substring(index * 2, index * 2 + 2), 16);
        }
        return output;
    }

    static String toHex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = digits[value >>> 4];
            out[i * 2 + 1] = digits[value & 0x0f];
        }
        return new String(out);
    }

    static String toHexUpper(byte[] bytes) {
        char[] digits = "0123456789ABCDEF".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = digits[value >>> 4];
            out[i * 2 + 1] = digits[value & 0x0f];
        }
        return new String(out);
    }

    static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    static byte[] concat(List<byte[]> parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    static byte[] sequence(int first, int length) {
        byte[] out = new byte[length];
        for (int index = 0; index < length; index++) {
            out[index] = (byte) (first + index);
        }
        return out;
    }

    static byte[] repeated(int value, int length) {
        byte[] out = new byte[length];
        Arrays.fill(out, (byte) value);
        return out;
    }

    static byte[] uuidBytes(int first) {
        byte[] value = new byte[16];
        value[0] = (byte) first;
        for (int index = 1; index < value.length; index++) {
            value[index] = (byte) index;
        }
        return value;
    }

    static boolean allZero(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    static void wipe(byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }

    static void wipeAll(List<byte[]> values) {
        for (byte[] value : values) {
            wipe(value);
        }
        values.clear();
    }

    static void wipeAll(byte[]... values) {
        for (byte[] value : values) {
            wipe(value);
        }
    }
}
