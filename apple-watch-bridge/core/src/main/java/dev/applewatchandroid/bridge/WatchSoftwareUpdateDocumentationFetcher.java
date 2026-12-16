package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Companion-side fetcher for Apple's {@code com.apple.MobileAsset.WatchSoftwareUpdateDocumentation}
 * catalog and zip bundles, matching iOS {@code subridged}'s {@code SUBDocumentationFetcher}.
 *
 * <p>On watchOS 5.x (and when Watch {@code SUBDescriptor} serializes unloaded {@code SUBDocumentation}),
 * Watch sends only {@code documentationID} (e.g. {@code "watchOS5310GM"}) without embedding the
 * ~42 KiB {@code License.html} over IDS. The paired iPhone fetches the official Apple documentation
 * zip from {@code mesu.apple.com} / {@code updates.cdn-apple.com}, verifies its digest, and renders
 * {@code AssetData/<locale>.lproj/License.html} so the user can review and accept Apple's terms.</p>
 */
final class WatchSoftwareUpdateDocumentationFetcher {
    static final URI DEFAULT_CATALOG_URI = URI.create(
            "https://mesu.apple.com/assets/com_apple_MobileAsset_WatchSoftwareUpdateDocumentation/"
                    + "com_apple_MobileAsset_WatchSoftwareUpdateDocumentation.xml");
    static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    static final int MAX_ZIP_BYTES = 8 * 1024 * 1024;
    static final int MAX_ZIP_ENTRIES = 512;
    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_PLIST_NESTING = 16;

    private static final Set<String> ALLOWED_APPLE_HOSTS = Set.of(
            "mesu.apple.com",
            "updates.cdn-apple.com",
            "appldnld.apple.com",
            "swcdn.apple.com");

    private static final String LEGACY_HTTP_CDN_HOST = "updates-http.cdn-apple.com";
    private static final String HTTPS_CDN_HOST = "updates.cdn-apple.com";
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile(
            "&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|lt|gt|quot|apos|amp);");

    @FunctionalInterface
    interface HttpTransport {
        byte[] get(URI uri, int maxBytes) throws IOException;
    }

    record CatalogAsset(
            String documentationId,
            String device,
            URI zipUri,
            byte[] measurementDigest,
            String measurementAlgorithm) {
    }

    private static volatile OkHttpClient sharedDirectClient;

    private final URI catalogUri;
    private final HttpTransport transport;

    WatchSoftwareUpdateDocumentationFetcher() {
        this(DEFAULT_CATALOG_URI, defaultTransport());
    }

    WatchSoftwareUpdateDocumentationFetcher(URI catalogUri, HttpTransport transport) {
        this.catalogUri = catalogUri;
        this.transport = transport;
    }

    /**
     * Fetches Apple's published watchOS update License Agreement for {@code documentationId}
     * and converts it to plain text via {@link SoftwareUpdateCodec#htmlToPlainText(String)}.
     */
    String fetchLicenseTerms(String documentationId, Locale locale) throws IOException {
        String safeDocId = SoftwareUpdateCodec.extractDocumentationId(documentationId);
        if (safeDocId == null) {
            throw new IllegalArgumentException("Invalid software update documentationID");
        }
        byte[] catalogXml = transport.get(catalogUri, MAX_CATALOG_BYTES);
        CatalogAsset asset = findCatalogAsset(catalogXml, safeDocId);
        if (asset == null) {
            throw new IOException("Documentation asset not found for " + safeDocId);
        }
        byte[] zipBytes = transport.get(asset.zipUri(), MAX_ZIP_BYTES);
        verifyMeasurement(zipBytes, asset.measurementDigest(), asset.measurementAlgorithm());
        String plainText = extractLicenseTermsFromZip(zipBytes, locale == null ? Locale.ENGLISH : locale);
        if (plainText == null || plainText.isEmpty()) {
            throw new IOException("Documentation bundle contained no License.html");
        }
        return plainText;
    }

