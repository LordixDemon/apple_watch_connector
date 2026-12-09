package dev.applewatchandroid.bridge;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * Apple legacy MessageProtection v2 ({@code SecMPSignAndProtectMessage} /
 * {@code SecMPVerifyAndExposeMessage}) wire codec used by {@code IDSUTunControlChannel}
 * ({@code IDSMPPublicLegacyIdentity} / {@code IDSMPFullLegacyIdentity}) to encrypt and
 * authenticate watchOS 1–5 non-IPsec Bluetooth UTun control-channel frames.
 *
 * <p>Binary-verified layout against Apple's {@code MessageProtection.framework}:
 * <ol>
 *   <li>{@code context = [0x02] || canonicalPublicHash(sender) || canonicalPublicHash(recipient)} (65 bytes)</li>
 *   <li>{@code transformKey[0..10] = random(11)}, {@code transformKey[11..15] = HMAC-SHA256(transformKey[0..10], plaintext || context)[0..4]}</li>
 *   <li>{@code ctr = AES-128-CTR(key=transformKey, iv=00..0001, plaintext)}</li>
 *   <li>{@code transform = transformKey || ctr}, split at {@code N = min(transform.length, 116)}
 *       ({@code SecMPPIEncryptionSpace(RSA-1280) = 160 - 0x2c = 116}: 16-byte key + first 100 bytes of CTR ciphertext)</li>
 *   <li>{@code body = RSA-1280-OAEP-SHA1(recipientRsaPub, transform[0..N-1]) || transform[N..end]}</li>
 *   <li>{@code signature = SHA1withECDSA(senderEcPriv, body)}</li>
 *   <li>Wire frame payload: {@code [0x02][u16BE body.length][body][u8 signature.length][signature]}</li>
 * </ol>
 * </p>
 */
public final class IdsSecMpV2Codec {
    public static final int VERSION = 0x02;
    static final int RSA_MODULUS_BITS = 1280;
    static final int RSA_BLOCK_LENGTH = 160;
    /** Exact {@code SecMPPIEncryptionSpace} / {@code SecMPFIEncryptionSpace} for RSA-1280: {@code 160 - 0x2c = 116}. */
    static final int ENCRYPTION_SPACE = 116;
    static final int TRANSFORM_KEY_LENGTH = 16;
    static final int MAX_PLAINTEXT_LENGTH = 64 * 1024;
    private static final int MIN_SIGNATURE_LENGTH = 8;
    private static final int MAX_SIGNATURE_LENGTH = 80;
    private static final int MIN_CAPSULE_LENGTH = 1 + 2 + RSA_BLOCK_LENGTH + 1 + MIN_SIGNATURE_LENGTH;
    private static final BouncyCastleProvider PROVIDER = new BouncyCastleProvider();

    private IdsSecMpV2Codec() {
    }

    /**
     * Structural check distinguishing a {@code SecMP v2} capsule (byte 0 = {@code 0x02}) from a
     * plaintext {@code UTCMType_SetupChannel (0x02)} payload.
     */
    public static boolean looksLikeCapsule(byte[] payload) {
        if (payload == null || payload.length < MIN_CAPSULE_LENGTH) {
            return false;
        }
        if ((payload[0] & 0xFF) != VERSION) {
            return false;
        }
        int bodyLen = ((payload[1] & 0xFF) << 8) | (payload[2] & 0xFF);
        if (bodyLen < RSA_BLOCK_LENGTH || 3 + bodyLen >= payload.length) {
            return false;
        }
        int sigLen = payload[3 + bodyLen] & 0xFF;
        if (sigLen < MIN_SIGNATURE_LENGTH
                || sigLen > MAX_SIGNATURE_LENGTH
                || 4 + bodyLen + sigLen != payload.length) {
            return false;
        }
        // ECDSA DER signature always begins with ASN.1 SEQUENCE (0x30).
        return (payload[4 + bodyLen] & 0xFF) == 0x30;
    }

