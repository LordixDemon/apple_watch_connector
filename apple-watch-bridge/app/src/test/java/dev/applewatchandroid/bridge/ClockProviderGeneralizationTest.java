package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import java.io.BufferedWriter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class ClockProviderGeneralizationTest {
    @Test
    public void brokerReusesFixedServiceSlotAndAcceptsPrivilegedAndUserBridgeApks() {
        assertEquals("awc.clock.alarm.broker", ClockProviderBroker.BROKER_SERVICE);
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/data/app/~~hash==/dev.applewatchandroid.bridge-abc==/base.apk"));
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/system/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertTrue(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/product/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertFalse(ClockProviderBroker.isTrustedApkClasspath("/data/local/tmp/evil.apk"));
        assertFalse(
                ClockProviderBroker.isTrustedApkClasspath(
                        "/system/priv-app/../../data/local/tmp/evil.apk"));
    }

    @Test
    public void deskClockEligibilityWorksAcrossRomsWithoutSingleHashPinning() {
        var systemClock = new ApplicationInfo();
        systemClock.sourceDir = "/product/app/DeskClock/DeskClock.apk";
        systemClock.flags = ApplicationInfo.FLAG_SYSTEM;
        assertTrue(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", systemClock));

        var updatedClock = new ApplicationInfo();
        updatedClock.sourceDir = "/data/app/~~123==/com.android.deskclock-abc==/base.apk";
        updatedClock.flags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        assertTrue(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", updatedClock));

        assertFalse(ClockProviderBroker.isEligibleClockApp("com.evil.clock", systemClock));
        assertFalse(ClockProviderBroker.isEligibleClockApp("com.android.deskclock", null));
    }

    @Test
    public void alarmCreateRowDynamicallyAdaptsToStockAospAndCustomRomSchemas() {
        var alarm = new AlarmValue(7, 30, 0x1F, true, "Morning");
        String[] stockAosp9 = {
            "_id", "hour", "minutes", "daysofweek", "enabled", "vibrate", "label", "ringtone",
            "delete_after_use"
        };
        Object[] row9 = ClockNativeAlarms.buildCreateRow(stockAosp9, alarm, "content://ring");
        assertEquals(9, row9.length);
        assertEquals(-1L, row9[0]);
        assertEquals(7, row9[1]);
        assertEquals(30, row9[2]);
        assertEquals(0x1F, row9[3]);
        assertEquals(0, row9[4]); // inserted disabled before registration
        assertEquals("Morning", row9[6]);
        assertEquals("content://ring", row9[7]);

        String[] lineage11 = {
            "_id", "hour", "minutes", "daysofweek", "enabled", "vibrate", "label", "ringtone",
            "delete_after_use", "incvol", "pre_alarm"
        };
        Object[] row11 = ClockNativeAlarms.buildCreateRow(lineage11, alarm, "content://ring");
        assertEquals(11, row11.length);
        assertEquals(0, row11[9]);
        assertEquals(0, row11[10]);
    }

    @Test
    public void allowedAuthorityAcceptsDeskClockWithoutDuplicateSetFailure() {
        assertTrue(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "com.android.deskclock"));
        assertTrue(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "settings"));
        assertFalse(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", "contacts"));
        assertFalse(ClockProviderBroker.isAllowedAuthority("com.android.deskclock", null));
    }

    @Test
    public void directWatchAlarmActionsWorkWithoutRootOrClockAppAndEnforceSafetyGuards() throws Exception {
        String pair = "11111111-2222-4333-8444-555555555555";
        UUID epoch = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        String alarm1 = "x-apple-clock:alarm?id=00000000-0000-4000-8000-000000000001";
        String alarm2 = "x-apple-clock:alarm?id=00000000-0000-4000-8000-000000000002";
        String firingId = "x-apple-clock:alarm?id=00000000-0000-4000-8000-000000000009";

        InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        Context context = mock(Context.class);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        Handler handler = mock(Handler.class);
        OperationalSessionAccess session = new OperationalSessionAccess() {
            @Override public Context context() { return context; }
            @Override public Handler handler() { return handler; }
            @Override public Executor commands() { return Runnable::run; }
            @Override public boolean stopping() { return false; }
            @Override public boolean connected() { return true; }
            @Override public UUID epoch() { return epoch; }
            @Override public String pairing() { return pair; }
            @Override public BufferedWriter input() { return null; }
            @Override public BridgeIdentityStore identities() { return null; }
            @Override public void log(String line) { }
        };
        // Non-root & no AOSP Clock: available() == false!
        ClockAppProvider unavailableClock = mock(ClockAppProvider.class);
        when(unavailableClock.available()).thenReturn(false);

        Map<String, NativeAlarmIntentCodec.Alarm> watchState = new LinkedHashMap<>();
        watchState.put(firingId, new NativeAlarmIntentCodec.Alarm(
                firingId, new AlarmValue(6, 0, 0, true, "Ringing"), true));
        List<NativeAlarmIntentCodec.Action> recordedActions = new ArrayList<>();
        int[] nextCreated = {0};
        CountDownLatch[] done = {null};

        AndroidAlarmSync.WatchAlarmClient fakeClient = new AndroidAlarmSync.WatchAlarmClient() {
            @Override public void bind(String p, UUID e) { }
            @Override public void current() { }
            @Override public NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request req) {
                recordedActions.add(req.action());
                switch (req.action()) {
                    case SEARCH -> {
                        var reply = new NativeAlarmIntentCodec.Reply(true, List.copyOf(watchState.values()), List.of());
                        if (done[0] != null && recordedActions.size() >= 2) done[0].countDown();
                        return reply;
                    }
                    case CREATE -> {
                        String id = nextCreated[0]++ == 0 ? alarm1 : alarm2;
                        var created = new NativeAlarmIntentCodec.Alarm(
                                id,
                                new AlarmValue(req.value().hour(), req.value().minute(), req.value().days(), true, req.value().label()),
                                false);
                        watchState.put(id, created);
                        return new NativeAlarmIntentCodec.Reply(true, List.of(created), List.of(id));
                    }
                    case ENABLE -> {
                        var old = watchState.get(req.target());
                        var v = old.value();
                        watchState.put(req.target(), new NativeAlarmIntentCodec.Alarm(
                                old.id(), new AlarmValue(v.hour(), v.minute(), v.days(), true, v.label()), false));
                        return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
                    }
                    case DISABLE -> {
                        var old = watchState.get(req.target());
                        var v = old.value();
                        watchState.put(req.target(), new NativeAlarmIntentCodec.Alarm(
                                old.id(), new AlarmValue(v.hour(), v.minute(), v.days(), false, v.label()), false));
                        return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
                    }
                    case TIME -> {
                        var old = watchState.get(req.target());
                        var v = old.value();
                        watchState.put(req.target(), new NativeAlarmIntentCodec.Alarm(
                                old.id(),
                                new AlarmValue(req.value().hour(), req.value().minute(), req.value().days(), v.enabled(), v.label()),
                                false));
                        return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
                    }
                    case LABEL -> {
                        var old = watchState.get(req.target());
                        var v = old.value();
                        watchState.put(req.target(), new NativeAlarmIntentCodec.Alarm(
                                old.id(),
                                new AlarmValue(v.hour(), v.minute(), v.days(), v.enabled(), req.value().label()),
                                false));
                        return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
                    }
                    case DELETE -> {
                        watchState.remove(req.target());
                        return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
                    }
                }
                throw new AssertionError();
            }
        };

        try (var sync = new AndroidAlarmSync(session, unavailableClock, fakeClient)) {
            // 1. Validation rejections
            assertFalse(sync.action("wrong-pair", epoch, "create", null, 7, 30, 0, true, "Wake"));
            assertFalse(sync.action(pair, UUID.randomUUID(), "create", null, 7, 30, 0, true, "Wake"));
            assertThrows(IllegalArgumentException.class,
                    () -> sync.action(pair, epoch, "bogus", alarm1, 7, 30, 0, true, ""));
            assertThrows(IllegalArgumentException.class,
                    () -> sync.action(pair, epoch, "enable", "bad-id", 0, 0, 0, true, ""));
            assertThrows(IllegalArgumentException.class,
                    () -> sync.action(pair, epoch, "create", null, 24, 0, 0, true, "Bad hour"));
            assertThrows(IllegalArgumentException.class,
                    () -> sync.action(pair, epoch, "create", null, 7, 60, 0, true, "Bad min"));
            assertThrows(IllegalArgumentException.class,
                    () -> sync.action(pair, epoch, "create", null, 7, 0, 128, true, "Bad days"));

            // 2. Create enabled alarm (SEARCH -> CREATE -> SEARCH)
            recordedActions.clear();
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "create", null, 7, 30, 0x1F, true, "Morning"));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertEquals(List.of(
                    NativeAlarmIntentCodec.Action.SEARCH,
                    NativeAlarmIntentCodec.Action.CREATE,
                    NativeAlarmIntentCodec.Action.SEARCH), recordedActions);
            assertTrue(watchState.get(alarm1).value().enabled());

            // 3. Create disabled alarm -> CREATE + immediate DISABLE
            recordedActions.clear();
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "create", null, 8, 15, 0, false, "OffAlarm"));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertEquals(List.of(
                    NativeAlarmIntentCodec.Action.SEARCH,
                    NativeAlarmIntentCodec.Action.CREATE,
                    NativeAlarmIntentCodec.Action.DISABLE,
                    NativeAlarmIntentCodec.Action.SEARCH), recordedActions);
            assertFalse(watchState.get(alarm2).value().enabled());

            // 4. Enable + Update + Disable + Delete
            recordedActions.clear();
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "enable", alarm2, 0, 0, 0, true, ""));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertTrue(watchState.get(alarm2).value().enabled());

            recordedActions.clear();
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "update", alarm2, 9, 45, 0x03, false, "Updated"));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertEquals(new AlarmValue(9, 45, 0x03, false, "Updated"), watchState.get(alarm2).value());

            recordedActions.clear();
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "delete", alarm2, 0, 0, 0, false, ""));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertFalse(watchState.containsKey(alarm2));

            // 5. Updating or deleting a firing alarm must be rejected without mutating it
            recordedActions.clear();
            assertTrue(sync.action(pair, epoch, "update", firingId, 10, 0, 0, true, "Nope"));
            assertTrue(sync.action(pair, epoch, "delete", firingId, 0, 0, 0, false, ""));
            // Queue a valid enable on alarm1 behind them as a barrier to await serial worker drain
            done[0] = new CountDownLatch(1);
            assertTrue(sync.action(pair, epoch, "disable", alarm1, 0, 0, 0, false, ""));
            assertTrue(done[0].await(3, TimeUnit.SECONDS));
            assertTrue("Firing alarm must not be deleted", watchState.containsKey(firingId));
            assertEquals("Ringing", watchState.get(firingId).value().label());
        }

        // 6. Pending ledger creation blocks direct actions
        var pendingLedger = new AlarmMirrorLedger(UUID.fromString(pair));
        pendingLedger.pending = new AlarmMirrorLedger.Pending(
                true, "1", "Bridge alarm " + UUID.randomUUID(), List.of());
        InMemorySharedPreferences pendingPrefs = new InMemorySharedPreferences();
        pendingPrefs.edit()
                .putString(pair + ".ledger", Base64.getEncoder().encodeToString(pendingLedger.encode()))
                .putBoolean(pair + ".pending", true)
                .commit();
        Context pendingCtx = mock(Context.class);
        when(pendingCtx.getSharedPreferences(anyString(), anyInt())).thenReturn(pendingPrefs);
        OperationalSessionAccess pendingSession = new OperationalSessionAccess() {
            @Override public Context context() { return pendingCtx; }
            @Override public Handler handler() { return handler; }
            @Override public Executor commands() { return Runnable::run; }
            @Override public boolean stopping() { return false; }
            @Override public boolean connected() { return true; }
            @Override public UUID epoch() { return epoch; }
            @Override public String pairing() { return pair; }
            @Override public BufferedWriter input() { return null; }
            @Override public BridgeIdentityStore identities() { return null; }
            @Override public void log(String line) { }
        };
        CountDownLatch searchSeen = new CountDownLatch(1);
        List<NativeAlarmIntentCodec.Action> pendingActions = new ArrayList<>();
        try (var pendingSync = new AndroidAlarmSync(pendingSession, unavailableClock, new AndroidAlarmSync.WatchAlarmClient() {
            @Override public void bind(String p, UUID e) { }
            @Override public void current() { }
            @Override public NativeAlarmIntentCodec.Reply watch(NativeAlarmIntentCodec.Request req) {
                pendingActions.add(req.action());
                if (req.action() == NativeAlarmIntentCodec.Action.SEARCH) searchSeen.countDown();
                return new NativeAlarmIntentCodec.Reply(true, List.of(), List.of());
            }
        })) {
            assertTrue(pendingSync.action(pair, epoch, "create", null, 7, 0, 0, true, "Blocked"));
            assertTrue(searchSeen.await(3, TimeUnit.SECONDS));
            Thread.sleep(50);
            assertEquals("Must not send CREATE while ledger.pending != null",
                    List.of(NativeAlarmIntentCodec.Action.SEARCH), pendingActions);
        }
    }
}
