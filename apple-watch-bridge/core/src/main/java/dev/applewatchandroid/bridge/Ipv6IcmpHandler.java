package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Handles ICMPv6 control messages (Neighbor Discovery and Echo) over IPsec tunnels.
 *
 * <p>watchOS Darwin kernel sends ICMPv6 Neighbor Solicitations (RFC 4861) across
 * the {@code utun} interface to verify IPv6 neighbor reachability. Without a valid
 * Neighbor Advertisement, the tunnel neighbor state remains {@code INCOMPLETE} and
 * kernel networking eventually times out the connection.</p>
 */
final class Ipv6IcmpHandler {
    static final int IPV6_HEADER_LENGTH = 40;
    static final int NEXT_HEADER_ICMPV6 = 58;

    static final int ICMPV6_TYPE_ECHO_REQUEST = 128;
    static final int ICMPV6_TYPE_ECHO_REPLY = 129;
    static final int ICMPV6_TYPE_NEIGHBOR_SOLICITATION = 135;
    static final int ICMPV6_TYPE_NEIGHBOR_ADVERTISEMENT = 136;

    private Ipv6IcmpHandler() {
    }

    /**
     * Inspects an inbound clear IPv6 packet and generates an ICMPv6 response if needed.
     *
     * @param clearIpv6 the inbound clear IPv6 packet
     * @return a response IPv6 packet, or {@code null} if not handled
     */
    static byte[] handle(byte[] clearIpv6) {
        if (clearIpv6 == null || clearIpv6.length < IPV6_HEADER_LENGTH + 4) {
            return null;
        }
        if ((clearIpv6[0] & 0xf0) != 0x60) {
            return null; // Not IPv6
        }
        int nextHeader = clearIpv6[6] & 0xff;
        int payloadLength = ((clearIpv6[4] & 0xff) << 8) | (clearIpv6[5] & 0xff);
        int end = IPV6_HEADER_LENGTH + payloadLength;
        if (clearIpv6.length < end) {
            return null;
        }
        int icmpOffset = IPV6_HEADER_LENGTH;
        // watchOS emits link-local ICMPv6 such as MLDv2 behind a Hop-by-Hop
        // Options header. Walk extension headers before classifying ICMPv6.
        for (int index = 0; index < 8 && nextHeader != NEXT_HEADER_ICMPV6; index++) {
            if (nextHeader == 0 || nextHeader == 43 || nextHeader == 60) {
                if (icmpOffset + 2 > end) {
                    return null;
                }
                int extensionNext = clearIpv6[icmpOffset] & 0xff;
                int extensionLength = ((clearIpv6[icmpOffset + 1] & 0xff) + 1) * 8;
                if (icmpOffset + extensionLength > end) {
                    return null;
                }
                nextHeader = extensionNext;
                icmpOffset += extensionLength;
            } else if (nextHeader == 44) {
                if (icmpOffset + 8 > end) {
                    return null;
                }
                int fragmentField = ((clearIpv6[icmpOffset + 2] & 0xff) << 8)
                        | (clearIpv6[icmpOffset + 3] & 0xff);
                int fragmentOffset = fragmentField >>> 3;
                boolean moreFragments = (fragmentField & 0x1) != 0;
                // RFC 6980: fragmented Neighbor Discovery (and any fragmented
                // ICMPv6 control we would answer) must not be processed. Reject
                // non-atomic fragments (offset == 0 with M=1) and non-first
                // fragments (offset != 0).
                if (fragmentOffset != 0 || moreFragments) {
                    return null;
                }
                nextHeader = clearIpv6[icmpOffset] & 0xff;
                icmpOffset += 8;
            } else if (nextHeader == 51) {
                if (icmpOffset + 2 > end) {
                    return null;
                }
                int extensionNext = clearIpv6[icmpOffset] & 0xff;
                int extensionLength = ((clearIpv6[icmpOffset + 1] & 0xff) + 2) * 4;
                if (icmpOffset + extensionLength > end) {
                    return null;
                }
                nextHeader = extensionNext;
                icmpOffset += extensionLength;
            } else {
                return null;
            }
        }
        if (nextHeader != NEXT_HEADER_ICMPV6) {
            return null; // Not ICMPv6
        }
        int icmpLength = end - icmpOffset;
        if (icmpLength < 4) {
            return null;
        }
        int icmpType = clearIpv6[icmpOffset] & 0xff;
        if (icmpType == ICMPV6_TYPE_NEIGHBOR_SOLICITATION) {
            return handleNeighborSolicitation(clearIpv6, icmpOffset, icmpLength);
        } else if (icmpType == ICMPV6_TYPE_ECHO_REQUEST) {
            return handleEchoRequest(clearIpv6, icmpOffset, icmpLength);
        }
        return null;
    }

