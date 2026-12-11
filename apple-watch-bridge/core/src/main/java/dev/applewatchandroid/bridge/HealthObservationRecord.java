package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/** Owned original record selected from an authenticated observation cell; never native acceptance. */
final class HealthObservationRecord implements AutoCloseable {
    private final String kind;
    private NativeHealthChangesCodec.Node root;
    private final NativeHealthChangesCodec.Node selected;
    private final NativeHealthActivityCacheCodec.ActivityCache activityCache;
    private final NativeHealthLocationSeriesCodec.LocationSeries locationSeries;
    private final NativeHealthEcgCodec.EcgSample ecgSample;

    private HealthObservationRecord(
            String kind,
            NativeHealthChangesCodec.Node root,
            NativeHealthChangesCodec.Node selected,
            NativeHealthActivityCacheCodec.ActivityCache activityCache,
            NativeHealthLocationSeriesCodec.LocationSeries locationSeries,
            NativeHealthEcgCodec.EcgSample ecgSample) {
        this.kind = kind;
        this.root = root;
        this.selected = selected;
        this.activityCache = activityCache;
        this.locationSeries = locationSeries;
        this.ecgSample = ecgSample;
    }

    static HealthObservationRecord decode(String kind, byte[] body) {
        if (kind == null || body == null || body.length < 8 || body.length > NativeHealthSyncCodec.MAX_BYTES + 8)
            throw new IllegalArgumentException("Invalid Health observation cell size");
        var buffer = ByteBuffer.wrap(body);
        int field = buffer.getInt(), item = buffer.getInt();
        boolean binarySample = switch (kind) {
            case "ACTIVITY_CACHE", "ROUTE", "ECG" -> true;
            default -> false;
        };
        boolean sample = binarySample || switch (kind) {
            case "QUANTITY", "CATEGORY", "WORKOUT", "DELETED" -> true;
            case "SOURCE", "DEVICE", "DEFAULTS", "PROTECTED_DEFAULTS" -> false;
            default -> throw new IllegalArgumentException("Unknown Health observation kind");
        };
        int expected = switch (kind) {
            case "CATEGORY" -> 3;
            case "QUANTITY" -> 4;
            case "WORKOUT" -> 5;
            case "ACTIVITY_CACHE" -> 7;
            case "DELETED" -> 9;
            case "ROUTE" -> 10;
            case "ECG" -> 22;
            default -> 0;
        };
        if (field != expected || item < 0 || !sample && item != 0)
            throw new IllegalArgumentException("Health observation selector/kind mismatch");
        var schema = sample ? NativeHealthChangesCodec.Schema.OBJECT_COLLECTION : switch (kind) {
            case "SOURCE" -> NativeHealthChangesCodec.Schema.SOURCE;
            case "DEVICE" -> NativeHealthChangesCodec.Schema.DEVICE;
            default -> NativeHealthChangesCodec.Schema.DOMAIN_DICTIONARY;
        };
        byte[] original = Arrays.copyOfRange(body, 8, body.length);
        NativeHealthChangesCodec.Node root = null;
        try {
            root = NativeHealthChangesCodec.decode(schema, original);
            var counts = NativeHealthObjectCodec.counts(root);
            int handledBinaryChildren = schema == NativeHealthChangesCodec.Schema.OBJECT_COLLECTION
                    ? root.byteCount(7) + root.byteCount(10) + root.byteCount(22)
                    : 0;
            if (counts.unknownFields() != 0 || (counts.opaqueChildren() - handledBinaryChildren) != 0)
                throw new IllegalArgumentException("Unsupported Health observation schema");
            NativeHealthChangesCodec.Node selected = root;
            NativeHealthActivityCacheCodec.ActivityCache cache = null;
            NativeHealthLocationSeriesCodec.LocationSeries route = null;
            NativeHealthEcgCodec.EcgSample ecg = null;
            if (binarySample) {
                if (item >= root.byteCount(field)) throw new IllegalArgumentException("Invalid Health observation item");
                byte[] itemBytes = root.bytesAt(field, item);
                try {
                    switch (kind) {
                        case "ACTIVITY_CACHE" -> {
                            cache = NativeHealthActivityCacheCodec.decode(itemBytes);
                            if (cache == null) throw new IllegalArgumentException("Invalid Health activity cache");
                        }
                        case "ROUTE" -> {
                            route = NativeHealthLocationSeriesCodec.decode(itemBytes);
                            if (route == null) throw new IllegalArgumentException("Invalid Health location series");
                        }
                        case "ECG" -> {
                            ecg = NativeHealthEcgCodec.decode(itemBytes);
                            if (ecg == null) throw new IllegalArgumentException("Invalid Health ECG sample");
                        }
                        default -> throw new IllegalArgumentException("Unknown binary Health kind");
                    }
                } finally {
                    Arrays.fill(itemBytes, (byte) 0);
                }
            } else if (sample) {
                List<NativeHealthChangesCodec.Node> children = root.children(field);
                if (item >= children.size()) throw new IllegalArgumentException("Invalid Health observation item");
                selected = children.get(item);
                var samples = selected.children(1);
                var header = samples.size() == 1 ? NativeHealthObjectCodec.header(samples.get(0)) : null;
                boolean complete = header != null && ("DELETED".equals(kind)
                        ? header.deletionStructurallyComplete()
                        : header.structurallyComplete());
                if (!complete)
                    throw new IllegalArgumentException("Incomplete Health observation sample");
            }
            var record = new HealthObservationRecord(kind, root, selected, cache, route, ecg);
            byte[] key = record.objectKey();
            try {
                if ((kind.equals("SOURCE") || kind.equals("DEVICE")) && (key == null || key.length != 16))
                    throw new IllegalArgumentException("Invalid Health observation UUID");
            } finally { if (key != null) Arrays.fill(key, (byte) 0); }
            root = null;
            return record;
        } finally {
            Arrays.fill(original, (byte) 0);
            if (root != null) root.close();
        }
    }

