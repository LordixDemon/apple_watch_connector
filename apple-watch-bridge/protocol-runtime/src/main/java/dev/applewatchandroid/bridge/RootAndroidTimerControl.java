package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.concurrent.*;

/** Fixed Clock actions off the HAL/stdin threads. Completion still requires a source read. */
final class RootAndroidTimerControl {
    private static final ExecutorService WORKER =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(8),
                    task -> {
                        Thread t = new Thread(task, "AndroidClockControl");
                        t.setDaemon(true);
                        return t;
                    });

    static void submit(BridgeCommandCodec.Request request) {
        try {
            WORKER.execute(() -> execute(request));
        } catch (RejectedExecutionException full) {
            publish(request, false);
        }
    }

    private static void execute(BridgeCommandCodec.Request request) {
        boolean dispatched = false;
        Process process = null;
        try {
            if (!ProtocolHost.OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime()))
                return;
            var action = AndroidTimerControlCodec.parse(request.command());
            String clockPackage = RootWorldClockSource.detectPackage(ProtocolPaths.files());
            process =
                    new ProcessBuilder(
                                    AndroidTimerControlCodec.arguments(
                                            action,
                                            RootWorldClockSource.user(ProtocolPaths.files()),
                                            clockPackage))
                            .redirectOutput(new java.io.File("/dev/null"))
                            .redirectError(new java.io.File("/dev/null"))
                            .start();
            dispatched = process.waitFor(6, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            publish(request, dispatched);
        }
    }

    private static void publish(BridgeCommandCodec.Request request, boolean dispatched) {
        byte[] bytes = null, frame = null;
        try {
            bytes = AndroidTimerControlCodec.result(request, dispatched);
            try (var event =
                    new BridgeApplicationEventCodec.Event(
                            AndroidTimerControlCodec.TOPIC, 0, false, bytes)) {
                frame = BridgeApplicationEventCodec.encode(event);
                System.out.println(
                        BridgeApplicationEventCodec.PREFIX
                                + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                System.out.flush();
            }
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
            ProtocolHost.OPERATIONAL_REQUESTS.clockLocalConsumed(request);
        }
    }
}
