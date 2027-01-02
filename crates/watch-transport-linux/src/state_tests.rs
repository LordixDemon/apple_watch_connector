#[test]
fn accepts_every_field_the_protocol_publishes() {
    let json = r#"{"pairId":"11111111-1111-4111-8111-111111111111","epoch":"22222222-2222-4222-8222-222222222222","known":true,"phase":"AVAILABLE","observedAt":1,"installAttempted":false,"scanCompleted":false,"targetVersion":"10.6.2","targetBuild":"21U594","installedVersion":"10.3.1","installedBuild":"21S651","downloadBytes":1,"requiredSpaceBytes":2,"progress":null,"stalled":false,"termsAccepted":false,"termsAvailable":true,"termsRequests":0,"errorCode":null,"errorDomain":null,"errorDiagnostic":null}"#;
    let state: watch_core::update::Observation = serde_json::from_str(json).unwrap();
    assert!(state.valid() && state.terms_available);
}
use super::*;
#[test]
fn desktop_face_list_requires_current_verified_session() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let mut state = State { ready:true, verified:true, activated:true,
        pair_id:Some(pair.into()), ..State::default() };
    state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
    let event = json!({"pair":pair,"epoch":epoch,"time":100,"complete":true,
        "orderKnown":true,"selectionKnown":true,"active":pair,"order":[pair],
        "catalog":"{}","catalogComplete":true,
        "rows":[{"id":pair,"bundle":"test","configurationBytes":2,"configuration":"{}"}]});
    let line = format!("DESKTOP_FACES_V1:{event}");
    state.observe(&line.replace(epoch, pair));
    assert!(state.face_list.is_none());
    state.observe(&line);
    assert_eq!(state.face_list.as_ref().unwrap()["active"], pair);
    assert_eq!(state.face_list.as_ref().unwrap()["catalog"], "{}");
    state.observe(&line.replace("configurationBytes\":2", "configurationBytes\":3").replace("time\":100","time\":101"));
    assert_eq!(state.face_list.as_ref().unwrap()["time"], 100);
    state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{pair}"));
    assert!(state.face_list.is_none());
}

#[test]
fn ota_observations_are_owned_by_both_pair_and_transport_epoch() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let mut state = State {
        ready: true,
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        ..State::default()
    };
    state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
    let observation = json!({"pairId":pair,"epoch":epoch,"known":true,"phase":"AVAILABLE",
        "observedAt":100000,"scanCompleted":true,"installAttempted":false,
        "installedVersion":"26.2","installedBuild":"23S303","targetVersion":"27.0.1",
        "targetBuild":"24R365","downloadBytes":null,"requiredSpaceBytes":null,"progress":null,
        "stalled":false,"termsAccepted":true,"errorCode":null});
    let publish = |value: &Value| format!("WATCH_UPDATE_V1:{value}");
    let before = state.journal.len();
    state.observe(&publish(&observation));
    assert_eq!(
        state.update.as_ref().unwrap().phase,
        watch_core::update::Phase::Available
    );
    assert_eq!(state.journal.len(), before);
    for field in ["pairId", "epoch"] {
        let mut foreign = observation.clone();
        foreign[field] = json!("33333333-3333-4333-8333-333333333333");
        foreign["targetBuild"] = json!("24R366");
        state.observe(&publish(&foreign));
        assert_eq!(
            state.update.as_ref().unwrap().target_build.as_deref(),
            Some("24R365")
        );
    }
    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(state.update.is_none());
    state.observe(&publish(&observation));
    assert!(state.update.is_none());
}
#[test]
fn native_transport_failure_keeps_its_cause_after_worker_exit() {
    let mut state = State::default();
    state.observe(
        "[WatchHal] [T+123ms] WINDOWS HCI FAILED: USB HCI ACL read endpoint 0x82: IO error",
    );
    state.observe("[WatchHal] WINDOWS SESSION FAILED: Broken pipe");
    assert_eq!(state.phase, "FAILED");
    assert!(state.error.as_deref().unwrap().contains("endpoint 0x82"));
    assert!(!state.ready);
}
#[test]
fn late_events_cannot_revive_stopped_or_failed_sessions() {
    for failure in [false, true] {
        let mut state = State {
            ready: true,
            ids_ready: true,
            verified: true,
            activated: true,
            pair_id: Some("4a8c08cd-7bdb-5718-b9f6-316651d517b5".into()),
            ..State::default()
        };
        if failure {
            state.observe("LINUX_OUTPUT_FAILED");
        } else {
            state.begin_stop();
        }
        let phase = state.phase.clone();
        state.observe("OPERATIONAL IDS READY: same activated pair;");
        state.observe("EVENT:SETUP_COMPLETE:operational");
        state.observe("BRIDGE_TRANSPORT_V1:DOWN");
        assert_eq!(state.phase, phase);
        assert!(!state.ready && !state.ids_ready);
        assert!(state.verified && state.activated);
    }
}
#[test]
fn setup_failure_clears_live_readiness() {
    let mut state = State {
        ready: true,
        ids_ready: true,
        ..State::default()
    };
    state.observe("WATCH_SETUP_PHASE_V1:FAILED");
    assert_eq!(state.phase, "FAILED");
    assert!(!state.ready && !state.ids_ready);
    assert!(state.error.is_some());
}
#[test]
fn stored_pair_is_visible_but_does_not_claim_a_live_connection() {
    let directory =
        std::env::temp_dir().join(format!("watch-public-pair-{}", std::process::id()));
    std::fs::create_dir_all(directory.join("identity")).unwrap();
    std::fs::write(directory.join("identity/pair-public.json"), br#"{"pairId":"4a8c08cd-7bdb-5718-b9f6-316651d517b5","productType":"Watch7,5","activationConfirmed":true,"protocolVerified":false}"#).unwrap();
    let mut state = State::default();
    state.restore_public_pair(&directory);
    assert!(state.pair_id.is_some());
    assert!(state.activated);
    assert!(!state.verified);
    assert!(!state.ready);
    std::fs::remove_dir_all(directory).unwrap();
}
#[test]
fn packet_noise_does_not_erase_activation_rejection() {
    let mut state = State::default();
    state.observe("PBBRIDGE ACTIVATION FAILED RX: Invalid activation signature");
    for _ in 0..100 {
        state.observe("[ERTM TX] RR: reqSeq=11");
    }
    assert_eq!(state.phase, "ACTIVATION_REJECTED");
    assert!(state.error.is_some());
    assert_eq!(state.journal.len(), 1);
    assert!(!state.ready);
}
#[test]
fn operational_link_loss_clears_readiness_but_keeps_the_confirmed_pair() {
    let mut state = State {
        verified: true,
        activated: true,
        pair_id: Some("4a8c08cd-7bdb-5718-b9f6-316651d517b5".into()),
        ..State::default()
    };
    state.observe(
        "OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled.",
    );
    assert!(state.ready);
    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(!state.ready);
    assert!(state.verified);
    assert!(state.pair_id.is_some());
    assert_eq!(state.phase, "RECONNECTING");
}
#[test]
fn sent_sync_and_activation_never_create_a_ready_watch() {
    let mut state = State::default();
    state.observe("WATCH_SETUP_PHASE_V1:ACTIVATED");
    state.observe("WATCH_SETUP_PHASE_V1:WAITING_FOR_WATCH");
    state.observe("EVENT:SETUP_COMPLETE:operational");
    assert!(state.activated);
    assert!(!state.ready);
    state.observe("LINUX_PAIR_ID_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5");
    state.observe("EVENT:SETUP_COMPLETE:operational");
    assert!(state.ready);
}
#[test]
fn stale_discovery_and_private_envelopes_are_rejected() {
    let mut state = State::default();
    state.observe("WATCH_DISCOVERED_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5:Watch7,5:26.2:-40");
    assert!(state.devices.is_empty());
    state.phase = "DISCOVERING".into();
    state.observe("WATCH_DISCOVERED_V1:4a8c08cd-7bdb-5718-b9f6-316651d517b5:Watch7,5:26.2:-40");
    assert_eq!(state.devices.len(), 1);
    state.observe("BOND_SECRET_V1:private");
    assert_eq!(state.phase, "FAILED");
    assert!(!state.journal.iter().any(|line| line.contains("private")));
}

#[test]
fn base64_codec_roundtrips_and_rejects_malformed_input() {
    for sample in [b"".as_slice(), b"a", b"ab", b"abc", b"apple@icloud.com", b"\x00\xff\x7f"] {
        let encoded = crate::b64::encode(sample);
        assert_eq!(crate::b64::decode(&encoded).as_deref(), Some(sample));
    }
    for bad in ["abc", "ab=c", "====", "YWJj====", "Zm9*", "Z==="] {
        assert!(crate::b64::decode(bad).is_none(), "{bad}");
    }
}

#[test]
fn activation_challenge_and_alert_update_phase_without_leaking_secrets() {
    let mut state = State::default();
    let account_b64 = crate::b64::encode(b"owner@example.com");
    state.observe(&format!(
        "ACTIVATION-CHALLENGE-V1:7:FMIPLock:{account_b64}:login,password:retry"
    ));
    assert_eq!(state.phase, "ACTIVATION_INPUT");
    let ch = state.activation_challenge.as_ref().unwrap();
    assert_eq!(ch.id, 7);
    assert_eq!(ch.fields, vec!["login", "password"]);
    assert!(ch.message.contains("rejected the previous attempt"));
    assert!(!state.journal.iter().any(|l| l.contains(&account_b64)));

    let title_b64 = crate::b64::encode("Activation Alert".as_bytes());
    let msg_b64 = crate::b64::encode("Unlock on iCloud".as_bytes());
    state.observe(&format!("ACTIVATION-ALERT-V1:9:{title_b64}:{msg_b64}"));
    let alert = state.activation_challenge.as_ref().unwrap();
    assert_eq!(alert.id, 9);
    assert_eq!(alert.title, "Activation Alert");
    assert_eq!(alert.message, "Unlock on iCloud");
    assert!(alert.fields.is_empty());

    state.observe("WATCH_SETUP_PHASE_V1:ACTIVATED");
    assert!(state.activation_challenge.is_none());
}

#[test]
fn desktop_about_and_settings_require_ready_and_settings_persist_until_pair_change() {
    let mut state = State::default();
    let about_line = r#"DESKTOP_ABOUT_V1:{"observedAt":1750000000123,"batteryLevel":84,"isCharging":true,"chargingObserved":true,"availableStorageBytes":123456,"numberOfApps":5,"numberOfSongs":2,"numberOfPhotos":10,"purgeableSpaceBytes":100,"userDeletableSpaceBytes":50}"#;
    let settings_line = r#"DESKTOP_WATCH_SETTINGS_V1:{"RIGHT_WRIST":{"value":true,"observedAt":1750000000500}}"#;
    state.observe(about_line);
    state.observe(settings_line);
    assert!(state.about.is_none() && state.watch_settings.is_empty());

    state.pair_id = Some("11111111-1111-4111-8111-111111111111".into());
    state.ready = true;
    state.observe(about_line);
    state.observe(settings_line);
    assert_eq!(
        state.about.as_ref().unwrap().get("batteryLevel").and_then(Value::as_i64),
        Some(84)
    );
    assert_eq!(
        state
            .watch_settings
            .get("RIGHT_WRIST")
            .and_then(|s| s.value.as_ref())
            .and_then(WatchSettingValue::as_bool),
        Some(true)
    );

    // Transient link loss clears ephemeral About telemetry but preserves Watch settings.
    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(state.about.is_none());
    assert_eq!(
        state
            .watch_settings
            .get("RIGHT_WRIST")
            .and_then(|s| s.value.as_ref())
            .and_then(WatchSettingValue::as_bool),
        Some(true)
    );

    // Switching to a different pairId clears previous pair's Watch settings.
    state.observe("LINUX_PAIR_ID_V1:22222222-2222-4222-8222-222222222222");
    assert!(state.watch_settings.is_empty());
}

#[test]
fn journal_retains_200_lines_and_le_link_summary_survives_failure() {
    let mut state = State::default();
    state.observe(
        "[WatchHal] [T+100ms] LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B).",
    );
    assert_eq!(
        state.le_link_summary.as_deref(),
        Some(
            "LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B)."
        )
    );
    for index in 0..240 {
        state.observe(&format!("[WatchHal] diagnostic line {index}"));
    }
    assert_eq!(state.journal.len(), JOURNAL_MAX_LINES);
    assert!(state.journal.back().unwrap().contains("diagnostic line 239"));
    state.observe("[WatchHal] WINDOWS SESSION FAILED: SMP Pairing Response timed out after 20000 ms");
    assert_eq!(state.phase, "FAILED");
    assert!(
        state
            .le_link_summary
            .as_deref()
            .is_some_and(|summary| summary.contains("tx=251B,rx=251B"))
    );

    let mut skipped = State::default();
    skipped.observe(
        "[WatchHal] [T+50ms] LE LINK NEGOTIATION SKIPPED: handle=0x0040 localControllerEdl=false localController2mPhy=false.",
    );
    assert_eq!(
        skipped.le_link_summary.as_deref(),
        Some(
            "LE LINK NEGOTIATION SKIPPED: handle=0x0040 localControllerEdl=false localController2mPhy=false."
        )
    );
    skipped.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(skipped.le_link_summary.is_none());
}

#[test]
fn discovery_v2_parses_s1_to_s4_including_legacy_without_product_type() {
    let mut state = State {
        phase: "DISCOVERING".into(),
        ..State::default()
    };
    let t4 = "11111111-1111-4111-8111-111111111111";
    let t3 = "22222222-2222-4222-8222-222222222222";
    let t2 = "33333333-3333-4333-8333-333333333333";
    let t1 = "44444444-4444-4444-8444-444444444444";

    state.observe(&format!(
        "[WatchHal] [T+00123ms|Δ0012ms] WATCH_DISCOVERED_V2:{{\"token\":\"{t4}\",\"productType\":\"Watch7,1\",\"displayName\":\"Watch7,1\",\"watchOs\":\"11.2\",\"rssi\":-48,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
    ));
    state.observe(&format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{t3}\",\"displayName\":\"Apple Watch (Legacy S3)\",\"watchOs\":\"watchOS 6-11\",\"rssi\":-55,\"strategy\":3,\"authStyles\":[\"PIN\",\"OOB_KEY\"]}}"
    ));
    state.observe(&format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{t2}\",\"displayName\":\"Apple Watch (Legacy S2)\",\"rssi\":-60,\"strategy\":2,\"experimental\":true,\"authStyles\":[\"NUMERIC_COMPARISON\"]}}"
    ));
    state.observe(&format!(
        "[WatchHal] [T+00200ms|Δ0015ms] WATCH_DISCOVERED_V2:{{\"token\":\"{t1}\",\"displayName\":\"Apple Watch (Legacy S1)\",\"rssi\":-65,\"strategy\":1}}"
    ));

    assert_eq!(state.devices.len(), 4);
    assert_eq!(state.devices[0].value["id"], t4);
    assert_eq!(state.devices[0].value["strategy"], 4);
    assert_eq!(state.devices[0].value["experimental"], false);
    assert_eq!(state.devices[0].value["authStyles"], json!(["PIN", "OPTICAL"]));
    assert_eq!(state.devices[0].value["productType"], "Watch7,1");

    assert_eq!(state.devices[1].value["strategy"], 3);
    assert_eq!(state.devices[1].value["experimental"], true);
    assert!(state.devices[1].value["productType"].is_null());
    assert_eq!(state.devices[1].value["authStyles"], json!(["PIN", "OOB_KEY"]));

    assert_eq!(state.devices[2].value["strategy"], 2);
    assert_eq!(state.devices[2].value["experimental"], true);
    assert_eq!(
        state.devices[2].value["authStyles"],
        json!(["NUMERIC_COMPARISON"])
    );

    assert_eq!(state.devices[3].value["id"], t1);
    assert_eq!(state.devices[3].value["displayName"], "Apple Watch (Legacy S1)");
    assert_eq!(state.devices[3].value["name"], "Apple Watch (Legacy S1)");
    assert_eq!(state.devices[3].value["strategy"], 1);
    assert_eq!(state.devices[3].value["experimental"], true);
    assert_eq!(state.devices[3].value["authStyles"], json!(["PIN"]));
    assert!(state.devices[3].value["productType"].is_null());
    assert!(state.devices[3].value["watchOs"].is_null());
}

