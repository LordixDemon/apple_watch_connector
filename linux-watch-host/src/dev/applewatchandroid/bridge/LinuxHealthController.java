package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Desktop HealthDaemon & NanoSystemSettings read-only telemetry controller.
 *
 * <ul>
 *   <li>Drives Restore -> incremental Changes pulls (on connect, every 5 minutes, and on-demand
 *       via {@code PULL_HEALTH}) with durable per-entity NanoSync anchors and bounded multi-batch
 *       continuation.</li>
 *   <li>Queries {@code REQUEST_DEVICE_ABOUT} for watch battery percentage and charging state.</li>
 *   <li>Decodes Quantity, Category, Workout (field 5), ActivityCache (field 7), GPS LocationSeries
 *       (field 10), 512 Hz ECG (field 22), and Deleted tombstone samples into the shared
 *       {@link HealthSampleDeduplicator} + {@link HealthDashboardProjector}.</li>
 *   <li>Persists a bounded 90-day, pair-scoped, SHA-256-verified sample cache
 *       ({@code health/sample-cache.bin}) so reconnects and restarts retain cached Health data
 *       instead of wiping {@code health/health-latest.json}.</li>
 *   <li>Publishes an atomic, owner-private JSON snapshot to {@code health/health-latest.json}.</li>
 * </ul>
 */
final class LinuxHealthController implements AutoCloseable {
    private static final double APPLE_EPOCH_OFFSET_SEC = 978_307_200.0;
    private static final long PERIODIC_PULL_MINUTES = 5L;
    private static final long MIN_PULL_GAP_MS = 10_000L;
    private static final long CACHE_SAVE_DEBOUNCE_MS = 2_000L;
    private static final int MAX_CONTINUATION_HOPS = 8;
    private static final long CONTINUATION_DELAY_MS = 500L;
    private static final long DEFAULT_RESTORE_TIMEOUT_MS = 60_000L;
    private static final long LIVE_HR_POLL_INTERVAL_MS = 3_000L;
    private static final long LIVE_HR_MAX_DURATION_MS = 180_000L;
    private static final long MAX_FUTURE_HR_SKEW_MS = 300_000L;
    private static final long WORKOUT_WAKEUP_DEADLINE_MS = 60_000L;
    private static final long DEFAULT_WORKOUT_WAKEUP_GAP_MS = 5_000L;
    private static final long HISTORY_WINDOW_MS = 60_000L;
    private static final long HISTORY_CONTINUATION_DELAY_MS = 600L;
    private static final int MAX_INFLIGHT_HISTORY_MESSAGES = 16;

