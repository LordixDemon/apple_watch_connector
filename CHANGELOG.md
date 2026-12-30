# Changelog

## Unreleased — experimental release candidate (`main`)

Source versions: Companion **1.0.88+89**, Android Bridge **0.2.431 / 631**,
shared Rust crates **0.1.1**. Automated verification across 6 toolchains:
**3,479 tests passing** (`2,470` Java Bridge, `30` Android Kotlin, `186` Desktop Rust,
`784` Flutter, `9` Linux Desktop Protocol). Licensed under **PolyForm Noncommercial License 1.0.0**.

- Add read-only Android `CalendarContract` reset sync through native EventKitSync:
  visible calendars and upcoming events are exported into bounded ICS changes and
  applied to the Watch Calendar store only after an accepted reset `END`. The
  Companion Phone Services screen requests calendar access and reports the final
  Watch outcome. No Android calendar data is written or modified.
- Advertise the iPhone Calendar counterpart (`com.apple.mobilecal`) in the AppSync
  companion catalog for Watch Calendar (`com.apple.NanoCalendar`). watchOS
  `appconduitd` checks that counterpart before keeping the Calendar app enabled;
  omitting it caused Watch to remove/disable Calendar and ask for an iPhone.
- Improve mirrored notification images: use native type-01 gzip IDS resource framing
  for Watch attachment files, include the bulletin `attachmentID`, add a photo-sized
  large-icon fallback and image-aware reconcile fingerprints, and expose content-free
  `IMAGE_ATTACHED` / `IMAGE_DROPPED` delivery diagnostics.
- **Apple Account, Wallet `.pkpass` & Autonomous Apple Pay / App Store Readiness (Phases A1–A5 + full refactor):**
  - Read Watch `AKDevice` + active accounts via `NSSAccountsInfo` (`com.apple.private.alloy.systemsettings` types 9/10) and fetch fresh Apple Silicon hardware `AKAnisetteData` directly from the Watch over `com.apple.private.alloy.anisette` (with optional Companion Anisette server URL fallback).
  - Implement RFC 5054 2048-bit GSA SRP-6a + HSA2 2FA (Trusted Device & SMS) sign-in with Android Keystore AES-GCM and private Desktop vaults, strict zero-secret/zero-PII hygiene, and unconditional buffer wiping.
  - Deliver `iTunesStore` (Media & Purchases) and `AppleAccount` (iCloud) accounts to the Watch over `com.apple.private.alloy.accountssync`, with collision checking, Watch prompt handling, and sign-out removal.
  - Sync `.pkpass` passes directly into Watch Wallet over `com.apple.private.alloy.passbook.general` (`NPKPassSyncService` types 40–44, 1 MiB full-metadata segmentation up to 8 MiB, strict zip-slip/symlink/manifest SHA-1 validation, `v1 -> v0` reconciliation recovery).
  - Add autonomous on-Watch Apple Pay & App Store readiness diagnostics (Watch Passcode via `com.apple.private.alloy.passbook.provisioning` type 109 + passive `continuity.auth` observation, Shoes Internet Relay telemetry, and non-intrusive 4-endpoint reachability probes for `smp-device.apple.com`, `courier.push.apple.com`, `bag.itunes.apple.com`, and `is1-ssl.mzstatic.com`).
- **Full Watch Apps Infrastructure (Phases M1–M6 + full refactor):**
  - Installed Watch apps catalog (`AppSyncConduit` V1 & V2), user app uninstall, and Apple system app reinstall.
  - Per-app Watch Storage breakdown & safe cache purge (`NSSUsage`).
  - App Store settings, per-app preferences, and Home Screen app layout (Grid / List).
  - Signed WatchKit `.ipa` installer (64 KiB streaming / Desktop fast-path) and `.mobileprovision` profile management.
  - `WatchConnectivity` (`wcd`) bridge for companion ↔ Watch app messaging, application context, userInfo, and file transfers.
- **Legacy Strategy 3 (`watchOS 6–11`) & Health Sync Hardening:**
  - Support `watchOS 7.6.2` (Terminus v13) through `watchOS 11`, including `ChaCha20-Poly1305-IIV`, 73-byte Ed25519 AUTH, IKE AEAD/Class-A/LinkDirector/DELETE/IPv6 hardening, and S4→S3 discovery hijack prevention.
  - Fix Health Sync & Measure Heart Rate on Legacy S3 (verified on Series 6 / watchOS 11) by learning and persisting the Watch's authenticated command-12 peer IDS UUID.
