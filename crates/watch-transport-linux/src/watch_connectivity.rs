//! Desktop WatchConnectivity (`wcd`) pair-scoped plugin allowlist store and
//! isolated multi-client plugin IPC server (Unix domain socket on Linux/Unix,
//! overlapped Named Pipe with user-only SDDL DACL on Windows).

use crate::state::{is_safe_wc_relative_path, lowercase_token, token, valid_sha256_hex};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeSet, VecDeque},
    fs::{File, OpenOptions},
    io::{self, BufRead, Read, Write},
    path::{Path, PathBuf},
    process::ChildStdin,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, SyncSender, TrySendError},
    },
    thread::JoinHandle,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use subtle::ConstantTimeEq;
use zeroize::Zeroize;

pub(crate) const WC_MAX_BINDINGS: usize = 32;
pub(crate) const WC_MAX_PLUGIN_NAME_CHARS: usize = 80;
pub(crate) const WC_MAX_BUNDLE_ID_LEN: usize = 180;
pub(crate) const WC_MAX_MESSAGE_BYTES: usize = 64 * 1024;
pub(crate) const WC_MAX_CONTEXT_BYTES: usize = 256 * 1024;
pub(crate) const WC_MAX_FILE_BYTES: u64 = 16 * 1024 * 1024;
pub(crate) const WC_MAX_METADATA_JSON_BYTES: usize = 32 * 1024;
pub(crate) const WC_MAX_STAGED_JSON_BYTES: usize = 512 * 1024;
pub(crate) const WC_MAX_BINDINGS_FILE_BYTES: usize = 128 * 1024;
pub(crate) const WC_MAX_IPC_LINE_BYTES: usize = 512 * 1024;
pub(crate) const WC_AUTH_LINE_MAX_BYTES: usize = 1024;
pub(crate) const WC_AUTH_TIMEOUT: Duration = Duration::from_secs(5);
pub(crate) const WC_RATE_LIMIT_MAX_OPS: usize = 20;
pub(crate) const WC_RATE_LIMIT_WINDOW: Duration = Duration::from_secs(10);
pub(crate) const WC_CLIENT_EVENT_QUEUE_CAP: usize = 32;
pub(crate) const WC_MAX_CLIENTS: usize = 64;
const WC_BINDINGS_DIR: &str = "wc";
const WC_BINDINGS_FILE: &str = "bindings.json";
const WC_STAGING_DIR: &str = "wc-staging";
const WC_RESOURCES_DIR: &str = "wc-resources";
const STREAM_COPY_BUF_BYTES: usize = 64 * 1024;

/// Strictly validates a reverse-DNS WatchKit bundle ID for WatchConnectivity,
/// hard-rejecting `"com.apple"` and `"com.apple.*"` (case-insensitive).
pub(crate) fn is_valid_wc_bundle_id(bundle_id: &str) -> bool {
    if bundle_id.is_empty() || bundle_id.len() > WC_MAX_BUNDLE_ID_LEN {
        return false;
    }
    let mut segments = 0usize;
    for segment in bundle_id.split('.') {
        if segment.is_empty()
            || !segment
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-')
        {
            return false;
        }
        segments += 1;
    }
    if segments < 2 {
        return false;
    }
    let lower = bundle_id.to_ascii_lowercase();
    if lower == "com.apple" || lower.starts_with("com.apple.") {
        return false;
    }
    true
}

pub(crate) fn parse_plugin_name(raw: &str) -> Option<String> {
    if raw.chars().any(char::is_control) {
        return None;
    }
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.chars().count() > WC_MAX_PLUGIN_NAME_CHARS {
        return None;
    }
    Some(trimmed.to_owned())
}

/// Validates a WatchConnectivity `requestId` / `transferIdentifier` token (`1..=128`
/// UTF-16 code units with no control characters), matching `WatchConnectivityCodec.isSafeToken`.
pub(crate) fn is_safe_wc_request_id(raw: &str) -> bool {
    !raw.is_empty()
        && raw.encode_utf16().count() <= 128
        && !raw.chars().any(char::is_control)
}

/// Validates a `WCErrorDomain` error code (`0` for success or `7001..=7019`).
pub(crate) fn is_valid_wc_error_code(code: i64) -> bool {
    code == 0 || (7001..=7019).contains(&code)
}

pub(crate) fn sanitize_file_name(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.len() > 180
        || trimmed == "."
        || trimmed.contains("..")
        || !trimmed
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'+' | b'-'))
    {
        return None;
    }
    Some(trimmed.to_owned())
}

/// Validates a Windows SID string (`S-1-...`) before embedding into an SDDL or pipe name.
#[cfg(any(test, target_os = "windows"))]
pub(crate) fn is_valid_windows_sid(user_sid: &str) -> bool {
    if user_sid.len() < 7 || user_sid.len() > 128 {
        return false;
    }
    let Some(rest) = user_sid.strip_prefix("S-1-") else {
        return false;
    };
    let mut parts = 0usize;
    for seg in rest.split('-') {
        if seg.is_empty() || !seg.bytes().all(|b| b.is_ascii_digit()) {
            return false;
        }
        parts += 1;
    }
    parts >= 2
}

/// Builds the current-user-only Windows Named Pipe SDDL DACL (`D:P(A;;GA;;;<sid>)`).
/// Pure helper compiled on all platforms for unit testing.
#[cfg(any(test, target_os = "windows"))]
pub(crate) fn build_windows_pipe_sddl(user_sid: &str) -> Option<String> {
    is_valid_windows_sid(user_sid).then(|| format!("D:P(A;;GA;;;{user_sid})"))
}

/// Builds the per-user Windows Named Pipe path `\\.\pipe\watch-companion-wc-<sid>`.
#[cfg(any(test, target_os = "windows"))]
pub(crate) fn build_windows_pipe_name(user_sid: &str) -> Option<String> {
    is_valid_windows_sid(user_sid).then(|| format!(r"\\.\pipe\watch-companion-wc-{user_sid}"))
}

/// Generates a 256-bit (32-byte, 64 lowercase hex) CSPRNG client token strictly via `getrandom`.
pub(crate) fn generate_csprng_token_hex() -> Result<String, &'static str> {
    let mut raw = [0u8; 32];
    if getrandom::getrandom(&mut raw).is_err() {
        raw.zeroize();
        return Err("CSPRNG_UNAVAILABLE");
    }
    let hex = hex_lower(&raw);
    raw.zeroize();
    Ok(hex)
}

/// Generates an RFC 4122 v4 UUID using `getrandom`.
pub(crate) fn generate_csprng_uuid_v4() -> Result<String, &'static str> {
    let mut b = [0u8; 16];
    if getrandom::getrandom(&mut b).is_err() {
        b.zeroize();
        return Err("CSPRNG_UNAVAILABLE");
    }
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    let uuid = format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13],
        b[14], b[15]
    );
    b.zeroize();
    Ok(uuid)
}

pub(crate) fn sha256_digest(bytes: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let mut out = [0u8; 32];
    out.copy_from_slice(&hasher.finalize());
    out
}

pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    let mut digest = sha256_digest(bytes);
    let hex = hex_lower(&digest);
    digest.zeroize();
    hex
}

fn hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn decode_hex_32(hex: &str) -> Option<[u8; 32]> {
    if !valid_sha256_hex(hex) {
        return None;
    }
    let bytes = hex.as_bytes();
    let mut out = [0u8; 32];
    for i in 0..32 {
        let hi = hex_nibble(bytes[i * 2])?;
        let lo = hex_nibble(bytes[i * 2 + 1])?;
        out[i] = (hi << 4) | lo;
    }
    Some(out)
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        _ => None,
    }
}

/// Constant-time comparison of a candidate 64-hex token against a stored SHA-256 hex digest.
pub(crate) fn constant_time_token_matches(candidate_token: &str, stored_sha256_hex: &str) -> bool {
    if !valid_sha256_hex(candidate_token) {
        return false;
    }
    let Some(mut expected) = decode_hex_32(stored_sha256_hex) else {
        return false;
    };
    let mut actual = sha256_digest(candidate_token.as_bytes());
    let matched = bool::from(actual.ct_eq(&expected));
    actual.zeroize();
    expected.zeroize();
    matched
}

fn unix_now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|d| i64::try_from(d.as_millis()).ok())
        .unwrap_or(0)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct WcBindingRecord {
    pub(crate) binding_id: String,
    pub(crate) pair_id: String,
    pub(crate) watch_app_bundle_id: String,
    pub(crate) plugin_name: String,
    pub(crate) token_sha256: String,
    pub(crate) created_at_ms: i64,
}

#[derive(Default)]
pub(crate) struct WcAllowlistStore {
    bindings: Vec<WcBindingRecord>,
    loaded_pair: Option<String>,
}

impl WcAllowlistStore {
    pub(crate) fn ensure_loaded(&mut self, state_dir: &Path, pair_id: &str) {
        if !token(pair_id) {
            self.bindings.clear();
            self.loaded_pair = None;
            return;
        }
        if self.loaded_pair.as_deref() == Some(pair_id) {
            return;
        }
        self.bindings = read_bindings_file(state_dir, pair_id);
        self.loaded_pair = Some(pair_id.to_owned());
    }

    pub(crate) fn reload_for_pair(&mut self, state_dir: &Path, pair_id: Option<&str>) {
        match pair_id.filter(|p| token(p)) {
            Some(pair) => {
                self.bindings = read_bindings_file(state_dir, pair);
                self.loaded_pair = Some(pair.to_owned());
            }
            None => {
                self.bindings.clear();
                self.loaded_pair = None;
            }
        }
    }

    pub(crate) fn approve(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        plugin_name: &str,
        watch_app_bundle_id: &str,
    ) -> Result<(WcBindingRecord, String), &'static str> {
        if !token(pair_id) {
            return Err("INVALID_PAIR");
        }
        let Some(clean_name) = parse_plugin_name(plugin_name) else {
            return Err("INVALID_PLUGIN_NAME");
        };
        if !is_valid_wc_bundle_id(watch_app_bundle_id) {
            return Err("INVALID_BUNDLE_ID");
        }
        self.ensure_loaded(state_dir, pair_id);
        if self.bindings.len() >= WC_MAX_BINDINGS {
            return Err("MAX_BINDINGS_REACHED");
        }
        let binding_id = generate_csprng_uuid_v4()?;
        let client_token = generate_csprng_token_hex()?;
        let token_sha256 = sha256_hex(client_token.as_bytes());
        let record = WcBindingRecord {
            binding_id,
            pair_id: pair_id.to_owned(),
            watch_app_bundle_id: watch_app_bundle_id.to_owned(),
            plugin_name: clean_name,
            token_sha256,
            created_at_ms: unix_now_ms(),
        };
        let mut next = self.bindings.clone();
        next.push(record.clone());
        if write_bindings_file(state_dir, pair_id, &next).is_err() {
            let mut token_copy = client_token;
            token_copy.zeroize();
            return Err("STORAGE_UNAVAILABLE");
        }
        self.bindings = next;
        self.loaded_pair = Some(pair_id.to_owned());
        Ok((record, client_token))
    }

    pub(crate) fn revoke(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        binding_id: &str,
    ) -> Result<bool, &'static str> {
        if !token(pair_id) || !lowercase_token(binding_id) {
            return Err("INVALID_ARGUMENT");
        }
        self.ensure_loaded(state_dir, pair_id);
        let before = self.bindings.len();
        let next: Vec<WcBindingRecord> = self
            .bindings
            .iter()
            .filter(|b| !(b.pair_id == pair_id && b.binding_id == binding_id))
            .cloned()
            .collect();
        if next.len() == before {
            return Ok(false);
        }
        if next.is_empty() {
            cleanup_wc_bindings_dir(state_dir);
        } else if write_bindings_file(state_dir, pair_id, &next).is_err() {
            return Err("STORAGE_UNAVAILABLE");
        }
        self.bindings = next;
        Ok(true)
    }

    pub(crate) fn rotate_token(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        binding_id: &str,
    ) -> Result<String, &'static str> {
        if !token(pair_id) || !lowercase_token(binding_id) {
            return Err("INVALID_ARGUMENT");
        }
        self.ensure_loaded(state_dir, pair_id);
        let Some(index) = self
            .bindings
            .iter()
            .position(|b| b.pair_id == pair_id && b.binding_id == binding_id)
        else {
            return Err("UNKNOWN_BINDING");
        };
        let client_token = generate_csprng_token_hex()?;
        let token_sha256 = sha256_hex(client_token.as_bytes());
        let mut next = self.bindings.clone();
        next[index].token_sha256 = token_sha256;
        if write_bindings_file(state_dir, pair_id, &next).is_err() {
            let mut token_copy = client_token;
            token_copy.zeroize();
            return Err("STORAGE_UNAVAILABLE");
        }
        self.bindings = next;
        Ok(client_token)
    }

    pub(crate) fn authenticate(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        candidate_token: &str,
    ) -> Option<WcBindingRecord> {
        if !token(pair_id) || !valid_sha256_hex(candidate_token) {
            return None;
        }
        self.ensure_loaded(state_dir, pair_id);
        let mut matched: Option<WcBindingRecord> = None;
        for record in &self.bindings {
            if record.pair_id == pair_id
                && constant_time_token_matches(candidate_token, &record.token_sha256)
            {
                matched = Some(record.clone());
            }
        }
        matched
    }

    pub(crate) fn has_active_binding(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        binding_id: &str,
        token_sha256: &str,
    ) -> bool {
        if !token(pair_id) || !lowercase_token(binding_id) || !valid_sha256_hex(token_sha256) {
            return false;
        }
        self.ensure_loaded(state_dir, pair_id);
        self.bindings.iter().any(|b| {
            b.pair_id == pair_id
                && b.binding_id == binding_id
                && bool::from(b.token_sha256.as_bytes().ct_eq(token_sha256.as_bytes()))
        })
    }

    pub(crate) fn bindings_for_pair(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
    ) -> Vec<WcBindingRecord> {
        if !token(pair_id) {
            return Vec::new();
        }
        self.ensure_loaded(state_dir, pair_id);
        self.bindings
            .iter()
            .filter(|b| b.pair_id == pair_id)
            .cloned()
            .collect()
    }

    pub(crate) fn allowlist_bundle_ids(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
    ) -> Vec<String> {
        let mut set = BTreeSet::new();
        for b in self.bindings_for_pair(state_dir, pair_id) {
            if is_valid_wc_bundle_id(&b.watch_app_bundle_id) {
                set.insert(b.watch_app_bundle_id);
                if set.len() >= WC_MAX_BINDINGS {
                    break;
                }
            }
        }
        set.into_iter().collect()
    }

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        self.bindings.clear();
        self.loaded_pair = None;
        cleanup_wc_bindings_dir(state_dir);
    }
}

