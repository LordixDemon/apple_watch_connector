//! Bounded event input and deterministic child-process cleanup.
use crate::state::State;
use std::{
    io::{self, BufRead, BufReader, Read},
    process::Child,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

const MAX_LINE: usize = 512 * 1024;
// Up to 512 KiB of face JSON, 256 KiB of catalog JSON plus escaping and metadata.
const MAX_FACE_LINE: usize = 2 * 1024 * 1024;

pub(crate) fn read_events(output: impl Read, state: Arc<Mutex<State>>, epoch: u64) {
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
        let Ok(mut state) = state.lock() else {
            return;
        };
        if state.epoch != epoch {
            return;
        }
        if ["DISCONNECTING", "FAILED"].contains(&state.phase.as_str()) {
            return;
        }
        match line {
            Ok(line) => state.observe(line.trim_end()),
            Err(reason) => state.fail(reason),
        }
        if state.phase == "FAILED" {
            return;
        }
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
            read_events(Cursor::new(bytes), Arc::clone(&state), 4);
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
            read_events(Cursor::new(b""), Arc::clone(&state), 0);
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
        read_events(Cursor::new(make_line(MAX_FACE_LINE + 1)), Arc::clone(&state), 8);
        let state = state.lock().unwrap();
        assert_eq!(state.phase, "FAILED");
        assert!(!state.ready);
        assert!(!state.ids_ready);
        assert!(state.face_list.is_none());
        assert_eq!(state.error.as_deref(), Some("Protocol event exceeded limit"));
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
    fn child_ignoring_input_is_killed_and_reaped() {
        let mut child = Command::new("/bin/sleep")
            .arg("30")
            .stdin(Stdio::piped())
            .spawn()
            .unwrap();
        assert!(!finish_child(&mut child, Duration::from_millis(10)).unwrap());
        assert!(child.try_wait().unwrap().is_some());
    }
}
