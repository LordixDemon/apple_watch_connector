package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;

/** API 35+ BiometricManager credential history query isolated from API 33/34 bytecode verification. */
@TargetApi(35)
final class WatchUnlockPhonePolicyApi35 {
    private WatchUnlockPhonePolicyApi35() {
    }

    static long lastDeviceCredentialAuthTime(Context context) {
        BiometricManager manager = context.getSystemService(BiometricManager.class);
        if (manager == null) return -1L;
        return manager.getLastAuthenticationTime(BiometricManager.Authenticators.DEVICE_CREDENTIAL);
    }
}
