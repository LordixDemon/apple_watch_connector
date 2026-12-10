package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockCompletionTest {
    @Test public void nativePhoneRelockArrivesOnContinuityAuthRatherThanKeyCatalog() {
        assertTrue(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC,110,false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativeAutoUnlockWire.KEY_TOPIC,110,false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC,4,false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC,110,true));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(null,110,false));
    }
    private final UUID session=UUID.randomUUID();
    private final byte[] token=new byte[64];
    private byte[] ack(UUID id,int type,byte[] payload) {
        byte[] wire=NativeAutoUnlockBluetoothEnvelope.seal(id,type,payload,token,new SecureRandom());
        byte[] frame=new byte[wire.length+1];frame[0]=7;System.arraycopy(wire,0,frame,1,wire.length);return frame;
    }
    @Test public void usesNativeType10AndTheWatchConfirmationFieldNumbers() {
        byte[] frame=NativeAutoUnlockCompletion.confirmation(session,token,new SecureRandom());
        try(var message=NativeAutoUnlockBluetoothEnvelope.open(Arrays.copyOfRange(frame,1,frame.length),session,token)) {
            assertEquals(10,message.type());assertArrayEquals(new byte[]{8,1,24,1,32,1,40,0},message.payload());
        }
    }
    @Test public void onlyAnAuthenticatedSuccessfulAckForThisSessionConfirmsDelivery() {
        assertTrue(NativeAutoUnlockCompletion.acknowledgement(ack(session,11,new byte[]{8,1,16,1}),session,token));
        assertFalse(NativeAutoUnlockCompletion.acknowledgement(ack(session,11,new byte[]{8,1,16,0}),session,token));
        for(byte[] frame:new byte[][]{ack(UUID.randomUUID(),11,new byte[]{8,1,16,1}),ack(session,9,new byte[]{8,1,16,1}),
                ack(session,11,new byte[]{8,1,16,1,24,1}),ack(session,11,new byte[]{8,1,16,1,16,1})})
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockCompletion.acknowledgement(frame,session,token));
        byte[] changed=ack(session,11,new byte[]{8,1,16,1});changed[changed.length-1]^=1;
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockCompletion.acknowledgement(changed,session,token));
    }
    @Test public void relockRequiresTheNativeVersionOneBody() {
        assertTrue(NativeAutoUnlockCompletion.relock(new byte[]{8,1}));
        assertFalse(NativeAutoUnlockCompletion.relock(new byte[]{8,1,8,1}));
        assertFalse(NativeAutoUnlockCompletion.relock(new byte[]{8,2}));assertFalse(NativeAutoUnlockCompletion.relock(null));
    }
}
