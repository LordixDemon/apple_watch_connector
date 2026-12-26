//! Linux command facade and ownership of the portable protocol worker.
use crate::{
    app_install_staging::{
        AppInstallStaging, MAX_WATCH_APP_BYTES, MAX_WATCH_APP_CHUNK_B64,
        MAX_WATCH_APP_CHUNK_BYTES, MAX_WATCH_PROFILE_B64, MAX_WATCH_PROFILE_BYTES, StagingError,
        remove_staged_file,
    },
    state::{
        State, WATCH_APP_PREFS_MAX_COMMAND_JSON_BYTES, WATCH_APP_PREFS_MAX_FAVORITES,
        WATCH_APP_PREFS_MAX_JSON_BYTES, WATCH_APP_PREFS_MAX_NODES,
        WATCH_APP_PREFS_MAX_STING_ACTIONS, WATCH_APPS_MAX_JSON_BYTES,
        WATCH_STORAGE_MAX_JSON_BYTES, lowercase_token, parse_watch_app_prefs_json,
        parse_watch_apps_json, parse_watch_storage_json, token, valid_bundle_id,
        valid_per_app_bundle_id, valid_profile_uuid, valid_sha256_hex, valid_sting_action_key,
    },
    watch_connectivity::{WatchConnectivityService, is_valid_wc_bundle_id, parse_plugin_name},
    watch_settings::find_spec,
};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    io::Write,
    path::PathBuf,
    process::{Child, ChildStdin, Command, Stdio},
    sync::{Arc, Mutex},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

/// Same-user UNIX control socket method allowlist shared by watch-core-ffi and watch-linux-daemon.
pub const CONTROL_SOCKET_METHODS: [&str; 7] = [
    "sendBulletin",
    "removeBulletin",
    "sendSectionInfo",
    "sendBulletinSettings",
    "bulletinStatus",
    "healthStatus",
    "pullHealth",
];

pub fn is_control_socket_method(method: &str) -> bool {
    CONTROL_SOCKET_METHODS.contains(&method)
}

const SET_SECTION_INFO_MAX_BYTES: usize = 131_072;
const SET_SECTION_INFO_MAX_B64: usize = SET_SECTION_INFO_MAX_BYTES.div_ceil(3) * 4;
const BULLETIN_SETTINGS_MAX_BYTES: usize = 4_096;
const BULLETIN_SETTINGS_MAX_B64: usize = 8_192;
const SOFTWARE_UPDATE_TERMS_MAX_BYTES: usize = 262_144;
const DEFAULT_TEST_SECTION_ID: &str = "dev.applewatchandroid.companion.apple_watch_companion";
const DEFAULT_TEST_SECTION_NAME: &str = "Watch Companion";
const DEFAULT_TEST_TITLE: &str = "Test Notification";
const DEFAULT_TEST_MESSAGE: &str = "Apple Watch Companion test alert";