fn ensure_private_subdir(state_dir: &Path, subdir: &str) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    if let Ok(root_meta) = std::fs::symlink_metadata(state_dir)
        && (root_meta.file_type().is_symlink() || !root_meta.is_dir())
    {
        return None;
    }
    let dir = state_dir.join(subdir);
    if let Ok(meta) = std::fs::symlink_metadata(&dir)
        && (meta.file_type().is_symlink() || !meta.is_dir())
    {
        return None;
    }
    let mut builder = std::fs::DirBuilder::new();
    builder.recursive(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        builder.mode(0o700);
    }
    builder.create(&dir).ok()?;
    let verified = verified_private_subdir(state_dir, subdir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&verified, std::fs::Permissions::from_mode(0o700));
    }
    Some(verified)
}

fn verified_private_subdir(state_dir: &Path, subdir: &str) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    let root_meta = std::fs::symlink_metadata(state_dir).ok()?;
    if root_meta.file_type().is_symlink() || !root_meta.is_dir() {
        return None;
    }
    let dir = state_dir.join(subdir);
    let dir_meta = std::fs::symlink_metadata(&dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let canon_root = std::fs::canonicalize(state_dir).ok()?;
    let canon_dir = std::fs::canonicalize(&dir).ok()?;
    if canon_dir.parent() != Some(canon_root.as_path())
        || canon_dir.file_name() != Some(std::ffi::OsStr::new(subdir))
    {
        return None;
    }
    Some(dir)
}

fn read_bindings_pair_id(state_dir: &Path) -> Option<String> {
    let dir = verified_private_subdir(state_dir, WC_BINDINGS_DIR)?;
    let path = dir.join(WC_BINDINGS_FILE);
    let meta = std::fs::symlink_metadata(&path).ok()?;
    if meta.file_type().is_symlink()
        || !meta.is_file()
        || meta.len() == 0
        || meta.len() > WC_MAX_BINDINGS_FILE_BYTES as u64
    {
        return None;
    }
    let mut opts = OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = opts.open(&path).ok()?;
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return None;
    }
    let mut bytes = Vec::with_capacity(usize::try_from(meta.len()).unwrap_or(0));
    if file
        .take((WC_MAX_BINDINGS_FILE_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .is_err()
        || bytes.len() > WC_MAX_BINDINGS_FILE_BYTES
    {
        return None;
    }
    let Value::Object(root) = serde_json::from_slice::<Value>(&bytes).ok()? else {
        return None;
    };
    root.get("pairId")
        .and_then(Value::as_str)
        .filter(|p| token(p))
        .map(str::to_owned)
}

fn read_bindings_file(state_dir: &Path, expected_pair: &str) -> Vec<WcBindingRecord> {
    if !token(expected_pair) {
        return Vec::new();
    }
    let Some(dir) = verified_private_subdir(state_dir, WC_BINDINGS_DIR) else {
        return Vec::new();
    };
    let path = dir.join(WC_BINDINGS_FILE);
    let Ok(meta) = std::fs::symlink_metadata(&path) else {
        return Vec::new();
    };
    if meta.file_type().is_symlink()
        || !meta.is_file()
        || meta.len() == 0
        || meta.len() > WC_MAX_BINDINGS_FILE_BYTES as u64
    {
        return Vec::new();
    }
    let mut opts = OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let Ok(file) = opts.open(&path) else {
        return Vec::new();
    };
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return Vec::new();
    }
    let mut bytes = Vec::with_capacity(usize::try_from(meta.len()).unwrap_or(0));
    if file
        .take((WC_MAX_BINDINGS_FILE_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .is_err()
        || bytes.len() > WC_MAX_BINDINGS_FILE_BYTES
    {
        return Vec::new();
    }
    let Ok(Value::Object(root)) = serde_json::from_slice::<Value>(&bytes) else {
        return Vec::new();
    };
    if root.get("version").and_then(Value::as_u64) != Some(1) {
        return Vec::new();
    }
    if root.get("pairId").and_then(Value::as_str) != Some(expected_pair) {
        return Vec::new();
    }
    let Some(items) = root.get("bindings").and_then(Value::as_array) else {
        return Vec::new();
    };
    let mut out = Vec::with_capacity(items.len().min(WC_MAX_BINDINGS));
    let mut seen_ids = BTreeSet::new();
    for item in items {
        if out.len() >= WC_MAX_BINDINGS {
            break;
        }
        let Some(obj) = item.as_object() else {
            continue;
        };
        // Reject any legacy or tampered record containing plaintext token fields.
        if obj.contains_key("clientToken") || obj.contains_key("token") {
            continue;
        }
        let Some(binding_id) = obj
            .get("bindingId")
            .and_then(Value::as_str)
            .filter(|id| lowercase_token(id))
        else {
            continue;
        };
        if !seen_ids.insert(binding_id.to_owned()) {
            continue;
        }
        let Some(watch_app_bundle_id) = obj
            .get("watchAppBundleId")
            .and_then(Value::as_str)
            .filter(|b| is_valid_wc_bundle_id(b))
        else {
            continue;
        };
        let Some(plugin_name) = obj
            .get("pluginName")
            .and_then(Value::as_str)
            .and_then(parse_plugin_name)
        else {
            continue;
        };
        let Some(token_sha256) = obj
            .get("tokenSha256")
            .and_then(Value::as_str)
            .filter(|h| valid_sha256_hex(h))
        else {
            continue;
        };
        let created_at_ms = obj
            .get("createdAtMs")
            .and_then(Value::as_i64)
            .filter(|&v| v >= 0)
            .unwrap_or(0);
        out.push(WcBindingRecord {
            binding_id: binding_id.to_owned(),
            pair_id: expected_pair.to_owned(),
            watch_app_bundle_id: watch_app_bundle_id.to_owned(),
            plugin_name,
            token_sha256: token_sha256.to_owned(),
            created_at_ms,
        });
    }
    out
}

fn write_bindings_file(
    state_dir: &Path,
    pair_id: &str,
    bindings: &[WcBindingRecord],
) -> io::Result<()> {
    let dir = ensure_private_subdir(state_dir, WC_BINDINGS_DIR)
        .ok_or_else(|| io::Error::other("wc bindings dir unavailable"))?;
    let target = dir.join(WC_BINDINGS_FILE);
    if let Ok(meta) = std::fs::symlink_metadata(&target)
        && meta.file_type().is_symlink()
    {
        return Err(io::Error::other("wc bindings file is a symlink"));
    }
    let rows: Vec<Value> = bindings
        .iter()
        .take(WC_MAX_BINDINGS)
        .map(|b| {
            json!({
                "bindingId": b.binding_id,
                "watchAppBundleId": b.watch_app_bundle_id,
                "pluginName": b.plugin_name,
                "tokenSha256": b.token_sha256,
                "createdAtMs": b.created_at_ms,
            })
        })
        .collect();
    let doc = json!({
        "version": 1,
        "pairId": pair_id,
        "bindings": rows,
    });
    let bytes = serde_json::to_vec(&doc).map_err(io::Error::other)?;
    if bytes.len() > WC_MAX_BINDINGS_FILE_BYTES {
        return Err(io::Error::other("wc bindings file exceeds limit"));
    }
    let nonce = generate_csprng_uuid_v4().unwrap_or_else(|_| format!("{}", unix_now_ms()));
    let tmp = dir.join(format!(".bindings-{}-{nonce}.tmp", std::process::id()));
    let write_res = (|| -> io::Result<()> {
        let mut opts = OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts.open(&tmp)?;
        f.write_all(&bytes)?;
        f.flush()?;
        f.sync_all()?;
        drop(f);
        // Windows `rename` fails if target exists and is readonly; clear readonly first.
        clear_readonly_if_regular(&target);
        #[cfg(target_os = "windows")]
        {
            if target.exists() {
                let _ = std::fs::remove_file(&target);
            }
        }
        std::fs::rename(&tmp, &target)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&target, std::fs::Permissions::from_mode(0o600));
            if let Ok(dir_file) = File::open(&dir) {
                let _ = dir_file.sync_all();
            }
        }
        Ok(())
    })();
    if write_res.is_err() {
        remove_file_windows_safe(&tmp);
    }
    write_res
}

fn clear_readonly_if_regular(path: &Path) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.is_file() {
        return;
    }
    let mut perms = meta.permissions();
    if perms.readonly() {
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            perms.set_mode(0o600);
        }
        #[cfg(not(unix))]
        {
            #[allow(clippy::permissions_set_readonly_false)]
            perms.set_readonly(false);
        }
        let _ = std::fs::set_permissions(path, perms);
    }
}

pub(crate) fn remove_file_windows_safe(path: &Path) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.is_file() {
        return;
    }
    clear_readonly_if_regular(path);
    let _ = std::fs::remove_file(path);
}

fn remove_tree_no_symlinks(root: &Path, depth: usize) {
    if depth > 8 {
        return;
    }
    let Ok(meta) = std::fs::symlink_metadata(root) else {
        return;
    };
    if meta.file_type().is_symlink() {
        return;
    }
    if meta.is_file() {
        remove_file_windows_safe(root);
        return;
    }
    if !meta.is_dir() {
        return;
    }
    if let Ok(entries) = std::fs::read_dir(root) {
        for entry in entries.flatten() {
            let p = entry.path();
            let Ok(em) = std::fs::symlink_metadata(&p) else {
                continue;
            };
            if em.file_type().is_symlink() {
                // Unlink the symlink entry itself without ever following or touching its target.
                let _ = std::fs::remove_file(&p);
                #[cfg(target_os = "windows")]
                {
                    let _ = std::fs::remove_dir(&p);
                }
                continue;
            }
            if em.is_dir() {
                remove_tree_no_symlinks(&p, depth + 1);
            } else if em.is_file() {
                remove_file_windows_safe(&p);
            }
        }
    }
    let _ = std::fs::remove_dir(root);
}

pub(crate) fn cleanup_wc_bindings_dir(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_BINDINGS_DIR) else {
        return;
    };
    remove_tree_no_symlinks(&dir, 0);
}

