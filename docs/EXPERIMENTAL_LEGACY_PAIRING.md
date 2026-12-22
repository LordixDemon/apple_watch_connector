# Experimental Legacy Apple Watch Pairing (`NRExtensiblePair`, Strategies 1–3)

> **Status:**
> - **Strategy 3 (`NRPairingStrategySequentialDirectIPSec`):** **Live-verified on physical hardware**: `Watch5,11` (Apple Watch SE 1st gen, watchOS 10.3.1 `21S651`, Linux BlueZ host) for 6-digit PIN pairing, Apple activation, IDS/NanoRegistry bootstrap, initial sync, reconnect, and survival across Watch restart; and Apple Watch Series 3 (`Watch3,4` / `n121bap`, watchOS 8.8.1 `19U512`, Linux host) for pairing through activation, paired-sync, watch-face entry, and paired reconnect (see §3). Opt-in via `--experimental-legacy-pairing` or `EXPERIMENTAL_LEGACY_PAIRING_V1:1`.
> - **Strategies 1–2 (`NRPairingStrategySimultaneous`, `NRPairingStrategySequential`):** Experimental / static firmware-derived; early community hardware runs on Series 3 (`Watch3,3` watchOS `6.1` and `Watch3,4` watchOS `5.3 / 16U569`) have reached `IDSBTLink` / Albert HTTP 200 and Activation Lock prompts, while end-to-end activation and setup completion remain work-in-progress.
> - **Non-Linux hosts & full operational services on Strategy 3:** Android/Windows hosts, native `SETUP_COMPLETE` confirmation, and end-to-end notifications/health/watch faces on Strategy 3 remain unverified.

---

## 1. Pairing Strategy Matrix

From iOS `nanoregistryd` (`NRPairingStrategy`):

| Value | Name | Typical watchOS | Transport Sequence |
|---:|---|---|---|
| `1` | `NRPairingStrategySimultaneous` | watchOS 1–3 | No GATT `NANO` write; BLE SMP + `IDSBTLink` (`com.apple.ids`) simultaneously |
| `2` | `NRPairingStrategySequential` | watchOS 3–5 | GATT `NANO` write (`9AA4730F` / `5F6C6A23`) -> BLE SMP -> `IDSBTLink` (`com.apple.ids`) |
| `3` | `NRPairingStrategySequentialDirectIPSec` | watchOS 6–10 (e.g. Series 3–5, SE 1st gen) | GATT `NANO` write -> BLE SMP -> Direct IPsec (`com.apple.terminusLink`) with static 34-byte OOBK PSK -> `NormalLinkPipeSession` + `IDS` |
| `4` | `NRPairingStrategyNetworkRelayPairing` | watchOS 9/10+ | **Production default** (verified on `Watch7,5` / Ultra 2, watchOS 26.x) |

---

## 2. Firmware Provenance & Wire Specification

### 2.1 BLE Advertisements (`NanoRegistry`)
- Primary 128-bit GATT Service UUID (AD Type `0x06`/`0x07`):
  `9AA4730F-B25C-4CC3-B821-C931559FC196` (LE wire: `96 C1 9F 55 31 C9 21 B8 C3 4C 5C B2 0F 73 A4 9A`).
- Local Name (AD Type `0x09`/`0x08`):
  - 8-char format `<5digits><strategyChar><materialChar><sizeChar>` (`'B'`=1, `'C'`=2, `'D'`=3; `'E'`=4 is modern Strategy 4 and excluded from legacy matching).
  - Manual format `"Apple Watch <5digits>"`.
- Service Data `0xFE25` subtype `0x06` with `identifier.pairingStrategy` in `{1, 2, 3}`.
- Unlike Strategy 4, Strategy 3 advertisements carry no `productType`; device identity is pinned from the Watch's first authenticated Class-C NanoRegistry property snapshot (`WatchPairingIdentity.deferredLegacyS3()`, `AppleWatchInitialSetupIdsAdapter.forLegacyS3(...)`).

### 2.2 GATT Control Handshake (`GattAttClient` / `LegacyNanoControlHandshake`)
- Service: `9AA4730F-B25C-4CC3-B821-C931559FC196`
- Pre-control sequence (matching iOS behavior):
  1. Exchange ATT MTU (`DEFAULT_CLIENT_RX_MTU = 185`).
  2. Discover `9AA4730F` service and scan its characteristics (dynamically locating `5F6C6A23` control, `1F9636E6-...` push trigger, and readable metadata characteristic).
  3. Enable Service Changed CCCD (`0x0200` indicate) and write ASCII `"push"` to `1F9636E6-...`.
  4. Write 6-byte control payload `'N' 'A' 'N' 'O' || strategy (1..3) || style (0x01=OOB, 0x02=Passcode)` to `5F6C6A23-8AC8-400E-810B-017134943460` (Write Request `0x12`).

