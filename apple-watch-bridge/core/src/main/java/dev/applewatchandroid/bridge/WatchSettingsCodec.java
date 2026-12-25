package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exact watchOS 23S303 NanoPreferencesSync Tier 1 settings codec.
 *
 * <p>Covers only binary-verified preference keys across allowed domains; no setup,
 * radio/airplane, SEP passcode, or backup-only audio/mediaexperience writes.</p>
 */
final class WatchSettingsCodec {
    static final String COMMAND_PREFIX = "SET_WATCH_SETTING:";
    static final double APPLE_EPOCH_UNIX_SECONDS = 978307200.0;

    private static final String KEY_FORCE_12_HOUR_TIME = "AppleICUForce12HourTime";
    private static final String KEY_MEASUREMENT_UNITS = "AppleMeasurementUnits";
    private static final String KEY_METRIC_UNITS = "AppleMetricUnits";
    private static final String UNITS_CENTIMETERS = "Centimeters";
    private static final String UNITS_INCHES = "Inches";
    private static final String SYSTEM_METRIC = "Metric";
    private static final String SYSTEM_US = "US";
    private static final String SYSTEM_UK = "UK";

    private static final Pattern STRICT_INTEGER = Pattern.compile("^(?:0|-?[1-9][0-9]*)$");
    private static final Pattern STRICT_DECIMAL = Pattern.compile(
            "^-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?$");

    public enum ValueType {
        BOOLEAN,
        INTEGER,
        FLOAT,
        DOUBLE,
        STRING
    }

    enum Setting {
        // Existing 7 settings (names and wire semantics preserved identically).
        RIGHT_WRIST("com.apple.nano", "wornOnRightArm", true),
        INVERT_SCREEN("com.apple.nano", "invertUI", true),
        TIME_24_HOUR(".GlobalPreferences", "AppleICUForce24HourTime", false),
        NOTIFICATION_INDICATOR("com.apple.NanoTimeKit", "notificationsIndicatorEnabled", true),
        NOTIFICATION_SHOW_PREVIEWS("com.apple.Carousel", "NotificationShowPreviews", true),
        NOTIFICATION_PRIVACY("com.apple.Carousel", "NotificationPrivacy", true),
        COVER_TO_MUTE("com.apple.Carousel", "CSLCoverToMute", true),

        // Display & Brightness (8)
        BRIGHTNESS_LEVEL("com.apple.nanosystemsettings", "brightness-curve", true, 0L, 1L, 2L),
        ALWAYS_ON_DISPLAY("com.apple.system.prefs", "AOTEnabled", true),
        ALWAYS_ON_HIDE_COMPLICATIONS("com.apple.system.prefs", "AOTPrivacyEnabled", true),
        WAKE_ON_WRIST_RAISE("com.apple.Carousel", "kDisallowWakeGestureSetting", true, true),
        WAKE_ON_CROWN_UP("com.apple.Carousel", "enableRotateToWake", true),
        WAKE_DURATION("com.apple.system.prefs", "AutoScreenOffSeconds", true, 15L, 70L),
        TEXT_SIZE("com.apple.UIKit", "UIPreferredContentSizeCategoryName", true,
                "UICTContentSizeCategoryXS",
                "UICTContentSizeCategoryS",
                "UICTContentSizeCategoryL",
                "UICTContentSizeCategoryXL",
                "UICTContentSizeCategoryXXL",
                "UICTContentSizeCategoryXXXL",
                "UICTContentSizeCategoryAccessibilityM",
                "UICTContentSizeCategoryAccessibilityL",
                "UICTContentSizeCategoryAccessibilityXL"),
        BOLD_TEXT("com.apple.Accessibility", "EnhancedTextLegibilityEnabled", true),

        // App View (2)
        APP_VIEW_MODE("com.apple.Carousel", "LauncherViewMode", true, 1L, 2L),
        APP_SWITCHER_MODE("com.apple.Carousel", "AppSwitcherMode", true, 0L, 1L),

