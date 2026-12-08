package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Plaintext container serialized inside Android Keystore AES-GCM storage for
 * user-supplied Wi-Fi credentials. Never logged or written unencrypted.
 */
final class WifiCredentialEnvelope {
    private static final byte[] MAGIC = new byte[]{'A', 'W', 'W', '1'};
    static final int MAX_CONTAINER_BYTES = 512;
    private static final int MAX_SSID_BYTES = 32;
    private static final int MIN_PASSWORD_BYTES = 8;
    private static final int MAX_PASSWORD_BYTES = 63;

    private WifiCredentialEnvelope() { }

    static byte[] encode(String ssid, String password) {
        byte[] probe = WifiNetworkSyncCodec.addWpa2(ssid, password);
        Arrays.fill(probe, (byte) 0);
        byte[] ssidBytes = ssid.getBytes(StandardCharsets.UTF_8);
        byte[] passBytes = password.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] out = new byte[MAGIC.length + 1 + ssidBytes.length + 1 + passBytes.length];
            System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
            int offset = MAGIC.length;
            out[offset++] = (byte) ssidBytes.length;
            System.arraycopy(ssidBytes, 0, out, offset, ssidBytes.length);
            offset += ssidBytes.length;
            out[offset++] = (byte) passBytes.length;
            System.arraycopy(passBytes, 0, out, offset, passBytes.length);
            return out;
        } finally {
            Arrays.fill(ssidBytes, (byte) 0);
            Arrays.fill(passBytes, (byte) 0);
        }
    }

    static byte[] decodeToArchive(byte[] plaintext) {
        Parsed parsed = parse(plaintext, true);
        return WifiNetworkSyncCodec.addWpa2(parsed.ssid, parsed.password);
    }

    static String extractSsid(byte[] plaintext) {
        return parse(plaintext, false).ssid;
    }

    private static Parsed parse(byte[] plaintext, boolean includePassword) {
        if (plaintext == null || plaintext.length < MAGIC.length + 2 || plaintext.length > MAX_CONTAINER_BYTES) {
            throw new IllegalArgumentException("Invalid Wi-Fi credential envelope size");
        }
        int diff = 0;
        for (int i = 0; i < MAGIC.length; i++) {
            diff |= plaintext[i] ^ MAGIC[i];
        }
        if (diff != 0) {
            throw new IllegalArgumentException("Invalid Wi-Fi credential envelope magic");
        }
        int offset = MAGIC.length;
        int ssidLen = plaintext[offset++] & 0xFF;
        if (ssidLen < 1 || ssidLen > MAX_SSID_BYTES || offset + ssidLen >= plaintext.length) {
            throw new IllegalArgumentException("Invalid Wi-Fi SSID length");
        }
        String ssid = new String(plaintext, offset, ssidLen, StandardCharsets.UTF_8);
        offset += ssidLen;
        int passLen = plaintext[offset++] & 0xFF;
        if (passLen < MIN_PASSWORD_BYTES || passLen > MAX_PASSWORD_BYTES || offset + passLen != plaintext.length) {
            throw new IllegalArgumentException("Invalid Wi-Fi password length");
        }
        String password = includePassword
                ? new String(plaintext, offset, passLen, StandardCharsets.UTF_8)
                : null;
        return new Parsed(ssid, password);
    }

    private static final class Parsed {
        final String ssid;
        final String password;

        Parsed(String ssid, String password) {
            this.ssid = ssid;
            this.password = password;
        }
    }
}
