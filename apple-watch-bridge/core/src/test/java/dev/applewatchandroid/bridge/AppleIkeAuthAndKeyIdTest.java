package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.hpke.HPKE;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.junit.Test;

public final class AppleIkeAuthAndKeyIdTest {

    // --- AppleIkeEd25519AuthTest ---

    @Test
        public void signedOctetsUseRawPacketNonceAndPrfOfFullIdBody()
                throws Exception {
            byte[] saInit = BridgeTestBytes.sequence(0x01, 28);
            byte[] oppositeNonce = BridgeTestBytes.sequence(0x40, 32);
            byte[] prfKey = BridgeTestBytes.sequence(0x80, 64);
            byte[] idBody = BridgeTestBytes.sequence(0x11, 148);

            byte[] actual =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            saInit,
                            oppositeNonce,
                            prfKey,
                            idBody);

            Mac hmac = Mac.getInstance("HmacSHA512");
            hmac.init(
                    new SecretKeySpec(
                            prfKey,
                            "HmacSHA512"));
            byte[] expected = BridgeTestBytes.concat(
                    saInit,
                    oppositeNonce,
                    hmac.doFinal(idBody));
            assertArrayEquals(expected, actual);
            assertEquals(
                    saInit.length
                            + oppositeNonce.length
                            + 64,
                    actual.length);
        }

    @Test
        public void intermediateAuthTailEndsWithBigEndianMessageId()
                throws Exception {
            byte[] saInit = BridgeTestBytes.sequence(0x01, 28);
            byte[] oppositeNonce = BridgeTestBytes.sequence(0x40, 32);
            byte[] prfKey = BridgeTestBytes.sequence(0x80, 64);
            byte[] idBody = BridgeTestBytes.sequence(0x11, 148);
            byte[] intAuthI = BridgeTestBytes.sequence(0x20, 17);
            byte[] intAuthR = BridgeTestBytes.sequence(0x60, 19);

            byte[] actual =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            saInit,
                            oppositeNonce,
                            prfKey,
                            idBody,
                            intAuthI,
                            intAuthR,
                            0x0102_0304L);

            Mac hmac = Mac.getInstance("HmacSHA512");
            hmac.init(
                    new SecretKeySpec(
                            prfKey,
                            "HmacSHA512"));
            assertArrayEquals(
                    BridgeTestBytes.concat(
                            saInit,
                            oppositeNonce,
                            hmac.doFinal(idBody),
                            intAuthI,
                            intAuthR,
                            new byte[]{
                                    0x01, 0x02, 0x03, 0x04
                            }),
                    actual);
        }

    @Test
        public void standardEd25519AuthHasExactAppleWireLayout() {
            byte[] privateKey = BridgeTestBytes.sequence(0x20, 32);
            byte[] publicKey =
                    new Ed25519PrivateKeyParameters(
                            privateKey,
                            0)
                            .generatePublicKey()
                            .getEncoded();
            byte[] signedOctets =
                    "raw IKEv2 signed octets"
                            .getBytes(StandardCharsets.US_ASCII);
            byte[] authBody =
                    AppleIkeEd25519Auth.signAuthBody(
                            privateKey,
                            signedOctets);
            byte[] payload =
                    AppleIkeEd25519Auth.buildIkeAuthPayload(
                            41,
                            authBody);

            assertEquals(
                    AppleIkeEd25519Auth.AUTH_BODY_LENGTH,
                    authBody.length);
            assertEquals(14, authBody[0] & 0xff);
            assertEquals(0, authBody[1]);
            assertEquals(0, authBody[2]);
            assertEquals(0, authBody[3]);
            assertArrayEquals(
                    new byte[]{
                            0x07,
                            0x30, 0x05,
                            0x06, 0x03,
                            0x2b, 0x65, 0x70
                    },
                    Arrays.copyOfRange(
                            authBody,
                            4,
                            12));
            assertTrue(
                    AppleIkeEd25519Auth.verifyAuthBody(
                            publicKey,
                            signedOctets,
                            authBody));

            assertEquals(
                    AppleIkeEd25519Auth
                            .IKE_AUTH_PAYLOAD_LENGTH,
                    payload.length);
            assertEquals(41, payload[0] & 0xff);
            assertEquals(0, payload[1] & 0xff);
            assertEquals(0, payload[2] & 0xff);
            assertEquals(80, payload[3] & 0xff);
            assertArrayEquals(
                    authBody,
                    Arrays.copyOfRange(
                            payload,
                            4,
                            payload.length));
        }

    @Test
        public void ed25519SignsMessageNotExternalSha512Digest() {
            byte[] privateKey = BridgeTestBytes.sequence(0x20, 32);
            byte[] publicKey =
                    new Ed25519PrivateKeyParameters(
                            privateKey,
                            0)
                            .generatePublicKey()
                            .getEncoded();
            byte[] message =
                    "do not prehash this vector"
                            .getBytes(StandardCharsets.US_ASCII);
            byte[] signature =
                    AppleIkeEd25519Auth.sign(
                            privateKey,
                            message);
            byte[] wrongMessage = message.clone();
            wrongMessage[0] ^= 1;

            assertTrue(
                    AppleIkeEd25519Auth.verify(
                            publicKey,
                            message,
                            signature));
            assertFalse(
                    AppleIkeEd25519Auth.verify(
                            publicKey,
                            wrongMessage,
                            signature));
        }

    @Test
        public void rejectsMalformedAuthAndPartialIntermediateState() {
            byte[] authBody =
                    AppleIkeEd25519Auth.buildAuthBody(
                            new byte[64]);
            byte[] wrongPrefix = authBody.clone();
            wrongPrefix[8] ^= 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEd25519Auth.extractSignature(
                            wrongPrefix));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEd25519Auth
                            .buildSignedOctets(
                                    new byte[28],
                                    new byte[32],
                                    new byte[64],
                                    new byte[4],
                                    new byte[1],
                                    null,
                                    2));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEd25519Auth
                            .buildSignedOctets(
                                    new byte[28],
                                    new byte[32],
                                    new byte[64],
                                    new byte[4],
                                    null,
                                    null,
                                    0x1_0000_0000L));
        }

    @Test
        public void nonStandardEd25519AuthHasExactAppleLayoutAndStrictDefaultRejectsIt() {
            byte[] privateKey = BridgeTestBytes.sequence(0x21, 32);
            byte[] publicKey =
                    new Ed25519PrivateKeyParameters(
                            privateKey,
                            0)
                            .generatePublicKey()
                            .getEncoded();
            byte[] signedOctets =
                    "raw IKEv2 signed octets legacy"
                            .getBytes(StandardCharsets.US_ASCII);
            byte[] signature = null;
            byte[] nonStdBody = null;
            byte[] stdBody = null;
            byte[] tamperedSigNonStd = null;
            byte[] tamperedSigStd = null;
            try {
                signature = AppleIkeEd25519Auth.sign(privateKey, signedOctets);
                nonStdBody = AppleIkeEd25519Auth.buildAuthBody(signature, true);
                stdBody = AppleIkeEd25519Auth.buildAuthBody(signature, false);

                assertEquals(
                        AppleIkeEd25519Auth.NON_STANDARD_AUTH_BODY_LENGTH,
                        nonStdBody.length);
                assertEquals(73, nonStdBody.length);
                assertArrayEquals(
                        new byte[]{
                                0x0e, 0x00, 0x00, 0x00,
                                0x04, 0x01, 0x03, 0x65, 0x70
                        },
                        Arrays.copyOfRange(nonStdBody, 0, 9));
                assertArrayEquals(
                        signature,
                        Arrays.copyOfRange(nonStdBody, 9, nonStdBody.length));

                assertEquals(
                        AppleIkeEd25519Auth.AuthFormat.NON_STANDARD,
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, nonStdBody, true));
                assertEquals(
                        AppleIkeEd25519Auth.AuthFormat.STANDARD,
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, stdBody, true));

                tamperedSigNonStd = nonStdBody.clone();
                tamperedSigNonStd[tamperedSigNonStd.length - 1] ^= 0x01;
                assertNull(
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, tamperedSigNonStd, true));

                tamperedSigStd = stdBody.clone();
                tamperedSigStd[tamperedSigStd.length - 1] ^= 0x01;
                assertNull(
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, tamperedSigStd, true));

                byte[] nonStdFinal = nonStdBody;
                IllegalArgumentException strictErr = assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.verifyAuthBody(
                                publicKey, signedOctets, nonStdFinal));
                assertEquals("Ed25519 AUTH body must be exactly 76 bytes", strictErr.getMessage());

                IllegalArgumentException strictFlagErr = assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, nonStdFinal, false));
                assertEquals("Ed25519 AUTH body must be exactly 76 bytes", strictFlagErr.getMessage());

                IllegalArgumentException extractErr = assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.extractSignature(nonStdFinal));
                assertEquals("Ed25519 AUTH body must be exactly 76 bytes", extractErr.getMessage());

                IllegalArgumentException payloadErr = assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.buildIkeAuthPayload(41, nonStdFinal));
                assertEquals("Ed25519 AUTH body must be exactly 76 bytes", payloadErr.getMessage());

                for (int algIdx = 4; algIdx <= 8; algIdx++) {
                    byte[] badAlg = nonStdBody.clone();
                    try {
                        badAlg[algIdx] = (byte) (algIdx == 8 ? 0x71 : (badAlg[algIdx] ^ 0x01));
                        assertThrows(
                                IllegalArgumentException.class,
                                () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                        publicKey, signedOctets, badAlg, true));
                    } finally {
                        Arrays.fill(badAlg, (byte) 0);
                    }
                }

                for (int wrongMethod : new int[]{2, 13}) {
                    byte[] badMethod = nonStdBody.clone();
                    try {
                        badMethod[0] = (byte) wrongMethod;
                        assertThrows(
                                IllegalArgumentException.class,
                                () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                        publicKey, signedOctets, badMethod, true));
                    } finally {
                        Arrays.fill(badMethod, (byte) 0);
                    }
                }

                for (int rsvIdx = 1; rsvIdx <= 3; rsvIdx++) {
                    byte[] badRsv = nonStdBody.clone();
                    try {
                        badRsv[rsvIdx] = 0x01;
                        assertThrows(
                                IllegalArgumentException.class,
                                () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                        publicKey, signedOctets, badRsv, true));
                    } finally {
                        Arrays.fill(badRsv, (byte) 0);
                    }
                }

                byte[] len73StdPrefix = new byte[73];
                len73StdPrefix[0] = AppleIkeEd25519Auth.AUTH_METHOD_DIGITAL_SIGNATURE;
                System.arraycopy(
                        AppleIkeEd25519Auth.STANDARD_ED25519_ALGORITHM_IDENTIFIER,
                        0,
                        len73StdPrefix,
                        4,
                        5);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, len73StdPrefix, true));

                byte[] len76NonStdPrefix = new byte[76];
                len76NonStdPrefix[0] = AppleIkeEd25519Auth.AUTH_METHOD_DIGITAL_SIGNATURE;
                System.arraycopy(
                        AppleIkeEd25519Auth.NON_STANDARD_ED25519_ALGORITHM_IDENTIFIER,
                        0,
                        len76NonStdPrefix,
                        4,
                        AppleIkeEd25519Auth.NON_STANDARD_ED25519_ALGORITHM_IDENTIFIER.length);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, len76NonStdPrefix, true));

                IllegalArgumentException nullErr = assertThrows(
                        IllegalArgumentException.class,
                        () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                publicKey, signedOctets, null, true));
                assertEquals("Ed25519 AUTH body must be 73 or 76 bytes", nullErr.getMessage());

                byte[] sentinel = new byte[]{(byte) 0xDE, (byte) 0xAD, (byte) 0xCA, (byte) 0xFE};
                for (int badLen : new int[]{68, 72, 74, 75, 77}) {
                    byte[] wrongLen = new byte[badLen];
                    System.arraycopy(sentinel, 0, wrongLen, 0, sentinel.length);
                    IllegalArgumentException lenErr = assertThrows(
                            IllegalArgumentException.class,
                            () -> AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                    publicKey, signedOctets, wrongLen, true));
                    assertTrue(
                            lenErr.getMessage(),
                            lenErr.getMessage().contains("(actual=" + badLen + ")"));
                    assertFalse(
                            lenErr.getMessage(),
                            lenErr.getMessage().toLowerCase(Locale.ROOT).contains("deadcafe"));
                }
            } finally {
                Arrays.fill(privateKey, (byte) 0);
                Arrays.fill(publicKey, (byte) 0);
                if (signature != null) Arrays.fill(signature, (byte) 0);
                if (nonStdBody != null) Arrays.fill(nonStdBody, (byte) 0);
                if (stdBody != null) Arrays.fill(stdBody, (byte) 0);
                if (tamperedSigNonStd != null) Arrays.fill(tamperedSigNonStd, (byte) 0);
                if (tamperedSigStd != null) Arrays.fill(tamperedSigStd, (byte) 0);
            }
        }

    // --- AppleIkeEncryptedKeyIdTest ---

    private static final String CLASS_D_KEY_ID =
                "com.apple.networkrelay.companionlink.classD";

    @Test
        public void plaintextHasExactVersionUuidAndRandomPaddingLayout() {
            byte[] uuid = BridgeTestBytes.sequence(0x10, 16);
            byte[] padding = BridgeTestBytes.sequence(
                    0x40,
                    AppleIkeEncryptedKeyId.RANDOM_PADDING_LENGTH);
            byte[] plaintext =
                    AppleIkeEncryptedKeyId.createPlaintext(
                            uuid,
                            DeterministicSecureRandom.fixed(padding));

            assertEquals(
                    AppleIkeEncryptedKeyId.PLAINTEXT_LENGTH,
                    plaintext.length);
            assertEquals(1, plaintext[0] & 0xff);
            assertArrayEquals(
                    uuid,
                    Arrays.copyOfRange(plaintext, 1, 17));
            assertArrayEquals(
                    padding,
                    Arrays.copyOfRange(
                            plaintext,
                            17,
                            plaintext.length));
            assertArrayEquals(
                    uuid,
                    AppleIkeEncryptedKeyId
                            .extractAndValidateIdentityUuid(
                                    plaintext,
                                    uuid));
        }

    @Test
        public void pskAndPskIdPreserveAppleConcatenationOrder() {
            byte[] initiatorNonce = BridgeTestBytes.sequence(0x20, 32);
            byte[] responderNonce = BridgeTestBytes.sequence(0x60, 32);
            byte[] initiatorSpi = BridgeTestBytes.sequence(0x01, 8);
            byte[] responderSpi = BridgeTestBytes.sequence(0x11, 8);

            assertArrayEquals(
                    BridgeTestBytes.concat(
                            initiatorNonce,
                            responderNonce),
                    AppleIkeEncryptedKeyId.createPsk(
                            initiatorNonce,
                            responderNonce));
            assertArrayEquals(
                    new byte[]{
                            0x01, 0x02, 0x03, 0x04,
                            0x05, 0x06, 0x07, 0x08,
                            0x11, 0x12, 0x13, 0x14,
                            0x15, 0x16, 0x17, 0x18
                    },
                    AppleIkeEncryptedKeyId.createPskId(
                            initiatorSpi,
                            responderSpi));
        }

    @Test
        public void ikeIdPayloadHasExact152ByteWireLayout() {
            byte[] encrypted = BridgeTestBytes.sequence(
                    0x20,
                    AppleIkeEncryptedKeyId
                            .ENCRYPTED_IDENTIFIER_LENGTH);
            byte[] body =
                    AppleIkeEncryptedKeyId
                            .buildIdPayloadBody(encrypted);
            byte[] payload =
                    AppleIkeEncryptedKeyId
                            .buildIkeIdPayload(
                                    39,
                                    encrypted);

            assertEquals(
                    AppleIkeEncryptedKeyId
                            .ID_PAYLOAD_BODY_LENGTH,
                    body.length);
            assertEquals(11, body[0] & 0xff);
            assertEquals(0, body[1]);
            assertEquals(0, body[2]);
            assertEquals(0, body[3]);
            assertArrayEquals(
                    encrypted,
                    AppleIkeEncryptedKeyId
                            .parseIdPayloadBody(body));

            assertEquals(
                    AppleIkeEncryptedKeyId
                            .IKE_ID_PAYLOAD_LENGTH,
                    payload.length);
            assertEquals(39, payload[0] & 0xff);
            assertEquals(0, payload[1] & 0xff);
            assertEquals(0, payload[2] & 0xff);
            assertEquals(152, payload[3] & 0xff);
            assertArrayEquals(
                    body,
                    Arrays.copyOfRange(
                            payload,
                            4,
                            payload.length));
        }

    @Test
        public void deterministicHpkeRoundTripMatchesAppleWireLayout() {
            byte[] recipientPrivate = BridgeTestBytes.sequence(0x80, 32);
            byte[] recipientPublic =
                    new X25519PrivateKeyParameters(
                            recipientPrivate,
                            0)
                            .generatePublicKey()
                            .getEncoded();
            byte[] ephemeralPrivate = BridgeTestBytes.sequence(0x30, 32);
            byte[] initiatorNonce = BridgeTestBytes.sequence(0x20, 32);
            byte[] responderNonce = BridgeTestBytes.sequence(0x60, 32);
            byte[] initiatorSpi = BridgeTestBytes.sequence(0x01, 8);
            byte[] responderSpi = BridgeTestBytes.sequence(0x11, 8);
            byte[] plaintext = BridgeTestBytes.sequence(
                    0x01,
                    AppleIkeEncryptedKeyId.PLAINTEXT_LENGTH);

            byte[] encrypted =
                    AppleIkeEncryptedKeyId
                            .sealWithEphemeralPrivateKey(
                                    recipientPublic,
                                    CLASS_D_KEY_ID,
                                    initiatorNonce,
                                    responderNonce,
                                    initiatorSpi,
                                    responderSpi,
                                    plaintext,
                                    ephemeralPrivate);

            assertEquals(
                    AppleIkeEncryptedKeyId
                            .ENCRYPTED_IDENTIFIER_LENGTH,
                    encrypted.length);
            assertArrayEquals(
                    new X25519PrivateKeyParameters(
                            ephemeralPrivate,
                            0)
                            .generatePublicKey()
                            .getEncoded(),
                    Arrays.copyOfRange(
                            encrypted,
                            0,
                            AppleIkeEncryptedKeyId
                                    .ENCAPSULATED_KEY_LENGTH));
            assertArrayEquals(
                    plaintext,
                    AppleIkeEncryptedKeyId.open(
                            recipientPrivate,
                            CLASS_D_KEY_ID,
                            initiatorNonce,
                            responderNonce,
                            initiatorSpi,
                            responderSpi,
                            encrypted));
        }

    @Test
        public void hpkeAuthenticatesEveryAppleContextField() {
            byte[] recipientPrivate = BridgeTestBytes.sequence(0x80, 32);
            byte[] recipientPublic =
                    new X25519PrivateKeyParameters(
                            recipientPrivate,
                            0)
                            .generatePublicKey()
                            .getEncoded();
            byte[] initiatorNonce = BridgeTestBytes.sequence(0x20, 32);
            byte[] responderNonce = BridgeTestBytes.sequence(0x60, 32);
            byte[] initiatorSpi = BridgeTestBytes.sequence(0x01, 8);
            byte[] responderSpi = BridgeTestBytes.sequence(0x11, 8);
            byte[] plaintext = BridgeTestBytes.sequence(
                    0x01,
                    AppleIkeEncryptedKeyId.PLAINTEXT_LENGTH);
            byte[] encrypted =
                    AppleIkeEncryptedKeyId
                            .sealWithEphemeralPrivateKey(
                                    recipientPublic,
                                    CLASS_D_KEY_ID,
                                    initiatorNonce,
                                    responderNonce,
                                    initiatorSpi,
                                    responderSpi,
                                    plaintext,
                                    BridgeTestBytes.sequence(0x30, 32));

            assertOpenFails(
                    recipientPrivate,
                    "com.apple.networkrelay.companionlink.classC",
                    initiatorNonce,
                    responderNonce,
                    initiatorSpi,
                    responderSpi,
                    encrypted);

            byte[] wrongNonce = responderNonce.clone();
            wrongNonce[0] ^= 1;
            assertOpenFails(
                    recipientPrivate,
                    CLASS_D_KEY_ID,
                    initiatorNonce,
                    wrongNonce,
                    initiatorSpi,
                    responderSpi,
                    encrypted);

            byte[] wrongSpi = responderSpi.clone();
            wrongSpi[0] ^= 1;
            assertOpenFails(
                    recipientPrivate,
                    CLASS_D_KEY_ID,
                    initiatorNonce,
                    responderNonce,
                    initiatorSpi,
                    wrongSpi,
                    encrypted);

            byte[] wrongPrivate = recipientPrivate.clone();
            // X25519 clamps some edge bits of byte 0/31, so mutate a
            // non-clamped scalar byte.
            wrongPrivate[10] ^= 1;
            assertOpenFails(
                    wrongPrivate,
                    CLASS_D_KEY_ID,
                    initiatorNonce,
                    responderNonce,
                    initiatorSpi,
                    responderSpi,
                    encrypted);
        }

    @Test
        public void deterministicAppleSealOpensWithBouncyCastleHpke()
                throws Exception {
            byte[] recipientPrivate = BridgeTestBytes.sequence(0x80, 32);
            X25519PrivateKeyParameters privateParameters =
                    new X25519PrivateKeyParameters(
                            recipientPrivate,
                            0);
            byte[] recipientPublic =
                    privateParameters
                            .generatePublicKey()
                            .getEncoded();
            byte[] initiatorNonce = BridgeTestBytes.sequence(0x20, 32);
            byte[] responderNonce = BridgeTestBytes.sequence(0x60, 32);
            byte[] initiatorSpi = BridgeTestBytes.sequence(0x01, 8);
            byte[] responderSpi = BridgeTestBytes.sequence(0x11, 8);
            byte[] plaintext = BridgeTestBytes.sequence(
                    0x01,
                    AppleIkeEncryptedKeyId.PLAINTEXT_LENGTH);
            byte[] encrypted =
                    AppleIkeEncryptedKeyId
                            .sealWithEphemeralPrivateKey(
                                    recipientPublic,
                                    CLASS_D_KEY_ID,
                                    initiatorNonce,
                                    responderNonce,
                                    initiatorSpi,
                                    responderSpi,
                                    plaintext,
                                    BridgeTestBytes.sequence(0x30, 32));

            byte[] opened = newHpke().open(
                    Arrays.copyOfRange(
                            encrypted,
                            0,
                            AppleIkeEncryptedKeyId
                                    .ENCAPSULATED_KEY_LENGTH),
                    new AsymmetricCipherKeyPair(
                            privateParameters.generatePublicKey(),
                            privateParameters),
                    AppleIkeEncryptedKeyId.INFO_STRING.getBytes(
                            StandardCharsets.US_ASCII),
                    CLASS_D_KEY_ID.getBytes(
                            StandardCharsets.UTF_8),
                    Arrays.copyOfRange(
                            encrypted,
                            AppleIkeEncryptedKeyId
                                    .ENCAPSULATED_KEY_LENGTH,
                            encrypted.length),
                    AppleIkeEncryptedKeyId.createPsk(
                            initiatorNonce,
                            responderNonce),
                    AppleIkeEncryptedKeyId.createPskId(
                            initiatorSpi,
                            responderSpi),
                    null);
            assertArrayEquals(plaintext, opened);
        }

    @Test
        public void bouncyCastleSealOpensWithAppleCodec()
                throws Exception {
            byte[] recipientPrivate = BridgeTestBytes.sequence(0x80, 32);
            X25519PrivateKeyParameters privateParameters =
                    new X25519PrivateKeyParameters(
                            recipientPrivate,
                            0);
            X25519PublicKeyParameters publicParameters =
                    privateParameters.generatePublicKey();
            byte[] initiatorNonce = BridgeTestBytes.sequence(0x20, 32);
            byte[] responderNonce = BridgeTestBytes.sequence(0x60, 32);
            byte[] initiatorSpi = BridgeTestBytes.sequence(0x01, 8);
            byte[] responderSpi = BridgeTestBytes.sequence(0x11, 8);
            byte[] plaintext = BridgeTestBytes.sequence(
                    0x01,
                    AppleIkeEncryptedKeyId.PLAINTEXT_LENGTH);
            byte[][] sealed = newHpke().seal(
                    publicParameters,
                    AppleIkeEncryptedKeyId.INFO_STRING.getBytes(
                            StandardCharsets.US_ASCII),
                    CLASS_D_KEY_ID.getBytes(
                            StandardCharsets.UTF_8),
                    plaintext,
                    AppleIkeEncryptedKeyId.createPsk(
                            initiatorNonce,
                            responderNonce),
                    AppleIkeEncryptedKeyId.createPskId(
                            initiatorSpi,
                            responderSpi),
                    null);
            byte[] encrypted = BridgeTestBytes.concat(
                    sealed[1],
                    sealed[0]);

            assertArrayEquals(
                    plaintext,
                    AppleIkeEncryptedKeyId.open(
                            recipientPrivate,
                            CLASS_D_KEY_ID,
                            initiatorNonce,
                            responderNonce,
                            initiatorSpi,
                            responderSpi,
                            encrypted));
        }

    @Test
        public void rejectsMalformedLengthsAndIdentity() {
            byte[] uuid = BridgeTestBytes.sequence(0x10, 16);
            byte[] plaintext =
                    AppleIkeEncryptedKeyId.createPlaintext(
                            uuid,
                            DeterministicSecureRandom.fixed(
                                    new byte[
                                            AppleIkeEncryptedKeyId
                                                    .RANDOM_PADDING_LENGTH]));
            byte[] wrongUuid = uuid.clone();
            wrongUuid[0] ^= 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEncryptedKeyId
                            .extractAndValidateIdentityUuid(
                                    plaintext,
                                    wrongUuid));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEncryptedKeyId.createPskId(
                            new byte[7],
                            new byte[8]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEncryptedKeyId.open(
                            new byte[32],
                            CLASS_D_KEY_ID,
                            new byte[32],
                            new byte[32],
                            new byte[8],
                            new byte[8],
                            new byte[
                                    AppleIkeEncryptedKeyId
                                            .ENCRYPTED_IDENTIFIER_LENGTH
                                            - 1]));
        }

    private static void assertOpenFails(
                byte[] recipientPrivate,
                String keyId,
                byte[] initiatorNonce,
                byte[] responderNonce,
                byte[] initiatorSpi,
                byte[] responderSpi,
                byte[] encrypted) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleIkeEncryptedKeyId.open(
                            recipientPrivate,
                            keyId,
                            initiatorNonce,
                            responderNonce,
                            initiatorSpi,
                            responderSpi,
                            encrypted));
        }

    private static HPKE newHpke() {
            return new HPKE(
                    HPKE.mode_psk,
                    HPKE.kem_X25519_SHA256,
                    HPKE.kdf_HKDF_SHA512,
                    HPKE.aead_AES_GCM256);
        }
}
