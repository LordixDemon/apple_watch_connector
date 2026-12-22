package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public final class Ipv6PacketCodecsTest {

    // --- Ipv6IcmpHandlerTest ---

    @Test
        public void ignoresNonIpv6OrShortPackets() {
            assertNull(Ipv6IcmpHandler.handle(null));
            assertNull(Ipv6IcmpHandler.handle(new byte[10]));
            byte[] nonIpv6 = new byte[64];
            nonIpv6[0] = 0x40; // IPv4
            assertNull(Ipv6IcmpHandler.handle(nonIpv6));
        }

    @Test
        public void respondsToNeighborSolicitation() {
            byte[] srcIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
            };
            byte[] dstIp = new byte[]{
                    (byte) 0xff, 0x02, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0x01, (byte) 0xff, 0x06, 0x07, 0x09
            };
            byte[] targetIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x09
            };

            byte[] nsPacket = new byte[64];
            nsPacket[0] = 0x60; // IPv6
            nsPacket[4] = 0; // Payload len MSB
            nsPacket[5] = 24; // Payload len LSB (24 bytes)
            nsPacket[6] = 58; // Next Header ICMPv6
            nsPacket[7] = (byte) 255; // Hop limit
            System.arraycopy(srcIp, 0, nsPacket, 8, 16);
            System.arraycopy(dstIp, 0, nsPacket, 24, 16);

            nsPacket[40] = (byte) 135; // Type Neighbor Solicitation
            nsPacket[41] = 0; // Code 0
            System.arraycopy(targetIp, 0, nsPacket, 48, 16);

            byte[] reply = Ipv6IcmpHandler.handle(nsPacket);
            assertNotNull(reply);
            assertEquals(64, reply.length);
            assertEquals(0x60, reply[0] & 0xf0);
            assertEquals(58, reply[6] & 0xff); // Next Header ICMPv6
            assertEquals((byte) 136, reply[40]); // Type Neighbor Advertisement
            assertEquals(0, reply[41]); // Code 0
            assertEquals(0x60, reply[44] & 0xff); // Flags: Solicited=1, Override=1
        }

    @Test
        public void respondsToEchoRequest() {
            byte[] srcIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
            };
            byte[] dstIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x09
            };

            byte[] ping = new byte[48];
            ping[0] = 0x60;
            ping[5] = 8; // 8 bytes payload
            ping[6] = 58;
            ping[7] = 64;
            System.arraycopy(srcIp, 0, ping, 8, 16);
            System.arraycopy(dstIp, 0, ping, 24, 16);
            ping[40] = (byte) 128; // Echo Request
            ping[41] = 0;

            byte[] reply = Ipv6IcmpHandler.handle(ping);
            assertNotNull(reply);
            assertEquals(48, reply.length);
            assertEquals((byte) 129, reply[40]); // Echo Reply
        }

    @Test
        public void probeBuildersProduceValidEchoAndNeighborSolicitation() {
            byte[] src = new byte[]{
                    (byte) 0xfd, 0x74, 0x65, 0x72, 0x6d, 0x6e, 0x75, 0x73,
                    0, 0x0c, 0x10, 0x11, 0x12, 0x13, 0x14, 0x15
            };
            byte[] dst = new byte[]{
                    (byte) 0xfd, 0x74, 0x65, 0x72, 0x6d, 0x6e, 0x75, 0x73,
                    0, 0x0c, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25
            };
            byte[] echo = Ipv6IcmpHandler.echoRequest(
                    src, dst, 0x4157, 1, new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
            assertEquals(58, echo[6] & 0xff);
            assertEquals((byte) 128, echo[40]);
            byte[] echoReply = Ipv6IcmpHandler.handle(echo);
            assertNotNull(echoReply);
            assertEquals((byte) 129, echoReply[40]);

            byte[] ns = Ipv6IcmpHandler.neighborSolicitation(src, dst);
            assertEquals(255, ns[7] & 0xff);
            assertEquals((byte) 135, ns[40]);
            assertEquals(24, ns[5] & 0xff);
            byte[] na = Ipv6IcmpHandler.handle(ns);
            assertNotNull(na);
            assertEquals((byte) 136, na[40]);
        }

    @Test
    public void respondsToNeighborSolicitationBehindHopByHopExtensionHeader() {
        byte[] srcIp = new byte[]{
                (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
        };
        byte[] dstIp = new byte[]{
                (byte) 0xff, (byte) 0x02, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0x01, (byte) 0xff, 0x06, 0x07, 0x09
        };
        byte[] targetIp = new byte[]{
                (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x09
        };
        byte[] packet = new byte[40 + 8 + 24];
        packet[0] = 0x60;
        packet[5] = (byte) (8 + 24);
        packet[6] = 0; // Hop-by-Hop Options
        packet[7] = (byte) 255;
        System.arraycopy(srcIp, 0, packet, 8, 16);
        System.arraycopy(dstIp, 0, packet, 24, 16);
        packet[40] = 58; // next header: ICMPv6
        packet[41] = 0; // 8-byte Hop-by-Hop header
        packet[48] = (byte) 135; // Neighbor Solicitation
        System.arraycopy(targetIp, 0, packet, 56, 16);

        byte[] reply = Ipv6IcmpHandler.handle(packet);
        assertNotNull(reply);
        assertEquals(64, reply.length);
        assertEquals(58, reply[6] & 0xff);
        assertEquals((byte) 136, reply[40]);
        assertEquals(0, reply[41]);
    }

    @Test
    public void summarizesMldv2ReportBehindHopByHopExtensionHeader() {
        byte[] packet = new byte[40 + 8 + 8];
        packet[0] = 0x60;
        packet[5] = (byte) (8 + 8);
        packet[6] = 0; // Hop-by-Hop Options
        packet[7] = 1;
        packet[8] = (byte) 0xfe;
        packet[9] = (byte) 0x80;
        packet[24] = (byte) 0xff;
        packet[25] = 0x02;
        packet[40] = 58;
        packet[41] = 0;
        packet[48] = (byte) 143; // MLDv2 Report
        packet[49] = 0;

        String summary = Ipv6PacketSummary.describe(packet);
        assertTrue(summary, summary.contains("nextHeader=0"));
        assertTrue(summary, summary.contains("chain=[0:8->58]"));
        assertTrue(summary, summary.contains("final=58"));
        assertTrue(summary, summary.contains("icmpv6=143/0(mldReportV2)"));
        assertTrue(summary, summary.contains("src=linkLocal"));
        assertTrue(summary, summary.contains("dst=multicast"));
    }

    @Test
        public void unsolicitedNeighborAdvertisementUsesAllNodesAndOverride() {
            byte[] local = {
                    (byte) 0xfd, 0x74, 0x65, 0x72, 0x6d, 0x6e, 0x75, 0x73,
                    0, 0x0d, (byte) 0xc9, 0x32, 0x4f, 0x0b, 0x72, 0x64
            };
            byte[] reply = Ipv6IcmpHandler.unsolicitedNeighborAdvertisement(local);
            assertEquals(64, reply.length);
            assertEquals((byte) 136, reply[40]);
            assertEquals(0x20, reply[44] & 0xff);
            assertEquals((byte) 0xff, reply[24]);
            assertEquals(0x01, reply[39] & 0xff);
            byte[] watchLinkLocal = {
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    (byte) 0xa0, (byte) 0xd4, (byte) 0x8b, 0x6b,
                    0x5e, (byte) 0xe7, (byte) 0xde, 0x70
            };
            byte[] directed = Ipv6IcmpHandler.unsolicitedNeighborAdvertisement(local, watchLinkLocal);
            assertEquals((byte) 0xfe, directed[24]);
            assertEquals((byte) 0xde, directed[38]);
            assertEquals(0x70, directed[39] & 0xff);
            byte[] classDRemote = {
                    (byte) 0xfd, 0x74, 0x65, 0x72, 0x6d, 0x6e, 0x75, 0x73,
                    0, 0x0d, (byte) 0x93, 0x15, 0x0d, 0x5b, (byte) 0xa7, 0x6e
            };
            byte[] inner = Ipv6IcmpHandler.unsolicitedNeighborAdvertisement(local, classDRemote);
            assertEquals((byte) 0xfd, inner[24]);
            assertEquals((byte) 0x93, inner[34]);
            assertEquals((byte) 136, inner[40]);
            // Paired post-LDM announce uses Class-D unicast NA (0.2.295), not
            // hardcoded fe80 over Class-C only.
            assertEquals((byte) 0xfd, inner[8]);
            assertEquals((byte) 0xc9, inner[18]);
        }

    @Test
        public void rejectsFragmentedIcmpv6MulticastTargetsShortAndOversizedEcho() {
            byte[] srcIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
            };
            byte[] dstIp = new byte[]{
                    (byte) 0xfe, (byte) 0x80, 0, 0, 0, 0, 0, 0,
                    0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x09
            };
            byte[] multicastIp = new byte[]{
                    (byte) 0xff, 0x02, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0x01
            };

            // Non-atomic Fragment header (offset=0, M=1) and non-first fragment (offset>0) are rejected.
            for (int fragField : new int[]{0x0001, 0x0008}) {
                byte[] frag = new byte[40 + 8 + 24];
                frag[0] = 0x60;
                frag[5] = 32;
                frag[6] = 44; // Fragment header
                frag[7] = (byte) 255;
                System.arraycopy(srcIp, 0, frag, 8, 16);
                System.arraycopy(dstIp, 0, frag, 24, 16);
                frag[40] = 58; // ICMPv6
                frag[42] = (byte) (fragField >>> 8);
                frag[43] = (byte) fragField;
                frag[48] = (byte) 135; // Neighbor Solicitation
                System.arraycopy(dstIp, 0, frag, 56, 16);
                assertNull(Ipv6IcmpHandler.handle(frag));
            }

            // Multicast NS target rejected in both builder and inbound handler.
            assertThrows(IllegalArgumentException.class,
                    () -> Ipv6IcmpHandler.neighborSolicitation(srcIp, multicastIp));
            byte[] multicastTargetNs = new byte[64];
            multicastTargetNs[0] = 0x60;
            multicastTargetNs[5] = 24;
            multicastTargetNs[6] = 58;
            multicastTargetNs[7] = (byte) 255;
            System.arraycopy(srcIp, 0, multicastTargetNs, 8, 16);
            System.arraycopy(dstIp, 0, multicastTargetNs, 24, 16);
            multicastTargetNs[40] = (byte) 135;
            System.arraycopy(multicastIp, 0, multicastTargetNs, 48, 16);
            assertNull(Ipv6IcmpHandler.handle(multicastTargetNs));

            // Short (< 8-byte) Echo Request rejected.
            byte[] shortEcho = new byte[47];
            shortEcho[0] = 0x60;
            shortEcho[5] = 7;
            shortEcho[6] = 58;
            shortEcho[7] = 64;
            System.arraycopy(srcIp, 0, shortEcho, 8, 16);
            System.arraycopy(dstIp, 0, shortEcho, 24, 16);
            shortEcho[40] = (byte) 128;
            assertNull(Ipv6IcmpHandler.handle(shortEcho));

            // Multicast replySrcIp (inbound Echo Request destination is multicast) rejected.
            byte[] multicastDstEcho = new byte[48];
            multicastDstEcho[0] = 0x60;
            multicastDstEcho[5] = 8;
            multicastDstEcho[6] = 58;
            multicastDstEcho[7] = 64;
            System.arraycopy(srcIp, 0, multicastDstEcho, 8, 16);
            System.arraycopy(multicastIp, 0, multicastDstEcho, 24, 16);
            multicastDstEcho[40] = (byte) 128;
            assertNull(Ipv6IcmpHandler.handle(multicastDstEcho));

            // Echo Request payload > 0xffff - 8 rejected.
            assertThrows(IllegalArgumentException.class,
                    () -> Ipv6IcmpHandler.echoRequest(srcIp, dstIp, 1, 1, new byte[0xffff - 7]));
        }

    // --- Ipv6TcpPacketCodecTest ---

    private static final byte[] LOCAL_CLASS_C =
                hex(
                        "fd 74 65 72 6d 6e 75 73 "
                                + "00 0c 10 11 12 13 14 15");

    private static final byte[] REMOTE_CLASS_C =
                hex(
                        "fd 74 65 72 6d 6e 75 73 "
                                + "00 0c 20 21 22 23 24 25");

    @Test
        public void offloadPseudoChecksumMatchesLiveControlSegment() {
            byte[] source = hex(
                    "fd7465726d6e7573000d93150d5ba76e");
            byte[] destination = hex(
                    "fd7465726d6e7573000dc9324f0b7264");
            byte[] packet = new byte[40 + 259];
            packet[0] = 0x60;
            packet[4] = 0x01;
            packet[5] = 0x03;
            packet[6] = 6;
            packet[7] = 64;
            System.arraycopy(source, 0, packet, 8, 16);
            System.arraycopy(destination, 0, packet, 24, 16);
            Ipv6TcpPacketCodec.writeOffloadPseudoChecksum(packet);
            assertEquals(0x5f, packet[40 + 16] & 0xff);
            assertEquals(0x37, packet[40 + 17] & 0xff);
        }

    @Test
        public void synAckOptionsEchoLiveWatchTimestampsAndStayWordAligned() {
            byte[] syn = hex("02043fc4010303050101080a809a30050000000004022202");
            Ipv6TcpPacketCodec.PeerOptions peer = Ipv6TcpPacketCodec.parsePeerOptions(syn);
            assertEquals(5, peer.windowScale);
            assertTrue(peer.sackPermitted);
            assertEquals(0x809a3005L, peer.timestampValue);
            byte[] options = Ipv6TcpPacketCodec.encodeSynAckOptions(1200, peer);
            assertEquals(0, options.length & 3);
            long echo = -1L;
            for (int index = 0; index + 10 <= options.length; index++) {
                if ((options[index] & 0xff) == 8 && (options[index + 1] & 0xff) == 10) {
                    echo = ((options[index + 6] & 0xffL) << 24)
                            | ((options[index + 7] & 0xffL) << 16)
                            | ((options[index + 8] & 0xffL) << 8)
                            | (options[index + 9] & 0xffL);
                }
            }
            assertEquals(0x809a3005L, echo);
            byte[] packet = Ipv6TcpPacketCodec.encode(
                    LOCAL_CLASS_C, REMOTE_CLASS_C, 61315, 49169,
                    1, 2,
                    Ipv6TcpPacketCodec.FLAG_SYN | Ipv6TcpPacketCodec.FLAG_ACK,
                    65535, 0, options, new byte[0]);
            Ipv6TcpPacketCodec.Packet decoded = Ipv6TcpPacketCodec.decode(packet);
            try {
                assertTrue(decoded.hasFlag(Ipv6TcpPacketCodec.FLAG_SYN));
                assertTrue(decoded.hasFlag(Ipv6TcpPacketCodec.FLAG_ACK));
            } finally {
                decoded.close();
            }
        }

    @Test
        public void encodesAndDecodesBaselineClassCTcp() {
            byte[] options =
                    Ipv6TcpPacketCodec.encodeMssOption(
                            1024);
            byte[] payload =
                    "ids-control-channel"
                            .getBytes(
                                    StandardCharsets.US_ASCII);
            byte[] encoded =
                    Ipv6TcpPacketCodec.encode(
                            LOCAL_CLASS_C,
                            REMOTE_CLASS_C,
                            49152,
                            IdsControlChannelCodec.CONTROL_PORT,
                            0x1020_3040L,
                            0xa0b0_c0d0L,
                            Ipv6TcpPacketCodec.FLAG_ACK
                                    | Ipv6TcpPacketCodec.FLAG_PSH,
                            0xffff,
                            0,
                            options,
                            payload);
            try (Ipv6TcpPacketCodec.Packet decoded =
                         Ipv6TcpPacketCodec.decode(
                                 encoded)) {
                assertEquals(
                        40 + 24 + payload.length,
                        encoded.length);
                assertEquals(
                        0,
                        decoded.trafficClass);
                assertEquals(
                        0,
                        decoded.flowLabel);
                assertEquals(
                        64,
                        decoded.hopLimit);
                assertArrayEquals(
                        LOCAL_CLASS_C,
                        decoded.sourceAddress);
                assertArrayEquals(
                        REMOTE_CLASS_C,
                        decoded.destinationAddress);
                assertEquals(
                        49152,
                        decoded.sourcePort);
                assertEquals(
                        61315,
                        decoded.destinationPort);
                assertEquals(
                        0x1020_3040L,
                        decoded.sequence);
                assertEquals(
                        0xa0b0_c0d0L,
                        decoded.acknowledgement);
                assertTrue(
                        decoded.hasFlag(
                                Ipv6TcpPacketCodec.FLAG_ACK));
                assertTrue(
                        decoded.hasFlag(
                                Ipv6TcpPacketCodec.FLAG_PSH));
                assertFalse(
                        decoded.hasFlag(
                                Ipv6TcpPacketCodec.FLAG_SYN));
                assertArrayEquals(
                        options,
                        decoded.options);
                assertArrayEquals(
                        payload,
                        decoded.payload);
            } finally {
                wipe(
                        options);
                wipe(
                        payload);
                wipe(
                        encoded);
            }
        }

    @Test
        public void acceptsTcpFastOpenPayloadOnSyn() {
            byte[] initialRequest =
                    sequence(
                            0x30,
                            112);
            byte[] encoded =
                    Ipv6TcpPacketCodec.encode(
                            REMOTE_CLASS_C,
                            LOCAL_CLASS_C,
                            50321,
                            IdsControlChannelCodec.CONTROL_PORT,
                            0xffff_fff0L,
                            0,
                            Ipv6TcpPacketCodec.FLAG_SYN,
                            65535,
                            0,
                            new byte[0],
                            initialRequest);
            try (Ipv6TcpPacketCodec.Packet decoded =
                         Ipv6TcpPacketCodec.decode(
                                 encoded)) {
                assertTrue(
                        decoded.hasFlag(
                                Ipv6TcpPacketCodec.FLAG_SYN));
                assertFalse(
                        decoded.hasFlag(
                                Ipv6TcpPacketCodec.FLAG_ACK));
                assertArrayEquals(
                        initialRequest,
                        decoded.payload);
            } finally {
                wipe(
                        initialRequest);
                wipe(
                        encoded);
            }
        }

    @Test
        public void checksumCoversAddressesHeaderOptionsAndOddPayload() {
            byte[] encoded =
                    Ipv6TcpPacketCodec.encode(
                            LOCAL_CLASS_C,
                            REMOTE_CLASS_C,
                            40000,
                            61314,
                            1,
                            2,
                            Ipv6TcpPacketCodec.FLAG_ACK,
                            4096,
                            0,
                            hex("01 01 01 00"),
                            hex("aa bb cc"));
            byte[] corruptedPayload =
                    encoded.clone();
            byte[] corruptedAddress =
                    encoded.clone();
            byte[] corruptedOption =
                    encoded.clone();
            try {
                corruptedPayload[
                        corruptedPayload.length - 1] ^= 1;
                corruptedAddress[23] ^= 1;
                corruptedOption[
                        Ipv6TcpPacketCodec.IPV6_HEADER_LENGTH
                                + 20] ^= 1;

                assertThrows(
                        IllegalArgumentException.class,
                        () -> Ipv6TcpPacketCodec.decode(
                                corruptedPayload,
                                true));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Ipv6TcpPacketCodec.decode(
                                corruptedAddress,
                                true));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Ipv6TcpPacketCodec.decode(
                                corruptedOption,
                                true));
            } finally {
                wipe(
                        encoded);
                wipe(
                        corruptedPayload);
                wipe(
                        corruptedAddress);
                wipe(
                        corruptedOption);
            }
        }

    @Test
        public void rejectsTruncationExtensionsAndReservedBits() {
            byte[] valid =
                    Ipv6TcpPacketCodec.encode(
                            LOCAL_CLASS_C,
                            REMOTE_CLASS_C,
                            40001,
                            61315,
                            3,
                            4,
                            Ipv6TcpPacketCodec.FLAG_ACK,
                            1024,
                            0,
                            new byte[0],
                            new byte[0]);
            byte[] truncated =
                    Arrays.copyOf(
                            valid,
                            valid.length - 1);
            byte[] extension =
                    valid.clone();
            byte[] reserved =
                    valid.clone();
            try {
                extension[6] = 0;
                reserved[
                        Ipv6TcpPacketCodec.IPV6_HEADER_LENGTH
                                + 12] |= 2;

                assertThrows(
                        IllegalArgumentException.class,
                        () -> Ipv6TcpPacketCodec.decode(
                                truncated));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Ipv6TcpPacketCodec.decode(
                                extension));
            } finally {
                wipe(
                        valid);
                wipe(
                        truncated);
                wipe(
                        extension);
                wipe(
                        reserved);
            }
        }

    private static byte[] sequence(
                int start,
                int length) {
            byte[] output =
                    new byte[length];
            for (int index = 0;
                    index < output.length;
                    index++) {
                output[index] =
                        (byte) (start + index);
            }
            return output;
        }

    private static byte[] hex(
                String value) {
            String compact =
                    value.replaceAll(
                            "\\s+",
                            "");
            byte[] output =
                    new byte[compact.length() / 2];
            for (int index = 0;
                    index < output.length;
                    index++) {
                output[index] =
                        (byte) Integer.parseInt(
                                compact.substring(
                                        index * 2,
                                        index * 2 + 2),
                                16);
            }
            return output;
        }

    private static void wipe(
                byte[] value) {
            if (value != null) {
                Arrays.fill(
                        value,
                        (byte) 0);
            }
        }

    // --- Ipv6UdpPacketCodecTest ---

    private static final byte[] A = {0x20,1,0x0d,(byte)0xb8,0,0,0,0,0,0,0,0,0,0,0,1};

    private static final byte[] B = {0x20,1,0x0d,(byte)0xb8,0,0,0,0,0,0,0,0,0,0,0,2};

    @Test public void verifiesMandatoryChecksumWithOddAndMaximumDatagrams() {
            for (int length : new int[]{1, 3, 1200}) {
                byte[] input = new byte[length]; Arrays.fill(input, (byte)0xa5);
                byte[] wire = Ipv6UdpPacketCodec.encode(A, B, 50000, 65275, input);
                var packet = Ipv6UdpPacketCodec.decode(wire);
                assertArrayEquals(input, packet.data()); assertArrayEquals(A, packet.source());
                assertEquals(65275, packet.destinationPort());
                wire[wire.length - 1] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> Ipv6UdpPacketCodec.decode(wire));
            }
        }

    @Test public void rejectsAddressPortLengthAndChecksumCorruption() {
            byte[] original = Ipv6UdpPacketCodec.encode(A, B, 50000, 65275, new byte[]{1,2,3});
            for (int offset : new int[]{0, 4, 6, 8, 24, 40, 42, 44, 46, 48}) {
                byte[] bad = original.clone(); bad[offset] ^= offset == 0 ? 0x10 : 1;
                assertThrows(IllegalArgumentException.class, () -> Ipv6UdpPacketCodec.decode(bad));
            }
            byte[] missing = original.clone(); missing[46] = 0; missing[47] = 0;
            assertThrows(IllegalArgumentException.class, () -> Ipv6UdpPacketCodec.decode(missing));
            assertThrows(IllegalArgumentException.class,
                    () -> Ipv6UdpPacketCodec.encode(A, B, 0, 1, new byte[]{1}));
        }
}