    static byte[] encrypt(
            byte[] plaintext,
            PrivateKey senderSigningKey,
            PublicKey recipientEncryptionKey,
            byte[] senderCanonicalHash,
            byte[] recipientCanonicalHash,
            SecureRandom random) throws GeneralSecurityException {
        if (plaintext == null
                || plaintext.length == 0
                || plaintext.length > MAX_PLAINTEXT_LENGTH
                || senderSigningKey == null
                || !(recipientEncryptionKey instanceof RSAPublicKey rsa)
                || rsa.getModulus().bitLength() != RSA_MODULUS_BITS
                || senderCanonicalHash == null
                || senderCanonicalHash.length != 32
                || recipientCanonicalHash == null
                || recipientCanonicalHash.length != 32
                || random == null) {
            throw new GeneralSecurityException("Invalid SecMP v2 encryption arguments");
        }
        byte[] transformKey = new byte[TRANSFORM_KEY_LENGTH];
        byte[] context = new byte[65];
        byte[] tag = null;
        byte[] ct = null;
        byte[] transform = null;
        byte[] head = null;
        byte[] rsaBlock = null;
        byte[] body = null;
        byte[] signature = null;
        try {
            random.nextBytes(transformKey);
            context[0] = (byte) VERSION;
            System.arraycopy(senderCanonicalHash, 0, context, 1, 32);
            System.arraycopy(recipientCanonicalHash, 0, context, 33, 32);

            Mac mac = Mac.getInstance("HmacSHA256", PROVIDER);
            mac.init(new SecretKeySpec(transformKey, 0, 11, "HmacSHA256"));
            mac.update(plaintext);
            tag = mac.doFinal(context);
            System.arraycopy(tag, 0, transformKey, 11, 5);

            byte[] iv = new byte[16];
            iv[15] = 1;
            Cipher ctr = Cipher.getInstance("AES/CTR/NoPadding", PROVIDER);
            ctr.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(transformKey, "AES"), new IvParameterSpec(iv));
            ct = ctr.doFinal(plaintext);

            transform = new byte[TRANSFORM_KEY_LENGTH + ct.length];
            System.arraycopy(transformKey, 0, transform, 0, TRANSFORM_KEY_LENGTH);
            System.arraycopy(ct, 0, transform, TRANSFORM_KEY_LENGTH, ct.length);

            int split = Math.min(transform.length, ENCRYPTION_SPACE);
            head = Arrays.copyOfRange(transform, 0, split);
            int tailLen = transform.length - split;

            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/OAEPPadding", PROVIDER);
            rsaCipher.init(
                    Cipher.ENCRYPT_MODE,
                    recipientEncryptionKey,
                    new OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT),
                    random);
            rsaBlock = rsaCipher.doFinal(head);
            if (rsaBlock.length != RSA_BLOCK_LENGTH) {
                throw new GeneralSecurityException("Unexpected SecMP v2 RSA block length: " + rsaBlock.length);
            }

            body = new byte[RSA_BLOCK_LENGTH + tailLen];
            System.arraycopy(rsaBlock, 0, body, 0, RSA_BLOCK_LENGTH);
            if (tailLen > 0) {
                System.arraycopy(transform, split, body, RSA_BLOCK_LENGTH, tailLen);
            }
            if (body.length > 0xFFFF) {
                throw new GeneralSecurityException("SecMP v2 body exceeds uint16 length");
            }

            Signature signer = Signature.getInstance("SHA1withECDSA", PROVIDER);
            signer.initSign(senderSigningKey, random);
            signer.update(body);
            signature = signer.sign();
            if (signature.length < MIN_SIGNATURE_LENGTH || signature.length > MAX_SIGNATURE_LENGTH) {
                throw new GeneralSecurityException("Invalid SecMP v2 ECDSA signature length: " + signature.length);
            }

