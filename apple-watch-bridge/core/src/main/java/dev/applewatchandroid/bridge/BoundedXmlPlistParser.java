package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-DOM bounded XML Plist 1.0 parser with strict size, depth, and node ceilings and zero
 * XXE surface (accepts external {@code <!DOCTYPE plist>} while rejecting internal DTD subsets).
 * Strictly Android API 33 compatible.
 */
final class BoundedXmlPlistParser {
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile(
            "&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|lt|gt|quot|apos|amp);");

    private BoundedXmlPlistParser() {
    }

    static Object parseXmlPlist(byte[] xmlBytes, int maxBytes, int maxDepth, int maxNodes)
            throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0 || xmlBytes.length > maxBytes) {
            throw new IOException("Invalid XML plist size");
        }
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        if (!xml.isEmpty() && xml.charAt(0) == '\uFEFF') {
            xml = xml.substring(1);
        }
        XmlPlistCursor cursor = new XmlPlistCursor(xml, maxDepth, maxNodes);
        cursor.skipProlog();
        XmlTag rootTag = cursor.readStartTag();
        if (!"plist".equals(rootTag.name()) || rootTag.selfClosing()) {
            throw new IOException("Expected non-empty <plist> root element");
        }
        Object value = cursor.readValue(0);
        cursor.readEndTag("plist");
        return value;
    }

    private record XmlTag(String name, boolean selfClosing) { }

    private static final class XmlPlistCursor {
        private final String xml;
        private final int maxDepth;
        private final int maxNodes;
        private int pos;
        private int nodes;

        XmlPlistCursor(String xml, int maxDepth, int maxNodes) {
            this.xml = xml;
            this.maxDepth = maxDepth;
            this.maxNodes = maxNodes;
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
                        yield new byte[0];
                    }
                    String b64 = WHITESPACE_PATTERN.matcher(readScalarTextUntilEndTag("data")).replaceAll("");
                    try {
                        yield Base64.getDecoder().decode(b64);
                    } catch (IllegalArgumentException bad) {
                        throw new IOException("Invalid plist base64 data", bad);
                    }
                }
                case "dict" -> {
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
                    yield dict;
                }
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
