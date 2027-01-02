//! Linux command facade and ownership of the portable protocol worker.
mod account;
mod account_awa1;
mod apps;
mod connectivity;
mod install;
mod readiness_probe;
mod wallet;

#[cfg(all(test, unix))]
use apps::validate_watch_app_pref_delta;
#[cfg(all(test, unix))]
use std::time::{SystemTime, UNIX_EPOCH};
use crate::{
    app_install_staging::AppInstallStaging,
    staging_fs::unix_now_ms,
    state::{State, token},
    wallet_staging::WalletPassStaging,
    watch_connectivity::WatchConnectivityService,
    watch_settings::find_spec,
};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    io::Write,
    path::PathBuf,
    process::{Child, ChildStdin, Command, Stdio},
    sync::{Arc, Mutex, atomic::AtomicU64},
    time::{Duration, Instant},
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
const WEATHER_CITIES_MAX_COUNT: usize = 50;
const WEATHER_CITIES_MAX_JSON_BYTES: usize = 32 * 1024;
const WEATHER_CITY_MAX_NAME_UTF16_UNITS: usize = 128;
const WEATHER_CITY_MAX_TIME_ZONE_BYTES: usize = 64;
const DEFAULT_TEST_SECTION_ID: &str = "dev.applewatchandroid.companion.apple_watch_companion";
const DEFAULT_TEST_SECTION_NAME: &str = "Watch Companion";
const DEFAULT_TEST_TITLE: &str = "Test Notification";
const DEFAULT_TEST_MESSAGE: &str = "Apple Watch Companion test alert";

