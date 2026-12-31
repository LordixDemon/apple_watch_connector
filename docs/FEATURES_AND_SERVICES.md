# Features & Watch Services

← [Back to README](../README.md) · [Docs Index](README.md) · [Protocol Stack](PROTOCOL_STACK.md)

## Contents

- [Native faces: read, mutate, import, resources](#native-faces-read-mutate-import-resources)
- [Settings, pigments, and monograms](#settings-pigments-and-monograms)
- [Weather cities](#weather-cities)
- [Notifications](#notifications)
- [Find Watch / Find Phone](#find-watch--find-phone)
- [Wi-Fi](#wi-fi)
- [Health & Sleep](#health--sleep)
- [Watch Software Updates (OTA)](#watch-software-updates-ota)
- [Companion Internet Relay (Shoes proxy)](#companion-internet-relay-shoes-proxy)
- [Modern StateReplicator and QUIC](#modern-statereplicator-and-quic)
- [AirTraffic media sync](#airtraffic-media-sync)

---

## Native faces: read, mutate, import, resources

### Three independent data sets

1. **Native Watch collection:** actual UUIDs, ordering, selection, configurations, and packages received from the Watch.
2. **Local design library:** Flutter designs, HTTP catalog/cache, local files; saving here does not install a Watch face.
3. **Native preview assets/metadata:** original images and Companion parameters; rendering a preview does not confirm installation.

### Reading inventory

```text
refreshFaceCollection
  → REQUEST_FACE_COLLECTION
  → HalTransportSession.drainOutboundAppMessages()
  → ClockFaceSyncClient.reserveHeader()
  → ClockFaceSyncHeaderCodec.fullRequest()
  → NormalLinkIdsSessionBridge.sendClockFaceCollectionRequest()
  → Watch clockface.sync
  → ClockFaceSyncReceiver: session, parts, archive/configuration validation
  → native collection / package persistence
  → publishClockFaceObservation()
  → IPC snapshot → NativeFaceCollection → UI
```

Header sequence/generation is persisted separately. Incomplete multipart data is not published as a complete library. Recovery includes a known unfinished session: this controls native synchronization, not deletion of user faces. See also [Watch7,13 clock-face sync measurements](WATCH713_23S620_CLOCKFACE_SYNC_MEASUREMENTS.md) and [slot geometry](WATCH_FACES_23S620_SLOT_GEOMETRY.md).

### Mutation: a complete delta transaction

```mermaid
sequenceDiagram
    participant UI as NativeFaceController / editor
    participant Bridge as CompanionBridgeService
    participant Plan as ClockFaceDeltaCommand / Plan
    participant Tx as ClockFaceDeltaSession
    participant Watch as Watch clockface.sync
    participant Rx as ClockFaceSyncReceiver
    UI->>Bridge: Command + committed face UUID / config
    Bridge->>Plan: Validate inventory, target, payload, baseline
    Plan->>Tx: Pair / epoch / watchPeer / session
    Tx->>Watch: START
    Watch-->>Tx: Correlated START response
    loop Change batches
        Tx->>Watch: BATCH(index, changes)
        Watch-->>Tx: Matching session/index response
    end
    Tx->>Watch: END
    Watch-->>Tx: END accepted / rollback / error
    Tx->>Watch: Request complete readback
    Watch-->>Rx: Complete native collection
    Rx->>Tx: Observe full correlated result
    alt Expected result present
        Tx-->>UI: APPLIED / NATIVE_FACE_APPLIED
    else Timeout / disconnect / ambiguous partial result
        Tx-->>UI: UNKNOWN or REJECTED
    end
```

Stages are `START_READY → START_WAIT → BATCH_READY → BATCH_WAIT → END_READY → END_WAIT → READBACK_WAIT → APPLIED`, with terminal `REJECTED` / `UNKNOWN`. Readback timeout is **180 seconds**. Replies must match topic, message identifier, session, Watch peer, and batch index.

A batch/end error can follow a partial write. The state machine does not automatically replay mutations; inspect a fresh observation first. Sources: [ClockFaceDeltaSession](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ClockFaceDeltaSession.java), [ClockFaceDeltaPlan](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ClockFaceDeltaPlan.java), [ClockFaceDeltaCommand](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ClockFaceDeltaCommand.java).

### `.watchface`, Photos, and resources

```text
Native archive → validate structure/configuration/resources → UI draft/review
  → explicit Add / resource replacement
  → inline for Add archive ≤ 128 KiB
  → otherwise beginNativeFaceImport(total, pair, epoch, optional baseline)
  → sequential appendNativeFaceImport(offset, chunk ≤ 64 KiB)
  → finishNativeFaceImport → sealed staged package
  → NATIVE_FACE_ADD_FILE / NATIVE_FACE_RESOURCES_FILE
  → native delta transaction → Watch readback
```

Archive limit is **16 MiB**, and Bridge transfer TTL **30 minutes**. Export returns chunks ≤ **64 KiB**, stable `total`/`sha256`, and checked `offset`. Dart assembles bytes and verifies final SHA-256. A pair/epoch change stops transfer. Unfinished uploads are canceled or expire on Bridge.

Photos crop/resource editing uses actual resources and a baseline package hash. Local preview/draft changes do not themselves submit mutations. Installed-face autosave has a guarded controller; gallery creation requires explicit Add.

### Native UI and previews

Companion includes catalogs/options, AppIntent parameters/identity, complication layout, Photos metadata, pigment/monogram editors, indexed/component preview codecs, and a decode queue. Research captures bind complete configuration identities. One face family's results do not automatically apply to others.

Stage 90 verifies Activity Analog swatch components against **530 independent native reference images**, with maximum premultiplied channel difference **2/255** and alpha difference **0**. This is offline research validation; production generic-option UI integration remains open. Unsupported fractions and native geometry are documented in [Stage 90 swatches](WATCH_APP_NATIVE_OPTION_SWATCHES_90.md).

---

## Settings, pigments, and monograms

### Watch settings

| API enum | NPS domain | Native key | Notes |
| --- | --- | --- | --- |
| `RIGHT_WRIST` | `com.apple.nano` | `wornOnRightArm` | Two-way preference |
| `INVERT_SCREEN` | `com.apple.nano` | `invertUI` | Two-way preference |
| `TIME_24_HOUR` | `.GlobalPreferences` | `AppleICUForce24HourTime` | Not marked two-way by the codec |

`setWatchSetting → SET_WATCH_SETTING:<enum>:<bool> → WatchSettingsCodec.encode → NPS → Watch preference observer`. Missing or malformed values remain **unknown**, not `false`. Unix time differs from the Apple preference epoch (`978307200` seconds).

### Add Colors / pigment visibility

NPS domain: `com.apple.NanoTimeKit`. Keys: `SelectedPigmentList` and `AutoSelectedPigmentList`. These are pair-scoped palette fullname sets, not individual face JSON fields.

```text
Watch NPS type-0 update
  → NtkPreferenceEnvelope (shared parse)
  → PigmentPreferenceCodec
  → pair-scoped durable PigmentPreferenceMirror
  → Companion baseline: pair / epoch / both timestamps / complete sets
  → manual visibility change
  → setNativePigmentVisibility
  → PigmentPreferenceCommand validates the same baseline
  → guarded paired NPS write
  → new observed mirror confirms values
```

Automatic and manual sets have different lifecycles. The writer validates both baseline collections and preserves native manual opt-out semantics. Limits: **1023 names**, **64 KiB** value bytes. Scoped preferences are not replayed from an inappropriate global cache.

### Monograms

`customMonogram` uses domain `com.apple.NanoTimeKit`, with a separate mirror/revision and writer. The path is Foundation-compatible normalization/rules → current pair/epoch/revision baseline → `setNativeMonogram` → guarded NPS write → paired observation.

The face monogram switch and global text are distinct values. Editor state, delivery receipt, and observed text remain separate. Details: [Foundation normalization](WATCH_APP_FOUNDATION_TEXT_72.md), [Monogram editor](WATCH_APP_MONOGRAM_EDITOR_73.md).

---

## Weather cities

Open **My Watch → Weather Cities** on Android, Linux, or Windows to manage the ordered list of saved cities pushed to the Apple Watch Weather app (`group.com.apple.weather` / `phoneData`).

- **Protocol & state (`NativeWeatherLocationsCodec` + `WeatherLocationsMirror`):** Encodes a pair-scoped stateful Coherence CRDT v5 ordered dictionary (`savedLocations`) over one-way NanoPreferencesSync (`phoneData`), merges inbound Watch `watchData` updates into the per-pair mirror so subsequent edits, reorders, deletions, and clears supersede Watch-side changes cleanly, and tracks delivery through `APP_ACK_RECEIVED` via `setWeatherCities` → `SYNC_WEATHER_LOCATIONS:<base64>`.
- **100% offline companion search:** City lookup runs completely on-device inside a background Dart isolate (`Isolate.run`) over the bundled deduplicated GeoNames `cities15000` catalog (`apple-watch-companion/assets/weather/cities.json`, 34,298 unique cities, licensed separately under CC BY 4.0 — see [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)). No city search queries leave the device; the Watch itself fetches weather forecasts directly from Apple.

---

## Notifications

### Android notification mirroring

```mermaid
flowchart LR
    Apps[Android notification] --> Listener[AppleWatchNotificationListenerService]
    Listener --> Mirror[Bulletin payload / stable identity / revision]
    Mirror --> Op[OperationalWatchService]
    Op --> IDS[IDS bulletindistributor: Class-C]
    IDS --> Watch[Watch bulletin]
    Watch --> Action[Watch action / reply / dismiss]
    Action --> Claims[Durable claim + identity/revision validation]
    Claims --> Effect[Android action / RemoteInput / cancellation]
```

Old actions must not affect newer revisions or another chat. Duplicate claims survive restart. Notification access, per-app policy, and available Android actions require separate checks. Test bulletin delivery does not establish every app, icon, attachment, Focus, or haptic policy.

In Companion, open **My Watch → Notifications → Allow Notification Access** and enable **Apple Watch Notification Mirror** in Android settings. The screen shows access, listener, and Watch readiness separately. Apps appear after posting a notification; their exact package controls are persisted by Bridge. Reconnect restores existing alerts silently. **Notification Queued** confirms only phone queue acceptance; check the Watch to confirm display.

Notification images: Bridge extracts `BigPictureStyle` (`EXTRA_PICTURE` / `EXTRA_PICTURE_ICON`), the latest `MessagingStyle` image URI, or a photo-sized `largeIcon` fallback, bounded to 512 px and 64 KiB PNG/JPEG. It transfers the image over IDS `0x16` using the native `[0x01][gzip(bplist)]` framing, attaches the `attachmentID` (tag 40), `attachmentType = 1`, `containsUpdatedAttachment`, and rewrites the bulletin attachment to a file URL with `BLTFileURLType = 1` and `BLTFileURLKey = sectionID--publisherBulletinId`. Image-only updates keep the original bulletin identity and use quiet modify semantics. Recent Delivery Diagnostics records content-free `IMAGE_ATTACHED` / `IMAGE_DROPPED` events with bounded codes such as `pic_icon_jpeg_9k` or `large_icon_decode_failed`; image bytes, URLs, titles and bodies are never logged or recorded. A receipt still does not prove that the Watch rendered the image.

### Linux desktop notification relay (D-Bus & KDE Connect)

On Linux, [watch_notify_relay.py](../tools/watch_notify_relay.py) passively monitors `org.freedesktop.Notifications` via D-Bus `BecomeMonitor` and relays desktop and KDE Connect notifications (with urgency mapping, updates, and dismissal sync) to the local UNIX control socket exposed by `watch-core-ffi` / `watch-linux-daemon` (mode `0700`/`0600`, same user). [LinuxBulletinCli](../linux-watch-host/src/dev/applewatchandroid/bridge/LinuxBulletinCli.java) provides manual bulletin injection over the same control socket.

---

## Find Watch / Find Phone

- **Phone → Watch:** `pingWatch → PING_WATCH → FindMyLocalDeviceCodec → authenticated IDS → Watch sound request → correlated response`.
- **Watch → Phone:** native request → `FindMyPhoneIpcCodec` → `OperationalPhoneFinder` → main-thread Android sound/flash effects → durable duplicate claim → correlated result through root/IDS. `stopPhonePing` controls the local effect. Permission receipt `OPENED` does not establish camera/flash availability.

---

## Wi-Fi

After activation/language/Normal and correlated `PrepareInitialSync` response, a separate root worker reads the current supported WPA2/CCMP network. A V2 ADD archive travels on `alloy.wifi.networksync` in the same setup session. The worker binds pair/generation, limits retries, and clears late results on stop/link reset.

Operational `READY` has its own automatic send; `syncWifi` remains a manual retry for the current network. Archive ACK establishes delivery, while actual Watch network join requires separate evidence. Credentials are excluded from public Flutter snapshots.

---

## Health & Sleep

```text
Watch encrypted Health message
  → live IDS Class-C lane
  → forwardEncryptedHealthData()
  → app encrypted inbox / replay (or LinuxHealthController inside JVM)
  → OperationalHealthController / LinuxHealthController
  → peer identity + registry binding + native decode (Restore → Changes with per-entity anchors)
  → HealthSampleDeduplicator + HealthDashboardProjector + HealthSleepAggregator
  → durable Health session / anchor / 90-day pair-scoped cache
  → typed Health dashboard snapshot → Companion UI
```

Phase 2 Health codecs decode Quantity, Category, Workout (field 5), Activity Cache (field 7), GPS LocationSeries routes (field 10), 512 Hz ECG waveforms (field 22), Sleep timeline derivation ([Watch7,13 sleep measurements](WATCH713_23S620_SLEEP_STAGE_DERIVATION.md)), and Deleted tombstones. Outbound encrypted Health sync requests are framed by `HealthOutboundIpcCodec` (which binds requests to the active pair/epoch and rejects unverified profiles). On desktop (Linux and Windows via shared `DesktopProtocolHost`; live-verified on Linux), [LinuxHealthController](../linux-watch-host/src/dev/applewatchandroid/bridge/LinuxHealthController.java) drives read-only `Restore → Changes` pulls (on connect, periodic 5 min, and `PULL_HEALTH`), polls Watch battery via `REQUEST_DEVICE_ABOUT`, and writes an owner-private `health-latest.json` snapshot backed by a SHA-256-verified 90-day cache.

`HealthSyncStateStore` enforces exact verified firmware profiles (`23S303` / `23S620`); unknown firmware does not automatically inherit the Health sync contract. See [Health defaults evidence](live-20261005-sync/HEALTH-375-DEFAULTS-MIRROR-EVIDENCE.md) and [feature coverage plan](WATCH_FEATURE_COVERAGE_PLAN.md).

### Android Activity Rings home-screen widget

The Android Companion registers a resizable 4×2 `AppWidgetProvider` ([ActivityRingsWidgetProvider](../apple-watch-companion/android/app/src/main/kotlin/dev/applewatchandroid/companion/apple_watch_companion/ActivityRingsWidgetProvider.kt)) for Move, Exercise, and Stand rings across 2D `COMPACT` / `MEDIUM` / `STANDARD` size buckets. It renders uninterrupted concentric tracks with a Canvas bitmap and native text metrics; completed rings keep their full loop and continue into a brighter second-lap arc with a clockwise forward-tangent clipped drop shadow.

```text
Health dashboard update → WatchProvider → ActivityWidgetService (MethodChannel)
  → ActivityRingsWidgetAdapter (background task queue)
  → ActivityRingsWidgetStore (app-private totals only)
  → ActivityRingsWidgetExecutor → RemoteViews + Canvas ring bitmap

launcher update (≥ 30 min) → ActivityRingsWidgetProvider
  → ActivityRingsBridgeRefresher (signature-checked one-shot GET_STATE, 3.5 s timeout, 2 s cooldown)
  → ActivityRingsWidgetStore → ActivityRingsWidgetExecutor → refresh widgets
```

The persisted snapshot stores only `dateIso`, active energy/goal, exercise minutes/goal, stand hours/goal, `ringsPaused`, and `generatedAtMs`, validated fail-closed by [ActivityRingsSnapshot.kt](../apple-watch-companion/android/app/src/main/kotlin/dev/applewatchandroid/companion/apple_watch_companion/ActivityRingsSnapshot.kt) without pairing IDs, sample UUIDs, or health history. Background refreshes use a dedicated one-shot `GET_STATE` (`what = 2`) read rather than subscribing to Bridge so they never consume `CompanionBridgeService`'s 4-client subscription limit, and never trigger a Watch sync. The snapshot clears on unpair, paired-watch switch, or removal of the last widget. No new Android permissions are added.

Tapping the widget sends an allowlisted one-shot `health` tab launch request through [AppNavigationAdapter.kt](../apple-watch-companion/android/app/src/main/kotlin/dev/applewatchandroid/companion/apple_watch_companion/AppNavigationAdapter.kt) and [app_launch_navigation.dart](../apple-watch-companion/lib/services/app_launch_navigation.dart) (rejecting `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`). Cold starts wait for known feature capabilities before selecting Health; warm taps switch to Health or pop nested Health routes back to root.

---

## Watch Software Updates (OTA)

Open **My Watch → General → Software Update** with an active, authenticated pair on Android, Linux, or Windows (`SoftwareUpdateCodec` / `SoftwareUpdateSession`). Supports native catalog query (`querySoftwareUpdate`), scan (`checkSoftwareUpdate`), descriptor inspection, terms agreement display & acceptance (`acceptSoftwareUpdateTerms` / `UPDATE_TERMS:<build>` on desktop Rust FFI), download/prepare, and manual install confirmation. Agreements, passcodes, and Apple signature checks remain Watch-owned; completion is confirmed only after the post-reboot authenticated IDS Hello reports the target build. Physical end-to-end OTA install acceptance remains pending. See [Getting Started — Watch software updates](GETTING_STARTED.md#watch-software-updates-android--linux--windows).

---

## Companion Internet Relay (Shoes proxy)

[WatchInternetRelaySession](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/WatchInternetRelaySession.java) and [ShoesProxyCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ShoesProxyCodec.java) implement Apple's userspace Companion Network Relay ("Shoes") TCP proxy over the authenticated Class-C and Class-D IPv6/ESP tunnel (signaled via IKE `ProxyNotify 0xC60D` on TCP port `62742`). Because Watch TCP flows terminate directly on `Ipv6TcpStream` and dial standard outbound Java sockets, Watch internet access works identically on Android, Linux, and Windows without requiring an OS TUN interface. Only envelope metadata (service, host, port, byte counts) is logged; relayed payload bytes are never logged.

---

## Modern StateReplicator and QUIC

This research path implements modern native snapshot exchange. It does not replace the verified `clockface.sync` delta transaction.

```mermaid
flowchart LR
    Discovery[Authenticated NetworkRelay discovery] --> Pin[Endpoint + public-key pins]
    Pin --> QUIC[watch-replicator-quic / pinned TLS 1.3]
    QUIC --> Tunnel[Bounded datagrams through existing relay tunnel]
    QUIC --> Stream[ReplicatorStreamReader / NetworkHeader]
    Stream --> OPACK[OPACK envelope / encodedBody]
    OPACK --> Session[ReplicatorReadSession: StateReplicator handshake]
    Session --> Zones[library_snapshots / gallery_snapshots]
    Zones -. unfinished .-> Files[Persist complete files / correlated ACK / publish snapshot]
```

The QUIC engine opens no OS socket. Its caller supplies datagrams/time and consumes outbound datagrams/stream events. TLS identity uses public-key pins from authenticated discovery and proof of key possession, rather than Web PKI for an arbitrary hostname.

Constants: ALPN **`application-service`**, maximum datagram **1200 bytes**, maximum batch **4**. `ReplicatorReadSession` uses envelope protocol **8**, zone protocol **6**, message type **`StateReplicator`**, client **`com.apple.nanotimekit.replicator.library`**.

Handshake and authenticated DATA do not establish complete snapshot records. Current non-DATA file persistence/ACK is unimplemented; snapshot delivery remains unconfirmed. Sources: [Rust engine](../crates/watch-replicator-quic/src/lib.rs), [ReplicatorReadSession](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/ReplicatorReadSession.java), [Replicator 39 report](WATCH_FACES_REPLICATOR_39.md).

---

## AirTraffic media sync

Live measurements on `Watch6,1 / watchOS 26.6.1 (23U95)` documented the dedicated Class-C raw TCP `com.apple.private.alloy.airtraffic` media-sync stream handshake (port `61314`, where the Watch waits silently after accept until the host sends the first `ATMessage` Ping). [AirTrafficSessionController](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/AirTrafficSessionController.java) and [AirTrafficWireCodec](../apple-watch-bridge/core/src/main/java/dev/applewatchandroid/bridge/AirTrafficWireCodec.java) in `core` handle host Ping and framing behind opt-in `IdsEncryptedChannelPolicy` (`-Dwatch.airtraffic.enabled=true`); full media transfer remains research/work-in-progress. See [Watch6,1 AirTraffic media-sync measurements](WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md).
