package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.provider.Telephony;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Opt-in incoming SMS import; persistent per-pair receipts prevent reconnect replay. */
final class AndroidSmsSync implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<BridgeCommandCodec.Status> receipts = new ArrayBlockingQueue<>(16);
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean();
    private volatile boolean closed;
    private boolean observing;
    private int revision;
    private volatile UUID expectedReceipt;
    private final Runnable changed = this::refresh;
    private final ContentObserver observer;
    private final BridgeIpcDispatcher.OnOperationStatusListener listener = status -> {
        if (running.get() && status.id().equals(expectedReceipt)) receipts.offer(status);
    };

    AndroidSmsSync(OperationalSessionAccess session) {
        this.session = session;
        observer = new ContentObserver(session.handler()) {
            @Override public void onChange(boolean selfChange) {
                session.handler().removeCallbacks(changed); session.handler().postDelayed(changed, 1500);
            }
        };
        BridgeIpcDispatcher.getInstance().addOperationListener(listener);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-sms-sync", Context.MODE_PRIVATE);
    }
    static void enabled(Context context, boolean enabled) {
        var p = preferences(context); p.edit().putBoolean("enabled", enabled).putInt("revision", p.getInt("revision", 0) + 1).apply();
    }
    static void receivingNumber(Context context, String number) {
        var p = preferences(context); p.edit().putString("receivingNumber", AndroidSmsSource.normalizeReceivingNumber(number))
                .putInt("revision", p.getInt("revision", 0) + 1).apply();
    }
    static Bundle status(Context context) {
        var p = preferences(context); boolean enabled = p.getBoolean("enabled", false);
        String pair = OperationalWatchService.currentPairing(), key = pair == null ? p.getString("lastPair", "") : pair;
        String state = !enabled ? "OFF" : context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED
                ? "PERMISSION_REQUIRED" : pair == null ? "WAITING_FOR_WATCH" : p.getString(key + ".status", "READY");
        var result = new Bundle(); result.putString("status", state); result.putBoolean("smsEnabled", enabled);
        result.putBoolean("smsSendEnabled", AndroidSmsSender.enabled(context));
        result.putBoolean("smsSendPermission", context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED);
        result.putInt("smsCount", p.getInt(key + ".count", 0)); result.putLong("smsSentAt", p.getLong(key + ".sentAt", 0));
        result.putString("receivingNumber", p.getString("receivingNumber", "")); return result;
    }

    void refresh() {
        if (closed) return;
        if (!preferences(session.context()).getBoolean("enabled", false)) {
            session.handler().removeCallbacks(changed);
            synchronized (this) {
                if (observing) { session.context().getContentResolver().unregisterContentObserver(observer); observing = false; }
            }
            return;
        }
        if (!session.connected() || session.epoch() == null
                || session.context().checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return;
        synchronized (this) {
            if (!observing) {
                try { session.context().getContentResolver().registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer); }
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
        var p = preferences(session.context());
        try {
            revision = p.getInt("revision", 0);
            check(pair, epoch); p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
            String saved = p.getString(pair + ".records", "{}");
            if (saved.length() > 32768) throw new IOException("SMS checkpoint bounds");
            var checkpoint = new JSONObject(saved); var next = new JSONObject();
            if (checkpoint.length() > AndroidSmsSource.LIMIT * 2) throw new IOException("SMS checkpoint bounds");
            int sent = 0;
            for (var message : AndroidSmsSource.read(session.context(), p.getString("receivingNumber", ""))) {
                check(pair, epoch);
                String command = NativeSmsRelayCodec.command(message), id = message.identifier().toString();
                byte[] encoded = command.getBytes(StandardCharsets.UTF_8);
                String digest;
                try { digest = android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(encoded), android.util.Base64.NO_WRAP); }
                finally { Arrays.fill(encoded, (byte) 0); }
                if (!digest.equals(checkpoint.optString(id))) {
                    deliver(pair, epoch, command);
                    check(pair, epoch); checkpoint.put(id, digest);
                    if (!p.edit().putString(pair + ".records", checkpoint.toString()).commit())
                        throw new IOException("SMS receipt checkpoint unavailable");
                    sent++;
                }
                next.put(id, digest);
            }
            check(pair, epoch);
            if (!p.edit().putString(pair + ".records", next.toString()).putInt(pair + ".count", next.length())
                    .putLong(pair + ".sentAt", System.currentTimeMillis()).putString(pair + ".status", "TRANSFERRED").commit())
                throw new IOException("SMS checkpoint unavailable");
            session.log("SMS SYNC: incoming=true records=" + next.length() + " changed=" + sent
                    + "; appReceipts=true; Watch database commit not inferred; contents logged=false.");
        } catch (Exception incomplete) {
            String state = incomplete instanceof AndroidSmsSource.NumberRequired ? "NUMBER_REQUIRED"
                    : incomplete instanceof AndroidSmsSource.SimRequired ? "SMS_SIM_REQUIRED" : "RETRY_NEEDED";
            p.edit().putString(pair + ".status", state).apply();
            session.log("SMS SYNC: incomplete; errorClass=" + incomplete.getClass().getSimpleName() + "; contents logged=false.");
        } finally { expectedReceipt = null; receipts.clear(); }
    }

    private void deliver(String pair, UUID epoch, String command) throws IOException {
        UUID request = UUID.randomUUID(); receipts.clear(); expectedReceipt = request;
        check(pair, epoch);
        if (!OperationalWatchService.sendCommand(command, request, epoch)) throw new IOException("SMS request not queued");
        long deadline = android.os.SystemClock.elapsedRealtime() + 60000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            check(pair, epoch);
            BridgeCommandCodec.Status receipt;
            try { receipt = receipts.poll(1, TimeUnit.SECONDS); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new IOException("SMS import interrupted"); }
            if (receipt == null || !request.equals(receipt.id()) || !epoch.equals(receipt.epoch())) continue;
            if (receipt.stage() == BridgeCommandCodec.Stage.APP_ACK_RECEIVED) return;
            if (Set.of(BridgeCommandCodec.Stage.REJECTED, BridgeCommandCodec.Stage.EXPIRED,
                    BridgeCommandCodec.Stage.FAILED, BridgeCommandCodec.Stage.UNKNOWN).contains(receipt.stage()))
                throw new IOException("SMS delivery did not complete");
        }
        throw new IOException("SMS receipt timed out");
    }

    private void check(String pair, UUID epoch) throws IOException {
        if (closed || !session.connected() || !epoch.equals(session.epoch()) || !pair.equals(session.pairing())
                || !preferences(session.context()).getBoolean("enabled", false)
                || preferences(session.context()).getInt("revision", 0) != revision
                || session.context().checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
            throw new IOException("SMS context changed");
    }

    @Override public void close() {
        closed = true; session.handler().removeCallbacks(changed);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener);
        synchronized (this) { if (observing) session.context().getContentResolver().unregisterContentObserver(observer); observing = false; }
        worker.shutdownNow(); expectedReceipt = null; receipts.clear();
    }
}
