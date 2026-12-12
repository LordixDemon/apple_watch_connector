package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/**
 * Protocol-runtime tests for Phase 1 notification reliability:
 * compat21 aliased AppAck recovery for BULLETIN_SETTINGS_SERVICE,
 * priority delivery of TYPE_ACK_INITIAL_SEQUENCE when outboundAppMessages is saturated,
 * and inbound BULLETIN_SETTINGS_SERVICE forwarding via BRIDGE_APPLICATION_V1: to BridgeIpcDispatcher.
 */
public final class NotificationProtocolRuntimeTest {
    private static final String LOCAL_IDS_UUID = "20314253-6475-8697-a8b9-cadbecfd0e1f";
    private static final String PEER_IDS_UUID = "11111111-2222-4333-8444-555555555555";

    private static HalTransportSession newSession(LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        BluetoothController noop = new BluetoothController() {
            @Override public void initialize(Callbacks callbacks) {}
            @Override public void sendHciCommand(byte[] command) {}
            @Override public void sendAclData(byte[] packet) {}
            @Override public void close() throws IOException {}
        };
        return new HalTransportSession(
                noop,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                outbound,
                false,
                null);
    }

    @Test
    public void bulletinSettingsCompat21AliasedAppAckCompletesOperationalTracker() throws Exception {
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_LEGACY_S3)) {
            List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
            var tracker = new OperationalRequestTracker(16, statuses::add);
            UUID epoch = tracker.newEpoch();

            byte[] sectionInfoPayload = new BulletinDistributorCodec.SetSectionInfoRequest(
                    new BulletinDistributorCodec.SectionInfo("com.whatsapp", "WhatsApp", true, null)).encode();
            String command = "SEND_SECTION_INFO:" + BridgeBase64.encodeToString(sectionInfoPayload, BridgeBase64.NO_WRAP);
            var req = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 60_000, command);
            assertTrue(tracker.accept(req, 10, () -> true));

            String messageUuid;
            try (var sent = pair.phoneBridge.sendApplicationProtobuf(
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_SECTION_INFO,
                    sectionInfoPayload)) {
                messageUuid = sent.idsEvents().stream()
                        .filter(e -> e.type == IdsModernSessionCoordinator.EventType.PROTOBUF_SENT
                                && IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(e.topic))
                        .findFirst().orElseThrow().messageUuid;
                tracker.idsQueued(req, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, messageUuid,
                        OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            }

            // WatchOS 10 compat21 echoes an AppAck with an aliased streamId (no topic string).
            var aliasedAck = new IdsSocketPairCodec.AppAckMessage(12, 1, messageUuid, null);
            byte[] ackFrame = IdsSocketPairCodec.encodeAppAck(aliasedAck);
            try (var output = injectDataFrame(pair.phoneBridge.ids(), ackFrame)) {
                var ackEvent = output.events().stream()
                        .filter(e -> e.type == IdsModernSessionCoordinator.EventType.APP_ACK_RECEIVED)
                        .findFirst().orElseThrow();
                assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, ackEvent.topic);
                assertEquals(messageUuid, ackEvent.peerResponseIdentifier);

                tracker.appAck(ackEvent.topic, ackEvent.peerResponseIdentifier, 25);
                assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED,
                        statuses.get(statuses.size() - 1).stage());
            } finally {
                aliasedAck.destroy();
                Arrays.fill(ackFrame, (byte) 0);
            }
        }
    }

    @Test
    public void initialSequenceAckNeverDropsWhenOutboundAppMessagesIsFullAndDrainsFirst() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = newSession(regularQueue);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_26_6)) {
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            List<String> sentOrder = new ArrayList<>();
            List<byte[]> sentFrames = new ArrayList<>();
            pair.phoneBridge.ids().setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                if ("protobuf".equals(kind)) {
                    sentOrder.add(topic + ":" + type);
                    sentFrames.add(frame.clone());
                }
            });

            // Saturate all 32 slots of outboundAppMessages with regular bulletins.
            byte[] dummyBulletin = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                    "Burst", "Body", "com.chat", "Chat", false);
            for (int i = 0; i < 32; i++) {
                assertTrue(regularQueue.offer(new ProtocolHost.OutboundAppMessage(
                        IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_ADD_BULLETIN,
                        dummyBulletin)));
            }
            assertEquals(0, regularQueue.remainingCapacity());

            // Watch sends fresh inbound events with trailer state=1 on BOTH distributor and settings topics,
            // requiring TYPE_ACK_INITIAL_SEQUENCE (12) replies while regularQueue is completely full!
            UUID watchBulletinSession = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
            UUID watchSettingsSession = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
            byte[] dismissWire = BulletinDistributorCodec.packWithTrailer(
                    new BulletinDistributorCodec.DismissActionRequest("PUB-1", "REC-1", "com.chat").encode(),
                    watchBulletinSession, 1, true, 1);
            byte[] settingsWire = BulletinDistributorCodec.packWithTrailer(
                    new BulletinDistributorCodec.RemoveSectionRequest("com.chat").encode(),
                    watchSettingsSession, 1, true, 1);

            try (var e1 = inboundProtobufEvent(
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_DISMISS_ACTION, false, dismissWire);
                 var e2 = inboundProtobufEvent(
                         IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, settingsWire)) {
                session.idsSession.appServices.handleIncomingProtobufEvent(e1);
                session.idsSession.appServices.handleIncomingProtobufEvent(e2);
            }

            // Both priority sequence ACKs MUST be queued without dropping any of the 32 regular messages!
            assertEquals(2, session.priorityOutboundAppMessages.size());
            assertEquals(32, regularQueue.size());

            // Drain outbound messages: BOTH sequence ACKs must transmit FIRST, ahead of all 32 bulletins!
            session.idsSession.appServices.drainOutboundAppMessages(0x41);
            assertEquals(0, session.priorityOutboundAppMessages.size());
            assertEquals(0, regularQueue.size());
            assertEquals(34, sentOrder.size());
            assertEquals(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE + ":" + BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE,
                    sentOrder.get(0));
            assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE + ":" + BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE,
                    sentOrder.get(1));
            for (int i = 2; i < 34; i++) {
                assertEquals(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE + ":" + BulletinDistributorCodec.TYPE_ADD_BULLETIN,
                        sentOrder.get(i));
            }

            // Verify exact InitialSequenceAck session UUIDs inside the transmitted priority frames.
            var ack0 = decodeSequenceAckFromIdsFrame(sentFrames.get(0));
            var ack1 = decodeSequenceAckFromIdsFrame(sentFrames.get(1));
            assertEquals(watchBulletinSession, ack0.sessionId());
            assertEquals(Integer.valueOf(1), ack0.state());
            assertEquals(watchSettingsSession, ack1.sessionId());
            assertEquals(Integer.valueOf(1), ack1.state());
            sentFrames.forEach(frame -> Arrays.fill(frame, (byte) 0));
        } finally {
            session.cleanup();
        }
    }

    @Test
    public void inboundBulletinSettingsEventsForwardOverBridgeIpcAndDecodeViaDispatcher() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = newSession(regularQueue);
        UUID watchSettingsSession = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");

        byte[] alertWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                        BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.whatsapp", false).encode(),
                watchSettingsSession, 1, true, 1);
        byte[] groupWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                        BulletinDistributorCodec.GROUPING_BY_APP, "com.whatsapp").encode(),
                watchSettingsSession, 2, false, 0);
        byte[] soundWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsSoundRequest(
                        BulletinDistributorCodec.SOUND_OFF, "com.whatsapp").encode(),
                watchSettingsSession, 3, false, 0);
        byte[] criticalWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                        BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med").encode(),
                watchSettingsSession, 4, false, 0);
        byte[] removeWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.RemoveSectionRequest("com.legacy").encode(),
                watchSettingsSession, 5, false, 0);
        byte[] sectionRespWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetSectionInfoResponse().encode(),
                watchSettingsSession, 6, false, 0);
        byte[] missingTrailerWire = new BulletinDistributorCodec.RemoveSectionRequest("com.forged").encode();

        List<String> bridgeLines = new ArrayList<>();
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            try (var e1 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false, alertWire);
                 var e1Dup = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false, alertWire);
                 var e2 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false, groupWire);
                 var e3 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, false, soundWire);
                 var e4 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, false, criticalWire);
                 var e5 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, removeWire);
                 var e6 = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_SET_SECTION_INFO, true, sectionRespWire);
                 var bad = inboundProtobufEvent(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                         BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, missingTrailerWire)) {
                session.idsSession.appServices.handleIncomingProtobufEvent(e1);
                session.idsSession.appServices.handleIncomingProtobufEvent(e1Dup); // duplicate seq=1 ignored!
                session.idsSession.appServices.handleIncomingProtobufEvent(e2);
                session.idsSession.appServices.handleIncomingProtobufEvent(e3);
                session.idsSession.appServices.handleIncomingProtobufEvent(e4);
                session.idsSession.appServices.handleIncomingProtobufEvent(e5);
                session.idsSession.appServices.handleIncomingProtobufEvent(e6);
                session.idsSession.appServices.handleIncomingProtobufEvent(bad); // missing trailer rejected!
            }
        } finally {
            System.setOut(originalOut);
            session.cleanup();
        }

        for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
            if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
                bridgeLines.add(line.substring(BridgeApplicationEventCodec.PREFIX.length()));
            }
        }
        // Exactly 6 fresh valid settings events forwarded (duplicate + missing-trailer dropped).
        assertEquals(6, bridgeLines.size());

        List<String> observed = new ArrayList<>();
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        var listener = new BridgeIpcDispatcher.OnNotificationSettingsListener() {
            @Override public void onSetSectionInfoResponse() { observed.add("resp"); }
            @Override public void onSectionRemoved(String sectionId) { observed.add("remove:" + sectionId); }
            @Override public void onAlertLevelChanged(String sectionId, int level, boolean mirror) {
                observed.add("alert:" + sectionId + ":" + level + ":" + mirror);
            }
            @Override public void onGroupingChanged(String sectionId, int grouping) {
                observed.add("group:" + sectionId + ":" + grouping);
            }
            @Override public void onSoundChanged(String sectionId, int sound) {
                observed.add("sound:" + sectionId + ":" + sound);
            }
            @Override public void onCriticalAlertChanged(String sectionId, int critical) {
                observed.add("critical:" + sectionId + ":" + critical);
            }
        };
        dispatcher.addNotificationSettingsListener(listener);
        try {
            for (String b64 : bridgeLines) {
                byte[] frame = BridgeBase64.decode(b64, BridgeBase64.NO_WRAP);
                try (var appEvent = BridgeApplicationEventCodec.decode(frame)) {
                    assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, appEvent.topic);
                    dispatcher.dispatchApplicationMessage(appEvent);
                }
            }
        } finally {
            dispatcher.removeNotificationSettingsListener(listener);
        }

        assertEquals(List.of(
                "alert:com.whatsapp:1:false",
                "group:com.whatsapp:1",
                "sound:com.whatsapp:0",
                "critical:com.med:2",
                "remove:com.legacy",
                "resp"
        ), observed);
    }

    @Test
    public void sendBulletinSettingsCommandsWrapTrackAndCompleteAtAppAck() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = newSession(regularQueue);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);

        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_26_6)) {
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            List<Integer> sentTypes = new ArrayList<>();
            List<String> sentTopics = new ArrayList<>();
            List<String> sentMessageUuids = new ArrayList<>();
            List<byte[]> sentRawFrames = new ArrayList<>();

            pair.phoneBridge.ids().setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                if ("protobuf".equals(kind)) {
                    sentTopics.add(topic);
                    sentTypes.add(type);
                    sentRawFrames.add(frame.clone());
                    var decoded = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(frame);
                    try {
                        sentMessageUuids.add(decoded.messageUuid);
                    } finally {
                        decoded.destroy();
                    }
                }
            });

            List<String> validCommands = List.of(
                    BulletinDistributorCodec.formatSettingsCommand(
                            BulletinDistributorCodec.TYPE_REMOVE_SECTION,
                            new BulletinDistributorCodec.RemoveSectionRequest("com.legacy").encode()),
                    BulletinDistributorCodec.formatSettingsCommand(
                            BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL,
                            new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                                    BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.whatsapp", false).encode()),
                    BulletinDistributorCodec.formatSettingsCommand(
                            BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING,
                            new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                                    BulletinDistributorCodec.GROUPING_BY_APP, "com.whatsapp").encode()),
                    BulletinDistributorCodec.formatSettingsCommand(
                            BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND,
                            new BulletinDistributorCodec.SetNotificationsSoundRequest(
                                    BulletinDistributorCodec.SOUND_OFF, "com.whatsapp").encode()),
                    BulletinDistributorCodec.formatSettingsCommand(
                            BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT,
                            new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                                    BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med").encode())
            );

            List<UUID> requestIds = new ArrayList<>();
            long deadline = BridgeClock.elapsedRealtime() + 30_000L;
            for (String command : validCommands) {
                UUID reqId = UUID.randomUUID();
                requestIds.add(reqId);
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(reqId, epoch, deadline, command), regularQueue);
            }
            assertEquals(5, regularQueue.size());

            // Drain through ModernIdsAppServiceBridge: wraps with bulletinSettingsTransport and queues on IDS.
            session.idsSession.appServices.drainOutboundAppMessages(0x41);
            assertEquals(0, regularQueue.size());
            assertEquals(5, sentTypes.size());
            assertEquals(List.of(19, 20, 21, 22, 23), sentTypes);
            for (String topic : sentTopics) {
                assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, topic);
            }

            // Every outbound settings frame must carry a valid BulletinDistributorCodec trailer and exact payload.
            for (int i = 0; i < sentRawFrames.size(); i++) {
                var proto = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(sentRawFrames.get(i));
                try {
                    var split = BulletinDistributorCodec.splitTrailer(proto.payload);
                    assertNotNull("Expected settings session trailer on type=" + proto.protobufType, split.trailer);
                    BulletinDistributorCodec.validateOutboundSettingsPayload(proto.protobufType, split.messagePayload);
                    Arrays.fill(split.messagePayload, (byte) 0);
                } finally {
                    proto.destroy();
                    Arrays.fill(sentRawFrames.get(i), (byte) 0);
                }
            }

            // Verify APP_ACK_RECEIVED transitions each request to terminal state on OperationalRequestTracker.
            List<BridgeCommandCodec.Status> observedStatuses = new ArrayList<>();
            PrintStream originalOut = System.out;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            try {
                System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
                for (String messageUuid : sentMessageUuids) {
                    ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                            IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, messageUuid, BridgeClock.elapsedRealtime());
                }
            } finally {
                System.setOut(originalOut);
            }
            for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
                if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                    byte[] raw = BridgeBase64.decode(
                            line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                    observedStatuses.add(BridgeCommandCodec.decodeStatus(raw));
                }
            }
            assertEquals(5, observedStatuses.size());
            for (int i = 0; i < 5; i++) {
                assertEquals(requestIds.get(i), observedStatuses.get(i).id());
                assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, observedStatuses.get(i).stage());
            }

            // Verify invalid types & mismatched payloads are rejected fail-closed before queueing.
            byte[] removePayload = new BulletinDistributorCodec.RemoveSectionRequest("com.bad").encode();
            String removeB64 = BridgeBase64.encodeToString(removePayload, BridgeBase64.NO_WRAP);
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline, "SEND_BULLETIN_SETTINGS:13:" + removeB64));
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline, "SEND_BULLETIN_SETTINGS:24:" + removeB64));
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, deadline, "SEND_BULLETIN_SETTINGS:20:" + removeB64));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void watchNotificationSettingsQueueAndTransmitOverPreferenceSyncService() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = newSession(regularQueue);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);

        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_26_6)) {
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            List<byte[]> sentPayloads = new ArrayList<>();
            List<String> sentTopics = new ArrayList<>();
            pair.phoneBridge.ids().setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                if ("protobuf".equals(kind)) {
                    sentTopics.add(topic);
                    var decoded = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(frame);
                    try {
                        assertEquals(0, decoded.protobufType);
                        assertFalse(decoded.response);
                        sentPayloads.add(decoded.payload.clone());
                    } finally {
                        decoded.destroy();
                    }
                }
            });

            List<String> commands = List.of(
                    WatchSettingsCodec.command("NOTIFICATION_INDICATOR", false),
                    WatchSettingsCodec.command("NOTIFICATION_SHOW_PREVIEWS", false),
                    WatchSettingsCodec.command("NOTIFICATION_PRIVACY", true),
                    WatchSettingsCodec.command("COVER_TO_MUTE", false));
            long deadline = BridgeClock.elapsedRealtime() + 30_000L;
            for (String command : commands) {
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, command), regularQueue);
            }
            assertEquals(4, regularQueue.size());

            session.idsSession.appServices.drainOutboundAppMessages(0x41);
            assertEquals(0, regularQueue.size());
            assertEquals(4, sentPayloads.size());
            for (String topic : sentTopics) {
                assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, topic);
            }

            long now = System.currentTimeMillis();
            var obs0 = WatchSettingsCodec.decodeObserved(sentPayloads.get(0), now);
            var obs1 = WatchSettingsCodec.decodeObserved(sentPayloads.get(1), now);
            var obs2 = WatchSettingsCodec.decodeObserved(sentPayloads.get(2), now);
            var obs3 = WatchSettingsCodec.decodeObserved(sentPayloads.get(3), now);
            assertEquals(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR, obs0.get(0).setting());
            assertEquals(Boolean.FALSE, obs0.get(0).value());
            assertEquals(WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS, obs1.get(0).setting());
            assertEquals(Boolean.FALSE, obs1.get(0).value());
            assertEquals(WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY, obs2.get(0).setting());
            assertEquals(Boolean.TRUE, obs2.get(0).value());
            assertEquals(WatchSettingsCodec.Setting.COVER_TO_MUTE, obs3.get(0).setting());
            assertEquals(Boolean.FALSE, obs3.get(0).value());
            sentPayloads.forEach(p -> Arrays.fill(p, (byte) 0));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void modernS4WatchSettingsCompleteAtAppAckWithoutExpiry() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = newSession(regularQueue);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);

        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_26_6)) {
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            List<String> sentMessageUuids = new ArrayList<>();
            List<byte[]> sentPayloads = new ArrayList<>();
            pair.phoneBridge.ids().setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                if ("protobuf".equals(kind)) {
                    var decoded = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(frame);
                    try {
                        sentMessageUuids.add(decoded.messageUuid);
                        sentPayloads.add(decoded.payload.clone());
                    } finally {
                        decoded.destroy();
                    }
                }
            });

            List<String> commands = List.of(
                    WatchSettingsCodec.command("RETURN_TO_CLOCK", -1),
                    WatchSettingsCodec.command("TEXT_SIZE", "UICTContentSizeCategoryXL"),
                    WatchSettingsCodec.command("TAPTIC_TIME_SPEED", 0.75f));
            List<UUID> requestIds = new ArrayList<>();
            long nowElapsed = BridgeClock.elapsedRealtime();
            long deadline = nowElapsed + 30_000L;
            for (String command : commands) {
                UUID reqId = UUID.randomUUID();
                requestIds.add(reqId);
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(reqId, epoch, deadline, command), regularQueue);
            }

            session.idsSession.appServices.drainOutboundAppMessages(0x41);
            assertEquals(3, sentMessageUuids.size());

            // Deliver APP_ACK_RECEIVED and then run expire() well past the 60s timeout window.
            // Because SET_WATCH_SETTING: must register TERMINAL_AT_APP_ACK, every request completes
            // at APP_ACK_RECEIVED and MUST NOT emit UNKNOWN on expiry!
            PrintStream originalOut = System.out;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            try {
                System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
                for (String messageUuid : sentMessageUuids) {
                    ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                            IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, messageUuid, nowElapsed + 100L);
                }
                ProtocolHost.OPERATIONAL_REQUESTS.expire(nowElapsed + 120_000L);
            } finally {
                System.setOut(originalOut);
            }

            List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
            for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
                if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                    byte[] raw = BridgeBase64.decode(
                            line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                    statuses.add(BridgeCommandCodec.decodeStatus(raw));
                }
            }
            assertEquals("Expected exactly 3 APP_ACK_RECEIVED statuses and zero UNKNOWN timeouts", 3, statuses.size());
            for (int i = 0; i < 3; i++) {
                assertEquals(requestIds.get(i), statuses.get(i).id());
                assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, statuses.get(i).stage());
            }

            long nowWall = System.currentTimeMillis();
            assertEquals(Long.valueOf(-1L),
                    WatchSettingsCodec.decodeObserved(sentPayloads.get(0), nowWall).get(0).integerValue());
            assertEquals("UICTContentSizeCategoryXL",
                    WatchSettingsCodec.decodeObserved(sentPayloads.get(1), nowWall).get(0).stringValue());
            assertEquals(Double.valueOf(0.75),
                    WatchSettingsCodec.decodeObserved(sentPayloads.get(2), nowWall).get(0).doubleValue());
            sentPayloads.forEach(p -> Arrays.fill(p, (byte) 0));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void halCommandReaderHandlesSendSectionInfoAndFailsClosedWithoutLoggingSecrets() {
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        byte[] pngIcon = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        var icon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(30, pngIcon, false)));
        var sectionInfo = new BulletinDistributorCodec.SectionInfo(
                "com.example.secretapp", "Secret Display Name 9999", true, icon);
        byte[] sectionBytes = new BulletinDistributorCodec.SetSectionInfoRequest(sectionInfo).encode();
        String sectionB64 = BridgeBase64.encodeToString(sectionBytes, BridgeBase64.NO_WRAP);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertTrue(HalCommandReader.handleBulletinCommand("SEND_SECTION_INFO:" + sectionB64, queue));
            assertEquals(1, queue.size());
            var queued = queue.poll();
            assertNotNull(queued);
            assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, queued.topic);
            assertEquals(BulletinDistributorCodec.TYPE_SET_SECTION_INFO, queued.protobufType);
            assertFalse(queued.dataFrame);
            var decoded = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(queued.payload);
            assertEquals("com.example.secretapp", decoded.sectionInfo().sectionId());
            assertEquals("Secret Display Name 9999", decoded.sectionInfo().displayName());
            assertNotNull(decoded.sectionInfo().icon());
            assertFalse(decoded.sectionInfo().icon().variants().get(0).precomposed());
            Arrays.fill(queued.payload, (byte) 0);

            // Malformed, empty, non-base64, wrong protobuf, oversized, and line-injected commands must fail closed.
            String badProtoB64 = BridgeBase64.encodeToString(new byte[]{0x08, 0x01}, BridgeBase64.NO_WRAP);
            String oversizedB64 = "A".repeat(((BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES + 2) / 3) * 4 + 4);
            for (String invalid : List.of(
                    "SEND_SECTION_INFO:",
                    "SEND_SECTION_INFO:   ",
                    "SEND_SECTION_INFO:not!base64",
                    "SEND_SECTION_INFO:" + badProtoB64,
                    "SEND_SECTION_INFO:" + oversizedB64,
                    "SEND_SECTION_INFO:" + sectionB64 + "\nSTOP",
                    "SEND_SECTION_INFO:" + sectionB64 + "\rSTOP",
                    "SEND_SECTION_INFO:YWJj ZGVm")) {
                assertTrue(HalCommandReader.handleBulletinCommand(invalid, queue));
            }
            assertTrue("Malformed SEND_SECTION_INFO must never enqueue", queue.isEmpty());
        } finally {
            System.setOut(originalOut);
            Arrays.fill(sectionBytes, (byte) 0);
        }

        String logs = captured.toString(StandardCharsets.UTF_8);
        assertTrue(logs.contains("COMMAND INPUT: SEND_SECTION_INFO queued=true"));
        assertTrue(logs.contains("COMMAND INPUT: invalid SEND_SECTION_INFO; identifiers/content logged=false."));
        assertFalse("Section displayName leaked into logs", logs.contains("Secret Display Name 9999"));
        assertFalse("Section ID leaked into logs", logs.contains("com.example.secretapp"));
        assertFalse("Raw base64 leaked into logs", logs.contains(sectionB64));
    }

    @Test
    public void halCommandReaderValidatesBulletinsRemovalsTestBulletinsAndStructuredRequests() {
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        byte[] validBulletin = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                "Private Title 77", "Private Body 88", "com.example.chat", "Chat App", true);
        String validBulletinB64 = BridgeBase64.encodeToString(validBulletin, BridgeBase64.NO_WRAP);
        byte[] validRemove = new BulletinDistributorCodec.RemoveBulletinRequest(
                "pub-uuid-secret-1", "rec-uuid-secret-2", "com.example.chat").encode();
        String validRemoveB64 = BridgeBase64.encodeToString(validRemove, BridgeBase64.NO_WRAP);
        String notABulletinB64 = BridgeBase64.encodeToString(new byte[]{0x10, 0x01}, BridgeBase64.NO_WRAP);

        String testSectionB64 = BridgeBase64.encodeToString(
                "dev.applewatchandroid.companion.apple_watch_companion".getBytes(StandardCharsets.UTF_8),
                BridgeBase64.NO_WRAP);
        String testNameB64 = BridgeBase64.encodeToString("Watch Companion".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String testTitleB64 = BridgeBase64.encodeToString("Secret Test Title 123".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String testBodyB64 = BridgeBase64.encodeToString("Secret Test Body 456".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertTrue(HalCommandReader.handleBulletinCommand("SEND_BULLETIN:" + validBulletinB64, queue));
            assertEquals(1, queue.size());
            var queuedBulletin = queue.poll();
            assertNotNull(queuedBulletin);
            assertEquals(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, queuedBulletin.topic);
            assertEquals(BulletinDistributorCodec.TYPE_ADD_BULLETIN, queuedBulletin.protobufType);
            Arrays.fill(queuedBulletin.payload, (byte) 0);

            assertTrue(HalCommandReader.handleBulletinCommand("REMOVE_BULLETIN:" + validRemoveB64, queue));
            assertEquals(1, queue.size());
            var queuedRemove = queue.poll();
            assertNotNull(queuedRemove);
            assertEquals(BulletinDistributorCodec.TYPE_REMOVE_BULLETIN, queuedRemove.protobufType);
            Arrays.fill(queuedRemove.payload, (byte) 0);

            assertTrue(HalCommandReader.handleBulletinCommand(
                    "SEND_TEST_BULLETIN:" + testSectionB64 + ":" + testNameB64 + ":" + testTitleB64 + ":" + testBodyB64,
                    queue));
            assertEquals(1, queue.size());
            var queuedTest = queue.poll();
            assertNotNull(queuedTest);
            assertEquals(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, queuedTest.topic);
            assertEquals(BulletinDistributorCodec.TYPE_ADD_BULLETIN, queuedTest.protobufType);
            var decodedTest = BulletinDistributorCodec.BulletinRequest.decode(queuedTest.payload);
            assertNotNull(decodedTest.bulletin);
            assertEquals("Secret Test Title 123", decodedTest.bulletin.title);
            assertEquals("Secret Test Body 456", decodedTest.bulletin.messageTitle);
            assertEquals("dev.applewatchandroid.companion.apple_watch_companion", decodedTest.bulletin.sectionId);
            Arrays.fill(queuedTest.payload, (byte) 0);

            // Reject invalid bulletins, removals, and test bulletins fail-closed.
            for (String bad : List.of(
                    "SEND_BULLETIN:",
                    "SEND_BULLETIN:!!!",
                    "SEND_BULLETIN:" + notABulletinB64,
                    "SEND_BULLETIN:" + "A".repeat(180_004),
                    "SEND_BULLETIN:" + validBulletinB64 + "\nSTOP",
                    "REMOVE_BULLETIN:",
                    "REMOVE_BULLETIN:" + notABulletinB64,
                    "REMOVE_BULLETIN:" + "A".repeat(9_000),
                    "SEND_TEST_BULLETIN:only:two",
                    "SEND_TEST_BULLETIN:" + BridgeBase64.encodeToString("bad section!".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP)
                            + ":" + testNameB64 + ":" + testTitleB64 + ":" + testBodyB64,
                    "SEND_TEST_BULLETIN:" + testSectionB64 + ":" + testNameB64 + ":!!!:" + testBodyB64)) {
                assertTrue(HalCommandReader.handleBulletinCommand(bad, queue));
            }
            assertTrue("Invalid bulletin commands must not enqueue", queue.isEmpty());
            assertFalse(HalCommandReader.handleBulletinCommand("PING_WATCH", queue));

            // Structured ProtocolHost.queueStructuredRequest also rejects malformed SEND_BULLETIN: fail-closed.
            UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
            try {
                long deadline = BridgeClock.elapsedRealtime() + 30_000L;
                ProtocolHost.queueStructuredRequest(
                        new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, "SEND_BULLETIN:" + notABulletinB64),
                        queue);
                assertTrue("Malformed structured SEND_BULLETIN must not enqueue", queue.isEmpty());
            } finally {
                ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            }
        } finally {
            System.setOut(originalOut);
            Arrays.fill(validBulletin, (byte) 0);
            Arrays.fill(validRemove, (byte) 0);
        }

        String logs = captured.toString(StandardCharsets.UTF_8);
        for (String secret : List.of(
                "Private Title 77",
                "Private Body 88",
                "pub-uuid-secret-1",
                "rec-uuid-secret-2",
                "Secret Test Title 123",
                "Secret Test Body 456",
                validBulletinB64,
                validRemoveB64)) {
            assertFalse("Sensitive data leaked to logs: " + secret, logs.contains(secret));
        }
    }

    @Test
    public void sendBulletinSettingsRejectsTrailingNullAndControlBytes() {
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        String valid = BulletinDistributorCodec.formatSettingsCommand(
                BulletinDistributorCodec.TYPE_REMOVE_SECTION,
                new BulletinDistributorCodec.RemoveSectionRequest("com.whatsapp").encode());
        assertTrue(HalCommandReader.handleBulletinCommand(valid + "\0", queue));
        assertTrue(HalCommandReader.handleBulletinCommand(valid + "\u0001", queue));
        assertTrue(HalCommandReader.handleBulletinCommand(valid + "\nSTOP", queue));
        assertTrue(HalCommandReader.handleBulletinCommand(valid + "\rSTOP", queue));
        assertTrue("Trailing control bytes must fail closed on SEND_BULLETIN_SETTINGS", queue.isEmpty());

        assertTrue(HalCommandReader.handleBulletinCommand(valid, queue));
        assertEquals(1, queue.size());
        var queued = queue.poll();
        assertNotNull(queued);
        assertEquals(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE, queued.topic);
        assertEquals(BulletinDistributorCodec.TYPE_REMOVE_SECTION, queued.protobufType);
        Arrays.fill(queued.payload, (byte) 0);
    }

    @Test
    public void structuredSendTestBulletinTracksRequestIdThroughAppAckAndRejectsStaleOrMalformed() throws Exception {
        var regularQueue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        HalTransportSession session = newSession(regularQueue);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);

        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        UUID requestId = UUID.fromString("12345678-1234-4123-8123-123456789abc");
        UUID staleRequestId = UUID.fromString("87654321-4321-4321-8321-cba987654321");
        UUID badRequestId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        String secB64 = BridgeBase64.encodeToString(
                "com.example.desktop".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String nameB64 = BridgeBase64.encodeToString(
                "Desktop App".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String titleB64 = BridgeBase64.encodeToString(
                "Secret Structured Title".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String bodyB64 = BridgeBase64.encodeToString(
                "Secret Structured Body".getBytes(StandardCharsets.UTF_8), BridgeBase64.NO_WRAP);
        String cmd = "SEND_TEST_BULLETIN:" + secB64 + ":" + nameB64 + ":" + titleB64 + ":" + bodyB64;

        assertTrue(OperationalCommandPolicy.isAllowed(cmd));

        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_26_6)) {
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            List<String> sentMessageUuids = new ArrayList<>();
            pair.phoneBridge.ids().setOutgoingFrameObserver((kind, topic, type, response, frame) -> {
                if ("protobuf".equals(kind)) {
                    var decoded = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(frame);
                    try {
                        assertEquals(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, topic);
                        assertEquals(BulletinDistributorCodec.TYPE_ADD_BULLETIN, type);
                        sentMessageUuids.add(decoded.messageUuid);
                    } finally {
                        decoded.destroy();
                    }
                }
            });

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));

            // 1) Valid structured DESKTOP_COMMAND_V1 with explicit requestId -> HAL_ACCEPTED -> IDS_QUEUED -> APP_ACK_RECEIVED
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + requestId + ":" + cmd, regularQueue));
            assertEquals(1, regularQueue.size());
            var queuedMsg = regularQueue.peek();
            assertNotNull(queuedMsg);
            assertNotNull(queuedMsg.request);
            assertEquals(requestId, queuedMsg.request.id());
            assertEquals(epoch, queuedMsg.request.epoch());

            session.idsSession.appServices.drainOutboundAppMessages(0x41);
            assertEquals(0, regularQueue.size());
            assertEquals(1, sentMessageUuids.size());

            ProtocolHost.OPERATIONAL_REQUESTS.appAck(
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    sentMessageUuids.get(0),
                    BridgeClock.elapsedRealtime());

            // 2) Stale epoch -> EXPIRED status for staleRequestId
            UUID staleEpoch = UUID.fromString("99999999-9999-4999-8999-999999999999");
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + staleEpoch + ":" + staleRequestId + ":" + cmd, regularQueue));
            assertTrue(regularQueue.isEmpty());

            // 3) Malformed SEND_TEST_BULLETIN with explicit requestId -> REJECTED status for badRequestId
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + badRequestId + ":SEND_TEST_BULLETIN:bad", regularQueue));
            assertTrue(regularQueue.isEmpty());
        } finally {
            System.setOut(originalOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }

        String rawOut = captured.toString(StandardCharsets.UTF_8);
        assertFalse("Title leaked to stdout", rawOut.contains("Secret Structured Title"));
        assertFalse("Body leaked to stdout", rawOut.contains("Secret Structured Body"));

        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        for (String line : rawOut.split("\\R")) {
            if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] frame = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                statuses.add(BridgeCommandCodec.decodeStatus(frame));
            }
        }
        List<BridgeCommandCodec.Stage> stagesForMain = statuses.stream()
                .filter(s -> requestId.equals(s.id()))
                .map(BridgeCommandCodec.Status::stage)
                .toList();
        assertEquals(List.of(
                BridgeCommandCodec.Stage.HAL_ACCEPTED,
                BridgeCommandCodec.Stage.IDS_QUEUED,
                BridgeCommandCodec.Stage.APP_ACK_RECEIVED), stagesForMain);
        assertTrue(statuses.stream().anyMatch(
                s -> staleRequestId.equals(s.id()) && s.stage() == BridgeCommandCodec.Stage.EXPIRED));
        assertTrue(statuses.stream().anyMatch(
                s -> badRequestId.equals(s.id()) && s.stage() == BridgeCommandCodec.Stage.REJECTED));
    }

    private static BulletinDistributorCodec.InitialSequenceAck decodeSequenceAckFromIdsFrame(byte[] frame) {
        var decoded = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(frame);
        try {
            assertEquals(BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE, decoded.protobufType);
            var split = BulletinDistributorCodec.splitTrailer(decoded.payload);
            assertNotNull(split.trailer);
            try {
                return BulletinDistributorCodec.InitialSequenceAck.decode(split.messagePayload);
            } finally {
                Arrays.fill(split.messagePayload, (byte) 0);
            }
        } finally {
            decoded.destroy();
        }
    }

    private static IdsModernSessionCoordinator.SessionEvent inboundProtobufEvent(
            String topic, int protobufType, boolean response, byte[] payload) {
        var proto = new IdsSocketPairCodec.ProtobufMessage(
                1, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT),
                topic, protobufType, response, payload, null);
        try {
            return IdsModernSessionCoordinator.SessionEvent.protobuf(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                    1L,
                    IdsApplicationRoute.forTopic(topic).serviceConnectorName.encode(),
                    topic,
                    proto);
        } finally {
            proto.destroy();
        }
    }

    private static IdsModernSessionCoordinator.Output injectDataFrame(
            IdsModernSessionCoordinator coordinator, byte[] frame) throws Exception {
        var field = IdsModernSessionCoordinator.class.getDeclaredField("dataByConnection");
        field.setAccessible(true);
        var lanes = (java.util.Map<?, ?>) field.get(coordinator);
        long connection = ((Number) lanes.keySet().iterator().next()).longValue();
        Class<?> builderClass = Class.forName(IdsModernSessionCoordinator.class.getName() + "$OutputBuilder");
        var constructor = builderClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object builder = constructor.newInstance();
        var receive = IdsModernSessionCoordinator.class.getDeclaredMethod("acceptDataBytes",
                long.class, byte[].class, builderClass);
        receive.setAccessible(true);
        receive.invoke(coordinator, connection, frame, builder);
        var build = builderClass.getDeclaredMethod("build");
        build.setAccessible(true);
        return (IdsModernSessionCoordinator.Output) build.invoke(builder);
    }

    private static final class IdsPair implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final IdsModernSessionCoordinator watchIds;

        IdsPair(NormalLinkIdsSessionBridge phoneBridge, IdsModernSessionCoordinator watchIds) {
            this.phoneBridge = phoneBridge;
            this.watchIds = watchIds;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchIds.close();
        }
    }

    private static IdsPair createReadyIdsPair(CompanionProtocolProfile profile) {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator phoneIds = null;
        IdsModernSessionCoordinator watchIds = null;
        try {
            pipe = createEstablishedPipe(random, addresses);
            phoneIds = new IdsModernSessionCoordinator(
                    random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
            phoneIds.useProfile(profile);
            watchIds = new IdsModernSessionCoordinator(
                    random, 300L, remoteD, localD, remoteC, localC, PEER_IDS_UUID, true);
            watchIds.useProfile(profile);

            try (IdsModernSessionCoordinator.Output start = phoneIds.startControl()) {
                pumpIds(phoneIds, watchIds, start);
            }
            try (IdsModernSessionCoordinator.Output classD = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_D_SERVICE)) {
                pumpIds(phoneIds, watchIds, classD);
            }
            try (IdsModernSessionCoordinator.Output classC = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE)) {
                pumpIds(phoneIds, watchIds, classC);
            }
            assertTrue(phoneIds.dataLanesReadyForApplication());
            NormalLinkIdsSessionBridge bridge = new NormalLinkIdsSessionBridge(pipe, phoneIds);
            pipe = null;
            phoneIds = null;
            IdsModernSessionCoordinator watch = watchIds;
            watchIds = null;
            return new IdsPair(bridge, watch);
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
            if (pipe != null) pipe.close();
            if (phoneIds != null) phoneIds.close();
            if (watchIds != null) watchIds.close();
        }
    }

    private static void pumpIds(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initial) {
        ArrayDeque<Packet> queue = new ArrayDeque<>();
        enqueue(queue, true, initial);
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 500) {
                throw new AssertionError("IDS loopback did not converge");
            }
            Packet next = queue.removeFirst();
            IdsModernSessionCoordinator receiver = next.toWatch ? watch : phone;
            try (IdsModernSessionCoordinator.Output reply = receiver.accept(next.dataClass, next.packet)) {
                enqueue(queue, !next.toWatch, reply);
            } finally {
                Arrays.fill(next.packet, (byte) 0);
            }
        }
    }

    private static void enqueue(
            ArrayDeque<Packet> queue,
            boolean toWatch,
            IdsModernSessionCoordinator.Output output) {
        for (IdsModernSessionCoordinator.RoutedPacket routed : output.packets()) {
            queue.addLast(new Packet(toWatch, routed.dataClass, routed.clearIpv6Packet()));
        }
    }

    private record Packet(boolean toWatch, OrdinaryIkeAuth.DataClass dataClass, byte[] packet) {}

    private static NormalLinkPipeSession createEstablishedPipe(
            SecureRandom random,
            AppleNetworkRelayInnerAddresses addresses) {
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
        byte[] localUuid = sequence(40, 16);
        byte[] remoteUuid = sequence(60, 16);
        byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
        byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
        OrdinaryIkeAuth.PeerMaterial peerForInitiator =
                OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassDPub, peerClassCPub);
        OrdinaryIkeAuth.PeerMaterial peerForResponder =
                OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(localIdentity, localClassDPub, localClassCPub);
        AppleNetworkRelayPairingMaterial classDInitMat = null, classDRespMat = null;
        AppleNetworkRelayPairingMaterial classCInitMat = null, classCRespMat = null;
        OrdinaryClassDSession classD = null, classDResp = null;
        OrdinaryClassDSession classC = null, classCResp = null;
        AppleNetworkRelayInnerAddresses copy = null;
        try {
            classDInitMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classDRespMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot);
            classCInitMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classCRespMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot);
            OrdinaryIkeAuth.ResponderProfile initProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "iPhone", "23C54", LOCAL_IDS_UUID, 1, true, true);
            OrdinaryIkeAuth.ResponderProfile respProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, remotePrelude, "Apple Watch", "23S303", PEER_IDS_UUID, 1, true, true);
            classD = OrdinaryClassDSession.create(
                    random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classDInitMat, peerForInitiator.copy(), localPrelude, remotePrelude, initProfile);
            classDInitMat = null;
            classDResp = OrdinaryClassDSession.create(
                    random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    classDRespMat, peerForResponder.copy(), remotePrelude, localPrelude, respProfile);
            classDRespMat = null;
            completeIkeHandshake(classD, classDResp);

            classC = OrdinaryClassDSession.createClassC(
                    random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classCInitMat, peerForInitiator.copy(), localPrelude, remotePrelude, initProfile);
            classCInitMat = null;
            classCResp = OrdinaryClassDSession.createClassC(
                    random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    classCRespMat, peerForResponder.copy(), remotePrelude, localPrelude, respProfile);
            classCRespMat = null;
            completeIkeHandshake(classC, classCResp);

            byte[] id = addresses.initiatorClassD();
            byte[] rd = addresses.responderClassD();
            byte[] ic = addresses.initiatorClassC();
            byte[] rc = addresses.responderClassC();
            try {
                copy = AppleNetworkRelayInnerAddresses.fromAuthoritative(id, rd, ic, rc);
            } finally {
                Arrays.fill(id, (byte) 0);
                Arrays.fill(rd, (byte) 0);
                Arrays.fill(ic, (byte) 0);
                Arrays.fill(rc, (byte) 0);
            }
            NormalLinkPipeSession pipe = new NormalLinkPipeSession(
                    new L2capErtmSession(0x40, 0x41, false),
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    localPrelude,
                    remotePrelude,
                    copy,
                    classD,
                    classC);
            copy = null;
            classD = null;
            classC = null;
            return pipe;
        } finally {
            peerForInitiator.destroy();
            peerForResponder.destroy();
            localMat.destroy();
            peerMat.destroy();
            Arrays.fill(localSnapshot, (byte) 0);
            Arrays.fill(peerSnapshot, (byte) 0);
            Arrays.fill(localIdentity, (byte) 0);
            Arrays.fill(localClassDPub, (byte) 0);
            Arrays.fill(localClassCPub, (byte) 0);
            Arrays.fill(peerIdentity, (byte) 0);
            Arrays.fill(peerClassDPub, (byte) 0);
            Arrays.fill(peerClassCPub, (byte) 0);
            Arrays.fill(localUuid, (byte) 0);
            Arrays.fill(remoteUuid, (byte) 0);
            Arrays.fill(localPrelude, (byte) 0);
            Arrays.fill(remotePrelude, (byte) 0);
            if (classDInitMat != null) classDInitMat.destroy();
            if (classDRespMat != null) classDRespMat.destroy();
            if (classCInitMat != null) classCInitMat.destroy();
            if (classCRespMat != null) classCRespMat.destroy();
            if (copy != null) copy.destroy();
            if (classD != null) classD.close();
            if (classDResp != null) classDResp.close();
            if (classC != null) classC.close();
            if (classCResp != null) classCResp.close();
        }
    }

    private static void completeIkeHandshake(OrdinaryClassDSession initiator, OrdinaryClassDSession responder) {
        OrdinaryClassDSession.Outbound out = initiator.start();
        boolean toResponder = true;
        int steps = 0;
        try {
            while (out != null) {
                if (++steps > 10) throw new AssertionError("IKE handshake did not converge");
                OrdinaryClassDSession receiver = toResponder ? responder : initiator;
                OrdinaryClassDSession.Outbound next = receiver.acceptInboundIke(out.ikePacket);
                out.destroy();
                out = next;
                toResponder = !toResponder;
            }
            assertTrue(initiator.established());
            assertTrue(responder.established());
        } finally {
            if (out != null) out.destroy();
        }
    }

    private static byte[] sequence(int first, int length) {
        byte[] output = new byte[length];
        for (int i = 0; i < output.length; i++) {
            output[i] = (byte) (first + i);
        }
        return output;
    }
}
