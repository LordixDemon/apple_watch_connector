package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.CalendarContract;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only bounded export of visible Android calendars and upcoming events. */
final class AndroidCalendarSource {
    private static final int MAX_SCAN_ROWS = 2000;
    private static final int MAX_EVENTS = 100;
    private static final long ONE_HOUR_MS = 60L * 60 * 1000L;
    private static final long ONE_DAY_MS = 24L * 60 * 60 * 1000L;
    private static final long UPCOMING_HORIZON_MS = 30L * ONE_DAY_MS;
    private static final LocalDate MIN_DATE = LocalDate.of(1970, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    private static final LocalDate MAX_HORIZON_BASE_DATE = LocalDate.of(9999, 12, 1);
    private static final int MAX_TITLE_BYTES = 4096;
    private static final int MAX_DESCRIPTION_BYTES = 32 * 1024;
    private static final int MAX_LOCATION_BYTES = 4096;
    private static final int SNAPSHOT_BASE_BYTES = 1 + 4 + 4;
    private static final int CALENDAR_SECTION_RESERVE = 64;

    private AndroidCalendarSource() { }

    record WindowBounds(
            long nowMs,
            long timedHorizonMs,
            long localTodayUtcMidnightMs,
            long localHorizonUtcMidnightMs,
            long queryBeginMs,
            long queryEndMs) { }

    private record Candidate(long eventId, long calendarId, boolean allDay, long startMs, long endMs,
                             int status, int availability) { }

    private record InstanceKey(long eventId, long beginMs) { }

    private record EventDetails(String title, String description, String location) { }

    static WindowBounds computeWindowBounds(long nowMs, ZoneId zone) {
        long safeNow = Math.max(0L, Math.min(nowMs, EventKitCalendarCommand.MAX_EVENT_TIME_MS));
        LocalDate localToday = Instant.ofEpochMilli(safeNow)
                .atZone(zone != null ? zone : ZoneOffset.UTC)
                .toLocalDate();
        if (localToday.isBefore(MIN_DATE)) {
            localToday = MIN_DATE;
        } else if (localToday.isAfter(MAX_DATE)) {
            localToday = MAX_DATE;
        }
        long localTodayUtcMidnightMs = localToday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        LocalDate horizonDate = localToday.isAfter(MAX_HORIZON_BASE_DATE) ? MAX_DATE : localToday.plusDays(30);
        long localHorizonUtcMidnightMs = Math.min(
                EventKitCalendarCommand.MAX_EVENT_TIME_MS,
                horizonDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
        long timedHorizonMs = safeNow > EventKitCalendarCommand.MAX_EVENT_TIME_MS - UPCOMING_HORIZON_MS
                ? EventKitCalendarCommand.MAX_EVENT_TIME_MS
                : safeNow + UPCOMING_HORIZON_MS;
        long minStart = Math.min(safeNow, localTodayUtcMidnightMs);
        long queryBeginMs = minStart <= ONE_DAY_MS ? 0L : minStart - ONE_DAY_MS;
        long maxEnd = Math.max(timedHorizonMs, localHorizonUtcMidnightMs);
        long queryEndMs = maxEnd >= EventKitCalendarCommand.MAX_EVENT_TIME_MS - ONE_DAY_MS
                ? EventKitCalendarCommand.MAX_EVENT_TIME_MS
                : maxEnd + ONE_DAY_MS;
        return new WindowBounds(
                safeNow,
                timedHorizonMs,
                localTodayUtcMidnightMs,
                localHorizonUtcMidnightMs,
                queryBeginMs,
                queryEndMs);
    }

    static long clampEndMs(long beginMs, long endMs, boolean allDay) {
        long defaultDur = allDay ? ONE_DAY_MS : ONE_HOUR_MS;
        if (endMs <= beginMs) {
            endMs = beginMs > EventKitCalendarCommand.MAX_EVENT_TIME_MS - defaultDur
                    ? EventKitCalendarCommand.MAX_EVENT_TIME_MS
                    : beginMs + defaultDur;
        }
        if (endMs > EventKitCalendarCommand.MAX_EVENT_TIME_MS) {
            endMs = EventKitCalendarCommand.MAX_EVENT_TIME_MS;
        }
        return endMs;
    }

    static boolean isInstanceInWindow(boolean allDay, long beginMs, long endMs, WindowBounds bounds) {
        if (beginMs <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS
                || beginMs >= EventKitCalendarCommand.MAX_EVENT_TIME_MS
                || endMs <= beginMs) {
            return false;
        }
        if (allDay) {
            return beginMs <= bounds.localHorizonUtcMidnightMs()
                    && endMs > bounds.localTodayUtcMidnightMs();
        }
        return beginMs <= bounds.timedHorizonMs() && endMs >= bounds.nowMs();
    }

    static long sortKeyMs(boolean allDay, long beginMs, WindowBounds bounds) {
        return allDay
                ? Math.max(beginMs, bounds.localTodayUtcMidnightMs())
                : Math.max(beginMs, bounds.nowMs());
    }

    static long deriveOccurrenceId(long eventId, long beginMs, Set<Long> used) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256")
                    .digest((eventId + ":" + beginMs).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
        long id = 0L;
        for (int i = 0; i < 8; i++) {
            id = (id << 8) | (digest[i] & 0xffL);
        }
        id &= 0x7fff_ffff_ffff_ffffL;
        if (id == 0L) {
            id = 1L;
        }
        while (!used.add(id)) {
            id = id == Long.MAX_VALUE ? 1L : id + 1L;
        }
        return id;
    }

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
                        sanitizeTitle(title, false, "Calendar"), color, primary));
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
        WindowBounds bounds = computeWindowBounds(now, ZoneId.systemDefault());
        Uri.Builder uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(uriBuilder, bounds.queryBeginMs());
        ContentUris.appendId(uriBuilder, bounds.queryEndMs());
        Uri instancesUri = uriBuilder.build();

