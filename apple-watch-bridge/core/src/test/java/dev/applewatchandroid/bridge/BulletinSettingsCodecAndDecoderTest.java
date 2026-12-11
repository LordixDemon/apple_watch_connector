package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public final class BulletinSettingsCodecAndDecoderTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000042");

    private static byte[] hex(String value) {
        return HexFormat.of().parseHex(value);
    }

    private static byte[] pack(byte[] core) {
        return BulletinDistributorCodec.packWithTrailer(core, SESSION, 5, false, 0);
    }

    @Test
    public void extendedSectionInfoFieldsRoundTripAndValidate() {
        var stripped = new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", false, null,
                true, Boolean.TRUE, BulletinDistributorCodec.GROUPING_BY_APP,
                1, 2, 1, 2);
        byte[] encoded = new BulletinDistributorCodec.SetSectionInfoRequest(stripped).encode();
        var decoded = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(encoded).sectionInfo();

        assertEquals("com.chat.app", decoded.sectionId());
        assertEquals("Chat App", decoded.displayName());
        assertFalse(decoded.allowsNotifications());
        assertNull(decoded.icon());
        assertTrue(decoded.iconsStripped());
        assertEquals(Boolean.TRUE, decoded.phoneAllowsNotifications());
        assertEquals(Integer.valueOf(BulletinDistributorCodec.GROUPING_BY_APP), decoded.groupingSetting());
        assertEquals(Integer.valueOf(1), decoded.authorizationStatus());
        assertEquals(Integer.valueOf(2), decoded.phoneAuthorizationStatus());
        assertEquals(Integer.valueOf(1), decoded.lockScreenSetting());
        assertEquals(Integer.valueOf(2), decoded.notificationCenterSetting());

        // Contradictory iconsStripped=true with non-null icon is rejected.
        var icon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(19, new byte[]{1, 2, 3, 4}, false)));
        var badStripped = new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, icon,
                true, null, null, null, null, null, null);
        assertThrows(IllegalArgumentException.class, badStripped::encode);

        // Out-of-range settings fail closed.
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, 3, null, null, null, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, 5, null, null, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, null, null, 3, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, null, null, null, 3).encode());

        // Duplicate field 1 in SetSectionInfoRequest fails closed.
        byte[] dup = Arrays.copyOf(encoded, encoded.length * 2);
        System.arraycopy(encoded, 0, dup, encoded.length, encoded.length);
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(dup));
    }

    @Test
    public void setSectionInfoResponseRoundTripsAndRejectsCorruptWire() {
        byte[] empty = new BulletinDistributorCodec.SetSectionInfoResponse().encode();
        assertEquals(0, empty.length);
        assertNotNull(BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(empty));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(null));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(hex("00")));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(hex("0aff")));

        var decoded = BulletinSettingsDecoder.decode(
                BulletinDistributorCodec.TYPE_SET_SECTION_INFO, true, pack(empty));
        assertNotNull(decoded);
        assertEquals(BulletinSettingsDecoder.Kind.SET_SECTION_INFO_RESPONSE, decoded.kind());
    }

    @Test
    public void removeSectionRequestRoundTripsAndFailsClosed() {
        var req = new BulletinDistributorCodec.RemoveSectionRequest("com.example.removed");
        byte[] encoded = req.encode();
        var decoded = BulletinDistributorCodec.RemoveSectionRequest.decodeExact(encoded);
        assertEquals("com.example.removed", decoded.sectionId());

        var event = BulletinSettingsDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, pack(encoded));
        assertNotNull(event);
        assertEquals(BulletinSettingsDecoder.Kind.REMOVE_SECTION, event.kind());
        assertEquals("com.example.removed", event.sectionId());

        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.RemoveSectionRequest(" ").encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.RemoveSectionRequest("a".repeat(257)).encode());
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveSectionRequest.decodeExact(new byte[0]));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, true, pack(encoded)));
    }

    @Test
    public void alertLevelGroupingSoundAndCriticalAlertRoundTripAndValidateRanges() {
        for (int level = 0; level <= 3; level++) {
            for (boolean mirror : new boolean[]{false, true}) {
                byte[] wire = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(level, "com.app", mirror).encode();
                var parsed = BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(wire);
                assertEquals(level, parsed.level());
                assertEquals("com.app", parsed.sectionId());
                assertEquals(mirror, parsed.mirror());

                var event = BulletinSettingsDecoder.decode(
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false, pack(wire));
                assertNotNull(event);
                assertEquals(BulletinSettingsDecoder.Kind.SET_ALERT_LEVEL, event.kind());
                assertEquals("com.app", event.sectionId());
                assertEquals(Integer.valueOf(level), event.value());
                assertEquals(Boolean.valueOf(mirror), event.mirror());
            }
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(4, "com.app", true).encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(hex("08041207636f6d2e617070")));
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(hex("08011207636f6d2e6170701802")));

        for (int grouping = 0; grouping <= 2; grouping++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsGroupingRequest(grouping, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false, pack(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_GROUPING, event.kind());
            assertEquals(Integer.valueOf(grouping), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsGroupingRequest(3, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsGroupingRequest.decodeExact(hex("08031207636f6d2e617070")));

        for (int sound = 0; sound <= 1; sound++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsSoundRequest(sound, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, false, pack(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_SOUND, event.kind());
            assertEquals(Integer.valueOf(sound), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsSoundRequest(2, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsSoundRequest.decodeExact(hex("08021207636f6d2e617070")));

        for (int critical = 0; critical <= 2; critical++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(critical, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, false, pack(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_CRITICAL_ALERT, event.kind());
            assertEquals(Integer.valueOf(critical), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(3, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsCriticalAlertRequest.decodeExact(hex("08031207636f6d2e617070")));
    }

    @Test
    public void settingsDecoderRejectsMissingTrailerUnsupportedTypesAndPreservesCallerBuffer() {
        byte[] core = new BulletinDistributorCodec.RemoveSectionRequest("com.app").encode();
        assertThrows(IllegalArgumentException.class, () ->
                BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, core));

        byte[] packed = pack(core);
        byte[] copy = packed.clone();
        assertNotNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, packed));
        assertArrayEquals(copy, packed);

        packed[packed.length - 1] = 0x7f;
        assertThrows(IllegalArgumentException.class, () ->
                BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, packed));

        // Sequence ACK (12) and unsupported types return null.
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE, false, pack(new byte[0])));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_SET_SECTION_SUBTYPE_ICON, false, pack(core)));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, true, pack(core)));
    }
}