### 2.3 BLE SMP Bonding (`SmpEngine`, `CID 0x0006`)
- **LE Secure Connections (`SC = 1`, watchOS 3–10 / BLE 4.2+):**
  - `Pairing Request` uses `io=0x04` (`KeyboardDisplay`), `auth=0x2D` (`Bond|MITM|SC|CT2`), `initKeys=respKeys=0x0B` (`EncKey|IdKey|LinkKey`).
  - P-256 ECDH public key exchange -> re-send `"push"` trigger to `1F9636E6-...` once the 6-digit PIN is obtained -> 20-round bit-by-bit Passkey Entry `f4`/`f5`/`f6` -> `HCI_LE_Start_Encryption` -> Identity Key distribution (`IdInfo` + `IdAddr`).
- **LE Legacy Pairing (`SC = 0`, BLE 4.0/4.1 fallback):**
  - `c1`/`s1` TK commitment -> `STK` encryption -> distributed `0x06` LTK / `0x07` EDIV+Rand / `0x08` IRK / `0x09` Identity Address.

### 2.4 Post-SMP `BT_CL` Handoff (`BtClControlPlane`)
- **Pre-SMP (Strategy 3):** Exchange `VERSION_INFO` (`0x00001533` features) and register `wp.nearby` (`0x0004`, best-effort) on fixed `CID 0x003a`.
- **Post-SMP (Strategy 3):**
  - Register `com.apple.terminusLink` (`0x0002`), `com.apple.terminusPairing` (`0x0001`), and `com.apple.ids` (`0x0003`) via `REMOTE_SERVICES` (or `SERVICE_ADDED` + `0x90` pipe capability exchange on encrypted reconnect in `PairedWatchReconnectFlow`).
- **Strategies 1–2 (`com.apple.ids`, `0x0003`, `IDSBTLink`):**
  - 1-byte (`<= 127`) / 2-byte (`0x8000 | len`) big-endian length-prefixed frames bridged into `IdsUtunSession`.

---

## 3. Strategy 3 Direct IPsec & IDS Lifecycle

Implemented across `LegacyOobkIkeHandshake`, `LegacyS3PipeSession`, `LegacyTerminusIkeCodec`, `LegacyTerminusPskAuth`, `NormalLinkPipeSession`, and `OrdinaryClassDSession`:

1. **`NRLinkBluetoothPrelude` (`com.apple.terminusLink`):**
   - Exchanges 35/33-byte `TERMINUS` preludes over L2CAP ERTM (`localUuid[0] = 0xFF` to deterministically elect `LocalRole.RESPONDER` so the Watch initiates IKEv2).
   - Fresh pairing negotiates `PAIR_WITH_OOB_KEY_OR_IDS_KEYS (12)` / `PAIR_WITH_OOB_KEY (10)`; reconnect negotiates `HAS_COMPLETED_PAIRING`.
2. **5-SA Multi-Session IKEv2 Bringup (`LegacyS3PipeSession`):**
   - **Session 1 (Pairing SA):** Watch initiates `IKE_SA_INIT` (AES-GCM-256, PRF-SHA2-512, X448) and `IKE_AUTH` (`IDi/IDr = "com.apple.networkrelay.companionlink.pairing.oobk"`). Authenticated via RFC 7296 §2.15 shared-key MIC using the fixed 34-byte US-ASCII OOBK PSK **`"Apple Watch Pairing Bluetooth PIN!"`** (`LegacyTerminusPskAuth`).
   - Subsequent `INFORMATIONAL` (`msgId=2`) exchanges `0xC4EB`/`0xC4EC`/`0xC4ED`/`0xC4AF` (identity & Class D/C 64-byte public keys), `0xBDDC` (version), `0xBDDD` (name), `0xBDDE` (build), `0xBE3D`, `0xC8C9`, `0xC0D9`, and `0xBDDB` (33-byte Watch prelude).
   - **Sessions 2–5 (Class D / Class C SAs):** Watch initiates `IKE_SA_INIT` + `IKE_AUTH` (no `IKE_INTERMEDIATE`) using `OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(...)` and `ResponderProfile.createLegacyS3(...)`. Note that Watch may open and supersede an earlier Class-D SA (`replaceLegacyS3Sa`) before settling on the active Class-D and Class-C Child SAs and ESP sessions.
