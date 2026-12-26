# Protocol Stack, Pairing, Activation & IDS Routing

← [Back to README](../README.md) · [Docs Index](README.md) · [Architecture & API](ARCHITECTURE_AND_API.md)

## Contents

- [Protocol stack](#protocol-stack)
- [Fresh pairing, step by step](#fresh-pairing-step-by-step)
- [Activation and Setup completion](#activation-and-setup-completion)
- [Operational reconnection](#operational-reconnection)
- [IDS routes and handlers](#ids-routes-and-handlers)
- [Keys, storage, and ownership](#keys-storage-and-ownership)

---

## Protocol stack

### Establishing the link (Modern Strategy 4, watchOS 9+)

```text
BLE advertisement / FE25 setup metadata (legacy or BT 5 Extended LE fallback)
  → explicitly selected fresh Watch candidate
  → HCI LE connection
  → L2CAP
  → BT_CL fixed signaling CID 0x003a
  → VERSION / services / CREATE / ACCEPT
  → dynamic pairing pipe
  → uIKE security + PIN (SPAKE2+/PPK) or optical (PSK) authentication
  → OOB / LE Secure Connections SMP / durable Bluetooth bond
  → encrypted normal-link registration (NetworkRelay / Terminus)
```

### IDS application traffic over the normal link

```text
Application protobuf / binary plist / resource / native face payload
  ↕ IDS application stream + ServiceMap topic
  ↕ NWSC service connector + TCP + inner IPv6
  ↕ authenticated ESP / Class-C or Class-D IPsec
  ↕ NetworkRelay
  ↕ L2CAP ERTM on negotiated dynamic channels
  ↕ HCI ACL
  ↕ Bluetooth HAL / Linux HCI USER / Windows USB HCI / Android USB-OTG
  ↕ BLE link
```

[NormalLinkIdsSessionBridge](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/NormalLinkIdsSessionBridge.java) defines the boundary: normal link owns IKE/ESP/NetworkRelay/ERTM; IDS owns decrypted IPv6/TCP, NWSC, and control/data streams. IKE establishes SAs; ordinary application payloads travel through ESP.

**A topic is not a separate TCP connection.** Services sharing priority and protection class use the same canonical connector. Class-C/D identify protected routes, not separate apps or radio channels.

For older watchOS versions (`watchOS 1–10`, Strategies 1–3 including verified Strategy 3 Direct IPsec on `Watch5,11 / watchOS 10.3.1` and experimental Strategy 2 `IDSBTLink` on Series 3), see [Experimental Legacy Pairing](EXPERIMENTAL_LEGACY_PAIRING.md) and the [Watch5,11 Strategy 3 report](WATCH5_11_21S651_STRATEGY3_PAIRING.md). For full wire measurements on Apple Watch SE 3 (`Watch7,13`, watchOS `26.3 / 23S620`), see [Watch7,13 Protocol Stack](WATCH713_23S620_PROTOCOL_STACK.md).

---

## Fresh pairing, step by step

### 1. Admit a session owner

Companion calls `beginPairing` or `beginOpticalPairing`. `CompanionConnectionPolicy` checks Bluetooth permission, known saved identity, and exclusive ownership. A normal begin does not replace a saved pair. Explicit `replacePairOptically` requires the current saved pair UUID and a verified encrypted replacement backup.

### 2. Start the controller runtime

`BridgeSetupService / BridgeSetupEngine → RootBluetoothHalHost → HalTransportSession.initialize() → runTransportHandshake()` (or `LinuxProtocolHost` / `WindowsProtocolHost` on desktop).

The host validates invocation and acquires the exclusive HCI/HAL lease. Transport configures the controller, receives stable local identity from the app, and sets ACL buffer/credits and event masks. If legacy LE scan setup returns `0x0C` (Command Disallowed, e.g. on Pixel 9 Pro), `HalTransportSession` pre-clears legacy scan/advertising, retries after `HCI_Reset`, and automatically falls back to Bluetooth 5 Extended LE (`0x2041`/`0x2042`/`0x2043`).

### 3. Discover and select the actual Watch

Scanning yields advertisements. Valid FE25 setup metadata identifies product/watchOS/pairing strategy. `WatchDiscoverySelection` publishes bounded temporary tokens. Companion submits `selectDiscoveredWatch`, and freshness is rechecked before use. Manufacturer data alone does not establish pairability.

### 4. Open the pairing transport

After LE connection, `BT_CL` negotiates `VERSION` / `REMOTE_SERVICES` / `COMMON_SERVICES` / `CREATE_CHANNEL` / `ACCEPT`. Dynamic CIDs come from negotiation, not constants. In HAL this reaches `probeControlSaInit()`.

### 5. Establish control security

Calls in [HalTransportSession](../apple-watch-bridge/protocol-runtime/src/main/java/dev/applewatchandroid/bridge/HalTransportSession.java):

```text
runTransportHandshake()
  → probeControlSaInit()
  → probeAdditionalKeyExchange()
  → probeControlIkeAuth()
  → selected authentication branch
```

These negotiate security and validate authenticated payloads. They do not yet establish a durable bond, IDS readiness, or activation.

### 6. Authenticate through PIN or optical pairing

```mermaid
flowchart TD
    Control[Authenticated control transport] --> Choice{Pairing method}
    Choice --> PIN[probePinAuthMethod / awaitWatchPin]
    PIN --> PPK[SPAKE2+ / PPK pairing path]
    PPK --> Pair[probePairingSession]
    Choice --> Camera[Camera → native optical reader]
    Camera --> Handle[Single-use opaque handle in native Companion]
    Handle --> Code[110-byte OpticalPairingCode]
    Code --> Bind[Bind to fresh setup advertisement]
    Bind --> PSK[probeOpticalPairing: PSK/1, authentication at MID2]
    PSK --> Notify[exchangePairingPrivateNotifies]
    Pair --> Notify
    Notify --> SMP[completeLeSecureConnectionsSmp]
    SMP --> Store[Encrypted durable pair / bond]
    Store --> Normal[completeModernNormalRegistration]
    Normal --> IDS[attachModernIdsSession]
```

PIN and optical pairing have different authentication paths and message counters. Optical code is bound to fresh setup advertisement data. Decoding an image does not authenticate a pair.

The Android camera reader runs in a separate native `:optical` process. Dart receives a public name and a temporary handle. Explicit Pair/Replace transfers native payload through signature-protected IPC. The handle is single-use; its documented lifetime is 120 seconds and request deadline 10 seconds.

The current spatial reader uses a local hash-pinned transitional `23G71` firmware backend generated at build time. An independent portable spatial detector remains unfinished. Arm64 is supported; other native ABIs reject initialization. Required binary inputs cannot be replaced with arbitrary files.

### 7. Persist security material and the bond

`exchangePairingPrivateNotifies()` leads to OOB/SMP and `completeLeSecureConnectionsSmp()`. The app seals records and returns persistence results to root. `BOND-STORED` / `PAIRING-SESSION-STORED` differ from merely requesting persistence; a storage failure cannot advance a successful commit.

### 8. Establish the normal link and IDS

`completeModernNormalRegistration() → attachModernIdsSession()` establishes the normal pipe and protected routes. NetworkRelay/IKE Class-D and Class-C precede IDS control Hello, service routing, and data lanes. On watchOS 27 (`Watch8,2`, `27.0.1` / `27.2.0`), ordinary `IKE_AUTH` responder metadata keeps Terminus version `24` and sets `flags[0] = 0x02` (`[2, 0, 0, 0, 0, 0, 0, 0]`). Device-info and NanoRegistry property exchange follow.

Sources: [optical result](live-20261006-optical-pairing/RESULT.md), [typed setup state chain](live-20261006-optical-pairing/SETUP-387-STATE-CHAIN.md), [PairingSessionRecord](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/PairingSessionRecord.java).

---

## Activation and Setup completion

### Sequence after security and IDS

| Step | Owner / data | Transition condition |
| --- | --- | --- |
| 1. IDS bootstrap | `IdsModernSessionCoordinator`, `IdsBootstrapState`, device info | Authenticated identity and live control/data lanes |
| 2. Initial registry | `AppleWatchInitialSetupIdsAdapter`, NanoRegistry properties | Required properties received and identity reconciled |
| 3. Language / locale | `WatchLocaleSnapshot`, preference archive | Authenticated Watch language/locale only; no Android-locale fallback |
| 4. Commit `isPaired` | Initial setup coordinator and durable record | Required checkpoints/barriers valid |
| 5. Activation | `HalPostCommitOrchestrator`, `ActivationProxyWorker`, PBBridge | Actual Albert HTTPS activation result (or already-activated `pbbridge type=4` after flushed permit grace); owner Activation Lock input travels separately |
| 6. Normal / initial sync prep | PBBridge 36, then 21 / response 18 | Correlated response; not Setup completion |
| 7. Wi-Fi | `InitialWifiSyncWorker` | Supported network, same pair/generation, live setup Class-C lane |
| 8. PairedSync | NPS domain, active/completed sync state | Native observer/saga conditions, not progress wording alone |
| 9. Exit Setup | Buddy / Carousel and completion policy | Separate native evidence or explicit owner confirmation of a visible face |
| 10. Normal reconnect | Operational policy | Same eligible saved pair; setup transport safely stopped |

### Native Watch path reconstructed from binaries

```mermaid
flowchart TD
    Activation[Activation] --> PB36[PBBridge 36: Normal / notifyActivationCompleted]
    PB36 --> PB21[PBBridge 21: PrepareInitialSync]
    PB21 --> PB18[PBBridge 18: correlated response]
    Scheduler[Phone PairedSync scheduler] --> NPS[NPS type 0: com.apple.pairedsync]
    NPS --> Prefs[CFPreferences / synchronize]
    Prefs --> Note[PSYWatchSyncStateChangedNotification]
    Note --> UIObserver[PSYSyncStateObserver]
    Note --> SagaObserver[PSYSyncClientStateObserver]
    UIObserver --> Finished[BuddyFinished.syncDidComplete]
    SagaObserver --> Saga[NanoRegistry PairedSync saga]
    Finished --> Exit[exitCriteria / haptic / Start or Crown]
    Exit --> Dismiss[completeAndDismiss / suspendApp / buddyDone]
    Dismiss --> Clock[Carousel / watch face]
    Saga --> IDSComplete[Local IDS sync completion]
```

There are two independent observer branches. PBBridge 4 activation, response 18, AppACK, and sent progress do not independently establish visible Clock. Exact handlers and build distinctions (`23S303`, `23U67`, `23G71`) are retained in [SETUP_CHAIN.md](live-20261005-sync/SETUP_CHAIN.md).

### Public phases and durable checkpoints

`SetupProgressState.Phase` defines:

```text
IDLE, STARTING, DISCOVERING, CONNECTING, PIN_REQUIRED, SECURITY, IDS,
REGISTRY, CONFIGURING, ACTIVATING, ACTIVATION_INPUT, ACTIVATED, SYNCING,
WAITING_FOR_WATCH, VERIFYING_RECONNECT, VERIFIED, FAILED, STOPPING, STOPPED
```

This is projection vocabulary, not one mandatory order for every scenario. `BridgeSetupEngine` prevents regression and clears late owner-input fields.

`PairingSessionRecord` preserves durable wire numbering:

| Value | Checkpoint | Value | Checkpoint |
| ---: | --- | ---: | --- |
| 1 | `PAIRING_MATERIAL_PERSISTED` | 10 | `INITIAL_PROPERTIES_RECEIVED` |
| 2 | `SMP_BONDED_RAW` | 11 | `READY_TO_COMMIT_IS_PAIRED` |
| 3 | `STOCK_BOND_IMPORTED` | 12 | `IS_PAIRED_COMMITTED` |
| 4 | `STOCK_ENCRYPTED_RECONNECT` | 13 | `ACTIVATION_CONFIRMED` |
| 5 | `NETWORK_RELAY_PRELUDE_NEGOTIATED` | 14 | `IS_SETUP_CONFIRMED` |
| 6 | `CLASS_D_ESTABLISHED` | 15 | `PAIRED_SYNC_COMPLETE` |
| 7 | `CLASS_C_ESTABLISHED` | 16 | `SETUP_COMPLETE` |
| 8 | `IDS_CONTROL_READY` | 17 | `CLOCK_VISIBLE_CONFIRMED` |
| 9 | `IDS_DATA_READY` | 18 | `OPERATIONAL_HEALTH_CONFIRMED` |

Flags, evidence, and identity are checked as well. A high ordinal alone does not admit operational mode. Owner confirmation is stored separately from native evidence. Unobserved legacy terminal records are not automatically eligible for normal reconnect.

---

## Operational reconnection

```mermaid
sequenceDiagram
    participant UI as Companion
    participant Policy as CompanionConnectionPolicy
    participant Op as OperationalWatchService
    participant Store as Encrypted pair / bond store
    participant HAL as Root host / HalTransportSession
    participant Watch as Watch
    UI->>Policy: connectWatch(pairId)
    Policy->>Policy: Saved eligible matching pair, idle owner
    Policy->>Op: START_OPERATIONAL
    Op->>Store: Load and validate existing records
    Op->>HAL: Start with operational pairing identity
    HAL->>HAL: requireMatchingActivatedPair
    HAL->>Watch: Reconnect + encryption + BT_CL (incl. POST_CAP_RETRANSMIT)
    HAL->>Watch: NetworkRelay / Class-C,D / IDS bootstrap
    Watch-->>HAL: Authenticated Hello / state
    HAL-->>Op: Ready epoch + observations
    Op-->>UI: Connected + current native values
    Note over Op,Watch: Setup / Albert / Buddy replay disabled
```

On watchOS 27 (`Watch8,2`), the Watch emits `BT_CL` capability exchange `opcode=0x90` before answering `REMOTE_SERVICES`; `HalBtClTransportHelper` (invoked by `PairedWatchReconnectFlow`) immediately issues `BT_CL POST_CAP_RETRANSMIT` after `0x90`, receiving `COMMON_SERVICES (0x02)` in ~81–82 ms in community hardware runs on Android 13 and Windows 11.

`OperationalWatchService` owns root lifetime, readiness epoch, the bounded command queue, and reconnect. Feature controllers receive `OperationalSessionAccess`; they cannot start a second root owner or replace the pair.

When retries are allowed, failure-count delays are **15 → 30 → 60 seconds**. IDS policy rejection or incomplete paired commit may prohibit reconnect. A timer does not override these conditions.

Disconnect cleans up and releases ownership. A second flow cannot acquire HAL during `STOPPING`. A new reconnect has a new transport epoch; earlier commands are invalidated.

---

## IDS routes and handlers

The table follows [IdsApplicationRoute](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/IdsApplicationRoute.java) and [IdsEncryptedChannelPolicy](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/IdsEncryptedChannelPolicy.java). **`alloy.X` expands to `com.apple.private.alloy.X`.** Standard socket-pair routes use urgent priority unless noted otherwise (default/sync priorities and dedicated raw-stream connectors are marked in the table below). A valid route does not establish complete feature support.

| Topic suffix | Class | Phone codec / consumer | Watch-side purpose |
| --- | --- | --- | --- |
| `alloy.bluetoothregistry` | D | `NanoRegistryPropertyCodec`, Class-D setup | Registry properties / lifecycle |
| `alloy.bluetoothregistryclassc` | C | Initial/property registry path | Class-C registry exchange |
| `alloy.pbbridge` | C | `PbBridgeCodec`, post-commit coordinator | Activation / Buddy / Setup |
| `alloy.preferencessync.pairedsync` | C | `PairedSyncCodec`, paired mirror, sync coordinator | Paired preferences / sync state |
| `alloy.preferencessync` | D | `PreferencesSyncCodec`, `WatchAppPreferencesMirror`, NPS consumers | Ordinary preferences, Watch App Store & Carousel layout settings |
| `alloy.bulletindistributor` | C | Bulletin transport, notification listener | Notifications / actions |
| `alloy.bulletindistributor.settings` | D | Bulletin settings | Notification policy |
| `alloy.findmylocaldevice` | D | `FindMyLocalDeviceCodec`, `OperationalPhoneFinder` | Play sound / Find Phone |
| `alloy.health.sync.classc` | C | `OperationalHealthController`, `LinuxHealthController`, encrypted codecs | Health synchronization |
| `alloy.telephony` | C | Telephony research codecs | Telephony route; full native acceptance unproven |
| `alloy.timesync` | D | Timesync messages | Time exchange |
| `alloy.timezonesync` | D | Timezone messages | Timezone exchange |
| `alloy.clockface.sync` | D | `ClockFaceSyncClient/Receiver`, delta session | NanoTimeKit native collection |
| `alloy.systemsettings` | D | `NanoSystemSettingsDiagnostics`, `WatchStorageSession`, reboot codec | About, `NSSUsage` app storage/cache purge (`types 1–4`), reboot & diagnostics |
| `alloy.wifi.networksync` | C | `WifiNetworkSyncCodec`, workers | Network archive V2 ADD |
| `alloy.sysdiagnose` | C | `SysdiagnoseArchiveInventory/Collection` | Diagnostic archive operations |
| `alloy.idscredentials` | D | `IdsDeviceInfoExchange`, commands 11/12 | Mutual device credentials, separate from login/activation |
| `alloy.otaupdate` | D | `SoftwareUpdateCodec`, `SoftwareUpdateSession` | Native watchOS OTA query, terms, download & install |
| `alloy.appsyncconduit` *(legacy V1, watchOS 6–7)* | D *(Default-D / Urgent-D)* | `AppSyncConduitCodec`, `AppConduitCatalogSession`, `AppConduitProfileSession` | Legacy V1 Watch app catalog, built-in system apps, provisioning profiles (`T=6..13`), counterpart catalog (pre-10.3 fail-closed removability, no `T=34`) |
| `alloy.appsyncconduit.v2` *(V2, watchOS 8+)* | C *(Default-C / Urgent-C)* | `AppSyncConduitCodec`, `AppConduitCatalogSession`, `AppConduitProfileSession` | Watch app catalog (`T=1/2`, `T=23/24`, `T=30/31`), `IXAppRemovability` (`T=34/35`, `T=33` on `>= 10.3`; fail-closed on `8.0–10.2`), uninstall (`T=3/5`), system reinstall (`T=21/22`), profiles (`T=6..13`) |
| `alloy.appconduit` / `alloy.appconduit.v2` *(raw TCP connector, port `61314`)* | D default *(C & D admitted, `RAW_STREAM`)* | `AppConduitInstallSession`, `AcxSocketFramer`, `StreamableZipReader` | Two-stage (`P=true` → `P=false`) `ACXSocket` WatchKit `.ipa` installation (`appconduit` for watchOS 6–7; `appconduit.v2` for watchOS 8+) |
| `alloy.watchconnectivity` *(+ third-party `subService` + `0x16`)* | C *(Default / Sync / Urgent)* | `WatchConnectivitySession`, `WatchConnectivityCodec`, `PizBufCodec`, `IdsResourceTransferStore` / `IdsResourceTransferSender` | WatchConnectivity `WCDProto*` messaging, application context, userInfo, and `COMMAND_RESOURCE_TRANSFER (0x16)` file transfers ([SDK spec](WATCH_CONNECTIVITY_SDK.md)) |
| `alloy.watchconnectivity.classd` | D | `WatchConnectivitySession`, `WatchConnectivityCodec` | WatchConnectivity Class-D lifecycle (`FirstUnlock*` types 10–12, `PairedSyncComplications*` types 15–16) |
| `alloy.airtraffic` *(raw TCP connector, port `61314`)* | C *(C & D admitted, `RAW_STREAM`)* | `AirTrafficSessionController`, `AirTrafficWireCodec` *(opt-in `-Dwatch.airtraffic.enabled=true` via `IdsEncryptedChannelPolicy`)* | Media-sync session handshake & Ping ([Watch6,1 report](WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md)) |

`pairedsync` has its own **Class-C** route; inheriting Class-D from ordinary `preferencessync` is incorrect. Unknown topics are rejected. Companion Internet Relay ("Shoes" TCP proxy over IPv6/ESP, IKE `ProxyNotify 0xC60D`, port `62742`) and StateReplicator over NetworkRelay/QUIC are documented in [Features & Services](FEATURES_AND_SERVICES.md#companion-internet-relay-shoes-proxy).

---

## Keys, storage, and ownership

| Owner | Responsibility |
| --- | --- |
| `CompanionScope` | Shared Bridge and disposal |
| `WatchBridgeService` | Platform subscription, typed public streams, projections |
| `BridgeIpcClient` | Binder connection, pending requests/deadlines, binding death |
| `BridgeSetupService / Engine` | Setup foreground lifetime, owner input, safe stop |
| `OperationalWatchService` | Saved pair runtime, epoch/readiness, commands/reconnect |
| `RootBluetoothHalHost` | Exclusive HAL lease, startup/exit |
| `HalTransportSession` | Serial packet queue/state machine, transient SAs, cleanup |
| App Keystore / Linux AES-GCM / Windows DPAPI stores | Sealed pair/bond/IDS records and persisted identity |
| `PairingSessionRecord` | Versioned plaintext model inside its owner; sealing required before disk |
| `PairedSyncPreferenceStore` / mirrors | Pair-scoped preferences and write baselines |
| `ClockFaceSyncClient` / package store | Header sequence/generation and validated native packages |
| Health stores | Peer identity, inbox/replay/session/anchors/defaults/desktop cache boundaries |
| Rust C ABI | Rust-owned JSON allocations; Dart releases with `aw_core_free` |

Key correlations: **pair UUID** identifies a saved pair; **epoch** the current transport session; **requestId** a command; **message UUID** one IDS message; **generation/sequence/revision** protocol freshness or a baseline.

Keys, PINs, optical payloads, and Wi-Fi passwords are not UI data. Public snapshots contain permitted projections. Pair/epoch changes, close, or timeout invalidate pending commands and late callbacks. Interrupted native mutations must not be replayed automatically.
