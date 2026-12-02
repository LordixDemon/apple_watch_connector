package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Binary-verified wire codec for {@code IDSLinkManager} / {@code IDSUTunController}
 * packets carried inside {@code IDSBTLink} ({@code com.apple.ids}, service {@code 0x0003})
 * frames on watchOS 1–5 (Strategies 1 &amp; 2).
 *
 * <p>On non-IPsec Bluetooth UTun links ({@code shouldUseIPsecLink == NO}), {@code IDSUTunController}
 * strips the IPv4/IPv6 header and prefixes each transport packet with a 1-byte header:
 * <ul>
 *   <li>{@code 0x20} ({@code (b0 & 0xE0) == 0x20}): uncompressed raw TCP segment with
 *       RFC 1071 IPv6 pseudo-header checksum computed over all-zero source/destination addresses
 *       ({@code tcp6checksum(NULL, NULL, tcp, tcpLen)}).</li>
 *   <li>{@code 0x00} ({@code (b0 & 0xE0) == 0x00}): uncompressed raw UDP datagram with
 *       zero-address IPv6 pseudo-header checksum ({@code udp6checksum(NULL, NULL, udp, udpLen)}).</li>
 *   <li>{@code 0x40..0x5F} ({@code (b0 & 0xE0) == 0x40}): {@code IDSLinkManager} LMCommand control packet.</li>
 *   <li>{@code 0x80..0xDF}: {@code IDSHC} header-compressed packet.</li>
 *   <li>{@code 0xE0..0xFF}: link-layer encrypted packet.</li>
 * </ul>
 * </p>
 */
public final class IdsUtunPacketCodec {
    public static final int CONTROL_PORT = 1024;

    public static final byte HEADER_UDP_UNCOMPRESSED = 0x00;
    public static final byte HEADER_TCP_UNCOMPRESSED = 0x20;
    public static final int HEADER_TYPE_MASK = 0xE0;
    public static final int HEADER_LM_COMMAND_PREFIX = 0x40;
    public static final int HEADER_ENCRYPTED_MIN = 0xE0;

    private static final int IPV6_HEADER_LENGTH = 40;
    private static final int TCP_MIN_HEADER_LENGTH = 20;
    private static final int TCP_CHECKSUM_OFFSET = 16;
    private static final int UDP_HEADER_LENGTH = 8;
    private static final int UDP_CHECKSUM_OFFSET = 6;
    private static final int NEXT_HEADER_TCP = 6;
    private static final int NEXT_HEADER_UDP = 17;
    private static final int DEFAULT_HOP_LIMIT = 64;

    private IdsUtunPacketCodec() {
    }

    public enum Kind {
        TCP,
        UDP,
        LM_COMMAND,
        COMPRESSED,
        ENCRYPTED_LINK,
        UNKNOWN
    }

    public static final class DecodedPacket implements AutoCloseable {
        public final Kind kind;
        public final int headerByte;
        public final int sourcePort;
        public final int destinationPort;
        public final int tcpFlags;
        public final boolean checksumValid;
        private final byte[] syntheticIpv6Packet;
        private final byte[] rawBody;
        private boolean closed;

        private DecodedPacket(
                Kind kind,
                int headerByte,
                int sourcePort,
                int destinationPort,
                int tcpFlags,
                boolean checksumValid,
                byte[] syntheticIpv6Packet,
                byte[] rawBody) {
            this.kind = kind;
            this.headerByte = headerByte;
            this.sourcePort = sourcePort;
            this.destinationPort = destinationPort;
            this.tcpFlags = tcpFlags;
            this.checksumValid = checksumValid;
            this.syntheticIpv6Packet = syntheticIpv6Packet;
            this.rawBody = rawBody;
        }

        public byte[] syntheticIpv6Packet() {
            requireOpen();
            return syntheticIpv6Packet == null ? null : syntheticIpv6Packet.clone();
        }

        public byte[] rawBody() {
            requireOpen();
            return rawBody == null ? null : rawBody.clone();
        }

        public int bodyLength() {
            requireOpen();
            if (syntheticIpv6Packet != null) {
                return syntheticIpv6Packet.length - IPV6_HEADER_LENGTH;
            }
            return rawBody == null ? 0 : rawBody.length;
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("Decoded UTun packet is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (syntheticIpv6Packet != null) {
                Arrays.fill(syntheticIpv6Packet, (byte) 0);
            }
            if (rawBody != null) {
                Arrays.fill(rawBody, (byte) 0);
            }
        }
    }

    static byte[] zeroIpv6Address() {
        return new byte[16];
    }

