package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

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
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * Protocol-runtime integration tests for Track 1:
 * <ul>
 *   <li>{@code ProtocolHost.queueStructuredRequest} routing for {@code PAIRED_UNLOCK_SETUP_PROMPT:}
 *       and {@code PHONE_UNLOCKS_WATCH:} (109 -> Class A, plain -> continuity.auth).</li>
 *   <li>{@code ModernIdsAppServiceBridge} outbound gating and tracker registration for
 *       {@code PAIRED_UNLOCK_SETUP_PROMPT:} (responseType=203) and {@code PHONE_UNLOCKS_WATCH:}.</li>
 *   <li>Inbound {@code com.apple.private.alloy.pairedunlock} type 203 ({@code response=true/false})
 *       emitting {@code PAIRED_UNLOCK_SETUP_RESULT:ok|failed} without requiring an unexpired 60s
 *       tracker slot, gated on {@code operationalSnapshotPublished && watchUnlock.encrypted()}.</li>
 *   <li>Inbound {@code com.apple.mobiletimerd / MTAlarms} backup gated on
 *       {@code prefOwner != null && operationalSnapshotPublished}, emitting {@code WATCH_ALARM_HINT}
 *       and {@code WATCH_ALARM_ACTION:...} with zero alarm label leaks.</li>
 * </ul>
 */
