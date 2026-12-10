package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.*;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Ephemeral root acquisition broker. The child queries providers as Clock's own UID. */
public final class ClockProviderBroker {
    static boolean verifiedApk(String apk) throws java.io.IOException {
        java.security.MessageDigest digest;
        try {
            digest = java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
        try (var stream = new java.io.FileInputStream(apk)) {
            byte[] block = new byte[65536];
            int count;
            while ((count = stream.read(block)) != -1) digest.update(block, 0, count);
        }
        return AndroidAlarmCodec.hex(digest.digest())
                .equals("068fd9ea975c8d97b78381e500b9dd5af32cb6a61d450efc9cbb3caaeea80008");
    }

    // Runs only in a root app_process VM with hidden APIs explicitly enabled.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    public static void main(String[] args) throws Exception {
        if (android.system.Os.getuid() != 0)
            throw new SecurityException("Root Clock broker required");
        byte[] input = System.in.readNBytes(4097);
        AndroidAlarmCodec.decode(input);
        Class<?> runtime = Class.forName("dalvik.system.VMRuntime");
        runtime.getDeclaredMethod("setHiddenApiExemptions", String[].class)
                .invoke(
                        runtime.getDeclaredMethod("getRuntime").invoke(null),
                        (Object) new String[] {"L"});
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getDeclaredMethod("systemMain").invoke(null);
        Context context = (Context) at.getDeclaredMethod("getSystemContext").invoke(thread);
        var info = context.getPackageManager().getApplicationInfo("com.android.deskclock", 0);
        if (info.uid / 100000 != 0) throw new SecurityException("Unsupported Clock user");
        if (!verifiedApk(info.sourceDir))
            throw new SecurityException("Clock implementation unsupported");
        int uid = info.uid;
        Object am =
                Class.forName("android.app.ActivityManager")
                        .getDeclaredMethod("getService")
                        .invoke(null);
        var acquire =
                Class.forName("android.app.IActivityManager")
                        .getDeclaredMethod(
                                "getContentProviderExternal",
                                String.class,
                                int.class,
                                IBinder.class,
                                String.class);
        var release =
                Class.forName("android.app.IActivityManager")
                        .getDeclaredMethod(
                                "removeContentProviderExternalAsUser",
                                String.class,
                                IBinder.class,
                                int.class);
        Map<String, IBinder> tokens = new HashMap<>();
        Map<String, IBinder> providers = new HashMap<>();
        Binder broker =
                new Binder() {
                    @Override
                    protected synchronized boolean onTransact(
                            int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                        if (code != 1 && code != 2 && code != 3)
                            return super.onTransact(code, data, reply, flags);
                        if (Binder.getCallingUid() != uid)
                            throw new SecurityException("Clock-only provider broker");
                        if (code == 3) {
                            var intent = android.content.Intent.CREATOR.createFromParcel(data);
                            if (!"STOP_ALARM".equals(intent.getAction())
                                    || intent.getComponent() == null
                                    || !"com.android.deskclock/.alarms.AlarmService"
                                            .equals(intent.getComponent().flattenToShortString())
                                    || intent.getData() == null
                                    || !intent.getData()
                                            .toString()
                                            .matches(
                                                    "content://com\\.android\\.deskclock/instances/[0-9]+"))
                                throw new SecurityException("Unsupported Clock service");
                            try {
                                java.lang.Process process =
                                        new ProcessBuilder(
                                                        "/system/bin/am",
                                                        "startservice",
                                                        "--user",
                                                        "0",
                                                        "-n",
                                                        intent.getComponent()
                                                                .flattenToShortString(),
                                                        "-a",
                                                        intent.getAction(),
                                                        "-d",
                                                        intent.getData().toString())
                                                .redirectOutput(new java.io.File("/dev/null"))
                                                .redirectError(new java.io.File("/dev/null"))
                                                .start();
                                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                                    process.destroyForcibly();
                                    throw new IllegalStateException("Clock service timeout");
                                }
                                if (process.exitValue() != 0)
                                    throw new IllegalStateException("Clock service failed");
                                reply.writeNoException();
                                reply.writeString(intent.getComponent().flattenToShortString());
                                return true;
                            } catch (Exception error) {
                                reply.writeException(new IllegalStateException(error));
                                return true;
                            }
                        }
                        if (code == 2) {
                            var intent = android.content.Intent.CREATOR.createFromParcel(data);
                            String action = intent.getAction();
                            if (!"com.qualcomm.qti.poweroffalarm".equals(intent.getPackage())
                                    || !Set.of(
                                                    "org.codeaurora.poweroffalarm.action.SET_ALARM",
                                                    "org.codeaurora.poweroffalarm.action.CANCEL_ALARM")
                                            .contains(action))
                                throw new SecurityException("Unsupported Clock broadcast");
                            try {
                                java.lang.Process process =
                                        new ProcessBuilder(
                                                        "/system/bin/am",
                                                        "broadcast",
                                                        "--user",
                                                        "0",
                                                        "-a",
                                                        action,
                                                        "-p",
                                                        intent.getPackage(),
                                                        "--el",
                                                        "time",
                                                        Long.toString(
                                                                intent.getLongExtra("time", -1)))
                                                .redirectOutput(new java.io.File("/dev/null"))
                                                .redirectError(new java.io.File("/dev/null"))
                                                .start();
                                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                                    process.destroyForcibly();
                                    throw new IllegalStateException("Clock broadcast timeout");
                                }
                                if (process.exitValue() != 0)
                                    throw new IllegalStateException("Clock broadcast failed");
                                reply.writeNoException();
                                return true;
                            } catch (Exception error) {
                                reply.writeException(new IllegalStateException(error));
                                return true;
                            }
                        }
                        String authority = data.readString();
                        if (!Set.of("com.android.deskclock", "settings", "media", "media_legacy")
                                .contains(authority))
                            throw new SecurityException("Unsupported provider");
                        try {
                            IBinder provider = providers.get(authority);
                            if (provider == null) {
                                IBinder token = new Binder();
                                Object holder =
                                        acquire.invoke(
                                                am,
                                                authority,
                                                0,
                                                token,
                                                "Apple Watch alarm synchronization");
                                Object remote = holder.getClass().getField("provider").get(holder);
                                provider = ((IInterface) remote).asBinder();
                                tokens.put(authority, token);
                                providers.put(authority, provider);
                            }
                            reply.writeNoException();
                            reply.writeStrongBinder(provider);
                            return true;
                        } catch (Exception error) {
                            reply.writeException(new IllegalStateException(error));
                            return true;
                        }
                    }
                };
        String name = "awc.clock.alarm." + UUID.randomUUID().toString().replace("-", "");
        Class.forName("android.os.ServiceManager")
                .getDeclaredMethod("addService", String.class, IBinder.class)
                .invoke(null, name, broker);
        String cp = System.getProperty("java.class.path");
        if (!cp.matches("/data/app/[A-Za-z0-9_~=/.-]+/base\\.apk"))
            throw new IllegalArgumentException("Unexpected Clock helper classpath");
        String command =
                "CLASSPATH="
                        + cp
                        + " app_process /system/bin"
                        + " dev.applewatchandroid.bridge.ClockNativeEndpoint "
                        + name;
        java.lang.Process child = null;
        int exitCode = 1;
        try {
            child =
                    new ProcessBuilder(
                                    "su",
                                    "-g",
                                    Integer.toString(uid),
                                    "-G",
                                    Integer.toString(uid),
                                    Integer.toString(uid),
                                    "-c",
                                    command)
                            .redirectError(new java.io.File("/dev/null"))
                            .redirectOutput(java.lang.ProcessBuilder.Redirect.INHERIT)
                            .start();
            try (var sink = child.getOutputStream()) {
                sink.write(input);
            }
            java.util.Arrays.fill(input, (byte) 0);
            if (!child.waitFor(45, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                throw new IllegalStateException("Clock helper timeout");
            }
            exitCode = child.exitValue();
        } finally {
            for (var entry : tokens.entrySet())
                try {
                    release.invoke(am, entry.getKey(), entry.getValue(), 0);
                } catch (Exception ignored) {
                }
        }
        System.exit(exitCode);
    }
}
