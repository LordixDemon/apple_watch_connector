package dev.applewatchandroid.bridge;

import android.app.Activity;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.WindowManager;

/**
 * Same-signature transparent credential-verification step behind Companion's Watch Unlock screen.
 * Only Android's own {@code DEVICE_CREDENTIAL} result can enable or reset Watch unlock.
 */
public final class WatchUnlockSettingsActivity extends Activity {
    private CancellationSignal cancellation;
    private boolean busy;
    private boolean destroyed;
    private boolean resultRecorded;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        // A recreated Activity must not re-prompt; fail closed.
        if (state != null) {
            finish();
            return;
        }
        handleAction(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Ignore duplicate launches under singleTop while a verification prompt is active.
        if (busy || destroyed) {
            return;
        }
        setIntent(intent);
        handleAction(intent);
    }

    private void handleAction(Intent intent) {
        String action = intent == null ? null : intent.getStringExtra("action");
        if (!"enable".equals(action) && !"reset".equals(action)) {
            finish();
            return;
        }
        resultRecorded = false;
        AndroidWatchUnlockAgent.clearPromptResult(this);
        if ("enable".equals(action)) {
            verifyEnable();
        } else {
            verifyReset();
        }
    }

    private void finishWithResult(String result) {
        if (destroyed || resultRecorded) {
            return;
        }
        resultRecorded = true;
        busy = false;
        AndroidWatchUnlockAgent.recordPromptResult(this, result);
        finish();
    }

    private void verifyEnable() {
        if (busy) return;
        if (!OperationalWatchService.nativeUnlockProbeReady()) {
            finishWithResult("connect");
            return;
        }
        var requestedEpoch = OperationalWatchService.readyEpoch();
        busy = true;
        cancellation = new CancellationSignal();
        try {
            new BiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.unlock_credential))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(cancellation, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (destroyed) return;
                            if (requestedEpoch == null || !requestedEpoch.equals(OperationalWatchService.readyEpoch())) {
                                finishWithResult("connect");
                                return;
                            }
                            if (result.getAuthenticationType() != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL
                                    || !AndroidWatchUnlockAgent.credentialVerified(WatchUnlockSettingsActivity.this)) {
                                finishWithResult("credential");
                                return;
                            }
                            if (!AndroidWatchUnlockAgent.status(WatchUnlockSettingsActivity.this)
                                    .getBoolean("watchUnlockEnrolled")) {
                                OperationalWatchService.enrollWatch(reply -> {
                                    if (destroyed) return;
                                    if (reply.getBoolean("nativePairingSaved")) {
                                        checkWatch();
                                    } else {
                                        finishWithResult("failed");
                                    }
                                });
                            } else {
                                checkWatch();
                            }
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence message) {
                            finishWithResult("credential");
                        }
                    });
        } catch (RuntimeException unavailable) {
            finishWithResult("credential");
        }
    }

    private void verifyReset() {
        if (busy) return;
        busy = true;
        cancellation = new CancellationSignal();
        try {
            new BiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.unlock_credential))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(cancellation, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (destroyed) return;
                            if (result.getAuthenticationType() != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL) {
                                finishWithResult("credential");
                                return;
                            }
                            OperationalWatchService.resetWatchUnlockEnrollment(WatchUnlockSettingsActivity.this);
                            finishWithResult("ok");
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence message) {
                            finishWithResult("credential");
                        }
                    });
        } catch (RuntimeException unavailable) {
            finishWithResult("credential");
        }
    }

    private void checkWatch() {
        OperationalWatchService.checkBluetoothUnlock(reply -> {
            if (destroyed) return;
            if (!reply.getBoolean("verified")) {
                finishWithResult("failed");
                return;
            }
            if (!AndroidWatchUnlockAgent.enabled(this, true)) {
                finishWithResult("failed");
                return;
            }
            finishWithResult("ok");
        });
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (cancellation != null) {
            cancellation.cancel();
        }
        OperationalWatchService.cancelBluetoothUnlockCheck();
        super.onDestroy();
    }
}