#[test]
fn discovery_v1_and_v2_deduplicate_without_erasing_v2_metadata() {
    let mut state = State {
        phase: "DISCOVERING".into(),
        ..State::default()
    };
    let t_v2_first = "11111111-1111-4111-8111-111111111111";
    let t_v1_first = "22222222-2222-4222-8222-222222222222";

    state.observe(&format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{t_v2_first}\",\"productType\":\"Watch7,5\",\"displayName\":\"Apple Watch Ultra 2\",\"watchOs\":\"11.4\",\"rssi\":-50,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
    ));
    state.observe(&format!(
        "[WatchHal] [T+10ms|Δ1ms] WATCH_DISCOVERED_V1:{t_v2_first}:Watch7,5:26.2:-37"
    ));
    assert_eq!(state.devices.len(), 1);
    assert_eq!(state.devices[0].value["rssi"], -37);
    assert_eq!(state.devices[0].value["displayName"], "Apple Watch Ultra 2");
    assert_eq!(state.devices[0].value["strategy"], 4);
    assert_eq!(state.devices[0].value["experimental"], false);
    assert_eq!(state.devices[0].value["authStyles"], json!(["PIN", "OPTICAL"]));

    state.observe(&format!(
        "WATCH_DISCOVERED_V1:{t_v1_first}:Watch6,10:10.6:-58"
    ));
    assert_eq!(state.devices.len(), 2);
    assert_eq!(state.devices[1].value["strategy"], 4);
    assert_eq!(state.devices[1].value["experimental"], false);
    assert_eq!(state.devices[1].value["displayName"], "Watch6,10");

    state.observe(&format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{t_v1_first}\",\"productType\":\"Watch6,10\",\"displayName\":\"Apple Watch SE\",\"watchOs\":\"10.6\",\"rssi\":-44,\"strategy\":4,\"experimental\":false,\"authStyles\":[\"PIN\",\"OPTICAL\"]}}"
    ));
    assert_eq!(state.devices.len(), 2);
    assert_eq!(state.devices[1].value["rssi"], -44);
    assert_eq!(state.devices[1].value["displayName"], "Apple Watch SE");
    assert_eq!(state.devices[1].value["authStyles"], json!(["PIN", "OPTICAL"]));
}

#[test]
fn discovery_v2_rejects_oversized_malformed_and_invalid_fields() {
    let valid = "11111111-1111-4111-8111-111111111111";
    let mut idle = State::default();
    idle.observe(&format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"Watch7,5\",\"rssi\":-40,\"strategy\":4}}"
    ));
    assert!(idle.devices.is_empty());

    let mut state = State {
        phase: "DISCOVERING".into(),
        ..State::default()
    };
    let oversized_name = "A".repeat(480);
    let oversized_line = format!(
        "WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"{oversized_name}\",\"rssi\":-40,\"strategy\":4}}"
    );
    assert!(oversized_line.len() - "WATCH_DISCOVERED_V2:".len() > 512);

    let too_long_display = "A".repeat(81);
    let too_long_meta = "Watch".to_string() + &"1".repeat(44);
    assert_eq!(too_long_meta.len(), 49);

    for invalid in [
        oversized_line,
        "WATCH_DISCOVERED_V2:not-json".to_owned(),
        "WATCH_DISCOVERED_V2:[]".to_owned(),
        "WATCH_DISCOVERED_V2:{\"token\":\"bad-uuid\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4}".to_owned(),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"   \",\"rssi\":-40,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"{too_long_display}\",\"rssi\":-40,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"productType\":\"{too_long_meta}\",\"rssi\":-40,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"watchOs\":\"{too_long_meta}\",\"rssi\":-40,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-128,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":21,\"strategy\":4}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":0}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":5}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4,\"experimental\":\"no\"}}"),
        format!("WATCH_DISCOVERED_V2:{{\"token\":\"{valid}\",\"displayName\":\"W\",\"rssi\":-40,\"strategy\":4,\"authStyles\":[\"BAD_STYLE\"]}}"),
    ] {
        state.observe(&invalid);
        assert!(state.devices.is_empty(), "expected rejection for {invalid}");
    }
}

#[test]
fn restore_public_pair_reads_pairing_strategy_and_legacy_product_type() {
    let dir = std::env::temp_dir().join(format!(
        "watch-public-pair-strategy-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("identity")).unwrap();
    let pair = "4a8c08cd-7bdb-5718-b9f6-316651d517b5";

    std::fs::write(
        dir.join("identity/pair-public.json"),
        format!(
            r#"{{"pairId":"{pair}","productType":"Watch7,5","activationConfirmed":true,"protocolVerified":true}}"#
        ),
    )
    .unwrap();
    let mut defaulted = State::default();
    defaulted.restore_public_pair(&dir);
    assert_eq!(defaulted.pairing_strategy, Some(4));
    assert_eq!(defaulted.product.as_deref(), Some("Watch7,5"));

    std::fs::write(
        dir.join("identity/pair-public.json"),
        format!(
            r#"{{"pairId":"{pair}","productType":"Apple Watch (Legacy S1)","pairingStrategy":1,"activationConfirmed":true,"ownerConfirmed":true}}"#
        ),
    )
    .unwrap();
    let mut legacy = State::default();
    legacy.restore_public_pair(&dir);
    assert_eq!(legacy.pairing_strategy, Some(1));
    assert_eq!(legacy.product.as_deref(), Some("Apple Watch (Legacy S1)"));
    assert!(legacy.verified);

    let too_long_product = "Apple Watch ".to_string() + &"X".repeat(37);
    assert_eq!(too_long_product.len(), 49);
    std::fs::write(
        dir.join("identity/pair-public.json"),
        format!(
            r#"{{"pairId":"{pair}","productType":"{too_long_product}","pairingStrategy":9}}"#
        ),
    )
    .unwrap();
    let mut invalid = State::default();
    invalid.restore_public_pair(&dir);
    assert_eq!(invalid.pair_id.as_deref(), Some(pair));
    assert_eq!(invalid.pairing_strategy, None);
    assert_eq!(invalid.product, None);

    std::fs::write(
        dir.join("identity/pair-public.json"),
        format!(
            r#"{{"pairId":"{pair}","productType":"Series 2 Custom","pairingStrategy":2,"activationConfirmed":true,"ownerConfirmed":true}}"#
        ),
    )
    .unwrap();
    let mut custom_legacy = State::default();
    custom_legacy.restore_public_pair(&dir);
    assert_eq!(custom_legacy.pair_id.as_deref(), Some(pair));
    assert_eq!(custom_legacy.pairing_strategy, Some(2));
    assert_eq!(custom_legacy.product.as_deref(), Some("Series 2 Custom"));

    std::fs::write(
        dir.join("identity/pair-public.json"),
        format!(
            r#"{{"pairId":"{pair}","pairingStrategy":1,"activationConfirmed":true,"ownerConfirmed":true}}"#
        ),
    )
    .unwrap();
    let mut absent_product = State::default();
    absent_product.restore_public_pair(&dir);
    assert_eq!(absent_product.pair_id.as_deref(), Some(pair));
    assert_eq!(absent_product.pairing_strategy, Some(1));
    assert_eq!(absent_product.product, None);

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn pairing_strategy_marker_and_legacy_pin_prompt_update_state() {
    let mut state = State::default();
    assert_eq!(state.pairing_strategy, None);

    state.observe("PAIRING_STRATEGY_V1:3");
    assert_eq!(state.pairing_strategy, Some(3));
    state.observe("[WatchHal] [T+10ms|Δ1ms] PAIRING_STRATEGY_V1:2");
    assert_eq!(state.pairing_strategy, Some(2));
    state.observe("PAIRING_STRATEGY_V1:5");
    state.observe("PAIRING_STRATEGY_V1:0");
    assert_eq!(state.pairing_strategy, Some(2));

    state.observe("PIN_REQUIRED: enter the six-digit code shown by the Watch");
    assert_eq!(state.phase, "PIN_REQUIRED");
    state.phase = "PAIRING_SECURITY".into();
    state.observe("PIN_REQUIRED: [EXPERIMENTAL] enter Watch PIN");
    assert_eq!(state.phase, "PIN_REQUIRED");
    state.phase = "PAIRING_SECURITY".into();
    state.observe("LEGACY_PIN_PROMPT_V1: [EXPERIMENTAL] Enter 6-digit passcode shown on Apple Watch via PIN:XXXXXX.");
    assert_eq!(state.phase, "PIN_REQUIRED");
}

#[test]
fn legacy_ids_bt_link_utun_milestones_advance_phase_and_model_without_faking_ready() {
    let mut state = State {
        phase: "PAIRING_SECURITY".into(),
        ..State::default()
    };
    state.observe("PAIRING_STRATEGY_V1:2");
    state.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=Watch OS version=4.3.1 build=15T567 model=Watch3,1 ctrlVer=1 pairingProto=6 compat=1..6; payload bytes logged=false.",
    );
    state.observe("WATCH_SETUP_PHASE_V1:CONFIGURING");
    assert_eq!(state.pairing_strategy, Some(2));
    assert_eq!(state.product.as_deref(), Some("Watch3,1"));
    assert_eq!(state.phase, "CONFIGURING");
    assert!(!state.ids_ready);
    assert!(!state.ready);

    state.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink DATA CHANNEL READY: name=UTunDelivery-Default-Urgent-D localPort=1025 remotePort=4100 handshakeVer=1",
    );
    assert!(state.ids_ready);
    assert_eq!(state.phase, "IDS");
    assert!(!state.ready);
    assert!(!state.activated);
    assert!(!state.verified);

    let mut reconnect = State {
        phase: "CONNECTING".into(),
        ..State::default()
    };
    reconnect.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S2 localCID=0x0042 remoteCID=0x0104 fcs=false.",
    );
    assert_eq!(reconnect.phase, "CONFIGURING");
    assert!(!reconnect.ready);
}

#[test]
fn verified_operational_legacy_s2_reconnect_reaches_operational_and_supports_software_update() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let mut state = State {
        phase: "RECONNECTING".into(),
        pair_id: Some(pair.into()),
        pairing_strategy: Some(2),
        verified: true,
        activated: true,
        ..State::default()
    };
    state.observe("PAIRING_STRATEGY_V1:2");
    state.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S2 localCID=0x0042 remoteCID=0x0404 fcs=false resumeSync=false.",
    );
    assert_eq!(state.phase, "CONFIGURING");
    assert!(!state.ready);

    state.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=Watch OS version=5.3 build=16U569 model=Watch3,4 ctrlVer=5 pairingProto=12 compat=0..12 capFlags=0xFF svcMin=7; payload bytes logged=false.",
    );
    assert_eq!(state.product.as_deref(), Some("Watch3,4"));
    state.observe(
        "[WatchHal] [EXPERIMENTAL LEGACY] IDSBTLink DATA CHANNEL READY: name=UTunDelivery-Default-Urgent localPort=1025 remotePort=4100 handshakeVer=1",
    );
    state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
    state.observe(
        "[WatchHal] OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled.",
    );
    assert_eq!(state.phase, "OPERATIONAL");
    assert!(state.ready);
    assert!(state.ids_ready);
    assert_eq!(state.transport_epoch.as_deref(), Some(epoch));

    let ota_obs = json!({
        "pairId": pair,
        "epoch": epoch,
        "known": true,
        "phase": "AVAILABLE",
        "observedAt": 100000,
        "scanCompleted": true,
        "installAttempted": false,
        "installedVersion": "5.3",
        "installedBuild": "16U569",
        "targetVersion": "8.8.1",
        "targetBuild": "19U512",
        "downloadBytes": null,
        "requiredSpaceBytes": null,
        "progress": null,
        "stalled": false,
        "termsAccepted": false,
        "errorCode": null
    });
    state.observe(&format!("WATCH_UPDATE_V1:{ota_obs}"));
    assert_eq!(
        state.update.as_ref().unwrap().installed_build.as_deref(),
        Some("16U569")
    );
    assert_eq!(
        state.update.as_ref().unwrap().target_version.as_deref(),
        Some("8.8.1")
    );

    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(!state.ready);
    assert!(!state.ids_ready);
    assert!(state.transport_epoch.is_none());
    assert!(state.update.is_none());
    assert_eq!(state.phase, "RECONNECTING");
}

#[test]
fn desktop_notification_events_enforce_readiness_privacy_and_clear_on_disconnect() {
    let mut state = State::default();
    let diag_line = r#"DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:{"lastLightsObservedMs":1750000010000,"lastLightsPlayed":true,"entries":[{"timestampMs":1750000010000,"sectionId":"11111111-2222-4333-8444-555555555555","kind":"REPLIED_FROM_WATCH","detailCode":"watch_reply"}]}"#;
    let action_line = r#"DESKTOP_BULLETIN_ACTION_V1:{"kind":"REPLY","sectionId":"com.whatsapp","publisherId":"11111111-2222-4333-8444-555555555555","replyText":"SUPER SECRET","hasReplyText":true,"timestampMs":1750000010000}"#;
    let settings_line = r#"DESKTOP_BULLETIN_SETTINGS_V1:{"kind":"SET_GROUPING","sectionId":"com.whatsapp","grouping":1,"timestampMs":1750000010000}"#;

    // Must ignore while not ready.
    state.observe(diag_line);
    state.observe(action_line);
    state.observe(settings_line);
    assert!(state.notification_diagnostics.is_empty());
    assert!(state.last_lights_observed_ms.is_none());
    assert!(state.recent_bulletin_actions.is_empty());
    assert!(state.recent_bulletin_settings.is_empty());

    state.ready = true;
    let before_journal = state.journal.len();
    state.observe(diag_line);
    state.observe(action_line);
    state.observe(settings_line);
    assert_eq!(state.journal.len(), before_journal);
    assert_eq!(state.last_lights_observed_ms, Some(1750000010000));
    assert_eq!(state.last_lights_played, Some(true));
    // UUID sectionId must be sanitized to "unknown".
    assert_eq!(state.notification_diagnostics[0]["sectionId"], "unknown");
    assert_eq!(state.notification_diagnostics[0]["kind"], "REPLIED_FROM_WATCH");
    // Action summary must strip replyText and publisherId UUID.
    let action_json = state.recent_bulletin_actions[0].to_string();
    assert!(!action_json.contains("SUPER SECRET"));
    assert!(!action_json.contains("11111111-2222"));
    assert_eq!(state.recent_bulletin_actions[0]["hasReplyText"], true);
    assert_eq!(state.recent_bulletin_settings[0]["grouping"], 1);

    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(state.notification_diagnostics.is_empty());
    assert!(state.last_lights_observed_ms.is_none());
    assert!(state.last_lights_played.is_none());
    assert!(state.recent_bulletin_actions.is_empty());
    assert!(state.recent_bulletin_settings.is_empty());
}