public final class PhoneUnlocksWatchAndAlarmRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";
    private static final String ALARM_UUID = "581C129D-0000-4000-8000-000000000001";

    @Test
    public void protocolHostRoutesSetupPromptAndPhoneUnlocksWatchAndRejectsGetState() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        byte[] sealed109 = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[16], "sed", new byte[32]));
        try {
            long deadline = BridgeClock.elapsedRealtime() + 60_000L;

            // PAIRED_UNLOCK_SETUP_PROMPT:2 -> pairedunlock type 100
            var reqPrompt = new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline, NativePairedUnlockAction.setupPromptCommand(2));
            ProtocolHost.queueStructuredRequest(reqPrompt, queue);
            var outPrompt = queue.remove();
            try {
                assertEquals(NativePairedUnlockAction.TOPIC, outPrompt.topic);
                assertEquals(NativePairedUnlockAction.START_REMOTE_ACTION, outPrompt.protobufType);
                assertFalse(outPrompt.dataFrame);
                assertArrayEquals(new byte[]{8, 4, 16, 2}, outPrompt.payload);
            } finally {
                outPrompt.destroy();
            }

            // PHONE_UNLOCKS_WATCH:109:<sealed> -> continuity.auth.classa type 109
            String cmd109 = NativePhoneUnlocksWatch.command(
                    NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, sealed109);
            var req109 = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, cmd109);
            ProtocolHost.queueStructuredRequest(req109, queue);
            var out109 = queue.remove();
            try {
                assertEquals(NativeAutoUnlockEnvelope.TOPIC, out109.topic);
                assertEquals(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, out109.protobufType);
                assertFalse(out109.dataFrame);
                assertArrayEquals(sealed109, out109.payload);
            } finally {
                out109.destroy();
            }

            // PHONE_UNLOCKS_WATCH:111:<relock> -> continuity.auth type 111
            String cmd111 = NativePhoneUnlocksWatch.command(
                    NativePhoneUnlocksWatch.RELOCK, new byte[]{8, 1});
            var req111 = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, cmd111);
            ProtocolHost.queueStructuredRequest(req111, queue);
            var out111 = queue.remove();
            try {
                assertEquals(NativePairedUnlockStatus.TOPIC, out111.topic);
                assertEquals(NativePhoneUnlocksWatch.RELOCK, out111.protobufType);
                assertFalse(out111.dataFrame);
                assertArrayEquals(new byte[]{8, 1}, out111.payload);
            } finally {
                out111.destroy();
            }

            // PAIRED_UNLOCK_GET_STATE rejected at request construction!
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline, "PAIRED_UNLOCK_GET_STATE"));

            // Cleartext 109 rejected at request construction!
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline,
                    NativePhoneUnlocksWatch.COMMAND_PREFIX + "109:"
                            + Base64.getEncoder().encodeToString(new byte[]{8, 1})));
            assertTrue(queue.isEmpty());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            Arrays.fill(sealed109, (byte) 0);
        }
    }

    @Test
    public void modernBridgeGatesOutboundAndEmitsPairedUnlockSetupResultWithoutTrackerSlot() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-puw-runtime-");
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
            // watchUnlock NOT encrypted yet -> outbound prompt and inbound 203 must be gated!

            List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // 1. Unencrypted link refuses outbound setup prompt and relock.
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                            BridgeClock.elapsedRealtime() + 20_000L,
                            NativePairedUnlockAction.setupPromptCommand(0)),
                    outbound);
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                            BridgeClock.elapsedRealtime() + 20_000L,
                            NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.RELOCK, new byte[]{8, 1})),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Unencrypted link must not transmit unlock commands", watchReceived.isEmpty());

            // 2. Unencrypted link ignores inbound 203.
            byte[] ok203 = new AppleKeychainWire().number(1, 100).number(2, 1).bytes();
            deliverProtobufFromWatch(loop, session, runner,
                    NativePairedUnlockAction.TOPIC, NativePairedUnlockAction.REQUEST_COMPLETED, false, ok203);
            assertFalse("Unencrypted link must not emit setup result",
                    captured.toString(StandardCharsets.UTF_8).contains(NativePairedUnlockAction.RESULT_PREFIX));

            // 3. Encrypt watchUnlock session -> outbound prompt succeeds and registers responseType=203.
            session.watchUnlock.encryptionStarted(session.connectionHandle);
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                            BridgeClock.elapsedRealtime() + 20_000L,
                            NativePairedUnlockAction.setupPromptCommand(2)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertEquals(1, watchReceived.size());
            assertEquals(NativePairedUnlockAction.TOPIC, watchReceived.get(0).topic);
            assertEquals(NativePairedUnlockAction.START_REMOTE_ACTION, watchReceived.get(0).protobufType);
            String promptMsgId = watchReceived.get(0).messageUuid;
            assertTrue("Tracker must expect responseType=203",
                    ProtocolHost.OPERATIONAL_REQUESTS.expectsResponse(
                            NativePairedUnlockAction.TOPIC, promptMsgId,
                            NativePairedUnlockAction.REQUEST_COMPLETED, BridgeClock.elapsedRealtime()));

            // 4. Outbound PHONE_UNLOCKS_WATCH:109:<sealed> succeeds over Class A.
            byte[] sealed109 = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[16], "sed", new byte[32]));
            try {
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                                BridgeClock.elapsedRealtime() + 20_000L,
                                NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, sealed109)),
                        outbound);
                runner.drainOutboundAppMessages(0x41);
                flushPendingNormalFrames(session);
                assertEquals(2, watchReceived.size());
                assertEquals(NativeAutoUnlockEnvelope.TOPIC, watchReceived.get(1).topic);
                assertEquals(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, watchReceived.get(1).protobufType);
            } finally {
                Arrays.fill(sealed109, (byte) 0);
            }

            // 5. Inbound 203 with response=false AND NO matching tracker slot still emits ok!
            captured.reset();
            deliverProtobufFromWatch(loop, session, runner,
                    NativePairedUnlockAction.TOPIC, NativePairedUnlockAction.REQUEST_COMPLETED, false, ok203);
            String outOk = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected PAIRED_UNLOCK_SETUP_RESULT:ok, got:\n" + outOk,
                    outOk.contains("PAIRED_UNLOCK_SETUP_RESULT:ok"));

            // 6. Inbound 203 with response=true and NSError emits failed without leaking description!
            captured.reset();
            byte[] archivedError = AppleBinaryPropertyList.encode(Map.of(
                    "NSDomain", "com.apple.pairedunlock",
                    "NSCode", 7L,
                    "NSLocalizedDescription", "PrivateWatchOwnerName"));
            byte[] fail203 = new AppleKeychainWire()
                    .number(1, 100).number(2, 0).data(3, archivedError).bytes();
            deliverProtobufFromWatch(loop, session, runner,
                    NativePairedUnlockAction.TOPIC, NativePairedUnlockAction.REQUEST_COMPLETED, true, fail203);
            String outFail = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected PAIRED_UNLOCK_SETUP_RESULT:failed, got:\n" + outFail,
                    outFail.contains("PAIRED_UNLOCK_SETUP_RESULT:failed"));
            assertFalse("Error description must NEVER leak to stdout", outFail.contains("PrivateWatchOwnerName"));

            // 7. Inbound continuity.auth.classa type 1009 forwards via BRIDGE_APPLICATION_V1:.
            captured.reset();
            byte[] sealed1009 = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[16], "sed", new byte[32]));
            IdsSocketPairCodec.ProtobufMessage env1009 = new IdsSocketPairCodec.ProtobufMessage(
                    99, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, null, UUID.randomUUID().toString(),
                    NativeAutoUnlockEnvelope.TOPIC, NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST, false,
                    sealed1009, null);
            try {
                IdsModernSessionCoordinator.SessionEvent ev1009 = IdsModernSessionCoordinator.SessionEvent.protobuf(
                        IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                        1,
                        IdsUtunConnectionName.defaultPaired(
                                IdsUtunConnectionName.PRIORITY_URGENT, IdsUtunConnectionName.PROTECTION_CLASS_C),
                        NativeAutoUnlockEnvelope.TOPIC,
                        env1009);
                runner.appServices.handleIncomingProtobufEvent(ev1009);
            } finally {
                env1009.destroy();
                Arrays.fill(sealed1009, (byte) 0);
            }
            String out1009 = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected BRIDGE_APPLICATION_V1 for 1009",
                    out1009.contains(BridgeApplicationEventCodec.PREFIX));
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord rec : trackedRecords) rec.destroy();
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void modernBridgeEmitsWatchAlarmHintAndActionOnlyWhenOperationalAndAuthenticated() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-alarm-runtime-");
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

        long now = System.currentTimeMillis();
        var snoozed = new HashMap<String, Object>();
        snoozed.put("MTAlarmID", ALARM_UUID);
        snoozed.put("MTAlarmTitle", "Confidential Alarm Label");
        snoozed.put("MTAlarmSnoozeFireDate",
                new AppleBinaryPropertyList.CocoaDate(((now + 540_000L) - 978_307_200_000L) / 1000.0));
        snoozed.put("MTAlarmLastModifiedDate",
                new AppleBinaryPropertyList.CocoaDate(((now - 1_000L) - 978_307_200_000L) / 1000.0));
        byte[] alarmBackup = encodeBackupProto(
                WatchAlarmChangeHint.DOMAIN,
                WatchAlarmChangeHint.ALARMS_KEY,
                AppleBinaryPropertyList.encode(Map.of("MTAlarms", List.of(Map.of("$MTAlarm", snoozed)))));

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = false;

            // 1. Pre-operational (operationalSnapshotPublished=false): must NOT emit alarm hint/action!
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, false, alarmBackup);
            String beforeReady = captured.toString(StandardCharsets.UTF_8);
            assertFalse("Must not emit WATCH_ALARM_HINT before operationalSnapshotPublished",
                    beforeReady.contains(WatchAlarmChangeHint.OUTPUT_HINT));
            assertFalse("Must not emit WATCH_ALARM_ACTION before operationalSnapshotPublished",
                    beforeReady.contains(WatchAlarmChangeHint.OUTPUT_ACTION));

            // 2. Operational + authenticated pair: emits WATCH_ALARM_HINT + WATCH_ALARM_ACTION:SNOOZED:...
            runner.operationalSnapshotPublished = true;
            captured.reset();
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, false, alarmBackup);
            String readyOut = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected WATCH_ALARM_HINT, got:\n" + readyOut,
                    readyOut.contains(WatchAlarmChangeHint.OUTPUT_HINT));
            assertTrue("Expected WATCH_ALARM_ACTION:SNOOZED:" + ALARM_UUID + ":, got:\n" + readyOut,
                    readyOut.contains("WATCH_ALARM_ACTION:SNOOZED:" + ALARM_UUID + ":"));
            assertFalse("Alarm label must NEVER appear in stdout",
                    readyOut.contains("Confidential"));

            // 3. Unauthenticated (idsControlReadyObserved=false -> prefOwner==null): must NOT emit!
            runner.idsControlReadyObserved = false;
            captured.reset();
            deliverProtobufFromWatch(loop, session, runner,
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, false, alarmBackup);
            String unauthOut = captured.toString(StandardCharsets.UTF_8);
            assertFalse("Must not emit WATCH_ALARM_HINT when prefOwner is null",
                    unauthOut.contains(WatchAlarmChangeHint.OUTPUT_HINT));
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord rec : trackedRecords) rec.destroy();
            deleteTempTree(filesRoot);
        }
    }

    // ---- Loopback helpers (same pattern as WatchAppPreferencesProtocolRuntimeTest) ----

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

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId, List<PairingSessionRecord> track) {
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

    private static void deliverProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String topic,
            int protobufType,
            boolean response,
            byte[] payload) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        IdsModernSessionCoordinator.MessageMetadata meta = response
                ? watchIds.applicationMessages.nextResponseToIdentifier(UUID.randomUUID().toString())
                : watchIds.applicationMessages.nextOneWay();
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.appSender.sendApplicationProtobuf(
                topic, meta, protobufType, response, payload)) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
                byte[] ipv6 = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH RX");
                    }
                } finally {
                    Arrays.fill(ipv6, (byte) 0);
                    if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
                }
            }
        }
        flushPendingNormalFrames(session);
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

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static byte[] encodeBackupProto(String domain, String key, byte[] value) {
        var out = new ByteArrayOutputStream();
        writeLenField(out, 2, domain.getBytes(StandardCharsets.UTF_8));
        var entry = new ByteArrayOutputStream();
        writeLenField(entry, 1, key.getBytes(StandardCharsets.UTF_8));
        writeLenField(entry, 2, value);
        writeLenField(out, 3, entry.toByteArray());
        return out.toByteArray();
    }

    private static void writeLenField(ByteArrayOutputStream out, int field, byte[] value) {
        out.write((field << 3) | 2);
        int len = value.length;
        while (len >= 0x80) {
            out.write((len & 0x7f) | 0x80);
            len >>>= 7;
        }
        out.write(len);
        out.writeBytes(value);
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) System.clearProperty(key);
        else System.setProperty(key, previous);
    }

    private static void deleteTempTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        List<Path> paths = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            walk.forEach(paths::add);
        }
        paths.sort(java.util.Comparator.reverseOrder());
        for (Path p : paths) {
            Files.deleteIfExists(p);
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
