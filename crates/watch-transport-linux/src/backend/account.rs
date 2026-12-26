//! Phase A4 Desktop Apple Account FFI command handlers, `AWA1` TLV encoding,
//! offline `account_child` lifecycle management, and Watch accounts/sync projections.

use super::{LinuxBackend, generate_uuid_v4};
use crate::state::{State, token};
use serde_json::{Value, json};
use std::{
    collections::HashSet,
    io::Write,
    path::Path,
    process::Stdio,
    sync::{Arc, atomic::Ordering},
    time::Duration,
};
use zeroize::{Zeroize, Zeroizing};

const AWA1_MAGIC: &[u8; 4] = b"AWA1";
const AWA1_VERSION: u8 = 1;
pub(crate) const AWA1_MAX_FRAME: usize = 16 * 1024;
const AWA1_MAX_FIELDS: usize = 16;

const ACTION_GET_STATUS: u8 = 1;
const ACTION_BEGIN_SIGN_IN: u8 = 2;
const ACTION_TRIGGER_2FA: u8 = 3;
const ACTION_SUBMIT_2FA_CODE: u8 = 4;
const ACTION_REQUEST_SMS_CODE: u8 = 5;
const ACTION_SUBMIT_SMS_CODE: u8 = 6;
const ACTION_CANCEL_SIGN_IN: u8 = 7;
const ACTION_SIGN_OUT: u8 = 8;
const ACTION_SYNC_WATCH_ACCOUNT: u8 = 9;
const ACTION_DELETE_WATCH_ACCOUNT: u8 = 10;
const ACTION_RESPOND_PROMPT: u8 = 11;
const ACTION_CANCEL_PROMPT: u8 = 12;

const TAG_APPLE_ID_UTF8: u8 = 0x01;
const TAG_PASSWORD_UTF8: u8 = 0x02;
const TAG_ANISETTE_MODE_ASCII: u8 = 0x03;
const TAG_COMPANION_ANISETTE_URL_UTF8: u8 = 0x04;
const TAG_TWO_FACTOR_CODE_UTF8: u8 = 0x05;
const TAG_PHONE_ID_INT32_BE: u8 = 0x06;
const TAG_FLAGS: u8 = 0x07;
const TAG_ACCOUNT_TYPE_ASCII: u8 = 0x08;
const TAG_RAW_PASSWORD_UTF8: u8 = 0x09;
const TAG_PROMPT_IDN_ASCII: u8 = 0x0A;
const TAG_CREDENTIAL_UTF8: u8 = 0x0B;
const TAG_REQUEST_ID_ASCII: u8 = 0x0C;

const FLAG_REMOVE_FROM_WATCH: u8 = 0x01;
const FLAG_SKIP_INVENTORY_CHECK: u8 = 0x02;

const ACCOUNT_TYPE_ITUNES_STORE: &str = "com.apple.account.iTunesStore";
const ACCOUNT_TYPE_APPLE_ACCOUNT: &str = "com.apple.account.AppleAccount";

const MAX_APPLE_ID_BYTES: usize = 320;
const MAX_PASSWORD_BYTES: usize = 512;
const MAX_CREDENTIAL_BYTES: usize = 8192;
const MAX_ANISETTE_URL_LEN: usize = 256;
pub(crate) const APPLE_ACCOUNT_VAULT_MAX_WIPE_BYTES: usize = 512 * 1024;

const SECRET_REQUEST_KEYS: [&str; 6] = [
    "appleIdB64",
    "passwordB64",
    "twoFactorCodeB64",
    "rawPasswordB64",
    "credentialB64",
    "companionAnisetteUrl",
];

fn rejected(error_code: &str) -> Value {
    json!({
        "status": "REJECTED",
        "accepted": false,
        "errorCode": error_code,
    })
}

fn unavailable(error_code: &str) -> Value {
    json!({
        "status": "UNAVAILABLE",
        "accepted": false,
        "errorCode": error_code,
    })
}

fn queued(request_id: String) -> Value {
    json!({
        "status": "QUEUED",
        "accepted": true,
        "requestId": request_id,
    })
}

pub(super) fn zeroize_request_secrets(request: &mut Value) {
    if let Some(obj) = request.as_object_mut() {
        for key in SECRET_REQUEST_KEYS {
            if let Some(Value::String(mut raw)) = obj.remove(key) {
                raw.zeroize();
            }
        }
    }
}

