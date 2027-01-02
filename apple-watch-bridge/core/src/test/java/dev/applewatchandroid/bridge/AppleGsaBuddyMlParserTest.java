package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Unit tests for {@link AppleGsaBuddyMlParser}: quote-aware zero-DOM XML scanning, entity decoding,
 * RFC 3986 relative URI resolution, fail-closed {@link AppleGsaBuddyMlParser.UnsafePinViewException}
 * vs benign {@link AppleGsaBuddyMlParser.SyntaxException}, and wipeable {@code serverInfo}/
 * {@code updateInfo} buffer lifecycle.
 */
public final class AppleGsaBuddyMlParserTest {
    private static final URI BASE_URI =
            URI.create("https://gsa.apple.com/auth/verify/trusteddevice");

    @Test
    public void parsesIos262PinViewServerInfoUpdateInfoQuotesEntitiesAndRelativeUris() throws Exception {
        String xml = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!-- leading comment -->\n"
                + "<!DOCTYPE xmlui PUBLIC \"-//Apple//DTD BuddyML//EN\" \"https://gsa.apple.com/dtd\">\n"
                + "<xmlui xml:lang=\"en-US\" title=\"don't > <alert/>\">\n"
                + "  <serverInfo xmlns=\"urn:apple\" xmlns:ak=\"urn:ak\" k1=\"old-secret\" ak:nsKey=\"nsVal\"/>\n"
                + "  <page>\n"
                + "    <nav title='a \" > <pinView id=\"fake\" url=\"https://evil.example/x\"/> c'/>\n"
                + "    <pinView id=\"securityCode\" url=\"/auth/verify/trusteddevice/securitycode\" "
                + "httpMethod=\"POST\" numberOfFields=\"6\"/>\n"
                + "    <pinView id=\"secondIgnored\" url=\"https://evil.example/ignored\"/>\n"
                + "  </page>\n"
                + "  <serverInfo k1=\"new-secret\" k2=\"a&amp;b &lt;&gt;&quot;&apos; &amp;lt; &#65; &#x1F680;\"/>\n"
                + "  <updateInfo step=\"1\" mode=\"pin\" xmlns:x=\"urn:ignore\"/>\n"
                + "</xmlui>\n<!-- trailing comment -->";

        List<byte[]> allocated = new ArrayList<>();
        try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                     AppleGsaBuddyMlParser.parseForTest(
                             xml.getBytes(StandardCharsets.UTF_8), BASE_URI, allocated)) {
            assertTrue(parsed.isXmlUi());
            assertTrue(parsed.hasPage());
            assertFalse(parsed.hasAlert());
            assertTrue(parsed.hasChallenge());

            AppleGsaBuddyMlParser.PinViewChallenge ch = parsed.challenge();
            assertEquals("securityCode", ch.pinFieldId());
            assertEquals(URI.create("https://gsa.apple.com/auth/verify/trusteddevice/securitycode"),
                    ch.submitUri());
            assertEquals("POST", ch.httpMethod());
            assertTrue(ch.hasServerInfo());
            assertTrue(ch.hasUpdateInfo());

            Map<String, byte[]> srv = ch.serverInfoViewForTest();
            assertEquals(3, srv.size());
            assertFalse("xmlns must be skipped", srv.containsKey("xmlns"));
            assertFalse("xmlns:* must be skipped", srv.containsKey("xmlns:ak"));
            assertEquals("nsVal", new String(srv.get("ak:nsKey"), StandardCharsets.UTF_8));
            assertEquals("new-secret", new String(srv.get("k1"), StandardCharsets.UTF_8));
            // Single-pass decoding: &amp;lt; MUST decode to "&lt;", never "<"!
            assertEquals("a&b <>\"' &lt; A \uD83D\uDE80",
                    new String(srv.get("k2"), StandardCharsets.UTF_8));

            // Duplicate key "k1" ("old-secret") MUST have been wiped immediately on overwrite!
            byte[] oldK1 = allocated.get(0);
            assertEquals("old-secret".length(), oldK1.length);
            assertArrayEquals("Overwritten duplicate serverInfo key must be zeroed immediately",
                    new byte[oldK1.length], oldK1);

            Map<String, byte[]> upd = ch.updateInfoViewForTest();
            assertEquals(2, upd.size());
            assertFalse(upd.containsKey("xmlns:x"));
            assertEquals("1", new String(upd.get("step"), StandardCharsets.UTF_8));
            assertEquals("pin", new String(upd.get("mode"), StandardCharsets.UTF_8));

            // Zero-secret toString() hygiene.
            assertFalse(ch.toString().contains("new-secret"));
            assertFalse(ch.toString().contains("securitycode"));
            assertFalse(parsed.toString().contains("new-secret"));
        }

