package dev.applewatchandroid.bridge;

import java.util.*;
import java.util.concurrent.*;

/** Separate helper processes preserve the live HAL, shared HCI broker and Android trust agent. */
final class RootAndroidAlarmControl {
    private static final ExecutorService WORKER =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(4),
                    r -> {
                        Thread t = new Thread(r, "NativeAndroidAlarms");
                        t.setDaemon(true);
                        return t;
                    });

    static void submit(BridgeCommandCodec.Request request) {
        try {
            WORKER.execute(() -> execute(request));
        } catch (RejectedExecutionException full) {
            publish(request, null);
        }
    }

    private static void execute(BridgeCommandCodec.Request request) {
        Process process = null;
        byte[] input = null, output = null, result = null;
        try {
            if (!ProtocolHost.OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime()))
                return;
            if (!"0".equals(RootWorldClockSource.user(BridgePaths.files())))
                throw new IllegalStateException("Alarm adapter requires the owner user");
            input = AndroidAlarmCodec.encode(AndroidAlarmCodec.parseCommand(request.command()));
            String cp = System.getProperty("java.class.path");
            if (!isTrustedApkClasspath(cp))
                throw new IllegalStateException("Alarm helper unavailable");
            ProcessBuilder builder =
                    new ProcessBuilder(
                                    "/system/bin/app_process",
                                    "/system/bin",
                                    "dev.applewatchandroid.bridge.ClockProviderBroker")
                            .redirectError(new java.io.File("/dev/null"));
            builder.environment().put("CLASSPATH", cp);
            process = builder.start();
            try (var sink = process.getOutputStream()) {
                sink.write(input);
            }
            Process running = process;
            var read =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return running.getInputStream().readNBytes(96001);
                                } catch (java.io.IOException failed) {
                                    throw new CompletionException(failed);
                                }
                            });
            output = read.get(48, TimeUnit.SECONDS);
            if (output.length > 96000 || !process.waitFor(1, TimeUnit.SECONDS))
                throw new IllegalStateException("Alarm helper timeout");
            String text = new String(output, java.nio.charset.StandardCharsets.US_ASCII);
            String line = null;
            for (String candidate : text.split("\n"))
                if (candidate.startsWith(AndroidAlarmCodec.OUTPUT)) {
                    if (line != null) throw new IllegalStateException("Duplicate alarm response");
                    line = candidate;
                }
            if (line == null) throw new IllegalStateException("Alarm helper unavailable");
            result = Base64.getDecoder().decode(line.substring(AndroidAlarmCodec.OUTPUT.length()));
            AndroidAlarmCodec.result(result);
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            publish(request, result);
            if (input != null) Arrays.fill(input, (byte) 0);
            if (output != null) Arrays.fill(output, (byte) 0);
            if (result != null) Arrays.fill(result, (byte) 0);
        }
    }

    static boolean isTrustedApkClasspath(String cp) {
        return cp != null
                && !cp.contains("..")
                && cp.matches(
                        "/(?:data/app|(?:system|product|system_ext)/(?:priv-)?app)/[A-Za-z0-9_~=/.-]+\\.apk");
    }

    private static void publish(BridgeCommandCodec.Request request, byte[] result) {
        byte[] bytes = null, frame = null;
        boolean own = result == null;
        try {
            if (own)
                result = AndroidAlarmCodec.result(new AndroidAlarmCodec.Reply(false, List.of()));
            bytes = AndroidAlarmCodec.receipt(request, result);
            try (var event =
                    new BridgeApplicationEventCodec.Event(
                            AndroidAlarmCodec.TOPIC, 0, false, bytes)) {
                frame = BridgeApplicationEventCodec.encode(event);
                System.out.println(
                        BridgeApplicationEventCodec.PREFIX
                                + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                System.out.flush();
            }
        } finally {
            if (own && result != null) Arrays.fill(result, (byte) 0);
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
            ProtocolHost.OPERATIONAL_REQUESTS.clockLocalConsumed(request);
        }
    }
}
