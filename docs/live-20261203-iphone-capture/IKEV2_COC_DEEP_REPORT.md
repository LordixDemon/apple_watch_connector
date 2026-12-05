# Deep Verification Report: iPhone 11 (iOS 27 / 24A435) vs. `Watch5,11` (21S651) Pairing & IKEv2 Capture

**Date:** 2026-12-03  
**Capture Sources:** iPhone 11 (iOS 27 / `24A435`) sysdiagnose Bluetooth `.pklg` captures (archives not committed).

**Decoder Script Added:** [`tools/pklg_decode/ike_coc.py`](../../tools/pklg_decode/ike_coc.py) (stdlib-only Python; never logs or prints key material, PINs, LTKs, IRKs, DHKeys, nonces, or ciphertext).

---

## 1. Executive Summary & Corrections to `RESULT.md`

Running full L2CAP signaling, `BT_CL` multiplexer, and RFC 7296 IKEv2 cleartext-envelope parsing across the captured `.pklg` files resolves every open transport/direction question from [`RESULT.md`](RESULT.md):

1. **Dynamic CIDs on the Watch pairing handle (`0x04d`) are NOT negotiated over Bluetooth SIG `CID 0x0005`.**
   - `CID 0x0005` (`L2CAP_LE_CREDIT_BASED_CONNECTION_REQ`/`_RSP`, `SPSM 0x0081`) appears in the capture on handles `0x042`, `0x045`, `0x047`, and `0x049`, which belong to an unrelated paired Mac (`<bt-address>`), **not** the Apple Watch.
   - On the Watch pairing handle `0x04d`, dynamic channels are opened over **Apple's proprietary `BT_CL` (`CBScalablePipe`) multiplexer on fixed `CID 0x003a`**.
   - `0x003a` authoritatively assigns `com.apple.terminusLink` (`svc_id = 0x000a`) to **`RX = 0x1714` (Watch -> iPhone)** and **`TX = 0x2b0f` (iPhone -> Watch)** (active records `16979..21381`), and `com.apple.terminusLink.urgent` (`svc_id = 0x000b`) to **`RX = 0x1815` / `TX = 0x2c10`** (`17252..21383`).

2. **The Watch (`RX`) is the IKEv2 Initiator for ALL 5 IKEv2 sessions; the iPhone (`TX`) is the Responder.**
   - This **corrects the tentative hypothesis in [`RESULT.md`](RESULT.md) §10**, which suspected the iPhone initiated `IKE_SA_INIT` based on ad-hoc marker scanning.
   - Full RFC 7296 header parsing confirms all 5 `IKE_SA_INIT` requests (`exchange_type=34`, `flags=0x08` -> `I=1, R=0`, `msg_id=0`, `responder_spi=0`) arrive on **`RX` (`cid=0x1714`, Watch -> iPhone)**, and all 5 `IKE_SA_INIT` responses (`flags=0x20` -> `I=0, R=1`, `msg_id=0`, non-zero `responder_spi`) are sent on **`TX` (`cid=0x2b0f`, iPhone -> Watch)**.

3. **There are 5 parallel IKEv2 sessions on `terminusLink` (not 1):**
   - **Session 1 (`ispi=<spi-1>`)**: The **OOBK pairing session**. Watch sends `IKE_SA_INIT` (`260 B`) and `IKE_AUTH` (`SK(427)` — exact byte-for-byte length match with what `Watch5,11` sends to Linux); iPhone responds with `IKE_SA_INIT` (`250 B`) and `IKE_AUTH` (`SK(878)`, `906 B` total), followed by one `INFORMATIONAL` (`id=2`, `SK(403)` -> `SK(29)`).
   - **Sessions 2–5 (`<spi-2>`, `<spi-3>`, `<spi-4>`, `<spi-5>`)**: Opened immediately after Session 1 `IKE_AUTH`. Cross-checking against `logs/NetworkRelay/companion_link_status_phone.txt` confirms **`<spi-4>` is `ikeSessionClassC`** and **`<spi-5>` is `ikeSessionClassD`** (`IKE_AUTH` `SK(572)` req / `SK(729)` rsp).

