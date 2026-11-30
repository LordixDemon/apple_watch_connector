# Sleep stages on a direct Watch7,13 / 23S620 pairing: what the wire carries and what has to be recomputed

Stand: Apple Watch SE 3 `Watch7,13`, watchOS 26.3 build `23S620`, paired directly to a rooted
GrapheneOS Pixel 10 Pro through the AIDL `IBluetoothHci` HAL. No iPhone, no Health app, no Health Connect.

Every wire number below is a **count**. Our own run log deliberately never prints a Health value — the
projection line ends with "measurement values go only to the authorized Companion IPC channel" — and the
health magnitudes are kept out of this document for the same reason. Code citations are against our fork at
commit `3e2ca6ec` (branch `sync/upstream-picks`); `HealthObservationSummary.java` does not exist on `main`,
so treat those line numbers as describing our implementation, not this tree. Apple citations are against the
headers and stub symbols shipped by the locally installed Xcode 16.3 (`MacOSX15.4.sdk`), plus the HealthKit
binary as loaded from this Mac's dyld shared cache.

## 1. The category values are public, and they are where a direct client loses REM

`HKCategoryValues.h:236-243` in the installed macOS SDK, identical in the iOS and watchOS SDK copies:

| value | constant | availability |
| --- | --- | --- |
| 0 | `HKCategoryValueSleepAnalysisInBed` | — |
| 1 | `HKCategoryValueSleepAnalysisAsleepUnspecified` | watchOS 9.0+ (`Asleep` is a deprecated alias, `:239`) |
| 2 | `HKCategoryValueSleepAnalysisAwake` | watchOS 3.0+ |
| 3 | `HKCategoryValueSleepAnalysisAsleepCore` (AASM stages 1–2) | watchOS 9.0+ |
| 4 | `HKCategoryValueSleepAnalysisAsleepDeep` (AASM stage 3) | watchOS 9.0+ |
| 5 | `HKCategoryValueSleepAnalysisAsleepREM` | watchOS 9.0+ |

We first assumed core = 4 / deep = 5 / REM = 6. With that mapping REM lands in an "unclassified" bucket and
disappears from the stage split while still sitting inside the asleep total, which looks like the Watch
disagreeing with us about a stage. Read the header before mapping a HealthKit enum.

## 2. InBed and Asleep are two overlapping rows, not one row and a field

`HKCategoryValues.h:221` states that "to represent the user being both in bed and asleep, use two or more
samples with overlapping times", and `:224-227` lists the four secondary statistics Apple derives from
comparing their start and end times: time to fall asleep, the percentage of time in bed actually spent
sleeping, the number of times the user woke while in bed, and the total time both in bed and asleep.

Consequence for any direct client: summing every entity-63 row double counts, and the denominator of
Apple's sleep percentage is the union of the in-bed rows, which is a different union from the stage rows.

## 3. The totals are produced by HealthDaemon aggregation, not by row arithmetic

Direct stub symbols in `HealthDaemon.framework/HealthDaemon.tbd` (name-mangled as exported):
`HDStatisticsSleepStages`, `HDStatisticsSleepStagesE`, `HDStatisticsSleepStagesEE`,
`HDStatisticsSleepStagesRK`, `HDStatisticsSleepStagesS`,
`applyMaskToSampleER19HDRawQuantitySampleRK14HKIntervalMaskIdE`,
`splitSampleAtTimeER19HDRawQuantitySampleS1_dNS0_5SplitE` and its `…ERK19…` const overload,
`prevailingSleepStageEv`, plus `HDSleepDaySummaryBuilder`, and the composition
`HDStatisticsCombinedI23HDStatisticsSleepStages24HDStatisticsTimeIntervalEE` — the sleep-stage statistics
combined with a time interval, which is how a night becomes a day-scoped object. HealthKit exports the
matching query side:
`HKSleepDaySummaryQuery`, `HKSleepDaySummaryQueryConfiguration`, `HKSleepDaySummaryQueryDescriptor`,
`HKSleepDaySummaryQueryOptions`.

So a sleep-stage total is: mask each stage row against a session interval, split it at the interval
boundaries, resolve one prevailing stage per minute, then sum. "Sum every stored row" is not the algorithm,
and a client that skips the mask cannot match the Watch's own Sleep app.

## 4. What this pairing actually delivered (measured, counts only)

