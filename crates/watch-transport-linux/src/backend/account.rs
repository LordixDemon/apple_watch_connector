//! Phase A4 Desktop Apple Account FFI command handlers, offline `account_child`
//! lifecycle management, and Watch accounts/sync snapshot projections.

pub(super) use super::account_awa1::{
    APPLE_ACCOUNT_VAULT_MAX_WIPE_BYTES, secure_wipe_and_remove_file,
};
use super::{
    LinuxBackend,
    account_awa1::{
        ACTION_BEGIN_SIGN_IN, ACTION_CANCEL_PROMPT, ACTION_CANCEL_SIGN_IN,
        ACTION_DELETE_WATCH_ACCOUNT, ACTION_GET_STATUS, ACTION_REQUEST_SMS_CODE,
        ACTION_RESPOND_PROMPT, ACTION_SIGN_OUT, ACTION_SUBMIT_2FA_CODE, ACTION_SUBMIT_SMS_CODE,
        ACTION_SYNC_WATCH_ACCOUNT, ACTION_TRIGGER_2FA, FLAG_REMOVE_FROM_WATCH,
        FLAG_SKIP_INVENTORY_CHECK, MAX_APPLE_ID_BYTES, MAX_CREDENTIAL_BYTES, MAX_PASSWORD_BYTES,
        TAG_ACCOUNT_TYPE_ASCII, TAG_ANISETTE_MODE_ASCII, TAG_APPLE_ID_UTF8,
        TAG_COMPANION_ANISETTE_URL_UTF8, TAG_CREDENTIAL_UTF8, TAG_FLAGS, TAG_PASSWORD_UTF8,
        TAG_PHONE_ID_INT32_BE, TAG_PROMPT_IDN_ASCII, TAG_RAW_PASSWORD_UTF8, TAG_REQUEST_ID_ASCII,
        TAG_TWO_FACTOR_CODE_UTF8, encode_awa1_wire_line, extract_secret_b64,
        is_valid_companion_anisette_url, is_valid_six_digit_code, is_valid_utf8_no_ctrl,
        is_valid_utf8_secret, normalize_anisette_mode, valid_sync_account_type,
        zeroize_request_secrets,
    },
    cmd_queued, cmd_rejected, cmd_unavailable, generate_uuid_v4,
};
use crate::state::{State, token};
use serde_json::{Value, json};
use std::{
    io::Write,
    process::Stdio,
    sync::{Arc, atomic::Ordering},
    time::Duration,
};
use zeroize::{Zeroize, Zeroizing};

impl LinuxBackend {
    pub(crate) fn account_available(&self) -> bool {
        #[cfg(not(target_os = "windows"))]
        {
            self.helper.is_file() && self.protocol.join("watch-linux-protocol.jar").is_file()
        }
        #[cfg(target_os = "windows")]
        {
            self.helper.is_file()
                && self.protocol.join("watch-windows-protocol.jar").is_file()
                && self.java().is_file()
        }
    }

    pub(super) fn clear_account_input(&self) {
        if let Ok(mut guard) = self.account_input.lock() {
            *guard = None;
        }
    }

    pub(super) fn set_account_input(&self, stdin: Option<std::process::ChildStdin>) {
        if let Ok(mut guard) = self.account_input.lock() {
            *guard = stdin;
        }
    }

    pub(super) fn reap_account_child(&mut self) {
        let ended = if let Some(child) = self.account_child.as_mut() {
            !matches!(child.try_wait(), Ok(None))
        } else {
            false
        };
        if ended {
            self.account_epoch.fetch_add(1, Ordering::AcqRel);
            self.clear_account_input();
            if let Some(mut child) = self.account_child.take() {
                let _ = crate::worker::finish_child(&mut child, Duration::ZERO);
            }
        }
    }

    /// Stops and reaps any offline `account_child`. MUST be called with ZERO mutexes held!
    pub(super) fn stop_account_child(&mut self) {
        self.account_epoch.fetch_add(1, Ordering::AcqRel);
        if self.account_child.is_some() {
            if let Ok(mut guard) = self.account_input.lock()
                && let Some(input) = guard.as_mut()
            {
                let _ = input.write_all(b"STOP\n").and_then(|()| input.flush());
            }
            self.clear_account_input();
            if let Some(mut child) = self.account_child.take() {
                let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
            }
        } else {
            self.clear_account_input();
        }
    }

