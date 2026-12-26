//! Windows overlapped Named Pipe listener and multi-client IPC loop with
//! current-user-only SDDL DACL for WatchConnectivity.

use super::{
    ClientHandle, SlidingRateLimiter, WC_AUTH_LINE_MAX_BYTES, WC_AUTH_TIMEOUT,
    WC_CLIENT_EVENT_QUEUE_CAP, WC_MAX_CLIENTS, WC_MAX_IPC_LINE_BYTES, WatchConnectivityService,
    store::{build_windows_pipe_name, build_windows_pipe_sddl, is_valid_windows_sid},
};
use serde_json::json;
use std::{
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    time::{Duration, Instant},
};
use zeroize::Zeroize;

impl WatchConnectivityService {
    pub(super) fn start_windows_pipe_listener(self: &Arc<Self>) {
        use windows::Win32::System::Threading::CreateEventW;

        let Some(user_sid) = current_windows_user_sid() else {
            return;
        };
        let Some(pipe_name) = build_windows_pipe_name(&user_sid) else {
            return;
        };
        let Some(sddl) = build_windows_pipe_sddl(&user_sid) else {
            return;
        };
        let Ok(shutdown_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
            return;
        };
        // Verify initial instance with FILE_FLAG_FIRST_PIPE_INSTANCE before spawning loop
        // to fail closed against local pipe squatting.
        let Ok(first_pipe) = create_windows_named_pipe(&pipe_name, &sddl, true) else {
            unsafe {
                let _ = windows::Win32::Foundation::CloseHandle(shutdown_event);
            }
            return;
        };
        if let Ok(mut guard) = self.win_shutdown_event.lock() {
            *guard = Some(shutdown_event.0 as usize);
        }
        if let Ok(mut ep) = self.endpoint.lock() {
            *ep = Some(pipe_name.clone());
        }
        let service = Arc::clone(self);
        let shutdown_raw = shutdown_event.0 as usize;
        let first_pipe_raw = first_pipe.0 as usize;
        let handle = std::thread::Builder::new()
            .name("watch-wc-winpipe".into())
            .spawn(move || {
                service.windows_accept_loop(pipe_name, sddl, first_pipe_raw, shutdown_raw);
            });
        if let Ok(handle) = handle
            && let Ok(mut guard) = self.listener_thread.lock()
        {
            *guard = Some(handle);
        }
    }

    fn windows_accept_loop(
        self: Arc<Self>,
        pipe_name: String,
        sddl: String,
        initial_pipe_raw: usize,
        shutdown_event_raw: usize,
    ) {
        use windows::Win32::{
            Foundation::{
                CloseHandle, ERROR_IO_PENDING, ERROR_PIPE_CONNECTED, GetLastError, HANDLE,
                WAIT_OBJECT_0,
            },
            System::{
                IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
                Pipes::ConnectNamedPipe,
                Threading::{CreateEventW, INFINITE, WaitForMultipleObjects},
            },
        };

        let shutdown_event = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
        let mut next_pipe = Some(HANDLE(initial_pipe_raw as *mut std::ffi::c_void));

        while !self.shutdown_flag.load(Ordering::Acquire) {
            let pipe = match next_pipe.take() {
                Some(p) => p,
                None => match create_windows_named_pipe(&pipe_name, &sddl, false) {
                    Ok(p) => p,
                    Err(_) => {
                        std::thread::sleep(Duration::from_millis(50));
                        continue;
                    }
                },
            };
            let Ok(connect_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
                unsafe {
                    let _ = CloseHandle(pipe);
                }
                break;
            };
            let mut overlapped = OVERLAPPED {
                hEvent: connect_event,
                ..Default::default()
            };
            let connected = unsafe {
                match ConnectNamedPipe(pipe, Some(&mut overlapped)) {
                    Ok(()) => true,
                    Err(_) => {
                        let err = GetLastError();
                        if err == ERROR_PIPE_CONNECTED {
                            true
                        } else if err == ERROR_IO_PENDING {
                            let handles = [shutdown_event, connect_event];
                            let wait = WaitForMultipleObjects(&handles, false, INFINITE);
                            if wait.0 == WAIT_OBJECT_0.0 + 1 {
                                let mut transferred = 0u32;
                                GetOverlappedResult(pipe, &overlapped, &mut transferred, false)
                                    .is_ok()
                            } else {
                                let _ = CancelIoEx(pipe, Some(&overlapped));
                                let mut transferred = 0u32;
                                let _ =
                                    GetOverlappedResult(pipe, &overlapped, &mut transferred, true);
                                false
                            }
                        } else {
                            false
                        }
                    }
                }
            };
            unsafe {
                let _ = CloseHandle(connect_event);
            }
            if !connected || self.shutdown_flag.load(Ordering::Acquire) {
                unsafe {
                    let _ = CloseHandle(pipe);
                }
                if self.shutdown_flag.load(Ordering::Acquire) {
                    break;
                }
                continue;
            }
            let svc = Arc::clone(&self);
            let pipe_raw = pipe.0 as usize;
            match std::thread::Builder::new()
                .name("watch-wc-winclient".into())
                .spawn(move || {
                    svc.handle_windows_client(pipe_raw, shutdown_event_raw);
                }) {
                Ok(client_handle) => {
                    if let Ok(mut threads) = self.win_client_threads.lock() {
                        threads.retain(|h| !h.is_finished());
                        threads.push(client_handle);
                    }
                }
                Err(_) => unsafe {
                    let _ = CloseHandle(pipe);
                },
            }
        }
        if let Some(leftover) = next_pipe {
            unsafe {
                let _ = CloseHandle(leftover);
            }
        }
    }