    /**
     * Classifies and decodes one {@code IDSBTLink} frame payload.
     *
     * <p>For uncompressed TCP ({@code 0x20}), wraps the raw TCP segment in a synthetic 40-byte
     * all-zero IPv6 header so it can feed directly into {@link Ipv6TcpStream} with identical
     * zero-address pseudo-header checksum semantics.</p>
     */
    public static DecodedPacket decode(byte[] idsBtLinkPayload) {
        if (idsBtLinkPayload == null || idsBtLinkPayload.length == 0) {
            throw new IllegalArgumentException("IDSBTLink UTun payload is empty");
        }
        int b0 = idsBtLinkPayload[0] & 0xFF;
        if (b0 >= HEADER_ENCRYPTED_MIN) {
            return new DecodedPacket(
                    Kind.ENCRYPTED_LINK,
                    b0,
                    0,
                    0,
                    0,
                    false,
                    null,
                    Arrays.copyOfRange(idsBtLinkPayload, 1, idsBtLinkPayload.length));
        }
        if ((b0 & 0x80) != 0) {
            return new DecodedPacket(
                    Kind.COMPRESSED,
                    b0,
                    0,
                    0,
                    0,
                    false,
                    null,
                    Arrays.copyOfRange(idsBtLinkPayload, 1, idsBtLinkPayload.length));
        }
        if ((b0 & HEADER_TYPE_MASK) == HEADER_LM_COMMAND_PREFIX) {
            return new DecodedPacket(
                    Kind.LM_COMMAND,
                    b0,
                    0,
                    0,
                    0,
                    false,
                    null,
                    Arrays.copyOfRange(idsBtLinkPayload, 1, idsBtLinkPayload.length));
        }
        if ((b0 & HEADER_TYPE_MASK) == (HEADER_TCP_UNCOMPRESSED & 0xFF)) {
            int tcpLen = idsBtLinkPayload.length - 1;
            if (tcpLen >= TCP_MIN_HEADER_LENGTH && tcpLen <= 0xFFFF) {
                int srcPort = readU16(idsBtLinkPayload, 1);
                int dstPort = readU16(idsBtLinkPayload, 3);
                int dataOffsetBytes = ((idsBtLinkPayload[1 + 12] & 0xF0) >>> 4) * 4;
                if (srcPort > 0
                        && dstPort > 0
                        && dataOffsetBytes >= TCP_MIN_HEADER_LENGTH
                        && dataOffsetBytes <= tcpLen) {
                    int flags = (idsBtLinkPayload[1 + 13] & 0xFF)
                            | ((idsBtLinkPayload[1 + 12] & 0x01) != 0 ? Ipv6TcpPacketCodec.FLAG_NS : 0);
                    int storedChecksum = readU16(idsBtLinkPayload, 1 + TCP_CHECKSUM_OFFSET);
                    int expectedChecksum = computeTcp6ZeroPseudoChecksum(idsBtLinkPayload, 1, tcpLen);
                    boolean checksumValid = storedChecksum == 0 || storedChecksum == expectedChecksum;
                    byte[] ipv6 = wrapRawTcpInZeroIpv6(idsBtLinkPayload, 1, tcpLen);
                    return new DecodedPacket(
                            Kind.TCP,
                            b0,
                            srcPort,
                            dstPort,
                            flags,
                            checksumValid,
                            ipv6,
                            null);
                }
            }
            return new DecodedPacket(
                    Kind.UNKNOWN,
                    b0,
                    0,
                    0,
                    0,
                    false,
                    null,
                    idsBtLinkPayload.clone());
        }
        if ((b0 & HEADER_TYPE_MASK) == (HEADER_UDP_UNCOMPRESSED & 0xFF)) {
            int udpLen = idsBtLinkPayload.length - 1;
            if (udpLen >= UDP_HEADER_LENGTH && udpLen <= 0xFFFF) {
                int srcPort = readU16(idsBtLinkPayload, 1);
                int dstPort = readU16(idsBtLinkPayload, 3);
                int declaredLen = readU16(idsBtLinkPayload, 5);
                if (srcPort > 0 && dstPort > 0 && declaredLen == udpLen) {
                    int storedChecksum = readU16(idsBtLinkPayload, 1 + UDP_CHECKSUM_OFFSET);
                    int expectedChecksum = computeUdp6ZeroPseudoChecksum(idsBtLinkPayload, 1, udpLen);
                    if (expectedChecksum == 0) {
                        expectedChecksum = 0xFFFF;
                    }
                    boolean checksumValid = storedChecksum == 0 || storedChecksum == expectedChecksum;
                    return new DecodedPacket(
                            Kind.UDP,
                            b0,
                            srcPort,
                            dstPort,
                            0,
                            checksumValid,
                            null,
                            Arrays.copyOfRange(idsBtLinkPayload, 1 + UDP_HEADER_LENGTH, idsBtLinkPayload.length));
                }
            }
        }
        return new DecodedPacket(
                Kind.UNKNOWN,
                b0,
                0,
                0,
                0,
                false,
                null,
                idsBtLinkPayload.clone());
    }

