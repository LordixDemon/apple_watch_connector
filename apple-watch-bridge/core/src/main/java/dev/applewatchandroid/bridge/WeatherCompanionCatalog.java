package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Virtual Weather/Compass/Shortcuts counterparts for native companion-app availability checks. */
final class WeatherCompanionCatalog {
    static final String DISABLE = "STOP_WEATHER_COMPANION";
    static final String COMMAND = "SYNC_WEATHER_COMPANION";
    static final String PHONE_APP = "com.apple.weather";
    static final String WATCH_APP = "com.apple.weather.watchapp";
    static final String COMPASS_PHONE_APP = "com.apple.compass";
    static final String COMPASS_WATCH_APP = "com.apple.NanoCompass.watchkitapp";
    static final String SHORTCUTS_PHONE_APP = "com.apple.shortcuts";
    static final String SHORTCUTS_WATCH_APP = "com.apple.shortcuts.watch";
    private static final long SEQUENCE = 3;
    private static final List<String> PHONE_APPS = List.of(PHONE_APP, COMPASS_PHONE_APP, SHORTCUTS_PHONE_APP);
    private final String database;
    private long acknowledgedSequence;

    record Result(int type, int responseType, byte[] reply, boolean confirmed) { }

    WeatherCompanionCatalog(UUID pair) {
        if (pair == null) throw new IllegalArgumentException("Missing catalog owner");
        // Keep the original database identity and the existing apps' sequence numbers.
        database = UUID.nameUUIDFromBytes(("awc-weather-counterpart-v1/" + pair)
                .getBytes(StandardCharsets.US_ASCII)).toString().toUpperCase(java.util.Locale.ROOT);
    }

    String databaseUuid() {
        return database;
    }

    long sequenceNumber() {
        return SEQUENCE;
    }

    byte[] announce() {
        return AppleBinaryPropertyList.encode(Map.of("T", 1L, "DBU", database, "DBS", SEQUENCE));
    }

    Result receive(byte[] payload) {
        if (payload == null || payload.length > 64 * 1024) {
            throw new IllegalArgumentException("App sync message exceeds limit");
        }
        Object decoded = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(decoded instanceof Map<?, ?> message) || !(message.get("T") instanceof Long type)
                    || type < 1 || type > 255) throw new IllegalArgumentException("Invalid app sync type");
            int responseType = 0;
            Map<String, Object> reply = null;
            if (type == 28) {
                responseType = 29;
                reply = Map.of("T", 29L, "DBU", database, "DBS", SEQUENCE, "BL", PHONE_APPS);
            } else if (type == 23) {
                if (!(message.get("BL") instanceof List<?> bundles) || bundles.isEmpty()
                        || bundles.size() > PHONE_APPS.size()
                        || bundles.stream().anyMatch(id -> !(id instanceof String) || !PHONE_APPS.contains(id))) {
                    throw new IllegalArgumentException("Unsupported counterpart app-info request");
                }
                responseType = 24;
                var infoList = new java.util.ArrayList<Map<String, Object>>(bundles.size());
                for (Object id : bundles) {
                    infoList.add(counterpart((String) id));
                }
                reply = Map.of("T", 24L, "DBU", database, "DBS", SEQUENCE, "IL", infoList);
            } else if (type == 25) {
                responseType = 26;
                // 21S71 ACXAppEventRecord: R=0 install, B=bundle ID, S=sequence.
                // Incremental additions only; do not remove or rebuild existing counterpart apps.
                var events = new java.util.ArrayList<Map<String, Object>>();
                if (acknowledgedSequence < 2) events.add(Map.of("R", 0L, "B", COMPASS_PHONE_APP, "S", 2L));
                if (acknowledgedSequence < 3) events.add(Map.of("R", 0L, "B", SHORTCUTS_PHONE_APP, "S", 3L));
                // appconduitd checks DBS (startingSequenceNumber) <= lastSequenceNumber + 1.
                long startingSequence = events.isEmpty() ? SEQUENCE + 1 : (Long) events.get(0).get("S");
                reply = Map.of("T", 26L, "DBU", database, "DBS", startingSequence,
                        "AE", events);
            } else if (type == 27) {
                if (!(message.get("DBU") instanceof String peerDatabase)
                        || !(message.get("DBS") instanceof Long sequence)) {
                    throw new IllegalArgumentException("Incomplete app-event acknowledgement");
                }
                if (database.equalsIgnoreCase(peerDatabase) && sequence >= 0 && sequence <= SEQUENCE)
                    acknowledgedSequence = Math.max(acknowledgedSequence, sequence);
            }
            // No Watch install/remove command, system-app list, or Watch event ACK is
            // synthesized. These events describe virtual phone counterparts only.
            return new Result(type.intValue(), responseType,
                    reply == null ? null : AppleBinaryPropertyList.encode(reply), acknowledgedSequence == SEQUENCE);
        } finally { IdsMessageProtectionIdentity.wipeValues(decoded); }
    }

    private Map<String, Object> counterpart(String bundle) {
        boolean weather = PHONE_APP.equals(bundle);
        boolean compass = COMPASS_PHONE_APP.equals(bundle);
        return Map.of("CFBundleIdentifier", bundle, "DBUUID", database,
                "sequenceNumber", weather ? 1L : compass ? 2L : 3L,
                "counterpartIdentifiers", List.of(weather ? WATCH_APP : compass ? COMPASS_WATCH_APP : SHORTCUTS_WATCH_APP),
                "applicationType", 1L, "isDeletable", false,
                "n", (weather ? "Weather" : compass ? "Compass" : "Shortcuts") + " (Android compatibility)");
    }
}
