//! Phase A4 Apple Account companion auth status, Watch accounts info, and Watch account sync
//! constants, validators, revision-monotonic state observers, and JSON parsers.

use super::{
    State,
    json::{
        only_allowed_keys, parse_bounded_json_object, parse_epoch_ms, parse_expected_pair_epoch,
        parse_optional_bool, parse_optional_safe_signed_int, parse_optional_upper_code,
        parse_safe_non_negative_int,
    },
    lowercase_token,
};
use serde_json::{Value, json};

pub(crate) const APPLE_ACCOUNT_MAX_JSON_BYTES: usize = 8 * 1024;
pub(crate) const WATCH_ACCOUNTS_MAX_JSON_BYTES: usize = 16 * 1024;
pub(crate) const WATCH_ACCOUNT_SYNC_MAX_JSON_BYTES: usize = 8 * 1024;

const MAX_TRUSTED_PHONES: usize = 16;
const MAX_SERVICE_TOKEN_NAMES: usize = 64;
const MAX_WATCH_ACCOUNTS: usize = 32;
const MAX_ACCOUNT_TYPE_LEN: usize = 128;
const MAX_TOKEN_NAME_LEN: usize = 128;
const MAX_ERROR_DOMAIN_LEN: usize = 128;
const MAX_ERROR_CODE_LEN: usize = 64;
const MAX_ERROR_CHAIN_LEN: usize = 256;
const MAX_AUTH_ERROR_CODE_LEN: usize = 48;
const MAX_TRUSTED_PHONE_TEXT_CHARS: usize = 64;

const APPLE_ACCOUNT_PHASES: [&str; 6] = [
    "IDLE",
    "SIGNING_IN",
    "AWAITING_TWO_FACTOR",
    "VERIFYING_TWO_FACTOR",
    "SIGNED_IN",
    "ERROR",
];

const APPLE_ACCOUNT_AUTH_TYPES: [&str; 5] = ["hsa2", "hsa1", "sa", "managed", "unknown"];
const APPLE_ACCOUNT_ANISETTE_MODES: [&str; 2] = ["watch_direct", "companion_proxied"];

const APPLE_ACCOUNT_SNAPSHOT_KEYS: [&str; 17] = [
    "version",
    "revision",
    "updatedAtMs",
    "phase",
    "signedIn",
    "authType",
    "anisetteMode",
    "companionAnisetteConfigured",
    "hasPet",
    "hasPlt",
    "hasIdmsData",
    "hasPassbookAuth",
    "serviceTokenNames",
    "trustedDeviceChallengeSent",
    "trustedPhones",
    "errorCode",
    "serverErrorCode",
];

const TRUSTED_PHONE_KEYS: [&str; 3] = ["id", "obfuscatedNumber", "pushMode"];

const WATCH_ACCOUNTS_SNAPSHOT_KEYS: [&str; 12] = [
    "version",
    "pair",
    "epoch",
    "revision",
    "observedAtMs",
    "accounts",
    "watchDevicePresent",
    "watchDeviceObservedAtMs",
    "anisettePresent",
    "anisetteObservedAtMs",
    "anisetteExpiresAtMs",
    "lastErrorCode",
];

const WATCH_ACCOUNT_SUMMARY_KEYS: [&str; 8] = [
    "type",
    "authenticated",
    "primaryAccount",
    "managed",
    "identifierPresent",
    "usernamePresent",
    "dsidPresent",
    "altDsidPresent",
];

const WATCH_ACCOUNT_SYNC_STATES: [&str; 5] = [
    "IDLE",
    "SYNCING",
    "SYNCED",
    "FAILED",
    "PROMPT_PENDING",
];

const WATCH_ACCOUNT_SYNC_SNAPSHOT_KEYS: [&str; 18] = [
    "version",
    "pair",
    "epoch",
    "revision",
    "observedAtMs",
    "state",
    "lastOperation",
    "lastAccountType",
    "lastCommand",
    "lastReplySuccess",
    "lastErrorDomain",
    "lastErrorCode",
    "lastErrorReason",
    "lastErrorChain",
    "pendingPromptIdn",
    "pendingPromptAccountType",
    "pendingPromptObservedAtMs",
    "verificationPending",
];

