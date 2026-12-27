//! Phase A5 Desktop Apple Wallet (`.pkpass`) sync and autonomous Apple Pay /
//! On-Watch App Store readiness FFI command handlers, snapshot projections,
//! and off-FFI 4-endpoint direct-egress TCP readiness prober.

use super::{LinuxBackend, generate_uuid_v4};
use crate::{
    staging_fs::{remove_regular_file_safe, unix_now_ms},
    state::{
        LocalReadinessProbe, State, is_valid_canonical_wallet_unique_id, lowercase_token, token,
        valid_sha256_hex,
    },
    wallet_staging::{
        MAX_WALLET_CHUNK_B64, MAX_WALLET_CHUNK_BYTES, MAX_WALLET_PASS_BYTES, WalletStagingError,
    },
};
use serde_json::{Value, json};
use std::{
    net::{SocketAddr, TcpStream, ToSocketAddrs},
    sync::{Arc, mpsc},
    time::{Duration, Instant},
};

pub(crate) const READINESS_PROBE_COOLDOWN: Duration = Duration::from_secs(5);
const READINESS_PROBE_WALL_TIMEOUT: Duration = Duration::from_secs(5);
const READINESS_SINGLE_PORT_TIMEOUT: Duration = Duration::from_secs(4);
const READINESS_MULTI_PORT_TIMEOUT: Duration = Duration::from_secs(2);
const READINESS_MIN_ADDR_TIMEOUT: Duration = Duration::from_millis(500);
const READINESS_MAX_ADDRS_PER_PORT: usize = 4;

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

pub(super) fn interleave_probe_addrs(
    addrs: impl IntoIterator<Item = SocketAddr>,
) -> Vec<SocketAddr> {
    let mut v4 = Vec::new();
    let mut v6 = Vec::new();
    for addr in addrs {
        match addr {
            SocketAddr::V4(_) => {
                if !v4.contains(&addr) {
                    v4.push(addr);
                }
            }
            SocketAddr::V6(_) => {
                if !v6.contains(&addr) {
                    v6.push(addr);
                }
            }
        }
    }
    let mut out = Vec::with_capacity(READINESS_MAX_ADDRS_PER_PORT);
    let mut i4 = 0usize;
    let mut i6 = 0usize;
    while out.len() < READINESS_MAX_ADDRS_PER_PORT && (i4 < v4.len() || i6 < v6.len()) {
        if i4 < v4.len() {
            out.push(v4[i4]);
            i4 += 1;
        }
        if out.len() < READINESS_MAX_ADDRS_PER_PORT && i6 < v6.len() {
            out.push(v6[i6]);
            i6 += 1;
        }
    }
    out
}

pub(super) fn port_probe_budget(port_count: usize, wall_remaining: Duration) -> Duration {
    let cap = if port_count > 1 {
        READINESS_MULTI_PORT_TIMEOUT
    } else {
        READINESS_SINGLE_PORT_TIMEOUT
    };
    wall_remaining.min(cap)
}

pub(super) fn addr_probe_timeout(
    port_remaining: Duration,
    wall_remaining: Duration,
    remaining_addrs: usize,
) -> Option<Duration> {
    let effective = port_remaining.min(wall_remaining);
    if effective.is_zero() || remaining_addrs == 0 {
        return None;
    }
    let fair_share = effective / (remaining_addrs as u32);
    Some(fair_share.max(READINESS_MIN_ADDR_TIMEOUT).min(effective))
}

fn validate_optional_readiness_session(
    request: &Value,
    state: &State,
    connected: bool,
) -> Result<(), Value> {
    if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null()) {
        let Some(req_pair) = raw_pair.as_str().filter(|s| token(s)) else {
            return Err(rejected(if connected {
                "SESSION_MISMATCH"
            } else {
                "INVALID_ARGUMENT"
            }));
        };
        if connected && state.pair_id.as_deref() != Some(req_pair) {
            return Err(rejected("SESSION_MISMATCH"));
        }
    }
    if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null()) {
        let Some(req_epoch) = raw_epoch.as_str().filter(|s| token(s)) else {
            return Err(rejected(if connected {
                "SESSION_MISMATCH"
            } else {
                "INVALID_ARGUMENT"
            }));
        };
        if connected && state.transport_epoch.as_deref() != Some(req_epoch) {
            return Err(rejected("SESSION_MISMATCH"));
        }
    }
    Ok(())
}

