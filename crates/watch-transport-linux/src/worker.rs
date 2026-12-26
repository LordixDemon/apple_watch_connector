//! Bounded event input and deterministic child-process cleanup.
use crate::{
    state::{
        ObserveSideEffects, State, WATCH_APP_PREFS_MAX_JSON_BYTES, WATCH_APPS_MAX_JSON_BYTES,
        WATCH_STORAGE_MAX_JSON_BYTES, is_private_secret_envelope,
    },
    watch_connectivity::WatchConnectivityService,
};
use std::{
    io::{self, BufRead, BufReader, Read, Write},
    path::{Path, PathBuf},
    process::Child,
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

const MAX_LINE: usize = 512 * 1024;
// Up to 512 KiB of face JSON, 256 KiB of catalog JSON plus escaping and metadata.
const MAX_FACE_LINE: usize = 2 * 1024 * 1024;
const MAX_ACCOUNT_LINE: usize = 64 * 1024;
const ACCOUNT_SOURCE_EPOCH_BIT: u64 = 1u64 << 63;

/// Dedicated reader for the lightweight offline `account` CLI worker.
/// Keyed by an independent `account_epoch`; enforces the stdout secret fence,
/// parses `DESKTOP_APPLE_ACCOUNT_V1:` regardless of Watch `state.phase`, and
/// NEVER mutates Watch `phase`, `error`, `ready`, or `journal` on EOF or error.
pub(crate) fn read_account_events(
    output: impl Read,
    state: Arc<Mutex<State>>,
    account_epoch: Arc<AtomicU64>,
    expected_epoch: u64,
) {
    let mut reader = BufReader::new(output);
    loop {
        let mut bytes = Vec::new();
        let line = match reader
            .by_ref()
            .take(MAX_ACCOUNT_LINE as u64 + 1)
            .read_until(b'\n', &mut bytes)
        {
            Ok(0) => return,
            Ok(_) if bytes.len() > MAX_ACCOUNT_LINE => return,
            Ok(_) if bytes.last() != Some(&b'\n') => return,
            Ok(_) => match std::str::from_utf8(&bytes) {
                Ok(s) => s.trim_end(),
                Err(_) => return,
            },
            Err(_) => return,
        };
        if is_private_secret_envelope(line) {
            bytes.fill(0);
            zeroize::Zeroize::zeroize(&mut bytes);
            return;
        }
        if account_epoch.load(Ordering::Acquire) != expected_epoch {
            return;
        }
        let Ok(mut guard) = state.lock() else {
            return;
        };
        if account_epoch.load(Ordering::Acquire) != expected_epoch {
            return;
        }
        let source_epoch = ACCOUNT_SOURCE_EPOCH_BIT | (expected_epoch & !ACCOUNT_SOURCE_EPOCH_BIT);
        let _ = guard.observe_apple_account_line(line, source_epoch);
    }
}

pub(crate) fn read_events(
    output: impl Read,
    state: Arc<Mutex<State>>,
    epoch: u64,
    state_dir: PathBuf,
    wc_service: Option<Arc<WatchConnectivityService>>,
) {
    let mut reader = BufReader::new(output);
    loop {
        let mut bytes = Vec::new();
        let line = match reader
            .by_ref()
            .take(MAX_FACE_LINE as u64 + 1)
            .read_until(b'\n', &mut bytes)
        {
            Ok(0) => Err("Protocol event stream closed"),
            Ok(_) if bytes.len() > MAX_FACE_LINE
                || (bytes.len() > MAX_LINE && !bytes.starts_with(b"DESKTOP_FACES_V1:")) => Err("Protocol event exceeded limit"),
            Ok(_) if bytes.last() != Some(&b'\n') => Err("Protocol event was truncated"),
            Ok(_) => std::str::from_utf8(&bytes).map_err(|_| "Protocol event is not UTF-8"),
            Err(_) => Err("Protocol event read failed"),
        };
        let side_effects = {
            let Ok(mut state) = state.lock() else {
                return;
            };
            if state.epoch != epoch {
                return;
            }
            if ["DISCONNECTING", "FAILED"].contains(&state.phase.as_str()) {
                return;
            }
            let prev_apps_seq = state.watch_apps_seq;
            let prev_storage_seq = state.watch_storage_seq;
            let prev_app_prefs_seq = state.watch_app_prefs_seq;
            let side_effects = match line {
                Ok(line) => state.observe(line.trim_end()),
                Err(reason) => {
                    state.fail(reason);
                    ObserveSideEffects::default()
                }
            };
            if state.phase == "FAILED" {
                return;
            }
            if state.epoch == epoch
                && state.watch_apps_seq != prev_apps_seq
                && !state_dir.as_os_str().is_empty()
                && let Some(snapshot) = state.watch_apps.as_ref()
                && state.pair_id.as_deref()
                    == snapshot.get("pair").and_then(serde_json::Value::as_str)
            {
                persist_watch_apps_catalog(&state_dir, snapshot, state.watch_apps_seq);
            }
            if state.epoch == epoch
                && state.watch_storage_seq != prev_storage_seq
                && !state_dir.as_os_str().is_empty()
                && let Some(snapshot) = state.watch_storage.as_ref()
                && state.pair_id.as_deref()
                    == snapshot.get("pair").and_then(serde_json::Value::as_str)
            {
                persist_watch_storage_usage(&state_dir, snapshot, state.watch_storage_seq);
            }
            if state.epoch == epoch
                && state.watch_app_prefs_seq != prev_app_prefs_seq
                && !state_dir.as_os_str().is_empty()
                && let Some(snapshot) = state.watch_app_prefs.as_ref()
                && state.pair_id.as_deref()
                    == snapshot.get("pair").and_then(serde_json::Value::as_str)
            {
                persist_watch_app_prefs(&state_dir, snapshot, state.watch_app_prefs_seq);
            }
            side_effects
        };
        // state.lock() is dropped BEFORE invoking WatchConnectivityService!
        if let Some(wc) = wc_service.as_ref() {
            if let Some(old_pair) = side_effects.revoked_old_pair.as_deref() {
                wc.revoke_pair_and_purge(Some(old_pair));
            }
            if let Some(new_pair) = side_effects.new_pair.as_deref() {
                wc.activate_pair_and_purge_other_pairs(new_pair);
            }
            if let Some(event) = side_effects.wc_event.as_ref() {
                wc.dispatch_event(event);
            }
        }
    }
}

fn persist_watch_apps_catalog(state_dir: &Path, snapshot: &serde_json::Value, seq: u64) {
    persist_atomic_json(
        state_dir,
        "apps",
        "catalog.json",
        ".catalog",
        snapshot,
        seq,
        WATCH_APPS_MAX_JSON_BYTES,
    );
}

fn persist_watch_storage_usage(state_dir: &Path, snapshot: &serde_json::Value, seq: u64) {
    persist_atomic_json(
        state_dir,
        "storage",
        "usage.json",
        ".usage",
        snapshot,
        seq,
        WATCH_STORAGE_MAX_JSON_BYTES,
    );
}

fn persist_watch_app_prefs(state_dir: &Path, snapshot: &serde_json::Value, seq: u64) {
    persist_atomic_json(
        state_dir,
        "apps",
        "prefs.json",
        ".prefs",
        snapshot,
        seq,
        WATCH_APP_PREFS_MAX_JSON_BYTES,
    );
}

fn persist_atomic_json(
    state_dir: &Path,
    subdir: &str,
    filename: &str,
    temp_prefix: &str,
    snapshot: &serde_json::Value,
    seq: u64,
    max_bytes: usize,
) {
    let Ok(bytes) = serde_json::to_vec(snapshot) else {
        return;
    };
    if bytes.is_empty() || bytes.len() > max_bytes {
        return;
    }
    let dir = state_dir.join(subdir);
    if let Ok(meta) = std::fs::symlink_metadata(&dir)
        && (meta.file_type().is_symlink() || !meta.is_dir())
    {
        return;
    }
    let mut builder = std::fs::DirBuilder::new();
    builder.recursive(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        builder.mode(0o700);
    }
    if builder.create(&dir).is_err() {
        return;
    }
    if !std::fs::symlink_metadata(&dir)
        .is_ok_and(|m| !m.file_type().is_symlink() && m.is_dir())
    {
        return;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&dir, std::fs::Permissions::from_mode(0o700));
    }
    let target = dir.join(filename);
    if let Ok(meta) = std::fs::symlink_metadata(&target)
        && meta.file_type().is_symlink()
    {
        return;
    }
    let nonce = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos();
    let temporary = dir.join(format!("{temp_prefix}-{}-{seq}-{nonce}.tmp", std::process::id()));
    let write_result = (|| -> io::Result<()> {
        let mut opts = std::fs::OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut file = opts.open(&temporary)?;
        file.write_all(&bytes)?;
        file.sync_all()?;
        drop(file);
        std::fs::rename(&temporary, &target)?;
        #[cfg(unix)]
        {
            if let Ok(dir_file) = std::fs::File::open(&dir) {
                let _ = dir_file.sync_all();
            }
        }
        Ok(())
    })();
    if write_result.is_err() {
        let _ = std::fs::remove_file(&temporary);
    }
}

