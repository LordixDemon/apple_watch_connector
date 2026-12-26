# Watch Apps Infrastructure — Live Hardware Acceptance Runbook (`G18`)

← [Back to README](../README.md) · [Docs Index](README.md) · [Feature Registry](WATCH_FEATURE_REGISTRY.md) · [WatchConnectivity SDK](WATCH_CONNECTIVITY_SDK.md)

This runbook specifies the offline verification gates and live Apple Watch hardware acceptance criteria required to graduate **Phase M1–M6 (`G18.catalog`, `G18.storage`, `G18.install`, `G18.update`, `G18.remove`, `G18.connectivity`)** from **`I` (Implemented, offline-verified)** to **`H` (Hardware-verified)** in [WATCH_FEATURE_REGISTRY.md](WATCH_FEATURE_REGISTRY.md).

---

## 1. Scope & OS Compatibility Matrix

| Registry ID | Phase | Primary Wire Services | Current Status | Hardware Graduation Target |
| --- | --- | --- | :---: | --- |
| `G18.catalog` | M1 + M6 | `appsyncconduit.v2` (Class C) / `appsyncconduit` (Class D, watchOS 6–7) | `I` | Live Reunion Sync (`T=1/2`), `fetchAppInfo` (`T=23/24`), available system apps (`T=30/31`), `IXAppRemovability` (`T=34/35`, `T=33`) |
| `G18.storage` | M2 | `systemsettings` (Class D, NSS `type=1..4`) | `I` | Live `NSSUsage` readback + cache purge (`type=3/4`) + automatic post-purge refresh |
| `G18.install` | M4 + M6 | `appconduit.v2` / `appconduit` (`RAW_STREAM` port `61314`, Class D default / C&D admitted) + `appsyncconduit(.v2)` (`T=6..13`, `T=21`) | `I` | Live two-stage `ACXSocket` (`P=true` → `P=false`) signed `.ipa` install, provisioning profile install/list/remove, and built-in system app reinstall (`T=21`) |
| `G18.update` | M3 + M4 | `appconduit(.v2)` + `preferencessync` (`com.apple.appstored`, `com.apple.Carousel`) | `I` | Live `.ipa` version upgrade preserving app data & pairing, plus Carousel/App Store preference writes confirmed by readback |
| `G18.remove` | M1 + M6 | `appsyncconduit(.v2)` (`T=3/5`, `T=34/35`) | `I` | Live removal of confirmed removable Watch app (`REMOVABILITY_POSSIBLE_AND_ALLOWED = 1`) verified absent in next catalog readback |
| `G18.connectivity` | M5 | `watchconnectivity` (Class C + `subService` + `0x16`), `watchconnectivity.classd` (Class D) | `I` | Live bidirectional `sendMessage`, `updateApplicationContext`, `transferUserInfo`, and `transferFile` (`0x16`) with a signed WatchKit demo app |
| `G18.store` | Out of M1–M6 | Apple App Store account/download stack | `R` | Remains `R` (not part of M1–M6; requires authorized Apple Account / Store service research) |

### Strategy & watchOS Version Boundaries

The two wire-protocol thresholds below are verified directly against `iOS 26.2 (23C54)` `appconduitd`:

