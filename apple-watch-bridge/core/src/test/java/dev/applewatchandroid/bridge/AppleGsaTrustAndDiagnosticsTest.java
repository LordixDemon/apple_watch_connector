package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.junit.Test;

/**
 * Unit tests for Apple Root CA unified TLS trust ({@link AppleRootCaTrust}), OkHttp policy
 * isolation ({@link AppleGsaHttpClient}), AuthKit {@code User-Agent}/{@code Accept} headers and
 * {@code trustedDeviceSecondaryAuth} bag resolution, {@link AppleGsaHttpClient.HttpStatusException},
 * and zero-secret structured diagnostics in {@link AppleAccountAuthCoordinator}.
 */
public final class AppleGsaTrustAndDiagnosticsTest {

    // -------------------------------------------------------------------------
    // 1. AppleRootCaTrust & Policy-Scoped OkHttpClient Isolation
    // -------------------------------------------------------------------------

    @Test
    public void appleRootCaTrustUnifiedPlatformTrustManagerAndPolicyIsolation() throws Exception {
        List<X509Certificate> appleRoots = AppleRootCaTrust.appleRootCertificates();
        List<String> expectedFps = AppleRootCaTrust.expectedFingerprints();
        assertEquals(3, appleRoots.size());
        assertEquals(3, expectedFps.size());
        assertEquals(AppleRootCaTrust.SHA256_APPLE_ROOT_CA_G1, expectedFps.get(0));
        assertEquals(AppleRootCaTrust.SHA256_APPLE_ROOT_CA_G2, expectedFps.get(1));
        assertEquals(AppleRootCaTrust.SHA256_APPLE_ROOT_CA_G3, expectedFps.get(2));
        for (int i = 0; i < 3; i++) {
            assertEquals(expectedFps.get(i), AppleRootCaTrust.sha256Hex(appleRoots.get(i)));
        }

        // Fail-closed check: tampered expected fingerprint must throw IllegalStateException.
        String validG3B64 = Base64.getEncoder().encodeToString(appleRoots.get(2).getEncoded());
        assertThrows(IllegalStateException.class, () -> AppleRootCaTrust.decodeAndVerifyCert(
                validG3B64, "0000000000000000000000000000000000000000000000000000000000000000"));

        // Combined TrustManager must be a real platform X509ExtendedTrustManager (NOT a custom wrapper).
        X509TrustManager combinedTm = AppleRootCaTrust.trustManager();
        assertNotNull(combinedTm);
        assertNotNull(AppleRootCaTrust.sslSocketFactory());
        assertTrue("Combined TrustManager must be a real platform X509ExtendedTrustManager",
                combinedTm instanceof X509ExtendedTrustManager);

        // Verify combined TrustManager contains BOTH all platform default issuers AND all 3 Apple Root CAs.
        TrustManagerFactory platformTmf = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        platformTmf.init((KeyStore) null);
        X509TrustManager platformTm = null;
        for (TrustManager tm : platformTmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager x) {
                platformTm = x;
                break;
            }
        }
        assertNotNull(platformTm);
        Set<String> platformFps = fingerprintSet(platformTm.getAcceptedIssuers());
        assertFalse("Platform trust store must be non-empty", platformFps.isEmpty());

        Set<String> combinedFps = fingerprintSet(combinedTm.getAcceptedIssuers());
        assertTrue("Combined trust store must include all platform system CAs",
                combinedFps.containsAll(platformFps));
        for (String appleFp : expectedFps) {
            assertTrue("Combined trust store must include Apple Root CA " + appleFp,
                    combinedFps.contains(appleFp));
        }

        // Untrusted self-signed X.509 certificate must be rejected by the combined TrustManager.
        X509Certificate untrustedSelfSigned = generateUntrustedSelfSignedEcCert();
        assertThrows(CertificateException.class, () ->
                combinedTm.checkServerTrusted(new X509Certificate[]{untrustedSelfSigned}, "ECDHE_ECDSA"));

        // Policy-scoped OkHttpClients: APPLE_GSA uses AppleRootCaTrust with default strict HostnameVerifier;
        // COMPANION_ANISETTE uses unmodified platform trust store (no bundled Apple Root CAs added).
        OkHttpClient appleClient = AppleGsaHttpClient.directClientForPolicy(
                AppleGsaHttpClient.EndpointPolicy.APPLE_GSA);
        OkHttpClient companionClient = AppleGsaHttpClient.directClientForPolicy(
                AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE);
        OkHttpClient vanillaClient = new OkHttpClient();

        assertSame(combinedTm, appleClient.x509TrustManager());
        assertSame(AppleRootCaTrust.sslSocketFactory(), appleClient.sslSocketFactory());
        assertEquals(vanillaClient.hostnameVerifier().getClass(), appleClient.hostnameVerifier().getClass());
        assertNotSame("APPLE_GSA must use its own dedicated zero-idle ConnectionPool",
                appleClient.connectionPool(), companionClient.connectionPool());
        assertEquals(0, appleClient.connectionPool().idleConnectionCount());

        assertNotSame(combinedTm, companionClient.x509TrustManager());
        assertNotSame(AppleRootCaTrust.sslSocketFactory(), companionClient.sslSocketFactory());
        Set<String> companionFps = fingerprintSet(companionClient.x509TrustManager().getAcceptedIssuers());
        assertEquals(platformFps, companionFps);
        if (!platformFps.contains(expectedFps.get(0))) {
            assertThrows(CertificateException.class, () ->
                    companionClient.x509TrustManager().checkServerTrusted(
                            new X509Certificate[]{appleRoots.get(0)}, "RSA"));
        }

