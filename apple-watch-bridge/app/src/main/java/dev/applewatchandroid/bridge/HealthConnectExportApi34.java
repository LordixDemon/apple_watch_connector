package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.InsertRecordsResponse;
import android.health.connect.datatypes.Record;
import android.os.Build;
import android.os.Bundle;
import android.os.OutcomeReceiver;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * API 34+ Health Connect export engine. Only class-loaded behind {@code Build.VERSION.SDK_INT >= 34}
 * via {@link HealthConnectExport} so Android 13 (API 33) never verifies {@code android.health.connect.*}.
 */
@TargetApi(34)
final class HealthConnectExportApi34 {
    private static final String PREFIX = HealthConnectExport.PREFIX;
    private static final String ROUTE = HealthConnectExport.ROUTE;
    private static final int BATCH_SIZE = 64;
    private static final long QUIET_SECONDS = 4;
    private static final long ROUTE_MATCH_PADDING_MS = 60_000L;
    private static final byte[] DOMAIN = "health-connect-receipt-v1".getBytes(StandardCharsets.US_ASCII);

    private record Item(String id, String kind, HealthExportReceipt receipt, Record record,
                        boolean hasRoute, List<UUID> sleepSources) { }
    private record Saved(HealthExportReceipt receipt, boolean hasRoute) { }
    private record Run(Context context, HealthConnectExport.Scope scope, HealthObservationDatabase database,
                       long watermark, List<Item> items, Set<String> permissions) { }
    private interface RecordBuilder { Record build(String id, long version); }

    private static final ScheduledThreadPoolExecutor IO = new ScheduledThreadPoolExecutor(1,
            task -> new Thread(task, "health-connect-export"));
    static { IO.setRemoveOnCancelPolicy(true); }
    private static ScheduledFuture<?> scheduled;
    private static ScheduledFuture<?> deadline;
    private static long attempt;
    private static boolean dirty;
    private static boolean running;
    private static volatile String status = "READY";

    private HealthConnectExportApi34() { }