    /**
     * Strips the 40-byte synthetic IPv6 header produced by {@link Ipv6TcpStream}, ensures the
     * TCP checksum matches {@code tcp6checksum(NULL, NULL, tcp, tcpLen)}, and prepends {@code 0x20}.
     */
    public static byte[] encodeTcpFromSyntheticIpv6(byte[] ipv6TcpPacket) {
        if (ipv6TcpPacket == null
                || ipv6TcpPacket.length < IPV6_HEADER_LENGTH + TCP_MIN_HEADER_LENGTH
                || (ipv6TcpPacket[0] & 0xF0) != 0x60
                || (ipv6TcpPacket[6] & 0xFF) != NEXT_HEADER_TCP) {
            throw new IllegalArgumentException("Expected baseline IPv6/TCP packet");
        }
        int tcpLen = ipv6TcpPacket.length - IPV6_HEADER_LENGTH;
        if (tcpLen > 0xFFFF) {
            throw new IllegalArgumentException("TCP segment exceeds uint16 length");
        }
        byte[] framed = new byte[1 + tcpLen];
        framed[0] = HEADER_TCP_UNCOMPRESSED;
        System.arraycopy(ipv6TcpPacket, IPV6_HEADER_LENGTH, framed, 1, tcpLen);
        int checksum = computeTcp6ZeroPseudoChecksum(framed, 1, tcpLen);
        writeU16(framed, 1 + TCP_CHECKSUM_OFFSET, checksum);
        return framed;
    }

    /**
     * Encodes an uncompressed UTun UDP datagram ({@code 0x00} + 8-byte UDP header + payload)
     * using {@code udp6checksum(NULL, NULL, udp, udpLen)}.
     */
    public static byte[] encodeUdp(int sourcePort, int destinationPort, byte[] payload) {
        if (sourcePort <= 0 || sourcePort > 0xFFFF || destinationPort <= 0 || destinationPort > 0xFFFF) {
            throw new IllegalArgumentException("UDP ports must be 1..65535");
        }
        if (payload == null) {
            throw new IllegalArgumentException("UDP payload is null");
        }
        int udpLen = UDP_HEADER_LENGTH + payload.length;
        if (udpLen > 0xFFFF) {
            throw new IllegalArgumentException("UDP datagram exceeds uint16 length");
        }
        byte[] framed = new byte[1 + udpLen];
        framed[0] = HEADER_UDP_UNCOMPRESSED;
        writeU16(framed, 1, sourcePort);
        writeU16(framed, 3, destinationPort);
        writeU16(framed, 5, udpLen);
        System.arraycopy(payload, 0, framed, 1 + UDP_HEADER_LENGTH, payload.length);
        int checksum = computeUdp6ZeroPseudoChecksum(framed, 1, udpLen);
        if (checksum == 0) {
            checksum = 0xFFFF;
        }
        writeU16(framed, 1 + UDP_CHECKSUM_OFFSET, checksum);
        return framed;
    }

    public static int computeTcp6ZeroPseudoChecksum(byte[] buffer, int offset, int length) {
        return computeZeroPseudoChecksum(NEXT_HEADER_TCP, TCP_CHECKSUM_OFFSET, buffer, offset, length);
    }

    public static int computeUdp6ZeroPseudoChecksum(byte[] buffer, int offset, int length) {
        return computeZeroPseudoChecksum(NEXT_HEADER_UDP, UDP_CHECKSUM_OFFSET, buffer, offset, length);
    }

    private static byte[] wrapRawTcpInZeroIpv6(byte[] source, int tcpOffset, int tcpLength) {
        byte[] ipv6 = new byte[IPV6_HEADER_LENGTH + tcpLength];
        ipv6[0] = 0x60;
        writeU16(ipv6, 4, tcpLength);
        ipv6[6] = NEXT_HEADER_TCP;
        ipv6[7] = DEFAULT_HOP_LIMIT;
        // Bytes 8..39 remain zero (src=::, dst=::) matching tcp6checksum(NULL, NULL, ...)
        System.arraycopy(source, tcpOffset, ipv6, IPV6_HEADER_LENGTH, tcpLength);
        return ipv6;
    }

    private static int computeZeroPseudoChecksum(
            int nextHeader,
            int checksumFieldOffset,
            byte[] buffer,
            int offset,
            int length) {
        if (buffer == null || offset < 0 || length < 0 || offset + length > buffer.length) {
            throw new IllegalArgumentException("Invalid checksum buffer range");
        }
        long sum = ((length >>> 16) & 0xFFFFL) + (length & 0xFFFFL) + (nextHeader & 0xFFL);
        int skipA = offset + checksumFieldOffset;
        int skipB = skipA + 1;
        int end = offset + length;
        for (int i = offset; i < end; i += 2) {
            int high = (i == skipA || i == skipB) ? 0 : (buffer[i] & 0xFF);
            int low = (i + 1 < end)
                    ? (((i + 1) == skipA || (i + 1) == skipB) ? 0 : (buffer[i + 1] & 0xFF))
                    : 0;
            sum += (high << 8) | low;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFFL) + (sum >>> 16);
        }
        return (int) (~sum) & 0xFFFF;
    }

    private static int readU16(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
    }

    private static void writeU16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) ((value >>> 8) & 0xFF);
        bytes[offset + 1] = (byte) (value & 0xFF);
    }
}