pub(crate) fn cleanup_wc_staging(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_STAGING_DIR) else {
        return;
    };
    if let Ok(entries) = std::fs::read_dir(&dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            remove_file_windows_safe(&p);
        }
    }
}

pub(crate) fn cleanup_wc_resources(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_RESOURCES_DIR) else {
        return;
    };
    remove_tree_no_symlinks(&dir, 0);
}

pub(crate) fn cleanup_wc_resources_other_pairs(state_dir: &Path, keep_pair: &str) {
    let Some(dir) = verified_private_subdir(state_dir, WC_RESOURCES_DIR) else {
        return;
    };
    let Ok(entries) = std::fs::read_dir(&dir) else {
        return;
    };
    for entry in entries.flatten() {
        if entry.file_name() == std::ffi::OsStr::new(keep_pair) {
            continue;
        }
        let p = entry.path();
        let Ok(meta) = std::fs::symlink_metadata(&p) else {
            continue;
        };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            remove_tree_no_symlinks(&p, 0);
        } else if meta.is_file() {
            remove_file_windows_safe(&p);
        }
    }
}

fn create_private_new_file(path: &Path) -> io::Result<File> {
    if std::fs::symlink_metadata(path).is_ok() {
        return Err(io::Error::new(
            io::ErrorKind::AlreadyExists,
            "staged file already exists",
        ));
    }
    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = opts.open(path)?;
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        drop(file);
        remove_file_windows_safe(path);
        return Err(io::Error::other("staged path is not a regular file"));
    }
    Ok(file)
}

fn stage_wc_json_file(state_dir: &Path, doc: &Value) -> Result<(String, String, PathBuf), &'static str> {
    let mut bytes = serde_json::to_vec(doc).map_err(|_| "ENCODE_FAILED")?;
    let res = (|| -> Result<(String, String, PathBuf), &'static str> {
        if bytes.is_empty() || bytes.len() > WC_MAX_STAGED_JSON_BYTES {
            return Err("PAYLOAD_TOO_LARGE");
        }
        let staging_dir = ensure_private_subdir(state_dir, WC_STAGING_DIR)
            .ok_or("STAGING_UNAVAILABLE")?;
        let token_uuid = generate_csprng_uuid_v4()?;
        let tmp = staging_dir.join(format!("{token_uuid}.wc.json.tmp"));
        let final_path = staging_dir.join(format!("{token_uuid}.wc.json"));
        let sha = sha256_hex(&bytes);
        let write_res = (|| -> io::Result<()> {
            let mut f = create_private_new_file(&tmp)?;
            f.write_all(&bytes)?;
            f.flush()?;
            f.sync_all()?;
            drop(f);
            std::fs::rename(&tmp, &final_path)?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ =
                    std::fs::set_permissions(&final_path, std::fs::Permissions::from_mode(0o600));
            }
            Ok(())
        })();
        if write_res.is_err() {
            remove_file_windows_safe(&tmp);
            remove_file_windows_safe(&final_path);
            return Err("STAGING_WRITE_FAILED");
        }
        Ok((token_uuid, sha, final_path))
    })();
    bytes.zeroize();
    res
}

/// Copies a local regular non-symlink file (`<= 16 MiB`) with TOCTOU byte-count
/// verification into `<state_dir>/wc-staging/<file_token>.wc.bin` (`0600`).
fn stage_wc_transfer_file(
    state_dir: &Path,
    source_path: &str,
) -> Result<(String, String, PathBuf, String), &'static str> {
    if source_path.is_empty()
        || source_path.len() > 4096
        || source_path.chars().any(char::is_control)
    {
        return Err("INVALID_FILE_PATH");
    }
    let src = Path::new(source_path);
    let meta = std::fs::symlink_metadata(src).map_err(|_| "FILE_NOT_FOUND")?;
    if meta.file_type().is_symlink() || !meta.is_file() {
        return Err("INVALID_FILE_TYPE");
    }
    if meta.len() > WC_MAX_FILE_BYTES {
        return Err("FILE_TOO_LARGE");
    }
    let mut open_opts = OpenOptions::new();
    open_opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        open_opts.custom_flags(libc::O_NOFOLLOW);
    }
    let mut src_file = open_opts.open(src).map_err(|_| "FILE_UNREADABLE")?;
    if !src_file
        .metadata()
        .is_ok_and(|m| m.file_type().is_file() && m.len() <= WC_MAX_FILE_BYTES)
    {
        return Err("INVALID_FILE_TYPE");
    }
    let default_name = src
        .file_name()
        .and_then(|n| n.to_str())
        .and_then(sanitize_file_name)
        .unwrap_or_else(|| "file.bin".to_owned());

    let staging_dir = ensure_private_subdir(state_dir, WC_STAGING_DIR)
        .ok_or("STAGING_UNAVAILABLE")?;
    let file_token = generate_csprng_uuid_v4()?;
    let tmp = staging_dir.join(format!("{file_token}.wc.bin.tmp"));
    let final_path = staging_dir.join(format!("{file_token}.wc.bin"));
    let mut dst_file = create_private_new_file(&tmp).map_err(|_| "STAGING_WRITE_FAILED")?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; STREAM_COPY_BUF_BYTES];
    let mut copied: u64 = 0;
    let copy_res = (|| -> Result<(), &'static str> {
        loop {
            let n = src_file
                .read(&mut buf)
                .map_err(|_| "FILE_READ_FAILED")?;
            if n == 0 {
                break;
            }
            copied = copied.saturating_add(n as u64);
            if copied > WC_MAX_FILE_BYTES {
                return Err("FILE_TOO_LARGE");
            }
            dst_file
                .write_all(&buf[..n])
                .map_err(|_| "STAGING_WRITE_FAILED")?;
            hasher.update(&buf[..n]);
        }
        dst_file
            .flush()
            .and_then(|()| dst_file.sync_all())
            .map_err(|_| "STAGING_WRITE_FAILED")?;
        Ok(())
    })();
    buf.zeroize();
    drop(dst_file);
    if let Err(err) = copy_res {
        remove_file_windows_safe(&tmp);
        return Err(err);
    }
    if std::fs::rename(&tmp, &final_path).is_err() {
        remove_file_windows_safe(&tmp);
        return Err("STAGING_WRITE_FAILED");
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&final_path, std::fs::Permissions::from_mode(0o600));
    }
    let mut digest = [0u8; 32];
    digest.copy_from_slice(&hasher.finalize());
    let sha = hex_lower(&digest);
    digest.zeroize();
    Ok((file_token, sha, final_path, default_name))
}

struct ClientHandle {
    id: u64,
    binding_id: String,
    pair_id: String,
    watch_app_bundle_id: String,
    tx: SyncSender<String>,
    disconnected: AtomicBool,
    close_fn: Mutex<Option<Box<dyn FnOnce() + Send>>>,
}

impl ClientHandle {
    fn disconnect(&self) {
        self.disconnected.store(true, Ordering::Release);
        if let Ok(mut guard) = self.close_fn.lock()
            && let Some(closer) = guard.take()
        {
            closer();
        }
    }
}

struct SlidingRateLimiter {
    timestamps: VecDeque<Instant>,
}

impl SlidingRateLimiter {
    fn new() -> Self {
        Self {
            timestamps: VecDeque::with_capacity(WC_RATE_LIMIT_MAX_OPS),
        }
    }

    fn allow(&mut self, now: Instant) -> bool {
        while let Some(&front) = self.timestamps.front() {
            if now.duration_since(front) >= WC_RATE_LIMIT_WINDOW {
                self.timestamps.pop_front();
            } else {
                break;
            }
        }
        if self.timestamps.len() >= WC_RATE_LIMIT_MAX_OPS {
            return false;
        }
        self.timestamps.push_back(now);
        true
    }
}

pub(crate) struct WatchConnectivityService {
    state_dir: PathBuf,
    hal_input: Arc<Mutex<Option<ChildStdin>>>,
    active_pair: Mutex<Option<String>>,
    store: Mutex<WcAllowlistStore>,
    clients: Mutex<Vec<Arc<ClientHandle>>>,
    next_client_id: AtomicU64,
    shutdown_flag: AtomicBool,
    endpoint: Mutex<Option<String>>,
    #[cfg(unix)]
    bound_socket_path: Mutex<Option<PathBuf>>,
    #[cfg(target_os = "windows")]
    win_shutdown_event: Mutex<Option<usize>>,
    #[cfg(target_os = "windows")]
    win_client_threads: Mutex<Vec<JoinHandle<()>>>,
    listener_thread: Mutex<Option<JoinHandle<()>>>,
}

impl WatchConnectivityService {
    pub(crate) fn start(
        state_dir: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let service = Self::new_unstarted(state_dir, hal_input, initial_pair);
        #[cfg(unix)]
        {
            if let Some(path) = default_unix_socket_path() {
                service.start_unix_listener(path);
            }
        }
        #[cfg(target_os = "windows")]
        {
            service.start_windows_pipe_listener();
        }
        service
    }

    #[cfg(all(test, unix))]
    pub(crate) fn start_with_unix_path(
        state_dir: PathBuf,
        socket_path: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let service = Self::new_unstarted(state_dir, hal_input, initial_pair);
        service.start_unix_listener(socket_path);
        service
    }

    fn new_unstarted(
        state_dir: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let mut store = WcAllowlistStore::default();
        if let Some(pair) = initial_pair.as_deref().filter(|p| token(p)) {
            store.ensure_loaded(&state_dir, pair);
        }
        Arc::new(Self {
            state_dir,
            hal_input,
            active_pair: Mutex::new(initial_pair.filter(|p| token(p))),
            store: Mutex::new(store),
            clients: Mutex::new(Vec::new()),
            next_client_id: AtomicU64::new(1),
            shutdown_flag: AtomicBool::new(false),
            endpoint: Mutex::new(None),
            #[cfg(unix)]
            bound_socket_path: Mutex::new(None),
            #[cfg(target_os = "windows")]
            win_shutdown_event: Mutex::new(None),
            #[cfg(target_os = "windows")]
            win_client_threads: Mutex::new(Vec::new()),
            listener_thread: Mutex::new(None),
        })
    }

    pub(crate) fn endpoint(&self) -> Option<String> {
        self.endpoint.lock().ok().and_then(|g| g.clone())
    }

    pub(crate) fn set_active_pair(&self, pair_id: Option<&str>) {
        let normalized = pair_id.filter(|p| token(p)).map(str::to_owned);
        if let Ok(mut active) = self.active_pair.lock() {
            *active = normalized.clone();
        }
        if let Ok(mut store) = self.store.lock() {
            store.reload_for_pair(&self.state_dir, normalized.as_deref());
        }
        match normalized.as_deref() {
            Some(pair) => self.disconnect_other_pairs(pair),
            None => self.disconnect_all_clients(),
        }
    }

    /// Activates `new_pair`, immediately disconnects any live IPC clients bound to other
    /// pairs, and purges stale persisted `wc/` bindings, `wc-staging/`, and `wc-resources/`
    /// directories belonging to any other pair (including after `reset_state_for_start(false)`).
    pub(crate) fn activate_pair_and_purge_other_pairs(&self, new_pair: &str) {
        if !token(new_pair) {
            return;
        }
        if let Ok(mut active) = self.active_pair.lock() {
            *active = Some(new_pair.to_owned());
        }
        self.disconnect_other_pairs(new_pair);
        if let Ok(mut store) = self.store.lock() {
            let has_bindings_file = verified_private_subdir(&self.state_dir, WC_BINDINGS_DIR)
                .is_some_and(|dir| std::fs::symlink_metadata(dir.join(WC_BINDINGS_FILE)).is_ok());
            if has_bindings_file && read_bindings_pair_id(&self.state_dir).as_deref() != Some(new_pair) {
                store.clear_all(&self.state_dir);
                cleanup_wc_bindings_dir(&self.state_dir);
                cleanup_wc_staging(&self.state_dir);
            }
            store.reload_for_pair(&self.state_dir, Some(new_pair));
        }
        cleanup_wc_resources_other_pairs(&self.state_dir, new_pair);
    }

    pub(crate) fn binding_count(&self, pair_id: &str) -> usize {
        self.store
            .lock()
            .map(|mut s| s.bindings_for_pair(&self.state_dir, pair_id).len())
            .unwrap_or(0)
    }

    pub(crate) fn allowlist_csv(&self, pair_id: &str) -> String {
        self.store
            .lock()
            .map(|mut s| s.allowlist_bundle_ids(&self.state_dir, pair_id).join(","))
            .unwrap_or_default()
    }

