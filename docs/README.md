# Documentation Index

← [Back to README](../README.md) · [README на русском](../README.ru.md) · [한국어 README](../README.ko.md)

This folder holds the full technical documentation, setup guides, architecture specs, protocol references, and hardware verification reports for **Apple Watch Companion**.

---

## Core Guides & Technical Reference

| Document | Contents |
| --- | --- |
| [Getting Started & Build Guide](GETTING_STARTED.md) | Clean-machine setup, SDKs, build & test commands, Android (Magisk/KernelSU + USB-OTG), Linux (adapters, headless daemon, D-Bus), Windows (WinUSB, Intel/Realtek, recovery), macOS discovery, Watch OTA updates, backup & rollback |
| [Protocol Stack & Pairing](PROTOCOL_STACK.md) | BLE/FE25 → BT_CL → uIKE → SMP → IPsec/ESP → NetworkRelay → NWSC → IDS, fresh pairing (PIN & Optical), activation & Setup completion, operational reconnect (`POST_CAP_RETRANSMIT`), IDS routes, keys & ownership |
| [Architecture & IPC API](ARCHITECTURE_AND_API.md) | Repository layout, system architecture, end-to-end call maps (Companion ↔ Watch), confirmation stages, complete Companion → Bridge IPC API registry |
| [WatchConnectivity SDK (`wcd`)](WATCH_CONNECTIVITY_SDK.md) | Hardened third-party plugin SDK (`WatchConnectivityPluginService` on Android, `wc.sock` / Named Pipe on Desktop), `WCDProto*` + `PizBuf/LZ4` + `0x16` resource transfers, security & isolation model |
| [Watch Apps Acceptance Runbook (`G18`)](WATCH_APPS_ACCEPTANCE.md) | Live hardware acceptance procedures (`I` → `H`) for Watch Apps M1–M6 (catalog, storage, preferences, installer, profiles, WatchConnectivity) and Strategy 3 (`watchOS 6–10`) / Strategy 1–2 boundaries |
| [WatchKit Bridge Demo](../examples/watchkit-android-bridge-demo/README.md) | End-to-end sample WatchKit app + Android `Messenger` client + Desktop Python `wc.sock` / Named Pipe client demonstrating WatchConnectivity |
| [Features & Services](FEATURES_AND_SERVICES.md) | Native Watch Faces (inventory, delta transactions, `.watchface`, Photos, swatches), settings/pigments/monograms, notifications (Android & Linux D-Bus), Find Watch/Phone, Wi-Fi, Health (Phase 2), Android Activity Rings widget, StateReplicator/QUIC, AirTraffic |
| [Diagnostics & Reference](DIAGNOSTICS_AND_REFERENCE.md) | Troubleshooting by layer, log collection, operational command whitelist, root stdin/research commands, source-code locator, hardware evidence map, glossary |
| [Android No-Root USB-OTG Guide](NO_ROOT_USB.md) | External USB Bluetooth adapter transport on Android without root — keeps built-in phone Bluetooth free for earbuds and car kits |
| [Build & Release Guide](BUILD_AND_RELEASE.md) | Candidate support matrix, distribution signing, Linux artifact auditing, and release checklists |
| [Experimental Legacy Pairing](EXPERIMENTAL_LEGACY_PAIRING.md) | Strategy 1 / 2 / 3 legacy pairing architecture (watchOS 1–10), Watch5,11 verified Strategy 3, and Series 3 Strategy 2 progress |
| [Localization Guide](LOCALIZATION.md) | Supported languages (`en`, `ru`, `zh`, `ko`) and `.arb` translation workflow |
| [Support / Donations](DONATIONS.md) | Ways to support ongoing hardware research and development |

---

## Architecture Deep Dives

