use super::{
    SlidingRateLimiter, WC_MAX_BINDINGS, WatchConnectivityService,
    store::{
        WcAllowlistStore, build_windows_pipe_name, build_windows_pipe_sddl,
        constant_time_token_matches, is_valid_wc_bundle_id,
    },
};
use crate::state::valid_sha256_hex;
#[cfg(unix)]
use serde_json::{Value, json};
use std::{
    path::PathBuf,
    sync::{Arc, Mutex},
    time::{SystemTime, UNIX_EPOCH},
};

fn temp_dir(label: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!(
        "watch-wc-{label}-{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn bundle_id_rejects_com_apple_and_invalid_reverse_dns() {
    assert!(is_valid_wc_bundle_id("com.example.MyWatchApp"));
    assert!(is_valid_wc_bundle_id("org.test-app.watch-companion.v2"));
    for bad in [
        "",
        "singlelabel",
        ".leading.dot",
        "trailing.dot.",
        "double..dot",
        "com.apple",
        "com.apple.NanoClock",
        "COM.APPLE.WatchApp",
        "com.Apple.private.alloy.watchconnectivity",
        "com.example.bad_underscore",
        "com.example.space name",
    ] {
        assert!(!is_valid_wc_bundle_id(bad), "expected reject for {bad}");
    }
    let too_long = format!("com.example.{}", "a".repeat(175));
    assert!(!is_valid_wc_bundle_id(&too_long));
}

#[test]
fn windows_sddl_and_pipe_name_builders_validate_sid_strictly() {
    let sid = "S-1-5-21-3623811015-3361044348-30300820-1013";
    assert_eq!(
        build_windows_pipe_sddl(sid).as_deref(),
        Some("D:P(A;;GA;;;S-1-5-21-3623811015-3361044348-30300820-1013)")
    );
    assert_eq!(
        build_windows_pipe_name(sid).as_deref(),
        Some(r"\\.\pipe\watch-companion-wc-S-1-5-21-3623811015-3361044348-30300820-1013")
    );
    for bad in [
        "",
        "WD",
        "S-1-5",
        "S-2-5-21-1000",
        "S-1-5-21-1000)(A;;GA;;;WD",
        "S-1-5-21-abc",
    ] {
        assert!(build_windows_pipe_sddl(bad).is_none(), "expected reject {bad}");
        assert!(build_windows_pipe_name(bad).is_none(), "expected reject {bad}");
    }
}

#[test]
fn allowlist_store_uses_csprng_hashes_tokens_and_verifies_constant_time() {
    let dir = temp_dir("store");
    let pair = "11111111-1111-4111-8111-111111111111";
    let mut store = WcAllowlistStore::default();

    assert_eq!(
        store
            .approve(&dir, pair, "Bad", "com.apple.NanoMail")
            .unwrap_err(),
        "INVALID_BUNDLE_ID"
    );
    let (rec, token1) = store
        .approve(&dir, pair, "Demo Plugin", "com.example.DemoWatch")
        .unwrap();
    assert!(valid_sha256_hex(&token1));
    assert_ne!(rec.token_sha256, token1);
    assert!(constant_time_token_matches(&token1, &rec.token_sha256));
    assert!(!constant_time_token_matches(
        &"0".repeat(64),
        &rec.token_sha256
    ));

    // Plaintext token MUST NEVER appear in bindings.json on disk.
    let disk = std::fs::read_to_string(dir.join("wc/bindings.json")).unwrap();
    assert!(!disk.contains(&token1));
    assert!(disk.contains(&rec.token_sha256));

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let file_mode = std::fs::metadata(dir.join("wc/bindings.json"))
            .unwrap()
            .permissions()
            .mode()
            & 0o777;
        let dir_mode = std::fs::metadata(dir.join("wc"))
            .unwrap()
            .permissions()
            .mode()
            & 0o777;
        assert_eq!(file_mode, 0o600);
        assert_eq!(dir_mode, 0o700);
    }

    // Reload from disk and authenticate.
    let mut reloaded = WcAllowlistStore::default();
    assert_eq!(
        reloaded
            .authenticate(&dir, pair, &token1)
            .map(|r| r.binding_id),
        Some(rec.binding_id.clone())
    );

    // Token rotation invalidates old token and activates new token.
    let token2 = reloaded.rotate_token(&dir, pair, &rec.binding_id).unwrap();
    assert_ne!(token1, token2);
    assert!(reloaded.authenticate(&dir, pair, &token1).is_none());
    assert!(reloaded.authenticate(&dir, pair, &token2).is_some());

    // Max 32 bindings enforced.
    for i in 1..WC_MAX_BINDINGS {
        reloaded
            .approve(
                &dir,
                pair,
                &format!("Plugin {i}"),
                &format!("com.example.app{i}"),
            )
            .unwrap();
    }
    assert_eq!(
        reloaded
            .approve(&dir, pair, "Overflow", "com.example.overflow")
            .unwrap_err(),
        "MAX_BINDINGS_REACHED"
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[cfg(unix)]
#[test]
fn unix_ipc_auth_staging_rate_limit_event_routing_and_unpair_disconnect() {
    use std::io::{self, BufRead, Write};
    use std::os::unix::{fs::PermissionsExt, net::UnixStream};
    use std::process::{Command, Stdio};
    use std::time::Duration;

    let dir = temp_dir("ipc");
    let sock_path = dir.join("run/wc.sock");
    let hal_out = dir.join("hal-stdin.txt");
    let mut child = Command::new("/bin/sh")
        .args(["-c", &format!("cat > \"{}\"", hal_out.display())])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    let hal_input = Arc::new(Mutex::new(child.stdin.take()));
    let pair = "11111111-1111-4111-8111-111111111111";

    let svc = WatchConnectivityService::start_with_unix_path(
        dir.clone(),
        sock_path.clone(),
        Arc::clone(&hal_input),
        Some(pair.into()),
    );
    assert_eq!(
        svc.endpoint().as_deref(),
        Some(sock_path.to_string_lossy().as_ref())
    );
    assert_eq!(
        std::fs::metadata(&sock_path).unwrap().permissions().mode() & 0o777,
        0o600
    );
    assert_eq!(
        std::fs::metadata(sock_path.parent().unwrap())
            .unwrap()
            .permissions()
            .mode()
            & 0o777,
        0o700
    );

    let (rec_a, tok_a) = svc.approve(pair, "App A", "com.example.AppA").unwrap();
    let (_rec_b, tok_b) = svc.approve(pair, "App B", "com.example.AppB").unwrap();

    // 1. Wrong token rejected.
    {
        let mut bad = UnixStream::connect(&sock_path).unwrap();
        bad.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        writeln!(bad, r#"{{"op":"auth","token":"{}"}}"#, "0".repeat(64)).unwrap();
        let mut line = String::new();
        io::BufReader::new(&bad).read_line(&mut line).unwrap();
        let resp: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(resp["ok"], false);
        assert_eq!(resp["error"], "UNAUTHORIZED");
    }

    // 2. Connect client A and client B.
    let mut client_a = UnixStream::connect(&sock_path).unwrap();
    client_a
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    writeln!(client_a, r#"{{"op":"auth","token":"{tok_a}"}}"#).unwrap();
    let mut reader_a = io::BufReader::new(client_a.try_clone().unwrap());
    let mut line = String::new();
    reader_a.read_line(&mut line).unwrap();
    let ack_a: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(ack_a["ok"], true);
    assert_eq!(ack_a["bindingId"], rec_a.binding_id);

    let mut client_b = UnixStream::connect(&sock_path).unwrap();
    client_b
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    writeln!(client_b, r#"{{"op":"auth","token":"{tok_b}"}}"#).unwrap();
    let mut reader_b = io::BufReader::new(client_b.try_clone().unwrap());
    line.clear();
    reader_b.read_line(&mut line).unwrap();
    let ack_b: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(ack_b["ok"], true);

    // 3. Client A sends a message + transferFile -> staged into wc-staging/ & raw WC_SEND_STAGED written.
    let sample_file = dir.join("sample.txt");
    std::fs::write(&sample_file, b"hello watch file").unwrap();
    writeln!(
        client_a,
        r#"{{"op":"sendMessage","payloadB64":"{}","expectsReply":true}}"#,
        crate::b64::encode(b"{\"hi\":1}")
    )
    .unwrap();
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let send_resp: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(send_resp["ok"], true);

    writeln!(
        client_a,
        "{}",
        json!({"op": "transferFile", "filePath": sample_file.to_string_lossy(), "fileName": "hello.txt"})
    )
    .unwrap();
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let file_resp: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(file_resp["ok"], true);

    // 4. Event routing isolation: event for AppA reaches ONLY client A, not client B.
    svc.dispatch_event(&json!({
        "version": 1,
        "pair": pair,
        "epoch": "22222222-2222-4222-8222-222222222222",
        "eventId": "33333333-3333-4333-8333-333333333333",
        "communicationId": "com.example.AppA",
        "channel": "message",
        "payloadB64": crate::b64::encode(b"{}"),
        "observedAt": 1_766_720_000_000i64,
    }));
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let ev_a: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(ev_a["communicationId"], "com.example.AppA");

    // Send a ping on client B to prove no AppA event preceded it.
    writeln!(client_b, r#"{{"op":"ping"}}"#).unwrap();
    line.clear();
    reader_b.read_line(&mut line).unwrap();
    let pong_b: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(pong_b["op"], "ping");

    // 5. Rate limit: 20 ops/10s enforced per client.
    let mut saw_rate_limited = false;
    for _ in 0..25 {
        writeln!(client_b, r#"{{"op":"ping"}}"#).unwrap();
        line.clear();
        reader_b.read_line(&mut line).unwrap();
        let v: Value = serde_json::from_str(&line).unwrap();
        if v["error"] == "RATE_LIMITED" {
            saw_rate_limited = true;
            break;
        }
    }
    assert!(saw_rate_limited, "expected RATE_LIMITED after 20 ops");

    // 6. Unpair revokes bindings, disconnects live clients, and deletes wc/ & wc-staging/.
    svc.revoke_pair_and_purge(Some(pair));
    assert!(!dir.join("wc/bindings.json").exists());
    line.clear();
    let eof_a = reader_a.read_line(&mut line).unwrap_or(0);
    assert_eq!(eof_a, 0, "expected client A disconnected on unpair");

    // Close HAL stdin and verify raw WC_SEND_STAGED commands were delivered.
    *hal_input.lock().unwrap() = None;
    let _ = crate::worker::finish_child(&mut child, Duration::from_secs(2));
    let hal_lines = std::fs::read_to_string(&hal_out).unwrap();
    assert!(hal_lines.contains("WC_SEND_STAGED:"));

    svc.shutdown();
    assert!(!sock_path.exists());
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn handle_authenticated_request_rejects_inactive_pair_revoked_and_invalid_reply_error_codes() {
    let dir = temp_dir("req-guards");
    let pair_a = "11111111-1111-4111-8111-111111111111";
    let pair_b = "99999999-9999-4999-8999-999999999999";
    let hal_input = Arc::new(Mutex::new(None));
    let svc =
        WatchConnectivityService::new_unstarted(dir.clone(), hal_input, Some(pair_a.into()));
    let (binding, _tok) = svc
        .approve(pair_a, "Guard App", "com.example.GuardApp")
        .unwrap();
    let mut limiter = SlidingRateLimiter::new();

    // Active pair + active binding allows ping.
    assert_eq!(
        svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter)["ok"],
        true
    );

    // Switching active pair immediately blocks handle_authenticated_request for Pair A binding!
    svc.set_active_pair(Some(pair_b));
    let cross_pair =
        svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter);
    assert_eq!(cross_pair["ok"], false);
    assert_eq!(cross_pair["error"], "UNAUTHORIZED");

    // Restoring pair A re-enables, then revoking binding blocks again!
    svc.set_active_pair(Some(pair_a));
    assert_eq!(
        svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter)["ok"],
        true
    );
    svc.revoke(pair_a, &binding.binding_id).unwrap();
    let revoked = svc.handle_authenticated_request(&binding, r#"{"op":"ping"}"#, &mut limiter);
    assert_eq!(revoked["ok"], false);
    assert_eq!(revoked["error"], "UNAUTHORIZED");

    let _ = std::fs::remove_dir_all(&dir);
}
