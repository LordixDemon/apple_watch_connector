//! Phase A5 Apple Wallet (`.pkpass`) sync and autonomous Apple Pay / App Store
//! readiness constants, strict allowlist JSON parsers, split live vs offline
//! state storage, and dynamic merge helpers.

use super::{State, token};
use crate::{wallet_staging::MAX_WALLET_PASS_BYTES, watch_settings::MAX_EPOCH_MS};
use serde_json::{Value, json};

pub(crate) const WATCH_WALLET_MAX_JSON_BYTES: usize = 128 * 1024;
pub(crate) const WATCH_READINESS_MAX_JSON_BYTES: usize = 16 * 1024;
const MAX_SAFE_JSON_INT: i64 = 9_007_199_254_740_992;
const MAX_WALLET_PASSES: usize = 128;
const MAX_ERROR_CODE_LEN: usize = 64;
const MAX_PASS_TYPE_ID_LEN: usize = 180;
const MAX_ORG_NAME_LEN: usize = 160;
const MAX_LOGO_TEXT_LEN: usize = 160;
const MAX_UNIQUE_ID_LEN: usize = 128;

const WALLET_SYNC_PHASES: [&str; 6] = [
    "IDLE",
    "RECONCILING",
    "PUSHING",
    "REMOVING",
    "SYNCED",
    "ERROR",
];

const WALLET_PASS_STYLES: [&str; 5] = [
    "boardingPass",
    "coupon",
    "eventTicket",
    "storeCard",
    "generic",
];

const WALLET_PASS_SOURCES: [&str; 2] = ["companion", "watch"];

const READINESS_PASSCODE_SOURCES: [&str; 3] = [
    "passbook_provisioning",
    "continuity_auth",
    "none",
];

const WALLET_SNAPSHOT_KEYS: [&str; 13] = [
    "schemaVersion",
    "pair",
    "epoch",
    "revision",
    "updatedAtMs",
    "syncPhase",
    "reconciled",
    "syncStateVersion",
    "passCount",
    "lastErrorCode",
    "activeTransferUniqueId",
    "activeTransferProgressPct",
    "passes",
];

const WALLET_PASS_ITEM_KEYS: [&str; 11] = [
    "uniqueId",
    "passTypeIdentifier",
    "organizationName",
    "description",
    "logoText",
    "passStyle",
    "expirationDate",
    "hasBarcode",
    "hasNfc",
    "fileSizeBytes",
    "source",
];

const READINESS_SNAPSHOT_KEYS: [&str; 25] = [
    "schemaVersion",
    "pair",
    "epoch",
    "revision",
    "updatedAtMs",
    "passcodeKnown",
    "hasPasscodeSet",
    "isPasscodeLocked",
    "unlockWithPhoneEnabled",
    "passcodeSource",
    "internetRelayEnabled",
    "internetRelayLegacyS3",
    "proxyAnnouncementAcknowledged",
    "activeRelayFlows",
    "totalRelayFlowsConnected",
    "totalRelayFlowsFailed",
    "socksProxyConfigured",
    "socksProxyHostRulesCount",
    "lastProbeAtMs",
    "applePayEndpointReachable",
    "apnsEndpointReachable",
    "appStoreBagReachable",
    "appStoreCdnReachable",
    "probeViaSocksProxy",
    "lastProbeErrorCode",
];

/// Session-scoped live Watch readiness facts emitted by Java protocol runtime.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct WatchReadinessLive {
    pub(crate) pair: String,
    pub(crate) epoch: String,
    pub(crate) revision: i64,
    pub(crate) updated_at_ms: i64,
    pub(crate) passcode_known: bool,
    pub(crate) has_passcode_set: Option<bool>,
    pub(crate) is_passcode_locked: Option<bool>,
    pub(crate) unlock_with_phone_enabled: Option<bool>,
    pub(crate) passcode_source: String,
    pub(crate) internet_relay_enabled: bool,
    pub(crate) internet_relay_legacy_s3: bool,
    pub(crate) proxy_announcement_acknowledged: bool,
    pub(crate) active_relay_flows: i64,
    pub(crate) total_relay_flows_connected: i64,
    pub(crate) total_relay_flows_failed: i64,
    pub(crate) socks_proxy_configured: bool,
    pub(crate) socks_proxy_host_rules_count: i64,
}

