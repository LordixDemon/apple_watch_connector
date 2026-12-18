package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

public final class OrdinaryChildSaAndClassDTest {

    // --- OrdinaryChildSaCryptoTest ---

    @Test
        public void derivesExactFirstChildKeymat() throws Exception {
            IkeV2SessionCrypto.IkeSaKeys ikeKeys =
                    deterministicIkeKeys();
            byte[] initiatorSpi =
                    BridgeTestBytes.hex("01020304");
            byte[] responderSpi =
                    BridgeTestBytes.hex("a1a2a3a4");
            OrdinaryChildSaCrypto.ChildSaKeys childKeys =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            initiatorSpi,
                            responderSpi);
            try {
                byte[] seed =
                        BridgeTestBytes.concat(
                                ikeKeys.initiatorNonce,
                                ikeKeys.responderNonce);
                byte[] first =
                        hmacSha512(
                                ikeKeys.skD,
                                BridgeTestBytes.concat(
                                        seed,
                                        new byte[]{1}));
                byte[] second =
                        hmacSha512(
                                ikeKeys.skD,
                                BridgeTestBytes.concat(
                                        first,
                                        seed,
                                        new byte[]{2}));
                byte[] expected =
                        Arrays.copyOf(
                                BridgeTestBytes.concat(
                                        first,
                                        second),
                                OrdinaryChildSaCrypto.KEYMAT_LENGTH);
                byte[] actual =
                        BridgeTestBytes.concat(
                                childKeys
                                        .initiatorToResponderKeyMaterial,
                                childKeys
                                        .responderToInitiatorKeyMaterial);
                assertArrayEquals(
                        expected,
                        actual);
                assertEquals(
                        OrdinaryChildSaCrypto
                                .DIRECTION_KEY_MATERIAL_LENGTH,
                        childKeys
                                .initiatorToResponderKeyMaterial
                                .length);
                assertEquals(
                        OrdinaryChildSaCrypto.KEYMAT_LENGTH,
                        actual.length);
                assertFalse(
                        Arrays.equals(
                                childKeys
                                        .initiatorToResponderKeyMaterial,
                                childKeys
                                        .responderToInitiatorKeyMaterial));
                BridgeTestBytes.wipe(seed);
                BridgeTestBytes.wipe(first);
                BridgeTestBytes.wipe(second);
                BridgeTestBytes.wipe(expected);
                BridgeTestBytes.wipe(actual);
            } finally {
                childKeys.destroy();
                ikeKeys.destroy();
                BridgeTestBytes.wipe(initiatorSpi);
                BridgeTestBytes.wipe(responderSpi);
            }
        }

    @Test
        public void exchangesIivEspInBothDirectionsAndRejectsReplay() {
            IkeV2SessionCrypto.IkeSaKeys ikeKeys =
                    deterministicIkeKeys();
            byte[] initiatorSpi =
                    BridgeTestBytes.hex("11223344");
            byte[] responderSpi =
                    BridgeTestBytes.hex("55667788");
            OrdinaryChildSaCrypto.ChildSaKeys initiatorKeys =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            initiatorSpi,
                            responderSpi);
            OrdinaryChildSaCrypto.ChildSaKeys responderKeys =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            initiatorSpi,
                            responderSpi);
            OrdinaryChildSaCrypto.EspSession initiator =
                    initiatorKeys.newSession(
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            OrdinaryChildSaCrypto.EspSession responder =
                    responderKeys.newSession(
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            byte[] payload =
                    BridgeTestBytes.hex("0102030405");
            try {
                long[] firstSequences = new long[]{
                        0x00000001L,
                        0x40000001L,
                        0x80000001L,
                        0xc0000001L
                };
                for (int trafficClass = 0;
                        trafficClass < 4;
                        trafficClass++) {
                    byte[] packet =
                            initiator.encrypt(
                                    payload,
                                    17,
                                    trafficClass);
                    assertArrayEquals(
                            responderSpi,
                            Arrays.copyOfRange(
                                    packet,
                                    0,
                                    4));
                    assertEquals(
                            firstSequences[trafficClass],
                            unsignedBe32(packet, 4));
                    assertEquals(
                            32,
                            packet.length);
                    OrdinaryChildSaCrypto.DecryptedEsp decrypted =
                            responder.decrypt(packet);
                    try {
                        assertArrayEquals(
                                payload,
                                decrypted.payload);
                        assertEquals(
                                17,
                                decrypted.nextHeader);
                        assertEquals(
                                trafficClass,
                                decrypted.trafficClassIndex);
                    } finally {
                        decrypted.destroy();
                    }
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> responder.decrypt(packet));
                    BridgeTestBytes.wipe(packet);
                }

                byte[] reversePacket =
                        responder.encrypt(
                                payload,
                                6,
                                0);
                assertArrayEquals(
                        initiatorSpi,
                        Arrays.copyOfRange(
                                reversePacket,
                                0,
                                4));
                OrdinaryChildSaCrypto.DecryptedEsp reverse =
                        initiator.decrypt(
                                reversePacket);
                try {
                    assertArrayEquals(
                            payload,
                            reverse.payload);
                    assertEquals(6, reverse.nextHeader);
                } finally {
                    reverse.destroy();
                }

                byte[] validAfterBadTag =
                        responder.encrypt(
                                payload,
                                6,
                                1);
                byte[] badTag =
                        validAfterBadTag.clone();
                badTag[badTag.length - 1] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> initiator.decrypt(badTag));
                OrdinaryChildSaCrypto.DecryptedEsp accepted =
                        initiator.decrypt(
                                validAfterBadTag);
                accepted.destroy();
                BridgeTestBytes.wipe(reversePacket);
                BridgeTestBytes.wipe(validAfterBadTag);
                BridgeTestBytes.wipe(badTag);
            } finally {
                BridgeTestBytes.wipe(payload);
                initiator.destroy();
                responder.destroy();
                initiatorKeys.destroy();
                responderKeys.destroy();
                ikeKeys.destroy();
                BridgeTestBytes.wipe(initiatorSpi);
                BridgeTestBytes.wipe(responderSpi);
            }
        }

    @Test
        public void acceptsAuthenticatedNonCanonicalEspPadding()
                throws Exception {
            IkeV2SessionCrypto.IkeSaKeys ikeKeys =
                    deterministicIkeKeys();
            byte[] initiatorSpi = BridgeTestBytes.hex("11223344");
            byte[] responderSpi = BridgeTestBytes.hex("55667788");
            OrdinaryChildSaCrypto.ChildSaKeys responderKeys =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            initiatorSpi,
                            responderSpi);
            OrdinaryChildSaCrypto.EspSession responder =
                    responderKeys.newSession(
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            byte[] payload = BridgeTestBytes.hex("0102030405");
            byte[] packet = null;
            byte[] tampered = null;
            try {
                packet = authenticatedEspPacket(
                        responderSpi,
                        responderKeys
                                .initiatorToResponderKeyMaterial,
                        1,
                        payload,
                        17,
                        new byte[]{0});
                OrdinaryChildSaCrypto.DecryptedEsp decrypted =
                        responder.decrypt(packet);
                try {
                    assertArrayEquals(payload, decrypted.payload);
                    assertEquals(17, decrypted.nextHeader);
                } finally {
                    decrypted.destroy();
                }

                OrdinaryChildSaCrypto.ChildSaKeys freshKeys =
                        OrdinaryChildSaCrypto.derive(
                                ikeKeys,
                                initiatorSpi,
                                responderSpi);
                OrdinaryChildSaCrypto.EspSession freshResponder =
                        freshKeys.newSession(
                                NrLinkBluetoothPrelude.LocalRole.RESPONDER);
                try {
                    tampered = packet.clone();
                    tampered[tampered.length - 1] ^= 1;
                    byte[] rejectedPacket = tampered;
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> freshResponder.decrypt(rejectedPacket));
                } finally {
                    freshResponder.destroy();
                    freshKeys.destroy();
                }
            } finally {
                BridgeTestBytes.wipe(payload);
                BridgeTestBytes.wipe(packet);
                BridgeTestBytes.wipe(tampered);
                responder.destroy();
                responderKeys.destroy();
                ikeKeys.destroy();
                BridgeTestBytes.wipe(initiatorSpi);
                BridgeTestBytes.wipe(responderSpi);
            }
        }

    @Test
        public void roundTripsBaselineIpv6TransportAndMapsDscp() {
            assertEquals(
                    0,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(0));
            assertEquals(
                    0,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(18));
            assertEquals(
                    1,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(8));
            assertEquals(
                    2,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(26));
            assertEquals(
                    2,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(40));
            assertEquals(
                    3,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(46));
            assertEquals(
                    3,
                    OrdinaryChildSaCrypto
                            .trafficClassIndexForDscp(48));

            IkeV2SessionCrypto.IkeSaKeys ikeKeys =
                    deterministicIkeKeys();
            OrdinaryChildSaCrypto.ChildSaKeys first =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            BridgeTestBytes.hex("01010101"),
                            BridgeTestBytes.hex("02020202"));
            OrdinaryChildSaCrypto.ChildSaKeys second =
                    OrdinaryChildSaCrypto.derive(
                            ikeKeys,
                            BridgeTestBytes.hex("01010101"),
                            BridgeTestBytes.hex("02020202"));
            OrdinaryChildSaCrypto.EspSession initiator =
                    first.newSession(
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            OrdinaryChildSaCrypto.EspSession responder =
                    second.newSession(
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            byte[] ipv6 =
                    baselineIpv6UdpPacket();
            try {
                assertEquals(
                        3,
                        OrdinaryChildSaCrypto
                                .trafficClassIndexForIpv6Packet(
                                        ipv6));
                byte[] protectedPacket =
                        initiator.encryptIpv6Transport(
                                ipv6);
                assertTrue(
                        responder.matchesInboundSpi(
                                protectedPacket,
                                40));
                assertFalse(
                        initiator.matchesInboundSpi(
                                protectedPacket,
                                40));
                assertFalse(
                        responder.matchesInboundSpi(
                                protectedPacket,
                                protectedPacket.length));
                assertEquals(
                        OrdinaryChildSaCrypto
                                .ESP_PROTOCOL_NUMBER,
                        protectedPacket[6] & 0xff);
                assertEquals(
                        0xc0000001L,
                        unsignedBe32(
                                protectedPacket,
                                44));
                byte[] recovered =
                        responder.decryptIpv6Transport(
                                protectedPacket);
                assertArrayEquals(
                        ipv6,
                        recovered);

                byte[] mutated =
                        protectedPacket.clone();
                mutated[mutated.length - 1] ^= 1;
                OrdinaryChildSaCrypto.ChildSaKeys third =
                        OrdinaryChildSaCrypto.derive(
                                ikeKeys,
                                BridgeTestBytes.hex("01010101"),
                                BridgeTestBytes.hex("02020202"));
                OrdinaryChildSaCrypto.EspSession freshResponder =
                        third.newSession(
                                NrLinkBluetoothPrelude.LocalRole.RESPONDER);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> freshResponder
                                    .decryptIpv6Transport(
                                            mutated));
                } finally {
                    freshResponder.destroy();
                    third.destroy();
                }
                BridgeTestBytes.wipe(protectedPacket);
                BridgeTestBytes.wipe(recovered);
                BridgeTestBytes.wipe(mutated);
            } finally {
                BridgeTestBytes.wipe(ipv6);
                initiator.destroy();
                responder.destroy();
                first.destroy();
                second.destroy();
                ikeKeys.destroy();
            }
        }

    private static IkeV2SessionCrypto.IkeSaKeys
                deterministicIkeKeys() {
            return new IkeV2SessionCrypto.IkeSaKeys(
                    range(0x00, 64),
                    range(0x40, 36),
                    range(0x64, 36),
                    range(0x88, 64),
                    range(0xc8, 64),
                    range(0x10, 8),
                    range(0x20, 8),
                    range(0x30, 32),
                    range(0x50, 32));
        }

    private static byte[] baselineIpv6UdpPacket() {
            byte[] udp =
                    BridgeTestBytes.hex("12345678000c0000deadbeef");
            byte[] packet =
                    new byte[40 + udp.length];
            int trafficClass = 46 << 2;
            packet[0] =
                    (byte) (0x60
                            | (trafficClass >>> 4));
            packet[1] =
                    (byte) (trafficClass << 4);
            packet[4] =
                    (byte) (udp.length >>> 8);
            packet[5] =
                    (byte) udp.length;
            packet[6] = 17;
            packet[7] = 64;
            packet[8] = (byte) 0xfd;
            packet[23] = 1;
            packet[24] = (byte) 0xfd;
            packet[39] = 2;
            System.arraycopy(
                    udp,
                    0,
                    packet,
                    40,
                    udp.length);
            BridgeTestBytes.wipe(udp);
            return packet;
        }

    private static byte[] hmacSha512(
                byte[] key,
                byte[] data)
                throws Exception {
            Mac mac =
                    Mac.getInstance(
                            "HmacSHA512");
            mac.init(
                    new SecretKeySpec(
                            key,
                            "HmacSHA512"));
            return mac.doFinal(data);
        }

    private static byte[] authenticatedEspPacket(
                byte[] spi,
                byte[] keyMaterial,
                long sequence,
                byte[] payload,
                int nextHeader,
                byte[] padding)
                throws Exception {
            byte[] aad = new byte[8];
            byte[] nonce = new byte[12];
            byte[] plaintext =
                    new byte[payload.length + padding.length + 2];
            byte[] key =
                    Arrays.copyOf(
                            keyMaterial,
                            OrdinaryChildSaCrypto.AES_KEY_LENGTH);
            byte[] ciphertext = null;
            try {
                System.arraycopy(spi, 0, aad, 0, spi.length);
                writeBe32(aad, 4, sequence);
                System.arraycopy(
                        keyMaterial,
                        OrdinaryChildSaCrypto.AES_KEY_LENGTH,
                        nonce,
                        0,
                        OrdinaryChildSaCrypto.SALT_LENGTH);
                writeBe32(nonce, 8, sequence);
                System.arraycopy(
                        payload,
                        0,
                        plaintext,
                        0,
                        payload.length);
                System.arraycopy(
                        padding,
                        0,
                        plaintext,
                        payload.length,
                        padding.length);
                plaintext[plaintext.length - 2] =
                        (byte) padding.length;
                plaintext[plaintext.length - 1] =
                        (byte) nextHeader;

                Cipher cipher =
                        Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(
                        Cipher.ENCRYPT_MODE,
                        new SecretKeySpec(key, "AES"),
                        new GCMParameterSpec(128, nonce));
                cipher.updateAAD(aad);
                ciphertext = cipher.doFinal(plaintext);
                return BridgeTestBytes.concat(aad, ciphertext);
            } finally {
                BridgeTestBytes.wipe(aad);
                BridgeTestBytes.wipe(nonce);
                BridgeTestBytes.wipe(plaintext);
                BridgeTestBytes.wipe(key);
                BridgeTestBytes.wipe(ciphertext);
            }
        }

    private static byte[] range(
                int first,
                int length) {
            byte[] output = new byte[length];
            for (int index = 0;
                    index < length;
                    index++) {
                output[index] =
                        (byte) (first + index);
            }
            return output;
        }

    private static long unsignedBe32(
                byte[] value,
                int offset) {
            return ((long) (value[offset] & 0xff) << 24)
                    | ((long) (value[offset + 1] & 0xff) << 16)
                    | ((long) (value[offset + 2] & 0xff) << 8)
                    | (long) (value[offset + 3] & 0xff);
        }

    private static void writeBe32(
                byte[] output,
                int offset,
                long value) {
            output[offset] = (byte) (value >>> 24);
            output[offset + 1] = (byte) (value >>> 16);
            output[offset + 2] = (byte) (value >>> 8);
            output[offset + 3] = (byte) value;
        }

    // --- OrdinaryClassDSessionTest ---

    @Test
        public void drivesBothElectedRolesThroughEspReady() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayPairingMaterial initiatorMaterial =
                    AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial responderMaterial =
                    AppleNetworkRelayPairingMaterial.generate(random);
            OrdinaryIkeAuth.PeerMaterial initiatorPeer =
                    peerFrom(responderMaterial);
            OrdinaryIkeAuth.PeerMaterial responderPeer =
                    peerFrom(initiatorMaterial);

            byte[] initiatorUuid = new byte[16];
            byte[] responderUuid = new byte[16];
            initiatorUuid[15] = 1;
            responderUuid[15] = 2;
            byte[] initiatorPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            initiatorUuid,
                            false,
                            false);
            byte[] responderPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            responderUuid,
                            false,
                            false);
            AppleNetworkRelayInnerAddresses responderAddresses =
                    AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile responderProfile =
                    new OrdinaryIkeAuth.ResponderProfile(
                            responderAddresses,
                            responderPrelude,
                            "Apple Watch",
                            "23U67x",
                            "12345678-1234-1234-1234-123456789012",
                            2,
                            true,
                            true);
            OrdinaryIkeAuth.ResponderProfile initiatorProfile =
                    new OrdinaryIkeAuth.ResponderProfile(
                            responderAddresses,
                            initiatorPrelude,
                            "OnePlus 13",
                            "CPH2655",
                            null,
                            1,
                            true,
                            true);

            OrdinaryClassDSession initiator =
                    OrdinaryClassDSession.create(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            initiatorMaterial,
                            initiatorPeer,
                            initiatorPrelude,
                            responderPrelude,
                            initiatorProfile);
            OrdinaryClassDSession responder =
                    OrdinaryClassDSession.create(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            responderMaterial,
                            responderPeer,
                            responderPrelude,
                            initiatorPrelude,
                            responderProfile);
            OrdinaryClassDSession.Outbound outbound = null;
            try {
                assertEquals(
                        OrdinaryClassDSession.Phase.INITIATOR_READY,
                        initiator.phase());
                assertEquals(
                        OrdinaryClassDSession.Phase
                                .WAITING_FOR_SA_INIT_REQUEST,
                        responder.phase());

                outbound = initiator.start();
                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_SA_INIT,
                        OrdinaryIkeSaInit.REQUEST_LENGTH);
                byte[] saInitRequest =
                        outbound.ikePacket.clone();
                OrdinaryClassDSession.Outbound next =
                        responder.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_SA_INIT,
                        OrdinaryIkeSaInit.RESPONSE_LENGTH);
                byte[] saInitResponse =
                        outbound.ikePacket.clone();
                OrdinaryClassDSession.Outbound saInitReplay =
                        responder.acceptInboundIke(
                                saInitRequest);
                try {
                    assertTrue(
                            responder.lastInboundWasRetransmission());
                    assertEquals(
                            OrdinaryClassDSession.Phase
                                    .WAITING_FOR_INTERMEDIATE_REQUEST,
                            responder.phase());
                    assertArrayEquals(
                            saInitResponse,
                            saInitReplay.ikePacket);
                } finally {
                    saInitReplay.destroy();
                    BridgeTestBytes.wipe(saInitRequest);
                }
                next =
                        initiator.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertEquals(
                        OrdinaryIkeSaInit.CAPABILITY_CHILDLESS,
                        initiator.consumeSaInitCapabilityFlags());
                assertEquals(
                        0,
                        initiator.consumeSaInitCapabilityFlags());

                assertNull(
                        initiator.acceptInboundIke(
                                saInitResponse));
                assertTrue(
                        initiator.lastInboundWasRetransmission());
                assertEquals(
                        OrdinaryClassDSession.Phase
                                .WAITING_FOR_INTERMEDIATE_RESPONSE,
                        initiator.phase());
                byte[] changedSaInitResponse =
                        saInitResponse.clone();
                changedSaInitResponse[
                        changedSaInitResponse.length - 1] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> initiator.acceptInboundIke(
                                changedSaInitResponse));
                BridgeTestBytes.wipe(changedSaInitResponse);
                BridgeTestBytes.wipe(saInitResponse);

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_INTERMEDIATE,
                        OrdinaryIkeIntermediate.REQUEST_PACKET_LENGTH);
                next =
                        responder.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_INTERMEDIATE,
                        OrdinaryIkeIntermediate.RESPONSE_PACKET_LENGTH);
                next =
                        initiator.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_AUTH,
                        OrdinaryIkeAuth.REQUEST_PACKET_LENGTH);
                next =
                        responder.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertTrue(responder.childSaEstablished());
                assertFalse(responder.established());
                assertFalse(initiator.established());

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_AUTH,
                        712);
                next =
                        initiator.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertTrue(initiator.childSaEstablished());
                assertFalse(initiator.established());

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.INFORMATIONAL,
                        189);
                next =
                        responder.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertTrue(responder.established());

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.INFORMATIONAL,
                        OrdinaryIkeInformational
                                .EMPTY_RESPONSE_PACKET_LENGTH);
                assertNull(
                        initiator.acceptInboundIke(
                                outbound.ikePacket));
                outbound.destroy();
                outbound = null;
                assertTrue(initiator.established());
                assertTrue(initiator.remoteClassCUnlocked());
                assertTrue(responder.remoteClassCUnlocked());

                outbound =
                        responder.announceLocalClassCUnlocked();
                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.INFORMATIONAL,
                        66);
                assertEquals(
                        0,
                        be32(outbound.ikePacket, 20));
                assertEquals(
                        0,
                        outbound.ikePacket[19] & 0x28);
                next = initiator.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertEquals(
                        0x28,
                        outbound.ikePacket[19] & 0x28);
                assertNull(
                        responder.acceptInboundIke(
                                outbound.ikePacket));
                outbound.destroy();
                outbound = null;

                outbound =
                        initiator.announceLocalClassCUnlocked();
                assertEquals(
                        4,
                        be32(outbound.ikePacket, 20));
                assertEquals(
                        0x08,
                        outbound.ikePacket[19] & 0x28);
                byte[] unlockRequest =
                        outbound.ikePacket.clone();
                next = responder.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                byte[] unlockResponse =
                        outbound.ikePacket.clone();
                assertEquals(
                        0x20,
                        outbound.ikePacket[19] & 0x28);
                assertNull(
                        initiator.acceptInboundIke(
                                outbound.ikePacket));
                outbound.destroy();
                outbound = null;

                OrdinaryClassDSession.Outbound replay =
                        responder.acceptInboundIke(
                                unlockRequest);
                try {
                    assertArrayEquals(
                            unlockResponse,
                            replay.ikePacket);
                } finally {
                    replay.destroy();
                    BridgeTestBytes.wipe(unlockRequest);
                    BridgeTestBytes.wipe(unlockResponse);
                }

                // Real protected IKE exchange: discovery waits for both ordinary
                // announcements, retains one message ID through retransmission,
                // and its receipt cannot imply any endpoint or setup completion.
                initiator.enableLinkDirectorAnnouncements(100, ignored -> {});
                byte[] applicationRequest = NativeApplicationServiceDiscovery.request(
                        "test", java.util.UUID.randomUUID(), new byte[]{1,2,3});
                initiator.requestApplicationService(applicationRequest, ignored -> {});
                for (int announcement = 0; announcement < 3; announcement++) {
                    outbound = initiator.pollLinkDirectorAnnouncement(1000 + announcement);
                    assertTrue(outbound != null);
                    byte[] firstSend = outbound.ikePacket.clone();
                    assertNull(initiator.pollLinkDirectorAnnouncement(1001 + announcement));
                    assertThrows(IllegalStateException.class, initiator::announceLocalClassCUnlocked);
                    assertThrows(IllegalStateException.class, initiator::requestIkeDelete);
                    if (announcement == 2) {
                        OrdinaryClassDSession.Outbound retry = initiator.pollLinkDirectorAnnouncement(11_002);
                        assertArrayEquals(firstSend, retry.ikePacket);
                        retry.destroy();
                    }
                    next = responder.acceptInboundIke(outbound.ikePacket);
                    assertNull(initiator.acceptInboundIke(next.ikePacket));
                    assertNull(initiator.acceptInboundIke(next.ikePacket));
                    assertArrayEquals(firstSend, outbound.ikePacket);
                    next.destroy(); outbound.destroy(); outbound = null;
                }
                assertTrue(initiator.linkDirectorStateAcknowledged());
                assertTrue(responder.consumeLinkDirectorObservation().contains("type=20"));
                assertNull(initiator.pollLinkDirectorAnnouncement(50_000));
                assertThrows(IllegalStateException.class,
                        () -> initiator.requestApplicationService(applicationRequest, ignored -> {}));

                AppleNetworkRelayInnerAddresses initiatorView =
                        initiator.copyAuthoritativeAddresses();
                AppleNetworkRelayInnerAddresses responderView =
                        responder.copyAuthoritativeAddresses();
                try {
                    assertAddressesEqual(
                            responderAddresses,
                            initiatorView);
                    assertAddressesEqual(
                            responderAddresses,
                            responderView);
                } finally {
                    initiatorView.destroy();
                    responderView.destroy();
                }

                byte[] requestPayload =
                        new byte[]{1, 2, 3, 4, 5, 6};
                byte[] esp =
                        initiator.encryptEsp(
                                requestPayload,
                                17,
                                0);
                OrdinaryChildSaCrypto.DecryptedEsp decrypted =
                        responder.decryptEsp(esp);
                try {
                    assertArrayEquals(
                            requestPayload,
                            decrypted.payload);
                    assertEquals(
                            17,
                            decrypted.nextHeader);
                    assertEquals(
                            1L,
                            decrypted.sequence);
                } finally {
                    decrypted.destroy();
                }

                byte[] replyPayload =
                        new byte[]{9, 8, 7};
                byte[] replyEsp =
                        responder.encryptEsp(
                                replyPayload,
                                6,
                                3);
                OrdinaryChildSaCrypto.DecryptedEsp reply =
                        initiator.decryptEsp(
                                replyEsp);
                try {
                    assertArrayEquals(
                            replyPayload,
                            reply.payload);
                    assertEquals(
                            0xc0000001L,
                            reply.sequence);
                } finally {
                    reply.destroy();
                }
                BridgeTestBytes.wipe(requestPayload);
                BridgeTestBytes.wipe(replyPayload);
                BridgeTestBytes.wipe(esp);
                BridgeTestBytes.wipe(replyEsp);

                assertThrows(
                        IllegalArgumentException.class,
                        () -> initiator.acceptInboundIke(
                                new byte[0]));
            } finally {
                if (outbound != null) {
                    outbound.destroy();
                }
                initiator.close();
                responder.close();
                responderAddresses.destroy();
                BridgeTestBytes.wipe(initiatorUuid);
                BridgeTestBytes.wipe(responderUuid);
                BridgeTestBytes.wipe(initiatorPrelude);
                BridgeTestBytes.wipe(responderPrelude);
            }
            assertEquals(
                    OrdinaryClassDSession.Phase.DESTROYED,
                    initiator.phase());
            assertEquals(
                    OrdinaryClassDSession.Phase.DESTROYED,
                    responder.phase());
        }

    @Test
        public void drivesIndependentClassCWithoutSecondInformational() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayPairingMaterial initiatorMaterial =
                    AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial responderMaterial =
                    AppleNetworkRelayPairingMaterial.generate(random);
            OrdinaryIkeAuth.PeerMaterial initiatorPeer =
                    peerFrom(responderMaterial);
            OrdinaryIkeAuth.PeerMaterial responderPeer =
                    peerFrom(initiatorMaterial);

            byte[] initiatorUuid = new byte[16];
            byte[] responderUuid = new byte[16];
            initiatorUuid[15] = 1;
            responderUuid[15] = 2;
            byte[] initiatorPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            initiatorUuid,
                            false,
                            false);
            byte[] responderPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            responderUuid,
                            false,
                            false);
            AppleNetworkRelayInnerAddresses addresses =
                    AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile initiatorProfile =
                    new OrdinaryIkeAuth.ResponderProfile(
                            addresses,
                            initiatorPrelude,
                            "OnePlus 13",
                            "CPH2655",
                            null,
                            1,
                            true,
                            true);
            OrdinaryIkeAuth.ResponderProfile responderProfile =
                    new OrdinaryIkeAuth.ResponderProfile(
                            addresses,
                            responderPrelude,
                            "Apple Watch",
                            "23U67x",
                            "12345678-1234-1234-1234-123456789012",
                            2,
                            true,
                            true);
            OrdinaryClassDSession initiator =
                    OrdinaryClassDSession.createClassC(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            initiatorMaterial,
                            initiatorPeer,
                            initiatorPrelude,
                            responderPrelude,
                            initiatorProfile);
            OrdinaryClassDSession responder =
                    OrdinaryClassDSession.createClassC(
                            random,
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            responderMaterial,
                            responderPeer,
                            responderPrelude,
                            initiatorPrelude,
                            responderProfile);
            OrdinaryClassDSession.Outbound outbound = null;
            try {
                assertEquals(
                        OrdinaryIkeAuth.DataClass.CLASS_C,
                        initiator.dataClass());
                assertEquals(
                        OrdinaryIkeAuth.DataClass.CLASS_C,
                        responder.dataClass());

                outbound = initiator.start();
                OrdinaryClassDSession.Outbound next =
                        responder.acceptInboundIke(
                                outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                next = initiator.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                next = responder.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                next = initiator.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_AUTH,
                        OrdinaryIkeAuth.REQUEST_PACKET_LENGTH);
                next = responder.acceptInboundIke(
                        outbound.ikePacket);
                outbound.destroy();
                outbound = next;
                assertTrue(responder.established());

                assertOutbound(
                        outbound,
                        OrdinaryClassDSession.Exchange.IKE_AUTH,
                        712);
                assertNull(
                        initiator.acceptInboundIke(
                                outbound.ikePacket));
                outbound.destroy();
                outbound = null;
                assertTrue(initiator.established());

                AppleNetworkRelayInnerAddresses initiatorView =
                        initiator.copyAuthoritativeAddresses();
                byte[] expectedInitiatorC =
                        addresses.initiatorClassC();
                byte[] expectedResponderC =
                        addresses.responderClassC();
                byte[] actualInitiatorC =
                        initiatorView.initiatorClassC();
                byte[] actualResponderC =
                        initiatorView.responderClassC();
                try {
                    assertArrayEquals(
                            expectedInitiatorC,
                            actualInitiatorC);
                    assertArrayEquals(
                            expectedResponderC,
                            actualResponderC);
                } finally {
                    initiatorView.destroy();
                    BridgeTestBytes.wipe(expectedInitiatorC);
                    BridgeTestBytes.wipe(expectedResponderC);
                    BridgeTestBytes.wipe(actualInitiatorC);
                    BridgeTestBytes.wipe(actualResponderC);
                }

                byte[] payload = new byte[]{7, 6, 5, 4};
                byte[] esp =
                        initiator.encryptEsp(
                                payload,
                                17,
                                2);
                OrdinaryChildSaCrypto.DecryptedEsp decrypted =
                        responder.decryptEsp(esp);
                try {
                    assertArrayEquals(
                            payload,
                            decrypted.payload);
                    assertEquals(
                            0x80000001L,
                            decrypted.sequence);
                } finally {
                    decrypted.destroy();
                    BridgeTestBytes.wipe(payload);
                    BridgeTestBytes.wipe(esp);
                }
            } finally {
                if (outbound != null) {
                    outbound.destroy();
                }
                initiator.close();
                responder.close();
                addresses.destroy();
                BridgeTestBytes.wipe(initiatorUuid);
                BridgeTestBytes.wipe(responderUuid);
                BridgeTestBytes.wipe(initiatorPrelude);
                BridgeTestBytes.wipe(responderPrelude);
            }
        }

    @Test
        public void refusesCallerSuppliedRoleThatContradictsPrelude() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayPairingMaterial local =
                    AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial remote =
                    AppleNetworkRelayPairingMaterial.generate(random);
            OrdinaryIkeAuth.PeerMaterial peer =
                    peerFrom(remote);
            byte[] lowerUuid = new byte[16];
            byte[] higherUuid = new byte[16];
            lowerUuid[15] = 1;
            higherUuid[15] = 2;
            byte[] lowerPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            lowerUuid,
                            false,
                            false);
            byte[] higherPrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            higherUuid,
                            false,
                            false);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryClassDSession.create(
                                random,
                                NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                                local,
                                peer,
                                lowerPrelude,
                                higherPrelude,
                                null));
            } finally {
                local.destroy();
                remote.destroy();
                peer.destroy();
                BridgeTestBytes.wipe(lowerUuid);
                BridgeTestBytes.wipe(higherUuid);
                BridgeTestBytes.wipe(lowerPrelude);
                BridgeTestBytes.wipe(higherPrelude);
            }
        }

    @Test
        public void chacha20Poly1305IivRoundTripsDiffersFromAesAndRejectsTamperReplayAndUnsupported() {
            IkeV2SessionCrypto.IkeSaKeys ikeKeys = deterministicIkeKeys();
            byte[] initiatorSpi = BridgeTestBytes.hex("11223344");
            byte[] responderSpi = BridgeTestBytes.hex("55667788");
            byte[] payload = BridgeTestBytes.hex("0102030405060708090a");
            for (int unsupported : new int[]{0, 20, 28, 32}) {
                assertThrows(
                        "Should reject unsupported encryptionId " + unsupported,
                        IllegalArgumentException.class,
                        () -> OrdinaryChildSaCrypto.derive(ikeKeys, initiatorSpi, responderSpi, unsupported));
            }
            OrdinaryChildSaCrypto.ChildSaKeys chachaInitKeys = OrdinaryChildSaCrypto.derive(
                    ikeKeys, initiatorSpi, responderSpi, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
            OrdinaryChildSaCrypto.ChildSaKeys chachaRespKeys = OrdinaryChildSaCrypto.derive(
                    ikeKeys, initiatorSpi, responderSpi, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
            OrdinaryChildSaCrypto.ChildSaKeys aesInitKeys = OrdinaryChildSaCrypto.derive(
                    ikeKeys, initiatorSpi, responderSpi, OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV);
            OrdinaryChildSaCrypto.ChildSaKeys aesRespKeys = OrdinaryChildSaCrypto.derive(
                    ikeKeys, initiatorSpi, responderSpi, OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV);
            OrdinaryChildSaCrypto.EspSession chachaInit =
                    chachaInitKeys.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            OrdinaryChildSaCrypto.EspSession chachaResp =
                    chachaRespKeys.newSession(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            OrdinaryChildSaCrypto.EspSession aesInit =
                    aesInitKeys.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            OrdinaryChildSaCrypto.EspSession aesResp =
                    aesRespKeys.newSession(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            try {
                assertEquals(31, chachaInitKeys.encryptionId);
                assertEquals(31, chachaInit.encryptionId);
                assertArrayEquals(
                        aesInitKeys.initiatorToResponderKeyMaterial,
                        chachaInitKeys.initiatorToResponderKeyMaterial);
                assertArrayEquals(
                        aesInitKeys.responderToInitiatorKeyMaterial,
                        chachaInitKeys.responderToInitiatorKeyMaterial);

                // Initiator -> Responder round-trip and distinct ciphertext from AES-GCM-16-IIV
                byte[] fwdChaCha = chachaInit.encrypt(payload, 17, 0);
                byte[] fwdAes = aesInit.encrypt(payload, 17, 0);
                assertArrayEquals(Arrays.copyOfRange(fwdAes, 0, 8), Arrays.copyOfRange(fwdChaCha, 0, 8));
                assertFalse("ChaCha20-Poly1305-IIV output must differ from AES-GCM-16-IIV",
                        Arrays.equals(fwdChaCha, fwdAes));
                assertThrows(IllegalArgumentException.class, () -> aesResp.decrypt(fwdChaCha));

                // Tamper rejection: ciphertext flip, tag flip, wrong seq, wrong SPI (without consuming seq)
                byte[] badCipher = fwdChaCha.clone();
                badCipher[8] ^= 0x01;
                assertThrows(IllegalArgumentException.class, () -> chachaResp.decrypt(badCipher));

                byte[] badTag = fwdChaCha.clone();
                badTag[badTag.length - 1] ^= 0x80;
                assertThrows(IllegalArgumentException.class, () -> chachaResp.decrypt(badTag));

                byte[] badSeq = fwdChaCha.clone();
                badSeq[7] ^= 0x02;
                assertThrows(IllegalArgumentException.class, () -> chachaResp.decrypt(badSeq));

                byte[] badSpi = fwdChaCha.clone();
                badSpi[0] ^= 0x01;
                assertThrows(IllegalArgumentException.class, () -> chachaResp.decrypt(badSpi));

                // Valid packet still decrypts after failed tamper checks; replay is then rejected
                OrdinaryChildSaCrypto.DecryptedEsp fwdDec = chachaResp.decrypt(fwdChaCha);
                try {
                    assertArrayEquals(payload, fwdDec.payload);
                    assertEquals(17, fwdDec.nextHeader);
                    assertEquals(0, fwdDec.trafficClassIndex);
                } finally {
                    fwdDec.destroy();
                }
                assertThrows(IllegalArgumentException.class, () -> chachaResp.decrypt(fwdChaCha));

                // Responder -> Initiator round-trip
                byte[] revChaCha = chachaResp.encrypt(payload, 6, 2);
                OrdinaryChildSaCrypto.DecryptedEsp revDec = chachaInit.decrypt(revChaCha);
                try {
                    assertArrayEquals(payload, revDec.payload);
                    assertEquals(6, revDec.nextHeader);
                    assertEquals(2, revDec.trafficClassIndex);
                } finally {
                    revDec.destroy();
                }

                // IPv6 transport round-trip with ChaCha20-Poly1305-IIV
                byte[] ipv6 = baselineIpv6UdpPacket();
                byte[] encIpv6 = chachaInit.encryptIpv6Transport(ipv6);
                byte[] decIpv6 = chachaResp.decryptIpv6Transport(encIpv6);
                assertArrayEquals(ipv6, decIpv6);
                BridgeTestBytes.wipe(ipv6);
                BridgeTestBytes.wipe(encIpv6);
                BridgeTestBytes.wipe(decIpv6);
                BridgeTestBytes.wipe(fwdChaCha);
                BridgeTestBytes.wipe(fwdAes);
                BridgeTestBytes.wipe(badCipher);
                BridgeTestBytes.wipe(badTag);
                BridgeTestBytes.wipe(badSeq);
                BridgeTestBytes.wipe(badSpi);
                BridgeTestBytes.wipe(revChaCha);
            } finally {
                BridgeTestBytes.wipe(payload);
                chachaInit.destroy();
                chachaResp.destroy();
                aesInit.destroy();
                aesResp.destroy();
                chachaInitKeys.destroy();
                chachaRespKeys.destroy();
                aesInitKeys.destroy();
                aesRespKeys.destroy();
                ikeKeys.destroy();
                BridgeTestBytes.wipe(initiatorSpi);
                BridgeTestBytes.wipe(responderSpi);
            }
        }

    @Test
        public void preEstablishedLegacyS3AndReplaceSaSupportChaCha20AndPreserveActiveOnInvalidId() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayPairingMaterial initMat = AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial respMat = AppleNetworkRelayPairingMaterial.generate(random);
            OrdinaryIkeAuth.PeerMaterial initPeer = peerFrom(respMat);
            OrdinaryIkeAuth.PeerMaterial respPeer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    null, initMat.classDPublicKeysLegacyPayload(), initMat.classCPublicKeysLegacyPayload());
            byte[] initUuid = new byte[16];
            byte[] respUuid = new byte[16];
            initUuid[15] = 1;
            respUuid[15] = 2;
            byte[] initPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS, initUuid, 0);
            byte[] respPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS, respUuid, 0);
            AppleNetworkRelayInnerAddresses initAddrs = AppleNetworkRelayInnerAddresses.generate(random);
            AppleNetworkRelayInnerAddresses respAddrs = AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile initProfile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    AppleNetworkRelayInnerAddresses.generate(random), initPrelude, "Watch", "18U80", null, 13, false, false);
            OrdinaryIkeAuth.ResponderProfile respProfile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    AppleNetworkRelayInnerAddresses.generate(random), respPrelude, "iPhone", "23G71", null, 13, false, false);
            byte[] spi1i = BridgeTestBytes.hex("10111213");
            byte[] spi1r = BridgeTestBytes.hex("20212223");
            byte[] spi2i = BridgeTestBytes.hex("30313233");
            byte[] spi2r = BridgeTestBytes.hex("40414243");
            byte[] spi3i = BridgeTestBytes.hex("50515253");
            byte[] spi3r = BridgeTestBytes.hex("60616263");
            OrdinaryClassDSession initiator = OrdinaryClassDSession.createPreEstablishedLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_D, random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    initMat, initPeer, initPrelude, respPrelude, initProfile,
                    deterministicIkeKeys(), spi1i, spi1r, initAddrs, 2,
                    OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
            OrdinaryClassDSession responder = OrdinaryClassDSession.createPreEstablishedLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_D, random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    respMat, respPeer, respPrelude, initPrelude, respProfile,
                    deterministicIkeKeys(), spi1i, spi1r, respAddrs, 2,
                    OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
            IkeV2SessionCrypto.IkeSaKeys badKeys = null;
            try {
                byte[] msg1 = new byte[]{1, 2, 3, 4, 5};
                byte[] esp1 = initiator.encryptEsp(msg1, 17, 0);
                OrdinaryChildSaCrypto.DecryptedEsp dec1 = responder.decryptEsp(esp1);
                try {
                    assertArrayEquals(msg1, dec1.payload);
                } finally {
                    dec1.destroy();
                    BridgeTestBytes.wipe(esp1);
                }
                byte[] rev1 = responder.encryptEsp(msg1, 6, 1);
                OrdinaryChildSaCrypto.DecryptedEsp revDec1 = initiator.decryptEsp(rev1);
                try {
                    assertArrayEquals(msg1, revDec1.payload);
                } finally {
                    revDec1.destroy();
                    BridgeTestBytes.wipe(rev1);
                }

                // Replace SA with fresh keys and SPIs using ChaCha20-Poly1305-IIV (31)
                IkeV2SessionCrypto.IkeSaKeys newInitKeys = new IkeV2SessionCrypto.IkeSaKeys(
                        range(0x11, 64), range(0x51, 36), range(0x75, 36), range(0x99, 64),
                        range(0x09, 64), range(0x21, 8), range(0x31, 8), range(0x41, 32), range(0x61, 32));
                IkeV2SessionCrypto.IkeSaKeys newRespKeys = new IkeV2SessionCrypto.IkeSaKeys(
                        range(0x11, 64), range(0x51, 36), range(0x75, 36), range(0x99, 64),
                        range(0x09, 64), range(0x21, 8), range(0x31, 8), range(0x41, 32), range(0x61, 32));
                initiator.replaceLegacyS3Sa(newInitKeys, spi2i, spi2r, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
                responder.replaceLegacyS3Sa(newRespKeys, spi2i, spi2r, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);

                // Calling replaceLegacyS3Sa with unsupported encryptionId throws without breaking active SA
                badKeys = deterministicIkeKeys();
                IkeV2SessionCrypto.IkeSaKeys rejectedKeys = badKeys;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> responder.replaceLegacyS3Sa(rejectedKeys, spi3i, spi3r, 28));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> responder.replaceLegacyS3Sa(rejectedKeys, spi3i, spi3r, 32));

                byte[] msg2 = new byte[]{9, 8, 7, 6};
                byte[] esp2 = initiator.encryptEsp(msg2, 17, 0);
                OrdinaryChildSaCrypto.DecryptedEsp dec2 = responder.decryptEsp(esp2);
                try {
                    assertArrayEquals(msg2, dec2.payload);
                } finally {
                    dec2.destroy();
                    BridgeTestBytes.wipe(esp2);
                }
                byte[] rev2 = responder.encryptEsp(msg2, 6, 0);
                OrdinaryChildSaCrypto.DecryptedEsp revDec2 = initiator.decryptEsp(rev2);
                try {
                    assertArrayEquals(msg2, revDec2.payload);
                } finally {
                    revDec2.destroy();
                    BridgeTestBytes.wipe(rev2);
                }
            } finally {
                if (badKeys != null) {
                    badKeys.destroy();
                }
                initiator.close();
                responder.close();
                BridgeTestBytes.wipe(initUuid);
                BridgeTestBytes.wipe(respUuid);
                BridgeTestBytes.wipe(initPrelude);
                BridgeTestBytes.wipe(respPrelude);
            }
        }

    private static void assertOutbound(
                OrdinaryClassDSession.Outbound outbound,
                OrdinaryClassDSession.Exchange expectedExchange,
                int expectedIkeLength) {
            assertEquals(
                    expectedExchange,
                    outbound.exchange);
            assertEquals(
                    expectedIkeLength,
                    outbound.ikePacket.length);
            assertEquals(
                    expectedIkeLength + 5,
                    outbound.uikeFrame.length);
            IkeV2Codec.UikeStreamDecoder decoder =
                    new IkeV2Codec.UikeStreamDecoder();
            int split =
                    outbound.uikeFrame.length / 2;
            List<byte[]> first =
                    decoder.push(
                            Arrays.copyOfRange(
                                    outbound.uikeFrame,
                                    0,
                                    split));
            assertTrue(first.isEmpty());
            List<byte[]> second =
                    decoder.push(
                            Arrays.copyOfRange(
                                    outbound.uikeFrame,
                                    split,
                                    outbound.uikeFrame.length));
            assertEquals(1, second.size());
            assertArrayEquals(
                    outbound.ikePacket,
                    second.get(0));
            assertEquals(
                    0,
                    decoder.bufferedLength());
        }

    private static OrdinaryIkeAuth.PeerMaterial peerFrom(
                AppleNetworkRelayPairingMaterial material) {
            byte[] identity =
                    material.identityPayload();
            byte[] classD =
                    material.classDPublicKeysPayload();
            byte[] classC =
                    material.classCPublicKeysPayload();
            try {
                return OrdinaryIkeAuth.PeerMaterial
                        .fromPairingPayloads(
                                identity,
                                classD,
                                classC);
            } finally {
                BridgeTestBytes.wipe(identity);
                BridgeTestBytes.wipe(classD);
                BridgeTestBytes.wipe(classC);
            }
        }

    private static void assertAddressesEqual(
                AppleNetworkRelayInnerAddresses expected,
                AppleNetworkRelayInnerAddresses actual) {
            byte[] expectedInitiator =
                    expected.initiatorClassD();
            byte[] expectedResponder =
                    expected.responderClassD();
            byte[] actualInitiator =
                    actual.initiatorClassD();
            byte[] actualResponder =
                    actual.responderClassD();
            try {
                assertArrayEquals(
                        expectedInitiator,
                        actualInitiator);
                assertArrayEquals(
                        expectedResponder,
                        actualResponder);
            } finally {
                BridgeTestBytes.wipe(expectedInitiator);
                BridgeTestBytes.wipe(expectedResponder);
                BridgeTestBytes.wipe(actualInitiator);
                BridgeTestBytes.wipe(actualResponder);
            }
        }

    private static int be32(
                byte[] value,
                int offset) {
            return ((value[offset] & 0xff) << 24)
                    | ((value[offset + 1] & 0xff) << 16)
                    | ((value[offset + 2] & 0xff) << 8)
                    | (value[offset + 3] & 0xff);
        }
}
