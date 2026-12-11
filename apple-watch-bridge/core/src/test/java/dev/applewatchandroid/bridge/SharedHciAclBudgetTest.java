package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;

public class SharedHciAclBudgetTest {
    private static byte[] packet(int handle) { return new byte[]{(byte)handle,(byte)((handle>>8)|0x20),1,0,0}; }
    @Test public void separateLeBuffersPreserveAllClassicCapacityAndIsolateCompletions() {
        var budget=new SharedHciAclBudget(50,16);
        assertEquals(50,budget.advertisedPackets(ANDROID,false));assertEquals(0,budget.advertisedPackets(WATCH,false));
        assertEquals(12,budget.advertisedPackets(ANDROID,true));assertEquals(4,budget.advertisedPackets(WATCH,true));
        budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
        for(int i=0;i<50;i++)assertTrue(budget.claim(ANDROID,packet(1)));
        for(int i=0;i<12;i++)assertTrue(budget.claim(ANDROID,packet(2)));
        for(int i=0;i<4;i++)assertTrue(budget.claim(WATCH,packet(3)));
        assertFalse(budget.claim(ANDROID,packet(1)));assertFalse(budget.claim(ANDROID,packet(2)));assertFalse(budget.claim(WATCH,packet(3)));
        assertEquals(new SharedHciAclBudget.Completion(WATCH,4),budget.completed(3,4));
        assertFalse(budget.claim(ANDROID,packet(2)));assertTrue(budget.claim(WATCH,packet(3)));
        assertEquals(new SharedHciAclBudget.Completion(ANDROID,3),budget.completed(2,3));
        for(int i=0;i<3;i++)assertTrue(budget.claim(ANDROID,packet(2)));
        assertFalse(budget.claim(ANDROID,packet(2)));
    }
    @Test public void sharedControllerNeverOversubscribesDuringMixedDeviceTraffic() {
        var budget=new SharedHciAclBudget(12,0);var random=new Random(7);
        budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
        int[] sent=new int[4];
        for(int i=0;i<10000;i++) {
            int handle=1+random.nextInt(3);var client=handle==3?WATCH:ANDROID;
            if(random.nextBoolean()) {
                if(budget.claim(client,packet(handle)))sent[handle]++;
            } else {
                int count=random.nextInt(sent[handle]+1);
                assertEquals(new SharedHciAclBudget.Completion(client,count),budget.completed(handle,count));sent[handle]-=count;
            }
            assertTrue(sent[1]+sent[2]<=9);assertTrue(sent[3]<=3);assertTrue(sent[1]+sent[2]+sent[3]<=12);
        }
    }
    @Test public void ownershipAndDuplicateConnectionCannotLeakPacketCredits() {
        var budget=new SharedHciAclBudget(12,0);budget.connected(WATCH,1,true);
        for(int i=0;i<3;i++)assertTrue(budget.claim(WATCH,packet(1)));
        budget.connected(WATCH,1,true);assertFalse(budget.claim(WATCH,packet(1)));
        assertThrows(IllegalArgumentException.class,()->budget.connected(ANDROID,1,true));
        assertThrows(IllegalArgumentException.class,()->budget.claim(ANDROID,packet(1)));
        assertThrows(IllegalArgumentException.class,()->budget.claim(WATCH,new byte[]{1,0,2,0,0}));
        budget.disconnected(1);budget.connected(WATCH,1,true);assertTrue(budget.claim(WATCH,packet(1)));
        assertEquals(new SharedHciAclBudget.Completion(WATCH,1),budget.completed(1,10));
        assertEquals(new SharedHciAclBudget.Completion(ANDROID,3),budget.completed(700,3));
    }
    @Test public void recentlyDisconnectedHandlesMatchOnlyPriorOwnerAndClearOnReuse() {
        var budget=new SharedHciAclBudget(12,4);
        budget.connected(ANDROID,5,false);
        assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(5)));
        budget.disconnected(5);
        assertTrue(budget.isRecentlyDisconnected(ANDROID,packet(5)));
        assertFalse(budget.isRecentlyDisconnected(WATCH,packet(5)));
        assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(99)));
        assertThrows(IllegalArgumentException.class,()->budget.isRecentlyDisconnected(ANDROID,new byte[]{5,0,9,0,0}));
        budget.connected(WATCH,5,true);
        assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(5)));
        assertFalse(budget.isRecentlyDisconnected(WATCH,packet(5)));
    }
}