/// Offline-persistent local host egress TCP probe results (never cleared on Watch disconnect).
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct LocalReadinessProbe {
    pub(crate) probe_revision: i64,
    pub(crate) last_probe_at_ms: i64,
    pub(crate) apple_pay_endpoint_reachable: Option<bool>,
    pub(crate) apns_endpoint_reachable: Option<bool>,
    pub(crate) app_store_bag_reachable: Option<bool>,
    pub(crate) app_store_cdn_reachable: Option<bool>,
    pub(crate) probe_via_socks_proxy: bool,
    pub(crate) last_probe_error_code: Option<String>,
}

/// Summary fields projected into the flat camelCase connection snapshot (`§1.4C`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct MergedReadinessSummary {
    pub(crate) live: bool,
    pub(crate) pair: Option<String>,
    pub(crate) epoch: Option<String>,
    pub(crate) revision: i64,
    pub(crate) observed_at_ms: i64,
    pub(crate) passcode_known: bool,
    pub(crate) has_passcode_set: Option<bool>,
    pub(crate) proxy_ack: bool,
    pub(crate) last_probe_at_ms: i64,
}

fn only_allowed_keys(map: &serde_json::Map<String, Value>, allowed: &[&str]) -> bool {
    map.keys().all(|k| allowed.contains(&k.as_str()))
}

fn parse_safe_non_negative_int(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_SAFE_JSON_INT).contains(&v))
}

fn parse_epoch_ms(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))
}

fn parse_optional_bool(value: Option<&Value>) -> Result<Option<bool>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Bool(b)) => Ok(Some(*b)),
        _ => Err(()),
    }
}

fn valid_upper_code(value: &str, max_len: usize) -> bool {
    !value.is_empty()
        && value.len() <= max_len
        && value
            .bytes()
            .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit() || b == b'_')
}

fn parse_optional_upper_code(
    value: Option<&Value>,
    max_len: usize,
) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if valid_upper_code(s, max_len) => Ok(Some(s.clone())),
        _ => Err(()),
    }
}

/// Validates a canonical Companion/Watch `_PKGeneratePassUniqueID` (`^[A-Za-z0-9+\-]{27}=$`).
pub(crate) fn is_valid_canonical_wallet_unique_id(value: &str) -> bool {
    let bytes = value.as_bytes();
    bytes.len() == 28
        && bytes[27] == b'='
        && bytes[..27]
            .iter()
            .all(|&b| b.is_ascii_alphanumeric() || b == b'+' || b == b'-')
}

fn valid_snapshot_unique_id(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= MAX_UNIQUE_ID_LEN
        && value.bytes().all(|b| (0x21..=0x7E).contains(&b))
}

fn valid_pass_type_identifier(value: &str) -> bool {
    !value.is_empty()
        && value.chars().count() <= MAX_PASS_TYPE_ID_LEN
        && !value.chars().any(char::is_control)
}

fn parse_required_bounded_no_ctrl(
    value: Option<&Value>,
    max_chars: usize,
    allow_empty: bool,
) -> Option<String> {
    let s = value?.as_str()?;
    if s.chars().any(char::is_control) || s.chars().count() > max_chars {
        return None;
    }
    if !allow_empty && s.trim().is_empty() {
        return None;
    }
    Some(s.to_owned())
}

fn parse_optional_bounded_no_ctrl(
    value: Option<&Value>,
    max_chars: usize,
) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            if s.chars().any(char::is_control) || s.chars().count() > max_chars {
                return Err(());
            }
            let trimmed = s.trim();
            if trimmed.is_empty() {
                Ok(None)
            } else {
                Ok(Some(trimmed.to_owned()))
            }
        }
        _ => Err(()),
    }
}

