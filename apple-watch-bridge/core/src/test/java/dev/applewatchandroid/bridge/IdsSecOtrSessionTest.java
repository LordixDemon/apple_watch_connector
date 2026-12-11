package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class IdsSecOtrSessionTest {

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
