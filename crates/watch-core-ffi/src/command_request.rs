//! Bounded FFI JSON command request parser shared by desktop Linux and Windows facades.

pub(crate) const MAX_STANDARD_REQUEST_BYTES: usize = 16384;
pub(crate) const MAX_APP_PREFS_REQUEST_BYTES: usize = 32 * 1024;
pub(crate) const MAX_WEATHER_CITIES_REQUEST_BYTES: usize = 64 * 1024;
pub(crate) const MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES: usize = 128 * 1024;
pub(crate) const MAX_ADD_FACE_REQUEST_BYTES: usize = 178 * 1024;
pub(crate) const MAX_INSTALL_PROFILE_REQUEST_BYTES: usize = 192 * 1024;
pub(crate) const MAX_REQUEST_BYTES: usize = MAX_INSTALL_PROFILE_REQUEST_BYTES;

pub(crate) fn parse_command_request(bytes: &[u8]) -> Option<serde_json::Value> {
    if bytes.len() > MAX_REQUEST_BYTES {
        return None;
    }
    let request: serde_json::Value = serde_json::from_slice(bytes).ok()?;
    let limit = match request["method"].as_str() {
        Some("installWatchProfile") => MAX_INSTALL_PROFILE_REQUEST_BYTES,
        Some("addNativeFace") => MAX_ADD_FACE_REQUEST_BYTES,
        Some("appendWatchAppUpload" | "appendWatchWalletPassUpload") => {
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES
        }
        Some("updateWatchAppPreferences") => MAX_APP_PREFS_REQUEST_BYTES,
        Some("setWeatherCities") => MAX_WEATHER_CITIES_REQUEST_BYTES,
        _ => MAX_STANDARD_REQUEST_BYTES,
    };
    if bytes.len() > limit {
        return None;
    }
    Some(request)
}

#[cfg(test)]
pub(crate) fn json_with_exact_len(method: &str, total_len: usize) -> Vec<u8> {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn request_size_limits_allow_large_payloads_only_for_exempt_methods() {
        let std_max = json_with_exact_len("snapshot", MAX_STANDARD_REQUEST_BYTES);
        let std_over = json_with_exact_len("snapshot", MAX_STANDARD_REQUEST_BYTES + 1);
        let set_face_over = json_with_exact_len("setActiveFace", MAX_STANDARD_REQUEST_BYTES + 1);
        let prefs_mid =
            json_with_exact_len("updateWatchAppPreferences", MAX_STANDARD_REQUEST_BYTES + 1);
        let prefs_max =
            json_with_exact_len("updateWatchAppPreferences", MAX_APP_PREFS_REQUEST_BYTES);
        let prefs_over =
            json_with_exact_len("updateWatchAppPreferences", MAX_APP_PREFS_REQUEST_BYTES + 1);
        let std_at_prefs_max = json_with_exact_len("snapshot", MAX_APP_PREFS_REQUEST_BYTES);
        let weather_mid =
            json_with_exact_len("setWeatherCities", MAX_STANDARD_REQUEST_BYTES + 1);
        let weather_max =
            json_with_exact_len("setWeatherCities", MAX_WEATHER_CITIES_REQUEST_BYTES);
        let weather_over =
            json_with_exact_len("setWeatherCities", MAX_WEATHER_CITIES_REQUEST_BYTES + 1);
        let std_at_weather_max =
            json_with_exact_len("snapshot", MAX_WEATHER_CITIES_REQUEST_BYTES);
        let chunk_mid =
            json_with_exact_len("appendWatchAppUpload", MAX_APP_PREFS_REQUEST_BYTES + 1);
        let chunk_max =
            json_with_exact_len("appendWatchAppUpload", MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES);
        let chunk_over = json_with_exact_len(
            "appendWatchAppUpload",
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES + 1,
        );
        let std_at_chunk_max =
            json_with_exact_len("snapshot", MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES);
        let add_mid = json_with_exact_len("addNativeFace", MAX_STANDARD_REQUEST_BYTES + 1);
        let add_max = json_with_exact_len("addNativeFace", MAX_ADD_FACE_REQUEST_BYTES);
        let add_over = json_with_exact_len("addNativeFace", MAX_ADD_FACE_REQUEST_BYTES + 1);
        let std_at_add_max = json_with_exact_len("snapshot", MAX_ADD_FACE_REQUEST_BYTES);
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
            "getWatchWalletState",
            "refreshWatchWallet",
            "stageWatchWalletPassFromPath",
            "beginWatchWalletPassUpload",
            "finishWatchWalletPassUpload",
            "cancelWatchWalletPassUpload",
            "removeWatchWalletPass",
            "getWatchReadinessState",
            "refreshWatchReadiness",
        ] {
            let wc_max = json_with_exact_len(wc_method, MAX_STANDARD_REQUEST_BYTES);
            let wc_over = json_with_exact_len(wc_method, MAX_STANDARD_REQUEST_BYTES + 1);
            assert!(parse_command_request(&wc_max).is_some());
            assert!(parse_command_request(&wc_over).is_none());
        }

        let wallet_chunk_mid =
            json_with_exact_len("appendWatchWalletPassUpload", MAX_APP_PREFS_REQUEST_BYTES + 1);
        let wallet_chunk_max = json_with_exact_len(
            "appendWatchWalletPassUpload",
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES,
        );
        let wallet_chunk_over = json_with_exact_len(
            "appendWatchWalletPassUpload",
            MAX_WATCH_APP_UPLOAD_CHUNK_REQUEST_BYTES + 1,
        );
        assert!(parse_command_request(&wallet_chunk_mid).is_some());
        assert!(parse_command_request(&wallet_chunk_max).is_some());
        assert!(parse_command_request(&wallet_chunk_over).is_none());

        assert!(parse_command_request(&std_max).is_some());
        assert!(parse_command_request(&std_over).is_none());
        assert!(parse_command_request(&set_face_over).is_none());
        assert!(parse_command_request(&std_at_prefs_max).is_none());
        assert!(parse_command_request(&std_at_weather_max).is_none());
        assert!(parse_command_request(&std_at_chunk_max).is_none());
        assert!(parse_command_request(&std_at_add_max).is_none());
        assert!(parse_command_request(&std_at_profile_max).is_none());
        assert!(parse_command_request(&prefs_mid).is_some());
        assert!(parse_command_request(&prefs_max).is_some());
        assert!(parse_command_request(&prefs_over).is_none());
        assert!(parse_command_request(&weather_mid).is_some());
        assert!(parse_command_request(&weather_max).is_some());
        assert!(parse_command_request(&weather_over).is_none());
        assert!(parse_command_request(&chunk_mid).is_some());
        assert!(parse_command_request(&chunk_max).is_some());
        assert!(parse_command_request(&chunk_over).is_none());
        assert!(parse_command_request(&add_mid).is_some());
        assert!(parse_command_request(&add_max).is_some());
        assert!(parse_command_request(&add_over).is_none());
        assert!(parse_command_request(&profile_mid).is_some());
        assert!(parse_command_request(&profile_max).is_some());
        assert!(parse_command_request(&profile_over).is_none());
    }
}
