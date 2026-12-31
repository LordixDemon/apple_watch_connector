package dev.applewatchandroid.bridge;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict bounded JSON codec for the Companion and Desktop Watch Weather saved-cities list.
 * Uses {@link BoundedJson} with zero Android {@code org.json} dependency and enforces a
 * closed 4-key schema ({@code name}, {@code latitude}, {@code longitude}, {@code timeZone}),
 * finite coordinate ranges, IANA time-zone validation, and coordinate deduplication.
 */
final class WeatherCitiesJson {
    static final int MAX_CITIES = 50;
    static final int MAX_JSON_BYTES = 32_768;
    static final int MAX_JSON_NODES = 1_024;
    static final int MAX_NAME_LENGTH = 128;
    static final int MAX_TIME_ZONE_LENGTH = 64;

    private static final Set<String> ALLOWED_KEYS =
            Set.of("name", "latitude", "longitude", "timeZone");

    private WeatherCitiesJson() {
    }

    static List<NativeWeatherLocationsCodec.City> parse(String json) {
        if (json == null || json.isBlank()) {
            throw invalid();
        }
        return BridgeCodecSupport.decodeJsonString(json, MAX_JSON_BYTES, WeatherCitiesJson::parseUtf8);
    }

    static List<NativeWeatherLocationsCodec.City> parseUtf8(byte[] utf8) {
        Object decoded = BoundedJson.decode(utf8, MAX_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof List<?> list) || list.size() > MAX_CITIES) {
            throw invalid();
        }
        List<NativeWeatherLocationsCodec.City> cities = new ArrayList<>(list.size());
        Set<String> seenIdentifiers = new HashSet<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw invalid();
            }
            if (map.size() != ALLOWED_KEYS.size()) {
                throw invalid();
            }
            BridgeCodecSupport.requireAllowedKeys(map, ALLOWED_KEYS, "weather city");
            Object rawName = map.get("name");
            Object rawLatitude = map.get("latitude");
            Object rawLongitude = map.get("longitude");
            Object rawTimeZone = map.get("timeZone");
            if (!(rawName instanceof String name)
                    || !(rawLatitude instanceof Double latitude)
                    || !(rawLongitude instanceof Double longitude)
                    || !(rawTimeZone instanceof String timeZone)) {
                throw invalid();
            }
            NativeWeatherLocationsCodec.City city =
                    new NativeWeatherLocationsCodec.City(name, latitude, longitude, timeZone);
            if (!seenIdentifiers.add(city.identifier())) {
                throw invalid();
            }
            cities.add(city);
        }
        return List.copyOf(cities);
    }

    static String encode(List<NativeWeatherLocationsCodec.City> cities) {
        if (cities == null || cities.size() > MAX_CITIES) {
            throw invalid();
        }
        Set<String> seenIdentifiers = new HashSet<>(cities.size());
        StringBuilder out = new StringBuilder(Math.max(2, cities.size() * 96));
        out.append('[');
        for (int i = 0; i < cities.size(); i++) {
            NativeWeatherLocationsCodec.City city = cities.get(i);
            if (city == null || !seenIdentifiers.add(city.identifier())) {
                throw invalid();
            }
            if (i > 0) {
                out.append(',');
            }
            out.append("{\"name\":");
            BridgeCodecSupport.appendJsonString(out, city.name());
            out.append(",\"latitude\":");
            out.append(NativeWeatherLocationsCodec.coordinateText(city.latitude()));
            out.append(",\"longitude\":");
            out.append(NativeWeatherLocationsCodec.coordinateText(city.longitude()));
            out.append(",\"timeZone\":");
            BridgeCodecSupport.appendJsonString(out, city.timeZone());
            out.append('}');
        }
        out.append(']');
        String json = out.toString();
        byte[] encoded = BridgeCodecSupport.encodeBoundedJsonUtf8(json, MAX_JSON_BYTES, "Weather cities JSON");
        BridgeCodecSupport.wipe(encoded);
        return json;
    }

    static byte[] encodeUtf8(List<NativeWeatherLocationsCodec.City> cities) {
        String json = encode(cities);
        return BridgeCodecSupport.encodeBoundedJsonUtf8(json, MAX_JSON_BYTES, "Weather cities JSON");
    }

    static boolean isAllowedTimeZone(String timeZone) {
        if (timeZone == null || timeZone.isEmpty() || timeZone.length() > MAX_TIME_ZONE_LENGTH
                || BridgeCodecSupport.hasControlChar(timeZone)) {
            return false;
        }
        return "UTC".equals(timeZone) || ZoneId.getAvailableZoneIds().contains(timeZone);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Watch Weather city list JSON");
    }
}
