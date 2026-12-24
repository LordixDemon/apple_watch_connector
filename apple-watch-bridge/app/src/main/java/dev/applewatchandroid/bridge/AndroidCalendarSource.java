package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.CalendarContract;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only bounded export of visible Android calendars and upcoming events. */
final class AndroidCalendarSource {
    private static final int MAX_SCAN_ROWS = 2000;
    private static final int MAX_EVENTS = 100;
    private static final long UPCOMING_HORIZON_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_TITLE_BYTES = 4096;
    private static final int MAX_DESCRIPTION_BYTES = 32 * 1024;
    private static final int MAX_LOCATION_BYTES = 4096;
    private static final int MAX_RRULE_BYTES = 2048;

    private AndroidCalendarSource() { }

    static EventKitCalendarCommand.Snapshot read(Context context) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Calendar permission required");
        }
        long now = System.currentTimeMillis();
        var resolver = context.getContentResolver();
        Map<Long, String> titles = new HashMap<>();
        List<EventKitCalendarCommand.Calendar> calendars = new ArrayList<>();
        boolean hasPrimary = false;
        String[] calendarProjection = {
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.VISIBLE
        };
        try (var cursor = resolver.query(CalendarContract.Calendars.CONTENT_URI, calendarProjection,
                CalendarContract.Calendars.VISIBLE + " = 1", null,
                CalendarContract.Calendars._ID + " ASC")) {
            if (cursor == null) throw new IOException("Calendar source unavailable");
            while (cursor.moveToNext() && calendars.size() < EventKitCalendarCommand.MAX_CALENDARS) {
                long id = cursor.getLong(0);
                if (id <= 0) continue;
                String title = firstNonBlank(cursor.isNull(1) ? null : cursor.getString(1),
                        cursor.isNull(2) ? null : cursor.getString(2),
                        cursor.isNull(3) ? null : cursor.getString(3), "Calendar");
                int color = cursor.isNull(4) ? 0 : cursor.getInt(4);
                boolean primary = !cursor.isNull(5) && cursor.getInt(5) != 0 && !hasPrimary;
                if (primary) hasPrimary = true;
                titles.put(id, title);
                calendars.add(new EventKitCalendarCommand.Calendar(id, bounded(title, MAX_TITLE_BYTES), color, primary));
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (RuntimeException unavailable) {
            throw new IOException("Calendar source query failed", unavailable);
        }
        if (calendars.isEmpty()) {
            return new EventKitCalendarCommand.Snapshot(List.of(), List.of());
        }
        if (!hasPrimary) {
            var first = calendars.get(0);
            calendars.set(0, new EventKitCalendarCommand.Calendar(first.id(), first.title(), first.colorArgb(), true));
        }

        List<EventKitCalendarCommand.Event> candidates = new ArrayList<>();
        String placeholders = String.join(",", java.util.Collections.nCopies(calendars.size(), "?"));
        String[] eventProjection = {
                CalendarContract.Events._ID,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.DURATION,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.STATUS,
                CalendarContract.Events.AVAILABILITY
        };
        long horizon = now > Long.MAX_VALUE - UPCOMING_HORIZON_MS ? Long.MAX_VALUE : now + UPCOMING_HORIZON_MS;
        String selection = CalendarContract.Events.DELETED + " = 0 AND "
                + CalendarContract.Events.DTSTART + " IS NOT NULL AND "
                + CalendarContract.Events.CALENDAR_ID + " IN (" + placeholders + ") AND "
                + CalendarContract.Events.DTSTART + " <= ? AND ("
                + CalendarContract.Events.DTEND + " >= ? OR ("
                + CalendarContract.Events.RRULE + " IS NOT NULL AND "
                + CalendarContract.Events.RRULE + " != '' AND ("
                + CalendarContract.Events.LAST_DATE + " IS NULL OR "
                + CalendarContract.Events.LAST_DATE + " >= ?)))";
        List<String> args = new ArrayList<>(calendars.size() + 3);
        for (var calendar : calendars) args.add(Long.toString(calendar.id()));
        args.add(Long.toString(horizon));
        args.add(Long.toString(now));
        args.add(Long.toString(now));
        try (var cursor = resolver.query(CalendarContract.Events.CONTENT_URI, eventProjection, selection,
                args.toArray(new String[0]), CalendarContract.Events.DTSTART + " ASC, "
                        + CalendarContract.Events._ID + " ASC")) {
            if (cursor == null) throw new IOException("Calendar events unavailable");
            int scanned = 0;
            while (scanned++ < MAX_SCAN_ROWS && cursor.moveToNext()) {
                long id = cursor.getLong(0);
                long calendarId = cursor.getLong(1);
                if (id <= 0 || !titles.containsKey(calendarId)) continue;
                long startMs = cursor.isNull(5) ? 0 : cursor.getLong(5);
                if (startMs <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS) continue;
                int status = cursor.isNull(10) ? CalendarContract.Events.STATUS_CONFIRMED : cursor.getInt(10);
                if (status == CalendarContract.Events.STATUS_CANCELED) continue;
                boolean allDay = !cursor.isNull(8) && cursor.getInt(8) != 0;
                long endMs = cursor.isNull(6) ? 0 : cursor.getLong(6);
                String duration = cursor.isNull(7) ? "" : cursor.getString(7);
                if (endMs <= startMs) endMs = startMs + resolveDurationMs(duration, allDay);
                if (endMs <= startMs) endMs = startMs + (allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000);
                String title = cursor.isNull(2) ? null : cursor.getString(2);
                String description = cursor.isNull(3) ? "" : cursor.getString(3);
                String location = cursor.isNull(4) ? "" : cursor.getString(4);
                String rrule = cursor.isNull(9) ? "" : cursor.getString(9).trim();
                if (rrule.startsWith("RRULE:")) rrule = rrule.substring("RRULE:".length()).trim();
                int availability = cursor.isNull(11) ? CalendarContract.Events.AVAILABILITY_BUSY : cursor.getInt(11);
                if (availability < 0 || availability > 3) availability = CalendarContract.Events.AVAILABILITY_BUSY;
                candidates.add(new EventKitCalendarCommand.Event(id, calendarId,
                        bounded(title == null || title.isBlank() ? "(No title)" : title, MAX_TITLE_BYTES),
                        bounded(description == null ? "" : description, MAX_DESCRIPTION_BYTES),
                        bounded(location == null ? "" : location, MAX_LOCATION_BYTES),
                        allDay, startMs, endMs, bounded(rrule, MAX_RRULE_BYTES),
                        status == CalendarContract.Events.STATUS_TENTATIVE
                                ? CalendarContract.Events.STATUS_TENTATIVE
                                : CalendarContract.Events.STATUS_CONFIRMED,
                        availability));
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (RuntimeException unavailable) {
            throw new IOException("Calendar events query failed", unavailable);
        }

        candidates.sort(Comparator.<EventKitCalendarCommand.Event>comparingLong(
                        event -> Math.max(event.startMs(), now))
                .thenComparingLong(EventKitCalendarCommand.Event::id));
        List<EventKitCalendarCommand.Event> selected = new ArrayList<>(candidates.subList(0,
                Math.min(MAX_EVENTS, candidates.size())));
        while (true) {
            try {
                var snapshot = new EventKitCalendarCommand.Snapshot(List.copyOf(calendars), List.copyOf(selected));
                EventKitCalendarCommand.command(snapshot);
                return snapshot;
            } catch (IllegalArgumentException tooLarge) {
                if (selected.isEmpty()) throw new IOException("Calendar snapshot exceeds command bounds", tooLarge);
                selected.remove(selected.size() - 1);
            }
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "Calendar";
    }

    private static String bounded(String value, int maxBytes) {
        if (value == null) return "";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return value;
        int bytesUsed = 0;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            int length = Character.charCount(codePoint);
            int encoded = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (bytesUsed + encoded > maxBytes) break;
            out.appendCodePoint(codePoint);
            bytesUsed += encoded;
            i += length;
        }
        return out.toString();
    }

    private static long resolveDurationMs(String value, boolean allDay) {
        if (value == null || value.isBlank()) return allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000;
        String raw = value.trim().toUpperCase(java.util.Locale.ROOT);
        if (raw.matches("[0-9]{1,12}")) {
            long seconds = Long.parseLong(raw);
            if (seconds > 0 && seconds <= 10L * 365 * 24 * 60 * 60) return seconds * 1000L;
            return allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000;
        }
        if (!raw.startsWith("P")) return allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000;
        long total = 0;
        long number = -1;
        for (int i = 1; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isDigit(ch)) {
                number = number < 0 ? ch - '0' : Math.min(999_999_999L, number * 10 + (ch - '0'));
            } else if (ch == 'T') {
                continue;
            } else if (number >= 0) {
                total += switch (ch) {
                    case 'W' -> number * 7 * 24 * 60 * 60;
                    case 'D' -> number * 24 * 60 * 60;
                    case 'H' -> number * 60 * 60;
                    case 'M' -> number * 60;
                    case 'S' -> number;
                    default -> 0;
                };
                number = -1;
            }
        }
        long ms = total * 1000L;
        if (ms > 0 && ms <= 10L * 365 * 24 * 60 * 60 * 1000) return ms;
        return allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000;
    }
}
