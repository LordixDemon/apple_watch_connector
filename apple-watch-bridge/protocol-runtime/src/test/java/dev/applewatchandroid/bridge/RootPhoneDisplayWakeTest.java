package dev.applewatchandroid.bridge;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class RootPhoneDisplayWakeTest {
    @After public void cleanup() { ProtocolHost.OPERATIONAL_REQUESTS.disconnect(); }
    private BridgeCommandCodec.Request accepted(long lifetime) {
        var epoch=ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();long now=BridgeClock.elapsedRealtime();
        var request=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,now+lifetime,WatchUnlockSession.WAKE_COMMAND);
        assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.accept(request,lifetime<0?now-100:now,()->true));
        return request;
    }
    @Test public void wakeIsConsumedOnceAndNeverClaimsAnUnlock() {
        var request=accepted(1400);var actions=new AtomicInteger();
        RootPhoneDisplayWake.execute(request,actions::incrementAndGet);
        RootPhoneDisplayWake.execute(request,actions::incrementAndGet);
        assertEquals(1,actions.get());assertFalse(ProtocolHost.OPERATIONAL_REQUESTS.canSend(request,BridgeClock.elapsedRealtime()));
    }
    @Test public void reconnectInvalidatesQueuedWake() {
        var request=accepted(1400);ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();var actions=new AtomicInteger();
        RootPhoneDisplayWake.execute(request,actions::incrementAndGet);assertEquals(0,actions.get());
    }
    @Test public void expiredGestureCannotWakePhone() {
        var request=accepted(-1);var actions=new AtomicInteger();
        RootPhoneDisplayWake.execute(request,actions::incrementAndGet);assertEquals(0,actions.get());
    }
    @Test public void ordinaryLongCommandDeadlineCannotAuthorizeWake() {
        var request=accepted(5000);var actions=new AtomicInteger();
        RootPhoneDisplayWake.execute(request,actions::incrementAndGet);assertEquals(0,actions.get());
    }
}
