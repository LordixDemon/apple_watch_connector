# WatchConnectivity (`wcd`) & Hardened Plugin SDK

This document specifies the **Phase M5 (`G18.connectivity`)** `WatchConnectivity` subsystem and isolated third-party plugin SDK across **Android**, **Linux**, and **Windows**.

---

## 1. Architecture Overview

```text
  Apple Watch (watchOS wcd)
      │
      │  IDS SocketPair over Bluetooth LE / ERTM / Lowpan / TCP
      │  • Class C: com.apple.private.alloy.watchconnectivity
      │             + raw subService wire topic (e.g. "com.example.MyApp")
      │             + COMMAND_RESOURCE_TRANSFER (0x16) for transferFile / transferUserInfo
      │  • Class D: com.apple.private.alloy.watchconnectivity.classd
      │             (FirstUnlock* types 10..12, PairedSyncComplications* types 15..16)
      ▼
  Protocol Runtime (WatchConnectivitySession + PizBuf/LZ4 + 13 WCDProto* schemas)
      │
      ├── Raw HAL stdin queue: ProtocolHost.WC_OUTBOUND_COMMANDS (64 slots, isolated from
      │   32-slot outboundAppMessages; drained <= 4 cmds/tick):
      │     WC_SET_ALLOWLIST:<csv>
      │     WC_SEND_STAGED:<uuid>:<sha256>
      │     WC_CANCEL_TRANSFER:<uuid>
      │
      ├── Stdout state snapshots (intercepted before logs & journal):
      │     BRIDGE_WC_V1:<json> -> DESKTOP_WC_V1:<json>   (<= 32 KiB)
      │
      └── Stdout real-time plugin events (NEVER logged or stored in journal):
            BRIDGE_WC_EVENT_V1:<json> -> DESKTOP_WC_EVENT_V1:<json> (<= 128 KiB)
                 │
                 ├── Android: WatchConnectivityPluginService (exported Messenger + PFD)
                 │            strictly isolated from CompanionBridgeService (COMPANION_IPC)
                 │
                 └── Desktop: WatchConnectivityService (multi-client JSON-lines IPC)
                              • Linux:   $XDG_RUNTIME_DIR/watch-companion/wc.sock (0700/0600)
                              • Windows: \\.\pipe\watch-companion-wc-<SID> (SDDL DACL)
                              strictly isolated from control.sock (CONTROL_SOCKET_METHODS)
```

---

## 2. Security Model & Isolation Invariants

1. **Zero privilege escalation on owner channels:**
   - Android `CompanionBridgeService` retains its `COMPANION_IPC` signature permission untouched. Third-party apps NEVER bind to `CompanionBridgeService`.
   - Desktop `control.sock` (`CONTROL_SOCKET_METHODS`) NEVER exposes any WatchConnectivity management or plugin methods. Owner management (`getWatchConnectivityState`, `approveWatchConnectivityPlugin`, `revokeWatchConnectivityPlugin`, `rotateWatchConnectivityToken`) is FFI-only on Desktop and `COMPANION_IPC`-only on Android.
2. **Apple system namespace hard-blocked:**
   - Every layer (Java, Rust, Kotlin, Flutter) enforces strict reverse-DNS WatchKit bundle IDs (`^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$`, `<= 180` chars) and **hard-rejects** `com.apple` and `com.apple.*` (case-insensitive).
   - Unapproved inbound `WCDProtoMessageRequest` frames receive `WCDProtoMessageResponse(errorCode = 7018 CompanionAppNotInstalled)`.
   - Unapproved inbound `0x16` resource transfers are wiped and dropped in memory **without writing to disk** (`0x03` cancel reason `3`).
3. **Strict lane class enforcement & single `AppAck`:**
   - `com.apple.private.alloy.watchconnectivity` and all WC `subService` topics require **Class C**.
   - `com.apple.private.alloy.watchconnectivity.classd` requires **Class D**. Cross-class frames are rejected.
   - Automatic `COMMAND_APP_ACK (0x07)` is suppressed for WC topics; `WatchConnectivitySession` emits a single `AppAck` only when `(flags & FLAG_WANTS_APP_ACK) != 0`.
