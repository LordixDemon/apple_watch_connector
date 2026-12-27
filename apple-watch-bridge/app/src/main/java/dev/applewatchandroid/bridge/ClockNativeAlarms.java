package dev.applewatchandroid.bridge;

import android.content.*;
import android.database.*;
import android.net.Uri;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Dynamically adapts to the installed AOSP/LineageOS/custom ROM DeskClock alarm schema and
 * scheduling implementation (including PendingIntent cancellation), without hardcoding
 * ROM-specific columns such as {@code incvol}.
 */
final class ClockNativeAlarms {
    private static final String[] BASE_COLUMNS = {
        "_id",
        "hour",
        "minutes",
        "daysofweek",
        "enabled",
        "vibrate",
        "label",
        "ringtone",
        "delete_after_use"
    };

    static AndroidAlarmCodec.Reply execute(
            Context context,
            ClassLoader loader,
            SharedPreferences prefs,
            String authority,
            AndroidAlarmCodec.Request request)
            throws Exception {
        Uri alarmsUri = Uri.parse("content://" + authority + "/alarms");
        Uri instancesUri = Uri.parse("content://" + authority + "/instances");
        ContentResolver resolver = context.getContentResolver();
        Class<?> alarm = loader.loadClass("com.android.deskclock.provider.Alarm"),
                instance = loader.loadClass("com.android.deskclock.provider.AlarmInstance"),
                manager = loader.loadClass("com.android.deskclock.alarms.AlarmStateManager");
        var before = read(context, alarmsUri, instancesUri);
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
            String[] columns = resolveQueryColumns(alarm);
            String defaultRingtone =
                    prefs.getString(
                            "default_alarm_ringtone_uri",
                            "content://settings/system/alarm_alert");
            try (MatrixCursor row = new MatrixCursor(columns)) {
                row.addRow(buildCreateRow(columns, v, defaultRingtone));
                row.moveToFirst();
                Constructor<?> ctor = alarm.getDeclaredConstructor(Cursor.class);
                ctor.setAccessible(true);
                model = ctor.newInstance(row);
            }
            ContentValues values =
                    (ContentValues)
                            alarm.getMethod("createContentValues", alarm).invoke(null, model);
            Uri created = resolver.insert(alarmsUri, values);
            if (created == null) throw new IllegalStateException("Alarm insert failed");
            id = ContentUris.parseId(created);
            ClockNativeEndpoint.findField(alarm, "id").setLong(model, id);
        } else {
            model =
                    alarm.getMethod("getAlarm", ContentResolver.class, long.class)
                            .invoke(null, resolver, id);
        }
        if (model == null) throw new IllegalStateException("Alarm gone");
        Object original =
                alarm.getMethod("getAlarm", ContentResolver.class, long.class)
                        .invoke(null, resolver, id);
        try {
            manager.getMethod("deleteAllInstances", Context.class, long.class)
                    .invoke(null, context, id);
            if (request.action() == AndroidAlarmCodec.Action.DELETE) {
                if (resolver.delete(ContentUris.withAppendedId(alarmsUri, id), null, null) != 1)
                    throw new IllegalStateException("Alarm deletion unconfirmed");
            } else {
                AlarmValue v = request.value();
                ClockNativeEndpoint.findField(alarm, "hour").setInt(model, v.hour());
                ClockNativeEndpoint.findField(alarm, "minutes").setInt(model, v.minute());
                ClockNativeEndpoint.findField(alarm, "enabled").setBoolean(model, v.enabled());
                ClockNativeEndpoint.findField(alarm, "label").set(model, v.label());
                setDaysOfWeek(loader, alarm, model, v.days());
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
        return new AndroidAlarmCodec.Reply(true, read(context, alarmsUri, instancesUri));
    }

    static Object[] buildCreateRow(String[] columns, AlarmValue v, String defaultRingtone) {
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            String col = columns[i];
            if ("_id".equals(col)) row[i] = -1L;
            else if ("hour".equals(col)) row[i] = v.hour();
            else if ("minutes".equals(col)) row[i] = v.minute();
            else if ("daysofweek".equals(col)) row[i] = v.days();
            else if ("enabled".equals(col)) row[i] = 0;
            else if ("vibrate".equals(col)) row[i] = 1;
            else if ("label".equals(col)) row[i] = v.label();
            else if ("ringtone".equals(col)) row[i] = defaultRingtone;
            else if ("delete_after_use".equals(col)) row[i] = 0;
            else row[i] = 0;
        }
        return row;
    }

