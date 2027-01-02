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
    backend.set_input(child.stdin.take());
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
    backend.clear_input();
}

#[test]
fn expired_stop_reaps_unresponsive_worker() {
    let mut backend = with_child(Command::new("/bin/sleep").arg("30"));
    backend.begin_stop();
    backend.stop_deadline = Some(Instant::now());
    backend.reap();
    assert!(backend.child.is_none() && !backend.has_input());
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

    backend.clear_input();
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
            {"id": 3, "slug": "direct_ipsec_legacy", "watchOsRange": "watchOS 6-11", "experimental": true, "defaultEnabled": false, "maturity": "experimental", "watchOs": "watchOS 6-11"},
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
    backend.clear_input();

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
        "setWeatherCities",
        "sendNotification",
        "installSoftwareUpdate",
        "resetSoftwareUpdateCheckpoint",
        "readSoftwareUpdateTerms",
        "rebootWatch",
        "listWatchSysdiagnose",
        "collectWatchSysdiagnose",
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

    backend.clear_input();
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

    backend.clear_input();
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

    online.clear_input();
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

#[test]
fn snapshot_projects_device_properties_and_sysdiagnose_and_unpair_clears_them() {
    let dir = std::env::temp_dir().join(format!(
        "watch-quickwins-snapshot-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    let mut backend = LinuxBackend::new();
    backend.state_dir = dir.clone();
    let pair = "11111111-1111-4111-8111-111111111111";
    {
        let mut state = backend.state.lock().unwrap();
        state.pair_id = Some(pair.into());
        state.ready = true;
        state.observe(
            r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"G99ABCD12345","bluetoothAddress":"aa:bb:cc:dd:ee:ff","wifiAddress":"11:22:33:44:55:66"}"#,
        );
        state.observe(
            r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000012345,"correlated":true,"entryCount":2,"archives":["sysdiagnose_one.tar.gz","sysdiagnose_two.tar.gz"]}"#,
        );
    }

    let snap = backend.command(json!({"method": "snapshot"}));
    assert_eq!(snap["serialNumber"], "G99ABCD12345");
    assert_eq!(snap["bluetoothAddress"], "aa:bb:cc:dd:ee:ff");
    assert_eq!(snap["wifiAddress"], "11:22:33:44:55:66");
    assert_eq!(snap["sysdiagnoseObservedAt"], 1_750_000_012_345_i64);
    assert_eq!(snap["sysdiagnoseEntryCount"], 2);
    assert_eq!(
        snap["sysdiagnoseArchives"],
        json!(["sysdiagnose_one.tar.gz", "sysdiagnose_two.tar.gz"])
    );
    let journal = snap["journal"].as_str().unwrap_or("");
    assert!(!journal.contains("G99ABCD12345"));
    assert!(!journal.contains("aa:bb:cc:dd:ee:ff"));
    assert!(!journal.contains("sysdiagnose_one.tar.gz"));

    // When not ready, snapshot omits hardware properties and sysdiagnose fields.
    backend.state.lock().unwrap().ready = false;
    let offline = backend.command(json!({"method": "snapshot"}));
    assert!(offline.get("serialNumber").is_none());
    assert!(offline.get("bluetoothAddress").is_none());
    assert!(offline.get("wifiAddress").is_none());
    assert!(offline.get("sysdiagnoseObservedAt").is_none());
    assert!(offline.get("sysdiagnoseEntryCount").is_none());
    assert!(offline.get("sysdiagnoseArchives").is_none());

    // Unpair clears the backing state fields completely.
    assert_eq!(
        backend.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    let state = backend.state.lock().unwrap();
    assert!(state.serial_number.is_none());
    assert!(state.bluetooth_address.is_none());
    assert!(state.wifi_address.is_none());
    assert!(state.sysdiagnose_observed_at.is_none());
    assert!(state.sysdiagnose_entry_count.is_none());
    assert!(state.sysdiagnose_archives.is_empty());
    drop(state);

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn read_software_update_terms_validates_context_bounds_symlinks_and_reads_utf8() {
    let dir = std::env::temp_dir().join(format!(
        "watch-update-terms-test-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let other_uuid = "33333333-3333-4333-8333-333333333333";

    let mut backend = LinuxBackend::new();
    backend.state_dir = dir.clone();
    {
        let mut state = backend.state.lock().unwrap();
        state.ready = true;
        state.pair_id = Some(pair.into());
        state.transport_epoch = Some(epoch.into());
        state.observe(&format!(
            "WATCH_UPDATE_V1:{}",
            json!({
                "pairId": pair,
                "epoch": epoch,
                "known": true,
                "phase": "AVAILABLE",
                "observedAt": 100000,
                "scanCompleted": true,
                "installAttempted": false,
                "installedVersion": "26.2",
                "installedBuild": "23S303",
                "targetVersion": "27.0.1",
                "targetBuild": "24R365a",
                "downloadBytes": 1024,
                "requiredSpaceBytes": 2048,
                "progress": null,
                "stalled": false,
                "termsAccepted": false,
                "termsAvailable": true,
                "termsRequests": 1,
                "errorCode": null
            })
        ));
    }

    // Missing file -> UNAVAILABLE.
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "UNAVAILABLE"
    );

    let terms_path = dir.join("watch-update-terms-24R365a.txt");

    // Empty file -> UNAVAILABLE.
    std::fs::write(&terms_path, b"").unwrap();
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "UNAVAILABLE"
    );

    // Happy path with UTF-8 content.
    let license_text = "Apple watchOS Software License Agreement © 2026™\nLine 2";
    std::fs::write(&terms_path, license_text).unwrap();
    let ok = backend.command(json!({
        "method": "readSoftwareUpdateTerms",
        "pairId": pair,
        "epoch": epoch,
        "build": "24R365a"
    }));
    assert_eq!(ok["status"], "OK");
    assert_eq!(ok["terms"], license_text);

    // Exact 256 KiB boundary succeeds.
    let at_limit = "A".repeat(SOFTWARE_UPDATE_TERMS_MAX_BYTES);
    std::fs::write(&terms_path, &at_limit).unwrap();
    let boundary_ok = backend.command(json!({
        "method": "readSoftwareUpdateTerms",
        "pairId": pair,
        "epoch": epoch,
        "build": "24R365a"
    }));
    assert_eq!(boundary_ok["status"], "OK");
    assert_eq!(boundary_ok["terms"].as_str().unwrap().len(), SOFTWARE_UPDATE_TERMS_MAX_BYTES);

    // Oversized (>256 KiB) -> REJECTED.
    std::fs::write(&terms_path, vec![b'A'; SOFTWARE_UPDATE_TERMS_MAX_BYTES + 1]).unwrap();
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "REJECTED"
    );

    // Invalid UTF-8 -> REJECTED.
    std::fs::write(&terms_path, [0xff_u8, 0xfe, 0xfd]).unwrap();
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "REJECTED"
    );

    // Symlink -> REJECTED.
    std::fs::remove_file(&terms_path).unwrap();
    let outside = dir.join("outside.txt");
    std::fs::write(&outside, "secret outside text").unwrap();
    std::os::unix::fs::symlink(&outside, &terms_path).unwrap();
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "REJECTED"
    );
    std::fs::remove_file(&terms_path).unwrap();
    std::fs::write(&terms_path, license_text).unwrap();

    // Path traversal, invalid build format, mismatched build, mismatched pairId/epoch -> REJECTED.
    for bad_req in [
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":"../outside"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":"24R365A"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":"1234A1"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":"24R365ab"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":""}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":epoch,"build":"24R366"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":other_uuid,"epoch":epoch,"build":"24R365a"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":pair,"epoch":other_uuid,"build":"24R365a"}),
        json!({"method":"readSoftwareUpdateTerms","pairId":"not-a-uuid","epoch":epoch,"build":"24R365a"}),
    ] {
        assert_eq!(
            backend.command(bad_req.clone())["status"],
            "REJECTED",
            "expected REJECTED for {bad_req}"
        );
    }

    // terms_available == false -> REJECTED.
    backend.state.lock().unwrap().update.as_mut().unwrap().terms_available = false;
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "REJECTED"
    );
    backend.state.lock().unwrap().update.as_mut().unwrap().terms_available = true;

    // Disconnected -> UNAVAILABLE.
    backend.state.lock().unwrap().ready = false;
    assert_eq!(
        backend.command(json!({
            "method": "readSoftwareUpdateTerms",
            "pairId": pair,
            "epoch": epoch,
            "build": "24R365a"
        }))["status"],
        "UNAVAILABLE"
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn reboot_and_sysdiagnose_commands_gate_readiness_emit_wire_format_and_stay_ffi_only() {
    for method in [
        "readSoftwareUpdateTerms",
        "rebootWatch",
        "listWatchSysdiagnose",
        "collectWatchSysdiagnose",
    ] {
        assert!(
            !is_control_socket_method(method),
            "{method} must never be exposed on CONTROL_SOCKET_METHODS"
        );
    }

    // Disconnected backend rejects all three as UNAVAILABLE.
    let mut idle = LinuxBackend::new();
    for method in ["rebootWatch", "listWatchSysdiagnose", "collectWatchSysdiagnose"] {
        assert_eq!(
            idle.command(json!({"method": method}))["status"],
            "UNAVAILABLE",
            "{method} must fail closed when disconnected"
        );
    }

    let out_file = std::env::temp_dir().join(format!(
        "watch-quickwins-cmd-{}.txt",
        std::process::id()
    ));
    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_uuid = "33333333-3333-4333-8333-333333333333";

    // Ready without transport_epoch -> UNAVAILABLE.
    for method in ["rebootWatch", "listWatchSysdiagnose", "collectWatchSysdiagnose"] {
        assert_eq!(
            backend.command(json!({"method": method}))["status"],
            "UNAVAILABLE"
        );
    }

    backend.state.lock().unwrap().transport_epoch = Some(epoch.into());

    // Mismatched optional pairId / epoch -> REJECTED without writing stdin.
    assert_eq!(
        backend.command(json!({"method":"rebootWatch","pairId":wrong_uuid,"epoch":epoch}))["status"],
        "REJECTED"
    );
    assert_eq!(
        backend.command(json!({"method":"listWatchSysdiagnose","pairId":pair,"epoch":wrong_uuid}))["status"],
        "REJECTED"
    );
    assert_eq!(
        backend.command(json!({"method":"collectWatchSysdiagnose","pairId":123}))["status"],
        "REJECTED"
    );

    // Happy paths: both without optional pairId/epoch and with matching pairId/epoch.
    let reboot = backend.command(json!({"method":"rebootWatch","pairId":pair,"epoch":epoch}));
    assert_eq!(reboot["status"], "QUEUED");
    let reboot_id = reboot["requestId"].as_str().unwrap().to_owned();
    assert!(token(&reboot_id) && reboot_id == reboot_id.to_ascii_lowercase());

    let list = backend.command(json!({"method":"listWatchSysdiagnose"}));
    assert_eq!(list["status"], "QUEUED");
    let list_id = list["requestId"].as_str().unwrap().to_owned();
    assert!(token(&list_id) && list_id == list_id.to_ascii_lowercase());

    let collect = backend.command(json!({"method":"collectWatchSysdiagnose","pairId":pair,"epoch":epoch}));
    assert_eq!(collect["status"], "QUEUED");
    let collect_id = collect["requestId"].as_str().unwrap().to_owned();
    assert!(token(&collect_id) && collect_id == collect_id.to_ascii_lowercase());

    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    let _ = std::fs::remove_file(&out_file);

    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{reboot_id}:REBOOT_WATCH\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{list_id}:REQUEST_DIAGNOSTIC_ARCHIVES\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{collect_id}:COLLECT_WATCH_DIAGNOSTIC\n"
    )));
}

