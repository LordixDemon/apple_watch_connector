package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.OkHttpClient;

/**
 * Unified TLS trust store combining platform system root CAs with Apple's three official
 * Root CAs ({@code Apple Root CA}, {@code Apple Root CA - G2}, {@code Apple Root CA - G3})
 * via a single platform {@link TrustManagerFactory}.
 *
 * <p>Android's system trust store omits Apple's private Root CAs that sign
 * {@code gsa.apple.com} and related AuthKit endpoints. Rather than wrapping a custom composite
 * {@link X509TrustManager} (which breaks Conscrypt's {@code X509TrustManagerExtensions} on
 * Android API 33–37 and SunJSSE {@code X509ExtendedTrustManager} hostname/SNI checks), this class
 * loads all platform roots plus the three SHA-256-verified Apple Root CAs into one in-memory
 * {@link KeyStore} and initializes the platform's own {@link TrustManagerFactory}. Used strictly
 * for allowlisted {@link AppleGsaHttpClient.EndpointPolicy#APPLE_GSA} requests while leaving
 * OkHttp's strict default hostname verifier untouched. Strictly Android API 33 compatible.</p>
 */
final class AppleRootCaTrust {
    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();

    // Official Apple Root CAs exported from /System/Library/Keychains/SystemRootCertificates.keychain.
    // Apple Root CA (2006-04-25 to 2035-02-09)
    static final String SHA256_APPLE_ROOT_CA_G1 =
            "B0B1730ECBC7FF4505142C49F1295E6EDA6BCAED7E2C68C5BE91B5A11001F024";
    private static final String APPLE_ROOT_CA_G1_DER_B64 =
            "MIIEuzCCA6OgAwIBAgIBAjANBgkqhkiG9w0BAQUFADBiMQswCQYDVQQGEwJVUzET" +
            "MBEGA1UEChMKQXBwbGUgSW5jLjEmMCQGA1UECxMdQXBwbGUgQ2VydGlmaWNhdGlv" +
            "biBBdXRob3JpdHkxFjAUBgNVBAMTDUFwcGxlIFJvb3QgQ0EwHhcNMDYwNDI1MjE0" +
            "MDM2WhcNMzUwMjA5MjE0MDM2WjBiMQswCQYDVQQGEwJVUzETMBEGA1UEChMKQXBw" +
            "bGUgSW5jLjEmMCQGA1UECxMdQXBwbGUgQ2VydGlmaWNhdGlvbiBBdXRob3JpdHkx" +
            "FjAUBgNVBAMTDUFwcGxlIFJvb3QgQ0EwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAw" +
            "ggEKAoIBAQDkkakJH5HbHkdQ6wXtXnmELes2oldMVeyLGYne+Uts9QerIjAC6Bg+" +
            "+FAJ039BqJj50cpmnCRrEdCju+QbKsMflZ56DKRHi1vUFjczy8QPTc4UadHJGXL1" +
            "XQ7Vf1+b8iUDulWPTV0N8WQ1IxVLFVkds5T39pyez1C6wVhQZ48ItCD3y6wsIG9w" +
            "tj8BMIy3Q88PnT3zK0koGsj+zrW5DtleHNbLPbU6rfQPDgCSC7EhFi501TwN22IW" +
            "q6NxkkdTVcGvL0Gz+PvjcM3mo0xFfh9Ma1CWQYnEdGILEINBhzOKgbEwWOxaBDKM" +
            "aLOPHd5lc/9nXmW8Sdh2nzMUZaF3lMktAgMBAAGjggF6MIIBdjAOBgNVHQ8BAf8E" +
            "BAMCAQYwDwYDVR0TAQH/BAUwAwEB/zAdBgNVHQ4EFgQUK9BpR5R2Cf70a40uQKb3" +
            "R01/CF4wHwYDVR0jBBgwFoAUK9BpR5R2Cf70a40uQKb3R01/CF4wggERBgNVHSAE" +
            "ggEIMIIBBDCCAQAGCSqGSIb3Y2QFATCB8jAqBggrBgEFBQcCARYeaHR0cHM6Ly93" +
            "d3cuYXBwbGUuY29tL2FwcGxlY2EvMIHDBggrBgEFBQcCAjCBthqBs1JlbGlhbmNl" +
            "IG9uIHRoaXMgY2VydGlmaWNhdGUgYnkgYW55IHBhcnR5IGFzc3VtZXMgYWNjZXB0" +
            "YW5jZSBvZiB0aGUgdGhlbiBhcHBsaWNhYmxlIHN0YW5kYXJkIHRlcm1zIGFuZCBj" +
            "b25kaXRpb25zIG9mIHVzZSwgY2VydGlmaWNhdGUgcG9saWN5IGFuZCBjZXJ0aWZp" +
            "Y2F0aW9uIHByYWN0aWNlIHN0YXRlbWVudHMuMA0GCSqGSIb3DQEBBQUAA4IBAQBc" +
            "NplMLXi37Yyb3PN3m/J20ncwT8EfhYOFG5k9RzfyqZtAjizUsZAS2L70c5vu0mQP" +
            "y3lPNNiiPvl4/2vIB+x9OYOLUyDTOMSxv5pPCmv/K/xZpwUJfBdAVhEedNO3iyM7" +
            "R6PVbyTi69G3cN8PReEnyvFteO3ntRcXqNx+IjXKJdXZD9Zr1KIkIxH3oayPc4Fg" +
            "xhtbCS+SsvhESPBgOJ4V9T0mZyCKM2r3DYLP3uujL/lTaltkwGMzd/c6ByxW69oP" +
            "IQ7aunMZT7XZNn/Bh1XZp5m5MkL72NVxnn6hUrcbvZNCJBIqxw8dtk2cXmPIS4AX" +
            "UKqK1drk/NAJBzewdXUh";

