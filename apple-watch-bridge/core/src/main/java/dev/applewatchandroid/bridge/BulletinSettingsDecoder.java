package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Read-only native {@code com.apple.private.alloy.bulletindistributor.settings} decoding.
 * Fails closed on missing/invalid trailers, unsupported types, out-of-range enums, or malformed wire bytes.
 */
final class BulletinSettingsDecoder {
    enum Kind {
        SET_SECTION_INFO_RESPONSE,
        SET_SECTION_INFO,
        REMOVE_SECTION,
        SET_ALERT_LEVEL,
        SET_GROUPING,
        SET_SOUND,
        SET_CRITICAL_ALERT
    }

    record SettingEvent(
            Kind kind,
            String sectionId,
            Integer value,
            Boolean mirror,
            BulletinDistributorCodec.SectionInfo sectionInfo) { }

    private BulletinSettingsDecoder() {
    }

    static SettingEvent decode(int type, boolean response, byte[] payload) {
        boolean supported = (type == BulletinDistributorCodec.TYPE_SET_SECTION_INFO)
                || (!response && (type == BulletinDistributorCodec.TYPE_REMOVE_SECTION
                        || type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL
                        || type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING
                        || type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND
                        || type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT));
        if (!supported) return null;
        if (payload == null || payload.length > BridgeApplicationEventCodec.MAX_PAYLOAD) {
            throw new IllegalArgumentException("Invalid bulletin settings size");
        }
        BulletinDistributorCodec.MessageAndTrailer split = BulletinDistributorCodec.splitTrailer(payload);
        try {
            if (split.trailer == null) {
                throw new IllegalArgumentException("Missing valid bulletin settings trailer");
            }
            if (type == BulletinDistributorCodec.TYPE_SET_SECTION_INFO) {
                if (response) {
                    BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(split.messagePayload);
                    return new SettingEvent(Kind.SET_SECTION_INFO_RESPONSE, null, null, null, null);
                }
                BulletinDistributorCodec.SetSectionInfoRequest req =
                        BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(split.messagePayload);
                return new SettingEvent(Kind.SET_SECTION_INFO, req.sectionInfo().sectionId(), null, null, req.sectionInfo());
            }
            if (type == BulletinDistributorCodec.TYPE_REMOVE_SECTION) {
                BulletinDistributorCodec.RemoveSectionRequest req =
                        BulletinDistributorCodec.RemoveSectionRequest.decodeExact(split.messagePayload);
                return new SettingEvent(Kind.REMOVE_SECTION, req.sectionId(), null, null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL) {
                BulletinDistributorCodec.SetNotificationsAlertLevelRequest req =
                        BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(split.messagePayload);
                return new SettingEvent(Kind.SET_ALERT_LEVEL, req.sectionId(), req.level(), req.mirror(), null);
            }
            if (type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING) {
                BulletinDistributorCodec.SetNotificationsGroupingRequest req =
                        BulletinDistributorCodec.SetNotificationsGroupingRequest.decodeExact(split.messagePayload);
                return new SettingEvent(Kind.SET_GROUPING, req.sectionId(), req.grouping(), null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND) {
                BulletinDistributorCodec.SetNotificationsSoundRequest req =
                        BulletinDistributorCodec.SetNotificationsSoundRequest.decodeExact(split.messagePayload);
                return new SettingEvent(Kind.SET_SOUND, req.sectionId(), req.sound(), null, null);
            }
            BulletinDistributorCodec.SetNotificationsCriticalAlertRequest req =
                    BulletinDistributorCodec.SetNotificationsCriticalAlertRequest.decodeExact(split.messagePayload);
            return new SettingEvent(Kind.SET_CRITICAL_ALERT, req.sectionId(), req.criticalAlertSetting(), null, null);
        } finally {
            // splitTrailer may return the caller's array when the suffix is invalid.
            if (split.messagePayload != payload) Arrays.fill(split.messagePayload, (byte) 0);
        }
    }
}
