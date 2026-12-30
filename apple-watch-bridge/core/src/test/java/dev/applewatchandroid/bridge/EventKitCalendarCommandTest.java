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
        for (int i = 0; i < changes.size(); i++) {
            var parsed = NativeEventKitSyncCodec.parse(changes.get(i).changeData());
            assertEquals(0x8000_0001L + i, parsed.trailer());
        }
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
        assertFalse(OperationalCommandPolicy.isAllowed("EVENTKIT_SYNC_PROBE"));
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

    @Test
    public void boundsTimestampsAndRejectsControlCharacters() {
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        long maxTime = 253_402_300_799_000L;
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(
                        new EventKitCalendarCommand.Event(1L, 1L, "Late", "", "", false,
                                START, maxTime + 1, "", 0, 0)))));
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(
                        new EventKitCalendarCommand.Event(1L, 1L, "Too late start", "", "", false,
                                maxTime, maxTime + 1, "", 0, 0)))));
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(
                        new EventKitCalendarCommand.Calendar(1L, "Line\nBreak", 0, true)), List.of())));
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(
                        new EventKitCalendarCommand.Event(1L, 1L, "Title", "bad\u0001control", "", false,
                                START, START + 60_000L, "", 0, 0)))));
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(
                        new EventKitCalendarCommand.Event(1L, 1L, "Title", "", "", false,
                                START, START + 60_000L, "FREQ=DAILY\u0000", 0, 0)))));
    }

    @Test
    public void encodedSizeMatchesPayloadAndFoldsLongMultibyteIcsLines() {
        String longTitle = "Café ".repeat(40) + "日本語".repeat(30);
        String description = "Line one\nLine two\tTab";
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        var event = new EventKitCalendarCommand.Event(1L, 1L, longTitle, description, "Room 1",
                false, START, START + 3_600_000L, "FREQ=WEEKLY;BYDAY=MO", 0, 0);
        var snapshot = new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(event));
        byte[] encoded = EventKitCalendarCommand.encode(snapshot);
        assertEquals(encoded.length, EventKitCalendarCommand.encodedSnapshotBytes(snapshot));
        String ics = new String(EventKitIcsCodec.decodeUncompressed(
                ((NativeEventKitSyncCodec.EventChange) NativeEventKitSyncCodec.parse(
                        EventKitCalendarCommand.changes(PAIR, snapshot).get(2).changeData()).change())
                        .compressedIcs()), StandardCharsets.UTF_8);
        for (String line : ics.split("\r\n")) {
            assertTrue("ICS line exceeds 75 octets: " + line,
                    line.getBytes(StandardCharsets.UTF_8).length <= 75);
        }
        String unfolded = ics.replace("\r\n ", "");
        assertTrue(unfolded.contains("SUMMARY:Café Café"));
        assertTrue(unfolded.contains("DESCRIPTION:Line one\\nLine two\tTab"));
        assertTrue(unfolded.contains("RRULE:FREQ=WEEKLY;BYDAY=MO"));
    }

    @Test
    public void rejectsOversizedSnapshotsAndKeepsDeterministicIds() {
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        String huge = "x".repeat(32 * 1024);
        var events = new java.util.ArrayList<EventKitCalendarCommand.Event>();
        for (int i = 0; i < 10; i++) {
            events.add(new EventKitCalendarCommand.Event(i + 1L, 1L, "Event " + i, huge, "",
                    false, START + i * 60_000L, START + i * 60_000L + 30_000L, "", 0, 0));
        }
        var oversized = new EventKitCalendarCommand.Snapshot(List.of(calendar), events);
        assertThrows(IllegalArgumentException.class, () -> EventKitCalendarCommand.command(oversized));
        var snapshot = snapshot();
        var first = EventKitCalendarCommand.changes(PAIR, snapshot);
        var second = EventKitCalendarCommand.changes(PAIR, snapshot);
        var other = EventKitCalendarCommand.changes(UUID.randomUUID(), snapshot);
        assertEquals(first.size(), second.size());
        for (int i = 0; i < first.size(); i++) {
            assertEquals(first.get(i).type(), second.get(i).type());
            assertEquals(first.get(i).objectId(), second.get(i).objectId());
            org.junit.Assert.assertArrayEquals(first.get(i).changeData(), second.get(i).changeData());
        }
        assertFalse(first.get(0).objectId().equals(other.get(0).objectId()));
        EventKitCalendarCommand.wipeChanges(first);
        for (var change : first) {
            org.junit.Assert.assertArrayEquals(new byte[change.changeData().length], change.changeData());
        }
    }

    @Test
    public void clampsAllDayEndDateToNextDayAndMaxYearBoundary() {
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        var sameDayAllDay = new EventKitCalendarCommand.Event(1L, 1L, "Same Day", "", "", true,
                START, START + 6 * 3_600_000L, "", 0, 0);
        long dec31Start = EventKitCalendarCommand.MAX_EVENT_TIME_MS - 86_399_000L; // 9999-12-31T00:00:00Z
        var maxYearAllDay = new EventKitCalendarCommand.Event(2L, 1L, "Y9999", "", "", true,
                dec31Start, EventKitCalendarCommand.MAX_EVENT_TIME_MS, "", 0, 0);
        var snapshot = new EventKitCalendarCommand.Snapshot(List.of(calendar),
                List.of(sameDayAllDay, maxYearAllDay));

        var changes = EventKitCalendarCommand.changes(PAIR, snapshot);
        try {
            assertEquals(4, changes.size());
            var sameDayEvent = (NativeEventKitSyncCodec.EventChange)
                    NativeEventKitSyncCodec.parse(changes.get(2).changeData()).change();
            String sameDayIcs = new String(EventKitIcsCodec.decodeUncompressed(sameDayEvent.compressedIcs()),
                    StandardCharsets.UTF_8);
            assertTrue(sameDayIcs.contains("DTSTART;VALUE=DATE:20261224\r\n"));
            assertTrue(sameDayIcs.contains("DTEND;VALUE=DATE:20261225\r\n"));

            var maxYearEvent = (NativeEventKitSyncCodec.EventChange)
                    NativeEventKitSyncCodec.parse(changes.get(3).changeData()).change();
            String maxYearIcs = new String(EventKitIcsCodec.decodeUncompressed(maxYearEvent.compressedIcs()),
                    StandardCharsets.UTF_8);
            assertTrue(maxYearIcs.contains("DTSTART;VALUE=DATE:99991231\r\n"));
            assertTrue(maxYearIcs.contains("DTEND;VALUE=DATE:99991231\r\n"));
        } finally {
            EventKitCalendarCommand.wipeChanges(changes);
        }
    }

    @Test
    public void utf8LengthMatchesStandardUtf8EncodingAcrossCodePointWidths() {
        assertEquals(0, EventKitCalendarCommand.utf8Length(null));
        for (String sample : List.of(
                "",
                "ASCII calendar 123",
                "Café naïve",
                "日本語テスト",
                "\uD83D\uDE00\uD83C\uDF89",
                "\uD800",
                "\uDC00",
                "a\uD800b\uDC00c\uD83D\uDE00é日")) {
            assertEquals(sample.getBytes(StandardCharsets.UTF_8).length,
                    EventKitCalendarCommand.utf8Length(sample));
        }
    }
}