    // Apple Root CA - G2 (2014-04-30 to 2039-04-30)
    static final String SHA256_APPLE_ROOT_CA_G2 =
            "C2B9B042DD57830E7D117DAC55AC8AE19407D38E41D88F3215BC3A890444A050";
    private static final String APPLE_ROOT_CA_G2_DER_B64 =
            "MIIFkjCCA3qgAwIBAgIIAeDltYNno+AwDQYJKoZIhvcNAQEMBQAwZzEbMBkGA1UE" +
            "AwwSQXBwbGUgUm9vdCBDQSAtIEcyMSYwJAYDVQQLDB1BcHBsZSBDZXJ0aWZpY2F0" +
            "aW9uIEF1dGhvcml0eTETMBEGA1UECgwKQXBwbGUgSW5jLjELMAkGA1UEBhMCVVMw" +
            "HhcNMTQwNDMwMTgxMDA5WhcNMzkwNDMwMTgxMDA5WjBnMRswGQYDVQQDDBJBcHBs" +
            "ZSBSb290IENBIC0gRzIxJjAkBgNVBAsMHUFwcGxlIENlcnRpZmljYXRpb24gQXV0" +
            "aG9yaXR5MRMwEQYDVQQKDApBcHBsZSBJbmMuMQswCQYDVQQGEwJVUzCCAiIwDQYJ" +
            "KoZIhvcNAQEBBQADggIPADCCAgoCggIBANgREkhI2imKScUcx+xuM23+TfvgHN6s" +
            "XuI2pyT5f1BrTM65MFQn5bPW7SXmMLYFN14UIhHF6Kob0vuy0gmVOKTvKkmMXT5x" +
            "ZgM4+xb1hYjkWpIMBDLyyED7Ul+f9sDx47pFoFDVEovy3d6RhiPw9bZyLgHaC/Yu" +
            "OQhfGaFjQQscp5TBhsRTL3b2CtcM0YM/GlMZ81fVJ3/8E7j4ko380yhDPLVoACVd" +
            "J2LT3VXdRCCQgzWTxb+4Gftr49wIQuavbfqeQMpOhYV4SbHXw8EwOTKrfl+q04tv" +
            "ny0aIWhwZ7Oj8ZhBbZF8+NfbqOdfIRqMM78xdLe40fTgIvS/cjTf94FNcX1RoeKz" +
            "8NMoFnNvzcytN31O661A4T+B/fc9Cj6i8b0xlilZ3MIZgIxbdMYs0xBTJh0UT8TU" +
            "gWY8h2czJxQI6bR3hDRSj4n4aJgXv8O7qhOTH11UL6jHfPsNFL4VPSQ08prcdUFm" +
            "IrQB1guvkJ4M6mL4m1k8COKWNORj3rw31OsMiANDC1CvoDTdUE0V+1ok2Az6DGOe" +
            "HwOx4e7hqkP0ZmUoNwIx7wHHHtHMn23KVDpA287PT0aLSmWaasZobNfMmRtHsHLD" +
            "d4/E92GcdB/O/WuhwpyUgquUoue9G7q5cDmVF8Up8zlYNPXEpMZ7YLlmQ1A/bmH8" +
            "DvmGqmAMQ0uVAgMBAAGjQjBAMB0GA1UdDgQWBBTEmRNsGAPCe8CjoA1/coB6HHcm" +
            "jTAPBgNVHRMBAf8EBTADAQH/MA4GA1UdDwEB/wQEAwIBBjANBgkqhkiG9w0BAQwF" +
            "AAOCAgEAUabz4vS4PZO/Lc4Pu1vhVRROTtHlznldgX/+tvCHM/jvlOV+3Gp5pxy+" +
            "8JS3ptEwnMgNCnWefZKVfhidfsJxaXwU6s+DDuQUQp50DhDNqxq6EWGBeNjxtUVA" +
            "eKuowM77fWM3aPbn+6/Gw0vsHzYmE1SGlHKy6gLti23kDKaQwFd1z4xCfVzmMX3z" +
            "ybKSaUYOiPjjLUKyOKimGY3xn83uamW8GrAlvacp/fQ+onVJv57byfenHmOZ4VxG" +
            "/5IFjPoeIPmGlFYl5bRXOJ3riGQUIUkhOb9iZqmxospvPyFgxYnURTbImHy99v6Z" +
            "SYA7LNKmp4gDBDEZt7Y6YUX6yfIjyGNzv1aJMbDZfGKnexWoiIqrOEDCzBL/FePw" +
            "N983csvMmOa/orz6JopxVtfnJBtIRD6e/J/JzBrsQzwBvDR4yGn1xuZW7AYJNpDr" +
            "FEobXsmII9oDMJELuDY++ee1KG++P+w8j2Ud5cAeh6Squpj9kuNsJnfdBrRkBof0" +
            "Tta6SqoWqPQFZ2aWuuJVecMsXUmPgEkrihLHdoBR37q9ZV0+N0djMenl9MU/S60E" +
            "inpxLK8JQzcPqOMyT/RFtm2XNuyE9QoB6he7hY1Ck3DDUOUUi78/w0EP3SIEIwiK" +
            "um1xRKtzCTrJ+VKACd+66eYWyi4uTLLT3OUEVLLUNIAytbwPF+E=";

