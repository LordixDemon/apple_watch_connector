package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.Test;

public final class HealthSleepAggregationTest {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final double DAY_BASE =
            Instant.parse("2026-11-29T00:00:00Z").getEpochSecond()
                    - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;

    @Test
    public void sleepStageCatalogMatchesHealthKitEnumAndRejectsUnknownValues() {
        assertEquals(NativeHealthSleepCatalog.Stage.IN_BED, NativeHealthSleepCatalog.Stage.fromCategoryValue(0L));
        assertEquals(NativeHealthSleepCatalog.Stage.ASLEEP_UNSPECIFIED, NativeHealthSleepCatalog.Stage.fromCategoryValue(1L));
        assertEquals(NativeHealthSleepCatalog.Stage.AWAKE, NativeHealthSleepCatalog.Stage.fromCategoryValue(2L));
        assertEquals(NativeHealthSleepCatalog.Stage.ASLEEP_CORE, NativeHealthSleepCatalog.Stage.fromCategoryValue(3L));
        assertEquals(NativeHealthSleepCatalog.Stage.ASLEEP_DEEP, NativeHealthSleepCatalog.Stage.fromCategoryValue(4L));
        assertEquals(NativeHealthSleepCatalog.Stage.ASLEEP_REM, NativeHealthSleepCatalog.Stage.fromCategoryValue(5L));

        assertFalse(NativeHealthSleepCatalog.Stage.IN_BED.isAsleep());
        assertTrue(NativeHealthSleepCatalog.Stage.ASLEEP_UNSPECIFIED.isAsleep());
        assertFalse(NativeHealthSleepCatalog.Stage.AWAKE.isAsleep());
        assertTrue(NativeHealthSleepCatalog.Stage.ASLEEP_CORE.isAsleep());
        assertTrue(NativeHealthSleepCatalog.Stage.ASLEEP_DEEP.isAsleep());
        assertTrue(NativeHealthSleepCatalog.Stage.ASLEEP_REM.isAsleep());

        // Regression guard against the wrong 4/5/6 mapping (6 must never map to REM).
        assertNull(NativeHealthSleepCatalog.Stage.fromCategoryValue(6L));
        assertNull(NativeHealthSleepCatalog.Stage.fromCategoryValue(-1L));
        assertNull(NativeHealthSleepCatalog.Stage.fromCategoryValue(null));
        assertNull(NativeHealthSleepCatalog.Stage.fromCategoryValue(1L << 32));
        assertEquals(18, NativeHealthSleepCatalog.SLEEP_DAY_BOUNDARY_HOUR);
    }

