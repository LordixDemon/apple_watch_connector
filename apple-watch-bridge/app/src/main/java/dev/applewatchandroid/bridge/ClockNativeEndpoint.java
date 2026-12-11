package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.system.Os;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/** One native Clock operation in its own UID. No Unsafe, no permanent observers. */
public final class ClockNativeEndpoint {
    public static void main(String[] args) {
        byte[] input = null;
        AndroidAlarmCodec.Reply result = new AndroidAlarmCodec.Reply(false, java.util.List.of());
        try {
            if (args == null || args.length < 2) {
                throw new IllegalArgumentException("Missing broker service and session token");
            }
            final String serviceName = args[0];
            final String sessionToken = args[1];
            final String clockPackage =
                    args.length >= 3 && ClockProviderBroker.ALLOWED_PACKAGES.contains(args[2])
                            ? args[2]
                            : "com.android.deskclock";

            Class<?> runtime = Class.forName("dalvik.system.VMRuntime");
            Object vm = runtime.getDeclaredMethod("getRuntime").invoke(null);
            runtime.getDeclaredMethod("setHiddenApiExemptions", String[].class)
                    .invoke(vm, (Object) new String[] {"L"});
            Looper.prepareMainLooper();
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getDeclaredMethod("systemMain").invoke(null);
            Context system =
                    (Context) activityThread.getDeclaredMethod("getSystemContext").invoke(thread);
            var info = system.getPackageManager().getApplicationInfo(clockPackage, 0);
            Os.setgid(info.uid);
            Os.setuid(info.uid);
            if (Os.getuid() != info.uid || Os.getgid() != info.uid) {
                throw new SecurityException("Clock UID/GID drop required");
            }
            Context packageContext =
                    system.createPackageContext(
                            clockPackage,
                            Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Class<?> contextImpl = Class.forName("android.app.ContextImpl");
            var packageInfo = contextImpl.getDeclaredField("mPackageInfo");
            packageInfo.setAccessible(true);
            Object loaded = packageInfo.get(packageContext);
            var createContext =
                    contextImpl.getDeclaredMethod(
                            "createAppContext",
                            activityThread,
                            Class.forName("android.app.LoadedApk"));
            createContext.setAccessible(true);
            Context clock = (Context) createContext.invoke(null, thread, loaded);
            final android.content.ContentResolver[] routed = {null};
            final android.os.IBinder[] coordinator = {null};
            Context owner =
                    new ContextWrapper(clock) {
                        @Override
                        public Context getApplicationContext() {
                            return this;
                        }

                        @Override
                        public android.content.ContentResolver getContentResolver() {
                            return routed[0] == null ? super.getContentResolver() : routed[0];
                        }

                        @Override
                        public android.content.ComponentName startService(
                                android.content.Intent intent) {
                            android.os.Parcel request = android.os.Parcel.obtain(),
                                    reply = android.os.Parcel.obtain();
                            try {
                                request.writeString(sessionToken);
                                intent.writeToParcel(request, 0);
                                if (!coordinator[0].transact(3, request, reply, 0))
                                    throw new IllegalStateException("Clock service rejected");
                                reply.readException();
                                return android.content.ComponentName.unflattenFromString(
                                        reply.readString());
                            } catch (android.os.RemoteException error) {
                                throw new IllegalStateException(error);
                            } finally {
                                request.recycle();
                                reply.recycle();
                            }
                        }

                        @Override
                        public void sendBroadcast(android.content.Intent intent) {
                            android.os.Parcel request = android.os.Parcel.obtain(),
                                    reply = android.os.Parcel.obtain();
                            try {
                                request.writeString(sessionToken);
                                intent.writeToParcel(request, 0);
                                if (!coordinator[0].transact(2, request, reply, 0))
                                    throw new IllegalStateException("Clock broadcast rejected");
                                reply.readException();
                            } catch (android.os.RemoteException error) {
                                throw new IllegalStateException(error);
                            } finally {
                                request.recycle();
                                reply.recycle();
                            }
                        }
                    };
            ClassLoader loader = clock.getClassLoader();
            input = System.in.readNBytes(4097);
            var request = AndroidAlarmCodec.decode(input);
            android.os.IBinder broker =
                    (android.os.IBinder)
                            Class.forName("android.os.ServiceManager")
                                    .getDeclaredMethod("getService", String.class)
                                    .invoke(null, serviceName);
            if (broker == null) throw new IllegalStateException("No provider broker");
            coordinator[0] = broker;
            routed[0] = new ClockResolver(owner, broker, sessionToken);
            var prefs =
                    owner.createDeviceProtectedStorageContext()
                            .getSharedPreferences(clockPackage + "_preferences", 0);
            skipContentObservers();
            initializeDataModel(loader, owner, prefs);
            result = ClockNativeAlarms.execute(owner, loader, prefs, clockPackage, request);
        } catch (Throwable unavailable) {
            // Native exceptions can contain alarm labels and URIs; return only a failed operation.
        } finally {
            if (input != null) java.util.Arrays.fill(input, (byte) 0);
        }
        byte[] bytes = AndroidAlarmCodec.result(result);
        try {
            System.out.println(
                    AndroidAlarmCodec.OUTPUT + java.util.Base64.getEncoder().encodeToString(bytes));
            System.out.flush();
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
        System.exit(result.success() ? 0 : 1);
    }

    /**
     * DeskClock's AlarmModel constructor registers content observers. system_server rejects that
     * from this helper ("Failed to find PID") because it is not an ActivityManager-tracked app
     * process. The helper performs one operation and exits, so observers are never needed:
     * route ContentResolver's IContentService through a proxy that skips observer registration
     * and forwards every other call unchanged.
     */
    private static void skipContentObservers() throws Exception {
        Class<?> service = Class.forName("android.content.IContentService");
        java.lang.reflect.Method current =
                android.content.ContentResolver.class.getDeclaredMethod("getContentService");
        current.setAccessible(true);
        Object real = current.invoke(null);
        if (real == null) return;
        Object proxy =
                java.lang.reflect.Proxy.newProxyInstance(
                        service.getClassLoader(),
                        new Class<?>[] {service},
                        (self, method, args) -> {
                            String name = method.getName();
                            if (name.equals("registerContentObserver")
                                    || name.equals("unregisterContentObserver")) return null;
                            try {
                                return method.invoke(real, args);
                            } catch (java.lang.reflect.InvocationTargetException failed) {
                                Throwable cause = failed.getCause();
                                throw cause != null ? cause : failed;
                            }
                        });
        Field cached = android.content.ContentResolver.class.getDeclaredField("sContentService");
        cached.setAccessible(true);
        cached.set(null, proxy);
    }

    private static void initializeDataModel(
            ClassLoader loader, Context owner, android.content.SharedPreferences prefs)
            throws Exception {
        Class<?> model = loader.loadClass("com.android.deskclock.data.DataModel");
        Class<?> timeClass = loader.loadClass("com.android.deskclock.data.TimeModel");
        Class<?> settingsClass = loader.loadClass("com.android.deskclock.data.SettingsModel");
        Object dataModel = findField(model, "sDataModel").get(null);
        Constructor<?> timeCtor = timeClass.getDeclaredConstructor(Context.class);
        timeCtor.setAccessible(true);
        Object time = timeCtor.newInstance(owner);
        Constructor<?> settingsCtor =
                settingsClass.getDeclaredConstructor(
                        Context.class, android.content.SharedPreferences.class, timeClass);
        settingsCtor.setAccessible(true);
        Object settings = settingsCtor.newInstance(owner, prefs, time);

        // Construct AlarmModel using standard reflection (never sun.misc.Unsafe).
        Class<?> alarmModelClass = loader.loadClass("com.android.deskclock.data.AlarmModel");
        Object alarmModel = constructAlarmModel(alarmModelClass, owner, settingsClass, settings);
        Field settingsField = findOptionalField(alarmModelClass, "mSettingsModel");
        if (settingsField != null) settingsField.set(alarmModel, settings);

        findField(model, "mAlarmModel").set(dataModel, alarmModel);
        findField(model, "mContext").set(dataModel, owner);
        findField(model, "mTimeModel").set(dataModel, time);
        findField(model, "mSettingsModel").set(dataModel, settings);
    }

    private static Object constructAlarmModel(
            Class<?> alarmModelClass, Context owner, Class<?> settingsClass, Object settings)
            throws Exception {
        try {
            Constructor<?> c = alarmModelClass.getDeclaredConstructor(settingsClass);
            c.setAccessible(true);
            return c.newInstance(settings);
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Constructor<?> c = alarmModelClass.getDeclaredConstructor(Context.class, settingsClass);
            c.setAccessible(true);
            return c.newInstance(owner, settings);
        } catch (NoSuchMethodException ignored) {
        }
        Constructor<?> c = alarmModelClass.getDeclaredConstructor();
        c.setAccessible(true);
        return c.newInstance();
    }

    static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Field field = findOptionalField(type, name);
        if (field == null) throw new NoSuchFieldException(type.getName() + "." + name);
        return field;
    }

    static Field findOptionalField(Class<?> type, String name) {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }
}
