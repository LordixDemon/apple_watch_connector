package dev.applewatchandroid.bridge;

import android.content.*;
import android.database.*;
import android.net.Uri;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Uses the installed, pinned Clock scheduling implementation, including PendingIntent cancellation.
 */
final class ClockNativeAlarms {
    private static final Uri ALARMS = Uri.parse("content://com.android.deskclock/alarms");
    private static final String[] COLUMNS = {
        "_id",
        "hour",
        "minutes",
        "daysofweek",
        "enabled",
        "vibrate",
        "label",
        "ringtone",
        "delete_after_use",
        "incvol"
    };

    static AndroidAlarmCodec.Reply execute(
            Context context,
            ClassLoader loader,
            SharedPreferences prefs,
            AndroidAlarmCodec.Request request)
            throws Exception {
        ContentResolver resolver = context.getContentResolver();
        Class<?> alarm = loader.loadClass("com.android.deskclock.provider.Alarm"),
                instance = loader.loadClass("com.android.deskclock.provider.AlarmInstance"),
                manager = loader.loadClass("com.android.deskclock.alarms.AlarmStateManager");
        var before = read(context, loader);
        AndroidAlarmCodec.Alarm previous =
                before.stream().filter(a -> a.id() == request.id()).findFirst().orElse(null);
        if (request.action() == AndroidAlarmCodec.Action.READ)
            return new AndroidAlarmCodec.Reply(true, before);
        if (request.action() != AndroidAlarmCodec.Action.CREATE
                && (previous == null
                        || previous.firing()
                        || !previous.revision().equals(request.expected())))
            throw new IllegalStateException("Alarm changed");
        Object model;
        long id = request.id();
        if (request.action() == AndroidAlarmCodec.Action.CREATE) {
            // Insert disabled first. A failed registration cannot leave an untracked active
            // template.
            var v = request.value();
            String[] columns = (String[]) alarm.getField("QUERY_COLUMNS").get(null);
            try (MatrixCursor row = new MatrixCursor(columns)) {
                row.addRow(
                        new Object[] {
                            -1L,
                            v.hour(),
                            v.minute(),
                            v.days(),
                            0,
                            1,
                            v.label(),
                            prefs.getString(
                                    "default_alarm_ringtone_uri",
                                    "content://settings/system/alarm_alert"),
                            0,
                            0
                        });
                row.moveToFirst();
                model = alarm.getConstructor(Cursor.class).newInstance(row);
            }
            ContentValues values =
                    (ContentValues)
                            alarm.getMethod("createContentValues", alarm).invoke(null, model);
            Uri created = resolver.insert(ALARMS, values);
            if (created == null) throw new IllegalStateException("Alarm insert failed");
            id = ContentUris.parseId(created);
            alarm.getField("id").setLong(model, id);
        } else
            model =
                    alarm.getMethod("getAlarm", ContentResolver.class, long.class)
                            .invoke(null, resolver, id);
        if (model == null) throw new IllegalStateException("Alarm gone");
        Object original =
                alarm.getMethod("getAlarm", ContentResolver.class, long.class)
                        .invoke(null, resolver, id);
        try {
            manager.getMethod("deleteAllInstances", Context.class, long.class)
                    .invoke(null, context, id);
            if (request.action() == AndroidAlarmCodec.Action.DELETE) {
                if (resolver.delete(ContentUris.withAppendedId(ALARMS, id), null, null) != 1)
                    throw new IllegalStateException("Alarm deletion unconfirmed");
            } else {
                AlarmValue v = request.value();
                alarm.getField("hour").setInt(model, v.hour());
                alarm.getField("minutes").setInt(model, v.minute());
                alarm.getField("enabled").setBoolean(model, v.enabled());
                alarm.getField("label").set(model, v.label());
                Class<?> weekdays = loader.loadClass("com.android.deskclock.data.Weekdays");
                alarm.getField("daysOfWeek")
                        .set(model, weekdays.getConstructor(int.class).newInstance(v.days()));
                alarm.getMethod("updateAlarm", ContentResolver.class, alarm)
                        .invoke(null, resolver, model);
                register(context, alarm, instance, manager, model);
            }
        } catch (Exception failed) {
            // Restore the previous template and schedule if native registration fails partway
            // through.
            if (original != null && request.action() != AndroidAlarmCodec.Action.DELETE) {
                try {
                    manager.getMethod("deleteAllInstances", Context.class, long.class)
                            .invoke(null, context, id);
                    alarm.getMethod("updateAlarm", ContentResolver.class, alarm)
                            .invoke(null, resolver, original);
                    register(context, alarm, instance, manager, original);
                } catch (Exception rollbackFailed) {
                    failed.addSuppressed(rollbackFailed);
                }
            }
            throw failed;
        }
        return new AndroidAlarmCodec.Reply(true, read(context, loader));
    }

    private static void register(
            Context context, Class<?> alarm, Class<?> instance, Class<?> manager, Object model)
            throws Exception {
        if (!alarm.getField("enabled").getBoolean(model)) return;
        Object next =
                alarm.getMethod("createInstanceAfter", Calendar.class)
                        .invoke(model, Calendar.getInstance());
        instance.getMethod("addInstance", ContentResolver.class, instance)
                .invoke(null, context.getContentResolver(), next);
        manager.getMethod("registerInstance", Context.class, instance, boolean.class)
                .invoke(null, context, next, true);
    }

    private static List<AndroidAlarmCodec.Alarm> read(Context context, ClassLoader loader)
            throws Exception {
        var result = new ArrayList<AndroidAlarmCodec.Alarm>();
        Set<Long> firing = new HashSet<>();
        // States 4 (snoozed), 5 (fired) and 6 (missed) still belong to an in-progress occurrence.
        try (Cursor c =
                context.getContentResolver()
                        .query(
                                Uri.parse("content://com.android.deskclock/instances"),
                                new String[] {"alarm_id", "alarm_state"},
                                null,
                                null,
                                null)) {
            if (c == null) throw new IllegalStateException("Instances unavailable");
            while (c.moveToNext())
                if (c.getInt(1) >= 4 && c.getInt(1) <= 6) firing.add(c.getLong(0));
        }
        try (Cursor c =
                context.getContentResolver().query(ALARMS, COLUMNS, null, null, "_id ASC")) {
            if (c == null || c.getCount() > 100)
                throw new IllegalStateException("Alarm source unavailable");
            while (c.moveToNext()) {
                var digest = MessageDigest.getInstance("SHA-256");
                for (int i = 0; i < COLUMNS.length; i++) {
                    byte[] value = String.valueOf(c.getString(i)).getBytes(StandardCharsets.UTF_8);
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());
                    digest.update(value);
                }
                result.add(
                        new AndroidAlarmCodec.Alarm(
                                c.getLong(0),
                                new AlarmValue(
                                        c.getInt(1),
                                        c.getInt(2),
                                        c.getInt(3),
                                        c.getInt(4) != 0,
                                        c.getString(6) == null ? "" : c.getString(6)),
                                AndroidAlarmCodec.hex(digest.digest()),
                                firing.contains(c.getLong(0))));
            }
        }
        return List.copyOf(result);
    }
}
