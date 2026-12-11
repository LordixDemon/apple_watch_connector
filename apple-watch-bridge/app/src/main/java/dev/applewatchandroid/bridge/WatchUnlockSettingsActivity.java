package dev.applewatchandroid.bridge;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Same-signature entry point. Only the platform credential result can begin enrollment. */
public final class WatchUnlockSettingsActivity extends Activity {
    private TextView status;
    private Button check;
    private Button reset;
    private Switch enabled;
    private CancellationSignal cancellation;
    private boolean busy, destroyed, rendering;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (20 * getResources().getDisplayMetrics().density);
        layout.setPadding(inset, inset, inset, inset);
        setTitle(R.string.unlock_title);
        var details = new TextView(this);
        details.setText(R.string.unlock_details);
        layout.addView(details);
        status = new TextView(this);
        layout.addView(status);
        enabled = new Switch(this);
        enabled.setText(R.string.unlock_title);
        layout.addView(enabled);
        enabled.setOnCheckedChangeListener((button, value) -> {
            if (rendering) return;
            if (value) { refresh(); verify(true); }
            else {
                AndroidWatchUnlockAgent.enabled(this, false);
                refresh();
            }
        });
        check = new Button(this);
        check.setText(R.string.unlock_check);
        layout.addView(check);
        check.setOnClickListener(v -> verify(false));
        reset = new Button(this);
        reset.setText(R.string.unlock_reset);
        layout.addView(reset);
        reset.setOnClickListener(v -> verifyReset());
        var scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
    }

    @Override public void onResume() {
        super.onResume();
        if (!busy) refresh();
    }

    private void refresh() {
        var state = AndroidWatchUnlockAgent.status(this);
        boolean apiSupported = state.getBoolean("watchUnlockSupported", true);
        rendering = true;
        enabled.setChecked(state.getBoolean("watchUnlockEnabled"));
        rendering = false;
        boolean privileged = apiSupported && state.getBoolean("androidUnlockPrivilege")
                && checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
        enabled.setEnabled(!busy && (privileged || enabled.isChecked()));
        check.setEnabled(!busy && apiSupported && state.getBoolean("watchUnlockEnrolled"));
        reset.setEnabled(!busy && apiSupported);
        int hint = !apiSupported ? R.string.unlock_unsupported_android
                : !privileged ? R.string.unlock_privilege
                : !OperationalWatchService.nativeUnlockProbeReady() ? R.string.unlock_connect
                : !state.getBoolean("watchUnlockEnrolled") ? R.string.unlock_enroll_hint
                : enabled.isChecked() && state.getBoolean("phoneCredentialRequired") ? R.string.unlock_credential
                : R.string.unlock_enrolled;
        status.setText(hint);
    }

    private void finishCheck(int message) {
        if (destroyed) return;
        busy = false;
        refresh();
        status.setText(message);
    }

    private void verify(boolean turnOn) {
        if (busy) return;
        if (!OperationalWatchService.nativeUnlockProbeReady()) { status.setText(R.string.unlock_connect); return; }
        var requestedEpoch = OperationalWatchService.readyEpoch();
        busy = true;
        enabled.setEnabled(false);
        check.setEnabled(false);
        reset.setEnabled(false);
        cancellation = new CancellationSignal();
        try {
            new BiometricPrompt.Builder(this).setTitle(getString(R.string.unlock_credential))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                    .authenticate(cancellation, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (destroyed) return;
                            if (requestedEpoch == null || !requestedEpoch.equals(OperationalWatchService.readyEpoch())) {
                                finishCheck(R.string.unlock_connect); return;
                            }
                            if (result.getAuthenticationType() != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL
                                    || !AndroidWatchUnlockAgent.credentialVerified(WatchUnlockSettingsActivity.this)) {
                                finishCheck(R.string.unlock_credential); return;
                            }
                            status.setText(R.string.unlock_checking);
                            if (turnOn && !AndroidWatchUnlockAgent.status(WatchUnlockSettingsActivity.this).getBoolean("watchUnlockEnrolled")) {
                                OperationalWatchService.enrollWatch(reply -> {
                                    if (destroyed) return;
                                    if (reply.getBoolean("nativePairingSaved")) checkWatch(true);
                                    else finishCheck(R.string.unlock_failed);
                                });
                            } else checkWatch(turnOn);
                        }
                        @Override public void onAuthenticationError(int code, CharSequence message) {
                            finishCheck(R.string.unlock_credential);
                        }
                    });
        } catch (RuntimeException unavailable) { finishCheck(R.string.unlock_credential); }
    }

    private void verifyReset() {
        if (busy) return;
        busy = true;
        enabled.setEnabled(false);
        check.setEnabled(false);
        reset.setEnabled(false);
        cancellation = new CancellationSignal();
        try {
            new BiometricPrompt.Builder(this).setTitle(getString(R.string.unlock_credential))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                    .authenticate(cancellation, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (destroyed) return;
                            if (result.getAuthenticationType() != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL) {
                                finishCheck(R.string.unlock_credential); return;
                            }
                            OperationalWatchService.resetWatchUnlockEnrollment(WatchUnlockSettingsActivity.this);
                            finishCheck(R.string.unlock_reset_done);
                        }
                        @Override public void onAuthenticationError(int code, CharSequence message) {
                            finishCheck(R.string.unlock_credential);
                        }
                    });
        } catch (RuntimeException unavailable) { finishCheck(R.string.unlock_credential); }
    }

    private void checkWatch(boolean turnOn) {
        OperationalWatchService.checkBluetoothUnlock(reply -> {
            if (destroyed) return;
            if (!reply.getBoolean("verified")) { finishCheck(R.string.unlock_failed); return; }
            if (turnOn && !AndroidWatchUnlockAgent.enabled(this, true)) { finishCheck(R.string.unlock_privilege); return; }
            finishCheck(turnOn ? R.string.unlock_enabled : R.string.unlock_verified);
        });
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (cancellation != null) cancellation.cancel();
        OperationalWatchService.cancelBluetoothUnlockCheck();
        super.onDestroy();
    }
}