From our device run log, one projection at 2026-11-29 23:33:52 -08:00, same pairing, same store:

| log marker | fields measured in that line |
| --- | --- |
| `HEALTH encrypted observations` | `totalVariants=3557 sampleVariants=3538 uniqueQuantity=855 uniqueCategory=173 inserted=1 duplicate=0 observeMillis=484 currentEpoch=true` |
| `HEALTH authenticated query` | `records=3557 quantityDefinitions=2667 categoryDefinitions=331 categoryValues=331 canonicalUnits=2667` |
| `HEALTH measurement projection` | `samples=1028` with `63:99` in the per-code census, `sleepPresent=true`, `sleepAnalysisValues=2:6 3:13 4:4 5:6`, `sleepStageSpans=core:true deep:true rem:true`, `sleepStageRuns={2=6, 3=13, 4=4, 5=6}`, `storedRowDuplicates=1970 sleepRowDuplicates=29`, `storedVersionedSamples=0 sleepVersionedSamples=0`, `tombstones=540 tombstoneTypes={118=540} tombstoneSleepRows=0 retiredStoredSamples=66`, `unrecognizedSamples=0 overflow=false` |

Readings that matter:

- Entity 63 arrives on a direct pairing without any iPhone relay. 99 stored SleepAnalysis rows were present
  in the retained store; 29 of them fell inside the detected sleep session and carried a labelled stage
  (Awake 6 rows, core 13, deep 4, REM 6). Stages are reachable, so a direct-only Health path does not have to
  approximate sleep from heart rate.
- No value-0 or value-1 row survived the session mask in that window. On this pairing we have never seen an
  InBed or AsleepUnspecified row inside a session, so §2's percentage denominator has to come from the
  labelled rows. Whether 23S620 stopped publishing in-bed rows, or publishes them under another entity, is
  still unproven.
- Duplicate delivery dominates the delivered volume: 1,028 unique samples (855 quantity + 173 category) came
  in 3,557 sample records. A client that sums delivered records instead of deduplicated samples inflates
  every stage total by roughly 2.4×.
- Tombstones are per-type and sparse: 540 tombstone records in that window, all for type 118 (HRV), zero for
  63; 66 stored rows retired.

## 5. Revision semantics: delete-then-insert, measured

`HKObject.h:31-34` exposes only `sourceRevision`; no sample version history exists on the interface.
`HealthDaemon.tbd` exports `HDDeletedSampleEntity`, `HDCodableDeletedSample`, `HDDeletedObjectEntity` and
`HDDeletedObjectPredicateForDeletionDate`, and HealthKit exports `HKDeletedObject`. HealthKit also exports
`_HKDeletedSamplesAvailableDays`, which reads **14** in the loaded framework (§7 recipe), i.e. the deletion
records are addressable for a bounded window.

Our own numbers agree with that model: `storedVersionedSamples=0` — no sample UUID ever presented two
distinct versions to us — while 540 tombstone records arrived and retired 66 stored rows. A faithful client
deduplicates by sample UUID and retires a UUID whose tombstone has been seen; it must never accumulate
versions. `HealthObservationSummary.java:83`, `:88-108`, `:121-134` and `:252` are the corresponding rules
in our fork.

## 6. The rules that made the split stop moving

All against our fork commit `3e2ca6ec`:

- Session masking, not activity-window masking (`HealthObservationSummary.java:209-232`). Anchoring sleep to
  the trailing 24 h quantity window (`:15`, `:256-261`) eats the start of the night, because heart rate keeps
  arriving after wake-up. The session is built from the newest stage row backwards, closing at a gap of
  `SLEEP_SESSION_GAP_SECONDS = 2 h` (`:18`).
- One whole minute gets one prevailing category; ties go to the row that arrived first
  (`:414-457`), mirroring `prevailingSleepStage()`.
- Masked union is reported beside the summed total, and continuous masked runs are counted per stage
  (`:334-347`, `:465-479`). That separates "the window has a hole" from "these rows overlap", which is the
  difference between a missing-row bug and a double-count bug. The two numbers are published to the Companion
  as `sleepWindowUncoveredMinutes` and `sleepStageOverlapMinutes` (`CompanionBridgeService.java:437-438`,
  `apple-watch-companion/lib/models/health_metrics.dart:48-49`) so a short night is visible as a hole rather
  than silently reported as a short sleep.