fn probe_tcp_endpoint(
    host: &str,
    port: u16,
    port_deadline: Instant,
    wall_deadline: Instant,
) -> bool {
    let now = Instant::now();
    if now >= port_deadline || now >= wall_deadline {
        return false;
    }
    let Ok(addrs) = (host, port).to_socket_addrs() else {
        return false;
    };
    let candidates = interleave_probe_addrs(addrs);
    let total = candidates.len();
    for (idx, addr) in candidates.into_iter().enumerate() {
        let now = Instant::now();
        let port_remaining = port_deadline.saturating_duration_since(now);
        let wall_remaining = wall_deadline.saturating_duration_since(now);
        let Some(timeout) = addr_probe_timeout(port_remaining, wall_remaining, total - idx) else {
            break;
        };
        if let Ok(stream) = TcpStream::connect_timeout(&addr, timeout) {
            drop(stream);
            return true;
        }
    }
    false
}

/// Runs the 4 hardcoded Apple Pay / APNs / App Store direct-egress TCP probes in parallel
/// with a hard 5 s wall-clock deadline covering BOTH DNS resolution and TCP connect.
pub(crate) fn run_direct_egress_readiness_probe() -> LocalReadinessProbe {
    let deadline = Instant::now() + READINESS_PROBE_WALL_TIMEOUT;
    let (tx, rx) = mpsc::channel::<(u8, bool)>();

    let endpoints: [(u8, &'static str, &'static [u16]); 4] = [
        (0, "smp-device.apple.com", &[443]),
        (1, "courier.push.apple.com", &[5223, 443]),
        (2, "bag.itunes.apple.com", &[443]),
        (3, "is1-ssl.mzstatic.com", &[443]),
    ];

    for (idx, host, ports) in endpoints {
        let sender = tx.clone();
        let _ = std::thread::Builder::new()
            .name(format!("watch-readiness-probe-{idx}"))
            .spawn(move || {
                let mut ok = false;
                let port_count = ports.len();
                for &port in ports {
                    let now = Instant::now();
                    let wall_remaining = deadline.saturating_duration_since(now);
                    if wall_remaining.is_zero() {
                        break;
                    }
                    let port_deadline = now + port_probe_budget(port_count, wall_remaining);
                    if probe_tcp_endpoint(host, port, port_deadline, deadline) {
                        ok = true;
                        break;
                    }
                }
                let _ = sender.send((idx, ok));
            });
    }
    drop(tx);

    let mut results: [Option<bool>; 4] = [None; 4];
    let mut received = 0usize;
    while received < 4 {
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            break;
        }
        match rx.recv_timeout(remaining) {
            Ok((idx, ok)) => {
                if let Some(slot) = results.get_mut(idx as usize)
                    && slot.is_none()
                {
                    *slot = Some(ok);
                    received += 1;
                }
            }
            Err(_) => break,
        }
    }

    let apple_pay = results[0].unwrap_or(false);
    let apns = results[1].unwrap_or(false);
    let app_store_bag = results[2].unwrap_or(false);
    let app_store_cdn = results[3].unwrap_or(false);
    let any_failed = !(apple_pay && apns && app_store_bag && app_store_cdn);

    LocalReadinessProbe {
        probe_revision: 0,
        last_probe_at_ms: unix_now_ms(),
        apple_pay_endpoint_reachable: Some(apple_pay),
        apns_endpoint_reachable: Some(apns),
        app_store_bag_reachable: Some(app_store_bag),
        app_store_cdn_reachable: Some(app_store_cdn),
        probe_via_socks_proxy: false,
        last_probe_error_code: any_failed.then(|| "PROBE_FAILED".to_owned()),
    }
}