    // Apple Root CA - G3 (2014-04-30 to 2039-04-30)
    static final String SHA256_APPLE_ROOT_CA_G3 =
            "63343ABFB89A6A03EBB57E9B3F5FA7BE7C4F5C756F3017B3A8C488C3653E9179";
    private static final String APPLE_ROOT_CA_G3_DER_B64 =
            "MIICQzCCAcmgAwIBAgIILcX8iNLFS5UwCgYIKoZIzj0EAwMwZzEbMBkGA1UEAwwS" +
            "QXBwbGUgUm9vdCBDQSAtIEczMSYwJAYDVQQLDB1BcHBsZSBDZXJ0aWZpY2F0aW9u" +
            "IEF1dGhvcml0eTETMBEGA1UECgwKQXBwbGUgSW5jLjELMAkGA1UEBhMCVVMwHhcN" +
            "MTQwNDMwMTgxOTA2WhcNMzkwNDMwMTgxOTA2WjBnMRswGQYDVQQDDBJBcHBsZSBS" +
            "b290IENBIC0gRzMxJjAkBgNVBAsMHUFwcGxlIENlcnRpZmljYXRpb24gQXV0aG9y" +
            "aXR5MRMwEQYDVQQKDApBcHBsZSBJbmMuMQswCQYDVQQGEwJVUzB2MBAGByqGSM49" +
            "AgEGBSuBBAAiA2IABJjpLz1AcqTtkyJygRMc3RCV8cWjTnHcFBbZDuWmBSp3ZHtf" +
            "TjjTuxxEtX/1H7YyYl3J6YRbTzBPEVoA/VhYDKX1DyxNB0cTddqXl5dvMVztK517" +
            "IDvYuVTZXpmkOlEKMaNCMEAwHQYDVR0OBBYEFLuw3qFYM4iapIqZ3r6966/ayySr" +
            "MA8GA1UdEwEB/wQFMAMBAf8wDgYDVR0PAQH/BAQDAgEGMAoGCCqGSM49BAMDA2gA" +
            "MGUCMQCD6cHEFl4aXTQY2e3v9GwOAEZLuN+yRhHFD/3meoyhpmvOwgPUnPWTxnS4" +
            "at+qIxUCMG1mihDK1A3UT82NQz60imOlM27jbdoXt2QfyFMm+YhidDkLF1vLUagM" +
            "6BgD56KyKA==";

