//! Observed Linux session facts; no child process or controller ownership.
use crate::watch_connectivity::{
    is_safe_wc_request_id, is_valid_wc_bundle_id, is_valid_wc_error_code, sanitize_file_name,
};
use crate::watch_settings::{
    LEGACY_NOTIFICATION_SETTINGS, MAX_EPOCH_MS, StoredWatchSetting, WATCH_SETTINGS_JSON_MAX_BYTES,
    WatchSettingOrigin, WatchSettingSpec, WatchSettingValue, find_spec,
    source_timestamp_to_unix_ms,
};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashSet, VecDeque},
    time::Instant,
};

const JOURNAL_MAX_LINES: usize = 200;
const NOTIFICATION_EVENT_MAX_ITEMS: usize = 20;
const OPERATION_STATUS_MAX_ITEMS: usize = 64;
const DEVICE_PROPERTIES_MAX_JSON_BYTES: usize = 1024;
const DEVICE_PROPERTY_MAX_LEN: usize = 64;
const SYSDIAGNOSE_INVENTORY_MAX_JSON_BYTES: usize = 16 * 1024;
const SYSDIAGNOSE_MAX_ARCHIVES: usize = 64;
const SYSDIAGNOSE_MAX_BASENAME_LEN: usize = 200;
pub(crate) const WATCH_APPS_MAX_JSON_BYTES: usize = 256 * 1024;
pub(crate) const WATCH_APPS_MAX_INSTALLED: usize = 512;
pub(crate) const WATCH_APPS_MAX_AVAILABLE_SYSTEM: usize = 128;
const WATCH_APPS_MAX_LOCALIZED_NAMES: usize = 8;
const WATCH_APPS_MAX_NAME_CHARS: usize = 255;
const WATCH_APPS_MAX_LOCALE_KEY_CHARS: usize = 32;
const WATCH_APPS_MAX_VERSION_CHARS: usize = 64;
const WATCH_APPS_MAX_BUNDLE_ID_LEN: usize = 255;
const WATCH_APPS_MAX_ERROR_DOMAIN_CHARS: usize = 128;
pub(crate) const WATCH_STORAGE_MAX_JSON_BYTES: usize = 256 * 1024;
pub(crate) const WATCH_STORAGE_MAX_CATEGORIES: usize = 32;
pub(crate) const WATCH_STORAGE_MAX_APPS: usize = 512;
const WATCH_STORAGE_MAX_SAFE_INT: i64 = 9_007_199_254_740_992;
const WATCH_STORAGE_MAX_CATEGORY_ID_CHARS: usize = 128;
const WATCH_STORAGE_MAX_NAME_CHARS: usize = 255;
const WATCH_STORAGE_MAX_VERSION_CHARS: usize = 128;
const WATCH_STORAGE_MAX_VENDOR_CHARS: usize = 255;
const WATCH_STORAGE_MAX_ERROR_DOMAIN_CHARS: usize = 128;
pub(crate) const WATCH_APP_PREFS_MAX_JSON_BYTES: usize = 256 * 1024;
pub(crate) const WATCH_APP_PREFS_MAX_COMMAND_JSON_BYTES: usize = 12 * 1024;
pub(crate) const WATCH_APP_PREFS_MAX_NODES: usize = 512;
pub(crate) const WATCH_APP_PREFS_MAX_FAVORITES: usize = 32;
pub(crate) const WATCH_APP_PREFS_MAX_APPS: usize = 512;
pub(crate) const WATCH_APP_PREFS_MAX_STING_ACTIONS: usize = 64;
pub(crate) const WATCH_APP_PREFS_GLOBAL_ALL_APPS: &str = "com.apple.Carousel.AllApps";
const WATCH_APP_PREFS_MIN_HEX: i64 = -1000;
const WATCH_APP_PREFS_MAX_HEX: i64 = 1000;
const WATCH_APP_PREFS_MAX_RETURN_TIMEOUT: i64 = 86_400;
pub(crate) const WATCH_APP_INSTALL_MAX_JSON_BYTES: usize = 16 * 1024;
pub(crate) const WATCH_PROFILES_MAX_JSON_BYTES: usize = 128 * 1024;
pub(crate) const WATCH_PROFILES_MAX_ITEMS: usize = 256;
pub(crate) const WATCH_CONNECTIVITY_MAX_STATE_JSON_BYTES: usize = 32 * 1024;
pub(crate) const WATCH_CONNECTIVITY_MAX_EVENT_JSON_BYTES: usize = 128 * 1024;
pub(crate) const WATCH_CONNECTIVITY_MAX_APPS: usize = 64;
pub(crate) const WATCH_CONNECTIVITY_MAX_TRANSFERS: usize = 64;
const WATCH_CONNECTIVITY_CHANNELS: [&str; 8] = [
    "message",
    "messageReply",
    "applicationContext",
    "userInfo",
    "complicationUserInfo",
    "file",
    "reachability",
    "transferFinished",
];
const WATCH_APP_INSTALL_STATES: [&str; 8] = [
    "OPENING_CHANNEL",
    "STAGE1_PLACEHOLDER",
    "STAGE2_TRANSFERRING",
    "STAGE2_INSTALLING",
    "CANCELLING",
    "COMPLETED",
    "FAILED",
    "CANCELLED",
];
const WATCH_APP_INSTALL_UDID_STATUSES: [&str; 5] = [
    "MATCHED",
    "MISMATCH",
    "ENTERPRISE",
    "UNCHECKED",
    "NONE",
];
const WATCH_PROFILES_ERROR_ACTIONS: [&str; 3] = ["fetch", "install", "remove"];
const WATCH_PROFILE_FORBIDDEN_KEYS: [&str; 12] = [
    "rawBytes",
    "data",
    "cms",
    "certificates",
    "developerCertificates",
    "DeveloperCertificates",
    "provisionedDevices",
    "ProvisionedDevices",
    "udids",
    "UDIDs",
    "entitlements",
    "Entitlements",
];

const OPERATION_STATUS_ALLOWLIST: [&str; 10] = [
    "HAL_ACCEPTED",
    "IDS_QUEUED",
    "APP_ACK_RECEIVED",
    "APP_RESPONSE_RECEIVED",
    "REJECTED",
    "EXPIRED",
    "FAILED",
    "UNKNOWN",
    "NATIVE_FACE_APPLIED",
    "HAL_CONSUMED",
];

const NOTIFICATION_DIAGNOSTIC_KINDS: [&str; 11] = [
    "QUEUED",
    "APP_ACK",
    "LIGHTS_PLAYED",
    "LIGHTS_SUPPRESSED",
    "FAILED",
    "EXPIRED",
    "REJECTED",
    "DISMISSED_FROM_WATCH",
    "REPLIED_FROM_WATCH",
    "ACTION_FROM_WATCH",
    "SNOOZED_FROM_WATCH",
];

const BULLETIN_ACTION_KINDS: [&str; 7] = [
    "DISMISS",
    "REPLY",
    "ACTION",
    "ACKNOWLEDGE",
    "SNOOZE",
    "REMOVE_BULLETIN",
    "LIGHTS_OBSERVED",
];

const BULLETIN_SETTINGS_KINDS: [&str; 7] = [
    "SET_SECTION_INFO_RESPONSE",
    "SET_SECTION_INFO",
    "REMOVE_SECTION",
    "SET_ALERT_LEVEL",
    "SET_GROUPING",
    "SET_SOUND",
    "SET_CRITICAL_ALERT",
];

pub(crate) struct Device {
    pub(crate) value: Value,
    pub(crate) seen: Instant,
    pub(crate) from_v2: bool,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct ActivationChallenge {
    pub(crate) id: i32,
    pub(crate) title: String,
    pub(crate) message: String,
    pub(crate) fields: Vec<String>,
}
#[derive(Default, Debug)]
pub(crate) struct ObserveSideEffects {
    pub(crate) wc_event: Option<Value>,
    pub(crate) revoked_old_pair: Option<String>,
    pub(crate) new_pair: Option<String>,
}
pub(crate) struct State {
    pub(crate) epoch: u64,
    pub(crate) phase: String,
    pub(crate) adapter: String,
    pub(crate) selected: Option<String>,
    pub(crate) devices: Vec<Device>,
    pub(crate) pair_id: Option<String>,
    pub(crate) pairing_strategy: Option<u8>,
    pub(crate) product: Option<String>,
    pub(crate) verified: bool,
    pub(crate) activated: bool,
    pub(crate) ids_ready: bool,
    pub(crate) ready: bool,
    pub(crate) transport_epoch: Option<String>,
    pub(crate) face_list: Option<Value>,
    pub(crate) face_list_seq: u64,
    pub(crate) watch_apps: Option<Value>,
    pub(crate) watch_apps_seq: u64,
    pub(crate) watch_apps_observed_at: Option<i64>,
    pub(crate) watch_apps_revision: Option<i64>,
    pub(crate) watch_apps_count: usize,
    pub(crate) watch_apps_available_system_count: usize,
    pub(crate) watch_apps_removability_observed: bool,
    pub(crate) watch_apps_complete: bool,
    pub(crate) watch_storage: Option<Value>,
    pub(crate) watch_storage_seq: u64,
    pub(crate) watch_storage_observed_at: Option<i64>,
    pub(crate) watch_storage_revision: Option<i64>,
    pub(crate) watch_storage_capacity_bytes: Option<i64>,
    pub(crate) watch_storage_used_bytes: Option<i64>,
    pub(crate) watch_storage_available_bytes: Option<i64>,
    pub(crate) watch_storage_app_count: usize,
    pub(crate) watch_app_prefs: Option<Value>,
    pub(crate) watch_app_prefs_seq: u64,
    pub(crate) watch_app_prefs_observed_at: Option<i64>,
    pub(crate) watch_app_prefs_revision: Option<i64>,
    pub(crate) watch_app_prefs_icon_count: usize,
    pub(crate) watch_app_prefs_favorites_count: usize,
    pub(crate) watch_app_prefs_app_store_ready: bool,
    pub(crate) watch_app_install: Option<Value>,
    pub(crate) watch_app_install_seq: u64,
    pub(crate) watch_app_install_pair: Option<String>,
    pub(crate) watch_app_install_epoch: Option<String>,
    pub(crate) watch_app_install_revision: Option<i64>,
    pub(crate) watch_app_install_observed_at: Option<i64>,
    pub(crate) watch_app_install_state: Option<String>,
    pub(crate) watch_app_install_progress: Option<f64>,
    pub(crate) watch_app_install_bundle_id: Option<String>,
    pub(crate) watch_app_install_install_id: Option<String>,
    pub(crate) watch_profiles: Option<Value>,
    pub(crate) watch_profiles_seq: u64,
    pub(crate) watch_profiles_pair: Option<String>,
    pub(crate) watch_profiles_epoch: Option<String>,
    pub(crate) watch_profiles_revision: Option<i64>,
    pub(crate) watch_profiles_observed_at: Option<i64>,
    pub(crate) watch_profiles_count: usize,
    pub(crate) watch_connectivity: Option<Value>,
    pub(crate) watch_connectivity_seq: u64,
    pub(crate) watch_connectivity_pair: Option<String>,
    pub(crate) watch_connectivity_epoch: Option<String>,
    pub(crate) watch_connectivity_revision: Option<i64>,
    pub(crate) watch_connectivity_observed_at: Option<i64>,
    pub(crate) watch_connectivity_daemon_ready: bool,
    pub(crate) watch_connectivity_first_unlocked: bool,
    pub(crate) watch_connectivity_reachable_count: usize,
    pub(crate) update: Option<watch_core::update::Observation>,
    pub(crate) about: Option<serde_json::Map<String, Value>>,
    pub(crate) serial_number: Option<String>,
    pub(crate) bluetooth_address: Option<String>,
    pub(crate) wifi_address: Option<String>,
    pub(crate) sysdiagnose_observed_at: Option<i64>,
    pub(crate) sysdiagnose_entry_count: Option<u32>,
    pub(crate) sysdiagnose_archives: Vec<String>,
    pub(crate) watch_settings: BTreeMap<&'static str, StoredWatchSetting>,
    pub(crate) notification_diagnostics: Vec<Value>,
    pub(crate) last_lights_observed_ms: Option<i64>,
    pub(crate) last_lights_played: Option<bool>,
    pub(crate) recent_bulletin_actions: VecDeque<Value>,
    pub(crate) recent_bulletin_settings: VecDeque<Value>,
    pub(crate) next_operation_seq: u64,
    pub(crate) operation_statuses: VecDeque<Value>,
    pub(crate) activation_challenge: Option<ActivationChallenge>,
    pub(crate) pending_initial_about_epoch: Option<String>,
    pub(crate) pending_initial_apps_epoch: Option<String>,
    pub(crate) pending_initial_wc_allowlist_epoch: Option<String>,
    pub(crate) le_link_summary: Option<String>,
    pub(crate) error: Option<String>,
    pub(crate) journal: VecDeque<String>,
}
impl Default for State {
    fn default() -> Self {
        Self {
            epoch: 0,
            phase: "IDLE".into(),
            adapter: "UNKNOWN".into(),
            selected: None,
            devices: vec![],
            pair_id: None,
            pairing_strategy: None,
            product: None,
            verified: false,
            activated: false,
            ids_ready: false,
            ready: false,
            transport_epoch: None,
            face_list: None,
            face_list_seq: 0,
            watch_apps: None,
            watch_apps_seq: 0,
            watch_apps_observed_at: None,
            watch_apps_revision: None,
            watch_apps_count: 0,
            watch_apps_available_system_count: 0,
            watch_apps_removability_observed: false,
            watch_apps_complete: false,
            watch_storage: None,
            watch_storage_seq: 0,
            watch_storage_observed_at: None,
            watch_storage_revision: None,
            watch_storage_capacity_bytes: None,
            watch_storage_used_bytes: None,
            watch_storage_available_bytes: None,
            watch_storage_app_count: 0,
            watch_app_prefs: None,
            watch_app_prefs_seq: 0,
            watch_app_prefs_observed_at: None,
            watch_app_prefs_revision: None,
            watch_app_prefs_icon_count: 0,
            watch_app_prefs_favorites_count: 0,
            watch_app_prefs_app_store_ready: false,
            watch_app_install: None,
            watch_app_install_seq: 0,
            watch_app_install_pair: None,
            watch_app_install_epoch: None,
            watch_app_install_revision: None,
            watch_app_install_observed_at: None,
            watch_app_install_state: None,
            watch_app_install_progress: None,
            watch_app_install_bundle_id: None,
            watch_app_install_install_id: None,
            watch_profiles: None,
            watch_profiles_seq: 0,
            watch_profiles_pair: None,
            watch_profiles_epoch: None,
            watch_profiles_revision: None,
            watch_profiles_observed_at: None,
            watch_profiles_count: 0,
            watch_connectivity: None,
            watch_connectivity_seq: 0,
            watch_connectivity_pair: None,
            watch_connectivity_epoch: None,
            watch_connectivity_revision: None,
            watch_connectivity_observed_at: None,
            watch_connectivity_daemon_ready: false,
            watch_connectivity_first_unlocked: false,
            watch_connectivity_reachable_count: 0,
            update: None,
            about: None,
            serial_number: None,
            bluetooth_address: None,
            wifi_address: None,
            sysdiagnose_observed_at: None,
            sysdiagnose_entry_count: None,
            sysdiagnose_archives: Vec::new(),
            watch_settings: BTreeMap::new(),
            notification_diagnostics: Vec::new(),
            last_lights_observed_ms: None,
            last_lights_played: None,
            recent_bulletin_actions: VecDeque::new(),
            recent_bulletin_settings: VecDeque::new(),
            next_operation_seq: 1,
            operation_statuses: VecDeque::new(),
            activation_challenge: None,
            pending_initial_about_epoch: None,
            pending_initial_apps_epoch: None,
            pending_initial_wc_allowlist_epoch: None,
            le_link_summary: None,
            error: None,
            journal: VecDeque::new(),
        }
    }
}
pub(crate) fn valid_bundle_id(value: &str) -> bool {
    if value.is_empty() || value.len() > WATCH_APPS_MAX_BUNDLE_ID_LEN || value.contains("..") {
        return false;
    }
    let mut has_alnum = false;
    for b in value.bytes() {
        if b.is_ascii_alphanumeric() {
            has_alnum = true;
        } else if !matches!(b, b'.' | b'_' | b'-') {
            return false;
        }
    }
    has_alnum
}

pub(crate) fn valid_per_app_bundle_id(value: &str) -> bool {
    valid_bundle_id(value) && value != WATCH_APP_PREFS_GLOBAL_ALL_APPS
}

pub(crate) fn valid_sting_action_key(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 64
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

pub(crate) fn valid_profile_uuid(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 128
        && !value.contains("..")
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

pub(crate) fn valid_sha256_hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

pub(crate) fn token(value: &str) -> bool {
    value.len() == 36
        && value.bytes().enumerate().all(|(i, c)| {
            if [8, 13, 18, 23].contains(&i) {
                c == b'-'
            } else {
                c.is_ascii_hexdigit()
            }
        })
}

fn find_prefixed_marker<'a>(line: &'a str, prefix: &str) -> Option<&'a str> {
    let mut from = 0;
    while let Some(rel) = line[from..].find(prefix) {
        let at = from + rel;
        if at == 0 || line[..at].chars().next_back().is_some_and(char::is_whitespace) {
            return Some(&line[at + prefix.len()..]);
        }
        from = at + prefix.len();
    }
    None
}

fn optional_bounded_text(value: Option<&Value>, max_len: usize) -> Result<Option<&str>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if s.len() <= max_len && !s.chars().any(char::is_control) => {
            let trimmed = s.trim();
            Ok((!trimmed.is_empty()).then_some(trimmed))
        }
        _ => Err(()),
    }
}

