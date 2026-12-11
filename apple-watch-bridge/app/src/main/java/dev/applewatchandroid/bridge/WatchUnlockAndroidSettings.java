package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/** Owner-confirmed setup of Android's biometric-failure Active Unlock trigger with clean rollback. */
final class WatchUnlockAndroidSettings {
    static final String FAIL = "active_unlock_on_biometric_fail";

    private WatchUnlockAndroidSettings() {
    }

    static boolean configure(Context context, boolean enabled) {
        var prefs = context.getSharedPreferences("watch-unlock", Context.MODE_PRIVATE);
        if (!enabled && !prefs.getBoolean("androidSettingsApplied", false)) return true;
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        var resolver = context.getContentResolver();
        try {
            if (enabled) {
                if (!prefs.getBoolean("androidSettingsApplied", false) && !prefs.edit()
                        .putString("biometricFailBefore", Settings.Secure.getString(resolver, FAIL))
                        .putBoolean("androidSettingsApplied", true)
                        .remove("trustAgentAdded")
                        .commit()) {
                    return false;
                }
                if (!Settings.Secure.putString(resolver, FAIL, "1")) {
                    configure(context, false);
                    return false;
                }
            } else {
                String before = prefs.getString("biometricFailBefore", null);
                String restored = before != null ? before : "0";
                if ("1".equals(Settings.Secure.getString(resolver, FAIL))
                        && !Settings.Secure.putString(resolver, FAIL, restored)) {
                    return false;
                }
                if (!prefs.edit()
                        .remove("biometricFailBefore")
                        .remove("trustAgentAdded")
                        .remove("androidSettingsApplied")
                        .commit()) {
                    return false;
                }
            }
            return true;
        } catch (SecurityException unavailable) {
            return false;
        }
    }
}