4. **No 34-byte payload is sent over ATT (`0x0004`), `CLink` (`0x1411`/`0x280c`), `com.apple.ep`, or `IKE_SA_INIT`:**
   - Every ATT packet on `0x04d` before `IKE_AUTH` is accounted for (`0x0009=0200`, `0x001E=27B`, `0x001B="push"` x2, `0x0020="NANO\x03\x02"`, `0x2A00`).
   - Neither `NRLinkBluetoothPrelude` nor `IKE_SA_INIT` carries a 34-byte `Vendor ID` or `Notify` payload.
   - Decoding the pre-`terminusLink` `CLink` (`svc_id=0x07`) ERTM I-frames (`16799..21267`) proves they carry CoreUtils/Rapport OPACK (`{"_pd": <TLV8>}`) containing `kTLVType_State=M1`, `kTLVType_PublicKey[32]`, `tag=0x19[1]` (`RX`) and `kTLVType_EncryptedData[85]`, `kTLVType_State=M2`, `kTLVType_PublicKey[32]` (`TX`) — i.e., **HAP/Rapport `PairVerify` M1->M2 never completing M3/M4** (expected on an unpaired/erased Watch). `com.apple.ep` (`0x09`) carries 0 payload bytes.
   - On `CID 0x003a`, the **iPhone (`TX`)** registers every service (`REMOTE_SERVICES` `0x01` pre-SMP, `SERVICE_ADDED` `0x05` post-SMP); the Watch (`RX`) only ACKs with `COMMON_SERVICES` (`0x02`).
   - Therefore, the `Out of Band Key: [34]` reported by `terminusd` is NOT transported on the wire over `CLink`; sysdiagnose `uuidtext` templates show `nanoregistryd` calling `CBPairingAgent retrieveOOBDataForPeer:` / `EPOOBKeyGenerator` and `terminusd` logging `Retrieved BTOOBK` / `Plumbed BT OOBK`.

---

## 2. Sysdiagnose Archive Inventory

| Capture | File inside archive | Size | Contents / Scope |
|---|---|---:|---|
| Capture 1 (post-pairing) | `logs/Bluetooth/bluetoothd-hci-2026-12-03_04-52-46.pklg` | 4,999,404 B | `11,963` records; handles `0x00c`, `0x044`, `0x028` (post-pairing bulk traffic, no `0x04d` pairing) |
| | `logs/Bluetooth/bluetoothd-hci-latest.pklg` | 2,443,419 B | `6,301` records; handles `0x00c`, `0x044` |
| | `logs/NetworkRelay/companion_link_status_phone.txt` | 17,891 B | `terminusd` dump; peer `NRDLD[<uuid>]`, `Out of Band Key: [34]` |
| Capture 2 (full pairing) | `logs/Bluetooth/bluetoothd-hci-2026-12-03_05-00-40.pklg` | 4,997,571 B | `12,162` records; `att=0`, `smp=0`, `sig=0` (handles `0x00c`, `0x044`, `0x028`) |
| | **`logs/Bluetooth/bluetoothd-hci-latest.pklg`** | **1,215,585 B** | **`23,183` records; contains the COMPLETE Watch pairing on `0x04d` + offload handles `0x00e`/`0x00f`** |
| | `logs/NetworkRelay/companion_link_status_phone.txt` | 17,808 B | `terminusd` dump; peer `NRDLD[<uuid>]`, `Out of Band Key: [34]`, `ikeSessionClassD`, `ikeSessionClassC` |
| | `logs/Bluetooth/CoreCapture/bluetooth_status.txt` | 1,566 B | Local iPhone MAC `<bt-address>`; Watch identity MAC `<bt-address>` |

---

## 3. Complete `handle 0x04d` & Offload Lifecycle (`05_05_13/.../bluetoothd-hci-latest.pklg`)

