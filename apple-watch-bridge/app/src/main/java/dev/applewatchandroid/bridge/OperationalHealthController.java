package dev.applewatchandroid.bridge;

import android.util.Base64;
import java.io.BufferedWriter;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

/**
 * Owns Health inbox, identity binding, coalesced observation projection, periodic background sync,
 * low-latency live Heart Rate streaming, and remote Watch PPG workout wakeup for one operational session.
 */
final class OperationalHealthController implements AutoCloseable {
    private static final double APPLE_EPOCH_OFFSET_SECONDS = 978307200.0;
    private static final long MIN_MANUAL_PULL_GAP_MS = 10_000L;
    private static final long PERIODIC_PULL_INTERVAL_MS = 5L * 60L * 1000L;
    private static final long LIVE_HR_POLL_INTERVAL_MS = 3_000L;
    private static final long LIVE_HR_MAX_DURATION_MS = 3L * 60L * 1000L;
    private static final int MAX_PULL_CONTINUATION_HOPS = 6;
    private static final int INBOX_RECOVERY_KEEP_MAX = 96;

    enum PullOutcome { QUEUED, RATE_LIMITED, UNAVAILABLE }

    private final OperationalSessionAccess host;
    private final HealthObservationQueue healthObservationQueue = new HealthObservationQueue(12);

    private record HealthReadScope(HealthContext context, NativeHealthSyncCodec.Identity identity) { }
    private record HeartRateReading(double bpm, long sampleTimestampMs) { }

    private HealthReadScope lastHealthReadScope;
    private volatile HealthRegistryObservationCodec.Observation healthRegistryObservation;
    private UUID healthPeerEpoch;

    String observedProductType() {
        HealthRegistryObservationCodec.Observation obs = healthRegistryObservation;
        return obs == null ? null : obs.product();
    }
    private volatile long lastManualPullElapsedMs = -MIN_MANUAL_PULL_GAP_MS;
    private volatile long lastLivePullElapsedMs = 0L;
    private volatile int pullContinuationHopsRemaining = 0;
    private final HealthHistoryBackfill historyBackfill;
    private volatile String historyStatus = "IDLE";
    private int historyHopsRemaining;
    private volatile long historyWindowEnd;
    private volatile UUID historyEpoch;
    private final Runnable historyPullTask = () -> runHistoryPull(false);
    private final Runnable historyContinuationTask = () -> runHistoryPull(true);
    private volatile boolean liveHeartRateActive = false;
    private volatile long liveHeartRateExpiresAtElapsedMs = 0L;
    private volatile boolean periodicPullScheduled = false;
    private final HealthProjectionThrottle.Scheduler projectionScheduler = new HealthProjectionThrottle.Scheduler();
    private final Runnable coalescedProjectionTask = this::runCoalescedProjection;
    private volatile HealthReadScope pendingProjectionScope = null;
    private volatile UUID pendingProjectionEpoch = null;

    private final Runnable periodicPullTask = new Runnable() {
        @Override
        public void run() {
            periodicPullScheduled = false;
            if (host.stopping() || !host.connected() || host.epoch() == null) return;
            if (!liveHeartRateActive) {
                // A stalled old range must never replace the ordinary incremental cadence.
                if (submitChangesPull(false, false, NativeHealthInitialChangesCodec.PRIORITY_DEFAULT)) {
                    historyEpoch = null;
                    host.handler().removeCallbacks(historyContinuationTask);
                }
                if ("PENDING".equals(historyStatus)) {
                    host.handler().removeCallbacks(historyPullTask);
                    host.handler().postDelayed(historyPullTask, MIN_MANUAL_PULL_GAP_MS);
                }
            }
            schedulePeriodicPull();
        }
    };

    private final Runnable liveHeartRatePollTask = new Runnable() {
        @Override
        public void run() {
            if (!liveHeartRateActive || host.stopping() || !host.connected() || host.epoch() == null) {
                stopLiveHeartRate();
                return;
            }
            long now = BridgeClock.elapsedRealtime();
            if (now >= liveHeartRateExpiresAtElapsedMs) {
                log("HEALTH live heart-rate monitor window elapsed; returning to background sync.");
                stopLiveHeartRate();
                return;
            }
            if ((now - lastLivePullElapsedMs) >= LIVE_HR_POLL_INTERVAL_MS - 250L) {
                submitChangesPull(false, true, NativeHealthInitialChangesCodec.PRIORITY_URGENT);
            }
            host.handler().postDelayed(this, LIVE_HR_POLL_INTERVAL_MS);
        }
    };

    OperationalHealthController(OperationalSessionAccess host) {
        this.host = host;
        historyBackfill = new HealthHistoryBackfill(new java.io.File(host.context().getFilesDir(),
                "health-history-cursor").toPath());
    }

    void handleHealthData(String encoded) {
        byte[] bytes = null;
        try {
            if (!host.connected() || host.epoch() == null || host.pairing() == null
                    || encoded.length() > ((HealthDataEventCodec.MAX_FRAME + 2) / 3) * 4) {
                throw new IllegalArgumentException("Health Data outside operational epoch");
            }
            bytes = Base64.decode(encoded, Base64.NO_WRAP);
            try (var event = HealthDataEventCodec.decode(bytes)) {
                var journal = new HealthInboundJournal(
                        new java.io.File(host.context().getFilesDir(), "health-inbox").toPath(),
                        UUID.fromString(host.pairing()));
                var outcome = journal.stage(event, host.epoch());
                if (outcome == HealthInboundJournal.Outcome.FULL) {
                    int pruned = journal.pruneOldest(INBOX_RECOVERY_KEEP_MAX);
                    if (pruned > 0) {
                        log("HEALTH DATA inbox recovered: pruned=" + pruned + " old staged records.");
                        outcome = journal.stage(event, host.epoch());
                    }
                }
                log("HEALTH DATA inbox: " + outcome + "; encryptedBytes=" + event.encryptedSize()
                        + "; payload logged=false.");
                if (outcome == HealthInboundJournal.Outcome.STAGED_ENCRYPTED
                        || outcome == HealthInboundJournal.Outcome.DUPLICATE) {
                    inspectHealthData(event, null, journal);
                }
            }
        } catch (Exception failure) {
            log("HEALTH DATA inbox rejected; no reply/anchors; payload logged=false.");
        } finally { wipe(bytes); }
    }

    private HealthPeerIdentityStore healthPeerStore() {
        return new HealthPeerIdentityStore(new java.io.File(host.context().getFilesDir(), "health-peer-identity").toPath());
    }
    private HealthSyncStateStore healthSyncStore() {
        return new HealthSyncStateStore(new java.io.File(host.context().getFilesDir(), "health-sync-state").toPath());
    }
    private HealthChangesSessionStore healthChangesStore() {
        return new HealthChangesSessionStore(new java.io.File(host.context().getFilesDir(), "health-changes-state").toPath());
    }
    private HealthSyncAnchorStore healthAnchorStore() {
        return new HealthSyncAnchorStore(new java.io.File(host.context().getFilesDir(), "health-sync-anchors").toPath());
    }

    String historyStatus() { return historyStatus; }

    private void historyStatus(String status) {
        if (status.equals(historyStatus)) return;
        historyStatus = status;
        CompanionSessionState.healthExportChanged();
    }

