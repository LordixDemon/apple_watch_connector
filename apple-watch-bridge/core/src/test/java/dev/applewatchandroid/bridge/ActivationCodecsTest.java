package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class ActivationCodecsTest {

    // --- ActivationArchiveCodecTest ---

    static final String FOUNDATION_REQUEST_ARCHIVE = """
                YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZl
                ctEICV8QHFBCQnJpZGdlQWN0aXZhdGlvblJlcXVlc3RLZXmAAa8QGwsMeHl/gIaHiEZMXopui4yam5ydnp+goaKmp1UkbnVs
                bN8QOA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0+P0BBQkNERUZHRUZFRkpLTE1O
                T09NS1NPVVZGWEZGR0ZGXl9PYU9FRmRGRmdPT0VHXkZsT25GRkZyRk91Rk9fEBhyZXF1aXJlc0ROU1NFQ1ZhbGlkYXRpb25f
                EBJpc1dlYlNlYXJjaENvbnRlbnRfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial85XxAUYWxsb3dlZFByb3RvY29s
                VHlwZXNdYmxvY2tUcmFja2Vyc18QHmFsbG93c0NvbnN0cmFpbmVkTmV0d29ya0FjY2Vzc18QE2Fzc3VtZXNIVFRQM0NhcGFi
                bGVfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xMF8QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzEx
                W2F0dHJpYnV0aW9uXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTJfECBfX25zdXJscmVxdWVzdF9wcm90b19w
                cm9wX29ial8yMF8QGl9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3BzXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpf
                MjFfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xM18QIF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE0
                XxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTVfECBfX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xNl8Q
                IF9fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzE3XxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMThfEBZ1
                c2VFbmhhbmNlZFByaXZhY3lNb2RlXxAgX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMTlfECVhbGxvd1ByaXZhdGVB
                Y2Nlc3NUb2tlbnNGb3JUaGlyZFBhcnR5XxATYWxsb3dzUGVyc2lzdGVudEROU18QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3By
                b3Bfb2JqXzBfEB5yZXF1aXJlc1Nob3J0Q29ubmVjdGlvblRpbWVvdXRfEBZwcml2YWN5UHJveHlGYWlsQ2xvc2VkXxAacGF5
                bG9hZFRyYW5zbWlzc2lvblRpbWVvdXRfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial8xXxAnY29udGVudERpc3Bv
                c2l0aW9uRW5jb2RpbmdGYWxsYmFja0FycmF5XxAfX19uc3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfMl50cmFja2VyQ29u
                dGV4dFlhbGxvd3NVQ0FfEBRwcm9oaWJpdFByaXZhY3lQcm94eV8QH19fbnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzNf
                EDBwcml2YWN5UHJveHlGYWlsQ2xvc2VkRm9yVW5yZWFjaGFibGVOb25NYWluSG9zdHNfEClwcml2YWN5UHJveHlGYWlsQ2xv
                c2VkRm9yVW5yZWFjaGFibGVIb3N0c1YkY2xhc3NfEB9fX25zdXJscmVxdWVzdF9wcm90b19wcm9wX29ial80XxAYYm91bmRJ
                bnRlcmZhY2VJZGVudGlmaWVyXxAcYWxsb3dzRXhwZW5zaXZlTmV0d29ya0FjY2Vzc18QH19fbnN1cmxyZXF1ZXN0X3Byb3Rv
                X3Byb3Bfb2JqXzVfEBBzdGFydFRpbWVvdXRUaW1lXxAScHJldmVudEhTVFNTdG9yYWdlXxAfX19uc3VybHJlcXVlc3RfcHJv
                dG9fcHJvcF9vYmpfNl8QGWNvb2tpZVBhcnRpdGlvbklkZW50aWZpZXJSJDBfECJmYWlsSW5zZWN1cmVMb2FkV2l0aEhUVFBT
                RE5TUmVjb3JkXGtub3duVHJhY2tlclppZ25vcmVIU1RTUiQxXxAbYWxsb3dPbmx5UGFydGl0aW9uZWRDb29raWVzXxAfX19u
                c3VybHJlcXVlc3RfcHJvdG9fcHJvcF9vYmpfN1IkMl8QIXNjaGVtZVdhc1VwZ3JhZGVkRHVlVG9EeW5hbWljSFNUU18QH19f
                bnN1cmxyZXF1ZXN0X3Byb3RvX3Byb3Bfb2JqXzgQAAiAAggIgAmAChAAgAuAGYAAgACAC4AKgAyAAIANgA4IgA8ICIACCAgj
                AAAAAAAAAACAA4AAgAaAAAiABwgIgBqAAIAAgAIIgAiAABACCAgIEAkIgAAQFgiAAAnTejJ7T31+V05TLmJhc2VbTlMucmVs
                YXRpdmWAAIAFgARfEChodHRwczovL2V4YW1wbGUuaW52YWxpZC9kZXZpY2VBY3RpdmF0aW9u0oGCg4RaJGNsYXNzbmFtZVgk
                Y2xhc3Nlc1VOU1VSTKKDhVhOU09iamVjdCNATgAAAAAAABABEIQIE///////////VFBPU1TTjY4yj5SZV05TLmtleXNaTlMu
                b2JqZWN0c6SQkZKTgBCAEYASgBOklZaXmIAUgBWAFoAXgBhaVXNlci1BZ2VudFxDb250ZW50LVR5cGVeQ29udGVudC1MZW5n
                dGhYX19oaGFhX19fEBBBcmNoaXZlRml4dHVyZS8xXxAZYXBwbGljYXRpb24veC1hcHBsZS1wbGlzdFE0XxDQDQoNClluQnNh
                WE4wTUREVEFRSURCQVlJV2xWelpYSXRRV2RsYm5SY1EyOXVkR1Z1ZEMxVWVYQmxYa052Ym5SbGJuUXRUR1Z1WjNSb29RVmZF
                QkJCY21Ob2FYWmxSbWw0ZEhWeVpTOHhvUWRmRUJsaGNIQnNhV05oZEdsdmJpOTRMV0Z3Y0d4bExYQnNhWE4wb1FsUk5BZ1BH
                aWMyT0V0TmFXc0FBQUFBQUFBQkFRQUFBQUFBQUFBS0FBQUFBQUFBQUFBQUFBQUFBQUFBYlE9PdKBgqOkXxATTlNNdXRhYmxl
                RGljdGlvbmFyeaOjpYVcTlNEaWN0aW9uYXJ5RAECAwTSgYKoqV8QE05TTXV0YWJsZVVSTFJlcXVlc3SjqquFXxATTlNNdXRh
                YmxlVVJMUmVxdWVzdFxOU1VSTFJlcXVlc3QACAARABoAJAApADIANwBJAEwAawBtAIsAkQEEAR8BNAFWAW0BewGcAbIB1QH4
                AgQCJwJKAmcCigKtAtAC8wMWAzkDXAN1A5gDwAPWA/gEGQQyBE8EcQSbBL0EzATWBO0FDwVCBW4FdQWXBbIF0QXzBgYGGwY9
                BlkGXAaBBo4GmQacBroG3AbfBwMHJQcnBygHKgcrBywHLgcwBzIHNAc2BzgHOgc8Bz4HQAdCB0QHRgdHB0kHSgdLB00HTgdP
                B1gHWgdcB14HYAdhB2MHZAdlB2cHaQdrB20HbgdwB3IHdAd1B3YHdwd5B3oHfAd+B38HgQeCB4kHkQedB58HoQejB84H0wfe
                B+cH7QfwB/kIAggECAYIBwgQCBUIHAgkCC8INAg2CDgIOgg8CEEIQwhFCEcISQhLCFYIYwhyCHsIjgiqCKwJfwmECZoJngmr
                CbAJtQnLCc8J5QAAAAAAAAIBAAAAAAAAAKwAAAAAAAAAAAAAAAAAAAny
                """;

    // Real NSKeyedArchiver output for {"Content-Type": ..., "X-Fixture": "value"}
        // encoded with forKey:@"PBBridgeActivationRequestKey" — the top key the
        // watch actually decodes with (see ActivationArchiveCodec note).
        private static final String FOUNDATION_HEADERS_ARCHIVE =
                "YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8Q"
                        + "D05TS2V5ZWRBcmNoaXZlctEICV8QHFBCQnJpZGdlQWN0aXZhdGlvblJlcXVlc3RLZXmAAacLDBcY"
                        + "GRobVSRudWxs0w0ODxATFldOUy5rZXlzWk5TLm9iamVjdHNWJGNsYXNzohESgAKAA6IUFYAEgAWA"
                        + "BlxDb250ZW50LVR5cGVZWC1GaXh0dXJlXxAZYXBwbGljYXRpb24veC1hcHBsZS1wbGlzdFV2YWx1"
                        + "ZdIcHR4fWiRjbGFzc25hbWVYJGNsYXNzZXNcTlNEaWN0aW9uYXJ5oh4gWE5TT2JqZWN0AAgAEQAa"
                        + "ACQAKQAyADcASQBMAGsAbQB1AHsAggCKAJUAnACfAKEAowCmAKgAqgCsALkAwwDfAOUA6gD1AP4B"
                        + "CwEOAAAAAAAAAgEAAAAAAAAAIQAAAAAAAAAAAAAAAAAAARc=";

    @Test
        public void decodesIndependentFoundationUrlRequestArchive() {
            ActivationArchiveCodec.ActivationHttpRequest request =
                    ActivationArchiveCodec.decodeRequest(
                            Base64.getMimeDecoder().decode(
                                    FOUNDATION_REQUEST_ARCHIVE));
            try {
                assertEquals(
                        URI.create(
                                "https://example.invalid/deviceActivation"),
                        request.url());
                assertEquals(
                        "POST",
                        request.method());
                assertEquals(
                        Map.of(
                                "User-Agent",
                                "ArchiveFixture/1",
                                "Content-Type",
                                "application/x-apple-plist",
                                "Content-Length",
                                "4"),
                        request.headers());
                assertArrayEquals(
                        new byte[] {
                                1,
                                2,
                                3,
                                4
                        },
                        request.body());
                assertEquals(
                        60.0,
                        request.timeoutSeconds(),
                        0.0);
                assertEquals(
                        60000,
                        request.timeoutMillis());
                assertEquals(
                        1,
                        request.cachePolicy());
            } finally {
                request.destroy();
            }
            assertThrows(
                    IllegalStateException.class,
                    request::body);
        }

    @Test
        public void decodesIndependentFoundationHeaderArchive() {
            assertEquals(
                    Map.of(
                            "Content-Type",
                            "application/x-apple-plist",
                            "X-Fixture",
                            "value"),
                    ActivationArchiveCodec.decodeResponseHeaders(
                            Base64.getDecoder().decode(
                                    FOUNDATION_HEADERS_ARCHIVE)));
        }

    @Test
        public void encodedHeaderArchiveRoundTripsDeterministically() {
            LinkedHashMap<String, String> headers =
                    new LinkedHashMap<>();
            headers.put(
                    "X-Zeta",
                    "last");
            headers.put(
                    "Content-Type",
                    "application/x-apple-plist");

            byte[] first =
                    ActivationArchiveCodec.encodeResponseHeaders(
                            headers);
            byte[] second =
                    ActivationArchiveCodec.encodeResponseHeaders(
                            headers);

            assertArrayEquals(
                    first,
                    second);
            assertEquals(
                    headers,
                    ActivationArchiveCodec.decodeResponseHeaders(
                            first));
        }

    @Test
        public void malformedOrWrongArchiveFailsClosed() {
            byte[] headers =
                    Base64.getDecoder().decode(
                            FOUNDATION_HEADERS_ARCHIVE);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationArchiveCodec.decodeRequest(
                            headers));

            byte[] truncated =
                    new byte[headers.length - 1];
            System.arraycopy(
                    headers,
                    0,
                    truncated,
                    0,
                    truncated.length);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationArchiveCodec.decodeResponseHeaders(
                            truncated));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationArchiveCodec.encodeResponseHeaders(
                            Map.of(
                                    "Bad\r\nHeader",
                                    "value")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationArchiveCodec.encodeResponseHeaders(
                            Map.of(
                                    "X-Test",
                                    "bad\r\nvalue")));
        }

    @Test
        @SuppressWarnings("unchecked")
        public void decodesWatchOs5MutableDataBodyAndMutableStringWrappers() {
            byte[] baseBytes = Base64.getMimeDecoder().decode(FOUNDATION_REQUEST_ARCHIVE);

            // Variant A: NSMutableData inline NS.data + NSMutableString inline NS.string (watchOS 5.3 / 16U569).
            byte[] inlineWrapped = rewriteRequestArchive(baseBytes, false, false);
            ActivationArchiveCodec.ActivationHttpRequest inlineReq =
                    ActivationArchiveCodec.decodeRequest(inlineWrapped);
            try {
                assertEquals(URI.create("https://example.invalid/deviceActivation"), inlineReq.url());
                assertEquals("POST", inlineReq.method());
                assertArrayEquals(new byte[] {1, 2, 3, 4}, inlineReq.body());
            } finally {
                inlineReq.destroy();
            }

            // Variant B: NSData with UID-referenced NS.data + NSString with UID-referenced NS.string.
            byte[] uidWrapped = rewriteRequestArchive(baseBytes, true, true);
            ActivationArchiveCodec.ActivationHttpRequest uidReq =
                    ActivationArchiveCodec.decodeRequest(uidWrapped);
            try {
                assertEquals(URI.create("https://example.invalid/deviceActivation"), uidReq.url());
                assertEquals("POST", uidReq.method());
                assertArrayEquals(new byte[] {1, 2, 3, 4}, uidReq.body());
            } finally {
                uidReq.destroy();
            }
        }

    @Test
        @SuppressWarnings("unchecked")
        public void rejectsInvalidDataAndStringWrappers() {
            byte[] baseBytes = Base64.getMimeDecoder().decode(FOUNDATION_REQUEST_ARCHIVE);

            // Wrong class claiming NS.data.
            byte[] wrongDataClass = mutateBodyWrapper(baseBytes, "NSArray", List.of("NSArray", "NSObject"),
                    Map.of("NS.data", new byte[] {1, 2, 3, 4}));
            assertThrows(IllegalArgumentException.class, () -> ActivationArchiveCodec.decodeRequest(wrongDataClass));

            // Extra unexpected key in NSMutableData wrapper.
            LinkedHashMap<String, Object> extraKey = new LinkedHashMap<>();
            extraKey.put("NS.data", new byte[] {1, 2, 3, 4});
            extraKey.put("NS.extra", 1L);
            byte[] extraKeyBytes = mutateBodyWrapper(baseBytes, "NSMutableData",
                    List.of("NSMutableData", "NSData", "NSObject"), extraKey);
            assertThrows(IllegalArgumentException.class, () -> ActivationArchiveCodec.decodeRequest(extraKeyBytes));

            // Non-data value in NS.data.
            byte[] wrongPayloadType = mutateBodyWrapper(baseBytes, "NSMutableData",
                    List.of("NSMutableData", "NSData", "NSObject"), Map.of("NS.data", "not-bytes"));
            assertThrows(IllegalArgumentException.class, () -> ActivationArchiveCodec.decodeRequest(wrongPayloadType));
        }

    @SuppressWarnings("unchecked")
        private static byte[] rewriteRequestArchive(
                byte[] baseBytes,
                boolean uidDataRef,
                boolean uidStringRef) {
            Map<String, Object> root = new LinkedHashMap<>(
                    (Map<String, Object>) AppleBinaryPropertyList.decode(baseBytes));
            List<Object> objects = new ArrayList<>((List<Object>) root.get("$objects"));
            Map<String, Object> top = (Map<String, Object>) root.get("$top");
            int requestIdx = ((AppleBinaryPropertyList.Uid) top.get(ActivationArchiveCodec.REQUEST_KEY)).value();
            Map<String, Object> request = new LinkedHashMap<>((Map<String, Object>) objects.get(requestIdx));

            wrapArchivedField(
                    objects,
                    ((AppleBinaryPropertyList.Uid) request.get("__nsurlrequest_proto_prop_obj_20")).value(),
                    uidDataRef ? "NSData" : "NSMutableData",
                    uidDataRef ? List.of("NSData", "NSObject") : List.of("NSMutableData", "NSData", "NSObject"),
                    "NS.data",
                    uidDataRef);
            wrapArchivedField(
                    objects,
                    ((AppleBinaryPropertyList.Uid) request.get("__nsurlrequest_proto_prop_obj_18")).value(),
                    uidStringRef ? "NSString" : "NSMutableString",
                    uidStringRef ? List.of("NSString", "NSObject") : List.of("NSMutableString", "NSString", "NSObject"),
                    "NS.string",
                    uidStringRef);

            objects.set(requestIdx, request);
            root.put("$objects", objects);
            return AppleBinaryPropertyList.encode(root);
        }

    private static void wrapArchivedField(
                List<Object> objects,
                int fieldIdx,
                String className,
                List<String> classHierarchy,
                String fieldKey,
                boolean indirectUid) {
            Object rawValue = objects.get(fieldIdx);
            int classIdx = objects.size();
            LinkedHashMap<String, Object> descriptor = new LinkedHashMap<>();
            descriptor.put("$classname", className);
            descriptor.put("$classes", classHierarchy);
            objects.add(descriptor);
            Object fieldValue = rawValue;
            if (indirectUid) {
                int rawValueIdx = objects.size();
                objects.add(rawValue);
                fieldValue = new AppleBinaryPropertyList.Uid(rawValueIdx);
            }
            LinkedHashMap<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("$class", new AppleBinaryPropertyList.Uid(classIdx));
            wrapper.put(fieldKey, fieldValue);
            objects.set(fieldIdx, wrapper);
        }

    @SuppressWarnings("unchecked")
        private static byte[] mutateBodyWrapper(
                byte[] baseBytes,
                String className,
                List<String> classHierarchy,
                Map<String, Object> fields) {
            Map<String, Object> root = new LinkedHashMap<>(
                    (Map<String, Object>) AppleBinaryPropertyList.decode(baseBytes));
            List<Object> objects = new ArrayList<>((List<Object>) root.get("$objects"));
            Map<String, Object> top = (Map<String, Object>) root.get("$top");
            int requestIdx = ((AppleBinaryPropertyList.Uid) top.get(ActivationArchiveCodec.REQUEST_KEY)).value();
            Map<String, Object> request = (Map<String, Object>) objects.get(requestIdx);
            int bodyIdx = ((AppleBinaryPropertyList.Uid) request.get("__nsurlrequest_proto_prop_obj_20")).value();
            int classIdx = objects.size();
            LinkedHashMap<String, Object> descriptor = new LinkedHashMap<>();
            descriptor.put("$classname", className);
            descriptor.put("$classes", classHierarchy);
            objects.add(descriptor);
            LinkedHashMap<String, Object> wrapper = new LinkedHashMap<>(fields);
            wrapper.put("$class", new AppleBinaryPropertyList.Uid(classIdx));
            objects.set(bodyIdx, wrapper);
            root.put("$objects", objects);
            return AppleBinaryPropertyList.encode(root);
        }

    // --- ActivationChallengeCodecTest ---

    private static final String PAGE =
                "<xmlui style=\"setupAssistant\">\n"
                        + "<page name=\"FMIPLockChallenge\">\n"
                        + "    <script>\n"
                        + "        <![CDATA[ function enableNext() { return true; } ]]>\n"
                        + "    </script>\n"
                        + "    <navigationBar align=\"center\" "
                        + "title=\"Apple Watch Locked to Owner\">\n"
                        + "        <linkBarItem id=\"next\" "
                        + "url=\"/deviceservices/deviceActivation\" "
                        + "position=\"right\" label=\"Next\" "
                        + "enabledFunction=\"enableNext\" httpMethod=\"POST\" />\n"
                        + "    </navigationBar>\n"
                        + "    <tableView>\n"
                        + "        <section><htmlHeader><![CDATA[ <body>"
                        + "<div class=\"bold\">l\u2022\u2022\u2022\u2022\u2022@gmail.com</div>"
                        + "</body> ]]></htmlHeader></section>\n"
                        + "        <section>\n"
                        + "            <editableTextRow id=\"login\" "
                        + "keyboardType=\"email\" value=\"\"/>\n"
                        + "            <editableTextRow id=\"password\" "
                        + "secure=\"true\"/>\n"
                        + "        </section>\n"
                        + "    </tableView>\n"
                        + "</page>\n"
                        + "<serverInfo activation-info-base64=\"QUJDREVGRw==\">\n"
                        + "</serverInfo>\n"
                        + "</xmlui>\n";

    /** Captured live 2026-09-30: Albert's answer to a malformed submit. */
        private static final String VERIFICATION_FAILED_PAGE =
                "<xmlui><page><navigationBar title=\"Verification Failed\" "
                        + "hidesBackButton=\"false\"/><tableView><section "
                        + "footer=\"Please retry activation.\"/><section>"
                        + "<buttonRow align=\"center\" label=\"Try Again\" "
                        + "name=\"tryAgain\" titleLoadingMessage=\"\"/>"
                        + "</section></tableView></page></xmlui>";

    /** Captured live 2026-09-30: credential evaluation reached. */
        private static final String ACCOUNT_DISABLED_ALERT =
                "<xmlui style=\"setupAssistant\"><alert "
                        + "title = \"Apple Account disabled\" "
                        + "message=\"Your account has been disabled for "
                        + "security reasons. To enable your account, reset "
                        + "your password at account.apple.com.\">\n"
                        + "    <cancelButton>OK</cancelButton>\n"
                        + "</alert>\n"
                        + "<clientInfo escrowResponse=\"\" "
                        + "activationURL=\"/deviceservices/deviceActivation\"/>"
                        + "</xmlui>";

    @Test
        public void detectsBuddymlChallengePage() {
            assertTrue(
                    ActivationChallengeCodec.isChallengePage(
                            PAGE.getBytes(
                                    StandardCharsets.UTF_8)));
        }

    @Test
        public void detectsVerificationFailedAndAlertPages() {
            // Regression, live 0.2.172: the field-less Verification Failed
            // page was classified as non-buddyml and forwarded to the Watch,
            // which answered "Failed to extract activation record".
            assertTrue(
                    ActivationChallengeCodec.isChallengePage(
                            VERIFICATION_FAILED_PAGE.getBytes(
                                    StandardCharsets.UTF_8)));
            assertTrue(
                    ActivationChallengeCodec.isChallengePage(
                            ACCOUNT_DISABLED_ALERT.getBytes(
                                    StandardCharsets.UTF_8)));
        }

    @Test
        public void rejectsPlistAndGarbage() {
            assertFalse(
                    ActivationChallengeCodec.isChallengePage(
                            null));
            assertFalse(
                    ActivationChallengeCodec.isChallengePage(
                            new byte[0]));
            assertFalse(
                    ActivationChallengeCodec.isChallengePage(
                            ("<?xml version=\"1.0\"?><plist version=\"1.0\">"
                                    + "<dict/></plist>").getBytes(
                                    StandardCharsets.UTF_8)));
            assertFalse(
                    ActivationChallengeCodec.isChallengePage(
                            "bplist00\u00d0\u0001\u0002".getBytes(
                                    StandardCharsets.UTF_8)));
        }

    @Test
        public void parsesCapturedFmipLockChallenge() {
            ActivationChallengeCodec.Challenge challenge =
                    ActivationChallengeCodec.parse(
                            PAGE.getBytes(
                                    StandardCharsets.UTF_8));
            assertEquals(
                    "FMIPLockChallenge",
                    challenge.pageName);
            assertEquals(
                    "l\u2022\u2022\u2022\u2022\u2022@gmail.com",
                    challenge.maskedAccount);
            assertEquals(
                    "QUJDREVGRw==",
                    challenge.activationInfoBase64);
            assertEquals(
                    "/deviceservices/deviceActivation",
                    challenge.submitUrl);
            assertEquals(
                    java.util.List.of(
                            "login",
                            "password"),
                    challenge.fields);
        }

    @Test
        public void classifiesPageKinds() {
            ActivationChallengeCodec.PageInfo form =
                    ActivationChallengeCodec.classify(
                            PAGE.getBytes(
                                    StandardCharsets.UTF_8));
            assertEquals(
                    ActivationChallengeCodec.PageKind.FORM,
                    form.kind);
            assertEquals(
                    "FMIPLockChallenge",
                    form.pageName);

            ActivationChallengeCodec.PageInfo retry =
                    ActivationChallengeCodec.classify(
                            VERIFICATION_FAILED_PAGE.getBytes(
                                    StandardCharsets.UTF_8));
            assertEquals(
                    ActivationChallengeCodec.PageKind.RETRY,
                    retry.kind);
            assertEquals(
                    "Verification Failed",
                    retry.title);
            assertEquals(
                    "Please retry activation.",
                    retry.message);

            ActivationChallengeCodec.PageInfo alert =
                    ActivationChallengeCodec.classify(
                            ACCOUNT_DISABLED_ALERT.getBytes(
                                    StandardCharsets.UTF_8));
            assertEquals(
                    ActivationChallengeCodec.PageKind.ALERT,
                    alert.kind);
            assertEquals(
                    "Apple Account disabled",
                    alert.title);
            assertTrue(
                    alert.message.contains(
                            "account.apple.com"));
        }

    @Test
        public void buildsFormBodyWithSingleActivationInfoField() {
            // Regression, live 0.2.172 + direct Albert probes: sending both
            // activation-info and activation-info-base64 makes Albert answer
            // "Verification Failed"; a single activation-info-base64 field
            // reaches credential evaluation.
            ActivationChallengeCodec.Challenge challenge =
                    ActivationChallengeCodec.parse(
                            PAGE.getBytes(
                                    StandardCharsets.UTF_8));
            Map<String, char[]> values =
                    new LinkedHashMap<>();
            values.put(
                    "login",
                    "owner@example.com".toCharArray());
            values.put(
                    "password",
                    "s3cret+pw".toCharArray());
            byte[] body =
                    ActivationChallengeCodec.buildSubmitBody(
                            challenge,
                            values);
            String form =
                    new String(
                            body,
                            StandardCharsets.UTF_8);
            assertTrue(
                    form.contains(
                            "activation-info-base64=QUJDREVGRw%3D%3D"));
            assertFalse(
                    form.contains(
                            "activation-info="));
            assertTrue(
                    form.contains(
                            "login=owner%40example.com"));
            assertTrue(
                    form.contains(
                            "password=s3cret%2Bpw"));
        }

    @Test
        public void buildsRetryBodyFromServerInfoEcho() {
            byte[] body =
                    ActivationChallengeCodec.buildRetryBody(
                            "QUJDREVGRw==");
            String form =
                    new String(
                            body,
                            StandardCharsets.UTF_8);
            // "QUJDREVGRw==" decodes to "ABCDEFG"; the retry body carries the
            // decoded XML plist under the single activation-info field.
            assertEquals(
                    "activation-info=ABCDEFG",
                    form);
        }

    @Test
        public void rejectsPageWithoutActivationInfo() {
            String broken =
                    PAGE.replace(
                            "activation-info-base64=\"QUJDREVGRw==\"",
                            "");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationChallengeCodec.parse(
                            broken.getBytes(
                                    StandardCharsets.UTF_8)));
        }

    @Test
        public void rejectsPageWithoutSubmitUrl() {
            String broken =
                    PAGE.replace(
                            "url=\"/deviceservices/deviceActivation\" ",
                            "");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ActivationChallengeCodec.parse(
                            broken.getBytes(
                                    StandardCharsets.UTF_8)));
        }

    // --- ActivationResponseCanonicalizerTest ---

    @Test
        public void defaultAndInvalidOverridePreserveSignedBytes() throws Exception {
            java.nio.file.Path directory = java.nio.file.Files.createTempDirectory("activation-delivery-");
            String previous = System.getProperty("watch.files");
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            try {
                System.setProperty("watch.files", directory.toString());
                var result = ActivationResponseCanonicalizer.maybeTransform(wire);
                assertEquals("raw", result.variant());
                assertFalse(result.changed());
                assertArrayEquals(wire, result.body());
                java.nio.file.Files.writeString(directory.resolve("activation-delivery-variant.txt"), "invalid");
                assertArrayEquals(wire, ActivationResponseCanonicalizer.maybeTransform(wire).body());
                java.nio.file.Files.writeString(directory.resolve("activation-delivery-variant.txt"), "bplist");
                assertTrue(ActivationResponseCanonicalizer.maybeTransform(wire).changed());
            } finally {
                if (previous == null) System.clearProperty("watch.files"); else System.setProperty("watch.files", previous);
                java.nio.file.Files.deleteIfExists(directory.resolve("activation-delivery-variant.txt"));
                java.nio.file.Files.delete(directory);
            }
        }

    @Test
        public void bplistMatchesPythonCanonicalReference() throws Exception {
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            byte[] reference =
                    resource("/activation/activation-record-2202-canonical.bplist");
            assertTrue(wire.length > reference.length);
            ActivationResponseCanonicalizer.Result result =
                    ActivationResponseCanonicalizer.maybeTransform(wire, "bplist");
            assertTrue(result.changed());
            assertEquals("bplist", result.variant());
            assertEquals(wire.length, result.inputLength());
            assertArrayEquals(reference, result.body());
        }

    @Test
        public void xmlVariantRoundTripsToSameCanonicalBinary() throws Exception {
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            byte[] reference =
                    resource("/activation/activation-record-2202-canonical.bplist");
            ActivationResponseCanonicalizer.Result xmlResult =
                    ActivationResponseCanonicalizer.maybeTransform(wire, "xml");
            assertTrue(xmlResult.changed());
            String xml = new String(xmlResult.body(), StandardCharsets.UTF_8);
            assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\""
                    + " \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                    + "<plist version=\"1.0\">\n<dict>\n"));
            assertTrue(xml.endsWith("</dict>\n</plist>\n"));
            assertTrue(xml.contains("\t<key>ActivationRecord</key>\n"));
            assertTrue(xml.contains("\t\t<key>unbrick</key>\n\t\t<true/>\n"));
            // Re-encoding the Apple-style XML must land on the same canonical
            // binary form, proving parser and writer are consistent.
            ActivationResponseCanonicalizer.Result reparsed =
                    ActivationResponseCanonicalizer.maybeTransform(
                            xmlResult.body(), "bplist");
            assertTrue(reparsed.changed());
            assertArrayEquals(reference, reparsed.body());
        }

    @Test
        public void recordBplistMatchesPythonCanonicalReference() throws Exception {
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            byte[] reference =
                    resource("/activation/activation-record-inner-2202.bplist");
            assertTrue(reference.length > 4096);
            ActivationResponseCanonicalizer.Result result =
                    ActivationResponseCanonicalizer.maybeTransform(
                            wire, "record-bplist");
            assertTrue(result.changed());
            assertEquals("record-bplist", result.variant());
            assertArrayEquals(reference, result.body());
            // The bare record carries the activation material on top level.
            Object decoded = AppleBinaryPropertyList.decode(result.body());
            assertTrue(decoded instanceof java.util.Map<?, ?>);
            java.util.Map<?, ?> record = (java.util.Map<?, ?>) decoded;
            assertTrue(record.containsKey("AccountToken"));
            assertTrue(record.containsKey("AccountTokenSignature"));
            assertTrue(record.containsKey("DeviceCertificate"));
            assertFalse(record.containsKey("ActivationRecord"));
        }

    @Test
        public void recordNoudcBplistStripsUniqueDeviceCertificate() throws Exception {
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            ActivationResponseCanonicalizer.Result result =
                    ActivationResponseCanonicalizer.maybeTransform(
                            wire, "record-noudc-bplist");
            assertTrue(result.changed());
            Object decoded = AppleBinaryPropertyList.decode(result.body());
            assertTrue(decoded instanceof java.util.Map<?, ?>);
            java.util.Map<?, ?> record = (java.util.Map<?, ?>) decoded;
            assertFalse(record.containsKey("UniqueDeviceCertificate"));
            assertTrue(record.containsKey("AccountToken"));
            assertTrue(record.containsKey("AccountTokenSignature"));
            assertTrue(record.containsKey("DeviceCertificate"));
            assertTrue(record.containsKey("unbrick"));
            assertEquals(7, record.size());
        }

    @Test
        public void rawVariantPassesBytesThrough() throws Exception {
            byte[] wire = resource("/activation/activation-resolved-body-2202.bin");
            ActivationResponseCanonicalizer.Result result =
                    ActivationResponseCanonicalizer.maybeTransform(wire, "raw");
            assertFalse(result.changed());
            assertArrayEquals(wire, result.body());
        }

    @Test
        public void buddymlRetryPagePassesThrough() throws Exception {
            byte[] buddyml = resource("/activation/activation-buddyml-retry-2132.bin");
            ActivationResponseCanonicalizer.Result result =
                    ActivationResponseCanonicalizer.maybeTransform(buddyml, "bplist");
            assertFalse(result.changed());
            assertArrayEquals(buddyml, result.body());
        }

    @Test
        public void garbageAndEmptyPassThrough() {
            assertFalse(ActivationResponseCanonicalizer.maybeTransform(
                    null, "bplist").changed());
            assertFalse(ActivationResponseCanonicalizer.maybeTransform(
                    new byte[0], "bplist").changed());
            assertFalse(ActivationResponseCanonicalizer.maybeTransform(
                    "bplist00-fake".getBytes(StandardCharsets.US_ASCII),
                    "bplist").changed());
            assertFalse(ActivationResponseCanonicalizer.maybeTransform(
                    "<plist><dict><key>Other</key><true/></dict></plist>"
                            .getBytes(StandardCharsets.UTF_8),
                    "bplist").changed());
        }

    private static byte[] resource(String name) throws Exception {
            try (InputStream input =
                    ActivationCodecsTest.class.getResourceAsStream(name)) {
                assertNotNull("missing test resource " + name, input);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                input.transferTo(out);
                return out.toByteArray();
            }
        }
}
