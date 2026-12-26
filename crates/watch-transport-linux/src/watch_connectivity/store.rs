//! WatchConnectivity validators, CSPRNG token/UUID generators, pair-scoped allowlist
//! store, atomic `bindings.json` persistence, and staged payload writers.

use super::{
    WC_MAX_BINDINGS, WC_MAX_BINDINGS_FILE_BYTES, WC_MAX_BUNDLE_ID_LEN, WC_MAX_FILE_BYTES,
    WC_MAX_PLUGIN_NAME_CHARS, WC_MAX_STAGED_JSON_BYTES,
};
use crate::{
    staging_fs::{
        clear_readonly_if_regular, create_private_new_file, ensure_private_subdir, hex_lower,
        remove_regular_file_safe, remove_tree_no_symlinks, sha256_digest, sha256_hex, unix_now_ms,
        verified_private_subdir,
    },
    state::{lowercase_token, token, valid_sha256_hex},
};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeSet,
    fs::OpenOptions,
    io::{self, Read, Write},
    path::{Path, PathBuf},
};
use subtle::ConstantTimeEq;
use zeroize::Zeroize;

pub(super) const WC_BINDINGS_DIR: &str = "wc";
pub(super) const WC_BINDINGS_FILE: &str = "bindings.json";
const WC_STAGING_DIR: &str = "wc-staging";
pub(super) const WC_RESOURCES_DIR: &str = "wc-resources";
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
pub(super) fn is_valid_windows_sid(user_sid: &str) -> bool {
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
pub(super) fn build_windows_pipe_sddl(user_sid: &str) -> Option<String> {
    is_valid_windows_sid(user_sid).then(|| format!("D:P(A;;GA;;;{user_sid})"))
}

/// Builds the per-user Windows Named Pipe path `\\.\pipe\watch-companion-wc-<sid>`.
#[cfg(any(test, target_os = "windows"))]
pub(super) fn build_windows_pipe_name(user_sid: &str) -> Option<String> {
    is_valid_windows_sid(user_sid).then(|| format!(r"\\.\pipe\watch-companion-wc-{user_sid}"))
}

/// Generates a 256-bit (32-byte, 64 lowercase hex) CSPRNG client token strictly via `getrandom`.
fn generate_csprng_token_hex() -> Result<String, &'static str> {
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
pub(super) fn generate_csprng_uuid_v4() -> Result<String, &'static str> {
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
pub(super) fn constant_time_token_matches(candidate_token: &str, stored_sha256_hex: &str) -> bool {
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
pub(super) struct WcAllowlistStore {
    bindings: Vec<WcBindingRecord>,
    loaded_pair: Option<String>,
}

impl WcAllowlistStore {
    pub(super) fn ensure_loaded(&mut self, state_dir: &Path, pair_id: &str) {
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

    pub(super) fn reload_for_pair(&mut self, state_dir: &Path, pair_id: Option<&str>) {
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

    pub(super) fn approve(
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

    pub(super) fn revoke(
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

    pub(super) fn rotate_token(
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

    pub(super) fn authenticate(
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

    pub(super) fn has_active_binding(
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

    pub(super) fn bindings_for_pair(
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

    pub(super) fn allowlist_bundle_ids(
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

    pub(super) fn clear_all(&mut self, state_dir: &Path) {
        self.bindings.clear();
        self.loaded_pair = None;
        cleanup_wc_bindings_dir(state_dir);
    }
}

fn read_bindings_json_root(state_dir: &Path) -> Option<serde_json::Map<String, Value>> {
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
    match serde_json::from_slice::<Value>(&bytes).ok()? {
        Value::Object(root) => Some(root),
        _ => None,
    }
}

pub(super) fn read_bindings_pair_id(state_dir: &Path) -> Option<String> {
    let root = read_bindings_json_root(state_dir)?;
    root.get("pairId")
        .and_then(Value::as_str)
        .filter(|p| token(p))
        .map(str::to_owned)
}

fn read_bindings_file(state_dir: &Path, expected_pair: &str) -> Vec<WcBindingRecord> {
    if !token(expected_pair) {
        return Vec::new();
    }
    let Some(root) = read_bindings_json_root(state_dir) else {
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
            if let Ok(dir_file) = std::fs::File::open(&dir) {
                let _ = dir_file.sync_all();
            }
        }
        Ok(())
    })();
    if write_res.is_err() {
        remove_regular_file_safe(&tmp);
    }
    write_res
}

pub(super) fn cleanup_wc_bindings_dir(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_BINDINGS_DIR) else {
        return;
    };
    remove_tree_no_symlinks(&dir, 0);
}

pub(super) fn cleanup_wc_staging(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_STAGING_DIR) else {
        return;
    };
    if let Ok(entries) = std::fs::read_dir(&dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            remove_regular_file_safe(&p);
        }
    }
}

pub(super) fn cleanup_wc_resources(state_dir: &Path) {
    let Some(dir) = verified_private_subdir(state_dir, WC_RESOURCES_DIR) else {
        return;
    };
    remove_tree_no_symlinks(&dir, 0);
}

pub(super) fn cleanup_wc_resources_other_pairs(state_dir: &Path, keep_pair: &str) {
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
            remove_regular_file_safe(&p);
        }
    }
}

pub(super) fn stage_wc_json_file(
    state_dir: &Path,
    doc: &Value,
) -> Result<(String, String, PathBuf), &'static str> {
    let mut bytes = serde_json::to_vec(doc).map_err(|_| "ENCODE_FAILED")?;
    let res = (|| -> Result<(String, String, PathBuf), &'static str> {
        if bytes.is_empty() || bytes.len() > WC_MAX_STAGED_JSON_BYTES {
            return Err("PAYLOAD_TOO_LARGE");
        }
        let staging_dir =
            ensure_private_subdir(state_dir, WC_STAGING_DIR).ok_or("STAGING_UNAVAILABLE")?;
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
            remove_regular_file_safe(&tmp);
            remove_regular_file_safe(&final_path);
            return Err("STAGING_WRITE_FAILED");
        }
        Ok((token_uuid, sha, final_path))
    })();
    bytes.zeroize();
    res
}

/// Copies a local regular non-symlink file (`<= 16 MiB`) with TOCTOU byte-count
/// verification into `<state_dir>/wc-staging/<file_token>.wc.bin` (`0600`).
pub(super) fn stage_wc_transfer_file(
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

    let staging_dir =
        ensure_private_subdir(state_dir, WC_STAGING_DIR).ok_or("STAGING_UNAVAILABLE")?;
    let file_token = generate_csprng_uuid_v4()?;
    let tmp = staging_dir.join(format!("{file_token}.wc.bin.tmp"));
    let final_path = staging_dir.join(format!("{file_token}.wc.bin"));
    let mut dst_file = create_private_new_file(&tmp).map_err(|_| "STAGING_WRITE_FAILED")?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; STREAM_COPY_BUF_BYTES];
    let mut copied: u64 = 0;
    let copy_res = (|| -> Result<(), &'static str> {
        loop {
            let n = src_file.read(&mut buf).map_err(|_| "FILE_READ_FAILED")?;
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
        remove_regular_file_safe(&tmp);
        return Err(err);
    }
    if std::fs::rename(&tmp, &final_path).is_err() {
        remove_regular_file_safe(&tmp);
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