fn parse_device_property(value: Option<&Value>) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            if !s.bytes().all(|b| (0x20..=0x7E).contains(&b)) {
                return Err(());
            }
            let trimmed = s.trim();
            if trimmed.is_empty() || trimmed.len() > DEVICE_PROPERTY_MAX_LEN {
                return Err(());
            }
            Ok(Some(trimmed.to_owned()))
        }
        Some(_) => Err(()),
    }
}

fn is_safe_sysdiagnose_basename(name: &str) -> bool {
    if name.len() > SYSDIAGNOSE_MAX_BASENAME_LEN || name.contains("..") {
        return false;
    }
    let Some(rest) = name.strip_prefix("sysdiagnose_") else {
        return false;
    };
    let Some(middle) = rest.strip_suffix(".tar.gz") else {
        return false;
    };
    !middle.is_empty()
        && middle.len() <= 180
        && middle
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'+' | b'-'))
}

fn parse_discovered_v2(json: &str) -> Option<(String, Value)> {
    if json.len() < 2 || json.len() > 512 || !json.starts_with('{') || !json.ends_with('}') {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(json).ok()? else {
        return None;
    };
    let tok = map.get("token").and_then(Value::as_str).filter(|t| token(t))?;
    let display_name = map
        .get("displayName")
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty() && s.len() <= 80 && !s.chars().any(char::is_control))?;
    let product_type = optional_bounded_text(map.get("productType"), 48).ok()?;
    let watch_os = optional_bounded_text(map.get("watchOs"), 48).ok()?;
    let rssi = map
        .get("rssi")
        .and_then(Value::as_i64)
        .filter(|&v| (-127..=20).contains(&v))?;
    let strategy = map
        .get("strategy")
        .and_then(Value::as_i64)
        .and_then(|v| u8::try_from(v).ok())
        .filter(|&v| (1..=4).contains(&v))?;
    let experimental = match map.get("experimental") {
        None | Some(Value::Null) => strategy < 4,
        Some(Value::Bool(b)) => *b,
        _ => return None,
    };
    let auth_styles = match map.get("authStyles") {
        None | Some(Value::Null) => vec!["PIN"],
        Some(Value::Array(items)) => {
            let mut styles = Vec::with_capacity(items.len().min(4));
            for item in items {
                let style = item.as_str().filter(|s| {
                    ["PIN", "OPTICAL", "OOB_KEY", "NUMERIC_COMPARISON"].contains(s)
                })?;
                if !styles.contains(&style) {
                    styles.push(style);
                }
            }
            if styles.is_empty() {
                styles.push("PIN");
            }
            styles
        }
        _ => return None,
    };
    Some((
        tok.to_owned(),
        json!({
            "id": tok,
            "name": display_name,
            "displayName": display_name,
            "productType": product_type,
            "watchOs": watch_os,
            "rssi": rssi,
            "strategy": strategy,
            "experimental": experimental,
            "authStyles": auth_styles,
        }),
    ))
}

fn discovered_v1_value(id: &str, name: &str, watch_os: &str, rssi: i16) -> Value {
    json!({
        "id": id,
        "name": name,
        "displayName": name,
        "productType": name,
        "watchOs": watch_os,
        "rssi": rssi,
        "strategy": 4,
        "experimental": false,
    })
}

fn sanitize_safe_section_id(raw: Option<&str>) -> String {
    let Some(value) = raw else {
        return "unknown".into();
    };
    if value == "unknown" {
        return "unknown".into();
    }
    if value.is_empty() || value.len() > 256 || !value.contains('.') {
        return "unknown".into();
    }
    if value.split('.').all(|segment| {
        !segment.is_empty()
            && segment
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_')
    }) {
        value.to_owned()
    } else {
        "unknown".into()
    }
}

fn sanitize_diagnostic_entry(row: &Value) -> Option<Value> {
    let obj = row.as_object()?;
    let timestamp_ms = obj
        .get("timestampMs")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=8_640_000_000_000_000).contains(&v))?;
    let kind = obj
        .get("kind")
        .and_then(Value::as_str)
        .filter(|k| NOTIFICATION_DIAGNOSTIC_KINDS.contains(k))?;
    let detail_code = obj
        .get("detailCode")
        .and_then(Value::as_str)
        .filter(|d| {
            !d.is_empty()
                && d.len() <= 32
                && d.bytes()
                    .all(|b| matches!(b, b'a'..=b'z' | b'0'..=b'9' | b'_' | b'.' | b'-'))
        })?;
    let section_id = sanitize_safe_section_id(obj.get("sectionId").and_then(Value::as_str));
    Some(json!({
        "timestampMs": timestamp_ms,
        "sectionId": section_id,
        "kind": kind,
        "detailCode": detail_code,
    }))
}

impl State {
    pub(crate) fn set_face_list(&mut self, value: Value) {
        self.face_list = Some(value);
        self.face_list_seq = self.face_list_seq.wrapping_add(1);
    }

