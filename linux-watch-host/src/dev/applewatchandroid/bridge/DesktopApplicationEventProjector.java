package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Projects {@code BRIDGE_APPLICATION_V1:} envelopes into bounded desktop wire
 * events without leaking raw application payloads to stdout or the disk journal.
 */
final class DesktopApplicationEventProjector {
    private static final int MAX_ENCODED_LENGTH = ((BridgeApplicationEventCodec.MAX_FRAME + 2) / 3) * 4;
    static final String ABOUT_PREFIX = "DESKTOP_ABOUT_V1:";
    static final String WATCH_SETTINGS_PREFIX = "DESKTOP_WATCH_SETTINGS_V1:";
    static final String BULLETIN_ACTION_PREFIX = "DESKTOP_BULLETIN_ACTION_V1:";
    static final String BULLETIN_SETTINGS_PREFIX = "DESKTOP_BULLETIN_SETTINGS_V1:";
    static final String NOTIFICATION_DIAGNOSTICS_PREFIX = "DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:";

    private final WatchSettingsObservation watchSettings = new WatchSettingsObservation();
    private final NotificationDeliveryDiagnostics notificationDiagnostics =
            new NotificationDeliveryDiagnostics();
    private long lastLightsObservedMs;
    private Boolean lastLightsPlayed;

    record Result(List<String> wireLines, String logSummary) {}

    synchronized void reset() {
        watchSettings.clear();
        notificationDiagnostics.clear();
        lastLightsObservedMs = 0L;
        lastLightsPlayed = null;
    }

    synchronized List<NotificationDeliveryDiagnostics.Entry> notificationDiagnosticsSnapshot() {
        return notificationDiagnostics.snapshot();
    }

    synchronized long lastLightsObservedMs() {
        return lastLightsObservedMs;
    }

    synchronized Boolean lastLightsPlayed() {
        return lastLightsPlayed;
    }

