package dev.applewatchandroid.bridge;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.util.UUID;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AndroidWatchUnlockAgentTest {
    private AndroidWatchUnlockAgent agent;
    private SharedPreferences prefs;
    private WatchUnlockAuthenticator source;
    private org.mockito.MockedStatic<AndroidWatchUnlockAgent> identity;
    @Before public void setup() throws Exception {
        agent=spy(new AndroidWatchUnlockAgent());prefs=mock(SharedPreferences.class);
        identity=mockStatic(AndroidWatchUnlockAgent.class,CALLS_REAL_METHODS);
        identity.when(AndroidWatchUnlockAgent::userId).thenReturn(0);
        doReturn(prefs).when(agent).getSharedPreferences("watch-unlock",Context.MODE_PRIVATE);
        when(prefs.getBoolean("enabled",false)).thenReturn(true);
        doReturn(PackageManager.PERMISSION_GRANTED).when(agent).checkSelfPermission(anyString());
        doNothing().when(agent).setManagingTrust(anyBoolean());doNothing().when(agent).revokeTrust();
        source=mock(WatchUnlockAuthenticator.class);
        when(source.connection()).thenReturn(new WatchUnlockSession.Connection(UUID.randomUUID(),UUID.randomUUID(),0));
        String enabledPair = source.connection().pair().toString();
        when(prefs.getString("enabledPair",null)).thenReturn(enabledPair);
        field("authenticator").set(null,source);field("platformArmed").setBoolean(agent,true);
    }
    @After public void cleanup() throws Exception { field("active").set(null,null);field("authenticator").set(null,null);if(identity!=null)identity.close(); }
    private static Field field(String name) throws Exception {
        var field=AndroidWatchUnlockAgent.class.getDeclaredField(name);field.setAccessible(true);return field;
    }
    private void call(String name) throws Exception {
        var method=AndroidWatchUnlockAgent.class.getDeclaredMethod(name);method.setAccessible(true);method.invoke(agent);
    }
    @Test public void reconnectWhilePhoneLockedPreservesEligibilityButRequiresANewWatchProof() throws Exception {
        // These are the same callbacks used for disconnect and authenticator replacement.
        call("cancelTransportAttempt");field("authenticator").set(null,null);call("refresh");
        assertTrue(field("platformArmed").getBoolean(agent));verify(agent,never()).revokeTrust();
        var keyguard=mock(KeyguardManager.class);var power=mock(PowerManager.class);
        doReturn(keyguard).when(agent).getSystemService(KeyguardManager.class);
        doReturn(power).when(agent).getSystemService(PowerManager.class);
        when(keyguard.isDeviceSecure()).thenReturn(true);when(keyguard.isDeviceLocked()).thenReturn(true);
        when(keyguard.isKeyguardLocked()).thenReturn(true);when(power.isInteractive()).thenReturn(true);
        agent.onUserRequestedUnlock(true);verify(source,never()).authorize(any(),any());
        field("authenticator").set(null,source);call("refresh");
        try(var clock=mockStatic(SystemClock.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(1000L);
            agent.onUserRequestedUnlock(true);
        }
        verify(source).authorize(any(),any());
        verify(agent,never()).grantTrust(any(),anyLong(),anyInt(),any());
        verify(prefs,never()).edit();
    }
    @Test public void consentForAnotherPairCannotAuthorizeThisRequest() {
        when(prefs.getString("enabledPair",null)).thenReturn(UUID.randomUUID().toString());
        var keyguard=mock(KeyguardManager.class);
        doReturn(keyguard).when(agent).getSystemService(KeyguardManager.class);
        when(keyguard.isDeviceSecure()).thenReturn(true);
        when(keyguard.isDeviceLocked()).thenReturn(true);
        when(keyguard.isKeyguardLocked()).thenReturn(true);
        agent.onUserRequestedUnlock(true);
        verify(source,never()).authorize(any(),any());
        verify(agent,never()).grantTrust(any(),anyLong(),anyInt(),any());
    }
    @Test public void disconnectDuringDismissGrantRevokesIt() throws Exception {
        field("grantPending").setBoolean(agent,true);call("cancelTransportAttempt");
        assertFalse(field("platformArmed").getBoolean(agent));verify(agent).revokeTrust();
    }
    @Test public void disabledChoiceRevokesEligibilityEvenWithAnEnrolledConnectedWatch() throws Exception {
        when(prefs.getBoolean("enabled",false)).thenReturn(false);call("refresh");
        assertFalse(field("platformArmed").getBoolean(agent));verify(agent).revokeTrust();
        verify(agent).setManagingTrust(false);verify(prefs,never()).edit();
    }
    @Test public void enabledAgentCanPrepareAfterPhoneCredentialBeforeWatchReconnects() throws Exception {
        field("authenticator").set(null,null);field("platformArmed").setBoolean(agent,false);call("refresh");
        verify(agent).setManagingTrust(true);verify(agent,never()).revokeTrust();
        verify(prefs,never()).edit();
    }
    @Test public void agentRestartRetainsValidSavedCredentialWhenPlatformHistoryIsUnavailable() throws Exception {
        try(var policy=mockStatic(WatchUnlockPhonePolicy.class)) {
            policy.when(()->WatchUnlockPhonePolicy.credentialTime(agent)).thenReturn(1000L);
            policy.when(()->WatchUnlockPhonePolicy.recoverCredential(agent)).thenReturn(false);
            field("platformArmed").setBoolean(agent,false);
            agent.onCreate();
            assertFalse(((WatchUnlockSession)field("session").get(agent)).credentialRequired());
            verify(agent,never()).grantTrust(any(),anyLong(),anyInt(),any());
            policy.verify(()->WatchUnlockPhonePolicy.credentialVerified(any()),never());
        }
    }
    @Test public void agentRestartKeepsCredentialGateWhenSavedCredentialIsInvalid() throws Exception {
        try(var policy=mockStatic(WatchUnlockPhonePolicy.class)) {
            policy.when(()->WatchUnlockPhonePolicy.credentialTime(agent)).thenReturn(0L);
            policy.when(()->WatchUnlockPhonePolicy.recoverCredential(agent)).thenReturn(false);
            field("platformArmed").setBoolean(agent,false);
            agent.onCreate();
            assertTrue(((WatchUnlockSession)field("session").get(agent)).credentialRequired());
            verify(agent,never()).grantTrust(any(),anyLong(),anyInt(),any());
            policy.verify(()->WatchUnlockPhonePolicy.credentialVerified(any()),never());
        }
    }
    @Test public void normalPhoneUnlockRecoversValidSavedCredentialWithoutExtendingItsAge() throws Exception {
        ((WatchUnlockSession)field("session").get(agent)).requireCredential();
        field("platformArmed").setBoolean(agent,false);
        try(var policy=mockStatic(WatchUnlockPhonePolicy.class)) {
            policy.when(()->WatchUnlockPhonePolicy.credentialTime(agent)).thenReturn(1000L);
            policy.when(()->WatchUnlockPhonePolicy.recoverCredential(agent)).thenReturn(false);
            agent.onDeviceUnlocked();
            assertFalse(((WatchUnlockSession)field("session").get(agent)).credentialRequired());
            policy.verify(()->WatchUnlockPhonePolicy.credentialVerified(any()),never());
            verify(prefs,never()).edit();
        }
    }
    private KeyguardManager dozingLockedPhone() throws Exception {
        field("active").set(null,agent);
        var keyguard=mock(KeyguardManager.class);var power=mock(PowerManager.class);
        doReturn(keyguard).when(agent).getSystemService(KeyguardManager.class);
        doReturn(power).when(agent).getSystemService(PowerManager.class);
        when(keyguard.isDeviceSecure()).thenReturn(true);when(keyguard.isDeviceLocked()).thenReturn(true);
        when(keyguard.isKeyguardLocked()).thenReturn(true);return keyguard;
    }
    private void continueWake(KeyguardManager keyguard,long deadline) throws Exception {
        var method=AndroidWatchUnlockAgent.class.getDeclaredMethod("afterScreenWake",WatchUnlockAuthenticator.class,
                WatchUnlockSession.Request.class,KeyguardManager.class,long.class);method.setAccessible(true);
        method.invoke(agent,source,field("attempt").get(agent),keyguard,deadline);
    }
    @Test public void dozingFingerprintRequestWakesThenRequiresFreshWatchAuthentication() throws Exception {
        var keyguard=dozingLockedPhone();
        try(var clock=mockStatic(SystemClock.class);var service=mockStatic(OperationalWatchService.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(1000L);
            service.when(()->OperationalWatchService.requestUnlockWake(any(),anyLong())).thenReturn(true);
            agent.onUserRequestedUnlock(true);verify(source,never()).authorize(any(),any());
            service.verify(()->OperationalWatchService.requestUnlockWake(source.connection().epoch(),2500L));
            when(agent.getSystemService(PowerManager.class).isInteractive()).thenReturn(true);
            continueWake(keyguard,2500L);verify(source).authorize(any(),any());
            verify(agent,never()).grantTrust(any(),anyLong(),anyInt(),any());
        }
    }
    @Test public void transportChangeDuringWakeCannotStartAuthentication() throws Exception {
        var keyguard=dozingLockedPhone();
        try(var clock=mockStatic(SystemClock.class);var service=mockStatic(OperationalWatchService.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(1000L);
            service.when(()->OperationalWatchService.requestUnlockWake(any(),anyLong())).thenReturn(true);
            agent.onUserRequestedUnlock(true);
            when(source.connection()).thenReturn(new WatchUnlockSession.Connection(UUID.randomUUID(),UUID.randomUUID(),0));
            when(agent.getSystemService(PowerManager.class).isInteractive()).thenReturn(true);
            continueWake(keyguard,2500L);verify(source,never()).authorize(any(),any());
            assertNull(field("attempt").get(agent));
        }
    }
    @Test public void expiredWakeCannotStartAuthentication() throws Exception {
        var keyguard=dozingLockedPhone();
        try(var clock=mockStatic(SystemClock.class);var service=mockStatic(OperationalWatchService.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(1000L);
            service.when(()->OperationalWatchService.requestUnlockWake(any(),anyLong())).thenReturn(true);
            agent.onUserRequestedUnlock(true);
            clock.when(SystemClock::elapsedRealtime).thenReturn(2500L);
            when(agent.getSystemService(PowerManager.class).isInteractive()).thenReturn(true);
            continueWake(keyguard,2500L);verify(source,never()).authorize(any(),any());
            assertNull(field("attempt").get(agent));
        }
    }
    @Test public void nonDismissRequestCannotWakeDozingPhone() throws Exception {
        dozingLockedPhone();
        try(var service=mockStatic(OperationalWatchService.class)) {
            agent.onUserRequestedUnlock(false);
            service.verify(()->OperationalWatchService.requestUnlockWake(any(),anyLong()),never());
            verify(source,never()).authorize(any(),any());
        }
    }
    @Test public void android13RefusesEnablingWatchUnlockWithoutTouchingApi34Classes() {
        identity.when(AndroidWatchUnlockAgent::supported).thenReturn(false);
        assertFalse(AndroidWatchUnlockAgent.enabled(agent, true));
        verify(prefs, never()).edit();
    }
    @Test public void nearbyDeadlineAndRssiSampleUseAndroidElapsedTimeAfterSuspend() {
        long elapsedMs = 117_240_000L;
        try (var clock = mockStatic(SystemClock.class)) {
            clock.when(SystemClock::elapsedRealtime).thenReturn(elapsedMs);
            clock.when(SystemClock::elapsedRealtimeNanos).thenReturn(elapsedMs * 1_000_000);
            long deadline = SystemClock.elapsedRealtime() + 13_000;
            assertEquals(13_000L, deadline - BridgeClock.elapsedRealtime());

            var proximity = new BluetoothUnlockProximity(SystemClock.elapsedRealtime());
            byte[] rssiComplete = {14, 7, 1, 5, 20, 0, 1, 0, -50};
            for (long delay : new long[]{0, 250}) {
                clock.when(SystemClock::elapsedRealtime).thenReturn(elapsedMs + delay);
                clock.when(SystemClock::elapsedRealtimeNanos).thenReturn((elapsedMs + delay) * 1_000_000);
                byte[] sample = BluetoothUnlockProximity.sample(rssiComplete, 1, BridgeClock.elapsedRealtime());
                proximity.receive(sample, SystemClock.elapsedRealtime());
            }
            assertTrue(proximity.verified(SystemClock.elapsedRealtime()));
            assertFalse(proximity.verified(SystemClock.elapsedRealtime() + 2_000));
        }
    }
}
