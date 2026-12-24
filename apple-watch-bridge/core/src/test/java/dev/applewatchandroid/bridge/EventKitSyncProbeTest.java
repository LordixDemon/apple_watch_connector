package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.Test;

public final class EventKitSyncProbeTest {
    @Test
    public void buildsOneSourceCalendarAndUpcomingEvent() {
        UUID pair = UUID.fromString("12345678-1111-1111-1111-123456789012");
        UUID request = UUID.fromString("12345678-2222-2222-2222-123456789012");
        long now = 1798063337997L;
        var changes = EventKitSyncProbe.changes(pair, request, now);
        assertEquals(3, changes.size());
        assertEquals(1, changes.get(0).type());
        assertEquals(1, changes.get(1).type());
        assertEquals(1, changes.get(2).type());

        var source = (NativeEventKitSyncCodec.SourceChange)
                NativeEventKitSyncCodec.parse(changes.get(0).changeData()).change();
        assertEquals("Default", source.title());
        assertEquals(0, source.sourceKind());
        assertEquals(source.persistentId(), changes.get(0).objectId());

        var calendar = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(changes.get(1).changeData()).change();
        assertEquals(EventKitSyncProbe.CALENDAR_TITLE, calendar.title());
        assertNull(calendar.symbolicColor());
        assertEquals("#0088FF", calendar.colorHex());
        assertEquals(0, calendar.calendarType());
        assertTrue(calendar.defaultCalendar());
        assertFalse(calendar.taskList());
        assertEquals(calendar.calendarId(), changes.get(1).objectId());

        var event = (NativeEventKitSyncCodec.EventChange)
                NativeEventKitSyncCodec.parse(changes.get(2).changeData()).change();
        assertEquals(calendar.calendarId(), event.calendarId());
        assertEquals(event.eventId(), changes.get(2).objectId());
        assertFalse(event.update());
        assertEquals(1, event.revision());
        assertFalse(event.hasField11());
        assertTrue(event.startCocoaSeconds() * 1000.0 + 978_307_200_000.0 > now);
        assertTrue(EventKitIcsCodec.isUncompressed(event.compressedIcs()));
        String ics = new String(EventKitIcsCodec.decodeUncompressed(event.compressedIcs()), StandardCharsets.UTF_8);
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n"));
        assertTrue(ics.contains("SUMMARY:" + EventKitSyncProbe.EVENT_TITLE + "\r\n"));
        assertTrue(ics.contains("UID:" + event.eventId().toString().toUpperCase(java.util.Locale.ROOT) + "\r\n"));
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"));
    }

    @Test
    public void probeCommandIsAllowedByOperationalPolicy() {
        assertTrue(OperationalCommandPolicy.isAllowed(EventKitSyncProbe.COMMAND));
    }
}
