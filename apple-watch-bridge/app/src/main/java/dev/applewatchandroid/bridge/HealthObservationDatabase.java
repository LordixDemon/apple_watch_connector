package dev.applewatchandroid.bridge;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Transactional encrypted Health observations database with SQLite WAL, compact per-sample
 * encoding, rolling retention pruning, and bounded verified in-memory read caching to eliminate
 * redundant AndroidKeyStore KeyMint IPC storms.
 */
final class HealthObservationDatabase {
    private static final int MAX_ROWS = 8192;
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_MEMORY_CACHE_BYTES = 8 * 1024 * 1024;
    static final int RESEAL_BATCH_ROWS = 256;
    static final int RESEAL_BATCH_BYTES = 2 * 1024 * 1024;
    private static final int SCHEMA_VERSION = 3;
    private static final double APPLE_EPOCH_OFFSET_SECONDS = 978307200.0;
    private static final SecureRandom TEMP_NAME_RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    // Bounded LRU of AES-GCM (plus write-time HMAC) verified plaintext bodies keyed by (scope, kind, object, variant).
    // Wiped on disconnect/close/unpair so plaintext never lingers in memory after a Watch session ends.
    private static final LinkedHashMap<String, byte[]> VERIFIED_CACHE =
            new LinkedHashMap<>(256, 0.75f, true);
    private static int verifiedCacheBytes = 0;

    // KeyStore handles plus the unwrapped in-memory software data key stay cached across reconnects
    // (1 KeyMint unwrap per load); the software data key is destroyed and references cleared on close or unpair.
    private static Path cachedKeysPath;
    private static HealthObservationCipher cachedKeys;

    private final File file, dataKeyFile;
    private final Context context;

    record Result(int inserted, int duplicate, int uniqueQuantity, int uniqueCategory, int sampleVariants, int variants) { }
    record ReadSummary(int records, int quantityDefinitions, int categoryDefinitions, int canonicalUnits,
                       int canonicalValues, int originalValues, int originalUnits, int categoryValues, int unrecognizedSamples) { }
    record ReadAndDashboard(ReadSummary summary, HealthDashboardProjector.Snapshot dashboard) { }
    @FunctionalInterface interface Visitor { void visit(HealthObservationRecord record) throws Exception; }
    record Reseal(String table, String scope, String kind, String object, String variant, byte[] sealed) { }
    @FunctionalInterface interface ResealWriter { boolean write(List<Reseal> rows); }
    @FunctionalInterface interface EnvelopeRowProbe { boolean hasEnvelopeRows() throws Exception; }
    @FunctionalInterface interface KeystoreProvider { HealthObservationCipher load() throws Exception; }
    private record Row(String kind, String object, String variant, byte[] sealed, byte[] plainCopy, long observedAtMs) { }

    static final class ResealBuffer {
        private final List<Reseal> rows = new ArrayList<>();
        private long totalBytes = 0L;

        boolean canAccept(int bytes) {
            return bytes >= 0 && (rows.isEmpty() || totalBytes + bytes <= RESEAL_BATCH_BYTES);
        }

        void add(Reseal row) {
            if (row == null || row.sealed == null) throw new IllegalArgumentException("Missing reseal row");
            rows.add(row);
            totalBytes += row.sealed.length;
        }

        boolean shouldFlush() {
            return rows.size() >= RESEAL_BATCH_ROWS || totalBytes >= RESEAL_BATCH_BYTES;
        }

        boolean isEmpty() {
            return rows.isEmpty();
        }

        boolean flush(ResealWriter writer) {
            if (rows.isEmpty()) return true;
            try {
                return writer.write(List.copyOf(rows));
            } finally {
                clearAndWipe();
            }
        }

        void clearAndWipe() {
            for (Reseal row : rows) wipe(row.sealed);
            rows.clear();
            totalBytes = 0L;
        }
    }

    HealthObservationDatabase(Context context) {
        this.context = context.getApplicationContext();
        file = context.getDatabasePath("health-observations-v1.db");
        dataKeyFile = context.getDatabasePath("health-observations-v1.datakey");
    }

