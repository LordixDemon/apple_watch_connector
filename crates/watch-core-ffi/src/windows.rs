//! Windows full-protocol facade. Raw USB ownership is explicit; no GATT fallback.
use serde_json::json;
use std::{
    ffi::{CString, c_char},
    panic::{AssertUnwindSafe, catch_unwind},
    sync::{Mutex, OnceLock},
};
use watch_transport_linux::DesktopProtocolBackend as LinuxBackend;
static BACKEND: OnceLock<Mutex<LinuxBackend>> = OnceLock::new();

const MAX_STANDARD_REQUEST_BYTES: usize = 16384;
const MAX_APP_PREFS_REQUEST_BYTES: usize = 32 * 1024;
const MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES: usize = 128 * 1024;
const MAX_ADD_FACE_REQUEST_BYTES: usize = 178 * 1024;
const MAX_INSTALL_PROFILE_REQUEST_BYTES: usize = 192 * 1024;

fn parse_command_request(bytes: &[u8]) -> Option<serde_json::Value> {
    if bytes.len() > MAX_INSTALL_PROFILE_REQUEST_BYTES {
        return None;
    }
    let request: serde_json::Value = serde_json::from_slice(bytes).ok()?;
    let limit = match request["method"].as_str() {
        Some("installWatchProfile") => MAX_INSTALL_PROFILE_REQUEST_BYTES,
        Some("addNativeFace") => MAX_ADD_FACE_REQUEST_BYTES,
        Some("appendWatchAppUpload") => MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES,
        Some("updateWatchAppPreferences") => MAX_APP_PREFS_REQUEST_BYTES,
        _ => MAX_STANDARD_REQUEST_BYTES,
    };
    if bytes.len() > limit {
        return None;
    }
    Some(request)
}