    fn handle_windows_client(self: Arc<Self>, pipe_raw: usize, shutdown_event_raw: usize) {
        use windows::Win32::{
            Foundation::{CloseHandle, HANDLE},
            System::{
                IO::CancelIoEx,
                Pipes::DisconnectNamedPipe,
                Threading::{CreateEventW, SetEvent},
            },
        };

        let pipe = HANDLE(pipe_raw as *mut std::ffi::c_void);
        let shutdown_event = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
        let Ok(client_cancel_event) = (unsafe { CreateEventW(None, true, false, None) }) else {
            unsafe {
                let _ = DisconnectNamedPipe(pipe);
                let _ = CloseHandle(pipe);
            }
            return;
        };
        let cancel_raw = client_cancel_event.0 as usize;
        let live_handles: Arc<Mutex<Option<(usize, usize)>>> =
            Arc::new(Mutex::new(Some((pipe_raw, cancel_raw))));

        let mut auth_buf = Vec::new();
        let auth_deadline = Instant::now() + WC_AUTH_TIMEOUT;
        let mut auth_line = loop {
            if self.shutdown_flag.load(Ordering::Acquire) {
                auth_buf.zeroize();
                close_win_client_handles(&live_handles);
                return;
            }
            let now = Instant::now();
            if now >= auth_deadline {
                auth_buf.zeroize();
                let _ = win_pipe_write_all(
                    pipe,
                    b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n",
                    shutdown_event,
                    client_cancel_event,
                    2000,
                );
                close_win_client_handles(&live_handles);
                return;
            }
            let wait_ms = auth_deadline
                .saturating_duration_since(now)
                .as_millis()
                .clamp(1, u128::from(u32::MAX)) as u32;
            match win_pipe_read_line(
                pipe,
                &mut auth_buf,
                WC_AUTH_LINE_MAX_BYTES,
                shutdown_event,
                client_cancel_event,
                wait_ms,
            ) {
                Ok(Some(line)) => break line,
                Ok(None) => continue,
                Err(_) => {
                    auth_buf.zeroize();
                    let _ = win_pipe_write_all(
                        pipe,
                        b"{\"ok\":false,\"error\":\"AUTH_TIMEOUT\"}\n",
                        shutdown_event,
                        client_cancel_event,
                        2000,
                    );
                    close_win_client_handles(&live_handles);
                    return;
                }
            }
        };
        let binding = match self.authenticate_handshake(&mut auth_line) {
            Ok(b) => b,
            Err(code) => {
                let msg = format!("{}\n", json!({"ok": false, "error": code}));
                let _ = win_pipe_write_all(
                    pipe,
                    msg.as_bytes(),
                    shutdown_event,
                    client_cancel_event,
                    2000,
                );
                auth_buf.zeroize();
                close_win_client_handles(&live_handles);
                return;
            }
        };

        let (tx, rx) = mpsc::sync_channel::<String>(WC_CLIENT_EVENT_QUEUE_CAP);
        let client_id = self.next_client_id.fetch_add(1, Ordering::Relaxed);
        let close_handles = Arc::clone(&live_handles);
        let handle = Arc::new(ClientHandle {
            id: client_id,
            binding_id: binding.binding_id.clone(),
            pair_id: binding.pair_id.clone(),
            watch_app_bundle_id: binding.watch_app_bundle_id.clone(),
            tx,
            disconnected: AtomicBool::new(false),
            close_fn: Mutex::new(Some(Box::new(move || {
                if let Ok(guard) = close_handles.lock()
                    && let Some((p_raw, c_raw)) = *guard
                {
                    unsafe {
                        let _ = SetEvent(HANDLE(c_raw as *mut std::ffi::c_void));
                        let _ = CancelIoEx(HANDLE(p_raw as *mut std::ffi::c_void), None);
                    }
                }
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
            let _ = win_pipe_write_all(
                pipe,
                b"{\"ok\":false,\"error\":\"TOO_MANY_CLIENTS\"}\n",
                shutdown_event,
                client_cancel_event,
                2000,
            );
            auth_buf.zeroize();
            close_win_client_handles(&live_handles);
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
        let _ = handle.tx.try_send(auth_ack);

        let writer_handle_ref = Arc::clone(&handle);
        let writer_thread = std::thread::Builder::new()
            .name("watch-wc-winwriter".into())
            .spawn(move || {
                let p = HANDLE(pipe_raw as *mut std::ffi::c_void);
                let s_ev = HANDLE(shutdown_event_raw as *mut std::ffi::c_void);
                let c_ev = HANDLE(cancel_raw as *mut std::ffi::c_void);
                while let Ok(msg) = rx.recv() {
                    if writer_handle_ref.disconnected.load(Ordering::Acquire) {
                        break;
                    }
                    if win_pipe_write_all(p, msg.as_bytes(), s_ev, c_ev, 2000).is_err() {
                        writer_handle_ref.disconnect();
                        break;
                    }
                }
            });

        let mut limiter = SlidingRateLimiter::new();
        while !self.shutdown_flag.load(Ordering::Acquire)
            && !handle.disconnected.load(Ordering::Acquire)
        {
            match win_pipe_read_line(
                pipe,
                &mut auth_buf,
                WC_MAX_IPC_LINE_BYTES,
                shutdown_event,
                client_cancel_event,
                250,
            ) {
                Ok(Some(mut line)) => {
                    let resp = self.handle_authenticated_request(&binding, &line, &mut limiter);
                    line.zeroize();
                    let resp_line = format!("{resp}\n");
                    if handle.tx.try_send(resp_line).is_err() {
                        handle.disconnect();
                        break;
                    }
                }
                Ok(None) => continue,
                Err(_) => break,
            }
        }
        auth_buf.zeroize();
        self.remove_client(client_id);
        handle.disconnect();
        drop(handle);
        if let Ok(wt) = writer_thread {
            let _ = wt.join();
        }
        close_win_client_handles(&live_handles);
    }
}

fn current_windows_user_sid() -> Option<String> {
    use windows::{
        Win32::{
            Foundation::{CloseHandle, HANDLE, HLOCAL, LocalFree},
            Security::{
                Authorization::ConvertSidToStringSidW, GetTokenInformation, TOKEN_QUERY,
                TOKEN_USER, TokenUser,
            },
            System::Threading::{GetCurrentProcess, OpenProcessToken},
        },
        core::PWSTR,
    };

    unsafe {
        let mut token = HANDLE::default();
        OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token).ok()?;
        let mut needed = 0u32;
        let _ = GetTokenInformation(token, TokenUser, None, 0, &mut needed);
        if needed == 0 || needed > 64 * 1024 {
            let _ = CloseHandle(token);
            return None;
        }
        let mut buf = vec![0u8; needed as usize];
        let info_ok = GetTokenInformation(
            token,
            TokenUser,
            Some(buf.as_mut_ptr().cast()),
            needed,
            &mut needed,
        )
        .is_ok();
        let _ = CloseHandle(token);
        if !info_ok {
            return None;
        }
        let token_user = &*(buf.as_ptr().cast::<TOKEN_USER>());
        let mut sid_pwstr = PWSTR::null();
        if ConvertSidToStringSidW(token_user.User.Sid, &mut sid_pwstr).is_err()
            || sid_pwstr.is_null()
        {
            return None;
        }
        let mut len = 0usize;
        while len < 256 && *sid_pwstr.0.add(len) != 0 {
            len += 1;
        }
        let slice = std::slice::from_raw_parts(sid_pwstr.0, len);
        let sid_string = String::from_utf16(slice).ok();
        let _ = LocalFree(Some(HLOCAL(sid_pwstr.0.cast())));
        sid_string.filter(|s| is_valid_windows_sid(s))
    }
}

fn create_windows_named_pipe(
    pipe_name: &str,
    sddl: &str,
    first_instance: bool,
) -> Result<windows::Win32::Foundation::HANDLE, ()> {
    use windows::{
        Win32::{
            Foundation::{HLOCAL, INVALID_HANDLE_VALUE, LocalFree},
            Security::{
                Authorization::{
                    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
                },
                PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES,
            },
            Storage::FileSystem::{
                FILE_FLAG_FIRST_PIPE_INSTANCE, FILE_FLAG_OVERLAPPED, PIPE_ACCESS_DUPLEX,
            },
            System::Pipes::{
                CreateNamedPipeW, PIPE_READMODE_BYTE, PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE,
                PIPE_UNLIMITED_INSTANCES, PIPE_WAIT,
            },
        },
        core::PCWSTR,
    };

    let pipe_wide: Vec<u16> = pipe_name.encode_utf16().chain(std::iter::once(0)).collect();
    let sddl_wide: Vec<u16> = sddl.encode_utf16().chain(std::iter::once(0)).collect();
    let mut sd = PSECURITY_DESCRIPTOR::default();
    unsafe {
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            PCWSTR(sddl_wide.as_ptr()),
            SDDL_REVISION_1,
            &mut sd,
            None,
        )
        .is_err()
            || sd.0.is_null()
        {
            return Err(());
        }
        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: sd.0,
            bInheritHandle: false.into(),
        };
        let mut open_mode = PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED;
        if first_instance {
            open_mode |= FILE_FLAG_FIRST_PIPE_INSTANCE;
        }
        let pipe_mode =
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS;
        let handle = CreateNamedPipeW(
            PCWSTR(pipe_wide.as_ptr()),
            open_mode,
            pipe_mode,
            PIPE_UNLIMITED_INSTANCES,
            65536,
            65536,
            0,
            Some(&sa),
        );
        let _ = LocalFree(Some(HLOCAL(sd.0)));
        if handle == INVALID_HANDLE_VALUE {
            Err(())
        } else {
            Ok(handle)
        }
    }
}

fn close_win_client_handles(live_handles: &Mutex<Option<(usize, usize)>>) {
    use windows::Win32::{
        Foundation::{CloseHandle, HANDLE},
        System::Pipes::DisconnectNamedPipe,
    };

    if let Ok(mut guard) = live_handles.lock()
        && let Some((p_raw, c_raw)) = guard.take()
    {
        unsafe {
            let _ = DisconnectNamedPipe(HANDLE(p_raw as *mut std::ffi::c_void));
            let _ = CloseHandle(HANDLE(p_raw as *mut std::ffi::c_void));
            let _ = CloseHandle(HANDLE(c_raw as *mut std::ffi::c_void));
        }
    }
}

fn win_pipe_read_line(
    pipe: windows::Win32::Foundation::HANDLE,
    pending: &mut Vec<u8>,
    max_bytes: usize,
    shutdown_event: windows::Win32::Foundation::HANDLE,
    cancel_event: windows::Win32::Foundation::HANDLE,
    timeout_ms: u32,
) -> Result<Option<String>, ()> {
    use windows::Win32::{
        Foundation::{CloseHandle, ERROR_IO_PENDING, GetLastError, WAIT_OBJECT_0, WAIT_TIMEOUT},
        Storage::FileSystem::ReadFile,
        System::{
            IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
            Threading::{CreateEventW, WaitForMultipleObjects},
        },
    };

    if let Some(pos) = pending.iter().position(|&b| b == b'\n') {
        let raw: Vec<u8> = pending.drain(..=pos).collect();
        return String::from_utf8(raw).map(Some).map_err(|_| ());
    }
    let io_event = unsafe { CreateEventW(None, true, false, None) }.map_err(|_| ())?;
    let mut overlapped = OVERLAPPED {
        hEvent: io_event,
        ..Default::default()
    };
    let mut chunk = [0u8; 4096];
    let mut read_len = 0u32;
    let res = unsafe {
        match ReadFile(pipe, Some(&mut chunk), None, Some(&mut overlapped)) {
            Ok(()) => GetOverlappedResult(pipe, &overlapped, &mut read_len, false).map(|()| true),
            Err(_) => {
                if GetLastError() == ERROR_IO_PENDING {
                    let handles = [shutdown_event, cancel_event, io_event];
                    let wait = WaitForMultipleObjects(&handles, false, timeout_ms);
                    if wait.0 == WAIT_OBJECT_0.0 + 2 {
                        GetOverlappedResult(pipe, &overlapped, &mut read_len, false).map(|()| true)
                    } else if wait == WAIT_TIMEOUT {
                        let _ = CancelIoEx(pipe, Some(&overlapped));
                        match GetOverlappedResult(pipe, &overlapped, &mut read_len, true) {
                            Ok(()) if read_len > 0 => Ok(true),
                            Ok(()) => Err(windows::core::Error::from_win32()),
                            Err(_) => Ok(false),
                        }
                    } else {
                        let _ = CancelIoEx(pipe, Some(&overlapped));
                        let mut canceled_len = 0u32;
                        let _ = GetOverlappedResult(pipe, &overlapped, &mut canceled_len, true);
                        Err(windows::core::Error::from_win32())
                    }
                } else {
                    Err(windows::core::Error::from_win32())
                }
            }
        }
    };
    unsafe {
        let _ = CloseHandle(io_event);
    }
    match res {
        Ok(false) => Ok(None),
        Ok(true) => {
            let n = read_len as usize;
            if n == 0 {
                return Err(());
            }
            if pending.len().saturating_add(n) > max_bytes + 1 {
                chunk.zeroize();
                return Err(());
            }
            pending.extend_from_slice(&chunk[..n]);
            chunk.zeroize();
            if let Some(pos) = pending.iter().position(|&b| b == b'\n') {
                let raw: Vec<u8> = pending.drain(..=pos).collect();
                String::from_utf8(raw).map(Some).map_err(|_| ())
            } else {
                Ok(None)
            }
        }
        Err(_) => {
            chunk.zeroize();
            Err(())
        }
    }
}

fn win_pipe_write_all(
    pipe: windows::Win32::Foundation::HANDLE,
    mut data: &[u8],
    shutdown_event: windows::Win32::Foundation::HANDLE,
    cancel_event: windows::Win32::Foundation::HANDLE,
    timeout_ms: u32,
) -> Result<(), ()> {
    use windows::Win32::{
        Foundation::{CloseHandle, ERROR_IO_PENDING, GetLastError, WAIT_OBJECT_0},
        Storage::FileSystem::WriteFile,
        System::{
            IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED},
            Threading::{CreateEventW, WaitForMultipleObjects},
        },
    };

    while !data.is_empty() {
        let io_event = unsafe { CreateEventW(None, true, false, None) }.map_err(|_| ())?;
        let mut overlapped = OVERLAPPED {
            hEvent: io_event,
            ..Default::default()
        };
        let mut written = 0u32;
        let ok = unsafe {
            match WriteFile(pipe, Some(data), None, Some(&mut overlapped)) {
                Ok(()) => GetOverlappedResult(pipe, &overlapped, &mut written, false).is_ok(),
                Err(_) => {
                    if GetLastError() == ERROR_IO_PENDING {
                        let handles = [shutdown_event, cancel_event, io_event];
                        let wait = WaitForMultipleObjects(&handles, false, timeout_ms);
                        if wait.0 == WAIT_OBJECT_0.0 + 2 {
                            GetOverlappedResult(pipe, &overlapped, &mut written, false).is_ok()
                        } else {
                            let _ = CancelIoEx(pipe, Some(&overlapped));
                            let mut canceled_written = 0u32;
                            let _ =
                                GetOverlappedResult(pipe, &overlapped, &mut canceled_written, true);
                            false
                        }
                    } else {
                        false
                    }
                }
            }
        };
        unsafe {
            let _ = CloseHandle(io_event);
        }
        if !ok || written == 0 {
            return Err(());
        }
        data = &data[written as usize..];
    }
    Ok(())
}