#[test]
fn operation_statuses_validate_bound_ring_buffer_and_clear_on_le_acl_connected() {
    let mut state = State {
        ready: true,
        ids_ready: true,
        pending_initial_about_epoch: Some("22222222-2222-4222-8222-222222222222".into()),
        ..State::default()
    };
    state.observe(
        r#"DESKTOP_ABOUT_V1:{"observedAt":1750000000123,"batteryLevel":80}"#,
    );
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"NOTIFICATION_INDICATOR":{"value":false,"observedAt":1750000000200}}"#,
    );
    state.observe(
        r#"DESKTOP_NOTIFICATION_DIAGNOSTICS_V1:{"lastLightsObservedMs":1750000010000,"lastLightsPlayed":true,"entries":[{"timestampMs":1750000010000,"sectionId":"com.whatsapp","kind":"LIGHTS_PLAYED","detailCode":"lights_played"}]}"#,
    );
    state.observe(
        r#"DESKTOP_BULLETIN_ACTION_V1:{"kind":"DISMISS","sectionId":"com.whatsapp","timestampMs":1750000010000}"#,
    );
    state.observe(
        r#"DESKTOP_BULLETIN_SETTINGS_V1:{"kind":"SET_SOUND","sectionId":"com.whatsapp","sound":0,"timestampMs":1750000010000}"#,
    );

    let before_journal = state.journal.len();
    // Reject malformed, uppercase UUID, unknown status, and oversized lines without polluting journal.
    for bad in [
        r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"BAD-UUID","status":"APP_ACK_RECEIVED"}"#,
        r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"11111111-2222-4333-8444-55555555555A","status":"APP_ACK_RECEIVED"}"#,
        r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"11111111-2222-4333-8444-555555555555","status":"BOGUS"}"#,
        "DESKTOP_OPERATION_STATUS_V1:not-json",
    ] {
        state.observe(bad);
    }
    assert!(state.operation_statuses.is_empty());
    assert_eq!(state.journal.len(), before_journal);

    // Fill beyond 64-entry ring cap and verify oldest entries roll off with monotonic seq.
    for i in 0..70u64 {
        let id = format!("11111111-2222-4333-8444-{i:012x}");
        state.observe(&format!(
            r#"DESKTOP_OPERATION_STATUS_V1:{{"requestId":"{id}","status":"APP_ACK_RECEIVED"}}"#
        ));
    }
    assert_eq!(state.journal.len(), before_journal);
    assert_eq!(state.operation_statuses.len(), OPERATION_STATUS_MAX_ITEMS);
    assert_eq!(state.operation_statuses.front().unwrap()["seq"], 7);
    assert_eq!(state.operation_statuses.back().unwrap()["seq"], 70);
    assert_eq!(
        state.operation_statuses.back().unwrap()["status"],
        "APP_ACK_RECEIVED"
    );

    // LE ACL CONNECTED: clears ephemeral telemetry/notification/operation state while preserving
    // pair-scoped watch settings and monotonic operation seq.
    state.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(!state.ready);
    assert!(!state.ids_ready);
    assert_eq!(state.phase, "PAIRING_SECURITY");
    assert!(state.about.is_none());
    assert_eq!(
        state
            .watch_settings
            .get("NOTIFICATION_INDICATOR")
            .and_then(|s| s.value.as_ref())
            .and_then(WatchSettingValue::as_bool),
        Some(false)
    );
    assert!(state.pending_initial_about_epoch.is_none());
    assert!(state.notification_diagnostics.is_empty());
    assert!(state.last_lights_observed_ms.is_none());
    assert!(state.last_lights_played.is_none());
    assert!(state.recent_bulletin_actions.is_empty());
    assert!(state.recent_bulletin_settings.is_empty());
    assert!(state.operation_statuses.is_empty());

    // Subsequent operation status gets seq 71 (monotonic, never colliding with pre-reconnect seqs).
    state.observe(
        r#"DESKTOP_OPERATION_STATUS_V1:{"requestId":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","status":"FAILED"}"#,
    );
    assert_eq!(state.operation_statuses.len(), 1);
    assert_eq!(state.operation_statuses[0]["seq"], 71);
    assert_eq!(state.operation_statuses[0]["status"], "FAILED");
}

#[test]
fn desktop_watch_settings_v1_accepts_all_72_settings_over_4kib_tombstones_and_precedence() {
    let mut state = State {
        ready: true,
        pair_id: Some("11111111-1111-4111-8111-111111111111".into()),
        ..State::default()
    };

    // Build a full 72-setting payload (> 4096 bytes) covering every ValueType.
    let mut full = serde_json::Map::new();
    for (idx, spec) in crate::watch_settings::WATCH_SETTINGS.iter().enumerate() {
        let val = match spec.value_type {
            crate::watch_settings::WatchSettingValueType::Bool => json!(idx % 2 == 0),
            crate::watch_settings::WatchSettingValueType::Int(allowed) => json!(allowed[0]),
            crate::watch_settings::WatchSettingValueType::Float(min, _)
            | crate::watch_settings::WatchSettingValueType::Double(min, _) => json!(min),
            crate::watch_settings::WatchSettingValueType::String(allowed) => json!(allowed[0]),
        };
        full.insert(
            spec.name.to_owned(),
            json!({"value": val, "observedAt": 1_750_000_000_000_i64 + (idx as i64)}),
        );
    }
    let full_json = Value::Object(full).to_string();
    assert!(
        full_json.len() > 4096 && full_json.len() <= WATCH_SETTINGS_JSON_MAX_BYTES,
        "expected full 72-setting payload between 4096 and 32768 bytes, got {}",
        full_json.len()
    );
    let before_journal = state.journal.len();
    state.observe(&format!("DESKTOP_WATCH_SETTINGS_V1:{full_json}"));
    assert_eq!(state.watch_settings.len(), 72);
    assert_eq!(state.journal.len(), before_journal);
    assert_eq!(
        state.watch_settings["RETURN_TO_CLOCK"].value,
        Some(WatchSettingValue::Int(-1))
    );
    assert_eq!(
        state.watch_settings["TEXT_SIZE"].value,
        Some(WatchSettingValue::String("UICTContentSizeCategoryXS".into()))
    );
    assert_eq!(
        state.watch_settings["TAPTIC_TIME_SPEED"].value,
        Some(WatchSettingValue::Float(0.5))
    );

    // Oversized (> 32768 bytes) payload is rejected cleanly without mutating state.
    let padding = "A".repeat(WATCH_SETTINGS_JSON_MAX_BYTES);
    state.observe(&format!(
        "DESKTOP_WATCH_SETTINGS_V1:{{\"RIGHT_WRIST\":{{\"value\":false,\"observedAt\":1750000099999}},\"PAD\":\"{padding}\"}}"
    ));
    assert_eq!(
        state.watch_settings["RIGHT_WRIST"].value,
        Some(WatchSettingValue::Bool(true))
    );

    // Corrupt values fail closed per-entry without wiping valid siblings.
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":99,"observedAt":1750000005000},"DOUBLE_TAP_SMART_STACK_ACTION":{"value":0,"observedAt":1750000005000},"TEXT_SIZE":{"value":"UICTContentSizeCategoryM","observedAt":1750000005000},"WAKE_DURATION":{"value":70,"observedAt":1750000005000}}"#,
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].value,
        Some(WatchSettingValue::Int(0))
    );
    assert_eq!(
        state.watch_settings["DOUBLE_TAP_SMART_STACK_ACTION"].value,
        Some(WatchSettingValue::Int(1))
    );
    assert_eq!(
        state.watch_settings["TEXT_SIZE"].value,
        Some(WatchSettingValue::String("UICTContentSizeCategoryXS".into()))
    );
    assert_eq!(
        state.watch_settings["WAKE_DURATION"].value,
        Some(WatchSettingValue::Int(70))
    );

    // Phone write precedence: stale watch echo (< phone_write_ms) is ignored, newer wins.
    let brightness_spec = find_spec("BRIGHTNESS_LEVEL").unwrap();
    state.record_phone_watch_setting(brightness_spec, WatchSettingValue::Int(2), 1_750_000_010_000);
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000009999}}"#,
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].value,
        Some(WatchSettingValue::Int(2))
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].origin,
        WatchSettingOrigin::Phone
    );
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000010500}}"#,
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].value,
        Some(WatchSettingValue::Int(1))
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].origin,
        WatchSettingOrigin::Watch
    );

    // Tombstone (`"value": null`) clears value while keeping provenance and omits flat/legacy keys.
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"COVER_TO_MUTE":{"value":null,"observedAt":1750000020000}}"#,
    );
    let tomb = &state.watch_settings["COVER_TO_MUTE"];
    assert!(tomb.value.is_none());
    assert_eq!(tomb.origin, WatchSettingOrigin::Watch);
    assert_eq!(tomb.observed_at_ms, 1_750_000_020_000);

    let mut snap_obj = serde_json::Map::new();
    state.append_watch_settings_to_snapshot(&mut snap_obj);
    let nested = snap_obj["watchSettings"].as_object().unwrap();
    assert_eq!(nested.len(), 72);
    let nested_tomb = nested["COVER_TO_MUTE"].as_object().unwrap();
    assert!(!nested_tomb.contains_key("value"));
    assert_eq!(nested_tomb["valueType"], "BOOLEAN");
    assert_eq!(nested_tomb["origin"], "watch");
    assert_eq!(nested_tomb["observedAtMs"], 1_750_000_020_000_i64);
    assert!(!snap_obj.contains_key("watchSetting_COVER_TO_MUTE"));
    assert!(!snap_obj.contains_key("watchSetting_COVER_TO_MUTE_observedAt"));
    assert!(!snap_obj.contains_key("watchCoverToMute"));
}

#[test]
fn desktop_watch_settings_v1_rejects_invalid_and_overflowing_source_timestamps() {
    let mut state = State {
        ready: true,
        pair_id: Some("11111111-1111-4111-8111-111111111111".into()),
        ..State::default()
    };
    let brightness = find_spec("BRIGHTNESS_LEVEL").unwrap();
    state.record_phone_watch_setting(brightness, WatchSettingValue::Int(2), 1_750_000_010_000);

    // Explicitly present invalid/overflowing/negative/non-numeric sourceTimestamp values must
    // fail closed: neither overriding phone_write_ms nor poisoning StoredWatchSetting.
    for bad_ts in ["1e30", "1e15", "-5.0", "0.0", "\"bad\"", "true", "{}"] {
        state.observe(&format!(
            r#"DESKTOP_WATCH_SETTINGS_V1:{{"BRIGHTNESS_LEVEL":{{"value":0,"observedAt":1750000099999,"sourceTimestamp":{bad_ts}}},"BOLD_TEXT":{{"value":true,"observedAt":1750000099999,"sourceTimestamp":{bad_ts}}}}}"#
        ));
        let stored = &state.watch_settings["BRIGHTNESS_LEVEL"];
        assert_eq!(stored.value, Some(WatchSettingValue::Int(2)), "bad_ts={bad_ts}");
        assert_eq!(stored.origin, WatchSettingOrigin::Phone, "bad_ts={bad_ts}");
        assert_eq!(stored.source_timestamp, None, "bad_ts={bad_ts}");
        assert!(
            !state.watch_settings.contains_key("BOLD_TEXT"),
            "untracked setting must not be poisoned for bad_ts={bad_ts}"
        );
    }

    // Stale valid sourceTimestamp (< phone_write_ms) is rejected even when observedAt is newer.
    // 771_692_805.0 Apple epoch s == 1_750_000_005_000 Unix ms < 1_750_000_010_000.
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":0,"observedAt":1750000099999,"sourceTimestamp":771692805.0}}"#,
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].value,
        Some(WatchSettingValue::Int(2))
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].origin,
        WatchSettingOrigin::Phone
    );

    // Subsequent valid Watch report with newer sourceTimestamp succeeds (not poisoned).
    // 771_692_815.0 Apple epoch s == 1_750_000_015_000 Unix ms >= 1_750_000_010_000.
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BRIGHTNESS_LEVEL":{"value":1,"observedAt":1750000015500,"sourceTimestamp":771692815.0}}"#,
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].value,
        Some(WatchSettingValue::Int(1))
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].origin,
        WatchSettingOrigin::Watch
    );
    assert_eq!(
        state.watch_settings["BRIGHTNESS_LEVEL"].source_timestamp,
        Some(771_692_815.0)
    );

    // Omitted and explicit null sourceTimestamp remain valid (DesktopApplicationEventProjector path).
    state.observe(
        r#"DESKTOP_WATCH_SETTINGS_V1:{"BOLD_TEXT":{"value":true,"observedAt":1750000016000,"sourceTimestamp":null}}"#,
    );
    assert_eq!(
        state.watch_settings["BOLD_TEXT"].value,
        Some(WatchSettingValue::Bool(true))
    );
    assert_eq!(state.watch_settings["BOLD_TEXT"].source_timestamp, None);
}

#[test]
fn legacy_idsbtlink_per_frame_noise_is_filtered_while_proxy_and_ota_stay_in_journal() {
    let mut state = State::default();
    state.observe("[EXPERIMENTAL LEGACY] IDSBTLink SOCKETPAIR_OTR_RX: cmd=0x18(OTRMessage) lane=UTunDelivery-Default-Default ver=1 enc=true");
    state.observe("[EXPERIMENTAL LEGACY] IDSBTLink ALLOY_TRANSPORT_ACK_RX: lane=UTunDelivery-Default-Default seq=42 expired=false");
    assert!(
        state.journal.is_empty(),
        "Routine per-frame IDSBTLink OTR/ACK lines must not crowd the 200-line UI journal"
    );

    let proxy_line = "[EXPERIMENTAL LEGACY] NSURLSESSIONPROXY RX: pbType=1 resp=false lane=UTunDelivery-Default-Default prio=200 protClass=2 corr=11223344 peerResp=none bytes=23; payload logged=false.";
    let ota_line = "SOFTWARE UPDATE TX (legacy S2): command=UPDATE_SCAN bytes=64 corr=AABBCCDD; payload values logged=false.";
    state.observe(proxy_line);
    state.observe(ota_line);
    assert_eq!(state.journal.len(), 2);
    assert_eq!(state.journal[0], proxy_line);
    assert_eq!(state.journal[1], ota_line);
}

#[test]
fn desktop_device_properties_v1_parses_merges_rejects_invalid_clears_and_never_logs() {
    let mut state = State::default();
    let before_journal = state.journal.len();

    // Ignored when not ready and never logged.
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"G99SECRET123"}"#);
    state.observe(r#"WATCH_DEVICE_PROPERTIES_V1:{"serialNumber":"G99RAW123456"}"#);
    assert!(state.serial_number.is_none());
    assert_eq!(state.journal.len(), before_journal);

    state.ready = true;
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"G99ABCD12345"}"#);
    assert_eq!(state.serial_number.as_deref(), Some("G99ABCD12345"));
    assert!(state.bluetooth_address.is_none());
    assert!(state.wifi_address.is_none());

    // Partial update merges cleanly without wiping serialNumber.
    state.observe(
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"bluetoothAddress":"aa:bb:cc:dd:ee:ff","wifiAddress":"11:22:33:44:55:66"}"#,
    );
    assert_eq!(state.serial_number.as_deref(), Some("G99ABCD12345"));
    assert_eq!(state.bluetooth_address.as_deref(), Some("aa:bb:cc:dd:ee:ff"));
    assert_eq!(state.wifi_address.as_deref(), Some("11:22:33:44:55:66"));

    // Updating one field retains siblings.
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"wifiAddress":"22:33:44:55:66:77"}"#);
    assert_eq!(state.serial_number.as_deref(), Some("G99ABCD12345"));
    assert_eq!(state.bluetooth_address.as_deref(), Some("aa:bb:cc:dd:ee:ff"));
    assert_eq!(state.wifi_address.as_deref(), Some("22:33:44:55:66:77"));

    // Reject control chars, oversized (>64), non-ASCII, empty, unknown keys, wrong types, and >1 KiB JSON.
    let too_long_serial = "S".repeat(65);
    let oversized_json = format!(
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{{"serialNumber":"{}"}}"#,
        "X".repeat(1024)
    );
    for bad in [
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:not-json"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"seId":"NEVER"}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"bad\nserial"}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"bad\u0000serial"}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"bluetoothAddress":"aa:bb\tcc"}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"wifiAddress":"   "}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"non-ascii-é"}"#.to_owned(),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":12345}"#.to_owned(),
        format!(r#"DESKTOP_DEVICE_PROPERTIES_V1:{{"serialNumber":"{too_long_serial}"}}"#),
        r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"OVERWRITE","wifiAddress":"bad\nmac"}"#
            .to_owned(),
        oversized_json,
    ] {
        state.observe(&bad);
    }
    assert_eq!(state.serial_number.as_deref(), Some("G99ABCD12345"));
    assert_eq!(state.bluetooth_address.as_deref(), Some("aa:bb:cc:dd:ee:ff"));
    assert_eq!(state.wifi_address.as_deref(), Some("22:33:44:55:66:77"));
    assert_eq!(state.journal.len(), before_journal);
    assert!(!state.journal.iter().any(|l| {
        l.contains("G99ABCD12345")
            || l.contains("aa:bb:cc:dd:ee:ff")
            || l.contains("22:33:44:55:66:77")
            || l.contains("G99SECRET123")
            || l.contains("G99RAW123456")
    }));

    // Cleared on BRIDGE_TRANSPORT_V1:DOWN.
    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(state.serial_number.is_none());
    assert!(state.bluetooth_address.is_none());
    assert!(state.wifi_address.is_none());

    // Cleared on begin_stop().
    state.phase = "OPERATIONAL".into();
    state.ready = true;
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"serialNumber":"G99STOP12345"}"#);
    assert_eq!(state.serial_number.as_deref(), Some("G99STOP12345"));
    state.begin_stop();
    assert!(state.serial_number.is_none());

    // Cleared on fail().
    state.phase = "OPERATIONAL".into();
    state.ready = true;
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"bluetoothAddress":"aa:bb:cc:dd:ee:01"}"#);
    assert_eq!(state.bluetooth_address.as_deref(), Some("aa:bb:cc:dd:ee:01"));
    state.fail("transport error");
    assert!(state.bluetooth_address.is_none());

    // Cleared on LE ACL CONNECTED.
    state.phase = "OPERATIONAL".into();
    state.ready = true;
    state.observe(r#"DESKTOP_DEVICE_PROPERTIES_V1:{"wifiAddress":"aa:bb:cc:dd:ee:02"}"#);
    assert_eq!(state.wifi_address.as_deref(), Some("aa:bb:cc:dd:ee:02"));
    state.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(state.wifi_address.is_none());
}

