# Watch Companion release candidates

This is a test candidate, not a declaration of complete Watch.app parity.
Supported physical evidence: Ultra 2 (`Watch7,5`, watchOS `26.2 / 23S303` on Android OnePlus 13 `CPH2653`, Linux Mint 22.3 x86_64 / Intel AX211, and Windows 10 x64 / Realtek `0bda:b00e`), `Watch8,2` (watchOS `27.2.0` on Windows 11 / Realtek `0bda:4853` and watchOS `27.0.1 / 24R365` reconnect on Android 13 / OnePlus 6T), SE 3 (`Watch7,13`, watchOS `26.3 / 23S620`), Series 6 (`Watch6,1`, watchOS `26.6.1 / 23U95`), and experimental Legacy Strategy 3 on SE 1st gen (`Watch5,11`, watchOS `10.3.1 / 21S651` on Linux). Other models/controllers need their own hardware acceptance run.

For installation from a clean machine, use the executable sequences in
[GETTING_STARTED.md](GETTING_STARTED.md#start-from-a-clean-machine) (see also
[English README](../README.md) / [Русский README](../README.ru.md)).
They cover host dependencies, SDK selection, Android prerequisites and ADB,
Linux broker setup, Windows controller selection/recovery, macOS discovery,
logs and saved-pair updates. This document covers candidate auditing and signing.

## Candidate versions and support

Current source versions: Companion `1.0.88+89`, Android Bridge `0.2.431` (code
`631`), shared Rust crates `0.1.1`. These components have independent version
numbers; publish the exact tested combination and its Git revision together.
The current status is **experimental release candidate**, not a stable 1.0
support promise. Changes awaiting a candidate are in [CHANGELOG](../CHANGELOG.md).

Retained evidence reports describe historical hardware runs. Personal pairing,
face and device identifiers in their public examples and test fixtures have been
anonymized consistently; they must not be used to address a real device. Runtime
identity always comes from authenticated discovery/pairing records.

| Service | Android | Linux | Windows | macOS |
| --- | --- | --- | --- | --- |
| New pairing / activation / saved-pair reconnect | Physically verified (`Watch7,5 / 26.2`, `Watch8,2 / 27.0.1`) | Physically verified (`Watch7,5`, `Watch6,1`, Legacy S3 `Watch5,11`) | Physically verified (`0bda:b00e` / `26.2`, `0bda:4853` / `27.2.0`) | Incomplete; BLE discovery/link only |
| Native face library and mutations | Implemented; readback required | Not exposed by desktop FFI | Not exposed by desktop FFI | Not exposed by desktop FFI |
| Battery / About; wrist, orientation, 24-hour setting | Native observations and three whitelisted writes | Exposed via desktop FFI (`refreshWatchState`, `setWatchSetting`) | Exposed via desktop FFI (`refreshWatchState`, `setWatchSetting`) | Not exposed by desktop FFI |
| Phone Wi-Fi profile transfer | Tested WPA2-PSK/CCMP network (root mode) | Unavailable | Unavailable | Unavailable |
| Notification relay / Find Watch / Find Phone | Notification relay, Find Watch & Find Phone implemented (permission/acceptance limits apply) | D-Bus / KDE Connect notification relay (`watch_notify_relay.py`) & Find Watch (`pingWatch`); Find Phone unavailable | Find Watch (`pingWatch`); notification relay & Find Phone unavailable | Unavailable |
| Native software updates | Query, scan, download, install implemented; physical install test pending | Shared HAL/FFI incl. terms acceptance (`UPDATE_TERMS`); physical install test pending | Shared HAL/FFI incl. terms acceptance (`UPDATE_TERMS`); physical install test pending | Unavailable |
| Companion Internet Relay (Shoes proxy) | Implemented (`WatchInternetRelaySession`) | Implemented (`WatchInternetRelaySession`) | Implemented (`WatchInternetRelaySession`) | Unavailable |
| Health & Sleep | Full wire-verified decode/dashboard across verified watchOS `5.3`/`10.x`/`11.x`/`26.x` (incl. SE 3 & Series 11), backfill, Live HR + Watch PPG wakeup, 24 Health Connect API 34/36 permissions, CSV & Apple Health `export.xml`; watchOS `6–9`/`27` & Watch write-back pending | Full desktop parity via `LinuxHealthController` + cache v2 (backfill, Live HR, Watch PPG wakeup, 7-day trends, CSV & `export.xml`); watchOS `6–9`/`27` & Watch write-back pending | Shared `DesktopProtocolHost` / `LinuxHealthController` wired with full desktop Health parity (backfill, Live HR, Watch PPG wakeup, CSV & `export.xml`) | Unavailable |
| App management, calls/audio | Incomplete | Unavailable | Unavailable | Unavailable |

