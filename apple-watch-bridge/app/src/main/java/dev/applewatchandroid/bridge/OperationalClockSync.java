package dev.applewatchandroid.bridge;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;

/** Owns Clock event intake and attaches the feature workers to the active session. */
final class OperationalClockSync implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final ClockAppProvider clock;
    private final AndroidAlarmSync alarms;
    private final AndroidTimerSync timers;
    private final AndroidWorldClockSync cities;
    private boolean interactive;
    private boolean hintPending;
    private boolean closed;
    private long lastHint = -SyncCadence.CLOCK_EVENT_MIN_INTERVAL_MS;
    private long lastUnlock = -SyncCadence.UNLOCK_MIN_INTERVAL_MS;

    private final Runnable clockChanged = this::deliverHint;
    private final BroadcastReceiver deviceState =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (closed || intent.getAction() == null) return;
                    switch (intent.getAction()) {
                        case Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> {
                            interactive = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
                            if (session.connected()) cities.refresh();
                        }
                        case Intent.ACTION_USER_PRESENT -> {
                            interactive = true;
                            long now = SystemClock.elapsedRealtime();
                            if (session.connected() && SyncCadence.unlockHintDue(now, lastUnlock)) {
                                lastUnlock = now;
                                scheduleHint();
                            }
                        }
                        case AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> scheduleHint();
                        default -> {}
                    }
                }
            };

    OperationalClockSync(OperationalSessionAccess session) {
        this(session, new AospClockAppProvider(session), null);
    }

    OperationalClockSync(
            OperationalSessionAccess session,
            ClockAppProvider clock,
            AndroidAlarmSync alarmsOverride) {
        this.session = session;
        this.clock = clock;
        alarms = alarmsOverride != null ? alarmsOverride : new AndroidAlarmSync(session, clock);
        timers = new AndroidTimerSync(session, clock);
        cities = new AndroidWorldClockSync(session, clock, () -> interactive);
        PowerManager power = session.context().getSystemService(PowerManager.class);
        interactive = power == null || power.isInteractive();
        var filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        // These protected broadcasts can originate from System UI as well as the system server.
        session.context().registerReceiver(deviceState, filter, Context.RECEIVER_EXPORTED);
    }

    void transportState(boolean ready, boolean hasRoot) {
        if (closed) return;
        if (clock instanceof AospClockAppProvider aosp) {
            aosp.rootAccess(ready && hasRoot);
        }
        if (ready) {
            alarms.refresh();
            timers.refresh();
            cities.refresh();
        } else {
            session.handler().removeCallbacks(clockChanged);
            hintPending = false;
            alarms.disconnected();
            timers.disconnected();
            cities.disconnected();
        }
    }

    void timerSourceChanged() {
        if (!closed && session.connected()) timers.sourceChanged();
    }

    void notificationChanged(String packageName) {
        if (session.connected() && clock.ownsPackage(packageName))
            session.handler().post(this::scheduleHint);
    }

    private void scheduleHint() {
        if (closed || !session.connected() || hintPending) return;
        hintPending = true;
        long wait = SyncCadence.clockHintDelay(SystemClock.elapsedRealtime(), lastHint);
        session.handler().postDelayed(clockChanged, wait);
    }

    private void deliverHint() {
        hintPending = false;
        if (closed || !session.connected() || !clock.available()) return;
        lastHint = SystemClock.elapsedRealtime();
        alarms.changed();
        timers.changed();
    }

    /**
     * Watch-originated alarm backup hint: deliberately omits {@code clock.available()} so rootless
     * Companion viewing stays live when alarms are edited on the Watch.
     */
    void deliverWatchAlarmHint() {
        if (closed || !session.connected()) return;
        alarms.changed();
    }

    void deliverWatchAlarmAction(WatchAlarmChangeHint.Action action) {
        if (closed || !session.connected() || action == null) return;
        alarms.deliverWatchAlarmAction(action);
    }

    void viewing(String mode) {
        if ("alarms".equals(mode)) alarms.viewing();
        else if ("timers".equals(mode)) timers.viewing();
    }

    void refresh(String mode) {
        switch (mode) {
            case "alarms" -> alarms.refresh();
            case "timers" -> timers.refresh();
            case "cities" -> cities.refresh();
            default -> throw new IllegalArgumentException("Unknown Clock feature");
        }
    }

    boolean timerAction(
            String pair,
            java.util.UUID epoch,
            String action,
            String target,
            double seconds,
            String label) {
        return timers.action(pair, epoch, action, target, seconds, label);
    }

    boolean alarmAction(
            String pair,
            java.util.UUID epoch,
            String action,
            String alarmId,
            int hour,
            int minute,
            int days,
            boolean enabled,
            String label) {
        return alarms.action(pair, epoch, action, alarmId, hour, minute, days, enabled, label);
    }

    static Bundle status(Context context) {
        var status = new Bundle();
        status.putBoolean("clockAppAvailable", AospClockAppProvider.isInstalled(context));
        status.putBundle("alarms", AndroidAlarmSync.status(context));
        status.putBundle("timers", AndroidTimerSync.status(context));
        status.putBundle("cities", AndroidWorldClockSync.status(context));
        return status;
    }

    static void setEnabled(Context context, String mode, boolean enabled) {
        switch (mode) {
            case "alarms" -> AndroidAlarmSync.enabled(context, enabled);
            case "timers" -> AndroidTimerSync.enabled(context, enabled);
            case "cities" -> AndroidWorldClockSync.enabled(context, enabled);
            default -> throw new IllegalArgumentException("Unknown Clock feature");
        }
    }

    @Override
    public void close() {
        transportState(false, false);
        closed = true;
        session.context().unregisterReceiver(deviceState);
        alarms.close();
        timers.close();
        cities.close();
    }
}