    PullOutcome requestHistoryBackfill() {
        try {
            if (!host.connected() || host.epoch() == null || host.stopping()) return PullOutcome.UNAVAILABLE;
            var context = healthContext();
            var live = healthAnchorStore().read(context.pair, context.local, context.peer);
            if (!historyBackfill.start(context.pair, context.local, context.peer, live)) {
                return requestHealthPullStatus();
            }
            historyStatus("PENDING");
            host.handler().removeCallbacks(historyPullTask);
            host.handler().postDelayed(historyPullTask, MIN_MANUAL_PULL_GAP_MS);
            return PullOutcome.QUEUED;
        } catch (Exception unavailable) {
            return PullOutcome.UNAVAILABLE;
        }
    }

    private boolean runHistoryPull(boolean continuation) {
        if (liveHeartRateActive || host.stopping() || !host.connected() || host.epoch() == null) return false;
        long now = BridgeClock.elapsedRealtime();
        if (!continuation && historyEpoch != null && now < historyWindowEnd) return false;
        try {
            var context = healthContext();
            if (!historyBackfill.active(context.pair, context.local, context.peer)) return false;
            historyStatus("PENDING");
            if (!continuation) historyHopsRemaining = MAX_PULL_CONTINUATION_HOPS;
            if (!submitChangesPull(continuation, false, NativeHealthInitialChangesCodec.PRIORITY_DEFAULT, true))
                return false;
            historyWindowEnd = now + 60_000L;
            historyEpoch = host.epoch();
            return true;
        } catch (Exception unavailable) {
            return false;
        }
    }

    /** Rate-limited on-demand incremental Health Changes pull using persisted per-entity anchors. */
    PullOutcome requestHealthPullStatus() {
        if (host.stopping() || !host.connected() || host.input() == null || host.epoch() == null
                || !host.epoch().equals(healthPeerEpoch) || healthRegistryObservation == null
                || !host.epoch().equals(healthRegistryObservation.epoch())) {
            return PullOutcome.UNAVAILABLE;
        }
        long nowElapsed = BridgeClock.elapsedRealtime();
        if ((nowElapsed - lastManualPullElapsedMs) < MIN_MANUAL_PULL_GAP_MS) {
            return PullOutcome.RATE_LIMITED;
        }
        historyEpoch = null;
        host.handler().removeCallbacks(historyContinuationTask);
        pullContinuationHopsRemaining = MAX_PULL_CONTINUATION_HOPS;
        return submitChangesPull(false, false, NativeHealthInitialChangesCodec.PRIORITY_URGENT)
                ? PullOutcome.QUEUED
                : PullOutcome.UNAVAILABLE;
    }

    boolean requestHealthPull() {
        return requestHealthPullStatus() == PullOutcome.QUEUED;
    }

    /**
     * Activates low-latency live Heart Rate monitoring (immediate urgent NanoSync pull +
     * 3-second incremental polling + instant speculative push forwarding) for up to 3 minutes.
     */
    boolean startLiveHeartRate() {
        HealthRegistryObservationCodec.Observation obs = healthRegistryObservation;
        if (host.stopping() || !host.connected() || host.input() == null || host.epoch() == null
                || !host.epoch().equals(healthPeerEpoch) || obs == null
                || !host.epoch().equals(obs.epoch())) {
            return false;
        }
        historyEpoch = null;
        host.handler().removeCallbacks(historyContinuationTask);
        liveHeartRateActive = true;
        liveHeartRateExpiresAtElapsedMs = BridgeClock.elapsedRealtime() + LIVE_HR_MAX_DURATION_MS;
        BridgeIpcDispatcher.getInstance().setLiveHeartRateMonitorActive(true);
        host.handler().removeCallbacks(liveHeartRatePollTask);
        pullContinuationHopsRemaining = MAX_PULL_CONTINUATION_HOPS;
        submitChangesPull(false, true, NativeHealthInitialChangesCodec.PRIORITY_URGENT);
        host.handler().postDelayed(liveHeartRatePollTask, LIVE_HR_POLL_INTERVAL_MS);
        log("HEALTH live heart-rate monitor started (3s urgent cadence + speculative fast-path).");
        return true;
    }

    boolean stopLiveHeartRate() {
        boolean wasActive = liveHeartRateActive;
        liveHeartRateActive = false;
        liveHeartRateExpiresAtElapsedMs = 0L;
        host.handler().removeCallbacks(liveHeartRatePollTask);
        BridgeIpcDispatcher.getInstance().setLiveHeartRateMonitorActive(false);
        if (wasActive) {
            host.handler().removeCallbacks(historyPullTask);
            host.handler().postDelayed(historyPullTask, MIN_MANUAL_PULL_GAP_MS);
            log("HEALTH live heart-rate monitor stopped.");
        }
        return true;
    }

    /**
     * Sends Apple's native watchOS 26.2 NanoSync Message ID 8 ({@code HDCodableStartWorkoutAppRequest})
     * over {@code com.apple.private.alloy.health.sync.classc} to wake continuous optical PPG sampling
     * on Apple Watch, and simultaneously activates live Heart Rate monitoring.
     */
    boolean triggerHeartRateMeasurement() {
        byte[] peer = null, plaintext = null, encrypted = null, frame = null;
        try {
            if (host.stopping() || !host.connected() || host.input() == null || host.epoch() == null
                    || !host.epoch().equals(healthPeerEpoch)) {
                return false;
            }
            var context = healthContext();
            peer = savedHealthPeerKey();
            if (peer == null) return false;
            UUID requestId = UUID.randomUUID();
            long deadline = BridgeClock.elapsedRealtime() + 30_000L;
            plaintext = NativeHealthStartWorkoutCodec.encodeHeartRateWakeupRequest(requestId);
            encrypted = host.identities().encryptHealthData(plaintext, peer);
            var header = new HealthOutboundIpcCodec.Header(
                    context.pair, context.local, context.peer, host.epoch(), requestId, deadline);
            try (var request = new HealthOutboundIpcCodec.Request(header, encrypted)) {
                frame = HealthOutboundIpcCodec.encode(request);
            }
            final byte[] outgoing = frame;
            final int plainBytes = plaintext.length;
            final int encBytes = encrypted.length;
            final UUID expectedEpoch = host.epoch();
            final BufferedWriter session = host.input();
            BridgeIpcDispatcher.getInstance().setWatchWorkoutTriggerStatus("SENT");
            // Queue StartWorkoutApp first so it does not collide with an immediate Changes pull on the Watch's NanoSync queue.
            host.commands().execute(() -> {
                try {
                    synchronized (session) {
                        if (host.stopping() || !host.connected() || host.input() != session
                                || !expectedEpoch.equals(host.epoch())
                                || BridgeClock.elapsedRealtime() >= deadline) {
                            throw new IOException("Health workout trigger epoch ended");
                        }
                        session.write(HealthOutboundIpcCodec.PREFIX);
                        session.write(Base64.encodeToString(outgoing, Base64.NO_WRAP));
                        session.write('\n');
                        session.flush();
                    }
                    log("HEALTH StartWorkoutApp (msgId=8, workoutPlan, plain=" + plainBytes
                            + ", enc=" + encBytes + ") wakeup submitted to Apple Watch.");
                } catch (Exception failure) {
                    BridgeIpcDispatcher.getInstance().setWatchWorkoutTriggerStatus("FAILED");
                    log("HEALTH StartWorkoutApp send failed.");
                } finally { wipe(outgoing); }
            });
            // Activate live HR polling cleanly right after wakeup without saturating the initial roundtrip.
            liveHeartRateActive = true;
            liveHeartRateExpiresAtElapsedMs = BridgeClock.elapsedRealtime() + LIVE_HR_MAX_DURATION_MS;
            BridgeIpcDispatcher.getInstance().setLiveHeartRateMonitorActive(true);
            host.handler().removeCallbacks(liveHeartRatePollTask);
            host.handler().postDelayed(liveHeartRatePollTask, 1_500L);
            frame = null;
            return true;
        } catch (Exception unavailable) {
            BridgeIpcDispatcher.getInstance().setWatchWorkoutTriggerStatus("FAILED");
            log("HEALTH StartWorkoutApp unavailable: " + unavailable.getClass().getSimpleName());
            return false;
        } finally { wipe(peer); wipe(plaintext); wipe(encrypted); wipe(frame); }
    }

