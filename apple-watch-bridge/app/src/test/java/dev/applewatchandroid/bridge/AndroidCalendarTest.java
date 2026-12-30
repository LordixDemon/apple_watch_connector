package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public final class AndroidCalendarTest {
    @Test
    public void statusDoesNotKeepStaleSyncingWithoutAReadyWatch() {
        assertEquals("OFF",
                AndroidCalendarSync.resolveStatus(false, true, true, "pair", "TRANSFERRED"));
        assertEquals("OFF",
                AndroidCalendarSync.resolveStatus(false, false, false, null, "SYNCING"));
        assertEquals("PERMISSION_REQUIRED",
                AndroidCalendarSync.resolveStatus(true, false, true, "pair", "TRANSFERRED"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, true, false, null, "TRANSFERRED"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, true, false, "pair", "READY"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, true, false, "pair", ""));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, true, false, "pair", "SYNCING"));
        assertEquals("WAITING_FOR_WATCH",
                AndroidCalendarSync.resolveStatus(true, true, false, "pair", "RETRY_NEEDED"));
        assertEquals("TRANSFERRED",
                AndroidCalendarSync.resolveStatus(true, true, false, "pair", "TRANSFERRED"));
        assertEquals("SYNCING",
                AndroidCalendarSync.resolveStatus(true, true, true, "pair", "SYNCING"));
        assertEquals("READY",
                AndroidCalendarSync.resolveStatus(true, true, true, "pair", ""));
        assertEquals("RETRY_NEEDED",
                AndroidCalendarSync.resolveStatus(true, true, true, "pair", "RETRY_NEEDED"));
    }

    @Test
    public void opensCalendarSettingsOnlyWhenPermanentlyDenied() {
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(true, false, 10L));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(true, true, 10L));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(false, true, 10L));
        assertTrue(BridgePermissionActivity.shouldOpenCalendarSettings(false, false, 0L));
        assertTrue(BridgePermissionActivity.shouldOpenCalendarSettings(false, false, 499L));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(false, false, 500L));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(false, false, 1500L));
        assertFalse(BridgePermissionActivity.shouldOpenCalendarSettings(false, false, -1L));
    }

    @Test
    public void computesWindowBoundsAcrossTimezonesAndExtremes() {
        long oneDayMs = 24L * 60 * 60 * 1000L;
        // 2026-04-21T02:00Z is still 2026-04-20 18:00 in UTC-8.
        long utc8Now = Instant.parse("2026-04-21T02:00:00Z").toEpochMilli();
        AndroidCalendarSource.WindowBounds utc8 =
                AndroidCalendarSource.computeWindowBounds(utc8Now, ZoneOffset.ofHours(-8));
        long localTodayUtc = Instant.parse("2026-04-20T00:00:00Z").toEpochMilli();
        long localTomorrowUtc = Instant.parse("2026-04-21T00:00:00Z").toEpochMilli();
        long localYesterdayUtc = Instant.parse("2026-04-19T00:00:00Z").toEpochMilli();
        long localHorizonUtc = Instant.parse("2026-05-20T00:00:00Z").toEpochMilli();
        assertEquals(localTodayUtc, utc8.localTodayUtcMidnightMs());
        assertEquals(localHorizonUtc, utc8.localHorizonUtcMidnightMs());
        assertEquals(localTodayUtc - oneDayMs, utc8.queryBeginMs());
        assertTrue(AndroidCalendarSource.isInstanceInWindow(true, localTodayUtc, localTomorrowUtc, utc8));
        assertFalse(AndroidCalendarSource.isInstanceInWindow(true, localYesterdayUtc, localTodayUtc, utc8));

        // UTC+9 at MAX_EVENT_TIME_MS clamps cleanly without overflowing LocalDate year 9999.
        AndroidCalendarSource.WindowBounds utcPlus9Max = AndroidCalendarSource.computeWindowBounds(
                EventKitCalendarCommand.MAX_EVENT_TIME_MS, ZoneOffset.ofHours(9));
        long maxDateUtcMidnight = Instant.parse("9999-12-31T00:00:00Z").toEpochMilli();
        assertEquals(EventKitCalendarCommand.MAX_EVENT_TIME_MS, utcPlus9Max.nowMs());
        assertEquals(EventKitCalendarCommand.MAX_EVENT_TIME_MS, utcPlus9Max.timedHorizonMs());
        assertEquals(maxDateUtcMidnight, utcPlus9Max.localTodayUtcMidnightMs());
        assertEquals(maxDateUtcMidnight, utcPlus9Max.localHorizonUtcMidnightMs());
        assertEquals(EventKitCalendarCommand.MAX_EVENT_TIME_MS, utcPlus9Max.queryEndMs());

        // UTC-8 at epoch 0 clamps cleanly to 1970-01-01 and never underflows queryBeginMs.
        AndroidCalendarSource.WindowBounds utcMinus8Epoch =
                AndroidCalendarSource.computeWindowBounds(0L, ZoneOffset.ofHours(-8));
        assertEquals(0L, utcMinus8Epoch.nowMs());
        assertEquals(0L, utcMinus8Epoch.localTodayUtcMidnightMs());
        assertEquals(0L, utcMinus8Epoch.queryBeginMs());
    }

    @Test
    public void clampsEndBeforeWindowCheckAndAcceptsPre2001RecurringOccurrences() {
        long oneHourMs = 60L * 60 * 1000L;
        long oneDayMs = 24L * oneHourMs;
        long nowMs = Instant.parse("2026-04-21T12:00:00Z").toEpochMilli();
        AndroidCalendarSource.WindowBounds bounds =
                AndroidCalendarSource.computeWindowBounds(nowMs, ZoneOffset.UTC);

        // Zero-duration timed event starting 30 minutes ago becomes ongoing once clamped to +1h.
        long timedBegin = nowMs - 30 * 60_000L;
        long clampedTimedEnd = AndroidCalendarSource.clampEndMs(timedBegin, timedBegin, false);
        assertEquals(timedBegin + oneHourMs, clampedTimedEnd);
        assertTrue(AndroidCalendarSource.isInstanceInWindow(false, timedBegin, clampedTimedEnd, bounds));

        // Zero-duration all-day event on local today becomes valid once clamped to +1d.
        long allDayBegin = bounds.localTodayUtcMidnightMs();
        long clampedAllDayEnd = AndroidCalendarSource.clampEndMs(allDayBegin, allDayBegin, true);
        assertEquals(allDayBegin + oneDayMs, clampedAllDayEnd);
        assertTrue(AndroidCalendarSource.isInstanceInWindow(true, allDayBegin, clampedAllDayEnd, bounds));

        // Far-future end timestamp is clamped to MAX_EVENT_TIME_MS and remains in window.
        long farFutureEnd = AndroidCalendarSource.clampEndMs(nowMs, Long.MAX_VALUE, false);
        assertEquals(EventKitCalendarCommand.MAX_EVENT_TIME_MS, farFutureEnd);
        assertTrue(AndroidCalendarSource.isInstanceInWindow(false, nowMs, farFutureEnd, bounds));

        // Boundary rejections: Apple epoch and MAX_EVENT_TIME_MS begin timestamps.
        assertFalse(AndroidCalendarSource.isInstanceInWindow(
                false, ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS, nowMs + oneHourMs, bounds));
        assertFalse(AndroidCalendarSource.isInstanceInWindow(
                false,
                EventKitCalendarCommand.MAX_EVENT_TIME_MS,
                AndroidCalendarSource.clampEndMs(
                        EventKitCalendarCommand.MAX_EVENT_TIME_MS,
                        EventKitCalendarCommand.MAX_EVENT_TIME_MS,
                        false),
                bounds));

        // Pre-2001 recurring master expanded by Instances into a 2026 occurrence is accepted.
        long recurring2026Begin = Instant.parse("2026-04-25T09:00:00Z").toEpochMilli();
        long recurring2026End = recurring2026Begin + oneHourMs;
        assertTrue(AndroidCalendarSource.isInstanceInWindow(false, recurring2026Begin, recurring2026End, bounds));
    }

    @Test
    public void sortKeyOrdersOngoingAndUpcomingEventsChronologically() {
        long nowMs = Instant.parse("2026-04-21T12:00:00Z").toEpochMilli();
        AndroidCalendarSource.WindowBounds bounds =
                AndroidCalendarSource.computeWindowBounds(nowMs, ZoneOffset.UTC);
        long earlierTimed = nowMs - 30 * 60_000L;
        long futureTimed = nowMs + 2 * 3_600_000L;
        long pastMultiDayAllDay = Instant.parse("2026-04-18T00:00:00Z").toEpochMilli();
        long futureAllDay = Instant.parse("2026-04-24T00:00:00Z").toEpochMilli();

        assertEquals(nowMs, AndroidCalendarSource.sortKeyMs(false, earlierTimed, bounds));
        assertEquals(futureTimed, AndroidCalendarSource.sortKeyMs(false, futureTimed, bounds));
        assertEquals(bounds.localTodayUtcMidnightMs(),
                AndroidCalendarSource.sortKeyMs(true, pastMultiDayAllDay, bounds));
        assertEquals(futureAllDay, AndroidCalendarSource.sortKeyMs(true, futureAllDay, bounds));
        assertTrue(AndroidCalendarSource.sortKeyMs(true, pastMultiDayAllDay, bounds)
                < AndroidCalendarSource.sortKeyMs(false, earlierTimed, bounds));
        assertTrue(AndroidCalendarSource.sortKeyMs(false, futureTimed, bounds)
                < AndroidCalendarSource.sortKeyMs(true, futureAllDay, bounds));
    }

    @Test
    public void derivesDeterministicPositiveOccurrenceIdsAndAdvancesOnCollision() {
        long begin1 = Instant.parse("2026-04-21T09:00:00Z").toEpochMilli();
        long begin2 = Instant.parse("2026-04-22T09:00:00Z").toEpochMilli();
        long id1a = AndroidCalendarSource.deriveOccurrenceId(42L, begin1, new HashSet<>());
        long id1b = AndroidCalendarSource.deriveOccurrenceId(42L, begin1, new HashSet<>());
        long id2 = AndroidCalendarSource.deriveOccurrenceId(42L, begin2, new HashSet<>());
        assertTrue(id1a > 0L);
        assertEquals(id1a, id1b);
        assertTrue(id2 > 0L);
        assertNotEquals(id1a, id2);

        Set<Long> used = new HashSet<>();
        used.add(id1a);
        long expectedAdvanced = id1a == Long.MAX_VALUE ? 1L : id1a + 1L;
        long collided = AndroidCalendarSource.deriveOccurrenceId(42L, begin1, used);
        assertEquals(expectedAdvanced, collided);
        assertTrue(used.contains(collided));
        assertEquals(2, used.size());
    }

    @Test
    public void boundsStringsAtUtf8CodePointBoundaries() {
        String value = "aé日😀";
        assertEquals("aé", AndroidCalendarSource.bounded(value, 3));
        assertEquals("aé日", AndroidCalendarSource.bounded(value, 6));
        assertEquals(value, AndroidCalendarSource.bounded(value, 64));
        assertEquals("", AndroidCalendarSource.bounded(value, 0));
        assertTrue(AndroidCalendarSource.bounded(value, 1).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length <= 1);
        assertEquals("", AndroidCalendarSource.bounded("日", 2));
    }

    @Test
    public void resolvesAndroidAndIsoDurationsWithBounds() {
        long hour = 3_600_000L;
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("", false));
        assertEquals(24 * hour, AndroidCalendarSource.resolveDurationMs("", true));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("3600", false));
        assertEquals(2 * hour + 30 * 60_000L, AndroidCalendarSource.resolveDurationMs("P0DT2H30M", false));
        assertEquals(7 * 24 * hour, AndroidCalendarSource.resolveDurationMs("P1W", false));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("500000000000", false));
        assertEquals(24 * hour, AndroidCalendarSource.resolveDurationMs("0", true));
        assertEquals(hour, AndroidCalendarSource.resolveDurationMs("P999999999999999999999S", false));
        assertFalse(AndroidCalendarSource.resolveDurationMs("garbage", false) <= 0);
    }

    @Test
    public void sanitizeTitleFallsBackWhenBlankAfterSanitizingOrBounding() {
        assertEquals("Calendar", AndroidCalendarSource.sanitizeTitle("\u0001\u0002", false, "Calendar"));
        assertEquals("(No title)", AndroidCalendarSource.sanitizeTitle("\u0001\u0002", true, "(No title)"));
        assertEquals("Calendar", AndroidCalendarSource.sanitizeTitle("\u0000\u007f", false, "Calendar"));
        assertEquals("(No title)", AndroidCalendarSource.sanitizeTitle("\t\n\r", true, "(No title)"));

        String padded = " ".repeat(4096) + "Actual";
        assertEquals("Calendar", AndroidCalendarSource.sanitizeTitle(padded, false, "Calendar"));
        assertEquals("(No title)", AndroidCalendarSource.sanitizeTitle(padded, true, "(No title)"));

        assertEquals("Calendar", AndroidCalendarSource.sanitizeTitle(null, false, "Calendar"));
        assertEquals("Work Cal", AndroidCalendarSource.sanitizeTitle("Work\u0001Cal", false, "Calendar"));
        assertEquals("Team\nSync", AndroidCalendarSource.sanitizeTitle("Team\nSync", true, "(No title)"));
    }
}
