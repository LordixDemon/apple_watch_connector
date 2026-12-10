package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockEnrollmentExchangeTest {
    private final UUID session=UUID.randomUUID();
    private final Map<String, byte[]> vector = SyntheticUnlockFixtures.pairing(false);
    private byte[] bytes(String key) { return vector.get(key).clone(); }
    private NativeAutoUnlockEnrollmentExchange exchange() {
        return new NativeAutoUnlockEnrollmentExchange(session,bytes("signingSeed"),bytes("peerRecord"),bytes("secret"),
                SyntheticUnlockFixtures.fixedRandom(bytes("ephemeralPrivate")));
    }
    private byte[] setup(byte[] extension) {
        return NativeAutoUnlockKeyTransfer.sessionPacket(session,append(new AppleKeychainWire().number(1,3)
                .data(3,bytes("firstPacket")).number(8,3).bytes(),extension));
    }
    private byte[] last(byte[] packet,int error) {
        return NativeAutoUnlockKeyTransfer.sessionPacket(session,new AppleKeychainWire().number(1,1).number(3,error).data(4,packet).bytes());
    }

    @Test public void nativeWrappersCompleteTheSyntheticTranscriptAndReturnItsRangingToken() {
        try(var exchange=exchange()) {
            byte[] response=exchange.response(setup(new byte[0]));NativeAutoUnlockEnrollmentExchange.requireStep(session,response);
            byte[] body=NativeAutoUnlockKeyTransfer.sessionPayload(response,session);var fields=AppleKeychainWire.fields(body);
            try {
                assertEquals(0,AppleKeychainWire.number(fields,2));assertArrayEquals(bytes("response"),AppleKeychainWire.data(fields,3));
                assertArrayEquals(bytes("secret"),exchange.secret());
                String command=NativeAutoUnlockWire.pairingStep(session,response);
                assertTrue(OperationalCommandPolicy.isAllowed(command));assertArrayEquals(response,NativeAutoUnlockWire.pairingStep(command));
                assertFalse(OperationalCommandPolicy.isAllowed(command+"\nSTOP"));
            }finally { Arrays.fill(body,(byte)0);IdsMessageProtectionIdentity.wipeValues(fields); }
            byte[] token=exchange.finish(last(bytes("finalPacket"),0));
            try { assertArrayEquals(bytes("sessionToken"),token); }finally { Arrays.fill(token,(byte)0); }
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last(bytes("finalPacket"),0)));
        }
    }
    @Test public void nativeErrorsHashMismatchAndChangedPeerRecordNeverProduceAPairingStep() {
        for(byte[] extension:new byte[][]{
                new AppleKeychainWire().number(5,125).bytes(),new AppleKeychainWire().number(6,1).bytes(),
                new AppleKeychainWire().number(8,2).bytes(),new AppleKeychainWire().number(99,1).bytes(),
                new AppleKeychainWire().data(4,new byte[73]).bytes()}) {
            try(var exchange=exchange()) {
                assertThrows(IllegalArgumentException.class,()->exchange.response(setup(extension)));
                assertThrows(IllegalArgumentException.class,exchange::secret);
            }
        }
    }
    @Test public void anotherSessionOrOutOfOrderResponseConsumesTheExchange() {
        try(var exchange=exchange()) {
            byte[] wrong=NativeAutoUnlockKeyTransfer.sessionPacket(UUID.randomUUID(),new AppleKeychainWire().number(1,3).data(3,bytes("firstPacket")).bytes());
            assertThrows(IllegalArgumentException.class,()->exchange.response(wrong));
            assertThrows(IllegalArgumentException.class,()->exchange.response(setup(new byte[0])));
        }
        try(var exchange=exchange()) {
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last(bytes("finalPacket"),0)));
        }
    }
    @Test public void rejectedFinalOrChangedSignatureCannotReleaseRangingKey() {
        for(boolean nativeError:new boolean[]{true,false})try(var exchange=exchange()) {
            exchange.response(setup(new byte[0]));byte[] packet=bytes("finalPacket");if(!nativeError)packet[4]^=1;
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last(packet,nativeError?102:0)));
            assertThrows(IllegalArgumentException.class,exchange::secret);
        }
    }
    @Test public void finalTokenUsesNativeFieldFourAndStepGateCannotCarryOtherMessages() {
        try(var exchange=exchange()) {
            byte[] step=exchange.response(setup(new byte[0]));
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockEnrollmentExchange.requireStep(UUID.randomUUID(),step));
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockEnrollmentExchange.requireStep(session,setup(new byte[0])));
            byte[] wrong=NativeAutoUnlockKeyTransfer.sessionPacket(session,new AppleKeychainWire().data(3,bytes("finalPacket")).bytes());
            assertThrows(IllegalArgumentException.class,()->exchange.finish(wrong));
        }
    }
    @Test public void invalidSecretAndClosedExchangeNeverProducePackets() {
        assertThrows(IllegalArgumentException.class,()->new NativeAutoUnlockEnrollmentExchange(session,bytes("signingSeed"),bytes("peerRecord"),new byte[31],new SecureRandom()));
        var exchange=exchange();exchange.close();exchange.close();
        assertThrows(IllegalArgumentException.class,()->exchange.response(setup(new byte[0])));
        assertThrows(IllegalArgumentException.class,exchange::secret);
    }
    private static byte[] append(byte[] a,byte[] b) { byte[] out=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,out,a.length,b.length);return out; }
}
