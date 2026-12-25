//! Typed watchOS 23S303 NanoPreferencesSync Tier 1 settings catalog and validation.
//!
//! Matches `WatchSettingsCodec.java` character-for-character across all 72 binary-verified
//! settings so Desktop Rust, Android Bridge, and Flutter Companion enforce one exact contract.
use serde_json::{Map, Value, json};

pub(crate) const WATCH_SETTINGS_JSON_MAX_BYTES: usize = 32_768;
pub(crate) const MAX_EPOCH_MS: i64 = 8_640_000_000_000_000;
const APPLE_EPOCH_UNIX_SECONDS: f64 = 978_307_200.0;

pub(crate) const LEGACY_NOTIFICATION_SETTINGS: [(&str, &str); 4] = [
    ("NOTIFICATION_INDICATOR", "watchNotificationIndicator"),
    ("NOTIFICATION_SHOW_PREVIEWS", "watchShowSummaryWhenLocked"),
    ("NOTIFICATION_PRIVACY", "watchTapToShowFullNotification"),
    ("COVER_TO_MUTE", "watchCoverToMute"),
];

const TEXT_SIZE_VALUES: &[&str] = &[
    "UICTContentSizeCategoryXS",
    "UICTContentSizeCategoryS",
    "UICTContentSizeCategoryL",
    "UICTContentSizeCategoryXL",
    "UICTContentSizeCategoryXXL",
    "UICTContentSizeCategoryXXXL",
    "UICTContentSizeCategoryAccessibilityM",
    "UICTContentSizeCategoryAccessibilityL",
    "UICTContentSizeCategoryAccessibilityXL",
];

const TEMPERATURE_UNIT_VALUES: &[&str] = &["Celsius", "Fahrenheit"];
const MEASUREMENT_SYSTEM_VALUES: &[&str] = &["Metric", "US", "UK"];

#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum WatchSettingValueType {
    Bool,
    Int(&'static [i64]),
    Float(f64, f64),
    #[allow(dead_code)]
    Double(f64, f64),
    String(&'static [&'static str]),
}