pub(crate) fn parse_watch_wallet_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    if raw.is_empty()
        || raw.len() > WATCH_WALLET_MAX_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if !only_allowed_keys(&map, &WALLET_SNAPSHOT_KEYS) {
        return None;
    }
    if map.get("schemaVersion").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| token(s) && expected_epoch.is_none_or(|exp| *s == exp))?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let updated_at_ms = parse_epoch_ms(map.get("updatedAtMs"))?;
    let sync_phase = map
        .get("syncPhase")
        .and_then(Value::as_str)
        .filter(|s| WALLET_SYNC_PHASES.contains(s))?;
    let reconciled = map.get("reconciled").and_then(Value::as_bool)?;
    let sync_state_version = map
        .get("syncStateVersion")
        .and_then(Value::as_u64)
        .filter(|&v| v <= 16)?;
    let pass_count = map
        .get("passCount")
        .and_then(Value::as_u64)
        .filter(|&v| v <= MAX_WALLET_PASSES as u64)?;
    let last_error_code =
        parse_optional_upper_code(map.get("lastErrorCode"), MAX_ERROR_CODE_LEN).ok()?;
    let active_transfer_unique_id = match map.get("activeTransferUniqueId") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if valid_snapshot_unique_id(s) => Some(s.clone()),
        _ => return None,
    };
    let active_transfer_progress_pct = map
        .get("activeTransferProgressPct")
        .and_then(Value::as_u64)
        .filter(|&v| v <= 100)?;
    let raw_passes = map.get("passes").and_then(Value::as_array)?;
    if raw_passes.len() > MAX_WALLET_PASSES || pass_count != raw_passes.len() as u64 {
        return None;
    }
    let mut clean_passes = Vec::with_capacity(raw_passes.len());
    for item in raw_passes {
        let Value::Object(p) = item else {
            return None;
        };
        if !only_allowed_keys(p, &WALLET_PASS_ITEM_KEYS) {
            return None;
        }
        let unique_id = p
            .get("uniqueId")
            .and_then(Value::as_str)
            .filter(|s| valid_snapshot_unique_id(s))?;
        let pass_type_id = p
            .get("passTypeIdentifier")
            .and_then(Value::as_str)
            .filter(|s| valid_pass_type_identifier(s))?;
        let org_name =
            parse_required_bounded_no_ctrl(p.get("organizationName"), MAX_ORG_NAME_LEN, false)?;
        let description = parse_required_bounded_no_ctrl(p.get("description"), 256, true)?;
        let logo_text =
            parse_optional_bounded_no_ctrl(p.get("logoText"), MAX_LOGO_TEXT_LEN).ok()?;
        let pass_style = p
            .get("passStyle")
            .and_then(Value::as_str)
            .filter(|s| WALLET_PASS_STYLES.contains(s))?;
        let expiration_date = parse_optional_bounded_no_ctrl(p.get("expirationDate"), 64).ok()?;
        let has_barcode = p.get("hasBarcode").and_then(Value::as_bool)?;
        let has_nfc = p.get("hasNfc").and_then(Value::as_bool)?;
        let file_size_bytes = p
            .get("fileSizeBytes")
            .and_then(Value::as_u64)
            .filter(|&n| n <= MAX_WALLET_PASS_BYTES)?;
        let source = p
            .get("source")
            .and_then(Value::as_str)
            .filter(|s| WALLET_PASS_SOURCES.contains(s))?;

        clean_passes.push(json!({
            "uniqueId": unique_id,
            "passTypeIdentifier": pass_type_id,
            "organizationName": org_name,
            "description": description,
            "logoText": logo_text,
            "passStyle": pass_style,
            "expirationDate": expiration_date,
            "hasBarcode": has_barcode,
            "hasNfc": has_nfc,
            "fileSizeBytes": file_size_bytes,
            "source": source,
        }));
    }

    Some(json!({
        "schemaVersion": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": revision,
        "updatedAtMs": updated_at_ms,
        "syncPhase": sync_phase,
        "reconciled": reconciled,
        "syncStateVersion": sync_state_version,
        "passCount": pass_count,
        "lastErrorCode": last_error_code,
        "activeTransferUniqueId": active_transfer_unique_id,
        "activeTransferProgressPct": active_transfer_progress_pct,
        "passes": clean_passes,
    }))
}

