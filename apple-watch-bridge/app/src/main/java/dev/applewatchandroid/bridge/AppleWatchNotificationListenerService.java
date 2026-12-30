package dev.applewatchandroid.bridge;

import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Android NotificationListenerService that mirrors phone notifications to the Apple Watch,
 * syncs section metadata/icons, dismisses/snoozes Android notifications when acted on from the watch,
 * and dispatches quick replies and supplementary notification actions.
 */
public final class AppleWatchNotificationListenerService
        extends NotificationListenerService
        implements BridgeIpcDispatcher.OnNotificationActionListener {

    static final String LOCAL_PROBE_CHANNEL = "watch-local-reply-probe";
    private static final int MAX_RECONNECT_SECTION_SYNCS = 16;
    private static final int MAX_BACKGROUND_SECTION_IN_FLIGHT = 2;
    private static final int MEDIA_EXECUTOR_THREADS = 2;
    private static final int MEDIA_EXECUTOR_QUEUE_CAPACITY = 16;
    private static final long UNPAIR_IO_DRAIN_TIMEOUT_MS = 500L;

    private final Map<String, StatusBarNotification> activeBulletins = new ConcurrentHashMap<>();
    private final Map<String, String> activeAppNames = new ConcurrentHashMap<>();
    private static final NotificationDeliveryDiagnostics DIAGNOSTICS = new NotificationDeliveryDiagnostics();
    private static volatile long lastLightsObservedMs = 0L;
    private static volatile Boolean lastLightsPlayed = null;
    private static final AtomicLong UNPAIR_EPOCH = new AtomicLong();
    private static volatile AppleWatchNotificationListenerService active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "watch-notification-io");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger mediaThreadSeq = new AtomicInteger(1);
    private final ThreadPoolExecutor mediaExecutor = createMediaExecutor();

    // Guarded strictly by the single-thread `io` executor.
    private NotificationMirrorQueue queue;
    private NotificationMirrorStore store;
    private String queuePairing;
    private long queueUnpairEpoch;
    private UUID epoch;
    private record Flight(UUID revision, UUID epoch, String sectionId, boolean removal) { }
    private record SectionFlight(UUID epoch, boolean retryOnFailure) { }
    private final Map<UUID, Flight> flights = new HashMap<>();
    private final NotificationRelayHelpers.RetryScheduler retries = new NotificationRelayHelpers.RetryScheduler();
    private final NotificationRelayHelpers.GroupChildTracker groupChildTracker =
            new NotificationRelayHelpers.GroupChildTracker();
    private final NotificationRelayHelpers.WatchDismissEchoSuppressor watchDismissSuppressor =
            new NotificationRelayHelpers.WatchDismissEchoSuppressor();
    private final NotificationRelayHelpers.ScreenOnSuppressedTracker screenOnSuppressed =
            new NotificationRelayHelpers.ScreenOnSuppressedTracker();
    private final Map<String, byte[]> activeBaseFingerprints = new HashMap<>();
    private final Map<String, byte[]> activeMediaBaseFingerprints = new HashMap<>();
    private final Map<String, String> activeImageDescriptors = new HashMap<>();
    private final Map<String, Long> activeImageContentHashes = new HashMap<>();
    private final Object sectionSyncLock = new Object();
    private final SectionInfoSyncTracker sectionSyncTracker = new SectionInfoSyncTracker();
    private final Map<UUID, SectionFlight> sectionFlights = new HashMap<>();
    private final Runnable retryFlush = () -> enqueueIo(this::flush);

    // Thread-safe bounded media cache and latest-wins generation guard shared with `mediaExecutor`.
    private final NotificationRelayHelpers.MediaCache mediaCache = new NotificationRelayHelpers.MediaCache();
    private final NotificationRelayHelpers.KeyGenerationTracker mediaGenerations =
            new NotificationRelayHelpers.KeyGenerationTracker();

    // Written on `io` / binder lifecycle, read lock-free from IPC state snapshots.
    private volatile NotificationRelaySettings relaySettings;
    private volatile boolean listenerReady;
    private volatile boolean androidListenerConnected;
    private volatile int cachedPendingCount;
    private volatile UUID activeEpoch;
    private volatile boolean destroyed;

    private ThreadPoolExecutor createMediaExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                MEDIA_EXECUTOR_THREADS,
                MEDIA_EXECUTOR_THREADS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MEDIA_EXECUTOR_QUEUE_CAPACITY),
                r -> {
                    Thread thread = new Thread(r, "watch-notif-media-" + mediaThreadSeq.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    static boolean listenerConnected() {
        var listener = active;
        return listener != null && listener.androidListenerConnected;
    }

    static boolean relayReady() {
        var listener = active;
        UUID current = listener == null ? null : listener.activeEpoch;
        return listener != null && listener.androidListenerConnected && listener.listenerReady
                && current != null && current.equals(OperationalWatchService.modernReadyEpoch());
    }

    static int pendingCount() {
        var listener = active;
        return listener == null ? 0 : listener.cachedPendingCount;
    }

    static List<NotificationDeliveryDiagnostics.Entry> diagnosticsSnapshot() {
        return DIAGNOSTICS.snapshot();
    }

    static long lastLightsObservedMs() {
        return lastLightsObservedMs;
    }

    static Boolean lastLightsPlayed() {
        return lastLightsPlayed;
    }

    static void recordTestNotificationQueued(String sectionId) {
        DIAGNOSTICS.record(
                System.currentTimeMillis(),
                sectionId,
                NotificationDeliveryDiagnostics.EventKind.QUEUED,
                "test");
    }

    static void clearDiagnostics() {
        DIAGNOSTICS.clear();
        lastLightsObservedMs = 0L;
        lastLightsPlayed = null;
    }

    static void settingsChanged() {
        var listener = active;
        if (listener != null) listener.enqueueIo(listener::reconcilePolicyChange);
        CompanionSessionState.notificationRelayChanged();
    }

    /**
     * Toggling {@code notificationImages} reconciles active notifications and still-pending
     * unsent queue entries, applying the new image policy without dropping active cards.
     */
    static void imageSettingChanged() {
        var listener = active;
        if (listener != null) {
            listener.enqueueIo(() -> {
                listener.reconcilePolicyChange();
                listener.flush();
            });
        }
        CompanionSessionState.notificationRelayChanged();
    }

    /**
     * Wipes all in-memory mirror state, durable store handles, caches, diagnostics, and pending
     * flights upon Watch unpair so subsequent notifications can never recreate deleted Keystore
     * keys/journals (Bug #6).
     */
    static void onUnpaired() {
        UNPAIR_EPOCH.incrementAndGet();
        clearDiagnostics();
        var listener = active;
        if (listener != null) {
            listener.handleUnpaired();
        }
    }

    static void packageSettingChanged(String packageName) {
        var listener = active;
        if (listener != null) {
            listener.enqueueIo(() -> {
                if (NotificationRelaySettings.isValidExternalPackageSectionId(packageName, listener.getPackageName())) {
                    synchronized (listener.sectionSyncLock) {
                        listener.sectionSyncTracker.markPendingSync(packageName);
                    }
                }
                listener.reconcilePolicyChange();
                listener.flush();
            });
        }
        CompanionSessionState.notificationRelayChanged();
    }

    static void bulkPackageSettingsChanged(List<String> packages) {
        var listener = active;
        if (listener != null) {
            List<String> copy = packages == null ? List.of() : List.copyOf(packages);
            listener.enqueueIo(() -> {
                int marked = 0;
                synchronized (listener.sectionSyncLock) {
                    for (String pkg : copy) {
                        if (marked >= MAX_RECONNECT_SECTION_SYNCS) break;
                        if (NotificationRelaySettings.isValidExternalPackageSectionId(pkg, listener.getPackageName())) {
                            listener.sectionSyncTracker.markPendingSync(pkg);
                            marked++;
                        }
                    }
                }
                listener.reconcilePolicyChange();
                listener.flush();
            });
        }
        CompanionSessionState.notificationRelayChanged();
    }

    static void onWatchSettingApplied(
            String sectionId,
            NotificationRelaySettings.WatchSettingSnapshot snapshot) {
        var listener = active;
        if (listener == null || snapshot == null || !NotificationRelayPolicy.validPackage(sectionId)) return;
        listener.enqueueIo(() -> {
            if (listener.relaySettings == null) return;
            String appName = listener.activeAppNames.getOrDefault(sectionId, listener.resolveAppDisplayName(sectionId));
            String displayName = NotificationTextContent.limitUtf8(
                    (appName == null || appName.isBlank()) ? sectionId : appName, 256);
            String watchStateHash = sectionStateHash(displayName, snapshot);
            boolean supersededByPhone = listener.relaySettings.hasPhoneMutationAfter(sectionId, snapshot.mutationSeq());
            synchronized (listener.sectionSyncLock) {
                listener.sectionSyncTracker.markWatchObserved(sectionId, watchStateHash);
                if (supersededByPhone) {
                    listener.sectionSyncTracker.markPendingSync(sectionId);
                }
            }
            listener.reconcilePolicyChange();
            if (supersededByPhone) {
                listener.flush();
            }
        });
    }

    static void onWatchSectionRemoved(String sectionId) {
        var listener = active;
        if (listener == null || sectionId == null || sectionId.isBlank()) return;
        listener.enqueueIo(() -> {
            synchronized (listener.sectionSyncLock) {
                listener.sectionSyncTracker.invalidate(sectionId);
            }
        });
    }

    static void sectionInfoResponseObserved() {
        var listener = active;
        if (listener == null) return;
        listener.sectionSyncTracker.onSectionInfoResponseObserved(SystemClock.elapsedRealtime());
    }

    static void retryPendingNow() {
        var listener = active;
        if (listener != null) {
            listener.main.removeCallbacks(listener.retryFlush);
            listener.enqueueIo(() -> {
                listener.retries.clear();
                listener.sectionSyncTracker.clearRetries();
                listener.flush();
            });
        }
    }

    static void transportState(UUID readyEpoch) {
        var listener = active;
        if (listener != null) listener.enqueueIo(() -> listener.setEpoch(readyEpoch));
    }

    static void operationStatus(BridgeCommandCodec.Status status) {
        var listener = active;
        if (listener != null) listener.enqueueIo(() -> listener.receipt(status));
    }

    private void handleUnpaired() {
        mediaGenerations.invalidateAll();
        mediaCache.clear();
        activeBulletins.clear();
        activeAppNames.clear();
        listenerReady = false;
        cachedPendingCount = 0;
        synchronized (sectionSyncLock) {
            activeEpoch = null;
            sectionSyncTracker.reset();
            sectionFlights.clear();
        }
        main.removeCallbacks(retryFlush);
        if (destroyed || io.isShutdown()) {
            CompanionSessionState.notificationRelayChanged();
            return;
        }
        if ("watch-notification-io".equals(Thread.currentThread().getName())) {
            wipeStateForUnpairOnIo();
            CompanionSessionState.notificationRelayChanged();
            return;
        }
        try {
            Future<?> wipeTask = io.submit(this::wipeStateForUnpairOnIo);
            try {
                wipeTask.get(UNPAIR_IO_DRAIN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // The submitted task still drains on `io` and purges any resurrected store.
            }
        } catch (RuntimeException ignored) {
        }
        CompanionSessionState.notificationRelayChanged();
    }

    private void wipeStateForUnpairOnIo() {
        flights.clear();
        retries.clear();
        synchronized (sectionSyncLock) {
            activeEpoch = null;
            sectionSyncTracker.reset();
            sectionFlights.clear();
        }
        epoch = null;
        listenerReady = false;
        cachedPendingCount = 0;
        activeBulletins.clear();
        activeAppNames.clear();
        clearActiveBaseFingerprints();
        clearActiveMediaBaseFingerprints();
        clearActiveImageDescriptors();
        screenOnSuppressed.clear();
        watchDismissSuppressor.clear();
        groupChildTracker.clear();
        mediaGenerations.invalidateAll();
        mediaCache.clear();
        if (queue != null) {
            queue.destroy();
            queue = null;
        }
        store = null;
        queuePairing = null;
        queueUnpairEpoch = 0L;
        NotificationMirrorStore.purgeAll(this);
        NotificationRelaySettings settings = relaySettings;
        if (settings != null) {
            settings.clearWatchNotificationSettings();
        } else {
            new NotificationRelaySettings(this).clearWatchNotificationSettings();
        }
        WatchSettingsStore.clearAll(this);
        clearDiagnostics();
        android.util.Log.i("WatchNotification", "MIRROR_STATE_WIPED_ON_UNPAIR; identifiers/content logged=false.");
    }

    private void enqueueIo(Runnable task) {
        if (destroyed || io.isShutdown()) return;
        try {
            io.execute(() -> {
                if (destroyed || active != this) return;
                task.run();
            });
        } catch (RuntimeException ignored) { }
    }

    private boolean initializeQueue() {
        long unpairEpoch = UNPAIR_EPOCH.get();
        if (queue != null) {
            return queueUnpairEpoch == unpairEpoch;
        }
        try {
            String pairing = new BridgeIdentityStore(this, ignored -> { }).operationalPairing();
            if (pairing == null || UNPAIR_EPOCH.get() != unpairEpoch) return false;
            NotificationMirrorStore.purgeOtherPairings(this, pairing);
            if (UNPAIR_EPOCH.get() != unpairEpoch) return false;
            NotificationMirrorStore candidateStore = new NotificationMirrorStore(this, pairing);
            NotificationMirrorQueue candidateQueue = candidateStore.load();
            if (UNPAIR_EPOCH.get() != unpairEpoch) {
                candidateQueue.destroy();
                return false;
            }
            store = candidateStore;
            queue = candidateQueue;
            queuePairing = pairing;
            queueUnpairEpoch = unpairEpoch;
            cachedPendingCount = queue.pending().size();
            android.util.Log.i("WatchNotification", "MIRROR_JOURNAL_LOADED entries=" + queue.entries().size()
                    + " pending=" + cachedPendingCount + "; pairingBound=true contentLogged=false.");
            return true;
        } catch (Exception unavailable) {
            android.util.Log.w("WatchNotification", "MIRROR_JOURNAL_UNAVAILABLE; forwarding paused, existing file retained.");
            return false;
        }
    }

    /** Persist a complete next snapshot off the main thread using single-pass encode. */
    private boolean commit(Function<NotificationMirrorQueue, Boolean> change) {
        long unpairEpoch = UNPAIR_EPOCH.get();
        if (!initializeQueue()) return false;
        if (queueUnpairEpoch != unpairEpoch || UNPAIR_EPOCH.get() != unpairEpoch) return false;
        byte[] snapshot = null;
        byte[] nextEncoded = null;
        NotificationMirrorQueue next = null;
        try {
            snapshot = queue.encode();
            next = NotificationMirrorQueue.decode(snapshot);
            if (!Boolean.TRUE.equals(change.apply(next))) return false;
            if (UNPAIR_EPOCH.get() != unpairEpoch) return false;
            String activePairing = new BridgeIdentityStore(this, ignored -> { }).operationalPairing();
            if (activePairing == null || !activePairing.equals(queuePairing)
                    || UNPAIR_EPOCH.get() != unpairEpoch) {
                return false;
            }
            nextEncoded = next.encode();
            if (UNPAIR_EPOCH.get() != unpairEpoch) return false;
            store.saveEncoded(nextEncoded);
            if (UNPAIR_EPOCH.get() != unpairEpoch) {
                NotificationMirrorStore.purgeAll(this);
                return false;
            }
            var old = queue;
            queue = next;
            next = null;
            old.destroy();
            cachedPendingCount = queue.pending().size();
            CompanionSessionState.notificationRelayChanged();
            android.util.Log.i("WatchNotification", "MIRROR_JOURNAL_COMMITTED entries=" + queue.entries().size()
                    + " pending=" + cachedPendingCount + "; contentLogged=false.");
            return true;
        } catch (Exception failed) {
            android.util.Log.w("WatchNotification", "MIRROR_COMMIT_FAILED; previous durable state retained, contentLogged=false.");
            return false;
        } finally {
            wipe(snapshot);
            wipe(nextEncoded);
            if (next != null) next.destroy();
        }
    }

    private void setEpoch(UUID readyEpoch) {
        boolean epochChanged = !Objects.equals(epoch, readyEpoch);
        if (epochChanged) {
            flights.clear();
            retries.clear();
            synchronized (sectionSyncLock) {
                sectionSyncTracker.reset();
                sectionFlights.clear();
                activeEpoch = readyEpoch;
            }
            main.removeCallbacks(retryFlush);
            epoch = readyEpoch;
        }
        if (readyEpoch != null && queue != null) {
            try {
                String pairing = new BridgeIdentityStore(this, ignored -> { }).operationalPairing();
                if (queueUnpairEpoch != UNPAIR_EPOCH.get() || !Objects.equals(queuePairing, pairing)) {
                    queue.destroy();
                    queue = null;
                    store = null;
                    queuePairing = null;
                    queueUnpairEpoch = 0L;
                    cachedPendingCount = 0;
                    listenerReady = false;
                    flights.clear();
                    retries.clear();
                    clearActiveBaseFingerprints();
                    clearActiveMediaBaseFingerprints();
                    clearActiveImageDescriptors();
                    screenOnSuppressed.clear();
                    watchDismissSuppressor.clear();
                    mediaGenerations.invalidateAll();
                    mediaCache.clear();
                    synchronized (sectionSyncLock) {
                        sectionSyncTracker.reset();
                        sectionFlights.clear();
                    }
                    clearDiagnostics();
                }
            } catch (Exception unavailable) {
                epoch = null;
                synchronized (sectionSyncLock) {
                    activeEpoch = null;
                    sectionSyncTracker.reset();
                    sectionFlights.clear();
                }
                return;
            }
        }
        if (epochChanged && readyEpoch != null && relaySettings != null) {
            List<String> reconnectPackages = relaySettings.customizedOrBlockedPackages(MAX_RECONNECT_SECTION_SYNCS);
            synchronized (sectionSyncLock) {
                for (String pkg : reconnectPackages) {
                    sectionSyncTracker.markPendingSync(pkg);
                }
            }
        }
        if (readyEpoch != null && androidListenerConnected && !listenerReady) {
            main.post(() -> { if (!destroyed && active == this && androidListenerConnected) onListenerConnected(); });
        }
        CompanionSessionState.notificationRelayChanged();
        flush();
    }

    private void flush() {
        if (!listenerReady || epoch == null || !initializeQueue() || !epoch.equals(OperationalWatchService.modernReadyEpoch())) return;
        long now = SystemClock.elapsedRealtime();
        var pending = queue.pending();
        Set<UUID> revisions = new HashSet<>();
        for (var e : pending) revisions.add(e.revision());
        retries.retainAll(revisions);
        NotificationRelayPolicy policy = relaySettings.policy();
        long earliestWakeupMs = Long.MAX_VALUE;
        Set<UUID> heldRevisions = new HashSet<>();
        for (var entry : pending) {
            if (flights.size() >= 8) break;
            if (isRevisionInFlight(entry.revision())) continue;
            long retryDelay = retries.remainingDelayMs(entry.revision(), now);
            if (retryDelay == Long.MAX_VALUE) continue;
            if (retryDelay > 0L) {
                earliestWakeupMs = Math.min(earliestWakeupMs, retryDelay);
                continue;
            }
            if (!entry.removal()) {
                String pkg = entry.identity().sectionId();
                String appName = activeAppNames.getOrDefault(pkg, resolveAppDisplayName(pkg));
                long sectionRetryDelay = maybeSyncSectionInfo(pkg, appName, now);
                if (sectionRetryDelay > 0L && sectionRetryDelay < Long.MAX_VALUE) {
                    earliestWakeupMs = Math.min(earliestWakeupMs, sectionRetryDelay);
                }
                long holdRemaining = sectionSyncTracker.holdRemainingMs(pkg, now);
                if (holdRemaining > 0L) {
                    earliestWakeupMs = Math.min(earliestWakeupMs, holdRemaining);
                    heldRevisions.add(entry.revision());
                    continue;
                }
            }
            UUID request = UUID.randomUUID();
            byte[] stored = entry.payload();
            byte[] outgoing = !entry.removal() && !policy.includeImages() ? BulletinDistributorCodec.withoutImage(stored) : stored;
            String command;
            try {
                command = (entry.removal() ? "REMOVE_BULLETIN:" : "SEND_BULLETIN:")
                        + Base64.encodeToString(outgoing, Base64.NO_WRAP);
            } finally { if (outgoing != stored) wipe(outgoing); }
            if (!OperationalWatchService.sendCommand(command, request, epoch)) {
                retries.recordFailure(entry.revision(), now);
                DIAGNOSTICS.record(
                        System.currentTimeMillis(),
                        entry.identity().sectionId(),
                        NotificationDeliveryDiagnostics.EventKind.FAILED,
                        "send_unavailable");
                break;
            }
            flights.put(request, new Flight(entry.revision(), epoch, entry.identity().sectionId(), entry.removal()));
            DIAGNOSTICS.record(
                    System.currentTimeMillis(),
                    entry.identity().sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.QUEUED,
                    entry.removal() ? "removal" : "ok");
            android.util.Log.i("WatchNotification", "MIRROR_REQUEST_ENQUEUED id=" + request
                    + " removal=" + entry.removal() + "; receipt/effect unconfirmed.");
        }

        // Bug #13: inspect ALL future retry deadlines across pending revisions while excluding
        // in-flight and SectionInfo-held revisions so an early loop break never clobbers an
        // earlier retry timer and capacity-blocked/held due retries never busy-spin at 1ms.
        Set<UUID> excludedRevisions = new HashSet<>(heldRevisions);
        for (Flight flight : flights.values()) {
            excludedRevisions.add(flight.revision);
        }
        long earliestRetryMs = retries.earliestWakeupMs(revisions, excludedRevisions, now);
        if (earliestRetryMs < earliestWakeupMs) {
            earliestWakeupMs = earliestRetryMs;
        }

        // Opportunistically drain bounded background SectionInfo syncs (disabled/customized apps & retries)
        // without crowding out live bulletins.
        for (String pendingPkg : sectionSyncTracker.duePendingSyncs(now)) {
            if (sectionSyncTracker.inFlightCount() >= MAX_BACKGROUND_SECTION_IN_FLIGHT || flights.size() >= 8) {
                break;
            }
            String appName = activeAppNames.getOrDefault(pendingPkg, resolveAppDisplayName(pendingPkg));
            long sectionRetryDelay = maybeSyncSectionInfo(pendingPkg, appName, now);
            if (sectionRetryDelay > 0L && sectionRetryDelay < Long.MAX_VALUE) {
                earliestWakeupMs = Math.min(earliestWakeupMs, sectionRetryDelay);
            }
        }

        boolean sectionCapacityAvailable = sectionSyncTracker.inFlightCount() < MAX_BACKGROUND_SECTION_IN_FLIGHT
                && flights.size() < 8;
        long trackerRetryDelay = sectionSyncTracker.nextRetryDelayMs(now);
        if (trackerRetryDelay < Long.MAX_VALUE && (trackerRetryDelay > 0L || sectionCapacityAvailable)) {
            earliestWakeupMs = Math.min(earliestWakeupMs, Math.max(1L, trackerRetryDelay));
        }
        if (earliestWakeupMs != Long.MAX_VALUE) {
            main.removeCallbacks(retryFlush);
            main.postDelayed(retryFlush, Math.max(1L, earliestWakeupMs));
        }
    }

    private boolean isRevisionInFlight(UUID revision) {
        for (Flight flight : flights.values()) {
            if (flight.revision.equals(revision)) return true;
        }
        return false;
    }

    private void receipt(BridgeCommandCodec.Status status) {
        SectionFlight sectionFlight;
        synchronized (sectionSyncLock) {
            sectionFlight = sectionFlights.get(status.id());
        }
        if (sectionFlight != null) {
            if (!sectionFlight.epoch.equals(status.epoch()) || !sectionFlight.epoch.equals(epoch)) return;
            switch (status.stage()) {
                case APP_ACK_RECEIVED -> {
                    String ackedSection = null;
                    synchronized (sectionSyncLock) {
                        if (sectionFlights.remove(status.id()) != null && sectionFlight.epoch.equals(activeEpoch)) {
                            ackedSection = sectionSyncTracker.onAcked(status.id());
                        }
                    }
                    if (ackedSection != null) {
                        android.util.Log.i("WatchNotification",
                                "SECTION_INFO_SYNC_ACKED; identifiers/content logged=false.");
                        flush();
                    }
                }
                case REJECTED, EXPIRED, FAILED, UNKNOWN -> {
                    String failedSection = null;
                    String clearedNoRetry = null;
                    int attempts = 0;
                    synchronized (sectionSyncLock) {
                        if (sectionFlights.remove(status.id()) != null && sectionFlight.epoch.equals(activeEpoch)) {
                            if (sectionFlight.retryOnFailure) {
                                failedSection = sectionSyncTracker.onFailed(status.id(), SystemClock.elapsedRealtime());
                                if (failedSection != null) {
                                    attempts = sectionSyncTracker.attempts(failedSection);
                                }
                            } else {
                                clearedNoRetry = sectionSyncTracker.onFailedWithoutRetry(status.id());
                            }
                        }
                    }
                    if (failedSection != null) {
                        android.util.Log.i("WatchNotification", "SECTION_INFO_SYNC_RETRY_PENDING attempts="
                                + attempts + "; identifiers/content logged=false.");
                        flush();
                    } else if (clearedNoRetry != null) {
                        flush();
                    }
                }
                default -> { }
            }
            return;
        }
        Flight flight = flights.get(status.id());
        if (flight == null || !flight.epoch.equals(status.epoch()) || !flight.epoch.equals(epoch)) return;
        switch (status.stage()) {
            case APP_ACK_RECEIVED -> {
                flights.remove(status.id());
                retries.remove(flight.revision);
                boolean saved = commit(next -> next.acknowledge(flight.revision));
                DIAGNOSTICS.record(
                        System.currentTimeMillis(),
                        flight.sectionId,
                        NotificationDeliveryDiagnostics.EventKind.APP_ACK,
                        flight.removal ? "removal" : "ok");
                android.util.Log.i("WatchNotification", "MIRROR_IDS_RECEIPT id=" + status.id()
                        + " persisted=" + saved + "; visible/applied inferred=false.");
                flush();
            }
            case REJECTED, EXPIRED, FAILED, UNKNOWN -> {
                flights.remove(status.id());
                int attempts = retries.recordFailure(flight.revision, SystemClock.elapsedRealtime());
                NotificationDeliveryDiagnostics.EventKind diagKind = switch (status.stage()) {
                    case REJECTED -> NotificationDeliveryDiagnostics.EventKind.REJECTED;
                    case EXPIRED -> NotificationDeliveryDiagnostics.EventKind.EXPIRED;
                    default -> NotificationDeliveryDiagnostics.EventKind.FAILED;
                };
                String detailCode = switch (status.stage()) {
                    case REJECTED -> "rejected";
                    case EXPIRED -> "timeout";
                    case FAILED -> "failed";
                    default -> "unknown";
                };
                DIAGNOSTICS.record(System.currentTimeMillis(), flight.sectionId, diagKind, detailCode);
                android.util.Log.i("WatchNotification", "MIRROR_RETRY_PENDING id=" + status.id()
                        + " attempt=" + attempts + "; nextEpoch="
                        + (attempts >= NotificationRelayHelpers.MAX_ATTEMPTS_PER_EPOCH) + ".");
                flush();
            }
            default -> { }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        destroyed = false;
        active = this;
        relaySettings = new NotificationRelaySettings(this);
        BridgeIpcDispatcher.getInstance().setNotificationActionLabels(
                getString(R.string.reply), getString(R.string.send));
        enqueueIo(this::initializeQueue);
        BridgeIpcDispatcher.getInstance().addNotificationListener(this);
    }

    @Override
    public void onDestroy() {
        BridgeNotificationCalls.clear(this);
        destroyed = true;
        androidListenerConnected = false;
        OperationalWatchService.refreshMedia();
        BridgeIpcDispatcher.getInstance().removeNotificationListener(this);
        if (active == this) active = null;
        clearDiagnostics();
        listenerReady = false;
        synchronized (sectionSyncLock) {
            activeEpoch = null;
            sectionSyncTracker.reset();
            sectionFlights.clear();
        }
        cachedPendingCount = 0;
        main.removeCallbacksAndMessages(null);
        activeBulletins.clear();
        activeAppNames.clear();
        mediaGenerations.invalidateAll();
        mediaCache.clear();
        mediaExecutor.shutdownNow();
        io.execute(() -> {
            flights.clear();
            retries.clear();
            activeBulletins.clear();
            activeAppNames.clear();
            clearActiveBaseFingerprints();
            clearActiveMediaBaseFingerprints();
            clearActiveImageDescriptors();
            screenOnSuppressed.clear();
            watchDismissSuppressor.clear();
            groupChildTracker.clear();
            mediaGenerations.invalidateAll();
            mediaCache.clear();
            synchronized (sectionSyncLock) {
                sectionSyncTracker.reset();
                sectionFlights.clear();
            }
            if (queue != null) {
                queue.destroy();
                queue = null;
            }
            store = null;
            queuePairing = null;
            queueUnpairEpoch = 0L;
            if (active == null || active == this) {
                clearDiagnostics();
            }
        });
        io.shutdown();
        CompanionSessionState.notificationRelayChanged();
        super.onDestroy();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        androidListenerConnected = true;
        OperationalWatchService.refreshMedia();
        CompanionSessionState.notificationRelayChanged();
        StatusBarNotification[] snapshot;
        RankingMap rankingMap;
        try {
            snapshot = getActiveNotifications();
            rankingMap = getCurrentRanking();
        } catch (RuntimeException denied) {
            listenerReady = false;
            return;
        }
        if (snapshot == null) {
            listenerReady = false;
            return;
        }
        Set<String> callKeys = new HashSet<>();
        for (StatusBarNotification notification : snapshot) {
            if (notification != null && BridgeNotificationCalls.posted(this, notification)) {
                callKeys.add(notification.getKey());
            }
        }
        BridgeNotificationCalls.reconcile(this, callKeys);
        enqueueIo(() -> reconcileSnapshot(snapshot, rankingMap, true, callKeys));
    }

    @Override
    public void onListenerDisconnected() {
        BridgeNotificationCalls.clear(this);
        androidListenerConnected = false;
        OperationalWatchService.refreshMedia();
        listenerReady = false;
        activeBulletins.clear();
        activeAppNames.clear();
        mediaGenerations.invalidateAll();
        mediaCache.clear();
        enqueueIo(() -> {
            flights.clear();
            retries.clear();
            activeBulletins.clear();
            activeAppNames.clear();
            clearActiveBaseFingerprints();
            clearActiveMediaBaseFingerprints();
            clearActiveImageDescriptors();
            screenOnSuppressed.clear();
            watchDismissSuppressor.clear();
            groupChildTracker.clear();
            mediaGenerations.invalidateAll();
            mediaCache.clear();
            synchronized (sectionSyncLock) {
                sectionSyncTracker.reset();
                sectionFlights.clear();
            }
        });
        CompanionSessionState.notificationRelayChanged();
        super.onListenerDisconnected();
    }

    private void reconcilePolicyChange() {
        if (!androidListenerConnected) return;
        main.post(() -> {
            if (destroyed || active != this || !androidListenerConnected) return;
            StatusBarNotification[] snapshot;
            RankingMap rankingMap;
            try {
                snapshot = getActiveNotifications();
                rankingMap = getCurrentRanking();
            } catch (RuntimeException unavailable) {
                return;
            }
            if (snapshot != null) {
                Set<String> callKeys = BridgeNotificationCalls.keys();
                enqueueIo(() -> reconcileSnapshot(snapshot, rankingMap, false, callKeys));
            }
        });
    }

    private record AsyncMediaRequest(
            PreparedMetadata meta,
            String imageDescriptor,
            boolean needImage,
            byte[] cachedImage,
            String avatarDescriptor,
            boolean needAvatar,
            byte[] cachedAvatar,
            WatchSectionIconProfile profile,
            long generation,
            boolean mediaUpdateCandidate) {
        void clear() {
            meta.clear();
            wipe(cachedImage);
            wipe(cachedAvatar);
        }
    }

    private void reconcileSnapshot(StatusBarNotification[] snapshot, RankingMap rankingMap,
            boolean resetEpochIfUnset, Set<String> callKeys) {
        long reconcileUnpairEpoch = UNPAIR_EPOCH.get();
        if (!initializeQueue()) return;
        if (UNPAIR_EPOCH.get() != reconcileUnpairEpoch) return;
        mediaGenerations.invalidateAll();
        long now = SystemClock.elapsedRealtime();
        NotificationRelayPolicy policy = relaySettings.policy();
        WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(
                OperationalWatchService.pairedWatchProductType());

        List<NotificationRelayHelpers.GroupNotificationEntry> groupEntries = new ArrayList<>();
        Set<String> presentKeys = new HashSet<>();
        for (StatusBarNotification sbn : snapshot) {
            if (sbn == null) continue;
            presentKeys.add(sbn.getKey());
            if (callKeys.contains(sbn.getKey())) continue;
            Notification n = sbn.getNotification();
            if (n != null && !sbn.isOngoing()
                    && (n.flags & (Notification.FLAG_ONGOING_EVENT
                    | Notification.FLAG_FOREGROUND_SERVICE
                    | Notification.FLAG_LOCAL_ONLY)) == 0) {
                groupEntries.add(new NotificationRelayHelpers.GroupNotificationEntry(
                        sbn.getKey(),
                        sbn.getPackageName(),
                        effectiveGroupKey(sbn),
                        (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0));
            }
        }
        groupChildTracker.resetFromSnapshot(groupEntries);
        screenOnSuppressed.retainKeys(presentKeys);

        Set<String> currentAllowedKeys = new HashSet<>();
        List<PreparedPost> preparedPosts = new ArrayList<>();
        List<AsyncMediaRequest> deferredMedia = new ArrayList<>();
        Map<String, StatusBarNotification> previousActive = new HashMap<>(activeBulletins);
        Map<String, String> previousImageDescriptors = new HashMap<>(activeImageDescriptors);
        Map<String, Long> previousImageContentHashes = new HashMap<>(activeImageContentHashes);
        Map<String, StatusBarNotification> preservedSnapshotActive = new HashMap<>();
        boolean includeImages = policy.includeImages();

        for (StatusBarNotification sbn : snapshot) {
            if (sbn == null || callKeys.contains(sbn.getKey())) continue;
            String key = sbn.getKey();
            String pkg = sbn.getPackageName();
            Notification n = sbn.getNotification();
            boolean isSummary = n != null && (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
            boolean hasGroupChild = isSummary
                    && groupChildTracker.hasNonSummaryChild(pkg, effectiveGroupKey(sbn), key);
            if (eligibleSource(sbn, hasGroupChild)) {
                String appName = resolveAppDisplayName(pkg);
                activeAppNames.put(pkg, appName);
                relaySettings.remember(pkg, appName);
            }
            NotificationListenerService.Ranking ranking = rankingFor(sbn, rankingMap);
            if (!isNotificationEligible(sbn, policy, ranking, hasGroupChild)) continue;

            PreparedMetadata meta = prepareMetadata(sbn, ranking, policy, true, false);
            if (meta == null) continue;

            // Bug #11: never flood Watch with notifications intentionally skipped while screen was on.
            if (screenOnSuppressed.isSuppressed(key, meta.baseFingerprint)) {
                if (queue.hasActive(key)) {
                    currentAllowedKeys.add(key);
                    preservedSnapshotActive.put(key, sbn);
                }
                meta.clear();
                continue;
            }

            String imageDesc = includeImages
                    ? NotificationImageExtractor.describeImageSource(n)
                    : null;
            boolean baseUnchanged = queue.hasActive(key)
                    && matchesActiveBaseFingerprint(key, meta.baseFingerprint);
            boolean mediaBaseUnchanged = queue.hasActive(key)
                    && matchesActiveMediaBaseFingerprint(key, meta.mediaBaseFingerprint);
            boolean imageUnchanged = !includeImages
                    || Objects.equals(activeImageDescriptors.get(key), imageDesc);

            // Bug #16: if an active card's base content/postTime/actions and image source did not
            // change, keep it intact without re-extracting images or spamming UPDATE_TYPE_MODIFY.
            if (baseUnchanged && imageUnchanged) {
                currentAllowedKeys.add(key);
                preservedSnapshotActive.put(key, sbn);
                meta.clear();
                continue;
            }
            boolean mediaUpdateCandidate = mediaBaseUnchanged && includeImages;

            String avatarDesc = NotificationImageExtractor.describeAvatarSource(n, profile);
            if (meta.content.empty() && imageDesc == null) {
                meta.clear();
                continue;
            }

            NotificationRelayHelpers.MediaCache.Lookup imageLookup = imageDesc == null
                    ? new NotificationRelayHelpers.MediaCache.Lookup(true, null)
                    : mediaCache.get(new NotificationRelayHelpers.MediaCacheKey(key, meta.postTimeMs, imageDesc));
            NotificationRelayHelpers.MediaCache.Lookup avatarLookup = avatarDesc == null
                    ? new NotificationRelayHelpers.MediaCache.Lookup(true, null)
                    : mediaCache.get(new NotificationRelayHelpers.MediaCacheKey(key, meta.postTimeMs, avatarDesc));

            if (!imageLookup.hit() || !avatarLookup.hit()) {
                // Keep active key in currentAllowedKeys so reconcile never falsely removes it while media loads.
                if (queue.hasActive(key)) {
                    currentAllowedKeys.add(key);
                    preservedSnapshotActive.put(key, previousActive.getOrDefault(key, sbn));
                }
                long gen = mediaGenerations.nextGeneration(key);
                deferredMedia.add(new AsyncMediaRequest(
                        meta,
                        imageDesc,
                        !imageLookup.hit(),
                        imageLookup.bytes(),
                        avatarDesc,
                        !avatarLookup.hit(),
                        avatarLookup.bytes(),
                        profile,
                        gen,
                        mediaUpdateCandidate));
                continue;
            }

            if (meta.content.empty() && imageLookup.bytes() == null
                    && NotificationRelayHelpers.evaluateMissingImageUpdate(
                            mediaUpdateCandidate,
                            queue.hasActive(key),
                            false,
                            imageDesc != null,
                            true,
                            includeImages) == NotificationRelayHelpers.MissingImageAction.UPSERT) {
                meta.clear();
                wipe(avatarLookup.bytes());
                continue;
            }

            Long imageContentHash = imageLookup.bytes() == null
                    ? null : NotificationRelayHelpers.imageContentHash(imageLookup.bytes());
            boolean mediaOnlyUpdate = NotificationRelayHelpers.isMediaOnlyUpdate(
                    mediaUpdateCandidate,
                    queue.hasActive(key),
                    activeImageDescriptors.get(key),
                    imageDesc,
                    activeImageContentHashes.get(key),
                    imageContentHash);
            byte[] fullFingerprint = NotificationRelayHelpers.computeFingerprint(meta.fingerprintInput, imageLookup.bytes());
            BulletinDistributorCodec.SectionIcon avatarIcon =
                    NotificationImageExtractor.wrapAvatarPng(avatarLookup.bytes(), profile);
            wipe(avatarLookup.bytes());
            currentAllowedKeys.add(key);
            preparedPosts.add(new PreparedPost(
                    meta,
                    imageLookup.bytes(),
                    avatarIcon,
                    fullFingerprint,
                    imageDesc,
                    mediaUpdateCandidate,
                    mediaOnlyUpdate));
        }

        List<String> consumedWatchDismissKeys = new ArrayList<>();
        Set<String> upsertedKeys = new HashSet<>();
        Set<String> unchangedKeys = new HashSet<>();
        Set<String> preservedFailedMediaKeys = new HashSet<>();
        try {
            boolean committed = commit(next -> {
                boolean changed = false;
                consumedWatchDismissKeys.clear();
                upsertedKeys.clear();
                unchangedKeys.clear();
                preservedFailedMediaKeys.clear();
                for (var entry : next.entries()) {
                    String entryKey = entry.identity().androidKey();
                    if (!entry.removal() && !currentAllowedKeys.contains(entryKey)) {
                        if (watchDismissSuppressor.isSuppressed(entryKey, entry.identity().publisherId(), now)) {
                            changed |= next.discardActive(entryKey);
                            consumedWatchDismissKeys.add(entryKey);
                        } else {
                            changed |= next.remove(entryKey);
                        }
                    }
                }
                for (PreparedPost post : preparedPosts) {
                    String key = post.meta.bulletinKey;
                    NotificationRelayHelpers.MissingImageAction missingAction =
                            NotificationRelayHelpers.evaluateMissingImageUpdate(
                                    post.mediaUpdateCandidate,
                                    next.hasActive(key),
                                    post.image != null && post.image.length > 0,
                                    post.imageDescriptor != null,
                                    true,
                                    includeImages);
                    if (missingAction == NotificationRelayHelpers.MissingImageAction.PRESERVE_AND_RECORD_FAILED_SOURCE) {
                        preservedFailedMediaKeys.add(key);
                        continue;
                    }
                    if (missingAction == NotificationRelayHelpers.MissingImageAction.PRESERVE_FOR_RETRY) {
                        continue;
                    }
                    if (post.meta.content.empty() && (post.image == null || post.image.length == 0)) {
                        continue;
                    }
                    boolean delivered = next.hasDelivered(key);
                    NotificationRelayHelpers.AlertingDecision alerting =
                            resolveAlertingForMetadata(post.meta, delivered, post.mediaOnlyUpdate);
                    try {
                        boolean postChanged = next.upsert(key, post.meta.pkg, post.fingerprint, identity ->
                                encodeBulletinPayload(post.meta, identity, alerting, post.image, post.avatarIcon));
                        changed |= postChanged;
                        if (postChanged) {
                            upsertedKeys.add(key);
                            unchangedKeys.remove(key);
                        } else if (!upsertedKeys.contains(key)) {
                            unchangedKeys.add(key);
                        }
                    } catch (RuntimeException rejected) {
                        android.util.Log.w("WatchNotification", "MIRROR_POST_REJECTED; contentLogged=false.");
                    }
                }
                return changed;
            });

            if (destroyed || active != this || UNPAIR_EPOCH.get() != reconcileUnpairEpoch) {
                for (AsyncMediaRequest asyncReq : deferredMedia) {
                    asyncReq.clear();
                }
                return;
            }

            Set<String> postCommitActiveKeys = new HashSet<>();
            if (queue != null) {
                for (var entry : queue.entries()) {
                    if (!entry.removal()) {
                        postCommitActiveKeys.add(entry.identity().androidKey());
                    }
                }
            }
            Map<String, StatusBarNotification> candidateActive = new HashMap<>();
            Map<String, byte[]> candidateBaseFingerprints = new HashMap<>();
            Map<String, byte[]> candidateMediaBaseFingerprints = new HashMap<>();
            Map<String, String> candidateImageDescriptors = new HashMap<>();
            Map<String, Long> candidateImageContentHashes = new HashMap<>();
            for (PreparedPost post : preparedPosts) {
                candidateActive.put(post.meta.bulletinKey, post.meta.sbn);
                candidateBaseFingerprints.put(post.meta.bulletinKey, post.meta.baseFingerprint);
                candidateMediaBaseFingerprints.put(post.meta.bulletinKey, post.meta.mediaBaseFingerprint);
                candidateImageDescriptors.put(post.meta.bulletinKey, post.imageDescriptor);
                candidateImageContentHashes.put(post.meta.bulletinKey,
                        post.image == null ? null : NotificationRelayHelpers.imageContentHash(post.image));
            }
            NotificationRelayHelpers.ReconcilePostCommitResult<StatusBarNotification> projected =
                    NotificationRelayHelpers.resolveReconcilePostCommit(
                            postCommitActiveKeys,
                            committed,
                            upsertedKeys,
                            unchangedKeys,
                            preservedFailedMediaKeys,
                            consumedWatchDismissKeys,
                            previousActive,
                            activeBaseFingerprints,
                            activeMediaBaseFingerprints,
                            previousImageDescriptors,
                            previousImageContentHashes,
                            preservedSnapshotActive,
                            candidateActive,
                            candidateBaseFingerprints,
                            candidateMediaBaseFingerprints,
                            candidateImageDescriptors,
                            candidateImageContentHashes);
            activeBulletins.clear();
            activeBulletins.putAll(projected.activeBulletins());
            clearActiveBaseFingerprints();
            activeBaseFingerprints.putAll(projected.activeBaseFingerprints());
            clearActiveMediaBaseFingerprints();
            activeMediaBaseFingerprints.putAll(projected.activeMediaBaseFingerprints());
            activeImageDescriptors.clear();
            activeImageDescriptors.putAll(projected.activeImageDescriptors());
            activeImageContentHashes.clear();
            activeImageContentHashes.putAll(projected.activeImageContentHashes());
            for (String dismissKey : projected.watchDismissKeysToClear()) {
                watchDismissSuppressor.clearKey(dismissKey);
            }
            if (committed) {
                for (PreparedPost post : preparedPosts) {
                    String key = post.meta.bulletinKey;
                    if (upsertedKeys.contains(key) && post.image != null) {
                        recordImageAttached(post.meta.pkg, post.imageDescriptor, post.image);
                    }
                }
            }
        } finally {
            for (PreparedPost post : preparedPosts) post.clear();
        }

        for (AsyncMediaRequest asyncReq : deferredMedia) {
            dispatchAsyncMediaExtraction(asyncReq);
        }

        if (resetEpochIfUnset && epoch == null) {
            UUID currentReady = OperationalWatchService.modernReadyEpoch();
            if (currentReady != null) {
                epoch = currentReady;
                List<String> reconnectPackages = relaySettings.customizedOrBlockedPackages(MAX_RECONNECT_SECTION_SYNCS);
                synchronized (sectionSyncLock) {
                    activeEpoch = currentReady;
                    for (String pkg : reconnectPackages) {
                        sectionSyncTracker.markPendingSync(pkg);
                    }
                }
            }
        }
        listenerReady = true;
        CompanionSessionState.notificationRelayChanged();
        android.util.Log.i("WatchNotification", "MIRROR_RECONCILED active=" + activeBulletins.size()
                + " pending=" + cachedPendingCount + "; originalAndroidActions=true.");
        flush();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        onNotificationPosted(sbn, getCurrentRanking());
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
        if (sbn == null) return;
        OperationalWatchService.clockNotificationChanged(sbn.getPackageName());
        if (BridgeNotificationCalls.posted(this, sbn)) {
            enqueueIo(() -> handleRemovedOnIo(sbn.getKey()));
            return;
        }
        boolean shadeHasGroupChild = (sbn.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0
                && hasActiveGroupChildInShade(sbn);
        enqueueIo(() -> handlePostedOnIo(sbn, rankingMap, shadeHasGroupChild));
    }

    private boolean hasActiveGroupChildInShade(StatusBarNotification summarySbn) {
        if (!androidListenerConnected) {
            return false;
        }
        String pkg = summarySbn.getPackageName();
        String groupKey = effectiveGroupKey(summarySbn);
        if (pkg == null || groupKey == null) {
            return false;
        }
        try {
            StatusBarNotification[] activeList = getActiveNotifications();
            if (activeList == null) {
                return false;
            }
            for (StatusBarNotification other : activeList) {
                if (other == null || other.getKey().equals(summarySbn.getKey())) continue;
                Notification otherN = other.getNotification();
                if (otherN == null || (otherN.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                if (other.isOngoing() || (otherN.flags & (Notification.FLAG_ONGOING_EVENT
                        | Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_LOCAL_ONLY)) != 0) continue;
                if (pkg.equals(other.getPackageName()) && groupKey.equals(effectiveGroupKey(other))) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private void handlePostedOnIo(
            StatusBarNotification sbn,
            RankingMap rankingMap,
            boolean shadeHasGroupChild) {
        String key = sbn.getKey();
        String pkg = sbn.getPackageName();
        Notification n = sbn.getNotification();
        boolean isSummary = n != null && (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        String groupKey = effectiveGroupKey(sbn);
        if (n != null && !sbn.isOngoing()
                && (n.flags & (Notification.FLAG_ONGOING_EVENT
                | Notification.FLAG_FOREGROUND_SERVICE
                | Notification.FLAG_LOCAL_ONLY)) == 0) {
            groupChildTracker.record(key, pkg, groupKey, isSummary);
        } else {
            groupChildTracker.remove(key);
        }
        boolean hasGroupChild = isSummary
                && (shadeHasGroupChild || groupChildTracker.hasNonSummaryChild(pkg, groupKey, key));

        NotificationListenerService.Ranking ranking = rankingFor(sbn, rankingMap);
        NotificationRelayHelpers.EligibilityInput eligibility = buildEligibilityInput(sbn, ranking, hasGroupChild);
        if (NotificationRelayHelpers.isEligibleSource(eligibility)) {
            String appName = resolveAppDisplayName(pkg);
            activeAppNames.put(pkg, appName);
            relaySettings.remember(pkg, appName);
        }

        NotificationRelayPolicy policy = relaySettings.policy();
        boolean phoneUnlocked = isPhoneUnlockedAndInteractive();
        boolean currentlyActive = queue != null && queue.hasActive(key);
        NotificationRelayHelpers.PostAction transition = NotificationRelayHelpers.evaluatePostTransition(
                eligibility, policy, phoneUnlocked, currentlyActive);

        // Bug #15: any transition into an ineligible state (ongoing/progress/LOCAL_ONLY/IMPORTANCE_MIN/etc.)
        // must remove an already-mirrored card from Watch.
        if (transition == NotificationRelayHelpers.PostAction.REMOVE_ACTIVE
                || transition == NotificationRelayHelpers.PostAction.IGNORE) {
            mediaGenerations.invalidate(key);
            screenOnSuppressed.remove(key);
            if (transition == NotificationRelayHelpers.PostAction.REMOVE_ACTIVE) {
                handleRemovedOnIo(key);
            }
            return;
        }

        // Bug #17: if a non-summary child arrives after a previously-mirrored (or media-loading)
        // childless summary for the same (pkg, groupKey), invalidate any in-flight summary media
        // generation unconditionally and retire the now-redundant summary card if already active.
        if (!isSummary) {
            for (String summaryKey : NotificationRelayHelpers.invalidateSummariesForGroup(
                    groupChildTracker, mediaGenerations, pkg, groupKey, key)) {
                if (queue != null && queue.hasActive(summaryKey)) {
                    handleRemovedOnIo(summaryKey);
                }
            }
        }

        // Bug #11: ScreenOnMode.SKIP records suppressed fingerprint without flooding on reconcile
        // and keeps activeBulletins fresh for cards already active on Watch.
        if (transition == NotificationRelayHelpers.PostAction.SKIP_SCREEN_ON) {
            mediaGenerations.invalidate(key);
            PreparedMetadata skippedMeta = prepareMetadata(sbn, ranking, policy, false, true);
            if (skippedMeta != null) {
                try {
                    screenOnSuppressed.record(key, skippedMeta.baseFingerprint);
                } finally {
                    skippedMeta.clear();
                }
            }
            if (queue != null && queue.hasActive(key)) {
                activeBulletins.put(key, sbn);
            }
            return;
        }

        screenOnSuppressed.remove(key);
        if (!initializeQueue()) {
            return;
        }

        PreparedMetadata meta = prepareMetadata(sbn, ranking, policy, false, phoneUnlocked);
        if (meta == null) {
            mediaGenerations.invalidate(key);
            if (queue.hasActive(key)) handleRemovedOnIo(key);
            return;
        }

        WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(
                OperationalWatchService.pairedWatchProductType());
        String imageDesc = policy.includeImages()
                ? NotificationImageExtractor.describeImageSource(n)
                : null;
        String avatarDesc = NotificationImageExtractor.describeAvatarSource(n, profile);
        if (meta.content.empty() && imageDesc == null) {
            meta.clear();
            mediaGenerations.invalidate(key);
            if (queue.hasActive(key)) handleRemovedOnIo(key);
            return;
        }
        boolean mediaBaseUnchanged = currentlyActive
                && matchesActiveMediaBaseFingerprint(key, meta.mediaBaseFingerprint);
        boolean mediaUpdateCandidate = mediaBaseUnchanged && policy.includeImages();

        NotificationRelayHelpers.MediaCache.Lookup imageLookup = imageDesc == null
                ? new NotificationRelayHelpers.MediaCache.Lookup(true, null)
                : mediaCache.get(new NotificationRelayHelpers.MediaCacheKey(key, meta.postTimeMs, imageDesc));
        NotificationRelayHelpers.MediaCache.Lookup avatarLookup = avatarDesc == null
                ? new NotificationRelayHelpers.MediaCache.Lookup(true, null)
                : mediaCache.get(new NotificationRelayHelpers.MediaCacheKey(key, meta.postTimeMs, avatarDesc));

        if (imageLookup.hit() && avatarLookup.hit()) {
            mediaGenerations.nextGeneration(key);
            commitPreparedPostOnIo(
                    meta,
                    imageLookup.bytes(),
                    avatarLookup.bytes(),
                    profile,
                    imageDesc,
                    mediaUpdateCandidate,
                    imageDesc != null,
                    true,
                    policy.includeImages());
            return;
        }

        // Bug #21: offload slow ContentResolver decoding/resizing off watch-notification-io.
        long gen = mediaGenerations.nextGeneration(key);
        dispatchAsyncMediaExtraction(new AsyncMediaRequest(
                meta,
                imageDesc,
                !imageLookup.hit(),
                imageLookup.bytes(),
                avatarDesc,
                !avatarLookup.hit(),
                avatarLookup.bytes(),
                profile,
                gen,
                mediaUpdateCandidate));
    }

    private void dispatchAsyncMediaExtraction(AsyncMediaRequest request) {
        if (destroyed || mediaExecutor.isShutdown()) {
            request.clear();
            return;
        }
        try {
            mediaExecutor.execute(() -> {
                byte[] extractedImage = request.cachedImage;
                byte[] extractedAvatar = request.cachedAvatar;
                boolean extractedImageFresh = false;
                boolean extractedAvatarFresh = false;
                boolean handedOff = false;
                try {
                    if (destroyed || active != this
                            || !mediaGenerations.isCurrent(request.meta.bulletinKey, request.generation)) {
                        return;
                    }
                    Notification n = request.meta.sbn.getNotification();
                    if (request.needImage && request.imageDescriptor != null) {
                        NotificationImageExtractor.Extraction extraction =
                                NotificationImageExtractor.extractResult(this, n);
                        extractedImage = extraction.bytes();
                        extractedImageFresh = true;
                        if (extractedImage == null) {
                            String detail = extraction.diagnosticCode();
                            if (detail != null) {
                                DIAGNOSTICS.record(
                                        System.currentTimeMillis(),
                                        request.meta.pkg,
                                        NotificationDeliveryDiagnostics.EventKind.IMAGE_DROPPED,
                                        detail);
                                android.util.Log.i("WatchNotification", "MIRROR_IMAGE_DROPPED detail="
                                        + detail + "; contentLogged=false.");
                            }
                        }
                    }
                    if (destroyed || active != this
                            || !mediaGenerations.isCurrent(request.meta.bulletinKey, request.generation)) {
                        return;
                    }
                    if (request.needAvatar && request.avatarDescriptor != null) {
                        extractedAvatar = NotificationImageExtractor.extractAvatarPngBytes(this, n, request.profile);
                        extractedAvatarFresh = true;
                    }
                    if (destroyed || active != this
                            || !mediaGenerations.isCurrent(request.meta.bulletinKey, request.generation)) {
                        return;
                    }
                    final byte[] finalImage = extractedImage;
                    final byte[] finalAvatar = extractedAvatar;
                    final boolean cacheImage = extractedImageFresh;
                    final boolean cacheAvatar = extractedAvatarFresh;
                    final boolean imageDescriptorAvailable = extractedImageFresh || !request.needImage;
                    if (!destroyed && !io.isShutdown()) {
                        io.execute(() -> {
                            if (destroyed || active != this || !listenerReady
                                    || !mediaGenerations.isCurrent(request.meta.bulletinKey, request.generation)) {
                                request.meta.clear();
                                wipe(finalImage);
                                wipe(finalAvatar);
                                return;
                            }
                            NotificationRelayPolicy latestPolicy = relaySettings.policy();
                            if (!latestPolicy.allows(request.meta.pkg)) {
                                request.meta.clear();
                                wipe(finalImage);
                                wipe(finalAvatar);
                                return;
                            }
                            if (cacheImage && latestPolicy.includeImages() && request.imageDescriptor != null) {
                                mediaCache.put(
                                        new NotificationRelayHelpers.MediaCacheKey(
                                                request.meta.bulletinKey, request.meta.postTimeMs, request.imageDescriptor),
                                        finalImage);
                            }
                            if (cacheAvatar && request.avatarDescriptor != null) {
                                mediaCache.put(
                                        new NotificationRelayHelpers.MediaCacheKey(
                                                request.meta.bulletinKey, request.meta.postTimeMs, request.avatarDescriptor),
                                        finalAvatar);
                            }
                            byte[] effectiveImage = latestPolicy.includeImages() ? finalImage : null;
                            if (effectiveImage != finalImage) {
                                wipe(finalImage);
                            }
                            String effectiveDescriptor = latestPolicy.includeImages()
                                    ? (imageDescriptorAvailable ? request.imageDescriptor : null)
                                    : null;
                            commitPreparedPostOnIo(
                                    request.meta,
                                    effectiveImage,
                                    finalAvatar,
                                    request.profile,
                                    effectiveDescriptor,
                                    request.mediaUpdateCandidate,
                                    request.imageDescriptor != null,
                                    imageDescriptorAvailable,
                                    latestPolicy.includeImages());
                        });
                        handedOff = true;
                    }
                } catch (RuntimeException | OutOfMemoryError ignored) {
                } finally {
                    if (!handedOff) {
                        request.meta.clear();
                        wipe(extractedImage);
                        wipe(extractedAvatar);
                    }
                }
            });
        } catch (RejectedExecutionException saturated) {
            if (destroyed || mediaExecutor.isShutdown()) {
                request.clear();
                return;
            }
            // Never drop notification text when media executor is saturated. Do not mark an
            // unextracted descriptor as delivered so a later reconcile can retry.
            boolean includeImagesNow = relaySettings.policy().includeImages();
            byte[] effectiveCachedImage = includeImagesNow ? request.cachedImage : null;
            if (effectiveCachedImage != request.cachedImage) {
                wipe(request.cachedImage);
            }
            commitPreparedPostOnIo(
                    request.meta,
                    effectiveCachedImage,
                    request.cachedAvatar,
                    request.profile,
                    includeImagesNow && !request.needImage ? request.imageDescriptor : null,
                    request.mediaUpdateCandidate,
                    request.imageDescriptor != null,
                    !request.needImage,
                    includeImagesNow);
        }
    }

    private void commitPreparedPostOnIo(
            PreparedMetadata meta,
            byte[] imageBytes,
            byte[] avatarPngBytes,
            WatchSectionIconProfile profile,
            String imageDescriptor,
            boolean mediaUpdateCandidate,
            boolean hadImageSource,
            boolean imageAttempted,
            boolean includeImagesNow) {
        byte[] fullFingerprint = null;
        try {
            if (!initializeQueue()) {
                return;
            }
            String key = meta.bulletinKey;
            boolean activeCard = queue != null && queue.hasActive(key);
            boolean hasImageBytes = imageBytes != null && imageBytes.length > 0;
            NotificationRelayHelpers.MissingImageAction missingAction =
                    NotificationRelayHelpers.evaluateMissingImageUpdate(
                            mediaUpdateCandidate,
                            activeCard,
                            hasImageBytes,
                            hadImageSource,
                            imageAttempted,
                            includeImagesNow);
            if (missingAction == NotificationRelayHelpers.MissingImageAction.PRESERVE_AND_RECORD_FAILED_SOURCE) {
                activeBulletins.put(key, meta.sbn);
                storeActiveBaseFingerprint(key, meta.baseFingerprint);
                storeActiveMediaBaseFingerprint(key, meta.mediaBaseFingerprint);
                if (imageDescriptor != null) {
                    storeActiveImageDescriptor(key, imageDescriptor);
                }
                return;
            }
            if (missingAction == NotificationRelayHelpers.MissingImageAction.PRESERVE_FOR_RETRY) {
                return;
            }
            if (meta.content.empty() && !hasImageBytes) {
                if (activeCard) {
                    handleRemovedOnIo(key);
                }
                return;
            }
            Long candidateContentHash = hasImageBytes
                    ? NotificationRelayHelpers.imageContentHash(imageBytes) : null;
            boolean mediaOnlyUpdate = NotificationRelayHelpers.isMediaOnlyUpdate(
                    mediaUpdateCandidate,
                    activeCard,
                    activeImageDescriptors.get(key),
                    imageDescriptor,
                    activeImageContentHashes.get(key),
                    candidateContentHash);
            fullFingerprint = NotificationRelayHelpers.computeFingerprint(meta.fingerprintInput, imageBytes);
            BulletinDistributorCodec.SectionIcon avatarIcon =
                    NotificationImageExtractor.wrapAvatarPng(avatarPngBytes, profile);
            boolean delivered = queue.hasDelivered(key);
            NotificationRelayHelpers.AlertingDecision alerting =
                    resolveAlertingForMetadata(meta, delivered, mediaOnlyUpdate);
            final byte[] fp = fullFingerprint;
            boolean unchanged = queue.entries().stream().anyMatch(entry -> !entry.removal()
                    && entry.identity().androidKey().equals(key)
                    && Arrays.equals(entry.fingerprint(), fp));
            boolean saved = commit(next -> next.upsert(key, meta.pkg, fp, identity ->
                    encodeBulletinPayload(meta, identity, alerting, imageBytes, avatarIcon)));
            if (saved || unchanged) {
                activeBulletins.put(key, meta.sbn);
                storeActiveBaseFingerprint(key, meta.baseFingerprint);
                storeActiveMediaBaseFingerprint(key, meta.mediaBaseFingerprint);
                storeActiveImageDescriptor(key, imageDescriptor);
                storeActiveImageContentHash(key, candidateContentHash);
                if (saved) {
                    watchDismissSuppressor.clearKey(meta.bulletinKey);
                }
                if (saved && imageBytes != null) {
                    recordImageAttached(meta.pkg, imageDescriptor, imageBytes);
                }
            } else if (queue != null && queue.hasActive(meta.bulletinKey)) {
                // Bug #14: keep prior activeBulletins entry intact when commit fails for an active card.
                activeBulletins.putIfAbsent(meta.bulletinKey, meta.sbn);
            } else {
                activeBulletins.remove(meta.bulletinKey);
            }
            flush();
        } catch (Exception invalid) {
            android.util.Log.w("WatchNotification", "MIRROR_POST_REJECTED; contentLogged=false.");
        } finally {
            meta.clear();
            wipe(imageBytes);
            wipe(avatarPngBytes);
            wipe(fullFingerprint);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) {
            OperationalWatchService.clockNotificationChanged(sbn.getPackageName());
            String key = sbn.getKey();
            BridgeNotificationCalls.removed(this, key);
            mediaGenerations.invalidate(key);
            activeBulletins.remove(key);
            enqueueIo(() -> handleRemovedOnIo(key));
        }
    }

    private void handleRemovedOnIo(String androidKey) {
        mediaGenerations.invalidate(androidKey);
        activeBulletins.remove(androidKey);
        removeActiveBaseFingerprint(androidKey);
        removeActiveMediaBaseFingerprint(androidKey);
        removeActiveImageDescriptor(androidKey);
        screenOnSuppressed.remove(androidKey);
        groupChildTracker.remove(androidKey);
        long now = SystemClock.elapsedRealtime();
        String activePubId = queue == null ? null : queue.activePublisherId(androidKey);
        // Bug #18: Watch-initiated dismiss/snooze/remove must not echo REMOVE_BULLETIN back to Watch.
        if (watchDismissSuppressor.consumeIfSuppressed(androidKey, activePubId, now)) {
            if (queue != null && queue.hasActive(androidKey)) {
                commit(next -> next.discardActive(androidKey));
            }
            android.util.Log.i("WatchNotification", "MIRROR_WATCH_DISMISS_ECHO_SUPPRESSED; identifiers/content logged=false.");
            flush();
            return;
        }
        commit(next -> next.remove(androidKey));
        flush();
    }

    @Override
    public void onDismiss(String publisherBulletinId, String recordId, String sectionId) {
        handleWatchDismiss(publisherBulletinId, recordId, sectionId, false);
    }

    @Override
    public void onRemoveBulletin(String publisherBulletinId, String recordId, String sectionId) {
        handleWatchDismiss(publisherBulletinId, recordId, sectionId, true);
    }

    private void handleWatchDismiss(
            String publisherBulletinId,
            String recordId,
            String sectionId,
            boolean fromRemoveBulletin) {
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.match(publisherBulletinId, recordId, sectionId);
            if (identity == null || !activeBulletins.containsKey(identity.androidKey())) return;
            if (!commit(next -> next.claimDismiss(publisherBulletinId, recordId, sectionId))) return;
            DIAGNOSTICS.record(
                    System.currentTimeMillis(),
                    identity.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.DISMISSED_FROM_WATCH,
                    fromRemoveBulletin ? "remove_bulletin" : "dismiss");
            watchDismissSuppressor.record(
                    identity.androidKey(), identity.publisherId(), SystemClock.elapsedRealtime());
            main.post(() -> {
                if (destroyed || active != this) return;
                try {
                    cancelNotification(identity.androidKey());
                    android.util.Log.i("WatchNotification",
                            (fromRemoveBulletin ? "REMOVE_BULLETIN_ANDROID_REQUESTED" : "DISMISS_ANDROID_REQUESTED")
                                    + "; removal callback still required.");
                } catch (RuntimeException rejected) {
                    android.util.Log.w("WatchNotification",
                            "DISMISS_OUTCOME_UNKNOWN; claim retained to prevent replay.");
                }
            });
        });
    }

    @Override
    public void onAcknowledge(String publisherBulletinId, String recordId, String sectionId) {
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.match(publisherBulletinId, recordId, sectionId);
            android.util.Log.i("WatchNotification", "ACKNOWLEDGE_OBSERVED matched=" + (identity != null)
                    + "; identifiers/content logged=false.");
        });
    }

    @Override
    public void onSnooze(String publisherBulletinId, String recordId, String sectionId) {
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.match(publisherBulletinId, recordId, sectionId);
            if (identity == null || !activeBulletins.containsKey(identity.androidKey())) return;
            String key = identity.androidKey();
            if (!commit(next -> next.discardActive(key))) return;
            DIAGNOSTICS.record(
                    System.currentTimeMillis(),
                    identity.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.SNOOZED_FROM_WATCH,
                    "ok");
            watchDismissSuppressor.record(key, identity.publisherId(), SystemClock.elapsedRealtime());
            mediaGenerations.invalidate(key);
            activeBulletins.remove(key);
            removeActiveBaseFingerprint(key);
            removeActiveMediaBaseFingerprint(key);
            removeActiveImageDescriptor(key);
            screenOnSuppressed.remove(key);
            groupChildTracker.remove(key);
            main.post(() -> {
                if (destroyed || active != this) return;
                try {
                    snoozeNotification(key, NotificationRelayHelpers.SNOOZE_DURATION_MS);
                    android.util.Log.i("WatchNotification", "SNOOZE_ANDROID_REQUESTED durationMs="
                            + NotificationRelayHelpers.SNOOZE_DURATION_MS + "; identifiers/content logged=false.");
                } catch (RuntimeException rejected) {
                    android.util.Log.w("WatchNotification",
                            "SNOOZE_OUTCOME_UNKNOWN; local state cleaned, identifiers/content logged=false.");
                }
            });
            flush();
        });
    }

    @Override
    public void onReply(String publisherBulletinId, String recordId, String sectionId, String identifier, String replyText) {
        if (replyText == null || replyText.trim().isEmpty() || replyText.length() > 4096) return;
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.match(publisherBulletinId, recordId, sectionId);
            if (identity == null || !NotificationMirrorQueue.replyIdentifier(identity).equals(identifier)) return;
            StatusBarNotification sbn = activeBulletins.get(identity.androidKey());
            if (sbn == null) return;
            ReplyTarget target = uniqueReplyTarget(sbn.getNotification());
            if (target == null || !commit(next -> next.claimReply(publisherBulletinId, recordId, sectionId, identifier))) return;
            boolean sent = sendQuickReply(target.action.actionIntent, target.input, replyText);
            DIAGNOSTICS.record(
                    System.currentTimeMillis(),
                    identity.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.REPLIED_FROM_WATCH,
                    sent ? "ok" : "intent_failed");
        });
    }

    @Override
    public void onSupplementaryAction(String publisherBulletinId, String recordId, String sectionId, String identifier) {
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.match(publisherBulletinId, recordId, sectionId);
            if (identity == null) return;
            int actionIndex = NotificationMirrorQueue.parseActionIndex(identity, identifier);
            if (actionIndex < 0) return;
            StatusBarNotification sbn = activeBulletins.get(identity.androidKey());
            if (sbn == null) return;
            ReplyTarget replyTarget = uniqueReplyTarget(sbn.getNotification());
            List<Notification.Action> actions = extractSupplementaryActions(sbn.getNotification(), replyTarget);
            if (actionIndex >= actions.size()) return;
            Notification.Action targetAction = actions.get(actionIndex);
            if (targetAction.actionIntent == null || targetAction.isAuthenticationRequired()) return;
            if (!commit(next -> next.claimAction(publisherBulletinId, recordId, sectionId, identifier))) return;
            boolean sent = false;
            try {
                Bundle options = backgroundActivityStartOptions();
                if (options != null) {
                    targetAction.actionIntent.send(this, 0, null, null, null, null, options);
                } else {
                    targetAction.actionIntent.send();
                }
                sent = true;
                android.util.Log.i("WatchNotification", "ACTION_ANDROID_INTENT_SENT; outcome logged=false.");
            } catch (Exception rejected) {
                android.util.Log.w("WatchNotification", "ACTION_OUTCOME_UNKNOWN; claim retained to prevent replay.");
            }
            DIAGNOSTICS.record(
                    System.currentTimeMillis(),
                    identity.sectionId(),
                    NotificationDeliveryDiagnostics.EventKind.ACTION_FROM_WATCH,
                    sent ? "ok" : "intent_failed");
        });
    }

    @Override
    public void onLightsObserved(String publisherBulletinId, String sectionId, String replyToken, Boolean played) {
        enqueueIo(() -> {
            NotificationIdentityIndex.Identity identity = queue == null
                    ? null : queue.matchLights(publisherBulletinId, sectionId, replyToken);
            if (played == null) {
                return;
            }
            if (identity != null) {
                long observedAt = System.currentTimeMillis();
                lastLightsObservedMs = observedAt;
                lastLightsPlayed = played;
                DIAGNOSTICS.record(
                        observedAt,
                        identity.sectionId(),
                        played
                                ? NotificationDeliveryDiagnostics.EventKind.LIGHTS_PLAYED
                                : NotificationDeliveryDiagnostics.EventKind.LIGHTS_SUPPRESSED,
                        played ? "played" : "quiet");
                CompanionSessionState.notificationRelayChanged();
                android.util.Log.i("WatchNotification", "LIGHTS_OBSERVED played=" + played
                        + " exactNotification=true; identifiers/content logged=false.");
            } else if (NotificationRelayPolicy.validPackage(sectionId)) {
                long observedAt = System.currentTimeMillis();
                lastLightsObservedMs = observedAt;
                lastLightsPlayed = played;
                DIAGNOSTICS.record(
                        observedAt,
                        sectionId,
                        played
                                ? NotificationDeliveryDiagnostics.EventKind.LIGHTS_PLAYED
                                : NotificationDeliveryDiagnostics.EventKind.LIGHTS_SUPPRESSED,
                        played ? "played_untracked" : "quiet_untracked");
                CompanionSessionState.notificationRelayChanged();
            }
        });
    }

    private long maybeSyncSectionInfo(String pkg, String appName, long nowMs) {
        if (epoch == null || !epoch.equals(OperationalWatchService.modernReadyEpoch())) return Long.MAX_VALUE;
        if (pkg == null || pkg.isBlank() || pkg.toLowerCase(Locale.ROOT).startsWith("com.apple.")) {
            synchronized (sectionSyncLock) {
                sectionSyncTracker.invalidate(pkg);
            }
            return Long.MAX_VALUE;
        }
        NotificationRelaySettings.WatchSettingSnapshot snapshot = relaySettings.watchSettingSnapshot(pkg);
        NotificationRelaySettings.AppWatchPreferences prefs = snapshot.prefs();
        String displayName = NotificationTextContent.limitUtf8(
                (appName == null || appName.isBlank()) ? pkg : appName, 256);
        boolean phoneAllows = snapshot.phoneAllows();
        boolean allowsNotifications = snapshot.allowsNotifications();
        String stateHash = sectionStateHash(displayName, snapshot);
        WatchAppIconRenderer.RenderedIcon rendered = relaySettings.renderSectionIcon(
                pkg, OperationalWatchService.pairedWatchProductType());
        String iconHash = rendered == null ? null : rendered.iconHash();

        SectionInfoSyncTracker.Plan plan;
        synchronized (sectionSyncLock) {
            plan = sectionSyncTracker.planSync(pkg, stateHash, iconHash, nowMs);
        }
        if (plan.decision() == SectionInfoSyncTracker.SyncDecision.RETRY_BACKOFF) {
            return plan.retryDelayMs();
        }
        if (!plan.shouldSend()) {
            return Long.MAX_VALUE;
        }

        BulletinDistributorCodec.SectionIcon iconToSend =
                plan.iconsStripped() ? null : (rendered == null ? null : rendered.icon());
        byte[] encoded = null;
        try {
            BulletinDistributorCodec.SectionInfo info = buildSectionInfo(
                    pkg, displayName, allowsNotifications, phoneAllows, prefs, iconToSend, plan.iconsStripped());
            encoded = new BulletinDistributorCodec.SetSectionInfoRequest(info).encode();
            String command = "SEND_SECTION_INFO:" + Base64.encodeToString(encoded, Base64.NO_WRAP);
            UUID requestId = UUID.randomUUID();
            UUID currentEpoch = epoch;
            synchronized (sectionSyncLock) {
                if (!currentEpoch.equals(activeEpoch)) {
                    return Long.MAX_VALUE;
                }
                sectionFlights.put(requestId, new SectionFlight(currentEpoch, true));
                sectionSyncTracker.onSent(pkg, requestId, stateHash, iconHash, plan.iconsStripped(), nowMs);
            }
            if (!OperationalWatchService.sendCommand(command, requestId, currentEpoch)) {
                synchronized (sectionSyncLock) {
                    if (sectionFlights.remove(requestId) != null && currentEpoch.equals(activeEpoch)) {
                        sectionSyncTracker.onFailed(requestId, nowMs);
                        return sectionSyncTracker.nextRetryDelayMs(nowMs);
                    }
                }
                return Long.MAX_VALUE;
            }
            int variantCount = iconToSend == null ? 0 : iconToSend.variants().size();
            android.util.Log.i("WatchNotification", "SECTION_INFO_SYNC_QUEUED stripped=" + plan.iconsStripped()
                    + " variants=" + variantCount + " bytes=" + encoded.length
                    + "; identifiers/content logged=false.");
        } catch (IllegalArgumentException rejected) {
            synchronized (sectionSyncLock) {
                if (epoch != null && epoch.equals(activeEpoch)) {
                    sectionSyncTracker.onEnqueueFailed(pkg, stateHash, iconHash, nowMs);
                    android.util.Log.w("WatchNotification", "SECTION_INFO_SYNC_REJECTED; identifiers/content logged=false.");
                    return sectionSyncTracker.nextRetryDelayMs(nowMs);
                }
            }
            return Long.MAX_VALUE;
        } finally {
            wipe(encoded);
        }
        return Long.MAX_VALUE;
    }

    /**
     * Ensures a test notification's section metadata and crisp icon variants are queued on
     * {@code bulletindistributor.settings} before the test bulletin itself is enqueued.
     */
    static void syncTestSectionIfNeeded(Context context, String sectionId, String displayName) {
        UUID readyEpoch = OperationalWatchService.modernReadyEpoch();
        if (context == null || readyEpoch == null || sectionId == null || sectionId.isBlank()) return;
        if (sectionId.toLowerCase(Locale.ROOT).startsWith("com.apple.")) return;
        String safeName = NotificationTextContent.limitUtf8(
                (displayName == null || displayName.isBlank()) ? sectionId : displayName, 256);
        NotificationRelaySettings settings = new NotificationRelaySettings(context);
        WatchAppIconRenderer.RenderedIcon rendered = settings.renderTestSectionIcon(
                sectionId, OperationalWatchService.pairedWatchProductType());
        String iconHash = rendered == null ? null : rendered.iconHash();
        NotificationRelaySettings.AppWatchPreferences prefs = NotificationRelaySettings.AppWatchPreferences.DEFAULT;
        String stateHash = sectionStateHash(safeName, true, true, prefs);
        long nowMs = SystemClock.elapsedRealtime();

        AppleWatchNotificationListenerService listener = active;
        boolean iconsStripped = false;
        if (listener != null) {
            synchronized (listener.sectionSyncLock) {
                if (readyEpoch.equals(listener.activeEpoch)) {
                    SectionInfoSyncTracker.Plan plan = listener.sectionSyncTracker.planSync(
                            sectionId, stateHash, iconHash, nowMs);
                    if (!plan.shouldSend()) return;
                    iconsStripped = plan.iconsStripped();
                }
            }
        }
        BulletinDistributorCodec.SectionIcon iconToSend =
                iconsStripped ? null : (rendered == null ? null : rendered.icon());
        byte[] encoded = null;
        try {
            BulletinDistributorCodec.SectionInfo info = buildSectionInfo(
                    sectionId, safeName, true, true, prefs, iconToSend, iconsStripped);
            encoded = new BulletinDistributorCodec.SetSectionInfoRequest(info).encode();
            String command = "SEND_SECTION_INFO:" + Base64.encodeToString(encoded, Base64.NO_WRAP);
            UUID requestId = UUID.randomUUID();
            boolean tracked = false;
            if (listener != null) {
                synchronized (listener.sectionSyncLock) {
                    if (readyEpoch.equals(listener.activeEpoch)) {
                        if (listener.sectionSyncTracker.isInFlight(sectionId)) {
                            return;
                        }
                        listener.sectionFlights.put(requestId, new SectionFlight(readyEpoch, false));
                        listener.sectionSyncTracker.onSent(
                                sectionId, requestId, stateHash, iconHash, iconsStripped, nowMs);
                        tracked = true;
                    }
                }
            }
            if (!OperationalWatchService.sendCommand(command, requestId, readyEpoch)) {
                if (tracked) {
                    synchronized (listener.sectionSyncLock) {
                        if (listener.sectionFlights.remove(requestId) != null
                                && readyEpoch.equals(listener.activeEpoch)) {
                            listener.sectionSyncTracker.onFailedWithoutRetry(requestId);
                        }
                    }
                }
                return;
            }
            int variantCount = iconToSend == null ? 0 : iconToSend.variants().size();
            android.util.Log.i("WatchNotification", "TEST_SECTION_INFO_SYNC_QUEUED stripped=" + iconsStripped
                    + " variants=" + variantCount + " bytes=" + encoded.length
                    + "; identifiers/content logged=false.");
        } catch (IllegalArgumentException ignored) {
        } finally {
            wipe(encoded);
        }
    }

    static BulletinDistributorCodec.SectionInfo buildSectionInfo(
            String sectionId,
            String displayName,
            boolean allowsNotifications,
            boolean phoneAllowsNotifications,
            NotificationRelaySettings.AppWatchPreferences prefs,
            BulletinDistributorCodec.SectionIcon icon,
            boolean iconsStripped) {
        int authStatus = allowsNotifications ? 2 : 1;
        int phoneAuthStatus = phoneAllowsNotifications ? 2 : 1;
        int lockScreenSetting = allowsNotifications ? prefs.lockScreenSetting() : 1;
        int notificationCenterSetting = allowsNotifications ? prefs.notificationCenterSetting() : 1;
        return new BulletinDistributorCodec.SectionInfo(
                sectionId,
                displayName,
                allowsNotifications,
                iconsStripped ? null : icon,
                iconsStripped,
                phoneAllowsNotifications,
                prefs.grouping(),
                authStatus,
                phoneAuthStatus,
                lockScreenSetting,
                notificationCenterSetting);
    }

    static String sectionStateHash(
            String displayName,
            NotificationRelaySettings.WatchSettingSnapshot snapshot) {
        return sectionStateHash(
                displayName, snapshot.allowsNotifications(), snapshot.phoneAllows(), snapshot.prefs());
    }

    static String sectionStateHash(
            String displayName,
            boolean allowsNotifications,
            boolean phoneAllowsNotifications,
            NotificationRelaySettings.AppWatchPreferences prefs) {
        return NotificationTextContent.limitUtf8(displayName == null ? "" : displayName, 256)
                + "\u0000" + allowsNotifications
                + "\u0000" + phoneAllowsNotifications
                + "\u0000" + prefs.alertLevel()
                + "\u0000" + prefs.grouping()
                + "\u0000" + prefs.soundEnabled();
    }

    private record ReplyTarget(Notification.Action action, RemoteInput input) { }

    /**
     * Bug #2 & #22: inspects {@code notification.actions} and {@code WearableExtender.getActions()}
     * in deterministic tier priority while excluding {@code isAuthenticationRequired()} actions.
     */
    private ReplyTarget uniqueReplyTarget(Notification notification) {
        if (notification == null) return null;
        List<NotificationRelayHelpers.ReplyCandidate<ReplyTarget>> candidates = new ArrayList<>();
        if (notification.actions != null) {
            appendReplyCandidates(candidates, Arrays.asList(notification.actions), false);
        }
        try {
            appendReplyCandidates(candidates, new Notification.WearableExtender(notification).getActions(), true);
        } catch (RuntimeException ignored) { }
        return NotificationRelayHelpers.selectUniqueReplyCandidate(candidates);
    }

    private static void appendReplyCandidates(
            List<NotificationRelayHelpers.ReplyCandidate<ReplyTarget>> out,
            List<Notification.Action> actions,
            boolean fromWearableExtender) {
        if (actions == null) return;
        for (Notification.Action action : actions) {
            if (action == null || action.actionIntent == null) continue;
            RemoteInput[] inputs = action.getRemoteInputs();
            if (inputs == null) continue;
            boolean semanticReply = action.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_REPLY;
            boolean authRequired = action.isAuthenticationRequired();
            String title = action.title == null ? "" : action.title.toString();
            for (RemoteInput input : inputs) {
                if (input == null || !input.getAllowFreeFormInput()) continue;
                out.add(new NotificationRelayHelpers.ReplyCandidate<>(
                        new ReplyTarget(action, input),
                        fromWearableExtender,
                        semanticReply,
                        authRequired,
                        input.getResultKey(),
                        title,
                        action.actionIntent));
            }
        }
    }

    private List<Notification.Action> extractSupplementaryActions(Notification notification, ReplyTarget replyTarget) {
        List<Notification.Action> all = collectAllActions(notification);
        List<Notification.Action> prioritized = new ArrayList<>();
        List<Notification.Action> normal = new ArrayList<>();
        Set<String> seenTitles = new HashSet<>();
        for (Notification.Action action : all) {
            if (action == null || action.actionIntent == null || action.isAuthenticationRequired()) continue;
            if (replyTarget != null && action.actionIntent.equals(replyTarget.action.actionIntent)) continue;
            if (hasFreeFormRemoteInput(action)) continue;
            String title = action.title == null ? "" : NotificationTextContent.limitUtf8(action.title.toString(), 64);
            if (title.isEmpty()) continue;
            if (!seenTitles.add(NotificationRelayHelpers.normalizeTitle(title))) continue;
            int semantic = action.getSemanticAction();
            if (semantic == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ
                    || semantic == Notification.Action.SEMANTIC_ACTION_ARCHIVE
                    || semantic == Notification.Action.SEMANTIC_ACTION_DELETE
                    || semantic == Notification.Action.SEMANTIC_ACTION_MUTE
                    || semantic == Notification.Action.SEMANTIC_ACTION_THUMBS_UP) {
                prioritized.add(action);
            } else {
                normal.add(action);
            }
        }
        prioritized.addAll(normal);
        if (prioritized.size() > NotificationMirrorQueue.MAX_SUPPLEMENTARY_ACTIONS) {
            return List.copyOf(prioritized.subList(0, NotificationMirrorQueue.MAX_SUPPLEMENTARY_ACTIONS));
        }
        return List.copyOf(prioritized);
    }

    private static List<Notification.Action> collectAllActions(Notification notification) {
        List<Notification.Action> combined = new ArrayList<>();
        Set<PendingIntent> seenIntents = new HashSet<>();
        if (notification.actions != null) {
            for (Notification.Action action : notification.actions) {
                if (action != null && action.actionIntent != null && seenIntents.add(action.actionIntent)) {
                    combined.add(action);
                }
            }
        }
        try {
            for (Notification.Action action : new Notification.WearableExtender(notification).getActions()) {
                if (action != null && action.actionIntent != null && seenIntents.add(action.actionIntent)) {
                    combined.add(action);
                }
            }
        } catch (RuntimeException ignored) { }
        return combined;
    }

    private static boolean hasFreeFormRemoteInput(Notification.Action action) {
        RemoteInput[] inputs = action.getRemoteInputs();
        if (inputs == null) return false;
        for (RemoteInput input : inputs) {
            if (input != null && input.getAllowFreeFormInput()) return true;
        }
        return false;
    }

    private static List<BulletinDistributorCodec.SupplementaryAction> buildSupplementaryActions(
            NotificationIdentityIndex.Identity identity, List<Notification.Action> actions) {
        if (actions == null || actions.isEmpty()) return List.of();
        List<BulletinDistributorCodec.SupplementaryAction> encoded = new ArrayList<>(actions.size());
        for (int index = 0; index < actions.size() && index < NotificationMirrorQueue.MAX_SUPPLEMENTARY_ACTIONS; index++) {
            Notification.Action action = actions.get(index);
            String title = NotificationTextContent.limitUtf8(action.title.toString(), 64);
            boolean destructive = action.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_DELETE;
            encoded.add(new BulletinDistributorCodec.SupplementaryAction(
                    NotificationMirrorQueue.actionIdentifier(identity, index), title, destructive));
        }
        return List.copyOf(encoded);
    }

    @SuppressWarnings("deprecation")
    private static Bundle backgroundActivityStartOptions() {
        if (Build.VERSION.SDK_INT < 34) {
            return null;
        }
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        return options.toBundle();
    }

    private boolean sendQuickReply(PendingIntent pendingIntent, RemoteInput input, String replyText) {
        try {
            Intent replyIntent = new Intent();
            Bundle bundle = new Bundle();
            bundle.putCharSequence(input.getResultKey(), replyText);
            RemoteInput.addResultsToIntent(new RemoteInput[]{input}, replyIntent, bundle);
            RemoteInput.setResultsSource(replyIntent, RemoteInput.SOURCE_FREE_FORM_INPUT);
            Bundle options = backgroundActivityStartOptions();
            if (options != null) {
                pendingIntent.send(this, 0, replyIntent, null, null, null, options);
            } else {
                pendingIntent.send(this, 0, replyIntent);
            }
            android.util.Log.i("WatchNotification", "REPLY_ANDROID_INTENT_SENT; recipient acceptance inferred=false, contentLogged=false.");
            return true;
        } catch (Exception rejected) {
            android.util.Log.w("WatchNotification", "REPLY_OUTCOME_UNKNOWN; claim retained to prevent replay, contentLogged=false.");
            return false;
        }
    }

    private record PreparedMetadata(
            StatusBarNotification sbn,
            String bulletinKey,
            String pkg,
            String appName,
            long postTimeMs,
            Double publicationDate,
            String threadId,
            NotificationTextContent content,
            boolean reply,
            List<Notification.Action> actions,
            BulletinDistributorCodec.CommunicationContext communicationContext,
            boolean reconcilingSnapshot,
            boolean silentRanking,
            boolean phoneUnlockedQuiet,
            boolean dndQuiet,
            NotificationRelaySettings.AppWatchPreferences appPrefs,
            boolean onlyAlertOnce,
            boolean timeSensitive,
            NotificationRelayHelpers.FingerprintInput fingerprintInput,
            byte[] baseFingerprint,
            byte[] mediaBaseFingerprint) {
        void clear() {
            wipe(baseFingerprint);
            wipe(mediaBaseFingerprint);
        }
    }

    private record PreparedPost(
            PreparedMetadata meta,
            byte[] image,
            BulletinDistributorCodec.SectionIcon avatarIcon,
            byte[] fingerprint,
            String imageDescriptor,
            boolean mediaUpdateCandidate,
            boolean mediaOnlyUpdate) {
        void clear() {
            meta.clear();
            wipe(image);
            wipe(fingerprint);
        }
    }

    private PreparedMetadata prepareMetadata(
            StatusBarNotification sbn,
            NotificationListenerService.Ranking ranking,
            NotificationRelayPolicy policy,
            boolean reconcilingSnapshot,
            boolean phoneUnlocked) {
        Notification n = sbn.getNotification();
        NotificationTextContent content;
        NotificationRelayHelpers.MessagingSummary messaging;
        try {
            messaging = extractMessagingSummary(n);
            content = content(n);
        } catch (RuntimeException malformed) {
            return null;
        }
        String pkg = sbn.getPackageName();
        String appName = activeAppNames.computeIfAbsent(pkg, this::resolveAppDisplayName);
        String bulletinKey = sbn.getKey();
        long postTimeMs = sbn.getPostTime();
        Double publicationDate = postTimeMs > 0L ? (postTimeMs / 1000.0d) : null;
        String threadId = NotificationRelayHelpers.resolveThreadId(
                n.getShortcutId(), n.getGroup(), pkg, bulletinKey);
        ReplyTarget replyTarget = uniqueReplyTarget(n);
        boolean reply = replyTarget != null;
        List<Notification.Action> actions = extractSupplementaryActions(n, replyTarget);
        List<String> actionTitles = new ArrayList<>(actions.size());
        for (Notification.Action action : actions) {
            actionTitles.add(action.title == null ? "" : action.title.toString());
        }
        NotificationRelaySettings.AppWatchPreferences appPrefs = relaySettings.appPreferences(pkg);
        boolean silentRanking = isSilentChannel(ranking);
        boolean phoneUnlockedQuiet = !reconcilingSnapshot && policy.shouldDeliverQuietlyWhenUnlocked(phoneUnlocked);
        boolean dndQuiet = !reconcilingSnapshot && NotificationRelayHelpers.isQuietByDnd(
                policy.mirrorDnd(),
                currentInterruptionFilter(),
                ranking == null ? null : ranking.matchesInterruptionFilter(),
                n.category);
        boolean onlyAlertOnce = (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0;
        int rankingImportance = ranking != null ? ranking.getImportance() : NotificationManager.IMPORTANCE_DEFAULT;
        boolean timeSensitive = NotificationRelayHelpers.isTimeSensitiveSource(
                n.category, n.fullScreenIntent != null, rankingImportance);
        BulletinDistributorCodec.CommunicationContext commContext =
                NotificationRelayHelpers.buildCommunicationContext(pkg, appName, threadId, messaging);
        NotificationRelayHelpers.FingerprintInput fpInput = new NotificationRelayHelpers.FingerprintInput(
                content.title(),
                content.subtitle(),
                content.body(),
                appName,
                reply,
                List.copyOf(actionTitles),
                n.flags & Notification.FLAG_ONLY_ALERT_ONCE,
                postTimeMs,
                messaging);
        byte[] baseFingerprint = NotificationRelayHelpers.computeBaseFingerprint(fpInput);
        byte[] mediaBaseFingerprint = NotificationRelayHelpers.computeMediaBaseFingerprint(fpInput);
        return new PreparedMetadata(
                sbn,
                bulletinKey,
                pkg,
                appName,
                postTimeMs,
                publicationDate,
                threadId,
                content,
                reply,
                actions,
                commContext,
                reconcilingSnapshot,
                silentRanking,
                phoneUnlockedQuiet,
                dndQuiet,
                appPrefs,
                onlyAlertOnce,
                timeSensitive,
                fpInput,
                baseFingerprint,
                mediaBaseFingerprint);
    }

    private static NotificationRelayHelpers.AlertingDecision resolveAlertingForMetadata(
            PreparedMetadata meta,
            boolean deliveredToWatch,
            boolean mediaOnlyUpdate) {
        NotificationRelayHelpers.AlertingDecision decision = NotificationRelayHelpers.resolveAlerting(
                meta.reconcilingSnapshot,
                meta.silentRanking,
                meta.phoneUnlockedQuiet,
                meta.dndQuiet,
                meta.appPrefs,
                meta.onlyAlertOnce,
                deliveredToWatch,
                meta.timeSensitive);
        return NotificationRelayHelpers.resolveImageUpdateAlerting(
                mediaOnlyUpdate,
                deliveredToWatch,
                decision);
    }

    private static byte[] encodeBulletinPayload(
            PreparedMetadata meta,
            NotificationIdentityIndex.Identity identity,
            NotificationRelayHelpers.AlertingDecision alerting,
            byte[] image,
            BulletinDistributorCodec.SectionIcon avatarIcon) {
        String title = meta.content.title().isEmpty() ? meta.appName : meta.content.title();
        String replyId = meta.reply ? NotificationMirrorQueue.replyIdentifier(identity) : null;
        List<BulletinDistributorCodec.SupplementaryAction> actions =
                buildSupplementaryActions(identity, meta.actions);
        BridgeIpcDispatcher.BulletinOptions options = new BridgeIpcDispatcher.BulletinOptions(
                alerting.shouldPlayLightsAndSirens(),
                alerting.includesSound(),
                alerting.turnsOnDisplay(),
                meta.publicationDate,
                identity.publisherId(),
                meta.threadId,
                alerting.suppressDelayForForwardedBulletins(),
                avatarIcon,
                alerting.interruptionLevel(),
                meta.communicationContext,
                avatarIcon != null);
        byte[] encoded = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                title,
                meta.content.subtitle(),
                meta.content.body(),
                meta.pkg,
                meta.appName,
                alerting.updateType(),
                identity.publisherId(),
                identity.recordId(),
                identity.replyToken(),
                replyId,
                actions,
                image,
                options);
        if (encoded.length > NotificationMirrorQueue.MAX_PAYLOAD && avatarIcon != null) {
            wipe(encoded);
            BridgeIpcDispatcher.BulletinOptions withoutAvatar = new BridgeIpcDispatcher.BulletinOptions(
                    alerting.shouldPlayLightsAndSirens(),
                    alerting.includesSound(),
                    alerting.turnsOnDisplay(),
                    meta.publicationDate,
                    identity.publisherId(),
                    meta.threadId,
                    alerting.suppressDelayForForwardedBulletins(),
                    null,
                    alerting.interruptionLevel(),
                    meta.communicationContext,
                    false);
            encoded = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                    title,
                    meta.content.subtitle(),
                    meta.content.body(),
                    meta.pkg,
                    meta.appName,
                    alerting.updateType(),
                    identity.publisherId(),
                    identity.recordId(),
                    identity.replyToken(),
                    replyId,
                    actions,
                    image,
                    withoutAvatar);
        }
        return encoded;
    }

    private NotificationRelayHelpers.EligibilityInput buildEligibilityInput(
            StatusBarNotification sbn,
            NotificationListenerService.Ranking ranking,
            boolean hasGroupChild) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        boolean isLocalProbe = n != null && getPackageName().equals(pkg) && LOCAL_PROBE_CHANNEL.equals(n.getChannelId());
        boolean ongoing = sbn.isOngoing() || (n != null && (n.flags & Notification.FLAG_ONGOING_EVENT) != 0);
        boolean foregroundService = n != null && (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
        boolean groupSummary = n != null && (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        boolean localOnly = n != null && (n.flags & Notification.FLAG_LOCAL_ONLY) != 0;
        String category = n == null ? null : n.category;
        int progressMax = (n != null && n.extras != null) ? n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) : 0;
        boolean nativeTimerAlert = AndroidTimerSync.hasNativeAlert(this, sbn);
        boolean suspendedOrAmbient = ranking != null && (ranking.isSuspended() || ranking.isAmbient());
        boolean importanceAtMostMin = ranking != null && ranking.getImportance() <= NotificationManager.IMPORTANCE_MIN;
        boolean suppressedFromList = ranking != null && (ranking.getSuppressedVisualEffects()
                & NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST) != 0;
        return new NotificationRelayHelpers.EligibilityInput(
                pkg,
                getPackageName(),
                isLocalProbe,
                ongoing,
                foregroundService,
                groupSummary,
                hasGroupChild,
                localOnly,
                category,
                progressMax,
                nativeTimerAlert,
                suspendedOrAmbient,
                importanceAtMostMin,
                suppressedFromList);
    }

    private boolean isNotificationEligible(
            StatusBarNotification sbn,
            NotificationRelayPolicy policy,
            NotificationListenerService.Ranking ranking,
            boolean hasGroupChild) {
        return NotificationRelayHelpers.isNotificationEligible(
                buildEligibilityInput(sbn, ranking, hasGroupChild), policy);
    }

    private boolean eligibleSource(StatusBarNotification sbn, boolean hasGroupChild) {
        return NotificationRelayHelpers.isEligibleSource(buildEligibilityInput(sbn, null, hasGroupChild));
    }

    private static NotificationListenerService.Ranking rankingFor(StatusBarNotification sbn, RankingMap map) {
        if (sbn == null || map == null) return null;
        NotificationListenerService.Ranking ranking = new NotificationListenerService.Ranking();
        return map.getRanking(sbn.getKey(), ranking) ? ranking : null;
    }

    private static boolean isSilentChannel(NotificationListenerService.Ranking ranking) {
        return ranking != null && ranking.getImportance() <= NotificationManager.IMPORTANCE_LOW;
    }

    private int currentInterruptionFilter() {
        if (!androidListenerConnected) {
            return NotificationRelayHelpers.INTERRUPTION_FILTER_UNKNOWN;
        }
        try {
            return switch (getCurrentInterruptionFilter()) {
                case INTERRUPTION_FILTER_ALL -> NotificationRelayHelpers.INTERRUPTION_FILTER_ALL;
                case INTERRUPTION_FILTER_PRIORITY -> NotificationRelayHelpers.INTERRUPTION_FILTER_PRIORITY;
                case INTERRUPTION_FILTER_NONE -> NotificationRelayHelpers.INTERRUPTION_FILTER_NONE;
                case INTERRUPTION_FILTER_ALARMS -> NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS;
                default -> NotificationRelayHelpers.INTERRUPTION_FILTER_UNKNOWN;
            };
        } catch (RuntimeException unavailable) {
            return NotificationRelayHelpers.INTERRUPTION_FILTER_UNKNOWN;
        }
    }

    private boolean isPhoneUnlockedAndInteractive() {
        PowerManager pm = getSystemService(PowerManager.class);
        KeyguardManager km = getSystemService(KeyguardManager.class);
        return pm != null && pm.isInteractive() && (km == null || !km.isKeyguardLocked());
    }

    private static String effectiveGroupKey(StatusBarNotification sbn) {
        if (sbn == null) return null;
        Notification n = sbn.getNotification();
        if (n != null && n.getGroup() != null && !n.getGroup().isBlank()) {
            return n.getGroup().trim();
        }
        String groupKey = sbn.getGroupKey();
        return (groupKey != null && !groupKey.isBlank()) ? groupKey.trim() : null;
    }

    private static String string(CharSequence value) { return value == null ? null : value.toString(); }

    private static NotificationRelayHelpers.MessagingSummary extractMessagingSummary(Notification notification) {
        Bundle extras = notification == null ? null : notification.extras;
        if (extras == null) {
            return NotificationRelayHelpers.MessagingSummary.NONE;
        }
        Parcelable[] rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        List<Notification.MessagingStyle.Message> decoded = rawMessages == null || rawMessages.length == 0
                ? List.of()
                : Notification.MessagingStyle.Message.getMessagesFromBundleArray(rawMessages);
        boolean isMessaging = !decoded.isEmpty()
                || Notification.MessagingStyle.class.getName()
                .equals(extras.getString(Notification.EXTRA_TEMPLATE));
        if (!isMessaging) {
            return NotificationRelayHelpers.MessagingSummary.NONE;
        }
        Notification.MessagingStyle.Message latest = decoded.isEmpty() ? null : decoded.get(decoded.size() - 1);
        long latestTs = latest == null ? 0L : latest.getTimestamp();
        Person latestSender = latest == null ? null : latest.getSenderPerson();
        String senderName = latestSender == null ? null : string(latestSender.getName());
        String senderUri = latestSender == null ? null : latestSender.getUri();
        String senderKey = latestSender == null ? null : latestSender.getKey();
        String latestMime = latest == null ? null : latest.getDataMimeType();
        Uri latestUri = latest == null ? null : latest.getDataUri();
        String latestUriStr = latestUri == null ? null : latestUri.toString();
        String conversationTitle = string(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        boolean isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
                || (conversationTitle != null && !conversationTitle.isBlank());
        Set<String> participants = new HashSet<>();
        for (Notification.MessagingStyle.Message msg : decoded) {
            addParticipantIdentifier(participants, msg.getSenderPerson());
        }
        ArrayList<Person> people = extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person.class);
        if (people != null) {
            for (Person person : people) {
                addParticipantIdentifier(participants, person);
            }
        }
        int participantCount = Math.max(participants.size(), isGroup ? 2 : 1);
        return new NotificationRelayHelpers.MessagingSummary(
                true,
                decoded.size(),
                latestTs,
                senderName,
                senderUri,
                senderKey,
                latestMime,
                latestUriStr,
                conversationTitle,
                isGroup,
                participantCount);
    }

    private static void addParticipantIdentifier(Set<String> participants, Person person) {
        if (person == null) return;
        if (person.getKey() != null && !person.getKey().isBlank()) {
            participants.add("k:" + person.getKey().trim());
        } else if (person.getUri() != null && !person.getUri().isBlank()) {
            participants.add("u:" + person.getUri().trim());
        } else if (person.getName() != null && !person.getName().toString().isBlank()) {
            participants.add("n:" + person.getName().toString().trim().toLowerCase(Locale.ROOT));
        }
    }

    private NotificationTextContent content(Notification notification) {
        Bundle extras = notification.extras;
        if (extras == null) return new NotificationTextContent("", "");
        String sender = null, message = null;
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (messages != null && messages.length > 0) {
            var decoded = Notification.MessagingStyle.Message.getMessagesFromBundleArray(messages);
            if (!decoded.isEmpty()) {
                var latest = decoded.get(decoded.size() - 1);
                String text = string(latest.getText());
                if (text != null && !text.isBlank()) {
                    message = text;
                    sender = latest.getSenderPerson() == null ? null : string(latest.getSenderPerson().getName());
                } else if (latest.getDataMimeType() != null && !latest.getDataMimeType().isBlank()) {
                    message = mediaPlaceholder(latest.getDataMimeType());
                    sender = latest.getSenderPerson() == null ? null : string(latest.getSenderPerson().getName());
                }
            }
        }
        String lines = null;
        var textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (textLines != null) {
            StringBuilder joined = new StringBuilder();
            for (CharSequence line : textLines) {
                if (line == null) continue;
                if (joined.length() > 0) joined.append('\n');
                joined.append(NotificationTextContent.limitUtf8(line.toString(), 16384));
                if (joined.length() >= 16384) break;
            }
            lines = joined.toString();
        }
        return NotificationTextContent.select(
                string(extras.getCharSequence(Notification.EXTRA_TITLE)),
                string(extras.getCharSequence(Notification.EXTRA_SUB_TEXT)),
                string(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)),
                string(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)),
                string(extras.getCharSequence(Notification.EXTRA_TEXT)),
                lines, sender, message);
    }

    private String mediaPlaceholder(String mimeType) {
        String lower = mimeType.toLowerCase(Locale.ROOT);
        if (lower.startsWith("image/")) return getString(R.string.notification_media_photo);
        if (lower.startsWith("video/")) return getString(R.string.notification_media_video);
        if (lower.startsWith("audio/")) return getString(R.string.notification_media_audio);
        return getString(R.string.notification_media_attachment);
    }

    private void storeActiveBaseFingerprint(String key, byte[] baseFingerprint) {
        if (key == null || baseFingerprint == null) return;
        byte[] prev = activeBaseFingerprints.put(key, baseFingerprint.clone());
        wipe(prev);
    }

    private boolean matchesActiveBaseFingerprint(String key, byte[] baseFingerprint) {
        byte[] stored = activeBaseFingerprints.get(key);
        return stored != null && baseFingerprint != null && Arrays.equals(stored, baseFingerprint);
    }

    private void storeActiveMediaBaseFingerprint(String key, byte[] mediaBaseFingerprint) {
        if (key == null || mediaBaseFingerprint == null) return;
        byte[] prev = activeMediaBaseFingerprints.put(key, mediaBaseFingerprint.clone());
        wipe(prev);
    }

    private boolean matchesActiveMediaBaseFingerprint(String key, byte[] mediaBaseFingerprint) {
        byte[] stored = activeMediaBaseFingerprints.get(key);
        return stored != null && mediaBaseFingerprint != null
                && Arrays.equals(stored, mediaBaseFingerprint);
    }

    private void removeActiveBaseFingerprint(String key) {
        wipe(activeBaseFingerprints.remove(key));
    }

    private void removeActiveMediaBaseFingerprint(String key) {
        wipe(activeMediaBaseFingerprints.remove(key));
    }

    private void clearActiveBaseFingerprints() {
        for (byte[] fp : activeBaseFingerprints.values()) {
            wipe(fp);
        }
        activeBaseFingerprints.clear();
    }

    private void clearActiveMediaBaseFingerprints() {
        for (byte[] fp : activeMediaBaseFingerprints.values()) {
            wipe(fp);
        }
        activeMediaBaseFingerprints.clear();
    }

    private void storeActiveImageDescriptor(String key, String descriptor) {
        if (key == null) return;
        if (descriptor == null) activeImageDescriptors.remove(key);
        else activeImageDescriptors.put(key, descriptor);
    }

    private void removeActiveImageDescriptor(String key) {
        activeImageDescriptors.remove(key);
        activeImageContentHashes.remove(key);
    }

    private void clearActiveImageDescriptors() {
        activeImageDescriptors.clear();
        activeImageContentHashes.clear();
    }

    private void storeActiveImageContentHash(String key, Long contentHash) {
        if (key == null) return;
        if (contentHash == null) activeImageContentHashes.remove(key);
        else activeImageContentHashes.put(key, contentHash);
    }

    private static void recordImageAttached(String pkg, String descriptor, byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) return;
        String detail = NotificationRelayHelpers.imageAttachedCode(
                NotificationRelayHelpers.imageSourceKind(descriptor), imageBytes);
        DIAGNOSTICS.record(
                System.currentTimeMillis(),
                pkg,
                NotificationDeliveryDiagnostics.EventKind.IMAGE_ATTACHED,
                detail);
        android.util.Log.i("WatchNotification",
                "MIRROR_IMAGE_ATTACHED detail=" + detail + "; contentLogged=false.");
    }

    private String resolveAppDisplayName(String pkg) {
        return resolveAppDisplayName(this, pkg);
    }

    static String resolveAppDisplayName(Context context, String pkg) {
        try {
            var packages = context.getPackageManager();
            return NotificationTextContent.limitUtf8(packages.getApplicationLabel(
                    packages.getApplicationInfo(pkg, 0)).toString(), 256);
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return pkg;
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
}
