//! Windows full-protocol facade. Raw USB ownership is explicit; no GATT fallback.
use crate::command_request::{MAX_REQUEST_BYTES, parse_command_request};
use serde_json::json;
use std::{
    ffi::{CString, c_char},
    panic::{AssertUnwindSafe, catch_unwind},
    sync::{Mutex, OnceLock},
};
use watch_transport_linux::DesktopProtocolBackend as LinuxBackend;
static BACKEND: OnceLock<Mutex<LinuxBackend>> = OnceLock::new();

/// # Safety
/// pointer addresses length readable bytes. Returned output belongs to aw_core_free.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn aw_core_command(pointer: *const u8, length: usize) -> *mut c_char {
    let output = catch_unwind(AssertUnwindSafe(|| {
        if pointer.is_null() || length > MAX_REQUEST_BYTES {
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

    #[test]
    fn oversized_requests_return_invalid_request_without_initializing_backend() {
        use crate::command_request::{
            MAX_ADD_FACE_REQUEST_BYTES, MAX_APP_PREFS_REQUEST_BYTES,
            MAX_INSTALL_PROFILE_REQUEST_BYTES, MAX_STANDARD_REQUEST_BYTES,
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES, MAX_WEATHER_CITIES_REQUEST_BYTES,
            json_with_exact_len,
        };
        let oversized_cases = [
            json_with_exact_len("snapshot", MAX_STANDARD_REQUEST_BYTES + 1),
            json_with_exact_len("updateWatchAppPreferences", MAX_APP_PREFS_REQUEST_BYTES + 1),
            json_with_exact_len("setWeatherCities", MAX_WEATHER_CITIES_REQUEST_BYTES + 1),
            json_with_exact_len(
                "appendWatchAppUpload",
                MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES + 1,
            ),
            json_with_exact_len(
                "appendWatchWalletPassUpload",
                MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES + 1,
            ),
            json_with_exact_len("removeWatchWalletPass", MAX_STANDARD_REQUEST_BYTES + 1),
            json_with_exact_len("addNativeFace", MAX_ADD_FACE_REQUEST_BYTES + 1),
            json_with_exact_len("installWatchProfile", MAX_INSTALL_PROFILE_REQUEST_BYTES + 1),
        ];
        for oversized in &oversized_cases {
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
