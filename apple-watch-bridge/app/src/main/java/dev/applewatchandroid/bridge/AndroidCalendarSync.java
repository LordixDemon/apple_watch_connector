package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.provider.CalendarContract;
import java.io.IOException;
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
    private static final long COMMAND_TIMEOUT_MS = 62_000L;
    private final OperationalSessionAccess session;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<BridgeCommandCodec.Status> receipts = new ArrayBlockingQueue<>(16);
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean(), forceNext = new AtomicBoolean();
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
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-calendar-sync", Context.MODE_PRIVATE);
    }

    static void markSyncing(Context context) {
        String pair = OperationalWatchService.currentPairing();
        if (pair == null) return;
        preferences(context).edit().putString("lastPair", pair)
                .putString(pair + ".status", "SYNCING").apply();
    }

    static Bundle status(Context context) {
        var p = preferences(context);
        String pair = OperationalWatchService.currentPairing();
        String key = pair == null ? p.getString("lastPair", "") : pair;
        String state = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED
                ? "PERMISSION_REQUIRED"
                : pair == null ? "WAITING_FOR_WATCH"
                : p.getString(key + ".status", "READY");
        Bundle result = new Bundle();
        result.putString("status", state);
        result.putInt("calendarCount", p.getInt(key + ".calendars", 0));
        result.putInt("calendarEventCount", p.getInt(key + ".events", 0));
        result.putLong("calendarSyncedAt", p.getLong(key + ".syncedAt", 0L));
        return result;
    }

    void refresh(boolean force) {
        if (closed) return;
        if (force) forceNext.set(true);
        if (session.context().checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED
                || !session.connected() || session.epoch() == null) return;
        synchronized (this) {
            if (!observing) {
                try {
                    session.context().getContentResolver().registerContentObserver(
                            CalendarContract.Events.CONTENT_URI, true, observer);
                    session.context().getContentResolver().registerContentObserver(
                            CalendarContract.Calendars.CONTENT_URI, true, observer);
                } catch (SecurityException permissionChanged) {
                    return;
                }
                observing = true;
            }
        }
        again.set(true);
        if (!running.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                try {
                    do {
                        again.set(false);
                        synchronize(forceNext.getAndSet(false));
                    } while (!closed && again.get() && session.connected()
                            && session.context().checkSelfPermission(Manifest.permission.READ_CALENDAR)
                            == PackageManager.PERMISSION_GRANTED);
                } finally {
                    running.set(false);
                    if (!closed && again.get()) session.handler().post(changed);
                }
            });
        } catch (RejectedExecutionException stopped) {
            running.set(false);
        }
    }

    private void synchronize(boolean force) {
        UUID epoch = session.epoch();
        String pair = session.pairing();
        if (epoch == null || pair == null) return;
        var p = preferences(session.context());
        String state = "RETRY_NEEDED";
        UUID request = null;
        try {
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
            p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
            request = UUID.randomUUID();
            expectedReceipt = request;
            receipts.clear();
            check(pair, epoch);
            if (!OperationalWatchService.sendCommand(command, request, epoch)) {
                throw new IOException("Calendar request not queued");
            }
            long deadline = android.os.SystemClock.elapsedRealtime() + COMMAND_TIMEOUT_MS;
            boolean accepted = false;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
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
                    .putString(pair + ".status", "TRANSFERRED").commit()) {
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
            if (pair != null) p.edit().putString(pair + ".status", state).apply();
            expectedReceipt = null;
            receipts.clear();
        }
    }

    private void check(String pair, UUID epoch) throws IOException {
        if (closed || !session.connected() || !epoch.equals(session.epoch()) || !pair.equals(session.pairing())
                || session.context().checkSelfPermission(Manifest.permission.READ_CALENDAR)
                != PackageManager.PERMISSION_GRANTED) {
            throw new IOException("Calendar synchronization context changed");
        }
    }

    @Override public void close() {
        closed = true;
        session.handler().removeCallbacks(changed);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener);
        synchronized (this) {
            if (observing) {
                session.context().getContentResolver().unregisterContentObserver(observer);
                observing = false;
            }
        }
        worker.shutdownNow();
        expectedReceipt = null;
        receipts.clear();
    }
}
