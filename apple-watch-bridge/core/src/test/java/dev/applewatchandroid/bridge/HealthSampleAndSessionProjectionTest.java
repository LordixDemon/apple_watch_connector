package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public final class HealthSampleAndSessionProjectionTest {

    // --- HealthProjectionThrottleTest ---

    @Test
    public void firstProjectionOnlyWaitsForTheCoalescingWindow() {
        assertEquals(HealthProjectionThrottle.COALESCE_MS, HealthProjectionThrottle.delay(HealthProjectionThrottle.NEVER, 0));
        assertEquals(HealthProjectionThrottle.COALESCE_MS, HealthProjectionThrottle.delay(HealthProjectionThrottle.NEVER, 123_456));
    }

    @Test
    public void burstsWaitForTheMinimumIntervalSinceTheLastProjectionEnded() {
        long end = 1_000_000;
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS, HealthProjectionThrottle.delay(end, end));
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS - 4_000, HealthProjectionThrottle.delay(end, end + 4_000));
        assertEquals(HealthProjectionThrottle.COALESCE_MS,
                HealthProjectionThrottle.delay(end, end + HealthProjectionThrottle.MIN_INTERVAL_MS));
        assertEquals(HealthProjectionThrottle.COALESCE_MS,
                HealthProjectionThrottle.delay(end, end + 10 * HealthProjectionThrottle.MIN_INTERVAL_MS));
    }

    @Test
    public void delayIsNeverShorterThanCoalescingOrLongerThanTheInterval() {
        long end = 50_000;
        for (long now = end - 1_000; now < end + 20_000; now += 37) {
            long delay = HealthProjectionThrottle.delay(end, now);
            assertTrue(delay >= HealthProjectionThrottle.COALESCE_MS);
            if (now >= end) {
                assertTrue(delay <= HealthProjectionThrottle.MIN_INTERVAL_MS);
            }
        }
    }

    @Test
    public void schedulerCoalescesInFlightArrivalsAndSpacesFollowUpByMinInterval() {
        var scheduler = new HealthProjectionThrottle.Scheduler();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(1_000));
        assertEquals(-1L, scheduler.requestSchedule(1_100));
        long token = scheduler.onTimerFired();
        assertTrue(token >= 0);
        // Arrivals during an in-flight projection must not start a parallel 250ms refresh.
        assertEquals(-1L, scheduler.requestSchedule(1_500));
        assertEquals(-1L, scheduler.requestSchedule(1_900));
        assertEquals(HealthProjectionThrottle.MIN_INTERVAL_MS, scheduler.onFinish(token, 2_000));
        // Duplicate arrivals while the 5s follow-up timer is armed stay coalesced.
        assertEquals(-1L, scheduler.requestSchedule(3_000));
        long nextToken = scheduler.onTimerFired();
        assertEquals(token, nextToken);
        // No new arrivals during the second pass -> idle after completion.
        assertEquals(-1L, scheduler.onFinish(nextToken, 7_500));
    }

    @Test
    public void schedulerRetriesWhenQueueRejectsAndIgnoresStaleFinishAfterReset() {
        var scheduler = new HealthProjectionThrottle.Scheduler();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(100));
        long token = scheduler.onTimerFired();
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.onSubmitRejected(token));
        long retried = scheduler.onTimerFired();
        assertEquals(token, retried);

        // Disconnect resets the scheduler while the projection is still in flight.
        scheduler.reset();
        // The stale worker completion must not pollute the next session's first projection delay.
        assertEquals(-1L, scheduler.onFinish(retried, 5_000));
        assertEquals(HealthProjectionThrottle.COALESCE_MS, scheduler.requestSchedule(5_010));
    }

    // --- HealthSampleProjectionTest ---

    private static HealthObservationRecord sample(int type, Double value, String kind) {
        return sample(type, 700000000d, 700000060d, value, null, null, List.of(), kind);
    }

    private static HealthObservationRecord sample(int type, double startRef, double endRef,
                                                  Double canonical, Double original, String originalUnit,
                                                  List<double[]> seriesDatums, String kind) {
        var header = new ByteArrayOutputStream();
        header.writeBytes(BridgeTestBytes.hex("0a120a10000102030405060708090a0b0c0d0e0f10"));
        BridgeTestProto.writeVarint(header, type);
        BridgeTestProto.writeFieldDouble(header, 3, startRef);
        BridgeTestProto.writeFieldDouble(header, 4, endRef);

        var quantity = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(quantity, 1, header.toByteArray());
        if (canonical != null) {
            BridgeTestProto.writeFieldDouble(quantity, 2, canonical);
        }
        if (original != null) {
            BridgeTestProto.writeFieldDouble(quantity, 3, original);
        }
        if (originalUnit != null) {
            BridgeTestProto.writeFieldString(quantity, 4, originalUnit);
        }
        for (double[] datum : seriesDatums) {
            var datumOut = new ByteArrayOutputStream();
            if (!Double.isNaN(datum[0])) {
                BridgeTestProto.writeFieldDouble(datumOut, 1, datum[0]); // endDate
            }
            if (!Double.isNaN(datum[1])) {
                BridgeTestProto.writeFieldDouble(datumOut, 2, datum[1]); // value
            }
            if (datum.length > 2 && !Double.isNaN(datum[2])) {
                BridgeTestProto.writeFieldDouble(datumOut, 3, datum[2]); // startDate
            }
            BridgeTestProto.writeFieldBytes(quantity, 12, datumOut.toByteArray());
        }

        int field = kind.equals("DELETED") ? 9 : 4;
        var collection = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(collection, field, quantity.toByteArray());
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(collection.size() + 8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }

    @Test
    public void convertsNativeRateAndCocoaTimeWithoutInventedDefaults() {
        var projection = new HealthSampleProjection("21S71", 1700000000000L);
        try (var record = sample(5, 1.25, "QUANTITY")) {
            projection.add(record);
        }
        var value = projection.samples().get(0);
        assertEquals(75, value.value(), 0);
        assertEquals(1678307260000L, value.end());
        assertEquals(HealthSampleProjection.Kind.HEART_RATE, value.kind());
        assertTrue(value.points().isEmpty());
        var missing = new HealthSampleProjection("21S71", 1700000000000L);
        try (var record = sample(7, null, "QUANTITY")) {
            missing.add(record);
        }
        assertTrue(missing.samples().isEmpty());
    }

    @Test
    public void restingHeartRateUsesCanonicalCountPerMinWithoutMultiplyingBySixty() {
        var projection = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(118, 700000000d, 700000000d, 58.0, null, null, List.of(), "QUANTITY")) {
            projection.add(record);
        }
        assertEquals(1, projection.samples().size());
        var sample = projection.samples().get(0);
        assertEquals(HealthSampleProjection.Kind.RESTING_HEART_RATE, sample.kind());
        assertEquals(58.0, sample.value(), 1e-6);
        assertTrue(sample.points().isEmpty());

        // Reject out-of-range bpm <= 0 or > 300
        for (double bad : new double[]{0.0, -5.0, 300.5}) {
            var invalid = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(118, 700000000d, 700000000d, bad, null, null, List.of(), "QUANTITY")) {
                invalid.add(record);
            }
            assertTrue(invalid.samples().isEmpty());
        }

        // Accept originalValue in count/s via conversion to bpm
        var fromSec = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(118, 700000000d, 700000000d, null, 0.95, "count/s", List.of(), "QUANTITY")) {
            fromSec.add(record);
        }
        assertEquals(1, fromSec.samples().size());
        assertEquals(57.0, fromSec.samples().get(0).value(), 1e-6);
    }

    @Test
    public void originalValueFallbackConvertsSupportedUnitsAndRejectsUnknownUnits() {
        var distMi = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(8, 700000000d, 700000060d, null, 2.0, "mi", List.of(), "QUANTITY")) {
            distMi.add(record);
        }
        assertEquals(1, distMi.samples().size());
        assertEquals(3218.688, distMi.samples().get(0).value(), 1e-6);

        var energyKj = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(10, 700000000d, 700000060d, Double.NaN, 418.4, "kJ", List.of(), "QUANTITY")) {
            energyKj.add(record);
        }
        assertEquals(1, energyKj.samples().size());
        assertEquals(100.0, energyKj.samples().get(0).value(), 1e-6);

        var hrBpm = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(5, 700000000d, 700000060d, null, 72.0, "count/min", List.of(), "QUANTITY")) {
            hrBpm.add(record);
        }
        assertEquals(1, hrBpm.samples().size());
        assertEquals(72.0, hrBpm.samples().get(0).value(), 1e-6);

        var unknownUnit = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(8, 700000000d, 700000060d, null, 10.0, "furlong", List.of(), "QUANTITY")) {
            unknownUnit.add(record);
        }
        assertTrue(unknownUnit.samples().isEmpty());
    }

    @Test
    public void quantitySeriesFallbackSumsCumulativeKindsAndExtractsHeartRateSeriesPoints() {
        // Cumulative steps series: 100 + 250 + 50 = 400
        var steps = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(7, 700000000d, 700000060d, null, null, null,
                List.of(new double[]{700000010d, 100d}, new double[]{700000030d, 250d}, new double[]{700000050d, 50d}),
                "QUANTITY")) {
            steps.add(record);
        }
        assertEquals(1, steps.samples().size());
        assertEquals(400.0, steps.samples().get(0).value(), 1e-6);
        assertTrue(steps.samples().get(0).points().isEmpty());

        // Cumulative distance & active energy series
        var dist = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(8, 700000000d, 700000060d, null, null, null,
                List.of(new double[]{700000020d, 120.5}, new double[]{700000050d, 79.5}), "QUANTITY")) {
            dist.add(record);
        }
        assertEquals(200.0, dist.samples().get(0).value(), 1e-6);

        var energy = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(10, 700000000d, 700000060d, null, null, null,
                List.of(new double[]{700000020d, 12.25}, new double[]{700000050d, 7.75}), "QUANTITY")) {
            energy.add(record);
        }
        assertEquals(20.0, energy.samples().get(0).value(), 1e-6);

        // Heart Rate series: unsorted in-range points + out-of-range point + invalid bpm > 300
        var hr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sample(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new double[]{700000050d, 1.5},    // 90 bpm @ +50s
                        new double[]{700000010d, 1.2},    // 72 bpm @ +10s
                        new double[]{699999990d, 1.0},    // before start -> skipped
                        new double[]{700000030d, 6.0},    // 360 bpm > 300 -> skipped
                        new double[]{700000030d, 1.35}    // 81 bpm @ +30s
                ), "QUANTITY")) {
            hr.add(record);
        }
        assertEquals(1, hr.samples().size());
        var hrSample = hr.samples().get(0);
        assertEquals(90.0, hrSample.value(), 1e-6);
        assertEquals(3, hrSample.points().size());
        assertEquals(HealthSampleProjection.unixMillis(700000010d), hrSample.points().get(0).timestampMs());
        assertEquals(72.0, hrSample.points().get(0).value(), 1e-6);
        assertEquals(HealthSampleProjection.unixMillis(700000030d), hrSample.points().get(1).timestampMs());
        assertEquals(81.0, hrSample.points().get(1).value(), 1e-6);
        assertEquals(HealthSampleProjection.unixMillis(700000050d), hrSample.points().get(2).timestampMs());
        assertEquals(90.0, hrSample.points().get(2).value(), 1e-6);
        assertFalse(hrSample.points().get(0).toString().contains("72"));
        assertThrows(UnsupportedOperationException.class, () -> hrSample.points().clear());
    }

    private record RawDatum(Double endRef, Double value, Double startRef) { }

    private static HealthObservationRecord sampleWithRawDatums(
            int type, double startRef, double endRef,
            Double canonical, Double original, String originalUnit,
            List<RawDatum> seriesDatums, String kind) {
        var header = new ByteArrayOutputStream();
        header.writeBytes(BridgeTestBytes.hex("0a120a10000102030405060708090a0b0c0d0e0f10"));
        BridgeTestProto.writeVarint(header, type);
        BridgeTestProto.writeFieldDouble(header, 3, startRef);
        BridgeTestProto.writeFieldDouble(header, 4, endRef);

        var quantity = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(quantity, 1, header.toByteArray());
        if (canonical != null) {
            BridgeTestProto.writeFieldDouble(quantity, 2, canonical);
        }
        if (original != null) {
            BridgeTestProto.writeFieldDouble(quantity, 3, original);
        }
        if (originalUnit != null) {
            BridgeTestProto.writeFieldString(quantity, 4, originalUnit);
        }
        for (RawDatum datum : seriesDatums) {
            var datumOut = new ByteArrayOutputStream();
            if (datum.endRef() != null) {
                BridgeTestProto.writeFieldDouble(datumOut, 1, datum.endRef());
            }
            if (datum.value() != null) {
                BridgeTestProto.writeFieldDouble(datumOut, 2, datum.value());
            }
            if (datum.startRef() != null) {
                BridgeTestProto.writeFieldDouble(datumOut, 3, datum.startRef());
            }
            BridgeTestProto.writeFieldBytes(quantity, 12, datumOut.toByteArray());
        }

        int field = kind.equals("DELETED") ? 9 : 4;
        var collection = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(collection, field, quantity.toByteArray());
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(collection.size() + 8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }

    @Test
    public void seriesOnlyHeartRateWithAllOutOfRangeFutureOrNanTimestampsIsDropped() {
        var projection = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(699999990d, 1.2, null),               // before start
                        new RawDatum(700000120d, 1.3, null),               // after end
                        new RawDatum(900000000d, 1.4, null),               // far future
                        new RawDatum(Double.NaN, 1.25, null),              // NaN end timestamp
                        new RawDatum(null, 1.15, Double.POSITIVE_INFINITY), // Inf start timestamp
                        new RawDatum(700000030d, 1.1, Double.NaN)          // NaN start timestamp
                ), "QUANTITY")) {
            projection.add(record);
        }
        assertTrue(projection.samples().isEmpty());

        // Untimestamped datum may still populate scalar fallback, and subsequent out-of-range timestamped datum must not overwrite it
        var mixed = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(null, 1.25, null),        // 75 bpm, untimestamped
                        new RawDatum(700000120d, 2.0, null)    // 120 bpm, after end -> ignored
                ), "QUANTITY")) {
            mixed.add(record);
        }
        assertEquals(1, mixed.samples().size());
        assertEquals(75.0, mixed.samples().get(0).value(), 1e-6);
        assertTrue(mixed.samples().get(0).points().isEmpty());
    }

    @Test
    public void heartRateAndRestingHeartRateBelowHalfBpmAreRejected() {
        // Heart Rate scalar (canonical count/s and original count/min) & series < 0.5 bpm
        for (double badBpm : new double[]{0.2, 0.49, 300.1}) {
            var hrCanonical = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(5, 700000000d, 700000060d, badBpm / 60.0, null, null, List.of(), "QUANTITY")) {
                hrCanonical.add(record);
            }
            assertTrue(hrCanonical.samples().isEmpty());

            var hrOriginal = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(5, 700000000d, 700000060d, null, badBpm, "count/min", List.of(), "QUANTITY")) {
                hrOriginal.add(record);
            }
            assertTrue(hrOriginal.samples().isEmpty());

            var hrSeries = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                    List.of(new RawDatum(700000020d, badBpm / 60.0, null)), "QUANTITY")) {
                hrSeries.add(record);
            }
            assertTrue(hrSeries.samples().isEmpty());

            var rhrCanonical = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(118, 700000000d, 700000000d, badBpm, null, null, List.of(), "QUANTITY")) {
                rhrCanonical.add(record);
            }
            assertTrue(rhrCanonical.samples().isEmpty());

            var rhrSeries = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(118, 700000000d, 700000000d, null, null, null,
                    List.of(new RawDatum(700000000d, badBpm, null)), "QUANTITY")) {
                rhrSeries.add(record);
            }
            assertTrue(rhrSeries.samples().isEmpty());
        }

        // Exact boundaries 0.5 bpm (rounds to 1) and 300.0 bpm are accepted
        for (double okBpm : new double[]{0.5, 300.0}) {
            var hrOk = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(5, 700000000d, 700000060d, okBpm / 60.0, null, null, List.of(), "QUANTITY")) {
                hrOk.add(record);
            }
            assertEquals(1, hrOk.samples().size());
            assertEquals(okBpm, hrOk.samples().get(0).value(), 1e-6);

            var rhrOk = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sample(118, 700000000d, 700000000d, okBpm, null, null, List.of(), "QUANTITY")) {
                rhrOk.add(record);
            }
            assertEquals(1, rhrOk.samples().size());
            assertEquals(okBpm, rhrOk.samples().get(0).value(), 1e-6);
        }
    }

    @Test
    public void duplicateTimestampHeartRateSeriesDeduplicatesKeepingLatestBpm() {
        var hr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(700000050d, 1.5, null),     // 90 bpm @ +50s
                        new RawDatum(700000020d, 1.2, null),     // 72 bpm @ +20s
                        new RawDatum(700000020d, 1.4, null),     // 84 bpm @ +20s (latest for +20s)
                        new RawDatum(700000020d, 0.2 / 60, null), // 0.2 bpm -> invalid, must not clobber 84 bpm
                        new RawDatum(700000050d, 1.6, null)      // 96 bpm @ +50s (latest for +50s)
                ), "QUANTITY")) {
            hr.add(record);
        }
        assertEquals(1, hr.samples().size());
        var sample = hr.samples().get(0);
        assertEquals(2, sample.points().size());
        assertEquals(HealthSampleProjection.unixMillis(700000020d), sample.points().get(0).timestampMs());
        assertEquals(84.0, sample.points().get(0).value(), 1e-6);
        assertEquals(HealthSampleProjection.unixMillis(700000050d), sample.points().get(1).timestampMs());
        assertEquals(96.0, sample.points().get(1).value(), 1e-6);
        assertEquals(96.0, sample.value(), 1e-6);
    }

    @Test
    public void cumulativeSeriesRejectsNegativeNonFiniteMissingAndOutOfRangeTimestampDatums() {
        // Negative datum in STEPS ([100, -40]) and ACTIVE_ENERGY ([50, -10])
        var negSteps = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(7, 700000000d, 700000060d, null, null, null,
                List.of(new RawDatum(700000010d, 100.0, null), new RawDatum(700000030d, -40.0, null)), "QUANTITY")) {
            negSteps.add(record);
        }
        assertTrue(negSteps.samples().isEmpty());

        var negEnergy = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(10, 700000000d, 700000060d, null, null, null,
                List.of(new RawDatum(700000010d, 50.0, null), new RawDatum(700000030d, -10.0, null)), "QUANTITY")) {
            negEnergy.add(record);
        }
        assertTrue(negEnergy.samples().isEmpty());

        // NaN, +Inf, and missing value datums
        for (Double badVal : new Double[]{Double.NaN, Double.POSITIVE_INFINITY, null}) {
            var badSteps = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(7, 700000000d, 700000060d, null, null, null,
                    List.of(new RawDatum(700000010d, 100.0, null), new RawDatum(700000030d, badVal, null)), "QUANTITY")) {
                badSteps.add(record);
            }
            assertTrue(badSteps.samples().isEmpty());

            var badEnergy = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(10, 700000000d, 700000060d, null, null, null,
                    List.of(new RawDatum(700000010d, 12.0, null), new RawDatum(700000030d, badVal, null)), "QUANTITY")) {
                badEnergy.add(record);
            }
            assertTrue(badEnergy.samples().isEmpty());
        }

        // Out-of-range or NaN timestamp datums on STEPS and ACTIVE_ENERGY
        for (RawDatum badTs : List.of(
                new RawDatum(699999990d, 50.0, null),
                new RawDatum(700000120d, 50.0, null),
                new RawDatum(Double.NaN, 50.0, null),
                new RawDatum(null, 50.0, 700000120d),
                new RawDatum(700000020d, 50.0, 700000040d))) {
            var badStepTs = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(7, 700000000d, 700000060d, null, null, null,
                    List.of(new RawDatum(700000010d, 100.0, null), badTs), "QUANTITY")) {
                badStepTs.add(record);
            }
            assertTrue(badStepTs.samples().isEmpty());

            var badEnergyTs = new HealthSampleProjection("23S620", 1700000000000L);
            try (var record = sampleWithRawDatums(10, 700000000d, 700000060d, null, null, null,
                    List.of(new RawDatum(700000010d, 10.0, null), badTs), "QUANTITY")) {
                badEnergyTs.add(record);
            }
            assertTrue(badEnergyTs.samples().isEmpty());
        }

        // Valid untimestamped cumulative datums still sum cleanly
        var untimedSteps = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(7, 700000000d, 700000060d, null, null, null,
                List.of(new RawDatum(null, 100.0, null), new RawDatum(null, 50.0, null)), "QUANTITY")) {
            untimedSteps.add(record);
        }
        assertEquals(1, untimedSteps.samples().size());
        assertEquals(150.0, untimedSteps.samples().get(0).value(), 1e-6);
    }

    @Test
    public void deletesAndConflictingVariantsSuppressValuesInEitherOrder() {
        for (boolean deleteFirst : new boolean[]{false, true}) {
            var projection = new HealthSampleProjection("21S71", 1700000000000L);
            try (var value = sample(7, 12d, "QUANTITY"); var deleted = sample(7, null, "DELETED")) {
                projection.add(deleteFirst ? deleted : value);
                projection.add(deleteFirst ? value : deleted);
            }
            assertTrue(projection.samples().isEmpty());
            assertEquals(1, projection.excluded().size());
        }
        var conflict = new HealthSampleProjection("21S71", 1700000000000L);
        try (var first = sample(7, 12d, "QUANTITY"); var second = sample(7, 13d, "QUANTITY")) {
            conflict.add(first);
            conflict.add(second);
        }
        assertTrue(conflict.samples().isEmpty());
        assertEquals(1, conflict.excluded().size());
    }

    @Test
    public void futureNonfiniteFractionalStepsAndForeignSchemasAreHeld() {
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1, 2.5}) {
            var projection = new HealthSampleProjection("21S71", 1700000000000L);
            try (var record = sample(7, value, "QUANTITY")) {
                projection.add(record);
            }
            assertTrue(projection.samples().isEmpty());
        }
        for (var projection : new HealthSampleProjection[]{
                new HealthSampleProjection("unknown", 1700000000000L),
                new HealthSampleProjection("21S71", 1600000000000L)}) {
            try (var record = sample(5, 1d, "QUANTITY")) {
                projection.add(record);
            }
            assertTrue(projection.samples().isEmpty());
        }
    }

    @Test
    public void projectsOxygenSaturationAndBodyFatFromCanonicalFractionsAndOriginalPercentages() {
        // SpO2 (14): canonical 0.98 -> 98%, 1.0 -> 100%, original 97.5 "%" -> 97.5%, original 0.96 "%" -> 96%
        var spo2Canon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, 0.98, null, null, List.of(), "QUANTITY")) {
            spo2Canon.add(r);
        }
        assertEquals(1, spo2Canon.samples().size());
        assertEquals(HealthSampleProjection.Kind.OXYGEN_SATURATION, spo2Canon.samples().get(0).kind());
        assertEquals(98.0, spo2Canon.samples().get(0).value(), 1e-6);

        var spo2Full = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, 1.0, null, null, List.of(), "QUANTITY")) {
            spo2Full.add(r);
        }
        assertEquals(100.0, spo2Full.samples().get(0).value(), 1e-6);

        var spo2OrigPct = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 97.5, "%", List.of(), "QUANTITY")) {
            spo2OrigPct.add(r);
        }
        assertEquals(97.5, spo2OrigPct.samples().get(0).value(), 1e-6);

        var spo2OrigFrac = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 0.96, "%", List.of(), "QUANTITY")) {
            spo2OrigFrac.add(r);
        }
        assertEquals(96.0, spo2OrigFrac.samples().get(0).value(), 1e-6);

        // Reject out-of-range canonical (>1.0, <=0) and original (>100, <=0)
        for (double badCanon : new double[]{0.0, -0.1, 1.05}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(14, 700000000d, 700000000d, badCanon, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }
        var badSpo2Orig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 100.1, "%", List.of(), "QUANTITY")) {
            badSpo2Orig.add(r);
        }
        assertTrue(badSpo2Orig.samples().isEmpty());

        // Body Fat (1): canonical 0.185 -> 18.5%, original 22.5 "%" -> 22.5%, rejects 0 and 1.05 canonical
        var bfCanon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, 0.185, null, null, List.of(), "QUANTITY")) {
            bfCanon.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.BODY_FAT, bfCanon.samples().get(0).kind());
        assertEquals(18.5, bfCanon.samples().get(0).value(), 1e-6);

        var bfOrig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, null, 22.5, "%", List.of(), "QUANTITY")) {
            bfOrig.add(r);
        }
        assertEquals(22.5, bfOrig.samples().get(0).value(), 1e-6);

        var bfBad = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, 1.05, null, null, List.of(), "QUANTITY")) {
            bfBad.add(r);
        }
        assertTrue(bfBad.samples().isEmpty());
    }

    @Test
    public void projectsVitalsBodyMeasurementsAndBloodGlucoseWithRangeAndUnitChecks() {
        // Respiratory Rate (61): canonical count/s -> *60, original count/min -> identity, valid (0, 120]
        var rrCanon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, 0.25, null, null, List.of(), "QUANTITY")) {
            rrCanon.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.RESPIRATORY_RATE, rrCanon.samples().get(0).kind());
        assertEquals(15.0, rrCanon.samples().get(0).value(), 1e-6);

        var rrOrig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, null, 18.5, "count/min", List.of(), "QUANTITY")) {
            rrOrig.add(r);
        }
        assertEquals(18.5, rrOrig.samples().get(0).value(), 1e-6);

        var rrBad = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, null, 121.0, "count/min", List.of(), "QUANTITY")) {
            rrBad.add(r);
        }
        assertTrue(rrBad.samples().isEmpty());

        // VO2 Max (124): canonical ml/(kg*min), valid (0, 100] (Health Connect cap)
        var vo2 = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(124, 700000000d, 700000000d, 52.4, null, null, List.of(), "QUANTITY")) {
            vo2.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.VO2_MAX, vo2.samples().get(0).kind());
        assertEquals(52.4, vo2.samples().get(0).value(), 1e-6);

        for (double badVo2 : new double[]{0.0, -1.0, 100.1}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(124, 700000000d, 700000000d, badVo2, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }

        // Body Temperature (62) & Basal Body Temperature (90): degC / degF fallback, valid [25, 45]
        var tempC = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(62, 700000000d, 700000000d, 36.7, null, null, List.of(), "QUANTITY")) {
            tempC.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.BODY_TEMPERATURE, tempC.samples().get(0).kind());
        assertEquals(36.7, tempC.samples().get(0).value(), 1e-6);

        var basalF = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(90, 700000000d, 700000000d, null, 98.6, "degF", List.of(), "QUANTITY")) {
            basalF.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.BASAL_BODY_TEMPERATURE, basalF.samples().get(0).kind());
        assertEquals(37.0, basalF.samples().get(0).value(), 1e-6);

        for (double badTemp : new double[]{24.9, 45.1}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(62, 700000000d, 700000000d, badTemp, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }

        // Body Mass (3) & Lean Body Mass (4): kg / lb / g, valid (0, 500]
        var weightLb = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(3, 700000000d, 700000000d, null, 150.0, "lb", List.of(), "QUANTITY")) {
            weightLb.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.BODY_MASS, weightLb.samples().get(0).kind());
        assertEquals(68.0388555, weightLb.samples().get(0).value(), 1e-6);

        var lbmG = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(4, 700000000d, 700000000d, null, 60_000.0, "g", List.of(), "QUANTITY")) {
            lbmG.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.LEAN_BODY_MASS, lbmG.samples().get(0).kind());
        assertEquals(60.0, lbmG.samples().get(0).value(), 1e-6);

        var badWeight = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(3, 700000000d, 700000000d, 500.1, null, null, List.of(), "QUANTITY")) {
            badWeight.add(r);
        }
        assertTrue(badWeight.samples().isEmpty());

        // Height (2): m / cm / ft / in, valid (0.2, 3.0]
        var heightCm = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 178.0, "cm", List.of(), "QUANTITY")) {
            heightCm.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.HEIGHT, heightCm.samples().get(0).kind());
        assertEquals(1.78, heightCm.samples().get(0).value(), 1e-6);

        var heightFt = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 6.0, "ft", List.of(), "QUANTITY")) {
            heightFt.add(r);
        }
        assertEquals(1.8288, heightFt.samples().get(0).value(), 1e-6);

        var heightIn = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 70.0, "in", List.of(), "QUANTITY")) {
            heightIn.add(r);
        }
        assertEquals(1.778, heightIn.samples().get(0).value(), 1e-6);

        for (double badHeight : new double[]{0.2, 3.01}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(2, 700000000d, 700000000d, badHeight, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }

        // Blood Glucose (15): mg/dL, mmol/L, mmol<180.15588000005408>/L, valid (0, 50 mmol/L]
        var bgMg = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, 98.0, null, null, List.of(), "QUANTITY")) {
            bgMg.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.BLOOD_GLUCOSE, bgMg.samples().get(0).kind());
        assertEquals(98.0, bgMg.samples().get(0).value(), 1e-6);

        var bgMmol = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, null, 5.5, "mmol/L", List.of(), "QUANTITY")) {
            bgMmol.add(r);
        }
        assertEquals(5.5 * 18.015588, bgMmol.samples().get(0).value(), 1e-6);

        var bgMolar = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, null, 6.0, "mmol<180.15588000005408>/L", List.of(), "QUANTITY")) {
            bgMolar.add(r);
        }
        assertEquals(6.0 * 18.015588, bgMolar.samples().get(0).value(), 1e-6);

        for (double badBg : new double[]{0.0, -5.0, 901.0, 1500.0}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(15, 700000000d, 700000000d, badBg, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }
    }

    @Test
    public void projectsCumulativeIntervalsMultiSportDistanceAndRejectsZeroLengthIntervals() {
        // Floors Climbed (12): cumulative, end > start, (0, 10_000]
        var floors = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(12, 700000000d, 700000060d, 5.0, null, null, List.of(), "QUANTITY")) {
            floors.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.FLOORS_CLIMBED, floors.samples().get(0).kind());
        assertEquals(5.0, floors.samples().get(0).value(), 1e-6);

        var floorsSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(12, 700000000d, 700000000d, 5.0, null, null, List.of(), "QUANTITY")) {
            floorsSameTs.add(r);
        }
        assertTrue(floorsSameTs.samples().isEmpty());

        var floorsNegSeries = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sampleWithRawDatums(12, 700000000d, 700000060d, null, null, null,
                List.of(new RawDatum(700000020d, 3.0, null), new RawDatum(700000040d, -1.0, null)), "QUANTITY")) {
            floorsNegSeries.add(r);
        }
        assertTrue(floorsNegSeries.samples().isEmpty());

        // Hydration (87): cumulative mL / L / fl_oz_us, end > start, (0, 20_000]
        var waterL = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, null, 0.75, "L", List.of(), "QUANTITY")) {
            waterL.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.HYDRATION, waterL.samples().get(0).kind());
        assertEquals(750.0, waterL.samples().get(0).value(), 1e-6);

        var waterOz = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, null, 8.0, "fl_oz_us", List.of(), "QUANTITY")) {
            waterOz.add(r);
        }
        assertEquals(8.0 * 29.5735295625, waterOz.samples().get(0).value(), 1e-6);

        var waterSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000000d, 250.0, null, null, List.of(), "QUANTITY")) {
            waterSameTs.add(r);
        }
        assertTrue(waterSameTs.samples().isEmpty());

        var waterTooHigh = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, 20_001.0, null, null, List.of(), "QUANTITY")) {
            waterTooHigh.add(r);
        }
        assertTrue(waterTooHigh.samples().isEmpty());

        // Wheelchair Pushes (101): integer count, end > start, (0, 1_000_000]
        var pushes = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(101, 700000000d, 700000060d, 120.0, null, null, List.of(), "QUANTITY")) {
            pushes.add(r);
        }
        assertEquals(HealthSampleProjection.Kind.WHEELCHAIR_PUSHES, pushes.samples().get(0).kind());
        assertEquals(120.0, pushes.samples().get(0).value(), 1e-6);

        for (double badPush : new double[]{0.0, -5.0, 12.5, 1_000_001.0}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(101, 700000000d, 700000060d, badPush, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue(p.samples().isEmpty());
        }
        var pushesSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(101, 700000000d, 700000000d, 50.0, null, null, List.of(), "QUANTITY")) {
            pushesSameTs.add(r);
        }
        assertTrue(pushesSameTs.samples().isEmpty());

        // All 9 Watch distance codes map to WALKING_DISTANCE and reject 0 / >1_000_000 / start == end
        for (int code : new int[]{8, 83, 110, 113, 138, 294, 295, 296, 297}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(code, 700000000d, 700000060d, 420.5, null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertEquals("code " + code, 1, p.samples().size());
            assertEquals(HealthSampleProjection.Kind.WALKING_DISTANCE, p.samples().get(0).kind());
            assertEquals(420.5, p.samples().get(0).value(), 1e-6);
        }
        var badDistZero = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(83, 700000000d, 700000060d, 0.0, null, null, List.of(), "QUANTITY")) {
            badDistZero.add(r);
        }
        assertTrue(badDistZero.samples().isEmpty());

        var badDistHigh = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(83, 700000000d, 700000060d, 1_000_001.0, null, null, List.of(), "QUANTITY")) {
            badDistHigh.add(r);
        }
        assertTrue(badDistHigh.samples().isEmpty());
    }

    @Test
    public void projectsPowerSpeedAndCyclingCadenceWithSeriesExtractionAndDeduplication() {
        // Power (270 Running, 280 Cycling): W / kW, [0, 5_000], series points sorted & deduped
        var powerSeries = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sampleWithRawDatums(270, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(700000040d, 310.0, null),
                        new RawDatum(700000010d, 250.0, null),
                        new RawDatum(700000010d, 265.0, null),
                        new RawDatum(700000020d, 5500.0, null) // out of range -> skipped
                ), "QUANTITY")) {
            powerSeries.add(r);
        }
        assertEquals(1, powerSeries.samples().size());
        var pSample = powerSeries.samples().get(0);
        assertEquals(HealthSampleProjection.Kind.POWER, pSample.kind());
        assertEquals(2, pSample.points().size());
        assertEquals(265.0, pSample.points().get(0).value(), 1e-6);
        assertEquals(310.0, pSample.points().get(1).value(), 1e-6);
        assertEquals(310.0, pSample.value(), 1e-6);

        var cyclingPower = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(280, 700000000d, 700000000d, null, 0.25, "kW", List.of(), "QUANTITY")) {
            cyclingPower.add(r);
        }
        assertEquals(250.0, cyclingPower.samples().get(0).value(), 1e-6);

        // Speed (187, 274, 281, 301, 302, 303): m/s, km/hr, mi/hr, [0, 100]
        for (int code : new int[]{187, 274, 281, 301, 302, 303}) {
            var sp = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(code, 700000000d, 700000000d, 3.2, null, null, List.of(), "QUANTITY")) {
                sp.add(r);
            }
            assertEquals("code " + code, 1, sp.samples().size());
            assertEquals(HealthSampleProjection.Kind.SPEED, sp.samples().get(0).kind());
        }
        var speedKmHr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(281, 700000000d, 700000060d, null, 36.0, "km/hr", List.of(), "QUANTITY")) {
            speedKmHr.add(r);
        }
        assertEquals(10.0, speedKmHr.samples().get(0).value(), 1e-6);

        var speedMiHr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(274, 700000000d, 700000060d, null, 10.0, "mi/hr", List.of(), "QUANTITY")) {
            speedMiHr.add(r);
        }
        assertEquals(4.4704, speedMiHr.samples().get(0).value(), 1e-6);

        var badSpeed = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(281, 700000000d, 700000060d, 100.1, null, null, List.of(), "QUANTITY")) {
            badSpeed.add(r);
        }
        assertTrue(badSpeed.samples().isEmpty());

        // Cycling Cadence (282): count/min, [0, 300], series points
        var cadence = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sampleWithRawDatums(282, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(700000020d, 85.0, null),
                        new RawDatum(700000050d, 92.5, null),
                        new RawDatum(700000050d, 95.0, null)
                ), "QUANTITY")) {
            cadence.add(r);
        }
        assertEquals(1, cadence.samples().size());
        assertEquals(HealthSampleProjection.Kind.CYCLING_CADENCE, cadence.samples().get(0).kind());
        assertEquals(2, cadence.samples().get(0).points().size());
        assertEquals(95.0, cadence.samples().get(0).value(), 1e-6);

        var badCadence = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(282, 700000000d, 700000000d, 300.1, null, null, List.of(), "QUANTITY")) {
            badCadence.add(r);
        }
        assertTrue(badCadence.samples().isEmpty());
    }

    @Test
    public void explicitlyUnmappedClinicalTypesAreNeverProjected() {
        // HRV SDNN (139), Basal Energy (9), Blood Pressure Systolic/Diastolic (16/17), Wrist Temp (256)
        int[] forbiddenCodes = {139, 9, 16, 17, 256};
        double[] values = {65.0, 120.0, 120.0, 80.0, 36.5};
        for (int i = 0; i < forbiddenCodes.length; i++) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(forbiddenCodes[i], 700000000d, 700000060d, values[i], null, null, List.of(), "QUANTITY")) {
                p.add(r);
            }
            assertTrue("Code " + forbiddenCodes[i] + " must NOT map to Health Connect", p.samples().isEmpty());
        }
    }

    // --- HealthSessionProjectionTest ---

    private static final long SESSION_NOW = 1700000000000L;

    private static HealthObservationRecord stage(int id, int value, double start, double end) {
        byte[] uuid = ByteBuffer.allocate(16).putLong(1).putLong(id).array();
        byte[] sample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, uuid)),
                BridgeTestProto.fieldVarint(2, 63),
                BridgeTestProto.fieldDouble(3, 700000000 + start),
                BridgeTestProto.fieldDouble(4, 700000000 + end));
        byte[] wire = BridgeTestProto.fieldBytes(3, BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, sample),
                BridgeTestProto.fieldVarint(2, value)));
        return HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(wire.length + 8).putInt(3).putInt(0).put(wire).array());
    }

    private static void addStage(HealthSessionProjection projection, int id, int value, double start, double end) {
        try (var record = stage(id, value, start, end)) {
            projection.add(record);
        }
    }

    @Test
    public void workoutProjectionPreservesTypeAndDates() {
        byte[] id = new byte[16];
        id[15] = 1;
        byte[] sample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, id)),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                BridgeTestProto.fieldDouble(3, 700000000),
                BridgeTestProto.fieldDouble(4, 700001800));
        byte[] wire = BridgeTestProto.fieldBytes(5, BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, sample),
                BridgeTestProto.fieldVarint(2, 52),
                BridgeTestProto.fieldDouble(4, 1800),
                BridgeTestProto.fieldDouble(5, 120),
                BridgeTestProto.fieldDouble(6, 1500)));
        try (var record = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(wire.length + 8).putInt(5).putInt(0).put(wire).array())) {
            var projection = new HealthSessionProjection("21S71", SESSION_NOW);
            projection.add(record);
            var workout = projection.workouts().get(0);
            assertEquals(52, workout.activity());
            assertEquals(1800000, workout.end() - workout.start());
            assertNull(workout.indoor());
            assertNull(workout.swimmingLocationType());
        }
    }

    @Test
    public void workoutProjectionCarriesIndoorAndSwimmingLocationMetadata() {
        byte[] id1 = new byte[16];
        id1[15] = 2;
        byte[] indoorPair = BridgeTestBytes.concat(BridgeTestProto.fieldString(1, "HKIndoorWorkout"), BridgeTestProto.fieldVarint(4, 1));
        byte[] runSample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, id1), BridgeTestProto.fieldBytes(2, BridgeTestProto.fieldBytes(1, indoorPair)))),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                BridgeTestProto.fieldDouble(3, 700000000),
                BridgeTestProto.fieldDouble(4, 700001800));
        byte[] runWire = BridgeTestProto.fieldBytes(5, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, runSample), BridgeTestProto.fieldVarint(2, 37), BridgeTestProto.fieldDouble(4, 1800)));

        byte[] id2 = new byte[16];
        id2[15] = 3;
        byte[] swimPair = BridgeTestBytes.concat(BridgeTestProto.fieldString(1, "HKSwimmingLocationType"), BridgeTestProto.fieldVarint(4, 2));
        byte[] swimSample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, id2), BridgeTestProto.fieldBytes(2, BridgeTestProto.fieldBytes(1, swimPair)))),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                BridgeTestProto.fieldDouble(3, 700002000),
                BridgeTestProto.fieldDouble(4, 700003800));
        byte[] swimWire = BridgeTestProto.fieldBytes(5, BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, swimSample),
                BridgeTestProto.fieldVarint(2, 46),
                BridgeTestProto.fieldDouble(4, 1800),
                BridgeTestProto.fieldDouble(10, 520),
                BridgeTestProto.fieldDouble(11, 3)));

        byte[] id3 = new byte[16];
        id3[15] = 4;
        byte[] badSwimPair = BridgeTestBytes.concat(BridgeTestProto.fieldString(1, "HKSwimmingLocationType"), BridgeTestProto.fieldVarint(4, 9));
        byte[] badSwimSample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, id3), BridgeTestProto.fieldBytes(2, BridgeTestProto.fieldBytes(1, badSwimPair)))),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                BridgeTestProto.fieldDouble(3, 700004000),
                BridgeTestProto.fieldDouble(4, 700005800));
        byte[] badSwimWire = BridgeTestProto.fieldBytes(5, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, badSwimSample), BridgeTestProto.fieldVarint(2, 46), BridgeTestProto.fieldDouble(4, 1800)));

        var projection = new HealthSessionProjection("23S620", SESSION_NOW);
        try (var r1 = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(runWire.length + 8).putInt(5).putInt(0).put(runWire).array());
             var r2 = HealthObservationRecord.decode("WORKOUT",
                     ByteBuffer.allocate(swimWire.length + 8).putInt(5).putInt(0).put(swimWire).array());
             var r3 = HealthObservationRecord.decode("WORKOUT",
                     ByteBuffer.allocate(badSwimWire.length + 8).putInt(5).putInt(0).put(badSwimWire).array())) {
            assertEquals(Boolean.TRUE, r1.workoutSummary().indoor());
            assertNull(r1.workoutSummary().swimmingLocationType());
            assertEquals(Integer.valueOf(2), r2.workoutSummary().swimmingLocationType());
            assertEquals(Double.valueOf(520.0), r2.workoutSummary().totalSwimmingStrokeCount());
            assertEquals(Double.valueOf(3.0), r2.workoutSummary().totalFlightsClimbed());
            assertNull(r3.workoutSummary().swimmingLocationType());
            projection.add(r1);
            projection.add(r2);
            projection.add(r3);
        }
        var workouts = projection.workouts();
        assertEquals(3, workouts.size());
        assertEquals(37, workouts.get(0).activity());
        assertEquals(Boolean.TRUE, workouts.get(0).indoor());
        assertNull(workouts.get(0).swimmingLocationType());
        assertEquals(46, workouts.get(1).activity());
        assertNull(workouts.get(1).indoor());
        assertEquals(Integer.valueOf(2), workouts.get(1).swimmingLocationType());
        assertEquals(46, workouts.get(2).activity());
        assertNull(workouts.get(2).swimmingLocationType());
    }

    @Test
    public void inBedDoesNotImplySleepAndConnectedStagesUseRecordedBoundaries() {
        var projection = new HealthSessionProjection("21S71", SESSION_NOW);
        addStage(projection, 1, 0, 0, 3600);
        assertTrue(projection.sleep().isEmpty());
        addStage(projection, 2, 3, 300, 1200);
        addStage(projection, 3, 4, 1200, 1800);
        addStage(projection, 4, 2, 1800, 2100);
        addStage(projection, 5, 5, 2100, 3000);
        var sleep = projection.sleep().get(0);
        assertEquals(3600000, sleep.end() - sleep.start());
        assertEquals(List.of(3, 4, 2, 5), sleep.stages().stream().map(HealthSessionProjection.Stage::value).toList());
        assertEquals(2700000, sleep.stages().stream().mapToLong(s -> s.end() - s.start()).sum());
    }

    @Test
    public void specificSleepRefinesUnspecifiedAndContradictoryStagesRemainUnclassified() {
        var projection = new HealthSessionProjection("21S71", SESSION_NOW);
        addStage(projection, 1, 1, 0, 180);
        addStage(projection, 2, 4, 30, 60);
        assertEquals(List.of(1, 4, 1), projection.sleep().get(0).stages().stream().map(HealthSessionProjection.Stage::value).toList());
        var conflict = new HealthSessionProjection("21S71", SESSION_NOW);
        addStage(conflict, 1, 3, 0, 120);
        addStage(conflict, 2, 2, 60, 180);
        var stages = conflict.sleep().get(0).stages();
        assertEquals(2, stages.size());
        assertEquals(60000, stages.get(1).start() - stages.get(0).end());
    }

    @Test
    public void separateRecordedPeriodsStaySeparateAndLaterStagesKeepTheSessionIdentity() {
        var projection = new HealthSessionProjection("21S71", SESSION_NOW);
        addStage(projection, 1, 3, 0, 60);
        var id = projection.sleep().get(0).id();
        addStage(projection, 2, 4, 60, 120);
        assertEquals(id, projection.sleep().get(0).id());
        addStage(projection, 3, 3, 1000, 1100);
        assertEquals(2, projection.sleep().size());
    }

    @Test
    public void mindfulnessSessionsProjectValidIntervalsAndRespectTombstones() {
        byte[] id1 = ByteBuffer.allocate(16).putLong(2).putLong(1).array();
        byte[] id2 = ByteBuffer.allocate(16).putLong(2).putLong(2).array();
        byte[] idZeroLen = ByteBuffer.allocate(16).putLong(2).putLong(3).array();
        byte[] s1 = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, id1)),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                BridgeTestProto.fieldDouble(3, 700000000), BridgeTestProto.fieldDouble(4, 700000300));
        byte[] w1 = BridgeTestProto.fieldBytes(3, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, s1), BridgeTestProto.fieldVarint(2, 0)));
        byte[] s2 = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, id2)),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                BridgeTestProto.fieldDouble(3, 700000400), BridgeTestProto.fieldDouble(4, 700000700));
        byte[] w2 = BridgeTestProto.fieldBytes(3, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, s2), BridgeTestProto.fieldVarint(2, 0)));
        byte[] del2 = BridgeTestProto.fieldBytes(9, BridgeTestProto.fieldBytes(1, s2));
        byte[] sZero = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, idZeroLen)),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                BridgeTestProto.fieldDouble(3, 700000800), BridgeTestProto.fieldDouble(4, 700000800));
        byte[] wZero = BridgeTestProto.fieldBytes(3, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, sZero), BridgeTestProto.fieldVarint(2, 0)));

        var projection = new HealthSessionProjection("23S620", SESSION_NOW);
        try (var r1 = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(w1.length + 8).putInt(3).putInt(0).put(w1).array());
             var r2 = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(w2.length + 8).putInt(3).putInt(0).put(w2).array());
             var d2 = HealthObservationRecord.decode("DELETED", ByteBuffer.allocate(del2.length + 8).putInt(9).putInt(0).put(del2).array());
             var rZero = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(wZero.length + 8).putInt(3).putInt(0).put(wZero).array())) {
            projection.add(r1);
            projection.add(r2);
            projection.add(d2);
            projection.add(rZero);
        }
        assertEquals(1, projection.mindfulness().size());
        var session = projection.mindfulness().get(0);
        assertEquals(300_000L, session.end() - session.start());
        assertFalse(session.toString().contains("700000"));
    }

    private static HealthObservationRecord bpSample(long idLow, int code, double startRef, double endRef,
                                                    Double canonical, String kind) {
        byte[] uuid = ByteBuffer.allocate(16).putLong(7).putLong(idLow).array();
        var header = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(header, 1, BridgeTestProto.fieldBytes(1, uuid));
        BridgeTestProto.writeVarint(header, 2 << 3);
        BridgeTestProto.writeVarint(header, code);
        BridgeTestProto.writeFieldDouble(header, 3, startRef);
        BridgeTestProto.writeFieldDouble(header, 4, endRef);

        var quantity = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(quantity, 1, header.toByteArray());
        if (canonical != null) {
            BridgeTestProto.writeFieldDouble(quantity, 2, canonical);
        }
        int field = kind.equals("DELETED") ? 9 : 4;
        var collection = new ByteArrayOutputStream();
        BridgeTestProto.writeFieldBytes(collection, field, quantity.toByteArray());
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(collection.size() + 8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }

    @Test
    public void bloodPressurePairsUnambiguousSystolicAndDiastolicAndSkipsAmbiguousDeletedOrInvalid() {
        var projection = new HealthSampleProjection("23S620", SESSION_NOW);
        // 1. Valid unambiguous 1-to-1 pair at instantaneous timestamp (start == end)
        try (var sys1 = bpSample(1, 16, 700000000d, 700000000d, 122.0, "QUANTITY");
             var dia1 = bpSample(2, 17, 700000000d, 700000000d, 78.0, "QUANTITY");
             // 2. Ambiguous window (two systolics + one diastolic) -> skipped
             var sys2a = bpSample(3, 16, 700000100d, 700000100d, 130.0, "QUANTITY");
             var sys2b = bpSample(4, 16, 700000100d, 700000100d, 132.0, "QUANTITY");
             var dia2 = bpSample(5, 17, 700000100d, 700000100d, 85.0, "QUANTITY");
             // 3. Deleted systolic suppresses pair
             var sys3 = bpSample(6, 16, 700000200d, 700000200d, 118.0, "QUANTITY");
             var del3 = bpSample(6, 16, 700000200d, 700000200d, null, "DELETED");
             var dia3 = bpSample(7, 17, 700000200d, 700000200d, 76.0, "QUANTITY");
             // 4. Invalid systolic <= diastolic -> skipped
             var sys4 = bpSample(8, 16, 700000300d, 700000300d, 80.0, "QUANTITY");
             var dia4 = bpSample(9, 17, 700000300d, 700000300d, 85.0, "QUANTITY");
             // 5. Out-of-range systolic (>300) -> skipped
             var sys5 = bpSample(10, 16, 700000400d, 700000400d, 310.0, "QUANTITY");
             var dia5 = bpSample(11, 17, 700000400d, 700000400d, 90.0, "QUANTITY");
             // 6. Unpaired systolic at different window -> skipped
             var sys6 = bpSample(12, 16, 700000500d, 700000500d, 120.0, "QUANTITY");
             var dia6 = bpSample(13, 17, 700000501d, 700000501d, 80.0, "QUANTITY")) {
            projection.add(sys1); projection.add(dia1);
            projection.add(sys2a); projection.add(sys2b); projection.add(dia2);
            projection.add(sys3); projection.add(del3); projection.add(dia3);
            projection.add(sys4); projection.add(dia4);
            projection.add(sys5); projection.add(dia5);
            projection.add(sys6); projection.add(dia6);
        }
        assertTrue("Blood pressure components must not emit standalone single-quantity samples",
                projection.samples().isEmpty());
        var bps = projection.bloodPressures();
        assertEquals(1, bps.size());
        var bp = bps.get(0);
        assertEquals(122.0, bp.systolic(), 1e-6);
        assertEquals(78.0, bp.diastolic(), 1e-6);
        assertFalse(bp.toString().contains("122"));
        assertFalse(bp.toString().contains("78"));

        // Deterministic UUID derived from (systolicId, diastolicId)
        var repeat = new HealthSampleProjection("23S620", SESSION_NOW);
        try (var dia1 = bpSample(2, 17, 700000000d, 700000000d, 78.0, "QUANTITY");
             var sys1 = bpSample(1, 16, 700000000d, 700000000d, 122.0, "QUANTITY")) {
            repeat.add(dia1);
            repeat.add(sys1);
        }
        assertEquals(bp.id(), repeat.bloodPressures().get(0).id());
    }

    private static HealthObservationRecord menstrualFlow(long idLow, int value, double start, double end, String kind) {
        byte[] uuid = ByteBuffer.allocate(16).putLong(9).putLong(idLow).array();
        byte[] sample = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, BridgeTestProto.fieldBytes(1, uuid)),
                BridgeTestProto.fieldVarint(2, NativeHealthTypeCatalog.CODE_MENSTRUAL_FLOW),
                BridgeTestProto.fieldDouble(3, 700000000 + start),
                BridgeTestProto.fieldDouble(4, 700000000 + end));
        int field = kind.equals("DELETED") ? 9 : 3;
        byte[] body = kind.equals("DELETED")
                ? BridgeTestProto.fieldBytes(1, sample)
                : BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, sample), BridgeTestProto.fieldVarint(2, value));
        byte[] wire = BridgeTestProto.fieldBytes(field, body);
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(wire.length + 8).putInt(field).putInt(0).put(wire).array());
    }

    @Test
    public void menstruationFlowMapsAppleBleedingValuesStrictlySkipsNoneAndRespectsTombstones() {
        var projection = new HealthSessionProjection("23S620", SESSION_NOW);
        try (var unspecified = menstrualFlow(1, 1, 0, 0, "CATEGORY");          // 1 -> 0 (FLOW_UNKNOWN), start==end
             var light = menstrualFlow(2, 2, 100, 200, "CATEGORY");            // 2 -> 1 (FLOW_LIGHT)
             var medium = menstrualFlow(3, 3, 300, 300, "CATEGORY");           // 3 -> 2 (FLOW_MEDIUM)
             var heavy = menstrualFlow(4, 4, 400, 500, "CATEGORY");            // 4 -> 3 (FLOW_HEAVY)
             var none = menstrualFlow(5, 5, 600, 600, "CATEGORY");             // 5 (none) -> STRICTLY SKIPPED
             var unknown = menstrualFlow(6, 6, 700, 700, "CATEGORY");          // unknown -> SKIPPED
             var deletedVal = menstrualFlow(7, 4, 800, 800, "CATEGORY");
             var tombstone = menstrualFlow(7, 4, 800, 800, "DELETED")) {
            projection.add(unspecified);
            projection.add(light);
            projection.add(medium);
            projection.add(heavy);
            projection.add(none);
            projection.add(unknown);
            projection.add(deletedVal);
            projection.add(tombstone);
        }
        var flows = projection.menstruationFlows();
        assertEquals(4, flows.size());
        assertEquals(HealthSessionProjection.FLOW_UNKNOWN, flows.get(0).flow());
        assertEquals(HealthSessionProjection.FLOW_LIGHT, flows.get(1).flow());
        assertEquals(HealthSessionProjection.FLOW_MEDIUM, flows.get(2).flow());
        assertEquals(HealthSessionProjection.FLOW_HEAVY, flows.get(3).flow());
        assertFalse(flows.get(3).toString().contains("3"));
    }
}