    fn ensure_account_child(&mut self) -> Result<(), &'static str> {
        self.reap_account_child();
        if self.child.is_some() || self.account_child.is_some() {
            return Ok(());
        }
        if !self.account_available() {
            return Err("ACCOUNT_UNAVAILABLE");
        }
        let result = self
            .java_command()
            .arg(format!("-Dwatch.files={}", self.state_dir.display()))
            .arg(format!(
                "-Dwatch.tmp={}",
                self.state_dir.join("tmp").display()
            ))
            .args(["-cp"])
            .arg(self.protocol.join("*"))
            .arg(self.host_class())
            .arg(&self.helper)
            .arg("account")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .spawn();
        match result {
            Ok(mut child) => {
                self.set_account_input(child.stdin.take());
                let output = child.stdout.take().expect("piped stdout");
                let state = Arc::clone(&self.state);
                let account_epoch = Arc::clone(&self.account_epoch);
                let expected_epoch = account_epoch.fetch_add(1, Ordering::AcqRel) + 1;
                std::thread::spawn(move || {
                    crate::worker::read_account_events(output, state, account_epoch, expected_epoch)
                });
                self.account_child = Some(child);
                Ok(())
            }
            Err(_) => Err("ACCOUNT_UNAVAILABLE"),
        }
    }

    /// Writes a private command line directly to the active JVM stdin without logging.
    pub(super) fn send_sensitive(&mut self, line: Zeroizing<String>) -> Result<(), &'static str> {
        let using_main = self.child.is_some();
        let target = if using_main {
            &self.input
        } else {
            &self.account_input
        };
        let wrote = target.lock().ok().and_then(|mut guard| {
            guard.as_mut().map(|input| {
                input
                    .write_all(line.as_bytes())
                    .and_then(|()| input.write_all(b"\n"))
                    .and_then(|()| input.flush())
            })
        });
        drop(line);
        match wrote {
            Some(Ok(())) => Ok(()),
            _ => {
                if using_main {
                    self.state
                        .lock()
                        .unwrap()
                        .fail("Protocol command input is unavailable");
                    self.clear_input();
                } else {
                    self.stop_account_child();
                }
                Err("ACCOUNT_UNAVAILABLE")
            }
        }
    }

    fn dispatch_awa1(&mut self, action_code: u8, extra_fields: &[(u8, &[u8])]) -> Value {
        let request_id = generate_uuid_v4();
        let mut fields = Vec::with_capacity(extra_fields.len() + 1);
        fields.extend_from_slice(extra_fields);
        fields.push((TAG_REQUEST_ID_ASCII, request_id.as_bytes()));
        let Ok(line) = encode_awa1_wire_line(action_code, &fields) else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        match self.send_sensitive(line) {
            Ok(()) => cmd_queued(request_id),
            Err(code) => cmd_unavailable(code),
        }
    }

    fn ensure_and_dispatch_awa1(
        &mut self,
        action_code: u8,
        extra_fields: &[(u8, &[u8])],
    ) -> Value {
        if let Err(code) = self.ensure_account_child() {
            return cmd_unavailable(code);
        }
        self.dispatch_awa1(action_code, extra_fields)
    }

    fn dispatch_live_watch_account_command(&mut self, request: &Value, command: &str) -> Value {
        let epoch = match self.require_live_watch_session(request) {
            Ok(epoch) => epoch,
            Err(err) => return err,
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:{command}");
        let res = self.send(&line);
        if res["status"] == "QUEUED" {
            cmd_queued(request_id)
        } else {
            cmd_unavailable("WATCH_NOT_CONNECTED")
        }
    }

    pub(super) fn maybe_request_initial_accounts(&mut self) {
        if self.child.is_none() {
            return;
        }
        let epoch = {
            let mut state = self.state.lock().unwrap();
            if !state.ready || !state.verified {
                return;
            }
            let pending = state.pending_initial_accounts_epoch.take();
            match (pending, state.transport_epoch.as_deref()) {
                (Some(epoch), Some(current)) if epoch == current => epoch,
                _ => return,
            }
        };
        let request_id = generate_uuid_v4();
        let _ = self.send(&format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_ACCOUNTS"
        ));
    }

    pub(super) fn append_account_watch_snapshot(
        state: &State,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        if let Some(accounts) = &state.watch_accounts
            && accounts["pair"].as_str() == state.pair_id.as_deref()
            && accounts["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(rev) = state.watch_accounts_revision {
                obj.insert("watchAccountsRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_accounts_observed_at {
                obj.insert("watchAccountsObservedAt".into(), json!(ts));
            }
            if let Some(pair) = state.watch_accounts_pair.as_deref() {
                obj.insert("watchAccountsPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_accounts_epoch.as_deref() {
                obj.insert("watchAccountsEpoch".into(), json!(epoch));
            }
        }
        if let Some(sync) = &state.watch_account_sync
            && sync["pair"].as_str() == state.pair_id.as_deref()
            && sync["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(rev) = state.watch_account_sync_revision {
                obj.insert("watchAccountSyncRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_account_sync_observed_at {
                obj.insert("watchAccountSyncObservedAt".into(), json!(ts));
            }
            if let Some(st) = state.watch_account_sync_state.as_deref() {
                obj.insert("watchAccountSyncState".into(), json!(st));
            }
            if let Some(pair) = state.watch_account_sync_pair.as_deref() {
                obj.insert("watchAccountSyncPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_account_sync_epoch.as_deref() {
                obj.insert("watchAccountSyncEpoch".into(), json!(epoch));
            }
        }
    }

    fn require_live_watch_session(&self, request: &Value) -> Result<String, Value> {
        let state = self.state.lock().unwrap();
        if self.child.is_none() || !state.ready || !state.verified {
            return Err(cmd_unavailable("WATCH_NOT_CONNECTED"));
        }
        let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
            return Err(cmd_unavailable("WATCH_NOT_CONNECTED"));
        };
        if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null()) {
            let Some(pair) = raw_pair.as_str() else {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            };
            if state.pair_id.as_deref() != Some(pair) {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            }
        }
        if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null()) {
            let Some(expected_epoch) = raw_epoch.as_str() else {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            };
            if expected_epoch != epoch {
                return Err(cmd_rejected("SESSION_MISMATCH"));
            }
        }
        Ok(epoch.to_owned())
    }

    pub(super) fn cmd_get_apple_account_state(&mut self) -> Value {
        let has_snapshot = self.state.lock().unwrap().apple_account.is_some();
        if !has_snapshot
            && self.child.is_none()
            && self.account_child.is_none()
            && self.account_available()
            && self.ensure_account_child().is_ok()
        {
            let request_id = generate_uuid_v4();
            if let Ok(line) = encode_awa1_wire_line(
                ACTION_GET_STATUS,
                &[(TAG_REQUEST_ID_ASCII, request_id.as_bytes())],
            ) {
                let _ = self.send_sensitive(line);
            }
        }
        let state = self.state.lock().unwrap();
        json!({
            "status": "OK",
            "appleAccount": state.apple_account.clone().unwrap_or(Value::Null),
            "appleAccountRevision": state.apple_account_revision,
            "appleAccountUpdatedAt": state.apple_account_updated_at,
            "appleAccountSeq": state.apple_account_seq,
        })
    }

    pub(super) fn cmd_get_watch_accounts(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_accounts_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(accounts) = &state.watch_accounts
            && accounts["pair"].as_str() == state.pair_id.as_deref()
            && accounts["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            return json!({
                "status": "OK",
                "watchAccounts": accounts.clone(),
                "watchAccountsLive": true,
                "watchAccountsRevision": state.watch_accounts_revision,
                "watchAccountsObservedAt": state.watch_accounts_observed_at,
                "watchAccountsSeq": seq,
            });
        }
        json!({
            "status": "OK",
            "watchAccounts": Value::Null,
            "watchAccountsLive": false,
            "watchAccountsRevision": Value::Null,
            "watchAccountsObservedAt": Value::Null,
            "watchAccountsSeq": seq,
        })
    }

    pub(super) fn cmd_get_watch_account_sync(&self) -> Value {
        let state = self.state.lock().unwrap();
        let seq = state.watch_account_sync_seq;
        if self.child.is_some()
            && state.ready
            && state.verified
            && let Some(sync) = &state.watch_account_sync
            && sync["pair"].as_str() == state.pair_id.as_deref()
            && sync["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            return json!({
                "status": "OK",
                "watchAccountSync": sync.clone(),
                "watchAccountSyncLive": true,
                "watchAccountSyncRevision": state.watch_account_sync_revision,
                "watchAccountSyncObservedAt": state.watch_account_sync_observed_at,
                "watchAccountSyncSeq": seq,
            });
        }
        json!({
            "status": "OK",
            "watchAccountSync": Value::Null,
            "watchAccountSyncLive": false,
            "watchAccountSyncRevision": Value::Null,
            "watchAccountSyncObservedAt": Value::Null,
            "watchAccountSyncSeq": seq,
        })
    }

    pub(super) fn cmd_refresh_watch_accounts(&mut self, request: &Value) -> Value {
        self.dispatch_live_watch_account_command(request, "REQUEST_WATCH_ACCOUNTS")
    }

    pub(super) fn cmd_refresh_watch_anisette(&mut self, request: &Value) -> Value {
        self.dispatch_live_watch_account_command(request, "REQUEST_WATCH_ANISETTE")
    }

    pub(super) fn cmd_apple_account_begin_sign_in(&mut self, request: &mut Value) -> Value {
        let apple_id = match extract_secret_b64(request, "appleIdB64", MAX_APPLE_ID_BYTES) {
            Ok(Some(v)) if is_valid_utf8_no_ctrl(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_ARGUMENT");
            }
        };
        let password = match extract_secret_b64(request, "passwordB64", MAX_PASSWORD_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_ARGUMENT");
            }
        };
        let Some(mode) = normalize_anisette_mode(request["anisetteMode"].as_str()) else {
            zeroize_request_secrets(request);
            return cmd_rejected("INVALID_ANISETTE_MODE");
        };
        let companion_url: Option<Zeroizing<String>> = match request
            .as_object_mut()
            .and_then(|obj| obj.remove("companionAnisetteUrl"))
        {
            None | Some(Value::Null) => None,
            Some(Value::String(s)) => {
                let trimmed = s.trim().to_owned();
                let mut raw = s;
                raw.zeroize();
                if trimmed.is_empty() {
                    None
                } else {
                    Some(Zeroizing::new(trimmed))
                }
            }
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_ANISETTE_URL");
            }
        };
        zeroize_request_secrets(request);

        if mode == "companion_proxied" {
            let Some(url) = companion_url.as_deref() else {
                return cmd_rejected("INVALID_ANISETTE_URL");
            };
            if !is_valid_companion_anisette_url(url) {
                return cmd_rejected("INVALID_ANISETTE_URL");
            }
        } else {
            let watch_ready = self.child.is_some() && self.state.lock().unwrap().ready;
            if !watch_ready {
                return cmd_unavailable("WATCH_NOT_CONNECTED");
            }
            if let Some(url) = companion_url.as_deref()
                && !is_valid_companion_anisette_url(url)
            {
                return cmd_rejected("INVALID_ANISETTE_URL");
            }
        }

        let mut fields: Vec<(u8, &[u8])> = vec![
            (TAG_APPLE_ID_UTF8, apple_id.as_slice()),
            (TAG_PASSWORD_UTF8, password.as_slice()),
            (TAG_ANISETTE_MODE_ASCII, mode.as_bytes()),
        ];
        if let Some(url) = companion_url.as_deref() {
            fields.push((TAG_COMPANION_ANISETTE_URL_UTF8, url.as_bytes()));
        }
        self.ensure_and_dispatch_awa1(ACTION_BEGIN_SIGN_IN, &fields)
    }

    pub(super) fn cmd_apple_account_trigger_two_factor(&mut self) -> Value {
        self.ensure_and_dispatch_awa1(ACTION_TRIGGER_2FA, &[])
    }

    pub(super) fn cmd_apple_account_submit_two_factor_code(
        &mut self,
        request: &mut Value,
    ) -> Value {
        let code = match extract_secret_b64(request, "twoFactorCodeB64", 16) {
            Ok(Some(v)) if is_valid_six_digit_code(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_TWO_FACTOR_CODE");
            }
        };
        zeroize_request_secrets(request);
        self.ensure_and_dispatch_awa1(
            ACTION_SUBMIT_2FA_CODE,
            &[(TAG_TWO_FACTOR_CODE_UTF8, code.as_slice())],
        )
    }

    pub(super) fn cmd_apple_account_request_sms_code(&mut self, request: &Value) -> Value {
        let Some(phone_id) = request
            .get("phoneId")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
        else {
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let phone_bytes = phone_id.to_be_bytes();
        self.ensure_and_dispatch_awa1(
            ACTION_REQUEST_SMS_CODE,
            &[(TAG_PHONE_ID_INT32_BE, &phone_bytes)],
        )
    }

    pub(super) fn cmd_apple_account_submit_sms_code(&mut self, request: &mut Value) -> Value {
        let Some(phone_id) = request
            .get("phoneId")
            .and_then(Value::as_i64)
            .and_then(|v| i32::try_from(v).ok())
        else {
            zeroize_request_secrets(request);
            return cmd_rejected("INVALID_ARGUMENT");
        };
        let code = match extract_secret_b64(request, "twoFactorCodeB64", 16) {
            Ok(Some(v)) if is_valid_six_digit_code(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_TWO_FACTOR_CODE");
            }
        };
        zeroize_request_secrets(request);
        let phone_bytes = phone_id.to_be_bytes();
        self.ensure_and_dispatch_awa1(
            ACTION_SUBMIT_SMS_CODE,
            &[
                (TAG_TWO_FACTOR_CODE_UTF8, code.as_slice()),
                (TAG_PHONE_ID_INT32_BE, &phone_bytes),
            ],
        )
    }

    pub(super) fn cmd_apple_account_cancel_sign_in(&mut self) -> Value {
        self.ensure_and_dispatch_awa1(ACTION_CANCEL_SIGN_IN, &[])
    }

    pub(super) fn cmd_apple_account_sign_out(&mut self, request: &Value) -> Value {
        let remove_from_watch = match request.get("removeFromWatch") {
            None | Some(Value::Null) => false,
            Some(Value::Bool(b)) => *b,
            _ => return cmd_rejected("INVALID_ARGUMENT"),
        };
        let flags = [if remove_from_watch {
            FLAG_REMOVE_FROM_WATCH
        } else {
            0u8
        }];
        self.ensure_and_dispatch_awa1(ACTION_SIGN_OUT, &[(TAG_FLAGS, &flags)])
    }

    pub(super) fn cmd_sync_watch_apple_account(&mut self, request: &mut Value) -> Value {
        let raw_password = match extract_secret_b64(request, "rawPasswordB64", MAX_PASSWORD_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => Some(v),
            Ok(None) => None,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_ARGUMENT");
            }
        };
        zeroize_request_secrets(request);

        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(account_type) = valid_sync_account_type(request["accountType"].as_str()) else {
            return cmd_rejected("INVALID_ACCOUNT_TYPE");
        };
        let skip_inventory_check = match request.get("skipInventoryCheck") {
            None | Some(Value::Null) => false,
            Some(Value::Bool(b)) => *b,
            _ => return cmd_rejected("INVALID_ARGUMENT"),
        };
        let flags = [if skip_inventory_check {
            FLAG_SKIP_INVENTORY_CHECK
        } else {
            0u8
        }];
        let mut fields: Vec<(u8, &[u8])> = vec![
            (TAG_ACCOUNT_TYPE_ASCII, account_type.as_bytes()),
            (TAG_FLAGS, &flags),
        ];
        if let Some(pw) = raw_password.as_ref() {
            fields.push((TAG_RAW_PASSWORD_UTF8, pw.as_slice()));
        }
        self.dispatch_awa1(ACTION_SYNC_WATCH_ACCOUNT, &fields)
    }

    pub(super) fn cmd_delete_watch_apple_account(&mut self, request: &Value) -> Value {
        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(account_type) = valid_sync_account_type(request["accountType"].as_str()) else {
            return cmd_rejected("INVALID_ACCOUNT_TYPE");
        };
        self.dispatch_awa1(
            ACTION_DELETE_WATCH_ACCOUNT,
            &[(TAG_ACCOUNT_TYPE_ASCII, account_type.as_bytes())],
        )
    }

    pub(super) fn cmd_respond_watch_account_prompt(&mut self, request: &mut Value) -> Value {
        let credential = match extract_secret_b64(request, "credentialB64", MAX_CREDENTIAL_BYTES) {
            Ok(Some(v)) if is_valid_utf8_secret(&v) => v,
            _ => {
                zeroize_request_secrets(request);
                return cmd_rejected("INVALID_ARGUMENT");
            }
        };
        zeroize_request_secrets(request);

        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(prompt_idn) = request["promptIdn"].as_str().filter(|s| token(s)) else {
            return cmd_rejected("INVALID_PROMPT_ID");
        };
        self.dispatch_awa1(
            ACTION_RESPOND_PROMPT,
            &[
                (TAG_PROMPT_IDN_ASCII, prompt_idn.as_bytes()),
                (TAG_CREDENTIAL_UTF8, credential.as_slice()),
            ],
        )
    }

    pub(super) fn cmd_cancel_watch_account_prompt(&mut self, request: &Value) -> Value {
        if let Err(err) = self.require_live_watch_session(request) {
            return err;
        }
        let Some(prompt_idn) = request["promptIdn"].as_str().filter(|s| token(s)) else {
            return cmd_rejected("INVALID_PROMPT_ID");
        };
        self.dispatch_awa1(
            ACTION_CANCEL_PROMPT,
            &[(TAG_PROMPT_IDN_ASCII, prompt_idn.as_bytes())],
        )
    }
}