/// Close command input, allow normal cleanup, then kill and reap if necessary.
/// Callers must also drop any independently taken ChildStdin handle.
pub(crate) fn finish_child(child: &mut Child, grace: Duration) -> io::Result<bool> {
    drop(child.stdin.take());
    let deadline = Instant::now() + grace;
    loop {
        match child.try_wait() {
            Ok(Some(_)) => return Ok(true),
            Ok(None) if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(10)),
            _ => {
                let kill = child.kill();
                // Reap even when kill races an exit; dropping Child does not reap it.
                let wait = child.wait();
                wait?;
                kill?;
                return Ok(false);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;
    #[cfg(unix)]
    use std::process::{Command, Stdio};

    #[test]
    fn malformed_events_invalidate_ready_without_exposing_bytes() {
        for bytes in [
            vec![b'x'; MAX_LINE + 1],
            vec![0xff, b'\n'],
            b"partial".to_vec(),
        ] {
            let state = Arc::new(Mutex::new(State {
                epoch: 4,
                ready: true,
                ids_ready: true,
                ..State::default()
            }));
            read_events(Cursor::new(bytes), Arc::clone(&state), 4, PathBuf::new(), None);
            let state = state.lock().unwrap();
            assert_eq!(state.phase, "FAILED");
            assert!(!state.ready);
            assert!(!state.ids_ready);
            assert!(state.journal.is_empty());
        }
    }

    #[test]
    fn previous_worker_epoch_cannot_change_new_session() {
        let state = Arc::new(Mutex::new(State {
            epoch: 2,
            phase: "DISCOVERING".into(),
            ..State::default()
        }));
        read_events(
            Cursor::new(b"WATCH_SETUP_PHASE_V1:ACTIVATED\n"),
            Arc::clone(&state),
            1,
            PathBuf::new(),
            None,
        );
        let state = state.lock().unwrap();
        assert_eq!(state.phase, "DISCOVERING");
        assert!(!state.activated);
    }

    #[test]
    fn output_eof_invalidates_connection_but_does_not_override_stop() {
        for stopping in [false, true] {
            let mut initial = State {
                ready: true,
                ids_ready: true,
                ..State::default()
            };
            if stopping {
                initial.begin_stop();
            }
            let state = Arc::new(Mutex::new(initial));
            read_events(Cursor::new(b""), Arc::clone(&state), 0, PathBuf::new(), None);
            let state = state.lock().unwrap();
            assert_eq!(
                state.phase,
                if stopping { "DISCONNECTING" } else { "FAILED" }
            );
            assert!(!state.ready && !state.ids_ready);
        }
    }

    #[test]
    fn desktop_faces_line_obeys_max_face_line_boundary() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let base_json = serde_json::json!({
            "pair": pair,
            "epoch": epoch,
            "time": 100,
            "complete": true,
            "orderKnown": true,
            "selectionKnown": true,
            "active": pair,
            "order": [pair],
            "catalog": "{}",
            "catalogComplete": true,
            "rows": [{"id": pair, "bundle": "test", "configurationBytes": 2, "configuration": "{}"}]
        })
        .to_string();
        let make_line = |total_len: usize| {
            let prefix = format!("DESKTOP_FACES_V1:{base_json}");
            let mut bytes = prefix.into_bytes();
            assert!(total_len > bytes.len() + 1);
            bytes.resize(total_len - 1, b' ');
            bytes.push(b'\n');
            assert_eq!(bytes.len(), total_len);
            bytes
        };

        struct ObservingReader {
            data: Cursor<Vec<u8>>,
            state: Arc<Mutex<State>>,
            observed_face_list: Option<serde_json::Value>,
        }
        impl Read for ObservingReader {
            fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
                let n = self.data.read(buf)?;
                if n == 0 && self.observed_face_list.is_none() {
                    self.observed_face_list = self.state.lock().unwrap().face_list.clone();
                }
                Ok(n)
            }
        }

        // Between MAX_LINE and MAX_FACE_LINE, and at exact MAX_FACE_LINE boundary.
        // Snapshot state.face_list when EOF is next read (after observe ran, before fail clears it).
        for accepted_len in [MAX_LINE + 1024, MAX_FACE_LINE] {
            let state = Arc::new(Mutex::new(State {
                epoch: 7,
                phase: "OPERATIONAL".into(),
                ready: true,
                verified: true,
                activated: true,
                pair_id: Some(pair.into()),
                transport_epoch: Some(epoch.into()),
                ..State::default()
            }));
            let reader = ObservingReader {
                data: Cursor::new(make_line(accepted_len)),
                state: Arc::clone(&state),
                observed_face_list: None,
            };
            // Capture via a channel so read_events consumes reader and we inspect observed_face_list.
            let observed = Arc::new(Mutex::new(None));
            struct SharedObservingReader {
                inner: ObservingReader,
                observed: Arc<Mutex<Option<serde_json::Value>>>,
            }
            impl Read for SharedObservingReader {
                fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
                    let n = self.inner.read(buf)?;
                    if n == 0 && self.observed.lock().unwrap().is_none() {
                        *self.observed.lock().unwrap() = self.inner.observed_face_list.clone();
                    }
                    Ok(n)
                }
            }
            read_events(
                SharedObservingReader {
                    inner: reader,
                    observed: Arc::clone(&observed),
                },
                Arc::clone(&state),
                7,
                PathBuf::new(),
                None,
            );
            let captured = observed.lock().unwrap().clone().expect("face_list must be accepted before EOF");
            assert_eq!(captured["active"], pair);
            assert_eq!(captured["time"], 100);
            let state = state.lock().unwrap();
            assert_eq!(state.error.as_deref(), Some("Protocol event stream closed"));
            assert!(state.face_list.is_none());
        }

        // One byte past MAX_FACE_LINE fails cleanly before closing.
        let state = Arc::new(Mutex::new(State {
            epoch: 8,
            phase: "OPERATIONAL".into(),
            ready: true,
            ids_ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch.into()),
            ..State::default()
        }));
        read_events(
            Cursor::new(make_line(MAX_FACE_LINE + 1)),
            Arc::clone(&state),
            8,
            PathBuf::new(),
            None,
        );
        let state = state.lock().unwrap();
        assert_eq!(state.phase, "FAILED");
        assert!(!state.ready);
        assert!(!state.ids_ready);
        assert!(state.face_list.is_none());
        assert_eq!(state.error.as_deref(), Some("Protocol event exceeded limit"));
    }

    #[test]
    fn desktop_apps_event_persists_catalog_atomically_for_matching_epoch_only() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let dir = std::env::temp_dir().join(format!(
            "watch-worker-apps-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let payload = serde_json::json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 3,
            "observedAt": 1_750_000_000_000i64,
            "reunionComplete": true,
            "appInfoComplete": true,
            "removabilityObserved": true,
            "availableSystemAppsObserved": true,
            "installed": [{
                "bundleId": "com.example.timer",
                "name": "Timer",
                "appType": 2,
                "appMode": 3,
                "removability": 1,
                "canUninstall": true,
                "placeholder": false,
                "beta": false,
                "profileValidated": false
            }],
            "availableSystem": []
        });
        let line = format!("DESKTOP_APPS_V1:{payload}\n");

        // Stale worker epoch must NOT write catalog.json.
        let stale_state = Arc::new(Mutex::new(State {
            epoch: 5,
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch.into()),
            ..State::default()
        }));
        read_events(
            Cursor::new(line.as_bytes()),
            Arc::clone(&stale_state),
            4,
            dir.clone(),
            None,
        );
        assert!(!dir.join("apps/catalog.json").exists());

        // Matching worker epoch persists catalog.json with 0600 permissions (on Unix).
        read_events(
            Cursor::new(line.as_bytes()),
            Arc::clone(&stale_state),
            5,
            dir.clone(),
            None,
        );
        let catalog_path = dir.join("apps/catalog.json");
        assert!(catalog_path.is_file());
        let saved: serde_json::Value =
            serde_json::from_slice(&std::fs::read(&catalog_path).unwrap()).unwrap();
        assert_eq!(saved["pair"], pair);
        assert_eq!(saved["revision"], 3);
        assert_eq!(saved["installed"][0]["bundleId"], "com.example.timer");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let file_mode = std::fs::metadata(&catalog_path).unwrap().permissions().mode() & 0o777;
            let dir_mode = std::fs::metadata(dir.join("apps")).unwrap().permissions().mode() & 0o777;
            assert_eq!(file_mode, 0o600);
            assert_eq!(dir_mode, 0o700);
        }

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn desktop_storage_event_persists_usage_atomically_for_matching_epoch_only() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let dir = std::env::temp_dir().join(format!(
            "watch-worker-storage-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let payload = serde_json::json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 2,
            "observedAt": 1_766_690_000_000i64,
            "capacityBytes": 34_359_738_368i64,
            "usedBytes": 12_884_901_888i64,
            "availableBytes": 21_474_836_480i64,
            "trusted": true,
            "partiallyCharged": false,
            "categories": [{
                "id": "CAT_APPS",
                "name": "Apps",
                "fixedBytes": 1_000_000i64,
                "docsAndDataBytes": 500_000i64,
                "purgeableBytes": 100_000i64
            }],
            "apps": [{
                "bundleId": "com.apple.NanoMusic",
                "name": "Music",
                "fixedBytes": 5_242_880i64,
                "docsAndDataBytes": 104_857_600i64,
                "purgeableBytes": 52_428_800i64,
                "supportsManualPurge": true,
                "canPurge": true
            }]
        });
        let line = format!("DESKTOP_STORAGE_V1:{payload}\n");

        let state = Arc::new(Mutex::new(State {
            epoch: 6,
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch.into()),
            ..State::default()
        }));

        // Stale worker epoch must NOT persist storage/usage.json.
        read_events(Cursor::new(line.as_bytes()), Arc::clone(&state), 5, dir.clone(), None);
        assert!(!dir.join("storage/usage.json").exists());

        // Matching worker epoch persists storage/usage.json with 0600/0700 permissions on Unix.
        read_events(Cursor::new(line.as_bytes()), Arc::clone(&state), 6, dir.clone(), None);
        let usage_path = dir.join("storage/usage.json");
        assert!(usage_path.is_file());
        let saved: serde_json::Value =
            serde_json::from_slice(&std::fs::read(&usage_path).unwrap()).unwrap();
        assert_eq!(saved["pair"], pair);
        assert_eq!(saved["revision"], 2);
        assert_eq!(saved["apps"][0]["bundleId"], "com.apple.NanoMusic");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let file_mode = std::fs::metadata(&usage_path).unwrap().permissions().mode() & 0o777;
            let dir_mode = std::fs::metadata(dir.join("storage")).unwrap().permissions().mode() & 0o777;
            assert_eq!(file_mode, 0o600);
            assert_eq!(dir_mode, 0o700);
        }

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn desktop_app_prefs_event_persists_atomically_for_matching_epoch_only() {
        let pair = "11111111-1111-4111-8111-111111111111";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let dir = std::env::temp_dir().join(format!(
            "watch-worker-app-prefs-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let payload = serde_json::json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 4,
            "observedAt": 1_766_700_000_000i64,
            "canEdit": true,
            "appStore": {
                "observed": true,
                "activeDsidPresent": true,
                "autoDownloadsEnabled": false,
                "autoUpdatesEnabled": true
            },
            "iconPositions": {
                "observed": true,
                "verticalOnly": true,
                "lastReason": 2,
                "nodes": [{"bundleId": "com.apple.NanoClock", "q": 0, "r": 0}]
            },
            "favorites": {
                "observed": true,
                "maxFavorites": 10,
                "bundleIds": ["com.apple.ActivityMonitorApp"]
            },
            "liveActivities": {
                "observed": true,
                "globalAllow": true,
                "globalAutoLaunch": true,
                "apps": []
            },
            "backlightPrivacy": {
                "observed": true,
                "globalPrivateForApp": false,
                "globalPrivateForNotification": false,
                "globalPrivateForLiveActivities": false,
                "apps": []
            },
            "returnToApp": {
                "observed": true,
                "apps": []
            },
            "depthAutoLaunch": {
                "observed": true,
                "behavior": 0,
                "threshold": 0
            },
            "stingQuickSwitch": {
                "observed": true,
                "enabled": true,
                "actionAvailability": {"StartWorkout": true}
            }
        });
        let line = format!("DESKTOP_APP_PREFS_V1:{payload}\n");

        let state = Arc::new(Mutex::new(State {
            epoch: 9,
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch.into()),
            ..State::default()
        }));

        // Stale worker epoch must NOT write apps/prefs.json.
        read_events(Cursor::new(line.as_bytes()), Arc::clone(&state), 8, dir.clone(), None);
        assert!(!dir.join("apps/prefs.json").exists());

        // Matching worker epoch persists apps/prefs.json with 0600/0700 permissions on Unix.
        read_events(Cursor::new(line.as_bytes()), Arc::clone(&state), 9, dir.clone(), None);
        let prefs_path = dir.join("apps/prefs.json");
        assert!(prefs_path.is_file());
        let saved: serde_json::Value =
            serde_json::from_slice(&std::fs::read(&prefs_path).unwrap()).unwrap();
        assert_eq!(saved["pair"], pair);
        assert_eq!(saved["revision"], 4);
        assert_eq!(saved["appStore"]["activeDsidPresent"], true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let file_mode = std::fs::metadata(&prefs_path).unwrap().permissions().mode() & 0o777;
            let dir_mode = std::fs::metadata(dir.join("apps")).unwrap().permissions().mode() & 0o777;
            assert_eq!(file_mode, 0o600);
            assert_eq!(dir_mode, 0o700);
        }

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[cfg(unix)]
    #[test]
    fn child_receives_eof_and_is_reaped_before_deadline() {
        let mut child = Command::new("/bin/sh")
            .args(["-c", "read -r value; exit 0"])
            .stdin(Stdio::piped())
            .spawn()
            .unwrap();
        assert!(finish_child(&mut child, Duration::from_secs(1)).unwrap());
        assert!(child.try_wait().unwrap().unwrap().success());
    }

    #[cfg(unix)]
    #[test]
    fn worker_dispatches_wc_events_and_revokes_bindings_on_pair_change_after_unlocking_state() {
        use std::os::unix::net::UnixStream;

        let dir = std::env::temp_dir().join(format!(
            "watch-worker-wc-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let sock = dir.join("run/wc.sock");
        let pair_a = "11111111-1111-4111-8111-111111111111";
        let pair_b = "99999999-9999-4999-8999-999999999999";
        let epoch = "22222222-2222-4222-8222-222222222222";
        let hal_input = Arc::new(Mutex::new(None));

        let wc = WatchConnectivityService::start_with_unix_path(
            dir.clone(),
            sock.clone(),
            hal_input,
            Some(pair_a.into()),
        );
        let (_rec, tok) = wc.approve(pair_a, "Worker Test", "com.example.WorkerWatch").unwrap();
        assert!(dir.join("wc/bindings.json").is_file());

        let mut client = UnixStream::connect(&sock).unwrap();
        client.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        writeln!(client, r#"{{"op":"auth","token":"{tok}"}}"#).unwrap();
        let mut reader = BufReader::new(client.try_clone().unwrap());
        let mut ack = String::new();
        reader.read_line(&mut ack).unwrap();
        assert!(ack.contains("\"ok\":true"));

        let state = Arc::new(Mutex::new(State {
            epoch: 3,
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair_a.into()),
            transport_epoch: Some(epoch.into()),
            ..State::default()
        }));
        let ev_line = format!(
            "DESKTOP_WC_EVENT_V1:{}\n",
            serde_json::json!({
                "version": 1,
                "pair": pair_a,
                "epoch": epoch,
                "eventId": "33333333-3333-4333-8333-333333333333",
                "communicationId": "com.example.WorkerWatch",
                "channel": "message",
                "payloadB64": "e30=",
                "observedAt": 1_766_720_000_000i64
            })
        );
        read_events(
            Cursor::new(ev_line.into_bytes()),
            Arc::clone(&state),
            3,
            dir.clone(),
            Some(Arc::clone(&wc)),
        );

        let mut ev = String::new();
        reader.read_line(&mut ev).unwrap();
        assert!(ev.contains("\"communicationId\":\"com.example.WorkerWatch\""));

        // Now reset state back to OPERATIONAL on a new epoch and observe pair-ID change.
        {
            let mut st = state.lock().unwrap();
            st.epoch = 4;
            st.phase = "OPERATIONAL".into();
            st.ready = true;
            st.verified = true;
            st.pair_id = Some(pair_a.into());
        }
        read_events(
            Cursor::new(format!("LINUX_PAIR_ID_V1:{pair_b}\n").into_bytes()),
            Arc::clone(&state),
            4,
            dir.clone(),
            Some(Arc::clone(&wc)),
        );
        assert!(!dir.join("wc/bindings.json").exists(), "pair change must purge old bindings");
        let mut after = String::new();
        assert_eq!(reader.read_line(&mut after).unwrap_or(0), 0, "client disconnected on pair change");

        wc.shutdown();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[cfg(unix)]
    #[test]
    fn child_ignoring_input_is_killed_and_reaped() {
        let mut child = Command::new("/bin/sleep")
            .arg("30")
            .stdin(Stdio::piped())
            .spawn()
            .unwrap();
        assert!(!finish_child(&mut child, Duration::from_millis(10)).unwrap());
        assert!(child.try_wait().unwrap().is_some());
    }

    #[test]
    fn read_account_events_accepts_regardless_of_watch_phase_and_eof_never_fails_watch() {
        for phase in ["IDLE", "FAILED", "DISCONNECTING", "OPERATIONAL"] {
            let state = Arc::new(Mutex::new(State {
                epoch: 2,
                phase: phase.into(),
                ready: phase == "OPERATIONAL",
                error: (phase == "FAILED").then(|| "earlier watch error".into()),
                ..State::default()
            }));
            let account_epoch = Arc::new(AtomicU64::new(7));
            let payload = serde_json::json!({
                "version": 1,
                "revision": 3,
                "updatedAtMs": 1_766_800_000_000i64,
                "phase": "SIGNED_IN",
                "signedIn": true,
                "authType": "hsa2",
                "anisetteMode": "companion_proxied",
                "companionAnisetteConfigured": true,
                "hasPet": true,
                "hasPlt": true,
                "hasIdmsData": true,
                "hasPassbookAuth": false,
                "serviceTokenNames": ["com.apple.gs.idms.pet", "com.apple.gs.idms.plt"],
                "trustedDeviceChallengeSent": false,
                "trustedPhones": []
            });
            let line = format!("DESKTOP_APPLE_ACCOUNT_V1:{payload}\n");
            read_account_events(
                Cursor::new(line.into_bytes()),
                Arc::clone(&state),
                Arc::clone(&account_epoch),
                7,
            );
            let st = state.lock().unwrap();
            assert_eq!(st.phase, phase, "account EOF must not mutate Watch phase");
            assert_eq!(st.ready, phase == "OPERATIONAL");
            assert_eq!(
                st.error.as_deref(),
                (phase == "FAILED").then_some("earlier watch error")
            );
            assert!(st.journal.is_empty());
            assert_eq!(st.apple_account_revision, Some(3));
            assert_eq!(st.apple_account_updated_at, Some(1_766_800_000_000));
            assert_eq!(st.apple_account_phase.as_deref(), Some("SIGNED_IN"));
            assert!(st.apple_account_signed_in);
        }
    }

    #[test]
    fn read_account_events_enforces_secret_fence_and_stale_epoch_without_failing_watch() {
        let state = Arc::new(Mutex::new(State {
            epoch: 3,
            phase: "OPERATIONAL".into(),
            ready: true,
            ..State::default()
        }));
        let account_epoch = Arc::new(AtomicU64::new(10));

        // Secret fence line stops reader cleanly without failing Watch or journaling.
        for secret in [
            "DESKTOP_APPLE_ACCOUNT_SEND_V1:QVdBMQ==\n",
            "BRIDGE_WATCH_ANISETTE_MATERIAL_V1:secret\n",
            "BRIDGE_WATCH_ACCOUNT_SYNC_SEND_V1:secret\n",
        ] {
            read_account_events(
                Cursor::new(secret.as_bytes()),
                Arc::clone(&state),
                Arc::clone(&account_epoch),
                10,
            );
            let st = state.lock().unwrap();
            assert_eq!(st.phase, "OPERATIONAL");
            assert!(st.ready);
            assert!(st.error.is_none());
            assert!(st.journal.is_empty());
            assert!(st.apple_account.is_none());
        }

        // Stale account_epoch cannot update state.
        let payload = serde_json::json!({
            "version": 1,
            "revision": 1,
            "updatedAtMs": 1_766_800_000_000i64,
            "phase": "SIGNED_IN",
            "signedIn": true,
            "companionAnisetteConfigured": false,
            "hasPet": false,
            "hasPlt": false,
            "hasIdmsData": false,
            "hasPassbookAuth": false,
            "serviceTokenNames": [],
            "trustedDeviceChallengeSent": false,
            "trustedPhones": []
        });
        read_account_events(
            Cursor::new(format!("DESKTOP_APPLE_ACCOUNT_V1:{payload}\n").into_bytes()),
            Arc::clone(&state),
            Arc::clone(&account_epoch),
            9,
        );
        assert!(state.lock().unwrap().apple_account.is_none());
    }
}