    static boolean available(Context context) {
        return context.getSystemService(HealthConnectManager.class) != null;
    }

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("health_connect", Context.MODE_PRIVATE);
    }

    static boolean setEnabled(Context context, boolean enabled) {
        if (!available(context) || !settings(context).edit().putBoolean("enabled", enabled).commit()) return false;
        permissionsChanged(context);
        return true;
    }

    static void permissionsChanged(Context context) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            if (canExport(app)) {
                request(app, 0);
            } else {
                if (scheduled != null) scheduled.cancel(false);
                scheduled = null;
                status = "READY";
            }
        });
        CompanionSessionState.healthExportChanged();
    }

    private static int effectiveSdkInt() {
        return Math.max(34, Build.VERSION.SDK_INT);
    }

    static boolean canExport(Context context) {
        return canExport(context, effectiveSdkInt());
    }

    static boolean canExport(Context context, int sdkInt) {
        if (!settings(context).getBoolean("enabled", false)) return false;
        for (String permission : HealthConnectExport.permissionsForSdk(sdkInt)) {
            if (!HealthConnectExport.ROUTE.equals(permission)
                    && HealthConnectExport.granted(context, permission)) {
                return true;
            }
        }
        return false;
    }

    static void appendState(Context context, Bundle state) {
        appendState(context, state, effectiveSdkInt());
    }

    static void appendState(Context context, Bundle state, int sdkInt) {
        if (!available(context)) return;
        state.putBoolean("healthConnectAvailable", true);
        boolean enabled = settings(context).getBoolean("enabled", false);
        state.putBoolean("healthConnectEnabled", enabled);
        String[] expected = HealthConnectExport.permissionsForSdk(sdkInt);
        int grantedCount = 0;
        for (String permission : expected) {
            if (HealthConnectExport.granted(context, permission)) {
                grantedCount++;
            }
        }
        int totalCount = expected.length;
        boolean needsPermissions = grantedCount < totalCount;
        state.putBoolean("healthConnectNeedsPermissions", needsPermissions);
        state.putInt("healthConnectGrantedCount", grantedCount);
        state.putInt("healthConnectTotalCount", totalCount);
        state.putString("healthConnectStatus", !enabled ? "OFF" : !canExport(context, sdkInt) ? "PERMISSION_REQUIRED" : status);
    }

    static void recordsChanged(Context context, HealthConnectExport.Scope scope) {
        rememberScope(context, scope, true);
    }

    static void reconnect(Context context, HealthConnectExport.Scope scope) {
        rememberScope(context, scope, false);
    }

    private static void rememberScope(Context context, HealthConnectExport.Scope scope, boolean observed) {
        int version = scope.identity().version();
        if (!HealthSyncStateStore.isSupportedProtocolVersion(version)
                || HealthSyncStateStore.protocolVersionForBuild(scope.build()) != version) return;
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            String stored = scope.encode();
            var prefs = settings(app);
            String previous = prefs.getString("scope", "");
            if (!stored.equals(previous) && (observed || !previous.startsWith(scope.pair() + "/"))) {
                prefs.edit().putString("scope", stored).apply();
            }
            if (canExport(app)) request(app, QUIET_SECONDS);
        });
    }

    static void syncCompleted(Context context) {
        if (!canExport(context)) return;
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            if (dirty || "RETRY_NEEDED".equals(status) && !running)
                request(app, QUIET_SECONDS);
        });
    }

    private static void request(Context context, long delaySeconds) {
        dirty = true;
        if (scheduled != null) scheduled.cancel(false);
        scheduled = IO.schedule(() -> {
            scheduled = null;
            if (!running && dirty && canExport(context)) start(context);
        }, delaySeconds, TimeUnit.SECONDS);
    }

    private static void start(Context context) {
        dirty = false;
        String encoded = settings(context).getString("scope", "");
        if (encoded.isEmpty()) return;
        running = true;
        try {
            HealthConnectExport.Scope scope = HealthConnectExport.Scope.decode(encoded);
            if (!currentPair(context, scope)) {
                finish(context, "READY");
                return;
            }
            status = "SYNCING";
            CompanionSessionState.healthExportChanged();
            var database = new HealthObservationDatabase(context);
            if (!database.hasObservations()) {
                finish(context, "READY");
                return;
            }
            Set<String> permissions = permissions(context);
            var quantities = new HealthSampleProjection(scope.build(), System.currentTimeMillis());
            var sessions = new HealthSessionProjection(scope.build(), System.currentTimeMillis());
            var quantityDigests = new HashMap<UUID, String>();
            var routes = new HashMap<UUID, NativeHealthLocationSeriesCodec.LocationSeries>();
            var ambiguousRoutes = new HashSet<UUID>();
            long watermark = database.visitForExport(scope.pair(), scope.local(), scope.peer(), scope.identity(), (row, variant) -> {
                quantities.add(row);
                sessions.add(row);
                if ("QUANTITY".equals(row.kind())) quantityDigests.put(row.header().uuid(), variant);
                if ("DELETED".equals(row.kind())) ambiguousRoutes.add(row.header().uuid());
                if ("ROUTE".equals(row.kind()) && row.definition(scope.build()) != null) {
                    collectRoute(row.locationSeries(), routes, ambiguousRoutes);
                }
            });
            routes.keySet().removeAll(ambiguousRoutes);
            var items = new ArrayList<Item>();
            var cipher = HealthObservationDatabase.exportCipher();
            try (var db = receiptDatabase(context)) {
                for (var sample : quantities.samples()) {
                    if (!permissions.contains(quantityPermission(sample.kind()))) continue;
                    add(db, scope, items, sample.id(), sample.kind().name(),
                            quantityDigests.get(sample.id()), false, List.of(),
                            (id, version) -> HealthConnectRecords.quantity(id, version, sample));
                }
                if (permissions.contains(HealthConnectExport.WRITE_BLOOD_PRESSURE)) {
                    for (var bp : quantities.bloodPressures()) {
                        var fingerprint = new StringBuilder()
                                .append(bp.end()).append('/')
                                .append(bp.systolic()).append('/')
                                .append(bp.diastolic());
                        add(db, scope, items, bp.id(), "BLOOD_PRESSURE",
                                digest(cipher, "BLOOD_PRESSURE", fingerprint), false, List.of(),
                                (id, version) -> HealthConnectRecords.bloodPressure(id, version, bp));
                    }
                }
                if (permissions.contains(HealthConnectExport.WRITE_MENSTRUATION)) {
                    for (var flow : sessions.menstruationFlows()) {
                        var fingerprint = new StringBuilder()
                                .append(flow.time()).append('/')
                                .append(flow.flow());
                        add(db, scope, items, flow.id(), "MENSTRUATION_FLOW",
                                digest(cipher, "MENSTRUATION_FLOW", fingerprint), false, List.of(),
                                (id, version) -> HealthConnectRecords.menstruationFlow(id, version, flow));
                    }
                }
                if (permissions.contains(PREFIX + "SLEEP")) {
                    for (var sleep : sessions.sleep()) {
                        UUID clientSample = sleepOwner(db, scope, sleep);
                        if (clientSample == null) continue;
                        var fingerprint = new StringBuilder().append(sleep.start()).append('/').append(sleep.end());
                        for (var stage : sleep.stages())
                            fingerprint.append('/').append(stage.start()).append('/').append(stage.end()).append('/').append(stage.value());
                        add(db, scope, items, clientSample, "SLEEP", digest(cipher, "SLEEP", fingerprint), false,
                                sleep.sourceIds(), (id, version) -> HealthConnectRecords.sleep(id, version, sleep));
                    }
                }
                if (permissions.contains(PREFIX + "EXERCISE")) {
                    var workouts = sessions.workouts();
                    var matchedRoutes = permissions.contains(ROUTE) ? matchRoutes(routes.values(), workouts)
                            : Map.<UUID, List<NativeHealthLocationSeriesCodec.RoutePoint>>of();
                    for (var workout : workouts) {
                        var points = matchedRoutes.getOrDefault(workout.id(), List.of());
                        var fingerprint = new StringBuilder().append(workout.start()).append('/').append(workout.end())
                                .append('/').append(workout.activity());
                        if (Boolean.TRUE.equals(workout.indoor())) fingerprint.append("/indoor");
                        if (workout.swimmingLocationType() != null) {
                            fingerprint.append("/swim=").append(workout.swimmingLocationType());
                        }
                        for (var point : points) {
                            fingerprint.append('/').append(point.timestampMs()).append('/').append(point.latitude())
                                    .append('/').append(point.longitude()).append('/').append(point.altitudeMeters());
                        }
                        add(db, scope, items, workout.id(), "WORKOUT", digest(cipher, "WORKOUT", fingerprint),
                                !points.isEmpty(),
                                List.of(), (id, version) -> HealthConnectRecords.workout(id, version, workout, points));
                    }
                }
                if (Build.VERSION.SDK_INT >= 36 && permissions.contains(HealthConnectExport.WRITE_MINDFULNESS)) {
                    for (var session : sessions.mindfulness()) {
                        var fingerprint = new StringBuilder()
                                .append(session.start()).append('/').append(session.end());
                        add(db, scope, items, session.id(), "MINDFULNESS",
                                digest(cipher, "MINDFULNESS", fingerprint), false, List.of(),
                                (id, version) -> HealthConnectRecordsApi36.mindfulness(id, version, session));
                    }
                }
            }
            send(new Run(context, scope, database, watermark, items, permissions), 0, BATCH_SIZE);
        } catch (Exception unavailable) {
            finish(context, "RETRY_NEEDED");
        }
    }

    private static Set<String> permissions(Context context) {
        var granted = new HashSet<String>();
        for (String permission : HealthConnectExport.permissionsForSdk(effectiveSdkInt())) {
            if (HealthConnectExport.granted(context, permission)) granted.add(permission);
        }
        return granted;
    }

    static Set<String> clearablePendingKinds(Set<String> granted) {
        return clearablePendingKinds(granted, effectiveSdkInt());
    }

    static Set<String> clearablePendingKinds(Set<String> granted, int sdkInt) {
        var kinds = new HashSet<String>();
        boolean allQuantities = granted.contains(HealthConnectExport.WRITE_BLOOD_PRESSURE);
        if (allQuantities) {
            for (HealthSampleProjection.Kind kind : HealthSampleProjection.Kind.values()) {
                if (!granted.contains(quantityPermission(kind))) {
                    allQuantities = false;
                    break;
                }
            }
        }
        if (allQuantities) kinds.add("QUANTITY");
        boolean allCategories = granted.contains(PREFIX + "SLEEP")
                && granted.contains(HealthConnectExport.WRITE_MENSTRUATION)
                && (sdkInt < 36 || granted.contains(HealthConnectExport.WRITE_MINDFULNESS));
        if (allCategories) kinds.add("CATEGORY");
        if (granted.contains(PREFIX + "EXERCISE") && granted.contains(ROUTE)) {
            kinds.add("WORKOUT");
            kinds.add("ROUTE");
        }
        String[] expected = HealthConnectExport.permissionsForSdk(sdkInt);
        boolean allPermissions = expected.length > 0;
        for (String permission : expected) {
            if (!granted.contains(permission)) {
                allPermissions = false;
                break;
            }
        }
        if (allPermissions) {
            kinds.add("DELETED");
        }
        return kinds;
    }

    private static boolean currentPair(Context context, HealthConnectExport.Scope scope) throws Exception {
        var record = new BridgeIdentityStore(context, ignored -> { }).readRecord();
        try { return scope.pair().toString().equals(OperationalSessionPolicy.pairingId(record)); }
        finally { record.destroy(); }
    }

    static String quantityPermission(HealthSampleProjection.Kind kind) {
        return switch (kind) {
            case HEART_RATE -> PREFIX + "HEART_RATE";
            case RESTING_HEART_RATE -> PREFIX + "RESTING_HEART_RATE";
            case STEPS -> PREFIX + "STEPS";
            case WALKING_DISTANCE -> PREFIX + "DISTANCE";
            case ACTIVE_ENERGY -> PREFIX + "ACTIVE_CALORIES_BURNED";
            case OXYGEN_SATURATION -> PREFIX + "OXYGEN_SATURATION";
            case RESPIRATORY_RATE -> PREFIX + "RESPIRATORY_RATE";
            case VO2_MAX -> PREFIX + "VO2_MAX";
            case FLOORS_CLIMBED -> PREFIX + "FLOORS_CLIMBED";
            case BODY_TEMPERATURE -> PREFIX + "BODY_TEMPERATURE";
            case BASAL_BODY_TEMPERATURE -> PREFIX + "BASAL_BODY_TEMPERATURE";
            case BODY_MASS -> PREFIX + "WEIGHT";
            case HEIGHT -> PREFIX + "HEIGHT";
            case BODY_FAT -> PREFIX + "BODY_FAT";
            case LEAN_BODY_MASS -> PREFIX + "LEAN_BODY_MASS";
            case HYDRATION -> PREFIX + "HYDRATION";
            case WHEELCHAIR_PUSHES -> PREFIX + "WHEELCHAIR_PUSHES";
            case POWER -> PREFIX + "POWER";
            case SPEED -> PREFIX + "SPEED";
            case CYCLING_CADENCE -> PREFIX + "EXERCISE";
            case BLOOD_GLUCOSE -> PREFIX + "BLOOD_GLUCOSE";
        };
    }

    static void collectRoute(NativeHealthLocationSeriesCodec.LocationSeries route,
                             Map<UUID, NativeHealthLocationSeriesCodec.LocationSeries> routes,
                             Set<UUID> ambiguousRoutes) {
        if (route == null || (!route.isFinal() && !route.frozen())) return;
        UUID routeId = route.sample().uuid();
        var previous = routes.put(routeId, route);
        if (previous != null) ambiguousRoutes.add(routeId);
    }

    static Map<UUID, List<NativeHealthLocationSeriesCodec.RoutePoint>> matchRoutes(
            java.util.Collection<NativeHealthLocationSeriesCodec.LocationSeries> routes,
            List<HealthSessionProjection.Workout> workouts) {
        var matched = new HashMap<UUID, List<NativeHealthLocationSeriesCodec.RoutePoint>>();
        var ambiguous = new HashSet<UUID>();
        for (var route : routes) {
            if (route == null || (!route.isFinal() && !route.frozen()) || route.points().size() < 2) continue;
            var points = new ArrayList<>(route.points());
            points.sort(Comparator.comparingLong(NativeHealthLocationSeriesCodec.RoutePoint::timestampMs));
            long start = points.get(0).timestampMs(), end = points.get(points.size() - 1).timestampMs();
            if (start >= end) continue;
            HealthSessionProjection.Workout owner = null;
            for (var workout : workouts) {
                long paddedStart = workout.start() - ROUTE_MATCH_PADDING_MS;
                long paddedEnd = workout.end() + ROUTE_MATCH_PADDING_MS;
                if (end < paddedStart || start > paddedEnd) continue;
                if (owner != null) { owner = null; break; }
                owner = workout;
            }
            if (owner == null) continue;
            var inWindow = new ArrayList<NativeHealthLocationSeriesCodec.RoutePoint>(points.size());
            for (var point : points) {
                long ts = point.timestampMs();
                if (ts >= owner.start() && ts <= owner.end()) {
                    inWindow.add(point);
                }
            }
            if (inWindow.size() < 2) continue;
            if (inWindow.get(0).timestampMs() >= inWindow.get(inWindow.size() - 1).timestampMs()) continue;
            if (matched.putIfAbsent(owner.id(), List.copyOf(inWindow)) != null) ambiguous.add(owner.id());
        }
        matched.keySet().removeAll(ambiguous);
        return matched;
    }

    private static UUID sleepOwner(SQLiteDatabase db, HealthConnectExport.Scope scope, HealthSessionProjection.Sleep sleep) {
        String pair = scope.pair().toString();
        UUID owner = null;
        for (UUID source : sleep.sourceIds()) {
            try (var row = db.rawQuery("SELECT session FROM sleep_sources WHERE pair=? AND source=?",
                    new String[]{pair, source.toString()})) {
                if (!row.moveToFirst()) continue;
                UUID candidate = UUID.fromString(row.getString(0));
                if (owner != null && !owner.equals(candidate)) return null;
                owner = candidate;
            }
        }
        if (owner == null) return sleep.id();
        // A partial view left by local pruning must not replace a complete exported sleep session.
        var previousSources = new HashSet<UUID>();
        try (var rows = db.rawQuery("SELECT source FROM sleep_sources WHERE pair=? AND session=?",
                new String[]{pair, owner.toString()})) {
            while (rows.moveToNext()) previousSources.add(UUID.fromString(rows.getString(0)));
        }
        return HealthSessionProjection.exportIdentity(sleep, owner, previousSources);
    }

    private static String digest(HealthObservationCipher cipher, String kind, StringBuilder fingerprint)
            throws Exception {
        byte[] bytes = (kind + "/" + fingerprint).getBytes(StandardCharsets.US_ASCII);
        try { return cipher.token(DOMAIN, bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static void add(SQLiteDatabase db, HealthConnectExport.Scope scope, List<Item> items, UUID sample, String kind,
                            String digest, boolean hasRoute, List<UUID> sources, RecordBuilder builder) {
        String id = HealthExportReceipt.clientId(scope.pair(), sample);
        Saved previous = find(db, id, kind);
        // Only suppress a routeless replacement if the route-bearing export was actually committed.
        if (previous != null && previous.receipt.committed() && previous.hasRoute && !hasRoute) return;
        var receipt = HealthExportReceipt.reserve(previous == null ? null : previous.receipt, digest, System.currentTimeMillis());
        if (receipt.committed()) return;
        try {
            items.add(new Item(id, kind, receipt, builder.build(id, receipt.version()), hasRoute, sources));
        } catch (IllegalArgumentException invalidMeasurement) {
            // The platform can impose narrower ranges than HealthKit.
        }
    }

    private static void send(Run run, int offset, int batchSize) {
        try {
            if (!canExport(run.context) || !currentPair(run.context, run.scope)) {
                finish(run.context, "READY");
                return;
            }
            if (offset == run.items.size()) {
                if (run.permissions.equals(permissions(run.context))) {
                    Set<String> clearable = clearablePendingKinds(run.permissions);
                    if (!clearable.isEmpty()) {
                        run.database.clearExportPending(run.scope.pair(), run.scope.local(), run.scope.peer(),
                                run.scope.identity(), run.watermark, clearable);
                    }
                }
                finish(run.context, "UP_TO_DATE");
                return;
            }
            int end = Math.min(offset + batchSize, run.items.size());
            var batch = run.items.subList(offset, end);
            save(run.context, run.scope, batch, false);
            var manager = run.context.getSystemService(HealthConnectManager.class);
            if (manager == null) { finish(run.context, "RETRY_NEEDED"); return; }
            long sending = ++attempt;
            deadline = IO.schedule(() -> finish(run.context, "RETRY_NEEDED"), 45, TimeUnit.SECONDS);
            var records = new ArrayList<Record>(batch.size());
            for (Item item : batch) records.add(item.record);
            manager.insertRecords(records, IO,
                    new OutcomeReceiver<InsertRecordsResponse, HealthConnectException>() {
                        @Override public void onResult(InsertRecordsResponse result) {
                            if (!receive(sending)) return;
                            try {
                                save(run.context, run.scope, batch, true);
                                send(run, end, BATCH_SIZE);
                            } catch (Exception unavailable) { finish(run.context, "RETRY_NEEDED"); }
                        }

                        @Override public void onError(HealthConnectException failure) {
                            if (!receive(sending)) return;
                            if (failure.getErrorCode() == HealthConnectException.ERROR_INVALID_ARGUMENT && batch.size() > 1)
                                send(run, offset, Math.max(1, batch.size() / 2));
                            else if (failure.getErrorCode() == HealthConnectException.ERROR_INVALID_ARGUMENT)
                                send(run, end, BATCH_SIZE);
                            else finish(run.context, "RETRY_NEEDED");
                        }
                    });
        } catch (Exception unavailable) {
            finish(run.context, "RETRY_NEEDED");
        }
    }

    private static boolean receive(long sending) {
        if (sending != attempt || deadline == null) return false;
        deadline.cancel(false);
        deadline = null;
        return true;
    }

    private static SQLiteDatabase receiptDatabase(Context context) {
        // The fork ledger stays available to the fork. The version floor supersedes its counters.
        var db = context.openOrCreateDatabase("health-connect-receipts.db", Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE IF NOT EXISTS receipts(id TEXT NOT NULL,kind TEXT NOT NULL,digest TEXT NOT NULL,"
                + "version INTEGER NOT NULL,committed INTEGER NOT NULL,route INTEGER NOT NULL,PRIMARY KEY(id,kind)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE IF NOT EXISTS sleep_sources(pair TEXT NOT NULL,source TEXT NOT NULL,"
                + "session TEXT NOT NULL,PRIMARY KEY(pair,source)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX IF NOT EXISTS sleep_sources_session ON sleep_sources(pair,session)");
        return db;
    }

    private static Saved find(SQLiteDatabase db, String id, String kind) {
        try (var row = db.rawQuery("SELECT digest,version,committed,route FROM receipts WHERE id=? AND kind=?",
                new String[]{id, kind})) {
            if (!row.moveToFirst()) return null;
            return new Saved(new HealthExportReceipt(row.getString(0), row.getLong(1), row.getInt(2) != 0),
                    row.getInt(3) != 0);
        }
    }

    private static void save(Context context, HealthConnectExport.Scope scope, List<Item> batch, boolean committed) {
        try (var db = receiptDatabase(context)) {
            db.beginTransaction();
            try {
                for (Item item : batch) {
                    var row = new ContentValues();
                    row.put("id", item.id);
                    row.put("kind", item.kind);
                    row.put("digest", item.receipt.digest());
                    row.put("version", item.receipt.version());
                    row.put("committed", committed);
                    row.put("route", item.hasRoute);
                    if (db.insertWithOnConflict("receipts", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0)
                        throw new IllegalStateException("Health export receipt write failed");
                    if (!item.sleepSources.isEmpty()) {
                        String pair = scope.pair().toString();
                        String session = item.id.substring(item.id.lastIndexOf('/') + 1);
                        for (UUID source : item.sleepSources) {
                            db.execSQL("INSERT OR IGNORE INTO sleep_sources(pair,source,session) VALUES(?,?,?)",
                                    new String[]{pair, source.toString(), session});
                        }
                    }
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }

    private static void finish(Context context, String result) {
        if (deadline != null) deadline.cancel(false);
        deadline = null;
        running = false;
        status = result;
        CompanionSessionState.healthExportChanged();
        if (canExport(context) && dirty && scheduled == null) request(context, QUIET_SECONDS);
    }
}
