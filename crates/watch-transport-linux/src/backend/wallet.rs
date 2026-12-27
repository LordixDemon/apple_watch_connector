//! Phase A5 Desktop Apple Wallet (`.pkpass`) sync and autonomous Apple Pay /
//! On-Watch App Store readiness FFI command handlers and snapshot projections.

#[cfg(all(test, unix))]
pub(super) use super::readiness_probe::{
    addr_probe_timeout, interleave_probe_addrs, port_probe_budget,
};
use super::{
    LinuxBackend, cmd_queued, cmd_rejected, cmd_unavailable, generate_uuid_v4,
    readiness_probe::run_direct_egress_readiness_probe,
};
use crate::{
    staging_fs::remove_regular_file_safe,
    state::{
        State, is_valid_canonical_wallet_unique_id, lowercase_token, token, valid_sha256_hex,
    },
    wallet_staging::{
        MAX_WALLET_CHUNK_B64, MAX_WALLET_CHUNK_BYTES, MAX_WALLET_PASS_BYTES, WalletStagingError,
    },
};
use serde_json::{Value, json};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};

pub(crate) const READINESS_PROBE_COOLDOWN: Duration = Duration::from_secs(5);

fn validate_optional_readiness_session(
    request: &Value,
    state: &State,
    connected: bool,
) -> Result<(), Value> {
    if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null()) {
        let Some(req_pair) = raw_pair.as_str().filter(|s| token(s)) else {
            return Err(cmd_rejected(if connected {
                "SESSION_MISMATCH"
            } else {
                "INVALID_ARGUMENT"
            }));
        };
        if connected && state.pair_id.as_deref() != Some(req_pair) {
            return Err(cmd_rejected("SESSION_MISMATCH"));
        }
    }
    if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null()) {
        let Some(req_epoch) = raw_epoch.as_str().filter(|s| token(s)) else {
            return Err(cmd_rejected(if connected {
                "SESSION_MISMATCH"
            } else {
                "INVALID_ARGUMENT"
            }));
        };
        if connected && state.transport_epoch.as_deref() != Some(req_epoch) {
            return Err(cmd_rejected("SESSION_MISMATCH"));
        }
    }
    Ok(())
}

fn readiness_response(
    status: &str,
    accepted: bool,
    extra: Option<(&str, Value)>,
    state: &State,
    child_alive: bool,
) -> Value {
    let (merged, summary) = state.merged_readiness_value(child_alive);
    let mut map = serde_json::Map::with_capacity(8);
    map.insert("status".into(), json!(status));
    map.insert("accepted".into(), json!(accepted));
    if let Some((key, val)) = extra {
        map.insert(key.into(), val);
    }
    map.insert("watchReadinessLive".into(), json!(summary.live));
    map.insert("watchReadinessSeq".into(), json!(state.watch_readiness_seq));
    map.insert("watchReadinessRevision".into(), json!(summary.revision));
    map.insert(
        "watchReadinessObservedAt".into(),
        json!(summary.observed_at_ms),
    );
    map.insert("watchReadiness".into(), merged);
    Value::Object(map)
}