#[test]
fn sysdiagnose_inventory_v1_parses_caps_at_64_rejects_invalid_basenames_clears_and_never_logs() {
    let mut state = State::default();
    let before_journal = state.journal.len();

    // Ignored when not ready and never logged.
    state.observe(
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000000000,"correlated":true,"entryCount":1,"archives":["sysdiagnose_hidden.tar.gz"]}"#,
    );
    assert!(state.sysdiagnose_observed_at.is_none());
    assert!(state.sysdiagnose_archives.is_empty());
    assert_eq!(state.journal.len(), before_journal);

    state.ready = true;

    // Mix invalid basenames + 70 valid basenames -> filters bad names and caps cleanly at 64.
    let mut raw_archives = vec![
        "../sysdiagnose_evil.tar.gz".to_owned(),
        "/var/mobile/sysdiagnose_abs.tar.gz".to_owned(),
        "sysdiagnose_bad\\slash.tar.gz".to_owned(),
        "sysdiagnose_bad\nname.tar.gz".to_owned(),
        "sysdiagnose_bad..dots.tar.gz".to_owned(),
        "not_a_sysdiagnose.zip".to_owned(),
        "sysdiagnose_é.tar.gz".to_owned(),
        format!("sysdiagnose_{}.tar.gz", "a".repeat(185)),
    ];
    for i in 1..=70 {
        raw_archives.push(format!("sysdiagnose_2026.04.19_{i:02}.tar.gz"));
    }
    let payload = json!({
        "observedAt": 1_750_000_005_000_i64,
        "correlated": true,
        "entryCount": 78,
        "archives": raw_archives,
    });
    state.observe(&format!("SYSDIAGNOSE_INVENTORY_V1:{payload}"));
    assert_eq!(state.sysdiagnose_observed_at, Some(1_750_000_005_000));
    assert_eq!(state.sysdiagnose_entry_count, Some(78));
    assert_eq!(state.sysdiagnose_archives.len(), SYSDIAGNOSE_MAX_ARCHIVES);
    assert_eq!(
        state.sysdiagnose_archives.first().map(String::as_str),
        Some("sysdiagnose_2026.04.19_01.tar.gz")
    );
    assert_eq!(
        state.sysdiagnose_archives.last().map(String::as_str),
        Some("sysdiagnose_2026.04.19_64.tar.gz")
    );
    assert!(!state.sysdiagnose_archives.iter().any(|name| {
        name.contains("evil") || name.contains("abs") || name.contains("..") || name.contains('/')
    }));
    assert_eq!(state.journal.len(), before_journal);
    assert!(
        !state
            .journal
            .iter()
            .any(|line| line.contains("sysdiagnose_"))
    );

    // Malformed / out-of-bounds payloads fail closed without overwriting valid inventory.
    for bad in [
        r#"SYSDIAGNOSE_INVENTORY_V1:not-json"#,
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":-1,"correlated":true,"entryCount":0,"archives":[]}"#,
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000009000,"correlated":"yes","entryCount":0,"archives":[]}"#,
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000009000,"correlated":true,"entryCount":-2,"archives":[]}"#,
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000009000,"correlated":true,"entryCount":0,"archives":"bad"}"#,
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000009000,"correlated":true,"entryCount":0,"archives":[],"extra":1}"#,
    ] {
        state.observe(bad);
    }
    assert_eq!(state.sysdiagnose_observed_at, Some(1_750_000_005_000));
    assert_eq!(state.sysdiagnose_archives.len(), 64);

    // Empty inventory is valid and replaces previous list cleanly.
    state.observe(
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000006000,"correlated":false,"entryCount":0,"archives":[]}"#,
    );
    assert_eq!(state.sysdiagnose_observed_at, Some(1_750_000_006_000));
    assert_eq!(state.sysdiagnose_entry_count, Some(0));
    assert!(state.sysdiagnose_archives.is_empty());

    // Cleared on BRIDGE_TRANSPORT_V1:DOWN.
    state.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(state.sysdiagnose_observed_at.is_none());
    assert!(state.sysdiagnose_entry_count.is_none());
    assert!(state.sysdiagnose_archives.is_empty());

    // Cleared on begin_stop() and fail().
    state.phase = "OPERATIONAL".into();
    state.ready = true;
    state.observe(
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000007000,"correlated":true,"entryCount":1,"archives":["sysdiagnose_a.tar.gz"]}"#,
    );
    assert_eq!(state.sysdiagnose_archives.len(), 1);
    state.begin_stop();
    assert!(state.sysdiagnose_observed_at.is_none());
    assert!(state.sysdiagnose_archives.is_empty());

    state.phase = "OPERATIONAL".into();
    state.ready = true;
    state.observe(
        r#"SYSDIAGNOSE_INVENTORY_V1:{"observedAt":1750000008000,"correlated":true,"entryCount":1,"archives":["sysdiagnose_b.tar.gz"]}"#,
    );
    state.fail("worker crashed");
    assert!(state.sysdiagnose_observed_at.is_none());
    assert!(state.sysdiagnose_entry_count.is_none());
    assert!(state.sysdiagnose_archives.is_empty());
}

#[test]
fn desktop_faces_allowlist_limits_and_seq_transitions() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let other_pair = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let id1 = "33333333-3333-4333-8333-333333333333";
    let id2 = "44444444-4444-4444-8444-444444444444";
    let id3 = "55555555-5555-4555-8555-555555555555";
    let id4 = "66666666-6666-4666-8666-666666666666";
    let id5 = "77777777-7777-4777-8777-777777777777";

    let ready_state = || {
        let mut state = State {
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            ..State::default()
        };
        state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
        state
    };

    let make_event = |time: u64, order: Value, rows: Value| {
        json!({
            "pair": pair,
            "epoch": epoch,
            "time": time,
            "complete": true,
            "orderKnown": true,
            "selectionKnown": true,
            "active": id1,
            "order": order,
            "catalog": "{}",
            "catalogComplete": true,
            "rows": rows,
            "extraTop": "strip-me",
        })
    };

    // Ingestion strips unknown top-level and row keys and bumps face_list_seq.
    let mut state = ready_state();
    let seq_after_ready = state.face_list_seq;
    assert!(seq_after_ready >= 1);
    let event = make_event(
        100,
        json!([id1]),
        json!([{
            "id": id1,
            "bundle": "com.apple.test",
            "configurationBytes": 2,
            "configuration": "{}",
            "extraRow": 42,
        }]),
    );
    state.observe(&format!("DESKTOP_FACES_V1:{event}"));
    let seq_after_ingest = state.face_list_seq;
    assert_eq!(seq_after_ingest, seq_after_ready + 1);
    let list = state.face_list.as_ref().unwrap();
    assert!(list.get("extraTop").is_none());
    assert!(list["rows"][0].get("extraRow").is_none());

    // Reject NUL in bundle, duplicate order IDs, duplicate row IDs, and total configurationBytes > 512 KiB.
    let bad_events = [
        make_event(
            101,
            json!([id1]),
            json!([{"id": id1, "bundle": "com.apple.\0bad", "configurationBytes": 2}]),
        ),
        make_event(
            102,
            json!([id1, id1]),
            json!([{"id": id1, "bundle": "ok", "configurationBytes": 2}]),
        ),
        make_event(
            103,
            json!([id1]),
            json!([
                {"id": id1, "bundle": "ok", "configurationBytes": 2},
                {"id": id1, "bundle": "ok2", "configurationBytes": 2},
            ]),
        ),
        make_event(
            104,
            json!([id1, id2, id3, id4, id5]),
            json!([
                {"id": id1, "bundle": "b1", "configurationBytes": 131_072},
                {"id": id2, "bundle": "b2", "configurationBytes": 131_072},
                {"id": id3, "bundle": "b3", "configurationBytes": 131_072},
                {"id": id4, "bundle": "b4", "configurationBytes": 131_072},
                {"id": id5, "bundle": "b5", "configurationBytes": 1},
            ]),
        ),
    ];
    for bad in bad_events {
        state.observe(&format!("DESKTOP_FACES_V1:{bad}"));
        assert_eq!(state.face_list_seq, seq_after_ingest);
        assert_eq!(state.face_list.as_ref().unwrap()["time"], 100);
    }

    // Exact 512 KiB total configurationBytes succeeds and bumps face_list_seq.
    let exact_limit = make_event(
        105,
        json!([id1, id2, id3, id4]),
        json!([
            {"id": id1, "bundle": "b1", "configurationBytes": 131_072},
            {"id": id2, "bundle": "b2", "configurationBytes": 131_072},
            {"id": id3, "bundle": "b3", "configurationBytes": 131_072},
            {"id": id4, "bundle": "b4", "configurationBytes": 131_072},
        ]),
    );
    state.observe(&format!("DESKTOP_FACES_V1:{exact_limit}"));
    assert_eq!(state.face_list_seq, seq_after_ingest + 1);
    assert_eq!(state.face_list.as_ref().unwrap()["time"], 105);

    // fail() clears face_list and bumps face_list_seq.
    let before_fail = state.face_list_seq;
    state.fail("boom");
    assert!(state.face_list.is_none());
    assert_eq!(state.face_list_seq, before_fail + 1);

    // begin_stop() clears face_list and bumps face_list_seq.
    let mut stop_state = ready_state();
    stop_state.observe(&format!("DESKTOP_FACES_V1:{event}"));
    let before_stop = stop_state.face_list_seq;
    stop_state.begin_stop();
    assert!(stop_state.face_list.is_none());
    assert_eq!(stop_state.face_list_seq, before_stop + 1);

    // LE ACL CONNECTED: clears face_list and bumps face_list_seq.
    let mut acl_state = ready_state();
    acl_state.observe(&format!("DESKTOP_FACES_V1:{event}"));
    let before_acl = acl_state.face_list_seq;
    acl_state.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(acl_state.face_list.is_none());
    assert_eq!(acl_state.face_list_seq, before_acl + 1);

    // Pair change clears face_list and bumps face_list_seq.
    let mut pair_state = ready_state();
    pair_state.observe(&format!("DESKTOP_FACES_V1:{event}"));
    let before_pair = pair_state.face_list_seq;
    pair_state.observe(&format!("LINUX_PAIR_ID_V1:{other_pair}"));
    assert!(pair_state.face_list.is_none());
    assert_eq!(pair_state.face_list_seq, before_pair + 1);
}

#[test]
fn operation_status_strips_uppercase_hex_epoch_and_keeps_lowercase() {
    let mut state = State::default();
    let lower_epoch = "22222222-2222-4222-8222-222222222222";
    let upper_epoch = "22222222-2222-4222-8222-22222222222A";
    state.observe(&format!(
        r#"DESKTOP_OPERATION_STATUS_V1:{{"requestId":"11111111-2222-4333-8444-555555555551","epoch":"{lower_epoch}","status":"NATIVE_FACE_APPLIED"}}"#
    ));
    state.observe(&format!(
        r#"DESKTOP_OPERATION_STATUS_V1:{{"requestId":"11111111-2222-4333-8444-555555555552","epoch":"{upper_epoch}","status":"NATIVE_FACE_APPLIED"}}"#
    ));
    assert_eq!(state.operation_statuses.len(), 2);
    assert_eq!(state.operation_statuses[0]["epoch"], lower_epoch);
    assert!(state.operation_statuses[1]["epoch"].is_null());
}

#[test]
fn desktop_apps_validates_invariants_never_logs_to_journal_and_clears_on_resets() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let other_pair = "99999999-9999-4999-8999-999999999999";
    let epoch1 = "22222222-2222-4222-8222-222222222222";
    let epoch2 = "33333333-3333-4333-8333-333333333333";

    // Site 1: BRIDGE_TRANSPORT_V1:READY arms pending_initial_apps_epoch when already ready & verified.
    let mut s1 = State {
        pair_id: Some(pair.into()),
        ready: true,
        verified: true,
        activated: true,
        phase: "OPERATIONAL".into(),
        ..State::default()
    };
    s1.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch1}"));
    assert_eq!(s1.pending_initial_apps_epoch.as_deref(), Some(epoch1));

    // Site 2: OPERATIONAL IDS READY arms pending_initial_apps_epoch.
    let mut s2 = State {
        pair_id: Some(pair.into()),
        verified: true,
        activated: true,
        transport_epoch: Some(epoch1.into()),
        phase: "IDS".into(),
        ..State::default()
    };
    s2.observe("OPERATIONAL IDS READY: same activated pair; pair=ok");
    assert!(s2.ready);
    assert_eq!(s2.pending_initial_apps_epoch.as_deref(), Some(epoch1));

    // Site 3: EVENT:SETUP_COMPLETE:operational arms pending_initial_apps_epoch.
    let mut s3 = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch1.into()),
        phase: "VERIFYING_RECONNECT".into(),
        ..State::default()
    };
    s3.observe("EVENT:SETUP_COMPLETE:operational");
    assert!(s3.ready && s3.verified);
    assert_eq!(s3.pending_initial_apps_epoch.as_deref(), Some(epoch1));

    let make_snapshot = |rev: i64, removability_obs: bool, can_uninstall: bool, removability: i64, placeholder: bool, avail_obs: bool, can_reinstall: bool, avail_bundle: &str| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch1,
            "revision": rev,
            "observedAt": 1_750_000_000_000i64,
            "reunionComplete": true,
            "appInfoComplete": true,
            "removabilityObserved": removability_obs,
            "availableSystemAppsObserved": avail_obs,
            "installed": [{
                "bundleId": "com.example.watchapp",
                "name": "Example App",
                "localizedNames": {"": "Example App", "ru": "Пример", "zh-Hans": "示例"},
                "shortVersion": "1.2",
                "bundleVersion": "12",
                "appType": 2,
                "appMode": 3,
                "companionBundleId": "com.example.phoneapp",
                "removability": removability,
                "canUninstall": can_uninstall,
                "placeholder": placeholder,
                "beta": false,
                "profileValidated": true,
                "extraField": "stripped"
            }],
            "availableSystem": [{
                "bundleId": avail_bundle,
                "name": "Calculator",
                "appType": 1,
                "appMode": 3,
                "canReinstall": can_reinstall
            }],
            "lastError": {
                "bundleId": "com.example.failed",
                "action": "uninstall",
                "code": 17,
                "domain": "ACXErrorDomain"
            }
        })
    };

    // Valid snapshot is accepted, stripped of unknown keys, never logged to journal, and disarms pending initial sync.
    let journal_before = s1.journal.len();
    let seq_before = s1.watch_apps_seq;
    let valid = make_snapshot(2, true, true, 1, false, true, true, "com.apple.NanoCalculator");
    s1.observe(&format!("DESKTOP_APPS_V1:{valid}"));
    assert_eq!(s1.watch_apps_seq, seq_before + 1);
    assert_eq!(s1.watch_apps_revision, Some(2));
    assert_eq!(s1.watch_apps_observed_at, Some(1_750_000_000_000));
    assert_eq!(s1.watch_apps_count, 1);
    assert_eq!(s1.watch_apps_available_system_count, 1);
    assert!(s1.watch_apps_removability_observed);
    assert!(s1.watch_apps_complete);
    assert!(s1.pending_initial_apps_epoch.is_none());
    assert_eq!(s1.journal.len(), journal_before);
    assert!(s1.watch_apps.as_ref().unwrap()["installed"][0].get("extraField").is_none());

    // Raw BRIDGE_APPS_V1 is also fenced out of the journal.
    s1.observe(&format!("BRIDGE_APPS_V1:{valid}"));
    assert_eq!(s1.journal.len(), journal_before);

    // Reject invariant violations and stale revision without mutating state or logging.
    let bad_snapshots = [
        // Stale lower revision
        make_snapshot(1, true, true, 1, false, true, true, "com.apple.NanoCalculator"),
        // canUninstall=true when removabilityObserved=false
        make_snapshot(3, false, true, 1, false, true, true, "com.apple.NanoCalculator"),
        // canUninstall=true when removability=2 (disallowed)
        make_snapshot(3, true, true, 2, false, true, true, "com.apple.NanoCalculator"),
        // canUninstall=true when placeholder=true
        make_snapshot(3, true, true, 1, true, true, true, "com.apple.NanoCalculator"),
        // canReinstall=true when availableSystemAppsObserved=false
        make_snapshot(3, true, true, 1, false, false, true, "com.apple.NanoCalculator"),
        // canReinstall=true for already installed bundleId
        make_snapshot(3, true, true, 1, false, true, true, "com.example.watchapp"),
        // Wrong version
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["version"] = json!(2);
            v
        },
        // Wrong pair
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["pair"] = json!(other_pair);
            v
        },
        // Wrong epoch
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["epoch"] = json!(epoch2);
            v
        },
        // Invalid bundleId traversal
        make_snapshot(3, true, true, 1, false, true, true, "com.apple..evil"),
        // Available system app with non-system appType
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["availableSystem"][0]["appType"] = json!(2);
            v
        },
        // canReinstall=true when reunionComplete=false must fail closed
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["reunionComplete"] = json!(false);
            v
        },
        // Invalid lastError.action values must fail closed (only "uninstall" | "install" allowed)
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["lastError"]["action"] = json!("delete");
            v
        },
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["lastError"]["action"] = json!("refresh");
            v
        },
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["lastError"]["action"] = json!("UNINSTALL");
            v
        },
        {
            let mut v = make_snapshot(3, true, true, 1, false, true, true, "com.apple.NanoCalculator");
            v["lastError"]["action"] = json!("");
            v
        },
    ];
    let seq_accepted = s1.watch_apps_seq;
    for bad in bad_snapshots {
        s1.observe(&format!("DESKTOP_APPS_V1:{bad}"));
        assert_eq!(s1.watch_apps_seq, seq_accepted);
        assert_eq!(s1.watch_apps_revision, Some(2));
        assert_eq!(s1.journal.len(), journal_before);
    }

    // Valid lastError.action="install" and older watchOS without T=31/T=35 still reports watch_apps_complete=true.
    let mut legacy_complete = make_snapshot(
        3,
        false,
        false,
        0,
        false,
        false,
        false,
        "com.apple.NanoCalculator",
    );
    legacy_complete["lastError"]["action"] = json!("install");
    s1.observe(&format!("DESKTOP_APPS_V1:{legacy_complete}"));
    assert_eq!(s1.watch_apps_revision, Some(3));
    assert!(s1.watch_apps_complete);
    assert!(!s1.watch_apps_removability_observed);

    // reunionComplete=false with canReinstall=false is accepted and reports watch_apps_complete=false.
    let mut incomplete_reunion = make_snapshot(
        4,
        false,
        false,
        0,
        false,
        true,
        false,
        "com.apple.NanoCalculator",
    );
    incomplete_reunion["reunionComplete"] = json!(false);
    s1.observe(&format!("DESKTOP_APPS_V1:{incomplete_reunion}"));
    assert_eq!(s1.watch_apps_revision, Some(4));
    assert!(!s1.watch_apps_complete);

    // All reset paths clear watch_apps and pending_initial_apps_epoch.
    let seeded = || {
        let mut s = State {
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch1.into()),
            ready: true,
            verified: true,
            activated: true,
            phase: "OPERATIONAL".into(),
            ..State::default()
        };
        s.observe(&format!("DESKTOP_APPS_V1:{valid}"));
        s.pending_initial_apps_epoch = Some(epoch1.into());
        assert!(s.watch_apps.is_some());
        s
    };

    let mut s_fail = seeded();
    s_fail.fail("err");
    assert!(s_fail.watch_apps.is_none() && s_fail.pending_initial_apps_epoch.is_none());

    let mut s_stop = seeded();
    s_stop.begin_stop();
    assert!(s_stop.watch_apps.is_none() && s_stop.pending_initial_apps_epoch.is_none());

    let mut s_acl = seeded();
    s_acl.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(s_acl.watch_apps.is_none() && s_acl.pending_initial_apps_epoch.is_none());

    let mut s_down = seeded();
    s_down.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s_down.watch_apps.is_none() && s_down.pending_initial_apps_epoch.is_none());

    let mut s_pair = seeded();
    s_pair.observe(&format!("LINUX_PAIR_ID_V1:{other_pair}"));
    assert!(s_pair.watch_apps.is_none() && s_pair.pending_initial_apps_epoch.is_none());

    let mut s_epoch = seeded();
    s_epoch.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch2}"));
    assert!(s_epoch.watch_apps.is_none());
    assert_eq!(s_epoch.pending_initial_apps_epoch.as_deref(), Some(epoch2));
}