        // General & Units (11)
        RETURN_TO_CLOCK("com.apple.nano", "OnWakeTimeoutSeconds", true, -1L, 5L, 120L, 3600L),
        AUTO_LAUNCH_AUDIO_APPS("com.apple.Carousel", "mediaAutoLaunch", true),
        AUTO_LAUNCH_PHONE("com.apple.Carousel", "phoneAutoLaunch", true),
        NIGHTSTAND_MODE("com.apple.Carousel", "CSLDisableNightstand", true, true),
        ENABLE_SCREENSHOTS("com.apple.Carousel", "CSLScreenshotEnabled", true),
        BACKGROUND_APP_REFRESH("com.apple.Carousel", "DisableBackgroundAppUpdates", true, true),
        HANDOFF_ENABLED("com.apple.nanosystemsettings", "continuity-enabled", true),
        MIRROR_DND("com.apple.nano", "mirrorDNDState", true),
        WORKOUT_DND("com.apple.nano", "workoutDND", true),
        TEMPERATURE_UNIT(".GlobalPreferences", "AppleTemperatureUnit", false, "Celsius", "Fahrenheit"),
        MEASUREMENT_SYSTEM(".GlobalPreferences", KEY_MEASUREMENT_UNITS, false,
                SYSTEM_METRIC, SYSTEM_US, SYSTEM_UK),

        // Clock, Speak Time, Chimes & Taptic Time (9)
        TAP_TO_SPEAK_TIME("com.apple.Accessibility", "TapToSpeakTimeEnabled", true),
        TAP_TO_SPEAK_TIME_AVAILABILITY("com.apple.Accessibility", "TapToSpeakTimeAvailability", true, 1L, 2L),
        SPEAK_TIME_CHARACTER_VOICE("com.apple.Accessibility.CharacterVoice", "TapToSpeak", true),
        CHIMES_ENABLED("com.apple.Accessibility", "VoiceOverTapticChimesEnabled", true),
        CHIMES_SCHEDULE("com.apple.Accessibility", "VoiceOverTapticChimesFrequencyEncoding", true, 1L, 2L, 3L),
        CHIMES_SOUND("com.apple.Accessibility", "VoiceOverTapticChimesSoundType", true, 1L, 2L),
        TAPTIC_TIME_ENABLED("com.apple.Accessibility", "VoiceOverTapticTimeMode", true),
        TAPTIC_TIME_STYLE("com.apple.Accessibility", "VoiceOverTapticTimeEncoding", true, 1L, 2L, 3L),
        TAPTIC_TIME_SPEED("com.apple.Accessibility", "VoiceOverTapticTimeSpeed",
                ValueType.FLOAT, true, 0.5, 2.0),

        // Sounds & Haptics — NPS verified (2)
        CROWN_HAPTICS("com.apple.Carousel", "CSLDisableDetents", true, true),
        PROMINENT_HAPTIC("com.apple.ToneLibrary", "watch-prefers-salient-notification", true),

