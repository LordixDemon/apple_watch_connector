package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

public final class WeatherCompanionCatalogTest {
    private static WeatherCompanionCatalog.Result receive(WeatherCompanionCatalog catalog, Map<String, Object> message) {
        return catalog.receive(AppleBinaryPropertyList.encode(message));
    }

    @Test public void catalogUsesDefaultClassCWithoutMovingUpstreamDefaultAppList() {
        var catalog = IdsApplicationRoute.counterpartCatalog();
        var existing = IdsApplicationRoute.forTopic(AppSyncConduitCodec.TOPIC);
        assertEquals(existing.topic, catalog.topic);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, catalog.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, catalog.idsPriority);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, existing.idsPriority);
    }

    @Test public void nativeFetchSequenceUsesOneStableDatabaseAndRequiredCounterparts() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        Map<?, ?> announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        assertArrayEquals(catalog.announce(), new WeatherCompanionCatalog(pair).announce());
        assertFalse(java.util.Arrays.equals(catalog.announce(), new WeatherCompanionCatalog(UUID.randomUUID()).announce()));
        assertEquals(1L, announcement.get("T"));assertEquals(3L, announcement.get("DBS"));
        Object database = announcement.get("DBU");
        var bundles = receive(catalog, Map.of("T", 28L));
        assertEquals(29, bundles.responseType());assertFalse(bundles.confirmed());
        Map<?, ?> list = (Map<?, ?>) AppleBinaryPropertyList.decode(bundles.reply());
        assertEquals(List.of("com.apple.weather", "com.apple.compass", "com.apple.shortcuts"), list.get("BL"));assertEquals(database, list.get("DBU"));
        var apps = receive(catalog, Map.of("T", 23L, "BL", List.of("com.apple.weather", "com.apple.compass", "com.apple.shortcuts")));
        Map<?, ?> info = (Map<?, ?>) AppleBinaryPropertyList.decode(apps.reply());
        var weather = (Map<?, ?>) ((List<?>) info.get("IL")).get(0);
        assertEquals(database, weather.get("DBUUID"));assertEquals(1L, weather.get("sequenceNumber"));
        assertEquals(List.of("com.apple.weather.watchapp"), weather.get("counterpartIdentifiers"));
        var compass = (Map<?, ?>) ((List<?>) info.get("IL")).get(1);
        assertEquals(database, compass.get("DBUUID"));assertEquals(2L, compass.get("sequenceNumber"));
        assertEquals("com.apple.compass", compass.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.NanoCompass.watchkitapp"), compass.get("counterpartIdentifiers"));
        var shortcuts = (Map<?, ?>) ((List<?>) info.get("IL")).get(2);
        assertEquals(database, shortcuts.get("DBUUID"));assertEquals(3L, shortcuts.get("sequenceNumber"));
        assertEquals("com.apple.shortcuts", shortcuts.get("CFBundleIdentifier"));
        assertEquals(List.of("com.apple.shortcuts.watch"), shortcuts.get("counterpartIdentifiers"));
        var events = receive(catalog, Map.of("T", 25L));
        Map<?, ?> history = (Map<?, ?>) AppleBinaryPropertyList.decode(events.reply());
        assertEquals(26L, history.get("T"));assertEquals(2L, history.get("DBS"));
        assertEquals(List.of(Map.of("R", 0L, "B", "com.apple.compass", "S", 2L),
                Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L)), history.get("AE"));
        assertFalse(events.confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", UUID.randomUUID().toString(), "DBS", 1L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 1L)).confirmed());
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 3L)).confirmed());
        Map<?, ?> acknowledged = (Map<?, ?>) AppleBinaryPropertyList.decode(receive(catalog, Map.of("T", 25L)).reply());
        assertEquals(4L, acknowledged.get("DBS"));assertEquals(List.of(), acknowledged.get("AE"));
    }

    @Test public void weatherOnlyUpgradeKeepsDatabaseAndAddsMissingCounterpartsWithIdempotentHistory() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        String oldDatabase = UUID.nameUUIDFromBytes(("awc-weather-counterpart-v1/" + pair)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII)).toString().toUpperCase(java.util.Locale.ROOT);
        Map<?, ?> announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        assertEquals(oldDatabase, announcement.get("DBU"));
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 1L)).confirmed());
        byte[] first = receive(catalog, Map.of("T", 25L)).reply();
        assertArrayEquals(first, receive(new WeatherCompanionCatalog(pair), Map.of("T", 25L)).reply());
        var history = (Map<?, ?>) AppleBinaryPropertyList.decode(first);
        assertEquals(List.of(Map.of("R", 0L, "B", "com.apple.compass", "S", 2L),
                Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L)), history.get("AE"));
        var info = (Map<?, ?>) AppleBinaryPropertyList.decode(receive(catalog,
                Map.of("T", 23L, "BL", List.of("com.apple.compass"))).reply());
        var records = (List<?>) info.get("IL");assertEquals(1, records.size());
        assertEquals("com.apple.compass", ((Map<?, ?>) records.get(0)).get("CFBundleIdentifier"));
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 2L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 3L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", oldDatabase, "DBS", 1L)).confirmed());
    }

    @Test public void compassCatalogUpgradeAddsOnlyShortcutsAndDoesNotReplayOrRemoveExistingApps() {
        UUID pair = UUID.randomUUID();
        var catalog = new WeatherCompanionCatalog(pair);
        var announcement = (Map<?, ?>) AppleBinaryPropertyList.decode(catalog.announce());
        Object database = announcement.get("DBU");
        assertFalse(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        var expected = List.of(Map.of("R", 0L, "B", "com.apple.shortcuts", "S", 3L));
        byte[] first = receive(catalog, Map.of("T", 25L)).reply();
        assertArrayEquals(first, receive(catalog, Map.of("T", 25L)).reply());
        var shortcutsOnly = (Map<?, ?>) AppleBinaryPropertyList.decode(first);
        assertEquals(3L, shortcutsOnly.get("DBS"));
        assertEquals(expected, shortcutsOnly.get("AE"));
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 3L)).confirmed());
        assertTrue(receive(catalog, Map.of("T", 27L, "DBU", database, "DBS", 2L)).confirmed());
        var caughtUp = (Map<?, ?>) AppleBinaryPropertyList.decode(receive(catalog, Map.of("T", 25L)).reply());
        assertEquals(List.of(), caughtUp.get("AE"));
    }

    @Test public void doesNotAcknowledgeWatchDataOrInventUnsupportedCompanionApps() {
        var catalog = new WeatherCompanionCatalog(UUID.randomUUID());
        for (long type : new long[] {2, 4, 5, 30}) {
            var result = receive(catalog, Map.of("T", type));
            assertNull(result.reply());assertFalse(result.confirmed());
        }
        assertThrows(IllegalArgumentException.class, () -> receive(catalog,
                Map.of("T", 23L, "BL", List.of("com.apple.Health"))));
        assertThrows(IllegalArgumentException.class, () -> receive(catalog, Map.of("T", 27L)));
    }
}