#[test]
fn desktop_storage_validates_invariants_never_logs_and_resets_on_all_paths() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let other_pair = "99999999-9999-4999-8999-999999999999";
    let epoch1 = "22222222-2222-4222-8222-222222222222";
    let epoch2 = "33333333-3333-4333-8333-333333333333";

    let mut s = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch1.into()),
        ready: true,
        verified: true,
        activated: true,
        phase: "OPERATIONAL".into(),
        ..State::default()
    };

    let make_snapshot = |rev: i64, supports_purge: bool, can_purge: bool| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch1,
            "revision": rev,
            "observedAt": 1_766_690_000_000i64,
            "capacityBytes": 34_359_738_368i64,
            "usedBytes": 12_884_901_888i64,
            "availableBytes": 21_474_836_480i64,
            "usageTimeSeconds": 14_400i64,
            "standbyTimeSeconds": 43_200i64,
            "trusted": true,
            "partiallyCharged": false,
            "categories": [{
                "id": "CAT_APPS",
                "name": "Apps",
                "fixedBytes": 1_000_000i64,
                "docsAndDataBytes": 500_000i64,
                "purgeableBytes": 100_000i64,
                "extraCatField": "strip"
            }],
            "apps": [{
                "bundleId": "com.apple.NanoMusic",
                "name": "Music",
                "bundleVersion": "1.0",
                "vendor": "Apple Inc.",
                "fixedBytes": 5_242_880i64,
                "docsAndDataBytes": 104_857_600i64,
                "purgeableBytes": 52_428_800i64,
                "supportsManualPurge": supports_purge,
                "canPurge": can_purge,
                "extraAppField": "strip"
            }],
            "lastPurgeError": {
                "bundleId": "com.apple.NanoMusic",
                "code": 2,
                "domain": "NSSErrorDomain"
            }
        })
    };

    // Valid snapshot is accepted, stripped of unknown fields, and NEVER logged to journal.
    let journal_before = s.journal.len();
    let seq_before = s.watch_storage_seq;
    let valid = make_snapshot(2, true, true);
    s.observe(&format!("DESKTOP_STORAGE_V1:{valid}"));
    assert_eq!(s.watch_storage_seq, seq_before + 1);
    assert_eq!(s.watch_storage_revision, Some(2));
    assert_eq!(s.watch_storage_observed_at, Some(1_766_690_000_000));
    assert_eq!(s.watch_storage_capacity_bytes, Some(34_359_738_368));
    assert_eq!(s.watch_storage_used_bytes, Some(12_884_901_888));
    assert_eq!(s.watch_storage_available_bytes, Some(21_474_836_480));
    assert_eq!(s.watch_storage_app_count, 1);
    assert_eq!(s.journal.len(), journal_before);
    assert!(s.watch_storage.as_ref().unwrap()["categories"][0].get("extraCatField").is_none());
    assert!(s.watch_storage.as_ref().unwrap()["apps"][0].get("extraAppField").is_none());

    // Raw BRIDGE_STORAGE_V1 is fenced out of the journal.
    s.observe(&format!("BRIDGE_STORAGE_V1:{valid}"));
    assert_eq!(s.journal.len(), journal_before);

    // Reject invariant violations and stale revisions fail-closed.
    let bad_snapshots = [
        // Stale lower revision
        make_snapshot(1, true, true),
        // canPurge=true without supportsManualPurge=true
        make_snapshot(3, false, true),
        // Wrong version
        {
            let mut v = make_snapshot(3, true, true);
            v["version"] = json!(2);
            v
        },
        // Wrong pair
        {
            let mut v = make_snapshot(3, true, true);
            v["pair"] = json!(other_pair);
            v
        },
        // Wrong epoch
        {
            let mut v = make_snapshot(3, true, true);
            v["epoch"] = json!(epoch2);
            v
        },
        // Byte count > 2^53
        {
            let mut v = make_snapshot(3, true, true);
            v["capacityBytes"] = json!(9_007_199_254_740_993i64);
            v
        },
        // Negative byte count
        {
            let mut v = make_snapshot(3, true, true);
            v["usedBytes"] = json!(-1);
            v
        },
        // Float usageTimeSeconds (must be integer)
        {
            let mut v = make_snapshot(3, true, true);
            v["usageTimeSeconds"] = json!(14.5);
            v
        },
        // Duplicate category IDs
        {
            let mut v = make_snapshot(3, true, true);
            v["categories"] = json!([
                {"id": "CAT_APPS", "name": "Apps", "fixedBytes": 1, "docsAndDataBytes": 0, "purgeableBytes": 0},
                {"id": "CAT_APPS", "name": "Apps 2", "fixedBytes": 1, "docsAndDataBytes": 0, "purgeableBytes": 0}
            ]);
            v
        },
        // Category id > 128 chars
        {
            let mut v = make_snapshot(3, true, true);
            v["categories"][0]["id"] = json!("A".repeat(129));
            v
        },
        // Control char in category name (C1 control U+0085)
        {
            let mut v = make_snapshot(3, true, true);
            v["categories"][0]["name"] = json!("Apps\u{0085}");
            v
        },
        // Duplicate app bundleIds
        {
            let mut v = make_snapshot(3, true, true);
            let app = v["apps"][0].clone();
            v["apps"] = json!([app.clone(), app]);
            v
        },
        // Path traversal bundleId
        {
            let mut v = make_snapshot(3, true, true);
            v["apps"][0]["bundleId"] = json!("com.apple..evil");
            v
        },
        // Empty lastPurgeError domain
        {
            let mut v = make_snapshot(3, true, true);
            v["lastPurgeError"]["domain"] = json!("   ");
            v
        },
        // Out-of-range lastPurgeError code
        {
            let mut v = make_snapshot(3, true, true);
            v["lastPurgeError"]["code"] = json!(-9_007_199_254_740_993i64);
            v
        },
    ];
    let seq_accepted = s.watch_storage_seq;
    for bad in bad_snapshots {
        s.observe(&format!("DESKTOP_STORAGE_V1:{bad}"));
        assert_eq!(s.watch_storage_seq, seq_accepted);
        assert_eq!(s.watch_storage_revision, Some(2));
        assert_eq!(s.journal.len(), journal_before);
    }

    // All 7 lifecycle reset paths clear watch_storage.
    let seeded = || {
        let mut st = State {
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch1.into()),
            ready: true,
            verified: true,
            activated: true,
            phase: "OPERATIONAL".into(),
            ..State::default()
        };
        st.observe(&format!("DESKTOP_STORAGE_V1:{valid}"));
        assert!(st.watch_storage.is_some());
        st
    };

    // 1. fail
    let mut s_fail = seeded();
    s_fail.fail("err");
    assert!(s_fail.watch_storage.is_none() && s_fail.watch_storage_revision.is_none());

    // 2. begin_stop
    let mut s_stop = seeded();
    s_stop.begin_stop();
    assert!(s_stop.watch_storage.is_none() && s_stop.watch_storage_revision.is_none());

    // 3. restore_public_pair on pair change
    let dir = std::env::temp_dir().join(format!(
        "watch-state-storage-reset-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("identity")).unwrap();
    std::fs::write(
        dir.join("identity/pair-public.json"),
        serde_json::to_vec(&json!({
            "pairId": other_pair,
            "productType": "Watch7,5",
            "activationConfirmed": true,
            "protocolVerified": true
        }))
        .unwrap(),
    )
    .unwrap();
    let mut s_restore = seeded();
    s_restore.restore_public_pair(&dir);
    assert!(s_restore.watch_storage.is_none());
    let _ = std::fs::remove_dir_all(&dir);

    // 4. READY epoch change
    let mut s_epoch = seeded();
    s_epoch.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch2}"));
    assert!(s_epoch.watch_storage.is_none());

    // 5. LINUX_PAIR_ID_V1 pair change
    let mut s_pair = seeded();
    s_pair.observe(&format!("LINUX_PAIR_ID_V1:{other_pair}"));
    assert!(s_pair.watch_storage.is_none());

    // 6. LE ACL CONNECTED
    let mut s_acl = seeded();
    s_acl.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(s_acl.watch_storage.is_none());

    // 7. BRIDGE_TRANSPORT_V1:DOWN
    let mut s_down = seeded();
    s_down.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s_down.watch_storage.is_none());
}

#[test]
fn desktop_app_prefs_v1_validates_invariants_fences_journal_and_clears_on_all_7_resets() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let other_pair = "99999999-9999-4999-8999-999999999999";
    let epoch1 = "22222222-2222-4222-8222-222222222222";
    let epoch2 = "33333333-3333-4333-8333-333333333333";

    let make_snapshot = |rev: i64| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch1,
            "revision": rev,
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
                    {"bundleId": "com.apple.NanoMusic", "q": 1, "r": -1}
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
                "apps": [
                    {"bundleId": "com.apple.NanoMusic", "allow": true, "autoLaunchBehavior": 1}
                ]
            },
            "backlightPrivacy": {
                "observed": true,
                "globalPrivateForApp": false,
                "globalPrivateForNotification": false,
                "globalPrivateForLiveActivities": false,
                "apps": [
                    {"bundleId": "com.apple.NanoPassbook", "privateForApp": true, "privateForNotification": true, "privateForLiveActivities": false}
                ]
            },
            "returnToApp": {
                "observed": true,
                "apps": [
                    {"bundleId": "com.apple.SessionTrackerApp", "customTimeoutSeconds": 3600, "sessionCapable": true, "alwaysReturnInSession": true}
                ]
            },
            "depthAutoLaunch": {
                "observed": true,
                "behavior": 1,
                "bundleId": "com.apple.Depth",
                "threshold": 0
            },
            "stingQuickSwitch": {
                "observed": true,
                "enabled": true,
                "actionAvailability": {"StartWorkout": true, "LaunchFlashlight": false}
            }
        })
    };

    let mut s = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch1.into()),
        ready: true,
        verified: true,
        activated: true,
        phase: "OPERATIONAL".into(),
        ..State::default()
    };
    let journal_before = s.journal.len();

    // Defensive fence: BRIDGE_APP_PREFS_V1: is dropped and never reaches journal.
    s.observe("BRIDGE_APP_PREFS_V1:{\"secret\":\"nope\"}");
    assert!(s.watch_app_prefs.is_none());
    assert_eq!(s.journal.len(), journal_before);

    // Valid snapshot updates state and metadata without touching journal.
    let valid = make_snapshot(2);
    s.observe(&format!("DESKTOP_APP_PREFS_V1:{valid}"));
    assert!(s.watch_app_prefs.is_some());
    assert_eq!(s.watch_app_prefs_revision, Some(2));
    assert_eq!(s.watch_app_prefs_observed_at, Some(1_766_700_000_000));
    assert_eq!(s.watch_app_prefs_icon_count, 2);
    assert_eq!(s.watch_app_prefs_favorites_count, 1);
    assert!(s.watch_app_prefs_app_store_ready);
    assert_eq!(s.journal.len(), journal_before);

    // Reject invariant violations and stale revisions fail-closed.
    let bad_snapshots = [
        // Stale lower revision
        make_snapshot(1),
        // Wrong version
        {
            let mut v = make_snapshot(3);
            v["version"] = json!(2);
            v
        },
        // Wrong pair
        {
            let mut v = make_snapshot(3);
            v["pair"] = json!(other_pair);
            v
        },
        // Wrong epoch
        {
            let mut v = make_snapshot(3);
            v["epoch"] = json!(epoch2);
            v
        },
        // Raw DSID leak in appStore
        {
            let mut v = make_snapshot(3);
            v["appStore"]["activeDsid"] = json!(123456789i64);
            v
        },
        // Out-of-bounds hex coord
        {
            let mut v = make_snapshot(3);
            v["iconPositions"]["nodes"][0]["q"] = json!(1001);
            v
        },
        // Duplicate icon node bundleId
        {
            let mut v = make_snapshot(3);
            v["iconPositions"]["nodes"][1]["bundleId"] = json!("com.apple.NanoClock");
            v
        },
        // Invalid maxFavorites
        {
            let mut v = make_snapshot(3);
            v["favorites"]["maxFavorites"] = json!(33);
            v
        },
        // Invalid autoLaunchBehavior
        {
            let mut v = make_snapshot(3);
            v["liveActivities"]["apps"][0]["autoLaunchBehavior"] = json!(3);
            v
        },
        // Invalid returnToApp timeout (-2)
        {
            let mut v = make_snapshot(3);
            v["returnToApp"]["apps"][0]["customTimeoutSeconds"] = json!(-2);
            v
        },
        // Invalid depthAutoLaunch threshold
        {
            let mut v = make_snapshot(3);
            v["depthAutoLaunch"]["threshold"] = json!(2);
            v
        },
        // Invalid Sting action key with space/control char
        {
            let mut v = make_snapshot(3);
            v["stingQuickSwitch"]["actionAvailability"] = json!({"bad key": true});
            v
        },
        // GLOBAL_ALL_APPS rejected as per-app bundleId in liveActivities, backlightPrivacy, returnToApp
        {
            let mut v = make_snapshot(3);
            v["liveActivities"]["apps"][0]["bundleId"] = json!("com.apple.Carousel.AllApps");
            v
        },
        {
            let mut v = make_snapshot(3);
            v["backlightPrivacy"]["apps"][0]["bundleId"] = json!("com.apple.Carousel.AllApps");
            v
        },
        {
            let mut v = make_snapshot(3);
            v["returnToApp"]["apps"][0]["bundleId"] = json!("com.apple.Carousel.AllApps");
            v
        },
    ];
    let seq_accepted = s.watch_app_prefs_seq;
    for bad in bad_snapshots {
        s.observe(&format!("DESKTOP_APP_PREFS_V1:{bad}"));
        assert_eq!(s.watch_app_prefs_seq, seq_accepted);
        assert_eq!(s.watch_app_prefs_revision, Some(2));
        assert_eq!(s.journal.len(), journal_before);
    }

    // All 7 lifecycle reset paths clear watch_app_prefs.
    let seeded = || {
        let mut st = State {
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch1.into()),
            ready: true,
            verified: true,
            activated: true,
            phase: "OPERATIONAL".into(),
            ..State::default()
        };
        st.observe(&format!("DESKTOP_APP_PREFS_V1:{valid}"));
        assert!(st.watch_app_prefs.is_some());
        st
    };

    // 1. fail
    let mut s_fail = seeded();
    s_fail.fail("err");
    assert!(s_fail.watch_app_prefs.is_none() && s_fail.watch_app_prefs_revision.is_none());

    // 2. begin_stop
    let mut s_stop = seeded();
    s_stop.begin_stop();
    assert!(s_stop.watch_app_prefs.is_none() && s_stop.watch_app_prefs_revision.is_none());

    // 3. restore_public_pair on pair change
    let dir = std::env::temp_dir().join(format!(
        "watch-state-app-prefs-reset-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("identity")).unwrap();
    std::fs::write(
        dir.join("identity/pair-public.json"),
        serde_json::to_vec(&json!({
            "pairId": other_pair,
            "productType": "Watch7,5",
            "activationConfirmed": true,
            "protocolVerified": true
        }))
        .unwrap(),
    )
    .unwrap();
    let mut s_restore = seeded();
    s_restore.restore_public_pair(&dir);
    assert!(s_restore.watch_app_prefs.is_none());
    let _ = std::fs::remove_dir_all(&dir);

    // 4. READY epoch change
    let mut s_epoch = seeded();
    s_epoch.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch2}"));
    assert!(s_epoch.watch_app_prefs.is_none());

    // 5. LINUX_PAIR_ID_V1 pair change
    let mut s_pair = seeded();
    s_pair.observe(&format!("LINUX_PAIR_ID_V1:{other_pair}"));
    assert!(s_pair.watch_app_prefs.is_none());

    // 6. LE ACL CONNECTED
    let mut s_acl = seeded();
    s_acl.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(s_acl.watch_app_prefs.is_none());

    // 7. BRIDGE_TRANSPORT_V1:DOWN
    let mut s_down = seeded();
    s_down.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s_down.watch_app_prefs.is_none());
}