    boolean hasObservations() {
        return Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /** Securely wipes the verified in-memory read cache (retaining cached storage keys across reconnects). */
    static void clearMemoryCache() {
        synchronized (LOCK) {
            clearMemoryCacheLocked();
        }
    }

    /** Securely wipes the verified read cache and destroys the cached software data key (on close or unpair). */
    static void clearMemoryCacheAndKeys() {
        synchronized (LOCK) {
            clearMemoryCacheLocked();
            var previous = cachedKeys;
            cachedKeys = null;
            cachedKeysPath = null;
            if (previous != null) previous.destroyDataKey();
        }
    }

    private static void clearMemoryCacheLocked() {
        for (byte[] entry : VERIFIED_CACHE.values()) {
            wipe(entry);
        }
        VERIFIED_CACHE.clear();
        verifiedCacheBytes = 0;
    }

    static void putCacheForTest(String key, byte[] plain) {
        synchronized (LOCK) {
            putCacheLocked(key, plain);
        }
    }

    static int verifiedCacheSizeForTest() {
        synchronized (LOCK) {
            return VERIFIED_CACHE.size();
        }
    }

    static int verifiedCacheBytesForTest() {
        synchronized (LOCK) {
            return verifiedCacheBytes;
        }
    }

    private static String cacheKey(String scope, String kind, String object, String variant) {
        return scope + "\n" + kind + "\n" + object + "\n" + variant;
    }

    private static void putCacheLocked(String key, byte[] plain) {
        if (plain == null || plain.length > MAX_MEMORY_CACHE_BYTES / 4) return;
        byte[] old = VERIFIED_CACHE.remove(key);
        if (old != null) {
            verifiedCacheBytes -= old.length;
            wipe(old);
        }
        while (verifiedCacheBytes + plain.length > MAX_MEMORY_CACHE_BYTES && !VERIFIED_CACHE.isEmpty()) {
            Iterator<Map.Entry<String, byte[]>> it = VERIFIED_CACHE.entrySet().iterator();
            Map.Entry<String, byte[]> eldest = it.next();
            verifiedCacheBytes -= eldest.getValue().length;
            wipe(eldest.getValue());
            it.remove();
        }
        VERIFIED_CACHE.put(key, plain.clone());
        verifiedCacheBytes += plain.length;
    }

    private static void removeCacheLocked(String key) {
        byte[] old = VERIFIED_CACHE.remove(key);
        if (old != null) {
            verifiedCacheBytes -= old.length;
            wipe(old);
        }
    }

    /** Read existing storage only. Nothing leaves the worker except aggregate validation counts. */
    ReadSummary readSummary(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity, String build) throws Exception {
        int[] counts = new int[9];
        visit(pair, local, peer, identity, record -> {
            counts[0]++;
            var definition = record.definition(build);
            if (record.kind().equals("QUANTITY")) {
                if (definition != null) { counts[1]++; if (definition.canonicalUnit() != null) counts[3]++; }
                else counts[8]++;
                Double canonical = record.canonicalValue(), original = record.originalValue();
                if (canonical != null && Double.isFinite(canonical)) counts[4]++;
                if (original != null && Double.isFinite(original)) counts[5]++;
                if (record.originalUnit() != null) counts[6]++;
            } else if (record.kind().equals("CATEGORY")) {
                if (definition != null) counts[2]++; else counts[8]++;
                if (record.categoryValue() != null) counts[7]++;
            }
        });
        return new ReadSummary(counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6], counts[7], counts[8]);
    }

    /** Deduplicated, tombstone-retired projection including sleep-stage aggregation. */
    HealthObservationSummary.Snapshot summarize(UUID pair, UUID local, UUID peer,
                                                NativeHealthSyncCodec.Identity identity,
                                                String build, java.time.ZoneId zone) throws Exception {
        var builder = new HealthObservationSummary.Builder(build, zone);
        visit(pair, local, peer, identity, builder::accept);
        return builder.build();
    }

    /** Full unified dashboard projection (vitals, activity, sleep hypnogram, workouts). */
    HealthDashboardProjector.Snapshot projectDashboard(UUID pair, UUID local, UUID peer,
                                                       NativeHealthSyncCodec.Identity identity,
                                                       String build, java.time.ZoneId zone) throws Exception {
        var builder = new HealthDashboardProjector.Builder(build, zone, java.time.Instant.now());
        visit(pair, local, peer, identity, builder::accept);
        return builder.build();
    }