4. **Android caller authentication (`WatchConnectivityPluginService`):**
   - Checks `msg.sendingUid > 0 && msg.sendingUid != Process.myUid()` and rate-limits unknown UIDs **before** calling `msg.getData()`.
   - Resolves exact single-package `getPackagesForUid(uid)` → API 33 `PackageInfoFlags.of(GET_SIGNING_CERTIFICATES)` → fail-closed `SigningInfo` (rejects `hasMultipleSigners()`, pins `apkContentsSigners[0]` SHA-256 hex).
   - File descriptors are extracted via typed `getParcelable("fileDescriptor", ParcelFileDescriptor.class)`, checked with `Os.fstat` (`S_ISREG`, `0..=16 MiB`), and streamed into `0600` `<filesDir>/wc-staging/` with TOCTOU byte counting.
   - In Android root HAL mode, inbound files written by UID 0 under `<filesDir>/wc-resources/<pairId>/` are `chown`/`chmod 0600` + `restorecon` prepared so the app-UID plugin service can open read-only `ParcelFileDescriptor`s cleanly.
5. **Desktop caller authentication (`wc.sock` / Windows Named Pipe):**
   - Tokens are 256-bit (32-byte, 64 lowercase hex) generated strictly via `getrandom::getrandom`.
   - `<state_dir>/wc/bindings.json` (`0700`/`0600`) stores **only `tokenSha256`** — plaintext `clientToken` is displayed once in the Companion dialog and never persisted.
   - Verification uses `subtle::ConstantTimeEq` over SHA-256 digests and wipes plaintext buffers with `zeroize::Zeroize`.
   - Windows Named Pipe uses `FILE_FLAG_OVERLAPPED`, `FILE_FLAG_FIRST_PIPE_INSTANCE` (blocking local pipe squatting), `PIPE_REJECT_REMOTE_CLIENTS`, and a current-user-only SDDL DACL `D:P(A;;GA;;;<USER_SID>)`.
   - Each authenticated client is pinned to its bound `(pairId, watchAppBundleId)` — clients cannot spoof `communicationId`, are limited to **20 ops / 10 s**, and have a **32-event** bounded outbound queue (stalled subscribers are disconnected cleanly).
6. **Lifecycle data safety:**
   - **Transient reconnect (`reap()`) & normal exit (`Drop`):** clears ephemeral `wc-staging/` and live state while **preserving** persisted `wc/bindings.json` (and re-sending `WC_SET_ALLOWLIST:` automatically on reconnect).
   - **Unpair / pair-ID change:** immediately disconnects live plugin clients, revokes all bindings, and deletes `wc/`, `wc-staging/`, and `wc-resources/`.

---

## 3. Wire Formats & Payload Limits

### 3.1 `PizBuf` + Raw `LZ4` Codec & JSON Sentinels
Dictionary payloads (`sendMessage`, `updateApplicationContext`, `transferUserInfo`, `transferFile` metadata) use watchOS `PizBuf` binary encoding wrapped in a 1-byte (or 2-byte when `r >= 15`) raw LZ4 block header (`0x00` uncompressed, `0x01..0x0e` or `0x0f <r>` LZ4 compressed; falls back to `0x00` when `rawLen > 256 * compLen`).

When bridging between JSON and Apple plist types:
- Standard JSON `boolean`, `number`, `string`, `array`, and `object` map natively (`null` is rejected per Apple plist rules).
- Binary `NSData` uses the exact 2-key sentinel: `{"$wcType":"data","b64":"<standard-base64>"}`.
- `NSDate` uses the exact 2-key sentinel: `{"$wcType":"date","epochMs":<int64-unix-ms>}` (converted to/from little-endian `float64` `CFAbsoluteTime` with `+978307200.0`).

### 3.2 `WCDProto*` Message Types (All `isResponse = false`)

