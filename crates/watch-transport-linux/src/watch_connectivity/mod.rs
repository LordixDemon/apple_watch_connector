//! Desktop WatchConnectivity (`wcd`) pair-scoped plugin allowlist store and
//! isolated multi-client plugin IPC server (Unix domain socket on Linux/Unix,
//! overlapped Named Pipe with user-only SDDL DACL on Windows).

mod protocol;
mod store;
#[cfg(test)]
mod tests;
#[cfg(unix)]
mod unix_ipc;
#[cfg(target_os = "windows")]
mod windows_ipc;

pub(crate) use store::{
    is_safe_wc_request_id, is_valid_wc_bundle_id, is_valid_wc_error_code, parse_plugin_name,
    sanitize_file_name,
};

use crate::{
    staging_fs::verified_private_subdir,
    state::{is_safe_wc_relative_path, token},
};
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    path::PathBuf,
    process::ChildStdin,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{SyncSender, TrySendError},
    },
    thread::JoinHandle,
    time::{Duration, Instant},
};
use store::{
    WC_BINDINGS_DIR, WC_BINDINGS_FILE, WC_RESOURCES_DIR, WcAllowlistStore, WcBindingRecord,
    cleanup_wc_bindings_dir, cleanup_wc_resources, cleanup_wc_resources_other_pairs,
    cleanup_wc_staging, read_bindings_pair_id,
};

const WC_MAX_BINDINGS: usize = 32;
const WC_MAX_PLUGIN_NAME_CHARS: usize = 80;
const WC_MAX_BUNDLE_ID_LEN: usize = 180;
const WC_MAX_MESSAGE_BYTES: usize = 64 * 1024;
const WC_MAX_CONTEXT_BYTES: usize = 256 * 1024;
const WC_MAX_FILE_BYTES: u64 = 16 * 1024 * 1024;
const WC_MAX_METADATA_JSON_BYTES: usize = 32 * 1024;
const WC_MAX_STAGED_JSON_BYTES: usize = 512 * 1024;
const WC_MAX_BINDINGS_FILE_BYTES: usize = 128 * 1024;
const WC_MAX_IPC_LINE_BYTES: usize = 512 * 1024;
const WC_AUTH_LINE_MAX_BYTES: usize = 1024;
const WC_AUTH_TIMEOUT: Duration = Duration::from_secs(5);
const WC_RATE_LIMIT_MAX_OPS: usize = 20;
const WC_RATE_LIMIT_WINDOW: Duration = Duration::from_secs(10);
const WC_CLIENT_EVENT_QUEUE_CAP: usize = 32;
const WC_MAX_CLIENTS: usize = 64;

struct ClientHandle {
    id: u64,
    binding_id: String,
    pair_id: String,
    watch_app_bundle_id: String,
    tx: SyncSender<String>,
    disconnected: AtomicBool,
    close_fn: Mutex<Option<Box<dyn FnOnce() + Send>>>,
}

impl ClientHandle {
    fn disconnect(&self) {
        self.disconnected.store(true, Ordering::Release);
        if let Ok(mut guard) = self.close_fn.lock()
            && let Some(closer) = guard.take()
        {
            closer();
        }
    }
}

struct SlidingRateLimiter {
    timestamps: VecDeque<Instant>,
}

impl SlidingRateLimiter {
    fn new() -> Self {
        Self {
            timestamps: VecDeque::with_capacity(WC_RATE_LIMIT_MAX_OPS),
        }
    }

    fn allow(&mut self, now: Instant) -> bool {
        while let Some(&front) = self.timestamps.front() {
            if now.duration_since(front) >= WC_RATE_LIMIT_WINDOW {
                self.timestamps.pop_front();
            } else {
                break;
            }
        }
        if self.timestamps.len() >= WC_RATE_LIMIT_MAX_OPS {
            return false;
        }
        self.timestamps.push_back(now);
        true
    }
}