    private void schedulePeriodicPull() {
        if (periodicPullScheduled || host.stopping() || !host.connected()) return;
        periodicPullScheduled = true;
        host.handler().postDelayed(periodicPullTask, PERIODIC_PULL_INTERVAL_MS);
    }

    private boolean submitChangesPull(boolean isContinuation, boolean isLiveMonitor, int priority) {
        return submitChangesPull(isContinuation, isLiveMonitor, priority, false);
    }

    private boolean submitChangesPull(boolean isContinuation, boolean isLiveMonitor, int priority, boolean history) {
        byte[] peer = null, plaintext = null, encrypted = null, frame = null;
        try {
            if (host.stopping() || !host.connected() || host.input() == null || host.epoch() == null
                    || !host.epoch().equals(healthPeerEpoch) || healthRegistryObservation == null
                    || !host.epoch().equals(healthRegistryObservation.epoch())) {
                return false;
            }
            long nowElapsed = BridgeClock.elapsedRealtime();
            if (!isContinuation && !isLiveMonitor
                    && (nowElapsed - lastManualPullElapsedMs) < MIN_MANUAL_PULL_GAP_MS) {
                return false;
            }
            var context = healthContext();
            var profile = healthSyncStore().read(context.pair, context.local, context.peer);
            if (profile == null || profile.phase() != HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                if (isContinuation || history) return false;
                boolean started = beginInitialHealthRestore(true);
                if (started) {
                    lastManualPullElapsedMs = nowElapsed;
                    lastLivePullElapsedMs = nowElapsed;
                }
                return started;
            }
            peer = savedHealthPeerKey();
            if (peer == null) return false;
            var anchors = history ? historyBackfill.anchors(context.pair, context.local, context.peer)
                    : healthAnchorStore().read(context.pair, context.local, context.peer);
            long deadline = nowElapsed + 60_000L;
            var prepared = new HealthChangesSessionStore.State(
                    context.pair, context.local, context.peer, profile.identity(),
                    UUID.randomUUID(), UUID.randomUUID(), host.epoch(),
                    System.currentTimeMillis() / 1000.0 - APPLE_EPOCH_OFFSET_SECONDS,
                    deadline, HealthChangesSessionStore.Phase.PREPARED, null, 0);
            int statusCode = isContinuation
                    ? NativeHealthInitialChangesCodec.STATUS_CONTINUE
                    : NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED;
            plaintext = NativeHealthInitialChangesCodec.encodeWithAnchors(prepared, anchors, statusCode, priority);
            encrypted = host.identities().encryptHealthData(plaintext, peer);
            var header = new HealthOutboundIpcCodec.Header(
                    context.pair, context.local, context.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            try (var request = new HealthOutboundIpcCodec.Request(header, encrypted)) {
                frame = HealthOutboundIpcCodec.encode(request);
            }
            if (!isLiveMonitor) {
                lastManualPullElapsedMs = nowElapsed;
            }
            lastLivePullElapsedMs = nowElapsed;
            final byte[] outgoing = frame;
            final int anchorCount = anchors.size();
            final UUID expectedEpoch = prepared.epoch();
            final BufferedWriter session = host.input();
            host.commands().execute(() -> {
                try {
                    synchronized (session) {
                        if (host.stopping() || !host.connected() || host.input() != session
                                || !expectedEpoch.equals(host.epoch())
                                || BridgeClock.elapsedRealtime() >= deadline) {
                            throw new IOException("Health pull epoch ended");
                        }
                        session.write(HealthOutboundIpcCodec.PREFIX);
                        session.write(Base64.encodeToString(outgoing, Base64.NO_WRAP));
                        session.write('\n');
                        session.flush();
                    }
                    log("HEALTH Changes pull submitted; anchors=" + anchorCount
                            + " cont=" + isContinuation + " live=" + isLiveMonitor + " history=" + history
                            + " prio=" + priority + "; values/UUIDs logged=false.");
                } catch (Exception failure) {
                    log("HEALTH Changes pull send failed; identities/inbox retained.");
                } finally { wipe(outgoing); }
            });
            frame = null;
            return true;
        } catch (Exception unavailable) {
            log("HEALTH Changes pull unavailable; identities/inbox retained.");
            return false;
        } finally { wipe(peer); wipe(plaintext); wipe(encrypted); wipe(frame); }
    }

    void handleHealthRegistryObservation(String encoded) {
        byte[] frame = null;
        java.nio.file.Path temporary = null;
        try {
            if (!host.connected() || host.epoch() == null
                    || encoded.length() > (HealthRegistryObservationCodec.MAX_FRAME + 2) / 3 * 4)
                throw new IllegalArgumentException();
            frame = Base64.decode(encoded, Base64.NO_WRAP);
            var observation = HealthRegistryObservationCodec.decode(frame);
            var owner = healthContext();
            observation.requireContext(owner.pair, host.epoch(), owner.local, owner.peer);
            var directory = new java.io.File(host.context().getFilesDir(), "health-registry-observation").toPath();
            java.nio.file.Files.createDirectories(directory);
            temporary = java.nio.file.Files.createTempFile(directory, "registry-", ".tmp");
            try (var channel = java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE)) {
                var buffer = java.nio.ByteBuffer.wrap(frame);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            DurableFileIo.atomicMove(temporary, directory.resolve(owner.pair + ".public"), true);
            temporary = null;
            DurableFileIo.syncDirectory(directory);
            log("HEALTH registry observation retained: product=" + observation.product() + " build=" + observation.build()
                    + " nativePairingPresent=" + (observation.nativePairing() != null) + "; no Health identity adopted.");
            healthRegistryObservation = observation;
            beginInitialHealthRestore();
        } catch (Exception invalid) {
            log("HEALTH registry observation rejected; existing identities retained.");
        } finally {
            wipe(frame);
            if (temporary != null) try { java.nio.file.Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }

    record HealthContext(UUID pair, UUID local, UUID peer, String peerBuild) { }

    HealthContext healthContext(PairingSessionRecord record) {
        OperationalSessionPolicy.requireMatchingActivatedPair(record, host.pairing());
        String localIds = record.localIdsDeviceUuid();
        String peerIds = record.peerIdsDeviceId();
        if (localIds == null || localIds.isBlank() || peerIds == null || peerIds.isBlank()) {
            throw new IllegalStateException("Health endpoint IDS identity unavailable");
        }
        return new HealthContext(UUID.fromString(host.pairing()), UUID.fromString(localIds),
                UUID.fromString(peerIds), record.peerBuildVersion());
    }

    private HealthContext healthContext() throws Exception {
        PairingSessionRecord record = host.identities().readRecord();
        try { return healthContext(record); } finally { record.destroy(); }
    }

    private boolean beginInitialHealthRestore() {
        return beginInitialHealthRestore(false);
    }

    private boolean beginInitialHealthRestore(boolean allowSameEpochRetry) {
        byte[] peer = null, plaintext = null, encrypted = null, frame = null;
        HealthContext owner = null;
        HealthSyncStateStore.State prepared = null;
        try {
            if (host.stopping() || !host.connected() || host.epoch() == null || host.input() == null) return false;
            PairingSessionRecord record = host.identities().readRecord();
            try {
                owner = healthContext(record);
                var store = healthSyncStore();
                var observed = healthRegistryObservation;
                if (observed == null || !observed.epoch().equals(host.epoch()) || !host.epoch().equals(healthPeerEpoch)) {
                    log("HEALTH initial Restore held: fresh registry model not available; existing data retained.");
                    return false;
                }
                var binding = NativeHealthRegistryBinding.bind(owner.pair, host.epoch(), owner.local, owner.peer, observed,
                        UUID.fromString(record.nrUuid()), record.peerBuildVersion());
                peer = savedHealthPeerKey();
                if (peer == null) return false;
                var existing = store.initialize(owner.pair, owner.local, owner.peer, binding.registry(),
                        binding.product(), binding.build(), UUID::randomUUID);
                if (existing.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                    schedulePeriodicPull();
                    host.handler().removeCallbacks(historyPullTask);
                    host.handler().postDelayed(historyPullTask, MIN_MANUAL_PULL_GAP_MS);
                    HealthConnectExport.reconnect(host.context(), new HealthConnectExport.Scope(
                            owner.pair, owner.local, owner.peer, existing.identity(), owner.peerBuild));
                    // Publish existing DB snapshot immediately on reconnect so the Health tab is never blank,
                    // then run either the initial Changes session or a fresh anchor-based incremental pull.
                    scheduleProjection(new HealthReadScope(owner, existing.identity()), host.epoch());
                    if (beginInitialHealthChanges(owner, existing)) {
                        return true;
                    }
                    pullContinuationHopsRemaining = MAX_PULL_CONTINUATION_HOPS;
                    return submitChangesPull(false, true, NativeHealthInitialChangesCodec.PRIORITY_DEFAULT);
                }
                boolean sameEpoch = existing.epoch() != null && existing.epoch().equals(host.epoch());
                if (sameEpoch && (!allowSameEpochRetry || existing.pending())) return false;
                long deadline = BridgeClock.elapsedRealtime() + 60_000L;
                prepared = sameEpoch
                        ? store.prepareRetry(owner.pair, owner.local, owner.peer, host.epoch(), deadline,
                                UUID.randomUUID(), UUID.randomUUID())
                        : store.prepare(owner.pair, owner.local, owner.peer, host.epoch(), deadline,
                                UUID.randomUUID(), UUID.randomUUID());
            } finally { record.destroy(); }
            plaintext = NativeHealthInitialRestoreCodec.encode(prepared);
            encrypted = host.identities().encryptHealthData(plaintext, peer);
            var header = new HealthOutboundIpcCodec.Header(
                    owner.pair, owner.local, owner.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            try (var request = new HealthOutboundIpcCodec.Request(header, encrypted)) {
                frame = HealthOutboundIpcCodec.encode(request);
            }
            final byte[] outgoing = frame;
            final HealthContext context = owner;
            final HealthSyncStateStore.State state = prepared;
            final BufferedWriter session = host.input();
            host.commands().execute(() -> {
                try {
                    synchronized (session) {
                        if (host.stopping() || !host.connected() || host.input() != session
                                || !state.epoch().equals(host.epoch())
                                || BridgeClock.elapsedRealtime() >= state.deadline())
                            throw new IOException("Health epoch ended");
                        session.write(HealthOutboundIpcCodec.PREFIX);
                        session.write(Base64.encodeToString(outgoing, Base64.NO_WRAP));
                        session.write('\n');
                        session.flush();
                    }
                    log("HEALTH initial Restore submitted: native empty-profile Finished/sequence1; remote result pending.");
                } catch (Exception failure) { failHealthSend(context, state); }
                finally { wipe(outgoing); }
            });
            frame = null;
            host.handler().postDelayed(() -> {
                try {
                    var expired = healthSyncStore().expire(context.pair, context.local, context.peer,
                            state.epoch(), state.message(), BridgeClock.elapsedRealtime());
                    if (expired.phase() == HealthSyncStateStore.Phase.EXPIRED)
                        log("HEALTH native Restore response deadline expired; manual Sync may retry.");
                } catch (Exception unavailable) { log("HEALTH deadline state unavailable."); }
            }, Math.max(1, state.deadline() - BridgeClock.elapsedRealtime()));
            return true;
        } catch (Exception failure) {
            if (owner != null && prepared != null) failHealthSend(owner, prepared);
            log("HEALTH initial Restore unavailable: profile/key/store/epoch mismatch.");
            return false;
        } finally { wipe(peer); wipe(plaintext); wipe(encrypted); wipe(frame); }
    }

    private void failHealthSend(HealthContext context, HealthSyncStateStore.State state) {
        try {
            healthSyncStore().receipt(context.pair, context.local, context.peer,
                    new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.UNKNOWN));
        } catch (Exception failure) { log("HEALTH send state storage unavailable."); }
    }

    /** Invoked only after fresh registry/key binding and accepted Restore; encrypted inbox precedes inspection. */
    private boolean beginInitialHealthChanges(HealthContext context, HealthSyncStateStore.State profile) {
        byte[] peer = null, plaintext = null, encrypted = null, frame = null;
        HealthChangesSessionStore.State prepared = null;
        try {
            if (host.stopping() || !host.connected() || host.input() == null || host.epoch() == null
                    || !host.epoch().equals(healthPeerEpoch) || healthRegistryObservation == null
                    || !host.epoch().equals(healthRegistryObservation.epoch())) return false;
            var store = healthChangesStore();
            if (store.read(context.pair, context.local, context.peer, profile.identity()) != null) return false;
            peer = savedHealthPeerKey();
            if (peer == null) return false;
            prepared = store.prepare(profile, host.epoch(), UUID.randomUUID(), UUID.randomUUID(),
                    System.currentTimeMillis() / 1000.0 - APPLE_EPOCH_OFFSET_SECONDS,
                    BridgeClock.elapsedRealtime() + 60_000);
            plaintext = NativeHealthInitialChangesCodec.encode(prepared);
            encrypted = host.identities().encryptHealthData(plaintext, peer);
            var header = new HealthOutboundIpcCodec.Header(
                    context.pair, context.local, context.peer, prepared.epoch(), prepared.message(), prepared.deadline());
            try (var request = new HealthOutboundIpcCodec.Request(header, encrypted)) {
                frame = HealthOutboundIpcCodec.encode(request);
            }
            final byte[] outgoing = frame;
            final var state = prepared;
            final BufferedWriter session = host.input();
            host.commands().execute(() -> {
                try {
                    synchronized (session) {
                        if (host.stopping() || !host.connected() || host.input() != session
                                || !state.epoch().equals(host.epoch())
                                || BridgeClock.elapsedRealtime() >= state.deadline())
                            throw new IOException("Health Changes epoch ended");
                        session.write(HealthOutboundIpcCodec.PREFIX);
                        session.write(Base64.encodeToString(outgoing, Base64.NO_WRAP));
                        session.write('\n');
                        session.flush();
                    }
                    log("HEALTH initial Changes submitted: native outgoing Finished2/ChangesRequested4.");
                } catch (Exception failure) { failHealthChangesSend(profile, state); }
                finally { wipe(outgoing); }
            });
            frame = null;
            host.handler().postDelayed(() -> {
                try {
                    var ended = healthChangesStore().end(profile, state.epoch(), state.message(),
                            BridgeClock.elapsedRealtime(), false);
                    if (ended != null && ended.phase() == HealthChangesSessionStore.Phase.EXPIRED)
                        log("HEALTH Changes native status deadline expired.");
                } catch (Exception failure) { log("HEALTH Changes deadline state unavailable."); }
            }, Math.max(1, state.deadline() - BridgeClock.elapsedRealtime()));
            return true;
        } catch (Exception failure) {
            if (prepared != null) failHealthChangesSend(profile, prepared);
            log("HEALTH initial Changes unavailable; native Restore/identities/inbox retained.");
            return false;
        } finally { wipe(peer); wipe(plaintext); wipe(encrypted); wipe(frame); }
    }

    private void failHealthChangesSend(HealthSyncStateStore.State profile, HealthChangesSessionStore.State state) {
        try {
            healthChangesStore().receipt(profile,
                    new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.UNKNOWN));
        } catch (Exception failure) { log("HEALTH Changes send state unavailable."); }
    }

    void handleHealthSendStatus(String encoded) {
        byte[] bytes = null;
        try {
            if (encoded.length() > 128) throw new IllegalArgumentException();
            bytes = Base64.decode(encoded, Base64.NO_WRAP);
            var context = healthContext();
            var receipt = BridgeCommandCodec.decodeStatus(bytes);
            var state = healthSyncStore().receipt(context.pair, context.local, context.peer, receipt);
            var changes = healthChangesStore().receipt(state, receipt);
            log("HEALTH send receipt=" + receipt.stage() + " restore=" + state.phase()
                    + " changes=" + (changes == null ? "NONE" : changes.phase()) + ".");
        } catch (Exception failure) {
            log("HEALTH send receipt rejected; state/result unconfirmed.");
        } finally { wipe(bytes); }
    }

    void disconnectHealthSession() {
        if (host.identities() == null || host.epoch() == null || host.pairing() == null) return;
        try {
            var context = healthContext();
            var state = healthSyncStore().disconnected(context.pair, context.local, context.peer, host.epoch());
            if (state != null) {
                healthChangesStore().end(state, host.epoch(), null, BridgeClock.elapsedRealtime(), true);
            }
        } catch (Exception failure) {
            log("HEALTH disconnect state unavailable; no identity reset.");
        }
    }

    private void observeHealthRestoreResponse(HealthDataEventCodec.Event event, NativeHealthSyncCodec.Identity identity,
                                              NativeHealthRestoreCodec.Header header) throws Exception {
        var context = healthContext();
        if (!context.pair.equals(event.pair)) throw new IllegalArgumentException("Foreign Health response");
        var state = healthSyncStore().response(context.pair, context.local, context.peer, event.epoch, event.responseTo,
                BridgeClock.elapsedRealtime(), identity, header);
        log("HEALTH native Restore response inspected: session=" + state.phase() + ".");
        if (state.phase() == HealthSyncStateStore.Phase.REMOTE_FINISHED) {
            host.handler().post(this::beginInitialHealthRestore);
        }
    }

    byte[] savedHealthPeerKey() throws Exception {
        PairingSessionRecord record = host.identities().readRecord();
        try {
            OperationalSessionPolicy.requireMatchingActivatedPair(record, host.pairing());
            String localIds = record.localIdsDeviceUuid();
            String peerIds = record.peerIdsDeviceId();
            if (localIds == null || localIds.isBlank() || peerIds == null || peerIds.isBlank()) {
                return null;
            }
            return healthPeerStore().read(UUID.fromString(host.pairing()),
                    UUID.fromString(localIds), UUID.fromString(peerIds));
        } finally { record.destroy(); }
    }

    void handleHealthPeerIdentity(String encoded) {
        byte[] bytes = null;
        try {
            if (!host.connected() || host.epoch() == null || host.pairing() == null
                    || encoded.length() > ((HealthPeerIdentityCodec.MAX_FRAME + 2) / 3) * 4) {
                throw new IllegalArgumentException("Health peer outside operational epoch");
            }
            bytes = Base64.decode(encoded, Base64.NO_WRAP);
            try (var identity = HealthPeerIdentityCodec.decode(bytes)) {
                PairingSessionRecord record = host.identities().readRecord();
                try {
                    OperationalSessionPolicy.requireMatchingActivatedPair(record, host.pairing());
                    String localIds = record.localIdsDeviceUuid();
                    String peerIds = record.peerIdsDeviceId();
                    if (localIds == null || localIds.isBlank() || peerIds == null || peerIds.isBlank()) {
                        throw new IllegalStateException("Health endpoint IDS identity unavailable");
                    }
                    healthPeerStore().store(identity, UUID.fromString(host.pairing()), host.epoch(),
                            UUID.fromString(localIds), UUID.fromString(peerIds));
                    healthPeerEpoch = identity.epoch;
                } finally { record.destroy(); }
            }
            log("HEALTH PEER saved: verified public Class-A identity bound to activated pair.");
            replayHealthInbox();
            beginInitialHealthRestore();
        } catch (Exception rejected) {
            log("HEALTH PEER rejected: epoch/pair/installation/key mismatch or storage failure.");
        } finally { wipe(bytes); }
    }

    void replayHealthInbox() {
        byte[] key = null;
        try {
            if (!host.connected() || host.epoch() == null || host.pairing() == null) return;
            key = savedHealthPeerKey();
            if (key == null) {
                log("HEALTH inbox replay deferred: verified peer key unavailable.");
                return;
            }
            final byte[] verified = key;
            var journal = new HealthInboundJournal(
                    new java.io.File(host.context().getFilesDir(), "health-inbox").toPath(),
                    UUID.fromString(host.pairing()));
            int count = journal.replay(event -> inspectHealthData(event, verified, journal));
            log("HEALTH inbox replay inspected=" + count + ".");
        } catch (Exception failure) {
            log("HEALTH inbox replay stopped: invalid record/key/storage.");
        } finally { wipe(key); }
    }

    private void inspectHealthData(HealthDataEventCodec.Event event, byte[] replayKey, HealthInboundJournal journal) {
        byte[] encrypted = event.encrypted(), peer = event.peerKey(), plaintext = null;
        try {
            if (peer == null) peer = replayKey == null ? savedHealthPeerKey() : replayKey.clone();
            if (peer == null) {
                log("HEALTH NATIVE deferred: verified peer key unavailable.");
                return;
            }
            plaintext = host.identities().decryptHealthData(encrypted, peer);
            try (var nativeFrame = NativeHealthSyncCodec.decodePlaintext(plaintext, event.responseTo != null)) {
                String envelopeSummary = "different native PB schema";
                boolean hasObjectWork = false;
                if (nativeFrame.messageId == NativeHealthStartWorkoutCodec.MESSAGE_ID_START_WORKOUT_APP
                        && nativeFrame.response) {
                    byte[] pb = nativeFrame.protobuf();
                    try {
                        var resp = NativeHealthStartWorkoutCodec.decodeResponse(pb);
                        envelopeSummary = resp.toString();
                        String statusStr = resp.success()
                                ? "STARTED"
                                : (resp.errorCode() != null ? "FAILED:" + resp.errorCode() : "FAILED");
                        BridgeIpcDispatcher.getInstance().setWatchWorkoutTriggerStatus(statusStr);
                    } finally { wipe(pb); }
                    if (journal != null) journal.evictProcessed(event.messageId);
                } else if (nativeFrame.messageId == 1 || nativeFrame.messageId == 2 || nativeFrame.messageId == 7) {
                    boolean isSpeculativeMsg = nativeFrame.messageId == 7;
                    try (var envelope = nativeFrame.envelope()) {
                        envelope.requireIdentity();
                        envelopeSummary = "version=" + envelope.version + " changeSetBytes=" + envelope.size(7)
                                + " statusBytes=" + envelope.size(8) + " restorePresent=" + envelope.has(9)
                                + " syncIdentityPresent=" + envelope.has(11);
                        try (var changes = envelope.changeSet(); var status = envelope.status()) {
                            if (changes != null) {
                                int objects = 0, requiredAnchors = 0;
                                HeartRateReading newestHr = null;
                                boolean newestHrSpeculative = isSpeculativeMsg;
                                for (var change : changes.children(1)) {
                                    objects += change.byteCount(4);
                                    requiredAnchors += change.children(5).size();
                                    boolean changeSpeculative = isSpeculativeMsg || Boolean.TRUE.equals(change.bool(6));
                                    HeartRateReading hr = inspectHealthObjectsAndExtractLiveHr(
                                            change, event.epoch.equals(host.epoch()));
                                    if (hr != null && (newestHr == null || hr.sampleTimestampMs() > newestHr.sampleTimestampMs())) {
                                        newestHr = hr;
                                        newestHrSpeculative = changeSpeculative;
                                    }
                                }
                                // Low-latency fast-path: publish live HR to Flutter BEFORE SQLite persistence finishes.
                                if (newestHr != null && replayKey == null && event.epoch.equals(host.epoch())) {
                                    BridgeIpcDispatcher.getInstance().observeLiveHeartRate(
                                            event.pair, event.epoch, newestHr.bpm(),
                                            newestHr.sampleTimestampMs(), newestHrSpeculative);
                                }
                                envelopeSummary += " changes=" + changes.children(1).size()
                                        + " objectDataCount=" + objects
                                        + " requiredAnchors=" + requiredAnchors
                                        + " changeSetStatus=" + changes.int32(5);
                                if (!changes.children(1).isEmpty()) {
                                    hasObjectWork = true;
                                    observeHealthPage(event, new NativeHealthIncomingPolicy.Message(
                                            event.pair, event.epoch, nativeFrame.messageId, nativeFrame.response,
                                            envelope.requireIdentity(), envelope.has(7), envelope.has(8)),
                                            changes, journal, replayKey == null);
                                }
                            }
                            if (status != null) {
                                envelopeSummary += " syncStatus=" + status.int32(1)
                                        + " reportedAnchors=" + status.children(2).size();
                                if (nativeFrame.messageId == 2 && nativeFrame.response
                                        && NativeHealthInitialChangesCodec.statusOnly(envelope)) {
                                    pullContinuationHopsRemaining = 0;
                                    var context = healthContext();
                                    if (!context.pair.equals(event.pair))
                                        throw new IllegalArgumentException("Foreign Health Changes response");
                                    var profile = healthSyncStore().read(context.pair, context.local, context.peer);
                                    if (profile != null) {
                                        var observed = healthChangesStore().response(
                                                profile, event.epoch, event.responseTo,
                                                BridgeClock.elapsedRealtime(), envelope.requireIdentity(), status);
                                        envelopeSummary += " initialChanges=" + (observed == null ? "NONE" : observed.phase());
                                    }
                                    if (replayKey == null) {
                                        if (event.epoch.equals(historyEpoch)
                                                && BridgeClock.elapsedRealtime() < historyWindowEnd
                                                && historyBackfill.complete(context.pair, context.local, context.peer)) {
                                            historyEpoch = null;
                                            host.handler().removeCallbacks(historyContinuationTask);
                                            host.handler().removeCallbacks(historyPullTask);
                                            historyStatus("COMPLETE");
                                        }
                                        BridgeIpcDispatcher.getInstance().markHealthSyncCompleted();
                                        healthObservationQueue.submit(new byte[0],
                                                ignored -> HealthConnectExport.syncCompleted(host.context()));
                                    }
                                }
                            }
                        }
                        try (var restore = envelope.restore()) {
                            if (restore != null) {
                                var header = NativeHealthRestoreCodec.requireHeader(restore);
                                envelopeSummary += " restoreStatus=" + header.status()
                                        + " obliteratedIdentities=" + header.obliterated().size();
                                if (nativeFrame.messageId == 1 && nativeFrame.response) {
                                    observeHealthRestoreResponse(event, envelope.requireIdentity(), header);
                                }
                            }
                        }
                    }
                    if (!hasObjectWork && journal != null) {
                        journal.evictProcessed(event.messageId);
                    }
                } else if (nativeFrame.messageId == 3 || (nativeFrame.messageId == 4 && !nativeFrame.response)) {
                    try (var authorization = nativeFrame.authorization()) {
                        byte[] app = authorization.bytes(1), request = authorization.bytes(2);
                        try {
                            envelopeSummary += " authorizationSchema=" + authorization.schema
                                    + " appBytes=" + (app == null ? -1 : app.length)
                                    + " requestIdBytes=" + (request == null ? -1 : request.length);
                        } finally { wipe(app); wipe(request); }
                    }
                    if (journal != null) journal.evictProcessed(event.messageId);
                }
                log("HEALTH NATIVE verified sender/decrypted: id=" + nativeFrame.messageId
                        + " name=" + NativeHealthSyncCodec.messageName(nativeFrame.messageId)
                        + " response=" + nativeFrame.response + " " + envelopeSummary + ".");
            }
        } catch (Exception unsupportedOrInvalid) {
            log("HEALTH NATIVE not decoded: encrypted inbox retained; unsupported/invalid/key-unavailable.");
        } finally { wipe(encrypted); wipe(peer); wipe(plaintext); }
    }

    private void observeHealthPage(HealthDataEventCodec.Event event, NativeHealthIncomingPolicy.Message message,
                                   NativeHealthChangesCodec.Node changes, HealthInboundJournal journal, boolean fresh) {
        byte[] bytes = changes.original();
        UUID pair = event.pair, epoch = event.epoch, messageId = event.messageId;
        try {
            if (!healthObservationQueue.submit(bytes, owned -> {
                try (var page = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE_SET, owned)) {
                    boolean inserted = false;
                    for (var change : page.children(1)) {
                        if (change.byteCount(4) == 0) continue;
                        int count = persistHealthObjects(pair, epoch, message, change);
                        if (count < 0) return;
                        inserted |= count > 0;
                    }
                    var context = healthContext();
                    if (!context.pair.equals(pair)) return;
                    if (inserted) HealthConnectExport.recordsChanged(host.context(), new HealthConnectExport.Scope(
                            pair, context.local, context.peer, message.identity(), context.peerBuild));
                    boolean advanced = message.messageId() != 7 && healthAnchorStore().advanceFromChangeSet(
                            pair, context.local, context.peer, page);
                    var progress = fresh && message.messageId() != 7 && epoch.equals(historyEpoch)
                            && BridgeClock.elapsedRealtime() < historyWindowEnd
                            ? historyBackfill.advance(pair, context.local, context.peer, page)
                            : HealthHistoryBackfill.Progress.NONE;
                    if (journal != null) journal.evictProcessed(messageId);
                    if (fresh) host.handler().post(() -> continueAfterPage(epoch, advanced, progress));
                } catch (Exception invalid) {
                    log("HEALTH observation page held; encrypted inbox retained.");
                }
            })) {
                log("HEALTH observation queue full/closed; encrypted inbox retained.");
            }
        } finally { wipe(bytes); }
    }

    private void continueAfterPage(UUID epoch, boolean advanced, HealthHistoryBackfill.Progress progress) {
        if (!epoch.equals(host.epoch()) || host.stopping()) return;
        if (epoch.equals(historyEpoch) && BridgeClock.elapsedRealtime() < historyWindowEnd) {
            if (progress == HealthHistoryBackfill.Progress.COMPLETE) {
                historyEpoch = null;
                host.handler().removeCallbacks(historyContinuationTask);
                historyStatus("COMPLETE");
                HealthConnectExport.syncCompleted(host.context());
            } else if (progress == HealthHistoryBackfill.Progress.ADVANCED && historyHopsRemaining > 0
                    && !host.handler().hasCallbacks(historyContinuationTask)) {
                historyHopsRemaining--;
                host.handler().postDelayed(historyContinuationTask, 600L);
            }
            return;
        }
        if (advanced && pullContinuationHopsRemaining > 0) {
            pullContinuationHopsRemaining--;
            int priority = liveHeartRateActive ? NativeHealthInitialChangesCodec.PRIORITY_URGENT
                    : NativeHealthInitialChangesCodec.PRIORITY_DEFAULT;
            host.handler().postDelayed(() -> {
                if (epoch.equals(host.epoch()) && (historyEpoch == null
                        || BridgeClock.elapsedRealtime() >= historyWindowEnd))
                    submitChangesPull(true, liveHeartRateActive, priority);
            }, 350L);
        }
    }

    private int persistHealthObjects(UUID pair, UUID epoch, NativeHealthIncomingPolicy.Message message,
                                         NativeHealthChangesCodec.Node change) {
        try {
            var context = healthContext();
            if (!context.pair.equals(pair)) throw new IllegalArgumentException("Foreign Health observation");
            var identity = message.identity();
            var database = new HealthObservationDatabase(host.context());
            var result = database.observe(context.pair, context.local, context.peer, identity, change);
            var profile = healthSyncStore().read(context.pair, context.local, context.peer);
            var preflight = NativeHealthIncomingPolicy.inspect(new NativeHealthIncomingPolicy.Context(
                    context.pair, context.local, context.peer, host.epoch(), context.peerBuild), profile, message);
            var plan = preflight.eligible()
                    ? NativeHealthReceivePolicy.prepare(change, context.peerBuild, null, entity -> null)
                    : null;
            if (plan != null && plan.outcome() == NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION
                    && Boolean.TRUE.equals(change.bool(6))
                    && (plan.entity() == NativeHealthReceivePolicy.Entity.DEFAULTS
                        || plan.entity() == NativeHealthReceivePolicy.Entity.PROTECTED_DEFAULTS)) {
                try {
                    var defaults = new HealthDefaultsDatabase(host.context());
                    defaults.mirror(context.pair, context.local, context.peer, identity, context.peerBuild, change, () -> {
                        if (!host.connected() || !epoch.equals(host.epoch()) || !context.equals(healthContext())) return false;
                        var current = healthSyncStore().read(context.pair, context.local, context.peer);
                        return NativeHealthIncomingPolicy.inspect(new NativeHealthIncomingPolicy.Context(
                                context.pair, context.local, context.peer, host.epoch(), context.peerBuild),
                                current, message).eligible();
                    });
                } catch (Exception held) {
                    log("HEALTH defaults mirror held/rolled back.");
                }
            }
            log("HEALTH encrypted observations: inserted=" + result.inserted() + " duplicate=" + result.duplicate()
                    + " uniqueQuantity=" + result.uniqueQuantity() + " uniqueCategory=" + result.uniqueCategory()
                    + " totalVariants=" + result.variants() + ".");
            var readScope = new HealthReadScope(context, identity);
            if (result.inserted() > 0 || !readScope.equals(lastHealthReadScope)) {
                scheduleProjection(readScope, epoch);
            }
            return result.inserted();
        } catch (Exception unavailableOrUnsupported) {
            StackTraceElement[] trace = unavailableOrUnsupported.getStackTrace();
            String location = trace.length == 0
                    ? "unknown"
                    : trace[0].getClassName() + "." + trace[0].getMethodName() + ":" + trace[0].getLineNumber();
            log("HEALTH encrypted observations held; errorType=" + unavailableOrUnsupported.getClass().getSimpleName()
                    + " location=" + location + ".");
            return -1;
        }
    }

    /**
     * Coalesces rapid multi-batch Health arrivals into a single cached dashboard projection pass.
     * Each pass re-reads every stored observation, so during a bulk sync passes are spaced at least
     * {@link HealthProjectionThrottle#MIN_INTERVAL_MS} apart instead of one per inserted batch.
     */
    private void scheduleProjection(HealthReadScope scope, UUID epoch) {
        pendingProjectionScope = scope;
        pendingProjectionEpoch = epoch;
        long delayMs = projectionScheduler.requestSchedule(BridgeClock.elapsedRealtime());
        if (delayMs >= 0L) {
            host.handler().postDelayed(coalescedProjectionTask, delayMs);
        }
    }

    private void runCoalescedProjection() {
        long token = projectionScheduler.onTimerFired();
        if (token < 0L) return;
        var scope = pendingProjectionScope;
        var epoch = pendingProjectionEpoch;
        if (scope == null || epoch == null || host.stopping() || !host.connected()) {
            projectionScheduler.reset();
            return;
        }
        boolean accepted = healthObservationQueue.submit(new byte[0], ignored -> {
            try {
                var database = new HealthObservationDatabase(host.context());
                var projected = database.readSummaryAndDashboard(
                        scope.context.pair, scope.context.local, scope.context.peer,
                        scope.identity, scope.context.peerBuild, java.time.ZoneId.systemDefault());
                var read = projected.summary();
                log("HEALTH authenticated query: records=" + read.records()
                        + " quantityDefinitions=" + read.quantityDefinitions()
                        + " categoryDefinitions=" + read.categoryDefinitions()
                        + " unrecognizedSamples=" + read.unrecognizedSamples() + ".");
                if (projected.dashboard() != null) {
                    var dashboard = projected.dashboard();
                    log(dashboard.toLogLine());
                    if (host.connected() && epoch.equals(host.epoch())) {
                        BridgeIpcDispatcher.getInstance().observeHealthDashboard(scope.context.pair, epoch, dashboard);
                    }
                }
                lastHealthReadScope = scope;
            } catch (Exception invalidRead) {
                log("HEALTH authenticated query held; errorType=" + invalidRead.getClass().getSimpleName() + ".");
            } finally {
                long followUpDelayMs = projectionScheduler.onFinish(token, BridgeClock.elapsedRealtime());
                if (followUpDelayMs >= 0L) {
                    if (!host.stopping() && host.connected()) {
                        host.handler().postDelayed(coalescedProjectionTask, followUpDelayMs);
                    } else {
                        projectionScheduler.reset();
                    }
                }
            }
        });
        if (!accepted) {
            long retryDelayMs = projectionScheduler.onSubmitRejected(token);
            if (retryDelayMs >= 0L) {
                if (!host.stopping() && host.connected()) {
                    host.handler().postDelayed(coalescedProjectionTask, retryDelayMs);
                } else {
                    projectionScheduler.reset();
                }
            }
        }
    }

    /**
     * Inspects decoded Health objects AND extracts the freshest Heart Rate reading
     * ({@code CODE_HEART_RATE = 5}) in the same pass for sub-15ms live heartbeat updates.
     */
    private HeartRateReading inspectHealthObjectsAndExtractLiveHr(
            NativeHealthChangesCodec.Node change, boolean currentEpoch) {
        var schema = NativeHealthObjectCodec.schemaFor(change);
        if (schema == null) {
            log("HEALTH Objects unsupported entity; encrypted inbox retained.");
            return null;
        }
        int decoded = 0, invalid = 0, categories = 0, quantities = 0, workouts = 0, deleted = 0;
        HeartRateReading newestHr = null;
        for (int i = 0; i < change.byteCount(4); i++) {
            byte[] data = change.bytesAt(4, i);
            try (var object = NativeHealthChangesCodec.decode(schema, data)) {
                var counts = NativeHealthObjectCodec.counts(object);
                decoded++;
                categories += counts.categorySamples();
                quantities += counts.quantitySamples();
                workouts += counts.workoutSamples();
                deleted += counts.deletedSamples();
                if (currentEpoch && schema == NativeHealthChangesCodec.Schema.OBJECT_COLLECTION) {
                    for (var qty : object.children(4)) {
                        HeartRateReading hr = extractHeartRate(qty);
                        if (hr != null && (newestHr == null || hr.sampleTimestampMs() > newestHr.sampleTimestampMs())) {
                            newestHr = hr;
                        }
                    }
                }
            } catch (IllegalArgumentException unsupportedOrInvalid) {
                invalid++;
            } finally { wipe(data); }
        }
        log("HEALTH Objects read-only: schema=" + schema + " decoded=" + decoded + " invalid=" + invalid
                + " categoryRecords=" + categories + " quantityRecords=" + quantities
                + " workoutRecords=" + workouts + " deletionRecords=" + deleted
                + " currentEpoch=" + currentEpoch + ".");
        return newestHr;
    }

    private static HeartRateReading extractHeartRate(NativeHealthChangesCodec.Node qty) {
        var samples = qty.children(1);
        if (samples.isEmpty()) return null;
        var header = NativeHealthObjectCodec.header(samples.get(0));
        if (!header.structurallyComplete() || !Long.valueOf(NativeHealthTypeCatalog.CODE_HEART_RATE).equals(header.dataType())) {
            return null;
        }
        double bpm = Double.NaN;
        double tsSec = header.endReferenceSeconds();
        var series = qty.children(12);
        if (!series.isEmpty()) {
            for (int i = series.size() - 1; i >= 0; i--) {
                Double v = series.get(i).doubleValue(2);
                if (v != null && Double.isFinite(v) && v > 0.0) {
                    bpm = v <= 10.0 ? v * 60.0 : v;
                    Double dEnd = series.get(i).doubleValue(1);
                    if (dEnd != null && Double.isFinite(dEnd)) tsSec = dEnd;
                    break;
                }
            }
        }
        if (!Double.isFinite(bpm)) {
            Double canonical = qty.doubleValue(2);
            if (canonical != null && Double.isFinite(canonical) && canonical > 0.0) {
                // Canonical HKQuantityTypeIdentifierHeartRate unit is count/s -> multiply by 60 for BPM.
                bpm = canonical <= 10.0 ? canonical * 60.0 : canonical;
            } else {
                Double orig = qty.doubleValue(3);
                String unit = qty.string(4);
                if (orig != null && Double.isFinite(orig) && orig > 0.0) {
                    bpm = "count/s".equals(unit) ? orig * 60.0 : orig;
                }
            }
        }
        if (!Double.isFinite(bpm) || bpm < 20.0 || bpm > 250.0) return null;
        long tsMs = Math.round((tsSec + APPLE_EPOCH_OFFSET_SECONDS) * 1000.0);
        return new HeartRateReading(bpm, tsMs);
    }

    void disconnect() {
        stopLiveHeartRate();
        periodicPullScheduled = false;
        projectionScheduler.reset();
        pendingProjectionScope = null;
        pendingProjectionEpoch = null;
        host.handler().removeCallbacks(periodicPullTask);
        // A fresh method reference would never match the posted Runnable, so remove the held instance.
        host.handler().removeCallbacks(coalescedProjectionTask);
        pullContinuationHopsRemaining = 0;
        historyEpoch = null;
        host.handler().removeCallbacks(historyPullTask);
        host.handler().removeCallbacks(historyContinuationTask);
        BridgeIpcDispatcher.getInstance().clearHealthSummary();
        // Wipe decrypted rows while disconnected; cachedKeys keeps the unwrapped in-memory software data key so reconnects re-read without KeyMint row ops.
        HealthObservationDatabase.clearMemoryCache();
        disconnectHealthSession();
        healthRegistryObservation = null;
        healthPeerEpoch = null;
        lastHealthReadScope = null;
    }

    @Override
    public void close() {
        stopLiveHeartRate();
        periodicPullScheduled = false;
        projectionScheduler.reset();
        pendingProjectionScope = null;
        pendingProjectionEpoch = null;
        host.handler().removeCallbacks(periodicPullTask);
        host.handler().removeCallbacks(coalescedProjectionTask);
        host.handler().removeCallbacks(historyPullTask);
        host.handler().removeCallbacks(historyContinuationTask);
        healthObservationQueue.close();
        HealthObservationDatabase.clearMemoryCacheAndKeys();
    }

    private void log(String line) { host.log(line); }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
