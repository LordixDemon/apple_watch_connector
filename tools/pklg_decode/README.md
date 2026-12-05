# `tools/pklg_decode/`

Minimal, hand-rolled, stdlib-only Python decoders for Apple's `.pklg` Bluetooth HCI PacketLogger
format (produced by iOS's "Bluetooth" developer logging profile + sysdiagnose). Written because
`tshark`/Wireshark are not available on the dev machine used for this investigation.

Background and findings from the capture these were written for:
[`docs/live-20261203-iphone-capture/RESULT.md`](../../docs/live-20261203-iphone-capture/RESULT.md).

- `pklg.py`: iterates `.pklg` records (`records(path)` generator yielding `(timestamp, record_type,
  payload)`). `record_type` 0/1 = HCI command/event, 2/3 = ACL data TX/RX, 252/253 = vendor
  text/info strings. Run directly for a quick per-type count and time span of a file.
- `att.py`: reassembles ACL → L2CAP framing and decodes ATT (ends up printing opcodes like
  `WRITE_REQ`/`NOTIFY`) and SMP (`PairReq`/`Confirm`/`Random`/...) PDUs across *all* connection
  handles in a file; good for a first orientation pass.
- `flow.py`: like `att.py` but filtered to one specific HCI connection `handle` (hex, e.g. `04d`),
  with slightly more detailed per-opcode dumps (handles and lengths only, no values) —
  use this once you know which handle is the pairing you care about.

**Known gaps** (see `RESULT.md` §"What is still unknown" for the task this leaves open):
- No L2CAP Connection-Oriented Channel (LE Credit-Based Flow Control) signaling decoder, so
  dynamically-assigned CIDs (anything beyond the fixed ATT `0x0004`/SMP `0x0006` CIDs) are
  identified by eyeballing context, not authoritatively.
- No real IKEv2 (RFC 7296) header/payload parser — only ad-hoc byte-pattern scanning for
  exchange-type markers.

**Never log or print secret material** (keys, PINs, LTKs, IRKs, DHKeys, nonces, raw IKE/ESP
ciphertext contents) when extending these — only structure (opcodes, lengths, handles, types).
