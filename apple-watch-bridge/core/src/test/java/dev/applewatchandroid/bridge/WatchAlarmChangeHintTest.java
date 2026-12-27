package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Test;

public final class WatchAlarmChangeHintTest {
    private static final String UUID_1 = "581C129D-0000-4000-8000-000000000001";
    private static final String UUID_2 = "7A233FFF-0000-4000-8000-000000000002";
    private static final long NOW = 1_797_018_259_000L;

    private static AppleBinaryPropertyList.CocoaDate cocoa(long epochMs) {
        return new AppleBinaryPropertyList.CocoaDate((epochMs - 978_307_200_000L) / 1000.0);
    }

    private static byte[] encodeBackup(String domain, String key, byte[] value) {
        var out = new ByteArrayOutputStream();
        writeField(out, 2, domain.getBytes(StandardCharsets.UTF_8));
        var entry = new ByteArrayOutputStream();
        writeField(entry, 1, key.getBytes(StandardCharsets.UTF_8));
        if (value != null) {
            writeField(entry, 2, value);
        }
        writeField(out, 3, entry.toByteArray());
        return out.toByteArray();
    }

    private static byte[] alarmsBackup(List<Map<String, Object>> alarms) {
        byte[] plist = AppleBinaryPropertyList.encode(
                Map.of("MTAlarms", alarms, "MTSleepAlarms", List.of()));
        return encodeBackup(WatchAlarmChangeHint.DOMAIN, WatchAlarmChangeHint.ALARMS_KEY, plist);
    }

    private static void writeField(ByteArrayOutputStream out, int number, byte[] value) {
        out.write((number << 3) | 2);
        int len = value.length;
        while (len >= 0x80) {
            out.write((len & 0x7f) | 0x80);
            len >>>= 7;
        }
        out.write(len);
        out.writeBytes(value);
    }

    @Test
    public void filtersDomainAndKeyAndReturnsEmptyListWhenNoRecentAction() {
        byte[] otherDomain = encodeBackup("com.apple.nano", "MTAlarms",
                AppleBinaryPropertyList.encode(Map.of("MTAlarms", List.of())));
        assertNull(WatchAlarmChangeHint.eventsFromBackupPayload(otherDomain, NOW));

        byte[] otherKey = encodeBackup(WatchAlarmChangeHint.DOMAIN, "MTTimers",
                AppleBinaryPropertyList.encode(Map.of("MTTimers", List.of())));
        assertNull(WatchAlarmChangeHint.eventsFromBackupPayload(otherKey, NOW));

        byte[] emptyAlarms = alarmsBackup(List.of());
        List<WatchAlarmChangeHint.Action> actions =
                WatchAlarmChangeHint.eventsFromBackupPayload(emptyAlarms, NOW);
        assertNotNull(actions);
        assertTrue(actions.isEmpty());
        assertEquals(List.of("WATCH_ALARM_HINT"), WatchAlarmChangeHint.formatLines(actions));

        // Null value (all alarms cleared) still yields hint.
        byte[] cleared = encodeBackup(WatchAlarmChangeHint.DOMAIN, WatchAlarmChangeHint.ALARMS_KEY, null);
        assertEquals(List.of(), WatchAlarmChangeHint.eventsFromBackupPayload(cleared, NOW));
    }

    @Test
    public void extractsRecentSnoozeAndDismissWithoutLeakingLabels() {
        var snoozed = new HashMap<String, Object>();
        snoozed.put("MTAlarmID", UUID_1.toLowerCase(Locale.ROOT));
        snoozed.put("MTAlarmTitle", "Secret Morning Meeting");
        snoozed.put("MTAlarmHour", 7L);
        snoozed.put("MTAlarmSnoozeFireDate", cocoa(NOW + 540_000L));
        snoozed.put("MTAlarmDismissDate", cocoa(NOW - 86_400_000L)); // stale yesterday dismiss
        snoozed.put("MTAlarmLastModifiedDate", cocoa(NOW - 1_000L));

        var dismissed = new HashMap<String, Object>();
        dismissed.put("MTAlarmID", UUID_2);
        dismissed.put("MTAlarmTitle", "Take Meds");
        dismissed.put("MTAlarmDismissDate", cocoa(NOW - 2_000L));
        dismissed.put("MTAlarmLastModifiedDate", cocoa(NOW - 1_500L));

        // Edited alarm with stale yesterday dismiss must NOT emit DISMISSED!
        var editedWithOldDismiss = new HashMap<String, Object>();
        editedWithOldDismiss.put("MTAlarmID", "99999999-0000-4000-8000-000000000003");
        editedWithOldDismiss.put("MTAlarmDismissDate", cocoa(NOW - 86_400_000L));
        editedWithOldDismiss.put("MTAlarmLastModifiedDate", cocoa(NOW - 500L));

        byte[] payload = alarmsBackup(List.of(
                Map.of("$MTAlarm", snoozed),
                Map.of("$MTAlarm", dismissed),
                Map.of("$MTAlarm", editedWithOldDismiss)));

        List<WatchAlarmChangeHint.Action> actions =
                WatchAlarmChangeHint.eventsFromBackupPayload(payload, NOW);
        assertNotNull(actions);
        assertEquals(2, actions.size());

        assertEquals(WatchAlarmChangeHint.ActionKind.SNOOZED, actions.get(0).kind());
        assertEquals(UUID_1, actions.get(0).alarmId());
        assertEquals(NOW + 540_000L, actions.get(0).atMs());
        assertTrue(actions.get(0).matchesWatchIdentifier("x-apple-clock:alarm?id=" + UUID_1.toLowerCase(Locale.ROOT)));

        assertEquals(WatchAlarmChangeHint.ActionKind.DISMISSED, actions.get(1).kind());
        assertEquals(UUID_2, actions.get(1).alarmId());
        assertEquals(NOW - 2_000L, actions.get(1).atMs());

        List<String> lines = WatchAlarmChangeHint.formatLines(actions);
        assertEquals(3, lines.size());
        assertEquals("WATCH_ALARM_HINT", lines.get(0));
        assertEquals("WATCH_ALARM_ACTION:SNOOZED:" + UUID_1 + ":" + (NOW + 540_000L), lines.get(1));
        assertEquals("WATCH_ALARM_ACTION:DISMISSED:" + UUID_2 + ":" + (NOW - 2_000L), lines.get(2));
        for (String line : lines) {
            assertFalse(line.contains("Secret"));
            assertFalse(line.contains("Meds"));
        }
        assertEquals(actions.get(0), WatchAlarmChangeHint.parseActionLine(lines.get(1)));
        assertEquals(actions.get(1), WatchAlarmChangeHint.parseActionLine(lines.get(2)));
    }