| Strategy / OS Range | `appsyncconduit` Topic & Class | `appconduit` Raw Stream | Removability (`T=34/35`, `T=33`) | Status / Behavior |
| --- | --- | --- | --- | --- |
| **Strategy 4** (`watchOS 11+` / `26.x–27.x`) | `com.apple.private.alloy.appsyncconduit.v2` (Class C) | `com.apple.private.alloy.appconduit.v2` (Class D default; C & D admitted) | Supported (`>= 10.3`) | Full M1–M5 |
| **Strategy 3** (`watchOS 10.3–10.6`) | `com.apple.private.alloy.appsyncconduit.v2` (Class C) | `com.apple.private.alloy.appconduit.v2` (Class D default; C & D admitted) | Supported (`>= 10.3`) | Full M1–M5 (once Hello reports `>= 10.3` or peer delivers `T=35`/`T=33`) |
| **Strategy 3** (`watchOS 8.0–10.2`) | `com.apple.private.alloy.appsyncconduit.v2` (Class C) | `com.apple.private.alloy.appconduit.v2` (Class D default; C & D admitted) | **Disabled (fail-closed)** | Zero `T=34` emitted; `RU`/`RS` omitted from `T=1`; `canUninstall = false`; uninstall rejected cleanly |
| **Strategy 3** (`watchOS 6.0–7.x`, `IOS_LEGACY_S3_PRE_8`) | `com.apple.private.alloy.appsyncconduit` (**Class D**) | `com.apple.private.alloy.appconduit` (Class D default; C & D admitted) | **Disabled (fail-closed)** | V1 Class-D catalog, profiles, Weather counterpart catalog, and V1 raw-stream install; zero `T=34`; `canUninstall = false` |
| **Strategy 1–2** (`watchOS 1–5`, `IDS_BT_LINK`, `NanoAppRegistry`) | N/A | N/A | N/A | **Explicitly out of scope** — `OperationalWatchService` disables modern services when `idsLinkKind == IDS_BT_LINK` (see [EXPERIMENTAL_LEGACY_PAIRING.md](EXPERIMENTAL_LEGACY_PAIRING.md)) |

> **Fail-closed safety on unknown OS versions:** If a peer does not answer `T=34` within `120s` while `!removabilityObserved`, `AppConduitCatalogSession` expires the pending RPC and latches `removabilityTimedOut = true` to prevent retry loops, keeping `canUninstall = false` until a valid `T=35` or `T=33` arrives.

---

## 2. Offline Automated Verification Gates (Required Before Hardware Testing)

Run all offline test suites from repository root and confirm 100% pass with zero skipped security/API-33 assertions:

```bash
# 1. Java Bridge (:core, :protocol-runtime incl. AndroidPathApiCompatibilityTest & M1-M6 coexistence, :app unit tests, desktop runtime)
cd apple-watch-bridge && ./gradlew :core:test :protocol-runtime:test :app:testDebugUnitTest :core:desktopRuntime --no-daemon && cd ..

# 2. Linux protocol host bundle & checks
python3 -B tools/build_linux_protocol.py --test

# 3. Python tooling & documentation registry/link integrity tests
python3 -B -m unittest discover -s tools/tests

# 4. Rust desktop/FFI workspace tests (when touching desktop crates)
cargo test --workspace

# 5. Flutter Companion tests (when touching Companion UI/services)
cd apple-watch-companion && flutter test && cd ..
```

---

## 3. Live Hardware Acceptance Procedures (`I` → `H`)

Every hardware acceptance run MUST preserve the existing activated Watch pairing, keep raw secrets/UDIDs/Apple DSIDs/plugin tokens/user payloads redacted from logs, and capture redacted diagnostic logs + before/after readback evidence under `docs/live-<date>-apps/` before changing any row from `I` to `H`.

### 3.1 `G18.catalog` — Installed Apps & Built-in System Apps Catalog
1. Connect an operational paired Watch (primary target: `watchOS 26.x`, plus Strategy 3 `watchOS 10.3.1` / `watchOS 6–10.2` if available).
2. Trigger **Watch Apps → Refresh** (`REQUEST_WATCH_APPS`).
3. Verify wire & IPC progression:
   - `T=1` → `T=2` → automatic `T=23/24` hydration batches → `T=30/31` available built-in system apps → (`>= 10.3`) `T=34/35` removability map.
   - `BRIDGE_APPS_V1:` snapshot reaches `complete = true` (`reunionComplete`, `appInfoComplete`, `availableSystemAppsObserved`, and `removabilityObserved` on `>= 10.3`).
   - Compare displayed installed apps, display names, versions, and bundle IDs against Watch **Settings → General → Storage** / home screen.
   - Verify no user app display names appear in bridge logs (`app names logged=false`).