            byte[] capsule = new byte[4 + body.length + signature.length];
            capsule[0] = (byte) VERSION;
            capsule[1] = (byte) (body.length >>> 8);
            capsule[2] = (byte) body.length;
            System.arraycopy(body, 0, capsule, 3, body.length);
            capsule[3 + body.length] = (byte) signature.length;
            System.arraycopy(signature, 0, capsule, 4 + body.length, signature.length);
            return capsule;
        } finally {
            wipe(transformKey);
            wipe(context);
            wipe(tag);
            wipe(ct);
            wipe(transform);
            wipe(head);
            wipe(rsaBlock);
            wipe(body);
            wipe(signature);
        }
    }

    static byte[] decrypt(
            byte[] capsule,
            PublicKey senderSigningKey,
            PrivateKey recipientEncryptionKey,
            byte[] senderCanonicalHash,
            byte[] recipientCanonicalHash) throws GeneralSecurityException {
        if (senderSigningKey == null
                || senderCanonicalHash == null
                || senderCanonicalHash.length != 32
                || recipientCanonicalHash == null
                || recipientCanonicalHash.length != 32) {
            throw new GeneralSecurityException("SecMP v2 verified decrypt requires sender public key and hashes");
        }
        return decryptInternal(
                capsule,
                senderSigningKey,
                recipientEncryptionKey,
                senderCanonicalHash,
                recipientCanonicalHash,
                true);
    }

    /**
     * Diagnostic-only decryption when the peer's Class-D public key was not persisted during a
     * pre-fix pairing. Decrypts with the local Class-D RSA-1280 private key without verifying the
     * peer's ECDSA signature or identity-bound HMAC tag; callers MUST treat output as read-only
     * diagnostic telemetry and never emit unencrypted replies based on it.
     */
    static byte[] decryptWithoutSignerVerification(
            byte[] capsule,
            PrivateKey recipientEncryptionKey) throws GeneralSecurityException {
        return decryptInternal(capsule, null, recipientEncryptionKey, null, null, false);
    }

    private static byte[] decryptInternal(
            byte[] capsule,
            PublicKey senderSigningKey,
            PrivateKey recipientEncryptionKey,
            byte[] senderCanonicalHash,
            byte[] recipientCanonicalHash,
            boolean verifySender) throws GeneralSecurityException {
        if (!looksLikeCapsule(capsule)) {
            throw new GeneralSecurityException("Malformed SecMP v2 capsule");
        }
        if (!(recipientEncryptionKey instanceof RSAPrivateKey rsa)
                || rsa.getModulus().bitLength() != RSA_MODULUS_BITS) {
            throw new GeneralSecurityException("Invalid SecMP v2 recipient RSA-1280 private key");
        }
        int bodyLen = ((capsule[1] & 0xFF) << 8) | (capsule[2] & 0xFF);
        int sigLen = capsule[3 + bodyLen] & 0xFF;
        byte[] body = null;
        byte[] signature = null;
        byte[] rsaBlock = null;
        byte[] head = null;
        byte[] transform = null;
        byte[] transformKey = null;
        byte[] context = null;
        byte[] expectedTag = null;
        byte[] plaintext = null;
        try {
            body = Arrays.copyOfRange(capsule, 3, 3 + bodyLen);
            signature = Arrays.copyOfRange(capsule, 4 + bodyLen, 4 + bodyLen + sigLen);

            if (verifySender) {
                Signature verifier = Signature.getInstance("SHA1withECDSA", PROVIDER);
                verifier.initVerify(senderSigningKey);
                verifier.update(body);
                if (!verifier.verify(signature)) {
                    throw new GeneralSecurityException("Invalid SecMP v2 sender ECDSA signature");
                }
            }

            rsaBlock = Arrays.copyOfRange(body, 0, RSA_BLOCK_LENGTH);
            if (new BigInteger(1, rsaBlock).compareTo(rsa.getModulus()) >= 0) {
                throw new GeneralSecurityException("SecMP v2 RSA block outside recipient modulus");
            }
            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/OAEPPadding", PROVIDER);
            rsaCipher.init(
                    Cipher.DECRYPT_MODE,
                    recipientEncryptionKey,
                    new OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT));
            head = rsaCipher.doFinal(rsaBlock);

            int tailLen = bodyLen - RSA_BLOCK_LENGTH;
            if (tailLen > 0 && head.length != ENCRYPTION_SPACE) {
                throw new GeneralSecurityException("Unexpected SecMP v2 RSA head length with tail: " + head.length);
            }
            if (head.length < TRANSFORM_KEY_LENGTH) {
                throw new GeneralSecurityException("Truncated SecMP v2 transform buffer");
            }

            transform = new byte[head.length + tailLen];
            System.arraycopy(head, 0, transform, 0, head.length);
            if (tailLen > 0) {
                System.arraycopy(body, RSA_BLOCK_LENGTH, transform, head.length, tailLen);
            }
            int plaintextLen = transform.length - TRANSFORM_KEY_LENGTH;
            if (plaintextLen <= 0 || plaintextLen > MAX_PLAINTEXT_LENGTH) {
                throw new GeneralSecurityException("Invalid SecMP v2 plaintext length: " + plaintextLen);
            }

            transformKey = Arrays.copyOfRange(transform, 0, TRANSFORM_KEY_LENGTH);
            byte[] iv = new byte[16];
            iv[15] = 1;
            Cipher ctr = Cipher.getInstance("AES/CTR/NoPadding", PROVIDER);
            ctr.init(Cipher.DECRYPT_MODE, new SecretKeySpec(transformKey, "AES"), new IvParameterSpec(iv));
            plaintext = ctr.doFinal(transform, TRANSFORM_KEY_LENGTH, plaintextLen);

            if (verifySender) {
                context = new byte[65];
                context[0] = (byte) VERSION;
                System.arraycopy(senderCanonicalHash, 0, context, 1, 32);
                System.arraycopy(recipientCanonicalHash, 0, context, 33, 32);
                Mac mac = Mac.getInstance("HmacSHA256", PROVIDER);
                mac.init(new SecretKeySpec(transformKey, 0, 11, "HmacSHA256"));
                mac.update(plaintext);
                expectedTag = mac.doFinal(context);
                byte[] embeddedTag = Arrays.copyOfRange(transformKey, 11, 16);
                byte[] truncatedExpected = Arrays.copyOfRange(expectedTag, 0, 5);
                try {
                    if (!MessageDigest.isEqual(embeddedTag, truncatedExpected)) {
                        throw new GeneralSecurityException("SecMP v2 integrity tag mismatch");
                    }
                } finally {
                    wipe(embeddedTag);
                    wipe(truncatedExpected);
                }
            }

            byte[] result = plaintext;
            plaintext = null;
            return result;
        } finally {
            wipe(body);
            wipe(signature);
            wipe(rsaBlock);
            wipe(head);
            wipe(transform);
            wipe(transformKey);
            wipe(context);
            wipe(expectedTag);
            wipe(plaintext);
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
