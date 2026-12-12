//! Observed Linux session facts; no child process or controller ownership.
use crate::watch_settings::{
    LEGACY_NOTIFICATION_SETTINGS, MAX_EPOCH_MS, StoredWatchSetting, WATCH_SETTINGS_JSON_MAX_BYTES,
    WatchSettingOrigin, WatchSettingSpec, WatchSettingValue, find_spec,
    source_timestamp_to_unix_ms,
};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, VecDeque},
    time::Instant,
};

const JOURNAL_MAX_LINES: usize = 200;
const NOTIFICATION_EVENT_MAX_ITEMS: usize = 20;
const OPERATION_STATUS_MAX_ITEMS: usize = 64;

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
    pub(crate) update: Option<watch_core::update::Observation>,
    pub(crate) about: Option<serde_json::Map<String, Value>>,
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
            update: None,
            about: None,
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
            le_link_summary: None,
            error: None,
            journal: VecDeque::new(),
        }
    }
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
    pub(crate) fn clear_notification_state(&mut self) {
        self.notification_diagnostics.clear();
        self.last_lights_observed_ms = None;
        self.last_lights_played = None;
        self.recent_bulletin_actions.clear();
        self.recent_bulletin_settings.clear();
        self.operation_statuses.clear();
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
        self.clear_notification_state();
        self.activation_challenge = None;
        self.pending_initial_about_epoch = None;
    }

    pub(crate) fn begin_stop(&mut self) {
        self.phase = "DISCONNECTING".into();
        self.ready = false;
        self.ids_ready = false;
        self.about = None;
        self.clear_notification_state();
        self.activation_challenge = None;
        self.pending_initial_about_epoch = None;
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
    pub(crate) fn observe(&mut self, line: &str) {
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
            self.transport_epoch = Some(epoch.to_owned());
            if self.ready && self.about.is_none() {
                self.pending_initial_about_epoch = Some(epoch.to_owned());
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
                    "status": status,
                }));
                while self.operation_statuses.len() > OPERATION_STATUS_MAX_ITEMS {
                    self.operation_statuses.pop_front();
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
            if self.pair_id.as_deref().is_some_and(|prev| prev != pair) {
                self.clear_watch_settings();
            }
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
            self.clear_notification_state();
            self.pending_initial_about_epoch = None;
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
            self.update = None;
            self.about = None;
            self.clear_notification_state();
            self.activation_challenge = None;
            self.pending_initial_about_epoch = None;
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
        if line.contains("IDSBTLink REOPENED:") || line.contains("PAIRED RECONNECT PASS:") {
            if ["CONNECTING", "PAIRING_SECURITY", "RECONNECTING"].contains(&self.phase.as_str()) {
                self.phase = "CONFIGURING".into();
            }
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

#[cfg(test)]
mod tests {
    #[test]
    fn accepts_every_field_the_protocol_publishes() {
        let json = r#"{"pairId":"11111111-1111-4111-8111-111111111111","epoch":"22222222-2222-4222-8222-222222222222","known":true,"phase":"AVAILABLE","observedAt":1,"installAttempted":false,"scanCompleted":false,"targetVersion":"10.6.2","targetBuild":"21U594","installedVersion":"10.3.1","installedBuild":"21S651","downloadBytes":1,"requiredSpaceBytes":2,"progress":null,"stalled":false,"termsAccepted":false,"termsAvailable":true,"termsRequests":0,"errorCode":null,"errorDomain":null,"errorDiagnostic":null}"#;
        let state: watch_core::update::Observation = serde_json::from_str(json).unwrap();
        assert!(state.valid() && state.terms_available);
    }
    use super::*;
    #[test]
    fn ota_observations_are_owned_by_both_pair_and_transport_epoch() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let mut state = State {
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            ..State::default()
        };
        state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
        let observation = json!({"pairId":pair,"epoch":epoch,"known":true,"phase":"AVAILABLE",
            "observedAt":100000,"scanCompleted":true,"installAttempted":false,
            "installedVersion":"26.2","installedBuild":"23S303","targetVersion":"27.0.1",
            "targetBuild":"24R365","downloadBytes":null,"requiredSpaceBytes":null,"progress":null,
            "stalled":false,"termsAccepted":true,"errorCode":null});
        let publish = |value: &Value| format!("WATCH_UPDATE_V1:{value}");
        let before = state.journal.len();
        state.observe(&publish(&observation));
        assert_eq!(
            state.update.as_ref().unwrap().phase,
            watch_core::update::Phase::Available
        );
        assert_eq!(state.journal.len(), before);
        for field in ["pairId", "epoch"] {
            let mut foreign = observation.clone();
            foreign[field] = json!("33333333-3333-4333-8333-333333333333");
            foreign["targetBuild"] = json!("24R366");
            state.observe(&publish(&foreign));
            assert_eq!(
                state.update.as_ref().unwrap().target_build.as_deref(),
                Some("24R365")
            );
        }
        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(state.update.is_none());
        state.observe(&publish(&observation));
        assert!(state.update.is_none());
    }
    #[test]
    fn native_transport_failure_keeps_its_cause_after_worker_exit() {
        let mut state = State::default();
        state.observe(
            "[WatchHal] [T+123ms] WINDOWS HCI FAILED: USB HCI ACL read endpoint 0x82: IO error",
        );
        state.observe("[WatchHal] WINDOWS SESSION FAILED: Broken pipe");
        assert_eq!(state.phase, "FAILED");
        assert!(state.error.as_deref().unwrap().contains("endpoint 0x82"));
        assert!(!state.ready);
    }
    #[test]
    fn late_events_cannot_revive_stopped_or_failed_sessions() {
        for failure in [false, true] {
            let mut state = State {
                ready: true,
                ids_ready: true,
                verified: true,
                activated: true,
                pair_id: Some("4a8c08cd-7bdb-5718-b9f6-316651d517b5".into()),
                ..State::default()
            };
            if failure {
                state.observe("LINUX_OUTPUT_FAILED");
            } else {
                state.begin_stop();
            }
            let phase = state.phase.clone();
            state.observe("OPERATIONAL IDS READY: same activated pair;");
            state.observe("EVENT:SETUP_COMPLETE:operational");
            state.observe("BRIDGE_TRANSPORT_V1:DOWN");
            assert_eq!(state.phase, phase);
            assert!(!state.ready && !state.ids_ready);
            assert!(state.verified && state.activated);
        }
    }
    #[test]
    fn setup_failure_clears_live_readiness() {
        let mut state = State {
            ready: true,
            ids_ready: true,
            ..State::default()
        };
        state.observe("WATCH_SETUP_PHASE_V1:FAILED");
        assert_eq!(state.phase, "FAILED");
        assert!(!state.ready && !state.ids_ready);
        assert!(state.error.is_some());
    }
    #[test]
    fn stored_pair_is_visible_but_does_not_claim_a_live_connection() {
        let directory =
            std::env::temp_dir().join(format!("watch-public-pair-{}", std::process::id()));
        std::fs::create_dir_all(directory.join("identity")).unwrap();
        std::fs::write(directory.join("identity/pair-public.json"), br#"{"pairId":"4a8c08cd-7bdb-5718-b9f6-316651d517b5","productType":"Watch7,5","activationConfirmed":true,"protocolVerified":false}"#).unwrap();
        let mut state = State::default();
        state.restore_public_pair(&directory);
        assert!(state.pair_id.is_some());
        assert!(state.activated);
        assert!(!state.verified);
        assert!(!state.ready);
        std::fs::remove_dir_all(directory).unwrap();
    }
    #[test]
    fn packet_noise_does_not_erase_activation_rejection() {
        let mut state = State::default();
        state.observe("PBBRIDGE ACTIVATION FAILED RX: Invalid activation signature");
        for _ in 0..100 {
            state.observe("[ERTM TX] RR: reqSeq=11");
        }
        assert_eq!(state.phase, "ACTIVATION_REJECTED");
        assert!(state.error.is_some());
        assert_eq!(state.journal.len(), 1);
        assert!(!state.ready);
    }
    #[test]
    fn operational_link_loss_clears_readiness_but_keeps_the_confirmed_pair() {
        let mut state = State {
            verified: true,
            activated: true,
            pair_id: Some("4a8c08cd-7bdb-5718-b9f6-316651d517b5".into()),
            ..State::default()
        };
        state.observe(
            "OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled.",
        );
        assert!(state.ready);
        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(!state.ready);
        assert!(state.verified);
        assert!(state.pair_id.is_some());
        assert_eq!(state.phase, "RECONNECTING");
    }
    #[test]
    fn sent_sync_and_activation_never_create_a_ready_watch() {
        let mut state = State::default();
        state.observe("WATCH_SETUP_PHASE_V1:ACTIVATED");
        state.observe("WATCH_SETUP_PHASE_V1:WAITING_FOR_WATCH");
        state.observe("EVENT:SETUP_COMPLETE:operational");
        assert!(state.activated);
        assert!(!state.ready);
        state.observe("LINUX_PAIR_ID_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5");
        state.observe("EVENT:SETUP_COMPLETE:operational");
        assert!(state.ready);
    }
    #[test]
    fn stale_discovery_and_private_envelopes_are_rejected() {
        let mut state = State::default();
        state.observe("WATCH_DISCOVERED_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5:Watch7,5:26.2:-40");
        assert!(state.devices.is_empty());
        state.phase = "DISCOVERING".into();
        state.observe("WATCH_DISCOVERED_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5:Watch7,5:26.2:-40");
        assert_eq!(state.devices.len(), 1);
        state.observe("BOND_SECRET_V1:private");
        assert_eq!(state.phase, "FAILED");
        assert!(!state.journal.iter().any(|line| line.contains("private")));
    }

    #[test]
    fn base64_codec_roundtrips_and_rejects_malformed_input() {
        for sample in [b"".as_slice(), b"a", b"ab", b"abc", b"apple@icloud.com", b"\x00\xff\x7f"] {
            let encoded = crate::b64::encode(sample);
            assert_eq!(crate::b64::decode(&encoded).as_deref(), Some(sample));
        }
        for bad in ["abc", "ab=c", "====", "YWJj====", "Zm9*", "Z==="] {
            assert!(crate::b64::decode(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn activation_challenge_and_alert_update_phase_without_leaking_secrets() {
        let mut state = State::default();
        let account_b64 = crate::b64::encode(b"owner@example.com");
        state.observe(&format!(
            "ACTIVATION-CHALLENGE-V1:7:FMIPLock:{account_b64}:login,password:retry"
        ));
        assert_eq!(state.phase, "ACTIVATION_INPUT");
        let ch = state.activation_challenge.as_ref().unwrap();
        assert_eq!(ch.id, 7);
        assert_eq!(ch.fields, vec!["login", "password"]);
        assert!(ch.message.contains("rejected the previous attempt"));
        assert!(!state.journal.iter().any(|l| l.contains(&account_b64)));

        let title_b64 = crate::b64::encode("Activation Alert".as_bytes());
        let msg_b64 = crate::b64::encode("Unlock on iCloud".as_bytes());
        state.observe(&format!("ACTIVATION-ALERT-V1:9:{title_b64}:{msg_b64}"));
        let alert = state.activation_challenge.as_ref().unwrap();
        assert_eq!(alert.id, 9);
        assert_eq!(alert.title, "Activation Alert");
        assert_eq!(alert.message, "Unlock on iCloud");
        assert!(alert.fields.is_empty());

        state.observe("WATCH_SETUP_PHASE_V1:ACTIVATED");
        assert!(state.activation_challenge.is_none());
    }

    #[test]
    fn desktop_about_and_settings_require_ready_and_settings_persist_until_pair_change() {
        let mut state = State::default();
        let about_line = r#"DESKTOP_ABOUT_V1:{"observedAt":1750000000123,"batteryLevel":84,"isCharging":true,"chargingObserved":true,"availableStorageBytes":123456,"numberOfApps":5,"numberOfSongs":2,"numberOfPhotos":10,"purgeableSpaceBytes":100,"userDeletableSpaceBytes":50}"#;
        let settings_line = r#"DESKTOP_WATCH_SETTINGS_V1:{"RIGHT_WRIST":{"value":true,"observedAt":1750000000500}}"#;
        state.observe(about_line);
        state.observe(settings_line);
        assert!(state.about.is_none() && state.watch_settings.is_empty());

        state.pair_id = Some("11111111-1111-4111-8111-111111111111".into());
        state.ready = true;
        state.observe(about_line);
        state.observe(settings_line);
        assert_eq!(
            state.about.as_ref().unwrap().get("batteryLevel").and_then(Value::as_i64),
            Some(84)
        );
        assert_eq!(
            state
                .watch_settings
                .get("RIGHT_WRIST")
                .and_then(|s| s.value.as_ref())
                .and_then(WatchSettingValue::as_bool),
            Some(true)
        );

        // Transient link loss clears ephemeral About telemetry but preserves Watch settings.
        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(state.about.is_none());
        assert_eq!(
            state
                .watch_settings
                .get("RIGHT_WRIST")
                .and_then(|s| s.value.as_ref())
                .and_then(WatchSettingValue::as_bool),
            Some(true)
        );

        // Switching to a different pairId clears previous pair's Watch settings.
        state.observe("LINUX_PAIR_ID_V1:22222222-2222-4222-8222-222222222222");
        assert!(state.watch_settings.is_empty());
    }

    #[test]
    fn journal_retains_200_lines_and_le_link_summary_survives_failure() {
        let mut state = State::default();
        state.observe(
            "[WatchHal] [T+100ms] LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B).",
        );
        assert_eq!(
            state.le_link_summary.as_deref(),
            Some(
                "LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B)."
            )
        );
        for index in 0..240 {
            state.observe(&format!("[WatchHal] diagnostic line {index}"));
        }
        assert_eq!(state.journal.len(), JOURNAL_MAX_LINES);
        assert!(state.journal.back().unwrap().contains("diagnostic line 239"));
        state.observe("[WatchHal] WINDOWS SESSION FAILED: SMP Pairing Response timed out after 20000 ms");
        assert_eq!(state.phase, "FAILED");
        assert!(
            state
                .le_link_summary
                .as_deref()
                .is_some_and(|summary| summary.contains("tx=251B,rx=251B"))
        );

        let mut skipped = State::default();
        skipped.observe(
            "[WatchHal] [T+50ms] LE LINK NEGOTIATION SKIPPED: handle=0x0040 localControllerEdl=false localController2mPhy=false.",
        );
        assert_eq!(
            skipped.le_link_summary.as_deref(),
            Some(
                "LE LINK NEGOTIATION SKIPPED: handle=0x0040 localControllerEdl=false localController2mPhy=false."
            )
        );
        skipped.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(skipped.le_link_summary.is_none());
    }

    #[test]
    fn discovery_v2_parses_s1_to_s4_including_legacy_without_product_type() {
        let mut state = State {
            phase: "DISCOVERING".into(),
            ..State::default()
        };
        let t4 = "11111111-1111-4111-8111-111111111111";
        let t3 = "22222222-2222-4222-8222-222222222222";
        let t2 = "33333333-3333-4333-8333-333333333333";
        let t1 = "44444444-4444-4444-8444-444444444444";

        state.observe(&format!(
            "[WatchHal] [T+00123ms|Δ0012ms] WATCH_DISCOVERED_V2:{{\"token\":\"{t4}\",\"productType\":\"Watch7,1\",\"displayName\":\"Watch7,1\",\"watchOs\":\"11.2\",\"rssi\":-48,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
        ));
        state.observe(&format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{t3}\",\"displayName\":\"Apple Watch (Legacy S3)\",\"watchOs\":\"watchOS 6-9\",\"rssi\":-55,\"strategy\":3,\"authStyles\":[\"PIN\",\"OOB_KEY\"]}}"
        ));
        state.observe(&format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{t2}\",\"displayName\":\"Apple Watch (Legacy S2)\",\"rssi\":-60,\"strategy\":2,\"experimental\":true,\"authStyles\":[\"NUMERIC_COMPARISON\"]}}"
        ));
        state.observe(&format!(
            "[WatchHal] [T+00200ms|Δ0015ms] WATCH_DISCOVERED_V2:{{\"token\":\"{t1}\",\"displayName\":\"Apple Watch (Legacy S1)\",\"rssi\":-65,\"strategy\":1}}"
        ));

        assert_eq!(state.devices.len(), 4);
        assert_eq!(state.devices[0].value["id"], t4);
        assert_eq!(state.devices[0].value["strategy"], 4);
        assert_eq!(state.devices[0].value["experimental"], false);
        assert_eq!(state.devices[0].value["authStyles"], json!(["PIN", "OPTICAL"]));
        assert_eq!(state.devices[0].value["productType"], "Watch7,1");

        assert_eq!(state.devices[1].value["strategy"], 3);
        assert_eq!(state.devices[1].value["experimental"], true);
        assert!(state.devices[1].value["productType"].is_null());
        assert_eq!(state.devices[1].value["authStyles"], json!(["PIN", "OOB_KEY"]));

        assert_eq!(state.devices[2].value["strategy"], 2);
        assert_eq!(state.devices[2].value["experimental"], true);
        assert_eq!(
            state.devices[2].value["authStyles"],
            json!(["NUMERIC_COMPARISON"])
        );

        assert_eq!(state.devices[3].value["id"], t1);
        assert_eq!(state.devices[3].value["displayName"], "Apple Watch (Legacy S1)");
        assert_eq!(state.devices[3].value["name"], "Apple Watch (Legacy S1)");
        assert_eq!(state.devices[3].value["strategy"], 1);
        assert_eq!(state.devices[3].value["experimental"], true);
        assert_eq!(state.devices[3].value["authStyles"], json!(["PIN"]));
        assert!(state.devices[3].value["productType"].is_null());
        assert!(state.devices[3].value["watchOs"].is_null());
    }

    #[test]
    fn discovery_v1_and_v2_deduplicate_without_erasing_v2_metadata() {
        let mut state = State {
            phase: "DISCOVERING".into(),
            ..State::default()
        };
        let t_v2_first = "11111111-1111-4111-8111-111111111111";
        let t_v1_first = "22222222-2222-4222-8222-222222222222";

        state.observe(&format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{t_v2_first}\",\"productType\":\"Watch7,5\",\"displayName\":\"Apple Watch Ultra 2\",\"watchOs\":\"11.4\",\"rssi\":-50,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
        ));
        state.observe(&format!(
            "[WatchHal] [T+10ms|Δ1ms] WATCH_DISCOVERED_V1:{t_v2_first}:Watch7,5:26.2:-37"
        ));
        assert_eq!(state.devices.len(), 1);
        assert_eq!(state.devices[0].value["rssi"], -37);
        assert_eq!(state.devices[0].value["displayName"], "Apple Watch Ultra 2");
        assert_eq!(state.devices[0].value["strategy"], 4);
        assert_eq!(state.devices[0].value["experimental"], false);
        assert_eq!(state.devices[0].value["authStyles"], json!(["PIN", "OPTICAL"]));

        state.observe(&format!(
            "WATCH_DISCOVERED_V1:{t_v1_first}:Watch6,10:10.6:-58"
        ));
        assert_eq!(state.devices.len(), 2);
        assert_eq!(state.devices[1].value["strategy"], 4);
        assert_eq!(state.devices[1].value["experimental"], false);
        assert_eq!(state.devices[1].value["displayName"], "Watch6,10");

        state.observe(&format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{t_v1_first}\",\"productType\":\"Watch6,10\",\"displayName\":\"Apple Watch SE\",\"watchOs\":\"10.6\",\"rssi\":-44,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
        ));
        assert_eq!(state.devices.len(), 2);
        assert_eq!(state.devices[1].value["rssi"], -44);
        assert_eq!(state.devices[1].value["displayName"], "Apple Watch SE");
        assert_eq!(state.devices[1].value["authStyles"], json!(["PIN", "OPTICAL"]));
    }

    #[test]
    fn discovery_v2_rejects_oversized_malformed_and_invalid_fields() {
        let valid = "11111111-1111-4111-8111-111111111111";
        let mut idle = State::default();
        idle.observe(&format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"Watch7,5\",\"rssi\":-40,\"strategy\":4}}"
        ));
        assert!(idle.devices.is_empty());

        let mut state = State {
            phase: "DISCOVERING".into(),
            ..State::default()
        };
        let oversized_name = "A".repeat(480);
        let oversized_line = format!(
            "WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"{oversized_name}\",\"rssi\":-40,\"strategy\":4}}"
        );
        assert!(oversized_line.len() - "WATCH_DISCOVERED_V2:".len() > 512);

        let too_long_display = "A".repeat(81);
        let too_long_meta = "Watch".to_string() + &"1".repeat(44);
        assert_eq!(too_long_meta.len(), 49);

        for invalid in [
            oversized_line,
            "WATCH_DISCOVERED_V2:not-json".to_owned(),
            "WATCH_DISCOVERED_V2:[]".to_owned(),
            "WATCH_DISCOVERED_V2:{\"token\":\"bad-uuid\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4}".to_owned(),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"   \",\"rssi\":-40,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"{too_long_display}\",\"rssi\":-40,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"productType\":\"{too_long_meta}\",\"rssi\":-40,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"watchOs\":\"{too_long_meta}\",\"rssi\":-40,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-128,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":21,\"strategy\":4}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":0}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":5}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4,\"experimental\":\"no\"}}"),
            format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4,\"authStyles\":[\"BAD_STYLE\"]}}"),
        ] {
            state.observe(&invalid);
            assert!(state.devices.is_empty(), "expected rejection for {invalid}");
        }
    }

    #[test]
    fn restore_public_pair_reads_pairing_strategy_and_legacy_product_type() {
        let dir = std::env::temp_dir().join(format!(
            "watch-public-pair-strategy-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("identity")).unwrap();
        let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";

        std::fs::write(
            dir.join("identity/pair-public.json"),
            format!(
                r#"{{"pairId":"{pair}","productType":"Watch7,5","activationConfirmed":true,"protocolVerified":true}}"#
            ),
        )
        .unwrap();
        let mut defaulted = State::default();
        defaulted.restore_public_pair(&dir);
        assert_eq!(defaulted.pairing_strategy, Some(4));
        assert_eq!(defaulted.product.as_deref(), Some("Watch7,5"));

        std::fs::write(
            dir.join("identity/pair-public.json"),
            format!(
                r#"{{"pairId":"{pair}","productType":"Apple Watch (Legacy S1)","pairingStrategy":1,"activationConfirmed":true,"ownerConfirmed":true}}"#
            ),
        )
        .unwrap();
        let mut legacy = State::default();
        legacy.restore_public_pair(&dir);
        assert_eq!(legacy.pairing_strategy, Some(1));
        assert_eq!(legacy.product.as_deref(), Some("Apple Watch (Legacy S1)"));
        assert!(legacy.verified);

        let too_long_product = "Apple Watch ".to_string() + &"X".repeat(37);
        assert_eq!(too_long_product.len(), 49);
        std::fs::write(
            dir.join("identity/pair-public.json"),
            format!(
                r#"{{"pairId":"{pair}","productType":"{too_long_product}","pairingStrategy":9}}"#
            ),
        )
        .unwrap();
        let mut invalid = State::default();
        invalid.restore_public_pair(&dir);
        assert_eq!(invalid.pair_id.as_deref(), Some(pair));
        assert_eq!(invalid.pairing_strategy, None);
        assert_eq!(invalid.product, None);

        std::fs::write(
            dir.join("identity/pair-public.json"),
            format!(
                r#"{{"pairId":"{pair}","productType":"Series 2 Custom","pairingStrategy":2,"activationConfirmed":true,"ownerConfirmed":true}}"#
            ),
        )
        .unwrap();
        let mut custom_legacy = State::default();
        custom_legacy.restore_public_pair(&dir);
        assert_eq!(custom_legacy.pair_id.as_deref(), Some(pair));
        assert_eq!(custom_legacy.pairing_strategy, Some(2));
        assert_eq!(custom_legacy.product.as_deref(), Some("Series 2 Custom"));

        std::fs::write(
            dir.join("identity/pair-public.json"),
            format!(
                r#"{{"pairId":"{pair}","pairingStrategy":1,"activationConfirmed":true,"ownerConfirmed":true}}"#
            ),
        )
        .unwrap();
        let mut absent_product = State::default();
        absent_product.restore_public_pair(&dir);
        assert_eq!(absent_product.pair_id.as_deref(), Some(pair));
        assert_eq!(absent_product.pairing_strategy, Some(1));
        assert_eq!(absent_product.product, None);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn pairing_strategy_marker_and_legacy_pin_prompt_update_state() {
        let mut state = State::default();
        assert_eq!(state.pairing_strategy, None);

        state.observe("PAIRING_STRATEGY_V1:3");
        assert_eq!(state.pairing_strategy, Some(3));
        state.observe("[WatchHal] [T+10ms|Δ1ms] PAIRING_STRATEGY_V1:2");
        assert_eq!(state.pairing_strategy, Some(2));
        state.observe("PAIRING_STRATEGY_V1:5");
        state.observe("PAIRING_STRATEGY_V1:0");
        assert_eq!(state.pairing_strategy, Some(2));

        state.observe("PIN_REQUIRED: enter the six-digit code shown by the Watch");
        assert_eq!(state.phase, "PIN_REQUIRED");
        state.phase = "PAIRING_SECURITY".into();
        state.observe("PIN_REQUIRED: [EXPERIMENTAL] enter Watch PIN");
        assert_eq!(state.phase, "PIN_REQUIRED");
        state.phase = "PAIRING_SECURITY".into();
        state.observe("LEGACY_PIN_PROMPT_V1: [EXPERIMENTAL] Enter 6-digit passcode shown on Apple Watch via PIN:XXXXXX.");
        assert_eq!(state.phase, "PIN_REQUIRED");
    }

    #[test]
    fn legacy_ids_bt_link_utun_milestones_advance_phase_and_model_without_faking_ready() {
        let mut state = State {
            phase: "PAIRING_SECURITY".into(),
            ..State::default()
        };
        state.observe("PAIRING_STRATEGY_V1:2");
        state.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=Watch OS version=4.3.1 build=15T567 model=Watch3,1 ctrlVer=1 pairingProto=6 compat=1..6; payload bytes logged=false.",
        );
        state.observe("WATCH_SETUP_PHASE_V1:CONFIGURING");
        assert_eq!(state.pairing_strategy, Some(2));
        assert_eq!(state.product.as_deref(), Some("Watch3,1"));
        assert_eq!(state.phase, "CONFIGURING");
        assert!(!state.ids_ready);
        assert!(!state.ready);

        state.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink DATA CHANNEL READY: name=UTunDelivery-Default-Urgent-D localPort=1025 remotePort=4100 handshakeVer=1",
        );
        assert!(state.ids_ready);
        assert_eq!(state.phase, "IDS");
        assert!(!state.ready);
        assert!(!state.activated);
        assert!(!state.verified);

        let mut reconnect = State {
            phase: "CONNECTING".into(),
            ..State::default()
        };
        reconnect.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S2 localCID=0x0042 remoteCID=0x0104 fcs=false.",
        );
        assert_eq!(reconnect.phase, "CONFIGURING");
        assert!(!reconnect.ready);
    }

    #[test]
    fn verified_operational_legacy_s2_reconnect_reaches_operational_and_supports_software_update() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let mut state = State {
            phase: "RECONNECTING".into(),
            pair_id: Some(pair.into()),
            pairing_strategy: Some(2),
            verified: true,
            activated: true,
            ..State::default()
        };
        state.observe("PAIRING_STRATEGY_V1:2");
        state.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S2 localCID=0x0042 remoteCID=0x0404 fcs=false resumeSync=false.",
        );
        assert_eq!(state.phase, "CONFIGURING");
        assert!(!state.ready);

        state.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=Watch OS version=5.3 build=16U569 model=Watch3,4 ctrlVer=5 pairingProto=12 compat=0..12 capFlags=0xFF svcMin=7; payload bytes logged=false.",
        );
        assert_eq!(state.product.as_deref(), Some("Watch3,4"));
        state.observe(
            "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink DATA CHANNEL READY: name=UTunDelivery-Default-Urgent localPort=1025 remotePort=4100 handshakeVer=1",
        );
        state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
        state.observe(
            "[WatchHal] OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled.",
        );
        assert_eq!(state.phase, "OPERATIONAL");
        assert!(state.ready);
        assert!(state.ids_ready);
        assert_eq!(state.transport_epoch.as_deref(), Some(epoch));

        let ota_obs = json!({
            "pairId": pair,
            "epoch": epoch,
            "known": true,
            "phase": "AVAILABLE",
            "observedAt": 100000,
            "scanCompleted": true,
            "installAttempted": false,
            "installedVersion": "5.3",
            "installedBuild": "16U569",
            "targetVersion": "8.8.1",
            "targetBuild": "19U512",
            "downloadBytes": null,
            "requiredSpaceBytes": null,
            "progress": null,
            "stalled": false,
            "termsAccepted": false,
            "errorCode": null
        });
        state.observe(&format!("WATCH_UPDATE_V1:{ota_obs}"));
        assert_eq!(
            state.update.as_ref().unwrap().installed_build.as_deref(),
            Some("16U569")
        );
        assert_eq!(
            state.update.as_ref().unwrap().target_version.as_deref(),
            Some("8.8.1")
        );

        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(!state.ready);
        assert!(!state.ids_ready);
        assert!(state.transport_epoch.is_none());
        assert!(state.update.is_none());
        assert_eq!(state.phase, "RECONNECTING");
    }

    #[test]
    fn desktop_notification_events_enforce_readiness_privacy_and_clear_on_disconnect() {
        let mut state = State::default();
        let diag_line = r#"DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:{"lastLightsObservedMs":1750000010000,"lastLightsPlayed":true,"entries":[{"timestampMs":1750000010000,"sectionId":"11111111-2222-4333-8444-555555555555","kind":"REPLIED_FROM_WATCH","detailCode":"watch_reply"}]}"#;
        let action_line = r#"DESKTOP_BULLETIN_ACTION_V1:{"kind":"REPLY","sectionId":"com.whatsapp","publisherId":"11111111-2222-4333-8444-555555555555","replyText":"SUPER SECRET","hasReplyText":true,"timestampMs":1750000010000}"#;
        let settings_line = r#"DESKTOP_BULLETIN_SETTINGS_V1:{"kind":"SET_GROUPING","sectionId":"com.whatsapp","grouping":1,"timestampMs":1750000010000}"#;

        // Must ignore while not ready.
        state.observe(diag_line);
        state.observe(action_line);
        state.observe(settings_line);
        assert!(state.notification_diagnostics.is_empty());
        assert!(state.last_lights_observed_ms.is_none());
        assert!(state.recent_bulletin_actions.is_empty());
        assert!(state.recent_bulletin_settings.is_empty());

        state.ready = true;
        let before_journal = state.journal.len();
        state.observe(diag_line);
        state.observe(action_line);
        state.observe(settings_line);
        assert_eq!(state.journal.len(), before_journal);
        assert_eq!(state.last_lights_observed_ms, Some(1750000010000));
        assert_eq!(state.last_lights_played, Some(true));
        // UUID sectionId must be sanitized to "unknown".
        assert_eq!(state.notification_diagnostics[0]["sectionId"], "unknown");
        assert_eq!(state.notification_diagnostics[0]["kind"], "REPLIED_FROM_WATCH");
        // Action summary must strip replyText and publisherId UUID.
        let action_json = state.recent_bulletin_actions[0].to_string();
        assert!(!action_json.contains("SUPER SECRET"));
        assert!(!action_json.contains("11111111-2222"));
        assert_eq!(state.recent_bulletin_actions[0]["hasReplyText"], true);
        assert_eq!(state.recent_bulletin_settings[0]["grouping"], 1);

        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert!(state.notification_diagnostics.is_empty());
        assert!(state.last_lights_observed_ms.is_none());
        assert!(state.last_lights_played.is_none());
        assert!(state.recent_bulletin_actions.is_empty());
        assert!(state.recent_bulletin_settings.is_empty());
    }

    #[test]
    fn operation_statuses_validate_bound_ring_buffer_and_clear_on_le_acl_connected() {
        let mut state = State {
            ready: true,
            ids_ready: true,
            pending_initial_about_epoch: Some("22222222-2222-4222-8222-222222222222".into()),
            ..State::default()
        };
        state.observe(
            r#"DESKTOP_ABOUT_V1:{"observedAt":1750000000123,"batteryLevel":80}"#,
        );
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"NOTIFICATION_INDICATOR":{"value":false,"observedAt":1750000000200}}"#,
        );
        state.observe(
            r#"DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:{"lastLightsObservedMs":1750000010000,"lastLightsPlayed":true,"entries":[{"timestampMs":1750000010000,"sectionId":"com.whatsapp","kind":"LIGHTS_PLAYED","detailCode":"lights_played"}]}"#,
        );
        state.observe(
            r#"DESKTOP_BULLETIN_ACTION_V1:{"kind":"DISMISS","sectionId":"com.whatsapp","timestampMs":1750000010000}"#,
        );
        state.observe(
            r#"DESKTOP_BULLETIN_SETTINGS_V1:{"kind":"SET_SOUND","sectionId":"com.whatsapp","sound":0,"timestampMs":1750000010000}"#,
        );

        let before_journal = state.journal.len();
        // Reject malformed, uppercase UUID, unknown status, and oversized lines without polluting journal.
        for bad in [
            r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"BAD-UUID","status":"APP_ACK_RECEIVED"}"#,
            r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"11111111-2222-4333-8444-55555555555A","status":"APP_ACK_RECEIVED"}"#,
            r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"11111111-2222-4333-8444-555555555555","status":"BOGUS"}"#,
            "DESKTOP_OPERATION_STATUS_V1:not-json",
        ] {
            state.observe(bad);
        }
        assert!(state.operation_statuses.is_empty());
        assert_eq!(state.journal.len(), before_journal);

        // Fill beyond 64-entry ring cap and verify oldest entries roll off with monotonic seq.
        for i in 0..70u64 {
            let id = format!("11111111-2222-4333-8444-{i:012x}");
            state.observe(&format!(
                r#"DESKTOP_OPERATION_STATUS_V1:{{"requestId":"{id}","status":"APP_ACK_RECEIVED"}}"#
            ));
        }
        assert_eq!(state.journal.len(), before_journal);
        assert_eq!(state.operation_statuses.len(), OPERATION_STATUS_MAX_ITEMS);
        assert_eq!(state.operation_statuses.front().unwrap()["seq"], 7);
        assert_eq!(state.operation_statuses.back().unwrap()["seq"], 70);
        assert_eq!(
            state.operation_statuses.back().unwrap()["status"],
            "APP_ACK_RECEIVED"
        );

        // LE ACL CONNECTED: clears ephemeral telemetry/notification/operation state while preserving
        // pair-scoped watch settings and monotonic operation seq.
        state.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
        assert!(!state.ready);
        assert!(!state.ids_ready);
        assert_eq!(state.phase, "PAIRING_SECURITY");
        assert!(state.about.is_none());
        assert_eq!(
            state
                .watch_settings
                .get("NOTIFICATION_INDICATOR")
                .and_then(|s| s.value.as_ref())
                .and_then(WatchSettingValue::as_bool),
            Some(false)
        );
        assert!(state.pending_initial_about_epoch.is_none());
        assert!(state.notification_diagnostics.is_empty());
        assert!(state.last_lights_observed_ms.is_none());
        assert!(state.last_lights_played.is_none());
        assert!(state.recent_bulletin_actions.is_empty());
        assert!(state.recent_bulletin_settings.is_empty());
        assert!(state.operation_statuses.is_empty());

        // Subsequent operation status gets seq 71 (monotonic, never colliding with pre-reconnect seqs).
        state.observe(
            r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","status":"FAILED"}"#,
        );
        assert_eq!(state.operation_statuses.len(), 1);
        assert_eq!(state.operation_statuses[0]["seq"], 71);
        assert_eq!(state.operation_statuses[0]["status"], "FAILED");
    }

    #[test]
    fn desktop_watch_settings_v1_accepts_all_71_settings_over_4kib_tombstones_and_precedence() {
        let mut state = State {
            ready: true,
            pair_id: Some("11111111-1111-4111-8111-111111111111".into()),
            ..State::default()
        };

        // Build a full 71-setting payload (> 4096 bytes) covering every ValueType.
        let mut full = serde_json::Map::new();
        for (idx, spec) in crate::watch_settings::WATCH_SETTINGS.iter().enumerate() {
            let val = match spec.value_type {
                crate::watch_settings::WatchSettingValueType::Bool => json!(idx % 2 == 0),
                crate::watch_settings::WatchSettingValueType::Int(allowed) => json!(allowed[0]),
                crate::watch_settings::WatchSettingValueType::Float(min, _)
                | crate::watch_settings::WatchSettingValueType::Double(min, _) => json!(min),
                crate::watch_settings::WatchSettingValueType::String(allowed) => json!(allowed[0]),
            };
            full.insert(
                spec.name.to_owned(),
                json!({"value": val, "observedAt": 1_750_000_000_000_i64 + (idx as i64)}),
            );
        }
        let full_json = Value::Object(full).to_string();
        assert!(
            full_json.len() > 4096 && full_json.len() <= WATCH_SETTINGS_JSON_MAX_BYTES,
            "expected full 71-setting payload between 4096 and 32768 bytes, got {}",
            full_json.len()
        );
        let before_journal = state.journal.len();
        state.observe(&format!("DESKTOP_WATCH_SETTINGS_V1:{full_json}"));
        assert_eq!(state.watch_settings.len(), 71);
        assert_eq!(state.journal.len(), before_journal);
        assert_eq!(
            state.watch_settings["RETURN_TO_CLOCK"].value,
            Some(WatchSettingValue::Int(-1))
        );
        assert_eq!(
            state.watch_settings["TEXT_SIZE"].value,
            Some(WatchSettingValue::String("UICTContentSizeCategoryXS".into()))
        );
        assert_eq!(
            state.watch_settings["TAPTIC_TIME_SPEED"].value,
            Some(WatchSettingValue::Float(0.5))
        );

        // Oversized (> 32768 bytes) payload is rejected cleanly without mutating state.
        let padding = "A".repeat(WATCH_SETTINGS_JSON_MAX_BYTES);
        state.observe(&format!(
            "DESKTOP_WATCH_SETTINGS_V1:{{\"RIGHT_WRIST\":{{\"value\":false,\"observedAt\":1750000099999}},\"PAD\":\"{padding}\"}}"
        ));
        assert_eq!(
            state.watch_settings["RIGHT_WRIST"].value,
            Some(WatchSettingValue::Bool(true))
        );

        // Corrupt values fail closed per-entry without wiping valid siblings.
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":99,"observedAt":1750000005000},"DOUBLE_TAP_SMART_STACK_ACTION":{"value":0,"observedAt":1750000005000},"TEXT_SIZE":{"value":"UICTContentSizeCategoryM","observedAt":1750000005000},"WAKE_DURATION":{"value":70,"observedAt":1750000005000}}"#,
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].value,
            Some(WatchSettingValue::Int(0))
        );
        assert_eq!(
            state.watch_settings["DOUBLE_TAP_SMART_STACK_ACTION"].value,
            Some(WatchSettingValue::Int(1))
        );
        assert_eq!(
            state.watch_settings["TEXT_SIZE"].value,
            Some(WatchSettingValue::String("UICTContentSizeCategoryXS".into()))
        );
        assert_eq!(
            state.watch_settings["WAKE_DURATION"].value,
            Some(WatchSettingValue::Int(70))
        );

        // Phone write precedence: stale watch echo (< phone_write_ms) is ignored, newer wins.
        let brightness_spec = find_spec("BRIGHTNESS_LEVEL").unwrap();
        state.record_phone_watch_setting(brightness_spec, WatchSettingValue::Int(2), 1_750_000_010_000);
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000009999}}"#,
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].value,
            Some(WatchSettingValue::Int(2))
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].origin,
            WatchSettingOrigin::Phone
        );
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000010500}}"#,
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].value,
            Some(WatchSettingValue::Int(1))
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].origin,
            WatchSettingOrigin::Watch
        );

        // Tombstone (`"value": null`) clears value while keeping provenance and omits flat/legacy keys.
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"COVER_TO_MUTE":{"value":null,"observedAt":1750000020000}}"#,
        );
        let tomb = &state.watch_settings["COVER_TO_MUTE"];
        assert!(tomb.value.is_none());
        assert_eq!(tomb.origin, WatchSettingOrigin::Watch);
        assert_eq!(tomb.observed_at_ms, 1_750_000_020_000);

        let mut snap_obj = serde_json::Map::new();
        state.append_watch_settings_to_snapshot(&mut snap_obj);
        let nested = snap_obj["watchSettings"].as_object().unwrap();
        assert_eq!(nested.len(), 71);
        let nested_tomb = nested["COVER_TO_MUTE"].as_object().unwrap();
        assert!(!nested_tomb.contains_key("value"));
        assert_eq!(nested_tomb["valueType"], "BOOLEAN");
        assert_eq!(nested_tomb["origin"], "watch");
        assert_eq!(nested_tomb["observedAtMs"], 1_750_000_020_000_i64);
        assert!(!snap_obj.contains_key("watchSetting_COVER_TO_MUTE"));
        assert!(!snap_obj.contains_key("watchSetting_COVER_TO_MUTE_observedAt"));
        assert!(!snap_obj.contains_key("watchCoverToMute"));
    }

    #[test]
    fn desktop_watch_settings_v1_rejects_invalid_and_overflowing_source_timestamps() {
        let mut state = State {
            ready: true,
            pair_id: Some("11111111-1111-4111-8111-111111111111".into()),
            ..State::default()
        };
        let brightness = find_spec("BRIGHTNESS_LEVEL").unwrap();
        state.record_phone_watch_setting(brightness, WatchSettingValue::Int(2), 1_750_000_010_000);

        // Explicitly present invalid/overflowing/negative/non-numeric sourceTimestamp values must
        // fail closed: neither overriding phone_write_ms nor poisoning StoredWatchSetting.
        for bad_ts in ["1e30", "1e15", "-5.0", "0.0", "\"bad\"", "true", "{}"] {
            state.observe(&format!(
                r#"DESKTOP_WATCH_SETTINGS_V1:{{"BRIGHTNESS_LEVEL":{{"value":0,"observedAt":1750000099999,"sourceTimestamp":{bad_ts}}},"BOLD_TEXT":{{"value":true,"observedAt":1750000099999,"sourceTimestamp":{bad_ts}}}}}"#
            ));
            let stored = &state.watch_settings["BRIGHTNESS_LEVEL"];
            assert_eq!(stored.value, Some(WatchSettingValue::Int(2)), "bad_ts={bad_ts}");
            assert_eq!(stored.origin, WatchSettingOrigin::Phone, "bad_ts={bad_ts}");
            assert_eq!(stored.source_timestamp, None, "bad_ts={bad_ts}");
            assert!(
                !state.watch_settings.contains_key("BOLD_TEXT"),
                "untracked setting must not be poisoned for bad_ts={bad_ts}"
            );
        }

        // Stale valid sourceTimestamp (< phone_write_ms) is rejected even when observedAt is newer.
        // 771_692_805.0 Apple epoch s == 1_750_000_005_000 Unix ms < 1_750_000_010_000.
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":0,"observedAt":1750000099999,"sourceTimestamp":771692805.0}}"#,
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].value,
            Some(WatchSettingValue::Int(2))
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].origin,
            WatchSettingOrigin::Phone
        );

        // Subsequent valid Watch report with newer sourceTimestamp succeeds (not poisoned).
        // 771_692_815.0 Apple epoch s == 1_750_000_015_000 Unix ms >= 1_750_000_010_000.
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000015500,"sourceTimestamp":771692815.0}}"#,
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].value,
            Some(WatchSettingValue::Int(1))
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].origin,
            WatchSettingOrigin::Watch
        );
        assert_eq!(
            state.watch_settings["BRIGHTNESS_LEVEL"].source_timestamp,
            Some(771_692_815.0)
        );

        // Omitted and explicit null sourceTimestamp remain valid (DesktopApplicationEventProjector path).
        state.observe(
            r#"DESKTOP_WATCH_SETTINGS_V1:{"BOLD_TEXT":{"value":true,"observedAt":1750000016000,"sourceTimestamp":null}}"#,
        );
        assert_eq!(
            state.watch_settings["BOLD_TEXT"].value,
            Some(WatchSettingValue::Bool(true))
        );
        assert_eq!(state.watch_settings["BOLD_TEXT"].source_timestamp, None);
    }

    #[test]
    fn legacy_idsbtlink_per_frame_noise_is_filtered_while_proxy_and_ota_stay_in_journal() {
        let mut state = State::default();
        state.observe("[EXPERIMENTAL LEGACY] IDSBTLink SOCKETPAIR_OTR_RX: cmd=0x18(OTRMessage) lane=UTunDelivery-Default-Default ver=1 enc=true");
        state.observe("[EXPERIMENTAL LEGACY] IDSBTLink ALLOY_TRANSPORT_ACK_RX: lane=UTunDelivery-Default-Default seq=42 expired=false");
        assert!(
            state.journal.is_empty(),
            "Routine per-frame IDSBTLink OTR/ACK lines must not crowd the 200-line UI journal"
        );

        let proxy_line = "[EXPERIMENTAL LEGACY] NSURLSESSIONPROXY RX: pbType=1 resp=false lane=UTunDelivery-Default-Default prio=200 protClass=2 corr=11223344 peerResp=none bytes=23; payload logged=false.";
        let ota_line = "SOFTWARE UPDATE TX (legacy S2): command=UPDATE_SCAN bytes=64 corr=AABBCCDD; payload values logged=false.";
        state.observe(proxy_line);
        state.observe(ota_line);
        assert_eq!(state.journal.len(), 2);
        assert_eq!(state.journal[0], proxy_line);
        assert_eq!(state.journal[1], ota_line);
    }
}