The UI reads backend-declared feature groups. Unsupported sections/actions are
hidden; the Available Features panel explains what is implemented. Operational
IDS readiness is a connection state and never enables application services by
itself. An absent feature declaration is shown as unknown.

The `Build.MANUFACTURER` / `Build.MODEL` gate in `RootBluetoothHalHost` has been removed (while `--acknowledge-target CPH2653` remains a static CLI safety token in `HalHostArguments`), and root HAL evidence spans OnePlus 13 (`CPH2653`) and OnePlus 6T (Android 13); however, testing specific phones does not establish support for every Android Bluetooth HAL. Stock global IRK alignment/rollback refuses configs containing another bonded device; ordinary bond import preserves unrelated config bytes and uses the authenticated record's identity, without compiled-in personal addresses.

## Windows installation and verification

Build on Windows with Visual Studio C++ desktop tools, Rust MSVC, Flutter and JDK
17–22 (tested with 17). From the project root:

```powershell
python tools/build.py windows
.\tools\run_windows_companion.ps1 -Check
.\tools\run_windows_companion.ps1
```

The launcher selects a sole supported controller automatically; multiple
controllers require an explicit choice. `-InstanceId` selects an exact present
USB node, and `-NonInteractive` fails instead of choosing arbitrarily. UAC
prepares the controller; Flutter and the DPAPI protocol worker stay unelevated.
The native DLL, HCI broker, protocol JARs and Java runtime are built in staging
and swapped together only after successful validation. Runtime state is kept
in `%LOCALAPPDATA%/watch-companion`, outside the bundle.

