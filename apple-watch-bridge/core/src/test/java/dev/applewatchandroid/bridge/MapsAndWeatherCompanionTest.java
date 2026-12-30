package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class MapsAndWeatherCompanionTest {
    private static byte[] bytes(ByteBuffer input) {
        int length = 0;
        int shift = 0;
        int next;
        do {
            next = input.get() & 255;
            length |= (next & 127) << shift;
            shift += 7;
        } while ((next & 128) != 0);
        byte[] result = new byte[length];
        input.get(result);
        return result;
    }

    private static WeatherCompanionCatalog.Result receive(
            WeatherCompanionCatalog catalog, Map<String, Object> message) {
        return catalog.receive(AppleBinaryPropertyList.encode(message));
    }

    // --- NativeMapsCompanionCodec ---

    @Test
    public void readsNativeServiceRequestWithOpaqueCompressedArguments() {
        // NMMessage.type=502, compressedArguments contains opaque bytes.
        assertEquals(502, NativeMapsCompanionCodec.requestType(new byte[]{8, (byte) 0xf6, 3, 26, 3, 0, 1, 2}));
        assertEquals(52, NativeMapsCompanionCodec.requestType(new byte[]{8, 52}));
    }

    @Test
    public void rejectsMalformedOrAmbiguousRequests() {
        for (byte[] input : new byte[][]{
            new byte[0],
            {8},
            {8, 1, 8, 2},
            {10, 0},
            {8, (byte) 0x80},
            {8, 1, 18, 3, 1},
            {8, 1, 0},
            {8, 1, 15},
            {8, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 15},
            new byte[128 * 1024 + 1]
        }) {
            assertThrows(IllegalArgumentException.class, () -> NativeMapsCompanionCodec.requestType(input));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeMapsCompanionCodec.requestType(null));
    }

    @Test
    public void replyMatchesNativeErrorArchiveAndNativeNmReplyFieldNumbers() throws Exception {
        UUID sender = UUID.randomUUID();
        ByteBuffer reply = ByteBuffer.wrap(NativeMapsCompanionCodec.networkUnavailableReply(sender));
        assertEquals(10, reply.get() & 255); // NMReply.arguments field 1
        ByteBuffer argument = ByteBuffer.wrap(bytes(reply));
        assertEquals(8, argument.get() & 255); // NMArgument.tag field 1
        assertEquals(3, argument.get() & 255); // error argument
        assertEquals(42, argument.get() & 255); // NMArgument.dataValue field 5
        Object archive = AppleBinaryPropertyList.decode(bytes(argument));
        assertFalse(argument.hasRemaining());
        var objects = (List<?>) ((Map<?, ?>) archive).get("$objects");
        assertEquals("GEOErrorDomain", objects.get(2));
        var error = (Map<?, ?>) objects.get(1);
        assertEquals(-6L, error.get("NSCode"));
        assertEquals(new AppleBinaryPropertyList.Uid(2), error.get("NSDomain"));
        assertEquals(Map.of("d", new AppleBinaryPropertyList.Uid(1)), ((Map<?, ?>) archive).get("$top"));
        assertEquals(26, reply.get() & 255); // NMReply.senderUUID field 3
        assertEquals(sender.toString().toUpperCase(Locale.ROOT), new String(bytes(reply), StandardCharsets.US_ASCII));
        assertFalse(reply.hasRemaining());
    }

    @Test
    public void usesNativeDefaultClassCLane() {
        var route = IdsApplicationRoute.forTopic(NativeMapsCompanionCodec.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, route.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, route.idsPriority);
    }

    // --- WeatherCompanionCatalog ---

    @Test
    public void catalogUsesDefaultClassCWithoutMovingUpstreamDefaultAppList() {
        var catalog = IdsApplicationRoute.counterpartCatalog();
        var existing = IdsApplicationRoute.forTopic(AppSyncConduitCodec.TOPIC);
        assertEquals(existing.topic, catalog.topic);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, catalog.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, catalog.idsPriority);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, existing.idsPriority);
    }

    @Test
    public void nativeFetchSequenceUsesOneStableDatabaseAndRequiredCounterparts() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        Map<?, ?> announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        assertArrayEquals(catalog.announce(), new WeatherCompanionCatalog(pair).announce());
        assertFalse(Arrays.equals(catalog.announce(), new WeatherCompanionCatalog(UUID.randomUUID()).announce()));
        assertEquals(1L, announcement.get("T"));
        assertEquals(4L, announcement.get("DBS"));
        Object database = announcement.get("DBU");
        var bundles = receive(catalog, Map.of("T", 28L));
        assertEquals(29, bundles.responseType());
        assertFalse(bundles.confirmed());
        Map<?, ?> list = (Map<?, ?>) AppleBinaryPropertyList.decode(bundles.reply());
        assertEquals(List.of("com.apple.weather", "com.apple.compass", "com.apple.shortcuts", "com.apple.mobilecal"), list.get("BL"));
        assertEquals(database, list.get("DBU"));
        var apps = receive(
                catalog, Map.of("T", 23L, "BL", List.of("com.apple.weather", "com.apple.compass", "com.apple.shortcuts", "com.apple.mobilecal")));
        Map<?, ?> info = (Map<?, ?>) AppleBinaryPropertyList.decode(apps.reply());
        var weather = (Map<?, ?>) ((List<?>) info.get("IL")).get(0);
        assertEquals(database, weather.get("DBUUID"));
        assertEquals(1L, weather.get("sequenceNumber"));
        assertEquals(List.of("com.apple.weather.watchapp"), weather.get("counterpartIdentifiers"));
        var compass = (Map<?, ?>) ((List<?>) info.get("IL")).get(1);
        assertEquals(database, compass.get("DBUUID"));
        assertEquals(2L, compass.get("sequenceNumber"));
        assertEquals("com.apple.compass", compass.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.NanoCompass.watchkitapp"), compass.get("counterpartIdentifiers"));
        var shortcuts = (Map<?, ?>) ((List<?>) info.get("IL")).get(2);
        assertEquals(database, shortcuts.get("DBUUID"));
        assertEquals(3L, shortcuts.get("sequenceNumber"));
        assertEquals("com.apple.shortcuts", shortcuts.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.shortcuts.watch"), shortcuts.get("counterpartIdentifiers"));
        var calendar = (Map<?, ?>) ((List<?>) info.get("IL")).get(3);
        assertEquals(database, calendar.get("DBUUID"));
        assertEquals(4L, calendar.get("sequenceNumber"));
        assertEquals("com.apple.mobilecal", calendar.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.NanoCalendar"), calendar.get("counterpartIdentifiers"));
        assertEquals("Calendar (Android compatibility)", calendar.get("n"));
        var events = receive(catalog, Map.of("T", 25L));
        Map<?, ?> history = (Map<?, ?>) AppleBinaryPropertyList.decode(events.reply());
        assertEquals(26L, history.get("T"));
        assertEquals(2L, history.get("DBS"));
        assertEquals(
                List.of(
                        Map.of("R", 0L, "B", "com.apple.compass", "S", 2L),
                        Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L),
                        Map.of("R", 0L, "B", "com.apple.mobilecal", "S", 4L)),
                history.get("AE"));
        assertFalse(events.confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", UUID.randomUUID().toString(), "DBS", 1L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 1L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 3L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 4L)).confirmed());
        Map<?, ?> acknowledged = (Map<?, ?>) AppleBinaryPropertyList.decode(receive(catalog, Map.of("T", 25L)).reply());
        assertEquals(5L, acknowledged.get("DBS"));
        assertEquals(List.of(), acknowledged.get("AE"));
    }

    @Test
    public void weatherOnlyUpgradeKeepsDatabaseAndAddsMissingCounterpartsWithIdempotentHistory() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        String oldDatabase = UUID.nameUUIDFromBytes(
                        ("awc-weather-counterpart-v1/" + pair).getBytes(StandardCharsets.US_ASCII))
                .toString()
                .toUpperCase(Locale.ROOT);
        Map<?, ?> announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        assertEquals(oldDatabase, announcement.get("DBU"));
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 1L)).confirmed());
        byte[] first = receive(catalog, Map.of("T", 25L)).reply();
        assertArrayEquals(first, receive(new WeatherCompanionCatalog(pair), Map.of("T", 25L)).reply());
        var history = (Map<?, ?>) AppleBinaryPropertyList.decode(first);
        assertEquals(
                List.of(
                        Map.of("R", 0L, "B", "com.apple.compass", "S", 2L),
                        Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L),
                        Map.of("R", 0L, "B", "com.apple.mobilecal", "S", 4L)),
                history.get("AE"));
        var info = (Map<?, ?>) AppleBinaryPropertyList.decode(
                receive(catalog, Map.of("T", 23L, "BL", List.of("com.apple.compass"))).reply());
        var records = (List<?>) info.get("IL");
        assertEquals(1, records.size());
        assertEquals("com.apple.compass", ((Map<?, ?>) records.get(0)).get("CFBundleIdentifier"));
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 2L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 3L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 4L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 1L)).confirmed());
    }

    @Test
    public void compassCatalogUpgradeAddsOnlyShortcutsAndDoesNotReplayOrRemoveExistingApps() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        var announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        Object database = announcement.get("DBU");
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        var expected = List.of(
                Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L),
                Map.of("R", 0L, "B", "com.apple.mobilecal", "S", 4L));
        byte[] first = receive(catalog, Map.of("T", 25L)).reply();
        assertArrayEquals(first, receive(catalog, Map.of("T", 25L)).reply());
        var remaining = (Map<?, ?>) AppleBinaryPropertyList.decode(first);
        assertEquals(3L, remaining.get("DBS"));
        assertEquals(expected, remaining.get("AE"));
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 3L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 4L)).confirmed());
        var caughtUp = (Map<?, ?>) AppleBinaryPropertyList.decode(receive(catalog, Map.of("T", 25L)).reply());
        assertEquals(List.of(), caughtUp.get("AE"));
        assertEquals(5L, caughtUp.get("DBS"));
    }

    @Test
    public void doesNotAcknowledgeWatchDataOrInventUnsupportedCompanionApps() {
        var catalog = new WeatherCompanionCatalog(UUID.randomUUID());
        for (long type : new long[]{2, 4, 5, 30}) {
            var result = receive(catalog, Map.of("T", type));
            assertNull(result.reply());
            assertFalse(result.confirmed());
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> receive(catalog, Map.of("T", 23L, "BL", List.of("com.apple.Health"))));
        assertThrows(IllegalArgumentException.class, () -> receive(catalog, Map.of("T", 27L)));
        var oversized = catalog.receive(new byte[64 * 1024 + 1]);
        assertNull(oversized.reply());
        assertFalse(oversized.confirmed());
        assertFalse(receive(catalog, Map.of(
                "T", 23L, "BL", List.of("com.apple.mobilecal"))).confirmed());
        var calendarInfo = (Map<?, ?>) AppleBinaryPropertyList.decode(
                receive(catalog, Map.of("T", 23L, "BL", List.of("com.apple.mobilecal"))).reply());
        var record = (Map<?, ?>) ((List<?>) calendarInfo.get("IL")).get(0);
        assertEquals("com.apple.mobilecal", record.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.NanoCalendar"), record.get("counterpartIdentifiers"));
        assertTrue(catalog.includesWeatherMaps());
        assertThrows(IllegalArgumentException.class, () -> catalog.receive(null));
        assertThrows(IllegalArgumentException.class, () -> catalog.receive(new byte[0]));
    }

    @Test
    public void calendarOnlyCatalogPublishesSingleCounterpartWithoutWeatherMaps() {
        UUID pair = UUID.randomUUID();
        var full = new WeatherCompanionCatalog(pair);
        var calendarOnly = WeatherCompanionCatalog.calendarOnly(pair);
        String expectedDatabase = UUID.nameUUIDFromBytes(
                        ("awc-calendar-counterpart-v1/" + pair).getBytes(StandardCharsets.US_ASCII))
                .toString()
                .toUpperCase(Locale.ROOT);
        assertEquals(expectedDatabase, calendarOnly.databaseUuid());
        assertNotEquals(full.databaseUuid(), calendarOnly.databaseUuid());
        assertEquals(1L, calendarOnly.sequenceNumber());
        assertFalse(calendarOnly.includesWeatherMaps());
        assertTrue(full.includesWeatherMaps());

        Map<?, ?> announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(calendarOnly.announce());
        assertEquals(1L, announcement.get("T"));
        assertEquals(expectedDatabase, announcement.get("DBU"));
        assertEquals(1L, announcement.get("DBS"));

        var bundles = receive(calendarOnly, Map.of("T", 28L));
        assertEquals(29, bundles.responseType());
        assertFalse(bundles.confirmed());
        Map<?, ?> list = (Map<?, ?>) AppleBinaryPropertyList.decode(bundles.reply());
        assertEquals(expectedDatabase, list.get("DBU"));
        assertEquals(1L, list.get("DBS"));
        assertEquals(List.of("com.apple.mobilecal"), list.get("BL"));

        var infoRes = receive(calendarOnly, Map.of("T", 23L, "BL", List.of("com.apple.mobilecal")));
        assertEquals(24, infoRes.responseType());
        Map<?, ?> info = (Map<?, ?>) AppleBinaryPropertyList.decode(infoRes.reply());
        assertEquals(1L, info.get("DBS"));
        var record = (Map<?, ?>) ((List<?>) info.get("IL")).get(0);
        assertEquals("com.apple.mobilecal", record.get("CFBundleIdentifier"));
        assertEquals(expectedDatabase, record.get("DBUUID"));
        assertEquals(1L, record.get("sequenceNumber"));
        assertEquals(List.of("com.apple.NanoCalendar"), record.get("counterpartIdentifiers"));
        assertEquals("Calendar (Android compatibility)", record.get("n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> receive(calendarOnly, Map.of("T", 23L, "BL", List.of("com.apple.weather"))));

        var events = receive(calendarOnly, Map.of("T", 25L));
        assertEquals(26, events.responseType());
        assertFalse(events.confirmed());
        Map<?, ?> history = (Map<?, ?>) AppleBinaryPropertyList.decode(events.reply());
        assertEquals(expectedDatabase, history.get("DBU"));
        assertEquals(2L, history.get("DBS"));
        assertEquals(List.of(), history.get("AE"));

        // T=27 must reject out-of-range sequence (> 1) and confirm at DBS=1.
        assertFalse(receive(calendarOnly, Map.of("T", 27L, "DBU", expectedDatabase, "DBS", 0L)).confirmed());
        assertFalse(receive(calendarOnly, Map.of("T", 27L, "DBU", expectedDatabase, "DBS", 2L)).confirmed());
        assertFalse(receive(calendarOnly, Map.of("T", 27L, "DBU", full.databaseUuid(), "DBS", 1L)).confirmed());
        assertTrue(receive(calendarOnly, Map.of("T", 27L, "DBU", expectedDatabase, "DBS", 1L)).confirmed());

        assertThrows(IllegalArgumentException.class, () -> WeatherCompanionCatalog.calendarOnly(null));
        assertThrows(IllegalArgumentException.class, () -> calendarOnly.receive(null));
        assertThrows(IllegalArgumentException.class, () -> calendarOnly.receive(new byte[0]));
    }
}
