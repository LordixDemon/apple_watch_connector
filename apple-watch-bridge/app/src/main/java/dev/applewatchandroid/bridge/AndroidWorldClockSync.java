package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Explicit one-way world-city mirror, with per-pair receipt checkpoints and reconnect retries. */
final class AndroidWorldClockSync implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final ClockAppProvider clock;
    private final java.util.function.BooleanSupplier interactive;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<BridgeCommandCodec.Status> receipts =
            new ArrayBlockingQueue<>(16);
    private volatile boolean closed, running;
    private volatile UUID expected;
    private final Runnable poll = this::refresh;
    private final BridgeIpcDispatcher.OnOperationStatusListener listener =
            status -> {
                if (status.id().equals(expected)) receipts.offer(status);
            };

    AndroidWorldClockSync(
            OperationalSessionAccess session,
            ClockAppProvider clock,
            java.util.function.BooleanSupplier interactive) {
        this.session = session;
        this.clock = clock;
        this.interactive = interactive;
        BridgeIpcDispatcher.getInstance().addOperationListener(listener);
    }

    private static android.content.SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-world-clock-sync", Context.MODE_PRIVATE);
    }

    static void enabled(Context context, boolean enabled) {
        var p = preferences(context);
        p.edit()
                .putBoolean("enabled", enabled)
                .putInt("revision", p.getInt("revision", 0) + 1)
                .apply();
    }

    static Bundle status(Context context) {
        var p = preferences(context);
        String pair = OperationalWatchService.currentPairing();
        String key = pair == null ? p.getString("lastPair", "") : pair;
        var result = new Bundle();
        boolean enabled = p.getBoolean("enabled", false);
        result.putBoolean("worldClocksEnabled", enabled);
        result.putInt("worldClocksCount", p.getInt(key + ".count", 0));
        result.putString(
                "status",
                !AospClockAppProvider.isInstalled(context)
                        ? "CLOCK_APP_UNAVAILABLE"
                        : !enabled
                                ? "OFF"
                                : pair == null
                                        ? "WAITING_FOR_WATCH"
                                        : p.getString(key + ".status", "READY"));
        return result;
    }

    // DeskClock offers no change broadcast. Its city list can only change while the screen is on,
    // so the
    // local (root-helper) read runs every 60 s only while interactive, once when the screen turns
    // off,
    // and on reconnect/toggle. The Watch is contacted only when the digest changes. Failures back
    // off.
    private final SyncCadence cadence = new SyncCadence(60_000, 60_000, -1, 30 * 60_000);

    synchronized void refresh() {
        session.handler().removeCallbacks(poll);
        if (closed
                || !session.connected()
                || session.epoch() == null
                || running
                || !clock.available()
                || !preferences(session.context()).getBoolean("enabled", false)) return;
        running = true;
        try {
            worker.execute(this::synchronize);
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            running = false;
        }
    }

    private void synchronize() {
        String pair = session.pairing();
        UUID epoch = session.epoch();
        var p = preferences(session.context());
        int revision = p.getInt("revision", 0);
        String state = "SOURCE_UNAVAILABLE";
        try {
            check(pair, epoch, revision);
            var cities = clock.readCities(epoch);
            if (cities.isEmpty()) {
                cadence.success();
                state = "NO_CITIES";
                return;
            }
            String command = NativeWorldClockCodec.command(cities);
            byte[] data = command.getBytes(StandardCharsets.UTF_8);
            String digest;
            try {
                digest =
                        android.util.Base64.encodeToString(
                                java.security.MessageDigest.getInstance("SHA-256").digest(data),
                                android.util.Base64.NO_WRAP);
            } finally {
                Arrays.fill(data, (byte) 0);
            }
            check(pair, epoch, revision);
            if (!digest.equals(p.getString(pair + ".digest", ""))) {
                state = "RETRY_NEEDED";
                p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
                UUID request = UUID.randomUUID();
                expected = request;
                receipts.clear();
                if (!OperationalWatchService.sendCommand(command, request, epoch))
                    throw new java.io.IOException("Clock request not queued");
                long deadline = android.os.SystemClock.elapsedRealtime() + 60000;
                boolean acknowledged = false;
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    check(pair, epoch, revision);
                    var receipt = receipts.poll(1, TimeUnit.SECONDS);
                    if (receipt == null
                            || !request.equals(receipt.id())
                            || !epoch.equals(receipt.epoch())) continue;
                    if (receipt.stage() == BridgeCommandCodec.Stage.APP_ACK_RECEIVED) {
                        acknowledged = true;
                        break;
                    }
                    if (Set.of(
                                    BridgeCommandCodec.Stage.REJECTED,
                                    BridgeCommandCodec.Stage.EXPIRED,
                                    BridgeCommandCodec.Stage.FAILED,
                                    BridgeCommandCodec.Stage.UNKNOWN)
                            .contains(receipt.stage())) break;
                }
                if (!acknowledged) throw new java.io.IOException("Clock receipt unavailable");
                check(pair, epoch, revision);
                if (!p.edit()
                        .putString(pair + ".digest", digest)
                        .putInt(pair + ".count", cities.size())
                        .commit()) throw new java.io.IOException("Clock checkpoint unavailable");
                session.log(
                        "WORLD CLOCK SYNC: cities="
                                + cities.size()
                                + "; appReceipt=true; visible state unverified; city details"
                                + " logged=false.");
            }
            cadence.success();
            state = "TRANSFERRED";
        } catch (Exception incomplete) {
            cadence.failure();
            if (incomplete instanceof InterruptedException) Thread.currentThread().interrupt();
            session.log(
                    "WORLD CLOCK SYNC: incomplete; errorClass="
                            + incomplete.getClass().getSimpleName()
                            + "; city details logged=false.");
        } finally {
            if (pair != null && revision == p.getInt("revision", 0))
                p.edit().putString("lastPair", pair).putString(pair + ".status", state).apply();
            expected = null;
            receipts.clear();
            running = false;
            session.handler().post(this::scheduleInteractiveCheck);
        }
    }

    private void scheduleInteractiveCheck() {
        session.handler().removeCallbacks(poll);
        long delay = cadence.delay(false, interactive.getAsBoolean(), false);
        if (delay >= 0
                && !closed
                && session.connected()
                && clock.available()
                && preferences(session.context()).getBoolean("enabled", false)) {
            session.handler().postDelayed(poll, delay);
        }
    }

    void disconnected() {
        session.handler().removeCallbacks(poll);
    }

    private void check(String pair, UUID epoch, int revision) throws java.io.IOException {
        if (closed
                || pair == null
                || epoch == null
                || !session.connected()
                || !pair.equals(session.pairing())
                || !epoch.equals(session.epoch())
                || !preferences(session.context()).getBoolean("enabled", false)
                || revision != preferences(session.context()).getInt("revision", 0))
            throw new java.io.IOException("Clock context changed");
    }

    @Override
    public void close() {
        closed = true;
        session.handler().removeCallbacks(poll);
        BridgeIpcDispatcher.getInstance().removeOperationListener(listener);
        worker.shutdownNow();
        expected = null;
        receipts.clear();
    }
}
