package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.ConnectionPool;
import okhttp3.Handshake;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Hardened OkHttp transport, Apple GSA URL bag client, and optional companion Anisette JSON client.
 *
 * <p>Enforces strict HTTPS host allowlisting, public-IP DNS pinning
 * ({@link NsurlSessionProxySession#SAFE_PUBLIC_DNS}), disabled redirects, bounded wipeable response
 * buffers, leaf TLS certificate SHA-256 extraction for SRP channel binding ({@code sc}), and
 * zero-secret error/log hygiene. Strictly Android API 33 compatible.</p>
 */
final class AppleGsaHttpClient {
    static final int DEFAULT_MAX_RESPONSE_BYTES = 512 * 1024;
    static final int MAX_BAG_BYTES = 512 * 1024;
    static final int MAX_COMPANION_ANISETTE_BYTES = 16 * 1024;
    static final int MAX_HEADER_FIELD_BYTES = 1024;
    // Modern iOS 26.2 AuthKit User-Agent aligned with DEFAULT_COMPANION_CLIENT_INFO.
    // Older CFNetwork/1404..1498 (Darwin/22..23) strings are actively tarpitted/reset
    // by Apple's GSA frontend on POST /grandslam/GsService2.
    static final String APPLE_AUTHKIT_USER_AGENT = "akd/1.0 CFNetwork/3860.300.31 Darwin/25.2.0";

    static final URI DEFAULT_GS_SERVICE_URI =
            URI.create("https://gsa.apple.com/grandslam/GsService2");
    static final URI DEFAULT_VALIDATE_CODE_URI =
            URI.create("https://gsa.apple.com/grandslam/GsService2/validate");
    static final URI DEFAULT_SECONDARY_AUTH_URI =
            URI.create("https://gsa.apple.com/auth");
    static final URI DEFAULT_TRUSTED_DEVICES_URI =
            URI.create("https://gsa.apple.com/auth/verify/trusteddevice");
    static final URI DEFAULT_SMS_REQUEST_URI =
            URI.create("https://gsa.apple.com/auth/verify/phone");
    static final URI DEFAULT_SMS_SUBMIT_URI =
            URI.create("https://gsa.apple.com/auth/verify/phone/securitycode");

    private static final String LOOKUP_V2_BASE =
            "https://gsa.apple.com/grandslam/GsService2/lookup/v2";

    private static final Set<String> EXACT_ALLOWED_APPLE_HOSTS = Set.of(
            "gsa.apple.com",
            "idmsa.apple.com",
            "gsas.apple.com",
            "setup.icloud.com");

    private static final Pattern APPLE_SUBDOMAIN_PATTERN = Pattern.compile(
            "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*\\.apple\\.com$");

    private static final Set<String> CRITICAL_BAG_KEYS = Set.of(
            "gsService",
            "validateCode",
            "secondaryAuth",
            "trustedDeviceSecondaryAuth");

    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();

    private static volatile OkHttpClient sharedAppleGsaDirectClient;
    private static volatile OkHttpClient sharedSystemDirectClient;

    private AppleGsaHttpClient() {
    }

    static final class HttpStatusException extends IOException {
        private final int statusCode;
        private final String endpointTag;

        HttpStatusException(int statusCode, String endpointTag) {
            super("HTTP request failed with status " + statusCode
                    + (endpointTag != null && !endpointTag.isEmpty() ? (" (" + endpointTag + ")") : ""));
            this.statusCode = statusCode;
            this.endpointTag = endpointTag;
        }

        int statusCode() {
            return statusCode;
        }

        String endpointTag() {
            return endpointTag;
        }
    }

    enum EndpointPolicy {
        APPLE_GSA,
        COMPANION_ANISETTE
    }

    @FunctionalInterface
    interface HttpTransport {
        HttpResponse execute(HttpRequest request) throws IOException;
    }

    static final class HttpRequest implements AutoCloseable {
        private final String method;
        private final URI uri;
        private final EndpointPolicy policy;
        private final Map<String, List<String>> headers;
        private final String contentType;
        private final byte[] body;
        private final int maxResponseBytes;

        HttpRequest(
                String method,
                URI uri,
                EndpointPolicy policy,
                Map<String, List<String>> headers,
                String contentType,
                byte[] body,
                int maxResponseBytes) {
            if (method == null || method.isEmpty() || uri == null || policy == null) {
                throw new IllegalArgumentException("Missing HTTP request fields");
            }
            if (maxResponseBytes <= 0 || maxResponseBytes > 2 * 1024 * 1024) {
                throw new IllegalArgumentException("Invalid maxResponseBytes bound");
            }
            this.method = method;
            this.uri = uri;
            this.policy = policy;
            LinkedHashMap<String, List<String>> copy = new LinkedHashMap<>();
            if (headers != null) {
                for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<>(entry.getValue())));
                    }
                }
            }
            this.headers = Collections.unmodifiableMap(copy);
            this.contentType = contentType;
            this.body = body == null ? null : body.clone();
            this.maxResponseBytes = maxResponseBytes;
        }

        String method() { return method; }
        URI uri() { return uri; }
        EndpointPolicy policy() { return policy; }
        Map<String, List<String>> headers() { return headers; }
        String contentType() { return contentType; }
        byte[] body() { return body == null ? null : body.clone(); }
        int maxResponseBytes() { return maxResponseBytes; }

        void destroy() {
            if (body != null) {
                Arrays.fill(body, (byte) 0);
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "HttpRequest[method=" + method + ", policy=" + policy + ", details withheld]";
        }
    }

    static final class HttpResponse implements AutoCloseable {
        private final int statusCode;
        private final Map<String, List<String>> headersLower;
        private final Map<String, String> originalHeaderNames;
        private final byte[] body;
        private final byte[] peerLeafCertSha256;

        HttpResponse(
                int statusCode,
                Map<String, List<String>> headers,
                byte[] body,
                byte[] peerLeafCertSha256) {
            this.statusCode = statusCode;
            LinkedHashMap<String, List<String>> lowerMap = new LinkedHashMap<>();
            LinkedHashMap<String, String> origNames = new LinkedHashMap<>();
            if (headers != null) {
                for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    String lower = entry.getKey().toLowerCase(Locale.ROOT);
                    List<String> list = lowerMap.computeIfAbsent(lower, k -> new ArrayList<>());
                    origNames.putIfAbsent(lower, entry.getKey());
                    for (String val : entry.getValue()) {
                        if (val != null) {
                            list.add(val);
                        }
                    }
                }
            }
            LinkedHashMap<String, List<String>> frozen = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> e : lowerMap.entrySet()) {
                frozen.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
            }
            this.headersLower = Collections.unmodifiableMap(frozen);
            this.originalHeaderNames = Collections.unmodifiableMap(origNames);
            this.body = body == null ? new byte[0] : body.clone();
            this.peerLeafCertSha256 = peerLeafCertSha256 == null ? null : peerLeafCertSha256.clone();
        }

        int statusCode() { return statusCode; }

        Map<String, List<String>> headersLower() { return headersLower; }

        String originalHeaderName(String lowerName) {
            return originalHeaderNames.get(lowerName);
        }

        List<String> headerValues(String name) {
            if (name == null) {
                return List.of();
            }
            List<String> values = headersLower.get(name.toLowerCase(Locale.ROOT));
            return values == null ? List.of() : values;
        }

        String firstHeader(String name) {
            List<String> values = headerValues(name);
            return values.isEmpty() ? null : values.get(0);
        }

        byte[] body() { return body.clone(); }

        int bodyLength() { return body.length; }

        byte[] peerLeafCertSha256() {
            return peerLeafCertSha256 == null ? null : peerLeafCertSha256.clone();
        }

        void destroy() {
            Arrays.fill(body, (byte) 0);
            if (peerLeafCertSha256 != null) {
                Arrays.fill(peerLeafCertSha256, (byte) 0);
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "HttpResponse[status=" + statusCode + ", bodyBytes=" + body.length
                    + ", headers/body withheld]";
        }
    }

    static final class UrlBag {
        private final Map<String, URI> urls;
        private final Set<String> rejectedKeys;

        UrlBag(Map<String, URI> urls, Set<String> rejectedKeys) {
            this.urls = Collections.unmodifiableMap(new LinkedHashMap<>(urls));
            this.rejectedKeys = Collections.unmodifiableSet(new LinkedHashSet<>(rejectedKeys));
        }

        static UrlBag defaults() {
            return new UrlBag(Map.of(), Set.of());
        }

        URI resolveKey(String bagKey) {
            if (bagKey == null || bagKey.isEmpty()) {
                return null;
            }
            URI uri = urls.get(bagKey);
            return uri != null && isAllowedAppleHttpsUri(uri) ? uri : null;
        }

        boolean wasKeyRejected(String bagKey) {
            return bagKey != null && rejectedKeys.contains(bagKey);
        }

        URI gsServiceUrl() {
            URI u = resolveKey("gsService");
            return u != null ? u : DEFAULT_GS_SERVICE_URI;
        }

        URI validateCodeUrl() {
            URI u = resolveKey("validateCode");
            return u != null ? u : DEFAULT_VALIDATE_CODE_URI;
        }

        URI secondaryAuthUrl() {
            URI u = resolveKey("secondaryAuth");
            return u != null ? u : DEFAULT_SECONDARY_AUTH_URI;
        }

        URI trustedDevicesUrl() {
            URI u = resolveKey("trustedDeviceSecondaryAuth");
            return u != null ? u : DEFAULT_TRUSTED_DEVICES_URI;
        }

        @Override
        public String toString() {
            return "UrlBag[keys=" + urls.size() + "]";
        }
    }

    static final class CompanionAnisetteSnapshot implements AutoCloseable {
        private final WatchAnisetteCodec.AnisetteData anisetteData;
        private final byte[] localUserUuidHashUtf8;
        private final byte[] deviceIdUtf8;
        private final String clientInfo;
        private boolean destroyed;

        CompanionAnisetteSnapshot(
                WatchAnisetteCodec.AnisetteData anisetteData,
                byte[] localUserUuidHashUtf8,
                byte[] deviceIdUtf8,
                String clientInfo) {
            if (anisetteData == null) {
                throw new IllegalArgumentException("Missing companion Anisette data");
            }
            this.anisetteData = anisetteData;
            this.localUserUuidHashUtf8 = localUserUuidHashUtf8 == null ? null : localUserUuidHashUtf8.clone();
            this.deviceIdUtf8 = deviceIdUtf8 == null ? null : deviceIdUtf8.clone();
            this.clientInfo = clientInfo;
        }

        WatchAnisetteCodec.AnisetteData anisetteData() {
            return destroyed ? null : anisetteData;
        }

        WatchAnisetteCodec.AnisetteData copyAnisetteData() {
            if (destroyed) {
                throw new IllegalStateException("CompanionAnisetteSnapshot is destroyed");
            }
            return anisetteData.copy();
        }

        byte[] localUserUuidHashUtf8() {
            return destroyed || localUserUuidHashUtf8 == null ? null : localUserUuidHashUtf8.clone();
        }

        byte[] deviceIdUtf8() {
            return destroyed || deviceIdUtf8 == null ? null : deviceIdUtf8.clone();
        }

        String clientInfo() {
            return destroyed ? null : clientInfo;
        }

        void destroy() {
            destroyed = true;
            anisetteData.destroy();
            if (localUserUuidHashUtf8 != null) {
                Arrays.fill(localUserUuidHashUtf8, (byte) 0);
            }
            if (deviceIdUtf8 != null) {
                Arrays.fill(deviceIdUtf8, (byte) 0);
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "CompanionAnisetteSnapshot[values withheld]";
        }
    }

    // -------------------------------------------------------------------------
    // Strict SSRF & Host Validation
    // -------------------------------------------------------------------------

    static boolean isAllowedAppleHttpsUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getUserInfo() != null || uri.getRawFragment() != null) {
            return false;
        }
        String rawAuth = uri.getRawAuthority();
        if (rawAuth != null && rawAuth.indexOf('@') >= 0) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        String host = uri.getHost();
        if (host.isEmpty() || host.length() > 253) {
            return false;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        if (EXACT_ALLOWED_APPLE_HOSTS.contains(lower)) {
            return true;
        }
        return APPLE_SUBDOMAIN_PATTERN.matcher(lower).matches();
    }

    static boolean isAllowedCompanionAnisetteUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getUserInfo() != null || uri.getRawFragment() != null) {
            return false;
        }
        String rawAuth = uri.getRawAuthority();
        if (rawAuth != null && rawAuth.indexOf('@') >= 0) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return false;
        }
        return ShoesProxyCodec.isSafePublicProxyHost(uri.getHost());
    }

    // -------------------------------------------------------------------------
    // Production OkHttp Transport
    // -------------------------------------------------------------------------

    static HttpTransport defaultTransport() {
        return request -> {
            if (request == null) {
                throw new IllegalArgumentException("Missing HTTP request");
            }
            URI uri = request.uri();
            if (request.policy() == EndpointPolicy.APPLE_GSA) {
                if (!isAllowedAppleHttpsUri(uri)) {
                    throw new IOException("Blocked non-allowlisted Apple GSA URI");
                }
            } else {
                if (!isAllowedCompanionAnisetteUri(uri)) {
                    throw new IOException("Blocked non-public companion Anisette URI");
                }
            }

            OkHttpClient client = clientForHost(uri.getHost(), request.policy());
            byte[] reqBodyBytes = request.body();
            try {
                Request okHttpRequest = buildOkHttpRequest(request, reqBodyBytes);
                try (Response response = client.newCall(okHttpRequest).execute()) {
                    byte[] leafCertSha256 = extractLeafCertSha256(response.handshake());
                    Map<String, List<String>> respHeaders = response.headers().toMultimap();
                    byte[] respBody = null;
                    ResponseBody body = response.body();
                    try {
                        if (body != null) {
                            try (InputStream stream = body.byteStream()) {
                                respBody = readBounded(stream, request.maxResponseBytes());
                            }
                        } else {
                            respBody = new byte[0];
                        }
                        return new HttpResponse(
                                response.code(), respHeaders, respBody, leafCertSha256);
                    } finally {
                        if (respBody != null) {
                            Arrays.fill(respBody, (byte) 0);
                        }
                        if (leafCertSha256 != null) {
                            Arrays.fill(leafCertSha256, (byte) 0);
                        }
                    }
                }
            } finally {
                if (reqBodyBytes != null) {
                    Arrays.fill(reqBodyBytes, (byte) 0);
                }
            }
        };
    }

    static Request buildOkHttpRequest(HttpRequest request, byte[] reqBodyBytes) {
        Objects.requireNonNull(request, "Missing HTTP request");
        Request.Builder builder = new Request.Builder()
                .url(request.uri().toASCIIString());
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            for (String value : entry.getValue()) {
                builder.addHeader(entry.getKey(), value);
            }
        }
        if (request.policy() == EndpointPolicy.APPLE_GSA) {
            // Force a fresh socket per GSA request so Apple's 2-request keep-alive edge limit
            // never drops mid-flow requests on a reused HTTP/1.1 or HTTP/2 connection.
            builder.header("Connection", "close");
        }
        if ("GET".equals(request.method())) {
            builder.get();
        } else {
            MediaType mediaType = request.contentType() != null
                    ? MediaType.parse(request.contentType())
                    : null;
            byte[] payload = reqBodyBytes != null ? reqBodyBytes : new byte[0];
            builder.method(request.method(), RequestBody.create(payload, mediaType));
        }
        return builder.build();
    }

    static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        byte[] chunk = new byte[4096];
        try (BoundedXmlPlistParser.WipeableByteBuffer out =
                     new BoundedXmlPlistParser.WipeableByteBuffer(Math.min(maxBytes, 8192), maxBytes)) {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                if (n > 0) {
                    out.write(chunk, 0, n);
                }
            }
            return out.toExactByteArrayAndWipe();
        } finally {
            Arrays.fill(chunk, (byte) 0);
        }
    }

    private static byte[] extractLeafCertSha256(Handshake handshake) throws IOException {
        if (handshake == null) {
            return null;
        }
        List<Certificate> certs = handshake.peerCertificates();
        if (certs == null || certs.isEmpty()) {
            return null;
        }
        Certificate leaf = certs.get(0);
        if (!(leaf instanceof X509Certificate x509)) {
            return null;
        }
        byte[] encoded = null;
        try {
            encoded = x509.getEncoded();
            return DurableFileIo.newSha256().digest(encoded);
        } catch (CertificateEncodingException bad) {
            throw new IOException("Failed to encode peer leaf certificate", bad);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    static OkHttpClient clientForHost(String host, EndpointPolicy policy) throws IOException {
        Objects.requireNonNull(policy, "EndpointPolicy is required");
        WatchInternetRelaySession.SocksProxyConfig socksCfg =
                WatchInternetRelaySession.SocksProxyConfig.fromSystemProperties();
        Proxy socks = socksCfg.proxyFor(host);
        if (socks != null) {
            if (!ShoesProxyCodec.isSafePublicProxyHost(host)) {
                throw new IOException("Blocked non-public GSA host");
            }
            // Keep SAFE_PUBLIC_DNS so local DNS poisoning can never probe private/loopback IPs.
            return directClientForPolicy(policy).newBuilder()
                    .proxy(socks)
                    .build();
        }
        return directClientForPolicy(policy);
    }

    static OkHttpClient directClientForPolicy(EndpointPolicy policy) {
        Objects.requireNonNull(policy, "EndpointPolicy is required");
        if (policy == EndpointPolicy.APPLE_GSA) {
            OkHttpClient client = sharedAppleGsaDirectClient;
            if (client == null) {
                synchronized (AppleGsaHttpClient.class) {
                    client = sharedAppleGsaDirectClient;
                    if (client == null) {
                        client = AppleRootCaTrust.configureSsl(baseDirectClientBuilder())
                                .connectionPool(new ConnectionPool(0, 5, TimeUnit.MINUTES))
                                .build();
                        sharedAppleGsaDirectClient = client;
                    }
                }
            }
            return client;
        }
        OkHttpClient client = sharedSystemDirectClient;
        if (client == null) {
            synchronized (AppleGsaHttpClient.class) {
                client = sharedSystemDirectClient;
                if (client == null) {
                    client = baseDirectClientBuilder().build();
                    sharedSystemDirectClient = client;
                }
            }
        }
        return client;
    }

    private static OkHttpClient.Builder baseDirectClientBuilder() {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(NsurlSessionProxySession.SAFE_PUBLIC_DNS)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS);
    }

    // -------------------------------------------------------------------------
    // URL Bag Fetcher & Parser
    // -------------------------------------------------------------------------

    static UrlBag fetchUrlBag(
            HttpTransport transport,
            byte[] optionalAltDsidUtf8,
            String optionalUrlSwitchData,
            String clientInfo,
            byte[] deviceIdUtf8,
            String locale,
            String timeZone) throws IOException {
        if (transport == null) {
            throw new IllegalArgumentException("HttpTransport is required");
        }
        URI uri = buildLookupV2Uri(optionalAltDsidUtf8, optionalUrlSwitchData);
        if (!isAllowedAppleHttpsUri(uri)) {
            throw new IOException("Invalid URL bag lookup URI");
        }

        LinkedHashMap<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("User-Agent", List.of(APPLE_AUTHKIT_USER_AGENT));
        headers.put("Accept", List.of("*/*"));
        if (clientInfo != null && !clientInfo.isEmpty()) {
            headers.put("X-MMe-Client-Info", List.of(clientInfo));
        }
        if (deviceIdUtf8 != null && deviceIdUtf8.length > 0) {
            headers.put("X-Mme-Device-Id", List.of(new String(deviceIdUtf8, StandardCharsets.UTF_8)));
        }
        if (locale != null && !locale.isEmpty()) {
            headers.put("X-Apple-I-Locale", List.of(locale));
        }
        if (timeZone != null && !timeZone.isEmpty()) {
            headers.put("X-Apple-I-TimeZone", List.of(timeZone));
        }

        try (HttpRequest req = new HttpRequest(
                "GET", uri, EndpointPolicy.APPLE_GSA, headers, null, null, MAX_BAG_BYTES);
             HttpResponse resp = transport.execute(req)) {
            if (resp.statusCode() != 200) {
                throw new HttpStatusException(resp.statusCode(), "urlBag");
            }
            byte[] body = resp.body();
            try {
                return parseUrlBag(body);
            } finally {
                Arrays.fill(body, (byte) 0);
            }
        }
    }

    static UrlBag parseUrlBag(byte[] plistBytes) throws IOException {
        Object decoded = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                plistBytes, MAX_BAG_BYTES, 16, 4096);
        try {
            if (!(decoded instanceof Map<?, ?> root)) {
                throw new IOException("URL bag plist root is not a dictionary");
            }
            Object urlsObj = root.get("urls");
            if (!(urlsObj instanceof Map<?, ?> rawUrls)) {
                throw new IOException("URL bag plist is missing urls dictionary");
            }
            LinkedHashMap<String, URI> allowed = new LinkedHashMap<>();
            LinkedHashSet<String> rejected = new LinkedHashSet<>();
            for (Map.Entry<?, ?> entry : rawUrls.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isEmpty()) {
                    continue;
                }
                String urlText = null;
                Object val = entry.getValue();
                if (val instanceof String s) {
                    urlText = s.trim();
                } else if (val instanceof Map<?, ?> nested && nested.get("url") instanceof String s) {
                    urlText = s.trim();
                }
                if (urlText == null || urlText.isEmpty()) {
                    continue;
                }
                URI parsed;
                try {
                    parsed = URI.create(urlText).normalize();
                } catch (IllegalArgumentException bad) {
                    rejected.add(key);
                    if (CRITICAL_BAG_KEYS.contains(key)) {
                        throw new IOException("Invalid URL in GSA bag for critical key");
                    }
                    continue;
                }
                if (!isAllowedAppleHttpsUri(parsed)) {
                    rejected.add(key);
                    if (CRITICAL_BAG_KEYS.contains(key)) {
                        throw new IOException("Blocked non-Apple URL in GSA bag for critical key");
                    }
                    continue;
                }
                allowed.put(key, parsed);
            }
            return new UrlBag(allowed, rejected);
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(decoded);
        }
    }

    static URI buildLookupV2Uri(byte[] optionalAltDsidUtf8, String optionalUrlSwitchData) {
        StringBuilder sb = new StringBuilder(LOOKUP_V2_BASE);
        if (optionalAltDsidUtf8 != null && optionalAltDsidUtf8.length > 0) {
            sb.append('/');
            appendPercentEncoded(sb, optionalAltDsidUtf8);
        }
        if (optionalUrlSwitchData != null && !optionalUrlSwitchData.isEmpty()) {
            byte[] switchBytes = optionalUrlSwitchData.getBytes(StandardCharsets.UTF_8);
            try {
                sb.append("?idata=");
                appendPercentEncoded(sb, switchBytes);
            } finally {
                Arrays.fill(switchBytes, (byte) 0);
            }
        }
        return URI.create(sb.toString());
    }

    private static void appendPercentEncoded(StringBuilder sb, byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            boolean unreserved = (b >= 'A' && b <= 'Z')
                    || (b >= 'a' && b <= 'z')
                    || (b >= '0' && b <= '9')
                    || b == '-'
                    || b == '.'
                    || b == '_'
                    || b == '~';
            if (unreserved) {
                sb.append((char) b);
            } else {
                sb.append('%');
                sb.append(UPPER_HEX[b >>> 4]);
                sb.append(UPPER_HEX[b & 0x0F]);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Safe BoundedJson Wrapper & Optional Companion Anisette Client
    // -------------------------------------------------------------------------

    static Object decodeJsonBounded(byte[] rawBytes, int maxBytes, int maxNodes) throws IOException {
        if (rawBytes == null || rawBytes.length == 0 || maxBytes <= 0) {
            throw new IOException("Invalid JSON response size");
        }
        boolean hasBom = rawBytes.length >= 3
                && (rawBytes[0] & 0xFF) == 0xEF
                && (rawBytes[1] & 0xFF) == 0xBB
                && (rawBytes[2] & 0xFF) == 0xBF;
        int effectiveLen = hasBom ? (rawBytes.length - 3) : rawBytes.length;
        if (effectiveLen == 0 || effectiveLen > maxBytes) {
            throw new IOException("JSON response exceeds size bound");
        }
        byte[] slice = hasBom ? Arrays.copyOfRange(rawBytes, 3, rawBytes.length) : rawBytes;
        try {
            return BoundedJson.decode(slice, maxBytes, maxNodes);
        } catch (IllegalArgumentException bad) {
            throw new IOException("Invalid JSON response");
        } finally {
            if (hasBom) {
                Arrays.fill(slice, (byte) 0);
            }
        }
    }

    static CompanionAnisetteSnapshot fetchCompanionAnisette(
            URI endpointUri, HttpTransport transport) throws IOException {
        if (transport == null) {
            throw new IllegalArgumentException("HttpTransport is required");
        }
        if (!isAllowedCompanionAnisetteUri(endpointUri)) {
            throw new IOException("Blocked companion Anisette URI");
        }
        Map<String, List<String>> headers = Map.of("Accept", List.of("application/json"));
        try (HttpRequest req = new HttpRequest(
                "GET",
                endpointUri,
                EndpointPolicy.COMPANION_ANISETTE,
                headers,
                null,
                null,
                MAX_COMPANION_ANISETTE_BYTES);
             HttpResponse resp = transport.execute(req)) {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new HttpStatusException(resp.statusCode(), "companionAnisette");
            }
            byte[] body = resp.body();
            try {
                return parseCompanionAnisetteJson(body);
            } finally {
                Arrays.fill(body, (byte) 0);
            }
        }
    }

    static CompanionAnisetteSnapshot parseCompanionAnisetteJson(byte[] jsonBytes) throws IOException {
        Object decoded = decodeJsonBounded(jsonBytes, MAX_COMPANION_ANISETTE_BYTES, 256);
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new IOException("Companion Anisette JSON root is not an object");
        }
        byte[] otpBytes = null;
        byte[] midBytes = null;
        byte[] luBytes = null;
        byte[] devIdBytes = null;
        WatchAnisetteCodec.AnisetteData anisette = null;
        boolean ok = false;
        try {
            otpBytes = requireUtf8HeaderField(map, "X-Apple-I-MD");
            midBytes = requireUtf8HeaderField(map, "X-Apple-I-MD-M");
            long rinfo = parseRoutingInfoField(map.get("X-Apple-I-MD-RINFO"));

            luBytes = optionalUtf8HeaderField(map, "X-Apple-I-MD-LU");
            devIdBytes = optionalUtf8HeaderField(map, "X-Mme-Device-Id");
            String clientInfo = null;
            Object rawClientInfo = map.get("X-MMe-Client-Info");
            if (rawClientInfo != null) {
                if (!(rawClientInfo instanceof String s)
                        || s.isEmpty()
                        || s.length() > MAX_HEADER_FIELD_BYTES
                        || BridgeCodecSupport.hasControlChar(s)) {
                    throw new IOException("Invalid companion Anisette client info");
                }
                clientInfo = s;
            }

            anisette = new WatchAnisetteCodec.AnisetteData(midBytes, otpBytes, rinfo);
            CompanionAnisetteSnapshot snapshot = new CompanionAnisetteSnapshot(
                    anisette, luBytes, devIdBytes, clientInfo);
            ok = true;
            return snapshot;
        } finally {
            if (otpBytes != null) Arrays.fill(otpBytes, (byte) 0);
            if (midBytes != null) Arrays.fill(midBytes, (byte) 0);
            if (luBytes != null) Arrays.fill(luBytes, (byte) 0);
            if (devIdBytes != null) Arrays.fill(devIdBytes, (byte) 0);
            if (!ok && anisette != null) {
                anisette.destroy();
            }
        }
    }

    private static byte[] requireUtf8HeaderField(Map<?, ?> map, String key) throws IOException {
        Object val = map.get(key);
        if (!(val instanceof String text) || text.isEmpty() || BridgeCodecSupport.hasControlChar(text)) {
            throw new IOException("Missing or invalid companion Anisette field");
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > MAX_HEADER_FIELD_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IOException("Companion Anisette field exceeds size bound");
        }
        return utf8;
    }

    private static byte[] optionalUtf8HeaderField(Map<?, ?> map, String key) throws IOException {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        if (!(val instanceof String text) || BridgeCodecSupport.hasControlChar(text)) {
            throw new IOException("Invalid optional companion Anisette field");
        }
        if (text.isEmpty()) {
            return null;
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_HEADER_FIELD_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IOException("Optional companion Anisette field exceeds size bound");
        }
        return utf8;
    }

    private static long parseRoutingInfoField(Object raw) throws IOException {
        if (raw instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                throw new IOException("Empty X-Apple-I-MD-RINFO");
            }
            try {
                return Long.parseUnsignedLong(trimmed);
            } catch (NumberFormatException bad) {
                throw new IOException("Invalid unsigned X-Apple-I-MD-RINFO");
            }
        }
        if (raw instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d)
                    || d < 0.0
                    || d > (double) BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || Math.rint(d) != d) {
                throw new IOException("Invalid or imprecise numeric X-Apple-I-MD-RINFO");
            }
            return (long) d;
        }
        throw new IOException("Missing X-Apple-I-MD-RINFO");
    }
}