    pub(crate) fn bindings_json(&self, pair_id: &str) -> Vec<Value> {
        let records = self
            .store
            .lock()
            .map(|mut s| s.bindings_for_pair(&self.state_dir, pair_id))
            .unwrap_or_default();
        let clients = self.clients.lock().ok();
        records
            .into_iter()
            .map(|b| {
                let connected_clients = clients.as_ref().map_or(0, |list| {
                    list.iter()
                        .filter(|c| {
                            !c.disconnected.load(Ordering::Acquire)
                                && c.pair_id == pair_id
                                && c.binding_id == b.binding_id
                        })
                        .count()
                });
                json!({
                    "bindingId": b.binding_id,
                    "watchAppBundleId": b.watch_app_bundle_id,
                    "displayName": b.plugin_name,
                    "pluginName": b.plugin_name,
                    "createdAtMs": b.created_at_ms,
                    "connectedClients": connected_clients,
                })
            })
            .collect()
    }

    pub(crate) fn approve(
        &self,
        pair_id: &str,
        plugin_name: &str,
        watch_app_bundle_id: &str,
    ) -> Result<(WcBindingRecord, String), &'static str> {
        let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
        store.approve(&self.state_dir, pair_id, plugin_name, watch_app_bundle_id)
    }

    pub(crate) fn revoke(&self, pair_id: &str, binding_id: &str) -> Result<bool, &'static str> {
        let removed = {
            let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
            store.revoke(&self.state_dir, pair_id, binding_id)?
        };
        if removed {
            self.disconnect_binding(binding_id);
        }
        Ok(removed)
    }

    pub(crate) fn rotate_token(
        &self,
        pair_id: &str,
        binding_id: &str,
    ) -> Result<String, &'static str> {
        let new_token = {
            let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
            store.rotate_token(&self.state_dir, pair_id, binding_id)?
        };
        // Disconnect any live clients authenticated with the rotated-out token.
        self.disconnect_binding(binding_id);
        Ok(new_token)
    }

    fn pair_resources_dir_string(&self, pair_id: &str) -> String {
        if let Ok(canon_root) = std::fs::canonicalize(&self.state_dir) {
            canon_root
                .join(WC_RESOURCES_DIR)
                .join(pair_id)
                .to_string_lossy()
                .into_owned()
        } else {
            self.state_dir
                .join(WC_RESOURCES_DIR)
                .join(pair_id)
                .to_string_lossy()
                .into_owned()
        }
    }

    fn resolve_verified_wc_resource_file(&self, pair_id: &str, rel_path: &str) -> Option<PathBuf> {
        if !token(pair_id) || !is_safe_wc_relative_path(rel_path) {
            return None;
        }
        let resources_dir = verified_private_subdir(&self.state_dir, WC_RESOURCES_DIR)?;
        let pair_dir = resources_dir.join(pair_id);
        let pair_meta = std::fs::symlink_metadata(&pair_dir).ok()?;
        if pair_meta.file_type().is_symlink() || !pair_meta.is_dir() {
            return None;
        }
        let canon_resources = std::fs::canonicalize(&resources_dir).ok()?;
        let canon_pair = std::fs::canonicalize(&pair_dir).ok()?;
        if canon_pair.parent() != Some(canon_resources.as_path())
            || canon_pair.file_name() != Some(std::ffi::OsStr::new(pair_id))
        {
            return None;
        }
        let segments: Vec<&str> = rel_path.split('/').collect();
        if segments.is_empty() {
            return None;
        }
        let mut cursor = pair_dir;
        for (idx, seg) in segments.iter().enumerate() {
            cursor.push(seg);
            let meta = std::fs::symlink_metadata(&cursor).ok()?;
            if meta.file_type().is_symlink() {
                return None;
            }
            if idx + 1 < segments.len() {
                if !meta.is_dir() {
                    return None;
                }
            } else if !meta.is_file() {
                return None;
            }
        }
        let canon_file = std::fs::canonicalize(&cursor).ok()?;
        if !canon_file.starts_with(&canon_pair) || canon_file == canon_pair {
            return None;
        }
        let canon_meta = std::fs::symlink_metadata(&canon_file).ok()?;
        if canon_meta.file_type().is_symlink() || !canon_meta.is_file() {
            return None;
        }
        Some(canon_file)
    }

    pub(crate) fn dispatch_event(&self, event: &Value) {
        let Some(pair_id) = event.get("pair").and_then(Value::as_str).filter(|p| token(p)) else {
            return;
        };
        let active_matches = self
            .active_pair
            .lock()
            .ok()
            .is_some_and(|active| active.as_deref() == Some(pair_id));
        if !active_matches {
            return;
        }
        let Some(comm_id) = event.get("communicationId").and_then(Value::as_str) else {
            return;
        };
        if !is_valid_wc_bundle_id(comm_id) {
            return;
        }
        let line = if let Some(raw_staged) = event.get("stagedFilePath").filter(|v| !v.is_null()) {
            let Some(rel_path) = raw_staged.as_str() else {
                return;
            };
            let Some(canon_path) = self.resolve_verified_wc_resource_file(pair_id, rel_path) else {
                return;
            };
            let Some(mut obj) = event.as_object().cloned() else {
                return;
            };
            obj.insert(
                "stagedAbsolutePath".into(),
                json!(canon_path.to_string_lossy()),
            );
            format!("{}\n", Value::Object(obj))
        } else {
            format!("{}\n", event)
        };
        let mut stalled = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            for client in clients.iter() {
                if client.pair_id == pair_id && client.watch_app_bundle_id == comm_id {
                    match client.tx.try_send(line.clone()) {
                        Ok(()) => {}
                        Err(TrySendError::Full(_)) | Err(TrySendError::Disconnected(_)) => {
                            stalled.push(Arc::clone(client));
                        }
                    }
                }
            }
            if !stalled.is_empty() {
                clients.retain(|c| !stalled.iter().any(|s| s.id == c.id));
            }
        }
        for client in stalled {
            client.disconnect();
        }
    }

    /// Called from `reap()` on transient watch disconnect / restart:
    /// clears ephemeral staging and notifies live IPC clients, while PRESERVING `wc/bindings.json`!
    pub(crate) fn on_watch_disconnected(&self) {
        cleanup_wc_staging(&self.state_dir);
        let notice = json!({
            "event": "reachability",
            "reachable": false,
            "reason": "watch_disconnected",
        })
        .to_string()
            + "\n";
        let mut stalled = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            for client in clients.iter() {
                if client.tx.try_send(notice.clone()).is_err() {
                    stalled.push(Arc::clone(client));
                }
            }
            if !stalled.is_empty() {
                clients.retain(|c| !stalled.iter().any(|s| s.id == c.id));
            }
        }
        for client in stalled {
            client.disconnect();
        }
    }

    /// Called on `unpairWatch` and `LINUX_PAIR_ID_V1:` pair-ID change:
    /// revokes bindings, disconnects live IPC clients, and removes `wc/`, `wc-staging/`, `wc-resources/`.
    pub(crate) fn revoke_pair_and_purge(&self, pair_id: Option<&str>) {
        if let Some(pair) = pair_id {
            self.disconnect_pair(pair);
        } else {
            self.disconnect_all_clients();
        }
        if let Ok(mut active) = self.active_pair.lock()
            && (pair_id.is_none() || active.as_deref() == pair_id)
        {
            *active = None;
        }
        if let Ok(mut store) = self.store.lock() {
            store.clear_all(&self.state_dir);
        }
        cleanup_wc_bindings_dir(&self.state_dir);
        cleanup_wc_staging(&self.state_dir);
        cleanup_wc_resources(&self.state_dir);
    }

    /// Called on `LinuxBackend::drop`: stops the IPC server cleanly, removes our bound
    /// Linux socket (or cancels Windows Named Pipe I/O), clears ephemeral `wc-staging/`,
    /// and PRESERVES `wc/bindings.json`!
    pub(crate) fn shutdown(&self) {
        self.shutdown_flag.store(true, Ordering::Release);
        #[cfg(target_os = "windows")]
        {
            if let Ok(guard) = self.win_shutdown_event.lock()
                && let Some(raw_handle) = *guard
            {
                unsafe {
                    let _ = windows::Win32::System::Threading::SetEvent(
                        windows::Win32::Foundation::HANDLE(raw_handle as *mut std::ffi::c_void),
                    );
                }
            }
        }
        self.disconnect_all_clients();
        if let Ok(mut guard) = self.listener_thread.lock()
            && let Some(handle) = guard.take()
        {
            let _ = handle.join();
        }
        #[cfg(unix)]
        {
            if let Ok(mut guard) = self.bound_socket_path.lock()
                && let Some(path) = guard.take()
            {
                let _ = std::fs::remove_file(&path);
            }
        }
        #[cfg(target_os = "windows")]
        {
            let client_threads = if let Ok(mut guard) = self.win_client_threads.lock() {
                std::mem::take(&mut *guard)
            } else {
                Vec::new()
            };
            for handle in client_threads {
                let _ = handle.join();
            }
            if let Ok(mut guard) = self.win_shutdown_event.lock()
                && let Some(raw_handle) = guard.take()
            {
                unsafe {
                    let _ = windows::Win32::Foundation::CloseHandle(
                        windows::Win32::Foundation::HANDLE(raw_handle as *mut std::ffi::c_void),
                    );
                }
            }
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = None;
        }
        cleanup_wc_staging(&self.state_dir);
    }

    fn disconnect_binding(&self, binding_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.binding_id == binding_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn disconnect_pair(&self, pair_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.pair_id == pair_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn disconnect_other_pairs(&self, keep_pair_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.pair_id != keep_pair_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn is_binding_currently_active(&self, binding: &WcBindingRecord) -> bool {
        let pair_matches = self
            .active_pair
            .lock()
            .ok()
            .is_some_and(|active| active.as_deref() == Some(binding.pair_id.as_str()));
        if !pair_matches {
            return false;
        }
        self.store.lock().ok().is_some_and(|mut store| {
            store.has_active_binding(
                &self.state_dir,
                &binding.pair_id,
                &binding.binding_id,
                &binding.token_sha256,
            )
        })
    }

    fn disconnect_all_clients(&self) {
        let to_close = if let Ok(mut clients) = self.clients.lock() {
            std::mem::take(&mut *clients)
        } else {
            Vec::new()
        };
        for c in to_close {
            c.disconnect();
        }
    }

    fn remove_client(&self, client_id: u64) {
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| c.id != client_id && !c.disconnected.load(Ordering::Acquire));
        }
    }

    fn authenticate_handshake(&self, raw_line: &mut String) -> Result<WcBindingRecord, &'static str> {
        let parsed = serde_json::from_str::<Value>(raw_line.trim_end());
        raw_line.zeroize();
        let Ok(Value::Object(mut obj)) = parsed else {
            return Err("INVALID_AUTH_MESSAGE");
        };
        let is_auth = obj.get("op").and_then(Value::as_str) == Some("auth");
        let mut candidate = obj
            .remove("token")
            .and_then(|v| match v {
                Value::String(s) => Some(s),
                _ => None,
            })
            .unwrap_or_default();
        if !is_auth || !valid_sha256_hex(&candidate) {
            candidate.zeroize();
            return Err("UNAUTHORIZED");
        }
        let pair_id = self
            .active_pair
            .lock()
            .ok()
            .and_then(|g| g.clone())
            .filter(|p| token(p));
        let matched = match pair_id {
            Some(pair) => self
                .store
                .lock()
                .ok()
                .and_then(|mut store| store.authenticate(&self.state_dir, &pair, &candidate)),
            None => None,
        };
        candidate.zeroize();
        matched.ok_or("UNAUTHORIZED")
    }

    fn write_hal_command(&self, line: &str) -> Result<(), &'static str> {
        let mut guard = self.hal_input.lock().map_err(|_| "WATCH_NOT_CONNECTED")?;
        let Some(stdin) = guard.as_mut() else {
            return Err("WATCH_NOT_CONNECTED");
        };
        stdin
            .write_all(line.as_bytes())
            .and_then(|()| stdin.write_all(b"\n"))
            .and_then(|()| stdin.flush())
            .map_err(|_| "WATCH_NOT_CONNECTED")
    }

    fn handle_authenticated_request(
        &self,
        binding: &WcBindingRecord,
        raw_line: &str,
        rate_limiter: &mut SlidingRateLimiter,
    ) -> Value {
        if !self.is_binding_currently_active(binding) {
            return json!({"ok": false, "error": "UNAUTHORIZED"});
        }
        if !rate_limiter.allow(Instant::now()) {
            return json!({"ok": false, "error": "RATE_LIMITED"});
        }
        let Ok(Value::Object(req)) = serde_json::from_str::<Value>(raw_line.trim_end()) else {
            return json!({"ok": false, "error": "INVALID_JSON"});
        };
        let Some(op) = req.get("op").and_then(Value::as_str) else {
            return json!({"ok": false, "error": "MISSING_OP"});
        };
        if op == "ping" {
            return json!({"ok": true, "op": "ping"});
        }
        if op == "cancelTransfer" {
            let Some(transfer_id) = req
                .get("transferId")
                .and_then(Value::as_str)
                .filter(|id| token(id))
            else {
                return json!({"ok": false, "error": "INVALID_TRANSFER_ID"});
            };
            return match self.write_hal_command(&format!("WC_CANCEL_TRANSFER:{transfer_id}")) {
                Ok(()) => json!({"ok": true, "op": op, "transferId": transfer_id}),
                Err(code) => json!({"ok": false, "error": code}),
            };
        }

        // Check HAL availability BEFORE staging to avoid leaving transient files on error.
        if !self
            .hal_input
            .lock()
            .is_ok_and(|g| g.is_some())
        {
            return json!({"ok": false, "error": "WATCH_NOT_CONNECTED"});
        }

        let mut staged_doc = serde_json::Map::new();
        staged_doc.insert("version".into(), json!(1));
        staged_doc.insert("op".into(), json!(op));
        // Always pin communicationId to the authenticated binding!
        staged_doc.insert(
            "communicationId".into(),
            json!(binding.watch_app_bundle_id),
        );

        let mut extra_file_path: Option<PathBuf> = None;

        match op {
            "sendMessage" | "sendMessageData" | "replyMessage" => {
                let req_id = match req.get("requestId").filter(|v| !v.is_null()) {
                    Some(val) => match val.as_str() {
                        Some(id) if is_safe_wc_request_id(id) => id.to_owned(),
                        _ => return json!({"ok": false, "error": "INVALID_REQUEST_ID"}),
                    },
                    None if op == "replyMessage" => {
                        return json!({"ok": false, "error": "MISSING_REQUEST_ID"});
                    }
                    None => match generate_csprng_uuid_v4() {
                        Ok(id) => id,
                        Err(code) => return json!({"ok": false, "error": code}),
                    },
                };
                staged_doc.insert("requestId".into(), json!(req_id));
                if op != "replyMessage" {
                    let expects_reply = req
                        .get("expectsReply")
                        .and_then(Value::as_bool)
                        .unwrap_or(false);
                    staged_doc.insert("expectsReply".into(), json!(expects_reply));
                }
                let dict_msg = if op == "sendMessageData" {
                    false
                } else {
                    req.get("dictionaryMessage")
                        .and_then(Value::as_bool)
                        .unwrap_or(true)
                };
                staged_doc.insert("dictionaryMessage".into(), json!(dict_msg));
                if op == "replyMessage"
                    && let Some(raw_err) = req.get("errorCode").filter(|v| !v.is_null())
                {
                    let Some(code) = raw_err.as_i64().filter(|&c| is_valid_wc_error_code(c)) else {
                        return json!({"ok": false, "error": "INVALID_ERROR_CODE"});
                    };
                    staged_doc.insert("errorCode".into(), json!(code));
                }
                if let Some(raw_payload) = req.get("payloadB64").filter(|v| !v.is_null()) {
                    let Some(b64) = raw_payload.as_str() else {
                        return json!({"ok": false, "error": "INVALID_BASE64"});
                    };
                    let Some(mut decoded) = crate::b64::decode(b64) else {
                        return json!({"ok": false, "error": "INVALID_BASE64"});
                    };
                    let too_large = decoded.len() > WC_MAX_MESSAGE_BYTES;
                    decoded.zeroize();
                    if too_large {
                        return json!({"ok": false, "error": "PAYLOAD_TOO_LARGE"});
                    }
                    staged_doc.insert("payloadB64".into(), json!(b64));
                } else if op != "replyMessage" {
                    return json!({"ok": false, "error": "MISSING_PAYLOAD"});
                }
            }
            "updateApplicationContext" => {
                let Some(b64) = req.get("payloadB64").and_then(Value::as_str) else {
                    return json!({"ok": false, "error": "MISSING_PAYLOAD"});
                };
                let Some(mut decoded) = crate::b64::decode(b64) else {
                    return json!({"ok": false, "error": "INVALID_BASE64"});
                };
                let too_large = decoded.len() > WC_MAX_CONTEXT_BYTES;
                decoded.zeroize();
                if too_large {
                    return json!({"ok": false, "error": "PAYLOAD_TOO_LARGE"});
                }
                staged_doc.insert("payloadB64".into(), json!(b64));
            }
            "transferUserInfo" | "transferCurrentComplicationUserInfo" => {
                let Some(b64) = req.get("payloadB64").and_then(Value::as_str) else {
                    return json!({"ok": false, "error": "MISSING_PAYLOAD"});
                };
                let Some(mut decoded) = crate::b64::decode(b64) else {
                    return json!({"ok": false, "error": "INVALID_BASE64"});
                };
                let too_large = decoded.len() > WC_MAX_MESSAGE_BYTES;
                decoded.zeroize();
                if too_large {
                    return json!({"ok": false, "error": "PAYLOAD_TOO_LARGE"});
                }
                staged_doc.insert("payloadB64".into(), json!(b64));
            }
            "transferFile" => {
                let Some(file_path) = req.get("filePath").and_then(Value::as_str) else {
                    return json!({"ok": false, "error": "MISSING_FILE_PATH"});
                };
                if let Some(meta_json) = req.get("metadataJson").and_then(Value::as_str) {
                    if meta_json.len() > WC_MAX_METADATA_JSON_BYTES {
                        return json!({"ok": false, "error": "METADATA_TOO_LARGE"});
                    }
                    staged_doc.insert("metadataJson".into(), json!(meta_json));
                }
                let (file_token, file_sha, staged_bin_path, default_name) =
                    match stage_wc_transfer_file(&self.state_dir, file_path) {
                        Ok(res) => res,
                        Err(code) => return json!({"ok": false, "error": code}),
                    };
                let file_name = req
                    .get("fileName")
                    .and_then(Value::as_str)
                    .and_then(sanitize_file_name)
                    .unwrap_or(default_name);
                staged_doc.insert("fileToken".into(), json!(file_token));
                staged_doc.insert("fileSha256".into(), json!(file_sha));
                staged_doc.insert("fileName".into(), json!(file_name));
                extra_file_path = Some(staged_bin_path);
            }
            _ => {
                return json!({"ok": false, "error": "UNSUPPORTED_OP"});
            }
        }

        let (token_uuid, sha, staged_json_path) =
            match stage_wc_json_file(&self.state_dir, &Value::Object(staged_doc)) {
                Ok(res) => res,
                Err(code) => {
                    if let Some(bin) = extra_file_path {
                        remove_file_windows_safe(&bin);
                    }
                    return json!({"ok": false, "error": code});
                }
            };
        if let Err(code) = self.write_hal_command(&format!("WC_SEND_STAGED:{token_uuid}:{sha}")) {
            remove_file_windows_safe(&staged_json_path);
            if let Some(bin) = extra_file_path {
                remove_file_windows_safe(&bin);
            }
            return json!({"ok": false, "error": code});
        }
        json!({"ok": true, "op": op, "token": token_uuid})
    }

    #[cfg(unix)]
    fn start_unix_listener(self: &Arc<Self>, socket_path: PathBuf) {
        let listener = match bind_unix_socket(&socket_path) {
            Ok(l) => l,
            Err(_) => return,
        };
        if listener.set_nonblocking(true).is_err() {
            let _ = std::fs::remove_file(&socket_path);
            return;
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = Some(socket_path.to_string_lossy().into_owned());
        }
        if let Ok(mut bound) = self.bound_socket_path.lock() {
            *bound = Some(socket_path);
        }
        let service = Arc::clone(self);
        let handle = std::thread::Builder::new()
            .name("watch-wc-ipc".into())
            .spawn(move || {
                service.unix_accept_loop(listener);
            });
        if let Ok(handle) = handle
            && let Ok(mut guard) = self.listener_thread.lock()
        {
            *guard = Some(handle);
        }
    }

    #[cfg(unix)]
    fn unix_accept_loop(self: Arc<Self>, listener: std::os::unix::net::UnixListener) {
        while !self.shutdown_flag.load(Ordering::Acquire) {
            match listener.accept() {
                Ok((stream, _)) => {
                    let svc = Arc::clone(&self);
                    let _ = std::thread::Builder::new()
                        .name("watch-wc-client".into())
                        .spawn(move || {
                            svc.handle_unix_client(stream);
                        });
                }
                Err(err) if err.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(20));
                }
                Err(_) => {
                    if self.shutdown_flag.load(Ordering::Acquire) {
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(50));
                }
            }
        }
    }

    #[cfg(unix)]
    fn handle_unix_client(self: Arc<Self>, stream: std::os::unix::net::UnixStream) {
        use std::net::Shutdown;

        let _ = stream.set_nonblocking(false);
        let _ = stream.set_read_timeout(Some(WC_AUTH_TIMEOUT));
        let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
        let Ok(mut writer_init) = stream.try_clone() else {
            return;
        };
        let mut reader = io::BufReader::new(&stream);
        let mut auth_line = String::new();
        let read_auth = read_bounded_line(&mut reader, WC_AUTH_LINE_MAX_BYTES, &mut auth_line);
        if read_auth.is_err() {
            auth_line.zeroize();
            let _ = writer_init.write_all(b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n");
            let _ = stream.shutdown(Shutdown::Both);
            return;
        }
        let binding = match self.authenticate_handshake(&mut auth_line) {
            Ok(b) => b,
            Err(code) => {
                let _ = writer_init
                    .write_all(format!("{}\n", json!({"ok": false, "error": code})).as_bytes());
                let _ = stream.shutdown(Shutdown::Both);
                return;
            }
        };

        let (tx, rx) = mpsc::sync_channel::<String>(WC_CLIENT_EVENT_QUEUE_CAP);
        let client_id = self.next_client_id.fetch_add(1, Ordering::Relaxed);
        let close_stream = match stream.try_clone() {
            Ok(s) => s,
            Err(_) => return,
        };
        let handle = Arc::new(ClientHandle {
            id: client_id,
            binding_id: binding.binding_id.clone(),
            pair_id: binding.pair_id.clone(),
            watch_app_bundle_id: binding.watch_app_bundle_id.clone(),
            tx,
            disconnected: AtomicBool::new(false),
            close_fn: Mutex::new(Some(Box::new(move || {
                let _ = close_stream.shutdown(Shutdown::Both);
            }))),
        });

        let registered = if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            if clients.len() >= WC_MAX_CLIENTS {
                false
            } else {
                clients.push(Arc::clone(&handle));
                true
            }
        } else {
            false
        };
        if !registered {
            let _ = writer_init.write_all(b"{\"ok\":false,\"error\":\"TOO_MANY_CLIENTS\"}\n");
            let _ = stream.shutdown(Shutdown::Both);
            return;
        }

        let resources_dir = self.pair_resources_dir_string(&binding.pair_id);
        let auth_ack = json!({
            "ok": true,
            "op": "auth",
            "bindingId": binding.binding_id,
            "watchAppBundleId": binding.watch_app_bundle_id,
            "pairId": binding.pair_id,
            "resourcesDir": resources_dir,
        })
        .to_string()
            + "\n";
        if handle.tx.try_send(auth_ack).is_err() {
            self.remove_client(client_id);
            handle.disconnect();
            return;
        }

        let writer_handle_ref = Arc::clone(&handle);
        let writer_thread = std::thread::Builder::new()
            .name("watch-wc-writer".into())
            .spawn(move || {
                while let Ok(msg) = rx.recv() {
                    if writer_handle_ref.disconnected.load(Ordering::Acquire) {
                        break;
                    }
                    if writer_init.write_all(msg.as_bytes()).is_err()
                        || writer_init.flush().is_err()
                    {
                        writer_handle_ref.disconnect();
                        break;
                    }
                }
            });

        let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
        let mut limiter = SlidingRateLimiter::new();
        let mut line_buf = String::new();
        let mut pending = Vec::<u8>::new();
        let mut read_chunk = [0u8; 4096];
        while !self.shutdown_flag.load(Ordering::Acquire)
            && !handle.disconnected.load(Ordering::Acquire)
        {
            match reader.read(&mut read_chunk) {
                Ok(0) => break,
                Ok(n) => {
                    if pending.len().saturating_add(n) > WC_MAX_IPC_LINE_BYTES + 1 {
                        let _ = handle
                            .tx
                            .try_send("{\"ok\":false,\"error\":\"LINE_TOO_LARGE\"}\n".into());
                        break;
                    }
                    pending.extend_from_slice(&read_chunk[..n]);
                    while let Some(pos) = pending.iter().position(|&b| b == b'\n') {
                        let raw_bytes: Vec<u8> = pending.drain(..=pos).collect();
                        line_buf.clear();
                        match std::str::from_utf8(&raw_bytes) {
                            Ok(s) => line_buf.push_str(s),
                            Err(_) => {
                                let _ = handle
                                    .tx
                                    .try_send("{\"ok\":false,\"error\":\"INVALID_UTF8\"}\n".into());
                                handle.disconnect();
                                break;
                            }
                        }
                        let resp =
                            self.handle_authenticated_request(&binding, &line_buf, &mut limiter);
                        let resp_line = format!("{resp}\n");
                        if handle.tx.try_send(resp_line).is_err() {
                            handle.disconnect();
                            break;
                        }
                    }
                }
                Err(err)
                    if err.kind() == io::ErrorKind::WouldBlock
                        || err.kind() == io::ErrorKind::TimedOut =>
                {
                    continue;
                }
                Err(_) => break,
            }
        }
        read_chunk.zeroize();
        pending.zeroize();
        line_buf.zeroize();
        self.remove_client(client_id);
        handle.disconnect();
        drop(handle);
        if let Ok(wt) = writer_thread {
            let _ = wt.join();
        }
    }

    #[cfg(target_os = "windows")]
    fn start_windows_pipe_listener(self: &Arc<Self>) {
        use windows::Win32::System::Threading::CreateEventW;

        let Some(user_sid) = current_windows_user_sid() else {
            return;
        };
        let Some(pipe_name) = build_windows_pipe_name(&user_sid) else {
            return;
        };
        let Some(sddl) = build_windows_pipe_sddl(&user_sid) else {
            return;
        };
        let Ok(shutdown_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
            return;
        };
        // Verify initial instance with FILE_FLAG_FIRST_PIPE_INSTANCE before spawning loop
        // to fail closed against local pipe squatting.
        let Ok(first_pipe) = create_windows_named_pipe(&pipe_name, &sddl, true) else {
            unsafe {
                let _ = windows::Win32::Foundation::CloseHandle(shutdown_event);
            }
            return;
        };
        if let Ok(mut guard) = self.win_shutdown_event.lock() {
            *guard = Some(shutdown_event.0 as usize);
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = Some(pipe_name.clone());
        }
        let service = Arc::clone(self);
        let shutdown_raw = shutdown_event.0 as usize;
        let first_pipe_raw = first_pipe.0 as usize;
        let handle = std::thread::Builder::new()
            .name("watch-wc-winpipe".into())
            .spawn(move || {
                service.windows_accept_loop(pipe_name, sddl, first_pipe_raw, shutdown_raw);
            });
        if let Ok(handle) = handle
            && let Ok(mut guard) = self.listener_thread.lock()
        {
            *guard = Some(handle);
        }
    }

    #[cfg(target_os = "windows")]
    fn windows_accept_loop(
        self: Arc<Self>,
        pipe_name: String,
        sddl: String,
        initial_pipe_raw: usize,
        shutdown_event_raw: usize,
    ) {
        use windows::Win32::{
            Foundation::{
                CloseHandle, ERROR_IO_PENDING, ERROR_PIPE_CONNECTED, GetLastError, HANDLE,
                WAIT_OBJECT_0,
            },
            System::{
                IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
                Pipes::ConnectNamedPipe,
                Threading::{CreateEventW, INFINITE, WaitForMultipleObjects},
            },
        };

        let shutdown_event = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
        let mut next_pipe = Some(HANDLE(initial_pipe_raw as *mut std::ffi::c_void));

        while !self.shutdown_flag.load(Ordering::Acquire) {
            let pipe = match next_pipe.take() {
                Some(p) => p,
                None => match create_windows_named_pipe(&pipe_name, &sddl, false) {
                    Ok(p) => p,
                    Err(_) => {
                        std::thread::sleep(Duration::from_millis(50));
                        continue;
                    }
                },
            };
            let Ok(connect_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
                unsafe {
                    let _ = CloseHandle(pipe);
                }
                break;
            };
            let mut overlapped = OVERLAPPED {
                hEvent: connect_event,
                ..Default::default()
            };
            let connected = unsafe {
                match ConnectNamedPipe(pipe, Some(&mut overlapped)) {
                    Ok(()) => true,
                    Err(_) => {
                        let err = GetLastError();
                        if err == ERROR_PIPE_CONNECTED {
                            true
                        } else if err == ERROR_IO_PENDING {
                            let handles = [shutdown_event, connect_event];
                            let wait = WaitForMultipleObjects(&handles, false, INFINITE);
                            if wait.0 == WAIT_OBJECT_0.0 + 1 {
                                let mut transferred = 0u32;
                                GetOverlappedResult(pipe, &overlapped, &mut transferred, false)
                                    .is_ok()
                            } else {
                                let _ = CancelIoEx(pipe, Some(&overlapped));
                                let mut transferred = 0u32;
                                let _ =
                                    GetOverlappedResult(pipe, &overlapped, &mut transferred, true);
                                false
                            }
                        } else {
                            false
                        }
                    }
                }
            };
            unsafe {
                let _ = CloseHandle(connect_event);
            }
            if !connected || self.shutdown_flag.load(Ordering::Acquire) {
                unsafe {
                    let _ = CloseHandle(pipe);
                }
                if self.shutdown_flag.load(Ordering::Acquire) {
                    break;
                }
                continue;
            }
            let svc = Arc::clone(&self);
            let pipe_raw = pipe.0 as usize;
            match std::thread::Builder::new()
                .name("watch-wc-winclient".into())
                .spawn(move || {
                    svc.handle_windows_client(pipe_raw, shutdown_event_raw);
                }) {
                Ok(client_handle) => {
                    if let Ok(mut threads) = self.win_client_threads.lock() {
                        threads.retain(|h| !h.is_finished());
                        threads.push(client_handle);
                    }
                }
                Err(_) => unsafe {
                    let _ = CloseHandle(pipe);
                },
            }
        }
        if let Some(leftover) = next_pipe {
            unsafe {
                let _ = CloseHandle(leftover);
            }
        }
    }

    #[cfg(target_os = "windows")]
    fn handle_windows_client(
        self: Arc<Self>,
        pipe_raw: usize,
        shutdown_event_raw: usize,
    ) {
        use windows::Win32::{
            Foundation::{CloseHandle, HANDLE},
            System::{
                IO::CancelIoEx,
                Pipes::DisconnectNamedPipe,
                Threading::{CreateEventW, SetEvent},
            },
        };

        let pipe = HANDLE(pipe_raw as *mut std::ffi::c_void);
        let shutdown_event = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
        let Ok(client_cancel_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
            unsafe {
                let _ = DisconnectNamedPipe(pipe);
                let _ = CloseHandle(pipe);
            }
            return;
        };
        let cancel_raw = client_cancel_event.0 as usize;
        let live_handles: Arc<Mutex<Option<(usize, usize)>>> =
            Arc::new(Mutex::new(Some((pipe_raw, cancel_raw))));

        let mut auth_buf = Vec::new();
        let auth_deadline = Instant::now() + WC_AUTH_TIMEOUT;
        let mut auth_line = loop {
            if self.shutdown_flag.load(Ordering::Acquire) {
                auth_buf.zeroize();
                close_win_client_handles(&live_handles);
                return;
            }
            let now = Instant::now();
            if now >= auth_deadline {
                auth_buf.zeroize();
                let _ = win_pipe_write_all(
                    pipe,
                    b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n",
                    shutdown_event,
                    client_cancel_event,
                    2000,
                );
                close_win_client_handles(&live_handles);
                return;
            }
            let wait_ms = auth_deadline
                .saturating_duration_since(now)
                .as_millis()
                .clamp(1, u128::from(u32::MAX)) as u32;
            match win_pipe_read_line(
                pipe,
                &mut auth_buf,
                WC_AUTH_LINE_MAX_BYTES,
                shutdown_event,
                client_cancel_event,
                wait_ms,
            ) {
                Ok(Some(line)) => break line,
                Ok(None) => continue,
                Err(_) => {
                    auth_buf.zeroize();
                    let _ = win_pipe_write_all(
                        pipe,
                        b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n",
                        shutdown_event,
                        client_cancel_event,
                        2000,
                    );
                    close_win_client_handles(&live_handles);
                    return;
                }
            }
        };
        let binding = match self.authenticate_handshake(&mut auth_line) {
            Ok(b) => b,
            Err(code) => {
                let msg = format!("{}\n", json!({"ok": false, "error": code}));
                let _ = win_pipe_write_all(
                    pipe,
                    msg.as_bytes(),
                    shutdown_event,
                    client_cancel_event,
                    2000,
                );
                auth_buf.zeroize();
                close_win_client_handles(&live_handles);
                return;
            }
        };

        let (tx, rx) = mpsc::sync_channel::<String>(WC_CLIENT_EVENT_QUEUE_CAP);
        let client_id = self.next_client_id.fetch_add(1, Ordering::Relaxed);
        let close_handles = Arc::clone(&live_handles);
        let handle = Arc::new(ClientHandle {
            id: client_id,
            binding_id: binding.binding_id.clone(),
            pair_id: binding.pair_id.clone(),
            watch_app_bundle_id: binding.watch_app_bundle_id.clone(),
            tx,
            disconnected: AtomicBool::new(false),
            close_fn: Mutex::new(Some(Box::new(move || {
                if let Ok(guard) = close_handles.lock()
                    && let Some((p_raw, c_raw)) = *guard
                {
                    unsafe {
                        let _ = SetEvent(HANDLE(c_raw as *mut std::ffi::c_void));
                        let _ = CancelIoEx(HANDLE(p_raw as *mut std::ffi::c_void), None);
                    }
                }
            }))),
        });

        let registered = if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            if clients.len() >= WC_MAX_CLIENTS {
                false
            } else {
                clients.push(Arc::clone(&handle));
                true
            }
        } else {
            false
        };
        if !registered {
            let _ = win_pipe_write_all(
                pipe,
                b"{\"ok\":false,\"error\":\"TOO_MANY_CLIENTS\"}\n",
                shutdown_event,
                client_cancel_event,
                2000,
            );
            auth_buf.zeroize();
            close_win_client_handles(&live_handles);
            return;
        }

        let resources_dir = self.pair_resources_dir_string(&binding.pair_id);
        let auth_ack = json!({
            "ok": true,
            "op": "auth",
            "bindingId": binding.binding_id,
            "watchAppBundleId": binding.watch_app_bundle_id,
            "pairId": binding.pair_id,
            "resourcesDir": resources_dir,
        })
        .to_string()
            + "\n";
        let _ = handle.tx.try_send(auth_ack);

        let writer_handle_ref = Arc::clone(&handle);
        let writer_thread = std::thread::Builder::new()
            .name("watch-wc-winwriter".into())
            .spawn(move || {
                let p = HANDLE(pipe_raw as *mut std::ffi::c_void);
                let s_ev = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
                let c_ev = HANDLE(cancel_raw as *mut std::ffi::c_void);
                while let Ok(msg) = rx.recv() {
                    if writer_handle_ref.disconnected.load(Ordering::Acquire) {
                        break;
                    }
                    if win_pipe_write_all(p, msg.as_bytes(), s_ev, c_ev, 2000).is_err() {
                        writer_handle_ref.disconnect();
                        break;
                    }
                }
            });

        let mut limiter = SlidingRateLimiter::new();
        while !self.shutdown_flag.load(Ordering::Acquire)
            && !handle.disconnected.load(Ordering::Acquire)
        {
            match win_pipe_read_line(
                pipe,
                &mut auth_buf,
                WC_MAX_IPC_LINE_BYTES,
                shutdown_event,
                client_cancel_event,
                250,
            ) {
                Ok(Some(mut line)) => {
                    let resp = self.handle_authenticated_request(&binding, &line, &mut limiter);
                    line.zeroize();
                    let resp_line = format!("{resp}\n");
                    if handle.tx.try_send(resp_line).is_err() {
                        handle.disconnect();
                        break;
                    }
                }
                Ok(None) => continue,
                Err(_) => break,
            }
        }
        auth_buf.zeroize();
        self.remove_client(client_id);
        handle.disconnect();
        drop(handle);
        if let Ok(wt) = writer_thread {
            let _ = wt.join();
        }
        close_win_client_handles(&live_handles);
    }
}

