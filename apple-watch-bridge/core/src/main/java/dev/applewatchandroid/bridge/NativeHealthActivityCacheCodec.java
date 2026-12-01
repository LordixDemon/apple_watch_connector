package dev.applewatchandroid.bridge;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;

/**
 * Verified read-only decoder for Apple HealthDaemon {@code HDCodableActivityCache}
 * ({@code HDCodableObjectCollection} field 7, {@code HDActivityCacheSyncEntity} entity 1).
 *
 * <p>Field tags verified directly against Apple's {@code HealthDaemon.framework}:
 * {@code 1=sample, 2=cacheIndex (UTC seconds from Apple reference epoch 2001-01-01),
 * 3=energyBurned (kcal), 4=briskMinutes (min), 5=activeHours (hr), 6=stepCount,
 * 7=energyBurnedGoal (kcal), 8=walkingAndRunningDistance (m), 22=flightsClimbed,
 * 34=briskMinutesGoal (min), 35=activeHoursGoal (hr), 36=moveMinutes,
 * 37=moveMinutesGoal, 44=paused}.</p>
 */
final class NativeHealthActivityCacheCodec {
    private NativeHealthActivityCacheCodec() { }

    record ActivityCache(
            NativeHealthObjectCodec.SampleHeader sample,
            Long cacheIndexSeconds,
            String dateIso,
            Double energyBurnedKcal,
            Double energyBurnedGoalKcal,
            Double briskMinutes,
            Double briskMinutesGoal,
            Double activeHours,
            Double activeHoursGoal,
            Double moveMinutes,
            Double moveMinutesGoal,
            Long stepCount,
            Double walkingAndRunningDistanceMeters,
            Long flightsClimbed,
            boolean paused
    ) {
        @Override public String toString() { return "Health activity cache (values withheld)"; }
    }

    static ActivityCache decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > NativeHealthSyncCodec.MAX_BYTES) {
            return null;
        }
        try {
            var reader = new NativeHealthSyncCodec.Reader(bytes);
            NativeHealthObjectCodec.SampleHeader header = null;
            Long cacheIndex = null;
            Double energyBurned = null;
            Double briskMinutes = null;
            Double activeHours = null;
            Long stepCount = null;
            Double energyBurnedGoal = null;
            Double distanceMeters = null;
            Long flightsClimbed = null;
            Double briskMinutesGoal = null;
            Double activeHoursGoal = null;
            Double moveMinutes = null;
            Double moveMinutesGoal = null;
            boolean paused = false;

            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        if (wire != 2) return null;
                        byte[] sampleBytes = reader.bytes();
                        try (var sample = NativeHealthChangesCodec.decode(
                                NativeHealthChangesCodec.Schema.SAMPLE, sampleBytes)) {
                            header = NativeHealthObjectCodec.header(sample);
                        } finally { Arrays.fill(sampleBytes, (byte) 0); }
                    }
                    case 2 -> { if (wire != 0) return null; cacheIndex = reader.varint(); }
                    case 3 -> { if (wire != 1) return null; energyBurned = finiteNonNegative(Double.longBitsToDouble(reader.fixed64())); }
                    case 4 -> { if (wire != 1) return null; briskMinutes = finiteNonNegative(Double.longBitsToDouble(reader.fixed64())); }
                    case 5 -> { if (wire != 1) return null; activeHours = finiteNonNegative(Double.longBitsToDouble(reader.fixed64())); }
                    case 6 -> { if (wire != 0) return null; long v = reader.varint(); if (v >= 0) stepCount = v; }
                    case 7 -> { if (wire != 1) return null; energyBurnedGoal = finitePositive(Double.longBitsToDouble(reader.fixed64())); }
                    case 8 -> { if (wire != 1) return null; distanceMeters = finiteNonNegative(Double.longBitsToDouble(reader.fixed64())); }
                    case 22 -> { if (wire != 0) return null; long v = reader.varint(); if (v >= 0) flightsClimbed = v; }
                    case 34 -> { if (wire != 1) return null; briskMinutesGoal = finitePositive(Double.longBitsToDouble(reader.fixed64())); }
                    case 35 -> { if (wire != 1) return null; activeHoursGoal = finitePositive(Double.longBitsToDouble(reader.fixed64())); }
                    case 36 -> { if (wire != 1) return null; moveMinutes = finiteNonNegative(Double.longBitsToDouble(reader.fixed64())); }
                    case 37 -> { if (wire != 1) return null; moveMinutesGoal = finitePositive(Double.longBitsToDouble(reader.fixed64())); }
                    case 44 -> { if (wire != 0) return null; paused = reader.varint() != 0L; }
                    default -> reader.skip(tag);
                }
            }
            if (header == null || !header.structurallyComplete()) {
                return null;
            }
            String dateIso = dateIsoFromCacheIndex(cacheIndex);
            if (dateIso == null) {
                dateIso = NativeHealthSleepCatalog.toZonedDateTime(
                        header.startReferenceSeconds(), ZoneOffset.UTC).toLocalDate().toString();
            }
            return new ActivityCache(
                    header,
                    cacheIndex,
                    dateIso,
                    energyBurned,
                    energyBurnedGoal,
                    briskMinutes,
                    briskMinutesGoal,
                    activeHours,
                    activeHoursGoal,
                    moveMinutes,
                    moveMinutesGoal,
                    stepCount,
                    distanceMeters,
                    flightsClimbed,
                    paused
            );
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Apple {@code _HKCacheIndexFromDateComponents}: UTC seconds from 2001-01-01T00:00:00Z. */
    static String dateIsoFromCacheIndex(Long cacheIndexSeconds) {
        if (cacheIndexSeconds == null) return null;
        long epochSec = cacheIndexSeconds + NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
        if (epochSec < 0L || epochSec > 4_102_444_800L) return null; // [1970, 2100]
        LocalDate date = Instant.ofEpochSecond(epochSec).atZone(ZoneOffset.UTC).toLocalDate();
        return date.toString();
    }

    private static Double finiteNonNegative(double v) {
        return Double.isFinite(v) && v >= 0.0 ? v : null;
    }

    private static Double finitePositive(double v) {
        return Double.isFinite(v) && v > 0.0 ? v : null;
    }
}
