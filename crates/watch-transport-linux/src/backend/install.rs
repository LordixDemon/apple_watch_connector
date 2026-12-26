//! M4 Watch app upload, sideload install, and provisioning profile command handlers.

use super::{LinuxBackend, generate_uuid_v4};
use crate::{
    app_install_staging::{
        MAX_WATCH_APP_BYTES, MAX_WATCH_APP_CHUNK_B64, MAX_WATCH_APP_CHUNK_BYTES,
        MAX_WATCH_PROFILE_B64, MAX_WATCH_PROFILE_BYTES, StagingError, remove_staged_file,
    },
    state::{lowercase_token, token, valid_profile_uuid, valid_sha256_hex},
};
use serde_json::{Value, json};

impl LinuxBackend {
    fn require_verified_pair_epoch(&self, request: &Value) -> Option<(String, String)> {
        let state = self.state.lock().unwrap();
        let epoch = state.transport_epoch.as_deref().filter(|e| token(e))?;
        let pair = state.pair_id.as_deref().filter(|p| token(p))?;
        if self.child.is_none()
            || !state.ready
            || !state.verified
            || request["pairId"].as_str() != Some(pair)
            || request["epoch"].as_str() != Some(epoch)
        {
            return None;
        }
        Some((pair.to_owned(), epoch.to_owned()))
    }

    pub(super) fn cmd_begin_watch_app_upload(&mut self, request: &Value) -> Value {
        let Some((pair_id, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(total_bytes) = request["totalBytes"]
            .as_u64()
            .filter(|&n| (1..=MAX_WATCH_APP_BYTES).contains(&n))
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_SIZE","detail":"totalBytes must be 1..=128 MiB"});
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_SHA256","detail":"Expected 64-char lowercase hex SHA-256"});
        };
        let upload_id = generate_uuid_v4();
        match self.app_install_staging.begin_upload(
            &self.state_dir,
            &pair_id,
            &epoch,
            total_bytes,
            sha256,
            upload_id,
        ) {
            Ok(upload_id) => json!({
                "status": "UPLOADING",
                "uploadId": upload_id,
                "byteOffset": 0u64,
                "totalBytes": total_bytes,
            }),
            Err(StagingError::Rejected(code, detail)) => {
                json!({"status":"REJECTED","errorCode":code,"detail":detail})
            }
            Err(StagingError::Unavailable(detail)) => {
                json!({"status":"UNAVAILABLE","detail":detail})
            }
        }
    }

    pub(super) fn cmd_append_watch_app_upload(&mut self, request: &Value) -> Value {
        let Some((pair_id, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_UPLOAD_ID"});
        };
        let Some(byte_offset) = request["byteOffset"].as_u64() else {
            return json!({"status":"REJECTED","errorCode":"INVALID_OFFSET"});
        };
        let Some(chunk_b64) = request["chunk"]
            .as_str()
            .filter(|s| !s.is_empty() && s.len() <= MAX_WATCH_APP_CHUNK_B64)
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_CHUNK"});
        };
        let Some(mut decoded) = crate::b64::decode(chunk_b64) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_CHUNK"});
        };
        if decoded.is_empty() || decoded.len() > MAX_WATCH_APP_CHUNK_BYTES {
            decoded.fill(0);
            return json!({"status":"REJECTED","errorCode":"INVALID_CHUNK"});
        }
        let result = self.app_install_staging.append_chunk(
            &self.state_dir,
            &pair_id,
            &epoch,
            upload_id,
            byte_offset,
            &decoded,
        );
        decoded.fill(0);
        match result {
            Ok((new_offset, total_bytes)) => json!({
                "status": "UPLOADING",
                "uploadId": upload_id,
                "byteOffset": new_offset,
                "totalBytes": total_bytes,
            }),
            Err(StagingError::Rejected(code, detail)) => {
                json!({"status":"REJECTED","errorCode":code,"detail":detail})
            }
            Err(StagingError::Unavailable(detail)) => {
                json!({"status":"UNAVAILABLE","detail":detail})
            }
        }
    }

    pub(super) fn cmd_finish_watch_app_upload(&mut self, request: &Value) -> Value {
        let Some((pair_id, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_UPLOAD_ID"});
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_SHA256"});
        };
        let staged = match self.app_install_staging.finish_upload(
            &self.state_dir,
            &pair_id,
            &epoch,
            upload_id,
            sha256,
        ) {
            Ok(staged) => staged,
            Err(StagingError::Rejected(code, detail)) => {
                return json!({"status":"REJECTED","errorCode":code,"detail":detail});
            }
            Err(StagingError::Unavailable(detail)) => {
                return json!({"status":"UNAVAILABLE","detail":detail});
            }
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:INSTALL_WATCH_APP_FILE:{}:{}",
            staged.token, staged.sha256
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({
                "status": "QUEUED",
                "requestId": request_id,
                "uploadId": staged.token,
            })
        } else {
            remove_staged_file(&staged.final_path);
            result
        }
    }

    pub(super) fn cmd_cancel_watch_app_upload(&mut self, request: &Value) -> Value {
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return json!({"status":"REJECTED"});
        };
        self.app_install_staging
            .cancel_upload(&self.state_dir, upload_id);
        json!({"status":"CANCELLED","uploadId":upload_id})
    }