        // Gestures & Accessibility (19)
        ALL_HAND_GESTURES("com.apple.WatchGestures.prefs", "allGesturesToggleEnabledState", true, 0L, 1L),
        DOUBLE_TAP_ENABLED("com.apple.WatchGestures.prefs", "gestureMode", true, 0L, 1L),
        DOUBLE_TAP_PLAYBACK_ACTION("com.apple.WatchGestures.prefs", "NowPlayingPrimaryAction", true, 0L, 1L),
        DOUBLE_TAP_SMART_STACK_ACTION("com.apple.WatchGestures.prefs", "smartStackPrimaryAction_v1", true, 1L, 2L),
        IGNORE_GESTURES_VISION_PRO("com.apple.WatchGestures.prefs", "ignoreGesturesWhileVisionProDonned", true),
        WRIST_FLICK_ENABLED("com.apple.WatchGestures.prefs", "flickGestureState", true, 0L, 1L),
        ASSISTIVE_TOUCH("com.apple.Accessibility", "WatchControlEnabled", true),
        QUICK_ACTIONS("com.apple.Accessibility", "WatchQuickActionsState", true, 0L, 1L, 2L),
        REDUCE_MOTION("com.apple.Accessibility", "ReduceMotionEnabled", true),
        AUTOPLAY_MESSAGE_EFFECTS("com.apple.Accessibility", "ReduceMotionAutoplayMessagesEffectsEnabled", true),
        REDUCE_TRANSPARENCY("com.apple.Accessibility", "EnhancedBackgroundContrastEnabled", true),
        INCREASE_CONTRAST("com.apple.Accessibility", "DarkenSystemColors", true),
        ON_OFF_LABELS("com.apple.Accessibility", "IncreaseButtonLegibilityEnabled", true),
        BUTTON_SHAPES("com.apple.Accessibility", "ButtonShapesEnabled", true),
        GRAYSCALE_DISPLAY("com.apple.Accessibility", "GrayscaleDisplay", true),
        MONO_AUDIO("com.apple.Accessibility", "MonoAudioEnabled", true),
        AUDIO_BALANCE("com.apple.Accessibility", "MasterStereoBalance", ValueType.FLOAT, true, 0.0, 1.0),
        ZOOM_ENABLED("com.apple.Accessibility", "ZoomTouchEnabled", true),
        MINIMUM_BRIGHTNESS("com.apple.Accessibility", "IncreaseBrightnessFloorEnabled", true),

        // Privacy & Health Sensors (14)
        HEART_RATE_SENSOR("com.apple.nanolifestyle.privacy", "EnableHeartRate", true),
        FITNESS_TRACKING("com.apple.nanolifestyle.privacy", "EnableFitnessTracking", true),
        RESPIRATORY_RATE("com.apple.nanolifestyle.privacy", "EnableRespiratoryRate", true),
        TIME_IN_DAYLIGHT("com.apple.nanolifestyle.privacy", "EnableDaylightTime", true),
        HIGH_HR_ALERT_ENABLED("com.apple.HeartRate.notifications", "EnableStationaryDiscordanceDetection", true),
        HIGH_HR_ALERT_BPM("com.apple.HeartRate.notifications", "StationaryDiscordanceMinimumBPM",
                true, 100L, 110L, 120L, 130L, 140L, 150L),
        LOW_HR_ALERT_ENABLED("com.apple.HeartRate.notifications", "EnableBradycardiaDetection", true),
        LOW_HR_ALERT_BPM("com.apple.HeartRate.notifications", "BradycardiaThresholdBPM",
                true, 40L, 45L, 50L),
        IRREGULAR_RHYTHM_NOTIFICATIONS("com.apple.HeartRate.notifications", "EnableAtrialFibrillationDetection", true),
        CARDIO_FITNESS_NOTIFICATIONS("com.apple.HeartRate.notifications", "EnableCardioFitnessNotifications", true),
        BLOOD_OXYGEN_ENABLED("com.apple.private.health.respiratory", "OxygenSaturationDisabled", true, true),
        BLOOD_OXYGEN_IN_SLEEP("com.apple.private.health.respiratory", "BackgroundMeasurementsDuringSleepMode", true),
        BLOOD_OXYGEN_IN_THEATER("com.apple.private.health.respiratory", "BackgroundMeasurementsDuringTheaterMode", true),
        SHOW_COMPLICATIONS_WHEN_LOCKED("com.apple.chronod", "showComplicationDataWhenPasscodeLocked", true);

        final String domain;
        final String key;
        final boolean twoWay;
        final ValueType valueType;
        final boolean negated;
        final Set<Long> allowedIntegers;
        final Set<String> allowedStrings;
        final double minValue;
        final double maxValue;

        Setting(String domain, String key, boolean twoWay) {
            this(domain, key, twoWay, false);
        }

        Setting(String domain, String key, boolean twoWay, boolean negated) {
            this.domain = domain;
            this.key = key;
            this.twoWay = twoWay;
            this.valueType = ValueType.BOOLEAN;
            this.negated = negated;
            this.allowedIntegers = Set.of();
            this.allowedStrings = Set.of();
            this.minValue = Double.NaN;
            this.maxValue = Double.NaN;
        }

