# iPhone 11 (iOS 27 / 24A435) Pairing Capture vs. `Watch5,11` (21S651)

Captured via Apple's Bluetooth Logging profile + sysdiagnose, 2026-12-03, to compare a real
iPhone's Strategy-3-equivalent pairing bringup against our Linux re-implementation.

## How it was captured
1. Installed Apple's public "Bluetooth" logging profile on the iPhone (developer.apple.com/bluetooth).
2. Erased/unpaired the Watch so it re-advertises for setup.
3. Started pairing from the Watch app; **as soon as the Watch showed the 6-digit PIN**, triggered
   a sysdiagnose (volume-up + volume-down + side button, ~1.5s), then entered the PIN.
4. Shared the `sysdiagnose_*.tar.gz` off the phone; decoded with the scripts in
   `tools/pklg_decode/` (plain Python, stdlib only — no `tshark`/Wireshark available on the
   dev box).

Timing matters: Apple's `.pklg` HCI logs rotate roughly every 40s, and sysdiagnose only retains
the newest 2 files. Triggering sysdiagnose *after* pairing finishes is too late — the first
capture attempt (triggered post-pairing) caught only the later bulk IDS sync, no SMP/pairing
traffic at all. Triggering at the PIN prompt caught the whole pairing in `bluetoothd-hci-latest.pklg`.

## Companion device record (ground truth)
From `logs/NetworkRelay/companion_link_status_phone.txt` (`terminusd` status dump):
```
NRDLD[...]
    inner link version 20, name "Apple Watch", build "21S651"
    registered, enabled
    initially paired using OOBK
    Out of Band Key: [34]
    ...
    Class D/C/A Remote/Local Public Key: [32] each
    Class D/C/A Shared Secret: [32] each
```
- **The OOBK PSK is 34 bytes**, not 44 (optical `OpticalPskSession` shape) and not a bare 32-byte
  key. This is the single most useful fact extracted so far — it rules out every 32/44-byte
  candidate family already tried and says the real PSK likely has a 32-byte key plus a 2-byte
  header/tag, or some other 34-byte construction.
