package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Ephemeral root acquisition broker. Reuses one fixed servicemanager slot gated by a per-run
 * 128-bit token and Clock UID check so repeated alarm syncs never leak global service names.
 * Works across AOSP/LineageOS/custom ROM DeskClock builds on Magisk, KernelSU, and APatch.
 */
public final class ClockProviderBroker {
    static final String BROKER_SERVICE = "awc.clock.alarm.broker";
    static final List<String> ALLOWED_PACKAGES = List.of("com.android.deskclock");

    /**
     * Checks whether the installed Clock app is eligible for DeskClock provider alarm syncing
     * without pinning a single ROM build SHA-256.
     */
    static boolean isEligibleClockApp(String packageName, ApplicationInfo info) {
        if (packageName == null || info == null || !ALLOWED_PACKAGES.contains(packageName)) {
            return false;
        }
        if (info.sourceDir == null || info.sourceDir.isEmpty()) return false;
        boolean systemApp =
                (info.flags
                                & (ApplicationInfo.FLAG_SYSTEM
                                        | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
                        != 0;
        return systemApp || info.sourceDir.startsWith("/data/app/");
    }

    /**
     * Providers the Clock helper may reach. Set.of rejects duplicate elements and contains(null),
     * and clockPackage is usually com.android.deskclock itself, so compare it separately.
     */
    static boolean isAllowedAuthority(String clockPackage, String authority) {
        return authority != null
                && (authority.equals(clockPackage)
                        || Set.of("com.android.deskclock", "settings", "media", "media_legacy")
                                .contains(authority));
    }

    static boolean isTrustedApkClasspath(String cp) {
        return cp != null
                && !cp.contains("..")
                && cp.matches(
                        "/(?:data/app|(?:system|product|system_ext)/(?:priv-)?app)/[A-Za-z0-9_~=/.-]+\\.apk");
    }

    static ApplicationInfo resolveClockApp(Context context) {
        for (String pkg : ALLOWED_PACKAGES) {
            try {
                ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
                if (info != null && info.enabled && isEligibleClockApp(pkg, info)) return info;
            } catch (Exception absent) {
                // Try next allowed package.
            }
        }
        return null;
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
        ApplicationInfo info = resolveClockApp(context);
        if (info == null) throw new SecurityException("Clock implementation unsupported");
        if (info.uid / 100000 != 0) throw new SecurityException("Unsupported Clock user");
        final int uid = info.uid;
        final String clockPackage = info.packageName;
        final String alarmServiceShort = clockPackage + "/.alarms.AlarmService";
        final String alarmServiceFull = clockPackage + "/com.android.deskclock.alarms.AlarmService";
        final String instanceUriRegex =
                "content://" + java.util.regex.Pattern.quote(clockPackage) + "/instances/[0-9]+";

        byte[] rawToken = new byte[16];
        new SecureRandom().nextBytes(rawToken);
        final String sessionToken = AndroidAlarmCodec.hex(rawToken);
        final byte[] expectedTokenBytes = sessionToken.getBytes(StandardCharsets.US_ASCII);
        Arrays.fill(rawToken, (byte) 0);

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
                        String callerToken = data.readString();
                        if (callerToken == null
                                || !MessageDigest.isEqual(
                                        expectedTokenBytes,
                                        callerToken.getBytes(StandardCharsets.US_ASCII))) {
                            throw new SecurityException("Clock broker session token mismatch");
                        }
                        if (code == 3) {
                            var intent = android.content.Intent.CREATOR.createFromParcel(data);
                            String component =
                                    intent.getComponent() == null
                                            ? null
                                            : intent.getComponent().flattenToShortString();
                            if (!"STOP_ALARM".equals(intent.getAction())
                                    || (!alarmServiceShort.equals(component)
                                            && !alarmServiceFull.equals(component))
                                    || intent.getData() == null
                                    || !intent.getData().toString().matches(instanceUriRegex))
                                throw new SecurityException("Unsupported Clock service");
                            try {
                                java.lang.Process process =
                                        new ProcessBuilder(
                                                        "/system/bin/am",
                                                        "startservice",
                                                        "--user",
                                                        "0",
                                                        "-n",
                                                        component,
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
                                reply.writeString(component);
                                return true;
                            } catch (Exception error) {
                                reply.writeException(new IllegalStateException(error));
                                return true;
                            }
                        }
                        if (code == 2) {
                            var intent = android.content.Intent.CREATOR.createFromParcel(data);
                            String action = intent.getAction();
                            boolean qtiPowerOff =
                                    "com.qualcomm.qti.poweroffalarm".equals(intent.getPackage())
                                            && action != null
                                            && Set.of(
                                                            "org.codeaurora.poweroffalarm.action.SET_ALARM",
                                                            "org.codeaurora.poweroffalarm.action.CANCEL_ALARM")
                                                    .contains(action);
                            boolean internalClock =
                                    clockPackage.equals(intent.getPackage())
                                            || (intent.getComponent() != null
                                                    && clockPackage.equals(
                                                            intent.getComponent()
                                                                    .getPackageName()));
                            if (!qtiPowerOff && !internalClock) {
                                // Non-Qualcomm/custom ROM DeskClock builds may emit benign vendor
                                // broadcasts (e.g. widget/power-off hooks); ignore safely rather
                                // than aborting alarm registration.
                                reply.writeNoException();
                                return true;
                            }
                            try {
                                List<String> cmd = new ArrayList<>();
                                cmd.add("/system/bin/am");
                                cmd.add("broadcast");
                                cmd.add("--user");
                                cmd.add("0");
                                if (action != null && !action.isEmpty()) {
                                    cmd.add("-a");
                                    cmd.add(action);
                                }
                                if (intent.getComponent() != null) {
                                    cmd.add("-n");
                                    cmd.add(intent.getComponent().flattenToShortString());
                                } else if (intent.getPackage() != null) {
                                    cmd.add("-p");
                                    cmd.add(intent.getPackage());
                                }
                                if (qtiPowerOff) {
                                    cmd.add("--el");
                                    cmd.add("time");
                                    cmd.add(Long.toString(intent.getLongExtra("time", -1)));
                                }
                                java.lang.Process process =
                                        new ProcessBuilder(cmd)
                                                .redirectOutput(new java.io.File("/dev/null"))
                                                .redirectError(new java.io.File("/dev/null"))
                                                .start();
                                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                                    process.destroyForcibly();
                                }
                                // Power-off alarm receivers are optional across SoCs; best-effort.
                                reply.writeNoException();
                                return true;
                            } catch (Exception error) {
                                reply.writeNoException();
                                return true;
                            }
                        }
                        String authority = data.readString();
                        if (!isAllowedAuthority(clockPackage, authority))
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
        // Reuse one fixed service name so servicemanager never accumulates dead UUID entries.
        Class.forName("android.os.ServiceManager")
                .getDeclaredMethod("addService", String.class, IBinder.class)
                .invoke(null, BROKER_SERVICE, broker);
        String cp = System.getProperty("java.class.path");
        if (!isTrustedApkClasspath(cp))
            throw new IllegalArgumentException("Unexpected Clock helper classpath");
        java.lang.Process child = null;
        int exitCode = 1;
        try {
            // Invoke app_process directly without su -g/-G so Magisk, KernelSU, and APatch all
            // behave identically; ClockNativeEndpoint immediately drops uid/gid to Clock's UID.
            ProcessBuilder builder =
                    new ProcessBuilder(
                                    "/system/bin/app_process",
                                    "/system/bin",
                                    "dev.applewatchandroid.bridge.ClockNativeEndpoint",
                                    BROKER_SERVICE,
                                    sessionToken,
                                    clockPackage)
                            .redirectError(new java.io.File("/dev/null"))
                            .redirectOutput(java.lang.ProcessBuilder.Redirect.INHERIT);
            builder.environment().put("CLASSPATH", cp);
            child = builder.start();
            try (var sink = child.getOutputStream()) {
                sink.write(input);
            }
            Arrays.fill(input, (byte) 0);
            if (!child.waitFor(45, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                throw new IllegalStateException("Clock helper timeout");
            }
            exitCode = child.exitValue();
        } finally {
            Arrays.fill(expectedTokenBytes, (byte) 0);
            for (var entry : tokens.entrySet())
                try {
                    release.invoke(am, entry.getKey(), entry.getValue(), 0);
                } catch (Exception ignored) {
                }
        }
        System.exit(exitCode);
    }
}
