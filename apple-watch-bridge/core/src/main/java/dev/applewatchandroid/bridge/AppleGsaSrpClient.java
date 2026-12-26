package dev.applewatchandroid.bridge;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Binary-verified Apple Grand Slam Auth (GSA) SRP-6a + {@code o="apptokens"} cryptographic engine
 * matching iOS 26.2 ({@code AppleIDAuthSupport} + {@code libcorecrypto.dylib}).
 *
 * <p>Uses RFC 5054 2048-bit prime {@code N} with generator {@code g = 2}, fixed 256-byte big-endian
 * unsigned padding ({@code pad256}) for {@code N}, {@code g}, {@code A}, {@code B}, and {@code S},
 * {@code noUsernameInX = true}, exact {@code s2k}/{@code s2k_fo} PBKDF2-HMAC-SHA256 password
 * derivation, RFC 4013 SASLprep when Neg1 {@code "p"} is present, {@code np} transcript MAC,
 * {@code spd} AES-256-CBC decryption, and direct-{@code sk} AES-256-GCM (16-byte IV) decryption of
 * {@code apptokens} {@code et} payloads via a private cached {@link BouncyCastleProvider}. Strictly
 * Android API 33 compatible.</p>
 */
final class AppleGsaSrpClient {
    static final int PAD_LEN = 256;
    static final int SESSION_KEY_LEN = 32;
    static final int MAX_PBKDF2_ITERATIONS = 500_000;
    static final int MAX_SALT_BYTES = 256;
    static final int MAX_SPD_BYTES = 256 * 1024;
    static final int MAX_ET_BYTES = 256 * 1024;
    static final int MIN_ET_BYTES = 3 + 16 + 16; // "XYZ" + 16B IV + 16B GCM tag

    static final String PROTOCOL_S2K = "s2k";
    static final String PROTOCOL_S2K_FO = "s2k_fo";

    private static final String N_HEX =
            "AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050"
                    + "A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50"
                    + "E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B8"
                    + "55F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773B"
                    + "CA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748"
                    + "544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6"
                    + "AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6"
                    + "94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73";

    static final BigInteger N = new BigInteger(N_HEX, 16);
    static final BigInteger G = BigInteger.valueOf(2L);

    private static final byte[] PAD_N = pad256(N);
    private static final byte[] PAD_G = pad256(G);
    private static final byte[] H_N = sha256(PAD_N);
    private static final byte[] H_G = sha256(PAD_G);
    private static final byte[] H_N_XOR_H_G = xor32(H_N, H_G);
    private static final BigInteger K_MULT = computeKMultiplier();

    private static final byte[] LABEL_HMAC_KEY =
            "HMAC key:".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LABEL_EXTRA_DATA_KEY =
            "extra data key:".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LABEL_EXTRA_DATA_IV =
            "extra data iv:".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LABEL_APPTOKENS =
            "apptokens".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LABEL_DISREGARD_CB =
            "DisregardChannelBindings".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ET_VERSION_XYZ =
            new byte[]{'X', 'Y', 'Z'};
    private static final byte[] LOWER_HEX_ASCII =
            "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    /** Private cached provider instance (never registered in global JVM Security providers). */
    private static final BouncyCastleProvider BC_PROVIDER = new BouncyCastleProvider();

    private AppleGsaSrpClient() {
    }

    static byte[] copyHashN() {
        return H_N.clone();
    }

    static byte[] copyHashG() {
        return H_G.clone();
    }

    static byte[] copyHashNXorHashG() {
        return H_N_XOR_H_G.clone();
    }

    static BigInteger multiplierK() {
        return K_MULT;
    }

