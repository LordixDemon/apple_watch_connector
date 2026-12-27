package dev.applewatchandroid.bridge;

import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.trust.TrustAgentService;
import java.util.UUID;

/** Android's active-unlock adapter. Grants are bound to one fresh native Watch proof. */
public final class AndroidWatchUnlockAgent extends TrustAgentService {
    private static final String PROVIDE = "android.permission.PROVIDE_TRUST_AGENT";
    private static final String WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS";
    private static final String KEY_LAST_PROMPT_RESULT = "lastPromptResult";
    private static final java.util.Set<String> VALID_PROMPT_RESULTS =
            java.util.Set.of("", "ok", "credential", "connect", "failed");
    private static final long MIN_GRANT_BUDGET_MS = 500L;
    private static final long GRANT_CALLBACK_GRACE_MS = 1_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static AndroidWatchUnlockAgent active;
    private static WatchUnlockAuthenticator authenticator;
    private static volatile long lastUnlockGrantedAtElapsedMs = Long.MIN_VALUE;
    private final WatchUnlockSession session = new WatchUnlockSession();
    private WatchUnlockSession.Request attempt;
    private UUID card;
    private boolean platformArmed,grantPending;
    private int armingGeneration;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged = (p, key) -> refresh();

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("watch-unlock", MODE_PRIVATE);
    }

    /** Called only by a verified native enrollment adapter in this process; no IPC accepts proofs. */
    static void authenticator(WatchUnlockAuthenticator value) {
        MAIN.post(() -> {
            if (active != null) active.cancelTransportAttempt();
            authenticator = value;
            if (active != null) active.refresh();
        });
    }

    static void connectionChanged() {
        MAIN.post(() -> { if (active != null) { active.cancelTransportAttempt(); active.refresh(); } });
    }

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 34;
    }

    static long lastUnlockGrantedAtElapsedMs() {
        return lastUnlockGrantedAtElapsedMs;
    }

    static void setLastUnlockGrantedAtElapsedMsForTest(long elapsedMs) {
        lastUnlockGrantedAtElapsedMs = elapsedMs;
    }

    static String lastPromptResult(Context context) {
        if (context == null) return "";
        String raw = settings(context).getString(KEY_LAST_PROMPT_RESULT, "");
        return raw != null && VALID_PROMPT_RESULTS.contains(raw) ? raw : "";
    }

    @SuppressLint("ApplySharedPref")
    static void recordPromptResult(Context context, String value) {
        if (context == null) return;
        String sanitized = value != null && VALID_PROMPT_RESULTS.contains(value) ? value : "";
        settings(context).edit().putString(KEY_LAST_PROMPT_RESULT, sanitized).commit();
    }

    @SuppressLint("ApplySharedPref")
    static void clearPromptResult(Context context) {
        if (context == null) return;
        settings(context).edit().remove(KEY_LAST_PROMPT_RESULT).commit();
    }

    static boolean hasUnlockPrivilege(Context context) {
        return supported()
                && context.checkSelfPermission(PROVIDE) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(WRITE_SECURE) == PackageManager.PERMISSION_GRANTED;
    }

    static Bundle status(Context context) {
        var result = new Bundle();
        boolean apiSupported = supported();
        boolean privileged = hasUnlockPrivilege(context);
        // Authenticator access is confined to the main thread, including Companion IPC dispatch.
        var connection = authenticator == null ? null : authenticator.connection();
        boolean enrolled = connection != null;
        result.putBoolean("watchUnlockSupported", apiSupported);
        result.putBoolean("androidUnlockPrivilege", privileged);
        result.putBoolean("watchUnlockEnrolled", enrolled);
        String enabledPair = settings(context).getString("enabledPair", null);
        boolean pairMatches = enabledPair != null && (!enrolled
                || enabledPair.equals(connection.pair().toString()));
        result.putBoolean("watchUnlockEnabled", apiSupported && settings(context).getBoolean("enabled", false) && pairMatches);
        result.putBoolean("canEnableWatchUnlock", privileged && enrolled);
        result.putBoolean("androidTrustAgentActive",active!=null);
        result.putBoolean("androidUnlockEligibilityArmed",active!=null && active.platformArmed);
        result.putBoolean("phoneCredentialRequired",WatchUnlockPhonePolicy.credentialTime(context)==0
                || active!=null && (!active.platformArmed || active.session.credentialRequired()));
        result.putString("watchUnlockProximityMode","bluetooth_signal_strength");
        return result;
    }
    /** Only the credential-only native Activity calls this after Android verifies the owner. */
    static boolean credentialVerified(Context context) {
        if(!WatchUnlockPhonePolicy.credentialVerified(context))return false;
        if(active!=null) { active.cancel();active.session.credentialVerified();active.refresh(); }
        return true;
    }
    static boolean enabled(Context context,boolean value) {
        if(value && (!supported() || !status(context).getBoolean("canEnableWatchUnlock") || WatchUnlockPhonePolicy.credentialTime(context)==0))return false;
        var connection = value && authenticator != null ? authenticator.connection() : null;
        if (value && connection == null) return false;
        String pair = value ? connection.pair().toString() : null;
        if(!settings(context).edit().putString("enabledPair", pair).putBoolean("enabled",value).putBoolean("activationPending",value && active==null)
                .putLong("activationAt",SystemClock.elapsedRealtime()).commit())return false;
        if(WatchUnlockAndroidSettings.configure(context,value))return true;
        settings(context).edit().putBoolean("enabled",false).putBoolean("activationPending",false).commit();return false;
    }

    @Override public void onCreate() {
        super.onCreate();
        active = this;
        // A service restart must not clear a prior Watch relock/lockout requirement.
        session.requireCredential();
        boolean activation=settings(this).getBoolean("activationPending",false);
        long age=SystemClock.elapsedRealtime()-settings(this).getLong("activationAt",-1);
        if (settings(this).getBoolean("enabled", false) && settings(this).getString("enabledPair", null) == null)
            enabled(this, false);
        if(activation && settings(this).edit().putBoolean("activationPending",false).commit()
                && age>=0 && age<10_000 && WatchUnlockPhonePolicy.credentialTime(this)!=0)session.credentialVerified();
        if(settings(this).getBoolean("enabled",false) && recoverPhoneCredential()) {
            session.credentialVerified();OperationalWatchService.logUnlockAndroid("valid phone credential restored");
        }
        settings(this).registerOnSharedPreferenceChangeListener(settingsChanged);
        refresh();
    }

    private boolean ready(WatchUnlockAuthenticator source) {
        var connection = source == null ? null : source.connection();
        return source == authenticator && connection != null && enabledAndPrivileged()
                && connection.pair().toString().equals(settings(this).getString("enabledPair", null));
    }

    private boolean enabledAndPrivileged() {
        return checkSelfPermission(PROVIDE) == PackageManager.PERMISSION_GRANTED
                && settings(this).getBoolean("enabled", false) && settings(this).getString("enabledPair", null) != null;
    }

    private boolean recoverPhoneCredential() {
        // An agent restart does not invalidate our still-valid, current-boot phone
        // credential. Preserve its original age when platform history is unavailable.
        return WatchUnlockPhonePolicy.recoverCredential(this) || WatchUnlockPhonePolicy.credentialTime(this)!=0;
    }

    private void refresh() {
        if (!enabledAndPrivileged()) { cancel(); setManagingTrust(false); return; }
        var connection = authenticator == null ? null : authenticator.connection();
        if (connection != null && connection.user() != userId()) {
            cancel(); setManagingTrust(false); return;
        }
        // Eligibility belongs to the phone credential, not a radio epoch. Keeping it through
        // disconnection cannot dismiss keyguard: onUserRequestedUnlock still needs a live,
        // freshly authenticated Watch. Revoking it here prevents recovery while phone is locked.
        setManagingTrust(true);
        scheduleArming();
    }

    /** Establish Android's renewable eligibility only while the phone is already unlocked. */
    private void scheduleArming() {
        if(platformArmed)return;
        int generation=++armingGeneration;
        long deadline=SystemClock.elapsedRealtime()+WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS;
        MAIN.post(new Runnable() {
            @Override public void run() {
                if(active!=AndroidWatchUnlockAgent.this || generation!=armingGeneration || platformArmed
                        || !enabledAndPrivileged() || session.credentialRequired()
                        || settings(AndroidWatchUnlockAgent.this).getBoolean("credentialRequired",true))return;
                long duration=WatchUnlockPhonePolicy.credentialRemaining(AndroidWatchUnlockAgent.this);
                if(duration<=0)return;
                var keyguard=getSystemService(KeyguardManager.class);
                if(attempt==null && keyguard!=null && !keyguard.isDeviceLocked() && !keyguard.isKeyguardLocked()) {
                    if(!supported())return;
                    // Clear prior eligibility first. If locking races this call, Android must see
                    // UNTRUSTED and cannot treat this bootstrap grant as a locked-phone renewal.
                    revokeTrust();platformArmed=true;
                    AndroidWatchUnlockAgentApi34.grantTrust(AndroidWatchUnlockAgent.this,
                            "Apple Watch unlock ready",duration,
                            AndroidWatchUnlockAgentApi34.FLAG_GRANT_TRUST_TEMPORARY_AND_RENEWABLE,
                            status->MAIN.post(()-> {
                                if(active==AndroidWatchUnlockAgent.this
                                        && status==AndroidWatchUnlockAgentApi34.STATUS_UNLOCKED_BY_GRANT) {
                                    session.requireCredential();WatchUnlockPhonePolicy.requireCredential(AndroidWatchUnlockAgent.this);cancel();lockUser();
                                    OperationalWatchService.logUnlockAndroid("eligibility unexpectedly unlocked; primary credential required");
                                }
                            }));
                    OperationalWatchService.logUnlockAndroid("eligibility requested while phone already unlocked; dismissKeyguard=false");
                } else if (keyguard != null && !keyguard.isDeviceLocked() && keyguard.isKeyguardLocked()
                        && SystemClock.elapsedRealtime() < deadline) {
                    MAIN.postDelayed(this, 50);
                }
            }
        });
    }

    @Override public void onUserRequestedUnlock(boolean dismissKeyguard) {
        var source = authenticator;
        var keyguard = getSystemService(KeyguardManager.class);
        var power = getSystemService(PowerManager.class);
        boolean connected = ready(source), secure = keyguard != null && keyguard.isDeviceSecure();
        boolean locked = keyguard != null && keyguard.isDeviceLocked(), showing = keyguard != null && keyguard.isKeyguardLocked();
        boolean interactive = power != null && power.isInteractive();
        boolean credentialGate = settings(this).getBoolean("credentialRequired", false);
        if (!dismissKeyguard || !platformArmed || !connected || !secure || !locked || !showing
                || credentialGate) {
            OperationalWatchService.logUnlockAndroid("request gated: dismiss="+dismissKeyguard+" armed="+platformArmed
                    +" connected="+connected+" secure="+secure+" locked="+locked+" showing="+showing
                    +" interactive="+interactive+" credentialRequired="+credentialGate);
            return;
        }
        var connection = source.connection();
        if (connection == null || connection.user() != userId()) { OperationalWatchService.logUnlockAndroid("request gated: user mismatch");return; }
        var request = session.begin(connection, SystemClock.elapsedRealtime());
        if (request == null) {
            OperationalWatchService.logUnlockAndroid("request gated: sessionCredentialRequired="+session.credentialRequired()
                    +" attemptInFlight="+(attempt!=null));return;
        }
        attempt = request;
        card = null;
        armingGeneration++;
        source.cancelAuthorization(); source.clearPhoneUnlocked();
        OperationalWatchService.logUnlockAndroid("fresh unlock attempt started");
        MAIN.postDelayed(()-> {
            if(active==this && attempt==request) {
                if(grantPending) {
                    // Allow an in-flight Binder GrantTrustResult callback to deliver Watch confirmation.
                    MAIN.postDelayed(()-> { if(active==this && attempt==request)cancel(); }, GRANT_CALLBACK_GRACE_MS);
                } else {
                    cancelAttempt();
                }
            }
        },WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS);
        if(!interactive) {
            long deadline=SystemClock.elapsedRealtime()+WatchUnlockSession.WAKE_TIMEOUT_MS;
            if(!OperationalWatchService.requestUnlockWake(connection.epoch(),deadline)) { cancelAttempt();return; }
            OperationalWatchService.logUnlockAndroid("display wake requested after user unlock gesture");
            afterScreenWake(source,request,keyguard,deadline);return;
        }
        authorizeRequest(source,request,keyguard);
    }

    private void afterScreenWake(WatchUnlockAuthenticator source,WatchUnlockSession.Request request,
            KeyguardManager keyguard,long deadline) {
        if(active!=this || attempt!=request)return;
        if(!ready(source) || !request.connection().equals(source.connection()) || !keyguard.isDeviceLocked()
                || !keyguard.isKeyguardLocked() || SystemClock.elapsedRealtime()>=deadline) {
            OperationalWatchService.logUnlockAndroid("display wake expired or context changed");cancelAttempt();return;
        }
        if(getSystemService(PowerManager.class).isInteractive())authorizeRequest(source,request,keyguard);
        else MAIN.postDelayed(()->afterScreenWake(source,request,keyguard,deadline),50);
    }

    private void authorizeRequest(WatchUnlockAuthenticator source,WatchUnlockSession.Request request,KeyguardManager keyguard) {
        try {
            source.authorize(request, proof -> MAIN.post(() -> {
                if (active != this || attempt != request || !ready(source) || !keyguard.isDeviceLocked()) return;
                if(!keyguard.isKeyguardLocked() || !getSystemService(PowerManager.class).isInteractive()) {
                    cancelAttempt();return;
                }
                long now = SystemClock.elapsedRealtime();
                long remainingBudget = WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS - (now - request.startedAt());
                if (!supported() || remainingBudget < MIN_GRANT_BUDGET_MS) { cancelAttempt();return; }
                if (!session.authorize(proof, source.connection(), now)) { cancelAttempt();return; }
                long remaining = Math.min(WatchUnlockSession.MAX_GRANT_MS, remainingBudget);
                platformArmed=false;grantPending=true;
                final long grantStartedAt = now;
                lastUnlockGrantedAtElapsedMs = grantStartedAt;
                AndroidWatchUnlockAgentApi34.grantTrust(this, "Unlocked with Apple Watch", remaining,
                        FLAG_GRANT_TRUST_INITIATED_BY_USER | FLAG_GRANT_TRUST_DISMISS_KEYGUARD
                                | AndroidWatchUnlockAgentApi34.FLAG_GRANT_TRUST_TEMPORARY_AND_RENEWABLE,
                        status -> MAIN.post(() -> {
                            boolean unlockedByGrant = status == AndroidWatchUnlockAgentApi34.STATUS_UNLOCKED_BY_GRANT;
                            if (!unlockedByGrant && lastUnlockGrantedAtElapsedMs == grantStartedAt) {
                                lastUnlockGrantedAtElapsedMs = Long.MIN_VALUE;
                            }
                            if (active != this || attempt != request || !ready(source)) {
                                if (active == this && unlockedByGrant) {
                                    // Fail closed if Android unlocked after our local attempt expired.
                                    session.requireCredential(); WatchUnlockPhonePolicy.requireCredential(this);
                                    cancel(); lockUser();
                                }
                                return;
                            }
                            OperationalWatchService.logUnlockAndroid("grant result="+status);
                            var token = session.grantResult(request.challenge(), unlockedByGrant,
                                    source.connection(), SystemClock.elapsedRealtime());
                            attempt = null;
                            grantPending=false;
                            if (token == null) {
                                if (unlockedByGrant) {
                                    session.requireCredential(); WatchUnlockPhonePolicy.requireCredential(this);
                                    cancel(); lockUser();
                                } else {
                                    cancel();
                                }
                                return;
                            }
                            lastUnlockGrantedAtElapsedMs = SystemClock.elapsedRealtime();
                            card = token;
                            scheduleArming();
                            MAIN.postDelayed(() -> {
                                if (active == this && token.equals(card)) {
                                    card = null; session.invalidate(); source.clearPhoneUnlocked();
                                }
                            }, WatchUnlockSession.RELOCK_TIMEOUT_MS);
                            source.phoneUnlocked(request, token, returned -> MAIN.post(() -> {
                                if (active != this || !ready(source)
                                        || !session.relock(returned, source.connection(), SystemClock.elapsedRealtime())) return;
                                // Persist before locking; process death cannot restore Watch unlock.
                                if (!WatchUnlockPhonePolicy.requireCredential(this)) {
                                    settings(this).edit().putBoolean("enabled", false).commit();
                                }
                                OperationalWatchService.logUnlockAndroid("native relock requested; primary credential required");
                                card = null; platformArmed=false;armingGeneration++;revokeTrust();lockUser();source.clearPhoneUnlocked();
                            }));
                        }));
            }));
        } catch (RuntimeException unavailable) { if(grantPending)cancel();else cancelAttempt(); }
    }

    @Override public void onUnlockAttempt(boolean successful) {
        if (!successful) return; // This callback is for the phone credential, not fingerprint failure.
        cancel();
        if (WatchUnlockPhonePolicy.credentialVerified(this)) { session.credentialVerified();scheduleArming(); }
    }
    @Override public void onDeviceUnlockLockout(long timeoutMs) {
        session.requireCredential(); WatchUnlockPhonePolicy.requireCredential(this); cancel();
    }
    @Override public void onDeviceLocked() {
        // Android downgrades renewable trust to TRUSTABLE on normal keyguard changes.
        // Revoking here would remove eligibility before the next fresh Watch proof.
        if(grantPending)cancel();else cancelAttempt();
    }
    @Override public void onDeviceUnlocked() {
        if(settings(this).getBoolean("enabled",false)
                && (session.credentialRequired() || settings(this).getBoolean("credentialRequired",true))
                && recoverPhoneCredential()) {
            session.credentialVerified();OperationalWatchService.logUnlockAndroid("valid phone credential restored");
        }
        scheduleArming();
    }
    @Override public void onTrustTimeout() { OperationalWatchService.logUnlockAndroid("eligibility timed out");cancel(); }

    private void cancel() {
        platformArmed=false;armingGeneration++;cancelAttempt();revokeTrust();
    }
    private void cancelTransportAttempt() {
        // An in-flight dismiss grant must be revoked. Idle eligibility has no Watch proof
        // attached and can survive a disconnect, including a Watch restart or wrist cycle.
        if(grantPending)cancel();else cancelAttempt();
    }
    private void cancelAttempt() {
        attempt = null; card = null;grantPending=false;session.invalidate();
        if (authenticator != null) { authenticator.cancelAuthorization(); authenticator.clearPhoneUnlocked(); }
    }

    static int userId() {
        try { return (Integer) UserHandle.class.getMethod("myUserId").invoke(null); }
        catch (ReflectiveOperationException unavailable) { return -1; }
    }

    @Override public void onDestroy() {
        settings(this).unregisterOnSharedPreferenceChangeListener(settingsChanged);
        cancel(); setManagingTrust(false);
        if (active == this) active = null;
        super.onDestroy();
    }
}