    synchronized Result project(String encodedBase64, long nowMillis) {
        if (encodedBase64 == null || encodedBase64.isEmpty() || encodedBase64.length() > MAX_ENCODED_LENGTH) {
            return new Result(List.of(), "DESKTOP APP EVENT rejected; payload logged=false.");
        }
        byte[] frame = null;
        byte[] payload = null;
        try {
            frame = BridgeBase64.decode(encodedBase64, BridgeBase64.NO_WRAP);
            try (BridgeApplicationEventCodec.Event event = BridgeApplicationEventCodec.decode(frame)) {
                payload = event.payload();
                if (NanoSystemSettingsDiagnostics.TOPIC.equals(event.topic)
                        && event.protobufType == NanoSystemSettingsDiagnostics.ABOUT_RESPONSE
                        && event.response) {
                    NanoSystemSettingsDiagnostics.About about = NanoSystemSettingsDiagnostics.decodeAbout(payload);
                    Long capacity = about.batteryCapacity();
                    Integer batteryLevel = capacity != null && capacity >= 0 && capacity <= 100
                            ? capacity.intValue()
                            : null;
                    boolean chargingObserved = about.charging() != null;
                    String json = "{"
                            + "\"observedAt\":" + nowMillis
                            + ",\"batteryLevel\":" + batteryLevel
                            + ",\"isCharging\":" + about.charging()
                            + ",\"chargingObserved\":" + chargingObserved
                            + ",\"availableStorageBytes\":" + about.availableStorageBytes()
                            + ",\"numberOfApps\":" + about.apps()
                            + ",\"numberOfSongs\":" + about.songs()
                            + ",\"numberOfPhotos\":" + about.photos()
                            + ",\"purgeableSpaceBytes\":" + about.purgeableBytes()
                            + ",\"userDeletableSpaceBytes\":" + about.userDeletableBytes()
                            + "}";
                    return new Result(
                            List.of(ABOUT_PREFIX + json),
                            "DESKTOP ABOUT RX: battery=" + batteryLevel
                                    + " charging=" + about.charging()
                                    + "; storage/counts logged=false.");
                }
                if (PairedSyncCodec.isService(event.topic)
                        && event.protobufType == 0
                        && !event.response) {
                    boolean changed = watchSettings.observe(
                            WatchSettingsCodec.decodeObserved(payload, nowMillis), nowMillis);
                    Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> snapshot = watchSettings.snapshot();
                    String summary = "DESKTOP WATCH SETTINGS RX: count=" + snapshot.size()
                            + "; values logged=false.";
                    if (!changed) {
                        return new Result(List.of(), summary);
                    }
                    StringBuilder json = new StringBuilder("{");
                    boolean first = true;
                    for (var entry : snapshot.entrySet()) {
                        if (!first) json.append(',');
                        first = false;
                        json.append('"').append(entry.getKey().name()).append("\":{")
                                .append("\"value\":");
                        appendWatchSettingJsonValue(json, entry.getKey(), entry.getValue().value());
                        json.append(",\"observedAt\":").append(entry.getValue().observedAt())
                                .append('}');
                    }
                    json.append('}');
                    return new Result(List.of(WATCH_SETTINGS_PREFIX + json), summary);
                }
                if (IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE.equals(event.topic)) {
                    BulletinActionDecoder.Action action =
                            BulletinActionDecoder.decode(event.protobufType, event.response, payload);
                    if (action != null) {
                        return projectBulletinAction(action, nowMillis);
                    }
                }
                if (IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE.equals(event.topic)) {
                    BulletinSettingsDecoder.SettingEvent setting =
                            BulletinSettingsDecoder.decode(event.protobufType, event.response, payload);
                    if (setting != null) {
                        return projectBulletinSettings(setting, nowMillis);
                    }
                }
                return new Result(
                        List.of(),
                        "DESKTOP APP EVENT RX: topic=" + event.topic
                                + " type=" + event.protobufType
                                + "; payload logged=false.");
            }
        } catch (IllegalArgumentException invalid) {
            return new Result(List.of(), "DESKTOP APP EVENT rejected; payload logged=false.");
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
        }
    }