impl WatchSettingValueType {
    pub(crate) const fn wire_name(self) -> &'static str {
        match self {
            Self::Bool => "BOOLEAN",
            Self::Int(_) => "INTEGER",
            Self::Float(_, _) => "FLOAT",
            Self::Double(_, _) => "DOUBLE",
            Self::String(_) => "STRING",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct WatchSettingSpec {
    pub(crate) name: &'static str,
    pub(crate) value_type: WatchSettingValueType,
    #[allow(dead_code)]
    pub(crate) two_way: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub(crate) enum WatchSettingValue {
    Bool(bool),
    Int(i64),
    Float(f64),
    #[allow(dead_code)]
    Double(f64),
    String(String),
}

impl WatchSettingValue {
    pub(crate) fn as_bool(&self) -> Option<bool> {
        match self {
            Self::Bool(b) => Some(*b),
            _ => None,
        }
    }

    pub(crate) fn to_json(&self) -> Value {
        match self {
            Self::Bool(b) => json!(*b),
            Self::Int(i) => json!(*i),
            Self::Float(d) | Self::Double(d) => json!(*d),
            Self::String(s) => json!(s),
        }
    }

    /// Formats a validated setting value identically to `WatchSettingsCodec.Setting.formatWireValue`.
    pub(crate) fn format_wire(&self) -> String {
        match self {
            Self::Bool(b) => b.to_string(),
            Self::Int(i) => i.to_string(),
            Self::Float(d) => {
                let mut f = *d as f32;
                if f == 0.0 {
                    f = 0.0;
                }
                format!("{f:?}")
            }
            Self::Double(d) => {
                let mut v = *d;
                if v == 0.0 {
                    v = 0.0;
                }
                format!("{v:?}")
            }
            Self::String(s) => s.clone(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum WatchSettingOrigin {
    Phone,
    Watch,
}

impl WatchSettingOrigin {
    pub(crate) const fn wire_name(self) -> &'static str {
        match self {
            Self::Phone => "phone",
            Self::Watch => "watch",
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub(crate) struct StoredWatchSetting {
    pub(crate) spec: &'static WatchSettingSpec,
    pub(crate) value: Option<WatchSettingValue>,
    pub(crate) origin: WatchSettingOrigin,
    pub(crate) observed_at_ms: i64,
    pub(crate) source_timestamp: Option<f64>,
    pub(crate) phone_write_ms: i64,
}

impl StoredWatchSetting {
    pub(crate) fn to_nested_json(&self) -> Value {
        let mut obj = Map::new();
        if let Some(val) = &self.value {
            obj.insert("value".into(), val.to_json());
        }
        obj.insert("valueType".into(), json!(self.spec.value_type.wire_name()));
        obj.insert("origin".into(), json!(self.origin.wire_name()));
        if self.observed_at_ms > 0 {
            obj.insert("observedAtMs".into(), json!(self.observed_at_ms));
        }
        if let Some(ts) = self.source_timestamp.filter(|t| t.is_finite() && *t > 0.0) {
            obj.insert("sourceTimestamp".into(), json!(ts));
        }
        if self.phone_write_ms > 0 {
            obj.insert("phoneWriteMs".into(), json!(self.phone_write_ms));
        }
        Value::Object(obj)
    }

    pub(crate) fn flat_observed_at_ms(&self) -> i64 {
        if self.origin == WatchSettingOrigin::Watch && self.observed_at_ms > 0 {
            self.observed_at_ms
        } else if self.phone_write_ms > 0 {
            self.phone_write_ms
        } else {
            self.observed_at_ms
        }
    }
}

impl WatchSettingSpec {
    /// Fail-closed validation matching `WatchSettingsCodec.Setting.validateValue`.
    pub(crate) fn validate_json(&self, raw: &Value) -> Option<WatchSettingValue> {
        match self.value_type {
            WatchSettingValueType::Bool => raw.as_bool().map(WatchSettingValue::Bool),
            WatchSettingValueType::Int(allowed) => {
                let v = raw.as_i64()?;
                if !allowed.is_empty() && !allowed.contains(&v) {
                    return None;
                }
                Some(WatchSettingValue::Int(v))
            }
            WatchSettingValueType::Float(min, max) => {
                let mut d = raw.as_f64()?;
                if !d.is_finite() {
                    return None;
                }
                if d == 0.0 {
                    d = 0.0;
                }
                if d < min || d > max {
                    return None;
                }
                let mut f = d as f32;
                if !f.is_finite() {
                    return None;
                }
                if f == 0.0 {
                    f = 0.0;
                }
                Some(WatchSettingValue::Float(f64::from(f)))
            }
            WatchSettingValueType::Double(min, max) => {
                let mut d = raw.as_f64()?;
                if !d.is_finite() {
                    return None;
                }
                if d == 0.0 {
                    d = 0.0;
                }
                if d < min || d > max {
                    return None;
                }
                Some(WatchSettingValue::Double(d))
            }
            WatchSettingValueType::String(allowed) => {
                let s = raw.as_str()?;
                if s.is_empty() || s.chars().any(|c| c.is_control() || c == ':') {
                    return None;
                }
                if !allowed.is_empty() && !allowed.contains(&s) {
                    return None;
                }
                Some(WatchSettingValue::String(s.to_owned()))
            }
        }
    }
}

/// Converts a Watch NPS `sourceTimestamp` (seconds since 2001-01-01T00:00:00Z) to Unix ms.
/// Non-finite, non-positive, or overflowing values fail closed to `0`.
pub(crate) fn source_timestamp_to_unix_ms(source_timestamp: f64) -> i64 {
    if !source_timestamp.is_finite() || source_timestamp <= 0.0 {
        return 0;
    }
    let unix_ms = (source_timestamp + APPLE_EPOCH_UNIX_SECONDS) * 1000.0;
    if !unix_ms.is_finite() || unix_ms <= 0.0 || unix_ms >= (i64::MAX as f64) {
        return 0;
    }
    unix_ms.round() as i64
}

pub(crate) fn find_spec(name: &str) -> Option<&'static WatchSettingSpec> {
    WATCH_SETTINGS.iter().find(|spec| spec.name == name)
}

const fn bool_spec(name: &'static str, two_way: bool) -> WatchSettingSpec {
    WatchSettingSpec {
        name,
        value_type: WatchSettingValueType::Bool,
        two_way,
    }
}

const fn int_spec(name: &'static str, two_way: bool, allowed: &'static [i64]) -> WatchSettingSpec {
    WatchSettingSpec {
        name,
        value_type: WatchSettingValueType::Int(allowed),
        two_way,
    }
}

const fn float_spec(name: &'static str, two_way: bool, min: f64, max: f64) -> WatchSettingSpec {
    WatchSettingSpec {
        name,
        value_type: WatchSettingValueType::Float(min, max),
        two_way,
    }
}

const fn string_spec(
    name: &'static str,
    two_way: bool,
    allowed: &'static [&'static str],
) -> WatchSettingSpec {
    WatchSettingSpec {
        name,
        value_type: WatchSettingValueType::String(allowed),
        two_way,
    }
}

/// Complete 72-entry watchOS 23S303 NanoPreferencesSync Tier 1 settings table.
pub(crate) const WATCH_SETTINGS: [WatchSettingSpec; 72] = [
    // Existing 7 settings
    bool_spec("RIGHT_WRIST", true),
    bool_spec("INVERT_SCREEN", true),
    bool_spec("TIME_24_HOUR", false),
    bool_spec("NOTIFICATION_INDICATOR", true),
    bool_spec("NOTIFICATION_SHOW_PREVIEWS", true),
    bool_spec("NOTIFICATION_PRIVACY", true),
    bool_spec("COVER_TO_MUTE", true),
    // Display & Brightness (8)
    int_spec("BRIGHTNESS_LEVEL", true, &[0, 1, 2]),
    bool_spec("ALWAYS_ON_DISPLAY", true),
    bool_spec("ALWAYS_ON_HIDE_COMPLICATIONS", true),
    bool_spec("WAKE_ON_WRIST_RAISE", true),
    bool_spec("WAKE_ON_CROWN_UP", true),
    int_spec("WAKE_DURATION", true, &[15, 70]),
    string_spec("TEXT_SIZE", true, TEXT_SIZE_VALUES),
    bool_spec("BOLD_TEXT", true),
    // App View (2)
    int_spec("APP_VIEW_MODE", true, &[1, 2]),
    int_spec("APP_SWITCHER_MODE", true, &[0, 1]),
    // General & Units (11)
    int_spec("RETURN_TO_CLOCK", true, &[-1, 5, 120, 3600]),
    bool_spec("AUTO_LAUNCH_AUDIO_APPS", true),
    bool_spec("AUTO_LAUNCH_PHONE", true),
    bool_spec("NIGHTSTAND_MODE", true),
    bool_spec("ENABLE_SCREENSHOTS", true),
    bool_spec("BACKGROUND_APP_REFRESH", true),
    bool_spec("HANDOFF_ENABLED", true),
    bool_spec("MIRROR_DND", true),
    bool_spec("WORKOUT_DND", true),
    string_spec("TEMPERATURE_UNIT", false, TEMPERATURE_UNIT_VALUES),
    string_spec("MEASUREMENT_SYSTEM", false, MEASUREMENT_SYSTEM_VALUES),
    // Clock, Speak Time, Chimes & Taptic Time (9)
    bool_spec("TAP_TO_SPEAK_TIME", true),
    int_spec("TAP_TO_SPEAK_TIME_AVAILABILITY", true, &[1, 2]),
    bool_spec("SPEAK_TIME_CHARACTER_VOICE", true),
    bool_spec("CHIMES_ENABLED", true),
    int_spec("CHIMES_SCHEDULE", true, &[1, 2, 3]),
    int_spec("CHIMES_SOUND", true, &[1, 2]),
    bool_spec("TAPTIC_TIME_ENABLED", true),
    int_spec("TAPTIC_TIME_STYLE", true, &[1, 2, 3]),
    float_spec("TAPTIC_TIME_SPEED", true, 0.5, 2.0),
    // Sounds & Haptics — NPS verified (2)
    bool_spec("CROWN_HAPTICS", true),
    bool_spec("PROMINENT_HAPTIC", true),
    // Gestures & Accessibility (19)
    int_spec("ALL_HAND_GESTURES", true, &[0, 1]),
    int_spec("DOUBLE_TAP_ENABLED", true, &[0, 1]),
    int_spec("DOUBLE_TAP_PLAYBACK_ACTION", true, &[0, 1]),
    int_spec("DOUBLE_TAP_SMART_STACK_ACTION", true, &[1, 2]),
    bool_spec("IGNORE_GESTURES_VISION_PRO", true),
    int_spec("WRIST_FLICK_ENABLED", true, &[0, 1]),
    bool_spec("ASSISTIVE_TOUCH", true),
    int_spec("QUICK_ACTIONS", true, &[0, 1, 2]),
    bool_spec("REDUCE_MOTION", true),
    bool_spec("AUTOPLAY_MESSAGE_EFFECTS", true),
    bool_spec("REDUCE_TRANSPARENCY", true),
    bool_spec("INCREASE_CONTRAST", true),
    bool_spec("ON_OFF_LABELS", true),
    bool_spec("BUTTON_SHAPES", true),
    bool_spec("GRAYSCALE_DISPLAY", true),
    bool_spec("MONO_AUDIO", true),
    float_spec("AUDIO_BALANCE", true, 0.0, 1.0),
    bool_spec("ZOOM_ENABLED", true),
    bool_spec("MINIMUM_BRIGHTNESS", true),
    // Privacy & Health Sensors (14)
    bool_spec("HEART_RATE_SENSOR", true),
    bool_spec("FITNESS_TRACKING", true),
    bool_spec("RESPIRATORY_RATE", true),
    bool_spec("TIME_IN_DAYLIGHT", true),
    bool_spec("HIGH_HR_ALERT_ENABLED", true),
    int_spec("HIGH_HR_ALERT_BPM", true, &[100, 110, 120, 130, 140, 150]),
    bool_spec("LOW_HR_ALERT_ENABLED", true),
    int_spec("LOW_HR_ALERT_BPM", true, &[40, 45, 50]),
    bool_spec("IRREGULAR_RHYTHM_NOTIFICATIONS", true),
    bool_spec("CARDIO_FITNESS_NOTIFICATIONS", true),
    bool_spec("BLOOD_OXYGEN_ENABLED", true),
    bool_spec("BLOOD_OXYGEN_IN_SLEEP", true),
    bool_spec("BLOOD_OXYGEN_IN_THEATER", true),
    bool_spec("SHOW_COMPLICATIONS_WHEN_LOCKED", true),
];

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;

    #[test]
    fn catalog_has_exact_72_unique_verified_settings() {
        assert_eq!(WATCH_SETTINGS.len(), 72);
        let names: BTreeSet<&str> = WATCH_SETTINGS.iter().map(|s| s.name).collect();
        assert_eq!(names.len(), 72);
        for spec in &WATCH_SETTINGS {
            assert!(find_spec(spec.name).is_some(), "lookup failed for {}", spec.name);
        }
        assert!(find_spec("NON_EXISTENT").is_none());
        assert!(find_spec("SILENT_MODE").is_none());
        assert!(find_spec("LOW_POWER_MODE").is_none());
    }

    #[test]
    fn validation_and_wire_formatting_match_watch_settings_codec() {
        // Boolean
        let rw = find_spec("RIGHT_WRIST").unwrap();
        assert_eq!(rw.validate_json(&json!(true)), Some(WatchSettingValue::Bool(true)));
        assert_eq!(rw.validate_json(&json!(false)).unwrap().format_wire(), "false");
        for bad in [json!(1), json!(0), json!("true"), json!(null), json!([])] {
            assert!(rw.validate_json(&bad).is_none(), "expected rejection for {bad}");
        }

        // Signed negative & discrete integer allowlists
        let rtc = find_spec("RETURN_TO_CLOCK").unwrap();
        for ok in [-1_i64, 5, 120, 3600] {
            let v = rtc.validate_json(&json!(ok)).expect("allowed int");
            assert_eq!(v.format_wire(), ok.to_string());
        }
        for bad in [json!(0), json!(-2), json!(60), json!(5.0), json!(true), json!("-1")] {
            assert!(rtc.validate_json(&bad).is_none(), "expected rejection for {bad}");
        }

        // APP_SWITCHER_MODE allows {0, 1} only (0=Favorites, 1=MRU)
        let switcher = find_spec("APP_SWITCHER_MODE").unwrap();
        assert!(switcher.two_way);
        assert_eq!(switcher.validate_json(&json!(0)), Some(WatchSettingValue::Int(0)));
        assert_eq!(switcher.validate_json(&json!(1)), Some(WatchSettingValue::Int(1)));
        for bad in [json!(-1), json!(2), json!(true), json!("0")] {
            assert!(switcher.validate_json(&bad).is_none());
        }

        // DOUBLE_TAP_SMART_STACK_ACTION allows {1, 2} only (rejects 0)
        let stack = find_spec("DOUBLE_TAP_SMART_STACK_ACTION").unwrap();
        assert_eq!(stack.validate_json(&json!(1)), Some(WatchSettingValue::Int(1)));
        assert_eq!(stack.validate_json(&json!(2)), Some(WatchSettingValue::Int(2)));
        assert!(stack.validate_json(&json!(0)).is_none());
        assert!(stack.validate_json(&json!(3)).is_none());

        // HR BPM thresholds
        let high_hr = find_spec("HIGH_HR_ALERT_BPM").unwrap();
        for ok in [100, 110, 120, 130, 140, 150] {
            assert!(high_hr.validate_json(&json!(ok)).is_some());
        }
        for bad in [90, 105, 160] {
            assert!(high_hr.validate_json(&json!(bad)).is_none());
        }
        let low_hr = find_spec("LOW_HR_ALERT_BPM").unwrap();
        for ok in [40, 45, 50] {
            assert!(low_hr.validate_json(&json!(ok)).is_some());
        }
        for bad in [35, 42, 55] {
            assert!(low_hr.validate_json(&json!(bad)).is_none());
        }

        // Float ranges + float32 canonicalization + -0.0 -> 0.0
        let speed = find_spec("TAPTIC_TIME_SPEED").unwrap();
        assert_eq!(speed.validate_json(&json!(0.5)).unwrap().format_wire(), "0.5");
        assert_eq!(speed.validate_json(&json!(1)).unwrap().format_wire(), "1.0");
        assert_eq!(speed.validate_json(&json!(1.25)).unwrap().format_wire(), "1.25");
        assert_eq!(speed.validate_json(&json!(2.0)).unwrap().format_wire(), "2.0");
        assert!(speed.validate_json(&json!(0.49)).is_none());
        assert!(speed.validate_json(&json!(2.01)).is_none());
        assert!(speed.validate_json(&json!("1.0")).is_none());
        assert!(speed.validate_json(&json!(true)).is_none());

        let balance = find_spec("AUDIO_BALANCE").unwrap();
        assert_eq!(balance.validate_json(&json!(-0.0)).unwrap().format_wire(), "0.0");
        assert_eq!(balance.validate_json(&json!(0)).unwrap().format_wire(), "0.0");
        assert_eq!(balance.validate_json(&json!(0.5)).unwrap().format_wire(), "0.5");
        assert_eq!(balance.validate_json(&json!(1.0)).unwrap().format_wire(), "1.0");
        assert!(balance.validate_json(&json!(-0.01)).is_none());
        assert!(balance.validate_json(&json!(1.01)).is_none());

        // String allowlists (TEXT_SIZE has 9 values, no M)
        let text_size = find_spec("TEXT_SIZE").unwrap();
        for ok in TEXT_SIZE_VALUES {
            assert_eq!(text_size.validate_json(&json!(ok)).unwrap().format_wire(), *ok);
        }
        assert!(text_size.validate_json(&json!("UICTContentSizeCategoryM")).is_none());
        assert!(text_size.validate_json(&json!("")).is_none());
        assert!(text_size.validate_json(&json!("UICTContentSizeCategoryL:extra")).is_none());

        let temp = find_spec("TEMPERATURE_UNIT").unwrap();
        assert!(temp.validate_json(&json!("Celsius")).is_some());
        assert!(temp.validate_json(&json!("Fahrenheit")).is_some());
        assert!(temp.validate_json(&json!("Kelvin")).is_none());

        let meas = find_spec("MEASUREMENT_SYSTEM").unwrap();
        for ok in ["Metric", "US", "UK"] {
            assert!(meas.validate_json(&json!(ok)).is_some());
        }
        assert!(meas.validate_json(&json!("Imperial")).is_none());
    }
}

