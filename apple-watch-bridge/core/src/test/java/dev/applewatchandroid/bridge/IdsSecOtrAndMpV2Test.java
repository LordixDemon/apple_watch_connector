package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Test;

public final class IdsSecOtrAndMpV2Test {

    // --- IdsMessageProtectionIdentityTest ---

    @Test
        public void threeDistinctNativePublicIdentitiesSurviveAuthenticatedStorage() throws Exception {
            KeyGenerator generator = KeyGenerator.getInstance("AES"); generator.init(256);
            SecretKey key = generator.generateKey();
            try (IdsMessageProtectionIdentity original = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                byte[] publicBundle = original.publicBundle();
                byte[] sealed = original.seal(key);
                Map<String, byte[]> publicKeys = IdsMessageProtectionIdentity.parsePublicBundle(publicBundle);
                try {
                    assertFalse(Arrays.equals(publicKeys.get("A"), publicKeys.get("C")));
                    assertFalse(Arrays.equals(publicKeys.get("C"), publicKeys.get("D")));
                    for (byte[] publicKey : publicKeys.values()) {
                        assertEquals(0x30, publicKey[0] & 255);
                        IdsMessageProtectionIdentity.validatePublic(publicKey);
                    }
                    try (IdsMessageProtectionIdentity restored = IdsMessageProtectionIdentity.open(sealed, key)) {
                        assertArrayEquals(publicBundle, restored.publicBundle());
                    }
                    sealed[sealed.length - 1] ^= 1;
                    assertThrows(javax.crypto.AEADBadTagException.class,
                            () -> IdsMessageProtectionIdentity.open(sealed, key));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(publicKeys);
                    Arrays.fill(publicBundle, (byte) 0); Arrays.fill(sealed, (byte) 0);
                }
            }
        }

    @Test
        public void malformedPublicBundleNeverBecomesDeviceInfo() {
            assertThrows(IllegalArgumentException.class, () -> IdsMessageProtectionIdentity.parsePublicBundle(
                    AppleBinaryPropertyList.encode(Map.of("version", 1L, "A", new byte[65], "C", new byte[65], "D", new byte[65]))));
            assertThrows(IllegalArgumentException.class, () -> IdsMessageProtectionIdentity.validatePublic(new byte[5000]));
        }

    @Test
        public void installationIdentifierTravelsWithTheSameThreePublicKeys() {
            try (var identity = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                byte[] original = identity.publicBundle();
                String uuid = "aabbccdd-1122-4333-8444-556677889900";
                byte[] bound = IdsMessageProtectionIdentity.bindPublicBundle(original, uuid);
                Map<String, byte[]> before = IdsMessageProtectionIdentity.parsePublicBundle(original);
                Map<String, byte[]> after = IdsMessageProtectionIdentity.parsePublicBundle(bound);
                try {
                    assertEquals(uuid, IdsMessageProtectionIdentity.publicBundleIdentifier(bound));
                    for (String name : new String[]{"A", "C", "D"}) assertArrayEquals(before.get(name), after.get(name));
                    assertThrows(IllegalArgumentException.class,
                            () -> IdsMessageProtectionIdentity.publicBundleIdentifier(original));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(before); IdsMessageProtectionIdentity.wipeValues(after);
                    Arrays.fill(original, (byte)0); Arrays.fill(bound, (byte)0);
                }
            }
        }

    // --- IdsSecMpV2CodecTest ---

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

    // --- IdsSecOtrSessionTest ---

