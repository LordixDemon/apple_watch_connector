package dev.applewatchandroid.bridge;

import org.bouncycastle.crypto.digests.SHA1Digest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.modes.CBCBlockCipher;
import org.bouncycastle.crypto.modes.ChaCha20Poly1305;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import org.bouncycastle.math.ec.rfc7748.X25519;
import org.bouncycastle.math.ec.rfc7748.X448;

import javax.crypto.KeyAgreement;
import javax.crypto.interfaces.DHPublicKey;
import javax.crypto.spec.DHParameterSpec;
import javax.crypto.spec.DHPublicKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [EXPERIMENTAL] General RFC 7296 IKEv2 responder and protected-payload inspector for
 * legacy Strategy 3 {@code terminusLink} ({@code 0x0002}) sessions.
 *
 * <p>Supports AES-GCM-16 (128/256), ChaCha20-Poly1305, AES-CBC (128/256) with HMAC-SHA1/256/512,
 * PRF-HMAC-SHA1/SHA256/SHA512, and DH groups 14 (MODP-2048), 19 (ECP-256), 20 (ECP-384),
 * 31 (X25519), and 32 (X448). Only non-secret metadata (payload types, transform IDs, notify
 * codes, and lengths) is exposed in summaries.</p>
 */
final class LegacyTerminusIkeCodec {
    private static final int IKE_HEADER_LEN = 28;
    private static final int EXCHANGE_IKE_SA_INIT = 34;
    private static final int EXCHANGE_IKE_AUTH = 35;
    private static final int FLAG_INITIATOR = 0x08;
    private static final int FLAG_RESPONSE = 0x20;

    private static final int PAYLOAD_NONE = 0;
    private static final int PAYLOAD_SA = 33;
    private static final int PAYLOAD_KE = 34;
    private static final int PAYLOAD_IDI = 35;
    private static final int PAYLOAD_IDR = 36;
    private static final int PAYLOAD_CERT = 37;
    private static final int PAYLOAD_CERTREQ = 38;
    private static final int PAYLOAD_AUTH = 39;
    private static final int PAYLOAD_NONCE = 40;
    private static final int PAYLOAD_NOTIFY = 41;
    private static final int PAYLOAD_DELETE = 42;
    private static final int PAYLOAD_VENDOR_ID = 43;
    private static final int PAYLOAD_TSI = 44;
    private static final int PAYLOAD_TSR = 45;
    private static final int PAYLOAD_SK = 46;
    private static final int PAYLOAD_CP = 47;
    private static final int PAYLOAD_SKF = 53;

    private static final int TX_ENCR = 1;
    private static final int TX_PRF = 2;
    private static final int TX_INTEG = 3;
    private static final int TX_DH = 4;

    private static final int ENCR_AES_CBC = 12;
    private static final int ENCR_AES_GCM_16 = 20;
    private static final int ENCR_CHACHA20_POLY1305 = 28;

    private static final int PRF_HMAC_SHA1 = 2;
    private static final int PRF_HMAC_SHA2_256 = 5;
    private static final int PRF_HMAC_SHA2_512 = 7;

    private static final int INTEG_AUTH_HMAC_SHA1_96 = 2;
    private static final int INTEG_AUTH_HMAC_SHA2_256_128 = 12;
    private static final int INTEG_AUTH_HMAC_SHA2_512_256 = 14;

    private static final int DH_MODP_2048 = 14;
    private static final int DH_ECP_256 = 19;
    private static final int DH_ECP_384 = 20;
    private static final int DH_CURVE_25519 = 31;
    private static final int DH_CURVE_448 = 32;