pub(crate) fn valid_watch_account_type(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= MAX_ACCOUNT_TYPE_LEN
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

fn valid_service_token_name(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= MAX_TOKEN_NAME_LEN
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b':' | b'-'))
}

fn valid_sync_command(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 64
        && value
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
}

fn valid_error_domain(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= MAX_ERROR_DOMAIN_LEN
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

fn valid_error_chain(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() || bytes.len() > MAX_ERROR_CHAIN_LEN {
        return false;
    }
    if bytes[0] == b' ' || bytes[bytes.len() - 1] == b' ' {
        return false;
    }
    bytes.iter().all(|&b| {
        b.is_ascii_alphanumeric()
            || matches!(b, b'.' | b'_' | b':' | b',' | b'>' | b';' | b'-' | b' ')
    })
}

fn parse_optional_account_type(value: Option<&Value>) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if valid_watch_account_type(s) => Ok(Some(s.clone())),
        _ => Err(()),
    }
}

fn parse_optional_bounded_no_ctrl(
    value: Option<&Value>,
    max_chars: usize,
    allow_empty: bool,
) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => {
            if s.chars().any(char::is_control) || s.chars().count() > max_chars {
                return Err(());
            }
            if !allow_empty && s.trim().is_empty() {
                return Err(());
            }
            Ok(Some(s.clone()))
        }
        _ => Err(()),
    }
}