    private void requireOpen() { if (root == null) throw new IllegalStateException("Health observation closed"); }
    String kind() { requireOpen(); return kind; }
    /** Parent owns source/provenance/metadata nodes; their getters refuse use after close. */
    NativeHealthChangesCodec.Node collection() { requireOpen(); return root; }
    NativeHealthChangesCodec.Node selected() { requireOpen(); return selected; }

    NativeHealthObjectCodec.SampleHeader header() {
        requireOpen();
        return switch (kind) {
            case "QUANTITY", "CATEGORY", "WORKOUT", "DELETED" ->
                    NativeHealthObjectCodec.header(selected.children(1).get(0));
            case "ACTIVITY_CACHE" -> activityCache != null ? activityCache.sample() : null;
            case "ROUTE" -> locationSeries != null ? locationSeries.sample() : null;
            case "ECG" -> ecgSample != null ? ecgSample.sample() : null;
            default -> null;
        };
    }

    /** Original scope-local index identity, independently recomputed on every read. Caller wipes. */
    byte[] objectKey() {
        requireOpen();
        return switch (kind) {
            case "SOURCE" -> selected.bytes(5);
            case "DEVICE" -> selected.bytes(9);
            case "DEFAULTS", "PROTECTED_DEFAULTS" ->
                    NativeHealthObjectCodec.defaultsObservationKey(selected.int64(1), selected.string(2));
            default -> {
                var uuid = header().uuid();
                yield ByteBuffer.allocate(16)
                        .putLong(uuid.getMostSignificantBits())
                        .putLong(uuid.getLeastSignificantBits())
                        .array();
            }
        };
    }

    /** Exact build plus full-width code and native class must agree. No unknown-code/unit fallback. */
    NativeHealthTypeCatalog.Definition definition(String build) {
        requireOpen();
        var header = header();
        if (header == null) return null;
        var definition = NativeHealthTypeCatalog.lookup(build, header.dataType());
        if (definition == null) return null;
        return switch (kind) {
            case "QUANTITY" -> definition.quantity() ? definition : null;
            case "CATEGORY" -> definition.category() ? definition : null;
            case "WORKOUT" -> definition.workout() ? definition : null;
            case "ACTIVITY_CACHE" -> definition.code() == NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE ? definition : null;
            case "ROUTE" -> definition.code() == NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE ? definition : null;
            case "ECG" -> definition.code() == NativeHealthTypeCatalog.CODE_ECG ? definition : null;
            default -> definition;
        };
    }

    record SeriesDatum(Double startReferenceSeconds, Double endReferenceSeconds, Double value) {
        @Override public String toString() { return "Health quantity series datum (values withheld)"; }
    }

    Double canonicalValue() { requireOpen(); return kind.equals("QUANTITY") ? selected.doubleValue(2) : null; }
    Double originalValue() { requireOpen(); return kind.equals("QUANTITY") ? selected.doubleValue(3) : null; }
    String originalUnit() { requireOpen(); return kind.equals("QUANTITY") ? selected.string(4) : null; }

    List<SeriesDatum> quantitySeriesData() {
        requireOpen();
        if (!kind.equals("QUANTITY")) return List.of();
        var series = selected.children(12);
        if (series.isEmpty()) return List.of();
        var datums = new java.util.ArrayList<SeriesDatum>(series.size());
        for (var datum : series) {
            datums.add(new SeriesDatum(datum.doubleValue(3), datum.doubleValue(1), datum.doubleValue(2)));
        }
        return List.copyOf(datums);
    }

    Double seriesLastValue() {
        requireOpen();
        if (!kind.equals("QUANTITY")) return null;
        var series = selected.children(12);
        for (int i = series.size() - 1; i >= 0; i--) {
            Double value = series.get(i).doubleValue(2);
            if (value != null && Double.isFinite(value)) return value;
        }
        return null;
    }

    Double seriesSumValue() {
        requireOpen();
        if (!kind.equals("QUANTITY")) return null;
        var series = selected.children(12);
        if (series.isEmpty()) return null;
        double sum = 0.0;
        boolean any = false;
        for (var datum : series) {
            Double value = datum.doubleValue(2);
            if (value != null && Double.isFinite(value)) { sum += value; any = true; }
        }
        return any ? sum : null;
    }

    Long categoryValue() { requireOpen(); return kind.equals("CATEGORY") ? selected.int64(2) : null; }
    NativeHealthWorkoutCatalog.Summary workoutSummary() {
        requireOpen();
        return kind.equals("WORKOUT") ? NativeHealthWorkoutCatalog.summarize(selected) : null;
    }
    NativeHealthActivityCacheCodec.ActivityCache activityCache() { requireOpen(); return activityCache; }
    NativeHealthLocationSeriesCodec.LocationSeries locationSeries() { requireOpen(); return locationSeries; }
    NativeHealthEcgCodec.EcgSample ecgSample() { requireOpen(); return ecgSample; }

    @Override public String toString() { return "Original Health observation (values withheld)"; }
    @Override public void close() { if (root != null) { root.close(); root = null; } }
}
