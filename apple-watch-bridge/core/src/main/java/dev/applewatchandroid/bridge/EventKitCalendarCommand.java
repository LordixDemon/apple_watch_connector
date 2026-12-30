package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded, read-only CalendarContract snapshot transported from the Android app to the
 * operational runtime through the normal authenticated command queue. The snapshot carries
 * only the data needed to build a native EventKitSync reset: source, visible calendars and
 * upcoming events. It contains no account credentials and never writes Android Calendar data.
 */
final class EventKitCalendarCommand {
    static final String PREFIX = "EVENTKIT_CALENDAR_V1:";
    static final int MAX_COMMAND_BYTES = 180_000;
    static final int MAX_SNAPSHOT_BYTES = 128 * 1024;
    static final int MAX_CALENDARS = 64;
    static final int MAX_EVENTS = 256;
    static final double SESSION_TIMEOUT_SECONDS = 100.0;
    static final long REQUEST_TIMEOUT_MS = 115_000L;
    private static final int MAX_TITLE_BYTES = 4096;
    private static final int MAX_DESCRIPTION_BYTES = 32 * 1024;
    private static final int MAX_LOCATION_BYTES = 4096;
    private static final int MAX_RRULE_BYTES = 2048;
    static final long MAX_EVENT_TIME_MS = 253_402_300_799_000L; // 9999-12-31T23:59:59Z
    private static final int VERSION = 1;
    private static final DateTimeFormatter UTC_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    record Calendar(long id, String title, int colorArgb, boolean primary) { }

    record Event(long id, long calendarId, String title, String description, String location,
                 boolean allDay, long startMs, long endMs, String rrule, int status, int availability) { }

    record Snapshot(List<Calendar> calendars, List<Event> events) { }

    private EventKitCalendarCommand() { }

    static boolean isCommand(String line) {
        return line != null && line.startsWith(PREFIX);
    }

    static int encodedCalendarBytes(Calendar calendar) {
        return 8 + 4 + 1 + 4 + utf8Length(calendar.title());
    }

    static int encodedEventBytes(Event event) {
        return 8 + 8
                + 4 + utf8Length(event.title())
                + 4 + utf8Length(event.description())
                + 4 + utf8Length(event.location())
                + 1 + 8 + 8
                + 4 + utf8Length(event.rrule())
                + 1 + 1;
    }

    static int encodedSnapshotBytes(Snapshot snapshot) {
        int total = 1 + 4 + 4;
        for (Calendar calendar : snapshot.calendars()) total += encodedCalendarBytes(calendar);
        for (Event event : snapshot.events()) total += encodedEventBytes(event);
        return total;
    }

    static int utf8Length(String value) {
        if (value == null) return 0;
        long bytes = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (cp <= 0x7F) {
                bytes += 1;
            } else if (cp <= 0x7FF) {
                bytes += 2;
            } else if (cp <= 0xFFFF) {
                bytes += Character.isSurrogate((char) cp) ? 1 : 3;
            } else {
                bytes += 4;
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, bytes);
    }

    static String command(Snapshot snapshot) {
        byte[] payload = encode(snapshot);
        try {
            String result = PREFIX + java.util.Base64.getEncoder().encodeToString(payload);
            if (result.length() > MAX_COMMAND_BYTES) throw invalid();
            return result;
        } finally {
            java.util.Arrays.fill(payload, (byte) 0);
        }
    }

