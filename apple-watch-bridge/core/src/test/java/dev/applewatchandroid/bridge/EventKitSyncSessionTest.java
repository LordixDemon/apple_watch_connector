package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class EventKitSyncSessionTest {
    private static final UUID PAIR = UUID.randomUUID();
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID PHONE = UUID.fromString("5A82FF76-E342-4597-9CB8-DEA40701BBDC");
    private static final UUID WATCH = UUID.fromString("C8BCD2A7-7118-446A-8830-468785E12B76");
    private static final UUID GENERATION = UUID.fromString("092CFCE6-06B2-467C-9698-51A5A9F5547C");
    private static final String SESSION = "P2026-12-24T00:42:17.997";
    private static final long NOW = 1798063337997L;
    private static final String TOPIC = NativeEventKitSyncCodec.TOPIC;

    private static byte[] header(UUID sender, long sequence, long unixMs) {
        return ClockFaceSyncHeaderCodec.header(sender, GENERATION, sequence, unixMs,
                Map.of(PHONE, 1L, WATCH, 1L));
    }

    private static void field(ByteArrayOutputStream out, int number, byte[] value) {
        ClockFaceSyncHeaderCodec.field(out, number, value);
    }

    private static void integer(ByteArrayOutputStream out, int number, long value) {
        ClockFaceSyncHeaderCodec.integer(out, number, value);
    }

    private static byte[] response(int type, String session, byte[] header, long index,
                                   boolean accepted, boolean error, boolean rollback) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(type);
        out.write(0);
        field(out, 1, header);
        field(out, 2, session.getBytes(StandardCharsets.US_ASCII));
        if (type == EventKitSyncProtocol.START) integer(out, 3, accepted ? 1 : 0);
        if (type == EventKitSyncProtocol.BATCH) integer(out, 3, index);
        if (error) field(out, type == EventKitSyncProtocol.END ? 3 : 4, new byte[0]);
        if (rollback) integer(out, 4, 1);
        return out.toByteArray();
    }

    private static List<EventKitSyncProtocol.ChangeEnvelope> changes() {
        UUID sourceId = UUID.fromString("7B2ED4A5-08CD-45A9-AC5E-C8ED5758606E");
        UUID calendarId = UUID.fromString("59226EB5-CEC2-4214-883A-EB3CC0BE8CDE");
        UUID eventId = UUID.fromString("825D7C43-A565-4C33-A198-8240697FFB7D");
        byte[] ics = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n".getBytes(StandardCharsets.UTF_8);
        var source = NativeEventKitSyncCodec.source(sourceId, "Default", 0L);
        var calendar = NativeEventKitSyncCodec.calendar(calendarId, "Calendar", null, "#0088FF",
                0, true, false, 1L);
        var event = NativeEventKitSyncCodec.eventInsert(calendarId, eventId, 819766800.0, ics, 2L);
        return List.of(
                new EventKitSyncProtocol.ChangeEnvelope(1, sourceId, 0, NativeEventKitSyncCodec.encode(source)),
                new EventKitSyncProtocol.ChangeEnvelope(1, calendarId, 0, NativeEventKitSyncCodec.encode(calendar)),
                new EventKitSyncProtocol.ChangeEnvelope(1, eventId, 0, NativeEventKitSyncCodec.encode(event)));
    }

    @Test
    public void completesResetSessionOnlyAfterAcceptedEnd() {
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0, changes(), 0)) {
            assertEquals(EventKitSyncSession.Stage.START_READY, session.stage());
            assertEquals(1, session.batchCount());
            byte[] start = session.prepare(header(PHONE, 1, NOW), 1000);
            var parsedStart = EventKitSyncProtocol.parseRequest(start);
            assertEquals(EventKitSyncProtocol.START, parsedStart.messageId());
            assertTrue(parsedStart.reset());
            assertEquals(SESSION, parsedStart.session());
            UUID startId = UUID.randomUUID();
            session.sent(startId, 1100);
            assertEquals(EventKitSyncSession.Stage.START_WAIT, session.stage());

            assertFalse(session.response(TOPIC, 0, UUID.randomUUID(),
                    response(EventKitSyncProtocol.START, SESSION, header(WATCH, 1, NOW + 100), 0, true, false, false),
                    1200));
            assertTrue(session.response(TOPIC, 0, startId,
                    response(EventKitSyncProtocol.START, SESSION, header(WATCH, 1, NOW + 100), 0, true, false, false),
                    2000));
            assertEquals(EventKitSyncSession.Stage.BATCH_READY, session.stage());

            byte[] batch = session.prepare(header(PHONE, 2, NOW + 200), 2100);
            var parsedBatch = EventKitSyncProtocol.parseRequest(batch);
            assertEquals(EventKitSyncProtocol.BATCH, parsedBatch.messageId());
            assertEquals(0, parsedBatch.batchIndex());
            assertEquals(3, parsedBatch.changes().size());
            UUID batchId = UUID.randomUUID();
            session.sent(batchId, 2200);
            assertEquals(EventKitSyncSession.Stage.BATCH_WAIT, session.stage());
            assertTrue(session.response(TOPIC, 0, batchId,
                    response(EventKitSyncProtocol.BATCH, SESSION, header(WATCH, 2, NOW + 300), 0, true, false, false),
                    3000));
            assertEquals(EventKitSyncSession.Stage.END_READY, session.stage());

            byte[] end = session.prepare(header(PHONE, 3, NOW + 400), 3100);
            var parsedEnd = EventKitSyncProtocol.parseRequest(end);
            assertEquals(EventKitSyncProtocol.END, parsedEnd.messageId());
            UUID endId = UUID.randomUUID();
            session.sent(endId, 3200);
            assertEquals(EventKitSyncSession.Stage.END_WAIT, session.stage());
            assertTrue(session.response(TOPIC, 0, endId,
                    response(EventKitSyncProtocol.END, SESSION, header(WATCH, 3, NOW + 500), 0, true, false, false),
                    4000));
            assertEquals(EventKitSyncSession.Stage.APPLIED, session.stage());
            assertTrue(session.terminal());

            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 4, NOW + 600), 4100));
        }
    }

    @Test
    public void rejectionAndMalformedResponsesAreTerminal() {
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, false, 120.0, changes(), 0)) {
            session.prepare(header(PHONE, 1, NOW), 1000);
            UUID id = UUID.randomUUID();
            session.sent(id, 1100);
            assertTrue(session.response(TOPIC, 0, id,
                    response(EventKitSyncProtocol.START, SESSION, header(WATCH, 1, NOW + 100), 0, false, false, false),
                    2000));
            assertEquals(EventKitSyncSession.Stage.REJECTED, session.stage());
        }
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0, changes(), 0)) {
            session.prepare(header(PHONE, 1, NOW), 1000);
            UUID id = UUID.randomUUID();
            session.sent(id, 1100);
            assertTrue(session.response(TOPIC, 0, id, new byte[]{0x66, 0}, 2000));
            assertEquals(EventKitSyncSession.Stage.UNKNOWN, session.stage());
        }
    }

    @Test
    public void ignoresWrongTopicFlagsAndUnpreparedStateAndTimesOut() {
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0, changes(), 0)) {
            assertThrows(IllegalArgumentException.class, () -> session.sent(UUID.randomUUID(), 10));
            byte[] start = session.prepare(header(PHONE, 1, NOW), 1000);
            UUID id = UUID.randomUUID();
            session.sent(id, 1100);
            byte[] reply = response(EventKitSyncProtocol.START, SESSION, header(WATCH, 1, NOW + 100), 0, true, false, false);
            assertFalse(session.response("com.apple.private.alloy.clockface.sync", 0, id, reply, 1200));
            assertFalse(session.response(TOPIC, IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE, id, reply, 1200));
            assertEquals(EventKitSyncSession.Stage.START_WAIT, session.stage());
            session.tick(120_000);
            assertEquals(EventKitSyncSession.Stage.UNKNOWN, session.stage());
            assertTrue(start.length > 0);
        }
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0, changes(), 0)) {
            session.disconnected();
            assertEquals(EventKitSyncSession.Stage.UNKNOWN, session.stage());
        }
        assertThrows(IllegalArgumentException.class,
                () -> new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 10.0, changes(), 0));
    }

    @Test
    public void learnsSeparateEventKitWatchPeerAndRejectsPeerChange() {
        UUID otherWatch = UUID.randomUUID();
        try (var session = new EventKitSyncSession(PAIR, EPOCH, null, SESSION, true, 120.0, changes(), 0)) {
            session.prepare(header(PHONE, 1, NOW), 1000);
            UUID startId = UUID.randomUUID();
            session.sent(startId, 1100);
            assertTrue(session.response(TOPIC, 0, startId,
                    response(EventKitSyncProtocol.START, SESSION, header(WATCH, 1, NOW + 100), 0, true, false, false),
                    1200));
            assertEquals(WATCH, session.watchPeer());
            assertEquals(EventKitSyncSession.Stage.BATCH_READY, session.stage());

            session.prepare(header(PHONE, 2, NOW + 200), 1300);
            UUID batchId = UUID.randomUUID();
            session.sent(batchId, 1400);
            assertFalse(session.response(TOPIC, 0, batchId,
                    response(EventKitSyncProtocol.BATCH, SESSION, header(otherWatch, 2, NOW + 300), 0, true, false, false),
                    1500));
            assertEquals(EventKitSyncSession.Stage.BATCH_WAIT, session.stage());
            assertTrue(session.response(TOPIC, 0, batchId,
                    response(EventKitSyncProtocol.BATCH, SESSION, header(WATCH, 3, NOW + 400), 0, true, false, false),
                    1600));
            assertEquals(EventKitSyncSession.Stage.END_READY, session.stage());
        }
    }

    @Test
    public void sequenceAndPeerValidationPreventsReplay() {
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0, changes(), 0)) {
            assertThrows(IllegalArgumentException.class,
                    () -> session.prepare(header(WATCH, 1, NOW), 1000));
            session.prepare(header(PHONE, 1, NOW), 1000);
            assertThrows(IllegalArgumentException.class,
                    () -> session.prepare(header(PHONE, 1, NOW), 1100));
            assertThrows(IllegalArgumentException.class,
                    () -> session.prepare(header(PHONE, 2, NOW), 1100));
        }
    }

    @Test
    public void advancesAcrossMultipleBatchesAndAcceptsWatchOriginatedSessionPrefix() {
        List<EventKitSyncProtocol.ChangeEnvelope> many = new java.util.ArrayList<>();
        for (int i = 0; i < 300; i++) {
            many.add(new EventKitSyncProtocol.ChangeEnvelope(1, UUID.randomUUID(), i,
                    new byte[]{1, 2, 3}, null));
        }
        String watchSession = "W" + SESSION.substring(1);
        try (var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, watchSession, true, 120.0, many, 0)) {
            assertEquals(2, session.batchCount());
            session.prepare(header(PHONE, 1, NOW), 1000);
            UUID startId = UUID.randomUUID();
            session.sent(startId, 1100);
            assertTrue(session.response(TOPIC, 0, startId,
                    response(EventKitSyncProtocol.START, watchSession,
                            header(WATCH, 1, NOW + 100), 0, true, false, false), 1200));
            assertEquals(EventKitSyncSession.Stage.BATCH_READY, session.stage());
            long seq = 2;
            for (int batch = 0; batch < 2; batch++) {
                int base = 1300 + batch * 300;
                byte[] batchPacket = session.prepare(header(PHONE, seq++, NOW + 200 * seq), base);
                var parsed = EventKitSyncProtocol.parseRequest(batchPacket);
                assertEquals(batch, parsed.batchIndex());
                assertTrue(parsed.changes().size() <= 256);
                UUID batchId = UUID.randomUUID();
                session.sent(batchId, base + 100);
                assertTrue(session.response(TOPIC, 0, batchId,
                        response(EventKitSyncProtocol.BATCH, watchSession,
                                header(WATCH, seq, NOW + 200 * seq), batch, true, false, false),
                        base + 200));
                assertEquals("batch " + batch, batch == 0
                                ? EventKitSyncSession.Stage.BATCH_READY
                                : EventKitSyncSession.Stage.END_READY,
                        session.stage());
            }
            assertEquals(EventKitSyncSession.Stage.END_READY, session.stage());
            session.prepare(header(PHONE, seq++, NOW + 1200), 2000);
            UUID endId = UUID.randomUUID();
            session.sent(endId, 2100);
            assertTrue(session.response(TOPIC, 0, endId,
                    response(EventKitSyncProtocol.END, watchSession,
                            header(WATCH, seq, NOW + 1300), 0, true, false, false), 2200));
            assertEquals(EventKitSyncSession.Stage.APPLIED, session.stage());
        }
    }

    @Test
    public void rejectsSingleChangeTooLargeForBatchAndWipesPayloadOnClose() {
        byte[] oversized = new byte[EventKitSyncProtocol.MAX_BATCH_BYTES];
        assertThrows(IllegalArgumentException.class, () -> new EventKitSyncSession(PAIR, EPOCH, WATCH,
                SESSION, true, 120.0,
                List.of(new EventKitSyncProtocol.ChangeEnvelope(1, UUID.randomUUID(), 0, oversized)), 0));
        byte[] payload = new byte[]{1, 2, 3, 4};
        var session = new EventKitSyncSession(PAIR, EPOCH, WATCH, SESSION, true, 120.0,
                List.of(new EventKitSyncProtocol.ChangeEnvelope(1, UUID.randomUUID(), 0, payload)), 0);
        session.close();
        org.junit.Assert.assertArrayEquals(new byte[4], payload);
        assertTrue(session.terminal());
    }
}
