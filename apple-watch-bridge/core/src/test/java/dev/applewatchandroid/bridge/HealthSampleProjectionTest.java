package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import org.junit.Test;

public final class HealthSampleProjectionTest {
    private static HealthObservationRecord sample(int type, Double value, String kind) {
        return sample(type, 700000000d, 700000060d, value, null, null, List.of(), kind);
    }

    private static HealthObservationRecord sample(int type, double startRef, double endRef,
                                                  Double canonical, Double original, String originalUnit,
                                                  List<double[]> seriesDatums, String kind) {
        var header = new ByteArrayOutputStream();
        header.writeBytes(HexFormat.of().parseHex("0a120a10000102030405060708090a0b0c0d0e0f10"));
        varint(header, type);
        header.write(25);
        header.writeBytes(le(startRef));
        header.write(33);
        header.writeBytes(le(endRef));

        var quantity = new ByteArrayOutputStream();
        writeBytesField(quantity, 1, header.toByteArray());
        if (canonical != null) writeDoubleField(quantity, 2, canonical);
        if (original != null) writeDoubleField(quantity, 3, original);
        if (originalUnit != null) writeBytesField(quantity, 4, originalUnit.getBytes(StandardCharsets.UTF_8));
        for (double[] datum : seriesDatums) {
            var datumOut = new ByteArrayOutputStream();
            if (!Double.isNaN(datum[0])) writeDoubleField(datumOut, 1, datum[0]); // endDate
            if (!Double.isNaN(datum[1])) writeDoubleField(datumOut, 2, datum[1]); // value
            if (datum.length > 2 && !Double.isNaN(datum[2])) writeDoubleField(datumOut, 3, datum[2]); // startDate
            writeBytesField(quantity, 12, datumOut.toByteArray());
        }

        int field = kind.equals("DELETED") ? 9 : 4;
        var collection = new ByteArrayOutputStream();
        writeBytesField(collection, field, quantity.toByteArray());
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(collection.size() + 8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }

    private static void varint(ByteArrayOutputStream out, long value) {
        long v = value;
        do {
            int b = (int) (v & 0x7fL);
            v >>>= 7;
            out.write(v == 0 ? b : (b | 0x80));
        } while (v != 0);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] payload) {
        varint(out, ((long) field << 3) | 2L);
        varint(out, payload.length);
        out.writeBytes(payload);
    }

    private static void writeDoubleField(ByteArrayOutputStream out, int field, double value) {
        varint(out, ((long) field << 3) | 1L);
        out.writeBytes(le(value));
    }

    private static byte[] le(double value) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array();
    }

    @Test public void convertsNativeRateAndCocoaTimeWithoutInventedDefaults() {
        var projection = new HealthSampleProjection("21S71", 1700000000000L);
        try (var record = sample(5, 1.25, "QUANTITY")) { projection.add(record); }
        var value = projection.samples().get(0);
        assertEquals(75, value.value(), 0);
        assertEquals(1678307260000L, value.end());
        assertEquals(HealthSampleProjection.Kind.HEART_RATE, value.kind());
        assertTrue(value.points().isEmpty());
        var missing = new HealthSampleProjection("21S71", 1700000000000L);
        try (var record = sample(7, null, "QUANTITY")) { missing.add(record); }
        assertTrue(missing.samples().isEmpty());
    }

    @Test public void restingHeartRateUsesCanonicalCountPerMinWithoutMultiplyingBySixty() {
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

    @Test public void originalValueFallbackConvertsSupportedUnitsAndRejectsUnknownUnits() {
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

    @Test public void quantitySeriesFallbackSumsCumulativeKindsAndExtractsHeartRateSeriesPoints() {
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
        header.writeBytes(HexFormat.of().parseHex("0a120a10000102030405060708090a0b0c0d0e0f10"));
        varint(header, type);
        header.write(25);
        header.writeBytes(le(startRef));
        header.write(33);
        header.writeBytes(le(endRef));

        var quantity = new ByteArrayOutputStream();
        writeBytesField(quantity, 1, header.toByteArray());
        if (canonical != null) writeDoubleField(quantity, 2, canonical);
        if (original != null) writeDoubleField(quantity, 3, original);
        if (originalUnit != null) writeBytesField(quantity, 4, originalUnit.getBytes(StandardCharsets.UTF_8));
        for (RawDatum datum : seriesDatums) {
            var datumOut = new ByteArrayOutputStream();
            if (datum.endRef() != null) writeDoubleField(datumOut, 1, datum.endRef());
            if (datum.value() != null) writeDoubleField(datumOut, 2, datum.value());
            if (datum.startRef() != null) writeDoubleField(datumOut, 3, datum.startRef());
            writeBytesField(quantity, 12, datumOut.toByteArray());
        }

        int field = kind.equals("DELETED") ? 9 : 4;
        var collection = new ByteArrayOutputStream();
        writeBytesField(collection, field, quantity.toByteArray());
        return HealthObservationRecord.decode(kind,
                ByteBuffer.allocate(collection.size() + 8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }

    @Test public void seriesOnlyHeartRateWithAllOutOfRangeFutureOrNanTimestampsIsDropped() {
        var projection = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(699999990d, 1.2, null),               // before start
                        new RawDatum(700000120d, 1.3, null),               // after end
                        new RawDatum(900000000d, 1.4, null),               // far future
                        new RawDatum(Double.NaN, 1.25, null),              // NaN end timestamp
                        new RawDatum(null, 1.15, Double.POSITIVE_INFINITY),// Inf start timestamp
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

    @Test public void heartRateAndRestingHeartRateBelowHalfBpmAreRejected() {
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

    @Test public void duplicateTimestampHeartRateSeriesDeduplicatesKeepingLatestBpm() {
        var hr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var record = sampleWithRawDatums(5, 700000000d, 700000060d, null, null, null,
                List.of(
                        new RawDatum(700000050d, 1.5, null),     // 90 bpm @ +50s
                        new RawDatum(700000020d, 1.2, null),     // 72 bpm @ +20s
                        new RawDatum(700000020d, 1.4, null),     // 84 bpm @ +20s (latest for +20s)
                        new RawDatum(700000020d, 0.2 / 60, null),// 0.2 bpm -> invalid, must not clobber 84 bpm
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

    @Test public void cumulativeSeriesRejectsNegativeNonFiniteMissingAndOutOfRangeTimestampDatums() {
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

    @Test public void deletesAndConflictingVariantsSuppressValuesInEitherOrder() {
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

    @Test public void futureNonfiniteFractionalStepsAndForeignSchemasAreHeld() {
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1, 2.5}) {
            var projection = new HealthSampleProjection("21S71", 1700000000000L);
            try (var record = sample(7, value, "QUANTITY")) { projection.add(record); }
            assertTrue(projection.samples().isEmpty());
        }
        for (var projection : new HealthSampleProjection[]{
                new HealthSampleProjection("unknown", 1700000000000L),
                new HealthSampleProjection("21S71", 1600000000000L)}) {
            try (var record = sample(5, 1d, "QUANTITY")) { projection.add(record); }
            assertTrue(projection.samples().isEmpty());
        }
    }
}