| `IDSProtobuf.type` | Schema | Class | Priority | Channel / Role | Max Payload |
|---:|---|---|---:|---|---|
| `1` | `WCDProtoMessageRequest` | C | 200 | `sendMessage` / `sendMessageData` (`expiry = now + 15s`) | 64 KiB |
| `2` | `WCDProtoMessageResponse` | C | 200 | Reply (`PeerResponseIdentifier = reqId`) | 64 KiB |
| `3` | `WCDProtoApplicationContext` | C | 200 | `updateApplicationContext` (coalesced latest) | 256 KiB |
| `4` | `WCDProtoDaemonStartedUp` | C | 300 | Watch `wcd` daemon startup notice | — |
| `5` | `WCDProtoDaemonClientsInformation` | C | 300 | Bidirectional active/approved client list (`bplist00` `NSArray<String>`) | — |
| `9` | `WCDProtoUserInfoTransfer` | C | 200 | `transferCurrentComplicationUserInfo` | 64 KiB |
| `10` | `WCDProtoFirstUnlockState` | D | 300 | Watch first-unlock state | — |
| `11` | `WCDProtoFirstUnlockRequest` | D | 200 | Request Watch first-unlock state | — |
| `12` | `WCDProtoFirstUnlockAck` | D | 200 | Acknowledge first-unlock state | — |
| `15` | `WCDProtoPairedSyncComplicationsStarted` | D | 200 | PairedSync complications started | — |
| `16` | `WCDProtoPairedSyncComplicationsStartedAck` | D | 200 | Ack for `type=15` | — |
| `17` | `WCDProtoInstalledAppsChanged` | C | 300 | Companion allowlist / installed apps changed | — |

### 3.3 `COMMAND_RESOURCE_TRANSFER (0x16)` Framing
- **`transferFile`** (Class C, priority `100`, max **16 MiB**): header metadata `{"t": 1, "u"?: PizBuf(fileMeta)}`, sanitized `lastPathComponent`.
- **`transferUserInfo`** (Class C, priority `200`, max **64 KiB**): header metadata `{"t": 2}`, file payload = serialized `WCDProtoUserInfoTransfer`.
- Frame subtypes: `0x01` first message (`[0x01][bplist00 headerDict]`), `0x00` continuation (`[0x00][BE56 offset][<= 4000 B chunk]`), `0x02` resume (`[0x02][BE56 nextOffset]`), `0x03` cancel (`[0x03][reason u8]`).

---

## 4. Android `Messenger` API (`WatchConnectivityPluginService`)

- **Component:** `dev.applewatchandroid.bridge/.WatchConnectivityPluginService`
- **Binding:** Explicit `ComponentName` only. Set `replyTo` to your client `Messenger`.
- **Mandatory Bundle fields:** Every Client→Service `Bundle` MUST set `"version": 1` (including `MSG_REGISTER`, `MSG_UNREGISTER`, and `MSG_GET_SESSION_STATE`). Include `"watchAppBundleId"` when the APK holds multiple approved bindings (or as a pending-approval hint on `MSG_REGISTER`), and optional `"requestId"` (`1..=128` non-control chars) to correlate `MSG_RESULT` replies.
- **Client → Service Operations (`Message.what`):**
  - `1` (`MSG_REGISTER`): `"version": 1`, optional `"watchAppBundleId"`, optional `"requestId"`. Registers `replyTo` for inbound events. Unapproved callers are recorded in Companion's pending approval queue (`status: "PENDING_APPROVAL"`; never auto-granted). Approved callers receive `MSG_RESULT` (`status: "REGISTERED"`) followed immediately by `MSG_STATE`.
  - `2` (`MSG_UNREGISTER`): `"version": 1`, optional `"watchAppBundleId"`, optional `"requestId"`. Unregisters `replyTo` and returns `MSG_RESULT` (`status: "UNREGISTERED"`, `errorCode: 0`).
  - `3` (`MSG_SEND_MESSAGE`): `"version": 1`, `"payloadJson"` (UTF-8 JSON object `String`, `<= 64 KiB`), optional `"expectsReply"` (`boolean`), optional `"requestId"` (`1..=128` non-control chars).
  - `4` (`MSG_SEND_MESSAGE_DATA`): `"version": 1`, `"payload"` (`byte[]`, `<= 64 KiB`), optional `"expectsReply"` (`boolean`), optional `"requestId"`.
  - `5` (`MSG_REPLY_MESSAGE`): `"version": 1`, `"replyToRequestId"` (required `1..=128` non-control chars), optional `"errorCode"` (`int`, `0` or `7001..=7019`, default `0`), optional `"dictionaryMessage"` (`boolean`, default `true`), plus when `errorCode == 0`: `"payloadJson"` (`String`, `<= 64 KiB`) if `dictionaryMessage == true` or `"payload"` (`byte[]`, `<= 64 KiB`) if `dictionaryMessage == false`.
  - `6` (`MSG_UPDATE_APPLICATION_CONTEXT`): `"version": 1`, `"payloadJson"` (UTF-8 JSON object `String`, `<= 256 KiB`).
  - `7` (`MSG_TRANSFER_USER_INFO`): `"version": 1`, `"payloadJson"` (UTF-8 JSON object `String`, `<= 64 KiB`).
  - `8` (`MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO`): `"version": 1`, `"payloadJson"` (UTF-8 JSON object `String`, `<= 64 KiB`).
  - `9` (`MSG_TRANSFER_FILE`): `"version": 1`, `"fileDescriptor"` (read-only `ParcelFileDescriptor` to a regular file `<= 16 MiB`), `"fileName"` (`String`), optional `"metadataJson"` (UTF-8 JSON object `String`, `<= 32 KiB`).
  - `10` (`MSG_CANCEL_TRANSFER`): `"version": 1`, `"transferId"` (canonical UUID `String`).
  - `11` (`MSG_GET_SESSION_STATE`): `"version": 1`, optional `"watchAppBundleId"`, optional `"requestId"`. Replies via `MSG_RESULT` with `status: "OK"` and the state fields (`"watchAppBundleId"`, `"connected"`, `"daemonReady"`, `"reachable"`).
