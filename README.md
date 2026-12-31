<p align="center">
  <img src="docs/assets/watch-companion-header.svg" alt="Apple Watch Companion — phone and desktop; Android, macOS, Linux and Windows" width="100%">
</p>

<h1 align="center">Apple Watch Companion</h1>

<p align="center">
  <strong>Android · Linux · Windows · macOS</strong><br>
  Connect Apple Watch without an iPhone using native Bluetooth / IDS protocols and a shared Flutter Companion.<br>
  BLE · uIKE · IPsec · IDS · Watch Faces · Watch Apps · Apple Account · Wallet · Flutter · Java · Rust
</p>

<p align="center">
  <a href="README.md"><img src="docs/assets/language-en.svg" alt="English" width="136" height="42"></a>
  &nbsp;
  <a href="README.ru.md"><img src="docs/assets/language-ru.svg" alt="Русский" width="136" height="42"></a>
  &nbsp;
  <a href="README.ko.md"><img src="docs/assets/language-ko.svg" alt="한국어" width="136" height="42"></a>
  &nbsp;
  <a href="https://www.youtube.com/watch?v=5zvBRTuSM30"><img src="docs/assets/video.svg" alt="Watch Android demo" width="224" height="42"></a>
  &nbsp;
  <a href="docs/DONATIONS.md"><img src="docs/assets/support.svg" alt="Support the developer" width="224" height="42"></a>
</p>

<p align="center">
  <a href="#whats-new">What's New</a> ·
  <a href="#status--roadmap">Status &amp; Checklist</a> ·
  <a href="#tested-hardware--os-matrix">Tested Hardware</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#documentation">Documentation</a>
</p>

---