- [Bridge Architecture](BRIDGE_ARCHITECTURE.md) — Android Bridge module boundaries (`core`, `protocol-runtime`, `hal`, `app`)
- [Companion Architecture](COMPANION_ARCHITECTURE.md) — Flutter UI layers, state projections, and transport facades
- [macOS Rust Core](MACOS_RUST_CORE.md) — Portable Rust crates (`watch-protocol`, `watch-pairing`, `watch-core`, `watch-core-ffi`)
- [macOS Pairing Transport Findings](MACOS_PAIRING_TRANSPORT_FINDINGS.md) — Why stock CoreBluetooth cannot complete Strategy 4 bootstrap
- [Android Built-in HCI Exclusivity (Pixel 10 Pro)](ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md) — Why root HAL takes exclusive control of `IBluetoothHci`

---

## Hardware Reports & Protocol Measurements

| Model / OS | Document |
| --- | --- |
| Watch7,5 (Ultra 2) · watchOS 26.2 (`23S303`) | [Optical pairing result](live-20261006-optical-pairing/RESULT.md) · [Setup 387 state chain](live-20261006-optical-pairing/SETUP-387-STATE-CHAIN.md) · [Setup completion 388](SETUP_COMPLETION_388.md) · [Setup chain](live-20261005-sync/SETUP_CHAIN.md) · [Battery 346](live-20261005-sync/BATTERY-346-HARDWARE-EVIDENCE.md) · [Notifications 345](live-20261005-sync/NOTIFICATION-345-ACTION-CLAIMS-EVIDENCE.md) · [Phone ping 350](live-20261005-sync/PHONE-PING-350-COMPANION-EVIDENCE.md) · [Health defaults 375](live-20261005-sync/HEALTH-375-DEFAULTS-MIRROR-EVIDENCE.md) |
| Watch7,13 (SE 3) · watchOS 26.3 (`23S620`) | [Protocol stack reference](WATCH713_23S620_PROTOCOL_STACK.md) · [Clock-face sync measurements](WATCH713_23S620_CLOCKFACE_SYNC_MEASUREMENTS.md) · [Face slot geometry](WATCH_FACES_23S620_SLOT_GEOMETRY.md) · [Sleep stage derivation](WATCH713_23S620_SLEEP_STAGE_DERIVATION.md) |
| Watch6,1 (Series 6) · watchOS 26.6.1 (`23U95`) | [AirTraffic media-sync measurements](WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md) |
| Watch6,18 (Ultra 1) · watchOS 26.2 | [Ultra 1 connection analysis](ULTRA1_26_2_CONNECTION_ANALYSIS.md) |
| Watch5,11 (SE 1st gen) · watchOS 10.3.1 (`21S651`) | [Strategy 3 pairing & reconnect report](WATCH5_11_21S651_STRATEGY3_PAIRING.md) · [iPhone capture IKEv2/CoC report](live-20261203-iphone-capture/IKEV2_COC_DEEP_REPORT.md) |
| Linux Companion (Mint 22.3 / Intel AX211) | [Linux Companion 91](LINUX_COMPANION_91.md) · [Adapter selection 94](LINUX_ADAPTER_SELECTION_94.md) |

---

## Feature Specs, Watch Faces & Release History

- [Watch Feature Registry](WATCH_FEATURE_REGISTRY.md) & [Feature Coverage Plan](WATCH_FEATURE_COVERAGE_PLAN.md)
- [Native Watch Faces Coverage 51](WATCH_FACES_NATIVE_COVERAGE_51.md) · [StateReplicator 39](WATCH_FACES_REPLICATOR_39.md)
- [Foundation Text Normalization 72](WATCH_APP_FOUNDATION_TEXT_72.md) · [Monogram Editor 73](WATCH_APP_MONOGRAM_EDITOR_73.md)
- [Native Option Sections 89](WATCH_APP_NATIVE_OPTION_SECTIONS_89.md) · [Native Option Swatches 90](WATCH_APP_NATIVE_OPTION_SWATCHES_90.md)
- [Refactor Release 92](REFACTOR_RELEASE_92.md) · [Refactor Release 93](REFACTOR_RELEASE_93.md)
- [Changelog](../CHANGELOG.md)