4. **Pass criteria for `H`:** Live Watch app list and built-in uninstalled apps match the physical Watch with `APP_RESPONSE_RECEIVED` and clean reconnect stability.

### 3.2 `G18.storage` — App Storage & Cache Purge
1. Trigger **Watch Storage → Refresh** (`REQUEST_WATCH_STORAGE`).
2. Confirm `NSSUsageReqMsg` (`type=1`) → `NSSUsageRespMsg` (`type=2`) populates `BRIDGE_STORAGE_V1:` with non-zero capacity, used, available, categories, and per-app sizes matching Watch **Settings → General → Storage**.
3. Select a purgeable app cache and invoke `purgeWatchStorageCache(bundleId)` (`type=3`).
4. Confirm `NSSUsagePurgeBundleRespMsg` (`type=4`) returns without error, request reaches `APP_RESPONSE_RECEIVED`, and the automatic follow-up `type=1` refresh updates reported storage figures.
5. **Pass criteria for `H`:** Live capacity/per-app sizes match Watch UI, and cache purge completes with correlated readback without errors or session disconnect.

### 3.3 `G18.remove` — Fail-Closed App Removal
1. Prerequisite: `G18.catalog` has `removabilityObserved = true` on `watchOS >= 10.3`.
2. Confirm non-removable system apps (`REMOVABILITY_NOT_POSSIBLE = 3` or `REMOVABILITY_POSSIBLE_BUT_DISALLOWED = 2`) are blocked (`canUninstall = false`) in both UI and Bridge.
3. Choose a removable built-in or user test Watch app (`canUninstall = true`) and invoke `uninstallWatchApp(bundleId)`.
4. Verify urgent `T=3` (`{T: 3, BL: [bundleId]}`, no `UI` key) → Watch `T=5` success → app disappears from the physical Watch launcher and from a subsequent `REQUEST_WATCH_APPS` readback.
5. **Pass criteria for `H`:** Physical Watch confirms removal, `G18.catalog` readback reflects absence, and re-attempting uninstall fails closed (`FAILED`, zero `T=3`).

### 3.4 `G18.install` & `G18.update` — Provisioning Profiles, `.ipa` Sideloading, System Reinstall & Preferences
1. **Built-in system app reinstall (`T=21`):** On a removed built-in app (from 3.3), invoke `installSystemWatchApp(bundleId)`. Verify `T=21` → `T=22` → Watch installs the app and emits `T=4` / catalog refresh shows it installed and launchable.
2. **Provisioning profiles (`T=6..13`):**
   - Trigger `refreshWatchProfiles` (`T=8/9`) and verify `BRIDGE_PROFILES_V1:` lists active profiles (UUID/team/expiry redacted from logs).
   - Install a valid development `.mobileprovision` containing the Watch's UDID (`T=6/7`), confirm it appears in `T=8/9`, and verify `removeWatchProfile(uuid)` (`T=12/13`) removes it.
3. **Two-stage `.ipa` install (`G18.install`):**
   - Stage a WatchKit `.ipa` signed for the connected Watch's UDID (e.g., built from [../examples/watchkit-android-bridge-demo/README.md](../examples/watchkit-android-bridge-demo/README.md)).
   - Verify pre-flight UDID inspection reports `MATCHED` (and raw UDID never appears in diagnostic logs).
   - Verify `appconduit.v2` (or `appconduit` on watchOS 6–7) `RAW_STREAM` opens cleanly, Stage 1 placeholder (`P=true`) + Streamable ZIP completes (`T=6`), Stage 2 full app (`P=false`) + embedded profile `PD` completes (`T=6`), state reaches `COMPLETED`, staged `.ipa` is deleted, and the app launches on the physical Watch.
4. **App update (`G18.update`):**
   - Bump `CFBundleShortVersionString` / `CFBundleVersion` in the same WatchKit `.ipa`, re-sign, and install over the existing app.
   - Verify Watch installs the updated version, preserves the existing pairing and app container, and `G18.catalog` readback shows the updated version string.
   - Toggle a Watch App Store / Carousel layout preference (`updateWatchAppPreferences`) — verify `APP_ACK_RECEIVED`, raw `ActiveDSID` never appears in stdout/logs, and physical Watch reflects the change.