#[test]
fn desktop_app_install_and_profiles_validate_fences_revisions_and_all_7_reset_paths() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let other_pair = "99999999-9999-4999-8999-999999999999";
    let epoch1 = "22222222-2222-4222-8222-222222222222";
    let epoch2 = "33333333-3333-4333-8333-333333333333";
    let install_id = "44444444-4444-4444-8444-444444444444";

    let make_install = |rev: i64, state_name: &str, progress: f64| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch1,
            "revision": rev,
            "observedAt": 1_766_700_000_000i64,
            "installId": install_id,
            "bundleId": "com.example.watchapp",
            "displayName": "Example Watch",
            "shortVersion": "1.2.3",
            "state": state_name,
            "progress": progress,
            "bytesSent": 65536,
            "totalBytes": 131072,
            "profileUdidStatus": "MATCHED"
        })
    };
    let make_profiles = |rev: i64| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch1,
            "revision": rev,
            "observedAt": 1_766_700_000_000i64,
            "canManage": true,
            "profiles": [
                {
                    "uuid": "55555555-5555-4555-8555-555555555555",
                    "name": "Watch Dev Profile",
                    "teamName": "Example Corp",
                    "teamId": "ABCDE12345",
                    "appId": "ABCDE12345.com.example.watchapp",
                    "expirationEpochMs": 1_800_000_000_000i64,
                    "expired": false,
                    "provisionsAllDevices": false
                }
            ],
            "lastError": {
                "action": "install",
                "code": 17,
                "misErrorCode": -402620395
            }
        })
    };

    let mut s = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch1.into()),
        ready: true,
        verified: true,
        activated: true,
        phase: "OPERATIONAL".into(),
        ..State::default()
    };

    // Defensive fences never log to journal and never mutate state.
    s.observe(&format!("BRIDGE_APP_INSTALL_V1:{}", make_install(1, "STAGE2_TRANSFERRING", 0.5)));
    s.observe(&format!("BRIDGE_PROFILES_V1:{}", make_profiles(1)));
    assert!(s.watch_app_install.is_none());
    assert!(s.watch_profiles.is_none());
    assert!(s.journal.is_empty());

    // Valid envelopes accepted without logging to journal.
    let valid_install = make_install(2, "STAGE2_TRANSFERRING", 0.5);
    let valid_profiles = make_profiles(2);
    s.observe(&format!("DESKTOP_APP_INSTALL_V1:{valid_install}"));
    s.observe(&format!("DESKTOP_PROFILES_V1:{valid_profiles}"));
    assert!(s.journal.is_empty());
    assert_eq!(s.watch_app_install_revision, Some(2));
    assert_eq!(s.watch_app_install_state.as_deref(), Some("STAGE2_TRANSFERRING"));
    assert_eq!(s.watch_app_install_progress, Some(0.5));
    assert_eq!(s.watch_app_install_bundle_id.as_deref(), Some("com.example.watchapp"));
    assert_eq!(s.watch_app_install_install_id.as_deref(), Some(install_id));
    assert_eq!(s.watch_profiles_revision, Some(2));
    assert_eq!(s.watch_profiles_count, 1);

    let install_seq = s.watch_app_install_seq;
    let profiles_seq = s.watch_profiles_seq;

    // Regressing revision is ignored.
    s.observe(&format!("DESKTOP_APP_INSTALL_V1:{}", make_install(1, "COMPLETED", 1.0)));
    s.observe(&format!("DESKTOP_PROFILES_V1:{}", make_profiles(1)));
    assert_eq!(s.watch_app_install_seq, install_seq);
    assert_eq!(s.watch_profiles_seq, profiles_seq);

    // Invalid install envelopes rejected fail-closed.
    let bad_installs = [
        make_install(3, "UNKNOWN_STATE", 0.5),
        make_install(3, "STAGE2_TRANSFERRING", 1.5),
        {
            let mut v = make_install(3, "STAGE2_TRANSFERRING", 0.5);
            v["pair"] = json!(other_pair);
            v
        },
        {
            let mut v = make_install(3, "STAGE2_TRANSFERRING", 0.5);
            v["epoch"] = json!(epoch2);
            v
        },
        {
            let mut v = make_install(3, "STAGE2_TRANSFERRING", 0.5);
            v["profileUdidStatus"] = json!("BOGUS");
            v
        },
    ];
    for bad in bad_installs {
        s.observe(&format!("DESKTOP_APP_INSTALL_V1:{bad}"));
        assert_eq!(s.watch_app_install_seq, install_seq);
        assert!(s.journal.is_empty());
    }
    // > 16 KiB install JSON rejected.
    let oversized_install = format!(
        "DESKTOP_APP_INSTALL_V1:{{\"version\":1,\"pad\":\"{}\"}}",
        "a".repeat(WATCH_APP_INSTALL_MAX_JSON_BYTES)
    );
    s.observe(&oversized_install);
    assert_eq!(s.watch_app_install_seq, install_seq);

    // Invalid profiles envelopes rejected fail-closed (sensitive keys, duplicate UUID, wrong pair/epoch, > 128 KiB).
    let bad_profiles = [
        {
            let mut v = make_profiles(3);
            v["profiles"][0]["DeveloperCertificates"] = json!(["cert"]);
            v
        },
        {
            let mut v = make_profiles(3);
            v["profiles"][0]["ProvisionedDevices"] = json!(["00008101-0011223344556677"]);
            v
        },
        {
            let mut v = make_profiles(3);
            let dup = v["profiles"][0].clone();
            v["profiles"].as_array_mut().unwrap().push(dup);
            v
        },
        {
            let mut v = make_profiles(3);
            v["pair"] = json!(other_pair);
            v
        },
        {
            let mut v = make_profiles(3);
            v["epoch"] = json!(epoch2);
            v
        },
    ];
    for bad in bad_profiles {
        s.observe(&format!("DESKTOP_PROFILES_V1:{bad}"));
        assert_eq!(s.watch_profiles_seq, profiles_seq);
        assert!(s.journal.is_empty());
    }
    let oversized_profiles = format!(
        "DESKTOP_PROFILES_V1:{{\"version\":1,\"pad\":\"{}\"}}",
        "a".repeat(WATCH_PROFILES_MAX_JSON_BYTES)
    );
    s.observe(&oversized_profiles);
    assert_eq!(s.watch_profiles_seq, profiles_seq);

    // All 7 lifecycle reset paths clear BOTH watch_app_install and watch_profiles.
    let seeded = || {
        let mut st = State {
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch1.into()),
            ready: true,
            verified: true,
            activated: true,
            phase: "OPERATIONAL".into(),
            ..State::default()
        };
        st.observe(&format!("DESKTOP_APP_INSTALL_V1:{valid_install}"));
        st.observe(&format!("DESKTOP_PROFILES_V1:{valid_profiles}"));
        assert!(st.watch_app_install.is_some() && st.watch_profiles.is_some());
        st
    };

    // 1. fail
    let mut s1 = seeded();
    s1.fail("err");
    assert!(s1.watch_app_install.is_none() && s1.watch_profiles.is_none());

    // 2. begin_stop
    let mut s2 = seeded();
    s2.begin_stop();
    assert!(s2.watch_app_install.is_none() && s2.watch_profiles.is_none());

    // 3. restore_public_pair on pair change
    let dir = std::env::temp_dir().join(format!(
        "watch-state-m4-reset-{}",
        std::process::id()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("identity")).unwrap();
    std::fs::write(
        dir.join("identity/pair-public.json"),
        serde_json::to_vec(&json!({
            "pairId": other_pair,
            "productType": "Watch7,5",
            "activationConfirmed": true,
            "protocolVerified": true
        }))
        .unwrap(),
    )
    .unwrap();
    let mut s3 = seeded();
    s3.restore_public_pair(&dir);
    assert!(s3.watch_app_install.is_none() && s3.watch_profiles.is_none());
    let _ = std::fs::remove_dir_all(&dir);

    // 4. READY epoch change
    let mut s4 = seeded();
    s4.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch2}"));
    assert!(s4.watch_app_install.is_none() && s4.watch_profiles.is_none());

    // 5. LINUX_PAIR_ID_V1 pair change
    let mut s5 = seeded();
    s5.observe(&format!("LINUX_PAIR_ID_V1:{other_pair}"));
    assert!(s5.watch_app_install.is_none() && s5.watch_profiles.is_none());

    // 6. LE ACL CONNECTED
    let mut s6 = seeded();
    s6.observe("[WatchHal] LE ACL CONNECTED: handle=0x0040");
    assert!(s6.watch_app_install.is_none() && s6.watch_profiles.is_none());

    // 7. BRIDGE_TRANSPORT_V1:DOWN
    let mut s7 = seeded();
    s7.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s7.watch_app_install.is_none() && s7.watch_profiles.is_none());
}

#[test]
fn desktop_app_install_and_profiles_accept_signed_and_unsigned_32bit_mis_error_codes() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let install_id = "44444444-4444-4444-8444-444444444444";

    let mut s = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ready: true,
        verified: true,
        activated: true,
        phase: "OPERATIONAL".into(),
        ..State::default()
    };

    let make_install = |rev: i64, mis: Value| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": rev,
            "observedAt": 1_766_700_000_000i64,
            "installId": install_id,
            "bundleId": "com.example.watchapp",
            "state": "FAILED",
            "progress": 0.0,
            "bytesSent": 0,
            "totalBytes": 1024,
            "profileUdidStatus": "NONE",
            "errorCode": 17,
            "errorDomain": "ACXErrorDomain",
            "misErrorCode": mis,
            "errorMessage": "Code signature invalid"
        })
    };
    let make_profiles = |rev: i64, mis: Value| {
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": rev,
            "observedAt": 1_766_700_000_000i64,
            "canManage": true,
            "profiles": [],
            "lastError": {
                "action": "install",
                "code": 17,
                "misErrorCode": mis
            }
        })
    };

    // Valid signed int32 (-402620395), unsigned uint32 (0xE8008015 = 3892346901), and exact bounds.
    let valid_codes: [i64; 4] = [
        -402_620_395,
        3_892_346_901,
        i64::from(i32::MIN),
        i64::from(u32::MAX),
    ];
    for (idx, code) in valid_codes.into_iter().enumerate() {
        let rev = (idx as i64) + 1;
        s.observe(&format!(
            "DESKTOP_APP_INSTALL_V1:{}",
            make_install(rev, json!(code))
        ));
        assert_eq!(s.watch_app_install_revision, Some(rev));
        assert_eq!(
            s.watch_app_install.as_ref().unwrap()["misErrorCode"].as_i64(),
            Some(code)
        );

        s.observe(&format!(
            "DESKTOP_PROFILES_V1:{}",
            make_profiles(rev, json!(code))
        ));
        assert_eq!(s.watch_profiles_revision, Some(rev));
        assert_eq!(
            s.watch_profiles.as_ref().unwrap()["lastError"]["misErrorCode"].as_i64(),
            Some(code)
        );
    }

    let install_seq_before = s.watch_app_install_seq;
    let profiles_seq_before = s.watch_profiles_seq;

    // Reject out-of-range misErrorCode values (< i32::MIN or > u32::MAX or wrong type).
    let invalid_codes = [
        json!(i64::from(i32::MIN) - 1),
        json!(i64::from(u32::MAX) + 1),
        json!("0xE8008015"),
    ];
    for (idx, bad_mis) in invalid_codes.into_iter().enumerate() {
        let rev = 100 + (idx as i64);
        s.observe(&format!(
            "DESKTOP_APP_INSTALL_V1:{}",
            make_install(rev, bad_mis.clone())
        ));
        assert_eq!(s.watch_app_install_seq, install_seq_before);

        s.observe(&format!(
            "DESKTOP_PROFILES_V1:{}",
            make_profiles(rev, bad_mis)
        ));
        assert_eq!(s.watch_profiles_seq, profiles_seq_before);
    }
}