fn extract_secret_b64(
    request: &mut Value,
    key: &str,
    max_decoded_bytes: usize,
) -> Result<Option<Zeroizing<Vec<u8>>>, &'static str> {
    let Some(val) = request.as_object_mut().and_then(|obj| obj.remove(key)) else {
        return Ok(None);
    };
    match val {
        Value::Null => Ok(None),
        Value::String(mut raw_b64) => {
            let max_b64 = max_decoded_bytes.div_ceil(3) * 4;
            let result = if raw_b64.is_empty() || raw_b64.len() > max_b64 {
                Err("INVALID_ARGUMENT")
            } else if let Some(decoded) = crate::b64::decode(&raw_b64) {
                let z = Zeroizing::new(decoded);
                if z.is_empty() || z.len() > max_decoded_bytes {
                    Err("INVALID_ARGUMENT")
                } else {
                    Ok(Some(z))
                }
            } else {
                Err("INVALID_ARGUMENT")
            };
            raw_b64.zeroize();
            result
        }
        _ => Err("INVALID_ARGUMENT"),
    }
}

fn is_valid_utf8_no_ctrl(bytes: &[u8]) -> bool {
    let Ok(s) = std::str::from_utf8(bytes) else {
        return false;
    };
    !s.trim().is_empty() && !s.chars().any(char::is_control)
}

fn is_valid_utf8_secret(bytes: &[u8]) -> bool {
    let Ok(s) = std::str::from_utf8(bytes) else {
        return false;
    };
    !s.is_empty() && !s.bytes().any(|b| matches!(b, 0 | b'\r' | b'\n'))
}

fn is_valid_six_digit_code(bytes: &[u8]) -> bool {
    bytes.len() == 6 && bytes.iter().all(u8::is_ascii_digit)
}

pub(crate) fn is_valid_companion_anisette_url(url: &str) -> bool {
    if url.is_empty()
        || url.len() > MAX_ANISETTE_URL_LEN
        || url.chars().any(|c| c.is_control() || c.is_whitespace())
        || url.contains('#')
    {
        return false;
    }
    let Some(rest) = url.strip_prefix("https://") else {
        return false;
    };
    let authority = rest.split(['/', '?']).next().unwrap_or("");
    if authority.is_empty() || authority.contains('@') {
        return false;
    }
    // Reject empty host (e.g. "https://:443") or bare brackets.
    if let Some(bracket_rest) = authority.strip_prefix('[') {
        let Some((host, after)) = bracket_rest.split_once(']') else {
            return false;
        };
        if host.is_empty() {
            return false;
        }
        if !after.is_empty() {
            let Some(port) = after.strip_prefix(':') else {
                return false;
            };
            return port.parse::<u16>().is_ok_and(|p| p > 0);
        }
        return true;
    }
    let (host, port_opt) = match authority.split_once(':') {
        Some((h, p)) => (h, Some(p)),
        None => (authority, None),
    };
    if host.is_empty()
        || host.starts_with('.')
        || host.ends_with('.')
        || host.contains("..")
        || !host
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-'))
    {
        return false;
    }
    if let Some(port) = port_opt {
        return port.parse::<u16>().is_ok_and(|p| p > 0);
    }
    true
}

fn normalize_anisette_mode(raw: Option<&str>) -> Option<&'static str> {
    match raw?.trim() {
        "watch_direct" | "WATCH_DIRECT" => Some("watch_direct"),
        "companion_proxied" | "COMPANION_PROXIED" => Some("companion_proxied"),
        _ => None,
    }
}

fn valid_sync_account_type(raw: Option<&str>) -> Option<&'static str> {
    match raw? {
        ACCOUNT_TYPE_ITUNES_STORE => Some(ACCOUNT_TYPE_ITUNES_STORE),
        ACCOUNT_TYPE_APPLE_ACCOUNT => Some(ACCOUNT_TYPE_APPLE_ACCOUNT),
        _ => None,
    }
}

