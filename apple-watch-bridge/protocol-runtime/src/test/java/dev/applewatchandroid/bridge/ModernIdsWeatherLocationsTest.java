package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * End-to-end runtime integration tests for Watch Weather saved cities sync:
 * Desktop command intake via {@link HalCommandReader#handleDesktopCommand},
 * fail-closed unactivated rejection, stateful two-phase outbound publish tracked as
 * {@link OperationalRequestTracker#TERMINAL_AT_APP_ACK}, inbound live &amp; backup
 * {@code watchData} observation, zero-PII logging, clear (2-sentinel CRDT), and cleanup.
 */
public final class ModernIdsWeatherLocationsTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";

    private static NativeWeatherLocationsCodec.City chicago() {
        return new NativeWeatherLocationsCodec.City("Chicago", 41.8781, -87.6298, "America/Chicago");
    }

    private static NativeWeatherLocationsCodec.City cupertino() {
        return new NativeWeatherLocationsCodec.City("Cupertino", 37.323, -122.0, "America/Los_Angeles");
    }

    @Test
    public void desktopCommandAcceptsValidWeatherCitiesAndRejectsMalformedWithReceipt() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            long beforeMs = BridgeClock.elapsedRealtime();
            String cmd = NativeWeatherLocationsCodec.commandForCities(List.of(chicago(), cupertino()));
            UUID reqId = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqId + ":" + cmd, queue));
            ProtocolHost.OutboundAppMessage msg = queue.remove();
            assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, msg.topic);
            assertEquals(PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS, msg.protobufType);
            assertFalse(msg.dataFrame);
            assertEquals(0, msg.payload.length);
            assertEquals(reqId, msg.request.id());
            long timeoutMs = msg.request.deadlineMs() - beforeMs;
            assertTrue("Expected ~20s timeout for weather locations, got " + timeoutMs,
                    timeoutMs >= 15_000L && timeoutMs <= 25_000L);

            // Empty city list (clear) is also valid.
            UUID clearId = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + clearId + ":"
                            + NativeWeatherLocationsCodec.commandForCities(List.of()),
                    queue));
            assertEquals(clearId, queue.remove().request.id());

            // Malformed payload emits REJECTED receipt and does not enqueue.
            UUID badId = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + badId + ":SYNC_WEATHER_LOCATIONS:!!!BAD!!!",
                    queue));
            assertTrue(queue.isEmpty());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), badId, BridgeCommandCodec.Stage.REJECTED));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void unactivatedSessionRejectsWeatherPublishFailClosed() throws Exception {
        Path filesRoot = Files.createTempDirectory("weather-runtime-unact-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create()) {
            session.idsSession.activeIdsBridge = loop.phoneBridge;
            session.idsSession.clockFaceObservationEpoch = epoch;
            session.idsSession.operationalSnapshotPublished = true;
            // activePairingSessionRecord intentionally null -> must fail closed!

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            String cmd = NativeWeatherLocationsCodec.commandForCities(List.of(chicago()));
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, cmd),
                    outbound);
            session.idsSession.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Unactivated session must never send weather NPS frame", watchReceived.isEmpty());
        } finally {
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            WeatherLocationsMirror.clearAll(filesRoot);
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void outboundPublishTerminalAtAppAckInboundWatchDataMergeAndCleanupLifecycle() throws Exception {
        Path filesRoot = Files.createTempDirectory("weather-runtime-e2e-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Outbound weather cities publish -> one-way NPS phoneData, TERMINAL_AT_APP_ACK, zero-PII logs.
            UUID req1 = UUID.randomUUID();
            String cmd1 = NativeWeatherLocationsCodec.commandForCities(List.of(chicago(), cupertino()));
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(req1, epoch, BridgeClock.elapsedRealtime() + 20_000L, cmd1),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> sentNps = findWatchProtobufs(
                    watchReceived, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals(1, sentNps.size());
            byte[] wire1 = sentNps.get(0).payload();
            PairedSyncCodec.UserDefaultsMessage decoded1 = PairedSyncCodec.decodeInbound(wire1);
            var keys1 = decoded1.keys();
            try {
                assertEquals(NativeWeatherLocationsCodec.DOMAIN, decoded1.domain);
                assertEquals(1, keys1.size());
                assertEquals(NativeWeatherLocationsCodec.KEY_PHONE_DATA, keys1.get(0).key);
                assertNull(keys1.get(0).twoWaySync);
                assertNull(keys1.get(0).timestamp);
                byte[] crdt1 = BinaryPropertyListCodec.decodeDataRoot(keys1.get(0).value());
                NativeWeatherLocationsCodec.DecodedWatchData parsed1 =
                        NativeWeatherLocationsCodec.decodeWatchDataBlob(crdt1);
                assertEquals(2L, parsed1.maxRegCounter);
                assertEquals(0L, parsed1.maxOrderCounter);
            } finally {
                decoded1.destroy();
                keys1.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
                Arrays.fill(wire1, (byte) 0);
            }

            // Deliver IDS APP ACK -> TERMINAL_AT_APP_ACK transitions to APP_ACK_RECEIVED!
            ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    sentNps.get(0).messageUuid,
                    BridgeClock.elapsedRealtime());
            String out1 = captured.toString(StandardCharsets.UTF_8);
            assertTrue(hasStatus(out1, req1, BridgeCommandCodec.Stage.IDS_QUEUED));
            assertTrue(hasStatus(out1, req1, BridgeCommandCodec.Stage.APP_ACK_RECEIVED));
            assertFalse("City name must NEVER appear in stdout/logs", out1.contains("Chicago"));
            assertFalse("City name must NEVER appear in stdout/logs", out1.contains("Cupertino"));
            assertFalse("Coordinate must NEVER appear in stdout/logs", out1.contains("41.8781"));

            // 2. Inbound backup watchData (type 2, timestamp 0.0) merges Watch replica state into mirror!
            NativeWeatherLocationsCodec.CrdtState watchReplica = NativeWeatherLocationsCodec.CrdtState.freshRandom();
            byte[] watchCrdtBackup = NativeWeatherLocationsCodec.encodeStatefulBlob(watchReplica, List.of(chicago()));
            byte[] backupProto = encodeBackupProto(
                    NativeWeatherLocationsCodec.DOMAIN,
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA,
                    BinaryPropertyListCodec.encodeDataRoot(watchCrdtBackup));
            deliverNpsProtobufFromWatch(loop, session, runner,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, backupProto);
            assertTrue("Backup watchData must merge Watch replica into mirror",
                    runner.weatherLocationsMirror.stateCopyForTesting()
                            .observedSetVersion.containsKey(watchReplica.setVersionUuid));

            // 3. Inbound live watchData (type 0) advances Watch orderGen further!
            byte[] watchCrdtLive = NativeWeatherLocationsCodec.encodeStatefulBlob(
                    watchReplica, List.of(cupertino()));
            double appleNow = System.currentTimeMillis() / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
            PairedSyncCodec.UserDefaultsKey liveWatchKey = new PairedSyncCodec.UserDefaultsKey(
                    NativeWeatherLocationsCodec.KEY_WATCH_DATA,
                    BinaryPropertyListCodec.encodeDataRoot(watchCrdtLive), null, null);
            PairedSyncCodec.UserDefaultsMessage liveWatchMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow - 1.0, NativeWeatherLocationsCodec.DOMAIN, List.of(liveWatchKey), false);
            byte[] liveWatchPayload = PairedSyncCodec.encode(liveWatchMsg);
            liveWatchMsg.destroy();
            liveWatchKey.destroy();
            deliverNpsProtobufFromWatch(loop, session, runner,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS, liveWatchPayload);
            assertEquals(1L, runner.weatherLocationsMirror.stateCopyForTesting().orderGen);

            // 4. Subsequent outbound clear ([]) includes Watch replica versions and emits valid stateful clear!
            watchReceived.clear();
            UUID reqClear = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(reqClear, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L,
                            NativeWeatherLocationsCodec.commandForCities(List.of())),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> sentClear = findWatchProtobufs(
                    watchReceived, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals(1, sentClear.size());
            byte[] wireClear = sentClear.get(0).payload();
            PairedSyncCodec.UserDefaultsMessage decodedClear = PairedSyncCodec.decodeInbound(wireClear);
            var keysClear = decodedClear.keys();
            try {
                byte[] crdtClear = BinaryPropertyListCodec.decodeDataRoot(keysClear.get(0).value());
                assertTrue("Clear CRDT must be full stateful archive, not 12B EMPTY_BLOB", crdtClear.length > 12);
                NativeWeatherLocationsCodec.DecodedWatchData parsedClear =
                        NativeWeatherLocationsCodec.decodeWatchDataBlob(crdtClear);
                assertTrue("Clear CRDT must dominate observed Watch set replica",
                        parsedClear.observedSetVersion.containsKey(watchReplica.setVersionUuid));
                assertEquals(-1L, parsedClear.maxOrderCounter);
            } finally {
                decodedClear.destroy();
                keysClear.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
                Arrays.fill(wireClear, (byte) 0);
            }

            // 5. Cleanup destroys weatherLocationsMirror and nulls fields.
            WeatherLocationsMirror oldMirror = runner.weatherLocationsMirror;
            runner.cleanup();
            assertNull(runner.weatherLocationsMirror);
            assertNull(runner.weatherLocationsMirrorPair);
            assertFalse(oldMirror.available());
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            if (session.activePairingSessionRecord != null) {
                session.activePairingSessionRecord.destroy();
                session.activePairingSessionRecord = null;
            }
            for (PairingSessionRecord rec : trackedRecords) {
                rec.destroy();
            }
            session.cleanup();
            WeatherLocationsMirror.clearAll(filesRoot);
            deleteTempTree(filesRoot);
        }
    }

    private static byte[] encodeBackupProto(String domain, String key, byte[] bplistValue) {
        ByteArrayOutputStream nested = new ByteArrayOutputStream();
        writeString(nested, 1, key);
        writeBytes(nested, 2, bplistValue);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeString(out, 2, domain);
        writeBytes(out, 3, nested.toByteArray());
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeString(ByteArrayOutputStream out, int field, String value) {
        writeBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void deleteTempTree(Path root) throws java.io.IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(java.util.Comparator.reverseOrder())
                    .collect(java.util.stream.Collectors.toList());
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId, List<PairingSessionRecord> track) {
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
                    generation, new byte[] {0, 1, 2, 3},
                    localOob, localMaterial, addresses, peer,
                    "Watch7,5", "n218ap", CB_UUID, NR_UUID, IdsRuntimeTestPair.LOCAL_IDS_UUID);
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

    private static HalTransportSession newSession(
            FakeBluetoothController hci,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            String operationalPairingId) {
        return new HalTransportSession(
                hci, new AtomicBoolean(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                outbound, false, operationalPairingId);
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
                                if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED) {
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

    private static void deliverNpsProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            int protobufType,
            byte[] payload) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        IdsModernSessionCoordinator.MessageMetadata meta = watchIds.applicationMessages.nextOneWay();
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.appSender.sendApplicationProtobuf(
                IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, meta, protobufType, false, payload)) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
                byte[] ipv6 = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH WEATHER NPS RX");
                    }
                } finally {
                    Arrays.fill(ipv6, (byte) 0);
                    if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
                }
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> findWatchProtobufs(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic, int expectedType) {
        List<IdsModernSessionCoordinator.SessionEvent> matched = new ArrayList<>();
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (topic.equals(ev.topic) && ev.protobufType == expectedType) {
                matched.add(ev);
            }
        }
        return matched;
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
