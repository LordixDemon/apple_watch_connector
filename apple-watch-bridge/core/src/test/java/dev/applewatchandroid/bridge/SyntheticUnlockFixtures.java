package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.math.ec.rfc7748.X25519;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

/** Generates both sides of test-only exchanges from fresh random inputs. */
final class SyntheticUnlockFixtures {
    static final long CREDENTIAL_TIME = 1_912_345_678_901L;
    static final double CREDENTIAL_SECONDS = 934_038_478.901;
    private static final SecureRandom RANDOM = new SecureRandom();

    private SyntheticUnlockFixtures() { }

    static Map<String, byte[]> pairing(boolean initiator) {
        return transcript(initiator, false);
    }

    static Map<String, byte[]> authentication() {
        return transcript(false, true);
    }

    private static Map<String, byte[]> transcript(boolean initiator, boolean authentication) {
        byte[] initiatorSeed = randomBytes(32), responderSeed = randomBytes(32);
        byte[] initiatorPrivate = randomBytes(32), responderPrivate = randomBytes(32);
        byte[] initiatorPublic = new byte[32], responderPublic = new byte[32];
        X25519.scalarMultBase(initiatorPrivate, 0, initiatorPublic, 0);
        X25519.scalarMultBase(responderPrivate, 0, responderPublic, 0);

        byte[] peerPublic = new byte[32];
        Ed25519.generatePublicKey(initiator ? responderSeed : initiatorSeed, 0, peerPublic, 0);
        byte[] peerRecord = NativeAutoUnlockKeyCodec.unsignedRecord(randomBytes(32), 10, peerPublic);
        byte[] shared = new byte[32], secret = randomBytes(32), previousSecret = randomBytes(32);
        if (!X25519.calculateAgreement(initiatorPrivate, 0, responderPublic, 0, shared, 0)) {
            throw new AssertionError("Synthetic X25519 key agreement failed");
        }
        try {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(shared);
            byte[] first = join(new byte[]{0x30, 0x22, (byte) 0x80, 32}, initiatorPublic);
            byte[] response = join(new byte[]{0x30, (byte) 0x81, (byte) 0x86, (byte) 0x80, 32}, responderPublic,
                    new byte[]{(byte) 0x81, 64}, stsEncrypt(key, 0, sign(responderSeed, responderPublic, initiatorPublic)),
                    new byte[]{(byte) 0x82, 32}, stsEncrypt(key, 1, secret));
            byte[] finalSignature = stsEncrypt(key, 2, sign(initiatorSeed, initiatorPublic, responderPublic));
            byte[] finish = authentication
                    ? join(new byte[]{0x30, 0x64, (byte) 0x81, 64}, finalSignature,
                            new byte[]{(byte) 0x82, 32}, stsEncrypt(key, 3, previousSecret))
                    : join(new byte[]{0x30, 0x42, (byte) 0x81, 64}, finalSignature);
            return Map.of("signingSeed", initiator ? initiatorSeed : responderSeed,
                    "ephemeralPrivate", initiator ? initiatorPrivate : responderPrivate,
                    "peerRecord", peerRecord, "firstPacket", first, "response", response, "finalPacket", finish,
                    "secret", secret, "previousSecret", previousSecret,
                    "sessionToken", hkdf("HmacSHA256", key, new byte[32], ascii("session token\0"), 64));
        } catch (GeneralSecurityException exception) {
            throw new AssertionError("Could not generate synthetic STS transcript", exception);
        }
    }

    private static byte[] sign(byte[] seed, byte[] first, byte[] second) {
        byte[] message = join(first, second), signature = new byte[64];
        Ed25519.sign(seed, 0, message, 0, message.length, signature, 0);
        return signature;
    }

    private static byte[] stsEncrypt(byte[] key, int counter, byte[] data) throws GeneralSecurityException {
        byte[] nonce = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(counter).put(ascii("STS-NEGOTIAT")).array();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return Arrays.copyOf(cipher.doFinal(data), data.length);
    }

    record Nearby(UUID session, UUID sender, byte[] token, byte[] nonce, byte[] payload, byte[] plaintext, byte[] wire) { }

    static Nearby nearby(int version) {
        UUID session = UUID.randomUUID(), sender = UUID.randomUUID();
        byte[] token = randomBytes(64), nonce = randomBytes(12);
        byte[] timestamp = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(CREDENTIAL_SECONDS).array();
        byte[] payload = join(new byte[]{8, (byte) version, 18, 0, 24, 0, 48, 0, 73}, timestamp, new byte[]{80, 0, 88, 0});
        byte[] plaintext = join(envelope(session, 301, payload), new AppleKeychainWire().data(5, uuidBytes(sender)).bytes());
        return new Nearby(session, sender, token, nonce, payload, plaintext, bluetoothWire(plaintext, token, nonce));
    }

    static byte[] envelope(UUID session, int type, byte[] payload) {
        return new AppleKeychainWire().number(1, 1).data(2, uuidBytes(session)).data(3, payload).number(4, type).bytes();
    }

    static byte[] bluetoothWire(byte[] plaintext, byte[] token, byte[] nonce) {
        try {
            byte[] key = hkdf("HmacSHA512", token, ascii("AutoUnlockSalt\0"), ascii("AutoUnlockInfo\0"), 32);
            var cipher = Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "ChaCha20"), new IvParameterSpec(nonce));
            byte[] sealed = cipher.doFinal(plaintext);
            int tagStart = sealed.length - 16;
            return new AppleKeychainWire().number(1, 2).data(9, Arrays.copyOf(sealed, tagStart))
                    .data(10, Arrays.copyOfRange(sealed, tagStart, sealed.length)).data(11, nonce).bytes();
        } catch (GeneralSecurityException exception) {
            throw new AssertionError("Could not generate synthetic Bluetooth envelope", exception);
        }
    }

    private static byte[] hkdf(String algorithm, byte[] input, byte[] salt, byte[] info, int length)
            throws GeneralSecurityException {
        var mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(salt, algorithm));
        mac.init(new SecretKeySpec(mac.doFinal(input), algorithm));
        var output = new ByteArrayOutputStream();
        byte[] block = new byte[0];
        for (int index = 1; output.size() < length; index++) {
            mac.update(block);
            mac.update(info);
            block = mac.doFinal(new byte[]{(byte) index});
            output.writeBytes(block);
        }
        return Arrays.copyOf(output.toByteArray(), length);
    }

    static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static SecureRandom fixedRandom(byte[] bytes) {
        return new SecureRandom() {
            @Override public void nextBytes(byte[] target) {
                if (target.length != bytes.length) throw new AssertionError("Unexpected fixture input size");
                System.arraycopy(bytes, 0, target, 0, bytes.length);
            }
        };
    }

    private static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).array();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] join(byte[]... values) {
        var output = new ByteArrayOutputStream();
        for (byte[] value : values) output.writeBytes(value);
        return output.toByteArray();
    }
}