pub(crate) fn parse_apple_account_json(raw: &str) -> Option<Value> {
    let map = parse_bounded_json_object(raw, APPLE_ACCOUNT_MAX_JSON_BYTES, true)?;
    if !only_allowed_keys(&map, &APPLE_ACCOUNT_SNAPSHOT_KEYS) {
        return None;
    }
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let updated_at_ms = parse_epoch_ms(map.get("updatedAtMs"))?;
    let phase = map
        .get("phase")
        .and_then(Value::as_str)
        .filter(|p| APPLE_ACCOUNT_PHASES.contains(p))?;
    let signed_in = map.get("signedIn").and_then(Value::as_bool)?;
    let auth_type = match map.get("authType") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if APPLE_ACCOUNT_AUTH_TYPES.contains(&s.as_str()) => {
            Some(s.clone())
        }
        _ => return None,
    };
    let anisette_mode = match map.get("anisetteMode") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if APPLE_ACCOUNT_ANISETTE_MODES.contains(&s.as_str()) => {
            Some(s.clone())
        }
        _ => return None,
    };
    let companion_anisette_configured = map
        .get("companionAnisetteConfigured")
        .and_then(Value::as_bool)?;
    let has_pet = map.get("hasPet").and_then(Value::as_bool)?;
    let has_plt = map.get("hasPlt").and_then(Value::as_bool)?;
    let has_idms_data = map.get("hasIdmsData").and_then(Value::as_bool)?;
    let has_passbook_auth = map.get("hasPassbookAuth").and_then(Value::as_bool)?;
    let raw_tokens = map.get("serviceTokenNames").and_then(Value::as_array)?;
    if raw_tokens.len() > MAX_SERVICE_TOKEN_NAMES {
        return None;
    }
    let mut clean_tokens = Vec::with_capacity(raw_tokens.len());
    for item in raw_tokens {
        let name = item.as_str().filter(|s| valid_service_token_name(s))?;
        clean_tokens.push(Value::String(name.to_owned()));
    }
    let trusted_device_challenge_sent = map
        .get("trustedDeviceChallengeSent")
        .and_then(Value::as_bool)?;
    let raw_phones = map.get("trustedPhones").and_then(Value::as_array)?;
    if raw_phones.len() > MAX_TRUSTED_PHONES {
        return None;
    }
    let mut clean_phones = Vec::with_capacity(raw_phones.len());
    for item in raw_phones {
        let Value::Object(phone) = item else {
            return None;
        };
        if !only_allowed_keys(phone, &TRUSTED_PHONE_KEYS) {
            return None;
        }
        let id = phone
            .get("id")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())?;
        let obfuscated = parse_optional_bounded_no_ctrl(
            phone.get("obfuscatedNumber"),
            MAX_TRUSTED_PHONE_TEXT_CHARS,
            false,
        )
        .ok()??;
        let push_mode = parse_optional_bounded_no_ctrl(
            phone.get("pushMode"),
            MAX_TRUSTED_PHONE_TEXT_CHARS,
            true,
        )
        .ok()?;
        let mut clean_phone = serde_json::Map::with_capacity(3);
        clean_phone.insert("id".into(), json!(id));
        clean_phone.insert("obfuscatedNumber".into(), Value::String(obfuscated));
        if let Some(mode) = push_mode {
            clean_phone.insert("pushMode".into(), Value::String(mode));
        }
        clean_phones.push(Value::Object(clean_phone));
    }
    let error_code = parse_optional_upper_code(map.get("errorCode"), MAX_AUTH_ERROR_CODE_LEN).ok()?;
    let server_error_code = parse_optional_safe_signed_int(map.get("serverErrorCode")).ok()?;

    let mut clean = serde_json::Map::with_capacity(17);
    clean.insert("version".into(), json!(1));
    clean.insert("revision".into(), json!(revision));
    clean.insert("updatedAtMs".into(), json!(updated_at_ms));
    clean.insert("phase".into(), Value::String(phase.to_owned()));
    clean.insert("signedIn".into(), json!(signed_in));
    if let Some(v) = auth_type {
        clean.insert("authType".into(), Value::String(v));
    }
    if let Some(v) = anisette_mode {
        clean.insert("anisetteMode".into(), Value::String(v));
    }
    clean.insert(
        "companionAnisetteConfigured".into(),
        json!(companion_anisette_configured),
    );
    clean.insert("hasPet".into(), json!(has_pet));
    clean.insert("hasPlt".into(), json!(has_plt));
    clean.insert("hasIdmsData".into(), json!(has_idms_data));
    clean.insert("hasPassbookAuth".into(), json!(has_passbook_auth));
    clean.insert("serviceTokenNames".into(), Value::Array(clean_tokens));
    clean.insert(
        "trustedDeviceChallengeSent".into(),
        json!(trusted_device_challenge_sent),
    );
    clean.insert("trustedPhones".into(), Value::Array(clean_phones));
    if let Some(v) = error_code {
        clean.insert("errorCode".into(), Value::String(v));
    }
    if let Some(v) = server_error_code {
        clean.insert("serverErrorCode".into(), json!(v));
    }
    Some(Value::Object(clean))
}

