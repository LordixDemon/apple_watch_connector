package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Verified read-only decoder for Apple HealthDaemon {@code HDCodableLocationSeries}
 * ({@code HDCodableObjectCollection} field 10, {@code HDLocationSeriesSyncEntity} entity 18)
 * and {@code HDCodableLocationDatum}.
 *
 * <p>Field tags verified directly against Apple's {@code HealthDaemon.framework}:</p>
 * <ul>
 *   <li>{@code HDCodableLocationSeries}: {@code 1=sample, 2=frozen, 3=continuationUUID,
 *       4=final, 10=locationDatas (repeated HDCodableLocationDatum)}.</li>
 *   <li>{@code HDCodableLocationDatum}: {@code 1=timestamp (Apple ref sec), 2=latitude (deg),
 *       3=longitude (deg), 4=altitude (m), 5=speed (m/s), 6=course (deg),
 *       7=horizontalAccuracy (m)}.</li>
 * </ul>
 */
final class NativeHealthLocationSeriesCodec {
    static final int MAX_ROUTE_POINTS = 160;
    private static final int MAX_RAW_DATUMS = 4096;

    private NativeHealthLocationSeriesCodec() { }

    record RoutePoint(long timestampMs, double latitude, double longitude, Double altitudeMeters) {
        @Override public String toString() { return "Health route point (values withheld)"; }
    }

    record LocationSeries(
            NativeHealthObjectCodec.SampleHeader sample,
            boolean frozen,
            boolean isFinal,
            int totalPoints,
            Double elevationGainMeters,
            Double minAltitudeMeters,
            Double maxAltitudeMeters,
            List<RoutePoint> points
    ) {
        @Override public String toString() { return "Health location series (values withheld)"; }
    }

    static LocationSeries decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > NativeHealthSyncCodec.MAX_BYTES) {
            return null;
        }
        try {
            var reader = new NativeHealthSyncCodec.Reader(bytes);
            NativeHealthObjectCodec.SampleHeader header = null;
            boolean frozen = false;
            boolean isFinal = false;
            List<RoutePoint> rawPoints = new ArrayList<>();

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
                    case 2 -> { if (wire != 0) return null; frozen = reader.varint() != 0L; }
                    case 4 -> { if (wire != 0) return null; isFinal = reader.varint() != 0L; }
                    case 10 -> {
                        if (wire != 2) return null;
                        byte[] datumBytes = reader.bytes();
                        try {
                            if (rawPoints.size() < MAX_RAW_DATUMS) {
                                RoutePoint pt = decodeDatum(datumBytes);
                                if (pt != null) rawPoints.add(pt);
                            }
                        } finally { Arrays.fill(datumBytes, (byte) 0); }
                    }
                    default -> reader.skip(tag);
                }
            }
            if (header == null || !header.structurallyComplete() || rawPoints.isEmpty()) {
                return null;
            }
            double elevGain = 0.0;
            double minAlt = Double.POSITIVE_INFINITY;
            double maxAlt = Double.NEGATIVE_INFINITY;
            Double prevAlt = null;
            for (RoutePoint pt : rawPoints) {
                Double alt = pt.altitudeMeters();
                if (alt != null && Double.isFinite(alt)) {
                    if (alt < minAlt) minAlt = alt;
                    if (alt > maxAlt) maxAlt = alt;
                    if (prevAlt != null && alt - prevAlt > 0.5) {
                        elevGain += (alt - prevAlt);
                    }
                    prevAlt = alt;
                }
            }
            List<RoutePoint> simplified = downsample(rawPoints, MAX_ROUTE_POINTS);
            return new LocationSeries(
                    header,
                    frozen,
                    isFinal,
                    rawPoints.size(),
                    Double.isFinite(minAlt) ? elevGain : null,
                    Double.isFinite(minAlt) ? minAlt : null,
                    Double.isFinite(maxAlt) ? maxAlt : null,
                    Collections.unmodifiableList(simplified)
            );
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static RoutePoint decodeDatum(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        var reader = new NativeHealthSyncCodec.Reader(bytes);
        Double tsRef = null;
        Double lat = null;
        Double lon = null;
        Double alt = null;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> { if (wire != 1) return null; tsRef = Double.longBitsToDouble(reader.fixed64()); }
                case 2 -> { if (wire != 1) return null; lat = Double.longBitsToDouble(reader.fixed64()); }
                case 3 -> { if (wire != 1) return null; lon = Double.longBitsToDouble(reader.fixed64()); }
                case 4 -> { if (wire != 1) return null; alt = Double.longBitsToDouble(reader.fixed64()); }
                default -> reader.skip(tag);
            }
        }
        if (tsRef == null || lat == null || lon == null
                || !Double.isFinite(tsRef) || !Double.isFinite(lat) || !Double.isFinite(lon)
                || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
            return null;
        }
        Double cleanAlt = (alt != null && Double.isFinite(alt) && alt > -1000.0 && alt < 15000.0) ? alt : null;
        return new RoutePoint(NativeHealthSleepCatalog.toEpochMillis(tsRef), lat, lon, cleanAlt);
    }

    private static List<RoutePoint> downsample(List<RoutePoint> points, int maxPoints) {
        if (points.size() <= maxPoints) return new ArrayList<>(points);
        List<RoutePoint> out = new ArrayList<>(maxPoints);
        int n = points.size();
        for (int i = 0; i < maxPoints; i++) {
            int idx = (int) Math.round((long) i * (n - 1) / (double) (maxPoints - 1));
            out.add(points.get(idx));
        }
        return out;
    }
}
