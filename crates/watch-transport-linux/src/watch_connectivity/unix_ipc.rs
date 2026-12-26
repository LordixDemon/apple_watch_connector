//! Unix domain socket listener and multi-client JSON-lines IPC loop for WatchConnectivity.

use super::{
    ClientHandle, SlidingRateLimiter, WC_AUTH_LINE_MAX_BYTES, WC_AUTH_TIMEOUT,
    WC_CLIENT_EVENT_QUEUE_CAP, WC_MAX_CLIENTS, WC_MAX_IPC_LINE_BYTES, WatchConnectivityService,
};
use serde_json::json;
use std::{
    io::{self, BufRead, Read, Write},
    net::Shutdown,
    os::unix::{
        fs::{DirBuilderExt, PermissionsExt},
        net::{UnixListener, UnixStream},
    },
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    time::Duration,
};
use zeroize::Zeroize;

impl WatchConnectivityService {
    pub(super) fn start_unix_listener(self: &Arc<Self>, socket_path: PathBuf) {
        let listener = match bind_unix_socket(&socket_path) {
            Ok(l) => l,
            Err(_) => return,
        };
        if listener.set_nonblocking(true).is_err() {
            let _ = std::fs::remove_file(&socket_path);
            return;
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = Some(socket_path.to_string_lossy().into_owned());
        }
        if let Ok(mut bound) = self.bound_socket_path.lock() {
            *bound = Some(socket_path);
        }
        let service = Arc::clone(self);
        let handle = std::thread::Builder::new()
            .name("watch-wc-ipc".into())
            .spawn(move || {
                service.unix_accept_loop(listener);
            });
        if let Ok(handle) = handle
            && let Ok(mut guard) = self.listener_thread.lock()
        {
            *guard = Some(handle);
        }
    }

    fn unix_accept_loop(self: Arc<Self>, listener: UnixListener) {
        while !self.shutdown_flag.load(Ordering::Acquire) {
            match listener.accept() {
                Ok((stream, _)) => {
                    let svc = Arc::clone(&self);
                    let _ = std::thread::Builder::new()
                        .name("watch-wc-client".into())
                        .spawn(move || {
                            svc.handle_unix_client(stream);
                        });
                }
                Err(err) if err.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(20));
                }
                Err(_) => {
                    if self.shutdown_flag.load(Ordering::Acquire) {
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(50));
                }
            }
        }
    }

    fn handle_unix_client(self: Arc<Self>, stream: UnixStream) {
        let _ = stream.set_nonblocking(false);
        let _ = stream.set_read_timeout(Some(WC_AUTH_TIMEOUT));
        let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
        let Ok(mut writer_init) = stream.try_clone() else {
            return;
        };
        let mut reader = io::BufReader::new(&stream);
        let mut auth_line = String::new();
        let read_auth = read_bounded_line(&mut reader, WC_AUTH_LINE_MAX_BYTES, &mut auth_line);
        if read_auth.is_err() {
            auth_line.zeroize();
            let _ = writer_init.write_all(b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n");
            let _ = stream.shutdown(Shutdown::Both);
            return;
        }
        let binding = match self.authenticate_handshake(&mut auth_line) {
            Ok(b) => b,
            Err(code) => {
                let _ = writer_init
                    .write_all(format!("{}\n", json!({"ok": false, "error": code})).as_bytes());
                let _ = stream.shutdown(Shutdown::Both);
                return;
            }
        };

        let (tx, rx) = mpsc::sync_channel::<String>(WC_CLIENT_EVENT_QUEUE_CAP);
        let client_id = self.next_client_id.fetch_add(1, Ordering::Relaxed);
        let close_stream = match stream.try_clone() {
            Ok(s) => s,
            Err(_) => return,
        };
        let handle = Arc::new(ClientHandle {
            id: client_id,
            binding_id: binding.binding_id.clone(),
            pair_id: binding.pair_id.clone(),
            watch_app_bundle_id: binding.watch_app_bundle_id.clone(),
            tx,
            disconnected: AtomicBool::new(false),
            close_fn: Mutex::new(Some(Box::new(move || {
                let _ = close_stream.shutdown(Shutdown::Both);
            }))),
        });

        let registered = if let Ok(mut clients) = self.clients.lock() {
            clients.retain(|c| !c.disconnected.load(Ordering::Acquire));
            if clients.len() >= WC_MAX_CLIENTS {
                false
            } else {
                clients.push(Arc::clone(&handle));
                true
            }
        } else {
            false
        };
        if !registered {
            let _ = writer_init.write_all(b"{\"ok\":false,\"error\":\"TOO_MANY_CLIENTS\"}\n");
            let _ = stream.shutdown(Shutdown::Both);
            return;
        }

        let resources_dir = self.pair_resources_dir_string(&binding.pair_id);
        let auth_ack = json!({
            "ok": true,
            "op": "auth",
            "bindingId": binding.binding_id,
            "watchAppBundleId": binding.watch_app_bundle_id,
            "pairId": binding.pair_id,
            "resourcesDir": resources_dir,
        })
        .to_string()
            + "\n";
        if handle.tx.try_send(auth_ack).is_err() {
            self.remove_client(client_id);
            handle.disconnect();
            return;
        }

        let writer_handle_ref = Arc::clone(&handle);
        let writer_thread = std::thread::Builder::new()
            .name("watch-wc-writer".into())
            .spawn(move || {
                while let Ok(msg) = rx.recv() {
                    if writer_handle_ref.disconnected.load(Ordering::Acquire) {
                        break;
                    }
                    if writer_init.write_all(msg.as_bytes()).is_err()
                        || writer_init.flush().is_err()
                    {
                        writer_handle_ref.disconnect();
                        break;
                    }
                }
            });

        let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
        let mut limiter = SlidingRateLimiter::new();
        let mut line_buf = String::new();
        let mut pending = Vec::<u8>::new();
        let mut read_chunk = [0u8; 4096];
        while !self.shutdown_flag.load(Ordering::Acquire)
            && !handle.disconnected.load(Ordering::Acquire)
        {
            match reader.read(&mut read_chunk) {
                Ok(0) => break,
                Ok(n) => {
                    if pending.len().saturating_add(n) > WC_MAX_IPC_LINE_BYTES + 1 {
                        let _ = handle
                            .tx
                            .try_send("{\"ok\":false,\"error\":\"LINE_TOO_LARGE\"}\n".into());
                        break;
                    }
                    pending.extend_from_slice(&read_chunk[..n]);
                    while let Some(pos) = pending.iter().position(|&b| b == b'\n') {
                        let raw_bytes: Vec<u8> = pending.drain(..=pos).collect();
                        line_buf.clear();
                        match std::str::from_utf8(&raw_bytes) {
                            Ok(s) => line_buf.push_str(s),
                            Err(_) => {
                                let _ = handle
                                    .tx
                                    .try_send("{\"ok\":false,\"error\":\"INVALID_UTF8\"}\n".into());
                                handle.disconnect();
                                break;
                            }
                        }
                        let resp =
                            self.handle_authenticated_request(&binding, &line_buf, &mut limiter);
                        let resp_line = format!("{resp}\n");
                        if handle.tx.try_send(resp_line).is_err() {
                            handle.disconnect();
                            break;
                        }
                    }
                }
                Err(err)
                    if err.kind() == io::ErrorKind::WouldBlock
                        || err.kind() == io::ErrorKind::TimedOut =>
                {
                    continue;
                }
                Err(_) => break,
            }
        }
        read_chunk.zeroize();
        pending.zeroize();
        line_buf.zeroize();
        self.remove_client(client_id);
        handle.disconnect();
        drop(handle);
        if let Ok(wt) = writer_thread {
            let _ = wt.join();
        }
    }
}