    pub(crate) fn clear_face_list(&mut self) {
        self.face_list = None;
        self.face_list_seq = self.face_list_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_apps(&mut self, value: Value) {
        self.watch_apps_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_apps_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_apps_count = value
            .get("installed")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_apps_available_system_count = value
            .get("availableSystem")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_apps_removability_observed = value
            .get("removabilityObserved")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let reunion_complete = value
            .get("reunionComplete")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let app_info_complete = value
            .get("appInfoComplete")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.watch_apps_complete = reunion_complete && app_info_complete;
        self.watch_apps = Some(value);
        self.watch_apps_seq = self.watch_apps_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_apps(&mut self) {
        self.watch_apps = None;
        self.watch_apps_observed_at = None;
        self.watch_apps_revision = None;
        self.watch_apps_count = 0;
        self.watch_apps_available_system_count = 0;
        self.watch_apps_removability_observed = false;
        self.watch_apps_complete = false;
        self.watch_apps_seq = self.watch_apps_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_storage(&mut self, value: Value) {
        self.watch_storage_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_storage_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_storage_capacity_bytes = value.get("capacityBytes").and_then(Value::as_i64);
        self.watch_storage_used_bytes = value.get("usedBytes").and_then(Value::as_i64);
        self.watch_storage_available_bytes = value.get("availableBytes").and_then(Value::as_i64);
        self.watch_storage_app_count = value
            .get("apps")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_storage = Some(value);
        self.watch_storage_seq = self.watch_storage_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_storage(&mut self) {
        self.watch_storage = None;
        self.watch_storage_observed_at = None;
        self.watch_storage_revision = None;
        self.watch_storage_capacity_bytes = None;
        self.watch_storage_used_bytes = None;
        self.watch_storage_available_bytes = None;
        self.watch_storage_app_count = 0;
        self.watch_storage_seq = self.watch_storage_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_app_prefs(&mut self, value: Value) {
        self.watch_app_prefs_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_app_prefs_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_app_prefs_icon_count = value
            .get("iconPositions")
            .and_then(|v| v.get("nodes"))
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_app_prefs_favorites_count = value
            .get("favorites")
            .and_then(|v| v.get("bundleIds"))
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_app_prefs_app_store_ready = value
            .get("appStore")
            .and_then(|v| v.get("activeDsidPresent"))
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.watch_app_prefs = Some(value);
        self.watch_app_prefs_seq = self.watch_app_prefs_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_app_prefs(&mut self) {
        self.watch_app_prefs = None;
        self.watch_app_prefs_observed_at = None;
        self.watch_app_prefs_revision = None;
        self.watch_app_prefs_icon_count = 0;
        self.watch_app_prefs_favorites_count = 0;
        self.watch_app_prefs_app_store_ready = false;
        self.watch_app_prefs_seq = self.watch_app_prefs_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_app_install(&mut self, value: Value) {
        self.watch_app_install_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_app_install_epoch = value
            .get("epoch")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_app_install_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_app_install_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_app_install_state = value
            .get("state")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_app_install_progress = value.get("progress").and_then(Value::as_f64);
        self.watch_app_install_bundle_id = value
            .get("bundleId")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_app_install_install_id = value
            .get("installId")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_app_install = Some(value);
        self.watch_app_install_seq = self.watch_app_install_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_app_install(&mut self) {
        self.watch_app_install = None;
        self.watch_app_install_pair = None;
        self.watch_app_install_epoch = None;
        self.watch_app_install_revision = None;
        self.watch_app_install_observed_at = None;
        self.watch_app_install_state = None;
        self.watch_app_install_progress = None;
        self.watch_app_install_bundle_id = None;
        self.watch_app_install_install_id = None;
        self.watch_app_install_seq = self.watch_app_install_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_profiles(&mut self, value: Value) {
        self.watch_profiles_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_profiles_epoch = value
            .get("epoch")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_profiles_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_profiles_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_profiles_count = value
            .get("profiles")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_profiles = Some(value);
        self.watch_profiles_seq = self.watch_profiles_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_profiles(&mut self) {
        self.watch_profiles = None;
        self.watch_profiles_pair = None;
        self.watch_profiles_epoch = None;
        self.watch_profiles_revision = None;
        self.watch_profiles_observed_at = None;
        self.watch_profiles_count = 0;
        self.watch_profiles_seq = self.watch_profiles_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_connectivity(&mut self, value: Value) {
        self.watch_connectivity_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_connectivity_epoch = value
            .get("epoch")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_connectivity_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_connectivity_observed_at = value.get("observedAt").and_then(Value::as_i64);
        self.watch_connectivity_daemon_ready = value
            .get("daemonReady")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.watch_connectivity_first_unlocked = value
            .get("firstUnlocked")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.watch_connectivity_reachable_count = value
            .get("reachableApps")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        self.watch_connectivity = Some(value);
        self.watch_connectivity_seq = self.watch_connectivity_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_connectivity(&mut self) {
        self.watch_connectivity = None;
        self.watch_connectivity_pair = None;
        self.watch_connectivity_epoch = None;
        self.watch_connectivity_revision = None;
        self.watch_connectivity_observed_at = None;
        self.watch_connectivity_daemon_ready = false;
        self.watch_connectivity_first_unlocked = false;
        self.watch_connectivity_reachable_count = 0;
        self.watch_connectivity_seq = self.watch_connectivity_seq.wrapping_add(1);
    }

    pub(crate) fn bump_watch_connectivity_seq(&mut self) {
        self.watch_connectivity_seq = self.watch_connectivity_seq.wrapping_add(1);
    }

    pub(crate) fn clear_notification_state(&mut self) {
        self.notification_diagnostics.clear();
        self.last_lights_observed_ms = None;
        self.last_lights_played = None;
        self.recent_bulletin_actions.clear();
        self.recent_bulletin_settings.clear();
        self.operation_statuses.clear();
    }

    pub(crate) fn clear_device_properties(&mut self) {
        self.serial_number = None;
        self.bluetooth_address = None;
        self.wifi_address = None;
    }

    pub(crate) fn clear_sysdiagnose_inventory(&mut self) {
        self.sysdiagnose_observed_at = None;
        self.sysdiagnose_entry_count = None;
        self.sysdiagnose_archives.clear();
    }

    pub(crate) fn clear_watch_settings(&mut self) {
        self.watch_settings.clear();
    }

    pub(crate) fn record_phone_watch_setting(
        &mut self,
        spec: &'static WatchSettingSpec,
        value: WatchSettingValue,
        now_ms: i64,
    ) -> StoredWatchSetting {
        let existing = self.watch_settings.get(spec.name);
        let stored = StoredWatchSetting {
            spec,
            value: Some(value),
            origin: WatchSettingOrigin::Phone,
            observed_at_ms: existing.map_or(0, |e| e.observed_at_ms),
            source_timestamp: existing.and_then(|e| e.source_timestamp),
            phone_write_ms: now_ms.max(0),
        };
        self.watch_settings.insert(spec.name, stored.clone());
        stored
    }

    pub(crate) fn append_watch_settings_to_snapshot(
        &self,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        let mut nested = serde_json::Map::new();
        for (name, stored) in &self.watch_settings {
            nested.insert((*name).to_owned(), stored.to_nested_json());
            if let Some(val) = &stored.value {
                obj.insert(format!("watchSetting_{name}"), val.to_json());
                let flat_ts = stored.flat_observed_at_ms();
                if flat_ts > 0 {
                    obj.insert(format!("watchSetting_{name}_observedAt"), json!(flat_ts));
                }
            }
        }
        obj.insert("watchSettings".into(), Value::Object(nested));
        for (setting_name, legacy_key) in LEGACY_NOTIFICATION_SETTINGS {
            if let Some(flag) = self
                .watch_settings
                .get(setting_name)
                .and_then(|s| s.value.as_ref())
                .and_then(WatchSettingValue::as_bool)
            {
                obj.insert(legacy_key.to_owned(), json!(flag));
            }
        }
    }

    pub(crate) fn fail(&mut self, reason: impl Into<String>) {
        self.phase = "FAILED".into();
        self.error = Some(reason.into());
        self.ready = false;
        self.ids_ready = false;
        self.about = None;
        self.clear_device_properties();
        self.clear_sysdiagnose_inventory();
        self.clear_notification_state();
        self.clear_face_list();
        self.clear_watch_apps();
        self.clear_watch_storage();
        self.clear_watch_app_prefs();
        self.clear_watch_app_install();
        self.clear_watch_profiles();
        self.clear_watch_connectivity();
        self.activation_challenge = None;
        self.pending_initial_about_epoch = None;
        self.pending_initial_apps_epoch = None;
        self.pending_initial_wc_allowlist_epoch = None;
    }

    pub(crate) fn begin_stop(&mut self) {
        self.phase = "DISCONNECTING".into();
        self.ready = false;
        self.ids_ready = false;
        self.about = None;
        self.clear_device_properties();
        self.clear_sysdiagnose_inventory();
        self.clear_notification_state();
        self.clear_face_list();
        self.clear_watch_apps();
        self.clear_watch_storage();
        self.clear_watch_app_prefs();
        self.clear_watch_app_install();
        self.clear_watch_profiles();
        self.clear_watch_connectivity();
        self.activation_challenge = None;
        self.pending_initial_about_epoch = None;
        self.pending_initial_apps_epoch = None;
        self.pending_initial_wc_allowlist_epoch = None;
    }

    fn push_journal(&mut self, line: &str) {
        self.journal.push_back(line.chars().take(384).collect());
        while self.journal.len() > JOURNAL_MAX_LINES {
            self.journal.pop_front();
        }
    }

    pub(crate) fn restore_public_pair(&mut self, directory: &std::path::Path) {
        let path = directory.join("identity/pair-public.json");
        let Ok(metadata) = std::fs::symlink_metadata(&path) else {
            return;
        };
        if !metadata.is_file() || metadata.len() > 4096 {
            return;
        }
        let Ok(bytes) = std::fs::read(path) else {
            return;
        };
        let Ok(value) = serde_json::from_slice::<Value>(&bytes) else {
            return;
        };
        let Some(id) = value["pairId"].as_str().filter(|id| token(id)) else {
            return;
        };
        if self.pair_id.as_deref().is_some_and(|prev| prev != id) {
            self.clear_watch_settings();
            self.clear_device_properties();
            self.clear_sysdiagnose_inventory();
            self.clear_face_list();
            self.clear_watch_apps();
            self.clear_watch_storage();
            self.clear_watch_app_prefs();
            self.clear_watch_app_install();
            self.clear_watch_profiles();
            self.clear_watch_connectivity();
            self.pending_initial_apps_epoch = None;
            self.pending_initial_wc_allowlist_epoch = None;
        }
        self.pair_id = Some(id.into());
        self.pairing_strategy = match value.get("pairingStrategy") {
            None | Some(Value::Null) => Some(4),
            Some(v) => v
                .as_u64()
                .and_then(|n| u8::try_from(n).ok())
                .filter(|&n| (1..=4).contains(&n)),
        };
        let legacy = matches!(self.pairing_strategy, Some(1..=3));
        self.product = value["productType"]
            .as_str()
            .filter(|p| {
                !p.trim().is_empty()
                    && p.len() <= 48
                    && !p.chars().any(char::is_control)
                    && (legacy || p.starts_with("Watch") || p.starts_with("Apple Watch"))
            })
            .map(str::to_owned);
        self.activated = value["activationConfirmed"] == true;
        self.verified = self.activated
            && (value["protocolVerified"] == true || value["ownerConfirmed"] == true);
    }
    pub(crate) fn observe(&mut self, line: &str) -> ObserveSideEffects {
        let mut side_effects = ObserveSideEffects::default();
        self.observe_into(line, &mut side_effects);
        side_effects
    }

    fn observe_into(&mut self, line: &str, side_effects: &mut ObserveSideEffects) {
        // Defensive fence in addition to the worker's private IPC interception.
        if line.starts_with("BOND_SECRET_")
            || line.starts_with("PAIRING_SESSION_")
            || line.starts_with("LOCAL_IDENTITY_")
            || line.starts_with("LOCAL_IDS_PUBLIC_")
            || line.starts_with("RESTORED_PAIRING_")
        {
            self.fail("Worker exposed a private protocol envelope");
            return;
        }
        // Only a new worker epoch can leave failure or explicit disconnection.
        if ["DISCONNECTING", "FAILED"].contains(&self.phase.as_str()) {
            return;
        }
        if let Some(epoch) = line
            .strip_prefix("BRIDGE_TRANSPORT_V1:READY:")
            .filter(|s| token(s))
        {
            if self.transport_epoch.as_deref() != Some(epoch) {
                self.clear_face_list();
                self.clear_watch_apps();
                self.clear_watch_storage();
                self.clear_watch_app_prefs();
                self.clear_watch_app_install();
                self.clear_watch_profiles();
                self.clear_watch_connectivity();
                self.pending_initial_apps_epoch = None;
                self.pending_initial_wc_allowlist_epoch = None;
            }
            self.transport_epoch = Some(epoch.to_owned());
            if self.ready && self.about.is_none() {
                self.pending_initial_about_epoch = Some(epoch.to_owned());
            }
            if self.ready && self.verified && self.watch_apps.is_none() {
                self.pending_initial_apps_epoch = Some(epoch.to_owned());
            }
            if self.ready && self.verified {
                self.pending_initial_wc_allowlist_epoch = Some(epoch.to_owned());
            }
        }
        if let Some(rest) = line.strip_prefix("ACTIVATION-CHALLENGE-V1:") {
            let parts: Vec<&str> = rest.split(':').collect();
            if parts.len() >= 4
                && let Some(id) = parts[0].parse::<i32>().ok().filter(|id| *id >= 0)
            {
                let fields: Vec<String> = parts[3]
                    .split(',')
                    .filter(|f| {
                        !f.is_empty()
                            && f.len() <= 64
                            && f.bytes()
                                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
                    })
                    .map(str::to_owned)
                    .collect();
                if !fields.is_empty() && fields.len() <= 8 && fields.len() == parts[3].split(',').count() {
                    let retry = parts.get(4) == Some(&"retry");
                    self.activation_challenge = Some(ActivationChallenge {
                        id,
                        title: "Apple Watch activation".into(),
                        message: if retry {
                            "Apple rejected the previous attempt. Check your credentials.".into()
                        } else {
                            "Enter the owner credentials requested by Apple.".into()
                        },
                        fields,
                    });
                    self.phase = "ACTIVATION_INPUT".into();
                    self.push_journal(
                        "Activation service requested owner credentials; values logged=false.",
                    );
                }
            }
            return;
        }
        if let Some(rest) = line.strip_prefix("ACTIVATION-ALERT-V1:") {
            let parts: Vec<&str> = rest.split(':').collect();
            if parts.len() >= 3
                && let Some(id) = parts[0].parse::<i32>().ok().filter(|id| *id >= 0)
                && let Some(title_bytes) = crate::b64::decode(parts[1]).filter(|b| b.len() <= 4096)
                && let Some(msg_bytes) = crate::b64::decode(parts[2]).filter(|b| b.len() <= 4096)
                && let (Ok(title), Ok(message)) = (
                    String::from_utf8(title_bytes),
                    String::from_utf8(msg_bytes),
                )
            {
                self.activation_challenge = Some(ActivationChallenge {
                    id,
                    title,
                    message,
                    fields: Vec::new(),
                });
                self.phase = "ACTIVATION_INPUT".into();
                self.push_journal(
                    "Activation service requires owner action; private message logged=false.",
                );
            }
            return;
        }
        if let Some(json) = line.strip_prefix("DESKTOP_ABOUT_V1:") {
            if json.len() <= 4096
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && let Some(observed_at) = map
                    .get("observedAt")
                    .and_then(Value::as_i64)
                    .filter(|&v| v > 0 && v <= 8_640_000_000_000_000)
            {
                let mut filtered = serde_json::Map::new();
                filtered.insert("observedAt".into(), json!(observed_at));
                if let Some(level) = map
                    .get("batteryLevel")
                    .and_then(Value::as_i64)
                    .filter(|&v| (0..=100).contains(&v))
                {
                    filtered.insert("batteryLevel".into(), json!(level));
                }
                if let Some(charging) = map.get("isCharging").and_then(Value::as_bool) {
                    filtered.insert("isCharging".into(), json!(charging));
                }
                if let Some(charging_observed) =
                    map.get("chargingObserved").and_then(Value::as_bool)
                {
                    filtered.insert("chargingObserved".into(), json!(charging_observed));
                }
                for key in [
                    "availableStorageBytes",
                    "numberOfApps",
                    "numberOfSongs",
                    "numberOfPhotos",
                    "purgeableSpaceBytes",
                    "userDeletableSpaceBytes",
                ] {
                    if let Some(val) = map.get(key).and_then(Value::as_i64).filter(|&v| v >= 0) {
                        filtered.insert(key.into(), json!(val));
                    }
                }
                self.about = Some(filtered);
            }
            return;
        }
        if line.starts_with("WATCH_DEVICE_PROPERTIES_V1:") {
            return; // Defensive fence: raw hardware identity properties are never logged.
        }
        if let Some(json) = line.strip_prefix("DESKTOP_DEVICE_PROPERTIES_V1:") {
            if json.len() <= DEVICE_PROPERTIES_MAX_JSON_BYTES
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && !map.is_empty()
                && map.keys().all(|k| {
                    matches!(
                        k.as_str(),
                        "serialNumber" | "bluetoothAddress" | "wifiAddress"
                    )
                })
                && let (Ok(serial), Ok(bt), Ok(wifi)) = (
                    parse_device_property(map.get("serialNumber")),
                    parse_device_property(map.get("bluetoothAddress")),
                    parse_device_property(map.get("wifiAddress")),
                )
            {
                if let Some(value) = serial {
                    self.serial_number = Some(value);
                }
                if let Some(value) = bt {
                    self.bluetooth_address = Some(value);
                }
                if let Some(value) = wifi {
                    self.wifi_address = Some(value);
                }
            }
            return; // Hardware identity values are never logged to the journal.
        }
        if let Some(json) = line.strip_prefix("SYSDIAGNOSE_INVENTORY_V1:") {
            if json.len() <= SYSDIAGNOSE_INVENTORY_MAX_JSON_BYTES
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && map.keys().all(|k| {
                    matches!(
                        k.as_str(),
                        "observedAt" | "correlated" | "entryCount" | "archives"
                    )
                })
                && map.get("correlated").is_none_or(Value::is_boolean)
                && let Some(observed_at) = map
                    .get("observedAt")
                    .and_then(Value::as_i64)
                    .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))
                && let Some(entry_count) = map
                    .get("entryCount")
                    .and_then(Value::as_u64)
                    .and_then(|v| u32::try_from(v).ok())
                && let Some(raw_archives) = map.get("archives").and_then(Value::as_array)
            {
                let mut filtered =
                    Vec::with_capacity(raw_archives.len().min(SYSDIAGNOSE_MAX_ARCHIVES));
                for entry in raw_archives {
                    if filtered.len() >= SYSDIAGNOSE_MAX_ARCHIVES {
                        break;
                    }
                    if let Some(name) = entry.as_str().filter(|s| is_safe_sysdiagnose_basename(s))
                        && !filtered.iter().any(|existing| existing == name)
                    {
                        filtered.push(name.to_owned());
                    }
                }
                self.sysdiagnose_observed_at = Some(observed_at);
                self.sysdiagnose_entry_count = Some(entry_count);
                self.sysdiagnose_archives = filtered;
            }
            return; // Diagnostic archive names are never logged to the journal.
        }
        if let Some(json) = line.strip_prefix("DESKTOP_WATCH_SETTINGS_V1:") {
            if json.len() <= WATCH_SETTINGS_JSON_MAX_BYTES
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
            {
                for (key, raw_entry) in map {
                    let Some(spec) = find_spec(&key) else {
                        continue;
                    };
                    let Some(entry) = raw_entry.as_object() else {
                        continue;
                    };
                    let Some(raw_value) = entry.get("value") else {
                        continue;
                    };
                    let Some(observed_at_ms) = entry
                        .get("observedAt")
                        .or_else(|| entry.get("observedAtMs"))
                        .and_then(Value::as_i64)
                        .filter(|&t| (1..=MAX_EPOCH_MS).contains(&t))
                    else {
                        continue;
                    };
                    let (source_timestamp, source_unix_ms) = match entry.get("sourceTimestamp") {
                        None | Some(Value::Null) => (None, None),
                        Some(raw_ts) => {
                            let Some(ts) = raw_ts
                                .as_f64()
                                .filter(|t| t.is_finite() && *t > 0.0)
                            else {
                                continue;
                            };
                            let unix_ms = source_timestamp_to_unix_ms(ts);
                            if unix_ms <= 0 || unix_ms > MAX_EPOCH_MS {
                                continue;
                            }
                            (Some(ts), Some(unix_ms))
                        }
                    };
                    let parsed_value = if raw_value.is_null() {
                        None
                    } else {
                        let Some(validated) = spec.validate_json(raw_value) else {
                            continue;
                        };
                        Some(validated)
                    };
                    let existing = self.watch_settings.get(spec.name);
                    if let Some(prev) = existing {
                        if prev.phone_write_ms > 0 {
                            let effective_ms = source_unix_ms.unwrap_or(observed_at_ms);
                            if effective_ms < prev.phone_write_ms {
                                continue;
                            }
                        }
                        if let Some(prev_ts) = prev.source_timestamp {
                            if !source_timestamp.is_some_and(|new_ts| new_ts > prev_ts) {
                                continue;
                            }
                        } else if source_timestamp.is_none()
                            && prev.origin == WatchSettingOrigin::Watch
                            && observed_at_ms < prev.observed_at_ms
                        {
                            continue;
                        }
                    }
                    let phone_write_ms = existing.map_or(0, |e| e.phone_write_ms);
                    self.watch_settings.insert(
                        spec.name,
                        StoredWatchSetting {
                            spec,
                            value: parsed_value,
                            origin: WatchSettingOrigin::Watch,
                            observed_at_ms,
                            source_timestamp,
                            phone_write_ms,
                        },
                    );
                }
            }
            return;
        }
        if let Some(json) = line.strip_prefix("DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:") {
            if json.len() <= 8192
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
            {
                if let Some(ts) = map
                    .get("lastLightsObservedMs")
                    .and_then(Value::as_i64)
                    .filter(|&v| v > 0 && v <= 8_640_000_000_000_000)
                {
                    self.last_lights_observed_ms = Some(ts);
                }
                if let Some(played) = map.get("lastLightsPlayed").and_then(Value::as_bool) {
                    self.last_lights_played = Some(played);
                }
                if let Some(entries) = map.get("entries").and_then(Value::as_array) {
                    let mut filtered = Vec::with_capacity(entries.len().min(NOTIFICATION_EVENT_MAX_ITEMS));
                    for row in entries.iter().take(NOTIFICATION_EVENT_MAX_ITEMS) {
                        if let Some(clean) = sanitize_diagnostic_entry(row) {
                            filtered.push(clean);
                        }
                    }
                    self.notification_diagnostics = filtered;
                }
            }
            return;
        }
        if let Some(json) = line.strip_prefix("DESKTOP_BULLETIN_ACTION_V1:") {
            if json.len() <= 2048
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && let Some(kind) = map
                    .get("kind")
                    .and_then(Value::as_str)
                    .filter(|k| BULLETIN_ACTION_KINDS.contains(k))
                && let Some(timestamp_ms) = map
                    .get("timestampMs")
                    .and_then(Value::as_i64)
                    .filter(|&v| (0..=8_640_000_000_000_000).contains(&v))
            {
                let safe_section = sanitize_safe_section_id(map.get("sectionId").and_then(Value::as_str));
                let did_play = map.get("didPlay").and_then(Value::as_bool);
                if kind == "LIGHTS_OBSERVED"
                    && let Some(played) = did_play
                {
                    if timestamp_ms > 0 {
                        self.last_lights_observed_ms = Some(timestamp_ms);
                    }
                    self.last_lights_played = Some(played);
                }
                let mut clean = serde_json::Map::new();
                clean.insert("kind".into(), json!(kind));
                clean.insert("sectionId".into(), json!(safe_section));
                if let Some(played) = did_play {
                    clean.insert("didPlay".into(), json!(played));
                }
                if kind == "REPLY" {
                    clean.insert("hasReplyText".into(), json!(true));
                }
                clean.insert("timestampMs".into(), json!(timestamp_ms));
                self.recent_bulletin_actions.push_back(Value::Object(clean));
                while self.recent_bulletin_actions.len() > NOTIFICATION_EVENT_MAX_ITEMS {
                    self.recent_bulletin_actions.pop_front();
                }
            }
            return;
        }
        if let Some(json) = line.strip_prefix("DESKTOP_BULLETIN_SETTINGS_V1:") {
            if json.len() <= 2048
                && self.ready
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && let Some(kind) = map
                    .get("kind")
                    .and_then(Value::as_str)
                    .filter(|k| BULLETIN_SETTINGS_KINDS.contains(k))
                && let Some(timestamp_ms) = map
                    .get("timestampMs")
                    .and_then(Value::as_i64)
                    .filter(|&v| (0..=8_640_000_000_000_000).contains(&v))
            {
                let mut clean = serde_json::Map::new();
                clean.insert("kind".into(), json!(kind));
                if let Some(raw_section) = map.get("sectionId").and_then(Value::as_str) {
                    clean.insert("sectionId".into(), json!(sanitize_safe_section_id(Some(raw_section))));
                }
                if let Some(v) = map.get("alertLevel").and_then(Value::as_i64).filter(|&n| (0..=3).contains(&n)) {
                    clean.insert("alertLevel".into(), json!(v));
                }
                if let Some(v) = map.get("mirror").and_then(Value::as_bool) {
                    clean.insert("mirror".into(), json!(v));
                }
                if let Some(v) = map.get("grouping").and_then(Value::as_i64).filter(|&n| (0..=2).contains(&n)) {
                    clean.insert("grouping".into(), json!(v));
                }
                if let Some(v) = map.get("sound").and_then(Value::as_i64).filter(|&n| (0..=1).contains(&n)) {
                    clean.insert("sound".into(), json!(v));
                }
                if let Some(v) = map.get("criticalAlert").and_then(Value::as_i64).filter(|&n| (0..=2).contains(&n)) {
                    clean.insert("criticalAlert".into(), json!(v));
                }
                if let Some(v) = map.get("allowsNotifications").and_then(Value::as_bool) {
                    clean.insert("allowsNotifications".into(), json!(v));
                }
                clean.insert("timestampMs".into(), json!(timestamp_ms));
                self.recent_bulletin_settings.push_back(Value::Object(clean));
                while self.recent_bulletin_settings.len() > NOTIFICATION_EVENT_MAX_ITEMS {
                    self.recent_bulletin_settings.pop_front();
                }
            }
            return;
        }
        if let Some(json) = line.strip_prefix("DESKTOP_OPERATION_STATUS_V1:") {
            if json.len() <= 512
                && let Ok(Value::Object(map)) = serde_json::from_str::<Value>(json)
                && let Some(request_id) = map
                    .get("requestId")
                    .and_then(Value::as_str)
                    .filter(|id| token(id) && id.bytes().all(|b| !b.is_ascii_uppercase()))
                && let Some(status) = map
                    .get("status")
                    .and_then(Value::as_str)
                    .filter(|s| OPERATION_STATUS_ALLOWLIST.contains(s))
            {
                let seq = self.next_operation_seq;
                self.next_operation_seq = self.next_operation_seq.saturating_add(1);
                self.operation_statuses.push_back(json!({
                    "seq": seq,
                    "requestId": request_id,
                    "epoch": map
                        .get("epoch")
                        .and_then(Value::as_str)
                        .filter(|e| lowercase_token(e)),
                    "status": status,
                }));
                while self.operation_statuses.len() > OPERATION_STATUS_MAX_ITEMS {
                    self.operation_statuses.pop_front();
                }
            }
            return;
        }
        if line.starts_with("BRIDGE_WC_V1:") || line.starts_with("BRIDGE_WC_EVENT_V1:") {
            return; // Defensive fence: raw WatchConnectivity envelopes are never logged.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WC_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_connectivity_state_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_connectivity_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_connectivity(projected);
                }
            }
            return; // WatchConnectivity snapshots are never logged to the journal.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WC_EVENT_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_connectivity_event_json(raw, expected_pair, expected_epoch)
            {
                side_effects.wc_event = Some(projected);
            }
            return; // WatchConnectivity plugin events are never logged or stored in journal.
        }
        if line.starts_with("BRIDGE_APP_INSTALL_V1:") {
            return; // Defensive fence: raw app install progress envelopes are never logged.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_APP_INSTALL_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_app_install_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_app_install_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_app_install(projected);
                }
            }
            return;
        }
        if line.starts_with("BRIDGE_PROFILES_V1:") {
            return; // Defensive fence: raw provisioning profile snapshots are never logged.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_PROFILES_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_profiles_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_profiles_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_profiles(projected);
                }
            }
            return;
        }
        if line.starts_with("BRIDGE_APP_PREFS_V1:") {
            return; // Defensive fence: raw app preference snapshots are never logged to the journal.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_APP_PREFS_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_app_prefs_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_app_prefs_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_app_prefs(projected);
                }
            }
            return;
        }
        if line.starts_with("BRIDGE_STORAGE_V1:") {
            return; // Defensive fence: raw storage snapshots are never logged to the journal.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_STORAGE_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_storage_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_storage_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_storage(projected);
                }
            }
            return;
        }
        if line.starts_with("BRIDGE_APPS_V1:") {
            return; // Defensive fence: raw app catalogs are never logged to the journal.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_APPS_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_apps_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected.get("revision").and_then(Value::as_i64).unwrap_or(0);
                if self.watch_apps_revision.is_none_or(|prev| next_rev >= prev) {
                    self.set_watch_apps(projected);
                    self.pending_initial_apps_epoch = None;
                }
            }
            return;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_FACES_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
            {
                let min_time = self
                    .face_list
                    .as_ref()
                    .and_then(|f| f["time"].as_u64())
                    .unwrap_or(0);
                if let Some(projected) =
                    parse_desktop_faces(raw, expected_pair, expected_epoch, min_time)
                {
                    self.set_face_list(projected);
                }
            }
            return;
        }
        if let Some(json) = line.strip_prefix("WATCH_UPDATE_V1:") {
            if json.len() <= 8192
                && self.ready
                && let Ok(observation) =
                    serde_json::from_str::<watch_core::update::Observation>(json)
                && observation.valid()
                && self.pair_id.as_deref() == Some(observation.pair_id.as_str())
                && self.transport_epoch.as_deref() == Some(observation.epoch.as_str())
            {
                self.update = Some(observation);
            }
            return; // Public snapshot only; never copy an archive into the journal.
        }
        if let Some(report) = find_prefixed_marker(line, "WATCH_DISCOVERED_V2:")
            && self.phase == "DISCOVERING"
            && let Some((id, value)) = parse_discovered_v2(report.trim_end())
        {
            if let Some(device) = self.devices.iter_mut().find(|d| d.value["id"] == id) {
                device.value = value;
                device.seen = Instant::now();
                device.from_v2 = true;
            } else if self.devices.len() < 64 {
                self.devices.push(Device {
                    value,
                    seen: Instant::now(),
                    from_v2: true,
                });
            }
        }
        if let Some(report) = line.split("WATCH_DISCOVERED_V1:").nth(1) {
            let fields: Vec<_> = report.split(':').collect();
            if self.phase == "DISCOVERING"
                && fields.len() == 4
                && token(fields[0])
                && fields[1].starts_with("Watch")
                && fields[1].len() < 32
                && fields[2].len() < 32
                && let Ok(rssi) = fields[3].parse::<i16>()
            {
                if let Some(device) = self.devices.iter_mut().find(|d| d.value["id"] == fields[0]) {
                    if device.from_v2 {
                        device.value["rssi"] = json!(rssi);
                    } else {
                        device.value = discovered_v1_value(fields[0], fields[1], fields[2], rssi);
                    }
                    device.seen = Instant::now();
                } else if self.devices.len() < 64 {
                    self.devices.push(Device {
                        value: discovered_v1_value(fields[0], fields[1], fields[2], rssi),
                        seen: Instant::now(),
                        from_v2: false,
                    });
                }
            }
        }
        if let Some(pair) = line.strip_prefix("LINUX_PAIR_ID_V1:").filter(|p| token(p)) {
            if let Some(prev) = self.pair_id.as_deref().filter(|prev| *prev != pair) {
                side_effects.revoked_old_pair = Some(prev.to_owned());
                self.clear_watch_settings();
                self.clear_device_properties();
                self.clear_sysdiagnose_inventory();
                self.clear_face_list();
                self.clear_watch_apps();
                self.clear_watch_storage();
                self.clear_watch_app_prefs();
                self.clear_watch_app_install();
                self.clear_watch_profiles();
                self.clear_watch_connectivity();
                self.pending_initial_apps_epoch = None;
                self.pending_initial_wc_allowlist_epoch = None;
            }
            side_effects.new_pair = Some(pair.to_owned());
            self.pair_id = Some(pair.into());
        }
        if let Some(raw) = find_prefixed_marker(line, "PAIRING_STRATEGY_V1:")
            && let Some(strategy) = raw
                .trim()
                .parse::<u8>()
                .ok()
                .filter(|&s| (1..=4).contains(&s))
        {
            self.pairing_strategy = Some(strategy);
        }
        if line == "LINUX_RECORD_STATE_V1:ACTIVATION_CONFIRMED" {
            self.activated = true;
        }
        if let Some(phase) = line.strip_prefix("WATCH_SETUP_PHASE_V1:")
            && [
                "CONFIGURING",
                "ACTIVATING",
                "ACTIVATION_INPUT",
                "ACTIVATED",
                "SYNCING",
                "WAITING_FOR_WATCH",
                "VERIFYING_RECONNECT",
                "FAILED",
            ]
            .contains(&phase)
        {
            if phase == "FAILED" {
                self.fail("Watch setup failed");
            } else {
                self.phase = phase.into();
            }
            if [
                "ACTIVATED",
                "SYNCING",
                "WAITING_FOR_WATCH",
                "VERIFYING_RECONNECT",
            ]
            .contains(&phase)
            {
                self.activated = true;
                self.activation_challenge = None;
            }
        }
        if line.contains("HAL INITIALIZED: exclusive controller ownership confirmed.") {
            self.adapter = "POWERED_ON".into();
        }
        if line.contains("LE ACL CONNECTED:") {
            self.ready = false;
            self.ids_ready = false;
            self.about = None;
            self.clear_device_properties();
            self.clear_sysdiagnose_inventory();
            self.clear_notification_state();
            self.clear_face_list();
            self.clear_watch_apps();
            self.clear_watch_storage();
            self.clear_watch_app_prefs();
            self.clear_watch_app_install();
            self.clear_watch_profiles();
            self.clear_watch_connectivity();
            self.pending_initial_about_epoch = None;
            self.pending_initial_apps_epoch = None;
            self.pending_initial_wc_allowlist_epoch = None;
            self.le_link_summary = None;
            self.phase = "PAIRING_SECURITY".into();
        }
        if line.contains("LE LINK NEGOTIATION DONE:")
            || line.contains("LE LINK NEGOTIATION SKIPPED:")
        {
            let summary = line
                .find("LE LINK NEGOTIATION ")
                .map_or(line, |index| &line[index..]);
            self.le_link_summary = Some(summary.chars().take(256).collect());
        }
        if line == "BRIDGE_TRANSPORT_V1:DOWN" {
            self.transport_epoch = None;
            self.clear_face_list();
            self.clear_watch_apps();
            self.clear_watch_storage();
            self.clear_watch_app_prefs();
            self.clear_watch_app_install();
            self.clear_watch_profiles();
            self.clear_watch_connectivity();
            self.update = None;
            self.about = None;
            self.clear_device_properties();
            self.clear_sysdiagnose_inventory();
            self.clear_notification_state();
            self.activation_challenge = None;
            self.pending_initial_about_epoch = None;
            self.pending_initial_apps_epoch = None;
            self.pending_initial_wc_allowlist_epoch = None;
            self.le_link_summary = None;
            self.ready = false;
            self.ids_ready = false;
            if self.phase != "DISCONNECTING" {
                self.phase = "RECONNECTING".into();
            }
        }
        if line.contains("PIN_REQUIRED:") || line.contains("LEGACY_PIN_PROMPT_V1:") {
            self.phase = "PIN_REQUIRED".into();
        }
        if line.contains("IDSBTLink HELLO RX:")
            && let Some(model) = find_prefixed_marker(line, "model=")
                .and_then(|rest| rest.split_whitespace().next())
                .filter(|m| {
                    m.starts_with("Watch")
                        && m.len() <= 24
                        && !m.chars().any(char::is_control)
                })
        {
            self.product = Some(model.to_owned());
        }
        if (line.contains("IDSBTLink REOPENED:") || line.contains("PAIRED RECONNECT PASS:"))
            && ["CONNECTING", "PAIRING_SECURITY", "RECONNECTING"].contains(&self.phase.as_str())
        {
            self.phase = "CONFIGURING".into();
        }
        if line.contains("IDSBTLink DATA CHANNEL READY:") {
            self.ids_ready = true;
            if !self.ready && self.phase != "ACTIVATION_INPUT" {
                self.phase = "IDS".into();
            }
        }
        if line.contains("PBBRIDGE ACTIVATION FAILED RX:") {
            self.phase = "ACTIVATION_REJECTED".into();
            self.error =
                Some("Watch rejected the activation response; see protocol diagnostics".into());
        }
        if line.contains("OPERATIONAL IDS READY: same activated pair;") {
            self.ids_ready = true;
            self.activated = true;
            self.activation_challenge = None;
            self.phase = "IDS".into();
            if self.verified && self.pair_id.is_some() {
                self.ready = true;
                self.phase = "OPERATIONAL".into();
                if self.about.is_none()
                    && let Some(epoch) = &self.transport_epoch
                {
                    self.pending_initial_about_epoch = Some(epoch.clone());
                }
                if self.watch_apps.is_none()
                    && let Some(epoch) = &self.transport_epoch
                {
                    self.pending_initial_apps_epoch = Some(epoch.clone());
                }
                if let Some(epoch) = &self.transport_epoch {
                    self.pending_initial_wc_allowlist_epoch = Some(epoch.clone());
                }
            }
        }
        // A transport ACK or an activation response never satisfies this barrier.
        if line == "EVENT:SETUP_COMPLETE:operational" && self.pair_id.is_some() {
            self.ids_ready = true;
            self.ready = true;
            self.verified = true;
            self.activated = true;
            self.activation_challenge = None;
            self.phase = "OPERATIONAL".into();
            if self.about.is_none()
                && let Some(epoch) = &self.transport_epoch
            {
                self.pending_initial_about_epoch = Some(epoch.clone());
            }
            if self.watch_apps.is_none()
                && let Some(epoch) = &self.transport_epoch
            {
                self.pending_initial_apps_epoch = Some(epoch.clone());
            }
            if let Some(epoch) = &self.transport_epoch {
                self.pending_initial_wc_allowlist_epoch = Some(epoch.clone());
            }
        }
        if line.contains("LINUX SESSION FAILED:")
            || line.contains("WINDOWS SESSION FAILED:")
            || line.contains("WINDOWS HCI FAILED:")
            || ["LINUX_SECRET_STORE_FAILED", "LINUX_OUTPUT_FAILED"].contains(&line)
        {
            self.fail(line.chars().take(256).collect::<String>());
        }
        let packet_noise = [
            "[ERTM",
            "NORMAL RX:",
            "NORMAL ERTM",
            "HCI ACL CREDIT",
            "NORMAL TX:",
            "NORMAL IDS RX",
            "[Lowpan",
            "[NormalLink",
            "[TCP",
            "TCP CHECKSUM:",
            "[LiveIds",
            "[NR RX]",
            "[EXPERIMENTAL LEGACY] IDSBTLink SOCKETPAIR_OTR_RX",
            "[EXPERIMENTAL LEGACY] IDSBTLink ALLOY_TRANSPORT_ACK_RX",
        ]
        .iter()
        .any(|marker| line.contains(marker));
        if !packet_noise && !line.starts_with("BRIDGE_APPLICATION_V1:") {
            self.push_journal(line);
        }
    }
}