### 3.1 Connection, GATT (`0x0004`), and SMP (`0x0006`) Timeline
- **`13711`**: `LE_CONN_COMPLETE` `handle=0x04d`, `status=0`, `role=0` (Central), Watch RPA `<bt-address>` (`peer_type=1`).
- **`13880 / 13900`**: `ATT MTU_REQ` / `MTU_RSP`, `mtu=527`.
- **`13892..13979`**: Bidirectional GATT service discovery + `0x0009` Service Changed CCCD discovery.
- **`13980`**: `TX ATT WRITE_REQ attr=0x0009 val=0200` (Service Changed Indicate). `0x0022` is never written.
- **`14029 / 14035`**: `TX ATT READ_REQ attr=0x001e` -> `27 B` (`Watch5,11`, `pairingVersion=21`).
- **`14036 / 14042`**: `TX ATT WRITE_REQ attr=0x001b val=70757368` (`"push"`) -> `WRITE_RSP`.
- **`14063 / 14080`**: `TX ATT WRITE_REQ attr=0x0020 val=4e414e4f0302` (`"NANO\x03\x02"`) -> `WRITE_RSP`.
- **`14081 / 14087`**: `SMP PairReq` (`io=0x04`, `oob=0x00`, `auth=0x2d`, `maxKey=16`, `initK=0x0b`, `respK=0x0b`) / `PairRsp` (`io=0x00`, `oob=0x00`, `auth=0x0d`, `maxKey=16`, `initK=0x03`, `respK=0x03`).
- **`14088 / 14093`**: `SMP PubKey` exchange (`65 B` each).
- **`14134..14348`**: Bidirectional `ATT READ_BY_TYPE_REQ` (`uuid=0x2A00`, Device Name).
- **`16378..16423`** (~21.3s later, when PIN is entered):
  - `16378`: `TX ATT READ_REQ attr=0x001e` (re-reads Watch metadata `27 B`).
  - `16412`: `TX ATT WRITE_REQ attr=0x001b val=70757368` (`"push"`, second time) -> `16423 WRITE_RSP`.
  - `16413..16637`: 20 rounds of `SMP Confirm` / `SMP Random` + `SMP DHKeyChk`.
- **`16651`**: `EVT ENC_CHANGE` (`handle=0x04d`, `status=0`, `enc=1`).
- **`16654..16657`**: `SMP IdInfo` + `SMP IdAddr` exchanged in both directions (no `EncInfo`/`CentralId`/`SignInfo`, as expected for LE SC with `0x0B`/`0x03`).
- **`16857..16862`**: Post-bond `ATT READ_BY_TYPE_REQ` (`uuid=0x2A00`).
- **`18886 / 18888`**: `RX ATT INDICATE attr=0x0008 val=19002200` (Watch sends GATT Service Changed indication for handle range `0x0019..0x0022`, i.e., removing the `9AA4730F` pairing service after pairing succeeds).
- **`21407`**: `EVT DISCONN handle=0x04d reason=0x13` (Remote User Terminated Connection).

### 3.2 Dynamic Channel Table on `handle 0x04d` (`CID 0x003a` `BT_CL` Multiplexer)

On `0x003a`, opcode `0x01`/`0x05` registers `(svc_id, name)`, `0x02` accepts, `0x03` (`TX`) assigns `rx_cid`, `0x04` (`RX`) assigns `tx_cid`, and `0x06`/`0x07` closes `svc_id`:

| `svc_id` | Service Name | `RX CID` (Watch->iPhone) | `TX CID` (iPhone->Watch) | Open Rec | Close Rec | Traffic Observed (Structure Only) |
|---:|---|---:|---:|---:|---:|---|
| `0x04` | `wp.nearby` | `0x0f0b` | `0x2307` | `13926` | — | `1` RX + `1` TX (`7 B` frame `01050101000000`) |
| `0x01` | `com.apple.BT.TS` | `0x100d` | `0x2408` | `16700` | — | `16708`/`16718` (`35 B` sync init), periodic `4–5 B` probes (`0x11/0x12/0x13/0x14/0x20/0x21`) |
| `0x02` | `CBProxy` | — | — | — | — | Registered at `16659`, not opened by Watch |
| `0x03` | `com.apple.sharing.pautounlock` | `0x110e` | `0x2509` | `16702` | — | Idle |
| `0x05` | `com.apple.BTLEServer.classic` | `0x120f` | `0x260a` | `16703` | — | Idle |
| `0x06` | `wp.continuity` | `0x1310` | `0x270b` | `16714` | — | `16738` TX + `16780` RX (`7 B` frame `01050101000000`) |
| `0x07` | `CLink` | `0x1411` | `0x280c` | `16715` | — | OPACK `{'_pd': TLV8}` Rapport `PairVerify` M1->M2 (`16799..21267`, stalled before M3/M4) |
| `0x08` | `CLinkHP` | `0x1512` | `0x290d` | `16716` | — | Idle |
| `0x09` | `com.apple.ep` | `0x1613` | `0x2a0e` | `16717` | `18887` | Closed at `18885/18887` right before Service Changed indicate |
| **`0x0a`** | **`com.apple.terminusLink`** | **`0x1714`** | **`0x2b0f`** | **`16979`** | **`21381`** | **NRLinkBluetoothPrelude + all 5 IKEv2 SAs + compressed ESP (`0x64/0x65/0x68/0x69`)** |
| **`0x0b`** | **`com.apple.terminusLink.urgent`** | **`0x1815`** | **`0x2c10`** | **`17252`** | **`21383`** | **NRLinkBluetoothPrelude + urgent `ftype=0x03` ESP traffic (`0x72338032`, `0x72338232`, `0x7233c032`, `0x72668032`, `0x7266c232`)** |