        // After ParsedBuddyMl.close(), EVERY allocated byte[] in serverInfo/updateInfo MUST be zeroed!
        assertFalse(allocated.isEmpty());
        for (byte[] buf : allocated) {
            assertArrayEquals("close() must wipe all serverInfo/updateInfo buffers",
                    new byte[buf.length], buf);
        }
    }

    @Test
    public void resolvesRfc3986QueryRelativeUrlsHttpMethodDefaultsAndNonXmlUiRoot() throws Exception {
        // RFC 3986 query-only relative ref MUST keep baseUri's path segment "/trusteddevice".
        URI baseWithQuery = URI.create("https://gsas.apple.com/auth/verify/trusteddevice?old=1");
        String queryRefXml = "<xmlui><page><pinView id=\"code\" url=\"?step=2&amp;mode=pin\" "
                + "httpMethod=\"  put  \"/></page></xmlui>";
        try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                     AppleGsaBuddyMlParser.parse(
                             queryRefXml.getBytes(StandardCharsets.UTF_8), baseWithQuery)) {
            assertTrue(parsed.hasChallenge());
            assertEquals(URI.create("https://gsas.apple.com/auth/verify/trusteddevice?step=2&mode=pin"),
                    parsed.challenge().submitUri());
            assertEquals("PUT", parsed.challenge().httpMethod());
            assertFalse(parsed.challenge().hasServerInfo());
        }

        // Absent/blank httpMethod defaults to POST; dot segments normalized.
        String defaultMethodXml = "<xmlui><page><pinView id=\"c\" "
                + "url=\"/auth/verify/../verify/trusteddevice/securitycode\" httpMethod=\"  \"/></page></xmlui>";
        try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                     AppleGsaBuddyMlParser.parse(
                             defaultMethodXml.getBytes(StandardCharsets.UTF_8), BASE_URI)) {
            assertTrue(parsed.hasChallenge());
            assertEquals("POST", parsed.challenge().httpMethod());
            assertEquals(URI.create("https://gsa.apple.com/auth/verify/trusteddevice/securitycode"),
                    parsed.challenge().submitUri());
        }

        // Non-<xmlui> root MUST immediately return ParsedBuddyMl(false, false, false, null)
        // and never smuggle <pinView> or <serverInfo>.
        String htmlSmuggle = "<!DOCTYPE html><html lang=en><body>"
                + "<pinView id=\"code\" url=\"https://gsa.apple.com/auth/verify/trusteddevice/securitycode\"/>"
                + "<serverInfo s=\"secret\"/></body></html>";
        try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                     AppleGsaBuddyMlParser.parse(
                             htmlSmuggle.getBytes(StandardCharsets.UTF_8), BASE_URI)) {
            assertFalse(parsed.isXmlUi());
            assertFalse(parsed.hasPage());
            assertFalse(parsed.hasAlert());
            assertFalse(parsed.hasChallenge());
            assertNull(parsed.challenge());
        }

        // looksLikeXmlUi checks.
        assertTrue(AppleGsaBuddyMlParser.looksLikeXmlUi("<xmlui/>".getBytes(StandardCharsets.UTF_8)));
        assertTrue(AppleGsaBuddyMlParser.looksLikeXmlUi(
                "\uFEFF<?xml version=\"1.0\"?><!-- c --><XMLUI attr=\"1\"/>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AppleGsaBuddyMlParser.looksLikeXmlUi(
                "<!DOCTYPE xmlui [<!ENTITY a \"b\">]><xmlui/>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AppleGsaBuddyMlParser.looksLikeXmlUi(
                "<xmluiFoo/>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AppleGsaBuddyMlParser.looksLikeXmlUi(
                "<html><xmlui/></html>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AppleGsaBuddyMlParser.looksLikeXmlUi(new byte[0]));
    }

    @Test
    public void unsafePinViewThrowsFailClosedExceptionAndWipesPartialBuffers() {
        List<String> unsafeDocs = List.of(
                // Non-Apple HTTPS host
                "<xmlui><serverInfo tok=\"secret-1\"/><page>"
                        + "<pinView id=\"code\" url=\"https://evil.example/steal\"/></page></xmlui>",
                // Protocol-relative non-Apple host
                "<xmlui><serverInfo tok=\"secret-2\"/><page>"
                        + "<pinView id=\"code\" url=\"//evil.example/steal\"/></page></xmlui>",
                // Cleartext http:// Apple host
                "<xmlui><serverInfo tok=\"secret-3\"/><page>"
                        + "<pinView id=\"code\" url=\"http://gsa.apple.com/auth/verify/trusteddevice/code\"/></page></xmlui>",
                // Fragment rejected by isAllowedAppleHttpsUri
                "<xmlui><serverInfo tok=\"secret-4\"/><page>"
                        + "<pinView id=\"code\" url=\"https://gsa.apple.com/auth/verify#frag\"/></page></xmlui>",
                // Disallowed httpMethod GET / DELETE
                "<xmlui><serverInfo tok=\"secret-5\"/><page>"
                        + "<pinView id=\"code\" url=\"/auth/verify/code\" httpMethod=\"GET\"/></page></xmlui>",
                "<xmlui><serverInfo tok=\"secret-6\"/><page>"
                        + "<pinView id=\"code\" url=\"/auth/verify/code\" httpMethod=\"DELETE\"/></page></xmlui>",
                // Malformed URI syntax (IllegalArgumentException wrapped in UnsafePinViewException)
                "<xmlui><serverInfo tok=\"secret-7\"/><page>"
                        + "<pinView id=\"code\" url=\"https://gsa.apple.com/bad space\"/></page></xmlui>",
                // Internal DTD subset (XXE) — both simple and with quoted '>' before '['
                "<!DOCTYPE xmlui [<!ENTITY x \"y\">]><xmlui><page/></xmlui>",
                "<!DOCTYPE xmlui SYSTEM \"a>b\" [<!ENTITY x \"y\">]><xmlui><page/></xmlui>");

        for (String doc : unsafeDocs) {
            List<byte[]> allocated = new ArrayList<>();
            assertThrows("Expected UnsafePinViewException for: " + doc,
                    AppleGsaBuddyMlParser.UnsafePinViewException.class,
                    () -> AppleGsaBuddyMlParser.parseForTest(
                            doc.getBytes(StandardCharsets.UTF_8), BASE_URI, allocated));
            for (byte[] buf : allocated) {
                assertArrayEquals("Partial serverInfo buffer must be wiped on UnsafePinViewException",
                        new byte[buf.length], buf);
            }
        }

        // Null baseUri with relative URL or query-only relative URL fails closed.
        String relPath = "<xmlui><page><pinView id=\"code\" url=\"/auth/verify/code\"/></page></xmlui>";
        assertThrows(AppleGsaBuddyMlParser.UnsafePinViewException.class,
                () -> AppleGsaBuddyMlParser.parse(relPath.getBytes(StandardCharsets.UTF_8), null));

        String relQuery = "<xmlui><page><pinView id=\"code\" url=\"?step=2\"/></page></xmlui>";
        assertThrows(AppleGsaBuddyMlParser.UnsafePinViewException.class,
                () -> AppleGsaBuddyMlParser.parse(relQuery.getBytes(StandardCharsets.UTF_8), null));
    }

    @Test
    public void benignMissingFieldsAndSyntaxErrorsWipePartialBuffers() throws Exception {
        // Missing id, blank url, or id="serverInfo" -> benign challenge == null & serverInfo wiped.
        List<String> benignNoChallenge = List.of(
                "<xmlui><serverInfo k=\"s1\"/><page><pinView url=\"/auth/verify/code\"/></page></xmlui>",
                "<xmlui><serverInfo k=\"s2\"/><page><pinView id=\"  \" url=\"/auth/verify/code\"/></page></xmlui>",
                "<xmlui><serverInfo k=\"s3\"/><page><pinView id=\"code\"/></page></xmlui>",
                "<xmlui><serverInfo k=\"s4\"/><page><pinView id=\"serverInfo\" url=\"/auth/verify/code\"/></page></xmlui>");
        for (String doc : benignNoChallenge) {
            List<byte[]> allocated = new ArrayList<>();
            try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                         AppleGsaBuddyMlParser.parseForTest(
                                 doc.getBytes(StandardCharsets.UTF_8), BASE_URI, allocated)) {
                assertTrue(parsed.isXmlUi());
                assertTrue(parsed.hasPage());
                assertFalse(parsed.hasChallenge());
                assertNull(parsed.challenge());
            }
            assertFalse(allocated.isEmpty());
            for (byte[] buf : allocated) {
                assertArrayEquals("Unused serverInfo buffer must be wiped when challenge is null",
                        new byte[buf.length], buf);
            }
        }

        // Syntax/truncation/entity/bounds errors -> SyntaxException & partial buffers wiped.
        StringBuilder deepXml = new StringBuilder("<xmlui><serverInfo k=\"deep-secret\"/>");
        for (int i = 0; i < AppleGsaBuddyMlParser.MAX_DEPTH + 2; i++) {
            deepXml.append("<a>");
        }
        for (int i = 0; i < AppleGsaBuddyMlParser.MAX_DEPTH + 2; i++) {
            deepXml.append("</a>");
        }
        deepXml.append("</xmlui>");

        StringBuilder tooManyInfo = new StringBuilder("<xmlui><serverInfo ");
        for (int i = 0; i <= AppleGsaBuddyMlParser.MAX_INFO_ENTRIES; i++) {
            tooManyInfo.append("k").append(i).append("=\"v").append(i).append("\" ");
        }
        tooManyInfo.append("/></xmlui>");

        List<String> syntaxBroken = List.of(
                "<xmlui><serverInfo k=\"s\"/><!-- unclosed comment",
                "<xmlui><serverInfo k=\"s\"/><?pi unclosed",
                "<xmlui><serverInfo k=\"s\"/><![CDATA[unclosed",
                "<xmlui><serverInfo k=\"s\"/><page></alert></xmlui>",
                "<xmlui><serverInfo k=\"s\"/></xmlui><extra/>",
                "<xmlui><serverInfo k=\"&#0;\"/></xmlui>",
                "<xmlui><serverInfo k=\"&#x07;\"/></xmlui>",
                "<xmlui><serverInfo k=\"&#xD800;\"/></xmlui>",
                "<xmlui><serverInfo k=\"&#xFFFF;\"/></xmlui>",
                "<xmlui><serverInfo k=\"&#x110000;\"/></xmlui>",
                "<xmlui><serverInfo k=\"&unknown;\"/></xmlui>",
                deepXml.toString(),
                tooManyInfo.toString());

        for (String doc : syntaxBroken) {
            List<byte[]> allocated = new ArrayList<>();
            assertThrows("Expected SyntaxException for malformed doc",
                    AppleGsaBuddyMlParser.SyntaxException.class,
                    () -> AppleGsaBuddyMlParser.parseForTest(
                            doc.getBytes(StandardCharsets.UTF_8), BASE_URI, allocated));
            for (byte[] buf : allocated) {
                assertArrayEquals("Partial serverInfo buffer must be wiped on SyntaxException",
                        new byte[buf.length], buf);
            }
        }

        // Oversized document (> MAX_BYTES) -> SyntaxException.
        byte[] oversized = new byte[AppleGsaBuddyMlParser.MAX_BYTES + 1];
        assertThrows(AppleGsaBuddyMlParser.SyntaxException.class,
                () -> AppleGsaBuddyMlParser.parse(oversized, BASE_URI));
    }
}