> [!IMPORTANT]
> ### Massive Update on `main` — Apple Account, Wallet `.pkpass`, Full Watch Apps Stack & iOS 26 Companion!
>
> **Apple Watch Companion** is no longer just a low-level Bluetooth/IDS protocol harness — **`main` now ships a complete, daily-drivable Companion app** alongside the native bridge for **Android, Linux, and Windows** (plus a BLE discovery build on **macOS**):
>
> - **NEW on `main` — Apple Account, Wallet `.pkpass` & Autonomous Apple Pay / App Store Readiness (Phases A1–A5):** Sign into your Apple Account directly on Android & Desktop (`GSA SRP-6a + HSA2 2FA` Trusted Device/SMS, encrypted Keystore/Desktop vault) using the **Watch's own Apple Silicon hardware Anisette** (`com.apple.private.alloy.anisette`, plus optional Companion Anisette URL fallback), deliver `iTunesStore` (Media & Purchases) and `AppleAccount` (iCloud) over `com.apple.private.alloy.accountssync`, sync `.pkpass` passes directly into Watch Wallet (`NPKPassSyncService`, up to 8 MiB), and check autonomous on-Watch Apple Pay & App Store readiness (Watch Passcode, Shoes Internet Relay, Apple endpoint reachability).
> - **NEW on `main` — Complete Watch Apps Infrastructure (Phases M1–M6):** Installed Watch apps catalog (`AppSyncConduit` V1 & V2), user app uninstall & Apple system app reinstall, per-app Watch Storage breakdown & safe cache purge, App Store settings, per-app preferences & Home Screen layout (Grid/List), signed WatchKit `.ipa` installer & `.mobileprovision` profiles, and `WatchConnectivity` (`wcd`) bridge.
> - **iOS 26 Liquid Glass Redesign & Watch Face Studio:** Watch.app-grade UI across *My Watch*, *Face Gallery*, *Health*, and *Discover* (4 languages: `en`, `ru`, `zh`, `ko`), **watchOS 26.2** native watch-face catalog with cached *My Faces*, complication artwork, multi-isolate preview decoding, **Watch Face Studio** (custom photo/video faces), and **Windows Desktop Watch Face management**.
> - **Health Bento Dashboard & Live Heart Rate:** Heart Rate (with Watch PPG sensor wakeup), Activity, Sleep, Vitals, ECG, wrapped Keystore data keys, Android Health Connect export, and **Legacy Strategy 3 (`watchOS 6–11`) Health Sync** (verified on Series 6 / watchOS 11).
> - **Full Native Connectivity Stack:** Camera & 6-digit PIN pairing, Albert activation, encrypted operational reconnect (watchOS 6–11 Strategy 3 & watchOS 9–27 Strategy 4), notifications, Wi-Fi provisioning (incl. WPA3/hidden), Find Watch/Phone, Watch reboot/sysdiagnose, rootless alarms, Shoes Internet Relay (with optional per-host SOCKS5 upstream), No-Root USB-OTG, rootless Pixel Shared HCI ([pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt)), and Windows WinUSB (**RTL8821C**, **RTL8852B**, **RTL8852CE**).
> - **3,479 Automated Tests Passing on `main`** (`2,470` Java Bridge · `30` Android Kotlin · `186` Desktop Rust · `784` Flutter · `9` Linux Desktop Protocol) · **Latest Prebuilt Release ([v1.0.88-bridge-0.2.431](https://github.com/LordixDemon/apple_watch_connector/releases/tag/v1.0.88-bridge-0.2.431)):** [Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (No-Root / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) *(build from `main` for Watch Apps M1–M6, Apple Account/Wallet A1–A5, and watchOS 6–11 S3 fixes)*.

**Apple Watch Companion** reconstructs the native Apple Watch pairing, activation, encrypted reconnection, preference synchronization, Health monitoring, and watch-face management stack on **Android, Linux, and Windows** (with a BLE discovery build on **macOS**).

- **Android (Prebuilt Release — Matching-Key Companion + Bridge):** [Download Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP (Root)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (No-Root USB-OTG / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) · [Installation guide](docs/GETTING_STARTED.md#android-installation-and-first-run)
- **Android (No-Root / Keep Built-in Bluetooth via USB-OTG):** [USB-OTG Bluetooth adapter guide](docs/NO_ROOT_USB.md) *(use this if you do not have root or need earbuds/car kits on built-in Bluetooth; see [HCI exclusivity notes](docs/ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md))*
- **Android (Google Pixel — No-Root Built-in Bluetooth + Wireless CarPlay):** [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt) *(rootless AOSP / GrapheneOS 17 QPR2 patchset with `HciBackendMux` + iAP2 RFCOMM SCN 19 for Pixel 6a `bluejay` & Pixel 9a `tegu` — runs Apple Watch Companion, Wireless CarPlay, and all stock Android Bluetooth profiles simultaneously on the single built-in BT controller with no root and no USB dongle)*
- **Linux / Windows / macOS:** [Clean-machine setup & build guide](docs/GETTING_STARTED.md#start-from-a-clean-machine)

> **Release status:** Active hardware-verified release candidate. Source versions: Bridge **0.2.431 (code 631)** · Companion **1.0.88+89** · Rust workspace **0.1.1**. See the [platform support matrix and tested versions](docs/BUILD_AND_RELEASE.md#candidate-versions-and-support) and [Changelog](CHANGELOG.md).

---

## What's New

Recent milestones (November–December 2026):

- **Apple Account, Apple Wallet `.pkpass` & Autonomous Apple Pay / App Store Readiness (Phases A1–A5):** End-to-end Apple Account stack across Android, Linux, Windows, and Flutter — reads Watch `AKDevice` + `NSSAccountsInfo` and fetches fresh hardware `AKAnisetteData` directly from the Watch's Apple Silicon over `com.apple.private.alloy.anisette` (with optional Companion Anisette URL fallback), signs in via RFC 5054 GSA SRP-6a + HSA2 2FA (Trusted Device & SMS) with encrypted Android Keystore AES-GCM / Desktop private vault, pushes `iTunesStore` and `AppleAccount` via `com.apple.private.alloy.accountssync`, syncs `.pkpass` passes directly to Watch Wallet via `com.apple.private.alloy.passbook.general` (`NPKPassSyncService`, 1 MiB segmentation up to 8 MiB), and provides autonomous on-Watch Apple Pay & App Store readiness diagnostics (Passcode Type `109` + `continuity.auth`, Shoes Internet Relay telemetry, non-intrusive endpoint reachability checks).
- **Full Watch Apps Infrastructure (Phases M1–M6):** Complete Watch app lifecycle over `AppSyncConduit` (V1 & V2), `NSSUsage`, `PairedSync`, `AppConduit`, and `WatchConnectivity` (`wcd`) — installed app catalog, user app uninstall, Apple system app reinstall, per-app storage breakdown & safe cache purge, App Store settings, per-app preferences & Home Screen Grid/List layout, signed WatchKit `.ipa` installer + `.mobileprovision` profile management, and companion ↔ Watch app messaging/file transfers.
- **Legacy Strategy 3 (`watchOS 6–11`) & Health Sync Hardening:** Expanded Legacy S3 support across `watchOS 6–11` (including `watchOS 7.6.2` Terminus v13 + `ChaCha20-Poly1305-IIV`, 73-byte Ed25519 AUTH, IKE AEAD/Class-A/LinkDirector/DELETE/IPv6 fixes, and S4→S3 discovery hijack prevention); fixed **Health Sync & Measure Heart Rate on Legacy S3** (verified on Series 6 / watchOS 11 by learning and persisting the Watch's authenticated command-12 IDS UUID).
- **Windows Desktop Watch Faces, RTL8852CE & Cross-Platform Quick Actions:** Exposed native Watch Face management and complications in the Windows desktop companion; added WinUSB OEM firmware support for **Realtek RTL8852CE (`0bda:5852`)** alongside **RTL8821C (`0bda:b00e`)** and **RTL8852B (`0bda:4853`)**; added cross-platform OTA terms, Ping Watch, Watch reboot/sysdiagnose, rootless alarms CRUD, Wi-Fi WPA3/hidden UI, wrapped Health Keystore data keys, and optional per-host SOCKS5 upstream for the Shoes Internet Relay (`-Dwatch.relay.socksProxy` / `-Dwatch.relay.proxyHosts`).
- **Connection Reliability & New Community-Verified Hardware:** Added bounded `IdsDeviceInfoExchange` retries & HCI disconnect reason logging (vivo X80 / watchOS 27), automatic 1M PHY / 27B DLE fallback & retry on `LE PHY UPDATE COMPLETE status=0x3E` (Intel AX210 + Ultra 1), and verified **Series 11 46mm (`Watch7,18`, `23U67`)** on OPPO Find X8 Ultra (Android 17 KernelSU) and **SE 2nd Gen (`MXFR3LL/A`)** on Samsung Galaxy S24 Ultra (rootless USB-OTG RTL8761B).
- **Companion App Major Update (iOS 26 Liquid Glass, Watch Face Studio & Live Health):** Liquid Glass UI across all 4 tabs and 4 languages (`en`, `ru`, `zh`, `ko`), cached *My Faces*, sharded watchOS 26.2 previews + complication artwork (`NativePreviewWorkerPool`), **Watch Face Studio**, **Health Bento dashboard** with 3s Live Heart Rate & PPG wakeup, and **3,479 automated tests** across all 6 toolchains.
- **License Added:** Licensed under **PolyForm Noncommercial License 1.0.0** ([LICENSE](LICENSE)) — free for personal, educational, research, and hobby non-commercial use.

---

## Status & Roadmap

### Transport, Pairing & Platforms

- [x] **Modern Strategy 4 protocol stack (watchOS 9–27):** BLE/FE25 → BT_CL → uIKE → SMP → IPsec/ESP → NetworkRelay → NWSC → IDS
- [x] **Fresh pairing & activation:** 6-digit PIN pairing (Android, Linux, Windows), optical camera pairing (Android), Albert activation & `confirmSetup`
- [x] **Encrypted operational reconnect:** Saved-pair reconnect including watchOS 27 `BT_CL POST_CAP_RETRANSMIT`
- [x] **Android Root Bridge:** Magisk & KernelSU module, AIDL + HIDL Bluetooth HAL, BT 5 Extended LE fallback
- [x] **Android No-Root USB-OTG mode:** External USB Bluetooth adapter transport keeping built-in phone Bluetooth free
- [x] **Google Pixel No-Root Shared HCI Mux + Wireless CarPlay:** Rootless AOSP / GrapheneOS 17 QPR2 coexistence patchset ([pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt)) sharing the built-in Bluetooth controller across Apple Watch, Wireless CarPlay (iAP2), and all stock Android Bluetooth profiles
- [x] **Linux desktop & headless daemon:** Native HCI USER broker, persistent adapter selection, and standalone CLI `watch-linux-daemon`
- [x] **Windows desktop (WinUSB):** Standard USB Bluetooth controllers (`Class_E0/01/01`), automatic OEM RAM firmware restore for Realtek RTL8821C (`0bda:b00e`), RTL8852B (`0bda:4853`) & RTL8852CE (`0bda:5852`), UAC controller lease & DPAPI key storage
- [x] **Legacy Strategy 3 (watchOS 6–11):** Pairing, activation, encrypted reconnect (`watchOS 7.6.2` Terminus v13 through `watchOS 11`), OTA terms/download, and **Health Sync + Measure Heart Rate** verified on `Watch5,11` (watchOS 10.3.1) and Series 6 (watchOS 11)
- [ ] **Experimental Legacy Strategy 1 & 2 (watchOS 1–5):** `IDSBTLink` activation & setup completion *(in progress — Series 3 community run reached `ActivationSucceeded` + `PrepareInitialSyncResponse` on watchOS 5.3 / Windows 10 WinUSB, with PairedSync Class-D fix now in `main`)*
- [ ] **macOS full pairing & IDS transport:** *(currently BLE discovery & link inspection only; stock CoreBluetooth restricts raw HCI/L2CAP bootstrap)*
- [ ] **Unpatched stock non-root Android built-in Bluetooth:** *(blocked by stock Android framework Bluetooth API / HCI exclusivity without root, USB-OTG, or an AOSP/GrapheneOS build with [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt))*

### Watch Features & Services

- [x] **Apple Account & Watch Sign-In (Android, Linux & Windows — new on `main`):** Watch `AKDevice` + `NSSAccountsInfo`, Watch Apple Silicon hardware Anisette (`com.apple.private.alloy.anisette` + optional Companion Anisette URL fallback), GSA SRP-6a + HSA2 2FA (Trusted Device & SMS), encrypted Keystore/Desktop vault, and `com.apple.private.alloy.accountssync` delivery (`iTunesStore` + `AppleAccount`) *(real-device server acceptance feedback welcome)*
- [x] **Apple Wallet `.pkpass` Sync & Autonomous Apple Pay / App Store Readiness (Android, Linux & Windows — new on `main`):** Sync `.pkpass` passes to Watch Wallet (`NPKPassSyncService`, up to 8 MiB segmented), Watch Passcode readiness (`passbook.provisioning` Type `109` + `continuity.auth`), Internet Relay telemetry, and Apple Pay / APNs / App Store endpoint reachability checks
- [x] **Watch Apps Infrastructure (Android, Linux & Windows — new on `main`):** Installed app catalog (`AppSyncConduit` V1 & V2), user app uninstall, Apple system app reinstall, Watch Storage per-app breakdown & safe cache purge, App Store settings, per-app preferences & Home Screen layout (Grid/List), signed WatchKit `.ipa` installer & `.mobileprovision` profiles, and `WatchConnectivity` (`wcd`) bridge
- [x] **Device telemetry, settings & quick actions:** Battery, About info, wrist/crown/24h settings, Watch Weather Cities sync (stateful Coherence CRDT v5 + 100% offline GeoNames catalog across Android, Linux & Windows), Watch reboot, sysdiagnose inventory/collection, rootless alarms CRUD, and Find Watch / Find Phone
- [x] **Native Watch Faces & Watch Face Studio (Android & Windows Desktop):** Full inventory read with local caching of *My Faces*, authentic Watch case framing, delta add/remove/reorder/select, `.watchface` import/export, watchOS 26.2 complication artwork & sharded previews, Photos face, **Watch Face Studio** (custom photo/video faces), and Windows desktop Watch Face management
- [x] **Face customization (Android):** "Add Colors" pigment visibility, complication picker & monogram editor
- [x] **Wi-Fi sync (Android Root):** Phone WPA2-PSK/CCMP & WPA3/hidden Wi-Fi credential transfer to Watch
- [x] **Notifications:** Android notification mirroring & Linux desktop notification relay (D-Bus / KDE Connect)
- [x] **Companion Internet Relay (Shoes proxy):** Userspace Watch internet access over IPv6/ESP on Android, Linux & Windows (no OS TUN required), with optional per-host SOCKS5 upstream (`-Dwatch.relay.socksProxy` / `-Dwatch.relay.proxyHosts`)
- [x] **Watch OTA software updates:** Native check, download/prepare, cross-platform terms acceptance, and install control *(physical install acceptance pending)*
- [x] **Health, Sleep, Live Heart Rate & Export (Android, Linux & Windows):** Full wire-verified NanoSync metrics & categories across verified watchOS generations (`5.3`, `10.x`, `11.x`, `26.x`, incl. Legacy S3, SE 3 & Series 11), historical anchor backfill, 3s Live Heart Rate + Watch PPG sensor wakeup, wrapped Keystore data keys, 7-day Sleep/Vitals/Activity trend charts, 24 Android Health Connect API 34/36 write permissions, CSV & Apple Health `export.xml`
- [x] **Android Activity Rings home-screen widget:** Resizable 4×2 launcher widget for Move/Exercise/Stand rings from the Health dashboard, with push updates, one-shot `GET_STATE` background Bridge refresh, missing/paused/stale states, localized labels and tap-through to the Health tab
- [ ] **Remaining HealthKit parity:** Unverified watchOS `6–9` & `27` protocol versions, bidirectional write-back to Watch (profile/goals/sleep schedule), and opaque containers (`Correlation`, `HeartbeatSeries`, `StateOfMind`, `MedicationDoseEvent`)
- [ ] **Remaining desktop UI parity:** Wi-Fi provisioning and Windows notification relay through the desktop FFI
- [ ] **Calls, SMS & audio relay:** Cellular/call routing and Bluetooth audio handoff
- [ ] **StateReplicator QUIC persistence:** Full watchOS 26+ QUIC state-replicator file sync *(discovery & probe implemented)*
- [ ] **AirTraffic full media sync:** Music/podcast transfer *(opt-in `AirTrafficSessionController` handshake, Class-D handoff & Watch6,1 measurements documented)*

### Engineering, Packaging & Distribution

- [x] **Localized Flutter Companion UI:** English (`en`), Russian (`ru`), Chinese (`zh`), and Korean (`ko`)
- [x] **Modular runtime & release hygiene:** Shared Java `protocol-runtime`, strict Gradle dependency locks, and audited deterministic Linux packages
- [x] **Shared Android distribution signing & Magisk ZIP builder**
- [ ] **Open optical camera asset pipeline:** Build Android optical camera pairing cleanly without external `VisualPairing` firmware inputs *(PIN-only builds already auto-skip optical inputs)*
- [ ] **Signed public binaries:** Automated prebuilt releases for Android (Bridge + Companion), Linux, and Windows

---

## Tested Hardware & OS Matrix

| Apple Watch | watchOS | Host / Controller | Verified Scope |
| --- | --- | --- | --- |
| **Watch8,2** | `27.2.0` | Windows 11 · Realtek RTL8852B (`0bda:4853`) | PIN pairing, activation, `confirmSetup`, encrypted reconnect (`POST_CAP_RETRANSMIT` 81 ms, 436s+ session — community hardware run) |
| **Watch8,2** | `27.0.1` (`24R365`) | Android 13 · OnePlus 6T | Operational reconnect (`POST_CAP_RETRANSMIT` 82 ms), `OPERATIONAL IDS READY`, `APP_RESPONSE_RECEIVED` (community hardware run) |
| **Watch7,18** (Series 11 46mm) | `23U67` | Android 17 (OPPO Find X8 Ultra, KernelSU) | Fresh pairing & activation (community hardware report) |
| **Watch7,5** (Ultra 2) | `26.2` (`23S303`) | Android (OnePlus 13 `CPH2653`) · Linux Mint 22.3 (Intel AX211) · Windows 10 (Realtek `0bda:b00e`) | Optical & PIN pairing, activation, reconnect, Watch Faces, Wi-Fi, battery, settings, notifications, Find Phone |
| **Watch6,18** (Ultra 1) | `26.2` | Linux · Intel AX210 | Pairing & operational sync (led to automatic `0x3E` LE PHY/DLE fallback fix) |
| **Watch7,13** (SE 3) | `26.3` (`23S620`) | Android | Protocol stack verification, clock-face sync & slot geometry, sleep stage derivation |
| **Watch6,x** (SE 2nd Gen, `MXFR3LL/A`) | — | Android (Samsung Galaxy S24 Ultra, rootless USB-OTG Realtek RTL8761B) | Rootless USB-OTG pairing & operational connectivity (community hardware report) |
| **Watch6,1** (Series 6) | `26.6.1` (`23U95`) / `11.x` | Linux (Intel AX211) · Android 13 (Redmi K20 Pro, Legacy S3) | Pairing, reconnect, AirTraffic media-sync measurements, Legacy S3 watchOS 11 pairing & Health Sync fix |
| **Watch5,11** (SE 1st gen) | `10.3.1` (`21S651`) | Linux | Legacy Strategy 3 pairing, activation, reconnect & OTA terms/download |
| **Watch3,3 / Watch3,4** (Series 3) | `6.1` / `5.3` (`16U569`) | Linux · Windows 10 (WinUSB) | *In progress:* Experimental Legacy Strategy 2 (`IDSBTLink` → Albert HTTP 200, **`ActivationSucceeded`** & `PrepareInitialSyncResponse` verified on `Watch3,4` / watchOS 5.3) |

---

## Quick Start

Pick your platform and follow the step-by-step instructions in **[docs/GETTING_STARTED.md](docs/GETTING_STARTED.md)**:

| Platform | Path | Highlights |
| --- | --- | --- |
| **Android (Root)** | [Android Installation](docs/GETTING_STARTED.md#android-installation-and-first-run) | Flash the Magisk/KernelSU Bridge ZIP, install matching-key Companion APK, pair via camera or 6-digit PIN |
| **Android (No-Root USB-OTG)** | [USB-OTG Guide](docs/NO_ROOT_USB.md) | Plug in a supported USB Bluetooth dongle via OTG — no root required, built-in Bluetooth stays active |
| **Android (Pixel No-Root + CarPlay)** | [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt) | Rootless AOSP / GrapheneOS 17 QPR2 `HciBackendMux` + iAP2 patchset (Pixel 6a / 9a) — Apple Watch, Wireless CarPlay, and all stock BT profiles simultaneously on built-in Bluetooth, no root or USB dongle |
| **Linux** | [Linux Connection](docs/GETTING_STARTED.md#linux-connection) | Run `python3 tools/build.py linux`, install the narrow `setcap` HCI broker, launch Companion (or build `watch-linux-daemon` separately via Cargo) |
| **Windows** | [Windows Connection](docs/GETTING_STARTED.md#windows-connection) | Run `python tools/build.py windows`, then `.\tools\run_windows_companion.ps1` (leases WinUSB on exit-restorable controller) |
| **macOS** | [macOS Discovery](docs/GETTING_STARTED.md#macos-discovery-build) | `python3 tools/build.py macos` — diagnostic BLE discovery build (`operational_ids` not yet implemented) |

Core verification commands from the repository root:

```sh
python3 tools/build.py core        # Rust workspace tests & Clippy
python3 tools/build.py linux       # Linux Companion + HCI broker + Java runtime (run on Linux)
python tools/build.py windows      # Windows Companion + WinUSB broker + Java runtime (run on Windows)
```

---

## Documentation

All technical specifications, protocol diagrams, IPC registries, build guides, and hardware evidence reports live in [`docs/`](docs/README.md):

| Document | What's Inside |
| --- | --- |
| **[Documentation Index](docs/README.md)** | Complete catalog of all guides, architecture deep dives, and hardware reports |
| **[Getting Started, Build & Install](docs/GETTING_STARTED.md)** | Clean-machine setup, SDK versions, Android/Linux/Windows/macOS guides, OTA updates, backup & rollback |
| **[Protocol Stack & Pairing](docs/PROTOCOL_STACK.md)** | Full BLE → uIKE → SMP → IPsec → NetworkRelay → NWSC → IDS stack, step-by-step pairing, activation, reconnect & IDS topics |
| **[Architecture & IPC API](docs/ARCHITECTURE_AND_API.md)** | Repository layout, system architecture diagrams, Companion ↔ Watch call maps & full IPC API registry |
| **[Features & Watch Services](docs/FEATURES_AND_SERVICES.md)** | Native Watch Faces (delta transactions, `.watchface`, Photos), settings/pigments/monograms, notifications, Wi-Fi, Health Phase 2, QUIC & AirTraffic |
| **[Diagnostics & Reference](docs/DIAGNOSTICS_AND_REFERENCE.md)** | Layer-by-layer troubleshooting, log collection, operational whitelist, root stdin/research commands, source map & glossary |
| **[Android No-Root USB-OTG](docs/NO_ROOT_USB.md)** | External USB Bluetooth dongle setup for unrooted Android phones or Bluetooth coexistence |
| **[Pixel No-Root Built-in BT + Wireless CarPlay](https://github.com/LordixDemon/pixel-carplay-watch-bt)** | Companion AOSP / GrapheneOS 17 QPR2 patchset (`HciBackendMux` + iAP2) enabling rootless Apple Watch + Wireless CarPlay + stock Bluetooth coexistence on Google Pixel |
| **[Experimental Legacy Pairing](docs/EXPERIMENTAL_LEGACY_PAIRING.md)** | Legacy Strategy 1 / 2 / 3 (watchOS 1–10) status and testing instructions |
| **[Build & Release Guide](docs/BUILD_AND_RELEASE.md)** | Release candidate support matrix, distribution signing & Linux artifact auditing |
| **[Localization Guide](docs/LOCALIZATION.md)** | Translating the Companion app (`en`, `ru`, `zh`, `ko`) |
| **[Changelog](CHANGELOG.md)** | Chronological log of releases, protocol breakthroughs, and fixes |

---

## License & Provenance

- **License:** This project is licensed under the **PolyForm Noncommercial License 1.0.0 (`PolyForm-Noncommercial-1.0.0`)** — see [LICENSE](LICENSE).
  - Personal, educational, research, and hobby non-commercial use, modification, and redistribution are permitted under the license terms.
  - **Commercial use is strictly prohibited** without a separate written commercial license or revenue-sharing agreement from the repository owner.
  - `Required Notice: Copyright (c) 2025-2026 LordixDemon (https://github.com/LordixDemon/apple_watch_connector)`
- **Contributions:** By submitting a pull request or patch to this repository, you grant the repository owner a perpetual, worldwide, irrevocable, royalty-free license to use, modify, redistribute, and relicense (including under commercial terms) your contribution as part of this project.
- Check individual module manifests and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for third-party dependency and dataset licenses (including the bundled GeoNames `cities15000` offline city catalog licensed separately under CC BY 4.0).
- Public examples, evidence reports, and test fixtures anonymize device and pairing identifiers; runtime identity is always established dynamically from authenticated pairing records.
- Apple, Apple Watch, watchOS, and iPhone are trademarks of Apple Inc. This is an independent interoperability and research project and is not affiliated with or endorsed by Apple Inc.
