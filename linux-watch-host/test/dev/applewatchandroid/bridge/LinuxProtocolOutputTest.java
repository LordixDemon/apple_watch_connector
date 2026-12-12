package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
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
                if (!Boolean.TRUE.equals(bonds.poll()) || !Arrays.equals(bond, secrets.load("bond.sealed"))) {
                    throw new AssertionError("Persistence ACK before durable readback");
                }
                System.out.println(PAIRING_SESSION_PREFIX + "INVALID_SECRET");
                if (!Boolean.FALSE.equals(records.poll())) throw new AssertionError("Invalid record was acknowledged");
            }
            if (System.out != capture) throw new AssertionError("Stdout not restored");
            String visible = publicBytes.toString(StandardCharsets.UTF_8);
            String journal = Files.readString(root.resolve("protocol.log"));
            for (String secret : new String[]{envelope, "INVALID_SECRET", "PRIVATE_BODY"}) {
                if (visible.contains(secret) || journal.contains(secret)) throw new AssertionError("Private envelope leaked");
            }
            if (!visible.contains("LINUX_SECRET_STORE_FAILED")) throw new AssertionError("Missing failure receipt");
            try (var output = new LinuxProtocolOutput(root.resolve("protocol.log"), secrets, bonds, records, stop)) {
                System.out.println(LOCAL_IDENTITY_PREFIX + "NEVER_PUBLIC");
            }
            if (!stop.get() || publicBytes.toString(StandardCharsets.UTF_8).contains("NEVER_PUBLIC")) {
                throw new AssertionError("Unexpected private envelope did not stop output");
            }
            try (var journalWriter = new LinuxProtocolOutput.Journal(root.resolve("small.log"), 10)) {
                journalWriter.append("123456");
                journalWriter.append("abcdef");
            }
            if (Files.size(root.resolve("small.log")) > 10 || !Files.exists(root.resolve("protocol.previous.log"))) {
                throw new AssertionError("Journal rotation failed");
            }
            // Verify LinuxHealthController consumes private Health IPC frames while preserving
            // BridgeApplicationEventCodec projection to stdout for Rust/Flutter, and verify
            // UTF-8 wire output + Windows CRLF stripping even when previous System.out is non-UTF-8.
            stop.set(false);
            ByteArrayOutputStream healthOut = new ByteArrayOutputStream();
            java.nio.charset.Charset nonUtf8 = java.nio.charset.Charset.isSupported("GBK")
                    ? java.nio.charset.Charset.forName("GBK")
                    : StandardCharsets.ISO_8859_1;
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
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, new java.security.SecureRandom());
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
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(rawHealthBytes))
                    .toString();
            String healthJournal = Files.readString(root.resolve("health-protocol.log"), StandardCharsets.UTF_8);
            if (!healthVisible.contains("Δ") || !healthVisible.contains("中文 Watch8,2")) {
                throw new AssertionError("UTF-8 characters were corrupted on non-UTF-8 previous PrintStream: " + healthVisible);
            }
            if (healthVisible.contains("\r") || healthJournal.contains("\r")) {
                throw new AssertionError("CRLF carriage return leaked into wire output or journal");
            }
            if (healthVisible.contains("PRIVATE_HEALTH_CIPHERTEXT") || healthJournal.contains("PRIVATE_HEALTH_CIPHERTEXT")) {
                throw new AssertionError("Private Health IPC leaked to stdout or journal");
            }
            if (!healthVisible.contains("DESKTOP_ABOUT_V1:") || !healthVisible.contains("\"batteryLevel\":83")) {
                throw new AssertionError("BridgeApplicationEventCodec was swallowed instead of projected: " + healthVisible);
            }
            if (!healthJournal.contains("LINUX HEALTH transport down")) {
                throw new AssertionError("Windows CRLF BRIDGE_TRANSPORT_V1:DOWN did not trigger health.onTransportDown()");
            }

            // Verify BRIDGE_COMMAND_STATUS_V1: interception -> DESKTOP_OPERATION_STATUS_V1: JSON
            // through ProtocolHost.queueStructuredRequest(SEND_TEST_BULLETIN) without leaking raw base64 or requestId to protocol.log.
            ByteArrayOutputStream opOut = new ByteArrayOutputStream();
            System.setOut(new PrintStream(opOut, true, StandardCharsets.UTF_8));
            java.util.UUID opEpoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
            java.util.UUID opReqId = java.util.UUID.fromString("33333333-4444-4555-8666-777777777777");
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
            if (!opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"status\":\"HAL_ACCEPTED\"}")
                    || !opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"status\":\"APP_ACK_RECEIVED\"}")
                    || !opVisible.contains("DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\"" + opReqId + "\",\"status\":\"EXPIRED\"}")) {
                throw new AssertionError("Missing projected DESKTOP_OPERATION_STATUS_V1 JSON: " + opVisible);
            }
            if (opVisible.contains(BridgeCommandCodec.STATUS_PREFIX) || opVisible.contains(rawAckStatusB64)
                    || opVisible.contains("!!!MALFORMED!!!")) {
                throw new AssertionError("Raw BRIDGE_COMMAND_STATUS_V1 leaked to stdout: " + opVisible);
            }
            if (opJournal.contains(BridgeCommandCodec.STATUS_PREFIX) || opJournal.contains(rawAckStatusB64)
                    || opJournal.contains(opReqId.toString()) || opJournal.contains("Private Op Title")) {
                throw new AssertionError("Raw command status or requestId leaked to protocol.log: " + opJournal);
            }
            if (!opJournal.contains("DESKTOP OPERATION STATUS: stage=APP_ACK_RECEIVED; requestId logged=false.")
                    || !opJournal.contains("DESKTOP OPERATION STATUS rejected; payload logged=false.")) {
                throw new AssertionError("Missing clean operation status summary in protocol.log: " + opJournal);
            }
        } finally {
            System.setOut(console);
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("Linux protocol output: PASS");
    }
}
