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
import java.util.List;
import java.util.Map;

/** Read-only bounded export of visible Android calendars and upcoming events. */
final class AndroidCalendarSource {
    private static final int MAX_SCAN_ROWS = 2000;
    private static final int MAX_EVENTS = 100;
    private static final long UPCOMING_HORIZON_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_TITLE_BYTES = 4096;
    private static final int MAX_DESCRIPTION_BYTES = 32 * 1024;
    private static final int MAX_LOCATION_BYTES = 4096;
    private static final int MAX_RRULE_BYTES = 2048;
    private static final int SNAPSHOT_BASE_BYTES = 1 + 4 + 4;
    private static final int CALENDAR_SECTION_RESERVE = 64;

    private AndroidCalendarSource() { }

    private record Candidate(long id, long calendarId, boolean allDay, long startMs, long endMs,
                             int status, int availability) { }

    static EventKitCalendarCommand.Snapshot read(Context context) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Calendar permission required");
        }
        long now = System.currentTimeMillis();
        var resolver = context.getContentResolver();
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
                calendars.add(new EventKitCalendarCommand.Calendar(id,
                        bounded(sanitize(title, false), MAX_TITLE_BYTES), color, primary));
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
            calendars.set(0, new EventKitCalendarCommand.Calendar(first.id(), first.title(),
                    first.colorArgb(), true));
        }
        calendars = fitCalendarsToBudget(calendars);
        Map<Long, Boolean> calendarIds = new HashMap<>();
        int calendarBytes = 0;
        for (var calendar : calendars) {
            calendarIds.put(calendar.id(), Boolean.TRUE);
            calendarBytes += EventKitCalendarCommand.encodedCalendarBytes(calendar);
        }
        int eventBudget = EventKitCalendarCommand.MAX_SNAPSHOT_BYTES - SNAPSHOT_BASE_BYTES - calendarBytes;
        if (eventBudget < 0) throw new IOException("Calendar snapshot exceeds command bounds");
        List<EventKitCalendarCommand.Event> events = readEvents(resolver, calendars, calendarIds, now, eventBudget);
        var snapshot = new EventKitCalendarCommand.Snapshot(List.copyOf(calendars), List.copyOf(events));
        try {
            EventKitCalendarCommand.validate(snapshot);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Calendar snapshot exceeds command bounds", invalid);
        }
        return snapshot;
    }

    private static List<EventKitCalendarCommand.Event> readEvents(
            android.content.ContentResolver resolver,
            List<EventKitCalendarCommand.Calendar> calendars,
            Map<Long, Boolean> calendarIds,
            long now,
            int eventBudget) throws IOException {
        long horizon = now > Long.MAX_VALUE - UPCOMING_HORIZON_MS ? Long.MAX_VALUE : now + UPCOMING_HORIZON_MS;
        String placeholders = String.join(",", java.util.Collections.nCopies(calendars.size(), "?"));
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
        String[] lightweightProjection = {
                CalendarContract.Events._ID,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.DURATION,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.STATUS,
                CalendarContract.Events.AVAILABILITY
        };
        Comparator<Candidate> order = Comparator
                .<Candidate>comparingLong(candidate -> Math.max(candidate.startMs(), now))
                .thenComparingLong(Candidate::id);
        List<Candidate> selected = new ArrayList<>(MAX_EVENTS + 1);
        try (var cursor = resolver.query(CalendarContract.Events.CONTENT_URI, lightweightProjection, selection,
                args.toArray(new String[0]), CalendarContract.Events.DTSTART + " ASC, "
                        + CalendarContract.Events._ID + " ASC")) {
            if (cursor == null) throw new IOException("Calendar events unavailable");
            int scanned = 0;
            while (scanned++ < MAX_SCAN_ROWS && cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (id <= 0) continue;
                long calendarId = cursor.getLong(1);
                if (!calendarIds.containsKey(calendarId)) continue;
                long startMs = cursor.isNull(2) ? 0 : cursor.getLong(2);
                if (startMs <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS) continue;
                int status = cursor.isNull(6) ? CalendarContract.Events.STATUS_CONFIRMED : cursor.getInt(6);
                if (status == CalendarContract.Events.STATUS_CANCELED) continue;
                boolean allDay = !cursor.isNull(5) && cursor.getInt(5) != 0;
                long endMs = cursor.isNull(3) ? 0 : cursor.getLong(3);
                String duration = cursor.isNull(4) ? "" : cursor.getString(4);
                if (endMs <= startMs) endMs = startMs + resolveDurationMs(duration, allDay);
                if (endMs <= startMs) endMs = startMs + (allDay ? 24L * 60 * 60 * 1000 : 60L * 60 * 1000);
                int availability = cursor.isNull(7) ? CalendarContract.Events.AVAILABILITY_BUSY : cursor.getInt(7);
                if (availability < 0 || availability > 3) availability = CalendarContract.Events.AVAILABILITY_BUSY;
                var candidate = new Candidate(id, calendarId, allDay, startMs, endMs,
                        status == CalendarContract.Events.STATUS_TENTATIVE
                                ? CalendarContract.Events.STATUS_TENTATIVE
                                : CalendarContract.Events.STATUS_CONFIRMED,
                        availability);
                if (selected.size() >= MAX_EVENTS && order.compare(candidate, selected.get(selected.size() - 1)) >= 0) {
                    continue;
                }
                int index = 0;
                while (index < selected.size() && order.compare(selected.get(index), candidate) <= 0) index++;
                selected.add(index, candidate);
                if (selected.size() > MAX_EVENTS) selected.remove(selected.size() - 1);
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (RuntimeException unavailable) {
            throw new IOException("Calendar events query failed", unavailable);
        }
        if (selected.isEmpty()) return List.of();

        Map<Long, Candidate> byId = new HashMap<>();
        List<String> detailArgs = new ArrayList<>(selected.size());
        for (var candidate : selected) {
            byId.put(candidate.id(), candidate);
            detailArgs.add(Long.toString(candidate.id()));
        }
        String detailPlaceholders = String.join(",", java.util.Collections.nCopies(selected.size(), "?"));
        String detailSelection = CalendarContract.Events.DELETED + " = 0 AND "
                + CalendarContract.Events._ID + " IN (" + detailPlaceholders + ")";
        String[] textProjection = {
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.RRULE
        };
        List<EventKitCalendarCommand.Event> events = new ArrayList<>(selected.size());
        try (var cursor = resolver.query(CalendarContract.Events.CONTENT_URI, textProjection, detailSelection,
                detailArgs.toArray(new String[0]), null)) {
            if (cursor == null) throw new IOException("Calendar events unavailable");
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                var candidate = byId.get(id);
                if (candidate == null) continue;
                String title = cursor.isNull(1) ? null : cursor.getString(1);
                String description = cursor.isNull(2) ? "" : cursor.getString(2);
                String location = cursor.isNull(3) ? "" : cursor.getString(3);
                String rrule = cursor.isNull(4) ? "" : cursor.getString(4);
                rrule = bounded(sanitize(rrule, false).trim(), MAX_RRULE_BYTES);
                if (rrule.startsWith("RRULE:")) rrule = rrule.substring("RRULE:".length()).trim();
                String safeTitle = sanitize(title == null ? "" : title, true);
                if (safeTitle.isBlank()) safeTitle = "(No title)";
                events.add(new EventKitCalendarCommand.Event(
                        candidate.id(), candidate.calendarId(),
                        bounded(safeTitle, MAX_TITLE_BYTES),
                        bounded(sanitize(description == null ? "" : description, true), MAX_DESCRIPTION_BYTES),
                        bounded(sanitize(location == null ? "" : location, true), MAX_LOCATION_BYTES),
                        candidate.allDay(), candidate.startMs(), candidate.endMs(), rrule,
                        candidate.status(), candidate.availability()));
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (RuntimeException unavailable) {
            throw new IOException("Calendar events query failed", unavailable);
        }
        events.sort(Comparator.<EventKitCalendarCommand.Event>comparingLong(
                        event -> Math.max(event.startMs(), now))
                .thenComparingLong(EventKitCalendarCommand.Event::id));
        int eventBytes = 0;
        for (var event : events) eventBytes += EventKitCalendarCommand.encodedEventBytes(event);
        while (!events.isEmpty() && eventBytes > eventBudget) {
            var removed = events.remove(events.size() - 1);
            eventBytes -= EventKitCalendarCommand.encodedEventBytes(removed);
        }
        return events;
    }

    private static List<EventKitCalendarCommand.Calendar> fitCalendarsToBudget(
            List<EventKitCalendarCommand.Calendar> calendars) {
        long limit = EventKitCalendarCommand.MAX_SNAPSHOT_BYTES - SNAPSHOT_BASE_BYTES - CALENDAR_SECTION_RESERVE;
        int total = 0;
        for (var calendar : calendars) total += EventKitCalendarCommand.encodedCalendarBytes(calendar);
        if (total <= limit) return calendars;
        List<EventKitCalendarCommand.Calendar> result = new ArrayList<>(calendars);
        for (int i = result.size() - 1; i >= 0 && total > limit; i--) {
            var calendar = result.get(i);
            int titleBytes = calendar.title().getBytes(StandardCharsets.UTF_8).length;
            int overflow = (int) Math.min(Integer.MAX_VALUE, total - limit);
            String shortened = bounded(calendar.title(), Math.max(1, titleBytes - overflow));
            if (shortened.isBlank()) shortened = "C";
            var replacement = new EventKitCalendarCommand.Calendar(
                    calendar.id(), shortened, calendar.colorArgb(), calendar.primary());
            total -= EventKitCalendarCommand.encodedCalendarBytes(calendar);
            total += EventKitCalendarCommand.encodedCalendarBytes(replacement);
            result.set(i, replacement);
        }
        return result;
    }

    private static String sanitize(String value, boolean allowWhitespace) {
        if (value == null) return "";
        StringBuilder out = null;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            int width = Character.charCount(codePoint);
            boolean forbidden = codePoint == 0x7f
                    || codePoint < 0x20 && !(allowWhitespace
                    && (codePoint == '\n' || codePoint == '\r' || codePoint == '\t'));
            if (forbidden) {
                if (out == null) {
                    out = new StringBuilder(value.length());
                    out.append(value, 0, i);
                }
                out.append(' ');
            } else if (out != null) {
                out.appendCodePoint(codePoint);
            }
            i += width;
        }
        return out == null ? value : out.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "Calendar";
    }

    static String bounded(String value, int maxBytes) {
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

    static long resolveDurationMs(String value, boolean allDay) {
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