    /**
     * Pads a non-negative integer to exactly 256 unsigned big-endian bytes, matching
     * {@code libcorecrypto.dylib} SRP padding ({@code bit 9 = 0}, {@code bit 10 = 0}).
     */
    static byte[] pad256(BigInteger value) {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException("SRP integer must be non-negative");
        }
        byte[] raw = value.toByteArray();
        try {
            int srcOff = 0;
            int len = raw.length;
            if (len > 1 && raw[0] == 0) {
                srcOff = 1;
                len--;
            }
            if (len > PAD_LEN) {
                throw new IllegalArgumentException("SRP integer exceeds 256 bytes");
            }
            byte[] out = new byte[PAD_LEN];
            System.arraycopy(raw, srcOff, out, PAD_LEN - len, len);
            return out;
        } finally {
            wipe(raw);
        }
    }

    /**
     * Normalizes username characters according to Apple's exact {@code _AppleIDAuthSupportCopyString}
     * rules: when {@code useSaslPrep == false} (Neg1 {@code "p"} absent), ASCII uppercase bytes are
     * lowercased on UTF-8 bytes; when {@code useSaslPrep == true} ({@code "p"} present), RFC 4013
     * SASLprep runs WITHOUT ASCII lowercasing.
     */
    static byte[] normalizeUsername(char[] usernameChars, boolean useSaslPrep) {
        if (usernameChars == null || usernameChars.length == 0) {
            throw new IllegalArgumentException("SRP username is required");
        }
        if (useSaslPrep) {
            byte[] prepared = saslPrepUtf8(usernameChars);
            if (prepared.length == 0) {
                wipe(prepared);
                throw new IllegalArgumentException("Normalized SRP username is empty");
            }
            return prepared;
        }
        byte[] utf8 = encodeUtf8Strict(usernameChars);
        lowercaseAsciiInPlace(utf8);
        return utf8;
    }

    /**
     * Normalizes password characters: raw UTF-8 when {@code useSaslPrep == false}, or RFC 4013
     * SASLprep when {@code useSaslPrep == true}.
     */
    static byte[] normalizePassword(char[] passwordChars, boolean useSaslPrep) {
        if (passwordChars == null) {
            throw new IllegalArgumentException("SRP password is required");
        }
        if (useSaslPrep) {
            return saslPrepUtf8(passwordChars);
        }
        return encodeUtf8Strict(passwordChars);
    }

    /**
     * Derives the 32-byte GSA SRP password key via PBKDF2-HMAC-SHA256 for {@code s2k} or
     * {@code s2k_fo}, unconditionally wiping all password intermediates in {@code finally}.
     */
    static byte[] derivePasswordKey(
            char[] passwordChars,
            String protocol,
            byte[] salt,
            int iterations,
            boolean useSaslPrep) {
        if (passwordChars == null || protocol == null || salt == null) {
            throw new IllegalArgumentException("Missing SRP key derivation inputs");
        }
        if (salt.length > MAX_SALT_BYTES || iterations > MAX_PBKDF2_ITERATIONS) {
            throw new IllegalArgumentException("SRP key derivation parameters out of bounds");
        }
        boolean s2k;
        if (PROTOCOL_S2K.equals(protocol)) {
            if (iterations < 999 || salt.length < 8) {
                throw new IllegalArgumentException("SRP s2k parameters below minimum floor");
            }
            s2k = true;
        } else if (PROTOCOL_S2K_FO.equals(protocol)) {
            if (iterations < 1 || salt.length < 1) {
                throw new IllegalArgumentException("SRP s2k_fo parameters below minimum floor");
            }
            s2k = false;
        } else {
            throw new IllegalArgumentException("Unsupported SRP password protocol");
        }

        byte[] pwNorm = null;
        byte[] pwSha256 = null;
        byte[] pbkdf2Pass = null;
        byte[] keyParamBytes = null;
        byte[] result = null;
        boolean ok = false;
        PKCS5S2ParametersGenerator gen = new PKCS5S2ParametersGenerator(new SHA256Digest());
        try {
            pwNorm = normalizePassword(passwordChars, useSaslPrep);
            pwSha256 = sha256(pwNorm);
            pbkdf2Pass = s2k ? pwSha256 : toLowerHexAsciiBytes(pwSha256);
            gen.init(pbkdf2Pass, salt, iterations);
            KeyParameter params = (KeyParameter) gen.generateDerivedMacParameters(256);
            keyParamBytes = params.getKey();
            if (keyParamBytes == null || keyParamBytes.length != 32) {
                throw new IllegalStateException("PBKDF2 returned unexpected key length");
            }
            result = keyParamBytes.clone();
            ok = true;
            return result;
        } finally {
            gen.init(new byte[0], new byte[0], 1);
            wipe(pwNorm);
            wipe(pwSha256);
            if (pbkdf2Pass != pwSha256) {
                wipe(pbkdf2Pass);
            }
            wipe(keyParamBytes);
            if (!ok) {
                wipe(result);
            }
        }
    }

    /**
     * Computes GSA {@code o="apptokens"} request checksum:
     * {@code HMAC-SHA256(sk, "apptokens" || asciiLower(altDSID) || rawUtf8(appIds[0]) || ...)}.
     */
    static byte[] computeAppTokensChecksum(
            byte[] sessionKeySk,
            byte[] altDsidUtf8,
            List<String> appIds) throws GeneralSecurityException {
        if (sessionKeySk == null || sessionKeySk.length != SESSION_KEY_LEN) {
            throw new IllegalArgumentException("Invalid apptokens session key length");
        }
        if (altDsidUtf8 == null || altDsidUtf8.length == 0) {
            throw new IllegalArgumentException("Missing altDSID for apptokens checksum");
        }
        if (appIds == null || appIds.isEmpty()) {
            throw new IllegalArgumentException("Missing appIds for apptokens checksum");
        }
        byte[] lowerAltDsid = altDsidUtf8.clone();
        byte[] keyCopy = sessionKeySk.clone();
        byte[] result = null;
        boolean ok = false;
        try {
            lowercaseAsciiInPlace(lowerAltDsid);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyCopy, "HmacSHA256"));
            mac.update(LABEL_APPTOKENS);
            mac.update(lowerAltDsid);
            for (int i = 0; i < appIds.size(); i++) {
                String appId = appIds.get(i);
                if (appId == null || appId.isEmpty()) {
                    throw new IllegalArgumentException("Empty appId in apptokens checksum");
                }
                byte[] appBytes = appId.getBytes(StandardCharsets.UTF_8);
                mac.update(appBytes);
                wipe(appBytes);
            }
            result = mac.doFinal();
            ok = true;
            return result;
        } finally {
            wipe(lowerAltDsid);
            wipe(keyCopy);
            if (!ok) {
                wipe(result);
            }
        }
    }

    /**
     * Decrypts GSA {@code o="apptokens"} {@code Response["et"]} payload using {@code sk} directly
     * as a 32-byte AES-256-GCM key with 3-byte {@code "XYZ"} header/AAD and 16-byte IV via JCA
     * BouncyCastle ({@code AES/GCM/NoPadding}, guaranteeing full tag verification before plaintext
     * release AND 16-byte IV support on Android API 33).
     */
    static byte[] decryptAppTokensEt(byte[] sessionKeySk, byte[] etBytes)
            throws GeneralSecurityException {
        if (sessionKeySk == null || sessionKeySk.length != SESSION_KEY_LEN) {
            throw new IllegalArgumentException("Invalid apptokens session key length");
        }
        if (etBytes == null || etBytes.length < MIN_ET_BYTES || etBytes.length > MAX_ET_BYTES) {
            throw new GeneralSecurityException("Invalid apptokens et length");
        }
        int magicDiff = (etBytes[0] ^ ET_VERSION_XYZ[0])
                | (etBytes[1] ^ ET_VERSION_XYZ[1])
                | (etBytes[2] ^ ET_VERSION_XYZ[2]);
        if (magicDiff != 0) {
            throw new GeneralSecurityException("Invalid apptokens et version header");
        }
        byte[] keyCopy = sessionKeySk.clone();
        byte[] iv16 = Arrays.copyOfRange(etBytes, 3, 19);
        byte[] aad = Arrays.copyOfRange(etBytes, 0, 3);
        byte[] plaintext = null;
        boolean ok = false;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding", BC_PROVIDER);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(keyCopy, "AES"),
                    new GCMParameterSpec(128, iv16));
            cipher.updateAAD(aad);
            plaintext = cipher.doFinal(etBytes, 19, etBytes.length - 19);
            if (plaintext.length > MAX_ET_BYTES) {
                throw new GeneralSecurityException("Decrypted apptokens payload exceeds limit");
            }
            ok = true;
            return plaintext;
        } finally {
            wipe(keyCopy);
            wipe(iv16);
            wipe(aad);
            if (!ok) {
                wipe(plaintext);
            }
        }
    }

    /** Package-private deterministic {@code et} encryptor for offline unit tests. */
    static byte[] encryptAppTokensEtForTest(byte[] sessionKeySk, byte[] iv16, byte[] plaintext)
            throws GeneralSecurityException {
        if (sessionKeySk == null || sessionKeySk.length != SESSION_KEY_LEN
                || iv16 == null || iv16.length != 16
                || plaintext == null || plaintext.length > MAX_ET_BYTES - MIN_ET_BYTES) {
            throw new IllegalArgumentException("Invalid test et encryption parameters");
        }
        byte[] keyCopy = sessionKeySk.clone();
        byte[] ciphertext = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding", BC_PROVIDER);
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(keyCopy, "AES"),
                    new GCMParameterSpec(128, iv16));
            cipher.updateAAD(ET_VERSION_XYZ);
            ciphertext = cipher.doFinal(plaintext);
            byte[] out = new byte[3 + 16 + ciphertext.length];
            System.arraycopy(ET_VERSION_XYZ, 0, out, 0, 3);
            System.arraycopy(iv16, 0, out, 3, 16);
            System.arraycopy(ciphertext, 0, out, 19, ciphertext.length);
            return out;
        } finally {
            wipe(keyCopy);
            wipe(ciphertext);
        }
    }

    /** Package-private synthetic server helper for {@code np} MAC computation in tests. */
    static byte[] computeNegotiationProofForTest(
            byte[] sessionKeyK,
            List<String> offeredProtocols,
            boolean disregardChannelBindings,
            String selectedProtocol,
            byte[] spdCiphertext,
            byte[] channelBindingSc) throws GeneralSecurityException {
        return computeNegotiationProof(
                sessionKeyK,
                offeredProtocols,
                disregardChannelBindings,
                selectedProtocol,
                spdCiphertext,
                channelBindingSc);
    }

    /** Package-private synthetic server helper for {@code spd} AES-256-CBC encryption in tests. */
    static byte[] encryptSpdForTest(byte[] sessionKeyK, byte[] spdPlaintext)
            throws GeneralSecurityException {
        byte[] aesKey = null;
        byte[] aesIvFull = null;
        byte[] aesIv = null;
        try {
            aesKey = hmacSha256(sessionKeyK, LABEL_EXTRA_DATA_KEY);
            aesIvFull = hmacSha256(sessionKeyK, LABEL_EXTRA_DATA_IV);
            aesIv = Arrays.copyOf(aesIvFull, 16);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding", BC_PROVIDER);
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(aesKey, "AES"),
                    new IvParameterSpec(aesIv));
            return cipher.doFinal(spdPlaintext);
        } finally {
            wipe(aesKey);
            wipe(aesIvFull);
            wipe(aesIv);
        }
    }

    /**
     * Single-use SRP-6a client exchange ({@code INIT -> CHALLENGED -> VERIFIED | DESTROYED}).
     * Destroys all ephemeral secret material immediately on any verification/decryption failure.
     */
    static final class SrpExchange implements AutoCloseable {
        private enum State {
            INIT,
            CHALLENGED,
            VERIFIED,
            DESTROYED
        }

        private BigInteger privateA;
        private BigInteger publicA;
        private final byte[] a2k;
        private byte[] sessionKeyK;
        private byte[] m1;
        private State state = State.INIT;

        private SrpExchange(BigInteger privateA, BigInteger publicA, byte[] a2k) {
            this.privateA = privateA;
            this.publicA = publicA;
            this.a2k = a2k;
        }

        static SrpExchange start(SecureRandom random) {
            if (random == null) {
                throw new IllegalArgumentException("SecureRandom is required");
            }
            byte[] raw = new byte[32];
            try {
                for (int attempt = 0; attempt < 64; attempt++) {
                    random.nextBytes(raw);
                    BigInteger a = new BigInteger(1, raw);
                    if (a.signum() <= 0 || a.compareTo(N) >= 0) {
                        continue;
                    }
                    BigInteger pubA = G.modPow(a, N);
                    if (pubA.mod(N).signum() == 0) {
                        continue;
                    }
                    return new SrpExchange(a, pubA, pad256(pubA));
                }
                throw new IllegalStateException("Failed to generate valid SRP ephemeral key");
            } finally {
                wipe(raw);
            }
        }

        static SrpExchange startWithPrivateKeyForTest(byte[] privateKeyA) {
            if (privateKeyA == null || privateKeyA.length == 0 || privateKeyA.length > PAD_LEN) {
                throw new IllegalArgumentException("Invalid SRP private key");
            }
            BigInteger a = new BigInteger(1, privateKeyA);
            if (a.signum() <= 0 || a.compareTo(N) >= 0) {
                throw new IllegalArgumentException("SRP private key out of range");
            }
            BigInteger pubA = G.modPow(a, N);
            if (pubA.mod(N).signum() == 0) {
                throw new IllegalArgumentException("Degenerate SRP public key A");
            }
            return new SrpExchange(a, pubA, pad256(pubA));
        }

        byte[] publicKeyA2k() {
            if (state == State.DESTROYED) {
                throw new IllegalStateException("SRP exchange is destroyed");
            }
            return a2k.clone();
        }

        boolean isDestroyed() {
            return state == State.DESTROYED;
        }

        byte[] processChallenge(
                char[] usernameChars,
                char[] passwordChars,
                String selectedProtocol,
                byte[] salt,
                int iterations,
                boolean useSaslPrep,
                byte[] serverBBytes) throws GeneralSecurityException {
            if (state != State.INIT) {
                destroy();
                throw new IllegalStateException("SRP exchange is not in INIT state");
            }
            byte[] padB = null;
            byte[] uBytes = null;
            byte[] derivedKey = null;
            byte[] inner = null;
            byte[] xBytes = null;
            byte[] padS = null;
            byte[] kBytes = null;
            byte[] uNorm = null;
            byte[] hu = null;
            byte[] computedM1 = null;
            byte[] m1Copy = null;
            boolean ok = false;
            try {
                if (usernameChars == null || usernameChars.length == 0 || passwordChars == null) {
                    throw new IllegalArgumentException("SRP credentials are required");
                }
                if (serverBBytes == null || serverBBytes.length < 32 || serverBBytes.length > PAD_LEN) {
                    throw new GeneralSecurityException("Invalid SRP server public key B length");
                }
                BigInteger serverB = new BigInteger(1, serverBBytes);
                if (serverB.mod(N).signum() == 0) {
                    throw new GeneralSecurityException("SRP server public key B mod N == 0");
                }
                padB = pad256(serverB);

                MessageDigest mdU = DurableFileIo.newSha256();
                mdU.update(a2k);
                mdU.update(padB);
                uBytes = mdU.digest();
                BigInteger u = new BigInteger(1, uBytes);
                if (u.mod(N).signum() == 0) {
                    throw new GeneralSecurityException("SRP scrambling parameter u == 0");
                }

                derivedKey = derivePasswordKey(
                        passwordChars, selectedProtocol, salt, iterations, useSaslPrep);

                // Apple GSA sets noUsernameInX = true: inner = SHA256(0x3a || derivedKey).
                MessageDigest mdInner = DurableFileIo.newSha256();
                mdInner.update((byte) ':');
                mdInner.update(derivedKey);
                inner = mdInner.digest();

                MessageDigest mdX = DurableFileIo.newSha256();
                mdX.update(salt);
                mdX.update(inner);
                xBytes = mdX.digest();
                BigInteger x = new BigInteger(1, xBytes);

                BigInteger gx = G.modPow(x, N);
                BigInteger kgx = K_MULT.multiply(gx).mod(N);
                BigInteger base = serverB.subtract(kgx).mod(N);
                BigInteger exponent = privateA.add(u.multiply(x));
                BigInteger sharedS = base.modPow(exponent, N);
                if (sharedS.signum() == 0) {
                    throw new GeneralSecurityException("SRP shared secret S == 0");
                }

                // libcorecrypto always pads S to 256 bytes before K = SHA256(pad256(S)).
                padS = pad256(sharedS);
                kBytes = sha256(padS);

                uNorm = normalizeUsername(usernameChars, useSaslPrep);
                hu = sha256(uNorm);

                MessageDigest mdM1 = DurableFileIo.newSha256();
                mdM1.update(H_N_XOR_H_G);
                mdM1.update(hu);
                mdM1.update(salt);
                mdM1.update(a2k);
                mdM1.update(padB);
                mdM1.update(kBytes);
                computedM1 = mdM1.digest();

                this.sessionKeyK = kBytes;
                this.m1 = computedM1;
                this.state = State.CHALLENGED;
                m1Copy = computedM1.clone();
                ok = true;
                return m1Copy;
            } finally {
                wipe(padB);
                wipe(uBytes);
                wipe(derivedKey);
                wipe(inner);
                wipe(xBytes);
                wipe(padS);
                wipe(uNorm);
                wipe(hu);
                if (!ok) {
                    wipe(kBytes);
                    wipe(computedM1);
                    wipe(m1Copy);
                    destroy();
                }
            }
        }

        byte[] verifyServerAndDecryptSpd(
                byte[] serverM2,
                byte[] serverNp,
                byte[] spdCiphertext,
                List<String> offeredProtocols,
                boolean disregardChannelBindings,
                String selectedProtocol,
                byte[] channelBindingSc) throws GeneralSecurityException {
            if (state != State.CHALLENGED) {
                destroy();
                throw new IllegalStateException("SRP exchange is not in CHALLENGED state");
            }
            byte[] expectedM2 = null;
            byte[] expectedNp = null;
            byte[] aesKey = null;
            byte[] aesIvFull = null;
            byte[] aesIv = null;
            byte[] plaintext = null;
            boolean ok = false;
            try {
                if (serverM2 == null || serverM2.length != 32) {
                    throw new GeneralSecurityException("Missing or invalid SRP server M2");
                }
                if (serverNp == null || serverNp.length != 32) {
                    throw new GeneralSecurityException("Missing or invalid SRP negotiation proof np");
                }
                if (offeredProtocols == null || offeredProtocols.isEmpty()
                        || selectedProtocol == null || selectedProtocol.isEmpty()) {
                    throw new IllegalArgumentException("Missing SRP protocol transcript parameters");
                }
                if (disregardChannelBindings) {
                    if (channelBindingSc != null) {
                        throw new IllegalArgumentException("Channel binding sc must be null when disregarded");
                    }
                } else if (channelBindingSc == null || channelBindingSc.length != 32) {
                    throw new GeneralSecurityException("Missing 32-byte TLS channel binding sc");
                }

                // Step A: Verify M2 = SHA256(pad256(A) || M1 || K).
                MessageDigest mdM2 = DurableFileIo.newSha256();
                mdM2.update(a2k);
                mdM2.update(m1);
                mdM2.update(sessionKeyK);
                expectedM2 = mdM2.digest();
                if (!MessageDigest.isEqual(expectedM2, serverM2)) {
                    throw new GeneralSecurityException("SRP server M2 verification failed");
                }

                // Step B: Verify np = HMAC-SHA256(HMAC-SHA256(K, "HMAC key:"), SHA256(transcript)).
                expectedNp = computeNegotiationProof(
                        sessionKeyK,
                        offeredProtocols,
                        disregardChannelBindings,
                        selectedProtocol,
                        spdCiphertext,
                        channelBindingSc);
                if (!MessageDigest.isEqual(expectedNp, serverNp)) {
                    throw new GeneralSecurityException("SRP negotiation proof np verification failed");
                }

                // Step C: Decrypt spd via AES-256-CBC/PKCS5Padding (only after M2 and np succeed).
                if (spdCiphertext != null) {
                    if (spdCiphertext.length == 0
                            || (spdCiphertext.length % 16) != 0
                            || spdCiphertext.length > MAX_SPD_BYTES) {
                        throw new GeneralSecurityException("Invalid spd ciphertext length");
                    }
                    aesKey = hmacSha256(sessionKeyK, LABEL_EXTRA_DATA_KEY);
                    aesIvFull = hmacSha256(sessionKeyK, LABEL_EXTRA_DATA_IV);
                    aesIv = Arrays.copyOf(aesIvFull, 16);
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding", BC_PROVIDER);
                    cipher.init(
                            Cipher.DECRYPT_MODE,
                            new SecretKeySpec(aesKey, "AES"),
                            new IvParameterSpec(aesIv));
                    plaintext = cipher.doFinal(spdCiphertext);
                    if (plaintext.length > MAX_SPD_BYTES) {
                        throw new GeneralSecurityException("Decrypted spd exceeds size bound");
                    }
                }

                state = State.VERIFIED;
                ok = true;
                return plaintext;
            } finally {
                wipe(expectedM2);
                wipe(expectedNp);
                wipe(aesKey);
                wipe(aesIvFull);
                wipe(aesIv);
                if (!ok) {
                    wipe(plaintext);
                    destroy();
                }
            }
        }

        void destroy() {
            state = State.DESTROYED;
            privateA = null;
            publicA = null;
            wipe(a2k);
            wipe(sessionKeyK);
            sessionKeyK = null;
            wipe(m1);
            m1 = null;
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "SrpExchange[state=" + state + ", secrets withheld]";
        }
    }

    // -------------------------------------------------------------------------
    // Internal crypto & RFC 4013 SASLprep helpers
    // -------------------------------------------------------------------------

    private static byte[] computeNegotiationProof(
            byte[] sessionKeyK,
            List<String> offeredProtocols,
            boolean disregardChannelBindings,
            String selectedProtocol,
            byte[] spdCiphertext,
            byte[] channelBindingSc) throws GeneralSecurityException {
        byte[] negHash = null;
        byte[] hmacKey = null;
        byte[] result = null;
        boolean ok = false;
        try {
            MessageDigest md = DurableFileIo.newSha256();
            for (int i = 0; i < offeredProtocols.size(); i++) {
                if (i > 0) {
                    md.update((byte) ',');
                }
                String proto = offeredProtocols.get(i);
                if (proto == null || proto.isEmpty()) {
                    throw new IllegalArgumentException("Empty offered protocol in np transcript");
                }
                md.update(proto.getBytes(StandardCharsets.UTF_8));
            }
            md.update((byte) '|');
            if (disregardChannelBindings) {
                md.update(LABEL_DISREGARD_CB);
            }
            md.update((byte) '|');
            md.update(selectedProtocol.getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
            if (spdCiphertext != null) {
                updateUint32Le(md, spdCiphertext.length);
                md.update(spdCiphertext);
            }
            md.update((byte) '|');
            if (channelBindingSc != null) {
                updateUint32Le(md, channelBindingSc.length);
                md.update(channelBindingSc);
            }
            md.update((byte) '|');
            negHash = md.digest();

            hmacKey = hmacSha256(sessionKeyK, LABEL_HMAC_KEY);
            result = hmacSha256(hmacKey, negHash);
            ok = true;
            return result;
        } finally {
            wipe(negHash);
            wipe(hmacKey);
            if (!ok) {
                wipe(result);
            }
        }
    }

    private static void updateUint32Le(MessageDigest md, int value) {
        md.update((byte) (value & 0xFF));
        md.update((byte) ((value >>> 8) & 0xFF));
        md.update((byte) ((value >>> 16) & 0xFF));
        md.update((byte) ((value >>> 24) & 0xFF));
    }

    private static byte[] hmacSha256(byte[] key, byte[] message) throws GeneralSecurityException {
        byte[] keyCopy = key.clone();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyCopy, "HmacSHA256"));
            return mac.doFinal(message);
        } finally {
            wipe(keyCopy);
        }
    }

    private static BigInteger computeKMultiplier() {
        MessageDigest md = DurableFileIo.newSha256();
        md.update(PAD_N);
        md.update(PAD_G);
        return new BigInteger(1, md.digest());
    }

    private static byte[] sha256(byte[] data) {
        return DurableFileIo.newSha256().digest(data);
    }

    private static byte[] xor32(byte[] a, byte[] b) {
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    private static byte[] toLowerHexAsciiBytes(byte[] raw) {
        byte[] hex = new byte[raw.length * 2];
        for (int i = 0; i < raw.length; i++) {
            int v = raw[i] & 0xFF;
            hex[i * 2] = LOWER_HEX_ASCII[v >>> 4];
            hex[i * 2 + 1] = LOWER_HEX_ASCII[v & 0x0F];
        }
        return hex;
    }

    private static void lowercaseAsciiInPlace(byte[] utf8) {
        for (int i = 0; i < utf8.length; i++) {
            byte b = utf8[i];
            if (b >= 'A' && b <= 'Z') {
                utf8[i] = (byte) (b + 32);
            }
        }
    }

    private static byte[] encodeUtf8Strict(char[] chars) {
        if (chars.length == 0) {
            return new byte[0];
        }
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer encoded = null;
        try {
            encoded = encoder.encode(CharBuffer.wrap(chars));
            byte[] out = new byte[encoded.remaining()];
            encoded.get(out);
            return out;
        } catch (CharacterCodingException bad) {
            throw new IllegalArgumentException("Invalid UTF-16 sequence in SRP input", bad);
        } finally {
            if (encoded != null && encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
        }
    }

    /**
     * Implements RFC 4013 SASLprep (RFC 3454 tables B.1, C.1.2, NFKC, C.2.1–C.9, §6 bidi) without
     * ASCII lowercasing. Fast-paths pure printable ASCII ({@code 0x20..0x7E}) with zero String
     * allocation.
     */
    private static byte[] saslPrepUtf8(char[] input) {
        boolean purePrintableAscii = true;
        for (int i = 0; i < input.length; i++) {
            char c = input[i];
            if (c < 0x20 || c > 0x7E) {
                purePrintableAscii = false;
                break;
            }
        }
        if (purePrintableAscii) {
            byte[] ascii = new byte[input.length];
            for (int i = 0; i < input.length; i++) {
                ascii[i] = (byte) input[i];
            }
            return ascii;
        }

        // Step 1: Map RFC 3454 B.1 (nothing) and C.1.2 (ASCII space 0x20).
        char[] mapped = new char[Math.max(input.length, 1)];
        int mappedLen = 0;
        char[] normalizedChars = null;
        try {
            for (int i = 0; i < input.length; ) {
                char c = input[i];
                int cp;
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= input.length || !Character.isLowSurrogate(input[i + 1])) {
                        throw new IllegalArgumentException("Prohibited lone surrogate in SASLprep input");
                    }
                    cp = Character.toCodePoint(c, input[i + 1]);
                    i += 2;
                } else if (Character.isLowSurrogate(c)) {
                    throw new IllegalArgumentException("Prohibited lone surrogate in SASLprep input");
                } else {
                    cp = c;
                    i++;
                }

                // Check C.1.2 BEFORE B.1 so U+200B maps to ASCII space (0x20), matching
                // RFC 4013 §2.1 and Apple's libicucore USPREP_RFC4013_SASLPREP.
                if (isTableC12NonAsciiSpace(cp)) {
                    cp = 0x20;
                } else if (isTableB1MappedToNothing(cp)) {
                    continue;
                }
                int charCount = Character.charCount(cp);
                if (mappedLen + charCount > mapped.length) {
                    char[] grown = new char[Math.max(mapped.length * 2, mappedLen + charCount)];
                    System.arraycopy(mapped, 0, grown, 0, mappedLen);
                    Arrays.fill(mapped, '\0');
                    mapped = grown;
                }
                mappedLen += Character.toChars(cp, mapped, mappedLen);
            }

            // Step 2: NFKC normalization (API 33 safe java.text.Normalizer).
            String normalized = Normalizer.normalize(
                    CharBuffer.wrap(mapped, 0, mappedLen), Normalizer.Form.NFKC);
            normalizedChars = normalized.toCharArray();

            // Step 3 & 4: Check prohibited RFC 4013 code points and RFC 3454 §6 bidi rules.
            boolean hasRandAL = false;
            boolean hasL = false;
            boolean firstIsRandAL = false;
            boolean lastIsRandAL = false;
            int cpIndex = 0;
            for (int i = 0; i < normalizedChars.length; ) {
                char c = normalizedChars[i];
                int cp;
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= normalizedChars.length
                            || !Character.isLowSurrogate(normalizedChars[i + 1])) {
                        throw new IllegalArgumentException("Prohibited surrogate after NFKC");
                    }
                    cp = Character.toCodePoint(c, normalizedChars[i + 1]);
                    i += 2;
                } else if (Character.isLowSurrogate(c)) {
                    throw new IllegalArgumentException("Prohibited surrogate after NFKC");
                } else {
                    cp = c;
                    i++;
                }
                if (isProhibitedSaslPrepCodePoint(cp)) {
                    throw new IllegalArgumentException("Prohibited character in SASLprep output");
                }
                byte dir = Character.getDirectionality(cp);
                boolean isRandAL = (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                        || dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC);
                boolean isL = (dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT);
                if (cpIndex == 0) {
                    firstIsRandAL = isRandAL;
                }
                lastIsRandAL = isRandAL;
                if (isRandAL) {
                    hasRandAL = true;
                }
                if (isL) {
                    hasL = true;
                }
                cpIndex++;
            }
            if (hasRandAL && (hasL || !firstIsRandAL || !lastIsRandAL)) {
                throw new IllegalArgumentException("Prohibited bidirectional sequence in SASLprep output");
            }
            return encodeUtf8Strict(normalizedChars);
        } finally {
            Arrays.fill(mapped, '\0');
            if (normalizedChars != null) {
                Arrays.fill(normalizedChars, '\0');
            }
        }
    }

    private static boolean isTableB1MappedToNothing(int cp) {
        return cp == 0x00AD
                || cp == 0x034F
                || cp == 0x1806
                || (cp >= 0x180B && cp <= 0x180D)
                || (cp >= 0x200B && cp <= 0x200D)
                || cp == 0x2060
                || (cp >= 0xFE00 && cp <= 0xFE0F)
                || cp == 0xFEFF;
    }

    private static boolean isTableC12NonAsciiSpace(int cp) {
        return cp == 0x00A0
                || cp == 0x1680
                || (cp >= 0x2000 && cp <= 0x200B)
                || cp == 0x202F
                || cp == 0x205F
                || cp == 0x3000;
    }

    private static boolean isProhibitedSaslPrepCodePoint(int cp) {
        // C.1.2 Non-ASCII spaces
        if (isTableC12NonAsciiSpace(cp)) {
            return true;
        }
        // C.2.1 ASCII control characters
        if (cp <= 0x001F || cp == 0x007F) {
            return true;
        }
        // C.2.2 Non-ASCII control characters
        if ((cp >= 0x0080 && cp <= 0x009F)
                || cp == 0x06DD
                || cp == 0x070F
                || cp == 0x180E
                || cp == 0x200C
                || cp == 0x200D
                || cp == 0x2028
                || cp == 0x2029
                || (cp >= 0x2060 && cp <= 0x2063)
                || (cp >= 0x206A && cp <= 0x206F)
                || cp == 0xFEFF
                || (cp >= 0xFFF9 && cp <= 0xFFFC)
                || (cp >= 0x1D173 && cp <= 0x1D17A)) {
            return true;
        }
        // C.3 Private use
        if ((cp >= 0xE000 && cp <= 0xF8FF)
                || (cp >= 0xF0000 && cp <= 0xFFFFD)
                || (cp >= 0x100000 && cp <= 0x10FFFD)) {
            return true;
        }
        // C.4 Non-character code points
        if ((cp >= 0xFDD0 && cp <= 0xFDEF)
                || (cp & 0xFFFF) == 0xFFFE
                || (cp & 0xFFFF) == 0xFFFF) {
            return true;
        }
        // C.5 Surrogate code points
        if (cp >= 0xD800 && cp <= 0xDFFF) {
            return true;
        }
        // C.6 Inappropriate for plain text
        if (cp >= 0xFFF9 && cp <= 0xFFFD) {
            return true;
        }
        // C.7 Inappropriate for canonical representation
        if (cp >= 0x2FF0 && cp <= 0x2FFB) {
            return true;
        }
        // C.8 Change display properties / deprecated
        if (cp == 0x0340
                || cp == 0x0341
                || cp == 0x200E
                || cp == 0x200F
                || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x206A && cp <= 0x206F)) {
            return true;
        }
        // C.9 Tagging characters
        return cp == 0xE0001 || (cp >= 0xE0020 && cp <= 0xE007F);
    }

    private static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }
}
