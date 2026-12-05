# Strategy 3 Pairing & Update Report on Watch5,11 / 21S651

Live observations and protocol measurements from an Apple Watch SE 1st gen
(`Watch5,11`, 40 mm GPS + Cellular A2353, watchOS 10.3.1 / `21S651`,
`pairingVersion=21`) paired to a Linux host (Fedora Asahi Remix, aarch64,
BlueZ `hci0`) using Strategy 3 (`NRPairingStrategySequentialDirectIPSec`) in
6-digit PIN mode.

Each item is labelled:

- **Live**: observed on the wire or on the Watch/Companion UI.
- **Analysis**: concluded from local inspection or reference capture (`docs/live-20261203-iphone-capture/`).

---

## Summary

| Area | Status | Notes |
|---|---|---|
| Fresh PIN pairing & activation | **Live** | GATT `9AA4730F`, LE SC Passkey SMP, `terminusLink` 5-SA IKEv2, IDS, NanoRegistry, Albert HTTP 200 activation, initial sync, and Watch face reached |
| Reconnect & Watch restart | **Live** | Reconnects via `PairedWatchReconnectFlow` (`SERVICE_ADDED` / `0x90` / `HAS_COMPLETED_PAIRING`); pairing survives Watch restart |
| Native `SETUP_COMPLETE` | **Open** | Session record stops at `ACTIVATION_CONFIRMED` (13); Watch `isSetup=true` / Watch-side PairedSync completion not yet observed |
| Software update terms & download | **Live** | Terms display/acceptance (`UPDATE_TERMS`), download, and preparation succeeded (`10.3.1` -> `10.6.2` `21U594`) |
| Software update install | **Unit-blocked** | Failed with `SUBError 12` / `MobileSoftwareUpdateErrorDomain 2` (`could not obtain device identity information`) on this unit (blank SEID / intermittent Modem Firmware); needs testing on a healthy Watch |
| Notifications / Health / Watch faces | **Untested** | Not exercised end-to-end on this unit |

---

## 1. Key Strategy 3 Findings (Analysis + Live)

1. **Static 34-byte OOBK PSK:** In PIN mode, Strategy 3 uses the fixed 34-byte US-ASCII string `"Apple Watch Pairing Bluetooth PIN!"` for RFC 7296 §2.15 `IKE_AUTH` MIC verification (`LegacyTerminusPskAuth`).
2. **GATT & SMP alignment:** Writing Service Changed CCCD (`0x0200`), `"push"` to `1F9636E6-...` (pre-NANO and again right after PIN entry), `"NANO\x03\x02"` to `5F6C6A23-...`, and `KeyboardDisplay` + `CT2` + `initKeys/respKeys=0x0B` in SMP matches stock iOS pairing.
3. **5-SA IKEv2 lifecycle:** Watch opens Pairing SA (`[1]`), speculative/unused (`[2]`), initial Class D (`[3]`), Class C (`[4]`), and replacement Class D (`[5]`) without `IKE_INTERMEDIATE`. `OrdinaryClassDSession` skips Strategy 4's `msgId=3` metadata-retransmission check when `legacyS3` is active.
4. **Deferred product identity:** Strategy 3 BLE advertisements omit `productType`; identity is pinned from the Watch's first authenticated Class-C NanoRegistry property snapshot (`WatchPairingIdentity.deferredLegacyS3()`, `CompanionProtocolProfile.IOS_LEGACY_S3`).
5. **Property snapshot & control-channel races:**
   - `AppleWatchInitialSetupIdsAdapter` must still send the phone property snapshot on Check ACK if Watch properties arrive first; otherwise the Watch unpairs after ~120 s (`pairingFailureCode=14`).
   - `IdsServiceConnectorCoordinator` yields `ids-control-channel` simultaneous open (`00 00 00 01` UUID prefix) so the Watch's connection wins.

---

## 2. Software Update Observation (Live)

- `watch_core::update::Observation` previously dropped `WATCH_UPDATE_V1` payloads due to `deny_unknown_fields` missing `termsAvailable`, `termsRequests`, `errorDomain`, and `errorDiagnostic`.
- With those fields and the Linux **Read Terms and Conditions** flow (`UPDATE_TERMS`), terms acceptance, download, and preparation completed live.
- Install returned `ShowInstallError`: `SUBError 12` / `MobileSoftwareUpdateErrorDomain 2` (`target_update`, `"could not obtain device identity information"`). On this specific Watch unit, Settings → General → About shows **SEID** blank (and **Modem Firmware** intermittently blank after restart), and iPhone pairing reportedly failed at update verification as well. Update installation therefore remains to be verified on a healthy Strategy 3 Watch.

---

## 3. Limits

- Tested on one Watch (`Watch5,11`, `21S651`) and one host (Linux aarch64 BlueZ).
- Android, Windows, and Strategies 1–2 were not tested on physical hardware in this series.
- Changes to `AppleWatchInitialSetupIdsAdapter` (Check ACK snapshot guard) and `IdsServiceConnectorCoordinator` (`ids-control-channel` simultaneous-open yield) also apply to Strategy 4; Strategy 4 was not re-tested on physical hardware after these edits.
