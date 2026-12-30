package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.Test;

public final class EventKitCalendarRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID WATCH_EVENTKIT_PEER = UUID.fromString("C8BCD2A7-7118-446A-8830-468785E12B76");
    private static final UUID WATCH_EVENTKIT_GEN = UUID.fromString("092CFCE6-06B2-467C-9698-51A5A9F5547C");
    private static final long START = 1_798_070_400_000L;

    private static String command() {
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        var event = new EventKitCalendarCommand.Event(1L, 1L, "Standup", "Notes", "Room",
                false, START, START + 3_600_000L, "", 0, 0);
        return EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(event)));
    }

    @Test
    public void hostRoutesCalendarRequestWithExtendedTrackerDeadlineAndRejectsProbe() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(2);
        long now = BridgeClock.elapsedRealtime();
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                now + EventKitCalendarCommand.REQUEST_TIMEOUT_MS, command());
        try {
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(NativeEventKitSyncCodec.TOPIC, outbound.topic);
                assertEquals(EventKitSyncProtocol.START, outbound.protobufType);
                assertTrue(outbound.dataFrame);
                assertEquals(0, outbound.payload.length);
                assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.isPending(request, now));
            } finally {
                outbound.destroy();
            }
            assertFalse(OperationalCommandPolicy.isAllowed("EVENTKIT_SYNC_PROBE"));
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, now + 60_000L, "EVENTKIT_SYNC_PROBE"));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void sessionTimeoutAlwaysFitsInsideRequestBudget() {
        long now = 1_000_000L;
        var epoch = UUID.randomUUID();
        var command = command();
        assertEquals(100.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + EventKitCalendarCommand.REQUEST_TIMEOUT_MS), now), 0.0);
        assertEquals(98.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 100_000L), now), 0.0);
        assertEquals(90.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 92_000L), now), 0.0);
        assertThrows(IllegalStateException.class, () -> ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 91_999L), now));
        assertThrows(IllegalStateException.class, () -> ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now), now));
    }

    @Test
    public void loopbackCompletesStartBatchEndWithIsolatedClientAndMonotonicPacketNumbers() throws Exception {
        Path filesRoot = Files.createTempDirectory("eventkit-runtime-loopback");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        List<PairingSessionRecord> records = new ArrayList<>();
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (FullLoopback loop = FullLoopback.create()) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            session.activePairingSessionRecord = createActivatedRecord(PAIR, records);
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchEvents));

            UUID requestId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(requestId, epoch,
                            BridgeClock.elapsedRealtime() + EventKitCalendarCommand.REQUEST_TIMEOUT_MS, command()),
                    outbound);

            // 1. Drain START
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent startEvent =
                    takeWatchEvent(watchEvents, NativeEventKitSyncCodec.TOPIC);
            assertNotNull("Expected START frame on Watch", startEvent);
            byte[] startPayload = startEvent.payload();
            EventKitSyncProtocol.Frame startFrame;
            try {
                startFrame = EventKitSyncProtocol.parseRequest(startPayload);
            } finally {
                Arrays.fill(startPayload, (byte) 0);
            }
            assertEquals(EventKitSyncProtocol.START, startFrame.messageId());
            assertTrue(startFrame.reset());
            assertNotNull(runner.eventKitSync);
            assertEquals(EventKitSyncSession.Stage.START_WAIT, runner.eventKitSync.stage());
            assertTrue(runner.eventKitSync.hasSentPacket());

            // Verify eventkit-client isolation: eventkit-client exists, clockface-client does not.
            assertTrue(Files.isRegularFile(filesRoot.resolve("eventkit-client")
                    .resolve(PAIR.toString()).resolve("client-state.bplist")));
            assertFalse(Files.exists(filesRoot.resolve("clockface-client")));

            // Watch replies accepted START -> Phone advances to BATCH_READY.
            long nowMs = System.currentTimeMillis();
            deliverEventKitResponseFromWatch(loop, session, runner,
                    watchResponse(EventKitSyncProtocol.START, startFrame.session(), 1, nowMs, 0, true),
                    startEvent.outgoingResponseIdentifier());
            assertNotNull(runner.eventKitSync);
            assertEquals(EventKitSyncSession.Stage.BATCH_READY, runner.eventKitSync.stage());
            assertEquals(WATCH_EVENTKIT_PEER, runner.eventKitSync.watchPeer());

            // 2. Drain BATCH
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent batchEvent =
                    takeWatchEvent(watchEvents, NativeEventKitSyncCodec.TOPIC);
            assertNotNull("Expected BATCH frame on Watch", batchEvent);
            byte[] batchPayload = batchEvent.payload();
            EventKitSyncProtocol.Frame batchFrame;
            try {
                batchFrame = EventKitSyncProtocol.parseRequest(batchPayload);
            } finally {
                Arrays.fill(batchPayload, (byte) 0);
            }
            assertEquals(EventKitSyncProtocol.BATCH, batchFrame.messageId());
            assertEquals(0L, batchFrame.batchIndex());
            assertEquals(3, batchFrame.changes().size());
            for (int i = 0; i < batchFrame.changes().size(); i++) {
                var parsed = NativeEventKitSyncCodec.parse(batchFrame.changes().get(i).changeData());
                assertEquals(0x8000_0001L + i, parsed.trailer());
            }

            // Watch replies accepted BATCH -> Phone advances to END_READY.
            deliverEventKitResponseFromWatch(loop, session, runner,
                    watchResponse(EventKitSyncProtocol.BATCH, startFrame.session(), 2, nowMs + 100, 0, true),
                    batchEvent.outgoingResponseIdentifier());
            assertNotNull(runner.eventKitSync);
            assertEquals(EventKitSyncSession.Stage.END_READY, runner.eventKitSync.stage());

            // 3. Drain END
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent endEvent =
                    takeWatchEvent(watchEvents, NativeEventKitSyncCodec.TOPIC);
            assertNotNull("Expected END frame on Watch", endEvent);
            byte[] endPayload = endEvent.payload();
            EventKitSyncProtocol.Frame endFrame;
            try {
                endFrame = EventKitSyncProtocol.parseRequest(endPayload);
            } finally {
                Arrays.fill(endPayload, (byte) 0);
            }
            assertEquals(EventKitSyncProtocol.END, endFrame.messageId());
            assertEquals(startFrame.session(), endFrame.session());

            // Watch replies accepted END -> Phone publishes APP_RESPONSE_RECEIVED and closes session.
            deliverEventKitResponseFromWatch(loop, session, runner,
                    watchResponse(EventKitSyncProtocol.END, startFrame.session(), 3, nowMs + 200, 0, true),
                    endEvent.outgoingResponseIdentifier());
            assertNull(runner.eventKitSync);
            assertNull(runner.eventKitSyncRequest);
            assertFalse(Files.exists(filesRoot.resolve("clockface-client")));

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected APP_RESPONSE_RECEIVED status; stdout=\n" + stdout,
                    hasStatus(stdout, requestId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord record : records) {
                record.destroy();
            }
            restoreProperty("watch.files", prevFiles);
            deleteTree(filesRoot);
        }
    }

    @Test
    public void loopbackReportsRejectedOnStartRejectionAndFailedOnPreSendError() throws Exception {
        Path filesRoot = Files.createTempDirectory("eventkit-runtime-errors");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        List<PairingSessionRecord> records = new ArrayList<>();
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (FullLoopback loop = FullLoopback.create()) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            session.activePairingSessionRecord = createActivatedRecord(PAIR, records);
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchEvents));

            // 1. Watch START rejection -> REJECTED.
            UUID rejectedReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(rejectedReqId, epoch,
                            BridgeClock.elapsedRealtime() + EventKitCalendarCommand.REQUEST_TIMEOUT_MS, command()),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent startEvent =
                    takeWatchEvent(watchEvents, NativeEventKitSyncCodec.TOPIC);
            assertNotNull(startEvent);
            byte[] startPayload = startEvent.payload();
            EventKitSyncProtocol.Frame startFrame;
            try {
                startFrame = EventKitSyncProtocol.parseRequest(startPayload);
            } finally {
                Arrays.fill(startPayload, (byte) 0);
            }
            deliverEventKitResponseFromWatch(loop, session, runner,
                    watchResponse(EventKitSyncProtocol.START, startFrame.session(), 1,
                            System.currentTimeMillis(), 0, false),
                    startEvent.outgoingResponseIdentifier());
            assertNull(runner.eventKitSync);
            String afterReject = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected REJECTED status on START refusal",
                    hasStatus(afterReject, rejectedReqId, BridgeCommandCodec.Stage.REJECTED));

            // 2. Pre-send failure (corrupt eventkit-client state fails reserveHeader before any packet is sent) -> FAILED.
            watchEvents.clear();
            Path clientState = filesRoot.resolve("eventkit-client")
                    .resolve(PAIR.toString()).resolve("client-state.bplist");
            Files.write(clientState, new byte[]{1, 2, 3, 4});
            UUID failedReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(failedReqId, epoch,
                            BridgeClock.elapsedRealtime() + EventKitCalendarCommand.REQUEST_TIMEOUT_MS, command()),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNull(runner.eventKitSync);
            assertTrue("No EventKit frame should be transmitted on pre-send failure", watchEvents.isEmpty());
            String afterFail = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected FAILED status on pre-send error",
                    hasStatus(afterFail, failedReqId, BridgeCommandCodec.Stage.FAILED));
            assertFalse("Pre-send failure must not be reported as UNKNOWN",
                    hasStatus(afterFail, failedReqId, BridgeCommandCodec.Stage.UNKNOWN));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord record : records) {
                record.destroy();
            }
            restoreProperty("watch.files", prevFiles);
            deleteTree(filesRoot);
        }
    }

    @Test
    public void calendarOnlyCompanionCommandGatesMapsRepliesWhileFullCommandEnablesThem() throws Exception {
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (FullLoopback loop = FullLoopback.create()) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchEvents));

            // 1. Activate calendar-only counterpart catalog.
            UUID calReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(calReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNotNull(runner.counterpartCatalog);
            assertFalse(runner.counterpartCatalog.includesWeatherMaps());
            assertEquals(1L, runner.counterpartCatalog.sequenceNumber());
            watchEvents.clear();

            // Watch sends Maps NMMessage (type=502, expectsPeerResponse) -> NO reply under calendar-only catalog.
            byte[] mapsRequest = new byte[]{8, (byte) 0xf6, 3};
            deliverMapsRequestFromWatch(loop, session, runner, mapsRequest);
            assertNull("Calendar-only catalog must not answer Maps requests",
                    takeWatchEvent(watchEvents, NativeMapsCompanionCodec.TOPIC));

            // 2. Switch to full Weather+Maps+Calendar counterpart catalog -> Maps request gets reply.
            UUID fullReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(fullReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WeatherCompanionCatalog.COMMAND),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNotNull(runner.counterpartCatalog);
            assertTrue(runner.counterpartCatalog.includesWeatherMaps());
            watchEvents.clear();

            deliverMapsRequestFromWatch(loop, session, runner, mapsRequest);
            assertNotNull("Full catalog must reply to Maps service requests",
                    takeWatchEvent(watchEvents, NativeMapsCompanionCodec.TOPIC));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    private static BridgeCommandCodec.Request request(UUID epoch, String command, long deadline) {
        return new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, command);
    }

    private static byte[] watchResponse(
            int type, String syncSession, long sequence, long unixMs, long index, boolean accepted) {
        byte[] header = ClockFaceSyncHeaderCodec.header(
                WATCH_EVENTKIT_PEER, WATCH_EVENTKIT_GEN, sequence, unixMs, Map.of(WATCH_EVENTKIT_PEER, 1L));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(type);
        out.write(0);
        ClockFaceSyncHeaderCodec.field(out, 1, header);
        ClockFaceSyncHeaderCodec.field(out, 2, syncSession.getBytes(StandardCharsets.US_ASCII));
        if (type == EventKitSyncProtocol.START) {
            ClockFaceSyncHeaderCodec.integer(out, 3, accepted ? 1 : 0);
        } else if (type == EventKitSyncProtocol.BATCH) {
            ClockFaceSyncHeaderCodec.integer(out, 3, index);
        }
        return out.toByteArray();
    }

    private static void deliverEventKitResponseFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] responsePayload,
            String outgoingResponseId) throws Exception {
        try (NormalLinkIdsSessionBridge.Output fromWatch = loop.watchBridge.sendApplicationDataResponse(
                NativeEventKitSyncCodec.TOPIC, responsePayload, outgoingResponseId)) {
            for (byte[] ertmFrame : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST EVENTKIT WATCH RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverMapsRequestFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] requestPayload) throws Exception {
        var route = IdsApplicationRoute.forTopic(NativeMapsCompanionCodec.TOPIC);
        try (IdsModernSessionCoordinator.Output fromWatch = loop.watchBridge.ids().appSender.sendApplicationData(
                route, requestPayload, IdsSocketPairCodec.COMMAND_DATA, true, null)) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : fromWatch.packets()) {
                byte[] clear = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, clear);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST MAPS WATCH RX");
                    }
                } finally {
                    Arrays.fill(clear, (byte) 0);
                    if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
                }
            }
        }
        flushPendingNormalFrames(session);
    }

    private static IdsModernSessionCoordinator.SessionEvent takeWatchEvent(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic) {
        for (int i = 0; i < events.size(); i++) {
            IdsModernSessionCoordinator.SessionEvent ev = events.get(i);
            if (topic.equals(ev.topic)) {
                events.remove(i);
                return ev;
            }
        }
        return null;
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

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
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
                record Frame(boolean toWatch, byte[] bytes) { }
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
                                if (ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED) {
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

    private static PairingSessionRecord createActivatedRecord(UUID pairId, List<PairingSessionRecord> track) {
        SecureRandom random = new SecureRandom();
        byte[] generation = ByteBuffer.allocate(16)
                .putLong(pairId.getMostSignificantBits())
                .putLong(pairId.getLeastSignificantBits())
                .array();
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, new byte[]{1, 2, 3, 4, 5, 6},
                1, new byte[]{6, 5, 4, 3, 2, 1},
                0, new byte[]{1, 2, 3, 4, 5, 6},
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
                    new byte[]{0, 1, 2, 3},
                    localOob,
                    localMaterial,
                    addresses,
                    peer,
                    "Watch7,5",
                    "n218ap",
                    "22222222-3333-4444-8555-666666666666",
                    pairId.toString(),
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
            for (ApplePairingNotifyPayloads.PrivateNotify notify : peerNotifies) {
                notify.destroy();
            }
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

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** Full bidirectional Phone <-> Watch NormalLinkIdsSessionBridge (ERTM + ESP + NetworkRelay + IDS). */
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
            record Frame(boolean toWatch, byte[] bytes) { }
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
            record Frame(boolean toWatch, byte[] bytes) { }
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
