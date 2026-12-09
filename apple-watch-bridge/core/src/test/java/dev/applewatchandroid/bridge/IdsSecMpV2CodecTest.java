package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Verifies watchOS 1-5 {@code SecMP v2} Class-D control-channel encryption/decryption
 * ({@link IdsSecMpV2Codec} + {@link IdsMessageProtectionIdentity}) and durable peer key
 * packaging ({@link LegacyIdsPeerKeysCodec}).
 */
public final class IdsSecMpV2CodecTest {

    @Test
    public void classDRoundTripAcrossRsaBlockAndCtrTailBoundaries() throws Exception {
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity phone = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng)) {
            byte[] phoneClassDPub = phone.publicClassD();
            byte[] watchClassDPub = watch.publicClassD();

            // 100 bytes is the exact RSA-1280 OAEP-SHA1 payload boundary (160 - 42 - 2 = 116; 116 - 16 key = 100 CTR bytes).
            int[] sizes = {1, 16, 80, 99, 100, 101, 102, 115, 116, 127, 250, 500};
            for (int size : sizes) {
                byte[] plaintext = new byte[size];
                rng.nextBytes(plaintext);
                plaintext[0] = (byte) IdsControlChannelCodec.TYPE_HELLO;

                byte[] watchToPhone = watch.encryptClassD(plaintext, phoneClassDPub, rng);
                assertTrue("Capsule for size=" + size + " must match looksLikeCapsule",
                        IdsSecMpV2Codec.looksLikeCapsule(watchToPhone));
                assertFalse("SecMP v2 capsule must not be mistaken for plaintext SetupChannel",
                        IdsControlChannelWireCodec.isValidPlaintextSetupChannel(watchToPhone));

                byte[] decryptedVerified = phone.decryptClassD(watchToPhone, watchClassDPub);
                assertArrayEquals("Verified Class-D round-trip failed for size=" + size, plaintext, decryptedVerified);

                byte[] decryptedUnverified = phone.decryptClassDWithoutPeerKey(watchToPhone);
                assertArrayEquals("Unverified Class-D diagnostic decrypt failed for size=" + size,
                        plaintext, decryptedUnverified);

                byte[] phoneToWatch = phone.encryptClassD(plaintext, watchClassDPub, rng);
                assertTrue(IdsSecMpV2Codec.looksLikeCapsule(phoneToWatch));
                byte[] watchDecrypted = watch.decryptClassD(phoneToWatch, phoneClassDPub);
                assertArrayEquals("Reverse Class-D round-trip failed for size=" + size, plaintext, watchDecrypted);
            }
        }
    }

    @Test
    public void classDRejectsWrongSignerWrongRecipientAndTamperedBytes() throws Exception {
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity phone = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity attacker = IdsMessageProtectionIdentity.generate(rng)) {
            byte[] payload = "watchOS 5.3 control Hello payload".getBytes(StandardCharsets.UTF_8);
            byte[] capsule = watch.encryptClassD(payload, phone.publicClassD(), rng);

            // Wrong signer public key must fail ECDSA verification.
            assertThrows(GeneralSecurityException.class,
                    () -> phone.decryptClassD(capsule, attacker.publicClassD()));

            // Wrong recipient private key must fail RSA-OAEP decryption.
            assertThrows(GeneralSecurityException.class,
                    () -> attacker.decryptClassD(capsule, watch.publicClassD()));

            // Tampered integrity tag (last byte) must fail verification.
            byte[] badTag = capsule.clone();
            badTag[badTag.length - 1] ^= 0x01;
            assertThrows(GeneralSecurityException.class,
                    () -> phone.decryptClassD(badTag, watch.publicClassD()));

            // Tampered signature byte must fail verification.
            byte[] badSig = capsule.clone();
            badSig[badSig.length - 10] ^= 0x40;
            assertThrows(GeneralSecurityException.class,
                    () -> phone.decryptClassD(badSig, watch.publicClassD()));

            // Tampered RSA body byte must fail verification.
            byte[] badBody = capsule.clone();
            badBody[10] ^= 0x04;
            assertThrows(GeneralSecurityException.class,
                    () -> phone.decryptClassD(badBody, watch.publicClassD()));
        }
    }

    @Test
    public void looksLikeCapsuleRejectsPlaintextSetupChannelAndHello() {
        IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                IdsControlChannelCodec.PROTOCOL_TCP,
                4096,
                0,
                UUID.randomUUID().toString(),
                null,
                "localdelivery",
                "localdelivery",
                "utun-defaultpaired-syncdefault",
                null);
        byte[] setupPayload = IdsControlChannelCodec.encodePayload(setup);
        setup.destroy();

        assertTrue("Valid plaintext SetupChannel must be recognized",
                IdsControlChannelWireCodec.isValidPlaintextSetupChannel(setupPayload));
        assertFalse("Plaintext SetupChannel must not look like SecMP v2 capsule",
                IdsSecMpV2Codec.looksLikeCapsule(setupPayload));
        assertFalse(IdsSecMpV2Codec.looksLikeCapsule(new byte[]{0x01, 0x00, 0x01, '5'}));
        assertFalse(IdsSecMpV2Codec.looksLikeCapsule(new byte[10]));
        assertFalse(IdsSecMpV2Codec.looksLikeCapsule(null));
    }

    @Test
    public void legacyIdsPeerKeysCodecRoundTripsAndValidatesKeys() throws Exception {
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng)) {
            byte[] classD = watch.publicClassD();
            byte[] classC = watch.publicClassC();
            byte[] classA = watch.publicClassA();
            String peerUuid = UUID.randomUUID().toString().toLowerCase(java.util.Locale.ROOT);

            byte[] encoded = LegacyIdsPeerKeysCodec.encode(classD, classC, classA, peerUuid);
            assertTrue(encoded.length <= PairingSessionRecord.MAX_STRATEGY_EXTENSION_LENGTH);

            try (LegacyIdsPeerKeysCodec.PeerKeys decoded = LegacyIdsPeerKeysCodec.decodeOrNull(encoded)) {
                assertNotNull(decoded);
                assertArrayEquals(classD, decoded.copyClassDPublicKey());
                assertArrayEquals(classC, decoded.copyClassCPublicKey());
                assertArrayEquals(classA, decoded.copyClassAPublicKey());
                assertEquals(peerUuid, decoded.peerIdsDeviceId());
            }

            // Unknown/legacy strategyExtension bytes must return null cleanly without throwing.
            assertNull(LegacyIdsPeerKeysCodec.decodeOrNull(null));
            assertNull(LegacyIdsPeerKeysCodec.decodeOrNull(new byte[]{0x01, 0x02, 0x03, 0x04}));
            byte[] corrupted = encoded.clone();
            Arrays.fill(corrupted, 4, corrupted.length, (byte) 0xFF);
            assertNull(LegacyIdsPeerKeysCodec.decodeOrNull(corrupted));
        }
    }
}