#[cfg(unix)]
fn default_unix_socket_path() -> Option<PathBuf> {
    if let Some(override_path) = std::env::var_os("AW_WC_SOCKET_PATH") {
        if override_path.is_empty() {
            return None;
        }
        return Some(PathBuf::from(override_path));
    }
    let runtime = std::env::var_os("XDG_RUNTIME_DIR")?;
    if runtime.is_empty() {
        return None;
    }
    Some(PathBuf::from(runtime).join("watch-companion/wc.sock"))
}

#[cfg(unix)]
fn bind_unix_socket(path: &Path) -> io::Result<std::os::unix::net::UnixListener> {
    use std::os::unix::{
        fs::{DirBuilderExt, PermissionsExt},
        net::{UnixListener, UnixStream},
    };

    if let Some(dir) = path.parent() {
        if let Ok(meta) = std::fs::symlink_metadata(dir)
            && (meta.file_type().is_symlink() || !meta.is_dir())
        {
            return Err(io::Error::other("wc socket parent is not a real directory"));
        }
        std::fs::DirBuilder::new()
            .recursive(true)
            .mode(0o700)
            .create(dir)?;
        std::fs::set_permissions(dir, std::fs::Permissions::from_mode(0o700))?;
    }
    if let Ok(meta) = std::fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return Err(io::Error::other("wc socket path is a symlink"));
        }
        if UnixStream::connect(path).is_ok() {
            return Err(io::Error::new(
                io::ErrorKind::AddrInUse,
                "another companion owns wc.sock",
            ));
        }
        std::fs::remove_file(path)?;
    }
    let listener = UnixListener::bind(path)?;
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    Ok(listener)
}