impl LinuxBackend {
    fn require_live_wallet_session(
        &self,
        request: &Value,
        require_explicit_pair_epoch: bool,
    ) -> Result<(String, String), Value> {
        let state = self.state.lock().unwrap();
        if self.child.is_none() || !state.ready || !state.verified {
            return Err(cmd_unavailable("WATCH_NOT_CONNECTED"));
        }
        let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
            return Err(cmd_unavailable("WATCH_NOT_CONNECTED"));
        };
        let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
            return Err(cmd_unavailable("WATCH_NOT_CONNECTED"));
        };
        match request.get("pairId").filter(|v| !v.is_null()) {
            Some(raw_pair) => {
                if raw_pair.as_str() != Some(pair) {
                    return Err(cmd_rejected("SESSION_MISMATCH"));
                }
            }
            None if require_explicit_pair_epoch => {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            }
            None => {}
        }
        match request.get("epoch").filter(|v| !v.is_null()) {
            Some(raw_epoch) => {
                if raw_epoch.as_str() != Some(epoch) {
                    return Err(cmd_rejected("SESSION_MISMATCH"));
                }
            }
            None if require_explicit_pair_epoch => {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            }
            None => {}
        }
        Ok((pair.to_owned(), epoch.to_owned()))
    }

    pub(super) fn append_wallet_watch_snapshot(
        state: &State,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        if let Some(wallet) = &state.watch_wallet
            && wallet["pair"].as_str() == state.pair_id.as_deref()
            && wallet["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(pair) = state.watch_wallet_pair.as_deref() {
                obj.insert("watchWalletPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_wallet_epoch.as_deref() {
                obj.insert("watchWalletEpoch".into(), json!(epoch));
            }
            if let Some(rev) = state.watch_wallet_revision {
                obj.insert("watchWalletRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_wallet_observed_at {
                obj.insert("watchWalletObservedAt".into(), json!(ts));
            }
            if let Some(phase) = state.watch_wallet_sync_phase.as_deref() {
                obj.insert("watchWalletSyncPhase".into(), json!(phase));
            }
            obj.insert(
                "watchWalletReconciled".into(),
                json!(state.watch_wallet_reconciled),
            );
            obj.insert(
                "watchWalletPassCount".into(),
                json!(state.watch_wallet_pass_count),
            );
        }
    }

    /// Appends unconditional flat camelCase §1.4C readiness metadata (online & offline).
    pub(super) fn append_readiness_snapshot(
        state: &State,
        child_alive: bool,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        let (_, summary) = state.merged_readiness_value(child_alive);
        obj.insert("watchReadinessSeq".into(), json!(state.watch_readiness_seq));
        if let Some(pair) = summary.pair.as_deref() {
            obj.insert("watchReadinessPair".into(), json!(pair));
        }
        if let Some(epoch) = summary.epoch.as_deref() {
            obj.insert("watchReadinessEpoch".into(), json!(epoch));
        }
        obj.insert("watchReadinessRevision".into(), json!(summary.revision));
        obj.insert(
            "watchReadinessObservedAt".into(),
            json!(summary.observed_at_ms),
        );
        obj.insert(
            "watchReadinessPasscodeKnown".into(),
            json!(summary.passcode_known),
        );
        if let Some(has_passcode) = summary.has_passcode_set {
            obj.insert("watchReadinessHasPasscodeSet".into(), json!(has_passcode));
        }
        obj.insert("watchReadinessProxyAck".into(), json!(summary.proxy_ack));
        obj.insert(
            "watchReadinessLastProbeAt".into(),
            json!(summary.last_probe_at_ms),
        );
    }

    pub(super) fn cmd_get_watch_wallet_state(&self, request: &Value) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_wallet_seq;
        let connected = self.child.is_some() && state.ready && state.verified;
        if connected {
            if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null())
                && raw_pair.as_str() != state.pair_id.as_deref()
            {
                return cmd_rejected("SESSION_MISMATCH");
            }
            if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null())
                && raw_epoch.as_str() != state.transport_epoch.as_deref()
            {
                return cmd_rejected("SESSION_MISMATCH");
            }
            if let Some(wallet) = &state.watch_wallet
                && wallet["pair"].as_str() == state.pair_id.as_deref()
                && wallet["epoch"].as_str() == state.transport_epoch.as_deref()
            {
                return json!({
                    "status": "OK",
                    "accepted": true,
                    "watchWalletLive": true,
                    "watchWalletSeq": seq,
                    "watchWalletRevision": state.watch_wallet_revision.unwrap_or(0),
                    "watchWalletObservedAt": state.watch_wallet_observed_at.unwrap_or(0),
                    "watchWallet": wallet.clone(),
                });
            }
        }
        json!({
            "status": "OK",
            "accepted": true,
            "watchWalletLive": false,
            "watchWalletSeq": seq,
            "watchWalletRevision": 0,
            "watchWalletObservedAt": 0,
            "watchWallet": Value::Null,
        })
    }

    pub(super) fn cmd_refresh_watch_wallet(&mut self, request: &Value) -> Value {
        let (_, epoch) = match self.require_live_wallet_session(request, false) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:WATCH_WALLET_SYNC");
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            cmd_queued(request_id)
        } else {
            cmd_unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_stage_watch_wallet_pass_from_path(&mut self, request: &Value) -> Value {
        let (_, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(file_path) = request["filePath"].as_str() else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let upload_id = generate_uuid_v4();
        let staged = match self.wallet_staging.stage_pass_from_path(
            &self.state_dir,
            file_path,
            sha256,
            upload_id,
        ) {
            Ok(staged) => staged,
            Err(WalletStagingError::Rejected(code)) => return cmd_rejected(code),
            Err(WalletStagingError::Unavailable(code)) => return cmd_unavailable(code),
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:WATCH_WALLET_ADD:{}:{}",
            staged.token, staged.sha256
        );
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            json!({
                "status": "QUEUED",
                "accepted": true,
                "requestId": request_id,
                "totalBytes": staged.total_bytes,
            })
        } else {
            remove_regular_file_safe(&staged.final_path);
            cmd_unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_begin_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(total_bytes) = request["totalBytes"].as_u64() else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        if total_bytes == 0 {
            return cmd_rejected("EMPTY_FILE");
        }
        if total_bytes > MAX_WALLET_PASS_BYTES {
            return cmd_rejected("OVERSIZED");
        }
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let upload_id = generate_uuid_v4();
        match self.wallet_staging.begin_upload(
            &self.state_dir,
            &pair_id,
            &epoch,
            total_bytes,
            sha256,
            upload_id,
        ) {
            Ok(upload_id) => json!({
                "status": "UPLOADING",
                "accepted": true,
                "uploadId": upload_id,
                "byteOffset": 0u64,
                "totalBytes": total_bytes,
            }),
            Err(WalletStagingError::Rejected(code)) => cmd_rejected(code),
            Err(WalletStagingError::Unavailable(code)) => cmd_unavailable(code),
        }
    }

    pub(super) fn cmd_append_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let Some(byte_offset) = request["byteOffset"].as_u64() else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let Some(chunk_b64) = request["chunk"]
            .as_str()
            .filter(|s| !s.is_empty() && s.len() <= MAX_WALLET_CHUNK_B64)
        else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let Some(mut decoded) = crate::b64::decode(chunk_b64) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        if decoded.is_empty() || decoded.len() > MAX_WALLET_CHUNK_BYTES {
            decoded.fill(0);
            return cmd_rejected("INVALID_ARGUMENT");
        }
        let result = self.wallet_staging.append_chunk(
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
                "accepted": true,
                "uploadId": upload_id,
                "byteOffset": new_offset,
                "totalBytes": total_bytes,
            }),
            Err(WalletStagingError::Rejected(code)) => cmd_rejected(code),
            Err(WalletStagingError::Unavailable(code)) => cmd_unavailable(code),
        }
    }

    pub(super) fn cmd_finish_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let staged = match self.wallet_staging.finish_upload(
            &self.state_dir,
            &pair_id,
            &epoch,
            upload_id,
            sha256,
        ) {
            Ok(staged) => staged,
            Err(WalletStagingError::Rejected(code)) => return cmd_rejected(code),
            Err(WalletStagingError::Unavailable(code)) => return cmd_unavailable(code),
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:WATCH_WALLET_ADD:{}:{}",
            staged.token, staged.sha256
        );
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            json!({
                "status": "QUEUED",
                "accepted": true,
                "requestId": request_id,
                "uploadId": staged.token,
            })
        } else {
            remove_regular_file_safe(&staged.final_path);
            cmd_unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_cancel_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        self.wallet_staging
            .cancel_upload(&self.state_dir, upload_id);
        json!({
            "status": "CANCELLED",
            "accepted": true,
            "uploadId": upload_id,
        })
    }

    pub(super) fn cmd_remove_watch_wallet_pass(&mut self, request: &Value) -> Value {
        let (_, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(unique_id) = request["uniqueId"]
            .as_str()
            .filter(|id| is_valid_canonical_wallet_unique_id(id))
        else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:WATCH_WALLET_REMOVE:{unique_id}"
        );
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            cmd_queued(request_id)
        } else {
            cmd_unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_get_watch_readiness_state(&self, request: &Value) -> Value {
        let state = self.state.lock().unwrap();
        let child_alive = self.child.is_some();
        let connected = child_alive && state.ready && state.verified;
        if let Err(err) = validate_optional_readiness_session(request, &state, connected) {
            return err;
        }
        readiness_response("OK", true, None, &state, child_alive)
    }

    pub(super) fn cmd_refresh_watch_readiness(&mut self, request: &Value) -> Value {
        let child_alive = self.child.is_some();
        let watch_epoch = {
            let state = self.state.lock().unwrap();
            let connected = child_alive && state.ready && state.verified;
            if let Err(err) = validate_optional_readiness_session(request, &state, connected) {
                return err;
            }
            if connected {
                state
                    .transport_epoch
                    .as_deref()
                    .filter(|e| token(e))
                    .map(str::to_owned)
            } else {
                None
            }
        };

        if self
            .last_readiness_probe_started
            .is_some_and(|last| last.elapsed() < READINESS_PROBE_COOLDOWN)
        {
            let state = self.state.lock().unwrap();
            return readiness_response(
                "REJECTED",
                false,
                Some(("errorCode", json!("RATE_LIMITED"))),
                &state,
                child_alive,
            );
        }
        self.last_readiness_probe_started = Some(Instant::now());

        let state_arc = Arc::clone(&self.state);
        #[cfg(test)]
        let probe_override = self.readiness_probe_override.clone();
        let _ = std::thread::Builder::new()
            .name("watch-readiness-probe".into())
            .spawn(move || {
                #[cfg(test)]
                let probe = if let Some(custom) = probe_override {
                    custom()
                } else {
                    run_direct_egress_readiness_probe()
                };
                #[cfg(not(test))]
                let probe = run_direct_egress_readiness_probe();
                if let Ok(mut guard) = state_arc.lock() {
                    guard.set_local_readiness_probe(probe);
                }
            });

        let mut request_id: Option<String> = None;
        if let Some(epoch) = watch_epoch {
            let id = generate_uuid_v4();
            let line = format!("DESKTOP_COMMAND_V1:{epoch}:{id}:WATCH_READINESS_REFRESH");
            if self.send(&line)["status"] == "QUEUED" {
                request_id = Some(id);
            }
        }

        let state = self.state.lock().unwrap();
        readiness_response(
            "QUEUED",
            true,
            Some(("requestId", json!(request_id))),
            &state,
            self.child.is_some(),
        )
    }
}
