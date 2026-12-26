# WatchKit ↔ Android / Desktop `WatchConnectivity` Demo

This example demonstrates end-to-end third-party `WatchConnectivity` (`WCSession`) integration between a signed **watchOS WatchKit app** and either:
- an **Android plugin app** connecting via the isolated `WatchConnectivityPluginService` (`Messenger` + `ParcelFileDescriptor`), or
- a **Linux / Windows desktop plugin** connecting via the authenticated JSON-lines IPC server (`wc.sock` on Linux, per-user Named Pipe on Windows).

For the full protocol specification, security model, and `WCErrorDomain` code reference, see [docs/WATCH_CONNECTIVITY_SDK.md](../../docs/WATCH_CONNECTIVITY_SDK.md).

---

## Directory Layout

- `WatchApp/ContentView.swift` — Minimal watchOS SwiftUI `WCSession` demo exercising `sendMessage`, `updateApplicationContext`, `transferUserInfo`, and `transferFile`.
- `android-client/WatchConnectivityPluginClient.java` — Android `Messenger` + `ParcelFileDescriptor` client for `dev.applewatchandroid.bridge/.WatchConnectivityPluginService`.
- `desktop-client/wc_plugin_demo.py` — Zero-dependency Python 3 client for Linux (`wc.sock`) and Windows (`\\.\pipe\watch-companion-wc-<sid>`).

---

## 1. Build & Install the WatchKit App

1. Create a new watchOS App target in Xcode with a third-party reverse-DNS bundle identifier (for example `com.example.DemoWatch` — **`com.apple.*` bundle IDs are strictly forbidden**).
2. Replace the generated `ContentView.swift` with `WatchApp/ContentView.swift`.
3. Archive / export your signed WatchKit `.ipa` and install it onto your paired Apple Watch (using Xcode or **Installed Apps → Install Watch App (.ipa)** in Apple Watch Companion).

---

## 2. Authorize the Plugin in Apple Watch Companion

WatchConnectivity plugins are **deny-by-default** and strictly pair-scoped:

### Option A — Android Plugin
1. Install your Android app containing `WatchConnectivityPluginClient.java` and trigger a connection attempt to `WatchConnectivityPluginService`.
2. Open **Apple Watch Companion → Installed Apps → Plugin Connectivity**.
3. Your Android app appears under **Pending Android Callers** with its verified APK signing certificate SHA-256.
4. Tap **Approve**, confirm the Watch App Bundle ID (e.g. `com.example.DemoWatch`), and submit.

### Option B — Desktop Plugin (Linux / Windows)
1. Open **Apple Watch Companion → Installed Apps → Plugin Connectivity**.
2. Tap **Authorize Plugin**, enter a plugin name (e.g. `Demo Python Plugin`) and the Watch App Bundle ID (`com.example.DemoWatch`).
3. Copy the **One-Time Plugin Token** (64-char hex) and the **Local Plugin Endpoint** shown in the dialog (the plaintext token is never stored and cannot be viewed again; use **Rotate Token** if lost).

---

## 3. Run the Desktop Demo Client

### Linux
```bash
export AW_WC_TOKEN="<64-hex-token-from-companion>"
python3 examples/watchkit-android-bridge-demo/desktop-client/wc_plugin_demo.py \
  --endpoint "${XDG_RUNTIME_DIR}/watch-companion/wc.sock" \
  send-message '{"greeting":"hello from Linux"}' --expects-reply
```

### Windows (PowerShell)
```powershell
$env:AW_WC_TOKEN = "<64-hex-token-from-companion>"
python examples/watchkit-android-bridge-demo/desktop-client/wc_plugin_demo.py `
  --endpoint "\\.\pipe\watch-companion-wc-<YOUR-SID>" `
  send-message '{"greeting":"hello from Windows"}' --expects-reply
```

### Other Subcommands
```bash
# Listen for real-time Watch events (Ctrl+C to exit)
python3 wc_plugin_demo.py listen

# Reply to an inbound Watch sendMessage request
python3 wc_plugin_demo.py reply-message --request-id "<request-id>" --json '{"ack":true}'

# Push latest application context (<= 256 KiB JSON)
python3 wc_plugin_demo.py update-context '{"theme":"amber","stepGoal":10000}'

# Queue background userInfo transfer (<= 64 KiB JSON)
python3 wc_plugin_demo.py transfer-userinfo '{"event":"sync","count":42}'

# Transfer a regular file (<= 16 MiB) with optional JSON metadata
python3 wc_plugin_demo.py transfer-file ./sample.txt --metadata '{"kind":"note"}'
```