    @Test
    public void supportsDismissedDateFallbackKeyAndGuardsCocoaOverflowAndBadIds() {
        var fallbackKey = new HashMap<String, Object>();
        fallbackKey.put("MTAlarmID", UUID_1);
        fallbackKey.put("MTAlarmDismissedDate", cocoa(NOW - 3_000L));
        fallbackKey.put("MTAlarmLastModifiedDate", cocoa(NOW - 2_500L));

        var overflowCocoa = new HashMap<String, Object>();
        overflowCocoa.put("MTAlarmID", UUID_2);
        overflowCocoa.put("MTAlarmSnoozeFireDate", new AppleBinaryPropertyList.CocoaDate(1e15));
        overflowCocoa.put("MTAlarmLastModifiedDate", cocoa(NOW - 100L));

        var badColonId = new HashMap<String, Object>();
        badColonId.put("MTAlarmID", "bad:id\nINJECT");
        badColonId.put("MTAlarmDismissDate", cocoa(NOW - 1_000L));
        badColonId.put("MTAlarmLastModifiedDate", cocoa(NOW - 1_000L));

        var oversizedId = new HashMap<String, Object>();
        oversizedId.put("MTAlarmID", "a".repeat(65));
        oversizedId.put("MTAlarmDismissDate", cocoa(NOW - 1_000L));
        oversizedId.put("MTAlarmLastModifiedDate", cocoa(NOW - 1_000L));

        byte[] payload = alarmsBackup(List.of(
                Map.of("$MTAlarm", fallbackKey),
                Map.of("$MTAlarm", overflowCocoa),
                Map.of("$MTAlarm", badColonId),
                Map.of("$MTAlarm", oversizedId)));

        List<WatchAlarmChangeHint.Action> actions =
                WatchAlarmChangeHint.eventsFromBackupPayload(payload, NOW);
        assertNotNull(actions);
        assertEquals(1, actions.size());
        assertEquals(WatchAlarmChangeHint.ActionKind.DISMISSED, actions.get(0).kind());
        assertEquals(UUID_1, actions.get(0).alarmId());
    }

    @Test
    public void malformedPayloadsAndLinesFailClosed() {
        byte[] valid = alarmsBackup(List.of());
        for (int cut = 1; cut < valid.length; cut++) {
            assertNull("Truncated at " + cut + " must return null",
                    WatchAlarmChangeHint.eventsFromBackupPayload(Arrays.copyOf(valid, cut), NOW));
        }
        assertNull(WatchAlarmChangeHint.eventsFromBackupPayload(null, NOW));
        assertNull(WatchAlarmChangeHint.events(null, NOW));

        // Corrupt bplist inside MTAlarms returns null.
        byte[] corruptPlist = encodeBackup(WatchAlarmChangeHint.DOMAIN, WatchAlarmChangeHint.ALARMS_KEY,
                new byte[]{1, 2, 3, 4});
        assertNull(WatchAlarmChangeHint.eventsFromBackupPayload(corruptPlist, NOW));

        // Strict parseActionLine checks.
        assertNull(WatchAlarmChangeHint.parseActionLine(null));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_HINT"));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_ACTION:UNKNOWN:" + UUID_1 + ":" + NOW));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_ACTION:SNOOZED:bad id:" + NOW));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_ACTION:SNOOZED:" + UUID_1 + ":0"));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_ACTION:SNOOZED:" + UUID_1 + ":-5"));
        assertNull(WatchAlarmChangeHint.parseActionLine("WATCH_ALARM_ACTION:SNOOZED:" + UUID_1 + ":99999999999999"));
        assertThrows(IllegalArgumentException.class,
                () -> new WatchAlarmChangeHint.Action(WatchAlarmChangeHint.ActionKind.SNOOZED, "a:b", NOW));
    }
}
