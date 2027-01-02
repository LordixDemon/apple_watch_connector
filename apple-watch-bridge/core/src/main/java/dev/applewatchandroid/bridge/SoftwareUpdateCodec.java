package dev.applewatchandroid.bridge;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native SUBMessageEndpoint binary-plist envelopes (23S303 and 24R365). */
final class SoftwareUpdateCodec {
    static final String TOPIC = "com.apple.private.alloy.otaupdate";
    static final int MAX_BYTES = 512 * 1024;
    static final int MAX_TERMS_BYTES = 256 * 1024;
    static final String QUERY = "QueryManagerState", SCAN = "ScanForUpdates", ADD_CLIENT = "AddClient";
    static final String DOWNLOAD = "StartDownload", INSTALL = "InstallUpdate";
    static final String TERMS = "UserDidAcceptTermsAndConditionsWithReply";
    private static final Set<String> COMMANDS = Set.of(QUERY, SCAN, DOWNLOAD, INSTALL, TERMS, ADD_CLIENT);
    private static final Pattern HTML_MARKER = Pattern.compile("<(?:!doctype|html|body|p|div)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRIP_HIDDEN_BLOCKS = Pattern.compile(
            "<(script|style|head)\\b[^>]*>.*?</\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ANCHOR_TAG = Pattern.compile(
            "<a\\b[^>]*href\\s*=\\s*[\"'](https?://[^\"'\\s>]+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern BLOCK_TAG = Pattern.compile(
            "</?(?:p|div|br|li|h[1-6]|tr)\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|lt|gt|quot|apos|nbsp);");

    private SoftwareUpdateCodec() { }

    static byte[] request(String command, byte[] descriptor) {
        if (!COMMANDS.contains(command)) throw new IllegalArgumentException("Unsupported update command");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("MessageType", command);
        if (Set.of(DOWNLOAD, INSTALL, TERMS).contains(command)) {
            try (Descriptor validated = descriptor(descriptor)) { /* Transmit the original native archive. */ }
            body.put("Descriptor", descriptor);
        } else if (descriptor != null) throw new IllegalArgumentException("Unexpected update descriptor");
        return AppleBinaryPropertyList.encode(body);
    }

    static Map<?, ?> message(byte[] payload) {
        if (payload == null || payload.length > MAX_BYTES) throw new IllegalArgumentException("Update envelope size");
        Object root = AppleBinaryPropertyList.decode(payload);
        if (!(root instanceof Map<?, ?> map) || map.size() > 32)
            throw new IllegalArgumentException("Update envelope is not a dictionary");
        return map;
    }

    static Descriptor descriptor(byte[] data) {
        try (Archive archive = new Archive(data)) {
            Map<?, ?> root = archive.root("SUBDescriptor");
            String version = version(archive.field(root, "productVersion"), false);
            String build = version(archive.field(root, "productBuildVersion"), true);
            String licenseTerms = extractLicenseTerms(archive, root);
            String documentationId = extractDocumentationId(archive.field(root, "documentationID"));
            boolean displayTermsRequested = Boolean.TRUE.equals(root.get("displayTermsRequested"));
            return new Descriptor(data.clone(), version, build,
                    nonnegative(root.get("downloadSize")), nonnegative(root.get("TotalRequiredFreeSpace")),
                    Boolean.TRUE.equals(root.get("userDidAcceptTermsAndConditions")),
                    Boolean.TRUE.equals(root.get("isAwaitingAdmissionControlForInstallation")),
                    licenseTerms, documentationId, displayTermsRequested);
        }
    }

