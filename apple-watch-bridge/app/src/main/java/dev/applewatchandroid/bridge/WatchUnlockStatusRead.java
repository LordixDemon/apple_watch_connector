package dev.applewatchandroid.bridge;

import android.os.Bundle;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

/** Read-only capability check over the authenticated pair. A reply cannot grant Android trust. */
final class WatchUnlockStatusRead {
    private final OperationalSessionAccess host;
    private Consumer<Bundle> completion;
    private UUID pair, epoch, readToken;
    private long startedAt;

    WatchUnlockStatusRead(OperationalSessionAccess host) { this.host = host; }

    synchronized void start(Consumer<Bundle> callback) {
        if (completion != null) { callback.accept(result("BUSY")); return; }
        completion = callback;
        try {
            if (!host.connected() || host.stopping() || host.epoch() == null || host.pairing() == null) {
                finish("WATCH_DISCONNECTED", null); return;
            }
            pair = UUID.fromString(host.pairing()); epoch = host.epoch(); startedAt = SystemClock.elapsedRealtime();
            readToken = UUID.randomUUID();
            if (!OperationalWatchService.sendCommand(NativePairedUnlockStatus.COMMAND, UUID.randomUUID(), epoch)) {
                finish("WATCH_REQUEST_NOT_QUEUED", null); return;
            }
            UUID token = readToken;
            host.handler().postDelayed(() -> {
                synchronized (WatchUnlockStatusRead.this) {
                    if (completion != null && token.equals(readToken)) finish("WATCH_STATE_UNAVAILABLE", null);
                }
            }, 8_000);
        } catch (Exception invalid) { finish("WATCH_REQUEST_FAILED", null); }
    }

    synchronized void receive(BridgeApplicationEventCodec.Event event) {
        if (completion == null || !NativePairedUnlockStatus.TOPIC.equals(event.topic)
                || event.protobufType != NativePairedUnlockStatus.RESPONSE) return;
        byte[] plain = null;
        try {
            if (!current() || SystemClock.elapsedRealtime() - startedAt >= 8_000) {
                finish("WATCH_CONNECTION_CHANGED", null); return;
            }
            plain = event.payload();
            finish("PAIRED_STATE_RECEIVED", NativePairedUnlockStatus.response(plain));
        } catch (Exception invalid) { finish("WATCH_STATE_REJECTED", null); }
        finally { wipe(plain); }
    }

    synchronized void disconnected() { finish("WATCH_DISCONNECTED", null); }

    private boolean current() {
        return host.connected() && !host.stopping() && epoch.equals(host.epoch()) && pair.toString().equals(host.pairing());
    }

    private void finish(String code, NativePairedUnlockStatus.State state) {
        Consumer<Bundle> callback = completion;
        completion = null;
        readToken = null;
        if (callback == null) return;
        Bundle result = result(code);
        if (state != null) {
            result.putBoolean("passcodeEnabled", state.passcodeEnabled());
            result.putBoolean("unlockWatchWithPhoneEnabled", state.unlockWithPhoneEnabled());
        }
        host.log("WATCH UNLOCK preflight=" + code + "; authorizationGranted=false; valuesLogged=false.");
        callback.accept(result);
    }

    private static Bundle result(String code) {
        Bundle result = new Bundle();
        result.putString("code", code);
        result.putBoolean("authorizationAvailable", false);
        return result;
    }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