const MAX_FACE_CONFIG_TOTAL_BYTES: u64 = 512 * 1024;

pub(crate) fn lowercase_token(value: &str) -> bool {
    token(value) && value.bytes().all(|b| !b.is_ascii_uppercase())
}

fn parse_desktop_faces(
    raw: &str,
    expected_pair: &str,
    expected_epoch: &str,
    min_time: u64,
) -> Option<Value> {
    if raw.len() > 2 * 1024 * 1024 {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| *s == expected_pair)?;
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| *s == expected_epoch)?;
    let time = map
        .get("time")
        .and_then(Value::as_u64)
        .filter(|&t| t > 0 && t <= MAX_EPOCH_MS as u64 && t >= min_time)?;
    let complete = map.get("complete").and_then(Value::as_bool)?;
    let order_known = map.get("orderKnown").and_then(Value::as_bool)?;
    let selection_known = map.get("selectionKnown").and_then(Value::as_bool)?;
    let active = match map.get("active")? {
        Value::Null => Value::Null,
        Value::String(s) if s.is_empty() || lowercase_token(s) => Value::String(s.clone()),
        _ => return None,
    };
    let raw_order = map.get("order").and_then(Value::as_array)?;
    if raw_order.len() > 256 {
        return None;
    }
    let mut seen_order = HashSet::with_capacity(raw_order.len());
    let mut clean_order = Vec::with_capacity(raw_order.len());
    for item in raw_order {
        let id = item.as_str().filter(|s| lowercase_token(s))?;
        if !seen_order.insert(id) {
            return None;
        }
        clean_order.push(Value::String(id.to_owned()));
    }
    let raw_rows = map.get("rows").and_then(Value::as_array)?;
    if raw_rows.len() > 256 {
        return None;
    }
    let mut seen_rows = HashSet::with_capacity(raw_rows.len());
    let mut clean_rows = Vec::with_capacity(raw_rows.len());
    let mut total_config_bytes: u64 = 0;
    for row in raw_rows {
        let Value::Object(row_map) = row else {
            return None;
        };
        let id = row_map
            .get("id")
            .and_then(Value::as_str)
            .filter(|s| lowercase_token(s))?;
        if !seen_rows.insert(id) {
            return None;
        }
        let bundle = row_map
            .get("bundle")
            .and_then(Value::as_str)
            .filter(|s| s.chars().count() <= 255 && !s.contains('\0'))?;
        let config_bytes = row_map
            .get("configurationBytes")
            .and_then(Value::as_u64)
            .filter(|n| (1..=131_072).contains(n))?;
        total_config_bytes = total_config_bytes
            .checked_add(config_bytes)
            .filter(|&sum| sum <= MAX_FACE_CONFIG_TOTAL_BYTES)?;
        let mut clean_row = serde_json::Map::with_capacity(4);
        clean_row.insert("id".into(), Value::String(id.to_owned()));
        clean_row.insert("bundle".into(), Value::String(bundle.to_owned()));
        clean_row.insert("configurationBytes".into(), json!(config_bytes));
        if let Some(cfg) = row_map.get("configuration") {
            let cfg_str = cfg.as_str().filter(|s| s.len() as u64 == config_bytes)?;
            clean_row.insert("configuration".into(), Value::String(cfg_str.to_owned()));
        }
        clean_rows.push(Value::Object(clean_row));
    }
    let mut projected = serde_json::Map::with_capacity(11);
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("time".into(), json!(time));
    projected.insert("complete".into(), json!(complete));
    projected.insert("orderKnown".into(), json!(order_known));
    projected.insert("selectionKnown".into(), json!(selection_known));
    projected.insert("active".into(), active);
    projected.insert("order".into(), Value::Array(clean_order));
    projected.insert("rows".into(), Value::Array(clean_rows));
    if let Some(catalog) = map.get("catalog") {
        let catalog_str = catalog.as_str().filter(|s| s.len() <= 256 * 1024)?;
        projected.insert("catalog".into(), Value::String(catalog_str.to_owned()));
    }
    if let Some(catalog_complete) = map.get("catalogComplete") {
        projected.insert(
            "catalogComplete".into(),
            json!(catalog_complete.as_bool()?),
        );
    }
    Some(Value::Object(projected))
}