    static CatalogAsset findCatalogAsset(byte[] catalogXml, String documentationId) throws IOException {
        Object root = parseXmlPlist(catalogXml);
        if (!(root instanceof Map<?, ?> rootMap)) {
            throw new IOException("Documentation catalog plist root is not a dictionary");
        }
        Object assetsObj = rootMap.get("Assets");
        if (!(assetsObj instanceof List<?> assets)) {
            return null;
        }
        for (Object item : assets) {
            if (!(item instanceof Map<?, ?> dict)) {
                continue;
            }
            Object docId = dict.get("SUDocumentationID");
            if (!documentationId.equals(docId)) {
                continue;
            }
            Object device = dict.get("Device");
            if (device != null && !"Watch".equals(device)) {
                continue;
            }
            if (!(dict.get("__BaseURL") instanceof String baseUrl)
                    || !(dict.get("__RelativePath") instanceof String relPath)) {
                continue;
            }
            URI zipUri = resolveSafeAppleAssetUri(baseUrl, relPath);
            if (zipUri == null) {
                continue;
            }
            byte[] measurement = dict.get("_Measurement") instanceof byte[] bytes ? bytes : null;
            String algo = dict.get("_MeasurementAlgorithm") instanceof String text ? text.trim() : null;
            if (measurement == null || measurement.length == 0 || algo == null || algo.isEmpty()) {
                throw new IOException("Documentation asset missing mandatory measurement digest");
            }
            return new CatalogAsset(documentationId, "Watch", zipUri, measurement, algo);
        }
        return null;
    }