#[test]
fn watch_connectivity_fences_parsing_and_all_seven_lifecycle_resets() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let pair_b = "99999999-9999-4999-8999-999999999999";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let epoch_b = "33333333-3333-4333-8333-333333333333";

    let mut s = State {
        phase: "OPERATIONAL".into(),
        ready: true,
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ..State::default()
    };

    // Defensive fences never log into journal.
    s.observe("BRIDGE_WC_V1:{\"secret\":\"never\"}");
    s.observe("BRIDGE_WC_EVENT_V1:{\"secret\":\"never\"}");
    assert!(s.journal.is_empty());
    assert!(s.watch_connectivity.is_none());

    // Reject com.apple.* inside DESKTOP_WC_V1 and DESKTOP_WC_EVENT_V1.
    s.observe(&format!(
        "DESKTOP_WC_V1:{}",
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 1,
            "observedAt": 1_766_720_000_000i64,
            "daemonReady": true,
            "firstUnlocked": true,
            "reachableApps": ["com.apple.NanoClock"],
            "discoveredApps": [],
            "activeTransfers": []
        })
    ));
    assert!(s.watch_connectivity.is_none());
    let bad_ev = s.observe(&format!(
        "DESKTOP_WC_EVENT_V1:{}",
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "eventId": "44444444-4444-4444-8444-444444444444",
            "communicationId": "com.apple.NanoClock",
            "channel": "message",
            "observedAt": 1_766_720_000_000i64
        })
    ));
    assert!(bad_ev.wc_event.is_none());

    // Accept valid DESKTOP_WC_V1 and DESKTOP_WC_EVENT_V1 without leaking into journal.
    let valid_wc_line = format!(
        "DESKTOP_WC_V1:{}",
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "revision": 3,
            "observedAt": 1_766_720_000_000i64,
            "daemonReady": true,
            "firstUnlocked": true,
            "reachableApps": ["com.example.DemoWatch"],
            "discoveredApps": ["com.example.Other"],
            "activeTransfers": [{
                "transferId": "55555555-5555-4555-8555-555555555555",
                "communicationId": "com.example.DemoWatch",
                "direction": "outgoing",
                "kind": "file",
                "bytesTransferred": 4000,
                "totalBytes": 16384
            }]
        })
    );
    s.observe(&valid_wc_line);
    assert_eq!(s.watch_connectivity_revision, Some(3));
    assert_eq!(s.watch_connectivity_reachable_count, 1);
    assert!(s.watch_connectivity_daemon_ready);
    assert!(s.journal.is_empty());

    let ev_fx = s.observe(&format!(
        "DESKTOP_WC_EVENT_V1:{}",
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "eventId": "44444444-4444-4444-8444-444444444444",
            "communicationId": "com.example.DemoWatch",
            "channel": "message",
            "requestId": "66666666-6666-4666-8666-666666666666",
            "expectsReply": true,
            "dictionaryMessage": true,
            "payloadB64": "e30=",
            "observedAt": 1_766_720_000_000i64
        })
    ));
    assert_eq!(
        ev_fx.wc_event.as_ref().unwrap()["communicationId"],
        "com.example.DemoWatch"
    );
    assert!(s.journal.is_empty());

    // pending_initial_wc_allowlist_epoch set on READY, OPERATIONAL IDS READY, and EVENT:SETUP_COMPLETE:operational.
    s.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch_b}"));
    assert!(s.watch_connectivity.is_none()); // reset #4: epoch change
    assert_eq!(s.pending_initial_wc_allowlist_epoch.as_deref(), Some(epoch_b));

    // Verify remaining lifecycle resets bump watch_connectivity_seq and clear watch_connectivity:
    let make_populated = || {
        let mut st = State {
            phase: "OPERATIONAL".into(),
            ready: true,
            verified: true,
            activated: true,
            pair_id: Some(pair.into()),
            transport_epoch: Some(epoch.into()),
            pending_initial_wc_allowlist_epoch: Some(epoch.into()),
            ..State::default()
        };
        st.observe(&valid_wc_line);
        assert!(st.watch_connectivity.is_some());
        st
    };

    // #1 fail
    let mut s1 = make_populated();
    let seq1 = s1.watch_connectivity_seq;
    s1.fail("err");
    assert!(s1.watch_connectivity.is_none());
    assert!(s1.pending_initial_wc_allowlist_epoch.is_none());
    assert_ne!(s1.watch_connectivity_seq, seq1);

    // #2 begin_stop
    let mut s2 = make_populated();
    let seq2 = s2.watch_connectivity_seq;
    s2.begin_stop();
    assert!(s2.watch_connectivity.is_none());
    assert!(s2.pending_initial_wc_allowlist_epoch.is_none());
    assert_ne!(s2.watch_connectivity_seq, seq2);

    // #5 LINUX_PAIR_ID_V1 pair change reports revoked_old_pair and resets
    let mut s5 = make_populated();
    let seq5 = s5.watch_connectivity_seq;
    let fx5 = s5.observe(&format!("LINUX_PAIR_ID_V1:{pair_b}"));
    assert_eq!(fx5.revoked_old_pair.as_deref(), Some(pair));
    assert_eq!(fx5.new_pair.as_deref(), Some(pair_b));
    assert!(s5.watch_connectivity.is_none());
    assert!(s5.pending_initial_wc_allowlist_epoch.is_none());
    assert_ne!(s5.watch_connectivity_seq, seq5);

    // #6 LE ACL CONNECTED:
    let mut s6 = make_populated();
    let seq6 = s6.watch_connectivity_seq;
    s6.observe("LE ACL CONNECTED: handle=0x0040");
    assert!(s6.watch_connectivity.is_none());
    assert!(s6.pending_initial_wc_allowlist_epoch.is_none());
    assert_ne!(s6.watch_connectivity_seq, seq6);

    // #7 BRIDGE_TRANSPORT_V1:DOWN
    let mut s7 = make_populated();
    let seq7 = s7.watch_connectivity_seq;
    s7.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s7.watch_connectivity.is_none());
    assert!(s7.pending_initial_wc_allowlist_epoch.is_none());
    assert_ne!(s7.watch_connectivity_seq, seq7);
}

#[test]
fn watch_connectivity_event_accepts_non_uuid_request_id_and_enforces_wc_error_code_range() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let mut s = State {
        phase: "OPERATIONAL".into(),
        ready: true,
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ..State::default()
    };

    // 1. Non-UUID safe token requestId (1..=128 non-control chars) is accepted.
    let non_uuid_id = "watch-transfer-id/2026:req_42";
    let ok_ev = s.observe(&format!(
        "DESKTOP_WC_EVENT_V1:{}",
        json!({
            "version": 1,
            "pair": pair,
            "epoch": epoch,
            "eventId": "44444444-4444-4444-8444-444444444444",
            "communicationId": "com.example.DemoWatch",
            "channel": "messageReply",
            "requestId": non_uuid_id,
            "errorCode": 7011,
            "observedAt": 1_766_720_000_000i64
        })
    ));
    let ev = ok_ev.wc_event.expect("non-UUID requestId and valid errorCode must pass");
    assert_eq!(ev["requestId"], non_uuid_id);
    assert_eq!(ev["errorCode"], 7011);

    // Boundary error codes 0, 7001, 7019 and max-length 128-char requestId pass.
    let max_len_id = "r".repeat(128);
    for code in [0i64, 7001, 7019] {
        let fx = s.observe(&format!(
            "DESKTOP_WC_EVENT_V1:{}",
            json!({
                "version": 1,
                "pair": pair,
                "epoch": epoch,
                "eventId": "44444444-4444-4444-8444-444444444444",
                "communicationId": "com.example.DemoWatch",
                "channel": "messageReply",
                "requestId": max_len_id,
                "errorCode": code,
                "observedAt": 1_766_720_000_000i64
            })
        ));
        assert!(fx.wc_event.is_some(), "expected valid errorCode {code} to pass");
    }

    // 2. Empty, >128-char, or control-char requestId rejected.
    let too_long_id = "x".repeat(129);
    for bad_req in ["", too_long_id.as_str(), "bad\nid", "bad\x7fid"] {
        let fx = s.observe(&format!(
            "DESKTOP_WC_EVENT_V1:{}",
            json!({
                "version": 1,
                "pair": pair,
                "epoch": epoch,
                "eventId": "44444444-4444-4444-8444-444444444444",
                "communicationId": "com.example.DemoWatch",
                "channel": "message",
                "requestId": bad_req,
                "observedAt": 1_766_720_000_000i64
            })
        ));
        assert!(fx.wc_event.is_none(), "expected bad requestId to be rejected");
    }

    // 3. Out-of-range or non-integer errorCode rejected fail-closed.
    for bad_code in [
        json!(-1),
        json!(1),
        json!(7000),
        json!(7020),
        json!(99999),
        json!("7011"),
        json!(7011.5),
        json!(true),
    ] {
        let fx = s.observe(&format!(
            "DESKTOP_WC_EVENT_V1:{}",
            json!({
                "version": 1,
                "pair": pair,
                "epoch": epoch,
                "eventId": "44444444-4444-4444-8444-444444444444",
                "communicationId": "com.example.DemoWatch",
                "channel": "messageReply",
                "requestId": non_uuid_id,
                "errorCode": bad_code,
                "observedAt": 1_766_720_000_000i64
            })
        ));
        assert!(
            fx.wc_event.is_none(),
            "expected invalid errorCode {bad_code} to be rejected"
        );
    }
}

#[test]
fn apple_account_secret_fence_rejects_private_envelopes_without_journaling() {
    for line in [
        "BRIDGE_WATCH_ACCOUNT_SYNC_SEND_V1:bplist_secret",
        "BRIDGE_WATCH_ANISETTE_MATERIAL_V1:bplist_material",
        "DESKTOP_APPLE_ACCOUNT_SEND_V1:QVdBMQ==",
    ] {
        let mut s = State {
            phase: "OPERATIONAL".into(),
            ready: true,
            ids_ready: true,
            verified: true,
            ..State::default()
        };
        s.observe(line);
        assert_eq!(s.phase, "FAILED");
        assert!(!s.ready);
        assert!(s.journal.is_empty(), "secret line must never enter journal");
    }
}

#[test]
fn desktop_apple_account_parsing_monotonicity_and_zero_pii_enforcement() {
    let mut s = State::default();
    let base = json!({
        "version": 1,
        "revision": 2,
        "updatedAtMs": 1_766_800_000_000i64,
        "phase": "AWAITING_TWO_FACTOR",
        "signedIn": false,
        "authType": "hsa2",
        "anisetteMode": "watch_direct",
        "companionAnisetteConfigured": false,
        "hasPet": false,
        "hasPlt": false,
        "hasIdmsData": false,
        "hasPassbookAuth": false,
        "serviceTokenNames": [],
        "trustedDeviceChallengeSent": true,
        "trustedPhones": [
            {"id": 1, "obfuscatedNumber": "••• ••• ••42", "pushMode": "sms"}
        ],
        "errorCode": "INVALID_SECOND_FACTOR_CODE",
        "serverErrorCode": -21669
    });
    s.observe(&format!("DESKTOP_APPLE_ACCOUNT_V1:{base}"));
    assert_eq!(s.apple_account_revision, Some(2));
    assert_eq!(s.apple_account_updated_at, Some(1_766_800_000_000));
    assert_eq!(
        s.apple_account_phase.as_deref(),
        Some("AWAITING_TWO_FACTOR")
    );
    assert!(!s.apple_account_signed_in);
    assert_eq!(s.apple_account_seq, 1);
    assert!(s.journal.is_empty());

    // Lower revision within same session is ignored.
    let mut stale = base.clone();
    stale["revision"] = json!(1);
    stale["phase"] = json!("IDLE");
    s.observe(&format!("DESKTOP_APPLE_ACCOUNT_V1:{stale}"));
    assert_eq!(s.apple_account_revision, Some(2));
    assert_eq!(s.apple_account_seq, 1);

    // Unknown/PII keys are strictly rejected.
    let mut leaked = base.clone();
    leaked["revision"] = json!(3);
    leaked["appleId"] = json!("user@example.com");
    s.observe(&format!("DESKTOP_APPLE_ACCOUNT_V1:{leaked}"));
    assert_eq!(s.apple_account_revision, Some(2));
    assert_eq!(s.apple_account_seq, 1);

    // Raw BRIDGE_APPLE_ACCOUNT_V1 / BRIDGE_WATCH_ACCOUNTS_V1 / BRIDGE_WATCH_ACCOUNT_SYNC_V1 never enter journal.
    s.observe("BRIDGE_APPLE_ACCOUNT_V1:{\"version\":1}");
    s.observe("BRIDGE_WATCH_ACCOUNTS_V1:{\"version\":1}");
    s.observe("BRIDGE_WATCH_ACCOUNT_SYNC_V1:{\"version\":1}");
    assert!(s.journal.is_empty());

    // Service token names containing ':' (matching AppleAccountVaultCodec) parse cleanly,
    // while illegal characters are still rejected.
    let mut with_colon_token = base.clone();
    with_colon_token["revision"] = json!(4);
    with_colon_token["serviceTokenNames"] = json!(["com.apple.gs.idms.pet", "com.apple.gs.idms:custom"]);
    s.observe(&format!("DESKTOP_APPLE_ACCOUNT_V1:{with_colon_token}"));
    assert_eq!(s.apple_account_revision, Some(4));
    assert_eq!(
        s.apple_account.as_ref().unwrap()["serviceTokenNames"],
        json!(["com.apple.gs.idms.pet", "com.apple.gs.idms:custom"])
    );

    let mut invalid_token = with_colon_token.clone();
    invalid_token["revision"] = json!(5);
    invalid_token["serviceTokenNames"] = json!(["com.apple.gs.idms/invalid"]);
    s.observe(&format!("DESKTOP_APPLE_ACCOUNT_V1:{invalid_token}"));
    assert_eq!(s.apple_account_revision, Some(4));
}

#[test]
fn desktop_watch_accounts_and_sync_parsing_monotonicity_and_pending_initial_epoch() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let prompt_idn = "33333333-3333-4333-8333-333333333333";

    // Site 1: BRIDGE_TRANSPORT_V1:READY arms pending_initial_accounts_epoch when ready && verified.
    let mut s = State {
        ready: true,
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        ..State::default()
    };
    s.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));
    assert_eq!(s.pending_initial_accounts_epoch.as_deref(), Some(epoch));

    // Site 2: OPERATIONAL IDS READY arms it.
    let mut s2 = State {
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ..State::default()
    };
    s2.observe("OPERATIONAL IDS READY: same activated pair;");
    assert_eq!(s2.pending_initial_accounts_epoch.as_deref(), Some(epoch));

    // Site 3: EVENT:SETUP_COMPLETE:operational arms it.
    let mut s3 = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ..State::default()
    };
    s3.observe("EVENT:SETUP_COMPLETE:operational");
    assert_eq!(s3.pending_initial_accounts_epoch.as_deref(), Some(epoch));

    // Valid DESKTOP_WATCH_ACCOUNTS_V1 parses observedAtMs, updates state, and clears pending_initial_accounts_epoch.
    let accounts_json = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 2,
        "observedAtMs": 1_766_800_001_000i64,
        "accounts": [{
            "type": "com.apple.account.iTunesStore",
            "authenticated": true,
            "primaryAccount": false,
            "managed": false,
            "identifierPresent": true,
            "usernamePresent": true,
            "dsidPresent": true,
            "altDsidPresent": true
        }],
        "watchDevicePresent": true,
        "watchDeviceObservedAtMs": 1_766_800_001_000i64,
        "anisettePresent": true,
        "anisetteObservedAtMs": 1_766_800_001_000i64,
        "anisetteExpiresAtMs": 1_766_800_061_000i64
    });
    let journal_before = s.journal.len();
    s.observe(&format!("DESKTOP_WATCH_ACCOUNTS_V1:{accounts_json}"));
    assert_eq!(s.watch_accounts_revision, Some(2));
    assert_eq!(s.watch_accounts_observed_at, Some(1_766_800_001_000));
    assert!(s.pending_initial_accounts_epoch.is_none());
    assert_eq!(s.journal.len(), journal_before);

    // Lower revision rejected.
    let mut older_accounts = accounts_json.clone();
    older_accounts["revision"] = json!(1);
    s.observe(&format!("DESKTOP_WATCH_ACCOUNTS_V1:{older_accounts}"));
    assert_eq!(s.watch_accounts_revision, Some(2));

    // Valid DESKTOP_WATCH_ACCOUNT_SYNC_V1 with PROMPT_PENDING sets has_pending_prompt.
    let sync_json = json!({
        "version": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 4,
        "observedAtMs": 1_766_800_002_000i64,
        "state": "PROMPT_PENDING",
        "lastOperation": "SYNC_ACCOUNT",
        "lastAccountType": "com.apple.account.AppleAccount",
        "lastCommand": "prompt",
        "pendingPromptIdn": prompt_idn,
        "pendingPromptAccountType": "com.apple.account.AppleAccount",
        "pendingPromptObservedAtMs": 1_766_800_002_000i64,
        "verificationPending": false
    });
    s.observe(&format!("DESKTOP_WATCH_ACCOUNT_SYNC_V1:{sync_json}"));
    assert_eq!(s.watch_account_sync_revision, Some(4));
    assert_eq!(s.watch_account_sync_observed_at, Some(1_766_800_002_000));
    assert_eq!(s.watch_account_sync_state.as_deref(), Some("PROMPT_PENDING"));
    assert!(s.watch_account_sync_has_pending_prompt);
    assert_eq!(s.journal.len(), journal_before);

    // BRIDGE_TRANSPORT_V1:DOWN clears watch_accounts, watch_account_sync, and pending_initial_accounts_epoch,
    // while preserving companion apple_account!
    s.observe(&format!(
        "DESKTOP_APPLE_ACCOUNT_V1:{}",
        json!({
            "version": 1,
            "revision": 1,
            "updatedAtMs": 1_766_800_003_000i64,
            "phase": "SIGNED_IN",
            "signedIn": true,
            "companionAnisetteConfigured": false,
            "hasPet": true,
            "hasPlt": false,
            "hasIdmsData": false,
            "hasPassbookAuth": false,
            "serviceTokenNames": [],
            "trustedDeviceChallengeSent": false,
            "trustedPhones": []
        })
    ));
    s.pending_initial_accounts_epoch = Some(epoch.into());
    s.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s.watch_accounts.is_none());
    assert!(s.watch_account_sync.is_none());
    assert!(!s.watch_account_sync_has_pending_prompt);
    assert!(s.pending_initial_accounts_epoch.is_none());
    assert!(s.apple_account.is_some());
    assert!(s.apple_account_signed_in);
}