fn parse_bounded_chars(value: Option<&Value>, max_chars: usize) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            if s.chars().any(char::is_control) {
                return Err(());
            }
            let trimmed = s.trim();
            if trimmed.is_empty() {
                return Ok(None);
            }
            if trimmed.chars().count() > max_chars {
                return Err(());
            }
            Ok(Some(trimmed.to_owned()))
        }
        _ => Err(()),
    }
}

fn parse_localized_names(value: Option<&Value>) -> Result<Option<serde_json::Map<String, Value>>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Object(map)) => {
            if map.len() > WATCH_APPS_MAX_LOCALIZED_NAMES {
                return Err(());
            }
            let mut clean = serde_json::Map::with_capacity(map.len());
            for (k, v) in map {
                if k.chars().count() > WATCH_APPS_MAX_LOCALE_KEY_CHARS
                    || k.chars().any(char::is_control)
                {
                    return Err(());
                }
                let Some(name) = v.as_str() else {
                    return Err(());
                };
                if name.chars().any(char::is_control) {
                    return Err(());
                }
                let trimmed = name.trim();
                if trimmed.is_empty() || trimmed.chars().count() > WATCH_APPS_MAX_NAME_CHARS {
                    return Err(());
                }
                clean.insert(k.clone(), Value::String(trimmed.to_owned()));
            }
            if clean.is_empty() {
                Ok(None)
            } else {
                Ok(Some(clean))
            }
        }
        _ => Err(()),
    }
}

