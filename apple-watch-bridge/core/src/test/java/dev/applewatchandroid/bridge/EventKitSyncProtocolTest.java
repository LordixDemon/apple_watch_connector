package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class EventKitSyncProtocolTest {
    private static final String SESSION = "P2026-12-24T00:42:17.997";
    private static final UUID PHONE = UUID.fromString("5A82FF76-E342-4597-9CB8-DEA40701BBDC");
    private static final UUID WATCH = UUID.fromString("C8BCD2A7-7118-446A-8830-468785E12B76");
    private static final UUID GENERATION = UUID.fromString("092CFCE6-06B2-467C-9698-51A5A9F5547C");
    private static final long NOW = 1798063337997L;

    private static byte[] fixture(String name) throws Exception {
        return BridgeTestResources.readBytes("eventkit/session/" + name);
    }

    @Test
    public void roundTripsCapturedStartResetFrame() throws Exception {
        byte[] raw = fixture("start-reset.bin");
        EventKitSyncProtocol.Frame frame = EventKitSyncProtocol.parseRequest(raw);
        assertEquals(EventKitSyncProtocol.START, frame.messageId());
        assertEquals(SESSION, frame.session());
        assertTrue(frame.reset());
        assertEquals(-1L, frame.batchIndex());
        assertTrue(frame.changes().isEmpty());
        assertNotNull(frame.metadata());
        assertEquals(AppleBinaryPropertyList.decode(frame.metadata()),
                AppleBinaryPropertyList.decode(EventKitSyncProtocol.senderMetadata()));
        var header = ClockFaceSyncHeaderCodec.decode(frame.header());
        assertEquals(2, header.version());
        double timeout = frame.deadline() - header.timestamp();
        assertTrue(timeout >= EventKitSyncProtocol.MIN_TIMEOUT && timeout <= EventKitSyncProtocol.MAX_TIMEOUT);
        byte[] rebuilt = EventKitSyncProtocol.start(frame.header(), frame.session(), true, timeout);
        var parsedRebuilt = EventKitSyncProtocol.parseRequest(rebuilt);
        assertEquals(EventKitSyncProtocol.START, parsedRebuilt.messageId());
        assertEquals(SESSION, parsedRebuilt.session());
        assertTrue(parsedRebuilt.reset());
        assertArrayEquals(frame.header(), parsedRebuilt.header());
        assertEquals(frame.deadline(), parsedRebuilt.deadline(), 1e-9);
        assertEquals(AppleBinaryPropertyList.decode(frame.metadata()),
                AppleBinaryPropertyList.decode(parsedRebuilt.metadata()));
    }

    @Test
    public void roundTripsCapturedFullSyncBatchFrame() throws Exception {
        byte[] raw = fixture("batch-full.bin");
        EventKitSyncProtocol.Frame frame = EventKitSyncProtocol.parseRequest(raw);
        assertEquals(EventKitSyncProtocol.BATCH, frame.messageId());
        assertEquals("P2026-12-24T00:42:58.116", frame.session());
        assertFalse(frame.reset());
        assertEquals(0, frame.batchIndex());
        assertEquals(9, frame.changes().size());
        assertNull(frame.metadata());

        var first = frame.changes().get(0);
        assertEquals(1, first.type());
        assertEquals(UUID.fromString("7B2ED4A5-08CD-45A9-AC5E-C8ED5758606E"), first.objectId());
        assertEquals(0, first.version());
        assertNull(first.sequencer());
        var firstChange = (NativeEventKitSyncCodec.SourceChange)
                NativeEventKitSyncCodec.parse(first.changeData()).change();
        assertEquals("Default", firstChange.title());

        var third = frame.changes().get(2);
        var calendar = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(third.changeData()).change();
        assertEquals(UUID.fromString("AB7FF6F6-89DD-4266-B13A-0186F9FFE7CB"), calendar.calendarId());
        assertEquals("Calendar", calendar.title());
        assertNull(calendar.symbolicColor());
        assertEquals("#0088FF", calendar.colorHex());
        assertTrue(calendar.defaultCalendar());
        assertFalse(calendar.taskList());

        var reminders = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(frame.changes().get(5).changeData()).change();
        assertEquals("Reminders", reminders.title());
        assertTrue(reminders.taskList());
        assertEquals("custom", reminders.symbolicColor());
        assertEquals("#007AFF", reminders.colorHex());
        assertEquals(1, reminders.calendarType());

        var mirror = (NativeEventKitSyncCodec.CalendarChange)
                NativeEventKitSyncCodec.parse(frame.changes().get(4).changeData()).change();
        assertEquals("Mirror Test", mirror.title());
        assertEquals("green", mirror.symbolicColor());
        assertEquals(3, mirror.calendarType());
        assertFalse(mirror.defaultCalendar());
        assertFalse(mirror.taskList());

        List<UUID> eventIds = new ArrayList<>();
        for (var envelope : frame.changes()) {
            var change = NativeEventKitSyncCodec.parse(envelope.changeData()).change();
            if (change instanceof NativeEventKitSyncCodec.EventChange event) {
                eventIds.add(event.eventId());
                assertEquals(event.eventId(), envelope.objectId());
            }
        }
        assertEquals(3, eventIds.size());
        assertTrue(eventIds.contains(UUID.fromString("825D7C43-A565-4C33-A198-8240697FFB7D")));

        assertArrayEquals(raw, EventKitSyncProtocol.batch(frame.header(), frame.session(),
                (int) frame.batchIndex(), frame.changes()));
    }

    @Test
    public void roundTripsCapturedEndFrame() throws Exception {
        byte[] raw = fixture("end.bin");
        EventKitSyncProtocol.Frame frame = EventKitSyncProtocol.parseRequest(raw);
        assertEquals(EventKitSyncProtocol.END, frame.messageId());
        assertEquals("P2026-12-24T00:43:04.609", frame.session());
        assertFalse(frame.reset());
        assertEquals(-1L, frame.batchIndex());
        assertTrue(frame.changes().isEmpty());
        assertArrayEquals(raw, EventKitSyncProtocol.end(frame.header(), frame.session()));
    }

    @Test
    public void parsesCapturedStartResponse() throws Exception {
        EventKitSyncProtocol.Response response = EventKitSyncProtocol.parseResponse(fixture("start-response.bin"));
        assertEquals(EventKitSyncProtocol.START, response.type());
        assertEquals("P2026-12-24T00:44:45.000", response.session());
        assertTrue(response.accepted());
        assertFalse(response.hasError());
        assertFalse(response.didRollback());
        assertEquals(2, response.header().version());
    }

    @Test
    public void buildsStartBatchEndFromScratch() {
        byte[] header = ClockFaceSyncHeaderCodec.header(PHONE, GENERATION, 7, NOW, Map.of(PHONE, 1L, WATCH, 1L));
        UUID calendarId = UUID.fromString("59226EB5-CEC2-4214-883A-EB3CC0BE8CDE");
        UUID eventId = UUID.fromString("825D7C43-A565-4C33-A198-8240697FFB7D");
        UUID sourceId = UUID.fromString("7B2ED4A5-08CD-45A9-AC5E-C8ED5758606E");
        byte[] ics = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n".getBytes(StandardCharsets.UTF_8);

        var source = NativeEventKitSyncCodec.source(sourceId, "Default", 0L);
        var calendar = NativeEventKitSyncCodec.calendar(calendarId, "Calendar", "blue", "#0088FF", 1L);
        var event = NativeEventKitSyncCodec.eventInsert(calendarId, eventId, 819766800.0, ics, 2L);
        var changes = List.of(
                new EventKitSyncProtocol.ChangeEnvelope(1, sourceId, 0, NativeEventKitSyncCodec.encode(source)),
                new EventKitSyncProtocol.ChangeEnvelope(1, calendarId, 0, NativeEventKitSyncCodec.encode(calendar)),
                new EventKitSyncProtocol.ChangeEnvelope(1, eventId, 0, NativeEventKitSyncCodec.encode(event)));

        byte[] start = EventKitSyncProtocol.start(header, SESSION, true, 120.0);
        var parsedStart = EventKitSyncProtocol.parseRequest(start);
        assertEquals(EventKitSyncProtocol.START, parsedStart.messageId());
        assertTrue(parsedStart.reset());
        assertEquals(SESSION, parsedStart.session());
        assertEquals(ClockFaceSyncHeaderCodec.decode(header).timestamp() + 120.0, parsedStart.deadline(), 1e-9);
        assertEquals(AppleBinaryPropertyList.decode(EventKitSyncProtocol.senderMetadata()),
                AppleBinaryPropertyList.decode(parsedStart.metadata()));

        byte[] batch = EventKitSyncProtocol.batch(header, SESSION, 0, changes);
        var parsedBatch = EventKitSyncProtocol.parseRequest(batch);
        assertEquals(EventKitSyncProtocol.BATCH, parsedBatch.messageId());
        assertEquals(3, parsedBatch.changes().size());
        assertEquals(sourceId, parsedBatch.changes().get(0).objectId());
        assertArrayEquals(changes.get(1).changeData(), parsedBatch.changes().get(1).changeData());

        byte[] end = EventKitSyncProtocol.end(header, SESSION);
        var parsedEnd = EventKitSyncProtocol.parseRequest(end);
        assertEquals(EventKitSyncProtocol.END, parsedEnd.messageId());
        assertEquals(SESSION, parsedEnd.session());
    }

    @Test
    public void routesEventKitServicesOnClassC() {
        var sync = IdsApplicationRoute.forTopic(NativeEventKitSyncCodec.TOPIC);
        var mutation = IdsApplicationRoute.forTopic(NativeEventKitSyncCodec.MUTATION_TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, sync.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, mutation.idsProtectionClass);
    }

    @Test
    public void rejectsMalformedFramesAndChanges() throws Exception {
        byte[] start = fixture("start-reset.bin");
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.parseRequest(Arrays.copyOf(start, start.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.parseRequest(new byte[]{0x67, 0, 0}));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.start(new byte[10], SESSION, true, 120.0));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.start(ClockFaceSyncHeaderCodec.header(PHONE, GENERATION, 1, NOW,
                        Map.of(PHONE, 1L, WATCH, 1L)), SESSION, true, 10.0));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.parseChange(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.parseRequest(new byte[]{0x68, 0, 0, 0x0a, 0}));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.parseResponse(new byte[]{0x66, 0}));
    }

    @Test
    public void frameCloseZeroesBuffersAndValidateRequestChecksFrames() throws Exception {
        byte[] startRaw = fixture("start-reset.bin");
        byte[] batchRaw = fixture("batch-full.bin");
        byte[] endRaw = fixture("end.bin");

        EventKitSyncProtocol.Frame startFrame = EventKitSyncProtocol.parseRequest(startRaw);
        try {
            assertFalse(Arrays.equals(new byte[startFrame.header().length], startFrame.header()));
            assertFalse(Arrays.equals(new byte[startFrame.metadata().length], startFrame.metadata()));
        } finally {
            startFrame.close();
        }
        assertArrayEquals(new byte[startFrame.header().length], startFrame.header());
        assertArrayEquals(new byte[startFrame.metadata().length], startFrame.metadata());

        EventKitSyncProtocol.Frame batchFrame = EventKitSyncProtocol.parseRequest(batchRaw);
        try {
            assertFalse(Arrays.equals(new byte[batchFrame.header().length], batchFrame.header()));
            assertFalse(batchFrame.changes().isEmpty());
            for (var change : batchFrame.changes()) {
                assertFalse(Arrays.equals(new byte[change.changeData().length], change.changeData()));
            }
        } finally {
            batchFrame.close();
        }
        assertArrayEquals(new byte[batchFrame.header().length], batchFrame.header());
        for (var change : batchFrame.changes()) {
            assertArrayEquals(new byte[change.changeData().length], change.changeData());
        }

        EventKitSyncProtocol.validateRequest(startRaw);
        EventKitSyncProtocol.validateRequest(batchRaw);
        EventKitSyncProtocol.validateRequest(endRaw);
        assertThrows(IllegalArgumentException.class, () -> EventKitSyncProtocol.validateRequest(null));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.validateRequest(Arrays.copyOf(startRaw, startRaw.length - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.validateRequest(new byte[]{0x67, 0, 0}));
        assertThrows(IllegalArgumentException.class,
                () -> EventKitSyncProtocol.validateRequest(new byte[]{0x68, 0, 0, 0x0a, 0}));
    }
}
