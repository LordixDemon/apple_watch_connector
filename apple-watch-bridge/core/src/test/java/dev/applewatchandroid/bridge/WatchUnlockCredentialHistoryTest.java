package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import org.junit.Test;

public class WatchUnlockCredentialHistoryTest {
    @Test public void usesActualAuthenticationTimeWithoutExtendingItsAge() {
        var proof=WatchUnlockCredentialHistory.verify(1000,4000,100000,7,false,-1,-1);
        assertNotNull(proof);assertEquals(1000,proof.elapsed());assertEquals(97000,proof.wall());
    }
    @Test public void relockNeedsANewerPrimaryCredentialThanItsPersistedBarrier() {
        assertNull(WatchUnlockCredentialHistory.verify(999,2000,100000,7,true,7,1000));
        assertNull(WatchUnlockCredentialHistory.verify(1000,2000,100000,7,true,7,1000));
        assertNotNull(WatchUnlockCredentialHistory.verify(1001,2000,100000,7,true,7,1000));
    }
    @Test public void unknownOrFutureBarriersCannotBeSilentlyCleared() {
        assertNull(WatchUnlockCredentialHistory.verify(1001,2000,100000,7,true,-1,-1));
        assertNull(WatchUnlockCredentialHistory.verify(1001,2000,100000,7,true,8,1000));
        assertNull(WatchUnlockCredentialHistory.verify(1001,2000,100000,7,true,7,-1));
    }
    @Test public void previousBootBarrierStillRequiresPrimaryAuthenticationInThisBoot() {
        assertNotNull(WatchUnlockCredentialHistory.verify(1000,2000,100000,8,true,7,900000));
        assertNull(WatchUnlockCredentialHistory.verify(-1,2000,100000,8,true,7,900000));
    }
    @Test public void absentFutureExpiredAndInvalidClockEvidenceCannotAuthorize() {
        for(long at:new long[]{-1,0,10001})assertNull(WatchUnlockCredentialHistory.verify(at,10000,100000,7,false,-1,-1));
        assertNull(WatchUnlockCredentialHistory.verify(1,1+WatchUnlockCredentialHistory.LIFETIME_MS,100000000,7,false,-1,-1));
        assertNull(WatchUnlockCredentialHistory.verify(1000,2000,100000,-1,false,-1,-1));
        assertNull(WatchUnlockCredentialHistory.verify(1000,2000,999,7,false,-1,-1));
    }
}
