package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class DiagnosticsAndSysdiagnoseTest {
    private static final String REQUEST = "00112233-4455-6677-8899-aabbccddeeff";
    private static final byte[] NONCE = "6B48CE92-7491-49EC-B1D7-231F0B550127".getBytes(StandardCharsets.US_ASCII);

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @After
    public void resetDiagnosticLogPolicy() {
        DiagnosticLogPolicy.setVerbose(false);
    }

    private static byte[] sysdiagnoseFixture(String name) throws IOException {
        return BridgeTestResources.readBytes("sysdiagnose/" + name);
    }

    // --- ClipboardLogText ---

    @Test
    public void preservesSmallLogsAndEmptyText() {
        assertEquals("", ClipboardLogText.tail(""));
        assertEquals("first\nlast\n", ClipboardLogText.tail("first\nlast\n"));
    }

    @Test
    public void keepsLatestCompleteLinesFromMultiMegabyteJournal() {
        String journal = "old log entry\n".repeat(400000) + "latest entry\n";
        String result = ClipboardLogText.tail(journal);
        assertTrue(result.length() <= ClipboardLogText.MAX_CHARACTERS);
        assertTrue(result.startsWith("old log entry\n"));
        assertTrue(result.endsWith("latest entry\n"));
    }

    @Test
    public void preservesLineAtExactBoundary() {
        String line = "x".repeat(ClipboardLogText.MAX_CHARACTERS - 1) + "\n";
        assertEquals(line, ClipboardLogText.tail("older\n" + line));
    }

    @Test
    public void boundsOneOversizedLineIncludingItsFinalNewline() {
        String line = "x".repeat(ClipboardLogText.MAX_CHARACTERS * 2) + "\n";
        String result = ClipboardLogText.tail(line);
        assertEquals(ClipboardLogText.MAX_CHARACTERS, result.length());
        assertTrue(result.endsWith("\n"));
    }

    @Test
    public void neverSplitsSurrogatePairAtStart() {
        String journal = "old" + "\ud83d\ude00" + "x".repeat(ClipboardLogText.MAX_CHARACTERS - 1);
        String result = ClipboardLogText.tail(journal);
        assertEquals("x".repeat(ClipboardLogText.MAX_CHARACTERS - 1), result);
    }

    // --- DiagnosticLogPolicy ---

    @Test
    public void releaseDefaultIsQuiet() {
        assertFalse(DiagnosticLogPolicy.verbose());
    }

    @Test
    public void perPacketTrafficIsRoutine() {
        for (String line : new String[]{
            "[ERTM TX] RR: reqSeq=12",
            "[ERTM RX cid=0x0041] iframe: txSeq=3 reqSeq=4 sduLen=10 expectedSeq=3 unacked=0 nextTx=4",
            "[ERTM ACK IGNORED cid=0x0041] reqSeq=1 base=2 dist=63 unacked=0 nextTx=2 lastInfoReqSeq=1",
            "NORMAL IDS RX 1/1 TX: cid=0x0041 fragment=1/1 aclBytes=27; bytes logged=false",
            "NORMAL ERTM KEEPALIVE RR TX: cid=0x0041 fragment=1/1 aclBytes=12; bytes logged=false",
            "NORMAL RX: cid=0x0041 payloadBytes=2; bytes logged=false",
            "HCI ACL CREDIT STATUS: used=1/4 sent=10953 completed=10952 reclaimed=0",
            "[TCP RX] port 61314->50281: seq=1 ack=2 len=0 flags=0x10",
            "[TCP Router] accept: dc=CLASS_D 61314->50281 ep=id=1 seq=1 ackNum=2 syn=false ack=true fin=false rst=false payloadLen=0 win=1024 optLen=2 optHex=[01 01] srcIp=fe80::1 dstIp=fe80::2 localC=x remoteC=y localD=x remoteD=y",
            "[Lowpan OUT] src=a dst=b nextHdr=6 hopL=64 upLen=20",
            "[LiveIds] acceptFrame: rxPayload=12 -> ertmFrames=1 idsEvents=0 passthroughIp=0",
            "IDS EVENT: type=ACK_SENT service=nano-class-c topic=none protobufType=none",
            "IDS EVENT: type=PROTOBUF_RECEIVED service=nano-class-c topic=x",
        }) {
            assertTrue(line, DiagnosticLogPolicy.isRoutineTraffic(line));
            assertFalse(line, DiagnosticLogPolicy.shouldLog(line));
        }
    }

    @Test
    public void errorsRetransmissionsAndStateChangesAreAlwaysKept() {
        for (String line : new String[]{
            "[ERTM RX] REJ reqSeq=4 retransmitting 2 frames (unacked=2)",
            "[ERTM TX] timer retransmit: txSeq=5 frames=1 send=1",
            "[TCP TX RETRANSMIT] timer streams=C:61314->50281=741",
            "HCI ACL CREDIT WAIT: used=4/4 sent=10953 completed=10949 reclaimed=0",
            "IDS EVENT: type=CONTROL_HELLO_RECEIVED service=control",
            "IDS EVENT: type=SEND_FAILED service=nano-class-c",
            "LINK POWER: mode=IOS (configured=IOS)",
            "LE PARAMETERS: now interval=75.00ms latency=4 timeout=5000ms (idle).",
            "",
        }) {
            assertTrue(line, DiagnosticLogPolicy.shouldLog(line));
        }
        assertTrue(DiagnosticLogPolicy.shouldLog(null));
    }

    @Test
    public void verboseReEnablesEverything() {
        DiagnosticLogPolicy.setVerbose(true);
        assertTrue(DiagnosticLogPolicy.shouldLog("[ERTM TX] RR: reqSeq=12"));
        assertTrue(DiagnosticLogPolicy.isRoutineTraffic("[ERTM TX] RR: reqSeq=12"));
    }

    // --- NanoSystemSettingsDiagnostics ---

    @Test
    public void readsLegacyAndCategorizedPathsWithoutLoggingTheirValues() {
        var client = new NanoSystemSettingsDiagnostics();
        client.queued(24, REQUEST);
        byte[] category = BridgeTestBytes.concat(
                new byte[]{8, 2},
                BridgeTestProto.fieldString(2, "/private/var/mobile/sysdiagnose"),
                BridgeTestProto.fieldString(3, "private-device-sysdiagnose.tar.gz"),
                BridgeTestProto.fieldString(3, "private-app.ips"));
        byte[] payload = BridgeTestBytes.concat(
                BridgeTestProto.fieldString(1, "old-private-name.ips"),
                BridgeTestProto.fieldBytes(2, category),
                new byte[]{0x78, 1});
        String result = client.response(25, true, REQUEST, payload);
        assertNotNull(result);
        assertTrue(result.contains("files=3"));
        assertTrue(result.contains("categories={2=2}"));
        assertFalse(result.contains("private-device"));
        assertFalse(result.contains("private-app"));
        assertFalse(result.contains("old-private-name"));
        assertEquals(3, client.files().size());
        assertEquals(2, client.files().get(1).category);
        assertEquals("/private/var/mobile/sysdiagnose", client.files().get(1).directory);
        assertThrows(UnsupportedOperationException.class, () -> client.files().clear());
    }

    @Test
    public void requiresMatchingRequestTypeIdentifierAndResponseBit() {
        var client = new NanoSystemSettingsDiagnostics();
        client.queued(24, REQUEST);
        assertNull(client.response(25, true, UUID.randomUUID().toString(), new byte[0]));
        assertNull(client.response(25, false, REQUEST, new byte[0]));
        assertNull(client.response(6, true, REQUEST, new byte[0]));
        assertNotNull(client.response(25, true, REQUEST, new byte[0]));
        assertNull(client.response(25, true, REQUEST, new byte[0]));
        client.queued(24, REQUEST);
        client.reset();
        assertNull(client.response(25, true, REQUEST, new byte[0]));
        assertTrue(client.files().isEmpty());
    }

    @Test
    public void malformedOrExcessiveResponseCannotReplacePreviousInventory() {
        var client = new NanoSystemSettingsDiagnostics();
        client.queued(24, REQUEST);
        client.response(25, true, REQUEST, BridgeTestProto.fieldString(1, "known.ips"));
        for (byte[] invalid : new byte[][]{
            new byte[]{10, 5, 1},
            new byte[]{10, 1, (byte) 255},
            new byte[]{8, 1},
            new byte[]{0},
            BridgeTestProto.fieldString(1, "bad\npath"),
            new byte[256 * 1024 + 1]
        }) {
            client.queued(24, REQUEST);
            assertThrows(IllegalArgumentException.class, () -> client.response(25, true, REQUEST, invalid));
            assertEquals("known.ips", client.files().get(0).path);
        }
        ByteArrayOutputStream oversized = new ByteArrayOutputStream();
        for (int i = 0; i < 1025; i++) {
            oversized.writeBytes(BridgeTestProto.fieldString(1, "x"));
        }
        client.queued(24, REQUEST);
        assertThrows(
                IllegalArgumentException.class,
                () -> client.response(25, true, REQUEST, oversized.toByteArray()));
        assertEquals("known.ips", client.files().get(0).path);
    }

    @Test
    public void requestSurfaceIsReadOnlyAndAboutValuesStayPrivate() {
        for (int type : new int[]{5, 24}) {
            NanoSystemSettingsDiagnostics.requireReadOnlyRequest(type, new byte[0]);
        }
        for (int type : new int[]{7, 8, 15, 19, 26, 27}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoSystemSettingsDiagnostics.requireReadOnlyRequest(type, new byte[0]));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> NanoSystemSettingsDiagnostics.requireReadOnlyRequest(24, new byte[]{1}));
        var route = IdsApplicationRoute.forTopic(NanoSystemSettingsDiagnostics.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, route.idsProtectionClass);
        assertEquals(300, route.idsPriority);
        var client = new NanoSystemSettingsDiagnostics();
        client.queued(5, REQUEST);
        String result = client.response(6, true, REQUEST, new byte[]{8, 42});
        assertTrue(result.contains("fields={1=1}"));
        assertFalse(result.contains("private-serial"));
    }

    @Test
    public void aboutScalarsFollowNativeFieldNumbersAndAbsenceRemainsUnknown() {
        var decoded = NanoSystemSettingsDiagnostics.decodeAbout(
                new byte[]{8, 42, 16, 3, 24, 4, 32, 5, 40, 99, 48, 1, 56, 7, 64, 8, 72, 1});
        assertEquals(Long.valueOf(42), decoded.availableStorageBytes());
        assertEquals(Long.valueOf(3), decoded.apps());
        assertEquals(Long.valueOf(4), decoded.songs());
        assertEquals(Long.valueOf(5), decoded.photos());
        assertEquals(Long.valueOf(99), decoded.batteryCapacity());
        assertEquals(Boolean.TRUE, decoded.charging());
        assertEquals(Long.valueOf(7), decoded.purgeableBytes());
        assertEquals(Long.valueOf(8), decoded.userDeletableBytes());
        assertNull(NanoSystemSettingsDiagnostics.decodeAbout(new byte[0]).batteryCapacity());
        assertNull(NanoSystemSettingsDiagnostics.decodeAbout(new byte[]{40, 0}).charging());
        assertEquals(Boolean.FALSE, NanoSystemSettingsDiagnostics.decodeAbout(new byte[]{48, 0}).charging());
    }

    @Test
    public void invalidAboutCannotReplaceAnObservationAndResetDiscardsIt() {
        var client = new NanoSystemSettingsDiagnostics();
        client.queued(5, REQUEST);
        assertNull(client.response(6, false, REQUEST, new byte[]{40, 99}));
        assertNull(client.about());
        client.response(6, true, REQUEST, new byte[]{40, 99, 48, 1});
        assertEquals(Long.valueOf(99), client.about().batteryCapacity());
        for (byte[] invalid : new byte[][]{
            new byte[]{40},
            new byte[]{40, 1, 40, 2},
            new byte[]{48, 2},
            new byte[]{42, 0},
            new byte[]{40, (byte) 128}
        }) {
            client.queued(5, REQUEST);
            assertThrows(IllegalArgumentException.class, () -> client.response(6, true, REQUEST, invalid));
            assertEquals(Long.valueOf(99), client.about().batteryCapacity());
        }
        client.reset();
        assertNull(client.about());
        assertNull(client.response(6, true, REQUEST, new byte[]{40, 0}));
    }

    // --- SysdiagnoseArchiveInventory ---

    @Test
    public void nativeInventoryRequiresMatchingRequestAndPersistsPrivately() throws Exception {
        SysdiagnoseArchiveInventory inventory = new SysdiagnoseArchiveInventory();
        Path parent = temporary.getRoot().toPath();
        byte[] nativeReply = sysdiagnoseFixture("list-native.bplist");
        assertNull(inventory.receive(7, nativeReply, parent));
        inventory.queued(6, NONCE);
        assertNull(inventory.receive(7, sysdiagnoseFixture("mismatch-native.bplist"), parent));
        assertNull(inventory.receive(9, nativeReply, parent));
        SysdiagnoseArchiveInventory.Observation result = inventory.receive(7, nativeReply, parent);
        assertTrue(result.correlated);
        assertEquals(new String(NONCE, StandardCharsets.US_ASCII), result.correlation);
        assertEquals(1, result.entries);
        assertArrayEquals(nativeReply, Files.readAllBytes(result.file));
        assertEquals(
                PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(result.file.getParent()));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(result.file));
        assertNull(inventory.receive(7, nativeReply, parent));
    }

    @Test
    public void nativeEmptyInventoryIsExplicitlyUncorrelated() throws Exception {
        SysdiagnoseArchiveInventory inventory = new SysdiagnoseArchiveInventory();
        inventory.queued(6, NONCE);
        SysdiagnoseArchiveInventory.Observation result =
                inventory.receive(7, sysdiagnoseFixture("empty-native.bplist"), temporary.getRoot().toPath());
        assertFalse(result.correlated);
        assertNull(result.correlation);
        assertEquals(0, result.entries);
        assertNull(inventory.receive(7, sysdiagnoseFixture("empty-native.bplist"), temporary.getRoot().toPath()));
    }

    @Test
    public void rejectCollectionCancellationTransferAndNonUuidRequests() {
        SysdiagnoseArchiveInventory.requireReadOnlyRequest(6, NONCE);
        for (int type : new int[]{1, 2, 3, 4, 5, 7, 8, 9}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SysdiagnoseArchiveInventory.requireReadOnlyRequest(type, NONCE));
        }
        for (byte[] payload : new byte[][]{
            null, new byte[0], new byte[36], "../archive".getBytes(StandardCharsets.UTF_8)
        }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SysdiagnoseArchiveInventory.requireReadOnlyRequest(6, payload));
        }
        assertEquals(
                IdsUtunConnectionName.PROTECTION_CLASS_C,
                IdsApplicationRoute.forTopic(SysdiagnoseArchiveInventory.TOPIC).idsProtectionClass);
    }

    @Test
    public void malformedOversizedAndStorageFailureDoNotConsumeRequest() throws Exception {
        SysdiagnoseArchiveInventory inventory = new SysdiagnoseArchiveInventory();
        inventory.queued(6, NONCE);
        Path parent = temporary.getRoot().toPath();
        assertThrows(
                IllegalArgumentException.class,
                () -> inventory.receive(7, new byte[SysdiagnoseArchiveInventory.MAX_BYTES + 1], parent));
        assertThrows(
                IllegalArgumentException.class,
                () -> inventory.receive(7, "not an archive".getBytes(StandardCharsets.UTF_8), parent));
        assertThrows(
                IOException.class,
                () -> inventory.receive(7, sysdiagnoseFixture("list-native.bplist"), parent.resolve("missing")));
        assertNotNull(inventory.receive(7, sysdiagnoseFixture("list-native.bplist"), parent));
    }

    // --- SysdiagnoseCollection ---

    @Test
    public void explicitCollectionOnlyAndPrivateBoundedStatus() throws Exception {
        var collection = new SysdiagnoseCollection();
        var parent = temporary.getRoot().toPath();
        byte[] status = "synthetic-status".getBytes(StandardCharsets.UTF_8);
        assertNull(collection.receive(5, status, parent));
        collection.queued(6, NONCE);
        assertNull(collection.receive(5, status, parent));
        collection.queued(1, NONCE);
        var file = collection.receive(5, status, parent);
        assertArrayEquals(status, Files.readAllBytes(file));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file));
        assertThrows(
                IllegalArgumentException.class,
                () -> collection.receive(4, new byte[SysdiagnoseArchiveInventory.MAX_BYTES + 1], parent));
        collection.reset();
        assertNull(collection.receive(5, status, parent));
    }

    @Test
    public void cancellationAndUnboundedTransferSelectorsRemainUnsupported() {
        SysdiagnoseCollection.requireDiagnosticRequest(8, NONCE);
        SysdiagnoseCollection.requireDiagnosticRequest(
                8, "sysdiagnose_1970.01.01_12-42-01+0200_Watch-OS_Watch_23S303.tar.gz".getBytes(StandardCharsets.US_ASCII));
        SysdiagnoseCollection.requireDiagnosticRequest(3, "CompanionTimedout".getBytes(StandardCharsets.US_ASCII));
        for (int type : new int[]{2, 3, 4, 5, 7, 9}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SysdiagnoseCollection.requireDiagnosticRequest(type, NONCE));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> SysdiagnoseCollection.requireDiagnosticRequest(1, new byte[36]));
        assertThrows(
                IllegalArgumentException.class,
                () -> SysdiagnoseCollection.requireDiagnosticRequest(8, "../archive".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void sysdiagnoseInventoryExtractsSafeBasenamesCapsAt64AndClearsOnDisconnect() throws Exception {
        // 1. Native fixture extracts sanitized basename
        SysdiagnoseArchiveInventory inventory = new SysdiagnoseArchiveInventory();
        inventory.queued(6, NONCE);
        SysdiagnoseArchiveInventory.Observation nativeObs =
                inventory.receive(7, sysdiagnoseFixture("list-native.bplist"), temporary.getRoot().toPath());
        assertNotNull(nativeObs);
        assertEquals(List.of("sysdiagnose_fixture.tar.gz"), nativeObs.archives);

        // 2. Empty inventory yields empty archive list
        inventory.queued(6, NONCE);
        SysdiagnoseArchiveInventory.Observation emptyObs =
                inventory.receive(7, sysdiagnoseFixture("empty-native.bplist"), temporary.getRoot().toPath());
        assertNotNull(emptyObs);
        assertTrue(emptyObs.archives.isEmpty());

        // 3. Synthetic keyed archive with full paths, traversal attempts, unsafe names, and >64 valid entries
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        List<AppleBinaryPropertyList.Uid> itemUids = new ArrayList<>();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$class", new AppleBinaryPropertyList.Uid(2));
        root.put("NS.objects", itemUids);
        objects.add(root);
        objects.add(Map.of("$classname", "NSArray", "$classes", List.of("NSArray", "NSObject")));
        itemUids.add(new AppleBinaryPropertyList.Uid(objects.size()));
        objects.add(new String(NONCE, StandardCharsets.US_ASCII));
        // Unsafe entries that must be filtered out:
        for (String bad : List.of(
                "../sysdiagnose_evil.tar.gz",
                "/var/mobile/../sysdiagnose_escape.tar.gz",
                "not_a_sysdiagnose.zip",
                "sysdiagnose_bad\nname.tar.gz",
                "sysdiagnose_bad..dots.tar.gz")) {
            itemUids.add(new AppleBinaryPropertyList.Uid(objects.size()));
            objects.add(bad);
        }
        // Full-path valid entry + 70 valid basenames (must cap at 64):
        itemUids.add(new AppleBinaryPropertyList.Uid(objects.size()));
        objects.add("/private/var/mobile/Library/Logs/CrashReporter/sysdiagnose_fullpath_00.tar.gz");
        for (int i = 1; i <= 70; i++) {
            itemUids.add(new AppleBinaryPropertyList.Uid(objects.size()));
            objects.add("sysdiagnose_entry_" + i + ".tar.gz");
        }
        byte[] synthetic = AppleBinaryPropertyList.encode(Map.of(
                "$archiver", "NSKeyedArchiver", "$version", 100000L,
                "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));

        inventory.queued(6, NONCE);
        SysdiagnoseArchiveInventory.Observation cappedObs =
                inventory.receive(7, synthetic, temporary.getRoot().toPath());
        assertNotNull(cappedObs);
        assertEquals(76, cappedObs.entries);
        assertEquals(SysdiagnoseArchiveInventory.MAX_ARCHIVES, cappedObs.archives.size());
        assertEquals("sysdiagnose_fullpath_00.tar.gz", cappedObs.archives.get(0));
        assertFalse(cappedObs.archives.stream().anyMatch(name -> name.contains("evil") || name.contains("escape")));

        // 4. IPC JSON encode/decode round-trip & redaction in toString()
        String ipcJson = SysdiagnoseArchiveInventory.encodeIpcJson(
                1_750_000_000_000L, true, cappedObs.entries, cappedObs.archives);
        SysdiagnoseArchiveInventory.Snapshot decoded = SysdiagnoseArchiveInventory.decodeIpcJson(ipcJson);
        assertEquals(1_750_000_000_000L, decoded.observedAt());
        assertTrue(decoded.correlated());
        assertEquals(76, decoded.entryCount());
        assertEquals(cappedObs.archives, decoded.archives());
        assertFalse(decoded.toString().contains("sysdiagnose_fullpath_00"));
        assertThrows(IllegalArgumentException.class,
                () -> SysdiagnoseArchiveInventory.decodeIpcJson(
                        "{\"observedAt\":1,\"correlated\":true,\"entryCount\":1,\"archives\":[\"../bad.tar.gz\"]}"));

        // 5. BridgeIpcDispatcher stores on connect and clears on disconnect
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] notified = {0};
        BridgeIpcDispatcher.OnSysdiagnoseInventoryListener listener = () -> notified[0]++;
        dispatcher.updateConnectionState(false, "test");
        dispatcher.addSysdiagnoseInventoryListener(listener);
        try {
            dispatcher.observeSysdiagnoseInventory(decoded);
            assertNull("Disconnected dispatcher must ignore sysdiagnose updates", dispatcher.sysdiagnoseInventory());
            dispatcher.updateConnectionState(true, "test");
            dispatcher.observeSysdiagnoseInventory(decoded);
            assertEquals(decoded, dispatcher.sysdiagnoseInventory());
            assertEquals(1, notified[0]);
            dispatcher.updateConnectionState(false, "test");
            assertNull("Disconnect must clear sysdiagnose inventory", dispatcher.sysdiagnoseInventory());
        } finally {
            dispatcher.removeSysdiagnoseInventoryListener(listener);
            dispatcher.updateConnectionState(false, "test");
        }
    }
}
