package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.junit.Test;

public final class OrdinaryIkeInformationalTest {
    private static final int LINK_DIRECTOR_NOTIFY = 0xc60e;

    @Test
    public void chacha20IkeKeysRoundTripLinkDirectorAndPostConnectAck() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys(true);
        OrdinaryIkeInformational.LinkDirectorRequest request = null;
        OrdinaryIkeInformational.PostConnectResponse ack = null;
        try {
            request = OrdinaryIkeInformational.createLinkDirectorRequest(
                    random,
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    keys,
                    8,
                    12345,
                    LinkDirectorMessageCodec.HELLO);
            IkeV2SessionCrypto.DecryptedIntermediatePart decrypted =
                    IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(
                            request.packet,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            8,
                            true);
            try {
                assertEquals(IkeV2Codec.PAYLOAD_NOTIFY, decrypted.firstInnerPayload);
                assertTrue(decrypted.plaintext.length > 0);
            } finally {
                wipe(decrypted.plaintext);
            }
            ack = OrdinaryIkeInformational.authenticatePostConnectRequestAndCreateResponse(
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    keys,
                    request.packet,
                    8, false);
            OrdinaryIkeInformational.authenticatePostConnectResponse(
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    keys,
                    ack.packet,
                    8);
            assertEquals(
                    OrdinaryIkeInformational.EMPTY_RESPONSE_PACKET_LENGTH,
                    ack.packet.length);
        } finally {
            if (request != null) {
                request.destroy();
            }
            if (ack != null) {
                ack.destroy();
            }
            keys.destroy();
        }
    }

    @Test
    public void ikeDeleteAuthenticatesInBothDirectionsWithEmptySpiList() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        try {
            for (var role : NrLinkBluetoothPrelude.LocalRole.values()) {
                boolean initiator = role == NrLinkBluetoothPrelude.LocalRole.INITIATOR;
                byte[] packet = OrdinaryIkeInformational.createIkeDeleteRequest(random, role, keys, 9);
                byte[] tampered = packet.clone();
                tampered[tampered.length - 1] ^= 1;
                try {
                    var decrypted = IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(
                            packet, keys.initiatorSpi, keys.responderSpi,
                            initiator ? keys.skEi : keys.skEr,
                            initiator ? IkeV2Codec.IKE_FLAG_INITIATOR : 0,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 9);
                    assertEquals(42, decrypted.firstInnerPayload);
                    org.junit.Assert.assertArrayEquals(new byte[] {0, 0, 0, 8, 1, 0, 0, 0}, decrypted.plaintext);
                    wipe(decrypted.plaintext);
                    assertThrows(RuntimeException.class, () ->
                            IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(
                                    tampered, keys.initiatorSpi, keys.responderSpi,
                                    initiator ? keys.skEi : keys.skEr,
                                    initiator ? IkeV2Codec.IKE_FLAG_INITIATOR : 0,
                                    IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 9));
                } finally { wipe(packet); wipe(tampered); }
            }
        } finally { keys.destroy(); }
    }

    @Test
    public void emitsAuthenticatedProxyNotify0xC60DWithIpv6PortAndCriteriaTlv() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] endpoint = new byte[]{
                (byte) 0xfd, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02
        };
        try {
            for (NrLinkBluetoothPrelude.LocalRole sender : NrLinkBluetoothPrelude.LocalRole.values()) {
                boolean initiator = sender == NrLinkBluetoothPrelude.LocalRole.INITIATOR;
                OrdinaryIkeInformational.ProxyNotifyRequest req = OrdinaryIkeInformational.createProxyNotifyRequest(
                        random, sender, keys, 3, endpoint, ShoesProxyCodec.PROXY_PORT);
                try {
                    var decrypted = IkeV2SessionCrypto.decryptProtectedPacketWithDirectionFlags(
                            req.packet, keys.initiatorSpi, keys.responderSpi,
                            initiator ? keys.skEi : keys.skEr,
                            initiator ? IkeV2Codec.IKE_FLAG_INITIATOR : 0,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3);
                    assertEquals(IkeV2Codec.PAYLOAD_NOTIFY, decrypted.firstInnerPayload);
                    // Notify header (8B) + IPv6 (16B) + port (2B) + NRTLV(51, 8, 1L) (11B) = 37 bytes
                    assertEquals(37, decrypted.plaintext.length);
                    assertEquals(0xc60d, ((decrypted.plaintext[6] & 0xff) << 8) | (decrypted.plaintext[7] & 0xff));
                    org.junit.Assert.assertArrayEquals(endpoint, Arrays.copyOfRange(decrypted.plaintext, 8, 24));
                    assertEquals(ShoesProxyCodec.PROXY_PORT,
                            ((decrypted.plaintext[24] & 0xff) << 8) | (decrypted.plaintext[25] & 0xff));
                    assertEquals(51, decrypted.plaintext[26] & 0xff);
                    assertEquals(8, ((decrypted.plaintext[27] & 0xff) << 8) | (decrypted.plaintext[28] & 0xff));
                    assertEquals(1, decrypted.plaintext[36] & 0xff);
                    wipe(decrypted.plaintext);
                } finally {
                    req.destroy();
                }
            }
        } finally {
            keys.destroy();
        }
    }

    @Test
    public void emitsAuthenticatedAnnouncementsForBothIkeRolesAndRejectsTampering() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        try {
            for (NrLinkBluetoothPrelude.LocalRole sender : NrLinkBluetoothPrelude.LocalRole.values()) {
                NrLinkBluetoothPrelude.LocalRole peer = sender == NrLinkBluetoothPrelude.LocalRole.INITIATOR
                        ? NrLinkBluetoothPrelude.LocalRole.RESPONDER : NrLinkBluetoothPrelude.LocalRole.INITIATOR;
                for (int type : new int[] {LinkDirectorMessageCodec.HELLO, LinkDirectorMessageCodec.DEVICE_LINK_STATE}) {
                    OrdinaryIkeInformational.LinkDirectorRequest request = OrdinaryIkeInformational
                            .createLinkDirectorRequest(random, sender, keys, 8, 12345, type);
                    OrdinaryIkeInformational.PostConnectResponse ack = null;
                    byte[] tampered = request.packet.clone();
                    tampered[tampered.length - 1] ^= 1;
                    try {
                        assertThrows(RuntimeException.class, () -> OrdinaryIkeInformational
                                .authenticatePostConnectRequestAndCreateResponse(random, peer, keys, tampered, 8, false));
                        ack = OrdinaryIkeInformational.authenticatePostConnectRequestAndCreateResponse(
                                random, peer, keys, request.packet, 8, false);
                        assertEquals(OrdinaryIkeInformational.PostConnectRequestKind.LINK_DIRECTOR, ack.requestKind);
                        assertFalse(ack.peerClassCUnlocked);
                        assertTrue(ack.linkDirectorStructure.contains("type=" + type + " length=" + (type == 1 ? 0 : 1)));
                        OrdinaryIkeInformational.authenticatePostConnectResponse(sender, keys, ack.packet, 8);
                    } finally {
                        request.destroy();
                        if (ack != null) ack.destroy();
                        wipe(tampered);
                    }
                }
            }
        } finally { keys.destroy(); }
    }

    @Test
    public void acknowledgesLinkDirectorThenAcceptsClassCUnlock() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] linkDirector = linkDirectorMessage(
                List.of(tlv(1, new byte[0])));
        byte[] request = protectedResponderRequest(
                random,
                keys,
                0,
                LINK_DIRECTOR_NOTIFY,
                linkDirector);
        OrdinaryIkeInformational.PostConnectResponse response = null;
        OrdinaryIkeInformational.UnlockRequest unlock = null;
        OrdinaryIkeInformational.PostConnectResponse unlockResponse =
                null;
        try {
            response = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            keys,
                            request,
                            0, false);
            assertEquals(
                    OrdinaryIkeInformational
                            .PostConnectRequestKind.LINK_DIRECTOR,
                    response.requestKind);
            assertFalse(response.peerClassCUnlocked);
            assertEquals(
                    "version=2 tlvBytes=3 tlvCount=1 "
                            + "entries=[{type=1 length=0}]; "
                            + "identifier/value bytes logged=false",
                    response.linkDirectorStructure);
            OrdinaryIkeInformational.authenticatePostConnectResponse(
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    keys,
                    response.packet,
                    0);

            unlock = OrdinaryIkeInformational
                    .createClassCUnlockRequest(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            keys,
                            1,
                            true);
            unlockResponse = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            keys,
                            unlock.packet,
                            1, false);
            assertEquals(
                    OrdinaryIkeInformational
                            .PostConnectRequestKind.CLASS_C_UNLOCK,
                    unlockResponse.requestKind);
            assertTrue(unlockResponse.peerClassCUnlocked);
            OrdinaryIkeInformational.authenticatePostConnectResponse(
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    keys,
                    unlockResponse.packet,
                    1);
        } finally {
            if (response != null) {
                response.destroy();
            }
            if (unlock != null) {
                unlock.destroy();
            }
            if (unlockResponse != null) {
                unlockResponse.destroy();
            }
            wipe(linkDirector);
            wipe(request);
            keys.destroy();
        }
    }

    @Test
    public void acceptsRecoveredAndOpaqueLinkDirectorTlvs() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        List<byte[]> tlvs = new ArrayList<>();
        tlvs.add(tlv(1, new byte[0]));
        tlvs.add(tlv(2, sequence(0x10, 18)));
        tlvs.add(tlv(3, sequence(0x30, 6)));
        tlvs.add(tlv(4, sequence(0x40, 64)));
        tlvs.add(tlv(5, new byte[]{1}));
        tlvs.add(tlv(6, new byte[]{1}));
        tlvs.add(tlv(7, new byte[]{1}));
        tlvs.add(tlv(8, new byte[0]));
        tlvs.add(tlv(9, sequence(0x50, 18)));
        tlvs.add(tlv(10, new byte[]{1}));
        tlvs.add(tlv(11, sequence(0x60, 8)));
        tlvs.add(tlv(12, sequence(0x70, 24)));
        tlvs.add(tlv(13, sequence(0x20, 9)));
        tlvs.add(tlv(14, new byte[]{10}));
        tlvs.add(tlv(15, new byte[]{'U', 'S'}));
        tlvs.add(tlv(16, sequence(0x30, 12)));
        tlvs.add(tlv(17, sequence(0x40, 12)));
        tlvs.add(tlv(18, new byte[]{1}));
        tlvs.add(tlv(19, sequence(0x50, 12)));
        tlvs.add(tlv(20, sequence(0x60, 16)));
        tlvs.add(tlv(21, sequence(0x70, 16)));
        tlvs.add(tlv(22, new byte[]{1}));
        tlvs.add(tlv(23, sequence(0x20, 32)));
        tlvs.add(tlv(0xff, sequence(0x30, 3)));
        tlvs.add(tlv(0xfe, new byte[0]));
        tlvs.add(tlv(6, new byte[]{3}));
        tlvs.add(tlv(4, new byte[0]));
        byte[] linkDirector = linkDirectorMessage(tlvs);
        byte[] request = protectedResponderRequest(
                random,
                keys,
                0,
                LINK_DIRECTOR_NOTIFY,
                linkDirector);
        OrdinaryIkeInformational.PostConnectResponse response = null;
        try {
            response = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            keys,
                            request,
                            0, false);
            assertEquals(
                    OrdinaryIkeInformational
                            .PostConnectRequestKind.LINK_DIRECTOR,
                    response.requestKind);
            assertTrue(response.linkDirectorStructure.contains(
                    "{type=14 length=1}"));
            assertTrue(response.linkDirectorStructure.contains(
                    "{type=254 length=0}"));
        } finally {
            if (response != null) {
                response.destroy();
            }
            for (byte[] tlv : tlvs) {
                wipe(tlv);
            }
            wipe(linkDirector);
            wipe(request);
            keys.destroy();
        }
    }

    @Test
    public void rejectsMalformedLinkDirectorMessages() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        List<byte[]> invalid = new ArrayList<>();
        try {
            byte[] wrongVersion = linkDirectorMessage(
                    List.of(tlv(1, new byte[0])));
            wrongVersion[0] = 1;
            invalid.add(wrongVersion);

            byte[] reservedSet = linkDirectorMessage(
                    List.of(tlv(1, new byte[0])));
            reservedSet[4] = 1;
            invalid.add(reservedSet);

            byte[] wrongDeclaredLength = linkDirectorMessage(
                    List.of(tlv(1, new byte[0])));
            wrongDeclaredLength[3] = 4;
            invalid.add(wrongDeclaredLength);

            invalid.add(linkDirectorMessage(
                    List.of(new byte[]{2, 0, 18})));

            for (int index = 0; index < invalid.size(); index++) {
                int messageId = index;
                byte[] request = protectedResponderRequest(
                        random,
                        keys,
                        messageId,
                        LINK_DIRECTOR_NOTIFY,
                        invalid.get(index));
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeInformational
                                    .authenticatePostConnectRequestAndCreateResponse(
                                            random,
                                            NrLinkBluetoothPrelude
                                                    .LocalRole.INITIATOR,
                                            keys,
                                            request,
                                            messageId, false));
                } finally {
                    wipe(request);
                }
            }
        } finally {
            for (byte[] message : invalid) {
                wipe(message);
            }
            keys.destroy();
        }
    }

    @Test
    public void legacyPostConnectEmptyDpdReturnsEmptyAck() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] dpdPacket = null;
        OrdinaryIkeInformational.PostConnectResponse response = null;
        try {
            dpdPacket = IkeV2SessionCrypto
                    .encryptEmptyProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            2);
            response = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            keys,
                            dpdPacket,
                            2,
                            true);
            assertEquals(
                    OrdinaryIkeInformational.EMPTY_RESPONSE_PACKET_LENGTH,
                    response.packet.length);
        } finally {
            if (response != null) {
                response.destroy();
            }
            wipe(dpdPacket);
            keys.destroy();
        }
    }

    @Test
    public void legacyPostConnectDeletePayloadReturnsEmptyAck() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        OrdinaryIkeInformational.PostConnectResponse response = null;
        // Child SA DELETE: next=0, flags=0, len=12, protocol=ESP(3),
        // spiSize=4, spiCount=1, one 4-byte SPI.
        byte[] deletePlaintext = {
                0, 0, 0, 12, 3, 4, 0, 1,
                (byte) 0x11, (byte) 0x22, (byte) 0x33, (byte) 0x44};
        List<byte[]> packets = null;
        try {
            packets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            2,
                            deletePlaintext,
                            IkeV2Codec.PAYLOAD_DELETE,
                            OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE);
            assertEquals(1, packets.size());
            response = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            keys,
                            packets.get(0),
                            2,
                            true);
            assertEquals(
                    OrdinaryIkeInformational.PostConnectRequestKind.IKE_DELETE,
                    response.requestKind);
            assertEquals(
                    OrdinaryIkeInformational.EMPTY_RESPONSE_PACKET_LENGTH,
                    response.packet.length);
        } finally {
            if (packets != null) {
                for (byte[] packet : packets) wipe(packet);
            }
            wipe(deletePlaintext);
            if (response != null) {
                response.destroy();
            }
            keys.destroy();
        }
    }

    @Test
    public void legacyPostConnectRejectsInvalidDeletePayload() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[][] invalidDeletes = {
                // Valid-shape IKE SA DELETE (protocolId=1, spiSize=0, spiCount=0) is rejected post-connect.
                {0, 0, 0, 8, 1, 0, 0, 0},
                // IKE DELETE with non-zero spiCount.
                {0, 0, 0, 12, 1, 0, 0, 1, 0, 0, 0, 0},
                // Malformed Child SA DELETE: ESP(3), spiSize=4, spiCount=0.
                {0, 0, 0, 8, 3, 4, 0, 0},
                // Malformed Child SA DELETE: ESP(3), spiSize=4, spiCount=1, truncated SPI.
                {0, 0, 0, 10, 3, 4, 0, 1, (byte) 0x11, (byte) 0x22}
        };
        try {
            for (byte[] malformed : invalidDeletes) {
                List<byte[]> packets = null;
                try {
                    packets = IkeV2SessionCrypto
                            .encryptProtectedPayloadWithDirectionFlags(
                                    random,
                                    keys.initiatorSpi,
                                    keys.responderSpi,
                                    keys.skEi,
                                    IkeV2Codec.IKE_FLAG_INITIATOR,
                                    IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                                    2,
                                    malformed,
                                    IkeV2Codec.PAYLOAD_DELETE,
                                    OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE);
                    assertEquals(1, packets.size());
                    byte[] packet = packets.get(0);
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeInformational
                                    .authenticatePostConnectRequestAndCreateResponse(
                                            random,
                                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                            keys,
                                            packet,
                                            2,
                                            true));
                } finally {
                    if (packets != null) {
                        for (byte[] p : packets) wipe(p);
                    }
                }
            }
        } finally {
            for (byte[] malformed : invalidDeletes) wipe(malformed);
            keys.destroy();
        }
    }

    @Test
    public void nonLegacyPostConnectRejectsIkeDeleteAndEmptyDpd() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] deletePlaintext = {
                0, 0, 0, 12, 3, 4, 0, 1,
                (byte) 0x11, (byte) 0x22, (byte) 0x33, (byte) 0x44};
        List<byte[]> deletePackets = null;
        byte[] dpdPacket = null;
        try {
            deletePackets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            4,
                            deletePlaintext,
                            IkeV2Codec.PAYLOAD_DELETE,
                            OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE);
            assertEquals(1, deletePackets.size());
            byte[] deletePacket = deletePackets.get(0);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeInformational
                            .authenticatePostConnectRequestAndCreateResponse(
                                    random,
                                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                    keys,
                                    deletePacket,
                                    4,
                                    false));

            dpdPacket = IkeV2SessionCrypto
                    .encryptEmptyProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            5);
            byte[] emptyDpd = dpdPacket;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeInformational
                            .authenticatePostConnectRequestAndCreateResponse(
                                    random,
                                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                    keys,
                                    emptyDpd,
                                    5,
                                    false));
        } finally {
            if (deletePackets != null) {
                for (byte[] packet : deletePackets) wipe(packet);
            }
            wipe(deletePlaintext);
            wipe(dpdPacket);
            keys.destroy();
        }
    }

    @Test
    public void legacyPostConnectEmptyPayloadWithNonZeroSkFlagsThrowsInvalidSkFraming()
            throws Exception {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] cipherKey = null;
        byte[] salt = null;
        byte[] explicitIv = new byte[IkeV2SessionCrypto.AES_GCM_EXPLICIT_IV_LENGTH];
        byte[] nonce = null;
        byte[] aad = new byte[IkeV2SessionCrypto.IKE_HEADER_LENGTH
                + IkeV2SessionCrypto.GENERIC_PAYLOAD_HEADER_LENGTH];
        byte[] paddedPlaintext = new byte[]{0};
        byte[] ciphertextAndTag = null;
        byte[] packet = null;
        try {
            random.nextBytes(explicitIv);
            int protectedPayloadLength =
                    IkeV2SessionCrypto.GENERIC_PAYLOAD_HEADER_LENGTH
                            + explicitIv.length
                            + paddedPlaintext.length
                            + 16;
            int totalLength = IkeV2SessionCrypto.IKE_HEADER_LENGTH + protectedPayloadLength;
            System.arraycopy(keys.initiatorSpi, 0, aad, 0, 8);
            System.arraycopy(keys.responderSpi, 0, aad, 8, 8);
            aad[16] = IkeV2SessionCrypto.PAYLOAD_SK;
            aad[17] = 0x20;
            aad[18] = IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL;
            aad[19] = IkeV2Codec.IKE_FLAG_INITIATOR;
            aad[23] = 2; // messageId = 2
            aad[26] = (byte) (totalLength >>> 8);
            aad[27] = (byte) totalLength;
            aad[28] = IkeV2Codec.PAYLOAD_NONE;
            aad[29] = (byte) 0x80; // non-zero protectedPayloadFlags
            putBe16(aad, 30, protectedPayloadLength);

            cipherKey = Arrays.copyOf(keys.skEi, 32);
            salt = Arrays.copyOfRange(keys.skEi, 32, 36);
            nonce = new byte[salt.length + explicitIv.length];
            System.arraycopy(salt, 0, nonce, 0, salt.length);
            System.arraycopy(explicitIv, 0, nonce, salt.length, explicitIv.length);
            GCMBlockCipher gcm = new GCMBlockCipher(AESEngine.newInstance());
            gcm.init(true, new AEADParameters(new KeyParameter(cipherKey), 128, nonce, aad));
            ciphertextAndTag = new byte[gcm.getOutputSize(paddedPlaintext.length)];
            int len = gcm.processBytes(paddedPlaintext, 0, paddedPlaintext.length, ciphertextAndTag, 0);
            len += gcm.doFinal(ciphertextAndTag, len);
            assertEquals(ciphertextAndTag.length, len);

            packet = new byte[totalLength];
            System.arraycopy(aad, 0, packet, 0, aad.length);
            System.arraycopy(explicitIv, 0, packet, aad.length, explicitIv.length);
            System.arraycopy(ciphertextAndTag, 0, packet, aad.length + explicitIv.length, ciphertextAndTag.length);

            byte[] invalidPacket = packet;
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeInformational
                            .authenticatePostConnectRequestAndCreateResponse(
                                    random,
                                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                    keys,
                                    invalidPacket,
                                    2,
                                    true));
            assertTrue(failure.getMessage(), failure.getMessage().contains("invalid SK framing"));
        } finally {
            wipe(packet);
            wipe(ciphertextAndTag);
            wipe(paddedPlaintext);
            wipe(aad);
            wipe(nonce);
            wipe(explicitIv);
            wipe(salt);
            wipe(cipherKey);
            keys.destroy();
        }
    }

    @Test
    public void legacyPostConnectRejectsFragmentedSkf() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] plaintext = notifyPayload(
                LINK_DIRECTOR_NOTIFY,
                linkDirectorMessage(List.of(tlv(1, new byte[64]))));
        List<byte[]> packets = null;
        try {
            packets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            2,
                            plaintext,
                            IkeV2Codec.PAYLOAD_NOTIFY,
                            100);
            assertTrue(packets.size() > 1);
            byte[] fragmented = packets.get(0);
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeInformational
                            .authenticatePostConnectRequestAndCreateResponse(
                                    random,
                                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                    keys,
                                    fragmented,
                                    2,
                                    true));
            assertTrue(failure.getMessage(), failure.getMessage().contains("fragmented"));
        } finally {
            if (packets != null) {
                for (byte[] p : packets) wipe(p);
            }
            wipe(plaintext);
            keys.destroy();
        }
    }

    @Test
    public void chacha20PostConnectTamperedTagIsRejected() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys(true);
        OrdinaryIkeInformational.PostConnectResponse ack = null;
        byte[] plaintext = notifyPayload(
                LINK_DIRECTOR_NOTIFY,
                linkDirectorMessage(List.of(tlv(1, new byte[0]))));
        List<byte[]> packets = null;
        byte[] tampered = null;
        try {
            packets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            2,
                            plaintext,
                            IkeV2Codec.PAYLOAD_NOTIFY,
                            OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE,
                            true);
            assertEquals(1, packets.size());
            byte[] request = packets.get(0);
            ack = OrdinaryIkeInformational
                    .authenticatePostConnectRequestAndCreateResponse(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            keys,
                            request,
                            2,
                            true);
            assertEquals(
                    OrdinaryIkeInformational.PostConnectRequestKind.LINK_DIRECTOR,
                    ack.requestKind);
            assertEquals(
                    OrdinaryIkeInformational.EMPTY_RESPONSE_PACKET_LENGTH,
                    ack.packet.length);
            OrdinaryIkeInformational.authenticatePostConnectResponse(
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    keys,
                    ack.packet,
                    2);

            tampered = request.clone();
            tampered[tampered.length - 1] ^= 0x01;
            byte[] tamperedRequest = tampered;
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeInformational
                            .authenticatePostConnectRequestAndCreateResponse(
                                    random,
                                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                    keys,
                                    tamperedRequest,
                                    2,
                                    true));
            assertTrue(
                    failure.getMessage(),
                    failure.getMessage().contains("ChaCha20-Poly1305 authentication failed"));
        } finally {
            wipe(tampered);
            if (packets != null) {
                for (byte[] p : packets) wipe(p);
            }
            wipe(plaintext);
            if (ack != null) {
                ack.destroy();
            }
            keys.destroy();
        }
    }

    @Test
    public void elevenPayloadIdentityShapeIsRejectedForClassDAndClassC() {
        List<OrdinaryIkeAuthWireCodec.Payload> payloads = new ArrayList<>();
        try {
            int[] types = new int[]{
                    OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR,
                    IkeV2Codec.PAYLOAD_NOTIFY,
                    OrdinaryIkeAuth.PAYLOAD_ID_RESPONDER,
                    OrdinaryIkeAuth.PAYLOAD_AUTH,
                    IkeV2Codec.PAYLOAD_NOTIFY,
                    IkeV2Codec.PAYLOAD_NOTIFY,
                    IkeV2Codec.PAYLOAD_NOTIFY,
                    IkeV2Codec.PAYLOAD_SA,
                    OrdinaryIkeAuth.PAYLOAD_TRAFFIC_SELECTOR_INITIATOR,
                    OrdinaryIkeAuth.PAYLOAD_TRAFFIC_SELECTOR_RESPONDER,
                    IkeV2Codec.PAYLOAD_NOTIFY};
            for (int type : types) {
                payloads.add(new OrdinaryIkeAuthWireCodec.Payload(type, new byte[]{1}));
            }
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeAuthWireCodec
                            .validateLegacyS3InitiatorPayloadTypes(
                                    OrdinaryIkeAuth.DataClass.CLASS_D,
                                    payloads));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeAuthWireCodec
                            .validateLegacyS3InitiatorPayloadTypes(
                                    OrdinaryIkeAuth.DataClass.CLASS_C,
                                    payloads));
        } finally {
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
        }
    }

    private static byte[] protectedResponderRequest(
            SecureRandom random,
            IkeV2SessionCrypto.IkeSaKeys keys,
            int messageId,
            int notifyType,
            byte[] notifyData) {
        byte[] plaintext = notifyPayload(
                notifyType,
                notifyData);
        try {
            List<byte[]> packets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEr,
                            0,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            messageId,
                            plaintext,
                            IkeV2Codec.PAYLOAD_NOTIFY,
                            OrdinaryIkeInformational
                                    .MAXIMUM_PACKET_SIZE);
            assertEquals(1, packets.size());
            return packets.get(0).clone();
        } finally {
            wipe(plaintext);
        }
    }

    @Test
    public void legacyPostConnectResponseAcceptsAuthenticatedNonEmptyNotifyAndRejectsTampering() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        byte[] linkDirector = linkDirectorMessage(
                List.of(tlv(1, new byte[0])));
        byte[] plaintext = notifyPayload(
                LINK_DIRECTOR_NOTIFY,
                linkDirector);
        List<byte[]> packets = null;
        try {
            packets = IkeV2SessionCrypto
                    .encryptProtectedPayloadWithDirectionFlags(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            IkeV2Codec.IKE_FLAG_INITIATOR
                                    | IkeV2Codec.IKE_FLAG_RESPONSE,
                            IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                            3,
                            plaintext,
                            IkeV2Codec.PAYLOAD_NOTIFY,
                            OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE);
            assertEquals(1, packets.size());
            byte[] response = packets.get(0).clone();
            byte[] tampered = response.clone();
            tampered[response.length - 1] ^= 1;
            try {
                String structure =
                        OrdinaryIkeInformational
                                .authenticateLegacyPostConnectResponse(
                                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                        keys,
                                        response,
                                        3);
                assertTrue(structure.contains("type=0xC60E"));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeInformational
                                .authenticateLegacyPostConnectResponse(
                                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                        keys,
                                        tampered,
                                        3));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeInformational
                                .authenticatePostConnectResponse(
                                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                        keys,
                                        response,
                                        3));
            } finally {
                wipe(response);
                wipe(tampered);
            }
        } finally {
            wipe(plaintext);
            wipe(linkDirector);
            keys.destroy();
        }
    }

    @Test
    public void acceptsWatchOs27MetadataInformationalFlagsAndRejectsShortFlags() {
        SecureRandom random = new SecureRandom();
        IkeV2SessionCrypto.IkeSaKeys keys = testKeys();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] uuid = sequence(0x21, 16);
        byte[] prelude = NrLinkBluetoothPrelude.encodeFreshModern(uuid, false, false);
        OrdinaryIkeAuth.ResponderProfile profile = new OrdinaryIkeAuth.ResponderProfile(
                addresses, prelude, "Apple Watch", "24R365",
                "12345678-1234-1234-1234-123456789012", 2, true, true);
        OrdinaryIkeInformational.Request base = null;
        OrdinaryIkeInformational.Response accepted = null;
        byte[] watchOs27Plaintext = null;
        byte[] shortFlagsPlaintext = null;
        try {
            base = OrdinaryIkeInformational.createRequest(random, profile, keys, 3);
            watchOs27Plaintext = base.plaintext.clone();
            int offset = 0;
            int flagsOffset = -1;
            int flagsLength = -1;
            while (offset + 8 <= watchOs27Plaintext.length) {
                int len = ((watchOs27Plaintext[offset + 2] & 0xff) << 8)
                        | (watchOs27Plaintext[offset + 3] & 0xff);
                int notifyType = ((watchOs27Plaintext[offset + 6] & 0xff) << 8)
                        | (watchOs27Plaintext[offset + 7] & 0xff);
                if (notifyType == OrdinaryIkeAuth.NOTIFY_LOCAL_FLAGS) {
                    flagsOffset = offset;
                    flagsLength = len;
                    break;
                }
                offset += len;
            }
            assertTrue(flagsOffset >= 0);
            assertEquals(16, flagsLength);
            // Live Watch8,2 / watchOS 27.2.0: ver=24, flags=[2, 0, 0, 0, 0, 0, 0, 0].
            watchOs27Plaintext[flagsOffset + 8] = 2;
            byte[] watchOs27Packet = IkeV2SessionCrypto.encryptProtectedPayload(
                    random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                    IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                    watchOs27Plaintext, IkeV2Codec.PAYLOAD_NOTIFY,
                    OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE).get(0);
            try {
                accepted = OrdinaryIkeInformational.authenticateRequestAndCreateResponse(
                        random, prelude, keys, watchOs27Packet, 3);
                assertEquals(2, accepted.peerMetadata.deviceType);
                assertTrue(accepted.peerMetadata.keysAfterFirstUnlock);
                assertTrue(accepted.peerMetadata.alwaysOnWifi);
            } finally {
                wipe(watchOs27Packet);
            }

            // Truncating NOTIFY_LOCAL_FLAGS to 7 bytes must be rejected.
            shortFlagsPlaintext = new byte[watchOs27Plaintext.length - 1];
            System.arraycopy(watchOs27Plaintext, 0, shortFlagsPlaintext, 0, flagsOffset + 15);
            putBe16(shortFlagsPlaintext, flagsOffset + 2, 15);
            System.arraycopy(watchOs27Plaintext, flagsOffset + 16,
                    shortFlagsPlaintext, flagsOffset + 15,
                    watchOs27Plaintext.length - (flagsOffset + 16));
            byte[] shortFlagsPacket = IkeV2SessionCrypto.encryptProtectedPayload(
                    random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                    IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                    shortFlagsPlaintext, IkeV2Codec.PAYLOAD_NOTIFY,
                    OrdinaryIkeInformational.MAXIMUM_PACKET_SIZE).get(0);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeInformational.authenticateRequestAndCreateResponse(
                                random, prelude, keys, shortFlagsPacket, 3));
            } finally {
                wipe(shortFlagsPacket);
            }
        } finally {
            if (accepted != null) accepted.destroy();
            if (base != null) base.destroy();
            wipe(watchOs27Plaintext);
            wipe(shortFlagsPlaintext);
            profile.destroy();
            addresses.destroy();
            wipe(prelude);
            wipe(uuid);
            keys.destroy();
        }
    }

    private static byte[] linkDirectorMessage(
            List<byte[]> tlvs) {
        int payloadLength = 0;
        for (byte[] tlv : tlvs) {
            payloadLength += tlv.length;
        }
        byte[] output = new byte[16 + payloadLength];
        output[0] = 2;
        putBe16(output, 2, payloadLength);
        byte[] identifier = sequence(0x70, 8);
        try {
            System.arraycopy(identifier, 0, output, 8, 8);
        } finally {
            wipe(identifier);
        }
        int offset = 16;
        for (byte[] tlv : tlvs) {
            System.arraycopy(tlv, 0, output, offset, tlv.length);
            offset += tlv.length;
        }
        return output;
    }

    private static byte[] tlv(
            int type,
            byte[] value) {
        byte[] output = new byte[3 + value.length];
        output[0] = (byte) type;
        putBe16(output, 1, value.length);
        System.arraycopy(value, 0, output, 3, value.length);
        return output;
    }

    private static byte[] notifyPayload(
            int type,
            byte[] data) {
        byte[] output = new byte[8 + data.length];
        putBe16(output, 2, output.length);
        putBe16(output, 6, type);
        System.arraycopy(data, 0, output, 8, data.length);
        return output;
    }

    private static IkeV2SessionCrypto.IkeSaKeys testKeys() {
        return testKeys(false);
    }

    private static IkeV2SessionCrypto.IkeSaKeys testKeys(boolean chacha20Poly1305) {
        return new IkeV2SessionCrypto.IkeSaKeys(
                sequence(0x00, 64),
                sequence(0x20, 36),
                sequence(0x50, 36),
                sequence(0x40, 64),
                sequence(0x80, 64),
                sequence(0x10, 8),
                sequence(0x30, 8),
                sequence(0xa0, 32),
                sequence(0xc0, 32),
                chacha20Poly1305);
    }

    private static byte[] sequence(
            int start,
            int length) {
        byte[] output = new byte[length];
        for (int index = 0; index < length; index++) {
            output[index] = (byte) (start + index);
        }
        return output;
    }

    private static void putBe16(
            byte[] output,
            int offset,
            int value) {
        output[offset] = (byte) (value >>> 8);
        output[offset + 1] = (byte) value;
    }

    private static void wipe(
            byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }
}
