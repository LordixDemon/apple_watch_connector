package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Protocol-runtime integration tests for Phase A5:
 * <ul>
 *   <li>{@link IdsApplicationRoute} routing for {@code passbook.general} ({@code Default-C}, 200)
 *       and {@code passbook.provisioning} ({@code Urgent-C}, 300).</li>
 *   <li>{@link OperationalRequestTracker#completeWalletRequest} and {@link HalCommandReader}
 *       60-second Wallet command timeouts.</li>
 *   <li>Full IDS loopback: staged {@code .pkpass} consume &amp; delete, Type 43 -> Type 44 -> Type 40
 *       -> Type 41 completion, Type 109 passcode query/response auto-completion, passive
 *       {@link NativePairedUnlockStatus} Type 4 observation without disrupting existing forwarding,
 *       and non-fatal {@code WALLET_LANE_UNAVAILABLE} handling.</li>
 * </ul>
 */
public final class WatchWalletProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";

    @Test
    public void applicationRoutesTrackerAndDesktopCommandReaderEnforcePhaseA5Contract() {
        IdsApplicationRoute general = IdsApplicationRoute.forTopic(IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, general.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, general.idsPriority);
        assertEquals("UTunDelivery-Default-Default-C", general.utunConnectionName);

        IdsApplicationRoute provisioning =
                IdsApplicationRoute.forTopic(IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, provisioning.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, provisioning.idsPriority);
        assertEquals("UTunDelivery-Default-Urgent-C", provisioning.utunConnectionName);

        // OperationalRequestTracker.completeWalletRequest transitions PASSBOOK_GENERAL_SERVICE cleanly.
        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(16, statuses::add);
        UUID epoch = tracker.newEpoch();
        UUID reqOk = UUID.randomUUID();
        UUID reqFail = UUID.randomUUID();
        BridgeCommandCodec.Request r1 = new BridgeCommandCodec.Request(reqOk, epoch, 100_000L, WatchWalletSyncCodec.COMMAND_SYNC);
        BridgeCommandCodec.Request r2 = new BridgeCommandCodec.Request(reqFail, epoch, 100_000L, WatchWalletSyncCodec.COMMAND_SYNC);
        assertTrue(tracker.accept(r1, 50_000L, () -> true));
        tracker.idsQueued(r1, IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE, "msg-uuid-1", -1);
        tracker.completeWalletRequest(reqOk, epoch, true, 51_000L);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(statuses.size() - 1).stage());

        assertTrue(tracker.accept(r2, 50_000L, () -> true));
        tracker.idsQueued(r2, IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE, "msg-uuid-2", -1);
        tracker.completeWalletRequest(reqFail, epoch, false, 51_000L);
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(statuses.size() - 1).stage());

        // Desktop command reader accepts Wallet & Readiness commands with 60s timeout for Wallet ops.
        UUID hostEpoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        try {
            long before = BridgeClock.elapsedRealtime();
            UUID reqSync = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + hostEpoch + ":" + reqSync + ":" + WatchWalletSyncCodec.COMMAND_SYNC, queue));
            ProtocolHost.OutboundAppMessage mSync = queue.remove();
            assertEquals(IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE, mSync.topic);
            assertFalse(mSync.dataFrame);
            assertTrue(mSync.request.deadlineMs() - before >= 55_000L);

            UUID reqAdd = UUID.randomUUID();
            String token = "11111111-2222-4333-8444-aaaaaaaaaaaa";
            String sha = "b".repeat(64);
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + hostEpoch + ":" + reqAdd + ":" + WatchWalletSyncCodec.addCommand(token, sha),
                    queue));
            ProtocolHost.OutboundAppMessage mAdd = queue.remove();
            assertEquals(IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE, mAdd.topic);
            assertTrue(mAdd.request.deadlineMs() - before >= 55_000L);

            UUID reqReadiness = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + hostEpoch + ":" + reqReadiness + ":" + WatchWalletSyncCodec.COMMAND_READINESS_REFRESH,
                    queue));
            ProtocolHost.OutboundAppMessage mReady = queue.remove();
            assertEquals(IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE, mReady.topic);
            assertEquals(WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE, mReady.protobufType);
            assertFalse(mReady.dataFrame);
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void fullIdsLoopbackStagedPkpassPasscodeReadinessAndPassiveUnlockObservation() throws Exception {
        Path tmpFiles = Files.createTempDirectory("watch-wallet-rt-");
        String oldFilesProp = System.getProperty("watch.files");
        System.setProperty("watch.files", tmpFiles.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        String secretSerial = "RUNTIME-SERIAL-SECRET-777";
        String secretAuth = "RUNTIME-AUTH-SECRET-888";

        try (FullLoopback loop = FullLoopback.create(true)) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Stage .pkpass in <files>/wallet-pass-staging/<token>.pkpass
            byte[] pkpassBytes = buildMinimalPkpass("pass.com.runtime.test", secretSerial, secretAuth);
            String sha256 = DurableFileIo.computeBytesSha256Hex(pkpassBytes);
            String token = "11111111-2222-4333-8444-bbbbbbbbbbbb";
            Path stagingDir = tmpFiles.resolve(ModernIdsWalletBridge.WALLET_STAGING_DIR_NAME);
            DurableFileIo.createPrivateDirectory(stagingDir);
            Path stagedFile = stagingDir.resolve(token + ".pkpass");
            Files.write(stagedFile, pkpassBytes);

            UUID addReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(addReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L,
                            WatchWalletSyncCodec.addCommand(token, sha256)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            // Staged file MUST be consumed & deleted immediately!
            assertFalse("Staged .pkpass must be deleted after consumption", Files.exists(stagedFile));

            // Concurrent failed WATCH_WALLET_ADD (missing staged file) while first transfer is in-flight
            // must fail ONLY the second request without clobbering the active transfer snapshot!
            WatchWalletSyncCodec.WalletSnapshot inFlightBefore =
                    lastPublishedWalletSnapshot(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(inFlightBefore);
            assertEquals(WatchWalletSyncCodec.SyncPhase.RECONCILING, inFlightBefore.syncPhase());
            UUID missingAddReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(missingAddReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L,
                            WatchWalletSyncCodec.addCommand("22222222-3333-4444-8555-cccccccccccc", "a".repeat(64))),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            String stdoutAfterMissing = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Missing staged add must fail its own request",
                    hasStatus(stdoutAfterMissing, missingAddReqId, BridgeCommandCodec.Stage.FAILED));
            assertEquals("External failure must not clobber active transfer snapshot",
                    inFlightBefore, lastPublishedWalletSnapshot(stdoutAfterMissing));

            // Watch should have received Type 43 (one-way, isResponse=false, expectsPeerResponse=false) on Default-C.
            List<IdsModernSessionCoordinator.SessionEvent> t43List = findWatchEvents(
                    watchReceived, IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                    IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE);
            assertEquals(1, t43List.size());
            assertFalse(t43List.get(0).response);
            assertEquals(0, t43List.get(0).flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);

            // Watch replies with empty 0-byte Type 44 -> triggers queued Type 40 Add immediately!
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED,
                    false, new byte[0], null);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> t40List = findWatchEvents(
                    watchReceived, IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                    IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE);
            assertEquals(1, t40List.size());
            UUID sentChangeUuid;
            byte[] t40Payload = t40List.get(0).payload();
            try (WatchWalletSyncCodec.PassSyncStateChange dec40 =
                         WatchWalletSyncCodec.decodePassSyncStateChange(t40Payload)) {
                sentChangeUuid = dec40.changeUuid;
                assertEquals(WatchWalletSyncCodec.CHANGE_TYPE_ADD, dec40.changeType);
                assertArrayEquals(pkpassBytes, dec40.passData());
            } finally {
                Arrays.fill(t40Payload, (byte) 0);
            }

            // Watch replies with Type 41 (changeAccepted=true) -> completes addReqId & emits BRIDGE_WATCH_WALLET_V1!
            byte[] t41Bytes = WatchWalletSyncCodec.encodePassSyncStateChangeProcessed(
                    new WatchWalletSyncCodec.PassSyncStateChangeProcessed(sentChangeUuid, true, false));
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                    WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED,
                    false, t41Bytes, null);

            String stdoutAfterWallet = captured.toString(StandardCharsets.UTF_8);
            WatchWalletSyncCodec.WalletSnapshot walletSnap = lastPublishedWalletSnapshot(stdoutAfterWallet);
            assertNotNull("Expected BRIDGE_WATCH_WALLET_V1 on stdout", walletSnap);
            assertEquals(WatchWalletSyncCodec.SyncPhase.SYNCED, walletSnap.syncPhase());
            assertTrue(walletSnap.reconciled());
            assertEquals(1, walletSnap.passCount());
            assertEquals("Runtime Air", walletSnap.passes().get(0).organizationName());
            assertTrue(hasStatus(stdoutAfterWallet, addReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertFalse("Serial number must never appear in stdout/logs", stdoutAfterWallet.contains(secretSerial));
            assertFalse("Auth token must never appear in stdout/logs", stdoutAfterWallet.contains(secretAuth));

            // 2. WATCH_READINESS_REFRESH -> sends Type 109 on PASSBOOK_PROVISIONING_SERVICE (expectsPeerResponse=true, 0 bytes)
            UUID readyReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(readyReqId, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L,
                            WatchWalletSyncCodec.COMMAND_READINESS_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> t109Reqs = findWatchEvents(
                    watchReceived, IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                    IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE,
                    WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE);
            assertEquals(1, t109Reqs.size());
            assertFalse(t109Reqs.get(0).response);
            assertNotEquals(0, t109Reqs.get(0).flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
            assertEquals(0, t109Reqs.get(0).payloadLength());

            byte[] t109Resp = WatchWalletSyncCodec.encodeRemotePasscodeStateResponse(
                    new WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse(true, false, false));
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE,
                    WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE,
                    true, t109Resp, t109Reqs.get(0).messageUuid);

            String stdoutAfterReadiness = captured.toString(StandardCharsets.UTF_8);
            WatchWalletSyncCodec.ReadinessSnapshot readySnap = lastPublishedReadinessSnapshot(stdoutAfterReadiness);
            assertNotNull("Expected BRIDGE_WATCH_READINESS_V1 on stdout", readySnap);
            assertTrue(readySnap.passcodeKnown());
            assertEquals(Boolean.TRUE, readySnap.hasPasscodeSet());
            assertEquals(Boolean.FALSE, readySnap.isPasscodeLocked());
            assertEquals(WatchWalletSyncCodec.PASSCODE_SOURCE_PASSBOOK_PROVISIONING, readySnap.passcodeSource());
            assertTrue("Type 109 response must auto-complete via ModernIdsOutputProcessor",
                    hasStatus(stdoutAfterReadiness, readyReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // 3. Passive NativePairedUnlockStatus T=4 observation updates unlockWithPhoneEnabled
            //    AND STILL forwards BridgeApplicationEventCodec so Android WatchUnlockStatusRead gets it!
            session.watchUnlock.encryptionStarted(session.connectionHandle);
            byte[] unlockStatusResp = new byte[] {8, 1, 16, 1, 24, 1}; // version=1, unlockWithPhone=true, passcode=true
            deliverProtobufFromWatch(loop, session, runner,
                    NativePairedUnlockStatus.TOPIC,
                    NativePairedUnlockStatus.RESPONSE,
                    true, unlockStatusResp, null);

            String stdoutAfterUnlock = captured.toString(StandardCharsets.UTF_8);
            WatchWalletSyncCodec.ReadinessSnapshot readyAfterUnlock = lastPublishedReadinessSnapshot(stdoutAfterUnlock);
            assertNotNull(readyAfterUnlock);
            assertEquals(Boolean.TRUE, readyAfterUnlock.unlockWithPhoneEnabled());
            assertTrue("NativePairedUnlockStatus must still be forwarded as BridgeApplicationEventCodec",
                    hasApplicationEvent(stdoutAfterUnlock, NativePairedUnlockStatus.TOPIC,
                            NativePairedUnlockStatus.RESPONSE, true));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            closeAll(watchReceived);
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            if (oldFilesProp == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", oldFilesProp);
            }
            DurableFileIo.deleteTreeWindowsSafe(tmpFiles);
        }
    }

    @Test
    public void walletLaneUnavailableFailsOnlyWalletRequestWithoutPoisoningIdsSession() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        // Create loopback WITHOUT directMessagingSupported and WITHOUT Default-C joined!
        try (FullLoopback loop = FullLoopback.create(false)) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            UUID syncReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(syncReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchWalletSyncCodec.COMMAND_SYNC),
                    outbound);
            runner.drainOutboundAppMessages(0x41);

            String out = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Failed wallet request must emit FAILED status",
                    hasStatus(out, syncReqId, BridgeCommandCodec.Stage.FAILED));
            WatchWalletSyncCodec.WalletSnapshot snap = lastPublishedWalletSnapshot(out);
            assertNotNull(snap);
            assertEquals("WALLET_LANE_UNAVAILABLE", snap.lastErrorCode());
            assertEquals(WatchWalletSyncCodec.SyncPhase.ERROR, snap.syncPhase());
            // IDS bridge must still be alive & unpoisoned (can still inspect snapshot and send on Class-D)!
            assertTrue("IDS bridge control must remain alive & unpoisoned after WALLET_LANE_UNAVAILABLE",
                    loop.phoneBridge.ids().snapshot().controlAccepted);
            assertEquals(1, loop.phoneBridge.ids().snapshot().joinedDataCount);
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            for (PairingSessionRecord r : trackedRecords) r.destroy();
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static byte[] buildMinimalPkpass(String passTypeId, String serial, String authToken) throws Exception {
        String passJson = "{\"formatVersion\":1,\"passTypeIdentifier\":\"" + passTypeId
                + "\",\"serialNumber\":\"" + serial
                + "\",\"organizationName\":\"Runtime Air\",\"description\":\"Flight Pass\","
                + "\"authenticationToken\":\"" + authToken + "\",\"boardingPass\":{}}";
        byte[] passBytes = passJson.getBytes(StandardCharsets.UTF_8);
        String passSha1 = DurableFileIo.toLowerHex(MessageDigest.getInstance("SHA-1").digest(passBytes));
        byte[] manifestBytes = ("{\"pass.json\":\"" + passSha1 + "\"}").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("pass.json"));
            zos.write(passBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifestBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("signature"));
            zos.write(new byte[] {1, 2, 3, 4});
            zos.closeEntry();
        }
        return out.toByteArray();
    }

    private static HalTransportSession newSession(
            FakeBluetoothController hci,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            String operationalPairingId) {
        return new HalTransportSession(
                hci,
                new AtomicBoolean(false),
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
            List<IdsModernSessionCoordinator.SessionEvent> watchReceived) {
        return new FakeBluetoothController.PeerHandler() {
            @Override
            public void onAclFromCompanion(
                    FakeBluetoothController controller, int handle, int cid, byte[] payload) {
                session.aclCredits.complete(handle, 1);
                if (cid != 0x41) return;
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
                                    watchReceived.add(ev.copy());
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

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static void deliverProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String topic,
            int protobufType,
            boolean response,
            byte[] payload,
            String responseToUuid) throws Exception {
        IdsModernSessionCoordinator.MessageMetadata meta = response
                ? loop.watchBridge.ids().applicationMessages.nextResponseToIdentifier(
                        responseToUuid != null ? responseToUuid : UUID.randomUUID().toString())
                : loop.watchBridge.ids().applicationMessages.nextOneWayRequestingAppAck();
        IdsModernSessionCoordinator.Output watchSent =
                loop.watchBridge.ids().appSender.sendApplicationProtobuf(topic, meta, protobufType, response, payload);
        List<byte[]> ertmFrames = new ArrayList<>();
        try (watchSent) {
            for (IdsModernSessionCoordinator.RoutedPacket ipv6 : watchSent.packets()) {
                byte[] frame = loop.watchPipe.sendIpv6(ipv6.dataClass, ipv6.clearIpv6Packet());
                if (frame != null) ertmFrames.add(frame);
            }
        }
        for (byte[] frame : ertmFrames) {
            NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(frame);
            runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "WATCH WALLET RX");
        }
        flushPendingNormalFrames(session);
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> findWatchEvents(
            List<IdsModernSessionCoordinator.SessionEvent> all,
            IdsModernSessionCoordinator.EventType type,
            String topic,
            int protobufType) {
        List<IdsModernSessionCoordinator.SessionEvent> matches = new ArrayList<>();
        for (IdsModernSessionCoordinator.SessionEvent ev : all) {
            if (ev.type == type && topic.equals(ev.topic)
                    && (protobufType < 0 || ev.protobufType == protobufType)) {
                matches.add(ev);
            }
        }
        return matches;
    }

    private static WatchWalletSyncCodec.WalletSnapshot lastPublishedWalletSnapshot(String stdout) {
        WatchWalletSyncCodec.WalletSnapshot last = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX)) {
                last = WatchWalletSyncCodec.decodeWalletJson(
                        line.substring(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX.length()));
            }
        }
        return last;
    }

    private static WatchWalletSyncCodec.ReadinessSnapshot lastPublishedReadinessSnapshot(String stdout) {
        WatchWalletSyncCodec.ReadinessSnapshot last = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX)) {
                last = WatchWalletSyncCodec.decodeLiveReadinessJson(
                        line.substring(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX.length()));
            }
        }
        return last;
    }

    private static boolean hasStatus(String stdout, UUID reqId, BridgeCommandCodec.Stage stage) {
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] raw = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                BridgeCommandCodec.Status st = BridgeCommandCodec.decodeStatus(raw);
                if (reqId.equals(st.id()) && st.stage() == stage) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasApplicationEvent(String stdout, String topic, int type, boolean response) {
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
                byte[] raw = BridgeBase64.decode(
                        line.substring(BridgeApplicationEventCodec.PREFIX.length()), BridgeBase64.NO_WRAP);
                try (BridgeApplicationEventCodec.Event ev = BridgeApplicationEventCodec.decode(raw)) {
                    if (topic.equals(ev.topic) && ev.protobufType == type && ev.response == response) {
                        return true;
                    }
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

        static FullLoopback create(boolean joinDefaultC) {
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

                IdsModernSessionCoordinator phoneIds = new IdsModernSessionCoordinator(
                        random, 100L, localD, remoteD, localC, remoteC, IdsRuntimeTestPair.LOCAL_IDS_UUID, joinDefaultC);
                IdsModernSessionCoordinator watchIds = new IdsModernSessionCoordinator(
                        random, 300L, remoteD, localD, remoteC, localC, IdsRuntimeTestPair.PEER_IDS_UUID, joinDefaultC);
                phoneIds.useProfile(CompanionProtocolProfile.IOS_26_6);
                watchIds.useProfile(CompanionProtocolProfile.IOS_26_6);

                phone = new NormalLinkIdsSessionBridge(phonePipe, phoneIds);
                watch = new NormalLinkIdsSessionBridge(watchPipe, watchIds);

                pumpErtm(phone, watch, phone.startControl());
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                if (joinDefaultC) {
                    pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                    pumpErtm(phone, watch, phone.startOutgoingService(
                            IdsApplicationRoute.forTopic(IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE)
                                    .serviceConnectorName));
                    assertTrue(phoneIds.dataLanesReadyForApplication());
                } else {
                    assertTrue(phoneIds.snapshot().controlAccepted);
                }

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
