package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class IdsUtunPacketCodecTest {

    @Test
    public void tcpEncodeDecodeRoundTripMatchesZeroAddressIpv6Checksum() {
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] syn = Ipv6TcpPacketCodec.encode(
                zero,
                zero,
                IdsUtunPacketCodec.CONTROL_PORT,
                IdsUtunPacketCodec.CONTROL_PORT,
                0x11223344L,
                0L,
                Ipv6TcpPacketCodec.FLAG_SYN,
                0xFFFF,
                0,
                Ipv6TcpPacketCodec.encodeMssOption(1200),
                new byte[0]);

        byte[] wire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(syn);
        assertEquals(IdsUtunPacketCodec.HEADER_TCP_UNCOMPRESSED, wire[0]);
        assertEquals(1 + (syn.length - 40), wire.length);

        // Wire TCP checksum must match Ipv6TcpPacketCodec's zero-address IPv6 checksum bit-for-bit.
        int ipv6Csum = ((syn[40 + 16] & 0xFF) << 8) | (syn[40 + 17] & 0xFF);
        int wireCsum = ((wire[1 + 16] & 0xFF) << 8) | (wire[1 + 17] & 0xFF);
        assertEquals(ipv6Csum, wireCsum);

        try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
            assertEquals(IdsUtunPacketCodec.Kind.TCP, decoded.kind);
            assertEquals(IdsUtunPacketCodec.CONTROL_PORT, decoded.sourcePort);
            assertEquals(IdsUtunPacketCodec.CONTROL_PORT, decoded.destinationPort);
            assertEquals(Ipv6TcpPacketCodec.FLAG_SYN, decoded.tcpFlags);
            assertTrue("Zero-address tcp6checksum must validate", decoded.checksumValid);
            assertArrayEquals(syn, decoded.syntheticIpv6Packet());
        }
    }

    @Test
    public void tcpDecodeFlagsBadChecksumWithoutCrashing() {
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] syn = Ipv6TcpPacketCodec.encode(
                zero, zero, 1024, 1024, 1L, 0L, Ipv6TcpPacketCodec.FLAG_SYN, 65535, 0, new byte[0], new byte[0]);
        byte[] wire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(syn);
        wire[1 + 16] ^= (byte) 0xFF;

        try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
            assertEquals(IdsUtunPacketCodec.Kind.TCP, decoded.kind);
            assertFalse("Corrupted checksum must be flagged", decoded.checksumValid);
        }
    }

    @Test
    public void udpEncodeDecodeRoundTripVerifiesZeroAddressChecksum() {
        byte[] payload = "utun-udp-check".getBytes(StandardCharsets.US_ASCII);
        byte[] wire = IdsUtunPacketCodec.encodeUdp(1025, 1026, payload);
        assertEquals(IdsUtunPacketCodec.HEADER_UDP_UNCOMPRESSED, wire[0]);

        try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
            assertEquals(IdsUtunPacketCodec.Kind.UDP, decoded.kind);
            assertEquals(1025, decoded.sourcePort);
            assertEquals(1026, decoded.destinationPort);
            assertTrue(decoded.checksumValid);
            assertArrayEquals(payload, decoded.rawBody());
        }
    }

    @Test
    public void classifiesLmCommandCompressedEncryptedAndBareLegacyHelloSeparately() {
        try (IdsUtunPacketCodec.DecodedPacket lm = IdsUtunPacketCodec.decode(new byte[]{0x41, 0x01, 0x02, 0x03})) {
            assertEquals(IdsUtunPacketCodec.Kind.LM_COMMAND, lm.kind);
            assertEquals(0x41, lm.headerByte);
            assertEquals(3, lm.bodyLength());
        }
        try (IdsUtunPacketCodec.DecodedPacket comp = IdsUtunPacketCodec.decode(new byte[]{(byte) 0xA1, 0x10, 0x20})) {
            assertEquals(IdsUtunPacketCodec.Kind.COMPRESSED, comp.kind);
        }
        try (IdsUtunPacketCodec.DecodedPacket enc = IdsUtunPacketCodec.decode(new byte[]{(byte) 0xE0, 0x00, 0x01, 0x02})) {
            assertEquals(IdsUtunPacketCodec.Kind.ENCRYPTED_LINK, enc.kind);
        }
        // Bare legacy Hello starts with 0x01 (same top 3 bits as 0x00 UDP), must NOT misclassify as UDP!
        byte[] bareHello = new byte[]{0x01, 0x00, 0x01, '1', 0x00, 0x08, 'W', 'a', 't', 'c', 'h', ' ', 'O', 'S'};
        try (IdsUtunPacketCodec.DecodedPacket bare = IdsUtunPacketCodec.decode(bareHello)) {
            assertEquals(IdsUtunPacketCodec.Kind.UNKNOWN, bare.kind);
            assertNotNull(bare.rawBody());
        }
    }
}
