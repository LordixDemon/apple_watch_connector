# Getting Started, Build, Install & Update Guide

← [Back to README](../README.md) · [Docs Index](README.md) · [Diagnostics & Reference](DIAGNOSTICS_AND_REFERENCE.md)

## Contents

- [Start from a clean machine](#start-from-a-clean-machine)
- [Build, test, and first run](#build-test-and-first-run)
- [Android installation and first run](#android-installation-and-first-run)
- [Linux connection](#linux-connection)
- [Windows connection](#windows-connection)
- [macOS discovery build](#macos-discovery-build)
- [Update, backup, and rollback](#update-backup-and-rollback)

---

## Start from a clean machine

Run each block on its stated host and stop if a command fails. Shell blocks use Bash/zsh; Windows blocks use PowerShell. Build desktop targets on their own OS. Android Bridge builds work on macOS/Linux and Windows via `tools/build.py`, `tools/build_magisk_module.py`, and Gradle (`hal/build.gradle` resolves `aidl` through AGP's `sdkComponents`). The tested SDK combination is Flutter **3.47.4 / Dart 3.13.3**, Rust **1.98.1**, JDK **17**. The commands below install tools; they do not upgrade the project's lockfiles.

### 1. Prepare your host

**Linux Mint 22 / Ubuntu 24.04, x86_64:**

```sh
sudo apt-get update
sudo apt-get install -y git curl unzip xz-utils zip python3 build-essential \
  clang cmake ninja-build pkg-config libgtk-3-dev libstdc++-12-dev \
  libglu1-mesa libusb-1.0-0-dev libbluetooth-dev bluez systemd libcap2-bin openjdk-17-jdk
sudo update-alternatives --config java
sudo update-alternatives --config javac
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
export PATH="$JAVA_HOME/bin:$PATH"
```

Choose JDK 17 in both alternatives prompts if several JDKs are installed. Other distributions need equivalent packages and their own hardware acceptance run. Package requirements follow [Flutter's Linux setup](https://docs.flutter.dev/platform-integration/linux/setup), with the project's Java, USB, and Bluetooth dependencies added.

**macOS:** install full [Xcode](https://developer.apple.com/xcode/) and [Homebrew](https://brew.sh/) first, then:

```sh
sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
sudo xcodebuild -runFirstLaunch
sudo xcodebuild -license
brew install python git openjdk@17 cocoapods libusb
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
```

Complete the license prompts. If Xcode is elsewhere, substitute its actual path. See [Flutter's macOS setup](https://docs.flutter.dev/platform-integration/macos/setup).

**Windows 10/11, x64:** install App Installer/WinGet if `winget` is absent, then run these commands in PowerShell. The Visual Studio installer may request UAC.

```powershell
winget install --exact --id Git.Git
winget install --exact --id Python.Python.3.13
winget install --exact --id EclipseAdoptium.Temurin.17.JDK
winget install --exact --id Rustlang.Rustup
winget install --exact --id Microsoft.VisualStudio.2022.Community --override "--wait --passive --add Microsoft.VisualStudio.Workload.NativeDesktop --includeRecommended"
Start-Process 'ms-settings:developers'
```

Open a new PowerShell window after installation. Confirm the Visual Studio **Desktop development with C++** workload and CMake tools are installed; VS Code alone does not provide them. Enable **Developer Mode** in the opened Windows Settings page to permit Flutter plugin symlinks. See [Flutter's Windows setup](https://docs.flutter.dev/platform-integration/windows/setup) and [Microsoft's installer options](https://learn.microsoft.com/en-us/visualstudio/install/use-command-line-parameters-to-install-visual-studio).

### 2. Install SDKs and obtain the project

For a new **macOS/Linux** environment, install Rust through its [official installer](https://rustup.rs/) and Flutter at the tested tag:

```sh
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs -o /tmp/watch-rustup-init.sh
sh /tmp/watch-rustup-init.sh
. "$HOME/.cargo/env"
mkdir -p "$HOME/develop"
git clone --branch 3.47.4 --depth 1 https://github.com/flutter/flutter.git "$HOME/develop/flutter"
export PATH="$HOME/develop/flutter/bin:$PATH"
git clone https://github.com/LordixDemon/apple_watch_connector.git
cd apple_watch_connector
rustup toolchain install 1.98.1 --profile minimal --component rustfmt --component clippy
rustup override set 1.98.1
```

For **Windows**, after the WinGet steps:

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\develop" | Out-Null
git clone --branch 3.47.4 --depth 1 https://github.com/flutter/flutter.git "$env:USERPROFILE\develop\flutter"
$env:Path = "$env:USERPROFILE\develop\flutter\bin;$env:Path"
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command javac.exe).Source -Parent) -Parent
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
git clone https://github.com/LordixDemon/apple_watch_connector.git
cd apple_watch_connector
rustup toolchain install 1.98.1 --profile minimal --component rustfmt --component clippy
rustup override set 1.98.1
```

If an SDK or project directory already exists, use it instead of cloning over it. Persist the Flutter/Cargo `bin` paths and JDK selection in your own shell profile or user environment; the exports above apply to the current terminal. The [official Flutter installation guide](https://docs.flutter.dev/install/manual) also provides SDK archives. Do not run `flutter upgrade` or `pub upgrade` as part of reproducing the tested candidate.

On **all hosts**, from the project root:

```sh
git rev-parse --short HEAD
python3 --version
java -version
javac -version
rustc --version
flutter --version
flutter doctor -v
cd apple-watch-companion
flutter pub get --enforce-lockfile
cd ..
```

Use `python` instead of `python3` on Windows. `flutter doctor` must show a working toolchain for your chosen target; an unrelated Android/Xcode warning does not block a Linux/Windows build. Expected SDK output is Rust 1.98.1, Flutter 3.47.4, and Dart 3.13.3; Java and `javac` should use JDK 17. Record the Git revision when reporting a test.

### 3. Choose the platform path

| Target | Next steps | Current outcome |
| --- | --- | --- |
| Android (root HAL) | [Build](#build-test-and-first-run) → [Android install](#android-installation-and-first-run) | Verified on OnePlus 13 (`CPH2653`) & OnePlus 6T (`Android 13`) across watchOS `26.2` and `27.0.1`; HIDL + KernelSU + BT 5 Extended LE fallback included |
| Android (no-root USB-OTG) | [USB-OTG Bluetooth adapter guide](NO_ROOT_USB.md) | No root required; keeps stock phone Bluetooth (earbuds, car kits) active simultaneously |
| Linux | [Build](#build-test-and-first-run) → [Linux connection](#linux-connection) | Verified on Mint 22.3 / Intel AX211 across watchOS `26.2`, `26.6.1`, and Legacy Strategy 3 `10.3.1`; includes headless daemon, D-Bus notifications & Health cache |
| Windows | [Build](#build-test-and-first-run) → [Windows connection](#windows-connection) | Verified on Windows 10 (`0bda:b00e`, watchOS `26.2`) & Windows 11 (`0bda:4853`, watchOS `27.2.0`), including non-English (GBK) Windows UTF-8 stdio |
| macOS | [macOS discovery build](#macos-discovery-build) | Discovery and BLE only; full activation/IDS is incomplete |

For a new pair, the Watch must display its pairing screen. A Watch already paired to another host cannot join a new pair using that host's old PIN. For an existing pair saved by this installation, use **Connect**, preserving its records. Keep the Watch nearby and charged. The selected Bluetooth controller is reserved during a Linux/Windows session.

Successful setup requires a visible Watch face, owner confirmation when requested, and `OPERATIONAL` / `watchReady=true`. A Bluetooth connection, activation reply, or delivery ACK alone does not establish completed setup. Finally disconnect and reconnect: an eligible saved pair should resume without another PIN. See [Diagnostics & Reference](DIAGNOSTICS_AND_REFERENCE.md) if a stage stalls.

---

## Build, test, and first run

### Requirements

| Target | Current project requirements |
| --- | --- |
| Java core tests | JDK **17**, existing Gradle wrapper (**9.3.1**) |
| Android Bridge | AGP **9.1.1** / Gradle **9.3.1**, SDK **37** (`platforms;android-37.0`), Build Tools **37.0.0**, minSdk **33**, targetSdk **37** |
| Native Android QUIC | NDK **28.2.13676358**, Rust target `aarch64-linux-android`; API 33 clang in Gradle |
| Companion | Flutter compatible with Dart **`^3.10.3`**, existing `pubspec.lock`; reports used Flutter 3.47.4 / Dart 3.13.3 |
| Rust | Edition **2024**, `Cargo.lock`; workspace compiler checked as **1.98.1** |
| macOS | macOS/Xcode/CoreBluetooth; arm64 verified host, Intel build provided but physically unverified |
| Linux | Flutter Linux toolchain, Rust, Python 3, JDK 17, CMake/Ninja/clang, GTK3 development files, BlueZ/`busctl`, libusb/libbluetooth development files and `setcap` for the HCI broker |
| Windows | Windows 10 version 2004+ / 11, Bluetooth controller, Rust MSVC, Python 3, JDK 17–22, Visual Studio Desktop development with C++ and CMake tools; Flutter Developer Mode |
| Camera/native assets | Required local hash-pinned research inputs for native optical build scripts; README commands do not download them |
| Android physical runtime | Supported root/HAL handoff (Magisk or KernelSU) and compatible APK signatures — or an external USB-OTG Bluetooth adapter ([NO_ROOT_USB.md](NO_ROOT_USB.md)) |

macOS deployment also depends on Xcode configuration; see [macOS findings](MACOS_PAIRING_TRANSPORT_FINDINGS.md). Linux requires installation of the HCI broker, and Windows requires controller access through WinUSB or the supported UsbDk driver.

### Android SDK and camera build prerequisite

Install [Android Studio and SDK Command-Line Tools](https://developer.android.com/studio) first. In Bash/zsh on macOS/Linux, after selecting JDK 17:

```sh
if [ "$(uname -s)" = Darwin ]; then
  export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
else
  export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
fi
export PATH="$ANDROID_HOME/platform-tools:$PATH"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
  "platform-tools" "platforms;android-37.0" "build-tools;37.0.0" \
  "ndk;28.2.13676358" "cmake;3.22.1"
flutter config --android-sdk "$ANDROID_HOME" --jdk-dir "$JAVA_HOME"
rustup target add aarch64-linux-android
flutter doctor -v
```

Use the installed SDK path if it differs, and adjust `cmdline-tools/latest` to its installed directory. Review the license prompts. Package installation uses the [SDK Manager CLI](https://developer.android.com/tools/sdkmanager).

**Camera pairing build note in public checkouts:** `prepareOpticalAsset` (which builds the optional optical camera reader) requires four local inputs that are not distributed in this repository:

```sh
test -f firmware/ios-26.6-23G71/extracted/VisualPairing
test -f research-tools/prepare_optical_android_asset.py
test -f research-tools/visual_pairing_reader_oracle.py
test -x research-tools/venv-dis/bin/python
```

When these local inputs are absent, `apple-watch-companion/android/app/build.gradle.kts` **automatically skips** `prepareOpticalAsset` and the native optical reader (unless `-PrequireOpticalAsset=true` is passed). For a clean PIN-only Companion build without optical assets or NDK/CMake camera steps, build Companion with `--dart-define=OPTICAL_PAIRING=false` (and optionally `-PpinOnly=true`; see [NO_ROOT_USB.md](NO_ROOT_USB.md#build)). Arbitrary substitute files are not a working optical decoder; see the [Android release gate](BUILD_AND_RELEASE.md#android-signing). Bridge can always be built separately with `(cd apple-watch-bridge && ./gradlew :app:assembleRelease)`.

### Build from the project root

```sh
# Workspace Rust tests and Clippy
python3 tools/build.py core

# Bridge and Companion APKs (optical assets auto-skipped when absent; no installation)
python3 tools/build.py android

# macOS app with embedded Rust dylib and signature verification
python3 tools/build.py macos

# Prepare shared Java dependencies, then build Linux on Linux
(cd apple-watch-bridge && ./gradlew :core:desktopRuntime)
python3 tools/build.py linux

# Windows app with Rust HCI broker, protocol JARs and Java runtime
python tools/build.py windows
```

Bridge `preBuild` invokes `buildReplicatorQuic`. If needed, install its Rust target:

```sh
rustup target add aarch64-linux-android
```

SDK location comes from `apple-watch-bridge/local.properties` / local environment; do not copy another developer's absolute paths. Bridge release currently uses debug signing configuration as a laboratory artifact. Compatible signatures are required for IPC.

### Layer-specific checks

```sh
# Root: host-appropriate workspace tests and Clippy
python3 tools/build.py core
cargo fmt --all --check

# In apple-watch-bridge/
./gradlew :core:test
./gradlew :protocol-runtime:test
./gradlew :app:lintDebug :hal:lintDebug
./gradlew :app:assembleDebug :app:assembleRelease
./gradlew :app:assembleDebugAndroidTest

# Desktop Java protocol builds & tests
python3 tools/build_linux_protocol.py --test
python3 tools/build_linux_protocol.py --windows

# In apple-watch-companion/; run flutter pub get for first-time preparation
flutter analyze --no-pub
flutter test --no-pub
flutter build apk --release --no-pub
```

Native captures/builders have `tools/tests/test_native_*.py` checks and documented fixtures. Offline tests do not establish physical pairing, visual output, sound, or Watch-local application.

### Build outputs

| Artifact | Path |
| --- | --- |
| Bridge debug | `apple-watch-bridge/app/build/outputs/apk/debug/app-debug.apk` |
| Bridge release | `apple-watch-bridge/app/build/outputs/apk/release/app-release.apk` |
| Companion release | `apple-watch-companion/build/app/outputs/flutter-apk/app-release.apk` |
| macOS app | `apple-watch-companion/build/macos/Build/Products/Release/apple_watch_companion.app` |
| Linux bundle (x64) | `apple-watch-companion/build/linux/x64/release/bundle/` |
| Windows bundle (x64) | `apple-watch-companion/build/windows/x64/runner/Release/` |
| Java XML / report | `apple-watch-bridge/core/build/test-results/test/`, `core/build/reports/tests/test/` |

---

## Android installation and first run

Android supports **two Bluetooth transport paths** — choose before setting up:

- **No-root USB-OTG mode (Bluetooth coexistence path):** Drives an external USB Bluetooth adapter (e.g. Realtek RTL8761B/BU) via Android USB Host API. Requires **no root/Magisk/KernelSU** and leaves the phone's built-in Bluetooth untouched so earbuds, car kits, and other wearables keep working simultaneously. On Android 17 (where Bridge is not installed as a `priv_app`), the platform's 3-hour SMS OTP read delay applies to relayed SMS one-time passcodes. See **[docs/NO_ROOT_USB.md](NO_ROOT_USB.md)**.
- **Root built-in HAL mode (below):** Claims **exclusive ownership** of the phone's built-in `IBluetoothHci` controller (AIDL or HIDL 1.0/1.1 fallback; supports Magisk — including Android 17 + Magisk 31.1 `priv_app` via `targetSdk 37` — and KernelSU `ksu` SELinux rules, plus BT 5 Extended LE fallback for controllers like Pixel 9 Pro that return `0x0C` on legacy scan setup). Android's `IBluetoothHci` interface has no controller-sharing API, so **stock Bluetooth must remain OFF** while a Watch session is active (see [docs/ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md](ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md)). Root mode adds camera pairing, initial Wi-Fi credential sync, and stock-bond tools.

Enable USB debugging on your rooted phone, unlock it, and approve the computer's ADB key. From the project root, select the phone using its serial from `adb devices`:

```sh
adb devices -l
WATCH_ADB_SERIAL='REPLACE_WITH_ADB_DEVICE_SERIAL'
adb -s "$WATCH_ADB_SERIAL" get-state
adb -s "$WATCH_ADB_SERIAL" shell getprop ro.product.model
adb -s "$WATCH_ADB_SERIAL" shell su -c id
```

Expected: `device` and root `uid=0` after the Magisk/KernelSU prompt. `unauthorized` requires approval on the phone; an emulator does not test the physical HAL. For multiple devices always retain the explicit `-s` selection.

For initial deployment using the checked-in Magisk/KernelSU module:

You can use the [published experimental ZIP](https://github.com/LordixDemon/apple_watch_connector/releases/download/magisk-0.2.427/apple-watch-bridge-magisk-0.2.427.zip) as a base (Bridge **0.2.427 / code 627**; checksums in [release notes](https://github.com/LordixDemon/apple_watch_connector/releases/tag/magisk-0.2.427)), or build an up-to-date ZIP from `main`:

```sh
bash apple-watch-bridge/tool/build_magisk_module.sh
adb -s "$WATCH_ADB_SERIAL" push apple-watch-bridge/build/apple-watch-bridge-magisk.zip /sdcard/Download/
```

In **Magisk / KernelSU → Modules → Install from storage**, choose that ZIP and reboot the phone to apply the module. It supplies the Bridge priv-app, hidden-API whitelist, and SELinux rules (`magisk` and `ksu` domains for AIDL and HIDL Bluetooth HAL). Root access alone does not supply this configuration.

Once both APKs are built or supplied as a matching signed pair, verify their signatures, then install them:

```sh
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs apple-watch-bridge/app/build/outputs/apk/release/app-release.apk
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs apple-watch-companion/build/app/outputs/flutter-apk/app-release.apk
adb -s "$WATCH_ADB_SERIAL" install -r apple-watch-bridge/app/build/outputs/apk/release/app-release.apk
adb -s "$WATCH_ADB_SERIAL" install -r apple-watch-companion/build/app/outputs/flutter-apk/app-release.apk
adb -s "$WATCH_ADB_SERIAL" shell am start -n dev.applewatchandroid.companion.apple_watch_companion/.MainActivity
```

Both signer SHA-256 digests must match for signature-protected IPC. Expected install output is `Success` for each APK. Ordinary local builds use the debug key; distribution signing is a separate [release procedure](BUILD_AND_RELEASE.md#android-signing). For an update, first follow [session shutdown and backup](#update-backup-and-rollback).

1. Build both APKs, verify signatures, and prepare a supported root/HAL (or USB-OTG) backend.
2. Before replacing Bridge, stop the active setup/operational service and wait for HAL close/root exit. `adb install -r` preserves app data; do not erase pair storage to update.
3. Install Bridge and Companion, open Companion, and grant the Bluetooth/notification/camera permissions needed by your actions.
4. Use **Connect** for an eligible saved pair. For a fresh pair, open **All Watches** and choose code/PIN or camera.
5. Camera: wait for recognition and explicitly choose Pair/Replace. PIN: select a fresh discovery candidate and supply the requested code.
6. Provide activation owner input when requested. Wait for setup observations; `QUEUED`/ACK cannot substitute for them.
7. If asked to confirm a visible Watch face, confirm the actual Watch screen. Then verify normal reconnect and fresh telemetry.
8. Enable Notification Access, Find Phone effects, and Wi-Fi sync separately; verify each physical result.

---

## Linux connection

Build on Linux with the commands above, then install the broker and desktop launcher as the desktop user:

```sh
python3 tools/install_linux.py apple-watch-companion/build/linux/x64/release/bundle
getcap /usr/local/libexec/watch-companion/watch-linux-hci
./apple-watch-companion/build/linux/x64/release/bundle/apple_watch_companion
```

The example uses the x64 bundle path; use the corresponding `arm64` output for an ARM64 build. The installer uses `sudo` for the root-owned HCI broker and grants `cap_net_admin,cap_net_raw`; Flutter and the Java worker run as the desktop user. Open **Watch Companion**, choose **All Watches → Bluetooth Adapter**, then use **Find a Watch**, select the observed Watch, and enter its six-digit code.

Adapter selection is saved by Bluetooth address and survives HCI index changes. If the saved controller is missing, choose an available controller explicitly. During the session, the selected adapter belongs to the HCI broker, so its normal BlueZ peripherals disconnect. Other adapters remain available.

Pairing, activation, and encrypted reconnect are verified on Mint 22.3 / Intel AX211 (including watchOS `26.2`, `26.6.1`, and Legacy Strategy 3 `10.3.1`). State is stored under `$XDG_STATE_HOME/watch-companion` or `~/.local/state/watch-companion`; private records use AES-GCM and restricted filesystem permissions. An eligible saved pair resumes once on startup.

Linux also includes:
- **Headless daemon (`watch-linux-daemon`)**: runs without the Flutter GUI, handles auto-reconnect, releases `HCI_CHANNEL_USER` cleanly on `SIGTERM`/`SIGINT`, and exposes a same-user UNIX control socket (mode `0700`/`0600`) for bulletins and Health queries (`sendBulletin`, `removeBulletin`, `bulletinStatus`, `healthStatus`, `pullHealth`). It is not built by `tools/build.py linux`; build it separately from the repository root with:
  ```sh
  cargo build --locked --release -p watch-transport-linux --bin watch-linux-daemon
  # Output: target/release/watch-linux-daemon
  ```
- **Desktop notification relay (`tools/watch_notify_relay.py`)**: passive D-Bus `BecomeMonitor` relay supporting KDE Connect formatting, urgency mapping, updates, and dismissals.
- **Desktop Health controller (`LinuxHealthController`)**: read-only `Restore → Changes` Health sync, battery polling, and 90-day pair-scoped cache (`health/health-latest.json`).

See [Linux hardware verification](LINUX_COMPANION_91.md) and [adapter selection](LINUX_ADAPTER_SELECTION_94.md).

Before connection, inspect adapters without opening an HCI session:

```sh
systemctl is-active bluetooth
bluetoothctl list
busctl --system --json=short call org.bluez / org.freedesktop.DBus.ObjectManager GetManagedObjects
```

Expected: Bluetooth service `active`, your controller in the inventory, and `cap_net_admin,cap_net_raw=ep` on the installed broker. Run the bundle as your desktop user. If BlueZ is stopped, use `sudo systemctl start bluetooth` and refresh adapters in Companion. While connected the leased adapter can disappear from BlueZ; inspect it after **Disconnect**. Do not start the raw HCI broker manually or run Flutter with `sudo`.

---

## Windows connection

Build with `python tools/build.py windows`, or run from Flutter with `flutter run -d windows -t lib/main_desktop.dart`. CMake builds and copies `watch_core_ffi.dll` beside the executable automatically. ARM64 builds require the Rust target `aarch64-pc-windows-msvc`.

The Windows full-protocol backend uses a native Rust USB HCI broker and the same portable Java pairing/activation/IDS engine as Linux (with enforced UTF-8 stdio flags for non-English Windows codepages such as GBK/CP936 and CP1251). The bundle contains the broker, protocol JARs, and a minimal Java runtime; building requires a JDK 17–22 (`JAVA_HOME`). The USB identity identifies the internal or dongle Bluetooth controller; the Watch connects wirelessly and needs no USB cable.

Start the built interface with `.\tools\run_windows_companion.ps1` (compatible with both Windows PowerShell 5.1 and PowerShell 7). Its elevated supervisor temporarily binds only the selected controller to the existing signed Microsoft WinUSB driver; the interface itself runs as the normal user. Closing the interface restores the original Bluetooth driver. The launcher discovers compatible USB Bluetooth controllers: it uses a single available controller, or asks you to choose when several are present. You can also specify an exact `-InstanceId`; `-NonInteractive` requires that choice when there are several controllers. Use `-Check` for a read-only controller inventory and preflight. Recovery information and the supervisor log are under `%LOCALAPPDATA%/watch-companion/controller-leases`. No generated driver INF, publisher certificate, or signing override is needed.

Rust detects the bound WinUSB standard USB Bluetooth controller (`Class_E0/01/01`) automatically and restores OEM RAM firmware after power transitions for supported Realtek chipsets — specifically **RTL8821C** (`0bda:b00e`, verified on Windows 10 + Watch7,5 / watchOS 26.2) and **RTL8852B** (`0bda:4853`, verified on Windows 11 + Watch8,2 / watchOS 27.2.0). Other standard USB Bluetooth controllers that do not require an OEM RAM firmware reload can also be leased via WinUSB, subject to hardware verification.

Choose the controller in **All Watches → Bluetooth Adapter**, use **Find a Watch**, select the Watch, and enter its observed PIN. Windows Bluetooth devices using that controller disconnect while the interface reserves it; a dedicated USB Bluetooth dongle avoids interrupting other Bluetooth devices. Enumeration sends no HCI commands and never redirects a controller.

The alternative UsbDk path requires signed [UsbDk 1.0.21](https://github.com/daynix/UsbDk/releases/tag/v1.00-21), installed with `tools/install_windows_controller.ps1 -Install`. It produced transfer errors on tested Realtek hardware; use the WinUSB launcher for Realtek controllers. UsbDk 1.0.22 is blocked before capture because of its documented Bluetooth power-management [WDF_VIOLATION regression](https://github.com/daynix/UsbDk/issues/115).

Private pairing, bond, and installation records are protected using Windows DPAPI under the current user, with restricted file ACLs. Persistent records and the filtered `protocol.log` are in `%LOCALAPPDATA%/watch-companion`.

The earlier WinRT discovery/BLE transport remains in `crates/watch-transport-windows` for diagnostics; it is not the full-pairing backend used by the Windows FFI.

### Windows launch and controller recovery commands

From the project root in PowerShell, after building:

```powershell
.\tools\run_windows_companion.ps1 -Check
.\tools\run_windows_companion.ps1
```

The first command reports controller IDs/services and driver signature; the second starts the controller-selection/UAC flow. For a specific controller, copy its full ID from `-Check` into the prompt:

```powershell
$watchControllerId = Read-Host 'Controller InstanceId from -Check'
.\tools\run_windows_companion.ps1 -InstanceId $watchControllerId -NonInteractive
```

If scripts are blocked, launch only this invocation with a process-local policy:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\run_windows_companion.ps1
```

After closing Companion, wait for the supervisor to restore the controller:

```powershell
Get-PnpDevice -PresentOnly -InstanceId $watchControllerId
Get-PnpDeviceProperty -InstanceId $watchControllerId -KeyName DEVPKEY_Device_Service
Get-ChildItem "$env:LOCALAPPDATA\watch-companion\controller-leases" -Filter restored -Recurse
```

For a controller originally using the Windows Bluetooth stack, its service should return to `BTHUSB`; inspect the `restored` marker in the matching lease directory. If driver restoration was interrupted, retain that lease's `original.json` and start a recovery session with the same controller:

```powershell
$watchRecoveryRecord = Read-Host 'Full path to the matching lease original.json'
.\tools\run_windows_companion.ps1 -InstanceId $watchControllerId -RecoveryRecord $watchRecoveryRecord
```

This launcher has no restore-only switch: it starts Companion with the saved restoration information. Close the window and wait for restoration, then repeat the service check. The record must belong to that exact controller.

---

## macOS discovery build

After host/SDK preparation, from the project root:

```sh
rustup target add aarch64-apple-darwin
python3 tools/build.py macos
codesign --verify --deep --strict apple-watch-companion/build/macos/Build/Products/Release/apple_watch_companion.app
open apple-watch-companion/build/macos/Build/Products/Release/apple_watch_companion.app
```

On an Intel Mac use `x86_64-apple-darwin` instead. Allow Bluetooth access when macOS requests it; select **Scan / Find a Watch** in Companion. Expected result is an observed BLE device list. A missing permission can be corrected in **System Settings → Privacy & Security → Bluetooth**. `codesign` verifies the local app signature; it does not establish Developer ID notarization. Full Watch pairing, activation, and operational IDS remain unavailable on macOS; see [macOS transport findings](MACOS_PAIRING_TRANSPORT_FINDINGS.md).

---

## Update, backup, and rollback

### Watch software updates (Android / Linux / Windows)

Open **My Watch → General → Software Update** with an active, authenticated pair. **Check Again** requests the Watch's native Apple catalog scan; **Refresh Status** queries its manager. Available versions are chosen by the Watch for its model, board, and companion compatibility, rather than by a hardcoded firmware URL. Review any agreement (including OTA Terms display & acceptance) and enter any required passcode on the Watch itself. **Download and Prepare** and **Install Update** send native commands using the current Watch descriptor; installation requires a separate confirmation.

Keep the Watch on its charger (at least 50% battery), on Wi-Fi, and near the companion. The native updater owns signatures, admission checks, download resume, and installation. After reconnect, only an authenticated Hello reporting the target build confirms completion; an IDS ACK or pre-reboot `UpdateInstalled` state cannot do so. An ambiguous installation request is not automatically resent. Finish on the Watch if its status still shows prepared after such a request. The app never restores an IPSW over Bluetooth or bypasses Apple signing. End-to-end physical OTA install acceptance remains pending; the watchOS 26.2 Watch protocol uses the legacy profile, so a compatible intermediate update may be needed before watchOS 27 is offered. macOS OTA is not available.

### Companion application updates

First use **Disconnect / stop setup** in Companion, wait for HAL/HCI worker shutdown, and close the app. On Windows also wait for driver restoration before replacing the bundle. Keep pairing records; updating an app does not require resetting the Watch or choosing Unpair.

### Linux: keep the state and complete bundle together

From the existing project's root, after stopping the app:

```sh
watch_state="${XDG_STATE_HOME:-$HOME/.local/state}/watch-companion"
watch_backup="$HOME/watch-companion-backups/$(date +%Y%m%d-%H%M%S)"
install -d -m 700 "$watch_backup"
cp -a "$watch_state" "$watch_backup/state"
cp -a apple-watch-companion/build/linux/x64/release/bundle "$watch_backup/bundle"
git status --short
git pull --ff-only
(cd apple-watch-companion && flutter pub get --enforce-lockfile)
(cd apple-watch-bridge && ./gradlew :core:desktopRuntime)
python3 tools/build.py linux
python3 tools/install_linux.py apple-watch-companion/build/linux/x64/release/bundle
./apple-watch-companion/build/linux/x64/release/bundle/apple_watch_companion
```

Stop before pulling if `git status` lists local changes. Adjust the bundle path for ARM64. Expected: the saved pair is available and resumes without another PIN. For rollback, stop the app again and install/run the preserved whole bundle:

```sh
python3 tools/install_linux.py "$watch_backup/bundle"
"$watch_backup/bundle/apple_watch_companion"
```

If the new version changed state incompatibly, with all workers stopped preserve that state and restore the matching backup first:

```sh
mv "$watch_state" "$watch_backup/state-after-update"
cp -a "$watch_backup/state" "$watch_state"
```

### Windows: same user, saved DPAPI state and whole bundle

In PowerShell, after closing the app and restoring the driver:

```powershell
$watchBackup = Join-Path $env:USERPROFILE ('watch-companion-backups\' + (Get-Date -Format yyyyMMdd-HHmmss))
$watchState = Join-Path $env:LOCALAPPDATA 'watch-companion'
New-Item -ItemType Directory -Path $watchBackup | Out-Null
Copy-Item -LiteralPath $watchState -Destination (Join-Path $watchBackup 'state') -Recurse
Copy-Item -LiteralPath 'apple-watch-companion\build\windows\x64\runner\Release' -Destination (Join-Path $watchBackup 'bundle') -Recurse
git status --short
git pull --ff-only
Push-Location apple-watch-companion
flutter pub get --enforce-lockfile
Pop-Location
python tools/build.py windows
.\tools\run_windows_companion.ps1
```

Keep the backup private, on this Windows installation and under the same account; DPAPI records are not a portable pairing export. To run the previous version:

```powershell
.\tools\run_windows_companion.ps1 -Bundle (Join-Path $watchBackup 'bundle')
```

If state rollback is required, first close the app and wait for the supervisor, then preserve the new state and restore the matching backup:

```powershell
Move-Item -LiteralPath $watchState -Destination (Join-Path $watchBackup 'state-after-update')
Copy-Item -LiteralPath (Join-Path $watchBackup 'state') -Destination $watchState -Recurse
```

### Android and macOS updates

Android: stop the session, build a matching-signature pair of APKs, and repeat the [two `adb install -r` commands](#android-installation-and-first-run). Keep the installed signing key and package IDs. `allowBackup=false` means ordinary `adb backup` does not provide a pair backup. A lower release `versionCode` can be rejected; uninstalling/clearing app data to force a downgrade destroys the saved pair. Update the Magisk/KernelSU module's embedded APK too when changing its base version.

macOS: quit the app before rebuilding. Keep a copy of the whole old `.app`, then rebuild/verify/open using the [macOS commands](#macos-discovery-build):

```sh
watch_mac_app=apple-watch-companion/build/macos/Build/Products/Release/apple_watch_companion.app
watch_mac_backup="$HOME/watch-companion-backups/$(date +%Y%m%d-%H%M%S)/apple_watch_companion.app"
mkdir -p "$(dirname "$watch_mac_backup")"
ditto "$watch_mac_app" "$watch_mac_backup"
python3 tools/build.py macos
open "$watch_mac_app"
```

To run the old build, quit the new app and use `open "$watch_mac_backup"`. On any platform a saved backup cannot restore a pair after the Watch itself has been reset or paired elsewhere.
