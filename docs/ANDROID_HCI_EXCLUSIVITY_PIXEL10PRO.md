# Built-in HCI is single-owner on the Pixel 10 Pro: measurements for the coexistence question — 2026-11-29

`docs/NO_ROOT_USB.md` states in its comparison table that the root HAL path requires
stock Bluetooth to be **OFF**. A user asked whether that is a hardware limit or a
project limit. On our device it is exactly what that table says, and the two
interfaces that might have avoided it are not available.

Host: Pixel 10 Pro, GrapheneOS (kernel and system source available, built locally),
root `app_process` client. Watch: Watch7,13 / 23S620, paired directly.

## What the device actually exposes

`su 0 service list` on this build:

```text
26  android.hardware.bluetooth.IBluetoothHci/default:            [IBluetoothHci]
27  android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory/default
28  android.hardware.bluetooth.finder.IBluetoothFinder/default
29  android.hardware.bluetooth.lmp_event.IBluetoothLmpEvent/default
30  android.hardware.bluetooth.offload.leaudio.IHciProxy/default
```

and `/vendor/etc/vintf/manifest.xml` declares `IBluetoothHci/default` with
`format="aidl"`. There is **no `android.hardware.bluetooth@1.x` service**, so the
HIDL fallback added in `6945ebbf` (`HidlBluetoothController`,
`android.hardware.bluetooth@1.0::IBluetoothHci`) never engages on this phone; the
AIDL branch is the only one that runs. It is still correct for older devices, and
this note only bounds where it applies.

Android's own interface offers no sharing hook either:
`bluetooth/aidl/android/hardware/bluetooth/IBluetoothHci.aidl` in AOSP declares
exactly `close`, `initialize`, `sendAclData`, `sendHciCommand`, `sendIsoData`,
`sendScoData` under `@VintfStability`. Our vendored copy
(`apple-watch-bridge/hal/src/main/hal_aidl/android/hardware/bluetooth/IBluetoothHci.aidl`)
matches it. There is no `arbitrate*`/lease method to call, so a client cannot ask the
HAL to share the controller with the system stack. (We had previously assumed our
copy was missing such methods; it is not.)

`android.hardware.bluetooth.offload.leaudio.IHciProxy/default` does exist on this
device. It is an HCI proxy in principle, and we have not attempted to use it; it is
recorded here only because it is the one HCI-adjacent interface that is not
single-owner by the same argument.

## What our side enforces

`RootBluetoothHalHost` takes a whole-process lease
(`/data/local/tmp/apple-watch-bridge-hal.lock`), refuses to start unless
`requireStockBluetoothOff()` passes, then holds the `IBluetoothHci` binder for the
session. While the Watch link is up the stock stack has no controller, so earbuds,
car kits and wearables are unusable. That is our own gate, not a Watch requirement,
and it is the same behavior the comparison table documents.

## Routes, measured to date

| Route | Stock Bluetooth during the Watch link | Status here |
| --- | --- | --- |
| Root AIDL HAL (default Android path) | unusable | what we run today |
| No-root USB-OTG HCI (`1f95b528`, `docs/NO_ROOT_USB.md`) | untouched | portable to our tree, needs an RTL8761BU-class dongle we do not own |
| Share the built-in HAL through the HAL interface | n/a | no such method exists (see above) |
| Change the phone's own Bluetooth stack | would be the only built-in-radio answer | untried; source available on this device, cost unknown |

Porting the USB path onto our fork is mechanical rather than structural: 21 of its
27 files are new (`UsbBluetoothController`, `UsbHciProtocolHost`,
`UsbHciHostService`, `UsbHostProcess`, `UsbBluetoothAccess`,
`RealtekFirmwareLoader`, `res/xml/usb_bluetooth_filter.xml`, `assets/rtl_bt/*`),
`UsbBluetoothController` implements the same `BluetoothController` abstraction our
`HalTransportSession` consumes, and only the selection branches in
`BridgeSetupEngine`/`OperationalWatchService` need hand-editing. Two caveats for
this repository: our `BluetoothController` is still package-private, and
`UsbHciProtocolHost` as committed references pairing-strategy fields that only
exist after the refactor.

## Request

For users who need Bluetooth and the Watch at the same time, the only route that
exists today is a second radio. If you agree, the Android setup documentation could
name the USB-OTG configuration as the coexistence path instead of treating the root
HAL path as the only Android option, so the requirement is visible before someone
buys a Watch and a Pixel for this project.
