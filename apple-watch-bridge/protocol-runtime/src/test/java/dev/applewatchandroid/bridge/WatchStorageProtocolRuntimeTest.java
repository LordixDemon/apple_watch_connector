package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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
 * End-to-end runtime integration tests for Phase M2 Watch Storage usage refresh,
 * request coalescing, purge error vs success handling (zero premature completion),
 * automatic post-purge follow-up refresh, and pre-operational/unactivated fail-closed gates.
 */
public final class WatchStorageProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";

    @Test
    public void desktopAndStructuredCommandsRouteWatchStorageWith60SecondTimeout() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        try {
            long beforeMs = BridgeClock.elapsedRealtime();
            UUID reqRefresh = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqRefresh + ":REQUEST_WATCH_STORAGE", queue));
            ProtocolHost.OutboundAppMessage m1 = queue.remove();
            assertEquals(NanoSystemSettingsDiagnostics.TOPIC, m1.topic);
            assertEquals(NanoSystemSettingsDiagnostics.USAGE_REQUEST, m1.protobufType);
            assertFalse(m1.dataFrame);
            assertEquals(0, m1.payload.length);
            assertEquals(reqRefresh, m1.request.id());
            assertTrue("Expected 60s timeout for storage scan", m1.request.deadlineMs() - beforeMs >= 55_000L);

            UUID reqPurge = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqPurge + ":PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic",
                    queue));
            ProtocolHost.OutboundAppMessage m2 = queue.remove();
            assertEquals(NanoSystemSettingsDiagnostics.TOPIC, m2.topic);
            assertEquals(NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST, m2.protobufType);
            assertFalse(m2.dataFrame);
            assertEquals(0, m2.payload.length);
            assertEquals("PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic", m2.request.command());

            // Malformed bundle ID must be rejected eagerly and never queued.
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":PURGE_WATCH_STORAGE_CACHE:../evil",
                    queue));
            assertTrue(queue.isEmpty());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void preOperationalAndUnactivatedSessionsRejectStorageCommandsAndIgnoreInboundStorageFrames() throws Exception {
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
            // activePairingSessionRecord is null -> OperationalSessionPolicy.requireMatchingActivatedPair MUST reject!

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            UUID reqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(reqId, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchStorageCodec.COMMAND_REFRESH),
                    outbound);
            session.idsSession.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Unactivated session must not transmit NSS usage request", watchReceived.isEmpty());

            // Pre-operational inbound NSS types 2 and 4 must not touch nssDiagnostics or throw.
            session.idsSession.operationalSnapshotPublished = false;
            deliverNssProtobufFromWatch(loop, session, session.idsSession,
                    NanoSystemSettingsDiagnostics.USAGE_RESPONSE, new byte[]{8, 100}, UUID.randomUUID().toString());
            deliverNssProtobufFromWatch(loop, session, session.idsSession,
                    NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE, new byte[0], UUID.randomUUID().toString());
            assertNull(session.idsSession.watchStorageSession);
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void runtimeUsageCoalescingPurgeErrorFailClosedPurgeSuccessFollowUpAndCleanup() throws Exception {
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
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Two concurrent REQUEST_WATCH_STORAGE commands -> single NSS type=1 transmitted (coalesced!).
            UUID req1 = UUID.randomUUID();
            UUID req2 = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(req1, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchStorageCodec.COMMAND_REFRESH),
                    outbound);
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(req2, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchStorageCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> usageReqs = findWatchProtobufs(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.USAGE_REQUEST);
            assertEquals("Concurrent storage refreshes must coalesce to 1 NSS type=1 send", 1, usageReqs.size());
            String usageMsgUuid = usageReqs.get(0).messageUuid;
            assertNotNull(usageMsgUuid);

            // 2. Watch replies with NSSUsageRespMsg (type=2) -> both req1 & req2 reach APP_RESPONSE_RECEIVED.
            byte[] usagePayload1 = encodeUsageProto(32_000_000_000L, 12_000_000_000L, 20_000_000_000L, 50_000_000L);
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.USAGE_RESPONSE, usagePayload1, usageMsgUuid);

            String outAfterUsage = captured.toString(StandardCharsets.UTF_8);
            WatchStorageCodec.Snapshot snap1 = lastPublishedStorageSnapshot(outAfterUsage);
            assertNotNull("Expected BRIDGE_STORAGE_V1 snapshot on stdout", snap1);
            assertEquals(1L, snap1.revision());
            assertEquals(32_000_000_000L, snap1.capacityBytes());
            assertEquals(2, snap1.apps().size());
            assertTrue(snap1.canPurge("com.apple.NanoMusic"));
            assertFalse(snap1.canPurge("com.apple.NanoPhotos"));
            assertTrue("First coalesced refresh must reach APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterUsage, req1, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertTrue("Second coalesced refresh must reach APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterUsage, req2, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // 3. Existing NSS ABOUT (type 5 -> 6) continues working cleanly on the same topic!
            watchReceived.clear();
            UUID aboutReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(aboutReqId, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, "REQUEST_DEVICE_ABOUT"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> aboutReqs = findWatchProtobufs(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.ABOUT_REQUEST);
            assertEquals(1, aboutReqs.size());
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ABOUT_RESPONSE, new byte[]{40, 88, 48, 1}, aboutReqs.get(0).messageUuid);
            assertTrue("ABOUT request must still reach APP_RESPONSE_RECEIVED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8),
                            aboutReqId, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // 4. Purge on non-purgeable app fails closed (FAILED, no NSS type=3 sent).
            watchReceived.clear();
            UUID badPurgeReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(badPurgeReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L,
                            "PURGE_WATCH_STORAGE_CACHE:com.apple.NanoPhotos"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Non-purgeable app must not emit NSS type=3",
                    findWatchProtobufs(watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                            NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST).isEmpty());
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8),
                    badPurgeReq, BridgeCommandCodec.Stage.FAILED));

            // 5. Purge on purgeable app returns NSError -> MUST complete as FAILED (NEVER premature APP_RESPONSE_RECEIVED!),
            // publish lastPurgeError, and emit NO follow-up NSS type=1!
            watchReceived.clear();
            UUID errPurgeReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(errPurgeReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L,
                            "PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> purgeReqs1 = findWatchProtobufs(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST);
            assertEquals(1, purgeReqs1.size());
            watchReceived.clear();
            byte[] errorRespPayload = protoBytesField(1, encodeArchivedNsError("NSSErrorDomain", 13L));
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE, errorRespPayload, purgeReqs1.get(0).messageUuid);

            String outAfterPurgeErr = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Purge error MUST complete request as FAILED",
                    hasStatus(outAfterPurgeErr, errPurgeReq, BridgeCommandCodec.Stage.FAILED));
            assertFalse("Purge error MUST NEVER prematurely emit APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterPurgeErr, errPurgeReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            WatchStorageCodec.Snapshot snapErr = lastPublishedStorageSnapshot(outAfterPurgeErr);
            assertNotNull(snapErr);
            assertEquals(2L, snapErr.revision());
            assertNotNull(snapErr.lastPurgeError());
            assertEquals("com.apple.NanoMusic", snapErr.lastPurgeError().bundleId());
            assertEquals(13L, snapErr.lastPurgeError().code());
            assertTrue("Purge error must not trigger automatic follow-up refresh",
                    findWatchProtobufs(watchReceived, NanoSystemSettingsDiagnostics.TOPIC,
                            NanoSystemSettingsDiagnostics.USAGE_REQUEST).isEmpty());

            // 6. Retry purge succeeds (empty 0-byte NSS type=4) -> APP_RESPONSE_RECEIVED, clears lastPurgeError,
            // AND automatically emits coalesced follow-up NSS type=1!
            watchReceived.clear();
            UUID okPurgeReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(okPurgeReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L,
                            "PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            List<IdsModernSessionCoordinator.SessionEvent> purgeReqs2 = findWatchProtobufs(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST);
            assertEquals(1, purgeReqs2.size());
            watchReceived.clear();
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE, new byte[0], purgeReqs2.get(0).messageUuid);

            String outAfterPurgeOk = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Successful purge must reach APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterPurgeOk, okPurgeReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            WatchStorageCodec.Snapshot snapClearedErr = lastPublishedStorageSnapshot(outAfterPurgeOk);
            assertNotNull(snapClearedErr);
            assertEquals(3L, snapClearedErr.revision());
            assertNull("Successful purge must immediately clear stale lastPurgeError", snapClearedErr.lastPurgeError());

            List<IdsModernSessionCoordinator.SessionEvent> followUpUsageReqs = findWatchProtobufs(
                    watchReceived, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.USAGE_REQUEST);
            assertEquals("Successful purge must trigger 1 automatic follow-up NSS type=1 refresh",
                    1, followUpUsageReqs.size());

            // 7. Watch answers follow-up NSS type=1 with updated post-purge sizes -> rev 4 published!
            byte[] usagePayload2 = encodeUsageProto(32_000_000_000L, 11_950_000_000L, 20_050_000_000L, 0L);
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.USAGE_RESPONSE, usagePayload2, followUpUsageReqs.get(0).messageUuid);
            WatchStorageCodec.Snapshot snapAfterFollowUp =
                    lastPublishedStorageSnapshot(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(snapAfterFollowUp);
            assertEquals(4L, snapAfterFollowUp.revision());
            assertEquals(20_050_000_000L, snapAfterFollowUp.availableBytes());

            // 8. Cleanup resets watchStorageSession to null.
            runner.cleanup();
            assertNull(runner.watchStorageSession);
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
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

    private static byte[] encodeUsageProto(long capacity, long used, long available, long musicPurgeable) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeFieldVarint(out, 1, used);
        writeFieldVarint(out, 2, available);
        writeFieldVarint(out, 5, 1L);
        writeFieldVarint(out, 6, 0L);

        ByteArrayOutputStream musicSize = new ByteArrayOutputStream();
        writeFieldVarint(musicSize, 1, 5_000_000L);
        writeFieldVarint(musicSize, 2, 100_000_000L);
        writeFieldVarint(musicSize, 3, musicPurgeable);
        ByteArrayOutputStream musicApp = new ByteArrayOutputStream();
        writeFieldString(musicApp, 1, "Music");
        writeFieldString(musicApp, 2, "com.apple.NanoMusic");
        writeFieldString(musicApp, 3, "1.0");
        writeFieldString(musicApp, 4, "Apple Inc.");
        writeFieldVarint(musicApp, 5, 1L);
        writeFieldBytes(musicApp, 6, musicSize.toByteArray());
        writeFieldBytes(out, 26, musicApp.toByteArray());

        ByteArrayOutputStream photosSize = new ByteArrayOutputStream();
        writeFieldVarint(photosSize, 1, 2_000_000L);
        writeFieldVarint(photosSize, 2, 10_000_000L);
        writeFieldVarint(photosSize, 3, 25_000_000L);
        ByteArrayOutputStream photosApp = new ByteArrayOutputStream();
        writeFieldString(photosApp, 1, "Photos");
        writeFieldString(photosApp, 2, "com.apple.NanoPhotos");
        writeFieldVarint(photosApp, 5, 0L);
        writeFieldBytes(photosApp, 6, photosSize.toByteArray());
        writeFieldBytes(out, 26, photosApp.toByteArray());

        ByteArrayOutputStream catSize = new ByteArrayOutputStream();
        writeFieldVarint(catSize, 1, 7_000_000L);
        writeFieldVarint(catSize, 2, 110_000_000L);
        writeFieldVarint(catSize, 3, musicPurgeable + 25_000_000L);
        ByteArrayOutputStream cat = new ByteArrayOutputStream();
        writeFieldString(cat, 1, "Apps");
        writeFieldString(cat, 2, "CAT_APPS");
        writeFieldBytes(cat, 3, catSize.toByteArray());
        writeFieldBytes(out, 27, cat.toByteArray());

        writeFieldVarint(out, 28, capacity);
        return out.toByteArray();
    }

    private static byte[] encodeArchivedNsError(String domain, long code) {
        Map<String, Object> classDict = new LinkedHashMap<>();
        classDict.put("$classname", "NSError");
        classDict.put("$classes", List.of("NSError", "NSObject"));
        Map<String, Object> errDict = new LinkedHashMap<>();
        errDict.put("$class", new AppleBinaryPropertyList.Uid(3));
        errDict.put("NSDomain", new AppleBinaryPropertyList.Uid(2));
        errDict.put("NSCode", code);
        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$version", 100_000L);
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", List.of("$null", errDict, domain, classDict));
        return AppleBinaryPropertyList.encode(archive);
    }

    private static byte[] protoBytesField(int field, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeFieldBytes(out, field, value);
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
            for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
                byte[] ipv6 = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH NSS RX");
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

    private static WatchStorageCodec.Snapshot lastPublishedStorageSnapshot(String stdout) {
        WatchStorageCodec.Snapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchStorageCodec.BRIDGE_PREFIX)) {
                latest = WatchStorageCodec.decodeJson(line.substring(WatchStorageCodec.BRIDGE_PREFIX.length()));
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