pub(crate) fn parse_watch_apps_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.len() > WATCH_APPS_MAX_JSON_BYTES {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = map
        .get("revision")
        .and_then(Value::as_i64)
        .filter(|&v| v >= 0)?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let reunion_complete = map.get("reunionComplete").and_then(Value::as_bool)?;
    let app_info_complete = map.get("appInfoComplete").and_then(Value::as_bool)?;
    let removability_observed = map.get("removabilityObserved").and_then(Value::as_bool)?;
    let available_system_apps_observed = map
        .get("availableSystemAppsObserved")
        .and_then(Value::as_bool)?;

    let raw_installed = map.get("installed").and_then(Value::as_array)?;
    if raw_installed.len() > WATCH_APPS_MAX_INSTALLED {
        return None;
    }
    let mut installed_ids = HashSet::with_capacity(raw_installed.len());
    let mut clean_installed = Vec::with_capacity(raw_installed.len());
    for entry in raw_installed {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_bundle_id(b))?;
        if !installed_ids.insert(bundle_id.to_owned()) {
            return None;
        }
        let name = parse_bounded_chars(row.get("name"), WATCH_APPS_MAX_NAME_CHARS).ok()??;
        let localized_names = parse_localized_names(row.get("localizedNames")).ok()?;
        let short_version =
            parse_bounded_chars(row.get("shortVersion"), WATCH_APPS_MAX_VERSION_CHARS).ok()?;
        let bundle_version =
            parse_bounded_chars(row.get("bundleVersion"), WATCH_APPS_MAX_VERSION_CHARS).ok()?;
        let app_type = row
            .get("appType")
            .and_then(Value::as_i64)
            .filter(|&v| (0..=2).contains(&v))?;
        let app_mode = row
            .get("appMode")
            .and_then(Value::as_i64)
            .filter(|&v| (0..=3).contains(&v))?;
        let companion_bundle_id = match row.get("companionBundleId") {
            None | Some(Value::Null) => None,
            Some(Value::String(s)) if valid_bundle_id(s) => Some(s.clone()),
            _ => return None,
        };
        let removability = row
            .get("removability")
            .and_then(Value::as_i64)
            .filter(|&v| (0..=3).contains(&v))?;
        let can_uninstall = row.get("canUninstall").and_then(Value::as_bool)?;
        let placeholder = row.get("placeholder").and_then(Value::as_bool)?;
        let beta = row.get("beta").and_then(Value::as_bool)?;
        let profile_validated = row.get("profileValidated").and_then(Value::as_bool)?;

        if can_uninstall && (!removability_observed || removability != 1 || placeholder) {
            return None;
        }

        let mut clean = serde_json::Map::with_capacity(14);
        clean.insert("bundleId".into(), Value::String(bundle_id.to_owned()));
        clean.insert("name".into(), Value::String(name));
        if let Some(names) = localized_names {
            clean.insert("localizedNames".into(), Value::Object(names));
        }
        if let Some(v) = short_version {
            clean.insert("shortVersion".into(), Value::String(v));
        }
        if let Some(v) = bundle_version {
            clean.insert("bundleVersion".into(), Value::String(v));
        }
        clean.insert("appType".into(), json!(app_type));
        clean.insert("appMode".into(), json!(app_mode));
        if let Some(comp) = companion_bundle_id {
            clean.insert("companionBundleId".into(), Value::String(comp));
        }
        clean.insert("removability".into(), json!(removability));
        clean.insert("canUninstall".into(), json!(can_uninstall));
        clean.insert("placeholder".into(), json!(placeholder));
        clean.insert("beta".into(), json!(beta));
        clean.insert("profileValidated".into(), json!(profile_validated));
        clean_installed.push(Value::Object(clean));
    }

    let raw_available = map.get("availableSystem").and_then(Value::as_array)?;
    if raw_available.len() > WATCH_APPS_MAX_AVAILABLE_SYSTEM {
        return None;
    }
    let mut available_ids = HashSet::with_capacity(raw_available.len());
    let mut clean_available = Vec::with_capacity(raw_available.len());
    for entry in raw_available {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_bundle_id(b))?;
        if !available_ids.insert(bundle_id.to_owned()) {
            return None;
        }
        let name = parse_bounded_chars(row.get("name"), WATCH_APPS_MAX_NAME_CHARS).ok()??;
        let localized_names = parse_localized_names(row.get("localizedNames")).ok()?;
        let short_version =
            parse_bounded_chars(row.get("shortVersion"), WATCH_APPS_MAX_VERSION_CHARS).ok()?;
        let bundle_version =
            parse_bounded_chars(row.get("bundleVersion"), WATCH_APPS_MAX_VERSION_CHARS).ok()?;
        let app_type = row
            .get("appType")
            .and_then(Value::as_i64)
            .filter(|&v| v == 1)?;
        let app_mode = row
            .get("appMode")
            .and_then(Value::as_i64)
            .filter(|&v| (0..=3).contains(&v))?;
        let can_reinstall = row.get("canReinstall").and_then(Value::as_bool)?;

        if can_reinstall
            && (!reunion_complete
                || !available_system_apps_observed
                || installed_ids.contains(bundle_id))
        {
            return None;
        }

        let mut clean = serde_json::Map::with_capacity(8);
        clean.insert("bundleId".into(), Value::String(bundle_id.to_owned()));
        clean.insert("name".into(), Value::String(name));
        if let Some(names) = localized_names {
            clean.insert("localizedNames".into(), Value::Object(names));
        }
        if let Some(v) = short_version {
            clean.insert("shortVersion".into(), Value::String(v));
        }
        if let Some(v) = bundle_version {
            clean.insert("bundleVersion".into(), Value::String(v));
        }
        clean.insert("appType".into(), json!(app_type));
        clean.insert("appMode".into(), json!(app_mode));
        clean.insert("canReinstall".into(), json!(can_reinstall));
        clean_available.push(Value::Object(clean));
    }

    let clean_last_error = match map.get("lastError") {
        None | Some(Value::Null) => None,
        Some(Value::Object(err)) => {
            let bundle_id = match err.get("bundleId") {
                None | Some(Value::Null) => None,
                Some(Value::String(s)) if valid_bundle_id(s) => Some(s.clone()),
                _ => return None,
            };
            let action = err
                .get("action")
                .and_then(Value::as_str)
                .filter(|s| matches!(*s, "uninstall" | "install"))?;
            let code = err.get("code").and_then(Value::as_i64)?;
            let domain =
                parse_bounded_chars(err.get("domain"), WATCH_APPS_MAX_ERROR_DOMAIN_CHARS).ok()?;
            let mut clean_err = serde_json::Map::with_capacity(4);
            if let Some(bid) = bundle_id {
                clean_err.insert("bundleId".into(), Value::String(bid));
            }
            clean_err.insert("action".into(), Value::String(action.to_owned()));
            clean_err.insert("code".into(), json!(code));
            if let Some(dom) = domain {
                clean_err.insert("domain".into(), Value::String(dom));
            }
            Some(Value::Object(clean_err))
        }
        _ => return None,
    };

    let mut projected = serde_json::Map::with_capacity(12);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("revision".into(), json!(revision));
    projected.insert("observedAt".into(), json!(observed_at));
    projected.insert("reunionComplete".into(), json!(reunion_complete));
    projected.insert("appInfoComplete".into(), json!(app_info_complete));
    projected.insert("removabilityObserved".into(), json!(removability_observed));
    projected.insert(
        "availableSystemAppsObserved".into(),
        json!(available_system_apps_observed),
    );
    projected.insert("installed".into(), Value::Array(clean_installed));
    projected.insert("availableSystem".into(), Value::Array(clean_available));
    if let Some(err) = clean_last_error {
        projected.insert("lastError".into(), err);
    }
    Some(Value::Object(projected))
}

fn parse_safe_non_negative_int(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_i64)
        .filter(|&v| (0..=WATCH_STORAGE_MAX_SAFE_INT).contains(&v))
}

fn parse_optional_safe_non_negative_int(value: Option<&Value>) -> Result<Option<i64>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(v) => parse_safe_non_negative_int(Some(v)).map(Some).ok_or(()),
    }
}

pub(crate) fn parse_watch_storage_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.len() > WATCH_STORAGE_MAX_JSON_BYTES {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let capacity_bytes = parse_safe_non_negative_int(map.get("capacityBytes"))?;
    let used_bytes = parse_safe_non_negative_int(map.get("usedBytes"))?;
    let available_bytes = parse_safe_non_negative_int(map.get("availableBytes"))?;
    let usage_time_seconds =
        parse_optional_safe_non_negative_int(map.get("usageTimeSeconds")).ok()?;
    let standby_time_seconds =
        parse_optional_safe_non_negative_int(map.get("standbyTimeSeconds")).ok()?;
    let trusted = map.get("trusted").and_then(Value::as_bool)?;
    let partially_charged = map.get("partiallyCharged").and_then(Value::as_bool)?;

    let raw_categories = map.get("categories").and_then(Value::as_array)?;
    if raw_categories.len() > WATCH_STORAGE_MAX_CATEGORIES {
        return None;
    }
    let mut category_ids = HashSet::with_capacity(raw_categories.len());
    let mut clean_categories = Vec::with_capacity(raw_categories.len());
    for entry in raw_categories {
        let Value::Object(row) = entry else {
            return None;
        };
        let id = parse_bounded_chars(row.get("id"), WATCH_STORAGE_MAX_CATEGORY_ID_CHARS).ok()??;
        if !category_ids.insert(id.clone()) {
            return None;
        }
        let name = parse_bounded_chars(row.get("name"), WATCH_STORAGE_MAX_NAME_CHARS).ok()??;
        let fixed_bytes = parse_safe_non_negative_int(row.get("fixedBytes"))?;
        let docs_and_data_bytes = parse_safe_non_negative_int(row.get("docsAndDataBytes"))?;
        let purgeable_bytes = parse_safe_non_negative_int(row.get("purgeableBytes"))?;

        let mut clean = serde_json::Map::with_capacity(5);
        clean.insert("id".into(), Value::String(id));
        clean.insert("name".into(), Value::String(name));
        clean.insert("fixedBytes".into(), json!(fixed_bytes));
        clean.insert("docsAndDataBytes".into(), json!(docs_and_data_bytes));
        clean.insert("purgeableBytes".into(), json!(purgeable_bytes));
        clean_categories.push(Value::Object(clean));
    }

    let raw_apps = map.get("apps").and_then(Value::as_array)?;
    if raw_apps.len() > WATCH_STORAGE_MAX_APPS {
        return None;
    }
    let mut app_bundle_ids = HashSet::with_capacity(raw_apps.len());
    let mut clean_apps = Vec::with_capacity(raw_apps.len());
    for entry in raw_apps {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_bundle_id(b))?;
        if !app_bundle_ids.insert(bundle_id.to_owned()) {
            return None;
        }
        let name = parse_bounded_chars(row.get("name"), WATCH_STORAGE_MAX_NAME_CHARS).ok()??;
        let bundle_version =
            parse_bounded_chars(row.get("bundleVersion"), WATCH_STORAGE_MAX_VERSION_CHARS).ok()?;
        let vendor = parse_bounded_chars(row.get("vendor"), WATCH_STORAGE_MAX_VENDOR_CHARS).ok()?;
        let fixed_bytes = parse_safe_non_negative_int(row.get("fixedBytes"))?;
        let docs_and_data_bytes = parse_safe_non_negative_int(row.get("docsAndDataBytes"))?;
        let purgeable_bytes = parse_safe_non_negative_int(row.get("purgeableBytes"))?;
        let supports_manual_purge = row
            .get("supportsManualPurge")
            .and_then(Value::as_bool)?;
        let can_purge = row.get("canPurge").and_then(Value::as_bool)?;

        if can_purge && !supports_manual_purge {
            return None;
        }

        let mut clean = serde_json::Map::with_capacity(9);
        clean.insert("bundleId".into(), Value::String(bundle_id.to_owned()));
        clean.insert("name".into(), Value::String(name));
        if let Some(v) = bundle_version {
            clean.insert("bundleVersion".into(), Value::String(v));
        }
        if let Some(v) = vendor {
            clean.insert("vendor".into(), Value::String(v));
        }
        clean.insert("fixedBytes".into(), json!(fixed_bytes));
        clean.insert("docsAndDataBytes".into(), json!(docs_and_data_bytes));
        clean.insert("purgeableBytes".into(), json!(purgeable_bytes));
        clean.insert("supportsManualPurge".into(), json!(supports_manual_purge));
        clean.insert("canPurge".into(), json!(can_purge));
        clean_apps.push(Value::Object(clean));
    }

    let clean_last_purge_error = match map.get("lastPurgeError") {
        None | Some(Value::Null) => None,
        Some(Value::Object(err)) => {
            let bundle_id = err
                .get("bundleId")
                .and_then(Value::as_str)
                .filter(|b| valid_bundle_id(b))?;
            let code = err
                .get("code")
                .and_then(Value::as_i64)
                .filter(|&v| (-WATCH_STORAGE_MAX_SAFE_INT..=WATCH_STORAGE_MAX_SAFE_INT).contains(&v))?;
            let domain =
                parse_bounded_chars(err.get("domain"), WATCH_STORAGE_MAX_ERROR_DOMAIN_CHARS)
                    .ok()??;
            let mut clean_err = serde_json::Map::with_capacity(3);
            clean_err.insert("bundleId".into(), Value::String(bundle_id.to_owned()));
            clean_err.insert("code".into(), json!(code));
            clean_err.insert("domain".into(), Value::String(domain));
            Some(Value::Object(clean_err))
        }
        _ => return None,
    };

    let mut projected = serde_json::Map::with_capacity(15);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("revision".into(), json!(revision));
    projected.insert("observedAt".into(), json!(observed_at));
    projected.insert("capacityBytes".into(), json!(capacity_bytes));
    projected.insert("usedBytes".into(), json!(used_bytes));
    projected.insert("availableBytes".into(), json!(available_bytes));
    if let Some(secs) = usage_time_seconds {
        projected.insert("usageTimeSeconds".into(), json!(secs));
    }
    if let Some(secs) = standby_time_seconds {
        projected.insert("standbyTimeSeconds".into(), json!(secs));
    }
    projected.insert("trusted".into(), json!(trusted));
    projected.insert("partiallyCharged".into(), json!(partially_charged));
    projected.insert("categories".into(), Value::Array(clean_categories));
    projected.insert("apps".into(), Value::Array(clean_apps));
    if let Some(err) = clean_last_purge_error {
        projected.insert("lastPurgeError".into(), err);
    }
    Some(Value::Object(projected))
}