pub(crate) struct WatchConnectivityService {
    state_dir: PathBuf,
    hal_input: Arc<Mutex<Option<ChildStdin>>>,
    active_pair: Mutex<Option<String>>,
    store: Mutex<WcAllowlistStore>,
    clients: Mutex<Vec<Arc<ClientHandle>>>,
    next_client_id: AtomicU64,
    shutdown_flag: AtomicBool,
    endpoint: Mutex<Option<String>>,
    #[cfg(unix)]
    bound_socket_path: Mutex<Option<PathBuf>>,
    #[cfg(target_os = "windows")]
    win_shutdown_event: Mutex<Option<usize>>,
    #[cfg(target_os = "windows")]
    win_client_threads: Mutex<Vec<JoinHandle<()>>>,
    listener_thread: Mutex<Option<JoinHandle<()>>>,
}

impl WatchConnectivityService {
    pub(crate) fn start(
        state_dir: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let service = Self::new_unstarted(state_dir, hal_input, initial_pair);
        #[cfg(unix)]
        {
            if let Some(path) = unix_ipc::default_unix_socket_path() {
                service.start_unix_listener(path);
            }
        }
        #[cfg(target_os = "windows")]
        {
            service.start_windows_pipe_listener();
        }
        service
    }

    #[cfg(all(test, unix))]
    pub(crate) fn start_with_unix_path(
        state_dir: PathBuf,
        socket_path: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let service = Self::new_unstarted(state_dir, hal_input, initial_pair);
        service.start_unix_listener(socket_path);
        service
    }

    fn new_unstarted(
        state_dir: PathBuf,
        hal_input: Arc<Mutex<Option<ChildStdin>>>,
        initial_pair: Option<String>,
    ) -> Arc<Self> {
        let mut store = WcAllowlistStore::default();
        if let Some(pair) = initial_pair.as_deref().filter(|p| token(p)) {
            store.ensure_loaded(&state_dir, pair);
        }
        Arc::new(Self {
            state_dir,
            hal_input,
            active_pair: Mutex::new(initial_pair.filter(|p| token(p))),
            store: Mutex::new(store),
            clients: Mutex::new(Vec::new()),
            next_client_id: AtomicU64::new(1),
            shutdown_flag: AtomicBool::new(false),
            endpoint: Mutex::new(None),
            #[cfg(unix)]
            bound_socket_path: Mutex::new(None),
            #[cfg(target_os = "windows")]
            win_shutdown_event: Mutex::new(None),
            #[cfg(target_os = "windows")]
            win_client_threads: Mutex::new(Vec::new()),
            listener_thread: Mutex::new(None),
        })
    }

    pub(crate) fn endpoint(&self) -> Option<String> {
        self.endpoint.lock().ok().and_then(|g| g.clone())
    }

    pub(crate) fn set_active_pair(&self, pair_id: Option<&str>) {
        let normalized = pair_id.filter(|p| token(p)).map(str::to_owned);
        if let Ok(mut active) = self.active_pair.lock() {
            *active = normalized.clone();
        }
        if let Ok(mut store) = self.store.lock() {
            store.reload_for_pair(&self.state_dir, normalized.as_deref());
        }
        match normalized.as_deref() {
            Some(pair) => self.disconnect_other_pairs(pair),
            None => self.disconnect_all_clients(),
        }
    }

    /// Activates `new_pair`, immediately disconnects any live IPC clients bound to other
    /// pairs, and purges stale persisted `wc/` bindings, `wc-staging/`, and `wc-resources/`
    /// directories belonging to any other pair (including after `reset_state_for_start(false)`).
    pub(crate) fn activate_pair_and_purge_other_pairs(&self, new_pair: &str) {
        if !token(new_pair) {
            return;
        }
        if let Ok(mut active) = self.active_pair.lock() {
            *active = Some(new_pair.to_owned());
        }
        self.disconnect_other_pairs(new_pair);
        if let Ok(mut store) = self.store.lock() {
            let has_bindings_file = verified_private_subdir(&self.state_dir, WC_BINDINGS_DIR)
                .is_some_and(|dir| std::fs::symlink_metadata(dir.join(WC_BINDINGS_FILE)).is_ok());
            if has_bindings_file
                && read_bindings_pair_id(&self.state_dir).as_deref() != Some(new_pair)
            {
                store.clear_all(&self.state_dir);
                cleanup_wc_bindings_dir(&self.state_dir);
                cleanup_wc_staging(&self.state_dir);
            }
            store.reload_for_pair(&self.state_dir, Some(new_pair));
        }
        cleanup_wc_resources_other_pairs(&self.state_dir, new_pair);
    }

