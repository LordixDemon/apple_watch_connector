package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Virtual phone counterparts for native Watch companion-app availability checks.
 * Weather/Compass/Shortcuts keep their existing entries; Calendar is the real phone
 * counterpart (`com.apple.mobilecal`) for the Calendar app populated by EventKitSync.
 */
final class WeatherCompanionCatalog {
    static final String DISABLE = "STOP_WEATHER_COMPANION";
    static final String COMMAND = "SYNC_WEATHER_COMPANION";
    static final String CALENDAR_ONLY_COMMAND = "SYNC_CALENDAR_COMPANION";
    static final String PHONE_APP = "com.apple.weather";
    static final String WATCH_APP = "com.apple.weather.watchapp";
    static final String COMPASS_PHONE_APP = "com.apple.compass";
    static final String COMPASS_WATCH_APP = "com.apple.NanoCompass.watchkitapp";
    static final String SHORTCUTS_PHONE_APP = "com.apple.shortcuts";
    static final String SHORTCUTS_WATCH_APP = "com.apple.shortcuts.watch";
    static final String CALENDAR_PHONE_APP = "com.apple.mobilecal";
    static final String CALENDAR_WATCH_APP = "com.apple.NanoCalendar";
    private static final long SEQUENCE = 4;
    private static final List<String> PHONE_APPS = List.of(PHONE_APP, COMPASS_PHONE_APP,
            SHORTCUTS_PHONE_APP, CALENDAR_PHONE_APP);
    private final String database;
    private final List<String> phoneApps;
    private final long sequence;
    private final boolean includesWeatherMaps;
    private long acknowledgedSequence;

    record Result(int type, int responseType, byte[] reply, boolean confirmed) { }

    WeatherCompanionCatalog(UUID pair) {
        this(databaseId("awc-weather-counterpart-v1/", pair), PHONE_APPS, SEQUENCE, true);
    }

    static WeatherCompanionCatalog calendarOnly(UUID pair) {
        return new WeatherCompanionCatalog(
                databaseId("awc-calendar-counterpart-v1/", pair),
                List.of(CALENDAR_PHONE_APP),
                1L,
                false);
    }

    private WeatherCompanionCatalog(
            String database, List<String> phoneApps, long sequence, boolean includesWeatherMaps) {
        this.database = database;
        this.phoneApps = phoneApps;
        this.sequence = sequence;
        this.includesWeatherMaps = includesWeatherMaps;
    }

    private static String databaseId(String prefix, UUID pair) {
        if (pair == null) throw new IllegalArgumentException("Missing catalog owner");
        // Keep the original database identity and the existing apps' sequence numbers.
        return UUID.nameUUIDFromBytes((prefix + pair)
                .getBytes(StandardCharsets.US_ASCII)).toString().toUpperCase(java.util.Locale.ROOT);
    }

    String databaseUuid() {
        return database;
    }

    long sequenceNumber() {
        return sequence;
    }

    boolean includesWeatherMaps() {
        return includesWeatherMaps;
    }

    byte[] announce() {
        return AppleBinaryPropertyList.encode(Map.of("T", 1L, "DBU", database, "DBS", sequence));
    }

    Result receive(byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException("Invalid app sync payload");
        }
        // Watch-originated app-list snapshots (T=31/35) share this conduit and can be
        // larger than phone counterpart requests; they are not phone catalog queries.
        if (payload.length > 64 * 1024) return new Result(0, 0, null, false);
        Object decoded = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(decoded instanceof Map<?, ?> message) || !(message.get("T") instanceof Long type)
                    || type < 1 || type > 255) throw new IllegalArgumentException("Invalid app sync type");
            int responseType = 0;
            Map<String, Object> reply = null;
            if (type == 28) {
                responseType = 29;
                reply = Map.of("T", 29L, "DBU", database, "DBS", sequence, "BL", phoneApps);
            } else if (type == 23) {
                if (!(message.get("BL") instanceof List<?> bundles) || bundles.isEmpty()
                        || bundles.size() > phoneApps.size()
                        || bundles.stream().anyMatch(id -> !(id instanceof String) || !phoneApps.contains(id))) {
                    throw new IllegalArgumentException("Unsupported counterpart app-info request");
                }
                responseType = 24;
                var infoList = new java.util.ArrayList<Map<String, Object>>(bundles.size());
                for (Object id : bundles) {
                    infoList.add(counterpart((String) id));
                }
                reply = Map.of("T", 24L, "DBU", database, "DBS", sequence, "IL", infoList);
            } else if (type == 25) {
                responseType = 26;
                // 21S71 ACXAppEventRecord: R=0 install, B=bundle ID, S=sequence.
                // Incremental additions only; do not remove or rebuild existing counterpart apps.
                var events = new java.util.ArrayList<Map<String, Object>>();
                for (int i = 1; i < phoneApps.size(); i++) {
                    long seq = i + 1L;
                    if (acknowledgedSequence < seq) {
                        events.add(Map.of("R", 0L, "B", phoneApps.get(i), "S", seq));
                    }
                }
                // appconduitd checks DBS (startingSequenceNumber) <= lastSequenceNumber + 1.
                long startingSequence = events.isEmpty() ? sequence + 1 : (Long) events.get(0).get("S");
                reply = Map.of("T", 26L, "DBU", database, "DBS", startingSequence,
                        "AE", events);
            } else if (type == 27) {
                if (!(message.get("DBU") instanceof String peerDatabase)
                        || !(message.get("DBS") instanceof Long ackSequence)) {
                    throw new IllegalArgumentException("Incomplete app-event acknowledgement");
                }
                if (database.equalsIgnoreCase(peerDatabase) && ackSequence >= 0 && ackSequence <= this.sequence)
                    acknowledgedSequence = Math.max(acknowledgedSequence, ackSequence);
            }
            // No Watch install/remove command, system-app list, or Watch event ACK is
            // synthesized. These events describe virtual phone counterparts only.
            return new Result(type.intValue(), responseType,
                    reply == null ? null : AppleBinaryPropertyList.encode(reply), acknowledgedSequence == sequence);
        } finally { IdsMessageProtectionIdentity.wipeValues(decoded); }
    }

    private Map<String, Object> counterpart(String bundle) {
        int index = phoneApps.indexOf(bundle);
        if (index < 0) throw new IllegalArgumentException("Unsupported counterpart bundle");
        boolean weather = PHONE_APP.equals(bundle);
        boolean compass = COMPASS_PHONE_APP.equals(bundle);
        boolean shortcuts = SHORTCUTS_PHONE_APP.equals(bundle);
        return Map.of("CFBundleIdentifier", bundle, "DBUUID", database,
                "sequenceNumber", index + 1L,
                "counterpartIdentifiers", List.of(weather ? WATCH_APP
                        : compass ? COMPASS_WATCH_APP
                        : shortcuts ? SHORTCUTS_WATCH_APP : CALENDAR_WATCH_APP),
                "applicationType", 1L, "isDeletable", false,
                "n", (weather ? "Weather"
                        : compass ? "Compass"
                        : shortcuts ? "Shortcuts" : "Calendar") + " (Android compatibility)");
    }
}
