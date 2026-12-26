package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * End-to-end runtime integration tests for Phase M1 AppConduit catalog sync, empty companion
 * catalog replies, fail-closed uninstall/reinstall, and pre-operational/malformed frame safety.
 */
public final class WatchAppsProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");

    @Test
    public void desktopAndStructuredCommandsRouteWatchAppsToAppSyncConduit() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        try {
            UUID reqRefresh = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqRefresh + ":REQUEST_WATCH_APPS", queue));
            ProtocolHost.OutboundAppMessage m1 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m1.topic);
            assertEquals(reqRefresh, m1.request.id());
            assertEquals("REQUEST_WATCH_APPS", m1.request.command());

            UUID reqUninstall = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqUninstall + ":UNINSTALL_WATCH_APP:com.example.timer",
                    queue));
            ProtocolHost.OutboundAppMessage m2 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m2.topic);
            assertEquals("UNINSTALL_WATCH_APP:com.example.timer", m2.request.command());

            UUID reqInstall = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqInstall
                            + ":INSTALL_SYSTEM_WATCH_APP:com.apple.NanoCalculator.watchkitapp",
                    queue));
            ProtocolHost.OutboundAppMessage m3 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m3.topic);
            assertEquals("INSTALL_SYSTEM_WATCH_APP:com.apple.NanoCalculator.watchkitapp", m3.request.command());

            // Malformed bundle ID must be rejected and never queued.
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":UNINSTALL_WATCH_APP:../bad",
                    queue));
            assertTrue(queue.isEmpty());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void preOperationalAndMalformedAppSyncFramesAreSafelyIgnored() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession preOpSession = newSession(hci, outbound, null);
        preOpSession.connectionHandle = 0x0040;
        preOpSession.aclCredits.configure(256);
        preOpSession.aclCredits.connected(0x0040);

        try (FullLoopback loop = FullLoopback.create()) {
            preOpSession.idsSession.activeIdsBridge = loop.phoneBridge;
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(preOpSession, loop, watchEvents));

            // Inbound AppSync frames before operationalSnapshotPublished & with null operationalPairingId
            // MUST NOT throw NullPointerException or create appConduitCatalog.
            deliverFromWatch(loop, preOpSession, preOpSession.idsSession, AppSyncConduitCodec.encodeFetchBundleIdList(), true, null);
            deliverFromWatch(loop, preOpSession, preOpSession.idsSession,
                    AppleBinaryPropertyList.encode(Map.of("T", 2L, "IA", List.of())), false, null);
            assertNull(preOpSession.idsSession.appConduitCatalog);
            assertTrue("No companion catalog replies should be sent before operational snapshot",
                    watchEvents.isEmpty());
        } finally {
            preOpSession.cleanup();
        }
    }

    @Test
    public void runtimeEmptyCompanionReplyRefreshHydrateUninstallAndCleanup() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (FullLoopback loop = FullLoopback.create()) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Malformed bplist dictionary frame MUST be absorbed safely without aborting IDS.
            deliverFromWatch(loop, session, runner, new byte[]{1, 2, 3, 4}, false, null);

            // 2. Watch queries Phone catalog T=28 while counterpartCatalog==null -> gets empty T=29 reply with emptyDbu!
            watchReceived.clear();
            deliverFromWatch(loop, session, runner, AppSyncConduitCodec.encodeFetchBundleIdList(), true, null);
            IdsModernSessionCoordinator.SessionEvent reply29 = findWatchDataEvent(watchReceived, 29);
            assertNotNull("Watch must receive empty T=29 reply when counterpartCatalog is null; log=\n"
                    + captured.toString(StandardCharsets.UTF_8), reply29);
            byte[] reply29Bytes = reply29.payload();
            try {
                Map<?, ?> replyMap = (Map<?, ?>) AppleBinaryPropertyList.decode(reply29Bytes);
                assertEquals(AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR), replyMap.get("DBU"));
                assertEquals(0L, replyMap.get("DBS"));
                assertEquals(List.of(), replyMap.get("BL"));
            } finally {
                Arrays.fill(reply29Bytes, (byte) 0);
            }
            assertEquals(0, reply29.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
            assertEquals(0, reply29.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY);

            // 3. Queue REQUEST_WATCH_APPS -> drains T=1, T=30, T=34 with absolute Apple Reference Date expiry.
            watchReceived.clear();
            UUID refreshReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(refreshReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppCatalogCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t1Event = findWatchDataEvent(watchReceived, 1);
            IdsModernSessionCoordinator.SessionEvent t30Event = findWatchDataEvent(watchReceived, 30);
            IdsModernSessionCoordinator.SessionEvent t34Event = findWatchDataEvent(watchReceived, 34);
            assertNotNull("Expected T=1 Reunion Sync; watchReceived=" + watchReceived.size()
                    + " log=\n" + captured.toString(StandardCharsets.UTF_8), t1Event);
            assertNotNull("Expected T=30 Available System Apps", t30Event);
            assertNotNull("Expected T=34 Fetch Removability", t34Event);
            assertTrue((t1Event.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY) != 0);
            assertTrue((t1Event.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0);

            // 4. Watch replies with T=2 (1 app) -> Phone automatically sends T=23 -> Watch sends T=24, T=31, T=35.
            watchReceived.clear();
            byte[] t2Payload = AppleBinaryPropertyList.encode(Map.of(
                    "T", 2L,
                    "IA", List.of(Map.of("B", "com.example.timer", "P", "/app", "BE", Boolean.TRUE)),
                    "DBU", UUID.randomUUID().toString().toUpperCase(),
                    "DBS", 1L));
            deliverFromWatch(loop, session, runner, t2Payload, false, t1Event.messageUuid);
            IdsModernSessionCoordinator.SessionEvent t23Event = findWatchDataEvent(watchReceived, 23);
            assertNotNull("Expected automatic T=23 fetchAppInfo follow-up", t23Event);

            byte[] t24Payload = AppleBinaryPropertyList.encode(Map.of(
                    "T", 24L,
                    "IL", List.of(Map.of(
                            "CFBundleIdentifier", "com.example.timer",
                            "n", "Timer Pro",
                            "applicationType", 2L,
                            "applicationMode", 2L))));
            deliverFromWatch(loop, session, runner, t24Payload, false, t23Event.messageUuid);
            deliverFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 31L, "IL", List.of())), false, t30Event.messageUuid);
            deliverFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 35L, "RA", Map.of("com.example.timer", 1L))),
                    false, t34Event.messageUuid);

            String stdout = captured.toString(StandardCharsets.UTF_8);
            WatchAppCatalogCodec.Snapshot latest = lastPublishedSnapshot(stdout);
            assertNotNull("Expected BRIDGE_APPS_V1 snapshot on stdout", latest);
            assertTrue(latest.complete());
            assertTrue(latest.canUninstall("com.example.timer"));
            assertTrue("Refresh request must reach APP_RESPONSE_RECEIVED",
                    hasStatus(stdout, refreshReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // 5. Uninstall confirmed removable app -> urgent T=3 -> Watch bare {"T": 5} -> removed!
            watchReceived.clear();
            UUID uninstallReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(uninstallReqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, "UNINSTALL_WATCH_APP:com.example.timer"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t3Event = findWatchDataEvent(watchReceived, 3);
            assertNotNull("Expected T=3 uninstall frame", t3Event);
            deliverFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 5L)), false, t3Event.messageUuid);

            String finalStdout = captured.toString(StandardCharsets.UTF_8);
            WatchAppCatalogCodec.Snapshot afterDelete = lastPublishedSnapshot(finalStdout);
            assertNotNull(afterDelete);
            assertTrue(afterDelete.installed().isEmpty());
            assertTrue("Uninstall request must reach APP_RESPONSE_RECEIVED",
                    hasStatus(finalStdout, uninstallReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // 6. Fail-closed uninstall of already-removed app -> FAILED status, no T=3 frame emitted.
            watchReceived.clear();
            UUID rejectedUninstallId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(rejectedUninstallId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, "UNINSTALL_WATCH_APP:com.example.timer"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNull("Removed app must not emit T=3", findWatchDataEvent(watchReceived, 3));
            assertTrue("Rejected uninstall must reach FAILED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8),
                            rejectedUninstallId, BridgeCommandCodec.Stage.FAILED));

            // 7. Cleanup resets appConduitCatalog to null.
            runner.cleanup();
            assertNull(runner.appConduitCatalog);
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void sendAppConduitFramesRollsBackOnFailureAndFlushesAlreadySentFramesInFinally() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create()) {
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            AppConduitCatalogSession catalog = runner.ensureAppConduitCatalog(PAIR, epoch);
            long nowMs = System.currentTimeMillis();
            AppConduitCatalogSession.ReceiveResult r2 = catalog.receive(
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 2L,
                            "IA", List.of(Map.of("B", "com.example.rollback", "P", "/app", "BE", Boolean.TRUE)))),
                    null, nowMs);
            AppConduitCatalogSession.OutboundFrame fetchInfoFrame = r2.followUps().stream()
                    .filter(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO)
                    .findFirst()
                    .orElseThrow();

            // Simulate send failure before registerSent by detaching activeIdsBridge.
            runner.activeIdsBridge = null;
            try {
                assertThrows(NullPointerException.class, () -> runner.appServices.sendAppConduitFrames(
                        catalog, List.of(fetchInfoFrame), null, AppSyncConduitCodec.TOPIC, 0x41, "FAIL TEST"));
            } finally {
                r2.destroy();
                runner.activeIdsBridge = loop.phoneBridge;
            }

            // Verify multi-frame send where frame 0 succeeds and frame 1 throws:
            // frame 0 MUST still be flushed via finally and frame 1 MUST be rolled back cleanly.
            watchReceived.clear();
            AppConduitCatalogSession.OutboundFrame goodT34 = new AppConduitCatalogSession.OutboundFrame(
                    false,
                    AppSyncConduitCodec.encodeFetchRemovability(),
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY,
                    null,
                    null);
            AppConduitCatalogSession.OutboundFrame emptyBadFetchInfo = new AppConduitCatalogSession.OutboundFrame(
                    false,
                    new byte[0],
                    AppSyncConduitCodec.DEFAULT_RPC_TTL_SECONDS,
                    true,
                    AppConduitCatalogSession.RpcKind.FETCH_APP_INFO,
                    null,
                    null,
                    List.of("com.example.rollback"));
            try {
                assertThrows(IllegalArgumentException.class, () -> runner.appServices.sendAppConduitFrames(
                        catalog, List.of(goodT34, emptyBadFetchInfo), null, AppSyncConduitCodec.TOPIC,
                        0x41, "PARTIAL FAIL TEST"));
            } finally {
                goodT34.destroy();
                emptyBadFetchInfo.destroy();
            }
            flushPendingNormalFrames(session);
            assertNotNull("Frame 0 (T=34) must have been flushed in finally despite frame 1 throwing",
                    findWatchDataEvent(watchReceived, 34));

            // Because sendAppConduitFrames called rollbackFailedSend, appInfoBatchInFlight MUST be unblocked
            // and the next T=4 immediately re-dispatches T=23 for com.example.rollback.
            AppConduitCatalogSession.ReceiveResult retry = catalog.receive(
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 4L,
                            "IA", List.of(Map.of("B", "com.example.second", "P", "/app2", "BE", Boolean.TRUE)))),
                    null, nowMs + 100);
            try {
                AppConduitCatalogSession.OutboundFrame retried = retry.followUps().stream()
                        .filter(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Expected T=23 re-dispatch after sendAppConduitFrames rollback", retried);
                Map<?, ?> decoded = (Map<?, ?>) AppleBinaryPropertyList.decode(retried.payload());
                assertTrue(((List<?>) decoded.get("BL")).contains("com.example.rollback"));
            } finally {
                retry.destroy();
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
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

    private static void deliverFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] payload,
            boolean expectReply,
            String responseTo) throws Exception {
        long expiry = expectReply ? AppSyncConduitCodec.expiryForUnixMillis(System.currentTimeMillis(), 120L) : 0L;
        try (NormalLinkIdsSessionBridge.Output fromWatch =
                     loop.watchBridge.sendAppSyncConduit(false, payload, expiry, expectReply, responseTo)) {
            for (byte[] ertmFrame : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static IdsModernSessionCoordinator.SessionEvent findWatchDataEvent(
            List<IdsModernSessionCoordinator.SessionEvent> events, int expectedType) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (AppSyncConduitCodec.TOPIC.equals(ev.topic)
                    && ev.command == IdsSocketPairCodec.COMMAND_DICTIONARY) {
                byte[] payload = ev.payload();
                try {
                    if (AppSyncConduitCodec.peekMessageType(payload) == expectedType) {
                        return ev;
                    }
                } catch (IllegalArgumentException ignored) {
                } finally {
                    Arrays.fill(payload, (byte) 0);
                }
            }
        }
        return null;
    }

    private static WatchAppCatalogCodec.Snapshot lastPublishedSnapshot(String stdout) {
        WatchAppCatalogCodec.Snapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAppCatalogCodec.BRIDGE_PREFIX)) {
                latest = WatchAppCatalogCodec.decodeJson(line.substring(WatchAppCatalogCodec.BRIDGE_PREFIX.length()));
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

    /** Full bidirectional Phone <-> Watch NormalLinkIdsSessionBridge (ERTM + ESP + NetworkRelay + IDS). */
    private static final class FullLoopback implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final NormalLinkIdsSessionBridge watchBridge;

        private FullLoopback(NormalLinkIdsSessionBridge phoneBridge, NormalLinkIdsSessionBridge watchBridge) {
            this.phoneBridge = phoneBridge;
            this.watchBridge = watchBridge;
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

                FullLoopback result = new FullLoopback(phone, watch);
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