pub(crate) fn parse_watch_app_prefs_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_APP_PREFS_MAX_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let can_edit = map.get("canEdit").and_then(Value::as_bool)?;
    let truncated = match map.get("truncated") {
        None | Some(Value::Null) => None,
        Some(Value::Bool(b)) => Some(*b),
        Some(_) => return None,
    };

    // 1. appStore (never expose or accept raw Apple DSID fields)
    let app_store_obj = map.get("appStore").and_then(Value::as_object)?;
    if app_store_obj.contains_key("activeDsid")
        || app_store_obj.contains_key("ActiveDSID")
        || app_store_obj.contains_key("dsid")
    {
        return None;
    }
    let app_store = json!({
        "observed": app_store_obj.get("observed").and_then(Value::as_bool)?,
        "activeDsidPresent": app_store_obj.get("activeDsidPresent").and_then(Value::as_bool)?,
        "autoDownloadsEnabled": app_store_obj.get("autoDownloadsEnabled").and_then(Value::as_bool)?,
        "autoUpdatesEnabled": app_store_obj.get("autoUpdatesEnabled").and_then(Value::as_bool)?,
    });

    // 2. iconPositions
    let icon_obj = map.get("iconPositions").and_then(Value::as_object)?;
    let icon_observed = icon_obj.get("observed").and_then(Value::as_bool)?;
    let icon_vertical_only = icon_obj.get("verticalOnly").and_then(Value::as_bool)?;
    let icon_last_reason = parse_safe_non_negative_int(icon_obj.get("lastReason"))?;
    let raw_nodes = icon_obj.get("nodes").and_then(Value::as_array)?;
    if raw_nodes.len() > WATCH_APP_PREFS_MAX_NODES {
        return None;
    }
    let mut seen_nodes = HashSet::with_capacity(raw_nodes.len());
    let mut clean_nodes = Vec::with_capacity(raw_nodes.len());
    for entry in raw_nodes {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_bundle_id(b))?;
        if !seen_nodes.insert(bundle_id.to_owned()) {
            return None;
        }
        let q = row
            .get("q")
            .and_then(Value::as_i64)
            .filter(|&v| (WATCH_APP_PREFS_MIN_HEX..=WATCH_APP_PREFS_MAX_HEX).contains(&v))?;
        let r = row
            .get("r")
            .and_then(Value::as_i64)
            .filter(|&v| (WATCH_APP_PREFS_MIN_HEX..=WATCH_APP_PREFS_MAX_HEX).contains(&v))?;
        clean_nodes.push(json!({
            "bundleId": bundle_id,
            "q": q,
            "r": r,
        }));
    }
    let icon_positions = json!({
        "observed": icon_observed,
        "verticalOnly": icon_vertical_only,
        "lastReason": icon_last_reason,
        "nodes": clean_nodes,
    });

    // 3. favorites
    let fav_obj = map.get("favorites").and_then(Value::as_object)?;
    let fav_observed = fav_obj.get("observed").and_then(Value::as_bool)?;
    let fav_max = fav_obj
        .get("maxFavorites")
        .and_then(Value::as_i64)
        .filter(|&v| (1..=(WATCH_APP_PREFS_MAX_FAVORITES as i64)).contains(&v))?;
    let raw_fav_ids = fav_obj.get("bundleIds").and_then(Value::as_array)?;
    if raw_fav_ids.len() > WATCH_APP_PREFS_MAX_FAVORITES {
        return None;
    }
    let mut seen_favs = HashSet::with_capacity(raw_fav_ids.len());
    let mut clean_fav_ids = Vec::with_capacity(raw_fav_ids.len());
    for entry in raw_fav_ids {
        let bundle_id = entry.as_str().filter(|b| valid_bundle_id(b))?;
        if !seen_favs.insert(bundle_id.to_owned()) {
            return None;
        }
        clean_fav_ids.push(Value::String(bundle_id.to_owned()));
    }
    let favorites = json!({
        "observed": fav_observed,
        "maxFavorites": fav_max,
        "bundleIds": clean_fav_ids,
    });

    // 4. liveActivities
    let la_obj = map.get("liveActivities").and_then(Value::as_object)?;
    let la_observed = la_obj.get("observed").and_then(Value::as_bool)?;
    let la_global_allow = la_obj.get("globalAllow").and_then(Value::as_bool)?;
    let la_global_auto_launch = la_obj.get("globalAutoLaunch").and_then(Value::as_bool)?;
    let raw_la_apps = la_obj.get("apps").and_then(Value::as_array)?;
    if raw_la_apps.len() > WATCH_APP_PREFS_MAX_APPS {
        return None;
    }
    let mut seen_la = HashSet::with_capacity(raw_la_apps.len());
    let mut clean_la_apps = Vec::with_capacity(raw_la_apps.len());
    for entry in raw_la_apps {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_per_app_bundle_id(b))?;
        if !seen_la.insert(bundle_id.to_owned()) {
            return None;
        }
        let allow = row.get("allow").and_then(Value::as_bool)?;
        let auto_launch_behavior = row
            .get("autoLaunchBehavior")
            .and_then(Value::as_i64)
            .filter(|&v| (0..=2).contains(&v))?;
        clean_la_apps.push(json!({
            "bundleId": bundle_id,
            "allow": allow,
            "autoLaunchBehavior": auto_launch_behavior,
        }));
    }
    let live_activities = json!({
        "observed": la_observed,
        "globalAllow": la_global_allow,
        "globalAutoLaunch": la_global_auto_launch,
        "apps": clean_la_apps,
    });

    // 5. backlightPrivacy
    let bp_obj = map.get("backlightPrivacy").and_then(Value::as_object)?;
    let bp_observed = bp_obj.get("observed").and_then(Value::as_bool)?;
    let bp_global_app = bp_obj.get("globalPrivateForApp").and_then(Value::as_bool)?;
    let bp_global_notif = bp_obj
        .get("globalPrivateForNotification")
        .and_then(Value::as_bool)?;
    let bp_global_la = bp_obj
        .get("globalPrivateForLiveActivities")
        .and_then(Value::as_bool)?;
    let raw_bp_apps = bp_obj.get("apps").and_then(Value::as_array)?;
    if raw_bp_apps.len() > WATCH_APP_PREFS_MAX_APPS {
        return None;
    }
    let mut seen_bp = HashSet::with_capacity(raw_bp_apps.len());
    let mut clean_bp_apps = Vec::with_capacity(raw_bp_apps.len());
    for entry in raw_bp_apps {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_per_app_bundle_id(b))?;
        if !seen_bp.insert(bundle_id.to_owned()) {
            return None;
        }
        let private_for_app = row.get("privateForApp").and_then(Value::as_bool)?;
        let private_for_notif = row.get("privateForNotification").and_then(Value::as_bool)?;
        let private_for_la = row
            .get("privateForLiveActivities")
            .and_then(Value::as_bool)?;
        clean_bp_apps.push(json!({
            "bundleId": bundle_id,
            "privateForApp": private_for_app,
            "privateForNotification": private_for_notif,
            "privateForLiveActivities": private_for_la,
        }));
    }
    let backlight_privacy = json!({
        "observed": bp_observed,
        "globalPrivateForApp": bp_global_app,
        "globalPrivateForNotification": bp_global_notif,
        "globalPrivateForLiveActivities": bp_global_la,
        "apps": clean_bp_apps,
    });

    // 6. returnToApp
    let rta_obj = map.get("returnToApp").and_then(Value::as_object)?;
    let rta_observed = rta_obj.get("observed").and_then(Value::as_bool)?;
    let raw_rta_apps = rta_obj.get("apps").and_then(Value::as_array)?;
    if raw_rta_apps.len() > WATCH_APP_PREFS_MAX_APPS {
        return None;
    }
    let mut seen_rta = HashSet::with_capacity(raw_rta_apps.len());
    let mut clean_rta_apps = Vec::with_capacity(raw_rta_apps.len());
    for entry in raw_rta_apps {
        let Value::Object(row) = entry else {
            return None;
        };
        let bundle_id = row
            .get("bundleId")
            .and_then(Value::as_str)
            .filter(|b| valid_per_app_bundle_id(b))?;
        if !seen_rta.insert(bundle_id.to_owned()) {
            return None;
        }
        let custom_timeout = match row.get("customTimeoutSeconds") {
            None | Some(Value::Null) => None,
            Some(v) => {
                let secs = v
                    .as_i64()
                    .filter(|&n| n == -1 || (0..=WATCH_APP_PREFS_MAX_RETURN_TIMEOUT).contains(&n))?;
                Some(secs)
            }
        };
        let session_capable = row.get("sessionCapable").and_then(Value::as_bool)?;
        let always_return_in_session = row
            .get("alwaysReturnInSession")
            .and_then(Value::as_bool)?;
        let mut clean = serde_json::Map::with_capacity(4);
        clean.insert("bundleId".into(), Value::String(bundle_id.to_owned()));
        if let Some(secs) = custom_timeout {
            clean.insert("customTimeoutSeconds".into(), json!(secs));
        }
        clean.insert("sessionCapable".into(), json!(session_capable));
        clean.insert(
            "alwaysReturnInSession".into(),
            json!(always_return_in_session),
        );
        clean_rta_apps.push(Value::Object(clean));
    }
    let return_to_app = json!({
        "observed": rta_observed,
        "apps": clean_rta_apps,
    });

    // 7. depthAutoLaunch
    let depth_obj = map.get("depthAutoLaunch").and_then(Value::as_object)?;
    let depth_observed = depth_obj.get("observed").and_then(Value::as_bool)?;
    let depth_behavior = depth_obj
        .get("behavior")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=2).contains(&v))?;
    let depth_bundle_id = match depth_obj.get("bundleId") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if valid_bundle_id(s) => Some(s.clone()),
        _ => return None,
    };
    let depth_threshold = depth_obj
        .get("threshold")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=1).contains(&v))?;
    let mut clean_depth = serde_json::Map::with_capacity(4);
    clean_depth.insert("observed".into(), json!(depth_observed));
    clean_depth.insert("behavior".into(), json!(depth_behavior));
    if let Some(bid) = depth_bundle_id {
        clean_depth.insert("bundleId".into(), Value::String(bid));
    }
    clean_depth.insert("threshold".into(), json!(depth_threshold));

    // 8. stingQuickSwitch
    let sting_obj = map.get("stingQuickSwitch").and_then(Value::as_object)?;
    let sting_observed = sting_obj.get("observed").and_then(Value::as_bool)?;
    let sting_enabled = sting_obj.get("enabled").and_then(Value::as_bool)?;
    let raw_actions = sting_obj
        .get("actionAvailability")
        .and_then(Value::as_object)?;
    if raw_actions.len() > WATCH_APP_PREFS_MAX_STING_ACTIONS {
        return None;
    }
    let mut clean_actions = serde_json::Map::with_capacity(raw_actions.len());
    for (k, v) in raw_actions {
        if !valid_sting_action_key(k) {
            return None;
        }
        let enabled = v.as_bool()?;
        clean_actions.insert(k.clone(), json!(enabled));
    }
    let sting_quick_switch = json!({
        "observed": sting_observed,
        "enabled": sting_enabled,
        "actionAvailability": Value::Object(clean_actions),
    });

    let mut projected = serde_json::Map::with_capacity(15);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("revision".into(), json!(revision));
    projected.insert("observedAt".into(), json!(observed_at));
    projected.insert("canEdit".into(), json!(can_edit));
    if let Some(flag) = truncated {
        projected.insert("truncated".into(), json!(flag));
    }
    projected.insert("appStore".into(), app_store);
    projected.insert("iconPositions".into(), icon_positions);
    projected.insert("favorites".into(), favorites);
    projected.insert("liveActivities".into(), live_activities);
    projected.insert("backlightPrivacy".into(), backlight_privacy);
    projected.insert("returnToApp".into(), return_to_app);
    projected.insert("depthAutoLaunch".into(), Value::Object(clean_depth));
    projected.insert("stingQuickSwitch".into(), sting_quick_switch);
    Some(Value::Object(projected))
}

fn parse_error_code_value(value: Option<&Value>) -> Result<Option<Value>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Number(n)) => {
            let code = n
                .as_i64()
                .filter(|&v| (-WATCH_STORAGE_MAX_SAFE_INT..=WATCH_STORAGE_MAX_SAFE_INT).contains(&v))
                .ok_or(())?;
            Ok(Some(json!(code)))
        }
        Some(Value::String(s)) => {
            if s.is_empty()
                || s.len() > 64
                || !s
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
            {
                return Err(());
            }
            Ok(Some(Value::String(s.clone())))
        }
        _ => Err(()),
    }
}