    private Result projectBulletinAction(BulletinActionDecoder.Action action, long nowMillis) {
        long timestampMs = Math.max(0L, nowMillis);
        boolean recordedDiagnostic = true;
        switch (action.kind()) {
            case DISMISS -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.DISMISSED_FROM_WATCH, "watch_dismiss");
            case REPLY -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.REPLIED_FROM_WATCH, "watch_reply");
            case ACTION -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.ACTION_FROM_WATCH, "watch_action");
            case ACKNOWLEDGE -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.ACTION_FROM_WATCH, "watch_acknowledge");
            case SNOOZE -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.SNOOZED_FROM_WATCH, "watch_snooze");
            case REMOVE_BULLETIN -> notificationDiagnostics.record(
                    timestampMs, action.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.DISMISSED_FROM_WATCH, "watch_remove");
            case LIGHTS_OBSERVED -> {
                if (action.played() != null) {
                    lastLightsObservedMs = timestampMs;
                    lastLightsPlayed = action.played();
                    notificationDiagnostics.record(
                            timestampMs, action.sectionId(),
                            action.played()
                                    ? NotificationDeliveryDiagnostics.EventKind.LIGHTS_PLAYED
                                    : NotificationDeliveryDiagnostics.EventKind.LIGHTS_SUPPRESSED,
                            action.played() ? "lights_played" : "lights_suppressed");
                } else {
                    recordedDiagnostic = false;
                }
            }
        }

        String safeSection = NotificationDeliveryDiagnostics.sanitizeSectionId(action.sectionId());
        StringBuilder actionJson = new StringBuilder("{");
        actionJson.append("\"kind\":");
        appendJsonString(actionJson, action.kind().name());
        actionJson.append(",\"sectionId\":");
        appendJsonString(actionJson, safeSection);
        if (action.kind() == BulletinActionDecoder.Kind.REPLY) {
            // Never include typed reply text in desktop wire events, diagnostics, or logs.
            actionJson.append(",\"hasReplyText\":true");
        }
        if (action.played() != null) {
            actionJson.append(",\"didPlay\":").append(action.played());
        }
        actionJson.append(",\"timestampMs\":").append(timestampMs).append('}');

        List<String> wireLines = new ArrayList<>(recordedDiagnostic ? 2 : 1);
        wireLines.add(BULLETIN_ACTION_PREFIX + actionJson);
        if (recordedDiagnostic) {
            wireLines.add(NOTIFICATION_DIAGNOSTICS_PREFIX + encodeDiagnosticsJson());
        }
        String summary = "DESKTOP BULLETIN ACTION RX: kind=" + action.kind().name()
                + " section=" + safeSection
                + (action.played() != null ? " didPlay=" + action.played() : "")
                + "; content/identifiers logged=false.";
        return new Result(List.copyOf(wireLines), summary);
    }

    private Result projectBulletinSettings(BulletinSettingsDecoder.SettingEvent setting, long nowMillis) {
        long timestampMs = Math.max(0L, nowMillis);
        String safeSection = NotificationDeliveryDiagnostics.sanitizeSectionId(setting.sectionId());
        StringBuilder json = new StringBuilder("{");
        json.append("\"kind\":");
        appendJsonString(json, setting.kind().name());
        if (setting.sectionId() != null) {
            json.append(",\"sectionId\":");
            appendJsonString(json, safeSection);
        }
        switch (setting.kind()) {
            case SET_ALERT_LEVEL -> {
                json.append(",\"alertLevel\":").append(setting.value());
                json.append(",\"mirror\":").append(Boolean.TRUE.equals(setting.mirror()));
            }
            case SET_GROUPING -> json.append(",\"grouping\":").append(setting.value());
            case SET_SOUND -> json.append(",\"sound\":").append(setting.value());
            case SET_CRITICAL_ALERT -> json.append(",\"criticalAlert\":").append(setting.value());
            case SET_SECTION_INFO -> {
                if (setting.sectionInfo() != null) {
                    json.append(",\"allowsNotifications\":").append(setting.sectionInfo().allowsNotifications());
                    if (setting.sectionInfo().groupingSetting() != null) {
                        json.append(",\"grouping\":").append(setting.sectionInfo().groupingSetting());
                    }
                }
            }
            case SET_SECTION_INFO_RESPONSE, REMOVE_SECTION -> { }
        }
        json.append(",\"timestampMs\":").append(timestampMs).append('}');

        String summary = "DESKTOP BULLETIN SETTINGS RX: kind=" + setting.kind().name()
                + " section=" + safeSection
                + "; content/identifiers logged=false.";
        return new Result(List.of(BULLETIN_SETTINGS_PREFIX + json), summary);
    }

    private String encodeDiagnosticsJson() {
        List<NotificationDeliveryDiagnostics.Entry> entries = notificationDiagnostics.snapshot();
        StringBuilder json = new StringBuilder("{");
        json.append("\"lastLightsObservedMs\":").append(lastLightsObservedMs);
        json.append(",\"lastLightsPlayed\":").append(lastLightsPlayed);
        json.append(",\"entries\":[");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) json.append(',');
            NotificationDeliveryDiagnostics.Entry entry = entries.get(i);
            json.append("{\"timestampMs\":").append(entry.timestampMs())
                    .append(",\"sectionId\":");
            appendJsonString(json, entry.sectionId());
            json.append(",\"kind\":");
            appendJsonString(json, entry.kind().name());
            json.append(",\"detailCode\":");
            appendJsonString(json, entry.detailCode());
            json.append('}');
        }
        json.append("]}");
        return json.toString();
    }

    private static void appendWatchSettingJsonValue(
            StringBuilder out, WatchSettingsCodec.Setting setting, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "true" : "false");
        } else if (value instanceof Long number) {
            out.append(number.longValue());
        } else if (value instanceof Double real) {
            if (!Double.isFinite(real)) {
                out.append("null");
            } else if (setting.valueType() == WatchSettingsCodec.ValueType.FLOAT) {
                float f = real.floatValue();
                out.append(Float.isFinite(f) ? Float.toString(f) : "null");
            } else {
                out.append(Double.toString(real));
            }
        } else if (value instanceof String text) {
            appendJsonString(out, text);
        } else {
            out.append("null");
        }
    }

    // Catalog descriptors are validated by ClockFaceObservationCodec. Keep
    // opaque intent strings intact and never include the native face archives.
    private static void appendCatalogValue(StringBuilder out, Object value, int depth) {
        if (depth > 32 || out.length() > NativeComplicationCatalog.MAX_BYTES)
            throw new IllegalArgumentException("Complication catalog exceeds bounds");
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean comma = false;
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException();
                if (comma) out.append(',');
                appendJsonString(out, key);
                out.append(':');
                appendCatalogValue(out, entry.getValue(), depth + 1);
                comma = true;
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) out.append(',');
                appendCatalogValue(out, list.get(i), depth + 1);
            }
            out.append(']');
        } else if (value instanceof String text) {
            appendJsonString(out, text);
        } else if (value instanceof Boolean || value instanceof Number n && Double.isFinite(n.doubleValue())) {
            out.append(value);
        } else if (value == null) {
            out.append("null");
        } else {
            throw new IllegalArgumentException("Unsupported complication metadata");
        }
    }

    static String faceList(ClockFaceObservationCodec.Observation faces) {
        return faceList(faces, true);
    }

    static String faceList(ClockFaceObservationCodec.Observation faces, boolean includeCatalog) {
        StringBuilder out = new StringBuilder("DESKTOP_FACES_V1:{\"pair\":\"");
        out.append(faces.pair()).append("\",\"epoch\":\"").append(faces.epoch())
           .append("\",\"time\":").append(faces.observedAt())
           .append(",\"complete\":").append(faces.complete())
           .append(",\"orderKnown\":").append(faces.orderKnown())
           .append(",\"selectionKnown\":").append(faces.selectionKnown())
           .append(",\"active\":");
        appendJsonString(out, faces.selected());
        out.append(",\"order\":[");
        for (int i = 0; i < faces.ordered().size(); i++) {
            if (i > 0) out.append(',');
            appendJsonString(out, faces.ordered().get(i));
        }
        out.append(']');
        if (includeCatalog) {
            StringBuilder catalog = new StringBuilder();
            try {
                appendCatalogValue(catalog, faces.complicationCatalog(), 0);
                String json = catalog.toString();
                if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= NativeComplicationCatalog.MAX_BYTES) {
                    out.append(",\"catalog\":");
                    appendJsonString(out, json);
                    out.append(",\"catalogComplete\":").append(faces.complicationCatalogComplete());
                }
            } catch (IllegalArgumentException ignored) {
                // A missing catalog must not hide installed faces.
            }
        }
        out.append(",\"rows\":[");
        for (int i = 0; i < faces.faces().size(); i++) {
            var face = faces.faces().get(i);
            if (i > 0) out.append(',');
            out.append("{\"id\":");
            appendJsonString(out, face.id());
            out.append(",\"bundle\":");
            appendJsonString(out, face.bundle());
            out.append(",\"configurationBytes\":").append(face.configurationBytes());
            if (face.configuration() != null) {
                out.append(",\"configuration\":");
                appendJsonString(out, face.configuration());
            }
            out.append('}');
        }
        return out.append("]}").toString();
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\u2028' -> out.append("\\u2028");
                case '\u2029' -> out.append("\\u2029");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