pub(crate) fn encode_awa1_tlv(
    action_code: u8,
    fields: &[(u8, &[u8])],
) -> Result<Zeroizing<Vec<u8>>, &'static str> {
    if fields.len() > AWA1_MAX_FIELDS {
        return Err("INVALID_ARGUMENT");
    }
    let mut total_len: usize = 4 + 1 + 1 + 1;
    let mut seen_tags = HashSet::with_capacity(fields.len());
    for &(tag, val) in fields {
        if !seen_tags.insert(tag) || val.len() > u16::MAX as usize {
            return Err("INVALID_ARGUMENT");
        }
        total_len = total_len
            .checked_add(3)
            .and_then(|n| n.checked_add(val.len()))
            .filter(|&n| n <= AWA1_MAX_FRAME)
            .ok_or("INVALID_ARGUMENT")?;
    }
    let mut out = Zeroizing::new(Vec::with_capacity(total_len));
    out.extend_from_slice(AWA1_MAGIC);
    out.push(AWA1_VERSION);
    out.push(action_code);
    out.push(fields.len() as u8);
    for &(tag, val) in fields {
        out.push(tag);
        out.extend_from_slice(&(val.len() as u16).to_be_bytes());
        out.extend_from_slice(val);
    }
    Ok(out)
}

pub(crate) fn encode_awa1_wire_line(
    action_code: u8,
    fields: &[(u8, &[u8])],
) -> Result<Zeroizing<String>, &'static str> {
    let tlv = encode_awa1_tlv(action_code, fields)?;
    let b64 = Zeroizing::new(crate::b64::encode(&tlv));
    let mut line = Zeroizing::new(String::with_capacity(
        "DESKTOP_APPLE_ACCOUNT_SEND_V1:".len() + b64.len(),
    ));
    line.push_str("DESKTOP_APPLE_ACCOUNT_SEND_V1:");
    line.push_str(&b64);
    Ok(line)
}

/// Symlink-safe best-effort zero-overwrite and removal of a private vault file.
pub(crate) fn secure_wipe_and_remove_file(path: &Path, max_wipe_bytes: usize) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.file_type().is_file() {
        return;
    }
    let mut perms = meta.permissions();
    if perms.readonly() {
        perms.set_readonly(false);
        let _ = std::fs::set_permissions(path, perms);
    }
    let wipe_len = usize::try_from(meta.len())
        .unwrap_or(max_wipe_bytes)
        .min(max_wipe_bytes);
    if wipe_len > 0 {
        let mut opts = std::fs::OpenOptions::new();
        opts.write(true);
        #[cfg(target_os = "linux")]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.custom_flags(libc::O_NOFOLLOW);
        }
        if let Ok(mut file) = opts.open(path) {
            let zeros = [0u8; 8192];
            let mut remaining = wipe_len;
            while remaining > 0 {
                let chunk = remaining.min(zeros.len());
                if file.write_all(&zeros[..chunk]).is_err() {
                    break;
                }
                remaining -= chunk;
            }
            let _ = file.sync_all();
        }
    }
    let _ = std::fs::remove_file(path);
}

impl LinuxBackend {
    pub(crate) fn account_available(&self) -> bool {
        #[cfg(not(target_os = "windows"))]
        {
            self.helper.is_file() && self.protocol.join("watch-linux-protocol.jar").is_file()
        }
        #[cfg(target_os = "windows")]
        {
            self.helper.is_file()
                && self.protocol.join("watch-windows-protocol.jar").is_file()
                && self.java().is_file()
        }
    }

    pub(super) fn clear_account_input(&self) {
        if let Ok(mut guard) = self.account_input.lock() {
            *guard = None;
        }
    }

    pub(super) fn set_account_input(&self, stdin: Option<std::process::ChildStdin>) {
        if let Ok(mut guard) = self.account_input.lock() {
            *guard = stdin;
        }
    }

    pub(super) fn reap_account_child(&mut self) {
        let ended = if let Some(child) = self.account_child.as_mut() {
            !matches!(child.try_wait(), Ok(None))
        } else {
            false
        };
        if ended {
            self.account_epoch.fetch_add(1, Ordering::AcqRel);
            self.clear_account_input();
            if let Some(mut child) = self.account_child.take() {
                let _ = crate::worker::finish_child(&mut child, Duration::ZERO);
            }
        }
    }

    /// Stops and reaps any offline `account_child`. MUST be called with ZERO mutexes held!
    pub(super) fn stop_account_child(&mut self) {
        self.account_epoch.fetch_add(1, Ordering::AcqRel);
        if self.account_child.is_some() {
            if let Ok(mut guard) = self.account_input.lock()
                && let Some(input) = guard.as_mut()
            {
                let _ = input.write_all(b"STOP\n").and_then(|()| input.flush());
            }
            self.clear_account_input();
            if let Some(mut child) = self.account_child.take() {
                let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
            }
        } else {
            self.clear_account_input();
        }
    }

