# Watch7,13 clock-face sync on Android: what one full read costs — 2026-11-29

Physical host: Pixel 10 Pro, GrapheneOS, root `app_process` client of
`android.hardware.bluetooth.IBluetoothHci/default`. Watch: **Watch7,13, watchOS 26.3
/ 23S620**, paired directly to this phone (no iPhone in the path), Health commit
left unauthorized. Device identifiers, addresses and payload bytes are omitted.

This document adds a second device/build data point to the
[352–360 clock-face evidence](live-20261005-sync/) and asks one question that
those sessions do not answer.

## Measured session

Timestamps are the production bridge's own journal markers
(`CLOCKFACE COLLECTION REQUEST`, `CLOCKFACE RECEIVER: stage=…`,
`CLOCKFACE OBSERVATION published`), replayed from the rotating run log.

| Stage | Own reported fields | Offset from the request |
| --- | --- | --- |
| request accepted | `correlated=true accepted=true error=false` | +0.157 s |
| `stage=STARTED` | `changes=0 bytes=512 batches=0 observedFaces=1 inventoryComplete=true` | +2.48 s |
| `stage=BATCH_STORED` × 162 | `changes=1` on every batch stage | 2.5 s … 64.2 s |
| `stage=COMPLETED` | `changes=0 bytes=223 batches=162 observedFaces=1 inventoryComplete=true` | +64.25 s |
| Companion observation published | `faces=1 complete=true` | +64.24 s |

Collection size for this read: **one owned face**. A second, independent session
the same day completed with the same shape (`batches=162`, `observedFaces=1`),
so the cost below is the cost of a *single-face* collection, not of a large one.

Batch-stage line counts in the two overlapping log windows (138 + 51) exceed the
receiver's own `batches=162`; the receiver's count is used here.

## Session shape

* The request is acknowledged in about 0.16 s, then the Watch takes ~2.5 s before
  it opens the session.
* The session opens with a reset-style stage carrying **no changes** and the
  `senderSyncVersion` key, and every following batch stores exactly one change.
  A one-face collection therefore arrives as 162 single-change batches.
* With the request form we have observed, **every read is a whole-collection
  re-read**. We have not found a request form that returns only the changed face.
  This is a statement about the read direction only: the write direction does
  carry per-entity messages, matching `NTKDSyncMessage` labels
  `ResetStore … ColorSync` present in this build at
  `NanoTimeKit.strings.txt:4538–4550` (`+[NTKDSyncMessage messageTypeDescription:]`,
  `NanoTimeKit.nm.txt:2076`, symbol `0x2319bad9c`).

## The read-back after a mutation

Our fork runs one change to `ClockFaceSyncClient`:

```java
synchronized byte[] reserveHeader(long unixMs, boolean fullRequest, boolean mutationReadback)
```

with the spacing test as `fullRequest && !mutationReadback && …`, and the
confirmation read that follows a mutation the client just submitted passes
`mutationReadback=true`. The equivalent site in this repository is
`ModernIdsAppServiceBridge.java:358–359`, where the confirmation read is gated
behind `earliestFullRequestMs()`.

Effect we observed: the confirmation read stops waiting out the 60 s window, so a
face change stops costing *mutation + up to 60 s + 64 s read*. We did **not**
record a controlled before/after pair, and the intrinsic 64 s read above is
unchanged by that bypass. We are not proposing it as verified for this
repository's call sites; it is the change we run locally.

## Question for the existing clock-face evidence

After our side finishes a delta session, the only way we know to learn the
Watch's own result is another 64 s whole-collection read. Across the 352–360
sessions, did any log show the Watch pushing an updated clock-face collection
**unsolicited** after the session ended (no fresh client request, no full
`ResetStore` read)? A Watch-initiated push would replace the read-back entirely
and is the only lever we have not been able to produce.

## Still unproven here

* Whether 162 batches scales with complications, settings or stored faces.
* Whether the ~2.5 s post-acceptance delay and the per-batch pacing are Watch-side
  or link-side.
* Any read-back shorter than a whole-collection read.
* Physical acceptance of a phone-authored internal family (see
  [face slot geometry](WATCH_FACES_23S620_SLOT_GEOMETRY.md)).
