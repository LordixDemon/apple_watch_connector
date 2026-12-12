package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class BridgeIpcDispatcherTest {
    @Test public void onlyObservedDeviceStateIsPublishedAndOneConsumerCannotSuppressAnother() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        List<Integer> batteries = new ArrayList<>();
        List<String> faces = new ArrayList<>();
        var stateListener = new BridgeIpcDispatcher.OnDeviceStateListener() {
            public void onConnectionStateChanged(boolean connected, String name) {}
            public void onBatteryChanged(int percent, boolean charging) { batteries.add(percent); }
            public void onActiveFaceChanged(String face) { faces.add(face); }
        };
        dispatcher.addStateListener(stateListener);
        try {
            assertEquals(-1, dispatcher.getBatteryPercentage());
            assertNull(dispatcher.getCurrentFaceId());
            assertTrue(batteries.isEmpty());
            assertTrue(faces.isEmpty());
            assertThrows(UnsupportedOperationException.class,
                    () -> dispatcher.createActiveFaceSyncPayload("requested-face"));
            assertNull(dispatcher.getCurrentFaceId());
            assertTrue(faces.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> dispatcher.updateBattery(101, false));
            dispatcher.updateBattery(42, false);
            assertEquals(List.of(42), batteries);
        } finally { dispatcher.removeStateListener(stateListener); }

        List<Integer> received = new ArrayList<>();
        BridgeIpcDispatcher.OnApplicationMessageListener failing = event -> { throw new IllegalStateException(); };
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

    @Test public void dispatchesNewWatchBulletinActionsAndBulletinSettingsEvents() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        List<String> events = new ArrayList<>();
        var actionListener = new BridgeIpcDispatcher.OnNotificationActionListener() {
            @Override public void onDismiss(String pub, String rec, String sec) { events.add("dismiss:" + pub); }
            @Override public void onReply(String pub, String rec, String sec, String id, String text) { events.add("reply:" + id + ":" + text); }
            @Override public void onLightsObserved(String pub, String sec, String token, Boolean played) { events.add("lights:" + played); }
            @Override public void onSupplementaryAction(String pub, String rec, String sec, String id) { events.add("action:" + id); }
            @Override public void onAcknowledge(String pub, String rec, String sec) { events.add("ack:" + pub); }
            @Override public void onSnooze(String pub, String rec, String sec) { events.add("snooze:" + pub); }
            @Override public void onRemoveBulletin(String pub, String rec, String sec) { events.add("remove:" + pub); }
        };
        var settingsListener = new BridgeIpcDispatcher.OnNotificationSettingsListener() {
            @Override public void onSetSectionInfoResponse() { events.add("settings:sectionResp"); }
            @Override public void onSectionInfoUpdated(BulletinDistributorCodec.SectionInfo info) { events.add("settings:section:" + info.sectionId()); }
            @Override public void onSectionRemoved(String sectionId) { events.add("settings:remove:" + sectionId); }
            @Override public void onAlertLevelChanged(String sectionId, int level, boolean mirror) { events.add("settings:alert:" + sectionId + ":" + level + ":" + mirror); }
            @Override public void onGroupingChanged(String sectionId, int grouping) { events.add("settings:group:" + sectionId + ":" + grouping); }
            @Override public void onSoundChanged(String sectionId, int sound) { events.add("settings:sound:" + sectionId + ":" + sound); }
            @Override public void onCriticalAlertChanged(String sectionId, int critical) { events.add("settings:critical:" + sectionId + ":" + critical); }
        };
        dispatcher.addNotificationListener(actionListener);
        dispatcher.addNotificationSettingsListener(settingsListener);
        dispatcher.addNotificationSettingsListener(settingsListener); // duplicate add ignored
        java.util.UUID session = java.util.UUID.fromString("00000000-0000-0000-0000-000000000009");
        try {
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false,
                    new BulletinDistributorCodec.SupplementaryActionRequest("PUB-1.act.0.T", "PUB-1", "REC-1", "com.chat", null, true)
                            .encodeWithContext(java.util.Map.of("origin", "watch")), session, 1);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false,
                    new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-2", "REC-2", "com.chat").encode(), session, 2);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false,
                    new BulletinDistributorCodec.SnoozeActionRequest("PUB-3", "REC-3", "com.cal").encode(), session, 3);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, false,
                    new BulletinDistributorCodec.RemoveBulletinRequest("PUB-4", "REC-4", "com.chat").encode(), session, 4);

            // Settings events
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_SECTION_INFO, true,
                    new BulletinDistributorCodec.SetSectionInfoResponse().encode(), session, 5);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_SECTION_INFO, false,
                    new BulletinDistributorCodec.SetSectionInfoRequest(
                            new BulletinDistributorCodec.SectionInfo("com.chat", "Chat", false, null,
                                    true, false, BulletinDistributorCodec.GROUPING_BY_APP, 1, 1, 2, 2)).encode(), session, 6);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_SECTION, false,
                    new BulletinDistributorCodec.RemoveSectionRequest("com.old").encode(), session, 7);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false,
                    new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                            BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.chat", false).encode(), session, 8);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false,
                    new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                            BulletinDistributorCodec.GROUPING_OFF, "com.chat").encode(), session, 9);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, false,
                    new BulletinDistributorCodec.SetNotificationsSoundRequest(
                            BulletinDistributorCodec.SOUND_OFF, "com.chat").encode(), session, 10);
            dispatchPacked(dispatcher, IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, false,
                    new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                            BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med").encode(), session, 11);

            // Malformed settings event (missing trailer) must never fire any listener.
            try (var bad = new BridgeApplicationEventCodec.Event(
                    IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                    BulletinDistributorCodec.TYPE_REMOVE_SECTION,
                    false,
                    new BulletinDistributorCodec.RemoveSectionRequest("com.bad").encode())) {
                dispatcher.dispatchApplicationMessage(bad);
            }

            assertEquals(List.of(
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
                    "settings:critical:com.med:2"
            ), events);
        } finally {
            dispatcher.removeNotificationListener(actionListener);
            dispatcher.removeNotificationSettingsListener(settingsListener);
        }
    }

    @Test public void createBulletinPayloadWithOptionsPopulatesExtendedFieldsAndDecouplesSound() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var avatar = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(28, png, false)));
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
                "Family", "2 new", "Alice: On my way", "com.whatsapp", "WhatsApp",
                BulletinDistributorCodec.UPDATE_TYPE_ADD,
                "PUB-OPT-1", "REC-OPT-1", "TOK-OPT-1",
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
        assertEquals(Integer.valueOf(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE),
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

        assertThrows(IllegalArgumentException.class, () -> dispatcher.createBulletinPayload(
                "T", null, "B", "com.whatsapp", "WhatsApp", 0,
                "p", "r", "t", null, List.of(), null, null));
    }

    private static void dispatchPacked(
            BridgeIpcDispatcher dispatcher, String topic, int type, boolean response,
            byte[] body, java.util.UUID session, int seq) {
        byte[] packed = BulletinDistributorCodec.packWithTrailer(body, session, seq, false, 0);
        try (var event = new BridgeApplicationEventCodec.Event(topic, type, response, packed)) {
            dispatcher.dispatchApplicationMessage(event);
        }
    }
}
