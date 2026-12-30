package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.junit.Test;

public final class EventKitSyncCodecTest {
    private static final UUID CALENDAR = UUID.fromString("AB7FF6F6-89DD-4266-B13A-0186F9FFE7CB");
    private static final UUID EVENT = UUID.fromString("825D7C43-A565-4C33-A198-8240697FFB7D");

    private static byte[] fixture(String name) throws Exception {
        return BridgeTestResources.readBytes("eventkit/" + name);
    }

    @Test
    public void roundTripsCapturedSourceWrapper() throws Exception {
        byte[] raw = fixture("source-default.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.SourceChange);
        var source = (NativeEventKitSyncCodec.SourceChange) message.change();
        assertEquals(UUID.fromString("7B2ED4A5-08CD-45A9-AC5E-C8ED5758606E"), source.persistentId());
        assertEquals("Default", source.title());
        assertEquals(0x1b7a3c93L, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void roundTripsCapturedMinimalCalendarWrapper() throws Exception {
        byte[] raw = fixture("calendar-minimal.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.CalendarChange);
        var calendar = (NativeEventKitSyncCodec.CalendarChange) message.change();
        assertEquals(CALENDAR, calendar.calendarId());
        assertNull(calendar.title());
        assertNull(calendar.symbolicColor());
        assertNull(calendar.colorHex());
        assertEquals(0, calendar.calendarType());
        assertEquals(0x1b7a3c86L, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void roundTripsCapturedCalendarCreateWrapper() throws Exception {
        byte[] raw = fixture("calendar-create.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.CalendarChange);
        var calendar = (NativeEventKitSyncCodec.CalendarChange) message.change();
        assertEquals(UUID.fromString("59226EB5-CEC2-4214-883A-EB3CC0BE8CDE"), calendar.calendarId());
        assertEquals("Mirror Test", calendar.title());
        assertEquals("green", calendar.symbolicColor());
        assertEquals("#83D754", calendar.colorHex());
        assertEquals(3, calendar.calendarType());
        assertEquals(0x1b7a3c87L, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void roundTripsCapturedEventInsertWrapper() throws Exception {
        byte[] raw = fixture("event-insert.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.EventChange);
        var event = (NativeEventKitSyncCodec.EventChange) message.change();
        assertEquals(CALENDAR, event.calendarId());
        assertEquals(EVENT, event.eventId());
        assertEquals(819766800.0, event.startCocoaSeconds(), 0.0);
        assertFalse(event.update());
        assertEquals(1, event.revision());
        assertEquals(548, event.compressedIcs().length);
        assertTrue(EventKitIcsCodec.isCompressedLzvn(event.compressedIcs()));
        assertEquals(0x1b7a3c7dL, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void roundTripsCapturedEventUpdateWrapper() throws Exception {
        byte[] raw = fixture("event-update.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.EventChange);
        var event = (NativeEventKitSyncCodec.EventChange) message.change();
        assertEquals(CALENDAR, event.calendarId());
        assertEquals(EVENT, event.eventId());
        assertEquals(819766800.0, event.startCocoaSeconds(), 0.0);
        assertTrue(event.update());
        assertEquals(2, event.revision());
        assertEquals(660, event.compressedIcs().length);
        assertTrue(EventKitIcsCodec.isCompressedLzvn(event.compressedIcs()));
        assertEquals(0x1b7a3c80L, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void roundTripsCapturedEventDeletionWrapper() throws Exception {
        byte[] raw = fixture("event-delete.bin");
        NativeEventKitSyncCodec.Message message = NativeEventKitSyncCodec.parse(raw);
        assertTrue(message.change() instanceof NativeEventKitSyncCodec.DeletionChange);
        var deletion = (NativeEventKitSyncCodec.DeletionChange) message.change();
        assertEquals(CALENDAR, deletion.calendarId());
        assertEquals(UUID.fromString("B7180E76-BEB3-405F-AC0E-3BB6B5A5D094"), deletion.eventId());
        assertEquals(0x1b7a3c7aL, message.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(message));
    }

    @Test
    public void buildsUncompressedLzfseIcsBlock() {
        byte[] ics = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] block = EventKitIcsCodec.encodeUncompressed(ics);
        assertEquals(ics.length + 12, block.length);
        assertEquals('b', block[0]);
        assertEquals('v', block[1]);
        assertEquals('x', block[2]);
        assertEquals('-', block[3]);
        assertEquals(ics.length, (block[4] & 255) | ((block[5] & 255) << 8)
                | ((block[6] & 255) << 16) | ((block[7] & 255) << 24));
        assertEquals('b', block[block.length - 4]);
        assertEquals('v', block[block.length - 3]);
        assertEquals('x', block[block.length - 2]);
        assertEquals('$', block[block.length - 1]);
        assertTrue(EventKitIcsCodec.isUncompressed(block));
        assertArrayEquals(ics, EventKitIcsCodec.decodeUncompressed(block));
    }

    @Test
    public void buildsEventInsertWithUncompressedIcs() throws Exception {
        byte[] ics = fixture("event-insert.ics");
        NativeEventKitSyncCodec.Message built = NativeEventKitSyncCodec.eventInsert(
                CALENDAR, EVENT, 819766800.0, ics, 0x1b7a3c7dL);
        byte[] raw = NativeEventKitSyncCodec.encode(built);
        NativeEventKitSyncCodec.Message parsed = NativeEventKitSyncCodec.parse(raw);
        assertTrue(parsed.change() instanceof NativeEventKitSyncCodec.EventChange);
        var event = (NativeEventKitSyncCodec.EventChange) parsed.change();
        assertEquals(CALENDAR, event.calendarId());
        assertEquals(EVENT, event.eventId());
        assertEquals(819766800.0, event.startCocoaSeconds(), 0.0);
        assertFalse(event.update());
        assertEquals(1, event.revision());
        assertTrue(EventKitIcsCodec.isUncompressed(event.compressedIcs()));
        assertArrayEquals(ics, EventKitIcsCodec.decodeUncompressed(event.compressedIcs()));
        assertEquals(0x1b7a3c7dL, parsed.trailer());
    }

    @Test
    public void buildsCalendarAndDeletionMessages() {
        UUID calendarId = UUID.fromString("59226EB5-CEC2-4214-883A-EB3CC0BE8CDE");
        NativeEventKitSyncCodec.Message calendar = NativeEventKitSyncCodec.calendar(
                calendarId, "Mirror Test", "green", "#83D754", 1L);
        var parsedCalendar = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(NativeEventKitSyncCodec.encode(calendar)).change();
        assertEquals(calendarId, parsedCalendar.calendarId());
        assertEquals("Mirror Test", parsedCalendar.title());
        assertEquals("green", parsedCalendar.symbolicColor());
        assertEquals("#83D754", parsedCalendar.colorHex());
        assertEquals(3, parsedCalendar.calendarType());

        NativeEventKitSyncCodec.Message minimal = NativeEventKitSyncCodec.minimalCalendar(calendarId, 2L);
        var parsedMinimal = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(NativeEventKitSyncCodec.encode(minimal)).change();
        assertNull(parsedMinimal.title());
        assertEquals(0, parsedMinimal.calendarType());

        NativeEventKitSyncCodec.Message deletion = NativeEventKitSyncCodec.eventDelete(CALENDAR, EVENT, 3L);
        var parsedDeletion = (NativeEventKitSyncCodec.DeletionChange)
                NativeEventKitSyncCodec.parse(NativeEventKitSyncCodec.encode(deletion)).change();
        assertEquals(CALENDAR, parsedDeletion.calendarId());
        assertEquals(EVENT, parsedDeletion.eventId());
    }

    @Test
    public void acceptsOptionalMissingOuterTrailer() {
        NativeEventKitSyncCodec.Message noTrailer = NativeEventKitSyncCodec.source(
                UUID.fromString("7B2ED4A5-08CD-45A9-AC5E-C8ED5758606E"), "Default",
                NativeEventKitSyncCodec.NO_TRAILER);
        byte[] raw = NativeEventKitSyncCodec.encode(noTrailer);
        NativeEventKitSyncCodec.Message parsed = NativeEventKitSyncCodec.parse(raw);
        assertEquals(NativeEventKitSyncCodec.NO_TRAILER, parsed.trailer());
        assertArrayEquals(raw, NativeEventKitSyncCodec.encode(parsed));
    }

    @Test
    public void rejectsMalformedChanges() throws Exception {
        byte[] insert = fixture("event-insert.bin");
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.parse(Arrays.copyOf(insert, insert.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.parse(new byte[]{0x0a, 0x7f, 0x00}));
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.parse(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.source(UUID.randomUUID(), "", 0L));
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.source(UUID.randomUUID(), "Default", -2L));
        assertThrows(IllegalArgumentException.class,
                () -> NativeEventKitSyncCodec.source(UUID.randomUUID(), "Default", 0x1_0000_0000L));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitIcsCodec.encodeUncompressed("not a calendar".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitIcsCodec.decodeUncompressed(new byte[]{'b', 'v', 'x', '-', 1, 0, 0, 0, 'x', 'b', 'v', 'x', '$'}));
    }

    @Test
    public void parseCalendarAcceptsWatchExtraWire2AttributesAndRejectsOversizedField16() {
        UUID calendarId = UUID.fromString("59226EB5-CEC2-4214-883A-EB3CC0BE8CDE");
        byte[] valid = buildCalendarWithExtraAttribute(calendarId, 16, "ext-16".getBytes(StandardCharsets.UTF_8),
                17, "ext-17".getBytes(StandardCharsets.UTF_8),
                22, "ext-22".getBytes(StandardCharsets.UTF_8));
        NativeEventKitSyncCodec.Message parsed = NativeEventKitSyncCodec.parse(valid);
        var calendar = (NativeEventKitSyncCodec.CalendarChange) parsed.change();
        assertEquals(calendarId, calendar.calendarId());
        assertEquals("Extra Attrs", calendar.title());
        assertEquals("#112233", calendar.colorHex());

        byte[] oversized = buildCalendarWithExtraAttribute(calendarId, 16, new byte[4097]);
        assertThrows(IllegalArgumentException.class, () -> NativeEventKitSyncCodec.parse(oversized));
    }

    private static byte[] buildCalendarWithExtraAttribute(UUID calendarId, Object... extraFieldPairs) {
        try (var attrs = new WipeableByteArrayOutputStream();
             var sourceRef = new WipeableByteArrayOutputStream();
             var inner = new WipeableByteArrayOutputStream();
             var outer = new WipeableByteArrayOutputStream()) {
            ClockFaceSyncHeaderCodec.field(attrs, 1,
                    calendarId.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
            ClockFaceSyncHeaderCodec.field(attrs, 2, "Extra Attrs".getBytes(StandardCharsets.UTF_8));
            ClockFaceSyncHeaderCodec.field(attrs, 19, "#112233".getBytes(StandardCharsets.UTF_8));
            ClockFaceSyncHeaderCodec.integer(attrs, 20, 2);
            for (int i = 0; i < extraFieldPairs.length; i += 2) {
                ClockFaceSyncHeaderCodec.field(attrs, (Integer) extraFieldPairs[i], (byte[]) extraFieldPairs[i + 1]);
            }
            ClockFaceSyncHeaderCodec.integer(sourceRef, 2, 1);
            ClockFaceSyncHeaderCodec.field(inner, 1, sourceRef.toByteArray());
            ClockFaceSyncHeaderCodec.field(inner, 2,
                    calendarId.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
            ClockFaceSyncHeaderCodec.field(inner, 3, attrs.toByteArray());
            ClockFaceSyncHeaderCodec.integer(inner, 5, 1);
            ClockFaceSyncHeaderCodec.integer(inner, 7, 1);
            ClockFaceSyncHeaderCodec.field(outer, 2, inner.toByteArray());
            return outer.toByteArray();
        }
    }

    @Test
    public void wipeableByteArrayOutputStreamGrowsValidatesAndWipes() {
        byte[] expected = new byte[128];
        for (int i = 0; i < expected.length; i++) expected[i] = (byte) (i + 1);
        try (var stream = new WipeableByteArrayOutputStream(0)) {
            stream.write(expected[0]);
            stream.write(expected, 1, 15);
            stream.write(expected, 16, 0);
            stream.write(expected, 16, expected.length - 16);
            assertArrayEquals(expected, stream.toByteArray());

            assertThrows(NullPointerException.class, () -> stream.write(null, 0, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> stream.write(expected, -1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> stream.write(expected, 0, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> stream.write(expected, expected.length, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> stream.write(expected, 100, 29));

            stream.wipe();
            assertEquals(0, stream.size());
            assertEquals(0, stream.toByteArray().length);
            stream.write(0x42);
            assertArrayEquals(new byte[]{0x42}, stream.toByteArray());
        }
    }
}
