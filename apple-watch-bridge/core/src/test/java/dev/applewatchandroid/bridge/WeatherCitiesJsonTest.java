package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class WeatherCitiesJsonTest {

    @Test
    public void parsesAndEncodesCanonicalCityListsIncludingNegativeZeroAndSmallCoords() {
        assertEquals(List.of(), WeatherCitiesJson.parse("[]"));
        assertEquals("[]", WeatherCitiesJson.encode(List.of()));

        String raw = "[{\"name\":\"  Chingford  \",\"latitude\":51.6301,\"longitude\":0.00051,"
                + "\"timeZone\":\" Europe/London \"},"
                + "{\"name\":\"Null Island\",\"latitude\":-0.0,\"longitude\":-0.0,\"timeZone\":\"UTC\"}]";
        List<NativeWeatherLocationsCodec.City> parsed = WeatherCitiesJson.parse(raw);
        assertEquals(2, parsed.size());
        assertEquals("Chingford", parsed.get(0).name());
        assertEquals(51.6301, parsed.get(0).latitude(), 0.0);
        assertEquals(0.00051, parsed.get(0).longitude(), 0.0);
        assertEquals("Europe/London", parsed.get(0).timeZone());
        assertEquals("LocationID:51.6301:0.00051", parsed.get(0).identifier());

        assertEquals(0L, Double.doubleToRawLongBits(parsed.get(1).latitude()));
        assertEquals(0L, Double.doubleToRawLongBits(parsed.get(1).longitude()));
        assertEquals("UTC", parsed.get(1).timeZone());

        String canonical = WeatherCitiesJson.encode(parsed);
        assertFalse("Encoded JSON must not contain scientific notation", canonical.contains("E-") || canonical.contains("e-"));
        assertTrue(canonical.contains("0.00051"));
        assertEquals(parsed, WeatherCitiesJson.parse(canonical));
    }

    @Test
    public void acceptsMaximumFiftyCitiesWithinNodeAndByteBounds() {
        List<NativeWeatherLocationsCodec.City> fifty = new ArrayList<>();
        for (int i = 0; i < WeatherCitiesJson.MAX_CITIES; i++) {
            fifty.add(new NativeWeatherLocationsCodec.City(
                    "City " + i, -45.0 + i * 1.5, -100.0 + i * 2.0, "Etc/UTC"));
        }
        String encoded = WeatherCitiesJson.encode(fifty);
        assertTrue(encoded.getBytes(StandardCharsets.UTF_8).length <= WeatherCitiesJson.MAX_JSON_BYTES);
        assertEquals(fifty, WeatherCitiesJson.parse(encoded));

        List<NativeWeatherLocationsCodec.City> fiftyOne = new ArrayList<>(fifty);
        fiftyOne.add(new NativeWeatherLocationsCodec.City("Overflow", 80.0, 10.0, "UTC"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.encode(fiftyOne));

        StringBuilder fiftyOneJson = new StringBuilder("[");
        for (int i = 0; i < fiftyOne.size(); i++) {
            if (i > 0) {
                fiftyOneJson.append(',');
            }
            NativeWeatherLocationsCodec.City c = fiftyOne.get(i);
            fiftyOneJson.append("{\"name\":\"").append(c.name())
                    .append("\",\"latitude\":").append(c.latitude())
                    .append(",\"longitude\":").append(c.longitude())
                    .append(",\"timeZone\":\"").append(c.timeZone()).append("\"}");
        }
        fiftyOneJson.append(']');
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(fiftyOneJson.toString()));
    }

    @Test
    public void rejectsNestedDosOversizedSchemaViolationsControlCharsDuplicatesAndInvalidZones() {
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(null));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(""));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse("{}"));

        // Deeply nested array DoS ("[[[[...").
        String deep = "[".repeat(64) + "]".repeat(64);
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(deep));

        // Oversized > 32 KiB JSON.
        String huge = "[\"" + "a".repeat(WeatherCitiesJson.MAX_JSON_BYTES) + "\"]";
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(huge));

        // Unknown extra key.
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\",\"latitude\":41.8,\"longitude\":-87.6,\"timeZone\":\"America/Chicago\",\"extra\":1}]"));

        // Missing key.
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\",\"latitude\":41.8,\"longitude\":-87.6}]"));

        // Wrong field types.
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\",\"latitude\":\"41.8\",\"longitude\":-87.6,\"timeZone\":\"America/Chicago\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\",\"latitude\":41.8,\"longitude\":null,\"timeZone\":\"America/Chicago\"}]"));

        // Control chars (including trailing before trim and C1 controls).
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\\n\",\"latitude\":41.8,\"longitude\":-87.6,\"timeZone\":\"America/Chicago\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chicago\",\"latitude\":41.8,\"longitude\":-87.6,\"timeZone\":\"America/Chicago\\t\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chi\\u0085cago\",\"latitude\":41.8,\"longitude\":-87.6,\"timeZone\":\"America/Chicago\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Chi\\u007fcago\",\"latitude\":41.8,\"longitude\":-87.6,\"timeZone\":\"America/Chicago\"}]"));

        // Out-of-range coordinates.
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Bad\",\"latitude\":90.001,\"longitude\":0.0,\"timeZone\":\"UTC\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Bad\",\"latitude\":0.0,\"longitude\":-180.001,\"timeZone\":\"UTC\"}]"));

        // Invalid time zones (non-IANA or raw offset).
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Bad\",\"latitude\":1.0,\"longitude\":2.0,\"timeZone\":\"Not/AZone\"}]"));
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"Bad\",\"latitude\":1.0,\"longitude\":2.0,\"timeZone\":\"+02:00\"}]"));

        // Duplicate normalized coordinates (-0.0 vs 0.0).
        assertThrows(IllegalArgumentException.class, () -> WeatherCitiesJson.parse(
                "[{\"name\":\"A\",\"latitude\":-0.0,\"longitude\":10.0,\"timeZone\":\"UTC\"},"
                        + "{\"name\":\"B\",\"latitude\":0.0,\"longitude\":10.0,\"timeZone\":\"UTC\"}]"));
    }
}