    pub(crate) fn binding_count(&self, pair_id: &str) -> usize {
        self.store
            .lock()
            .map(|mut s| s.bindings_for_pair(&self.state_dir, pair_id).len())
            .unwrap_or(0)
    }

    pub(crate) fn allowlist_csv(&self, pair_id: &str) -> String {
        self.store
            .lock()
            .map(|mut s| s.allowlist_bundle_ids(&self.state_dir, pair_id).join(","))
            .unwrap_or_default()
    }

    pub(crate) fn bindings_json(&self, pair_id: &str) -> Vec<Value> {
        let records = self
            .store
            .lock()
            .map(|mut s| s.bindings_for_pair(&self.state_dir, pair_id))
            .unwrap_or_default();
        let clients = self.clients.lock().ok();
        records
            .into_iter()
            .map(|b| {
                let connected_clients = clients.as_ref().map_or(0, |list| {
                    list.iter()
                        .filter(|c| {
                            !c.disconnected.load(Ordering::Acquire)
                                && c.pair_id == pair_id
                                && c.binding_id == b.binding_id
                        })
                        .count()
                });
                json!({
                    "bindingId": b.binding_id,
                    "watchAppBundleId": b.watch_app_bundle_id,
                    "displayName": b.plugin_name,
                    "pluginName": b.plugin_name,
                    "createdAtMs": b.created_at_ms,
                    "connectedClients": connected_clients,
                })
            })
            .collect()
    }

