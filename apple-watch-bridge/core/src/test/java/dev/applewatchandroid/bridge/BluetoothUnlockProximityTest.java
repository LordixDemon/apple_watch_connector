package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.util.UUID;
import org.junit.Test;

public class BluetoothUnlockProximityTest {
    private byte[] sample(int rssi,long at) { return ByteBuffer.allocate(9).put((byte)rssi).putLong(at).array(); }
    @Test public void requiresTwoFreshStrongSamplesFromThisAttempt() {
        var policy=new BluetoothUnlockProximity(1000);
        policy.receive(sample(-45,900),1000);assertFalse(policy.verified(1000));
        policy.receive(sample(-45,1050),1050);assertFalse(policy.verified(1050));
        policy.receive(sample(-55,1300),1300);assertTrue(policy.verified(1350));
        assertFalse(policy.verified(2050));
        policy.receive(sample(-85,1500),1500);assertFalse(policy.verified(1500));
        policy.receive(sample(-60,1650),1650);assertFalse(policy.verified(1650));
        policy.receive(sample(-45,1750),1750);assertFalse(policy.verified(1750));
        policy.receive(sample(-45,2000),2000);assertTrue(policy.verified(2000));
    }
    @Test public void duplicateFutureUnknownAndStaleSamplesCannotEstablishProximity() {
        var policy=new BluetoothUnlockProximity(1000);
        for(byte[] value:new byte[][]{sample(127,1100),sample(-30,1600),sample(-30,200)})policy.receive(value,1500);
        assertFalse(policy.verified(1500));
        policy.receive(sample(-45,1500),1500);policy.receive(sample(-45,1500),1500);
        assertFalse(policy.verified(1500));
        policy.receive(sample(-45,1550),1550);assertFalse(policy.verified(1550));
    }
    @Test public void slowGattSetupStillRequiresRecentSamplesWhenProofCompletes() {
        var policy=new BluetoothUnlockProximity(1000);
        policy.receive(sample(-45,1250),1250);policy.receive(sample(-45,1500),1500);
        assertFalse(policy.verified(9000));
        policy.receive(sample(-45,8750),9000);assertFalse(policy.verified(9000));
        policy.receive(sample(-45,9000),9000);assertTrue(policy.verified(9000));
        assertFalse(policy.verified(9750));
    }
    @Test public void controllerCompletionMustMatchTheWatchHandleAndStatus() {
        byte[] event={14,7,1,5,20,0,0x23,1,-45};
        assertArrayEquals(sample(-45,1000),BluetoothUnlockProximity.sample(event,0x123,1000));
        assertNull(BluetoothUnlockProximity.sample(event,0x124,1000));
        event[5]=1;assertNull(BluetoothUnlockProximity.sample(event,0x123,1000));
        event[5]=0;event[8]=127;assertNull(BluetoothUnlockProximity.sample(event,0x123,1000));
    }
    @Test public void proximitySamplingIsExplicitAndBoundToThePrivateConversation() {
        var id=UUID.randomUUID();var epoch=UUID.randomUUID();
        try(var input=new NativeNearbyGattProbeWire.Request(id,epoch,5000,new byte[]{7,1},true,true);
                var parsed=NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(input))) {
            assertTrue(parsed.conversation);assertTrue(parsed.proximity);assertEquals(id,parsed.id);assertEquals(epoch,parsed.epoch);
        }
        try(var input=new NativeNearbyGattProbeWire.Request(id,epoch,5000,new byte[]{7,1},true);
                var parsed=NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(input))) { assertFalse(parsed.proximity); }
        assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattProbeWire.Request(id,epoch,5000,new byte[]{7,1},false,true));
    }
}