        Setting(String domain, String key, boolean twoWay, long... allowedIntegers) {
            this.domain = domain;
            this.key = key;
            this.twoWay = twoWay;
            this.valueType = ValueType.INTEGER;
            this.negated = false;
            Set<Long> set = new LinkedHashSet<>(allowedIntegers.length);
            for (long v : allowedIntegers) set.add(v);
            this.allowedIntegers = Collections.unmodifiableSet(set);
            this.allowedStrings = Set.of();
            this.minValue = Double.NaN;
            this.maxValue = Double.NaN;
        }

        Setting(String domain, String key, boolean twoWay, String... allowedStrings) {
            this.domain = domain;
            this.key = key;
            this.twoWay = twoWay;
            this.valueType = ValueType.STRING;
            this.negated = false;
            this.allowedIntegers = Set.of();
            Set<String> set = new LinkedHashSet<>(allowedStrings.length);
            Collections.addAll(set, allowedStrings);
            this.allowedStrings = Collections.unmodifiableSet(set);
            this.minValue = Double.NaN;
            this.maxValue = Double.NaN;
        }

        Setting(String domain, String key, ValueType valueType, boolean twoWay, double minValue, double maxValue) {
            if (valueType != ValueType.FLOAT && valueType != ValueType.DOUBLE) {
                throw new IllegalArgumentException("Range constructor requires FLOAT or DOUBLE");
            }
            this.domain = domain;
            this.key = key;
            this.twoWay = twoWay;
            this.valueType = valueType;
            this.negated = false;
            this.allowedIntegers = Set.of();
            this.allowedStrings = Set.of();
            this.minValue = minValue;
            this.maxValue = maxValue;
        }

        ValueType valueType() {
            return valueType;
        }

        boolean negated() {
            return negated;
        }

        /** Validates and canonicalizes a runtime value to Boolean, Long, Double, or String. */
        Object validateValue(Object raw) {
            if (raw == null) {
                throw new IllegalArgumentException("Watch setting value is null");
            }
            switch (valueType) {
                case BOOLEAN -> {
                    if (!(raw instanceof Boolean b)) {
                        throw new IllegalArgumentException("Expected boolean for " + name());
                    }
                    return b;
                }
                case INTEGER -> {
                    if (!(raw instanceof Byte || raw instanceof Short
                            || raw instanceof Integer || raw instanceof Long)) {
                        throw new IllegalArgumentException("Expected integer for " + name());
                    }
                    long v = ((Number) raw).longValue();
                    if (!allowedIntegers.isEmpty() && !allowedIntegers.contains(v)) {
                        throw new IllegalArgumentException("Disallowed integer for " + name());
                    }
                    return Long.valueOf(v);
                }
                case FLOAT, DOUBLE -> {
                    if (!(raw instanceof Float || raw instanceof Double
                            || raw instanceof Byte || raw instanceof Short
                            || raw instanceof Integer || raw instanceof Long)) {
                        throw new IllegalArgumentException("Expected real number for " + name());
                    }
                    double d = ((Number) raw).doubleValue();
                    if (!Double.isFinite(d)) {
                        throw new IllegalArgumentException("Non-finite number for " + name());
                    }
                    if (d == 0.0) {
                        d = 0.0; // Canonicalize -0.0 to +0.0.
                    }
                    if (!Double.isNaN(minValue) && d < minValue) {
                        throw new IllegalArgumentException("Value below minimum for " + name());
                    }
                    if (!Double.isNaN(maxValue) && d > maxValue) {
                        throw new IllegalArgumentException("Value above maximum for " + name());
                    }
                    if (valueType == ValueType.FLOAT) {
                        float f = (float) d;
                        if (!Float.isFinite(f)) {
                            throw new IllegalArgumentException("Non-finite float for " + name());
                        }
                        if (f == 0.0f) {
                            f = 0.0f;
                        }
                        return Double.valueOf(f);
                    }
                    return Double.valueOf(d);
                }
                case STRING -> {
                    if (!(raw instanceof String s) || s.isEmpty()) {
                        throw new IllegalArgumentException("Expected non-empty string for " + name());
                    }
                    if (!allowedStrings.isEmpty() && !allowedStrings.contains(s)) {
                        throw new IllegalArgumentException("Disallowed string for " + name());
                    }
                    return s;
                }
            }
            throw new IllegalStateException("Unhandled ValueType: " + valueType);
        }