pub struct LinuxBackend {
    state: Arc<Mutex<State>>,
    child: Option<Child>,
    input: Arc<Mutex<Option<ChildStdin>>>,
    account_child: Option<Child>,
    account_input: Arc<Mutex<Option<ChildStdin>>>,
    account_epoch: Arc<AtomicU64>,
    wc: Arc<WatchConnectivityService>,
    protocol: PathBuf,
    helper: PathBuf,
    state_dir: PathBuf,
    resume_after_stop: bool,
    stop_deadline: Option<Instant>,
    adapters: crate::adapters::AdapterRegistry,
    health: crate::health::HealthSnapshotCache,
    app_install_staging: AppInstallStaging,
    wallet_staging: WalletPassStaging,
    last_readiness_probe_started: Option<Instant>,
    #[cfg(test)]
    readiness_probe_override:
        Option<Arc<dyn Fn() -> crate::state::LocalReadinessProbe + Send + Sync>>,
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
        Self::new_with_paths(protocol, helper, state_dir, None)
    }
    fn new_with_paths(
        protocol: PathBuf,
        helper: PathBuf,
        state_dir: PathBuf,
        wc_socket: Option<PathBuf>,
    ) -> Self {
        let mut state = State::default();
        state.restore_public_pair(&state_dir);
        let initial_pair = state.pair_id.clone();
        let input = Arc::new(Mutex::new(None));
        #[cfg(all(test, unix))]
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
        #[cfg(not(all(test, unix)))]
        let wc = {
            let _ = wc_socket;
            WatchConnectivityService::start(
                state_dir.clone(),
                Arc::clone(&input),
                initial_pair,
            )
        };
        Self {
            state: Arc::new(Mutex::new(state)),
            child: None,
            input,
            account_child: None,
            account_input: Arc::new(Mutex::new(None)),
            account_epoch: Arc::new(AtomicU64::new(0)),
            wc,
            protocol,
            helper,
            adapters: crate::adapters::AdapterRegistry::new(state_dir.clone()),
            health: crate::health::HealthSnapshotCache::default(),
            app_install_staging: AppInstallStaging::default(),
            wallet_staging: WalletPassStaging::default(),
            last_readiness_probe_started: None,
            #[cfg(test)]
            readiness_probe_override: None,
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
        let protocol = state_dir.join("protocol");
        let helper = state_dir.join("helper");
        Self::new_with_paths(protocol, helper, state_dir, wc_socket)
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
        self.reap_account_child();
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
            state.clear_ephemeral_link_state();
            state.activation_challenge = None;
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
            self.wallet_staging.clear_all(&self.state_dir);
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
            let next_watch_accounts_seq = state.watch_accounts_seq.wrapping_add(1);
            let next_watch_account_sync_seq = state.watch_account_sync_seq.wrapping_add(1);
            let next_watch_wallet_seq = state.watch_wallet_seq.wrapping_add(1);
            let next_watch_readiness_seq = state.watch_readiness_seq.wrapping_add(1);
            let preserved_local_readiness_probe = state.local_readiness_probe.clone();
            let preserved_apple_account = state.apple_account.clone();
            let preserved_apple_account_seq = state.apple_account_seq;
            let preserved_apple_account_revision = state.apple_account_revision;
            let preserved_apple_account_updated_at = state.apple_account_updated_at;
            let preserved_apple_account_phase = state.apple_account_phase.clone();
            let preserved_apple_account_signed_in = state.apple_account_signed_in;
            let preserved_apple_account_source_epoch = state.apple_account_source_epoch;
            let preserved_apple_account_source_revision = state.apple_account_source_revision;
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
                apple_account: preserved_apple_account,
                apple_account_seq: preserved_apple_account_seq,
                apple_account_revision: preserved_apple_account_revision,
                apple_account_updated_at: preserved_apple_account_updated_at,
                apple_account_phase: preserved_apple_account_phase,
                apple_account_signed_in: preserved_apple_account_signed_in,
                apple_account_source_epoch: preserved_apple_account_source_epoch,
                apple_account_source_revision: preserved_apple_account_source_revision,
                watch_accounts_seq: next_watch_accounts_seq,
                watch_account_sync_seq: next_watch_account_sync_seq,
                watch_wallet_seq: next_watch_wallet_seq,
                watch_readiness_seq: next_watch_readiness_seq,
                local_readiness_probe: preserved_local_readiness_probe,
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
        // Release session.lock held by any offline account helper before spawning pair/resume.
        self.stop_account_child();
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
    fn snapshot(&mut self) -> Value {
        self.reap();
        self.maybe_request_initial_about();
        self.maybe_request_initial_apps();
        self.maybe_request_initial_accounts();
        self.maybe_send_initial_wc_allowlist();
        let adapters = self.adapters.snapshot(self.child.is_some());
        let available = self.available();
        let account_available = self.account_available();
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
            "appleAccount": account_available,
            "watchWallet": available,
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
            "appleAccountSeq": state.apple_account_seq,
            "appleAccountSignedIn": state.apple_account_signed_in,
            "appleAccountHasPendingPrompt": state.ready && state.verified && state.watch_account_sync_has_pending_prompt,
            "watchAccountsSeq": state.watch_accounts_seq,
            "watchAccountSyncSeq": state.watch_account_sync_seq,
            "watchWalletSeq": state.watch_wallet_seq,
            "operationStatuses": state.operation_statuses.iter().cloned().collect::<Vec<_>>(),
            "capabilities": capabilities,
        });
        let pair_id_for_health = state.pair_id.clone();
        let live_connected = self.child.is_some() && state.ready;
        if let Some(obj) = snapshot.as_object_mut() {
            if let Some(rev) = state.apple_account_revision {
                obj.insert("appleAccountRevision".into(), json!(rev));
            }
            if let Some(ts) = state.apple_account_updated_at {
                obj.insert("appleAccountUpdatedAt".into(), json!(ts));
            }
            if let Some(phase) = state.apple_account_phase.as_deref() {
                obj.insert("appleAccountPhase".into(), json!(phase));
            }
            Self::append_readiness_snapshot(&state, self.child.is_some(), obj);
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
                    Self::append_app_ecosystem_snapshot(&state, obj);
                    Self::append_account_watch_snapshot(&state, obj);
                    Self::append_wallet_watch_snapshot(&state, obj);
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
    pub fn command(&mut self, mut request: Value) -> Value {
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
                | "resetSoftwareUpdateCheckpoint"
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
                    "resetSoftwareUpdateCheckpoint" => "UPDATE_RESET_CHECKPOINT".to_owned(),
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
            Some("getWatchApps") => self.cmd_get_watch_apps(),
            Some("refreshWatchApps") => self.cmd_refresh_watch_apps(&request),
            Some("uninstallWatchApp") => self.cmd_uninstall_watch_app(&request),
            Some("installSystemWatchApp") => self.cmd_install_system_watch_app(&request),
            Some("getWatchStorage") => self.cmd_get_watch_storage(),
            Some("refreshWatchStorage") => self.cmd_refresh_watch_storage(&request),
            Some("purgeWatchStorageCache") => self.cmd_purge_watch_storage_cache(&request),
            Some("getWatchAppPreferences") => self.cmd_get_watch_app_preferences(),
            Some("updateWatchAppPreferences") => self.cmd_update_watch_app_preferences(&request),
            Some("beginWatchAppUpload") => self.cmd_begin_watch_app_upload(&request),
            Some("appendWatchAppUpload") => self.cmd_append_watch_app_upload(&request),
            Some("finishWatchAppUpload") => self.cmd_finish_watch_app_upload(&request),
            Some("cancelWatchAppUpload") => self.cmd_cancel_watch_app_upload(&request),
            Some("installWatchAppFromPath") => self.cmd_install_watch_app_from_path(&request),
            Some("cancelWatchAppInstall") => self.cmd_cancel_watch_app_install(&request),
            Some("getWatchAppInstallState") => self.cmd_get_watch_app_install_state(),
            Some("getWatchProfiles") => self.cmd_get_watch_profiles(),
            Some("refreshWatchProfiles") => self.cmd_refresh_watch_profiles(&request),
            Some("installWatchProfile") => self.cmd_install_watch_profile(&request),
            Some("removeWatchProfile") => self.cmd_remove_watch_profile(&request),
            Some("getWatchConnectivityState") => self.cmd_get_watch_connectivity_state(),
            Some("approveWatchConnectivityPlugin") => {
                self.cmd_approve_watch_connectivity_plugin(&request)
            }
            Some("revokeWatchConnectivityPlugin") => {
                self.cmd_revoke_watch_connectivity_plugin(&request)
            }
            Some("rotateWatchConnectivityToken") => {
                self.cmd_rotate_watch_connectivity_token(&request)
            }
            Some("getAppleAccountState") => self.cmd_get_apple_account_state(),
            Some("getWatchAccounts") => self.cmd_get_watch_accounts(),
            Some("getWatchAccountSync") => self.cmd_get_watch_account_sync(),
            Some("refreshWatchAccounts") => self.cmd_refresh_watch_accounts(&request),
            Some("refreshWatchAnisette") => self.cmd_refresh_watch_anisette(&request),
            Some("appleAccountBeginSignIn") => {
                self.cmd_apple_account_begin_sign_in(&mut request)
            }
            Some("appleAccountTriggerTwoFactor") => {
                self.cmd_apple_account_trigger_two_factor()
            }
            Some("appleAccountSubmitTwoFactorCode") => {
                self.cmd_apple_account_submit_two_factor_code(&mut request)
            }
            Some("appleAccountRequestSmsCode") => {
                self.cmd_apple_account_request_sms_code(&request)
            }
            Some("appleAccountSubmitSmsCode") => {
                self.cmd_apple_account_submit_sms_code(&mut request)
            }
            Some("appleAccountCancelSignIn") => self.cmd_apple_account_cancel_sign_in(),
            Some("appleAccountSignOut") => self.cmd_apple_account_sign_out(&request),
            Some("syncWatchAppleAccount") => self.cmd_sync_watch_apple_account(&mut request),
            Some("deleteWatchAppleAccount") => self.cmd_delete_watch_apple_account(&request),
            Some("respondWatchAccountPrompt") => {
                self.cmd_respond_watch_account_prompt(&mut request)
            }
            Some("cancelWatchAccountPrompt") => self.cmd_cancel_watch_account_prompt(&request),
            Some("getWatchWalletState") => self.cmd_get_watch_wallet_state(&request),
            Some("refreshWatchWallet") => self.cmd_refresh_watch_wallet(&request),
            Some("stageWatchWalletPassFromPath") => {
                self.cmd_stage_watch_wallet_pass_from_path(&request)
            }
            Some("beginWatchWalletPassUpload") => {
                self.cmd_begin_watch_wallet_pass_upload(&request)
            }
            Some("appendWatchWalletPassUpload") => {
                self.cmd_append_watch_wallet_pass_upload(&request)
            }
            Some("finishWatchWalletPassUpload") => {
                self.cmd_finish_watch_wallet_pass_upload(&request)
            }
            Some("cancelWatchWalletPassUpload") => {
                self.cmd_cancel_watch_wallet_pass_upload(&request)
            }
            Some("removeWatchWalletPass") => self.cmd_remove_watch_wallet_pass(&request),
            Some("getWatchReadinessState") => self.cmd_get_watch_readiness_state(&request),
            Some("refreshWatchReadiness") => self.cmd_refresh_watch_readiness(&request),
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
            Some("setWeatherCities") => {
                let Some(raw_cities) = request.get("cities").and_then(Value::as_str) else {
                    return json!({"status":"REJECTED"});
                };
                let Ok(canonical_json) = parse_canonical_weather_cities_json(raw_cities) else {
                    return json!({"status":"REJECTED"});
                };
                let epoch = {
                    let state = self.state.lock().unwrap();
                    if self.child.is_none() || !state.ready || !self.has_input() {
                        return json!({"status":"UNAVAILABLE"});
                    }
                    let Some(epoch) = state.transport_epoch.as_deref().filter(|e| token(e)) else {
                        return json!({"status":"UNAVAILABLE"});
                    };
                    epoch.to_owned()
                };
                let request_id = generate_uuid_v4();
                let b64 = crate::b64::encode(canonical_json.as_bytes());
                let line = format!(
                    "DESKTOP_COMMAND_V1:{epoch}:{request_id}:SYNC_WEATHER_LOCATIONS:{b64}"
                );
                let result = self.send(&line);
                if result["status"] == "QUEUED" {
                    json!({"status":"QUEUED","requestId":request_id})
                } else {
                    result
                }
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
                {
                    let state = self.state.lock().unwrap();
                    let expected = request["pairId"].as_str();
                    if let (Some(actual), Some(exp)) = (state.pair_id.as_deref(), expected)
                        && !exp.is_empty()
                        && actual != exp
                    {
                        return json!({"status":"REJECTED"});
                    }
                }
                // Stop offline account helper with ZERO mutexes held so read_account_events
                // cannot deadlock on self.state and Windows releases file handles.
                self.stop_account_child();
                let identity_dir = self.state_dir.join("identity");
                account::secure_wipe_and_remove_file(
                    &identity_dir.join("apple-account.sealed"),
                    account::APPLE_ACCOUNT_VAULT_MAX_WIPE_BYTES,
                );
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
                apps::secure_remove_app_prefs_mirror(&self.state_dir.join("app-prefs-mirror"));
                apps::secure_remove_app_prefs_mirror(
                    &self.state_dir.join("weather-locations-mirror"),
                );
                self.app_install_staging.clear_all(&self.state_dir);
                self.wallet_staging.clear_all(&self.state_dir);
                let storage_path = self.state_dir.join("storage/usage.json");
                if let Ok(meta) = std::fs::symlink_metadata(&storage_path)
                    && meta.is_file()
                {
                    let _ = std::fs::remove_file(&storage_path);
                }
                let unpaired_id = {
                    let mut state = self.state.lock().unwrap();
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
                    state.clear_watch_session_domains();
                    state.clear_apple_account();
                    state.activation_challenge = None;
                    state.transport_epoch = None;
                    state.pending_initial_about_epoch = None;
                    unpaired_id
                };
                self.wc.revoke_pair_and_purge(unpaired_id.as_deref());
                json!({"status":"APPLIED"})
            }
            Some("stop") => {
                self.resume_after_stop = false;
                self.stop_account_child();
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
pub(super) fn cmd_rejected(error_code: &str) -> Value {
    json!({
        "status": "REJECTED",
        "accepted": false,
        "errorCode": error_code,
    })
}

pub(super) fn cmd_unavailable(error_code: &str) -> Value {
    json!({
        "status": "UNAVAILABLE",
        "accepted": false,
        "errorCode": error_code,
    })
}

pub(super) fn cmd_queued(request_id: String) -> Value {
    json!({
        "status": "QUEUED",
        "accepted": true,
        "requestId": request_id,
    })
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
        {"id": 3, "slug": "direct_ipsec_legacy", "watchOsRange": "watchOS 6-11", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 6-11"},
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

fn is_valid_iana_time_zone_syntax(tz: &str) -> bool {
    if tz == "UTC" {
        return true;
    }
    if tz.is_empty() || tz.len() > WEATHER_CITY_MAX_TIME_ZONE_BYTES {
        return false;
    }
    tz.split('/').all(|segment| {
        !segment.is_empty()
            && segment
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'+' | b'-'))
    })
}

fn parse_canonical_weather_cities_json(raw: &str) -> Result<String, ()> {
    if raw.len() > WEATHER_CITIES_MAX_JSON_BYTES || raw.trim().is_empty() {
        return Err(());
    }
    let parsed: Value = serde_json::from_str(raw).map_err(|_| ())?;
    let items = parsed.as_array().ok_or(())?;
    if items.len() > WEATHER_CITIES_MAX_COUNT {
        return Err(());
    }
    let mut seen_coords = std::collections::HashSet::with_capacity(items.len());
    let mut canonical = Vec::with_capacity(items.len());
    for item in items {
        let map = item.as_object().ok_or(())?;
        if map.len() != 4 {
            return Err(());
        }
        let raw_name = map.get("name").and_then(Value::as_str).ok_or(())?;
        let raw_tz = map.get("timeZone").and_then(Value::as_str).ok_or(())?;
        let raw_lat = map.get("latitude").and_then(Value::as_f64).ok_or(())?;
        let raw_lon = map.get("longitude").and_then(Value::as_f64).ok_or(())?;

        if raw_name.chars().any(char::is_control) || raw_tz.chars().any(char::is_control) {
            return Err(());
        }
        let name = raw_name.trim();
        let tz = raw_tz.trim();
        if name.is_empty()
            || name.encode_utf16().count() > WEATHER_CITY_MAX_NAME_UTF16_UNITS
            || tz.is_empty()
            || tz.len() > WEATHER_CITY_MAX_TIME_ZONE_BYTES
            || !is_valid_iana_time_zone_syntax(tz)
        {
            return Err(());
        }
        if !raw_lat.is_finite()
            || !raw_lon.is_finite()
            || !(-90.0..=90.0).contains(&raw_lat)
            || !(-180.0..=180.0).contains(&raw_lon)
        {
            return Err(());
        }
        let lat = if raw_lat == 0.0 { 0.0 } else { raw_lat };
        let lon = if raw_lon == 0.0 { 0.0 } else { raw_lon };
        if !seen_coords.insert((lat.to_bits(), lon.to_bits())) {
            return Err(());
        }
        canonical.push(json!({
            "name": name,
            "latitude": lat,
            "longitude": lon,
            "timeZone": tz,
        }));
    }
    let encoded = serde_json::to_string(&canonical).map_err(|_| ())?;
    if encoded.len() > WEATHER_CITIES_MAX_JSON_BYTES {
        return Err(());
    }
    Ok(encoded)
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
        self.stop_account_child();
        let _ = self.send("STOP");
        if self.child.is_some() {
            self.state.lock().unwrap().begin_stop();
        }
        self.clear_input();
        if let Some(mut child) = self.child.take() {
            let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
        }
        self.app_install_staging.clear_all(&self.state_dir);
        self.wallet_staging.clear_all(&self.state_dir);
        // Stop WC IPC server cleanly and remove ephemeral staging while PRESERVING wc/bindings.json.
        self.wc.shutdown();
    }
}

#[cfg(all(test, unix))]
#[path = "backend_tests.rs"]
mod tests;