#[test]
fn wallet_and_readiness_state_parsers_split_live_and_offline_probe() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let unique_id = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    assert!(is_valid_canonical_wallet_unique_id(unique_id));
    assert!(is_valid_canonical_wallet_unique_id("abCD0123456789+-EFGHijklMNO="));
    assert!(!is_valid_canonical_wallet_unique_id("abCD0123456789/+-EFGHijklMN="));
    assert!(!is_valid_canonical_wallet_unique_id("short="));

    let mut s = State::default();
    s.pair_id = Some(pair.into());
    s.transport_epoch = Some(epoch.into());
    s.ready = true;
    s.verified = true;

    // Seed offline-persistent local probe BEFORE any live Watch readiness arrives.
    s.set_local_readiness_probe(LocalReadinessProbe {
        probe_revision: 0,
        last_probe_at_ms: 1_766_800_000_500,
        apple_pay_endpoint_reachable: Some(true),
        apns_endpoint_reachable: Some(true),
        app_store_bag_reachable: Some(true),
        app_store_cdn_reachable: Some(false),
        probe_via_socks_proxy: false,
        last_probe_error_code: Some("PROBE_FAILED".into()),
    });
    assert_eq!(s.watch_readiness_seq, 1);

    // Valid DESKTOP_WATCH_WALLET_V1 accepted; journal stays clean.
    let wallet_json = json!({
        "schemaVersion": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 3,
        "updatedAtMs": 1_766_800_001_000i64,
        "syncPhase": "SYNCED",
        "reconciled": true,
        "syncStateVersion": 1,
        "passCount": 1,
        "lastErrorCode": null,
        "activeTransferUniqueId": null,
        "activeTransferProgressPct": 0,
        "passes": [{
            "uniqueId": unique_id,
            "passTypeIdentifier": "pass.com.example.boarding",
            "organizationName": "Example Air",
            "description": "Boarding Pass",
            "logoText": "Example Air",
            "passStyle": "boardingPass",
            "expirationDate": "2027-01-01T00:00:00Z",
            "hasBarcode": true,
            "hasNfc": false,
            "fileSizeBytes": 42_150,
            "source": "companion"
        }]
    });
    let journal_before = s.journal.len();
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{wallet_json}"));
    assert_eq!(s.watch_wallet_revision, Some(3));
    assert_eq!(s.watch_wallet_sync_phase.as_deref(), Some("SYNCED"));
    assert!(s.watch_wallet_reconciled);
    assert_eq!(s.watch_wallet_pass_count, 1);
    assert_eq!(s.journal.len(), journal_before);

    // PII field in pass item must be rejected fail-closed.
    let mut pii_wallet = wallet_json.clone();
    pii_wallet["revision"] = json!(4);
    pii_wallet["passes"][0]["serialNumber"] = json!("SECRET-123");
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{pii_wallet}"));
    assert_eq!(s.watch_wallet_revision, Some(3));

    // Stale epoch rejected.
    let mut stale_wallet = wallet_json.clone();
    stale_wallet["revision"] = json!(5);
    stale_wallet["epoch"] = json!("33333333-3333-4333-8333-333333333333");
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{stale_wallet}"));
    assert_eq!(s.watch_wallet_revision, Some(3));

    // Raw BRIDGE_WATCH_WALLET_V1 / BRIDGE_WATCH_READINESS_V1 fenced from journal.
    s.observe("BRIDGE_WATCH_WALLET_V1:{\"secret\":true}");
    s.observe("BRIDGE_WATCH_READINESS_V1:{\"secret\":true}");
    assert_eq!(s.journal.len(), journal_before);

    // Live DESKTOP_WATCH_READINESS_V1 merges with local probe WITHOUT clobbering probe fields!
    let readiness_json = json!({
        "schemaVersion": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 2,
        "updatedAtMs": 1_766_800_002_000i64,
        "passcodeKnown": true,
        "hasPasscodeSet": true,
        "isPasscodeLocked": false,
        "unlockWithPhoneEnabled": false,
        "passcodeSource": "passbook_provisioning",
        "internetRelayEnabled": true,
        "internetRelayLegacyS3": false,
        "proxyAnnouncementAcknowledged": true,
        "activeRelayFlows": 1,
        "totalRelayFlowsConnected": 4,
        "totalRelayFlowsFailed": 0,
        "socksProxyConfigured": false,
        "socksProxyHostRulesCount": 0,
        "lastProbeAtMs": 0,
        "applePayEndpointReachable": null,
        "apnsEndpointReachable": null,
        "appStoreBagReachable": null,
        "appStoreCdnReachable": null,
        "probeViaSocksProxy": false,
        "lastProbeErrorCode": null
    });
    s.observe(&format!("DESKTOP_WATCH_READINESS_V1:{readiness_json}"));
    let (merged_online, summary_online) = s.merged_readiness_value(true);
    assert!(summary_online.live);
    assert_eq!(merged_online["pair"], pair);
    assert_eq!(merged_online["passcodeKnown"], true);
    assert_eq!(merged_online["hasPasscodeSet"], true);
    assert_eq!(merged_online["proxyAnnouncementAcknowledged"], true);
    assert_eq!(merged_online["lastProbeAtMs"], 1_766_800_000_500i64);
    assert_eq!(merged_online["applePayEndpointReachable"], true);
    assert_eq!(merged_online["appStoreCdnReachable"], false);
    assert_eq!(merged_online["lastProbeErrorCode"], "PROBE_FAILED");
    assert_eq!(merged_online["revision"], 3); // live(2) + probe(1)

    // BRIDGE_TRANSPORT_V1:DOWN clears watch_wallet & watch_readiness_live, preserving local_readiness_probe!
    let seq_before_down = s.watch_readiness_seq;
    s.observe("BRIDGE_TRANSPORT_V1:DOWN");
    assert!(s.watch_wallet.is_none());
    assert!(s.watch_readiness_live.is_none());
    assert!(s.local_readiness_probe.is_some());
    assert!(s.watch_readiness_seq > seq_before_down);
    let (merged_offline, summary_offline) = s.merged_readiness_value(false);
    assert!(!summary_offline.live);
    assert!(merged_offline["pair"].is_null());
    assert!(merged_offline["epoch"].is_null());
    assert_eq!(merged_offline["passcodeKnown"], false);
    assert!(merged_offline["hasPasscodeSet"].is_null());
    assert_eq!(merged_offline["lastProbeAtMs"], 1_766_800_000_500i64);
    assert_eq!(merged_offline["applePayEndpointReachable"], true);

    // LE ACL CONNECTED: and LINUX_PAIR_ID_V1: pair change also clear live state while preserving probe!
    s.ready = true;
    s.verified = true;
    s.transport_epoch = Some(epoch.into());
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{wallet_json}"));
    s.observe(&format!("DESKTOP_WATCH_READINESS_V1:{readiness_json}"));
    assert!(s.watch_wallet.is_some());
    assert!(s.watch_readiness_live.is_some());
    s.observe("LE ACL CONNECTED: handle=0x0001");
    assert!(s.watch_wallet.is_none());
    assert!(s.watch_readiness_live.is_none());
    assert!(s.local_readiness_probe.is_some());

    s.ready = true;
    s.verified = true;
    s.transport_epoch = Some(epoch.into());
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{wallet_json}"));
    s.observe(&format!("DESKTOP_WATCH_READINESS_V1:{readiness_json}"));
    s.observe("LINUX_PAIR_ID_V1:99999999-9999-4999-8999-999999999999");
    assert!(s.watch_wallet.is_none());
    assert!(s.watch_readiness_live.is_none());
    assert!(s.local_readiness_probe.is_some());
}

#[test]
fn wallet_parser_matches_track_a_bounds_and_pass_count_invariant() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let unique_id = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    let pass_type_180 = format!("pass.com.example:boarding/{}", "a".repeat(180 - 26));
    assert_eq!(pass_type_180.chars().count(), 180);
    let org_160 = "O".repeat(160);
    let logo_160 = "L".repeat(160);

    let mut valid = json!({
        "schemaVersion": 1,
        "pair": pair,
        "epoch": epoch,
        "revision": 10,
        "updatedAtMs": 1_766_800_001_000i64,
        "syncPhase": "SYNCED",
        "reconciled": true,
        "syncStateVersion": 1,
        "passCount": 1,
        "lastErrorCode": null,
        "activeTransferUniqueId": null,
        "activeTransferProgressPct": 0,
        "passes": [{
            "uniqueId": unique_id,
            "passTypeIdentifier": pass_type_180,
            "organizationName": org_160,
            "description": "Boarding Pass",
            "logoText": logo_160,
            "passStyle": "boardingPass",
            "expirationDate": "2027-01-01T00:00:00Z",
            "hasBarcode": true,
            "hasNfc": false,
            "fileSizeBytes": 42_150,
            "source": "companion"
        }]
    });

    let mut s = State {
        pair_id: Some(pair.into()),
        transport_epoch: Some(epoch.into()),
        ready: true,
        verified: true,
        ..State::default()
    };
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));
    assert_eq!(
        s.watch_wallet.as_ref().unwrap()["passes"][0]["passTypeIdentifier"],
        pass_type_180
    );
    assert_eq!(
        s.watch_wallet.as_ref().unwrap()["passes"][0]["organizationName"],
        org_160
    );
    assert_eq!(
        s.watch_wallet.as_ref().unwrap()["passes"][0]["logoText"],
        logo_160
    );

    // passTypeIdentifier > 180 chars rejected.
    valid["revision"] = json!(11);
    valid["passes"][0]["passTypeIdentifier"] = json!("a".repeat(181));
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));

    // Control char in passTypeIdentifier rejected.
    valid["revision"] = json!(12);
    valid["passes"][0]["passTypeIdentifier"] = json!("pass.com.\x7fbad");
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));

    // organizationName > 160 chars rejected.
    valid["revision"] = json!(13);
    valid["passes"][0]["passTypeIdentifier"] = json!(pass_type_180);
    valid["passes"][0]["organizationName"] = json!("O".repeat(161));
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));

    // logoText > 160 chars rejected.
    valid["revision"] = json!(14);
    valid["passes"][0]["organizationName"] = json!(org_160);
    valid["passes"][0]["logoText"] = json!("L".repeat(161));
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));

    // passCount != passes.len() rejected.
    valid["revision"] = json!(15);
    valid["passes"][0]["logoText"] = json!(logo_160);
    valid["passCount"] = json!(2);
    s.observe(&format!("DESKTOP_WATCH_WALLET_V1:{valid}"));
    assert_eq!(s.watch_wallet_revision, Some(10));
}

#[test]
fn ota_error_domain_and_diagnostic_validate_escaping_utf8_and_control_bounds() {
    let pair = "11111111-1111-4111-8111-111111111111";
    let epoch = "22222222-2222-4222-8222-222222222222";
    let mut state = State {
        ready: true,
        verified: true,
        activated: true,
        pair_id: Some(pair.into()),
        ..State::default()
    };
    state.observe(&format!("BRIDGE_TRANSPORT_V1:READY:{epoch}"));

    let diag = "Catalog \"https://gdmf.apple.com\" path=C:\\watch\\ota ошибка 更新";
    let valid_obs = json!({
        "pairId": pair,
        "epoch": epoch,
        "known": true,
        "phase": "FAILED",
        "observedAt": 100001,
        "scanCompleted": true,
        "installAttempted": false,
        "installedVersion": "6.0.1",
        "installedBuild": "17R604",
        "targetVersion": null,
        "targetBuild": null,
        "downloadBytes": null,
        "requiredSpaceBytes": null,
        "progress": null,
        "stalled": false,
        "termsAccepted": false,
        "termsAvailable": false,
        "termsRequests": 0,
        "errorCode": 3,
        "errorDomain": "SUBError",
        "errorDiagnostic": diag
    });
    let serialized = serde_json::to_string(&valid_obs).unwrap();
    assert!(serialized.contains(r#"\"https://gdmf.apple.com\""#));
    assert!(serialized.contains(r#"C:\\watch\\ota"#));
    state.observe(&format!("WATCH_UPDATE_V1:{serialized}"));

    let parsed = state.update.as_ref().expect("valid diagnostic accepted");
    assert!(parsed.valid());
    assert_eq!(parsed.error_code, Some(3));
    assert_eq!(parsed.error_domain.as_deref(), Some("SUBError"));
    assert_eq!(parsed.error_diagnostic.as_deref(), Some(diag));

    // Exact 512 UTF-8 byte boundary (170 * 3 = 510 + "ab" = 512 bytes) succeeds.
    let exact_512_utf8 = format!("{}ab", "中".repeat(170));
    assert_eq!(exact_512_utf8.len(), 512);
    let mut boundary_obs = valid_obs.clone();
    boundary_obs["observedAt"] = json!(100002);
    boundary_obs["errorDiagnostic"] = json!(exact_512_utf8);
    state.observe(&format!("WATCH_UPDATE_V1:{boundary_obs}"));
    assert_eq!(state.update.as_ref().unwrap().observed_at, 100002);
    assert_eq!(
        state.update.as_ref().unwrap().error_diagnostic.as_deref(),
        Some(exact_512_utf8.as_str())
    );

    // >512 UTF-8 bytes (171 * 3 = 513 bytes despite only 171 chars) fails Observation::valid().
    let over_512_utf8 = "中".repeat(171);
    assert_eq!(over_512_utf8.len(), 513);
    let mut oversized_obs = valid_obs.clone();
    oversized_obs["observedAt"] = json!(100003);
    oversized_obs["errorDiagnostic"] = json!(over_512_utf8);
    let oversized_parsed: watch_core::update::Observation =
        serde_json::from_value(oversized_obs.clone()).unwrap();
    assert!(!oversized_parsed.valid());
    state.observe(&format!("WATCH_UPDATE_V1:{oversized_obs}"));
    assert_eq!(state.update.as_ref().unwrap().observed_at, 100002);

    // C1 control char (U+0085 NEL) fails Observation::valid() and is ignored.
    let mut c1_diag = valid_obs.clone();
    c1_diag["observedAt"] = json!(100004);
    c1_diag["errorDiagnostic"] = json!("bad\u{0085}diagnostic");
    let c1_parsed: watch_core::update::Observation =
        serde_json::from_value(c1_diag.clone()).unwrap();
    assert!(!c1_parsed.valid());
    state.observe(&format!("WATCH_UPDATE_V1:{c1_diag}"));
    assert_eq!(state.update.as_ref().unwrap().observed_at, 100002);

    // C1 control char in errorDomain and empty strings are also rejected.
    for (field, bad_val) in [
        ("errorDomain", "SUBError\u{0085}"),
        ("errorDomain", ""),
        ("errorDiagnostic", ""),
    ] {
        let mut bad = valid_obs.clone();
        bad["observedAt"] = json!(100005);
        bad[field] = json!(bad_val);
        let parsed_bad: watch_core::update::Observation =
            serde_json::from_value(bad.clone()).unwrap();
        assert!(!parsed_bad.valid(), "expected invalid for {field}={bad_val:?}");
        state.observe(&format!("WATCH_UPDATE_V1:{bad}"));
        assert_eq!(state.update.as_ref().unwrap().observed_at, 100002);
    }
}
