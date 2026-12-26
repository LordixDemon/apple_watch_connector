//! M5 WatchConnectivity allowlist sync and plugin management command handlers.

use super::LinuxBackend;
use crate::{
    state::{lowercase_token, token},
    watch_connectivity::{is_valid_wc_bundle_id, parse_plugin_name},
};
use serde_json::{Value, json};

impl LinuxBackend {
    pub(super) fn maybe_send_initial_wc_allowlist(&mut self) {
        if self.child.is_none() {
            return;
        }
        let pair_id = {
            let mut state = self.state.lock().unwrap();
            if !state.ready || !state.verified {
                return;
            }
            let pending = state.pending_initial_wc_allowlist_epoch.take();
            match (
                pending,
                state.transport_epoch.as_deref(),
                state.pair_id.as_deref(),
            ) {
                (Some(epoch), Some(current), Some(pair)) if epoch == current => pair.to_owned(),
                _ => return,
            }
        };
        let csv = self.wc.allowlist_csv(&pair_id);
        let _ = self.send(&format!("WC_SET_ALLOWLIST:{csv}"));
    }

    pub(super) fn push_wc_allowlist_if_connected(&mut self, pair_id: &str) {
        if self.child.is_none() {
            return;
        }
        let connected = {
            let state = self.state.lock().unwrap();
            state.ready
                && state.verified
                && state.pair_id.as_deref() == Some(pair_id)
                && state.transport_epoch.is_some()
        };
        if !connected {
            return;
        }
        let csv = self.wc.allowlist_csv(pair_id);
        let _ = self.send(&format!("WC_SET_ALLOWLIST:{csv}"));
    }

    fn require_wc_pair(&self, request: &Value) -> Result<String, Value> {
        let state = self.state.lock().unwrap();
        let Some(actual_pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
            return Err(json!({"status":"UNAVAILABLE"}));
        };
        if let Some(req_pair) = request.get("pairId").and_then(Value::as_str)
            && req_pair != actual_pair
        {
            return Err(json!({"status":"REJECTED"}));
        }
        Ok(actual_pair.to_owned())
    }

    pub(super) fn cmd_get_watch_connectivity_state(&self) -> Value {
        let (pair_id, live_wc, transport_epoch, seq) = {
            let state = self.state.lock().unwrap();
            let seq = state.watch_connectivity_seq;
            let pair = state.pair_id.clone();
            let live = if self.child.is_some()
                && state.ready
                && state.verified
                && let Some(wc) = &state.watch_connectivity
                && wc["pair"].as_str() == state.pair_id.as_deref()
                && wc["epoch"].as_str() == state.transport_epoch.as_deref()
            {
                Some(wc.clone())
            } else {
                None
            };
            let epoch = if self.child.is_some() && state.ready && state.verified {
                state.transport_epoch.clone()
            } else {
                None
            };
            (pair, live, epoch, seq)
        };
        let Some(pair) = pair_id.filter(|p| token(p)) else {
            return json!({
                "status": "OK",
                "watchConnectivity": Value::Null,
                "watchConnectivityLive": false,
                "watchConnectivitySeq": seq,
            });
        };
        let bindings = self.wc.bindings_json(&pair);
        let endpoint = self.wc.endpoint();
        let is_live = live_wc.is_some() || transport_epoch.is_some();
        let mut combined = serde_json::Map::with_capacity(13);
        combined.insert("version".into(), json!(1));
        combined.insert("pair".into(), json!(pair));
        if let Some(ep) = live_wc
            .as_ref()
            .and_then(|w| w.get("epoch"))
            .and_then(Value::as_str)
            .or(transport_epoch.as_deref())
        {
            combined.insert("epoch".into(), json!(ep));
        }
        combined.insert(
            "revision".into(),
            json!(
                live_wc
                    .as_ref()
                    .and_then(|w| w.get("revision"))
                    .and_then(Value::as_i64)
                    .unwrap_or(0)
            ),
        );
        combined.insert(
            "observedAt".into(),
            json!(
                live_wc
                    .as_ref()
                    .and_then(|w| w.get("observedAt"))
                    .and_then(Value::as_i64)
                    .unwrap_or(0)
            ),
        );
        combined.insert(
            "daemonReady".into(),
            json!(
                live_wc
                    .as_ref()
                    .and_then(|w| w.get("daemonReady"))
                    .and_then(Value::as_bool)
                    .unwrap_or(false)
            ),
        );
        combined.insert(
            "firstUnlocked".into(),
            json!(
                live_wc
                    .as_ref()
                    .and_then(|w| w.get("firstUnlocked"))
                    .and_then(Value::as_bool)
                    .unwrap_or(false)
            ),
        );
        combined.insert(
            "reachableApps".into(),
            live_wc
                .as_ref()
                .and_then(|w| w.get("reachableApps"))
                .cloned()
                .unwrap_or_else(|| json!([])),
        );
        combined.insert(
            "discoveredApps".into(),
            live_wc
                .as_ref()
                .and_then(|w| w.get("discoveredApps"))
                .cloned()
                .unwrap_or_else(|| json!([])),
        );
        combined.insert(
            "activeTransfers".into(),
            live_wc
                .as_ref()
                .and_then(|w| w.get("activeTransfers"))
                .cloned()
                .unwrap_or_else(|| json!([])),
        );
        combined.insert("bindings".into(), Value::Array(bindings));
        combined.insert("pendingCallers".into(), json!([]));
        if let Some(ep) = endpoint {
            combined.insert("endpoint".into(), json!(ep));
        }
        json!({
            "status": "OK",
            "watchConnectivity": Value::Object(combined),
            "watchConnectivityLive": is_live,
            "watchConnectivitySeq": seq,
        })
    }