    pub(crate) fn approve(
        &self,
        pair_id: &str,
        plugin_name: &str,
        watch_app_bundle_id: &str,
    ) -> Result<(WcBindingRecord, String), &'static str> {
        let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
        store.approve(&self.state_dir, pair_id, plugin_name, watch_app_bundle_id)
    }

    pub(crate) fn revoke(&self, pair_id: &str, binding_id: &str) -> Result<bool, &'static str> {
        let removed = {
            let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
            store.revoke(&self.state_dir, pair_id, binding_id)?
        };
        if removed {
            self.disconnect_binding(binding_id);
        }
        Ok(removed)
    }

    pub(crate) fn rotate_token(
        &self,
        pair_id: &str,
        binding_id: &str,
    ) -> Result<String, &'static str> {
        let new_token = {
            let mut store = self.store.lock().map_err(|_| "INTERNAL_ERROR")?;
            store.rotate_token(&self.state_dir, pair_id, binding_id)?
        };
        // Disconnect any live clients authenticated with the rotated-out token.
        self.disconnect_binding(binding_id);
        Ok(new_token)
    }

    fn pair_resources_dir_string(&self, pair_id: &str) -> String {
        if let Ok(canon_root) = std::fs::canonicalize(&self.state_dir) {
            canon_root
                .join(WC_RESOURCES_DIR)
                .join(pair_id)
                .to_string_lossy()
                .into_owned()
        } else {
            self.state_dir
                .join(WC_RESOURCES_DIR)
                .join(pair_id)
                .to_string_lossy()
                .into_owned()
        }
    }

    fn resolve_verified_wc_resource_file(&self, pair_id: &str, rel_path: &str) -> Option<PathBuf> {
        if !token(pair_id) || !is_safe_wc_relative_path(rel_path) {
            return None;
        }
        let resources_dir = verified_private_subdir(&self.state_dir, WC_RESOURCES_DIR)?;
        let pair_dir = resources_dir.join(pair_id);
        let pair_meta = std::fs::symlink_metadata(&pair_dir).ok()?;
        if pair_meta.file_type().is_symlink() || !pair_meta.is_dir() {
            return None;
        }
        let canon_resources = std::fs::canonicalize(&resources_dir).ok()?;
        let canon_pair = std::fs::canonicalize(&pair_dir).ok()?;
        if canon_pair.parent() != Some(canon_resources.as_path())
            || canon_pair.file_name() != Some(std::ffi::OsStr::new(pair_id))
        {
            return None;
        }
        let segments: Vec<&str> = rel_path.split('/').collect();
        if segments.is_empty() {
            return None;
        }
        let mut cursor = pair_dir;
        for (idx, seg) in segments.iter().enumerate() {
            cursor.push(seg);
            let meta = std::fs::symlink_metadata(&cursor).ok()?;
            if meta.file_type().is_symlink() {
                return None;
            }
            if idx + 1 < segments.len() {
                if !meta.is_dir() {
                    return None;
                }
            } else if !meta.is_file() {
                return None;
            }
        }
        let canon_file = std::fs::canonicalize(&cursor).ok()?;
        if !canon_file.starts_with(&canon_pair) || canon_file == canon_pair {
            return None;
        }
        let canon_meta = std::fs::symlink_metadata(&canon_file).ok()?;
        if canon_meta.file_type().is_symlink() || !canon_meta.is_file() {
            return None;
        }
        Some(canon_file)
    }

    pub(crate) fn dispatch_event(&self, event: &Value) {
        let Some(pair_id) = event.get("pair").and_then(Value::as_str).filter(|p| token(p)) else {
            return;
        };
        let active_matches = self
            .active_pair
            .lock()
            .ok()
            .is_some_and(|active| active.as_deref() == Some(pair_id));
        if !active_matches {
            return;
        }
        let Some(comm_id) = event.get("communicationId").and_then(Value::as_str) else {
            return;
        };
        if !is_valid_wc_bundle_id(comm_id) {
            return;
        }
        let line = if let Some(raw_staged) = event.get("stagedFilePath").filter(|v| !v.is_null()) {
            let Some(rel_path) = raw_staged.as_str() else {
                return;
            };
            let Some(canon_path) = self.resolve_verified_wc_resource_file(pair_id, rel_path) else {
                return;
            };
            let Some(mut obj) = event.as_object().cloned() else {
                return;
            };
            obj.insert(
                "stagedAbsolutePath".into(),
                json!(canon_path.to_string_lossy()),
            );
            format!("{}\n", Value::Object(obj))
        } else {
            format!("{}\n", event)
        };
        let mut stalled = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            for client in clients.iter() {
                if client.pair_id == pair_id && client.watch_app_bundle_id == comm_id {
                    match client.tx.try_send(line.clone()) {
                        Ok(()) => {}
                        Err(TrySendError::Full(_)) | Err(TrySendError::Disconnected(_)) => {
                            stalled.push(Arc::clone(client));
                        }
                    }
                }
            }
            if !stalled.is_empty() {
                clients.retain(|c| !stalled.iter().any(|s| s.id == c.id));
            }
        }
        for client in stalled {
            client.disconnect();
        }
    }

    /// Called from `reap()` on transient watch disconnect / restart:
    /// clears ephemeral staging and notifies live IPC clients, while PRESERVING `wc/bindings.json`!
    pub(crate) fn on_watch_disconnected(&self) {
        cleanup_wc_staging(&self.state_dir);
        let notice = json!({
            "event": "reachability",
            "reachable": false,
            "reason": "watch_disconnected",
        })
        .to_string()
            + "\n";
        let mut stalled = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            for client in clients.iter() {
                if client.tx.try_send(notice.clone()).is_err() {
                    stalled.push(Arc::clone(client));
                }
            }
            if !stalled.is_empty() {
                clients.retain(|c| !stalled.iter().any(|s| s.id == c.id));
            }
        }
        for client in stalled {
            client.disconnect();
        }
    }

    /// Called on `unpairWatch` and `LINUX_PAIR_ID_V1:` pair-ID change:
    /// revokes bindings, disconnects live IPC clients, and removes `wc/`, `wc-staging/`, `wc-resources/`.
    pub(crate) fn revoke_pair_and_purge(&self, pair_id: Option<&str>) {
        if let Some(pair) = pair_id {
            self.disconnect_pair(pair);
        } else {
            self.disconnect_all_clients();
        }
        if let Ok(mut active) = self.active_pair.lock()
            && (pair_id.is_none() || active.as_deref() == pair_id)
        {
            *active = None;
        }
        if let Ok(mut store) = self.store.lock() {
            store.clear_all(&self.state_dir);
        }
        cleanup_wc_bindings_dir(&self.state_dir);
        cleanup_wc_staging(&self.state_dir);
        cleanup_wc_resources(&self.state_dir);
    }

    /// Called on `LinuxBackend::drop`: stops the IPC server cleanly, removes our bound
    /// Linux socket (or cancels Windows Named Pipe I/O), clears ephemeral `wc-staging/`,
    /// and PRESERVING `wc/bindings.json`!
    pub(crate) fn shutdown(&self) {
        self.shutdown_flag.store(true, Ordering::Release);
        #[cfg(target_os = "windows")]
        {
            if let Ok(guard) = self.win_shutdown_event.lock()
                && let Some(raw_handle) = *guard
            {
                unsafe {
                    let _ = windows::Win32::System::Threading::SetEvent(
                        windows::Win32::Foundation::HANDLE(raw_handle as *mut std::ffi::c_void),
                    );
                }
            }
        }
        self.disconnect_all_clients();
        if let Ok(mut guard) = self.listener_thread.lock()
            && let Some(handle) = guard.take()
        {
            let _ = handle.join();
        }
        #[cfg(unix)]
        {
            if let Ok(mut guard) = self.bound_socket_path.lock()
                && let Some(path) = guard.take()
            {
                let _ = std::fs::remove_file(&path);
            }
        }
        #[cfg(target_os = "windows")]
        {
            let client_threads = if let Ok(mut guard) = self.win_client_threads.lock() {
                std::mem::take(&mut *guard)
            } else {
                Vec::new()
            };
            for handle in client_threads {
                let _ = handle.join();
            }
            if let Ok(mut guard) = self.win_shutdown_event.lock()
                && let Some(raw_handle) = guard.take()
            {
                unsafe {
                    let _ = windows::Win32::Foundation::CloseHandle(
                        windows::Win32::Foundation::HANDLE(raw_handle as *mut std::ffi::c_void),
                    );
                }
            }
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = None;
        }
        cleanup_wc_staging(&self.state_dir);
    }

    fn disconnect_binding(&self, binding_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.binding_id == binding_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn disconnect_pair(&self, pair_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.pair_id == pair_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn disconnect_other_pairs(&self, keep_pair_id: &str) {
        let mut to_close = Vec::new();
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| {
                if c.pair_id != keep_pair_id {
                    to_close.push(Arc::clone(c));
                    false
                } else {
                    !c.disconnected.load(Ordering::Acquire)
                }
            });
        }
        for c in to_close {
            c.disconnect();
        }
    }

    fn is_binding_currently_active(&self, binding: &WcBindingRecord) -> bool {
        let pair_matches = self
            .active_pair
            .lock()
            .ok()
            .is_some_and(|active| active.as_deref() == Some(binding.pair_id.as_str()));
        if !pair_matches {
            return false;
        }
        self.store.lock().ok().is_some_and(|mut store| {
            store.has_active_binding(
                &self.state_dir,
                &binding.pair_id,
                &binding.binding_id,
                &binding.token_sha256,
            )
        })
    }

    fn disconnect_all_clients(&self) {
        let to_close = if let Ok(mut clients) = self.clients.lock() {
            std::mem::take(&mut *clients)
        } else {
            Vec::new()
        };
        for c in to_close {
            c.disconnect();
        }
    }

    fn remove_client(&self, client_id: u64) {
        if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| c.id != client_id && !c.disconnected.load(Ordering::Acquire));
        }
    }
}
