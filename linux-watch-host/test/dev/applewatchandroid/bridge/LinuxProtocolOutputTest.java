package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/** Tests the actual private/public boundary and log lifetime, without a Watch. */
public final class LinuxProtocolOutputTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("watch-output-");
        PrintStream console = System.out;
        ByteArrayOutputStream publicBytes = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(publicBytes, true, StandardCharsets.UTF_8);
        System.setOut(capture);
        try {
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
            var bonds = new LinkedBlockingQueue<Boolean>(1);
            var records = new LinkedBlockingQueue<Boolean>(1);
            var stop = new AtomicBoolean();
            byte[] bond = BluetoothBondSecretRecord.encode(0, new byte[6], 1, new byte[6], 0,
                    new byte[6], new byte[16], new byte[16], new byte[16], 16);
            String envelope = BOND_SECRET_PREFIX + BridgeBase64.encodeToString(bond, BridgeBase64.NO_WRAP);
            try (var output = new LinuxProtocolOutput(root.resolve("protocol.log"), secrets, bonds, records, stop)) {
                System.out.println("ACTIVATION bodyPreview=PRIVATE_BODY");
                System.out.println(envelope);
                assertTrue(Boolean.TRUE.equals(bonds.poll()), "Persistence ACK before durable readback");
                assertArrayEquals(bond, secrets.load("bond.sealed"), "Persistence ACK before durable readback");
                System.out.println(PAIRING_SESSION_PREFIX + "INVALID_SECRET");
                assertTrue(Boolean.FALSE.equals(records.poll()), "Invalid record was acknowledged");
            }
            assertTrue(System.out == capture, "Stdout not restored");
            String visible = publicBytes.toString(StandardCharsets.UTF_8);
            String journal = Files.readString(root.resolve("protocol.log"));
            for (String secret : new String[]{envelope, "INVALID_SECRET", "PRIVATE_BODY"}) {
                assertNotContains(visible, secret, "Private envelope leaked");
                assertNotContains(journal, secret, "Private envelope leaked");
            }
            assertContains(visible, "LINUX_SECRET_STORE_FAILED", "Missing failure receipt");
            try (var output = new LinuxProtocolOutput(root.resolve("protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(LOCAL_IDENTITY_PREFIX + "NEVER_PUBLIC");
            }
            assertTrue(stop.get(), "Unexpected private envelope did not stop output");
            assertNotContains(publicBytes.toString(StandardCharsets.UTF_8), "NEVER_PUBLIC",
                    "Unexpected private envelope did not stop output");
            try (var journalWriter = new LinuxProtocolOutput.Journal(root.resolve("small.log"), 10)) {
                journalWriter.append("123456");
                journalWriter.append("abcdef");
            }
        assertTrue(Files.size(root.resolve("small.log")) <= 10 && Files.exists(root.resolve("small.previous.log")),
                "Journal rotation failed");
        // Verify account.log rotates to account.previous.log and NEVER clobbers protocol.previous.log.
        Files.writeString(root.resolve("protocol.previous.log"), "KEEP_PROTOCOL_PREVIOUS", StandardCharsets.UTF_8);
        try (var acctJournalWriter = new LinuxProtocolOutput.Journal(root.resolve("account.log"), 10)) {
            acctJournalWriter.append("123456");
            acctJournalWriter.append("abcdef");
        }
        assertTrue(Files.exists(root.resolve("account.previous.log")), "account.log did not rotate to account.previous.log");
        assertEquals("KEEP_PROTOCOL_PREVIOUS",
                Files.readString(root.resolve("protocol.previous.log"), StandardCharsets.UTF_8),
                "account.log rotation clobbered protocol.previous.log");

            // Verify LinuxHealthController consumes private Health IPC frames while preserving
            // BridgeApplicationEventCodec projection to stdout for Rust/Flutter, and verify
            // UTF-8 wire output + Windows CRLF stripping even when previous System.out is non-UTF-8.
            stop.set(false);
            ByteArrayOutputStream healthOut = new ByteArrayOutputStream();
            Charset nonUtf8 = Charset.isSupported("GBK") ? Charset.forName("GBK") : StandardCharsets.ISO_8859_1;
            System.setOut(new PrintStream(healthOut, true, nonUtf8));
            byte[] aboutBytes = new byte[]{0x28, 83, 0x30, 1}; // field 5 batteryCapacity=83, field 6 charging=true
            byte[] appFrame;
            try (var appEvent = new BridgeApplicationEventCodec.Event(
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ABOUT_RESPONSE,
                    true,
                    aboutBytes)) {
                appFrame = BridgeApplicationEventCodec.encode(appEvent);
            }
            String appLine = BridgeApplicationEventCodec.PREFIX
                    + BridgeBase64.encodeToString(appFrame, BridgeBase64.NO_WRAP);
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, new SecureRandom());
            var outbound = new LinkedBlockingQueue<OutboundAppMessage>(4);
            try (var output = new LinuxProtocolOutput(root.resolve("health-protocol.log"), secrets, bonds, records, stop);
                 var health = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                output.attachHealth(health);
                ProtocolHost.log("UTF8 PROBE: 中文 Watch8,2");
                System.out.println(HealthDataEventCodec.PREFIX + "PRIVATE_HEALTH_CIPHERTEXT");
                System.out.println(appLine);
                // Simulate Windows CRLF framing on BRIDGE_TRANSPORT_V1:DOWN.
                System.out.print("BRIDGE_TRANSPORT_V1:DOWN\r\n");
                System.out.flush();
            }
            byte[] rawHealthBytes = healthOut.toByteArray();
            String healthVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawHealthBytes))
                    .toString();
            String healthJournal = Files.readString(root.resolve("health-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(healthVisible.contains("Δ") && healthVisible.contains("中文 Watch8,2"),
                    "UTF-8 characters were corrupted on non-UTF-8 previous PrintStream: " + healthVisible);
            assertNotContains(healthVisible, "\r", "CRLF carriage return leaked into wire output or journal");
            assertNotContains(healthJournal, "\r", "CRLF carriage return leaked into wire output or journal");
            assertNotContains(healthVisible, "PRIVATE_HEALTH_CIPHERTEXT", "Private Health IPC leaked to stdout or journal");
            assertNotContains(healthJournal, "PRIVATE_HEALTH_CIPHERTEXT", "Private Health IPC leaked to stdout or journal");
            assertTrue(healthVisible.contains("DESKTOP_ABOUT_V1:") && healthVisible.contains("\"batteryLevel\":83"),
                    "BridgeApplicationEventCodec was swallowed instead of projected: " + healthVisible);
            assertContains(healthJournal, "LINUX HEALTH transport down",
                    "Windows CRLF BRIDGE_TRANSPORT_V1:DOWN did not trigger health.onTransportDown()");

            // Verify BRIDGE_COMMAND_STATUS_V1: interception -> DESKTOP_OPERATION_STATUS_V1: JSON
            // through ProtocolHost.queueStructuredRequest(SEND_TEST_BULLETIN) without leaking raw base64 or requestId to protocol.log.
            ByteArrayOutputStream opOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(opOut, true, StandardCharsets.UTF_8));
            UUID opEpoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
            UUID opReqId = UUID.fromString("33333333-4444-4555-8666-777777777777");
            var opQueue = new LinkedBlockingQueue<OutboundAppMessage>(4);
            String secB64 = BridgeBase64.encodeToString("com.example.desktop".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
            String nameB64 = BridgeBase64.encodeToString("Desktop".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
            String titleB64 = BridgeBase64.encodeToString("Private Op Title".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
            String bodyB64 = BridgeBase64.encodeToString("Private Op Body".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
            String testCmd = "SEND_TEST_BULLETIN:" + secB64 + ":" + nameB64 + ":" + titleB64 + ":" + bodyB64;
            String rawAckStatusB64 = BridgeBase64.encodeToString(
                    BridgeCommandCodec.encode(new BridgeCommandCodec.Status(
                            opReqId, opEpoch, BridgeCommandCodec.Stage.APP_ACK_RECEIVED)),
                    BridgeBase64.NO_WRAP);
            try (var output = new LinuxProtocolOutput(root.resolve("op-protocol.log"), secrets, bonds, records, stop)) {
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(opReqId, opEpoch, BridgeClock.elapsedRealtime() + 20_000, testCmd),
                        opQueue);
                ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                        opReqId, opEpoch, BridgeCommandCodec.Stage.APP_ACK_RECEIVED));
                System.out.println(BridgeCommandCodec.STATUS_PREFIX + "!!!MALFORMED!!!");
                ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            } finally {
                ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            }
            String opVisible = opOut.toString(StandardCharsets.UTF_8);
            String opJournal = Files.readString(root.resolve("op-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"epoch\":\"" + opEpoch + "\",\"status\":\"HAL_ACCEPTED\"}")
                    && opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"epoch\":\"" + opEpoch + "\",\"status\":\"APP_ACK_RECEIVED\"}")
                    && opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"epoch\":\"" + opEpoch + "\",\"status\":\"EXPIRED\"}"),
                    "Missing projected DESKTOP_OPERATION_STATUS_V1 JSON: " + opVisible);
            assertNotContains(opVisible, BridgeCommandCodec.STATUS_PREFIX, "Raw BRIDGE_COMMAND_STATUS_V1 leaked to stdout: " + opVisible);
            assertNotContains(opVisible, rawAckStatusB64, "Raw BRIDGE_COMMAND_STATUS_V1 leaked to stdout: " + opVisible);
            assertNotContains(opVisible, "!!!MALFORMED!!!", "Raw BRIDGE_COMMAND_STATUS_V1 leaked to stdout: " + opVisible);
            assertNotContains(opJournal, BridgeCommandCodec.STATUS_PREFIX, "Raw command status or requestId leaked to protocol.log: " + opJournal);
            assertNotContains(opJournal, rawAckStatusB64, "Raw command status or requestId leaked to protocol.log: " + opJournal);
            assertNotContains(opJournal, opReqId.toString(), "Raw command status or requestId leaked to protocol.log: " + opJournal);
            assertNotContains(opJournal, "Private Op Title", "Raw command status or requestId leaked to protocol.log: " + opJournal);
            assertTrue(opJournal.contains("DESKTOP OPERATION STATUS: stage=APP_ACK_RECEIVED; requestId logged=false.")
                    && opJournal.contains("DESKTOP OPERATION STATUS rejected; payload logged=false."),
                    "Missing clean operation status summary in protocol.log: " + opJournal);

            // Verify WATCH_DEVICE_PROPERTIES_V1: -> DESKTOP_DEVICE_PROPERTIES_V1: and SYSDIAGNOSE_INVENTORY_V1:
            // are forwarded cleanly to stdout while redacting serial/MACs and archive names from protocol.log.
            ByteArrayOutputStream propOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(propOut, true, StandardCharsets.UTF_8));
            String secretSerial = "G99SECRET9876";
            String secretBtMac = "aa:bb:cc:dd:ee:01";
            String secretWifiMac = "11:22:33:44:55:02";
            String secretArchive = "sysdiagnose_2026.12.14_12-00-00+0000_Watch-OS_Watch_23S303.tar.gz";
            try (var output = new LinuxProtocolOutput(root.resolve("props-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchHardwareProperties.PREFIX
                        + WatchHardwareProperties.encodeJson(
                                new WatchHardwareProperties.Properties(secretSerial, secretBtMac, secretWifiMac)));
                System.out.println(WatchHardwareProperties.PREFIX + "{\"seId\":\"NEVER\"}");
                System.out.println(SysdiagnoseArchiveInventory.IPC_PREFIX
                        + SysdiagnoseArchiveInventory.encodeIpcJson(
                                1_750_000_000_000L, true, 1, java.util.List.of(secretArchive)));
                System.out.println(SysdiagnoseArchiveInventory.IPC_PREFIX
                        + "{\"observedAt\":1,\"correlated\":true,\"entryCount\":1,\"archives\":[\"../evil.tar.gz\"]}");
            }
            String propVisible = propOut.toString(StandardCharsets.UTF_8);
            String propJournal = Files.readString(root.resolve("props-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(propVisible.contains("DESKTOP_DEVICE_PROPERTIES_V1:{")
                    && propVisible.contains(secretSerial)
                    && propVisible.contains(secretBtMac)
                    && propVisible.contains(secretWifiMac),
                    "Hardware properties were not projected to stdout: " + propVisible);
            assertNotContains(propVisible, WatchHardwareProperties.PREFIX, "Raw WATCH_DEVICE_PROPERTIES_V1 leaked to stdout");
            assertNotContains(propVisible, "NEVER", "Invalid hardware properties leaked to stdout");
            assertTrue(propVisible.contains("SYSDIAGNOSE_INVENTORY_V1:{")
                    && propVisible.contains(secretArchive),
                    "Sysdiagnose inventory was not projected to stdout: " + propVisible);
            assertNotContains(propVisible, "../evil.tar.gz", "Unsafe sysdiagnose entry leaked to stdout");

            for (String sensitive : new String[]{secretSerial, secretBtMac, secretWifiMac, secretArchive, "NEVER", "../evil.tar.gz"}) {
                assertNotContains(propJournal, sensitive, "Sensitive device/sysdiagnose value leaked to protocol.log: " + sensitive);
            }
            assertContains(propJournal, "DESKTOP DEVICE PROPERTIES RX: hasSerial=true hasBtMac=true hasWifiMac=true; values logged=false.",
                    "Missing redacted hardware properties log summary");
            assertContains(propJournal, "DESKTOP DEVICE PROPERTIES rejected; values logged=false.",
                    "Missing rejected hardware properties log summary");
            assertContains(propJournal, "DESKTOP SYSDIAGNOSE INVENTORY RX: correlated=true entries=1; names logged=false.",
                    "Missing redacted sysdiagnose log summary");
            assertContains(propJournal, "DESKTOP SYSDIAGNOSE INVENTORY rejected; names logged=false.",
                    "Missing rejected sysdiagnose log summary");

            // Verify BRIDGE_CLOCKFACE_V1: -> DESKTOP_FACES_V1: projection, non-leak to protocol.log,
            // malformed frame drop, and > 512 KiB wire-line acceptance.
            ByteArrayOutputStream faceOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(faceOut, true, StandardCharsets.UTF_8));
            UUID facePair = UUID.fromString("11111111-2222-4333-8444-555555555555");
            UUID faceEpoch = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
            String faceId = "22222222-3333-4444-8555-666666666666";
            String secretConfig = "{\"bundle id\":\"com.apple.ClockFace.Secret\",\"secretMarker\":\"FACE_CFG_PRIVATE\"}";
            ClockFaceObservationCodec.Observation faceObs = new ClockFaceObservationCodec.Observation(
                    facePair,
                    faceEpoch,
                    1_750_000_000_555L,
                    true,
                    true,
                    true,
                    faceId,
                    java.util.List.of(faceId),
                    java.util.List.of(new ClockFaceObservationCodec.Face(
                            faceId,
                            "com.apple.ClockFace.Secret",
                            secretConfig.getBytes(StandardCharsets.UTF_8).length,
                            secretConfig,
                            null,
                            null)),
                    java.util.Map.of("com.apple.test", java.util.Map.of(
                            "desc1", java.util.Map.of("identifier", "desc1", "families", java.util.List.of(1L)))),
                    true);
            String faceLine = ClockFaceObservationCodec.PREFIX
                    + java.util.Base64.getEncoder().encodeToString(ClockFaceObservationCodec.encode(faceObs));

            // Large valid face observation exceeding MAX_LINE (512 KiB) in base64 wire form.
            java.util.List<ClockFaceObservationCodec.Face> largeFaces = new java.util.ArrayList<>();
            java.util.List<String> largeOrder = new java.util.ArrayList<>();
            String padValue = "A".repeat(120_000);
            String largeCfg = "{\"bundle id\":\"com.apple.large\",\"pad\":\"" + padValue + "\"}";
            int largeCfgLen = largeCfg.getBytes(StandardCharsets.UTF_8).length;
            for (int i = 0; i < 4; i++) {
                String id = String.format("00000000-0000-4000-8000-%012d", i + 1);
                largeOrder.add(id);
                largeFaces.add(new ClockFaceObservationCodec.Face(
                        id, "com.apple.large", largeCfgLen, largeCfg, null, null));
            }
            ClockFaceObservationCodec.Observation largeObs = new ClockFaceObservationCodec.Observation(
                    facePair, faceEpoch, 1_750_000_001_000L, true, true, true,
                    largeOrder.get(0), largeOrder, largeFaces);
            String largeFaceLine = ClockFaceObservationCodec.PREFIX
                    + java.util.Base64.getEncoder().encodeToString(ClockFaceObservationCodec.encode(largeObs));
            assertTrue(largeFaceLine.length() > 512 * 1024,
                    "Expected large face wire line > 512 KiB, got " + largeFaceLine.length());

            try (var output = new LinuxProtocolOutput(root.resolve("face-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(faceLine);
                System.out.println(ClockFaceObservationCodec.PREFIX + "!!!BAD_FACE!!!");
                System.out.println(largeFaceLine);
            }
            String faceVisible = faceOut.toString(StandardCharsets.UTF_8);
            String faceJournal = Files.readString(root.resolve("face-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(faceVisible.contains("DESKTOP_FACES_V1:{\"pair\":\"" + facePair + "\",\"epoch\":\"" + faceEpoch + "\"")
                    && faceVisible.contains("\"active\":\"" + faceId + "\"")
                    && faceVisible.contains("\"catalog\":")
                    && faceVisible.contains("\"catalogComplete\":true")
                    && faceVisible.contains("FACE_CFG_PRIVATE")
                    && faceVisible.contains("com.apple.large"),
                    "Missing projected DESKTOP_FACES_V1 JSON");
            assertNotContains(faceVisible, ClockFaceObservationCodec.PREFIX, "Raw BRIDGE_CLOCKFACE_V1 leaked to stdout");
            assertNotContains(faceVisible, "!!!BAD_FACE!!!", "Malformed BRIDGE_CLOCKFACE_V1 leaked to stdout");
            assertNotContains(faceJournal, ClockFaceObservationCodec.PREFIX, "Raw BRIDGE_CLOCKFACE_V1 leaked to protocol.log");
            assertNotContains(faceJournal, "FACE_CFG_PRIVATE", "Face configuration leaked to protocol.log");
            assertNotContains(faceJournal, "com.apple.large", "Large face bundle leaked to protocol.log");
            assertNotContains(faceJournal, "!!!BAD_FACE!!!", "Malformed face line leaked to protocol.log");
            assertNotContains(faceJournal, "AAAA", "Large face config bytes leaked to protocol.log");

            // Verify BRIDGE_APPS_V1: -> DESKTOP_APPS_V1: projection, UTF-8 preservation on non-UTF-8 PrintStream,
            // non-leak to protocol.log, and malformed/C1-control drop.
            ByteArrayOutputStream appsOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(appsOut, true, nonUtf8));
            WatchAppCatalogCodec.Snapshot appsSnapshot = new WatchAppCatalogCodec.Snapshot(
                    1,
                    facePair,
                    faceEpoch,
                    3L,
                    1_750_000_002_000L,
                    true,
                    true,
                    true,
                    true,
                    java.util.List.of(new WatchAppCatalogCodec.AppEntry(
                            "com.example.privatewatchapp",
                            "Private Watch App Таймер 時計",
                            java.util.Map.of("en", "Private Watch App Name", "ru", "Таймер"),
                            "1.2",
                            "12",
                            AppSyncConduitCodec.APP_TYPE_USER,
                            AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                            null,
                            AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                            true,
                            false,
                            false,
                            false)),
                    java.util.List.of(),
                    null);
            String appsJson = WatchAppCatalogCodec.encodeJson(appsSnapshot);
            String appsLine = WatchAppCatalogCodec.BRIDGE_PREFIX + appsJson;
            String c1BadAppsLine = WatchAppCatalogCodec.BRIDGE_PREFIX
                    + appsJson.replace("Private Watch App Name", "Bad\\u0085C1Name");
            try (var output = new LinuxProtocolOutput(root.resolve("apps-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(appsLine);
                System.out.println(c1BadAppsLine);
                System.out.println(WatchAppCatalogCodec.BRIDGE_PREFIX + "{\"bad\":true,\"secret\":\"LEAK_TEST\"}");
            }
            String appsVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(appsOut.toByteArray()))
                    .toString();
            String appsJournal = Files.readString(root.resolve("apps-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(appsVisible.contains(WatchAppCatalogCodec.DESKTOP_PREFIX)
                    && appsVisible.contains("com.example.privatewatchapp")
                    && appsVisible.contains("Private Watch App Таймер 時計"),
                    "Missing projected UTF-8 DESKTOP_APPS_V1 JSON: " + appsVisible);
            assertNotContains(appsVisible, "Bad\u0085C1Name", "C1 control Watch apps payload leaked to stdout");
            assertNotContains(appsVisible, WatchAppCatalogCodec.BRIDGE_PREFIX, "Raw BRIDGE_APPS_V1 leaked to stdout");
            assertNotContains(appsVisible, "LEAK_TEST", "Malformed BRIDGE_APPS_V1 leaked to stdout");
            assertNotContains(appsJournal, WatchAppCatalogCodec.BRIDGE_PREFIX, "BRIDGE_APPS_V1 leaked to protocol.log");
            assertNotContains(appsJournal, "com.example.privatewatchapp", "Watch app bundleId leaked to protocol.log");
            assertNotContains(appsJournal, "Private Watch App", "Watch app name leaked to protocol.log");
            assertNotContains(appsJournal, "LEAK_TEST", "Malformed Watch apps payload leaked to protocol.log");

            // Verify BRIDGE_STORAGE_V1: -> DESKTOP_STORAGE_V1: projection, UTF-8 preservation on non-UTF-8
            // PrintStream, non-leak to protocol.log, and malformed/C1-control drop.
            ByteArrayOutputStream storageOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(storageOut, true, nonUtf8));
            WatchStorageCodec.Snapshot storageSnapshot = new WatchStorageCodec.Snapshot(
                    1,
                    facePair,
                    faceEpoch,
                    4L,
                    1_750_000_003_000L,
                    34_359_738_368L,
                    12_884_901_888L,
                    21_474_836_480L,
                    14_400L,
                    43_200L,
                    true,
                    false,
                    java.util.List.of(new WatchStorageCodec.CategoryEntry(
                            "CAT_APPS", "Приложения アプリ", 5_000_000L, 100_000_000L, 50_000_000L)),
                    java.util.List.of(new WatchStorageCodec.AppUsageEntry(
                            "com.example.privatestorageapp",
                            "Private Storage App Музыка 音楽",
                            "2.0",
                            "Secret Vendor",
                            5_000_000L,
                            100_000_000L,
                            50_000_000L,
                            true,
                            true)),
                    null);
            String storageJson = WatchStorageCodec.encodeJson(storageSnapshot);
            String storageLine = WatchStorageCodec.BRIDGE_PREFIX + storageJson;
            String c1BadStorageLine = WatchStorageCodec.BRIDGE_PREFIX
                    + storageJson.replace("Secret Vendor", "Bad\\u0085Vendor");
            try (var output = new LinuxProtocolOutput(root.resolve("storage-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(storageLine);
                System.out.println(c1BadStorageLine);
                System.out.println(WatchStorageCodec.BRIDGE_PREFIX + "{\"bad\":true,\"secret\":\"STORAGE_LEAK\"}");
            }
            String storageVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(storageOut.toByteArray()))
                    .toString();
            String storageJournal = Files.readString(root.resolve("storage-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(storageVisible.contains(WatchStorageCodec.DESKTOP_PREFIX)
                    && storageVisible.contains("com.example.privatestorageapp")
                    && storageVisible.contains("Private Storage App Музыка 音楽")
                    && storageVisible.contains("Приложения アプリ"),
                    "Missing projected UTF-8 DESKTOP_STORAGE_V1 JSON: " + storageVisible);
            assertNotContains(storageVisible, "Bad\u0085Vendor", "C1 control storage payload leaked to stdout");
            assertNotContains(storageVisible, WatchStorageCodec.BRIDGE_PREFIX, "Raw BRIDGE_STORAGE_V1 leaked to stdout");
            assertNotContains(storageVisible, "STORAGE_LEAK", "Malformed BRIDGE_STORAGE_V1 leaked to stdout");
            assertNotContains(storageJournal, WatchStorageCodec.BRIDGE_PREFIX, "BRIDGE_STORAGE_V1 leaked to protocol.log");
            assertNotContains(storageJournal, "com.example.privatestorageapp", "Watch storage bundleId leaked to protocol.log");
            assertNotContains(storageJournal, "Private Storage App", "Watch storage app name leaked to protocol.log");
            assertNotContains(storageJournal, "Secret Vendor", "Watch storage vendor leaked to protocol.log");
            assertNotContains(storageJournal, "STORAGE_LEAK", "Malformed Watch storage payload leaked to protocol.log");

            // Verify BRIDGE_APP_PREFS_V1: -> DESKTOP_APP_PREFS_V1: projection, UTF-8 preservation on non-UTF-8
            // PrintStream, non-leak to protocol.log, and malformed/C1-control drop.
            ByteArrayOutputStream prefsOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(prefsOut, true, nonUtf8));
            WatchAppPreferencesCodec.Snapshot prefsSnapshot = new WatchAppPreferencesCodec.Snapshot(
                    1,
                    facePair,
                    faceEpoch,
                    5L,
                    1_750_000_004_000L,
                    true,
                    new WatchAppPreferencesCodec.AppStoreState(true, true, false, true),
                    new WatchAppPreferencesCodec.IconPositionsState(
                            true,
                            true,
                            2L,
                            java.util.List.of(new WatchAppPreferencesCodec.IconNode(
                                    "com.example.privateprefsicon", 0, 0))),
                    new WatchAppPreferencesCodec.FavoritesState(
                            true, 10, java.util.List.of("com.example.privatefavapp")),
                    WatchAppPreferencesCodec.LiveActivitiesState.UNOBSERVED,
                    WatchAppPreferencesCodec.BacklightPrivacyState.UNOBSERVED,
                    WatchAppPreferencesCodec.ReturnToAppState.UNOBSERVED,
                    new WatchAppPreferencesCodec.DepthAutoLaunchState(
                            true, 1, "com.apple.Depth", 0),
                    new WatchAppPreferencesCodec.StingQuickSwitchState(
                            true, true, java.util.Map.of("StartWorkout", true)));
            String prefsJson = WatchAppPreferencesCodec.encodeJson(prefsSnapshot);
            String prefsLine = WatchAppPreferencesCodec.BRIDGE_PREFIX + prefsJson;
            String c1BadPrefsLine = WatchAppPreferencesCodec.BRIDGE_PREFIX
                    + prefsJson.replace("StartWorkout", "Bad\\u0085Action");
            try (var output = new LinuxProtocolOutput(root.resolve("prefs-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(prefsLine);
                System.out.println(c1BadPrefsLine);
                System.out.println(WatchAppPreferencesCodec.BRIDGE_PREFIX + "{\"bad\":true,\"secret\":\"PREFS_LEAK\"}");
            }
            String prefsVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(prefsOut.toByteArray()))
                    .toString();
            String prefsJournal = Files.readString(root.resolve("prefs-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(prefsVisible.contains(WatchAppPreferencesCodec.DESKTOP_PREFIX)
                    && prefsVisible.contains("com.example.privateprefsicon")
                    && prefsVisible.contains("com.example.privatefavapp")
                    && prefsVisible.contains("\"activeDsidPresent\":true"),
                    "Missing projected UTF-8 DESKTOP_APP_PREFS_V1 JSON: " + prefsVisible);
            assertNotContains(prefsVisible, "Bad\u0085Action", "C1 control app prefs payload leaked to stdout");
            assertNotContains(prefsVisible, WatchAppPreferencesCodec.BRIDGE_PREFIX, "Raw BRIDGE_APP_PREFS_V1 leaked to stdout");
            assertNotContains(prefsVisible, "PREFS_LEAK", "Malformed BRIDGE_APP_PREFS_V1 leaked to stdout");
            assertNotContains(prefsJournal, WatchAppPreferencesCodec.BRIDGE_PREFIX, "BRIDGE_APP_PREFS_V1 leaked to protocol.log");
            assertNotContains(prefsJournal, "com.example.privateprefsicon", "Watch app prefs bundleId leaked to protocol.log");
            assertNotContains(prefsJournal, "com.example.privatefavapp", "Watch app prefs favorite leaked to protocol.log");
            assertNotContains(prefsJournal, "PREFS_LEAK", "Malformed Watch app prefs payload leaked to protocol.log");

            // Verify M4: UDID is stripped from WATCH_DEVICE_PROPERTIES_V1 -> DESKTOP_DEVICE_PROPERTIES_V1
            // (and UDID-only delta does not throw or emit an empty JSON), plus BRIDGE_APP_INSTALL_V1 ->
            // DESKTOP_APP_INSTALL_V1 and BRIDGE_PROFILES_V1 -> DESKTOP_PROFILES_V1 with zero protocol.log leaks.
            ByteArrayOutputStream m4Out = new ByteArrayOutputStream();
            System.setOut(new PrintStream(m4Out, true, nonUtf8));
            String secretUdid = "00008310-001A2B3C4D5E6F78";
            String installId = "77777777-8888-4999-8aaa-bbbbbbbbbbbb";
            String profileUuid = "99999999-8888-4777-8666-555555555555";
            WatchAppInstallCodec.InstallSnapshot instSnap = new WatchAppInstallCodec.InstallSnapshot(
                    1,
                    facePair,
                    faceEpoch,
                    2L,
                    1_750_000_005_000L,
                    installId,
                    "com.example.secretwatchapp",
                    "Secret App Таймер 時計",
                    "1.2",
                    WatchAppInstallCodec.State.STAGE2_TRANSFERRING,
                    0.42,
                    120_000L,
                    250_000L,
                    WatchAppPackageValidator.ProfileUdidStatus.MATCHED,
                    null,
                    null,
                    null,
                    null);
            WatchAppInstallCodec.ProfilesSnapshot profSnap = new WatchAppInstallCodec.ProfilesSnapshot(
                    1,
                    facePair,
                    faceEpoch,
                    3L,
                    1_750_000_006_000L,
                    true,
                    java.util.List.of(new WatchAppInstallCodec.ProvisioningProfileSummary(
                            profileUuid,
                            "Private Profile Профиль 証明書",
                            "Secret Org",
                            "TEAM999999",
                            "TEAM999999.com.example.*",
                            1_893_456_000_000L,
                            false,
                            false)),
                    null);
            try (var output = new LinuxProtocolOutput(root.resolve("m4-protocol.log"), secrets, bonds, records, stop)) {
                // Serial + UDID: must emit serial ONLY, stripping UDID!
                System.out.println(WatchHardwareProperties.PREFIX
                        + WatchHardwareProperties.encodeJson(
                                new WatchHardwareProperties.Properties("G99M4SER1", null, null, secretUdid)));
                // UDID-only delta: must drop silently without emitting empty JSON or error!
                System.out.println(WatchHardwareProperties.PREFIX
                        + WatchHardwareProperties.encodeJson(
                                new WatchHardwareProperties.Properties(null, null, null, secretUdid)));
                // Install & Profiles events + malformed drops
                System.out.println(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX
                        + WatchAppInstallCodec.encodeInstallJson(instSnap));
                System.out.println(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX + "{\"bad\":true,\"secret\":\"M4_LEAK\"}");
                System.out.println(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX
                        + WatchAppInstallCodec.encodeProfilesJson(profSnap));
                System.out.println(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX + "{\"bad\":true,\"secret\":\"PROF_LEAK\"}");
            }
            String m4Visible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(m4Out.toByteArray()))
                    .toString();
            String m4Journal = Files.readString(root.resolve("m4-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(m4Visible.contains("DESKTOP_DEVICE_PROPERTIES_V1:{\"serialNumber\":\"G99M4SER1\"}"),
                    "Expected serialNumber-only DESKTOP_DEVICE_PROPERTIES_V1: " + m4Visible);
            assertNotContains(m4Visible, secretUdid, "Raw Watch UDID MUST NEVER cross stdout");
            assertNotContains(m4Visible, "\"udid\"", "udid field MUST NEVER cross stdout");
            assertTrue(m4Visible.contains(WatchAppInstallCodec.DESKTOP_INSTALL_PREFIX)
                    && m4Visible.contains("com.example.secretwatchapp")
                    && m4Visible.contains("Secret App Таймер 時計"),
                    "Missing projected UTF-8 DESKTOP_APP_INSTALL_V1: " + m4Visible);
            assertTrue(m4Visible.contains(WatchAppInstallCodec.DESKTOP_PROFILES_PREFIX)
                    && m4Visible.contains(profileUuid)
                    && m4Visible.contains("Private Profile Профиль 証明書"),
                    "Missing projected UTF-8 DESKTOP_PROFILES_V1: " + m4Visible);
            assertNotContains(m4Visible, WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX, "Raw BRIDGE_APP_INSTALL_V1 leaked");
            assertNotContains(m4Visible, WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX, "Raw BRIDGE_PROFILES_V1 leaked");
            assertNotContains(m4Visible, "M4_LEAK", "Malformed install JSON leaked");
            assertNotContains(m4Visible, "PROF_LEAK", "Malformed profiles JSON leaked");
            for (String sensitive : new String[]{
                    secretUdid, "G99M4SER1", installId, profileUuid,
                    "com.example.secretwatchapp", "Secret App", "Private Profile", "Secret Org",
                    "M4_LEAK", "PROF_LEAK"}) {
                assertNotContains(m4Journal, sensitive, "Sensitive M4 value leaked to protocol.log: " + sensitive);
            }
            assertNotContains(m4Journal, "DESKTOP DEVICE PROPERTIES rejected",
                    "UDID-only delta must not log a device properties rejection error");

            // Verify M5: BRIDGE_WC_V1: -> DESKTOP_WC_V1: and BRIDGE_WC_EVENT_V1: -> DESKTOP_WC_EVENT_V1:
            // UTF-8 projection on non-UTF-8 PrintStream, malformed/com.apple.* drop, and ZERO protocol.log leakage!
            ByteArrayOutputStream wcOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(wcOut, true, nonUtf8));
            String wcApp = "com.example.SecretWcApp";
            String wcEventId = "88888888-7777-4666-8555-444444444444";
            String wcPayloadB64 = BridgeBase64.encodeToString(
                    "{\"secret\":\"WC_PAYLOAD_PRIVATE_Таймер\"}".getBytes(StandardCharsets.UTF_8),
                    BridgeBase64.NO_WRAP);
            WatchConnectivityCodec.LiveState wcState = new WatchConnectivityCodec.LiveState(
                    1, facePair, faceEpoch, 7L, 1_750_000_007_000L, true, true,
                    java.util.List.of(wcApp),
                    java.util.List.of("org.thirdparty.DiscoveredApp"),
                    java.util.List.of());
            WatchConnectivityCodec.Event wcEvent = new WatchConnectivityCodec.Event(
                    1, facePair, faceEpoch, wcEventId, wcApp, "message",
                    "req-wc-1", Boolean.TRUE, Boolean.TRUE, wcPayloadB64,
                    null, null, null, null, null, null, 1_750_000_007_500L);
            String wcStateJson = WatchConnectivityCodec.encodeStateJson(wcState);
            String wcEventJson = WatchConnectivityCodec.encodeEventJson(wcEvent);
            try (var output = new LinuxProtocolOutput(root.resolve("m5-wc-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchConnectivityCodec.BRIDGE_STATE_PREFIX + wcStateJson);
                System.out.println(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX + wcEventJson);
                // Disallowed com.apple.* and malformed payloads MUST be dropped silently
                System.out.println(WatchConnectivityCodec.BRIDGE_STATE_PREFIX
                        + wcStateJson.replace(wcApp, "com.apple.Disallowed"));
                System.out.println(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX
                        + "{\"bad\":true,\"secret\":\"WC_LEAK_BAD\"}");
            }
            String wcVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(wcOut.toByteArray()))
                    .toString();
            String wcJournal = Files.readString(root.resolve("m5-wc-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(wcVisible.contains(WatchConnectivityCodec.DESKTOP_STATE_PREFIX)
                    && wcVisible.contains(wcApp)
                    && wcVisible.contains(WatchConnectivityCodec.DESKTOP_EVENT_PREFIX)
                    && wcVisible.contains(wcPayloadB64),
                    "Missing projected DESKTOP_WC_V1 or DESKTOP_WC_EVENT_V1: " + wcVisible);
            assertNotContains(wcVisible, WatchConnectivityCodec.BRIDGE_STATE_PREFIX, "Raw BRIDGE_WC_V1 leaked");
            assertNotContains(wcVisible, WatchConnectivityCodec.BRIDGE_EVENT_PREFIX, "Raw BRIDGE_WC_EVENT_V1 leaked");
            assertNotContains(wcVisible, "com.apple.Disallowed", "com.apple.* WC state leaked");
            assertNotContains(wcVisible, "WC_LEAK_BAD", "Malformed WC event leaked");
            for (String sensitive : new String[]{
                    wcApp, "org.thirdparty.DiscoveredApp", wcEventId, wcPayloadB64,
                    "WC_PAYLOAD_PRIVATE", "com.apple.Disallowed", "WC_LEAK_BAD",
                    WatchConnectivityCodec.BRIDGE_STATE_PREFIX, WatchConnectivityCodec.BRIDGE_EVENT_PREFIX}) {
                assertNotContains(wcJournal, sensitive, "Sensitive WC value leaked to protocol.log: " + sensitive);
            }

            // Verify Phase A1: BRIDGE_WATCH_ACCOUNTS_V1: -> DESKTOP_WATCH_ACCOUNTS_V1:
            // projection without appearing in protocol.log, and silent drop on malformed JSON.
            ByteArrayOutputStream acctOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(acctOut, true, nonUtf8));
            WatchAccountsInfoCodec.Snapshot acctSnap = new WatchAccountsInfoCodec.Snapshot(
                    1,
                    facePair,
                    faceEpoch,
                    5L,
                    1_750_000_009_000L,
                    java.util.List.of(new WatchAccountsInfoCodec.AccountSummary(
                            "com.apple.account.AppleAccount",
                            true, true, false, true, true, true, true)),
                    true,
                    1_750_000_009_000L,
                    true,
                    1_750_000_009_000L,
                    1_750_000_069_000L,
                    null);
            String acctJson = WatchAccountsInfoCodec.encodeJson(acctSnap);
            try (var output = new LinuxProtocolOutput(root.resolve("a1-acct-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchAccountsInfoCodec.BRIDGE_PREFIX + acctJson);
                System.out.println(WatchAccountsInfoCodec.BRIDGE_PREFIX
                        + "{\"version\":1,\"email\":\"SECRET_ACCT_LEAK@icloud.test\"}");
            }
            String acctVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(acctOut.toByteArray()))
                    .toString();
            String acctJournal = Files.readString(root.resolve("a1-acct-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(acctVisible.contains(WatchAccountsInfoCodec.DESKTOP_PREFIX)
                    && acctVisible.contains("com.apple.account.AppleAccount")
                    && acctVisible.contains("\"watchDevicePresent\":true")
                    && acctVisible.contains("\"anisettePresent\":true"),
                    "Missing projected DESKTOP_WATCH_ACCOUNTS_V1: " + acctVisible);
            assertNotContains(acctVisible, WatchAccountsInfoCodec.BRIDGE_PREFIX, "Raw BRIDGE_WATCH_ACCOUNTS_V1 leaked");
            assertNotContains(acctVisible, "SECRET_ACCT_LEAK", "Malformed accounts JSON leaked to stdout");
            for (String sensitive : new String[]{
                    WatchAccountsInfoCodec.BRIDGE_PREFIX,
                    WatchAccountsInfoCodec.DESKTOP_PREFIX,
                    "com.apple.account.AppleAccount",
                    "SECRET_ACCT_LEAK"}) {
                assertNotContains(acctJournal, sensitive, "Watch accounts line leaked to protocol.log: " + sensitive);
            }

            // Verify Phase A3: BRIDGE_WATCH_ACCOUNT_SYNC_V1: -> DESKTOP_WATCH_ACCOUNT_SYNC_V1:
            // projection without appearing in protocol.log, silent drop on malformed JSON, and
            // hard-rejection of private BRIDGE_WATCH_ACCOUNT_SYNC_SEND_V1: on stdout.
            ByteArrayOutputStream syncOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(syncOut, true, nonUtf8));
            WatchAccountSyncCodec.SyncSnapshot syncSnap = new WatchAccountSyncCodec.SyncSnapshot(
                    1,
                    facePair,
                    faceEpoch,
                    2L,
                    1_750_000_010_000L,
                    WatchAccountSyncCodec.SyncState.SYNCED,
                    "PUSH_APPLE_ACCOUNT",
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    "new",
                    Boolean.TRUE,
                    null,
                    null,
                    null,
                    null,
                    null,
                    0L,
                    true);
            String syncJson = WatchAccountSyncCodec.encodeJson(syncSnap);
            stop.set(false);
            try (var output = new LinuxProtocolOutput(root.resolve("a3-sync-protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchAccountSyncCodec.BRIDGE_PREFIX + syncJson);
                System.out.println(WatchAccountSyncCodec.BRIDGE_PREFIX
                        + "{\"version\":1,\"secret\":\"SYNC_LEAK_BAD\"}");
            }
            String syncVisible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(syncOut.toByteArray()))
                    .toString();
            String syncJournal = Files.readString(root.resolve("a3-sync-protocol.log"), StandardCharsets.UTF_8);
            assertTrue(syncVisible.contains(WatchAccountSyncCodec.DESKTOP_PREFIX)
                    && syncVisible.contains("\"state\":\"SYNCED\"")
                    && syncVisible.contains("\"verificationPending\":true"),
                    "Missing projected DESKTOP_WATCH_ACCOUNT_SYNC_V1: " + syncVisible);
            assertNotContains(syncVisible, WatchAccountSyncCodec.BRIDGE_PREFIX, "Raw BRIDGE_WATCH_ACCOUNT_SYNC_V1 leaked");
            assertNotContains(syncVisible, "SYNC_LEAK_BAD", "Malformed sync JSON leaked to stdout");
            for (String sensitive : new String[]{
                    WatchAccountSyncCodec.BRIDGE_PREFIX,
                    WatchAccountSyncCodec.DESKTOP_PREFIX,
                    "SYNC_LEAK_BAD",
                    "PUSH_APPLE_ACCOUNT"}) {
                assertNotContains(syncJournal, sensitive, "Watch account sync line leaked to protocol.log: " + sensitive);
            }

            ByteArrayOutputStream rejectOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(rejectOut, true, StandardCharsets.UTF_8));
            stop.set(false);
            try (var output = new LinuxProtocolOutput(root.resolve("a3-sync-reject.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchAccountSyncIpcCodec.SEND_PREFIX + "NEVER_PUBLIC_CREDENTIAL");
            }
            assertTrue(stop.get(), "Private BRIDGE_WATCH_ACCOUNT_SYNC_SEND_V1 output did not stop output");
            assertNotContains(rejectOut.toString(StandardCharsets.UTF_8), "NEVER_PUBLIC_CREDENTIAL",
                    "Private account sync envelope leaked to stdout");
            assertNotContains(Files.readString(root.resolve("a3-sync-reject.log"), StandardCharsets.UTF_8),
                    "NEVER_PUBLIC_CREDENTIAL",
                    "Private account sync envelope leaked to protocol.log");

            // Verify Phase A4:
            // 1. BRIDGE_APPLE_ACCOUNT_V1: -> DESKTOP_APPLE_ACCOUNT_V1: forwarded with zero journal leak.
            // 2. Hard-reject WatchAnisetteMaterialIpcCodec.PREFIX and DesktopAppleAccountIpcCodec.SEND_PREFIX.
            // 3. AccountAuth controller notified on BOTH LINUX_PAIR_ID_V1: paths, READY/DOWN, WATCH_ACCOUNTS, WATCH_ACCOUNT_SYNC.
            ByteArrayOutputStream a4Out = new ByteArrayOutputStream();
            System.setOut(new PrintStream(a4Out, true, nonUtf8));
            AppleAccountAuthStatusCodec.Snapshot a4Snap = new AppleAccountAuthStatusCodec.Snapshot(
                    AppleAccountAuthStatusCodec.VERSION,
                    1L,
                    1_765_000_000_000L,
                    AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN,
                    true,
                    "hsa2",
                    "watch_direct",
                    false,
                    true,
                    true,
                    true,
                    false,
                    java.util.List.of(AppleAccountVaultCodec.TOKEN_PET),
                    false,
                    java.util.List.of(),
                    null,
                    null);
            stop.set(false);
            var a4Outbound = new LinkedBlockingQueue<OutboundAppMessage>(8);
            try (var output = new LinuxProtocolOutput(root.resolve("a4-account.log"), secrets, bonds, records, stop);
                 var accountAuth = new DesktopAppleAccountAuthController(secrets, a4Outbound)) {
                output.attachAccountAuth(accountAuth);
                System.out.println(AppleAccountAuthStatusCodec.BRIDGE_PREFIX
                        + AppleAccountAuthStatusCodec.encodeJson(a4Snap));
                System.out.println(AppleAccountAuthStatusCodec.BRIDGE_PREFIX
                        + "{\"version\":1,\"email\":\"A4_LEAK@icloud.test\"}");
                System.out.println("LINUX_PAIR_ID_V1:" + facePair);
                System.out.println("BRIDGE_TRANSPORT_V1:READY:" + faceEpoch);
                System.out.println(WatchAccountsInfoCodec.BRIDGE_PREFIX + acctJson);
                System.out.println(WatchAccountSyncCodec.BRIDGE_PREFIX + syncJson);
                System.out.println("BRIDGE_TRANSPORT_V1:DOWN");
            }
            String a4Visible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(a4Out.toByteArray()))
                    .toString();
            String a4Journal = Files.readString(root.resolve("a4-account.log"), StandardCharsets.UTF_8);
            assertTrue(a4Visible.contains(AppleAccountAuthStatusCodec.DESKTOP_PREFIX)
                    && a4Visible.contains("\"phase\":\"SIGNED_IN\"")
                    && a4Visible.contains("\"anisetteMode\":\"watch_direct\""),
                    "Missing projected DESKTOP_APPLE_ACCOUNT_V1: " + a4Visible);
            assertNotContains(a4Visible, AppleAccountAuthStatusCodec.BRIDGE_PREFIX, "Raw BRIDGE_APPLE_ACCOUNT_V1 leaked");
            assertNotContains(a4Visible, "A4_LEAK", "Malformed Apple account JSON leaked");
            assertNotContains(a4Journal, AppleAccountAuthStatusCodec.BRIDGE_PREFIX, "Apple account status leaked to journal");
            assertNotContains(a4Journal, AppleAccountAuthStatusCodec.DESKTOP_PREFIX, "Desktop Apple account status leaked to journal");
            assertNotContains(a4Journal, "A4_LEAK", "Malformed Apple account JSON leaked to journal");

            // Hard-reject WatchAnisetteMaterialIpcCodec.PREFIX on desktop stdout.
            ByteArrayOutputStream rejectMatOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(rejectMatOut, true, StandardCharsets.UTF_8));
            stop.set(false);
            try (var output = new LinuxProtocolOutput(root.resolve("a4-mat-reject.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchAnisetteMaterialIpcCodec.PREFIX + "NEVER_DESKTOP_MATERIAL");
            }
            assertTrue(stop.get(), "WatchAnisetteMaterialIpcCodec.PREFIX must stop output");
            assertNotContains(rejectMatOut.toString(StandardCharsets.UTF_8), "NEVER_DESKTOP_MATERIAL",
                    "Watch auth material leaked to stdout");

            // Hard-reject DesktopAppleAccountIpcCodec.SEND_PREFIX on desktop stdout.
            ByteArrayOutputStream rejectSendOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(rejectSendOut, true, StandardCharsets.UTF_8));
            stop.set(false);
            try (var output = new LinuxProtocolOutput(root.resolve("a4-send-reject.log"), secrets, bonds, records, stop)) {
                System.out.println(DesktopAppleAccountIpcCodec.SEND_PREFIX + "NEVER_ECHO_TLV");
            }
            assertTrue(stop.get(), "DesktopAppleAccountIpcCodec.SEND_PREFIX must stop output");
            assertNotContains(rejectSendOut.toString(StandardCharsets.UTF_8), "NEVER_ECHO_TLV",
                    "Desktop Apple account send TLV leaked to stdout");

            // Verify Phase A5: BRIDGE_WATCH_WALLET_V1: -> DESKTOP_WATCH_WALLET_V1: and
            // BRIDGE_WATCH_READINESS_V1: -> DESKTOP_WATCH_READINESS_V1: with UTF-8 preservation
            // on non-UTF-8 PrintStream, PII/malformed rejection, and ZERO raw logging to protocol.log.
            ByteArrayOutputStream a5Out = new ByteArrayOutputStream();
            System.setOut(new PrintStream(a5Out, true, nonUtf8));
            stop.set(false);
            WatchWalletSyncCodec.WalletSnapshot a5WalletSnap = new WatchWalletSyncCodec.WalletSnapshot(
                    1,
                    facePair,
                    faceEpoch,
                    2L,
                    1_765_000_010_000L,
                    WatchWalletSyncCodec.SyncPhase.SYNCED,
                    true,
                    1,
                    1,
                    null,
                    null,
                    0,
                    java.util.List.of(new WatchWalletSyncCodec.PassItem(
                            "AAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                            "pass.com.example.boarding",
                            "Аэрофлот 航空",
                            "Boarding Pass",
                            "AERO",
                            "boardingPass",
                            "2027-01-01T00:00:00Z",
                            true,
                            false,
                            42_150L,
                            WatchWalletSyncCodec.SOURCE_COMPANION)));
            WatchWalletSyncCodec.ReadinessSnapshot a5ReadinessSnap = new WatchWalletSyncCodec.ReadinessSnapshot(
                    1,
                    facePair,
                    faceEpoch,
                    3L,
                    1_765_000_011_000L,
                    true,
                    Boolean.TRUE,
                    Boolean.FALSE,
                    Boolean.FALSE,
                    WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
                    true,
                    false,
                    true,
                    1,
                    4L,
                    0L,
                    false,
                    0,
                    0L,
                    null,
                    null,
                    null,
                    null,
                    false,
                    null);
            String a5WalletJson = WatchWalletSyncCodec.encodeWalletJson(a5WalletSnap);
            String a5ReadinessJson = WatchWalletSyncCodec.encodeReadinessJson(a5ReadinessSnap);
            try (var output = new LinuxProtocolOutput(root.resolve("a5-wallet.log"), secrets, bonds, records, stop)) {
                System.out.println(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX + a5WalletJson);
                System.out.println(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX
                        + "{\"schemaVersion\":1,\"serialNumber\":\"WALLET_PII_LEAK\"}");
                System.out.println(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX + a5ReadinessJson);
                System.out.println(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX
                        + "{\"schemaVersion\":1,\"pair\":null,\"epoch\":null,\"bad\":\"READINESS_BAD\"}");
            }
            String a5Visible = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(a5Out.toByteArray()))
                    .toString();
            String a5Journal = Files.readString(root.resolve("a5-wallet.log"), StandardCharsets.UTF_8);
            assertTrue(a5Visible.contains(WatchWalletSyncCodec.DESKTOP_WALLET_PREFIX)
                    && a5Visible.contains("Аэрофлот 航空")
                    && a5Visible.contains("\"syncPhase\":\"SYNCED\"")
                    && a5Visible.contains(WatchWalletSyncCodec.DESKTOP_READINESS_PREFIX)
                    && a5Visible.contains("\"passcodeSource\":\"passbook_provisioning\""),
                    "Missing projected DESKTOP_WATCH_WALLET_V1 or DESKTOP_WATCH_READINESS_V1: " + a5Visible);
            assertNotContains(a5Visible, WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX, "Raw BRIDGE_WATCH_WALLET_V1 leaked");
            assertNotContains(a5Visible, WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX, "Raw BRIDGE_WATCH_READINESS_V1 leaked");
            assertNotContains(a5Visible, "WALLET_PII_LEAK", "Malformed Wallet JSON leaked");
            assertNotContains(a5Visible, "READINESS_BAD", "Malformed Readiness JSON leaked");
            for (String sensitive : new String[]{
                    WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX,
                    WatchWalletSyncCodec.DESKTOP_WALLET_PREFIX,
                    WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX,
                    WatchWalletSyncCodec.DESKTOP_READINESS_PREFIX,
                    "Аэрофлот 航空",
                    "WALLET_PII_LEAK",
                    "READINESS_BAD"}) {
                assertNotContains(a5Journal, sensitive, "Wallet/Readiness payload leaked to protocol.log: " + sensitive);
            }
        } finally {
            System.setOut(console);
            deleteRecursively(root);
        }
        System.out.println("Linux protocol output: PASS");
    }
}
