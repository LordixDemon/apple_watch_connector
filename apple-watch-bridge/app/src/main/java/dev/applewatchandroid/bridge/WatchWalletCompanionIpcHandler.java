package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Messenger;
import android.os.SystemClock;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Phase A5 Wallet ({@code .pkpass} sync) and Autonomous Apple Pay / On-Watch App Store Readiness
 * Binder IPC handler for {@link CompanionBridgeService}.
 *
 * <p>All 9 Android IPC methods return in {@code < 50 ms} on the Binder thread, reuse the exact
 * incoming Binder {@code requestId} UUID for 1:1 operation correlation, emit strictly UPPERCASE
 * status strings matching §1.4D, wipe incoming {@code chunk} buffers in {@code finally}, and
 * publish offline-capable readiness metadata unconditionally (preserving local probe results across
 * Watch disconnects). Strictly Android API 33 compatible.</p>
 */
final class WatchWalletCompanionIpcHandler implements AutoCloseable {
    static final long PROBE_COOLDOWN_MS = 5_000L;

    @FunctionalInterface
    interface ReplySender {
        void send(Messenger replyTo, Bundle payload);
    }

    @FunctionalInterface
    interface ProbeRunner {
        WatchReadinessProbe.ProbeResult run();
    }

    private final WatchWalletPassTransferDispatcher transfers;
    private final BridgeIpcDispatcher dispatcher;
    private final WatchWalletPassTransferDispatcher.SessionContext session;
    private final WatchWalletPassTransferDispatcher.CommandSender commandSender;
    private final ProbeRunner probeRunner;
    private final ExecutorService backgroundExecutor;
    private final Executor mainPoster;
    private final LongSupplier monoClock;
    private final BooleanSupplier destroyed;
    private final Supplier<Bundle> bundleFactory;
    private final ReplySender replySender;
    private final Object rateLimitLock = new Object();
    private long lastProbeTriggerMonoMs = Long.MIN_VALUE;

    WatchWalletCompanionIpcHandler(
            Context context,
            Handler main,
            WatchWalletPassTransferDispatcher transfers,
            BooleanSupplier destroyed,
            ReplySender replySender) {
        this(
                transfers,
                BridgeIpcDispatcher.getInstance(),
                defaultSessionContext(),
                OperationalWatchService::sendCommand,
                WatchReadinessProbe::probe,
                Executors.newFixedThreadPool(2, runnable -> {
                    Thread thread = new Thread(runnable, "watch-wallet-ipc-worker");
                    thread.setDaemon(true);
                    return thread;
                }),
                main::post,
                SystemClock::elapsedRealtime,
                destroyed,
                Bundle::new,
                replySender);
    }

