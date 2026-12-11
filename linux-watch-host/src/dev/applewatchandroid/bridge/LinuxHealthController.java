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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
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

    private String pairId;
    private UUID currentEpoch;
    private UUID peerEpoch;
    private HealthRegistryObservationCodec.Observation registryObservation;
    private ScheduledFuture<?> periodicTask;
    private ScheduledFuture<?> continuationTask;
    private ScheduledFuture<?> restoreDeadlineTask;
    private volatile long restoreTimeoutMs = DEFAULT_RESTORE_TIMEOUT_MS;
    private int continuationHopsRemaining;
    private long lastPullAtMs;
    private String product;
    private String build;
    private String restorePhase = "NONE";
    private String changesPhase = "NONE";
    private String lastEvent = "INIT";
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
        ProtocolHost.setHealthPullHandler(this::triggerPull);

        boolean restored = hydrateFromCacheAtStartup();
        if (restored || !Files.exists(snapshotFile, LinkOption.NOFOLLOW_LINKS)) {
            writeSnapshotQuietly();
        }
    }

    private boolean hydrateFromCacheAtStartup() {
        try {
            HealthContext ctx = readContext();
            this.pairId = ctx.pair().toString();
            this.build = ctx.peerBuild();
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

    void triggerPull() {
        if (!executor.isShutdown()) {
            executor.execute(() -> pullNow(true));
        }
    }

    void onTransportDown() {
        if (executor.isShutdown()) return;
        executor.execute(() -> {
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
            continuationHopsRemaining = 0;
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
            executor.execute(() -> onPeerIdentity(encoded));
            return true;
        }
        if (line.startsWith(HealthRegistryObservationCodec.PREFIX)) {
            String encoded = line.substring(HealthRegistryObservationCodec.PREFIX.length());
            executor.execute(() -> onRegistryObservation(encoded));
            return true;
        }
        if (line.startsWith(HealthDataEventCodec.PREFIX)) {
            String encoded = line.substring(HealthDataEventCodec.PREFIX.length());
            executor.execute(() -> onHealthData(encoded));
            return true;
        }
        if (line.startsWith(HealthOutboundIpcCodec.STATUS_PREFIX)) {
            String encoded = line.substring(HealthOutboundIpcCodec.STATUS_PREFIX.length());
            executor.execute(() -> onSendStatus(encoded));
            return true;
        }
        if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
            String encoded = line.substring(BridgeApplicationEventCodec.PREFIX.length());
            executor.execute(() -> onAppEvent(encoded));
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
        if (periodicTask != null || stop.get()) return;
        periodicTask = executor.scheduleWithFixedDelay(
                () -> pullNow(false),
                PERIODIC_PULL_MINUTES,
                PERIODIC_PULL_MINUTES,
                TimeUnit.MINUTES);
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
                sendChangesPull(ctx, profile, false);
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
            if (queued && !executor.isShutdown()) {
                final HealthContext deadlineCtx = ctx;
                final UUID deadlineEpoch = prepared.epoch();
                final UUID deadlineMsg = prepared.message();
                final long delayMs = Math.max(1L, prepared.deadline() - BridgeClock.elapsedRealtime());
                restoreDeadlineTask = executor.schedule(() -> {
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

    private void sendChangesPull(HealthContext ctx, HealthSyncStateStore.State profile, boolean isContinuation) {
        byte[] peerKey = null, plaintext = null, encrypted = null;
        try {
            if (stop.get() || currentEpoch == null || peerEpoch == null || registryObservation == null) return;
            if (!currentEpoch.equals(peerEpoch) || !currentEpoch.equals(registryObservation.epoch())) return;
            long now = System.currentTimeMillis();
            if (!isContinuation && (now - lastPullAtMs) < MIN_PULL_GAP_MS) return;
            peerKey = peerStore.read(ctx.pair, ctx.local, ctx.peer);
            if (peerKey == null) return;
            Map<Long, Long> anchors = anchorStore.read(ctx.pair, ctx.local, ctx.peer);
            long deadline = BridgeClock.elapsedRealtime() + restoreTimeoutMs;
            var prepared = new HealthChangesSessionStore.State(
                    ctx.pair, ctx.local, ctx.peer, profile.identity(),
                    UUID.randomUUID(), UUID.randomUUID(), currentEpoch,
                    now / 1000.0 - APPLE_EPOCH_OFFSET_SEC,
                    deadline, HealthChangesSessionStore.Phase.PREPARED, null, 0);
            lastPullAtMs = now;
            changesPhase = prepared.phase().name();
            int statusCode = isContinuation
                    ? NativeHealthInitialChangesCodec.STATUS_CONTINUE
                    : NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED;
            plaintext = NativeHealthInitialChangesCodec.encodeWithAnchors(prepared, anchors, statusCode);
            encrypted = identityStore.encryptHealthData(plaintext, peerKey);
            var header = new HealthOutboundIpcCodec.Header(
                    ctx.pair, ctx.local, ctx.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            var outgoing = new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encrypted, true, null, header);
            boolean queued = ProtocolHost.offerOutbound(outbound, outgoing);
            lastEvent = queued
                    ? (isContinuation ? "CHANGES_CONT_QUEUED" : "CHANGES_QUEUED")
                    : "CHANGES_QUEUE_FULL";
            ProtocolHost.log("LINUX HEALTH Changes pull queued=" + queued
                    + " anchors=" + anchors.size() + " cont=" + isContinuation);
            writeSnapshotQuietly();
        } catch (Exception e) {
            lastEvent = "CHANGES_ERR:" + e.getClass().getSimpleName() + ":" + safeReason(e.getMessage());
            ProtocolHost.log("LINUX HEALTH Changes pull unavailable: " + e.getClass().getSimpleName());
            writeSnapshotQuietly();
        } finally { wipe(peerKey); wipe(plaintext); wipe(encrypted); }
    }

    private void scheduleContinuationPull() {
        if (stop.get() || executor.isShutdown() || continuationHopsRemaining <= 0) return;
        if (continuationTask != null) {
            continuationTask.cancel(false);
        }
        continuationTask = executor.schedule(() -> {
            continuationTask = null;
            if (stop.get() || continuationHopsRemaining <= 0) return;
            continuationHopsRemaining--;
            try {
                var ctx = readContext();
                var profile = syncStore.read(ctx.pair, ctx.local, ctx.peer);
                if (profile != null && profile.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                    sendChangesPull(ctx, profile, true);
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
            if (encoded.length() > ((HealthDataEventCodec.MAX_FRAME + 2) / 3) * 4) return;
            frameBytes = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
            var ctx = readContext();
            pairId = ctx.pair().toString();
            if (build == null) build = ctx.peerBuild();
            try (var event = HealthDataEventCodec.decode(frameBytes)) {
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
                    lastEvent = "FRAME:" + NativeHealthSyncCodec.messageName(nativeFrame.messageId) + ":resp=" + nativeFrame.response;
                    Integer observedProtoVer = null;
                    if (nativeFrame.messageId == 1 || nativeFrame.messageId == 2 || nativeFrame.messageId == 7) {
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
                                    cacheDirty = true;
                                    ProtocolHost.log("LINUX HEALTH Restore response phase=" + restorePhase
                                            + " status=" + header.status() + " protoVer=" + identity.version());
                                    if (state.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                                        ensurePeriodicPullScheduled();
                                        continuationHopsRemaining = MAX_CONTINUATION_HOPS;
                                        sendChangesPull(ctx, state, false);
                                    }
                                }
                            }
                            try (var changes = envelope.changeSet(); var status = envelope.status()) {
                                if (changes != null) {
                                    extractChanges(changes, build != null ? build : ctx.peerBuild);
                                    boolean anchorsAdvanced = nativeFrame.messageId != 7
                                            && anchorStore.advanceFromChangeSet(
                                                    ctx.pair, ctx.local, ctx.peer, changes);
                                    if (anchorsAdvanced && continuationHopsRemaining > 0) {
                                        scheduleContinuationPull();
                                    }
                                }
                                if (status != null && nativeFrame.messageId == 2 && nativeFrame.response
                                        && NativeHealthInitialChangesCodec.statusOnly(envelope)) {
                                    if (continuationTask != null) {
                                        continuationTask.cancel(false);
                                        continuationTask = null;
                                    }
                                    continuationHopsRemaining = 0;
                                    changesPhase = "REMOTE_STATUS";
                                    cacheDirty = true;
                                }
                            }
                        }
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

    /** Package-private test hook to flush queued executor work synchronously. */
    void awaitIdleForTest() {
        try {
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Health controller executor did not settle", e);
        }
    }

    private void extractChanges(NativeHealthChangesCodec.Node changeSet, String peerBuild) {
        for (var change : changeSet.children(1)) {
            var schema = NativeHealthObjectCodec.schemaFor(change);
            if (schema == null) continue;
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
                    }
                } catch (IllegalArgumentException ignored) {
                    // Unsupported/opaque object; skip safely without failing other objects.
                } finally { wipe(data); }
            }
        }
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
        ProtocolHost.setHealthPullHandler(null);
        if (periodicTask != null) periodicTask.cancel(false);
        if (continuationTask != null) continuationTask.cancel(false);
        if (restoreDeadlineTask != null) restoreDeadlineTask.cancel(false);
        try {
            if (!executor.isShutdown()) {
                executor.submit(() -> flushCacheQuietly(true));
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