- Each stage's rows are summed in seconds and rounded once per stage (`:460-463`); rounding each row is what
  makes a stage drift against the Watch.

## 7. New this round: the sleep day boundary constant exists, and it reads 18

Our earlier working note said the sleep day boundary hour was folklore (3 a.m.) with no local proof. That was
wrong about the symbol. `HealthKit.tbd` exports `_kHKSleepDayBoundaryHour`, and `dyld_info -exports` on the
HealthKit image on this Mac places it at `0x0034FF40`, inside a table of numeric constants:
`_HKApproximateSecondsInADay`, `_HKApproximateSecondsInAHour`, `_HKDaysInAWeek`,
`_HKDeletedSamplesAvailableDays`, `_kHKSleepApneaNotificationsAgeGatingAge`, `_kHKSleepTrackingAgeGatingAge`.

Reading those eight-byte slots from the loaded framework gives: 86400, 3600, 7, **18**, 14, 18, 13. Three of
them are independently checkable (seconds in a day, seconds in an hour, days in a week) and two match
Apple's published age limits (sleep tracking 13+, sleep apnea notifications 18+), which is what makes the
boundary value believable: **`kHKSleepDayBoundaryHour = 18`**.

Recipe: `xcrun dyld_info -exports /System/Library/Frameworks/HealthKit.framework/HealthKit | grep
SleepDayBoundary`, then read the symbol with `ctypes.c_uint64.in_dll(lib, "kHKSleepDayBoundaryHour")` after
`ctypes.CDLL(...)` — the Mach-O lookup name drops the leading underscore, so `dlsym` on
`_kHKSleepDayBoundaryHour` fails and `kHKSleepDayBoundaryHour` succeeds. This is the macOS copy; the watchOS
copy of the constant has not been read.

Unproven, and it is the actual open question: the **direction** in which the 18 is applied. Whether a
session beginning at 01:42 belongs to the sleep day that opened at 18:00 the previous evening, or to the
calendar date it woke up on, is not derivable from the constant. We currently anchor the reported night to
the newest stage row plus the 2 h gap rule (§6) rather than to any boundary hour, so a night that crosses
midnight is the case where our attribution and the Watch's own label can disagree. Two candidate rules —
`floor(sessionStart − 18 h)` versus the end-date label — are distinguishable from the Watch's own Sleep app
dates and we have not yet run that comparison.

## 8. Still unproven after this round

- Whether 23S620 publishes value 0 / value 1 rows at all, or publishes them to a different entity.
- Whether displayed stage minutes are floored or rounded: `HKObjectType.h:114` and `:120` expose
  `isMinimumDurationRestricted` and `minimumAllowedDuration`, but no numeric value for either is on disk.
- Tombstones for entity 63 have never been observed on this pairing, so re-score-then-tombstone behaviour for
  sleep specifically is untested.
- `HDStatisticsSleepStages::addSample`, `archive:` / `unarchive:` were reported from the same stub family in an
  earlier note. They are **not** in that stub's exported symbol list: a re-run for `addSample`, `archive` and
  `unarchive` against `HealthDaemon.tbd` returned nothing, so only the class name, the mask / split / prevailing
  members and the `HDStatisticsCombined<HDStatisticsSleepStages, HDStatisticsTimeInterval>` composition quoted
  in §3 are re-verified here.

## 9. Questions for upstream

1. On the Series 6 `Watch6,1` data in issue #18, do entity-63 rows carrying 0 or 1 ever appear? That decides
   whether the 23S620 silence on in-bed rows is a model difference or a build-26.3 change.
2. Upstream's `NativeHealthTypeCatalog.java:79` maps id 63 to `HKCategoryTypeIdentifierSleepAnalysis` and
   nothing else, and there is no stage vocabulary anywhere in the Java tree (`git grep -iE
   'asleepCore|asleepDeep|asleepREM|sleepStage' origin/main -- '*.java'` returns nothing), while
   `NativeHealthDefaults.java:9` does already carry a `TOMBSTONE` kind for defaults and
   `OperationalHealthController.java:465` counts `deletedSamples()`. Is a sleep-stage decode something you
   want as code here, or do you want the evidence separated from the aggregation rules first?
3. If you have any `Watch5,9` or `Watch6,1` capture, the two candidate day-boundary rules in §7 can be
   separated without waiting for a 23S620 display comparison.