    private static IdsSecOtrSession.LocalIdentitySigner signerFor(
                IdsMessageProtectionIdentity identity,
                int wireProtectionClass,
                SecureRandom random) {
            return new IdsSecOtrSession.LocalIdentitySigner() {
                @Override
                public byte[] copyLocalSigningPoint65() {
                    return identity.copyOtrSigningPoint65(wireProtectionClass);
                }

                @Override
                public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                    return identity.signOtrAkeHash(wireProtectionClass, mbHash32, random);
                }
            };
        }

    private static byte[] publicForWireClass(IdsMessageProtectionIdentity id, int wireProtectionClass) {
            return switch (wireProtectionClass) {
                case IdsControlChannelCrypto.PROTECTION_CLASS_C -> id.publicClassC();
                case IdsControlChannelCrypto.PROTECTION_CLASS_A -> id.publicClassA();
                case IdsControlChannelCrypto.PROTECTION_CLASS_D -> id.publicClassD();
                default -> throw new IllegalArgumentException("Bad class " + wireProtectionClass);
            };
        }

    @Test
        public void fullAkeAndMultiRoundRatchetAcrossAllProtectionClassesAndFormats() throws Exception {
            SecureRandom rng = new SecureRandom();
            try (IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng);
                 IdsMessageProtectionIdentity companion = IdsMessageProtectionIdentity.generate(rng)) {
                int[] classes = {
                        IdsControlChannelCrypto.PROTECTION_CLASS_C,
                        IdsControlChannelCrypto.PROTECTION_CLASS_A,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D
                };
                boolean[] formats = {true, false};
                for (int protClass : classes) {
                    byte[] watchPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(
                            publicForWireClass(watch, protClass));
                    byte[] compPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(
                            publicForWireClass(companion, protClass));
                    for (boolean watchCompact : formats) {
                        for (boolean compCompact : formats) {
                            try (IdsSecOtrSession sWatch = new IdsSecOtrSession(
                                    rng, signerFor(watch, protClass, rng), compPt, watchCompact);
                                 IdsSecOtrSession sComp = new IdsSecOtrSession(
                                    rng, signerFor(companion, protClass, rng), watchPt, compCompact)) {
                                byte[] m1 = sWatch.createStartPacket();
                                assertFalse(sWatch.isReady());
                                byte[] m2 = sComp.processNegotiationPacket(m1);
                                assertFalse(sComp.isReady());
                                byte[] m3 = sWatch.processNegotiationPacket(m2);
                                assertFalse(sWatch.isReady());
                                byte[] m4 = sComp.processNegotiationPacket(m3);
                                assertTrue(sComp.isReady());
                                byte[] m5 = sWatch.processNegotiationPacket(m4);
                                assertEquals(0, m5.length);
                                assertTrue(sWatch.isReady());

                                // 8 bidirectional ratchet rounds x 3 messages each direction
                                for (int round = 0; round < 8; round++) {
                                    for (int k = 0; k < 3; k++) {
                                        byte[] pt = ("watch-to-comp-" + protClass + "-" + round + "-" + k)
                                                .getBytes(StandardCharsets.UTF_8);
                                        byte[] ct = sWatch.signAndProtectMessage(pt);
                                        byte[] dec = sComp.verifyAndExposeMessage(ct);
                                        assertArrayEquals(pt, dec);
                                    }
                                    for (int k = 0; k < 3; k++) {
                                        byte[] pt = ("comp-to-watch-" + protClass + "-" + round + "-" + k)
                                                .getBytes(StandardCharsets.UTF_8);
                                        byte[] ct = sComp.signAndProtectMessage(pt);
                                        byte[] dec = sWatch.verifyAndExposeMessage(ct);
                                        assertArrayEquals(pt, dec);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    @Test
        public void simultaneousStartTieBreakConvergesAndRejectsReplayAndTampering() throws Exception {
            SecureRandom rng = new SecureRandom();
            try (IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng);
                 IdsMessageProtectionIdentity companion = IdsMessageProtectionIdentity.generate(rng)) {
                byte[] watchPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(watch.publicClassC());
                byte[] compPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(companion.publicClassC());
                try (IdsSecOtrSession sWatch = new IdsSecOtrSession(
                        rng, signerFor(watch, IdsControlChannelCrypto.PROTECTION_CLASS_C, rng), compPt, true);
                     IdsSecOtrSession sComp = new IdsSecOtrSession(
                        rng, signerFor(companion, IdsControlChannelCrypto.PROTECTION_CLASS_C, rng), watchPt, true)) {
                    // Both start simultaneously!
                    byte[] watchStart = sWatch.createStartPacket();
                    byte[] compStart = sComp.createStartPacket();

                    byte[] wResp = sWatch.processNegotiationPacket(compStart);
                    byte[] cResp = sComp.processNegotiationPacket(watchStart);

                    // Drive until both are ready (at most 5 steps)
                    byte[] toComp = wResp;
                    byte[] toWatch = cResp;
                    for (int step = 0; step < 5 && (!sWatch.isReady() || !sComp.isReady()); step++) {
                        byte[] nextToWatch = (toComp != null && toComp.length > 0)
                                ? sComp.processNegotiationPacket(toComp)
                                : new byte[0];
                        byte[] nextToComp = (toWatch != null && toWatch.length > 0)
                                ? sWatch.processNegotiationPacket(toWatch)
                                : new byte[0];
                        toComp = nextToComp;
                        toWatch = nextToWatch;
                    }
                    assertTrue(sWatch.isReady());
                    assertTrue(sComp.isReady());

                    byte[] pt = "hello-watchos5-otr".getBytes(StandardCharsets.UTF_8);
                    byte[] ct = sWatch.signAndProtectMessage(pt);
                    assertArrayEquals(pt, sComp.verifyAndExposeMessage(ct));

                    // Replay must be rejected
                    assertThrows(SecurityException.class, () -> sComp.verifyAndExposeMessage(ct));

                    // Tampered MAC / ciphertext must be rejected
                    byte[] ct2 = sWatch.signAndProtectMessage("second".getBytes(StandardCharsets.UTF_8));
                    byte[] tampered = ct2.clone();
                    tampered[tampered.length - 1] ^= 0x01;
                    assertThrows(SecurityException.class, () -> sComp.verifyAndExposeMessage(tampered));

                    // Original untampered ct2 still decrypts cleanly
                    assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), sComp.verifyAndExposeMessage(ct2));
                }
            }
        }

    @Test
        public void wrongPeerKeyIsRejectedDuringAke() throws Exception {
            SecureRandom rng = new SecureRandom();
            try (IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(rng);
                 IdsMessageProtectionIdentity companion = IdsMessageProtectionIdentity.generate(rng);
                 IdsMessageProtectionIdentity imposter = IdsMessageProtectionIdentity.generate(rng)) {
                byte[] watchPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(watch.publicClassD());
                byte[] imposterPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(imposter.publicClassD());
                byte[] compPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(companion.publicClassD());
                try (IdsSecOtrSession sWatch = new IdsSecOtrSession(
                        rng, signerFor(watch, IdsControlChannelCrypto.PROTECTION_CLASS_D, rng), compPt, true);
                     IdsSecOtrSession sCompWrong = new IdsSecOtrSession(
                        rng, signerFor(companion, IdsControlChannelCrypto.PROTECTION_CLASS_D, rng), imposterPt, true)) {
                    byte[] m1 = sWatch.createStartPacket();
                    byte[] m2 = sCompWrong.processNegotiationPacket(m1);
                    byte[] m3 = sWatch.processNegotiationPacket(m2);
                    assertThrows(SecurityException.class, () -> sCompWrong.processNegotiationPacket(m3));
                    assertFalse(sCompWrong.isReady());
                    assertFalse(Arrays.equals(watchPt, imposterPt));
                }
            }
        }
}