    pub(super) fn cmd_install_watch_app_from_path(&mut self, request: &Value) -> Value {
        let Some((_, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(file_path) = request["filePath"].as_str() else {
            return json!({"status":"REJECTED","errorCode":"INVALID_PATH"});
        };
        let upload_id = generate_uuid_v4();
        let staged = match self.app_install_staging.stage_app_from_path(
            &self.state_dir,
            file_path,
            upload_id,
        ) {
            Ok(staged) => staged,
            Err(StagingError::Rejected(code, detail)) => {
                return json!({"status":"REJECTED","errorCode":code,"detail":detail});
            }
            Err(StagingError::Unavailable(detail)) => {
                return json!({"status":"UNAVAILABLE","detail":detail});
            }
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:INSTALL_WATCH_APP_FILE:{}:{}",
            staged.token, staged.sha256
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({
                "status": "QUEUED",
                "requestId": request_id,
                "uploadId": staged.token,
                "sha256": staged.sha256,
                "totalBytes": staged.total_bytes,
            })
        } else {
            remove_staged_file(&staged.final_path);
            result
        }
    }

    pub(super) fn cmd_cancel_watch_app_install(&mut self, request: &Value) -> Value {
        let Some((_, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:CANCEL_WATCH_APP_INSTALL");
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_get_watch_app_install_state(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_app_install_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(install) = &state.watch_app_install
            && install["pair"].as_str() == state.pair_id.as_deref()
            && install["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            json!({
                "status": "OK",
                "watchAppInstall": install.clone(),
                "watchAppInstallLive": true,
                "watchAppInstallSeq": seq,
                "watchAppInstallRevision": state.watch_app_install_revision,
                "watchAppInstallObservedAt": state.watch_app_install_observed_at,
            })
        } else {
            json!({
                "status": "OK",
                "watchAppInstall": Value::Null,
                "watchAppInstallLive": false,
                "watchAppInstallSeq": seq,
                "watchAppInstallRevision": Value::Null,
                "watchAppInstallObservedAt": Value::Null,
            })
        }
    }

    pub(super) fn cmd_get_watch_profiles(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_profiles_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(profiles) = &state.watch_profiles
            && profiles["pair"].as_str() == state.pair_id.as_deref()
            && profiles["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            json!({
                "status": "OK",
                "watchProfiles": profiles.clone(),
                "watchProfilesLive": true,
                "watchProfilesSeq": seq,
                "watchProfilesRevision": state.watch_profiles_revision,
                "watchProfilesObservedAt": state.watch_profiles_observed_at,
            })
        } else {
            json!({
                "status": "OK",
                "watchProfiles": Value::Null,
                "watchProfilesLive": false,
                "watchProfilesSeq": seq,
                "watchProfilesRevision": Value::Null,
                "watchProfilesObservedAt": Value::Null,
            })
        }
    }

    pub(super) fn cmd_refresh_watch_profiles(&mut self, request: &Value) -> Value {
        let Some((_, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_PROFILES");
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_install_watch_profile(&mut self, request: &Value) -> Value {
        let Some((_, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_SHA256"});
        };
        let Some(profile_b64) = request["profileBytes"]
            .as_str()
            .filter(|s| !s.is_empty() && s.len() <= MAX_WATCH_PROFILE_B64)
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_PROFILE"});
        };
        let Some(mut decoded) = crate::b64::decode(profile_b64) else {
            return json!({"status":"REJECTED","errorCode":"INVALID_PROFILE"});
        };
        if decoded.is_empty() || decoded.len() > MAX_WATCH_PROFILE_BYTES {
            decoded.fill(0);
            return json!({"status":"REJECTED","errorCode":"INVALID_SIZE"});
        }
        let token_uuid = generate_uuid_v4();
        let staged_result = self.app_install_staging.stage_profile_bytes(
            &self.state_dir,
            &decoded,
            sha256,
            token_uuid,
        );
        decoded.fill(0);
        let staged = match staged_result {
            Ok(staged) => staged,
            Err(StagingError::Rejected(code, detail)) => {
                return json!({"status":"REJECTED","errorCode":code,"detail":detail});
            }
            Err(StagingError::Unavailable(detail)) => {
                return json!({"status":"UNAVAILABLE","detail":detail});
            }
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:INSTALL_WATCH_PROFILE_FILE:{}:{}",
            staged.token, staged.sha256
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            remove_staged_file(&staged.final_path);
            result
        }
    }

    pub(super) fn cmd_remove_watch_profile(&mut self, request: &Value) -> Value {
        let Some((_, epoch)) = self.require_verified_pair_epoch(request) else {
            return json!({"status":"UNAVAILABLE"});
        };
        let Some(profile_uuid) = request["profileUuid"]
            .as_str()
            .filter(|u| valid_profile_uuid(u))
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_PROFILE_UUID"});
        };
        let request_id = generate_uuid_v4();
        let line =
            format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REMOVE_WATCH_PROFILE:{profile_uuid}");
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }
}
