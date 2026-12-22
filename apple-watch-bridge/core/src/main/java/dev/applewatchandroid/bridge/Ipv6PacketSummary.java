package dev.applewatchandroid.bridge;

/**
 * Produces a bounded, address-free structural summary of a clear IPv6 packet
 * for protocol diagnostics. Payload bytes are never included.
 */
final class Ipv6PacketSummary {
    private static final int IPV6_HEADER_LENGTH = 40;
    private static final int MAX_EXTENSION_HEADERS = 8;

    private Ipv6PacketSummary() {
    }

    static String describe(byte[] packet) {
        if (packet == null || packet.length < IPV6_HEADER_LENGTH) {
            return "invalid(len=" + (packet == null ? 0 : packet.length) + ")";
        }
        int version = (packet[0] & 0xf0) >>> 4;
        if (version != 6) {
            return "version=" + version + " len=" + packet.length;
        }
        int payloadLength = ((packet[4] & 0xff) << 8) | (packet[5] & 0xff);
        int end = Math.min(packet.length, IPV6_HEADER_LENGTH + payloadLength);
        int firstNextHeader = packet[6] & 0xff;
        int nextHeader = firstNextHeader;
        int offset = IPV6_HEADER_LENGTH;
        StringBuilder chain = new StringBuilder();
        boolean nonFirstFragment = false;
        for (int index = 0; index < MAX_EXTENSION_HEADERS && offset < end; index++) {
            if (nextHeader == 0 || nextHeader == 43 || nextHeader == 60) {
                if (offset + 2 > end) {
                    appendTruncated(chain);
                    break;
                }
                int next = packet[offset] & 0xff;
                int length = ((packet[offset + 1] & 0xff) + 1) * 8;
                if (offset + length > end) {
                    appendTruncated(chain);
                    break;
                }
                append(chain, nextHeader, length, next);
                nextHeader = next;
                offset += length;
            } else if (nextHeader == 44) {
                if (offset + 8 > end) {
                    appendTruncated(chain);
                    break;
                }
                int next = packet[offset] & 0xff;
                int fragmentOffset = (((packet[offset + 2] & 0xff) << 8)
                        | (packet[offset + 3] & 0xff)) >>> 3;
                append(chain, nextHeader, 8, next);
                nextHeader = next;
                offset += 8;
                if (fragmentOffset != 0) {
                    nonFirstFragment = true;
                    break;
                }
            } else if (nextHeader == 51) {
                if (offset + 2 > end) {
                    appendTruncated(chain);
                    break;
                }
                int next = packet[offset] & 0xff;
                int length = ((packet[offset + 1] & 0xff) + 2) * 4;
                if (offset + length > end) {
                    appendTruncated(chain);
                    break;
                }
                append(chain, nextHeader, length, next);
                nextHeader = next;
                offset += length;
            } else {
                break;
            }
        }
        StringBuilder output = new StringBuilder("version=6 len=")
                .append(packet.length)
                .append(" payloadLen=")
                .append(payloadLength)
                .append(" hopLimit=")
                .append(packet[7] & 0xff)
                .append(" nextHeader=")
                .append(firstNextHeader);
        if (chain.length() > 0) {
            output.append(" chain=[").append(chain).append(']');
        }
        output.append(" final=").append(nextHeader);
        int upperLength = Math.max(0, end - offset);
        if (!nonFirstFragment && upperLength >= 4 && nextHeader == 6) {
            output.append(" tcpPorts=")
                    .append(port(packet, offset))
                    .append("->")
                    .append(port(packet, offset + 2));
        } else if (!nonFirstFragment && upperLength >= 4 && nextHeader == 17) {
            output.append(" udpPorts=")
                    .append(port(packet, offset))
                    .append("->")
                    .append(port(packet, offset + 2));
        } else if (!nonFirstFragment && upperLength >= 2 && nextHeader == 58) {
            int type = packet[offset] & 0xff;
            output.append(" icmpv6=")
                    .append(type)
                    .append('/')
                    .append(packet[offset + 1] & 0xff)
                    .append('(')
                    .append(icmpv6Name(type))
                    .append(')');
        } else if (upperLength >= 0) {
            output.append(" upperLen=").append(upperLength);
        }
        output.append(" src=").append(addressClass(packet, 8))
                .append(" dst=").append(addressClass(packet, 24));
        return output.toString();
    }

    private static void append(StringBuilder output, int type, int length, int next) {
        if (output.length() > 0) {
            output.append(',');
        }
        output.append(type).append(':').append(length).append("->").append(next);
    }

    private static void appendTruncated(StringBuilder output) {
        if (output.length() > 0) {
            output.append(',');
        }
        output.append("truncated");
    }

    private static int port(byte[] packet, int offset) {
        return ((packet[offset] & 0xff) << 8) | (packet[offset + 1] & 0xff);
    }

    private static String addressClass(byte[] packet, int offset) {
        int first = packet[offset] & 0xff;
        int second = packet[offset + 1] & 0xff;
        if (first == 0xff) {
            return "multicast";
        }
        if (first == 0xfe && (second & 0xc0) == 0x80) {
            return "linkLocal";
        }
        return "unicast";
    }

    private static String icmpv6Name(int type) {
        return switch (type) {
            case 128 -> "echoRequest";
            case 129 -> "echoReply";
            case 130 -> "mldQuery";
            case 131 -> "mldReportV1";
            case 132 -> "mldDone";
            case 133 -> "routerSolicit";
            case 134 -> "routerAdvert";
            case 135 -> "neighborSolicit";
            case 136 -> "neighborAdvert";
            case 143 -> "mldReportV2";
            default -> "other";
        };
    }
}
