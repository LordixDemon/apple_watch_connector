package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** Used only by the alarm worker. Watch results are correlated to the same pair/epoch. */
final class NativeAlarmClient implements AndroidAlarmSync.WatchAlarmClient {
    private final OperationalSessionAccess session;
    private String pair;
    private UUID epoch;

    NativeAlarmClient(OperationalSessionAccess session) {
        this.session = session;
    }

    @Override
    public void bind(String pair, UUID epoch) {
        this.pair = pair;
        this.epoch = epoch;
    }

    @Override
    public void current() throws IOException {
        if (session.stopping()
                || !session.connected()
                || !Objects.equals(pair, session.pairing())
                || epoch == null
                || !epoch.equals(session.epoch()))
            throw new IOException("Alarm connection changed");
    }

    private byte[] call(UUID id, String command, java.util.function.Predicate<byte[]> owns)
            throws Exception {
        current();
        var queue = new ArrayBlockingQueue<byte[]>(1);
        BridgeIpcDispatcher.OnApplicationMessageListener listener =
                event -> {
                    if (!NativeAlarmIntentCodec.TOPIC.equals(event.topic)
                            || event.protobufType != NativeTimerIntentCodec.RESPONSE_TYPE
                            || !event.response) return;
                    byte[] bytes = event.payload();
                    try {
                        if (owns.test(bytes) && queue.offer(bytes)) bytes = null;
                    } catch (IllegalArgumentException foreign) {
                        /* Another request owns this receipt. */
                    } finally {
                        if (bytes != null) Arrays.fill(bytes, (byte) 0);
                    }
                };
        BridgeIpcDispatcher.getInstance().addApplicationListener(listener);
        try {
            if (!OperationalWatchService.sendCommand(command, id, epoch)) throw new NotSent();
            long deadline = android.os.SystemClock.elapsedRealtime() + 20000;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                current();
                byte[] bytes = queue.poll(500, TimeUnit.MILLISECONDS);
                if (bytes != null) {
                    try {
                        current();
                        return bytes;
                    } catch (Exception changed) {
                        Arrays.fill(bytes, (byte) 0);
                        throw changed;
                    }
                }
            }
            throw new IOException("Alarm response unavailable");
        } finally {
            BridgeIpcDispatcher.getInstance().removeApplicationListener(listener);
            byte[] bytes;
            while ((bytes = queue.poll()) != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    @Override
    public NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request request) throws Exception {
        UUID id = UUID.randomUUID();
        byte[] bytes =
                call(
                        id,
                        NativeAlarmIntentCodec.command(request),
                        b -> NativeAlarmIntentCodec.reply(id, request, b).isPresent());
        try {
            return NativeAlarmIntentCodec.reply(id, request, bytes).orElseThrow();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static final class NotSent extends IOException {
        NotSent() {
            super("Alarm request not queued");
        }
    }
}