    static Snapshot parse(String command) {
        if (command == null || !command.startsWith(PREFIX) || command.length() > MAX_COMMAND_BYTES) {
            throw invalid();
        }
        String encoded = command.substring(PREFIX.length());
        if (encoded.isEmpty() || !encoded.matches("[A-Za-z0-9+/]+={0,2}")) throw invalid();
        byte[] payload;
        try {
            payload = java.util.Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        try {
            return decode(payload);
        } finally {
            java.util.Arrays.fill(payload, (byte) 0);
        }
    }

    static byte[] encode(Snapshot snapshot) {
        validate(snapshot);
        try (var bytes = new WipeableByteArrayOutputStream()) {
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(VERSION);
            out.writeInt(snapshot.calendars().size());
            for (Calendar calendar : snapshot.calendars()) {
                out.writeLong(calendar.id());
                out.writeInt(calendar.colorArgb());
                out.writeBoolean(calendar.primary());
                writeText(out, calendar.title(), MAX_TITLE_BYTES);
            }
            out.writeInt(snapshot.events().size());
            for (Event event : snapshot.events()) {
                out.writeLong(event.id());
                out.writeLong(event.calendarId());
                writeText(out, event.title(), MAX_TITLE_BYTES);
                writeText(out, event.description(), MAX_DESCRIPTION_BYTES);
                writeText(out, event.location(), MAX_LOCATION_BYTES);
                out.writeBoolean(event.allDay());
                out.writeLong(event.startMs());
                out.writeLong(event.endMs());
                writeText(out, event.rrule(), MAX_RRULE_BYTES);
                out.writeByte(event.status());
                out.writeByte(event.availability());
            }
            out.flush();
            byte[] result = bytes.toByteArray();
            if (result.length > MAX_SNAPSHOT_BYTES) {
                Arrays.fill(result, (byte) 0);
                throw invalid();
            }
            return result;
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Snapshot decode(byte[] payload) {
        if (payload == null || payload.length < 5 || payload.length > MAX_SNAPSHOT_BYTES) throw invalid();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (in.readUnsignedByte() != VERSION) throw invalid();
            int calendarCount = in.readInt();
            if (calendarCount < 0 || calendarCount > MAX_CALENDARS) throw invalid();
            List<Calendar> calendars = new ArrayList<>(calendarCount);
            for (int i = 0; i < calendarCount; i++) {
                long id = in.readLong();
                int colorArgb = in.readInt();
                boolean primary = in.readBoolean();
                calendars.add(new Calendar(id, readText(in, MAX_TITLE_BYTES), colorArgb, primary));
            }
            int eventCount = in.readInt();
            if (eventCount < 0 || eventCount > MAX_EVENTS) throw invalid();
            List<Event> events = new ArrayList<>(eventCount);
            for (int i = 0; i < eventCount; i++) {
                events.add(new Event(in.readLong(), in.readLong(), readText(in, MAX_TITLE_BYTES),
                        readText(in, MAX_DESCRIPTION_BYTES), readText(in, MAX_LOCATION_BYTES),
                        in.readBoolean(), in.readLong(), in.readLong(), readText(in, MAX_RRULE_BYTES),
                        in.readUnsignedByte(), in.readUnsignedByte()));
            }
            if (in.available() != 0) throw invalid();
            Snapshot snapshot = new Snapshot(List.copyOf(calendars), List.copyOf(events));
            validate(snapshot);
            return snapshot;
        } catch (IOException malformed) {
            throw invalid();
        }
    }

    static void wipeChanges(List<EventKitSyncProtocol.ChangeEnvelope> changes) {
        if (changes == null) return;
        for (EventKitSyncProtocol.ChangeEnvelope change : changes) {
            if (change != null && change.changeData() != null) {
                Arrays.fill(change.changeData(), (byte) 0);
            }
        }
    }

    static List<EventKitSyncProtocol.ChangeEnvelope> changes(UUID pair, Snapshot snapshot) {
        if (pair == null) throw invalid();
        validate(snapshot);
        UUID sourceId = derive("source/" + pair);
        var result = new ArrayList<EventKitSyncProtocol.ChangeEnvelope>();
        boolean ok = false;
        try {
            long packetNumber = 0x8000_0001L;
            var source = NativeEventKitSyncCodec.source(sourceId, "Default", 0, packetNumber++);
            result.add(new EventKitSyncProtocol.ChangeEnvelope(1, sourceId, 0,
                    NativeEventKitSyncCodec.encode(source)));

            int defaultIndex = 0;
            for (int i = 0; i < snapshot.calendars().size(); i++) {
                if (snapshot.calendars().get(i).primary()) {
                    defaultIndex = i;
                    break;
                }
            }
            java.util.Map<Long, UUID> calendarIds = new java.util.HashMap<>();
            for (int i = 0; i < snapshot.calendars().size(); i++) {
                Calendar calendar = snapshot.calendars().get(i);
                UUID calendarId = derive("calendar/" + pair + "/" + calendar.id());
                calendarIds.put(calendar.id(), calendarId);
                String title = normalizedText(calendar.title(), "Calendar");
                String color = formatColor(calendar.colorArgb());
                var message = NativeEventKitSyncCodec.calendar(calendarId, title, null, color,
                        0, i == defaultIndex, false, packetNumber++);
                result.add(new EventKitSyncProtocol.ChangeEnvelope(1, calendarId, 0,
                        NativeEventKitSyncCodec.encode(message)));
            }
            for (Event event : snapshot.events()) {
                UUID calendarId = calendarIds.get(event.calendarId());
                if (calendarId == null) throw invalid();
                UUID eventId = derive("event/" + pair + "/" + event.calendarId() + "/" + event.id());
                byte[] ics = ics(event, eventId);
                NativeEventKitSyncCodec.Message message = null;
                try {
                    double startCocoa = event.startMs() / 1000.0 - 978_307_200.0;
                    message = NativeEventKitSyncCodec.eventInsert(calendarId, eventId, startCocoa,
                            ics, false, packetNumber++);
                    result.add(new EventKitSyncProtocol.ChangeEnvelope(1, eventId, 0,
                            NativeEventKitSyncCodec.encode(message)));
                } finally {
                    Arrays.fill(ics, (byte) 0);
                    if (message != null && message.change() instanceof NativeEventKitSyncCodec.EventChange ec
                            && ec.compressedIcs() != null) {
                        Arrays.fill(ec.compressedIcs(), (byte) 0);
                    }
                }
            }
            List<EventKitSyncProtocol.ChangeEnvelope> copy = List.copyOf(result);
            ok = true;
            return copy;
        } finally {
            if (!ok) wipeChanges(result);
        }
    }

    static void validate(Snapshot snapshot) {
        if (snapshot == null || snapshot.calendars() == null || snapshot.events() == null
                || snapshot.calendars().size() > MAX_CALENDARS || snapshot.events().size() > MAX_EVENTS) {
            throw invalid();
        }
        Set<Long> calendarIds = new HashSet<>();
        boolean hasPrimary = false;
        for (Calendar calendar : snapshot.calendars()) {
            if (calendar == null || calendar.id() <= 0 || !calendarIds.add(calendar.id())
                    || calendar.title() == null || calendar.title().isBlank()
                    || utf8Length(calendar.title()) > MAX_TITLE_BYTES
                    || hasControlCharacters(calendar.title(), false)
                    || calendar.primary() && hasPrimary) {
                throw invalid();
            }
            if (calendar.primary()) hasPrimary = true;
        }
        Set<Long> eventIds = new HashSet<>();
        for (Event event : snapshot.events()) {
            if (event == null || event.id() <= 0 || !eventIds.add(event.id())
                    || !calendarIds.contains(event.calendarId())
                    || event.startMs() <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS
                    || event.startMs() >= MAX_EVENT_TIME_MS
                    || event.endMs() <= event.startMs()
                    || event.endMs() > MAX_EVENT_TIME_MS
                    || event.title() == null || event.title().isBlank()
                    || utf8Length(event.title()) > MAX_TITLE_BYTES
                    || hasControlCharacters(event.title(), true)
                    || event.description() == null
                    || utf8Length(event.description()) > MAX_DESCRIPTION_BYTES
                    || hasControlCharacters(event.description(), true)
                    || event.location() == null
                    || utf8Length(event.location()) > MAX_LOCATION_BYTES
                    || hasControlCharacters(event.location(), true)
                    || event.rrule() == null || utf8Length(event.rrule()) > MAX_RRULE_BYTES
                    || hasControlCharacters(event.rrule(), false)
                    || event.status() < 0 || event.status() > 2
                    || event.availability() < 0 || event.availability() > 3) {
                throw invalid();
            }
        }
        if (encodedSnapshotBytes(snapshot) > MAX_SNAPSHOT_BYTES) throw invalid();
    }

    private static boolean hasControlCharacters(String value, boolean allowWhitespace) {
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            if (codePoint == 0x7f) return true;
            if (codePoint < 0x20) {
                if (allowWhitespace && (codePoint == '\n' || codePoint == '\r' || codePoint == '\t')) continue;
                return true;
            }
        }
        return false;
    }

    private static byte[] ics(Event event, UUID eventId) {
        StringBuilder text = new StringBuilder();
        line(text, "BEGIN:VCALENDAR");
        line(text, "CALSCALE:GREGORIAN");
        line(text, "PRODID:-//Android Watch Bridge//CalendarContract//EN");
        line(text, "VERSION:2.0");
        line(text, "BEGIN:VEVENT");
        String stamp = UTC_STAMP.format(Instant.ofEpochMilli(event.startMs()));
        line(text, "UID:" + eventId.toString().toUpperCase(Locale.ROOT));
        line(text, "CREATED:" + stamp);
        line(text, "DTSTAMP:" + stamp);
        line(text, "LAST-MODIFIED:" + stamp);
        line(text, "SEQUENCE:0");
        if (event.allDay()) {
            LocalDate startDate = Instant.ofEpochMilli(event.startMs()).atZone(ZoneOffset.UTC).toLocalDate();
            LocalDate endDate = Instant.ofEpochMilli(event.endMs()).atZone(ZoneOffset.UTC).toLocalDate();
            if (!endDate.isAfter(startDate)) {
                endDate = startDate.isBefore(LocalDate.of(9999, 12, 31)) ? startDate.plusDays(1) : startDate;
            }
            line(text, "DTSTART;VALUE=DATE:" + DateTimeFormatter.BASIC_ISO_DATE.format(startDate));
            line(text, "DTEND;VALUE=DATE:" + DateTimeFormatter.BASIC_ISO_DATE.format(endDate));
        } else {
            line(text, "DTSTART:" + UTC_STAMP.format(Instant.ofEpochMilli(event.startMs())));
            line(text, "DTEND:" + UTC_STAMP.format(Instant.ofEpochMilli(event.endMs())));
        }
        line(text, "SUMMARY:" + escape(event.title()));
        if (!event.description().isEmpty()) line(text, "DESCRIPTION:" + escape(event.description()));
        if (!event.location().isEmpty()) line(text, "LOCATION:" + escape(event.location()));
        line(text, "STATUS:" + (event.status() == CalendarContractStatus.TENTATIVE ? "TENTATIVE" : "CONFIRMED"));
        if (!event.rrule().isBlank()) line(text, "RRULE:" + event.rrule().replaceFirst("^RRULE:", ""));
        line(text, "TRANSP:" + (event.availability() == CalendarContractAvailability.FREE
                ? "TRANSPARENT" : "OPAQUE"));
        line(text, "END:VEVENT");
        line(text, "END:VCALENDAR");
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static final class CalendarContractStatus {
        static final int TENTATIVE = 1;
    }

    private static final class CalendarContractAvailability {
        static final int FREE = 1;
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n");
    }

    private static void line(StringBuilder out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try {
            int offset = 0;
            int limit = 75;
            while (offset < bytes.length) {
                int remaining = bytes.length - offset;
                int take = Math.min(limit, remaining);
                while (take > 0 && offset + take < bytes.length
                        && (bytes[offset + take] & 0xc0) == 0x80) {
                    take--;
                }
                if (take == 0) take = Math.min(4, remaining);
                out.append(new String(bytes, offset, take, StandardCharsets.UTF_8));
                offset += take;
                if (offset < bytes.length) {
                    out.append("\r\n ");
                    limit = 74;
                }
            }
            out.append("\r\n");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String normalizedText(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        return value;
    }

    private static String formatColor(int argb) {
        int rgb = argb & 0x00ff_ffff;
        if (rgb == 0) rgb = 0x0088ff;
        return String.format(Locale.ROOT, "#%06X", rgb);
    }

    private static UUID derive(String value) {
        return UUID.nameUUIDFromBytes(("dev.applewatchandroid.bridge/eventkit/" + value)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static void writeText(DataOutputStream out, String value, int maxBytes) throws IOException {
        if (value == null) throw invalid();
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try {
            if (bytes.length > maxBytes) throw invalid();
            out.writeInt(bytes.length);
            out.write(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String readText(DataInputStream in, int maxBytes) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxBytes) throw invalid();
        byte[] bytes = in.readNBytes(length);
        try {
            if (bytes.length != length) throw invalid();
            String value = new String(bytes, StandardCharsets.UTF_8);
            byte[] roundTrip = value.getBytes(StandardCharsets.UTF_8);
            try {
                if (!Arrays.equals(bytes, roundTrip)) throw invalid();
            } finally {
                Arrays.fill(roundTrip, (byte) 0);
            }
            return value;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid EventKit calendar snapshot");
    }
}
