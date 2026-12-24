package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * Diagnostic full-sync trigger used to validate the EventKitSync transport against a live Watch.
 * It creates one deterministic local source, one blue default calendar and one upcoming probe
 * event. The real Android CalendarContract source will replace this payload builder.
 */
final class EventKitSyncProbe {
    static final String COMMAND = "EVENTKIT_SYNC_PROBE";
    static final String CALENDAR_TITLE = "Android Calendar";
    static final String EVENT_TITLE = "Android Calendar Probe";
    private static final DateTimeFormatter UTC_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private EventKitSyncProbe() { }

    static List<EventKitSyncProtocol.ChangeEnvelope> changes(UUID pair, UUID requestId, long nowUnixMs) {
        if (pair == null || requestId == null || nowUnixMs <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS) {
            throw new IllegalArgumentException("Invalid EventKit probe context");
        }
        UUID sourceId = derive("source/" + pair);
        UUID calendarId = derive("calendar/" + pair);
        UUID eventId = derive("event/" + requestId);
        long startMs = nextSlot(nowUnixMs, 5 * 60_000L) + 5 * 60_000L;
        long endMs = startMs + 30 * 60_000L;
        double startCocoa = startMs / 1000.0 - 978_307_200.0;
        byte[] ics = ics(eventId, nowUnixMs, startMs, endMs).getBytes(StandardCharsets.UTF_8);
        long trailer = 0L;
        var source = NativeEventKitSyncCodec.source(sourceId, "Default", 0, trailer);
        var calendar = NativeEventKitSyncCodec.calendar(calendarId, CALENDAR_TITLE, null, "#0088FF",
                0, true, false, trailer);
        var event = NativeEventKitSyncCodec.eventInsert(calendarId, eventId, startCocoa, ics, false, trailer);
        return List.of(
                new EventKitSyncProtocol.ChangeEnvelope(1, sourceId, 0, NativeEventKitSyncCodec.encode(source)),
                new EventKitSyncProtocol.ChangeEnvelope(1, calendarId, 0, NativeEventKitSyncCodec.encode(calendar)),
                new EventKitSyncProtocol.ChangeEnvelope(1, eventId, 0, NativeEventKitSyncCodec.encode(event)));
    }

    private static UUID derive(String value) {
        return UUID.nameUUIDFromBytes(("dev.applewatchandroid.bridge/eventkit/" + value)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static long nextSlot(long unixMs, long slotMs) {
        return ((unixMs + slotMs - 1) / slotMs) * slotMs;
    }

    private static String ics(UUID eventId, long nowMs, long startMs, long endMs) {
        String stamp = UTC_STAMP.format(Instant.ofEpochMilli(nowMs));
        return "BEGIN:VCALENDAR\r\n"
                + "CALSCALE:GREGORIAN\r\n"
                + "PRODID:-//Android Watch Bridge//EventKitSync//EN\r\n"
                + "VERSION:2.0\r\n"
                + "BEGIN:VEVENT\r\n"
                + "CREATED:" + stamp + "\r\n"
                + "DTEND:" + UTC_STAMP.format(Instant.ofEpochMilli(endMs)) + "\r\n"
                + "DTSTAMP:" + stamp + "\r\n"
                + "DTSTART:" + UTC_STAMP.format(Instant.ofEpochMilli(startMs)) + "\r\n"
                + "LAST-MODIFIED:" + stamp + "\r\n"
                + "SEQUENCE:0\r\n"
                + "SUMMARY:" + EVENT_TITLE + "\r\n"
                + "TRANSP:OPAQUE\r\n"
                + "UID:" + eventId.toString().toUpperCase(java.util.Locale.ROOT) + "\r\n"
                + "END:VEVENT\r\n"
                + "END:VCALENDAR\r\n";
    }
}
