package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

/**
 * Comprehensive offline verification for Phase A2:
 * bounded XML/binary plist codec, binary-verified GSA SRP-6a + apptokens cryptography,
 * SSRF-hardened HTTP/URL bag/companion Anisette handling, HSA2 Trusted Device + SMS 2FA state
 * machine, post-2FA header harvesting, and AppleAccountVaultCodec.
 */
public final class AppleGsaPhaseA2Test {

    // -------------------------------------------------------------------------
    // 1. Bounded XML Plist Encoder & Unified Plist Decoder
    // -------------------------------------------------------------------------

    @Test
    public void xmlPlistEncodeDecodeRoundTripsAllTypesAndEscaping() throws Exception {
        LinkedHashMap<String, Object> nested = new LinkedHashMap<>();
        nested.put("special<&>\"'key", "val<&>\"' & emoji \uD83D\uDE80");
        nested.put("bytes", new byte[]{0x00, 0x01, (byte) 0xFE, (byte) 0xFF});
        nested.put("emptyBytes", new byte[0]);
        nested.put("flagTrue", Boolean.TRUE);
        nested.put("flagFalse", Boolean.FALSE);
        nested.put("intByte", Byte.valueOf((byte) 7));
        nested.put("intShort", Short.valueOf((short) -300));
        nested.put("intVal", Integer.valueOf(42));
        nested.put("longVal", Long.valueOf(-9_000_000_000_000L));
        nested.put("floatVal", Float.valueOf(1.5f));
        nested.put("doubleVal", Double.valueOf(-3.25d));
        nested.put("dateVal", new BoundedXmlPlistParser.PlistDate("2026-12-26T18:30:00Z"));
        nested.put("listVal", List.of("a", Long.valueOf(2L), Boolean.FALSE));
        nested.put("emptyDict", Map.of());
        nested.put("emptyList", List.of());

        byte[] xml = BoundedXmlPlistParser.encodeXmlPlist(nested, 64 * 1024, 16, 256);
        String xmlText = new String(xml, StandardCharsets.UTF_8);
        assertTrue(xmlText.contains("<date>2026-12-26T18:30:00Z</date>"));
        assertTrue(xmlText.contains("&lt;&amp;&gt;&quot;&apos;"));

        Object parsed = BoundedXmlPlistParser.parseXmlOrBinaryPlist(xml, 64 * 1024, 16, 256);
        assertTrue(parsed instanceof Map<?, ?>);
        Map<?, ?> root = (Map<?, ?>) parsed;
        assertEquals("val<&>\"' & emoji \uD83D\uDE80", root.get("special<&>\"'key"));
        assertArrayEquals(new byte[]{0x00, 0x01, (byte) 0xFE, (byte) 0xFF}, (byte[]) root.get("bytes"));
        assertArrayEquals(new byte[0], (byte[]) root.get("emptyBytes"));
        assertEquals(Boolean.TRUE, root.get("flagTrue"));
        assertEquals(Boolean.FALSE, root.get("flagFalse"));
        assertEquals(Long.valueOf(7L), root.get("intByte"));
        assertEquals(Long.valueOf(-300L), root.get("intShort"));
        assertEquals(Long.valueOf(42L), root.get("intVal"));
        assertEquals(Long.valueOf(-9_000_000_000_000L), root.get("longVal"));
        assertEquals(Double.valueOf(1.5d), root.get("floatVal"));
        assertEquals(Double.valueOf(-3.25d), root.get("doubleVal"));
        assertEquals("2026-12-26T18:30:00Z", root.get("dateVal"));
        assertEquals(List.of("a", Long.valueOf(2L), Boolean.FALSE), root.get("listVal"));
        BoundedXmlPlistParser.wipeDecodedGraph(parsed);
        assertArrayEquals(new byte[4], (byte[]) root.get("bytes"));
    }