    /** Single-pass summary + dashboard projection using the verified in-memory cache. */
    ReadAndDashboard readSummaryAndDashboard(UUID pair, UUID local, UUID peer,
                                             NativeHealthSyncCodec.Identity identity,
                                             String build, java.time.ZoneId zone) throws Exception {
        int[] counts = new int[9];
        boolean supportedBuild = NativeHealthTypeCatalog.isSupportedBuild(build);
        var builder = supportedBuild ? new HealthDashboardProjector.Builder(build, zone, java.time.Instant.now()) : null;
        visit(pair, local, peer, identity, record -> {
            counts[0]++;
            var definition = record.definition(build);
            if (record.kind().equals("QUANTITY")) {
                if (definition != null) { counts[1]++; if (definition.canonicalUnit() != null) counts[3]++; }
                else counts[8]++;
                Double canonical = record.canonicalValue(), original = record.originalValue();
                if (canonical != null && Double.isFinite(canonical)) counts[4]++;
                if (original != null && Double.isFinite(original)) counts[5]++;
                if (record.originalUnit() != null) counts[6]++;
            } else if (record.kind().equals("CATEGORY")) {
                if (definition != null) counts[2]++; else counts[8]++;
                if (record.categoryValue() != null) counts[7]++;
            }
            if (builder != null) builder.accept(record);
        });
        var summary = new ReadSummary(counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6], counts[7], counts[8]);
        return new ReadAndDashboard(summary, builder != null ? builder.build() : null);
    }

    /** Callback record lifetime ends on return. Consumers publish only after this method succeeds. */
    interface IndexedVisitor {
        void visit(HealthObservationRecord record, String variant) throws Exception;
    }

    void visit(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity, Visitor visitor) throws Exception {
        if (visitor == null) throw new IllegalArgumentException("Missing Health observation visitor");
        visit(pair, local, peer, identity, (record, variant) -> visitor.visit(record), false);
    }

    long visitForExport(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity,
                        IndexedVisitor visitor) throws Exception {
        return visit(pair, local, peer, identity, visitor, true);
    }

    private long visit(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity,
                       IndexedVisitor visitor, boolean includePending) throws Exception {
        validateScope(pair, local, peer, identity);
        if (visitor == null) throw new IllegalArgumentException("Missing Health observation visitor");
        synchronized (LOCK) {
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new GeneralSecurityException("Existing Health observation database unavailable");
            var cipher = keys(true, dataKeyFile);
            byte[] scopeBytes = scope(pair, local, peer, identity);
            String scope;
            try { scope = cipher.token("scope-v1".getBytes(StandardCharsets.US_ASCII), scopeBytes); }
            finally { wipe(scopeBytes); }
            ResealBuffer reseals = new ResealBuffer();
            try {
                long watermark = visitLocked(cipher, scope, visitor, includePending, reseals, this::reseal);
                if (!reseals.isEmpty()) reseals.flush(this::reseal);
                return watermark;
            } finally {
                reseals.clearAndWipe();
            }
        }
    }

    private long visitLocked(HealthObservationCipher cipher, String scope, IndexedVisitor visitor,
                             boolean includePending, ResealBuffer reseals, ResealWriter writer) throws Exception {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            int ver = db.getVersion();
            if (ver < 1 || ver > SCHEMA_VERSION)
                throw new IllegalStateException("Unsupported Health observation database version");
            boolean canFlushMidRead = false;
            try (var journal = db.rawQuery("PRAGMA journal_mode", null)) {
                canFlushMidRead = journal.moveToFirst() && "wal".equalsIgnoreCase(journal.getString(0));
            }
            boolean pending = includePending && ver == SCHEMA_VERSION;
            long watermark = 0;
            if (pending) {
                try (var cursor = db.rawQuery("SELECT COALESCE(MAX(seq),0) FROM export_pending WHERE scope=?",
                        new String[]{scope})) {
                    cursor.moveToFirst();
                    watermark = cursor.getLong(0);
                }
            }
            String regular = "SELECT kind,object,variant,length(sealed),0 AS pending FROM observations WHERE scope=?";
            String extra = " UNION ALL SELECT p.kind,p.object,p.variant,length(p.sealed),1 FROM export_pending p"
                    + " WHERE p.scope=? AND NOT EXISTS (SELECT 1 FROM observations o WHERE"
                    + " o.scope=p.scope AND o.kind=p.kind AND o.object=p.object AND o.variant=p.variant)";
            int rowLimit = pending ? 2 * MAX_ROWS : MAX_ROWS;
            int byteLimit = pending ? 2 * MAX_BYTES : MAX_BYTES;
            int rows = 0, bytes = 0;
            try (var query = db.rawQuery(regular + (pending ? extra : "") + " ORDER BY kind,object,variant",
                    pending ? new String[]{scope, scope} : new String[]{scope})) {
                while (query.moveToNext()) {
                    if (++rows > rowLimit) throw new IllegalStateException("Health observation read rows budget");
                    long size = query.getLong(3);
                    if (size < 29 || size > NativeHealthSyncCodec.MAX_BYTES + 37)
                        throw new GeneralSecurityException("Invalid Health observation ciphertext size");
                    bytes = Math.addExact(bytes, (int) size);
                    if (bytes > byteLimit) throw new IllegalStateException("Health observation read bytes budget");
                    String kind = query.getString(0), object = query.getString(1), variant = query.getString(2);
                    String keyStr = cacheKey(scope, kind, object, variant);
                    byte[] cached = VERIFIED_CACHE.get(keyStr);
                    if (cached != null) {
                        try (var record = HealthObservationRecord.decode(kind, cached)) {
                            visitor.visit(record, variant);
                        }
                        continue;
                    }
                    byte[] sealed = null, plain = null;
                    String table = query.getInt(4) == 1 ? "export_pending" : "observations";
                    try (var blobQ = db.rawQuery(
                            "SELECT sealed FROM " + table
                                    + " WHERE scope=? AND kind=? AND object=? AND variant=?",
                            new String[]{scope, kind, object, variant})) {
                        if (!blobQ.moveToFirst()) continue;
                        sealed = blobQ.getBlob(0);
                        // GCM authenticates the row against its scope, kind, object and variant (all in the AAD),
                        // so a swapped or altered row fails here. Recomputing both index HMACs on every read
                        // added two KeyMint round trips per row and kept a core busy after each cold start.
                        byte[] aad = HealthObservationCipher.aad(scope, kind, object, variant);
                        plain = cipher.open(sealed, aad);
                        try (var record = HealthObservationRecord.decode(kind, plain)) {
                            if (cipher.needsReseal(sealed) && (canFlushMidRead || reseals.canAccept(sealed.length))) {
                                byte[] updated = cipher.seal(plain, aad);
                                try {
                                    reseals.add(new Reseal(table, scope, kind, object, variant, updated));
                                    updated = null;
                                } finally {
                                    wipe(updated);
                                }
                            }
                            putCacheLocked(keyStr, plain);
                            visitor.visit(record, variant);
                        }
                    } finally { wipe(sealed); wipe(plain); }
                    if (canFlushMidRead && reseals.shouldFlush()) {
                        if (!reseals.flush(writer)) canFlushMidRead = false;
                    }
                }
            }
            return watermark;
        }
    }

    /**
     * One-time move of rows sealed directly with the KeyMint key onto the software data key, so
     * subsequent cold reads decrypt them without a KeyMint round trip each. Only updates rows still
     * stored in format 1 (0x01); already-migrated or pruned rows are left alone. If a write fails,
     * old rows still open through KeyMint and migration retries after cache clear or restart.
     */
    private boolean reseal(List<Reseal> rows) {
        try (var db = SQLiteDatabase.openDatabase(
                file.getPath(),
                null,
                SQLiteDatabase.OPEN_READWRITE
                        | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                        | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            db.execSQL("PRAGMA synchronous=NORMAL");
            db.beginTransaction();
            try {
                for (Reseal row : rows) {
                    var values = new ContentValues();
                    values.put("sealed", row.sealed);
                    db.update(row.table, values,
                            "scope=? AND kind=? AND object=? AND variant=? AND substr(sealed,1,1)=x'01'",
                            new String[]{row.scope, row.kind, row.object, row.variant});
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    void clearExportPending(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity,
                            long watermark) throws Exception {
        clearExportPending(pair, local, peer, identity, watermark,
                java.util.Set.of("QUANTITY", "CATEGORY", "WORKOUT", "ROUTE", "DELETED"));
    }

    void clearExportPending(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity,
                            long watermark, java.util.Set<String> allowedKinds) throws Exception {
        if (watermark == 0 || allowedKinds == null || allowedKinds.isEmpty()) return;
        synchronized (LOCK) {
            byte[] scopeBytes = scope(pair, local, peer, identity);
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)) {
                String scope = keys(true).token("scope-v1".getBytes(StandardCharsets.US_ASCII), scopeBytes);
                var placeholders = new StringBuilder();
                var args = new String[2 + allowedKinds.size()];
                args[0] = scope;
                args[1] = Long.toString(watermark);
                int idx = 0;
                for (String kind : allowedKinds) {
                    if (idx > 0) placeholders.append(',');
                    placeholders.append('?');
                    args[2 + idx++] = kind;
                }
                db.delete("export_pending", "scope=? AND seq<=? AND kind IN (" + placeholders + ")", args);
            } finally { wipe(scopeBytes); }
        }
    }

    static HealthObservationCipher exportCipher() throws Exception {
        return keys(true);
    }

    /**
     * Persists authenticated observations in compact per-sample rows so a 100-sample
     * {@code OBJECT_COLLECTION} never duplicates 100× in SQLite, and unknown/opaque sibling
     * fields on newer watchOS builds never discard valid Heart Rate / Activity / Sleep / ECG rows.
     */
    Result observe(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity,
                   NativeHealthChangesCodec.Node change) throws Exception {
        validateScope(pair, local, peer, identity);
        var schema = NativeHealthObjectCodec.schemaFor(change);
        if (schema == null) return new Result(0, 0, 0, 0, 0, 0);
        synchronized (LOCK) {
            boolean existing = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS);
            if (existing && !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new GeneralSecurityException("Invalid Health observation database path");
            HealthObservationCipher cipher = keys(existing, dataKeyFile);
            byte[] scopeBytes = scope(pair, local, peer, identity);
            String scope;
            try { scope = cipher.token("scope-v1".getBytes(StandardCharsets.US_ASCII), scopeBytes); }
            finally { wipe(scopeBytes); }
            List<Row> rows = new ArrayList<>();
            int total = 0;
            long nowMs = System.currentTimeMillis();
            try {
                for (int i = 0; i < change.byteCount(4); i++) {
                    byte[] original = change.bytesAt(4, i);
                    try (var object = NativeHealthChangesCodec.decode(schema, original)) {
                        if (schema == NativeHealthChangesCodec.Schema.OBJECT_COLLECTION) {
                            for (int field : new int[]{3, 4, 5, 9}) {
                                var children = object.children(field);
                                for (int item = 0; item < children.size(); item++) {
                                    var childNode = children.get(item);
                                    if (childNode.unknownFieldsDeep() != 0) continue;
                                    var sample = childNode.children(1);
                                    if (sample.isEmpty()) continue;
                                    var header = NativeHealthObjectCodec.header(sample.get(0));
                                    boolean complete = field == 9
                                            ? header.deletionStructurallyComplete()
                                            : header.structurallyComplete();
                                    if (!complete) continue;
                                    String kind = switch (field) {
                                        case 3 -> "CATEGORY";
                                        case 4 -> "QUANTITY";
                                        case 5 -> "WORKOUT";
                                        default -> "DELETED";
                                    };
                                    long tsMs = headerTimestampMs(header, nowMs);
                                    byte[] singleItem = childNode.original();
                                    byte[] compact = wrapSingleItemCollection(field, singleItem);
                                    try {
                                        add(rows, cipher, scope, kind, uuid(header.uuid()), compact, field, 0, tsMs);
                                    } finally {
                                        wipe(singleItem);
                                        wipe(compact);
                                    }
                                }
                            }
                            for (int item = 0; item < object.byteCount(7); item++) {
                                byte[] raw = object.bytesAt(7, item);
                                byte[] compact = null;
                                try {
                                    var cache = NativeHealthActivityCacheCodec.decode(raw);
                                    if (cache == null || cache.sample() == null || !cache.sample().structurallyComplete())
                                        continue;
                                    compact = wrapSingleItemCollection(7, raw);
                                    add(rows, cipher, scope, "ACTIVITY_CACHE", uuid(cache.sample().uuid()),
                                            compact, 7, 0, headerTimestampMs(cache.sample(), nowMs));
                                } finally { wipe(raw); wipe(compact); }
                            }
                            for (int item = 0; item < object.byteCount(10); item++) {
                                byte[] raw = object.bytesAt(10, item);
                                byte[] compact = null;
                                try {
                                    var series = NativeHealthLocationSeriesCodec.decode(raw);
                                    if (series == null || series.sample() == null || !series.sample().structurallyComplete())
                                        continue;
                                    compact = wrapSingleItemCollection(10, raw);
                                    add(rows, cipher, scope, "ROUTE", uuid(series.sample().uuid()),
                                            compact, 10, 0, headerTimestampMs(series.sample(), nowMs));
                                } finally { wipe(raw); wipe(compact); }
                            }
                            for (int item = 0; item < object.byteCount(22); item++) {
                                byte[] raw = object.bytesAt(22, item);
                                byte[] compact = null;
                                try {
                                    var ecg = NativeHealthEcgCodec.decode(raw);
                                    if (ecg == null || ecg.sample() == null || !ecg.sample().structurallyComplete())
                                        continue;
                                    compact = wrapSingleItemCollection(22, raw);
                                    add(rows, cipher, scope, "ECG", uuid(ecg.sample().uuid()),
                                            compact, 22, 0, headerTimestampMs(ecg.sample(), nowMs));
                                } finally { wipe(raw); wipe(compact); }
                            }
                        } else {
                            if (object.unknownFieldsDeep() != 0) continue;
                            byte[] key;
                            String kind;
                            if (schema == NativeHealthChangesCodec.Schema.SOURCE || schema == NativeHealthChangesCodec.Schema.DEVICE) {
                                key = object.bytes(schema == NativeHealthChangesCodec.Schema.SOURCE ? 5 : 9);
                                if (key == null || key.length != 16) { wipe(key); continue; }
                                kind = schema == NativeHealthChangesCodec.Schema.SOURCE ? "SOURCE" : "DEVICE";
                            } else {
                                key = NativeHealthObjectCodec.defaultsObservationKey(object.int64(1), object.string(2));
                                var identifiers = change.children(9);
                                boolean protectedDefaults = identifiers.isEmpty() ? Integer.valueOf(17).equals(change.int32(1))
                                        : Long.valueOf(17).equals(identifiers.get(0).int64(2));
                                kind = protectedDefaults ? "PROTECTED_DEFAULTS" : "DEFAULTS";
                            }
                            add(rows, cipher, scope, kind, key, original, 0, 0, nowMs);
                        }
                    } finally { wipe(original); }
                }
                for (Row row : rows) total = Math.addExact(total, row.sealed.length);
                if (rows.size() > MAX_ROWS || total > MAX_BYTES)
                    throw new IllegalArgumentException("Health observation batch budget");
                return write(cipher, scope, rows);
            } finally {
                for (Row row : rows) {
                    wipe(row.sealed);
                    wipe(row.plainCopy);
                }
            }
        }
    }

    private static long headerTimestampMs(NativeHealthObjectCodec.SampleHeader header, long fallbackMs) {
        if (header == null) return fallbackMs;
        Double sec = header.endReferenceSeconds() != null ? header.endReferenceSeconds() : header.startReferenceSeconds();
        if (sec == null || !Double.isFinite(sec)) return fallbackMs;
        return Math.round((sec + APPLE_EPOCH_OFFSET_SECONDS) * 1000.0);
    }

    /** Encodes a single length-delimited field inside an OBJECT_COLLECTION message. */
    private static byte[] wrapSingleItemCollection(int field, byte[] itemBytes) {
        var out = new ByteArrayOutputStream(itemBytes.length + 12);
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, itemBytes.length);
        out.writeBytes(itemBytes);
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) (v & 0x7fL) | 0x80);
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void add(List<Row> rows, HealthObservationCipher cipher, String scope, String kind,
                            byte[] identity, byte[] original, int field, int item, long observedAtMs) throws Exception {
        byte[] domain = (scope + "\n" + kind).getBytes(StandardCharsets.US_ASCII);
        byte[] body = ByteBuffer.allocate(8 + original.length).putInt(field).putInt(item).put(original).array();
        try {
            if (rows.size() >= MAX_ROWS) throw new IllegalArgumentException("Health observation batch rows");
            long bytes = body.length + 29;
            for (Row row : rows) bytes += row.sealed.length;
            if (bytes > MAX_BYTES) throw new IllegalArgumentException("Health observation batch bytes");
            String object = cipher.token(domain, identity), variant = cipher.token(domain, body);
            byte[] sealed = cipher.seal(body, HealthObservationCipher.aad(scope, kind, object, variant));
            rows.add(new Row(kind, object, variant, sealed, body.clone(), observedAtMs));
        } finally { wipe(identity); wipe(domain); wipe(body); }
    }

    private Result write(HealthObservationCipher cipher, String scope, List<Row> rows) throws Exception {
        File parent = file.getParentFile();
        if (parent == null || !parent.exists() && !parent.mkdirs())
            throw new IllegalStateException("Health database directory unavailable");
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            db.enableWriteAheadLogging();
            db.execSQL("PRAGMA synchronous=NORMAL");
            int version = db.getVersion();
            boolean initialize = version == 0;
            if (initialize) {
                try (var tables = db.rawQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name!='android_metadata'",
                        null)) {
                    tables.moveToFirst();
                    if (tables.getLong(0) != 0) throw new IllegalStateException("Unrecognized Health database schema");
                }
            } else if (version < 1 || version > SCHEMA_VERSION) {
                throw new IllegalStateException("Unsupported Health observation database version");
            }
            List<Row> newlyInserted = new ArrayList<>();
            List<String> prunedCacheKeys = new ArrayList<>();
            db.beginTransaction();
            int inserted = 0, duplicate = 0;
            try {
                if (initialize) {
                    db.execSQL("CREATE TABLE observations(scope TEXT NOT NULL,kind TEXT NOT NULL,object TEXT NOT NULL,variant TEXT NOT NULL,sealed BLOB NOT NULL,observed_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,kind,object,variant)) WITHOUT ROWID");
                } else if (version == 1) {
                    db.execSQL("ALTER TABLE observations ADD COLUMN observed_at INTEGER NOT NULL DEFAULT 0");
                }
                if (version < SCHEMA_VERSION) {
                    db.execSQL("CREATE TABLE export_pending(seq INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT NOT NULL,"
                            + "kind TEXT NOT NULL,object TEXT NOT NULL,variant TEXT NOT NULL,sealed BLOB NOT NULL,"
                            + "UNIQUE(scope,kind,object,variant))");
                    db.setVersion(SCHEMA_VERSION);
                }
                for (Row row : rows) {
                    boolean exists;
                    try (var cursor = db.rawQuery(
                            "SELECT 1 FROM observations WHERE scope=? AND kind=? AND object=? AND variant=?",
                            new String[]{scope, row.kind, row.object, row.variant})) {
                        exists = cursor.moveToFirst();
                    }
                    if (exists) {
                        duplicate++;
                        continue;
                    }
                    ContentValues values = new ContentValues();
                    values.put("scope", scope);
                    values.put("kind", row.kind);
                    values.put("object", row.object);
                    values.put("variant", row.variant);
                    values.put("sealed", row.sealed);
                    values.put("observed_at", row.observedAtMs);
                    db.insertOrThrow("observations", null, values);
                    inserted++;
                    newlyInserted.add(row);
                }
                if (inserted > 0) {
                    pruneToBudget(db, prunedCacheKeys, HealthConnectExport.canExport(context));
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            // Populate verified memory cache strictly AFTER durable SQLite commit.
            for (Row row : newlyInserted) {
                putCacheLocked(cacheKey(scope, row.kind, row.object, row.variant), row.plainCopy);
            }
            for (String prunedKey : prunedCacheKeys) {
                removeCacheLocked(prunedKey);
            }
            int quantity = 0, category = 0, variants = 0, sampleVariants = 0;
            try (var query = db.rawQuery(
                    "SELECT kind,COUNT(DISTINCT object),COUNT(*) FROM observations WHERE scope=? GROUP BY kind",
                    new String[]{scope})) {
                while (query.moveToNext()) {
                    String kind = query.getString(0);
                    int count = query.getInt(2);
                    variants += count;
                    if (kind.equals("QUANTITY")) { quantity = query.getInt(1); sampleVariants += count; }
                    if (kind.equals("CATEGORY")) { category = query.getInt(1); sampleVariants += count; }
                }
            }
            return new Result(inserted, duplicate, quantity, category, sampleVariants, variants);
        }
    }

    /**
     * Rolling retention guard: if total rows or bytes exceed budget, prunes the oldest
     * QUANTITY/CATEGORY rows first (keeping Workouts, ECGs, ActivityCaches, and recent samples intact)
     * so long-lived watches never hit a permanent database deadlock.
     */
    private static void pruneToBudget(SQLiteDatabase db, List<String> prunedCacheKeys, boolean keepPending) {
        long rowCount, totalBytes;
        try (var budget = db.rawQuery("SELECT COUNT(*),COALESCE(SUM(length(sealed)),0) FROM observations", null)) {
            budget.moveToFirst();
            rowCount = budget.getLong(0);
            totalBytes = budget.getLong(1);
        }
        if (rowCount <= MAX_ROWS && totalBytes <= MAX_BYTES) return;
        // Prefer rolling quantities, categories and tombstones. Fall back to other rows so a
        // database full of large workouts/ECGs/routes cannot block the next live batch.
        List<String[]> victims = new ArrayList<>();
        try (var cursor = db.rawQuery(
                "SELECT scope,kind,object,variant,length(sealed) FROM observations "
                        + "ORDER BY CASE WHEN kind IN ('QUANTITY','CATEGORY','DELETED') THEN 0 ELSE 1 END,"
                        + " observed_at ASC,variant ASC", null)) {
            long bytesFreed = 0;
            while (cursor.moveToNext()) {
                victims.add(new String[]{cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3)});
                bytesFreed += cursor.getLong(4);
                if (rowCount - victims.size() <= MAX_ROWS && totalBytes - bytesFreed <= MAX_BYTES) break;
            }
        }
        for (String[] victim : victims) {
            String where = "scope=? AND kind=? AND object=? AND variant=?";
            if (keepPending && !"ECG".equals(victim[1]) && !"ACTIVITY_CACHE".equals(victim[1])
                    && !"SOURCE".equals(victim[1]) && !"DEVICE".equals(victim[1])
                    && !"DEFAULTS".equals(victim[1]) && !"PROTECTED_DEFAULTS".equals(victim[1])) {
                db.execSQL("INSERT OR IGNORE INTO export_pending(scope,kind,object,variant,sealed)"
                        + " SELECT scope,kind,object,variant,sealed FROM observations WHERE " + where, victim);
            }
            db.delete("observations", where, victim);
            prunedCacheKeys.add(cacheKey(victim[0], victim[1], victim[2], victim[3]));
        }
        if (keepPending) trimExportPending(db);
    }

    private static void trimExportPending(SQLiteDatabase db) {
        long rows, bytes;
        try (var cursor = db.rawQuery("SELECT COUNT(*),COALESCE(SUM(length(sealed)),0) FROM export_pending", null)) {
            cursor.moveToFirst();
            rows = cursor.getLong(0);
            bytes = cursor.getLong(1);
        }
        if (rows <= MAX_ROWS && bytes <= MAX_BYTES) return;
        long cutoff = 0;
        try (var cursor = db.rawQuery("SELECT seq,length(sealed) FROM export_pending ORDER BY seq", null)) {
            while ((rows > MAX_ROWS || bytes > MAX_BYTES) && cursor.moveToNext()) {
                cutoff = cursor.getLong(0);
                rows--;
                bytes -= cursor.getLong(1);
            }
        }
        db.delete("export_pending", "seq<=?", new String[]{Long.toString(cutoff)});
    }

    private static HealthObservationCipher keys(boolean existingDatabase) throws Exception {
        synchronized (LOCK) {
            return cachedKeys != null ? cachedKeys : keystoreKeys(existingDatabase);
        }
    }

    /** Storage keys plus the wrapped software data key that seals new rows, cached per key path. */
    private HealthObservationCipher keys(boolean existingDatabase, File keyFile) throws Exception {
        return loadOrGetCachedKeys(keyFile, () -> keystoreKeys(existingDatabase), this::hasEnvelopeRows);
    }

    static HealthObservationCipher loadOrGetCachedKeys(
            File keyFile, KeystoreProvider provider, EnvelopeRowProbe probe) throws Exception {
        if (keyFile == null || provider == null)
            throw new IllegalArgumentException("Missing Health key loader inputs");
        synchronized (LOCK) {
            Path normalized = keyFile.toPath().toAbsolutePath().normalize();
            if (cachedKeys != null && normalized.equals(cachedKeysPath)) return cachedKeys;
            var keystore = provider.load();
            if (keystore == null) throw new GeneralSecurityException("Missing Health storage keys");
            byte[] raw = loadOrCreateDataKey(keyFile, keystore, probe);
            HealthObservationCipher next;
            try {
                next = keystore.withRawDataKey(raw);
            } finally { wipe(raw); }
            var previous = cachedKeys;
            cachedKeys = next;
            cachedKeysPath = normalized;
            if (previous != null) previous.destroyDataKey();
            return next;
        }
    }

    /**
     * Loads or creates the wrapped 32-byte software data key.
     *
     * <p>Precondition: callers must serialize access via {@link #LOCK} within the single owning
     * process because POSIX {@code rename(2)} used by {@link DurableFileIo#atomicMove} overwrites
     * existing regular files.
     */
    static byte[] loadOrCreateDataKey(
            File keyFile, HealthObservationCipher keystore, EnvelopeRowProbe envelopeProbe) throws Exception {
        if (keyFile == null || keystore == null)
            throw new IllegalArgumentException("Missing Health data key inputs");
        File parent = keyFile.getParentFile();
        if (parent == null)
            throw new IllegalStateException("Health database directory unavailable");
        Path parentPath = parent.toPath();
        Path keyPath = keyFile.toPath();
        if (Files.exists(parentPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(parentPath, LinkOption.NOFOLLOW_LINKS))
            throw new GeneralSecurityException("Invalid Health database directory");
        if (Files.exists(keyPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(keyPath, LinkOption.NOFOLLOW_LINKS))
                throw new GeneralSecurityException("Invalid Health data key path");
            // A key that exists but will not unwrap is never replaced: rows sealed under it would be lost.
            byte[] wrapped = new byte[HealthObservationCipher.WRAPPED_DATA_KEY_LENGTH];
            try (var channel = FileChannel.open(keyPath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                if (channel.size() != wrapped.length)
                    throw new GeneralSecurityException("Invalid Health data key");
                ByteBuffer buffer = ByteBuffer.wrap(wrapped);
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0)
                        throw new GeneralSecurityException("Invalid Health data key");
                }
                if (channel.read(ByteBuffer.allocate(1)) >= 0)
                    throw new GeneralSecurityException("Invalid Health data key");
                return keystore.unwrapDataKey(wrapped);
            } finally {
                wipe(wrapped);
            }
        }
        if (envelopeProbe != null && envelopeProbe.hasEnvelopeRows())
            throw new GeneralSecurityException("Existing Health data key unavailable; regeneration refused");
        if (!Files.exists(parentPath, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectories(parentPath);
            } catch (IOException failure) {
                throw new IllegalStateException("Health database directory unavailable", failure);
            }
            if (!Files.isDirectory(parentPath, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalStateException("Health database directory unavailable");
        }
        byte[] raw = null, wrapped = null;
        Path pending = null;
        boolean committed = false;
        try {
            raw = HealthObservationCipher.newDataKey();
            wrapped = keystore.wrapDataKey(raw);
            pending = createPrivateTempKeyFile(parentPath, keyFile.getName());
            try (var channel = FileChannel.open(pending, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buf = ByteBuffer.wrap(wrapped);
                while (buf.hasRemaining()) channel.write(buf);
                channel.force(true);
            }
            DurableFileIo.atomicMove(pending, keyPath, false);
            pending = null;
            DurableFileIo.syncDirectory(parentPath);
            committed = true;
            return raw;
        } finally {
            if (!committed) wipe(raw);
            wipe(wrapped);
            if (pending != null) {
                try { Files.deleteIfExists(pending); }
                catch (IOException ignored) { }
            }
        }
    }

    private static Path createPrivateTempKeyFile(Path parentPath, String baseName) throws IOException {
        byte[] suffix = new byte[12];
        try {
            TEMP_NAME_RANDOM.nextBytes(suffix);
            StringBuilder hex = new StringBuilder(24);
            for (byte b : suffix) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return DurableFileIo.createPrivateFile(parentPath.resolve(baseName + ".tmp-" + hex));
        } finally {
            wipe(suffix);
        }
    }

    private boolean hasEnvelopeRows() throws Exception {
        Path dbPath = file.toPath();
        if (!Files.exists(dbPath, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isRegularFile(dbPath, LinkOption.NOFOLLOW_LINKS))
            throw new GeneralSecurityException("Invalid Health observation database path");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            int ver = db.getVersion();
            if (ver == 0) return false;
            if (ver < 1 || ver > SCHEMA_VERSION)
                throw new IllegalStateException("Unsupported Health observation database version");
            if (tableHasEnvelopeRow(db, "observations")) return true;
            return ver == SCHEMA_VERSION && tableHasEnvelopeRow(db, "export_pending");
        }
    }

    static boolean tableHasEnvelopeRow(SQLiteDatabase db, String table) {
        if (!"observations".equals(table) && !"export_pending".equals(table))
            throw new IllegalArgumentException("Unsupported Health observation table");
        try (var cursor = db.rawQuery(
                "SELECT 1 FROM " + table + " WHERE substr(sealed,1,1)=x'02' LIMIT 1", null)) {
            return cursor.moveToFirst();
        }
    }

    private static HealthObservationCipher keystoreKeys(boolean existingDatabase) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        String aes = "apple-watch-bridge.health-observations.aes.v1", hmac = "apple-watch-bridge.health-observations.index.v1";
        var encryption = store.getKey(aes, null);
        var index = store.getKey(hmac, null);
        if (existingDatabase && (!(encryption instanceof SecretKey) || !(index instanceof SecretKey)))
            throw new GeneralSecurityException("Existing Health database key unavailable; regeneration refused");
        if (encryption == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(aes, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
            encryption = generator.generateKey();
        }
        if (index == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(hmac, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(256).setDigests(KeyProperties.DIGEST_SHA256).build());
            index = generator.generateKey();
        }
        if (!(encryption instanceof SecretKey enc) || !(index instanceof SecretKey idx))
            throw new GeneralSecurityException("Invalid Health storage key type");
        return new HealthObservationCipher(enc, idx);
    }

    private static byte[] scope(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity) {
        return ByteBuffer.allocate(84).putInt(identity.version()).put(uuid(pair)).put(uuid(local)).put(uuid(peer))
                .put(uuid(identity.persistent())).put(uuid(identity.health())).array();
    }

    private static void validateScope(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity) {
        if (pair == null || local == null || peer == null || identity == null || !HealthSyncStateStore.isSupportedProtocolVersion(identity.version())
                || identity.persistent() == null || identity.health() == null || local.equals(peer))
            throw new IllegalArgumentException("Unsupported Health observation scope");
    }

    private static byte[] uuid(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
