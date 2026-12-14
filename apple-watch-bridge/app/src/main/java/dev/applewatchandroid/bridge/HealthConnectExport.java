package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import java.util.UUID;

/**
 * API-33-safe Health Connect facade. All {@code android.health.connect.*} references live strictly
 * in {@link HealthConnectExportApi34}, which is only class-loaded when {@code SDK_INT >= 34}.
 */
final class HealthConnectExport {
    static final String PREFIX = "android.permission.health.WRITE_";
    static final String ROUTE = PREFIX + "EXERCISE_ROUTE";
    static final String WRITE_BLOOD_PRESSURE = PREFIX + "BLOOD_PRESSURE";
    static final String WRITE_MENSTRUATION = PREFIX + "MENSTRUATION";
    static final String WRITE_MINDFULNESS = PREFIX + "MINDFULNESS";
    static final String[] PERMISSIONS = {
            PREFIX + "HEART_RATE",
            PREFIX + "RESTING_HEART_RATE",
            PREFIX + "STEPS",
            PREFIX + "DISTANCE",
            PREFIX + "ACTIVE_CALORIES_BURNED",
            PREFIX + "OXYGEN_SATURATION",
            PREFIX + "RESPIRATORY_RATE",
            PREFIX + "VO2_MAX",
            PREFIX + "FLOORS_CLIMBED",
            PREFIX + "BODY_TEMPERATURE",
            PREFIX + "BASAL_BODY_TEMPERATURE",
            PREFIX + "WEIGHT",
            PREFIX + "HEIGHT",
            PREFIX + "BODY_FAT",
            PREFIX + "LEAN_BODY_MASS",
            PREFIX + "HYDRATION",
            PREFIX + "WHEELCHAIR_PUSHES",
            PREFIX + "POWER",
            PREFIX + "SPEED",
            PREFIX + "BLOOD_GLUCOSE",
            WRITE_BLOOD_PRESSURE,
            WRITE_MENSTRUATION,
            PREFIX + "SLEEP",
            PREFIX + "EXERCISE",
            ROUTE
    };
    private static final String[] PERMISSIONS_API_36;
    static {
        PERMISSIONS_API_36 = new String[PERMISSIONS.length + 1];
        System.arraycopy(PERMISSIONS, 0, PERMISSIONS_API_36, 0, PERMISSIONS.length);
        PERMISSIONS_API_36[PERMISSIONS.length] = WRITE_MINDFULNESS;
    }

    static String[] permissionsForCurrentSdk() {
        return permissionsForSdk(Build.VERSION.SDK_INT);
    }

    static String[] permissionsForSdk(int sdkInt) {
        if (sdkInt < 34) return new String[0];
        return sdkInt >= 36 ? PERMISSIONS_API_36.clone() : PERMISSIONS.clone();
    }

    record Scope(UUID pair, UUID local, UUID peer, NativeHealthSyncCodec.Identity identity, String build) {
        @Override public String toString() { return "Health export scope (identities withheld)"; }

        String encode() {
            return pair + "/" + local + "/" + peer + "/" + identity.version() + "/"
                    + identity.persistent() + "/" + identity.health() + "/" + build;
        }

        static Scope decode(String text) {
            String[] fields = text.split("/", -1);
            if (fields.length != 7 || !NativeHealthTypeCatalog.isSupportedBuild(fields[6]))
                throw new IllegalArgumentException("Invalid Health export scope");
            return new Scope(UUID.fromString(fields[0]), UUID.fromString(fields[1]), UUID.fromString(fields[2]),
                    new NativeHealthSyncCodec.Identity(Integer.parseInt(fields[3]), UUID.fromString(fields[4]),
                            UUID.fromString(fields[5])), fields[6]);
        }
    }

    private HealthConnectExport() { }

    static boolean available(Context context) {
        return Build.VERSION.SDK_INT >= 34 && HealthConnectExportApi34.available(context);
    }

    static boolean setEnabled(Context context, boolean enabled) {
        return Build.VERSION.SDK_INT >= 34 && HealthConnectExportApi34.setEnabled(context, enabled);
    }

    static void permissionsChanged(Context context) {
        if (Build.VERSION.SDK_INT >= 34) HealthConnectExportApi34.permissionsChanged(context);
    }

    static boolean canExport(Context context) {
        return Build.VERSION.SDK_INT >= 34 && HealthConnectExportApi34.canExport(context);
    }

    static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static void appendState(Context context, Bundle state) {
        if (Build.VERSION.SDK_INT >= 34) HealthConnectExportApi34.appendState(context, state);
    }

    static void recordsChanged(Context context, Scope scope) {
        if (Build.VERSION.SDK_INT >= 34) HealthConnectExportApi34.recordsChanged(context, scope);
    }

    static void reconnect(Context context, Scope scope) {
        if (Build.VERSION.SDK_INT >= 34) HealthConnectExportApi34.reconnect(context, scope);
    }

    static void syncCompleted(Context context) {
        if (Build.VERSION.SDK_INT >= 34) HealthConnectExportApi34.syncCompleted(context);
    }
}
