package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.CalendarContract;
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-way CalendarContract reset sync through native EventKitSync. Never writes CalendarContract. */
final class AndroidCalendarSync implements AutoCloseable {
    private static final long RECEIPT_GRACE_MS = 5_000L;
    private final OperationalSessionAccess session;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<BridgeCommandCodec.Status> receipts = new ArrayBlockingQueue<>(16);
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean(), forceNext = new AtomicBoolean();
    private final Object statusLock = new Object();
    private volatile boolean closed;
    private boolean observing;
    private volatile UUID expectedReceipt;
    private final Runnable changed = () -> refresh(false);
    private final ContentObserver observer;
    private final BridgeIpcDispatcher.OnOperationStatusListener listener = status -> {
        if (running.get() && status.id().equals(expectedReceipt)) receipts.offer(status);
    };

    AndroidCalendarSync(OperationalSessionAccess session) {
        this.session = session;
        observer = new ContentObserver(session.handler()) {
            @Override public void onChange(boolean selfChange) {
                session.handler().removeCallbacks(changed);
                session.handler().postDelayed(changed, 3000);
            }
        };
        BridgeIpcDispatcher.getInstance().addOperationListener(listener);
        String pair = OperationalWatchService.currentPairing();
        if (pair != null) {
            var p = preferences(session.context());
            if ("SYNCING".equals(p.getString(pair + ".status", ""))) {
                p.edit().putString(pair + ".status", "RETRY_NEEDED").apply();
            }
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-calendar-sync", Context.MODE_PRIVATE);
    }

    static void enabled(Context context, boolean value) {
        preferences(context).edit().putBoolean("enabled", value).apply();
    }

    static boolean isEnabled(Context context) {
        return preferences(context).getBoolean("enabled", false);
    }

    static String resolveStatus(
            boolean enabled, boolean permissionGranted, boolean watchReady, String pair, String storedStatus) {
        if (!enabled) return "OFF";
        if (!permissionGranted) return "PERMISSION_REQUIRED";
        if (pair == null) return "WAITING_FOR_WATCH";
        String status = storedStatus == null || storedStatus.isBlank() ? "READY" : storedStatus;
        if (!watchReady && !"TRANSFERRED".equals(status)) return "WAITING_FOR_WATCH";
        return status;
    }

    static Bundle status(Context context) {
        var p = preferences(context);
        boolean enabled = isEnabled(context);
        String pair = OperationalWatchService.currentPairing();
        String key = pair == null ? p.getString("lastPair", "") : pair;
        boolean permGranted = context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
        boolean modernReady = OperationalWatchService.modernReadyEpoch() != null;
        String state = resolveStatus(
                enabled,
                permGranted,
                modernReady,
                pair,
                p.getString(key + ".status", "READY"));
        Bundle result = new Bundle();
        result.putString("status", state);
        result.putBoolean("calendarEnabled", enabled);
        result.putInt("calendarCount", p.getInt(key + ".calendars", 0));
        result.putInt("calendarEventCount", p.getInt(key + ".events", 0));
        result.putLong("calendarSyncedAt", p.getLong(key + ".syncedAt", 0L));
        return result;
    }

    static void clearAll(Context context) {
        if (context == null) return;
        try {
            preferences(context).edit().clear().commit();
        } catch (RuntimeException ignored) { }
        try {
            File filesDir = context.getFilesDir();
            if (filesDir != null && !Files.isSymbolicLink(filesDir.toPath())) {
                deleteRecursivelyNoFollow(filesDir.toPath().resolve("eventkit-client"));
            }
        } catch (IOException | RuntimeException ignored) { }
    }

    private static void deleteRecursivelyNoFollow(Path path) throws IOException {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isSymbolicLink(path) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(path)) {
                for (Path child : entries) {
                    deleteRecursivelyNoFollow(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }

    private boolean hasPermission() {
        return session.context().checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isModernEligible() {
        UUID epoch = session.epoch();
        return !closed
                && isEnabled(session.context())
                && hasPermission()
                && session.connected()
                && epoch != null
                && epoch.equals(OperationalWatchService.modernReadyEpoch())
                && session.pairing() != null;
    }

    private void markSyncing(String pair) {
        if (pair == null) return;
        preferences(session.context()).edit().putString("lastPair", pair)
                .putString(pair + ".status", "SYNCING").apply();
    }

    private void resetStuckSyncingIfIdle(String targetPair) {
        var p = preferences(session.context());
        String pair = targetPair != null ? targetPair : p.getString("lastPair", null);
        if (pair != null && "SYNCING".equals(p.getString(pair + ".status", ""))) {
            p.edit().putString(pair + ".status", !isEnabled(session.context()) ? "READY" : "RETRY_NEEDED").apply();
        }
    }

    private boolean ensureObserving() {
        synchronized (this) {
            if (observing) return true;
            boolean firstRegistered = false;
            try {
                session.context().getContentResolver().registerContentObserver(
                        CalendarContract.Events.CONTENT_URI, true, observer);
                firstRegistered = true;
                session.context().getContentResolver().registerContentObserver(
                        CalendarContract.Calendars.CONTENT_URI, true, observer);
            } catch (SecurityException permissionChanged) {
                if (firstRegistered) {
                    try {
                        session.context().getContentResolver().unregisterContentObserver(observer);
                    } catch (RuntimeException ignored) { }
                }
                return false;
            }
            observing = true;
            return true;
        }
    }

    private void stopObserving() {
        synchronized (this) {
            if (observing) {
                try {
                    session.context().getContentResolver().unregisterContentObserver(observer);
                } catch (RuntimeException ignored) { }
                observing = false;
            }
        }
    }

    String prepareManualSync() {
        synchronized (statusLock) {
            if (!isModernEligible()) return null;
            String pair = session.pairing();
            if (pair == null) return null;
            forceNext.set(true);
            again.set(true);
            markSyncing(pair);
            return pair;
        }
    }

    void startPreparedSync(String preparedPair) {
        synchronized (statusLock) {
            if (!isModernEligible()) {
                again.set(false);
                forceNext.set(false);
                if (!running.get()) {
                    resetStuckSyncingIfIdle(preparedPair);
                }
                return;
            }
        }
        if (!ensureObserving()) {
            synchronized (statusLock) {
                again.set(false);
                forceNext.set(false);
                if (!running.get()) {
                    resetStuckSyncingIfIdle(preparedPair);
                }
            }
            return;
        }
        if ((again.get() || forceNext.get()) && running.compareAndSet(false, true)) {
            launchWorker(preparedPair);
        }
    }

    void refresh(boolean force) {
        if (closed) return;
        if (!isEnabled(session.context())) {
            session.handler().removeCallbacks(changed);
            stopObserving();
            synchronized (statusLock) {
                again.set(false);
                forceNext.set(false);
                if (!running.get()) {
                    resetStuckSyncingIfIdle(session.pairing());
                }
            }
            return;
        }
        if (force) forceNext.set(true);
        String pair = session.pairing();
        if (!isModernEligible() || pair == null) {
            synchronized (statusLock) {
                if (!running.get()) {
                    again.set(false);
                    forceNext.set(false);
                    resetStuckSyncingIfIdle(pair);
                }
            }
            return;
        }
        if (force) {
            synchronized (statusLock) {
                if (!isModernEligible()) {
                    if (!running.get()) {
                        again.set(false);
                        forceNext.set(false);
                        resetStuckSyncingIfIdle(pair);
                    }
                    return;
                }
                markSyncing(pair);
            }
        }
        if (!ensureObserving()) {
            synchronized (statusLock) {
                again.set(false);
                forceNext.set(false);
                if (!running.get()) {
                    resetStuckSyncingIfIdle(pair);
                }
            }
            return;
        }
        again.set(true);
        if (running.compareAndSet(false, true)) {
            launchWorker(pair);
        }
    }

    private void launchWorker(String fallbackPair) {
        try {
            worker.execute(() -> {
                try {
                    do {
                        again.set(false);
                        synchronize(forceNext.getAndSet(false));
                    } while (isModernEligible() && (again.get() || forceNext.get()));
                } finally {
                    running.set(false);
                    boolean shouldRepost;
                    synchronized (statusLock) {
                        boolean eligible = isModernEligible();
                        shouldRepost = eligible && (again.get() || forceNext.get());
                        if (!shouldRepost && !running.get()) {
                            if (!eligible) {
                                again.set(false);
                                forceNext.set(false);
                            }
                            resetStuckSyncingIfIdle(fallbackPair);
                        }
                    }
                    if (shouldRepost) {
                        session.handler().post(changed);
                    }
                }
            });
        } catch (RejectedExecutionException stopped) {
            running.set(false);
            synchronized (statusLock) {
                again.set(false);
                forceNext.set(false);
                if (!running.get()) {
                    resetStuckSyncingIfIdle(fallbackPair);
                }
            }
        }
    }

    private void synchronize(boolean force) {
        UUID epoch = session.epoch();
        String pair = session.pairing();
        var p = preferences(session.context());
        String state = "RETRY_NEEDED";
        UUID request = null;
        try {
            if (epoch == null || pair == null) throw new IOException("Calendar sync context unavailable");
            check(pair, epoch);
            var snapshot = AndroidCalendarSource.read(session.context());
            String command = EventKitCalendarCommand.command(snapshot);
            byte[] commandBytes = command.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            String digest;
            try {
                digest = java.util.Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(commandBytes));
            } finally {
                Arrays.fill(commandBytes, (byte) 0);
            }
            boolean alreadyTransferred = digest.equals(p.getString(pair + ".digest", ""))
                    && "TRANSFERRED".equals(p.getString(pair + ".status", ""));
            if (!force && alreadyTransferred) {
                state = "TRANSFERRED";
                session.log("CALENDAR SYNC: unchanged=true calendars=" + snapshot.calendars().size()
                        + " events=" + snapshot.events().size() + "; details logged=false.");
                return;
            }
            synchronized (statusLock) {
                if (!isModernEligible()) {
                    throw new IOException("Calendar synchronization context changed");
                }
                p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
            }
            request = UUID.randomUUID();
            expectedReceipt = request;
            receipts.clear();
            check(pair, epoch);
            long commandDeadline = SystemClock.elapsedRealtime() + EventKitCalendarCommand.REQUEST_TIMEOUT_MS;
            if (!OperationalWatchService.sendCommand(command, request, epoch, commandDeadline)) {
                throw new IOException("Calendar request not queued");
            }
            long waitDeadline = commandDeadline + RECEIPT_GRACE_MS;
            boolean accepted = false;
            while (SystemClock.elapsedRealtime() < waitDeadline) {
                check(pair, epoch);
                BridgeCommandCodec.Status receipt;
                try {
                    receipt = receipts.poll(1, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Calendar sync interrupted");
                }
                if (receipt == null || !request.equals(receipt.id()) || !epoch.equals(receipt.epoch())) continue;
                if (receipt.stage() == BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED) {
                    accepted = true;
                    break;
                }
                if (Set.of(BridgeCommandCodec.Stage.REJECTED, BridgeCommandCodec.Stage.EXPIRED,
                        BridgeCommandCodec.Stage.FAILED, BridgeCommandCodec.Stage.UNKNOWN).contains(receipt.stage())) {
                    throw new IOException("Calendar sync did not complete");
                }
            }
            if (!accepted) throw new IOException("Calendar sync receipt timed out");
            check(pair, epoch);
            if (!p.edit().putString(pair + ".digest", digest)
                    .putInt(pair + ".calendars", snapshot.calendars().size())
                    .putInt(pair + ".events", snapshot.events().size())
                    .putLong(pair + ".syncedAt", System.currentTimeMillis())
                    .commit()) {
                throw new IOException("Calendar checkpoint unavailable");
            }
            state = "TRANSFERRED";
            session.log("CALENDAR SYNC: Watch accepted reset END calendars=" + snapshot.calendars().size()
                    + " events=" + snapshot.events().size() + "; details logged=false.");
        } catch (Exception incomplete) {
            state = "RETRY_NEEDED";
            session.log("CALENDAR SYNC: incomplete; errorClass=" + incomplete.getClass().getSimpleName()
                    + "; details logged=false.");
        } finally {
            synchronized (statusLock) {
                if (pair != null) {
                    if (!isEnabled(session.context())) {
                        if ("TRANSFERRED".equals(state)) {
                            p.edit().putString(pair + ".status", "TRANSFERRED").apply();
                        } else if ("SYNCING".equals(p.getString(pair + ".status", ""))) {
                            p.edit().putString(pair + ".status", "READY").apply();
                        }
                    } else if (!(isModernEligible() && (again.get() || forceNext.get()))) {
                        p.edit().putString(pair + ".status", state).apply();
                    }
                }
            }
            expectedReceipt = null;
            receipts.clear();
        }
    }

    private void check(String pair, UUID epoch) throws IOException {
        if (closed || !isEnabled(session.context()) || !session.connected()
                || !epoch.equals(session.epoch())
                || !epoch.equals(OperationalWatchService.modernReadyEpoch())
                || !pair.equals(session.pairing())
                || !hasPermission()) {
            throw new IOException("Calendar synchronization context changed");
        }
    }

    @Override public void close() {
        closed = true;
        session.handler().removeCallbacks(changed);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener);
        stopObserving();
        worker.shutdownNow();
        expectedReceipt = null;
        receipts.clear();
    }
}