The WinUSB lease exclusively owns the selected controller. Confirm restoration
of the original Bluetooth driver on exit and test crash, sleep, unplug and
reboot recovery before releasing each candidate. Preserve the lease's
`original.json` recovery record until restoration is confirmed. The latest
controller-selection/staging refactor has local tests, but needs a new physical
Windows acceptance run. See [Windows connection](GETTING_STARTED.md#windows-connection).

## macOS status

The Flutter/Rust/CoreBluetooth build supports discovery and BLE connection.
`operational_ids` remains false; this is not an activated Watch companion.
Ship it only as a clearly labelled diagnostic build until pairing and IDS are
completed and physically tested. See [transport findings](MACOS_PAIRING_TRANSPORT_FINDINGS.md).

## Linux installation

Requires a normal desktop session, GTK 3, BlueZ, `busctl` with JSON output, a Java 17+ runtime,
`sudo`, `install` and `setcap`. The current HCI USER transport exclusively owns
the selected built-in adapter while connected. Other Bluetooth peripherals on
that adapter cannot use it during the session.

From the extracted package:

```sh
python3 install_linux.py bundle
./bundle/apple_watch_companion
```

The installer grants capabilities only to the root-owned narrow HCI broker.
Java and Flutter run as the desktop user. Pairing records stay outside the
bundle, in `$XDG_STATE_HOME/watch-companion` or `~/.local/state/watch-companion`.
They use owner-only files and AES-GCM, without a hardware-keystore guarantee.
Keep that directory during upgrades. Close Companion before replacing a bundle;
keep the previous bundle for rollback. Do not run two session owners together.

In **All Watches → Bluetooth Adapter**, choose the controller to use. One
available adapter is selected and saved automatically; with multiple adapters,
choose explicitly. The preference is stored by Bluetooth address in
`bluetooth-adapter.json`, separately from Watch pairing records. HCI numbers are
resolved again on each connection, and the worker verifies the address before
leasing the controller. An absent saved adapter never falls back to other
hardware. Disconnect the Watch to refresh or change adapters; then connect again.
The list refreshes while idle and has a manual Refresh Adapters action for
hot-plugged controllers. Legacy `WATCH_HCI_INDEX` is imported only when no saved
preference exists; UI selection takes precedence afterward.

## Build and verify from source

Use the checked-in Cargo/pub/Gradle dependency versions. Current validation:
Rust 1.98.1, Flutter 3.47.4/Dart 3.13.3, JDK 17; Android Bridge uses AGP
9.1.1 / Gradle 9.3.1, Android SDK 37 (`platforms;android-37.0`), build tools
37.0.0 (`build-tools;37.0.0`, `targetSdk 37`, `minSdk 33`), and NDK
28.2.13676358. Platform builds run on their host OS.
Linux protocol dependencies are staged by `:core:desktopRuntime` (Gradle Sync);
the Linux builder does not resolve unpinned jars from the network. The shared
Java modules use strict Gradle lockfiles, including transitive dependencies.
Intentional updates require `:core:resolvePortableDependencies
:protocol-runtime:resolvePortableDependencies --write-locks` followed by tests;
ordinary builds do not rewrite them.

After cloning, select the tested SDKs and run
`flutter pub get --enforce-lockfile` inside `apple-watch-companion` before
building/testing. Use `python` for the Python commands on Windows and run
Gradle wrapper tasks there with `gradlew.bat`; the Linux sequence below uses a
POSIX shell. Host-sensitive Rust tests are selected by `tools/build.py core`.

```sh
python3 tools/build.py core
cd apple-watch-bridge
./gradlew :core:test :protocol-runtime:test :core:researchJar :core:desktopRuntime
cd ..
python3 tools/build_linux_protocol.py --test
python3 -m unittest discover -s tools/tests -p 'test_release_build.py'
cd apple-watch-companion
flutter analyze
flutter test
cd ..
python3 tools/build.py linux
python3 tools/release.py audit-linux --bundle apple-watch-companion/build/linux/x64/release/bundle
python3 tools/release.py package-linux --bundle apple-watch-companion/build/linux/x64/release/bundle --output target/watch-companion-linux-rc.tar.gz
```

`protocol-manifest.json` records source and jar hashes. Packaging audits the
actual bundle, rejects secret records, logs, compiler output and research classes,
and verifies every archived file, link, directory and executable mode against
the manifest before publishing the candidate. Archives normalize ownership and
timestamps (`SOURCE_DATE_EPOCH`, default 2020-01-01 UTC) for reproducible packaging
of the same built bundle. This does not promise reproducible compiler output.
Never package the workspace, firmware dumps,
device backups, graphs, or protocol logs.

Offline Java probes remain available in `:core:researchJar`; Android local
notification/diagnostic/reboot probes exist only in the debug source set.

## Android signing

### Experimental Magisk module

> **Built-in HAL vs. USB-OTG coexistence:** The root Magisk/HAL path claims exclusive ownership of the built-in `IBluetoothHci` controller, so stock Android Bluetooth must remain OFF during a Watch session ([HCI exclusivity notes](ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md)). For unrooted phones or simultaneous use of stock Bluetooth (earbuds, car kits), use the external USB-OTG adapter mode documented in [NO_ROOT_USB.md](NO_ROOT_USB.md), which builds standard matching-key Bridge + Companion APKs without the Magisk module. On Android 17 in no-root USB-OTG mode (where Bridge is not installed as a `priv_app`), the platform's 3-hour SMS OTP read restriction applies to relayed SMS one-time passcodes.

> **Android 17 + Magisk 31.1 (`priv_app`):** Targeting SDK 37 (`targetSdk 37`) keeps the Magisk-installed Bridge APK in the `priv_app` SELinux domain on Android 17 (including Magisk 31.1) without weakening `sepolicy.rule` or breaking KernelSU / Android 13–16 installs.

> **Rooted shared HCI (HIDL 1.1 vendor HALs):** On rooted phones whose vendor image registers `android.hardware.bluetooth@1.1::IBluetoothHci/default` and declares no AIDL Bluetooth HAL (for example SM8650 / OnePlus 12), operational reconnect with phone Bluetooth ON uses a root shared-HCI proxy instead of the exclusive lease, so stock Bluetooth stays usable. Other HALs keep the exclusive path. Owners can pin exclusive mode with `echo exclusive > /data/adb/apple_watch_bridge/hci-backend` and override the vendor HAL init service used for crash recovery with `/data/adb/apple_watch_bridge/vendor-hal-service`.

The [Magisk module release](https://github.com/LordixDemon/apple_watch_connector/releases/tag/magisk-0.2.427)
provides a prebuilt Bridge 0.2.427 / code 627 ZIP for the tested rooted OnePlus
CPH2653. It includes the APK, hidden-API whitelist and scoped Bluetooth HAL
SELinux rules. It does not include Companion or its optical firmware inputs.
This is a local test-key-signed experimental artifact; it does not close the
distribution signing or clean Companion build gates below. Companion must use
the same APK signing certificate for IPC.

To reproduce the module on macOS/Linux, from the project root with JDK/SDK set:

```sh
export RUSTFLAGS="${RUSTFLAGS:+$RUSTFLAGS }--remap-path-prefix=$HOME=/build"
(cd apple-watch-bridge && ./gradlew :app:assembleRelease)
bash apple-watch-bridge/tool/build_magisk_module.sh \
  apple-watch-bridge/app/build/outputs/apk/release/app-release.apk \
  apple-watch-bridge/build/apple-watch-bridge-magisk-0.2.431.zip
python3 -m unittest discover -s tools/tests -p 'test_magisk_module.py'
shasum -a 256 apple-watch-bridge/build/apple-watch-bridge-magisk-0.2.431.zip
```

The Rust remap removes local home-directory paths from compiled diagnostics;
Gradle tracks changes to these compiler flags. The packager verifies the APK
signature and package identity, takes its actual version/code for `module.prop`,
includes only five allowlisted files, normalizes ZIP metadata and atomically
replaces previous archives. Its outputs stay under the ignored build directory.
Review the built APK for private strings before publishing; checksum and source
revision belong in the release notes. Install the ZIP in Magisk and reboot the
phone; follow [Android installation and first run](GETTING_STARTED.md#android-installation-and-first-run)
for the remaining setup.

### Companion inputs and distribution keys

The optional optical camera decoder's build step depends on an external pinned
`VisualPairing` firmware input and the private asset-generation tooling under
`research-tools`. Those inputs are absent from this source checkout.
`apple-watch-companion/android/app/build.gradle.kts` now automatically skips
`prepareOpticalAsset` and the native optical reader when those inputs are
missing (unless `-PrequireOpticalAsset=true` is passed), allowing clean
PIN-only Android builds (`--dart-define=OPTICAL_PAIRING=false`, optionally
`-PpinOnly=true`). However, building a camera-pairing release remains an open
release gate until the optical asset pipeline is made distributable.

Ordinary `tools/build.py android` creates local debug-signed test artifacts.
Distribution builds require one external signing-properties file shared by both
apps, because Companion IPC is protected by their signing certificate:

```sh
export WATCH_RELEASE_SIGNING_PROPERTIES=/absolute/private/signing.properties
python3 tools/build.py android --distribution
```

That file contains `storeFile`, `storePassword`, `keyAlias`, `keyPassword`.
A distribution build verifies both final APK signatures, rejects the Android
debug certificate and requires matching signing certificates for IPC.
A relative `storeFile` is resolved against the properties file's directory.
Keep both files outside the project; do not copy them into candidate packages.
Changing the installed signing certificate requires a separate migration plan;
debug-signed test installs cannot be updated in place by a different key.

## Remaining release gates

- Linux automatic Wi-Fi credential access through NetworkManager remains open;
  its Wi-Fi capability is false. Most desktop application-service commands need
  wiring/acceptance; connection alone does not establish full feature support.
- macOS has discovery but no completed physical pairing/IDS activation path.
  Linux/Windows connection support does not provide desktop application services.
- Watch.app face rendering, previews and feature parity remain incomplete.
- Dedicated distribution signing, dependency notices and permissions to ship
  native firmware-derived assets must be resolved before public distribution.
- Android/desktop regression tests and builds are required per candidate, then
  real fresh pairing, same-pair restart, disconnect/reconnect and upgrade checks.
- CI and Windows/macOS package audit/signing remain separate open release gates.
- Serializer fixtures must stay synthetic. Never add device activation material,
  personal Bluetooth addresses, pairing keys or account credentials to Git.

Hardware history and limitations: [Linux Companion](LINUX_COMPANION_91.md)
and [feature coverage](WATCH_FEATURE_COVERAGE_PLAN.md).
