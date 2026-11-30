# Watch faces on 23S620: slot layout is compiled, and the internal families have no providers — 2026-11-29

Two questions come up repeatedly — "can I add a slot / build my own face?" and
"why does this face's Date row offer only *None*?" Both have the same root cause on
watchOS 26.3 / **23S620**, and the second one is a hole in the committed gallery
data rather than a client bug.

Sources used: the repository's own
`apple-watch-companion/assets/native_faces/watchos_26_2.json` (49 templates), a
live complication catalog read over this pairing, and the 23S620 dyld shared-cache
`NanoTimeKit` (arm64e, 72,604,864 bytes; `__TEXT` vmaddr `0x231872000` at file
offset 0, so `objdump --start-address=<vmaddr>` reads it directly).

## 1. Slot layout comes from the face class, not from data

`+[NTKBlackcombFace _complicationSlotDescriptors]` (`NanoTimeKit.nm.txt:1797`,
symbol `0x231897744`) builds its slots in code:

```text
231897778  bl  _NTKAllSignatureCircularTypes            ; 0x231afa358
231897784  bl  _NTKAllExtendedSignatureCircularTypes    ; 0x231afa610
23189779c…2318977d8  bl  _NTKComplicationTypeRankedListWithDefaultTypes  ; 0x231af8cdc
           (four distinct __AUTH_CONST constants, page 0x2835c1000)
2318977f4  mov w0, #0xa  ; bl _NTKComplicationSlotDescriptor  ; 0x2319e1974
231897820  mov w0, #0xa  ; bl _NTKComplicationSlotDescriptor
23189784c  mov w0, #0xa  ; bl _NTKComplicationSlotDescriptor
231897878  mov w0, #0xa  ; bl _NTKComplicationSlotDescriptor
2318978a8  bl  -[NSDictionary dictionaryWithObjects:forKeys:count:]  ; stub 0x231c73e80
```

Four descriptors, all with family `w0 = 0xa` (10), four slot keys loaded from the
`__DATA_CONST` pointers `0x27806a3c0`, `…3c8`, `…3d0`, `…3d8`, assembled into a
dictionary of count 4. The corresponding setter
`-[NTKFace setComplicationSlotDescriptors:]` (`NanoTimeKit.nm.txt:7363`,
`0x2319d6e7c`) is a client-side mirror and has no wire counterpart, and
`+[NTKFaceBundleLoader faceBundleLoaderWithDirectories:]` (`NanoTimeKit.nm.txt:2239`)
only enumerates bundles from the system directories
(`NanoTimeKit.strings.txt:3343`, `:3342`, `:3344`, `:4850`) and reports
`NTKFaceBundleNotFound` (`:3183`).

Consequence: a client can change a slot's **fill**, a face's `customization`
tokens, and its order/selection. It cannot add, move, rename or remove a slot, and
it cannot ship a face bundle of its own. Addresses are evidence for this image only.

## 2. The internal slot families have zero published providers

The live catalog this pairing received is complete (`complicationCatalogComplete=true`):
**30 groups / 71 published providers**, and the union of their `families` is

| family | providers |
| --- | --- |
| 3 | 22 |
| 6 | 22 |
| 8 | 33 |
| 9 | 39 |
| 10 | 39 |
| 11 | 58 |
| 12 | 39 |

The committed `watchos_26_2.json` uses eleven family ids across 49 templates:
`3, 6, 8, 9, 10, 11, 12, 100, 101, 104, 106`. **Nothing published declares 100,
101, 104 or 106.** Eight templates expose a family-100 slot named `date` — Count Up,
GMT, Memoji, Modular, Motion, Simple, Unity, Utility — and `Today's Date` is
published for families `[10, 6, 9, 12, 3, 11]`
(`com.apple.DateComplicationsHost` / `com.apple.CalendarWidget.CalendarDateComplication`),
never 100.

So on any face that has a native `date` slot, listing providers by family yields an
empty choice list: only *None*. Modular is the clearest case:

```json
"type:whistler-digital"  Modular
{"top left":[10], "bottom left":[10], "bottom right":[10], "bottom center":[10],
 "date":[100], "center":[11]}
```

Four family-10 slots accept *Today's Date*; the `date` slot accepts nothing. A UI
that renders the family-100 row as an editable picker is offering a row it can only
set to None. Suggested presentation: mark built-in slots (100 `date`, 101 `monogram`,
104/106) as fixed, and route user-visible Date requests to a family-10 slot.

## 3. Battery is rendered internally and is not a published complication

Battery appears nowhere in the 71 published providers. NanoTimeKit draws it
internally instead: `-[NTKBatteryTimelineEntryModel templateForComplicationFamily:]`
(`NanoTimeKit.nm.txt:3718`) with the family-specific template getters listed at
`NanoTimeKit.nm.txt:3705–3713` (`_signatureCircularTemplate`,
`_signatureBezelTemplate`, `_signatureCornerTemplate`, `_newUtilitarianLargeTemplate`,
`_newUtilitarianSmallFlatTemplate`, `_graphicExtraLargeCircularTemplate`,
`_newBatteryTemplateForFamily:`), the picker section name
`COMPLICATION_PICKER_BATTERY_SECTION_NAME = "Battery"`
(`NanoTimeKit.strings.txt:3033–3034`), and the template-name vocabulary at
`NanoTimeKit.strings.txt:6975–6990` (`circular-medium … signature-extra-large,
zeus-upper, zeus-lower`). Whether a phone-authored internal-family Battery entry is
**accepted on the wire** is untested here: no such message has ever been observed
on this pairing, and the gallery assets contain no `complications` payload at all.

In this repository, `apple-watch-companion/lib/models/watch_face.dart:48` supplies a
hard-coded `ComplicationItem.battery` (`subtitle: '88%'`) that
`watch_face_catalog.dart` assigns to slots as a preview fill. That is correct as a
preview and misleading as a capability claim: Battery cannot currently be authored
from the phone through a published provider.

## 4. Hole in the committed gallery extraction

Eight of the 49 templates have an empty `slotFamilies`, and all eight are
`bundle:` faces: Flow (`NTKWarlockFaceBundle`), Flux (`NTKKapacitorFaceBundle`),
Nike Bounce (`NTKMagmaFaceBundle`), Numerals Duo, Numerals Mono, Playtime, Pride
Threads, Unity Mosaic. Their slot layout therefore cannot be edited through this
data. `+[NTKBlackcombFace …]` above shows what a real descriptor dictionary looks
like, but we could not resolve its four slot-key strings (they are
pointer-resident, not inline CFStrings) and `watchos_26_2.json` has no
`type:blackcomb` entry to map the class to a gallery title.

The existing probes already read the right object:
`tools/research/probe_native_face_gallery.m:33` and
`tools/research/probe_native_option_row.m:94` both enumerate
`_complicationSlotDescriptors`, and `lib/services/native_face_options.dart:66`
already records one such dump for 23S303 (`NTKLeghornFace`). Re-running them against
a **23S620** simulator, for the eight bundle faces above, would fill this hole
without any protocol work.

## 5. What remains unproven

* Slot-key strings for the eight bundle faces on 23S620.
* Acceptance of any internal-family (100/101/104/106) or Battery complication authored
  by a phone client.
* Whether 26.3 (23S620) and 26.2 (23S303) differ in any slot layout; the census above
  is 26.2 gallery data read against a 26.3 Watch, and the disassembly is 26.3.