    /**
     * Unsolicited Neighbor Advertisement for the local Class-D address,
     * sent to the Watch link-local that emits MLDv2. All-nodes NA is
     * ignored on this path; live reconnect never solicits.
     */
    static byte[] unsolicitedNeighborAdvertisement(byte[] localAddress, byte[] destination) {
        if (localAddress == null || localAddress.length != 16
                || destination == null || destination.length != 16) {
            throw new IllegalArgumentException("Local and destination IPv6 addresses are required");
        }
        byte[] payload = new byte[24];
        payload[0] = (byte) ICMPV6_TYPE_NEIGHBOR_ADVERTISEMENT;
        payload[4] = 0x20;
        System.arraycopy(localAddress, 0, payload, 8, 16);
        int checksum = calculateIcmpv6Checksum(localAddress, destination, payload, payload.length);
        payload[2] = (byte) (checksum >>> 8);
        payload[3] = (byte) checksum;
        byte[] packet = new byte[IPV6_HEADER_LENGTH + payload.length];
        packet[0] = 0x60;
        packet[5] = (byte) payload.length;
        packet[6] = (byte) NEXT_HEADER_ICMPV6;
        packet[7] = (byte) 255;
        System.arraycopy(localAddress, 0, packet, 8, 16);
        System.arraycopy(destination, 0, packet, 24, 16);
        System.arraycopy(payload, 0, packet, IPV6_HEADER_LENGTH, payload.length);
        return packet;
    }

    static byte[] unsolicitedNeighborAdvertisement(byte[] localAddress) {
        byte[] allNodes = {
                (byte) 0xff, 0x02, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0x01
        };
        return unsolicitedNeighborAdvertisement(localAddress, allNodes);
    }

    static byte[] echoRequest(
            byte[] source,
            byte[] destination,
            int identifier,
            int sequence,
            byte[] data) {
        if (source == null || source.length != 16
                || destination == null || destination.length != 16) {
            throw new IllegalArgumentException(
                    "Echo request source and destination are required");
        }
        if (data != null && data.length > 0xffff - 8) {
            throw new IllegalArgumentException(
                    "ICMPv6 Echo Request payload exceeds IPv6 limit");
        }
        byte[] payload = new byte[8 + (data == null ? 0 : data.length)];
        payload[0] = (byte) ICMPV6_TYPE_ECHO_REQUEST;
        payload[4] = (byte) (identifier >>> 8);
        payload[5] = (byte) identifier;
        payload[6] = (byte) (sequence >>> 8);
        payload[7] = (byte) sequence;
        if (data != null && data.length > 0) {
            System.arraycopy(data, 0, payload, 8, data.length);
        }
        int checksum = calculateIcmpv6Checksum(
                source, destination, payload, payload.length);
        payload[2] = (byte) (checksum >>> 8);
        payload[3] = (byte) checksum;
        return buildIcmpv6Packet(
                source, destination, payload, 64);
    }

    static byte[] neighborSolicitation(
            byte[] source,
            byte[] target) {
        if (source == null || source.length != 16
                || target == null || target.length != 16) {
            throw new IllegalArgumentException(
                    "Neighbor solicitation source and target are required");
        }
        if ((target[0] & 0xff) == 0xff) {
            throw new IllegalArgumentException(
                    "ICMPv6 Neighbor Solicitation target must not be multicast");
        }
        byte[] payload = new byte[24];
        payload[0] = (byte) ICMPV6_TYPE_NEIGHBOR_SOLICITATION;
        System.arraycopy(target, 0, payload, 8, 16);
        int checksum = calculateIcmpv6Checksum(
                source, target, payload, payload.length);
        payload[2] = (byte) (checksum >>> 8);
        payload[3] = (byte) checksum;
        return buildIcmpv6Packet(
                source, target, payload, 255);
    }

    private static byte[] buildIcmpv6Packet(
            byte[] source,
            byte[] destination,
            byte[] payload,
            int hopLimit) {
        if (payload.length > 0xffff) {
            throw new IllegalArgumentException(
                    "ICMPv6 payload exceeds IPv6 limit");
        }
        byte[] packet = new byte[IPV6_HEADER_LENGTH + payload.length];
        packet[0] = 0x60;
        packet[4] = (byte) (payload.length >>> 8);
        packet[5] = (byte) payload.length;
        packet[6] = (byte) NEXT_HEADER_ICMPV6;
        packet[7] = (byte) hopLimit;
        System.arraycopy(source, 0, packet, 8, 16);
        System.arraycopy(destination, 0, packet, 24, 16);
        System.arraycopy(payload, 0, packet, IPV6_HEADER_LENGTH, payload.length);
        return packet;
    }

