//! M1–M5 Watch app ecosystem constants, validators, state observers, and JSON parsers.

use super::{ObserveSideEffects, State, token};
use crate::{
    watch_connectivity::{
        is_safe_wc_request_id, is_valid_wc_bundle_id, is_valid_wc_error_code, sanitize_file_name,
    },
    watch_settings::MAX_EPOCH_MS,
};
use serde_json::{Value, json};
use std::collections::HashSet;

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

impl State {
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

    pub(super) fn observe_app_ecosystem_line(
        &mut self,
        line: &str,
        side_effects: &mut ObserveSideEffects,
    ) -> bool {
        if line.starts_with("BRIDGE_WC_V1:") || line.starts_with("BRIDGE_WC_EVENT_V1:") {
            return true; // Defensive fence: raw WatchConnectivity envelopes are never logged.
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
            return true; // WatchConnectivity snapshots are never logged to the journal.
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
            return true; // WatchConnectivity plugin events are never logged or stored in journal.
        }
        if line.starts_with("BRIDGE_APP_INSTALL_V1:") {
            return true; // Defensive fence: raw app install progress envelopes are never logged.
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
            return true;
        }
        if line.starts_with("BRIDGE_PROFILES_V1:") {
            return true; // Defensive fence: raw provisioning profile snapshots are never logged.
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
            return true;
        }
        if line.starts_with("BRIDGE_APP_PREFS_V1:") {
            return true; // Defensive fence: raw app preference snapshots are never logged to the journal.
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
            return true;
        }
        if line.starts_with("BRIDGE_STORAGE_V1:") {
            return true; // Defensive fence: raw storage snapshots are never logged to the journal.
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
            return true;
        }
        if line.starts_with("BRIDGE_APPS_V1:") {
            return true; // Defensive fence: raw app catalogs are never logged to the journal.
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_APPS_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_apps_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self.watch_apps_revision.is_none_or(|prev| next_rev >= prev) {
                    self.set_watch_apps(projected);
                    self.pending_initial_apps_epoch = None;
                }
            }
            return true;
        }
        false
    }
}

struct WatchV1Envelope {
    map: serde_json::Map<String, Value>,
    pair: String,
    epoch: String,
    revision: i64,
    observed_at: i64,
}

fn parse_watch_v1_envelope(
    raw: &str,
    max_bytes: usize,
    reject_control_chars: bool,
    safe_int_revision: bool,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<WatchV1Envelope> {
    if raw.len() > max_bytes
        || (reject_control_chars && (raw.is_empty() || raw.chars().any(char::is_control)))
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
        .filter(|s| token(s) && *s == expected_pair)?
        .to_owned();
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| token(s) && expected_epoch.is_none_or(|expected| *s == expected))?
        .to_owned();
    let revision = if safe_int_revision {
        parse_safe_non_negative_int(map.get("revision"))?
    } else {
        map.get("revision")
            .and_then(Value::as_i64)
            .filter(|&v| v >= 0)?
    };
    let observed_at = map
        .get("observedAt")
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))?;
    Some(WatchV1Envelope {
        map,
        pair,
        epoch,
        revision,
        observed_at,
    })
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

fn parse_localized_names(
    value: Option<&Value>,
) -> Result<Option<serde_json::Map<String, Value>>, ()> {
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

fn parse_error_code_value(value: Option<&Value>) -> Result<Option<Value>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Number(n)) => {
            let code = n
                .as_i64()
                .filter(|&v| {
                    (-WATCH_STORAGE_MAX_SAFE_INT..=WATCH_STORAGE_MAX_SAFE_INT).contains(&v)
                })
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

pub(crate) fn parse_watch_apps_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_APPS_MAX_JSON_BYTES,
        false,
        false,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
    projected.insert("pair".into(), Value::String(env.pair));
    projected.insert("epoch".into(), Value::String(env.epoch));
    projected.insert("revision".into(), json!(env.revision));
    projected.insert("observedAt".into(), json!(env.observed_at));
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

pub(crate) fn parse_watch_storage_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_STORAGE_MAX_JSON_BYTES,
        false,
        true,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
            let code = err.get("code").and_then(Value::as_i64).filter(|&v| {
                (-WATCH_STORAGE_MAX_SAFE_INT..=WATCH_STORAGE_MAX_SAFE_INT).contains(&v)
            })?;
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
    projected.insert("pair".into(), Value::String(env.pair));
    projected.insert("epoch".into(), Value::String(env.epoch));
    projected.insert("revision".into(), json!(env.revision));
    projected.insert("observedAt".into(), json!(env.observed_at));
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
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_APP_PREFS_MAX_JSON_BYTES,
        true,
        true,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
                let secs = v.as_i64().filter(|&n| {
                    n == -1 || (0..=WATCH_APP_PREFS_MAX_RETURN_TIMEOUT).contains(&n)
                })?;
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
    projected.insert("pair".into(), Value::String(env.pair));
    projected.insert("epoch".into(), Value::String(env.epoch));
    projected.insert("revision".into(), json!(env.revision));
    projected.insert("observedAt".into(), json!(env.observed_at));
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

pub(crate) fn parse_watch_app_install_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_APP_INSTALL_MAX_JSON_BYTES,
        true,
        true,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
    projected.insert("pair".into(), Value::String(env.pair));
    projected.insert("epoch".into(), Value::String(env.epoch));
    projected.insert("revision".into(), json!(env.revision));
    projected.insert("observedAt".into(), json!(env.observed_at));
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
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_PROFILES_MAX_JSON_BYTES,
        true,
        true,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
    projected.insert("pair".into(), Value::String(env.pair));
    projected.insert("epoch".into(), Value::String(env.epoch));
    projected.insert("revision".into(), json!(env.revision));
    projected.insert("observedAt".into(), json!(env.observed_at));
    projected.insert("canManage".into(), json!(can_manage));
    projected.insert("profiles".into(), Value::Array(clean_profiles));
    if let Some(err) = clean_last_error {
        projected.insert("lastError".into(), err);
    }
    Some(Value::Object(projected))
}

pub(crate) fn parse_watch_connectivity_state_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let env = parse_watch_v1_envelope(
        raw,
        WATCH_CONNECTIVITY_MAX_STATE_JSON_BYTES,
        true,
        true,
        expected_pair,
        expected_epoch,
    )?;
    let map = &env.map;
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
        "pair": env.pair,
        "epoch": env.epoch,
        "revision": env.revision,
        "observedAt": env.observed_at,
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