pub(crate) fn parse_watch_readiness_live_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<WatchReadinessLive> {
    if raw.is_empty()
        || raw.len() > WATCH_READINESS_MAX_JSON_BYTES
        || raw.chars().any(char::is_control)
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    if !only_allowed_keys(&map, &READINESS_SNAPSHOT_KEYS) {
        return None;
    }
    if map.get("schemaVersion").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| token(s) && expected_epoch.is_none_or(|exp| *s == exp))?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let updated_at_ms = parse_epoch_ms(map.get("updatedAtMs"))?;
    let passcode_known = map.get("passcodeKnown").and_then(Value::as_bool)?;
    let has_passcode_set = parse_optional_bool(map.get("hasPasscodeSet")).ok()?;
    let is_passcode_locked = parse_optional_bool(map.get("isPasscodeLocked")).ok()?;
    let unlock_with_phone_enabled =
        parse_optional_bool(map.get("unlockWithPhoneEnabled")).ok()?;
    let passcode_source = map
        .get("passcodeSource")
        .and_then(Value::as_str)
        .filter(|s| READINESS_PASSCODE_SOURCES.contains(s))?;
    let internet_relay_enabled = map.get("internetRelayEnabled").and_then(Value::as_bool)?;
    let internet_relay_legacy_s3 = map.get("internetRelayLegacyS3").and_then(Value::as_bool)?;
    let proxy_announcement_acknowledged = map
        .get("proxyAnnouncementAcknowledged")
        .and_then(Value::as_bool)?;
    let active_relay_flows = parse_safe_non_negative_int(map.get("activeRelayFlows"))?;
    let total_relay_flows_connected =
        parse_safe_non_negative_int(map.get("totalRelayFlowsConnected"))?;
    let total_relay_flows_failed =
        parse_safe_non_negative_int(map.get("totalRelayFlowsFailed"))?;
    let socks_proxy_configured = map.get("socksProxyConfigured").and_then(Value::as_bool)?;
    let socks_proxy_host_rules_count =
        parse_safe_non_negative_int(map.get("socksProxyHostRulesCount"))?;
    // Validate optional probe fields emitted as defaults by Java without storing them
    // into live Watch state (local probe state is owned by Rust so Java never clobbers it).
    let _ = parse_epoch_ms(map.get("lastProbeAtMs"))?;
    let _ = parse_optional_bool(map.get("applePayEndpointReachable")).ok()?;
    let _ = parse_optional_bool(map.get("apnsEndpointReachable")).ok()?;
    let _ = parse_optional_bool(map.get("appStoreBagReachable")).ok()?;
    let _ = parse_optional_bool(map.get("appStoreCdnReachable")).ok()?;
    let _ = map.get("probeViaSocksProxy").and_then(Value::as_bool)?;
    let _ = parse_optional_upper_code(map.get("lastProbeErrorCode"), MAX_ERROR_CODE_LEN).ok()?;

    Some(WatchReadinessLive {
        pair: pair.to_owned(),
        epoch: epoch.to_owned(),
        revision,
        updated_at_ms,
        passcode_known,
        has_passcode_set: if passcode_known {
            has_passcode_set
        } else {
            None
        },
        is_passcode_locked: if passcode_known {
            is_passcode_locked
        } else {
            None
        },
        unlock_with_phone_enabled: if passcode_known {
            unlock_with_phone_enabled
        } else {
            None
        },
        passcode_source: passcode_source.to_owned(),
        internet_relay_enabled,
        internet_relay_legacy_s3,
        proxy_announcement_acknowledged,
        active_relay_flows,
        total_relay_flows_connected,
        total_relay_flows_failed,
        socks_proxy_configured,
        socks_proxy_host_rules_count,
    })
}

