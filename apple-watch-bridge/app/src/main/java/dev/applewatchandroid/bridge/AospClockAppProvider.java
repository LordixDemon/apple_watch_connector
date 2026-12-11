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

/** AOSP DeskClock backed by the paired Bridge's existing Android root helper. */
final class AospClockAppProvider implements ClockAppProvider {
    static final String PACKAGE = "com.android.deskclock";
    private final OperationalSessionAccess session;
    private volatile AlarmSupport alarmSupport;
    private volatile boolean rootAccess;

    private record AlarmSupport(long updatedAt, String apk, boolean supported) {}

    AospClockAppProvider(OperationalSessionAccess session) {
        this.session = session;
    }

    private static PackageInfo installed(Context context) {
        try {
            var info =
                    context.getPackageManager()
                            .getPackageInfo(PACKAGE, PackageManager.PackageInfoFlags.of(0));
            return info.applicationInfo != null && info.applicationInfo.enabled ? info : null;
        } catch (PackageManager.NameNotFoundException absent) {
            return null;
        }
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
        return PACKAGE.equals(packageName);
    }

    /** Check on the worker. The root broker independently pins the APK before every operation. */
    @Override
    public boolean supportsAlarms() {
        var info = installed(session.context());
        if (info == null
                || !android.os.UserHandle.getUserHandleForUid(0)
                        .equals(android.os.Process.myUserHandle())) return false;
        String apk = info.applicationInfo.sourceDir;
        AlarmSupport cached = alarmSupport;
        if (cached != null
                && cached.updatedAt() == info.lastUpdateTime
                && cached.apk().equals(apk)) {
            return cached.supported();
        }
        try {
            boolean supported = ClockProviderBroker.verifiedApk(apk);
            alarmSupport = new AlarmSupport(info.lastUpdateTime, apk, supported);
            return supported;
        } catch (IOException unreadableByApp) {
            return true; // The root broker must still verify the APK before it can run.
        }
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
