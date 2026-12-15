package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Codec and safety validator for Apple Watch Companion Network Relay ("Shoes")
 * TCP flows arriving on port {@value #PROXY_PORT}.
 *
 * <p>Wire header format sent by watchOS over the authenticated normal-link IPv6
 * tunnel:</p>
 * <pre>
 * u16 BE headerLength    (bytes following this field, 3..2048)
 * u8     version         (must be 1)
 * u16 BE dstPort         (1..65535)
 * u8     hostLength
 * byte[] host            (ASCII hostname)
 * u8     type            (must be 3)
 * u16 BE serviceLength   (1..512)
 * byte[] service         (ASCII originating daemon, e.g. com.apple.mobileassetd)
 * byte[] trailingBytes   (first relayed payload bytes, e.g. TLS ClientHello)
 * </pre>
 */
final class ShoesProxyCodec {
    static final int PROXY_PORT = 62742;
    static final int MAX_HEADER_LENGTH = 2048;
    static final int MAX_SERVICE_LENGTH = 512;
    static final int PROTOCOL_VERSION = 1;
    static final int SERVICE_TLV_TYPE = 3;

    /** Flow-open acknowledgement returned to the Watch once upstream TCP connects. */
    static final byte[] FLOW_OPEN = new byte[]{
            0x00, 0x06, 0x00, 0x00, 0x04, 0x00, 0x01, 0x20
    };

    private static final Pattern HOST_PATTERN =
            Pattern.compile("[A-Za-z0-9_](?:[A-Za-z0-9._-]{0,251}[A-Za-z0-9_])?");
    private static final Pattern SERVICE_PATTERN =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/ -]{0,127}");

    private ShoesProxyCodec() {
    }

    enum ParseStatus {
        NEED_MORE,
        COMPLETE,
        INVALID
    }

    static final class Header implements AutoCloseable {
        final String host;
        final int port;
        final String service;
        private byte[] trailingBytes;

        Header(String host, int port, String service, byte[] trailingBytes) {
            this.host = host;
            this.port = port;
            this.service = service;
            this.trailingBytes = trailingBytes == null ? new byte[0] : trailingBytes.clone();
        }

        byte[] trailingBytes() {
            return trailingBytes.clone();
        }

        @Override
        public void close() {
            Arrays.fill(trailingBytes, (byte) 0);
            trailingBytes = new byte[0];
        }
    }

    static final class ParseResult {
        final ParseStatus status;
        final Header header;

        private ParseResult(ParseStatus status, Header header) {
            this.status = status;
            this.header = header;
        }

        static ParseResult needMore() {
            return new ParseResult(ParseStatus.NEED_MORE, null);
        }

        static ParseResult invalid() {
            return new ParseResult(ParseStatus.INVALID, null);
        }

        static ParseResult complete(Header header) {
            return new ParseResult(ParseStatus.COMPLETE, header);
        }
    }

    static ParseResult parse(byte[] buffer) {
        if (buffer == null || buffer.length < 2) {
            return ParseResult.needMore();
        }
        int headerLength = be16(buffer, 0);
        if (headerLength < 3 || headerLength > MAX_HEADER_LENGTH) {
            return ParseResult.invalid();
        }
        int totalHeaderBytes = 2 + headerLength;
        if (buffer.length < totalHeaderBytes) {
            return ParseResult.needMore();
        }
        if (totalHeaderBytes < 9) {
            return ParseResult.invalid();
        }
        int version = buffer[2] & 0xff;
        int port = be16(buffer, 3);
        int hostLength = buffer[5] & 0xff;
        int hostEnd = 6 + hostLength;
        if (version != PROTOCOL_VERSION || port < 1 || port > 65535
                || hostLength == 0 || hostEnd + 3 > totalHeaderBytes) {
            return ParseResult.invalid();
        }
        int offset = hostEnd;
        String service = null;
        while (offset < totalHeaderBytes) {
            if (offset + 3 > totalHeaderBytes) {
                return ParseResult.invalid();
            }
            int type = buffer[offset] & 0xff;
            int valueLength = be16(buffer, offset + 1);
            int valueEnd = offset + 3 + valueLength;
            if (valueEnd > totalHeaderBytes) {
                return ParseResult.invalid();
            }
            if (type == SERVICE_TLV_TYPE) {
                if (valueLength < 1 || valueLength > MAX_SERVICE_LENGTH) {
                    return ParseResult.invalid();
                }
                service = decodeAscii(buffer, offset + 3, valueLength);
                if (service == null) {
                    return ParseResult.invalid();
                }
            }
            offset = valueEnd;
        }
        String host = decodeAscii(buffer, 6, hostLength);
        if (host == null || service == null
                || !HOST_PATTERN.matcher(host).matches()
                || !SERVICE_PATTERN.matcher(service).matches()) {
            return ParseResult.invalid();
        }
        byte[] trailing = buffer.length > totalHeaderBytes
                ? Arrays.copyOfRange(buffer, totalHeaderBytes, buffer.length)
                : new byte[0];
        return ParseResult.complete(new Header(host, port, service, trailing));
    }

    /** Returns non-secret structural summary for invalid headers (zero host/service/payload bytes). */
    static String describeInvalid(byte[] buffer) {
        if (buffer == null || buffer.length < 2) {
            return "short=" + (buffer == null ? 0 : buffer.length);
        }
        int headerLength = be16(buffer, 0);
        int totalHeaderBytes = 2 + headerLength;
        if (buffer.length < 6) {
            return "len=" + buffer.length + ",hlen=" + headerLength;
        }
        int version = buffer[2] & 0xff;
        int port = be16(buffer, 3);
        int hostLength = buffer[5] & 0xff;
        int hostEnd = 6 + hostLength;
        int rem = totalHeaderBytes - hostEnd;
        StringBuilder sb = new StringBuilder();
        sb.append("len=").append(buffer.length)
                .append(",hlen=").append(headerLength)
                .append(",ver=").append(version)
                .append(",port=").append(port)
                .append(",hostLen=").append(hostLength)
                .append(",rem=").append(rem);
        if (hostEnd + 3 <= Math.min(buffer.length, totalHeaderBytes)) {
            int tlvType = buffer[hostEnd] & 0xff;
            int tlvLen = be16(buffer, hostEnd + 1);
            sb.append(",tlv0=").append(tlvType).append(':').append(tlvLen);
        }
        return sb.toString();
    }

    static byte[] encodeHeader(String host, int port, String service) {
        if (host == null || !HOST_PATTERN.matcher(host).matches()
                || service == null || !SERVICE_PATTERN.matcher(service).matches()
                || port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid Shoes proxy header fields");
        }
        byte[] hostBytes = host.getBytes(StandardCharsets.US_ASCII);
        byte[] serviceBytes = service.getBytes(StandardCharsets.US_ASCII);
        if (hostBytes.length > 255 || serviceBytes.length > MAX_SERVICE_LENGTH) {
            throw new IllegalArgumentException("Shoes proxy header fields too long");
        }
        int headerLength = 1 + 2 + 1 + hostBytes.length + 1 + 2 + serviceBytes.length;
        if (headerLength > MAX_HEADER_LENGTH) {
            throw new IllegalArgumentException("Shoes proxy header exceeds maximum length");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + headerLength);
        out.write((headerLength >>> 8) & 0xff);
        out.write(headerLength & 0xff);
        out.write(PROTOCOL_VERSION);
        out.write((port >>> 8) & 0xff);
        out.write(port & 0xff);
        out.write(hostBytes.length & 0xff);
        out.writeBytes(hostBytes);
        out.write(SERVICE_TLV_TYPE);
        out.write((serviceBytes.length >>> 8) & 0xff);
        out.write(serviceBytes.length & 0xff);
        out.writeBytes(serviceBytes);
        return out.toByteArray();
    }

    static byte[] flowOpenBytes() {
        return FLOW_OPEN.clone();
    }

    /**
     * Rejects non-public destinations (loopback, link-local, site-local/RFC1918,
     * CGNAT, multicast, ULA, unspecified) so Watch relay traffic cannot reach
     * host-local or private LAN services.
     */
    static boolean isSafePublicTarget(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] raw = address.getAddress();
        if (address instanceof Inet4Address && raw.length == 4) {
            int b0 = raw[0] & 0xff;
            int b1 = raw[1] & 0xff;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4
            if (b0 == 0 || (b0 == 100 && (b1 & 0xc0) == 64)
                    || (b0 == 192 && b1 == 0 && (raw[2] & 0xff) == 0)
                    || (b0 == 198 && (b1 == 18 || b1 == 19))
                    || b0 >= 240) {
                return false;
            }
            return true;
        }
        if (address instanceof Inet6Address && raw.length == 16) {
            int b0 = raw[0] & 0xff;
            // fc00::/7 (Unique Local Addresses)
            if ((b0 & 0xfe) == 0xfc) {
                return false;
            }
            return true;
        }
        return false;
    }

    private static final Set<String> NON_PUBLIC_TLDS = Set.of(
            "localhost", "local", "internal", "localdomain", "arpa",
            "lan", "home", "corp", "intranet", "private", "onion", "alt");

    /**
     * Validates a relay destination host string without performing any local DNS lookup,
     * for use before dialing through a remote-DNS SOCKS5 upstream.
     *
     * <p>Rejects non-public canonical IPv4/IPv6 literals, non-canonical numeric IPv4 forms
     * (octal, hex, short dotted, integer), scoped IPv6 literals, single-label hostnames,
     * and reserved local/private TLDs while allowing valid public FQDNs to resolve at the proxy.</p>
     */
    static boolean isSafePublicProxyHost(String host) {
        return validateProxyHost(host) != null;
    }

    /**
     * Builds the {@link InetSocketAddress} for a validated SOCKS5 destination without
     * performing any local DNS lookup: public IP literals become literal addresses and
     * public domain names stay unresolved so DNS runs at the SOCKS5 proxy.
     */
    static InetSocketAddress proxyDestinationAddress(String host, int port) {
        ValidatedProxyHost validated = validateProxyHost(host);
        if (validated == null || port < 1 || port > 65535) {
            throw new IllegalArgumentException("Blocked or invalid relay target");
        }
        if (validated.literalAddress != null) {
            return new InetSocketAddress(validated.literalAddress, port);
        }
        return InetSocketAddress.createUnresolved(validated.normalizedHost, port);
    }

    private record ValidatedProxyHost(String normalizedHost, InetAddress literalAddress) {}

    private static ValidatedProxyHost validateProxyHost(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c >= 0x7f) {
                return null;
            }
        }
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.indexOf('%') >= 0) {
            return null;
        }
        boolean hasBracket = lower.indexOf('[') >= 0 || lower.indexOf(']') >= 0;
        if (hasBracket || lower.indexOf(':') >= 0) {
            String inner = lower;
            if (hasBracket) {
                if (!lower.startsWith("[") || !lower.endsWith("]") || lower.length() < 4) {
                    return null;
                }
                inner = lower.substring(1, lower.length() - 1);
                if (inner.indexOf('[') >= 0 || inner.indexOf(']') >= 0) {
                    return null;
                }
            }
            byte[] ipv6 = parseIpv6BytesNoDns(inner);
            if (ipv6 == null) {
                return null;
            }
            try {
                InetAddress addr = InetAddress.getByAddress(ipv6);
                return NsurlSessionProxySession.isSafePublicAddress(addr)
                        ? new ValidatedProxyHost(inner, addr)
                        : null;
            } catch (UnknownHostException impossible) {
                return null;
            }
        }

        if (lower.endsWith(".")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        if (lower.isEmpty() || lower.length() > 253
                || lower.startsWith(".") || lower.endsWith(".")) {
            return null;
        }
        String[] labels = lower.split("\\.", -1);
        boolean allNumeric = true;
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63) {
                return null;
            }
            if (!isNumericLikeLabel(label)) {
                allNumeric = false;
            }
        }
        if (allNumeric) {
            byte[] ipv4 = parseCanonicalIpv4Bytes(labels);
            if (ipv4 == null) {
                return null;
            }
            try {
                InetAddress addr = InetAddress.getByAddress(ipv4);
                return NsurlSessionProxySession.isSafePublicAddress(addr)
                        ? new ValidatedProxyHost(lower, addr)
                        : null;
            } catch (UnknownHostException impossible) {
                return null;
            }
        }
        if (labels.length < 2) {
            return null;
        }
        String tld = labels[labels.length - 1];
        if (isNumericLikeLabel(tld) || NON_PUBLIC_TLDS.contains(tld) || !isValidPublicTld(tld)) {
            return null;
        }
        for (String label : labels) {
            if (label.charAt(0) == '-' || label.charAt(label.length() - 1) == '-') {
                return null;
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')
                        || c == '-' || c == '_';
                if (!ok) {
                    return null;
                }
            }
        }
        return new ValidatedProxyHost(lower, null);
    }

    private static boolean isNumericLikeLabel(String label) {
        if (label.isEmpty()) {
            return false;
        }
        if (label.startsWith("0x") && label.length() > 2) {
            for (int i = 2; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
                if (!hex) {
                    return false;
                }
            }
            return true;
        }
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static byte[] parseCanonicalIpv4Bytes(String[] labels) {
        if (labels.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String label = labels[i];
            if (label.isEmpty() || label.length() > 3) {
                return null;
            }
            if (label.length() > 1 && label.charAt(0) == '0') {
                return null;
            }
            int value = 0;
            for (int j = 0; j < label.length(); j++) {
                char c = label.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            out[i] = (byte) value;
        }
        return out;
    }

    static byte[] parseIpv6BytesNoDns(String input) {
        if (input == null || input.isEmpty() || input.indexOf(':') < 0) {
            return null;
        }
        int doubleColon = input.indexOf("::");
        if (doubleColon >= 0 && input.indexOf("::", doubleColon + 2) >= 0) {
            return null;
        }
        String leftPart = doubleColon >= 0 ? input.substring(0, doubleColon) : input;
        String rightPart = doubleColon >= 0 ? input.substring(doubleColon + 2) : "";
        if ((leftPart.startsWith(":") || leftPart.endsWith(":"))
                || (rightPart.startsWith(":") || rightPart.endsWith(":"))) {
            return null;
        }
        int[] left = parseIpv6Side(leftPart, doubleColon < 0);
        if (left == null) {
            return null;
        }
        int[] right = doubleColon >= 0 ? parseIpv6Side(rightPart, true) : new int[0];
        if (right == null) {
            return null;
        }
        int totalGroups = left.length + right.length;
        if (doubleColon >= 0 ? totalGroups >= 8 : totalGroups != 8) {
            return null;
        }
        byte[] out = new byte[16];
        int pos = 0;
        for (int group : left) {
            out[pos++] = (byte) ((group >>> 8) & 0xff);
            out[pos++] = (byte) (group & 0xff);
        }
        int zeroGroups = 8 - totalGroups;
        pos += zeroGroups * 2;
        for (int group : right) {
            out[pos++] = (byte) ((group >>> 8) & 0xff);
            out[pos++] = (byte) (group & 0xff);
        }
        return out;
    }

    private static int[] parseIpv6Side(String side, boolean allowTrailingIpv4) {
        if (side.isEmpty()) {
            return new int[0];
        }
        String[] parts = side.split(":", -1);
        int[] groups = new int[parts.length + 1];
        int count = 0;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                return null;
            }
            if (part.indexOf('.') >= 0) {
                if (!allowTrailingIpv4 || i != parts.length - 1) {
                    return null;
                }
                byte[] v4 = parseCanonicalIpv4Bytes(part.split("\\.", -1));
                if (v4 == null) {
                    return null;
                }
                groups[count++] = ((v4[0] & 0xff) << 8) | (v4[1] & 0xff);
                groups[count++] = ((v4[2] & 0xff) << 8) | (v4[3] & 0xff);
                continue;
            }
            if (part.length() > 4) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                int digit = asciiHexDigit(part.charAt(j));
                if (digit < 0) {
                    return null;
                }
                value = (value << 4) | digit;
            }
            groups[count++] = value;
        }
        return Arrays.copyOf(groups, count);
    }

    private static boolean isValidPublicTld(String tld) {
        if (tld.length() < 2) {
            return false;
        }
        if (tld.startsWith("xn--")) {
            if (tld.length() <= 4 || tld.charAt(tld.length() - 1) == '-') {
                return false;
            }
            for (int i = 4; i < tld.length(); i++) {
                char c = tld.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                    return false;
                }
            }
            return true;
        }
        for (int i = 0; i < tld.length(); i++) {
            char c = tld.charAt(i);
            if (c < 'a' || c > 'z') {
                return false;
            }
        }
        return true;
    }

    private static int asciiHexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    private static String decodeAscii(byte[] bytes, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            int c = bytes[i] & 0xff;
            if (c < 0x20 || c > 0x7e) {
                return null;
            }
        }
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }

    private static int be16(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }
}
