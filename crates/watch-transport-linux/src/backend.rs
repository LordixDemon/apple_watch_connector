//! Linux command facade and ownership of the portable protocol worker.
use crate::{
    state::{State, token},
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
const DEFAULT_TEST_SECTION_ID: &str = "dev.applewatchandroid.companion.apple_watch_companion";
const DEFAULT_TEST_SECTION_NAME: &str = "Watch Companion";
const DEFAULT_TEST_TITLE: &str = "Test Notification";
const DEFAULT_TEST_MESSAGE: &str = "Apple Watch Companion test alert";

pub struct LinuxBackend {
    state: Arc<Mutex<State>>,
    child: Option<Child>,
    input: Option<ChildStdin>,
    protocol: PathBuf,
    helper: PathBuf,
    state_dir: PathBuf,
    resume_after_stop: bool,
    stop_deadline: Option<Instant>,
    adapters: crate::adapters::AdapterRegistry,
    health: crate::health::HealthSnapshotCache,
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
        Self {
            state: Arc::new(Mutex::new(state)),
            child: None,
            input: None,
            protocol,
            helper,
            adapters: crate::adapters::AdapterRegistry::new(state_dir.clone()),
            health: crate::health::HealthSnapshotCache::default(),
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
            self.input = None;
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
                    self.input = None;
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
            self.input = None;
            self.stop_deadline = None;
            let mut state = self.state.lock().unwrap();
            state.ready = false;
            state.ids_ready = false;
            state.about = None;
            state.clear_notification_state();
            state.activation_challenge = None;
            state.pending_initial_about_epoch = None;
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
        let mut state = self.state.lock().unwrap();
        let epoch = state.epoch + 1;
        let prev_pair_id = state.pair_id.clone();
        let preserved_settings = if resume && prev_pair_id.is_some() {
            state.watch_settings.clone()
        } else {
            BTreeMap::new()
        };
        *state = State {
            epoch,
            phase: if resume { "CONNECTING" } else { "DISCOVERING" }.into(),
            watch_settings: preserved_settings,
            ..State::default()
        };
        if resume {
            state.restore_public_pair(&self.state_dir);
            if state.pair_id.is_none() || state.pair_id != prev_pair_id {
                state.clear_watch_settings();
            }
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
                self.input = child.stdin.take();
                let output = child.stdout.take().expect("piped stdout");
                let state = Arc::clone(&self.state);
                std::thread::spawn(move || crate::worker::read_events(output, state, epoch));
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
        match self.input.as_mut().map(|input| {
            input
                .write_all(line.as_bytes())
                .and_then(|()| input.write_all(b"\n"))
                .and_then(|()| input.flush())
        }) {
            Some(Ok(())) => json!({"status":"QUEUED"}),
            _ => {
                if self.child.is_some() {
                    self.state
                        .lock()
                        .unwrap()
                        .fail("Protocol command input is unavailable");
                    self.input = None;
                }
                json!({"status":"UNAVAILABLE"})
            }
        }
    }
    fn begin_stop(&mut self) {
        self.state.lock().unwrap().begin_stop();
        self.input = None;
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
        let mut snapshot = json!({"apiVersion":1,"coreVersion":env!("CARGO_PKG_VERSION"),"coreGitRev":env!("WATCH_GIT_REV"),"protocolFingerprint":protocol_fingerprint,"leLinkSummary":state.le_link_summary,"epoch":state.epoch,
            "logPath":self.state_dir.join("protocol.log").to_string_lossy(),"phase":state.phase,"adapterState":state.adapter,"selectedId":state.selected,
            "devices":state.devices.iter().map(|d|d.value.clone()).collect::<Vec<_>>(),
            "pairId":state.pair_id,"pairingStrategy":state.pairing_strategy,"productType":product,"activationConfirmed":state.activated,
            "softwareUpdate":state.update,
            "watchReady":state.ready,"operationalEligible":state.verified,"pinRequired":state.phase=="PIN_REQUIRED",
            "pairingStreamOpen":self.child.is_some() && !["IDLE","DISCOVERING","CONNECTING","DISCONNECTING","FAILED"].contains(&state.phase.as_str()),
            "pairingStage":state.phase,"error":state.error,"journal":state.journal.iter().cloned().collect::<Vec<_>>().join("\n"),
            "operationStatuses":state.operation_statuses.iter().cloned().collect::<Vec<_>>(),
            "capabilities":{"platform":if cfg!(target_os="windows") {"windows"} else {"linux"},"backend":if cfg!(target_os="windows") {"usb_hci_shared_protocol"} else {"hci_user_channel_shared_protocol"},
                "adapterSelection":true,"discovery":available,"bluetoothLink":available,"fixedL2cap":available,"pairing":available,
                "strategies":strategy_capabilities(),
                "features":{"health":available,"softwareUpdates":available,"telemetry":available,"watchSettings":available,"watchNotifications":available},
                "operationalIds":available,"ownerConfirmation":true,"wifi":false,"pairingUnavailableReason":if available {None} else {Some(if cfg!(target_os="windows") {"WINDOWS_RAW_HCI_REQUIRED"} else {"LINUX_BACKEND_NOT_INSTALLED"})}}});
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
                if let Some(ts) = state.last_lights_observed_ms {
                    obj.insert("lastLightsObservedMs".into(), json!(ts));
                }
                if let Some(played) = state.last_lights_played {
                    obj.insert("lastLightsPlayed".into(), json!(played));
                }
            }
            if state.pair_id.is_some() || state.ready {
                state.append_watch_settings_to_snapshot(obj);
            } else {
                obj.insert("watchSettings".into(), json!({}));
            }
        }
        drop(state);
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
                    let envelope = if state.ready && self.input.is_some() {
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
                state.pair_id = None;
                state.pairing_strategy = None;
                state.product = None;
                state.activated = false;
                state.verified = false;
                state.ready = false;
                state.phase = "IDLE".into();
                state.update = None;
                state.about = None;
                state.clear_watch_settings();
                state.clear_notification_state();
                state.activation_challenge = None;
                state.transport_epoch = None;
                state.pending_initial_about_epoch = None;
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
        {"id": 3, "slug": "direct_ipsec_legacy", "watchOsRange": "watchOS 6-9", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 6-9"},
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

fn request_payload<'a>(request: &'a Value) -> Option<&'a str> {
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
        self.input = None;
        if let Some(mut child) = self.child.take() {
            let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
        }
    }
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;
    #[test]
    fn ota_commands_require_owned_epoch_even_when_legacy_ready_flag_is_true() {
        let mut backend = LinuxBackend::new();
        {
            let mut state = backend.state.lock().unwrap();
            state.ready = true;
            state.pair_id = Some("11111111-1111-4111-8111-111111111111".into());
        }
        assert_eq!(backend.command(json!({"method":"installSoftwareUpdate", "pairId":"11111111-1111-4111-8111-111111111111"}))["status"], "UNAVAILABLE");
        backend.state.lock().unwrap().transport_epoch =
            Some("22222222-2222-4222-8222-222222222222".into());
        assert_eq!(backend.command(json!({"method":"querySoftwareUpdate", "pairId":"11111111-1111-4111-8111-111111111111",
            "epoch":"33333333-3333-4333-8333-333333333333"}))["status"], "UNAVAILABLE");
    }

    fn with_child(command: &mut Command) -> LinuxBackend {
        let mut backend = LinuxBackend::new();
        let mut child = command.stdin(Stdio::piped()).spawn().unwrap();
        backend.input = child.stdin.take();
        backend.child = Some(child);
        let mut state = backend.state.lock().unwrap();
        state.phase = "OPERATIONAL".into();
        state.ready = true;
        state.ids_ready = true;
        state.pair_id = Some("4a8c08cd-7bdb-5718-b9f6-316651d517b5".into());
        drop(state);
        backend
    }

    #[test]
    fn explicit_stop_reaps_worker_and_preserves_pair() {
        let mut backend = with_child(
            Command::new("/bin/sh").args(["-c", "read -r value; test \"$value\" = STOP"]),
        );
        assert_eq!(
            backend.command(json!({"method":"selectAdapter","id":"aa:bb:cc:dd:ee:01"}))["status"],
            "BUSY"
        );
        assert_eq!(
            backend.command(json!({"method":"refreshAdapters"}))["status"],
            "BUSY"
        );
        assert_eq!(
            backend.command(json!({"method":"stop"}))["status"],
            "QUEUED"
        );
        {
            let mut state = backend.state.lock().unwrap();
            state.observe("EVENT:SETUP_COMPLETE:operational");
            assert!(!state.ready && !state.ids_ready);
            assert_eq!(state.phase, "DISCONNECTING");
        }
        let deadline = Instant::now() + Duration::from_secs(1);
        while backend.child.is_some() && Instant::now() < deadline {
            backend.reap();
            std::thread::sleep(Duration::from_millis(10));
        }
        assert!(backend.child.is_none());
        let state = backend.state.lock().unwrap();
        assert_eq!(state.phase, "IDLE");
        assert!(state.pair_id.is_some());
    }

    #[test]
    fn bulletin_and_health_commands_require_ready_watch_and_valid_base64() {
        let mut idle = LinuxBackend::new();
        assert_eq!(
            idle.command(json!({"method":"sendBulletin","payload":"AAEC"}))["status"],
            "WATCH_NOT_READY"
        );
        assert_eq!(
            idle.command(json!({"method":"pullHealth"}))["status"],
            "WATCH_NOT_READY"
        );
        assert_eq!(
            idle.command(json!({"method":"bulletinStatus"}))["watchReady"],
            false
        );
        assert_eq!(
            idle.command(json!({"method":"healthStatus"}))["status"],
            "OK"
        );
        let mut backend = with_child(Command::new("/bin/sh").args([
            "-c",
            "read -r a; read -r b; test \"$a\" = SEND_BULLETIN:AAEC && test \"$b\" = PULL_HEALTH",
        ]));
        for bad in [json!(null), json!(""), json!("AA\nSTOP"), json!("A===")] {
            assert_eq!(
                backend.command(json!({"method":"sendBulletin","payload":bad}))["status"],
                "INVALID_REQUEST"
            );
        }
        assert_eq!(
            backend.command(json!({"method":"sendBulletin","payload":"AAEC"}))["status"],
            "QUEUED"
        );
        assert_eq!(
            backend.command(json!({"method":"pullHealth"}))["status"],
            "QUEUED"
        );
        let status = backend.child.as_mut().unwrap().wait().expect("child exits");
        assert!(status.success());
        backend.child = None;
        backend.input = None;
    }

    #[test]
    fn expired_stop_reaps_unresponsive_worker() {
        let mut backend = with_child(Command::new("/bin/sleep").arg("30"));
        backend.begin_stop();
        backend.stop_deadline = Some(Instant::now());
        backend.reap();
        assert!(backend.child.is_none() && backend.input.is_none());
        assert_eq!(backend.state.lock().unwrap().phase, "IDLE");
    }

    #[test]
    fn desktop_commands_and_activation_response_encode_valid_stdin_lines() {
        let out_file =
            std::env::temp_dir().join(format!("watch-desktop-cmd-{}.txt", std::process::id()));
        let mut backend = with_child(Command::new("/bin/sh").args([
            "-c",
            &format!("cat > \"{}\"", out_file.display()),
        ]));
        let epoch = "22222222-2222-4222-8222-222222222222";
        {
            let mut state = backend.state.lock().unwrap();
            state.transport_epoch = Some(epoch.into());
            state.pending_initial_about_epoch = Some(epoch.into());
            state.activation_challenge = Some(crate::state::ActivationChallenge {
                id: 11,
                title: "Apple Watch activation".into(),
                message: "Enter credentials".into(),
                fields: vec!["login".into(), "password".into()],
            });
            state.about = Some({
                let mut m = serde_json::Map::new();
                m.insert("observedAt".into(), json!(1750000000123_i64));
                m.insert("batteryLevel".into(), json!(77));
                m
            });
            state.observe(
                r#"DESKTOP_WATCH_SETTINGS_V1:{"RIGHT_WRIST":{"value":true,"observedAt":1750000000200}}"#,
            );
        }

        let snap = backend.command(json!({"method":"snapshot"}));
        assert_eq!(snap["activationChallengeId"], 11);
        assert_eq!(snap["batteryLevel"], 77);
        assert_eq!(snap["aboutObservedAt"], 1750000000123_i64);
        assert_eq!(snap["watchSetting_RIGHT_WRIST"], true);

        assert_eq!(backend.command(json!({"method":"refreshWatchState"}))["status"], "QUEUED");
        assert_eq!(backend.command(json!({"method":"pingWatch"}))["status"], "QUEUED");
        assert_eq!(
            backend.command(json!({"method":"setWatchSetting","setting":"RIGHT_WRIST","value":true}))["status"],
            "QUEUED"
        );
        assert_eq!(
            backend.command(json!({"method":"setWatchSetting","setting":"BAD","value":true}))["status"],
            "REJECTED"
        );
        assert_eq!(
            backend.command(json!({
                "method":"activationResponse",
                "challengeId": 999,
                "action":"cancel"
            }))["status"],
            "REJECTED"
        );
        assert_eq!(
            backend.command(json!({
                "method":"activationResponse",
                "challengeId": 11,
                "action":"submit",
                "credentials":{"login":"user@icloud.com","password":"secret-value"}
            }))["status"],
            "QUEUED"
        );
        assert!(backend.state.lock().unwrap().activation_challenge.is_none());

        backend.input = None;
        let _ = crate::worker::finish_child(&mut backend.child.take().unwrap(), Duration::from_secs(2));
        let recorded = std::fs::read_to_string(&out_file).unwrap();
        let _ = std::fs::remove_file(&out_file);
        assert!(recorded.contains(&format!("DESKTOP_COMMAND_V1:{epoch}:REQUEST_DEVICE_ABOUT")));
        assert!(recorded.contains(&format!("DESKTOP_COMMAND_V1:{epoch}:PING_WATCH")));
        assert!(recorded.contains(&format!(
            "DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:RIGHT_WRIST:true"
        )));
        let expected_login = crate::b64::encode(b"user@icloud.com");
        let expected_pw = crate::b64::encode(b"secret-value");
        assert!(recorded.contains(&format!(
            "ACTIVATION-CREDENTIALS-V1:11:login={expected_login}:password={expected_pw}"
        )));
    }

    #[test]
    fn snapshot_reports_build_rev_protocol_fingerprint_and_le_link_summary() {
        let dir = std::env::temp_dir().join(format!(
            "watch-protocol-fp-test-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let mut backend = LinuxBackend::new();
        backend.protocol = dir.clone();

        let snap_missing = backend.command(json!({"method":"snapshot"}));
        assert!(
            snap_missing["coreGitRev"]
                .as_str()
                .is_some_and(|rev| !rev.is_empty())
        );
        assert!(snap_missing["protocolFingerprint"].is_null());

        let win_sha = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        std::fs::write(
            dir.join("protocol-manifest.json"),
            format!(r#"{{"artifacts":{{"watch-windows-protocol.jar":"{win_sha}"}}}}"#),
        )
        .unwrap();
        let snap_win = backend.command(json!({"method":"snapshot"}));
        assert_eq!(snap_win["protocolFingerprint"], "abcdef012345");

        let linux_sha = "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff";
        std::fs::write(
            dir.join("protocol-manifest.json"),
            format!(r#"{{"artifacts":{{"watch-linux-protocol.jar":"{linux_sha}"}}}}"#),
        )
        .unwrap();
        {
            let mut state = backend.state.lock().unwrap();
            state.observe(
                "[WatchHal] LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B).",
            );
            state.observe("[WatchHal] WINDOWS SESSION FAILED: SMP Pairing Response timed out");
        }
        let snap_linux = backend.command(json!({"method":"snapshot"}));
        assert_eq!(snap_linux["protocolFingerprint"], "112233445566");
        assert!(
            snap_linux["leLinkSummary"]
                .as_str()
                .is_some_and(|s| s.contains("LE LINK NEGOTIATION DONE:"))
        );

        std::fs::write(
            dir.join("protocol-manifest.json"),
            r#"{"artifacts":{"watch-linux-protocol.jar":"INVALID"}}"#,
        )
        .unwrap();
        assert!(backend.protocol_fingerprint().is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn strategy_list_validation_accepts_valid_and_rejects_malformed() {
        let mut backend = LinuxBackend::new();
        backend.helper = PathBuf::from("/nonexistent-watch-helper-for-test");
        assert_eq!(backend.active_strategies, vec![4]);

        for request in [
            json!({"method":"scan","strategies":[5]}),
            json!({"method":"scan","strategies":[0]}),
            json!({"method":"pair","strategies":[-1]}),
            json!({"method":"scan","strategies":[4,4]}),
            json!({"method":"pair","strategies":[]}),
            json!({"method":"scan","strategies":[1,2,3,4,1]}),
            json!({"method":"scan","strategies":"4"}),
            json!({"method":"pair","strategies":4}),
            json!({"method":"scan","strategies":[4.5]}),
            json!({"method":"pair","strategies":["4"]}),
            json!({"method":"scan","includeLegacy":"yes"}),
            json!({"method":"pair","includeLegacy":1}),
        ] {
            let res = backend.command(request);
            assert_eq!(res["status"], "REJECTED");
            assert_eq!(backend.active_strategies, vec![4]);
        }

        let res_all = backend.command(json!({"method":"scan","strategies":[4,3,2,1]}));
        assert_eq!(res_all["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4, 3, 2, 1]);
        assert_eq!(
            host_mode_args(false, &backend.active_strategies),
            vec!["pair", "--strategies=4,3,2,1"]
        );

        let res_include_legacy = backend.command(json!({"method":"pair","includeLegacy":true}));
        assert_eq!(res_include_legacy["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4, 3, 2, 1]);

        let res_include_legacy_false = backend.command(json!({"method":"scan","includeLegacy":false}));
        assert_eq!(res_include_legacy_false["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4]);

        let res_explicit_overrides = backend.command(json!({"method":"pair","strategies":[4,1],"includeLegacy":true}));
        assert_eq!(res_explicit_overrides["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4, 1]);

        let res_default = backend.command(json!({"method":"pair","strategies":[4]}));
        assert_eq!(res_default["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4]);
        assert_eq!(host_mode_args(false, &backend.active_strategies), vec!["pair"]);

        let res_omitted = backend.command(json!({"method":"scan"}));
        assert_eq!(res_omitted["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4]);
        assert_eq!(host_mode_args(false, &backend.active_strategies), vec!["pair"]);

        let res_subset = backend.command(json!({"method":"pair","strategies":[3,1]}));
        assert_eq!(res_subset["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![3, 1]);
        assert_eq!(
            host_mode_args(false, &backend.active_strategies),
            vec!["pair", "--strategies=3,1"]
        );

        let res_resume = backend.command(json!({"method":"resume"}));
        assert_eq!(res_resume["status"], "UNAVAILABLE");
        assert_eq!(backend.active_strategies, vec![4]);
        assert_eq!(host_mode_args(true, &[4, 3, 2, 1]), vec!["resume"]);
    }

    #[test]
    fn snapshot_includes_capabilities_strategies_and_pairing_strategy() {
        let mut backend = LinuxBackend::new();
        let initial = backend.command(json!({"method":"snapshot"}));
        assert!(initial["pairingStrategy"].is_null());
        assert_eq!(
            initial["capabilities"]["strategies"],
            json!([
                {"id": 4, "slug": "network_relay", "watchOsRange": "watchOS 9+", "experimental": false, "defaultEnabled": true, "maturity": "production", "watchOs": "watchOS 9+"},
                {"id": 3, "slug": "direct_ipsec_legacy", "watchOsRange": "watchOS 6-9", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 6-9"},
                {"id": 2, "slug": "sequential_legacy", "watchOsRange": "watchOS 3-5", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 3-5"},
                {"id": 1, "slug": "simultaneous_legacy", "watchOsRange": "watchOS 1-3", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 1-3"}
            ])
        );

        {
            let mut state = backend.state.lock().unwrap();
            state.phase = "DISCOVERING".into();
            state.observe("WATCH_DISCOVERED_V2:{\"token\":\"11111111-1111-4111-8111-111111111111\",\"displayName\":\"Apple Watch (Legacy S1)\",\"rssi\":-61,\"strategy\":1}");
            state.selected = Some("11111111-1111-4111-8111-111111111111".into());
            state.observe("PAIRING_STRATEGY_V1:1");
        }
        let paired = backend.command(json!({"method":"snapshot"}));
        assert_eq!(paired["pairingStrategy"], 1);
        assert!(paired["productType"].is_null());
        assert_eq!(paired["devices"][0]["strategy"], 1);
        assert_eq!(paired["devices"][0]["experimental"], true);
    }

    #[test]
    fn snapshot_exposes_health_feature_and_pair_scoped_cached_dashboard() {
        let dir = std::env::temp_dir().join(format!(
            "watch-backend-health-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("health")).unwrap();
        let mut backend = LinuxBackend::new();
        backend.state_dir = dir.clone();

        // Unpaired snapshot must NOT attach health even if a file exists on disk.
        std::fs::write(
            dir.join("health/health-latest.json"),
            json!({
                "schemaVersion": 2,
                "pairId": "11111111-1111-4111-8111-111111111111",
                "dashboard": {"schemaVersion": 2, "vitals": {"heartRate": {"tsMs": 1000, "v": 72}}}
            })
            .to_string(),
        )
        .unwrap();
        let unpaired = backend.command(json!({"method":"snapshot"}));
        assert!(unpaired["capabilities"]["features"]["health"].is_boolean());
        assert!(unpaired.get("health").is_none());

        // Matching pairId attaches health inside snapshot() with zero extra FFI calls.
        {
            let mut state = backend.state.lock().unwrap();
            state.pair_id = Some("11111111-1111-4111-8111-111111111111".into());
        }
        let paired = backend.command(json!({"method":"snapshot"}));
        assert_eq!(paired["health"]["schemaVersion"], 2);
        assert_eq!(paired["health"]["live"], false);
        assert_eq!(paired["health"]["dashboard"]["vitals"]["heartRate"]["v"], 72);

        // Cross-pair switch must hide previous watch's health snapshot.
        {
            let mut state = backend.state.lock().unwrap();
            state.pair_id = Some("22222222-2222-4222-8222-222222222222".into());
        }
        let switched = backend.command(json!({"method":"snapshot"}));
        assert!(switched.get("health").is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn phase4_health_commands_gate_readiness_and_emit_wire_commands() {
        let mut idle = LinuxBackend::new();
        for method in [
            "backfillHealthHistory",
            "startLiveHeartRate",
            "stopLiveHeartRate",
            "triggerHeartRateMeasurement",
        ] {
            assert_eq!(
                idle.command(json!({"method": method}))["status"],
                "WATCH_NOT_READY",
                "{method} must fail closed while watch is not ready"
            );
        }

        let mut backend = with_child(Command::new("/bin/sh").args([
            "-c",
            "read -r a; read -r b; read -r c; read -r d; \
             test \"$a\" = BACKFILL_HEALTH_HISTORY && \
             test \"$b\" = START_LIVE_HEART_RATE && \
             test \"$c\" = TRIGGER_HEART_RATE_MEASUREMENT && \
             test \"$d\" = STOP_LIVE_HEART_RATE",
        ]));
        assert_eq!(
            backend.command(json!({"method": "backfillHealthHistory"}))["status"],
            "QUEUED"
        );
        assert_eq!(
            backend.command(json!({"method": "startLiveHeartRate"}))["status"],
            "STARTED"
        );
        assert_eq!(
            backend.command(json!({"method": "triggerHeartRateMeasurement"}))["status"],
            "SENT"
        );
        assert_eq!(
            backend.command(json!({"method": "stopLiveHeartRate"}))["status"],
            "STOPPED"
        );
        let status = backend.child.as_mut().unwrap().wait().expect("child exits");
        assert!(status.success());
        backend.child = None;
        backend.input = None;

        // Offline snapshot must override stale live-HR & workout telemetry cleanly while retaining cached metrics/dashboard.
        let dir = std::env::temp_dir().join(format!(
            "watch-backend-phase4-offline-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("health")).unwrap();
        let mut offline = LinuxBackend::new();
        offline.state_dir = dir.clone();
        offline.state.lock().unwrap().pair_id =
            Some("11111111-1111-4111-8111-111111111111".into());
        std::fs::write(
            dir.join("health/health-latest.json"),
            json!({
                "schemaVersion": 2,
                "pairId": "11111111-1111-4111-8111-111111111111",
                "live": true,
                "healthHistoryStatus": "PENDING",
                "liveHeartRateActive": true,
                "liveHeartRateBpm": 92.5,
                "liveHeartRateTimestampMs": 1750000001000_i64,
                "liveHeartRateReceivedAtMs": 1750000002000_i64,
                "liveHeartRateSpeculative": true,
                "watchWorkoutTriggerStatus": "STARTED",
                "metrics": {
                    "HKQuantityTypeIdentifierHeartRate": {
                        "value": 92.5,
                        "unit": "bpm",
                        "timestampMs": 1750000001000_i64
                    }
                },
                "dashboard": {
                    "schemaVersion": 2,
                    "vitals": {
                        "heartRate": {"tsMs": 1750000001000_i64, "v": 92.5}
                    }
                }
            })
            .to_string(),
        )
        .unwrap();
        let snap = offline.command(json!({"method": "snapshot"}));
        assert_eq!(snap["health"]["live"], false);
        assert_eq!(snap["health"]["liveHeartRateActive"], false);
        assert!(snap["health"]["liveHeartRateBpm"].is_null());
        assert!(snap["health"]["liveHeartRateTimestampMs"].is_null());
        assert!(snap["health"]["liveHeartRateReceivedAtMs"].is_null());
        assert_eq!(snap["health"]["liveHeartRateSpeculative"], false);
        assert_eq!(snap["health"]["watchWorkoutTriggerStatus"], "IDLE");
        assert_eq!(snap["health"]["healthHistoryStatus"], "PENDING");
        assert_eq!(
            snap["health"]["metrics"]["HKQuantityTypeIdentifierHeartRate"]["value"],
            92.5
        );
        assert_eq!(snap["health"]["dashboard"]["vitals"]["heartRate"]["v"], 92.5);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn offline_snapshot_resets_stale_live_hr_telemetry_while_retaining_cached_dashboard() {
        let dir = std::env::temp_dir().join(format!(
            "watch-backend-offline-live-hr-hygiene-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("health")).unwrap();
        let mut backend = LinuxBackend::new();
        backend.state_dir = dir.clone();
        backend.state.lock().unwrap().pair_id =
            Some("11111111-1111-4111-8111-111111111111".into());
        std::fs::write(
            dir.join("health/health-latest.json"),
            json!({
                "schemaVersion": 2,
                "pairId": "11111111-1111-4111-8111-111111111111",
                "live": true,
                "liveHeartRateActive": true,
                "liveHeartRateBpm": 104.0,
                "liveHeartRateTimestampMs": 1750000100000_i64,
                "liveHeartRateReceivedAtMs": 1750000101000_i64,
                "liveHeartRateSpeculative": true,
                "watchWorkoutTriggerStatus": "STARTED",
                "metrics": {
                    "HKQuantityTypeIdentifierHeartRate": {
                        "value": 74.0,
                        "unit": "bpm",
                        "timestampMs": 1750000000000_i64
                    }
                },
                "dashboard": {
                    "schemaVersion": 2,
                    "vitals": {
                        "heartRate": {"tsMs": 1750000000000_i64, "v": 74}
                    }
                }
            })
            .to_string(),
        )
        .unwrap();

        let snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(snap["health"]["live"], false);
        assert_eq!(snap["health"]["liveHeartRateActive"], false);
        assert!(snap["health"]["liveHeartRateBpm"].is_null());
        assert!(snap["health"]["liveHeartRateTimestampMs"].is_null());
        assert!(snap["health"]["liveHeartRateReceivedAtMs"].is_null());
        assert_eq!(snap["health"]["liveHeartRateSpeculative"], false);
        assert_eq!(snap["health"]["watchWorkoutTriggerStatus"], "IDLE");
        assert_eq!(
            snap["health"]["metrics"]["HKQuantityTypeIdentifierHeartRate"]["value"],
            74.0
        );
        assert_eq!(snap["health"]["dashboard"]["vitals"]["heartRate"]["v"], 74);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn java_command_enforces_utf8_stdio_flags() {
        let backend = LinuxBackend::new();
        let command = backend.java_command();
        let args: Vec<String> = command
            .get_args()
            .map(|arg| arg.to_string_lossy().into_owned())
            .collect();
        for required in [
            "-Dfile.encoding=UTF-8",
            "-Dsun.stdout.encoding=UTF-8",
            "-Dsun.stderr.encoding=UTF-8",
            "-Dsun.stdin.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            "-Dstdin.encoding=UTF-8",
        ] {
            assert!(
                args.iter().any(|arg| arg == required),
                "missing JVM UTF-8 flag {required} in {args:?}"
            );
        }
    }

    #[test]
    fn control_socket_allowlist_covers_section_info_and_bulletin_settings_only() {
        for allowed in [
            "sendBulletin",
            "removeBulletin",
            "sendSectionInfo",
            "sendBulletinSettings",
            "bulletinStatus",
            "healthStatus",
            "pullHealth",
        ] {
            assert!(
                is_control_socket_method(allowed),
                "{allowed} must be allowed on control socket"
            );
        }
        for rejected in [
            "pair",
            "scan",
            "submitPin",
            "stop",
            "unpairWatch",
            "setWatchSetting",
            "sendNotification",
            "installSoftwareUpdate",
            "backfillHealthHistory",
        ] {
            assert!(
                !is_control_socket_method(rejected),
                "{rejected} must stay FFI-only"
            );
        }
    }

    #[test]
    fn send_section_info_and_bulletin_settings_validate_and_dispatch_stdin() {
        let mut idle = LinuxBackend::new();
        assert_eq!(
            idle.command(json!({"method":"sendSectionInfo","payloadBase64":"AAEC"}))["status"],
            "WATCH_NOT_READY"
        );
        assert_eq!(
            idle.command(json!({"method":"sendBulletinSettings","type":20,"payloadBase64":"AAEC"}))["status"],
            "WATCH_NOT_READY"
        );

        let out_file = std::env::temp_dir().join(format!(
            "watch-phase6-bulletin-cmd-{}.txt",
            std::process::id()
        ));
        let mut backend = with_child(Command::new("/bin/sh").args([
            "-c",
            &format!("cat > \"{}\"", out_file.display()),
        ]));

        let oversized_section = crate::b64::encode(&vec![0xAB; SET_SECTION_INFO_MAX_BYTES + 1]);
        let oversized_settings = crate::b64::encode(&vec![0xCD; BULLETIN_SETTINGS_MAX_BYTES + 1]);

        for bad_section in [
            json!({"method":"sendSectionInfo"}),
            json!({"method":"sendSectionInfo","payloadBase64":""}),
            json!({"method":"sendSectionInfo","payloadBase64":"not-valid-b64!"}),
            json!({"method":"sendSectionInfo","payloadBase64":"AA\nSTOP"}),
            json!({"method":"sendSectionInfo","payloadBase64":oversized_section}),
            json!({"method":"sendSectionInfo","payloadBase64":"AAEC","payload":"AQID"}),
        ] {
            assert_eq!(
                backend.command(bad_section)["status"],
                "INVALID_REQUEST"
            );
        }

        for bad_settings in [
            json!({"method":"sendBulletinSettings","payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":13,"payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":18,"payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":24,"payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":"20","payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":-1,"payloadBase64":"AAEC"}),
            json!({"method":"sendBulletinSettings","type":20,"payloadBase64":""}),
            json!({"method":"sendBulletinSettings","type":20,"payloadBase64":"!!!="}),
            json!({"method":"sendBulletinSettings","type":20,"payloadBase64":oversized_settings}),
        ] {
            assert_eq!(
                backend.command(bad_settings)["status"],
                "INVALID_REQUEST"
            );
        }

        assert_eq!(
            backend.command(json!({"method":"sendSectionInfo","payloadBase64":"AAEC"}))["status"],
            "QUEUED"
        );
        assert_eq!(
            backend.command(json!({"method":"sendSectionInfo","payload":"AQID"}))["status"],
            "QUEUED"
        );
        for proto_type in 19..=23 {
            assert_eq!(
                backend.command(json!({
                    "method":"sendBulletinSettings",
                    "type": proto_type,
                    "payloadBase64":"AAEC"
                }))["status"],
                "QUEUED"
            );
        }

        backend.input = None;
        let _ = crate::worker::finish_child(
            &mut backend.child.take().unwrap(),
            Duration::from_secs(2),
        );
        let recorded = std::fs::read_to_string(&out_file).unwrap();
        let _ = std::fs::remove_file(&out_file);
        assert!(recorded.contains("SEND_SECTION_INFO:AAEC\n"));
        assert!(recorded.contains("SEND_SECTION_INFO:AQID\n"));
        for proto_type in 19..=23 {
            assert!(recorded.contains(&format!("SEND_BULLETIN_SETTINGS:{proto_type}:AAEC\n")));
        }
    }

    #[test]
    fn desktop_watch_notification_settings_test_notification_and_diagnostics_roundtrip() {
        let out_file = std::env::temp_dir().join(format!(
            "watch-phase6-notif-ui-{}.txt",
            std::process::id()
        ));
        let mut backend = with_child(Command::new("/bin/sh").args([
            "-c",
            &format!("cat > \"{}\"", out_file.display()),
        ]));
        let epoch = "22222222-2222-4222-8222-222222222222";
        {
            let mut state = backend.state.lock().unwrap();
            state.transport_epoch = Some(epoch.into());
            state.observe(
                r#"DESKTOP_WATCH_SETTINGS_V1:{"NOTIFICATION_INDICATOR":{"value":false,"observedAt":1750000001000},"NOTIFICATION_SHOW_PREVIEWS":{"value":true,"observedAt":1750000001001},"NOTIFICATION_PRIVACY":{"value":true,"observedAt":1750000001002},"COVER_TO_MUTE":{"value":false,"observedAt":1750000001003}}"#,
            );
            state.observe(
                r#"DESKTOP_BULLETIN_ACTION_V1:{"kind":"LIGHTS_OBSERVED","sectionId":"com.whatsapp","publisherId":"11111111-2222-4333-8444-555555555555","didPlay":true,"timestampMs":1750000002000}"#,
            );
            state.observe(
                r#"DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:{"lastLightsObservedMs":1750000002000,"lastLightsPlayed":true,"entries":[{"timestampMs":1750000002000,"sectionId":"com.whatsapp","kind":"LIGHTS_PLAYED","detailCode":"lights_played"}]}"#,
            );
            state.observe(
                r#"DESKTOP_BULLETIN_SETTINGS_V1:{"kind":"SET_ALERT_LEVEL","sectionId":"com.whatsapp","alertLevel":1,"mirror":false,"timestampMs":1750000003000}"#,
            );
        }

        let snap = backend.command(json!({"method":"snapshot"}));
        assert!(snap["capabilities"]["features"]["watchNotifications"].is_boolean());
        assert_eq!(snap["watchSetting_NOTIFICATION_INDICATOR"], false);
        assert_eq!(snap["watchSetting_NOTIFICATION_SHOW_PREVIEWS"], true);
        assert_eq!(snap["watchSetting_NOTIFICATION_PRIVACY"], true);
        assert_eq!(snap["watchSetting_COVER_TO_MUTE"], false);
        assert_eq!(snap["lastLightsObservedMs"], 1750000002000_i64);
        assert_eq!(snap["lastLightsPlayed"], true);

        let status = backend.command(json!({"method":"bulletinStatus"}));
        assert_eq!(status["status"], "OK");
        assert_eq!(status["watchReady"], true);
        assert_eq!(status["lastLightsObservedMs"], 1750000002000_i64);
        assert_eq!(status["lastLightsPlayed"], true);
        assert_eq!(status["diagnostics"][0]["kind"], "LIGHTS_PLAYED");
        assert_eq!(status["recentActions"][0]["kind"], "LIGHTS_OBSERVED");
        assert!(status["recentActions"][0].get("publisherId").is_none());
        assert_eq!(status["recentSettings"][0]["kind"], "SET_ALERT_LEVEL");

        let diag = backend.command(json!({"method":"notificationDiagnostics"}));
        assert_eq!(diag["status"], "OK");
        assert_eq!(diag["lastLightsObservedMs"], 1750000002000_i64);
        assert_eq!(diag["lastLightsPlayed"], true);
        assert_eq!(diag["entries"][0]["sectionId"], "com.whatsapp");

        for setting in [
            "NOTIFICATION_INDICATOR",
            "NOTIFICATION_SHOW_PREVIEWS",
            "NOTIFICATION_PRIVACY",
            "COVER_TO_MUTE",
        ] {
            assert_eq!(
                backend.command(json!({
                    "method":"setWatchSetting",
                    "setting": setting,
                    "value": false
                }))["status"],
                "QUEUED"
            );
        }

        // sendNotification must require an active transport_epoch even when ready is true.
        {
            backend.state.lock().unwrap().transport_epoch = None;
        }
        assert_eq!(
            backend.command(json!({
                "method":"sendNotification",
                "title":"No Epoch",
                "message":"Must fail closed"
            }))["status"],
            "UNAVAILABLE"
        );
        {
            backend.state.lock().unwrap().transport_epoch = Some(epoch.into());
        }

        // Reject malformed sendNotification arguments.
        assert_eq!(
            backend.command(json!({"method":"sendNotification","sectionId":"bad section!"}))["status"],
            "REJECTED"
        );
        assert_eq!(
            backend.command(json!({"method":"sendNotification","title":123}))["status"],
            "REJECTED"
        );
        let send_receipt = backend.command(json!({
            "method":"sendNotification",
            "title":"Desktop Ping",
            "message":"Hello Watch",
            "sectionId":"com.example.desktop",
            "sectionDisplayName":"Desktop"
        }));
        assert_eq!(send_receipt["status"], "QUEUED");
        let req_id = send_receipt["requestId"]
            .as_str()
            .expect("sendNotification must return a UUID v4 requestId")
            .to_owned();
        assert!(token(&req_id), "requestId must be a valid UUID: {req_id}");
        assert_eq!(req_id, req_id.to_ascii_lowercase());
        assert_eq!(&req_id[14..15], "4");
        assert!(matches!(req_id.as_bytes()[19], b'8' | b'9' | b'a' | b'b'));

        // Simulate projected DESKTOP_OPERATION_STATUS_V1 and verify snapshot() exposes it.
        {
            let mut state = backend.state.lock().unwrap();
            state.observe(&format!(
                r#"DESKTOP_OPERATION_STATUS_V1:{{"requestId":"{req_id}","status":"APP_ACK_RECEIVED"}}"#
            ));
        }
        let op_snap = backend.command(json!({"method":"snapshot"}));
        let ops = op_snap["operationStatuses"].as_array().unwrap();
        assert_eq!(ops.len(), 1);
        assert_eq!(ops[0]["seq"], 1);
        assert_eq!(ops[0]["requestId"], req_id);
        assert_eq!(ops[0]["status"], "APP_ACK_RECEIVED");

        backend.input = None;
        let _ = crate::worker::finish_child(
            &mut backend.child.take().unwrap(),
            Duration::from_secs(2),
        );
        let recorded = std::fs::read_to_string(&out_file).unwrap();
        let _ = std::fs::remove_file(&out_file);
        for setting in [
            "NOTIFICATION_INDICATOR",
            "NOTIFICATION_SHOW_PREVIEWS",
            "NOTIFICATION_PRIVACY",
            "COVER_TO_MUTE",
        ] {
            assert!(recorded.contains(&format!(
                "DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:{setting}:false"
            )));
        }
        let expected_test_line = format!(
            "DESKTOP_COMMAND_V1:{epoch}:{req_id}:SEND_TEST_BULLETIN:{}:{}:{}:{}",
            crate::b64::encode(b"com.example.desktop"),
            crate::b64::encode(b"Desktop"),
            crate::b64::encode(b"Desktop Ping"),
            crate::b64::encode(b"Hello Watch"),
        );
        assert!(recorded.contains(&expected_test_line));
    }

    #[test]
    fn typed_set_watch_setting_handles_online_queued_offline_stored_validation_and_unpair() {
        // 1) Unpaired backend rejects offline writes as UNAVAILABLE and bad types as REJECTED.
        let mut unpaired = LinuxBackend::new();
        unpaired.state.lock().unwrap().pair_id = None;
        assert_eq!(
            unpaired.command(json!({"method":"setWatchSetting","setting":"BRIGHTNESS_LEVEL","value":2}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            unpaired.command(json!({"method":"setWatchSetting","setting":"BRIGHTNESS_LEVEL","value":9}))["status"],
            "REJECTED"
        );

        // 2) Paired offline backend stores typed values and returns STORED + projects watchSettings.
        let dir = std::env::temp_dir().join(format!(
            "watch-typed-settings-offline-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let mut offline = LinuxBackend::new();
        offline.state_dir = dir.clone();
        offline.state.lock().unwrap().pair_id =
            Some("11111111-1111-4111-8111-111111111111".into());
        let stored_resp = offline.command(json!({
            "method":"setWatchSetting",
            "setting":"RETURN_TO_CLOCK",
            "value":-1
        }));
        assert_eq!(stored_resp["status"], "STORED");
        assert_eq!(stored_resp["stored"], true);
        assert_eq!(stored_resp["watchQueued"], false);
        assert_eq!(stored_resp["setting"], "RETURN_TO_CLOCK");
        assert_eq!(stored_resp["value"], -1);

        let stored_notif = offline.command(json!({
            "method":"setWatchSetting",
            "setting":"COVER_TO_MUTE",
            "value":false
        }));
        assert_eq!(stored_notif["status"], "STORED");

        let offline_snap = offline.command(json!({"method":"snapshot"}));
        assert_eq!(offline_snap["watchSettings"]["RETURN_TO_CLOCK"]["value"], -1);
        assert_eq!(offline_snap["watchSettings"]["RETURN_TO_CLOCK"]["valueType"], "INTEGER");
        assert_eq!(offline_snap["watchSettings"]["RETURN_TO_CLOCK"]["origin"], "phone");
        assert!(offline_snap["watchSettings"]["RETURN_TO_CLOCK"]["phoneWriteMs"].as_i64().unwrap() > 0);
        assert_eq!(offline_snap["watchSetting_RETURN_TO_CLOCK"], -1);
        assert_eq!(offline_snap["watchCoverToMute"], false);

        // Unpair clears all persisted watch settings cleanly.
        assert_eq!(
            offline.command(json!({"method":"unpairWatch","pairId":"11111111-1111-4111-8111-111111111111"}))["status"],
            "APPLIED"
        );
        let unpaired_snap = offline.command(json!({"method":"snapshot"}));
        assert_eq!(unpaired_snap["watchSettings"], json!({}));
        assert!(unpaired_snap.get("watchSetting_RETURN_TO_CLOCK").is_none());
        assert!(unpaired_snap.get("watchCoverToMute").is_none());
        let _ = std::fs::remove_dir_all(&dir);

        // 3) Online backend dispatches exact typed wire commands and projects nested + flat state.
        let out_file = std::env::temp_dir().join(format!(
            "watch-typed-settings-online-{}.txt",
            std::process::id()
        ));
        let mut online = with_child(Command::new("/bin/sh").args([
            "-c",
            &format!("cat > \"{}\"", out_file.display()),
        ]));
        let epoch = "22222222-2222-4222-8222-222222222222";
        online.state.lock().unwrap().transport_epoch = Some(epoch.into());

        for (setting, value) in [
            ("WAKE_ON_WRIST_RAISE", json!(false)),
            ("RETURN_TO_CLOCK", json!(-1)),
            ("BRIGHTNESS_LEVEL", json!(2)),
            ("TAPTIC_TIME_SPEED", json!(1.25)),
            ("AUDIO_BALANCE", json!(0.0)),
            ("TEXT_SIZE", json!("UICTContentSizeCategoryAccessibilityXL")),
            ("MEASUREMENT_SYSTEM", json!("UK")),
            ("HIGH_HR_ALERT_BPM", json!(130)),
            ("LOW_HR_ALERT_BPM", json!(45)),
        ] {
            let resp = online.command(json!({
                "method":"setWatchSetting",
                "setting": setting,
                "value": value,
            }));
            assert_eq!(resp["status"], "QUEUED", "failed for {setting}");
            assert_eq!(resp["stored"], true);
            assert_eq!(resp["watchQueued"], true);
            assert_eq!(resp["setting"], setting);
        }

        // Validation rejections fail closed without mutating state or writing stdin.
        for (setting, bad_value) in [
            ("DOUBLE_TAP_SMART_STACK_ACTION", json!(0)),
            ("TEXT_SIZE", json!("UICTContentSizeCategoryM")),
            ("TAPTIC_TIME_SPEED", json!(0.49)),
            ("AUDIO_BALANCE", json!(1.01)),
            ("BRIGHTNESS_LEVEL", json!(true)),
            ("WAKE_ON_WRIST_RAISE", json!(1)),
            ("HIGH_HR_ALERT_BPM", json!(105)),
            ("LOW_HR_ALERT_BPM", json!(35)),
        ] {
            let resp = online.command(json!({
                "method":"setWatchSetting",
                "setting": setting,
                "value": bad_value,
            }));
            assert_eq!(resp["status"], "REJECTED", "expected REJECTED for {setting}={bad_value}");
        }

        let snap = online.command(json!({"method":"snapshot"}));
        assert_eq!(snap["watchSettings"]["TAPTIC_TIME_SPEED"]["valueType"], "FLOAT");
        assert_eq!(snap["watchSettings"]["TAPTIC_TIME_SPEED"]["value"], 1.25);
        assert_eq!(snap["watchSettings"]["TEXT_SIZE"]["valueType"], "STRING");
        assert_eq!(snap["watchSetting_TEXT_SIZE"], "UICTContentSizeCategoryAccessibilityXL");
        assert_eq!(snap["watchSetting_RETURN_TO_CLOCK"], -1);

        // No raw setting values appear in the journal.
        let journal = snap["journal"].as_str().unwrap_or("");
        assert!(!journal.contains("UICTContentSizeCategoryAccessibilityXL"));

        online.input = None;
        let _ = crate::worker::finish_child(
            &mut online.child.take().unwrap(),
            Duration::from_secs(2),
        );
        let recorded = std::fs::read_to_string(&out_file).unwrap();
        let _ = std::fs::remove_file(&out_file);
        for expected in [
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:WAKE_ON_WRIST_RAISE:false"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:RETURN_TO_CLOCK:-1"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:BRIGHTNESS_LEVEL:2"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:TAPTIC_TIME_SPEED:1.25"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:AUDIO_BALANCE:0.0"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:TEXT_SIZE:UICTContentSizeCategoryAccessibilityXL"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:MEASUREMENT_SYSTEM:UK"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:HIGH_HR_ALERT_BPM:130"),
            format!("DESKTOP_COMMAND_V1:{epoch}:SET_WATCH_SETTING:LOW_HR_ALERT_BPM:45"),
        ] {
            assert!(recorded.contains(&expected), "missing wire line {expected} in:\n{recorded}");
        }
    }

    #[test]
    fn resume_clears_watch_settings_on_pair_switch_or_missing_pair_and_snapshot_gates_unpaired() {
        let dir = std::env::temp_dir().join(format!(
            "watch-resume-pair-isolation-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("identity")).unwrap();

        let pair_a = "11111111-1111-4111-8111-111111111111";
        let pair_b = "22222222-2222-4222-8222-222222222222";
        let write_pair = |pair_id: &str| {
            std::fs::write(
                dir.join("identity/pair-public.json"),
                format!(
                    r#"{{"pairId":"{pair_id}","productType":"Watch7,5","activationConfirmed":true,"protocolVerified":true}}"#
                ),
            )
            .unwrap();
        };

        let mut backend = LinuxBackend::new();
        backend.state_dir = dir.clone();
        backend.state.lock().unwrap().pair_id = Some(pair_a.into());
        assert_eq!(
            backend.command(json!({
                "method": "setWatchSetting",
                "setting": "BRIGHTNESS_LEVEL",
                "value": 2
            }))["status"],
            "STORED"
        );
        assert_eq!(
            backend.command(json!({
                "method": "setWatchSetting",
                "setting": "COVER_TO_MUTE",
                "value": false
            }))["status"],
            "STORED"
        );

        // 1) Resuming the same pair preserves Pair A's watch settings.
        write_pair(pair_a);
        backend.reset_state_for_start(true);
        let same_pair_snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(same_pair_snap["pairId"], pair_a);
        assert_eq!(same_pair_snap["watchSettings"]["BRIGHTNESS_LEVEL"]["value"], 2);
        assert_eq!(same_pair_snap["watchSetting_BRIGHTNESS_LEVEL"], 2);
        assert_eq!(same_pair_snap["watchCoverToMute"], false);

        // 2) Resuming when pair-public.json switched to Pair B clears Pair A's watch settings.
        write_pair(pair_b);
        backend.reset_state_for_start(true);
        let switched_snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(switched_snap["pairId"], pair_b);
        assert_eq!(switched_snap["watchSettings"], json!({}));
        assert!(switched_snap.get("watchSetting_BRIGHTNESS_LEVEL").is_none());
        assert!(switched_snap.get("watchCoverToMute").is_none());

        // Seed Pair A settings again, then delete pair-public.json (missing/unreadable).
        backend.state.lock().unwrap().pair_id = Some(pair_a.into());
        assert_eq!(
            backend.command(json!({
                "method": "setWatchSetting",
                "setting": "BRIGHTNESS_LEVEL",
                "value": 1
            }))["status"],
            "STORED"
        );
        std::fs::remove_file(dir.join("identity/pair-public.json")).unwrap();

        // 3) Resuming with missing pair-public.json clears Pair A's settings, snapshot emits {},
        // and a subsequent LINUX_PAIR_ID_V1:<pairB> does not inherit Pair A's settings.
        backend.reset_state_for_start(true);
        let missing_snap = backend.command(json!({"method": "snapshot"}));
        assert!(missing_snap["pairId"].is_null());
        assert_eq!(missing_snap["watchSettings"], json!({}));
        assert!(missing_snap.get("watchSetting_BRIGHTNESS_LEVEL").is_none());
        assert!(backend.state.lock().unwrap().watch_settings.is_empty());

        backend
            .state
            .lock()
            .unwrap()
            .observe(&format!("LINUX_PAIR_ID_V1:{pair_b}"));
        let pair_b_snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(pair_b_snap["pairId"], pair_b);
        assert_eq!(pair_b_snap["watchSettings"], json!({}));
        assert!(pair_b_snap.get("watchSetting_BRIGHTNESS_LEVEL").is_none());

        // 4) Unpaired snapshot never leaks residual watch_settings entries.
        {
            let mut state = backend.state.lock().unwrap();
            state.pair_id = None;
            state.ready = false;
            state.record_phone_watch_setting(
                find_spec("BRIGHTNESS_LEVEL").unwrap(),
                crate::watch_settings::WatchSettingValue::Int(2),
                1_750_000_000_000,
            );
        }
        let unpaired_snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(unpaired_snap["watchSettings"], json!({}));
        assert!(unpaired_snap.get("watchSetting_BRIGHTNESS_LEVEL").is_none());

        // Resuming from unpaired state never carries stray settings into a restored pair.
        write_pair(pair_a);
        backend.reset_state_for_start(true);
        let restored_snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(restored_snap["pairId"], pair_a);
        assert_eq!(restored_snap["watchSettings"], json!({}));

        let _ = std::fs::remove_dir_all(&dir);
    }
}