#[cfg(unix)]
fn read_bounded_line(
    reader: &mut impl io::BufRead,
    max_bytes: usize,
    out: &mut String,
) -> io::Result<()> {
    let mut raw = Vec::new();
    let n = reader
        .by_ref()
        .take((max_bytes + 1) as u64)
        .read_until(b'\n', &mut raw)?;
    if n == 0 || raw.len() > max_bytes || raw.last() != Some(&b'\n') {
        raw.zeroize();
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid line"));
    }
    match std::str::from_utf8(&raw) {
        Ok(s) => {
            out.push_str(s);
            raw.zeroize();
            Ok(())
        }
        Err(_) => {
            raw.zeroize();
            Err(io::Error::new(io::ErrorKind::InvalidData, "invalid utf8"))
        }
    }
}

#[cfg(target_os = "windows")]
fn current_windows_user_sid() -> Option<String> {
    use windows::{
        Win32::{
            Foundation::{CloseHandle, HANDLE, HLOCAL, LocalFree},
            Security::{
                Authorization::ConvertSidToStringSidW, GetTokenInformation, TOKEN_QUERY,
                TOKEN_USER, TokenUser,
            },
            System::Threading::{GetCurrentProcess, OpenProcessToken},
        },
        core::PWSTR,
    };

    unsafe {
        let mut token = HANDLE::default();
        OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token).ok()?;
        let mut needed = 0u32;
        let _ = GetTokenInformation(token, TokenUser, None, 0, &mut needed);
        if needed == 0 || needed > 64 * 1024 {
            let _ = CloseHandle(token);
            return None;
        }
        let mut buf = vec![0u8; needed as usize];
        let info_ok = GetTokenInformation(
            token,
            TokenUser,
            Some(buf.as_mut_ptr().cast()),
            needed,
            &mut needed,
        )
        .is_ok();
        let _ = CloseHandle(token);
        if !info_ok {
            return None;
        }
        let token_user = &*(buf.as_ptr().cast::<TOKEN_USER>());
        let mut sid_pwstr = PWSTR::null();
        if ConvertSidToStringSidW(token_user.User.Sid, &mut sid_pwstr).is_err()
            || sid_pwstr.is_null()
        {
            return None;
        }
        let mut len = 0usize;
        while len < 256 && *sid_pwstr.0.add(len) != 0 {
            len += 1;
        }
        let slice = std::slice::from_raw_parts(sid_pwstr.0, len);
        let sid_string = String::from_utf16(slice).ok();
        let _ = LocalFree(Some(HLOCAL(sid_pwstr.0.cast())));
        sid_string.filter(|s| is_valid_windows_sid(s))
    }
}

