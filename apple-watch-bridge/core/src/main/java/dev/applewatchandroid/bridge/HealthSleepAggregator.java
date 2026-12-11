package dev.applewatchandroid.bridge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Interval-masking and prevailing-stage sleep aggregator mirroring Apple's
 * {@code HDStatisticsSleepStages} model.
 *
 * <p>Key invariants:</p>
 * <ul>
 *   <li>{@code InBed} (0) intervals are merged as a separate union and never summed with stage rows.</li>
 *   <li>The latest sleep session is anchored backwards from the newest stage sample and closes at a
 *       gap exceeding {@link NativeHealthSleepCatalog#SLEEP_SESSION_GAP_SECONDS} (2 hours), avoiding
 *       trailing-24h activity-window truncation.</li>
 *   <li>Within the masked session window, each whole minute resolves one prevailing stage (ties go
 *       to the earliest arriving sample). Overlapping stage minutes and uncovered gaps are counted
 *       explicitly so missing rows and overlapping rows remain distinguishable.</li>
 *   <li>Stage durations are summed in seconds and rounded once per stage, avoiding per-row rounding
 *       drift.</li>
 * </ul>
 */
final class HealthSleepAggregator {
    static final double MAX_SESSION_WINDOW_SECONDS = 48.0 * 3600.0;
    static final int MAX_SLEEP_TREND_NIGHTS = 7;
    private static final double EPSILON_SECONDS = 1e-6;

    record DailySleep(
            String wakeDateIso,
            int asleepMinutes,
            int deepMinutes,
            int coreMinutes,
            int remMinutes,
            int awakeMinutes
    ) {
        @Override public String toString() { return "Health daily sleep (values withheld)"; }
    }

    record SleepDayWindow(LocalDate startDate, Instant startInclusive, Instant endExclusive) {
        @Override public String toString() { return "Health sleep day window (values withheld)"; }
    }

    record StageSegment(int stageCode, long startMs, long endMs) {
        @Override public String toString() { return "Health sleep segment (values withheld)"; }
    }

    record SleepSessionSummary(
            boolean sleepPresent,
            boolean inBedPresent,
            boolean overflow,
            long sessionStartMs,
            long sessionEndMs,
            int asleepMinutes,
            int awakeMinutes,
            int coreMinutes,
            int deepMinutes,
            int remMinutes,
            int asleepUnspecifiedMinutes,
            Integer inBedMinutes,
            int windowMinutes,
            int maskedUnionMinutes,
            int uncoveredMinutes,
            int overlapMinutes,
            int sessionRowCount,
            int totalSleepRows,
            int unclassifiedSleepRows,
            Map<Long, Integer> stageSampleCounts,
            Map<Long, Integer> stageRuns,
            int sleepDayBoundaryHour,
            String wakeDateIso,
            String boundaryStartDateIso,
            List<StageSegment> segments
    ) {
        boolean corePresent() { return coreMinutes > 0 || stageRuns.getOrDefault(3L, 0) > 0; }
        boolean deepPresent() { return deepMinutes > 0 || stageRuns.getOrDefault(4L, 0) > 0; }
        boolean remPresent() { return remMinutes > 0 || stageRuns.getOrDefault(5L, 0) > 0; }

        /** Counts and presence flags only — never emits durations, timestamps, or dates. */
        String toDiagnosticFields() {
            StringBuilder sb = new StringBuilder();
            sb.append("sleepPresent=").append(sleepPresent);
            if (!stageSampleCounts.isEmpty()) {
                sb.append(" sleepAnalysisValues=");
                boolean first = true;
                for (Map.Entry<Long, Integer> e : stageSampleCounts.entrySet()) {
                    if (!first) sb.append(' ');
                    first = false;
                    sb.append(e.getKey()).append(':').append(e.getValue());
                }
            }
            sb.append(" sleepStageSpans=core:").append(corePresent())
                    .append(" deep:").append(deepPresent())
                    .append(" rem:").append(remPresent())
                    .append(" inBed:").append(inBedPresent)
                    .append(" sleepStageRuns=").append(stageRuns)
                    .append(" unclassifiedSleepRows=").append(unclassifiedSleepRows)
                    .append(" overflow=").append(overflow);
            return sb.toString();
        }

        @Override
        public String toString() {
            return "Health sleep summary (values withheld)";
        }

        static SleepSessionSummary empty(int totalRows, int unclassifiedRows) {
            return new SleepSessionSummary(
                    false, false, false,
                    0L, 0L,
                    0, 0, 0, 0, 0, 0,
                    null,
                    0, 0, 0, 0,
                    0, totalRows, unclassifiedRows,
                    Collections.emptyMap(), Collections.emptyMap(),
                    NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR,
                    null, null,
                    Collections.emptyList()
            );
        }
    }

    private record StageInterval(NativeHealthSleepCatalog.Stage stage, double start, double end, int arrivalIndex) { }
    private record Span(double start, double end) { }

    private HealthSleepAggregator() { }

    static SleepSessionSummary aggregate(List<HealthSampleDeduplicator.CategoryObservation> sleepSamples, ZoneId zone) {
        if (sleepSamples == null || sleepSamples.isEmpty()) {
            return SleepSessionSummary.empty(0, 0);
        }
        ZoneId effectiveZone = zone == null ? ZoneId.of("UTC") : zone;
        List<StageInterval> stageSamples = new ArrayList<>();
        List<Span> inBedIntervals = new ArrayList<>();
        int unclassified = 0;

        for (HealthSampleDeduplicator.CategoryObservation sample : sleepSamples) {
            if (sample == null || sample.dataType() != NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) continue;
            if (!Double.isFinite(sample.startReferenceSeconds()) || !Double.isFinite(sample.endReferenceSeconds())) continue;
            if (sample.endReferenceSeconds() <= sample.startReferenceSeconds()) continue;

            NativeHealthSleepCatalog.Stage stage = NativeHealthSleepCatalog.Stage.fromCategoryValue(sample.categoryValue());
            if (stage == null) {
                unclassified++;
                continue;
            }
            if (stage == NativeHealthSleepCatalog.Stage.IN_BED) {
                inBedIntervals.add(new Span(sample.startReferenceSeconds(), sample.endReferenceSeconds()));
            } else {
                stageSamples.add(new StageInterval(
                        stage, sample.startReferenceSeconds(), sample.endReferenceSeconds(), sample.arrivalIndex()));
            }
        }

        if (stageSamples.isEmpty()) {
            return SleepSessionSummary.empty(sleepSamples.size(), unclassified);
        }

        // Anchor latest session from the newest stage row backwards, closing at a > 2 h gap.
        stageSamples.sort(Comparator
                .comparingDouble(StageInterval::end).reversed()
                .thenComparing(Comparator.comparingDouble(StageInterval::start).reversed())
                .thenComparingInt(StageInterval::arrivalIndex));

        List<StageInterval> sessionRows = new ArrayList<>();
        StageInterval newest = stageSamples.get(0);
        double sessionStart = newest.start();
        double sessionEnd = newest.end();
        sessionRows.add(newest);

        for (int i = 1; i < stageSamples.size(); i++) {
            StageInterval candidate = stageSamples.get(i);
            if (candidate.end() >= sessionStart - NativeHealthSleepCatalog.SLEEP_SESSION_GAP_SECONDS) {
                sessionRows.add(candidate);
                if (candidate.start() < sessionStart) {
                    sessionStart = candidate.start();
                }
            } else {
                break;
            }
        }

        boolean overflow = false;
        if (sessionEnd - sessionStart > MAX_SESSION_WINDOW_SECONDS) {
            sessionStart = sessionEnd - MAX_SESSION_WINDOW_SECONDS;
            overflow = true;
        }

        // Clip session stage rows to [sessionStart, sessionEnd] and record per-stage row counts.
        List<StageInterval> clippedStages = new ArrayList<>(sessionRows.size());
        Map<Long, Integer> stageSampleCounts = new TreeMap<>();
        for (StageInterval row : sessionRows) {
            double s = Math.max(row.start(), sessionStart);
            double e = Math.min(row.end(), sessionEnd);
            if (e - s > EPSILON_SECONDS) {
                clippedStages.add(new StageInterval(row.stage(), s, e, row.arrivalIndex()));
                stageSampleCounts.merge(row.stage().code(), 1, Integer::sum);
            }
        }
        // Sort clipped rows by arrivalIndex ascending for deterministic tie-breaking.
        clippedStages.sort(Comparator.comparingInt(StageInterval::arrivalIndex));

        long firstMinute = (long) Math.floor(sessionStart / 60.0);
        long lastMinute = (long) Math.ceil(sessionEnd / 60.0);
        int slotCount = (int) Math.max(0L, lastMinute - firstMinute);

        double[] stageSeconds = new double[6];
        double totalMaskedUnionSeconds = 0.0;
        int uncoveredMinutes = 0;
        int overlapMinutes = 0;
        Map<Long, Integer> stageRuns = new TreeMap<>();
        NativeHealthSleepCatalog.Stage previousPrevailing = null;
        List<StageSegment> segments = new ArrayList<>();
        int curSegStage = -1;
        long curSegStartMs = 0L;
        long curSegEndMs = 0L;

        List<Span> minuteAllSpans = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Span>[] minuteStageSpans = new List[6];
        for (int s = 0; s < 6; s++) {
            minuteStageSpans[s] = new ArrayList<>();
        }
        int[] earliestArrival = new int[6];

        for (int idx = 0; idx < slotCount; idx++) {
            double slotStart = Math.max(sessionStart, (firstMinute + idx) * 60.0);
            double slotEnd = Math.min(sessionEnd, (firstMinute + idx + 1) * 60.0);
            if (slotEnd - slotStart <= EPSILON_SECONDS) continue;

            minuteAllSpans.clear();
            for (int s = 1; s <= 5; s++) {
                minuteStageSpans[s].clear();
                earliestArrival[s] = Integer.MAX_VALUE;
            }
            double sumIndividualOverlaps = 0.0;

            for (StageInterval row : clippedStages) {
                double ovStart = Math.max(slotStart, row.start());
                double ovEnd = Math.min(slotEnd, row.end());
                double ovLen = ovEnd - ovStart;
                if (ovLen > EPSILON_SECONDS) {
                    int code = (int) row.stage().code();
                    Span span = new Span(ovStart, ovEnd);
                    minuteAllSpans.add(span);
                    minuteStageSpans[code].add(span);
                    if (row.arrivalIndex() < earliestArrival[code]) {
                        earliestArrival[code] = row.arrivalIndex();
                    }
                    sumIndividualOverlaps += ovLen;
                }
            }

            if (minuteAllSpans.isEmpty()) {
                uncoveredMinutes++;
                previousPrevailing = null;
                if (curSegStage >= 1 && curSegEndMs > curSegStartMs) {
                    segments.add(new StageSegment(curSegStage, curSegStartMs, curSegEndMs));
                }
                curSegStage = -1;
                continue;
            }

            double minuteUnion = mergedUnionSeconds(minuteAllSpans);
            if (sumIndividualOverlaps - minuteUnion > EPSILON_SECONDS) {
                overlapMinutes++;
            }

            int bestCode = -1;
            double bestCov = -1.0;
            int bestArrival = Integer.MAX_VALUE;
            for (int code = 1; code <= 5; code++) {
                if (minuteStageSpans[code].isEmpty()) continue;
                double cov = mergedUnionSeconds(minuteStageSpans[code]);
                if (cov > bestCov + EPSILON_SECONDS
                        || (Math.abs(cov - bestCov) <= EPSILON_SECONDS && earliestArrival[code] < bestArrival)) {
                    bestCov = cov;
                    bestArrival = earliestArrival[code];
                    bestCode = code;
                }
            }

            if (bestCode >= 1) {
                stageSeconds[bestCode] += minuteUnion;
                totalMaskedUnionSeconds += minuteUnion;
                NativeHealthSleepCatalog.Stage prevailing = NativeHealthSleepCatalog.Stage.fromCategoryValue((long) bestCode);
                if (prevailing != null && prevailing != previousPrevailing) {
                    stageRuns.merge(prevailing.code(), 1, Integer::sum);
                }
                previousPrevailing = prevailing;
                long slotStartMs = NativeHealthSleepCatalog.toEpochMillis(slotStart);
                long slotEndMs = NativeHealthSleepCatalog.toEpochMillis(slotEnd);
                if (curSegStage == bestCode && slotStartMs <= curSegEndMs + 1000L) {
                    curSegEndMs = Math.max(curSegEndMs, slotEndMs);
                } else {
                    if (curSegStage >= 1 && curSegEndMs > curSegStartMs) {
                        segments.add(new StageSegment(curSegStage, curSegStartMs, curSegEndMs));
                    }
                    curSegStage = bestCode;
                    curSegStartMs = slotStartMs;
                    curSegEndMs = slotEndMs;
                }
            } else {
                uncoveredMinutes++;
                previousPrevailing = null;
                if (curSegStage >= 1 && curSegEndMs > curSegStartMs) {
                    segments.add(new StageSegment(curSegStage, curSegStartMs, curSegEndMs));
                }
                curSegStage = -1;
            }
        }
        if (curSegStage >= 1 && curSegEndMs > curSegStartMs) {
            segments.add(new StageSegment(curSegStage, curSegStartMs, curSegEndMs));
        }
        if (segments.size() > 256) {
            segments = new ArrayList<>(segments.subList(segments.size() - 256, segments.size()));
        }

        // Compute InBed union independently for any InBed interval intersecting the session window.
        List<Span> sessionInBed = new ArrayList<>();
        for (Span span : inBedIntervals) {
            if (span.end() >= sessionStart - NativeHealthSleepCatalog.SLEEP_SESSION_GAP_SECONDS
                    && span.start() <= sessionEnd + NativeHealthSleepCatalog.SLEEP_SESSION_GAP_SECONDS) {
                double s = Math.max(span.start(), sessionStart - NativeHealthSleepCatalog.SLEEP_SESSION_GAP_SECONDS);
                double e = Math.min(span.end(), sessionEnd + NativeHealthSleepCatalog.SLEEP_SESSION_GAP_SECONDS);
                if (e - s > EPSILON_SECONDS) {
                    sessionInBed.add(new Span(s, e));
                }
            }
        }
        boolean inBedPresent = !sessionInBed.isEmpty();
        Integer inBedMinutes = inBedPresent
                ? (int) Math.round(mergedUnionSeconds(sessionInBed) / 60.0)
                : null;

        // Round once per stage (never per row) to prevent cumulative rounding drift.
        int asleepUnspecifiedMin = (int) Math.round(stageSeconds[1] / 60.0);
        int awakeMin = (int) Math.round(stageSeconds[2] / 60.0);
        int coreMin = (int) Math.round(stageSeconds[3] / 60.0);
        int deepMin = (int) Math.round(stageSeconds[4] / 60.0);
        int remMin = (int) Math.round(stageSeconds[5] / 60.0);
        int asleepMin = (int) Math.round(
                (stageSeconds[1] + stageSeconds[3] + stageSeconds[4] + stageSeconds[5]) / 60.0);
        int windowMin = (int) Math.round((sessionEnd - sessionStart) / 60.0);
        int maskedUnionMin = (int) Math.round(totalMaskedUnionSeconds / 60.0);

        String wakeDateIso = attributeSleepDay(
                sessionStart, sessionEnd, effectiveZone,
                NativeHealthSleepCatalog.DayBoundaryAttribution.MORNING_WAKE_DATE).toString();
        String boundaryDateIso = attributeSleepDay(
                sessionStart, sessionEnd, effectiveZone,
                NativeHealthSleepCatalog.DayBoundaryAttribution.BOUNDARY_START_DATE).toString();

        return new SleepSessionSummary(
                true,
                inBedPresent,
                overflow,
                NativeHealthSleepCatalog.toEpochMillis(sessionStart),
                NativeHealthSleepCatalog.toEpochMillis(sessionEnd),
                asleepMin,
                awakeMin,
                coreMin,
                deepMin,
                remMin,
                asleepUnspecifiedMin,
                inBedMinutes,
                windowMin,
                maskedUnionMin,
                uncoveredMinutes,
                overlapMinutes,
                clippedStages.size(),
                sleepSamples.size(),
                unclassified,
                Collections.unmodifiableMap(stageSampleCounts),
                Collections.unmodifiableMap(stageRuns),
                NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR,
                wakeDateIso,
                boundaryDateIso,
                Collections.unmodifiableList(segments)
        );
    }

    /**
     * Groups deduplicated sleep stage samples by Apple's {@code kHKSleepDayBoundaryHour = 18}
     * boundary ({@code [18:00 day D, 18:00 day D+1)}) and computes masked prevailing-stage stage
     * totals for up to the {@value #MAX_SLEEP_TREND_NIGHTS} most recent nights (oldest to newest).
     */
    static List<DailySleep> aggregateSevenDayTrend(
            List<HealthSampleDeduplicator.CategoryObservation> sleepSamples,
            ZoneId zone) {
        if (sleepSamples == null || sleepSamples.isEmpty()) {
            return Collections.emptyList();
        }
        ZoneId effectiveZone = zone == null ? ZoneId.of("UTC") : zone;
        Map<LocalDate, List<StageInterval>> bySleepDay = new TreeMap<>();
        for (HealthSampleDeduplicator.CategoryObservation sample : sleepSamples) {
            if (sample == null || sample.dataType() != NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) continue;
            if (!Double.isFinite(sample.startReferenceSeconds()) || !Double.isFinite(sample.endReferenceSeconds())) continue;
            if (sample.endReferenceSeconds() <= sample.startReferenceSeconds()) continue;
            NativeHealthSleepCatalog.Stage stage = NativeHealthSleepCatalog.Stage.fromCategoryValue(sample.categoryValue());
            if (stage == null || stage == NativeHealthSleepCatalog.Stage.IN_BED) continue;
            double midRefSec = (sample.startReferenceSeconds() + sample.endReferenceSeconds()) * 0.5;
            LocalDate windowStartDate = sleepDayWindowFor(midRefSec, effectiveZone).startDate();
            bySleepDay.computeIfAbsent(windowStartDate, k -> new ArrayList<>())
                    .add(new StageInterval(
                            stage, sample.startReferenceSeconds(), sample.endReferenceSeconds(), sample.arrivalIndex()));
        }
        if (bySleepDay.isEmpty()) {
            return Collections.emptyList();
        }

        List<DailySleep> nights = new ArrayList<>(bySleepDay.size());
        List<Span> minuteAllSpans = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Span>[] minuteStageSpans = new List[6];
        for (int s = 0; s < 6; s++) {
            minuteStageSpans[s] = new ArrayList<>();
        }
        int[] earliestArrival = new int[6];

        for (Map.Entry<LocalDate, List<StageInterval>> entry : bySleepDay.entrySet()) {
            LocalDate windowStartDate = entry.getKey();
            List<StageInterval> rows = entry.getValue();
            if (rows.isEmpty()) continue;

            double minStart = Double.POSITIVE_INFINITY;
            double maxEnd = Double.NEGATIVE_INFINITY;
            for (StageInterval r : rows) {
                if (r.start() < minStart) minStart = r.start();
                if (r.end() > maxEnd) maxEnd = r.end();
            }
            if (!Double.isFinite(minStart) || !Double.isFinite(maxEnd) || maxEnd <= minStart) continue;
            if (maxEnd - minStart > MAX_SESSION_WINDOW_SECONDS) {
                minStart = maxEnd - MAX_SESSION_WINDOW_SECONDS;
            }

            List<StageInterval> clipped = new ArrayList<>(rows.size());
            for (StageInterval r : rows) {
                double s = Math.max(r.start(), minStart);
                double e = Math.min(r.end(), maxEnd);
                if (e - s > EPSILON_SECONDS) {
                    clipped.add(new StageInterval(r.stage(), s, e, r.arrivalIndex()));
                }
            }
            if (clipped.isEmpty()) continue;
            clipped.sort(Comparator.comparingInt(StageInterval::arrivalIndex));

            long firstMinute = (long) Math.floor(minStart / 60.0);
            long lastMinute = (long) Math.ceil(maxEnd / 60.0);
            int slotCount = (int) Math.max(0L, lastMinute - firstMinute);
            double[] stageSeconds = new double[6];

            for (int idx = 0; idx < slotCount; idx++) {
                double slotStart = Math.max(minStart, (firstMinute + idx) * 60.0);
                double slotEnd = Math.min(maxEnd, (firstMinute + idx + 1) * 60.0);
                if (slotEnd - slotStart <= EPSILON_SECONDS) continue;

                minuteAllSpans.clear();
                for (int s = 1; s <= 5; s++) {
                    minuteStageSpans[s].clear();
                    earliestArrival[s] = Integer.MAX_VALUE;
                }
                for (StageInterval row : clipped) {
                    double ovStart = Math.max(slotStart, row.start());
                    double ovEnd = Math.min(slotEnd, row.end());
                    if (ovEnd - ovStart > EPSILON_SECONDS) {
                        int code = (int) row.stage().code();
                        Span span = new Span(ovStart, ovEnd);
                        minuteAllSpans.add(span);
                        minuteStageSpans[code].add(span);
                        if (row.arrivalIndex() < earliestArrival[code]) {
                            earliestArrival[code] = row.arrivalIndex();
                        }
                    }
                }
                if (minuteAllSpans.isEmpty()) continue;

                double minuteUnion = mergedUnionSeconds(minuteAllSpans);
                int bestCode = -1;
                double bestCov = -1.0;
                int bestArrival = Integer.MAX_VALUE;
                for (int code = 1; code <= 5; code++) {
                    if (minuteStageSpans[code].isEmpty()) continue;
                    double cov = mergedUnionSeconds(minuteStageSpans[code]);
                    if (cov > bestCov + EPSILON_SECONDS
                            || (Math.abs(cov - bestCov) <= EPSILON_SECONDS && earliestArrival[code] < bestArrival)) {
                        bestCov = cov;
                        bestArrival = earliestArrival[code];
                        bestCode = code;
                    }
                }
                if (bestCode >= 1) {
                    stageSeconds[bestCode] += minuteUnion;
                }
            }

            int awakeMin = (int) Math.round(stageSeconds[2] / 60.0);
            int coreMin = (int) Math.round(stageSeconds[3] / 60.0);
            int deepMin = (int) Math.round(stageSeconds[4] / 60.0);
            int remMin = (int) Math.round(stageSeconds[5] / 60.0);
            int asleepMin = (int) Math.round(
                    (stageSeconds[1] + stageSeconds[3] + stageSeconds[4] + stageSeconds[5]) / 60.0);
            if (asleepMin > 0 || awakeMin > 0) {
                nights.add(new DailySleep(
                        windowStartDate.plusDays(1).toString(),
                        asleepMin,
                        deepMin,
                        coreMin,
                        remMin,
                        awakeMin
                ));
            }
        }
        if (nights.size() > MAX_SLEEP_TREND_NIGHTS) {
            nights = new ArrayList<>(nights.subList(nights.size() - MAX_SLEEP_TREND_NIGHTS, nights.size()));
        }
        return Collections.unmodifiableList(nights);
    }

    /**
     * Returns the {@code [18:00, next 18:00)} sleep-day window containing {@code referenceSeconds}
     * according to {@code kHKSleepDayBoundaryHour = 18}.
     */
    static SleepDayWindow sleepDayWindowFor(double referenceSeconds, ZoneId zone) {
        ZonedDateTime zdt = NativeHealthSleepCatalog.toZonedDateTime(referenceSeconds, zone);
        LocalDate startDate = zdt.getHour() < NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR
                ? zdt.toLocalDate().minusDays(1)
                : zdt.toLocalDate();
        ZonedDateTime start = startDate.atTime(NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR, 0).atZone(zone);
        ZonedDateTime end = startDate.plusDays(1).atTime(NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR, 0).atZone(zone);
        return new SleepDayWindow(startDate, start.toInstant(), end.toInstant());
    }

    /**
     * Attributes a sleep session to a calendar date under the explicitly requested policy.
     */
    static LocalDate attributeSleepDay(double sessionStartRefSec, double sessionEndRefSec,
                                       ZoneId zone, NativeHealthSleepCatalog.DayBoundaryAttribution policy) {
        if (policy == null) throw new IllegalArgumentException("Missing sleep day attribution policy");
        return switch (policy) {
            case MORNING_WAKE_DATE -> NativeHealthSleepCatalog.toZonedDateTime(sessionEndRefSec, zone).toLocalDate();
            case BOUNDARY_START_DATE -> sleepDayWindowFor(sessionStartRefSec, zone).startDate();
        };
    }

    static double mergedUnionSeconds(List<Span> spans) {
        if (spans.isEmpty()) return 0.0;
        if (spans.size() == 1) return Math.max(0.0, spans.get(0).end() - spans.get(0).start());
        List<Span> sorted = new ArrayList<>(spans);
        sorted.sort(Comparator.comparingDouble(Span::start).thenComparingDouble(Span::end));
        double total = 0.0;
        double curStart = sorted.get(0).start();
        double curEnd = sorted.get(0).end();
        for (int i = 1; i < sorted.size(); i++) {
            Span next = sorted.get(i);
            if (next.start() <= curEnd + EPSILON_SECONDS) {
                if (next.end() > curEnd) curEnd = next.end();
            } else {
                total += Math.max(0.0, curEnd - curStart);
                curStart = next.start();
                curEnd = next.end();
            }
        }
        total += Math.max(0.0, curEnd - curStart);
        return total;
    }

    /** Utility converting stageRuns map into deterministic string-keyed map for JSON/IPC export. */
    static Map<String, Integer> stageRunsByName(SleepSessionSummary summary) {
        Map<String, Integer> named = new LinkedHashMap<>();
        if (summary == null) return Collections.emptyMap();
        for (Map.Entry<Long, Integer> e : summary.stageRuns().entrySet()) {
            NativeHealthSleepCatalog.Stage stage = NativeHealthSleepCatalog.Stage.fromCategoryValue(e.getKey());
            named.put(stage != null ? stage.key() : String.valueOf(e.getKey()), e.getValue());
        }
        return Collections.unmodifiableMap(named);
    }
}