    @Test
    public void xmlPlistRejectsInjectionControlCharsTrailingTokensAndBounds() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedXmlPlistParser.PlistDate("2026-01-01<script>"));
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedXmlPlistParser.PlistDate(""));

        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(Map.of("k", "bad\u0000char"), 4096, 8, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(Map.of("k", "bad\u0008char"), 4096, 8, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(Map.of("k", "\uD800"), 4096, 8, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(Map.of("k", Double.NaN), 4096, 8, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(Map.of("k", "abcdef"), 64, 8, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("a", Map.of("b", Map.of("c", "v"))), 4096, 2, 64));
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.encodeXmlPlist(
                        List.of("a", "b", "c"), 4096, 8, 3));

        byte[] trailingValid = ("<?xml version=\"1.0\"?><plist version=\"1.0\"><string>ok</string></plist>"
                + " <!-- trailing comment --> \n").getBytes(StandardCharsets.UTF_8);
        assertEquals("ok", BoundedXmlPlistParser.parseXmlPlist(trailingValid, 4096, 8, 64));

        byte[] trailingJunk = ("<?xml version=\"1.0\"?><plist version=\"1.0\"><string>ok</string></plist>"
                + "<extra/>").getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.parseXmlPlist(trailingJunk, 4096, 8, 64));
    }

    @Test
    public void parseXmlOrBinaryPlistAutoDispatchesAndHandlesDiamondDagInLinearTime() throws Exception {
        byte[] bplist = AppleBinaryPropertyList.encode(Map.of("k", Map.of("inner", "v")));
        Object ok = BoundedXmlPlistParser.parseXmlOrBinaryPlist(bplist, 4096, 2, 64);
        assertTrue(ok instanceof Map<?, ?>);
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlist(bplist, 4096, 1, 64));

        // Craft an adversarial 55-level diamond DAG bplist00:
        // node[0] = [node[1], node[1]], node[1] = [node[2], node[2]], ..., node[55] = <data 8B>.
        // Un-memoized traversal would visit 2^55 paths; memoized height & wipe must run in < 100ms!
        byte[] diamondBplist = buildDiamondDagBplist(55);
        long t0 = System.nanoTime();
        assertThrows(IOException.class,
                () -> BoundedXmlPlistParser.parseXmlOrBinaryPlist(diamondBplist, 64 * 1024, 16, 256));
        Object decodedHighLimit = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                diamondBplist, 64 * 1024, 60, 256);
        BoundedXmlPlistParser.wipeDecodedGraph(decodedHighLimit);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue("Diamond DAG depth check + wipe should run in linear time, took " + elapsedMs + "ms",
                elapsedMs < 2_000L);

        // Verify leaf byte[] was actually wiped.
        Object cur = decodedHighLimit;
        while (cur instanceof List<?> list) {
            cur = list.get(0);
        }
        assertTrue(cur instanceof byte[]);
        assertArrayEquals(new byte[8], (byte[]) cur);
    }

    // -------------------------------------------------------------------------
    // 2. Binary-Verified SRP-6a & apptokens Cryptography
    // -------------------------------------------------------------------------

    @Test
    public void srpConstantsMatchLibcorecryptoVerifiedDigests() {
        assertEquals("91b71d6b40d439954568d412e883de5186f9381e25aef36e7a4607722f7e15ca",
                DurableFileIo.toLowerHex(AppleGsaSrpClient.copyHashN()));
        assertEquals("330f13889983d473f51a237d8fc2816c9c8860a5aaa085304e9e7f362c64d956",
                DurableFileIo.toLowerHex(AppleGsaSrpClient.copyHashG()));
        assertEquals("a2b80ee3d957ede6b072f76f67415f3d1a7158bb8f0e765e34d87844031acc9c",
                DurableFileIo.toLowerHex(AppleGsaSrpClient.copyHashNXorHashG()));
        assertEquals("05b9e8ef059c6b32ea59fc1d322d37f04aa30bae5aa9003b8321e21ddb04e300",
                DurableFileIo.toLowerHex(pad32(AppleGsaSrpClient.multiplierK())));
    }

    @Test
    public void srpHandshakeSucceedsForS2kAndS2kFoIncludingLeadingZeroSharedSecret() throws Exception {
        byte[] salt = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        char[] user = "Alice.Test@Example.COM".toCharArray();
        char[] pass = "Tr0ub4dor&3!".toCharArray();
        byte[] sc = DurableFileIo.newSha256().digest("mock-leaf-cert".getBytes(StandardCharsets.US_ASCII));

        // Test both s2k (with real sc) and s2k_fo (with dch), plus find a deterministic vector
        // whose shared secret S has leading 0x00 byte (pad256(S)[0] == 0x00).
        verifyFullSrpVector(user, pass, AppleGsaSrpClient.PROTOCOL_S2K, salt, 1000, false, false, sc, 17);
        verifyFullSrpVector(user, pass, AppleGsaSrpClient.PROTOCOL_S2K_FO, new byte[]{0x42}, 1, true, true, null, 29);

        // Search deterministically for a small private key b where S has leading 0x00 byte in 256B.
        byte[] clientPrivateA = new byte[32];
        Arrays.fill(clientPrivateA, (byte) 0x3A);
        BigInteger a = new BigInteger(1, clientPrivateA);
        BigInteger bigA = AppleGsaSrpClient.G.modPow(a, AppleGsaSrpClient.N);
        byte[] derived = AppleGsaSrpClient.derivePasswordKey(pass, AppleGsaSrpClient.PROTOCOL_S2K, salt, 1000, false);
        BigInteger x = computeExpectedX(salt, derived);
        BigInteger v = AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N);
        int chosenB = -1;
        for (int candidate = 1; candidate < 5000; candidate++) {
            BigInteger b = BigInteger.valueOf(candidate);
            BigInteger bigB = AppleGsaSrpClient.multiplierK().multiply(v)
                    .add(AppleGsaSrpClient.G.modPow(b, AppleGsaSrpClient.N))
                    .mod(AppleGsaSrpClient.N);
            byte[] padA = AppleGsaSrpClient.pad256(bigA);
            byte[] padB = AppleGsaSrpClient.pad256(bigB);
            MessageDigest mdU = DurableFileIo.newSha256();
            mdU.update(padA);
            mdU.update(padB);
            BigInteger u = new BigInteger(1, mdU.digest());
            BigInteger s = bigA.multiply(v.modPow(u, AppleGsaSrpClient.N)).mod(AppleGsaSrpClient.N)
                    .modPow(b, AppleGsaSrpClient.N);
            if (AppleGsaSrpClient.pad256(s)[0] == 0) {
                chosenB = candidate;
                break;
            }
        }
        assertTrue("Expected to find deterministic vector with leading zero byte in S", chosenB > 0);
        verifyFullSrpVector(user, pass, AppleGsaSrpClient.PROTOCOL_S2K, salt, 1000, false, false, sc, chosenB);
    }

    @Test
    public void srpSaslPrepAndEdgeCasesEnforceExactRules() throws Exception {
        // Without "p": username ASCII lowercased; password raw.
        assertEquals("user@example.com",
                new String(AppleGsaSrpClient.normalizeUsername("User@Example.COM".toCharArray(), false),
                        StandardCharsets.UTF_8));
        assertEquals("PassWord",
                new String(AppleGsaSrpClient.normalizePassword("PassWord".toCharArray(), false),
                        StandardCharsets.UTF_8));

        // With "p": BOTH username and password run RFC 4013 SASLprep WITHOUT ASCII lowercasing.
        assertEquals("User@Example.COM",
                new String(AppleGsaSrpClient.normalizeUsername("User@Example.COM".toCharArray(), true),
                        StandardCharsets.UTF_8));
        // RFC 4013 §2.1 & Apple libicucore USPREP_RFC4013_SASLPREP parity:
        // U+200B (in both C.1.2 and B.1) maps to ASCII space ' ' (0x20),
        // while Table B.1-only characters (soft hyphen U+00AD, ZWJ U+200D) map to nothing ("").
        // C.1.2 (NBSP U+00A0, IDEOGRAPHIC SPACE U+3000) -> ' '; NFKC maps U+FB01 ('ﬁ') -> "fi".
        assertEquals("A B",
                new String(AppleGsaSrpClient.normalizePassword("A\u200BB".toCharArray(), true),
                        StandardCharsets.UTF_8));
        assertEquals("A B",
                new String(AppleGsaSrpClient.normalizeUsername("A\u200BB".toCharArray(), true),
                        StandardCharsets.UTF_8));
        assertEquals("AB",
                new String(AppleGsaSrpClient.normalizePassword("A\u00AD\u200DB".toCharArray(), true),
                        StandardCharsets.UTF_8));
        char[] rawSasl = "A\u00AD\u200D\u200B\u00A0\uFB01\u3000B".toCharArray();
        assertEquals("A  fi B",
                new String(AppleGsaSrpClient.normalizePassword(rawSasl, true), StandardCharsets.UTF_8));
        assertEquals("A  fi B",
                new String(AppleGsaSrpClient.normalizeUsername(rawSasl, true), StandardCharsets.UTF_8));

        // Prohibited code points & invalid bidi rejected.
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.normalizePassword("abc\u0007def".toCharArray(), true));
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.normalizePassword("abc\u007F".toCharArray(), true));
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.normalizePassword("abc\uE000".toCharArray(), true));
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.normalizePassword("\u0627a\u0628".toCharArray(), true)); // RandAL + L mix

        // s2k floors & iteration ceiling.
        byte[] salt8 = new byte[8];
        byte[] salt7 = new byte[7];
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.derivePasswordKey("p".toCharArray(), "s2k", salt8, 998, false));
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.derivePasswordKey("p".toCharArray(), "s2k", salt7, 1000, false));
        assertThrows(IllegalArgumentException.class,
                () -> AppleGsaSrpClient.derivePasswordKey("p".toCharArray(), "s2k", salt8, 500_001, false));
        // s2k_fo allows iterations=1, salt=1 byte.
        assertEquals(32, AppleGsaSrpClient.derivePasswordKey(
                "p".toCharArray(), "s2k_fo", new byte[]{1}, 1, false).length);

        // B % N == 0 and short B rejected; S == 0 rejected.
        try (AppleGsaSrpClient.SrpExchange ex = AppleGsaSrpClient.SrpExchange.start(new SecureRandom())) {
            assertThrows(GeneralSecurityException.class, () -> ex.processChallenge(
                    "u".toCharArray(), "p".toCharArray(), "s2k", salt8, 1000, false, AppleGsaSrpClient.pad256(AppleGsaSrpClient.N)));
            assertTrue("SrpExchange must destroy itself on failure", ex.isDestroyed());
        }
        try (AppleGsaSrpClient.SrpExchange ex = AppleGsaSrpClient.SrpExchange.start(new SecureRandom())) {
            assertThrows(GeneralSecurityException.class, () -> ex.processChallenge(
                    "u".toCharArray(), "p".toCharArray(), "s2k", salt8, 1000, false, new byte[31]));
            assertTrue("SrpExchange must destroy itself on short B", ex.isDestroyed());
        }
        try (AppleGsaSrpClient.SrpExchange ex = AppleGsaSrpClient.SrpExchange.start(new SecureRandom())) {
            byte[] derived = AppleGsaSrpClient.derivePasswordKey("p".toCharArray(), "s2k", salt8, 1000, false);
            BigInteger x = computeExpectedX(salt8, derived);
            BigInteger kv = AppleGsaSrpClient.multiplierK()
                    .multiply(AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N))
                    .mod(AppleGsaSrpClient.N);
            // B = k*v mod N forces base = B - k*v = 0 => S = 0.
            assertThrows(GeneralSecurityException.class, () -> ex.processChallenge(
                    "u".toCharArray(), "p".toCharArray(), "s2k", salt8, 1000, false, AppleGsaSrpClient.pad256(kv)));
            assertTrue("SrpExchange must destroy itself when S == 0", ex.isDestroyed());
        }
    }

    @Test
    public void srpTamperOnM2NpOrSpdRejectsAndImmediatelyDestroysExchange() throws Exception {
        byte[] salt = new byte[]{9, 8, 7, 6, 5, 4, 3, 2};
        byte[] sc = DurableFileIo.newSha256().digest("leaf-cert-1".getBytes(StandardCharsets.US_ASCII));
        char[] user = "bob@example.com".toCharArray();
        char[] pass = "correct-horse".toCharArray();

        for (int tamperCase = 0; tamperCase < 5; tamperCase++) {
            byte[] clientPriv = new byte[32];
            Arrays.fill(clientPriv, (byte) 0x55);
            try (AppleGsaSrpClient.SrpExchange ex =
                         AppleGsaSrpClient.SrpExchange.startWithPrivateKeyForTest(clientPriv)) {
                SyntheticSrpServer server = new SyntheticSrpServer(
                        user, pass, "s2k", salt, 1000, false, BigInteger.valueOf(12345));
                byte[] m1 = ex.processChallenge(user, pass, "s2k", salt, 1000, false, server.publicB());
                assertFalse(ex.toString().contains("correct-horse"));
                assertFalse(ex.toString().contains(DurableFileIo.toLowerHex(m1)));
                byte[] spdPlain = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("adsid", "001234-5678", "GsIdmsToken", "tok-1"), 4096, 8, 64);
                boolean dch = (tamperCase == 4);
                byte[] scArg = dch ? null : sc;
                SyntheticSrpServer.CompleteResult res = server.complete(
                        ex.publicKeyA2k(), m1, spdPlain, List.of("s2k", "s2k_fo"), dch, scArg);

                byte[] m2 = res.m2.clone();
                byte[] np = res.np.clone();
                byte[] spd = res.spd.clone();
                if (tamperCase == 0) {
                    m2[0] ^= 1;
                } else if (tamperCase == 1 || tamperCase == 4) {
                    np[31] ^= 1;
                } else if (tamperCase == 2) {
                    spd[spd.length - 1] ^= 1; // also causes np mismatch; test direct bad padding in case 3
                } else {
                    // Valid np over tampered spd ciphertext with broken PKCS5 padding.
                    spd[spd.length - 1] ^= 1;
                    np = AppleGsaSrpClient.computeNegotiationProofForTest(
                            server.sessionKeyK, List.of("s2k", "s2k_fo"), false, "s2k", spd, sc);
                }

                final byte[] fM2 = m2;
                final byte[] fNp = np;
                final byte[] fSpd = spd;
                assertThrows(GeneralSecurityException.class, () -> ex.verifyServerAndDecryptSpd(
                        fM2, fNp, fSpd, List.of("s2k", "s2k_fo"), dch, "s2k", scArg));
                assertTrue("Exchange must destroy keys immediately on failure case " + tamperCase,
                        ex.isDestroyed());
            }
        }
    }

    @Test
    public void appTokensChecksumAndDirectSkAesGcm16ByteIvRoundTripAndTamperChecks() throws Exception {
        byte[] sk = new byte[32];
        for (int i = 0; i < 32; i++) {
            sk[i] = (byte) (0xA0 + i);
        }
        // Checksum must lowercase ASCII adsid while preserving app ID case.
        byte[] checksumUpper = AppleGsaSrpClient.computeAppTokensChecksum(
                sk, "001234-ABCD-EF01".getBytes(StandardCharsets.UTF_8),
                List.of("com.apple.gs.pb.auth", "com.apple.gs.IDMS.Test"));
        byte[] checksumLower = AppleGsaSrpClient.computeAppTokensChecksum(
                sk, "001234-abcd-ef01".getBytes(StandardCharsets.UTF_8),
                List.of("com.apple.gs.pb.auth", "com.apple.gs.IDMS.Test"));
        assertArrayEquals(checksumLower, checksumUpper);

        byte[] checksumDifferentAppCase = AppleGsaSrpClient.computeAppTokensChecksum(
                sk, "001234-abcd-ef01".getBytes(StandardCharsets.UTF_8),
                List.of("com.apple.gs.pb.auth", "com.apple.gs.idms.test"));
        assertFalse(Arrays.equals(checksumLower, checksumDifferentAppCase));

        // 16-byte IV AES-256-GCM using sk directly + "XYZ" header/AAD.
        byte[] iv16 = new byte[16];
        for (int i = 0; i < 16; i++) {
            iv16[i] = (byte) (i + 1);
        }
        byte[] plain = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("t", Map.of("com.apple.gs.pb.auth", Map.of("token", "pb-secret-token"))),
                4096, 8, 64);
        byte[] et = AppleGsaSrpClient.encryptAppTokensEtForTest(sk, iv16, plain);
        assertEquals('X', et[0]);
        assertEquals('Y', et[1]);
        assertEquals('Z', et[2]);
        assertArrayEquals(plain, AppleGsaSrpClient.decryptAppTokensEt(sk, et));

        byte[] badMagic = et.clone();
        badMagic[0] = 'A';
        assertThrows(GeneralSecurityException.class, () -> AppleGsaSrpClient.decryptAppTokensEt(sk, badMagic));

        byte[] badCt = et.clone();
        badCt[20] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> AppleGsaSrpClient.decryptAppTokensEt(sk, badCt));

        byte[] badTag = et.clone();
        badTag[badTag.length - 1] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> AppleGsaSrpClient.decryptAppTokensEt(sk, badTag));

        byte[] wrongSk = sk.clone();
        wrongSk[0] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> AppleGsaSrpClient.decryptAppTokensEt(wrongSk, et));
    }

    // -------------------------------------------------------------------------
    // 3. HTTP SSRF Policy, Companion Anisette JSON & URL Bag
    // -------------------------------------------------------------------------

    @Test
    public void hostAllowlistAndCompanionAnisetteValidationBlockSsrf() throws Exception {
        assertTrue(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://gsa.apple.com/grandslam/GsService2")));
        assertTrue(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://idmsa.apple.com/auth")));
        assertTrue(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://gsas.apple.com/x")));
        assertTrue(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://setup.icloud.com/setup")));
        assertTrue(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://p42-gsa.apple.com:443/v2")));

        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("http://gsa.apple.com/x")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://user@gsa.apple.com/x")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://gsa.apple.com:8443/x")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://gsa.apple.com/x#frag")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://evil.com/gsa")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://apple.com.evil.com/gsa")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://127.0.0.1/gsa")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://10.0.0.1/gsa")));
        assertFalse(AppleGsaHttpClient.isAllowedAppleHttpsUri(URI.create("https://100.64.0.1/gsa")));

        assertTrue(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("https://anisette.example.org/v1")));
        assertTrue(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("https://anisette.example.org:8443/v1")));
        assertFalse(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("http://anisette.example.org/v1")));
        assertFalse(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("https://127.0.0.1/v1")));
        assertFalse(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("https://192.168.1.5/v1")));
        assertFalse(AppleGsaHttpClient.isAllowedCompanionAnisetteUri(URI.create("https://localhost/v1")));

        // Companion Anisette JSON with UTF-8 BOM + unsigned 64-bit string RINFO.
        byte[] bomJson = concat(
                new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                ("{\"X-Apple-I-MD\":\"otp-val\",\"X-Apple-I-MD-M\":\"mid-val\","
                        + "\"X-Apple-I-MD-RINFO\":\"18446744073709551615\","
                        + "\"X-Apple-I-MD-LU\":\"ABCDEF\"}").getBytes(StandardCharsets.UTF_8));
        try (AppleGsaHttpClient.CompanionAnisetteSnapshot snap =
                     AppleGsaHttpClient.parseCompanionAnisetteJson(bomJson)) {
            assertEquals("18446744073709551615", snap.anisetteData().routingInfoUnsignedString());
            assertEquals("otp-val", new String(snap.anisetteData().oneTimePasswordUtf8(), StandardCharsets.UTF_8));
            assertEquals("mid-val", new String(snap.anisetteData().machineIdUtf8(), StandardCharsets.UTF_8));
            assertFalse(snap.toString().contains("otp-val"));
            assertFalse(snap.toString().contains("mid-val"));
        }

        // Exact integer <= 2^53 numeric RINFO accepted.
        byte[] numJson = ("{\"X-Apple-I-MD\":\"o\",\"X-Apple-I-MD-M\":\"m\","
                + "\"X-Apple-I-MD-RINFO\":17106176}").getBytes(StandardCharsets.UTF_8);
        try (AppleGsaHttpClient.CompanionAnisetteSnapshot snap =
                     AppleGsaHttpClient.parseCompanionAnisetteJson(numJson)) {
            assertEquals(17106176L, snap.anisetteData().routingInfo());
        }

        // Imprecise numeric RINFO > 2^53 rejected cleanly as IOException.
        byte[] impreciseJson = ("{\"X-Apple-I-MD\":\"o\",\"X-Apple-I-MD-M\":\"m\","
                + "\"X-Apple-I-MD-RINFO\":9007199254740996}").getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> AppleGsaHttpClient.parseCompanionAnisetteJson(impreciseJson));
        assertThrows(IOException.class,
                () -> AppleGsaHttpClient.decodeJsonBounded("{bad".getBytes(StandardCharsets.UTF_8), 1024, 32));
        // BOM-only and oversized BOM-prefixed payloads rejected before allocation/parsing.
        assertThrows(IOException.class,
                () -> AppleGsaHttpClient.decodeJsonBounded(
                        new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, 16, 32));
        byte[] oversizedBom = concat(
                new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                "{\"a\":\"12345678901234567890\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class,
                () -> AppleGsaHttpClient.decodeJsonBounded(oversizedBom, 16, 32));
    }

    @Test
    public void urlBagParsesV2AndV1FormatsAndBlocksNonAppleUrls() throws Exception {
        // v2 dict format
        byte[] v2 = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("urls", Map.of(
                        "gsService", Map.of("url", "https://gsa.apple.com/grandslam/GsService2"),
                        "validateCode", Map.of("url", "https://gsa.apple.com/grandslam/GsService2/validate"),
                        "secondaryAuth", Map.of("url", "https://gsa.apple.com/auth"),
                        "harmlessOther", Map.of("url", "https://evil.example/ignored"))),
                8192, 8, 64);
        AppleGsaHttpClient.UrlBag bagV2 = AppleGsaHttpClient.parseUrlBag(v2);
        assertEquals(URI.create("https://gsa.apple.com/grandslam/GsService2"), bagV2.gsServiceUrl());
        assertEquals(URI.create("https://gsa.apple.com/grandslam/GsService2/validate"), bagV2.validateCodeUrl());
        assertNull(bagV2.resolveKey("harmlessOther"));
        assertTrue(bagV2.wasKeyRejected("harmlessOther"));

        // v1 string format: trustedDevicesUrl() MUST resolve "trustedDeviceSecondaryAuth"
        // and ignore "trustedDevices" (which in Apple's real bag points to the account-management page).
        byte[] v1 = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("urls", Map.of(
                        "gsService", "https://gsas.apple.com/grandslam/GsService2",
                        "trustedDeviceSecondaryAuth", "https://gsas.apple.com/auth/verify/trusteddevice",
                        "trustedDevices", "https://gsa.apple.com/appleid/account/manage/security/devices")),
                8192, 8, 64);
        AppleGsaHttpClient.UrlBag bagV1 = AppleGsaHttpClient.parseUrlBag(v1);
        assertEquals(URI.create("https://gsas.apple.com/grandslam/GsService2"), bagV1.gsServiceUrl());
        assertEquals(URI.create("https://gsas.apple.com/auth/verify/trusteddevice"), bagV1.trustedDevicesUrl());

        // Bag containing only "trustedDevices" (no "trustedDeviceSecondaryAuth") falls back to default,
        // never returning the "trustedDevices" management URL.
        byte[] onlyTrustedDevices = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("urls", Map.of(
                        "trustedDevices", "https://gsa.apple.com/appleid/account/manage/security/devices")),
                8192, 8, 64);
        AppleGsaHttpClient.UrlBag bagOnlyLegacy = AppleGsaHttpClient.parseUrlBag(onlyTrustedDevices);
        assertEquals(AppleGsaHttpClient.DEFAULT_TRUSTED_DEVICES_URI, bagOnlyLegacy.trustedDevicesUrl());

        // Poisoned critical GSA keys must throw IOException (fail closed).
        byte[] poisoned = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("urls", Map.of("gsService", Map.of("url", "https://evil.com/grandslam/GsService2"))),
                8192, 8, 64);
        assertThrows(IOException.class, () -> AppleGsaHttpClient.parseUrlBag(poisoned));
        byte[] poisonedSecondary = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("urls", Map.of("trustedDeviceSecondaryAuth",
                        Map.of("url", "https://evil.com/auth/verify/trusteddevice"))),
                8192, 8, 64);
        assertThrows(IOException.class, () -> AppleGsaHttpClient.parseUrlBag(poisonedSecondary));
    }

    // -------------------------------------------------------------------------
    // 4. End-to-End Mock GSA + HSA2 2FA (Trusted Device, SMS, apptokens, Retries)
    // -------------------------------------------------------------------------

    @Test
    public void watchDirectTrustedDevice2faAndAppTokensFlowMatchesBinaryVerifiedSpec() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-v1".getBytes(StandardCharsets.US_ASCII));
        byte[] localDeviceUuid = "11111111-2222-3333-4444-555555555555".getBytes(StandardCharsets.UTF_8);
        String expectedMdLuUpper = computeUpperSha256Hex(localDeviceUuid);
        byte[] sk = new byte[32];
        for (int i = 0; i < 32; i++) sk[i] = (byte) (0x20 + i);

        WatchAccountsInfoCodec.WatchAkDevice watchDevice = new WatchAccountsInfoCodec.WatchAkDevice(
                "WATCH-UDID-9999".getBytes(StandardCharsets.UTF_8),
                null,
                "<Watch7,5> <watchOS;26.2;23S620> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, "en_US", null, null, null, Long.valueOf(1L));

        MockGsaBackend backend = new MockGsaBackend(
                "alice@example.com".toCharArray(),
                "S3cretPass!".toCharArray(),
                leafCertHash,
                sk,
                "neg1-string-cookie",
                "spd-string-cookie",
                true,
                true,
                "idms-blob-from-spd");

        AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "WATCH-MID".getBytes(StandardCharsets.UTF_8),
                        "WATCH-OTP".getBytes(StandardCharsets.UTF_8),
                        17106176L),
                null,
                watchDevice,
                localDeviceUuid,
                null,
                "en_US",
                "UTC",
                false,
                () -> 1_760_000_000_000L,
                new SecureRandom(),
                backend);

        try (AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            AppleGsaAuthSession.AuthOutcome outcome = session.beginSignIn(
                    "alice@example.com".toCharArray(), "S3cretPass!".toCharArray());
            assertTrue(outcome instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            assertEquals("secondaryAuth", ((AppleGsaAuthSession.AuthOutcome.TwoFactorRequired) outcome).secondaryActionBagKey());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // Verify binary-verified headers & cpd sent on Neg1/Neg2.
            assertEquals(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT,
                    backend.lastInitHeaders.get("User-Agent").get(0));
            assertFalse("cpd must NOT contain User-Agent", backend.lastInitCpd.containsKey("User-Agent"));
            assertEquals("en_US", backend.lastInitHeaders.get("X-Apple-I-Locale").get(0));
            assertNull(backend.lastInitHeaders.get("X-Apple-Locale"));
            assertEquals(expectedMdLuUpper, backend.lastInitHeaders.get("X-Apple-I-MD-LU").get(0));
            assertEquals("WATCH-OTP", backend.lastInitHeaders.get("X-Apple-I-Proxied-MD").get(0));
            assertEquals("WATCH-MID", backend.lastInitHeaders.get("X-Apple-I-Proxied-MD-M").get(0));
            assertEquals("17106176", backend.lastInitHeaders.get("X-Apple-I-Proxied-MD-RINFO").get(0));
            assertEquals("<Watch7,5> <watchOS;26.2;23S620> <com.apple.AuthKit/1>",
                    backend.lastInitHeaders.get("X-MMe-Proxied-Client-Info").get(0));
            assertEquals("WATCH-UDID-9999", backend.lastInitHeaders.get("X-Mme-Proxied-Device-Id").get(0));
            assertEquals("true", backend.lastInitHeaders.get("X-Apple-I-Proxied-ICSCREC").get(0));
            assertEquals("true", backend.lastInitHeaders.get("X-Apple-I-Proxied-PRK-Gen").get(0));
            assertFalse("cpd must NOT contain app key", backend.lastInitCpd.containsKey("app"));
            assertEquals(Boolean.TRUE, backend.lastInitCpd.get("X-Apple-I-Proxied-ICSCREC"));
            assertEquals(Boolean.TRUE, backend.lastInitCpd.get("X-Apple-I-Proxied-PRK-Gen"));

            // Neg1 <string> cookie "c" echoed as <string> in Neg2, and sc matches leaf cert hash.
            assertEquals("neg1-string-cookie", backend.lastCompleteCookie);
            assertTrue(backend.lastCompleteCookie instanceof String);
            assertArrayEquals(leafCertHash, backend.lastCompleteSc);

            // Trigger trusted-device challenge & verify continuation header echo.
            List<AppleGsaAuthSession.TrustedPhoneNumber> phones = session.triggerTrustedDeviceChallenge();
            assertEquals(2, phones.size());
            assertEquals(1, phones.get(0).id());
            assertEquals(2, phones.get(1).id());

            // Malformed code rejected locally without hitting network.
            int callsBeforeBad = backend.totalCalls.get();
            assertThrows(IllegalArgumentException.class,
                    () -> session.submitTrustedDeviceCode("12345".toCharArray()));
            assertEquals(callsBeforeBad, backend.totalCalls.get());

            // Wrong 6-digit code (-21669) stays AWAITING_SECOND_FACTOR.
            AppleGsaAuthSession.AuthException badCode = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("000000".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, badCode.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // Valid 6-digit code with idmsdata uses POST + echoes X-Apple-I-Cont* and harvests ALL tokens
            // directly from HTTP response headers WITHOUT re-running SRP complete!
            int completeCallsBefore2fa = backend.completeCalls.get();
            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertEquals("POST", backend.lastValidateMethod);
            assertEquals("*/*", backend.lastValidateHeaders.get("Accept").get(0));
            assertEquals(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT,
                    backend.lastValidateHeaders.get("User-Agent").get(0));
            assertEquals("cont-token-alpha", backend.lastValidateHeaders.get("X-Apple-I-Cont-Token").get(0));
            assertEquals("idms-blob-from-spd", backend.lastValidateIdmsData);
            assertEquals(completeCallsBefore2fa, backend.completeCalls.get());
            assertTrue(authed.status().signedIn());
            assertTrue(authed.status().hasPet());
            assertTrue(authed.status().hasPlt());
            assertTrue(authed.status().hasIdmsData());
            assertTrue(session.lastMasterTokenUpgraded());
            assertTrue(session.sessionCookieIsBinary());
            assertEquals("hsa2", authed.status().authType());

            // Mint com.apple.gs.pb.auth via o="apptokens" using upgraded binary cookie from X-Apple-Encrypted-Session-Key.
            AppleAccountVaultCodec.SanitizedStatus afterAppTokens =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(afterAppTokens.hasPassbookAuth());
            assertTrue(backend.lastAppTokensCookie instanceof byte[]);
            assertArrayEquals("enc-sk-bytes".getBytes(StandardCharsets.UTF_8), (byte[]) backend.lastAppTokensCookie);

            // Export vault record and verify all harvested secrets + redaction.
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertFalse(rec.sessionCookieIsString());
                assertArrayEquals("enc-sk-bytes".getBytes(StandardCharsets.UTF_8), rec.sessionCookieC());
                assertEquals("gs-master-upgraded", new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
                assertEquals("pet-secret-val", new String(rec.petTokenUtf8(), StandardCharsets.UTF_8));
                assertEquals("hb-secret-val", new String(rec.hbTokenUtf8(), StandardCharsets.UTF_8));
                assertEquals("sl-secret-val", new String(rec.shortLivedTokenUtf8(), StandardCharsets.UTF_8));
                assertEquals("ck-secret-val", new String(rec.continuationKeyUtf8(), StandardCharsets.UTF_8));
                assertEquals("prk-secret-val", new String(rec.passwordResetKeyUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(sk, rec.sessionKeySk());
                try (AppleAccountVaultCodec.TokenEntry plt = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_PLT);
                     AppleAccountVaultCodec.TokenEntry idms = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA);
                     AppleAccountVaultCodec.TokenEntry pb = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)) {
                    assertEquals("plt-secret-val", new String(plt.valueUtf8(), StandardCharsets.UTF_8));
                    assertEquals("idmsdata-secret-val", new String(idms.valueUtf8(), StandardCharsets.UTF_8));
                    assertEquals("pb-auth-secret", new String(pb.valueUtf8(), StandardCharsets.UTF_8));
                }

                // Redaction checks: zero secrets or PII in toString().
                String sessionStr = session.toString();
                String recStr = rec.toString();
                String statusStr = afterAppTokens.toString();
                for (String s : List.of(sessionStr, recStr, statusStr)) {
                    assertFalse(s.contains("alice@example.com"));
                    assertFalse(s.contains("pet-secret-val"));
                    assertFalse(s.contains("plt-secret-val"));
                    assertFalse(s.contains("pb-auth-secret"));
                    assertFalse(s.contains("001234-ABCD"));
                }
            }

            // Test -22411 master token expired on apptokens.
            backend.nextAppTokensError = -22411L;
            AppleGsaAuthSession.AuthException expired = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.fetchAppTokens(List.of("com.apple.gs.pb.auth")));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_MASTER_TOKEN, expired.errorCode());
        } finally {
            watchDevice.destroy();
        }
    }

    @Test
    public void trustedDeviceWithoutIdmsDataUsesGetAndBinaryCookiesPreserveByteArrayType() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-v2".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x77);
        byte[] neg1BinaryCookie = new byte[]{0x10, 0x20, 0x30, 0x40};
        byte[] spdBinaryCookie = new byte[]{(byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD};

        MockGsaBackend backend = new MockGsaBackend(
                "bob@example.com".toCharArray(),
                "Pass1234!".toCharArray(),
                leafCertHash,
                sk,
                neg1BinaryCookie,
                spdBinaryCookie,
                true,
                false,
                null);

        AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        1L),
                null,
                null,
                "DEVICE-UUID-2".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> 1_760_000_000_000L, new SecureRandom(), backend);

        try (AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            session.beginSignIn("bob@example.com".toCharArray(), "Pass1234!".toCharArray());
            assertTrue(backend.lastCompleteCookie instanceof byte[]);
            assertArrayEquals(neg1BinaryCookie, (byte[]) backend.lastCompleteCookie);

            session.submitTrustedDeviceCode("654321".toCharArray());
            assertEquals("GET", backend.lastValidateMethod);

            session.fetchAppTokens(List.of("com.apple.gs.pb.auth"));
            assertTrue(backend.lastAppTokensCookie instanceof byte[]);
            assertArrayEquals("enc-sk-bytes".getBytes(StandardCharsets.UTF_8),
                    (byte[]) backend.lastAppTokensCookie);

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertFalse(rec.sessionCookieIsString());
                assertArrayEquals("enc-sk-bytes".getBytes(StandardCharsets.UTF_8), rec.sessionCookieC());
                // Verify comma-space (", ") X-Apple-GS-Token splitting harvested both tokens.
                try (AppleAccountVaultCodec.TokenEntry plt = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_PLT);
                     AppleAccountVaultCodec.TokenEntry idms = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA)) {
                    assertNotNull(plt);
                    assertNotNull(idms);
                    assertEquals("plt-secret-val", new String(plt.valueUtf8(), StandardCharsets.UTF_8));
                    assertEquals("idmsdata-secret-val", new String(idms.valueUtf8(), StandardCharsets.UTF_8));
                }
            }

            session.destroy();
            assertEquals(AppleGsaAuthSession.State.CLOSED, session.state());
            assertFalse(session.sanitizedStatus().signedIn());
        }

        // Direct non-2FA sign-in preserves both binary and String spd["c"] cookie types verbatim.
        MockGsaBackend directBinaryBackend = new MockGsaBackend(
                "bob@example.com".toCharArray(),
                "Pass1234!".toCharArray(),
                leafCertHash,
                sk,
                neg1BinaryCookie,
                spdBinaryCookie,
                false,
                false,
                null);
        try (AppleGsaAuthSession directBinarySession = newSession(directBinaryBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out =
                    directBinarySession.beginSignIn("bob@example.com".toCharArray(), "Pass1234!".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            assertFalse(directBinarySession.lastMasterTokenUpgraded());
            assertTrue(directBinarySession.sessionCookieIsBinary());
            directBinarySession.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(directBinaryBackend.lastAppTokensCookie instanceof byte[]);
            assertArrayEquals(spdBinaryCookie, (byte[]) directBinaryBackend.lastAppTokensCookie);
            try (AppleAccountVaultCodec.VaultRecord rec = directBinarySession.exportVaultRecord(null)) {
                assertFalse(rec.sessionCookieIsString());
                assertArrayEquals(spdBinaryCookie, rec.sessionCookieC());
            }
        }

        MockGsaBackend directStringBackend = new MockGsaBackend(
                "bob@example.com".toCharArray(),
                "Pass1234!".toCharArray(),
                leafCertHash,
                sk,
                "neg1-str-cookie",
                "spd-string-cookie",
                false,
                false,
                null);
        try (AppleGsaAuthSession directStringSession = newSession(directStringBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out =
                    directStringSession.beginSignIn("bob@example.com".toCharArray(), "Pass1234!".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            assertFalse(directStringSession.lastMasterTokenUpgraded());
            assertFalse(directStringSession.sessionCookieIsBinary());
            directStringSession.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(directStringBackend.lastAppTokensCookie instanceof String);
            assertEquals("spd-string-cookie", directStringBackend.lastAppTokensCookie);
            try (AppleAccountVaultCodec.VaultRecord rec = directStringSession.exportVaultRecord(null)) {
                assertTrue(rec.sessionCookieIsString());
                assertArrayEquals("spd-string-cookie".getBytes(StandardCharsets.UTF_8), rec.sessionCookieC());
            }
        }
    }

    @Test
    public void companionProxiedSms2faHandlesStringAndNumberServiceErrorCodes() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-sms".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x33);

        WatchAccountsInfoCodec.WatchAkDevice watchDevice = new WatchAccountsInfoCodec.WatchAkDevice(
                "WATCH-UDID-PROXIED".getBytes(StandardCharsets.UTF_8),
                null,
                "<Watch7,5> <watchOS;26.2;23S620>".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null, null, null);

        MockGsaBackend backend = new MockGsaBackend(
                "sms@example.com".toCharArray(),
                "SmsPass!99".toCharArray(),
                leafCertHash,
                sk,
                "c1",
                "c2",
                true,
                true,
                null);

        AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.COMPANION_PROXIED,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "WATCH-HW-MID".getBytes(StandardCharsets.UTF_8),
                        "WATCH-HW-OTP".getBytes(StandardCharsets.UTF_8),
                        2222L),
                () -> new WatchAnisetteCodec.AnisetteData(
                        "COMPANION-MID".getBytes(StandardCharsets.UTF_8),
                        "COMPANION-OTP".getBytes(StandardCharsets.UTF_8),
                        1111L),
                watchDevice,
                "COMPANION-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> 1_760_000_000_000L, new SecureRandom(), backend);

        try (AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            session.beginSignIn("sms@example.com".toCharArray(), "SmsPass!99".toCharArray());
            assertEquals("COMPANION-OTP", backend.lastInitHeaders.get("X-Apple-I-MD").get(0));
            assertEquals("COMPANION-MID", backend.lastInitHeaders.get("X-Apple-I-MD-M").get(0));
            assertEquals("WATCH-HW-OTP", backend.lastInitHeaders.get("X-Apple-I-Proxied-MD").get(0));
            assertEquals("WATCH-HW-MID", backend.lastInitHeaders.get("X-Apple-I-Proxied-MD-M").get(0));

            session.requestSmsCode(1);
            assertEquals("PUT", backend.lastSmsRequestMethod);

            // Wrong code returned with String "-21669".
            backend.smsErrorAsString = true;
            AppleGsaAuthSession.AuthException errStr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitSmsCode(1, "111111".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, errStr.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // Wrong code returned with numeric -21669.
            backend.smsErrorAsString = false;
            AppleGsaAuthSession.AuthException errNum = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitSmsCode(1, "222222".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, errNum.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // Valid SMS code transitions to AUTHENTICATED and harvests headers.
            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitSmsCode(1, "654321".toCharArray());
            assertTrue(authed.status().signedIn());
            assertTrue(authed.status().hasPet());
            assertTrue(authed.status().hasPlt());
        } finally {
            watchDevice.destroy();
        }
    }

    @Test
    public void statusRetriesErrorsAndMissingSpdFailClosed() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-edge".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x44);

        // 1) hsc=435 URL switch retry succeeds on second attempt.
        MockGsaBackend switchBackend = new MockGsaBackend(
                "edge@example.com".toCharArray(), "EdgePass!1".toCharArray(),
                leafCertHash, sk, "c", "c", false, false, null);
        switchBackend.injectInitHscOnce = 435;
        try (AppleGsaAuthSession session = newSession(switchBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(
                    "edge@example.com".toCharArray(), "EdgePass!1".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            assertTrue(switchBackend.sawUrlSwitchLookup);
        }

        // 2) hsc=443 clock skew retry adjusts client clock and succeeds.
        MockGsaBackend clockBackend = new MockGsaBackend(
                "edge@example.com".toCharArray(), "EdgePass!1".toCharArray(),
                leafCertHash, sk, "c", "c", false, false, null);
        clockBackend.injectInitHscOnce = 443;
        clockBackend.clockSkewServerSeconds = 1_760_003_600L; // +1 hour
        try (AppleGsaAuthSession session = newSession(clockBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(
                    "edge@example.com".toCharArray(), "EdgePass!1".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            assertEquals(3_600_000L, session.serverClockOffsetMs());
        }

        // 3) hsc=433, 434, 503 map to exact error codes.
        for (int[] pair : new int[][]{
                {433, AppleGsaAuthSession.AuthErrorCode.ANISETTE_REPROVISIONING_REQUIRED.ordinal()},
                {434, AppleGsaAuthSession.AuthErrorCode.ANISETTE_RESYNC_REQUIRED.ordinal()},
                {503, AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF.ordinal()}
        }) {
            MockGsaBackend errBackend = new MockGsaBackend(
                    "edge@example.com".toCharArray(), "EdgePass!1".toCharArray(),
                    leafCertHash, sk, "c", "c", false, false, null);
            errBackend.injectInitHscOnce = pair[0];
            try (AppleGsaAuthSession session = newSession(errBackend, () -> 1_760_000_000_000L)) {
                AppleGsaAuthSession.AuthException ex = assertThrows(
                        AppleGsaAuthSession.AuthException.class,
                        () -> session.beginSignIn("edge@example.com".toCharArray(), "EdgePass!1".toCharArray()));
                assertEquals(pair[1], ex.errorCode().ordinal());
            }
        }

        // 4) ec=-22406 bad credentials without M2/spd maps cleanly to INVALID_CREDENTIALS.
        MockGsaBackend badCredBackend = new MockGsaBackend(
                "edge@example.com".toCharArray(), "EdgePass!1".toCharArray(),
                leafCertHash, sk, "c", "c", false, false, null);
        badCredBackend.injectCompleteError = -22406L;
        try (AppleGsaAuthSession session = newSession(badCredBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthException ex = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn("edge@example.com".toCharArray(), "WrongPass!".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_CREDENTIALS, ex.errorCode());
            assertEquals(Long.valueOf(-22406L), ex.appleErrorCode());
        }

        // 5) hsc=409 missing spd fails closed and never enters AWAITING_SECOND_FACTOR.
        MockGsaBackend missingSpdBackend = new MockGsaBackend(
                "edge@example.com".toCharArray(), "EdgePass!1".toCharArray(),
                leafCertHash, sk, "c", "c", true, false, null);
        missingSpdBackend.omitSpdInComplete = true;
        try (AppleGsaAuthSession session = newSession(missingSpdBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthException ex = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn("edge@example.com".toCharArray(), "EdgePass!1".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, ex.errorCode());
            assertEquals(AppleGsaAuthSession.State.IDLE, session.state());
        }
    }

    @Test
    public void validateCodeFlatAndMalformedPlistsAndNon2xxFailClosed() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-flat".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x51);

        MockGsaBackend backend = new MockGsaBackend(
                "flat@example.com".toCharArray(), "FlatPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", true, false, null);

        try (AppleGsaAuthSession session = newSession(backend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out = session.beginSignIn(
                    "flat@example.com".toCharArray(), "FlatPass!1".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 1) Flat HTTP 200 {"ec": -21669, "em": "Incorrect code"} -> INVALID_SECOND_FACTOR_CODE, stays AWAITING_SECOND_FACTOR.
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of(),
                    BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("ec", Long.valueOf(-21669L), "em", "Incorrect verification code"),
                            4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthException flatErr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("000000".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, flatErr.errorCode());
            assertEquals(Long.valueOf(-21669L), flatErr.appleErrorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 2) Nested {"Response": {"ec": -21669}} (no Status dict) -> INVALID_SECOND_FACTOR_CODE.
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of(),
                    BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("ec", Long.valueOf(-21669L))),
                            4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthException nestedFlatErr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("000000".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, nestedFlatErr.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 3) Nested {"Response": {"Status": {"ec": -21669}}} -> still INVALID_SECOND_FACTOR_CODE.
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of(),
                    BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", Long.valueOf(-21669L)))),
                            4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthException nestedStatusErr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("000000".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, nestedStatusErr.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 4) Non-Map non-empty plist body (<array/>) on HTTP 200 -> fails closed with PROTOCOL_ERROR.
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of(),
                    ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><array/></plist>")
                            .getBytes(StandardCharsets.UTF_8),
                    leafCertHash);
            AppleGsaAuthSession.AuthException arrayErr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, arrayErr.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 5) HTTP 500 without Status dict on /validate -> fails closed with SERVER_ERROR.
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    500,
                    Map.of(),
                    BoundedXmlPlistParser.encodeXmlPlist(Map.of("info", "oops"), 4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthException http500Validate = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, http500Validate.errorCode());
            assertEquals(Integer.valueOf(500), http500Validate.httpStatusCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());

            // 6) Flat HTTP 200 {"ec": 0} -> succeeds & harvests post-2FA response headers!
            backend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200,
                    backend.post2faSuccessHeaders(),
                    BoundedXmlPlistParser.encodeXmlPlist(Map.of("ec", Long.valueOf(0L)), 4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertTrue(authed.status().signedIn());
            assertTrue(authed.status().hasPet());
            assertTrue(authed.status().hasPlt());
            assertEquals(AppleGsaAuthSession.State.AUTHENTICATED, session.state());

            // 7) HTTP 500 without Status dict on fetchAppTokens -> fails closed with SERVER_ERROR.
            backend.overrideAppTokensResponse = new AppleGsaHttpClient.HttpResponse(
                    500,
                    Map.of(),
                    BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("et", new byte[64])), 4096, 8, 64),
                    leafCertHash);
            AppleGsaAuthSession.AuthException http500AppTokens = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH)));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, http500AppTokens.errorCode());
            assertEquals(Integer.valueOf(500), http500AppTokens.httpStatusCode());
        }
    }

    @Test
    public void destroyedConfigAndConcurrentDestroyDuringIoPreventSessionResurrection() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-conc".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x62);

        // 1) Destroyed Config cannot construct a new session.
        MockGsaBackend cfgBackend = new MockGsaBackend(
                "conc@example.com".toCharArray(), "ConcPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", false, false, null);
        AppleGsaAuthSession.Config closedCfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null,
                null,
                "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> 1_760_000_000_000L, new SecureRandom(), cfgBackend);
        assertFalse(closedCfg.isDestroyed());
        closedCfg.close();
        assertTrue(closedCfg.isDestroyed());
        assertThrows(IllegalStateException.class, () -> new AppleGsaAuthSession(closedCfg));

        // 2) Thread B calls destroy() while Thread A is blocked in beginSignIn (Neg2 complete);
        //    also verify in-flight guard rejects concurrent calls while Thread A is blocked.
        CountDownLatch enteredComplete = new CountDownLatch(1);
        CountDownLatch releaseComplete = new CountDownLatch(1);
        MockGsaBackend signInBackend = new MockGsaBackend(
                "conc@example.com".toCharArray(), "ConcPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", false, false, null);
        AppleGsaHttpClient.HttpTransport gatedSignInTransport = req -> {
            AppleGsaHttpClient.HttpResponse resp = signInBackend.execute(req);
            if ("/grandslam/GsService2".equals(req.uri().getPath())
                    && signInBackend.completeCalls.get() == 1) {
                enteredComplete.countDown();
                try {
                    assertTrue("Timed out waiting to release complete",
                            releaseComplete.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted", ie);
                }
            }
            return resp;
        };

        AppleGsaAuthSession.Config signInCfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null,
                null,
                "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> 1_760_000_000_000L, new SecureRandom(), gatedSignInTransport);

        try (AppleGsaAuthSession session = new AppleGsaAuthSession(signInCfg)) {
            AtomicReference<Throwable> workerError = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    session.beginSignIn("conc@example.com".toCharArray(), "ConcPass!1".toCharArray());
                } catch (Throwable t) {
                    workerError.set(t);
                }
            });
            worker.start();
            assertTrue("Worker did not reach Neg2", enteredComplete.await(5, TimeUnit.SECONDS));

            // Concurrent operation while Thread A is in flight must be rejected cleanly.
            assertThrows(IllegalStateException.class,
                    () -> session.beginSignIn("other@example.com".toCharArray(), "Other!1".toCharArray()));

            // Thread B destroys session while Thread A is blocked in transport.execute.
            session.destroy();
            assertEquals(AppleGsaAuthSession.State.CLOSED, session.state());
            releaseComplete.countDown();
            worker.join(5_000L);
            assertFalse("Worker thread did not finish", worker.isAlive());

            assertTrue("Expected IllegalStateException, got " + workerError.get(),
                    workerError.get() instanceof IllegalStateException);
            assertEquals(AppleGsaAuthSession.State.CLOSED, session.state());
            assertFalse(session.sanitizedStatus().signedIn());
            assertThrows(IllegalStateException.class, () -> session.exportVaultRecord(null));
        } finally {
            signInCfg.close();
        }

        // 3) Thread B calls destroy() while Thread A is blocked in submitTrustedDeviceCode.
        CountDownLatch enteredValidate = new CountDownLatch(1);
        CountDownLatch releaseValidate = new CountDownLatch(1);
        MockGsaBackend validateBackend = new MockGsaBackend(
                "conc2@example.com".toCharArray(), "ConcPass!2".toCharArray(),
                leafCertHash, sk, "c1", "c2", true, false, null);
        AppleGsaHttpClient.HttpTransport gatedValidateTransport = req -> {
            AppleGsaHttpClient.HttpResponse resp = validateBackend.execute(req);
            if ("/grandslam/GsService2/validate".equals(req.uri().getPath())) {
                enteredValidate.countDown();
                try {
                    assertTrue("Timed out waiting to release validate",
                            releaseValidate.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted", ie);
                }
            }
            return resp;
        };

        AppleGsaAuthSession.Config validateCfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null,
                null,
                "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> 1_760_000_000_000L, new SecureRandom(), gatedValidateTransport);

        try (AppleGsaAuthSession session = new AppleGsaAuthSession(validateCfg)) {
            AppleGsaAuthSession.AuthOutcome step1 = session.beginSignIn(
                    "conc2@example.com".toCharArray(), "ConcPass!2".toCharArray());
            assertTrue(step1 instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);

            AtomicReference<Throwable> workerError = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    session.submitTrustedDeviceCode("654321".toCharArray());
                } catch (Throwable t) {
                    workerError.set(t);
                }
            });
            worker.start();
            assertTrue("Worker did not reach /validate", enteredValidate.await(5, TimeUnit.SECONDS));

            session.destroy();
            assertEquals(AppleGsaAuthSession.State.CLOSED, session.state());
            releaseValidate.countDown();
            worker.join(5_000L);
            assertFalse("Worker thread did not finish", worker.isAlive());

            assertTrue("Expected IllegalStateException, got " + workerError.get(),
                    workerError.get() instanceof IllegalStateException);
            assertEquals(AppleGsaAuthSession.State.CLOSED, session.state());
            assertFalse(session.sanitizedStatus().signedIn());
            assertThrows(IllegalStateException.class, () -> session.exportVaultRecord(null));
        } finally {
            validateCfg.close();
        }
    }

    @Test
    public void headerControlCharsUtf8LengthBoundsAndPartialSpdFailureFailClosed() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-leaf-hdr".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x73);
        MockGsaBackend dummyBackend = new MockGsaBackend(
                "hdr@example.com".toCharArray(), "HdrPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", true, false, null);

        AppleGsaAuthSession.AnisetteSource goodAnisette = () -> new WatchAnisetteCodec.AnisetteData(
                "MID".getBytes(StandardCharsets.UTF_8),
                "OTP".getBytes(StandardCharsets.UTF_8),
                42L);

        // 1) Reject CRLF, NUL, DEL, and non-ASCII bytes in localDeviceUuidUtf8 / clientInfo / watchDevice.
        for (byte[] badUuid : new byte[][]{
                "UUID\r\nX-Injected: 1".getBytes(StandardCharsets.UTF_8),
                "UUID\0BAD".getBytes(StandardCharsets.UTF_8),
                new byte[]{'U', 'U', 0x7F},
                "UUID-\u00E9".getBytes(StandardCharsets.UTF_8)
        }) {
            assertThrows(IllegalArgumentException.class, () -> new AppleGsaAuthSession.Config(
                    AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                    goodAnisette, null, null, badUuid,
                    null, null, null, false, null, new SecureRandom(), dummyBackend));
        }
        assertThrows(IllegalArgumentException.class, () -> new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                goodAnisette, null, null, "GOOD-UUID".getBytes(StandardCharsets.UTF_8),
                "<iPhone>\r\nEvil: 1", null, null, false, null, new SecureRandom(), dummyBackend));
        assertThrows(IllegalArgumentException.class, () -> new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                goodAnisette, null, null, "GOOD-UUID".getBytes(StandardCharsets.UTF_8),
                "<iPhone\u00E9>", null, null, false, null, new SecureRandom(), dummyBackend));

        WatchAccountsInfoCodec.WatchAkDevice badWatch = new WatchAccountsInfoCodec.WatchAkDevice(
                "WATCH\r\nBAD".getBytes(StandardCharsets.UTF_8),
                null,
                "<Watch7,5>".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null, null, null);
        try {
            assertThrows(IllegalArgumentException.class, () -> new AppleGsaAuthSession.Config(
                    AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                    goodAnisette, null, badWatch, "GOOD-UUID".getBytes(StandardCharsets.UTF_8),
                    null, null, null, false, null, new SecureRandom(), dummyBackend));
        } finally {
            badWatch.destroy();
        }

        // 2) Reject CRLF / control chars / non-ASCII in AnisetteData (fails cleanly with AuthException).
        AppleGsaAuthSession.Config badAnisetteCfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID\r\nInject: 1".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null, null, "GOOD-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false, () -> 1_760_000_000_000L, new SecureRandom(), dummyBackend);
        try (AppleGsaAuthSession session = new AppleGsaAuthSession(badAnisetteCfg)) {
            AppleGsaAuthSession.AuthException ex = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn("hdr@example.com".toCharArray(), "HdrPass!1".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, ex.errorCode());
        } finally {
            badAnisetteCfg.close();
        }

        // 3) Reject CRLF in spd["idmsdata"] AND verify partial Neg3 failure leaves session IDLE with zero tokens.
        MockGsaBackend badIdmsSpdBackend = new MockGsaBackend(
                "hdr@example.com".toCharArray(), "HdrPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", true, false, "good-prefix\r\nX-Injected: 1");
        try (AppleGsaAuthSession session = newSession(badIdmsSpdBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthException ex = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.beginSignIn("hdr@example.com".toCharArray(), "HdrPass!1".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, ex.errorCode());
            assertEquals(AppleGsaAuthSession.State.IDLE, session.state());
            assertFalse(session.sanitizedStatus().signedIn());
            assertFalse(session.sanitizedStatus().hasIdmsData());
            assertThrows(IllegalStateException.class, () -> session.exportVaultRecord(null));
        }

        // 4) Multi-byte UTF-8 header length bound enforcement (> 8192 UTF-8 bytes with <= 8192 UTF-16 chars)
        //    AND rejection of control-char / non-ASCII continuation headers.
        String fiveThousandTwoByteChars = "\u00E9".repeat(5000); // 5000 UTF-16 chars <= 8192, 10000 UTF-8 bytes > 8192
        assertTrue(fiveThousandTwoByteChars.length() <= AppleAccountVaultCodec.MAX_FIELD_BYTES);
        assertTrue(fiveThousandTwoByteChars.getBytes(StandardCharsets.UTF_8).length
                > AppleAccountVaultCodec.MAX_FIELD_BYTES);

        MockGsaBackend utf8HdrBackend = new MockGsaBackend(
                "hdr@example.com".toCharArray(), "HdrPass!1".toCharArray(),
                leafCertHash, sk, "c1", "c2", true, false, null);
        try (AppleGsaAuthSession session = newSession(utf8HdrBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("hdr@example.com".toCharArray(), "HdrPass!1".toCharArray());

            // Inject oversized/control-char continuation headers during /auth challenge and verify
            // only valid printable ASCII continuation headers are echoed to /validate.
            LinkedHashMap<String, List<String>> authHdrs = new LinkedHashMap<>();
            authHdrs.put("X-Apple-I-Cont-Valid", List.of("good-cont-1"));
            authHdrs.put("X-Apple-I-Cont-Oversized", List.of(fiveThousandTwoByteChars));
            authHdrs.put("X-Apple-I-Cont-Injected", List.of("ok\r\nEvil: 1"));
            authHdrs.put("X-Apple-I-Cont-LoneSurrogate", List.of("\uD800"));
            utf8HdrBackend.overrideAuthHeaders = authHdrs;
            session.triggerTrustedDeviceChallenge();

            LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>(utf8HdrBackend.post2faSuccessHeaders());
            hdrs.put("X-Apple-I-Account-Name", List.of(fiveThousandTwoByteChars));
            hdrs.put("X-Apple-Alternate-Id", List.of(fiveThousandTwoByteChars));
            hdrs.put("X-Apple-DSID", List.of(fiveThousandTwoByteChars));
            hdrs.put("X-Apple-I-IdMS-Data", List.of(fiveThousandTwoByteChars));
            utf8HdrBackend.overrideValidateResponse = new AppleGsaHttpClient.HttpResponse(
                    200, hdrs, new byte[0], leafCertHash);

            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertTrue(authed.status().signedIn());
            assertEquals("good-cont-1", utf8HdrBackend.lastValidateHeaders.get("X-Apple-I-Cont-Valid").get(0));
            assertNull(utf8HdrBackend.lastValidateHeaders.get("X-Apple-I-Cont-Oversized"));
            assertNull(utf8HdrBackend.lastValidateHeaders.get("X-Apple-I-Cont-Injected"));
            assertNull(utf8HdrBackend.lastValidateHeaders.get("X-Apple-I-Cont-LoneSurrogate"));

            // Oversized UTF-8 headers must NOT have overwritten valid fields or broken VaultRecord export!
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertEquals("hdr@example.com", new String(rec.appleIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("001234-ABCD", new String(rec.altDsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("987654321", new String(rec.dsidUtf8(), StandardCharsets.UTF_8));
                assertNull(rec.idmsDataUtf8());
            }
        }

        // 5) VaultRecord constructor rejects late oversized field and > MAX_SERVICE_TOKENS cleanly.
        byte[] oversizedField = new byte[AppleAccountVaultCodec.MAX_FIELD_BYTES + 1];
        Arrays.fill(oversizedField, (byte) 'A');
        assertThrows(IllegalArgumentException.class, () -> new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                true,
                "a@b.com".getBytes(StandardCharsets.UTF_8),
                "001".getBytes(StandardCharsets.UTF_8),
                null,
                "tok".getBytes(StandardCharsets.UTF_8),
                sk,
                null, null, null, null, null, null, null, null, null,
                oversizedField,
                Map.of()));
    }

    // -------------------------------------------------------------------------
    // 5. AppleAccountVaultCodec Tests (including 64 service tokens boundary)
    // -------------------------------------------------------------------------

    @Test
    public void vaultCodecRoundTrips64ServiceTokensAndRejectsTampering() throws Exception {
        byte[] rawKey = new byte[32];
        for (int i = 0; i < 32; i++) rawKey[i] = (byte) (0x60 + i);
        SecretKey key = new SecretKeySpec(rawKey, "AES");
        byte[] iv12 = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};

        LinkedHashMap<String, AppleAccountVaultCodec.TokenEntry> tokens = new LinkedHashMap<>();
        for (int i = 0; i < AppleAccountVaultCodec.MAX_SERVICE_TOKENS; i++) {
            String name = i == 0 ? AppleAccountVaultCodec.TOKEN_PLT
                    : (i == 1 ? AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH
                    : (i == 2 ? AppleAccountVaultCodec.TOKEN_IDMSDATA : "com.apple.gs.svc." + i));
            tokens.put(name, new AppleAccountVaultCodec.TokenEntry(
                    ("tok-value-" + i).getBytes(StandardCharsets.UTF_8),
                    Long.valueOf(3600L + i),
                    Long.valueOf(1_760_000_000_000L + i)));
        }

        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x99);

        try (AppleAccountVaultCodec.VaultRecord original = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                true,
                "alice@example.com".getBytes(StandardCharsets.UTF_8),
                "001234-ADSID".getBytes(StandardCharsets.UTF_8),
                "123456789".getBytes(StandardCharsets.UTF_8),
                "master-gs-token".getBytes(StandardCharsets.UTF_8),
                sk,
                new byte[]{5, 6, 7},
                "cookie-string".getBytes(StandardCharsets.UTF_8),
                "pet-val".getBytes(StandardCharsets.UTF_8),
                "hb-val".getBytes(StandardCharsets.UTF_8),
                "sl-val".getBytes(StandardCharsets.UTF_8),
                "ck-val".getBytes(StandardCharsets.UTF_8),
                "prk-val".getBytes(StandardCharsets.UTF_8),
                "idms-val".getBytes(StandardCharsets.UTF_8),
                "DEV-UUID".getBytes(StandardCharsets.UTF_8),
                "https://anisette.example.org".getBytes(StandardCharsets.UTF_8),
                tokens)) {
            byte[] sealedRandom = AppleAccountVaultCodec.seal(
                    original, key, AppleAccountVaultCodec.DEFAULT_SCOPE, new SecureRandom());
            byte[] sealedFixed = AppleAccountVaultCodec.sealWithIv(
                    original, key, AppleAccountVaultCodec.DEFAULT_SCOPE, iv12);

            try (AppleAccountVaultCodec.VaultRecord opened = AppleAccountVaultCodec.open(
                    sealedRandom, key, AppleAccountVaultCodec.DEFAULT_SCOPE);
                 AppleAccountVaultCodec.VaultRecord openedFixed = AppleAccountVaultCodec.open(
                         sealedFixed, key, AppleAccountVaultCodec.DEFAULT_SCOPE)) {
                assertTrue(opened.sessionCookieIsString());
                assertEquals("alice@example.com", new String(opened.appleIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("001234-ADSID", new String(opened.altDsidUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(sk, opened.sessionKeySk());
                assertEquals(64, opened.copyServiceTokens().size());
                assertEquals(64, openedFixed.copyServiceTokens().size());

                AppleAccountVaultCodec.SanitizedStatus st = opened.sanitizedStatus();
                assertTrue(st.signedIn());
                assertTrue(st.hasPet());
                assertTrue(st.hasPlt());
                assertTrue(st.hasIdmsData());
                assertTrue(st.hasPassbookAuth());
                assertEquals(64, st.serviceTokenNames().size());
                String stText = st.toString();
                assertFalse(stText.contains("alice@example.com"));
                assertFalse(stText.contains("001234-ADSID"));
                assertFalse(stText.contains("pet-val"));
                assertFalse(stText.contains("tok-value-"));
            }

            // AAD scope mismatch, magic, IV, ciphertext, tag, short container all rejected.
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(sealedFixed, key, "WrongScope/v1"));
            byte[] badMagic = sealedFixed.clone();
            badMagic[0] ^= 1;
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(badMagic, key, AppleAccountVaultCodec.DEFAULT_SCOPE));
            byte[] badIv = sealedFixed.clone();
            badIv[7] ^= 1;
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(badIv, key, AppleAccountVaultCodec.DEFAULT_SCOPE));
            byte[] badCt = sealedFixed.clone();
            badCt[22] ^= 1;
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(badCt, key, AppleAccountVaultCodec.DEFAULT_SCOPE));
            byte[] badTag = sealedFixed.clone();
            badTag[badTag.length - 1] ^= 1;
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(badTag, key, AppleAccountVaultCodec.DEFAULT_SCOPE));
            assertThrows(GeneralSecurityException.class,
                    () -> AppleAccountVaultCodec.open(new byte[34], key, AppleAccountVaultCodec.DEFAULT_SCOPE));

            // destroy() clears fields cleanly; sensitive helper toString()/close() withhold & zero buffers.
            AppleAccountVaultCodec.TokenEntry singleTok = new AppleAccountVaultCodec.TokenEntry(
                    "super-secret-tok".getBytes(StandardCharsets.UTF_8), Long.valueOf(60L), null);
            assertFalse(singleTok.toString().contains("super-secret-tok"));
            singleTok.destroy();
            assertTrue(singleTok.isDestroyed());
            assertNull(singleTok.valueUtf8());

            AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "POST",
                    URI.create("https://gsa.apple.com/grandslam/GsService2"),
                    AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    Map.of("X-Apple-Identity-Token", List.of("secret-hdr-val")),
                    "text/x-xml-plist",
                    "secret-req-body".getBytes(StandardCharsets.UTF_8),
                    4096);
            assertFalse(req.toString().contains("secret-hdr-val"));
            assertFalse(req.toString().contains("secret-req-body"));
            req.close();
            assertArrayEquals(new byte["secret-req-body".length()], req.body());

            AppleGsaHttpClient.HttpResponse resp = new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of("X-Apple-PE-Token", List.of("secret-pet-hdr")),
                    "secret-resp-body".getBytes(StandardCharsets.UTF_8),
                    new byte[]{1, 2, 3, 4});
            assertFalse(resp.toString().contains("secret-pet-hdr"));
            assertFalse(resp.toString().contains("secret-resp-body"));
            resp.close();
            assertArrayEquals(new byte["secret-resp-body".length()], resp.body());
            assertArrayEquals(new byte[4], resp.peerLeafCertSha256());

            original.destroy();
            assertTrue(original.isDestroyed());
            assertNull(original.petTokenUtf8());
            assertNull(original.sessionKeySk());
            assertFalse(original.sanitizedStatus().signedIn());

            // VaultRecord with only idmsDataUtf8 (2FA continuation blob) and no TOKEN_IDMSDATA
            // MUST report hasIdmsData() == false.
            try (AppleAccountVaultCodec.VaultRecord contOnly = new AppleAccountVaultCodec.VaultRecord(
                    AppleAccountVaultCodec.SCHEMA_VERSION,
                    1_760_000_000_000L,
                    "WATCH_DIRECT",
                    "hsa2",
                    false,
                    "alice@example.com".getBytes(StandardCharsets.UTF_8),
                    "001234-ADSID".getBytes(StandardCharsets.UTF_8),
                    "123456789".getBytes(StandardCharsets.UTF_8),
                    "master-gs-token".getBytes(StandardCharsets.UTF_8),
                    sk, null, null, null, null, null, null, null,
                    "continuation-blob-only".getBytes(StandardCharsets.UTF_8),
                    "DEV-UUID".getBytes(StandardCharsets.UTF_8),
                    null,
                    Map.of())) {
                assertFalse("2FA continuation idmsDataUtf8 alone must not set hasIdmsData",
                        contOnly.sanitizedStatus().hasIdmsData());
            }
        } finally {
            for (AppleAccountVaultCodec.TokenEntry e : tokens.values()) {
                e.destroy();
            }
        }
    }

    @Test
    public void post2faAtomicThreeHeaderMasterTokenUpgradeAndPartialHeaderRejection() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-atomic-upgrade".getBytes(StandardCharsets.US_ASCII));
        byte[] pre2faSk = new byte[32];
        Arrays.fill(pre2faSk, (byte) 0x21);
        byte[] post2faSk = new byte[32];
        Arrays.fill(post2faSk, (byte) 0x89);
        byte[] upgradedCookie = new byte[]{0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F};

        // (a) Full 3-header upgrade atomically replaces (t, sk, encryptedSessionKey, c) with binary c
        //     and fetchAppTokens authenticates with post2faSk + upgradedCookie.
        MockGsaBackend fullUpgradeBackend = new MockGsaBackend(
                "atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray(),
                leafCertHash, pre2faSk, "neg1-c", "spd-string-cookie", true, true, null);
        fullUpgradeBackend.appTokensSkOverride = post2faSk;
        LinkedHashMap<String, List<String>> fullHdrs = new LinkedHashMap<>();
        fullHdrs.put("X-Apple-Identity-Token", List.of(
                Base64.getEncoder().encodeToString("com.apple.gs.idms:gs-master-post2fa:86400".getBytes(StandardCharsets.UTF_8))));
        fullHdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(post2faSk)));
        fullHdrs.put("X-Apple-Encrypted-Session-Key", List.of(Base64.getEncoder().encodeToString(upgradedCookie)));
        fullHdrs.put("X-Apple-AK-Auth-Type", List.of("HSA2"));
        fullUpgradeBackend.overrideValidateResponse =
                new AppleGsaHttpClient.HttpResponse(200, fullHdrs, new byte[0], leafCertHash);

        try (AppleGsaAuthSession session = newSession(fullUpgradeBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray());
            session.submitTrustedDeviceCode("654321".toCharArray());
            assertTrue(session.lastMasterTokenUpgraded());
            assertTrue(session.sessionCookieIsBinary());

            AppleAccountVaultCodec.SanitizedStatus afterApp =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(afterApp.hasPassbookAuth());
            assertTrue(fullUpgradeBackend.lastAppTokensCookie instanceof byte[]);
            assertArrayEquals(upgradedCookie, (byte[]) fullUpgradeBackend.lastAppTokensCookie);

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertFalse(rec.sessionCookieIsString());
                assertEquals("gs-master-post2fa", new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(post2faSk, rec.sessionKeySk());
                assertArrayEquals(upgradedCookie, rec.encryptedSessionKey());
                assertArrayEquals(upgradedCookie, rec.sessionCookieC());
            }
        }

        // (b) Missing X-Apple-Encrypted-Session-Key leaves pre-2FA (t, sk, c) completely untouched.
        MockGsaBackend missingEncSkBackend = new MockGsaBackend(
                "atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray(),
                leafCertHash, pre2faSk, "neg1-c", "spd-string-cookie", true, true, null);
        LinkedHashMap<String, List<String>> missingEncSkHdrs = new LinkedHashMap<>();
        missingEncSkHdrs.put("X-Apple-Identity-Token", List.of(
                Base64.getEncoder().encodeToString("com.apple.gs.idms:gs-master-partial:86400".getBytes(StandardCharsets.UTF_8))));
        missingEncSkHdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(post2faSk)));
        missingEncSkBackend.overrideValidateResponse =
                new AppleGsaHttpClient.HttpResponse(200, missingEncSkHdrs, new byte[0], leafCertHash);

        try (AppleGsaAuthSession session = newSession(missingEncSkBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray());
            session.submitTrustedDeviceCode("654321".toCharArray());
            assertFalse(session.lastMasterTokenUpgraded());
            assertFalse(session.sessionCookieIsBinary());

            session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(missingEncSkBackend.lastAppTokensCookie instanceof String);
            assertEquals("spd-string-cookie", missingEncSkBackend.lastAppTokensCookie);

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertTrue(rec.sessionCookieIsString());
                assertEquals("gs-master-initial", new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(pre2faSk, rec.sessionKeySk());
                assertNull(rec.encryptedSessionKey());
                assertEquals("spd-string-cookie", new String(rec.sessionCookieC(), StandardCharsets.UTF_8));
            }
        }

        // (c) Wrong-length X-Apple-Session-Key (16B != 32B) leaves pre-2FA (t, sk, c) untouched.
        MockGsaBackend badSkLenBackend = new MockGsaBackend(
                "atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray(),
                leafCertHash, pre2faSk, "neg1-c", "spd-string-cookie", true, true, null);
        LinkedHashMap<String, List<String>> badSkHdrs = new LinkedHashMap<>();
        badSkHdrs.put("X-Apple-Identity-Token", List.of(
                Base64.getEncoder().encodeToString("com.apple.gs.idms:gs-master-badsk:86400".getBytes(StandardCharsets.UTF_8))));
        badSkHdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(new byte[16])));
        badSkHdrs.put("X-Apple-Encrypted-Session-Key", List.of(Base64.getEncoder().encodeToString(upgradedCookie)));
        badSkLenBackend.overrideValidateResponse =
                new AppleGsaHttpClient.HttpResponse(200, badSkHdrs, new byte[0], leafCertHash);

        try (AppleGsaAuthSession session = newSession(badSkLenBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("atomic@example.com".toCharArray(), "AtomicPass!1".toCharArray());
            session.submitTrustedDeviceCode("654321".toCharArray());
            assertFalse(session.lastMasterTokenUpgraded());
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertTrue(rec.sessionCookieIsString());
                assertEquals("gs-master-initial", new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(pre2faSk, rec.sessionKeySk());
                assertNull(rec.encryptedSessionKey());
                assertEquals("spd-string-cookie", new String(rec.sessionCookieC(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void validatePlistAndSmsJsonBodyHarvestMetadataAndRejectMalformedControlChars() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-body-harvest".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x45);

        // (a) /validate 2xx plist Response populates DsPrsId/adsid/acname/storefront/PET/t
        //     without X-Apple-DSID header, while rejecting malformed control-char idmsdata.
        MockGsaBackend plistBackend = new MockGsaBackend(
                "body@example.com".toCharArray(), "BodyPass!1".toCharArray(),
                leafCertHash, sk, "neg1-c", "spd-c", true, true, "spd-idms-clean");
        plistBackend.omitDsidInSpd = true;
        LinkedHashMap<String, Object> respDict = new LinkedHashMap<>();
        respDict.put("Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)));
        respDict.put("DsPrsId", "987654321");
        respDict.put("adsid", "001234-BODY");
        respDict.put("acname", "body.harvest@example.com");
        respDict.put("idmsdata", "bad\r\ninjected");
        respDict.put("storefront", "143441-1,29");
        respDict.put("PET", "pet-from-validate-body");
        respDict.put("t", Map.of(
                AppleAccountVaultCodec.TOKEN_IDMSDATA,
                Map.of("token", "idms-tok-from-body", "duration", Long.valueOf(3600L))));
        byte[] validatePlist = BoundedXmlPlistParser.encodeXmlPlist(
                Map.of("Response", respDict), 16 * 1024, 8, 128);
        LinkedHashMap<String, List<String>> minimalUpgradeHdrs = new LinkedHashMap<>();
        minimalUpgradeHdrs.put("X-Apple-Identity-Token", List.of(
                Base64.getEncoder().encodeToString("com.apple.gs.idms:gs-master-body:86400".getBytes(StandardCharsets.UTF_8))));
        minimalUpgradeHdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(sk)));
        minimalUpgradeHdrs.put("X-Apple-Encrypted-Session-Key", List.of(
                Base64.getEncoder().encodeToString("enc-body-c".getBytes(StandardCharsets.UTF_8))));
        plistBackend.overrideValidateResponse =
                new AppleGsaHttpClient.HttpResponse(200, minimalUpgradeHdrs, validatePlist, leafCertHash);

        try (AppleGsaAuthSession session = newSession(plistBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("body@example.com".toCharArray(), "BodyPass!1".toCharArray());
            assertFalse(session.hasDsid());
            assertFalse(session.hasStorefront());

            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertTrue(session.hasDsid());
            assertTrue(session.hasStorefront());
            assertTrue(authed.status().hasPet());
            assertTrue(authed.status().hasIdmsData());

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertEquals("987654321", new String(rec.dsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("001234-BODY", new String(rec.altDsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("body.harvest@example.com", new String(rec.appleIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("143441-1,29", new String(rec.storefrontUtf8(), StandardCharsets.UTF_8));
                assertEquals("spd-idms-clean", new String(rec.idmsDataUtf8(), StandardCharsets.UTF_8));
                assertEquals("pet-from-validate-body", new String(rec.petTokenUtf8(), StandardCharsets.UTF_8));
                try (AppleAccountVaultCodec.TokenEntry tok = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA)) {
                    assertNotNull(tok);
                    assertEquals("idms-tok-from-body", new String(tok.valueUtf8(), StandardCharsets.UTF_8));
                }
            }
        }

        // (b) Direct zero-String byte[] validation in harvestSecondaryAuthBodyInto:
        //     rejects C0/DEL, UTF-8 C1 (0xC2 0x85), invalid UTF-8, and non-ASCII idmsdata;
        //     accepts valid UTF-8 acname/adsid and printable ASCII idmsdata.
        try (AppleGsaResponseHarvester.HarvestedData harvested = new AppleGsaResponseHarvester.HarvestedData()) {
            LinkedHashMap<String, Object> badBytesMap = new LinkedHashMap<>();
            badBytesMap.put("adsid", new byte[]{'a', 'b', (byte) 0xC2, (byte) 0x85, 'c'}); // UTF-8 C1 U+0085
            badBytesMap.put("acname", new byte[]{'u', (byte) 0x7F, 's'}); // DEL
            badBytesMap.put("idmsdata", new byte[]{'o', 'k', (byte) 0xC3, (byte) 0xA9}); // non-ASCII
            AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(badBytesMap, harvested);
            assertNull(harvested.altDsidUtf8);
            assertNull(harvested.appleIdUtf8);
            assertNull(harvested.idmsDataUtf8);

            LinkedHashMap<String, Object> badUtf8Map = new LinkedHashMap<>();
            badUtf8Map.put("adsid", new byte[]{(byte) 0xFF, (byte) 0xFE});
            badUtf8Map.put("acname", new byte[]{'a', 0x0A, 'b'}); // C0 LF
            AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(badUtf8Map, harvested);
            assertNull(harvested.altDsidUtf8);
            assertNull(harvested.appleIdUtf8);

            LinkedHashMap<String, Object> validBytesMap = new LinkedHashMap<>();
            validBytesMap.put("adsid", "001234-BYTES".getBytes(StandardCharsets.UTF_8));
            validBytesMap.put("acname", "caf\u00E9@example.com".getBytes(StandardCharsets.UTF_8));
            validBytesMap.put("idmsdata", "ascii-idms-123".getBytes(StandardCharsets.US_ASCII));
            AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(validBytesMap, harvested);
            assertEquals("001234-BYTES", new String(harvested.altDsidUtf8, StandardCharsets.UTF_8));
            assertEquals("caf\u00E9@example.com", new String(harvested.appleIdUtf8, StandardCharsets.UTF_8));
            assertEquals("ascii-idms-123", new String(harvested.idmsDataUtf8, StandardCharsets.US_ASCII));
        }

        // (c) SMS JSON 2xx body harvests DsPrsId & storefront on submitSmsCode (transitionToAuthenticated=true).
        MockGsaBackend smsBackend = new MockGsaBackend(
                "smsbody@example.com".toCharArray(), "SmsBody!1".toCharArray(),
                leafCertHash, sk, "neg1-c", "spd-c", true, true, null);
        smsBackend.omitDsidInSpd = true;
        smsBackend.overrideSmsRequestBody = "{\"DsPrsId\":111222333,\"storefront\":\"143441-1,29\"}";
        smsBackend.overrideSmsSubmitBody = "{\"DsPrsId\":555666777,\"storefront\":\"143444-2,32\"}";
        try (AppleGsaAuthSession session = newSession(smsBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("smsbody@example.com".toCharArray(), "SmsBody!1".toCharArray());
            session.requestSmsCode(1);
            assertFalse("requestSmsCode (transitionToAuthenticated=false) must not harvest DsPrsId",
                    session.hasDsid());
            assertFalse("requestSmsCode (transitionToAuthenticated=false) must not harvest storefront",
                    session.hasStorefront());
            session.submitSmsCode(1, "654321".toCharArray());
            assertTrue(session.hasDsid());
            assertTrue(session.hasStorefront());
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertEquals("555666777", new String(rec.dsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("143444-2,32", new String(rec.storefrontUtf8(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void preSecondFactorServiceTokensClearedOn2faCompletionButPreservedOnDirectSignIn() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("gsa-pre2fa-clear".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x52);

        Map<String, Object> staleTokens = new LinkedHashMap<>();
        staleTokens.put(AppleAccountVaultCodec.TOKEN_PLT, Map.of("token", "stale-pre2fa-plt", "duration", Long.valueOf(3600L)));
        staleTokens.put(AppleAccountVaultCodec.TOKEN_IDMSDATA, Map.of("token", "stale-pre2fa-idmsdata", "duration", Long.valueOf(3600L)));
        staleTokens.put(AppleAccountVaultCodec.TOKEN_PET, Map.of("token", "stale-pre2fa-pet", "duration", Long.valueOf(600L)));

        // (a) 2FA completion wipes pre-2FA spd["t"] and direct PET when /validate headers don't carry them.
        MockGsaBackend twoFaBackend = new MockGsaBackend(
                "clear2fa@example.com".toCharArray(), "ClearPass!1".toCharArray(),
                leafCertHash, sk, "neg1-c", "spd-c", true, true, "cont-idms-blob");
        twoFaBackend.spdTokens = staleTokens;
        twoFaBackend.spdDirectPet = "stale-direct-pet";
        LinkedHashMap<String, List<String>> noServiceTokenHdrs = new LinkedHashMap<>();
        noServiceTokenHdrs.put("X-Apple-Identity-Token", List.of(
                Base64.getEncoder().encodeToString("com.apple.gs.idms:gs-master-clean:86400".getBytes(StandardCharsets.UTF_8))));
        noServiceTokenHdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(sk)));
        noServiceTokenHdrs.put("X-Apple-Encrypted-Session-Key", List.of(
                Base64.getEncoder().encodeToString("enc-clean-c".getBytes(StandardCharsets.UTF_8))));
        twoFaBackend.overrideValidateResponse =
                new AppleGsaHttpClient.HttpResponse(200, noServiceTokenHdrs, new byte[0], leafCertHash);

        try (AppleGsaAuthSession session = newSession(twoFaBackend, () -> 1_760_000_000_000L)) {
            session.beginSignIn("clear2fa@example.com".toCharArray(), "ClearPass!1".toCharArray());
            // SMS trigger (transitionToAuthenticated=false) must NOT clear pre-2FA tokens yet.
            session.requestSmsCode(1);
            assertTrue(session.sanitizedStatus().hasPlt());
            assertTrue(session.sanitizedStatus().hasIdmsData());

            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertFalse("Stale pre-2FA PLT must be cleared on 2FA completion", authed.status().hasPlt());
            assertFalse("Stale pre-2FA idmsdata token must be cleared on 2FA completion", authed.status().hasIdmsData());
            assertFalse("Stale pre-2FA PET must be cleared on 2FA completion", authed.status().hasPet());

            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertTrue(rec.copyServiceTokens().isEmpty());
                assertNull(rec.petTokenUtf8());
                assertEquals("cont-idms-blob", new String(rec.idmsDataUtf8(), StandardCharsets.UTF_8));
                assertEquals("001234-ABCD", new String(rec.altDsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("987654321", new String(rec.dsidUtf8(), StandardCharsets.UTF_8));
                assertEquals("gs-master-clean", new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
            }
        }

        // (b) Non-2FA direct sign-in preserves spd["t"] intact.
        MockGsaBackend directBackend = new MockGsaBackend(
                "direct@example.com".toCharArray(), "DirectPass!1".toCharArray(),
                leafCertHash, sk, "neg1-c", "spd-c", false, true, null);
        directBackend.spdTokens = staleTokens;
        try (AppleGsaAuthSession session = newSession(directBackend, () -> 1_760_000_000_000L)) {
            AppleGsaAuthSession.AuthOutcome out =
                    session.beginSignIn("direct@example.com".toCharArray(), "DirectPass!1".toCharArray());
            assertTrue(out instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            AppleAccountVaultCodec.SanitizedStatus st = ((AppleGsaAuthSession.AuthOutcome.Authenticated) out).status();
            assertTrue(st.hasPlt());
            assertTrue(st.hasIdmsData());
            assertTrue(st.hasPet());
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null);
                 AppleAccountVaultCodec.TokenEntry plt = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_PLT);
                 AppleAccountVaultCodec.TokenEntry idms = rec.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA)) {
                assertNotNull(plt);
                assertNotNull(idms);
                assertEquals("stale-pre2fa-plt", new String(plt.valueUtf8(), StandardCharsets.UTF_8));
                assertEquals("stale-pre2fa-idmsdata", new String(idms.valueUtf8(), StandardCharsets.UTF_8));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 8. Issue #64 GSA Harvesting, Storefront Vault Compat & apptokens Retry
    // -------------------------------------------------------------------------

    @Test
    public void decodeSingleTokenHeaderAndExpandedDsidPetStorefrontHarvesting() throws Exception {
        // decodeSingleTokenHeader: no colon, <val>:<duration>[:<cts>], com.apple.*:<val>:<lt>, <altDsid>:<val>:<lt>
        assertEquals("raw-pet-token", new String(
                AppleGsaResponseHarvester.decodeSingleTokenHeader(
                        Base64.getEncoder().encodeToString("raw-pet-token".getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        assertEquals("pet-val-1", new String(
                AppleGsaResponseHarvester.decodeSingleTokenHeader(
                        Base64.getEncoder().encodeToString("pet-val-1:600".getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        assertEquals("pet-val-2", new String(
                AppleGsaResponseHarvester.decodeSingleTokenHeader(
                        Base64.getEncoder().encodeToString("pet-val-2:600:1760000000".getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        assertEquals("pet-val-3", new String(
                AppleGsaResponseHarvester.decodeSingleTokenHeader(
                        Base64.getEncoder().encodeToString("com.apple.gs.idms.pet:pet-val-3:600".getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        assertEquals("pet-secret-val", new String(
                AppleGsaResponseHarvester.decodeSingleTokenHeader(
                        Base64.getEncoder().encodeToString("001234-5678:pet-secret-val:600".getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        // Full 8192B token inside com.apple.gs.idms.pet:<8192B>:600 must NOT be rejected pre-split!
        String maxToken = "T".repeat(AppleAccountVaultCodec.MAX_FIELD_BYTES);
        byte[] decodedMax = AppleGsaResponseHarvester.decodeSingleTokenHeader(
                Base64.getEncoder().encodeToString(
                        ("com.apple.gs.idms.pet:" + maxToken + ":600").getBytes(StandardCharsets.UTF_8)));
        assertNotNull(decodedMax);
        assertEquals(AppleAccountVaultCodec.MAX_FIELD_BYTES, decodedMax.length);
        // Reject empty / whitespace-only / invalid base64 / >8192B extracted token
        assertNull(AppleGsaResponseHarvester.decodeSingleTokenHeader(""));
        assertNull(AppleGsaResponseHarvester.decodeSingleTokenHeader(
                Base64.getEncoder().encodeToString("   ".getBytes(StandardCharsets.UTF_8))));
        assertNull(AppleGsaResponseHarvester.decodeSingleTokenHeader("!!!not-b64!!!"));
        assertNull(AppleGsaResponseHarvester.decodeSingleTokenHeader(
                Base64.getEncoder().encodeToString(("T".repeat(AppleAccountVaultCodec.MAX_FIELD_BYTES + 1))
                        .getBytes(StandardCharsets.UTF_8))));

        // Expanded DSID validation rejects <=0 sentinels & non-digits, accepts positive String/Long/byte[]
        assertNull(AppleGsaResponseHarvester.extractValidatedDsid("0"));
        assertNull(AppleGsaResponseHarvester.extractValidatedDsid("-1"));
        assertNull(AppleGsaResponseHarvester.extractValidatedDsid(Long.valueOf(0L)));
        assertNull(AppleGsaResponseHarvester.extractValidatedDsid(Long.valueOf(-5L)));
        assertNull(AppleGsaResponseHarvester.extractValidatedDsid("12a34"));
        assertEquals("987654321", new String(
                AppleGsaResponseHarvester.extractValidatedDsid("  987654321 \n"), StandardCharsets.US_ASCII));
        assertEquals("424242", new String(
                AppleGsaResponseHarvester.extractValidatedDsid(Long.valueOf(424242L)), StandardCharsets.US_ASCII));

        // SPD harvesting: DsPrsId, direct PET fallback, storefrontID
        byte[] spdXml = BoundedXmlPlistParser.encodeXmlPlist(Map.of(
                "adsid", "ALT-SPD-1",
                "GsIdmsToken", "MASTER-1",
                "DsPrsId", "1122334455",
                "PET", "direct-spd-pet",
                "storefrontID", "143441-1,29"), 16 * 1024, 8, 128);
        try (AppleGsaResponseHarvester.HarvestedData h = new AppleGsaResponseHarvester.HarvestedData()) {
            AppleGsaResponseHarvester.extractVerifiedSpdInto(spdXml, h);
            assertEquals("1122334455", new String(h.dsidUtf8, StandardCharsets.US_ASCII));
            assertEquals("direct-spd-pet", new String(h.petTokenUtf8, StandardCharsets.UTF_8));
            assertEquals("143441-1,29", new String(h.storefrontUtf8, StandardCharsets.US_ASCII));
        }

        // Response header harvesting (X-Apple-I-DSID, X-Apple-I-Store-Front, X-Apple-PE-Token raw value)
        // AND sk-authenticated etMap precedence over unencrypted HTTP headers!
        Map<String, List<String>> hdrs = new LinkedHashMap<>();
        hdrs.put("X-Apple-I-DSID", List.of("555666777"));
        hdrs.put("X-Apple-I-Store-Front", List.of("143441-1,29"));
        hdrs.put("X-Apple-PE-Token", List.of(
                Base64.getEncoder().encodeToString("hdr-pet-val:600".getBytes(StandardCharsets.UTF_8))));
        try (AppleGsaHttpClient.HttpResponse resp =
                     new AppleGsaHttpClient.HttpResponse(200, hdrs, new byte[0], new byte[32]);
             AppleGsaResponseHarvester.HarvestedData h = new AppleGsaResponseHarvester.HarvestedData()) {
            AppleGsaResponseHarvester.harvestAppTokenExtras(
                    Map.of("personID", "999888777", "storefront", "143444-2,32"),
                    resp,
                    h);
            assertEquals("etMap dsid must take precedence over HTTP header",
                    "999888777", new String(h.dsidUtf8, StandardCharsets.US_ASCII));
            assertEquals("etMap storefront must take precedence over HTTP header",
                    "143444-2,32", new String(h.storefrontUtf8, StandardCharsets.US_ASCII));
            assertEquals("HTTP header PET preserved when etMap lacks PET",
                    "hdr-pet-val", new String(h.petTokenUtf8, StandardCharsets.UTF_8));
        }
    }

    @Test
    public void vaultRecordSupportsStorefrontRoundTripCopyWipeAndLegacyV1BackwardCompat() throws Exception {
        SecretKey key = new SecretKeySpec(new byte[32], "AES");
        byte[] iv = new byte[AppleAccountVaultCodec.IV_LENGTH];
        Arrays.fill(iv, (byte) 0x33);

        // 1. Legacy v1 vault without storefrontUtf8 decodes cleanly with null storefront
        try (AppleAccountVaultCodec.VaultRecord legacy = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                false,
                "legacy@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-LEGACY".getBytes(StandardCharsets.UTF_8),
                "123456".getBytes(StandardCharsets.UTF_8),
                "master-legacy".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null, null, null, null,
                Map.of())) {
            byte[] legacyPlain = AppleAccountVaultCodec.encodePlaintext(legacy);
            try (AppleAccountVaultCodec.VaultRecord decoded = AppleAccountVaultCodec.decodePlaintext(legacyPlain)) {
                assertNull(decoded.storefrontUtf8());
                assertEquals("legacy@icloud.test", new String(decoded.appleIdUtf8(), StandardCharsets.UTF_8));
            }
        }

        // 2. 22-arg VaultRecord round-trips storefrontUtf8 through seal/open & copy(), wipes on destroy()
        byte[] sf = "143441-1,29".getBytes(StandardCharsets.UTF_8);
        try (AppleAccountVaultCodec.VaultRecord rec = new AppleAccountVaultCodec.VaultRecord(
                AppleAccountVaultCodec.SCHEMA_VERSION,
                1_760_000_000_000L,
                "WATCH_DIRECT",
                "hsa2",
                false,
                "sf@icloud.test".getBytes(StandardCharsets.UTF_8),
                "ALT-SF".getBytes(StandardCharsets.UTF_8),
                "123456".getBytes(StandardCharsets.UTF_8),
                "master-sf".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, null, null, null, null, null, null,
                Map.of(),
                sf);
             AppleAccountVaultCodec.VaultRecord copied = rec.copy()) {
            assertArrayEquals(sf, copied.storefrontUtf8());
            byte[] sealed = AppleAccountVaultCodec.sealWithIv(rec, key, AppleAccountVaultCodec.DEFAULT_SCOPE, iv);
            try (AppleAccountVaultCodec.VaultRecord opened =
                         AppleAccountVaultCodec.open(sealed, key, AppleAccountVaultCodec.DEFAULT_SCOPE)) {
                assertArrayEquals(sf, opened.storefrontUtf8());
            }
            copied.destroy();
            assertNull(copied.storefrontUtf8());
        }
    }

    @Test
    public void fetchAppTokensRetries435436443AndHarvestsHeadersAndEtMapWithSkPrecedence() throws Exception {
        char[] user = "retry.apptokens@icloud.test".toCharArray();
        char[] pass = "RetryAppTokens!2026".toCharArray();
        byte[] certHash = DurableFileIo.newSha256().digest("mock-cert-retry".getBytes(StandardCharsets.US_ASCII));
        byte[] sk = new byte[32];
        Arrays.fill(sk, (byte) 0x6B);
        byte[] binCookie = new byte[]{0x10, 0x20, 0x30, 0x40};

        // Case 1: 435 URL switch -> single retry succeeds, harvests storefront/dsid/PET with sk precedence
        MockGsaBackend base = new MockGsaBackend(user, pass, certHash, sk, binCookie, binCookie, false, false, null);
        AtomicInteger appTokensAttempt = new AtomicInteger();
        AtomicInteger anisetteFetches = new AtomicInteger();
        long fixedNowMs = 1_760_000_000_000L;
        AppleGsaHttpClient.HttpTransport retryTransport = request -> {
            if ("/grandslam/GsService2".equals(request.uri().getPath())) {
                Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        request.body(), 64 * 1024, 16, 1024);
                Map<?, ?> req = (Map<?, ?>) root.get("Request");
                if ("apptokens".equals(req.get("o"))) {
                    int call = appTokensAttempt.incrementAndGet();
                    if (call == 1) {
                        byte[] resp435 = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of("Status", Map.of(
                                        "hsc", Long.valueOf(435L),
                                        "ec", Long.valueOf(0L),
                                        "X-Apple-I-Data", "switch-token-1"))),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp435, certHash);
                    }
                    if (call == 2) {
                        byte[] resp443 = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of("Status", Map.of(
                                        "hsc", Long.valueOf(443L),
                                        "ec", Long.valueOf(0L),
                                        "st", Long.valueOf((fixedNowMs / 1000L) + 120L)))),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp443, certHash);
                    }
                    // Attempt 3: succeeds with both HTTP headers (unencrypted) and encrypted etMap
                    try {
                        byte[] etPlain = BoundedXmlPlistParser.encodeXmlPlist(Map.of(
                                "storefrontID", "143441-1,29",
                                "t", Map.of(
                                        AppleAccountVaultCodec.TOKEN_PET,
                                        Map.of("token", "sk-authenticated-pet", "duration", Long.valueOf(600L)))),
                                16 * 1024, 8, 128);
                        byte[] iv16 = new byte[16];
                        Arrays.fill(iv16, (byte) 0x7C);
                        byte[] et = AppleGsaSrpClient.encryptAppTokensEtForTest(sk, iv16, etPlain);
                        byte[] respOk = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of(
                                        "Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)),
                                        "et", et)),
                                32 * 1024, 8, 128);
                        Map<String, List<String>> hdrs = Map.of(
                                "X-Apple-GS-Token", List.of(Base64.getEncoder().encodeToString(
                                        "com.apple.gs.idms.pet:spoofed-header-pet:600".getBytes(StandardCharsets.UTF_8))),
                                "X-Apple-I-Store-Front", List.of("999999-9,99"));
                        return new AppleGsaHttpClient.HttpResponse(200, hdrs, respOk, certHash);
                    } catch (GeneralSecurityException gse) {
                        throw new IOException(gse);
                    }
                }
            }
            return base.execute(request);
        };

        AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> {
                    anisetteFetches.incrementAndGet();
                    return new WatchAnisetteCodec.AnisetteData(
                            "MID".getBytes(StandardCharsets.UTF_8),
                            "OTP".getBytes(StandardCharsets.UTF_8),
                            42L);
                },
                null, null, "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> fixedNowMs, new SecureRandom(), retryTransport);
        try (AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            int beforeFetches = anisetteFetches.get();
            AppleAccountVaultCodec.SanitizedStatus st =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PET));
            assertTrue(st.hasPet());
            assertEquals("Expected 3 apptokens calls (435 -> 443 -> 200)", 3, appTokensAttempt.get());
            assertTrue("Expected URL switch lookup with idata=switch-token-1", base.sawUrlSwitchLookup);
            assertEquals("Expected clock offset persisted (+120_000ms)", 120_000L, session.serverClockOffsetMs());
            assertEquals("Expected fresh Anisette fetch on each apptokens attempt", 3, anisetteFetches.get() - beforeFetches);

            try (AppleAccountVaultCodec.VaultRecord exported = session.exportVaultRecord(null);
                 AppleAccountVaultCodec.TokenEntry petEntry = exported.copyServiceToken(AppleAccountVaultCodec.TOKEN_PET)) {
                assertNotNull(petEntry);
                assertEquals("sk-authenticated tokensMap must overwrite unencrypted X-Apple-GS-Token header",
                        "sk-authenticated-pet", new String(petEntry.valueUtf8(), StandardCharsets.UTF_8));
                assertEquals("sk-authenticated etMap storefront must overwrite unencrypted header",
                        "143441-1,29", new String(exported.storefrontUtf8(), StandardCharsets.US_ASCII));
            }
        }

        // Case 2: 436 stale Anisette single retry succeeds; double 435 exceeds retry limit cleanly.
        MockGsaBackend base436 = new MockGsaBackend(user, pass, certHash, sk, binCookie, binCookie, false, false, null);
        AtomicInteger calls436 = new AtomicInteger();
        AppleGsaHttpClient.HttpTransport transport436 = request -> {
            if ("/grandslam/GsService2".equals(request.uri().getPath())) {
                Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        request.body(), 64 * 1024, 16, 1024);
                Map<?, ?> req = (Map<?, ?>) root.get("Request");
                if ("apptokens".equals(req.get("o"))) {
                    int call = calls436.incrementAndGet();
                    if (call == 1) {
                        byte[] resp436 = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of("Status", Map.of(
                                        "hsc", Long.valueOf(436L), "ec", Long.valueOf(0L)))),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp436, certHash);
                    }
                    if (call >= 3) {
                        // Repeated 435 to verify retry cap throws SERVER_ERROR(435)
                        byte[] resp435 = BoundedXmlPlistParser.encodeXmlPlist(
                                Map.of("Response", Map.of("Status", Map.of(
                                        "hsc", Long.valueOf(435L),
                                        "ec", Long.valueOf(0L),
                                        "X-Apple-I-Data", "switch-token-1"))),
                                16 * 1024, 8, 128);
                        return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp435, certHash);
                    }
                }
            }
            return base436.execute(request);
        };
        AppleGsaAuthSession.Config cfg436 = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null, null, "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                () -> fixedNowMs, new SecureRandom(), transport436);
        try (AppleGsaAuthSession session = new AppleGsaAuthSession(cfg436)) {
            assertTrue(session.beginSignIn(user, pass) instanceof AppleGsaAuthSession.AuthOutcome.Authenticated);
            AppleAccountVaultCodec.SanitizedStatus okAfter436 =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(okAfter436.hasPassbookAuth());
            assertEquals(2, calls436.get());

            AppleGsaAuthSession.AuthException capErr = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PET)));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, capErr.errorCode());
            assertEquals(Integer.valueOf(435), capErr.httpStatusCode());
        }
    }

    @Test
    public void buddyMlTrustedDevice2faRetryUpgradeAppTokensFailClosedAndFallbacks() throws Exception {
        byte[] leafCertHash = DurableFileIo.newSha256().digest("buddyml-e2e-cert".getBytes(StandardCharsets.US_ASCII));
        byte[] initialSk = new byte[32];
        Arrays.fill(initialSk, (byte) 0x31);
        byte[] upgradedSk = new byte[32];
        Arrays.fill(upgradedSk, (byte) 0x89);
        byte[] upgradedEncSk = "upgraded-binary-enc-sk".getBytes(StandardCharsets.UTF_8);
        byte[] localDeviceUuid = "AABBCCDD-1111-4222-8333-444455556666".getBytes(StandardCharsets.UTF_8);

        WatchAccountsInfoCodec.WatchAkDevice watchDevice = new WatchAccountsInfoCodec.WatchAkDevice(
                "WATCH-UDID-BML".getBytes(StandardCharsets.UTF_8),
                null,
                "<Watch7,5> <watchOS;26.2;23S620> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null, "en_US", null, null, null, Long.valueOf(1L));

        AtomicReference<AppleGsaHttpClient.HttpResponse> nextBuddyMlTriggerResp = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpResponse> nextBuddyMlSubmitResp = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpRequest> lastTriggerReq = new AtomicReference<>();
        AtomicReference<AppleGsaHttpClient.HttpRequest> lastBuddyMlSubmitReq = new AtomicReference<>();
        AtomicReference<byte[]> lastBuddyMlSubmitBody = new AtomicReference<>();

        MockGsaBackend baseBackend = new MockGsaBackend(
                "buddyml.user@icloud.test".toCharArray(),
                "BuddyMlE2E!2026".toCharArray(),
                leafCertHash,
                initialSk,
                "neg1-bml-cookie",
                "spd-bml-cookie",
                true,
                true,
                "idms-from-spd");
        baseBackend.appTokensSkOverride = upgradedSk;

        AppleGsaHttpClient.HttpTransport transport = req -> {
            String path = req.uri().getPath();
            if ("/auth/verify/trusteddevice".equals(path)) {
                lastTriggerReq.set(new AppleGsaHttpClient.HttpRequest(
                        req.method(), req.uri(), req.policy(), req.headers(),
                        req.contentType(), req.body(), req.maxResponseBytes()));
                AppleGsaHttpClient.HttpResponse custom = nextBuddyMlTriggerResp.getAndSet(null);
                if (custom != null) {
                    return custom;
                }
                return baseBackend.execute(req);
            }
            if (path.startsWith("/auth/verify/trusteddevice/")) {
                byte[] bodyCopy = req.body();
                lastBuddyMlSubmitBody.set(bodyCopy);
                lastBuddyMlSubmitReq.set(new AppleGsaHttpClient.HttpRequest(
                        req.method(), req.uri(), req.policy(), req.headers(),
                        req.contentType(), bodyCopy, req.maxResponseBytes()));
                AppleGsaHttpClient.HttpResponse custom = nextBuddyMlSubmitResp.getAndSet(null);
                if (custom != null) {
                    return custom;
                }
                throw new IOException("No scripted BuddyML submit response for " + req.uri());
            }
            return baseBackend.execute(req);
        };

        // (a) Trigger -> (b) wrong-code retries (continue + refreshed pinView, none + alert-only,
        //     409 + read without header harvest) -> (c) valid code + 3-header upgrade -> fetchAppTokens
        try (AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                     AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                     () -> new WatchAnisetteCodec.AnisetteData(
                             "MID-BML".getBytes(StandardCharsets.UTF_8),
                             "OTP-BML".getBytes(StandardCharsets.UTF_8),
                             17106176L),
                     null,
                     watchDevice,
                     localDeviceUuid,
                     null, "en_US", "America/New_York", false,
                     () -> 1_736_899_200_000L, // 2025-01-15T00:00:00Z -> EST (-18000)
                     new SecureRandom(),
                     transport);
             AppleGsaAuthSession session = new AppleGsaAuthSession(cfg)) {
            assertTrue(session.beginSignIn(
                    "buddyml.user@icloud.test".toCharArray(),
                    "BuddyMlE2E!2026".toCharArray()) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);

            // Step (a): GET /auth/verify/trusteddevice returning BuddyML <pinView> + <serverInfo> + <updateInfo>
            byte[] initialBuddyMl = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                    + "<xmlui>"
                    + "<page><pinView id=\"securityCode\" "
                    + "url=\"/auth/verify/trusteddevice/step1\" httpMethod=\"POST\" numberOfFields=\"6\"/></page>"
                    + "<serverInfo session=\"srv-tok-1\"/>"
                    + "<updateInfo step=\"1\"/>"
                    + "</xmlui>").getBytes(StandardCharsets.UTF_8);
            nextBuddyMlTriggerResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of("X-Apple-I-Cont-1", List.of("cont-val-1")), initialBuddyMl, leafCertHash));

            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
            assertEquals("buddyMlPinView", session.lastTrustedChallengeKind());
            assertTrue(session.hasBuddyMlChallenge());
            assertTrue(session.hasBuddyMlServerInfo());

            AppleGsaHttpClient.HttpRequest trig = lastTriggerReq.get();
            assertEquals("GET", trig.method());
            assertEquals(List.of("application/x-buddyml"), trig.headers().get("Accept"));
            assertNull(trig.headers().get("Content-Type"));
            assertNull(trig.contentType());
            assertEquals(List.of("-18000"), trig.headers().get("X-Apple-I-TimeZone-Offset"));
            assertEquals(List.of("true"), trig.headers().get("X-Apple-I-PRK-Gen"));
            assertEquals(List.of("true"), trig.headers().get("X-Apple-I-ICSCREC"));

            // Step (b1): Wrong code -> HTTP 200 + X-Apple-AK-Action: continue + retry <xmlui> with
            //            <alert> + refreshed <pinView>/<serverInfo>/<updateInfo> + X-Apple-I-Cont-2.
            byte[] retryRefreshedXml = ("<xmlui>"
                    + "<alert message=\"Incorrect Verification Code\"/>"
                    + "<page><pinView id=\"code\" url=\"/auth/verify/trusteddevice/step2\" httpMethod=\"POST\"/></page>"
                    + "<serverInfo session=\"srv-tok-2\"/>"
                    + "<updateInfo step=\"2\"/>"
                    + "</xmlui>").getBytes(StandardCharsets.UTF_8);
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200,
                    Map.of(
                            "X-Apple-AK-Action", List.of("continue"),
                            "X-Apple-I-Cont-2", List.of("cont-val-2")),
                    retryRefreshedXml,
                    leafCertHash));

            AppleGsaAuthSession.AuthException retry1 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("000000".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, retry1.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());
            assertEquals("buddyMl", session.lastSubmitMode());
            assertEquals("continue", session.lastAkAction());
            assertTrue(session.hasBuddyMlChallenge());

            // Verify first postback carried step=1, securityCode=000000, serverInfo={session=srv-tok-1}, cont-1.
            AppleGsaHttpClient.HttpRequest sub1 = lastBuddyMlSubmitReq.get();
            assertEquals(URI.create("https://gsa.apple.com/auth/verify/trusteddevice/step1"), sub1.uri());
            assertEquals(List.of("cont-val-1"), sub1.headers().get("X-Apple-I-Cont-1"));
            Map<?, ?> postback1 = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    lastBuddyMlSubmitBody.get(), 16 * 1024, 8, 128);
            assertEquals("1", postback1.get("step"));
            assertEquals("000000", postback1.get("securityCode"));
            assertEquals(Map.of("session", "srv-tok-1"), postback1.get("serverInfo"));

            // Step (b2): Wrong code -> HTTP 200 with ABSENT X-Apple-AK-Action ("none") + alert-only <xmlui>.
            //            MUST stay AWAITING_SECOND_FACTOR and KEEP previous activeBuddyMlChallenge (step2 / srv-tok-2)!
            byte[] alertOnlyXml = "<xmlui><alert message=\"Try again\"/></xmlui>"
                    .getBytes(StandardCharsets.UTF_8);
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), alertOnlyXml, leafCertHash));
            AppleGsaAuthSession.AuthException retry2 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("111111".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, retry2.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());
            assertEquals("none", session.lastAkAction());
            assertTrue(session.hasBuddyMlChallenge());

            // Step (b3): HTTP 409 + X-Apple-AK-Action: read + alert-only <xmlui> + forged 3 master headers
            //            on non-2xx -> MUST NOT harvest token headers and MUST stay AWAITING_SECOND_FACTOR!
            LinkedHashMap<String, List<String>> non2xxWithForgedUpgrade = new LinkedHashMap<>();
            non2xxWithForgedUpgrade.put("X-Apple-AK-Action", List.of("read"));
            non2xxWithForgedUpgrade.put("X-Apple-Identity-Token",
                    List.of(Base64.getEncoder().encodeToString(
                            "com.apple.gs.idms:forged-non2xx-token:86400".getBytes(StandardCharsets.UTF_8))));
            non2xxWithForgedUpgrade.put("X-Apple-Session-Key",
                    List.of(Base64.getEncoder().encodeToString(upgradedSk)));
            non2xxWithForgedUpgrade.put("X-Apple-Encrypted-Session-Key",
                    List.of(Base64.getEncoder().encodeToString(upgradedEncSk)));
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    409, non2xxWithForgedUpgrade, alertOnlyXml, leafCertHash));
            AppleGsaAuthSession.AuthException retry409 = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    () -> session.submitTrustedDeviceCode("222222".toCharArray()));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, retry409.errorCode());
            assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());
            assertEquals("read", session.lastAkAction());
            assertFalse(session.lastMasterTokenUpgraded());

            // Step (c): Valid code -> POST /step2 with refreshed serverInfo/updateInfo + X-Apple-I-Cont-2
            //           + no proxied headers -> HTTP 200 + X-Apple-AK-Action: complete + all 3 master headers!
            LinkedHashMap<String, List<String>> upgradeHeaders = new LinkedHashMap<>();
            upgradeHeaders.put("X-Apple-AK-Action", List.of("complete"));
            upgradeHeaders.put("X-Apple-Identity-Token",
                    List.of(Base64.getEncoder().encodeToString(
                            "com.apple.gs.idms:gs-master-buddyml-upgraded:86400".getBytes(StandardCharsets.UTF_8))));
            upgradeHeaders.put("X-Apple-Session-Key",
                    List.of(Base64.getEncoder().encodeToString(upgradedSk)));
            upgradeHeaders.put("X-Apple-Encrypted-Session-Key",
                    List.of(Base64.getEncoder().encodeToString(upgradedEncSk)));
            upgradeHeaders.put("X-Apple-AK-Auth-Type", List.of("HSA2"));
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, upgradeHeaders, new byte[0], leafCertHash));

            int srpCompleteBefore = baseBackend.completeCalls.get();
            AppleGsaAuthSession.AuthOutcome.Authenticated authed =
                    session.submitTrustedDeviceCode("654321".toCharArray());
            assertEquals("Must NOT re-run SRP complete", srpCompleteBefore, baseBackend.completeCalls.get());
            assertTrue(authed.status().signedIn());
            assertEquals(AppleGsaAuthSession.State.AUTHENTICATED, session.state());
            assertTrue(session.lastMasterTokenUpgraded());
            assertTrue(session.sessionCookieIsBinary());
            assertFalse("Active BuddyML challenge must be wiped on AUTHENTICATED",
                    session.hasBuddyMlChallenge());
            assertEquals("buddyMl", session.lastSubmitMode());
            assertEquals("complete", session.lastAkAction());

            // Inspect wire request sent for valid BuddyML postback.
            AppleGsaHttpClient.HttpRequest subFinal = lastBuddyMlSubmitReq.get();
            assertEquals("POST", subFinal.method());
            assertEquals(URI.create("https://gsa.apple.com/auth/verify/trusteddevice/step2"), subFinal.uri());
            assertEquals(List.of("application/x-buddyml"), subFinal.headers().get("Accept"));
            assertEquals("application/x-plist", subFinal.contentType());
            assertNull("Content-Type must not be duplicated in headers map",
                    subFinal.headers().get("Content-Type"));
            assertEquals(List.of("cont-val-2"), subFinal.headers().get("X-Apple-I-Cont-2"));
            for (String hKey : subFinal.headers().keySet()) {
                assertFalse("BuddyML submit must omit proxied headers: " + hKey,
                        hKey.toLowerCase(java.util.Locale.ROOT).contains("proxied"));
            }
            Map<?, ?> postbackFinal = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    lastBuddyMlSubmitBody.get(), 16 * 1024, 8, 128);
            assertEquals("2", postbackFinal.get("step"));
            assertEquals("654321", postbackFinal.get("code"));
            assertEquals(Map.of("session", "srv-tok-2"), postbackFinal.get("serverInfo"));

            // Step (c2): fetchAppTokens succeeds using upgraded (t, upgradedSk, binary upgradedEncSk)!
            AppleAccountVaultCodec.SanitizedStatus afterAppTokens =
                    session.fetchAppTokens(List.of(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH));
            assertTrue(afterAppTokens.hasPassbookAuth());
            assertTrue(baseBackend.lastAppTokensCookie instanceof byte[]);
            assertArrayEquals(upgradedEncSk, (byte[]) baseBackend.lastAppTokensCookie);
            try (AppleAccountVaultCodec.VaultRecord rec = session.exportVaultRecord(null)) {
                assertEquals("gs-master-buddyml-upgraded",
                        new String(rec.gsIdmsTokenUtf8(), StandardCharsets.UTF_8));
                assertArrayEquals(upgradedSk, rec.sessionKeySk());
                assertArrayEquals(upgradedEncSk, rec.sessionCookieC());
            }

            // Step (d): Fail-closed checks for cancel, teardown, delete, start-icsc, mk-validation,
            //           non-final intermediate <xmlui>, 200 HTML, 200 EMPTY+continue, and unsafe <pinView>.
            for (String termAction : List.of("cancel", "teardown", "delete")) {
                assertTrue(session.beginSignIn(
                        "buddyml.user@icloud.test".toCharArray(),
                        "BuddyMlE2E!2026".toCharArray()) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
                nextBuddyMlTriggerResp.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of(), initialBuddyMl, leafCertHash));
                session.triggerTrustedDeviceChallenge();
                assertTrue(session.hasBuddyMlChallenge());

                LinkedHashMap<String, List<String>> termHdrs = new LinkedHashMap<>(upgradeHeaders);
                termHdrs.put("X-Apple-AK-Action", List.of(termAction));
                nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                        200, termHdrs, new byte[0], leafCertHash));
                AppleGsaAuthSession.AuthException termErr = assertThrows(
                        AppleGsaAuthSession.AuthException.class,
                        () -> session.submitTrustedDeviceCode("654321".toCharArray()));
                assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, termErr.errorCode());
                assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());
                assertFalse("Terminated action " + termAction + " must clear BuddyML challenge",
                        session.hasBuddyMlChallenge());
                assertEquals(termAction, session.lastAkAction());
            }

            assertTrue(session.beginSignIn(
                    "buddyml.user@icloud.test".toCharArray(),
                    "BuddyMlE2E!2026".toCharArray()) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            // Unsafe <pinView> on trigger fails closed with PROTOCOL_ERROR.
            nextBuddyMlTriggerResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(),
                    "<xmlui><page><pinView id=\"code\" url=\"https://evil.example/steal\"/></page></xmlui>"
                            .getBytes(StandardCharsets.UTF_8),
                    leafCertHash));
            AppleGsaAuthSession.AuthException unsafeTrig = assertThrows(
                    AppleGsaAuthSession.AuthException.class,
                    session::triggerTrustedDeviceChallenge);
            assertEquals(AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, unsafeTrig.errorCode());

            // Valid BuddyML challenge for remaining fail-closed submit checks.
            nextBuddyMlTriggerResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), initialBuddyMl, leafCertHash));
            session.triggerTrustedDeviceChallenge();

            for (String followUpAction : List.of("start-icsc", "mk-validation")) {
                nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                        200, Map.of("X-Apple-AK-Action", List.of(followUpAction)),
                        "<xmlui><page><label>ICSC</label></page></xmlui>".getBytes(StandardCharsets.UTF_8),
                        leafCertHash));
                AppleGsaAuthSession.AuthException err = assertThrows(
                        AppleGsaAuthSession.AuthException.class,
                        () -> session.submitTrustedDeviceCode("654321".toCharArray()));
                assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, err.errorCode());
                assertEquals(AppleGsaAuthSession.State.AWAITING_SECOND_FACTOR, session.state());
            }

            // Non-final intermediate <xmlui> (no alert, no pinView, no upgrade) -> fail closed.
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of("X-Apple-AK-Action", List.of("continue")),
                    "<xmlui><page><label>Wait</label></page></xmlui>".getBytes(StandardCharsets.UTF_8),
                    leafCertHash));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR,
                    assertThrows(AppleGsaAuthSession.AuthException.class,
                            () -> session.submitTrustedDeviceCode("654321".toCharArray())).errorCode());

            // 200 HTML (OTHER, non-xmlui) without upgrade -> fail closed.
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(),
                    "<html><body>Unexpected login page</body></html>".getBytes(StandardCharsets.UTF_8),
                    leafCertHash));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR,
                    assertThrows(AppleGsaAuthSession.AuthException.class,
                            () -> session.submitTrustedDeviceCode("654321".toCharArray())).errorCode());

            // 200 EMPTY with explicit X-Apple-AK-Action: continue and no upgrade -> fail closed.
            nextBuddyMlSubmitResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of("X-Apple-AK-Action", List.of("continue")),
                    new byte[0], leafCertHash));
            assertEquals(AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR,
                    assertThrows(AppleGsaAuthSession.AuthException.class,
                            () -> session.submitTrustedDeviceCode("654321".toCharArray())).errorCode());

            // Step (e1): Fallback to SMS clears activeBuddyMlChallenge & resets/updates lastAkAction.
            assertTrue(session.hasBuddyMlChallenge());
            assertNotNull(session.submitSmsCode(1, "654321".toCharArray()));
            assertFalse("SMS fallback must wipe activeBuddyMlChallenge", session.hasBuddyMlChallenge());
            assertEquals("smsJson", session.lastSubmitMode());
            assertEquals("none", session.lastAkAction());

            // Step (e2): When trigger returns JSON/empty (no pinView), submitTrustedDeviceCode uses /validate!
            assertTrue(session.beginSignIn(
                    "buddyml.user@icloud.test".toCharArray(),
                    "BuddyMlE2E!2026".toCharArray()) instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired);
            nextBuddyMlTriggerResp.set(new AppleGsaHttpClient.HttpResponse(
                    200, Map.of(), new byte[0], leafCertHash));
            assertEquals(List.of(), session.triggerTrustedDeviceChallenge());
            assertEquals("empty", session.lastTrustedChallengeKind());
            assertFalse(session.hasBuddyMlChallenge());
            assertNotNull(session.submitTrustedDeviceCode("654321".toCharArray()));
            assertEquals("validateCode", session.lastSubmitMode());
            assertEquals("none", session.lastAkAction());
            assertEquals("POST", baseBackend.lastValidateMethod);
        } finally {
            watchDevice.destroy();
            BridgeCodecSupport.wipe(localDeviceUuid);
            BridgeCodecSupport.wipe(initialSk);
            BridgeCodecSupport.wipe(upgradedSk);
            BridgeCodecSupport.wipe(upgradedEncSk);
            BridgeCodecSupport.wipe(leafCertHash);
        }
    }

    // -------------------------------------------------------------------------
    // Test Helpers & Synthetic SRP/GSA Backend
    // -------------------------------------------------------------------------

    private static AppleGsaAuthSession newSession(
            MockGsaBackend backend, java.util.function.LongSupplier clock) {
        AppleGsaAuthSession.Config cfg = new AppleGsaAuthSession.Config(
                AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT,
                () -> new WatchAnisetteCodec.AnisetteData(
                        "MID".getBytes(StandardCharsets.UTF_8),
                        "OTP".getBytes(StandardCharsets.UTF_8),
                        42L),
                null,
                null,
                "LOCAL-UUID".getBytes(StandardCharsets.UTF_8),
                null, null, null, false,
                clock, new SecureRandom(), backend);
        return new AppleGsaAuthSession(cfg);
    }

    private static void verifyFullSrpVector(
            char[] user,
            char[] pass,
            String protocol,
            byte[] salt,
            int iterations,
            boolean useSaslPrep,
            boolean disregardCb,
            byte[] sc,
            int serverPrivateInt) throws Exception {
        byte[] clientPriv = new byte[32];
        Arrays.fill(clientPriv, (byte) 0x3A);
        try (AppleGsaSrpClient.SrpExchange ex =
                     AppleGsaSrpClient.SrpExchange.startWithPrivateKeyForTest(clientPriv)) {
            SyntheticSrpServer server = new SyntheticSrpServer(
                    user, pass, protocol, salt, iterations, useSaslPrep, BigInteger.valueOf(serverPrivateInt));
            byte[] m1 = ex.processChallenge(user, pass, protocol, salt, iterations, useSaslPrep, server.publicB());
            byte[] spdPlain = BoundedXmlPlistParser.encodeXmlPlist(
                    Map.of("adsid", "001-ADSID", "GsIdmsToken", "master-1"), 4096, 8, 64);
            SyntheticSrpServer.CompleteResult res = server.complete(
                    ex.publicKeyA2k(), m1, spdPlain, List.of("s2k", "s2k_fo"), disregardCb, sc);
            byte[] decrypted = ex.verifyServerAndDecryptSpd(
                    res.m2, res.np, res.spd, List.of("s2k", "s2k_fo"), disregardCb, protocol, sc);
            assertArrayEquals(spdPlain, decrypted);
        }
    }

    private static BigInteger computeExpectedX(byte[] salt, byte[] derivedKey) {
        MessageDigest mdInner = DurableFileIo.newSha256();
        mdInner.update((byte) ':');
        mdInner.update(derivedKey);
        byte[] inner = mdInner.digest();
        MessageDigest mdX = DurableFileIo.newSha256();
        mdX.update(salt);
        mdX.update(inner);
        return new BigInteger(1, mdX.digest());
    }

    private static byte[] pad32(BigInteger value) {
        byte[] raw = value.toByteArray();
        int off = (raw.length > 1 && raw[0] == 0) ? 1 : 0;
        int len = raw.length - off;
        byte[] out = new byte[32];
        System.arraycopy(raw, off, out, 32 - len, len);
        return out;
    }

    private static String computeUpperSha256Hex(byte[] input) {
        return DurableFileIo.toLowerHex(DurableFileIo.newSha256().digest(input)).toUpperCase(java.util.Locale.ROOT);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** Builds a valid binary plist00 containing a shared diamond DAG of {@code levels} array nodes. */
    private static byte[] buildDiamondDagBplist(int levels) throws IOException {
        int objCount = levels + 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        int[] offsets = new int[objCount];
        for (int i = 0; i < levels; i++) {
            offsets[i] = out.size();
            out.write(0xA2); // 2-element array
            out.write(i + 1);
            out.write(i + 1);
        }
        offsets[levels] = out.size();
        out.write(0x48); // 8-byte data leaf
        out.write(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});

        int offsetTableStart = out.size();
        for (int off : offsets) {
            out.write((off >>> 8) & 0xFF);
            out.write(off & 0xFF);
        }
        // 32-byte trailer: 6 unused, offsetSize=2, refSize=1, objCount, topObject=0, offsetTableStart
        for (int i = 0; i < 6; i++) out.write(0);
        out.write(2);
        out.write(1);
        writeBe64(out, objCount);
        writeBe64(out, 0);
        writeBe64(out, offsetTableStart);
        return out.toByteArray();
    }

    private static void writeBe64(ByteArrayOutputStream out, long v) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((v >>> shift) & 0xFF));
        }
    }

    private static final class SyntheticSrpServer {
        final String protocol;
        final byte[] salt;
        final int iterations;
        final boolean useSaslPrep;
        final byte[] uNorm;
        final BigInteger v;
        final BigInteger b;
        final BigInteger bigB;
        byte[] sessionKeyK;

        record CompleteResult(byte[] m2, byte[] np, byte[] spd) { }

        SyntheticSrpServer(
                char[] user,
                char[] pass,
                String protocol,
                byte[] salt,
                int iterations,
                boolean useSaslPrep,
                BigInteger b) {
            this.protocol = protocol;
            this.salt = salt.clone();
            this.iterations = iterations;
            this.useSaslPrep = useSaslPrep;
            this.uNorm = AppleGsaSrpClient.normalizeUsername(user, useSaslPrep);
            byte[] derived = AppleGsaSrpClient.derivePasswordKey(pass, protocol, salt, iterations, useSaslPrep);
            BigInteger x = computeExpectedX(salt, derived);
            this.v = AppleGsaSrpClient.G.modPow(x, AppleGsaSrpClient.N);
            this.b = b;
            this.bigB = AppleGsaSrpClient.multiplierK().multiply(v)
                    .add(AppleGsaSrpClient.G.modPow(b, AppleGsaSrpClient.N))
                    .mod(AppleGsaSrpClient.N);
        }

        byte[] publicB() {
            return AppleGsaSrpClient.pad256(bigB);
        }

        CompleteResult complete(
                byte[] clientA2k,
                byte[] clientM1,
                byte[] spdPlain,
                List<String> offeredProtocols,
                boolean disregardCb,
                byte[] sc) throws GeneralSecurityException {
            BigInteger bigA = new BigInteger(1, clientA2k);
            byte[] padA = AppleGsaSrpClient.pad256(bigA);
            byte[] padB = AppleGsaSrpClient.pad256(bigB);
            MessageDigest mdU = DurableFileIo.newSha256();
            mdU.update(padA);
            mdU.update(padB);
            BigInteger u = new BigInteger(1, mdU.digest());
            BigInteger sharedS = bigA.multiply(v.modPow(u, AppleGsaSrpClient.N))
                    .mod(AppleGsaSrpClient.N)
                    .modPow(b, AppleGsaSrpClient.N);
            byte[] padS = AppleGsaSrpClient.pad256(sharedS);
            sessionKeyK = DurableFileIo.newSha256().digest(padS);

            MessageDigest mdM1 = DurableFileIo.newSha256();
            mdM1.update(AppleGsaSrpClient.copyHashNXorHashG());
            mdM1.update(DurableFileIo.newSha256().digest(uNorm));
            mdM1.update(salt);
            mdM1.update(padA);
            mdM1.update(padB);
            mdM1.update(sessionKeyK);
            byte[] expectedM1 = mdM1.digest();
            if (!MessageDigest.isEqual(expectedM1, clientM1)) {
                throw new GeneralSecurityException("Synthetic server M1 mismatch");
            }
            MessageDigest mdM2 = DurableFileIo.newSha256();
            mdM2.update(padA);
            mdM2.update(clientM1);
            mdM2.update(sessionKeyK);
            byte[] m2 = mdM2.digest();
            byte[] spd = AppleGsaSrpClient.encryptSpdForTest(sessionKeyK, spdPlain);
            byte[] np = AppleGsaSrpClient.computeNegotiationProofForTest(
                    sessionKeyK, offeredProtocols, disregardCb, protocol, spd, sc);
            return new CompleteResult(m2, np, spd);
        }
    }

    private static final class MockGsaBackend implements AppleGsaHttpClient.HttpTransport {
        private final char[] user;
        private final char[] pass;
        private final byte[] leafCertHash;
        private final byte[] sk;
        private final Object neg1Cookie;
        private final Object spdCookie;
        private final boolean require2fa;
        private final boolean emitCommaOnlyGsToken;
        private final String spdIdmsData;

        final AtomicInteger totalCalls = new AtomicInteger();
        final AtomicInteger completeCalls = new AtomicInteger();
        Map<String, List<String>> lastInitHeaders;
        Map<?, ?> lastInitCpd;
        Object lastCompleteCookie;
        byte[] lastCompleteSc;
        String lastValidateMethod;
        Map<String, List<String>> lastValidateHeaders;
        String lastValidateIdmsData;
        String lastSmsRequestMethod;
        Object lastAppTokensCookie;
        boolean sawUrlSwitchLookup;
        int injectInitHscOnce;
        long clockSkewServerSeconds;
        Long injectCompleteError;
        boolean omitSpdInComplete;
        boolean smsErrorAsString = true;
        Long nextAppTokensError;
        AppleGsaHttpClient.HttpResponse overrideValidateResponse;
        AppleGsaHttpClient.HttpResponse overrideAppTokensResponse;
        Map<String, List<String>> overrideAuthHeaders;
        byte[] appTokensSkOverride;
        boolean omitDsidInSpd;
        Map<String, Object> spdTokens;
        String spdDirectPet;
        String overrideSmsRequestBody;
        String overrideSmsSubmitBody;

        private SyntheticSrpServer currentSrp;
        private byte[] lastA2k;

        MockGsaBackend(
                char[] user,
                char[] pass,
                byte[] leafCertHash,
                byte[] sk,
                Object neg1Cookie,
                Object spdCookie,
                boolean require2fa,
                boolean emitCommaOnlyGsToken,
                String spdIdmsData) {
            this.user = user.clone();
            this.pass = pass.clone();
            this.leafCertHash = leafCertHash.clone();
            this.sk = sk.clone();
            this.neg1Cookie = neg1Cookie;
            this.spdCookie = spdCookie;
            this.require2fa = require2fa;
            this.emitCommaOnlyGsToken = emitCommaOnlyGsToken;
            this.spdIdmsData = spdIdmsData;
        }

        @Override
        public AppleGsaHttpClient.HttpResponse execute(AppleGsaHttpClient.HttpRequest request)
                throws IOException {
            totalCalls.incrementAndGet();
            String path = request.uri().getPath();
            String query = request.uri().getRawQuery();

            if (path.startsWith("/grandslam/GsService2/lookup/v2")) {
                if (query != null && query.contains("idata=switch-token-1")) {
                    sawUrlSwitchLookup = true;
                }
                byte[] bag = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("urls", Map.of(
                                "gsService", Map.of("url", "https://gsa.apple.com/grandslam/GsService2"),
                                "validateCode", Map.of("url", "https://gsa.apple.com/grandslam/GsService2/validate"),
                                "secondaryAuth", Map.of("url", "https://gsa.apple.com/auth"),
                                "trustedDeviceSecondaryAuth", Map.of("url", "https://gsa.apple.com/auth/verify/trusteddevice"))),
                        16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), bag, leafCertHash);
            }

            if ("/grandslam/GsService2".equals(path)) {
                return handleGsService(request);
            }
            if ("/auth".equals(path) || "/auth/verify/trusteddevice".equals(path)) {
                byte[] json = ("{\"trustedPhoneNumbers\":["
                        + "{\"id\":1,\"numberWithDialCode\":\"••• ••• 1234\",\"pushMode\":\"sms\"},"
                        + "{\"id\":\"2\",\"obfuscatedNumber\":\"••• ••• 5678\",\"pushMode\":\"sms\"}"
                        + "]}").getBytes(StandardCharsets.UTF_8);
                Map<String, List<String>> authHeaders = overrideAuthHeaders != null
                        ? overrideAuthHeaders
                        : Map.of("X-Apple-I-Cont-Token", List.of("cont-token-alpha"));
                overrideAuthHeaders = null;
                return new AppleGsaHttpClient.HttpResponse(
                        200,
                        authHeaders,
                        json,
                        leafCertHash);
            }
            if ("/grandslam/GsService2/validate".equals(path)) {
                return handleValidateCode(request);
            }
            if ("/auth/verify/phone".equals(path)) {
                lastSmsRequestMethod = request.method();
                String smsReqBody = (overrideSmsRequestBody != null && !overrideSmsRequestBody.isEmpty())
                        ? overrideSmsRequestBody
                        : "{}";
                return new AppleGsaHttpClient.HttpResponse(
                        200,
                        Map.of("X-Apple-I-Cont-Sms", List.of("cont-sms-1")),
                        smsReqBody.getBytes(StandardCharsets.UTF_8),
                        leafCertHash);
            }
            if ("/auth/verify/phone/securitycode".equals(path)) {
                return handleSmsSubmit(request);
            }
            throw new IOException("Unexpected mock path: " + path);
        }

        private AppleGsaHttpClient.HttpResponse handleGsService(AppleGsaHttpClient.HttpRequest request)
                throws IOException {
            Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    request.body(), 64 * 1024, 16, 1024);
            Map<?, ?> req = (Map<?, ?>) root.get("Request");
            String op = (String) req.get("o");
            if ("init".equals(op)) {
                lastInitHeaders = request.headers();
                lastInitCpd = (Map<?, ?>) req.get("cpd");
                if (injectInitHscOnce != 0) {
                    int hsc = injectInitHscOnce;
                    injectInitHscOnce = 0;
                    LinkedHashMap<String, Object> status = new LinkedHashMap<>();
                    status.put("hsc", Long.valueOf(hsc));
                    status.put("ec", Long.valueOf(0L));
                    if (hsc == 435) {
                        status.put("X-Apple-I-Data", "switch-token-1");
                    } else if (hsc == 443) {
                        status.put("st", Long.valueOf(clockSkewServerSeconds));
                    }
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", status)), 16 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                }

                lastA2k = (byte[]) req.get("A2k");
                byte[] salt = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
                currentSrp = new SyntheticSrpServer(
                        user, pass, "s2k", salt, 1000, false, BigInteger.valueOf(4242));
                LinkedHashMap<String, Object> respDict = new LinkedHashMap<>();
                respDict.put("Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)));
                respDict.put("sp", "s2k");
                respDict.put("s", salt);
                respDict.put("i", Long.valueOf(1000L));
                respDict.put("B", currentSrp.publicB());
                if (neg1Cookie != null) {
                    respDict.put("c", neg1Cookie);
                }
                byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", respDict), 16 * 1024, 8, 128);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
            }
            if ("complete".equals(op)) {
                completeCalls.incrementAndGet();
                lastCompleteCookie = req.get("c");
                lastCompleteSc = (byte[]) req.get("sc");
                if (injectCompleteError != null) {
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of(
                                    "ec", injectCompleteError,
                                    "sec", Long.valueOf(0L),
                                    "hsc", Long.valueOf(200L)))),
                            16 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                }
                if (omitSpdInComplete) {
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of(
                                    "ec", Long.valueOf(0L),
                                    "hsc", Long.valueOf(409L),
                                    "au", "secondaryAuth"))),
                            16 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                }

                LinkedHashMap<String, Object> spdMap = new LinkedHashMap<>();
                spdMap.put("adsid", "001234-ABCD");
                if (!omitDsidInSpd) {
                    spdMap.put("dsid", "987654321");
                }
                spdMap.put("GsIdmsToken", "gs-master-initial");
                spdMap.put("sk", sk);
                if (spdCookie != null) {
                    spdMap.put("c", spdCookie);
                }
                if (spdIdmsData != null) {
                    spdMap.put("idmsdata", spdIdmsData);
                }
                if (spdTokens != null) {
                    spdMap.put("t", spdTokens);
                }
                if (spdDirectPet != null) {
                    spdMap.put("PET", spdDirectPet);
                }
                byte[] spdPlain = BoundedXmlPlistParser.encodeXmlPlist(spdMap, 16 * 1024, 8, 128);
                try {
                    SyntheticSrpServer.CompleteResult res = currentSrp.complete(
                            lastA2k, (byte[]) req.get("M1"), spdPlain,
                            List.of("s2k", "s2k_fo"), false, leafCertHash);
                    LinkedHashMap<String, Object> status = new LinkedHashMap<>();
                    status.put("ec", Long.valueOf(0L));
                    status.put("hsc", Long.valueOf(require2fa ? 409L : 200L));
                    if (require2fa) {
                        status.put("au", "secondaryAuth");
                    }
                    LinkedHashMap<String, Object> respDict = new LinkedHashMap<>();
                    respDict.put("Status", status);
                    respDict.put("M2", res.m2);
                    respDict.put("np", res.np);
                    respDict.put("spd", res.spd);
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", respDict), 32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("Mock complete failed", gse);
                }
            }
            if ("apptokens".equals(op)) {
                lastAppTokensCookie = req.get("c");
                if (overrideAppTokensResponse != null) {
                    AppleGsaHttpClient.HttpResponse custom = overrideAppTokensResponse;
                    overrideAppTokensResponse = null;
                    return custom;
                }
                if (nextAppTokensError != null) {
                    Long err = nextAppTokensError;
                    nextAppTokensError = null;
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of("Status", Map.of("ec", err, "hsc", Long.valueOf(200L)))),
                            16 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                }
                try {
                    @SuppressWarnings("unchecked")
                    List<String> apps = (List<String>) req.get("app");
                    byte[] effectiveSk = appTokensSkOverride != null ? appTokensSkOverride : sk;
                    byte[] expected = AppleGsaSrpClient.computeAppTokensChecksum(
                            effectiveSk, ((String) req.get("u")).getBytes(StandardCharsets.UTF_8), apps);
                    if (!MessageDigest.isEqual(expected, (byte[]) req.get("checksum"))) {
                        throw new IOException("Mock apptokens checksum mismatch");
                    }
                    byte[] etPlain = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("t", Map.of(
                                    AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH,
                                    Map.of("token", "pb-auth-secret", "duration", Long.valueOf(7200L)))),
                            16 * 1024, 8, 128);
                    byte[] iv16 = new byte[16];
                    Arrays.fill(iv16, (byte) 0x5A);
                    byte[] et = AppleGsaSrpClient.encryptAppTokensEtForTest(effectiveSk, iv16, etPlain);
                    byte[] resp = BoundedXmlPlistParser.encodeXmlPlist(
                            Map.of("Response", Map.of(
                                    "Status", Map.of("ec", Long.valueOf(0L), "hsc", Long.valueOf(200L)),
                                    "et", et)),
                            32 * 1024, 8, 128);
                    return new AppleGsaHttpClient.HttpResponse(200, Map.of(), resp, leafCertHash);
                } catch (GeneralSecurityException gse) {
                    throw new IOException("Mock apptokens crypto failed", gse);
                }
            }
            throw new IOException("Unsupported mock GSA op: " + op);
        }

        private AppleGsaHttpClient.HttpResponse handleValidateCode(AppleGsaHttpClient.HttpRequest request)
                throws IOException {
            lastValidateMethod = request.method();
            lastValidateHeaders = request.headers();
            if ("POST".equals(request.method()) && request.body() != null) {
                Map<?, ?> root = (Map<?, ?>) BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                        request.body(), 16 * 1024, 8, 128);
                Map<?, ?> req = (Map<?, ?>) root.get("Request");
                lastValidateIdmsData = (String) req.get("idmsdata");
            } else {
                lastValidateIdmsData = null;
            }
            if (overrideValidateResponse != null) {
                AppleGsaHttpClient.HttpResponse custom = overrideValidateResponse;
                overrideValidateResponse = null;
                return custom;
            }
            String code = request.headers().get("security-code").get(0);
            if (!"654321".equals(code)) {
                byte[] errPlist = BoundedXmlPlistParser.encodeXmlPlist(
                        Map.of("Response", Map.of("Status", Map.of("ec", Long.valueOf(-21669L)))),
                        4096, 8, 64);
                return new AppleGsaHttpClient.HttpResponse(200, Map.of(), errPlist, leafCertHash);
            }
            return new AppleGsaHttpClient.HttpResponse(
                    200, post2faSuccessHeaders(), new byte[0], leafCertHash);
        }

        private AppleGsaHttpClient.HttpResponse handleSmsSubmit(AppleGsaHttpClient.HttpRequest request)
                throws IOException {
            Map<?, ?> json = (Map<?, ?>) AppleGsaHttpClient.decodeJsonBounded(request.body(), 4096, 64);
            Map<?, ?> scObj = (Map<?, ?>) json.get("securityCode");
            String code = (String) scObj.get("code");
            if (!"654321".equals(code)) {
                String body = smsErrorAsString
                        ? "{\"serviceErrors\":[{\"code\":\"-21669\",\"message\":\"Incorrect\"}]}"
                        : "{\"serviceErrors\":[{\"code\":-21669,\"message\":\"Incorrect\"}]}";
                return new AppleGsaHttpClient.HttpResponse(
                        400, Map.of(), body.getBytes(StandardCharsets.UTF_8), leafCertHash);
            }
            String smsBody = overrideSmsSubmitBody != null ? overrideSmsSubmitBody : "{}";
            return new AppleGsaHttpClient.HttpResponse(
                    200, post2faSuccessHeaders(), smsBody.getBytes(StandardCharsets.UTF_8), leafCertHash);
        }

        private Map<String, List<String>> post2faSuccessHeaders() {
            String plt = b64("com.apple.gs.idms.plt:plt-secret-val:86400:1760000000000");
            String idms = b64("com.apple.gs.idmsdata:idmsdata-secret-val:3600");
            String gsJoined = emitCommaOnlyGsToken ? (plt + "," + idms) : (plt + ", " + idms);

            LinkedHashMap<String, List<String>> hdrs = new LinkedHashMap<>();
            hdrs.put("X-Apple-Identity-Token", List.of(b64("com.apple.gs.idms:gs-master-upgraded:86400")));
            hdrs.put("X-Apple-Session-Key", List.of(Base64.getEncoder().encodeToString(sk)));
            hdrs.put("X-Apple-Encrypted-Session-Key", List.of(b64("enc-sk-bytes")));
            hdrs.put("X-Apple-PE-Token", List.of(b64("com.apple.gs.idms.pet:pet-secret-val:600")));
            hdrs.put("X-Apple-HB-Token", List.of(b64("com.apple.gs.idms.hb:hb-secret-val:86400")));
            hdrs.put("X-Apple-SL-Token", List.of(b64("com.apple.gs.idms.sl:sl-secret-val:300")));
            hdrs.put("X-Apple-GS-Token", List.of(gsJoined));
            hdrs.put("X-Apple-I-CK", List.of(b64("ck-secret-val:1760000000")));
            hdrs.put("X-Apple-I-PRK", List.of(b64("prk-secret-val:1760000000")));
            hdrs.put("X-Apple-AK-Auth-Type", List.of("HSA2"));
            return hdrs;
        }

        private static String b64(String s) {
            return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