    private static byte[] handleNeighborSolicitation(
            byte[] clearIpv6, int icmpOffset, int icmpLength) {
        if (icmpLength < 24) {
            return null; // NS must be at least 24 bytes (4 header + 4 reserved + 16 target)
        }
        byte[] srcIp = Arrays.copyOfRange(clearIpv6, 8, 24);
        byte[] targetIp = Arrays.copyOfRange(clearIpv6, icmpOffset + 8, icmpOffset + 24);
        if ((targetIp[0] & 0xff) == 0xff) {
            return null; // RFC 4861 §7.1.1: target address must not be multicast
        }

        boolean unspecifiedSrc = true;
        for (byte b : srcIp) {
            if (b != 0) {
                unspecifiedSrc = false;
                break;
            }
        }
        byte[] replyDstIp = unspecifiedSrc
                ? new byte[]{(byte) 0xff, 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x01} // All-nodes multicast ff02::1
                : srcIp;
        byte[] replySrcIp = targetIp;

        int naPayloadLen = 24;
        byte[] naPayload = new byte[naPayloadLen];
        naPayload[0] = (byte) ICMPV6_TYPE_NEIGHBOR_ADVERTISEMENT;
        naPayload[1] = 0; // Code = 0
        naPayload[2] = 0; // Checksum placeholder
        naPayload[3] = 0;
        // Flags: Solicited = 1 (if not unspecified), Override = 1 -> 0x60 or 0x20
        naPayload[4] = (byte) (unspecifiedSrc ? 0x20 : 0x60);
        naPayload[5] = 0;
        naPayload[6] = 0;
        naPayload[7] = 0;
        System.arraycopy(targetIp, 0, naPayload, 8, 16);

        int checksum = calculateIcmpv6Checksum(replySrcIp, replyDstIp, naPayload, naPayloadLen);
        naPayload[2] = (byte) ((checksum >> 8) & 0xff);
        naPayload[3] = (byte) (checksum & 0xff);

        byte[] packet = new byte[IPV6_HEADER_LENGTH + naPayloadLen];
        packet[0] = 0x60; // Version 6
        packet[4] = (byte) ((naPayloadLen >> 8) & 0xff);
        packet[5] = (byte) (naPayloadLen & 0xff);
        packet[6] = (byte) NEXT_HEADER_ICMPV6;
        packet[7] = (byte) 255; // Hop limit 255 for ND
        System.arraycopy(replySrcIp, 0, packet, 8, 16);
        System.arraycopy(replyDstIp, 0, packet, 24, 16);
        System.arraycopy(naPayload, 0, packet, IPV6_HEADER_LENGTH, naPayloadLen);

        return packet;
    }

    private static byte[] handleEchoRequest(
            byte[] clearIpv6, int icmpOffset, int payloadLength) {
        if (payloadLength < 8) {
            return null; // RFC 4443 §4.1: Echo Request header is 8 bytes
        }
        byte[] replySrcIp = Arrays.copyOfRange(clearIpv6, 24, 40);
        if ((replySrcIp[0] & 0xff) == 0xff) {
            return null; // RFC 4291: multicast address cannot be an IPv6 source
        }
        byte[] replyDstIp = Arrays.copyOfRange(clearIpv6, 8, 24);

        byte[] echoPayload = Arrays.copyOfRange(
                clearIpv6, icmpOffset, icmpOffset + payloadLength);
        echoPayload[0] = (byte) ICMPV6_TYPE_ECHO_REPLY;
        echoPayload[2] = 0;
        echoPayload[3] = 0;

        int checksum = calculateIcmpv6Checksum(replySrcIp, replyDstIp, echoPayload, payloadLength);
        echoPayload[2] = (byte) ((checksum >> 8) & 0xff);
        echoPayload[3] = (byte) (checksum & 0xff);

        byte[] packet = new byte[IPV6_HEADER_LENGTH + payloadLength];
        packet[0] = 0x60;
        packet[4] = (byte) ((payloadLength >> 8) & 0xff);
        packet[5] = (byte) (payloadLength & 0xff);
        packet[6] = (byte) NEXT_HEADER_ICMPV6;
        packet[7] = 64; // Hop limit
        System.arraycopy(replySrcIp, 0, packet, 8, 16);
        System.arraycopy(replyDstIp, 0, packet, 24, 16);
        System.arraycopy(echoPayload, 0, packet, IPV6_HEADER_LENGTH, payloadLength);

        return packet;
    }

    private static int calculateIcmpv6Checksum(byte[] srcIp, byte[] dstIp, byte[] icmpPayload, int length) {
        long sum = 0;
        for (int i = 0; i < 16; i += 2) {
            sum += ((srcIp[i] & 0xff) << 8) | (srcIp[i + 1] & 0xff);
            sum += ((dstIp[i] & 0xff) << 8) | (dstIp[i + 1] & 0xff);
        }
        sum += (length >> 16) & 0xffff;
        sum += length & 0xffff;
        sum += NEXT_HEADER_ICMPV6;

        for (int i = 0; i < length; i += 2) {
            int word;
            if (i + 1 < length) {
                word = ((icmpPayload[i] & 0xff) << 8) | (icmpPayload[i + 1] & 0xff);
            } else {
                word = (icmpPayload[i] & 0xff) << 8;
            }
            sum += word;
        }

        while ((sum >> 16) != 0) {
            sum = (sum & 0xffff) + (sum >> 16);
        }
        return (int) (~sum & 0xffff);
    }
}