    private static final List<String> EXPECTED_FINGERPRINTS = List.of(
            SHA256_APPLE_ROOT_CA_G1,
            SHA256_APPLE_ROOT_CA_G2,
            SHA256_APPLE_ROOT_CA_G3);

    private static final String[][] BUNDLED_ROOT_SPECS = new String[][]{
            {APPLE_ROOT_CA_G1_DER_B64, SHA256_APPLE_ROOT_CA_G1},
            {APPLE_ROOT_CA_G2_DER_B64, SHA256_APPLE_ROOT_CA_G2},
            {APPLE_ROOT_CA_G3_DER_B64, SHA256_APPLE_ROOT_CA_G3}
    };

    private static final class TrustBundle {
        final List<X509Certificate> appleRoots;
        final X509TrustManager trustManager;
        final SSLSocketFactory sslSocketFactory;

        TrustBundle(
                List<X509Certificate> appleRoots,
                X509TrustManager trustManager,
                SSLSocketFactory sslSocketFactory) {
            this.appleRoots = appleRoots;
            this.trustManager = trustManager;
            this.sslSocketFactory = sslSocketFactory;
        }
    }

    private static final class Holder {
        static final TrustBundle INSTANCE = buildTrustBundle();
    }

    private AppleRootCaTrust() {
    }

    static SSLSocketFactory sslSocketFactory() {
        return Holder.INSTANCE.sslSocketFactory;
    }

    static X509TrustManager trustManager() {
        return Holder.INSTANCE.trustManager;
    }

    static OkHttpClient.Builder configureSsl(OkHttpClient.Builder builder) {
        Objects.requireNonNull(builder, "OkHttpClient.Builder is required");
        TrustBundle bundle = Holder.INSTANCE;
        // Leave OkHttp's strict default OkHostnameVerifier untouched.
        return builder.sslSocketFactory(bundle.sslSocketFactory, bundle.trustManager);
    }

    static List<X509Certificate> appleRootCertificates() {
        return Holder.INSTANCE.appleRoots;
    }

    static List<String> expectedFingerprints() {
        return EXPECTED_FINGERPRINTS;
    }

