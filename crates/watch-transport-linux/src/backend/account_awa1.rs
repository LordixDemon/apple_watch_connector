//! Phase A4 `AWA1` TLV constants/encoder, secret extraction/zeroization helpers,
//! input validators, and symlink-safe vault wiping for Desktop Apple Account IPC.

use serde_json::Value;
use std::{collections::HashSet, io::Write, path::Path};
use zeroize::{Zeroize, Zeroizing};

const AWA1_MAGIC: &[u8; 4] = b"AWA1";
const AWA1_VERSION: u8 = 1;
const AWA1_MAX_FRAME: usize = 16 * 1024;
const AWA1_MAX_FIELDS: usize = 16;

pub(super) const ACTION_GET_STATUS: u8 = 1;
pub(super) const ACTION_BEGIN_SIGN_IN: u8 = 2;
pub(super) const ACTION_TRIGGER_2FA: u8 = 3;
pub(super) const ACTION_SUBMIT_2FA_CODE: u8 = 4;
pub(super) const ACTION_REQUEST_SMS_CODE: u8 = 5;
pub(super) const ACTION_SUBMIT_SMS_CODE: u8 = 6;
pub(super) const ACTION_CANCEL_SIGN_IN: u8 = 7;
pub(super) const ACTION_SIGN_OUT: u8 = 8;
pub(super) const ACTION_SYNC_WATCH_ACCOUNT: u8 = 9;
pub(super) const ACTION_DELETE_WATCH_ACCOUNT: u8 = 10;
pub(super) const ACTION_RESPOND_PROMPT: u8 = 11;
pub(super) const ACTION_CANCEL_PROMPT: u8 = 12;

pub(super) const TAG_APPLE_ID_UTF8: u8 = 0x01;
pub(super) const TAG_PASSWORD_UTF8: u8 = 0x02;
pub(super) const TAG_ANISETTE_MODE_ASCII: u8 = 0x03;
pub(super) const TAG_COMPANION_ANISETTE_URL_UTF8: u8 = 0x04;
pub(super) const TAG_TWO_FACTOR_CODE_UTF8: u8 = 0x05;
pub(super) const TAG_PHONE_ID_INT32_BE: u8 = 0x06;
pub(super) const TAG_FLAGS: u8 = 0x07;
pub(super) const TAG_ACCOUNT_TYPE_ASCII: u8 = 0x08;
pub(super) const TAG_RAW_PASSWORD_UTF8: u8 = 0x09;
pub(super) const TAG_PROMPT_IDN_ASCII: u8 = 0x0A;
pub(super) const TAG_CREDENTIAL_UTF8: u8 = 0x0B;
pub(super) const TAG_REQUEST_ID_ASCII: u8 = 0x0C;

pub(super) const FLAG_REMOVE_FROM_WATCH: u8 = 0x01;
pub(super) const FLAG_SKIP_INVENTORY_CHECK: u8 = 0x02;

const ACCOUNT_TYPE_ITUNES_STORE: &str = "com.apple.account.iTunesStore";
const ACCOUNT_TYPE_APPLE_ACCOUNT: &str = "com.apple.account.AppleAccount";

pub(super) const MAX_APPLE_ID_BYTES: usize = 320;
pub(super) const MAX_PASSWORD_BYTES: usize = 512;
pub(super) const MAX_CREDENTIAL_BYTES: usize = 8192;
const MAX_ANISETTE_URL_LEN: usize = 256;
pub(super) const APPLE_ACCOUNT_VAULT_MAX_WIPE_BYTES: usize = 512 * 1024;

const SECRET_REQUEST_KEYS: [&str; 6] = [
    "appleIdB64",
    "passwordB64",
    "twoFactorCodeB64",
    "rawPasswordB64",
    "credentialB64",
    "companionAnisetteUrl",
];

pub(super) fn zeroize_request_secrets(request: &mut Value) {
    if let Some(obj) = request.as_object_mut() {
        for key in SECRET_REQUEST_KEYS {
            if let Some(Value::String(mut raw)) = obj.remove(key) {
                raw.zeroize();
            }
        }
    }
}

pub(super) fn extract_secret_b64(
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

pub(super) fn is_valid_utf8_no_ctrl(bytes: &[u8]) -> bool {
    let Ok(s) = std::str::from_utf8(bytes) else {
        return false;
    };
    !s.trim().is_empty() && !s.chars().any(char::is_control)
}

pub(super) fn is_valid_utf8_secret(bytes: &[u8]) -> bool {
    let Ok(s) = std::str::from_utf8(bytes) else {
        return false;
    };
    !s.is_empty() && !s.bytes().any(|b| matches!(b, 0 | b'\r' | b'\n'))
}

pub(super) fn is_valid_six_digit_code(bytes: &[u8]) -> bool {
    bytes.len() == 6 && bytes.iter().all(u8::is_ascii_digit)
}

pub(super) fn is_valid_companion_anisette_url(url: &str) -> bool {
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

pub(super) fn normalize_anisette_mode(raw: Option<&str>) -> Option<&'static str> {
    match raw?.trim() {
        "watch_direct" | "WATCH_DIRECT" => Some("watch_direct"),
        "companion_proxied" | "COMPANION_PROXIED" => Some("companion_proxied"),
        _ => None,
    }
}

pub(super) fn valid_sync_account_type(raw: Option<&str>) -> Option<&'static str> {
    match raw? {
        ACCOUNT_TYPE_ITUNES_STORE => Some(ACCOUNT_TYPE_ITUNES_STORE),
        ACCOUNT_TYPE_APPLE_ACCOUNT => Some(ACCOUNT_TYPE_APPLE_ACCOUNT),
        _ => None,
    }
}

fn encode_awa1_tlv(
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

pub(super) fn encode_awa1_wire_line(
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
pub(super) fn secure_wipe_and_remove_file(path: &Path, max_wipe_bytes: usize) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.file_type().is_file() {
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
