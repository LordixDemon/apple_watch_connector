# Diagnostics, Research Commands, Source Map & Glossary

← [Back to README](../README.md) · [Docs Index](README.md) · [Getting Started](GETTING_STARTED.md)

## Contents

- [Finding the failing layer](#finding-the-failing-layer)
- [Collecting logs](#collecting-logs)
- [Common build and runtime issues](#common-build-and-runtime-issues)
- [Operational whitelist below Companion API](#operational-whitelist-below-companion-api)
- [Root stdin: service and research branches](#root-stdin-service-and-research-branches)
- [Source and evidence map](#source-and-evidence-map)
- [Glossary](#glossary)
- [Licenses and provenance](#licenses-and-provenance)

---

## Finding the failing layer

| Symptom | Check |
| --- | --- |
| Bridge IPC unavailable | APK package/signatures, signature permission, Binder binding/death |
| `PERMISSION_REQUIRED` | Bridge Bluetooth permission; camera/flash have separate gates |
| `BUSY` | Setup/operational owner remains active or stopping |
| Discovery token rejected | Stale advertisement, different candidate, changed session |
| Legacy LE scan `0x0C` (e.g. Pixel 9 Pro) | Check `settings global ble_scan_always_enabled`; `HalTransportSession` automatically retries after `HCI_Reset` and falls back to BT 5 Extended LE (`0x2041`/`0x2042`/`0x2043`) |
| BLE connected but Watch-ready false | BT_CL/security/bond/normal link/IDS not complete |
| Reconnect timeout on `BT_CL opcode 0x02` | Verify `BT_CL POST_CAP_RETRANSMIT` after Watch `opcode=0x90` in `HalBtClTransportHelper` (called by `PairedWatchReconnectFlow`) |
| Control ready but data unavailable | Class-C/D, route, NWSC, service connector, authenticated Hello |
| Setup requires language/locale | Missing authenticated Watch observation; phone locale cannot replace it |
| `QUEUED` without a visible effect | HAL/IDS statuses, correlated response, fresh native observation |
| Face `UNKNOWN` | Timeout/disconnect/ambiguous apply; read full inventory before deciding to retry |
| No records after Replicator handshake | Open file persistence/ACK/application-stage problem |
| Old battery/settings | Timestamp, pair/epoch, connected state; saved snapshot is not a fresh reply |
| Incorrect native preview | Full configuration identity, family/options/style, assets, unsupported shades |
| macOS pairing unavailable | Authorized bootstrap packet transport remains unfinished |

---

## Collecting logs

Read logs separately from Watch commands:

**Android:**

```sh
adb -s "$WATCH_ADB_SERIAL" logcat -d -s WatchBridgeIpc WatchBridge WatchNotification
```

**Linux (after the protocol worker has run):**

```sh
watch_state="${XDG_STATE_HOME:-$HOME/.local/state}/watch-companion"
tail -n 100 "$watch_state/protocol.log"
getcap /usr/local/libexec/watch-companion/watch-linux-hci
```

**Windows:**

```powershell
Get-Content "$env:LOCALAPPDATA\watch-companion\protocol.log" -Tail 100
.\tools\run_windows_companion.ps1 -Check
```

Log files are created after the worker starts. Review and redact identifiers before sharing excerpts; never upload pairing stores, keys, account inputs, or Wi-Fi secrets. Ordinary diagnosis does not require exposing secrets from encrypted pair records.

---

## Common build and runtime issues

| Problem | Action and expected check |
| --- | --- |
| Missing `flutter` / `cargo` / `javac` | Reopen the terminal after installation; check PATH, `JAVA_HOME`, and version commands in [Getting Started](GETTING_STARTED.md#start-from-a-clean-machine) |
| Linux `Missing shared dependencies` | Run `(cd apple-watch-bridge && ./gradlew :core:desktopRuntime)` before building; do not add arbitrary JARs |
| Linux `LINUX_BACKEND_NOT_INSTALLED` / permission error | Re-run `tools/install_linux.py` on the correct bundle; check broker ownership/capabilities and adapter inventory |
| Windows no raw HCI / controller remains unavailable | Use the WinUSB launcher (`tools/run_windows_companion.ps1`) and its matching UAC flow; check `-Check`, the lease log, and [controller recovery](GETTING_STARTED.md#windows-launch-and-controller-recovery-commands) |
| Android `prepareOpticalAsset` / optical pairing unavailable | Public source omits the private `VisualPairing` firmware assets; `build.gradle.kts` auto-skips optical assets unless `-PrequireOpticalAsset=true` is passed. Use `--dart-define=OPTICAL_PAIRING=false` (optionally `-PpinOnly=true`) for PIN-only builds; see [camera build prerequisite](GETTING_STARTED.md#android-sdk-and-camera-build-prerequisite) |
| Android signature / IPC denied | Compare both APK signer digests and the installed signing key; use matching builds |
| Wrong/stale PIN or Watch awaiting a new pair | Select a fresh discovery candidate and use the current on-screen PIN; an old PIN/session cannot resume a reset Watch |
| Setup stalls after an ACK | Inspect current phase/journal and actual Watch screen; do not force a success state or repeatedly reset the Watch |
| macOS BLE list empty | Check Bluetooth permission, proximity, and the Watch's discoverable pairing state; activation is not supported on this backend |

---

## Operational whitelist below Companion API

`OperationalCommandPolicy` additionally allows `REQUEST_REGISTRY`, `REBOOT_WATCH`, `REQUEST_DIAGNOSTIC_ARCHIVES`, `COLLECT_WATCH_DIAGNOSTIC`, `REMOVE_BULLETIN:`, `SEND_SECTION_INFO:`, all five `SoftwareUpdateSession.allows(...)` commands (`UPDATE_QUERY`, `UPDATE_SCAN`, `UPDATE_DOWNLOAD:<build>`, `UPDATE_INSTALL:<build>`, `UPDATE_TERMS:<build>`), and native staged-resource commands. (`PULL_HEALTH` is handled directly via `HalCommandReader` and `OperationalWatchService.pullHealth()` rather than `OperationalCommandPolicy`.) Reboot/collection are separate diagnostic actions; a whitelist entry does not imply a Companion method or button.

---

## Root stdin: service and research branches

Parser: [HalCommandReader.java](../apple-watch-bridge/protocol-runtime/src/main/java/dev/applewatchandroid/bridge/HalCommandReader.java). It is broader than production Companion; research commands are not a normal Connect flow.

| Group | Names / purpose |
| --- | --- |
| Lifetime | `STOP`; EOF closes the command owner and requires root stop |
| Discovery & pairing mode | `COMPANION_DISCOVERY_V1`, `SELECT_DISCOVERED_WATCH_V1:`, `PAIRING_STRATEGIES_V1:`, `EXPERIMENTAL_LEGACY_PAIRING_V1:1\|0` |
| Inputs | `OPTICAL_PAIRING_CODE_V1:`, `PIN:`, local identity/local IDS/restored session prefixes |
| Persistence | `BOND-STORED`, `BOND-STORE-FAILED`, `PAIRING-SESSION-STORED`, `PAIRING-SESSION-STORE-FAILED` |
| Typed operational & desktop | `BridgeCommandCodec.REQUEST_PREFIX`, `DESKTOP_COMMAND_V1:`, `WATCH_UPDATE_COMMAND_V1:`, Health outbound prefix, FindMyPhone result prefix |
| Native direct input | `PING_WATCH`, `SET_WATCH_SETTING:`, `SEND_BULLETIN:`, `REMOVE_BULLETIN:`, `PULL_HEALTH`, `UPDATE_QUERY`, `UPDATE_SCAN`, `UPDATE_DOWNLOAD:<build>`, `UPDATE_INSTALL:<build>`, `UPDATE_TERMS:<build>` |
| Generic research send | `SEND_APP_DATA:`, `SEND_APP_PROTOBUF:`; route/payload validation still applies |
| Link / IDS diagnostics | `CLOSE_IKE_SESSION`, `PROBE_IDS_KEYS`, `OPEN_IDS_CONTROL`, `SEED_STALE_FLOW:` |
| Snapshots | `DISCOVER_NATIVE_SNAPSHOTS`; discovery does not prove snapshot reception |
| Activation input | Credential/retry/cancel prefixes in `ActivationChallengeManager` |
| Setup research | `SYNC_PROGRESS:`, `PUBLISH_PAIRED_SYNC`, `FORCE_ACTIVATION_CONFIRMED`, `REDRIVE_ACTIVATION`, `RETRY_ACTIVATION`, `FORCE_SETUP_OBSERVED` |
| Explicit rejection | `FINISH_SETUP`, legacy `SET_ACTIVE_FACE:` |

Force/replay branches are historical research mechanisms. They do not generate physical evidence or replace normal activation/Setup policy. Reproduce experiments from dated reports with their recorded preconditions and outcomes.

---

## Source and evidence map

### Locate a specific call

| Question | Primary source |
| --- | --- |
| Which Companion methods are accepted? | [CompanionBridgeService](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/CompanionBridgeService.java) |
| How are setup/connect/replacement admitted? | [CompanionConnectionPolicy](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/CompanionConnectionPolicy.java) |
| Where are UI lifetime and backend selection? | [CompanionScope](../apple-watch-companion/lib/app/companion_scope.dart), [companion_backend.dart](../apple-watch-companion/lib/services/companion_backend.dart) |
| How does Dart form commands? | [BridgeCommands](../apple-watch-companion/lib/services/bridge_commands.dart) |
| Who owns the operational pair? | [OperationalWatchService](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/OperationalWatchService.java) |
| Who owns root HAL? | [RootBluetoothHalHost](../apple-watch-bridge/hal/src/main/java/dev/applewatchandroid/bridge/RootBluetoothHalHost.java) |
| Where are handshake and packet events? | [HalTransportSession](../apple-watch-bridge/protocol-runtime/src/main/java/dev/applewatchandroid/bridge/HalTransportSession.java) |
| Where is the normal-link/IDS boundary? | [NormalLinkIdsSessionBridge](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/NormalLinkIdsSessionBridge.java) |
| How does a topic choose its lane? | [IdsApplicationRoute](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/IdsApplicationRoute.java) |
| Which statuses/ACKs exist? | [BridgeCommandCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/BridgeCommandCodec.java) |
| Where is durable pairing evidence? | [PairingSessionRecord](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/PairingSessionRecord.java) |
| How does initial sync complete? | [AppleWatchPostCommitCoordinator](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/AppleWatchPostCommitCoordinator.java) |
| Who receives native faces? | [ClockFaceSyncReceiver](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ClockFaceSyncReceiver.java) |
| Who confirms face mutation? | [ClockFaceDeltaSession](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ClockFaceDeltaSession.java) |
| Where are sealed uploads/export? | [NativeFaceTransferDispatcher](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/NativeFaceTransferDispatcher.java) |
| Where are Monogram/Pigment codecs? | [MonogramPreferenceCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/MonogramPreferenceCodec.java), [PigmentPreferenceCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/PigmentPreferenceCodec.java) |
| Where are Health/Find Phone effects? | [OperationalHealthController](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/OperationalHealthController.java), [LinuxHealthController](../linux-watch-host/src/dev/applewatchandroid/bridge/LinuxHealthController.java), [OperationalPhoneFinder](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/OperationalPhoneFinder.java) |
| Where are Legacy S1/S2/S3 strategies? | [strategy/legacy/](../apple-watch-bridge/protocol-runtime/src/main/java/dev/applewatchandroid/bridge/strategy/legacy/) and [IdsUtunSession](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/IdsUtunSession.java) |
| Where is portable Rust state? | [watch-core session](../crates/watch-core/src/session.rs), [watch-pairing](../crates/watch-pairing/src/lib.rs) |
| Where is desktop ABI & Linux/Windows backend? | [watch-core-ffi](../crates/watch-core-ffi/src/lib.rs), [watch-transport-linux](../crates/watch-transport-linux/src/backend.rs) |
| Where is QUIC? | [watch-replicator-quic](../crates/watch-replicator-quic/src/lib.rs) |

### Protocol and physical reports

| Topic | Document |
| --- | --- |
| Feature groups / acceptance | [Feature Registry](WATCH_FEATURE_REGISTRY.md), [Coverage Plan](WATCH_FEATURE_COVERAGE_PLAN.md) |
| Module boundaries / lifecycle | [Bridge Architecture](BRIDGE_ARCHITECTURE.md), [Companion Architecture](COMPANION_ARCHITECTURE.md) |
| Camera PSK → activation → visible face | [Optical Result](live-20261006-optical-pairing/RESULT.md) |
| Setup UI versus native evidence | [Setup Chain](live-20261005-sync/SETUP_CHAIN.md), [Completion 388](SETUP_COMPLETION_388.md) |
| Battery, Notifications, Phone Finder, Health | [Battery 346](live-20261005-sync/BATTERY-346-HARDWARE-EVIDENCE.md), [Notifications 345](live-20261005-sync/NOTIFICATION-345-ACTION-CLAIMS-EVIDENCE.md), [Phone Ping 350](live-20261005-sync/PHONE-PING-350-COMPANION-EVIDENCE.md), [Health 375](live-20261005-sync/HEALTH-375-DEFAULTS-MIRROR-EVIDENCE.md) |
| Watch7,13 / 23S620 protocol, faces & sleep | [Protocol Stack](WATCH713_23S620_PROTOCOL_STACK.md), [ClockFace Sync](WATCH713_23S620_CLOCKFACE_SYNC_MEASUREMENTS.md), [Slot Geometry](WATCH_FACES_23S620_SLOT_GEOMETRY.md), [Sleep Derivation](WATCH713_23S620_SLEEP_STAGE_DERIVATION.md) |
| Watch6,1 / 23U95 AirTraffic media sync | [AirTraffic Measurements](WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md) |
| Watch5,11 / 21S651 Legacy Strategy 3 | [Strategy 3 Report](WATCH5_11_21S651_STRATEGY3_PAIRING.md), [iPhone Capture Report](live-20261203-iphone-capture/IKEV2_COC_DEEP_REPORT.md), [Experimental Legacy Pairing](EXPERIMENTAL_LEGACY_PAIRING.md) |
| Ultra 1 / 26.2 connection analysis | [Ultra 1 Analysis](ULTRA1_26_2_CONNECTION_ANALYSIS.md) |
| Android HCI exclusivity & no-root USB | [Pixel 10 Pro HCI Exclusivity](ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md), [No-Root USB-OTG](NO_ROOT_USB.md) |
| Native preview coverage & swatches | [Coverage 51](WATCH_FACES_NATIVE_COVERAGE_51.md), [Sections 89](WATCH_APP_NATIVE_OPTION_SECTIONS_89.md), [Swatches 90](WATCH_APP_NATIVE_OPTION_SWATCHES_90.md), [Replicator 39](WATCH_FACES_REPLICATOR_39.md) |
| macOS limitations / evidence | [macOS Rust Core](MACOS_RUST_CORE.md), [Transport Findings](MACOS_PAIRING_TRANSPORT_FINDINGS.md) |
| Linux pairing, activation & adapters | [Linux Companion 91](LINUX_COMPANION_91.md), [Adapter Selection 94](LINUX_ADAPTER_SELECTION_94.md) |
| Shared-runtime refactor & release guide | [Stage 92](REFACTOR_RELEASE_92.md), [Stage 93](REFACTOR_RELEASE_93.md), [Build & Release](BUILD_AND_RELEASE.md) |
| Localization | [LOCALIZATION.md](LOCALIZATION.md) |

When adding a feature, update its API row, route, completion rule, and evidence together. Captures should record build/model, preconditions, input identity/hash, sent/received data, and inference limits. Never reuse ARM addresses or firmware results across builds without verification.

---

## Glossary

| Term | Meaning in this project |
| --- | --- |
| HCI / ACL | Controller interface and Bluetooth data packets |
| L2CAP / CID | Bluetooth channels and negotiated channel identifiers |
| BT_CL | Apple control/service negotiation (`CID 0x003A`) before dynamic pairing/normal pipes |
| ERTM | L2CAP enhanced retransmission, ordering, and windows |
| uIKE / IKE SA | Pairing/relay security association and authenticated key exchange |
| SMP / OOB | LE Secure Connections and out-of-band authentication material |
| NetworkRelay | Normal-link transport and authenticated relay endpoint negotiation |
| ESP / IPsec | Protection of inner IP packets after SA establishment |
| IDS / Alloy | Apple identity/service delivery and application-topic messaging |
| NWSC | Network.framework service connector routing |
| NanoRegistry / NR | Pair/device registry and lifecycle properties |
| PBBridge | Phone/Watch Setup, activation, and Buddy messages |
| NPS / PairedSync / PSY | Preference transport and synchronization lifecycle/observers |
| NanoTimeKit / NTK | Native watch-face models, collection, and presentation |
| OPACK | Native object serialization for Replicator envelopes/bodies |
| Readback | Fresh Watch observation confirming an expected result |
| Pair / epoch / revision | Pair identity / current session / observed baseline version |
| Receipt | Acceptance/delivery acknowledgment at a particular layer |

---

## Licenses and provenance

Third-party tree/binary licenses and provenance remain in their own `LICENSE`/`NOTICE` files and reports. [Bridge NOTICE](../apple-watch-bridge/NOTICE) covers its relevant components. These documents do not assign a new blanket license to those materials.