- Class D/C/A keys (32 bytes each) are the **post-pairing** derived session keys (likely similar
  to Strategy 4's Class D/C/A scheme), not the OOBK PSK itself — don't confuse the two.

## GATT / SMP sequence observed (connection handle `0x04d`, the real pairing)
In order, on the `9AA4730F` service:
1. `MTU_REQ` (not captured length but standard exchange).
2. **Write `0x0009` (Service Changed CCCD) = `02 00`** (indicate, not notify). The iPhone does
   **NOT** write `0x0022` (the `5F6C6A23` control characteristic's own CCCD) at all, contrary to
   what our implementation had been doing.
3. **Write `0x001B` (`1F9636E6-...`) = ASCII `"push"` (`70 75 73 68`)**, *before* the NANO control
   write. This succeeded (`WRITE_RSP`) — i.e. `0x001B` is writable with the right payload (not
   just any zero-filled length, which is why our earlier blind-length probe got `err=0x03`
   Write Not Permitted for every length 1/12/16/32/44/64).
4. Read `0x001E` (metadata: `"Watch5,11"`, `pairingVersion=21` — same as we already decode).
5. **Write `0x0020` (control, `5F6C6A23-...`) = `"NANO" 03 02`** — identical 6-byte payload to
   what we already send.
6. SMP starts: `Pairing Request io=0x04(KeyboardDisplay) oob=0 auth=0x2D(Bond|MITM|SC|CT2)
   keySize=16 initKeys=0x0B respKeys=0x0B`. This differs from what we had been sending
   (`io=0x02, auth=0x0D, initKeys/respKeys=0x07`): the iPhone uses **KeyboardDisplay** IO
   (not DisplayOnly), sets the **CT2** auth bit, and distributes `0x0B` = `EncKey|IdKey|LinkKey`
   (no `SignKey`) instead of `0x07` = `EncKey|IdKey|SignKey`.
   Watch's `Pairing Response` is unchanged: `io=0x00 oob=0 auth=0x0D keySize=16 initKeys=0x03
   respKeys=0x03`.
7. LE SC Public Key exchange, then (after the human enters the PIN) 20 rounds of Passkey
   Entry Confirm/Random — standard.
8. **Immediately after obtaining the passkey from the user, before running the passkey
   confirm/random rounds, the iPhone re-writes `0x001B = "push"` a second time.** This is new
   information not previously modeled.
9. After SMP completes (encryption started), `BT_CL` offers a much larger service bundle than we
   send: `com.apple.BT.TS`, `CBProxy`, `com.apple.sharing.pautounlock`, `com.apple.BTLEServer.classic`,
   `wp.continuity`, `CLink`, `CLinkHP`, `com.apple.ep` — i.e. the iPhone's `BT_CL` advertises a full
   iOS device's set of companion-link consumers, not just `terminusLink`/`terminusPairing`/`ids`
   like our `LegacyPairingSupport`. (This is expected since the iPhone *is* a full iOS device;
   not necessarily something we should mimic beyond the 3 IDs we already try.)
10. Then IKEv2-shaped traffic begins on an L2CAP channel with CID `0x1714`/`0x2b0f` (dynamically
    assigned via L2CAP connection-oriented channel setup, visible a few records earlier — not
    the fixed ATT/SMP CIDs). Payload-type bytes matching IKE exchange types were found at
    consistent offsets:
    - exchange `34` (`IKE_SA_INIT`) appears multiple times (TX, i.e. phone-initiated — opposite
      direction from our responder role assumption; **the iPhone is the IKE initiator here**,
      sending `SA_INIT` itself rather than waiting for the Watch to send it)
    - exchange `35` (`IKE_AUTH`)
    - exchange `37` (`INFORMATIONAL`)
    This is a significant structural difference from our implementation's assumption (Watch
    sends `IKE_SA_INIT`, host responds) — **not yet fully confirmed**; could also be a second,
    separate IKE session (e.g. the IDS/UTun control channel) interleaved with the terminusLink
    one. The raw payload bytes (identities, nonces, KE material, encrypted blobs) have **not**
    been decoded yet — this requires writing a proper IKEv2 header/payload parser against the
    `.pklg` HCI ACL stream (L2CAP reassembly + IKE header fields), not just scanning for marker
    bytes as done so far.

## Applying this to our implementation (changes already made in this session)
Already landed (JDK build passing, **not yet confirmed against the Watch to fix `authMatch`**):
- `BluetoothSmpCodec.createIphoneLikePasskeyPairingRequest()`: io=KeyboardDisplay,
  auth=SC|MITM|Bond|CT2, initKeys=respKeys=0x0B.
- `SmpEngine.buildPairingRequest()`: `LeScPasskey` now uses the iPhone-like request.
- `SmpEngine`: re-sends the `0x001B` "push" trigger right after the user's PIN is obtained,
  before running the 20 SC passkey rounds (mirrors step 8 above).
- `GattAttClient.writeNanoControl()`: now writes `0x0009 = 02 00` (Service Changed CCCD) and
  `0x001B = "push"` before the NANO write, and **no longer writes the `0x0022` CCCD**.

Result of the one live run after these changes: GATT sequence matched (`push` writes both
returned `OK`), SMP bonded with the new parameters, flow reached `IKE_SA_INIT` — but
`authMatch` was still `NONE` (4211 candidates tried). **So matching the GATT/SMP surface exactly
did not change the PSK-matching outcome** — strong evidence the missing piece is specifically
how the 34-byte OOBK PSK is derived/transported, not the GATT/SMP envelope around it.

## What is still unknown / next steps
1. **Decode the actual IKE payloads in this capture.** Write a real IKEv2 parser (SPI, exchange
   type, flags, message ID, encrypted payload length, SK payload) against the reassembled L2CAP
   stream on CID `0x1714`/`0x2b0f` in `bluetoothd-hci-latest.pklg`. Confirm direction (is the
   iPhone the IKE initiator for this exchange, or is this a different protocol/session
   entirely — e.g. IDS UTun control channel — and the real terminusLink IKE is elsewhere in the
   capture?). This is the single biggest unknown, and is the natural next step.
2. Once the IKE session carrying the OOBK AUTH is identified, inspect any payload sent **before**
   `IKE_SA_INIT` that could be transporting a 34-byte value (vendor ID payload? notify payload
   with 34 bytes of data? a GATT value we haven't captured length-wise?).
3. Build 34-byte PSK candidate shapes once a plausible 32B-key + 2B-tag/version construction is
   identified (don't blindly add random 34-byte guesses without a hypothesis — that was
   explicitly avoided this session).
4. Re-run `cli_probe.py`-style zero-OTP probes of `0x001B` with the `"push"` ASCII payload
   specifically (not zero-filled) to see what read-back/notification behavior it produces, if any
   (the `GattAttClient.writeBestEffort` helper added this session logs only success/failure, not
   content, by design — never log the Watch's actual response bytes for this handle without first
   confirming they cannot contain key material).

---

## Resolution Update (Subsequent Live Bringup)
Resolved in full: the 34-byte Strategy 3 OOBK PSK is the static US-ASCII string `"Apple Watch Pairing Bluetooth PIN!"` (`authMatch=nrGenericBtPinOobk/rfc7296`), and full end-to-end Strategy 3 pairing, IDS setup, Albert activation, and PairedSync are now verified live on `Watch5,11`. See [`IKEV2_COC_DEEP_REPORT.md`](IKEV2_COC_DEEP_REPORT.md) §6, [`EXPERIMENTAL_LEGACY_PAIRING.md`](../EXPERIMENTAL_LEGACY_PAIRING.md), and [`WATCH5_11_21S651_STRATEGY3_PAIRING.md`](../WATCH5_11_21S651_STRATEGY3_PAIRING.md).