Also observed on `0x003a`:
- `16666 TX` / `16674 RX`: `0x90` parameter-negotiation frames (`11 B` each).
- `19247 / 20113 / 20852`: `0x70 / 0x71 / 0x72` pipe-offload control frames coinciding with Apple's secondary `link_type = 240 (0xF0)` ACL handles:
  - `17447..18047`: `handle=0x00e`, Watch identity MAC `<bt-address>`, `link_type=240`, `enc=2`. Carries `0x1714`/`0x2b0f`/`0x1815`/`0x2c10` ESP/data frames (`56/46/28/28` PDUs).
  - `18620..19969`: `handle=0x00f`, Watch identity MAC `<bt-address>`, `link_type=240`, `enc=2`. Carries `0x1714`/`0x2b0f`/`0x1815`/`0x2c10` ESP/data frames (`80/72/96/97` PDUs).

### 3.3 `CID 0x0005` Verification on Other Handles (Paired Mac)
Running `decode_l2cap_signaling_channels` across the full `.pklg` confirmed 4 standard `LE_CREDIT_BASED_CONNECTION_REQ`/`_RSP` (`0x14`/`0x15`) exchanges on `CID 0x0005` — all on an unrelated paired Mac (`<bt-address>`):
- `0x042` (`11045 RX` / `11048 TX`), `0x045` (`11496 TX` / `11549 RX`), `0x047` (`12454 RX` / `12456 TX`), `0x049` (`12733 RX` / `12737 TX`): all negotiated **`SPSM = 0x0081` (129)**, CIDs `0x004a`/`0x004b`, `MTU=1251/2048`, `MPS=1251/2048`, `result=0x0000`.

---

## 4. `terminusLink` Framing, Prelude, and IKEv2 Structural Trace

### 4.1 `BT_CL` Pipe Framing on `0x1714` / `0x2b0f` and `0x1815` / `0x2c10`
- **Prelude:** Starts with `00 00` + `"TERMINUS"` (`17090 TX` `40 B`, `17099 RX` `35 B`; urgent `17305 TX` `40 B`, `17307 RX` `35 B`):
  - iPhone (`TX`): `ver=1`, `state=10 (PAIR_WITH_OOB_KEY)`, `tlvLen=24`, TLVs = `T4(16B UUID)`, `T5(flags=0x0005)` (`FLAG_COMPANION_APL | FLAG_MULTIPLEXED_AS_FOR_NWSC`).
  - Watch (`RX`): `ver=1`, `state=10 (PAIR_WITH_OOB_KEY)`, `tlvLen=19`, TLVs = `T4(16B UUID)` (`T5` omitted).
- **S-frame ACKs:** 2-byte PDUs `[0x01, ack_seq]`.
- **I-frames (`>BBBH` 5-byte header + payload + 2-byte trailing FCS/trailer):**
  - `seq_b`, `ack_b`, `ftype`, `inner_len` (`uint16` BE; `len(pdu) == 5 + inner_len + 2`).
  - `ftype = 0x04`: **IKEv2 Point-to-Point** (cleartext 28B IKEv2 header at `pdu[5 : 5 + inner_len]`).
  - `ftype = 0x03`: **ESP** (e.g., `0x791b32d2` on `0x1714`, and `0x72338032`/`0x72338232`/`0x7233c032`/`0x72668032`/`0x7266c232` on `0x1815`/`0x2c10`).
  - `ftype = 0x64 / 0x65 / 0x68 / 0x69`: **Known-IPv6-header-compressed ESP** (`sentKnownIPv6Hdr_ESP`, `_ESP_ECT0`, `_ESP_ClassC`, `_ESP_ClassC_ECT0` in `companion_link_status_phone.txt`), carrying 4-byte SPIs `<redacted>`, `0x04477a84`, `0x0d3253c1`, `0x0da766d8`.