pub(crate) fn parse_watch_accounts_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let map = parse_bounded_json_object(raw, WATCH_ACCOUNTS_MAX_JSON_BYTES, true)?;
    if !only_allowed_keys(&map, &WATCH_ACCOUNTS_SNAPSHOT_KEYS) {
        return None;
    }
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let (pair, epoch) = parse_expected_pair_epoch(&map, expected_pair, expected_epoch)?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at_ms = parse_epoch_ms(map.get("observedAtMs"))?;
    let raw_accounts = map.get("accounts").and_then(Value::as_array)?;
    if raw_accounts.len() > MAX_WATCH_ACCOUNTS {
        return None;
    }
    let mut clean_accounts = Vec::with_capacity(raw_accounts.len());
    for item in raw_accounts {
        let Value::Object(entry) = item else {
            return None;
        };
        if !only_allowed_keys(entry, &WATCH_ACCOUNT_SUMMARY_KEYS) {
            return None;
        }
        let account_type = entry
            .get("type")
            .and_then(Value::as_str)
            .filter(|s| valid_watch_account_type(s))?;
        let authenticated = entry.get("authenticated").and_then(Value::as_bool)?;
        let primary_account = entry.get("primaryAccount").and_then(Value::as_bool)?;
        let managed = entry.get("managed").and_then(Value::as_bool)?;
        let identifier_present = entry.get("identifierPresent").and_then(Value::as_bool)?;
        let username_present = entry.get("usernamePresent").and_then(Value::as_bool)?;
        let dsid_present = entry.get("dsidPresent").and_then(Value::as_bool)?;
        let alt_dsid_present = entry.get("altDsidPresent").and_then(Value::as_bool)?;
        clean_accounts.push(json!({
            "type": account_type,
            "authenticated": authenticated,
            "primaryAccount": primary_account,
            "managed": managed,
            "identifierPresent": identifier_present,
            "usernamePresent": username_present,
            "dsidPresent": dsid_present,
            "altDsidPresent": alt_dsid_present,
        }));
    }
    let watch_device_present = map.get("watchDevicePresent").and_then(Value::as_bool)?;
    let watch_device_observed_at_ms = parse_epoch_ms(map.get("watchDeviceObservedAtMs"))?;
    let anisette_present = map.get("anisettePresent").and_then(Value::as_bool)?;
    let anisette_observed_at_ms = parse_epoch_ms(map.get("anisetteObservedAtMs"))?;
    let anisette_expires_at_ms = parse_epoch_ms(map.get("anisetteExpiresAtMs"))?;
    let last_error_code =
        parse_optional_upper_code(map.get("lastErrorCode"), MAX_ERROR_CODE_LEN).ok()?;

    let mut clean = serde_json::Map::with_capacity(12);
    clean.insert("version".into(), json!(1));
    clean.insert("pair".into(), Value::String(pair.to_owned()));
    clean.insert("epoch".into(), Value::String(epoch.to_owned()));
    clean.insert("revision".into(), json!(revision));
    clean.insert("observedAtMs".into(), json!(observed_at_ms));
    clean.insert("accounts".into(), Value::Array(clean_accounts));
    clean.insert("watchDevicePresent".into(), json!(watch_device_present));
    clean.insert(
        "watchDeviceObservedAtMs".into(),
        json!(watch_device_observed_at_ms),
    );
    clean.insert("anisettePresent".into(), json!(anisette_present));
    clean.insert(
        "anisetteObservedAtMs".into(),
        json!(anisette_observed_at_ms),
    );
    clean.insert(
        "anisetteExpiresAtMs".into(),
        json!(anisette_expires_at_ms),
    );
    if let Some(code) = last_error_code {
        clean.insert("lastErrorCode".into(), Value::String(code));
    }
    Some(Value::Object(clean))
}