#[cfg(target_os = "windows")]
fn create_windows_named_pipe(
    pipe_name: &str,
    sddl: &str,
    first_instance: bool,
) -> Result<windows::Win32::Foundation::HANDLE, ()> {
    use windows::{
        Win32::{
            Foundation::{HLOCAL, INVALID_HANDLE_VALUE, LocalFree},
            Security::{
                Authorization::{
                    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
                },
                PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES,
            },
            Storage::FileSystem::{
                FILE_FLAG_FIRST_PIPE_INSTANCE, FILE_FLAG_OVERLAPPED, PIPE_ACCESS_DUPLEX,
            },
            System::Pipes::{
                CreateNamedPipeW, PIPE_READMODE_BYTE, PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE,
                PIPE_UNLIMITED_INSTANCES, PIPE_WAIT,
            },
        },
        core::PCWSTR,
    };

    let pipe_wide: Vec<u16> = pipe_name.encode_utf16().chain(std::iter::once(0)).collect();
    let sddl_wide: Vec<u16> = sddl.encode_utf16().chain(std::iter::once(0)).collect();
    let mut sd = PSECURITY_DESCRIPTOR::default();
    unsafe {
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            PCWSTR(sddl_wide.as_ptr()),
            SDDL_REVISION_1,
            &mut sd,
            None,
        )
        .is_err()
            || sd.0.is_null()
        {
            return Err(());
        }
        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: sd.0,
            bInheritHandle: false.into(),
        };
        let mut open_mode = PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED;
        if first_instance {
            open_mode |= FILE_FLAG_FIRST_PIPE_INSTANCE;
        }
        let pipe_mode = PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS;
        let handle = CreateNamedPipeW(
            PCWSTR(pipe_wide.as_ptr()),
            open_mode,
            pipe_mode,
            PIPE_UNLIMITED_INSTANCES,
            65536,
            65536,
            0,
            Some(&sa),
        );
        let _ = LocalFree(Some(HLOCAL(sd.0)));
        if handle == INVALID_HANDLE_VALUE {
            Err(())
        } else {
            Ok(handle)
        }
    }
}

#[cfg(target_os = "windows")]
fn close_win_client_handles(live_handles: &Mutex<Option<(usize, usize)>>) {
    use windows::Win32::{
        Foundation::{CloseHandle, HANDLE},
        System::Pipes::DisconnectNamedPipe,
    };

    if let Ok(mut guard) = live_handles.lock()
        && let Some((p_raw, c_raw)) = guard.take()
    {
        unsafe {
            let _ = DisconnectNamedPipe(HANDLE(p_raw as *mut std::ffi::c_void));
            let _ = CloseHandle(HANDLE(p_raw as *mut std::ffi::c_void));
            let _ = CloseHandle(HANDLE(c_raw as *mut std::ffi::c_void));
        }
    }
}

#[cfg(target_os = "windows")]
fn win_pipe_read_line(
    pipe: windows::Win32::Foundation::HANDLE,
    pending: &mut Vec<u8>,
    max_bytes: usize,
    shutdown_event: windows::Win32::Foundation::HANDLE,
    cancel_event: windows::Win32::Foundation::HANDLE,
    timeout_ms: u32,
) -> Result<Option<String>, ()> {
    use windows::Win32::{
        Foundation::{CloseHandle, ERROR_IO_PENDING, GetLastError, WAIT_OBJECT_0, WAIT_TIMEOUT},
        Storage::FileSystem::ReadFile,
        System::{
            IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
            Threading::{CreateEventW, WaitForMultipleObjects},
        },
    };

    if let Some(pos) = pending.iter().position(|&b| b == b'\n') {
        let raw: Vec<u8> = pending.drain(..=pos).collect();
        return String::from_utf8(raw).map(Some).map_err(|_| ());
    }
    let io_event = unsafe { CreateEventW(None, true, false, None) }.map_err(|_| ())?;
    let mut overlapped = OVERLAPPED {
        hEvent: io_event,
        ..Default::default()
    };
    let mut chunk = [0u8; 4096];
    let mut read_len = 0u32;
    let res = unsafe {
        match ReadFile(pipe, Some(&mut chunk), None, Some(&mut overlapped)) {
            Ok(()) => GetOverlappedResult(pipe, &overlapped, &mut read_len, false).map(|()| true),
            Err(_) => {
                if GetLastError() == ERROR_IO_PENDING {
                    let handles = [shutdown_event, cancel_event, io_event];
                    let wait = WaitForMultipleObjects(&handles, false, timeout_ms);
                    if wait.0 == WAIT_OBJECT_0.0 + 2 {
                        GetOverlappedResult(pipe, &overlapped, &mut read_len, false).map(|()| true)
                    } else if wait == WAIT_TIMEOUT {
                        let _ = CancelIoEx(pipe, Some(&overlapped));
                        match GetOverlappedResult(pipe, &overlapped, &mut read_len, true) {
                            Ok(()) if read_len > 0 => Ok(true),
                            Ok(()) => Err(windows::core::Error::from_win32()),
                            Err(_) => Ok(false),
                        }
                    } else {
                        let _ = CancelIoEx(pipe, Some(&overlapped));
                        let mut canceled_len = 0u32;
                        let _ = GetOverlappedResult(pipe, &overlapped, &mut canceled_len, true);
                        Err(windows::core::Error::from_win32())
                    }
                } else {
                    Err(windows::core::Error::from_win32())
                }
            }
        }
    };
    unsafe {
        let _ = CloseHandle(io_event);
    }
    match res {
        Ok(false) => Ok(None),
        Ok(true) => {
            let n = read_len as usize;
            if n == 0 {
                return Err(());
            }
            if pending.len().saturating_add(n) > max_bytes + 1 {
                chunk.zeroize();
                return Err(());
            }
            pending.extend_from_slice(&chunk[..n]);
            chunk.zeroize();
            if let Some(pos) = pending.iter().position(|&b| b == b'\n') {
                let raw: Vec<u8> = pending.drain(..=pos).collect();
                String::from_utf8(raw).map(Some).map_err(|_| ())
            } else {
                Ok(None)
            }
        }
        Err(_) => {
            chunk.zeroize();
            Err(())
        }
    }
}