pub(crate) fn parse_watch_app_install_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_APP_INSTALL_MAX_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let install_id = map
        .get("installId")
        .and_then(Value::as_str)
        .filter(|s| token(s))?;
    let bundle_id = match map.get("bundleId") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if s.is_empty() => None,
        Some(Value::String(s)) if valid_bundle_id(s) => Some(s.clone()),
        _ => return None,
    };
    let display_name = parse_bounded_chars(map.get("displayName"), WATCH_APPS_MAX_NAME_CHARS).ok()?;
    let short_version =
        parse_bounded_chars(map.get("shortVersion"), WATCH_APPS_MAX_VERSION_CHARS).ok()?;
    let state = map
        .get("state")
        .and_then(Value::as_str)
        .filter(|s| WATCH_APP_INSTALL_STATES.contains(s))?;
    let raw_progress = map
        .get("progress")
        .and_then(Value::as_f64)
        .filter(|p| p.is_finite() && (0.0..=1.0).contains(p))?;
    let progress = if raw_progress == 0.0 { 0.0 } else { raw_progress };
    let bytes_sent = parse_safe_non_negative_int(map.get("bytesSent"))?;
    let total_bytes = parse_safe_non_negative_int(map.get("totalBytes"))?;
    let profile_udid_status = match map.get("profileUdidStatus") {
        None | Some(Value::Null) => "NONE",
        Some(Value::String(s)) if WATCH_APP_INSTALL_UDID_STATUSES.contains(&s.as_str()) => {
            s.as_str()
        }
        _ => return None,
    };
    let error_code = parse_error_code_value(map.get("errorCode")).ok()?;
    let error_domain =
        parse_bounded_chars(map.get("errorDomain"), WATCH_APPS_MAX_ERROR_DOMAIN_CHARS).ok()?;
    let mis_error_code = match map.get("misErrorCode") {
        None | Some(Value::Null) => None,
        Some(v) => {
            let code = v
                .as_i64()
                .filter(|&c| (i64::from(i32::MIN)..=i64::from(u32::MAX)).contains(&c))?;
            Some(code)
        }
    };
    let error_message = parse_bounded_chars(map.get("errorMessage"), 512).ok()?;

    let mut projected = serde_json::Map::with_capacity(18);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("revision".into(), json!(revision));
    projected.insert("observedAt".into(), json!(observed_at));
    projected.insert("installId".into(), Value::String(install_id.to_owned()));
    if let Some(bid) = bundle_id {
        projected.insert("bundleId".into(), Value::String(bid));
    }
    if let Some(name) = display_name {
        projected.insert("displayName".into(), Value::String(name));
    }
    if let Some(ver) = short_version {
        projected.insert("shortVersion".into(), Value::String(ver));
    }
    projected.insert("state".into(), Value::String(state.to_owned()));
    projected.insert("progress".into(), json!(progress));
    projected.insert("bytesSent".into(), json!(bytes_sent));
    projected.insert("totalBytes".into(), json!(total_bytes));
    projected.insert(
        "profileUdidStatus".into(),
        Value::String(profile_udid_status.to_owned()),
    );
    if let Some(code) = error_code {
        projected.insert("errorCode".into(), code);
    }
    if let Some(domain) = error_domain {
        projected.insert("errorDomain".into(), Value::String(domain));
    }
    if let Some(mis) = mis_error_code {
        projected.insert("misErrorCode".into(), json!(mis));
    }
    if let Some(msg) = error_message {
        projected.insert("errorMessage".into(), Value::String(msg));
    }
    Some(Value::Object(projected))
}

pub(crate) fn parse_watch_profiles_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_PROFILES_MAX_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let can_manage = map.get("canManage").and_then(Value::as_bool)?;
    let raw_profiles = map.get("profiles").and_then(Value::as_array)?;
    if raw_profiles.len() > WATCH_PROFILES_MAX_ITEMS {
        return None;
    }
    let mut seen_uuids = HashSet::with_capacity(raw_profiles.len());
    let mut clean_profiles = Vec::with_capacity(raw_profiles.len());
    for entry in raw_profiles {
        let Value::Object(row) = entry else {
            return None;
        };
        if WATCH_PROFILE_FORBIDDEN_KEYS
            .iter()
            .any(|k| row.contains_key(*k))
        {
            return None;
        }
        let uuid = row
            .get("uuid")
            .and_then(Value::as_str)
            .filter(|s| valid_profile_uuid(s))?;
        if !seen_uuids.insert(uuid.to_owned()) {
            return None;
        }
        let name = parse_bounded_chars(row.get("name"), WATCH_APPS_MAX_NAME_CHARS).ok()??;
        let team_name = parse_bounded_chars(row.get("teamName"), WATCH_APPS_MAX_NAME_CHARS).ok()?;
        let team_id = parse_bounded_chars(row.get("teamId"), 64).ok()?;
        let app_id = parse_bounded_chars(row.get("appId"), WATCH_APPS_MAX_NAME_CHARS).ok()?;
        let expiration_epoch_ms = match row.get("expirationEpochMs") {
            None | Some(Value::Null) => None,
            Some(v) => Some(
                v.as_i64()
                    .filter(|&ms| (0..=MAX_EPOCH_MS).contains(&ms))?,
            ),
        };
        let expired = row.get("expired").and_then(Value::as_bool)?;
        let provisions_all_devices = row.get("provisionsAllDevices").and_then(Value::as_bool)?;

        let mut clean = serde_json::Map::with_capacity(8);
        clean.insert("uuid".into(), Value::String(uuid.to_owned()));
        clean.insert("name".into(), Value::String(name));
        if let Some(tn) = team_name {
            clean.insert("teamName".into(), Value::String(tn));
        }
        if let Some(ti) = team_id {
            clean.insert("teamId".into(), Value::String(ti));
        }
        if let Some(ai) = app_id {
            clean.insert("appId".into(), Value::String(ai));
        }
        if let Some(exp) = expiration_epoch_ms {
            clean.insert("expirationEpochMs".into(), json!(exp));
        }
        clean.insert("expired".into(), json!(expired));
        clean.insert(
            "provisionsAllDevices".into(),
            json!(provisions_all_devices),
        );
        clean_profiles.push(Value::Object(clean));
    }

    let clean_last_error = match map.get("lastError") {
        None | Some(Value::Null) => None,
        Some(Value::Object(err)) => {
            let action = err
                .get("action")
                .and_then(Value::as_str)
                .filter(|a| WATCH_PROFILES_ERROR_ACTIONS.contains(a))?;
            let code = parse_error_code_value(err.get("code")).ok()??;
            let mis_error_code = match err.get("misErrorCode") {
                None | Some(Value::Null) => None,
                Some(v) => Some(
                    v.as_i64()
                        .filter(|&c| (i64::from(i32::MIN)..=i64::from(u32::MAX)).contains(&c))?,
                ),
            };
            let mut clean_err = serde_json::Map::with_capacity(3);
            clean_err.insert("action".into(), Value::String(action.to_owned()));
            clean_err.insert("code".into(), code);
            if let Some(mis) = mis_error_code {
                clean_err.insert("misErrorCode".into(), json!(mis));
            }
            Some(Value::Object(clean_err))
        }
        _ => return None,
    };

    let mut projected = serde_json::Map::with_capacity(8);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), Value::String(pair.to_owned()));
    projected.insert("epoch".into(), Value::String(epoch.to_owned()));
    projected.insert("revision".into(), json!(revision));
    projected.insert("observedAt".into(), json!(observed_at));
    projected.insert("canManage".into(), json!(can_manage));
    projected.insert("profiles".into(), Value::Array(clean_profiles));
    if let Some(err) = clean_last_error {
        projected.insert("lastError".into(), err);
    }
    Some(Value::Object(projected))
}

pub(crate) fn is_safe_wc_relative_path(path: &str) -> bool {
    if path.is_empty()
        || path.len() > 256
        || path.starts_with('/')
        || path.starts_with('\\')
        || path.contains('\\')
        || path.contains("..")
    {
        return false;
    }
    path.split('/').all(|seg| {
        !seg.is_empty()
            && seg != "."
            && seg
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'+' | b'-'))
    })
}

pub(crate) fn parse_watch_connectivity_state_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_CONNECTIVITY_MAX_STATE_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map.get("epoch").and_then(Value::as_str).filter(|s| {
        token(s) && expected_epoch.is_none_or(|expected| *s == expected)
    })?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    let daemon_ready = map.get("daemonReady").and_then(Value::as_bool)?;
    let first_unlocked = map.get("firstUnlocked").and_then(Value::as_bool)?;

    let raw_reachable = map.get("reachableApps").and_then(Value::as_array)?;
    if raw_reachable.len() > WATCH_CONNECTIVITY_MAX_APPS {
        return None;
    }
    let mut seen_reachable = HashSet::with_capacity(raw_reachable.len());
    let mut clean_reachable = Vec::with_capacity(raw_reachable.len());
    for entry in raw_reachable {
        let bundle_id = entry.as_str().filter(|b| is_valid_wc_bundle_id(b))?;
        if seen_reachable.insert(bundle_id.to_owned()) {
            clean_reachable.push(Value::String(bundle_id.to_owned()));
        }
    }

    let raw_discovered = map.get("discoveredApps").and_then(Value::as_array)?;
    if raw_discovered.len() > WATCH_CONNECTIVITY_MAX_APPS {
        return None;
    }
    let mut seen_discovered = HashSet::with_capacity(raw_discovered.len());
    let mut clean_discovered = Vec::with_capacity(raw_discovered.len());
    for entry in raw_discovered {
        let bundle_id = entry.as_str().filter(|b| is_valid_wc_bundle_id(b))?;
        if seen_discovered.insert(bundle_id.to_owned()) {
            clean_discovered.push(Value::String(bundle_id.to_owned()));
        }
    }

    let raw_transfers = map.get("activeTransfers").and_then(Value::as_array)?;
    if raw_transfers.len() > WATCH_CONNECTIVITY_MAX_TRANSFERS {
        return None;
    }
    let mut clean_transfers = Vec::with_capacity(raw_transfers.len());
    for entry in raw_transfers {
        let Value::Object(row) = entry else {
            return None;
        };
        let transfer_id = row
            .get("transferId")
            .and_then(Value::as_str)
            .filter(|s| token(s))?;
        let comm_id = row
            .get("communicationId")
            .and_then(Value::as_str)
            .filter(|b| is_valid_wc_bundle_id(b))?;
        let direction = row
            .get("direction")
            .and_then(Value::as_str)
            .filter(|d| matches!(*d, "outgoing" | "incoming"))?;
        let kind = row
            .get("kind")
            .and_then(Value::as_str)
            .filter(|k| matches!(*k, "file" | "userInfo"))?;
        let bytes_transferred = parse_safe_non_negative_int(row.get("bytesTransferred"))?;
        let total_bytes = parse_safe_non_negative_int(row.get("totalBytes"))?;
        clean_transfers.push(json!({
            "transferId": transfer_id,
            "communicationId": comm_id,
            "direction": direction,
            "kind": kind,
            "bytesTransferred": bytes_transferred,
            "totalBytes": total_bytes,
        }));
    }

    Some(json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": revision,
        "observedAt": observed_at,
        "daemonReady": daemon_ready,
        "firstUnlocked": first_unlocked,
        "reachableApps": clean_reachable,
        "discoveredApps": clean_discovered,
        "activeTransfers": clean_transfers,
    }))
}

pub(crate) fn parse_watch_connectivity_event_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: &str,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_CONNECTIVITY_MAX_EVENT_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_epoch)?;
    let event_id = map
        .get("eventId")
        .and_then(Value::as_str)
        .filter(|s| token(s))?;
    let comm_id = map
        .get("communicationId")
        .and_then(Value::as_str)
        .filter(|b| is_valid_wc_bundle_id(b))?;
    let channel = map
        .get("channel")
        .and_then(Value::as_str)
        .filter(|c| WATCH_CONNECTIVITY_CHANNELS.contains(c))?;
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;

    let mut projected = serde_json::Map::with_capacity(16);
    projected.insert("version".into(), json!(1));
    projected.insert("pair".into(), json!(pair));
    projected.insert("epoch".into(), json!(epoch));
    projected.insert("eventId".into(), json!(event_id));
    projected.insert("communicationId".into(), json!(comm_id));
    projected.insert("channel".into(), json!(channel));
    projected.insert("observedAt".into(), json!(observed_at));

    if let Some(req_id) = map.get("requestId").filter(|v| !v.is_null()) {
        let s = req_id.as_str().filter(|id| is_safe_wc_request_id(id))?;
        projected.insert("requestId".into(), json!(s));
    }
    if let Some(expects) = map.get("expectsReply").filter(|v| !v.is_null()) {
        projected.insert("expectsReply".into(), json!(expects.as_bool()?));
    }
    if let Some(dict_msg) = map.get("dictionaryMessage").filter(|v| !v.is_null()) {
        projected.insert("dictionaryMessage".into(), json!(dict_msg.as_bool()?));
    }
    if let Some(payload) = map.get("payloadB64").filter(|v| !v.is_null()) {
        let s = payload.as_str().filter(|p| p.len() <= 90_112)?;
        projected.insert("payloadB64".into(), json!(s));
    }
    if let Some(staged_path) = map.get("stagedFilePath").filter(|v| !v.is_null()) {
        let s = staged_path.as_str().filter(|p| is_safe_wc_relative_path(p))?;
        projected.insert("stagedFilePath".into(), json!(s));
    }
    if let Some(staged_sha) = map.get("stagedSha256").filter(|v| !v.is_null()) {
        let s = staged_sha.as_str().filter(|h| valid_sha256_hex(h))?;
        projected.insert("stagedSha256".into(), json!(s));
    }
    if let Some(file_name) = map.get("fileName").filter(|v| !v.is_null()) {
        let s = file_name.as_str().and_then(sanitize_file_name)?;
        projected.insert("fileName".into(), json!(s));
    }
    if let Some(meta_b64) = map.get("metadataB64").filter(|v| !v.is_null()) {
        let s = meta_b64.as_str().filter(|m| m.len() <= 45_056)?;
        projected.insert("metadataB64".into(), json!(s));
    }
    if let Some(reachable) = map.get("reachable").filter(|v| !v.is_null()) {
        projected.insert("reachable".into(), json!(reachable.as_bool()?));
    }
    if let Some(code) = map.get("errorCode").filter(|v| !v.is_null()) {
        let n = code.as_i64().filter(|&c| is_valid_wc_error_code(c))?;
        projected.insert("errorCode".into(), json!(n));
    }
    Some(Value::Object(projected))
}

#[cfg(test)]
#[path = "state_tests.rs"]
mod tests;