    private static String[] resolveQueryColumns(Class<?> alarm) {
        try {
            Field f = ClockNativeEndpoint.findOptionalField(alarm, "QUERY_COLUMNS");
            if (f != null) {
                Object value = f.get(null);
                if (value instanceof String[] cols && cols.length >= BASE_COLUMNS.length) return cols;
            }
        } catch (IllegalAccessException ignored) {
        }
        return BASE_COLUMNS;
    }

    private static void setDaysOfWeek(
            ClassLoader loader, Class<?> alarm, Object model, int dayBits) throws Exception {
        Field daysField = ClockNativeEndpoint.findField(alarm, "daysOfWeek");
        Class<?> fieldType = daysField.getType();
        Object value;
        try {
            Method fromBits = fieldType.getDeclaredMethod("fromBits", int.class);
            fromBits.setAccessible(true);
            value = fromBits.invoke(null, dayBits);
        } catch (NoSuchMethodException noFactory) {
            Constructor<?> ctor = fieldType.getDeclaredConstructor(int.class);
            ctor.setAccessible(true);
            value = ctor.newInstance(dayBits);
        }
        daysField.set(model, value);
    }

    private static void register(
            Context context, Class<?> alarm, Class<?> instance, Class<?> manager, Object model)
            throws Exception {
        if (!ClockNativeEndpoint.findField(alarm, "enabled").getBoolean(model)) return;
        Object next =
                alarm.getMethod("createInstanceAfter", Calendar.class)
                        .invoke(model, Calendar.getInstance());
        instance.getMethod("addInstance", ContentResolver.class, instance)
                .invoke(null, context.getContentResolver(), next);
        manager.getMethod("registerInstance", Context.class, instance, boolean.class)
                .invoke(null, context, next, true);
    }

    private static List<AndroidAlarmCodec.Alarm> read(
            Context context, Uri alarmsUri, Uri instancesUri) throws Exception {
        var result = new ArrayList<AndroidAlarmCodec.Alarm>();
        Set<Long> firing = new HashSet<>();
        Set<Long> ringing = new HashSet<>();
        // States 4 (snoozed), 5 (fired/ringing) and 6 (missed) still belong to an in-progress occurrence.
        try (Cursor c =
                context.getContentResolver()
                        .query(
                                instancesUri,
                                new String[] {"alarm_id", "alarm_state"},
                                null,
                                null,
                                null)) {
            if (c == null) throw new IllegalStateException("Instances unavailable");
            while (c.moveToNext()) {
                int state = c.getInt(1);
                long alarmId = c.getLong(0);
                if (state >= 4 && state <= 6) firing.add(alarmId);
                if (state == 5) ringing.add(alarmId);
            }
        }
        try (Cursor c = context.getContentResolver().query(alarmsUri, null, null, null, "_id ASC")) {
            if (c == null || c.getCount() > 100)
                throw new IllegalStateException("Alarm source unavailable");
            int idIdx = c.getColumnIndexOrThrow("_id");
            int hourIdx = c.getColumnIndexOrThrow("hour");
            int minIdx = c.getColumnIndexOrThrow("minutes");
            int daysIdx = c.getColumnIndexOrThrow("daysofweek");
            int enabledIdx = c.getColumnIndexOrThrow("enabled");
            int labelIdx = c.getColumnIndexOrThrow("label");
            int colCount = c.getColumnCount();
            while (c.moveToNext()) {
                var digest = MessageDigest.getInstance("SHA-256");
                for (int i = 0; i < colCount; i++) {
                    byte[] value = String.valueOf(c.getString(i)).getBytes(StandardCharsets.UTF_8);
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());
                    digest.update(value);
                }
                long id = c.getLong(idIdx);
                String label = c.getString(labelIdx);
                result.add(
                        new AndroidAlarmCodec.Alarm(
                                id,
                                new AlarmValue(
                                        c.getInt(hourIdx),
                                        c.getInt(minIdx),
                                        c.getInt(daysIdx),
                                        c.getInt(enabledIdx) != 0,
                                        label == null ? "" : label),
                                AndroidAlarmCodec.hex(digest.digest()),
                                firing.contains(id),
                                ringing.contains(id)));
            }
        }
        return List.copyOf(result);
    }
}
