package dev.applewatchandroid.bridge;

import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1TaggedObject;
import org.bouncycastle.asn1.x9.ECNamedCurveTable;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.math.ec.ECCurve;
import org.bouncycastle.math.ec.ECPoint;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java implementation of Apple's {@code Security.framework} {@code SecOTR} protocol
 * (AKE + P-256 compact DH ratchet + Standard &amp; Apple Compact Data Messages) used by
 * watchOS 1–5 {@code IDSUTunConnection} ({@code IDSSocketPairOTRMessage 0x18} &amp;
 * {@code TYPE_OTR_NEGOTIATION 0x0A}).
 *
 * <p>Verified line-by-line against Apple's open-source {@code SecOTR*.c} and bidirectionally
 * cross-tested against macOS native {@code Security.framework} {@code SecOTR*}.</p>
 *
 * <p>Key Apple-specific details faithfully replicated here:</p>
 * <ul>
 *   <li>Identity serialization: {@code 0x30 0x45 0x81 0x43 0x00 0x41 || 0x04 || X(32) || Y(32)}
 *       (the P-256 ECDSA signing key from {@code SecMPPublicIdentity} tag {@code [1]}).</li>
 *   <li>AKE signatures use {@code SHA1withECDSA} ({@code CSSMOID_ECDSA_WithSHA1}) prefixed by a
 *       1-byte DER length byte.</li>
 *   <li>ECDH shared secret MPI serialization reverses the 32-byte big-endian X coordinate and
 *       strips leading zero bytes (matching Apple {@code SecPDHKeyGenerateS}: big-endian
 *       {@code ccec_compute_key} output written into little-endian {@code cc_unit[]} and read via
 *       {@code ccn_write_uint} on both 32-bit armv7k Watch and 64-bit arm64 iOS/macOS).</li>
 *   <li>AKE AES-CTR keys {@code c} and {@code c'} are both {@code SHA-256(0x01 || MPI(s))[0..15]}
 *       (matching Apple {@code SecOTRMath.c} {@code DeriveOTR128BitPairFromS}).</li>
 *   <li>Compact P-256 DH keys follow Jivsov's representation ({@code y <= (p - 1) / 2}) matching
 *       Apple corecrypto {@code ccec_compact_generate_key} / {@code ccec_compact_import_pub}.</li>
 * </ul>
 */
public final class IdsSecOtrSession implements AutoCloseable {
    public interface LocalIdentitySigner {
        /** Returns the local 65-byte uncompressed P-256 ECDSA public signing point ({@code 0x04 || X || Y}). */
        byte[] copyLocalSigningPoint65() throws Exception;

        /** Signs the 32-byte AKE hash {@code mb} using {@code SHA1withECDSA}, returning ASN.1 DER bytes. */
        byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception;
    }

    public enum AuthState {
        IDLE,
        AWAITING_DH_KEY,
        AWAITING_REVEAL_SIGNATURE,
        AWAITING_SIGNATURE,
        DONE
    }

    static final int OTR_VERSION = 0x0002;
    static final int MSG_DH_COMMIT = 0x02;
    static final int MSG_DATA = 0x03;
    static final int MSG_DH_KEY = 0x0A;
    static final int MSG_REVEAL_SIGNATURE = 0x11;
    static final int MSG_SIGNATURE = 0x12;
    static final int MSG_COMPACT_EVEN = 0x20;
    static final int MSG_COMPACT_ODD = 0x21;
    static final int MSG_COMPACT_EVEN_HASHES = 0x30;
    static final int MSG_COMPACT_ODD_HASHES = 0x31;

    private static final int KEY_TYPE_CS = 0x01;
    private static final int KEY_TYPE_M1 = 0x02;
    private static final int KEY_TYPE_M2 = 0x03;
    private static final int KEY_TYPE_M1_PRIME = 0x04;
    private static final int KEY_TYPE_M2_PRIME = 0x05;

    private static final int AUTH_KEY_BYTES = 16;
    private static final int SHA256_HMAC_160_BYTES = 20;
    private static final int MSG_KEY_BYTES = 16;
    private static final int MSG_MAC_KEY_BYTES = 20;
    private static final int COMPACT_MAC_BYTES = 16;
    private static final int SHA1_BYTES = 20;
    private static final int KEY_CACHE_SIZE = 4;
    private static final int PUBKEY_TYPE_APPLE_CUSTOM = 0xF000;
    private static final byte[] IV_ZERO = new byte[16];

    private static final BouncyCastleProvider PROVIDER = new BouncyCastleProvider();
    private static final X9ECParameters P256 = ECNamedCurveTable.getByName("secp256r1");
    private static final ECCurve P256_CURVE = P256.getCurve();
    private static final BigInteger P256_P = P256_CURVE.getField().getCharacteristic();
    private static final BigInteger P256_N = P256.getN();
    private static final BigInteger P256_A = P256_CURVE.getA().toBigInteger();
    private static final BigInteger P256_B = P256_CURVE.getB().toBigInteger();
    private static final BigInteger P256_HALF_P = P256_P.subtract(BigInteger.ONE).shiftRight(1);
    private static final BigInteger P256_SQRT_EXP = P256_P.add(BigInteger.ONE).shiftRight(2);
    private static final org.bouncycastle.jce.spec.ECParameterSpec BC_P256_SPEC =
            new org.bouncycastle.jce.spec.ECParameterSpec(
                    P256_CURVE, P256.getG(), P256_N, P256.getH(), P256.getSeed());

    private static final class FullDhKey implements AutoCloseable {
        BigInteger privateD;
        final byte[] publicUncompressed65;
        final byte[] compactX32;
        final byte[] keyHash20;

        FullDhKey(BigInteger privateD, byte[] publicUncompressed65, byte[] compactX32, byte[] keyHash20) {
            this.privateD = privateD;
            this.publicUncompressed65 = publicUncompressed65;
            this.compactX32 = compactX32;
            this.keyHash20 = keyHash20;
        }

        @Override
        public void close() {
            privateD = BigInteger.ZERO;
            Arrays.fill(publicUncompressed65, (byte) 0);
            Arrays.fill(compactX32, (byte) 0);
            Arrays.fill(keyHash20, (byte) 0);
        }
    }

    private static final class PublicDhKey {
        final ECPoint point;
        final byte[] publicUncompressed65;
        final byte[] keyHash20;

        PublicDhKey(ECPoint point, byte[] publicUncompressed65, byte[] keyHash20) {
            this.point = point;
            this.publicUncompressed65 = publicUncompressed65;
            this.keyHash20 = keyHash20;
        }
    }

    private static final class CacheEntry {
        final byte[] fullKeyHash = new byte[SHA1_BYTES];
        final byte[] publicKeyHash = new byte[SHA1_BYTES];
        final byte[] sendEncKey = new byte[MSG_KEY_BYTES];
        final byte[] sendMacKey = new byte[MSG_MAC_KEY_BYTES];
        final byte[] recvEncKey = new byte[MSG_KEY_BYTES];
        final byte[] recvMacKey = new byte[MSG_MAC_KEY_BYTES];
        long sendCounter;
        long recvCounter;
        boolean occupied;

        void clear() {
            Arrays.fill(fullKeyHash, (byte) 0);
            Arrays.fill(publicKeyHash, (byte) 0);
            Arrays.fill(sendEncKey, (byte) 0);
            Arrays.fill(sendMacKey, (byte) 0);
            Arrays.fill(recvEncKey, (byte) 0);
            Arrays.fill(recvMacKey, (byte) 0);
            sendCounter = 0L;
            recvCounter = 0L;
            occupied = false;
        }
    }

    private final SecureRandom random;
    private final LocalIdentitySigner localSigner;
    private final byte[] localSigningPoint65;
    private final byte[] peerSigningPoint65;
    private final PublicKey peerSigningPublicKey;
    private final boolean useCompactFormat;
    private final byte[] rKey = new byte[AUTH_KEY_BYTES];
    private final CacheEntry[] keyCache = new CacheEntry[KEY_CACHE_SIZE];

    private AuthState state = AuthState.IDLE;
    private byte[] receivedDhMessage;
    private byte[] receivedDhKeyMessage;
    private int myKeyId;
    private FullDhKey myKey;
    private FullDhKey myNextKey;
    private int theirKeyId;
    private PublicDhKey theirKey;
    private PublicDhKey theirPreviousKey;
    private boolean peerAdvertisedHashes;
    private boolean closed;

    /**
     * Creates a new SecOTR session.
     *
     * @param random             cryptographically secure PRNG
     * @param localSigner        callback holding local P-256 ECDSA signing key for this protection class
     * @param peerSigningPoint65 peer's 65-byte uncompressed P-256 ECDSA public signing point
     * @param useCompactFormat   {@code true} to emit Apple compact data messages ({@code 0x20/0x21});
     *                           receive always accepts both standard ({@code 0x03}) and compact formats
     */
    public IdsSecOtrSession(
            SecureRandom random,
            LocalIdentitySigner localSigner,
            byte[] peerSigningPoint65,
            boolean useCompactFormat) throws Exception {
        if (localSigner == null) {
            throw new IllegalArgumentException("localSigner is required");
        }
        this.random = random == null ? new SecureRandom() : random;
        this.localSigner = localSigner;
        this.useCompactFormat = useCompactFormat;
        byte[] localPt = localSigner.copyLocalSigningPoint65();
        validateUncompressedP256Point(localPt, "local");
        this.localSigningPoint65 = localPt.clone();
        Arrays.fill(localPt, (byte) 0);
        validateUncompressedP256Point(peerSigningPoint65, "peer");
        this.peerSigningPoint65 = peerSigningPoint65.clone();
        this.peerSigningPublicKey = decodeP256PublicKey(this.peerSigningPoint65);
        for (int i = 0; i < KEY_CACHE_SIZE; i++) {
            keyCache[i] = new CacheEntry();
        }
    }

    /**
     * Extracts the 65-byte uncompressed P-256 ECDSA public signing point ({@code 0x04 || X || Y})
     * from a validated {@code SecMPPublicIdentity} DER blob (as stored in {@code AWK1} or local
     * public bundle).
     */
    public static byte[] extractSigningPointFromSecMpPublicIdentity(byte[] secMpPublicIdentity) throws Exception {
        IdsMessageProtectionIdentity.validatePublic(secMpPublicIdentity);
        ASN1Sequence seq = ASN1Sequence.getInstance(ASN1Primitive.fromByteArray(secMpPublicIdentity));
        ASN1TaggedObject item = ASN1TaggedObject.getInstance(seq.getObjectAt(0));
        if (item.getTagNo() != 1 || item.getTagClass() != 0x80) {
            throw new IllegalArgumentException("Unexpected SecMP signing key tag");
        }
        byte[] octets = ASN1OctetString.getInstance(item, false).getOctets();
        if (octets.length != 67 || (((octets[0] & 0xFF) << 8) | (octets[1] & 0xFF)) != 65) {
            throw new IllegalArgumentException("Invalid SecMP P-256 signing point prefix");
        }
        byte[] point65 = Arrays.copyOfRange(octets, 2, octets.length);
        validateUncompressedP256Point(point65, "SecMP");
        return point65;
    }

    /** Serializes a 65-byte P-256 signing point into Apple's {@code SecOTRPublicIdentity} DER format. */
    public static byte[] encodeSecOtrPublicIdentity(byte[] signingPoint65, boolean includeSupportsHashesTag) {
        validateUncompressedP256Point(signingPoint65, "SecOTR");
        if (!includeSupportsHashesTag) {
            byte[] out = new byte[71];
            out[0] = 0x30;
            out[1] = 0x45; // 69 bytes
            out[2] = (byte) 0x81; // [1] IMPLICIT
            out[3] = 0x43; // 67 bytes
            out[4] = 0x00;
            out[5] = 0x41; // 65 bytes
            System.arraycopy(signingPoint65, 0, out, 6, 65);
            return out;
        }
        byte[] out = new byte[74];
        out[0] = 0x30;
        out[1] = 0x48; // 72 bytes
        out[2] = (byte) 0x81; // [1] IMPLICIT
        out[3] = 0x43; // 67 bytes
        out[4] = 0x00;
        out[5] = 0x41; // 65 bytes
        System.arraycopy(signingPoint65, 0, out, 6, 65);
        out[71] = (byte) 0x83; // [3] IMPLICIT SupportsHashes
        out[72] = 0x01;
        out[73] = (byte) 0xFF;
        return out;
    }

    public synchronized AuthState state() {
        return state;
    }

    public synchronized boolean isReady() {
        return !closed && state == AuthState.DONE && myKey != null && theirKey != null;
    }

    public synchronized void reset() {
        requireOpen();
        state = AuthState.IDLE;
        receivedDhMessage = wipeNull(receivedDhMessage);
        receivedDhKeyMessage = wipeNull(receivedDhKeyMessage);
        myKeyId = 0;
        if (myKey != null) {
            myKey.close();
            myKey = null;
        }
        if (myNextKey != null) {
            myNextKey.close();
            myNextKey = null;
        }
        theirKeyId = 0;
        theirKey = null;
        theirPreviousKey = null;
        Arrays.fill(rKey, (byte) 0);
        clearKeyCache();
    }

    /** Generates an initiating AKE {@code DHMessage (0x02)} packet (matching {@code SecOTRSAppendStartPacket}). */
    public synchronized byte[] createStartPacket() throws Exception {
        requireOpen();
        state = AuthState.AWAITING_DH_KEY;
        initMyDhKeys();
        random.nextBytes(rKey);
        return buildDhCommitMessage();
    }

    /**
     * Processes an inbound AKE negotiation packet ({@code 0x02}, {@code 0x0A}, {@code 0x11}, {@code 0x12}).
     *
     * @return the outbound AKE response packet bytes, or an empty {@code byte[0]} when no reply is needed
     *         (e.g. after processing the final {@code SignatureMessage 0x12}).
     */
    public synchronized byte[] processNegotiationPacket(byte[] incomingPacket) throws Exception {
        requireOpen();
        if (incomingPacket == null || incomingPacket.length < 3) {
            throw new IllegalArgumentException("Empty or truncated SecOTR AKE packet");
        }
        byte[] decoded = unwrapOptionalAsciiArmor(incomingPacket);
        Cursor cur = new Cursor(decoded);
        int version = cur.readU16();
        if (version != OTR_VERSION) {
            throw new IllegalArgumentException("Unsupported SecOTR version: " + version);
        }
        int msgType = cur.readU8();
        return switch (msgType) {
            case MSG_DH_COMMIT -> processDhCommit(decoded);
            case MSG_DH_KEY -> processDhKey(decoded, cur);
            case MSG_REVEAL_SIGNATURE -> processRevealSignature(cur);
            case MSG_SIGNATURE -> processSignature(cur);
            default -> throw new IllegalArgumentException("Unexpected SecOTR AKE packet type: 0x"
                    + Integer.toHexString(msgType));
        };
    }

    /** Encrypts and authenticates a payload (matching {@code SecOTRSSignAndProtectMessage}). */
    public synchronized byte[] signAndProtectMessage(byte[] plaintext) throws Exception {
        requireOpen();
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext is null");
        }
        if (state != AuthState.DONE || myKey == null || theirKey == null) {
            throw new IllegalStateException("SecOTR session is not ready (state=" + state + ")");
        }
        CacheEntry entry = findOrCreateKeys(myKey, theirKey);
        entry.sendCounter++;
        long counter = entry.sendCounter;
        if (useCompactFormat) {
            return buildCompactDataMessage(plaintext, entry, counter);
        }
        return buildStandardDataMessage(plaintext, entry, counter);
    }

    /** Verifies MAC and decrypts an inbound SecOTR data message (matching {@code SecOTRSVerifyAndExposeMessage}). */
    public synchronized byte[] verifyAndExposeMessage(byte[] incomingMessage) throws Exception {
        requireOpen();
        if (incomingMessage == null || incomingMessage.length == 0) {
            throw new IllegalArgumentException("Empty SecOTR data message");
        }
        if (state != AuthState.DONE || myKey == null || theirKey == null) {
            throw new IllegalStateException("SecOTR session is not ready (state=" + state + ")");
        }
        byte[] decoded = unwrapOptionalAsciiArmor(incomingMessage);
        if (decoded.length >= 3 && decoded[0] == 0x00 && decoded[1] == 0x02 && (decoded[2] & 0xFF) == MSG_DATA) {
            return verifyStandardDataMessage(decoded);
        }
        int first = decoded[0] & 0xFF;
        if (first == MSG_COMPACT_EVEN
                || first == MSG_COMPACT_ODD
                || first == MSG_COMPACT_EVEN_HASHES
                || first == MSG_COMPACT_ODD_HASHES) {
            return verifyCompactDataMessage(decoded);
        }
        throw new IllegalArgumentException("Unsupported SecOTR data message header byte: 0x"
                + Integer.toHexString(first));
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        state = AuthState.IDLE;
        receivedDhMessage = wipeNull(receivedDhMessage);
        receivedDhKeyMessage = wipeNull(receivedDhKeyMessage);
        if (myKey != null) {
            myKey.close();
            myKey = null;
        }
        if (myNextKey != null) {
            myNextKey.close();
            myNextKey = null;
        }
        theirKey = null;
        theirPreviousKey = null;
        Arrays.fill(rKey, (byte) 0);
        Arrays.fill(localSigningPoint65, (byte) 0);
        Arrays.fill(peerSigningPoint65, (byte) 0);
        clearKeyCache();
    }

    // ---- AKE state machine ----

    private byte[] processDhCommit(byte[] incomingPacket) throws Exception {
        // Validate structure before mutating state
        byte[] peerGxHash = extractGxHashFromDhCommit(incomingPacket);
        if (state == AuthState.AWAITING_DH_KEY) {
            byte[] myCommit = buildDhCommitMessage();
            byte[] myGxHash = extractGxHashFromDhCommit(myCommit);
            if (compareUnsigned(myGxHash, peerGxHash) > 0) {
                // Our GX hash is larger: resend our DH Commit to resolve simultaneous-start tie
                receivedDhMessage = wipeNull(receivedDhMessage);
                return myCommit;
            }
            // Fall through: peer wins tie, we act as responder
        }
        if (state != AuthState.AWAITING_REVEAL_SIGNATURE) {
            initMyDhKeys();
        }
        byte[] dhKeyReply = buildDhKeyMessage();
        receivedDhMessage = wipeNull(receivedDhMessage);
        receivedDhMessage = incomingPacket.clone();
        state = AuthState.AWAITING_REVEAL_SIGNATURE;
        return dhKeyReply;
    }

    private byte[] processDhKey(byte[] incomingPacket, Cursor cur) throws Exception {
        PublicDhKey peerInitialKey = readSerializedPublicDhKey(cur);
        switch (state) {
            case AWAITING_DH_KEY -> {
                setupInitialRemoteKey(peerInitialKey);
                receivedDhKeyMessage = wipeNull(receivedDhKeyMessage);
                receivedDhKeyMessage = incomingPacket.clone();
                byte[] revealSig = buildRevealSignatureMessage();
                state = AuthState.AWAITING_SIGNATURE;
                return revealSig;
            }
            case AWAITING_SIGNATURE -> {
                if (receivedDhKeyMessage != null && Arrays.equals(incomingPacket, receivedDhKeyMessage)) {
                    // Identical retransmitted DHKey -> resend RevealSignature
                    setupInitialRemoteKey(peerInitialKey);
                    return buildRevealSignatureMessage();
                }
                return new byte[0];
            }
            case IDLE, DONE, AWAITING_REVEAL_SIGNATURE -> {
                return new byte[0];
            }
            default -> throw new IllegalStateException("Invalid SecOTR AKE state: " + state);
        }
    }

    private byte[] processRevealSignature(Cursor cur) throws Exception {
        if (state != AuthState.AWAITING_REVEAL_SIGNATURE) {
            return new byte[0];
        }
        if (receivedDhMessage == null) {
            throw new IllegalStateException("Missing prior DHCommit packet");
        }
        int rLen = cur.readU32Int();
        if (rLen != AUTH_KEY_BYTES) {
            throw new IllegalArgumentException("Unexpected SecOTR r length: " + rLen);
        }
        byte[] revealedR = cur.readBytes(AUTH_KEY_BYTES);
        System.arraycopy(revealedR, 0, rKey, 0, AUTH_KEY_BYTES);
        Arrays.fill(revealedR, (byte) 0);

        // Decrypt gxDATA from receivedDhMessage and verify its SHA-256 hash
        Cursor dhCur = new Cursor(receivedDhMessage);
        if (dhCur.readU16() != OTR_VERSION || dhCur.readU8() != MSG_DH_COMMIT) {
            throw new IllegalArgumentException("Corrupt cached DHCommit header");
        }
        byte[] encGxData = dhCur.readData();
        byte[] expectedGxHash = dhCur.readData();
        if (expectedGxHash.length != 32) {
            throw new IllegalArgumentException("Invalid DHCommit hash length");
        }
        byte[] decGxData = aesCtr(rKey, IV_ZERO, encGxData);
        byte[] actualGxHash = sha256(decGxData);
        if (!MessageDigest.isEqual(expectedGxHash, actualGxHash)) {
            throw new SecurityException("SecOTR DHCommit gx hash verification failed");
        }
        PublicDhKey peerInitialKey = readSerializedPublicDhKey(new Cursor(decGxData));
        setupInitialRemoteKey(peerInitialKey);

        verifySignatureAndMac(false, cur);
        byte[] sigReply = buildSignatureMessage();
        state = AuthState.DONE;
        return sigReply;
    }

    private byte[] processSignature(Cursor cur) throws Exception {
        if (state != AuthState.AWAITING_SIGNATURE) {
            return new byte[0];
        }
        verifySignatureAndMac(true, cur);
        receivedDhKeyMessage = wipeNull(receivedDhKeyMessage);
        state = AuthState.DONE;
        return new byte[0];
    }

    private byte[] buildDhCommitMessage() throws Exception {
        ByteArrayOutputStream gxData = new ByteArrayOutputStream(69);
        writeData(gxData, myKey.publicUncompressed65);
        byte[] gxBytes = gxData.toByteArray();
        byte[] encGx = aesCtr(rKey, IV_ZERO, gxBytes);
        byte[] hashGx = sha256(gxBytes);

        ByteArrayOutputStream out = new ByteArrayOutputStream(3 + 4 + encGx.length + 4 + hashGx.length);
        writeHeader(out, MSG_DH_COMMIT);
        writeData(out, encGx);
        writeData(out, hashGx);
        return out.toByteArray();
    }

    private byte[] buildDhKeyMessage() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(3 + 4 + 65);
        writeHeader(out, MSG_DH_KEY);
        writeData(out, myKey.publicUncompressed65);
        return out.toByteArray();
    }

    private byte[] buildRevealSignatureMessage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(220);
        writeHeader(out, MSG_REVEAL_SIGNATURE);
        writeData(out, rKey);
        appendMacedEncryptedSignature(false, out);
        return out.toByteArray();
    }

    private byte[] buildSignatureMessage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(200);
        writeHeader(out, MSG_SIGNATURE);
        appendMacedEncryptedSignature(true, out);
        return out.toByteArray();
    }

    private void appendMacedEncryptedSignature(boolean usePrime, ByteArrayOutputStream out) throws Exception {
        byte[] sMpi = computeAppleReversedEcdhMpi(myKey, theirKey);
        byte[] m1 = null;
        byte[] m2 = null;
        byte[] cKey = null;
        byte[] mb = null;
        byte[] xb = null;
        try {
            m1 = deriveOtr256FromS(usePrime ? KEY_TYPE_M1_PRIME : KEY_TYPE_M1, sMpi);
            m2 = deriveOtr256FromS(usePrime ? KEY_TYPE_M2_PRIME : KEY_TYPE_M2, sMpi);
            // Both c and c' use hashBuffer[0..15] in Apple SecOTRMath.c DeriveOTR128BitPairFromS!
            cKey = deriveOtr128FromS(KEY_TYPE_CS, sMpi);

            byte[] mySerializedId = encodeSecOtrPublicIdentity(localSigningPoint65, peerAdvertisedHashes);
            ByteArrayOutputStream pubKeyAndId = new ByteArrayOutputStream(2 + 4 + mySerializedId.length + 4);
            writeU16(pubKeyAndId, PUBKEY_TYPE_APPLE_CUSTOM);
            writeData(pubKeyAndId, mySerializedId);
            writeU32(pubKeyAndId, myKeyId);
            byte[] pubKeyAndIdBytes = pubKeyAndId.toByteArray();

            ByteArrayOutputStream mbInput = new ByteArrayOutputStream(69 + 69 + pubKeyAndIdBytes.length);
            writeData(mbInput, myKey.publicUncompressed65);
            writeData(mbInput, theirKey.publicUncompressed65);
            mbInput.write(pubKeyAndIdBytes);
            mb = hmacSha256(m1, mbInput.toByteArray());

            byte[] derSig = localSigner.signSha1Ecdsa(mb);
            if (derSig == null || derSig.length == 0 || derSig.length >= 256) {
                throw new IllegalStateException("Invalid ECDSA-SHA1 signature length");
            }
            byte[] lengthPrefixedSig = new byte[1 + derSig.length];
            lengthPrefixedSig[0] = (byte) derSig.length;
            System.arraycopy(derSig, 0, lengthPrefixedSig, 1, derSig.length);

            ByteArrayOutputStream xbBuf = new ByteArrayOutputStream(pubKeyAndIdBytes.length + 4 + lengthPrefixedSig.length);
            xbBuf.write(pubKeyAndIdBytes);
            writeData(xbBuf, lengthPrefixedSig);
            xb = xbBuf.toByteArray();

            byte[] encXb = aesCtr(cKey, IV_ZERO, xb);
            ByteArrayOutputStream encXbBlock = new ByteArrayOutputStream(4 + encXb.length);
            writeData(encXbBlock, encXb);
            byte[] encXbBlockBytes = encXbBlock.toByteArray();

            byte[] fullMac = hmacSha256(m2, encXbBlockBytes);
            out.write(encXbBlockBytes);
            out.write(fullMac, 0, SHA256_HMAC_160_BYTES);
        } finally {
            wipe(sMpi, m1, m2, cKey, mb, xb);
        }
    }

    private void verifySignatureAndMac(boolean usePrime, Cursor cur) throws Exception {
        byte[] sMpi = computeAppleReversedEcdhMpi(myKey, theirKey);
        byte[] m1 = null;
        byte[] m2 = null;
        byte[] cKey = null;
        byte[] xb = null;
        byte[] mb = null;
        try {
            m1 = deriveOtr256FromS(usePrime ? KEY_TYPE_M1_PRIME : KEY_TYPE_M1, sMpi);
            m2 = deriveOtr256FromS(usePrime ? KEY_TYPE_M2_PRIME : KEY_TYPE_M2, sMpi);
            cKey = deriveOtr128FromS(KEY_TYPE_CS, sMpi);

            int blockStart = cur.pos;
            int xbSize = cur.readU32Int();
            if (xbSize <= 4 || xbSize > cur.remaining()) {
                throw new IllegalArgumentException("Invalid SecOTR encrypted signature size: " + xbSize);
            }
            byte[] encXb = cur.readBytes(xbSize);
            if (cur.remaining() < SHA256_HMAC_160_BYTES) {
                throw new IllegalArgumentException("Truncated SecOTR AKE MAC");
            }
            byte[] receivedMac = cur.readBytes(SHA256_HMAC_160_BYTES);

            byte[] encXbBlockBytes = Arrays.copyOfRange(cur.buf, blockStart, blockStart + 4 + xbSize);
            byte[] expectedFullMac = hmacSha256(m2, encXbBlockBytes);
            byte[] expectedMac20 = Arrays.copyOf(expectedFullMac, SHA256_HMAC_160_BYTES);
            if (!MessageDigest.isEqual(expectedMac20, receivedMac)) {
                throw new SecurityException("SecOTR AKE outer HMAC verification failed");
            }

            xb = aesCtr(cKey, IV_ZERO, encXb);
            Cursor xbCur = new Cursor(xb);
            int pubKeyType = xbCur.readU16();
            if (pubKeyType != PUBKEY_TYPE_APPLE_CUSTOM) {
                throw new IllegalArgumentException("Unexpected SecOTR pubKeyType: 0x" + Integer.toHexString(pubKeyType));
            }
            int pubKeySize = xbCur.readU32Int();
            if (pubKeySize < 71 || pubKeySize > xbCur.remaining() - 4) {
                throw new IllegalArgumentException("Invalid SecOTR pubKeySize: " + pubKeySize);
            }
            byte[] pubKeyBytes = xbCur.readBytes(pubKeySize);
            int peerKeyId = xbCur.readU32Int();
            byte[] sigBlob = xbCur.readData();

            // Verify peer public identity matches expected peer signing point
            byte[] expectedNoHashes = encodeSecOtrPublicIdentity(peerSigningPoint65, false);
            byte[] expectedWithHashes = encodeSecOtrPublicIdentity(peerSigningPoint65, true);
            if (MessageDigest.isEqual(pubKeyBytes, expectedNoHashes)) {
                peerAdvertisedHashes = false;
            } else if (MessageDigest.isEqual(pubKeyBytes, expectedWithHashes)) {
                peerAdvertisedHashes = true;
            } else {
                throw new SecurityException("SecOTR peer public identity mismatch");
            }

            // Compute mb = HMAC-SHA256(m1, theirKey || myKey || xb[0 .. 2+4+pubKeySize+4))
            ByteArrayOutputStream mbInput = new ByteArrayOutputStream(69 + 69 + 2 + 4 + pubKeySize + 4);
            writeData(mbInput, theirKey.publicUncompressed65);
            writeData(mbInput, myKey.publicUncompressed65);
            mbInput.write(xb, 0, 2 + 4 + pubKeySize + 4);
            mb = hmacSha256(m1, mbInput.toByteArray());

            // Verify 1-byte length prefix + SHA1withECDSA DER signature
            if (sigBlob.length < 2 || (sigBlob[0] & 0xFF) != sigBlob.length - 1) {
                throw new IllegalArgumentException("Malformed SecOTR ECDSA signature length prefix");
            }
            byte[] derSig = Arrays.copyOfRange(sigBlob, 1, sigBlob.length);
            Signature verifier = Signature.getInstance("SHA1withECDSA", PROVIDER);
            verifier.initVerify(peerSigningPublicKey);
            verifier.update(mb);
            if (!verifier.verify(derSig)) {
                throw new SecurityException("SecOTR AKE ECDSA-SHA1 signature verification failed");
            }
            this.theirKeyId = peerKeyId;
        } finally {
            wipe(sMpi, m1, m2, cKey, xb, mb);
        }
    }

    // ---- Data message encrypt / decrypt ----

    private byte[] buildCompactDataMessage(byte[] plaintext, CacheEntry entry, long counter) throws Exception {
        int typeByte = ((theirKeyId & 1) != 0) ? MSG_COMPACT_ODD : MSG_COMPACT_EVEN;
        byte[] ciphertext = aesCtr(entry.sendEncKey, highHalfIv(counter), plaintext);

        ByteArrayOutputStream out = new ByteArrayOutputStream(1 + 32 + 10 + ciphertext.length + COMPACT_MAC_BYTES);
        out.write(typeByte);
        out.write(myNextKey.compactX32);
        writeLongCompact(out, counter);
        out.write(ciphertext);

        byte[] macInput = out.toByteArray();
        byte[] fullMac = hmacSha1(entry.sendMacKey, macInput);
        out.write(fullMac, 0, COMPACT_MAC_BYTES);
        return out.toByteArray();
    }

    private byte[] buildStandardDataMessage(byte[] plaintext, CacheEntry entry, long counter) throws Exception {
        byte[] ciphertext = aesCtr(entry.sendEncKey, highHalfIv(counter), plaintext);

        ByteArrayOutputStream out = new ByteArrayOutputStream(3 + 1 + 4 + 4 + 4 + 65 + 8 + 4 + ciphertext.length + SHA1_BYTES);
        writeHeader(out, MSG_DATA);
        out.write(0); // flags = 0
        writeU32(out, myKeyId);
        writeU32(out, theirKeyId);
        writeData(out, myNextKey.publicUncompressed65);
        writeU64(out, counter);
        writeData(out, ciphertext);

        byte[] macInput = out.toByteArray();
        byte[] fullMac = hmacSha1(entry.sendMacKey, macInput);
        out.write(fullMac);
        return out.toByteArray();
    }

    private byte[] verifyStandardDataMessage(byte[] decoded) throws Exception {
        Cursor cur = new Cursor(decoded);
        if (cur.readU16() != OTR_VERSION || cur.readU8() != MSG_DATA) {
            throw new IllegalArgumentException("Invalid standard SecOTR DataMessage header");
        }
        int flags = cur.readU8();
        if (flags != 0) {
            throw new IllegalArgumentException("Unsupported SecOTR DataMessage flags: " + flags);
        }
        int msgTheirId = cur.readU32Int();
        int msgMyId = cur.readU32Int();

        PublicDhKey theirKeyForMsg;
        if (msgTheirId == theirKeyId) {
            theirKeyForMsg = theirKey;
        } else if (msgTheirId == theirKeyId - 1 && theirPreviousKey != null) {
            theirKeyForMsg = theirPreviousKey;
        } else {
            throw new SecurityException("SecOTR DataMessage theirKeyId out of window: "
                    + msgTheirId + " (current=" + theirKeyId + ")");
        }

        FullDhKey myKeyForMsg;
        if (msgMyId == myKeyId) {
            myKeyForMsg = myKey;
        } else if (msgMyId == myKeyId + 1 && myNextKey != null) {
            myKeyForMsg = myNextKey;
        } else {
            throw new SecurityException("SecOTR DataMessage myKeyId out of window: "
                    + msgMyId + " (current=" + myKeyId + ")");
        }

        byte[] nextKeyBytes = cur.readData();
        long counter = cur.readU64();
        byte[] ciphertext = cur.readData();
        int macEndOfData = cur.pos;
        if (cur.remaining() < SHA1_BYTES) {
            throw new IllegalArgumentException("Truncated SecOTR DataMessage MAC");
        }
        byte[] receivedMac = cur.readBytes(SHA1_BYTES);

        CacheEntry entry = findOrCreateKeys(myKeyForMsg, theirKeyForMsg);
        if (Long.compareUnsigned(counter, entry.recvCounter) <= 0) {
            throw new SecurityException("SecOTR replay/stale counter: " + counter + " <= " + entry.recvCounter);
        }
        byte[] expectedMac = hmacSha1(entry.recvMacKey, decoded, 0, macEndOfData);
        if (!MessageDigest.isEqual(expectedMac, receivedMac)) {
            throw new SecurityException("SecOTR DataMessage HMAC-SHA1 verification failed");
        }

        byte[] plaintext = aesCtr(entry.recvEncKey, highHalfIv(counter), ciphertext);
        entry.recvCounter = counter;

        PublicDhKey proposedNext = importUncompressedPublicDhKey(nextKeyBytes);
        if (msgTheirId == theirKeyId && !Arrays.equals(proposedNext.keyHash20, theirKey.keyHash20)) {
            acceptNewRemoteKey(proposedNext);
        }
        if (msgMyId == myKeyId + 1) {
            rotateLocalProposedKey();
        }
        return plaintext;
    }

    private byte[] verifyCompactDataMessage(byte[] decoded) throws Exception {
        Cursor cur = new Cursor(decoded);
        int typeByte = cur.readU8();
        boolean useEvenKey = (typeByte == MSG_COMPACT_EVEN || typeByte == MSG_COMPACT_EVEN_HASHES);
        boolean sentHashes = (typeByte == MSG_COMPACT_EVEN_HASHES || typeByte == MSG_COMPACT_ODD_HASHES);

        boolean useCurrentKey = useEvenKey ^ ((myKeyId & 1) != 0);
        FullDhKey myKeyForMsg = useCurrentKey ? myKey : myNextKey;
        if (myKeyForMsg == null) {
            throw new SecurityException("SecOTR missing local DH key for compact message");
        }

        byte[] compactX = cur.readBytes(32);
        PublicDhKey theirProposal = importCompactPublicDhKey(compactX);
        boolean proposalIsNew = !Arrays.equals(theirProposal.keyHash20, theirKey.keyHash20);
        PublicDhKey theirKeyForMsg = proposalIsNew ? theirKey : theirPreviousKey;
        if (theirKeyForMsg == null) {
            throw new SecurityException("SecOTR missing remote DH key for compact message");
        }

        long counter = cur.readLongCompact();
        int trailerBytes = COMPACT_MAC_BYTES + (sentHashes ? 2 * SHA1_BYTES : 0);
        if (cur.remaining() < trailerBytes) {
            throw new IllegalArgumentException("Truncated compact SecOTR message");
        }
        int ciphertextLen = cur.remaining() - trailerBytes;
        int ciphertextStart = cur.pos;
        cur.pos += ciphertextLen;
        if (sentHashes) {
            // Skip senderHash(20) + receiverHash(20); covered by MAC below
            cur.pos += 2 * SHA1_BYTES;
        }
        int macOffset = cur.pos;
        byte[] receivedMac = cur.readBytes(COMPACT_MAC_BYTES);

        CacheEntry entry = findOrCreateKeys(myKeyForMsg, theirKeyForMsg);
        if (Long.compareUnsigned(counter, entry.recvCounter) <= 0) {
            throw new SecurityException("SecOTR compact replay/stale counter: " + counter + " <= " + entry.recvCounter);
        }

        byte[] fullExpectedMac = hmacSha1(entry.recvMacKey, decoded, 0, macOffset);
        byte[] expectedMac16 = Arrays.copyOf(fullExpectedMac, COMPACT_MAC_BYTES);
        if (!MessageDigest.isEqual(expectedMac16, receivedMac)) {
            throw new SecurityException("SecOTR compact HMAC-SHA1 verification failed");
        }

        byte[] ciphertext = Arrays.copyOfRange(decoded, ciphertextStart, ciphertextStart + ciphertextLen);
        byte[] plaintext = aesCtr(entry.recvEncKey, highHalfIv(counter), ciphertext);
        entry.recvCounter = counter;

        if (proposalIsNew) {
            acceptNewRemoteKey(theirProposal);
        }
        if (!useCurrentKey) {
            rotateLocalProposedKey();
        }
        return plaintext;
    }

    // ---- DH Ratchet & Key Cache ----

    private void initMyDhKeys() throws Exception {
        if (myKey != null) {
            myKey.close();
        }
        if (myNextKey != null) {
            myNextKey.close();
        }
        myKey = generateCompactDhKey();
        myNextKey = generateCompactDhKey();
        myKeyId = 1;
        clearKeyCache();
    }

    private void setupInitialRemoteKey(PublicDhKey initialKey) {
        clearKeyCache();
        theirPreviousKey = null;
        theirKey = initialKey;
        theirKeyId = 1;
    }

    private void acceptNewRemoteKey(PublicDhKey newKey) {
        if (theirPreviousKey != null) {
            expireCachedKeysForRemote(theirPreviousKey);
        }
        theirPreviousKey = theirKey;
        theirKey = newKey;
        theirKeyId += 1;
    }

    private void rotateLocalProposedKey() throws Exception {
        expireCachedKeysForLocal(myKey);
        myKey.close();
        myKey = myNextKey;
        myNextKey = generateCompactDhKey();
        myKeyId += 1;
    }

    private CacheEntry findOrCreateKeys(FullDhKey local, PublicDhKey remote) throws Exception {
        CacheEntry empty = null;
        for (int i = 0; i < KEY_CACHE_SIZE; i++) {
            CacheEntry slot = keyCache[i];
            if (slot.occupied
                    && MessageDigest.isEqual(slot.fullKeyHash, local.keyHash20)
                    && MessageDigest.isEqual(slot.publicKeyHash, remote.keyHash20)) {
                return slot;
            }
            if (empty == null && !slot.occupied) {
                empty = slot;
            }
        }
        if (empty == null) {
            empty = keyCache[0];
            empty.clear();
        }
        System.arraycopy(local.keyHash20, 0, empty.fullKeyHash, 0, SHA1_BYTES);
        System.arraycopy(remote.keyHash20, 0, empty.publicKeyHash, 0, SHA1_BYTES);
        empty.sendCounter = 0L;
        empty.recvCounter = 0L;
        deriveMessageKeys(local, remote, empty);
        empty.occupied = true;
        return empty;
    }

    private void deriveMessageKeys(FullDhKey local, PublicDhKey remote, CacheEntry out) throws Exception {
        byte[] sMpi = computeAppleReversedEcdhMpi(local, remote);
        try {
            boolean myIsGreater = compareUnsigned(local.publicUncompressed65, remote.publicUncompressed65) > 0;
            byte recvByte = (byte) (myIsGreater ? 0x01 : 0x02);
            byte sendByte = (byte) (recvByte ^ 0x03);

            byte[] dataToHash = new byte[1 + sMpi.length];
            System.arraycopy(sMpi, 0, dataToHash, 1, sMpi.length);

            dataToHash[0] = recvByte;
            byte[] recvDigest = sha1(dataToHash);
            System.arraycopy(recvDigest, 0, out.recvEncKey, 0, MSG_KEY_BYTES);
            byte[] recvMac = sha1(out.recvEncKey);
            System.arraycopy(recvMac, 0, out.recvMacKey, 0, MSG_MAC_KEY_BYTES);

            dataToHash[0] = sendByte;
            byte[] sendDigest = sha1(dataToHash);
            System.arraycopy(sendDigest, 0, out.sendEncKey, 0, MSG_KEY_BYTES);
            byte[] sendMac = sha1(out.sendEncKey);
            System.arraycopy(sendMac, 0, out.sendMacKey, 0, MSG_MAC_KEY_BYTES);

            wipe(dataToHash, recvDigest, recvMac, sendDigest, sendMac);
        } finally {
            wipe(sMpi);
        }
    }

    private void expireCachedKeysForLocal(FullDhKey oldLocal) {
        for (CacheEntry slot : keyCache) {
            if (slot.occupied && MessageDigest.isEqual(slot.fullKeyHash, oldLocal.keyHash20)) {
                slot.clear();
            }
        }
    }

    private void expireCachedKeysForRemote(PublicDhKey oldRemote) {
        for (CacheEntry slot : keyCache) {
            if (slot.occupied && MessageDigest.isEqual(slot.publicKeyHash, oldRemote.keyHash20)) {
                slot.clear();
            }
        }
    }

    private void clearKeyCache() {
        for (CacheEntry slot : keyCache) {
            if (slot != null) {
                slot.clear();
            }
        }
    }

    // ---- Elliptic Curve & Apple Crypto Primitives ----

    private FullDhKey generateCompactDhKey() throws Exception {
        BigInteger d;
        do {
            d = new BigInteger(256, random);
        } while (d.signum() <= 0 || d.compareTo(P256_N) >= 0);

        ECPoint q = P256.getG().multiply(d).normalize();
        BigInteger x = q.getAffineXCoord().toBigInteger();
        BigInteger y = q.getAffineYCoord().toBigInteger();
        // Jivsov compact representation (Apple corecrypto ccec_compact_generate_key): require y <= (p-1)/2
        if (y.compareTo(P256_HALF_P) > 0) {
            d = P256_N.subtract(d);
            y = P256_P.subtract(y);
        }
        byte[] x32 = toFixed32(x);
        byte[] y32 = toFixed32(y);
        byte[] pub65 = new byte[65];
        pub65[0] = 0x04;
        System.arraycopy(x32, 0, pub65, 1, 32);
        System.arraycopy(y32, 0, pub65, 33, 32);
        byte[] hash20 = sha1(pub65);
        return new FullDhKey(d, pub65, x32, hash20);
    }

    private static PublicDhKey readSerializedPublicDhKey(Cursor cur) throws Exception {
        byte[] bytes = cur.readData();
        return importUncompressedPublicDhKey(bytes);
    }

    private static PublicDhKey importUncompressedPublicDhKey(byte[] pub65) throws Exception {
        validateUncompressedP256Point(pub65, "DH");
        ECPoint point = P256_CURVE.decodePoint(pub65).normalize();
        if (point.isInfinity() || !point.isValid()) {
            throw new IllegalArgumentException("Invalid P-256 DH public point");
        }
        return new PublicDhKey(point, pub65.clone(), sha1(pub65));
    }

    private static PublicDhKey importCompactPublicDhKey(byte[] compactX32) throws Exception {
        if (compactX32 == null || compactX32.length != 32) {
            throw new IllegalArgumentException("Compact P-256 X coordinate must be 32 bytes");
        }
        BigInteger x = new BigInteger(1, compactX32);
        if (x.compareTo(P256_P) >= 0) {
            throw new IllegalArgumentException("Compact P-256 X coordinate out of field range");
        }
        // y^2 = x^3 + a*x + b (mod p), p == 3 (mod 4) -> y = rhs^((p+1)/4) mod p
        BigInteger rhs = x.modPow(BigInteger.valueOf(3), P256_P)
                .add(P256_A.multiply(x))
                .add(P256_B)
                .mod(P256_P);
        BigInteger y = rhs.modPow(P256_SQRT_EXP, P256_P);
        if (!y.multiply(y).mod(P256_P).equals(rhs)) {
            throw new IllegalArgumentException("Compact P-256 X coordinate is not on curve");
        }
        // Apple corecrypto ccec_compact_import_pub picks y = min(y, p - y) <= (p - 1) / 2
        if (y.compareTo(P256_HALF_P) > 0) {
            y = P256_P.subtract(y);
        }
        ECPoint point = P256_CURVE.createPoint(x, y).normalize();
        if (point.isInfinity() || !point.isValid()) {
            throw new IllegalArgumentException("Reconstructed compact P-256 point is invalid");
        }
        byte[] pub65 = new byte[65];
        pub65[0] = 0x04;
        System.arraycopy(compactX32, 0, pub65, 1, 32);
        System.arraycopy(toFixed32(y), 0, pub65, 33, 32);
        return new PublicDhKey(point, pub65, sha1(pub65));
    }

    /**
     * Computes Apple's {@code AppendMPI(s)} where {@code s} is the byte-reversed 32-byte ECDH
     * X coordinate with leading zero bytes stripped, prefixed by its 4-byte big-endian length.
     */
    private static byte[] computeAppleReversedEcdhMpi(FullDhKey local, PublicDhKey remote) {
        ECPoint shared = remote.point.multiply(local.privateD).normalize();
        if (shared.isInfinity()) {
            throw new SecurityException("ECDH produced point at infinity");
        }
        byte[] ecdhBe = toFixed32(shared.getAffineXCoord().toBigInteger());
        byte[] reversed = new byte[32];
        for (int i = 0; i < 32; i++) {
            reversed[i] = ecdhBe[31 - i];
        }
        int firstNonZero = 0;
        while (firstNonZero < reversed.length && reversed[firstNonZero] == 0) {
            firstNonZero++;
        }
        int len = reversed.length - firstNonZero;
        byte[] mpi = new byte[4 + len];
        mpi[0] = (byte) ((len >>> 24) & 0xFF);
        mpi[1] = (byte) ((len >>> 16) & 0xFF);
        mpi[2] = (byte) ((len >>> 8) & 0xFF);
        mpi[3] = (byte) (len & 0xFF);
        System.arraycopy(reversed, firstNonZero, mpi, 4, len);
        wipe(ecdhBe, reversed);
        return mpi;
    }

    private static byte[] deriveOtr256FromS(int keyTypeByte, byte[] sMpi) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update((byte) keyTypeByte);
        sha256.update(sMpi);
        return sha256.digest();
    }

    private static byte[] deriveOtr128FromS(int keyTypeByte, byte[] sMpi) throws Exception {
        byte[] full = deriveOtr256FromS(keyTypeByte, sMpi);
        try {
            return Arrays.copyOf(full, AUTH_KEY_BYTES);
        } finally {
            Arrays.fill(full, (byte) 0);
        }
    }

    private static byte[] aesCtr(byte[] key16, byte[] iv16, byte[] input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key16, "AES"), new IvParameterSpec(iv16));
        return cipher.doFinal(input);
    }

    private static byte[] highHalfIv(long counter) {
        byte[] iv = new byte[16];
        iv[0] = (byte) ((counter >>> 56) & 0xFF);
        iv[1] = (byte) ((counter >>> 48) & 0xFF);
        iv[2] = (byte) ((counter >>> 40) & 0xFF);
        iv[3] = (byte) ((counter >>> 32) & 0xFF);
        iv[4] = (byte) ((counter >>> 24) & 0xFF);
        iv[5] = (byte) ((counter >>> 16) & 0xFF);
        iv[6] = (byte) ((counter >>> 8) & 0xFF);
        iv[7] = (byte) (counter & 0xFF);
        return iv;
    }

    private static byte[] sha256(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }

    private static byte[] sha1(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(input);
    }

    private static byte[] hmacSha256(byte[] key, byte[] input) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(input);
    }

    private static byte[] hmacSha1(byte[] key, byte[] input) throws Exception {
        return hmacSha1(key, input, 0, input.length);
    }

    private static byte[] hmacSha1(byte[] key, byte[] input, int offset, int length) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        mac.update(input, offset, length);
        return mac.doFinal();
    }

    private static PublicKey decodeP256PublicKey(byte[] point65) throws Exception {
        ECPoint q = P256_CURVE.decodePoint(point65).normalize();
        if (q.isInfinity() || !q.isValid()) {
            throw new IllegalArgumentException("Invalid P-256 public key point");
        }
        return KeyFactory.getInstance("EC", PROVIDER)
                .generatePublic(new org.bouncycastle.jce.spec.ECPublicKeySpec(q, BC_P256_SPEC));
    }

    private static void validateUncompressedP256Point(byte[] point65, String label) {
        if (point65 == null || point65.length != 65 || point65[0] != 0x04) {
            throw new IllegalArgumentException("Invalid " + label + " P-256 uncompressed public point");
        }
        ECPoint q = P256_CURVE.decodePoint(point65).normalize();
        if (q.isInfinity() || !q.isValid()) {
            throw new IllegalArgumentException("Invalid " + label + " P-256 curve point");
        }
    }

    private static byte[] unwrapOptionalAsciiArmor(byte[] raw) {
        if (raw.length >= 6
                && raw[0] == '?' && raw[1] == 'O' && raw[2] == 'T' && raw[3] == 'R' && raw[4] == ':') {
            int dot = -1;
            for (int i = 5; i < raw.length; i++) {
                if (raw[i] == '.') {
                    dot = i;
                    break;
                }
            }
            if (dot > 5) {
                String b64 = new String(raw, 5, dot - 5, StandardCharsets.US_ASCII);
                return Base64.getDecoder().decode(b64);
            }
        }
        return raw;
    }

    private static byte[] extractGxHashFromDhCommit(byte[] dhCommitPacket) {
        Cursor cur = new Cursor(dhCommitPacket);
        if (cur.readU16() != OTR_VERSION || cur.readU8() != MSG_DH_COMMIT) {
            throw new IllegalArgumentException("Invalid SecOTR DHCommit header");
        }
        cur.readData(); // skip encGx
        byte[] hash = cur.readData();
        if (hash.length != 32) {
            throw new IllegalArgumentException("Invalid SecOTR DHCommit hash size: " + hash.length);
        }
        return hash;
    }

    private static int compareUnsigned(byte[] a, byte[] b) {
        int min = Math.min(a.length, b.length);
        for (int i = 0; i < min; i++) {
            int cmp = Integer.compare(a[i] & 0xFF, b[i] & 0xFF);
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    private static byte[] toFixed32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[32];
        int srcPos = raw.length > 32 ? raw.length - 32 : 0;
        int len = raw.length - srcPos;
        System.arraycopy(raw, srcPos, out, 32 - len, len);
        return out;
    }

    private static void writeHeader(ByteArrayOutputStream out, int messageType) {
        writeU16(out, OTR_VERSION);
        out.write(messageType & 0xFF);
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeU64(ByteArrayOutputStream out, long v) {
        out.write((int) ((v >>> 56) & 0xFF));
        out.write((int) ((v >>> 48) & 0xFF));
        out.write((int) ((v >>> 40) & 0xFF));
        out.write((int) ((v >>> 32) & 0xFF));
        out.write((int) ((v >>> 24) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) (v & 0xFF));
    }

    private static void writeData(ByteArrayOutputStream out, byte[] data) {
        writeU32(out, data.length);
        out.write(data, 0, data.length);
    }

    private static void writeLongCompact(ByteArrayOutputStream out, long value) {
        byte[] tmp = new byte[10];
        int idx = tmp.length - 1;
        tmp[idx] = (byte) (value & 0x7F);
        long v = value >>> 7;
        while (v != 0L) {
            tmp[--idx] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(tmp, idx, tmp.length - idx);
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("SecOTR session is closed");
        }
    }

    private static byte[] wipeNull(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
        return null;
    }

    private static void wipe(byte[]... arrays) {
        for (byte[] a : arrays) {
            if (a != null) {
                Arrays.fill(a, (byte) 0);
            }
        }
    }

    private static final class Cursor {
        final byte[] buf;
        int pos;

        Cursor(byte[] buf) {
            this.buf = buf;
        }

        int remaining() {
            return buf.length - pos;
        }

        int readU8() {
            if (remaining() < 1) {
                throw new IllegalArgumentException("Truncated SecOTR u8");
            }
            return buf[pos++] & 0xFF;
        }

        int readU16() {
            if (remaining() < 2) {
                throw new IllegalArgumentException("Truncated SecOTR u16");
            }
            int v = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        int readU32Int() {
            if (remaining() < 4) {
                throw new IllegalArgumentException("Truncated SecOTR u32");
            }
            int v = ((buf[pos] & 0xFF) << 24)
                    | ((buf[pos + 1] & 0xFF) << 16)
                    | ((buf[pos + 2] & 0xFF) << 8)
                    | (buf[pos + 3] & 0xFF);
            pos += 4;
            if (v < 0) {
                throw new IllegalArgumentException("Negative SecOTR u32 length");
            }
            return v;
        }

        long readU64() {
            if (remaining() < 8) {
                throw new IllegalArgumentException("Truncated SecOTR u64");
            }
            long v = ((long) (buf[pos] & 0xFF) << 56)
                    | ((long) (buf[pos + 1] & 0xFF) << 48)
                    | ((long) (buf[pos + 2] & 0xFF) << 40)
                    | ((long) (buf[pos + 3] & 0xFF) << 32)
                    | ((long) (buf[pos + 4] & 0xFF) << 24)
                    | ((long) (buf[pos + 5] & 0xFF) << 16)
                    | ((long) (buf[pos + 6] & 0xFF) << 8)
                    | (long) (buf[pos + 7] & 0xFF);
            pos += 8;
            return v;
        }

        long readLongCompact() {
            long value = 0L;
            int steps = 0;
            while (remaining() > 0 && steps < 10) {
                int b = buf[pos++] & 0xFF;
                value = (value << 7) | (b & 0x7F);
                steps++;
                if ((b & 0x80) == 0) {
                    return value;
                }
            }
            throw new IllegalArgumentException("Truncated or oversized SecOTR compact counter");
        }

        byte[] readBytes(int count) {
            if (count < 0 || remaining() < count) {
                throw new IllegalArgumentException("Truncated SecOTR byte range: " + count);
            }
            byte[] out = Arrays.copyOfRange(buf, pos, pos + count);
            pos += count;
            return out;
        }

        byte[] readData() {
            int len = readU32Int();
            return readBytes(len);
        }
    }
}