impl State {
    pub(crate) fn set_watch_wallet(&mut self, value: Value) {
        self.watch_wallet_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_wallet_epoch = value.get("epoch").and_then(Value::as_str).map(str::to_owned);
        self.watch_wallet_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_wallet_observed_at = value.get("updatedAtMs").and_then(Value::as_i64);
        self.watch_wallet_sync_phase = value
            .get("syncPhase")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.watch_wallet_reconciled = value
            .get("reconciled")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.watch_wallet_pass_count = value
            .get("passCount")
            .and_then(Value::as_u64)
            .and_then(|v| usize::try_from(v).ok())
            .unwrap_or(0);
        self.watch_wallet = Some(value);
        self.watch_wallet_seq = self.watch_wallet_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_wallet(&mut self) {
        self.watch_wallet = None;
        self.watch_wallet_pair = None;
        self.watch_wallet_epoch = None;
        self.watch_wallet_revision = None;
        self.watch_wallet_observed_at = None;
        self.watch_wallet_sync_phase = None;
        self.watch_wallet_reconciled = false;
        self.watch_wallet_pass_count = 0;
        self.watch_wallet_seq = self.watch_wallet_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_readiness_live(&mut self, live: WatchReadinessLive) {
        self.watch_readiness_live = Some(live);
        self.watch_readiness_seq = self.watch_readiness_seq.wrapping_add(1);
    }

    /// Clears ONLY session-scoped live Watch readiness; preserves offline `local_readiness_probe`.
    pub(crate) fn clear_watch_readiness_live(&mut self) {
        if self.watch_readiness_live.is_some() {
            self.watch_readiness_live = None;
            self.watch_readiness_seq = self.watch_readiness_seq.wrapping_add(1);
        }
    }

    pub(crate) fn set_local_readiness_probe(&mut self, mut probe: LocalReadinessProbe) {
        let prev_rev = self
            .local_readiness_probe
            .as_ref()
            .map_or(0, |p| p.probe_revision);
        probe.probe_revision = prev_rev.saturating_add(1);
        self.local_readiness_probe = Some(probe);
        self.watch_readiness_seq = self.watch_readiness_seq.wrapping_add(1);
    }

    pub(crate) fn active_readiness_live(&self, child_alive: bool) -> Option<&WatchReadinessLive> {
        if !child_alive || !self.ready || !self.verified {
            return None;
        }
        let live = self.watch_readiness_live.as_ref()?;
        if Some(live.pair.as_str()) == self.pair_id.as_deref()
            && Some(live.epoch.as_str()) == self.transport_epoch.as_deref()
        {
            Some(live)
        } else {
            None
        }
    }

    /// Dynamically merges live Watch readiness (when active) with offline-persistent
    /// local TCP probe results per §1.4B so neither source ever clobbers the other.
    pub(crate) fn merged_readiness_value(&self, child_alive: bool) -> (Value, MergedReadinessSummary) {
        let live = self.active_readiness_live(child_alive);
        let probe = self.local_readiness_probe.as_ref();
        let revision = live
            .map_or(0, |l| l.revision)
            .saturating_add(probe.map_or(0, |p| p.probe_revision));
        let updated_at_ms = live
            .map_or(0, |l| l.updated_at_ms)
            .max(probe.map_or(0, |p| p.last_probe_at_ms));
        let (
            pair,
            epoch,
            passcode_known,
            has_passcode_set,
            is_passcode_locked,
            unlock_with_phone_enabled,
            passcode_source,
            internet_relay_enabled,
            internet_relay_legacy_s3,
            proxy_announcement_acknowledged,
            active_relay_flows,
            total_relay_flows_connected,
            total_relay_flows_failed,
            socks_proxy_configured,
            socks_proxy_host_rules_count,
        ) = if let Some(l) = live {
            (
                Some(l.pair.clone()),
                Some(l.epoch.clone()),
                l.passcode_known,
                l.has_passcode_set,
                l.is_passcode_locked,
                l.unlock_with_phone_enabled,
                l.passcode_source.as_str(),
                l.internet_relay_enabled,
                l.internet_relay_legacy_s3,
                l.proxy_announcement_acknowledged,
                l.active_relay_flows,
                l.total_relay_flows_connected,
                l.total_relay_flows_failed,
                l.socks_proxy_configured,
                l.socks_proxy_host_rules_count,
            )
        } else {
            (
                None, None, false, None, None, None, "none", false, false, false, 0, 0, 0, false,
                0,
            )
        };
        let (
            last_probe_at_ms,
            apple_pay_reachable,
            apns_reachable,
            app_store_bag_reachable,
            app_store_cdn_reachable,
            probe_via_socks_proxy,
            last_probe_error_code,
        ) = if let Some(p) = probe {
            (
                p.last_probe_at_ms,
                p.apple_pay_endpoint_reachable,
                p.apns_endpoint_reachable,
                p.app_store_bag_reachable,
                p.app_store_cdn_reachable,
                p.probe_via_socks_proxy,
                p.last_probe_error_code.as_deref(),
            )
        } else {
            (0, None, None, None, None, false, None)
        };

        let value = json!({
            "schemaVersion": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": revision,
            "updatedAtMs": updated_at_ms,
            "passcodeKnown": passcode_known,
            "hasPasscodeSet": has_passcode_set,
            "isPasscodeLocked": is_passcode_locked,
            "unlockWithPhoneEnabled": unlock_with_phone_enabled,
            "passcodeSource": passcode_source,
            "internetRelayEnabled": internet_relay_enabled,
            "internetRelayLegacyS3": internet_relay_legacy_s3,
            "proxyAnnouncementAcknowledged": proxy_announcement_acknowledged,
            "activeRelayFlows": active_relay_flows,
            "totalRelayFlowsConnected": total_relay_flows_connected,
            "totalRelayFlowsFailed": total_relay_flows_failed,
            "socksProxyConfigured": socks_proxy_configured,
            "socksProxyHostRulesCount": socks_proxy_host_rules_count,
            "lastProbeAtMs": last_probe_at_ms,
            "applePayEndpointReachable": apple_pay_reachable,
            "apnsEndpointReachable": apns_reachable,
            "appStoreBagReachable": app_store_bag_reachable,
            "appStoreCdnReachable": app_store_cdn_reachable,
            "probeViaSocksProxy": probe_via_socks_proxy,
            "lastProbeErrorCode": last_probe_error_code,
        });
        let summary = MergedReadinessSummary {
            live: live.is_some(),
            pair,
            epoch,
            revision,
            observed_at_ms: updated_at_ms,
            passcode_known,
            has_passcode_set,
            proxy_ack: proxy_announcement_acknowledged,
            last_probe_at_ms,
        };
        (value, summary)
    }

    pub(super) fn observe_wallet_line(&mut self, line: &str) -> bool {
        if line.starts_with("BRIDGE_WATCH_WALLET_V1:")
            || line.starts_with("BRIDGE_WATCH_READINESS_V1:")
        {
            return true;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WATCH_WALLET_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(projected) =
                    parse_watch_wallet_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_wallet_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_wallet(projected);
                }
            }
            return true;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WATCH_READINESS_V1:") {
            if self.ready
                && self.verified
                && let (Some(expected_pair), Some(expected_epoch)) =
                    (self.pair_id.as_deref(), self.transport_epoch.as_deref())
                && let Some(live) =
                    parse_watch_readiness_live_json(raw, expected_pair, Some(expected_epoch))
            {
                let accept = self
                    .watch_readiness_live
                    .as_ref()
                    .is_none_or(|prev| live.revision >= prev.revision);
                if accept {
                    self.set_watch_readiness_live(live);
                }
            }
            return true;
        }
        false
    }
}