pub struct LinuxBackend {
    state: Arc<Mutex<State>>,
    child: Option<Child>,
    input: Arc<Mutex<Option<ChildStdin>>>,
    wc: Arc<WatchConnectivityService>,
    protocol: PathBuf,
    helper: PathBuf,
    state_dir: PathBuf,
    resume_after_stop: bool,
    stop_deadline: Option<Instant>,
    adapters: crate::adapters::AdapterRegistry,
    health: crate::health::HealthSnapshotCache,
    app_install_staging: AppInstallStaging,
    active_strategies: Vec<u8>,
}
impl Default for LinuxBackend {
    fn default() -> Self {
        Self::new()
    }
}
impl LinuxBackend {
    pub fn new() -> Self {
        let executable = std::env::current_exe().unwrap_or_default();
        let bundle = executable.parent().unwrap_or(std::path::Path::new("."));
        #[cfg(not(target_os = "windows"))]
        let protocol = std::env::var_os("WATCH_LINUX_PROTOCOL_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(|| bundle.join("lib/protocol"));
        #[cfg(not(target_os = "windows"))]
        let helper = std::env::var_os("WATCH_LINUX_HCI_HELPER")
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("/usr/local/libexec/watch-companion/watch-linux-hci"));
        #[cfg(not(target_os = "windows"))]
        let state_dir = std::env::var_os("XDG_STATE_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(".local/state")
            })
            .join("watch-companion");
        #[cfg(target_os = "windows")]
        let protocol = std::env::var_os("WATCH_WINDOWS_PROTOCOL_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(|| bundle.join("protocol"));
        #[cfg(target_os = "windows")]
        let helper = std::env::var_os("WATCH_WINDOWS_HCI_HELPER")
            .map(PathBuf::from)
            .unwrap_or_else(|| bundle.join("watch-windows-hci.exe"));
        #[cfg(target_os = "windows")]
        let state_dir = std::env::var_os("WATCH_WINDOWS_STATE_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                PathBuf::from(std::env::var_os("LOCALAPPDATA").unwrap_or_default())
                    .join("watch-companion")
            });
        let mut state = State::default();
        state.restore_public_pair(&state_dir);
        let initial_pair = state.pair_id.clone();
        let input = Arc::new(Mutex::new(None));
        let wc = WatchConnectivityService::start(
            state_dir.clone(),
            Arc::clone(&input),
            initial_pair,
        );
        Self {
            state: Arc::new(Mutex::new(state)),
            child: None,
            input,
            wc,
            protocol,
            helper,
            adapters: crate::adapters::AdapterRegistry::new(state_dir.clone()),
            health: crate::health::HealthSnapshotCache::default(),
            app_install_staging: AppInstallStaging::default(),
            state_dir,
            resume_after_stop: false,
            stop_deadline: None,
            active_strategies: vec![4],
        }
    }
    fn clear_input(&self) {
        if let Ok(mut guard) = self.input.lock() {
            *guard = None;
        }
    }
    fn set_input(&self, stdin: Option<ChildStdin>) {
        if let Ok(mut guard) = self.input.lock() {
            *guard = stdin;
        }
    }
    fn has_input(&self) -> bool {
        self.input.lock().is_ok_and(|g| g.is_some())
    }
    #[cfg(all(test, unix))]
    fn new_for_test(state_dir: PathBuf, wc_socket: Option<PathBuf>) -> Self {
        let mut state = State::default();
        state.restore_public_pair(&state_dir);
        let initial_pair = state.pair_id.clone();
        let input = Arc::new(Mutex::new(None));
        let wc = match wc_socket {
            Some(sock) => WatchConnectivityService::start_with_unix_path(
                state_dir.clone(),
                sock,
                Arc::clone(&input),
                initial_pair,
            ),
            None => WatchConnectivityService::start(
                state_dir.clone(),
                Arc::clone(&input),
                initial_pair,
            ),
        };
        Self {
            state: Arc::new(Mutex::new(state)),
            child: None,
            input,
            wc,
            protocol: state_dir.join("protocol"),
            helper: state_dir.join("helper"),
            adapters: crate::adapters::AdapterRegistry::new(state_dir.clone()),
            health: crate::health::HealthSnapshotCache::default(),
            app_install_staging: AppInstallStaging::default(),
            state_dir,
            resume_after_stop: false,
            stop_deadline: None,
            active_strategies: vec![4],
        }
    }
    fn java(&self) -> PathBuf {
        #[cfg(target_os = "windows")]
        {
            std::env::var_os("WATCH_WINDOWS_JAVA")
                .map(PathBuf::from)
                .unwrap_or_else(|| {
                    self.protocol
                        .parent()
                        .unwrap_or(std::path::Path::new("."))
                        .join("jre/bin/java.exe")
                })
        }
        #[cfg(not(target_os = "windows"))]
        {
            PathBuf::from("java")
        }
    }
    fn java_command(&self) -> Command {
        let mut command = Command::new(self.java());
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            command.creation_flags(0x08000000);
        }
        // Non-English Windows (e.g. GBK/CP936, CP1251) and non-UTF-8 POSIX locales
        // default JVM stdio to the OS codepage, breaking the Rust UTF-8 event pipe
        // on non-ASCII log lines (such as 'Δ' or non-ASCII watch/notification text).
        // Cover both JDK 17 (sun.*.encoding) and JDK 18+ (*.encoding) properties.
        command.args([
            "-Dfile.encoding=UTF-8",
            "-Dsun.stdout.encoding=UTF-8",
            "-Dsun.stderr.encoding=UTF-8",
            "-Dsun.stdin.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            "-Dstdin.encoding=UTF-8",
        ]);
        command
    }
    fn host_class(&self) -> &'static str {
        if cfg!(target_os = "windows") {
            "dev.applewatchandroid.bridge.WindowsProtocolHost"
        } else {
            "dev.applewatchandroid.bridge.LinuxProtocolHost"
        }
    }
    fn protocol_fingerprint(&self) -> Option<String> {
        let path = self.protocol.join("protocol-manifest.json");
        let metadata = std::fs::symlink_metadata(&path).ok()?;
        if !metadata.is_file() || metadata.len() > 512 * 1024 {
            return None;
        }
        let bytes = std::fs::read(&path).ok()?;
        let value = serde_json::from_slice::<Value>(&bytes).ok()?;
        let artifacts = value.get("artifacts")?.as_object()?;
        let candidates = if cfg!(target_os = "windows") {
            ["watch-windows-protocol.jar", "watch-linux-protocol.jar"]
        } else {
            ["watch-linux-protocol.jar", "watch-windows-protocol.jar"]
        };
        for name in candidates {
            if let Some(digest) = artifacts.get(name).and_then(Value::as_str)
                && digest.len() == 64
                && digest
                    .bytes()
                    .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
            {
                return Some(digest[..12].to_owned());
            }
        }
        None
    }
    fn available(&self) -> bool {
        #[cfg(not(target_os = "windows"))]
        {
            self.helper.is_file() && self.protocol.join("watch-linux-protocol.jar").is_file()
        }
        #[cfg(target_os = "windows")]
        {
            self.helper.is_file()
                && self.protocol.join("watch-windows-protocol.jar").is_file()
                && self.java().is_file()
                && self.adapters.raw_hci_available()
        }
    }
    fn reap(&mut self) {
        if self.child.is_some() && self.state.lock().unwrap().phase == "FAILED" {
            self.clear_input();
            self.stop_deadline
                .get_or_insert_with(|| Instant::now() + Duration::from_secs(5));
        }
        let mut resume = false;
        let ended = if let Some(child) = self.child.as_mut() {
            match child.try_wait() {
                Ok(Some(status)) => Some(format!("Protocol worker ended: {status}")),
                Ok(None)
                    if !self
                        .stop_deadline
                        .is_some_and(|deadline| Instant::now() >= deadline) =>
                {
                    None
                }
                result => {
                    let reason = match result {
                        Err(error) => format!("Protocol worker wait failed: {error}"),
                        _ => "Protocol worker stop timed out".into(),
                    };
                    if let Ok(mut guard) = self.input.lock() {
                        *guard = None;
                    }
                    let _ = crate::worker::finish_child(child, Duration::ZERO);
                    Some(reason)
                }
            }
        } else {
            None
        };
        if let Some(reason) = ended {
            self.adapters.invalidate();
            self.child = None;
            self.clear_input();
            self.stop_deadline = None;
            let mut state = self.state.lock().unwrap();
            state.ready = false;
            state.ids_ready = false;
            state.about = None;
            state.clear_device_properties();
            state.clear_sysdiagnose_inventory();
            state.clear_notification_state();
            state.clear_face_list();
            state.clear_watch_apps();
            state.clear_watch_storage();
            state.clear_watch_app_prefs();
            state.clear_watch_app_install();
            state.clear_watch_profiles();
            state.clear_watch_connectivity();
            state.activation_challenge = None;
            state.pending_initial_about_epoch = None;
            state.pending_initial_apps_epoch = None;
            state.pending_initial_wc_allowlist_epoch = None;
            state.adapter = "UNKNOWN".into();
            if state.phase == "DISCONNECTING" {
                state.phase = "IDLE".into();
                state.error = None;
                state.le_link_summary = None;
                resume = self.resume_after_stop;
                self.resume_after_stop = false;
            } else if state.phase != "FAILED" {
                state.fail(reason);
            }
            if !resume {
                self.resume_after_stop = false;
            }
            drop(state);
            self.app_install_staging.clear_all(&self.state_dir);
            // Preserve persisted wc/bindings.json across reconnects; only clear ephemeral staging and notify live IPC clients.
            self.wc.on_watch_disconnected();
        }
        if resume {
            self.start(true, &[4]);
        }
    }
    fn confirm_setup(&mut self) -> Value {
        let pair = {
            let state = self.state.lock().unwrap();
            if !state.activated || state.ready {
                return json!({"status":"NO_PENDING_SETUP"});
            }
            let Some(pair) = state.pair_id.clone() else {
                return json!({"status":"NO_PAIR"});
            };
            pair
        };
        let child = self
            .java_command()
            .arg(format!("-Dwatch.files={}", self.state_dir.display()))
            .arg("-cp")
            .arg(self.protocol.join("*"))
            .arg(self.host_class())
            .arg(&self.helper)
            .arg("confirm")
            .arg(pair)
            .stdout(Stdio::null())
            .stderr(Stdio::inherit())
            .spawn();
        let Ok(mut child) = child else {
            return json!({"status":"UNAVAILABLE"});
        };
        let deadline = Instant::now() + Duration::from_secs(30);
        loop {
            match child.try_wait() {
                Ok(Some(status)) if status.success() => break,
                Ok(Some(_)) => return json!({"status":"REJECTED"}),
                Err(_) => {
                    let _ = crate::worker::finish_child(&mut child, Duration::ZERO);
                    return json!({"status":"UNAVAILABLE"});
                }
                Ok(None) if Instant::now() < deadline => {
                    std::thread::sleep(Duration::from_millis(20))
                }
                _ => {
                    let _ = child.kill();
                    let _ = child.wait();
                    return json!({"status":"UNAVAILABLE"});
                }
            }
        }
        if self.child.is_none() {
            return self.start(true, &[4]);
        }
        let result = self.send("STOP");
        if result["status"] == "QUEUED" {
            self.resume_after_stop = true;
            self.begin_stop();
        }
        result
    }
    fn reset_state_for_start(&self, resume: bool) -> u64 {
        let (epoch, active_pair) = {
            let mut state = self.state.lock().unwrap();
            let epoch = state.epoch + 1;
            let next_face_list_seq = state.face_list_seq.wrapping_add(1);
            let next_watch_apps_seq = state.watch_apps_seq.wrapping_add(1);
            let next_watch_storage_seq = state.watch_storage_seq.wrapping_add(1);
            let next_watch_app_prefs_seq = state.watch_app_prefs_seq.wrapping_add(1);
            let next_watch_app_install_seq = state.watch_app_install_seq.wrapping_add(1);
            let next_watch_profiles_seq = state.watch_profiles_seq.wrapping_add(1);
            let next_watch_connectivity_seq = state.watch_connectivity_seq.wrapping_add(1);
            let prev_pair_id = state.pair_id.clone();
            let preserved_settings = if resume && prev_pair_id.is_some() {
                state.watch_settings.clone()
            } else {
                BTreeMap::new()
            };
            *state = State {
                epoch,
                phase: if resume { "CONNECTING" } else { "DISCOVERING" }.into(),
                face_list_seq: next_face_list_seq,
                watch_apps_seq: next_watch_apps_seq,
                watch_storage_seq: next_watch_storage_seq,
                watch_app_prefs_seq: next_watch_app_prefs_seq,
                watch_app_install_seq: next_watch_app_install_seq,
                watch_profiles_seq: next_watch_profiles_seq,
                watch_connectivity_seq: next_watch_connectivity_seq,
                watch_settings: preserved_settings,
                ..State::default()
            };
            if resume {
                state.restore_public_pair(&self.state_dir);
                if state.pair_id.is_none() || state.pair_id != prev_pair_id {
                    state.clear_watch_settings();
                }
            }
            (epoch, state.pair_id.clone())
        };
        if let Some(pair) = active_pair.as_deref() {
            self.wc.activate_pair_and_purge_other_pairs(pair);
        } else {
            self.wc.set_active_pair(None);
        }
        epoch
    }
    fn start(&mut self, resume: bool, strategies: &[u8]) -> Value {
        self.reap();
        if self.child.is_some() {
            return json!({"status":"BUSY"});
        }
        self.active_strategies = if resume || strategies.is_empty() {
            vec![4]
        } else {
            strategies.to_vec()
        };
        if !self.available() {
            return json!({"status":"UNAVAILABLE","reason":"Raw HCI helper, protocol runtime or controller driver is missing"});
        }
        let adapter = match self.adapters.resolve() {
            Ok(adapter) => adapter,
            Err(status) => return json!({"status":status}),
        };
        self.adapters.freeze();
        let epoch = self.reset_state_for_start(resume);
        let result = self
            .java_command()
            .arg(format!("-Dwatch.files={}", self.state_dir.display()))
            .arg(format!(
                "-Dwatch.tmp={}",
                self.state_dir.join("tmp").display()
            ))
            .arg(format!("-Dwatch.hci={}", adapter.index))
            .arg(format!("-Dwatch.adapter={}", adapter.id))
            .args(["-cp"])
            .arg(self.protocol.join("*"))
            .arg(self.host_class())
            .arg(&self.helper)
            .args(host_mode_args(resume, &self.active_strategies))
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .spawn();
        match result {
            Ok(mut child) => {
                self.set_input(child.stdin.take());
                let output = child.stdout.take().expect("piped stdout");
                let state = Arc::clone(&self.state);
                let state_dir = self.state_dir.clone();
                let wc = Arc::clone(&self.wc);
                std::thread::spawn(move || {
                    crate::worker::read_events(output, state, epoch, state_dir, Some(wc))
                });
                self.child = Some(child);
                json!({"status":"QUEUED"})
            }
            Err(error) => {
                let mut state = self.state.lock().unwrap();
                state.phase = "FAILED".into();
                state.error = Some(error.to_string());
                json!({"status":"UNAVAILABLE"})
            }
        }
    }
    fn send(&mut self, line: &str) -> Value {
        let wrote = self
            .input
            .lock()
            .ok()
            .and_then(|mut guard| {
                guard.as_mut().map(|input| {
                    input
                        .write_all(line.as_bytes())
                        .and_then(|()| input.write_all(b"\n"))
                        .and_then(|()| input.flush())
                })
            });
        match wrote {
            Some(Ok(())) => json!({"status":"QUEUED"}),
            _ => {
                if self.child.is_some() {
                    self.state
                        .lock()
                        .unwrap()
                        .fail("Protocol command input is unavailable");
                    self.clear_input();
                }
                json!({"status":"UNAVAILABLE"})
            }
        }
    }
    fn begin_stop(&mut self) {
        self.state.lock().unwrap().begin_stop();
        self.clear_input();
        self.stop_deadline = Some(Instant::now() + Duration::from_secs(5));
    }
    fn maybe_request_initial_about(&mut self) {
        if self.child.is_none() {
            return;
        }
        let epoch = {
            let mut state = self.state.lock().unwrap();
            if !state.ready {
                return;
            }
            let pending = state.pending_initial_about_epoch.take();
            match (pending, state.transport_epoch.as_deref()) {
                (Some(epoch), Some(current)) if epoch == current => epoch,
                _ => return,
            }
        };
        let _ = self.send(&format!("DESKTOP_COMMAND_V1:{epoch}:REQUEST_DEVICE_ABOUT"));
    }
    fn maybe_request_initial_apps(&mut self) {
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
    fn maybe_send_initial_wc_allowlist(&mut self) {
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
    fn push_wc_allowlist_if_connected(&mut self, pair_id: &str) {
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
    fn snapshot(&mut self) -> Value {
        self.reap();
        self.maybe_request_initial_about();
        self.maybe_request_initial_apps();
        self.maybe_send_initial_wc_allowlist();
        let adapters = self.adapters.snapshot(self.child.is_some());
        let available = self.available();
        let protocol_fingerprint = self.protocol_fingerprint();
        let mut state = self.state.lock().unwrap();
        let selected = state.selected.clone();
        state.devices.retain(|d| {
            d.value["id"].as_str() == selected.as_deref()
                || d.seen.elapsed() < Duration::from_secs(20)
        });
        let product = state
            .devices
            .iter()
            .find(|d| d.value["id"].as_str() == selected.as_deref())
            .and_then(|d| {
                let pt = &d.value["productType"];
                (!pt.is_null()).then(|| pt.clone())
            })
            .or_else(|| state.product.as_ref().map(|p| json!(p)));
        let features = json!({
            "health": available,
            "softwareUpdates": available,
            "telemetry": available,
            "watchSettings": available,
            "watchNotifications": available,
            "faceSelection": available,
            "appManagement": available,
            "appStorage": available,
            "appLayout": available,
            "appInstaller": available,
            "watchConnectivity": available,
        });
        let capabilities = json!({
            "platform": if cfg!(target_os="windows") {"windows"} else {"linux"},
            "backend": if cfg!(target_os="windows") {"usb_hci_shared_protocol"} else {"hci_user_channel_shared_protocol"},
            "adapterSelection": true,
            "discovery": available,
            "bluetoothLink": available,
            "fixedL2cap": available,
            "pairing": available,
            "strategies": strategy_capabilities(),
            "features": features,
            "operationalIds": available,
            "ownerConfirmation": true,
            "wifi": false,
            "pairingUnavailableReason": if available {None} else {Some(if cfg!(target_os="windows") {"WINDOWS_RAW_HCI_REQUIRED"} else {"LINUX_BACKEND_NOT_INSTALLED"})},
        });
        let mut snapshot = json!({
            "apiVersion": 1,
            "coreVersion": env!("CARGO_PKG_VERSION"),
            "coreGitRev": env!("WATCH_GIT_REV"),
            "protocolFingerprint": protocol_fingerprint,
            "leLinkSummary": state.le_link_summary,
            "epoch": state.epoch,
            "logPath": self.state_dir.join("protocol.log").to_string_lossy(),
            "phase": state.phase,
            "adapterState": state.adapter,
            "selectedId": state.selected,
            "devices": state.devices.iter().map(|d| d.value.clone()).collect::<Vec<_>>(),
            "pairId": state.pair_id,
            "pairingStrategy": state.pairing_strategy,
            "productType": product,
            "activationConfirmed": state.activated,
            "softwareUpdate": state.update,
            "watchReady": state.ready,
            "operationalEligible": state.verified,
            "pinRequired": state.phase == "PIN_REQUIRED",
            "pairingStreamOpen": self.child.is_some() && !["IDLE","DISCOVERING","CONNECTING","DISCONNECTING","FAILED"].contains(&state.phase.as_str()),
            "pairingStage": state.phase,
            "error": state.error,
            "journal": state.journal.iter().cloned().collect::<Vec<_>>().join("\n"),
            "faceListSeq": state.face_list_seq,
            "watchAppsSeq": state.watch_apps_seq,
            "watchStorageSeq": state.watch_storage_seq,
            "watchAppPrefsSeq": state.watch_app_prefs_seq,
            "watchAppInstallSeq": state.watch_app_install_seq,
            "watchProfilesSeq": state.watch_profiles_seq,
            "watchConnectivitySeq": state.watch_connectivity_seq,
            "operationStatuses": state.operation_statuses.iter().cloned().collect::<Vec<_>>(),
            "capabilities": capabilities,
        });
        let pair_id_for_health = state.pair_id.clone();
        let live_connected = self.child.is_some() && state.ready;
        if let Some(obj) = snapshot.as_object_mut() {
            if let Some(ch) = &state.activation_challenge {
                obj.insert("activationChallengeId".into(), json!(ch.id));
                obj.insert("activationTitle".into(), json!(ch.title));
                obj.insert("activationMessage".into(), json!(ch.message));
                obj.insert("activationFields".into(), json!(ch.fields));
            }
            if state.ready {
                if let Some(about) = &state.about {
                    if let Some(observed_at) = about.get("observedAt") {
                        obj.insert("aboutObservedAt".into(), observed_at.clone());
                    }
                    for key in [
                        "batteryLevel",
                        "isCharging",
                        "chargingObserved",
                        "availableStorageBytes",
                        "numberOfApps",
                        "numberOfSongs",
                        "numberOfPhotos",
                        "purgeableSpaceBytes",
                        "userDeletableSpaceBytes",
                    ] {
                        if let Some(value) = about.get(key) {
                            obj.insert(key.into(), value.clone());
                        }
                    }
                }
                if let Some(serial) = state.serial_number.as_deref().filter(|s| !s.is_empty()) {
                    obj.insert("serialNumber".into(), json!(serial));
                }
                if let Some(bt) = state.bluetooth_address.as_deref().filter(|s| !s.is_empty()) {
                    obj.insert("bluetoothAddress".into(), json!(bt));
                }
                if let Some(wifi) = state.wifi_address.as_deref().filter(|s| !s.is_empty()) {
                    obj.insert("wifiAddress".into(), json!(wifi));
                }
                if let Some(observed_at) = state.sysdiagnose_observed_at {
                    obj.insert("sysdiagnoseObservedAt".into(), json!(observed_at));
                    if let Some(count) = state.sysdiagnose_entry_count {
                        obj.insert("sysdiagnoseEntryCount".into(), json!(count));
                    }
                    obj.insert(
                        "sysdiagnoseArchives".into(),
                        json!(state.sysdiagnose_archives),
                    );
                }
                if let Some(ts) = state.last_lights_observed_ms {
                    obj.insert("lastLightsObservedMs".into(), json!(ts));
                }
                if let Some(played) = state.last_lights_played {
                    obj.insert("lastLightsPlayed".into(), json!(played));
                }
            }
            if state.pair_id.is_some() || state.ready {
                if state.ready && state.verified {
                    obj.insert("faceEpoch".into(), json!(state.transport_epoch));
                    if let Some(list) = &state.face_list
                        && list["pair"].as_str() == state.pair_id.as_deref()
                        && list["epoch"].as_str() == state.transport_epoch.as_deref()
                    {
                        obj.insert("faceList".into(), list.clone());
                    }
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
                        obj.insert(
                            "watchAppsComplete".into(),
                            json!(state.watch_apps_complete),
                        );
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
                state.append_watch_settings_to_snapshot(obj);
            } else {
                obj.insert("watchSettings".into(), json!({}));
            }
        }
        drop(state);
        if let Some(endpoint) = self.wc.endpoint()
            && let Some(obj) = snapshot.as_object_mut()
        {
            obj.insert("watchConnectivityEndpoint".into(), json!(endpoint));
        }
        if let Some(pair_id) = pair_id_for_health.as_deref().filter(|p| token(p)) {
            let binding_count = self.wc.binding_count(pair_id);
            if let Some(obj) = snapshot.as_object_mut() {
                obj.entry("watchConnectivityPair".to_owned())
                    .or_insert_with(|| json!(pair_id));
                obj.insert("watchConnectivityBindingCount".into(), json!(binding_count));
                obj.insert("watchConnectivityPendingApprovalCount".into(), json!(0));
            }
        }
        if let Some(mut health) =
            self.health
                .read(&self.state_dir, pair_id_for_health.as_deref(), true)
        {
            if let Some(hobj) = health.as_object_mut() {
                hobj.insert("live".into(), json!(live_connected));
                if !live_connected {
                    hobj.insert("liveHeartRateActive".into(), json!(false));
                    hobj.insert("liveHeartRateBpm".into(), Value::Null);
                    hobj.insert("liveHeartRateTimestampMs".into(), Value::Null);
                    hobj.insert("liveHeartRateReceivedAtMs".into(), Value::Null);
                    hobj.insert("liveHeartRateSpeculative".into(), Value::Bool(false));
                    hobj.insert("watchWorkoutTriggerStatus".into(), json!("IDLE"));
                }
            }
            if let Some(obj) = snapshot.as_object_mut() {
                obj.insert("health".into(), health);
            }
        }
        snapshot
            .as_object_mut()
            .unwrap()
            .extend(adapters.as_object().unwrap().clone());
        snapshot
    }
    pub fn command(&mut self, request: Value) -> Value {
        self.reap();
        match request["method"].as_str() {
            Some("snapshot") => self.snapshot(),
            Some("scan" | "pair") => match parse_strategy_request(&request) {
                Ok(strategies) => self.start(false, &strategies),
                Err(status) => json!({"status": status}),
            },
            Some("resume") => self.start(true, &[4]),
            Some("confirmSetup") => self.confirm_setup(),
            Some(
                method @ ("querySoftwareUpdate"
                | "checkSoftwareUpdate"
                | "downloadSoftwareUpdate"
                | "installSoftwareUpdate"
                | "acceptSoftwareUpdateTerms"),
            ) => {
                let state = self.state.lock().unwrap();
                let Some(epoch) = state.transport_epoch.as_deref() else {
                    return json!({"status":"UNAVAILABLE"});
                };
                if !state.ready
                    || state.pair_id.as_deref() != request["pairId"].as_str()
                    || Some(epoch) != request["epoch"].as_str()
                {
                    return json!({"status":"UNAVAILABLE"});
                }
                let command = match method {
                    "querySoftwareUpdate" => "UPDATE_QUERY".to_owned(),
                    "checkSoftwareUpdate" => "UPDATE_SCAN".to_owned(),
                    _ => {
                        let Some(build) = request["build"].as_str().filter(|s| {
                            !s.is_empty()
                                && s.len() <= 32
                                && s.bytes().all(|b| b.is_ascii_alphanumeric())
                        }) else {
                            return json!({"status":"REJECTED"});
                        };
                        let Some(update) = state.update.as_ref() else {
                            return json!({"status":"REJECTED"});
                        };
                        if update.target_build.as_deref() != Some(build) {
                            return json!({"status":"REJECTED"});
                        }
                        if method == "acceptSoftwareUpdateTerms"
                            && (update.phase != watch_core::update::Phase::Available
                                || update.terms_accepted
                                || !update.terms_available)
                        {
                            return json!({"status":"REJECTED"});
                        }
                        format!(
                            "{}:{build}",
                            match method {
                                "downloadSoftwareUpdate" => "UPDATE_DOWNLOAD",
                                "acceptSoftwareUpdateTerms" => "UPDATE_TERMS",
                                _ => "UPDATE_INSTALL",
                            }
                        )
                    }
                };
                let envelope = format!("WATCH_UPDATE_COMMAND_V1:{epoch}:{command}");
                drop(state);
                self.send(&envelope)
            }
            Some("readSoftwareUpdateTerms") => {
                let Some(build) = request["build"]
                    .as_str()
                    .filter(|s| is_valid_update_build(s))
                else {
                    return json!({"status":"REJECTED"});
                };
                let Some(req_pair) = request["pairId"].as_str().filter(|s| token(s)) else {
                    return json!({"status":"REJECTED"});
                };
                let Some(req_epoch) = request["epoch"].as_str().filter(|s| token(s)) else {
                    return json!({"status":"REJECTED"});
                };
                {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref() else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if !state.ready {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    if state.pair_id.as_deref() != Some(req_pair) || epoch != req_epoch {
                        return json!({"status":"REJECTED"});
                    }
                    let Some(update) = state.update.as_ref() else {
                        return json!({"status":"REJECTED"});
                    };
                    if update.target_build.as_deref() != Some(build) || !update.terms_available {
                        return json!({"status":"REJECTED"});
                    }
                }
                read_software_update_terms_file(&self.state_dir, build)
            }
            Some(
                method @ ("rebootWatch"
                | "listWatchSysdiagnose"
                | "collectWatchSysdiagnose"),
            ) => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    if self.child.is_none() || !state.ready {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if let Some(raw_pair) = request.get("pairId").filter(|v| !v.is_null()) {
                        let Some(pair) = raw_pair.as_str() else {
                            return json!({"status":"REJECTED"});
                        };
                        if state.pair_id.as_deref() != Some(pair) {
                            return json!({"status":"REJECTED"});
                        }
                    }
                    if let Some(raw_epoch) = request.get("epoch").filter(|v| !v.is_null()) {
                        let Some(expected_epoch) = raw_epoch.as_str() else {
                            return json!({"status":"REJECTED"});
                        };
                        if expected_epoch != epoch {
                            return json!({"status":"REJECTED"});
                        }
                    }
                    epoch.to_owned()
                };
                let wire_cmd = match method {
                    "rebootWatch" => "REBOOT_WATCH",
                    "listWatchSysdiagnose" => "REQUEST_DIAGNOSTIC_ARCHIVES",
                    "collectWatchSysdiagnose" => "COLLECT_WATCH_DIAGNOSTIC",
                    _ => unreachable!(),
                };
                let request_id = generate_uuid_v4();
                let line = format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:{wire_cmd}");
                let result = self.send(&line);
                if result["status"] == "QUEUED" {
                    json!({"status":"QUEUED","requestId":request_id})
                } else {
                    result
                }
            }
            Some("refreshAdapters") => {
                if self.child.is_some() {
                    return json!({"status":"BUSY"});
                }
                self.adapters.refresh(true, false);
                json!({"status":"QUEUED"})
            }
            Some("selectAdapter") => {
                if self.child.is_some() {
                    return json!({"status":"BUSY"});
                }
                let Some(id) = request["id"].as_str() else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                match self.adapters.select(id) {
                    Ok(()) => json!({"status":"APPLIED"}),
                    Err(status) => json!({"status":status}),
                }
            }
            Some("connect") => {
                let Some(id) = request["id"].as_str().filter(|id| token(id)) else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                {
                    let mut state = self.state.lock().unwrap();
                    if state.phase != "DISCOVERING"
                        || !state.devices.iter().any(|d| {
                            d.value["id"] == id && d.seen.elapsed() < Duration::from_secs(20)
                        })
                    {
                        return json!({"status":"UNKNOWN_DEVICE"});
                    }
                    state.selected = Some(id.into());
                    state.phase = "CONNECTING".into();
                }
                self.send(&format!("SELECT_DISCOVERED_WATCH_V1:{id}"))
            }
            Some("submitPin") => {
                let Some(pin) = request["pin"]
                    .as_str()
                    .filter(|p| p.len() == 6 && p.bytes().all(|b| b.is_ascii_digit()))
                else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                if self.state.lock().unwrap().phase != "PIN_REQUIRED" {
                    return json!({"status":"NO_PIN_CHALLENGE"});
                }
                let result = self.send(&format!("PIN:{pin}"));
                if result["status"] == "QUEUED" {
                    self.state.lock().unwrap().phase = "PIN_AUTHENTICATION".into();
                }
                result
            }
            Some("refreshWatchState") => {
                let state = self.state.lock().unwrap();
                let Some(epoch) = state.transport_epoch.as_deref() else {
                    return json!({"status":"UNAVAILABLE"});
                };
                if !state.ready {
                    return json!({"status":"UNAVAILABLE"});
                }
                let envelope = format!("DESKTOP_COMMAND_V1:{epoch}:REQUEST_DEVICE_ABOUT");
                drop(state);
                self.send(&envelope)
            }
            Some("pingWatch") => {
                let state = self.state.lock().unwrap();
                let Some(epoch) = state.transport_epoch.as_deref() else {
                    return json!({"status":"UNAVAILABLE"});
                };
                if !state.ready {
                    return json!({"status":"UNAVAILABLE"});
                }
                let envelope = format!("DESKTOP_COMMAND_V1:{epoch}:PING_WATCH");
                drop(state);
                self.send(&envelope)
            }
            Some("setWatchSetting") => {
                let Some(spec) = request["setting"].as_str().and_then(find_spec) else {
                    return json!({"status":"REJECTED"});
                };
                let Some(validated) = spec.validate_json(&request["value"]) else {
                    return json!({"status":"REJECTED"});
                };
                let now_ms = unix_now_ms();
                let (envelope, response_value) = {
                    let mut state = self.state.lock().unwrap();
                    if state.pair_id.is_none() && !state.ready {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    state.record_phone_watch_setting(spec, validated.clone(), now_ms);
                    let wire_value = validated.format_wire();
                    let response_value = validated.to_json();
                    let envelope = if state.ready && self.has_input() {
                        state.transport_epoch.as_deref().map(|epoch| {
                            format!(
                                "DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:{}:{wire_value}",
                                spec.name
                            )
                        })
                    } else {
                        None
                    };
                    (envelope, response_value)
                };
                let watch_queued = if let Some(line) = envelope {
                    self.send(&line)["status"] == "QUEUED"
                } else {
                    false
                };
                json!({
                    "status": if watch_queued { "QUEUED" } else { "STORED" },
                    "stored": true,
                    "watchQueued": watch_queued,
                    "setting": spec.name,
                    "value": response_value,
                })
            }
            Some("activationResponse") => {
                let envelope = {
                    let state = self.state.lock().unwrap();
                    let Some(ch) = state.activation_challenge.as_ref() else {
                        return json!({"status":"REJECTED"});
                    };
                    if request["challengeId"].as_i64() != Some(i64::from(ch.id)) {
                        return json!({"status":"REJECTED"});
                    }
                    match request["action"].as_str() {
                        Some("cancel") => format!("ACTIVATION-CANCEL-V1:{}", ch.id),
                        Some("retry") => format!("ACTIVATION-RETRY-V1:{}", ch.id),
                        Some("submit") => {
                            let Some(credentials) = request["credentials"].as_object() else {
                                return json!({"status":"REJECTED"});
                            };
                            if ch.fields.is_empty() {
                                return json!({"status":"REJECTED"});
                            }
                            let mut line = format!("ACTIVATION-CREDENTIALS-V1:{}", ch.id);
                            for field in &ch.fields {
                                let Some(val) = credentials
                                    .get(field)
                                    .and_then(Value::as_str)
                                    .filter(|v| !v.is_empty() && v.len() <= 4096)
                                else {
                                    return json!({"status":"REJECTED"});
                                };
                                line.push(':');
                                line.push_str(field);
                                line.push('=');
                                line.push_str(&crate::b64::encode(val.as_bytes()));
                            }
                            line
                        }
                        _ => return json!({"status":"REJECTED"}),
                    }
                };
                let result = self.send(&envelope);
                if result["status"] == "QUEUED" {
                    let mut state = self.state.lock().unwrap();
                    state.activation_challenge = None;
                    state.phase = "ACTIVATING".into();
                }
                result
            }
            Some("retryActivation") => {
                let state = self.state.lock().unwrap();
                if state.pair_id.is_none()
                    || state.activated
                    || !["ACTIVATING", "ACTIVATION_REJECTED"].contains(&state.phase.as_str())
                {
                    return json!({"status":"NO_PENDING_ACTIVATION"});
                }
                drop(state);
                self.send("RETRY_ACTIVATION")
            }
            Some(method @ ("sendBulletin" | "removeBulletin")) => {
                // Local bulletin relay: payload is an already-encoded
                // BulletinDistributorCodec request; the JVM decodes and
                // validates it. QUEUED is a local queue receipt only.
                let Some(payload) = request_payload(&request).filter(|p| bulletin_payload(p))
                else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                if self.child.is_none() || !self.state.lock().unwrap().ready {
                    return json!({"status":"WATCH_NOT_READY"});
                }
                let prefix = if method == "sendBulletin" {
                    "SEND_BULLETIN"
                } else {
                    "REMOVE_BULLETIN"
                };
                self.send(&format!("{prefix}:{payload}"))
            }
            Some("sendSectionInfo") => {
                let Some(payload) = request_payload(&request).filter(|p| {
                    validated_base64_payload(
                        p,
                        SET_SECTION_INFO_MAX_B64,
                        SET_SECTION_INFO_MAX_BYTES,
                    )
                }) else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                if self.child.is_none() || !self.state.lock().unwrap().ready {
                    return json!({"status":"WATCH_NOT_READY"});
                }
                self.send(&format!("SEND_SECTION_INFO:{payload}"))
            }
            Some("sendBulletinSettings") => {
                let Some(proto_type) = request["type"]
                    .as_u64()
                    .and_then(|n| u16::try_from(n).ok())
                    .filter(|t| (19..=23).contains(t))
                else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                let Some(payload) = request_payload(&request).filter(|p| {
                    validated_base64_payload(
                        p,
                        BULLETIN_SETTINGS_MAX_B64,
                        BULLETIN_SETTINGS_MAX_BYTES,
                    )
                }) else {
                    return json!({"status":"INVALID_REQUEST"});
                };
                if self.child.is_none() || !self.state.lock().unwrap().ready {
                    return json!({"status":"WATCH_NOT_READY"});
                }
                self.send(&format!("SEND_BULLETIN_SETTINGS:{proto_type}:{payload}"))
            }
            Some("getWatchApps") => {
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
            Some("refreshWatchApps") => {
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
            Some("uninstallWatchApp") => {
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
                    let Some(bundle_id) =
                        request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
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
            Some("installSystemWatchApp") => {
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
                    let Some(bundle_id) =
                        request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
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
            Some("getWatchStorage") => {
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
            Some("refreshWatchStorage") => {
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
            Some("purgeWatchStorageCache") => {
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
                    let Some(bundle_id) =
                        request["bundleId"].as_str().filter(|b| valid_bundle_id(b))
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
            Some("getWatchAppPreferences") => {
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
            Some("updateWatchAppPreferences") => {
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
            Some("beginWatchAppUpload") => {
                let (pair_id, epoch) = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    (pair.to_owned(), epoch.to_owned())
                };
                let Some(total_bytes) = request["totalBytes"]
                    .as_u64()
                    .filter(|&n| (1..=MAX_WATCH_APP_BYTES).contains(&n))
                else {
                    return json!({"status":"REJECTED","errorCode":"INVALID_SIZE","detail":"totalBytes must be 1..=128 MiB"});
                };
                let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s))
                else {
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
            Some("appendWatchAppUpload") => {
                let (pair_id, epoch) = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    (pair.to_owned(), epoch.to_owned())
                };
                let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s))
                else {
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
            Some("finishWatchAppUpload") => {
                let (pair_id, epoch) = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    (pair.to_owned(), epoch.to_owned())
                };
                let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s))
                else {
                    return json!({"status":"REJECTED","errorCode":"INVALID_UPLOAD_ID"});
                };
                let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s))
                else {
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
            Some("cancelWatchAppUpload") => {
                let Some(upload_id) = request["uploadId"].as_str().filter(|s| lowercase_token(s))
                else {
                    return json!({"status":"REJECTED"});
                };
                self.app_install_staging
                    .cancel_upload(&self.state_dir, upload_id);
                json!({"status":"CANCELLED","uploadId":upload_id})
            }
            Some("installWatchAppFromPath") => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    epoch.to_owned()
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
            Some("cancelWatchAppInstall") => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    epoch.to_owned()
                };
                let request_id = generate_uuid_v4();
                let line =
                    format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:CANCEL_WATCH_APP_INSTALL");
                let result = self.send(&line);
                if result["status"] == "QUEUED" {
                    json!({"status":"QUEUED","requestId":request_id})
                } else {
                    result
                }
            }
            Some("getWatchAppInstallState") => {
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
            Some("getWatchProfiles") => {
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
            Some("refreshWatchProfiles") => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    epoch.to_owned()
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
            Some("installWatchProfile") => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    epoch.to_owned()
                };
                let Some(sha256) = request["sha256"].as_str().filter(|s| valid_sha256_hex(s))
                else {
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
            Some("removeWatchProfile") => {
                let epoch = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    let Some(pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none()
                        || !state.ready
                        || !state.verified
                        || request["pairId"].as_str() != Some(pair)
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    epoch.to_owned()
                };
                let Some(profile_uuid) = request["profileUuid"]
                    .as_str()
                    .filter(|u| valid_profile_uuid(u))
                else {
                    return json!({"status":"REJECTED","errorCode":"INVALID_PROFILE_UUID"});
                };
                let request_id = generate_uuid_v4();
                let line = format!(
                    "DESKTOP_COMMAND_V1:{epoch}:{request_id}:REMOVE_WATCH_PROFILE:{profile_uuid}"
                );
                let result = self.send(&line);
                if result["status"] == "QUEUED" {
                    json!({"status":"QUEUED","requestId":request_id})
                } else {
                    result
                }
            }
            Some("getWatchConnectivityState") => {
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
            Some("approveWatchConnectivityPlugin") => {
                let pair = {
                    let state = self.state.lock().unwrap();
                    let Some(actual_pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if let Some(req_pair) = request.get("pairId").and_then(Value::as_str)
                        && req_pair != actual_pair
                    {
                        return json!({"status":"REJECTED"});
                    }
                    actual_pair.to_owned()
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
                let (record, client_token) =
                    match self.wc.approve(&pair, &plugin_name, bundle_id) {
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
            Some("revokeWatchConnectivityPlugin") => {
                let pair = {
                    let state = self.state.lock().unwrap();
                    let Some(actual_pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if let Some(req_pair) = request.get("pairId").and_then(Value::as_str)
                        && req_pair != actual_pair
                    {
                        return json!({"status":"REJECTED"});
                    }
                    actual_pair.to_owned()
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
            Some("rotateWatchConnectivityToken") => {
                let pair = {
                    let state = self.state.lock().unwrap();
                    let Some(actual_pair) = state.pair_id.as_deref().filter(|p| token(p)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if let Some(req_pair) = request.get("pairId").and_then(Value::as_str)
                        && req_pair != actual_pair
                    {
                        return json!({"status":"REJECTED"});
                    }
                    actual_pair.to_owned()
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
            Some("refreshFaceCollection" | "setActiveFace" | "addNativeFace") => {
                let request_id = generate_uuid_v4();
                let adding = request["method"] == "addNativeFace";
                let (epoch, command) = {
                    let state = self.state.lock().unwrap();
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    if self.child.is_none() || !state.ready || !state.verified
                        || state.pair_id.is_none() || state.pair_id.as_deref() != request["pairId"].as_str()
                        || request["epoch"].as_str() != Some(epoch)
                    {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    let command = if request["method"] == "refreshFaceCollection" {
                        "REQUEST_FACE_COLLECTION".to_owned()
                    } else if adding {
                        if !state.face_list.as_ref().is_some_and(|f| f["complete"] == true
                            && f["pair"] == request["pairId"] && f["epoch"] == epoch
                            && f["order"].as_array().is_some_and(|o| !o.is_empty())) {
                            return json!({"status":"REJECTED"});
                        }
                        let Some(payload) = request["archive"].as_str().filter(|s| s.len() <= 174764) else {
                            return json!({"status":"REJECTED"});
                        };
                        if !crate::b64::decode(payload).is_some_and(|bytes|
                            bytes.len() <= 128 * 1024 && bytes.starts_with(b"PK\x03\x04")
                            && crate::b64::encode(&bytes) == payload) {
                            return json!({"status":"REJECTED"});
                        }
                        format!("NATIVE_FACE_ADD:{request_id}:{payload}")
                    } else {
                        let Some(id) = request["faceId"].as_str().filter(|s| token(s)) else {
                            return json!({"status":"REJECTED"});
                        };
                        if !state.face_list.as_ref().is_some_and(|f| f["complete"] == true
                            && f["pair"] == request["pairId"] && f["epoch"] == epoch
                            && f["order"].as_array().is_some_and(|o| o.iter().any(|i| i == id))
                            && f["rows"].as_array().is_some_and(|o| o.iter().any(|i| i["id"] == id))) {
                            return json!({"status":"REJECTED"});
                        }
                        format!("NATIVE_FACE_SELECT:{id}")
                    };
                    (epoch.to_owned(), command)
                };
                let mut receipt = self.send(&format!("DESKTOP_COMMAND_V1:{epoch}:{request_id}:{command}"));
                if receipt["status"] == "QUEUED" {
                    if adding {
                        receipt["faceId"] = json!(request_id);
                    }
                    receipt["requestId"] = json!(request_id);
                }
                receipt
            }
            Some("sendNotification") => {
                let Ok(section_id) =
                    optional_notification_text(request.get("sectionId"), DEFAULT_TEST_SECTION_ID, 256, 256, false)
                else {
                    return json!({"status":"REJECTED"});
                };
                if !section_id
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
                {
                    return json!({"status":"REJECTED"});
                }
                let Ok(section_name) = optional_notification_text(
                    request.get("sectionDisplayName"),
                    DEFAULT_TEST_SECTION_NAME,
                    256,
                    512,
                    false,
                ) else {
                    return json!({"status":"REJECTED"});
                };
                let Ok(title) =
                    optional_notification_text(request.get("title"), DEFAULT_TEST_TITLE, 512, 1024, false)
                else {
                    return json!({"status":"REJECTED"});
                };
                let Ok(message) =
                    optional_notification_text(request.get("message"), DEFAULT_TEST_MESSAGE, 2048, 4096, true)
                else {
                    return json!({"status":"REJECTED"});
                };
                let epoch = {
                    let state = self.state.lock().unwrap();
                    if self.child.is_none() || !state.ready {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    epoch.to_owned()
                };
                let request_id = generate_uuid_v4();
                let line = format!(
                    "DESKTOP_COMMAND_V1:{epoch}:{request_id}:SEND_TEST_BULLETIN:{}:{}:{}:{}",
                    crate::b64::encode(section_id.as_bytes()),
                    crate::b64::encode(section_name.as_bytes()),
                    crate::b64::encode(title.as_bytes()),
                    crate::b64::encode(message.as_bytes()),
                );
                let result = self.send(&line);
                if result["status"] == "QUEUED" {
                    json!({"status":"QUEUED","requestId":request_id})
                } else {
                    result
                }
            }
            Some("bulletinStatus") => {
                let state = self.state.lock().unwrap();
                let mut res = json!({
                    "status":"OK",
                    "phase":state.phase,
                    "watchReady":self.child.is_some() && state.ready,
                    "lastLightsObservedMs":state.last_lights_observed_ms.unwrap_or(0),
                    "diagnostics":state.notification_diagnostics,
                    "recentActions":state.recent_bulletin_actions.iter().cloned().collect::<Vec<_>>(),
                    "recentSettings":state.recent_bulletin_settings.iter().cloned().collect::<Vec<_>>(),
                });
                if let Some(played) = state.last_lights_played {
                    res["lastLightsPlayed"] = json!(played);
                }
                res
            }
            Some("notificationDiagnostics") => {
                let state = self.state.lock().unwrap();
                let mut res = json!({
                    "status":"OK",
                    "entries":state.notification_diagnostics,
                    "lastLightsObservedMs":state.last_lights_observed_ms.unwrap_or(0),
                });
                if let Some(played) = state.last_lights_played {
                    res["lastLightsPlayed"] = json!(played);
                }
                res
            }
            Some("healthStatus") => {
                let (phase, ready, pair_id) = {
                    let state = self.state.lock().unwrap();
                    (state.phase.clone(), state.ready, state.pair_id.clone())
                };
                let health = self
                    .health
                    .read(&self.state_dir, pair_id.as_deref(), false)
                    .unwrap_or(Value::Null);
                json!({"status":"OK","phase":phase,
                    "watchReady":self.child.is_some() && ready,
                    "health":health})
            }
            Some(
                method @ ("pullHealth"
                | "backfillHealthHistory"
                | "startLiveHeartRate"
                | "stopLiveHeartRate"
                | "triggerHeartRateMeasurement"),
            ) => {
                if self.child.is_none() || !self.state.lock().unwrap().ready {
                    return json!({"status":"WATCH_NOT_READY"});
                }
                let (wire_cmd, ok_status) = match method {
                    "pullHealth" => ("PULL_HEALTH", "QUEUED"),
                    "backfillHealthHistory" => ("BACKFILL_HEALTH_HISTORY", "QUEUED"),
                    "startLiveHeartRate" => ("START_LIVE_HEART_RATE", "STARTED"),
                    "stopLiveHeartRate" => ("STOP_LIVE_HEART_RATE", "STOPPED"),
                    "triggerHeartRateMeasurement" => ("TRIGGER_HEART_RATE_MEASUREMENT", "SENT"),
                    _ => unreachable!(),
                };
                let result = self.send(wire_cmd);
                if result["status"] == "QUEUED" {
                    json!({"status": ok_status})
                } else {
                    result
                }
            }
            Some("unpairWatch") => {
                if self.child.is_some() {
                    return json!({"status":"BUSY"});
                }
                let mut state = self.state.lock().unwrap();
                let expected = request["pairId"].as_str();
                if let (Some(actual), Some(exp)) = (state.pair_id.as_deref(), expected)
                    && !exp.is_empty()
                    && actual != exp
                {
                    return json!({"status":"REJECTED"});
                }
                let identity_dir = self.state_dir.join("identity");
                for name in [
                    "pair-public.json",
                    "pairing.sealed",
                    "bond.sealed",
                    "owner-confirmed.sealed",
                ] {
                    let path = identity_dir.join(name);
                    if let Ok(meta) = std::fs::symlink_metadata(&path)
                        && meta.is_file()
                    {
                        let _ = std::fs::remove_file(&path);
                    }
                }
                let apps_dir = self.state_dir.join("apps");
                if let Ok(dir_meta) = std::fs::symlink_metadata(&apps_dir)
                    && !dir_meta.file_type().is_symlink()
                    && dir_meta.is_dir()
                {
                    let catalog_path = apps_dir.join("catalog.json");
                    if let Ok(meta) = std::fs::symlink_metadata(&catalog_path)
                        && !meta.file_type().is_symlink()
                        && meta.is_file()
                    {
                        let _ = std::fs::remove_file(&catalog_path);
                    }
                    let prefs_path = apps_dir.join("prefs.json");
                    if let Ok(meta) = std::fs::symlink_metadata(&prefs_path)
                        && !meta.file_type().is_symlink()
                        && meta.is_file()
                    {
                        let _ = std::fs::remove_file(&prefs_path);
                    }
                }
                secure_remove_app_prefs_mirror(&self.state_dir.join("app-prefs-mirror"));
                self.app_install_staging.clear_all(&self.state_dir);
                let storage_path = self.state_dir.join("storage/usage.json");
                if let Ok(meta) = std::fs::symlink_metadata(&storage_path)
                    && meta.is_file()
                {
                    let _ = std::fs::remove_file(&storage_path);
                }
                let unpaired_id = state.pair_id.take();
                state.pairing_strategy = None;
                state.product = None;
                state.activated = false;
                state.verified = false;
                state.ready = false;
                state.phase = "IDLE".into();
                state.update = None;
                state.about = None;
                state.clear_device_properties();
                state.clear_sysdiagnose_inventory();
                state.clear_watch_settings();
                state.clear_notification_state();
                state.clear_face_list();
                state.clear_watch_apps();
                state.clear_watch_storage();
                state.clear_watch_app_prefs();
                state.clear_watch_app_install();
                state.clear_watch_profiles();
                state.clear_watch_connectivity();
                state.activation_challenge = None;
                state.transport_epoch = None;
                state.pending_initial_about_epoch = None;
                state.pending_initial_apps_epoch = None;
                state.pending_initial_wc_allowlist_epoch = None;
                drop(state);
                self.wc.revoke_pair_and_purge(unpaired_id.as_deref());
                json!({"status":"APPLIED"})
            }
            Some("stop") => {
                self.resume_after_stop = false;
                if self.child.is_none() {
                    return json!({"status":"IDLE"});
                }
                let result = self.send("STOP");
                self.begin_stop();
                result
            }
            _ => json!({"status":"UNSUPPORTED_OPERATION"}),
        }
    }
}
fn parse_strategy_request(request: &Value) -> Result<Vec<u8>, &'static str> {
    let include_legacy = match request.get("includeLegacy") {
        None | Some(Value::Null) => None,
        Some(Value::Bool(flag)) => Some(*flag),
        Some(_) => return Err("REJECTED"),
    };
    match request.get("strategies") {
        None | Some(Value::Null) => {
            if include_legacy == Some(true) {
                Ok(vec![4, 3, 2, 1])
            } else {
                Ok(vec![4])
            }
        }
        Some(value) => parse_strategies(value),
    }
}

fn parse_strategies(value: &Value) -> Result<Vec<u8>, &'static str> {
    match value {
        Value::Null => Ok(vec![4]),
        Value::Array(items) if !items.is_empty() && items.len() <= 4 => {
            let mut strategies = Vec::with_capacity(items.len());
            for item in items {
                let Some(strategy) = item
                    .as_u64()
                    .and_then(|n| u8::try_from(n).ok())
                    .filter(|&n| (1..=4).contains(&n))
                else {
                    return Err("REJECTED");
                };
                if strategies.contains(&strategy) {
                    return Err("REJECTED");
                }
                strategies.push(strategy);
            }
            Ok(strategies)
        }
        _ => Err("REJECTED"),
    }
}

fn host_mode_args(resume: bool, strategies: &[u8]) -> Vec<String> {
    if resume {
        return vec!["resume".into()];
    }
    if strategies.is_empty() || strategies == [4] {
        return vec!["pair".into()];
    }
    let csv = strategies
        .iter()
        .map(u8::to_string)
        .collect::<Vec<_>>()
        .join(",");
    vec!["pair".into(), format!("--strategies={csv}")]
}

fn strategy_capabilities() -> Value {
    json!([
        {"id": 4, "slug": "network_relay", "watchOsRange": "watchOS 9+", "experimental": false, "defaultEnabled": true, "maturity": "production", "watchOs": "watchOS 9+"},
        {"id": 3, "slug": "direct_ipsec_legacy", "watchOsRange": "watchOS 6-10", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 6-10"},
        {"id": 2, "slug": "sequential_legacy", "watchOsRange": "watchOS 3-5", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 3-5"},
        {"id": 1, "slug": "simultaneous_legacy", "watchOsRange": "watchOS 1-3", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 1-3"}
    ])
}

/// Mirrors OperationalCommandPolicy: one stdin line of standard base64.
fn bulletin_payload(payload: &str) -> bool {
    let body = payload.trim_end_matches('=');
    !body.is_empty()
        && payload.len() <= 179_000
        && payload.len() - body.len() <= 2
        && body
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'+' || b == b'/')
}

fn request_payload(request: &Value) -> Option<&str> {
    match (request.get("payloadBase64"), request.get("payload")) {
        (Some(v), None) | (None, Some(v)) => v.as_str(),
        (Some(a), Some(b)) => {
            let a = a.as_str()?;
            let b = b.as_str()?;
            (a == b).then_some(a)
        }
        (None, None) => None,
    }
}

fn validated_base64_payload(payload: &str, max_b64_len: usize, max_decoded_bytes: usize) -> bool {
    if payload.is_empty() || payload.len() > max_b64_len {
        return false;
    }
    let Some(mut decoded) = crate::b64::decode(payload) else {
        return false;
    };
    let valid = !decoded.is_empty() && decoded.len() <= max_decoded_bytes;
    decoded.fill(0);
    valid
}

fn optional_notification_text(
    raw: Option<&Value>,
    default_value: &str,
    max_chars: usize,
    max_bytes: usize,
    allow_newlines: bool,
) -> Result<String, ()> {
    match raw {
        None | Some(Value::Null) => Ok(default_value.to_owned()),
        Some(Value::String(s)) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                return Ok(default_value.to_owned());
            }
            if trimmed.len() > max_bytes || trimmed.chars().count() > max_chars {
                return Err(());
            }
            if trimmed
                .chars()
                .any(|c| c == '\0' || (c.is_control() && !(allow_newlines && c == '\n')))
            {
                return Err(());
            }
            Ok(trimmed.to_owned())
        }
        Some(_) => Err(()),
    }
}
fn is_valid_update_build(build: &str) -> bool {
    let bytes = build.as_bytes();
    let mut idx = 0;
    let digits1_start = idx;
    while idx < bytes.len() && bytes[idx].is_ascii_digit() {
        idx += 1;
    }
    if !(1..=3).contains(&(idx - digits1_start)) {
        return false;
    }
    if idx >= bytes.len() || !bytes[idx].is_ascii_alphabetic() {
        return false;
    }
    idx += 1;
    let digits2_start = idx;
    while idx < bytes.len() && bytes[idx].is_ascii_digit() {
        idx += 1;
    }
    if !(1..=6).contains(&(idx - digits2_start)) {
        return false;
    }
    if idx == bytes.len() {
        return true;
    }
    idx + 1 == bytes.len() && bytes[idx].is_ascii_lowercase()
}

fn read_watch_apps_catalog_file(state_dir: &std::path::Path, expected_pair: &str) -> Option<Value> {
    use std::io::Read;
    if !token(expected_pair) {
        return None;
    }
    let apps_dir = state_dir.join("apps");
    let dir_meta = std::fs::symlink_metadata(&apps_dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let path = apps_dir.join("catalog.json");
    let meta = std::fs::symlink_metadata(&path).ok()?;
    let ft = meta.file_type();
    if ft.is_symlink()
        || !ft.is_file()
        || meta.len() == 0
        || meta.len() > WATCH_APPS_MAX_JSON_BYTES as u64
    {
        return None;
    }
    let mut opts = std::fs::OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = match opts.open(&path) {
        Ok(file) => file,
        #[cfg(target_os = "linux")]
        Err(err) if err.raw_os_error() == Some(libc::ELOOP) => return None,
        Err(_) => return None,
    };
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return None;
    }
    let cap = usize::try_from(meta.len()).unwrap_or(0);
    let mut bytes = Vec::with_capacity(cap);
    file.take((WATCH_APPS_MAX_JSON_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    if bytes.is_empty() || bytes.len() > WATCH_APPS_MAX_JSON_BYTES {
        return None;
    }
    let text = String::from_utf8(bytes).ok()?;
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

fn read_watch_storage_usage_file(
    state_dir: &std::path::Path,
    expected_pair: &str,
) -> Option<Value> {
    use std::io::Read;
    if !token(expected_pair) {
        return None;
    }
    let storage_dir = state_dir.join("storage");
    let dir_meta = std::fs::symlink_metadata(&storage_dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let path = storage_dir.join("usage.json");
    let meta = std::fs::symlink_metadata(&path).ok()?;
    let ft = meta.file_type();
    if ft.is_symlink()
        || !ft.is_file()
        || meta.len() == 0
        || meta.len() > WATCH_STORAGE_MAX_JSON_BYTES as u64
    {
        return None;
    }
    let mut opts = std::fs::OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = match opts.open(&path) {
        Ok(file) => file,
        #[cfg(target_os = "linux")]
        Err(err) if err.raw_os_error() == Some(libc::ELOOP) => return None,
        Err(_) => return None,
    };
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return None;
    }
    let cap = usize::try_from(meta.len()).unwrap_or(0);
    let mut bytes = Vec::with_capacity(cap);
    file.take((WATCH_STORAGE_MAX_JSON_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    if bytes.is_empty() || bytes.len() > WATCH_STORAGE_MAX_JSON_BYTES {
        return None;
    }
    let text = String::from_utf8(bytes).ok()?;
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

fn only_allowed_keys(map: &serde_json::Map<String, Value>, allowed: &[&str]) -> bool {
    map.keys().all(|k| allowed.contains(&k.as_str()))
}

fn validate_watch_app_pref_delta(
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
                &["kind", "bundleId", "resetToDefault", "allow", "autoLaunchBehavior"],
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

fn read_watch_app_prefs_file(state_dir: &std::path::Path, expected_pair: &str) -> Option<Value> {
    use std::io::Read;
    if !token(expected_pair) {
        return None;
    }
    let apps_dir = state_dir.join("apps");
    let dir_meta = std::fs::symlink_metadata(&apps_dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let path = apps_dir.join("prefs.json");
    let meta = std::fs::symlink_metadata(&path).ok()?;
    let ft = meta.file_type();
    if ft.is_symlink()
        || !ft.is_file()
        || meta.len() == 0
        || meta.len() > WATCH_APP_PREFS_MAX_JSON_BYTES as u64
    {
        return None;
    }
    let mut opts = std::fs::OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = match opts.open(&path) {
        Ok(file) => file,
        #[cfg(target_os = "linux")]
        Err(err) if err.raw_os_error() == Some(libc::ELOOP) => return None,
        Err(_) => return None,
    };
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return None;
    }
    let cap = usize::try_from(meta.len()).unwrap_or(0);
    let mut bytes = Vec::with_capacity(cap);
    file.take((WATCH_APP_PREFS_MAX_JSON_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    if bytes.is_empty() || bytes.len() > WATCH_APP_PREFS_MAX_JSON_BYTES {
        return None;
    }
    let text = String::from_utf8(bytes).ok()?;
    let mut parsed = parse_watch_app_prefs_json(&text, expected_pair, None)?;
    if let Some(obj) = parsed.as_object_mut() {
        obj.insert("canEdit".into(), Value::Bool(false));
    }
    Some(parsed)
}

fn zero_and_remove_regular_file(path: &std::path::Path) {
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

fn secure_remove_app_prefs_mirror(mirror_root: &std::path::Path) {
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

fn read_software_update_terms_file(state_dir: &std::path::Path, build: &str) -> Value {
    use std::io::Read;
    if !is_valid_update_build(build) {
        return json!({"status":"REJECTED"});
    }
    let path = state_dir.join(format!("watch-update-terms-{build}.txt"));
    let meta = match std::fs::symlink_metadata(&path) {
        Ok(meta) => meta,
        Err(_) => return json!({"status":"UNAVAILABLE"}),
    };
    let ft = meta.file_type();
    if ft.is_symlink() || !ft.is_file() || meta.len() > SOFTWARE_UPDATE_TERMS_MAX_BYTES as u64 {
        return json!({"status":"REJECTED"});
    }
    if meta.len() == 0 {
        return json!({"status":"UNAVAILABLE"});
    }
    let mut opts = std::fs::OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = match opts.open(&path) {
        Ok(file) => file,
        #[cfg(target_os = "linux")]
        Err(err) if err.raw_os_error() == Some(libc::ELOOP) => {
            return json!({"status":"REJECTED"});
        }
        Err(_) => return json!({"status":"UNAVAILABLE"}),
    };
    if file.metadata().is_ok_and(|m| !m.file_type().is_file()) {
        return json!({"status":"REJECTED"});
    }
    let cap = usize::try_from(meta.len()).unwrap_or(0);
    let mut bytes = Vec::with_capacity(cap);
    if file
        .take((SOFTWARE_UPDATE_TERMS_MAX_BYTES + 1) as u64)
        .read_to_end(&mut bytes)
        .is_err()
    {
        return json!({"status":"UNAVAILABLE"});
    }
    if bytes.is_empty() {
        return json!({"status":"UNAVAILABLE"});
    }
    if bytes.len() > SOFTWARE_UPDATE_TERMS_MAX_BYTES {
        return json!({"status":"REJECTED"});
    }
    let Ok(text) = String::from_utf8(bytes) else {
        return json!({"status":"REJECTED"});
    };
    json!({"status":"OK","terms":text})
}

fn unix_now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|d| i64::try_from(d.as_millis()).ok())
        .unwrap_or(0)
}

fn fill_random_bytes(out: &mut [u8; 16]) {
    #[cfg(unix)]
    {
        use std::io::Read;
        if let Ok(mut urandom) = std::fs::File::open("/dev/urandom")
            && urandom.read_exact(out).is_ok()
        {
            return;
        }
    }
    use std::{
        collections::hash_map::RandomState,
        hash::BuildHasher,
        sync::atomic::{AtomicU64, Ordering},
        time::{SystemTime, UNIX_EPOCH},
    };
    static FALLBACK_COUNTER: AtomicU64 = AtomicU64::new(0);
    let seq = FALLBACK_COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos();
    let hi = RandomState::new().hash_one((seq, nanos, 1u8));
    let lo = RandomState::new().hash_one((seq, nanos, 2u8));
    out[..8].copy_from_slice(&hi.to_be_bytes());
    out[8..].copy_from_slice(&lo.to_be_bytes());
}

fn generate_uuid_v4() -> String {
    let mut b = [0u8; 16];
    fill_random_bytes(&mut b);
    // RFC 4122 version 4, variant 1.
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        b[0],
        b[1],
        b[2],
        b[3],
        b[4],
        b[5],
        b[6],
        b[7],
        b[8],
        b[9],
        b[10],
        b[11],
        b[12],
        b[13],
        b[14],
        b[15]
    )
}

impl Drop for LinuxBackend {
    fn drop(&mut self) {
        let _ = self.send("STOP");
        if self.child.is_some() {
            self.state.lock().unwrap().begin_stop();
        }
        self.clear_input();
        if let Some(mut child) = self.child.take() {
            let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
        }
        self.app_install_staging.clear_all(&self.state_dir);
        // Stop WC IPC server cleanly and remove ephemeral staging while PRESERVING wc/bindings.json.
        self.wc.shutdown();
    }
}

#[cfg(all(test, unix))]
#[path = "backend_tests.rs"]
mod tests;