- **Windows Desktop Watch Faces, RTL8852CE & Cross-Platform Hardening:**
  - Expose native Watch Face management and complications in the Windows desktop companion (`PR #52` + hardening) and add WinUSB support for **Realtek RTL8852CE (`0bda:5852`)** (`PR #51`).
  - Add bounded `IdsDeviceInfoExchange` retries, HCI disconnect reason logging, and automatic 1M PHY / 27B DLE fallback & retry on `LE PHY UPDATE COMPLETE status=0x3E` (Intel AX210 + Ultra 1).
  - Add wrapped Keystore data keys for Health storage (`PR #46`), skip redundant Health row re-decryption on reconnect, add Class-D AirTraffic account-handoff + per-host Shoes relay SOCKS5 upstream (`PR #44`), and ship cross-platform OTA terms, Ping Watch, Watch reboot/sysdiagnose, rootless alarms CRUD, and Wi-Fi WPA3/hidden UI.
- Add source-verified iOS 27.0.1 / 24A446 companion profile (pairing 26–27,
  IDS control 5, service minimum 40), selected from Watch protocol evidence.
  Preserve the iOS 26.6 / 23G71 profile for pairing version 25. Persist current
  system metadata only after matching the authenticated peer IDS identity.
- Implement native OTA query, catalog scan, download/preparation and manual
  installation through the shared Java HAL on Android/Linux/Windows. Rust and
  Flutter expose scoped native observations, never optimistic completion.
  Persist the installation target before submission; do not automatically retry
  installation. Confirm completion against the authenticated post-restart build.
  Agreements/passcode and download/signature/admission checks remain Watch-owned.
  watchOS 27 (`Watch8,2`, `27.0.1` / `27.2.0`) pairing, activation, and reconnect
  have since been verified in community hardware runs on Android 13 and Windows 11;
  physical end-to-end OTA installation acceptance remains untested and macOS OTA is unavailable.

- Discover every model using the supported NetworkRelay advertisement format,
  independently of the display catalog and setup compatibility range.
- Bind authenticated Watch ProductType to the selected advertisement and retain
  its runtime ChipID/ModelNumber within the pairing generation; remove Ultra 2
  identity constants from the shared Android/Linux/Windows setup path.
- Restore setup from the sealed pair's model and observed IDS Hello version;
  remove invented Ultra 2 metadata and retry data-first setup after Hello.
- Display Ultra 1 identity and keep unknown models visible through a generic
  fallback. Ultra 1 SMP timeout from issue #4 still requires hardware diagnosis.
- Preserve early SMP traffic across control/pairing IKE and the final ACK;
  consume Security Request during feature negotiation without duplicate requests,
  extending deadlines or changing the existing OOB/Secure Connections policy.
- Bound deferred SMP queues and fail promptly on controller EOF. Linux HCI broker
  metadata distinguishes successful socket submission from Java pipe writes;
  relay only the bounded metadata schema into the protocol journal, without keys
  or packet payloads. Hardware acceptance on Ultra 1 remains pending.
- Android notifications: expose notification-access/listener readiness in Companion,
  persist exact per-package forwarding policy and show observed Android applications.
  Decode expanded/inbox/messaging content with UTF-8 limits, restore silently and
  report test queue receipts without claiming Watch display. Hardware delivery awaits verification.
- Share the Flutter connection UI across Android, Linux, Windows and macOS.
- Linux: pairing, activation and saved-pair reconnect verified on Mint 22.3 / Intel AX211.
- Windows: USB HCI pairing, activation and encrypted reconnect verified on Windows 10 / Realtek `0bda:b00e`; user-scoped DPAPI storage.
- Discover/select the Windows controller instead of using a personal PnP ID;
  refresh USB availability after hotplug and bind transport to the chosen identity.
- Stage the complete Windows native/protocol/Java bundle before replacing it.
- Show backend-declared feature availability and hide unsupported Watch service sections.
- Replace activation captures with deterministic synthetic serializer fixtures;
  remove personal device/network identifiers and repository-local AI tooling.
- Refresh English/Russian README and release instructions for all four platforms.
- Add Watch7,13 / 23S620 Android measurements: one owned face reads back as a 162-batch
  whole-collection session in 64.2 s, and no partial read request has been observed;
  slot layouts are compiled in the face class, and internal families 100/101/104/106
  have no published provider, which is why a native `date` slot offers only None; the
  built-in AIDL HCI interface exposes no sharing hook, so only a second radio leaves
  stock Bluetooth usable. See
  [clock-face measurements](docs/WATCH713_23S620_CLOCKFACE_SYNC_MEASUREMENTS.md),
  [slot geometry](docs/WATCH_FACES_23S620_SLOT_GEOMETRY.md) and
  [HCI exclusivity](docs/ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md). These are measurements
  and open questions, not implemented behaviour.

macOS pairing/IDS, desktop Watch application services, complete Health and
Watch.app parity remain incomplete. Distribution signing, CI, package audits
for Windows/macOS and candidate hardware/upgrade acceptance are still required.
See [build and release](docs/BUILD_AND_RELEASE.md) for the support matrix.