- **Service → Client Messages (`Message.what`):**
  - `101` (`MSG_RESULT`): `"version"` (`1`), optional `"requestId"`, `"status"` (`"REGISTERED"`, `"UNREGISTERED"`, `"PENDING_APPROVAL"`, `"UNAUTHORIZED"`, `"QUEUED"`, `"OK"`, `"RATE_LIMITED"`, `"QUEUE_FULL"`, `"NOT_CONNECTED"`, `"REJECTED"`, `"FAILED"`, `"UNAVAILABLE"`), `"errorCode"` (`0` or `7001..=7019`).
  - `102` (`MSG_EVENT`): `"version"` (`1`), `"eventId"` (UUID), `"watchAppBundleId"`, `"channel"`, `"observedAt"` (`long` epoch ms), plus optional `"requestId"`, `"expectsReply"`, `"dictionaryMessage"`, `"payloadJson"` (`String`, when `dictionaryMessage == true`), `"payload"` (`byte[]`, when `dictionaryMessage == false`), `"fileDescriptor"` (read-only `ParcelFileDescriptor` for inbound files or `> 64 KiB` contexts), `"fileName"`, `"sha256"`, `"metadataJson"`, `"reachable"`, `"errorCode"`.
  - `103` (`MSG_STATE`): `"version"` (`1`), `"watchAppBundleId"`, `"connected"` (`boolean`), `"daemonReady"` (`boolean`), `"reachable"` (`boolean`).
- **Rate limit & queue:** 20 ops / 10 s per plugin; 16-slot isolated per-plugin worker queue.
- **Reference client:** [`examples/watchkit-android-bridge-demo/android-client/WatchConnectivityPluginClient.java`](../examples/watchkit-android-bridge-demo/android-client/WatchConnectivityPluginClient.java).

---

## 5. Desktop JSON-Lines IPC API (`wc.sock` & Windows Named Pipe)

- **Linux endpoint:** `$XDG_RUNTIME_DIR/watch-companion/wc.sock` (override via `AW_WC_SOCKET_PATH`).
- **Windows endpoint:** `\\.\pipe\watch-companion-wc-<USER_SID>`.
- **Framing:** Newline-delimited UTF-8 JSON (`\n`), max line length `512 KiB`.

### 5.1 Authentication Handshake (5-second deadline)
First line sent by client MUST be:
```json
{"op":"auth","token":"<64-lowercase-hex-client-token>"}
```
Success response:
```json
{"ok":true,"op":"auth","bindingId":"<uuid>","watchAppBundleId":"com.example.MyApp","pairId":"<uuid>","resourcesDir":"/abs/path/to/wc-resources/<pair-uuid>"}
```
`"resourcesDir"` exposes the canonical `<state_dir>/wc-resources/<pairId>` base directory for inbound file / large-context deliveries (works reliably across Linux, Windows, and custom state-dir overrides).
Failure response (connection closed immediately):
```json
{"ok":false,"error":"UNAUTHORIZED"}
```