### 4.2 All 5 IKEv2 Sessions (`h=0x04d`, `cid=0x1714`/`0x2b0f`)

Common `IKE_SA_INIT` parameters across all 5 sessions:
- **Watch Request (`RX`, `cid=0x1714`, `flags=0x08` [`I=1, R=0`], `msg_id=0`, `resp_spi=0`, `ikeLen=260`):**
  `SA(56: P1 proto=1 spi=0 tx=[ENCR=20(256b), ENCR=28, PRF=7(SHA-512), DH=32(X448), DH=31(X25519)])` -> `KE(64: dh=32, pub=56B)` -> `NONCE(36: 32B)` -> `NOTIFY(28: 0x4004)` -> `NOTIFY(28: 0x4005)` -> `NOTIFY(8: 0x402E IKEV2_FRAGMENTATION_SUPPORTED)` -> `NOTIFY(12: 0x402F SIGNATURE_HASH_ALGORITHMS = 0x0005, 0x0002)`.
- **iPhone Response (`TX`, `cid=0x2b0f`, `flags=0x20` [`I=0, R=1`], `msg_id=0`, `resp_spi!=0`, `ikeLen=250`):**
  `SA(40: P1 proto=1 spi=0 tx=[ENCR=20(256b), PRF=7, DH=32])` -> `KE(64: dh=32, pub=56B)` -> `NONCE(36: 32B)` -> `NOTIFY(28: 0x4004)` -> `NOTIFY(28: 0x4005)` -> `NOTIFY(8: 0x402E)` -> `NOTIFY(10: 0x402F = 0x0005)` -> `NOTIFY(8: 0x4022 CHILDLESS_IKEV2_SUPPORTED)`.

| Session / `init_spi` | Role in `terminusd` | Record Sequence (`RX`=Watch, `TX`=iPhone) |
|---|---|---|
| **1. `<spi-1>`** | **OOBK Pairing SA** | `17137 RX` `IKE_SA_INIT` (`260`) -> `17139 TX` `IKE_SA_INIT` (`250`) -> `17145 RX` `IKE_AUTH` (`I=1,R=0,id=1`, `455 B`, **`SK(427)`**) -> `17149 TX` `IKE_AUTH` (`I=0,R=1,id=1`, `906 B`, **`SK(878)`**) -> `17176 RX` `INFORMATIONAL` (`I=1,R=0,id=2`, `431 B`, `SK(403)`) -> `17179 TX` `INFORMATIONAL` (`I=0,R=1,id=2`, `57 B`, `SK(29)`) |
| **2. `<spi-2>`** | Initialized, unused/superseded | `17162 RX` `IKE_SA_INIT` (`260`) -> `17166 TX` `IKE_SA_INIT` (`250`) *(no `IKE_AUTH` observed)* |
| **3. `<spi-3>`** | Identity SA (likely Class A / transient) | `17164 RX` `IKE_SA_INIT` (`260`) -> `17168 TX` `IKE_SA_INIT` (`250`) -> `17185 RX` `IKE_AUTH` (`600 B`, `SK(572)`) -> `17195 TX` `IKE_AUTH` (`757 B`, `SK(729)`) -> `17226 TX` & `17227 TX` `INFORMATIONAL` (`I=0,R=0,id=0,1`, `65 B`, `SK(37)`) |
| **4. `<spi-4>`** | **`ikeSessionClassC`** (`companion_link_status_phone.txt`) | `17170 RX` `IKE_SA_INIT` (`260`) -> `17178 TX` `IKE_SA_INIT` (`250`) -> `17189 RX` `IKE_AUTH` (`600 B`, `SK(572)`) -> `17201 TX` `IKE_AUTH` (`757 B`, `SK(729)`) |
| **5. `<spi-5>`** | **`ikeSessionClassD`** (`companion_link_status_phone.txt`) | `17191 RX` `IKE_SA_INIT` (`260`) -> `17204 TX` `IKE_SA_INIT` (`250`) -> `17220 RX` `IKE_AUTH` (`600 B`, `SK(572)`) -> `17225 TX` `IKE_AUTH` (`757 B`, `SK(729)`) -> `17235..20743`: ongoing bidirectional `INFORMATIONAL` (`Watch id=2..6`, `iPhone I=0,R=0 id=0..10` with `SK(56..139)` / Watch `I=1,R=1` `SK(29)` ACKs) |

