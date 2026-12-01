package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Verified read-only decoder for Apple HealthDaemon {@code HDCodableECGSample}
 * ({@code HDCodableObjectCollection} field 22, {@code HDECGSampleSyncEntity} entity 53)
 * and its nested {@code BinaryElectrocardiogram} 512 Hz voltage payload.
 *
 * <p>Field tags verified directly against Apple's {@code HealthDaemon.framework} and
 * {@code HKElectrocardiogramBuilder}:</p>
 * <ul>
 *   <li>{@code HDCodableECGSample}: {@code 1=sample, 2=privateClassification,
 *       3=averageHeartRateInBPM (double), 4=voltagePayload (bytes), 5=symptomsStatus}.</li>
 *   <li>{@code BinaryElectrocardiogram}: {@code 1=lead { 1=leadId (varint),
 *       3=voltageMicrovolts (repeated fixed32 float, unpacked or packed) },
 *       2=frequencyHz (double, typically 512.0)}.</li>
 * </ul>
 */
final class NativeHealthEcgCodec {
    static final int MAX_PREVIEW_POINTS = 300;
    private static final int MAX_RAW_SAMPLES = 32_768; // > 60s at 512 Hz

    private NativeHealthEcgCodec() { }

    record EcgSample(
            NativeHealthObjectCodec.SampleHeader sample,
            int classificationCode,
            String classificationLabel,
            Double averageHeartRateBpm,
            int symptomsStatus,
            double samplingFrequencyHz,
            int totalVoltageSamples,
            float[] waveformPreviewUv
    ) {
        @Override public String toString() { return "Health ECG sample (values withheld)"; }
    }

    static String classificationLabel(int code) {
        return switch (code) {
            case 1 -> "Poor Recording";
            case 2 -> "Inconclusive";
            case 3 -> "Sinus Rhythm";
            case 4, 8, 9 -> "Atrial Fibrillation";
            case 5 -> "Heart Rate Over 120";
            case 6 -> "Heart Rate Under 50";
            case 7 -> "High Heart Rate";
            case 10 -> "Heart Rate Over 150";
            default -> "Not Classified";
        };
    }

