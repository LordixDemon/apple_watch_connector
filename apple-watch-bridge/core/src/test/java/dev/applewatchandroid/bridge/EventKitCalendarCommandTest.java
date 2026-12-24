package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class EventKitCalendarCommandTest {
    private static final UUID PAIR = UUID.fromString("12345678-1111-1111-1111-123456789012");
    private static final long START = 1_798_070_400_000L; // 2026-12-24T00:00:00Z

    private static EventKitCalendarCommand.Snapshot snapshot() {
        var personal = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        var work = new EventKitCalendarCommand.Calendar(2L, "Work", 0xff00aa44, false);
        var timed = new EventKitCalendarCommand.Event(10L, 1L, "Standup; planning, notes",
                "Line one\nLine two", "Room 1", false, START + 9 * 3_600_000L,
                START + 9 * 3_600_000L + 30 * 60_000L, "FREQ=WEEKLY;BYDAY=MO", 0, 0);
        var allDay = new EventKitCalendarCommand.Event(11L, 2L, "Holiday", "", "", true,
                START, START + 24 * 3_600_000L, "", 1, 1);
        return new EventKitCalendarCommand.Snapshot(List.of(personal, work), List.of(timed, allDay));
    }

    @Test
    public void roundTripsSnapshotAndBuildsNativeResetChanges() {
        var snapshot = snapshot();
        String command = EventKitCalendarCommand.command(snapshot);
        assertTrue(command.startsWith(EventKitCalendarCommand.PREFIX));
        assertTrue(command.length() <= EventKitCalendarCommand.MAX_COMMAND_BYTES);
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertEquals(snapshot, EventKitCalendarCommand.parse(command));

        var changes = EventKitCalendarCommand.changes(PAIR, snapshot);
        assertEquals(5, changes.size());
        var source = (NativeEventKitSyncCodec.SourceChange)
                NativeEventKitSyncCodec.parse(changes.get(0).changeData()).change();
        assertEquals("Default", source.title());
        assertEquals(0, source.sourceKind());

        var firstCalendar = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(changes.get(1).changeData()).change();
        assertEquals("Personal", firstCalendar.title());
        assertEquals("#0088FF", firstCalendar.colorHex());
        assertTrue(firstCalendar.defaultCalendar());
        var secondCalendar = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(changes.get(2).changeData()).change();
        assertEquals("Work", secondCalendar.title());
        assertEquals("#00AA44", secondCalendar.colorHex());
        assertFalse(secondCalendar.defaultCalendar());

        var timed = (NativeEventKitSyncCodec.EventChange)
                NativeEventKitSyncCodec.parse(changes.get(3).changeData()).change();
        assertEquals(firstCalendar.calendarId(), timed.calendarId());
        assertFalse(timed.update());
        assertFalse(timed.hasField11());
        String timedIcs = new String(EventKitIcsCodec.decodeUncompressed(timed.compressedIcs()),
                StandardCharsets.UTF_8);
        assertTrue(timedIcs.contains("SUMMARY:Standup\\; planning\\, notes\r\n"));
        assertTrue(timedIcs.contains("DESCRIPTION:Line one\\nLine two\r\n"));
        assertTrue(timedIcs.contains("LOCATION:Room 1\r\n"));
        assertTrue(timedIcs.contains("RRULE:FREQ=WEEKLY;BYDAY=MO\r\n"));
        assertTrue(timedIcs.contains("DTSTART:20261224T090000Z\r\n"));
        assertTrue(timedIcs.contains("DTEND:20261224T093000Z\r\n"));
        assertTrue(timedIcs.contains("UID:" + timed.eventId().toString().toUpperCase(java.util.Locale.ROOT) + "\r\n"));

        var allDay = (NativeEventKitSyncCodec.EventChange)
                NativeEventKitSyncCodec.parse(changes.get(4).changeData()).change();
        assertEquals(secondCalendar.calendarId(), allDay.calendarId());
        String allDayIcs = new String(EventKitIcsCodec.decodeUncompressed(allDay.compressedIcs()),
                StandardCharsets.UTF_8);
        assertTrue(allDayIcs.contains("DTSTART;VALUE=DATE:20261224\r\n"));
        assertTrue(allDayIcs.contains("DTEND;VALUE=DATE:20261225\r\n"));
        assertTrue(allDayIcs.contains("STATUS:TENTATIVE\r\n"));
        assertTrue(allDayIcs.contains("TRANSP:TRANSPARENT\r\n"));
    }

    @Test
    public void rejectsMalformedCommandsAndSnapshots() {
        assertFalse(OperationalCommandPolicy.isAllowed(EventKitCalendarCommand.PREFIX + "not-base64!"));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitCalendarCommand.parse(EventKitCalendarCommand.PREFIX + "AAAA"));
        var missingCalendar = new EventKitCalendarCommand.Snapshot(List.of(),
                List.of(new EventKitCalendarCommand.Event(1L, 99L, "Orphan", "", "", false,
                        START, START + 60_000L, "", 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(missingCalendar));
        var duplicatePrimary = new EventKitCalendarCommand.Snapshot(List.of(
                new EventKitCalendarCommand.Calendar(1L, "A", 0, true),
                new EventKitCalendarCommand.Calendar(2L, "B", 0, true)), List.of());
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(duplicatePrimary));
    }
}