        /** Strictly parses a wire command token according to this setting's ValueType. */
        Object parseValue(String text) {
            if (text == null || text.isEmpty()) {
                throw new IllegalArgumentException("Empty Watch setting value");
            }
            switch (valueType) {
                case BOOLEAN -> {
                    if ("true".equals(text)) return Boolean.TRUE;
                    if ("false".equals(text)) return Boolean.FALSE;
                    throw new IllegalArgumentException("Invalid boolean Watch setting value");
                }
                case INTEGER -> {
                    if (!STRICT_INTEGER.matcher(text).matches()) {
                        throw new IllegalArgumentException("Invalid integer Watch setting value");
                    }
                    try {
                        return validateValue(Long.parseLong(text));
                    } catch (NumberFormatException overflow) {
                        throw new IllegalArgumentException("Invalid integer Watch setting value", overflow);
                    }
                }
                case FLOAT, DOUBLE -> {
                    if (!STRICT_DECIMAL.matcher(text).matches()) {
                        throw new IllegalArgumentException("Invalid real Watch setting value");
                    }
                    try {
                        return validateValue(Double.parseDouble(text));
                    } catch (NumberFormatException invalid) {
                        throw new IllegalArgumentException("Invalid real Watch setting value", invalid);
                    }
                }
                case STRING -> {
                    return validateValue(text);
                }
            }
            throw new IllegalStateException("Unhandled ValueType: " + valueType);
        }

        /** Formats a validated setting value into its wire command token. */
        String formatWireValue(Object raw) {
            Object canonical = validateValue(raw);
            return switch (valueType) {
                case BOOLEAN -> ((Boolean) canonical).toString();
                case INTEGER -> Long.toString((Long) canonical);
                case FLOAT -> Float.toString(((Double) canonical).floatValue());
                case DOUBLE -> Double.toString((Double) canonical);
                case STRING -> (String) canonical;
            };
        }
    }

    private static final Map<String, Setting> BY_DOMAIN_AND_KEY;

    static {
        Map<String, Setting> lookup = new HashMap<>(Setting.values().length * 2);
        for (Setting setting : Setting.values()) {
            String composite = lookupKey(setting.domain, setting.key);
            if (lookup.put(composite, setting) != null) {
                throw new IllegalStateException("Duplicate Watch setting mapping: " + setting.name());
            }
        }
        BY_DOMAIN_AND_KEY = Collections.unmodifiableMap(lookup);
    }

    private static String lookupKey(String domain, String key) {
        return domain + '\0' + key;
    }

    record Change(Setting setting, Object value) {
        Change {
            if (setting == null) {
                throw new IllegalArgumentException("Invalid Watch setting");
            }
            value = setting.validateValue(value);
        }

        Boolean booleanValue() {
            return value instanceof Boolean b ? b : null;
        }

        Long integerValue() {
            return value instanceof Long l ? l : null;
        }

        Double doubleValue() {
            return value instanceof Double d ? d : null;
        }

        String stringValue() {
            return value instanceof String s ? s : null;
        }
    }

    record Observed(Setting setting, Object value, double sourceTimestamp) {
        Observed {
            if (setting == null) {
                throw new IllegalArgumentException("Invalid Watch setting");
            }
            if (!Double.isFinite(sourceTimestamp)) {
                throw new IllegalArgumentException("Invalid Watch setting timestamp");
            }
            if (value != null) {
                value = setting.validateValue(value);
            }
        }

