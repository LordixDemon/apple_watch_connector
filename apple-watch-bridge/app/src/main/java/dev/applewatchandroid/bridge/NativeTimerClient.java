package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/**
 * Serialized by AndroidTimerSync. Each request owns its listener and must keep the same pair/epoch.
 */
final class NativeTimerClient {
    private final OperationalSessionAccess session;
    private String boundPair;
    private UUID boundEpoch;

    NativeTimerClient(OperationalSessionAccess session) {
        this.session = session;
    }

    void bind(UUID pair, UUID epoch) {
        boundPair = pair.toString();
        boundEpoch = epoch;
    }

    private void current(String pair, UUID epoch) throws IOException {
        if (session.stopping()
                || !session.connected()
                || epoch == null
                || !epoch.equals(session.epoch())
                || pair == null
                || !pair.equals(session.pairing()))
            throw new IOException("Timer connection changed");
    }

    List<NativeTimerIntentCodec.Timer> read() throws Exception {
        var reply =
                call(
                        new NativeTimerIntentCodec.Request(
                                NativeTimerIntentCodec.Action.SEARCH, null, 0, null));
        if (reply.isPresent() && reply.get().success()) return reply.get().timers();
        throw new IOException("Watch timers unavailable");
    }

    Optional<NativeTimerIntentCodec.Reply> call(NativeTimerIntentCodec.Request request)
            throws Exception {
        String pair = boundPair;
        UUID epoch = boundEpoch, id = UUID.randomUUID();
        current(pair, epoch);
        var queue = new ArrayBlockingQueue<Optional<NativeTimerIntentCodec.Reply>>(1);
        BridgeIpcDispatcher.OnApplicationMessageListener listener =
                event -> {
                    if (!NativeTimerIntentCodec.TOPIC.equals(event.topic)
                            || event.protobufType != 0
                            || !event.response) return;
                    byte[] payload = event.payload();
                    try {
                        var reply = NativeTimerIntentCodec.reply(id, request, payload);
                        // An empty reply has no ACE identity and can belong to another Siri
                        // request.
                        if (reply.isPresent()) queue.offer(reply);
                    } catch (IllegalArgumentException foreign) {
                        /* ACE correlation belongs to another request. */
                    } finally {
                        Arrays.fill(payload, (byte) 0);
                    }
                };
        BridgeIpcDispatcher.getInstance().addApplicationListener(listener);
        try {
            if (!OperationalWatchService.sendCommand(
                    NativeTimerIntentCodec.command(request), id, epoch)) throw new NotSent();
            long deadline = android.os.SystemClock.elapsedRealtime() + 15000;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                current(pair, epoch);
                var value = queue.poll(500, TimeUnit.MILLISECONDS);
                if (value != null) {
                    current(pair, epoch);
                    return value;
                }
            }
            return Optional.empty();
        } finally {
            BridgeIpcDispatcher.getInstance().removeApplicationListener(listener);
        }
    }

    static final class NotSent extends IOException {
        NotSent() {
            super("Timer request not queued");
        }
    }
}