    fn ensure_account_child(&mut self) -> Result<(), &'static str> {
        self.reap_account_child();
        if self.child.is_some() || self.account_child.is_some() {
            return Ok(());
        }
        if !self.account_available() {
            return Err("ACCOUNT_UNAVAILABLE");
        }
        let result = self
            .java_command()
            .arg(format!("-Dwatch.files={}", self.state_dir.display()))
            .arg(format!(
                "-Dwatch.tmp={}",
                self.state_dir.join("tmp").display()
            ))
            .args(["-cp"])
            .arg(self.protocol.join("*"))
            .arg(self.host_class())
            .arg(&self.helper)
            .arg("account")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .spawn();
        match result {
            Ok(mut child) => {
                self.set_account_input(child.stdin.take());
                let output = child.stdout.take().expect("piped stdout");
                let state = Arc::clone(&self.state);
                let account_epoch = Arc::clone(&self.account_epoch);
                let expected_epoch = account_epoch.fetch_add(1, Ordering::AcqRel) + 1;
                std::thread::spawn(move || {
                    crate::worker::read_account_events(output, state, account_epoch, expected_epoch)
                });
                self.account_child = Some(child);
                Ok(())
            }
            Err(_) => Err("ACCOUNT_UNAVAILABLE"),
        }
    }

    /// Writes a private command line directly to the active JVM stdin without logging.
    pub(super) fn send_sensitive(&mut self, line: Zeroizing<String>) -> Result<(), &'static str> {
        let using_main = self.child.is_some();
        let target = if using_main {
            &self.input
        } else {
            &self.account_input
        };
        let wrote = target.lock().ok().and_then(|mut guard| {
            guard.as_mut().map(|input| {
                input
                    .write_all(line.as_bytes())
                    .and_then(|()| input.write_all(b"\n"))
                    .and_then(|()| input.flush())
            })
        });
        drop(line);
        match wrote {
            Some(Ok(())) => Ok(()),
            _ => {
                if using_main {
                    self.state
                        .lock()
                        .unwrap()
                        .fail("Protocol command input is unavailable");
                    self.clear_input();
                } else {
                    self.stop_account_child();
                }
                Err("ACCOUNT_UNAVAILABLE")
            }
        }
    }

    pub(super) fn maybe_request_initial_accounts(&mut self) {
        if self.child.is_none() {
            return;
        }
        let epoch = {
            let mut state = self.state.lock().unwrap();
            if !state.ready || !state.verified {
                return;
            }
            let pending = state.pending_initial_accounts_epoch.take();
            match (pending, state.transport_epoch.as_deref()) {
                (Some(epoch), Some(current)) if epoch == current => epoch,
                _ => return,
            }
        };
        let request_id = generate_uuid_v4();
        let _ = self.send(&format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_ACCOUNTS"
        ));
    }

    pub(super) fn append_account_watch_snapshot(
        state: &State,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        if let Some(accounts) = &state.watch_accounts
            && accounts["pair"].as_str() == state.pair_id.as_deref()
            && accounts["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(rev) = state.watch_accounts_revision {
                obj.insert("watchAccountsRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_accounts_observed_at {
                obj.insert("watchAccountsObservedAt".into(), json!(ts));
            }
            if let Some(pair) = state.watch_accounts_pair.as_deref() {
                obj.insert("watchAccountsPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_accounts_epoch.as_deref() {
                obj.insert("watchAccountsEpoch".into(), json!(epoch));
            }
        }
        if let Some(sync) = &state.watch_account_sync
            && sync["pair"].as_str() == state.pair_id.as_deref()
            && sync["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(rev) = state.watch_account_sync_revision {
                obj.insert("watchAccountSyncRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_account_sync_observed_at {
                obj.insert("watchAccountSyncObservedAt".into(), json!(ts));
            }
            if let Some(st) = state.watch_account_sync_state.as_deref() {
                obj.insert("watchAccountSyncState".into(), json!(st));
            }
            if let Some(pair) = state.watch_account_sync_pair.as_deref() {
                obj.insert("watchAccountSyncPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_account_sync_epoch.as_deref() {
                obj.insert("watchAccountSyncEpoch".into(), json!(epoch));
            }
        }
    }

    fn require_live_watch_session(&self, request: &Value) -> Result<String, Value> {
        let state = self.state.lock().unwrap();
        if self.child.is_none() || !state.ready || !state.verified {
            return Err(unavailable("WATCH_NOT_CONNECTED"));
        }
        let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
            return Err(unavailable("WATCH_NOT_CONNECTED"));
        };
        if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null()) {
            let Some(pair) = raw_pair.as_str() else {
                return Err(rejected("SESSION_MISMATCH"));
            };
            if state.pair_id.as_deref() != Some(pair) {
                return Err(rejected("SESSION_MISMATCH"));
            }
        }
        if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null()) {
            let Some(expected_epoch) = raw_epoch.as_str() else {
                return Err(rejected("SESSION_MISMATCH"));
            };
            if expected_epoch != epoch {
                return Err(rejected("SESSION_MISMATCH"));
            }
        }
        Ok(epoch.to_owned())
    }

    pub(super) fn cmd_get_apple_account_state(&mut self) -> Value {
        let has_snapshot = self.state.lock().unwrap().apple_account.is_some();
        if !has_snapshot
            && self.child.is_none()
            && self.account_child.is_none()
            && self.account_available()
            && self.ensure_account_child().is_ok()
        {
            let request_id = generate_uuid_v4();
            if let Ok(line) = encode_awa1_wire_line(
                ACTION_GET_STATUS,
                &[(TAG_REQUEST_ID_ASCII, request_id.as_bytes())],
            ) {
                let _ = self.send_sensitive(line);
            }
        }
        let state = self.state.lock().unwrap();
        json!({
            "status": "OK",
            "appleAccount": state.apple_account.clone().unwrap_or(Value::Null),
            "appleAccountRevision": state.apple_account_revision,
            "appleAccountUpdatedAt": state.apple_account_updated_at,
            "appleAccountSeq": state.apple_account_seq,
        })
    }

    pub(super) fn cmd_get_watch_accounts(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_accounts_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(accounts) = &state.watch_accounts
            && accounts["pair"].as_str() == state.pair_id.as_deref()
            && accounts["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            return json!({
                "status": "OK",
                "watchAccounts": accounts.clone(),
                "watchAccountsLive": true,
                "watchAccountsRevision": state.watch_accounts_revision,
                "watchAccountsObservedAt": state.watch_accounts_observed_at,
                "watchAccountsSeq": seq,
            });
        }
        json!({
            "status": "OK",
            "watchAccounts": Value::Null,
            "watchAccountsLive": false,
            "watchAccountsRevision": Value::Null,
            "watchAccountsObservedAt": Value::Null,
            "watchAccountsSeq": seq,
        })
    }

    pub(super) fn cmd_get_watch_account_sync(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_account_sync_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(sync) = &state.watch_account_sync
            && sync["pair"].as_str() == state.pair_id.as_deref()
            && sync["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            return json!({
                "status": "OK",
                "watchAccountSync": sync.clone(),
                "watchAccountSyncLive": true,
                "watchAccountSyncRevision": state.watch_account_sync_revision,
                "watchAccountSyncObservedAt": state.watch_account_sync_observed_at,
                "watchAccountSyncSeq": seq,
            });
        }
        json!({
            "status": "OK",
            "watchAccountSync": Value::Null,
            "watchAccountSyncLive": false,
            "watchAccountSyncRevision": Value::Null,
            "watchAccountSyncObservedAt": Value::Null,
            "watchAccountSyncSeq": seq,
        })
    }

    pub(super) fn cmd_refresh_watch_accounts(&mut self, request: &Value) -> Value {
        let epoch = match self.require_live_watch_session(request) {
            Ok(epoch) => epoch,
            Err(err) => return err,
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_ACCOUNTS");
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            queued(request_id)
        } else {
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_refresh_watch_anisette(&mut self, request: &Value) -> Value {
        let epoch = match self.require_live_watch_session(request) {
            Ok(epoch) => epoch,
            Err(err) => return err,
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_ANISETTE");
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            queued(request_id)
        } else {
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_apple_account_begin_sign_in(&mut self, request: &mut Value) -> Value {
        let apple_id = match extract_secret_b64(request, "appleIdB64", MAX_APPLE_ID_BYTES) {
            Ok(Some(v)) if is_valid_utf8_no_ctrl(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_ARGUMENT");
            }
        };
        let password = match extract_secret_b64(request, "passwordB64", MAX_PASSWORD_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_ARGUMENT");
            }
        };
        let Some(mode) = normalize_anisette_mode(request["anisetteMode"].as_str()) else {
            zeroize_request_secrets(request);
            return rejected("INVALID_ANISETTE_MODE");
        };
        let companion_url: Option<Zeroizing<String>> = match request
            .as_object_mut()
            .and_then(|obj| obj.remove("companionAnisetteUrl"))
        {
            None | Some(Value::Null) => None,
            Some(Value::String(s)) => {
                let trimmed = s.trim().to_owned();
                let mut raw = s;
                raw.zeroize();
                if trimmed.is_empty() {
                    None
                } else {
                    Some(Zeroizing::new(trimmed))
                }
            }
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_ANISETTE_URL");
            }
        };
        zeroize_request_secrets(request);

        if mode == "companion_proxied" {
            let Some(url) = companion_url.as_deref() else {
                return rejected("INVALID_ANISETTE_URL");
            };
            if !is_valid_companion_anisette_url(url) {
                return rejected("INVALID_ANISETTE_URL");
            }
        } else {
            let watch_ready = self.child.is_some() && self.state.lock().unwrap().ready;
            if !watch_ready {
                return unavailable("WATCH_NOT_CONNECTED");
            }
            if let Some(url) = companion_url.as_deref()
                && !is_valid_companion_anisette_url(url)
            {
                return rejected("INVALID_ANISETTE_URL");
            }
        }

        if let Err(code) = self.ensure_account_child() {
            return unavailable(code);
        }
        let request_id = generate_uuid_v4();
        let mut fields: Vec<(u8, &[u8])> = vec![
            (TAG_APPLE_ID_UTF8, apple_id.as_slice()),
            (TAG_PASSWORD_UTF8, password.as_slice()),
            (TAG_ANISETTE_MODE_ASCII, mode.as_bytes()),
            (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
        ];
        if let Some(url) = companion_url.as_deref() {
            fields.push((TAG_COMPANION_ANISETTE_URL_UTF8, url.as_bytes()));
        }
        let Ok(line) = encode_awa1_wire_line(ACTION_BEGIN_SIGN_IN, &fields) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(code) => unavailable(code),
        }
    }

    pub(super) fn cmd_apple_account_trigger_two_factor(&mut self) -> Value {
        if let Err(code) = self.ensure_account_child() {
            return unavailable(code);
        }
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_TRIGGER_2FA,
            &[(TAG_REQUEST_ID_ASCII, request_id.as_bytes())],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(code) => unavailable(code),
        }
    }

    pub(super) fn cmd_apple_account_submit_two_factor_code(
        &mut self,
        request: &mut Value,
    ) -> Value {
        let code = match extract_secret_b64(request, "twoFactorCodeB64", 16) {
            Ok(Some(v)) if is_valid_six_digit_code(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_TWO_FACTOR_CODE");
            }
        };
        zeroize_request_secrets(request);
        if let Err(err) = self.ensure_account_child() {
            return unavailable(err);
        }
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_SUBMIT_2FA_CODE,
            &[
                (TAG_TWO_FACTOR_CODE_UTF8, code.as_slice()),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_apple_account_request_sms_code(&mut self, request: &Value) -> Value {
        let Some(phone_id) = request
            .get("phoneId")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
        else {
            return rejected("INVALID_ARGUMENT");
        };
        if let Err(err) = self.ensure_account_child() {
            return unavailable(err);
        }
        let request_id = generate_uuid_v4();
        let phone_bytes = phone_id.to_be_bytes();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_REQUEST_SMS_CODE,
            &[
                (TAG_PHONE_ID_INT32_BE, &phone_bytes),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_apple_account_submit_sms_code(&mut self, request: &mut Value) -> Value {
        let Some(phone_id) = request
            .get("phoneId")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
        else {
            zeroize_request_secrets(request);
            return rejected("INVALID_ARGUMENT");
        };
        let code = match extract_secret_b64(request, "twoFactorCodeB64", 16) {
            Ok(Some(v)) if is_valid_six_digit_code(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_TWO_FACTOR_CODE");
            }
        };
        zeroize_request_secrets(request);
        if let Err(err) = self.ensure_account_child() {
            return unavailable(err);
        }
        let request_id = generate_uuid_v4();
        let phone_bytes = phone_id.to_be_bytes();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_SUBMIT_SMS_CODE,
            &[
                (TAG_TWO_FACTOR_CODE_UTF8, code.as_slice()),
                (TAG_PHONE_ID_INT32_BE, &phone_bytes),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_apple_account_cancel_sign_in(&mut self) -> Value {
        if let Err(err) = self.ensure_account_child() {
            return unavailable(err);
        }
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_CANCEL_SIGN_IN,
            &[(TAG_REQUEST_ID_ASCII, request_id.as_bytes())],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_apple_account_sign_out(&mut self, request: &Value) -> Value {
        let remove_from_watch = match request.get("removeFromWatch") {
            None | Some(Value::Null) => false,
            Some(Value::Bool(b)) => *b,
            _ => return rejected("INVALID_ARGUMENT"),
        };
        if let Err(err) = self.ensure_account_child() {
            return unavailable(err);
        }
        let request_id = generate_uuid_v4();
        let flags = [if remove_from_watch {
            FLAG_REMOVE_FROM_WATCH
        } else {
            0u8
        }];
        let Ok(line) = encode_awa1_wire_line(
            ACTION_SIGN_OUT,
            &[
                (TAG_FLAGS, &flags),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_sync_watch_apple_account(&mut self, request: &mut Value) -> Value {
        let raw_password = match extract_secret_b64(request, "rawPasswordB64", MAX_PASSWORD_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => Some(v),
            Ok(None) => None,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_ARGUMENT");
            }
        };
        zeroize_request_secrets(request);

        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(account_type) = valid_sync_account_type(request["accountType"].as_str()) else {
            return rejected("INVALID_ACCOUNT_TYPE");
        };
        let skip_inventory_check = match request.get("skipInventoryCheck") {
            None | Some(Value::Null) => false,
            Some(Value::Bool(b)) => *b,
            _ => return rejected("INVALID_ARGUMENT"),
        };
        let flags = [if skip_inventory_check {
            FLAG_SKIP_INVENTORY_CHECK
        } else {
            0u8
        }];
        let request_id = generate_uuid_v4();
        let mut fields: Vec<(u8, &[u8])> = vec![
            (TAG_ACCOUNT_TYPE_ASCII, account_type.as_bytes()),
            (TAG_FLAGS, &flags),
            (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
        ];
        if let Some(pw) = raw_password.as_ref() {
            fields.push((TAG_RAW_PASSWORD_UTF8, pw.as_slice()));
        }
        let Ok(line) = encode_awa1_wire_line(ACTION_SYNC_WATCH_ACCOUNT, &fields) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_delete_watch_apple_account(&mut self, request: &Value) -> Value {
        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(account_type) = valid_sync_account_type(request["accountType"].as_str()) else {
            return rejected("INVALID_ACCOUNT_TYPE");
        };
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_DELETE_WATCH_ACCOUNT,
            &[
                (TAG_ACCOUNT_TYPE_ASCII, account_type.as_bytes()),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_respond_watch_account_prompt(&mut self, request: &mut Value) -> Value {
        let credential = match extract_secret_b64(request, "credentialB64", MAX_CREDENTIAL_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return rejected("INVALID_ARGUMENT");
            }
        };
        zeroize_request_secrets(request);

        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(prompt_idn) = request["promptIdn"].as_str().filter(|s| token(s)) else {
            return rejected("INVALID_PROMPT_ID");
        };
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_RESPOND_PROMPT,
            &[
                (TAG_PROMPT_IDN_ASCII, prompt_idn.as_bytes()),
                (TAG_CREDENTIAL_UTF8, credential.as_slice()),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }

    pub(super) fn cmd_cancel_watch_account_prompt(&mut self, request: &Value) -> Value {
        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(prompt_idn) = request["promptIdn"].as_str().filter(|s| token(s)) else {
            return rejected("INVALID_PROMPT_ID");
        };
        let request_id = generate_uuid_v4();
        let Ok(line) = encode_awa1_wire_line(
            ACTION_CANCEL_PROMPT,
            &[
                (TAG_PROMPT_IDN_ASCII, prompt_idn.as_bytes()),
                (TAG_REQUEST_ID_ASCII, request_id.as_bytes()),
            ],
        ) else {
            return rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => queued(request_id),
            Err(err) => unavailable(err),
        }
    }
}
