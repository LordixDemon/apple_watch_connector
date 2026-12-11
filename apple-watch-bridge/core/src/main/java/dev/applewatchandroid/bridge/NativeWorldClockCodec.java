package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.List;

/** Watch 21S71 WorldClockPreferences using its native legacy-city database resolver. */
final class NativeWorldClockCodec {
    static final String COMMAND = "WORLD_CLOCK_SYNC_V1:";
    static final String DOMAIN = "com.apple.mobiletimer";
    static final int MAX_BYTES = 48 * 1024, MAX_CITIES = 50;

    record City(String name, String timeZone, String countryCode, String countryName) {}

    static String command(List<City> cities) {
        byte[] bytes = encodeCities(cities);
        try {
            return COMMAND + java.util.Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static byte[] commandPayload(String command, long now) {
        if (command == null
                || !command.startsWith(COMMAND)
                || command.length() > COMMAND.length() + (MAX_BYTES + 2) / 3 * 4
                || now < 978307200000L) throw invalid();
        byte[] bytes = java.util.Base64.getDecoder().decode(command.substring(COMMAND.length()));
        Object decoded = null;
        try {
            if (bytes.length > MAX_BYTES) throw invalid();
            decoded = AppleBinaryPropertyList.decode(bytes);
            if (!(decoded instanceof List<?> cities)
                    || cities.isEmpty()
                    || cities.size() > MAX_CITIES) throw invalid();
            for (Object entry : cities) {
                if (!(entry instanceof List<?> city)
                        || city.size() != 10
                        || !Double.valueOf(0).equals(city.get(0))
                        || !Double.valueOf(0).equals(city.get(1))
                        || !Long.valueOf(0).equals(city.get(2))
                        || !"en_US".equals(city.get(4))) throw invalid();
                String name = string(city.get(5)), country = string(city.get(6));
                validate(new City(name, string(city.get(3)), "", country));
                if (!name.equals(city.get(7))
                        || !country.equals(city.get(8))
                        || !(name + ":" + country).equals(city.get(9))) throw invalid();
            }
            double timestamp = now / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
            byte[] date =
                    AppleBinaryPropertyList.encode(
                            new AppleBinaryPropertyList.CocoaDate(timestamp));
            byte[] initialized = AppleBinaryPropertyList.encode(true);
            var keys =
                    List.of(
                            new PairedSyncCodec.UserDefaultsKey("cities", bytes, true, timestamp),
                            new PairedSyncCodec.UserDefaultsKey(
                                    "citiesLastModified", date, true, timestamp),
                            new PairedSyncCodec.UserDefaultsKey(
                                    "DefaultCityAdded", initialized, true, timestamp));
            var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, DOMAIN, keys, false);
            try {
                return PairedSyncCodec.encode(message);
            } finally {
                Arrays.fill(date, (byte) 0);
                Arrays.fill(initialized, (byte) 0);
                message.destroy();
                keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static byte[] encodeCities(List<City> cities) {
        if (cities == null || cities.isEmpty() || cities.size() > MAX_CITIES) throw invalid();
        var values = new java.util.ArrayList<List<Object>>();
        for (City city : cities) {
            validate(city);
            // CPCity fields: coordinates, numeric ID, zone, locale, localized names,
            // unlocalized names, classic identifier. Zero coordinate/ID placeholders are
            // replaced when ALCityManager resolves name/country to its own database city.
            values.add(
                    List.of(
                            0.0,
                            0.0,
                            0L,
                            city.timeZone(),
                            "en_US",
                            city.name(),
                            city.countryName(),
                            city.name(),
                            city.countryName(),
                            city.name() + ":" + city.countryName()));
        }
        byte[] bytes = AppleBinaryPropertyList.encode(values);
        if (bytes.length > MAX_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            throw invalid();
        }
        return bytes;
    }

    private static void validate(City city) {
        if (city == null
                || string(city.name()).isBlank()
                || string(city.timeZone()).isBlank()
                || !string(city.countryCode()).matches("[A-Z]{2}|")) throw invalid();
        string(city.countryName());
        try {
            java.time.ZoneId.of(city.timeZone());
        } catch (java.time.DateTimeException invalidZone) {
            throw invalid();
        }
    }

    static boolean isPairedPreference(String domain, String key) {
        return DOMAIN.equals(domain)
                && java.util.Set.of("cities", "citiesLastModified", "DefaultCityAdded")
                        .contains(key);
    }

    private static String string(Object value) {
        if (!(value instanceof String text)
                || text.length() > 256
                || text.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return text;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Android world-clock list");
    }
}