        Boolean booleanValue() {
            return value instanceof Boolean b ? b : null;
        }

        Long integerValue() {
            return value instanceof Long l ? l : null;
        }

        Double doubleValue() {
            return value instanceof Double d ? d : null;
        }

        String stringValue() {
            return value instanceof String s ? s : null;
        }
    }

    private WatchSettingsCodec() { }

    static String command(String setting, boolean value) {
        return command(setting, Boolean.valueOf(value));
    }

    static String command(String setting, Object value) {
        if (setting == null) {
            throw new IllegalArgumentException("Unknown Watch setting");
        }
        Setting resolved = Setting.valueOf(setting);
        return COMMAND_PREFIX + resolved.name() + ":" + resolved.formatWireValue(value);
    }

    /**
     * Converts a Watch NPS {@code sourceTimestamp} (seconds since Apple reference epoch
     * {@code 2001-01-01T00:00:00Z}) to Unix epoch milliseconds. Non-finite, non-positive, or
     * overflowing values fail closed to {@code 0L} so newer local phone writes retain precedence.
     */
    static long sourceTimestampToUnixMs(double sourceTimestamp) {
        if (!Double.isFinite(sourceTimestamp) || sourceTimestamp <= 0.0) {
            return 0L;
        }
        double unixMillis = (sourceTimestamp + APPLE_EPOCH_UNIX_SECONDS) * 1000.0;
        if (!Double.isFinite(unixMillis) || unixMillis <= 0.0 || unixMillis >= (double) Long.MAX_VALUE) {
            return 0L;
        }
        return Math.round(unixMillis);
    }

    static Change parseCommand(String command) {
        if (command == null || !command.startsWith(COMMAND_PREFIX)) {
            throw new IllegalArgumentException("Unknown Watch setting command");
        }
        String[] parts = command.substring(COMMAND_PREFIX.length()).split(":", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException("Invalid Watch setting value");
        }
        Setting setting = Setting.valueOf(parts[0]);
        return new Change(setting, setting.parseValue(parts[1]));
    }