3. **NormalLink & IDS Handoff (`NormalLinkPipeSession.resumePreEstablishedLegacyS3`):**
   - Hands active ERTM state, Class D/C IKEv2 keys, ESP sessions, and buffered PDUs into `NormalLinkPipeSession` + `ModernIdsSessionRunner`.
   - Because Strategy 3 has no `IKE_INTERMEDIATE`, Watch `INFORMATIONAL` requests start at `msgId=2` and step through `3, 4, 5`; Strategy 4's `msgId=3` metadata-retransmission check is bypassed when `legacyS3` is true (`OrdinaryClassDSession`).
   - On `ids-control-channel` simultaneous open (`IdsServiceConnectorCoordinator.yieldSimultaneousOpen`), the companion uses the smallest valid UUID prefix (`00 00 00 01`) so the Watch's connection wins.
   - `CompanionProtocolProfile.IOS_LEGACY_S3` (`minimum=17`, `maximum=26`, `serviceMinimum=17`) handles legacy `pairingVersion` values (`17..21`).
   - `AppleWatchInitialSetupIdsAdapter` sends the phone NanoRegistry property snapshot on Check ACK even if Watch properties arrived first (`!snapshotSent`).

### watchOS 6–8 Legacy S3 IDS service connector

- The verified watchOS 10.3.1 (`21S651`) path uses the **Class-D cloud
  connector** for `ids-control-channel` on port 61315 and queues the signed
  NWSC request in a TCP Fast Open SYN.
- watchOS 6–8 builds (`17*`, `18*`, `19*`, e.g. watchOS 8.8.1 `19U512`) are
  configured to use the **Class-C** control route and to send the NWSC request
  only after the ordinary TCP three-way handshake. This follows the open
  WatchWitch implementation, which connects to the remote Class-C address on
  61315 and writes the NWSC request after `connect()`. These builds also use
  uncompressed NetworkRelay IPv6 framing (type 2) instead of the newer
  known-header compressed types.
- **Verified on** Apple Watch Series 3, watchOS 8.8.1 (`19U512`, `Watch3,4` /
  `n121bap`), Linux host: pairing completes (bond → IKE/IPsec → Class C/D →
  IDS → activation → paired-sync), OOBE enters the watch face, and paired
  reconnect resumes via `PAIRED NORMAL PIPE RESUMED`.
- **Deferred control barrier:** on watchOS 6–8, the `ids-control-channel` SYN
  is deferred until LinkDirector has been acknowledged both ways **and** the
  Watch's Class-A identity `IKE_AUTH` has been answered; the Watch RSTs an
  early SYN to :61315 before its IDS listener exists. The Class-A wait is
  bounded: once LinkDirector is acknowledged, the control SYN is released
  after 15 s even if no Class-A request arrives, and builds without local
  Class-A keys (pre-Class-A snapshots) skip the deferral entirely.
- The runtime logs the active compatibility path at IDS attach.

---

## 4. Software Update Terms & Diagnostics

- `watch_core::update::Observation` accepts `termsAvailable`, `termsRequests`, `errorDomain`, and `errorDiagnostic`.
- On Linux, when terms are available and unaccepted, the protocol host writes the agreement text to `$XDG_STATE_HOME/watch-companion/watch-update-terms-<build>.txt`, and Companion's `SoftwareUpdateScreen` presents **Read Terms and Conditions** before sending `acceptSoftwareUpdateTerms` (`UPDATE_TERMS:<build>`).
- `SoftwareUpdateCodec.describe(...)` logs nested `NSError` domains, codes, and safe diagnostic keys (`Description`, `Reason`, `RecoverySuggestion`, `Failure`, `Stage`, `Phase`, `Step`) while redacting device identifiers.

---

## 5. How to Enable (Strictly Opt-In)

Modern Strategy 4 behavior is untouched unless one of these explicit opt-ins is supplied:

- **Android HAL CLI:** pass `--experimental-legacy-pairing` alongside `--acknowledge-target CPH2653`.
- **Linux / Windows host CLI:** `... pair --experimental-legacy-pairing`.
- **Interactive stdin control:** send `EXPERIMENTAL_LEGACY_PAIRING_V1:1` before starting discovery (`EXPERIMENTAL_LEGACY_PAIRING_V1:0` disables it).
- When prompted (`LEGACY_PIN_PROMPT_V1:`), supply the 6-digit Watch passcode via `PIN:XXXXXX`.

---

## 6. Extension Points for Physical Hardware Contributors

1. **Native `SETUP_COMPLETE` on Strategy 3:**
   - Live `Watch5,11` pairing reaches `ACTIVATION_CONFIRMED` and survives reconnect/restart, but `isSetup=true` / Watch-side `com.apple.pairedsync` completion were not yet observed before owner confirmation.
2. **Strategies 1–2 (`IDSBTLink`):**
   - `IdsUtunSession` and `IdsBtLinkTransport` implement the `com.apple.ids` (`0x0003`) UTun TCP/IDS/NanoRegistry session; physical hardware testing on watchOS 1–5 is still needed.
3. **Strategy 3 on Android / Windows & Operational Services:**
   - Capture `protocol.log` on Android/Windows hosts and verify notifications, Health sync, and Watch faces end-to-end on Strategy 3 hardware.
