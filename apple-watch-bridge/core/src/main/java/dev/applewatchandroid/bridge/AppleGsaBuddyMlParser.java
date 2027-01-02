package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Zero-DOM, zero-XXE bounded BuddyML ({@code <xmlui>}) parser for iOS 26.2 AuthKit trusted-device
 * 2FA challenges ({@code <pinView>}, {@code <serverInfo>}, and {@code <updateInfo>}).
 *
 * <p>Stores all extracted {@code <serverInfo>} and {@code <updateInfo>} attribute values in
 * wipeable UTF-8 {@code byte[]} buffers, validates every resolved {@code <pinView url>} against
 * {@link AppleGsaHttpClient#isAllowedAppleHttpsUri(URI)}, and separates benign syntax errors
 * ({@link SyntaxException}) from fail-closed security violations ({@link UnsafePinViewException}).
 * Strictly Android API 33 compatible.</p>
 */
final class AppleGsaBuddyMlParser {
    static final int MAX_BYTES = AppleGsaProtocolSupport.MAX_PLIST_BYTES;
    static final int MAX_DEPTH = 32;
    static final int MAX_ELEMENTS = 2_048;
    static final int MAX_ATTRS_PER_ELEMENT = 64;
    static final int MAX_ATTR_NAME_LEN = 128;
    static final int MAX_ATTR_VALUE_BYTES = 16_384;
    static final int MAX_INFO_ENTRIES = 64;

    private AppleGsaBuddyMlParser() {
    }

    /**
     * Thrown on malformed/truncated XML syntax or size/depth/element/attribute/entry bounds.
     */
    static final class SyntaxException extends IOException {
        SyntaxException(String message) {
            super(message);
        }

        SyntaxException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Thrown fail-closed on security-critical BuddyML violations: internal DTD subset
     * ({@code [...]}), malformed/non-Apple/{@code http://} {@code <pinView url>}, missing base URI
     * for a relative {@code <pinView url>}, or disallowed {@code <pinView httpMethod>} outside
     * {@code POST}/{@code PUT}.
     */
    static final class UnsafePinViewException extends IOException {
        UnsafePinViewException(String message) {
            super(message);
        }

        UnsafePinViewException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Wipeable parsed BuddyML {@code <pinView>} submission target and companion
     * {@code <serverInfo>} / {@code <updateInfo>} state.
     */
    static final class PinViewChallenge implements AutoCloseable {
        private final String pinFieldId;
        private final URI submitUri;
        private final String httpMethod;
        private final Map<String, byte[]> serverInfo;
        private final Map<String, byte[]> updateInfo;

        private PinViewChallenge(
                String pinFieldId,
                URI submitUri,
                String httpMethod,
                Map<String, byte[]> ownedServerInfo,
                Map<String, byte[]> ownedUpdateInfo) {
            this.pinFieldId = pinFieldId;
            this.submitUri = submitUri;
            this.httpMethod = httpMethod;
            this.serverInfo = ownedServerInfo;
            this.updateInfo = ownedUpdateInfo;
        }

        String pinFieldId() {
            return pinFieldId;
        }

        URI submitUri() {
            return submitUri;
        }

        String httpMethod() {
            return httpMethod;
        }

        boolean hasServerInfo() {
            return !serverInfo.isEmpty();
        }

        boolean hasUpdateInfo() {
            return !updateInfo.isEmpty();
        }

        Map<String, byte[]> copyServerInfo() {
            return deepCopyByteMap(serverInfo);
        }

        Map<String, byte[]> copyUpdateInfo() {
            return deepCopyByteMap(updateInfo);
        }

        PinViewChallenge copy() {
            Map<String, byte[]> serverCopy = null;
            Map<String, byte[]> updateCopy = null;
            boolean ok = false;
            try {
                serverCopy = deepCopyByteMap(serverInfo);
                updateCopy = deepCopyByteMap(updateInfo);
                PinViewChallenge cloned = new PinViewChallenge(
                        pinFieldId, submitUri, httpMethod, serverCopy, updateCopy);
                ok = true;
                return cloned;
            } finally {
                if (!ok) {
                    wipeByteMap(serverCopy);
                    wipeByteMap(updateCopy);
                }
            }
        }

        Map<String, byte[]> serverInfoViewForTest() {
            return Collections.unmodifiableMap(serverInfo);
        }

        Map<String, byte[]> updateInfoViewForTest() {
            return Collections.unmodifiableMap(updateInfo);
        }

        @Override
        public void close() {
            wipeByteMap(serverInfo);
            wipeByteMap(updateInfo);
        }

        @Override
        public String toString() {
            return "PinViewChallenge[method=" + httpMethod
                    + ", hasServerInfo=" + hasServerInfo()
                    + ", hasUpdateInfo=" + hasUpdateInfo()
                    + ", values withheld]";
        }
    }

    /**
     * Wipeable parsed BuddyML result.
     */
    static final class ParsedBuddyMl implements AutoCloseable {
        private final boolean isXmlUi;
        private final boolean hasPage;
        private final boolean hasAlert;
        private final PinViewChallenge challenge;

        ParsedBuddyMl(
                boolean isXmlUi,
                boolean hasPage,
                boolean hasAlert,
                PinViewChallenge challenge) {
            this.isXmlUi = isXmlUi;
            this.hasPage = hasPage;
            this.hasAlert = hasAlert;
            this.challenge = challenge;
        }

        boolean isXmlUi() {
            return isXmlUi;
        }

        boolean hasPage() {
            return hasPage;
        }

        boolean hasAlert() {
            return hasAlert;
        }

        boolean hasChallenge() {
            return challenge != null;
        }

        PinViewChallenge challenge() {
            return challenge;
        }

        @Override
        public void close() {
            if (challenge != null) {
                challenge.close();
            }
        }

        @Override
        public String toString() {
            return "ParsedBuddyMl[isXmlUi=" + isXmlUi
                    + ", hasPage=" + hasPage
                    + ", hasAlert=" + hasAlert
                    + ", hasChallenge=" + hasChallenge() + "]";
        }
    }

    /**
     * Lightweight prefix sniffer mirroring {@link AppleGsaAuthSession#classifyTrustedDeviceBody}
     * prolog skipping to detect {@code <xmlui>} responses without altering
     * {@code TrustedDeviceBodyKind} values.
     */
    static boolean looksLikeXmlUi(byte[] body) {
        if (body == null || body.length == 0) {
            return false;
        }
        int len = body.length;
        int pos = 0;
        if (len >= 3
                && (body[0] & 0xFF) == 0xEF
                && (body[1] & 0xFF) == 0xBB
                && (body[2] & 0xFF) == 0xBF) {
            pos = 3;
        }
        pos = skipAsciiWhitespace(body, pos, len);
        if (pos >= len || body[pos] != '<') {
            return false;
        }
        while (pos < len) {
            pos = skipAsciiWhitespace(body, pos, len);
            if (pos >= len || body[pos] != '<') {
                return false;
            }
            if (startsWithAscii(body, pos, len, "<?")) {
                int end = indexOfAscii2(body, pos + 2, len, '?', '>');
                if (end < 0) {
                    return false;
                }
                pos = end + 2;
            } else if (startsWithAscii(body, pos, len, "<!--")) {
                int end = indexOfAscii3(body, pos + 4, len, '-', '-', '>');
                if (end < 0) {
                    return false;
                }
                pos = end + 3;
            } else if (startsWithAsciiIgnoreCase(body, pos, len, "<!DOCTYPE")) {
                int end = indexOfByte(body, pos + 9, len, (byte) '>');
                int limit = end < 0 ? len : end;
                if (indexOfByte(body, pos + 9, limit, (byte) '[') >= 0) {
                    return false;
                }
                if (end < 0) {
                    return false;
                }
                pos = end + 1;
            } else {
                break;
            }
        }
        if (pos >= len || body[pos] != '<') {
            return false;
        }
        int tagStart = skipAsciiWhitespace(body, pos + 1, len);
        if (startsWithAsciiIgnoreCase(body, tagStart, len, "xmlui")) {
            int after = tagStart + 5;
            if (after < len) {
                byte next = body[after];
                return next == '>' || next == '/' || isAsciiWhitespace(next);
            }
        }
        return false;
    }

    static ParsedBuddyMl parse(byte[] xmlBytes, URI baseUri) throws IOException {
        return parseInternal(xmlBytes, baseUri, null);
    }

    static ParsedBuddyMl parseForTest(
            byte[] xmlBytes, URI baseUri, List<byte[]> allocatedInfoObserver) throws IOException {
        return parseInternal(xmlBytes, baseUri, allocatedInfoObserver);
    }

    static URI resolvePinViewUri(URI baseUri, String rawUrl) throws UnsafePinViewException {
        if (rawUrl == null) {
            throw new UnsafePinViewException("Missing BuddyML pinView URL");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || BridgeCodecSupport.hasControlChar(trimmed)) {
            throw new UnsafePinViewException("Invalid BuddyML pinView URL");
        }
        URI resolved;
        if (trimmed.startsWith("?")) {
            if (baseUri == null || !baseUri.isAbsolute() || baseUri.getRawAuthority() == null) {
                throw new UnsafePinViewException("Missing base URI for relative BuddyML pinView URL");
            }
            if (trimmed.indexOf('#') >= 0) {
                throw new UnsafePinViewException("Fragment is not permitted in BuddyML pinView URL");
            }
            String basePath = baseUri.getRawPath();
            if (basePath == null) {
                basePath = "";
            }
            String combined = baseUri.getScheme() + "://" + baseUri.getRawAuthority() + basePath + trimmed;
            try {
                resolved = URI.create(combined).normalize();
            } catch (IllegalArgumentException bad) {
                throw new UnsafePinViewException("Malformed BuddyML pinView URL", bad);
            }
        } else {
            URI parsed;
            try {
                parsed = URI.create(trimmed);
            } catch (IllegalArgumentException bad) {
                throw new UnsafePinViewException("Malformed BuddyML pinView URL", bad);
            }
            if (parsed.isAbsolute()) {
                resolved = parsed.normalize();
            } else {
                if (baseUri == null || !baseUri.isAbsolute()) {
                    throw new UnsafePinViewException("Missing base URI for relative BuddyML pinView URL");
                }
                try {
                    resolved = baseUri.resolve(parsed).normalize();
                } catch (IllegalArgumentException bad) {
                    throw new UnsafePinViewException("Failed to resolve BuddyML pinView URL", bad);
                }
            }
        }
        if (!AppleGsaHttpClient.isAllowedAppleHttpsUri(resolved)) {
            throw new UnsafePinViewException("Blocked non-allowlisted BuddyML pinView URL");
        }
        return resolved;
    }

    private static ParsedBuddyMl parseInternal(
            byte[] xmlBytes, URI baseUri, List<byte[]> allocatedInfoObserver) throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0 || xmlBytes.length > MAX_BYTES) {
            throw new SyntaxException("Invalid BuddyML size");
        }
        String xml = decodeStrictUtf8(xmlBytes);
        if (!xml.isEmpty() && xml.charAt(0) == '\uFEFF') {
            xml = xml.substring(1);
        }
        Scanner scanner = new Scanner(xml, baseUri, allocatedInfoObserver);
        return scanner.parseDocument();
    }

    private static String decodeStrictUtf8(byte[] bytes) throws SyntaxException {
        try {
            CharBuffer cb = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return cb.toString();
        } catch (CharacterCodingException bad) {
            throw new SyntaxException("Invalid UTF-8 in BuddyML document", bad);
        }
    }

    private record XmlAttr(String name, String value) { }

    private static final class Scanner {
        private final String xml;
        private final int len;
        private final URI baseUri;
        private final List<byte[]> allocatedInfoObserver;
        private int pos;
        private int elementCount;

        Scanner(String xml, URI baseUri, List<byte[]> allocatedInfoObserver) {
            this.xml = xml;
            this.len = xml.length();
            this.baseUri = baseUri;
            this.allocatedInfoObserver = allocatedInfoObserver;
        }

        ParsedBuddyMl parseDocument() throws IOException {
            skipProlog();
            if (pos >= len || xml.charAt(pos) != '<') {
                throw new SyntaxException("Expected XML root start tag");
            }
            if (pos + 1 >= len) {
                throw new SyntaxException("Unterminated XML root start tag");
            }
            char next = xml.charAt(pos + 1);
            if (next == '/' || next == '!' || next == '?') {
                throw new SyntaxException("Expected XML root start tag");
            }

            pos++; // consume '<'
            String rootName = readXmlName();
            if (rootName.isEmpty()) {
                throw new SyntaxException("Empty XML root start tag");
            }
            if (!"xmlui".equalsIgnoreCase(rootName)) {
                return new ParsedBuddyMl(false, false, false, null);
            }

            elementCount = 1;
            boolean rootSelfClosing = parseStartTagAttributes(null);
            if (rootSelfClosing) {
                requireTrailingEof();
                return new ParsedBuddyMl(true, false, false, null);
            }

            LinkedHashMap<String, byte[]> serverInfo = new LinkedHashMap<>();
            LinkedHashMap<String, byte[]> updateInfo = new LinkedHashMap<>();
            boolean transferred = false;
            try {
                ArrayDeque<String> openTags = new ArrayDeque<>();
                openTags.push(rootName);

                boolean hasPage = false;
                boolean hasAlert = false;
                boolean seenPinView = false;
                String pinFieldId = null;
                URI pinSubmitUri = null;
                String pinHttpMethod = null;

                while (pos < len && !openTags.isEmpty()) {
                    int lt = xml.indexOf('<', pos);
                    if (lt < 0) {
                        throw new SyntaxException("Unclosed XML element in BuddyML");
                    }
                    pos = lt;
                    if (xml.startsWith("<!--", pos)) {
                        int end = xml.indexOf("-->", pos + 4);
                        if (end < 0) {
                            throw new SyntaxException("Unterminated XML comment");
                        }
                        pos = end + 3;
                    } else if (xml.startsWith("<?", pos)) {
                        int end = xml.indexOf("?>", pos + 2);
                        if (end < 0) {
                            throw new SyntaxException("Unterminated XML processing instruction");
                        }
                        pos = end + 2;
                    } else if (xml.startsWith("<![CDATA[", pos)) {
                        int end = xml.indexOf("]]>", pos + 9);
                        if (end < 0) {
                            throw new SyntaxException("Unterminated CDATA section");
                        }
                        pos = end + 3;
                    } else if (startsWithIgnoreCase("<!DOCTYPE")) {
                        skipDoctypeOrRejectDtd();
                        throw new SyntaxException("Unexpected DOCTYPE inside BuddyML body");
                    } else if (xml.startsWith("</", pos)) {
                        pos += 2;
                        String closeName = readXmlName();
                        if (closeName.isEmpty()) {
                            throw new SyntaxException("Empty XML closing tag");
                        }
                        skipWhitespace();
                        if (pos >= len || xml.charAt(pos) != '>') {
                            throw new SyntaxException("Unterminated XML closing tag");
                        }
                        pos++;
                        String expected = openTags.pop();
                        if (!expected.equalsIgnoreCase(closeName)) {
                            throw new SyntaxException("Mismatched closing tag in BuddyML");
                        }
                    } else if (pos + 1 < len && xml.charAt(pos + 1) == '!') {
                        throw new SyntaxException("Unsupported XML declaration inside BuddyML");
                    } else {
                        pos++; // consume '<'
                        String tagName = readXmlName();
                        if (tagName.isEmpty()) {
                            throw new SyntaxException("Empty XML start tag");
                        }
                        if (++elementCount > MAX_ELEMENTS) {
                            throw new SyntaxException("BuddyML element limit exceeded");
                        }
                        if (openTags.size() + 1 > MAX_DEPTH) {
                            throw new SyntaxException("BuddyML nesting depth exceeded");
                        }

                        boolean isPinView = "pinview".equalsIgnoreCase(tagName);
                        boolean isServerInfo = "serverinfo".equalsIgnoreCase(tagName);
                        boolean isUpdateInfo = "updateinfo".equalsIgnoreCase(tagName);
                        List<XmlAttr> collectedAttrs = (isPinView && !seenPinView) || isServerInfo || isUpdateInfo
                                ? new ArrayList<>()
                                : null;

                        boolean selfClosing = parseStartTagAttributes(collectedAttrs);

                        if ("page".equalsIgnoreCase(tagName)) {
                            hasPage = true;
                        } else if ("alert".equalsIgnoreCase(tagName)) {
                            hasAlert = true;
                        } else if (isPinView && !seenPinView) {
                            seenPinView = true;
                            String rawId = null;
                            String rawUrl = null;
                            String rawMethod = null;
                            boolean seenIdAttr = false;
                            boolean seenUrlAttr = false;
                            boolean seenMethodAttr = false;
                            for (int i = 0; i < collectedAttrs.size(); i++) {
                                XmlAttr attr = collectedAttrs.get(i);
                                if ("id".equals(attr.name())) {
                                    if (seenIdAttr) {
                                        throw new SyntaxException("Duplicate id attribute on pinView");
                                    }
                                    seenIdAttr = true;
                                    rawId = attr.value();
                                } else if ("url".equals(attr.name())) {
                                    if (seenUrlAttr) {
                                        throw new SyntaxException("Duplicate url attribute on pinView");
                                    }
                                    seenUrlAttr = true;
                                    rawUrl = attr.value();
                                } else if ("httpMethod".equals(attr.name())) {
                                    if (seenMethodAttr) {
                                        throw new SyntaxException("Duplicate httpMethod attribute on pinView");
                                    }
                                    seenMethodAttr = true;
                                    rawMethod = attr.value();
                                }
                            }
                            String trimmedId = rawId == null ? "" : rawId.trim();
                            String trimmedUrl = rawUrl == null ? "" : rawUrl.trim();
                            if (!trimmedId.isEmpty()
                                    && !"serverInfo".equals(trimmedId)
                                    && !trimmedUrl.isEmpty()) {
                                String method;
                                if (rawMethod == null || rawMethod.trim().isEmpty()) {
                                    method = "POST";
                                } else {
                                    method = rawMethod.trim().toUpperCase(Locale.ROOT);
                                    if (!"POST".equals(method) && !"PUT".equals(method)) {
                                        throw new UnsafePinViewException(
                                                "Disallowed BuddyML pinView httpMethod");
                                    }
                                }
                                URI resolved = resolvePinViewUri(baseUri, trimmedUrl);
                                pinFieldId = trimmedId;
                                pinSubmitUri = resolved;
                                pinHttpMethod = method;
                            }
                        } else if (isServerInfo) {
                            mergeInfoAttributes(collectedAttrs, serverInfo);
                        } else if (isUpdateInfo) {
                            mergeInfoAttributes(collectedAttrs, updateInfo);
                        }

                        if (!selfClosing) {
                            openTags.push(tagName);
                        }
                    }
                }

                if (!openTags.isEmpty()) {
                    throw new SyntaxException("Unclosed XML element in BuddyML");
                }
                requireTrailingEof();

                PinViewChallenge challenge = null;
                if (pinFieldId != null && pinSubmitUri != null) {
                    challenge = new PinViewChallenge(
                            pinFieldId, pinSubmitUri, pinHttpMethod, serverInfo, updateInfo);
                    transferred = true;
                }
                return new ParsedBuddyMl(true, hasPage, hasAlert, challenge);
            } finally {
                if (!transferred) {
                    wipeByteMap(serverInfo);
                    wipeByteMap(updateInfo);
                }
            }
        }

        private void mergeInfoAttributes(
                List<XmlAttr> attrs, Map<String, byte[]> targetMap) throws SyntaxException {
            for (int i = 0; i < attrs.size(); i++) {
                XmlAttr attr = attrs.get(i);
                String name = attr.name();
                if ("xmlns".equals(name) || name.startsWith("xmlns:")) {
                    continue;
                }
                if (!targetMap.containsKey(name) && targetMap.size() >= MAX_INFO_ENTRIES) {
                    throw new SyntaxException("BuddyML info entry limit exceeded");
                }
                byte[] valBytes = attr.value().getBytes(StandardCharsets.UTF_8);
                if (allocatedInfoObserver != null) {
                    allocatedInfoObserver.add(valBytes);
                }
                byte[] prev = targetMap.put(name, valBytes);
                if (prev != null) {
                    BridgeCodecSupport.wipe(prev);
                }
            }
        }

        private void skipProlog() throws IOException {
            while (true) {
                skipWhitespace();
                if (pos >= len) {
                    throw new SyntaxException("Unexpected EOF in BuddyML");
                }
                if (xml.startsWith("<?", pos)) {
                    int end = xml.indexOf("?>", pos + 2);
                    if (end < 0) {
                        throw new SyntaxException("Unterminated XML processing instruction");
                    }
                    pos = end + 2;
                } else if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) {
                        throw new SyntaxException("Unterminated XML comment");
                    }
                    pos = end + 3;
                } else if (startsWithIgnoreCase("<!DOCTYPE")) {
                    skipDoctypeOrRejectDtd();
                } else {
                    return;
                }
            }
        }

        private void skipDoctypeOrRejectDtd() throws IOException {
            int i = pos + 9;
            char quote = 0;
            while (i < len) {
                char c = xml.charAt(i);
                if (quote == 0) {
                    if (c == '"' || c == '\'') {
                        quote = c;
                    } else if (c == '[') {
                        throw new UnsafePinViewException("Internal DTD subset is not permitted");
                    } else if (c == '>') {
                        pos = i + 1;
                        return;
                    }
                } else if (c == quote) {
                    quote = 0;
                }
                i++;
            }
            throw new SyntaxException("Unterminated DOCTYPE");
        }

        private void requireTrailingEof() throws SyntaxException {
            while (true) {
                skipWhitespace();
                if (pos >= len) {
                    return;
                }
                if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) {
                        throw new SyntaxException("Unterminated XML comment");
                    }
                    pos = end + 3;
                } else if (xml.startsWith("<?", pos)) {
                    int end = xml.indexOf("?>", pos + 2);
                    if (end < 0) {
                        throw new SyntaxException("Unterminated XML processing instruction");
                    }
                    pos = end + 2;
                } else {
                    throw new SyntaxException("Unexpected trailing content after </xmlui>");
                }
            }
        }

        /**
         * Parses attributes of a start tag immediately after its element name using explicit
         * single/double quote tracking so {@code <}, {@code >}, and quotes inside attribute values
         * are handled safely. Returns {@code true} if the tag is self-closing ({@code />}).
         */
        private boolean parseStartTagAttributes(List<XmlAttr> outAttrs) throws SyntaxException {
            int attrCount = 0;
            while (true) {
                int beforeWs = pos;
                skipWhitespace();
                boolean sawSpace = pos > beforeWs;
                if (pos >= len) {
                    throw new SyntaxException("Unterminated XML start tag");
                }
                char c = xml.charAt(pos);
                if (c == '>') {
                    pos++;
                    return false;
                }
                if (c == '/') {
                    if (pos + 1 >= len || xml.charAt(pos + 1) != '>') {
                        throw new SyntaxException("Malformed self-closing XML tag");
                    }
                    pos += 2;
                    return true;
                }
                if (!sawSpace) {
                    throw new SyntaxException("Missing whitespace before XML attribute");
                }
                if (++attrCount > MAX_ATTRS_PER_ELEMENT) {
                    throw new SyntaxException("Too many attributes on XML element");
                }
                String attrName = readXmlName();
                if (attrName.isEmpty()) {
                    throw new SyntaxException("Invalid XML attribute name");
                }
                if (attrName.length() > MAX_ATTR_NAME_LEN) {
                    throw new SyntaxException("XML attribute name exceeds maximum length");
                }
                skipWhitespace();
                if (pos >= len || xml.charAt(pos) != '=') {
                    throw new SyntaxException("Expected '=' after XML attribute name");
                }
                pos++;
                skipWhitespace();
                if (pos >= len) {
                    throw new SyntaxException("Missing XML attribute value");
                }
                char quote = xml.charAt(pos);
                if (quote != '"' && quote != '\'') {
                    throw new SyntaxException("XML attribute value must be quoted");
                }
                pos++;
                int valStart = pos;
                while (pos < len && xml.charAt(pos) != quote) {
                    pos++;
                }
                if (pos >= len) {
                    throw new SyntaxException("Unterminated XML attribute value");
                }
                int valEnd = pos;
                pos++; // consume closing quote
                String decoded = decodeXmlAttributeValue(xml, valStart, valEnd);
                if (outAttrs != null) {
                    outAttrs.add(new XmlAttr(attrName, decoded));
                }
            }
        }

        private String readXmlName() {
            if (pos >= len || !isXmlNameStartChar(xml.charAt(pos))) {
                return "";
            }
            int start = pos;
            pos++;
            while (pos < len && isXmlNameChar(xml.charAt(pos))) {
                pos++;
            }
            return xml.substring(start, pos);
        }

        private void skipWhitespace() {
            while (pos < len && isAsciiWhitespace(xml.charAt(pos))) {
                pos++;
            }
        }

        private boolean startsWithIgnoreCase(String ascii) {
            int n = ascii.length();
            if (pos + n > len) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                char a = xml.charAt(pos + i);
                char b = ascii.charAt(i);
                if (a >= 'a' && a <= 'z') {
                    a = (char) (a - ('a' - 'A'));
                }
                if (b >= 'a' && b <= 'z') {
                    b = (char) (b - ('a' - 'A'));
                }
                if (a != b) {
                    return false;
                }
            }
            return true;
        }
    }

    private static String decodeXmlAttributeValue(String xml, int start, int end)
            throws SyntaxException {
        StringBuilder sb = new StringBuilder(Math.min(end - start, 256));
        int utf8Bytes = 0;
        int i = start;
        while (i < end) {
            char c = xml.charAt(i);
            int cp;
            if (c == '&') {
                int semi = xml.indexOf(';', i + 1);
                if (semi < 0 || semi >= end) {
                    throw new SyntaxException("Unterminated XML entity reference");
                }
                int entStart = i + 1;
                int entLen = semi - entStart;
                if (entLen <= 0 || entLen > 12) {
                    throw new SyntaxException("Invalid XML entity reference");
                }
                if (xml.charAt(entStart) == '#') {
                    cp = parseNumericCharRef(xml, entStart + 1, semi);
                } else {
                    cp = parseNamedEntity(xml, entStart, semi);
                }
                i = semi + 1;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= end || !Character.isLowSurrogate(xml.charAt(i + 1))) {
                    throw new SyntaxException("Lone high surrogate in XML attribute value");
                }
                cp = Character.toCodePoint(c, xml.charAt(i + 1));
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                throw new SyntaxException("Lone low surrogate in XML attribute value");
            } else {
                cp = c;
                i++;
            }
            if (!isValidXml10CodePoint(cp)) {
                throw new SyntaxException("Illegal XML 1.0 character in attribute value");
            }
            utf8Bytes += utf8EncodedLength(cp);
            if (utf8Bytes > MAX_ATTR_VALUE_BYTES) {
                throw new SyntaxException("XML attribute value exceeds maximum byte size");
            }
            sb.appendCodePoint(cp);
        }
        return sb.toString();
    }

    private static int parseNumericCharRef(String xml, int start, int end) throws SyntaxException {
        if (start >= end) {
            throw new SyntaxException("Empty numeric character reference");
        }
        char first = xml.charAt(start);
        if (first == 'x' || first == 'X') {
            int p = start + 1;
            if (p >= end) {
                throw new SyntaxException("Empty hex character reference");
            }
            int val = 0;
            for (int k = p; k < end; k++) {
                int d = hexDigit(xml.charAt(k));
                if (d < 0) {
                    throw new SyntaxException("Invalid hex character reference");
                }
                val = (val << 4) | d;
                if (val > 0x10FFFF) {
                    throw new SyntaxException("Character reference out of Unicode range");
                }
            }
            return val;
        }
        int val = 0;
        for (int k = start; k < end; k++) {
            char ch = xml.charAt(k);
            if (ch < '0' || ch > '9') {
                throw new SyntaxException("Invalid decimal character reference");
            }
            val = val * 10 + (ch - '0');
            if (val > 0x10FFFF) {
                throw new SyntaxException("Character reference out of Unicode range");
            }
        }
        return val;
    }

    private static int parseNamedEntity(String xml, int start, int end) throws SyntaxException {
        int len = end - start;
        if (len == 2) {
            if (xml.charAt(start) == 'l' && xml.charAt(start + 1) == 't') {
                return '<';
            }
            if (xml.charAt(start) == 'g' && xml.charAt(start + 1) == 't') {
                return '>';
            }
        } else if (len == 3) {
            if (xml.charAt(start) == 'a'
                    && xml.charAt(start + 1) == 'm'
                    && xml.charAt(start + 2) == 'p') {
                return '&';
            }
        } else if (len == 4) {
            if (xml.charAt(start) == 'q'
                    && xml.charAt(start + 1) == 'u'
                    && xml.charAt(start + 2) == 'o'
                    && xml.charAt(start + 3) == 't') {
                return '"';
            }
            if (xml.charAt(start) == 'a'
                    && xml.charAt(start + 1) == 'p'
                    && xml.charAt(start + 2) == 'o'
                    && xml.charAt(start + 3) == 's') {
                return '\'';
            }
        }
        throw new SyntaxException("Unsupported XML entity reference");
    }

    private static int hexDigit(char c) {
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

    private static boolean isValidXml10CodePoint(int cp) {
        return cp == 0x09
                || cp == 0x0A
                || cp == 0x0D
                || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD)
                || (cp >= 0x10000 && cp <= 0x10FFFF);
    }

    private static int utf8EncodedLength(int cp) {
        if (cp < 0x80) {
            return 1;
        }
        if (cp < 0x800) {
            return 2;
        }
        if (cp <= 0xFFFF) {
            return 3;
        }
        return 4;
    }

    private static boolean isXmlNameStartChar(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || c == '_'
                || c == ':'
                || (c >= 0xC0 && c <= 0xD6)
                || (c >= 0xD8 && c <= 0xF6)
                || (c >= 0xF8 && c <= 0x2FF)
                || (c >= 0x370 && c <= 0x37D)
                || (c >= 0x37F && c <= 0x1FFF)
                || (c >= 0x200C && c <= 0x200D)
                || (c >= 0x2070 && c <= 0x218F)
                || (c >= 0x2C00 && c <= 0x2FEF)
                || (c >= 0x3001 && c <= 0xD7FF)
                || (c >= 0xF900 && c <= 0xFDCF)
                || (c >= 0xFDF0 && c <= 0xFFFD);
    }

    private static boolean isXmlNameChar(char c) {
        return isXmlNameStartChar(c)
                || (c >= '0' && c <= '9')
                || c == '-'
                || c == '.'
                || c == 0xB7
                || (c >= 0x0300 && c <= 0x036F)
                || (c >= 0x203F && c <= 0x2040);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isAsciiWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n';
    }

    private static int skipAsciiWhitespace(byte[] bytes, int pos, int len) {
        while (pos < len && isAsciiWhitespace(bytes[pos])) {
            pos++;
        }
        return pos;
    }

    private static boolean startsWithAscii(byte[] bytes, int pos, int len, String ascii) {
        int n = ascii.length();
        if (pos + n > len) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (bytes[pos + i] != (byte) ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithAsciiIgnoreCase(byte[] bytes, int pos, int len, String ascii) {
        int n = ascii.length();
        if (pos + n > len) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            int b = bytes[pos + i] & 0xFF;
            int expected = ascii.charAt(i);
            if (b >= 'a' && b <= 'z') {
                b -= ('a' - 'A');
            }
            if (expected >= 'a' && expected <= 'z') {
                expected -= ('a' - 'A');
            }
            if (b != expected) {
                return false;
            }
        }
        return true;
    }

    private static int indexOfByte(byte[] bytes, int from, int to, byte target) {
        for (int i = from; i < to; i++) {
            if (bytes[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfAscii2(byte[] bytes, int from, int to, char c0, char c1) {
        for (int i = from; i + 1 < to; i++) {
            if (bytes[i] == (byte) c0 && bytes[i + 1] == (byte) c1) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfAscii3(byte[] bytes, int from, int to, char c0, char c1, char c2) {
        for (int i = from; i + 2 < to; i++) {
            if (bytes[i] == (byte) c0 && bytes[i + 1] == (byte) c1 && bytes[i + 2] == (byte) c2) {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, byte[]> deepCopyByteMap(Map<String, byte[]> source) {
        LinkedHashMap<String, byte[]> copy = new LinkedHashMap<>();
        boolean ok = false;
        try {
            for (Map.Entry<String, byte[]> entry : source.entrySet()) {
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            ok = true;
            return copy;
        } finally {
            if (!ok) {
                wipeByteMap(copy);
            }
        }
    }

    static void wipeByteMap(Map<String, byte[]> map) {
        if (map == null) {
            return;
        }
        for (byte[] v : map.values()) {
            BridgeCodecSupport.wipe(v);
        }
        map.clear();
    }
}
