package dev.applewatchandroid.bridge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

public class SoftwareUpdateSessionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final UUID PAIR = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID EPOCH = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final long NOW = 100_000;
    static byte[] archive(String className, Map<String, Object> fields, Object... values) {
        List<Object> objects = new ArrayList<>(List.of("$null"));
        Map<String, Object> root = new LinkedHashMap<>(fields);
        root.put("$class", new AppleBinaryPropertyList.Uid(2));
        objects.add(root);
        objects.add(Map.of("$classname", className, "$classes", List.of(className, "NSObject")));
        objects.addAll(List.of(values));
        return AppleBinaryPropertyList.encode(Map.of("$archiver", "NSKeyedArchiver", "$version", 100000L,
                "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
    }
    static byte[] descriptor(String build, boolean terms) {
        return archive("SUBDescriptor", Map.of("productVersion", new AppleBinaryPropertyList.Uid(3),
                "productBuildVersion", new AppleBinaryPropertyList.Uid(4),
                "downloadSize", 1000000L, "TotalRequiredFreeSpace", 2000000L,
                "userDidAcceptTermsAndConditions", terms), "27.0.1", build);
    }
    static byte[] nil() { return archive("NSNull", Map.of()); }
    private SoftwareUpdateSession session(Path dir, String build) throws Exception {
        return new SoftwareUpdateSession(PAIR, EPOCH, "26.2", build, dir);
    }
    private static void state(SoftwareUpdateSession session, int nativeState, byte[] descriptor, long now) throws Exception {
        String id = UUID.randomUUID().toString();
        session.queued(id, session.prepare("UPDATE_QUERY", now));
        assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", (long) nativeState,
                "Descriptor", descriptor)), id, now));
    }
    private static Map<?, ?> snapshot(SoftwareUpdateSession session) {
        return (Map<?, ?>) BoundedJson.decode(session.json().getBytes(java.nio.charset.StandardCharsets.UTF_8), 8192);
    }
    @Test public void nativeDescriptorBytesArePreservedWithoutInventingPasscode() {
        byte[] source = descriptor("24R365", true);
        Map<?, ?> request = SoftwareUpdateCodec.message(SoftwareUpdateCodec.request(SoftwareUpdateCodec.INSTALL, source));
        assertArrayEquals(source, (byte[]) request.get("Descriptor"));
        assertEquals("InstallUpdate", request.get("MessageType"));
        assertFalse(request.containsKey("Passcode"));
    }
    @Test public void archiveRejectsOtherClassesAndBadReferences() {
        assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.descriptor(archive("NSObject", Map.of())));
        assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.descriptor(archive("SUBDescriptor",
                Map.of("productVersion", new AppleBinaryPropertyList.Uid(9000)))));
        assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.errorCode("not an archive"));
        assertNull(SoftwareUpdateCodec.progress(nil()));
    }
    @Test public void queryRequiresCorrelatedNewestResponse() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            byte[] reply = AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L, "Descriptor", nil()));
            assertFalse(session.receive(reply, null, NOW));
            String old = UUID.randomUUID().toString(), current = UUID.randomUUID().toString();
            session.queued(old, session.prepare("UPDATE_QUERY", NOW));
            session.queued(current, session.prepare("UPDATE_QUERY", NOW));
            assertFalse(session.receive(reply, old, NOW));
            assertTrue(session.receive(reply, current, NOW));
            assertFalse(session.receive(reply, current, NOW));
        }
    }
    @Test public void unsolicitedScanSupersedesOlderQuery() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            String old = UUID.randomUUID().toString();
            session.queued(old, session.prepare("UPDATE_QUERY", NOW));
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "ScanResult",
                    "Descriptor", descriptor("24R365", true), "Error", nil())), null, NOW));
            assertFalse(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L,
                    "Descriptor", nil())), old, NOW + 1));
            assertEquals("AVAILABLE", snapshot(session).get("phase"));
        }
    }
    @Test public void downloadRequiresFreshMatchingDescriptorAndNativeTerms() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW));
            state(session, 3, descriptor("24R365", false), NOW);
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW));
            state(session, 3, descriptor("24R365", true), NOW);
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R366", NOW));
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW + 60001));
            assertEquals("StartDownload", SoftwareUpdateCodec.message(session.prepare("UPDATE_DOWNLOAD:24R365", NOW)).get("MessageType"));
            assertEquals("AVAILABLE", snapshot(session).get("phase")); // Queue preparation isn't native progress.
        }
    }
    @Test public void installRequiresPreparedAndCannotBeRepeatedAfterAmbiguousSubmission() throws Exception {
        Path dir = temporary.newFolder().toPath();
        try (var session = session(dir, "23S303")) {
            state(session, 3, descriptor("24R365", true), NOW);
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW));
            state(session, 6, descriptor("24R365", true), NOW);
            session.prepare("UPDATE_INSTALL:24R365", NOW);
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW));
            assertEquals(Boolean.TRUE, snapshot(session).get("installAttempted"));
        }
        try (var resumed = session(dir, "23S303")) {
            state(resumed, 6, descriptor("24R365", true), NOW);
            assertThrows(IllegalStateException.class, () -> resumed.prepare("UPDATE_INSTALL:24R365", NOW));
            assertFalse(Files.readString(dir.resolve("watch-update-checkpoint.json")).contains("Descriptor"));
        }
    }
    @Test public void installedStateTenDoesNotMeanBootedSuccess() throws Exception {
        Path dir = temporary.newFolder().toPath();
        try (var session = session(dir, "23S303")) {
            state(session, 6, descriptor("24R365", true), NOW);
            session.prepare("UPDATE_INSTALL:24R365", NOW);
            state(session, 10, descriptor("24R365", true), NOW);
            assertEquals("VERIFYING_RESTART", snapshot(session).get("phase"));
        }
        try (var resumed = session(dir, "23S303")) {
            state(resumed, 1, nil(), NOW);
            assertNotEquals("COMPLETE", snapshot(resumed).get("phase"));
        }
        try (var resumed = session(dir, "24R365")) {
            state(resumed, 1, nil(), NOW);
            assertEquals("COMPLETE", snapshot(resumed).get("phase"));
            assertFalse(Files.exists(dir.resolve("watch-update-checkpoint.json")));
        }
    }
    @Test public void anotherNativeTargetCannotReplacePendingInstallTarget() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            state(session, 6, descriptor("24R365", true), NOW);
            session.prepare("UPDATE_INSTALL:24R365", NOW);
            state(session, 1, descriptor("23S303", true), NOW);
            assertEquals("24R365", snapshot(session).get("targetBuild"));
            assertNotEquals("COMPLETE", snapshot(session).get("phase"));
        }
    }
    @Test public void emptyScanClearsOldDescriptorAndUnknownStatesDoNotCommit() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            state(session, 3, descriptor("24R365", true), NOW);
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "ScanResult",
                    "Descriptor", nil(), "Error", nil())), null, NOW));
            assertNull(snapshot(session).get("targetBuild"));
            assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
            String before = session.json();
            String id = UUID.randomUUID().toString();
            session.queued(id, session.prepare("UPDATE_QUERY", NOW));
            assertThrows(IllegalArgumentException.class, () -> session.receive(
                    AppleBinaryPropertyList.encode(Map.of("ManagerState", 99L)), id, NOW));
            assertEquals(before, session.json());
        }
    }
    @Test public void corruptCheckpointFailsClosedAndNoAgreementIsAcceptedBlindly() throws Exception {
        Path dir = temporary.newFolder().toPath();
        Files.writeString(dir.resolve("watch-update-checkpoint.json"), "{invalid");
        assertThrows(java.io.IOException.class, () -> session(dir, "23S303"));
        assertFalse(SoftwareUpdateSession.allows("UPDATE_TERMS:24R365\nSTOP"));
        assertFalse(SoftwareUpdateSession.allows("UPDATE_INSTALL:24R365\nSTOP"));
        // Without agreement text to show, acceptance is never sent.
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            state(session, 3, descriptor("24R365", false), NOW);
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_TERMS:24R365", NOW + 1));
        }
    }
    @Test public void malformedDescriptorCannotRefreshAStalePreparedArchive() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            state(session, 6, descriptor("24R365", true), NOW);
            String id = UUID.randomUUID().toString();
            session.queued(id, session.prepare("UPDATE_QUERY", NOW));
            assertThrows(IllegalArgumentException.class, () -> session.receive(AppleBinaryPropertyList.encode(
                    Map.of("ManagerState", 6L, "Descriptor", "invalid")), id, NOW + 1));
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW + 60001));
            state(session, 6, nil(), NOW + 60002);
            assertNull(snapshot(session).get("targetBuild"));
            assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW + 60002));
        }
    }

    @Test public void extractsSubDocumentationLicenseTermsAndClassifiesNativeErrors() throws Exception {
        byte[] htmlBytes = ("\uFEFF<!doctype html><html><head><title>Ignored</title><style>body{}</style></head>"
                + "<body><script>bad()</script><h1>Apple Watch Terms</h1>"
                + "<p>Read <a href=\"https://www.apple.com/legal\">Legal &amp; Terms</a> carefully. Validità.</p></body></html>")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$class", new AppleBinaryPropertyList.Uid(2));
        root.put("productVersion", new AppleBinaryPropertyList.Uid(3));
        root.put("productBuildVersion", new AppleBinaryPropertyList.Uid(4));
        root.put("downloadSize", 1000000L);
        root.put("TotalRequiredFreeSpace", 2000000L);
        root.put("userDidAcceptTermsAndConditions", false);
        root.put("documentation", new AppleBinaryPropertyList.Uid(5));
        objects.add(root);
        objects.add(Map.of("$classname", "SUBDescriptor", "$classes", List.of("SUBDescriptor", "NSObject")));
        objects.add("27.0.1");
        objects.add("24R365");
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("$class", new AppleBinaryPropertyList.Uid(6));
        doc.put("licenseAgreement", new AppleBinaryPropertyList.Uid(7));
        objects.add(doc);
        objects.add(Map.of("$classname", "SUBDocumentation", "$classes", List.of("SUBDocumentation", "NSObject")));
        objects.add(htmlBytes);
        byte[] descriptorWithTerms = AppleBinaryPropertyList.encode(Map.of(
                "$archiver", "NSKeyedArchiver", "$version", 100000L,
                "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));

        Path dir = temporary.newFolder().toPath();
        try (var session = session(dir, "23S303")) {
            state(session, 3, descriptorWithTerms, NOW);
            Map<?, ?> snap = snapshot(session);
            assertEquals(Boolean.TRUE, snap.get("termsAvailable"));
            String terms = session.currentTermsText();
            assertNotNull(terms);
            assertTrue(terms.contains("Apple Watch Terms"));
            assertTrue(terms.contains("Legal & Terms (https://www.apple.com/legal)"));
            assertFalse(terms.contains("bad()"));
            assertFalse(terms.contains("Ignored"));
            assertTrue(terms.contains("Validità."));
            assertEquals(terms, Files.readString(dir.resolve("watch-update-terms-24R365.txt")));
            assertFalse(Files.exists(dir.resolve("watch-update-terms-24R365.tmp")));

            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "DisplayTerms")), null, NOW + 1));
            assertEquals(1.0, ((Number) snapshot(session).get("termsRequests")).doubleValue(), 0.0);

            byte[] subErr34 = archive("NSError", Map.of(
                    "NSCode", 34L, "NSDomain", new AppleBinaryPropertyList.Uid(3)), "SUBError");
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                    "MessageType", "ShowDownloadandPrepareError", "Error", subErr34)), null, NOW + 2));
            Map<?, ?> errSnap = snapshot(session);
            assertEquals("FAILED", errSnap.get("phase"));
            assertEquals("SUBError", errSnap.get("errorDomain"));
            assertEquals("Update requires companion update", errSnap.get("errorDiagnostic"));

            byte[] maErr65 = archive("NSError", Map.of(
                    "NSCode", 65L, "NSDomain", new AppleBinaryPropertyList.Uid(3)),
                    "com.apple.MobileAssetError.Download");
            var maInfo = SoftwareUpdateCodec.errorInfo(maErr65);
            assertEquals("com.apple.MobileAssetError.Download", maInfo.domain());
            assertEquals(65L, maInfo.code());
            assertEquals("MADownloadNotConnectedToInternet", maInfo.diagnostic());
        }
    }

    @Test public void stateReplyWithoutDescriptorKeyClearsDescriptorAndReportsIdle() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "23S303")) {
            state(session, 3, descriptor("24R365", true), NOW);
            String id = UUID.randomUUID().toString();
            session.queued(id, session.prepare("UPDATE_QUERY", NOW + 1));
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L)), id, NOW + 1));
            assertEquals("IDLE", snapshot(session).get("phase"));
            assertNull(snapshot(session).get("targetBuild"));
        }
    }

    @Test public void describeLogsDeepUnderlyingErrorsScalarsAndRedactsIdentifiers() {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        // 1: root NSError (SUBError 12)
        Map<String, Object> rootErr = new LinkedHashMap<>();
        rootErr.put("$class", new AppleBinaryPropertyList.Uid(2));
        rootErr.put("NSDomain", new AppleBinaryPropertyList.Uid(3));
        rootErr.put("NSCode", 12L);
        rootErr.put("NSUserInfo", new AppleBinaryPropertyList.Uid(4));
        objects.add(rootErr);
        // 2: NSError class
        objects.add(Map.of("$classname", "NSError", "$classes", List.of("NSError", "NSObject")));
        // 3: SUBError
        objects.add("SUBError");
        // 4: root NSUserInfo
        Map<String, Object> rootInfo = new LinkedHashMap<>();
        rootInfo.put("$class", new AppleBinaryPropertyList.Uid(5));
        rootInfo.put("NS.keys", List.of(
                new AppleBinaryPropertyList.Uid(6),
                new AppleBinaryPropertyList.Uid(7)));
        rootInfo.put("NS.objects", List.of(
                new AppleBinaryPropertyList.Uid(8),
                new AppleBinaryPropertyList.Uid(9)));
        objects.add(rootInfo);
        // 5: NSDictionary class
        objects.add(Map.of("$classname", "NSDictionary", "$classes", List.of("NSDictionary", "NSObject")));
        // 6,7: keys
        objects.add("NSUnderlyingError");
        objects.add("DeviceIdentifier");
        // 8: nested NSError (MobileSoftwareUpdateErrorDomain 2)
        Map<String, Object> innerErr = new LinkedHashMap<>();
        innerErr.put("$class", new AppleBinaryPropertyList.Uid(2));
        innerErr.put("NSDomain", new AppleBinaryPropertyList.Uid(10));
        innerErr.put("NSCode", 2L);
        innerErr.put("NSUserInfo", new AppleBinaryPropertyList.Uid(11));
        objects.add(innerErr);
        // 9: sensitive string that must NOT be logged
        objects.add("SECRET-ECID-12345");
        // 10: MobileSoftwareUpdateErrorDomain
        objects.add("MobileSoftwareUpdateErrorDomain");
        // 11: inner NSUserInfo
        Map<String, Object> innerInfo = new LinkedHashMap<>();
        innerInfo.put("$class", new AppleBinaryPropertyList.Uid(5));
        innerInfo.put("NS.keys", List.of(
                new AppleBinaryPropertyList.Uid(12),
                new AppleBinaryPropertyList.Uid(13),
                new AppleBinaryPropertyList.Uid(14)));
        innerInfo.put("NS.objects", List.of(
                Boolean.TRUE,
                new AppleBinaryPropertyList.Uid(15),
                new AppleBinaryPropertyList.Uid(16)));
        objects.add(innerInfo);
        // 12,13,14: keys
        objects.add("target_update");
        objects.add("NSLocalizedDescription");
        objects.add("NSMultipleUnderlyingErrorsKey");
        // 15: description string
        objects.add("could not obtain device identity information");
        // 16: NSArray of deep leaf error
        Map<String, Object> arr = new LinkedHashMap<>();
        arr.put("$class", new AppleBinaryPropertyList.Uid(17));
        arr.put("NS.objects", List.of(new AppleBinaryPropertyList.Uid(18)));
        objects.add(arr);
        // 17: NSArray class
        objects.add(Map.of("$classname", "NSArray", "$classes", List.of("NSArray", "NSObject")));
        // 18: deep NSError (depth 2)
        Map<String, Object> deepErr = new LinkedHashMap<>();
        deepErr.put("$class", new AppleBinaryPropertyList.Uid(2));
        deepErr.put("NSDomain", new AppleBinaryPropertyList.Uid(19));
        deepErr.put("NSCode", 77L);
        objects.add(deepErr);
        // 19: deep domain
        objects.add("AMAuthInstallErrorDomain");

        byte[] errBytes = AppleBinaryPropertyList.encode(Map.of(
                "$archiver", "NSKeyedArchiver", "$version", 100000L,
                "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
        byte[] msg = AppleBinaryPropertyList.encode(Map.of("MessageType", "ShowInstallError", "Error", errBytes));

        String described = SoftwareUpdateCodec.describe(msg);
        assertTrue(described.contains("error SUBError 12"));
        assertTrue(described.contains("error MobileSoftwareUpdateErrorDomain 2"));
        assertTrue(described.contains("target_update=true"));
        assertTrue(described.contains("NSLocalizedDescription=\"could not obtain device identity information\""));
        assertTrue(described.contains("NSMultipleUnderlyingErrorsKey[1]"));
        assertTrue(described.contains("error AMAuthInstallErrorDomain 77"));
        assertFalse(described.contains("SECRET-ECID-12345"));
    }

    @Test public void addClientPayloadAndCorrelatedScanRepliesUpdateState() throws Exception {
        try (var session = session(temporary.newFolder().toPath(), "16U569")) {
            byte[] addClient = session.prepareAddClient();
            assertEquals("AddClient", SoftwareUpdateCodec.message(addClient).get("MessageType"));

            // Correlated synchronous ManagerState=2 reply to ScanForUpdates -> CHECKING
            String scanId1 = UUID.randomUUID().toString();
            byte[] scanReq1 = session.prepare("UPDATE_SCAN", NOW);
            assertEquals("ScanForUpdates", SoftwareUpdateCodec.message(scanReq1).get("MessageType"));
            session.queued(scanId1, scanReq1);
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 2L)), scanId1, NOW + 10));
            assertEquals("CHECKING", snapshot(session).get("phase"));

            // Correlated synchronous Descriptor=nil, Error=nil reply (without MessageType) completes scan
            String scanId2 = UUID.randomUUID().toString();
            session.queued(scanId2, session.prepare("UPDATE_SCAN", NOW + 20));
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                    "Descriptor", nil(), "Error", nil())), scanId2, NOW + 30));
            assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
            assertEquals("IDLE", snapshot(session).get("phase"));

            // Correlated synchronous Descriptor reply without MessageType surfaces AVAILABLE
            String scanId3 = UUID.randomUUID().toString();
            session.queued(scanId3, session.prepare("UPDATE_SCAN", NOW + 40));
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                    "Descriptor", descriptor("16U599", true), "Error", nil())), scanId3, NOW + 50));
            assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
            assertEquals("AVAILABLE", snapshot(session).get("phase"));
            assertEquals("16U599", snapshot(session).get("targetBuild"));
        }
    }
}