### 5.2 Authenticated Request Operations
- `{"op":"ping"}`
- `{"op":"sendMessage","payloadB64":"...","expectsReply":true,"dictionaryMessage":true,"requestId":"<optional-1..128-token>"}`
- `{"op":"sendMessageData","payloadB64":"...","expectsReply":false}`
- `{"op":"replyMessage","requestId":"<1..128-token>","payloadB64":"...","dictionaryMessage":true,"errorCode":0}` (where `"errorCode"`, if present, MUST be an integer `0` or `7001..=7019`)
- `{"op":"updateApplicationContext","payloadB64":"..."}`
- `{"op":"transferUserInfo","payloadB64":"..."}`
- `{"op":"transferCurrentComplicationUserInfo","payloadB64":"..."}`
- `{"op":"transferFile","filePath":"/abs/path/file.bin","fileName":"file.bin","metadataJson":"{\"k\":\"v\"}"}`
- `{"op":"cancelTransfer","transferId":"<uuid>"}`

### 5.3 Real-Time Inbound Events
Events are delivered exclusively to authenticated clients whose `(pairId, watchAppBundleId)` matches the Watch app's `communicationId`:
```json
{
  "version": 1,
  "pair": "<pair-uuid>",
  "epoch": "<epoch-uuid>",
  "eventId": "<uuid>",
  "communicationId": "com.example.MyApp",
  "channel": "message|messageReply|applicationContext|userInfo|complicationUserInfo|file|reachability|transferFinished",
  "requestId": "<uuid>",
  "expectsReply": true,
  "dictionaryMessage": true,
  "payloadB64": "<base64 <= 64 KiB raw>",
  "stagedFilePath": "<relative path under wc-resources/<pairId>/ for files or > 64 KiB contexts>",
  "stagedAbsolutePath": "<canonical absolute path verified on disk inside resourcesDir when stagedFilePath is present>",
  "stagedSha256": "<64-hex>",
  "fileName": "watch-note.txt",
  "metadataB64": "<base64 JSON <= 32 KiB raw>",
  "reachable": true,
  "errorCode": 0,
  "observedAt": 1766720000000
}
```
On transient Watch disconnect, connected clients also receive:
```json
{"event":"reachability","reachable":false,"reason":"watch_disconnected"}
```

---

## 6. `WCErrorDomain` Error Codes (`7001..7019`)

| Code | Name | Meaning |
|---:|---|---|
| `7001` | `WCErrorCodeGenericError` | Generic / unmapped internal error |
| `7002` | `WCErrorCodeSessionNotSupported` | WatchConnectivity session is not supported |
| `7003` | `WCErrorCodeSessionMissingDelegate` | `WCSession.delegate` is not configured |
| `7004` | `WCErrorCodeSessionNotActivated` | `WCSession` has not been activated |
| `7005` | `WCErrorCodeDeviceNotPaired` | No Apple Watch is paired |
| `7006` | `WCErrorCodeWatchAppNotInstalled` | Target WatchKit app is not installed on Watch |
| `7007` | `WCErrorCodeNotReachable` | Counterpart app is not currently reachable |
| `7008` | `WCErrorCodeInvalidParameter` | Malformed argument, invalid bundle ID, or `com.apple.*` rejected |
| `7009` | `WCErrorCodePayloadTooLarge` | Payload exceeds channel limit (64 KiB / 256 KiB / 16 MiB) |
| `7010` | `WCErrorCodePayloadUnsupportedTypes` | Payload contains unsupported plist/JSON value types |
| `7011` | `WCErrorCodeMessageReplyFailed` | Counterpart failed while generating reply |
| `7012` | `WCErrorCodeMessageReplyTimedOut` | Reply did not arrive within the 15-second deadline |
| `7013` | `WCErrorCodeFileAccessDenied` | Source or destination file cannot be accessed |
| `7014` | `WCErrorCodeDeliveryFailed` | Underlying IDS / resource transfer delivery failed |
| `7015` | `WCErrorCodeInsufficientSpace` | Insufficient storage space on Watch or companion |
| `7016` | `WCErrorCodeSessionInactive` | Session transitioned to inactive |
| `7017` | `WCErrorCodeTransferTimedOut` | Background transfer expired before completion |
| `7018` | `WCErrorCodeCompanionAppNotInstalled` | Watch app targeted an unapproved or uninstalled companion plugin |
| `7019` | `WCErrorCodeWatchOnlyApp` | Watch-only app has no companion counterpart |