    static EcgSample decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > NativeHealthSyncCodec.MAX_BYTES) {
            return null;
        }
        byte[] payload = null;
        try {
            var reader = new NativeHealthSyncCodec.Reader(bytes);
            NativeHealthObjectCodec.SampleHeader header = null;
            int classification = 0;
            Double avgHr = null;
            int symptomsStatus = 0;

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
                    case 2 -> { if (wire != 0) return null; classification = (int) reader.varint(); }
                    case 3 -> {
                        if (wire != 1) return null;
                        double v = Double.longBitsToDouble(reader.fixed64());
                        if (Double.isFinite(v) && v > 0.0) avgHr = v;
                    }
                    case 4 -> { if (wire != 2) return null; payload = reader.bytes(); }
                    case 5 -> { if (wire != 0) return null; symptomsStatus = (int) reader.varint(); }
                    default -> reader.skip(tag);
                }
            }
            if (header == null || !header.structurallyComplete()) {
                return null;
            }
            VoltageDecode decoded = decodeVoltagePayload(payload);
            return new EcgSample(
                    header,
                    classification,
                    classificationLabel(classification),
                    avgHr,
                    symptomsStatus,
                    decoded.frequencyHz,
                    decoded.totalSamples,
                    decoded.previewUv
            );
        } catch (RuntimeException ignored) {
            return null;
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
        }
    }

    private record VoltageDecode(double frequencyHz, int totalSamples, float[] previewUv) { }

    static VoltageDecode decodeVoltagePayload(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return new VoltageDecode(0.0, 0, new float[0]);
        }
        double frequencyHz = 0.0;
        float[] buffer = new float[256];
        int count = 0;
        int offset = 0;
        try {
            while (offset < payload.length) {
                long tagVal = readVarint(payload, offset);
                offset = nextVarintEnd(payload, offset);
                int field = (int) (tagVal >>> 3);
                int wire = (int) (tagVal & 7);
                if (field == 1 && wire == 2) {
                    int len = (int) readVarint(payload, offset);
                    offset = nextVarintEnd(payload, offset);
                    if (len < 0 || offset + len > payload.length) break;
                    int leadEnd = offset + len;
                    int p = offset;
                    while (p < leadEnd) {
                        long lTag = readVarint(payload, p);
                        p = nextVarintEnd(payload, p);
                        int lField = (int) (lTag >>> 3);
                        int lWire = (int) (lTag & 7);
                        if (lField == 3 && lWire == 5 && p + 4 <= leadEnd) {
                            float uv = readFloatLE(payload, p);
                            p += 4;
                            if (Float.isFinite(uv) && count < MAX_RAW_SAMPLES) {
                                if (count == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
                                buffer[count++] = uv;
                            }
                        } else if (lField == 3 && lWire == 2) {
                            int packedLen = (int) readVarint(payload, p);
                            p = nextVarintEnd(payload, p);
                            if (packedLen < 0 || p + packedLen > leadEnd) break;
                            int packedEnd = p + packedLen;
                            while (p + 4 <= packedEnd && count < MAX_RAW_SAMPLES) {
                                float uv = readFloatLE(payload, p);
                                p += 4;
                                if (Float.isFinite(uv)) {
                                    if (count == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
                                    buffer[count++] = uv;
                                }
                            }
                            p = packedEnd;
                        } else {
                            p = skipWire(payload, p, leadEnd, lWire);
                        }
                    }
                    offset = leadEnd;
                } else if (field == 2 && wire == 1 && offset + 8 <= payload.length) {
                    double hz = readDoubleLE(payload, offset);
                    offset += 8;
                    if (Double.isFinite(hz) && hz > 0.0) frequencyHz = hz;
                } else {
                    offset = skipWire(payload, offset, payload.length, wire);
                }
            }
        } catch (RuntimeException ignored) {
            // Preserve any valid samples parsed before truncation.
        }
        float[] preview = downsamplePeaks(buffer, count, MAX_PREVIEW_POINTS);
        return new VoltageDecode(frequencyHz, count, preview);
    }

    /** Peak-preserving downsampler so QRS R-peaks remain sharp in compact ECG previews. */
    private static float[] downsamplePeaks(float[] data, int count, int maxPoints) {
        if (count <= 0) return new float[0];
        if (count <= maxPoints) return Arrays.copyOf(data, count);
        float[] out = new float[maxPoints];
        double bucketSize = (double) count / maxPoints;
        for (int i = 0; i < maxPoints; i++) {
            int start = (int) Math.floor(i * bucketSize);
            int end = Math.min(count, Math.max(start + 1, (int) Math.floor((i + 1) * bucketSize)));
            float extreme = data[start];
            float absExtreme = Math.abs(extreme);
            for (int j = start + 1; j < end; j++) {
                float absVal = Math.abs(data[j]);
                if (absVal > absExtreme) {
                    absExtreme = absVal;
                    extreme = data[j];
                }
            }
            out[i] = extreme;
        }
        return out;
    }

    private static long readVarint(byte[] data, int offset) {
        long res = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (offset >= data.length) throw new IllegalArgumentException("Truncated varint");
            int b = data[offset++] & 0xff;
            res |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) return res;
        }
        throw new IllegalArgumentException("Overflow varint");
    }

    private static int nextVarintEnd(byte[] data, int offset) {
        for (int i = 0; i < 10; i++) {
            if (offset >= data.length) throw new IllegalArgumentException("Truncated varint");
            if ((data[offset++] & 0x80) == 0) return offset;
        }
        throw new IllegalArgumentException("Overflow varint");
    }

    private static float readFloatLE(byte[] data, int o) {
        int bits = (data[o] & 0xff)
                | ((data[o + 1] & 0xff) << 8)
                | ((data[o + 2] & 0xff) << 16)
                | ((data[o + 3] & 0xff) << 24);
        return Float.intBitsToFloat(bits);
    }

    private static double readDoubleLE(byte[] data, int o) {
        long bits = (data[o] & 0xffL)
                | ((data[o + 1] & 0xffL) << 8)
                | ((data[o + 2] & 0xffL) << 16)
                | ((data[o + 3] & 0xffL) << 24)
                | ((data[o + 4] & 0xffL) << 32)
                | ((data[o + 5] & 0xffL) << 40)
                | ((data[o + 6] & 0xffL) << 48)
                | ((data[o + 7] & 0xffL) << 56);
        return Double.longBitsToDouble(bits);
    }

    private static int skipWire(byte[] data, int offset, int limit, int wire) {
        return switch (wire) {
            case 0 -> nextVarintEnd(data, offset);
            case 1 -> {
                if (offset + 8 > limit) throw new IllegalArgumentException("Truncated fixed64");
                yield offset + 8;
            }
            case 2 -> {
                int len = (int) readVarint(data, offset);
                int next = nextVarintEnd(data, offset);
                if (len < 0 || next + len > limit) throw new IllegalArgumentException("Truncated len");
                yield next + len;
            }
            case 5 -> {
                if (offset + 4 > limit) throw new IllegalArgumentException("Truncated fixed32");
                yield offset + 4;
            }
            default -> throw new IllegalArgumentException("Bad wire type");
        };
    }
}