    // RFC 3526 Group 14 (2048-bit MODP) prime, generator = 2.
    private static final BigInteger MODP_2048_PRIME = new BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1"
                    + "29024E088A67CC74020BBEA63B139B22514A08798E3404DD"
                    + "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245"
                    + "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
                    + "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D"
                    + "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F"
                    + "83655D23DCA3AD961C62F356208552BB9ED529077096966D"
                    + "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
                    + "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9"
                    + "DE2BCBF6955817183995497CEA956AE515D2261898FA0510"
                    + "15728E5A8AACAA68FFFFFFFFFFFFFFFF", 16);

    private record Transform(int type, int id, int keyBits, byte[] rawAttr) {}
    private record Proposal(int number, int protocolId, byte[] spi, List<Transform> transforms) {}
    private record SelectedSuite(
            int proposalNumber,
            int encrId,
            int encrKeyBytes,
            int encrSaltBytes,
            boolean aead,
            int prfId,
            int prfBytes,
            int integId,
            int integKeyBytes,
            int integIcvBytes,
            int dhGroup,
            List<Transform> selectedTransforms) {}

    record ProtectedSduOutcome(
            String summary,
            String authMatchLabel,
            byte[] relayResponseFrame,
            boolean childSaEstablished) {
        void wipeResponse() {
            if (relayResponseFrame != null) {
                Arrays.fill(relayResponseFrame, (byte) 0);
            }
        }
    }

    record NotifyItem(int type, byte[] data) {
        void wipe() {
            if (data != null) {
                Arrays.fill(data, (byte) 0);
            }
        }
    }

    record DecryptedPacket(
            int exchange,
            int flags,
            int msgId,
            int firstInnerPayload,
            byte[] plaintext) {
        void wipe() {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    static final class ResponderSession implements AutoCloseable {
        private final byte[] initiatorSpi;
        private final byte[] responderSpi;
        private final SelectedSuite suite;
        private final byte[] initiatorSaInitRaw;
        private final byte[] responderSaInitRaw;
        private final byte[] initiatorNonce;
        private final byte[] responderNonce;
        private final byte[] skD;
        private final byte[] skAi;
        private final byte[] skAr;
        private final byte[] skEi;
        private final byte[] skEr;
        private final byte[] skPi;
        private final byte[] skPr;
        private final byte[] relayResponseFrame;
        private final String summary;
        private static final int MAX_PENDING_SKF_MESSAGES = 8;

        private static final class SkfAssembly {
            final byte[][] fragments;
            int firstInnerPayload;

            SkfAssembly(int totalFragments) {
                this.fragments = new byte[totalFragments][];
            }

            void wipe() {
                for (byte[] f : fragments) {
                    if (f != null) Arrays.fill(f, (byte) 0);
                }
            }
        }

        private final Map<Integer, SkfAssembly> pendingSkfByMsgId = new LinkedHashMap<>();
        private boolean ikeAuthResponded;
        private byte[] initiatorChildSpi;
        private byte[] responderChildSpi;
        private int childEncrId;
        private int childKeyBytes;
        private byte[] childKeyMatI2R;
        private byte[] childKeyMatR2I;
        private boolean closed;

        private ResponderSession(
                byte[] initiatorSpi,
                byte[] responderSpi,
                SelectedSuite suite,
                byte[] initiatorSaInitRaw,
                byte[] responderSaInitRaw,
                byte[] initiatorNonce,
                byte[] responderNonce,
                byte[] skD,
                byte[] skAi,
                byte[] skAr,
                byte[] skEi,
                byte[] skEr,
                byte[] skPi,
                byte[] skPr,
                byte[] relayResponseFrame,
                String summary) {
            this.initiatorSpi = initiatorSpi;
            this.responderSpi = responderSpi;
            this.suite = suite;
            this.initiatorSaInitRaw = initiatorSaInitRaw;
            this.responderSaInitRaw = responderSaInitRaw;
            this.initiatorNonce = initiatorNonce;
            this.responderNonce = responderNonce;
            this.skD = skD;
            this.skAi = skAi;
            this.skAr = skAr;
            this.skEi = skEi;
            this.skEr = skEr;
            this.skPi = skPi;
            this.skPr = skPr;
            this.relayResponseFrame = relayResponseFrame;
            this.summary = summary;
        }

        byte[] relayResponseFrame() {
            requireOpen();
            return relayResponseFrame.clone();
        }

        String summary() {
            requireOpen();
            return summary;
        }

        String acceptProtectedInitiatorSdu(byte[] relaySdu) {
            ProtectedSduOutcome out = acceptProtectedInitiatorSdu(null, relaySdu, null);
            return out == null ? null : out.summary();
        }

        /**
         * Accepts one inbound NetworkRelay type-4 IKEv2 SDU (handling SK or SKF fragments),
         * decrypts the completed protected message using {@code SK_ei}/{@code SK_ai}, attempts
         * PSK AUTH identification when {@code EXCHANGE_IKE_AUTH}, and builds an {@code IKE_AUTH}
         * response + Child SA key schedule when matched.
         */
        ProtectedSduOutcome acceptProtectedInitiatorSdu(
                SecureRandom random, byte[] relaySdu, LegacyTerminusPskAuth.Material authMaterial) {
            return acceptProtectedInitiatorSdu(random, relaySdu, authMaterial, List.of());
        }

        ProtectedSduOutcome acceptProtectedInitiatorSdu(
                SecureRandom random,
                byte[] relaySdu,
                LegacyTerminusPskAuth.Material authMaterial,
                List<NotifyItem> extraResponderNotifies) {
            requireOpen();
            DecryptedPacket dec = decryptProtectedInitiatorPacket(relaySdu);
            if (dec == null) {
                return null;
            }
            try {
                if (dec.exchange() == -1) {
                    return new ProtectedSduOutcome(
                            String.format(Locale.US, "exchange=%d flags=0x%02X msgId=%d firstPayload=%d(unencrypted)",
                                    dec.plaintext().length > 0 ? dec.plaintext()[0] & 0xff : -1,
                                    dec.flags(), dec.msgId(), dec.firstInnerPayload()),
                            null, null, false);
                }
                return handleDecryptedMessage(
                        random, dec.exchange(), dec.flags(), dec.msgId(),
                        dec.firstInnerPayload(), dec.plaintext(), authMaterial, extraResponderNotifies);
            } finally {
                dec.wipe();
            }
        }

        byte[] initiatorSpi() {
            requireOpen();
            return initiatorSpi.clone();
        }

        byte[] initiatorSaInitRaw() {
            requireOpen();
            return initiatorSaInitRaw.clone();
        }

        byte[] responderSaInitRaw() {
            requireOpen();
            return responderSaInitRaw.clone();
        }

        boolean ikeAuthResponded() {
            requireOpen();
            return ikeAuthResponded;
        }

        IkeV2SessionCrypto.IkeSaKeys toIkeSaKeys() {
            requireOpen();
            // The protected-packet crypto only implements 256-bit AEAD
            // (AES-256-GCM-16 or ChaCha20-Poly1305).
            if (!suite.aead || suite.encrKeyBytes != 32) {
                throw new IllegalArgumentException(
                        "Unsupported IKE encryption suite: " + suite.encrId);
            }
            return new IkeV2SessionCrypto.IkeSaKeys(
                    skD, skEi, skEr, skPi, skPr,
                    initiatorSpi, responderSpi, initiatorNonce, responderNonce,
                    suite.encrId == ENCR_CHACHA20_POLY1305);
        }

        DecryptedPacket decryptProtectedInitiatorPacket(byte[] relaySdu) {
            requireOpen();
            byte[] ike = extractRelayIkePacket(relaySdu);
            if (ike.length < IKE_HEADER_LEN) {
                throw new IllegalArgumentException("Inbound protected IKE packet too short: " + ike.length);
            }
            byte[] initSpi = Arrays.copyOfRange(ike, 0, 8);
            byte[] respSpi = Arrays.copyOfRange(ike, 8, 16);
            if (!Arrays.equals(initSpi, initiatorSpi) || !Arrays.equals(respSpi, responderSpi)) {
                throw new IllegalArgumentException("Inbound IKE SPI mismatch");
            }
            int firstPayload = ike[16] & 0xff;
            int exchange = ike[18] & 0xff;
            int flags = ike[19] & 0xff;
            int msgId = be32(ike, 20);
            int totalLen = be32(ike, 24);
            if (totalLen != ike.length) {
                throw new IllegalArgumentException("Inbound IKE length mismatch: hdr=" + totalLen + " actual=" + ike.length);
            }
            if (firstPayload == PAYLOAD_SK) {
                DecryptedMessage dec = decryptProtectedPacket(ike, false);
                return new DecryptedPacket(exchange, flags, msgId, dec.firstInnerPayload, dec.plaintext);
            }
            if (firstPayload == PAYLOAD_SKF) {
                if (ike.length < IKE_HEADER_LEN + 8) {
                    throw new IllegalArgumentException("Truncated SKF payload");
                }
                int fragNum = be16(ike, IKE_HEADER_LEN + 4);
                int totalFrags = be16(ike, IKE_HEADER_LEN + 6);
                if (fragNum < 1 || totalFrags < 1 || fragNum > totalFrags || totalFrags > 32) {
                    throw new IllegalArgumentException("Invalid SKF fragment indices " + fragNum + "/" + totalFrags);
                }
                DecryptedMessage dec = decryptProtectedPacket(ike, true);
                SkfAssembly assembly = pendingSkfByMsgId.get(msgId);
                if (assembly == null) {
                    if (pendingSkfByMsgId.size() >= MAX_PENDING_SKF_MESSAGES) {
                        var eldest = pendingSkfByMsgId.entrySet().iterator();
                        if (eldest.hasNext()) {
                            eldest.next().getValue().wipe();
                            eldest.remove();
                        }
                    }
                    assembly = new SkfAssembly(totalFrags);
                    pendingSkfByMsgId.put(msgId, assembly);
                }
                if (assembly.fragments.length != totalFrags) {
                    Arrays.fill(dec.plaintext, (byte) 0);
                    throw new IllegalArgumentException("Mismatched SKF total fragments");
                }
                if (fragNum == 1) {
                    // RFC 7383 §2.5.3: only Fragment #1 carries the Next Payload type for the reassembled message.
                    assembly.firstInnerPayload = dec.firstInnerPayload;
                }
                if (assembly.fragments[fragNum - 1] != null) {
                    Arrays.fill(assembly.fragments[fragNum - 1], (byte) 0);
                }
                assembly.fragments[fragNum - 1] = dec.plaintext;
                for (byte[] slot : assembly.fragments) {
                    if (slot == null) {
                        return null;
                    }
                }
                pendingSkfByMsgId.remove(msgId);
                ByteArrayOutputStream combined = new ByteArrayOutputStream();
                for (byte[] slot : assembly.fragments) {
                    combined.writeBytes(slot);
                    Arrays.fill(slot, (byte) 0);
                }
                return new DecryptedPacket(exchange, flags, msgId, assembly.firstInnerPayload, combined.toByteArray());
            }
            return new DecryptedPacket(-1, flags, msgId, firstPayload, new byte[]{(byte) exchange});
        }

        byte[] encryptProtectedResponderRelaySdu(
                SecureRandom random,
                int exchangeType,
                int msgId,
                int firstInnerPayload,
                byte[] plaintext) {
            requireOpen();
            byte[] ike = encryptProtectedPacket(random, exchangeType, FLAG_RESPONSE, msgId, plaintext, firstInnerPayload);
            try {
                return NetworkRelayPacketCodec.encodeIke(ike);
            } finally {
                Arrays.fill(ike, (byte) 0);
            }
        }

        private ProtectedSduOutcome handleDecryptedMessage(
                SecureRandom random,
                int exchange,
                int flags,
                int msgId,
                int firstInnerPayload,
                byte[] plaintext,
                LegacyTerminusPskAuth.Material authMaterial,
                List<NotifyItem> extraResponderNotifies) {
            String baseSummary = formatProtectedSummary(exchange, flags, msgId, firstInnerPayload, plaintext);
            if (exchange != EXCHANGE_IKE_AUTH || (flags & FLAG_INITIATOR) == 0 || ikeAuthResponded) {
                return new ProtectedSduOutcome(baseSummary, null, null, false);
            }
            AuthInspection inspection = inspectIkeAuthPayloads(firstInnerPayload, plaintext);
            if (inspection == null || inspection.authMethod != 2
                    || inspection.idiBody == null || inspection.authMac == null) {
                if (inspection != null) inspection.wipe();
                return new ProtectedSduOutcome(baseSummary, null, null, false);
            }
            LegacyTerminusPskAuth.MatchOutcome matchOutcome = null;
            try {
                matchOutcome = LegacyTerminusPskAuth.findMatchingPsk(
                        (k, d) -> computePrf(suite.prfId, k, d),
                        skPi,
                        skPr,
                        initiatorSaInitRaw,
                        responderNonce,
                        inspection.idiBody,
                        inspection.idrBody,
                        inspection.authMac,
                        authMaterial);
                if (matchOutcome.match() == null) {
                    return new ProtectedSduOutcome(
                            baseSummary + " authMatch=NONE(tested=" + matchOutcome.candidatesTested() + ")",
                            null, null, false);
                }
                String label = matchOutcome.match().label;
                if (random == null) {
                    return new ProtectedSduOutcome(baseSummary + " authMatch=" + label, label, null, false);
                }
                byte[] idrBody = inspection.idrBody != null ? inspection.idrBody : inspection.idiBody;
                byte[] respAuthMac = LegacyTerminusPskAuth.computeResponderAuthMac(
                        (k, d) -> computePrf(suite.prfId, k, d),
                        matchOutcome.match().psk,
                        matchOutcome.match().variant,
                        skPr,
                        responderSaInitRaw,
                        initiatorNonce,
                        idrBody);
                ChildProposalChoice childChoice = selectChildProposal(inspection.saProposals);
                byte[] respChildSpi = null;
                boolean childEstablished = false;
                if (childChoice != null) {
                    respChildSpi = new byte[4];
                    do {
                        random.nextBytes(respChildSpi);
                    } while (isAllZero(respChildSpi));
                    childEstablished = deriveChildSaKeys(childChoice, respChildSpi);
                }
                byte[] respPlaintext = buildIkeAuthResponderPlaintext(
                        idrBody, respAuthMac, inspection.notifies, childChoice, respChildSpi,
                        inspection.tsiBody, inspection.tsrBody, extraResponderNotifies);
                byte[] respIke = encryptProtectedPacket(
                        random, EXCHANGE_IKE_AUTH, FLAG_RESPONSE, msgId,
                        respPlaintext, inspection.firstNotifyOrIdr(idrBody, inspection.notifies));
                byte[] relayResp = NetworkRelayPacketCodec.encodeIke(respIke);
                ikeAuthResponded = true;
                Arrays.fill(respAuthMac, (byte) 0);
                Arrays.fill(respPlaintext, (byte) 0);
                Arrays.fill(respIke, (byte) 0);
                return new ProtectedSduOutcome(
                        baseSummary + " authMatch=" + label + " childSa=" + childEstablished,
                        label,
                        relayResp,
                        childEstablished);
            } finally {
                if (matchOutcome != null && matchOutcome.match() != null) {
                    matchOutcome.match().close();
                }
                inspection.wipe();
            }
        }

        private boolean deriveChildSaKeys(ChildProposalChoice childChoice, byte[] respSpi) {
            byte[] seed = concatenate(initiatorNonce, responderNonce);
            int dirLen = childChoice.keyBytes + childChoice.saltBytes;
            byte[] keymat = prfPlus(suite.prfId, skD, seed, dirLen * 2);
            try {
                this.initiatorChildSpi = childChoice.initiatorSpi.clone();
                this.responderChildSpi = respSpi.clone();
                this.childEncrId = childChoice.encrId;
                this.childKeyBytes = childChoice.keyBytes;
                this.childKeyMatI2R = Arrays.copyOfRange(keymat, 0, dirLen);
                this.childKeyMatR2I = Arrays.copyOfRange(keymat, dirLen, dirLen * 2);
                return true;
            } finally {
                Arrays.fill(seed, (byte) 0);
                Arrays.fill(keymat, (byte) 0);
            }
        }

        /** Non-secret diagnostic inspection of inbound non-IKE NetworkRelay SDUs once Child SA is up. */
        String inspectInboundDataSdu(byte[] relaySdu) {
            requireOpen();
            if (relaySdu == null || relaySdu.length < 3 || childKeyMatI2R == null || responderChildSpi == null) {
                return null;
            }
            int relayType = relaySdu[0] & 0xff;
            int relayLen = be16(relaySdu, 1);
            if (3 + relayLen > relaySdu.length) {
                return "relayType=" + relayType + " truncated";
            }
            byte[] body = Arrays.copyOfRange(relaySdu, 3, Math.min(relaySdu.length, 3 + relayLen));
            try {
                int espOff = -1;
                if (relayType == NetworkRelayPacketCodec.TYPE_UNCOMPRESSED_IP && body.length >= 48
                        && ((body[0] & 0xf0) >>> 4) == 6 && (body[6] & 0xff) == 50) {
                    espOff = 40;
                } else if (relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP
                        || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_ECT0
                        || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C
                        || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C_ECT0) {
                    espOff = 0;
                }
                if (espOff < 0 || body.length < espOff + 8 + 16) {
                    return "relayType=" + relayType + " bodyLen=" + body.length + " (not direct ESP)";
                }
                byte[] esp = Arrays.copyOfRange(body, espOff, body.length);
                boolean spiMatch = Arrays.equals(Arrays.copyOfRange(esp, 0, 4), responderChildSpi);
                long seq = ((esp[4] & 0xffL) << 24) | ((esp[5] & 0xffL) << 16)
                        | ((esp[6] & 0xffL) << 8) | (esp[7] & 0xffL);
                if (!spiMatch) {
                    return "relayType=" + relayType + " espLen=" + esp.length + " spiMatch=false seq=" + seq;
                }
                if (childEncrId == 30) { // AES-GCM-16-IIV
                    byte[] aad = Arrays.copyOfRange(esp, 0, 8);
                    byte[] ct = Arrays.copyOfRange(esp, 8, esp.length);
                    byte[] iv = new byte[]{
                            0, 0, 0, 0,
                            esp[4], esp[5], esp[6], esp[7]
                    };
                    byte[] pt = aeadTransform(false, ENCR_AES_GCM_16, childKeyMatI2R, iv, aad, ct);
                    try {
                        if (pt.length < 2) {
                            return "ESP(IIV) seq=" + seq + " decrypted truncated len=" + pt.length;
                        }
                        int padLen = pt[pt.length - 2] & 0xff;
                        int nextHdr = pt[pt.length - 1] & 0xff;
                        int payloadLen = Math.max(0, pt.length - 2 - padLen);
                        return "ESP(IIV) DECRYPTED OK seq=" + seq + " nextHdr=" + nextHdr + " payloadLen=" + payloadLen;
                    } finally {
                        Arrays.fill(pt, (byte) 0);
                    }
                } else if (childEncrId == ENCR_AES_GCM_16 && esp.length >= 8 + 8 + 16) {
                    byte[] aad = Arrays.copyOfRange(esp, 0, 8);
                    byte[] iv = Arrays.copyOfRange(esp, 8, 16);
                    byte[] ct = Arrays.copyOfRange(esp, 16, esp.length);
                    byte[] pt = aeadTransform(false, ENCR_AES_GCM_16, childKeyMatI2R, iv, aad, ct);
                    try {
                        int padLen = pt.length >= 2 ? (pt[pt.length - 2] & 0xff) : 0;
                        int nextHdr = pt.length >= 1 ? (pt[pt.length - 1] & 0xff) : -1;
                        return "ESP(GCM16) DECRYPTED OK seq=" + seq + " nextHdr=" + nextHdr
                                + " payloadLen=" + Math.max(0, pt.length - 2 - padLen);
                    } finally {
                        Arrays.fill(pt, (byte) 0);
                    }
                }
                return "relayType=" + relayType + " spiMatch=true encrId=" + childEncrId + " seq=" + seq;
            } catch (Exception e) {
                return "relayType=" + relayType + " espInspectErr=" + e.getMessage();
            } finally {
                Arrays.fill(body, (byte) 0);
            }
        }

        private byte[] encryptProtectedPacket(
                SecureRandom random,
                int exchangeType,
                int flags,
                int msgId,
                byte[] plaintext,
                int firstInnerPayload) {
            byte[] padded = Arrays.copyOf(plaintext, plaintext.length + 1);
            padded[padded.length - 1] = 0; // pad length = 0
            try {
                if (suite.aead) {
                    int ivLen = 8;
                    int tagLen = 16;
                    byte[] iv = new byte[ivLen];
                    random.nextBytes(iv);
                    int skPayloadLen = 4 + ivLen + padded.length + tagLen;
                    int totalLen = IKE_HEADER_LEN + skPayloadLen;
                    ByteArrayOutputStream aadStream = new ByteArrayOutputStream(IKE_HEADER_LEN + 4);
                    aadStream.writeBytes(initiatorSpi);
                    aadStream.writeBytes(responderSpi);
                    aadStream.write(PAYLOAD_SK);
                    aadStream.write(0x20);
                    aadStream.write(exchangeType);
                    aadStream.write(flags);
                    writeBe32(aadStream, msgId);
                    writeBe32(aadStream, totalLen);
                    aadStream.write(firstInnerPayload);
                    aadStream.write(0);
                    writeBe16(aadStream, skPayloadLen);
                    byte[] aad = aadStream.toByteArray();
                    byte[] ct = aeadTransform(true, suite.encrId, skEr, iv, aad, padded);
                    ByteArrayOutputStream out = new ByteArrayOutputStream(totalLen);
                    out.writeBytes(aad);
                    out.writeBytes(iv);
                    out.writeBytes(ct);
                    return out.toByteArray();
                }
                // AES-CBC + HMAC
                int padNeeded = (16 - ((plaintext.length + 1) & 15)) & 15;
                byte[] cbcPlain = Arrays.copyOf(plaintext, plaintext.length + padNeeded + 1);
                cbcPlain[cbcPlain.length - 1] = (byte) padNeeded;
                byte[] iv = new byte[16];
                random.nextBytes(iv);
                byte[] ct = aesCbcCrypt(true, skEr, iv, cbcPlain);
                Arrays.fill(cbcPlain, (byte) 0);
                int icvLen = suite.integIcvBytes;
                int skPayloadLen = 4 + iv.length + ct.length + icvLen;
                int totalLen = IKE_HEADER_LEN + skPayloadLen;
                ByteArrayOutputStream hdr = new ByteArrayOutputStream(totalLen);
                hdr.writeBytes(initiatorSpi);
                hdr.writeBytes(responderSpi);
                hdr.write(PAYLOAD_SK);
                hdr.write(0x20);
                hdr.write(exchangeType);
                hdr.write(flags);
                writeBe32(hdr, msgId);
                writeBe32(hdr, totalLen);
                hdr.write(firstInnerPayload);
                hdr.write(0);
                writeBe16(hdr, skPayloadLen);
                hdr.writeBytes(iv);
                hdr.writeBytes(ct);
                byte[] macInput = hdr.toByteArray();
                int macPrf = suite.integId == INTEG_AUTH_HMAC_SHA2_512_256
                        ? PRF_HMAC_SHA2_512
                        : (suite.integId == INTEG_AUTH_HMAC_SHA2_256_128 ? PRF_HMAC_SHA2_256 : PRF_HMAC_SHA1);
                byte[] icvFull = computePrf(macPrf, skAr, macInput);
                hdr.write(icvFull, 0, icvLen);
                Arrays.fill(icvFull, (byte) 0);
                return hdr.toByteArray();
            } finally {
                Arrays.fill(padded, (byte) 0);
            }
        }

        private DecryptedMessage decryptProtectedPacket(byte[] ike, boolean skf) {
            int skHeaderLen = skf ? 8 : 4;
            int skOffset = IKE_HEADER_LEN;
            int skPayloadLen = be16(ike, skOffset + 2);
            if (skOffset + skPayloadLen != ike.length || skPayloadLen < skHeaderLen) {
                throw new IllegalArgumentException("Invalid SK/SKF payload length");
            }
            int innerFirstPayload = ike[skOffset] & 0xff;
            int ivOffset = skOffset + skHeaderLen;
            byte[] iv = null;
            byte[] aad = null;
            byte[] cipherAndTag = null;
            byte[] macInput = null;
            byte[] expectedIcv = null;
            byte[] computedIcv = null;
            byte[] padded = null;
            try {
            if (suite.aead) {
                int ivLen = 8;
                int tagLen = 16;
                if (skPayloadLen < skHeaderLen + ivLen + tagLen) {
                    throw new IllegalArgumentException("Truncated AEAD SK payload");
                }
                iv = Arrays.copyOfRange(ike, ivOffset, ivOffset + ivLen);
                aad = Arrays.copyOfRange(ike, 0, skOffset + skHeaderLen);
                cipherAndTag = Arrays.copyOfRange(ike, ivOffset + ivLen, ike.length);
                padded = aeadTransform(false, suite.encrId, skEi, iv, aad, cipherAndTag);
                return stripIkePadding(innerFirstPayload, padded);
            }
            int ivLen = 16;
            int icvLen = suite.integIcvBytes;
            if (skPayloadLen < skHeaderLen + ivLen + icvLen) {
                throw new IllegalArgumentException("Truncated CBC SK payload");
            }
            macInput = Arrays.copyOfRange(ike, 0, ike.length - icvLen);
            expectedIcv = Arrays.copyOfRange(ike, ike.length - icvLen, ike.length);
            computedIcv = computePrf(suite.integId == INTEG_AUTH_HMAC_SHA2_512_256
                    ? PRF_HMAC_SHA2_512
                    : (suite.integId == INTEG_AUTH_HMAC_SHA2_256_128 ? PRF_HMAC_SHA2_256 : PRF_HMAC_SHA1),
                    skAi, macInput);
            byte[] truncatedIcv = Arrays.copyOf(computedIcv, icvLen);
            boolean icvMatches = constantTimeEquals(truncatedIcv, expectedIcv);
            Arrays.fill(truncatedIcv, (byte) 0);
            if (!icvMatches) {
                throw new IllegalArgumentException("IKE CBC integrity check failed");
            }
            iv = Arrays.copyOfRange(ike, ivOffset, ivOffset + ivLen);
            byte[] ciphertext = Arrays.copyOfRange(ike, ivOffset + ivLen, ike.length - icvLen);
            try {
                padded = aesCbcCrypt(false, skEi, iv, ciphertext);
            } finally {
                Arrays.fill(ciphertext, (byte) 0);
            }
            return stripIkePadding(innerFirstPayload, padded);
            } finally {
                if (iv != null) Arrays.fill(iv, (byte) 0);
                if (aad != null) Arrays.fill(aad, (byte) 0);
                if (cipherAndTag != null) Arrays.fill(cipherAndTag, (byte) 0);
                if (macInput != null) Arrays.fill(macInput, (byte) 0);
                if (expectedIcv != null) Arrays.fill(expectedIcv, (byte) 0);
                if (computedIcv != null) Arrays.fill(computedIcv, (byte) 0);
                if (padded != null) Arrays.fill(padded, (byte) 0);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("ResponderSession is closed");
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            Arrays.fill(initiatorSaInitRaw, (byte) 0);
            Arrays.fill(responderSaInitRaw, (byte) 0);
            Arrays.fill(initiatorNonce, (byte) 0);
            Arrays.fill(responderNonce, (byte) 0);
            Arrays.fill(skD, (byte) 0);
            Arrays.fill(skAi, (byte) 0);
            Arrays.fill(skAr, (byte) 0);
            Arrays.fill(skEi, (byte) 0);
            Arrays.fill(skEr, (byte) 0);
            Arrays.fill(skPi, (byte) 0);
            Arrays.fill(skPr, (byte) 0);
            Arrays.fill(relayResponseFrame, (byte) 0);
            if (initiatorChildSpi != null) Arrays.fill(initiatorChildSpi, (byte) 0);
            if (responderChildSpi != null) Arrays.fill(responderChildSpi, (byte) 0);
            if (childKeyMatI2R != null) Arrays.fill(childKeyMatI2R, (byte) 0);
            if (childKeyMatR2I != null) Arrays.fill(childKeyMatR2I, (byte) 0);
            for (SkfAssembly assembly : pendingSkfByMsgId.values()) {
                assembly.wipe();
            }
            pendingSkfByMsgId.clear();
        }
    }

    private record DecryptedMessage(int firstInnerPayload, byte[] plaintext) {}

    private LegacyTerminusIkeCodec() {}

    static ResponderSession respondToSaInit(SecureRandom random, byte[] relaySdu) throws Exception {
        byte[] ike = extractRelayIkePacket(relaySdu);
        if (ike.length < IKE_HEADER_LEN) {
            throw new IllegalArgumentException("IKE_SA_INIT too short: " + ike.length);
        }
        byte[] initiatorSpi = Arrays.copyOfRange(ike, 0, 8);
        int firstPayload = ike[16] & 0xff;
        int exchange = ike[18] & 0xff;
        int flags = ike[19] & 0xff;
        int totalLen = be32(ike, 24);
        if (exchange != EXCHANGE_IKE_SA_INIT || (flags & FLAG_INITIATOR) == 0 || totalLen != ike.length) {
            throw new IllegalArgumentException("Expected IKE_SA_INIT request");
        }

        List<Proposal> proposals = List.of();
        int keGroup = -1;
        byte[] kePub = null;
        byte[] initiatorNonce = null;
        List<Integer> notifyTypes = new ArrayList<>();

        int payloadType = firstPayload;
        int off = IKE_HEADER_LEN;
        while (payloadType != PAYLOAD_NONE && off + 4 <= ike.length) {
            int next = ike[off] & 0xff;
            int plen = be16(ike, off + 2);
            if (plen < 4 || off + plen > ike.length) {
                throw new IllegalArgumentException("Malformed IKE_SA_INIT payload");
            }
            if (payloadType == PAYLOAD_SA) {
                proposals = parseProposals(ike, off + 4, off + plen);
            } else if (payloadType == PAYLOAD_KE && plen >= 8) {
                keGroup = be16(ike, off + 4);
                kePub = Arrays.copyOfRange(ike, off + 8, off + plen);
            } else if (payloadType == PAYLOAD_NONCE) {
                initiatorNonce = Arrays.copyOfRange(ike, off + 4, off + plen);
            } else if (payloadType == PAYLOAD_NOTIFY && plen >= 8) {
                notifyTypes.add(be16(ike, off + 6));
            }
            off += plen;
            payloadType = next;
        }

        if (proposals.isEmpty() || kePub == null || initiatorNonce == null) {
            throw new IllegalArgumentException("IKE_SA_INIT missing SA, KE, or Nonce");
        }

        SelectedSuite suite = selectSupportedSuite(proposals, keGroup);
        byte[] responderSpi = new byte[8];
        do {
            random.nextBytes(responderSpi);
        } while (isAllZero(responderSpi));
        byte[] responderNonce = new byte[32];
        random.nextBytes(responderNonce);

        DhExchange dh = performResponderDh(random, suite.dhGroup, kePub);
        byte[] sharedSecret = dh.sharedSecret;
        byte[] responderKePub = dh.localPublicKey;

        byte[] skeyseed = null;
        byte[] keyMat = null;
        byte[] nonces = concatenate(initiatorNonce, responderNonce);
        byte[] seed = concatenate(initiatorNonce, responderNonce, initiatorSpi, responderSpi);
        try {
            skeyseed = computePrf(suite.prfId, nonces, sharedSecret);
            int totalKeyBytes = suite.prfBytes
                    + 2 * suite.integKeyBytes
                    + 2 * (suite.encrKeyBytes + suite.encrSaltBytes)
                    + 2 * suite.prfBytes;
            keyMat = prfPlus(suite.prfId, skeyseed, seed, totalKeyBytes);
            int kOff = 0;
            byte[] skD = Arrays.copyOfRange(keyMat, kOff, kOff += suite.prfBytes);
            byte[] skAi = Arrays.copyOfRange(keyMat, kOff, kOff += suite.integKeyBytes);
            byte[] skAr = Arrays.copyOfRange(keyMat, kOff, kOff += suite.integKeyBytes);
            byte[] skEi = Arrays.copyOfRange(keyMat, kOff, kOff += suite.encrKeyBytes + suite.encrSaltBytes);
            byte[] skEr = Arrays.copyOfRange(keyMat, kOff, kOff += suite.encrKeyBytes + suite.encrSaltBytes);
            byte[] skPi = Arrays.copyOfRange(keyMat, kOff, kOff += suite.prfBytes);
            byte[] skPr = Arrays.copyOfRange(keyMat, kOff, kOff += suite.prfBytes);

            byte[] responseIke = buildSaInitResponse(
                    initiatorSpi, responderSpi, suite, responderKePub, responderNonce, notifyTypes);
            byte[] relayFrame = NetworkRelayPacketCodec.encodeIke(responseIke);
            String summary = String.format(
                    Locale.US,
                    "proposal=#%d encr=%d(%dB) prf=%d integ=%d dh=%d notifies=%s",
                    suite.proposalNumber, suite.encrId, suite.encrKeyBytes,
                    suite.prfId, suite.integId, suite.dhGroup, notifyTypes);
            return new ResponderSession(
                    initiatorSpi, responderSpi, suite,
                    ike, responseIke, initiatorNonce, responderNonce,
                    skD, skAi, skAr, skEi, skEr, skPi, skPr,
                    relayFrame, summary);
        } finally {
            Arrays.fill(sharedSecret, (byte) 0);
            Arrays.fill(nonces, (byte) 0);
            Arrays.fill(seed, (byte) 0);
            if (skeyseed != null) Arrays.fill(skeyseed, (byte) 0);
            if (keyMat != null) Arrays.fill(keyMat, (byte) 0);
        }
    }

    private static byte[] buildSaInitResponse(
            byte[] initiatorSpi,
            byte[] responderSpi,
            SelectedSuite suite,
            byte[] responderKePub,
            byte[] responderNonce,
            List<Integer> peerNotifies) {
        List<Integer> respNotifies = new ArrayList<>();
        if (peerNotifies.contains(IkeV2Codec.NOTIFY_NAT_DETECTION_SOURCE_IP)) {
            respNotifies.add(IkeV2Codec.NOTIFY_NAT_DETECTION_SOURCE_IP);
        }
        if (peerNotifies.contains(IkeV2Codec.NOTIFY_NAT_DETECTION_DESTINATION_IP)) {
            respNotifies.add(IkeV2Codec.NOTIFY_NAT_DETECTION_DESTINATION_IP);
        }
        if (peerNotifies.contains(IkeV2Codec.NOTIFY_IKEV2_FRAGMENTATION_SUPPORTED)) {
            respNotifies.add(IkeV2Codec.NOTIFY_IKEV2_FRAGMENTATION_SUPPORTED);
        }
        // RFC 6023 Sec. 3: CHILDLESS_IKEV2_SUPPORTED is each side's own capability
        // declaration, not conditional on the peer sending it. A real iPhone (iOS 27) sends
        // this in its IKE_SA_INIT response even though the Watch's request omits it (confirmed
        // live: docs/live-20261203-iphone-capture/IKEV2_COC_DEEP_REPORT.md) -- send it
        // unconditionally to match.
        respNotifies.add(IkeV2Codec.NOTIFY_CHILDLESS_IKEV2_SUPPORTED);
        if (peerNotifies.contains(OrdinaryIkeSaInit.NOTIFY_SIGNATURE_HASH_ALGORITHMS)) {
            respNotifies.add(OrdinaryIkeSaInit.NOTIFY_SIGNATURE_HASH_ALGORITHMS);
        }

        ByteArrayOutputStream payloads = new ByteArrayOutputStream();
        byte[] saBody = encodeSelectedProposal(suite);
        payloads.writeBytes(genericPayload(PAYLOAD_KE, saBody));

        ByteArrayOutputStream keBody = new ByteArrayOutputStream(4 + responderKePub.length);
        writeBe16(keBody, suite.dhGroup);
        writeBe16(keBody, 0);
        keBody.writeBytes(responderKePub);
        payloads.writeBytes(genericPayload(PAYLOAD_NONCE, keBody.toByteArray()));

        int afterNonce = respNotifies.isEmpty() ? PAYLOAD_NONE : PAYLOAD_NOTIFY;
        payloads.writeBytes(genericPayload(afterNonce, responderNonce));

        for (int i = 0; i < respNotifies.size(); i++) {
            int ntype = respNotifies.get(i);
            int next = (i + 1 < respNotifies.size()) ? PAYLOAD_NOTIFY : PAYLOAD_NONE;
            byte[] ndata = switch (ntype) {
                case IkeV2Codec.NOTIFY_NAT_DETECTION_SOURCE_IP,
                        IkeV2Codec.NOTIFY_NAT_DETECTION_DESTINATION_IP -> new byte[20];
                case OrdinaryIkeSaInit.NOTIFY_SIGNATURE_HASH_ALGORITHMS ->
                        new byte[]{0, OrdinaryIkeSaInit.SIGNATURE_HASH_IDENTITY};
                default -> new byte[0];
            };
            payloads.writeBytes(notifyPayload(next, ntype, ndata));
        }

        int totalLen = IKE_HEADER_LEN + payloads.size();
        ByteArrayOutputStream pkt = new ByteArrayOutputStream(totalLen);
        pkt.writeBytes(initiatorSpi);
        pkt.writeBytes(responderSpi);
        pkt.write(PAYLOAD_SA);
        pkt.write(0x20);
        pkt.write(EXCHANGE_IKE_SA_INIT);
        pkt.write(FLAG_RESPONSE);
        writeBe32(pkt, 0);
        writeBe32(pkt, totalLen);
        pkt.writeBytes(payloads.toByteArray());
        return pkt.toByteArray();
    }

    private static byte[] encodeSelectedProposal(SelectedSuite suite) {
        ByteArrayOutputStream txs = new ByteArrayOutputStream();
        List<Transform> list = suite.selectedTransforms;
        for (int i = 0; i < list.size(); i++) {
            Transform t = list.get(i);
            int len = 8 + t.rawAttr.length;
            txs.write(i + 1 < list.size() ? 3 : 0);
            txs.write(0);
            writeBe16(txs, len);
            txs.write(t.type);
            txs.write(0);
            writeBe16(txs, t.id);
            txs.writeBytes(t.rawAttr);
        }
        int propLen = 8 + txs.size();
        ByteArrayOutputStream prop = new ByteArrayOutputStream(propLen);
        prop.write(0);
        prop.write(0);
        writeBe16(prop, propLen);
        prop.write(suite.proposalNumber);
        prop.write(1); // IKE
        prop.write(0); // SPI size
        prop.write(list.size());
        prop.writeBytes(txs.toByteArray());
        return prop.toByteArray();
    }

    private static List<Proposal> parseProposals(byte[] buf, int start, int end) {
        List<Proposal> proposals = new ArrayList<>();
        int off = start;
        while (off + 8 <= end) {
            int last = buf[off] & 0xff;
            int plen = be16(buf, off + 2);
            int pnum = buf[off + 4] & 0xff;
            int proto = buf[off + 5] & 0xff;
            int spiSz = buf[off + 6] & 0xff;
            int numTx = buf[off + 7] & 0xff;
            if (plen < 8 + spiSz || off + plen > end) break;
            byte[] spi = spiSz > 0 ? Arrays.copyOfRange(buf, off + 8, off + 8 + spiSz) : new byte[0];
            List<Transform> txs = new ArrayList<>();
            int toff = off + 8 + spiSz;
            for (int i = 0; i < numTx && toff + 8 <= off + plen; i++) {
                int tlen = be16(buf, toff + 2);
                int ttype = buf[toff + 4] & 0xff;
                int tid = be16(buf, toff + 6);
                if (tlen < 8 || toff + tlen > off + plen) break;
                byte[] rawAttr = Arrays.copyOfRange(buf, toff + 8, toff + tlen);
                int keyBits = -1;
                if (rawAttr.length == 4 && (rawAttr[0] & 0xff) == 0x80 && (rawAttr[1] & 0xff) == 0x0E) {
                    keyBits = ((rawAttr[2] & 0xff) << 8) | (rawAttr[3] & 0xff);
                }
                txs.add(new Transform(ttype, tid, keyBits, rawAttr));
                toff += tlen;
            }
            proposals.add(new Proposal(pnum, proto, spi, txs));
            off += plen;
            if (last == 0) break;
        }
        return proposals;
    }

    private static SelectedSuite selectSupportedSuite(List<Proposal> proposals, int keGroup) {
        for (Proposal p : proposals) {
            if (p.protocolId != 1) continue;
            Transform chosenEncr = null;
            Transform chosenPrf = null;
            Transform chosenInteg = null;
            Transform chosenDh = null;

            for (Transform t : p.transforms) {
                if (t.type == TX_ENCR && chosenEncr == null && isSupportedEncr(t)) {
                    chosenEncr = t;
                } else if (t.type == TX_PRF && chosenPrf == null && isSupportedPrf(t.id)) {
                    chosenPrf = t;
                } else if (t.type == TX_INTEG && chosenInteg == null && isSupportedInteg(t.id)) {
                    chosenInteg = t;
                } else if (t.type == TX_DH && t.id == keGroup && isSupportedDh(t.id)) {
                    chosenDh = t;
                }
            }
            if (chosenEncr == null || chosenPrf == null || chosenDh == null) continue;
            boolean aead = chosenEncr.id == ENCR_AES_GCM_16 || chosenEncr.id == ENCR_CHACHA20_POLY1305;
            if (!aead && chosenInteg == null) continue;

            int encrKeyBytes = chosenEncr.id == ENCR_CHACHA20_POLY1305 ? 32 : (chosenEncr.keyBits == 128 ? 16 : 32);
            int encrSaltBytes = aead ? 4 : 0;
            int prfBytes = chosenPrf.id == PRF_HMAC_SHA2_512 ? 64 : (chosenPrf.id == PRF_HMAC_SHA2_256 ? 32 : 20);
            int integKeyBytes = aead ? 0 : (chosenInteg.id == INTEG_AUTH_HMAC_SHA2_512_256 ? 64
                    : (chosenInteg.id == INTEG_AUTH_HMAC_SHA2_256_128 ? 32 : 20));
            int integIcvBytes = aead ? 0 : (chosenInteg.id == INTEG_AUTH_HMAC_SHA2_512_256 ? 32
                    : (chosenInteg.id == INTEG_AUTH_HMAC_SHA2_256_128 ? 16 : 12));

            List<Transform> selected = new ArrayList<>();
            selected.add(chosenEncr);
            if (!aead) selected.add(chosenInteg);
            selected.add(chosenPrf);
            selected.add(chosenDh);
            return new SelectedSuite(
                    p.number, chosenEncr.id, encrKeyBytes, encrSaltBytes, aead,
                    chosenPrf.id, prfBytes, aead ? 0 : chosenInteg.id, integKeyBytes, integIcvBytes,
                    chosenDh.id, selected);
        }
        throw new IllegalArgumentException("No supported IKE_SA_INIT suite for KE group " + keGroup);
    }

    private static boolean isSupportedEncr(Transform t) {
        // Protected-packet crypto (toIkeSaKeys / aeadTransform) only implements
        // 256-bit AEAD (AES-256-GCM-16 or ChaCha20-Poly1305). Do not negotiate
        // AES-CBC or 128-bit AEAD: toIkeSaKeys would reject the suite later,
        // leaving a half-established SA after a seemingly successful SA_INIT.
        if (t.id == ENCR_CHACHA20_POLY1305) return true;
        if (t.id == ENCR_AES_GCM_16) {
            return t.keyBits == 256;
        }
        return false;
    }

    private static boolean isSupportedPrf(int id) {
        return id == PRF_HMAC_SHA2_512 || id == PRF_HMAC_SHA2_256 || id == PRF_HMAC_SHA1;
    }

    private static boolean isSupportedInteg(int id) {
        return id == INTEG_AUTH_HMAC_SHA2_512_256 || id == INTEG_AUTH_HMAC_SHA2_256_128 || id == INTEG_AUTH_HMAC_SHA1_96;
    }

    private static boolean isSupportedDh(int id) {
        return id == DH_CURVE_448 || id == DH_CURVE_25519
                || id == DH_ECP_256 || id == DH_ECP_384 || id == DH_MODP_2048;
    }

    private record DhExchange(byte[] localPublicKey, byte[] sharedSecret) {}

    private static DhExchange performResponderDh(SecureRandom random, int group, byte[] peerPub) throws Exception {
        if (group == DH_CURVE_448) {
            if (peerPub.length != 56) throw new IllegalArgumentException("Invalid X448 KE length");
            byte[] priv = new byte[56];
            byte[] pub = new byte[56];
            byte[] sec = new byte[56];
            try {
                X448.generatePrivateKey(random, priv);
                X448.generatePublicKey(priv, 0, pub, 0);
                if (!X448.calculateAgreement(priv, 0, peerPub, 0, sec, 0)) {
                    Arrays.fill(sec, (byte) 0);
                    throw new IllegalArgumentException("Invalid X448 peer key");
                }
                return new DhExchange(pub, sec);
            } finally {
                Arrays.fill(priv, (byte) 0);
            }
        }
        if (group == DH_CURVE_25519) {
            if (peerPub.length != 32) throw new IllegalArgumentException("Invalid X25519 KE length");
            byte[] priv = new byte[32];
            byte[] pub = new byte[32];
            byte[] sec = new byte[32];
            try {
                X25519.generatePrivateKey(random, priv);
                X25519.generatePublicKey(priv, 0, pub, 0);
                if (!X25519.calculateAgreement(priv, 0, peerPub, 0, sec, 0)) {
                    Arrays.fill(sec, (byte) 0);
                    throw new IllegalArgumentException("Invalid X25519 peer key");
                }
                return new DhExchange(pub, sec);
            } finally {
                Arrays.fill(priv, (byte) 0);
            }
        }
        if (group == DH_ECP_256 || group == DH_ECP_384) {
            int coordLen = group == DH_ECP_256 ? 32 : 48;
            String curveName = group == DH_ECP_256 ? "secp256r1" : "secp384r1";
            if (peerPub.length != coordLen * 2) {
                throw new IllegalArgumentException("Invalid ECP KE length: " + peerPub.length);
            }
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec(curveName));
            ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(ecSpec, random);
            KeyPair kp = kpg.generateKeyPair();

            BigInteger px = new BigInteger(1, Arrays.copyOfRange(peerPub, 0, coordLen));
            BigInteger py = new BigInteger(1, Arrays.copyOfRange(peerPub, coordLen, coordLen * 2));
            PublicKey remotePub = KeyFactory.getInstance("EC")
                    .generatePublic(new ECPublicKeySpec(new ECPoint(px, py), ecSpec));

            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(kp.getPrivate());
            ka.doPhase(remotePub, true);
            byte[] shared = ka.generateSecret();

            ECPoint w = ((ECPublicKey) kp.getPublic()).getW();
            byte[] outPub = new byte[coordLen * 2];
            copyFixedUnsigned(w.getAffineX(), outPub, 0, coordLen);
            copyFixedUnsigned(w.getAffineY(), outPub, coordLen, coordLen);
            return new DhExchange(outPub, shared);
        }
        if (group == DH_MODP_2048) {
            if (peerPub.length != 256) {
                throw new IllegalArgumentException("Invalid MODP-2048 KE length: " + peerPub.length);
            }
            DHParameterSpec dhSpec = new DHParameterSpec(MODP_2048_PRIME, BigInteger.valueOf(2));
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("DH");
            kpg.initialize(dhSpec, random);
            KeyPair kp = kpg.generateKeyPair();

            BigInteger py = new BigInteger(1, peerPub);
            PublicKey remotePub = KeyFactory.getInstance("DH")
                    .generatePublic(new DHPublicKeySpec(py, MODP_2048_PRIME, BigInteger.valueOf(2)));
            KeyAgreement ka = KeyAgreement.getInstance("DH");
            ka.init(kp.getPrivate());
            ka.doPhase(remotePub, true);
            byte[] rawShared = ka.generateSecret();
            byte[] shared = new byte[256];
            if (rawShared.length <= 256) {
                System.arraycopy(rawShared, 0, shared, 256 - rawShared.length, rawShared.length);
            } else {
                System.arraycopy(rawShared, rawShared.length - 256, shared, 0, 256);
            }
            Arrays.fill(rawShared, (byte) 0);
            byte[] outPub = new byte[256];
            copyFixedUnsigned(((DHPublicKey) kp.getPublic()).getY(), outPub, 0, 256);
            return new DhExchange(outPub, shared);
        }
        throw new IllegalArgumentException("Unsupported DH group " + group);
    }

    private static String formatProtectedSummary(
            int exchange, int flags, int msgId, int firstPayload, byte[] plaintext) {
        StringBuilder sb = new StringBuilder();
        int pt = firstPayload;
        int off = 0;
        while (pt != PAYLOAD_NONE && off + 4 <= plaintext.length) {
            int next = plaintext[off] & 0xff;
            int plen = be16(plaintext, off + 2);
            if (plen < 4 || off + plen > plaintext.length) {
                if (sb.length() > 0) sb.append(' ');
                sb.append("BAD_P").append(pt).append("(len=").append(plen).append(')');
                break;
            }
            if (sb.length() > 0) sb.append(' ');
            if ((pt == PAYLOAD_IDI || pt == PAYLOAD_IDR) && plen >= 8) {
                int idType = plaintext[off + 4] & 0xff;
                int dataLen = plen - 8;
                String tag = pt == PAYLOAD_IDI ? "IDi" : "IDr";
                sb.append(tag).append("(type=").append(idType).append(",len=").append(dataLen).append(')');
            } else if (pt == PAYLOAD_AUTH && plen >= 8) {
                int method = plaintext[off + 4] & 0xff;
                sb.append("AUTH(method=").append(method).append(",len=").append(plen - 8).append(')');
            } else if (pt == PAYLOAD_NOTIFY && plen >= 8) {
                int proto = plaintext[off + 4] & 0xff;
                int spiSz = plaintext[off + 5] & 0xff;
                int ntype = be16(plaintext, off + 6);
                sb.append(String.format(Locale.US, "NOTIFY(0x%04X,proto=%d,spi=%d,data=%d)",
                        ntype, proto, spiSz, Math.max(0, plen - 8 - spiSz)));
            } else if (pt == PAYLOAD_SA) {
                sb.append("SA(").append(describeChildSaProposals(plaintext, off + 4, off + plen)).append(')');
            } else if (pt == PAYLOAD_TSI || pt == PAYLOAD_TSR) {
                int count = plen >= 8 ? (plaintext[off + 4] & 0xff) : 0;
                sb.append(pt == PAYLOAD_TSI ? "TSi" : "TSr").append("(count=").append(count)
                        .append(",selectors=[").append(describeTrafficSelectors(plaintext, off + 4, off + plen)).append("])");
            } else if (pt == PAYLOAD_CP && plen >= 8) {
                int cfgType = plaintext[off + 4] & 0xff;
                sb.append("CP(cfgType=").append(cfgType).append(",attrs=[").append(describeCpAttrs(plaintext, off + 8, off + plen)).append("])");
            } else if (pt == PAYLOAD_CERT || pt == PAYLOAD_CERTREQ || pt == PAYLOAD_DELETE || pt == PAYLOAD_VENDOR_ID) {
                sb.append("P").append(pt).append("(len=").append(plen - 4).append(')');
            } else {
                sb.append("P").append(pt).append("(len=").append(plen - 4).append(')');
            }
            off += plen;
            pt = next;
        }
        return String.format(Locale.US, "exchange=%d flags=0x%02X msgId=%d decryptedPayloads=[%s]",
                exchange, flags, msgId, sb);
    }

    private static String describeCpAttrs(byte[] buf, int start, int end) {
        StringBuilder sb = new StringBuilder();
        int off = start;
        while (off + 4 <= end) {
            int attrType = be16(buf, off) & 0x7FFF;
            int attrLen = be16(buf, off + 2);
            if (off + 4 + attrLen > end) break;
            if (sb.length() > 0) sb.append(',');
            sb.append(String.format(Locale.US, "0x%04X:%d", attrType, attrLen));
            off += 4 + attrLen;
        }
        return sb.toString();
    }

    private static DecryptedMessage stripIkePadding(int firstInnerPayload, byte[] padded) {
        if (padded.length < 1) {
            throw new IllegalArgumentException("Empty padded IKE plaintext");
        }
        int padLen = padded[padded.length - 1] & 0xff;
        if (padLen + 1 > padded.length) {
            throw new IllegalArgumentException("Invalid IKE padding length");
        }
        return new DecryptedMessage(firstInnerPayload, Arrays.copyOf(padded, padded.length - padLen - 1));
    }

    private record ChildProposalChoice(
            int proposalNumber,
            byte[] initiatorSpi,
            int encrId,
            int keyBytes,
            int saltBytes,
            List<Transform> transforms) {}

    private static final class AuthInspection {
        byte[] idiBody;
        byte[] idrBody;
        int authMethod = -1;
        byte[] authMac;
        final List<Integer> notifies = new ArrayList<>();
        List<Proposal> saProposals = List.of();
        byte[] tsiBody;
        byte[] tsrBody;

        int firstNotifyOrIdr(byte[] fallbackIdr, List<Integer> notifies) {
            return notifies.contains(0x4000) ? PAYLOAD_NOTIFY : PAYLOAD_IDR;
        }

        void wipe() {
            if (idiBody != null) Arrays.fill(idiBody, (byte) 0);
            if (idrBody != null) Arrays.fill(idrBody, (byte) 0);
            if (authMac != null) Arrays.fill(authMac, (byte) 0);
            if (tsiBody != null) Arrays.fill(tsiBody, (byte) 0);
            if (tsrBody != null) Arrays.fill(tsrBody, (byte) 0);
            for (Proposal p : saProposals) {
                Arrays.fill(p.spi, (byte) 0);
            }
        }
    }

    private static AuthInspection inspectIkeAuthPayloads(int firstPayload, byte[] plaintext) {
        AuthInspection out = new AuthInspection();
        int pt = firstPayload;
        int off = 0;
        while (pt != PAYLOAD_NONE && off + 4 <= plaintext.length) {
            int next = plaintext[off] & 0xff;
            int plen = be16(plaintext, off + 2);
            if (plen < 4 || off + plen > plaintext.length) {
                out.wipe();
                return null;
            }
            if (pt == PAYLOAD_IDI) {
                out.idiBody = Arrays.copyOfRange(plaintext, off + 4, off + plen);
            } else if (pt == PAYLOAD_IDR) {
                out.idrBody = Arrays.copyOfRange(plaintext, off + 4, off + plen);
            } else if (pt == PAYLOAD_AUTH && plen >= 8) {
                out.authMethod = plaintext[off + 4] & 0xff;
                out.authMac = Arrays.copyOfRange(plaintext, off + 8, off + plen);
            } else if (pt == PAYLOAD_NOTIFY && plen >= 8) {
                out.notifies.add(be16(plaintext, off + 6));
            } else if (pt == PAYLOAD_SA) {
                out.saProposals = parseProposals(plaintext, off + 4, off + plen);
            } else if (pt == PAYLOAD_TSI) {
                out.tsiBody = Arrays.copyOfRange(plaintext, off + 4, off + plen);
            } else if (pt == PAYLOAD_TSR) {
                out.tsrBody = Arrays.copyOfRange(plaintext, off + 4, off + plen);
            }
            off += plen;
            pt = next;
        }
        return out;
    }

    private static ChildProposalChoice selectChildProposal(List<Proposal> proposals) {
        for (Proposal p : proposals) {
            if (p.protocolId != 3 || p.spi.length != 4) continue;
            Transform encr = null;
            Transform esn = null;
            for (Transform t : p.transforms) {
                if (t.type == TX_ENCR && encr == null && (t.id == 30 || t.id == ENCR_AES_GCM_16)) {
                    if (t.keyBits == 256 || t.keyBits == 128) {
                        encr = t;
                    }
                } else if (t.type == 5 && esn == null && t.id == 0) {
                    esn = t;
                }
            }
            if (encr != null) {
                List<Transform> chosen = new ArrayList<>();
                chosen.add(encr);
                if (esn != null) chosen.add(esn);
                int keyBytes = encr.keyBits == 128 ? 16 : 32;
                return new ChildProposalChoice(p.number, p.spi.clone(), encr.id, keyBytes, 4, chosen);
            }
        }
        return null;
    }

    private static byte[] buildIkeAuthResponderPlaintext(
            byte[] idrBody,
            byte[] authMac,
            List<Integer> peerNotifies,
            ChildProposalChoice childChoice,
            byte[] respChildSpi,
            byte[] tsiBody,
            byte[] tsrBody,
            List<NotifyItem> extraResponderNotifies) {
        record ChainItem(int type, byte[] body) {}
        List<ChainItem> items = new ArrayList<>();
        if (peerNotifies.contains(0x4000)) {
            items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(0x4000, new byte[0])));
        }
        items.add(new ChainItem(PAYLOAD_IDR, idrBody));
        byte[] authBody = new byte[4 + authMac.length];
        authBody[0] = 2; // Shared Key Message Integrity Code
        System.arraycopy(authMac, 0, authBody, 4, authMac.length);
        items.add(new ChainItem(PAYLOAD_AUTH, authBody));
        if (peerNotifies.contains(0x4007)) {
            items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(0x4007, new byte[0])));
        }
        if (peerNotifies.contains(0x400A)) {
            items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(0x400A, new byte[0])));
        }
        if (peerNotifies.contains(0x400B)) {
            items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(0x400B, new byte[0])));
        }
        if (childChoice != null && respChildSpi != null && tsiBody != null && tsrBody != null) {
            items.add(new ChainItem(PAYLOAD_SA, encodeSelectedChildProposal(childChoice, respChildSpi)));
            items.add(new ChainItem(PAYLOAD_TSI, tsiBody));
            items.add(new ChainItem(PAYLOAD_TSR, tsrBody));
        }
        if (peerNotifies.contains(0xC350)) {
            items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(0xC350, new byte[0])));
        }
        if (extraResponderNotifies != null) {
            for (NotifyItem item : extraResponderNotifies) {
                items.add(new ChainItem(PAYLOAD_NOTIFY, notifyBodyOnly(item.type(), item.data())));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (int i = 0; i < items.size(); i++) {
                int next = (i + 1 < items.size()) ? items.get(i + 1).type : PAYLOAD_NONE;
                out.writeBytes(genericPayload(next, items.get(i).body));
            }
            return out.toByteArray();
        } finally {
            Arrays.fill(authBody, (byte) 0);
        }
    }

    static List<NotifyItem> parseNotifyPayloads(int firstPayload, byte[] plaintext) {
        List<NotifyItem> list = new ArrayList<>();
        int pt = firstPayload;
        int off = 0;
        while (pt != PAYLOAD_NONE && off + 4 <= plaintext.length) {
            int next = plaintext[off] & 0xff;
            int plen = be16(plaintext, off + 2);
            if (plen < 4 || off + plen > plaintext.length) {
                break;
            }
            if (pt == PAYLOAD_NOTIFY && plen >= 8) {
                int ntype = be16(plaintext, off + 6);
                byte[] ndata = Arrays.copyOfRange(plaintext, off + 8, off + plen);
                list.add(new NotifyItem(ntype, ndata));
            }
            off += plen;
            pt = next;
        }
        return list;
    }

    static String formatProtectedSummaryPublic(int exchange, int flags, int msgId, int firstPayload, byte[] plaintext) {
        return formatProtectedSummary(exchange, flags, msgId, firstPayload, plaintext);
    }

    static long extractInitiatorSpiKey(byte[] relaySdu) {
        byte[] ike = extractRelayIkePacket(relaySdu);
        if (ike.length < 8) {
            throw new IllegalArgumentException("IKE packet too short for SPI");
        }
        long v = 0L;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (ike[i] & 0xffL);
        }
        return v;
    }

    private static byte[] encodeSelectedChildProposal(ChildProposalChoice choice, byte[] respChildSpi) {
        ByteArrayOutputStream txs = new ByteArrayOutputStream();
        List<Transform> list = choice.transforms;
        for (int i = 0; i < list.size(); i++) {
            Transform t = list.get(i);
            int len = 8 + t.rawAttr.length;
            txs.write(i + 1 < list.size() ? 3 : 0);
            txs.write(0);
            writeBe16(txs, len);
            txs.write(t.type);
            txs.write(0);
            writeBe16(txs, t.id);
            txs.writeBytes(t.rawAttr);
        }
        int propLen = 8 + respChildSpi.length + txs.size();
        ByteArrayOutputStream prop = new ByteArrayOutputStream(propLen);
        prop.write(0);
        prop.write(0);
        writeBe16(prop, propLen);
        prop.write(choice.proposalNumber);
        prop.write(3); // ESP
        prop.write(respChildSpi.length);
        prop.write(list.size());
        prop.writeBytes(respChildSpi);
        prop.writeBytes(txs.toByteArray());
        return prop.toByteArray();
    }

    private static byte[] notifyBodyOnly(int ntype, byte[] data) {
        byte[] body = new byte[4 + data.length];
        body[2] = (byte) ((ntype >>> 8) & 0xff);
        body[3] = (byte) (ntype & 0xff);
        System.arraycopy(data, 0, body, 4, data.length);
        return body;
    }

    private static String describeChildSaProposals(byte[] buf, int start, int end) {
        List<Proposal> props = parseProposals(buf, start, end);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < props.size(); i++) {
            Proposal p = props.get(i);
            if (i > 0) sb.append(';');
            sb.append('#').append(p.number).append("(proto=").append(p.protocolId)
                    .append(",spiLen=").append(p.spi.length).append(",tx=[");
            for (int j = 0; j < p.transforms.size(); j++) {
                Transform t = p.transforms.get(j);
                if (j > 0) sb.append(',');
                sb.append(t.type).append(':').append(t.id);
                if (t.keyBits > 0) sb.append('(').append(t.keyBits).append("b)");
            }
            sb.append("])");
        }
        return sb.toString();
    }

    private static String describeTrafficSelectors(byte[] buf, int start, int end) {
        if (end - start < 4) return "truncated";
        int count = buf[start] & 0xff;
        int off = start + 4;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count && off + 8 <= end; i++) {
            int tsType = buf[off] & 0xff;
            int ipProto = buf[off + 1] & 0xff;
            int selLen = be16(buf, off + 2);
            int pStart = be16(buf, off + 4);
            int pEnd = be16(buf, off + 6);
            if (selLen < 8 || off + selLen > end) break;
            if (i > 0) sb.append(',');
            sb.append("t=").append(tsType).append("/ip=").append(ipProto)
                    .append("/ports=").append(pStart).append('-').append(pEnd)
                    .append("/len=").append(selLen);
            off += selLen;
        }
        return sb.toString();
    }

    private static byte[] aeadTransform(boolean encrypt, int encrId, byte[] keyMat, byte[] iv, byte[] aad, byte[] input) {
        byte[] key = null;
        byte[] salt = null;
        byte[] nonce = null;
        byte[] out = null;
        try {
            int keyLen = keyMat.length - 4;
            key = Arrays.copyOfRange(keyMat, 0, keyLen);
            salt = Arrays.copyOfRange(keyMat, keyLen, keyMat.length);
            nonce = concatenate(salt, iv);
            var cipher = encrId == ENCR_CHACHA20_POLY1305
                    ? new ChaCha20Poly1305()
                    : new GCMBlockCipher(AESEngine.newInstance());
            try {
                cipher.init(encrypt, new AEADParameters(new KeyParameter(key), 128, nonce, aad));
                out = new byte[cipher.getOutputSize(input.length)];
                int n = cipher.processBytes(input, 0, input.length, out, 0);
                n += cipher.doFinal(out, n);
                if (n == out.length) {
                    byte[] result = out;
                    out = null;
                    return result;
                }
                return Arrays.copyOf(out, n);
            } catch (Exception e) {
                throw new IllegalArgumentException("IKE AEAD transform failed: " + e.getMessage(), e);
            }
        } finally {
            if (out != null) Arrays.fill(out, (byte) 0);
            if (nonce != null) Arrays.fill(nonce, (byte) 0);
            if (salt != null) Arrays.fill(salt, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] aesCbcCrypt(boolean encrypt, byte[] key, byte[] iv, byte[] input) {
        // IKEv2 uses custom RFC 7296 padding, not PKCS#7, so use raw CBC without padding removal.
        var raw = CBCBlockCipher.newInstance(AESEngine.newInstance());
        raw.init(encrypt, new ParametersWithIV(new KeyParameter(key), iv));
        if (input.length == 0 || (input.length % 16) != 0) {
            throw new IllegalArgumentException("Invalid AES-CBC block length");
        }
        byte[] out = new byte[input.length];
        for (int off = 0; off < input.length; off += 16) {
            raw.processBlock(input, off, out, off);
        }
        return out;
    }

    private static byte[] computePrf(int prfId, byte[] key, byte[] data) {
        var digest = switch (prfId) {
            case PRF_HMAC_SHA2_512 -> new SHA512Digest();
            case PRF_HMAC_SHA2_256 -> new SHA256Digest();
            case PRF_HMAC_SHA1 -> new SHA1Digest();
            default -> throw new IllegalArgumentException("Unsupported PRF " + prfId);
        };
        HMac hmac = new HMac(digest);
        hmac.init(new KeyParameter(key));
        hmac.update(data, 0, data.length);
        byte[] out = new byte[hmac.getMacSize()];
        hmac.doFinal(out, 0);
        return out;
    }

    private static byte[] prfPlus(int prfId, byte[] key, byte[] seed, int outputLength) {
        byte[] result = new byte[outputLength];
        int written = 0;
        byte[] prev = new byte[0];
        int counter = 1;
        try {
            while (written < outputLength) {
                byte[] input = concatenate(prev, seed, new byte[]{(byte) counter});
                byte[] next;
                try {
                    next = computePrf(prfId, key, input);
                } finally {
                    Arrays.fill(input, (byte) 0);
                }
                Arrays.fill(prev, (byte) 0);
                prev = next;
                int copy = Math.min(prev.length, outputLength - written);
                System.arraycopy(prev, 0, result, written, copy);
                written += copy;
                counter++;
            }
            return result;
        } catch (RuntimeException failure) {
            Arrays.fill(result, (byte) 0);
            throw failure;
        } finally {
            Arrays.fill(prev, (byte) 0);
        }
    }

    private static byte[] extractRelayIkePacket(byte[] relaySdu) {
        if (relaySdu == null || relaySdu.length < 5) {
            throw new IllegalArgumentException("NetworkRelay SDU too short");
        }
        if ((relaySdu[0] & 0xff) != NetworkRelayPacketCodec.TYPE_IKEV2_POINT_TO_POINT) {
            throw new IllegalArgumentException("Expected NetworkRelay type 4, got " + (relaySdu[0] & 0xff));
        }
        int len = be16(relaySdu, 1);
        if (3 + len + 2 > relaySdu.length) {
            throw new IllegalArgumentException("NetworkRelay IKE length exceeds SDU");
        }
        return Arrays.copyOfRange(relaySdu, 3, 3 + len);
    }

    private static void copyFixedUnsigned(BigInteger v, byte[] dst, int offset, int len) {
        byte[] raw = v.toByteArray();
        int srcOff = 0;
        int srcLen = raw.length;
        if (srcLen > len && raw[0] == 0) {
            srcOff = 1;
            srcLen--;
        }
        if (srcLen > len) {
            throw new IllegalArgumentException("BigInteger exceeds fixed field width");
        }
        System.arraycopy(raw, srcOff, dst, offset + (len - srcLen), srcLen);
    }

    private static boolean isPrintableAscii(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) {
            int c = b[i] & 0xff;
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        int diff = 0;
        for (int i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    private static boolean isAllZero(byte[] a) {
        for (byte b : a) if (b != 0) return false;
        return true;
    }

    private static byte[] notifyPayload(int next, int ntype, byte[] data) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(4 + data.length);
        body.write(0);
        body.write(0);
        writeBe16(body, ntype);
        body.writeBytes(data);
        return genericPayload(next, body.toByteArray());
    }

    private static byte[] genericPayload(int next, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + body.length);
        out.write(next);
        out.write(0);
        writeBe16(out, 4 + body.length);
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static byte[] concatenate(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    private static int be16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xff) << 24)
                | ((b[off + 1] & 0xff) << 16)
                | ((b[off + 2] & 0xff) << 8)
                | (b[off + 3] & 0xff);
    }

    private static void writeBe16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeBe32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }
}