pub(crate) fn parse_watch_account_sync_json(
    raw: &str,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<Value> {
    let map = parse_bounded_json_object(raw, WATCH_ACCOUNT_SYNC_MAX_JSON_BYTES, true)?;
    if !only_allowed_keys(&map, &WATCH_ACCOUNT_SYNC_SNAPSHOT_KEYS) {
        return None;
    }
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return None;
    }
    let (pair, epoch) = parse_expected_pair_epoch(&map, expected_pair, expected_epoch)?;
    let revision = parse_safe_non_negative_int(map.get("revision"))?;
    let observed_at_ms = parse_epoch_ms(map.get("observedAtMs"))?;
    let sync_state = map
        .get("state")
        .and_then(Value::as_str)
        .filter(|s| WATCH_ACCOUNT_SYNC_STATES.contains(s))?;
    let last_operation = parse_optional_upper_code(map.get("lastOperation"), 64).ok()?;
    let last_account_type = parse_optional_account_type(map.get("lastAccountType")).ok()?;
    let last_command = match map.get("lastCommand") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if valid_sync_command(s) => Some(s.clone()),
        _ => return None,
    };
    let last_reply_success = parse_optional_bool(map.get("lastReplySuccess")).ok()?;
    let last_error_domain = match map.get("lastErrorDomain") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if valid_error_domain(s) => Some(s.clone()),
        _ => return None,
    };
    let last_error_code = parse_optional_safe_signed_int(map.get("lastErrorCode")).ok()?;
    let last_error_reason =
        parse_optional_upper_code(map.get("lastErrorReason"), MAX_ERROR_CODE_LEN).ok()?;
    let last_error_chain = match map.get("lastErrorChain") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if valid_error_chain(s) => Some(s.clone()),
        _ => return None,
    };
    let pending_prompt_idn = match map.get("pendingPromptIdn") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if lowercase_token(s) => Some(s.clone()),
        _ => return None,
    };
    let pending_prompt_account_type =
        parse_optional_account_type(map.get("pendingPromptAccountType")).ok()?;
    let pending_prompt_observed_at_ms = parse_epoch_ms(map.get("pendingPromptObservedAtMs"))?;
    let verification_pending = map.get("verificationPending").and_then(Value::as_bool)?;

    let mut clean = serde_json::Map::with_capacity(18);
    clean.insert("version".into(), json!(1));
    clean.insert("pair".into(), Value::String(pair.to_owned()));
    clean.insert("epoch".into(), Value::String(epoch.to_owned()));
    clean.insert("revision".into(), json!(revision));
    clean.insert("observedAtMs".into(), json!(observed_at_ms));
    clean.insert("state".into(), Value::String(sync_state.to_owned()));
    if let Some(v) = last_operation {
        clean.insert("lastOperation".into(), Value::String(v));
    }
    if let Some(v) = last_account_type {
        clean.insert("lastAccountType".into(), Value::String(v));
    }
    if let Some(v) = last_command {
        clean.insert("lastCommand".into(), Value::String(v));
    }
    if let Some(v) = last_reply_success {
        clean.insert("lastReplySuccess".into(), json!(v));
    }
    if let Some(v) = last_error_domain {
        clean.insert("lastErrorDomain".into(), Value::String(v));
    }
    if let Some(v) = last_error_code {
        clean.insert("lastErrorCode".into(), json!(v));
    }
    if let Some(v) = last_error_reason {
        clean.insert("lastErrorReason".into(), Value::String(v));
    }
    if let Some(v) = last_error_chain {
        clean.insert("lastErrorChain".into(), Value::String(v));
    }
    if let Some(v) = pending_prompt_idn {
        clean.insert("pendingPromptIdn".into(), Value::String(v));
    }
    if let Some(v) = pending_prompt_account_type {
        clean.insert("pendingPromptAccountType".into(), Value::String(v));
    }
    clean.insert(
        "pendingPromptObservedAtMs".into(),
        json!(pending_prompt_observed_at_ms),
    );
    clean.insert("verificationPending".into(), json!(verification_pending));
    Some(Value::Object(clean))
}

impl State {
    pub(crate) fn set_apple_account(&mut self, value: Value, source_epoch: u64) {
        let rev = value.get("revision").and_then(Value::as_i64);
        self.apple_account_revision = rev;
        self.apple_account_updated_at = value.get("updatedAtMs").and_then(Value::as_i64);
        self.apple_account_phase = value
            .get("phase")
            .and_then(Value::as_str)
            .map(str::to_owned);
        self.apple_account_signed_in = value
            .get("signedIn")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        self.apple_account_source_epoch = source_epoch;
        self.apple_account_source_revision = rev;
        self.apple_account = Some(value);
        self.apple_account_seq = self.apple_account_seq.wrapping_add(1);
    }

