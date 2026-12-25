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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * End-to-end runtime integration tests for Phase M3 App Store & Carousel preferences:
 * inbound NPS type 2 backup and type 0 live observations, ActiveDSID withholding,
 * two-phase staged writes tracked as TERMINAL_AT_APP_ACK, fail-closed rejection without
 * mirror divergence, and mirror cleanup/destroy lifecycle.
 */
public final class WatchAppPreferencesProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";
    private static final long SECRET_DSID = 555666777888999L;

    @Test
    public void desktopAndStructuredCommandsRouteUpdateWatchAppPrefWith20SecondTimeout() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        try {
            long beforeMs = BridgeClock.elapsedRealtime();
            String cmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"favoriteApplications\",\"bundleIds\":[\"com.apple.NanoClock\"]}");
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
            assertTrue("Expected ~20s timeout for app preference update, got " + timeoutMs,
                    timeoutMs >= 15_000L && timeoutMs <= 25_000L);

            // Malformed payload rejected eagerly.
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":UPDATE_WATCH_APP_PREF:!!!BAD!!!",
                    queue));
            assertTrue(queue.isEmpty());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void preOperationalOrUnactivatedSessionRejectsAppPreferenceWriteFailClosed() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m3-unact-");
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

            String cmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"favoriteApplications\",\"bundleIds\":[\"com.apple.NanoClock\"]}");
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, cmd),
                    outbound);
            session.idsSession.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Unactivated session must never send NPS preference write", watchReceived.isEmpty());
        } finally {
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            WatchAppPreferencesMirror.clearAll(filesRoot);
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void inboundBackupAndLiveObservationsStagedWriteAckAndCleanupLifecycle() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m3-runtime-");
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

            // 1. Inbound NPS type 2 backup seeds App Store ActiveDSID + IconPositions without leaking DSID to stdout!
            Map<String, Object> acct = new LinkedHashMap<>();
            acct.put("AutoDownloadsEnabled", Boolean.FALSE);
            acct.put("AutoUpdatesEnabled", Boolean.TRUE);
            Map<String, Object> appStoreDict = new LinkedHashMap<>();
            appStoreDict.put("ActiveDSID", SECRET_DSID);
            appStoreDict.put(Long.toString(SECRET_DSID), acct);
            byte[] backupAppStore = encodeBackupProto(
                    WatchAppPreferencesCodec.DOMAIN_APPSTORED,
                    WatchAppPreferencesCodec.KEY_AUTO_SETTINGS_DATA,
                    AppleBinaryPropertyList.encode(appStoreDict));
            deliverNpsProtobufFromWatch(loop, session, runner,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, backupAppStore);

            String outAfterBackup = captured.toString(StandardCharsets.UTF_8);
            assertFalse("Raw Apple DSID must NEVER appear in stdout/IPC!",
                    outAfterBackup.contains(Long.toString(SECRET_DSID)));
            WatchAppPreferencesCodec.Snapshot snap1 = lastPublishedSnapshot(outAfterBackup);
            assertNotNull("Expected BRIDGE_APP_PREFS_V1 from type 2 backup", snap1);
            assertEquals(1L, snap1.revision());
            assertTrue(snap1.appStore().observed());
            assertTrue(snap1.appStore().activeDsidPresent());
            assertFalse(snap1.appStore().autoDownloadsEnabled());

            // 2. Inbound NPS type 0 live observation supplies IconPositions and ReturnToApp SessionCapable.
            double appleNow = System.currentTimeMillis() / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
            Map<String, Object> iconsDict = new LinkedHashMap<>();
            iconsDict.put("lastReason", 1L);
            iconsDict.put("verticalOnly", Boolean.TRUE);
            iconsDict.put("nodes", List.of(
                    Map.of("Bundle", "com.apple.NanoClock", "Hex", List.of(0L, 0L), "Reason", 1L, "DirectReason", 1L),
                    Map.of("Bundle", "com.apple.NanoMusic", "Hex", List.of(1L, 0L), "Reason", 1L, "DirectReason", 1L)));
            Map<String, Object> returnDict = Map.of(
                    "com.apple.SessionTrackerApp", Map.of("SessionCapable", Boolean.TRUE));
            PairedSyncCodec.UserDefaultsKey iconKey = new PairedSyncCodec.UserDefaultsKey(
                    WatchAppPreferencesCodec.KEY_ICON_POSITIONS,
                    AppleBinaryPropertyList.encode(iconsDict), Boolean.TRUE, appleNow - 2.0);
            PairedSyncCodec.UserDefaultsKey returnKey = new PairedSyncCodec.UserDefaultsKey(
                    WatchAppPreferencesCodec.KEY_RETURN_TO_APP,
                    AppleBinaryPropertyList.encode(returnDict), Boolean.TRUE, appleNow - 2.0);
            PairedSyncCodec.UserDefaultsMessage liveMsg = new PairedSyncCodec.UserDefaultsMessage(
                    appleNow - 2.0, WatchAppPreferencesCodec.DOMAIN_CAROUSEL, List.of(iconKey, returnKey), false);
            byte[] livePayload = PairedSyncCodec.encode(liveMsg);
            liveMsg.destroy();
            iconKey.destroy();
            returnKey.destroy();

            deliverNpsProtobufFromWatch(loop, session, runner,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS, livePayload);

            WatchAppPreferencesCodec.Snapshot snap2 = lastPublishedSnapshot(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(snap2);
            assertEquals(2L, snap2.revision());
            assertEquals(2, snap2.iconPositions().nodes().size());
            assertTrue(snap2.returnToApp().isSessionCapable("com.apple.SessionTrackerApp"));

            // 3. Outbound App Store update queues NPS type 0 preserving private ActiveDSID and completes at APP_ACK!
            UUID appStoreReq = UUID.randomUUID();
            String appStoreCmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"appStore\",\"autoDownloadsEnabled\":true}");
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(appStoreReq, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, appStoreCmd),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> sentNps = findWatchProtobufs(
                    watchReceived, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals("Expected 1 outbound NPS write for appStore", 1, sentNps.size());
            byte[] wirePayload = sentNps.get(0).payload();
            PairedSyncCodec.UserDefaultsMessage sentDecoded = PairedSyncCodec.decodeInbound(wirePayload);
            try {
                assertEquals(WatchAppPreferencesCodec.DOMAIN_APPSTORED, sentDecoded.domain);
                WatchAppPreferencesCodec.ParsedAppStore wireParsed =
                        WatchAppPreferencesCodec.decodeAutoSettingsData(sentDecoded.keys().get(0).value());
                assertEquals(Long.valueOf(SECRET_DSID), wireParsed.activeDsid());
                assertTrue(wireParsed.autoDownloadsEnabled());
            } finally {
                sentDecoded.destroy();
                Arrays.fill(wirePayload, (byte) 0);
            }

            // Simulate Watch IDS ACK for the sent message -> TERMINAL_AT_APP_ACK completes as APP_ACK_RECEIVED!
            ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, sentNps.get(0).messageUuid, BridgeClock.elapsedRealtime());
            String outAfterAppStoreWrite = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected IDS_QUEUED receipt", hasStatus(outAfterAppStoreWrite, appStoreReq, BridgeCommandCodec.Stage.IDS_QUEUED));
            assertTrue("Expected APP_ACK_RECEIVED terminal receipt",
                    hasStatus(outAfterAppStoreWrite, appStoreReq, BridgeCommandCodec.Stage.APP_ACK_RECEIVED));
            assertFalse("DSID must STILL never appear in stdout after write",
                    outAfterAppStoreWrite.contains(Long.toString(SECRET_DSID)));
            WatchAppPreferencesCodec.Snapshot snap3 = lastPublishedSnapshot(outAfterAppStoreWrite);
            assertEquals(3L, snap3.revision());
            assertTrue(snap3.appStore().autoDownloadsEnabled());

            // 4. Outbound fail-closed rejection (alwaysReturnInSession=true on non-session-capable app) -> FAILED,
            // zero IDS transmission, zero mirror divergence!
            watchReceived.clear();
            UUID badReturnReq = UUID.randomUUID();
            String badReturnCmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"returnToApp\",\"bundleId\":\"com.apple.NanoMusic\",\"alwaysReturnInSession\":true}");
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(badReturnReq, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, badReturnCmd),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Fail-closed returnToApp must not transmit NPS frame", watchReceived.isEmpty());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), badReturnReq, BridgeCommandCodec.Stage.FAILED));
            assertEquals("Mirror revision must not diverge on rejected write",
                    3L, runner.appPreferencesMirror.revision());

            // 5. Outbound single-move IconPositions delta reorders slots and sets lastReason=2.
            UUID moveReq = UUID.randomUUID();
            String moveCmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"iconPositions\",\"moveBundleId\":\"com.apple.NanoMusic\",\"toIndex\":0}");
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(moveReq, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, moveCmd),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertEquals(1, findWatchProtobufs(
                    watchReceived, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS).size());
            WatchAppPreferencesCodec.Snapshot snap4 = lastPublishedSnapshot(captured.toString(StandardCharsets.UTF_8));
            assertEquals(4L, snap4.revision());
            assertEquals("com.apple.NanoMusic", snap4.iconPositions().nodes().get(0).bundleId());
            assertEquals(0, snap4.iconPositions().nodes().get(0).q());
            assertEquals(2L, snap4.iconPositions().lastReason());

            // 6. Cleanup destroys in-memory mirror and nulls fields; fresh mirror reload publishes on READY!
            WatchAppPreferencesMirror oldMirror = runner.appPreferencesMirror;
            runner.cleanup();
            assertNull(runner.appPreferencesMirror);
            assertNull(runner.appPreferencesMirrorPair);
            assertFalse("Cleanup must destroy old mirror", oldMirror.available());

            // Reload from persisted mirror.bin on READY publishes rev 4 immediately!
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            captured.reset();
            runner.publishAppPreferencesMirror();
            WatchAppPreferencesCodec.Snapshot republished = lastPublishedSnapshot(captured.toString(StandardCharsets.UTF_8));
            assertNotNull("Persisted mirror must publish on READY", republished);
            assertEquals(4L, republished.revision());
            assertTrue(republished.appStore().activeDsidPresent());
            assertTrue(republished.appStore().autoDownloadsEnabled());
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
            WatchAppPreferencesMirror.clearAll(filesRoot);
            deleteTempTree(filesRoot);
        }
    }

    private static byte[] encodeBackupProto(String domain, String key, byte[] bplistValue) {
        ByteArrayOutputStream nested = new ByteArrayOutputStream();
        writeString(nested, 1, key);
        writeBytes(nested, 2, bplistValue);
        writeVarintField(nested, 3, 1L);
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

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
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
            UUID pairId,
            List<PairingSessionRecord> track) {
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
        IdsModernSessionCoordinator.MessageMetadata meta =
                watchIds.applicationMessages.nextOneWay();
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.appSender.sendApplicationProtobuf(
                IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, meta, protobufType, false, payload)) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
                byte[] ipv6 = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH NPS RX");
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

    private static WatchAppPreferencesCodec.Snapshot lastPublishedSnapshot(String stdout) {
        WatchAppPreferencesCodec.Snapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAppPreferencesCodec.BRIDGE_PREFIX)) {
                latest = WatchAppPreferencesCodec.decodeJson(
                        line.substring(WatchAppPreferencesCodec.BRIDGE_PREFIX.length()));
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
