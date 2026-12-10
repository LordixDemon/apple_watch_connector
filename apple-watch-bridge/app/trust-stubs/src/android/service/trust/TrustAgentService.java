package android.service.trust;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.util.function.Consumer;

/** Compile-only System API declarations. The device supplies the implementation. */
public class TrustAgentService extends Service {
    public static final int FLAG_GRANT_TRUST_INITIATED_BY_USER = 1;
    public static final int FLAG_GRANT_TRUST_DISMISS_KEYGUARD = 2;
    public static final int FLAG_GRANT_TRUST_TEMPORARY_AND_RENEWABLE = 4;
    public void onUserRequestedUnlock(boolean dismissKeyguard) { }
    public void onUnlockAttempt(boolean successful) { }
    public void onTrustTimeout() { }
    public void onDeviceLocked() { }
    public void onDeviceUnlocked() { }
    public void onDeviceUnlockLockout(long timeoutMs) { }
    public final void setManagingTrust(boolean managingTrust) { throw new UnsupportedOperationException(); }
    public final void revokeTrust() { throw new UnsupportedOperationException(); }
    public final void lockUser() { throw new UnsupportedOperationException(); }
    public final void grantTrust(CharSequence message, long durationMs, int flags,
                                 Consumer<GrantTrustResult> result) { throw new UnsupportedOperationException(); }
    @Override public IBinder onBind(Intent intent) { throw new UnsupportedOperationException(); }
}