impl LinuxBackend {
    fn require_live_wallet_session(
        &self,
        request: &Value,
        require_explicit_pair_epoch: bool,
    ) -> Result<(String, String), Value> {
        let state = self.state.lock().unwrap();
        if self.child.is_none() || !state.ready || !state.verified {
            return Err(unavailable("WATCH_NOT_CONNECTED"));
        }
        let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
            return Err(unavailable("WATCH_NOT_CONNECTED"));
        };
        let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
            return Err(unavailable("WATCH_NOT_CONNECTED"));
        };
        match request.get("pairId").filter(|v| !v.is_null()) {
            Some(raw_pair) => {
                if raw_pair.as_str() != Some(pair) {
                    return Err(rejected("SESSION_MISMATCH"));
                }
            }
            None if require_explicit_pair_epoch => {
                return Err(rejected("SESSION_MISMATCH"));
            }
            None => {}
        }
        match request.get("epoch").filter(|v| !v.is_null()) {
            Some(raw_epoch) => {
                if raw_epoch.as_str() != Some(epoch) {
                    return Err(rejected("SESSION_MISMATCH"));
                }
            }
            None if require_explicit_pair_epoch => {
                return Err(rejected("SESSION_MISMATCH"));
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
                return rejected("SESSION_MISMATCH");
            }
            if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null())
                && raw_epoch.as_str() != state.transport_epoch.as_deref()
            {
                return rejected("SESSION_MISMATCH");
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
            queued(request_id)
        } else {
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_stage_watch_wallet_pass_from_path(&mut self, request: &Value) -> Value {
        let (_, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(file_path) = request["filePath"].as_str() else {
            return rejected("INVALID_ARGUMENT");
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return rejected("INVALID_ARGUMENT");
        };
        let upload_id = generate_uuid_v4();
        let staged = match self.wallet_staging.stage_pass_from_path(
            &self.state_dir,
            file_path,
            sha256,
            upload_id,
        ) {
            Ok(staged) => staged,
            Err(WalletStagingError::Rejected(code)) => return rejected(code),
            Err(WalletStagingError::Unavailable(code)) => return unavailable(code),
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
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_begin_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(total_bytes) = request["totalBytes"].as_u64() else {
            return rejected("INVALID_ARGUMENT");
        };
        if total_bytes == 0 {
            return rejected("EMPTY_FILE");
        }
        if total_bytes > MAX_WALLET_PASS_BYTES {
            return rejected("OVERSIZED");
        }
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return rejected("INVALID_ARGUMENT");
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
            Err(WalletStagingError::Rejected(code)) => rejected(code),
            Err(WalletStagingError::Unavailable(code)) => unavailable(code),
        }
    }

    pub(super) fn cmd_append_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return rejected("INVALID_ARGUMENT");
        };
        let Some(byte_offset) = request["byteOffset"].as_u64() else {
            return rejected("INVALID_ARGUMENT");
        };
        let Some(chunk_b64) = request["chunk"]
            .as_str()
            .filter(|s| !s.is_empty() && s.len() <= MAX_WALLET_CHUNK_B64)
        else {
            return rejected("INVALID_ARGUMENT");
        };
        let Some(mut decoded) = crate::b64::decode(chunk_b64) else {
            return rejected("INVALID_ARGUMENT");
        };
        if decoded.is_empty() || decoded.len() > MAX_WALLET_CHUNK_BYTES {
            decoded.fill(0);
            return rejected("INVALID_ARGUMENT");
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
            Err(WalletStagingError::Rejected(code)) => rejected(code),
            Err(WalletStagingError::Unavailable(code)) => unavailable(code),
        }
    }

    pub(super) fn cmd_finish_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let (pair_id, epoch) = match self.require_live_wallet_session(request, true) {
            Ok(session) => session,
            Err(err) => return err,
        };
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return rejected("INVALID_ARGUMENT");
        };
        let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s)) else {
            return rejected("INVALID_ARGUMENT");
        };
        let staged = match self.wallet_staging.finish_upload(
            &self.state_dir,
            &pair_id,
            &epoch,
            upload_id,
            sha256,
        ) {
            Ok(staged) => staged,
            Err(WalletStagingError::Rejected(code)) => return rejected(code),
            Err(WalletStagingError::Unavailable(code)) => return unavailable(code),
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
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_cancel_watch_wallet_pass_upload(&mut self, request: &Value) -> Value {
        let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s)) else {
            return rejected("INVALID_ARGUMENT");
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
            return rejected("INVALID_ARGUMENT");
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:WATCH_WALLET_REMOVE:{unique_id}"
        );
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            queued(request_id)
        } else {
            unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn cmd_get_watch_readiness_state(&self, request: &Value) -> Value {
        let state = self.state.lock().unwrap();
        let child_alive = self.child.is_some();
        let connected = child_alive && state.ready && state.verified;
        if let Err(err) = validate_optional_readiness_session(request, &state, connected) {
            return err;
        }
        let seq = state.watch_readiness_seq;
        let (merged, summary) = state.merged_readiness_value(child_alive);
        json!({
            "status": "OK",
            "accepted": true,
            "watchReadinessLive": summary.live,
            "watchReadinessSeq": seq,
            "watchReadinessRevision": summary.revision,
            "watchReadinessObservedAt": summary.observed_at_ms,
            "watchReadiness": merged,
        })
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
            let (merged, summary) = state.merged_readiness_value(child_alive);
            return json!({
                "status": "REJECTED",
                "accepted": false,
                "errorCode": "RATE_LIMITED",
                "watchReadinessLive": summary.live,
                "watchReadinessSeq": state.watch_readiness_seq,
                "watchReadinessRevision": summary.revision,
                "watchReadinessObservedAt": summary.observed_at_ms,
                "watchReadiness": merged,
            });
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
        let (merged, summary) = state.merged_readiness_value(self.child.is_some());
        json!({
            "status": "QUEUED",
            "accepted": true,
            "requestId": request_id,
            "watchReadinessLive": summary.live,
            "watchReadinessSeq": state.watch_readiness_seq,
            "watchReadinessRevision": summary.revision,
            "watchReadinessObservedAt": summary.observed_at_ms,
            "watchReadiness": merged,
        })
    }
}
