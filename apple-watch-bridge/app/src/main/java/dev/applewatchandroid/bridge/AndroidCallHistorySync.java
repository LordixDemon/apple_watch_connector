package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.provider.CallLog;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded mobile-call history mirror; an IDS app receipt is delivery, not a Watch DB commit. */
final class AndroidCallHistorySync implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<BridgeCommandCodec.Status> receipts = new ArrayBlockingQueue<>(16);
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean();
    private volatile boolean closed;
    private boolean observing;
    private volatile UUID expectedReceipt;
    private final Runnable changed = this::refresh;
    private final ContentObserver observer;
    private final BridgeIpcDispatcher.OnOperationStatusListener listener = status -> {
        if (running.get() && status.id().equals(expectedReceipt)) receipts.offer(status);
    };

    AndroidCallHistorySync(OperationalSessionAccess session) {
        this.session = session;
        observer = new ContentObserver(session.handler()) {
            @Override public void onChange(boolean selfChange) {
                session.handler().removeCallbacks(changed); session.handler().postDelayed(changed, 3000);
            }
        };
        BridgeIpcDispatcher.getInstance().addOperationListener(listener);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-call-history-sync", Context.MODE_PRIVATE);
    }

    static void enabled(Context context, boolean value) { preferences(context).edit().putBoolean("enabled", value).apply(); }

    static Bundle status(Context context) {
        var p = preferences(context); boolean enabled = p.getBoolean("enabled", false);
        String pair = OperationalWatchService.currentPairing(), key = pair == null ? p.getString("lastPair", "") : pair;
        String state = !enabled ? "OFF" : context.checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED ? "PERMISSION_REQUIRED"
                : pair == null ? "WAITING_FOR_WATCH" : p.getString(key + ".status", "READY");
        Bundle result = new Bundle(); result.putString("status", state);
        result.putBoolean("callHistoryEnabled", enabled); result.putInt("callHistoryCount", p.getInt(key + ".count", 0));
        result.putLong("callHistorySentAt", p.getLong(key + ".sentAt", 0)); return result;
    }

    void refresh() {
        if (closed || !preferences(session.context()).getBoolean("enabled", false) || !session.connected()
                || session.epoch() == null || session.context().checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) return;
        synchronized (this) {
            if (!observing) {
                try { session.context().getContentResolver().registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer); }
                catch (SecurityException permissionChanged) { return; }
                observing = true;
            }
        }
        again.set(true);
        if (!running.compareAndSet(false, true)) return;
        try { worker.execute(() -> {
            try {
                do { again.set(false); synchronize(); }
                while (!closed && again.get() && session.connected() && preferences(session.context()).getBoolean("enabled", false));
            } finally { running.set(false); if (!closed && again.get()) session.handler().post(changed); }
        }); } catch (java.util.concurrent.RejectedExecutionException stopped) { running.set(false); }
    }

    private void synchronize() {
        UUID epoch = session.epoch(); String pair = session.pairing(); if (epoch == null || pair == null) return;
        var p = preferences(session.context()); var pending = new ArrayList<byte[]>(); Set<String> next = new HashSet<>();
        try {
            check(pair, epoch); p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
            Set<String> old = new HashSet<>(p.getStringSet(pair + ".records", Set.of()));
            if (old.size() > 100) throw new IOException("Call history checkpoint bounds");
            // Read the bounded source first (at most 100 records) so an unchanged history costs no radio traffic.
            var records = new ArrayList<byte[]>();
            try {
                AndroidCallHistorySource.read(session.context(), call -> {
                    check(pair, epoch);
                    if (!next.add(call.identifier().toString())) throw new IOException("Duplicate call history source identifier");
                    // Native Insert reconciles matching fingerprints, including calls already recorded by Watch.
                    byte[] record = NativeCallHistorySyncCodec.upsert(call, false);
                    if (record.length > NativeCallHistorySyncCodec.MAX_BATCH_BYTES - 2048) {
                        Arrays.fill(record, (byte) 0); throw new IOException("Call history record bounds");
                    }
                    records.add(record);
                });
                String digest = CallHistoryDigest.of(records, next);
                if (old.equals(next) && digest.equals(p.getString(pair + ".digest", ""))) {
                    // Delta sync: nothing changed since the last acknowledged transfer to this pair.
                    p.edit().putString(pair + ".status", "TRANSFERRED").apply();
                    session.log("CALL HISTORY SYNC: unchanged=true; transfer skipped.");
                    return;
                }
                int bytes = 0;
                for (int index = 0; index < records.size(); index++) {
                    byte[] record = records.get(index);
                    if (pending.size() == 20 || bytes + record.length > NativeCallHistorySyncCodec.MAX_BATCH_BYTES - 2048) {
                        flush(pair, epoch, pending); bytes = 0;
                    }
                    pending.add(record); records.set(index, null); bytes += record.length;
                }
                for (String id : old) {
                    if (next.contains(id)) continue;
                    if (pending.size() == 20) flush(pair, epoch, pending);
                    // Only identifiers exported by this pair are eligible for a tombstone.
                    pending.add(NativeCallHistorySyncCodec.delete(UUID.fromString(id)));
                }
                if (!pending.isEmpty()) flush(pair, epoch, pending);
                if (!p.edit().putStringSet(pair + ".records", next).putInt(pair + ".count", next.size())
                        .putString(pair + ".digest", digest)
                        .putLong(pair + ".sentAt", System.currentTimeMillis()).putString(pair + ".status", "TRANSFERRED").commit())
                    throw new IOException("Call history checkpoint unavailable");
            } finally { for (byte[] record : records) if (record != null) Arrays.fill(record, (byte) 0); }
            session.log("CALL HISTORY SYNC: appReceipts=true records=" + next.size() + "; Watch database commit not inferred; details logged=false.");
        } catch (Exception incomplete) {
            p.edit().putString(pair + ".status", "RETRY_NEEDED").apply();
            session.log("CALL HISTORY SYNC: incomplete; errorClass=" + incomplete.getClass().getSimpleName() + "; details logged=false.");
        } finally { for (byte[] bytes : pending) Arrays.fill(bytes, (byte) 0); }
    }

    private void flush(String pair, UUID epoch, ArrayList<byte[]> pending) throws IOException {
        byte[] payload = null;
        UUID request = UUID.randomUUID(); receipts.clear(); expectedReceipt = request;
        try {
            check(pair, epoch); payload = NativeCallHistorySyncCodec.dictionary(pending);
            if (!OperationalWatchService.sendCommand(NativeCallHistorySyncCodec.command(payload), request, epoch))
                throw new IOException("Call history request not queued");
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
            for (byte[] record : pending) Arrays.fill(record, (byte) 0); pending.clear();
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 60000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            check(pair, epoch);
            BridgeCommandCodec.Status receipt;
            try { receipt = receipts.poll(1, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Call history transfer interrupted"); }
            if (receipt == null || !request.equals(receipt.id()) || !epoch.equals(receipt.epoch())) continue;
            if (receipt.stage() == BridgeCommandCodec.Stage.APP_ACK_RECEIVED) return;
            if (Set.of(BridgeCommandCodec.Stage.REJECTED, BridgeCommandCodec.Stage.EXPIRED,
                    BridgeCommandCodec.Stage.FAILED, BridgeCommandCodec.Stage.UNKNOWN).contains(receipt.stage()))
                throw new IOException("Call history delivery did not complete");
        }
        throw new IOException("Call history receipt timed out");
    }

    private void check(String pair, UUID epoch) throws IOException {
        if (closed || !session.connected() || !epoch.equals(session.epoch()) || !pair.equals(session.pairing())
                || !preferences(session.context()).getBoolean("enabled", false)
                || session.context().checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED)
            throw new IOException("Call history context changed");
    }

    @Override public void close() {
        closed = true; session.handler().removeCallbacks(changed);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener);
        synchronized (this) { if (observing) session.context().getContentResolver().unregisterContentObserver(observer); }
        worker.shutdownNow(); expectedReceipt = null; receipts.clear();
    }
}
