package dev.applewatchandroid.bridge;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;

public class SharedHciEventRouterTest {
    private static final byte[] TARGET={1,2,3,4,5,(byte)0xc0};
    private static byte[] connection(int handle,int role,int sub) {
        byte[] event=new byte[sub==1?21:33];event[0]=0x3e;event[1]=(byte)(event.length-2);event[2]=(byte)sub;
        event[4]=(byte)handle;event[5]=(byte)(handle>>8);event[6]=(byte)role;event[7]=3;
        for(int i=8;i<event.length;i++)event[i]=(byte)(i+1);
        return event;
    }
    private static byte[] acl(int handle) { return new byte[]{(byte)handle,(byte)((handle>>8)|0x20),1,0,7}; }
    @Test public void androidPeripheralCannotStealPendingWatchConnectionAndWatchEventIsNormalized() {
        var budget=new SharedHciAclBudget(50,16);var router=new SharedHciEventRouter(budget);
        router.initiating(WATCH,1,TARGET);
        assertEquals(ANDROID,router.event(connection(1,1,0x0a)).get(0).client());assertTrue(router.initiating());
        byte[] enhanced=connection(2,0,0x0a);var delivery=router.event(enhanced).get(0);
        assertEquals(WATCH,delivery.client());assertFalse(router.initiating());
        HciCodec.LeConnectionComplete parsed=HciCodec.parseLeConnectionComplete(delivery.bytes());
        assertNotNull(parsed);assertEquals(2,parsed.connectionHandle);assertEquals(1,parsed.peerAddressType);assertArrayEquals(TARGET,parsed.peerAddress);
        assertArrayEquals(Arrays.copyOfRange(enhanced,26,33),Arrays.copyOfRange(delivery.bytes(),14,21));
        assertEquals(ANDROID,router.acl(acl(1)).get(0).client());assertEquals(WATCH,router.acl(acl(2)).get(0).client());
        assertEquals(WATCH,budget.client(2));assertEquals(ANDROID,budget.client(1));
    }
    @Test public void mixedCompletedPacketVectorReturnsOnlyEachStacksOwnHandlesAndCredits() {
        var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);
        budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
        for(int i=0;i<3;i++) { assertTrue(budget.claim(ANDROID,acl(1)));assertTrue(budget.claim(ANDROID,acl(2)));assertTrue(budget.claim(WATCH,acl(3))); }
        var result=router.event(new byte[]{0x13,13,3,3,0,2,0,1,0,1,0,2,0,3,0});
        assertEquals(2,result.size());assertEquals(ANDROID,result.get(0).client());assertEquals(WATCH,result.get(1).client());
        assertArrayEquals(new byte[]{0x13,9,2,1,0,1,0,2,0,3,0},result.get(0).bytes());
        assertArrayEquals(new byte[]{0x13,5,1,3,0,2,0},result.get(1).bytes());
        assertTrue(budget.claim(WATCH,acl(3)));assertTrue(budget.claim(WATCH,acl(3)));assertFalse(budget.claim(WATCH,acl(3)));
    }
    @Test public void watchEncryptionAndDisconnectAreNotExposedToAndroid() {
        var budget=new SharedHciAclBudget(50,8);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,0x123,true);
        for(byte[] event:new byte[][]{{8,4,0,0x23,1,1},{0x30,3,0,0x23,1},{0x3e,13,5,0x23,1,0,0,0,0,0,0,0,0,0,0}})
            assertEquals(WATCH,router.event(event).get(0).client());
        assertEquals(WATCH,router.event(new byte[]{5,4,0,0x23,1,0x13}).get(0).client());assertNull(budget.client(0x123));
        assertEquals(ANDROID,router.event(new byte[]{8,4,0,0x23,1,1}).get(0).client());
    }
    @Test public void extendedScanFeedsExistingWatchAdvertisementParserWithoutChangingAndroidReport() {
        var router=new SharedHciEventRouter(new SharedHciAclBudget(50,8));byte[] extended=new byte[31];
        extended[0]=0x3e;extended[1]=29;extended[2]=0x0d;extended[3]=1;extended[4]=0x13;extended[6]=1;
        System.arraycopy(TARGET,0,extended,7,6);extended[17]=-45;extended[27]=3;extended[28]=2;extended[29]=1;extended[30]=6;
        var result=router.event(extended);assertEquals(2,result.size());assertArrayEquals(extended,result.get(0).bytes());
        var reports=HciCodec.parseLegacyAdvertisingReports(result.get(1).bytes());assertEquals(1,reports.size());
        var report=reports.get(0);assertArrayEquals(TARGET,report.address);assertEquals(0,report.eventType);assertEquals(-45,report.rssi);
        assertArrayEquals(new byte[]{2,1,6},report.data);
        extended[4]=0x33;assertEquals(1,router.event(extended).size()); // Incomplete data is not synthesized as a complete advertisement.
    }
    @Test public void malformedVectorsDoNotConsumeCreditsAndFailedConnectionsReleaseInitiation() {
        var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
        for(int i=0;i<3;i++)assertTrue(budget.claim(WATCH,acl(1)));
        assertThrows(IllegalArgumentException.class,()->router.event(new byte[]{0x13,5,2,1,0,3,0}));
        assertFalse(budget.claim(WATCH,acl(1)));
        router.initiating(WATCH,1,TARGET);assertThrows(IllegalStateException.class,()->router.initiating(ANDROID,1,TARGET));
        var failure=router.event(new byte[]{0x3e,2,0x0a,0x3e}).get(0);assertEquals(WATCH,failure.client());assertFalse(router.initiating());
        assertEquals(0x3e,HciCodec.parseLeConnectionComplete(failure.bytes()).status);
    }
    @Test public void scoOwnershipDoesNotConsumeAclCreditsAndIsClearedOnDisconnect() {
        var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
        for(int n=0;n<3;n++)assertTrue(budget.claim(WATCH,acl(1)));
        byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[3]=2;audio[4]=1;audio[11]=2;
        assertEquals(ANDROID,router.event(audio).get(0).client());assertEquals(ANDROID,router.client(0x102));assertNull(budget.client(0x102));
        assertArrayEquals(new byte[]{0x13,5,1,2,1,4,0},router.event(new byte[]{0x13,5,1,2,1,4,0}).get(0).bytes());
        assertFalse(budget.claim(WATCH,acl(1))); // SCO completions cannot return Watch ACL credits.
        router.event(new byte[]{5,4,0,2,1,0x13});assertNull(router.client(0x102));
        budget.connected(WATCH,0x102,true);assertEquals(WATCH,router.client(0x102));
    }
    @Test public void failedOrConflictingSynchronousConnectionsCannotClaimWatchHandles() {
        var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
        byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[2]=0x1f;audio[3]=2;
        assertEquals(ANDROID,router.event(audio).get(0).client());assertNull(router.client(2));
        audio[2]=0;audio[3]=1;assertThrows(IllegalArgumentException.class,()->router.event(audio));
        assertEquals(WATCH,router.client(1));
    }

}
