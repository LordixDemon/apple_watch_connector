package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-DOM bounded XML Plist 1.0 parser/encoder and unified XML/binary plist decoder with strict
 * size, depth, and node ceilings, zero XXE surface (accepts external {@code <!DOCTYPE plist>} while
 * rejecting internal DTD subsets), and DAG-safe graph wiping. Strictly Android API 33 compatible.
 */
final class BoundedXmlPlistParser {
    private static final int HARD_MAX_BYTES = 8 * 1024 * 1024;
    private static final int HARD_MAX_NODES = 65_536;
    private static final int MAX_DATE_LENGTH = 64;

    private static final byte[] BPLIST_MAGIC =
            "bplist00".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] XML_PROLOG = (
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                    + "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                    + "<plist version=\"1.0\">\n").getBytes(StandardCharsets.US_ASCII);
    private static final byte[] XML_EPILOG =
            "\n</plist>\n".getBytes(StandardCharsets.US_ASCII);

    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile(
            "&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|lt|gt|quot|apos|amp);");

    /**
     * Validated ISO-8601 ASCII timestamp emitted as an XML {@code <date>} element.
     */
    record PlistDate(String iso8601) {
        PlistDate {
            if (iso8601 == null || iso8601.isEmpty() || iso8601.length() > MAX_DATE_LENGTH) {
                throw new IllegalArgumentException("Invalid plist date length");
            }
            for (int i = 0; i < iso8601.length(); i++) {
                char c = iso8601.charAt(i);
                boolean ok = (c >= '0' && c <= '9')
                        || c == 'T'
                        || c == ':'
                        || c == '-'
                        || c == '.'
                        || c == '+'
                        || c == 'Z';
                if (!ok) {
                    throw new IllegalArgumentException("Invalid character in plist date");
                }
            }
        }
    }

    /**
     * Growable bounded byte buffer that unconditionally zeroes every superseded backing array on
     * resize and wipes its active backing array on overflow, error, or close.
     */
    static final class WipeableByteBuffer implements AutoCloseable {
        private final int maxBytes;
        private byte[] buf;
        private int count;

        WipeableByteBuffer(int initialCapacity, int maxBytes) throws IOException {
            if (maxBytes <= 0 || maxBytes > HARD_MAX_BYTES) {
                throw new IOException("Invalid wipeable buffer bound");
            }
            this.maxBytes = maxBytes;
            int cap = Math.max(64, Math.min(initialCapacity, maxBytes));
            this.buf = new byte[cap];
        }

        int size() {
            return count;
        }

        void write(int b) throws IOException {
            ensureCapacity(1);
            buf[count++] = (byte) b;
        }

        void write(byte[] src) throws IOException {
            write(src, 0, src.length);
        }

        void write(byte[] src, int off, int len) throws IOException {
            if (len < 0 || off < 0 || off > src.length - len) {
                wipe();
                throw new IOException("Invalid byte write range");
            }
            if (len == 0) {
                return;
            }
            ensureCapacity(len);
            System.arraycopy(src, off, buf, count, len);
            count += len;
        }

        void writeAscii(String ascii) throws IOException {
            int len = ascii.length();
            ensureCapacity(len);
            for (int i = 0; i < len; i++) {
                buf[count++] = (byte) ascii.charAt(i);
            }
        }

        byte[] toExactByteArrayAndWipe() {
            byte[] out = new byte[count];
            System.arraycopy(buf, 0, out, 0, count);
            wipe();
            return out;
        }

        void wipe() {
            Arrays.fill(buf, (byte) 0);
            count = 0;
        }

        @Override
        public void close() {
            wipe();
        }

        private void ensureCapacity(int additional) throws IOException {
            if (additional < 0 || count > maxBytes - additional) {
                wipe();
                throw new IOException("Buffer exceeds maximum byte limit");
            }
            int needed = count + additional;
            if (needed <= buf.length) {
                return;
            }
            long doubled = (long) buf.length * 2L;
            int nextCap = (int) Math.min((long) maxBytes, Math.max((long) needed, doubled));
            byte[] next = new byte[nextCap];
            System.arraycopy(buf, 0, next, 0, count);
            Arrays.fill(buf, (byte) 0);
            buf = next;
        }
    }

    private BoundedXmlPlistParser() {
    }

    static Object parseXmlPlist(byte[] xmlBytes, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        return parseXmlPlistInternal(xmlBytes, maxBytes, maxDepth, maxNodes, false, null);
    }

    /**
     * Decodes either a binary plist ({@code bplist00}) or an XML plist 1.0 under strict size,
     * DAG height, and node bounds.
     */
    static Object parseXmlOrBinaryPlist(byte[] bytes, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        return parseXmlOrBinaryPlistInternal(bytes, maxBytes, maxDepth, maxNodes, false, null);
    }

    /**
     * Decodes a binary plist ({@code bplist00}), an XML plist 1.0 ({@code <plist>...</plist>}),
     * or a bare XML {@code <dict>...</dict>} fragment (as returned inside Apple GSA decrypted
     * {@code spd} and {@code apptokens} {@code et} payloads) under strict size, depth, and node
     * bounds.
     */
    static Object parseXmlOrBinaryPlistOrBareDict(byte[] bytes, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        return parseXmlOrBinaryPlistInternal(bytes, maxBytes, maxDepth, maxNodes, true, null);
    }

    static Object parseXmlOrBinaryPlistOrBareDictForTest(
            byte[] bytes, int maxBytes, int maxDepth, int maxNodes, List<byte[]> allocatedDataOut)
            throws IOException {
        return parseXmlOrBinaryPlistInternal(bytes, maxBytes, maxDepth, maxNodes, true, allocatedDataOut);
    }

    private static Object parseXmlOrBinaryPlistInternal(
            byte[] bytes,
            int maxBytes,
            int maxDepth,
            int maxNodes,
            boolean allowBareDict,
            List<byte[]> allocatedDataObserver) throws IOException {
        validateBounds(maxBytes, maxDepth, maxNodes);
        if (bytes == null || bytes.length == 0 || bytes.length > maxBytes) {
            throw new IOException("Invalid plist size");
        }
        if (hasBinaryPlistHeader(bytes)) {
            return parseBinaryPlistBounded(bytes, maxBytes, maxDepth, maxNodes);
        }
        return parseXmlPlistInternal(bytes, maxBytes, maxDepth, maxNodes, allowBareDict, allocatedDataObserver);
    }

    private static Object parseBinaryPlistBounded(byte[] bytes, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        Object decoded;
        try {
            decoded = AppleBinaryPropertyList.decodeBounded(bytes, maxBytes, maxNodes, true);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid binary plist", invalid);
        }
        boolean ok = false;
        try {
            int height = computeDagHeight(decoded);
            if (height > maxDepth) {
                throw new IOException("Binary plist nesting limit exceeded");
            }
            ok = true;
            return decoded;
        } finally {
            if (!ok) {
                wipeDecodedGraph(decoded);
            }
        }
    }

    private static Object parseXmlPlistInternal(
            byte[] xmlBytes,
            int maxBytes,
            int maxDepth,
            int maxNodes,
            boolean allowBareDict,
            List<byte[]> allocatedDataObserver) throws IOException {
        validateBounds(maxBytes, maxDepth, maxNodes);
        if (xmlBytes == null || xmlBytes.length == 0 || xmlBytes.length > maxBytes) {
            throw new IOException("Invalid XML plist size");
        }
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        if (!xml.isEmpty() && xml.charAt(0) == '\uFEFF') {
            xml = xml.substring(1);
        }
        XmlPlistCursor cursor = new XmlPlistCursor(xml, maxDepth, maxNodes, allocatedDataObserver);
        boolean ok = false;
        try {
            cursor.skipProlog();
            XmlTag rootTag = cursor.readStartTag();
            Object value;
            if ("plist".equals(rootTag.name()) && !rootTag.selfClosing()) {
                value = cursor.readValue(0);
                cursor.readEndTag("plist");
                cursor.requireTrailingEof("</plist>");
            } else if (allowBareDict && "dict".equals(rootTag.name())) {
                value = cursor.readDictValue(0, rootTag.selfClosing());
                cursor.requireTrailingEof("</dict>");
            } else {
                throw new IOException(allowBareDict
                        ? "Expected non-empty <plist> or <dict> root element"
                        : "Expected non-empty <plist> root element");
            }
            ok = true;
            return value;
        } finally {
            if (!ok) {
                cursor.wipeAllocatedData();
            }
        }
    }

    /**
     * Encodes an Apple XML Plist 1.0 document under strict byte, depth, and node bounds using a
     * wipeable backing buffer so intermediate copies of secret {@code <data>} payloads are zeroed.
     */
    static byte[] encodeXmlPlist(Object root, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        validateBounds(maxBytes, maxDepth, maxNodes);
        if (root == null) {
            throw new IOException("Null plist root is not supported");
        }
        try (WipeableByteBuffer out = new WipeableByteBuffer(Math.min(maxBytes, 4096), maxBytes)) {
            XmlPlistEncoder encoder = new XmlPlistEncoder(out, maxDepth, maxNodes);
            out.write(XML_PROLOG);
            encoder.writeValue(root, 0);
            out.write(XML_EPILOG);
            return out.toExactByteArrayAndWipe();
        }
    }

    /**
     * DAG-safe O(V + E) recursive wiper for decoded plist graphs ({@link Map}, {@link List},
     * {@code byte[]}). Uses {@link IdentityHashMap} so shared-node {@code bplist00} DAGs never
     * trigger exponential traversal.
     */
    static void wipeDecodedGraph(Object root) {
        if (root == null) {
            return;
        }
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        ArrayDeque<Object> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            Object cur = stack.pop();
            if (cur instanceof byte[] bytes) {
                Arrays.fill(bytes, (byte) 0);
            } else if (cur instanceof Map<?, ?> map) {
                if (visited.put(map, Boolean.TRUE) == null) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() != null) {
                            stack.push(entry.getKey());
                        }
                        if (entry.getValue() != null) {
                            stack.push(entry.getValue());
                        }
                    }
                }
            } else if (cur instanceof List<?> list) {
                if (visited.put(list, Boolean.TRUE) == null) {
                    for (int i = 0; i < list.size(); i++) {
                        Object item = list.get(i);
                        if (item != null) {
                            stack.push(item);
                        }
                    }
                }
            }
        }
    }

    private static void validateBounds(int maxBytes, int maxDepth, int maxNodes) throws IOException {
        if (maxBytes <= 0 || maxBytes > HARD_MAX_BYTES
                || maxDepth < 0
                || maxNodes < 1 || maxNodes > HARD_MAX_NODES) {
            throw new IOException("Invalid plist bounds");
        }
    }

    private static boolean hasBinaryPlistHeader(byte[] bytes) {
        if (bytes.length < BPLIST_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < BPLIST_MAGIC.length; i++) {
            if (bytes[i] != BPLIST_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * O(V + E) post-order DAG height calculation: scalars and empty collections have height 0;
     * non-empty collections have height {@code 1 + max(childHeight)}.
     */
    private static int computeDagHeight(Object root) throws IOException {
        if (root == null || (!(root instanceof Map<?, ?>) && !(root instanceof List<?>))) {
            return 0;
        }
        IdentityHashMap<Object, Integer> heightMemo = new IdentityHashMap<>();
        IdentityHashMap<Object, Boolean> expanded = new IdentityHashMap<>();
        ArrayDeque<Object> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            Object cur = stack.peek();
            if (heightMemo.containsKey(cur)) {
                stack.pop();
                continue;
            }
            if (!(cur instanceof Map<?, ?>) && !(cur instanceof List<?>)) {
                heightMemo.put(cur, Integer.valueOf(0));
                stack.pop();
                continue;
            }
            if (expanded.put(cur, Boolean.TRUE) == null) {
                if (cur instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        Object k = entry.getKey();
                        if (k != null && !heightMemo.containsKey(k)) {
                            if (expanded.containsKey(k)) {
                                throw new IOException("Binary plist contains collection cycle");
                            }
                            stack.push(k);
                        }
                        Object v = entry.getValue();
                        if (v != null && !heightMemo.containsKey(v)) {
                            if (expanded.containsKey(v)) {
                                throw new IOException("Binary plist contains collection cycle");
                            }
                            stack.push(v);
                        }
                    }
                } else if (cur instanceof List<?> list) {
                    for (int i = 0; i < list.size(); i++) {
                        Object item = list.get(i);
                        if (item != null && !heightMemo.containsKey(item)) {
                            if (expanded.containsKey(item)) {
                                throw new IOException("Binary plist contains collection cycle");
                            }
                            stack.push(item);
                        }
                    }
                }
            } else {
                stack.pop();
                int maxChild = -1;
                if (cur instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        Object k = entry.getKey();
                        int kh = k == null ? 0 : heightMemo.getOrDefault(k, Integer.valueOf(0)).intValue();
                        if (kh > maxChild) {
                            maxChild = kh;
                        }
                        Object v = entry.getValue();
                        int vh = v == null ? 0 : heightMemo.getOrDefault(v, Integer.valueOf(0)).intValue();
                        if (vh > maxChild) {
                            maxChild = vh;
                        }
                    }
                } else if (cur instanceof List<?> list) {
                    for (int i = 0; i < list.size(); i++) {
                        Object item = list.get(i);
                        int ih = item == null ? 0 : heightMemo.getOrDefault(item, Integer.valueOf(0)).intValue();
                        if (ih > maxChild) {
                            maxChild = ih;
                        }
                    }
                }
                int h = maxChild < 0 ? 0 : (1 + maxChild);
                heightMemo.put(cur, Integer.valueOf(h));
            }
        }
        return heightMemo.getOrDefault(root, Integer.valueOf(0)).intValue();
    }

    private static final class XmlPlistEncoder {
        private final WipeableByteBuffer out;
        private final int maxDepth;
        private final int maxNodes;
        private final IdentityHashMap<Object, Boolean> active = new IdentityHashMap<>();
        private int nodes;

        XmlPlistEncoder(WipeableByteBuffer out, int maxDepth, int maxNodes) {
            this.out = out;
            this.maxDepth = maxDepth;
            this.maxNodes = maxNodes;
        }

        void writeValue(Object value, int depth) throws IOException {
            if (depth > maxDepth) {
                throw new IOException("XML plist nesting limit exceeded");
            }
            if (++nodes > maxNodes) {
                throw new IOException("XML plist node limit exceeded");
            }
            if (value == null) {
                throw new IOException("Null value is not supported in XML plist");
            }
            if (value instanceof Boolean flag) {
                out.writeAscii(flag.booleanValue() ? "<true/>" : "<false/>");
            } else if (value instanceof String text) {
                out.writeAscii("<string>");
                writeEscapedXmlText(text);
                out.writeAscii("</string>");
            } else if (value instanceof PlistDate date) {
                out.writeAscii("<date>");
                out.writeAscii(date.iso8601());
                out.writeAscii("</date>");
            } else if (value instanceof byte[] data) {
                out.writeAscii("<data>");
                if (data.length > 0) {
                    byte[] encoded = Base64.getEncoder().encode(data);
                    try {
                        out.write(encoded);
                    } finally {
                        Arrays.fill(encoded, (byte) 0);
                    }
                }
                out.writeAscii("</data>");
            } else if (value instanceof Long
                    || value instanceof Integer
                    || value instanceof Short
                    || value instanceof Byte) {
                out.writeAscii("<integer>");
                out.writeAscii(Long.toString(((Number) value).longValue()));
                out.writeAscii("</integer>");
            } else if (value instanceof Double || value instanceof Float) {
                double d = ((Number) value).doubleValue();
                if (!Double.isFinite(d)) {
                    throw new IOException("Non-finite real value in XML plist");
                }
                out.writeAscii("<real>");
                out.writeAscii(Double.toString(d));
                out.writeAscii("</real>");
            } else if (value instanceof Map<?, ?> map) {
                if (active.put(map, Boolean.TRUE) != null) {
                    throw new IOException("XML plist contains collection cycle");
                }
                try {
                    out.writeAscii("<dict>");
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (!(entry.getKey() instanceof String key)) {
                            throw new IOException("XML plist dict key must be a non-null String");
                        }
                        out.writeAscii("<key>");
                        writeEscapedXmlText(key);
                        out.writeAscii("</key>");
                        writeValue(entry.getValue(), depth + 1);
                    }
                    out.writeAscii("</dict>");
                } finally {
                    active.remove(map);
                }
            } else if (value instanceof List<?> list) {
                if (active.put(list, Boolean.TRUE) != null) {
                    throw new IOException("XML plist contains collection cycle");
                }
                try {
                    out.writeAscii("<array>");
                    for (int i = 0; i < list.size(); i++) {
                        writeValue(list.get(i), depth + 1);
                    }
                    out.writeAscii("</array>");
                } finally {
                    active.remove(list);
                }
            } else {
                throw new IOException("Unsupported XML plist value type");
            }
        }

        private void writeEscapedXmlText(String text) throws IOException {
            int len = text.length();
            for (int i = 0; i < len; ) {
                char c = text.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= len || !Character.isLowSurrogate(text.charAt(i + 1))) {
                        throw new IOException("Lone high surrogate in XML plist text");
                    }
                    int cp = Character.toCodePoint(c, text.charAt(i + 1));
                    out.write(0xF0 | (cp >>> 18));
                    out.write(0x80 | ((cp >>> 12) & 0x3F));
                    out.write(0x80 | ((cp >>> 6) & 0x3F));
                    out.write(0x80 | (cp & 0x3F));
                    i += 2;
                    continue;
                }
                if (Character.isLowSurrogate(c)) {
                    throw new IOException("Lone low surrogate in XML plist text");
                }
                if ((c < 0x20 && c != 0x09 && c != 0x0A && c != 0x0D)
                        || c == 0xFFFE
                        || c == 0xFFFF) {
                    throw new IOException("Illegal XML 1.0 character in plist text");
                }
                switch (c) {
                    case '&' -> out.writeAscii("&amp;");
                    case '<' -> out.writeAscii("&lt;");
                    case '>' -> out.writeAscii("&gt;");
                    case '"' -> out.writeAscii("&quot;");
                    case '\'' -> out.writeAscii("&apos;");
                    default -> {
                        if (c < 0x80) {
                            out.write(c);
                        } else if (c < 0x800) {
                            out.write(0xC0 | (c >>> 6));
                            out.write(0x80 | (c & 0x3F));
                        } else {
                            out.write(0xE0 | (c >>> 12));
                            out.write(0x80 | ((c >>> 6) & 0x3F));
                            out.write(0x80 | (c & 0x3F));
                        }
                    }
                }
                i++;
            }
        }
    }

    private record XmlTag(String name, boolean selfClosing) { }

    private static final class XmlPlistCursor {
        private final String xml;
        private final int maxDepth;
        private final int maxNodes;
        private final List<byte[]> allocatedData = new ArrayList<>();
        private final List<byte[]> allocatedDataObserver;
        private int pos;
        private int nodes;

        XmlPlistCursor(String xml, int maxDepth, int maxNodes, List<byte[]> allocatedDataObserver) {
            this.xml = xml;
            this.maxDepth = maxDepth;
            this.maxNodes = maxNodes;
            this.allocatedDataObserver = allocatedDataObserver;
        }

        private void trackAllocatedData(byte[] decoded) {
            allocatedData.add(decoded);
            if (allocatedDataObserver != null) {
                allocatedDataObserver.add(decoded);
            }
        }

        void wipeAllocatedData() {
            for (int i = 0; i < allocatedData.size(); i++) {
                Arrays.fill(allocatedData.get(i), (byte) 0);
            }
            allocatedData.clear();
        }

        void skipProlog() throws IOException {
            while (true) {
                skipWhitespace();
                if (pos >= xml.length()) {
                    throw new IOException("Unexpected EOF in XML plist");
                }
                if (xml.startsWith("<?", pos)) {
                    int end = xml.indexOf("?>", pos + 2);
                    if (end < 0) throw new IOException("Unterminated XML processing instruction");
                    pos = end + 2;
                } else if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) throw new IOException("Unterminated XML comment");
                    pos = end + 3;
                } else if (xml.startsWith("<!DOCTYPE", pos) || xml.startsWith("<!doctype", pos)) {
                    int end = xml.indexOf('>', pos + 9);
                    if (end < 0) throw new IOException("Unterminated DOCTYPE");
                    // Reject internal DTD subset `[...]` outright (zero XXE surface).
                    if (xml.substring(pos + 9, end).indexOf('[') >= 0) {
                        throw new IOException("Internal DTD subset is not permitted");
                    }
                    pos = end + 1;
                } else {
                    return;
                }
            }
        }

        void requireTrailingEof(String closingTag) throws IOException {
            skipWhitespaceAndComments();
            if (pos < xml.length()) {
                throw new IOException("Unexpected trailing content after " + closingTag);
            }
        }

        XmlTag readStartTag() throws IOException {
            skipWhitespaceAndComments();
            if (pos >= xml.length() || xml.charAt(pos) != '<'
                    || (pos + 1 < xml.length() && xml.charAt(pos + 1) == '/')) {
                throw new IOException("Expected XML start tag");
            }
            int end = xml.indexOf('>', pos + 1);
            if (end < 0) {
                throw new IOException("Unterminated XML tag");
            }
            String inside = xml.substring(pos + 1, end).trim();
            boolean selfClosing = inside.endsWith("/");
            if (selfClosing) {
                inside = inside.substring(0, inside.length() - 1).trim();
            }
            int space = indexOfWhitespace(inside);
            String name = space >= 0 ? inside.substring(0, space) : inside;
            if (name.isEmpty()) {
                throw new IOException("Empty XML start tag");
            }
            pos = end + 1;
            return new XmlTag(name, selfClosing);
        }

        boolean tryConsumeEndTag(String tag) throws IOException {
            skipWhitespaceAndComments();
            if (!xml.startsWith("</", pos)) {
                return false;
            }
            int end = xml.indexOf('>', pos + 2);
            if (end < 0) {
                throw new IOException("Unterminated closing tag </" + tag + ">");
            }
            String name = xml.substring(pos + 2, end).trim();
            if (!tag.equals(name)) {
                return false;
            }
            pos = end + 1;
            return true;
        }

        Object readValue(int depth) throws IOException {
            if (depth > maxDepth) {
                throw new IOException("XML plist nesting limit exceeded");
            }
            if (++nodes > maxNodes) {
                throw new IOException("XML plist node limit exceeded");
            }
            XmlTag open = readStartTag();
            String tag = open.name();
            boolean selfClosing = open.selfClosing();

            return switch (tag) {
                case "true" -> {
                    if (!selfClosing) readEndTag("true");
                    yield Boolean.TRUE;
                }
                case "false" -> {
                    if (!selfClosing) readEndTag("false");
                    yield Boolean.FALSE;
                }
                case "string", "date" -> selfClosing ? "" : readScalarTextUntilEndTag(tag);
                case "integer" -> {
                    String num = selfClosing ? "0" : readScalarTextUntilEndTag("integer").trim();
                    try {
                        yield Long.valueOf(num);
                    } catch (NumberFormatException bad) {
                        throw new IOException("Invalid plist integer", bad);
                    }
                }
                case "real" -> {
                    String num = selfClosing ? "0" : readScalarTextUntilEndTag("real").trim();
                    try {
                        double parsed = Double.parseDouble(num);
                        if (!Double.isFinite(parsed)) {
                            throw new IOException("Non-finite plist real");
                        }
                        yield Double.valueOf(parsed);
                    } catch (NumberFormatException bad) {
                        throw new IOException("Invalid plist real", bad);
                    }
                }
                case "data" -> {
                    if (selfClosing) {
                        byte[] empty = new byte[0];
                        trackAllocatedData(empty);
                        yield empty;
                    }
                    String b64 = WHITESPACE_PATTERN.matcher(readScalarTextUntilEndTag("data")).replaceAll("");
                    try {
                        byte[] decoded = Base64.getDecoder().decode(b64);
                        trackAllocatedData(decoded);
                        yield decoded;
                    } catch (IllegalArgumentException bad) {
                        throw new IOException("Invalid plist base64 data", bad);
                    }
                }
                case "dict" -> readDictEntries(depth, selfClosing);
                case "array" -> {
                    List<Object> list = new ArrayList<>();
                    if (!selfClosing) {
                        while (true) {
                            if (tryConsumeEndTag("array")) {
                                break;
                            }
                            list.add(readValue(depth + 1));
                        }
                    }
                    yield list;
                }
                default -> throw new IOException("Unsupported XML plist tag: " + tag);
            };
        }

        Map<String, Object> readDictValue(int depth, boolean selfClosing) throws IOException {
            if (depth > maxDepth) {
                throw new IOException("XML plist nesting limit exceeded");
            }
            if (++nodes > maxNodes) {
                throw new IOException("XML plist node limit exceeded");
            }
            return readDictEntries(depth, selfClosing);
        }

        private Map<String, Object> readDictEntries(int depth, boolean selfClosing) throws IOException {
            Map<String, Object> dict = new LinkedHashMap<>();
            if (!selfClosing) {
                while (true) {
                    if (tryConsumeEndTag("dict")) {
                        break;
                    }
                    XmlTag keyTag = readStartTag();
                    if (!"key".equals(keyTag.name())) {
                        throw new IOException("Expected <key> in plist <dict>, got <" + keyTag.name() + ">");
                    }
                    String key = keyTag.selfClosing() ? "" : readScalarTextUntilEndTag("key");
                    Object val = readValue(depth + 1);
                    dict.put(key, val);
                }
            }
            return dict;
        }

        private String readScalarTextUntilEndTag(String tag) throws IOException {
            StringBuilder out = new StringBuilder();
            while (pos < xml.length()) {
                int lt = xml.indexOf('<', pos);
                if (lt < 0) {
                    throw new IOException("Missing closing tag </" + tag + ">");
                }
                if (lt > pos) {
                    out.append(decodeXmlEntities(xml.substring(pos, lt)));
                    pos = lt;
                }
                if (xml.startsWith("<![CDATA[", pos)) {
                    int cdataEnd = xml.indexOf("]]>", pos + 9);
                    if (cdataEnd < 0) {
                        throw new IOException("Unterminated CDATA section");
                    }
                    out.append(xml, pos + 9, cdataEnd);
                    pos = cdataEnd + 3;
                } else if (xml.startsWith("<!--", pos)) {
                    int commentEnd = xml.indexOf("-->", pos + 4);
                    if (commentEnd < 0) {
                        throw new IOException("Unterminated XML comment");
                    }
                    pos = commentEnd + 3;
                } else if (xml.startsWith("</", pos)) {
                    int end = xml.indexOf('>', pos + 2);
                    if (end < 0) {
                        throw new IOException("Unterminated closing tag </" + tag + ">");
                    }
                    String closeName = xml.substring(pos + 2, end).trim();
                    if (!tag.equals(closeName)) {
                        throw new IOException("Mismatched closing tag </" + closeName + "> for <" + tag + ">");
                    }
                    pos = end + 1;
                    return out.toString();
                } else {
                    throw new IOException("Unexpected nested tag inside <" + tag + ">");
                }
            }
            throw new IOException("Missing closing tag </" + tag + ">");
        }

        private void readEndTag(String tag) throws IOException {
            if (!tryConsumeEndTag(tag)) {
                throw new IOException("Expected closing tag </" + tag + ">");
            }
        }

        private void skipWhitespaceAndComments() throws IOException {
            while (true) {
                skipWhitespace();
                if (xml.startsWith("<!--", pos)) {
                    int end = xml.indexOf("-->", pos + 4);
                    if (end < 0) throw new IOException("Unterminated XML comment");
                    pos = end + 3;
                } else {
                    return;
                }
            }
        }

        private void skipWhitespace() {
            while (pos < xml.length() && Character.isWhitespace(xml.charAt(pos))) {
                pos++;
            }
        }

        private static int indexOfWhitespace(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (Character.isWhitespace(text.charAt(i))) {
                    return i;
                }
            }
            return -1;
        }

        private static String decodeXmlEntities(String raw) {
            if (raw.indexOf('&') < 0) {
                return raw;
            }
            Matcher m = XML_ENTITY_PATTERN.matcher(raw);
            StringBuffer sb = new StringBuffer(raw.length());
            while (m.find()) {
                String token = m.group(1);
                String replacement;
                if (token.startsWith("#x") || token.startsWith("#X")) {
                    int cp = Integer.parseInt(token.substring(2), 16);
                    replacement = Character.isValidCodePoint(cp) && cp != 0 ? new String(Character.toChars(cp)) : "";
                } else if (token.startsWith("#")) {
                    int cp = Integer.parseInt(token.substring(1), 10);
                    replacement = Character.isValidCodePoint(cp) && cp != 0 ? new String(Character.toChars(cp)) : "";
                } else {
                    replacement = switch (token) {
                        case "lt" -> "<";
                        case "gt" -> ">";
                        case "quot" -> "\"";
                        case "apos" -> "'";
                        case "amp" -> "&";
                        default -> m.group(0);
                    };
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(sb);
            return sb.toString();
        }
    }
}
