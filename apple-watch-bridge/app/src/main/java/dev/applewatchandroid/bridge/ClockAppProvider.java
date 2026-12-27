package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Android Clock inventory and operations. A provider owns its app format and local IPC. */
interface ClockAppProvider {
    boolean available();

    boolean supportsAlarms();

    boolean ownsPackage(String packageName);

    List<AndroidTimerPreferences.Timer> readTimers(UUID epoch) throws Exception;

    void controlTimer(UUID epoch, AndroidTimerControlCodec.Request request) throws Exception;

    AndroidAlarmCodec.Reply alarms(UUID epoch, AndroidAlarmCodec.Request request) throws Exception;

    default boolean watchAlarmAction(WatchAlarmChangeHint.ActionKind kind, AlarmValue value)
            throws Exception {
        return false;
    }

    List<NativeWorldClockCodec.City> readCities(UUID epoch) throws Exception;

    final class NotSent extends IOException {
        NotSent() {
            super("Android Clock request not queued");
        }
    }
}
