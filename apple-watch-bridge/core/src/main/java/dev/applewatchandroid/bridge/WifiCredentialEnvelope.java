package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Plaintext container serialized inside Android Keystore AES-GCM storage for
 * user-supplied Wi-Fi credentials. Never logged or written unencrypted.
 */
final class WifiCredentialEnvelope {
    private static final byte[] MAGIC_V1 = new byte[]{'A', 'W', 'W', '1'};
    private static final byte[] MAGIC_V2 = new byte[]{'A', 'W', 'W', '2'};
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
            byte[] out = new byte[MAGIC_V1.length + 1 + ssidBytes.length + 1 + passBytes.length];
            System.arraycopy(MAGIC_V1, 0, out, 0, MAGIC_V1.length);
            int offset = MAGIC_V1.length;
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

    static byte[] encode(String ssid, String password, WifiNetworkSyncCodec.SecurityMode security, boolean hidden) {
        if (security == null) throw new IllegalArgumentException("Missing Wi-Fi security mode");
        byte[] probe = WifiNetworkSyncCodec.add(ssid, password, security, hidden);
        Arrays.fill(probe, (byte) 0);
        byte[] ssidBytes = ssid.getBytes(StandardCharsets.UTF_8);
        byte[] passBytes = password.getBytes(StandardCharsets.UTF_8);
        try {
            int flags = (security.ordinal() & 0x03) | (hidden ? 0x04 : 0);
            byte[] out = new byte[MAGIC_V2.length + 1 + 1 + ssidBytes.length + 1 + passBytes.length];
            System.arraycopy(MAGIC_V2, 0, out, 0, MAGIC_V2.length);
            int offset = MAGIC_V2.length;
            out[offset++] = (byte) flags;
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
        return WifiNetworkSyncCodec.add(parsed.ssid, parsed.password, parsed.security, parsed.hidden);
    }

    static String extractSsid(byte[] plaintext) {
        return parse(plaintext, false).ssid;
    }

    static WifiNetworkSyncCodec.SecurityMode extractSecurity(byte[] plaintext) {
        return parse(plaintext, false).security;
    }

    static boolean extractHidden(byte[] plaintext) {
        return parse(plaintext, false).hidden;
    }

    private static boolean matchesMagic(byte[] plaintext, byte[] magic) {
        int diff = 0;
        for (int i = 0; i < magic.length; i++) {
            diff |= plaintext[i] ^ magic[i];
        }
        return diff == 0;
    }

    private static Parsed parse(byte[] plaintext, boolean includePassword) {
        if (plaintext == null || plaintext.length < MAGIC_V1.length + 2 || plaintext.length > MAX_CONTAINER_BYTES) {
            throw new IllegalArgumentException("Invalid Wi-Fi credential envelope size");
        }
        boolean v1 = matchesMagic(plaintext, MAGIC_V1);
        boolean v2 = !v1 && matchesMagic(plaintext, MAGIC_V2);
        if (!v1 && !v2) {
            throw new IllegalArgumentException("Invalid Wi-Fi credential envelope magic");
        }
        int offset = MAGIC_V1.length;
        WifiNetworkSyncCodec.SecurityMode security = WifiNetworkSyncCodec.SecurityMode.WPA2_PSK;
        boolean hidden = false;
        if (v2) {
            if (plaintext.length < MAGIC_V2.length + 3) {
                throw new IllegalArgumentException("Invalid Wi-Fi credential envelope size");
            }
            int flags = plaintext[offset++] & 0xFF;
            if ((flags & ~0x07) != 0) {
                throw new IllegalArgumentException("Invalid Wi-Fi credential envelope flags");
            }
            int secOrdinal = flags & 0x03;
            WifiNetworkSyncCodec.SecurityMode[] modes = WifiNetworkSyncCodec.SecurityMode.values();
            if (secOrdinal >= modes.length) {
                throw new IllegalArgumentException("Invalid Wi-Fi security mode ordinal");
            }
            security = modes[secOrdinal];
            hidden = (flags & 0x04) != 0;
        }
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
        return new Parsed(ssid, password, security, hidden);
    }

    private static final class Parsed {
        final String ssid;
        final String password;
        final WifiNetworkSyncCodec.SecurityMode security;
        final boolean hidden;

        Parsed(String ssid, String password, WifiNetworkSyncCodec.SecurityMode security, boolean hidden) {
            this.ssid = ssid;
            this.password = password;
            this.security = security;
            this.hidden = hidden;
        }
    }
}