#[test]
fn face_commands_validate_session_archive_and_collection_and_clear_face_list_lifecycle() {
    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let wrong_pair = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_epoch = "88888888-8888-4888-8888-888888888888";
    let installed_id = "33333333-3333-4333-8333-333333333333";
    let order_only_id = "55555555-5555-4555-8555-555555555555";
    let rows_only_id = "66666666-6666-4666-8666-666666666666";
    let missing_id = "77777777-7777-4777-8777-777777777777";

    let out_file = std::env::temp_dir().join(format!(
        "watch-face-cmds-{}.txt",
        std::process::id()
    ));
    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    {
        let mut state = backend.state.lock().unwrap();
        state.verified = true;
        state.activated = true;
        state.transport_epoch = Some(epoch.into());
        state.set_face_list(json!({
            "pair": pair,
            "epoch": epoch,
            "time": 100,
            "complete": true,
            "orderKnown": true,
            "selectionKnown": true,
            "active": installed_id,
            "order": [installed_id, order_only_id],
            "rows": [
                {"id": installed_id, "bundle": "test", "configurationBytes": 2},
                {"id": rows_only_id, "bundle": "test", "configurationBytes": 2},
            ],
        }));
    }

    let valid_zip = b"PK\x03\x04minimal-archive";
    let valid_b64 = crate::b64::encode(valid_zip);

    // Wrong pairId or wrong epoch -> UNAVAILABLE for all three methods.
    for (req_pair, req_epoch) in [(wrong_pair, epoch), (pair, wrong_epoch)] {
        assert_eq!(
            backend.command(json!({"method":"refreshFaceCollection","pairId":req_pair,"epoch":req_epoch}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            backend.command(json!({"method":"setActiveFace","pairId":req_pair,"epoch":req_epoch,"faceId":installed_id}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            backend.command(json!({"method":"addNativeFace","pairId":req_pair,"epoch":req_epoch,"archive":valid_b64}))["status"],
            "UNAVAILABLE"
        );
    }

    // Uninstalled / mismatched faceId -> REJECTED.
    for bad_id in [missing_id, order_only_id, rows_only_id, "not-a-uuid"] {
        assert_eq!(
            backend.command(json!({
                "method": "setActiveFace",
                "pairId": pair,
                "epoch": epoch,
                "faceId": bad_id
            }))["status"],
            "REJECTED"
        );
    }

    // Non-ZIP, non-canonical base64, and oversized (> 128 KiB) archive -> REJECTED.
    let non_zip_b64 = crate::b64::encode(b"NOTAZIP!");
    let mut non_canon_bits = crate::b64::encode(b"PK\x03\x04");
    assert!(non_canon_bits.ends_with("A=="));
    non_canon_bits.replace_range(non_canon_bits.len() - 3..non_canon_bits.len() - 2, "B");
    let unpadded = crate::b64::encode(b"PK\x03\x04").trim_end_matches('=').to_owned();
    let padded_ws = format!("{valid_b64} ");
    let with_nl = format!("{}\n{}", &valid_b64[..4], &valid_b64[4..]);
    let mut oversized_zip = b"PK\x03\x04".to_vec();
    oversized_zip.resize(128 * 1024 + 1, 0x42);
    let oversized_b64 = crate::b64::encode(&oversized_zip);
    for bad_archive in [non_zip_b64, non_canon_bits, unpadded, padded_ws, with_nl, oversized_b64] {
        assert_eq!(
            backend.command(json!({
                "method": "addNativeFace",
                "pairId": pair,
                "epoch": epoch,
                "archive": bad_archive
            }))["status"],
            "REJECTED"
        );
    }

    // Incomplete collection rejects setActiveFace and addNativeFace.
    {
        let mut state = backend.state.lock().unwrap();
        let mut incomplete = state.face_list.clone().unwrap();
        incomplete["complete"] = json!(false);
        state.set_face_list(incomplete);
    }
    assert_eq!(
        backend.command(json!({
            "method": "setActiveFace",
            "pairId": pair,
            "epoch": epoch,
            "faceId": installed_id
        }))["status"],
        "REJECTED"
    );
    assert_eq!(
        backend.command(json!({
            "method": "addNativeFace",
            "pairId": pair,
            "epoch": epoch,
            "archive": valid_b64
        }))["status"],
        "REJECTED"
    );

    // Restore complete collection and test all three happy paths.
    {
        let mut state = backend.state.lock().unwrap();
        let mut complete = state.face_list.clone().unwrap();
        complete["complete"] = json!(true);
        state.set_face_list(complete);
    }
    let refresh = backend.command(json!({
        "method": "refreshFaceCollection",
        "pairId": pair,
        "epoch": epoch
    }));
    assert_eq!(refresh["status"], "QUEUED");
    let refresh_id = refresh["requestId"].as_str().unwrap().to_owned();
    assert!(token(&refresh_id));

    let select = backend.command(json!({
        "method": "setActiveFace",
        "pairId": pair,
        "epoch": epoch,
        "faceId": installed_id
    }));
    assert_eq!(select["status"], "QUEUED");
    let select_id = select["requestId"].as_str().unwrap().to_owned();
    assert!(token(&select_id));

    let add = backend.command(json!({
        "method": "addNativeFace",
        "pairId": pair,
        "epoch": epoch,
        "archive": valid_b64
    }));
    assert_eq!(add["status"], "QUEUED");
    let add_id = add["requestId"].as_str().unwrap().to_owned();
    assert!(token(&add_id));
    assert_eq!(add["faceId"], add_id);

    // Close stdin and wait for `cat` to flush all recorded commands deterministically.
    backend.clear_input();
    let _ = crate::worker::finish_child(&mut backend.child.take().unwrap(), Duration::from_secs(2));
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    let _ = std::fs::remove_file(&out_file);
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{refresh_id}:REQUEST_FACE_COLLECTION\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{select_id}:NATIVE_FACE_SELECT:{installed_id}\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{add_id}:NATIVE_FACE_ADD:{add_id}:{valid_b64}\n"
    )));

    // begin_stop() and reap() each clear face_list and bump face_list_seq.
    let mut stop_backend = with_child(Command::new("/bin/sleep").arg("30"));
    let seq_before_stop = {
        let mut state = stop_backend.state.lock().unwrap();
        state.set_face_list(json!({"pair": pair, "epoch": epoch, "complete": true}));
        state.face_list_seq
    };
    stop_backend.begin_stop();
    let seq_after_stop = {
        let state = stop_backend.state.lock().unwrap();
        assert!(state.face_list.is_none());
        assert_eq!(state.face_list_seq, seq_before_stop + 1);
        state.face_list_seq
    };
    stop_backend.stop_deadline = Some(Instant::now());
    stop_backend.reap();
    {
        let state = stop_backend.state.lock().unwrap();
        assert!(state.face_list.is_none());
        assert_eq!(state.face_list_seq, seq_after_stop + 1);
    }

    // Reap alone (without begin_stop) also clears face_list and bumps face_list_seq.
    let mut crash_backend = with_child(Command::new("/bin/sh").args(["-c", "exit 0"]));
    let _ = crash_backend.child.as_mut().unwrap().wait().unwrap();
    let seq_before_crash_reap = {
        let mut state = crash_backend.state.lock().unwrap();
        state.set_face_list(json!({"pair": pair, "epoch": epoch, "complete": true}));
        state.face_list_seq
    };
    crash_backend.reap();
    {
        let state = crash_backend.state.lock().unwrap();
        assert!(state.face_list.is_none());
        // reap() calls clear_face_list() and then fail() (which also clears face_list).
        assert_eq!(state.face_list_seq, seq_before_crash_reap + 2);
    }

    // unpairWatch clears face_list and bumps face_list_seq.
    let dir = std::env::temp_dir().join(format!(
        "watch-face-unpair-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let mut offline = LinuxBackend::new();
    offline.state_dir = dir.clone();
    let seq_before_unpair = {
        let mut state = offline.state.lock().unwrap();
        state.pair_id = Some(pair.into());
        state.set_face_list(json!({"pair": pair, "epoch": epoch, "complete": true}));
        state.face_list_seq
    };
    assert_eq!(
        offline.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    let seq_after_unpair = {
        let state = offline.state.lock().unwrap();
        assert!(state.face_list.is_none());
        assert_eq!(state.face_list_seq, seq_before_unpair + 1);
        state.face_list_seq
    };

    // reset_state_for_start preserves monotonic face_list_seq for both fresh and resume starts.
    offline.reset_state_for_start(false);
    let seq_after_fresh = offline.state.lock().unwrap().face_list_seq;
    assert_eq!(seq_after_fresh, seq_after_unpair + 1);
    offline.reset_state_for_start(true);
    let seq_after_resume = offline.state.lock().unwrap().face_list_seq;
    assert_eq!(seq_after_resume, seq_after_fresh + 1);

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_apps_commands_offline_cache_fail_closed_gating_and_unpair_cleanup() {
    for method in [
        "getWatchApps",
        "refreshWatchApps",
        "uninstallWatchApp",
        "installSystemWatchApp",
    ] {
        assert!(
            !is_control_socket_method(method),
            "{method} must stay FFI-only and never enter CONTROL_SOCKET_METHODS"
        );
    }

    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let wrong_pair = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_epoch = "88888888-8888-4888-8888-888888888888";

    let dir = std::env::temp_dir().join(format!(
        "watch-apps-backend-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let out_file = dir.join("commands.txt");

    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    backend.state_dir = dir.clone();
    {
        let mut state = backend.state.lock().unwrap();
        state.verified = true;
        state.activated = true;
        state.transport_epoch = Some(epoch.into());
        state.pending_initial_apps_epoch = Some(epoch.into());
    }

    // First snapshot drains pending_initial_apps_epoch once and never embeds full watchApps payload.
    let snap_before = backend.command(json!({"method": "snapshot"}));
    assert!(snap_before.get("watchApps").is_none());
    assert!(snap_before["capabilities"]["features"].get("appManagement").is_some());
    assert!(backend.state.lock().unwrap().pending_initial_apps_epoch.is_none());

    // Populate live catalog with 1 removable user app, 1 non-removable system app, and 1 available system app.
    let live_catalog = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 4,
        "observedAt": 1_750_000_000_000i64,
        "reunionComplete": true,
        "appInfoComplete": true,
        "removabilityObserved": true,
        "availableSystemAppsObserved": true,
        "installed": [
            {
                "bundleId": "com.example.removable",
                "name": "Removable App",
                "appType": 2,
                "appMode": 3,
                "removability": 1,
                "canUninstall": true,
                "placeholder": false,
                "beta": false,
                "profileValidated": false
            },
            {
                "bundleId": "com.apple.NanoPhone",
                "name": "Phone",
                "appType": 1,
                "appMode": 3,
                "removability": 3,
                "canUninstall": false,
                "placeholder": false,
                "beta": false,
                "profileValidated": false
            }
        ],
        "availableSystem": [
            {
                "bundleId": "com.apple.NanoCalculator",
                "name": "Calculator",
                "appType": 1,
                "appMode": 3,
                "canReinstall": true
            }
        ]
    });
    backend.state.lock().unwrap().set_watch_apps(live_catalog.clone());

    // Snapshot carries compact metadata ONLY (not full catalog).
    let snap = backend.command(json!({"method": "snapshot"}));
    assert!(snap.get("watchApps").is_none());
    assert_eq!(snap["watchAppsCount"], 2);
    assert_eq!(snap["watchAppsAvailableSystemCount"], 1);
    assert_eq!(snap["watchAppsRevision"], 4);
    assert_eq!(snap["watchAppsObservedAt"], 1_750_000_000_000i64);
    assert_eq!(snap["watchAppsRemovabilityObserved"], true);
    assert_eq!(snap["watchAppsComplete"], true);
    assert_eq!(snap["watchAppsPair"], pair);
    assert_eq!(snap["watchAppsEpoch"], epoch);

    // Live getWatchApps returns watchAppsLive: true with action flags preserved.
    let live_resp = backend.command(json!({"method": "getWatchApps"}));
    assert_eq!(live_resp["status"], "OK");
    assert_eq!(live_resp["watchAppsLive"], true);
    assert_eq!(live_resp["watchAppsRevision"], 4);
    assert_eq!(live_resp["watchApps"]["installed"][0]["canUninstall"], true);
    assert_eq!(live_resp["watchApps"]["availableSystem"][0]["canReinstall"], true);

    // Session mismatch rejects all mutating/refresh methods.
    for (req_pair, req_epoch) in [(wrong_pair, epoch), (pair, wrong_epoch)] {
        assert_eq!(
            backend.command(json!({"method": "refreshWatchApps", "pairId": req_pair, "epoch": req_epoch}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            backend.command(json!({"method": "uninstallWatchApp", "pairId": req_pair, "epoch": req_epoch, "bundleId": "com.example.removable"}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            backend.command(json!({"method": "installSystemWatchApp", "pairId": req_pair, "epoch": req_epoch, "bundleId": "com.apple.NanoCalculator"}))["status"],
            "UNAVAILABLE"
        );
    }

    // Fail-closed checks: non-removable app, unknown app, traversal bundleId, already-installed app.
    for bad_uninstall in ["com.apple.NanoPhone", "com.example.missing", "../evil", ""] {
        assert_eq!(
            backend.command(json!({
                "method": "uninstallWatchApp",
                "pairId": pair,
                "epoch": epoch,
                "bundleId": bad_uninstall
            }))["status"],
            "REJECTED"
        );
    }
    for bad_install in ["com.example.removable", "com.apple.Unknown", "../evil", ""] {
        assert_eq!(
            backend.command(json!({
                "method": "installSystemWatchApp",
                "pairId": pair,
                "epoch": epoch,
                "bundleId": bad_install
            }))["status"],
            "REJECTED"
        );
    }

    // Fail-closed defense-in-depth: installSystemWatchApp rejects when reunionComplete is false.
    {
        let mut incomplete = live_catalog.clone();
        incomplete["reunionComplete"] = json!(false);
        backend.state.lock().unwrap().set_watch_apps(incomplete);
    }
    assert_eq!(
        backend.command(json!({
            "method": "installSystemWatchApp",
            "pairId": pair,
            "epoch": epoch,
            "bundleId": "com.apple.NanoCalculator"
        }))["status"],
        "REJECTED"
    );
    backend.state.lock().unwrap().set_watch_apps(live_catalog.clone());

    // Happy paths emit exact DESKTOP_COMMAND_V1 lines.
    let refresh = backend.command(json!({"method": "refreshWatchApps", "pairId": pair, "epoch": epoch}));
    assert_eq!(refresh["status"], "QUEUED");
    let refresh_id = refresh["requestId"].as_str().unwrap().to_owned();

    let uninstall = backend.command(json!({
        "method": "uninstallWatchApp",
        "pairId": pair,
        "epoch": epoch,
        "bundleId": "com.example.removable"
    }));
    assert_eq!(uninstall["status"], "QUEUED");
    let uninstall_id = uninstall["requestId"].as_str().unwrap().to_owned();

    let install = backend.command(json!({
        "method": "installSystemWatchApp",
        "pairId": pair,
        "epoch": epoch,
        "bundleId": "com.apple.NanoCalculator"
    }));
    assert_eq!(install["status"], "QUEUED");
    let install_id = install["requestId"].as_str().unwrap().to_owned();

    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    assert!(recorded.contains(":REQUEST_WATCH_APPS\n"));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{refresh_id}:REQUEST_WATCH_APPS\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{uninstall_id}:UNINSTALL_WATCH_APP:com.example.removable\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{install_id}:INSTALL_SYSTEM_WATCH_APP:com.apple.NanoCalculator\n"
    )));

    // Write cached catalog to disk and verify offline getWatchApps forces canUninstall=false & canReinstall=false.
    std::fs::create_dir_all(dir.join("apps")).unwrap();
    let catalog_path = dir.join("apps/catalog.json");
    std::fs::write(&catalog_path, serde_json::to_vec(&live_catalog).unwrap()).unwrap();

    let mut offline = LinuxBackend::new();
    offline.state_dir = dir.clone();
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let cached_resp = offline.command(json!({"method": "getWatchApps"}));
    assert_eq!(cached_resp["status"], "OK");
    assert_eq!(cached_resp["watchAppsLive"], false);
    assert_eq!(cached_resp["watchAppsRevision"], 4);
    assert_eq!(cached_resp["watchApps"]["installed"][0]["canUninstall"], false);
    assert_eq!(cached_resp["watchApps"]["availableSystem"][0]["canReinstall"], false);

    // Pair mismatch on disk returns null.
    offline.state.lock().unwrap().pair_id = Some(wrong_pair.into());
    let wrong_pair_resp = offline.command(json!({"method": "getWatchApps"}));
    assert_eq!(wrong_pair_resp["status"], "OK");
    assert!(wrong_pair_resp["watchApps"].is_null());

    // Symlink at catalog.json is rejected.
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let link_target = dir.join("apps/other.json");
    std::fs::rename(&catalog_path, &link_target).unwrap();
    std::os::unix::fs::symlink(&link_target, &catalog_path).unwrap();
    assert!(offline.command(json!({"method": "getWatchApps"}))["watchApps"].is_null());
    std::fs::remove_file(&catalog_path).unwrap();
    std::fs::rename(&link_target, &catalog_path).unwrap();

    // unpairWatch deletes apps/catalog.json and clears state; reset_state_for_start bumps watch_apps_seq.
    let seq_before_unpair = offline.state.lock().unwrap().watch_apps_seq;
    assert_eq!(
        offline.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert!(!catalog_path.exists());
    let seq_after_unpair = offline.state.lock().unwrap().watch_apps_seq;
    assert_eq!(seq_after_unpair, seq_before_unpair + 1);
    offline.reset_state_for_start(true);
    assert_eq!(offline.state.lock().unwrap().watch_apps_seq, seq_after_unpair + 1);

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_storage_commands_offline_cache_fail_closed_gating_and_unpair_cleanup() {
    for method in [
        "getWatchStorage",
        "refreshWatchStorage",
        "purgeWatchStorageCache",
    ] {
        assert!(
            !is_control_socket_method(method),
            "{method} must stay FFI-only and never enter CONTROL_SOCKET_METHODS"
        );
    }

    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let wrong_pair = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_epoch = "88888888-8888-4888-8888-888888888888";

    let dir = std::env::temp_dir().join(format!(
        "watch-storage-backend-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let out_file = dir.join("commands.txt");

    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    backend.state_dir = dir.clone();
    {
        let mut state = backend.state.lock().unwrap();
        state.verified = true;
        state.activated = true;
        state.transport_epoch = Some(epoch.into());
    }

    // Snapshot exposes appStorage feature and watchStorageSeq, NEVER embeds full storage payload,
    // and NEVER auto-requests REQUEST_WATCH_STORAGE on connect.
    let snap_before = backend.command(json!({"method": "snapshot"}));
    assert!(snap_before.get("watchStorage").is_none());
    assert!(snap_before["capabilities"]["features"].get("appStorage").is_some());
    assert!(snap_before.get("watchStorageSeq").is_some());

    let live_storage = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 3,
        "observedAt": 1_766_690_000_000i64,
        "capacityBytes": 34_359_738_368i64,
        "usedBytes": 12_884_901_888i64,
        "availableBytes": 21_474_836_480i64,
        "trusted": true,
        "partiallyCharged": false,
        "categories": [
            {
                "id": "CAT_APPS",
                "name": "Apps",
                "fixedBytes": 1_000_000i64,
                "docsAndDataBytes": 500_000i64,
                "purgeableBytes": 100_000i64
            }
        ],
        "apps": [
            {
                "bundleId": "com.apple.NanoMusic",
                "name": "Music",
                "bundleVersion": "1.0",
                "vendor": "Apple Inc.",
                "fixedBytes": 5_242_880i64,
                "docsAndDataBytes": 104_857_600i64,
                "purgeableBytes": 52_428_800i64,
                "supportsManualPurge": true,
                "canPurge": true
            },
            {
                "bundleId": "com.apple.NanoPhotos",
                "name": "Photos",
                "fixedBytes": 2_000_000i64,
                "docsAndDataBytes": 50_000_000i64,
                "purgeableBytes": 10_000_000i64,
                "supportsManualPurge": false,
                "canPurge": false
            }
        ]
    });
    backend.state.lock().unwrap().set_watch_storage(live_storage.clone());

    // Snapshot emits compact metadata only.
    let snap = backend.command(json!({"method": "snapshot"}));
    assert!(snap.get("watchStorage").is_none());
    assert_eq!(snap["watchStorageRevision"], 3);
    assert_eq!(snap["watchStorageObservedAt"], 1_766_690_000_000i64);
    assert_eq!(snap["watchStorageCapacityBytes"], 34_359_738_368i64);
    assert_eq!(snap["watchStorageUsedBytes"], 12_884_901_888i64);
    assert_eq!(snap["watchStorageAvailableBytes"], 21_474_836_480i64);
    assert_eq!(snap["watchStorageAppCount"], 2);
    assert_eq!(snap["watchStoragePair"], pair);
    assert_eq!(snap["watchStorageEpoch"], epoch);

    // Live getWatchStorage returns watchStorageLive: true with canPurge preserved.
    let live_resp = backend.command(json!({"method": "getWatchStorage"}));
    assert_eq!(live_resp["status"], "OK");
    assert_eq!(live_resp["watchStorageLive"], true);
    assert_eq!(live_resp["watchStorageRevision"], 3);
    assert_eq!(live_resp["watchStorage"]["apps"][0]["canPurge"], true);

    // Session mismatch rejects refresh and purge.
    for (req_pair, req_epoch) in [(wrong_pair, epoch), (pair, wrong_epoch)] {
        assert_eq!(
            backend.command(json!({"method": "refreshWatchStorage", "pairId": req_pair, "epoch": req_epoch}))["status"],
            "UNAVAILABLE"
        );
        assert_eq!(
            backend.command(json!({"method": "purgeWatchStorageCache", "pairId": req_pair, "epoch": req_epoch, "bundleId": "com.apple.NanoMusic"}))["status"],
            "UNAVAILABLE"
        );
    }

    // Fail-closed purge checks: supportsManualPurge=false, missing app, traversal, empty.
    for bad_bundle in ["com.apple.NanoPhotos", "com.example.missing", "../evil", ""] {
        assert_eq!(
            backend.command(json!({
                "method": "purgeWatchStorageCache",
                "pairId": pair,
                "epoch": epoch,
                "bundleId": bad_bundle
            }))["status"],
            "REJECTED"
        );
    }

    // Happy paths emit exact DESKTOP_COMMAND_V1 lines.
    let refresh = backend.command(json!({"method": "refreshWatchStorage", "pairId": pair, "epoch": epoch}));
    assert_eq!(refresh["status"], "QUEUED");
    let refresh_id = refresh["requestId"].as_str().unwrap().to_owned();

    let purge = backend.command(json!({
        "method": "purgeWatchStorageCache",
        "pairId": pair,
        "epoch": epoch,
        "bundleId": "com.apple.NanoMusic"
    }));
    assert_eq!(purge["status"], "QUEUED");
    let purge_id = purge["requestId"].as_str().unwrap().to_owned();

    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    // Exactly one REQUEST_WATCH_STORAGE (from explicit refreshWatchStorage, NOT auto-connect).
    assert_eq!(recorded.matches(":REQUEST_WATCH_STORAGE\n").count(), 1);
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{refresh_id}:REQUEST_WATCH_STORAGE\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{purge_id}:PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic\n"
    )));

    // Offline read from storage/usage.json forces canPurge=false on all apps.
    std::fs::create_dir_all(dir.join("storage")).unwrap();
    let usage_path = dir.join("storage/usage.json");
    std::fs::write(&usage_path, serde_json::to_vec(&live_storage).unwrap()).unwrap();

    let mut offline = LinuxBackend::new();
    offline.state_dir = dir.clone();
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let cached_resp = offline.command(json!({"method": "getWatchStorage"}));
    assert_eq!(cached_resp["status"], "OK");
    assert_eq!(cached_resp["watchStorageLive"], false);
    assert_eq!(cached_resp["watchStorageRevision"], 3);
    assert_eq!(cached_resp["watchStorage"]["apps"][0]["supportsManualPurge"], true);
    assert_eq!(cached_resp["watchStorage"]["apps"][0]["canPurge"], false);

    // Pair mismatch on disk returns null.
    offline.state.lock().unwrap().pair_id = Some(wrong_pair.into());
    assert!(offline.command(json!({"method": "getWatchStorage"}))["watchStorage"].is_null());

    // Symlink at usage.json is rejected.
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let link_target = dir.join("storage/other.json");
    std::fs::rename(&usage_path, &link_target).unwrap();
    std::os::unix::fs::symlink(&link_target, &usage_path).unwrap();
    assert!(offline.command(json!({"method": "getWatchStorage"}))["watchStorage"].is_null());
    std::fs::remove_file(&usage_path).unwrap();
    std::fs::rename(&link_target, &usage_path).unwrap();

    // unpairWatch deletes storage/usage.json and clears state; reset_state_for_start bumps watch_storage_seq.
    let seq_before_unpair = offline.state.lock().unwrap().watch_storage_seq;
    assert_eq!(
        offline.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert!(!usage_path.exists());
    let seq_after_unpair = offline.state.lock().unwrap().watch_storage_seq;
    assert_eq!(seq_after_unpair, seq_before_unpair + 1);
    offline.reset_state_for_start(true);
    assert_eq!(
        offline.state.lock().unwrap().watch_storage_seq,
        seq_after_unpair + 1
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_app_prefs_commands_offline_cache_fail_closed_gating_and_unpair_mirror_cleanup() {
    for method in ["getWatchAppPreferences", "updateWatchAppPreferences"] {
        assert!(
            !is_control_socket_method(method),
            "{method} must stay FFI-only and never enter CONTROL_SOCKET_METHODS"
        );
    }

    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let wrong_pair = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_epoch = "88888888-8888-4888-8888-888888888888";

    let dir = std::env::temp_dir().join(format!(
        "watch-app-prefs-backend-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let out_file = dir.join("commands.txt");

    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    backend.state_dir = dir.clone();
    {
        let mut state = backend.state.lock().unwrap();
        state.verified = true;
        state.activated = true;
        state.transport_epoch = Some(epoch.into());
    }

    // Snapshot exposes appLayout feature and watchAppPrefsSeq, NEVER embeds full prefs payload.
    let snap_before = backend.command(json!({"method": "snapshot"}));
    assert!(snap_before.get("watchAppPrefs").is_none());
    assert!(snap_before["capabilities"]["features"].get("appLayout").is_some());
    assert!(snap_before.get("watchAppPrefsSeq").is_some());

    let live_prefs = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 5,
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
            "nodes": [
                {"bundleId": "com.apple.NanoClock", "q": 0, "r": 0},
                {"bundleId": "com.apple.NanoMusic", "q": 1, "r": 0}
            ]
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
    backend.state.lock().unwrap().set_watch_app_prefs(live_prefs.clone());

    // Snapshot emits compact metadata only.
    let snap = backend.command(json!({"method": "snapshot"}));
    assert!(snap.get("watchAppPrefs").is_none());
    assert_eq!(snap["watchAppPrefsRevision"], 5);
    assert_eq!(snap["watchAppPrefsObservedAt"], 1_766_700_000_000i64);
    assert_eq!(snap["watchAppPrefsIconCount"], 2);
    assert_eq!(snap["watchAppPrefsFavoritesCount"], 1);
    assert_eq!(snap["watchAppPrefsAppStoreReady"], true);
    assert_eq!(snap["watchAppPrefsPair"], pair);
    assert_eq!(snap["watchAppPrefsEpoch"], epoch);

    // Live getWatchAppPreferences returns watchAppPrefsLive: true with canEdit preserved.
    let live_resp = backend.command(json!({"method": "getWatchAppPreferences"}));
    assert_eq!(live_resp["status"], "OK");
    assert_eq!(live_resp["watchAppPrefsLive"], true);
    assert_eq!(live_resp["watchAppPrefsRevision"], 5);
    assert_eq!(live_resp["watchAppPrefs"]["canEdit"], true);

    // Session mismatch rejects updates.
    for (req_pair, req_epoch) in [(wrong_pair, epoch), (pair, wrong_epoch)] {
        assert_eq!(
            backend.command(json!({
                "method": "updateWatchAppPreferences",
                "pairId": req_pair,
                "epoch": req_epoch,
                "payloadJson": r#"{"kind":"appStore","autoDownloadsEnabled":true}"#
            }))["status"],
            "UNAVAILABLE"
        );
    }

    // Fail-closed payload checks: invalid JSON, unknown kind, >12 KiB, invalid icon move index.
    let oversized_delta = format!(
        r#"{{"kind":"favoriteApplications","bundleIds":["{}"]}}"#,
        "a".repeat(12 * 1024)
    );
    for bad_payload in [
        "{",
        r#"{"kind":"unknownKind"}"#,
        r#"{"kind":"iconPositions","moveBundleId":"com.apple.NanoClock","toIndex":5}"#,
        r#"{"kind":"depthAutoLaunch","behavior":1,"threshold":0}"#,
        &oversized_delta,
    ] {
        assert_eq!(
            backend.command(json!({
                "method": "updateWatchAppPreferences",
                "pairId": pair,
                "epoch": epoch,
                "payloadJson": bad_payload
            }))["status"],
            "REJECTED",
            "expected REJECTED for {bad_payload}"
        );
    }

    // Synchronous live precondition: appStore update rejects when activeDsidPresent is false.
    {
        let mut no_dsid = live_prefs.clone();
        no_dsid["appStore"]["activeDsidPresent"] = json!(false);
        backend.state.lock().unwrap().set_watch_app_prefs(no_dsid);
    }
    assert_eq!(
        backend.command(json!({
            "method": "updateWatchAppPreferences",
            "pairId": pair,
            "epoch": epoch,
            "payloadJson": r#"{"kind":"appStore","autoDownloadsEnabled":true}"#
        }))["status"],
        "REJECTED"
    );
    backend.state.lock().unwrap().set_watch_app_prefs(live_prefs.clone());

    // Happy path emits DESKTOP_COMMAND_V1:{epoch}:{reqId}:UPDATE_WATCH_APP_PREF:{base64}.
    let delta = r#"{"kind":"iconPositions","moveBundleId":"com.apple.NanoMusic","toIndex":0}"#;
    let upd = backend.command(json!({
        "method": "updateWatchAppPreferences",
        "pairId": pair,
        "epoch": epoch,
        "payloadJson": delta
    }));
    assert_eq!(upd["status"], "QUEUED");
    let req_id = upd["requestId"].as_str().unwrap().to_owned();

    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    let expected_b64 = crate::b64::encode(delta.as_bytes());
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{req_id}:UPDATE_WATCH_APP_PREF:{expected_b64}\n"
    )));

    // Offline read from apps/prefs.json forces canEdit=false.
    std::fs::create_dir_all(dir.join("apps")).unwrap();
    let prefs_path = dir.join("apps/prefs.json");
    std::fs::write(&prefs_path, serde_json::to_vec(&live_prefs).unwrap()).unwrap();

    let mut offline = LinuxBackend::new();
    offline.state_dir = dir.clone();
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let cached_resp = offline.command(json!({"method": "getWatchAppPreferences"}));
    assert_eq!(cached_resp["status"], "OK");
    assert_eq!(cached_resp["watchAppPrefsLive"], false);
    assert_eq!(cached_resp["watchAppPrefsRevision"], 5);
    assert_eq!(cached_resp["watchAppPrefs"]["canEdit"], false);

    // Pair mismatch on disk returns null.
    offline.state.lock().unwrap().pair_id = Some(wrong_pair.into());
    assert!(offline.command(json!({"method": "getWatchAppPreferences"}))["watchAppPrefs"].is_null());

    // Symlink at prefs.json is rejected.
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    let link_target = dir.join("apps/other-prefs.json");
    std::fs::rename(&prefs_path, &link_target).unwrap();
    std::os::unix::fs::symlink(&link_target, &prefs_path).unwrap();
    assert!(offline.command(json!({"method": "getWatchAppPreferences"}))["watchAppPrefs"].is_null());
    std::fs::remove_file(&prefs_path).unwrap();
    std::fs::rename(&link_target, &prefs_path).unwrap();

    // Seed private mirror directory + symlink trap to verify symlink-safe cleanup on unpairWatch.
    let mirror_pair_dir = dir.join("app-prefs-mirror").join(pair);
    std::fs::create_dir_all(&mirror_pair_dir).unwrap();
    let mirror_bin = mirror_pair_dir.join("mirror.bin");
    std::fs::write(&mirror_bin, b"SECRET_DSID_BPLIST").unwrap();
    let outside_secret = dir.join("outside.txt");
    std::fs::write(&outside_secret, b"DO_NOT_DELETE").unwrap();
    std::os::unix::fs::symlink(&outside_secret, mirror_pair_dir.join("escape.bin")).unwrap();

    let seq_before_unpair = offline.state.lock().unwrap().watch_app_prefs_seq;
    assert_eq!(
        offline.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert!(!prefs_path.exists());
    assert!(!mirror_bin.exists());
    assert_eq!(std::fs::read(&outside_secret).unwrap(), b"DO_NOT_DELETE");
    let seq_after_unpair = offline.state.lock().unwrap().watch_app_prefs_seq;
    assert_eq!(seq_after_unpair, seq_before_unpair + 1);
    offline.reset_state_for_start(true);
    assert_eq!(
        offline.state.lock().unwrap().watch_app_prefs_seq,
        seq_after_unpair + 1
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_app_prefs_delta_validation_parity_and_apps_dir_symlink_unpair() {
    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let live_prefs = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 7,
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
            "nodes": [
                {"bundleId": "com.apple.NanoClock", "q": 0, "r": 0},
                {"bundleId": "com.apple.NanoMusic", "q": 1, "r": 0}
            ]
        },
        "favorites": {
            "observed": true,
            "maxFavorites": 10,
            "bundleIds": ["com.apple.NanoClock"]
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
            "apps": [
                {
                    "bundleId": "com.apple.SessionTrackerApp",
                    "customTimeoutSeconds": 3600,
                    "sessionCapable": true,
                    "alwaysReturnInSession": false
                },
                {
                    "bundleId": "com.apple.NanoClock",
                    "sessionCapable": false,
                    "alwaysReturnInSession": false
                }
            ]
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

    // Rejections matching Track A contract:
    let rejected_deltas = [
        // 1. returnToApp non-allowlisted write timeout (60s)
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":60}"#,
        // 2. returnToApp alwaysReturnInSession:true on non-sessionCapable or unobserved app
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","alwaysReturnInSession":true}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.UnknownApp","alwaysReturnInSession":true}"#,
        // 3. GLOBAL_ALL_APPS rejected as per-app bundleId across all 3 per-app delta kinds
        r#"{"kind":"liveActivitiesApp","bundleId":"com.apple.Carousel.AllApps","allow":true}"#,
        r#"{"kind":"backlightPrivacyApp","bundleId":"com.apple.Carousel.AllApps","privateForApp":true}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.Carousel.AllApps","customTimeoutSeconds":120}"#,
        // 4. Empty stingQuickSwitch actionAvailability without enabled
        r#"{"kind":"stingQuickSwitch","actionAvailability":{}}"#,
        // 5. Unknown extra keys across delta kinds
        r#"{"kind":"appStore","autoDownloadsEnabled":true,"extra":1}"#,
        r#"{"kind":"iconPositions","moveBundleId":"com.apple.NanoMusic","toIndex":0,"extra":true}"#,
        r#"{"kind":"favoriteApplications","bundleIds":[],"extra":"x"}"#,
        r#"{"kind":"liveActivitiesGlobal","allow":true,"autoLaunch":false,"extra":1}"#,
        r#"{"kind":"liveActivitiesApp","bundleId":"com.apple.NanoMusic","allow":true,"extra":1}"#,
        r#"{"kind":"backlightPrivacyGlobal","privateForApp":true,"privateForNotification":false,"privateForLiveActivities":false,"extra":1}"#,
        r#"{"kind":"backlightPrivacyApp","bundleId":"com.apple.NanoMusic","privateForApp":true,"extra":1}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":120,"extra":1}"#,
        r#"{"kind":"depthAutoLaunch","behavior":0,"threshold":0,"extra":1}"#,
        r#"{"kind":"stingQuickSwitch","enabled":true,"extra":1}"#,
        // 6. iconPositions strict XOR (orderedBundleIds combined with toIndex or moveBundleId)
        r#"{"kind":"iconPositions","orderedBundleIds":["com.apple.NanoMusic","com.apple.NanoClock"],"toIndex":0}"#,
        r#"{"kind":"iconPositions","orderedBundleIds":["com.apple.NanoMusic","com.apple.NanoClock"],"moveBundleId":"com.apple.NanoMusic","toIndex":0}"#,
        r#"{"kind":"iconPositions","orderedBundleIds":["com.apple.NanoMusic","com.apple.NanoClock"],"toIndex":null}"#,
        // 7. resetToDefault:true still validates bad sibling field types/ranges
        r#"{"kind":"liveActivitiesApp","bundleId":"com.apple.NanoMusic","resetToDefault":true,"allow":"yes"}"#,
        r#"{"kind":"liveActivitiesApp","bundleId":"com.apple.NanoMusic","resetToDefault":true,"autoLaunchBehavior":9}"#,
        r#"{"kind":"backlightPrivacyApp","bundleId":"com.apple.NanoMusic","resetToDefault":true,"privateForApp":"no"}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","resetToDefault":true,"customTimeoutSeconds":60}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","resetToDefault":true,"alwaysReturnInSession":"bad"}"#,
    ];
    for bad in rejected_deltas {
        assert!(
            !validate_watch_app_pref_delta(bad, Some(&live_prefs), Some(pair), epoch),
            "expected delta to be rejected: {bad}"
        );
    }

    // Accepted valid deltas matching Track A contract:
    let accepted_deltas = [
        r#"{"kind":"returnToApp","bundleId":"com.apple.SessionTrackerApp","alwaysReturnInSession":true}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","alwaysReturnInSession":false}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":null}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":-1}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":120}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","customTimeoutSeconds":3600}"#,
        r#"{"kind":"returnToApp","bundleId":"com.apple.NanoClock","resetToDefault":true}"#,
        r#"{"kind":"liveActivitiesApp","bundleId":"com.apple.NanoMusic","resetToDefault":true}"#,
        r#"{"kind":"backlightPrivacyApp","bundleId":"com.apple.NanoMusic","resetToDefault":true}"#,
        r#"{"kind":"stingQuickSwitch","enabled":false,"actionAvailability":{}}"#,
        r#"{"kind":"stingQuickSwitch","actionAvailability":{"StartWorkout":false}}"#,
        r#"{"kind":"iconPositions","orderedBundleIds":["com.apple.NanoMusic","com.apple.NanoClock"]}"#,
        r#"{"kind":"iconPositions","moveBundleId":"com.apple.NanoMusic","toIndex":0}"#,
    ];
    for good in accepted_deltas {
        assert!(
            validate_watch_app_pref_delta(good, Some(&live_prefs), Some(pair), epoch),
            "expected delta to be accepted: {good}"
        );
    }

    // unpairWatch must NOT follow a symlinked `apps/` directory when deleting prefs.json/catalog.json.
    let dir = std::env::temp_dir().join(format!(
        "watch-app-prefs-symlink-dir-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    let outside_dir = dir.join("outside-target");
    std::fs::create_dir_all(&outside_dir).unwrap();
    let victim_prefs = outside_dir.join("prefs.json");
    std::fs::write(&victim_prefs, b"KEEP_ME").unwrap();
    std::os::unix::fs::symlink(&outside_dir, dir.join("apps")).unwrap();

    let mut offline = LinuxBackend::new();
    offline.state_dir = dir.clone();
    offline.state.lock().unwrap().pair_id = Some(pair.into());
    assert_eq!(
        offline.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert_eq!(std::fs::read(&victim_prefs).unwrap(), b"KEEP_ME");
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_app_installer_and_profiles_commands_staging_and_cleanup() {
    use crate::app_install_staging::{APP_INSTALL_STAGING_DIR, sha256_hex};

    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let wrong_epoch = "33333333-3333-4333-8333-333333333333";

    // None of the M4 methods may ever be exposed on the local control socket.
    for method in [
        "beginWatchAppUpload",
        "appendWatchAppUpload",
        "finishWatchAppUpload",
        "cancelWatchAppUpload",
        "installWatchAppFromPath",
        "cancelWatchAppInstall",
        "getWatchAppInstallState",
        "getWatchProfiles",
        "refreshWatchProfiles",
        "installWatchProfile",
        "removeWatchProfile",
    ] {
        assert!(!is_control_socket_method(method), "M4 method must be FFI-only: {method}");
    }

    let dir = std::env::temp_dir().join(format!(
        "watch-m4-backend-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let out_file = dir.join("stdin-log.txt");

    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > '{}'", out_file.display()),
    ]));
    backend.state_dir = dir.clone();
    {
        let mut st = backend.state.lock().unwrap();
        st.verified = true;
        st.activated = true;
        st.transport_epoch = Some(epoch.into());
        st.set_watch_app_install(json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 3,
            "observedAt": 1_766_700_000_000i64,
            "installId": "44444444-4444-4444-8444-444444444444",
            "bundleId": "com.example.watchapp",
            "displayName": "Example",
            "shortVersion": "1.0",
            "state": "STAGE2_TRANSFERRING",
            "progress": 0.4,
            "bytesSent": 4000,
            "totalBytes": 10000,
            "profileUdidStatus": "MATCHED"
        }));
        st.set_watch_profiles(json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 2,
            "observedAt": 1_766_700_000_000i64,
            "canManage": true,
            "profiles": [{
                "uuid": "55555555-5555-4555-8555-555555555555",
                "name": "Dev Profile",
                "expired": false,
                "provisionsAllDevices": false
            }]
        }));
    }

    // Snapshot emits appInstaller capability, seqs, and compact metadata only.
    let snap = backend.command(json!({"method": "snapshot"}));
    assert!(snap["capabilities"]["features"].get("appInstaller").is_some());
    assert!(snap.get("watchAppInstall").is_none());
    assert!(snap.get("watchProfiles").is_none());
    assert_eq!(snap["watchAppInstallPair"], pair);
    assert_eq!(snap["watchAppInstallEpoch"], epoch);
    assert_eq!(snap["watchAppInstallRevision"], 3);
    assert_eq!(snap["watchAppInstallState"], "STAGE2_TRANSFERRING");
    assert_eq!(snap["watchAppInstallBundleId"], "com.example.watchapp");
    assert_eq!(snap["watchProfilesPair"], pair);
    assert_eq!(snap["watchProfilesEpoch"], epoch);
    assert_eq!(snap["watchProfilesRevision"], 2);
    assert_eq!(snap["watchProfilesCount"], 1);
    assert!(snap["watchAppInstallSeq"].as_u64().unwrap() >= 1);
    assert!(snap["watchProfilesSeq"].as_u64().unwrap() >= 1);

    // On-demand getters return full snapshots while live.
    let install_resp = backend.command(json!({"method": "getWatchAppInstallState"}));
    assert_eq!(install_resp["status"], "OK");
    assert_eq!(install_resp["watchAppInstallLive"], true);
    assert_eq!(install_resp["watchAppInstall"]["bundleId"], "com.example.watchapp");
    let profiles_resp = backend.command(json!({"method": "getWatchProfiles"}));
    assert_eq!(profiles_resp["status"], "OK");
    assert_eq!(profiles_resp["watchProfilesLive"], true);
    assert_eq!(profiles_resp["watchProfiles"]["profiles"].as_array().unwrap().len(), 1);

    // 1. Chunked upload flow using byteOffset/totalBytes + incremental SHA-256.
    let payload: Vec<u8> = (0..100_000u32).map(|i| (i % 251) as u8).collect();
    let expected_sha = sha256_hex(&payload);
    let begin = backend.command(json!({
        "method": "beginWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "totalBytes": payload.len() as u64,
        "sha256": expected_sha,
    }));
    assert_eq!(begin["status"], "UPLOADING");
    assert_eq!(begin["byteOffset"], 0);
    assert_eq!(begin["totalBytes"], payload.len() as u64);
    let upload_id = begin["uploadId"].as_str().unwrap().to_owned();

    // Concurrent upload limit (max 2): second succeeds, third is rejected, cancel frees slot.
    let second = backend.command(json!({
        "method": "beginWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "totalBytes": 16,
        "sha256": sha256_hex(&[1u8; 16]),
    }));
    assert_eq!(second["status"], "UPLOADING");
    let second_id = second["uploadId"].as_str().unwrap().to_owned();
    let third = backend.command(json!({
        "method": "beginWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "totalBytes": 16,
        "sha256": sha256_hex(&[2u8; 16]),
    }));
    assert_eq!(third["status"], "REJECTED");
    assert_eq!(
        backend.command(json!({"method": "cancelWatchAppUpload", "uploadId": second_id}))["status"],
        "CANCELLED"
    );
    assert!(!dir.join(APP_INSTALL_STAGING_DIR).join(format!("{second_id}.ipa.partial")).exists());

    // Wrong offset is rejected; valid 64 KiB + remainder succeeds.
    assert_eq!(
        backend.command(json!({
            "method": "appendWatchAppUpload",
            "pairId": pair,
            "epoch": epoch,
            "uploadId": upload_id,
            "byteOffset": 10,
            "chunk": crate::b64::encode(&payload[..10]),
        }))["status"],
        "REJECTED"
    );
    let mut offset = 0usize;
    while offset < payload.len() {
        let end = (offset + 65536).min(payload.len());
        let app = backend.command(json!({
            "method": "appendWatchAppUpload",
            "pairId": pair,
            "epoch": epoch,
            "uploadId": upload_id,
            "byteOffset": offset as u64,
            "chunk": crate::b64::encode(&payload[offset..end]),
        }));
        assert_eq!(app["status"], "UPLOADING");
        assert_eq!(app["byteOffset"], end as u64);
        offset = end;
    }

    // Finish with wrong epoch rejected without destroying session? Actually wrong epoch returns UNAVAILABLE before removing.
    assert_eq!(
        backend.command(json!({
            "method": "finishWatchAppUpload",
            "pairId": pair,
            "epoch": wrong_epoch,
            "uploadId": upload_id,
            "sha256": expected_sha,
        }))["status"],
        "UNAVAILABLE"
    );
    let finish = backend.command(json!({
        "method": "finishWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": upload_id,
        "sha256": expected_sha,
    }));
    assert_eq!(finish["status"], "QUEUED");
    let finish_req_id = finish["requestId"].as_str().unwrap().to_owned();
    let staged_ipa = dir.join(APP_INSTALL_STAGING_DIR).join(format!("{upload_id}.ipa"));
    assert!(staged_ipa.is_file());
    assert_eq!(std::fs::read(&staged_ipa).unwrap(), payload);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(
            std::fs::metadata(&staged_ipa).unwrap().permissions().mode() & 0o777,
            0o600
        );
    }

    // Checksum mismatch on finish cleans up .partial and returns REJECTED.
    let bad_begin = backend.command(json!({
        "method": "beginWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "totalBytes": 4,
        "sha256": sha256_hex(b"GOOD"),
    }));
    let bad_id = bad_begin["uploadId"].as_str().unwrap().to_owned();
    assert_eq!(
        backend.command(json!({
            "method": "appendWatchAppUpload",
            "pairId": pair,
            "epoch": epoch,
            "uploadId": bad_id,
            "byteOffset": 0,
            "chunk": crate::b64::encode(b"NOPE"),
        }))["status"],
        "UPLOADING"
    );
    let bad_finish = backend.command(json!({
        "method": "finishWatchAppUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": bad_id,
        "sha256": sha256_hex(b"GOOD"),
    }));
    assert_eq!(bad_finish["status"], "REJECTED");
    assert_eq!(bad_finish["errorCode"], "CHECKSUM_MISMATCH");
    assert!(!dir.join(APP_INSTALL_STAGING_DIR).join(format!("{bad_id}.ipa.partial")).exists());

    // 2. installWatchAppFromPath: regular file succeeds, symlink is rejected.
    let local_ipa = dir.join("local-sample.ipa");
    let local_bytes = b"PK\x03\x04watch-ipa-sample-payload";
    std::fs::write(&local_ipa, local_bytes).unwrap();
    let local_link = dir.join("symlink-sample.ipa");
    std::os::unix::fs::symlink(&local_ipa, &local_link).unwrap();
    assert_eq!(
        backend.command(json!({
            "method": "installWatchAppFromPath",
            "pairId": pair,
            "epoch": epoch,
            "filePath": local_link.to_string_lossy(),
        }))["status"],
        "REJECTED"
    );
    let from_path = backend.command(json!({
        "method": "installWatchAppFromPath",
        "pairId": pair,
        "epoch": epoch,
        "filePath": local_ipa.to_string_lossy(),
    }));
    assert_eq!(from_path["status"], "QUEUED");
    let path_req_id = from_path["requestId"].as_str().unwrap().to_owned();
    let path_upload_id = from_path["uploadId"].as_str().unwrap().to_owned();
    let path_sha = sha256_hex(local_bytes);
    assert_eq!(from_path["sha256"], path_sha);

    // 3. cancelWatchAppInstall, refreshWatchProfiles, installWatchProfile, removeWatchProfile.
    let cancel_res = backend.command(json!({
        "method": "cancelWatchAppInstall",
        "pairId": pair,
        "epoch": epoch,
    }));
    assert_eq!(cancel_res["status"], "QUEUED");
    let cancel_req_id = cancel_res["requestId"].as_str().unwrap().to_owned();

    let refresh_prof = backend.command(json!({
        "method": "refreshWatchProfiles",
        "pairId": pair,
        "epoch": epoch,
    }));
    assert_eq!(refresh_prof["status"], "QUEUED");
    let refresh_prof_req_id = refresh_prof["requestId"].as_str().unwrap().to_owned();

    let profile_bytes = b"<plist><dict><key>UUID</key><string>55555555-5555-4555-8555-555555555555</string></dict></plist>";
    let profile_sha = sha256_hex(profile_bytes);
    // SHA-256 mismatch rejected.
    assert_eq!(
        backend.command(json!({
            "method": "installWatchProfile",
            "pairId": pair,
            "epoch": epoch,
            "profileBytes": crate::b64::encode(profile_bytes),
            "sha256": sha256_hex(b"different"),
        }))["status"],
        "REJECTED"
    );
    // > 128 KiB profile rejected.
    let huge_profile = vec![b'A'; 128 * 1024 + 1];
    assert_eq!(
        backend.command(json!({
            "method": "installWatchProfile",
            "pairId": pair,
            "epoch": epoch,
            "profileBytes": crate::b64::encode(&huge_profile),
            "sha256": sha256_hex(&huge_profile),
        }))["status"],
        "REJECTED"
    );
    let inst_prof = backend.command(json!({
        "method": "installWatchProfile",
        "pairId": pair,
        "epoch": epoch,
        "profileBytes": crate::b64::encode(profile_bytes),
        "sha256": profile_sha,
    }));
    assert_eq!(inst_prof["status"], "QUEUED");
    let inst_prof_req_id = inst_prof["requestId"].as_str().unwrap().to_owned();

    // Invalid profileUuid rejected, valid accepted.
    assert_eq!(
        backend.command(json!({
            "method": "removeWatchProfile",
            "pairId": pair,
            "epoch": epoch,
            "profileUuid": "../escape",
        }))["status"],
        "REJECTED"
    );
    let rem_prof = backend.command(json!({
        "method": "removeWatchProfile",
        "pairId": pair,
        "epoch": epoch,
        "profileUuid": "55555555-5555-4555-8555-555555555555",
    }));
    assert_eq!(rem_prof["status"], "QUEUED");
    let rem_prof_req_id = rem_prof["requestId"].as_str().unwrap().to_owned();

    // Close child pipe and verify every emitted stdin command line.
    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{finish_req_id}:INSTALL_WATCH_APP_FILE:{upload_id}:{expected_sha}\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{path_req_id}:INSTALL_WATCH_APP_FILE:{path_upload_id}:{path_sha}\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{cancel_req_id}:CANCEL_WATCH_APP_INSTALL\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{refresh_prof_req_id}:REQUEST_WATCH_PROFILES\n"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{inst_prof_req_id}:INSTALL_WATCH_PROFILE_FILE:"
    )));
    assert!(recorded.contains(&format!(
        "DESKTOP_COMMAND_V1:{epoch}:{rem_prof_req_id}:REMOVE_WATCH_PROFILE:55555555-5555-4555-8555-555555555555\n"
    )));

    // Make a staged file read-only to confirm Windows-safe/readonly-safe cleanup in unpairWatch.
    let readonly_staged = dir.join(APP_INSTALL_STAGING_DIR).join("readonly-test.ipa");
    std::fs::write(&readonly_staged, b"stale").unwrap();
    let mut perms = std::fs::metadata(&readonly_staged).unwrap().permissions();
    perms.set_readonly(true);
    std::fs::set_permissions(&readonly_staged, perms).unwrap();

    // Verify unpairWatch cleans staging dir & clears state + carries forward seq on restart.
    let install_seq_before = backend.state.lock().unwrap().watch_app_install_seq;
    let profiles_seq_before = backend.state.lock().unwrap().watch_profiles_seq;
    assert_eq!(
        backend.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert!(!staged_ipa.exists());
    assert!(!readonly_staged.exists());
    let after_install = backend.command(json!({"method": "getWatchAppInstallState"}));
    assert_eq!(after_install["watchAppInstallLive"], false);
    assert!(after_install["watchAppInstall"].is_null());
    let after_profiles = backend.command(json!({"method": "getWatchProfiles"}));
    assert_eq!(after_profiles["watchProfilesLive"], false);
    assert!(after_profiles["watchProfiles"].is_null());

    let install_seq_after = backend.state.lock().unwrap().watch_app_install_seq;
    let profiles_seq_after = backend.state.lock().unwrap().watch_profiles_seq;
    assert_eq!(install_seq_after, install_seq_before + 1);
    assert_eq!(profiles_seq_after, profiles_seq_before + 1);
    backend.reset_state_for_start(true);
    assert_eq!(
        backend.state.lock().unwrap().watch_app_install_seq,
        install_seq_after + 1
    );
    assert_eq!(
        backend.state.lock().unwrap().watch_profiles_seq,
        profiles_seq_after + 1
    );

    // Symlinked app-install-staging directory must NEVER be followed during unpairWatch cleanup.
    let outside_dir = dir.join("outside-staging-victim");
    std::fs::create_dir_all(&outside_dir).unwrap();
    let victim_file = outside_dir.join("keep.ipa");
    std::fs::write(&victim_file, b"KEEP").unwrap();
    let _ = std::fs::remove_dir_all(dir.join(APP_INSTALL_STAGING_DIR));
    std::os::unix::fs::symlink(&outside_dir, dir.join(APP_INSTALL_STAGING_DIR)).unwrap();
    backend.state.lock().unwrap().pair_id = Some(pair.into());
    assert_eq!(
        backend.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert_eq!(std::fs::read(&victim_file).unwrap(), b"KEEP");

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_app_staging_hardening_symlink_purge_epoch_eviction_and_drop() {
    use crate::app_install_staging::{
        APP_INSTALL_STAGING_DIR, AppInstallStaging, StagingError, sha256_hex,
    };

    let pair_a = "11111111-1111-4111-8111-111111111111";
    let pair_b = "99999999-9999-4999-8999-999999999999";
    let epoch_a = "22222222-2222-4222-8222-222222222222";
    let epoch_b = "33333333-3333-4333-8333-333333333333";

    let dir = std::env::temp_dir().join(format!(
        "watch-m4-staging-hardening-{}-{}",
        std::process::id(),
        unix_now_ms()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    // 1. Symlinked app-install-staging directory must be rejected in cancel_upload and begin_upload.
    let outside_dir = dir.join("outside-target");
    std::fs::create_dir_all(&outside_dir).unwrap();
    let victim_id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    let victim_partial = outside_dir.join(format!("{victim_id}.ipa.partial"));
    std::fs::write(&victim_partial, b"KEEP_ME").unwrap();
    std::os::unix::fs::symlink(&outside_dir, dir.join(APP_INSTALL_STAGING_DIR)).unwrap();

    let mut staging = AppInstallStaging::default();
    assert!(!staging.cancel_upload(&dir, victim_id));
    assert_eq!(std::fs::read(&victim_partial).unwrap(), b"KEEP_ME");
    assert!(matches!(
        staging.begin_upload(
            &dir,
            pair_a,
            epoch_a,
            16,
            &sha256_hex(&[1u8; 16]),
            "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb".into(),
        ),
        Err(StagingError::Unavailable(_))
    ));

    // Replace symlink with real directory for remaining tests.
    std::fs::remove_file(dir.join(APP_INSTALL_STAGING_DIR)).unwrap();
    let staging_dir = dir.join(APP_INSTALL_STAGING_DIR);
    std::fs::create_dir_all(&staging_dir).unwrap();

    // 2. purge_expired_with_ttl sweeps .ipa.partial, .ipa, .mobileprovision, and .mobileprovision.partial
    //    (including read-only files) while leaving unrelated files untouched.
    let expired_ipa_partial = staging_dir.join("11111111-1111-4111-8111-111111111111.ipa.partial");
    let expired_ipa = staging_dir.join("22222222-2222-4222-8222-222222222222.ipa");
    let expired_prof = staging_dir.join("33333333-3333-4333-8333-333333333333.mobileprovision");
    let expired_prof_partial =
        staging_dir.join("44444444-4444-4444-8444-444444444444.mobileprovision.partial");
    let unrelated = staging_dir.join("keep-notes.txt");
    for f in [
        &expired_ipa_partial,
        &expired_ipa,
        &expired_prof,
        &expired_prof_partial,
        &unrelated,
    ] {
        std::fs::write(f, b"data").unwrap();
    }
    for ro in [&expired_ipa, &expired_prof] {
        let mut perms = std::fs::metadata(ro).unwrap().permissions();
        perms.set_readonly(true);
        std::fs::set_permissions(ro, perms).unwrap();
    }
    // Fresh files stay with long TTL, then get swept with zero TTL.
    staging.purge_expired_with_ttl(&dir, Duration::from_secs(3600));
    assert!(expired_ipa.exists());
    assert!(expired_prof.exists());
    staging.purge_expired_with_ttl(&dir, Duration::ZERO);
    assert!(!expired_ipa_partial.exists());
    assert!(!expired_ipa.exists());
    assert!(!expired_prof.exists());
    assert!(!expired_prof_partial.exists());
    assert!(unrelated.exists());
    let _ = std::fs::remove_file(&unrelated);

    // 3. begin_upload evicts stale-epoch and stale-pair in-memory uploads before enforcing slot limit (2).
    let id1 = "11111111-1111-4111-8111-000000000001".to_owned();
    let id2 = "11111111-1111-4111-8111-000000000002".to_owned();
    let id3 = "11111111-1111-4111-8111-000000000003".to_owned();
    let id4 = "11111111-1111-4111-8111-000000000004".to_owned();
    let id5 = "11111111-1111-4111-8111-000000000005".to_owned();
    let sha = sha256_hex(&[7u8; 16]);
    assert!(staging.begin_upload(&dir, pair_a, epoch_a, 16, &sha, id1.clone()).is_ok());
    assert!(staging.begin_upload(&dir, pair_a, epoch_a, 16, &sha, id2.clone()).is_ok());
    assert!(staging_dir.join(format!("{id1}.ipa.partial")).exists());
    assert!(staging_dir.join(format!("{id2}.ipa.partial")).exists());
    // 3rd upload on SAME (pair_a, epoch_a) hits slot limit.
    assert!(matches!(
        staging.begin_upload(&dir, pair_a, epoch_a, 16, &sha, id3.clone()),
        Err(StagingError::Rejected("TOO_MANY_UPLOADS", _))
    ));
    // New epoch on same pair evicts dead-epoch uploads & deletes their .ipa.partial files.
    assert!(staging.begin_upload(&dir, pair_a, epoch_b, 16, &sha, id3.clone()).is_ok());
    assert!(!staging_dir.join(format!("{id1}.ipa.partial")).exists());
    assert!(!staging_dir.join(format!("{id2}.ipa.partial")).exists());
    assert!(staging_dir.join(format!("{id3}.ipa.partial")).exists());
    // Fill second slot on (pair_a, epoch_b), then swap pair -> evicts both.
    assert!(staging.begin_upload(&dir, pair_a, epoch_b, 16, &sha, id4.clone()).is_ok());
    assert!(staging.begin_upload(&dir, pair_b, epoch_b, 16, &sha, id5.clone()).is_ok());
    assert!(!staging_dir.join(format!("{id3}.ipa.partial")).exists());
    assert!(!staging_dir.join(format!("{id4}.ipa.partial")).exists());
    assert!(staging_dir.join(format!("{id5}.ipa.partial")).exists());

    // 4. Drop for LinuxBackend calls clear_all(&self.state_dir), removing staged .ipa and .mobileprovision files.
    let drop_dir = dir.join("drop-test");
    std::fs::create_dir_all(&drop_dir).unwrap();
    let src_ipa = drop_dir.join("input.ipa");
    std::fs::write(&src_ipa, b"PK\x03\x04drop-test-ipa").unwrap();
    let prof_bytes = b"<plist><dict/></plist>";
    let (staged_ipa_path, staged_prof_path) = {
        let mut backend = LinuxBackend::new();
        backend.state_dir = drop_dir.clone();
        let ipa = backend
            .app_install_staging
            .stage_app_from_path(
                &drop_dir,
                &src_ipa.to_string_lossy(),
                "66666666-6666-4666-8666-666666666666".into(),
            )
            .ok()
            .expect("stage ipa");
        let prof = backend
            .app_install_staging
            .stage_profile_bytes(
                &drop_dir,
                prof_bytes,
                &sha256_hex(prof_bytes),
                "77777777-7777-4777-8777-777777777777".into(),
            )
            .ok()
            .expect("stage profile");
        assert!(ipa.final_path.is_file());
        assert!(prof.final_path.is_file());
        (ipa.final_path, prof.final_path)
    };
    assert!(!staged_ipa_path.exists(), "Drop must delete staged .ipa");
    assert!(!staged_prof_path.exists(), "Drop must delete staged .mobileprovision");

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn watch_connectivity_offline_online_lifecycle_preserves_bindings_on_reap_and_drop_and_purges_on_unpair() {
    let dir = std::env::temp_dir().join(format!(
        "watch-backend-wc-{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let sock = dir.join("run/wc.sock");
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";

    // 1. Offline pair allows getWatchConnectivityState, approve, rotate, revoke, rejects com.apple.*
    let (binding_id, token1) = {
        let mut backend = LinuxBackend::new_for_test(dir.clone(), Some(sock.clone()));
        {
            let mut st = backend.state.lock().unwrap();
            st.pair_id = Some(pair.into());
        }
        assert!(sock.exists());

        // Rejects com.apple.*
        let bad = backend.command(json!({
            "method": "approveWatchConnectivityPlugin",
            "pairId": pair,
            "pluginName": "Spoof",
            "watchAppBundleId": "com.apple.NanoClock",
        }));
        assert_eq!(bad["status"], "REJECTED");

        // Approve offline
        let approved = backend.command(json!({
            "method": "approveWatchConnectivityPlugin",
            "pairId": pair,
            "pluginName": "Demo Plugin",
            "watchAppBundleId": "com.example.DemoWatch",
        }));
        assert_eq!(approved["status"], "APPROVED");
        let bid = approved["bindingId"].as_str().unwrap().to_owned();
        let tok = approved["clientToken"].as_str().unwrap().to_owned();
        assert_eq!(tok.len(), 64);
        assert_eq!(approved["endpoint"], sock.to_string_lossy().as_ref());

        // Snapshot exposes offline-visible metadata & endpoint
        let snap = backend.command(json!({"method": "snapshot"}));
        assert_eq!(snap["watchConnectivityPair"], pair);
        assert_eq!(snap["watchConnectivityBindingCount"], 1);
        assert_eq!(snap["watchConnectivityPendingApprovalCount"], 0);
        assert_eq!(snap["watchConnectivityEndpoint"], sock.to_string_lossy().as_ref());

        // getWatchConnectivityState matches frozen schema (no plaintext token!)
        let wc_state = backend.command(json!({"method": "getWatchConnectivityState"}));
        assert_eq!(wc_state["status"], "OK");
        assert_eq!(wc_state["watchConnectivityLive"], false);
        assert_eq!(wc_state["watchConnectivity"]["version"], 1);
        assert_eq!(wc_state["watchConnectivity"]["pair"], pair);
        assert!(wc_state["watchConnectivity"].get("epoch").is_none());
        assert_eq!(wc_state["watchConnectivity"]["bindings"].as_array().unwrap().len(), 1);
        assert_eq!(wc_state["watchConnectivity"]["bindings"][0]["bindingId"], bid);
        assert!(wc_state["watchConnectivity"]["bindings"][0].get("clientToken").is_none());

        // Create ephemeral staging file to verify Drop cleans wc-staging/ but preserves wc/bindings.json
        std::fs::create_dir_all(dir.join("wc-staging")).unwrap();
        std::fs::write(dir.join("wc-staging/ephemeral.wc.json"), b"{}").unwrap();
        (bid, tok)
    };
    // After Drop: wc.sock removed, wc-staging cleared, wc/bindings.json PRESERVED!
    assert!(!sock.exists(), "Drop must remove wc.sock");
    assert!(!dir.join("wc-staging/ephemeral.wc.json").exists(), "Drop must clear wc-staging");
    assert!(dir.join("wc/bindings.json").is_file(), "Drop must preserve wc/bindings.json");

    // 2. Reconnect: bindings still persisted; pending_initial_wc_allowlist_epoch pushes WC_SET_ALLOWLIST on snapshot();
    //    reap() clears live WC state & wc-staging while preserving wc/bindings.json!
    let hal_out = dir.join("hal-out.txt");
    let mut backend = LinuxBackend::new_for_test(dir.clone(), Some(sock.clone()));
    let mut child = Command::new("/bin/sh")
        .args(["-c", &format!("cat > \"{}\"", hal_out.display())])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_input(child.stdin.take());
    backend.child = Some(child);
    {
        let mut st = backend.state.lock().unwrap();
        st.pair_id = Some(pair.into());
        st.verified = true;
        st.activated = true;
        st.ready = true;
        st.phase = "OPERATIONAL".into();
        st.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
        st.observe(&format!(
            "DESKTOP_WC_V1:{}",
            json!({
                "version": 1,
                "pair": pair,
                "epoch": epoch,
                "revision": 2,
                "observedAt": 1_766_720_000_000i64,
                "daemonReady": true,
                "firstUnlocked": true,
                "reachableApps": ["com.example.DemoWatch"],
                "discoveredApps": ["com.other.WatchApp"],
                "activeTransfers": []
            })
        ));
    }
    let live_snap = backend.command(json!({"method": "snapshot"}));
    assert_eq!(live_snap["watchConnectivityEpoch"], epoch);
    assert_eq!(live_snap["watchConnectivityRevision"], 2);
    assert_eq!(live_snap["watchConnectivityDaemonReady"], true);
    assert_eq!(live_snap["watchConnectivityReachableCount"], 1);
    assert_eq!(live_snap["watchConnectivityBindingCount"], 1);

    let live_wc = backend.command(json!({"method": "getWatchConnectivityState"}));
    assert_eq!(live_wc["watchConnectivityLive"], true);
    assert_eq!(live_wc["watchConnectivity"]["epoch"], epoch);
    assert_eq!(live_wc["watchConnectivity"]["daemonReady"], true);
    assert_eq!(live_wc["watchConnectivity"]["reachableApps"][0], "com.example.DemoWatch");

    // Rotate token works and returns a distinct 64-hex token.
    let rotated = backend.command(json!({
        "method": "rotateWatchConnectivityToken",
        "pairId": pair,
        "bindingId": binding_id,
    }));
    assert_eq!(rotated["status"], "ROTATED");
    assert_ne!(rotated["clientToken"].as_str().unwrap(), token1);

    // Trigger reap() after child exits: live state & wc-staging cleared, wc/bindings.json preserved!
    std::fs::create_dir_all(dir.join("wc-staging")).unwrap();
    std::fs::write(dir.join("wc-staging/transient.wc.json"), b"{}").unwrap();
    backend.clear_input();
    let deadline = Instant::now() + Duration::from_secs(2);
    while backend.child.is_some() && Instant::now() < deadline {
        backend.reap();
        std::thread::sleep(Duration::from_millis(10));
    }
    assert!(backend.child.is_none());
    assert!(backend.state.lock().unwrap().watch_connectivity.is_none());
    assert!(!dir.join("wc-staging/transient.wc.json").exists(), "reap must clear wc-staging");
    assert!(dir.join("wc/bindings.json").is_file(), "reap must preserve wc/bindings.json");
    let recorded_hal = std::fs::read_to_string(&hal_out).unwrap();
    assert!(
        recorded_hal.contains("WC_SET_ALLOWLIST:com.example.DemoWatch"),
        "expected WC_SET_ALLOWLIST flush on snapshot, got: {recorded_hal}"
    );

    // 3. unpairWatch revokes bindings and deletes wc/, wc-staging/, wc-resources/.
    std::fs::create_dir_all(dir.join("wc-resources/pair")).unwrap();
    std::fs::write(dir.join("wc-resources/pair/file.bin"), b"payload").unwrap();
    assert_eq!(
        backend.command(json!({"method": "unpairWatch", "pairId": pair}))["status"],
        "APPLIED"
    );
    assert!(!dir.join("wc/bindings.json").exists(), "unpair must delete wc/bindings.json");
    assert!(!dir.join("wc-resources/pair/file.bin").exists(), "unpair must delete wc-resources");

    drop(backend);
    let _ = std::fs::remove_dir_all(&dir);
}

#[cfg(unix)]
#[test]
fn watch_connectivity_reply_validation_cross_pair_isolation_and_staged_file_verification() {
    use std::io::{BufRead, BufReader, Cursor, Write};
    use std::os::unix::net::UnixStream;

    let dir = std::env::temp_dir().join(format!(
        "wc-sec-{}-{:x}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .subsec_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let sock = dir.join("run/wc.sock");
    let hal_out = dir.join("hal-out.txt");
    let pair_a = "11111111-1111-4111-8111-111111111111";
    let pair_b = "99999999-9999-4999-8999-999999999999";
    let epoch_a = "22222222-2222-4222-8222-222222222222";

    let mut backend = LinuxBackend::new_for_test(dir.clone(), Some(sock.clone()));
    let mut child = Command::new("/bin/sh")
        .args(["-c", &format!("cat > \"{}\"", hal_out.display())])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_input(child.stdin.take());
    backend.child = Some(child);
    {
        let mut st = backend.state.lock().unwrap();
        st.pair_id = Some(pair_a.into());
        st.verified = true;
        st.activated = true;
        st.ready = true;
        st.phase = "OPERATIONAL".into();
        st.transport_epoch = Some(epoch_a.into());
    }
    backend.wc.set_active_pair(Some(pair_a));

    let approved = backend.command(json!({
        "method": "approveWatchConnectivityPlugin",
        "pairId": pair_a,
        "pluginName": "Sec Plugin",
        "watchAppBundleId": "com.example.SecWatch",
    }));
    assert_eq!(approved["status"], "APPROVED");
    let tok_a = approved["clientToken"].as_str().unwrap().to_owned();

    // Connect and authenticate Pair A client; verify auth ack exposes canonical resourcesDir.
    let mut client_a = UnixStream::connect(&sock).unwrap();
    client_a.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
    writeln!(client_a, r#"{{"op":"auth","token":"{tok_a}"}}"#).unwrap();
    let mut reader_a = BufReader::new(client_a.try_clone().unwrap());
    let mut line = String::new();
    reader_a.read_line(&mut line).unwrap();
    let ack: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(ack["ok"], true);
    let expected_res_dir = std::fs::canonicalize(&dir)
        .unwrap()
        .join("wc-resources")
        .join(pair_a);
    assert_eq!(
        ack["resourcesDir"].as_str(),
        Some(expected_res_dir.to_string_lossy().as_ref())
    );

    // 1. replyMessage accepts non-UUID safe requestId (1..=128 chars) + valid errorCode (0 | 7001..=7019)
    //    and strictly rejects invalid/non-integer errorCodes (NEVER silently turning into 0!).
    let non_uuid_req = "watch-transfer-req/77:alpha";
    writeln!(
        client_a,
        "{}",
        json!({
            "op": "replyMessage",
            "requestId": non_uuid_req,
            "errorCode": 7011
        })
    )
    .unwrap();
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let ok_reply: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(ok_reply["ok"], true);
    let staged_token = ok_reply["token"].as_str().unwrap();
    let staged_json: Value = serde_json::from_str(
        &std::fs::read_to_string(dir.join("wc-staging").join(format!("{staged_token}.wc.json")))
            .unwrap(),
    )
    .unwrap();
    assert_eq!(staged_json["requestId"], non_uuid_req);
    assert_eq!(staged_json["errorCode"], 7011);

    for bad_err in [json!(-1), json!(1), json!(7000), json!(7020), json!("7011"), json!(7011.5)] {
        writeln!(
            client_a,
            "{}",
            json!({
                "op": "replyMessage",
                "requestId": non_uuid_req,
                "errorCode": bad_err
            })
        )
        .unwrap();
        line.clear();
        reader_a.read_line(&mut line).unwrap();
        let bad_resp: Value = serde_json::from_str(&line).unwrap();
        assert_eq!(bad_resp["ok"], false, "expected reject for errorCode={bad_err}");
        assert_eq!(bad_resp["error"], "INVALID_ERROR_CODE");
    }

    // 2. Inbound stagedFilePath verification:
    //    (a) Valid regular file delivers stagedAbsolutePath;
    //    (b) Missing file or symlinked file is dropped fail-closed!
    let pair_a_res_dir = dir.join("wc-resources").join(pair_a).join("incoming");
    std::fs::create_dir_all(&pair_a_res_dir).unwrap();
    let good_file = pair_a_res_dir.join("note.txt");
    std::fs::write(&good_file, b"hello from watch").unwrap();
    let outside_secret = dir.join("outside-secret.txt");
    std::fs::write(&outside_secret, b"TOP_SECRET").unwrap();
    let symlink_file = pair_a_res_dir.join("escape.txt");
    std::os::unix::fs::symlink(&outside_secret, &symlink_file).unwrap();

    backend.wc.dispatch_event(&json!({
        "version": 1,
        "pair": pair_a,
        "epoch": epoch_a,
        "eventId": "33333333-3333-4333-8333-333333333333",
        "communicationId": "com.example.SecWatch",
        "channel": "file",
        "stagedFilePath": "incoming/note.txt",
        "fileName": "note.txt",
        "observedAt": 1_766_720_000_000i64
    }));
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let file_ev: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(file_ev["stagedFilePath"], "incoming/note.txt");
    assert_eq!(
        file_ev["stagedAbsolutePath"].as_str(),
        Some(std::fs::canonicalize(&good_file).unwrap().to_string_lossy().as_ref())
    );

    // Missing file and symlinked file MUST be dropped fail-closed before our next ping reply.
    backend.wc.dispatch_event(&json!({
        "version": 1,
        "pair": pair_a,
        "epoch": epoch_a,
        "eventId": "44444444-4444-4444-8444-444444444444",
        "communicationId": "com.example.SecWatch",
        "channel": "file",
        "stagedFilePath": "incoming/missing.txt",
        "fileName": "missing.txt",
        "observedAt": 1_766_720_000_001i64
    }));
    backend.wc.dispatch_event(&json!({
        "version": 1,
        "pair": pair_a,
        "epoch": epoch_a,
        "eventId": "55555555-5555-4555-8555-555555555555",
        "communicationId": "com.example.SecWatch",
        "channel": "file",
        "stagedFilePath": "incoming/escape.txt",
        "fileName": "escape.txt",
        "observedAt": 1_766_720_000_002i64
    }));
    writeln!(client_a, r#"{{"op":"ping"}}"#).unwrap();
    line.clear();
    reader_a.read_line(&mut line).unwrap();
    let pong: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(pong["op"], "ping", "missing/symlinked file events must be dropped");

    // 3. Cross-pair isolation & stale old-pair cleanup across fresh replacement pairing:
    //    (a) reset_state_for_start(false) disconnects Pair A client immediately so it cannot send to Pair B;
    //    (b) subsequent LINUX_PAIR_ID_V1:<pairB> purges Pair A bindings & wc-resources/<pairA> even though
    //        state.pair_id was cleared to None by reset_state_for_start(false)!
    assert!(dir.join("wc/bindings.json").is_file());
    assert!(good_file.is_file());

    let new_epoch = backend.reset_state_for_start(false);
    assert!(backend.state.lock().unwrap().pair_id.is_none());

    // Pair A client MUST be disconnected immediately (EOF) and cannot re-authenticate.
    line.clear();
    let eof_after_reset = reader_a.read_line(&mut line).unwrap_or(0);
    assert_eq!(eof_after_reset, 0, "Pair A client must disconnect on reset_state_for_start(false)");

    {
        let mut stale_retry = UnixStream::connect(&sock).unwrap();
        stale_retry.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        writeln!(stale_retry, r#"{{"op":"auth","token":"{tok_a}"}}"#).unwrap();
        let mut r = BufReader::new(&stale_retry);
        let mut resp_line = String::new();
        r.read_line(&mut resp_line).unwrap();
        let resp: Value = serde_json::from_str(&resp_line).unwrap();
        assert_eq!(resp["ok"], false);
        assert_eq!(resp["error"], "UNAUTHORIZED");
    }

    // Now simulate HAL emitting LINUX_PAIR_ID_V1:<pairB> after fresh start.
    crate::worker::read_events(
        Cursor::new(format!("LINUX_PAIR_ID_V1:{pair_b}\n").into_bytes()),
        Arc::clone(&backend.state),
        new_epoch,
        dir.clone(),
        Some(Arc::clone(&backend.wc)),
    );
    assert!(
        !dir.join("wc/bindings.json").exists(),
        "LINUX_PAIR_ID_V1:<pairB> after reset_state_for_start(false) must purge old Pair A bindings"
    );
    assert!(
        !dir.join("wc-resources").join(pair_a).exists(),
        "LINUX_PAIR_ID_V1:<pairB> after reset_state_for_start(false) must purge old Pair A wc-resources"
    );
    // Outside symlink target MUST remain untouched!
    assert_eq!(std::fs::read(&outside_secret).unwrap(), b"TOP_SECRET");

    backend.clear_input();
    if let Some(mut c) = backend.child.take() {
        let _ = crate::worker::finish_child(&mut c, Duration::from_secs(2));
    }
    drop(backend);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn apple_account_methods_are_excluded_from_control_socket_and_account_available_without_hci() {
    for method in [
        "getAppleAccountState",
        "getWatchAccounts",
        "getWatchAccountSync",
        "refreshWatchAccounts",
        "refreshWatchAnisette",
        "appleAccountBeginSignIn",
        "appleAccountTriggerTwoFactor",
        "appleAccountSubmitTwoFactorCode",
        "appleAccountRequestSmsCode",
        "appleAccountSubmitSmsCode",
        "appleAccountCancelSignIn",
        "appleAccountSignOut",
        "syncWatchAppleAccount",
        "deleteWatchAppleAccount",
        "respondWatchAccountPrompt",
        "cancelWatchAccountPrompt",
    ] {
        assert!(
            !is_control_socket_method(method),
            "Apple Account method must remain FFI-only: {method}"
        );
    }

    let dir = std::env::temp_dir().join(format!(
        "watch-account-avail-{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("protocol")).unwrap();
    let mut backend = LinuxBackend::new_for_test(dir.clone(), None);
    assert!(!backend.account_available());
    assert_eq!(
        backend.command(json!({"method":"snapshot"}))["capabilities"]["features"]["appleAccount"],
        false
    );

    std::fs::write(&backend.helper, b"stub-helper").unwrap();
    std::fs::write(backend.protocol.join("watch-linux-protocol.jar"), b"stub-jar").unwrap();
    assert!(backend.account_available());

    // Populate companion Apple Account status while completely unpaired & disconnected.
    {
        let mut st = backend.state.lock().unwrap();
        st.observe_apple_account_line(
            &format!(
                "DESKTOP_APPLE_ACCOUNT_V1:{}",
                json!({
                    "version": 1,
                    "revision": 5,
                    "updatedAtMs": 1_766_810_000_000i64,
                    "phase": "SIGNED_IN",
                    "signedIn": true,
                    "authType": "hsa2",
                    "anisetteMode": "companion_proxied",
                    "companionAnisetteConfigured": true,
                    "hasPet": true,
                    "hasPlt": true,
                    "hasIdmsData": true,
                    "hasPassbookAuth": false,
                    "serviceTokenNames": ["com.apple.gs.idms.pet"],
                    "trustedDeviceChallengeSent": false,
                    "trustedPhones": []
                })
            ),
            (1u64 << 63) | 1,
        );
    }
    let snap = backend.command(json!({"method":"snapshot"}));
    assert_eq!(snap["capabilities"]["features"]["appleAccount"], true);
    assert_eq!(snap["appleAccountRevision"], 5);
    assert_eq!(snap["appleAccountUpdatedAt"], 1_766_810_000_000i64);
    assert_eq!(snap["appleAccountPhase"], "SIGNED_IN");
    assert_eq!(snap["appleAccountSignedIn"], true);
    assert_eq!(snap["appleAccountHasPendingPrompt"], false);
    assert_eq!(snap["appleAccountSeq"], 1);

    let acct_resp = backend.command(json!({"method":"getAppleAccountState"}));
    assert_eq!(acct_resp["status"], "OK");
    assert_eq!(acct_resp["appleAccount"]["phase"], "SIGNED_IN");
    assert_eq!(acct_resp["appleAccountRevision"], 5);
    assert_eq!(acct_resp["appleAccountUpdatedAt"], 1_766_810_000_000i64);
    assert_eq!(acct_resp["appleAccountSeq"], 1);

    // reset_state_for_start preserves apple_account & apple_account_seq, advances watch_accounts_seq & watch_account_sync_seq.
    let prev_accounts_seq = backend.state.lock().unwrap().watch_accounts_seq;
    let prev_sync_seq = backend.state.lock().unwrap().watch_account_sync_seq;
    let new_epoch = backend.reset_state_for_start(true);
    {
        let mut st = backend.state.lock().unwrap();
        assert!(st.apple_account.is_some());
        assert_eq!(st.apple_account_seq, 1);
        assert_eq!(st.apple_account_revision, Some(5));
        assert_eq!(st.watch_accounts_seq, prev_accounts_seq.wrapping_add(1));
        assert_eq!(st.watch_account_sync_seq, prev_sync_seq.wrapping_add(1));

        // Fresh JVM process (different source_epoch) can publish revision 1 cleanly.
        assert!(st.observe_apple_account_line(
            &format!(
                "DESKTOP_APPLE_ACCOUNT_V1:{}",
                json!({
                    "version": 1,
                    "revision": 1,
                    "updatedAtMs": 1_766_810_005_000i64,
                    "phase": "IDLE",
                    "signedIn": false,
                    "companionAnisetteConfigured": false,
                    "hasPet": false,
                    "hasPlt": false,
                    "hasIdmsData": false,
                    "hasPassbookAuth": false,
                    "serviceTokenNames": [],
                    "trustedDeviceChallengeSent": false,
                    "trustedPhones": []
                })
            ),
            new_epoch,
        ));
        assert_eq!(st.apple_account_revision, Some(1));
        assert!(!st.apple_account_signed_in);
        assert_eq!(st.apple_account_seq, 2);
    }

    drop(backend);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn awa1_tlv_framing_request_zeroization_and_initial_accounts_pull() {
    let dir = std::env::temp_dir().join(format!(
        "watch-account-tlv-{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let capture_path = dir.join("captured.txt");

    let mut backend = LinuxBackend::new_for_test(dir.clone(), None);
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let prompt_idn = "33333333-3333-4333-8333-333333333333";

    let mut child = Command::new("/bin/sh")
        .args(["-c", &format!("cat > '{}'", capture_path.display())])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_input(child.stdin.take());
    backend.child = Some(child);
    {
        let mut st = backend.state.lock().unwrap();
        st.phase = "OPERATIONAL".into();
        st.ready = true;
        st.verified = true;
        st.activated = true;
        st.pair_id = Some(pair.into());
        st.transport_epoch = Some(epoch.into());
        st.pending_initial_accounts_epoch = Some(epoch.into());
    }

    // snapshot() triggers maybe_request_initial_accounts().
    let _ = backend.command(json!({"method":"snapshot"}));

    // Begin sign-in with companion_proxied + HTTPS URL.
    let mut begin_req = json!({
        "method": "appleAccountBeginSignIn",
        "appleIdB64": crate::b64::encode(b"alice@example.com"),
        "passwordB64": crate::b64::encode(b"s3cr3t!"),
        "anisetteMode": "companion_proxied",
        "companionAnisetteUrl": "https://anisette.example.com"
    });
    let res = backend.cmd_apple_account_begin_sign_in(&mut begin_req);
    assert_eq!(res["status"], "QUEUED");
    assert_eq!(res["accepted"], true);
    assert!(res["requestId"].is_string());
    // Secret keys must have been removed/zeroized from request map immediately!
    assert!(begin_req.get("appleIdB64").is_none());
    assert!(begin_req.get("passwordB64").is_none());
    assert!(begin_req.get("companionAnisetteUrl").is_none());

    // HTTP URL must be rejected AND still wipe secret keys.
    let mut bad_url_req = json!({
        "method": "appleAccountBeginSignIn",
        "appleIdB64": crate::b64::encode(b"alice@example.com"),
        "passwordB64": crate::b64::encode(b"s3cr3t!"),
        "anisetteMode": "companion_proxied",
        "companionAnisetteUrl": "http://insecure.example.com"
    });
    let bad_res = backend.cmd_apple_account_begin_sign_in(&mut bad_url_req);
    assert_eq!(bad_res["status"], "REJECTED");
    assert_eq!(bad_res["accepted"], false);
    assert_eq!(bad_res["errorCode"], "INVALID_ANISETTE_URL");
    assert!(bad_url_req.get("passwordB64").is_none());

    // Trigger 2FA, submit 2FA, request SMS, submit SMS, cancel, signOut(removeFromWatch), sync, delete, respond/cancel prompt.
    assert_eq!(
        backend.command(json!({"method":"appleAccountTriggerTwoFactor"}))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"appleAccountSubmitTwoFactorCode",
            "twoFactorCodeB64": crate::b64::encode(b"123456")
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"appleAccountRequestSmsCode",
            "phoneId": 7
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"appleAccountSubmitSmsCode",
            "phoneId": 7,
            "twoFactorCodeB64": crate::b64::encode(b"654321")
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({"method":"appleAccountCancelSignIn"}))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"appleAccountSignOut",
            "removeFromWatch": true
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"syncWatchAppleAccount",
            "pairId": pair,
            "epoch": epoch,
            "accountType": "com.apple.account.AppleAccount",
            "skipInventoryCheck": true,
            "rawPasswordB64": crate::b64::encode(b"one-time-pw")
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"deleteWatchAppleAccount",
            "pairId": pair,
            "epoch": epoch,
            "accountType": "com.apple.account.iTunesStore"
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"respondWatchAccountPrompt",
            "pairId": pair,
            "epoch": epoch,
            "promptIdn": prompt_idn,
            "credentialB64": crate::b64::encode(b"prompt-secret")
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"cancelWatchAccountPrompt",
            "pairId": pair,
            "epoch": epoch,
            "promptIdn": prompt_idn
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"refreshWatchAccounts",
            "pairId": pair,
            "epoch": epoch
        }))["status"],
        "QUEUED"
    );
    assert_eq!(
        backend.command(json!({
            "method":"refreshWatchAnisette",
            "pairId": pair,
            "epoch": epoch
        }))["status"],
        "QUEUED"
    );

    // Close stdin and wait for cat to finish flushing captured lines.
    backend.clear_input();
    if let Some(mut c) = backend.child.take() {
        let _ = crate::worker::finish_child(&mut c, Duration::from_secs(2));
    }

    let captured = std::fs::read_to_string(&capture_path).unwrap();
    let lines: Vec<&str> = captured.lines().collect();
    assert!(lines[0].ends_with(":REQUEST_WATCH_ACCOUNTS"));
    assert!(lines[lines.len() - 2].ends_with(":REQUEST_WATCH_ACCOUNTS"));
    assert!(lines[lines.len() - 1].ends_with(":REQUEST_WATCH_ANISETTE"));

    // Decode every DESKTOP_APPLE_ACCOUNT_SEND_V1 line and verify AWA1 TLV structure.
    let awa_lines: Vec<Vec<u8>> = lines
        .iter()
        .filter_map(|l| l.strip_prefix("DESKTOP_APPLE_ACCOUNT_SEND_V1:"))
        .map(|b64| crate::b64::decode(b64).expect("valid base64"))
        .collect();
    assert_eq!(awa_lines.len(), 11);

    let parse_tlv = |frame: &[u8]| -> (u8, Vec<(u8, Vec<u8>)>) {
        assert_eq!(&frame[..4], b"AWA1");
        assert_eq!(frame[4], 1);
        let action = frame[5];
        let count = frame[6] as usize;
        let mut idx = 7;
        let mut fields = Vec::with_capacity(count);
        for _ in 0..count {
            let tag = frame[idx];
            let len = u16::from_be_bytes([frame[idx + 1], frame[idx + 2]]) as usize;
            idx += 3;
            fields.push((tag, frame[idx..idx + len].to_vec()));
            idx += len;
        }
        assert_eq!(idx, frame.len(), "no trailing bytes allowed");
        (action, fields)
    };

    let expected_actions = [2u8, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
    for (frame, expected_action) in awa_lines.iter().zip(expected_actions) {
        let (action, _fields) = parse_tlv(frame);
        assert_eq!(action, expected_action);
    }

    // Spot check key fields: BEGIN_SIGN_IN (2), REQUEST_SMS_CODE (5), SIGN_OUT (8), SYNC (9), RESPOND_PROMPT (11).
    let (_, f2) = parse_tlv(&awa_lines[0]);
    assert!(f2.iter().any(|(t, v)| *t == 0x01 && v == b"alice@example.com"));
    assert!(f2.iter().any(|(t, v)| *t == 0x02 && v == b"s3cr3t!"));
    assert!(f2.iter().any(|(t, v)| *t == 0x03 && v == b"companion_proxied"));
    assert!(f2.iter().any(|(t, v)| *t == 0x04 && v == b"https://anisette.example.com"));

    let (_, f5) = parse_tlv(&awa_lines[3]);
    assert!(f5.iter().any(|(t, v)| *t == 0x06 && v == &7i32.to_be_bytes()));

    let (_, f8) = parse_tlv(&awa_lines[6]);
    assert!(f8.iter().any(|(t, v)| *t == 0x07 && v == &[0x01]));

    let (_, f9) = parse_tlv(&awa_lines[7]);
    assert!(f9.iter().any(|(t, v)| *t == 0x08 && v == b"com.apple.account.AppleAccount"));
    assert!(f9.iter().any(|(t, v)| *t == 0x07 && v == &[0x02]));
    assert!(f9.iter().any(|(t, v)| *t == 0x09 && v == b"one-time-pw"));

    let (_, f11) = parse_tlv(&awa_lines[9]);
    assert!(f11.iter().any(|(t, v)| *t == 0x0A && v == prompt_idn.as_bytes()));
    assert!(f11.iter().any(|(t, v)| *t == 0x0B && v == b"prompt-secret"));

    drop(backend);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn unpair_and_stop_reap_account_child_and_wipe_sealed_vault_safely() {
    let dir = std::env::temp_dir().join(format!(
        "watch-account-unpair-{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("identity")).unwrap();
    let vault_path = dir.join("identity/apple-account.sealed");
    std::fs::write(&vault_path, b"SECRET_SEALED_VAULT_BYTES").unwrap();

    let mut backend = LinuxBackend::new_for_test(dir.clone(), None);
    let pair = "11111111-1111-4111-8111-111111111111";
    {
        let mut st = backend.state.lock().unwrap();
        st.pair_id = Some(pair.into());
        st.apple_account = Some(json!({"phase":"SIGNED_IN","signedIn":true}));
        st.apple_account_signed_in = true;
    }

    // Attach an offline account_child that exits cleanly on STOP.
    let mut acct_child = Command::new("/bin/sh")
        .args(["-c", "read -r line; test \"$line\" = STOP"])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_account_input(acct_child.stdin.take());
    backend.account_child = Some(acct_child);

    // stop() MUST stop & reap account_child even when self.child.is_none()!
    assert_eq!(backend.command(json!({"method":"stop"}))["status"], "IDLE");
    assert!(backend.account_child.is_none());

    // Re-attach another account_child to test lock-safe unpairWatch().
    let mut acct_child2 = Command::new("/bin/sh")
        .args(["-c", "read -r line; test \"$line\" = STOP"])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_account_input(acct_child2.stdin.take());
    backend.account_child = Some(acct_child2);

    let seq_before = backend.state.lock().unwrap().apple_account_seq;
    assert_eq!(
        backend.command(json!({"method":"unpairWatch","pairId":pair}))["status"],
        "APPLIED"
    );
    assert!(backend.account_child.is_none());
    assert!(!vault_path.exists(), "apple-account.sealed must be deleted");
    {
        let st = backend.state.lock().unwrap();
        assert!(st.apple_account.is_none());
        assert!(!st.apple_account_signed_in);
        assert_eq!(st.apple_account_seq, seq_before.wrapping_add(1));
    }

    // Verify symlink guard: unpairWatch must NEVER follow or overwrite a symlink target!
    let outside = dir.join("outside-target.bin");
    std::fs::write(&outside, b"DO_NOT_TOUCH").unwrap();
    std::os::unix::fs::symlink(&outside, &vault_path).unwrap();
    assert_eq!(
        backend.command(json!({"method":"unpairWatch"}))["status"],
        "APPLIED"
    );
    assert_eq!(std::fs::read(&outside).unwrap(), b"DO_NOT_TOUCH");

    // watch_direct beginSignIn when Watch is not connected returns UNAVAILABLE (not REJECTED)
    // and still wipes sensitive request keys.
    let mut offline_direct = json!({
        "method": "appleAccountBeginSignIn",
        "appleIdB64": crate::b64::encode(b"alice@example.com"),
        "passwordB64": crate::b64::encode(b"s3cr3t!"),
        "anisetteMode": "watch_direct"
    });
    let direct_res = backend.cmd_apple_account_begin_sign_in(&mut offline_direct);
    assert_eq!(direct_res["status"], "UNAVAILABLE");
    assert_eq!(direct_res["accepted"], false);
    assert_eq!(direct_res["errorCode"], "WATCH_NOT_CONNECTED");
    assert!(offline_direct.get("appleIdB64").is_none());
    assert!(offline_direct.get("passwordB64").is_none());

    drop(backend);
    let _ = std::fs::remove_dir_all(&dir);
}


#[test]
fn wallet_staging_upload_fast_path_remove_and_offline_readiness_probe() {
    let dir = std::env::temp_dir().join(format!(
        "watch-wallet-a5-{}",
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    let mut backend = LinuxBackend::new_for_test(dir.clone(), None);
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let unique_id = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    // Feature watchWallet must reflect `available()` (false when helper/jar absent), NOT literal true!
    let snap_unavailable = backend.command(json!({"method":"snapshot"}));
    assert_eq!(snap_unavailable["capabilities"]["features"]["watchWallet"], false);

    // Offline readiness works BEFORE Watch is connected or paired!
    backend.readiness_probe_override = Some(Arc::new(|| crate::state::LocalReadinessProbe {
        probe_revision: 0,
        last_probe_at_ms: 1_766_900_000_000,
        apple_pay_endpoint_reachable: Some(true),
        apns_endpoint_reachable: Some(true),
        app_store_bag_reachable: Some(true),
        app_store_cdn_reachable: Some(true),
        probe_via_socks_proxy: false,
        last_probe_error_code: None,
    }));

    let offline_before = backend.command(json!({"method":"getWatchReadinessState"}));
    assert_eq!(offline_before["status"], "OK");
    assert_eq!(offline_before["accepted"], true);
    assert_eq!(offline_before["watchReadinessLive"], false);
    assert_eq!(offline_before["watchReadiness"]["lastProbeAtMs"], 0);
    assert!(offline_before["watchReadiness"]["applePayEndpointReachable"].is_null());

    // First offline refreshWatchReadiness queues probe; immediate second hits 5 s cooldown.
    let refresh1 = backend.command(json!({"method":"refreshWatchReadiness"}));
    assert_eq!(refresh1["status"], "QUEUED");
    assert_eq!(refresh1["accepted"], true);
    assert!(refresh1["requestId"].is_null());

    let refresh_rl = backend.command(json!({"method":"refreshWatchReadiness"}));
    assert_eq!(refresh_rl["status"], "REJECTED");
    assert_eq!(refresh_rl["accepted"], false);
    assert_eq!(refresh_rl["errorCode"], "RATE_LIMITED");

    // Wait for background override probe thread to publish.
    let deadline = Instant::now() + Duration::from_secs(2);
    loop {
        let st = backend.command(json!({"method":"getWatchReadinessState"}));
        if st["watchReadiness"]["lastProbeAtMs"] == 1_766_900_000_000i64 {
            assert_eq!(st["watchReadiness"]["applePayEndpointReachable"], true);
            assert_eq!(st["watchReadiness"]["apnsEndpointReachable"], true);
            assert_eq!(st["watchReadiness"]["appStoreBagReachable"], true);
            assert_eq!(st["watchReadiness"]["appStoreCdnReachable"], true);
            assert_eq!(st["watchReadiness"]["probeViaSocksProxy"], false);
            break;
        }
        assert!(Instant::now() < deadline, "timed out waiting for probe result");
        std::thread::sleep(Duration::from_millis(10));
    }

    // Offline flat camelCase metadata projected in snapshot().
    let snap_offline = backend.command(json!({"method":"snapshot"}));
    assert_eq!(snap_offline["watchReadinessLastProbeAt"], 1_766_900_000_000i64);
    assert_eq!(snap_offline["watchReadinessPasscodeKnown"], false);
    assert!(snap_offline.get("watchReadinessPair").is_none());

    // Connected Wallet commands fail with UNAVAILABLE/WATCH_NOT_CONNECTED when disconnected.
    let off_refresh = backend.command(json!({"method":"refreshWatchWallet"}));
    assert_eq!(off_refresh["status"], "UNAVAILABLE");
    assert_eq!(off_refresh["errorCode"], "WATCH_NOT_CONNECTED");

    // Attach mock connected worker capturing stdin commands.
    let cmd_log = dir.join("wallet-cmds.log");
    let mut child = Command::new("/bin/sh")
        .args(["-c", &format!("cat > \"{}\"", cmd_log.display())])
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    backend.set_input(child.stdin.take());
    backend.child = Some(child);
    {
        let mut st = backend.state.lock().unwrap();
        st.pair_id = Some(pair.into());
        st.transport_epoch = Some(epoch.into());
        st.ready = true;
        st.verified = true;
        st.phase = "OPERATIONAL".into();
    }

    // Session mismatch rejected.
    let bad_session = backend.command(json!({
        "method": "removeWatchWalletPass",
        "pairId": pair,
        "epoch": "99999999-9999-4999-8999-999999999999",
        "uniqueId": unique_id
    }));
    assert_eq!(bad_session["status"], "REJECTED");
    assert_eq!(bad_session["errorCode"], "SESSION_MISMATCH");

    // Invalid uniqueId rejected.
    let bad_uid = backend.command(json!({
        "method": "removeWatchWalletPass",
        "pairId": pair,
        "epoch": epoch,
        "uniqueId": "not-valid-unique-id"
    }));
    assert_eq!(bad_uid["status"], "REJECTED");
    assert_eq!(bad_uid["errorCode"], "INVALID_ARGUMENT");

    // Valid removeWatchWalletPass queues DESKTOP_COMMAND_V1:...:WATCH_WALLET_REMOVE:<uid>.
    let rm_ok = backend.command(json!({
        "method": "removeWatchWalletPass",
        "pairId": pair,
        "epoch": epoch,
        "uniqueId": unique_id
    }));
    assert_eq!(rm_ok["status"], "QUEUED");
    assert_eq!(rm_ok["accepted"], true);
    assert!(rm_ok["requestId"].as_str().is_some());

    // Chunked base64 upload: begin -> append -> finish.
    let pass_bytes = b"PK\x03\x04demo-wallet-pass-payload-0123456789";
    let pass_sha = crate::staging_fs::sha256_hex(pass_bytes);
    let begin = backend.command(json!({
        "method": "beginWatchWalletPassUpload",
        "pairId": pair,
        "epoch": epoch,
        "totalBytes": pass_bytes.len(),
        "sha256": pass_sha
    }));
    assert_eq!(begin["status"], "UPLOADING");
    assert_eq!(begin["byteOffset"], 0);
    let upload_id = begin["uploadId"].as_str().unwrap().to_owned();

    let append1 = backend.command(json!({
        "method": "appendWatchWalletPassUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": upload_id,
        "byteOffset": 0,
        "chunk": crate::b64::encode(&pass_bytes[..12])
    }));
    assert_eq!(append1["status"], "UPLOADING");
    assert_eq!(append1["byteOffset"], 12);

    // Offset mismatch rejected.
    let bad_off = backend.command(json!({
        "method": "appendWatchWalletPassUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": upload_id,
        "byteOffset": 0,
        "chunk": crate::b64::encode(&pass_bytes[12..])
    }));
    assert_eq!(bad_off["status"], "REJECTED");
    assert_eq!(bad_off["errorCode"], "OFFSET_MISMATCH");

    let append2 = backend.command(json!({
        "method": "appendWatchWalletPassUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": upload_id,
        "byteOffset": 12,
        "chunk": crate::b64::encode(&pass_bytes[12..])
    }));
    assert_eq!(append2["status"], "UPLOADING");
    assert_eq!(append2["byteOffset"], pass_bytes.len());

    let finish = backend.command(json!({
        "method": "finishWatchWalletPassUpload",
        "pairId": pair,
        "epoch": epoch,
        "uploadId": upload_id,
        "sha256": pass_sha
    }));
    assert_eq!(finish["status"], "QUEUED");
    assert_eq!(finish["accepted"], true);
    assert_eq!(finish["uploadId"], upload_id);
    assert!(
        dir.join("wallet-pass-staging")
            .join(format!("{upload_id}.pkpass"))
            .is_file()
    );

    // Desktop fast-path rejects symlinks, accepts regular <= 4 MiB file matching sha256.
    let src_file = dir.join("sample.pkpass");
    std::fs::write(&src_file, pass_bytes).unwrap();
    let symlink_src = dir.join("link.pkpass");
    std::os::unix::fs::symlink(&src_file, &symlink_src).unwrap();
    let sym_res = backend.command(json!({
        "method": "stageWatchWalletPassFromPath",
        "pairId": pair,
        "epoch": epoch,
        "filePath": symlink_src.to_string_lossy(),
        "sha256": pass_sha
    }));
    assert_eq!(sym_res["status"], "REJECTED");
    assert_eq!(sym_res["errorCode"], "SYMLINK_REJECTED");

    let fast_ok = backend.command(json!({
        "method": "stageWatchWalletPassFromPath",
        "pairId": pair,
        "epoch": epoch,
        "filePath": src_file.to_string_lossy(),
        "sha256": pass_sha
    }));
    assert_eq!(fast_ok["status"], "QUEUED");
    assert_eq!(fast_ok["accepted"], true);
    assert_eq!(fast_ok["totalBytes"], pass_bytes.len());

    // Connected refreshWatchReadiness (after clearing cooldown) emits WATCH_READINESS_REFRESH
    // and includes watchReadinessLive/Seq/Revision/ObservedAt on BOTH QUEUED and RATE_LIMITED!
    {
        let mut st = backend.state.lock().unwrap();
        st.set_watch_readiness_live(crate::state::WatchReadinessLive {
            pair: pair.into(),
            epoch: epoch.into(),
            revision: 2,
            updated_at_ms: 1_766_900_000_001,
            passcode_known: true,
            has_passcode_set: Some(true),
            is_passcode_locked: Some(false),
            unlock_with_phone_enabled: Some(false),
            passcode_source: "passbook_provisioning".into(),
            internet_relay_enabled: true,
            internet_relay_legacy_s3: false,
            proxy_announcement_acknowledged: true,
            active_relay_flows: 0,
            total_relay_flows_connected: 1,
            total_relay_flows_failed: 0,
            socks_proxy_configured: false,
            socks_proxy_host_rules_count: 0,
        });
    }
    backend.last_readiness_probe_started = None;
    let refresh_online = backend.command(json!({"method":"refreshWatchReadiness"}));
    assert_eq!(refresh_online["status"], "QUEUED");
    assert_eq!(refresh_online["watchReadinessLive"], true);
    assert!(refresh_online["watchReadinessSeq"].as_u64().is_some());
    assert!(refresh_online["watchReadinessRevision"].as_i64().unwrap() >= 2);
    assert_eq!(refresh_online["watchReadinessObservedAt"], 1_766_900_000_001i64);
    assert!(refresh_online["requestId"].as_str().is_some());

    let refresh_online_rl = backend.command(json!({"method":"refreshWatchReadiness"}));
    assert_eq!(refresh_online_rl["status"], "REJECTED");
    assert_eq!(refresh_online_rl["errorCode"], "RATE_LIMITED");
    assert_eq!(refresh_online_rl["watchReadinessLive"], true);
    assert!(refresh_online_rl["watchReadinessSeq"].as_u64().is_some());
    assert!(refresh_online_rl["watchReadinessRevision"].as_i64().unwrap() >= 2);
    assert_eq!(refresh_online_rl["watchReadinessObservedAt"], 1_766_900_000_001i64);

    // LOW-1: getWatchReadinessState validates optional pairId/epoch when connected.
    let get_readiness_ok = backend.command(json!({
        "method": "getWatchReadinessState",
        "pairId": pair,
        "epoch": epoch
    }));
    assert_eq!(get_readiness_ok["status"], "OK");
    assert_eq!(get_readiness_ok["watchReadinessLive"], true);

    let get_readiness_bad_pair = backend.command(json!({
        "method": "getWatchReadinessState",
        "pairId": "99999999-9999-4999-8999-999999999999"
    }));
    assert_eq!(get_readiness_bad_pair["status"], "REJECTED");
    assert_eq!(get_readiness_bad_pair["errorCode"], "SESSION_MISMATCH");

    let get_readiness_bad_epoch = backend.command(json!({
        "method": "getWatchReadinessState",
        "epoch": "99999999-9999-4999-8999-999999999999"
    }));
    assert_eq!(get_readiness_bad_epoch["status"], "REJECTED");
    assert_eq!(get_readiness_bad_epoch["errorCode"], "SESSION_MISMATCH");

    let get_readiness_invalid_online = backend.command(json!({
        "method": "getWatchReadinessState",
        "pairId": "not-a-uuid"
    }));
    assert_eq!(get_readiness_invalid_online["status"], "REJECTED");
    assert_eq!(get_readiness_invalid_online["errorCode"], "SESSION_MISMATCH");

    // reset_state_for_start preserves local_readiness_probe while bumping seqs & clearing live wallet!
    {
        let mut st = backend.state.lock().unwrap();
        st.watch_wallet = Some(json!({"pair":pair,"epoch":epoch}));
    }
    let _ = backend.reset_state_for_start(true);
    {
        let st = backend.state.lock().unwrap();
        assert!(st.watch_wallet.is_none());
        assert!(st.watch_readiness_live.is_none());
        assert!(st.local_readiness_probe.is_some());
    }

    // Offline invalid pairId on getWatchReadinessState returns INVALID_ARGUMENT,
    // while valid UUID offline is accepted.
    backend.child = None;
    let get_readiness_invalid_offline = backend.command(json!({
        "method": "getWatchReadinessState",
        "pairId": "not-a-uuid"
    }));
    assert_eq!(get_readiness_invalid_offline["status"], "REJECTED");
    assert_eq!(get_readiness_invalid_offline["errorCode"], "INVALID_ARGUMENT");
    let get_readiness_valid_offline = backend.command(json!({
        "method": "getWatchReadinessState",
        "pairId": "99999999-9999-4999-8999-999999999999"
    }));
    assert_eq!(get_readiness_valid_offline["status"], "OK");
    assert_eq!(get_readiness_valid_offline["watchReadinessLive"], false);

    // Drop cleans up wallet-pass-staging files and finishes mock child.
    drop(backend);
    let logged = std::fs::read_to_string(&cmd_log).unwrap();
    assert!(logged.contains(&format!("WATCH_WALLET_REMOVE:{unique_id}")));
    assert!(logged.contains(&format!("WATCH_WALLET_ADD:{upload_id}:{pass_sha}")));
    assert!(logged.contains("WATCH_READINESS_REFRESH"));
    assert!(
        !dir.join("wallet-pass-staging")
            .join(format!("{upload_id}.pkpass"))
            .exists(),
        "Drop must clean wallet-pass-staging"
    );
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn wallet_readiness_probe_interleaves_ipv4_ipv6_and_splits_port_budgets() {
    use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};

    // 4 AAAA records preceding 2 A records -> alternates v4/v6 and caps at 4 addresses.
    let v6_1 = SocketAddr::new(IpAddr::V6(Ipv6Addr::new(0x2620, 0x149, 0, 0, 0, 0, 0, 1)), 5223);
    let v6_2 = SocketAddr::new(IpAddr::V6(Ipv6Addr::new(0x2620, 0x149, 0, 0, 0, 0, 0, 2)), 5223);
    let v6_3 = SocketAddr::new(IpAddr::V6(Ipv6Addr::new(0x2620, 0x149, 0, 0, 0, 0, 0, 3)), 5223);
    let v6_4 = SocketAddr::new(IpAddr::V6(Ipv6Addr::new(0x2620, 0x149, 0, 0, 0, 0, 0, 4)), 5223);
    let v4_1 = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(17, 57, 144, 1)), 5223);
    let v4_2 = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(17, 57, 144, 2)), 5223);

    let interleaved = super::wallet::interleave_probe_addrs([
        v6_1, v6_2, v6_3, v6_4, v4_1, v4_1, v4_2,
    ]);
    assert_eq!(interleaved, vec![v4_1, v6_1, v4_2, v6_2]);

    // Single-family list still caps at 4 addresses.
    let v6_5 = SocketAddr::new(IpAddr::V6(Ipv6Addr::new(0x2620, 0x149, 0, 0, 0, 0, 0, 5)), 443);
    let v6_only = super::wallet::interleave_probe_addrs([v6_1, v6_2, v6_3, v6_4, v6_5]);
    assert_eq!(v6_only, vec![v6_1, v6_2, v6_3, v6_4]);

    // Per-port budget: 2 s for multi-port (APNs :5223 -> :443), 4 s for single-port,
    // always capped by remaining wall deadline.
    assert_eq!(
        super::wallet::port_probe_budget(2, Duration::from_secs(5)),
        Duration::from_secs(2)
    );
    assert_eq!(
        super::wallet::port_probe_budget(1, Duration::from_secs(5)),
        Duration::from_secs(4)
    );
    assert_eq!(
        super::wallet::port_probe_budget(2, Duration::from_millis(1200)),
        Duration::from_millis(1200)
    );

    // Fair per-address budget splitting with 500 ms floor (capped by remaining port/wall deadline).
    assert_eq!(
        super::wallet::addr_probe_timeout(Duration::from_secs(2), Duration::from_secs(5), 4),
        Some(Duration::from_millis(500))
    );
    assert_eq!(
        super::wallet::addr_probe_timeout(Duration::from_secs(4), Duration::from_secs(5), 4),
        Some(Duration::from_secs(1))
    );
    assert_eq!(
        super::wallet::addr_probe_timeout(Duration::from_millis(750), Duration::from_secs(5), 3),
        Some(Duration::from_millis(500))
    );
    assert_eq!(
        super::wallet::addr_probe_timeout(
            Duration::from_secs(2),
            Duration::from_millis(300),
            4
        ),
        Some(Duration::from_millis(300))
    );
    assert_eq!(
        super::wallet::addr_probe_timeout(Duration::ZERO, Duration::from_secs(5), 2),
        None
    );
    assert_eq!(
        super::wallet::addr_probe_timeout(Duration::from_secs(2), Duration::ZERO, 2),
        None
    );
}

#[test]
fn set_weather_cities_validates_strictly_gates_readiness_emits_wire_and_wipes_on_unpair() {
    assert!(!is_control_socket_method("setWeatherCities"));

    let dir = std::env::temp_dir().join(format!(
        "watch-weather-cities-test-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    // Offline / unpaired must return UNAVAILABLE for valid payloads, REJECTED for invalid payloads.
    let mut idle = LinuxBackend::new_for_test(dir.clone(), None);
    let valid_payload = json!([
        {
            "name": "  Chicago  ",
            "latitude": 41.8781136,
            "longitude": -87.6297982,
            "timeZone": "America/Chicago"
        },
        {
            "name": "Null Island",
            "latitude": -0.0,
            "longitude": 0.0,
            "timeZone": "UTC"
        }
    ])
    .to_string();
    assert_eq!(
        idle.command(json!({"method": "setWeatherCities", "cities": valid_payload}))["status"],
        "UNAVAILABLE"
    );
    assert_eq!(
        idle.command(json!({"method": "setWeatherCities", "cities": "[]"}))["status"],
        "UNAVAILABLE"
    );
    assert_eq!(
        idle.command(json!({"method": "setWeatherCities"}))["status"],
        "REJECTED"
    );

    // Online happy path + strict rejection matrix.
    let out_file = dir.join("weather-stdin.txt");
    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    backend.state_dir = dir.clone();
    let epoch = "22222222-2222-4222-8222-222222222222";

    // Missing epoch fails closed with UNAVAILABLE.
    assert_eq!(
        backend.command(json!({"method": "setWeatherCities", "cities": valid_payload}))["status"],
        "UNAVAILABLE"
    );
    backend.state.lock().unwrap().transport_epoch = Some(epoch.into());

    // Invalid payloads must return REJECTED without emitting stdin lines.
    let too_many: Vec<Value> = (0..51)
        .map(|i| {
            json!({
                "name": format!("City {i}"),
                "latitude": i as f64 * 0.1,
                "longitude": i as f64 * 0.1,
                "timeZone": "UTC"
            })
        })
        .collect();
    let oversized_json = format!(
        r#"[{{"name":"{}","latitude":1.0,"longitude":2.0,"timeZone":"UTC"}}]"#,
        "a".repeat(WEATHER_CITIES_MAX_JSON_BYTES)
    );
    let invalid_cases = [
        json!({"method": "setWeatherCities", "cities": 123}),
        json!({"method": "setWeatherCities", "cities": ""}),
        json!({"method": "setWeatherCities", "cities": "not-json"}),
        json!({"method": "setWeatherCities", "cities": "{}"}),
        // Unknown key rejected (strict 4-key allowlist).
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"Chicago","latitude":41.8,"longitude":-87.6,"timeZone":"America/Chicago","extra":1}]"#}),
        // Missing key rejected.
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"Chicago","latitude":41.8,"longitude":-87.6}]"#}),
        // Duplicate normalized coordinates (-0.0 == 0.0).
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":-0.0,"longitude":10.0,"timeZone":"UTC"},{"name":"B","latitude":0.0,"longitude":10.0,"timeZone":"UTC"}]"#}),
        // Out-of-range latitude/longitude.
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":90.1,"longitude":0.0,"timeZone":"UTC"}]"#}),
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":0.0,"longitude":-180.1,"timeZone":"UTC"}]"#}),
        // Control characters in name or timeZone.
        json!({"method": "setWeatherCities", "cities": "[{\"name\":\"Bad\\nName\",\"latitude\":1.0,\"longitude\":2.0,\"timeZone\":\"UTC\"}]"}),
        // Invalid IANA timeZone syntax.
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":1.0,"longitude":2.0,"timeZone":"America/New York"}]"#}),
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":1.0,"longitude":2.0,"timeZone":"/UTC"}]"#}),
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":1.0,"longitude":2.0,"timeZone":"America//Chicago"}]"#}),
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"A","latitude":1.0,"longitude":2.0,"timeZone":"../etc/passwd"}]"#}),
        // Blank name or over-length name.
        json!({"method": "setWeatherCities", "cities": r#"[{"name":"   ","latitude":1.0,"longitude":2.0,"timeZone":"UTC"}]"#}),
        json!({"method": "setWeatherCities", "cities": serde_json::to_string(&vec![json!({"name": "x".repeat(129), "latitude": 1.0, "longitude": 2.0, "timeZone": "UTC"})]).unwrap()}),
        // > 50 cities.
        json!({"method": "setWeatherCities", "cities": serde_json::to_string(&too_many).unwrap()}),
        // > 32 KiB JSON.
        json!({"method": "setWeatherCities", "cities": oversized_json}),
    ];
    for case in invalid_cases {
        assert_eq!(
            backend.command(case.clone())["status"],
            "REJECTED",
            "expected REJECTED for {case}"
        );
    }

    // Valid non-empty list queues with UUID requestId and canonical normalized payload.
    let res = backend.command(json!({"method": "setWeatherCities", "cities": valid_payload}));
    assert_eq!(res["status"], "QUEUED");
    let req_id = res["requestId"].as_str().unwrap().to_owned();
    assert!(token(&req_id));

    // Empty list [] is valid for clearing Watch saved cities.
    let clear_res = backend.command(json!({"method": "setWeatherCities", "cities": "[]"}));
    assert_eq!(clear_res["status"], "QUEUED");
    let clear_req_id = clear_res["requestId"].as_str().unwrap().to_owned();
    assert!(token(&clear_req_id));

    backend.clear_input();
    let _ = crate::worker::finish_child(&mut backend.child.take().unwrap(), Duration::from_secs(2));
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    let lines: Vec<&str> = recorded.lines().collect();
    assert_eq!(lines.len(), 2);

    let expected_prefix = format!("DESKTOP_COMMAND_V1:{epoch}:{req_id}:SYNC_WEATHER_LOCATIONS:");
    assert!(lines[0].starts_with(&expected_prefix));
    let decoded_bytes = crate::b64::decode(&lines[0][expected_prefix.len()..]).unwrap();
    let decoded_json: Value = serde_json::from_slice(&decoded_bytes).unwrap();
    assert_eq!(decoded_json[0]["name"], "Chicago");
    assert_eq!(decoded_json[0]["latitude"], 41.8781136);
    assert_eq!(decoded_json[0]["longitude"], -87.6297982);
    assert_eq!(decoded_json[0]["timeZone"], "America/Chicago");
    assert_eq!(decoded_json[1]["name"], "Null Island");
    assert_eq!(decoded_json[1]["latitude"].as_f64().unwrap().to_bits(), 0.0_f64.to_bits());
    assert_eq!(decoded_json[1]["longitude"].as_f64().unwrap().to_bits(), 0.0_f64.to_bits());
    assert_eq!(decoded_json[1]["timeZone"], "UTC");

    let clear_prefix = format!("DESKTOP_COMMAND_V1:{epoch}:{clear_req_id}:SYNC_WEATHER_LOCATIONS:");
    assert_eq!(lines[1], format!("{clear_prefix}{}", crate::b64::encode(b"[]")));

    // Unpair wipes weather-locations-mirror alongside app-prefs-mirror.
    let mirror_pair_dir = dir
        .join("weather-locations-mirror")
        .join("4a8c08cd-7bdb-5718-b9f6-316651d517b5");
    std::fs::create_dir_all(&mirror_pair_dir).unwrap();
    let mirror_file = mirror_pair_dir.join("mirror.bin");
    std::fs::write(&mirror_file, b"WLM1secret").unwrap();
    assert!(mirror_file.exists());

    let unpair_res = backend.command(json!({"method": "unpairWatch"}));
    assert_eq!(unpair_res["status"], "APPLIED");
    assert!(!mirror_file.exists());
    assert!(!dir.join("weather-locations-mirror").exists());

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn reset_software_update_checkpoint_maps_without_build_and_is_ffi_only() {
    assert!(!is_control_socket_method("resetSoftwareUpdateCheckpoint"));

    let mut idle = LinuxBackend::new();
    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";
    let epoch = "22222222-2222-4222-8222-222222222222";
    assert_eq!(
        idle.command(json!({
            "method": "resetSoftwareUpdateCheckpoint",
            "pairId": pair,
            "epoch": epoch
        }))["status"],
        "UNAVAILABLE"
    );

    let out_file = std::env::temp_dir().join(format!(
        "watch-reset-update-checkpoint-{}.txt",
        std::process::id()
    ));
    let mut backend = with_child(Command::new("/bin/sh").args([
        "-c",
        &format!("cat > \"{}\"", out_file.display()),
    ]));
    backend.state.lock().unwrap().transport_epoch = Some(epoch.into());

    // Wrong epoch or wrong pair fails closed as UNAVAILABLE.
    assert_eq!(
        backend.command(json!({
            "method": "resetSoftwareUpdateCheckpoint",
            "pairId": pair,
            "epoch": "33333333-3333-4333-8333-333333333333"
        }))["status"],
        "UNAVAILABLE"
    );
    assert_eq!(
        backend.command(json!({
            "method": "resetSoftwareUpdateCheckpoint",
            "pairId": "33333333-3333-4333-8333-333333333333",
            "epoch": epoch
        }))["status"],
        "UNAVAILABLE"
    );

    // Succeeds WITHOUT a "build" field and even when state.update is None.
    assert_eq!(
        backend.command(json!({
            "method": "resetSoftwareUpdateCheckpoint",
            "pairId": pair,
            "epoch": epoch
        }))["status"],
        "QUEUED"
    );

    backend.clear_input();
    let _ = crate::worker::finish_child(
        &mut backend.child.take().unwrap(),
        Duration::from_secs(2),
    );
    let recorded = std::fs::read_to_string(&out_file).unwrap();
    let _ = std::fs::remove_file(&out_file);
    assert_eq!(
        recorded.trim_end(),
        format!("WATCH_UPDATE_COMMAND_V1:{epoch}:UPDATE_RESET_CHECKPOINT")
    );
}
