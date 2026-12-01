# AirTraffic (media sync) measurements on Watch6,1 / 23U95

What a Linux host saw on the `com.apple.private.alloy.airtraffic` channel from an
Apple Watch Series 6 (`Watch6,1`, watchOS 26.6.1 / `23U95`, pairing version 26).
The watch was paired to a Fedora laptop with an Intel AX211 at `dd8b0d1b`, plus
small local, opt-in research patches. It's the companion to issue #18. The
opt-in plumbing in `a8cdefb4` came after these measurements, and it wasn't
tested here. See [Limits](#limits).

Each item has a label:

- **Live**: seen on the wire or on the watch screen, and repeated.
- **Analysis**: a conclusion from local static analysis, not checked live. No
  firmware, extracted binaries, symbol dumps or schemas are in this document or
  the repo.

## Summary

- The host can start the channel hands-free, and the session commands
  (`Ping`, `BeginSyncSession`, `EndSyncSession`) work. `a8cdefb4` already
  covers that part.
- A structured `Sync` still gets **ATError 23**, not an authentication error.
  The blocker is the message shape and the change-stream format, not Grappa
  signing.
- On this path the watch **downloads media itself** from Apple's store
  endpoints. The phone sends metadata only. Without an Apple Account on the
  watch, an iPhone-less host can't put the user's own audio files on it this
  way.
- The watch's Podcasts app needs an Apple Account, and signing in is handed
  off to the phone. The bridge doesn't support that yet. The Music app opens
  without an account.

## 1. Channel bring-up (Live)

| Step | Observation |
|---|---|
| Watch-initiated | About 23 s after an IDS reconnect, the watch sends topic `com.apple.private.alloy.airtraffic`, protobuf type 0, payload ASCII `wakeup`. |
| Channel setup | About 0.4 s later the watch sends `SetupEncryptedChannel` for connector `account/com.apple.private.alloy.airtraffic/domain` (protocol 6, TCP, remote port 61314). Before `a8cdefb4` this was dropped as an unroutable connector. |
| Host silence | Once the channel is accepted, the watch sends **no bytes** and closes (FIN) about 45 s later. The host has to speak first. |
| Host-initiated | If the host sends the same `wakeup` message once the link is operational, the watch replies `wakeup` within about 1.4–1.5 s and opens the channel. No taps are needed, except for the first unlock after a watch reboot. |

## 2. Framing (Live)

The channel is a raw byte stream with no socket-pair framing. Each frame is
`[varint length][protobuf]`. These are the top-level fields we saw:

| Field | Type | Meaning (as observed) |
|---|---|---|
| 1 | varint | message type (0 = request, 1 = response) |
| 2 | varint | message ID (echoed in the response) |
| 3 | varint | session ID |
| 4 | bytes | parameters (binary plist) |
| 20 | message | request: `{1: command, 2: dataClass}` |
| 21 | message | response error: `{1: {1: "ATError", 3: code, 4: description}}` |

The watch answers any probe it can't parse with one ATError 21 frame, then
closes the stream about 17 s later. We confirmed this with `{1:1,2:0,3:0}`,
`{1:0}`, `{1:2}`, `{1:3}` and an empty message.

## 3. Commands (Live)

| Command | dataClass | Result |
|---|---|---|
| `Ping` | – | OK |
| `BeginSyncSession` | `Media` | OK, parameters `{_SessionID: <uuid>}`. The watch then opens a **second** airtraffic channel for the session, and the first one is superseded (what `a8cdefb4` handles). |
| `EndSyncSession` | `Media`, `{_SessionID}` | OK. Without it, the watch refuses new sessions for about 40 min. |
| `Capabilities`, legacy plist-style frames | – | ATError 21 (no handler) |
| `RequestingSync`, `BeginAssetTask` | `Media` | ATError 23 (request not valid) |
| `Sync` with flat revision keys | `Media` | ATError 23 |
| `Sync` with a nested sync-state dictionary (device, pairing, OS and revision fields) | `Media` | **Still ATError 23**, not an auth or signature error |

The watch also accepts an ordinary remote reboot (not an erase), which made
repeated testing hands-free.

## 4. Where the media actually comes from (Analysis)

- **The watch starts a sync based on its own library changes.** The phone
  can't cleanly order it to sync. A `Sync` request from the host probably has
  to be a streaming data request that carries the MediaLibrary change records,
  not a plain type-0 request. That would explain the ATError 23 above.
- **Grappa isn't a hard wall on this path.** Signature checks seem to start
  only after a provisioning handshake that a minimal session never runs. This
  matches the "not an auth error" result in §3.
- **The phone never streams file bytes to the watch over atc2.** It sends
  metadata and asset descriptions, then the watch queues the downloads and
  fetches them itself (over Wi-Fi or the phone's proxied internet).
- **Music downloads support store endpoints only:** purchase redownload,
  subscription and iCloud Music Library (Match). Other endpoint types are
  rejected. So arbitrary local files can't be delivered through the modern
  paired path.
- **Podcasts** has no real change stream. The watch downloads episodes from
  the enclosure URLs in its own Podcasts database, so it needs internet and a
  populated library.
- **An iTunes-style "push the file" sync** (the protocol
  [fbiba/rustunes](https://github.com/fbiba/rustunes) uses for iPhones over
  `com.apple.atc`) still exists on the watch. It looks reachable only through
  lockdown, not IDS. The watch advertised no lockdown/mobdev mDNS service on
  Wi-Fi, so it would have to be tunnelled over the companion link.

## 5. Watch-side tests (Live)

- **Podcasts app**, with the watch on Wi-Fi: it asks you to sign in to an
  Apple Account, then shows "use your iPhone". Signing in is handed off to the
  phone. The bridge currently answers account fetches with an empty list
  (see `IdsRemoteAccountExchange`).
- **Music app** opens without an account and shows an empty library ("No
  Music…").

## What this means for iPhone-less media

Paths ranked from most to least promising as we see them:

1. **Apple Account sign-in handed off through the bridge.** This would let the
   watch's own Podcasts and Music apps download over Wi-Fi with no sync
   protocol work. It's probably the cleanest path if it can be done.
2. **The MediaLibrary sync stream over atc2.** This would get metadata in, but
   the songs still have to be store-backed (see §4), so it doesn't help with
   local files on its own.
3. **Lockdown over the companion link plus a legacy iTunes-style sync.** This
   is the only route we found that takes pushed files, and it's a large
   project.

## Limits

- One watch, one OS build (`23U95`), one host chip (AX211). Timings are typical
  values from about a dozen sessions, not statistics.
- The research ran on local patches at `dd8b0d1b`. **`a8cdefb4`'s
  `-Dwatch.airtraffic.enabled=true` path hasn't been run on this watch.** It
  has since been moved to an iPhone, so the Linux pairing is stale. If someone
  re-pairs a Series 6, the §3 table is the expected live result for that
  build.
- No message bytes beyond the error frame shape, no pairing state, no key
  material and no firmware-derived artifacts are included.