    static URI resolveSafeAppleAssetUri(String baseUrl, String relativePath) {
        if (baseUrl == null || relativePath == null) {
            return null;
        }
        String trimmedBase = baseUrl.trim();
        String trimmedRel = relativePath.trim();
        if (trimmedBase.isEmpty() || trimmedRel.isEmpty()
                || trimmedRel.contains("..") || trimmedRel.startsWith("/") || trimmedRel.contains("\\")) {
            return null;
        }
        String joined = trimmedBase.endsWith("/") ? (trimmedBase + trimmedRel) : (trimmedBase + "/" + trimmedRel);
        URI parsed;
        try {
            parsed = URI.create(joined).normalize();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
        // Upgrade Apple's legacy HTTP CDN host (e.g. watchOS 4.3.2 catalog entry) to HTTPS strictly
        // without double-encoding percent escapes; reject userInfo or non-80 ports prior to upgrade.
        if ("http".equals(scheme) && LEGACY_HTTP_CDN_HOST.equals(host)) {
            int port = parsed.getPort();
            if (parsed.getUserInfo() != null || (port != -1 && port != 80)) {
                return null;
            }
            String rawPath = parsed.getRawPath();
            String rawQuery = parsed.getRawQuery();
            String rebuilt = "https://" + HTTPS_CDN_HOST
                    + (rawPath != null ? rawPath : "/")
                    + (rawQuery != null ? ("?" + rawQuery) : "");
            try {
                parsed = URI.create(rebuilt).normalize();
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        return isAllowedAppleHttpsUri(parsed) ? parsed : null;
    }

    static boolean isAllowedAppleHttpsUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getUserInfo() != null) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return ALLOWED_APPLE_HOSTS.contains(host);
    }

    static void verifyMeasurement(byte[] zipBytes, byte[] expectedDigest, String algorithm) throws IOException {
        if (zipBytes == null || expectedDigest == null || expectedDigest.length == 0 || algorithm == null) {
            throw new IOException("Missing documentation digest");
        }
        String jcaAlgo = switch (algorithm.trim().toUpperCase(Locale.ROOT)) {
            case "SHA-1", "SHA1" -> "SHA-1";
            case "SHA-256", "SHA256" -> "SHA-256";
            default -> throw new IOException("Unsupported documentation digest algorithm: " + algorithm);
        };
        try {
            byte[] actual = MessageDigest.getInstance(jcaAlgo).digest(zipBytes);
            if (!MessageDigest.isEqual(expectedDigest, actual)) {
                throw new IOException("Documentation bundle digest mismatch");
            }
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("Digest algorithm unavailable: " + jcaAlgo, unavailable);
        }
    }

    static String extractLicenseTermsFromZip(byte[] zipBytes, Locale locale) throws IOException {
        if (zipBytes == null || zipBytes.length == 0 || zipBytes.length > MAX_ZIP_BYTES) {
            throw new IOException("Invalid documentation zip size");
        }
        List<String> preferredLocales = buildLocalePreferenceList(locale);
        int bestRank = Integer.MAX_VALUE;
        byte[] bestHtmlBytes = null;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            int entryCount = 0;
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    throw new IOException("Documentation zip exceeds entry limit");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!isSafeZipEntryPath(name)) {
                    throw new IOException("Unsafe path in documentation zip");
                }
                if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) {
                    continue;
                }
                long declaredSize = entry.getSize();
                if (declaredSize > MAX_ZIP_BYTES) {
                    throw new IOException("Documentation zip entry exceeds size bound");
                }
                String lproj = extractLicenseLproj(name);
                if (lproj == null) {
                    continue;
                }
                boolean inAssetData = name.startsWith("AssetData/");
                int rank = rankLocale(lproj, preferredLocales) + (inAssetData ? 0 : 100);
                if (rank < bestRank) {
                    byte[] raw = readBounded(zis, SoftwareUpdateCodec.MAX_TERMS_BYTES);
                    if (raw != null && raw.length > 0) {
                        bestRank = rank;
                        bestHtmlBytes = raw;
                        if (bestRank == 0) {
                            break;
                        }
                    }
                }
            }
        }
        if (bestHtmlBytes == null) {
            return null;
        }
        String text = new String(bestHtmlBytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        String rendered = SoftwareUpdateCodec.htmlToPlainText(text);
        if (rendered.getBytes(StandardCharsets.UTF_8).length > SoftwareUpdateCodec.MAX_TERMS_BYTES) {
            throw new IOException("Rendered license terms exceed size bound");
        }
        return rendered.isEmpty() ? null : rendered;
    }

    private static boolean isSafeZipEntryPath(String name) {
        if (name == null || name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0
                || name.indexOf('\0') >= 0) {
            return false;
        }
        for (String segment : name.split("/")) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private static String extractLicenseLproj(String entryName) {
        // Expected shape: AssetData/<locale>.lproj/License.html (or <locale>.lproj/License.html)
        String[] parts = entryName.split("/");
        if (parts.length < 2) {
            return null;
        }
        String fileName = parts[parts.length - 1];
        if (!"license.html".equalsIgnoreCase(fileName)) {
            return null;
        }
        String parent = parts[parts.length - 2];
        if (!parent.toLowerCase(Locale.ROOT).endsWith(".lproj") || parent.length() <= 6) {
            return null;
        }
        return parent.substring(0, parent.length() - 6);
    }

    private static List<String> buildLocalePreferenceList(Locale locale) {
        List<String> prefs = new ArrayList<>();
        if (locale != null) {
            String lang = locale.getLanguage().toLowerCase(Locale.ROOT);
            String country = locale.getCountry().toUpperCase(Locale.ROOT);
            String script = locale.getScript();
            if (!lang.isEmpty()) {
                if (!country.isEmpty()) {
                    prefs.add((lang + "_" + country).toLowerCase(Locale.ROOT));
                    prefs.add((lang + "-" + country).toLowerCase(Locale.ROOT));
                }
                if ("zh".equals(lang)) {
                    if ("Hant".equalsIgnoreCase(script) || "TW".equals(country) || "HK".equals(country)) {
                        prefs.add("zh-hant");
                        prefs.add("zh_tw");
                    } else {
                        prefs.add("zh-hans");
                        prefs.add("zh_cn");
                    }
                }
                prefs.add(lang);
            }
        }
        prefs.add("en");
        prefs.add("english");
        return prefs;
    }

    private static int rankLocale(String lproj, List<String> prefs) {
        String lower = lproj.toLowerCase(Locale.ROOT);
        for (int i = 0; i < prefs.size(); i++) {
            if (lower.equals(prefs.get(i))) {
                return i;
            }
        }
        return prefs.size() + 1;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 16 * 1024));
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Response exceeds max size bound (" + maxBytes + " bytes)");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static HttpTransport defaultTransport() {
        return (initialUri, maxBytes) -> {
            URI current = initialUri;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (!isAllowedAppleHttpsUri(current)) {
                    throw new IOException("Blocked non-allowlisted documentation host");
                }
                OkHttpClient client = clientForHost(current.getHost());
                Request req = new Request.Builder()
                        .url(current.toASCIIString())
                        .header("User-Agent", "MobileAsset/1.0")
                        .get()
                        .build();
                try (Response resp = client.newCall(req).execute()) {
                    int code = resp.code();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String location = resp.header("Location");
                        if (location == null || location.isBlank() || hop == MAX_REDIRECTS) {
                            throw new IOException("Documentation redirect limit or missing Location");
                        }
                        try {
                            current = current.resolve(location.trim()).normalize();
                        } catch (IllegalArgumentException invalidLocation) {
                            throw new IOException("Invalid documentation redirect Location", invalidLocation);
                        }
                        continue;
                    }
                    if (code != 200) {
                        throw new IOException("Documentation HTTP status " + code);
                    }
                    ResponseBody body = resp.body();
                    if (body == null) {
                        throw new IOException("Empty documentation response body");
                    }
                    try (InputStream stream = body.byteStream()) {
                        return readBounded(stream, maxBytes);
                    }
                }
            }
            throw new IOException("Documentation redirect limit exceeded");
        };
    }

    private static OkHttpClient clientForHost(String host) throws IOException {
        WatchInternetRelaySession.SocksProxyConfig socksCfg =
                WatchInternetRelaySession.SocksProxyConfig.fromSystemProperties();
        Proxy socks = socksCfg.proxyFor(host);
        if (socks != null) {
            if (!ShoesProxyCodec.isSafePublicProxyHost(host)) {
                throw new IOException("Blocked non-public documentation host");
            }
            // Keep SAFE_PUBLIC_DNS so local DNS poisoning can never probe private/loopback IPs through SOCKS.
            return directClient().newBuilder()
                    .proxy(socks)
                    .build();
        }
        return directClient();
    }

    private static OkHttpClient directClient() {
        OkHttpClient client = sharedDirectClient;
        if (client == null) {
            synchronized (WatchSoftwareUpdateDocumentationFetcher.class) {
                client = sharedDirectClient;
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .proxy(Proxy.NO_PROXY)
                            .dns(NsurlSessionProxySession.SAFE_PUBLIC_DNS)
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(15, TimeUnit.SECONDS)
                            .callTimeout(25, TimeUnit.SECONDS)
                            .build();
                    sharedDirectClient = client;
                }
            }
        }
        return client;
    }

    // -------------------------------------------------------------------------
    // Minimal, zero-XXE Apple XML Plist 1.0 Parser (Android + JVM portable)
    // -------------------------------------------------------------------------

    static Object parseXmlPlist(byte[] xmlBytes) throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0 || xmlBytes.length > MAX_CATALOG_BYTES) {
            throw new IOException("Invalid XML plist size");
        }
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        if (!xml.isEmpty() && xml.charAt(0) == '\uFEFF') {
            xml = xml.substring(1);
        }
        XmlPlistCursor cursor = new XmlPlistCursor(xml);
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
        private int pos;

        XmlPlistCursor(String xml) {
            this.xml = xml;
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
            if (depth > MAX_PLIST_NESTING) {
                throw new IOException("XML plist nesting limit exceeded");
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
                        yield Double.valueOf(num);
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