    static String sha256Hex(X509Certificate cert) {
        Objects.requireNonNull(cert, "X509Certificate is required");
        try {
            byte[] encoded = cert.getEncoded();
            byte[] digest = DurableFileIo.newSha256().digest(encoded);
            char[] hex = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                hex[i * 2] = UPPER_HEX[v >>> 4];
                hex[i * 2 + 1] = UPPER_HEX[v & 0x0F];
            }
            return new String(hex);
        } catch (CertificateEncodingException bad) {
            throw new IllegalStateException("Failed to encode X.509 certificate for SHA-256", bad);
        }
    }

    static X509Certificate decodeAndVerifyCert(String base64Der, String expectedSha256Hex) {
        if (base64Der == null || base64Der.isEmpty()
                || expectedSha256Hex == null || expectedSha256Hex.isEmpty()) {
            throw new IllegalStateException("Missing bundled Apple Root CA specification");
        }
        try {
            byte[] der = Base64.getDecoder().decode(base64Der);
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            Certificate parsed = factory.generateCertificate(new ByteArrayInputStream(der));
            if (!(parsed instanceof X509Certificate x509)) {
                throw new IllegalStateException("Bundled Apple Root CA is not an X509Certificate");
            }
            String actualFp = sha256Hex(x509);
            if (!expectedSha256Hex.equals(actualFp)) {
                throw new IllegalStateException("Bundled Apple Root CA SHA-256 fingerprint mismatch");
            }
            return x509;
        } catch (GeneralSecurityException | IllegalArgumentException bad) {
            throw new IllegalStateException("Failed to decode bundled Apple Root CA", bad);
        }
    }

    private static TrustBundle buildTrustBundle() {
        try {
            String tmfAlgorithm = TrustManagerFactory.getDefaultAlgorithm();
            TrustManagerFactory defaultTmf = TrustManagerFactory.getInstance(tmfAlgorithm);
            defaultTmf.init((KeyStore) null);
            X509TrustManager defaultTm = extractX509TrustManager(defaultTmf);
            if (defaultTm == null) {
                throw new IllegalStateException(
                        "Platform TrustManagerFactory returned no X509TrustManager");
            }
            X509Certificate[] systemIssuers = defaultTm.getAcceptedIssuers();
            if (systemIssuers == null || systemIssuers.length == 0) {
                throw new IllegalStateException(
                        "Platform X509TrustManager returned no accepted issuers");
            }

            KeyStore combinedKeyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            combinedKeyStore.load(null, null);

            LinkedHashSet<String> seenFingerprints = new LinkedHashSet<>();
            int sysIdx = 0;
            for (X509Certificate cert : systemIssuers) {
                if (cert == null) {
                    continue;
                }
                String fp = sha256Hex(cert);
                if (seenFingerprints.add(fp)) {
                    combinedKeyStore.setCertificateEntry("sys-" + (sysIdx++) + "-" + fp, cert);
                }
            }
            if (seenFingerprints.isEmpty()) {
                throw new IllegalStateException(
                        "Platform X509TrustManager returned no valid X509Certificates");
            }

            List<X509Certificate> appleRoots = new ArrayList<>(BUNDLED_ROOT_SPECS.length);
            for (int i = 0; i < BUNDLED_ROOT_SPECS.length; i++) {
                X509Certificate appleCert = decodeAndVerifyCert(
                        BUNDLED_ROOT_SPECS[i][0], BUNDLED_ROOT_SPECS[i][1]);
                appleRoots.add(appleCert);
                String fp = BUNDLED_ROOT_SPECS[i][1];
                if (seenFingerprints.add(fp)) {
                    combinedKeyStore.setCertificateEntry("apple-root-" + i + "-" + fp, appleCert);
                }
            }

            TrustManagerFactory combinedTmf = TrustManagerFactory.getInstance(tmfAlgorithm);
            combinedTmf.init(combinedKeyStore);
            X509TrustManager combinedTm = extractX509TrustManager(combinedTmf);
            if (combinedTm == null) {
                throw new IllegalStateException(
                        "Combined TrustManagerFactory returned no X509TrustManager");
            }

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{combinedTm}, null);
            return new TrustBundle(
                    Collections.unmodifiableList(appleRoots),
                    combinedTm,
                    sslContext.getSocketFactory());
        } catch (GeneralSecurityException | IOException failure) {
            throw new IllegalStateException(
                    "Failed to initialize unified Apple Root CA TLS trust store", failure);
        }
    }

    private static X509TrustManager extractX509TrustManager(TrustManagerFactory tmf) {
        TrustManager[] managers = tmf.getTrustManagers();
        if (managers == null) {
            return null;
        }
        for (TrustManager manager : managers) {
            if (manager instanceof X509TrustManager x509Tm) {
                return x509Tm;
            }
        }
        return null;
    }
}
