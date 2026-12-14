package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class BridgeIpcAndCommandPolicyTest {
    private static void dispatchPacked(
            BridgeIpcDispatcher dispatcher,
            String topic,
            int type,
            boolean response,
            byte[] body,
            UUID session,
            int seq) {
        byte[] packed = BulletinDistributorCodec.packWithTrailer(body, session, seq, false, 0);
        try (var event = new BridgeApplicationEventCodec.Event(topic, type, response, packed)) {
            dispatcher.dispatchApplicationMessage(event);
        }
    }

    // --- BridgeApplicationEventCodec ---

    @Test
    public void payloadAndRoutingSurviveTheProcessBoundaryWithoutAliasing() {
        byte[] payload = "Ответ с часов\n:second line".getBytes(StandardCharsets.UTF_8);
        byte[] expected = payload.clone();
        try (var source =
                new BridgeApplicationEventCodec.Event("com.apple.private.alloy.health.sync.classc", 11, true, payload)) {
            BridgeTestBytes.wipe(payload);
            try (var decoded = BridgeApplicationEventCodec.decode(BridgeApplicationEventCodec.encode(source))) {
                assertEquals(source.topic, decoded.topic);
                assertEquals(11, decoded.protobufType);
                assertTrue(decoded.response);
                assertArrayEquals(expected, decoded.payload());
                byte[] detached = decoded.payload();
                BridgeTestBytes.wipe(detached);
                assertArrayEquals(expected, decoded.payload());
            }
        }
    }

    @Test
    public void everyTruncationAndTrailingDataAreRejected() {
        try (var event = new BridgeApplicationEventCodec.Event("test.topic", 7, false, new byte[]{1, 2, 3})) {
            byte[] full = BridgeApplicationEventCodec.encode(event);
            for (int end = 0; end < full.length; end++) {
                byte[] truncated = Arrays.copyOf(full, end);
                assertThrows(IllegalArgumentException.class, () -> BridgeApplicationEventCodec.decode(truncated));
            }
            byte[] trailing = Arrays.copyOf(full, full.length + 1);
            assertThrows(IllegalArgumentException.class, () -> BridgeApplicationEventCodec.decode(trailing));
            full[4] = 2;
            assertThrows(IllegalArgumentException.class, () -> BridgeApplicationEventCodec.decode(full));
        }
    }

    @Test
    public void limitsAndClosedLifetimeAreEnforced() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeApplicationEventCodec.Event("bad\ntopic", 1, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeApplicationEventCodec.Event("topic", -1, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeApplicationEventCodec.Event(
                        "topic", 1, false, new byte[BridgeApplicationEventCodec.MAX_PAYLOAD + 1]));
        var event = new BridgeApplicationEventCodec.Event("topic", 1, false, new byte[0]);
        event.close();
        assertThrows(IllegalStateException.class, event::payload);
        assertThrows(IllegalStateException.class, () -> BridgeApplicationEventCodec.encode(event));
    }

    // --- BridgeCommandCodec ---

    @Test
    public void roundTripPreservesExactRequestIdentityEpochAndDeadline() {
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), UUID.randomUUID(), 60_000, "SEND_BULLETIN:AA==");
        assertEquals(request, BridgeCommandCodec.decodeRequest(BridgeCommandCodec.encode(request)));
        for (var stage : BridgeCommandCodec.Stage.values()) {
            var status = new BridgeCommandCodec.Status(request.id(), request.epoch(), stage);
            assertEquals(status, BridgeCommandCodec.decodeStatus(BridgeCommandCodec.encode(status)));
        }
    }

    @Test
    public void invalidVersionTypeTruncationAndTrailingBytesAreRejected() {
        byte[] request = BridgeCommandCodec.encode(
                new BridgeCommandCodec.Request(UUID.randomUUID(), UUID.randomUUID(), 1000, "PING_WATCH"));
        for (int length = 0; length < request.length; length++) {
            byte[] truncated = Arrays.copyOf(request, length);
            assertThrows(IllegalArgumentException.class, () -> BridgeCommandCodec.decodeRequest(truncated));
        }
        assertThrows(IllegalArgumentException.class, () -> BridgeCommandCodec.decodeStatus(request));
        assertThrows(
                IllegalArgumentException.class,
                () -> BridgeCommandCodec.decodeRequest(Arrays.copyOf(request, request.length + 1)));
        request[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> BridgeCommandCodec.decodeRequest(request));
    }

    @Test
    public void setupAndStdinInjectionCannotEnterOperationalEnvelope() {
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeCommandCodec.Request(id, epoch, 1000, "FINISH_SETUP"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeCommandCodec.Request(id, epoch, 1000, "PING_WATCH\nSTOP"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BridgeCommandCodec.Request(id, epoch, 0, "PING_WATCH"));
    }

    // --- BridgeIpcDispatcher ---

    @Test
    public void onlyObservedDeviceStateIsPublishedAndOneConsumerCannotSuppressAnother() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "test");
        List<Integer> batteries = new ArrayList<>();
        List<String> faces = new ArrayList<>();
        var stateListener = new BridgeIpcDispatcher.OnDeviceStateListener() {
            @Override
            public void onConnectionStateChanged(boolean connected, String name) { }

            @Override
            public void onBatteryChanged(int percent, boolean charging) {
                batteries.add(percent);
            }

            @Override
            public void onActiveFaceChanged(String face) {
                faces.add(face);
            }
        };
        dispatcher.addStateListener(stateListener);
        try {
            assertEquals(-1, dispatcher.getBatteryPercentage());
            assertNull(dispatcher.getCurrentFaceId());
            assertTrue(batteries.isEmpty());
            assertTrue(faces.isEmpty());
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> dispatcher.createActiveFaceSyncPayload("requested-face"));
            assertNull(dispatcher.getCurrentFaceId());
            assertTrue(faces.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> dispatcher.updateBattery(101, false));
            dispatcher.updateBattery(42, false);
            assertEquals(List.of(42), batteries);
        } finally {
            dispatcher.removeStateListener(stateListener);
            dispatcher.updateConnectionState(false, "test");
        }

        List<Integer> received = new ArrayList<>();
        BridgeIpcDispatcher.OnApplicationMessageListener failing = event -> {
            throw new IllegalStateException();
        };
        BridgeIpcDispatcher.OnApplicationMessageListener succeeding = event -> received.add(event.protobufType);
        dispatcher.addApplicationListener(failing);
        dispatcher.addApplicationListener(succeeding);
        dispatcher.addApplicationListener(succeeding);
        try (var event = new BridgeApplicationEventCodec.Event("test.topic", 7, false, new byte[]{1})) {
            dispatcher.dispatchApplicationMessage(event);
            assertEquals(List.of(7), received);
        } finally {
            dispatcher.removeApplicationListener(failing);
            dispatcher.removeApplicationListener(succeeding);
        }
    }

    @Test
    public void dispatchesNewWatchBulletinActionsAndBulletinSettingsEvents() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        List<String> events = new ArrayList<>();
        var actionListener = new BridgeIpcDispatcher.OnNotificationActionListener() {
            @Override
            public void onDismiss(String pub, String rec, String sec) {
                events.add("dismiss:" + pub);
            }

            @Override
            public void onReply(String pub, String rec, String sec, String id, String text) {
                events.add("reply:" + id + ":" + text);
            }

            @Override
            public void onLightsObserved(String pub, String sec, String token, Boolean played) {
                events.add("lights:" + played);
            }

            @Override
            public void onSupplementaryAction(String pub, String rec, String sec, String id) {
                events.add("action:" + id);
            }

            @Override
            public void onAcknowledge(String pub, String rec, String sec) {
                events.add("ack:" + pub);
            }

            @Override
            public void onSnooze(String pub, String rec, String sec) {
                events.add("snooze:" + pub);
            }

            @Override
            public void onRemoveBulletin(String pub, String rec, String sec) {
                events.add("remove:" + pub);
            }
        };
        var settingsListener = new BridgeIpcDispatcher.OnNotificationSettingsListener() {
            @Override
            public void onSetSectionInfoResponse() {
                events.add("settings:sectionResp");
            }

            @Override
            public void onSectionInfoUpdated(BulletinDistributorCodec.SectionInfo info) {
                events.add("settings:section:" + info.sectionId());
            }

            @Override
            public void onSectionRemoved(String sectionId) {
                events.add("settings:remove:" + sectionId);
            }

            @Override
            public void onAlertLevelChanged(String sectionId, int level, boolean mirror) {
                events.add("settings:alert:" + sectionId + ":" + level + ":" + mirror);
            }

            @Override
            public void onGroupingChanged(String sectionId, int grouping) {
                events.add("settings:group:" + sectionId + ":" + grouping);
            }

            @Override
            public void onSoundChanged(String sectionId, int sound) {
                events.add("settings:sound:" + sectionId + ":" + sound);
            }

            @Override
            public void onCriticalAlertChanged(String sectionId, int critical) {
                events.add("settings:critical:" + sectionId + ":" + critical);
            }
        };
        dispatcher.addNotificationListener(actionListener);
        dispatcher.addNotificationSettingsListener(settingsListener);
        dispatcher.addNotificationSettingsListener(settingsListener); // duplicate add ignored
        UUID session = UUID.fromString("00000000-0000-0000-0000-000000000009");
        try {
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION,
                    false,
                    new BulletinDistributorCodec.SupplementaryActionRequest(
                                    "PUB-1.act.0.T", "PUB-1", "REC-1", "com.chat", null, true)
                            .encodeWithContext(Map.of("origin", "watch")),
                    session,
                    1);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION,
                    false,
                    new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-2", "REC-2", "com.chat").encode(),
                    session,
                    2);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_SNOOZE_ACTION,
                    false,
                    new BulletinDistributorCodec.SnoozeActionRequest("PUB-3", "REC-3", "com.cal").encode(),
                    session,
                    3);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH,
                    false,
                    new BulletinDistributorCodec.RemoveBulletinRequest("PUB-4", "REC-4", "com.chat").encode(),
                    session,
                    4);

            // Settings events
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_SECTION_INFO,
                    true,
                    new BulletinDistributorCodec.SetSectionInfoResponse().encode(),
                    session,
                    5);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_SECTION_INFO,
                    false,
                    new BulletinDistributorCodec.SetSectionInfoRequest(new BulletinDistributorCodec.SectionInfo(
                                    "com.chat", "Chat", false, null, true, false,
                                    BulletinDistributorCodec.GROUPING_BY_APP, 1, 1, 2, 2))
                            .encode(),
                    session,
                    6);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_SECTION,
                    false,
                    new BulletinDistributorCodec.RemoveSectionRequest("com.old").encode(),
                    session,
                    7);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL,
                    false,
                    new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                                    BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.chat", false)
                            .encode(),
                    session,
                    8);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING,
                    false,
                    new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                                    BulletinDistributorCodec.GROUPING_OFF, "com.chat")
                            .encode(),
                    session,
                    9);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND,
                    false,
                    new BulletinDistributorCodec.SetNotificationsSoundRequest(
                                    BulletinDistributorCodec.SOUND_OFF, "com.chat")
                            .encode(),
                    session,
                    10);
            dispatchPacked(
                    dispatcher,
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT,
                    false,
                    new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                                    BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med")
                            .encode(),
                    session,
                    11);

            // Malformed settings event (missing trailer) must never fire any listener.
            try (var bad = new BridgeApplicationEventCodec.Event(
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_SECTION,
                    false,
                    new BulletinDistributorCodec.RemoveSectionRequest("com.bad").encode())) {
                dispatcher.dispatchApplicationMessage(bad);
            }

            assertEquals(
                    List.of(
                            "action:PUB-1.act.0.T",
                            "ack:PUB-2",
                            "snooze:PUB-3",
                            "remove:PUB-4",
                            "settings:sectionResp",
                            "settings:section:com.chat",
                            "settings:remove:com.old",
                            "settings:alert:com.chat:1:false",
                            "settings:group:com.chat:2",
                            "settings:sound:com.chat:0",
                            "settings:critical:com.med:2"),
                    events);
        } finally {
            dispatcher.removeNotificationListener(actionListener);
            dispatcher.removeNotificationSettingsListener(settingsListener);
        }
    }

    @Test
    public void createBulletinPayloadWithOptionsPopulatesExtendedFieldsAndDecouplesSound() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        byte[] png = Base64.getDecoder()
                .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var avatar = new BulletinDistributorCodec.SectionIcon(
                List.of(new BulletinDistributorCodec.SectionIconVariant(28, png, false)));
        var sender = new BulletinDistributorCodec.Contact(
                "+15550001111", 2, "WhatsApp", "Alice", null, null, false, null, "alice-key");
        var commCtx = new BulletinDistributorCodec.CommunicationContext(
                "shortcut-chat-1", "com.whatsapp", null, "Family", sender, List.of(),
                null, null, null, Boolean.FALSE, 3, null, null, null, List.of());
        var options = new BridgeIpcDispatcher.BulletinOptions(
                true,
                false,
                true,
                1_735_000_123.456,
                "PUB-OPT-1",
                "shortcut-chat-1",
                true,
                avatar,
                BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE,
                commCtx,
                true);

        byte[] encoded = dispatcher.createBulletinPayload(
                "Family",
                "2 new",
                "Alice: On my way",
                "com.whatsapp",
                "WhatsApp",
                BulletinDistributorCodec.UPDATE_TYPE_ADD,
                "PUB-OPT-1",
                "REC-OPT-1",
                "TOK-OPT-1",
                "PUB-OPT-1.reply.TOK-OPT-1",
                List.of(new BulletinDistributorCodec.SupplementaryAction("PUB-OPT-1.act.0.TOK-OPT-1", "Mark read", false)),
                null,
                options);
        var req = BulletinDistributorCodec.BulletinRequest.decode(encoded);
        assertTrue("Lights & sirens enabled even when sound is muted", req.shouldPlayLightsAndSirens);
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_ADD, req.updateType);
        assertFalse("includesSound respects app soundEnabled=false", req.bulletin.includesSound);
        assertTrue(req.bulletin.turnsOnDisplay());
        assertEquals(Double.valueOf(1_735_000_123.456), req.bulletin.publicationDate());
        assertEquals("PUB-OPT-1", req.bulletin.dismissalId());
        assertEquals("shortcut-chat-1", req.bulletin.threadId());
        assertTrue(req.bulletin.suppressDelayForForwardedBulletins());
        assertEquals(
                Integer.valueOf(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE),
                req.bulletin.interruptionLevel());
        assertTrue(req.bulletin.hasSubordinateIcon());
        assertNotNull(req.bulletin.icon());
        assertEquals(28, req.bulletin.icon().variants().get(0).format());
        assertFalse(req.bulletin.icon().variants().get(0).precomposed());
        assertNotNull(req.bulletin.communicationContext());
        assertEquals("Family", req.bulletin.communicationContext().displayName());
        assertEquals("Alice", req.bulletin.communicationContext().sender().displayName());
        assertEquals(Boolean.FALSE, req.bulletin.communicationContext().replyToCurrentUser());
        assertEquals(Integer.valueOf(3), req.bulletin.communicationContext().recipientCount());

        assertThrows(
                IllegalArgumentException.class,
                () -> dispatcher.createBulletinPayload(
                        "T", null, "B", "com.whatsapp", "WhatsApp", 0, "p", "r", "t", null, List.of(), null, null));
    }

    // --- OperationalCommandPolicy ---

    @Test
    public void rejectsSetupAndInjectedStdinLines() {
        assertFalse(OperationalCommandPolicy.isAllowed("FINISH_SETUP"));
        assertFalse(OperationalCommandPolicy.isAllowed("REDRIVE_ACTIVATION"));
        assertFalse(OperationalCommandPolicy.isAllowed("PIN:123456"));
        assertFalse(OperationalCommandPolicy.isAllowed("SET_ACTIVE_FACE:wayfinder\nRETRY_ACTIVATION"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN:YWJj\rSTOP"));
        assertFalse(OperationalCommandPolicy.isAllowed("REMOVE_BULLETIN:YWJj\nFINISH_SETUP"));
        assertFalse(OperationalCommandPolicy.isAllowed("REMOVE_BULLETIN:"));
        assertFalse(OperationalCommandPolicy.isAllowed("SET_ACTIVE_FACE:\0"));
        assertFalse(OperationalCommandPolicy.isAllowed("SET_ACTIVE_FACE:"));
        assertFalse(OperationalCommandPolicy.isAllowed(null));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN:" + "A".repeat(180_000)));
    }

    @Test
    public void acceptsBoundedOrdinaryCommandsAndBoundsReconnectBackoff() {
        assertTrue(OperationalCommandPolicy.isAllowed("PING_WATCH\n"));
        assertTrue(OperationalCommandPolicy.isAllowed("SET_ACTIVE_FACE:3AE33A93-96BD-422A-AA56-C3E312ABABCD"));
        assertTrue(OperationalCommandPolicy.isAllowed("SEND_BULLETIN:YWJjZA=="));
        assertTrue(OperationalCommandPolicy.isAllowed("REMOVE_BULLETIN:YWJjZA=="));
        assertTrue(OperationalCommandPolicy.isAllowed("SEND_SECTION_INFO:YWJjZA=="));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_SECTION_INFO:"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_SECTION_INFO:YWJj\nSTOP"));
        assertEquals(15_000L, OperationalCommandPolicy.reconnectDelayMs(1));
        assertEquals(30_000L, OperationalCommandPolicy.reconnectDelayMs(2));
        assertEquals(60_000L, OperationalCommandPolicy.reconnectDelayMs(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> OperationalCommandPolicy.reconnectDelayMs(0));
    }

    @Test
    public void diagnosticInventoryDoesNotExposeCollectionFetchOrRawProtobuf() {
        assertTrue(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND));
        assertTrue(OperationalCommandPolicy.isAllowed(SysdiagnoseCollection.COMMAND));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseCollection.COMMAND + ":flags"));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND + ":archive"));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND + "\nSTOP"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_APP_PROTOBUF:com.apple.private.alloy.sysdiagnose:1:YWJj"));
        assertFalse(OperationalCommandPolicy.isAllowed("FETCH_DIAGNOSTIC_ARCHIVE"));
    }

    @Test
    public void validatesBulletinSettingsCommandsFailClosed() {
        byte[] remove = new BulletinDistributorCodec.RemoveSectionRequest("com.whatsapp").encode();
        byte[] alert = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                        BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.whatsapp", false)
                .encode();
        byte[] grouping = new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                        BulletinDistributorCodec.GROUPING_BY_APP, "com.whatsapp")
                .encode();
        byte[] sound = new BulletinDistributorCodec.SetNotificationsSoundRequest(
                        BulletinDistributorCodec.SOUND_OFF, "com.whatsapp")
                .encode();
        byte[] critical = new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                        BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med")
                .encode();
        byte[] sectionInfo = new BulletinDistributorCodec.SetSectionInfoRequest(
                        new BulletinDistributorCodec.SectionInfo("com.whatsapp", "WhatsApp", true, null))
                .encode();

        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_REMOVE_SECTION, remove)));
        assertTrue(OperationalCommandPolicy.isAllowed(BulletinDistributorCodec.formatSettingsCommand(
                BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, alert)));
        assertTrue(OperationalCommandPolicy.isAllowed(BulletinDistributorCodec.formatSettingsCommand(
                BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, grouping)));
        assertTrue(OperationalCommandPolicy.isAllowed(BulletinDistributorCodec.formatSettingsCommand(
                BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, sound)));
        assertTrue(OperationalCommandPolicy.isAllowed(BulletinDistributorCodec.formatSettingsCommand(
                BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, critical)));

        // Unsupported type (13 belongs on SEND_SECTION_INFO:, 18/24 invalid), mismatched payload, or line injection must fail closed.
        String sectionB64 = Base64.getEncoder().encodeToString(sectionInfo);
        String removeB64 = Base64.getEncoder().encodeToString(remove);
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:13:" + sectionB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:18:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:24:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:20:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:abc:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:19:"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:19:" + removeB64 + "\nSTOP"));
    }

    @Test
    public void validatesWatchNotificationSettingsCommandsFailClosed() {
        for (String name : new String[]{
            "NOTIFICATION_INDICATOR",
            "NOTIFICATION_SHOW_PREVIEWS",
            "NOTIFICATION_PRIVACY",
            "COVER_TO_MUTE"
        }) {
            assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":true"));
            assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":false"));
            assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":1"));
            assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":true\nSTOP"));
        }
        assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:notificationIndicator:true"));
        assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:UNKNOWN_NOTIF_KEY:false"));
    }

    @Test
    public void validatesSendTestBulletinCommandsFailClosed() {
        var enc = Base64.getEncoder();
        String sec = enc.encodeToString(
                "dev.applewatchandroid.companion.apple_watch_companion".getBytes(StandardCharsets.UTF_8));
        String name = enc.encodeToString("Watch Companion".getBytes(StandardCharsets.UTF_8));
        String title = enc.encodeToString("Desktop Ping".getBytes(StandardCharsets.UTF_8));
        String body = enc.encodeToString("Line 1\nLine 2".getBytes(StandardCharsets.UTF_8));
        String valid = "SEND_TEST_BULLETIN:" + sec + ":" + name + ":" + title + ":" + body;

        assertTrue(OperationalCommandPolicy.isAllowed(valid));
        assertFalse(OperationalCommandPolicy.isAllowed(valid + "\nSTOP"));
        assertFalse(OperationalCommandPolicy.isAllowed(valid + "\0"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_TEST_BULLETIN:" + sec + ":" + name + ":" + title));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + sec + ":" + name + ":" + title + ":" + body + ":extra"));
        String badSec = enc.encodeToString("bad section!".getBytes(StandardCharsets.UTF_8));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + badSec + ":" + name + ":" + title + ":" + body));
        String badCtrlTitle = enc.encodeToString("Bad\nTitle".getBytes(StandardCharsets.UTF_8));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + sec + ":" + name + ":" + badCtrlTitle + ":" + body));
        String badNullBody = enc.encodeToString("Bad\0Body".getBytes(StandardCharsets.UTF_8));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + sec + ":" + name + ":" + title + ":" + badNullBody));
        String blankName = enc.encodeToString("   ".getBytes(StandardCharsets.UTF_8));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + sec + ":" + blankName + ":" + title + ":" + body));
        assertFalse(OperationalCommandPolicy.isAllowed(
                "SEND_TEST_BULLETIN:" + sec + ":" + name + ":!!!:" + body));
    }

    // --- NativeWatchReboot ---

    @Test
    public void setupAndPendingMutationCannotConsumeOrSendReboot() {
        NativeWatchReboot reboot = new NativeWatchReboot();
        assertThrows(IllegalStateException.class, () -> reboot.begin(false, false));
        assertThrows(IllegalStateException.class, () -> reboot.begin(true, true));
        reboot.begin(true, false);
        assertThrows(IllegalStateException.class, () -> reboot.begin(true, false));
    }

    @Test
    public void rebootCannotEnterGenericReadOnlyNssOrRawCommandPath() {
        assertTrue(OperationalCommandPolicy.isAllowed(NativeWatchReboot.COMMAND));
        assertFalse(OperationalCommandPolicy.isAllowed("REBOOT_WATCH:19"));
        assertFalse(OperationalCommandPolicy.isAllowed("REBOOT_WATCH\nFINISH_SETUP"));
        assertFalse(OperationalCommandPolicy.isAllowed("ERASE_WATCH"));
        assertThrows(
                IllegalArgumentException.class,
                () -> NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NativeWatchReboot.TYPE, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> NanoSystemSettingsDiagnostics.requireReadOnlyRequest(8, new byte[0]));
    }
}