    private final Path healthDir;
    private final Path snapshotFile;
    private final Path cacheFile;
    private final DesktopSecretStore secrets;
    private final LinuxIdentityStore identityStore;
    private final BlockingQueue<ProtocolHost.OutboundAppMessage> outbound;
    private final AtomicBoolean stop;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "linux-health");
        t.setDaemon(true);
        return t;
    });

    private final HealthPeerIdentityStore peerStore;
    private final HealthSyncStateStore syncStore;
    private final HealthSyncAnchorStore anchorStore;
    private final HealthHistoryBackfill historyBackfill;

    private String pairId;
    private UUID currentEpoch;
    private UUID peerEpoch;
    private HealthRegistryObservationCodec.Observation registryObservation;
    private ScheduledFuture<?> periodicTask;
    private ScheduledFuture<?> continuationTask;
    private ScheduledFuture<?> restoreDeadlineTask;
    private ScheduledFuture<?> historyPullTask;
    private ScheduledFuture<?> historyContinuationTask;
    private ScheduledFuture<?> liveHeartRateTask;
    private volatile long restoreTimeoutMs = DEFAULT_RESTORE_TIMEOUT_MS;
    private volatile long liveHrPollIntervalMs = LIVE_HR_POLL_INTERVAL_MS;
    private volatile long liveHrMaxDurationMs = LIVE_HR_MAX_DURATION_MS;
    private volatile long historyContinuationDelayMs = HISTORY_CONTINUATION_DELAY_MS;
    private volatile long workoutWakeupGapMs = DEFAULT_WORKOUT_WAKEUP_GAP_MS;
    private int continuationHopsRemaining;
    private long lastPullAtMs;
    private String product;
    private String build;
    private String restorePhase = "NONE";
    private String changesPhase = "NONE";
    private String lastEvent = "INIT";
    private String historyStatus = "IDLE";
    private int historyHopsRemaining;
    private long historyWindowEndElapsedMs;
    private UUID historyEpoch;
    private final Set<UUID> inFlightHistoryMessages = new LinkedHashSet<>();
    private boolean liveHeartRateActive;
    private long liveHeartRateExpiresAtElapsedMs;
    private long lastLivePullElapsedMs;
    private Double liveHeartRateBpm;
    private Long liveHeartRateTimestampMs;
    private Long liveHeartRateReceivedAtMs;
    private boolean liveHeartRateSpeculative;
    private String watchWorkoutTriggerStatus = "IDLE";
    private UUID lastWorkoutRequestId;
    private long lastWorkoutWakeupElapsedMs = Long.MIN_VALUE;
    private long healthSyncCompletedAtMs;
    private int inboundFrames;
    private int decodedObjects;
    private int quantitySamples;
    private int categorySamples;
    private int workoutSamples;
    private int activityCacheSamples;
    private int ecgSamplesCount;
    private int routeSamplesCount;
    private int deletedSamples;
    private int unknownFields;

    private Integer batteryPercentage;
    private Boolean batteryCharging;
    private long batteryUpdatedAtMs;

    private final HealthSampleDeduplicator sampleDeduplicator = new HealthSampleDeduplicator();
    private final Map<UUID, Long> tombstoneTypeMap = new LinkedHashMap<>();
    private boolean cacheDirty;
    private long lastCacheSaveMs;

    private record HealthContext(UUID pair, UUID local, UUID peer, UUID nrUuid, String peerBuild) {}
    private record HeartRateReading(double bpm, long sampleTimestampMs) {}
    private record ExtractedHeartRate(HeartRateReading reading, boolean speculative) {}

    LinuxHealthController(
            Path stateDir,
            DesktopSecretStore secrets,
            LinuxIdentityStore identityStore,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            AtomicBoolean stop) {
        this.healthDir = stateDir.resolve("health");
        this.snapshotFile = healthDir.resolve("health-latest.json");
        this.cacheFile = healthDir.resolve("sample-cache.bin");
        this.secrets = secrets;
        this.identityStore = identityStore;
        this.outbound = outbound;
        this.stop = stop;
        this.peerStore = new HealthPeerIdentityStore(healthDir.resolve("peer-identity"));
        this.syncStore = new HealthSyncStateStore(healthDir.resolve("sync-state"));
        this.anchorStore = new HealthSyncAnchorStore(healthDir.resolve("sync-anchors"));
        this.historyBackfill = new HealthHistoryBackfill(healthDir.resolve("history-cursor"));
        ProtocolHost.setHealthCommandHandler(commandHandler());

        boolean restored = hydrateFromCacheAtStartup();
        if (restored || !Files.exists(snapshotFile, LinkOption.NOFOLLOW_LINKS)) {
            writeSnapshotQuietly();
        }
    }

    ProtocolHost.HealthCommandHandler commandHandler() {
        return new ProtocolHost.HealthCommandHandler() {
            @Override public void pullHealth() { triggerPull(); }
            @Override public void backfillHealthHistory() { triggerHistoryBackfill(); }
            @Override public void startLiveHeartRate() { LinuxHealthController.this.startLiveHeartRate(); }
            @Override public void stopLiveHeartRate() { LinuxHealthController.this.stopLiveHeartRate(); }
            @Override public void triggerHeartRateMeasurement() { LinuxHealthController.this.triggerHeartRateMeasurement(); }
        };
    }

    private boolean hydrateFromCacheAtStartup() {
        HealthContext ctx;
        try {
            ctx = readContext();
            this.pairId = ctx.pair().toString();
            this.build = ctx.peerBuild();
            if (historyBackfill.active(ctx.pair, ctx.local, ctx.peer)) {
                this.historyStatus = "PENDING";
            }
        } catch (Exception ignored) {
            return false;
        }
        HealthDesktopSampleCache.State cached = HealthDesktopSampleCache.load(cacheFile, pairId);
        if (cached == null) {
            // Pair exists but no valid cache for this pair — do not keep an older pair's snapshot.
            return false;
        }
        this.product = cached.product();
        if (cached.build() != null && !cached.build().isBlank()) {
            this.build = cached.build();
        }
        if (cached.restorePhase() != null) this.restorePhase = cached.restorePhase();
        if (cached.changesPhase() != null) this.changesPhase = cached.changesPhase();
        this.batteryPercentage = cached.batteryPercentage();
        this.batteryCharging = cached.batteryCharging();
        this.batteryUpdatedAtMs = cached.batteryUpdatedAtMs();
        this.inboundFrames = cached.inboundFrames();
        this.decodedObjects = cached.decodedObjects();
        this.quantitySamples = cached.quantitySamples();
        this.categorySamples = cached.categorySamples();
        this.workoutSamples = cached.workoutSamples();
        this.activityCacheSamples = cached.activityCacheSamples();
        this.ecgSamplesCount = cached.ecgSamplesCount();
        this.routeSamplesCount = cached.routeSamplesCount();
        this.deletedSamples = cached.deletedSamples();
        this.unknownFields = cached.unknownFields();

        for (HealthSampleDeduplicator.QuantityObservation q : cached.quantities()) {
            sampleDeduplicator.addQuantity(
                    q.uuid(), q.dataType(), q.startReferenceSeconds(), q.endReferenceSeconds(),
                    q.canonicalValue(), q.originalValue(), q.originalUnit());
        }
        for (HealthSampleDeduplicator.CategoryObservation c : cached.categories()) {
            sampleDeduplicator.addCategory(
                    c.uuid(), c.dataType(), c.startReferenceSeconds(), c.endReferenceSeconds(),
                    c.categoryValue());
        }
        for (HealthSampleDeduplicator.WorkoutObservation w : cached.workouts()) {
            sampleDeduplicator.addWorkout(
                    w.uuid(), w.dataType(), w.startReferenceSeconds(), w.endReferenceSeconds(),
                    w.activityType(), w.activityLabel(), w.durationSeconds(),
                    w.totalEnergyBurnedKcal(), w.totalDistanceMeters(), w.totalBasalEnergyBurnedKcal(),
                    w.totalSwimmingStrokeCount(), w.totalFlightsClimbed());
        }
        for (HealthSampleDeduplicator.ActivityCacheObservation ac : cached.activityCaches()) {
            sampleDeduplicator.addActivityCache(
                    ac.uuid(), ac.dataType(), ac.startReferenceSeconds(), ac.endReferenceSeconds(),
                    ac.dateIso(), ac.energyBurnedKcal(), ac.energyBurnedGoalKcal(),
                    ac.briskMinutes(), ac.briskMinutesGoal(), ac.activeHours(), ac.activeHoursGoal(),
                    ac.moveMinutes(), ac.moveMinutesGoal(), ac.stepCount(),
                    ac.walkingAndRunningDistanceMeters(), ac.flightsClimbed(), ac.paused());
        }
        for (HealthSampleDeduplicator.EcgObservation e : cached.ecgSamples()) {
            sampleDeduplicator.addEcg(
                    e.uuid(), e.dataType(), e.startReferenceSeconds(), e.endReferenceSeconds(),
                    e.classificationCode(), e.classificationLabel(), e.averageHeartRateBpm(),
                    e.symptomsStatus(), e.samplingFrequencyHz(), e.totalVoltageSamples(),
                    e.waveformPreviewUv());
        }
        for (HealthSampleDeduplicator.RouteObservation r : cached.routes()) {
            sampleDeduplicator.addRoute(
                    r.uuid(), r.dataType(), r.startReferenceSeconds(), r.endReferenceSeconds(),
                    r.totalPoints(), r.elevationGainMeters(), r.minAltitudeMeters(),
                    r.maxAltitudeMeters(), r.points());
        }
        for (HealthDesktopSampleCache.TombstoneEntry t : cached.tombstones()) {
            sampleDeduplicator.addDeleted(t.uuid(), t.dataType());
            tombstoneTypeMap.put(t.uuid(), t.dataType());
        }
        this.lastEvent = "CACHE_RESTORED";
        ProtocolHost.log("LINUX HEALTH restored cached observations; values/UUIDs logged=false.");
        return true;
    }

    private void submitQuietly(Runnable task) {
        if (executor.isShutdown()) return;
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ignored) {
            // Shutdown race; ignore cleanly.
        }
    }

    private ScheduledFuture<?> scheduleQuietly(Runnable task, long delay, TimeUnit unit) {
        if (stop.get() || executor.isShutdown()) return null;
        try {
            return executor.schedule(task, delay, unit);
        } catch (RejectedExecutionException ignored) {
            return null;
        }
    }

    private ScheduledFuture<?> scheduleWithFixedDelayQuietly(
            Runnable task, long initialDelay, long delay, TimeUnit unit) {
        if (stop.get() || executor.isShutdown()) return null;
        try {
            return executor.scheduleWithFixedDelay(task, initialDelay, delay, unit);
        } catch (RejectedExecutionException ignored) {
            return null;
        }
    }

    void triggerPull() {
        submitQuietly(() -> pullNow(true));
    }

    void triggerHistoryBackfill() {
        submitQuietly(this::startHistoryBackfillInternal);
    }

    void startLiveHeartRate() {
        submitQuietly(this::startLiveHeartRateInternal);
    }

    void stopLiveHeartRate() {
        submitQuietly(this::stopLiveHeartRateInternal);
    }

    void triggerHeartRateMeasurement() {
        submitQuietly(this::triggerHeartRateMeasurementInternal);
    }

    private boolean isTransportReady() {
        return !stop.get()
                && currentEpoch != null
                && peerEpoch != null
                && registryObservation != null
                && currentEpoch.equals(peerEpoch)
                && currentEpoch.equals(registryObservation.epoch());
    }

    private void cancelScheduledTasks() {
        if (periodicTask != null) {
            periodicTask.cancel(false);
            periodicTask = null;
        }
        if (continuationTask != null) {
            continuationTask.cancel(false);
            continuationTask = null;
        }
        if (restoreDeadlineTask != null) {
            restoreDeadlineTask.cancel(false);
            restoreDeadlineTask = null;
        }
        if (historyPullTask != null) {
            historyPullTask.cancel(false);
            historyPullTask = null;
        }
        if (historyContinuationTask != null) {
            historyContinuationTask.cancel(false);
            historyContinuationTask = null;
        }
        if (liveHeartRateTask != null) {
            liveHeartRateTask.cancel(false);
            liveHeartRateTask = null;
        }
    }

    private void resetLiveSessionFields() {
        liveHeartRateActive = false;
        liveHeartRateExpiresAtElapsedMs = 0L;
        liveHeartRateBpm = null;
        liveHeartRateTimestampMs = null;
        liveHeartRateReceivedAtMs = null;
        liveHeartRateSpeculative = false;
        watchWorkoutTriggerStatus = "IDLE";
        lastWorkoutRequestId = null;
        lastWorkoutWakeupElapsedMs = Long.MIN_VALUE;
        historyEpoch = null;
        historyWindowEndElapsedMs = 0L;
        historyHopsRemaining = 0;
        inFlightHistoryMessages.clear();
    }

    void onTransportDown() {
        submitQuietly(() -> {
            cancelScheduledTasks();
            continuationHopsRemaining = 0;
            resetLiveSessionFields();
            UUID oldEpoch = currentEpoch;
            if (oldEpoch != null) {
                try {
                    var ctx = readContext();
                    var state = syncStore.disconnected(ctx.pair, ctx.local, ctx.peer, oldEpoch);
                    if (state != null) {
                        String nextPhase = state.phase().name();
                        if (!nextPhase.equals(restorePhase)) {
                            restorePhase = nextPhase;
                            cacheDirty = true;
                        }
                    }
                } catch (Exception ignored) {
                    // Pairing or sync state unavailable; never fail shutdown/disconnect.
                }
            }
            currentEpoch = null;
            peerEpoch = null;
            registryObservation = null;
            lastEvent = "TRANSPORT_DOWN";
            flushCacheQuietly(true);
            writeSnapshotQuietly();
            ProtocolHost.log("LINUX HEALTH transport down; cached observations retained.");
        });
    }

    /**
     * Returns true ONLY for private Health IPC frames that must be consumed
     * inside the JVM without reaching stdout or protocol.log.
     * Application events (BridgeApplicationEventCodec.PREFIX) are observed
     * asynchronously and return false so DesktopApplicationEventProjector still
     * forwards battery/settings/app state to Rust/Flutter.
     */
    boolean handleLine(String line) {
        if (executor.isShutdown()) return false;
        if (line.startsWith(HealthPeerIdentityCodec.PREFIX)) {
            String encoded = line.substring(HealthPeerIdentityCodec.PREFIX.length());
            submitQuietly(() -> onPeerIdentity(encoded));
            return true;
        }
        if (line.startsWith(HealthRegistryObservationCodec.PREFIX)) {
            String encoded = line.substring(HealthRegistryObservationCodec.PREFIX.length());
            submitQuietly(() -> onRegistryObservation(encoded));
            return true;
        }
        if (line.startsWith(HealthDataEventCodec.PREFIX)) {
            String encoded = line.substring(HealthDataEventCodec.PREFIX.length());
            submitQuietly(() -> onHealthData(encoded));
            return true;
        }
        if (line.startsWith(HealthOutboundIpcCodec.STATUS_PREFIX)) {
            String encoded = line.substring(HealthOutboundIpcCodec.STATUS_PREFIX.length());
            submitQuietly(() -> onSendStatus(encoded));
            return true;
        }
        if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
            String encoded = line.substring(BridgeApplicationEventCodec.PREFIX.length());
            submitQuietly(() -> onAppEvent(encoded));
            return false;
        }
        return false;
    }

    private void onAppEvent(String encoded) {
        byte[] frame = null, payload = null;
        try {
            if (encoded.length() > 131_072) return;
            frame = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            try (var event = BridgeApplicationEventCodec.decode(frame)) {
                if (NanoSystemSettingsDiagnostics.TOPIC.equals(event.topic)
                        && event.protobufType == NanoSystemSettingsDiagnostics.ABOUT_RESPONSE
                        && event.response) {
                    payload = event.payload();
                    var about = NanoSystemSettingsDiagnostics.decodeAbout(payload);
                    if (about.batteryCapacity() != null) {
                        long cap = about.batteryCapacity();
                        if (cap >= 0 && cap <= 100) {
                            batteryPercentage = (int) cap;
                        }
                    }
                    if (about.charging() != null) {
                        batteryCharging = about.charging();
                    }
                    batteryUpdatedAtMs = System.currentTimeMillis();
                    lastEvent = "BATTERY_OBSERVED";
                    cacheDirty = true;
                    ProtocolHost.log("LINUX HEALTH battery observed: percent=" + batteryPercentage + " charging=" + batteryCharging);
                    flushCacheQuietly(false);
                    writeSnapshotQuietly();
                }
            }
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH app event decode skipped: " + e.getClass().getSimpleName());
        } finally {
            wipe(frame);
            wipe(payload);
        }
    }

    private void requestDeviceAbout() {
        if (stop.get()) return;
        var outgoing = new ProtocolHost.OutboundAppMessage(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                new byte[0]);
        boolean queued = ProtocolHost.offerOutbound(outbound, outgoing);
        ProtocolHost.log("LINUX HEALTH battery query queued=" + queued);
    }

    private void ensurePeriodicPullScheduled() {
        if (periodicTask != null || stop.get() || executor.isShutdown()) return;
        periodicTask = scheduleWithFixedDelayQuietly(
                this::runPeriodicPull,
                PERIODIC_PULL_MINUTES,
                PERIODIC_PULL_MINUTES,
                TimeUnit.MINUTES);
    }

    private void runPeriodicPull() {
        if (stop.get() || liveHeartRateActive) return;
        pullNow(false);
        if ("PENDING".equals(historyStatus)) {
            scheduleHistoryResume();
        }
    }

    private void startHistoryBackfillInternal() {
        if (!isTransportReady()) {
            ProtocolHost.log("LINUX HEALTH history backfill skipped: transport/peer not ready.");
            return;
        }
        try {
            var ctx = readContext();
            pairId = ctx.pair().toString();
            Map<Long, Long> liveAnchors = anchorStore.read(ctx.pair, ctx.local, ctx.peer);
            if (!historyBackfill.start(ctx.pair, ctx.local, ctx.peer, liveAnchors)) {
                ProtocolHost.log("LINUX HEALTH history backfill fallback: no live anchors yet; running normal pull.");
                pullNow(true);
                return;
            }
            historyStatus = "PENDING";
            lastEvent = "HISTORY_BACKFILL_PENDING";
            writeSnapshotQuietly();
            if (liveHeartRateActive) {
                ProtocolHost.log("LINUX HEALTH history backfill deferred while live heart-rate monitor is active.");
                return;
            }
            if (historyPullTask != null) {
                historyPullTask.cancel(false);
                historyPullTask = null;
            }
            runHistoryPull(false);
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH history backfill unavailable: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
        }
    }

    private boolean runHistoryPull(boolean continuation) {
        if (liveHeartRateActive || !isTransportReady()) return false;
        long nowElapsed = BridgeClock.elapsedRealtime();
        if (!continuation && currentEpoch.equals(historyEpoch) && nowElapsed < historyWindowEndElapsedMs) {
            return false;
        }
        try {
            var ctx = readContext();
            pairId = ctx.pair().toString();
            if (!historyBackfill.active(ctx.pair, ctx.local, ctx.peer)) return false;
            var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
            if (profile == null || profile.phase() != HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                return false;
            }
            historyStatus = "PENDING";
            if (!continuation) {
                historyHopsRemaining = MAX_CONTINUATION_HOPS;
            }
            return sendChangesPull(
                    ctx,
                    profile,
                    continuation,
                    false,
                    NativeHealthInitialChangesCodec.PRIORITY_DEFAULT,
                    true);
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH history pull skipped: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private void scheduleHistoryResume() {
        if (stop.get() || executor.isShutdown() || liveHeartRateActive) return;
        if (historyPullTask != null) {
            historyPullTask.cancel(false);
            historyPullTask = null;
        }
        historyPullTask = scheduleQuietly(() -> {
            historyPullTask = null;
            runHistoryPull(false);
        }, MIN_PULL_GAP_MS, TimeUnit.MILLISECONDS);
    }

    private void scheduleHistoryContinuationPull() {
        if (stop.get() || executor.isShutdown() || liveHeartRateActive || historyHopsRemaining <= 0) return;
        if (historyContinuationTask != null) {
            historyContinuationTask.cancel(false);
            historyContinuationTask = null;
        }
        historyContinuationTask = scheduleQuietly(() -> {
            historyContinuationTask = null;
            if (stop.get() || liveHeartRateActive || historyHopsRemaining <= 0) return;
            historyHopsRemaining--;
            runHistoryPull(true);
        }, Math.max(10L, historyContinuationDelayMs), TimeUnit.MILLISECONDS);
    }

    private void completeHistoryBackfillState(String eventTag) {
        historyEpoch = null;
        historyWindowEndElapsedMs = 0L;
        historyHopsRemaining = 0;
        inFlightHistoryMessages.clear();
        if (historyContinuationTask != null) {
            historyContinuationTask.cancel(false);
            historyContinuationTask = null;
        }
        if (historyPullTask != null) {
            historyPullTask.cancel(false);
            historyPullTask = null;
        }
        historyStatus = "COMPLETE";
        lastEvent = eventTag;
        ProtocolHost.log("LINUX HEALTH history backfill completed; values/UUIDs logged=false.");
    }

    private void startLiveHeartRateInternal() {
        if (!isTransportReady()) {
            ProtocolHost.log("LINUX HEALTH live heart-rate monitor skipped: transport/peer not ready.");
            return;
        }
        historyEpoch = null;
        historyWindowEndElapsedMs = 0L;
        if (historyContinuationTask != null) {
            historyContinuationTask.cancel(false);
            historyContinuationTask = null;
        }
        if (historyPullTask != null) {
            historyPullTask.cancel(false);
            historyPullTask = null;
        }
        liveHeartRateActive = true;
        liveHeartRateExpiresAtElapsedMs = BridgeClock.elapsedRealtime() + liveHrMaxDurationMs;
        if (liveHeartRateTask != null) {
            liveHeartRateTask.cancel(false);
            liveHeartRateTask = null;
        }
        continuationHopsRemaining = MAX_CONTINUATION_HOPS;
        lastEvent = "LIVE_HR_STARTED";
        try {
            var ctx = readContext();
            pairId = ctx.pair().toString();
            var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
            if (profile != null && profile.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                sendChangesPull(ctx, profile, false, true, NativeHealthInitialChangesCodec.PRIORITY_URGENT, false);
            } else {
                beginInitialHealthRestore(true);
            }
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH live heart-rate initial pull skipped: " + e.getClass().getSimpleName());
        }
        long intervalMs = Math.max(20L, liveHrPollIntervalMs);
        liveHeartRateTask = scheduleWithFixedDelayQuietly(
                this::pollLiveHeartRateTick,
                intervalMs,
                intervalMs,
                TimeUnit.MILLISECONDS);
        if (liveHeartRateTask == null) {
            liveHeartRateActive = false;
            liveHeartRateExpiresAtElapsedMs = 0L;
            return;
        }
        writeSnapshotQuietly();
        ProtocolHost.log("LINUX HEALTH live heart-rate monitor started (3s urgent cadence + speculative fast-path).");
    }

    private void pollLiveHeartRateTick() {
        if (!liveHeartRateActive || !isTransportReady()) {
            stopLiveHeartRateInternal();
            return;
        }
        long nowElapsed = BridgeClock.elapsedRealtime();
        if (nowElapsed >= liveHeartRateExpiresAtElapsedMs) {
            ProtocolHost.log("LINUX HEALTH live heart-rate monitor window elapsed; returning to background sync.");
            stopLiveHeartRateInternal();
            return;
        }
        long minInterval = Math.max(0L, liveHrPollIntervalMs - Math.min(250L, liveHrPollIntervalMs / 4L));
        if ((nowElapsed - lastLivePullElapsedMs) >= minInterval) {
            try {
                var ctx = readContext();
                pairId = ctx.pair().toString();
                var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
                if (profile != null && profile.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                    sendChangesPull(ctx, profile, false, true, NativeHealthInitialChangesCodec.PRIORITY_URGENT, false);
                }
            } catch (Exception e) {
                ProtocolHost.log("LINUX HEALTH live heart-rate poll skipped: " + e.getClass().getSimpleName());
            }
        }
    }

    private void stopLiveHeartRateInternal() {
        boolean wasActive = liveHeartRateActive;
        liveHeartRateActive = false;
        liveHeartRateExpiresAtElapsedMs = 0L;
        if (liveHeartRateTask != null) {
            liveHeartRateTask.cancel(false);
            liveHeartRateTask = null;
        }
        if (wasActive) {
            lastEvent = "LIVE_HR_STOPPED";
            ProtocolHost.log("LINUX HEALTH live heart-rate monitor stopped.");
            if ("PENDING".equals(historyStatus) && isTransportReady()) {
                scheduleHistoryResume();
            }
            writeSnapshotQuietly();
        }
    }

    private void triggerHeartRateMeasurementInternal() {
        byte[] peerKey = null, plaintext = null, encrypted = null;
        try {
            if (stop.get() || currentEpoch == null || peerEpoch == null || !currentEpoch.equals(peerEpoch)) {
                ProtocolHost.log("LINUX HEALTH StartWorkoutApp skipped: transport/peer not ready.");
                return;
            }
            long nowElapsed = BridgeClock.elapsedRealtime();
            if (lastWorkoutWakeupElapsedMs != Long.MIN_VALUE
                    && (nowElapsed - lastWorkoutWakeupElapsedMs) < workoutWakeupGapMs) {
                ProtocolHost.log("LINUX HEALTH StartWorkoutApp throttled: within wakeup cooldown.");
                return;
            }
            var ctx = readContext();
            pairId = ctx.pair().toString();
            peerKey = peerStore.read(ctx.pair, ctx.local, ctx.peer);
            if (peerKey == null) {
                watchWorkoutTriggerStatus = "FAILED";
                lastEvent = "WORKOUT_WAKEUP_NO_KEY";
                writeSnapshotQuietly();
                return;
            }
            UUID requestId = UUID.randomUUID();
            long deadline = nowElapsed + WORKOUT_WAKEUP_DEADLINE_MS;
            plaintext = NativeHealthStartWorkoutCodec.encodeHeartRateWakeupRequest(requestId);
            encrypted = identityStore.encryptHealthData(plaintext, peerKey);
            var header = new HealthOutboundIpcCodec.Header(
                    ctx.pair, ctx.local, ctx.peer, currentEpoch, requestId, deadline);
            var outgoing = new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encrypted, true, null, header);
            boolean queued = ProtocolHost.offerOutbound(outbound, outgoing);
            if (queued) {
                lastWorkoutWakeupElapsedMs = nowElapsed;
                lastWorkoutRequestId = requestId;
                watchWorkoutTriggerStatus = "SENT";
                lastEvent = "WORKOUT_WAKEUP_SENT";
            } else {
                watchWorkoutTriggerStatus = "FAILED";
                lastEvent = "WORKOUT_WAKEUP_QUEUE_FULL";
            }
            ProtocolHost.log("LINUX HEALTH StartWorkoutApp (msgId=8) queued=" + queued
                    + " plain=" + plaintext.length + " enc=" + encrypted.length
                    + "; values/UUIDs logged=false.");
            writeSnapshotQuietly();
        } catch (Exception e) {
            watchWorkoutTriggerStatus = "FAILED";
            lastEvent = "WORKOUT_WAKEUP_ERR:" + e.getClass().getSimpleName();
            ProtocolHost.log("LINUX HEALTH StartWorkoutApp unavailable: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
            writeSnapshotQuietly();
        } finally {
            wipe(peerKey);
            wipe(plaintext);
            wipe(encrypted);
        }
    }

    private void pullNow(boolean manual) {
        if (stop.get() || currentEpoch == null || peerEpoch == null || registryObservation == null) {
            if (manual) {
                ProtocolHost.log("LINUX HEALTH manual pull skipped: transport/peer not ready (epoch="
                        + (currentEpoch != null) + " peerKey=" + (peerEpoch != null)
                        + " registry=" + (registryObservation != null) + ").");
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (manual && (now - lastPullAtMs) < MIN_PULL_GAP_MS) {
            ProtocolHost.log("LINUX HEALTH manual pull throttled; requesting device about only.");
            requestDeviceAbout();
            return;
        }
        try {
            var ctx = readContext();
            pairId = ctx.pair().toString();
            var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
            requestDeviceAbout();
            if (profile != null && profile.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                continuationHopsRemaining = MAX_CONTINUATION_HOPS;
                sendChangesPull(
                        ctx,
                        profile,
                        false,
                        false,
                        manual ? NativeHealthInitialChangesCodec.PRIORITY_URGENT
                               : NativeHealthInitialChangesCodec.PRIORITY_DEFAULT,
                        false);
            } else {
                beginInitialHealthRestore(manual);
            }
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH pull skipped: " + e.getClass().getSimpleName()
                    + " (" + safeReason(e.getMessage()) + ")");
        }
    }

    private HealthContext readContext() throws Exception {
        byte[] bytes = secrets.load("pairing.sealed");
        PairingSessionRecord record = null;
        try {
            record = PairingSessionRecord.parse(bytes);
            String id = OperationalSessionPolicy.pairingId(record);
            OperationalSessionPolicy.requireMatchingActivatedPair(record, id);
            String peerIdsId = record.peerIdsDeviceId();
            if (peerIdsId == null || peerIdsId.isBlank()) {
                byte[] ext = record.strategyExtension();
                try (LegacyIdsPeerKeysCodec.PeerKeys savedKeys = LegacyIdsPeerKeysCodec.decodeOrNull(ext)) {
                    if (savedKeys != null) {
                        peerIdsId = savedKeys.peerIdsDeviceId();
                    }
                } finally {
                    wipe(ext);
                }
            }
            String peerBuild = record.peerBuildVersion();
            if ((peerBuild == null || !peerBuild.matches("[0-9]{1,3}[A-Z][0-9]{1,6}[a-z]?"))
                    && registryObservation != null
                    && registryObservation.build() != null) {
                peerBuild = registryObservation.build();
            }
            return new HealthContext(
                    UUID.fromString(id),
                    UUID.fromString(record.localIdsDeviceUuid()),
                    UUID.fromString(peerIdsId),
                    UUID.fromString(record.nrUuid()),
                    peerBuild);
        } finally {
            if (record != null) record.destroy();
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private void onPeerIdentity(String encoded) {
        byte[] bytes = null;
        try {
            if (stop.get() || encoded.length() > ((HealthPeerIdentityCodec.MAX_FRAME + 2) / 3) * 4) return;
            bytes = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            var ctx = readContext();
            pairId = ctx.pair().toString();
            try (var identity = HealthPeerIdentityCodec.decode(bytes)) {
                peerStore.store(identity, ctx.pair, identity.epoch, ctx.local, ctx.peer);
                currentEpoch = identity.epoch;
                peerEpoch = identity.epoch;
                build = ctx.peerBuild;
                lastEvent = "PEER_SAVED";
            }
            ProtocolHost.log("LINUX HEALTH peer identity saved; values logged=false.");
            writeSnapshotQuietly();
            beginInitialHealthRestore();
        } catch (Exception e) {
            lastEvent = "PEER_REJECTED:" + e.getClass().getSimpleName();
            ProtocolHost.log("LINUX HEALTH peer identity rejected: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
            writeSnapshotQuietly();
        } finally { wipe(bytes); }
    }

    private void onRegistryObservation(String encoded) {
        byte[] frame = null;
        try {
            if (stop.get() || encoded.length() > ((HealthRegistryObservationCodec.MAX_FRAME + 2) / 3) * 4) return;
            frame = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            var observation = HealthRegistryObservationCodec.decode(frame);
            var ctx = readContext();
            pairId = ctx.pair().toString();
            observation.requireContext(ctx.pair, observation.epoch(), ctx.local, ctx.peer);
            registryObservation = observation;
            currentEpoch = observation.epoch();
            product = observation.product();
            build = observation.build() != null ? observation.build() : ctx.peerBuild;
            lastEvent = "REGISTRY_OBSERVED";
            cacheDirty = true;
            ProtocolHost.log("LINUX HEALTH registry observed: product=" + product + " build=" + build);
            writeSnapshotQuietly();
            requestDeviceAbout();
            beginInitialHealthRestore();
        } catch (Exception e) {
            lastEvent = "REGISTRY_REJECTED:" + e.getClass().getSimpleName();
            ProtocolHost.log("LINUX HEALTH registry observation rejected: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
            writeSnapshotQuietly();
        } finally { wipe(frame); }
    }

    private void beginInitialHealthRestore() {
        beginInitialHealthRestore(false);
    }

    private void beginInitialHealthRestore(boolean allowRetryInSameEpoch) {
        byte[] peerKey = null, plaintext = null, encrypted = null;
        try {
            if (stop.get() || currentEpoch == null || peerEpoch == null || registryObservation == null) return;
            if (!currentEpoch.equals(peerEpoch) || !currentEpoch.equals(registryObservation.epoch())) return;
            var ctx = readContext();
            pairId = ctx.pair().toString();
            var binding = NativeHealthRegistryBinding.bind(
                    ctx.pair, currentEpoch, ctx.local, ctx.peer, registryObservation, ctx.nrUuid, ctx.peerBuild);
            peerKey = peerStore.read(ctx.pair, ctx.local, ctx.peer);
            if (peerKey == null) return;
            var existing = syncStore.initialize(
                    ctx.pair, ctx.local, ctx.peer, binding.registry(), binding.product(), binding.build(), UUID::randomUUID);
            restorePhase = existing.phase().name();
            if (existing.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                ensurePeriodicPullScheduled();
                if (historyBackfill.active(ctx.pair, ctx.local, ctx.peer)) {
                    historyStatus = "PENDING";
                    scheduleHistoryResume();
                }
                writeSnapshotQuietly();
                continuationHopsRemaining = MAX_CONTINUATION_HOPS;
                sendChangesPull(ctx, existing, false);
                return;
            }
            boolean sameEpoch = existing.epoch() != null && existing.epoch().equals(currentEpoch);
            long nowElapsed = BridgeClock.elapsedRealtime();
            if (sameEpoch && existing.pending() && existing.message() != null && nowElapsed >= existing.deadline()) {
                existing = syncStore.expire(
                        ctx.pair, ctx.local, ctx.peer, currentEpoch, existing.message(), nowElapsed);
                restorePhase = existing.phase().name();
                if (existing.phase() == HealthSyncStateStore.Phase.EXPIRED) {
                    lastEvent = "RESTORE_EXPIRED";
                    ProtocolHost.log("LINUX HEALTH initial Restore deadline elapsed; retrying.");
                }
            }
            if (sameEpoch && (!allowRetryInSameEpoch || existing.pending())) {
                if (allowRetryInSameEpoch) {
                    long remainingSec = existing.pending()
                            ? Math.max(0L, (existing.deadline() - nowElapsed + 999L) / 1000L)
                            : 0L;
                    ProtocolHost.log("LINUX HEALTH initial Restore already " + existing.phase()
                            + " in current epoch; awaiting Watch response (remaining=" + remainingSec + "s).");
                }
                writeSnapshotQuietly();
                return;
            }
            long deadline = BridgeClock.elapsedRealtime() + restoreTimeoutMs;
            var prepared = sameEpoch
                    ? syncStore.prepareRetry(
                            ctx.pair, ctx.local, ctx.peer, currentEpoch, deadline, UUID.randomUUID(), UUID.randomUUID())
                    : syncStore.prepare(
                            ctx.pair, ctx.local, ctx.peer, currentEpoch, deadline, UUID.randomUUID(), UUID.randomUUID());
            restorePhase = prepared.phase().name();
            plaintext = NativeHealthInitialRestoreCodec.encode(prepared);
            encrypted = identityStore.encryptHealthData(plaintext, peerKey);
            var header = new HealthOutboundIpcCodec.Header(
                    ctx.pair, ctx.local, ctx.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            var outgoing = new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encrypted, true, null, header);
            boolean queued = ProtocolHost.offerOutbound(outbound, outgoing);
            lastEvent = queued ? "RESTORE_QUEUED" : "RESTORE_QUEUE_FULL";
            ProtocolHost.log("LINUX HEALTH initial Restore queued=" + queued
                    + " product=" + binding.product()
                    + " build=" + binding.build()
                    + " protoVer=" + prepared.version());
            if (restoreDeadlineTask != null) {
                restoreDeadlineTask.cancel(false);
                restoreDeadlineTask = null;
            }
            if (queued && !stop.get() && !executor.isShutdown()) {
                final HealthContext deadlineCtx = ctx;
                final UUID deadlineEpoch = prepared.epoch();
                final UUID deadlineMsg = prepared.message();
                final long delayMs = Math.max(1L, prepared.deadline() - BridgeClock.elapsedRealtime());
                restoreDeadlineTask = scheduleQuietly(() -> {
                    try {
                        if (stop.get() || !deadlineEpoch.equals(currentEpoch)) return;
                        var expired = syncStore.expire(
                                deadlineCtx.pair, deadlineCtx.local, deadlineCtx.peer,
                                deadlineEpoch, deadlineMsg, BridgeClock.elapsedRealtime());
                        if (expired.phase() == HealthSyncStateStore.Phase.EXPIRED) {
                            restorePhase = expired.phase().name();
                            lastEvent = "RESTORE_EXPIRED";
                            ProtocolHost.log("LINUX HEALTH initial Restore response deadline expired after "
                                    + Math.max(1L, restoreTimeoutMs / 1000L) + "s; manual Sync may retry.");
                            writeSnapshotQuietly();
                        }
                    } catch (Exception ignored) {
                        // Store unavailable or epoch changed.
                    }
                }, delayMs, TimeUnit.MILLISECONDS);
            }
            writeSnapshotQuietly();
        } catch (Exception e) {
            lastEvent = "RESTORE_ERR:" + e.getClass().getSimpleName() + ":" + safeReason(e.getMessage());
            ProtocolHost.log("LINUX HEALTH initial Restore unavailable: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
            writeSnapshotQuietly();
        } finally { wipe(peerKey); wipe(plaintext); wipe(encrypted); }
    }

    private boolean sendChangesPull(HealthContext ctx, HealthSyncStateStore.State profile, boolean isContinuation) {
        int priority = liveHeartRateActive
                ? NativeHealthInitialChangesCodec.PRIORITY_URGENT
                : NativeHealthInitialChangesCodec.PRIORITY_DEFAULT;
        return sendChangesPull(ctx, profile, isContinuation, liveHeartRateActive, priority, false);
    }

    private boolean sendChangesPull(
            HealthContext ctx,
            HealthSyncStateStore.State profile,
            boolean isContinuation,
            boolean isLiveMonitor,
            int priority,
            boolean isHistory) {
        byte[] peerKey = null, plaintext = null, encrypted = null;
        try {
            if (!isTransportReady()) return false;
            long now = System.currentTimeMillis();
            long nowElapsed = BridgeClock.elapsedRealtime();
            if (!isContinuation && !isLiveMonitor && !isHistory && (now - lastPullAtMs) < MIN_PULL_GAP_MS) {
                return false;
            }
            peerKey = peerStore.read(ctx.pair, ctx.local, ctx.peer);
            if (peerKey == null) return false;
            Map<Long, Long> anchors = isHistory
                    ? historyBackfill.anchors(ctx.pair, ctx.local, ctx.peer)
                    : anchorStore.read(ctx.pair, ctx.local, ctx.peer);
            long deadline = nowElapsed + restoreTimeoutMs;
            var prepared = new HealthChangesSessionStore.State(
                    ctx.pair, ctx.local, ctx.peer, profile.identity(),
                    UUID.randomUUID(), UUID.randomUUID(), currentEpoch,
                    now / 1000.0 - APPLE_EPOCH_OFFSET_SEC,
                    deadline, HealthChangesSessionStore.Phase.PREPARED, null, 0);
            int statusCode = isContinuation
                    ? NativeHealthInitialChangesCodec.STATUS_CONTINUE
                    : NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED;
            plaintext = NativeHealthInitialChangesCodec.encodeWithAnchors(prepared, anchors, statusCode, priority);
            encrypted = identityStore.encryptHealthData(plaintext, peerKey);
            var header = new HealthOutboundIpcCodec.Header(
                    ctx.pair, ctx.local, ctx.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            var outgoing = new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encrypted, true, null, header);
            boolean queued = ProtocolHost.offerOutbound(outbound, outgoing);
            if (queued) {
                if (!isLiveMonitor && !isHistory) {
                    lastPullAtMs = now;
                }
                lastLivePullElapsedMs = nowElapsed;
                changesPhase = prepared.phase().name();
                if (isHistory) {
                    trackInFlightHistoryMessage(prepared.message());
                    historyEpoch = currentEpoch;
                    historyWindowEndElapsedMs = nowElapsed + HISTORY_WINDOW_MS;
                } else if (!isContinuation) {
                    historyEpoch = null;
                    historyWindowEndElapsedMs = 0L;
                    if (historyContinuationTask != null) {
                        historyContinuationTask.cancel(false);
                        historyContinuationTask = null;
                    }
                }
            }
            lastEvent = queued
                    ? (isHistory
                            ? (isContinuation ? "HISTORY_CONT_QUEUED" : "HISTORY_QUEUED")
                            : (isContinuation ? "CHANGES_CONT_QUEUED" : "CHANGES_QUEUED"))
                    : "CHANGES_QUEUE_FULL";
            ProtocolHost.log("LINUX HEALTH Changes pull queued=" + queued
                    + " anchors=" + anchors.size() + " cont=" + isContinuation
                    + " live=" + isLiveMonitor + " history=" + isHistory
                    + " prio=" + priority + "; values/UUIDs logged=false.");
            writeSnapshotQuietly();
            return queued;
        } catch (Exception e) {
            lastEvent = "CHANGES_ERR:" + e.getClass().getSimpleName() + ":" + safeReason(e.getMessage());
            ProtocolHost.log("LINUX HEALTH Changes pull unavailable: " + e.getClass().getSimpleName());
            writeSnapshotQuietly();
            return false;
        } finally { wipe(peerKey); wipe(plaintext); wipe(encrypted); }
    }

    private void trackInFlightHistoryMessage(UUID messageId) {
        if (messageId == null) return;
        while (inFlightHistoryMessages.size() >= MAX_INFLIGHT_HISTORY_MESSAGES) {
            var it = inFlightHistoryMessages.iterator();
            it.next();
            it.remove();
        }
        inFlightHistoryMessages.add(messageId);
    }

    private void scheduleContinuationPull() {
        if (stop.get() || executor.isShutdown() || continuationHopsRemaining <= 0) return;
        if (continuationTask != null) {
            continuationTask.cancel(false);
            continuationTask = null;
        }
        continuationTask = scheduleQuietly(() -> {
            continuationTask = null;
            if (stop.get() || continuationHopsRemaining <= 0) return;
            if (currentEpoch != null && currentEpoch.equals(historyEpoch)
                    && BridgeClock.elapsedRealtime() < historyWindowEndElapsedMs) return;
            continuationHopsRemaining--;
            try {
                var ctx = readContext();
                var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
                if (profile != null && profile.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                    int priority = liveHeartRateActive
                            ? NativeHealthInitialChangesCodec.PRIORITY_URGENT
                            : NativeHealthInitialChangesCodec.PRIORITY_DEFAULT;
                    sendChangesPull(ctx, profile, true, liveHeartRateActive, priority, false);
                }
            } catch (Exception e) {
                ProtocolHost.log("LINUX HEALTH continuation skipped: " + e.getClass().getSimpleName());
            }
        }, CONTINUATION_DELAY_MS, TimeUnit.MILLISECONDS);
    }

    private void onSendStatus(String encoded) {
        byte[] bytes = null;
        try {
            if (encoded.length() > 128) return;
            bytes = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            var ctx = readContext();
            pairId = ctx.pair().toString();
            var receipt = BridgeCommandCodec.decodeStatus(bytes);
            if (lastWorkoutRequestId != null && lastWorkoutRequestId.equals(receipt.id())) {
                if (receipt.stage() == BridgeCommandCodec.Stage.REJECTED
                        || receipt.stage() == BridgeCommandCodec.Stage.UNKNOWN) {
                    watchWorkoutTriggerStatus = "FAILED";
                    lastEvent = "WORKOUT_WAKEUP_SEND_" + receipt.stage();
                    ProtocolHost.log("LINUX HEALTH StartWorkoutApp send receipt=" + receipt.stage()
                            + "; values/UUIDs logged=false.");
                    writeSnapshotQuietly();
                }
                return;
            }
            var state = syncStore.receipt(ctx.pair, ctx.local, ctx.peer, receipt);
            restorePhase = state.phase().name();
            lastEvent = "SEND_RECEIPT:" + receipt.stage();
            ProtocolHost.log("LINUX HEALTH send receipt=" + receipt.stage() + " restore=" + restorePhase);
            writeSnapshotQuietly();
        } catch (Exception e) {
            ProtocolHost.log("LINUX HEALTH send receipt ignored: " + e.getClass().getSimpleName());
        } finally { wipe(bytes); }
    }

    private void onHealthData(String encoded) {
        byte[] frameBytes = null, encrypted = null, peerKey = null, plaintext = null;
        try {
            if (stop.get() || encoded.length() > ((HealthDataEventCodec.MAX_FRAME + 2) / 3) * 4) return;
            frameBytes = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            var ctx = readContext();
            pairId = ctx.pair().toString();
            if (build == null) build = ctx.peerBuild();
            try (var event = HealthDataEventCodec.decode(frameBytes)) {
                if (stop.get() || !ctx.pair.equals(event.pair)) {
                    return;
                }
                inboundFrames++;
                encrypted = event.encrypted();
                peerKey = event.peerKey();
                if (peerKey == null) peerKey = peerStore.read(ctx.pair, ctx.local, ctx.peer);
                if (peerKey == null) {
                    lastEvent = "DATA_NO_PEER_KEY";
                    writeSnapshotQuietly();
                    return;
                }
                plaintext = identityStore.decryptHealthData(encrypted, peerKey);
                try (var nativeFrame = NativeHealthSyncCodec.decodePlaintext(plaintext, event.responseTo != null)) {
                    boolean sameEpoch = currentEpoch != null && currentEpoch.equals(event.epoch);
                    Integer observedProtoVer = null;
                    if (nativeFrame.messageId == NativeHealthStartWorkoutCodec.MESSAGE_ID_START_WORKOUT_APP
                            && nativeFrame.response) {
                        if (!sameEpoch || lastWorkoutRequestId == null) {
                            ProtocolHost.log("LINUX HEALTH StartWorkoutApp response ignored: stale epoch or no active request; values/UUIDs logged=false.");
                            return;
                        }
                        byte[] pb = nativeFrame.protobuf();
                        try {
                            var resp = NativeHealthStartWorkoutCodec.decodeResponse(pb);
                            boolean requestMatches =
                                    (event.responseTo != null
                                            && lastWorkoutRequestId.equals(event.responseTo)
                                            && (resp.requestIdentifier() == null
                                                    || lastWorkoutRequestId.toString().equalsIgnoreCase(resp.requestIdentifier())))
                                    || (event.responseTo == null
                                            && resp.requestIdentifier() != null
                                            && lastWorkoutRequestId.toString().equalsIgnoreCase(resp.requestIdentifier()));
                            if (!requestMatches) {
                                ProtocolHost.log("LINUX HEALTH StartWorkoutApp response ignored: mismatched request ID; values/UUIDs logged=false.");
                                return;
                            }
                            if (resp.success()) {
                                watchWorkoutTriggerStatus = "STARTED";
                            } else if (resp.errorCode() != null) {
                                watchWorkoutTriggerStatus = "FAILED:" + resp.errorCode();
                            } else {
                                watchWorkoutTriggerStatus = "FAILED";
                            }
                            lastEvent = "WORKOUT_WAKEUP:" + watchWorkoutTriggerStatus;
                            ProtocolHost.log("LINUX HEALTH StartWorkoutApp response success=" + resp.success()
                                    + (resp.errorCode() != null ? " code=" + resp.errorCode() : "")
                                    + "; values/UUIDs logged=false.");
                        } finally {
                            wipe(pb);
                        }
                    } else if (nativeFrame.messageId == 1 || nativeFrame.messageId == 2 || nativeFrame.messageId == 7) {
                        lastEvent = "FRAME:" + NativeHealthSyncCodec.messageName(nativeFrame.messageId) + ":resp=" + nativeFrame.response;
                        boolean isSpeculativeMsg = nativeFrame.messageId == 7;
                        try (var envelope = nativeFrame.envelope()) {
                            observedProtoVer = envelope.version;
                            var identity = envelope.requireIdentity();
                            try (var restore = envelope.restore()) {
                                if (restore != null && nativeFrame.messageId == 1 && nativeFrame.response) {
                                    var header = NativeHealthRestoreCodec.requireHeader(restore);
                                    var state = syncStore.response(
                                            ctx.pair, ctx.local, ctx.peer, event.epoch, event.responseTo,
                                            BridgeClock.elapsedRealtime(), identity, header);
                                    restorePhase = state.phase().name();
                                    healthSyncCompletedAtMs = System.currentTimeMillis();
                                    cacheDirty = true;
                                    ProtocolHost.log("LINUX HEALTH Restore response phase=" + restorePhase
                                            + " status=" + header.status() + " protoVer=" + identity.version());
                                    if (state.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                                        ensurePeriodicPullScheduled();
                                        if (historyBackfill.active(ctx.pair, ctx.local, ctx.peer)) {
                                            historyStatus = "PENDING";
                                            scheduleHistoryResume();
                                        }
                                        continuationHopsRemaining = MAX_CONTINUATION_HOPS;
                                        sendChangesPull(ctx, state, false);
                                    }
                                }
                            }
                            try (var changes = envelope.changeSet(); var status = envelope.status()) {
                                boolean matchesHistoryMsg = event.responseTo != null
                                        && inFlightHistoryMessages.contains(event.responseTo);
                                boolean inHistoryWindow = sameEpoch
                                        && currentEpoch.equals(historyEpoch)
                                        && BridgeClock.elapsedRealtime() < historyWindowEndElapsedMs;
                                boolean isHistoryResponse = !isSpeculativeMsg
                                        && (matchesHistoryMsg || (inHistoryWindow && event.responseTo == null));

                                if (changes != null) {
                                    boolean extractLiveHr = sameEpoch
                                            && (nativeFrame.messageId == 2 || nativeFrame.messageId == 7)
                                            && !isHistoryResponse;
                                    ExtractedHeartRate liveHr = extractChanges(
                                            changes,
                                            build != null ? build : ctx.peerBuild,
                                            isSpeculativeMsg,
                                            extractLiveHr);
                                    if (liveHr != null) {
                                        HeartRateReading hr = liveHr.reading();
                                        if (liveHeartRateTimestampMs == null
                                                || hr.sampleTimestampMs() >= liveHeartRateTimestampMs) {
                                            liveHeartRateBpm = hr.bpm();
                                            liveHeartRateTimestampMs = hr.sampleTimestampMs();
                                            liveHeartRateReceivedAtMs = System.currentTimeMillis();
                                            liveHeartRateSpeculative = liveHr.speculative();
                                        }
                                    }
                                    healthSyncCompletedAtMs = System.currentTimeMillis();
                                    if (!isSpeculativeMsg) {
                                        if (isHistoryResponse) {
                                            var progress = historyBackfill.advance(
                                                    ctx.pair, ctx.local, ctx.peer, changes);
                                            if (progress == HealthHistoryBackfill.Progress.COMPLETE) {
                                                completeHistoryBackfillState("HISTORY_BACKFILL_COMPLETE");
                                            } else if (progress == HealthHistoryBackfill.Progress.ADVANCED
                                                    && historyHopsRemaining > 0
                                                    && !liveHeartRateActive) {
                                                scheduleHistoryContinuationPull();
                                            }
                                        } else {
                                            boolean anchorsAdvanced = anchorStore.advanceFromChangeSet(
                                                    ctx.pair, ctx.local, ctx.peer, changes);
                                            if (anchorsAdvanced && continuationHopsRemaining > 0) {
                                                scheduleContinuationPull();
                                            }
                                        }
                                    }
                                }
                                if (status != null && nativeFrame.messageId == 2 && nativeFrame.response
                                        && NativeHealthInitialChangesCodec.statusOnly(envelope)) {
                                    if (!isHistoryResponse) {
                                        if (continuationTask != null) {
                                            continuationTask.cancel(false);
                                            continuationTask = null;
                                        }
                                        continuationHopsRemaining = 0;
                                    }
                                    changesPhase = "REMOTE_STATUS";
                                    healthSyncCompletedAtMs = System.currentTimeMillis();
                                    cacheDirty = true;
                                    if (isHistoryResponse) {
                                        if (event.responseTo != null) {
                                            inFlightHistoryMessages.remove(event.responseTo);
                                        }
                                        if (historyBackfill.complete(ctx.pair, ctx.local, ctx.peer)) {
                                            completeHistoryBackfillState("HISTORY_BACKFILL_COMPLETE");
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        lastEvent = "FRAME:" + NativeHealthSyncCodec.messageName(nativeFrame.messageId) + ":resp=" + nativeFrame.response;
                    }
                    ProtocolHost.log("LINUX HEALTH decoded frame=" + nativeFrame.messageId
                            + " resp=" + nativeFrame.response
                            + (observedProtoVer != null ? " protoVer=" + observedProtoVer : "")
                            + " qty=" + quantitySamples + " cat=" + categorySamples
                            + " workouts=" + workoutSamples + " cache=" + activityCacheSamples
                            + " ecg=" + ecgSamplesCount + " routes=" + routeSamplesCount
                            + " del=" + deletedSamples + "; values/UUIDs logged=false.");
                }
            }
            flushCacheQuietly(false);
            writeSnapshotQuietly();
        } catch (Exception e) {
            lastEvent = "DATA_ERR:" + e.getClass().getSimpleName();
            ProtocolHost.log("LINUX HEALTH data decode failed: "
                    + e.getClass().getSimpleName() + " (" + safeReason(e.getMessage()) + ")");
            writeSnapshotQuietly();
        } finally {
            wipe(frameBytes);
            wipe(encrypted);
            wipe(peerKey);
            wipe(plaintext);
        }
    }

    /** Package-private test hook for ingesting an {@code OBJECT_COLLECTION} directly. */
    void ingestObjectCollectionForTest(String testPairId, String testBuild, byte[] collectionBytes) {
        if (testPairId != null) this.pairId = testPairId;
        if (testBuild != null) this.build = testBuild;
        try (var object = NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, collectionBytes)) {
            extractObjectCollection(object, this.build);
        }
        flushCacheQuietly(true);
        writeSnapshotQuietly();
    }

    /** Package-private test hook to override the Restore response timeout (default 60s). */
    void setRestoreTimeoutMsForTest(long timeoutMs) {
        if (timeoutMs <= 0L) throw new IllegalArgumentException("timeoutMs must be positive");
        this.restoreTimeoutMs = timeoutMs;
    }

    /** Package-private test hooks to keep Live HR and History backfill tests deterministic and fast. */
    void setLiveHeartRateTimingsForTest(long pollIntervalMs, long maxDurationMs) {
        if (pollIntervalMs <= 0L || maxDurationMs <= 0L) {
            throw new IllegalArgumentException("Live HR timings must be positive");
        }
        this.liveHrPollIntervalMs = pollIntervalMs;
        this.liveHrMaxDurationMs = maxDurationMs;
    }

    void setHistoryContinuationDelayMsForTest(long delayMs) {
        if (delayMs <= 0L) throw new IllegalArgumentException("delayMs must be positive");
        this.historyContinuationDelayMs = delayMs;
    }

    void setWorkoutWakeupGapMsForTest(long gapMs) {
        if (gapMs < 0L) throw new IllegalArgumentException("gapMs must be non-negative");
        this.workoutWakeupGapMs = gapMs;
    }

    /** Package-private test hook to flush queued executor work synchronously. */
    void awaitIdleForTest() {
        try {
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Health controller executor did not settle", e);
        }
    }

    private ExtractedHeartRate extractChanges(
            NativeHealthChangesCodec.Node changeSet,
            String peerBuild,
            boolean isSpeculativeMsg,
            boolean extractLiveHr) {
        HeartRateReading newestHr = null;
        boolean newestHrSpeculative = isSpeculativeMsg;
        for (var change : changeSet.children(1)) {
            var schema = NativeHealthObjectCodec.schemaFor(change);
            if (schema == null) continue;
            boolean changeSpeculative = isSpeculativeMsg || Boolean.TRUE.equals(change.bool(6));
            for (int i = 0; i < change.byteCount(4); i++) {
                byte[] data = change.bytesAt(4, i);
                try (var object = NativeHealthChangesCodec.decode(schema, data)) {
                    decodedObjects++;
                    var counts = NativeHealthObjectCodec.counts(object);
                    quantitySamples += counts.quantitySamples();
                    categorySamples += counts.categorySamples();
                    workoutSamples += counts.workoutSamples();
                    deletedSamples += counts.deletedSamples();
                    unknownFields += counts.unknownFields();
                    if (schema == NativeHealthChangesCodec.Schema.OBJECT_COLLECTION) {
                        extractObjectCollection(object, peerBuild);
                        if (extractLiveHr) {
                            for (var qty : object.children(4)) {
                                HeartRateReading hr = extractHeartRate(qty);
                                if (hr != null
                                        && (newestHr == null
                                                || hr.sampleTimestampMs() > newestHr.sampleTimestampMs())) {
                                    newestHr = hr;
                                    newestHrSpeculative = changeSpeculative;
                                }
                            }
                        }
                    }
                } catch (IllegalArgumentException ignored) {
                    // Unsupported/opaque object; skip safely without failing other objects.
                } finally { wipe(data); }
            }
        }
        return newestHr == null ? null : new ExtractedHeartRate(newestHr, newestHrSpeculative);
    }

    private static long validHeartRateTimestampMs(double refSec, long maxAllowedTsMs) {
        if (!Double.isFinite(refSec)) return -1L;
        double rawMs = (refSec + APPLE_EPOCH_OFFSET_SEC) * 1000.0;
        if (!Double.isFinite(rawMs) || rawMs <= 0.0 || rawMs > (double) maxAllowedTsMs) {
            return -1L;
        }
        long tsMs = Math.round(rawMs);
        return (tsMs > 0L && tsMs <= maxAllowedTsMs) ? tsMs : -1L;
    }

    private static HeartRateReading extractHeartRate(NativeHealthChangesCodec.Node qty) {
        var samples = qty.children(1);
        if (samples.isEmpty()) return null;
        var header = NativeHealthObjectCodec.header(samples.get(0));
        if (!header.structurallyComplete()
                || !Long.valueOf(NativeHealthTypeCatalog.CODE_HEART_RATE).equals(header.dataType())) {
            return null;
        }
        long maxAllowedTsMs = System.currentTimeMillis() + MAX_FUTURE_HR_SKEW_MS;
        var series = qty.children(12);
        if (!series.isEmpty()) {
            HeartRateReading bestSeries = null;
            for (int i = series.size() - 1; i >= 0; i--) {
                var datum = series.get(i);
                Double v = datum.doubleValue(2);
                if (v == null || !Double.isFinite(v) || v <= 0.0) continue;
                double candidateBpm = v <= 10.0 ? v * 60.0 : v;
                if (!Double.isFinite(candidateBpm) || candidateBpm < 20.0 || candidateBpm > 250.0) continue;
                Double dEnd = datum.doubleValue(1);
                double datumTsSec = dEnd != null ? dEnd : header.endReferenceSeconds();
                long datumTsMs = validHeartRateTimestampMs(datumTsSec, maxAllowedTsMs);
                if (datumTsMs <= 0L) continue;
                if (bestSeries == null || datumTsMs > bestSeries.sampleTimestampMs()) {
                    bestSeries = new HeartRateReading(candidateBpm, datumTsMs);
                }
            }
            if (bestSeries != null) {
                return bestSeries;
            }
        }
        double bpm = Double.NaN;
        Double canonical = qty.doubleValue(2);
        if (canonical != null && Double.isFinite(canonical) && canonical > 0.0) {
            bpm = canonical <= 10.0 ? canonical * 60.0 : canonical;
        } else {
            Double orig = qty.doubleValue(3);
            String unit = qty.string(4);
            if (orig != null && Double.isFinite(orig) && orig > 0.0) {
                bpm = "count/s".equals(unit) ? orig * 60.0 : orig;
            }
        }
        if (!Double.isFinite(bpm) || bpm < 20.0 || bpm > 250.0) return null;
        long tsMs = validHeartRateTimestampMs(header.endReferenceSeconds(), maxAllowedTsMs);
        if (tsMs <= 0L) return null;
        return new HeartRateReading(bpm, tsMs);
    }

    private void extractObjectCollection(NativeHealthChangesCodec.Node object, String peerBuild) {
        for (var qty : object.children(4)) {
            extractQuantity(qty, peerBuild);
        }
        for (var cat : object.children(3)) {
            extractCategory(cat, peerBuild);
        }
        for (var workout : object.children(5)) {
            extractWorkout(workout, peerBuild);
        }
        for (int i = 0; i < object.byteCount(7); i++) {
            byte[] raw = object.bytesAt(7, i);
            try {
                extractActivityCache(raw, peerBuild);
            } finally { wipe(raw); }
        }
        for (int i = 0; i < object.byteCount(10); i++) {
            byte[] raw = object.bytesAt(10, i);
            try {
                extractRoute(raw, peerBuild);
            } finally { wipe(raw); }
        }
        for (int i = 0; i < object.byteCount(22); i++) {
            byte[] raw = object.bytesAt(22, i);
            try {
                extractEcg(raw, peerBuild);
            } finally { wipe(raw); }
        }
        for (var del : object.children(9)) {
            extractDeleted(del);
        }
        cacheDirty = true;
    }

    private void extractQuantity(NativeHealthChangesCodec.Node qty, String peerBuild) {
        var samples = qty.children(1);
        if (samples.isEmpty()) return;
        var header = NativeHealthObjectCodec.header(samples.get(0));
        if (!header.structurallyComplete()) return;
        var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
        if (def == null || !def.quantity()) return;

        Double canonical = qty.doubleValue(2);
        Double originalVal = qty.doubleValue(3);
        String originalUnit = qty.string(4);
        if ((canonical == null || !Double.isFinite(canonical))
                && (originalVal == null || !Double.isFinite(originalVal))) {
            var series = qty.children(12);
            if (!series.isEmpty()) {
                boolean cumulative = "HKCumulativeQuantitySample".equals(def.sampleClass());
                if (cumulative) {
                    double sum = 0.0;
                    boolean any = false;
                    for (var datum : series) {
                        Double v = datum.doubleValue(2);
                        if (v != null && Double.isFinite(v)) {
                            sum += v;
                            any = true;
                        }
                    }
                    if (any) canonical = sum;
                } else {
                    for (int i = series.size() - 1; i >= 0; i--) {
                        Double v = series.get(i).doubleValue(2);
                        if (v != null && Double.isFinite(v)) {
                            canonical = v;
                            break;
                        }
                    }
                }
            }
        }
        if ((canonical == null || !Double.isFinite(canonical))
                && (originalVal == null || !Double.isFinite(originalVal))) {
            return;
        }
        sampleDeduplicator.addQuantity(
                header.uuid(), header.dataType(),
                header.startReferenceSeconds(), header.endReferenceSeconds(),
                canonical, originalVal, originalUnit);
    }

    private void extractCategory(NativeHealthChangesCodec.Node cat, String peerBuild) {
        var samples = cat.children(1);
        if (samples.isEmpty()) return;
        var header = NativeHealthObjectCodec.header(samples.get(0));
        if (!header.structurallyComplete()) return;
        var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
        if (def == null || !def.category()) return;
        Long catVal = cat.int64(2);
        if (catVal == null) return;
        sampleDeduplicator.addCategory(
                header.uuid(), header.dataType(),
                header.startReferenceSeconds(), header.endReferenceSeconds(),
                catVal);
    }

    private void extractWorkout(NativeHealthChangesCodec.Node workout, String peerBuild) {
        try {
            var summary = NativeHealthWorkoutCatalog.summarize(workout);
            var header = summary.sample();
            if (header == null || !header.structurallyComplete()) return;
            var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
            if (def == null || !def.workout()) return;
            sampleDeduplicator.addWorkout(
                    header.uuid(), header.dataType(),
                    header.startReferenceSeconds(), header.endReferenceSeconds(),
                    summary.activityType(), summary.activityLabel(),
                    summary.durationSeconds(), summary.totalEnergyBurnedKcal(),
                    summary.totalDistanceMeters(), summary.totalBasalEnergyBurnedKcal(),
                    summary.totalSwimmingStrokeCount(), summary.totalFlightsClimbed());
        } catch (IllegalArgumentException ignored) {
            // Invalid workout payload; skip safely.
        }
    }

    private void extractActivityCache(byte[] raw, String peerBuild) {
        var cache = NativeHealthActivityCacheCodec.decode(raw);
        if (cache == null || cache.sample() == null || !cache.sample().structurallyComplete()) return;
        var header = cache.sample();
        var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
        if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE) return;
        activityCacheSamples++;
        sampleDeduplicator.addActivityCache(
                header.uuid(), header.dataType(),
                header.startReferenceSeconds(), header.endReferenceSeconds(),
                cache.dateIso(),
                cache.energyBurnedKcal(), cache.energyBurnedGoalKcal(),
                cache.briskMinutes(), cache.briskMinutesGoal(),
                cache.activeHours(), cache.activeHoursGoal(),
                cache.moveMinutes(), cache.moveMinutesGoal(),
                cache.stepCount(), cache.walkingAndRunningDistanceMeters(),
                cache.flightsClimbed(), cache.paused());
    }

    private void extractRoute(byte[] raw, String peerBuild) {
        var series = NativeHealthLocationSeriesCodec.decode(raw);
        if (series == null || series.sample() == null || !series.sample().structurallyComplete()) return;
        var header = series.sample();
        var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
        if (def == null || def.code() != NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE) return;
        routeSamplesCount++;
        sampleDeduplicator.addRoute(
                header.uuid(), header.dataType(),
                header.startReferenceSeconds(), header.endReferenceSeconds(),
                series.totalPoints(), series.elevationGainMeters(),
                series.minAltitudeMeters(), series.maxAltitudeMeters(), series.points());
    }

    private void extractEcg(byte[] raw, String peerBuild) {
        var ecg = NativeHealthEcgCodec.decode(raw);
        if (ecg == null || ecg.sample() == null || !ecg.sample().structurallyComplete()) return;
        var header = ecg.sample();
        var def = NativeHealthTypeCatalog.lookup(peerBuild, header.dataType());
        if (def == null || def.code() != NativeHealthTypeCatalog.CODE_ECG) return;
        ecgSamplesCount++;
        sampleDeduplicator.addEcg(
                header.uuid(), header.dataType(),
                header.startReferenceSeconds(), header.endReferenceSeconds(),
                ecg.classificationCode(), ecg.classificationLabel(),
                ecg.averageHeartRateBpm(), ecg.symptomsStatus(),
                ecg.samplingFrequencyHz(), ecg.totalVoltageSamples(),
                ecg.waveformPreviewUv());
    }

    private void extractDeleted(NativeHealthChangesCodec.Node del) {
        var samples = del.children(1);
        if (samples.isEmpty()) return;
        var header = NativeHealthObjectCodec.header(samples.get(0));
        if (!header.deletionStructurallyComplete()) return;
        sampleDeduplicator.addDeleted(header.uuid(), header.dataType());
        tombstoneTypeMap.put(header.uuid(), header.dataType());
    }

    private void flushCacheQuietly(boolean force) {
        if (!cacheDirty || pairId == null || pairId.isBlank()) return;
        long nowMs = System.currentTimeMillis();
        if (!force && (nowMs - lastCacheSaveMs) < CACHE_SAVE_DEBOUNCE_MS) return;
        try {
            HealthSampleDeduplicator.Result dedup = sampleDeduplicator.finish();
            List<HealthDesktopSampleCache.TombstoneEntry> tombs = new ArrayList<>(tombstoneTypeMap.size());
            for (Map.Entry<UUID, Long> e : tombstoneTypeMap.entrySet()) {
                tombs.add(new HealthDesktopSampleCache.TombstoneEntry(e.getKey(), e.getValue()));
            }
            HealthDesktopSampleCache.State state = new HealthDesktopSampleCache.State(
                    pairId, product, build, restorePhase, changesPhase, nowMs,
                    batteryPercentage, batteryCharging, batteryUpdatedAtMs,
                    inboundFrames, decodedObjects, quantitySamples, categorySamples,
                    workoutSamples, activityCacheSamples, ecgSamplesCount, routeSamplesCount,
                    deletedSamples, unknownFields,
                    dedup.quantities(), dedup.categories(), dedup.workouts(),
                    dedup.activityCaches(), dedup.ecgSamples(), dedup.routes(), tombs
            );
            HealthDesktopSampleCache.save(cacheFile, state, Instant.ofEpochMilli(nowMs));
            cacheDirty = false;
            lastCacheSaveMs = nowMs;
        } catch (IOException ignored) { }
    }

    private void writeSnapshotQuietly() {
        try {
            ZoneId zone = ZoneId.systemDefault();
            Instant now = Instant.now();
            HealthSampleDeduplicator.Result dedup = sampleDeduplicator.finish();
            HealthDashboardProjector.Snapshot dashboard =
                    HealthDashboardProjector.project(dedup, build, zone, now);
            HealthSleepAggregator.SleepSessionSummary sleep = dashboard.sleep();
            boolean live = currentEpoch != null && peerEpoch != null && registryObservation != null;

            StringBuilder sb = new StringBuilder(4096);
            sb.append('{');
            sb.append("\"schemaVersion\":").append(HealthDashboardProjector.SCHEMA_VERSION);
            sb.append(",\"updatedAtMs\":").append(now.toEpochMilli());
            sb.append(",\"pairId\":");
            HealthDashboardJsonCodec.appendJsonString(sb, pairId);
            sb.append(",\"live\":").append(live);
            sb.append(",\"product\":");
            HealthDashboardJsonCodec.appendJsonString(sb, product);
            sb.append(",\"build\":");
            HealthDashboardJsonCodec.appendJsonString(sb, build);
            sb.append(",\"restorePhase\":");
            HealthDashboardJsonCodec.appendJsonString(sb, restorePhase);
            sb.append(",\"changesPhase\":");
            HealthDashboardJsonCodec.appendJsonString(sb, changesPhase);
            sb.append(",\"lastEvent\":");
            HealthDashboardJsonCodec.appendJsonString(sb, lastEvent);
            sb.append(",\"healthHistoryStatus\":");
            HealthDashboardJsonCodec.appendJsonString(sb, historyStatus);
            sb.append(",\"liveHeartRateActive\":").append(live && liveHeartRateActive);
            sb.append(",\"liveHeartRateBpm\":");
            if (live && liveHeartRateBpm != null && Double.isFinite(liveHeartRateBpm)) {
                HealthDashboardJsonCodec.appendDouble(sb, liveHeartRateBpm);
            } else {
                sb.append("null");
            }
            sb.append(",\"liveHeartRateTimestampMs\":")
                    .append(live && liveHeartRateTimestampMs != null ? liveHeartRateTimestampMs : "null");
            sb.append(",\"liveHeartRateReceivedAtMs\":")
                    .append(live && liveHeartRateReceivedAtMs != null ? liveHeartRateReceivedAtMs : "null");
            sb.append(",\"liveHeartRateSpeculative\":").append(live && liveHeartRateSpeculative);
            sb.append(",\"watchWorkoutTriggerStatus\":");
            HealthDashboardJsonCodec.appendJsonString(sb, live ? watchWorkoutTriggerStatus : "IDLE");
            sb.append(",\"healthSyncCompletedAtMs\":").append(healthSyncCompletedAtMs);
            sb.append(",\"inboundFrames\":").append(inboundFrames);
            sb.append(",\"decodedObjects\":").append(decodedObjects);
            sb.append(",\"quantitySamples\":").append(quantitySamples);
            sb.append(",\"categorySamples\":").append(categorySamples);
            sb.append(",\"workoutSamples\":").append(workoutSamples);
            sb.append(",\"activityCacheSamples\":").append(activityCacheSamples);
            sb.append(",\"ecgSamples\":").append(ecgSamplesCount);
            sb.append(",\"routeSamples\":").append(routeSamplesCount);
            sb.append(",\"deletedSamples\":").append(deletedSamples);
            sb.append(",\"unknownFields\":").append(unknownFields);
            sb.append(",\"deduplication\":{")
                    .append("\"uniqueSamples\":").append(dedup.uniqueActiveSamples())
                    .append(",\"storedRowDuplicates\":").append(dedup.storedRowDuplicates())
                    .append(",\"sleepRowDuplicates\":").append(dedup.sleepRowDuplicates())
                    .append(",\"tombstones\":").append(dedup.tombstones())
                    .append(",\"tombstoneSleepRows\":").append(dedup.tombstoneSleepRows())
                    .append(",\"retiredStoredSamples\":").append(dedup.retiredStoredSamples())
                    .append(",\"retiredSleepSamples\":").append(dedup.retiredSleepSamples())
                    .append('}');

            sb.append(",\"sleep\":");
            if (sleep.sleepPresent()) {
                sb.append('{')
                        .append("\"present\":true")
                        .append(",\"sessionStartMs\":").append(sleep.sessionStartMs())
                        .append(",\"sessionEndMs\":").append(sleep.sessionEndMs())
                        .append(",\"asleepMinutes\":").append(sleep.asleepMinutes())
                        .append(",\"awakeMinutes\":").append(sleep.awakeMinutes())
                        .append(",\"coreMinutes\":").append(sleep.coreMinutes())
                        .append(",\"deepMinutes\":").append(sleep.deepMinutes())
                        .append(",\"remMinutes\":").append(sleep.remMinutes())
                        .append(",\"unspecifiedMinutes\":").append(sleep.asleepUnspecifiedMinutes())
                        .append(",\"inBedPresent\":").append(sleep.inBedPresent())
                        .append(",\"inBedMinutes\":").append(sleep.inBedMinutes() == null ? "null" : sleep.inBedMinutes())
                        .append(",\"windowMinutes\":").append(sleep.windowMinutes())
                        .append(",\"maskedUnionMinutes\":").append(sleep.maskedUnionMinutes())
                        .append(",\"uncoveredMinutes\":").append(sleep.uncoveredMinutes())
                        .append(",\"overlapMinutes\":").append(sleep.overlapMinutes())
                        .append(",\"sleepDayBoundaryHour\":").append(sleep.sleepDayBoundaryHour())
                        .append(",\"wakeDate\":");
                HealthDashboardJsonCodec.appendJsonString(sb, sleep.wakeDateIso());
                sb.append(",\"boundaryStartDate\":");
                HealthDashboardJsonCodec.appendJsonString(sb, sleep.boundaryStartDateIso());
                sb.append(",\"stageRuns\":{");
                boolean firstRun = true;
                for (var run : HealthSleepAggregator.stageRunsByName(sleep).entrySet()) {
                    if (!firstRun) sb.append(',');
                    firstRun = false;
                    HealthDashboardJsonCodec.appendJsonString(sb, run.getKey());
                    sb.append(':').append(run.getValue());
                }
                sb.append("},\"segments\":[");
                List<HealthSleepAggregator.StageSegment> segs = sleep.segments();
                for (int i = 0; i < segs.size(); i++) {
                    if (i > 0) sb.append(',');
                    var seg = segs.get(i);
                    sb.append("{\"stage\":").append(seg.stageCode())
                            .append(",\"startMs\":").append(seg.startMs())
                            .append(",\"endMs\":").append(seg.endMs())
                            .append('}');
                }
                sb.append("]}");
            } else {
                sb.append("{\"present\":false}");
            }

            sb.append(",\"battery\":");
            if (batteryPercentage != null || batteryCharging != null) {
                sb.append('{')
                        .append("\"percentage\":").append(batteryPercentage == null ? "null" : batteryPercentage)
                        .append(",\"charging\":").append(batteryCharging == null ? "null" : batteryCharging)
                        .append(",\"updatedAtMs\":").append(batteryUpdatedAtMs)
                        .append('}');
            } else {
                sb.append("null");
            }

            sb.append(",\"todayTotals\":{");
            boolean firstTot = true;
            for (var entry : dashboard.meta().todayTotals().entrySet()) {
                if (!firstTot) sb.append(',');
                firstTot = false;
                var tot = entry.getValue();
                HealthDashboardJsonCodec.appendJsonString(sb, entry.getKey());
                sb.append(":{\"value\":").append(String.format(Locale.ROOT, "%.2f", tot.total()))
                        .append(",\"unit\":");
                HealthDashboardJsonCodec.appendJsonString(sb, tot.unit());
                sb.append(",\"samples\":").append(tot.sampleCount()).append('}');
            }
            sb.append('}');

            sb.append(",\"metrics\":{");
            boolean first = true;
            for (var entry : dashboard.meta().latestMetrics().entrySet()) {
                if (!first) sb.append(',');
                first = false;
                var m = entry.getValue();
                HealthDashboardJsonCodec.appendJsonString(sb, m.identifier());
                sb.append(":{\"value\":").append(String.format(Locale.ROOT, "%.2f", m.value()))
                        .append(",\"unit\":");
                HealthDashboardJsonCodec.appendJsonString(sb, m.unit());
                sb.append(",\"timestampMs\":").append(m.timestampMs()).append('}');
            }
            sb.append('}');

            sb.append(",\"categories\":{");
            boolean firstCat = true;
            for (var entry : dashboard.meta().latestCategories().entrySet()) {
                if (!firstCat) sb.append(',');
                firstCat = false;
                var c = entry.getValue();
                HealthDashboardJsonCodec.appendJsonString(sb, c.identifier());
                sb.append(":{\"value\":").append(c.value())
                        .append(",\"timestampMs\":").append(c.timestampMs()).append('}');
            }
            sb.append('}');

            sb.append(",\"dashboard\":").append(HealthDashboardJsonCodec.encode(dashboard));
            sb.append("}\n");

            HealthDesktopSampleCache.writePrivateAtomic(
                    snapshotFile, sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
    }

    private static String safeReason(String msg) {
        if (msg == null) return "";
        String clean = msg.replaceAll("[^A-Za-z0-9 _.:/\\-]", "");
        return clean.length() > 64 ? clean.substring(0, 64) : clean;
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }

    @Override
    public void close() {
        ProtocolHost.setHealthCommandHandler(null);
        try {
            if (!executor.isShutdown()) {
                try {
                    executor.submit(() -> {
                        boolean hadActiveSession = liveHeartRateActive
                                || !"IDLE".equals(watchWorkoutTriggerStatus)
                                || currentEpoch != null;
                        cancelScheduledTasks();
                        continuationHopsRemaining = 0;
                        resetLiveSessionFields();
                        currentEpoch = null;
                        peerEpoch = null;
                        registryObservation = null;
                        flushCacheQuietly(true);
                        if (hadActiveSession) {
                            writeSnapshotQuietly();
                        }
                    });
                } catch (RejectedExecutionException ignored) {
                    // Concurrent close() already initiated shutdown.
                }
                executor.shutdown();
                if (!executor.awaitTermination(500L, TimeUnit.MILLISECONDS)) {
                    executor.shutdownNow();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
