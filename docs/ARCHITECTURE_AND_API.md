# Architecture & Companion → Bridge IPC API

← [Back to README](../README.md) · [Docs Index](README.md) · [Protocol Stack](PROTOCOL_STACK.md)

## Contents

- [Project layout](#project-layout)
- [System architecture](#system-architecture)
- [End-to-end call map](#end-to-end-call-map)
- [Complete Companion → Bridge API registry](#complete-companion--bridge-api-registry)

---

## Project layout

```text
.
├── apple-watch-companion/       Shared Flutter UI; Android IPC and desktop Rust FFI
├── apple-watch-bridge/
│   ├── core/                    Java wire codecs, crypto, policies, mirrors, JVM tests
│   ├── protocol-runtime/        Shared controller/session/stdin runtime; no Android SDK
│   ├── hidl-stubs/              Compile-time stubs for HIDL Bluetooth HAL fallback
│   ├── hal/                     Android root entry, AIDL/HIDL Bluetooth HAL & file adapters
│   └── app/                     Android services, Keystore/SQLite, USB-OTG host, permissions, IPC
├── crates/
│   ├── watch-protocol/          Rust framing, FE25 advertisements, BT_CL normal handoff
│   ├── watch-pairing/           Portable uIKE control/PIN security; no OS I/O
│   ├── watch-core/              Sessions, observations, transport interface
│   ├── watch-transport-macos/   CoreBluetooth ownership and callbacks
│   ├── watch-transport-linux/   Desktop worker, Linux HCI, Windows USB HCI, headless daemon
│   ├── watch-transport-windows/ WinRT discovery/BLE diagnostic transport
│   ├── watch-core-ffi/          Versioned C ABI & Linux UNIX control socket for desktop
│   └── watch-replicator-quic/   Socket-free pinned QUIC engine and Android JNI
├── src/                         Compatibility facade and USB framing utilities
├── tools/                       Builds, native captures, .pklg decoders, D-Bus relay, verification
├── linux-watch-host/            Linux/shared desktop protocol host, Health & bulletin CLI
├── windows-watch-host/          Windows protocol host and DPAPI storage
└── docs/                        Guides, architecture, protocol specs, and hardware reports
```

Build boundaries are defined in [Gradle settings](../apple-watch-bridge/settings.gradle) and the [Cargo workspace](../Cargo.toml). `artifacts/`, `target/`, `build/`, and historical `source-before/` trees contain generated or archival files outside the current application sources.

---

## System architecture

```mermaid
flowchart LR
    User[User] --> UI[Flutter Companion]
    UI --> Facade[WatchBridgeService / BridgeTransport]
    Facade --> Android[PlatformBridgeTransport]
    Android --> Channels[CompanionFlutterBridge]
    Channels --> Binder[BridgeIpcClient / Messenger]
    Binder --> IPC[CompanionBridgeService]
    IPC --> Setup[BridgeSetupService / Engine]
    IPC --> Op[OperationalWatchService]
    Setup --> Root[RootBluetoothHalHost / USB-OTG]
    Op --> Root
    Root --> HAL[HalTransportSession]
    HAL --> Core[Java core: codecs / coordinators]
    HAL <--> Watch[Apple Watch]
    Facade --> DesktopUI[RustBridgeTransport]
    DesktopUI --> ABI[watch-core-ffi]
    ABI --> Rust[watch-core / watch-pairing / watch-protocol]
    ABI --> Desktop[watch-transport-linux / desktop backend]
    Desktop --> Worker[LinuxProtocolHost / WindowsProtocolHost]
    Worker --> HAL
    HAL <--> Broker[Linux HCI USER / Windows USB HCI]
    Broker <--> Watch
    Rust --> CB[watch-transport-macos / CoreBluetooth]
    CB -. unfinished pairing bootstrap .-> Watch
    HAL --> JNI[watch-replicator-quic: JNI]
```

One Android Bridge APK contains `app`, `hal`, `protocol-runtime`, `core`, and the QUIC `.so`. Companion is a separate APK. The Java package `dev.applewatchandroid.bridge` remains shared across modules, with compile dependencies `app → hal → protocol-runtime → core`, `app → core`, and `hal → compileOnly hidl-stubs`. Linux and Windows workers reuse `protocol-runtime` and `core` with platform controller and storage adapters. Rust owns desktop worker lifetime and public state; Flutter accesses it through the C ABI (`watch-core-ffi`).

Flutter owns the user connection flow. The Bridge launcher redirects into Companion. Closing a screen leaves the operational foreground service running. One owner holds the HAL; one serial transport state machine orders packets.

Additional deep dives: [Bridge Architecture](BRIDGE_ARCHITECTURE.md), [Companion Architecture](COMPANION_ARCHITECTURE.md), [macOS Rust Core](MACOS_RUST_CORE.md), [WatchConnectivity SDK](WATCH_CONNECTIVITY_SDK.md), and [Watch Apps Acceptance Runbook](WATCH_APPS_ACCEPTANCE.md).

---

## End-to-end call map

These maps cover implemented cross-layer transitions and significant calls. Arrows show work direction; some transitions are asynchronous queues. Source conditions and runtime evidence determine whether a particular branch executes.

### Companion → Watch command

```mermaid
sequenceDiagram
    actor Owner as User
    participant UI as Flutter screen / controller
    participant Dart as BridgeCommands
    participant Channel as PlatformBridgeTransport
    participant Native as CompanionFlutterBridge / BridgeIpcClient
    participant IPC as CompanionBridgeService
    participant Op as OperationalWatchService
    participant HAL as HalCommandReader / HalTransportSession
    participant IDS as NormalLinkIdsSessionBridge
    participant Watch as Watch service
    Owner->>UI: Select action
    UI->>Dart: Typed method + baseline/target
    Dart->>Channel: invoke(method, args)
    Channel->>Native: MethodChannel
    Native->>IPC: Messenger COMMAND=3, version=1, requestId
    IPC->>IPC: Signature, payload, pair/epoch, policy checks
    IPC->>Op: sendCommand(command, requestId)
    Op-->>IPC: Accepted into local queue?
    IPC-->>UI: QUEUED / REJECTED / UNAVAILABLE
    Op->>HAL: BRIDGE_COMMAND_V1 + encoded request
    HAL->>IDS: sendApplicationProtobuf / sendApplicationData
    IDS->>Watch: Authenticated application message
    Watch-->>IDS: ACK / response / later observation
    IDS-->>HAL: SessionEvent
    HAL-->>Op: Typed status / native observation
    Op-->>IPC: BridgeIpcDispatcher + public state
    IPC-->>Native: STATE=102
    Native-->>UI: EventChannel → decoded observation
```

Pairing/activation use `BridgeSetupService`. Large `.watchface` packages pass through `NativeFaceTransferDispatcher` before the mutation command. Binding Companion to IPC does not start HAL or create a pair.

### Watch → UI observation

```text
Watch packet
  → Bluetooth HAL callback / HCI ACL
  → HalTransportSession
  → NormalLinkIdsSessionBridge.accept…
  → normal link: ERTM / NetworkRelay / authenticated ESP
  → IDS: IPv6 / TCP / NWSC / control or application stream
  → IdsModernSessionCoordinator.SessionEvent
  → handleIncomingProtobufEvent / feature receiver / typed observation
  → root stdout IPC → OperationalWatchService
  → BridgeIpcDispatcher + CompanionSessionState
  → CompanionBridgeService.state() / STATE=102
  → BridgeIpcClient → BridgeStateProjection
  → EventChannel → WatchBridgeService / BridgeObservation
  → WatchObservationController / WatchConnectionProvider / feature controller
  → Provider → widgets
```

A publication is decoded as a whole before its projections are emitted. Transport loss or pair changes invalidate connected/native state. Late replies from an earlier epoch must not restore stale state.

### What each confirmation proves

| Value / event | Meaning |
| --- | --- |
| `QUEUED` | Bridge accepted the request into its local queue |
| `HAL_ACCEPTED` | Root transport accepted the structured request |
| `IDS_QUEUED` | IDS allocated the message, correlated by message UUID |
| `APP_ACK_RECEIVED` | The matching application acknowledgment arrived |
| `APP_RESPONSE_RECEIVED` | The matching application response arrived; its meaning is protocol-specific |
| `NATIVE_FACE_APPLIED` | Complete correlated Watch readback confirmed the face transaction |
| `APPLIED` | A value accepted by the Flutter confirmed wrapper; cannot be inferred from queue/ACK |
| `EXPIRED`, `FAILED`, `REJECTED`, `UNKNOWN` | Distinct incomplete outcomes; `UNKNOWN` does not rule out a partial effect |
| `OBSERVED` | Public-state read response; individual field freshness still matters |

The stage enum is defined in [BridgeCommandCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/BridgeCommandCodec.java). This is not one universal linear pipeline: requests have different stages, and a persisted snapshot can be old.

---

## Complete Companion → Bridge API registry

This registry lists the current Android IPC handlers and separate local adapter methods. Arguments are summarized; exact validation/size rules live in the linked implementation. This is an internal API between two signed applications.

### IPC contract

| Layer | Contract |
| --- | --- |
| Flutter commands | MethodChannel `dev.applewatchandroid.companion/bridge` |
| Flutter observations | EventChannel `dev.applewatchandroid.companion/events` |
| Native service | `dev.applewatchandroid.bridge.CompanionBridgeService` |
| Permission | `dev.applewatchandroid.bridge.permission.COMPANION_IPC`, `signature` protection |
| Messenger request | `1 = SUBSCRIBE`, `2 = GET_STATE`, `3 = COMMAND` |
| Messenger reply | `101 = RESPONSE`, `102 = STATE`, `103 = STATUS` (async operation status receipts) |
| Envelope | `version=1`, canonical `requestId` UUID; commands include `method` and typed Bundle args |
| Admission | Companion package and matching signature; at most 4 subscribed clients |
| Companion client | At most 32 pending requests, 5-second deadlines, binding-death recovery |
| Root command | `BRIDGE_COMMAND_V1:` + Base64 binary request `{id, epoch, deadlineMs, command}` |
| Root status | `BRIDGE_COMMAND_STATUS_V1:` + Base64 typed status |

Local text/file adapters use separate `…/text` and `…/face_files` channels; these operations are not Watch IDS commands.

### Connection and Setup

| Method | Path / condition |
| --- | --- |
| `connectWatch` | `START_OPERATIONAL`: same eligible saved pair |
| `disconnectWatch` | `STOP_SESSION`: setup or operational owner |
| `beginPairing` | `START_SETUP`: no saved pair |
| `beginOpticalPairing` | `START_SETUP`: native optical payload and no saved pair |
| `replacePairOptically` | Explicit replacement: matching saved pair, optical code, verified backup |
| `resumeSetup` | Matching saved pair not yet operationalEligible |
| `submitPin` | Forward to the current setup owner |
| `selectDiscoveredWatch` | Forward a temporary discovery token to setup |
| `activationResponse` | Forward a challenge response to setup |
| `confirmSetup` | Activated matching pair; safe owner-confirmed completion |
| `unpairWatch` | `FORGET_PAIR`: removes saved pairing via `BridgeIdentityStore.forgetPairing(...)`, clears health & session state, returns `APPLIED` (also implemented on desktop Rust FFI) |
| `finishSetup` | Explicit `REJECTED` policy; legacy force-finish disabled |
| `auditStockBond` | Separate setup diagnostic flow for matching pair |
| `importStockBond` | Guarded stock bond import flow |
| `alignStockIdentity` | Guarded stock identity diagnostic flow |
| `probeStockReconnect` | Guarded stock reconnect probe |

Sources: [CompanionConnectionPolicy](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/CompanionConnectionPolicy.java), [CompanionBridgeService](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/CompanionBridgeService.java).

### Operational commands

| Method | Arguments / command | Completion evidence |
| --- | --- | --- |
| `pingWatch` | `PING_WATCH` → FindMyLocalDevice | Correlated response; physical sound verified separately |
| `refreshWatchState` | `REQUEST_DEVICE_ABOUT` | SystemSettings About response / telemetry |
| `refreshFaceCollection` | `REQUEST_FACE_COLLECTION` | Complete accepted native collection snapshot |
| `syncWifi` | `SYNC_CURRENT_WIFI` | V2 archive delivery; network join checked separately |
| `setActiveFace` | `faceId` → `NATIVE_FACE_SELECT:` | Newly confirmed selected UUID |
| `duplicateNativeFace` | `sourceFaceId`; new UUID from requestId | New face/archive in readback |
| `removeNativeFace` | `faceId` | UUID absent from readback; final face cannot be removed |
| `reorderNativeFaces` | Exact permutation in `faceIds` | Full matching order in readback |
| `updateNativeFace` | `faceId`, binary `configuration` | Matching configuration in readback |
| `addNativeFace` | `.watchface` `archive`, up to 128 KiB inline | New target UUID and archive in readback |
| `setNativeMonogram` | `pairId`, `epoch`, `revision`, `text` | New paired monogram observation |
| `setNativePigmentVisibility` | Pair/epoch, timestamps, full baseline sets, `changes` | Paired pigment mirror; queue/ACK insufficient |
| `setWatchSetting` | `setting`, boolean `value` | Native NPS observation of the exact key |
| `sendNotification` | `title`, `message`, `sectionId`, `sectionDisplayName` | Native bulletin path; card/action checked separately |
| `setNotificationRelay` | `enabled` boolean | Enables/disables Android notification listener forwarding |
| `retryPendingNotifications` | Replays pending Android bulletins | Queued delivery on live Class-C bulletin route |
| `pullHealth` | `PULL_HEALTH` | Triggers `OperationalHealthController` / `LinuxHealthController` read-only `Restore → Changes` pull |
| `stopPhonePing` | Local Android effect stop | `STOPPED` on successful local stop |
| Software Update (OTA) | `querySoftwareUpdate` / `checkSoftwareUpdate` / `downloadSoftwareUpdate` / `installSoftwareUpdate` *(desktop Rust FFI also exposes `acceptSoftwareUpdateTerms`)* | Authenticated peer Hello build after Watch reboot |
| Watch Apps Catalog (M1/M6) | `getWatchApps`, `refreshWatchApps` (`REQUEST_WATCH_APPS`), `uninstallWatchApp` (`UNINSTALL_WATCH_APP:`), `installSystemWatchApp` (`INSTALL_SYSTEM_WATCH_APP:`) | `BRIDGE_APPS_V1:` snapshot + `APP_RESPONSE_RECEIVED`; uninstall gated fail-closed by `IXAppRemovability` (`>= 10.3`) |
| Watch Storage (M2) | `getWatchStorage`, `refreshWatchStorage` (`REQUEST_WATCH_STORAGE`), `purgeWatchStorageCache` (`PURGE_WATCH_STORAGE_CACHE:`) | `BRIDGE_STORAGE_V1:` snapshot + `APP_RESPONSE_RECEIVED` + post-purge follow-up scan |
| Watch App Preferences & Layout (M3) | `getWatchAppPreferences`, `updateWatchAppPreferences` (`UPDATE_WATCH_APP_PREF:`) | `BRIDGE_APP_PREFS_V1:` mirror snapshot + `APP_ACK_RECEIVED` (raw `ActiveDSID` never exposed) |
| Watch App Installer & Profiles (M4/M6) | `beginWatchAppUpload`, `appendWatchAppUpload`, `finishWatchAppUpload`, `cancelWatchAppUpload`, `installWatchAppFromPath` *(desktop)*, `cancelWatchAppInstall`, `getWatchAppInstallState`, `getWatchProfiles`, `refreshWatchProfiles`, `installWatchProfile`, `removeWatchProfile` | `BRIDGE_APP_INSTALL_V1:` (`COMPLETED` after two-stage `ACXSocket` `P=true` → `P=false`) & `BRIDGE_PROFILES_V1:` (`T=6..13`) |
| WatchConnectivity Management (M5) | `getWatchConnectivityState`, `approveWatchConnectivityPlugin`, `revokeWatchConnectivityPlugin`, `rotateWatchConnectivityToken` *(desktop FFI)* | `BRIDGE_WC_V1:` binding/allowlist state (`COMPANION_IPC` / Desktop FFI owner-only; never exposed on `control.sock`) |

The operational service checks readiness/policy; root validates the envelope again. Face operations also require known current inventory. Root rejects legacy `SET_ACTIVE_FACE:`: native collection protocol is required.

### Archives and local platform actions

| Method | Behavior |
| --- | --- |
| `beginNativeFaceImport` | Creates pair/epoch upload with declared total; optional faceId/baselineHash for resources |
| `appendNativeFaceImport` | Sequential chunks with offset validation |
| `finishNativeFaceImport` | Validates/seals package, queues native add/resources command |
| `cancelNativeFaceImport` | Cancels an unfinished upload |
| `exportNativeFace` | Chunked saved native package export with offset/total/SHA-256 |
| `getState` | Returns `client.observedState`; does not request fresh Watch state |
| `requestConnectionPermissions` | Opens the Bridge permission screen for connection scope |
| `requestNotificationAccess` | Opens Android notification listener access settings for Companion/Bridge |
| `requestPhoneFlashPermission` | Opens the permission screen; `OPENED` does not mean granted |
| `startOpticalDecoder` | Starts native optical worker for declared width/height |
| `processOpticalFrame` | Supplies a bounded packed UV frame; not an IDS packet |
| `stopOpticalDecoder` | Closes reader/worker resources |
| `discardOpticalCandidate` | Discards the temporary native candidate handle |

Upload/export live in [NativeFaceTransferDispatcher](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/NativeFaceTransferDispatcher.java) (and [WatchAppTransferDispatcher](../apple-watch-bridge/app/src/main/java/dev/applewatchandroid/bridge/WatchAppTransferDispatcher.java) for `.ipa` staging). The package store also checks limits/lifetime. `replaceNativeFaceResources` is a Dart upload wrapper, not a separate Bridge IPC method.

### Isolated third-party WatchConnectivity SDK endpoints

Third-party WatchKit companion apps NEVER bind to `CompanionBridgeService` (`COMPANION_IPC`) and NEVER access the desktop `control.sock` management socket:

- **Android:** Exported `dev.applewatchandroid.bridge.WatchConnectivityPluginService` (`Messenger` + `ParcelFileDescriptor`) verifies caller UID, single-package signing certificate SHA-256 (`GET_SIGNING_CERTIFICATES`), and owner-approved `(pairId, watchAppBundleId)` bindings while hard-blocking `com.apple.*`.
- **Linux / Windows Desktop:** Dedicated multi-client JSON-lines `WatchConnectivityService` on `$XDG_RUNTIME_DIR/watch-companion/wc.sock` (`0700`/`0600`) on Linux and `\\.\pipe\watch-companion-wc-<SID>` (`FILE_FLAG_FIRST_PIPE_INSTANCE`, `PIPE_REJECT_REMOTE_CLIENTS`, user-only SDDL DACL) on Windows, authenticating 256-bit tokens via constant-time SHA-256 comparison (`tokenSha256` only on disk).

See [WATCH_CONNECTIVITY_SDK.md](WATCH_CONNECTIVITY_SDK.md) for the complete wire/SDK specification and [WATCH_APPS_ACCEPTANCE.md](WATCH_APPS_ACCEPTANCE.md) for live hardware acceptance criteria.

### Flutter methods without a current Android implementation

| Method | Actual behavior |
| --- | --- |
| `syncSettings` | Adapter error `UNIMPLEMENTED`; use supported per-key `setWatchSetting` |
| `acceptSoftwareUpdateTerms` | Adapter error `UNIMPLEMENTED` on Android Bridge IPC (implemented on desktop Rust FFI via `UPDATE_TERMS:<build>`) |
| `triggerCall` | Adapter error `UNIMPLEMENTED`; telephony codecs/topics do not establish real call relay |
| `callAction` | Adapter error `UNIMPLEMENTED`; Android answer/decline flow is not connected |

The native Companion whitelist rejects these before sending Binder commands. A direct unknown method to Bridge also yields `UNIMPLEMENTED`. `finishSetup` remains an explicitly rejected legacy policy method, but the adapter does not forward it.

Sources: [BridgeCommands](../apple-watch-companion/lib/services/bridge_commands.dart), [CompanionFlutterBridge](../apple-watch-companion/android/app/src/main/kotlin/dev/applewatchandroid/companion/apple_watch_companion/CompanionFlutterBridge.kt). `_invokeConfirmed()` accepts only `APPLIED`, so `QUEUED` does not become confirmed success.