    static byte[] encode(Change change, long unixMillis) {
        double timestamp = unixMillis / 1000.0 - APPLE_EPOCH_UNIX_SECONDS;
        if (change == null || change.setting() == null || !Double.isFinite(timestamp) || timestamp <= 0) {
            throw new IllegalArgumentException("Invalid Watch setting change");
        }
        Setting setting = change.setting();
        List<PairedSyncCodec.UserDefaultsKey> keys = new ArrayList<>();
        if (setting == Setting.TIME_24_HOUR) {
            boolean enabled = change.booleanValue();
            addBoolean(keys, setting.key, enabled, false, timestamp);
            // Avoid simultaneously forcing both formats in CoreFoundation.
            addBoolean(keys, KEY_FORCE_12_HOUR_TIME, !enabled, false, timestamp);
        } else if (setting == Setting.MEASUREMENT_SYSTEM) {
            String system = change.stringValue();
            String units = SYSTEM_US.equals(system) ? UNITS_INCHES : UNITS_CENTIMETERS;
            boolean metric = SYSTEM_METRIC.equals(system);
            addString(keys, KEY_MEASUREMENT_UNITS, units, false, timestamp);
            addBoolean(keys, KEY_METRIC_UNITS, metric, false, timestamp);
        } else {
            switch (setting.valueType()) {
                case BOOLEAN -> {
                    boolean wire = setting.negated() ? !change.booleanValue() : change.booleanValue();
                    addBoolean(keys, setting.key, wire, setting.twoWay, timestamp);
                }
                case INTEGER -> addInteger(keys, setting.key, change.integerValue(), setting.twoWay, timestamp);
                case FLOAT -> addFloat(keys, setting.key, change.doubleValue().floatValue(), setting.twoWay, timestamp);
                case DOUBLE -> addDouble(keys, setting.key, change.doubleValue(), setting.twoWay, timestamp);
                case STRING -> addString(keys, setting.key, change.stringValue(), setting.twoWay, timestamp);
            }
        }
        PairedSyncCodec.UserDefaultsMessage message = new PairedSyncCodec.UserDefaultsMessage(
                timestamp, setting.domain, keys, false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    private static void addBoolean(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            boolean value, boolean twoWay, double timestamp) {
        addPlistKey(keys, key, BinaryPropertyListCodec.encodeBoolean(value), twoWay, timestamp);
    }

    private static void addInteger(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            long value, boolean twoWay, double timestamp) {
        addPlistKey(keys, key, BinaryPropertyListCodec.encodeIntegerRoot(value), twoWay, timestamp);
    }

    private static void addFloat(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            float value, boolean twoWay, double timestamp) {
        addPlistKey(keys, key, BinaryPropertyListCodec.encodeFloatRoot(value), twoWay, timestamp);
    }

    private static void addDouble(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            double value, boolean twoWay, double timestamp) {
        addPlistKey(keys, key, BinaryPropertyListCodec.encodeDoubleRoot(value), twoWay, timestamp);
    }

    private static void addString(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            String value, boolean twoWay, double timestamp) {
        addPlistKey(keys, key, BinaryPropertyListCodec.encodeStringRoot(value), twoWay, timestamp);
    }

    private static void addPlistKey(List<PairedSyncCodec.UserDefaultsKey> keys, String key,
            byte[] plist, boolean twoWay, double timestamp) {
        try {
            keys.add(new PairedSyncCodec.UserDefaultsKey(key, plist,
                    twoWay ? Boolean.TRUE : null, twoWay ? timestamp : null));
        } finally {
            Arrays.fill(plist, (byte) 0);
        }
    }

    /** Only actual inbound native reports count; caller checks topic/type/direction. */
    static List<Observed> decodeObserved(byte[] payload, long unixMillis) {
        PairedSyncCodec.UserDefaultsMessage message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            double now = unixMillis / 1000.0 - APPLE_EPOCH_UNIX_SECONDS;
            if (!Double.isFinite(message.timestamp) || message.timestamp < 0 || message.timestamp > now + 5) {
                throw new IllegalArgumentException("Invalid native preference timestamp");
            }
            List<Observed> result = new ArrayList<>();
            boolean globalPrefs = ".GlobalPreferences".equals(message.domain);
            boolean sawMeasurementUnits = false;
            boolean measurementUnitsRemoved = false;
            boolean measurementUnitsInvalid = false;
            String measurementUnits = null;
            double measurementUnitsOrder = -1.0;
            boolean sawMetricUnits = false;
            boolean metricUnitsInvalid = false;
            Boolean metricUnits = null;
            double metricUnitsOrder = -1.0;

            for (var key : keys) {
                if (key.key == null) continue;
                double order = key.timestamp == null ? message.timestamp : key.timestamp;
                if (!Double.isFinite(order) || order < 0 || order > now + 5) continue;

                if (globalPrefs && KEY_MEASUREMENT_UNITS.equals(key.key)) {
                    byte[] raw = key.value();
                    try {
                        if (raw == null) {
                            sawMeasurementUnits = true;
                            measurementUnitsRemoved = true;
                            measurementUnits = null;
                            measurementUnitsOrder = order;
                        } else if (raw.length <= 1024) {
                            String parsed = BinaryPropertyListCodec.decodeStringRoot(raw);
                            if (UNITS_CENTIMETERS.equals(parsed) || UNITS_INCHES.equals(parsed)) {
                                sawMeasurementUnits = true;
                                measurementUnitsRemoved = false;
                                measurementUnits = parsed;
                                measurementUnitsOrder = order;
                            } else {
                                sawMeasurementUnits = true;
                                measurementUnitsRemoved = false;
                                measurementUnitsInvalid = true;
                                measurementUnits = null;
                            }
                        } else {
                            sawMeasurementUnits = true;
                            measurementUnitsRemoved = false;
                            measurementUnitsInvalid = true;
                            measurementUnits = null;
                        }
                    } catch (IllegalArgumentException invalid) {
                        sawMeasurementUnits = true;
                        measurementUnitsRemoved = false;
                        measurementUnitsInvalid = true;
                        measurementUnits = null;
                    } finally {
                        if (raw != null) Arrays.fill(raw, (byte) 0);
                    }
                    continue;
                }

                if (globalPrefs && KEY_METRIC_UNITS.equals(key.key)) {
                    byte[] raw = key.value();
                    try {
                        if (raw == null) {
                            sawMetricUnits = true;
                            metricUnits = null;
                            metricUnitsOrder = order;
                        } else if (raw.length <= 1024) {
                            sawMetricUnits = true;
                            metricUnits = BinaryPropertyListCodec.decodeBoolean(raw);
                            metricUnitsOrder = order;
                        } else {
                            sawMetricUnits = true;
                            metricUnitsInvalid = true;
                            metricUnits = null;
                        }
                    } catch (IllegalArgumentException invalid) {
                        sawMetricUnits = true;
                        metricUnitsInvalid = true;
                        metricUnits = null;
                    } finally {
                        if (raw != null) Arrays.fill(raw, (byte) 0);
                    }
                    continue;
                }

                Setting setting = BY_DOMAIN_AND_KEY.get(lookupKey(message.domain, key.key));
                if (setting == null || setting == Setting.MEASUREMENT_SYSTEM) continue;
                byte[] value = key.value();
                try {
                    // A removed or malformed value means unknown, never a fabricated default.
                    if (value == null) {
                        result.add(new Observed(setting, null, order));
                    } else if (value.length <= 1024) {
                        Object decoded = decodeSettingValue(setting, value);
                        result.add(new Observed(setting, decoded, order));
                    }
                } catch (IllegalArgumentException invalid) { /* Ignore this key only. */ }
                finally { if (value != null) Arrays.fill(value, (byte) 0); }
            }

            if (sawMeasurementUnits && !measurementUnitsInvalid && !metricUnitsInvalid) {
                if (measurementUnitsRemoved) {
                    double ts = sawMetricUnits && metricUnits == null
                            ? Math.max(measurementUnitsOrder, metricUnitsOrder)
                            : measurementUnitsOrder;
                    result.add(new Observed(Setting.MEASUREMENT_SYSTEM, null, ts));
                } else {
                    String resolved = resolveMeasurementSystem(measurementUnits, metricUnits);
                    if (resolved != null) {
                        double ts = metricUnits != null
                                ? Math.max(measurementUnitsOrder, metricUnitsOrder)
                                : measurementUnitsOrder;
                        result.add(new Observed(Setting.MEASUREMENT_SYSTEM, resolved, ts));
                    }
                }
            }

            return List.copyOf(result);
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    private static String resolveMeasurementSystem(String units, Boolean metric) {
        if (metric != null) {
            if (UNITS_CENTIMETERS.equals(units)) {
                return metric ? SYSTEM_METRIC : SYSTEM_UK;
            }
            if (UNITS_INCHES.equals(units) && !metric) {
                return SYSTEM_US;
            }
            return null;
        }
        if (UNITS_INCHES.equals(units)) {
            return SYSTEM_US;
        }
        if (UNITS_CENTIMETERS.equals(units)) {
            return SYSTEM_METRIC;
        }
        return null;
    }

    private static Object decodeSettingValue(Setting setting, byte[] plistBytes) {
        return switch (setting.valueType()) {
            case BOOLEAN -> {
                boolean wire = BinaryPropertyListCodec.decodeBoolean(plistBytes);
                yield Boolean.valueOf(setting.negated() ? !wire : wire);
            }
            case INTEGER -> setting.validateValue(BinaryPropertyListCodec.decodeIntegerRoot(plistBytes));
            case FLOAT, DOUBLE -> setting.validateValue(BinaryPropertyListCodec.decodeRealRoot(plistBytes));
            case STRING -> setting.validateValue(BinaryPropertyListCodec.decodeStringRoot(plistBytes));
        };
    }
}