    static String extractDocumentationId(Object raw) {
        if (!(raw instanceof String text)) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128
                || !trimmed.matches("[A-Za-z0-9._-]+")) {
            return null;
        }
        return trimmed;
    }

    /**
     * Decodes {@code UserDidAcceptTermsAndConditionsKey} from a Watch
     * {@code UserDidAcceptTermsAndConditionsChanged} message (archived {@code NSNumber} boolean
     * or raw plist boolean).
     */
    static Boolean termsAcceptedChange(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Long n) return n != 0L;
        if (raw instanceof byte[] bytes) {
            try (Archive archive = new Archive(bytes)) {
                if (archive.isNull()) return null;
                if (archive.root instanceof Boolean b) return b;
                if (archive.root instanceof Long n) return n != 0L;
                if (archive.root instanceof Map<?, ?> map) {
                    Object boolVal = map.get("NS.boolval");
                    if (boolVal instanceof Boolean b) return b;
                    if (boolVal instanceof Long n) return n != 0L;
                }
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String extractLicenseTerms(Archive archive, Map<?, ?> root) {
        Object docRef = archive.field(root, "documentation");
        if (docRef == null) return null;
        Map<?, ?> doc = archive.typed(docRef, "SUBDocumentation");
        Object raw = archive.field(doc, "licenseAgreement");
        if (raw == null) return null;
        String text;
        if (raw instanceof byte[] bytes) {
            if (bytes.length > MAX_TERMS_BYTES) throw new IllegalArgumentException("Update terms exceed size limit");
            text = new String(bytes, StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        } else if (raw instanceof String str) {
            if (str.getBytes(StandardCharsets.UTF_8).length > MAX_TERMS_BYTES)
                throw new IllegalArgumentException("Update terms exceed size limit");
            text = str;
        } else {
            throw new IllegalArgumentException("Invalid update terms encoding");
        }
        String rendered = HTML_MARKER.matcher(text).find() ? htmlToPlainText(text) : text.trim();
        return rendered.isEmpty() ? null : rendered;
    }

    /** Offline HTML-to-plain-text renderer for captured SUBDocumentation licenseAgreement; never fetches URLs. */
    static String htmlToPlainText(String html) {
        if (html == null || html.isEmpty()) return "";
        String cleaned = STRIP_HIDDEN_BLOCKS.matcher(html).replaceAll("");
        // Matcher overloads accepting StringBuilder require Android API 34.
        StringBuffer withLinks = new StringBuffer();
        Matcher links = ANCHOR_TAG.matcher(cleaned);
        while (links.find()) {
            String href = links.group(1);
            String inner = links.group(2);
            String replacement = inner + " (" + href + ")";
            links.appendReplacement(withLinks, Matcher.quoteReplacement(replacement));
        }
        links.appendTail(withLinks);
        String withBreaks = BLOCK_TAG.matcher(withLinks.toString()).replaceAll("\n");
        String stripped = ANY_TAG.matcher(withBreaks).replaceAll("");
        String decoded = decodeEntities(stripped);
        StringBuilder out = new StringBuilder();
        for (String line : decoded.split("\\R")) {
            String collapsed = line.trim().replaceAll("[ \\t\\x0B\\f]+", " ");
            if (!collapsed.isEmpty()) {
                if (out.length() > 0) out.append('\n');
                out.append(collapsed);
            }
        }
        return out.toString();
    }

    private static String decodeEntities(String input) {
        Matcher m = ENTITY.matcher(input);
        StringBuffer sb = new StringBuffer(input.length());
        while (m.find()) {
            String token = m.group(1);
            String replacement;
            if (token.startsWith("#x") || token.startsWith("#X")) {
                replacement = codePointString(Integer.parseInt(token.substring(2), 16));
            } else if (token.startsWith("#")) {
                replacement = codePointString(Integer.parseInt(token.substring(1), 10));
            } else {
                replacement = switch (token.toLowerCase(Locale.ROOT)) {
                    case "amp" -> "&";
                    case "lt" -> "<";
                    case "gt" -> ">";
                    case "quot" -> "\"";
                    case "apos" -> "'";
                    case "nbsp" -> " ";
                    default -> m.group(0);
                };
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String codePointString(int cp) {
        return Character.isValidCodePoint(cp) && cp != 0 ? new String(Character.toChars(cp)) : "";
    }

    static Descriptor descriptorOrNull(byte[] data) {
        try (Archive archive = new Archive(data)) {
            if (archive.isNull()) return null;
        }
        return descriptor(data);
    }

    static Progress progress(byte[] data) {
        try (Archive archive = new Archive(data)) {
            if (archive.isNull()) return null;
            Map<?, ?> root = archive.root("SUBDownload");
            Object ref = archive.field(root, "progress");
            Map<?, ?> progress = archive.typed(ref, "SUBProgress");
            Object number = progress.get("portionComplete");
            if (!(number instanceof Number value) || !Double.isFinite(value.doubleValue())
                    || value.doubleValue() < 0 || value.doubleValue() > 1)
                throw new IllegalArgumentException("Invalid update progress");
            Object phase = archive.field(progress, "phase");
            if (!(phase instanceof String text) || text.length() > 64)
                throw new IllegalArgumentException("Invalid update progress phase");
            return new Progress(text, value.doubleValue(), Boolean.TRUE.equals(progress.get("isStalled")));
        }
    }

    static Long errorCode(Object data) {
        ErrorInfo info = errorInfo(data);
        return info == null ? null : info.code();
    }

    private static final int MAX_ERROR_DIAGNOSTIC_UTF8_BYTES = 384;
    private static final int MAX_UNDERLYING_ERROR_ENTRIES = 4;
    private static final int MAX_UNDERLYING_ERROR_DEPTH = 6;

    static ErrorInfo errorInfo(Object data) {
        if (data == null) return null;
        if (!(data instanceof byte[] bytes)) throw new IllegalArgumentException("Invalid update error archive");
        try (Archive archive = new Archive(bytes)) {
            if (archive.isNull()) return null;
            Map<?, ?> root = archive.root("NSError");
            Object code = root.get("NSCode");
            if (!(code instanceof Long value)) throw new IllegalArgumentException("Invalid update error");
            String domain = validErrorDomain(archive.field(root, "NSDomain"));
            String classified = classifyError(domain, value);
            List<String> underlying = new ArrayList<>(MAX_UNDERLYING_ERROR_ENTRIES);
            String topDescription = null;
            if (archive.field(root, "NSUserInfo") instanceof Map<?, ?> info) {
                topDescription = extractLocalizedDescription(archive, info, 160);
                collectUnderlyingErrors(archive, info, underlying, 0);
            }
            if (underlying.isEmpty()) {
                if (classified != null) {
                    return new ErrorInfo(domain, value, classified);
                }
                return new ErrorInfo(domain, value, topDescription);
            }
            String base = classified != null ? classified : topDescription;
            StringBuilder combined = new StringBuilder();
            if (base != null) {
                combined.append(base).append(' ');
            }
            combined.append("[underlying: ");
            for (int i = 0; i < underlying.size(); i++) {
                if (i > 0) combined.append("; ");
                combined.append(underlying.get(i));
            }
            combined.append(']');
            return new ErrorInfo(
                    domain,
                    value,
                    sanitizeBoundedText(combined.toString(), MAX_ERROR_DIAGNOSTIC_UTF8_BYTES));
        }
    }

    private static String validErrorDomain(Object rawDomain) {
        return rawDomain instanceof String text
                && text.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}")
                ? text
                : null;
    }

    private static String extractLocalizedDescription(Archive archive, Map<?, ?> userInfo, int maxUtf8Bytes) {
        if (!(userInfo.get("NS.keys") instanceof List<?> keys)
                || !(userInfo.get("NS.objects") instanceof List<?> values)) {
            return null;
        }
        int count = Math.min(keys.size(), Math.min(values.size(), 24));
        for (int i = 0; i < count; i++) {
            if ("NSLocalizedDescription".equals(archive.resolve(keys.get(i)))
                    && archive.resolve(values.get(i)) instanceof String text) {
                return sanitizeBoundedText(text, maxUtf8Bytes);
            }
        }
        return null;
    }

    private static void collectUnderlyingErrors(
            Archive archive, Map<?, ?> userInfo, List<String> out, int depth) {
        if (depth >= MAX_UNDERLYING_ERROR_DEPTH || out.size() >= MAX_UNDERLYING_ERROR_ENTRIES) {
            return;
        }
        if (!(userInfo.get("NS.keys") instanceof List<?> keys)
                || !(userInfo.get("NS.objects") instanceof List<?> values)) {
            return;
        }
        int count = Math.min(keys.size(), Math.min(values.size(), 24));
        for (int i = 0; i < count && out.size() < MAX_UNDERLYING_ERROR_ENTRIES; i++) {
            if (!(archive.resolve(keys.get(i)) instanceof String key)) continue;
            Object value = archive.resolve(values.get(i));
            if ("NSUnderlyingError".equals(key)
                    && value instanceof Map<?, ?> nested
                    && isErrorObject(archive, nested)) {
                recordUnderlyingError(archive, nested, out, depth + 1);
            } else if ("NSMultipleUnderlyingErrorsKey".equals(key)
                    && value instanceof Map<?, ?> arr
                    && arr.get("NS.objects") instanceof List<?> items
                    && !arr.containsKey("NS.keys")) {
                for (int j = 0; j < Math.min(items.size(), 8) && out.size() < MAX_UNDERLYING_ERROR_ENTRIES; j++) {
                    if (archive.resolve(items.get(j)) instanceof Map<?, ?> itemMap
                            && isErrorObject(archive, itemMap)) {
                        recordUnderlyingError(archive, itemMap, out, depth + 1);
                    }
                }
            }
        }
    }

    private static void recordUnderlyingError(
            Archive archive, Map<?, ?> error, List<String> out, int depth) {
        if (out.size() >= MAX_UNDERLYING_ERROR_ENTRIES) {
            return;
        }
        String domain = validErrorDomain(archive.field(error, "NSDomain"));
        Object rawCode = error.get("NSCode");
        Long code = rawCode instanceof Long l ? l : null;
        Long cfStreamDomain = null;
        Long cfStreamCode = null;
        String origin = null;
        String desc = null;
        Map<?, ?> userInfo = archive.field(error, "NSUserInfo") instanceof Map<?, ?> info ? info : null;
        if (userInfo != null
                && userInfo.get("NS.keys") instanceof List<?> keys
                && userInfo.get("NS.objects") instanceof List<?> values) {
            int count = Math.min(keys.size(), Math.min(values.size(), 24));
            for (int i = 0; i < count; i++) {
                if (!(archive.resolve(keys.get(i)) instanceof String key)) continue;
                Object val = archive.resolve(values.get(i));
                if ("_kCFStreamErrorDomainKey".equals(key) && val instanceof Long l) {
                    cfStreamDomain = l;
                } else if ("_kCFStreamErrorCodeKey".equals(key) && val instanceof Long l) {
                    cfStreamCode = l;
                } else if (origin == null
                        && ("NSErrorFailingURLStringKey".equals(key)
                                || "NSURLErrorFailingURLStringErrorKey".equals(key))
                        && val instanceof String rawUrl) {
                    origin = sanitizeUrlOrigin(rawUrl);
                } else if (desc == null
                        && "NSLocalizedDescription".equals(key)
                        && val instanceof String rawDesc) {
                    desc = sanitizeBoundedText(rawDesc, 96);
                }
            }
        }
        StringBuilder entry = new StringBuilder();
        if (domain != null) {
            entry.append(domain);
            if (code != null) entry.append(':').append(code);
        } else if (code != null) {
            entry.append("code:").append(code);
        }
        StringBuilder details = new StringBuilder();
        if (cfStreamDomain != null || cfStreamCode != null) {
            details.append("cfStream=")
                    .append(cfStreamDomain != null ? cfStreamDomain : "?")
                    .append('/')
                    .append(cfStreamCode != null ? cfStreamCode : "?");
        }
        if (origin != null) {
            if (details.length() > 0) details.append(", ");
            details.append("origin=").append(origin);
        }
        if (desc != null) {
            if (details.length() > 0) details.append(", ");
            details.append(desc);
        }
        if (details.length() > 0) {
            if (entry.length() > 0) entry.append(" (").append(details).append(')');
            else entry.append(details);
        }
        if (entry.length() > 0) {
            out.add(entry.toString());
        }
        if (userInfo != null) {
            collectUnderlyingErrors(archive, userInfo, out, depth);
        }
    }

    /** Names, scalar flags and Apple's error text only; never archives or other payload bytes. */
    static String describe(byte[] payload) {
        Map<?, ?> message = message(payload);
        StringBuilder out = new StringBuilder();
        try {
            for (Map.Entry<?, ?> entry : message.entrySet()) {
                Object value = entry.getValue();
                out.append(' ').append(clip(String.valueOf(entry.getKey())));
                if ("MessageType".equals(entry.getKey()) && value instanceof String text) out.append('=').append(clip(text));
                else if (value instanceof Boolean || value instanceof Long) out.append('=').append(value);
                else if (value instanceof byte[] bytes) out.append("[data ").append(bytes.length).append("B]");
            }
            if (message.get("Descriptor") instanceof byte[] descBytes) {
                try (Descriptor parsed = descriptorOrNull(descBytes)) {
                    if (parsed != null) {
                        out.append(" (ver=").append(parsed.version())
                                .append(" build=").append(parsed.build());
                        if (parsed.documentationId() != null) {
                            out.append(" docId=").append(parsed.documentationId());
                        }
                        out.append(" termsAccepted=").append(parsed.termsAccepted())
                                .append(" inlineTerms=").append(parsed.hasTerms())
                                .append(')');
                    }
                } catch (RuntimeException ignored) {
                    // Keep diagnostic line safe even if a descriptor has unexpected fields.
                }
            }
            if (message.containsKey("UserDidAcceptTermsAndConditionsKey")) {
                Boolean accepted = termsAcceptedChange(message.get("UserDidAcceptTermsAndConditionsKey"));
                if (accepted != null) {
                    out.append(" termsChanged=").append(accepted);
                }
            }
            if (message.get("Error") instanceof byte[] error) {
                try (Archive archive = new Archive(error)) {
                    if (!archive.isNull()) describeError(archive, archive.root("NSError"), out, 0);
                }
            }
        } catch (RuntimeException unreadable) {
            out.append(" (partly unreadable)");
        } finally { IdsMessageProtectionIdentity.wipeValues(message); }
        return out.toString();
    }

    private static void describeError(Archive archive, Map<?, ?> error, StringBuilder out, int depth) {
        Object domain = archive.field(error, "NSDomain");
        out.append(" | error ")
                .append(domain instanceof String s ? clip(s) : String.valueOf(domain))
                .append(' ').append(error.get("NSCode"));
        if (!(archive.field(error, "NSUserInfo") instanceof Map<?, ?> info)) return;
        describeUserInfo(archive, info, out, depth, 24);
    }

    private static void describeUserInfo(
            Archive archive, Map<?, ?> dict, StringBuilder out, int depth, int limit) {
        if (!(dict.get("NS.keys") instanceof List<?> keys)
                || !(dict.get("NS.objects") instanceof List<?> values)) return;
        for (int index = 0; index < Math.min(keys.size(), Math.min(values.size(), limit)); index++) {
            if (!(archive.resolve(keys.get(index)) instanceof String key)) continue;
            Object value = archive.resolve(values.get(index));
            out.append(' ').append(clip(key));
            describeUserInfoValue(archive, key, value, out, depth);
        }
    }

    private static void describeUserInfoValue(
            Archive archive, String key, Object value, StringBuilder out, int depth) {
        if (value instanceof Boolean || value instanceof Long || value instanceof Double) {
            out.append('=').append(value);
        } else if (value instanceof String text
                && ("NSErrorFailingURLStringKey".equals(key) || "NSURLErrorFailingURLStringErrorKey".equals(key))) {
            String origin = sanitizeUrlOrigin(text);
            if (origin != null) {
                out.append(" origin=\"").append(origin).append('"');
            }
        } else if (value instanceof String text && isSafeErrorTextKey(key)) {
            out.append("=\"").append(clip(text)).append('"');
        } else if (depth < 6 && value instanceof Map<?, ?> nested) {
            if (isErrorObject(archive, nested)) {
                describeError(archive, nested, out, depth + 1);
            } else if (nested.get("NS.objects") instanceof List<?> items && !nested.containsKey("NS.keys")) {
                out.append('[').append(items.size()).append(']');
                for (int i = 0; i < Math.min(items.size(), 8); i++) {
                    if (archive.resolve(items.get(i)) instanceof Map<?, ?> itemMap
                            && isErrorObject(archive, itemMap)) {
                        describeError(archive, itemMap, out, depth + 1);
                    }
                }
            } else if (nested.get("NS.keys") instanceof List<?>) {
                out.append('{');
                describeUserInfo(archive, nested, out, depth + 1, 12);
                out.append(" }");
            }
        }
    }

    private static boolean isErrorObject(Archive archive, Map<?, ?> map) {
        if (archive.resolve(map.get("$class")) instanceof Map<?, ?> type) {
            if ("NSError".equals(type.get("$classname"))) return true;
            if (type.get("$classes") instanceof List<?> classes && classes.contains("NSError")) return true;
        }
        return false;
    }

    private static boolean isSafeErrorTextKey(String key) {
        return key.contains("Description")
                || key.contains("Reason")
                || key.contains("RecoverySuggestion")
                || key.contains("Failure")
                || key.contains("Stage")
                || key.contains("Phase")
                || key.contains("Step");
    }

    static String sanitizeUrlOrigin(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 4096) return null;
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException invalid) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null) return null;
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) return null;
        String host = uri.getHost();
        if (host == null || host.isEmpty() || host.length() > 253) return null;
        boolean bracketedIpv6 = host.startsWith("[") && host.endsWith("]") && host.length() > 2;
        StringBuilder lowerHost = new StringBuilder(host.length());
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                lowerHost.append((char) (c + ('a' - 'A')));
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-') {
                lowerHost.append(c);
            } else if (bracketedIpv6 && (c == ':' || (i == 0 && c == '[') || (i == host.length() - 1 && c == ']'))) {
                lowerHost.append(c);
            } else {
                return null;
            }
        }
        int port = uri.getPort();
        if (port < -1 || port == 0 || port > 65535) return null;
        boolean defaultPort = ("http".equals(lowerScheme) && port == 80)
                || ("https".equals(lowerScheme) && port == 443);
        if (port > 0 && !defaultPort) {
            return lowerScheme + "://" + lowerHost + ":" + port;
        }
        return lowerScheme + "://" + lowerHost;
    }

    static String sanitizeBoundedText(String text, int maxUtf8Bytes) {
        if (text == null || maxUtf8Bytes <= 0) return null;
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (Character.isISOControl(cp)) {
                cleaned.append(' ');
            } else {
                cleaned.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        String trimmed = cleaned.toString().trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.getBytes(StandardCharsets.UTF_8).length <= maxUtf8Bytes) {
            return trimmed;
        }
        StringBuilder bounded = new StringBuilder(Math.min(trimmed.length(), maxUtf8Bytes));
        int utf8Bytes = 0;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (utf8Bytes + cpBytes > maxUtf8Bytes) {
                break;
            }
            bounded.appendCodePoint(cp);
            utf8Bytes += cpBytes;
            i += Character.charCount(cp);
        }
        String result = bounded.toString().trim();
        return result.isEmpty() ? null : result;
    }

    private static String clip(String text) {
        if (text == null) return "";
        StringBuilder clean = new StringBuilder(Math.min(200, text.length()));
        for (int i = 0; i < text.length() && clean.length() < 200; ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (Character.isISOControl(cp)) {
                clean.append(' ');
            } else {
                if (clean.length() + charCount > 200) {
                    break;
                }
                clean.appendCodePoint(cp);
            }
            i += charCount;
        }
        return clean.toString();
    }

    static String classifyError(String domain, long code) {
        if ("SUBError".equals(domain)) {
            if (code == 3L) return "Failed to download SU asset catalog";
            if (code == 34L) return "Update requires companion update";
        }
        if ("com.apple.MobileAssetError.Download".equals(domain)) {
            if (code == 47L) return "MADownloadNetworkingError";
            if (code == 53L) return "MADownloadTimedOutResource";
            if (code == 65L) return "MADownloadNotConnectedToInternet";
        }
        return null;
    }

    private static long nonnegative(Object value) {
        if (value == null) return -1; // Presence is independent of a legitimate zero.
        if (!(value instanceof Long number) || number < 0) throw new IllegalArgumentException("Invalid update size");
        return number;
    }
    private static String version(Object value, boolean build) {
        if (!(value instanceof String text) || text.length() > 32
                || !text.matches(build ? "[0-9]{1,3}[A-Za-z][0-9]{1,6}[a-z]?" : "[0-9]{1,3}(\\.[0-9]{1,3}){0,3}"))
            throw new IllegalArgumentException("Invalid native update version");
        return text;
    }

    record ErrorInfo(String domain, long code, String diagnostic) { }
    record Progress(String phase, double portion, boolean stalled) { }
    record Descriptor(byte[] archive, String version, String build, long downloadBytes,
                      long requiredSpaceBytes, boolean termsAccepted, boolean awaitingAdmission,
                      String licenseTerms, String documentationId, boolean displayTermsRequested)
            implements AutoCloseable {
        Descriptor(byte[] archive, String version, String build, long downloadBytes,
                   long requiredSpaceBytes, boolean termsAccepted, boolean awaitingAdmission,
                   String licenseTerms) {
            this(archive, version, build, downloadBytes, requiredSpaceBytes,
                    termsAccepted, awaitingAdmission, licenseTerms, null, false);
        }
        boolean hasTerms() { return licenseTerms != null && !licenseTerms.isEmpty(); }
        /** Returns a copy with updated acceptance state while preserving the exact unmodified native Watch archive. */
        Descriptor withTermsAccepted(boolean accepted) {
            return new Descriptor(archive.clone(), version, build, downloadBytes, requiredSpaceBytes,
                    accepted, awaitingAdmission, licenseTerms, documentationId, displayTermsRequested);
        }
        /** Returns a copy with companion-fetched SLA text while preserving the exact unmodified native Watch archive. */
        Descriptor withFetchedTerms(String fetchedTerms) {
            return new Descriptor(archive.clone(), version, build, downloadBytes, requiredSpaceBytes,
                    termsAccepted, awaitingAdmission, fetchedTerms, documentationId, displayTermsRequested);
        }
        @Override public byte[] archive() { return archive.clone(); }
        @Override public void close() { Arrays.fill(archive, (byte) 0); }
    }

    /** Resolves only requested references; never instantiates classes from the Watch. */
    private static final class Archive implements AutoCloseable {
        final Object decoded;
        final List<?> objects;
        final Object root;
        Archive(byte[] bytes) {
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
                throw new IllegalArgumentException("Invalid update archive size");
            decoded = AppleBinaryPropertyList.decode(bytes);
            if (!(decoded instanceof Map<?, ?> map) || !"NSKeyedArchiver".equals(map.get("$archiver"))
                    || !Long.valueOf(100000).equals(map.get("$version"))
                    || !(map.get("$objects") instanceof List<?> list) || list.isEmpty() || list.size() > 4096
                    || !"$null".equals(list.get(0)) || !(map.get("$top") instanceof Map<?, ?> top)
                    || top.size() != 1 || !top.containsKey("root")) {
                IdsMessageProtectionIdentity.wipeValues(decoded);
                throw new IllegalArgumentException("Invalid update keyed archive");
            }
            objects = list;
            try { root = resolve(top.get("root")); }
            catch (RuntimeException invalid) { IdsMessageProtectionIdentity.wipeValues(decoded); throw invalid; }
        }
        Object resolve(Object ref) {
            if (!(ref instanceof AppleBinaryPropertyList.Uid uid)) return ref;
            if (uid.value() == 0) return null;
            if (uid.value() >= objects.size()) throw new IllegalArgumentException("Invalid update reference");
            Object value = objects.get(uid.value());
            if (value instanceof AppleBinaryPropertyList.Uid) throw new IllegalArgumentException("Indirect update reference");
            return value;
        }
        Object field(Map<?, ?> map, String key) { return resolve(map.get(key)); }
        Map<?, ?> root(String name) { return typed(root, name); }
        boolean isNull() {
            if (root == null) return true;
            if (!(root instanceof Map<?, ?> map) || !(resolve(map.get("$class")) instanceof Map<?, ?> type)) return false;
            return "NSNull".equals(type.get("$classname"));
        }
        Map<?, ?> typed(Object value, String name) {
            if (!(value instanceof Map<?, ?> map) || !(resolve(map.get("$class")) instanceof Map<?, ?> type)
                    || !name.equals(type.get("$classname"))) throw new IllegalArgumentException("Unexpected update archive class");
            return map;
        }
        @Override public void close() { IdsMessageProtectionIdentity.wipeValues(decoded); }
    }
}
