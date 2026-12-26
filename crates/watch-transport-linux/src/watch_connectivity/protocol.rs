//! WatchConnectivity plugin handshake authentication, HAL command writer, and
//! authenticated JSON-lines operation dispatcher.

use super::{
    SlidingRateLimiter, WC_MAX_CONTEXT_BYTES, WC_MAX_MESSAGE_BYTES, WC_MAX_METADATA_JSON_BYTES,
    WatchConnectivityService,
    store::{
        WcBindingRecord, generate_csprng_uuid_v4, is_safe_wc_request_id, is_valid_wc_error_code,
        sanitize_file_name, stage_wc_json_file, stage_wc_transfer_file,
    },
};
use crate::{
    staging_fs::remove_regular_file_safe,
    state::{token, valid_sha256_hex},
};
use serde_json::{Value, json};
use std::{io::Write, path::PathBuf, time::Instant};
use zeroize::Zeroize;

impl WatchConnectivityService {
    pub(super) fn authenticate_handshake(
        &self,
        raw_line: &mut String,
    ) -> Result<WcBindingRecord, &'static str> {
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

    pub(super) fn write_hal_command(&self, line: &str) -> Result<(), &'static str> {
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

    pub(super) fn handle_authenticated_request(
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
        if !self.hal_input.lock().is_ok_and(|g| g.is_some()) {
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
                        remove_regular_file_safe(&bin);
                    }
                    return json!({"ok": false, "error": code});
                }
            };
        if let Err(code) = self.write_hal_command(&format!("WC_SEND_STAGED:{token_uuid}:{sha}")) {
            remove_regular_file_safe(&staged_json_path);
            if let Some(bin) = extra_file_path {
                remove_regular_file_safe(&bin);
            }
            return json!({"ok": false, "error": code});
        }
        json!({"ok": true, "op": op, "token": token_uuid})
    }
}