### 4.3 `terminusd` Ground-Truth Status Cross-Check (`05_05_13/logs/NetworkRelay/companion_link_status_phone.txt`)
- `NRDLD[<uuid>]`: `inner link version 20`, `name "Apple Watch"`, `build "21S651"`, `created: 2026-12-02 23:35:05 +0000` (`05:05:05 +05:30`), **`initially paired using OOBK`**, **`Out of Band Key: [34]`**, `Has Authenticated Using Identity: YES`, `Keys confirmed: DC, keys saved in keychain: C`.
- `NRLinkBluetooth[1, PRIMARY, Bluetooth(P), Ready, ipsec7]`:
  - `pipe`: `com.apple.terminusLink` (`pipeId = 5908` = `0x1714`)
  - `urgentPipe`: `com.apple.terminusLink.urgent` (`pipeId = 6165` = `0x1815`)
  - `ikeSessionClassD = IKEv2Session[5, 8D8479234F190035-...]`
  - `ikeSessionClassC = IKEv2Session[4, 468AB1CB331AF1B2-...]`
  - `sentIKEv2PointToPoint = 27`, `recvIKEv2PointToPoint = 25` (matches our `27 TX` / `27 RX` total minus the final `20740/20743` exchange after the snapshot).

---

## 5. Concrete Implications for `Watch5,11` Strategy 3 Bringup

1. **Confirmed matching in our Linux implementation:**
   - The GATT/SMP flow (`0x0009=0200`, `0x001E` read, `0x001B="push"` x2, `0x0020="NANO\x03\x02"`, `PairReq io=0x04 auth=0x2D initK/respK=0x0B`), `Watch` initiating `IKE_SA_INIT` (`260 B`) and `IKE_AUTH` (`SK(427)`) over `com.apple.terminusLink` (`0x003a`), and our `IKE_SA_INIT` responder parameters all match the real iPhone capture.
2. **Minor wire differences observed (good to align, though not the `authMatch` cause):**
   - Real iPhone sends Prelude `state = 10` (`PAIR_WITH_OOB_KEY`, not `12`) and `T5(flags = 0x0005)` (`FLAG_COMPANION_APL | FLAG_MULTIPLEXED_AS_FOR_NWSC`).
   - Real iPhone's `IKE_SA_INIT` response includes `NOTIFY(0x4022 CHILDLESS_IKEV2_SUPPORTED)` and `NOTIFY(0x402F = 0x0005)`.
3. **Status of the 34-byte `Out of Band Key: [34]` gap:**
   - **Resolved subsequent to initial capture writeup:** live testing confirmed the Strategy 3 OOBK PSK is the static 34-byte US-ASCII string `"Apple Watch Pairing Bluetooth PIN!"` (`authMatch=nrGenericBtPinOobk/rfc7296`). No per-session derivation crosses the wire.

---

## 6. Runtime Sysdiagnose Findings (`05_05_13` `terminusd` / `identityservicesd` / `nanoregistryd`)

Cross-referencing the `23:35:34..23:35:45` unified log timeline against §4.2 closes the full post-pairing bringup sequence:

1. **Exact Class-D Replacement (`IKEv2Session[5]` superseding `[3]`):**
   - `23:35:34.669`: `IKEv2Session[3]` (`ClassD`) becomes connected; `23:35:34.684`: `IKEv2Session[4]` (`ClassC`) becomes connected.
   - `23:35:34.685`: **1 ms after Class C**, Watch starts `IKEv2Session[5]` `IKE_SA_INIT` (`id=0`, `260 B`) and sends `IKE_AUTH` (`id=1`, `600 B`, `IDr=ClassD`, `CONFIG`) at `23:35:34.843`.
   - `23:35:34.847`: `terminusd` logs `Invalidating IKEv2Session[3]` and promotes `IKEv2Session[5]` as `ClassD`. Note that two queued `id=0/1` `INFORMATIONAL` datagrams briefly go out on `[3]` at `.854` as `[3]` tears down.
   - `23:35:34.941..945`: Watch sends `INFORMATIONAL Initiator Request id=2` (`159 B`, Notifies `48601..51401`) on `[5]`; iPhone replies `id=2` (`57 B`), triggering **`LM_LinkReady`** (`LD_ReceivedLinkReady`, `LD_PrimaryLinkChanged`).
   - `23:35:34.960..35.444`: Bidirectional `INFORMATIONAL` LinkDirector (`Notify 50702` / `0xC60E`) runs on `[5]`: Watch sends **`msgId = 3, 4, 5`** (`LM_LinkReceivedData`, `LD_PreferWiFiRequestAckReceived`) while iPhone sends `msgId = 0..8` (`84..167 B`, `LD_UpdateWiFiAddress`, `LD_PreferWiFiRequest`). In Strategy 3 (no `IKE_INTERMEDIATE`), Watch's post-`IKE_AUTH` `INFORMATIONAL` requests therefore start at `msgId=2` and step through `3, 4, 5, ...` — `msgId=3` is **not** a Strategy 4 metadata request.

2. **`identityservicesd` IPsecLink & Control Channel (`23:35:36.119..37.634`):**
   - Opens `ids-control-channel` (`SC2` on port `61315`, traffic class `900`) and listener `61314` (`SC1`); sends `setup channel` (`proto=6`, `ports[1026..1029:::61314]`).
   - Receives Watch `UTunConnection` `Hello` (`controlChannelVersion`, **`flags = 0000000000000BFF`**, `use shared OTR session YES`, `use named OTR session token YES`, `resume resource transfers YES`) and `setup channel` (`ports[61314:::1030..1031]`).

3. **`nanoregistryd` Compatibility Check & Property Sync (`23:35:36.470..44.463`):**
   - Watch (`Watch5,11`, `21S651`) reports `compatibilityVersion=0-21 ppv=21` (`watchVersion: 21`).
   - iPhone (`allowedMinimumWatchVersion: 22`, `maxPairingCompatibilityVersion: 27`) commits `compatibilityState = 1` (`Resetting alert PairedWatchIsIncompatible`), sends **`Set Compatibility State 1 (P=27 W=21) bytes=8`** on `com.apple.private.alloy.bluetoothregistry`, brings up `bluetoothregistryclassa` and `bluetoothregistryclassc`, and triggers `refreshPropertyCache: IDS is paired AND connected! Sending all the properties now.`

4. **`bluetoothd` `Server.ScalablePipe` Encrypted `BT_CL` Capability Exchange (`0x90` & `0x00001533`):**
   - Cross-checking `win.jsonl` `[Server.ScalablePipe]` against `bluetoothd-hci-latest.pklg` (`h=0x041`, `0x043`, `0x045`, `0x04b`, `0x04d`):
     - `PeerInfoCB`: iPhone sends `09 05 0B 33 15 00 00` (`localVersion=11, localFeatures=0x00001533`); `Watch5,11` replies `09 05 0B B3 18 00 00` (`0x000018B3`); paired Mac (`h=0x045`) sends `0x00001033` (every Apple peer has `0x0033` in the low byte).
     - On encrypted connections (`h=0x042`, `0x045`, `0x047`, `0x049`, `h=0x04d`), `bluetoothd` logs `Initiating pipe capability exchange` and transmits **`90 08 00 4C 00 65 00 00 1B 14 00`** (`opcode=0x90`, 2-byte LE len `8`, VID `0x004C`); `Watch5,11` responds **`90 08 00 4C 00 3D 00 30 0A D2 07`**. On `h=0x04d`, `Watch5,11` withholds `COMMON_SERVICES (0x02)` replies to all 8 post-SMP `SERVICE_ADDED (0x05)` PDUs (`16658..16665`) until after `16666 TX 0x90` is exchanged (`16674 RX 0x90` -> `16675..16696 RX 0x02`).
     - In Capture 2 (`h=0x045`, paired Mac encrypted reconnect), note also that the peer sent ATT `0x1D` (`1d 08 00 0a 00 ff ff`) during `LE_START_ENCRYPTION` (`11453`), and iPhone waited until after `ENC_CHANGE enc=1` (`11468`) before transmitting `0x1E` (`11470`).
