package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** DeskClock-compatible provider (AOSP DeskClock and Google Clock) backed by the Bridge root helper. */
final class AospClockAppProvider implements ClockAppProvider {
    static final String PACKAGE = "com.android.deskclock";
    static final List<String> PACKAGES = List.of("com.android.deskclock", "com.google.android.deskclock");
    private final OperationalSessionAccess session;
    private volatile AlarmSupport alarmSupport;
    private volatile boolean rootAccess;

    private record AlarmSupport(long updatedAt, String apk, boolean supported) {}

    AospClockAppProvider(OperationalSessionAccess session) {
        this.session = session;
    }

    private static PackageInfo installed(Context context) {
        for (String pkg : PACKAGES) {
            try {
                var info =
                        context.getPackageManager()
                                .getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0));
                if (info.applicationInfo != null && info.applicationInfo.enabled) return info;
            } catch (PackageManager.NameNotFoundException absent) {
                // Try next DeskClock-compatible package.
            }
        }
        return null;
    }

    static String installedPackage(Context context) {
        var info = installed(context);
        return info == null ? null : info.packageName;
    }

    static boolean isInstalled(Context context) {
        return installed(context) != null;
    }

    void rootAccess(boolean available) {
        rootAccess = available;
    }

    @Override
    public boolean available() {
        return rootAccess && isInstalled(session.context());
    }

    @Override
    public boolean ownsPackage(String packageName) {
        return packageName != null && PACKAGES.contains(packageName);
    }

    /**
     * Checks whether the installed DeskClock build is eligible for native alarm scheduling.
     * Works across any AOSP/LineageOS/custom ROM build without pinning a single APK hash;
     * obfuscated builds are detected cleanly without breaking timers or World Clock.
     */
    @Override
    public boolean supportsAlarms() {
        var info = installed(session.context());
        if (info == null
                || info.applicationInfo == null
                || !android.os.UserHandle.getUserHandleForUid(0)
                        .equals(android.os.Process.myUserHandle())) return false;
        String apk = info.applicationInfo.sourceDir;
        AlarmSupport cached = alarmSupport;
        if (cached != null
                && cached.updatedAt() == info.lastUpdateTime
                && Objects.equals(cached.apk(), apk)) {
            return cached.supported();
        }
        boolean supported = ClockProviderBroker.isEligibleClockApp(info.packageName, info.applicationInfo);
        alarmSupport = new AlarmSupport(info.lastUpdateTime, apk, supported);
        return supported;
    }

    @Override
    public List<AndroidTimerPreferences.Timer> readTimers(UUID epoch) throws Exception {
        return local(
                epoch,
                WorldClockSourceIpc.COMMAND,
                WorldClockSourceIpc.TOPIC,
                10_000,
                (payload, id, receiptEpoch) -> {
                    byte[] xml = WorldClockSourceIpc.decode(payload, id, receiptEpoch);
                    try {
                        return AndroidTimerSource.decode(xml);
                    } finally {
                        Arrays.fill(xml, (byte) 0);
                    }
                });
    }

    @Override
    public List<NativeWorldClockCodec.City> readCities(UUID epoch) throws Exception {
        return local(
                epoch,
                WorldClockSourceIpc.COMMAND,
                WorldClockSourceIpc.TOPIC,
                10_000,
                (payload, id, receiptEpoch) -> {
                    byte[] xml = WorldClockSourceIpc.decode(payload, id, receiptEpoch);
                    try {
                        return AndroidWorldClockSource.decode(session.context(), xml);
                    } finally {
                        Arrays.fill(xml, (byte) 0);
                    }
                });
    }

    @Override
    public void controlTimer(UUID epoch, AndroidTimerControlCodec.Request request)
            throws Exception {
        // Even a failed am receipt requires checking the actual Clock state before retrying.
        try {
            local(
                    epoch,
                    AndroidTimerControlCodec.command(request),
                    AndroidTimerControlCodec.TOPIC,
                    10_000,
                    AndroidTimerControlCodec::result);
        } catch (ReceiptTimeout timeout) {
            // The command can take effect even when the helper receipt is lost.
        }
    }

    @Override
    public AndroidAlarmCodec.Reply alarms(UUID epoch, AndroidAlarmCodec.Request request)
            throws Exception {
        if (!supportsAlarms()) throw new IOException("Unsupported Android Clock alarm adapter");
        var reply =
                local(
                        epoch,
                        AndroidAlarmCodec.command(request),
                        AndroidAlarmCodec.TOPIC,
                        55_000,
                        AndroidAlarmCodec::receipt);
        if (!reply.success()) throw new IOException("Native Android Clock unavailable");
        return reply;
    }

    /**
     * Builds the validated {@code am start --user 0} shell command for relaying a Watch snooze or
     * dismiss action to DeskClock / Google Clock. Strictly validates package, hour, and minute and
     * never interpolates {@link AlarmValue#label()}.
     */
    static String buildWatchAlarmActionCommand(
            WatchAlarmChangeHint.ActionKind kind, String pkg, AlarmValue alarm) {
        if (kind == null || pkg == null || !PACKAGES.contains(pkg) || alarm == null) {
            throw new IllegalArgumentException("Invalid Watch alarm relay target");
        }
        int hour = alarm.hour();
        int minute = alarm.minute();
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("Invalid Watch alarm time");
        }
        if (kind == WatchAlarmChangeHint.ActionKind.SNOOZED) {
            return "/system/bin/am start --user 0 -a android.intent.action.SNOOZE_ALARM"
                    + " --ez android.intent.extra.alarm.SKIP_UI true -p " + pkg;
        }
        // AOSP DeskClock FetchMatchingAlarmsAction rejects (isPm == true && hour > 12) as badInput
        // and computes hour24 = (isPm && hour < 12) ? (hour + 12) : hour.
        // 0 -> (0, false)=0; 1..11 -> (1..11, false)=1..11; 12 -> (12, true)=12; 13..23 -> (1..11, true)=13..23.
        int extraHour = hour > 12 ? hour - 12 : hour;
        boolean isPm = hour >= 12;
        return "/system/bin/am start --user 0 -a android.intent.action.DISMISS_ALARM"
                + " --es android.intent.extra.alarm.SEARCH_MODE android.time"
                + " --ei android.intent.extra.alarm.HOUR " + extraHour
                + " --ei android.intent.extra.alarm.MINUTES " + minute
                + " --ez android.intent.extra.alarm.IS_PM " + isPm
                + " --ez android.intent.extra.alarm.SKIP_UI true -p " + pkg;
    }

    @Override
    public boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue alarm)
            throws Exception {
        String pkg = installedPackage(session.context());
        if (!available() || pkg == null || !PACKAGES.contains(pkg)) {
            throw new NotSent();
        }
        String command = buildWatchAlarmActionCommand(kind, pkg, alarm);
        Process process =
                new ProcessBuilder(RootShellCommand.arguments(command))
                        .redirectErrorStream(true)
                        .start();
        Thread drain = new Thread(() -> {
            try (var output = process.getInputStream()) {
                output.transferTo(java.io.OutputStream.nullOutputStream());
            } catch (IOException ignored) {
            }
        }, "clock-alarm-action-drain");
        drain.setDaemon(true);
        drain.start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(15, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("Clock alarm action not started");
            }
            return true;
        } finally {
            process.destroyForcibly();
            try {
                drain.join(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private interface Receipt<T> {
        T decode(byte[] bytes, UUID request, UUID epoch) throws Exception;
    }

    private <T> T local(UUID epoch, String command, String topic, long timeout, Receipt<T> decode)
            throws Exception {
        if (!available()) throw new NotSent();
        UUID id = UUID.randomUUID();
        String pair = session.pairing();
        requireCurrent(pair, epoch);
        var queue = new ArrayBlockingQueue<byte[]>(8);
        BridgeIpcDispatcher.OnApplicationMessageListener listener =
                event -> {
                    if (!topic.equals(event.topic) || event.protobufType != 0 || event.response)
                        return;
                    byte[] payload = event.payload();
                    if (!queue.offer(payload)) Arrays.fill(payload, (byte) 0);
                };
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.addApplicationListener(listener);
        try {
            if (!OperationalWatchService.sendCommand(command, id, epoch)) throw new NotSent();
            long deadline = SystemClock.elapsedRealtime() + timeout;
            while (SystemClock.elapsedRealtime() < deadline) {
                requireCurrent(pair, epoch);
                byte[] payload = queue.poll(500, TimeUnit.MILLISECONDS);
                if (payload == null) continue;
                try {
                    requireCurrent(pair, epoch);
                    return decode.decode(payload, id, epoch);
                } catch (IllegalArgumentException foreign) {
                    // Local application events are shared by the alarm, timer and city workers.
                } finally {
                    Arrays.fill(payload, (byte) 0);
                }
            }
            throw new ReceiptTimeout();
        } finally {
            dispatcher.removeApplicationListener(listener);
            byte[] pending;
            while ((pending = queue.poll()) != null) Arrays.fill(pending, (byte) 0);
        }
    }

    private void requireCurrent(String pair, UUID epoch) throws IOException {
        if (session.stopping()
                || !session.connected()
                || pair == null
                || epoch == null
                || !Objects.equals(pair, session.pairing())
                || !epoch.equals(session.epoch())) {
            throw new IOException("Clock connection changed");
        }
    }

    private static final class ReceiptTimeout extends IOException {
        ReceiptTimeout() {
            super("Clock response unavailable");
        }
    }
}