pub(super) fn default_unix_socket_path() -> Option<PathBuf> {
    if let Some(override_path) = std::env::var_os("AW_WC_SOCKET_PATH") {
        if override_path.is_empty() {
            return None;
        }
        return Some(PathBuf::from(override_path));
    }
    let runtime = std::env::var_os("XDG_RUNTIME_DIR")?;
    if runtime.is_empty() {
        return None;
    }
    Some(PathBuf::from(runtime).join("watch-companion/wc.sock"))
}

fn bind_unix_socket(path: &Path) -> io::Result<UnixListener> {
    if let Some(dir) = path.parent() {
        if let Ok(meta) = std::fs::symlink_metadata(dir)
            && (meta.file_type().is_symlink() || !meta.is_dir())
        {
            return Err(io::Error::other("wc socket parent is not a real directory"));
        }
        std::fs::DirBuilder::new()
            .recursive(true)
            .mode(0o700)
            .create(dir)?;
        std::fs::set_permissions(dir, std::fs::Permissions::from_mode(0o700))?;
    }
    if let Ok(meta) = std::fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return Err(io::Error::other("wc socket path is a symlink"));
        }
        if UnixStream::connect(path).is_ok() {
            return Err(io::Error::new(
                io::ErrorKind::AddrInUse,
                "another companion owns wc.sock",
            ));
        }
        std::fs::remove_file(path)?;
    }
    let listener = UnixListener::bind(path)?;
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    Ok(listener)
}

fn read_bounded_line(
    reader: &mut impl BufRead,
    max_bytes: usize,
    out: &mut String,
) -> io::Result<()> {
    let mut raw = Vec::new();
    let n = reader
        .by_ref()
        .take((max_bytes + 1) as u64)
        .read_until(b'\n', &mut raw)?;
    if n == 0 || raw.len() > max_bytes || raw.last() != Some(&b'\n') {
        raw.zeroize();
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid line"));
    }
    match std::str::from_utf8(&raw) {
        Ok(s) => {
            out.push_str(s);
            raw.zeroize();
            Ok(())
        }
        Err(_) => {
            raw.zeroize();
            Err(io::Error::new(io::ErrorKind::InvalidData, "invalid utf8"))
        }
    }
}
