//! M1–M3 Watch apps catalog, storage usage, and app preferences command handlers,
//! snapshot projections, offline cache readers, and preference delta validation.

use super::{LinuxBackend, generate_uuid_v4};
use crate::{
    staging_fs::read_bounded_private_json_file,
    state::{
        State, WATCH_APP_PREFS_MAX_COMMAND_JSON_BYTES, WATCH_APP_PREFS_MAX_FAVORITES,
        WATCH_APP_PREFS_MAX_JSON_BYTES, WATCH_APP_PREFS_MAX_NODES,
        WATCH_APP_PREFS_MAX_STING_ACTIONS, WATCH_APPS_MAX_JSON_BYTES,
        WATCH_STORAGE_MAX_JSON_BYTES, parse_watch_app_prefs_json, parse_watch_apps_json,
        parse_watch_storage_json, token, valid_bundle_id, valid_per_app_bundle_id,
        valid_sting_action_key,
    },
};
use serde_json::{Value, json};
use std::{io::Write, path::Path};

impl LinuxBackend {
    pub(super) fn maybe_request_initial_apps(&mut self) {
        if self.child.is_none() {
            return;
        }
        let epoch = {
            let mut state = self.state.lock().unwrap();
            if !state.ready || !state.verified {
                return;
            }
            let pending = state.pending_initial_apps_epoch.take();
            match (pending, state.transport_epoch.as_deref()) {
                (Some(epoch), Some(current)) if epoch == current => epoch,
                _ => return,
            }
        };
        let request_id = generate_uuid_v4();
        let _ = self.send(&format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_APPS"
        ));
    }

    pub(super) fn append_app_ecosystem_snapshot(
        state: &State,
        obj: &mut serde_json::Map<String, Value>,
    ) {
        if let Some(apps) = &state.watch_apps
            && apps["pair"].as_str() == state.pair_id.as_deref()
            && apps["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(ts) = state.watch_apps_observed_at {
                obj.insert("watchAppsObservedAt".into(), json!(ts));
            }
            if let Some(rev) = state.watch_apps_revision {
                obj.insert("watchAppsRevision".into(), json!(rev));
            }
            obj.insert("watchAppsCount".into(), json!(state.watch_apps_count));
            obj.insert(
                "watchAppsAvailableSystemCount".into(),
                json!(state.watch_apps_available_system_count),
            );
            obj.insert(
                "watchAppsRemovabilityObserved".into(),
                json!(state.watch_apps_removability_observed),
            );
            obj.insert("watchAppsComplete".into(), json!(state.watch_apps_complete));
            if let Some(pair) = apps["pair"].as_str() {
                obj.insert("watchAppsPair".into(), json!(pair));
            }
            if let Some(epoch) = apps["epoch"].as_str() {
                obj.insert("watchAppsEpoch".into(), json!(epoch));
            }
        }
        if let Some(storage) = &state.watch_storage
            && storage["pair"].as_str() == state.pair_id.as_deref()
            && storage["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(ts) = state.watch_storage_observed_at {
                obj.insert("watchStorageObservedAt".into(), json!(ts));
            }
            if let Some(rev) = state.watch_storage_revision {
                obj.insert("watchStorageRevision".into(), json!(rev));
            }
            if let Some(cap) = state.watch_storage_capacity_bytes {
                obj.insert("watchStorageCapacityBytes".into(), json!(cap));
            }
            if let Some(used) = state.watch_storage_used_bytes {
                obj.insert("watchStorageUsedBytes".into(), json!(used));
            }
            if let Some(avail) = state.watch_storage_available_bytes {
                obj.insert("watchStorageAvailableBytes".into(), json!(avail));
            }
            obj.insert(
                "watchStorageAppCount".into(),
                json!(state.watch_storage_app_count),
            );
            if let Some(pair) = storage["pair"].as_str() {
                obj.insert("watchStoragePair".into(), json!(pair));
            }
            if let Some(epoch) = storage["epoch"].as_str() {
                obj.insert("watchStorageEpoch".into(), json!(epoch));
            }
        }
        if let Some(prefs) = &state.watch_app_prefs
            && prefs["pair"].as_str() == state.pair_id.as_deref()
            && prefs["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(ts) = state.watch_app_prefs_observed_at {
                obj.insert("watchAppPrefsObservedAt".into(), json!(ts));
            }
            if let Some(rev) = state.watch_app_prefs_revision {
                obj.insert("watchAppPrefsRevision".into(), json!(rev));
            }
            obj.insert(
                "watchAppPrefsIconCount".into(),
                json!(state.watch_app_prefs_icon_count),
            );
            obj.insert(
                "watchAppPrefsFavoritesCount".into(),
                json!(state.watch_app_prefs_favorites_count),
            );
            obj.insert(
                "watchAppPrefsAppStoreReady".into(),
                json!(state.watch_app_prefs_app_store_ready),
            );
            if let Some(pair) = prefs["pair"].as_str() {
                obj.insert("watchAppPrefsPair".into(), json!(pair));
            }
            if let Some(epoch) = prefs["epoch"].as_str() {
                obj.insert("watchAppPrefsEpoch".into(), json!(epoch));
            }
        }
        if let Some(install) = &state.watch_app_install
            && install["pair"].as_str() == state.pair_id.as_deref()
            && install["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(pair) = state.watch_app_install_pair.as_deref() {
                obj.insert("watchAppInstallPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_app_install_epoch.as_deref() {
                obj.insert("watchAppInstallEpoch".into(), json!(epoch));
            }
            if let Some(rev) = state.watch_app_install_revision {
                obj.insert("watchAppInstallRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_app_install_observed_at {
                obj.insert("watchAppInstallObservedAt".into(), json!(ts));
            }
            if let Some(st) = state.watch_app_install_state.as_deref() {
                obj.insert("watchAppInstallState".into(), json!(st));
            }
            if let Some(progress) = state.watch_app_install_progress {
                obj.insert("watchAppInstallProgress".into(), json!(progress));
            }
            if let Some(bid) = state.watch_app_install_bundle_id.as_deref() {
                obj.insert("watchAppInstallBundleId".into(), json!(bid));
            }
            if let Some(iid) = state.watch_app_install_install_id.as_deref() {
                obj.insert("watchAppInstallInstallId".into(), json!(iid));
            }
        }
        if let Some(profiles) = &state.watch_profiles
            && profiles["pair"].as_str() == state.pair_id.as_deref()
            && profiles["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(pair) = state.watch_profiles_pair.as_deref() {
                obj.insert("watchProfilesPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_profiles_epoch.as_deref() {
                obj.insert("watchProfilesEpoch".into(), json!(epoch));
            }
            if let Some(rev) = state.watch_profiles_revision {
                obj.insert("watchProfilesRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_profiles_observed_at {
                obj.insert("watchProfilesObservedAt".into(), json!(ts));
            }
            obj.insert("watchProfilesCount".into(), json!(state.watch_profiles_count));
        }
        if let Some(wc) = &state.watch_connectivity
            && wc["pair"].as_str() == state.pair_id.as_deref()
            && wc["epoch"].as_str() == state.transport_epoch.as_deref()
        {
            if let Some(pair) = state.watch_connectivity_pair.as_deref() {
                obj.insert("watchConnectivityPair".into(), json!(pair));
            }
            if let Some(epoch) = state.watch_connectivity_epoch.as_deref() {
                obj.insert("watchConnectivityEpoch".into(), json!(epoch));
            }
            if let Some(rev) = state.watch_connectivity_revision {
                obj.insert("watchConnectivityRevision".into(), json!(rev));
            }
            if let Some(ts) = state.watch_connectivity_observed_at {
                obj.insert("watchConnectivityObservedAt".into(), json!(ts));
            }
            obj.insert(
                "watchConnectivityDaemonReady".into(),
                json!(state.watch_connectivity_daemon_ready),
            );
            obj.insert(
                "watchConnectivityReachableCount".into(),
                json!(state.watch_connectivity_reachable_count),
            );
        }
    }

    pub(super) fn cmd_get_watch_apps(&self) -> Value {
        let (live_result, pair_id, seq) = {
            let state = self.state.lock().unwrap();
            let seq = state.watch_apps_seq;
            if self.child.is_some()
                && state.ready
                && state.verified
                && let Some(apps) = &state.watch_apps
                && apps["pair"].as_str() == state.pair_id.as_deref()
                && apps["epoch"].as_str() == state.transport_epoch.as_deref()
            {
                (
                    Some(json!({
                        "status": "OK",
                        "watchApps": apps.clone(),
                        "watchAppsLive": true,
                        "watchAppsSeq": seq,
                        "watchAppsRevision": state.watch_apps_revision,
                        "watchAppsObservedAt": state.watch_apps_observed_at,
                    })),
                    None,
                    seq,
                )
            } else {
                (None, state.pair_id.clone(), seq)
            }
        };
        if let Some(live) = live_result {
            return live;
        }
        if let Some(pair) = pair_id.as_deref().filter(|p| token(p))
            && let Some(offline) = read_watch_apps_catalog_file(&self.state_dir, pair)
        {
            let rev = offline.get("revision").and_then(Value::as_i64);
            let observed_at = offline.get("observedAt").and_then(Value::as_i64);
            return json!({
                "status": "OK",
                "watchApps": offline,
                "watchAppsLive": false,
                "watchAppsSeq": seq,
                "watchAppsRevision": rev,
                "watchAppsObservedAt": observed_at,
            });
        }
        json!({
            "status": "OK",
            "watchApps": Value::Null,
            "watchAppsLive": false,
            "watchAppsSeq": seq,
            "watchAppsRevision": Value::Null,
            "watchAppsObservedAt": Value::Null,
        })
    }

    pub(super) fn cmd_refresh_watch_apps(&mut self, request: &Value) -> Value {
        let epoch = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            epoch.to_owned()
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_APPS");
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_uninstall_watch_app(&mut self, request: &Value) -> Value {
        let (epoch, bundle_id) = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            let Some(bundle_id) = request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
            else {
                return json!({"status":"REJECTED"});
            };
            let allowed = state.watch_apps.as_ref().is_some_and(|apps| {
                apps["pair"].as_str() == state.pair_id.as_deref()
                    && apps["epoch"].as_str() == Some(epoch)
                    && apps["removabilityObserved"] == true
                    && apps["installed"].as_array().is_some_and(|list| {
                        list.iter().any(|entry| {
                            entry["bundleId"].as_str() == Some(bundle_id)
                                && entry["removability"].as_i64() == Some(1)
                                && entry["canUninstall"] == true
                                && entry["placeholder"] != true
                        })
                    })
            });
            if !allowed {
                return json!({"status":"REJECTED"});
            }
            (epoch.to_owned(), bundle_id.to_owned())
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:UNINSTALL_WATCH_APP:{bundle_id}"
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_install_system_watch_app(&mut self, request: &Value) -> Value {
        let (epoch, bundle_id) = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            let Some(bundle_id) = request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
            else {
                return json!({"status":"REJECTED"});
            };
            let allowed = state.watch_apps.as_ref().is_some_and(|apps| {
                apps["pair"].as_str() == state.pair_id.as_deref()
                    && apps["epoch"].as_str() == Some(epoch)
                    && apps["reunionComplete"] == true
                    && apps["availableSystemAppsObserved"] == true
                    && apps["availableSystem"].as_array().is_some_and(|list| {
                        list.iter().any(|entry| {
                            entry["bundleId"].as_str() == Some(bundle_id)
                                && entry["canReinstall"] == true
                        })
                    })
                    && !apps["installed"].as_array().is_some_and(|list| {
                        list.iter()
                            .any(|entry| entry["bundleId"].as_str() == Some(bundle_id))
                    })
            });
            if !allowed {
                return json!({"status":"REJECTED"});
            }
            (epoch.to_owned(), bundle_id.to_owned())
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:INSTALL_SYSTEM_WATCH_APP:{bundle_id}"
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_get_watch_storage(&self) -> Value {
        let (live_result, pair_id, seq) = {
            let state = self.state.lock().unwrap();
            let seq = state.watch_storage_seq;
            if self.child.is_some()
                && state.ready
                && state.verified
                && let Some(storage) = &state.watch_storage
                && storage["pair"].as_str() == state.pair_id.as_deref()
                && storage["epoch"].as_str() == state.transport_epoch.as_deref()
            {
                (
                    Some(json!({
                        "status": "OK",
                        "watchStorage": storage.clone(),
                        "watchStorageLive": true,
                        "watchStorageSeq": seq,
                        "watchStorageRevision": state.watch_storage_revision,
                        "watchStorageObservedAt": state.watch_storage_observed_at,
                    })),
                    None,
                    seq,
                )
            } else {
                (None, state.pair_id.clone(), seq)
            }
        };
        if let Some(live) = live_result {
            return live;
        }
        if let Some(pair) = pair_id.as_deref().filter(|p| token(p))
            && let Some(offline) = read_watch_storage_usage_file(&self.state_dir, pair)
        {
            let rev = offline.get("revision").and_then(Value::as_i64);
            let observed_at = offline.get("observedAt").and_then(Value::as_i64);
            return json!({
                "status": "OK",
                "watchStorage": offline,
                "watchStorageLive": false,
                "watchStorageSeq": seq,
                "watchStorageRevision": rev,
                "watchStorageObservedAt": observed_at,
            });
        }
        json!({
            "status": "OK",
            "watchStorage": Value::Null,
            "watchStorageLive": false,
            "watchStorageSeq": seq,
            "watchStorageRevision": Value::Null,
            "watchStorageObservedAt": Value::Null,
        })
    }

    pub(super) fn cmd_refresh_watch_storage(&mut self, request: &Value) -> Value {
        let epoch = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            epoch.to_owned()
        };
        let request_id = generate_uuid_v4();
        let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:REQUEST_WATCH_STORAGE");
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_purge_watch_storage_cache(&mut self, request: &Value) -> Value {
        let (epoch, bundle_id) = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            let Some(bundle_id) = request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
            else {
                return json!({"status":"REJECTED"});
            };
            let allowed = state.watch_storage.as_ref().is_some_and(|storage| {
                storage["pair"].as_str() == state.pair_id.as_deref()
                    && storage["epoch"].as_str() == Some(epoch)
                    && storage["apps"].as_array().is_some_and(|list| {
                        list.iter().any(|entry| {
                            entry["bundleId"].as_str() == Some(bundle_id)
                                && entry["supportsManualPurge"] == true
                                && entry["canPurge"] == true
                        })
                    })
            });
            if !allowed {
                return json!({"status":"REJECTED"});
            }
            (epoch.to_owned(), bundle_id.to_owned())
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:PURGE_WATCH_STORAGE_CACHE:{bundle_id}"
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }

    pub(super) fn cmd_get_watch_app_preferences(&self) -> Value {
        let (live_result, pair_id, seq) = {
            let state = self.state.lock().unwrap();
            let seq = state.watch_app_prefs_seq;
            if self.child.is_some()
                && state.ready
                && state.verified
                && let Some(prefs) = &state.watch_app_prefs
                && prefs["pair"].as_str() == state.pair_id.as_deref()
                && prefs["epoch"].as_str() == state.transport_epoch.as_deref()
            {
                (
                    Some(json!({
                        "status": "OK",
                        "watchAppPrefs": prefs.clone(),
                        "watchAppPrefsLive": true,
                        "watchAppPrefsSeq": seq,
                        "watchAppPrefsRevision": state.watch_app_prefs_revision,
                        "watchAppPrefsObservedAt": state.watch_app_prefs_observed_at,
                    })),
                    None,
                    seq,
                )
            } else {
                (None, state.pair_id.clone(), seq)
            }
        };
        if let Some(live) = live_result {
            return live;
        }
        if let Some(pair) = pair_id.as_deref().filter(|p| token(p))
            && let Some(offline) = read_watch_app_prefs_file(&self.state_dir, pair)
        {
            let rev = offline.get("revision").and_then(Value::as_i64);
            let observed_at = offline.get("observedAt").and_then(Value::as_i64);
            return json!({
                "status": "OK",
                "watchAppPrefs": offline,
                "watchAppPrefsLive": false,
                "watchAppPrefsSeq": seq,
                "watchAppPrefsRevision": rev,
                "watchAppPrefsObservedAt": observed_at,
            });
        }
        json!({
            "status": "OK",
            "watchAppPrefs": Value::Null,
            "watchAppPrefsLive": false,
            "watchAppPrefsSeq": seq,
            "watchAppPrefsRevision": Value::Null,
            "watchAppPrefsObservedAt": Value::Null,
        })
    }

    pub(super) fn cmd_update_watch_app_preferences(&mut self, request: &Value) -> Value {
        let (epoch, encoded_delta) = {
            let state = self.state.lock().unwrap();
            let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                return json!({"status":"UNAVAILABLE"});
            };
            if self.child.is_none()
                || !state.ready
                || !state.verified
                || state.pair_id.is_none()
                || state.pair_id.as_deref() != request["pairId"].as_str()
                || request["epoch"].as_str() != Some(epoch)
            {
                return json!({"status":"UNAVAILABLE"});
            }
            let Some(payload_json) = request["payloadJson"].as_str() else {
                return json!({"status":"REJECTED"});
            };
            if !validate_watch_app_pref_delta(
                payload_json,
                state.watch_app_prefs.as_ref(),
                state.pair_id.as_deref(),
                epoch,
            ) {
                return json!({"status":"REJECTED"});
            }
            (epoch.to_owned(), crate::b64::encode(payload_json.as_bytes()))
        };
        let request_id = generate_uuid_v4();
        let line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{request_id}:UPDATE_WATCH_APP_PREF:{encoded_delta}"
        );
        let result = self.send(&line);
        if result["status"] == "QUEUED" {
            json!({"status":"QUEUED","requestId":request_id})
        } else {
            result
        }
    }
}

fn read_watch_apps_catalog_file(state_dir: &Path, expected_pair: &str) -> Option<Value> {
    if !token(expected_pair) {
        return None;
    }
    let text =
        read_bounded_private_json_file(state_dir, "apps", "catalog.json", WATCH_APPS_MAX_JSON_BYTES)?;
    let mut parsed = parse_watch_apps_json(&text, expected_pair, None)?;
    if let Some(installed) = parsed.get_mut("installed").and_then(Value::as_array_mut) {
        for entry in installed {
            if let Some(obj) = entry.as_object_mut() {
                obj.insert("canUninstall".into(), Value::Bool(false));
            }
        }
    }
    if let Some(available) = parsed
        .get_mut("availableSystem")
        .and_then(Value::as_array_mut)
    {
        for entry in available {
            if let Some(obj) = entry.as_object_mut() {
                obj.insert("canReinstall".into(), Value::Bool(false));
            }
        }
    }
    Some(parsed)
}

fn read_watch_storage_usage_file(state_dir: &Path, expected_pair: &str) -> Option<Value> {
    if !token(expected_pair) {
        return None;
    }
    let text = read_bounded_private_json_file(
        state_dir,
        "storage",
        "usage.json",
        WATCH_STORAGE_MAX_JSON_BYTES,
    )?;
    let mut parsed = parse_watch_storage_json(&text, expected_pair, None)?;
    if let Some(apps) = parsed.get_mut("apps").and_then(Value::as_array_mut) {
        for entry in apps {
            if let Some(obj) = entry.as_object_mut() {
                obj.insert("canPurge".into(), Value::Bool(false));
            }
        }
    }
    Some(parsed)
}

fn read_watch_app_prefs_file(state_dir: &Path, expected_pair: &str) -> Option<Value> {
    if !token(expected_pair) {
        return None;
    }
    let text = read_bounded_private_json_file(
        state_dir,
        "apps",
        "prefs.json",
        WATCH_APP_PREFS_MAX_JSON_BYTES,
    )?;
    let mut parsed = parse_watch_app_prefs_json(&text, expected_pair, None)?;
    if let Some(obj) = parsed.as_object_mut() {
        obj.insert("canEdit".into(), Value::Bool(false));
    }
    Some(parsed)
}

fn only_allowed_keys(map: &serde_json::Map<String, Value>, allowed: &[&str]) -> bool {
    map.keys().all(|k| allowed.contains(&k.as_str()))
}

pub(super) fn validate_watch_app_pref_delta(
    payload_json: &str,
    live_prefs: Option<&Value>,
    expected_pair: Option<&str>,
    expected_epoch: &str,
) -> bool {
    if payload_json.is_empty()
        || payload_json.len() > WATCH_APP_PREFS_MAX_COMMAND_JSON_BYTES
        || payload_json.chars().any(char::is_control)
    {
        return false;
    }
    let Ok(Value::Object(delta)) = serde_json::from_str::<Value>(payload_json) else {
        return false;
    };
    let Some(kind) = delta.get("kind").and_then(Value::as_str) else {
        return false;
    };
    let matching_live = live_prefs.filter(|p| {
        p["pair"].as_str() == expected_pair && p["epoch"].as_str() == Some(expected_epoch)
    });
    match kind {
        "appStore" => {
            if !only_allowed_keys(&delta, &["kind", "autoDownloadsEnabled", "autoUpdatesEnabled"]) {
                return false;
            }
            if !matching_live.is_some_and(|p| p["appStore"]["activeDsidPresent"] == true) {
                return false;
            }
            let dl = match delta.get("autoDownloadsEnabled") {
                None | Some(Value::Null) => None,
                Some(Value::Bool(b)) => Some(*b),
                _ => return false,
            };
            let up = match delta.get("autoUpdatesEnabled") {
                None | Some(Value::Null) => None,
                Some(Value::Bool(b)) => Some(*b),
                _ => return false,
            };
            dl.is_some() || up.is_some()
        }
        "iconPositions" => {
            if !only_allowed_keys(
                &delta,
                &["kind", "orderedBundleIds", "moveBundleId", "toIndex"],
            ) {
                return false;
            }
            let has_ordered = delta.get("orderedBundleIds").is_some_and(|v| !v.is_null());
            let has_move = delta.contains_key("moveBundleId") || delta.contains_key("toIndex");
            if has_ordered == has_move {
                return false;
            }
            let Some(nodes) = matching_live
                .and_then(|p| p["iconPositions"]["nodes"].as_array())
                .filter(|n| !n.is_empty())
            else {
                return false;
            };
            let observed_ids: std::collections::HashSet<&str> = nodes
                .iter()
                .filter_map(|n| n["bundleId"].as_str())
                .collect();
            if observed_ids.len() != nodes.len() {
                return false;
            }
            if has_move {
                let Some(bid) = delta
                    .get("moveBundleId")
                    .and_then(Value::as_str)
                    .filter(|b| valid_bundle_id(b))
                else {
                    return false;
                };
                if !observed_ids.contains(bid) {
                    return false;
                }
                let Some(to_idx) = delta
                    .get("toIndex")
                    .and_then(Value::as_u64)
                    .and_then(|n| usize::try_from(n).ok())
                else {
                    return false;
                };
                return to_idx < nodes.len() && to_idx < WATCH_APP_PREFS_MAX_NODES;
            }
            let Some(ordered) = delta.get("orderedBundleIds").and_then(Value::as_array) else {
                return false;
            };
            if ordered.is_empty()
                || ordered.len() > WATCH_APP_PREFS_MAX_NODES
                || ordered.len() != observed_ids.len()
            {
                return false;
            }
            let mut seen = std::collections::HashSet::with_capacity(ordered.len());
            for item in ordered {
                let Some(bid) = item.as_str().filter(|b| valid_bundle_id(b)) else {
                    return false;
                };
                if !observed_ids.contains(bid) || !seen.insert(bid) {
                    return false;
                }
            }
            seen.len() == observed_ids.len()
        }
        "favoriteApplications" => {
            if !only_allowed_keys(&delta, &["kind", "bundleIds"]) {
                return false;
            }
            let Some(ids) = delta.get("bundleIds").and_then(Value::as_array) else {
                return false;
            };
            let max_fav = matching_live
                .and_then(|p| p["favorites"]["maxFavorites"].as_u64())
                .and_then(|n| usize::try_from(n).ok())
                .map_or(WATCH_APP_PREFS_MAX_FAVORITES, |n| {
                    n.clamp(1, WATCH_APP_PREFS_MAX_FAVORITES)
                });
            if ids.len() > max_fav {
                return false;
            }
            let mut seen = std::collections::HashSet::with_capacity(ids.len());
            for item in ids {
                let Some(bid) = item.as_str().filter(|b| valid_bundle_id(b)) else {
                    return false;
                };
                if !seen.insert(bid) {
                    return false;
                }
            }
            true
        }
        "liveActivitiesGlobal" => {
            if !only_allowed_keys(&delta, &["kind", "allow", "autoLaunch"]) {
                return false;
            }
            delta.get("allow").is_some_and(Value::is_boolean)
                && delta.get("autoLaunch").is_some_and(Value::is_boolean)
        }
        "liveActivitiesApp" => {
            if !only_allowed_keys(
                &delta,
                &[
                    "kind",
                    "bundleId",
                    "resetToDefault",
                    "allow",
                    "autoLaunchBehavior",
                ],
            ) {
                return false;
            }
            if !delta
                .get("bundleId")
                .and_then(Value::as_str)
                .is_some_and(valid_per_app_bundle_id)
            {
                return false;
            }
            let reset = match delta.get("resetToDefault") {
                None | Some(Value::Null) => false,
                Some(Value::Bool(b)) => *b,
                _ => return false,
            };
            let allow = match delta.get("allow") {
                None | Some(Value::Null) => None,
                Some(Value::Bool(b)) => Some(*b),
                _ => return false,
            };
            let behavior = match delta.get("autoLaunchBehavior") {
                None | Some(Value::Null) => None,
                Some(v) => match v.as_i64().filter(|&n| (0..=2).contains(&n)) {
                    Some(n) => Some(n),
                    None => return false,
                },
            };
            reset || allow.is_some() || behavior.is_some()
        }
        "backlightPrivacyGlobal" => {
            if !only_allowed_keys(
                &delta,
                &[
                    "kind",
                    "privateForApp",
                    "privateForNotification",
                    "privateForLiveActivities",
                ],
            ) {
                return false;
            }
            delta.get("privateForApp").is_some_and(Value::is_boolean)
                && delta
                    .get("privateForNotification")
                    .is_some_and(Value::is_boolean)
                && delta
                    .get("privateForLiveActivities")
                    .is_some_and(Value::is_boolean)
        }
        "backlightPrivacyApp" => {
            if !only_allowed_keys(
                &delta,
                &[
                    "kind",
                    "bundleId",
                    "resetToDefault",
                    "privateForApp",
                    "privateForNotification",
                    "privateForLiveActivities",
                ],
            ) {
                return false;
            }
            if !delta
                .get("bundleId")
                .and_then(Value::as_str)
                .is_some_and(valid_per_app_bundle_id)
            {
                return false;
            }
            let reset = match delta.get("resetToDefault") {
                None | Some(Value::Null) => false,
                Some(Value::Bool(b)) => *b,
                _ => return false,
            };
            let mut any = false;
            for key in [
                "privateForApp",
                "privateForNotification",
                "privateForLiveActivities",
            ] {
                match delta.get(key) {
                    None | Some(Value::Null) => {}
                    Some(Value::Bool(_)) => any = true,
                    _ => return false,
                }
            }
            reset || any
        }
        "returnToApp" => {
            if !only_allowed_keys(
                &delta,
                &[
                    "kind",
                    "bundleId",
                    "resetToDefault",
                    "customTimeoutSeconds",
                    "alwaysReturnInSession",
                ],
            ) {
                return false;
            }
            let Some(bundle_id) = delta
                .get("bundleId")
                .and_then(Value::as_str)
                .filter(|b| valid_per_app_bundle_id(b))
            else {
                return false;
            };
            let reset = match delta.get("resetToDefault") {
                None | Some(Value::Null) => false,
                Some(Value::Bool(b)) => *b,
                _ => return false,
            };
            let has_timeout_key = delta.contains_key("customTimeoutSeconds");
            if let Some(raw_timeout) = delta.get("customTimeoutSeconds")
                && !raw_timeout.is_null()
                && !matches!(raw_timeout.as_i64(), Some(-1 | 120 | 3600))
            {
                return false;
            }
            let always_in_session = match delta.get("alwaysReturnInSession") {
                None | Some(Value::Null) => None,
                Some(Value::Bool(b)) => Some(*b),
                _ => return false,
            };
            if !reset && !has_timeout_key && always_in_session.is_none() {
                return false;
            }
            if !reset && always_in_session == Some(true) {
                let session_capable = matching_live
                    .and_then(|p| p["returnToApp"]["apps"].as_array())
                    .is_some_and(|apps| {
                        apps.iter().any(|entry| {
                            entry["bundleId"].as_str() == Some(bundle_id)
                                && entry["sessionCapable"] == true
                        })
                    });
                if !session_capable {
                    return false;
                }
            }
            true
        }
        "depthAutoLaunch" => {
            if !only_allowed_keys(&delta, &["kind", "behavior", "bundleId", "threshold"]) {
                return false;
            }
            let Some(behavior) = delta
                .get("behavior")
                .and_then(Value::as_i64)
                .filter(|&v| (0..=2).contains(&v))
            else {
                return false;
            };
            if !delta
                .get("threshold")
                .and_then(Value::as_i64)
                .is_some_and(|v| (0..=1).contains(&v))
            {
                return false;
            }
            match delta.get("bundleId") {
                None | Some(Value::Null) => behavior != 1,
                Some(Value::String(s)) => valid_bundle_id(s),
                _ => false,
            }
        }
        "stingQuickSwitch" => {
            if !only_allowed_keys(&delta, &["kind", "enabled", "actionAvailability"]) {
                return false;
            }
            let has_enabled = match delta.get("enabled") {
                None | Some(Value::Null) => false,
                Some(Value::Bool(_)) => true,
                _ => return false,
            };
            let has_actions = match delta.get("actionAvailability") {
                None | Some(Value::Null) => false,
                Some(Value::Object(map)) => {
                    if map.len() > WATCH_APP_PREFS_MAX_STING_ACTIONS {
                        return false;
                    }
                    for (k, v) in map {
                        if !valid_sting_action_key(k) || !v.is_boolean() {
                            return false;
                        }
                    }
                    !map.is_empty()
                }
                _ => return false,
            };
            has_enabled || has_actions
        }
        _ => false,
    }
}

fn zero_and_remove_regular_file(path: &Path) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.is_file() {
        return;
    }
    let mut opts = std::fs::OpenOptions::new();
    opts.write(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    if let Ok(mut file) = opts.open(path)
        && let Ok(fmeta) = file.metadata()
        && fmeta.file_type().is_file()
    {
        let mut remaining = fmeta.len().min(16 * 1024 * 1024);
        let zeros = [0u8; 4096];
        while remaining > 0 {
            let n = remaining.min(zeros.len() as u64) as usize;
            if file.write_all(&zeros[..n]).is_err() {
                break;
            }
            remaining -= n as u64;
        }
        let _ = file.sync_all();
    }
    let _ = std::fs::remove_file(path);
}

pub(super) fn secure_remove_app_prefs_mirror(mirror_root: &Path) {
    let Ok(root_meta) = std::fs::symlink_metadata(mirror_root) else {
        return;
    };
    if root_meta.file_type().is_symlink() || !root_meta.is_dir() {
        return;
    }
    let Ok(entries) = std::fs::read_dir(mirror_root) else {
        return;
    };
    for entry in entries.flatten() {
        let entry_path = entry.path();
        let Ok(entry_meta) = std::fs::symlink_metadata(&entry_path) else {
            continue;
        };
        if entry_meta.file_type().is_symlink() {
            continue;
        }
        if entry_meta.is_file() {
            zero_and_remove_regular_file(&entry_path);
        } else if entry_meta.is_dir() {
            if let Ok(children) = std::fs::read_dir(&entry_path) {
                for child in children.flatten() {
                    let child_path = child.path();
                    let Ok(child_meta) = std::fs::symlink_metadata(&child_path) else {
                        continue;
                    };
                    if !child_meta.file_type().is_symlink() && child_meta.is_file() {
                        zero_and_remove_regular_file(&child_path);
                    }
                }
            }
            let _ = std::fs::remove_dir(&entry_path);
        }
    }
    let _ = std::fs::remove_dir(mirror_root);
}