/// # Safety
/// pointer addresses length readable bytes. Returned output belongs to aw_core_free.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn aw_core_command(pointer: *const u8, length: usize) -> *mut c_char {
    let output = catch_unwind(AssertUnwindSafe(|| {
        if pointer.is_null() || length > MAX_INSTALL_PROFILE_REQUEST_BYTES {
            return json!({"status":"INVALID_REQUEST"});
        }
        let bytes = unsafe { std::slice::from_raw_parts(pointer, length) };
        let Some(request) = parse_command_request(bytes) else {
            return json!({"status":"INVALID_REQUEST"});
        };
        BACKEND
            .get_or_init(|| Mutex::new(LinuxBackend::new()))
            .lock()
            .map(|mut backend| backend.command(request))
            .unwrap_or_else(|_| json!({"status":"CORE_UNAVAILABLE"}))
    }))
    .unwrap_or_else(|_| json!({"status":"CORE_UNAVAILABLE"}));
    CString::new(output.to_string())
        .expect("JSON escapes NUL")
        .into_raw()
}
/// # Safety
/// pointer is null or an unfreed allocation returned by aw_core_command.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn aw_core_free(pointer: *mut c_char) {
    if !pointer.is_null() {
        drop(unsafe { CString::from_raw(pointer) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn malformed_requests_return_owned_json_and_null_free_is_safe() {
        for bytes in [b"{".as_slice(), b"\xff".as_slice()] {
            let pointer = unsafe { aw_core_command(bytes.as_ptr(), bytes.len()) };
            let value: serde_json::Value = unsafe {
                serde_json::from_slice(std::ffi::CStr::from_ptr(pointer).to_bytes()).unwrap()
            };
            assert_eq!(value["status"], "INVALID_REQUEST");
            unsafe {
                aw_core_free(pointer);
            }
        }
        unsafe {
            aw_core_free(std::ptr::null_mut());
        }
    }

    fn json_with_exact_len(method: &str, total_len: usize) -> Vec<u8> {
        let prefix = format!(r#"{{"method":"{method}","pad":""#);
        let suffix = r#""}"#;
        let pad_len = total_len
            .checked_sub(prefix.len() + suffix.len())
            .expect("total_len too small");
        let mut out = Vec::with_capacity(total_len);
        out.extend_from_slice(prefix.as_bytes());
        out.resize(prefix.len() + pad_len, b'a');
        out.extend_from_slice(suffix.as_bytes());
        assert_eq!(out.len(), total_len);
        out
    }

    #[test]
    fn request_size_limits_allow_large_payloads_only_for_exempt_methods_without_backend() {
        let std_max = json_with_exact_len("snapshot", MAX_STANDARD_REQUEST_BYTES);
        let std_over = json_with_exact_len("snapshot", MAX_STANDARD_REQUEST_BYTES + 1);
        let prefs_mid =
            json_with_exact_len("updateWatchAppPreferences", MAX_STANDARD_REQUEST_BYTES + 1);
        let prefs_max =
            json_with_exact_len("updateWatchAppPreferences", MAX_APP_PREFS_REQUEST_BYTES);
        let prefs_over =
            json_with_exact_len("updateWatchAppPreferences", MAX_APP_PREFS_REQUEST_BYTES + 1);
        let chunk_mid =
            json_with_exact_len("appendWatchAppUpload", MAX_APP_PREFS_REQUEST_BYTES + 1);
        let chunk_max =
            json_with_exact_len("appendWatchAppUpload", MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES);
        let chunk_over = json_with_exact_len(
            "appendWatchAppUpload",
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES + 1,
        );
        let add_max = json_with_exact_len("addNativeFace", MAX_ADD_FACE_REQUEST_BYTES);
        let add_over = json_with_exact_len("addNativeFace", MAX_ADD_FACE_REQUEST_BYTES + 1);
        let profile_mid =
            json_with_exact_len("installWatchProfile", MAX_ADD_FACE_REQUEST_BYTES + 1);
        let profile_max =
            json_with_exact_len("installWatchProfile", MAX_INSTALL_PROFILE_REQUEST_BYTES);
        let profile_over =
            json_with_exact_len("installWatchProfile", MAX_INSTALL_PROFILE_REQUEST_BYTES + 1);
        let std_at_profile_max =
            json_with_exact_len("snapshot", MAX_INSTALL_PROFILE_REQUEST_BYTES);

        for wc_method in [
            "getWatchConnectivityState",
            "approveWatchConnectivityPlugin",
            "revokeWatchConnectivityPlugin",
            "rotateWatchConnectivityToken",
        ] {
            let wc_max = json_with_exact_len(wc_method, MAX_STANDARD_REQUEST_BYTES);
            let wc_over = json_with_exact_len(wc_method, MAX_STANDARD_REQUEST_BYTES + 1);
            assert!(parse_command_request(&wc_max).is_some());
            assert!(parse_command_request(&wc_over).is_none());
        }

        assert!(parse_command_request(&std_max).is_some());
        assert!(parse_command_request(&std_over).is_none());
        assert!(parse_command_request(&std_at_profile_max).is_none());
        assert!(parse_command_request(&prefs_mid).is_some());
        assert!(parse_command_request(&prefs_max).is_some());
        assert!(parse_command_request(&prefs_over).is_none());
        assert!(parse_command_request(&chunk_mid).is_some());
        assert!(parse_command_request(&chunk_max).is_some());
        assert!(parse_command_request(&chunk_over).is_none());
        assert!(parse_command_request(&add_max).is_some());
        assert!(parse_command_request(&add_over).is_none());
        assert!(parse_command_request(&profile_mid).is_some());
        assert!(parse_command_request(&profile_max).is_some());
        assert!(parse_command_request(&profile_over).is_none());

        for oversized in [&std_over, &prefs_over, &chunk_over, &add_over, &profile_over] {
            let pointer = unsafe { aw_core_command(oversized.as_ptr(), oversized.len()) };
            let value: serde_json::Value = unsafe {
                serde_json::from_slice(std::ffi::CStr::from_ptr(pointer).to_bytes()).unwrap()
            };
            assert_eq!(value["status"], "INVALID_REQUEST");
            unsafe {
                aw_core_free(pointer);
            }
        }
        assert!(BACKEND.get().is_none());
    }
}