    pub(crate) fn clear_apple_account(&mut self) {
        self.apple_account = None;
        self.apple_account_revision = None;
        self.apple_account_updated_at = None;
        self.apple_account_phase = None;
        self.apple_account_signed_in = false;
        self.apple_account_source_revision = None;
        self.apple_account_seq = self.apple_account_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_accounts(&mut self, value: Value) {
        self.watch_accounts_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_accounts_epoch = value.get("epoch").and_then(Value::as_str).map(str::to_owned);
        self.watch_accounts_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_accounts_observed_at = value.get("observedAtMs").and_then(Value::as_i64);
        self.watch_accounts = Some(value);
        self.watch_accounts_seq = self.watch_accounts_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_accounts(&mut self) {
        self.watch_accounts = None;
        self.watch_accounts_pair = None;
        self.watch_accounts_epoch = None;
        self.watch_accounts_revision = None;
        self.watch_accounts_observed_at = None;
        self.watch_accounts_seq = self.watch_accounts_seq.wrapping_add(1);
    }

    pub(crate) fn set_watch_account_sync(&mut self, value: Value) {
        self.watch_account_sync_pair = value.get("pair").and_then(Value::as_str).map(str::to_owned);
        self.watch_account_sync_epoch =
            value.get("epoch").and_then(Value::as_str).map(str::to_owned);
        self.watch_account_sync_revision = value.get("revision").and_then(Value::as_i64);
        self.watch_account_sync_observed_at = value.get("observedAtMs").and_then(Value::as_i64);
        let state_str = value
            .get("state")
            .and_then(Value::as_str)
            .map(str::to_owned);
        let has_prompt = state_str.as_deref() == Some("PROMPT_PENDING")
            && value.get("pendingPromptIdn").and_then(Value::as_str).is_some();
        self.watch_account_sync_state = state_str;
        self.watch_account_sync_has_pending_prompt = has_prompt;
        self.watch_account_sync = Some(value);
        self.watch_account_sync_seq = self.watch_account_sync_seq.wrapping_add(1);
    }

    pub(crate) fn clear_watch_account_sync(&mut self) {
        self.watch_account_sync = None;
        self.watch_account_sync_pair = None;
        self.watch_account_sync_epoch = None;
        self.watch_account_sync_revision = None;
        self.watch_account_sync_observed_at = None;
        self.watch_account_sync_state = None;
        self.watch_account_sync_has_pending_prompt = false;
        self.watch_account_sync_seq = self.watch_account_sync_seq.wrapping_add(1);
    }

    /// Observes a `DESKTOP_APPLE_ACCOUNT_V1:` line regardless of Watch `phase` or readiness.
    /// Returns `true` if the line was an Apple Account line (never logged to `state.journal`).
    pub(crate) fn observe_apple_account_line(&mut self, line: &str, source_epoch: u64) -> bool {
        if line.starts_with("BRIDGE_APPLE_ACCOUNT_V1:") {
            return true;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_APPLE_ACCOUNT_V1:") {
            if let Some(projected) = parse_apple_account_json(raw) {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                let accept = if self.apple_account_source_epoch == source_epoch {
                    self.apple_account_source_revision
                        .is_none_or(|prev| next_rev >= prev)
                } else {
                    true
                };
                if accept {
                    self.set_apple_account(projected, source_epoch);
                }
            }
            return true;
        }
        false
    }

    pub(super) fn observe_account_line(&mut self, line: &str) -> bool {
        if self.observe_apple_account_line(line, self.epoch) {
            return true;
        }
        if line.starts_with("BRIDGE_WATCH_ACCOUNTS_V1:") {
            return true;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WATCH_ACCOUNTS_V1:") {
            if let Some((expected_pair, expected_epoch)) = self.verified_session_ids()
                && let Some(projected) =
                    parse_watch_accounts_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_accounts_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_accounts(projected);
                    self.pending_initial_accounts_epoch = None;
                }
            }
            return true;
        }
        if line.starts_with("BRIDGE_WATCH_ACCOUNT_SYNC_V1:") {
            return true;
        }
        if let Some(raw) = line.strip_prefix("DESKTOP_WATCH_ACCOUNT_SYNC_V1:") {
            if let Some((expected_pair, expected_epoch)) = self.verified_session_ids()
                && let Some(projected) =
                    parse_watch_account_sync_json(raw, expected_pair, Some(expected_epoch))
            {
                let next_rev = projected
                    .get("revision")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if self
                    .watch_account_sync_revision
                    .is_none_or(|prev| next_rev >= prev)
                {
                    self.set_watch_account_sync(projected);
                }
            }
            return true;
        }
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TEST_PAIR: &str = "11111111-1111-4111-8111-111111111111";
    const TEST_EPOCH: &str = "22222222-2222-4222-8222-222222222222";

    fn sample_sync_json(last_error_chain: Option<Value>) -> String {
        let mut obj = serde_json::Map::new();
        obj.insert("version".into(), json!(1));
        obj.insert("pair".into(), json!(TEST_PAIR));
        obj.insert("epoch".into(), json!(TEST_EPOCH));
        obj.insert("revision".into(), json!(7));
        obj.insert("observedAtMs".into(), json!(1_766_810_002_000_i64));
        obj.insert("state".into(), json!("FAILED"));
        obj.insert("lastErrorDomain".into(), json!("AKAuthenticationError"));
        obj.insert("lastErrorCode".into(), json!(-7005));
        obj.insert("lastErrorReason".into(), json!("WATCH_REPLY_ERROR"));
        if let Some(chain) = last_error_chain {
            obj.insert("lastErrorChain".into(), chain);
        }
        obj.insert("pendingPromptObservedAtMs".into(), json!(0));
        obj.insert("verificationPending".into(), json!(false));
        Value::Object(obj).to_string()
    }

    #[test]
    fn parse_watch_account_sync_accepts_valid_last_error_chain() {
        let chain =
            "AKAuthenticationError:-7005 -> NSURLErrorDomain:-1009; com.apple.core_data:134060,0";
        let raw = sample_sync_json(Some(json!(chain)));
        let parsed = parse_watch_account_sync_json(&raw, TEST_PAIR, Some(TEST_EPOCH))
            .expect("valid lastErrorChain should pass");
        assert_eq!(
            parsed.get("lastErrorChain").and_then(Value::as_str),
            Some(chain)
        );

        let single = sample_sync_json(Some(json!("A")));
        let parsed_single = parse_watch_account_sync_json(&single, TEST_PAIR, Some(TEST_EPOCH))
            .expect("1-byte lastErrorChain should pass");
        assert_eq!(
            parsed_single.get("lastErrorChain").and_then(Value::as_str),
            Some("A")
        );

        let max_chain = "a".repeat(MAX_ERROR_CHAIN_LEN);
        let raw_max = sample_sync_json(Some(json!(max_chain)));
        let parsed_max = parse_watch_account_sync_json(&raw_max, TEST_PAIR, Some(TEST_EPOCH))
            .expect("256-byte lastErrorChain should pass");
        assert_eq!(
            parsed_max.get("lastErrorChain").and_then(Value::as_str),
            Some(max_chain.as_str())
        );
    }

    #[test]
    fn parse_watch_account_sync_omits_absent_or_null_last_error_chain() {
        let absent = sample_sync_json(None);
        let parsed_absent = parse_watch_account_sync_json(&absent, TEST_PAIR, Some(TEST_EPOCH))
            .expect("absent lastErrorChain should pass");
        assert!(parsed_absent.get("lastErrorChain").is_none());

        let null_val = sample_sync_json(Some(Value::Null));
        let parsed_null = parse_watch_account_sync_json(&null_val, TEST_PAIR, Some(TEST_EPOCH))
            .expect("null lastErrorChain should pass");
        assert!(parsed_null.get("lastErrorChain").is_none());
    }

    #[test]
    fn parse_watch_account_sync_rejects_invalid_or_pii_last_error_chain() {
        let oversized = "a".repeat(MAX_ERROR_CHAIN_LEN + 1);
        let invalid_cases: Vec<Value> = vec![
            json!(""),
            json!(" "),
            json!(" bad"),
            json!("bad "),
            json!("user@icloud.com"),
            json!("NSURLErrorDomain:-1009/path"),
            json!("AKAuthenticationError:-7005\nsecond"),
            json!("AKAuthenticationError:-7005\tbad"),
            json!("ошибка:1"),
            json!(oversized),
            json!(12345),
            json!(true),
            json!(["NSURLErrorDomain:-1009"]),
        ];

        for invalid in invalid_cases {
            let raw = sample_sync_json(Some(invalid.clone()));
            assert!(
                parse_watch_account_sync_json(&raw, TEST_PAIR, Some(TEST_EPOCH)).is_none(),
                "expected invalid lastErrorChain to be rejected: {invalid}"
            );
        }
    }
}
