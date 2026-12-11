package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.system.Os;

/** One native Clock operation in its own UID. No application onCreate or permanent observers. */
public final class ClockNativeEndpoint {
    public static void main(String[] args) {
        byte[] input = null;
        AndroidAlarmCodec.Reply result = new AndroidAlarmCodec.Reply(false, java.util.List.of());
        try {
            Class<?> runtime = Class.forName("dalvik.system.VMRuntime");
            Object vm = runtime.getDeclaredMethod("getRuntime").invoke(null);
            runtime.getDeclaredMethod("setHiddenApiExemptions", String[].class)
                    .invoke(vm, (Object) new String[] {"L"});
            Looper.prepareMainLooper();
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getDeclaredMethod("systemMain").invoke(null);
            Context system =
                    (Context) activityThread.getDeclaredMethod("getSystemContext").invoke(thread);
            var info = system.getPackageManager().getApplicationInfo("com.android.deskclock", 0);
            Os.setgid(info.uid);
            Os.setuid(info.uid);
            Context packageContext =
                    system.createPackageContext(
                            "com.android.deskclock",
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
            if (android.system.Os.getuid() != info.uid)
                throw new SecurityException("Clock UID required");
            input = System.in.readNBytes(4097);
            var request = AndroidAlarmCodec.decode(input);
            android.os.IBinder broker =
                    (android.os.IBinder)
                            Class.forName("android.os.ServiceManager")
                                    .getDeclaredMethod("getService", String.class)
                                    .invoke(null, args[0]);
            if (broker == null) throw new IllegalStateException("No provider broker");
            coordinator[0] = broker;
            routed[0] = new ClockResolver(owner, broker);
            Class<?> model = loader.loadClass("com.android.deskclock.data.DataModel"),
                    timeClass = loader.loadClass("com.android.deskclock.data.TimeModel"),
                    settingsClass = loader.loadClass("com.android.deskclock.data.SettingsModel");
            Object dataModel = model.getField("sDataModel").get(null),
                    time = timeClass.getConstructor(Context.class).newInstance(owner);
            var prefs =
                    owner.createDeviceProtectedStorageContext()
                            .getSharedPreferences("com.android.deskclock_preferences", 0);
            Object settings =
                    settingsClass
                            .getConstructor(
                                    Context.class,
                                    android.content.SharedPreferences.class,
                                    timeClass)
                            .newInstance(owner, prefs, time);
            // AlarmModel's constructor registers a permanent observer. This helper lives for one
            // operation.
            Class<?> alarmModelClass = loader.loadClass("com.android.deskclock.data.AlarmModel");
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Object unsafe = unsafeClass.getDeclaredMethod("getUnsafe").invoke(null);
            Object alarmModel =
                    unsafeClass
                            .getDeclaredMethod("allocateInstance", Class.class)
                            .invoke(unsafe, alarmModelClass);
            var settingsField = alarmModelClass.getField("mSettingsModel");
            settingsField.setAccessible(true);
            settingsField.set(alarmModel, settings);
            model.getField("mAlarmModel").set(dataModel, alarmModel);
            model.getField("mContext").set(dataModel, owner);
            model.getField("mTimeModel").set(dataModel, time);
            model.getField("mSettingsModel").set(dataModel, settings);
            result = ClockNativeAlarms.execute(owner, loader, prefs, request);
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
}
