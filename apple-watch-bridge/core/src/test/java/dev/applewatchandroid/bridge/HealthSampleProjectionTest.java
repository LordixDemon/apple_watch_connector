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

    @Test public void projectsOxygenSaturationAndBodyFatFromCanonicalFractionsAndOriginalPercentages() {
        // SpO2 (14): canonical 0.98 -> 98%, 1.0 -> 100%, original 97.5 "%" -> 97.5%, original 0.96 "%" -> 96%
        var spo2Canon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, 0.98, null, null, List.of(), "QUANTITY")) { spo2Canon.add(r); }
        assertEquals(1, spo2Canon.samples().size());
        assertEquals(HealthSampleProjection.Kind.OXYGEN_SATURATION, spo2Canon.samples().get(0).kind());
        assertEquals(98.0, spo2Canon.samples().get(0).value(), 1e-6);

        var spo2Full = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, 1.0, null, null, List.of(), "QUANTITY")) { spo2Full.add(r); }
        assertEquals(100.0, spo2Full.samples().get(0).value(), 1e-6);

        var spo2OrigPct = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 97.5, "%", List.of(), "QUANTITY")) { spo2OrigPct.add(r); }
        assertEquals(97.5, spo2OrigPct.samples().get(0).value(), 1e-6);

        var spo2OrigFrac = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 0.96, "%", List.of(), "QUANTITY")) { spo2OrigFrac.add(r); }
        assertEquals(96.0, spo2OrigFrac.samples().get(0).value(), 1e-6);

        // Reject out-of-range canonical (>1.0, <=0) and original (>100, <=0)
        for (double badCanon : new double[]{0.0, -0.1, 1.05}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(14, 700000000d, 700000000d, badCanon, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }
        var badSpo2Orig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(14, 700000000d, 700000000d, null, 100.1, "%", List.of(), "QUANTITY")) { badSpo2Orig.add(r); }
        assertTrue(badSpo2Orig.samples().isEmpty());

        // Body Fat (1): canonical 0.185 -> 18.5%, original 22.5 "%" -> 22.5%, rejects 0 and 1.05 canonical
        var bfCanon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, 0.185, null, null, List.of(), "QUANTITY")) { bfCanon.add(r); }
        assertEquals(HealthSampleProjection.Kind.BODY_FAT, bfCanon.samples().get(0).kind());
        assertEquals(18.5, bfCanon.samples().get(0).value(), 1e-6);

        var bfOrig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, null, 22.5, "%", List.of(), "QUANTITY")) { bfOrig.add(r); }
        assertEquals(22.5, bfOrig.samples().get(0).value(), 1e-6);

        var bfBad = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(1, 700000000d, 700000000d, 1.05, null, null, List.of(), "QUANTITY")) { bfBad.add(r); }
        assertTrue(bfBad.samples().isEmpty());
    }

    @Test public void projectsVitalsBodyMeasurementsAndBloodGlucoseWithRangeAndUnitChecks() {
        // Respiratory Rate (61): canonical count/s -> *60, original count/min -> identity, valid (0, 120]
        var rrCanon = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, 0.25, null, null, List.of(), "QUANTITY")) { rrCanon.add(r); }
        assertEquals(HealthSampleProjection.Kind.RESPIRATORY_RATE, rrCanon.samples().get(0).kind());
        assertEquals(15.0, rrCanon.samples().get(0).value(), 1e-6);

        var rrOrig = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, null, 18.5, "count/min", List.of(), "QUANTITY")) { rrOrig.add(r); }
        assertEquals(18.5, rrOrig.samples().get(0).value(), 1e-6);

        var rrBad = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(61, 700000000d, 700000000d, null, 121.0, "count/min", List.of(), "QUANTITY")) { rrBad.add(r); }
        assertTrue(rrBad.samples().isEmpty());

        // VO2 Max (124): canonical ml/(kg*min), valid (0, 100] (Health Connect cap)
        var vo2 = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(124, 700000000d, 700000000d, 52.4, null, null, List.of(), "QUANTITY")) { vo2.add(r); }
        assertEquals(HealthSampleProjection.Kind.VO2_MAX, vo2.samples().get(0).kind());
        assertEquals(52.4, vo2.samples().get(0).value(), 1e-6);

        for (double badVo2 : new double[]{0.0, -1.0, 100.1}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(124, 700000000d, 700000000d, badVo2, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }

        // Body Temperature (62) & Basal Body Temperature (90): degC / degF fallback, valid [25, 45]
        var tempC = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(62, 700000000d, 700000000d, 36.7, null, null, List.of(), "QUANTITY")) { tempC.add(r); }
        assertEquals(HealthSampleProjection.Kind.BODY_TEMPERATURE, tempC.samples().get(0).kind());
        assertEquals(36.7, tempC.samples().get(0).value(), 1e-6);

        var basalF = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(90, 700000000d, 700000000d, null, 98.6, "degF", List.of(), "QUANTITY")) { basalF.add(r); }
        assertEquals(HealthSampleProjection.Kind.BASAL_BODY_TEMPERATURE, basalF.samples().get(0).kind());
        assertEquals(37.0, basalF.samples().get(0).value(), 1e-6);

        for (double badTemp : new double[]{24.9, 45.1}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(62, 700000000d, 700000000d, badTemp, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }

        // Body Mass (3) & Lean Body Mass (4): kg / lb / g, valid (0, 500]
        var weightLb = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(3, 700000000d, 700000000d, null, 150.0, "lb", List.of(), "QUANTITY")) { weightLb.add(r); }
        assertEquals(HealthSampleProjection.Kind.BODY_MASS, weightLb.samples().get(0).kind());
        assertEquals(68.0388555, weightLb.samples().get(0).value(), 1e-6);

        var lbmG = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(4, 700000000d, 700000000d, null, 60_000.0, "g", List.of(), "QUANTITY")) { lbmG.add(r); }
        assertEquals(HealthSampleProjection.Kind.LEAN_BODY_MASS, lbmG.samples().get(0).kind());
        assertEquals(60.0, lbmG.samples().get(0).value(), 1e-6);

        var badWeight = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(3, 700000000d, 700000000d, 500.1, null, null, List.of(), "QUANTITY")) { badWeight.add(r); }
        assertTrue(badWeight.samples().isEmpty());

        // Height (2): m / cm / ft / in, valid (0.2, 3.0]
        var heightCm = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 178.0, "cm", List.of(), "QUANTITY")) { heightCm.add(r); }
        assertEquals(HealthSampleProjection.Kind.HEIGHT, heightCm.samples().get(0).kind());
        assertEquals(1.78, heightCm.samples().get(0).value(), 1e-6);

        var heightFt = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 6.0, "ft", List.of(), "QUANTITY")) { heightFt.add(r); }
        assertEquals(1.8288, heightFt.samples().get(0).value(), 1e-6);

        var heightIn = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(2, 700000000d, 700000000d, null, 70.0, "in", List.of(), "QUANTITY")) { heightIn.add(r); }
        assertEquals(1.778, heightIn.samples().get(0).value(), 1e-6);

        for (double badHeight : new double[]{0.2, 3.01}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(2, 700000000d, 700000000d, badHeight, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }

        // Blood Glucose (15): mg/dL, mmol/L, mmol<180.15588000005408>/L, valid (0, 50 mmol/L]
        var bgMg = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, 98.0, null, null, List.of(), "QUANTITY")) { bgMg.add(r); }
        assertEquals(HealthSampleProjection.Kind.BLOOD_GLUCOSE, bgMg.samples().get(0).kind());
        assertEquals(98.0, bgMg.samples().get(0).value(), 1e-6);

        var bgMmol = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, null, 5.5, "mmol/L", List.of(), "QUANTITY")) { bgMmol.add(r); }
        assertEquals(5.5 * 18.015588, bgMmol.samples().get(0).value(), 1e-6);

        var bgMolar = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(15, 700000000d, 700000000d, null, 6.0, "mmol<180.15588000005408>/L", List.of(), "QUANTITY")) {
            bgMolar.add(r);
        }
        assertEquals(6.0 * 18.015588, bgMolar.samples().get(0).value(), 1e-6);

        for (double badBg : new double[]{0.0, -5.0, 901.0, 1500.0}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(15, 700000000d, 700000000d, badBg, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }
    }

    @Test public void projectsCumulativeIntervalsMultiSportDistanceAndRejectsZeroLengthIntervals() {
        // Floors Climbed (12): cumulative, end > start, (0, 10_000]
        var floors = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(12, 700000000d, 700000060d, 5.0, null, null, List.of(), "QUANTITY")) { floors.add(r); }
        assertEquals(HealthSampleProjection.Kind.FLOORS_CLIMBED, floors.samples().get(0).kind());
        assertEquals(5.0, floors.samples().get(0).value(), 1e-6);

        var floorsSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(12, 700000000d, 700000000d, 5.0, null, null, List.of(), "QUANTITY")) { floorsSameTs.add(r); }
        assertTrue(floorsSameTs.samples().isEmpty());

        var floorsNegSeries = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sampleWithRawDatums(12, 700000000d, 700000060d, null, null, null,
                List.of(new RawDatum(700000020d, 3.0, null), new RawDatum(700000040d, -1.0, null)), "QUANTITY")) {
            floorsNegSeries.add(r);
        }
        assertTrue(floorsNegSeries.samples().isEmpty());

        // Hydration (87): cumulative mL / L / fl_oz_us, end > start, (0, 20_000]
        var waterL = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, null, 0.75, "L", List.of(), "QUANTITY")) { waterL.add(r); }
        assertEquals(HealthSampleProjection.Kind.HYDRATION, waterL.samples().get(0).kind());
        assertEquals(750.0, waterL.samples().get(0).value(), 1e-6);

        var waterOz = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, null, 8.0, "fl_oz_us", List.of(), "QUANTITY")) { waterOz.add(r); }
        assertEquals(8.0 * 29.5735295625, waterOz.samples().get(0).value(), 1e-6);

        var waterSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000000d, 250.0, null, null, List.of(), "QUANTITY")) { waterSameTs.add(r); }
        assertTrue(waterSameTs.samples().isEmpty());

        var waterTooHigh = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(87, 700000000d, 700000060d, 20_001.0, null, null, List.of(), "QUANTITY")) { waterTooHigh.add(r); }
        assertTrue(waterTooHigh.samples().isEmpty());

        // Wheelchair Pushes (101): integer count, end > start, (0, 1_000_000]
        var pushes = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(101, 700000000d, 700000060d, 120.0, null, null, List.of(), "QUANTITY")) { pushes.add(r); }
        assertEquals(HealthSampleProjection.Kind.WHEELCHAIR_PUSHES, pushes.samples().get(0).kind());
        assertEquals(120.0, pushes.samples().get(0).value(), 1e-6);

        for (double badPush : new double[]{0.0, -5.0, 12.5, 1_000_001.0}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(101, 700000000d, 700000060d, badPush, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertTrue(p.samples().isEmpty());
        }
        var pushesSameTs = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(101, 700000000d, 700000000d, 50.0, null, null, List.of(), "QUANTITY")) { pushesSameTs.add(r); }
        assertTrue(pushesSameTs.samples().isEmpty());

        // All 9 Watch distance codes map to WALKING_DISTANCE and reject 0 / >1_000_000 / start == end
        for (int code : new int[]{8, 83, 110, 113, 138, 294, 295, 296, 297}) {
            var p = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(code, 700000000d, 700000060d, 420.5, null, null, List.of(), "QUANTITY")) { p.add(r); }
            assertEquals("code " + code, 1, p.samples().size());
            assertEquals(HealthSampleProjection.Kind.WALKING_DISTANCE, p.samples().get(0).kind());
            assertEquals(420.5, p.samples().get(0).value(), 1e-6);
        }
        var badDistZero = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(83, 700000000d, 700000060d, 0.0, null, null, List.of(), "QUANTITY")) { badDistZero.add(r); }
        assertTrue(badDistZero.samples().isEmpty());

        var badDistHigh = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(83, 700000000d, 700000060d, 1_000_001.0, null, null, List.of(), "QUANTITY")) { badDistHigh.add(r); }
        assertTrue(badDistHigh.samples().isEmpty());
    }

    @Test public void projectsPowerSpeedAndCyclingCadenceWithSeriesExtractionAndDeduplication() {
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
        try (var r = sample(280, 700000000d, 700000000d, null, 0.25, "kW", List.of(), "QUANTITY")) { cyclingPower.add(r); }
        assertEquals(250.0, cyclingPower.samples().get(0).value(), 1e-6);

        // Speed (187, 274, 281, 301, 302, 303): m/s, km/hr, mi/hr, [0, 100]
        for (int code : new int[]{187, 274, 281, 301, 302, 303}) {
            var sp = new HealthSampleProjection("23S620", 1700000000000L);
            try (var r = sample(code, 700000000d, 700000000d, 3.2, null, null, List.of(), "QUANTITY")) { sp.add(r); }
            assertEquals("code " + code, 1, sp.samples().size());
            assertEquals(HealthSampleProjection.Kind.SPEED, sp.samples().get(0).kind());
        }
        var speedKmHr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(281, 700000000d, 700000060d, null, 36.0, "km/hr", List.of(), "QUANTITY")) { speedKmHr.add(r); }
        assertEquals(10.0, speedKmHr.samples().get(0).value(), 1e-6);

        var speedMiHr = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(274, 700000000d, 700000060d, null, 10.0, "mi/hr", List.of(), "QUANTITY")) { speedMiHr.add(r); }
        assertEquals(4.4704, speedMiHr.samples().get(0).value(), 1e-6);

        var badSpeed = new HealthSampleProjection("23S620", 1700000000000L);
        try (var r = sample(281, 700000000d, 700000060d, 100.1, null, null, List.of(), "QUANTITY")) { badSpeed.add(r); }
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
        try (var r = sample(282, 700000000d, 700000000d, 300.1, null, null, List.of(), "QUANTITY")) { badCadence.add(r); }
        assertTrue(badCadence.samples().isEmpty());
    }

    @Test public void explicitlyUnmappedClinicalTypesAreNeverProjected() {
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
}