5. **Pass criteria for `H`:** Signed `.ipa` installs, updates, and launches on the physical Watch; staged files are wiped; pairing and concurrent IDS services remain healthy.

### 3.5 `G18.connectivity` — WatchConnectivity (`wcd`) & Isolated Plugin SDK
1. Install the demo WatchKit app from [../examples/watchkit-android-bridge-demo/README.md](../examples/watchkit-android-bridge-demo/README.md) (bundle ID outside `com.apple.*`) via 3.4.
2. Pair the Android client (`WatchConnectivityPluginService`) or Desktop client (`wc.sock` / Windows Named Pipe; see [WATCH_CONNECTIVITY_SDK.md](WATCH_CONNECTIVITY_SDK.md)):
   - Verify unapproved client receives `PENDING_APPROVAL` and unapproved inbound Watch messages return `7018 CompanionAppNotInstalled`.
   - Approve the binding in Companion (Android `COMPANION_IPC` / Desktop FFI) and verify allowlist sync (`WC_SET_ALLOWLIST:`) updates `WCDProtoDaemonClientsInformation` (`type=5`) and `WCDProtoInstalledAppsChanged` (`type=17`).
3. Exercise all 4 data channels bidirectionally with the Watch app running:
   - `sendMessage` / `sendMessageData` + reply (`type=1` / `type=2`, `PizBuf/LZ4` including `$wcType` `data`/`date` sentinels).
   - `updateApplicationContext` (`type=3`, coalesced latest).
   - `transferUserInfo` (`0x16` metadata `{"t": 2}`) and `transferCurrentComplicationUserInfo` (`type=9`).
   - `transferFile` (`0x16` metadata `{"t": 1}`, multi-chunk `> 4000 B` file) in both directions — verify exact SHA-256 byte match on Watch and Android/Desktop, and verify Android root HAL `chown`/`chmod 0600` + `restorecon` allows the third-party app to open the read-only `ParcelFileDescriptor`.
4. Verify revocation (`revokeWatchConnectivityPlugin`) immediately disconnects the active client, removes the Watch bundle ID from `WC_SET_ALLOWLIST:`, and blocks subsequent transfers.
5. **Pass criteria for `H`:** All 4 WatchConnectivity channels deliver verified payloads bidirectionally on live hardware while `G18.catalog`, notifications, and Health stay unaffected.

### 3.6 Legacy Strategy 3 Verification (`watchOS 6–10`)
- **`watchOS 10.3–10.6` (e.g., Watch5,11 `21S651`):** Confirm V2 `appsyncconduit.v2` (Class C) + `appconduit.v2`, `T=34/35` removability succeeds after Control Hello reports `10.3.1`, and `G18.catalog` + `G18.remove` work cleanly.
- **`watchOS 8.0–10.2`:** Confirm V2 `appsyncconduit.v2` (Class C), zero `T=34` emitted, `T=1` omits `RU`/`RS`, `canUninstall = false` fail-closed, and catalog/profiles/installer still operate cleanly.
- **`watchOS 6.0–7.x`:** Confirm V1 `appsyncconduit` (Class D) and V1 `appconduit` (`RAW_STREAM`), zero `T=34`, `canUninstall = false` fail-closed, and catalog/profiles/installer operate cleanly over Class D.

---

## 4. Related References

- [Protocol Stack & IDS Routes](PROTOCOL_STACK.md)
- [Architecture & Companion → Bridge IPC API](ARCHITECTURE_AND_API.md)
- [WatchConnectivity (`wcd`) & Hardened Plugin SDK](WATCH_CONNECTIVITY_SDK.md)
- [WatchKit + Android/Desktop Bridge Demo](../examples/watchkit-android-bridge-demo/README.md)
- [Experimental Legacy Pairing](EXPERIMENTAL_LEGACY_PAIRING.md)
