package dev.applewatchandroid.bridge;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** Only fresh authenticated Watch requests may claim a carrier send. Reconnects replay results, never SMS. */
final class AndroidSmsSender implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final SmsSendLedger ledger;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private record Receipt(String pair, UUID id, UUID epoch, boolean success) {}
    private final ConcurrentHashMap<UUID, Receipt> inFlight = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private final Runnable retry = this::flush;
    private final BridgeIpcDispatcher.OnOperationStatusListener listener = this::operationStatus;
    private void operationStatus(BridgeCommandCodec.Status status) {
        var sent = inFlight.get(status.id()); if (sent == null || !sent.epoch().equals(status.epoch())) return;
        if (status.stage() == BridgeCommandCodec.Stage.APP_ACK_RECEIVED) {
            inFlight.remove(status.id());
            execute(() -> {
                ledger.acknowledged(sent.pair(), sent.id(), sent.success());
                session.log("SMS SEND: Watch acknowledged " + (sent.success() ? "local-message-sent" : "local-message-error"));
            });
        } else if (java.util.Set.of(BridgeCommandCodec.Stage.FAILED, BridgeCommandCodec.Stage.EXPIRED,
                BridgeCommandCodec.Stage.REJECTED, BridgeCommandCodec.Stage.UNKNOWN).contains(status.stage())) inFlight.remove(status.id());
    }

    AndroidSmsSender(OperationalSessionAccess session) {
        this.session = session; ledger = new SmsSendLedger(session.context());
        BridgeIpcDispatcher.getInstance().addOperationListener(listener);
    }
    static boolean enabled(Context context) { return context.getSharedPreferences("watch-sms-sync", 0).getBoolean("sendEnabled", false); }
    static void enabled(Context context, boolean value) { context.getSharedPreferences("watch-sms-sync", 0).edit().putBoolean("sendEnabled", value).apply(); }

    void receive(byte[] payload) {
        NativeSmsOutgoingCodec.Outgoing request;
        try {
            request = NativeSmsOutgoingCodec.request(payload);
        } catch (IllegalArgumentException unsupported) {
            UUID failedId = NativeSmsOutgoingCodec.extractMessageGuid(payload);
            UUID currentEpoch = session.epoch();
            if (failedId != null && currentEpoch != null && session.connected()) {
                OperationalWatchService.sendCommand(
                        NativeSmsOutgoingCodec.resultCommand(failedId, false), UUID.randomUUID(), currentEpoch);
            }
            session.log("SMS SEND: unsupported Watch SMS request rejected; local-message-error=" + (failedId != null) + "; contents logged=false.");
            return;
        }
        if (request == null) return;
        String pair = session.pairing(); UUID epoch = session.epoch();
        if (pair == null || epoch == null || !session.connected()) return;
        execute(() -> send(pair, epoch, request));
    }

    private void send(String pair, UUID epoch, NativeSmsOutgoingCodec.Outgoing request) {
        SmsSendLedger.Claim claim = null;
        try {
            byte[] input = (request.recipient() + "\0" + request.country() + "\0" + request.body()).getBytes(StandardCharsets.UTF_8);
            String digest;
            try { digest = android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(input), android.util.Base64.NO_WRAP); }
            finally { Arrays.fill(input, (byte) 0); }
            int subscription = SubscriptionManager.getDefaultSmsSubscriptionId();
            boolean allowed = enabled(session.context()) && session.context().checkSelfPermission(Manifest.permission.SEND_SMS)
                    == PackageManager.PERMISSION_GRANTED && SubscriptionManager.isValidSubscriptionId(subscription);
            SmsManager manager = allowed ? session.context().getSystemService(SmsManager.class).createForSubscriptionId(subscription) : null;
            var parts = manager == null ? new ArrayList<>(java.util.List.of(request.body())) : manager.divideMessage(request.body());
            // No truncation; an unsupported long message fails before the carrier is called.
            if (parts.isEmpty() || parts.size() > 10) { allowed = false; parts = new ArrayList<>(java.util.List.of(request.body())); }
            claim = ledger.claim(pair, request.identifier(), digest, parts.size());
            if (!claim.fresh()) { flush(); return; }
            if (!allowed || closed || !session.connected() || !pair.equals(session.pairing()) || !epoch.equals(session.epoch())
                    || subscription != SubscriptionManager.getDefaultSmsSubscriptionId()
                    || session.context().checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED
                    || !enabled(session.context())) { ledger.fail(claim.token()); flush(); return; }
            var callbacks = new ArrayList<PendingIntent>();
            for (int i = 0; i < parts.size(); i++) {
                var intent = new Intent(session.context(), SmsSentReceiver.class)
                        .setData(Uri.parse("bridge-sms-result://" + claim.token() + "/" + i));
                callbacks.add(PendingIntent.getBroadcast(session.context(), 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            }
            if (parts.size() == 1) manager.sendTextMessage(request.recipient(), null, parts.get(0), callbacks.get(0), null);
            else manager.sendMultipartTextMessage(request.recipient(), null, parts, callbacks, null);
            session.log("SMS SEND: carrier handoff requested; carrier success pending; contents/number logged=false.");
        } catch (Exception failure) {
            if (claim != null && claim.fresh()) ledger.fail(claim.token());
            session.log("SMS SEND: request incomplete; errorClass=" + failure.getClass().getSimpleName() + "; contents/number logged=false.");
            flush();
        }
    }

    void connected() { inFlight.clear(); flush(); }
    void flush() {
        if (closed) return;
        execute(() -> {
            String pair = session.pairing(); UUID epoch = session.epoch();
            if (pair == null || epoch == null || !session.connected()) return;
            var pending = ledger.pending(pair);
            for (var result : pending) {
                if (inFlight.values().stream().anyMatch(x -> x.pair().equals(pair) && x.id().equals(result.identifier()) && x.epoch().equals(epoch))) continue;
                UUID operation = UUID.randomUUID(); inFlight.put(operation, new Receipt(pair, result.identifier(), epoch, result.success()));
                if (!OperationalWatchService.sendCommand(NativeSmsOutgoingCodec.resultCommand(result.identifier(), result.success()), operation, epoch))
                    inFlight.remove(operation);
            }
            session.handler().removeCallbacks(retry);
            if (!pending.isEmpty() && !closed && session.connected()) {
                session.handler().postDelayed(retry, 30000);
            }
        });
    }

    private void execute(Runnable action) {
        if (closed) return;
        try { worker.execute(() -> { try { action.run(); } catch (Exception failure) {
            session.log("SMS SEND: private state unavailable; errorClass=" + failure.getClass().getSimpleName() + "; contents logged=false.");
        } }); } catch (java.util.concurrent.RejectedExecutionException stopped) { /* Service closed. */ }
    }
    @Override public void close() {
        closed = true; session.handler().removeCallbacks(retry);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener); inFlight.clear();
        // The worker may still commit a carrier callback; close SQLite after queued work completes.
        worker.execute(ledger::close); worker.shutdown();
    }
}