    @Test
    public void entity19DeletedSampleSchemaAndDatelessTombstoneHeaderAreAccepted() {
        byte[] deletedChange = encodeChangeWithEntity(19L);
        try (var change = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE, deletedChange)) {
            assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, NativeHealthObjectCodec.schemaFor(change));
        }

        UUID deletedUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        byte[] collection = encodeDeletedCollection(deletedUuid, 118L, false);
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, collection)) {
            var counts = NativeHealthObjectCodec.counts(node);
            assertEquals(1, counts.deletedSamples());
            assertEquals(1, counts.completeSampleHeaders());
            var header = NativeHealthObjectCodec.header(node.children(9).get(0).children(1).get(0));
            assertFalse(header.structurallyComplete());
            assertTrue(header.deletionStructurallyComplete());
        }

        byte[] cell = ByteBuffer.allocate(8 + collection.length).putInt(9).putInt(0).put(collection).array();
        try (var record = HealthObservationRecord.decode("DELETED", cell)) {
            assertEquals("DELETED", record.kind());
            assertEquals(deletedUuid, record.header().uuid());
            assertEquals(Long.valueOf(118L), record.header().dataType());
        }
    }

    @Test
    public void deduplicatesRepeatedRowsAndRetiresTombstonesRegardlessOfVisitOrder() {
        HealthSampleDeduplicator dedup = new HealthSampleDeduplicator();
        UUID coreUuid = UUID.randomUUID();
        UUID remUuid = UUID.randomUUID();
        UUID retiredSleepUuid = UUID.randomUUID();
        UUID retiredQuantityUuid = UUID.randomUUID();
        UUID liveQuantityUuid = UUID.randomUUID();

        // Simulate ~2.4x duplicate delivery across batches, visited BEFORE tombstones (matching SQLite ORDER BY kind).
        for (int i = 0; i < 3; i++) {
            dedup.addCategory(coreUuid, 63L, DAY_BASE, DAY_BASE + 1800, 3L);
        }
        for (int i = 0; i < 2; i++) {
            dedup.addCategory(remUuid, 63L, DAY_BASE + 1800, DAY_BASE + 3600, 5L);
        }
        dedup.addCategory(retiredSleepUuid, 63L, DAY_BASE + 3600, DAY_BASE + 5400, 4L);

        // Tombstones arrive AFTER category rows, including both type 118 and type 63.
        dedup.addDeleted(retiredSleepUuid, 63L);
        dedup.addDeleted(retiredQuantityUuid, 118L);

        // Quantity rows arrive AFTER tombstones (matching SQLite ORDER BY kind: CATEGORY < DELETED < QUANTITY).
        dedup.addQuantity(retiredQuantityUuid, 118L, DAY_BASE, DAY_BASE + 60, 60.0, 60.0, "count/min");
        dedup.addQuantity(liveQuantityUuid, 5L, DAY_BASE, DAY_BASE + 60, 1.2, 72.0, "count/min");
        // Duplicate with altered payload counts as versioned without accumulating a second row.
        dedup.addQuantity(liveQuantityUuid, 5L, DAY_BASE, DAY_BASE + 60, 1.3, 78.0, "count/min");

        HealthSampleDeduplicator.Result result = dedup.finish();
        assertEquals(3, result.uniqueActiveSamples());
        assertEquals(1, result.quantities().size());
        assertEquals(2, result.sleepCategories().size());
        assertEquals(4, result.storedRowDuplicates());
        assertEquals(3, result.sleepRowDuplicates());
        assertEquals(1, result.storedVersionedSamples());
        assertEquals(0, result.sleepVersionedSamples());
        assertEquals(2, result.tombstones());
        assertEquals(Integer.valueOf(1), result.tombstoneTypes().get(63L));
        assertEquals(Integer.valueOf(1), result.tombstoneTypes().get(118L));
        assertEquals(1, result.tombstoneSleepRows());
        assertEquals(2, result.retiredStoredSamples());
        assertEquals(1, result.retiredSleepSamples());
        assertEquals(1.2, result.quantities().get(0).canonicalValue(), 1e-9);
        assertFalse(result.toString().contains(coreUuid.toString()));
    }

    @Test
    public void separatesInBedUnionPreventsDoubleCountResolvesPrevailingStageAndRoundsOncePerStage() {
        HealthObservationSummary.Builder builder = new HealthObservationSummary.Builder("23S620", UTC);

        // Previous night separated by > 2h gap must NOT merge into latest session.
        builder.addCategory(UUID.randomUUID(), 63L, DAY_BASE - 86400, DAY_BASE - 86400 + 3600, 3L);

        // Latest night: 23:00 to 00:35 (95 minutes window with a 5-minute uncovered hole and an overlap).
        double nightStart = DAY_BASE + 23 * 3600.0;
        // Overlapping InBed row covering the full night — must NOT double-count into stage totals!
        builder.addCategory(UUID.randomUUID(), 63L, nightStart - 600, nightStart + 95 * 60, 0L);

        // Core: 0..30m (first arrival)
        builder.addCategory(UUID.randomUUID(), 63L, nightStart, nightStart + 30 * 60, 3L);
        // Overlapping Deep: 20..40m (overlaps Core for 10m; tie goes to Core, Deep wins 30..40m)
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 20 * 60, nightStart + 40 * 60, 4L);
        // Uncovered hole: 40..45m (5 minutes missing)
        // Awake: 45..50m (5m)
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 45 * 60, nightStart + 50 * 60, 2L);
        // REM split into 3 sub-minute-drifting pieces: 20s + 20s + 20s per segment wouldn't drift when summed in seconds.
        // Here 50..70m (20m) and 70..95m split into Core (25m)
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 50 * 60, nightStart + 70 * 60, 5L);
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 70 * 60, nightStart + 95 * 60, 3L);
        // Unclassified category value 99 must be counted explicitly without failing or inflating asleep.
        builder.addCategory(UUID.randomUUID(), 63L, nightStart + 10 * 60, nightStart + 12 * 60, 99L);

        HealthObservationSummary.Snapshot snapshot = builder.build();
        HealthSleepAggregator.SleepSessionSummary sleep = snapshot.sleep();

        assertTrue(sleep.sleepPresent());
        assertTrue(sleep.inBedPresent());
        assertEquals(Integer.valueOf(105), sleep.inBedMinutes()); // [nightStart - 10m, nightStart + 95m]
        assertEquals(55, sleep.coreMinutes());   // 30m + 25m
        assertEquals(10, sleep.deepMinutes());   // 30..40m (20..30m won by earlier-arriving Core)
        assertEquals(20, sleep.remMinutes());    // 50..70m
        assertEquals(5, sleep.awakeMinutes());   // 45..50m
        assertEquals(85, sleep.asleepMinutes()); // 55 + 10 + 20
        assertEquals(95, sleep.windowMinutes());
        assertEquals(90, sleep.maskedUnionMinutes());
        assertEquals(5, sleep.uncoveredMinutes());
        assertEquals(10, sleep.overlapMinutes());
        assertEquals(1, sleep.unclassifiedSleepRows());
        assertEquals(Integer.valueOf(2), sleep.stageRuns().get(3L)); // Core run 1 + Core run 2
        assertEquals(Integer.valueOf(1), sleep.stageRuns().get(4L));
        assertEquals(Integer.valueOf(1), sleep.stageRuns().get(2L));
        assertEquals(Integer.valueOf(1), sleep.stageRuns().get(5L));

        // Privacy checks: toString and toLogLine must never disclose durations/timestamps.
        String logLine = snapshot.toLogLine();
        assertTrue(logLine.contains("sleepPresent=true"));
        assertTrue(logLine.contains("sleepStageSpans=core:true deep:true rem:true inBed:true"));
        assertTrue(logLine.contains("values/UUIDs logged=false"));
        assertEquals("Health observation summary (values withheld)", snapshot.toString());
        assertEquals("Health sleep summary (values withheld)", sleep.toString());
    }

    @Test
    public void roundsOncePerStageInsteadOfPerRow() {
        HealthObservationSummary.Builder builder = new HealthObservationSummary.Builder("23S303", UTC);
        // Four 20-second REM rows spread across separate minutes (total 80 seconds -> rounds once to 1 min, not 0 min).
        double base = DAY_BASE + 3600.0;
        builder.addCategory(UUID.randomUUID(), 63L, base + 0, base + 20, 5L);
        builder.addCategory(UUID.randomUUID(), 63L, base + 60, base + 80, 5L);
        builder.addCategory(UUID.randomUUID(), 63L, base + 120, base + 140, 5L);
        builder.addCategory(UUID.randomUUID(), 63L, base + 180, base + 200, 5L);

        HealthSleepAggregator.SleepSessionSummary sleep = builder.build().sleep();
        assertTrue(sleep.sleepPresent());
        assertEquals(1, sleep.remMinutes()); // round(80/60) = 1 (per-row rounding would yield 0+0+0+0 = 0!)
        assertFalse(sleep.inBedPresent());
        assertNull(sleep.inBedMinutes());
    }

    @Test
    public void sleepDayBoundaryAt1800DistinguishesBothCandidateAttributionRules() {
        // Session from 2026-11-29 01:42 UTC to 2026-11-29 08:15 UTC
        double start = DAY_BASE + 1 * 3600 + 42 * 60;
        double end = DAY_BASE + 8 * 3600 + 15 * 60;

        HealthSleepAggregator.SleepDayWindow window = HealthSleepAggregator.sleepDayWindowFor(start, UTC);
        assertEquals(LocalDate.of(2026, 11, 28), window.startDate());
        assertEquals(LocalDate.of(2026, 11, 29),
                HealthSleepAggregator.attributeSleepDay(start, end, UTC,
                        NativeHealthSleepCatalog.DayBoundaryAttribution.MORNING_WAKE_DATE));
        assertEquals(LocalDate.of(2026, 11, 28),
                HealthSleepAggregator.attributeSleepDay(start, end, UTC,
                        NativeHealthSleepCatalog.DayBoundaryAttribution.BOUNDARY_START_DATE));

        // Session starting at 18:05 UTC belongs to the 18:00 window that opened the same calendar day.
        double eveningStart = DAY_BASE + 18 * 3600 + 5 * 60;
        assertEquals(LocalDate.of(2026, 11, 29),
                HealthSleepAggregator.sleepDayWindowFor(eveningStart, UTC).startDate());
    }

    @Test
    public void aggregatesMultiNightSevenDaySleepTrendAcross1800SleepDayBoundary() {
        HealthSampleDeduplicator dedup = new HealthSampleDeduplicator();
        // Add 9 nights across Nov 21 .. Nov 29 (each starting 23:00 and ending 06:30 next morning)
        // Expected: trailing 7 nights returned (wakeDateIso 2026-11-24 .. 2026-11-30), oldest -> newest.
        for (int nightIdx = 0; nightIdx < 9; nightIdx++) {
            double eveningBase = DAY_BASE - (8 - nightIdx) * 86400.0; // Nov 21 .. Nov 29
            double bedStart = eveningBase + 23 * 3600.0; // 23:00 (after 18:00 boundary)
            // Deep: 60m before midnight (23:00..00:00)
            dedup.addCategory(UUID.randomUUID(), 63L, bedStart, bedStart + 60 * 60, 4L);
            // Core: 240m after midnight (00:00..04:00, before 18:00 next day -> SAME sleep day!)
            dedup.addCategory(UUID.randomUUID(), 63L, bedStart + 60 * 60, bedStart + 300 * 60, 3L);
            // REM: (60 + nightIdx * 5)m
            double remSec = (60 + nightIdx * 5) * 60.0;
            dedup.addCategory(UUID.randomUUID(), 63L, bedStart + 300 * 60, bedStart + 300 * 60 + remSec, 5L);
            // Awake: 15m
            dedup.addCategory(UUID.randomUUID(), 63L,
                    bedStart + 300 * 60 + remSec, bedStart + 300 * 60 + remSec + 15 * 60, 2L);
            // InBed row must NOT be double-counted into stage totals
            dedup.addCategory(UUID.randomUUID(), 63L,
                    bedStart - 600, bedStart + 300 * 60 + remSec + 15 * 60, 0L);
        }

        var trend = HealthSleepAggregator.aggregateSevenDayTrend(dedup.finish().sleepCategories(), UTC);
        assertEquals(7, trend.size());
        assertEquals("2026-11-24", trend.get(0).wakeDateIso());
        assertEquals("2026-11-30", trend.get(6).wakeDateIso());
        assertEquals(60, trend.get(0).deepMinutes());
        assertEquals(240, trend.get(0).coreMinutes());
        assertEquals(70, trend.get(0).remMinutes()); // nightIdx=2 -> 60 + 10
        assertEquals(15, trend.get(0).awakeMinutes());
        assertEquals(370, trend.get(0).asleepMinutes()); // 60 + 240 + 70
        assertEquals(100, trend.get(6).remMinutes()); // nightIdx=8 -> 60 + 40
        assertEquals(400, trend.get(6).asleepMinutes()); // 60 + 240 + 100
        assertEquals("Health daily sleep (values withheld)", trend.get(0).toString());
    }

    @Test
    public void foreignBuildRemainsUnrecognizedAndNeverFabricatesSleep() {
        HealthObservationSummary.Builder builder = new HealthObservationSummary.Builder("24R365", UTC);
        builder.addCategory(UUID.randomUUID(), 63L, DAY_BASE, DAY_BASE + 3600, 3L);
        HealthObservationSummary.Snapshot snapshot = builder.build();
        assertEquals(1, snapshot.unrecognizedSamples());
        assertFalse(snapshot.sleep().sleepPresent());
        assertEquals(0, snapshot.uniqueSamples());
    }

    // --- Minimal protobuf builders for unit fixtures ---

    private static byte[] encodeChangeWithEntity(long entityCode) {
        byte[] idMsg = encodeVarintField(2, entityCode);
        return encodeBytesField(9, idMsg);
    }

    private static byte[] encodeDeletedCollection(UUID uuid, Long dataType, boolean includeDates) {
        byte[] uuidBytes = ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
        byte[] healthObj = encodeBytesField(1, uuidBytes);
        byte[] sample = concat(
                encodeBytesField(1, healthObj),
                dataType != null ? encodeVarintField(2, dataType) : new byte[0],
                includeDates ? encodeDoubleField(3, DAY_BASE) : new byte[0],
                includeDates ? encodeDoubleField(4, DAY_BASE + 60) : new byte[0]
        );
        byte[] deletedSample = encodeBytesField(1, sample);
        return encodeBytesField(9, deletedSample);
    }

    private static byte[] encodeVarintField(int field, long value) {
        return concat(encodeVarint(((long) field << 3)), encodeVarint(value));
    }

    private static byte[] encodeBytesField(int field, byte[] bytes) {
        return concat(encodeVarint(((long) field << 3) | 2), encodeVarint(bytes.length), bytes);
    }

    private static byte[] encodeDoubleField(int field, double value) {
        byte[] raw = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putDouble(value).array();
        return concat(encodeVarint(((long) field << 3) | 1), raw);
    }

    private static byte[] encodeVarint(long value) {
        byte[] tmp = new byte[10];
        int pos = 0;
        long v = value;
        while ((v & ~0x7FL) != 0) {
            tmp[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        tmp[pos++] = (byte) v;
        return java.util.Arrays.copyOf(tmp, pos);
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