#[cfg(target_os = "windows")]
fn win_pipe_write_all(
    pipe: windows::Win32::Foundation::HANDLE,
    mut data: &[u8],
    shutdown_event: windows::Win32::Foundation::HANDLE,
    cancel_event: windows::Win32::Foundation::HANDLE,
    timeout_ms: u32,
) -> Result<(), ()> {
    use windows::Win32::{
        Foundation::{CloseHandle, ERROR_IO_PENDING, GetLastError, WAIT_OBJECT_0},
        Storage::FileSystem::WriteFile,
        System::{
            IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
            Threading::{CreateEventW, WaitForMultipleObjects},
        },
    };

    while !data.is_empty() {
        let io_event = unsafe { CreateEventW(None, true, false, None) }.map_err(|_| ())?;
        let mut overlapped = OVERLAPPED {
            hEvent: io_event,
            ..Default::default()
        };
        let mut written = 0u32;
        let ok = unsafe {
            match WriteFile(pipe, Some(data), None, Some(&mut overlapped)) {
                Ok(()) => GetOverlappedResult(pipe, &overlapped, &mut written, false).is_ok(),
                Err(_) => {
                    if GetLastError() == ERROR_IO_PENDING {
                        let handles = [shutdown_event, cancel_event, io_event];
                        let wait = WaitForMultipleObjects(&handles, false, timeout_ms);
                        if wait.0 == WAIT_OBJECT_0.0 + 2 {
                            GetOverlappedResult(pipe, &overlapped, &mut written, false).is_ok()
                        } else {
                            let _ = CancelIoEx(pipe, Some(&overlapped));
                            let mut canceled_written = 0u32;
                            let _ =
                                GetOverlappedResult(pipe, &overlapped, &mut canceled_written, true);
                            false
                        }
                    } else {
                        false
                    }
                }
            }
        };
        unsafe {
            let _ = CloseHandle(io_event);
        }
        if !ok || written == 0 {
            return Err(());
        }
        data = &data[written as usize..];
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(label: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "watch-wc-{label}-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn bundle_id_rejects_com_apple_and_invalid_reverse_dns() {
        assert!(is_valid_wc_bundle_id("com.example.MyWatchApp"));
        assert!(is_valid_wc_bundle_id("org.test-app.watch-companion.v2"));
        for bad in [
            "",
            "singlelabel",
            ".leading.dot",
            "trailing.dot.",
            "double..dot",
            "com.apple",
            "com.apple.NanoClock",
            "COM.APPLE.WatchApp",
            "com.Apple.private.alloy.watchconnectivity",
            "com.example.bad_underscore",
            "com.example.space name",
        ] {
            assert!(!is_valid_wc_bundle_id(bad), "expected reject for {bad}");
        }
        let too_long = format!("com.example.{}", "a".repeat(175));
        assert!(!is_valid_wc_bundle_id(&too_long));
    }

    #[test]
    fn windows_sddl_and_pipe_name_builders_validate_sid_strictly() {
        let sid = "S-1-5-21-3623811015-3361044348-30300820-1013";
        assert_eq!(
            build_windows_pipe_sddl(sid).as_deref(),
            Some("D:P(A;;GA;;;S-1-5-21-3623811015-3361044348-30300820-1013)")
        );
        assert_eq!(
            build_windows_pipe_name(sid).as_deref(),
            Some(r"\\.\pipe\watch-companion-wc-S-1-5-21-3623811015-3361044348-30300820-1013")
        );
        for bad in [
            "",
            "WD",
            "S-1-5",
            "S-2-5-21-1000",
            "S-1-5-21-1000)(A;;GA;;;WD",
            "S-1-5-21-abc",
        ] {
            assert!(build_windows_pipe_sddl(bad).is_none(), "expected reject {bad}");
            assert!(build_windows_pipe_name(bad).is_none(), "expected reject {bad}");
        }
    }

    #[test]
    fn allowlist_store_uses_csprng_hashes_tokens_and_verifies_constant_time() {
        let dir = temp_dir("store");
        let pair = "11111111-1111-4111-8111-111111111111";
        let mut store = WcAllowlistStore::default();

        assert_eq!(
            store.approve(&dir, pair, "Bad", "com.apple.NanoMail").unwrap_err(),
            "INVALID_BUNDLE_ID"
        );
        let (rec, token1) = store
            .approve(&dir, pair, "Demo Plugin", "com.example.DemoWatch")
            .unwrap();
        assert!(valid_sha256_hex(&token1));
        assert_ne!(rec.token_sha256, token1);
        assert!(constant_time_token_matches(&token1, &rec.token_sha256));
        assert!(!constant_time_token_matches(&"0".repeat(64), &rec.token_sha256));

        // Plaintext token MUST NEVER appear in bindings.json on disk.
        let disk = std::fs::read_to_string(dir.join("wc/bindings.json")).unwrap();
        assert!(!disk.contains(&token1));
        assert!(disk.contains(&rec.token_sha256));

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let file_mode = std::fs::metadata(dir.join("wc/bindings.json"))
                .unwrap()
                .permissions()
                .mode()
                & 0o777;
            let dir_mode = std::fs::metadata(dir.join("wc"))
                .unwrap()
                .permissions()
                .mode()
                & 0o777;
            assert_eq!(file_mode, 0o600);
            assert_eq!(dir_mode, 0o700);
        }

        // Reload from disk and authenticate.
        let mut reloaded = WcAllowlistStore::default();
        assert_eq!(
            reloaded
                .authenticate(&dir, pair, &token1)
                .map(|r| r.binding_id),
            Some(rec.binding_id.clone())
        );

        // Token rotation invalidates old token and activates new token.
        let token2 = reloaded.rotate_token(&dir, pair, &rec.binding_id).unwrap();
        assert_ne!(token1, token2);
        assert!(reloaded.authenticate(&dir, pair, &token1).is_none());
        assert!(reloaded.authenticate(&dir, pair, &token2).is_some());

        // Max 32 bindings enforced.
        for i in 1..WC_MAX_BINDINGS {
            reloaded
                .approve(&dir, pair, &format!("Plugin {i}"), &format!("com.example.app{i}"))
                .unwrap();
        }
        assert_eq!(
            reloaded
                .approve(&dir, pair, "Overflow", "com.example.overflow")
                .unwrap_err(),
            "MAX_BINDINGS_REACHED"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[cfg(unix)]
    #[test]
    fn unix_ipc_auth_staging_rate_limit_event_routing_and_unpair_disconnect() {
        use std::io::BufRead;
        use std::os::unix::{fs::PermissionsExt, net::UnixStream};
        use std::process::{Command, Stdio};

        let dir = temp_dir("ipc");
        let sock_path = dir.join("run/wc.sock");
        let hal_out = dir.join("hal-stdin.txt");
        let mut child = Command::new("/bin/sh")
            .args(["-c", &format!("cat > \"{}\"", hal_out.display())])
            .stdin(Stdio::piped())
            .spawn()
            .unwrap();
        let hal_input = Arc::new(Mutex::new(child.stdin.take()));
        let pair = "11111111-1111-4111-8111-111111111111";

        let svc = WatchConnectivityService::start_with_unix_path(
            dir.clone(),
            sock_path.clone(),
            Arc::clone(&hal_input),
            Some(pair.into()),
        );
        assert_eq!(svc.endpoint().as_deref(), Some(sock_path.to_string_lossy().as_ref()));
        assert_eq!(
            std::fs::metadata(&sock_path).unwrap().permissions().mode() & 0o777,
            0o600
        );
        assert_eq!(
            std::fs::metadata(sock_path.parent().unwrap())
                .unwrap()
                .permissions()
                .mode()
                & 0o777,
            0o700
        );

        let (rec_a, tok_a) = svc.approve(pair, "App A", "com.example.AppA").unwrap();
        let (_rec_b, tok_b) = svc.approve(pair, "App B", "com.example.AppB").unwrap();

        // 1. Wrong token rejected.
        {
            let mut bad = UnixStream::connect(&sock_path).unwrap();
            bad.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
            writeln!(bad, r#"{{"op":"auth","token":"{}"}}"#, "0".repeat(64)).unwrap();
            let mut line = String::new();
            io::BufReader::new(&bad).read_line(&mut line).unwrap();
            let resp: Value = serde_json::from_str(&line).unwrap();
            assert_eq!(resp["ok"], false);
            assert_eq!(resp["error"], "UNAUTHORIZED");
        }

        // 2. Connect client A and client B.
        let mut client_a = UnixStream::connect(&sock_path).unwrap();
        client_a.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        writeln!(client_a, r#"{{"op":"auth","token":"{tok_a}"}}"#).unwrap();
        let mut reader_a = io::BufReader::new(client_a.try_clone().unwrap());
        let mut line = String::new();
        reader_a.read_line(&mut line).unwrap();
        let ack_a: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(ack_a["ok"], true);
        assert_eq!(ack_a["bindingId"], rec_a.binding_id);

        let mut client_b = UnixStream::connect(&sock_path).unwrap();
        client_b.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        writeln!(client_b, r#"{{"op":"auth","token":"{tok_b}"}}"#).unwrap();
        let mut reader_b = io::BufReader::new(client_b.try_clone().unwrap());
        line.clear();
        reader_b.read_line(&mut line).unwrap();
        let ack_b: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(ack_b["ok"], true);

        // 3. Client A sends a message + transferFile -> staged into wc-staging/ & raw WC_SEND_STAGED written.
        let sample_file = dir.join("sample.txt");
        std::fs::write(&sample_file, b"hello watch file").unwrap();
        writeln!(
            client_a,
            r#"{{"op":"sendMessage","payloadB64":"{}","expectsReply":true}}"#,
            crate::b64::encode(b"{\"hi\":1}")
        )
        .unwrap();
        line.clear();
        reader_a.read_line(&mut line).unwrap();
        let send_resp: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(send_resp["ok"], true);

        writeln!(
            client_a,
            "{}",
            json!({"op": "transferFile", "filePath": sample_file.to_string_lossy(), "fileName": "hello.txt"})
        )
        .unwrap();
        line.clear();
        reader_a.read_line(&mut line).unwrap();
        let file_resp: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(file_resp["ok"], true);

        // 4. Event routing isolation: event for AppA reaches ONLY client A, not client B.
        svc.dispatch_event(&json!({
            "version": 1,
            "pair": pair,
            "epoch": "22222222-2222-4222-8222-222222222222",
            "eventId": "33333333-3333-4333-8333-333333333333",
            "communicationId": "com.example.AppA",
            "channel": "message",
            "payloadB64": crate::b64::encode(b"{}"),
            "observedAt": 1_766_720_000_000i64,
        }));
        line.clear();
        reader_a.read_line(&mut line).unwrap();
        let ev_a: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(ev_a["communicationId"], "com.example.AppA");

        // Send a ping on client B to prove no AppA event preceded it.
        writeln!(client_b, r#"{{"op":"ping"}}"#).unwrap();
        line.clear();
        reader_b.read_line(&mut line).unwrap();
        let pong_b: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(pong_b["op"], "ping");

        // 5. Rate limit: 20 ops/10s enforced per client.
        let mut saw_rate_limited = false;
        for _ in 0..25 {
            writeln!(client_b, r#"{{"op":"ping"}}"#).unwrap();
            line.clear();
            reader_b.read_line(&mut line).unwrap();
            let v: Value = serde_json::from_str(&line).unwrap();
            if v["error"] == "RATE_LIMITED" {
                saw_rate_limited = true;
                break;
            }
        }
        assert!(saw_rate_limited, "expected RATE_LIMITED after 20 ops");

        // 6. Unpair revokes bindings, disconnects live clients, and deletes wc/ & wc-staging/.
        svc.revoke_pair_and_purge(Some(pair));
        assert!(!dir.join("wc/bindings.json").exists());
        line.clear();
        let eof_a = reader_a.read_line(&mut line).unwrap_or(0);
        assert_eq!(eof_a, 0, "expected client A disconnected on unpair");

        // Close HAL stdin and verify raw WC_SEND_STAGED commands were delivered.
        *hal_input.lock().unwrap() = None;
        let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
        let hal_lines = std::fs::read_to_string(&hal_out).unwrap();
        assert!(hal_lines.contains("WC_SEND_STAGED:"));

        svc.shutdown();
        assert!(!sock_path.exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn handle_authenticated_request_rejects_inactive_pair_revoked_and_invalid_reply_error_codes() {
        let dir = temp_dir("req-guards");
        let pair_a = "11111111-1111-4111-8111-111111111111";
        let pair_b = "99999999-9999-4999-8999-999999999999";
        let hal_input = Arc::new(Mutex::new(None));
        let svc = WatchConnectivityService::new_unstarted(dir.clone(), hal_input, Some(pair_a.into()));
        let (binding, _tok) = svc.approve(pair_a, "Guard App", "com.example.GuardApp").unwrap();
        let mut limiter = SlidingRateLimiter::new();

        // Active pair + active binding allows ping.
        assert_eq!(
            svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter)["ok"],
            true
        );

        // Switching active pair immediately blocks handle_authenticated_request for Pair A binding!
        svc.set_active_pair(Some(pair_b));
        let cross_pair = svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter);
        assert_eq!(cross_pair["ok"], false);
        assert_eq!(cross_pair["error"], "UNAUTHORIZED");

        // Restoring pair A re-enables, then revoking binding blocks again!
        svc.set_active_pair(Some(pair_a));
        assert_eq!(
            svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter)["ok"],
            true
        );
        svc.revoke(pair_a, &binding.binding_id).unwrap();
        let revoked = svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter);
        assert_eq!(revoked["ok"], false);
        assert_eq!(revoked["error"], "UNAUTHORIZED");

        let _ = std::fs::remove_dir_all(&dir);
    }
}
