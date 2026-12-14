package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class OpticalPairingSessionTest {

    // --- OpticalAuthMethodNegotiationTest ---

    @Test public void directSelectionNeedsNoPinSalt() {
        IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
        try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
            assertEquals(Integer.valueOf(-1), n.accept(authMethodResponse(keys, 0x20, 3, new byte[]{1, 0, 1, 1}, 1000).get(0)));
            assertTrue(n.pskSelected());
            assertFalse(n.requestAcknowledged());
        } finally { keys.destroy(); }
    }

    @Test public void emptyAckOnlyAdvancesTransportThenWatchRequestSelectsPsk() {
        IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
        try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
            byte[] ack = IkeV2SessionCrypto.createPinAuthMethodEmptyResponseForTest(new SecureRandom(), keys).get(0);
            assertNull(n.accept(ack));
            assertNull(n.accept(ack));
            assertTrue(n.requestAcknowledged());
            assertFalse(n.pskSelected());
            assertEquals(Integer.valueOf(0), n.accept(authMethodResponse(keys, 0, 0, new byte[]{1, 0, 1, 1}, 1000).get(0)));
            assertTrue(n.pskSelected());
        } finally { keys.destroy(); }
    }

    @Test public void rejectsWrongMethodDuplicateSaltTruncatedTlvAndAeadTamper() {
        for (byte[] tlvs : new byte[][]{
                {1, 0, 1, 2}, {1, 0, 1, 1, 1, 0, 1, 1},
                {1, 0, 1, 1, 2, 0, 1, 0}, {1, 0, 2, 1}, {9, 0, 0}}) {
            IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
            try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
                byte[] packet = authMethodResponse(keys, 0x20, 3, tlvs, 1000).get(0);
                assertThrows(IllegalArgumentException.class, () -> n.accept(packet));
                assertFalse(n.pskSelected());
            } finally { keys.destroy(); }
        }
        IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
        try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
            byte[] packet = authMethodResponse(keys, 0x20, 3, new byte[]{1, 0, 1, 1}, 1000).get(0);
            packet[packet.length - 1] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> n.accept(packet));
            assertFalse(n.pskSelected());
        } finally { keys.destroy(); }
    }

    @Test public void acceptsReorderedFragmentsButRequiresAckForPeerRequest() {
        IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
        try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
            byte[] peer = authMethodResponse(keys, 0, 0, new byte[]{1, 0, 1, 1}, 1000).get(0);
            assertThrows(IllegalArgumentException.class, () -> n.accept(peer));
            byte[] tlvs = new byte[104]; // Auth method plus an unknown optional TLV.
            System.arraycopy(new byte[]{1, 0, 1, 1, 9, 0, 97}, 0, tlvs, 0, 7);
            List<byte[]> packets = authMethodResponse(keys, 0x20, 3, tlvs, 110);
            assertTrue(packets.size() > 1);
            int last = packets.size() - 1;
            assertNull(n.accept(packets.get(last)));
            assertNull(n.accept(packets.get(last)));
            for (int i = last - 1; i >= 0; i--) {
                assertEquals(i == 0, n.accept(packets.get(i)) != null);
            }
            assertTrue(n.pskSelected());
        } finally { keys.destroy(); }
    }

    @Test public void rejectsClosedNegotiation() {
        IkeV2SessionCrypto.IkeSaKeys keys = emptySaKeys();
        try (OpticalAuthMethodNegotiation n = new OpticalAuthMethodNegotiation(keys)) {
            n.close();
            assertFalse(n.pskSelected());
            assertThrows(IllegalStateException.class, () -> n.accept(new byte[0]));
        } finally { keys.destroy(); }
    }

    private static List<byte[]> authMethodResponse(IkeV2SessionCrypto.IkeSaKeys keys,
            int direction, int mid, byte[] tlvs, int maxSize) {
        byte[] plaintext = new byte[8 + tlvs.length];
        plaintext[2] = (byte) (plaintext.length >>> 8);
        plaintext[3] = (byte) plaintext.length;
        plaintext[6] = (byte) 0xc5; plaintext[7] = 0x46;
        System.arraycopy(tlvs, 0, plaintext, 8, tlvs.length);
        return IkeV2SessionCrypto.encryptProtectedPayloadWithDirectionFlags(new SecureRandom(),
                keys.initiatorSpi, keys.responderSpi, keys.skEr, direction, 37, mid,
                plaintext, 41, maxSize);
    }

    private static IkeV2SessionCrypto.IkeSaKeys emptySaKeys() {
        return new IkeV2SessionCrypto.IkeSaKeys(new byte[64], new byte[36], new byte[36],
                new byte[64], new byte[64], new byte[8], new byte[8], new byte[32], new byte[32]);
    }

    // --- OpticalPairingCodeTest ---

    private static final String SYNTHETIC_KEY = "0123456789abcdef".repeat(4);

    private static byte[] pairingCodePayload(String value) {
        return Arrays.copyOf(value.getBytes(StandardCharsets.US_ASCII), 110);
    }

    private static byte[] setupAdvertisement(int identifier, int compatibility, long version) {
        byte[] setup = new byte[12]; setup[0] = 0x20;
        System.arraycopy(WatchSetupMetadataCodec.encodeIdentifier(4, identifier, 19, 14), 0, setup, 1, 4);
        System.arraycopy(WatchSetupMetadataCodec.encodeExtendedMetadata(compatibility, 7, 5, false, version, null), 0, setup, 5, 7);
        return setup;
    }

    @Test public void bindsOpticalKeyToTheAdvertisedWatchAndErasesOnClose() {
        byte[] raw = pairingCodePayload("4--25--12345EOT--" + SYNTHETIC_KEY + "--14--19&&26.2");
        OpticalPairingCode code = OpticalPairingCode.parse(raw);
        byte[] advertisement = setupAdvertisement(12345, 25, 0x001a0200L);
        byte[] secret = code.boundSharedSecret(advertisement);
        assertEquals(44, secret.length);
        assertArrayEquals(advertisement, Arrays.copyOfRange(secret, 32, 44));
        assertEquals("12345EOT", code.advertisedName);
        byte[] authentication = code.authenticationData();
        assertArrayEquals(Arrays.copyOf(secret, 32), authentication);
        Arrays.fill(authentication, (byte) 0);
        assertArrayEquals(Arrays.copyOf(secret, 32), code.authenticationData());
        Arrays.fill(raw, (byte) 0);
        assertEquals(44, code.boundSharedSecret(advertisement).length);
        assertThrows(IllegalArgumentException.class, () -> code.boundSharedSecret(setupAdvertisement(54321, 25, 0x001a0200L)));
        assertThrows(IllegalArgumentException.class, () -> code.boundSharedSecret(setupAdvertisement(12345, 26, 0x001a0200L)));
        assertThrows(IllegalArgumentException.class, () -> code.boundSharedSecret(setupAdvertisement(12345, 25, 0x001a0300L)));
        code.close(); code.close();
        assertThrows(IllegalArgumentException.class, () -> code.boundSharedSecret(advertisement));
        assertThrows(IllegalStateException.class, code::authenticationData);
    }

    @Test public void rejectsUnsupportedProfilesAndDoesNotDisclosePayloadInErrors() {
        for (String value : new String[]{
                "3--25--12345EOT--" + SYNTHETIC_KEY + "--14--19&&26.2",
                "4--25--12345EOT--" + SYNTHETIC_KEY.substring(2) + "--14--19&&26.2",
                "4--25--12345EOT--" + "z".repeat(64) + "--14--19&&26.2",
                "4--25--12345EOT--" + SYNTHETIC_KEY + "--15--19&&26.2",
                "4--25--12345EOT--" + SYNTHETIC_KEY + "--14--19&&invalid",
                "4--25--12345EOT--" + SYNTHETIC_KEY + "--14--19--extra"
        }) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> OpticalPairingCode.parse(pairingCodePayload(value)));
            assertFalse(error.getMessage().contains(SYNTHETIC_KEY));
        }
        assertThrows(IllegalArgumentException.class, () -> OpticalPairingCode.parse(new byte[109]));
    }

    // --- OpticalPskSessionTest ---

    // Independent Python stdlib hmac/sha512 vectors. Every input is synthetic:
    // key=sequence(0,44), SA_INIT I=sequence(1,264), R=sequence(0x31,210),
    // Ni=sequence(0xa0,32), Nr=sequence(0xc0,32), SKpi/pr=sequence(0x40/80,64),
    // IntAuth I/R=sequence(0xa0/e0,64), IKE_AUTH MID=2, IDi={13,0,0,0}.
    private static final byte[] INITIATOR_MAC = BridgeTestBytes.hex(
            "917ee2a91c96bd722ab3a9fa08c2e17b93122cb796e432cda5152fc29ed46c64d"
            + "5fc4e5e81ee7f714cc4511203dbdee7ae3db28030b416d883608305a8cd8d17");
    private static final byte[] RESPONDER_MAC = BridgeTestBytes.hex(
            "1be4026e5b0755531d5975949254077b2481f5052c5ef1ecf51d120c07f755a5d"
            + "d4c70394740081718577250f34a425c72f7f083cd0a64a6bfb7313233f35cdd");

    @Test public void signsRequestAndVerifiesIndependentResponderVector() {
        try (PskFixture f = new PskFixture()) {
            List<byte[]> packets = f.session.request(new SecureRandom());
            assertEquals(1, packets.size());
            IkeV2SessionCrypto.DecryptedIntermediatePart part =
                    IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(
                            packets.get(0), f.keys.initiatorSpi, f.keys.responderSpi,
                            f.keys.skEi, 8, 35, 2);
            assertEquals(35, part.firstInnerPayload);
            assertArrayEquals(new byte[]{41, 0, 0, 8, 13, 0, 0, 0},
                    Arrays.copyOf(part.plaintext, 8));
            assertArrayEquals(INITIATOR_MAC, Arrays.copyOfRange(part.plaintext,
                    part.plaintext.length - 64, part.plaintext.length));
            assertFalse(f.session.authenticated());
            IkeV2SessionCrypto.IkeAuthResponse result = f.session.acceptResponse(
                    f.peer(RESPONDER_MAC, 2, f.id(), 2, 1000).get(0));
            assertNotNull(result);
            assertTrue(f.session.authenticated());
            assertThrows(IllegalStateException.class, () -> f.session.request(new SecureRandom()));
            assertThrows(IllegalStateException.class, () -> f.session.acceptResponse(packets.get(0)));
        }
    }

    @Test public void rejectsWrongMacIdentityMethodAndMessageId() {
        for (int mutation = 0; mutation < 5; mutation++) {
            try (PskFixture f = new PskFixture()) {
                f.session.request(new SecureRandom());
                byte[] mac = RESPONDER_MAC.clone(), id = f.id();
                int method = 2, message = 2;
                if (mutation == 0) mac[0] ^= 1;
                if (mutation == 1) id[id.length - 1] ^= 1;
                if (mutation == 2) method = 13;
                if (mutation == 3) message = 4;
                byte[] packet = f.peer(mac, method, id, message, 1000).get(0);
                if (mutation == 4) packet[packet.length - 1] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> f.session.acceptResponse(packet));
                assertFalse(f.session.authenticated());
            }
        }
    }

    @Test public void requiresBoundSecretAndIntermediateTranscripts() {
        for (boolean changeSecret : new boolean[]{true, false}) {
            try (PskFixture f = new PskFixture()) {
                byte[] secret = BridgeTestBytes.sequence(0, 44);
                byte[] intAuth = BridgeTestBytes.sequence(0xa0, 64);
                if (changeSecret) secret[43] ^= 1; else intAuth[0] ^= 1;
                try (OpticalPskSession changed = new OpticalPskSession(f.initiator, f.response,
                        f.keys, intAuth, BridgeTestBytes.sequence(0xe0, 64), secret)) {
                    changed.request(new SecureRandom());
                    byte[] packet = f.peer(RESPONDER_MAC, 2, f.id(), 2, 1000).get(0);
                    assertThrows(IllegalArgumentException.class, () -> changed.acceptResponse(packet));
                    assertFalse(changed.authenticated());
                }
            }
        }
    }

    @Test public void snapshotsTranscriptsAndAcceptsOutOfOrderFragmentRetransmission() {
        try (PskFixture f = new PskFixture()) {
            Arrays.fill(f.initiator.ikePacket, (byte) 0);
            Arrays.fill(f.response.packet, (byte) 0);
            f.session.request(new SecureRandom());
            List<byte[]> packets = f.peer(RESPONDER_MAC, 2, f.id(), 2, 110);
            assertTrue(packets.size() > 1);
            int last = packets.size() - 1;
            assertNull(f.session.acceptResponse(packets.get(last)));
            assertNull(f.session.acceptResponse(packets.get(last)));
            for (int i = last - 1; i >= 0; i--) {
                assertEquals(i == 0, f.session.acceptResponse(packets.get(i)) != null);
            }
            assertTrue(f.session.authenticated());
        }
    }

    @Test public void closePreventsRequestsAndResponsesWithoutDestroyingTransportKeys() {
        try (PskFixture f = new PskFixture()) {
            byte[] key = f.keys.skEi.clone();
            f.session.close();
            assertFalse(f.session.authenticated());
            assertArrayEquals(key, f.keys.skEi);
            assertThrows(IllegalStateException.class, () -> f.session.request(new SecureRandom()));
            assertThrows(IllegalStateException.class, () -> f.session.acceptResponse(new byte[0]));
        }
    }

    @Test public void controlRequestSelectsPskWithoutPinSalt() {
        try (PskFixture f = new PskFixture()) {
            byte[] packet = OpticalPskSession.controlMethodRequest(new SecureRandom(), f.keys).get(0);
            IkeV2SessionCrypto.DecryptedIntermediatePart part =
                    IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(packet,
                            f.keys.initiatorSpi, f.keys.responderSpi, f.keys.skEi, 8, 37, 3);
            assertEquals(41, part.firstInnerPayload);
            assertArrayEquals(BridgeTestBytes.hex("0000000c0000c54501000101"), part.plaintext);
        }
    }

    private static final class PskFixture implements AutoCloseable {
        final IkeV2Codec.InitiatorState initiator = new IkeV2Codec.InitiatorState(
                BridgeTestBytes.sequence(0x10, 8), BridgeTestBytes.sequence(0xa0, 32), new byte[56], new byte[56],
                BridgeTestBytes.sequence(1, 264), new byte[0]);
        final IkeV2SessionCrypto.ControlSaInitResponse response =
                new IkeV2SessionCrypto.ControlSaInitResponse(BridgeTestBytes.sequence(0x30, 8),
                        BridgeTestBytes.sequence(0xc0, 32), new byte[56], BridgeTestBytes.sequence(0x31, 210));
        final IkeV2SessionCrypto.IkeSaKeys keys = new IkeV2SessionCrypto.IkeSaKeys(
                BridgeTestBytes.sequence(0, 64), BridgeTestBytes.sequence(0x20, 36), BridgeTestBytes.sequence(0x50, 36),
                BridgeTestBytes.sequence(0x40, 64), BridgeTestBytes.sequence(0x80, 64), initiator.initiatorSpi,
                response.responderSpi, initiator.nonce, response.responderNonce);
        final OpticalPskSession session = new OpticalPskSession(initiator, response, keys,
                BridgeTestBytes.sequence(0xa0, 64), BridgeTestBytes.sequence(0xe0, 64), BridgeTestBytes.sequence(0, 44));

        byte[] id() {
            return BridgeTestBytes.concat(new byte[]{11, 0, 0, 0},
                    OpticalPskSession.KEY_ID.getBytes(StandardCharsets.US_ASCII));
        }

        List<byte[]> peer(byte[] mac, int method, byte[] id, int message, int maxSize) {
            byte[] plaintext = BridgeTestBytes.concat(ikePayload(39, id), ikePayload(0,
                    BridgeTestBytes.concat(new byte[]{(byte) method, 0, 0, 0}, mac)));
            return IkeV2SessionCrypto.encryptProtectedPayload(new SecureRandom(),
                    keys.initiatorSpi, keys.responderSpi, keys.skEr, true, 35, message,
                    plaintext, 36, maxSize);
        }

        @Override public void close() { session.close(); keys.destroy(); }
    }

    private static byte[] ikePayload(int next, byte[] body) {
        return BridgeTestBytes.concat(new byte[]{(byte) next, 0, (byte) ((body.length + 4) >>> 8),
                (byte) (body.length + 4)}, body);
    }
}