    WatchWalletCompanionIpcHandler(
            WatchWalletPassTransferDispatcher transfers,
            BridgeIpcDispatcher dispatcher,
            WatchWalletPassTransferDispatcher.SessionContext session,
            WatchWalletPassTransferDispatcher.CommandSender commandSender,
            ProbeRunner probeRunner,
            ExecutorService backgroundExecutor,
            Executor mainPoster,
            LongSupplier monoClock,
            BooleanSupplier destroyed,
            Supplier<Bundle> bundleFactory,
            ReplySender replySender) {
        this.transfers = Objects.requireNonNull(transfers, "Missing transfers");
        this.dispatcher = Objects.requireNonNull(dispatcher, "Missing dispatcher");
        this.session = Objects.requireNonNull(session, "Missing session");
        this.commandSender = Objects.requireNonNull(commandSender, "Missing commandSender");
        this.probeRunner = Objects.requireNonNull(probeRunner, "Missing probeRunner");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "Missing backgroundExecutor");
        this.mainPoster = Objects.requireNonNull(mainPoster, "Missing mainPoster");
        this.monoClock = Objects.requireNonNull(monoClock, "Missing monoClock");
        this.destroyed = Objects.requireNonNull(destroyed, "Missing destroyed");
        this.bundleFactory = Objects.requireNonNull(bundleFactory, "Missing bundleFactory");
        this.replySender = Objects.requireNonNull(replySender, "Missing replySender");
    }

    private static WatchWalletPassTransferDispatcher.SessionContext defaultSessionContext() {
        return new WatchWalletPassTransferDispatcher.SessionContext() {
            @Override
            public boolean isConnected() {
                return OperationalWatchService.isConnected();
            }

            @Override
            public String currentPairing() {
                return OperationalWatchService.currentPairing();
            }

            @Override
            public UUID readyEpoch() {
                return OperationalWatchService.readyEpoch();
            }
        };
    }

    boolean tryHandleDirectCommand(String method, Bundle data, String requestId, Messenger replyTo) {
        if (method == null) {
            return false;
        }
        return switch (method) {
            case "getWatchWalletState" -> {
                handleGetWatchWalletState(data, requestId, replyTo);
                yield true;
            }
            case "refreshWatchWallet" -> {
                handleRefreshWatchWallet(data, requestId, replyTo);
                yield true;
            }
            case "beginWatchWalletPassUpload",
                    "appendWatchWalletPassUpload",
                    "cancelWatchWalletPassUpload" -> {
                replySender.send(replyTo, transfers.handleSync(method, data, requestId));
                yield true;
            }
            case "finishWatchWalletPassUpload" -> {
                handleFinishWatchWalletPassUpload(data, requestId, replyTo);
                yield true;
            }
            case "removeWatchWalletPass" -> {
                handleRemoveWatchWalletPass(data, requestId, replyTo);
                yield true;
            }
            case "getWatchReadinessState" -> {
                handleGetWatchReadinessState(data, requestId, replyTo);
                yield true;
            }
            case "refreshWatchReadiness" -> {
                handleRefreshWatchReadiness(data, requestId, replyTo);
                yield true;
            }
            default -> false;
        };
    }

    /**
     * Unconditionally projects flat camelCase §1.4C Wallet (connected-only) and Readiness
     * (offline-capable!) metadata keys onto {@code CompanionBridgeService}'s state snapshot.
     */
    void appendState(
            Bundle state,
            BridgeIpcDispatcher targetDispatcher,
            boolean connected,
            String pair,
            UUID epoch) {
        UUID pairUuid = null;
        if (connected && pair != null && epoch != null && BridgeCodecSupport.isCanonicalUuid(pair)) {
            pairUuid = UUID.fromString(pair);
            WatchWalletSyncCodec.WalletSnapshot wallet = targetDispatcher.watchWallet(pairUuid, epoch);
            if (wallet != null) {
                state.putLong("watchWalletSeq", wallet.revision());
                state.putString("watchWalletPair", wallet.pair().toString());
                state.putString("watchWalletEpoch", wallet.epoch().toString());
                state.putLong("watchWalletRevision", wallet.revision());
                state.putLong("watchWalletObservedAt", wallet.updatedAtMs());
                state.putString("watchWalletSyncPhase", wallet.syncPhase().name());
                state.putBoolean("watchWalletReconciled", wallet.reconciled());
                state.putInt("watchWalletPassCount", wallet.passCount());
            }
        }
        WatchWalletSyncCodec.ReadinessSnapshot readiness =
                targetDispatcher.mergedWatchReadinessSnapshot(pairUuid, connected ? epoch : null);
        state.putLong("watchReadinessSeq", readiness.revision());
        if (readiness.pair() != null) {
            state.putString("watchReadinessPair", readiness.pair().toString());
        }
        if (readiness.epoch() != null) {
            state.putString("watchReadinessEpoch", readiness.epoch().toString());
        }
        state.putLong("watchReadinessRevision", readiness.revision());
        state.putLong("watchReadinessObservedAt", readiness.updatedAtMs());
        state.putBoolean("watchReadinessPasscodeKnown", readiness.passcodeKnown());
        if (readiness.hasPasscodeSet() != null) {
            state.putBoolean("watchReadinessHasPasscodeSet", readiness.hasPasscodeSet().booleanValue());
        }
        state.putBoolean("watchReadinessProxyAck", readiness.proxyAnnouncementAcknowledged());
        state.putLong("watchReadinessLastProbeAt", readiness.lastProbeAtMs());
    }

    @Override
    public void close() {
        backgroundExecutor.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Direct IPC Handlers (9 Android Methods)
    // -------------------------------------------------------------------------

    private void handleGetWatchWalletState(Bundle data, String requestId, Messenger replyTo) {
        ValidatedSession active = requireLiveSession(data, requestId, replyTo);
        if (active == null) {
            return;
        }
        WatchWalletSyncCodec.WalletSnapshot live = dispatcher.watchWallet(active.pair(), active.epoch());
        Bundle result = reply(requestId, "OK", true);
        if (live != null) {
            byte[] utf8 = WatchWalletSyncCodec.encodeWalletUtf8(live);
            result.putBoolean("watchWalletLive", true);
            result.putByteArray("watchWalletUtf8", utf8);
            result.putLong("watchWalletRevision", live.revision());
            result.putLong("watchWalletObservedAt", live.updatedAtMs());
        } else {
            result.putBoolean("watchWalletLive", false);
        }
        replySender.send(replyTo, result);
    }

    private void handleRefreshWatchWallet(Bundle data, String requestId, Messenger replyTo) {
        ValidatedSession active = requireLiveSession(data, requestId, replyTo);
        if (active == null) {
            return;
        }
        if (!BridgeCodecSupport.isCanonicalUuid(requestId)) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", "INVALID_ARGUMENT"));
            return;
        }
        boolean queued = commandSender.send(
                WatchWalletSyncCodec.COMMAND_SYNC, UUID.fromString(requestId), active.epoch());
        if (queued) {
            replySender.send(replyTo, reply(requestId, "QUEUED", true));
        } else {
            replySender.send(replyTo, errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED"));
        }
    }

    private void handleFinishWatchWalletPassUpload(Bundle data, String requestId, Messenger replyTo) {
        WatchWalletPassTransferDispatcher.DetachResult detachedResult =
                transfers.detachForFinish(data, requestId);
        if (detachedResult.errorResponse() != null) {
            replySender.send(replyTo, detachedResult.errorResponse());
            return;
        }
        WatchWalletPassTransferDispatcher.DetachedUpload detached = detachedResult.detached();
        if (destroyed.getAsBoolean() || backgroundExecutor.isShutdown()) {
            detached.discardQuietly();
            replySender.send(replyTo, errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED"));
            return;
        }
        try {
            backgroundExecutor.execute(() -> {
                try {
                    Bundle result = transfers.completeDetachedFinish(detached);
                    mainPoster.execute(() -> {
                        if (!destroyed.getAsBoolean()) {
                            replySender.send(replyTo, result);
                        }
                    });
                } catch (RuntimeException failed) {
                    detached.discardQuietly();
                    mainPoster.execute(() -> {
                        if (!destroyed.getAsBoolean()) {
                            replySender.send(replyTo, errorReply(requestId, "REJECTED", "STAGING_UNAVAILABLE"));
                        }
                    });
                }
            });
        } catch (RejectedExecutionException shutdown) {
            detached.discardQuietly();
            replySender.send(replyTo, errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED"));
        }
    }

    private void handleRemoveWatchWalletPass(Bundle data, String requestId, Messenger replyTo) {
        boolean connected = session.isConnected();
        String currentPair = session.currentPairing();
        UUID currentEpoch = session.readyEpoch();
        if (!connected || currentPair == null || currentEpoch == null) {
            replySender.send(replyTo, errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED"));
            return;
        }
        if (data == null) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", "SESSION_MISMATCH"));
            return;
        }
        String reqPair = data.getString("pairId");
        String reqEpoch = data.getString("epoch");
        if (!BridgeCodecSupport.isCanonicalUuid(reqPair)
                || !reqPair.equalsIgnoreCase(currentPair)
                || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                || !reqEpoch.equalsIgnoreCase(currentEpoch.toString())) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", "SESSION_MISMATCH"));
            return;
        }
        String uniqueId = data.getString("uniqueId");
        if (!WatchWalletSyncCodec.isValidCanonicalUniqueId(uniqueId)
                || !BridgeCodecSupport.isCanonicalUuid(requestId)) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", "INVALID_ARGUMENT"));
            return;
        }
        boolean queued = commandSender.send(
                WatchWalletSyncCodec.removeCommand(uniqueId),
                UUID.fromString(requestId),
                currentEpoch);
        if (queued) {
            replySender.send(replyTo, reply(requestId, "QUEUED", true));
        } else {
            replySender.send(replyTo, errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED"));
        }
    }

    private void handleGetWatchReadinessState(Bundle data, String requestId, Messenger replyTo) {
        String sessionErr = validateOptionalSessionAllowingOffline(data);
        if (sessionErr != null) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", sessionErr));
            return;
        }
        Bundle result = reply(requestId, "OK", true);
        populateMergedReadinessFields(result);
        replySender.send(replyTo, result);
    }

    private void handleRefreshWatchReadiness(Bundle data, String requestId, Messenger replyTo) {
        String sessionErr = validateOptionalSessionAllowingOffline(data);
        if (sessionErr != null) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", sessionErr));
            return;
        }
        if (!BridgeCodecSupport.isCanonicalUuid(requestId)) {
            replySender.send(replyTo, errorReply(requestId, "REJECTED", "INVALID_ARGUMENT"));
            return;
        }
        long nowMono = monoClock.getAsLong();
        synchronized (rateLimitLock) {
            if (lastProbeTriggerMonoMs != Long.MIN_VALUE
                    && nowMono >= lastProbeTriggerMonoMs
                    && nowMono - lastProbeTriggerMonoMs < PROBE_COOLDOWN_MS) {
                replySender.send(replyTo, errorReply(requestId, "REJECTED", "RATE_LIMITED"));
                return;
            }
            lastProbeTriggerMonoMs = nowMono;
        }

        // If connected, also ask Watch HAL for fresh Type 109 passcode + relay telemetry.
        if (session.isConnected() && session.currentPairing() != null && session.readyEpoch() != null) {
            commandSender.send(
                    WatchWalletSyncCodec.COMMAND_READINESS_REFRESH,
                    UUID.fromString(requestId),
                    session.readyEpoch());
        }

        // Launch 4-endpoint TCP probe off the Binder thread.
        if (!destroyed.getAsBoolean() && !backgroundExecutor.isShutdown()) {
            try {
                backgroundExecutor.execute(() -> {
                    try {
                        if (destroyed.getAsBoolean()) {
                            return;
                        }
                        WatchReadinessProbe.ProbeResult probed = probeRunner.run();
                        if (probed != null && !destroyed.getAsBoolean()) {
                            dispatcher.observeWatchReadinessProbe(probed);
                        }
                    } catch (RuntimeException ignored) {
                        // Probe failure must never crash the bridge worker thread.
                    }
                });
            } catch (RejectedExecutionException ignored) {
                // Service closing.
            }
        }

        Bundle result = reply(requestId, "QUEUED", true);
        populateMergedReadinessFields(result);
        replySender.send(replyTo, result);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private record ValidatedSession(UUID pair, UUID epoch) {
    }

    private ValidatedSession requireLiveSession(Bundle data, String requestId, Messenger replyTo) {
        boolean connected = session.isConnected();
        String currentPair = session.currentPairing();
        UUID currentEpoch = session.readyEpoch();
        String err = AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                data, connected, currentPair, currentEpoch);
        if (err != null) {
            String status = "WATCH_NOT_CONNECTED".equals(err) ? "UNAVAILABLE" : "REJECTED";
            replySender.send(replyTo, errorReply(requestId, status, err));
            return null;
        }
        return new ValidatedSession(UUID.fromString(currentPair), currentEpoch);
    }

    @SuppressWarnings("deprecation")
    private String validateOptionalSessionAllowingOffline(Bundle data) {
        if (data == null) {
            return null;
        }
        boolean connected = session.isConnected();
        String currentPair = session.currentPairing();
        UUID currentEpoch = session.readyEpoch();
        if (data.containsKey("pairId")) {
            Object rawPair = data.get("pairId");
            if (rawPair != null) {
                if (!(rawPair instanceof String reqPair) || !BridgeCodecSupport.isCanonicalUuid(reqPair)) {
                    return connected ? "SESSION_MISMATCH" : "INVALID_ARGUMENT";
                }
                if (connected && currentPair != null && !reqPair.equalsIgnoreCase(currentPair)) {
                    return "SESSION_MISMATCH";
                }
            }
        }
        if (data.containsKey("epoch")) {
            Object rawEpoch = data.get("epoch");
            if (rawEpoch != null) {
                if (!(rawEpoch instanceof String reqEpoch) || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)) {
                    return connected ? "SESSION_MISMATCH" : "INVALID_ARGUMENT";
                }
                if (connected && currentEpoch != null && !reqEpoch.equalsIgnoreCase(currentEpoch.toString())) {
                    return "SESSION_MISMATCH";
                }
            }
        }
        return null;
    }

    private void populateMergedReadinessFields(Bundle target) {
        boolean connected = session.isConnected();
        String pairText = session.currentPairing();
        UUID epoch = session.readyEpoch();
        UUID pairUuid = (connected && pairText != null && epoch != null && BridgeCodecSupport.isCanonicalUuid(pairText))
                ? UUID.fromString(pairText)
                : null;
        UUID activeEpoch = pairUuid != null ? epoch : null;
        boolean live = pairUuid != null && dispatcher.watchReadinessLive(pairUuid, activeEpoch) != null;
        WatchWalletSyncCodec.ReadinessSnapshot merged =
                dispatcher.mergedWatchReadinessSnapshot(pairUuid, activeEpoch);
        byte[] utf8 = WatchWalletSyncCodec.encodeReadinessUtf8(merged);
        target.putBoolean("watchReadinessLive", live);
        target.putByteArray("watchReadinessUtf8", utf8);
        target.putLong("watchReadinessRevision", merged.revision());
        target.putLong("watchReadinessObservedAt", merged.updatedAtMs());
    }

    private Bundle reply(String requestId, String status, boolean accepted) {
        Bundle out = bundleFactory.get();
        out.putInt("version", 1);
        out.putString("requestId", requestId);
        out.putString("status", status);
        out.putBoolean("accepted", accepted);
        return out;
    }

    private Bundle errorReply(String requestId, String status, String errorCode) {
        Bundle out = reply(requestId, status, false);
        out.putString("errorCode", errorCode);
        return out;
    }
}
