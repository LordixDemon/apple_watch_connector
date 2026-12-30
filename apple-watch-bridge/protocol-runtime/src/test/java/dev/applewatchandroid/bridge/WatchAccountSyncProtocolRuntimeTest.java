package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * End-to-end protocol-runtime integration tests for Phase A3
 * ({@code com.apple.private.alloy.accountssync} over one-way {@code COMMAND_DATA 0x00}):
 * stdin IPC decoding + queue-full rejection/wiping, inventory-required auto-refresh,
 * iTunesStore & AppleAccount Yorktown pushes, {@code cmd="auth"} reuse vs {@code ACCOUNT_CONFLICT},
 * {@code cmd="deleted"}, Watch-initiated {@code fetch-accounts} & {@code prompt} (respond,
 * cancel, timeout with {@code watchAccountSession == null}), malformed frame resilience,
 * session cleanup wiping, and strict zero-secret/zero-PII stdout audit.
 */
public final class WatchAccountSyncProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";

    @Test
    public void halCommandReaderDispatchesDesktopAppleAccountCommandWithoutLoggingSecrets()
            throws Exception {
        String secretEmail = "desktop.stdin.secret@icloud.test";
        String secretPwd = "DesktopStdinSecret!99";
        byte[] frame;
        try (DesktopAppleAccountIpcCodec.Command cmd = new DesktopAppleAccountIpcCodec.Command(
                DesktopAppleAccountIpcCodec.Action.BEGIN_SIGN_IN,
                secretEmail.getBytes(StandardCharsets.UTF_8),
                secretPwd.getBytes(StandardCharsets.UTF_8),
                "companion_proxied",
                "https://anisette.example.org/v1".getBytes(StandardCharsets.UTF_8),
                null, null, false, false, null, null, null, null, null)) {
            frame = DesktopAppleAccountIpcCodec.encode(cmd);
        }
        String payloadB64 = BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP);
        Arrays.fill(frame, (byte) 0);

        List<String> received = new ArrayList<>();
        ProtocolHost.setDesktopAccountCommandHandler(received::add);
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(4);
        InputStream savedIn = System.in;
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        AtomicBoolean stop = new AtomicBoolean();
        try {
            String stdinPayload = DesktopAppleAccountIpcCodec.SEND_PREFIX + payloadB64 + "\nSTOP\n";
            System.setIn(new ByteArrayInputStream(stdinPayload.getBytes(StandardCharsets.UTF_8)));
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            HalCommandReader.start(
                    stop,
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    outbound);
            long deadline = System.currentTimeMillis() + 5_000L;
            while (!stop.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("HalCommandReader must finish STOP", stop.get());
            assertEquals("Expected exactly 1 dispatched Desktop Apple account command", 1, received.size());
            assertEquals(payloadB64, received.get(0));

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertFalse("Raw Desktop account prefix must never be logged",
                    stdout.contains(DesktopAppleAccountIpcCodec.SEND_PREFIX));
            assertFalse("Base64 TLV payload must never be logged", stdout.contains(payloadB64));
            assertFalse("Secret email leaked", stdout.contains(secretEmail));
            assertFalse("Secret password leaked", stdout.contains(secretPwd));
            assertFalse("INPUT IGNORED must not trigger on Desktop account command",
                    stdout.contains("INPUT IGNORED"));
        } finally {
            ProtocolHost.resetSessionControls();
            System.setIn(savedIn);
            System.setOut(savedOut);
        }
    }

    @Test
    public void authMaterialCommandDeliversInJvmAndAndroidStdoutAndPropagatesMalformedTimeoutAndResetFailures()
            throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        record DeliveredMaterial(UUID reqId, boolean ok, String errorCode, String mid, String otp) { }
        List<DeliveredMaterial> inJvmDeliveries = new ArrayList<>();

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Desktop in-JVM listener receives copies directly with ZERO stdout material bytes!
            ProtocolHost.setWatchAccountMaterialListener((reqId, ok, errCode, devCopy, anisCopy) -> {
                try (WatchAccountsInfoCodec.WatchAkDevice d = devCopy;
                     WatchAnisetteCodec.AnisetteData a = anisCopy) {
                    String mid = a != null ? new String(a.machineIdUtf8(), StandardCharsets.UTF_8) : null;
                    String otp = a != null ? new String(a.oneTimePasswordUtf8(), StandardCharsets.UTF_8) : null;
                    inJvmDeliveries.add(new DeliveredMaterial(reqId, ok, errCode, mid, otp));
                }
            });

            UUID reqDesktop = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqDesktop, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> anisTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ANISETTE_SERVICE);
            assertEquals(1, anisTxs.size());
            UUID akidDesktop = extractAnisetteAkid(anisTxs.get(0));
            String msgUuidDesktop = anisTxs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            byte[] validAnisetteReply = encodeValidAnisetteReply(
                    akidDesktop, "DESKTOP-MID-SECRET", "DESKTOP-OTP-SECRET", 0x8000_0000_0000_0011L);
            deliverAnisetteDataFromWatch(loop, session, runner, validAnisetteReply, msgUuidDesktop);

            assertEquals(1, inJvmDeliveries.size());
            assertEquals(reqDesktop, inJvmDeliveries.get(0).reqId());
            assertTrue(inJvmDeliveries.get(0).ok());
            assertEquals("DESKTOP-MID-SECRET", inJvmDeliveries.get(0).mid());
            assertEquals("DESKTOP-OTP-SECRET", inJvmDeliveries.get(0).otp());
            assertFalse("Desktop in-JVM mode must emit ZERO BRIDGE_WATCH_ANISETTE_MATERIAL_V1 lines",
                    captured.toString(StandardCharsets.UTF_8).contains(WatchAnisetteMaterialIpcCodec.PREFIX));
            assertFalse("Desktop secrets must not appear in stdout",
                    captured.toString(StandardCharsets.UTF_8).contains("DESKTOP-MID-SECRET"));

            // 2. Malformed Anisette reply delivers ANISETTE_MALFORMED cleanly.
            UUID reqMalformed = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqMalformed, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            anisTxs = findWatchDataEvents(watchReceived, IdsApplicationRoute.ANISETTE_SERVICE);
            assertEquals(1, anisTxs.size());
            String msgUuidMalformed = anisTxs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            deliverAnisetteDataFromWatch(loop, session, runner, new byte[]{0x01, 0x02, 0x03}, msgUuidMalformed);
            assertEquals(2, inJvmDeliveries.size());
            assertEquals(reqMalformed, inJvmDeliveries.get(1).reqId());
            assertFalse(inJvmDeliveries.get(1).ok());
            assertEquals("ANISETTE_MALFORMED", inJvmDeliveries.get(1).errorCode());

            // 3. Timeout via pollWatchAccount delivers ANISETTE_TIMEOUT cleanly.
            UUID reqTimeout = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqTimeout, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            closeAll(watchReceived);
            watchReceived.clear();

            long afterTimeout = BridgeClock.elapsedRealtime() + WatchAccountSession.RPC_TIMEOUT_MS + 1_000L;
            runner.appServices.pollWatchAccount(afterTimeout, System.currentTimeMillis() + 31_000L, 0x41);
            assertEquals(3, inJvmDeliveries.size());
            assertEquals(reqTimeout, inJvmDeliveries.get(2).reqId());
            assertFalse(inJvmDeliveries.get(2).ok());
            assertEquals("ANISETTE_TIMEOUT", inJvmDeliveries.get(2).errorCode());

            // 4. Android stdout mode (listener == null): emits BRIDGE_WATCH_ANISETTE_MATERIAL_V1: directly.
            ProtocolHost.setWatchAccountMaterialListener(null);
            captured.reset();
            UUID reqAndroid = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqAndroid, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            anisTxs = findWatchDataEvents(watchReceived, IdsApplicationRoute.ANISETTE_SERVICE);
            assertEquals(1, anisTxs.size());
            UUID akidAndroid = extractAnisetteAkid(anisTxs.get(0));
            String msgUuidAndroid = anisTxs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            deliverAnisetteDataFromWatch(
                    loop, session, runner,
                    encodeValidAnisetteReply(akidAndroid, "ANDROID-MID-SECRET", "ANDROID-OTP-SECRET", 42L),
                    msgUuidAndroid);
            WatchAnisetteMaterialIpcCodec.Material decodedStdout = null;
            for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
                if (line.startsWith(WatchAnisetteMaterialIpcCodec.PREFIX)) {
                    byte[] raw = BridgeBase64.decode(
                            line.substring(WatchAnisetteMaterialIpcCodec.PREFIX.length()),
                            BridgeBase64.NO_WRAP);
                    decodedStdout = WatchAnisetteMaterialIpcCodec.decode(raw);
                }
            }
            assertNotNull("Android mode must emit BRIDGE_WATCH_ANISETTE_MATERIAL_V1:", decodedStdout);
            try (WatchAnisetteMaterialIpcCodec.Material m = decodedStdout;
                 WatchAnisetteCodec.AnisetteData a = m.copyAnisette()) {
                assertTrue(m.ok());
                assertEquals(reqAndroid, m.requestId());
                assertEquals(PAIR, m.pair());
                assertEquals(epoch, m.epoch());
                assertNotNull(a);
                assertEquals("ANDROID-MID-SECRET", new String(a.machineIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("ANDROID-OTP-SECRET", new String(a.oneTimePasswordUtf8(), StandardCharsets.UTF_8));
            }

            // 5. Session reset (runner.cleanup()) delivers SESSION_RESET to pending auth material callers!
            ProtocolHost.setWatchAccountMaterialListener((reqId, ok, errCode, devCopy, anisCopy) -> {
                if (devCopy != null) devCopy.destroy();
                if (anisCopy != null) anisCopy.destroy();
                inJvmDeliveries.add(new DeliveredMaterial(reqId, ok, errCode, null, null));
            });
            UUID reqReset = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqReset, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            runner.cleanup();
            assertEquals(4, inJvmDeliveries.size());
            assertEquals(reqReset, inJvmDeliveries.get(3).reqId());
            assertFalse(inJvmDeliveries.get(3).ok());
            assertEquals("SESSION_RESET", inJvmDeliveries.get(3).errorCode());
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            closeAll(watchReceived);
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) rem.destroy();
        }
    }

    @Test
    public void queueStructuredRequestAuthMaterialNotifiesListenerOnQueueFullStaleEpochAndException() {
        record MaterialError(UUID reqId, boolean ok, String errorCode) { }
        List<MaterialError> callbacks = new ArrayList<>();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        UUID staleEpoch = UUID.randomUUID();
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> fullQueue = new LinkedBlockingQueue<>(1);
        fullQueue.add(new ProtocolHost.OutboundAppMessage("dummy", 0, new byte[0]));
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            ProtocolHost.setWatchAccountMaterialListener((reqId, ok, errorCode, devCopy, anisCopy) -> {
                if (devCopy != null) devCopy.destroy();
                if (anisCopy != null) anisCopy.destroy();
                callbacks.add(new MaterialError(reqId, ok, errorCode));
            });

            // 1. accepted == false due to full outbound queue -> immediate ANISETTE_BUSY callback.
            UUID reqFull = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqFull, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    fullQueue);

            // 2. accepted == false due to stale epoch -> immediate ANISETTE_BUSY callback.
            UUID reqStale = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqStale, staleEpoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    new LinkedBlockingQueue<>(4));

            // 3. RuntimeException caught (null queue) -> immediate ANISETTE_BUSY callback.
            UUID reqEx = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqEx, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    null);

            assertEquals(3, callbacks.size());
            assertEquals(new MaterialError(reqFull, false, "ANISETTE_BUSY"), callbacks.get(0));
            assertEquals(new MaterialError(reqStale, false, "ANISETTE_BUSY"), callbacks.get(1));
            assertEquals(new MaterialError(reqEx, false, "ANISETTE_BUSY"), callbacks.get(2));
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = fullQueue.poll()) != null) rem.destroy();
        }
    }

    @Test
    public void failedAnisetteReplyNeverEmitsWatchDeviceHardwareIdsOnAndroidStdout() throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        String secretUdid = "00008310-FAILED-UDID-SECRET";
        String secretMlb = "C02FAILEDMLBSECRET";
        String secretRom = "DE:AD:BE:EF:CA:FE";

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));
            ProtocolHost.setWatchAccountMaterialListener(null);

            // First populate WatchAkDevice in WatchAccountSession via NSSAccountsInfo type 9/10!
            UUID reqAcc = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqAcc, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> accReqs = findWatchProtobufEvents(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            assertEquals(1, accReqs.size());
            String accMsgUuid = accReqs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            ByteArrayOutputStream nssResp = new ByteArrayOutputStream();
            writeFieldBytes(nssResp, 2, encodeTestAkDevice(secretUdid, secretMlb, secretRom));
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                    nssResp.toByteArray(), accMsgUuid);
            try (WatchAccountsInfoCodec.WatchAkDevice cachedDev =
                         runner.watchAccountSession.copyWatchAkDevice()) {
                assertNotNull("WatchAkDevice must be cached in session", cachedDev);
            }

            // Now issue COMMAND_FETCH_AUTH_MATERIAL and return aksuc=false from Watch!
            captured.reset();
            UUID reqFail = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqFail, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> anisTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ANISETTE_SERVICE);
            assertEquals(1, anisTxs.size());
            UUID akid = extractAnisetteAkid(anisTxs.get(0));
            String anisMsgUuid = anisTxs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            LinkedHashMap<String, Object> failReply = new LinkedHashMap<>();
            failReply.put("aktyp", Long.valueOf(WatchAnisetteCodec.AK_TYPE_REPLY));
            failReply.put("akid", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
            failReply.put("akrid", akid.toString().toUpperCase(Locale.ROOT));
            failReply.put("aksuc", Boolean.FALSE);
            byte[] failPayload = AppleBinaryPropertyList.encodeBounded(
                    failReply, WatchAnisetteCodec.MAX_MESSAGE_BYTES);
            deliverAnisetteDataFromWatch(loop, session, runner, failPayload, anisMsgUuid);

            WatchAnisetteMaterialIpcCodec.Material decoded = null;
            String stdout = captured.toString(StandardCharsets.UTF_8);
            for (String line : stdout.split("\\R")) {
                if (line.startsWith(WatchAnisetteMaterialIpcCodec.PREFIX)) {
                    byte[] raw = BridgeBase64.decode(
                            line.substring(WatchAnisetteMaterialIpcCodec.PREFIX.length()),
                            BridgeBase64.NO_WRAP);
                    decoded = WatchAnisetteMaterialIpcCodec.decode(raw);
                }
            }
            assertNotNull("Failed auth material must emit failure envelope", decoded);
            try (WatchAnisetteMaterialIpcCodec.Material m = decoded) {
                assertFalse(m.ok());
                assertEquals("ANISETTE_FAILED", m.errorCode());
                assertNull("Failed Anisette reply MUST NOT include WatchAkDevice", m.copyWatchDevice());
                assertNull(m.copyAnisette());
            }
            assertFalse("UDID must never appear in stdout", stdout.contains(secretUdid));
            assertFalse("MLB must never appear in stdout", stdout.contains(secretMlb));
            assertFalse("ROM must never appear in stdout", stdout.contains(secretRom));
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            closeAll(watchReceived);
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) rem.destroy();
        }
    }

    @Test
    public void authMaterialDeliveredBeforeOperationalStatusFailureOnMalformedTimeoutAndBusy()
            throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(32);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));
            // Android child HAL mode (stdout IPC: listener == null).
            ProtocolHost.setWatchAccountMaterialListener(null);

            // 1. Malformed Anisette reply: BRIDGE_WATCH_ANISETTE_MATERIAL_V1 (ANISETTE_MALFORMED)
            //    must be written to stdout STRICTLY BEFORE BRIDGE_COMMAND_STATUS_V1 (FAILED).
            UUID reqMalformed = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqMalformed, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> anisTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ANISETTE_SERVICE);
            assertEquals(1, anisTxs.size());
            String msgUuidMalformed = anisTxs.get(0).messageUuid;
            closeAll(watchReceived);
            watchReceived.clear();

            captured.reset();
            deliverAnisetteDataFromWatch(loop, session, runner, new byte[]{0x01, 0x02, 0x03}, msgUuidMalformed);
            assertMaterialLinePrecedesStatusLine(
                    captured.toString(StandardCharsets.UTF_8),
                    reqMalformed,
                    false,
                    "ANISETTE_MALFORMED",
                    BridgeCommandCodec.Stage.FAILED);

            // 2. Timeout via pollWatchAccount: BRIDGE_WATCH_ANISETTE_MATERIAL_V1 (ANISETTE_TIMEOUT)
            //    must be written to stdout STRICTLY BEFORE BRIDGE_COMMAND_STATUS_V1 (FAILED).
            UUID reqTimeout = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqTimeout, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            closeAll(watchReceived);
            watchReceived.clear();

            captured.reset();
            long afterTimeout = BridgeClock.elapsedRealtime() + WatchAccountSession.RPC_TIMEOUT_MS + 1_000L;
            runner.appServices.pollWatchAccount(afterTimeout, System.currentTimeMillis() + 31_000L, 0x41);
            assertMaterialLinePrecedesStatusLine(
                    captured.toString(StandardCharsets.UTF_8),
                    reqTimeout,
                    false,
                    "ANISETTE_TIMEOUT",
                    BridgeCommandCodec.Stage.FAILED);

            // 3. Pending limit reached (16 in-flight + 17th): BRIDGE_WATCH_ANISETTE_MATERIAL_V1
            //    (ANISETTE_BUSY) must be written STRICTLY BEFORE BRIDGE_COMMAND_STATUS_V1 (FAILED).
            for (int i = 0; i < 16; i++) {
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(
                                UUID.randomUUID(), epoch, BridgeClock.elapsedRealtime() + 60_000L,
                                WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                        outbound);
            }
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            closeAll(watchReceived);
            watchReceived.clear();

            captured.reset();
            UUID reqBusy = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqBusy, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            assertMaterialLinePrecedesStatusLine(
                    captured.toString(StandardCharsets.UTF_8),
                    reqBusy,
                    false,
                    "ANISETTE_BUSY",
                    BridgeCommandCodec.Stage.FAILED);
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            closeAll(watchReceived);
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) rem.destroy();
        }
    }

    private static void assertMaterialLinePrecedesStatusLine(
            String stdout,
            UUID reqId,
            boolean expectedOk,
            String expectedErrorCode,
            BridgeCommandCodec.Stage expectedStage) {
        int materialLine = -1;
        int statusLine = -1;
        String[] lines = stdout.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith(WatchAnisetteMaterialIpcCodec.PREFIX)) {
                byte[] raw = BridgeBase64.decode(
                        line.substring(WatchAnisetteMaterialIpcCodec.PREFIX.length()),
                        BridgeBase64.NO_WRAP);
                try (WatchAnisetteMaterialIpcCodec.Material m = WatchAnisetteMaterialIpcCodec.decode(raw)) {
                    if (reqId.equals(m.requestId())) {
                        assertEquals(expectedOk, m.ok());
                        assertEquals(expectedErrorCode, m.errorCode());
                        if (materialLine < 0) {
                            materialLine = i;
                        }
                    }
                }
            } else if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] frame = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()),
                        BridgeBase64.NO_WRAP);
                BridgeCommandCodec.Status st = BridgeCommandCodec.decodeStatus(frame);
                if (reqId.equals(st.id()) && expectedStage == st.stage() && statusLine < 0) {
                    statusLine = i;
                }
            }
        }
        assertTrue("Expected BRIDGE_WATCH_ANISETTE_MATERIAL_V1 line for " + reqId, materialLine >= 0);
        assertTrue("Expected BRIDGE_COMMAND_STATUS_V1 " + expectedStage + " line for " + reqId,
                statusLine >= 0);
        assertTrue("BRIDGE_WATCH_ANISETTE_MATERIAL_V1 (line " + materialLine
                        + ") must precede BRIDGE_COMMAND_STATUS_V1 " + expectedStage
                        + " (line " + statusLine + ")",
                materialLine < statusLine);
    }

    private static byte[] encodeTestAkDevice(String udid, String mlb, String rom) {
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid rootUid = b.reserve();
            Map<String, Object> dev = new LinkedHashMap<>();
            dev.put("$class", b.addClass("AKDevice", List.of("AKDevice", "NSObject")));
            dev.put("_uniqueDeviceIdentifier", b.add(udid));
            dev.put("_MLBSerialNumber", b.add(mlb));
            dev.put("_ROMAddress", b.add(rom));
            dev.put("_linkType", b.add(2L));
            b.set(rootUid, dev);
            return b.finish(rootUid);
        }
    }

    private static UUID extractAnisetteAkid(IdsModernSessionCoordinator.SessionEvent ev) {
        byte[] payload = ev.payload();
        try {
            Object decoded = AppleBinaryPropertyList.decodeBounded(payload, 32 * 1024, 256, true);
            try {
                Map<?, ?> dict = (Map<?, ?>) decoded;
                return UUID.fromString((String) dict.get("akid"));
            } finally {
                BoundedXmlPlistParser.wipeDecodedGraph(decoded);
            }
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static byte[] encodeValidAnisetteReply(UUID akrid, String mid, String otp, long rinfo) {
        byte[] archivedAnisette;
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid rootUid = b.reserve();
            AppleBinaryPropertyList.Uid cls = b.addClass("AKAnisetteData", List.of("AKAnisetteData", "NSObject"));
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("$class", cls);
            root.put("_machineID", b.add(mid));
            root.put("_oneTimePassword", b.add(otp));
            root.put("_routingInfo", b.add(Long.valueOf(rinfo)));
            b.set(rootUid, root);
            archivedAnisette = b.finishBounded(rootUid, WatchAnisetteCodec.MAX_ARCHIVE_BYTES);
        }
        LinkedHashMap<String, Object> reply = new LinkedHashMap<>();
        reply.put("aktyp", Long.valueOf(WatchAnisetteCodec.AK_TYPE_REPLY));
        reply.put("akid", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
        reply.put("akrid", akrid.toString().toUpperCase(Locale.ROOT));
        reply.put("aksuc", Boolean.TRUE);
        reply.put("akret", archivedAnisette);
        return AppleBinaryPropertyList.encodeBounded(reply, WatchAnisetteCodec.MAX_MESSAGE_BYTES);
    }

    private static void deliverAnisetteDataFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] replyPayload,
            String responseToUuid) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.sendApplicationDictionaryResponse(
                IdsApplicationRoute.ANISETTE_SERVICE, replyPayload, responseToUuid)) {
            deliverCoordinatorOutputToPhone(loop, session, runner, coordOut, "TEST WATCH ANISETTE RX");
        }
    }

    @Test
    public void halCommandReaderDecodesPrivateEnvelopeAndWipesOnQueueFullWithoutLoggingSecrets()
            throws Exception {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        UUID req1Id = UUID.randomUUID();
        UUID req2Id = UUID.randomUUID();
        String secretEmail = "stdin.secret.user@icloud.test";
        String secretPet = "STDIN-PET-SECRET-99999";

        String line1;
        String line2;
        try (WatchAccountSyncIpcCodec.Request r1 = new WatchAccountSyncIpcCodec.Request(
                PAIR, epoch, req1Id, BridgeClock.elapsedRealtime() + 60_000L,
                WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                false, null,
                secretEmail.getBytes(StandardCharsets.UTF_8),
                "ALT-STDIN-1".getBytes(StandardCharsets.UTF_8),
                "1234567".getBytes(StandardCharsets.UTF_8),
                secretPet.getBytes(StandardCharsets.UTF_8),
                null, null, null, null, null);
             WatchAccountSyncIpcCodec.Request r2 = new WatchAccountSyncIpcCodec.Request(
                     PAIR, epoch, req2Id, BridgeClock.elapsedRealtime() + 60_000L,
                     WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, null,
                     secretEmail.getBytes(StandardCharsets.UTF_8),
                     "ALT-STDIN-1".getBytes(StandardCharsets.UTF_8),
                     "1234567".getBytes(StandardCharsets.UTF_8),
                     secretPet.getBytes(StandardCharsets.UTF_8),
                     null, null, null, null, null)) {
            byte[] f1 = r1.encode();
            byte[] f2 = r2.encode();
            try {
                line1 = WatchAccountSyncIpcCodec.SEND_PREFIX + BridgeBase64.encodeToString(f1, BridgeBase64.NO_WRAP);
                line2 = WatchAccountSyncIpcCodec.SEND_PREFIX + BridgeBase64.encodeToString(f2, BridgeBase64.NO_WRAP);
            } finally {
                Arrays.fill(f1, (byte) 0);
                Arrays.fill(f2, (byte) 0);
            }
        }

        // Capacity=1 queue: line1 enqueues, line2 overflows -> emits REJECTED & destroys request
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(1);
        InputStream savedIn = System.in;
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        AtomicBoolean stop = new AtomicBoolean();
        try {
            String stdinPayload = line1 + "\n"
                    + line2 + "\n"
                    + WatchAccountSyncIpcCodec.SEND_PREFIX + "!!!MALFORMED!!!\n"
                    + "STOP\n";
            System.setIn(new ByteArrayInputStream(stdinPayload.getBytes(StandardCharsets.UTF_8)));
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));

            HalCommandReader.start(
                    stop,
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    new LinkedBlockingQueue<>(),
                    outbound);

            long deadline = System.currentTimeMillis() + 5_000L;
            while (!stop.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("HalCommandReader must finish STOP line", stop.get());

            ProtocolHost.OutboundAppMessage queued = outbound.poll(1, TimeUnit.SECONDS);
            assertNotNull("First envelope must be queued", queued);
            try {
                assertEquals(IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, queued.topic);
                assertTrue(queued.dataFrame);
                assertNotNull(queued.accountSync);
                assertEquals(req1Id, queued.accountSync.requestId());
                assertFalse(queued.accountSync.isDestroyed());
            } finally {
                queued.destroy();
            }

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Queue-full second request must emit REJECTED status",
                    hasStatus(stdout, req2Id, BridgeCommandCodec.Stage.REJECTED));
            assertTrue("Malformed envelope must log sanitized rejection",
                    stdout.contains("WATCH ACCOUNT SYNC rejected: invalid private envelope; values logged=false."));
            assertFalse("Secret email leaked", stdout.contains(secretEmail));
            assertFalse("Secret PET leaked", stdout.contains(secretPet));
            assertFalse("Raw IPC prefix leaked", stdout.contains(WatchAccountSyncIpcCodec.SEND_PREFIX));
        } finally {
            System.setIn(savedIn);
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) {
                rem.destroy();
            }
        }
    }

    @Test
    public void fullIdsLoopbackAccountSyncRoundTripPromptsConflictsAndZeroLeakage() throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        String secretEmail = "phase.a3.owner@icloud.test";
        String secretDsid = "2468135790";
        String secretAltDsid = "ALT-PHASE-A3-SECRET";
        String secretPet = "PET-PHASE-A3-SUPER-SECRET";
        String secretPlt = "PLT-PHASE-A3-SUPER-SECRET";
        String secretIdms = "IDMSDATA-PHASE-A3-SUPER-SECRET";
        String secretRawPwd = "RAW-PASSWORD-PHASE-A3-SECRET";
        String secretPromptCred = "PROMPT-REPLY-CREDENTIAL-SECRET";

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // -----------------------------------------------------------------
            // 0. Unsolicited Watch prompt BEFORE watchAccountSession exists:
            //    must be handled AND must time out cleanly via pollWatchAccount(elapsed, wall, cid)
            //    even while runner.watchAccountSession == null!
            // -----------------------------------------------------------------
            UUID earlyPromptIdn = UUID.randomUUID();
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchPrompt(earlyPromptIdn, WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE));
            assertNull("watchAccountSession must still be null prior to NSS accounts refresh",
                    runner.watchAccountSession);
            WatchAccountSyncCodec.SyncSnapshot earlySnap = lastPublishedSyncSnapshot(captured);
            assertNotNull(earlySnap);
            assertEquals(WatchAccountSyncCodec.SyncState.PROMPT_PENDING, earlySnap.state());
            assertEquals(earlyPromptIdn, earlySnap.pendingPromptIdn());

            long afterEarlyTimeout = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.PROMPT_TIMEOUT_MS + 1_000L;
            runner.appServices.pollWatchAccount(afterEarlyTimeout, System.currentTimeMillis() + 61_000L, 0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> earlyReplies = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals("Timed-out unsolicited prompt must send cancel reply", 1, earlyReplies.size());
            WatchAccountSyncCodec.DecodedMessage earlyCancel = decodeEventMessage(earlyReplies.get(0));
            assertTrue(earlyCancel.isReply());
            assertEquals(earlyPromptIdn, earlyCancel.sentMessageId());
            assertEquals(Boolean.FALSE, earlyCancel.success());
            assertEquals(WatchAccountSyncCodec.AC_ERROR_DOMAIN, earlyCancel.errorDomain());
            assertEquals(Long.valueOf(WatchAccountSyncCodec.AC_ERROR_UNKNOWN), earlyCancel.errorCode());
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 1. Inventory not yet observed -> INVENTORY_REQUIRED + auto NSS type 9 refresh
            // -----------------------------------------------------------------
            UUID reqNeedInv = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqNeedInv, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    false, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretAltDsid.getBytes(StandardCharsets.UTF_8),
                    secretDsid.getBytes(StandardCharsets.UTF_8),
                    secretPet.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            WatchAccountSyncCodec.SyncSnapshot invSnap = lastPublishedSyncSnapshot(captured);
            assertEquals("INVENTORY_REQUIRED", invSnap.lastErrorReason());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), reqNeedInv, BridgeCommandCodec.Stage.FAILED));

            List<IdsModernSessionCoordinator.SessionEvent> autoNss = findWatchProtobufEvents(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            assertEquals("INVENTORY_REQUIRED must trigger automatic NSSAccountsInfo type 9 refresh", 1, autoNss.size());
            String initialNssMsgUuid = autoNss.get(0).messageUuid;

            // Watch answers NSS type 10 with empty accounts list
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                    new byte[0], initialNssMsgUuid);
            assertTrue(runner.watchAccountSession.hasObservedAccounts());
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 2. PUSH_ITUNES_STORE -> cmd="new" -> Watch one-way COMMAND_DATA reply ->
            //    correlates by sid, completes tracker, fires verification NSS type 9 refresh!
            // -----------------------------------------------------------------
            UUID reqItunes = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqItunes, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    false, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretAltDsid.getBytes(StandardCharsets.UTF_8),
                    secretDsid.getBytes(StandardCharsets.UTF_8),
                    secretPet.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> itunesTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, itunesTxs.size());
            assertEquals(IdsSocketPairCodec.COMMAND_DATA, itunesTxs.get(0).command);
            WatchAccountSyncCodec.DecodedMessage itunesSent = decodeEventMessage(itunesTxs.get(0));
            assertFalse(itunesSent.isReply());
            assertEquals(WatchAccountSyncCodec.CMD_NEW, itunesSent.command());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, itunesSent.accountType());
            String pushedItunesIdentifier = extractAccountIdentifier(itunesTxs.get(0));
            closeAll(watchReceived);
            watchReceived.clear();

            // Watch sends one-way COMMAND_DATA reply (peerResponseIdentifier == null, irp=@YES, sid=idn, suc=@YES)
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchReply(UUID.randomUUID(), itunesSent.idn(), true, null, null));
            flushPendingNormalFrames(session);

            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    reqItunes, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            WatchAccountSyncCodec.SyncSnapshot afterItunesSnap = lastPublishedSyncSnapshot(captured);
            assertEquals(WatchAccountSyncCodec.SyncState.SYNCED, afterItunesSnap.state());
            assertTrue("Verification refresh must be pending until NSS type 10 arrives",
                    afterItunesSnap.verificationPending());

            List<IdsModernSessionCoordinator.SessionEvent> verifyNss = findWatchProtobufEvents(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            assertEquals("Success reply must trigger post-sync NSSAccountsInfo verification", 1, verifyNss.size());

            // Watch answers NSS type 10 containing the newly added iTunesStore account
            byte[] nssWithItunes = encodeSingleAccountNssResponse(
                    pushedItunesIdentifier, secretEmail, secretDsid, secretAltDsid,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE);
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                    nssWithItunes, verifyNss.get(0).messageUuid);
            assertFalse("verificationPending must clear after NSS type 10 arrives",
                    lastPublishedSyncSnapshot(captured).verificationPending());
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 3. Re-pushing same iTunesStore account switches to cmd="auth" reusing Watch identifier!
            // -----------------------------------------------------------------
            UUID reqItunesReauth = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqItunesReauth, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    false, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretAltDsid.getBytes(StandardCharsets.UTF_8),
                    secretDsid.getBytes(StandardCharsets.UTF_8),
                    secretPet.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> reauthTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, reauthTxs.size());
            WatchAccountSyncCodec.DecodedMessage reauthSent = decodeEventMessage(reauthTxs.get(0));
            assertEquals(WatchAccountSyncCodec.CMD_AUTH, reauthSent.command());
            assertEquals("cmd=auth must reuse Watch's exact identifier",
                    pushedItunesIdentifier, extractAccountIdentifier(reauthTxs.get(0)));
            closeAll(watchReceived);
            watchReceived.clear();

            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchReply(UUID.randomUUID(), reauthSent.idn(), true, null, null));
            flushPendingNormalFrames(session);
            // Complete pending verification refresh
            List<IdsModernSessionCoordinator.SessionEvent> verifyNss2 = findWatchProtobufEvents(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            if (!verifyNss2.isEmpty()) {
                deliverNssProtobufFromWatch(loop, session, runner,
                        NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                        nssWithItunes, verifyNss2.get(0).messageUuid);
            }
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 4. Pushing a DIFFERENT iTunesStore account fails closed with ACCOUNT_CONFLICT!
            // -----------------------------------------------------------------
            UUID reqConflict = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqConflict, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    false, null,
                    "different.person@icloud.test".getBytes(StandardCharsets.UTF_8),
                    "ALT-DIFFERENT-USER".getBytes(StandardCharsets.UTF_8),
                    "9999999".getBytes(StandardCharsets.UTF_8),
                    secretRawPwd.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            assertTrue("ACCOUNT_CONFLICT must send zero IDS frames",
                    findWatchDataEvents(watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE).isEmpty());
            assertEquals("ACCOUNT_CONFLICT", lastPublishedSyncSnapshot(captured).lastErrorReason());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    reqConflict, BridgeCommandCodec.Stage.FAILED));

            // -----------------------------------------------------------------
            // 5. PUSH_APPLE_ACCOUNT (Yorktown PLT + idmsdata) -> cmd="new" (no companion opts) -> suc=@YES
            // -----------------------------------------------------------------
            UUID reqApple = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqApple, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    false, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretAltDsid.getBytes(StandardCharsets.UTF_8),
                    secretDsid.getBytes(StandardCharsets.UTF_8),
                    null,
                    secretPlt.getBytes(StandardCharsets.UTF_8),
                    secretIdms.getBytes(StandardCharsets.UTF_8),
                    null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> appleTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, appleTxs.size());
            WatchAccountSyncCodec.DecodedMessage appleSent = decodeEventMessage(appleTxs.get(0));
            assertEquals(WatchAccountSyncCodec.CMD_NEW, appleSent.command());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT, appleSent.accountType());
            closeAll(watchReceived);
            watchReceived.clear();

            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchReply(UUID.randomUUID(), appleSent.idn(), true, null, null));
            flushPendingNormalFrames(session);
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    reqApple, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 6. DELETE_ACCOUNT reuses Watch's iTunesStore identifier -> cmd="deleted" -> suc=@YES
            // -----------------------------------------------------------------
            UUID reqDel = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqDel, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    true, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    secretAltDsid.getBytes(StandardCharsets.UTF_8),
                    secretDsid.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> delTxs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, delTxs.size());
            WatchAccountSyncCodec.DecodedMessage delSent = decodeEventMessage(delTxs.get(0));
            assertEquals(WatchAccountSyncCodec.CMD_DELETED, delSent.command());
            assertEquals(pushedItunesIdentifier, extractAccountIdentifier(delTxs.get(0)));
            closeAll(watchReceived);
            watchReceived.clear();

            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchReply(UUID.randomUUID(), delSent.idn(), true, null, null));
            flushPendingNormalFrames(session);
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    reqDel, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 7. Watch-originated cmd="fetch-accounts" -> immediate suc=@YES, res=[] reply
            // -----------------------------------------------------------------
            UUID fetchIdn = UUID.randomUUID();
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchSimpleCommand(fetchIdn, WatchAccountSyncCodec.CMD_FETCH_ACCOUNTS, true));
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> fetchReplies = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, fetchReplies.size());
            WatchAccountSyncCodec.DecodedMessage fetchReplyMsg = decodeEventMessage(fetchReplies.get(0));
            assertTrue(fetchReplyMsg.isReply());
            assertEquals(fetchIdn, fetchReplyMsg.sentMessageId());
            assertEquals(Boolean.TRUE, fetchReplyMsg.success());
            assertTrue(fetchReplyMsg.hasResult());
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 8. Watch-originated cmd="prompt" -> RESPOND_PROMPT & second prompt -> CANCEL_PROMPT
            // -----------------------------------------------------------------
            UUID prompt1 = UUID.randomUUID();
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchPrompt(prompt1, WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT));
            assertEquals(WatchAccountSyncCodec.SyncState.PROMPT_PENDING,
                    lastPublishedSyncSnapshot(captured).state());

            UUID respReqId = UUID.randomUUID();
            enqueueSync(outbound, WatchAccountSyncIpcCodec.forPromptResponse(
                    PAIR, epoch, respReqId, BridgeClock.elapsedRealtime() + 60_000L,
                    prompt1, secretPromptCred.getBytes(StandardCharsets.UTF_8)));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> promptRespEvents = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, promptRespEvents.size());
            WatchAccountSyncCodec.DecodedMessage promptRespMsg = decodeEventMessage(promptRespEvents.get(0));
            assertTrue(promptRespMsg.isReply());
            assertEquals(prompt1, promptRespMsg.sentMessageId());
            assertEquals(Boolean.TRUE, promptRespMsg.success());
            assertTrue(promptRespMsg.hasResult());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    respReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            closeAll(watchReceived);
            watchReceived.clear();

            UUID prompt2 = UUID.randomUUID();
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchPrompt(prompt2, WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE));
            UUID cancelReqId = UUID.randomUUID();
            enqueueSync(outbound, WatchAccountSyncIpcCodec.forPromptCancel(
                    PAIR, epoch, cancelReqId, BridgeClock.elapsedRealtime() + 60_000L, prompt2));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> cancelEvents = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, cancelEvents.size());
            WatchAccountSyncCodec.DecodedMessage cancelMsg = decodeEventMessage(cancelEvents.get(0));
            assertTrue(cancelMsg.isReply());
            assertEquals(prompt2, cancelMsg.sentMessageId());
            assertEquals(Boolean.FALSE, cancelMsg.success());
            assertEquals(WatchAccountSyncCodec.AC_ERROR_DOMAIN, cancelMsg.errorDomain());
            assertEquals(Long.valueOf(WatchAccountSyncCodec.AC_ERROR_UNKNOWN), cancelMsg.errorCode());
            closeAll(watchReceived);
            watchReceived.clear();

            // -----------------------------------------------------------------
            // 9. Malformed Watch accountssync COMMAND_DATA frame MUST NOT tear down IDS!
            // -----------------------------------------------------------------
            deliverAccountsSyncDataFromWatch(loop, session, runner, new byte[] {0x01, 0x02, 0x03, 0x04});
            assertTrue("IDS lanes must remain ready after malformed accountssync frame",
                    runner.activeIdsBridge.dataLanesReadyForApplication());

            // -----------------------------------------------------------------
            // 10. Zero-leakage stdout audit
            // -----------------------------------------------------------------
            String allStdout = captured.toString(StandardCharsets.UTF_8);
            for (String secret : new String[] {
                    secretEmail, secretDsid, secretAltDsid, secretPet, secretPlt,
                    secretIdms, secretRawPwd, secretPromptCred, pushedItunesIdentifier,
                    "different.person@icloud.test", "ALT-DIFFERENT-USER",
                    "watch-prompt-pii@icloud.test"}) {
                assertFalse("Sensitive value leaked to stdout: " + secret, allStdout.contains(secret));
            }

            // -----------------------------------------------------------------
            // 11. runner.cleanup() destroys queued accountSync messages and watchAccountSyncSession
            //     WITHOUT dropping unrelated queued application messages!
            // -----------------------------------------------------------------
            ProtocolHost.OutboundAppMessage unrelatedMsg = new ProtocolHost.OutboundAppMessage(
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                    new byte[0],
                    false,
                    null);
            outbound.offer(unrelatedMsg);
            WatchAccountSyncIpcCodec.Request queuedReq = WatchAccountSyncIpcCodec.forPromptCancel(
                    PAIR, epoch, UUID.randomUUID(), BridgeClock.elapsedRealtime() + 60_000L, UUID.randomUUID());
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, 0, null, true, null, null, queuedReq));
            WatchAccountSyncSession prevSync = runner.watchAccountSyncSession;
            runner.cleanup();
            assertNull(runner.watchAccountSyncSession);
            assertTrue(prevSync.isDestroyed());
            assertTrue("cleanup must destroy queued accountSync request", queuedReq.isDestroyed());
            assertEquals("cleanup must preserve unrelated queued outbound messages", 1, outbound.size());
            ProtocolHost.OutboundAppMessage remaining = outbound.poll();
            assertSame("Unrelated outbound message must remain untouched", unrelatedMsg, remaining);
            remaining.destroy();
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            closeAll(watchReceived);
            if (session.activePairingSessionRecord != null) {
                session.activePairingSessionRecord.destroy();
                session.activePairingSessionRecord = null;
            }
            for (PairingSessionRecord rec : trackedRecords) {
                rec.destroy();
            }
            session.cleanup();
        }
    }

    @Test
    public void watchNsNotFound64BitErrorReplyClampsCleanlyAndKeepsIdsSessionHealthy() throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(8);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        String secretEmail = "nsnotfound.owner@icloud.test";
        String secretPet = "PET-NSNOTFOUND-SECRET";

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            UUID reqId = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqId, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    true, null,
                    secretEmail.getBytes(StandardCharsets.UTF_8),
                    "ALT-NSNOTFOUND".getBytes(StandardCharsets.UTF_8),
                    "1122334455".getBytes(StandardCharsets.UTF_8),
                    secretPet.getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> sentEvents = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, sentEvents.size());
            WatchAccountSyncCodec.DecodedMessage sent = decodeEventMessage(sentEvents.get(0));
            closeAll(watchReceived);
            watchReceived.clear();

            // Watch replies with 64-bit NSNotFound (Long.MAX_VALUE) error code over IDS
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchReply(
                            UUID.randomUUID(),
                            sent.idn(),
                            false,
                            "NSCocoaErrorDomain",
                            Long.valueOf(Long.MAX_VALUE)));
            flushPendingNormalFrames(session);

            assertTrue("IDS lanes must remain ready after 64-bit NSError reply",
                    runner.activeIdsBridge.dataLanesReadyForApplication());
            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue("OPERATIONAL_REQUESTS must complete as FAILED",
                    hasStatus(stdout, reqId, BridgeCommandCodec.Stage.FAILED));

            WatchAccountSyncCodec.SyncSnapshot snap = lastPublishedSyncSnapshot(captured);
            assertNotNull("Sanitized BRIDGE_WATCH_ACCOUNT_SYNC_V1 snapshot must be published", snap);
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, snap.state());
            assertEquals("PUSH_ITUNES_STORE", snap.lastOperation());
            assertEquals(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE, snap.lastAccountType());
            assertEquals(WatchAccountSyncCodec.CMD_NEW, snap.lastCommand());
            assertEquals(Boolean.FALSE, snap.lastReplySuccess());
            assertEquals("NSCocoaErrorDomain", snap.lastErrorDomain());
            assertEquals(Long.valueOf(BridgeCodecSupport.MAX_SAFE_JSON_INT), snap.lastErrorCode());
            assertEquals("WATCH_REJECTED", snap.lastErrorReason());
            assertFalse("Secret email leaked", stdout.contains(secretEmail));
            assertFalse("Secret PET leaked", stdout.contains(secretPet));

            // Prove IDS session continues servicing subsequent Watch commands cleanly
            UUID fetchIdn = UUID.randomUUID();
            deliverAccountsSyncDataFromWatch(loop, session, runner,
                    encodeWatchSimpleCommand(fetchIdn, WatchAccountSyncCodec.CMD_FETCH_ACCOUNTS, true));
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> fetchReplies = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals("IDS session must remain active for subsequent Watch commands", 1, fetchReplies.size());
            WatchAccountSyncCodec.DecodedMessage fetchReply = decodeEventMessage(fetchReplies.get(0));
            assertTrue(fetchReply.isReply());
            assertEquals(fetchIdn, fetchReply.sentMessageId());
            assertEquals(Boolean.TRUE, fetchReply.success());
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            closeAll(watchReceived);
            if (session.activePairingSessionRecord != null) {
                session.activePairingSessionRecord.destroy();
                session.activePairingSessionRecord = null;
            }
            for (PairingSessionRecord rec : trackedRecords) {
                rec.destroy();
            }
            session.cleanup();
        }
    }

    // -------------------------------------------------------------------------
    // Fixture & loopback helpers
    // -------------------------------------------------------------------------

    private static void enqueueSync(
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            WatchAccountSyncIpcCodec.Request req) {
        assertTrue(ProtocolHost.offerOutbound(outbound, new ProtocolHost.OutboundAppMessage(
                IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, 0, null, true, null, null, req)));
    }

    private static WatchAccountSyncCodec.DecodedMessage decodeEventMessage(
            IdsModernSessionCoordinator.SessionEvent ev) {
        byte[] payload = ev.payload();
        try {
            return WatchAccountSyncCodec.decodeMessage(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static String extractAccountIdentifier(IdsModernSessionCoordinator.SessionEvent ev) {
        byte[] payload = ev.payload();
        try {
            KeyedArchiverCodec.Archive arch = KeyedArchiverCodec.decodeArchive(payload);
            try {
                KeyedArchiverCodec.DecodeBudget b = new KeyedArchiverCodec.DecodeBudget();
                Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(
                        arch.objects(), arch.topReference(), "r", b);
                Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(
                        arch.objects(), root.get("pld"), "p", b);
                Map<String, Object> acc = KeyedArchiverCodec.requireObjectDictionary(
                        arch.objects(), pld.get("acc"), "acc");
                return KeyedArchiverCodec.requireStringObject(
                        arch.objects(), acc.get("identifier"), "identifier", b);
            } finally {
                arch.wipeByteArrays();
            }
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static byte[] encodeWatchReply(
            UUID replyIdn, UUID sid, boolean success, String errorDomain, Long errorCode) {
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("sid", b.add(sid.toString().toUpperCase(Locale.ROOT)));
            pld.put("suc", b.add(Boolean.valueOf(success)));
            if (!success && errorDomain != null && errorCode != null) {
                pld.put("err", b.addError(errorDomain, errorCode.longValue(), null));
            }
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(replyIdn.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.FALSE));
            root.put("irp", b.add(Boolean.TRUE));
            root.put("pld", pldUid);
            return b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }
    }

    private static byte[] encodeWatchPrompt(UUID idn, String accountType) {
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid typeUid = b.reserve();
            LinkedHashMap<String, Object> typeMap = new LinkedHashMap<>();
            typeMap.put("$class", b.addClass("ACAccountType", List.of("ACAccountType", "NSObject")));
            typeMap.put("identifier", b.add(accountType));
            b.set(typeUid, typeMap);

            AppleBinaryPropertyList.Uid accUid = b.reserve();
            LinkedHashMap<String, Object> accMap = new LinkedHashMap<>();
            accMap.put("$class", b.addClass("ACAccount", List.of("ACAccount", "NSObject")));
            accMap.put("accountType", typeUid);
            accMap.put("username", b.add("watch-prompt-pii@icloud.test"));
            b.set(accUid, accMap);

            LinkedHashMap<String, Object> opt = new LinkedHashMap<>();
            opt.put(WatchAccountSyncCodec.OPT_PROXIED_DEVICE_DATA, b.add(new byte[] {1, 2, 3}));
            AppleBinaryPropertyList.Uid optUid = b.addObjectDictionary(opt, false);

            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("cmd", b.add(WatchAccountSyncCodec.CMD_PROMPT));
            pld.put("acc", accUid);
            pld.put("opt", optUid);
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);

            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(idn.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.TRUE));
            root.put("irp", b.add(Boolean.FALSE));
            root.put("pld", pldUid);
            return b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }
    }

    private static byte[] encodeWatchSimpleCommand(UUID idn, String cmd, boolean needsReply) {
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("cmd", b.add(cmd));
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("idn", b.add(idn.toString().toUpperCase(Locale.ROOT)));
            root.put("nrp", b.add(Boolean.valueOf(needsReply)));
            root.put("irp", b.add(Boolean.FALSE));
            root.put("pld", pldUid);
            return b.finishBounded(b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
        }
    }

    private static byte[] encodeSingleAccountNssResponse(
            String identifier, String email, String dsid, String altDsid, String type) {
        ByteArrayOutputStream resp = new ByteArrayOutputStream();
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        writeFieldString(acc, 1, identifier);
        writeFieldString(acc, 2, email);
        writeFieldString(acc, 3, dsid);
        writeFieldVarint(acc, 4, 1L);
        writeFieldString(acc, 5, altDsid);
        writeFieldString(acc, 6, type);
        writeFieldVarint(acc, 7, 1L);
        writeFieldVarint(acc, 8, 0L);
        writeFieldBytes(resp, 1, acc.toByteArray());
        return resp.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static void writeFieldVarint(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeFieldBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeFieldString(ByteArrayOutputStream out, int field, String value) {
        writeFieldBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void deliverAccountsSyncDataFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] archivePayload) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        try (IdsModernSessionCoordinator.Output coordOut =
                     watchIds.sendApplicationData(IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE, archivePayload)) {
            deliverCoordinatorOutputToPhone(loop, session, runner, coordOut, "TEST WATCH ACCOUNTS_SYNC RX");
        }
    }

    @Test
    public void watchFailureReplyLogsAndPublishesSanitizedUnderlyingErrorChainWithoutPii() throws Exception {
        LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        String secretPii = "victim.secret.email@icloud.test";

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            UUID reqId = UUID.randomUUID();
            enqueueSync(outbound, new WatchAccountSyncIpcCodec.Request(
                    PAIR, epoch, reqId, BridgeClock.elapsedRealtime() + 60_000L,
                    WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    true, null,
                    secretPii.getBytes(StandardCharsets.UTF_8),
                    "ALT-ERR-CHAIN".getBytes(StandardCharsets.UTF_8),
                    "987654321".getBytes(StandardCharsets.UTF_8),
                    "PET-SECRET-CHAIN".getBytes(StandardCharsets.UTF_8),
                    null, null, null, null, null));
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> txs = findWatchDataEvents(
                    watchReceived, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE);
            assertEquals(1, txs.size());
            WatchAccountSyncCodec.DecodedMessage sent = decodeEventMessage(txs.get(0));
            closeAll(watchReceived);
            watchReceived.clear();

            // Build Watch failure reply containing nested NSUnderlyingError + PII NSLocalizedDescription
            byte[] replyArchive;
            try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
                AppleBinaryPropertyList.Uid innerErr = b.addError(
                        "AMSErrorDomain", 100L,
                        Map.of("NSLocalizedDescription", "Failed for " + secretPii));
                AppleBinaryPropertyList.Uid outerErr = b.addError(
                        "AKAuthenticationError", -7022L,
                        Map.of("NSUnderlyingError", innerErr,
                                "NSLocalizedDescription", "Outer PII " + secretPii));
                LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
                pld.put("sid", b.add(sent.idn().toString().toUpperCase(Locale.ROOT)));
                pld.put("suc", b.add(Boolean.FALSE));
                pld.put("err", outerErr);
                AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
                LinkedHashMap<String, Object> root = new LinkedHashMap<>();
                root.put("idn", b.add(UUID.randomUUID().toString().toUpperCase(Locale.ROOT)));
                root.put("nrp", b.add(Boolean.FALSE));
                root.put("irp", b.add(Boolean.TRUE));
                root.put("pld", pldUid);
                replyArchive = b.finishBounded(
                        b.addObjectDictionary(root, true), WatchAccountSyncCodec.MAX_ARCHIVE_BYTES);
            }

            deliverAccountsSyncDataFromWatch(loop, session, runner, replyArchive);
            flushPendingNormalFrames(session);

            WatchAccountSyncCodec.SyncSnapshot snap = lastPublishedSyncSnapshot(captured);
            assertNotNull(snap);
            assertEquals(WatchAccountSyncCodec.SyncState.FAILED, snap.state());
            assertEquals("AKAuthenticationError", snap.lastErrorDomain());
            assertEquals(Long.valueOf(-7022L), snap.lastErrorCode());
            assertEquals("AMSErrorDomain:100", snap.lastErrorChain());

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected sanitized WATCH ACCOUNT SYNC REPLY RX log with underlying chain",
                    stdout.contains("WATCH ACCOUNT SYNC REPLY RX: matched=true success=false"
                            + " domain=AKAuthenticationError code=-7022 underlying=AMSErrorDomain:100;"
                            + " values logged=false."));
            assertFalse("PII must never leak onto stdout", stdout.contains(secretPii));
            assertFalse("PET secret must never leak onto stdout", stdout.contains("PET-SECRET-CHAIN"));
        } finally {
            ProtocolHost.resetSessionControls();
            System.setOut(savedOut);
            closeAll(watchReceived);
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            ProtocolHost.OutboundAppMessage rem;
            while ((rem = outbound.poll()) != null) rem.destroy();
        }
    }

    private static void deliverNssProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            int protobufType,
            byte[] payload,
            String responseToUuid) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        IdsModernSessionCoordinator.MessageMetadata meta =
                watchIds.applicationMessages.nextResponseToIdentifier(responseToUuid);
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.appSender.sendApplicationProtobuf(
                NanoSystemSettingsDiagnostics.TOPIC, meta, protobufType, true, payload)) {
            deliverCoordinatorOutputToPhone(loop, session, runner, coordOut, "TEST WATCH NSS RX");
        }
    }

    private static void deliverCoordinatorOutputToPhone(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            IdsModernSessionCoordinator.Output coordOut,
            String label) throws Exception {
        for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
            byte[] ipv6 = pkt.clearIpv6Packet();
            byte[] ertmFrame = null;
            try {
                ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                if (ertmFrame != null) {
                    NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                    runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, label);
                }
            } finally {
                Arrays.fill(ipv6, (byte) 0);
                if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> findWatchDataEvents(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic) {
        List<IdsModernSessionCoordinator.SessionEvent> matched = new ArrayList<>();
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED && topic.equals(ev.topic)) {
                matched.add(ev);
            }
        }
        return matched;
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> findWatchProtobufEvents(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic, int pbType) {
        List<IdsModernSessionCoordinator.SessionEvent> matched = new ArrayList<>();
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                    && topic.equals(ev.topic)
                    && ev.protobufType == pbType) {
                matched.add(ev);
            }
        }
        return matched;
    }

    private static WatchAccountSyncCodec.SyncSnapshot lastPublishedSyncSnapshot(ByteArrayOutputStream captured) {
        WatchAccountSyncCodec.SyncSnapshot latest = null;
        for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
            if (line.startsWith(WatchAccountSyncCodec.BRIDGE_PREFIX)) {
                latest = WatchAccountSyncCodec.decodeJson(
                        line.substring(WatchAccountSyncCodec.BRIDGE_PREFIX.length()));
            }
        }
        return latest;
    }

    private static boolean hasStatus(String stdout, UUID requestId, BridgeCommandCodec.Stage expected) {
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] frame = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                BridgeCommandCodec.Status status = BridgeCommandCodec.decodeStatus(frame);
                if (requestId.equals(status.id()) && expected == status.stage()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void closeAll(List<IdsModernSessionCoordinator.SessionEvent> events) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            ev.close();
        }
    }

    private static HalTransportSession newSession(
            FakeBluetoothController hci,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            String operationalPairingId) {
        return new HalTransportSession(
                hci,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                outbound,
                false,
                operationalPairingId);
    }

    private static FakeBluetoothController.PeerHandler forwardPhoneAclToWatch(
            HalTransportSession session,
            FullLoopback loop,
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents) {
        return new FakeBluetoothController.PeerHandler() {
            @Override
            public void onAclFromCompanion(FakeBluetoothController controller, int handle, int cid, byte[] payload) {
                session.aclCredits.complete(handle, 1);
                record Frame(boolean toWatch, byte[] bytes) {}
                ArrayDeque<Frame> queue = new ArrayDeque<>();
                queue.addLast(new Frame(true, payload.clone()));
                int steps = 0;
                while (!queue.isEmpty()) {
                    if (++steps > 200) throw new AssertionError("ERTM ACK pump did not converge");
                    Frame frame = queue.removeFirst();
                    NormalLinkIdsSessionBridge receiver = frame.toWatch ? loop.watchBridge : loop.phoneBridge;
                    try (NormalLinkIdsSessionBridge.Output out = receiver.acceptErtmFrame(frame.bytes)) {
                        if (frame.toWatch) {
                            for (IdsModernSessionCoordinator.SessionEvent ev : out.idsEvents()) {
                                if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                                        || ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED) {
                                    watchEvents.add(ev.copy());
                                }
                            }
                        }
                        for (byte[] next : out.ertmFrames()) {
                            queue.addLast(new Frame(!frame.toWatch, next.clone()));
                        }
                    } finally {
                        Arrays.fill(frame.bytes, (byte) 0);
                    }
                }
            }
        };
    }

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId,
            List<PairingSessionRecord> track) {
        SecureRandom random = new SecureRandom();
        byte[] generation = ByteBuffer.allocate(16)
                .putLong(pairId.getMostSignificantBits())
                .putLong(pairId.getLeastSignificantBits())
                .array();
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, new byte[] {1, 2, 3, 4, 5, 6},
                1, new byte[] {6, 5, 4, 3, 2, 1},
                0, new byte[] {1, 2, 3, 4, 5, 6},
                new byte[16], new byte[16], new byte[16], 16);
        BleSecureConnectionsCrypto.LocalOobMaterial localOob = null;
        AppleNetworkRelayPairingMaterial localMaterial = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        BleSecureConnectionsCrypto.LocalOobMaterial peerOob = null;
        AppleNetworkRelayPairingMaterial peerMaterial = null;
        AppleNetworkRelayInnerAddresses peerAddresses = null;
        ApplePairingNotifyPayloads.LocalBatch peerSource = null;
        List<ApplePairingNotifyPayloads.PrivateNotify> peerNotifies = List.of();
        ApplePairingNotifyPayloads.PeerBatch peer = null;
        try {
            localOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            localMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            peerMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            peerAddresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerSource = ApplePairingNotifyPayloads.createLocalBatch(
                    peerOob, peerMaterial, peerAddresses,
                    "Apple Watch Ultra", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID);
            List<ApplePairingNotifyPayloads.PrivateNotify> all = peerSource.notifies();
            peerNotifies = new ArrayList<>(all.subList(0, 10));
            for (int i = 10; i < all.size(); i++) {
                all.get(i).destroy();
            }
            peer = ApplePairingNotifyPayloads.parsePeerBatch(peerNotifies);

            PairingSessionRecord current = PairingSessionRecord.createPreSmp(
                    generation,
                    new byte[] {0, 1, 2, 3},
                    localOob,
                    localMaterial,
                    addresses,
                    peer,
                    "Watch7,5",
                    "n218ap",
                    CB_UUID,
                    NR_UUID,
                    IdsRuntimeTestPair.LOCAL_IDS_UUID);
            track.add(current);
            current = current.withBluetoothBond(bond);
            track.add(current);
            current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            track.add(current);
            current = current.withClassDEstablished(null);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED);
            track.add(current);
            current = current.markIdsAuthenticationAccepted();
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED);
            track.add(current);
            current = current.prepareIsPairedCommit(true);
            track.add(current);
            current = current.confirmIsPairedCommit(true);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
            track.add(current);
            return current;
        } finally {
            if (peer != null) peer.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : peerNotifies) notify.destroy();
            if (peerSource != null) peerSource.destroy();
            if (peerAddresses != null) peerAddresses.destroy();
            if (peerMaterial != null) peerMaterial.destroy();
            if (peerOob != null) peerOob.destroy();
            if (addresses != null) addresses.destroy();
            if (localMaterial != null) localMaterial.destroy();
            if (localOob != null) localOob.destroy();
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static final class FullLoopback implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final NormalLinkIdsSessionBridge watchBridge;
        final NormalLinkPipeSession watchPipe;

        private FullLoopback(
                NormalLinkIdsSessionBridge phoneBridge,
                NormalLinkIdsSessionBridge watchBridge,
                NormalLinkPipeSession watchPipe) {
            this.phoneBridge = phoneBridge;
            this.watchBridge = watchBridge;
            this.watchPipe = watchPipe;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchBridge.close();
        }

        static FullLoopback create() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
            byte[] localD = addresses.initiatorClassD();
            byte[] remoteD = addresses.responderClassD();
            byte[] localC = addresses.initiatorClassC();
            byte[] remoteC = addresses.responderClassC();
            AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial peerMat = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] localSnapshot = localMat.privateSnapshot();
            byte[] peerSnapshot = peerMat.privateSnapshot();
            byte[] localIdentity = localMat.identityPayload();
            byte[] localClassDPub = localMat.classDPublicKeysPayload();
            byte[] localClassCPub = localMat.classCPublicKeysPayload();
            byte[] peerIdentity = peerMat.identityPayload();
            byte[] peerClassDPub = peerMat.classDPublicKeysPayload();
            byte[] peerClassCPub = peerMat.classCPublicKeysPayload();
            byte[] localUuid = IdsRuntimeTestPair.sequence(40, 16);
            byte[] remoteUuid = IdsRuntimeTestPair.sequence(60, 16);
            byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
            byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
            OrdinaryIkeAuth.PeerMaterial peerForInit =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassDPub, peerClassCPub);
            OrdinaryIkeAuth.PeerMaterial peerForResp =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(localIdentity, localClassDPub, localClassCPub);
            NormalLinkIdsSessionBridge phone = null;
            NormalLinkIdsSessionBridge watch = null;
            try {
                OrdinaryIkeAuth.ResponderProfile initProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, localPrelude, "iPhone", "23C54", IdsRuntimeTestPair.LOCAL_IDS_UUID, 1, true, true);
                OrdinaryIkeAuth.ResponderProfile respProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, remotePrelude, "Apple Watch", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID, 1, true, true);

                OrdinaryClassDSession classDInit = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classDResp = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                OrdinaryClassDSession classCInit = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classCResp = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                NormalLinkPipeSession phonePipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x40, 0x41, false),
                        NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        localPrelude, remotePrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDInit, classCInit);
                NormalLinkPipeSession watchPipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x41, 0x40, false),
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        remotePrelude, localPrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDResp, classCResp);

                pumpPipes(phonePipe, watchPipe);
                assertEquals(NormalLinkPipeSession.Phase.READY, phonePipe.phase());
                assertEquals(NormalLinkPipeSession.Phase.READY, watchPipe.phase());

                IdsModernSessionCoordinator phoneIds = new IdsModernSessionCoordinator(
                        random, 100L, localD, remoteD, localC, remoteC, IdsRuntimeTestPair.LOCAL_IDS_UUID, true);
                IdsModernSessionCoordinator watchIds = new IdsModernSessionCoordinator(
                        random, 300L, remoteD, localD, remoteC, localC, IdsRuntimeTestPair.PEER_IDS_UUID, true);
                phoneIds.useProfile(CompanionProtocolProfile.IOS_26_6);
                watchIds.useProfile(CompanionProtocolProfile.IOS_26_6);

                phone = new NormalLinkIdsSessionBridge(phonePipe, phoneIds);
                watch = new NormalLinkIdsSessionBridge(watchPipe, watchIds);

                pumpErtm(phone, watch, phone.startControl());
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                assertTrue(phoneIds.dataLanesReadyForApplication());

                FullLoopback result = new FullLoopback(phone, watch, watchPipe);
                phone = null;
                watch = null;
                return result;
            } finally {
                if (phone != null) phone.close();
                if (watch != null) watch.close();
                addresses.destroy();
                peerForInit.destroy();
                peerForResp.destroy();
                localMat.destroy();
                peerMat.destroy();
                Arrays.fill(localD, (byte) 0);
                Arrays.fill(remoteD, (byte) 0);
                Arrays.fill(localC, (byte) 0);
                Arrays.fill(remoteC, (byte) 0);
                Arrays.fill(localSnapshot, (byte) 0);
                Arrays.fill(peerSnapshot, (byte) 0);
            }
        }

        private static void pumpPipes(NormalLinkPipeSession phonePipe, NormalLinkPipeSession watchPipe) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            queue.addLast(new Frame(true, phonePipe.start()));
            queue.addLast(new Frame(false, watchPipe.start()));
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 200) throw new AssertionError("Normal-link pipes did not reach NORMAL");
                Frame f = queue.removeFirst();
                NormalLinkPipeSession receiver = f.toWatch ? watchPipe : phonePipe;
                try (NormalLinkPipeSession.InboundResult res = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : res.immediateErtmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }

        private static void pumpErtm(
                NormalLinkIdsSessionBridge phone,
                NormalLinkIdsSessionBridge watch,
                NormalLinkIdsSessionBridge.Output initial) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            try (initial) {
                for (byte[] f : initial.ertmFrames()) queue.addLast(new Frame(true, f.clone()));
            }
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 500) throw new AssertionError("ERTM IDS loopback did not converge");
                Frame f = queue.removeFirst();
                NormalLinkIdsSessionBridge receiver = f.toWatch ? watch : phone;
                try (NormalLinkIdsSessionBridge.Output reply = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : reply.ertmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }
    }
}
