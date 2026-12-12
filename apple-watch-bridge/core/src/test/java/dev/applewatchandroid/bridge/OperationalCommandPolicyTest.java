package dev.applewatchandroid.bridge;

import org.junit.Test;
import static org.junit.Assert.*;

public class OperationalCommandPolicyTest {
    @Test public void rejectsSetupAndInjectedStdinLines() {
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
    @Test public void acceptsBoundedOrdinaryCommandsAndBoundsReconnectBackoff() {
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
    @Test public void diagnosticInventoryDoesNotExposeCollectionFetchOrRawProtobuf() {
        assertTrue(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND));
        assertTrue(OperationalCommandPolicy.isAllowed(SysdiagnoseCollection.COMMAND));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseCollection.COMMAND + ":flags"));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND + ":archive"));
        assertFalse(OperationalCommandPolicy.isAllowed(SysdiagnoseArchiveInventory.COMMAND + "\nSTOP"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_APP_PROTOBUF:com.apple.private.alloy.sysdiagnose:1:YWJj"));
        assertFalse(OperationalCommandPolicy.isAllowed("FETCH_DIAGNOSTIC_ARCHIVE"));
    }

    @Test public void validatesBulletinSettingsCommandsFailClosed() {
        byte[] remove = new BulletinDistributorCodec.RemoveSectionRequest("com.whatsapp").encode();
        byte[] alert = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.whatsapp", false).encode();
        byte[] grouping = new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                BulletinDistributorCodec.GROUPING_BY_APP, "com.whatsapp").encode();
        byte[] sound = new BulletinDistributorCodec.SetNotificationsSoundRequest(
                BulletinDistributorCodec.SOUND_OFF, "com.whatsapp").encode();
        byte[] critical = new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med").encode();
        byte[] sectionInfo = new BulletinDistributorCodec.SetSectionInfoRequest(
                new BulletinDistributorCodec.SectionInfo("com.whatsapp", "WhatsApp", true, null)).encode();

        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_REMOVE_SECTION, remove)));
        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, alert)));
        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, grouping)));
        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, sound)));
        assertTrue(OperationalCommandPolicy.isAllowed(
                BulletinDistributorCodec.formatSettingsCommand(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, critical)));

        // Unsupported type (13 belongs on SEND_SECTION_INFO:, 18/24 invalid), mismatched payload, or line injection must fail closed.
        String sectionB64 = java.util.Base64.getEncoder().encodeToString(sectionInfo);
        String removeB64 = java.util.Base64.getEncoder().encodeToString(remove);
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:13:" + sectionB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:18:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:24:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:20:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:abc:" + removeB64));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:19:"));
        assertFalse(OperationalCommandPolicy.isAllowed("SEND_BULLETIN_SETTINGS:19:" + removeB64 + "\nSTOP"));
    }

    @Test public void validatesWatchNotificationSettingsCommandsFailClosed() {
        for (String name : new String[]{
                "NOTIFICATION_INDICATOR",
                "NOTIFICATION_SHOW_PREVIEWS",
                "NOTIFICATION_PRIVACY",
                "COVER_TO_MUTE"}) {
            assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":true"));
            assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":false"));
            assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":1"));
            assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:" + name + ":true\nSTOP"));
        }
        assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:notificationIndicator:true"));
        assertFalse(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:UNKNOWN_NOTIF_KEY:false"));
    }
}