        String placeholders = String.join(",", Collections.nCopies(calendars.size(), "?"));
        String selection = CalendarContract.Instances.CALENDAR_ID + " IN (" + placeholders + ")";
        String[] selectionArgs = new String[calendars.size()];
        for (int i = 0; i < calendars.size(); i++) {
            selectionArgs[i] = Long.toString(calendars.get(i).id());
        }
        String[] lightweightProjection = {
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.STATUS,
                CalendarContract.Instances.AVAILABILITY
        };
        String sortOrder = CalendarContract.Instances.BEGIN + " ASC, "
                + CalendarContract.Instances.EVENT_ID + " ASC";
        Comparator<Candidate> order = Comparator
                .<Candidate>comparingLong(candidate -> sortKeyMs(candidate.allDay(), candidate.startMs(), bounds))
                .thenComparingLong(Candidate::eventId)
                .thenComparingLong(Candidate::startMs);
        List<Candidate> selected = new ArrayList<>(MAX_EVENTS + 1);
        Set<InstanceKey> seenInstances = new HashSet<>();
        try (var cursor = resolver.query(instancesUri, lightweightProjection, selection, selectionArgs, sortOrder)) {
            if (cursor == null) throw new IOException("Calendar events unavailable");
            int scanned = 0;
            while (scanned++ < MAX_SCAN_ROWS && cursor.moveToNext()) {
                long eventId = cursor.isNull(0) ? 0L : cursor.getLong(0);
                if (eventId <= 0) continue;
                long calendarId = cursor.isNull(1) ? 0L : cursor.getLong(1);
                if (!calendarIds.containsKey(calendarId)) continue;
                int status = cursor.isNull(5) ? CalendarContract.Events.STATUS_CONFIRMED : cursor.getInt(5);
                if (status == CalendarContract.Events.STATUS_CANCELED) continue;
                long beginMs = cursor.isNull(2) ? 0L : cursor.getLong(2);
                if (beginMs <= ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS
                        || beginMs >= EventKitCalendarCommand.MAX_EVENT_TIME_MS) {
                    continue;
                }
                boolean allDay = !cursor.isNull(4) && cursor.getInt(4) != 0;
                long rawEndMs = cursor.isNull(3) ? 0L : cursor.getLong(3);
                long endMs = clampEndMs(beginMs, rawEndMs, allDay);
                if (!isInstanceInWindow(allDay, beginMs, endMs, bounds)) continue;
                if (!seenInstances.add(new InstanceKey(eventId, beginMs))) continue;
                int availability = cursor.isNull(6) ? CalendarContract.Events.AVAILABILITY_BUSY : cursor.getInt(6);
                if (availability < 0 || availability > 3) availability = CalendarContract.Events.AVAILABILITY_BUSY;
                var candidate = new Candidate(eventId, calendarId, allDay, beginMs, endMs,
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

        Set<Long> uniqueEventIds = new LinkedHashSet<>();
        for (var candidate : selected) {
            uniqueEventIds.add(candidate.eventId());
        }
        List<String> detailArgs = new ArrayList<>(uniqueEventIds.size());
        for (Long eventId : uniqueEventIds) {
            detailArgs.add(Long.toString(eventId));
        }
        String detailPlaceholders = String.join(",", Collections.nCopies(uniqueEventIds.size(), "?"));
        String detailSelection = CalendarContract.Events.DELETED + " = 0 AND "
                + CalendarContract.Events._ID + " IN (" + detailPlaceholders + ")";
        String[] textProjection = {
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION
        };
        Map<Long, EventDetails> detailsById = new HashMap<>(uniqueEventIds.size());
        try (var cursor = resolver.query(CalendarContract.Events.CONTENT_URI, textProjection, detailSelection,
                detailArgs.toArray(new String[0]), null)) {
            if (cursor == null) throw new IOException("Calendar events unavailable");
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (!uniqueEventIds.contains(id)) continue;
                String title = cursor.isNull(1) ? null : cursor.getString(1);
                String description = cursor.isNull(2) ? "" : cursor.getString(2);
                String location = cursor.isNull(3) ? "" : cursor.getString(3);
                detailsById.put(id, new EventDetails(
                        sanitizeTitle(title, true, "(No title)"),
                        bounded(sanitize(description == null ? "" : description, true), MAX_DESCRIPTION_BYTES),
                        bounded(sanitize(location == null ? "" : location, true), MAX_LOCATION_BYTES)));
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (RuntimeException unavailable) {
            throw new IOException("Calendar events query failed", unavailable);
        }
        List<EventKitCalendarCommand.Event> events = new ArrayList<>(selected.size());
        Set<Long> usedOccurrenceIds = new HashSet<>();
        for (var candidate : selected) {
            EventDetails details = detailsById.get(candidate.eventId());
            if (details == null) continue;
            long occurrenceId = deriveOccurrenceId(candidate.eventId(), candidate.startMs(), usedOccurrenceIds);
            events.add(new EventKitCalendarCommand.Event(
                    occurrenceId, candidate.calendarId(),
                    details.title(), details.description(), details.location(),
                    candidate.allDay(), candidate.startMs(), candidate.endMs(), "",
                    candidate.status(), candidate.availability()));
        }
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

    static String sanitizeTitle(String value, boolean allowWhitespace, String fallback) {
        String cleaned = bounded(sanitize(value == null ? "" : value, allowWhitespace), MAX_TITLE_BYTES);
        return cleaned.isBlank() ? fallback : cleaned;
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