        // Verify clientForHost preserves policy isolation on both direct and SOCKS-proxied paths.
        String prevSocksProxy = System.getProperty(WatchInternetRelaySession.SOCKS_PROXY_PROPERTY);
        String prevProxyHosts = System.getProperty(WatchInternetRelaySession.PROXY_HOSTS_PROPERTY);
        try {
            System.clearProperty(WatchInternetRelaySession.SOCKS_PROXY_PROPERTY);
            System.clearProperty(WatchInternetRelaySession.PROXY_HOSTS_PROPERTY);
            assertSame(appleClient, AppleGsaHttpClient.clientForHost(
                    "gsa.apple.com", AppleGsaHttpClient.EndpointPolicy.APPLE_GSA));
            assertSame(companionClient, AppleGsaHttpClient.clientForHost(
                    "anisette.example.org", AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE));

            System.setProperty(WatchInternetRelaySession.SOCKS_PROXY_PROPERTY, "127.0.0.1:1080");
            System.setProperty(WatchInternetRelaySession.PROXY_HOSTS_PROPERTY,
                    "gsa.apple.com,anisette.example.org");
            OkHttpClient proxiedApple = AppleGsaHttpClient.clientForHost(
                    "gsa.apple.com", AppleGsaHttpClient.EndpointPolicy.APPLE_GSA);
            OkHttpClient proxiedCompanion = AppleGsaHttpClient.clientForHost(
                    "anisette.example.org", AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE);

            assertNotSame(appleClient, proxiedApple);
            assertNotNull(proxiedApple.proxy());
            assertEquals(Proxy.Type.SOCKS, proxiedApple.proxy().type());
            assertSame(AppleRootCaTrust.sslSocketFactory(), proxiedApple.sslSocketFactory());
            assertSame(combinedTm, proxiedApple.x509TrustManager());
            assertSame("SOCKS-proxied APPLE_GSA client must inherit the non-pooling ConnectionPool",
                    appleClient.connectionPool(), proxiedApple.connectionPool());
            assertEquals(0, proxiedApple.connectionPool().idleConnectionCount());

            assertNotSame(companionClient, proxiedCompanion);
            assertNotNull(proxiedCompanion.proxy());
            assertEquals(Proxy.Type.SOCKS, proxiedCompanion.proxy().type());
            assertSame(companionClient.connectionPool(), proxiedCompanion.connectionPool());
            assertNotSame(proxiedApple.connectionPool(), proxiedCompanion.connectionPool());
            assertNotSame(AppleRootCaTrust.sslSocketFactory(), proxiedCompanion.sslSocketFactory());
            assertNotSame(combinedTm, proxiedCompanion.x509TrustManager());
            Set<String> proxiedCompanionFps =
                    fingerprintSet(proxiedCompanion.x509TrustManager().getAcceptedIssuers());
            assertEquals(platformFps, proxiedCompanionFps);
        } finally {
            restoreProperty(WatchInternetRelaySession.SOCKS_PROXY_PROPERTY, prevSocksProxy);
            restoreProperty(WatchInternetRelaySession.PROXY_HOSTS_PROPERTY, prevProxyHosts);
        }
    }

    // -------------------------------------------------------------------------
    // 2. AuthKit User-Agent, Accept, cpd Purity & trustedDeviceSecondaryAuth
    // -------------------------------------------------------------------------

    @Test
    public void userAgentPresentOnAllGsaRequestsAbsentFromCpdAndSecondaryAuthUsesTrustedDeviceSecondaryAuth()
            throws Exception {
        assertTrue("APPLE_AUTHKIT_USER_AGENT must be a modern akd/CFNetwork 3860+ UA",
                AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT.startsWith("akd/1.0 CFNetwork/3860."));
        assertFalse("Must not use legacy WAF-blocked CFNetwork/1404 or Darwin/22 UA",
                AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT.contains("CFNetwork/1404")
                        || AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT.contains("CFNetwork/1498")
                        || AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT.contains("Darwin/22")
                        || AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT.contains("Darwin/23"));

        // Direct unit check on AppleGsaProtocolSupport: User-Agent in HTTP headers, ABSENT in cpd.
        WatchAnisetteCodec.AnisetteData anis = new WatchAnisetteCodec.AnisetteData(
                "MID-UA".getBytes(StandardCharsets.UTF_8),
                "OTP-UA".getBytes(StandardCharsets.UTF_8),
                17106176L);
        byte[] devUuid = "AAAA1111-BBBB-4CCC-8DDD-EEEE22223333".getBytes(StandardCharsets.UTF_8);
        byte[] luHash = AppleGsaProtocolSupport.computeUpperSha256HexUtf8(devUuid);
        try {
            Map<String, List<String>> hdrs = AppleGsaProtocolSupport.buildAuthKitHeaders(
                    devUuid, luHash, null, null, null, null, Map.of(),
                    anis, null, AppleGsaAuthSession.DEFAULT_COMPANION_CLIENT_INFO,
                    "en_US", "UTC", 1_760_000_000_000L, false);
            assertEquals(List.of(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT), hdrs.get("User-Agent"));

            Map<String, Object> cpd = AppleGsaProtocolSupport.buildCpd(
                    devUuid, luHash, null, anis, null,
                    AppleGsaAuthSession.DEFAULT_COMPANION_CLIENT_INFO,
                    "en_US", "UTC", 1_760_000_000_000L);
            assertFalse("cpd must NEVER contain User-Agent", cpd.containsKey("User-Agent"));
            assertFalse("cpd must NEVER contain lowercase user-agent", cpd.containsKey("user-agent"));
        } finally {
            anis.destroy();
        }

        // Direct fetchUrlBag header check: User-Agent + Accept: */*.
        AtomicReference<Map<String, List<String>>> bagReqHeaders = new AtomicReference<>();
        AppleGsaHttpClient.UrlBag fetchedBag = AppleGsaHttpClient.fetchUrlBag(
                req -> {
                    bagReqHeaders.set(req.headers());
                    byte[] bagBytes = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("urls", Map.of(
                                    "gsService", "https://gsa.apple.com/grandslam/GsService2",
                                    "validateCode", "https://gsa.apple.com/grandslam/GsService2/validate",
                                    "trustedDeviceSecondaryAuth", "https://gsas.apple.com/auth/verify/trusteddevice",
                                    "trustedDevices", "https://gsa.apple.com/appleid/account/manage/security/devices")),
                            8192, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bagBytes, null);
                },
                null, null, AppleGsaAuthSession.DEFAULT_COMPANION_CLIENT_INFO, devUuid, "en_US", "UTC");
        assertEquals(List.of(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT), bagReqHeaders.get().get("User-Agent"));
        assertEquals(List.of("*/*"), bagReqHeaders.get().get("Accept"));
        assertEquals(URI.create("https://gsas.apple.com/auth/verify/trusteddevice"),
                fetchedBag.trustedDevicesUrl());

        // End-to-end session verifying User-Agent on EVERY call (bag, init, complete, trigger 2FA,
        // submitTrustedDeviceCode POST, requestSmsCode, apptokens), NO User-Agent in any cpd,
        // Accept: */* on POST validateCode, and triggerTrustedDeviceChallenge routing to
        // trustedDeviceSecondaryAuth (https://gsas.apple.com/auth/verify/trusteddevice) instead of
        // trustedDevices (https://gsa.apple.com/appleid/account/manage/security/devices)!
        byte[] leafCert = DurableFileIo.newSha256().digest("ua-test-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x42);
        char[] user = "ua.check@icloud.test".toCharArray();
        char[] pass = "UaCheckPass#1!".toCharArray();

        RecordingGsaTransport transport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                     () -> new WatchAnisetteCodec.AnisetteData(
                             "MID-REC".getBytes(StandardCharsets.UTF_8),
                             "OTP-REC".getBytes(StandardCharsets.UTF_8),
                             17106176L),
                     null,
                     null,
                     devUuid,
                     null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), transport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(user, pass);
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);

            List<AppleGsaAuthSession.TrustedPhoneNumber> phones = session.triggerTrustedDeviceChallenge();
            assertEquals(1, phones.size());
            assertEquals(
                    URI.create("https://gsas.apple.com/auth/verify/trusteddevice"),
                    transport.lastTrustedChallengeUri);

            session.requestSmsCode(1);
            session.submitTrustedDeviceCode("654321".toCharArray());
            session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));

            assertEquals("POST", transport.lastValidateMethod);
            assertEquals(List.of("*/*"), transport.lastValidateAcceptHeader);
            assertTrue("Should have recorded all GSA HTTP calls", transport.recordedRequests.size() >= 7);
            for (RecordedCall call : transport.recordedRequests) {
                assertEquals("Missing AuthKit User-Agent on " + call.uri,
                        List.of(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT),
                        call.headers.get("User-Agent"));
            }
            assertEquals("Should have recorded cpd for init, complete, and apptokens",
                    3, transport.recordedCpds.size());
            for (Map<?, ?> cpd : transport.recordedCpds) {
                assertFalse("cpd must NEVER contain User-Agent", cpd.containsKey("User-Agent"));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. HttpStatusException Exact Status & Safe Endpoint Tag
    // -------------------------------------------------------------------------

    @Test
    public void httpStatusExceptionCarriesExactStatusAndSafeEndpointTag() {
        AppleGsaHttpClient.HttpStatusException bagEx = assertThrows(
                AppleGsaHttpClient.HttpStatusException.class,
                () -> AppleGsaHttpClient.fetchUrlBag(
                        req -> new AppleGsaHttpClient.HttpResponse(401, Map.of(), new byte[0], null),
                        "SECRET_ALTDSID_999".getBytes(StandardCharsets.UTF_8),
                        "SECRET_SWITCH_TOKEN",
                        null, null, null, null));
        assertEquals(401, bagEx.statusCode());
        assertEquals("urlBag", bagEx.endpointTag());
        assertFalse(bagEx.getMessage().contains("SECRET_ALTDSID_999"));
        assertFalse(bagEx.getMessage().contains("SECRET_SWITCH_TOKEN"));
        assertFalse(bagEx.getMessage().contains("https://"));

        AppleGsaHttpClient.HttpStatusException compEx = assertThrows(
                AppleGsaHttpClient.HttpStatusException.class,
                () -> AppleGsaHttpClient.fetchCompanionAnisette(
                        URI.create("https://anisette.example.org/v1?key=SECRET_COMPANION_KEY"),
                        req -> new AppleGsaHttpClient.HttpResponse(503, Map.of(), new byte[0], null)));
        assertEquals(503, compEx.statusCode());
        assertEquals("companionAnisette", compEx.endpointTag());
        assertFalse(compEx.getMessage().contains("SECRET_COMPANION_KEY"));
        assertFalse(compEx.getMessage().contains("anisette.example.org"));
    }

    // -------------------------------------------------------------------------
    // 4. AppleAccountAuthCoordinator Zero-Secret Diagnostics
    // -------------------------------------------------------------------------

    @Test
    public void coordinatorDiagnosticLoggerEmitsSafeStructuredMetadataAndLeaksZeroSecrets()
            throws Exception {
        final String secretEmail = "alice.secret@icloud.test";
        final String secretPass = "SuperSecretPass!99";
        final String secretCompUrl = "https://anisette.example.org/v1?secret=COMP_URL_TOK";
        final String secretVaultMsg = "SECRET_VAULT_MSG_XYZ";
        final String secretCertMsg = "SECRET_CERT_MSG";
        final String secretInnerMsg = "SECRET_INNER_MSG";
        final String secretRootMsg = "SECRET_ROOT_MSG";
        final String secretOuterWrapperMsg = "secret-outer-wrapper";
        final String secretBadCode = "123456";
        final String secretGoodCode = "654321";

        CopyOnWriteArrayList<String> diagLogs = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        AtomicBoolean failVaultLoad = new AtomicBoolean(true);
        AtomicBoolean failVaultSave = new AtomicBoolean(false);
        AtomicBoolean failVaultClear = new AtomicBoolean(true);

        AppleAccountAuthCoordinator.VaultBackend vault = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override
            public AppleAccountVaultCodec.VaultRecord load() throws Exception {
                if (failVaultLoad.get()) {
                    throw new IOException(secretVaultMsg);
                }
                return null;
            }

            @Override
            public void save(AppleAccountVaultCodec.VaultRecord record) throws Exception {
                if (failVaultSave.get()) {
                    throw new IOException("SECRET_SAVE_MSG");
                }
            }

            @Override
            public void clear() throws Exception {
                if (failVaultClear.get()) {
                    throw new IOException("SECRET_CLEAR_MSG");
                }
            }
        };

        AtomicBoolean watchConnected = new AtomicBoolean(true);
        AtomicBoolean failWatchAk = new AtomicBoolean(false);
        AppleAccountAuthCoordinator.WatchMaterialProvider watch =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override
                    public boolean isWatchConnected() {
                        return watchConnected.get();
                    }

                    @Override
                    public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs)
                            throws IOException {
                        if (failWatchAk.get()) {
                            throw new IOException("ANISETTE_TIMEOUT");
                        }
                        return new WatchAccountsInfoCodec.WatchAkDevice(
                                "UDID-DIAG".getBytes(StandardCharsets.UTF_8),
                                null,
                                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>"
                                        .getBytes(StandardCharsets.UTF_8),
                                null, null, null, null, null, "en_US", null, null, null, 1L);
                    }

                    @Override
                    public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs)
                            throws IOException {
                        return new WatchAnisetteCodec.AnisetteData(
                                "MID-DIAG".getBytes(StandardCharsets.UTF_8),
                                "OTP-DIAG".getBytes(StandardCharsets.UTF_8),
                                17106176L);
                    }
                };

        byte[] leafCert = DurableFileIo.newSha256().digest("diag-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x55);
        RecordingGsaTransport baseTransport = new RecordingGsaTransport(
                secretEmail.toCharArray(), secretPass.toCharArray(), leafCert, sk, true);

        AtomicReference<AppleGsaHttpClient.HttpTransport> activeTransport = new AtomicReference<>(baseTransport);
        AppleGsaHttpClient.HttpTransport dispatchTransport = req -> activeTransport.get().execute(req);

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault, watch, snapshots::add, dispatchTransport,
                System::currentTimeMillis, new SecureRandom(), diagLogs::add)) {

            // (a) refreshFromVault VAULT_UNAVAILABLE
            coord.refreshFromVaultAsync();
            awaitSnapshot(snapshots, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "VAULT_UNAVAILABLE".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=refreshFromVault")
                            && l.contains("error=VAULT_UNAVAILABLE")
                            && l.contains("cause=IOException")
                            && l.endsWith("; values logged=false.")));
            failVaultLoad.set(false);

            // (b) WATCH_DIRECT resolveAnisetteSources failure
            failWatchAk.set(true);
            int beforeWatchFail = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, beforeWatchFail,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "ANISETTE_TIMEOUT".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=resolveAnisetteSources")
                            && l.contains("error=ANISETTE_TIMEOUT")
                            && l.contains("cause=IOException")));
            failWatchAk.set(false);
            watchConnected.set(false);

            // (c) beginSignIn HTTP 401 on urlBag -> HttpStatusException with endpoint=urlBag httpStatus=401
            activeTransport.set(req -> new AppleGsaHttpClient.HttpResponse(401, Map.of(), new byte[0], null));
            int before401 = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "companion_proxied", secretCompUrl).accepted());
            awaitSnapshotAfter(snapshots, before401,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "NETWORK_ERROR".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=NETWORK_ERROR")
                            && l.contains("cause=HttpStatusException")
                            && l.contains("endpoint=urlBag")
                            && l.contains("httpStatus=401")));

            // (c2) beginSignIn wrapped HttpStatusException -> cause-unwrapping loop emits
            //      cause=IOException rootCause=HttpStatusException endpoint=companionAnisette httpStatus=502
            //      and NEVER leaks the outer exception message.
            activeTransport.set(req -> {
                throw new IOException(
                        secretOuterWrapperMsg,
                        new AppleGsaHttpClient.HttpStatusException(502, "companionAnisette"));
            });
            int beforeWrappedHse = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "companion_proxied", secretCompUrl).accepted());
            awaitSnapshotAfter(snapshots, beforeWrappedHse,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "NETWORK_ERROR".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=NETWORK_ERROR")
                            && l.contains("cause=IOException")
                            && l.contains("rootCause=HttpStatusException")
                            && l.contains("endpoint=companionAnisette")
                            && l.contains("httpStatus=502")
                            && l.endsWith("; values logged=false.")));

            // (d) beginSignIn chained SSLHandshakeException -> cause + rootCause, ZERO exception messages
            activeTransport.set(req -> {
                SSLHandshakeException ssl = new SSLHandshakeException(secretCertMsg);
                ssl.initCause(new IOException(secretInnerMsg, new CertificateException(secretRootMsg)));
                throw ssl;
            });
            int beforeSsl = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "companion_proxied", secretCompUrl).accepted());
            awaitSnapshotAfter(snapshots, beforeSsl,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "NETWORK_ERROR".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=NETWORK_ERROR")
                            && l.contains("cause=SSLHandshakeException")
                            && l.contains("rootCause=CertificateException")));

            // (d2) beginSignIn Apple INVALID_CREDENTIALS (-22406) -> appleEc=-22406 httpStatus=200
            baseTransport.injectCompleteErrorOnce = -22406L;
            activeTransport.set(baseTransport);
            int beforeBadCreds = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "companion_proxied", secretCompUrl).accepted());
            awaitSnapshotAfter(snapshots, beforeBadCreds,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "INVALID_CREDENTIALS".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=INVALID_CREDENTIALS")
                            && l.contains("cause=AuthException")
                            && l.contains("httpStatus=200")
                            && l.contains("appleEc=-22406")));

            // (e) beginSignIn -> 2FA required where auto-triggered challenge returns HTTP 500
            //     (previously swallowed catch!), then wrong 2FA code (-21669), then valid code where
            //     com.apple.gs.pb.auth apptokens returns -20101 and vault.save fails!
            baseTransport.failTrustedChallengeOnceWith500 = true;
            baseTransport.rejectPassbookAppToken = true;
            failVaultSave.set(true);
            activeTransport.set(baseTransport);

            int before2fa = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "companion_proxied", secretCompUrl).accepted());
            // Wait for the SECOND AWAITING_TWO_FACTOR snapshot (emitted AFTER auto-trigger completes
            // and opInFlight is cleared to false).
            awaitCountAfter(snapshots, before2fa,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                    2);
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=autoTriggerTwoFactor")
                            && l.contains("error=SERVER_ERROR")
                            && l.contains("cause=AuthException")
                            && l.contains("httpStatus=500")));

            // Wrong 2FA code -> INVALID_SECOND_FACTOR_CODE with appleEc=-21669
            int beforeWrong2fa = snapshots.size();
            assertTrue(coord.submitTwoFactorCode(secretBadCode.getBytes(StandardCharsets.UTF_8)).accepted());
            awaitSnapshotAfter(snapshots, beforeWrong2fa,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && "INVALID_SECOND_FACTOR_CODE".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=submitTwoFactorCode")
                            && l.contains("error=INVALID_SECOND_FACTOR_CODE")
                            && l.contains("appleEc=-21669")));

            // Valid 2FA code -> Passbook apptoken rejected (-20101) logged with token=com.apple.gs.pb.auth,
            // then vault.save fails -> VAULT_SAVE_FAILED logged!
            int beforeGood2fa = snapshots.size();
            assertTrue(coord.submitTwoFactorCode(secretGoodCode.getBytes(StandardCharsets.UTF_8)).accepted());
            awaitSnapshotAfter(snapshots, beforeGood2fa,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "VAULT_SAVE_FAILED".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=fetchAppTokens")
                            && l.contains("error=INVALID_CREDENTIALS")
                            && l.contains("appleEc=-20101")
                            && l.contains("token=com.apple.gs.pb.auth")));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=saveVault")
                            && l.contains("error=VAULT_SAVE_FAILED")
                            && l.contains("cause=IOException")));

            // (f) signOut VAULT_CLEAR_FAILED
            int beforeSignOut = snapshots.size();
            assertTrue(coord.signOut().accepted());
            awaitSnapshotAfter(snapshots, beforeSignOut,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "VAULT_CLEAR_FAILED".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=signOut")
                            && l.contains("error=VAULT_CLEAR_FAILED")
                            && l.contains("cause=IOException")));
        }

        // Strict zero-secret / zero-PII audit across EVERY emitted diagnostic line.
        assertFalse("Expected diagnostic log entries", diagLogs.isEmpty());
        List<String> forbidden = List.of(
                secretEmail,
                secretPass,
                secretCompUrl,
                "COMP_URL_TOK",
                "anisette.example.org",
                secretBadCode,
                secretGoodCode,
                secretVaultMsg,
                secretCertMsg,
                secretInnerMsg,
                secretRootMsg,
                secretOuterWrapperMsg,
                "SECRET_SAVE_MSG",
                "SECRET_CLEAR_MSG",
                "gs-master-diag",
                "pet-header-diag",
                "plt-diag-secret",
                "idms-diag-secret");
        for (String line : diagLogs) {
            assertTrue("Diagnostic line must end with '; values logged=false.': " + line,
                    line.endsWith("; values logged=false."));
            for (String secret : forbidden) {
                assertFalse("Diagnostic line leaked forbidden text '" + secret + "': " + line,
                        line.contains(secret));
            }
        }

        // Verify a throwing diagnosticLogger never breaks coordinator state transitions.
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> resilientSnaps = new CopyOnWriteArrayList<>();
        failVaultLoad.set(true);
        try (AppleAccountAuthCoordinator resilient = new AppleAccountAuthCoordinator(
                vault, watch, resilientSnaps::add, dispatchTransport,
                System::currentTimeMillis, new SecureRandom(),
                line -> {
                    throw new RuntimeException("simulated logger failure");
                })) {
            resilient.refreshFromVaultAsync();
            awaitSnapshot(resilientSnaps, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "VAULT_UNAVAILABLE".equals(s.errorCode()));
        }
    }

    // -------------------------------------------------------------------------
    // 5. Non-Plist HTTP 503 & Non-2xx Handling Across All 5 GSA Call Sites
    // -------------------------------------------------------------------------

    @Test
    public void nonPlistHttp503AndNon2xxHtmlHandledCleanlyAcrossAllFiveCallSites() throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("html-err-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x3A);
        byte[] devUuid = "BBBB1111-CCCC-4DDD-8EEE-FFFF22223333".getBytes(StandardCharsets.UTF_8);
        char[] user = "html.err@icloud.test".toCharArray();
        char[] pass = "HtmlErrPass!23".toCharArray();
        byte[] html503 = "<html><body>503 Service Unavailable</body></html>".getBytes(StandardCharsets.UTF_8);
        byte[] html403 = "<html><body>403 Forbidden</body></html>".getBytes(StandardCharsets.UTF_8);
        byte[] html500 = "<html><body>500 Internal Server Error</body></html>".getBytes(StandardCharsets.UTF_8);

        AppleGsaAuthSession.AnisetteSource anisSource = () -> new WatchAnisetteCodec.AnisetteData(
                "MID-HTML".getBytes(StandardCharsets.UTF_8),
                "OTP-HTML".getBytes(StandardCharsets.UTF_8),
                17106176L);

        // (a) o="init": HTTP 503 HTML -> SERVER_BACKOFF (503); HTTP 403 HTML -> HttpStatusException(403, gsInit)
        RecordingGsaTransport base = new RecordingGsaTransport(user, pass, leafCert, sk, true);
        AtomicReference<AppleGsaHttpClient.HttpResponse> nextGsOverride = new AtomicReference<>();
        AppleGsaHttpClient.HttpTransport overrideTransport = req -> {
            if ("/grandslam/GsService2".equals(req.uri().getPath())) {
                AppleGsaHttpClient.HttpResponse ov = nextGsOverride.getAndSet(null);
                if (ov != null) {
                    return ov;
                }
            }
            return base.execute(req);
        };

        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), overrideTransport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            nextGsOverride.set(new AppleGsaHttpClient.HttpResponse(503, Map.of(), html503, leafCert));
            AppleGsaAuthSession.AuthException init503 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn(user, pass));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF, init503.errorCode());
            assertEquals(Integer.valueOf(503), init503.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SRP_INIT_PARSE, session.lastDiagnosticPhase());

            nextGsOverride.set(new AppleGsaHttpClient.HttpResponse(403, Map.of(), html403, leafCert));
            AppleGsaHttpClient.HttpStatusException init403 = assertThrows(
                    AppleGsaHttpClient.HttpStatusException.class,
                    () -> session.beginSignIn(user, pass));
            assertEquals(403, init403.statusCode());
            assertEquals("gsInit", init403.endpointTag());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SRP_INIT_PARSE, session.lastDiagnosticPhase());
        }

        // (b) o="complete": HTTP 503 HTML -> SERVER_BACKOFF (503); HTTP 500 HTML -> HttpStatusException(500, gsComplete)
        AtomicReference<AppleGsaHttpClient.HttpResponse> nextCompleteOverride = new AtomicReference<>();
        AppleGsaHttpClient.HttpTransport completeOverrideTransport = req -> {
            if ("/grandslam/GsService2".equals(req.uri().getPath())) {
                Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        req.body(), 64 * 1024, 16, 1024);
                Map<?, ?> r = (Map<?, ?>) root.get("Request");
                if ("complete".equals(r.get("o"))) {
                    AppleGsaHttpClient.HttpResponse ov = nextCompleteOverride.getAndSet(null);
                    if (ov != null) {
                        return ov;
                    }
                }
            }
            return base.execute(req);
        };

        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), completeOverrideTransport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            nextCompleteOverride.set(new AppleGsaHttpClient.HttpResponse(503, Map.of(), html503, leafCert));
            AppleGsaAuthSession.AuthException comp503 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn(user, pass));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF, comp503.errorCode());
            assertEquals(Integer.valueOf(503), comp503.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SRP_COMPLETE_PARSE, session.lastDiagnosticPhase());

            nextCompleteOverride.set(new AppleGsaHttpClient.HttpResponse(500, Map.of(), html500, leafCert));
            AppleGsaHttpClient.HttpStatusException comp500 = assertThrows(
                    AppleGsaHttpClient.HttpStatusException.class,
                    () -> session.beginSignIn(user, pass));
            assertEquals(500, comp500.statusCode());
            assertEquals("gsComplete", comp500.endpointTag());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SRP_COMPLETE_PARSE, session.lastDiagnosticPhase());
        }

        // (c) 2FA call sites (triggerTrustedDeviceChallenge, requestSmsCode, submitTrustedDeviceCode)
        //     with non-2xx HTML -> AuthException(SERVER_ERROR, status), and o="apptokens" with
        //     HTTP 503 HTML -> SERVER_BACKOFF (503) & HTTP 403 HTML -> HttpStatusException(403, gsAppTokens).
        AtomicReference<AppleGsaHttpClient.HttpResponse> trustedChallengeOverride = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpResponse> smsReqOverride = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpResponse> validateOverride = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpResponse> appTokensOverride = new AtomicReference<>();
        AppleGsaHttpClient.HttpTransport twoFactorTransport = req -> {
            String path = req.uri().getPath();
            if ("/auth/verify/trusteddevice".equals(path)) {
                AppleGsaHttpClient.HttpResponse ov = trustedChallengeOverride.getAndSet(null);
                if (ov != null) return ov;
            } else if ("/auth/verify/phone".equals(path)) {
                AppleGsaHttpClient.HttpResponse ov = smsReqOverride.getAndSet(null);
                if (ov != null) return ov;
            } else if ("/grandslam/GsService2/validate".equals(path)) {
                AppleGsaHttpClient.HttpResponse ov = validateOverride.getAndSet(null);
                if (ov != null) return ov;
            } else if ("/grandslam/GsService2".equals(path)) {
                Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        req.body(), 64 * 1024, 16, 1024);
                Map<?, ?> r = (Map<?, ?>) root.get("Request");
                if ("apptokens".equals(r.get("o"))) {
                    AppleGsaHttpClient.HttpResponse ov = appTokensOverride.getAndSet(null);
                    if (ov != null) return ov;
                }
            }
            return base.execute(req);
        };

        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), twoFactorTransport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);

            trustedChallengeOverride.set(new AppleGsaHttpClient.HttpResponse(502, Map.of(), html500, leafCert));
            AppleGsaAuthSession.AuthException trig502 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, trig502.errorCode());
            assertEquals(Integer.valueOf(502), trig502.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.TWO_FACTOR_TRIGGER, session.lastDiagnosticPhase());

            smsReqOverride.set(new AppleGsaHttpClient.HttpResponse(403, Map.of(), html403, leafCert));
            AppleGsaAuthSession.AuthException sms403 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.requestSmsCode(1));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, sms403.errorCode());
            assertEquals(Integer.valueOf(403), sms403.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SMS_REQUEST, session.lastDiagnosticPhase());

            validateOverride.set(new AppleGsaHttpClient.HttpResponse(500, Map.of(), html500, leafCert));
            AppleGsaAuthSession.AuthException val500 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, val500.errorCode());
            assertEquals(Integer.valueOf(500), val500.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.TWO_FACTOR_SUBMIT, session.lastDiagnosticPhase());

            // Complete 2FA cleanly so we can test o="apptokens".
            assertNotNull(session.submitTrustedDeviceCode("654321".toCharArray()));

            appTokensOverride.set(new AppleGsaHttpClient.HttpResponse(503, Map.of(), html503, leafCert));
            AppleGsaAuthSession.AuthException app503 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF, app503.errorCode());
            assertEquals(Integer.valueOf(503), app503.httpStatusCode());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.APP_TOKENS_PARSE, session.lastDiagnosticPhase());

            appTokensOverride.set(new AppleGsaHttpClient.HttpResponse(403, Map.of(), html403, leafCert));
            AppleGsaHttpClient.HttpStatusException app403 = assertThrows(
                    AppleGsaHttpClient.HttpStatusException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
            assertEquals(403, app403.statusCode());
            assertEquals("gsAppTokens", app403.endpointTag());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.APP_TOKENS_PARSE, session.lastDiagnosticPhase());
        }
    }

    // -------------------------------------------------------------------------
    // 6. DiagnosticPhase Tracking, Reset Across Ops, 435 Retry & destroy()
    // -------------------------------------------------------------------------

    @Test
    public void diagnosticPhaseTracksUrlSwitchAnisette2faAfterAnisetteAndPreservesOnDestroy()
            throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("phase-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x4B);
        byte[] devUuid = "CCCC1111-DDDD-4EEE-8FFF-000022223333".getBytes(StandardCharsets.UTF_8);
        char[] user = "phase.track@icloud.test".toCharArray();
        char[] pass = "PhaseTrackPass!1".toCharArray();

        // (a) hsc=435 URL-switch retry updates lastDiagnosticPhase back to URL_BAG before 2nd bag call.
        AtomicInteger bagCalls = new AtomicInteger();
        AppleGsaHttpClient.HttpTransport switchTransport = req -> {
            String path = req.uri().getPath();
            if (path.startsWith("/grandslam/GsService2/lookup/v2")) {
                if (bagCalls.incrementAndGet() == 1) {
                    byte[] bag = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("urls", Map.of("gsService", "https://gsa.apple.com/grandslam/GsService2")),
                            8192, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bag, leafCert);
                }
                throw new IOException("unexpected end of stream on https://gsa.apple.com/secret");
            }
            byte[] hsc435 = BoundedXmlPlistParser.encodeXmlPlist(
                    Map.of("Response", Map.of("Status", Map.of(
                            "ec", 0L, "hsc", 435L, "X-Apple-I-Data", "switch-tok"))),
                    4096, 8, 64);
            return new AppleGsaHttpClient.HttpResponse(200, Map.of(), hsc435, leafCert);
        };
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                     () -> new WatchAnisetteCodec.AnisetteData(
                             "MID-435".getBytes(StandardCharsets.UTF_8),
                             "OTP-435".getBytes(StandardCharsets.UTF_8),
                             17106176L),
                     null, null, devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), switchTransport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.IDLE, session.lastDiagnosticPhase());
            assertThrows(IOException.class, () -> session.beginSignIn(user, pass));
            assertEquals(2, bagCalls.get());
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.URL_BAG, session.lastDiagnosticPhase());
            session.destroy();
            assertEquals("destroy() must preserve lastDiagnosticPhase for cancellation diagnostics",
                    AppleGsaAuthSession.DiagnosticPhase.URL_BAG, session.lastDiagnosticPhase());
        }

        // (b) Sequential ops: 2FA phase is set AFTER fetchAnisettePair (so Anisette failure reports
        //     WATCH_ANISETTE while HTTP failure reports TWO_FACTOR_TRIGGER / SMS_REQUEST /
        //     TWO_FACTOR_SUBMIT / SMS_SUBMIT), and invalid state call does not overwrite lastPhase.
        RecordingGsaTransport base = new RecordingGsaTransport(user, pass, leafCert, sk, true);
        AtomicBoolean failAnisette = new AtomicBoolean(false);
        AtomicBoolean failHttp = new AtomicBoolean(false);
        AppleGsaAuthSession.AnisetteSource toggleAnisette = () -> {
            if (failAnisette.get()) {
                throw new IOException("ANISETTE_TIMEOUT");
            }
            return new WatchAnisetteCodec.AnisetteData(
                    "MID-PH".getBytes(StandardCharsets.UTF_8),
                    "OTP-PH".getBytes(StandardCharsets.UTF_8),
                    17106176L);
        };
        AppleGsaHttpClient.HttpTransport toggleTransport = req -> {
            if (failHttp.get()) {
                throw new IOException("Connection reset by peer");
            }
            return base.execute(req);
        };

        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, toggleAnisette, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), toggleTransport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SPD_DECRYPT, session.lastDiagnosticPhase());

            // Calling fetchAppTokens in wrong state must NOT reset lastDiagnosticPhase.
            assertThrows(IllegalStateException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SPD_DECRYPT, session.lastDiagnosticPhase());

            // Anisette failure during triggerTrustedDeviceChallenge reports WATCH_ANISETTE.
            failAnisette.set(true);
            assertThrows(IOException.class, session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.WATCH_ANISETTE, session.lastDiagnosticPhase());
            failAnisette.set(false);

            // HTTP failure after Anisette reports TWO_FACTOR_TRIGGER (NOT stale WATCH_ANISETTE).
            failHttp.set(true);
            assertThrows(IOException.class, session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.TWO_FACTOR_TRIGGER, session.lastDiagnosticPhase());

            assertThrows(IOException.class, () -> session.requestSmsCode(1));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SMS_REQUEST, session.lastDiagnosticPhase());

            assertThrows(IOException.class, () -> session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.TWO_FACTOR_SUBMIT, session.lastDiagnosticPhase());

            assertThrows(IOException.class, () -> session.submitSmsCode(1, "654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SMS_SUBMIT, session.lastDiagnosticPhase());
            failHttp.set(false);

            // Complete 2FA, then fail apptokens transport -> APP_TOKENS_HTTP, preserved after destroy().
            assertNotNull(session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.TWO_FACTOR_SUBMIT, session.lastDiagnosticPhase());

            failHttp.set(true);
            assertThrows(IOException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.APP_TOKENS_HTTP, session.lastDiagnosticPhase());
            session.destroy();
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.APP_TOKENS_HTTP, session.lastDiagnosticPhase());
        }
    }

    // -------------------------------------------------------------------------
    // 7. Coordinator WATCH_DIRECT Error Mapping (Sign-In & 2FA) + classifySafeIoReason
    // -------------------------------------------------------------------------

    @Test
    public void coordinatorMapsWatchDirectErrorsInSignInAndTwoFactorAndClassifiesSafeIoReasons()
            throws Exception {
        // Direct unit verification of classifySafeIoReason closed allowlist & zero-secret guarantee.
        assertEquals("unexpected_eof", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("unexpected end of stream on https://secret.example/token=XYZ")));
        assertEquals("plist_non_plist_root", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Expected non-empty <plist> root element")));
        assertEquals("plist_non_plist_root", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Expected non-empty <plist> or <dict> root element")));
        assertEquals("plist_malformed", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Unexpected trailing content after </dict>")));
        assertEquals("watch_anisette_send_failed", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("ANISETTE_SEND_FAILED")));
        assertEquals("watch_anisette_empty", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Watch Anisette source returned empty data")));
        assertEquals("canceled", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Canceled")));
        assertEquals("connection_reset", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("Connection reset by peer")));
        assertEquals("http2_stream_reset", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("stream was reset: CANCEL")));
        assertEquals("timeout", AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("timeout")));
        assertNull(AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("my-secret-password-123")));
        assertNull(AppleAccountAuthCoordinator.classifySafeIoReason(
                new IOException("ANISETTE_TIMEOUT")));
        assertNull(AppleAccountAuthCoordinator.classifySafeIoReason(
                new AppleGsaHttpClient.HttpStatusException(503, "gsInit")));
        assertNull(AppleAccountAuthCoordinator.classifySafeIoReason(
                new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF, null, null, 503, "backoff")));

        // End-to-end Coordinator tests: WATCH_DIRECT sign-in + 2FA error mapping & diagnostic fields.
        final String secretEmail = "watch.diag@icloud.test";
        final String secretPass = "WatchDiagPass!88";
        final String secretUrlLeak = "https://secret.example/token=XYZ";
        final String secretPasswordMsg = "my-secret-password-123";

        CopyOnWriteArrayList<String> diagLogs = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();

        AppleAccountAuthCoordinator.VaultBackend vault = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override public AppleAccountVaultCodec.VaultRecord load() { return null; }
            @Override public void save(AppleAccountVaultCodec.VaultRecord record) { }
            @Override public void clear() { }
        };

        AtomicReference<IOException> nextWatchAnisetteError = new AtomicReference<>();
        AtomicBoolean returnNullWatchAnisette = new AtomicBoolean(false);
        AppleAccountAuthCoordinator.WatchMaterialProvider watch =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override
                    public boolean isWatchConnected() {
                        return true;
                    }

                    @Override
                    public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs) {
                        return new WatchAccountsInfoCodec.WatchAkDevice(
                                "UDID-WD".getBytes(StandardCharsets.UTF_8),
                                null,
                                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>"
                                        .getBytes(StandardCharsets.UTF_8),
                                null, null, null, null, null, "en_US", null, null, null, 1L);
                    }

                    @Override
                    public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs)
                            throws IOException {
                        IOException err = nextWatchAnisetteError.getAndSet(null);
                        if (err != null) {
                            throw err;
                        }
                        if (returnNullWatchAnisette.getAndSet(false)) {
                            return null;
                        }
                        return new WatchAnisetteCodec.AnisetteData(
                                "MID-WD".getBytes(StandardCharsets.UTF_8),
                                "OTP-WD".getBytes(StandardCharsets.UTF_8),
                                17106176L);
                    }
                };

        byte[] leafCert = DurableFileIo.newSha256().digest("wd-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x77);
        RecordingGsaTransport base = new RecordingGsaTransport(
                secretEmail.toCharArray(), secretPass.toCharArray(), leafCert, sk, true);
        AtomicReference<AppleGsaHttpClient.HttpTransport> transportRef = new AtomicReference<>(base);

        try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                vault, watch, snapshots::add, req -> transportRef.get().execute(req),
                System::currentTimeMillis, new SecureRandom(), diagLogs::add)) {

            // (a) beginSignIn WATCH_DIRECT: WATCH_ANISETTE_UNAVAILABLE preserved
            nextWatchAnisetteError.set(new IOException("WATCH_ANISETTE_UNAVAILABLE"));
            int idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, idx, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "WATCH_ANISETTE_UNAVAILABLE".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=WATCH_ANISETTE_UNAVAILABLE")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=WATCH_ANISETTE")));

            // (b) beginSignIn WATCH_DIRECT: ANISETTE_SEND_FAILED -> ANISETTE_FAILED + reason=watch_anisette_send_failed
            nextWatchAnisetteError.set(new IOException("ANISETTE_SEND_FAILED"));
            idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, idx, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "ANISETTE_FAILED".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=ANISETTE_FAILED")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=WATCH_ANISETTE")
                            && l.contains("reason=watch_anisette_send_failed")));

            // (c) beginSignIn WATCH_DIRECT: null Watch Anisette -> ANISETTE_FAILED + reason=watch_anisette_empty
            returnNullWatchAnisette.set(true);
            idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, idx, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "ANISETTE_FAILED".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=ANISETTE_FAILED")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=WATCH_ANISETTE")
                            && l.contains("reason=watch_anisette_empty")));

            // (d) OkHttp "unexpected end of stream on https://secret.example/token=XYZ" ->
            //     reason=unexpected_eof with ZERO URL/secret leakage
            transportRef.set(req -> {
                throw new IOException("unexpected end of stream on " + secretUrlLeak);
            });
            idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, idx, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "NETWORK_ERROR".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=NETWORK_ERROR")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=URL_BAG")
                            && l.contains("reason=unexpected_eof")));

            // (e) Arbitrary secret IOException -> zero reason= token and zero secret leakage
            transportRef.set(req -> {
                throw new IOException(secretPasswordMsg);
            });
            idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitSnapshotAfter(snapshots, idx, s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                    && "NETWORK_ERROR".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=beginSignIn")
                            && l.contains("error=NETWORK_ERROR")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=URL_BAG")
                            && !l.contains("reason=")));

            // (f) 2FA WATCH_DIRECT: triggerTwoFactorChallenge maps ANISETTE_TIMEOUT and
            //     submitTwoFactorCode maps WATCH_ANISETTE_UNAVAILABLE (NOT NETWORK_ERROR!)
            transportRef.set(base);
            idx = snapshots.size();
            assertTrue(coord.beginSignIn(
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretPass.getBytes(StandardCharsets.UTF_8),
                    "watch_direct", null).accepted());
            awaitCountAfter(snapshots, idx,
                    s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR, 2);

            nextWatchAnisetteError.set(new IOException("ANISETTE_TIMEOUT"));
            idx = snapshots.size();
            assertTrue(coord.triggerTwoFactorChallenge().accepted());
            awaitSnapshotAfter(snapshots, idx, s ->
                    s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                            && "ANISETTE_TIMEOUT".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=triggerTwoFactor")
                            && l.contains("error=ANISETTE_TIMEOUT")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=WATCH_ANISETTE")));

            nextWatchAnisetteError.set(new IOException("WATCH_ANISETTE_UNAVAILABLE"));
            idx = snapshots.size();
            assertTrue(coord.submitTwoFactorCode("654321".getBytes(StandardCharsets.UTF_8)).accepted());
            awaitSnapshotAfter(snapshots, idx, s ->
                    s.phase() == AppleAccountAuthStatusCodec.AuthPhase.ERROR
                            && "WATCH_ANISETTE_UNAVAILABLE".equals(s.errorCode()));
            assertTrue(diagLogs.stream().anyMatch(l ->
                    l.contains("stage=submitTwoFactorCode")
                            && l.contains("error=WATCH_ANISETTE_UNAVAILABLE")
                            && l.contains("mode=WATCH_DIRECT")
                            && l.contains("phase=WATCH_ANISETTE")));
        }

        for (String line : diagLogs) {
            assertTrue("Diagnostic line must end with '; values logged=false.': " + line,
                    line.endsWith("; values logged=false."));
            assertFalse("Leaked secret URL: " + line, line.contains("secret.example"));
            assertFalse("Leaked token param: " + line, line.contains("token=XYZ"));
            assertFalse("Leaked secret password message: " + line, line.contains(secretPasswordMsg));
            assertFalse("Leaked Apple ID: " + line, line.contains(secretEmail));
            assertFalse("Leaked password: " + line, line.contains(secretPass));
        }
    }

    // -------------------------------------------------------------------------
    // 8. Bare <dict> XML Plist Fragment Support (Decrypted GSA spd & apptokens et)
    // -------------------------------------------------------------------------

    @Test
    public void parseXmlOrBinaryPlistOrBareDictAcceptsBareDictEnforcesBoundsWipesDataAndKeepsStrictParserStrict()
            throws Exception {
        byte[] sampleSk = new byte[32];
        for (int i = 0; i < sampleSk.length; i++) {
            sampleSk[i] = (byte) (0xA0 + i);
        }
        String sampleSkB64 = Base64.getEncoder().encodeToString(sampleSk);
        byte[] bareDictBytes = (
                "<dict>\n"
                        + "  <key>adsid</key><string>001-APPLE-BARE-ADSID</string>\n"
                        + "  <key>dsid</key><integer>9876543210</integer>\n"
                        + "  <key>sk</key><data>" + sampleSkB64 + "</data>\n"
                        + "  <key>active</key><true/>\n"
                        + "  <key>t</key><dict>\n"
                        + "    <key>com.apple.gs.pb.auth</key><dict>\n"
                        + "      <key>token</key><string>pb-tok-bare</string>\n"
                        + "      <key>duration</key><integer>3600</integer>\n"
                        + "    </dict>\n"
                        + "  </dict>\n"
                        + "</dict>\n").getBytes(StandardCharsets.UTF_8);

        // (a) Bare <dict>...</dict> (no <?xml?>, no <plist>) parses cleanly via OrBareDict.
        Object parsedBare = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                bareDictBytes, 16 * 1024, 8, 128);
        try {
            assertTrue(parsedBare instanceof Map<?, ?>);
            Map<?, ?> bareMap = (Map<?, ?>) parsedBare;
            assertEquals("001-APPLE-BARE-ADSID", bareMap.get("adsid"));
            assertEquals(Long.valueOf(9876543210L), bareMap.get("dsid"));
            assertArrayEquals(sampleSk, (byte[]) bareMap.get("sk"));
            assertEquals(Boolean.TRUE, bareMap.get("active"));
            Map<?, ?> tMap = (Map<?, ?>) bareMap.get("t");
            Map<?, ?> pbMap = (Map<?, ?>) tMap.get("com.apple.gs.pb.auth");
            assertEquals("pb-tok-bare", pbMap.get("token"));
            assertEquals(Long.valueOf(3600L), pbMap.get("duration"));
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(parsedBare);
        }

        // (b) Strict parseXmlOrBinaryPlist and parseXmlPlist MUST still reject bare <dict>.
        IOException strictOrBinEx = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlist(bareDictBytes, 16 * 1024, 8, 128));
        assertEquals("Expected non-empty <plist> root element", strictOrBinEx.getMessage());
        IOException strictXmlEx = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlPlist(bareDictBytes, 16 * 1024, 8, 128));
        assertEquals("Expected non-empty <plist> root element", strictXmlEx.getMessage());

        // (c) Empty <dict/>, empty <dict></dict>, full <plist><dict>...</dict></plist>, and bplist00 all work.
        Object emptySelfClosing = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                "<dict/>".getBytes(StandardCharsets.UTF_8), 4096, 0, 1);
        assertTrue(emptySelfClosing instanceof Map<?, ?> && ((Map<?, ?>) emptySelfClosing).isEmpty());

        Object emptyPair = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                "\uFEFF<dict></dict> <!-- trailing comment --> ".getBytes(StandardCharsets.UTF_8), 4096, 0, 1);
        assertTrue(emptyPair instanceof Map<?, ?> && ((Map<?, ?>) emptyPair).isEmpty());

        byte[] wrappedPlist = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("k", "wrapped-val"), 4096, 8, 32);
        Object parsedWrapped = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                wrappedPlist, 4096, 8, 32);
        assertEquals("wrapped-val", ((Map<?, ?>) parsedWrapped).get("k"));

        byte[] bplistBytes = AppleBinaryPropertyList.encode(Map.of("k", "bplist-val", "n", 7L));
        Object parsedBplist = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                bplistBytes, 4096, 8, 32);
        try {
            assertEquals("bplist-val", ((Map<?, ?>) parsedBplist).get("k"));
            assertEquals(Long.valueOf(7L), ((Map<?, ?>) parsedBplist).get("n"));
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(parsedBplist);
        }

        // (d) Non-dict / non-plist roots and empty <plist/> are rejected with exact diagnostic message.
        for (String badRoot : List.of(
                "<html><body>403 Forbidden</body></html>",
                "<array/>",
                "<string>x</string>",
                "<plist/>")) {
            IOException ex = assertThrows(
                    IOException.class,
                    () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                            badRoot.getBytes(StandardCharsets.UTF_8), 4096, 8, 32));
            assertEquals("Expected non-empty <plist> or <dict> root element", ex.getMessage());
            assertEquals("plist_non_plist_root", AppleAccountAuthCoordinator.classifySafeIoReason(ex));
        }

        // (e) Trailing garbage after </dict> or <dict/> is rejected, and internal DTD subset stays blocked.
        for (String trailing : List.of(
                "<dict><key>a</key><string>b</string></dict><extra/>",
                "<dict/>junk")) {
            IOException ex = assertThrows(
                    IOException.class,
                    () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                            trailing.getBytes(StandardCharsets.UTF_8), 4096, 8, 32));
            assertEquals("Unexpected trailing content after </dict>", ex.getMessage());
            assertEquals("plist_malformed", AppleAccountAuthCoordinator.classifySafeIoReason(ex));
        }
        IOException dtdEx = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                        "<!DOCTYPE dict [<!ENTITY x \"y\">]><dict/>".getBytes(StandardCharsets.UTF_8),
                        4096, 8, 32));
        assertEquals("Internal DTD subset is not permitted", dtdEx.getMessage());

        // (f) Exact maxDepth and maxNodes parity between <plist><dict>...</dict></plist> and bare <dict>.
        //     Structure: root <dict> (depth 0, node 1) -> key "a": <dict> (depth 1, node 2) -> key "b": <string> (depth 2, node 3).
        byte[] bareNested = "<dict><key>a</key><dict><key>b</key><string>v</string></dict></dict>"
                .getBytes(StandardCharsets.UTF_8);
        byte[] plistNested = "<plist version=\"1.0\"><dict><key>a</key><dict><key>b</key><string>v</string></dict></dict></plist>"
                .getBytes(StandardCharsets.UTF_8);
        assertNotNull(BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(bareNested, 4096, 2, 3));
        assertNotNull(BoundedXmlPlistParser.parseXmlOrBinaryPlist(plistNested, 4096, 2, 3));
        IOException depthBare = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(bareNested, 4096, 1, 3));
        IOException depthPlist = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlist(plistNested, 4096, 1, 3));
        assertEquals("XML plist nesting limit exceeded", depthBare.getMessage());
        assertEquals(depthPlist.getMessage(), depthBare.getMessage());
        IOException nodesBare = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(bareNested, 4096, 2, 2));
        IOException nodesPlist = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlist(plistNested, 4096, 2, 2));
        assertEquals("XML plist node limit exceeded", nodesBare.getMessage());
        assertEquals(nodesPlist.getMessage(), nodesBare.getMessage());

        // (g) Decoded <data> buffers in bare <dict> MUST be wiped on error (both mid-dict bound failure
        //     and trailing garbage after </dict>).
        byte[] bareDataThenOverflow = (
                "<dict><key>sk</key><data>" + sampleSkB64 + "</data>"
                        + "<key>extra</key><string>boom</string></dict>")
                .getBytes(StandardCharsets.UTF_8);
        List<byte[]> capturedMidError = new ArrayList<>();
        IOException nodeFail = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDictForTest(
                        bareDataThenOverflow, 4096, 8, 2, capturedMidError));
        assertEquals("XML plist node limit exceeded", nodeFail.getMessage());
        assertEquals(1, capturedMidError.size());
        assertEquals(sampleSk.length, capturedMidError.get(0).length);
        assertArrayEquals(new byte[sampleSk.length], capturedMidError.get(0));

        byte[] bareDataThenTrailingJunk = (
                "<dict><key>sk</key><data>" + sampleSkB64 + "</data></dict><trailing/>")
                .getBytes(StandardCharsets.UTF_8);
        List<byte[]> capturedTrailingError = new ArrayList<>();
        IOException trailingFail = assertThrows(
                IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDictForTest(
                        bareDataThenTrailingJunk, 4096, 8, 16, capturedTrailingError));
        assertEquals("Unexpected trailing content after </dict>", trailingFail.getMessage());
        assertEquals(1, capturedTrailingError.size());
        assertEquals(sampleSk.length, capturedTrailingError.get(0).length);
        assertArrayEquals(new byte[sampleSk.length], capturedTrailingError.get(0));
    }

    @Test
    public void gsaSessionHandlesBareDictDecryptedSpdAndAppTokensForBothHsc200AndHsc409() throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("bare-dict-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        for (int i = 0; i < sk.length; i++) {
            sk[i] = (byte) (0x50 + i);
        }
        byte[] devUuid = "DDDD1111-EEEE-4FFF-8000-111122223333".getBytes(StandardCharsets.UTF_8);
        char[] user = "bare.dict@icloud.test".toCharArray();
        char[] pass = "BareDictPass!42".toCharArray();
        AppleGsaAuthSession.AnisetteSource anisSource = () -> new WatchAnisetteCodec.AnisetteData(
                "MID-BARE".getBytes(StandardCharsets.UTF_8),
                "OTP-BARE".getBytes(StandardCharsets.UTF_8),
                17106176L);

        // (a) Direct hsc=200 sign-in + fetchAppTokens where BOTH decrypted spd and decrypted et
        //     are raw bare <dict>...</dict> XML fragments (no <?xml?>, no <plist>).
        RecordingGsaTransport transport200 = new RecordingGsaTransport(user, pass, leafCert, sk, false);
        transport200.bareDictSpdAndEt = true;
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), transport200);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(user, pass);
            assertTrue("Expected direct Authenticated for hsc=200 bare-<dict> spd",
                    out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            assertTrue(session.hasAppTokensSessionKeys());

            AppleAccountVaultCodec.SanitizedStatus afterAppTokens =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(afterAppTokens.signedIn());
            assertTrue(afterAppTokens.hasPassbookAuth());
            assertTrue(afterAppTokens.hasPet());
            assertFalse(afterAppTokens.hasIdmsData());

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                byte[] adsid = rec.altDsidUtf8();
                byte[] gsIdms = rec.gsIdmsTokenUtf8();
                byte[] recSk = rec.sessionKeySk();
                byte[] cookie = rec.sessionCookieC();
                byte[] dsid = rec.dsidUtf8();
                byte[] idmsData = rec.idmsDataUtf8();
                Map<String, AppleAccountVaultCodec.TokenEntry> tokens = rec.copyServiceTokens();
                try {
                    assertEquals("001-BARE-ADSID", new String(adsid, StandardCharsets.UTF_8));
                    assertEquals("1122334455", new String(dsid, StandardCharsets.UTF_8));
                    assertEquals("gs-master-bare", new String(gsIdms, StandardCharsets.UTF_8));
                    assertArrayEquals(sk, recSk);
                    assertEquals("spd-cookie-bare", new String(cookie, StandardCharsets.UTF_8));
                    assertTrue(rec.sessionCookieIsString());
                    assertEquals("idms-from-bare-spd", new String(idmsData, StandardCharsets.UTF_8));
                    AppleAccountVaultCodec.TokenEntry pet = tokens.get(AppleAccountVaultCodec.TOKEN_PET);
                    assertNotNull(pet);
                    byte[] petVal = pet.valueUtf8();
                    try {
                        assertEquals("pet-from-bare-spd", new String(petVal, StandardCharsets.UTF_8));
                        assertEquals(Long.valueOf(600L), pet.lifetimeSeconds());
                    } finally {
                        BridgeCodecSupport.wipe(petVal);
                    }
                    AppleAccountVaultCodec.TokenEntry pb = tokens.get(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH);
                    assertNotNull(pb);
                    byte[] pbVal = pb.valueUtf8();
                    try {
                        assertEquals("minted-bare-" + AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH,
                                new String(pbVal, StandardCharsets.UTF_8));
                        assertEquals(Long.valueOf(3600L), pb.lifetimeSeconds());
                    } finally {
                        BridgeCodecSupport.wipe(pbVal);
                    }
                } finally {
                    BridgeCodecSupport.wipe(adsid);
                    BridgeCodecSupport.wipe(gsIdms);
                    BridgeCodecSupport.wipe(recSk);
                    BridgeCodecSupport.wipe(cookie);
                    BridgeCodecSupport.wipe(dsid);
                    BridgeCodecSupport.wipe(idmsData);
                    for (AppleAccountVaultCodec.TokenEntry entry : tokens.values()) {
                        entry.destroy();
                    }
                }
            }
        }

        // (b) 2FA hsc=409 sign-in -> submitTrustedDeviceCode -> fetchAppTokens where BOTH decrypted
        //     spd and decrypted et are raw bare <dict>...</dict> XML fragments.
        RecordingGsaTransport transport409 = new RecordingGsaTransport(user, pass, leafCert, sk, true);
        transport409.bareDictSpdAndEt = true;
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), transport409);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(user, pass);
            assertTrue("Expected TwoFactorRequired for hsc=409 bare-<dict> spd",
                    out instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            assertEquals(AppleGsaAuthSession.DiagnosticPhase.SPD_DECRYPT, session.lastDiagnosticPhase());

            AppleGsaAuthSession.AuthOutcome.Authenticated auth =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertNotNull(auth);
            assertTrue(session.hasAppTokensSessionKeys());

            AppleAccountVaultCodec.SanitizedStatus afterAppTokens =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(afterAppTokens.signedIn());
            assertTrue(afterAppTokens.hasPassbookAuth());

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                byte[] adsid = rec.altDsidUtf8();
                byte[] gsIdms = rec.gsIdmsTokenUtf8();
                byte[] recSk = rec.sessionKeySk();
                byte[] cookie = rec.sessionCookieC();
                Map<String, AppleAccountVaultCodec.TokenEntry> tokens = rec.copyServiceTokens();
                try {
                    assertEquals("001-BARE-ADSID", new String(adsid, StandardCharsets.UTF_8));
                    assertEquals("gs-master-diag", new String(gsIdms, StandardCharsets.UTF_8));
                    assertArrayEquals(sk, recSk);
                    assertEquals("enc-sk-diag-bytes", new String(cookie, StandardCharsets.UTF_8));
                    assertFalse(rec.sessionCookieIsString());
                    AppleAccountVaultCodec.TokenEntry pb = tokens.get(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH);
                    assertNotNull(pb);
                    byte[] pbVal = pb.valueUtf8();
                    try {
                        assertEquals("minted-bare-" + AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH,
                                new String(pbVal, StandardCharsets.UTF_8));
                    } finally {
                        BridgeCodecSupport.wipe(pbVal);
                    }
                } finally {
                    BridgeCodecSupport.wipe(adsid);
                    BridgeCodecSupport.wipe(gsIdms);
                    BridgeCodecSupport.wipe(recSk);
                    BridgeCodecSupport.wipe(cookie);
                    for (AppleAccountVaultCodec.TokenEntry entry : tokens.values()) {
                        entry.destroy();
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 9. Fresh GSA Connection Close, Accept-Language, Trusted-Device Body Modes
    //    & Zero-Secret Secondary Action Diagnostic Tag (au=...)
    // -------------------------------------------------------------------------

    @Test
    public void buildOkHttpRequestSetsConnectionCloseOnGsaOnlyAndPreservesGetContentType() {
        LinkedHashMap<String, List<String>> gsaGetHeaders = new LinkedHashMap<>();
        gsaGetHeaders.put("Accept", List.of("text/x-xml-plist"));
        gsaGetHeaders.put("Content-Type", List.of("text/x-xml-plist"));
        gsaGetHeaders.put("Connection", List.of("keep-alive"));
        try (AppleGsaHttpClient.HttpRequest gsaGet = new AppleGsaHttpClient.HttpRequest(
                "GET",
                URI.create("https://gsas.apple.com/auth/verify/trusteddevice"),
                AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                gsaGetHeaders,
                null,
                null,
                AppleGsaProtocolSupport.MAX_PLIST_BYTES)) {
            Request okGet = AppleGsaHttpClient.buildOkHttpRequest(gsaGet, null);
            assertEquals("GET", okGet.method());
            assertNull(okGet.body());
            assertEquals("close", okGet.header("Connection"));
            assertEquals(List.of("close"), okGet.headers("Connection"));
            assertEquals("text/x-xml-plist", okGet.header("Content-Type"));
            assertEquals("text/x-xml-plist", okGet.header("Accept"));
        }

        byte[] postPayload = "<plist/>".getBytes(StandardCharsets.UTF_8);
        try (AppleGsaHttpClient.HttpRequest gsaPost = new AppleGsaHttpClient.HttpRequest(
                "POST",
                URI.create("https://gsa.apple.com/grandslam/GsService2"),
                AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                Map.of("Accept", List.of("*/*")),
                "text/x-xml-plist",
                postPayload,
                AppleGsaProtocolSupport.MAX_PLIST_BYTES)) {
            Request okPost = AppleGsaHttpClient.buildOkHttpRequest(gsaPost, postPayload);
            assertEquals("POST", okPost.method());
            assertNotNull(okPost.body());
            assertNotNull(okPost.body().contentType());
            assertTrue(okPost.body().contentType().toString().startsWith("text/x-xml-plist"));
            assertEquals("close", okPost.header("Connection"));
        } finally {
            BridgeCodecSupport.wipe(postPayload);
        }

        try (AppleGsaHttpClient.HttpRequest companionGet = new AppleGsaHttpClient.HttpRequest(
                "GET",
                URI.create("https://anisette.example.org/v1"),
                AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE,
                Map.of("Accept", List.of("application/json")),
                null,
                null,
                AppleGsaHttpClient.MAX_COMPANION_ANISETTE_BYTES)) {
            Request okComp = AppleGsaHttpClient.buildOkHttpRequest(companionGet, null);
            assertEquals("GET", okComp.method());
            assertNull("COMPANION_ANISETTE must not force Connection: close", okComp.header("Connection"));
            assertEquals("application/json", okComp.header("Accept"));
        }
    }

    @Test
    public void acceptLanguageFormattedInAuthKitHeadersAndAbsentFromCpd() throws Exception {
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en_US"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en_US.UTF-8"));
        assertEquals("ru-ru", AppleGsaProtocolSupport.formatAcceptLanguageHeader("ru_RU@euro"));
        assertEquals("zh-hant-tw",
                AppleGsaProtocolSupport.formatAcceptLanguageHeader("  zh_Hant_TW.UTF-8@collation=stroke  "));
        assertEquals("es-419", AppleGsaProtocolSupport.formatAcceptLanguageHeader("es_419"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader(null));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader(""));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("   "));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader(".UTF-8"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("-en"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en-"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en__US"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en\r\nEvil: 1"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("en_US;q=0.9"));
        assertEquals("en-us", AppleGsaProtocolSupport.formatAcceptLanguageHeader("a".repeat(65)));

        WatchAnisetteCodec.AnisetteData anis = new WatchAnisetteCodec.AnisetteData(
                "MID-AL".getBytes(StandardCharsets.UTF_8),
                "OTP-AL".getBytes(StandardCharsets.UTF_8),
                17106176L);
        byte[] devUuid = "EEEE1111-FFFF-4000-8111-222233334444".getBytes(StandardCharsets.UTF_8);
        byte[] luHash = AppleGsaProtocolSupport.computeUpperSha256HexUtf8(devUuid);
        try {
            Map<String, List<String>> hdrs = AppleGsaProtocolSupport.buildAuthKitHeaders(
                    devUuid, luHash, null, null, null, null, Map.of(),
                    anis, null, AppleGsaAuthSession.DEFAULT_COMPANION_CLIENT_INFO,
                    "ru_RU.UTF-8", "Europe/Moscow", 1_760_000_000_000L, false);
            assertEquals(List.of("ru-ru"), hdrs.get("Accept-Language"));
            assertEquals(List.of("ru_RU.UTF-8"), hdrs.get("X-Apple-I-Locale"));

            Map<String, Object> cpd = AppleGsaProtocolSupport.buildCpd(
                    devUuid, luHash, null, anis, null,
                    AppleGsaAuthSession.DEFAULT_COMPANION_CLIENT_INFO,
                    "ru_RU.UTF-8", "Europe/Moscow", 1_760_000_000_000L);
            assertFalse("cpd must NEVER contain Accept-Language", cpd.containsKey("Accept-Language"));
            assertFalse("cpd must NEVER contain accept-language", cpd.containsKey("accept-language"));
            assertEquals("ru_RU.UTF-8", cpd.get("X-Apple-I-Locale"));
        } finally {
            anis.destroy();
            BridgeCodecSupport.wipe(devUuid);
            BridgeCodecSupport.wipe(luHash);
        }
    }

    @Test
    public void triggerTrustedDeviceChallengeRoutingHeadersBodyFormatsAndFailClosedCases() throws Exception {
        byte[] leafCert = DurableFileIo.newSha256().digest("td-body-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x61);
        byte[] devUuid = "FFFF1111-0000-4111-8222-333344445555".getBytes(StandardCharsets.UTF_8);
        char[] user = "td.formats@icloud.test".toCharArray();
        char[] pass = "TdFormatsPass!9".toCharArray();
        AppleGsaAuthSession.AnisetteSource anisSource = () -> new WatchAnisetteCodec.AnisetteData(
                "MID-TD".getBytes(StandardCharsets.UTF_8),
                "OTP-TD".getBytes(StandardCharsets.UTF_8),
                17106176L);

        try {
            // (a) Routing even when Status.au == "secondaryAuth" AND urlBag contains BOTH
            //     "secondaryAuth": "https://gsa.apple.com/auth" and
            //     "trustedDeviceSecondaryAuth": "https://gsas.apple.com/auth/verify/trusteddevice":
            //     MUST send single GET to trustedDeviceSecondaryAuth with exact AuthKit plist headers.
            RecordingGsaTransport transport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
            transport.includeSecondaryAuthInBag = true;
            transport.statusAuOverride = "secondaryAuth";
            try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                         AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                         devUuid, null, "en_US", "UTC", false,
                         () -> 1_760_000_000_000L, new SecureRandom(), transport);
                 AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(user, pass);
                assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals("secondaryAuth",
                        ((AppleGsaAuthSession.AuthOutcome.TwoFactorRequired) out).secondaryActionBagKey());
                assertEquals("secondaryAuth", session.secondaryActionDiagnosticTag());

                // 1) 2xx JSON body -> parses trustedPhoneNumbers and verifies request URI + headers.
                int reqsBefore = transport.recordedRequests.size();
                List<AppleGsaAuthSession.TrustedPhoneNumber> jsonPhones = session.triggerTrustedDeviceChallenge();
                assertEquals("Must issue exactly 1 HTTP request (no extra GET /auth)",
                        reqsBefore + 1, transport.recordedRequests.size());
                assertEquals(1, jsonPhones.size());
                assertEquals(1, jsonPhones.get(0).id());
                assertEquals("GET", transport.lastTrustedChallengeMethod);
                assertEquals(URI.create("https://gsas.apple.com/auth/verify/trusteddevice"),
                        transport.lastTrustedChallengeUri);
                assertEquals(List.of("application/x-buddyml"), transport.lastTrustedChallengeHeaders.get("Accept"));
                assertNull(transport.lastTrustedChallengeHeaders.get("Content-Type"));
                assertEquals(List.of("0"), transport.lastTrustedChallengeHeaders.get("X-Apple-I-TimeZone-Offset"));
                assertEquals(List.of("true"), transport.lastTrustedChallengeHeaders.get("X-Apple-I-PRK-Gen"));
                assertEquals(List.of("true"), transport.lastTrustedChallengeHeaders.get("X-Apple-I-ICSCREC"));
                assertEquals(List.of("en-us"), transport.lastTrustedChallengeHeaders.get("Accept-Language"));
                assertEquals(List.of(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT),
                        transport.lastTrustedChallengeHeaders.get("User-Agent"));
                assertNotNull(transport.lastTrustedChallengeHeaders.get("X-Apple-Identity-Token"));
                assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

                // 2) 2xx empty body & BOM+whitespace-only body -> succeed with empty phone list.
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), new byte[0], leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of(), "\uFEFF  \r\n\t ".getBytes(StandardCharsets.UTF_8), leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

                // 3) 2xx BuddyML <xmlui> body -> succeed cleanly with empty phone list.
                byte[] buddyMl = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<xmlui action=\"https://gsas.apple.com/auth/verify/trusteddevice\">"
                        + "<page><navigationBar title=\"Two-Factor\"/></page></xmlui>")
                        .getBytes(StandardCharsets.UTF_8);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), buddyMl, leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

                // 4) 2xx HTML body -> succeed cleanly with empty phone list.
                byte[] htmlOk = "<!DOCTYPE html><html><body>Notification sent</body></html>"
                        .getBytes(StandardCharsets.UTF_8);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), htmlOk, leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

                // 5) 2xx flat XML plist (ec=0, with trustedPhoneNumbers) -> parses phones cleanly.
                byte[] flatPlist = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of(
                                "ec", 0L,
                                "hsc", 200L,
                                "trustedPhoneNumbers", List.of(Map.of(
                                        "id", 7L,
                                        "numberWithDialCode", "••• 7777",
                                        "pushMode", "sms"))),
                        8192, 8, 64);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), flatPlist, leafCert));
                List<AppleGsaAuthSession.TrustedPhoneNumber> plistPhones = session.triggerTrustedDeviceChallenge();
                assertEquals(1, plistPhones.size());
                assertEquals(7, plistPhones.get(0).id());
                assertEquals("••• 7777", plistPhones.get(0).obfuscatedNumber());

                // 6) 2xx nested Response XML plist (ec=0, no trustedPhoneNumbers) -> succeeds with empty list.
                byte[] nestedPlist = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of("Status", Map.of("ec", 0L, "hsc", 200L))),
                        8192, 8, 64);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), nestedPlist, leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

                // 7) 2xx binary plist (bplist00, ec=0) -> parses cleanly.
                byte[] binPlist = AppleBinaryPropertyList.encode(Map.of(
                        "Response", Map.of(
                                "Status", Map.of("ec", 0L, "hsc", 200L),
                                "trustedPhoneNumbers", List.of(Map.of(
                                        "id", 9L,
                                        "obfuscatedNumber", "••• 9999",
                                        "pushMode", "sms")))));
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), binPlist, leafCert));
                List<AppleGsaAuthSession.TrustedPhoneNumber> binPhones = session.triggerTrustedDeviceChallenge();
                assertEquals(1, binPhones.size());
                assertEquals(9, binPhones.get(0).id());

                // 8) Fail-closed: 2xx plist with ec != 0 -> AuthException (INVALID_MASTER_TOKEN for -22411).
                byte[] ecErrPlist = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of("Status", Map.of("ec", -22411L, "hsc", 200L))),
                        8192, 8, 64);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), ecErrPlist, leafCert));
                AppleGsaAuthSession.AuthException ecErr = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_MASTER_TOKEN, ecErr.errorCode());
                assertEquals(Long.valueOf(-22411L), ecErr.appleErrorCode());

                // 9) Fail-closed: 2xx internal DTD plist -> IOException ("Internal DTD subset is not permitted").
                byte[] dtdPlist = "<!DOCTYPE plist [<!ENTITY x \"y\">]><plist><dict/></plist>"
                        .getBytes(StandardCharsets.UTF_8);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(200, Map.of(), dtdPlist, leafCert));
                IOException dtdEx = assertThrows(IOException.class, session::triggerTrustedDeviceChallenge);
                assertEquals("Internal DTD subset is not permitted", dtdEx.getMessage());

                // 10) Fail-closed: 2xx corrupt JSON -> IOException.
                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of(), "{\"trustedPhoneNumbers\": [".getBytes(StandardCharsets.UTF_8), leafCert));
                assertThrows(IOException.class, session::triggerTrustedDeviceChallenge);

                // 11) Fail-closed: HTTP 401 HTML -> AuthException(SERVER_ERROR, httpStatus=401),
                //     and HTTP 401 plist with ec=-22411 -> AuthException(INVALID_MASTER_TOKEN, httpStatus=401).
                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        401, Map.of(), "<html>401 Unauthorized</html>".getBytes(StandardCharsets.UTF_8), leafCert));
                AppleGsaAuthSession.AuthException err401 = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err401.errorCode());
                assertEquals(Integer.valueOf(401), err401.httpStatusCode());

                byte[] plist401 = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of("Status", Map.of("ec", -22411L, "hsc", 401L))),
                        8192, 8, 64);
                transport.nextTrustedChallengeResponse.set(
                        new AppleGsaHttpClient.HttpResponse(401, Map.of(), plist401, leafCert));
                AppleGsaAuthSession.AuthException plistErr401 = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_MASTER_TOKEN, plistErr401.errorCode());
                assertEquals(Integer.valueOf(401), plistErr401.httpStatusCode());
                assertEquals(Long.valueOf(-22411L), plistErr401.appleErrorCode());

                // 12) Fail-closed: HTTP 503 -> AuthException(SERVER_BACKOFF, httpStatus=503).
                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        503, Map.of(), "<html>503 Busy</html>".getBytes(StandardCharsets.UTF_8), leafCert));
                AppleGsaAuthSession.AuthException err503 = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF, err503.errorCode());
                assertEquals(Integer.valueOf(503), err503.httpStatusCode());
            }

            // (b) Fallback when bag contains "secondaryAuth" (https://gsa.apple.com/auth) but omits
            //     "trustedDeviceSecondaryAuth": MUST use DEFAULT_TRUSTED_DEVICES_URI, NEVER /auth!
            RecordingGsaTransport fallbackTransport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
            fallbackTransport.includeSecondaryAuthInBag = true;
            fallbackTransport.omitTrustedDeviceSecondaryAuthInBag = true;
            fallbackTransport.statusAuOverride = "secondaryAuth";
            try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                         AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                         devUuid, null, "en_US", "UTC", false,
                         () -> 1_760_000_000_000L, new SecureRandom(), fallbackTransport);
                 AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                session.triggerTrustedDeviceChallenge();
                assertEquals(AppleGsaHttpClient.DEFAULT_TRUSTED_DEVICES_URI,
                        fallbackTransport.lastTrustedChallengeUri);
            }

            // (c) Poisoned trustedDeviceSecondaryAuth URL fails closed in parseUrlBag, AND poisoned
            //     custom secondary action bag key fails closed in triggerTrustedDeviceChallenge().
            byte[] poisonedTrustedBag = BoundedXmlPlistParser.encodeXmlPlist(
                    Map.of("urls", Map.of(
                            "gsService", "https://gsa.apple.com/grandslam/GsService2",
                            "trustedDeviceSecondaryAuth", "https://evil.example.org/auth/verify/trusteddevice")),
                    8192, 8, 64);
            IOException bagPoisonEx = assertThrows(
                    IOException.class, () -> AppleGsaHttpClient.parseUrlBag(poisonedTrustedBag));
            assertEquals("Blocked non-Apple URL in GSA bag for critical key", bagPoisonEx.getMessage());

            RecordingGsaTransport poisonedCustomAuTransport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
            poisonedCustomAuTransport.extraBagUrls.put("customSecondaryKey", "https://evil.example.org/steal");
            poisonedCustomAuTransport.statusAuOverride = "customSecondaryKey";
            try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                         AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                         devUuid, null, "en_US", "UTC", false,
                         () -> 1_760_000_000_000L, new SecureRandom(), poisonedCustomAuTransport);
                 AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals("other", session.secondaryActionDiagnosticTag());
                AppleGsaAuthSession.AuthException blocked = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, blocked.errorCode());
            }
        } finally {
            BridgeCodecSupport.wipe(devUuid);
            BridgeCodecSupport.wipe(sk);
            BridgeCodecSupport.wipe(leafCert);
            Arrays.fill(user, '\0');
            Arrays.fill(pass, '\0');
        }
    }

    @Test
    public void secondaryActionDiagnosticTagAndCoordinatorLogsEmitAllowlistedAuWithZeroLeakage()
            throws Exception {
        // Direct allowlist unit checks.
        assertEquals("trustedDeviceSecondaryAuth",
                AppleAccountAuthCoordinator.allowlistedSecondaryActionTag("trustedDeviceSecondaryAuth"));
        assertEquals("secondaryAuth",
                AppleAccountAuthCoordinator.allowlistedSecondaryActionTag("secondaryAuth"));
        assertEquals("absent",
                AppleAccountAuthCoordinator.allowlistedSecondaryActionTag("absent"));
        assertEquals("other",
                AppleAccountAuthCoordinator.allowlistedSecondaryActionTag("other"));
        assertNull(AppleAccountAuthCoordinator.allowlistedSecondaryActionTag(null));
        assertNull(AppleAccountAuthCoordinator.allowlistedSecondaryActionTag(""));
        assertNull(AppleAccountAuthCoordinator.allowlistedSecondaryActionTag("SECRET_AU_RAW_VALUE"));

        final String secretEmail = "au.diag@icloud.test";
        final String secretPass = "AuDiagPass!77";
        final String secretUnknownAu = "SECRET_UNKNOWN_AU_LEAK_999";

        byte[] leafCert = DurableFileIo.newSha256().digest("au-tag-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x72);
        byte[] devUuid = "11112222-3333-4444-8555-666677778888".getBytes(StandardCharsets.UTF_8);

        AppleAccountAuthCoordinator.VaultBackend vault = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override public AppleAccountVaultCodec.VaultRecord load() { return null; }
            @Override public void save(AppleAccountVaultCodec.VaultRecord record) { }
            @Override public void clear() { }
        };
        AppleAccountAuthCoordinator.WatchMaterialProvider watch =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override public boolean isWatchConnected() { return true; }

                    @Override
                    public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs) {
                        return new WatchAccountsInfoCodec.WatchAkDevice(
                                "UDID-AU".getBytes(StandardCharsets.UTF_8),
                                null,
                                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>"
                                        .getBytes(StandardCharsets.UTF_8),
                                null, null, null, null, null, "en_US", null, null, null, 1L);
                    }

                    @Override
                    public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs) {
                        return new WatchAnisetteCodec.AnisetteData(
                                "MID-AU".getBytes(StandardCharsets.UTF_8),
                                "OTP-AU".getBytes(StandardCharsets.UTF_8),
                                17106176L);
                    }
                };

        // Test all 4 au cases: trustedDeviceSecondaryAuth, secondaryAuth, absent (null), and unknown -> other.
        String[][] cases = new String[][]{
                {"trustedDeviceSecondaryAuth", "trustedDeviceSecondaryAuth"},
                {"secondaryAuth", "secondaryAuth"},
                {null, "absent"},
                {secretUnknownAu, "other"}
        };
        try {
            for (String[] testCase : cases) {
                String rawAu = testCase[0];
                String expectedTag = testCase[1];

                // Direct session secondaryActionDiagnosticTag() check.
                RecordingGsaTransport directTransport = new RecordingGsaTransport(
                        secretEmail.toCharArray(), secretPass.toCharArray(), leafCert, sk, true);
                directTransport.includeStatusAu = rawAu != null;
                directTransport.statusAuOverride = rawAu;
                try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                             AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                             () -> new WatchAnisetteCodec.AnisetteData(
                                     "MID-AU-D".getBytes(StandardCharsets.UTF_8),
                                     "OTP-AU-D".getBytes(StandardCharsets.UTF_8),
                                     17106176L),
                             null, null, devUuid, null, "en_US", "UTC", false,
                             () -> 1_760_000_000_000L, new SecureRandom(), directTransport);
                     AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                    assertNull(session.secondaryActionDiagnosticTag());
                    assertTrue(session.beginSignIn(secretEmail.toCharArray(), secretPass.toCharArray())
                            instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                    assertEquals(expectedTag, session.secondaryActionDiagnosticTag());
                }

                // End-to-end coordinator logDiagnostic check across 2FA stages.
                CopyOnWriteArrayList<String> diagLogs = new CopyOnWriteArrayList<>();
                CopyOnWriteArrayList<AppleAccountAuthStatusCodec.Snapshot> snapshots = new CopyOnWriteArrayList<>();
                RecordingGsaTransport coordTransport = new RecordingGsaTransport(
                        secretEmail.toCharArray(), secretPass.toCharArray(), leafCert, sk, true);
                coordTransport.includeStatusAu = rawAu != null;
                coordTransport.statusAuOverride = rawAu;
                coordTransport.failTrustedChallengeOnceWith500 = true;

                try (AppleAccountAuthCoordinator coord = new AppleAccountAuthCoordinator(
                        vault, watch, snapshots::add, coordTransport,
                        System::currentTimeMillis, new SecureRandom(), diagLogs::add)) {
                    int idx = snapshots.size();
                    assertTrue(coord.beginSignIn(
                            secretEmail.getBytes(StandardCharsets.UTF_8),
                            secretPass.getBytes(StandardCharsets.UTF_8),
                            "watch_direct", null).accepted());
                    awaitCountAfter(snapshots, idx,
                            s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR, 2);

                    assertTrue("Expected au=" + expectedTag + " in autoTriggerTwoFactor log: " + diagLogs,
                            diagLogs.stream().anyMatch(l ->
                                    l.contains("stage=autoTriggerTwoFactor")
                                            && l.endsWith(" au=" + expectedTag + "; values logged=false.")));

                    // Manual triggerTwoFactor failure -> au=<expectedTag>
                    coordTransport.nextTrustedChallengeResponse.set(
                            new AppleGsaHttpClient.HttpResponse(401, Map.of(), new byte[0], leafCert));
                    idx = snapshots.size();
                    assertTrue(coord.triggerTwoFactorChallenge().accepted());
                    awaitSnapshotAfter(snapshots, idx,
                            s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                                    && "SERVER_ERROR".equals(s.errorCode()));
                    assertTrue("Expected au=" + expectedTag + " in triggerTwoFactor log",
                            diagLogs.stream().anyMatch(l ->
                                    l.contains("stage=triggerTwoFactor")
                                            && l.endsWith(" au=" + expectedTag + "; values logged=false.")));

                    // requestSmsCode failure -> au=<expectedTag>
                    coordTransport.nextSmsRequestResponse.set(
                            new AppleGsaHttpClient.HttpResponse(403, Map.of(), new byte[0], leafCert));
                    idx = snapshots.size();
                    assertTrue(coord.requestSmsCode(1).accepted());
                    awaitSnapshotAfter(snapshots, idx,
                            s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                                    && "SERVER_ERROR".equals(s.errorCode()));
                    assertTrue("Expected au=" + expectedTag + " in requestSmsCode log",
                            diagLogs.stream().anyMatch(l ->
                                    l.contains("stage=requestSmsCode")
                                            && l.endsWith(" au=" + expectedTag + "; values logged=false.")));

                    // submitTwoFactorCode wrong code -> au=<expectedTag>
                    idx = snapshots.size();
                    assertTrue(coord.submitTwoFactorCode("123456".getBytes(StandardCharsets.UTF_8)).accepted());
                    awaitSnapshotAfter(snapshots, idx,
                            s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                                    && "INVALID_SECOND_FACTOR_CODE".equals(s.errorCode()));
                    assertTrue("Expected au=" + expectedTag + " in submitTwoFactorCode log",
                            diagLogs.stream().anyMatch(l ->
                                    l.contains("stage=submitTwoFactorCode")
                                            && l.endsWith(" au=" + expectedTag + "; values logged=false.")));

                    // submitSmsCode wrong code -> au=<expectedTag>
                    coordTransport.nextSmsSubmitResponse.set(new AppleGsaHttpClient.HttpResponse(
                            400, Map.of(),
                            "{\"serviceErrors\":[{\"code\":-21669}]}".getBytes(StandardCharsets.UTF_8),
                            leafCert));
                    idx = snapshots.size();
                    assertTrue(coord.submitSmsCode(1, "123456".getBytes(StandardCharsets.UTF_8)).accepted());
                    awaitSnapshotAfter(snapshots, idx,
                            s -> s.phase() == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                                    && "INVALID_SECOND_FACTOR_CODE".equals(s.errorCode()));
                    assertTrue("Expected au=" + expectedTag + " in submitSmsCode log",
                            diagLogs.stream().anyMatch(l ->
                                    l.contains("stage=submitSmsCode")
                                            && l.endsWith(" au=" + expectedTag + "; values logged=false.")));
                }

                for (String line : diagLogs) {
                    assertFalse("Leaked raw unknown Status.au value: " + line,
                            line.contains(secretUnknownAu));
                    assertTrue(line.endsWith("; values logged=false."));
                }
            }
        } finally {
            BridgeCodecSupport.wipe(devUuid);
            BridgeCodecSupport.wipe(sk);
            BridgeCodecSupport.wipe(leafCert);
        }
    }

    // -------------------------------------------------------------------------
    // 10. IDMSA /auth/verify/* Proxied Header Scoping & BuddyML <xmlui><alert>
    // -------------------------------------------------------------------------

    @Test
    public void idmsaSecondFactorEndpointsOmitProxiedHeadersInBothWatchDirectAndCompanionProxied()
            throws Exception {
        final String watchUdid = "WATCH-UDID-PROXIED-01";
        final String watchClientInfo = "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>";
        final String watchMid = "WATCH-MID-SCOPED";
        final String watchOtp = "WATCH-OTP-SCOPED";
        final long watchRinfo = 17106176L;
        final String compMid = "COMP-MID-SCOPED";
        final String compOtp = "COMP-OTP-SCOPED";
        final long compRinfo = 17106177L;

        byte[] leafCert = DurableFileIo.newSha256().digest("proxied-scope-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x5C);
        byte[] devUuid = "22223333-4444-4555-8666-777788889999".getBytes(StandardCharsets.UTF_8);
        byte[] watchUdidBytes = watchUdid.getBytes(StandardCharsets.UTF_8);
        byte[] watchClientInfoBytes = watchClientInfo.getBytes(StandardCharsets.UTF_8);
        char[] user = "proxied.scope@icloud.test".toCharArray();
        char[] pass = "ProxiedScopePass!1".toCharArray();
        char[] validCode = "654321".toCharArray();

        WatchAccountsInfoCodec.WatchAkDevice watchDevice = new WatchAccountsInfoCodec.WatchAkDevice(
                watchUdidBytes,
                null,
                watchClientInfoBytes,
                null, null, null, null, null, "en_US", null, null, null, 1L);

        try {
            // (a) WATCH_DIRECT with non-null WatchAkDevice:
            //     o="init", o="complete", /grandslam/GsService2/validate, and o="apptokens"
            //     MUST carry all 7 proxied headers (+ cpd proxied keys), while
            //     /auth/verify/trusteddevice, /auth/verify/phone, and /auth/verify/phone/securitycode
            //     MUST send primary Watch Anisette + X-Apple-Identity-Token and ZERO proxied headers.
            AppleGsaAuthSession.AnisetteSource watchSource = () -> new WatchAnisetteCodec.AnisetteData(
                    watchMid.getBytes(StandardCharsets.UTF_8),
                    watchOtp.getBytes(StandardCharsets.UTF_8),
                    watchRinfo);
            RecordingGsaTransport wdTransport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
            try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                         AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                         watchSource,
                         null,
                         watchDevice,
                         devUuid,
                         null, "en_US", "UTC", false,
                         () -> 1_760_000_000_000L, new SecureRandom(), wdTransport);
                 AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals(1, session.triggerTrustedDeviceChallenge().size());
                session.requestSmsCode(1);
                assertNotNull(session.submitTrustedDeviceCode(validCode));
                assertNotNull(session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));

                // Verify cpd for init, complete, and apptokens all carry the 7 proxied keys.
                assertEquals(3, wdTransport.recordedCpds.size());
                for (Map<?, ?> cpd : wdTransport.recordedCpds) {
                    assertHasAllProxiedCpdKeys(
                            cpd, watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);
                }

                // Verify HTTP headers on init, complete, validate, and apptokens carry all 7 proxied headers.
                List<RecordedCall> gsCalls = callsForPath(wdTransport.recordedRequests, "/grandslam/GsService2");
                assertEquals(3, gsCalls.size()); // init, complete, apptokens
                for (RecordedCall call : gsCalls) {
                    assertHasAllProxiedHeaders(
                            call.headers, watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);
                }
                RecordedCall validateCall = singleCallForPath(
                        wdTransport.recordedRequests, "/grandslam/GsService2/validate");
                assertHasAllProxiedHeaders(
                        validateCall.headers, watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);

                // Verify GET /auth/verify/trusteddevice and PUT /auth/verify/phone omit all proxied headers.
                RecordedCall trustedCall = singleCallForPath(
                        wdTransport.recordedRequests, "/auth/verify/trusteddevice");
                assertEquals("GET", trustedCall.method);
                assertPrimaryAnisetteAndIdentity(
                        trustedCall.headers, watchOtp, watchMid, Long.toString(watchRinfo));
                assertOmitsAllProxiedHeaders(trustedCall.headers);

                RecordedCall smsReqCall = singleCallForPath(
                        wdTransport.recordedRequests, "/auth/verify/phone");
                assertEquals("PUT", smsReqCall.method);
                assertPrimaryAnisetteAndIdentity(
                        smsReqCall.headers, watchOtp, watchMid, Long.toString(watchRinfo));
                assertOmitsAllProxiedHeaders(smsReqCall.headers);

                // Separate sign-in round on WATCH_DIRECT verifying POST /auth/verify/phone/securitycode.
                int callsBeforeSmsSubmitFlow = wdTransport.recordedRequests.size();
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertNotNull(session.submitSmsCode(1, validCode));
                List<RecordedCall> smsFlowCalls = wdTransport.recordedRequests.subList(
                        callsBeforeSmsSubmitFlow, wdTransport.recordedRequests.size());
                RecordedCall smsSubmitCall = singleCallForPath(smsFlowCalls, "/auth/verify/phone/securitycode");
                assertEquals("POST", smsSubmitCall.method);
                assertPrimaryAnisetteAndIdentity(
                        smsSubmitCall.headers, watchOtp, watchMid, Long.toString(watchRinfo));
                assertOmitsAllProxiedHeaders(smsSubmitCall.headers);

                // Separate sign-in round on WATCH_DIRECT verifying BuddyML POST /auth/verify/trusteddevice/securitycode
                // omits all proxied headers.
                int callsBeforeBuddyMlFlow = wdTransport.recordedRequests.size();
                wdTransport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200,
                        Map.of("X-Apple-I-Cont-Token", List.of("cont-wd-bml")),
                        ("<xmlui><page><pinView id=\"securityCode\" "
                                + "url=\"/auth/verify/trusteddevice/securitycode\" httpMethod=\"POST\"/>"
                                + "</page><serverInfo s=\"1\"/></xmlui>").getBytes(StandardCharsets.UTF_8),
                        leafCert));
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
                assertTrue(session.hasBuddyMlChallenge());
                assertNotNull(session.submitTrustedDeviceCode(validCode));
                List<RecordedCall> bmlFlowCalls = wdTransport.recordedRequests.subList(
                        callsBeforeBuddyMlFlow, wdTransport.recordedRequests.size());
                RecordedCall bmlSubmitCall = singleCallForPath(
                        bmlFlowCalls, "/auth/verify/trusteddevice/securitycode");
                assertEquals("POST", bmlSubmitCall.method);
                assertPrimaryAnisetteAndIdentity(
                        bmlSubmitCall.headers, watchOtp, watchMid, Long.toString(watchRinfo));
                assertOmitsAllProxiedHeaders(bmlSubmitCall.headers);
                assertEquals(List.of("application/x-buddyml"), bmlSubmitCall.headers.get("Accept"));
                assertNull(bmlSubmitCall.headers.get("Content-Type"));
            }

            // (b) COMPANION_PROXIED with non-null WatchAkDevice and watchAnisetteCalls counter:
            //     o="init" and o="complete" MUST fetch Watch Anisette and send Companion primary +
            //     Watch proxied headers; /auth/verify/trusteddevice, /auth/verify/phone, and
            //     /auth/verify/phone/securitycode MUST send Companion primary ONLY, ZERO proxied
            //     headers, and MUST NOT invoke watchAnisetteSource at all!
            AtomicInteger watchAnisetteCalls = new AtomicInteger();
            AtomicInteger companionAnisetteCalls = new AtomicInteger();
            AppleGsaAuthSession.AnisetteSource countingWatchSource = () -> {
                watchAnisetteCalls.incrementAndGet();
                return new WatchAnisetteCodec.AnisetteData(
                        watchMid.getBytes(StandardCharsets.UTF_8),
                        watchOtp.getBytes(StandardCharsets.UTF_8),
                        watchRinfo);
            };
            AppleGsaAuthSession.AnisetteSource countingCompanionSource = () -> {
                companionAnisetteCalls.incrementAndGet();
                return new WatchAnisetteCodec.AnisetteData(
                        compMid.getBytes(StandardCharsets.UTF_8),
                        compOtp.getBytes(StandardCharsets.UTF_8),
                        compRinfo);
            };
            RecordingGsaTransport cpTransport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
            try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                         AppleGsaAuthSession.AnisetteMode.COMPANION_PROXIED,
                         countingWatchSource,
                         countingCompanionSource,
                         watchDevice,
                         devUuid,
                         null, "en_US", "UTC", false,
                         () -> 1_760_000_000_000L, new SecureRandom(), cpTransport);
                 AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals("init + complete must fetch Watch Anisette twice", 2, watchAnisetteCalls.get());
                assertEquals(2, companionAnisetteCalls.get());

                List<RecordedCall> initCompleteCalls =
                        callsForPath(cpTransport.recordedRequests, "/grandslam/GsService2");
                assertEquals(2, initCompleteCalls.size());
                for (RecordedCall call : initCompleteCalls) {
                    assertEquals(List.of(compOtp), call.headers.get("X-Apple-I-MD"));
                    assertEquals(List.of(compMid), call.headers.get("X-Apple-I-MD-M"));
                    assertEquals(List.of(Long.toString(compRinfo)), call.headers.get("X-Apple-I-MD-RINFO"));
                    assertHasAllProxiedHeaders(
                            call.headers, watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);
                }
                assertEquals(2, cpTransport.recordedCpds.size());
                for (Map<?, ?> cpd : cpTransport.recordedCpds) {
                    assertHasAllProxiedCpdKeys(
                            cpd, watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);
                }

                // 3 IDMSA /auth/verify/* calls: ZERO watchAnisetteCalls increments, ZERO proxied headers.
                assertEquals(1, session.triggerTrustedDeviceChallenge().size());
                assertEquals("triggerTrustedDeviceChallenge must not fetch Watch Anisette",
                        2, watchAnisetteCalls.get());
                assertEquals(3, companionAnisetteCalls.get());

                session.requestSmsCode(1);
                assertEquals("requestSmsCode must not fetch Watch Anisette",
                        2, watchAnisetteCalls.get());
                assertEquals(4, companionAnisetteCalls.get());

                assertNotNull(session.submitSmsCode(1, validCode));
                assertEquals("submitSmsCode must not fetch Watch Anisette",
                        2, watchAnisetteCalls.get());
                assertEquals(5, companionAnisetteCalls.get());

                for (String verifyPath : List.of(
                        "/auth/verify/trusteddevice",
                        "/auth/verify/phone",
                        "/auth/verify/phone/securitycode")) {
                    RecordedCall call = singleCallForPath(cpTransport.recordedRequests, verifyPath);
                    assertPrimaryAnisetteAndIdentity(
                            call.headers, compOtp, compMid, Long.toString(compRinfo));
                    assertOmitsAllProxiedHeaders(call.headers);
                }

                // Post-2FA apptokens in COMPANION_PROXIED still fetches Watch Anisette and sends proxied headers.
                assertNotNull(session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
                assertEquals(3, watchAnisetteCalls.get());
                assertEquals(6, companionAnisetteCalls.get());
                List<RecordedCall> allGsCalls = callsForPath(cpTransport.recordedRequests, "/grandslam/GsService2");
                assertEquals(3, allGsCalls.size());
                assertHasAllProxiedHeaders(
                        allGsCalls.get(2).headers,
                        watchOtp, watchMid, Long.toString(watchRinfo), watchClientInfo, watchUdid);

                // Separate sign-in round on COMPANION_PROXIED verifying BuddyML postback sends
                // Companion primary ONLY, ZERO proxied headers, and does NOT invoke watchAnisetteSource!
                int callsBeforeCpBml = cpTransport.recordedRequests.size();
                cpTransport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200,
                        Map.of("X-Apple-I-Cont-Token", List.of("cont-cp-bml")),
                        ("<xmlui><page><pinView id=\"securityCode\" "
                                + "url=\"/auth/verify/trusteddevice/securitycode\" httpMethod=\"POST\"/>"
                                + "</page><serverInfo s=\"2\"/></xmlui>").getBytes(StandardCharsets.UTF_8),
                        leafCert));
                assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                assertEquals(5, watchAnisetteCalls.get());
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
                assertEquals("BuddyML trigger must not fetch Watch Anisette", 5, watchAnisetteCalls.get());
                assertNotNull(session.submitTrustedDeviceCode(validCode));
                assertEquals("BuddyML submit must not fetch Watch Anisette", 5, watchAnisetteCalls.get());
                List<RecordedCall> cpBmlFlow = cpTransport.recordedRequests.subList(
                        callsBeforeCpBml, cpTransport.recordedRequests.size());
                RecordedCall cpBmlSubmit = singleCallForPath(
                        cpBmlFlow, "/auth/verify/trusteddevice/securitycode");
                assertEquals("POST", cpBmlSubmit.method);
                assertPrimaryAnisetteAndIdentity(
                        cpBmlSubmit.headers, compOtp, compMid, Long.toString(compRinfo));
                assertOmitsAllProxiedHeaders(cpBmlSubmit.headers);
            }

            // (c) Verify formatTimeZoneOffsetSeconds & normalizeAkAction allowlist helpers.
            long winterEpochMs = 1_736_899_200_000L; // 2025-01-15T00:00:00Z
            long summerEpochMs = 1_752_537_600_000L; // 2025-07-15T00:00:00Z
            assertEquals("0", AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("UTC", winterEpochMs));
            assertEquals("-18000",
                    AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("America/New_York", winterEpochMs));
            assertEquals("-14400",
                    AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("America/New_York", summerEpochMs));
            assertEquals("-28800",
                    AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("PST", winterEpochMs));
            assertEquals("-25200",
                    AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("PST", summerEpochMs));
            assertEquals("0", AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("Invalid/Zone", winterEpochMs));
            assertEquals("0", AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds("   ", winterEpochMs));
            assertEquals("0", AppleGsaProtocolSupport.formatTimeZoneOffsetSeconds(null, winterEpochMs));

            assertEquals("complete", AppleGsaProtocolSupport.normalizeAkAction(" COMPLETE "));
            assertEquals("continue", AppleGsaProtocolSupport.normalizeAkAction("continue"));
            assertEquals("cancel", AppleGsaProtocolSupport.normalizeAkAction("Cancel"));
            assertEquals("teardown", AppleGsaProtocolSupport.normalizeAkAction("teardown"));
            assertEquals("read", AppleGsaProtocolSupport.normalizeAkAction("read"));
            assertEquals("delete", AppleGsaProtocolSupport.normalizeAkAction("delete"));
            assertEquals("start-icsc", AppleGsaProtocolSupport.normalizeAkAction("start-icsc"));
            assertEquals("mk-validation", AppleGsaProtocolSupport.normalizeAkAction("mk-validation"));
            assertEquals("none", AppleGsaProtocolSupport.normalizeAkAction("unknown-secret-action"));
            assertEquals("none", AppleGsaProtocolSupport.normalizeAkAction(""));
            assertEquals("none", AppleGsaProtocolSupport.normalizeAkAction(null));
        } finally {
            watchDevice.destroy();
            BridgeCodecSupport.wipe(watchUdidBytes);
            BridgeCodecSupport.wipe(watchClientInfoBytes);
            BridgeCodecSupport.wipe(devUuid);
            BridgeCodecSupport.wipe(sk);
            BridgeCodecSupport.wipe(leafCert);
            Arrays.fill(user, '\0');
            Arrays.fill(pass, '\0');
            Arrays.fill(validCode, '\0');
        }
    }

    @Test
    public void trustedDeviceChallengeDetectsXmluiErrorAlertAndHandlesXmlEdgeCases() throws Exception {
        final String secretAlertText = "SECRET_ALERT_TEXT";
        byte[] alertSelfClosing = (
                "<xmlui><alert message=\"Could not connect to iCloud\" cancelButtonTitle=\"OK\"/></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] alertWithSecret = (
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<xmlui><alert title=\"Cannot Sign In\" message=\"" + secretAlertText + "\">"
                        + "<button>OK</button></alert></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] alertBeforePage = (
                "<xmlui><alert title=\"Notice\"/><page><navigationBar title=\"2FA\"/></page></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] pageInRootAttrThenAlert = (
                "<xmlui title=\"<page/>\"><alert message=\"err\"/></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] alertInRootAttrNoRealAlert = (
                "<xmlui title=\"<alert/>\"><button>OK</button></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] commentCdataAndPrefixTag = (
                "<xmlui><!-- <alert/> --><![CDATA[<alert/>]]><alertBox/></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] alertWithMixedQuotesHidingPage = (
                "<xmlui><alert title=\"don't > <page/> still inside\"><button>OK</button></alert></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] rootWithMixedQuotesHidingPage = (
                "<xmlui title=\"don't > <page/>\"><alert/></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] navWithMixedQuotesHidingAlert = (
                "<xmlui><nav title='a \" > <alert/> c'/><button>OK</button></xmlui>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] unclosedComment = "<xmlui><!-- unclosed comment".getBytes(StandardCharsets.UTF_8);
        byte[] unclosedPi = "<xmlui><?pi unclosed".getBytes(StandardCharsets.UTF_8);
        byte[] unclosedCdata = "<xmlui><![CDATA[unclosed".getBytes(StandardCharsets.UTF_8);
        byte[] unclosedAlertAttr = "<xmlui><alert title=\"abc".getBytes(StandardCharsets.UTF_8);
        byte[] internalDtdXmlui = (
                "<!DOCTYPE xmlui [<!ENTITY x \"y\">]><xmlui><alert/></xmlui>")
                .getBytes(StandardCharsets.UTF_8);

        // (a) Direct unit checks on AppleGsaAuthSession.classifyTrustedDeviceBody(...)
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(alertSelfClosing));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(alertWithSecret));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(
                        "<XMLUI><ALERT message=\"err\"/></XMLUI>".getBytes(StandardCharsets.UTF_8)));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(alertBeforePage));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(pageInRootAttrThenAlert));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(alertInRootAttrNoRealAlert));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(commentCdataAndPrefixTag));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(alertWithMixedQuotesHidingPage));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(rootWithMixedQuotesHidingPage));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(navWithMixedQuotesHidingAlert));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(unclosedComment));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(unclosedPi));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(unclosedCdata));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.XMLUI_ERROR_ALERT,
                AppleGsaAuthSession.classifyTrustedDeviceBody(unclosedAlertAttr));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(
                        "<xmlui><alert".getBytes(StandardCharsets.UTF_8)));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(
                        "<xmluiFoo><alert/></xmluiFoo>".getBytes(StandardCharsets.UTF_8)));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.OTHER,
                AppleGsaAuthSession.classifyTrustedDeviceBody(
                        "<xmlui></alert></xmlui>".getBytes(StandardCharsets.UTF_8)));
        assertEquals(AppleGsaAuthSession.TrustedDeviceBodyKind.PLIST,
                AppleGsaAuthSession.classifyTrustedDeviceBody(internalDtdXmlui));

        // (b) Live session triggerTrustedDeviceChallenge() checks
        byte[] leafCert = DurableFileIo.newSha256().digest("xmlui-alert-leaf".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x6D);
        byte[] devUuid = "33334444-5555-4666-8777-888899990000".getBytes(StandardCharsets.UTF_8);
        char[] user = "xmlui.alert@icloud.test".toCharArray();
        char[] pass = "XmluiAlertPass!9".toCharArray();
        AppleGsaAuthSession.AnisetteSource anisSource = () -> new WatchAnisetteCodec.AnisetteData(
                "MID-XMLUI".getBytes(StandardCharsets.UTF_8),
                "OTP-XMLUI".getBytes(StandardCharsets.UTF_8),
                17106176L);

        RecordingGsaTransport transport = new RecordingGsaTransport(user, pass, leafCert, sk, true);
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT, anisSource, null, null,
                     devUuid, null, "en_US", "UTC", false,
                     () -> 1_760_000_000_000L, new SecureRandom(), transport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);

            // 1) Self-closing <xmlui><alert .../></xmlui> -> SERVER_ERROR (200), commits X-Apple-I-Cont-Token.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of("X-Apple-I-Cont-Token", List.of("cont-from-alert-1")),
                    alertSelfClosing,
                    leafCert));
            AppleGsaAuthSession.AuthException err1 = assertThrows(
                    AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err1.errorCode());
            assertEquals(Integer.valueOf(200), err1.httpStatusCode());
            assertNull(err1.appleErrorCode());
            assertFalse(err1.getMessage().contains("Could not connect to iCloud"));
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 2) <xmlui><alert ... message="SECRET_ALERT_TEXT">...</alert></xmlui> -> SERVER_ERROR (200),
            //    verifies previous X-Apple-I-Cont-Token was sent, commits updated token, and leaks ZERO alert text.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of("X-Apple-I-Cont-Token", List.of("cont-from-alert-2")),
                    alertWithSecret,
                    leafCert));
            AppleGsaAuthSession.AuthException err2 = assertThrows(
                    AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
            assertEquals(List.of("cont-from-alert-1"),
                    transport.lastTrustedChallengeHeaders.get("X-Apple-I-Cont-Token"));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err2.errorCode());
            assertEquals(Integer.valueOf(200), err2.httpStatusCode());
            assertFalse("Exception message must not leak alert text",
                    err2.getMessage().contains(secretAlertText));
            assertFalse("Exception message must not leak alert title",
                    err2.getMessage().contains("Cannot Sign In"));

            // 3) <xmlui><alert .../><page>...</page></xmlui> -> OTHER -> succeeds cleanly & receives committed token.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), alertBeforePage, leafCert));
            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
            assertEquals(List.of("cont-from-alert-2"),
                    transport.lastTrustedChallengeHeaders.get("X-Apple-I-Cont-Token"));

            // 4) <page/> inside root <xmlui> quoted attribute + real <alert/> -> SERVER_ERROR (200).
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), pageInRootAttrThenAlert, leafCert));
            AppleGsaAuthSession.AuthException err4 = assertThrows(
                    AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err4.errorCode());
            assertEquals(Integer.valueOf(200), err4.httpStatusCode());

            // 5) <alert/> inside root <xmlui> quoted attribute only -> OTHER -> succeeds cleanly.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), alertInRootAttrNoRealAlert, leafCert));
            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

            // 6) Comment, CDATA, and <alertBox/> -> OTHER -> succeeds cleanly.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), commentCdataAndPrefixTag, leafCert));
            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

            // 7) Double-quoted attributes with unpaired '\'' hiding "> <page/>" (on <alert> and <xmlui>) -> SERVER_ERROR (200).
            for (byte[] mixedQuotesHidingPage : List.of(
                    alertWithMixedQuotesHidingPage, rootWithMixedQuotesHidingPage)) {
                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of(), mixedQuotesHidingPage, leafCert));
                AppleGsaAuthSession.AuthException err7 = assertThrows(
                        AppleGsaAuthSession.AuthException.class, session::triggerTrustedDeviceChallenge);
                assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err7.errorCode());
                assertEquals(Integer.valueOf(200), err7.httpStatusCode());
            }

            // 8) Single-quoted attribute on non-<page> tag with unpaired '"' hiding "> <alert/>" -> OTHER -> succeeds cleanly.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), navWithMixedQuotesHidingAlert, leafCert));
            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());

            // 9) Unclosed comment / PI / CDATA -> OTHER -> succeeds cleanly without throwing/looping.
            for (byte[] unclosedBody : List.of(unclosedComment, unclosedPi, unclosedCdata)) {
                transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of(), unclosedBody, leafCert));
                assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
            }

            // 10) Internal DTD subset on <xmlui> -> still fails closed in BoundedXmlPlistParser.
            transport.nextTrustedChallengeResponse.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), internalDtdXmlui, leafCert));
            IOException dtdEx = assertThrows(IOException.class, session::triggerTrustedDeviceChallenge);
            assertEquals("Internal DTD subset is not permitted", dtdEx.getMessage());
        } finally {
            BridgeCodecSupport.wipe(devUuid);
            BridgeCodecSupport.wipe(sk);
            BridgeCodecSupport.wipe(leafCert);
            Arrays.fill(user, '\0');
            Arrays.fill(pass, '\0');
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static final List<String> PROXIED_HEADER_NAMES = List.of(
            "X-Apple-I-Proxied-MD",
            "X-Apple-I-Proxied-MD-M",
            "X-Apple-I-Proxied-MD-RINFO",
            "X-MMe-Proxied-Client-Info",
            "X-Mme-Proxied-Device-Id",
            "X-Apple-I-Proxied-ICSCREC",
            "X-Apple-I-Proxied-PRK-Gen");

    private static void assertPrimaryAnisetteAndIdentity(
            Map<String, List<String>> headers,
            String expectedOtp,
            String expectedMid,
            String expectedRinfo) {
        assertEquals(List.of(expectedOtp), headers.get("X-Apple-I-MD"));
        assertEquals(List.of(expectedMid), headers.get("X-Apple-I-MD-M"));
        assertEquals(List.of(expectedRinfo), headers.get("X-Apple-I-MD-RINFO"));
        assertNotNull("Expected X-Apple-Identity-Token", headers.get("X-Apple-Identity-Token"));
        assertFalse(headers.get("X-Apple-Identity-Token").isEmpty());
    }

    private static void assertHasAllProxiedHeaders(
            Map<String, List<String>> headers,
            String expectedOtp,
            String expectedMid,
            String expectedRinfo,
            String expectedClientInfo,
            String expectedUdid) {
        assertEquals(List.of(expectedOtp), headers.get("X-Apple-I-Proxied-MD"));
        assertEquals(List.of(expectedMid), headers.get("X-Apple-I-Proxied-MD-M"));
        assertEquals(List.of(expectedRinfo), headers.get("X-Apple-I-Proxied-MD-RINFO"));
        assertEquals(List.of(expectedClientInfo), headers.get("X-MMe-Proxied-Client-Info"));
        assertEquals(List.of(expectedUdid), headers.get("X-Mme-Proxied-Device-Id"));
        assertEquals(List.of("true"), headers.get("X-Apple-I-Proxied-ICSCREC"));
        assertEquals(List.of("true"), headers.get("X-Apple-I-Proxied-PRK-Gen"));
    }

    private static void assertHasAllProxiedCpdKeys(
            Map<?, ?> cpd,
            String expectedOtp,
            String expectedMid,
            String expectedRinfo,
            String expectedClientInfo,
            String expectedUdid) {
        assertEquals(expectedOtp, cpd.get("X-Apple-I-Proxied-MD"));
        assertEquals(expectedMid, cpd.get("X-Apple-I-Proxied-MD-M"));
        assertEquals(expectedRinfo, cpd.get("X-Apple-I-Proxied-MD-RINFO"));
        assertEquals(expectedClientInfo, cpd.get("X-MMe-Proxied-Client-Info"));
        assertEquals(expectedUdid, cpd.get("X-Mme-Proxied-Device-Id"));
        assertEquals(Boolean.TRUE, cpd.get("X-Apple-I-Proxied-ICSCREC"));
        assertEquals(Boolean.TRUE, cpd.get("X-Apple-I-Proxied-PRK-Gen"));
    }

    private static void assertOmitsAllProxiedHeaders(Map<String, List<String>> headers) {
        for (String name : PROXIED_HEADER_NAMES) {
            assertFalse("Unexpected proxied header " + name, headers.containsKey(name));
        }
        for (String key : headers.keySet()) {
            assertFalse("Unexpected proxied header key " + key,
                    key.toLowerCase(Locale.ROOT).contains("proxied"));
        }
    }

    private static List<RecordedCall> callsForPath(List<RecordedCall> calls, String path) {
        List<RecordedCall> matches = new ArrayList<>();
        for (RecordedCall call : calls) {
            if (path.equals(call.uri.getPath())) {
                matches.add(call);
            }
        }
        return matches;
    }

    private static RecordedCall singleCallForPath(List<RecordedCall> calls, String path) {
        List<RecordedCall> matches = callsForPath(calls, path);
        assertEquals("Expected exactly 1 call to " + path, 1, matches.size());
        return matches.get(0);
    }

    private static Set<String> fingerprintSet(X509Certificate[] certs) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (certs != null) {
            for (X509Certificate cert : certs) {
                if (cert != null) {
                    set.add(AppleRootCaTrust.sha256Hex(cert));
                }
            }
        }
        return set;
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static AppleAccountAuthStatusCodec.Snapshot awaitSnapshot(
            List<AppleAccountAuthStatusCodec.Snapshot> list,
            Predicate<AppleAccountAuthStatusCodec.Snapshot> pred) throws InterruptedException {
        return awaitSnapshotAfter(list, 0, pred);
    }

    private static AppleAccountAuthStatusCodec.Snapshot awaitSnapshotAfter(
            List<AppleAccountAuthStatusCodec.Snapshot> list,
            int fromIndex,
            Predicate<AppleAccountAuthStatusCodec.Snapshot> pred) throws InterruptedException {
        return awaitCountAfter(list, fromIndex, pred, 1);
    }

    private static AppleAccountAuthStatusCodec.Snapshot awaitCountAfter(
            List<AppleAccountAuthStatusCodec.Snapshot> list,
            int fromIndex,
            Predicate<AppleAccountAuthStatusCodec.Snapshot> pred,
            int requiredMatches) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            int matches = 0;
            for (int i = fromIndex; i < list.size(); i++) {
                AppleAccountAuthStatusCodec.Snapshot s = list.get(i);
                if (pred.test(s) && ++matches >= requiredMatches) {
                    return s;
                }
            }
            Thread.sleep(10L);
        }
        throw new AssertionError("Timed out waiting for snapshot; latest="
                + (list.isEmpty() ? "none" : list.get(list.size() - 1)));
    }

    /**
     * Builds a valid self-signed EC P-256 X.509 v3 certificate in pure Java (zero external test
     * dependencies) to verify untrusted roots are rejected by {@link AppleRootCaTrust}.
     */
    private static X509Certificate generateUntrustedSelfSignedEcCert() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        // OID 1.2.840.10045.4.3.2 (ecdsa-with-SHA256)
        byte[] sigAlg = derSeq(derOid(new byte[]{0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x04, 0x03, 0x02}));
        // CN=untrusted.test
        byte[] cnAttr = derSeq(
                derOid(new byte[]{0x55, 0x04, 0x03}),
                derTag(0x0C, "untrusted.test".getBytes(StandardCharsets.UTF_8)));
        byte[] name = derSeq(derTag(0x31, cnAttr));
        byte[] validity = derSeq(
                derTag(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                derTag(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] version = derTag(0xA0, derInt(BigInteger.valueOf(2)));
        byte[] serial = derInt(BigInteger.valueOf(1));
        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbs = derSeq(version, serial, sigAlg, name, validity, name, spki);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();
        byte[] sigBitString = new byte[sigBytes.length + 1];
        sigBitString[0] = 0; // zero unused bits
        System.arraycopy(sigBytes, 0, sigBitString, 1, sigBytes.length);

        byte[] certDer = derSeq(tbs, sigAlg, derTag(0x03, sigBitString));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
    }

    private static byte[] derSeq(byte[]... elements) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] el : elements) {
            out.write(el, 0, el.length);
        }
        return derTag(0x30, out.toByteArray());
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag(0x06, oidBytes);
    }

    private static byte[] derInt(BigInteger value) {
        return derTag(0x02, value.toByteArray());
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 0x80) {
            out.write(len);
        } else if (len <= 0xFF) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private record RecordedCall(URI uri, String method, Map<String, List<String>> headers) { }

    private static final class RecordingGsaTransport implements AppleGsaHttpClient.HttpTransport {
        private final char[] user;
        private final char[] pass;
        private final byte[] leafCert;
        private final byte[] sk;
        private final boolean require2fa;

        final List<RecordedCall> recordedRequests = new CopyOnWriteArrayList<>();
        final List<Map<?, ?>> recordedCpds = new CopyOnWriteArrayList<>();
        final Map<String, String> extraBagUrls = new LinkedHashMap<>();
        final AtomicReference<AppleGsaHttpClient.HttpResponse> nextTrustedChallengeResponse =
                new AtomicReference<>();
        final AtomicReference<AppleGsaHttpClient.HttpResponse> nextSmsRequestResponse =
                new AtomicReference<>();
        final AtomicReference<AppleGsaHttpClient.HttpResponse> nextSmsSubmitResponse =
                new AtomicReference<>();
        volatile URI lastTrustedChallengeUri;
        volatile String lastTrustedChallengeMethod;
        volatile Map<String, List<String>> lastTrustedChallengeHeaders;
        volatile String lastValidateMethod;
        volatile List<String> lastValidateAcceptHeader;
        volatile boolean failTrustedChallengeOnceWith500;
        volatile boolean rejectPassbookAppToken;
        volatile Long injectCompleteErrorOnce;
        volatile boolean bareDictSpdAndEt;
        volatile boolean includeSecondaryAuthInBag;
        volatile boolean omitTrustedDeviceSecondaryAuthInBag;
        volatile boolean includeStatusAu = true;
        volatile String statusAuOverride = "secondaryAuth";

        private byte[] salt;
        private BigInteger b;
        private BigInteger bigB;
        private BigInteger v;
        private byte[] lastA2k;

        RecordingGsaTransport(char[] user, char[] pass, byte[] leafCert, byte[] sk, boolean require2fa) {
            this.user = user.clone();
            this.pass = pass.clone();
            this.leafCert = leafCert.clone();
            this.sk = sk.clone();
            this.require2fa = require2fa;
        }

        @Override
        public AppleGsaHttpClient.HttpResponse execute(AppleGsaHttpClient.HttpRequest req) throws IOException {
            if (req.policy() == AppleGsaHttpClient.EndpointPolicy.COMPANION_ANISETTE) {
                byte[] json = ("{\"X-Apple-I-MD\":\"COMP-OTP-DIAG\",\"X-Apple-I-MD-M\":\"COMP-MID-DIAG\","
                        + "\"X-Apple-I-MD-RINFO\":\"17106176\"}").getBytes(StandardCharsets.UTF_8);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), json, leafCert);
            }
            recordedRequests.add(new RecordedCall(req.uri(), req.method(), req.headers()));
            String path = req.uri().getPath();
            if (path.startsWith("/grandslam/GsService2/lookup/v2")) {
                LinkedHashMap<String, Object> urls = new LinkedHashMap<>();
                urls.put("gsService", "https://gsa.apple.com/grandslam/GsService2");
                urls.put("validateCode", "https://gsa.apple.com/grandslam/GsService2/validate");
                if (includeSecondaryAuthInBag) {
                    urls.put("secondaryAuth", "https://gsa.apple.com/auth");
                }
                if (!omitTrustedDeviceSecondaryAuthInBag) {
                    urls.put("trustedDeviceSecondaryAuth", "https://gsas.apple.com/auth/verify/trusteddevice");
                }
                urls.put("trustedDevices", "https://gsa.apple.com/appleid/account/manage/security/devices");
                urls.putAll(extraBagUrls);
                byte[] bag = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("urls", urls),
                        16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bag, leafCert);
            }
            if ("/grandslam/GsService2".equals(path)) {
                return handleGsService(req);
            }
            if ("/auth/verify/trusteddevice".equals(path)) {
                lastTrustedChallengeUri = req.uri();
                lastTrustedChallengeMethod = req.method();
                lastTrustedChallengeHeaders = req.headers();
                AppleGsaHttpClient.HttpResponse custom = nextTrustedChallengeResponse.getAndSet(null);
                if (custom != null) {
                    return custom;
                }
                if (failTrustedChallengeOnceWith500) {
                    failTrustedChallengeOnceWith500 = false;
                    return new AppleGsaHttpClient.HttpResponse(500, Map.of(), "{}".getBytes(StandardCharsets.UTF_8),
                            leafCert);
                }
                byte[] json = ("{\"trustedPhoneNumbers\":[{\"id\":1,\"numberWithDialCode\":\"••• 1234\","
                        + "\"pushMode\":\"sms\"}]}").getBytes(StandardCharsets.UTF_8);
                return new AppleGsaHttpClient.HttpResponse(
                        200, Map.of("X-Apple-I-Cont-Token", List.of("cont-diag")), json, leafCert);
            }
            if ("/auth/verify/trusteddevice/securitycode".equals(path)) {
                LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>(post2faHeaders());
                hdrs.put("X-Apple-AK-Action", List.of("complete"));
                return new AppleGsaHttpClient.HttpResponse(200, hdrs, new byte[0], leafCert);
            }
            if ("/grandslam/GsService2/validate".equals(path)) {
                lastValidateMethod = req.method();
                lastValidateAcceptHeader = req.headers().get("Accept");
                String code = req.headers().get("security-code").get(0);
                if (!"654321".equals(code)) {
                    byte[] err = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", -21669L, "hsc", 200L))),
                            4096, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), err, leafCert);
                }
                return new AppleGsaHttpClient.HttpResponse(200, post2faHeaders(), new byte[0], leafCert);
            }
            if ("/auth/verify/phone".equals(path)) {
                AppleGsaHttpClient.HttpResponse custom = nextSmsRequestResponse.getAndSet(null);
                if (custom != null) {
                    return custom;
                }
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), "{}".getBytes(StandardCharsets.UTF_8),
                        leafCert);
            }
            if ("/auth/verify/phone/securitycode".equals(path)) {
                AppleGsaHttpClient.HttpResponse custom = nextSmsSubmitResponse.getAndSet(null);
                if (custom != null) {
                    return custom;
                }
                return new AppleGsaHttpClient.HttpResponse(200, post2faHeaders(), "{}".getBytes(StandardCharsets.UTF_8),
                        leafCert);
            }
            throw new IOException("Unexpected mock URI: " + req.uri());
        }

        private AppleGsaHttpClient.HttpResponse handleGsService(AppleGsaHttpClient.HttpRequest req)
                throws IOException {
            Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    req.body(), 64 * 1024, 16, 1024);
            Map<?, ?> r = (Map<?, ?>) root.get("Request");
            Object cpdObj = r.get("cpd");
            if (cpdObj instanceof Map<?, ?> cpdMap) {
                recordedCpds.add(new LinkedHashMap<>(cpdMap));
            }
            String op = (String) r.get("o");
            if ("init".equals(op)) {
                lastA2k = (byte[]) r.get("A2k");
                salt = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
                byte[] derived = AppleGsaSrpClient.derivePasswordKey(pass, "s2k", salt, 1000, false);
                MessageDigest mdX = DurableFileIo.newSha256();
                mdX.update(salt);
                MessageDigest mdInner = DurableFileIo.newSha256();
                mdInner.update((byte) ':');
                mdInner.update(derived);
                mdX.update(mdInner.digest());
                BigInteger x = new BigInteger(1, mdX.digest());
                v = AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N);
                b = BigInteger.valueOf(2027);
                bigB = AppleGsaSrpClient.multiplierK().multiply(v)
                        .add(AppleGsaSrpClient.G.modPow(b, AppleGsaSrpClient.N))
                        .mod(AppleGsaSrpClient.N);
                byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of(
                                "Status", Map.of("ec", 0L, "hsc", 200L),
                                "sp", "s2k",
                                "s", salt,
                                "i", 1000L,
                                "B", AppleGsaSrpClient.pad256(bigB),
                                "c", "neg1-cookie")),
                        16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
            }
            if ("complete".equals(op)) {
                if (injectCompleteErrorOnce != null) {
                    long ec = injectCompleteErrorOnce.longValue();
                    injectCompleteErrorOnce = null;
                    byte[] err = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", ec, "hsc", 200L))),
                            4096, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), err, leafCert);
                }
                try {
                    byte[] m1 = (byte[]) r.get("M1");
                    BigInteger bigA = new BigInteger(1, lastA2k);
                    byte[] padA = AppleGsaSrpClient.pad256(bigA);
                    byte[] padB = AppleGsaSrpClient.pad256(bigB);
                    MessageDigest mdU = DurableFileIo.newSha256();
                    mdU.update(padA);
                    mdU.update(padB);
                    BigInteger u = new BigInteger(1, mdU.digest());
                    BigInteger sharedS = bigA.multiply(v.modPow(u, AppleGsaSrpClient.N))
                            .mod(AppleGsaSrpClient.N).modPow(b, AppleGsaSrpClient.N);
                    byte[] k = DurableFileIo.newSha256().digest(AppleGsaSrpClient.pad256(sharedS));
                    MessageDigest mdM2 = DurableFileIo.newSha256();
                    mdM2.update(padA);
                    mdM2.update(m1);
                    mdM2.update(k);
                    byte[] m2 = mdM2.digest();

                    byte[] spdPlain;
                    if (bareDictSpdAndEt) {
                        String skB64 = Base64.getEncoder().encodeToString(sk);
                        spdPlain = (
                                "<dict>"
                                        + "<key>adsid</key><string>001-BARE-ADSID</string>"
                                        + "<key>dsid</key><integer>1122334455</integer>"
                                        + "<key>GsIdmsToken</key><string>gs-master-bare</string>"
                                        + "<key>sk</key><data>" + skB64 + "</data>"
                                        + "<key>c</key><string>spd-cookie-bare</string>"
                                        + "<key>idmsdata</key><string>idms-from-bare-spd</string>"
                                        + "<key>t</key><dict>"
                                        + "<key>" + AppleAccountVaultCodec.TOKEN_PET + "</key><dict>"
                                        + "<key>token</key><string>pet-from-bare-spd</string>"
                                        + "<key>duration</key><integer>600</integer>"
                                        + "</dict></dict>"
                                        + "<key>active</key><true/>"
                                        + "</dict>").getBytes(StandardCharsets.UTF_8);
                    } else {
                        spdPlain = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("adsid", "001-DIAG-ADSID",
                                        "dsid", "1122334455",
                                        "GsIdmsToken", "gs-master-diag",
                                        "sk", sk,
                                        "c", "spd-cookie-diag",
                                        "idmsdata", "idms-from-spd"),
                                16 * 1024, 8, 128);
                    }
                    byte[] spd = AppleGsaSrpClient.encryptSpdForTest(k, spdPlain);
                    byte[] np = AppleGsaSrpClient.computeNegotiationProofForTest(
                            k, List.of("s2k", "s2k_fo"), false, "s2k", spd, leafCert);
                    LinkedHashMap<String, Object> status = new LinkedHashMap<>();
                    status.put("ec", 0L);
                    status.put("hsc", require2fa ? 409L : 200L);
                    if (require2fa && includeStatusAu && statusAuOverride != null) {
                        status.put("au", statusAuOverride);
                    }
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of(
                                    "Status", status,
                                    "M2", m2,
                                    "np", np,
                                    "spd", spd)),
                            32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("SRP complete failed", gse);
                }
            }
            if ("apptokens".equals(op)) {
                @SuppressWarnings("unchecked")
                List<String> apps = (List<String>) r.get("app");
                String appId = apps.get(0);
                if (rejectPassbookAppToken && AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH.equals(appId)) {
                    byte[] err = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", -20101L, "hsc", 200L))),
                            4096, 8, 64);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), err, leafCert);
                }
                try {
                    byte[] etPlain;
                    if (bareDictSpdAndEt) {
                        etPlain = (
                                "<dict><key>t</key><dict>"
                                        + "<key>" + appId + "</key><dict>"
                                        + "<key>token</key><string>minted-bare-" + appId + "</string>"
                                        + "<key>duration</key><integer>3600</integer>"
                                        + "</dict></dict></dict>").getBytes(StandardCharsets.UTF_8);
                    } else {
                        etPlain = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("t", Map.of(appId, Map.of("token", "minted-" + appId, "duration", 3600L))),
                                16 * 1024, 8, 128);
                    }
                    byte[] iv16 = new byte[16];
                    Arrays.fill(iv16, (byte) 0x33);
                    byte[] et = AppleGsaSrpClient.encryptAppTokensEtForTest(sk, iv16, etPlain);
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of(
                                    "Status", Map.of("ec", 0L, "hsc", 200L),
                                    "et", et)),
                            32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCert);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("apptokens failed", gse);
                }
            }
            throw new IOException("Unsupported op: " + op);
        }

        private Map<String, List<String>> post2faHeaders() {
            String plt = b64("com.apple.gs.idms.plt:plt-diag-secret:86400");
            String idms = b64("com.apple.gs.idmsdata:idms-diag-secret:3600");
            LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>();
            hdrs.put("X-Apple-Identity-Token", List.of(b64("com.apple.gs.idms:gs-master-diag:86400")));
            hdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(sk)));
            hdrs.put("X-Apple-Encrypted-Session-Key", List.of(b64("enc-sk-diag-bytes")));
            hdrs.put("X-Apple-PE-Token", List.of(b64("com.apple.gs.idms.pet:pet-header-diag:600")));
            hdrs.put("X-Apple-GS-Token", List.of(plt + "," + idms));
            hdrs.put("X-Apple-AK-Auth-Type", List.of("HSA2"));
            return hdrs;
        }

        private static String b64(String s) {
            return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