    pub(super) fn cmd_approve_watch_connectivity_plugin(&mut self, request: &Value) -> Value {
        let pair = match self.require_wc_pair(request) {
            Ok(pair) => pair,
            Err(resp) => return resp,
        };
        let Some(plugin_name) = request
            .get("pluginName")
            .or_else(|| request.get("displayName"))
            .and_then(Value::as_str)
            .and_then(parse_plugin_name)
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_PLUGIN_NAME"});
        };
        let Some(bundle_id) = request
            .get("watchAppBundleId")
            .and_then(Value::as_str)
            .filter(|b| is_valid_wc_bundle_id(b))
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_BUNDLE_ID"});
        };
        self.wc.set_active_pair(Some(&pair));
        let (record, client_token) = match self.wc.approve(&pair, &plugin_name, bundle_id) {
            Ok(res) => res,
            Err(code) => {
                return json!({"status":"REJECTED","errorCode":code});
            }
        };
        self.state.lock().unwrap().bump_watch_connectivity_seq();
        self.push_wc_allowlist_if_connected(&pair);
        let mut res = json!({
            "status": "APPROVED",
            "bindingId": record.binding_id,
            "watchAppBundleId": record.watch_app_bundle_id,
            "clientToken": client_token,
        });
        if let Some(ep) = self.wc.endpoint() {
            res["endpoint"] = json!(ep);
        }
        res
    }

    pub(super) fn cmd_revoke_watch_connectivity_plugin(&mut self, request: &Value) -> Value {
        let pair = match self.require_wc_pair(request) {
            Ok(pair) => pair,
            Err(resp) => return resp,
        };
        let Some(binding_id) = request
            .get("bindingId")
            .and_then(Value::as_str)
            .filter(|id| lowercase_token(id))
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_BINDING_ID"});
        };
        match self.wc.revoke(&pair, binding_id) {
            Ok(true) => {
                self.state.lock().unwrap().bump_watch_connectivity_seq();
                self.push_wc_allowlist_if_connected(&pair);
                json!({"status": "REVOKED", "bindingId": binding_id})
            }
            Ok(false) => json!({"status":"REJECTED","errorCode":"UNKNOWN_BINDING"}),
            Err(code) => json!({"status":"REJECTED","errorCode":code}),
        }
    }

    pub(super) fn cmd_rotate_watch_connectivity_token(&mut self, request: &Value) -> Value {
        let pair = match self.require_wc_pair(request) {
            Ok(pair) => pair,
            Err(resp) => return resp,
        };
        let Some(binding_id) = request
            .get("bindingId")
            .and_then(Value::as_str)
            .filter(|id| lowercase_token(id))
        else {
            return json!({"status":"REJECTED","errorCode":"INVALID_BINDING_ID"});
        };
        match self.wc.rotate_token(&pair, binding_id) {
            Ok(client_token) => {
                self.state.lock().unwrap().bump_watch_connectivity_seq();
                json!({
                    "status": "ROTATED",
                    "bindingId": binding_id,
                    "clientToken": client_token,
                })
            }
            Err(code) => json!({"status":"REJECTED","errorCode":code}),
        }
    }
}
