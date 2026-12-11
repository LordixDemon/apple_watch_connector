package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockAuthenticationExchangeTest {
    private final UUID session=UUID.randomUUID();
    private final Map<String, byte[]> vector = SyntheticUnlockFixtures.authentication();
    private final byte[] transport = SyntheticUnlockFixtures.randomBytes(64);
    private final byte[] nonce = SyntheticUnlockFixtures.randomBytes(12);
    private byte[] bytes(String name) { return vector.get(name).clone(); }
    private NativeAutoUnlockAuthenticationExchange exchange() {
        return exchange(bytes("previousSecret"));
    }
    private NativeAutoUnlockAuthenticationExchange exchange(byte[] storedSecret) {
        return exchange(storedSecret,null);
    }
    private NativeAutoUnlockAuthenticationExchange exchange(byte[] storedSecret,byte[] previousSecret) {
        return new NativeAutoUnlockAuthenticationExchange(session,bytes("signingSeed"),bytes("peerRecord"),
                storedSecret,previousSecret,transport,new SecureRandom() {
                    private int count;
                    @Override public void nextBytes(byte[] data) {
                        if(data.length==12) { System.arraycopy(nonce,0,data,0,data.length);return; }
                        byte[] value=bytes(count++==0?"ephemeralPrivate":"secret");
                        assertEquals(value.length,data.length);System.arraycopy(value,0,data,0,data.length);
                    }
                });
    }
    @Test public void lostConfirmationFallbackStillRequiresTheFreshNativeSignatureAndSecret() {
        byte[] newer=bytes("secret");
        try(var exchange=exchange(newer,bytes("previousSecret"))) {
            exchange.response(initial());byte[][] old={null},next={null},borrowed={null};
            var proof=exchange.finish(last(),key->{ },(previous,replacement)-> {
                old[0]=previous.clone();next[0]=replacement.clone();borrowed[0]=replacement;
            });
            assertTrue(proof.peerSignatureVerified());assertArrayEquals(bytes("previousSecret"),old[0]);
            assertArrayEquals(bytes("secret"),next[0]);assertArrayEquals(new byte[32],borrowed[0]);
        }
        byte[] wrong=bytes("previousSecret");wrong[0]^=1;int[] calls={0};
        try(var exchange=exchange(newer,wrong)) {
            exchange.response(initial());assertThrows(IllegalArgumentException.class,
                    ()->exchange.finish(last(),key->{ },(previous,replacement)->calls[0]++));
            assertEquals(0,calls[0]);
        }
    }
    @Test public void nativeRejectionNeverReleasesASecretUpdate() {
        int[] calls={0};
        try(var exchange=exchange()) {
            exchange.response(initial());
            var proof=exchange.finish(frame(session,9,new AppleKeychainWire().number(1,2).number(4,215).bytes()),
                    key->{ },(previous,replacement)->calls[0]++);
            assertFalse(proof.peerSignatureVerified());assertEquals(0,calls[0]);
        }
    }
    private byte[] frame(UUID id,int type,byte[] body) {
        byte[] wire=NativeAutoUnlockBluetoothEnvelope.seal(id,type,body,transport,new SecureRandom());
        byte[] data=new byte[wire.length+1];data[0]=7;System.arraycopy(wire,0,data,1,wire.length);return data;
    }
    private byte[] initial() { return frame(session,301,new AppleKeychainWire().number(1,3).data(4,bytes("firstPacket")).bytes()); }
    private byte[] last() { return frame(session,9,new AppleKeychainWire().number(1,2).data(3,bytes("finalPacket")).bytes()); }
    @Test public void responseUsesTheNativeV2Type8AndMatchesTheSyntheticTranscript() {
        try(var exchange=exchange()) {
            byte[] nearby=exchange.response(initial());
            try(var message=NativeAutoUnlockBluetoothEnvelope.open(Arrays.copyOfRange(nearby,1,nearby.length),session,transport)) {
                assertEquals(8,message.type());var fields=AppleKeychainWire.fields(message.payload());
                try {
                    assertEquals(java.util.Set.of(1,3),fields.keySet());assertEquals(2,AppleKeychainWire.number(fields,1));
                    assertArrayEquals(bytes("response"),AppleKeychainWire.data(fields,3));
                }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }
            var proof=exchange.finish(last());assertTrue(proof.peerSignatureVerified());assertEquals(0,proof.nativeError());
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last()));
            assertThrows(IllegalArgumentException.class,()->exchange.response(initial()));
        }
    }
    @Test public void outerSessionTamperingAndUnauthenticatedRepliesCannotAdvanceTheExchange() {
        for(byte[] invalid:new byte[][]{new byte[]{7,8,1},frame(UUID.randomUUID(),301,
                new AppleKeychainWire().number(1,3).data(4,bytes("firstPacket")).bytes()),
                frame(session,9,new AppleKeychainWire().number(1,2).data(3,bytes("firstPacket")).bytes()),
                frame(session,301,new AppleKeychainWire().number(1,4).data(4,bytes("firstPacket")).bytes())})
            try(var exchange=exchange()) {
                assertThrows(IllegalArgumentException.class,()->exchange.response(invalid));
                assertThrows(IllegalArgumentException.class,()->exchange.response(initial()));
            }
        try(var exchange=exchange()) {
            exchange.response(initial());byte[] altered=last();altered[altered.length-2]^=1;
            assertThrows(IllegalArgumentException.class,()->exchange.finish(altered));
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last()));
        }
    }
    @Test public void nativeErrorsAndWrongSavedSecretCannotBecomeProofs() {
        try(var exchange=exchange()) {
            exchange.response(initial());var proof=exchange.finish(frame(session,9,new AppleKeychainWire().number(1,2).number(4,215).bytes()));
            assertFalse(proof.peerSignatureVerified());assertEquals(215,proof.nativeError());
        }
        byte[] wrong=bytes("previousSecret");wrong[0]^=1;
        try(var exchange=exchange(wrong)) {
            exchange.response(initial());assertThrows(IllegalArgumentException.class,()->exchange.finish(last()));
        }
    }
    @Test public void onlyVerifiedFinalProofDeliversTheNativePerAttemptRadioKeyAndWipesItsBorrowedView() {
        byte[][] borrowed={null},copied={null};int[] calls={0};
        try(var exchange=exchange()) {
            exchange.response(initial());
            var proof=exchange.finish(last(),key->{calls[0]++;borrowed[0]=key;copied[0]=key.clone();});
            assertTrue(proof.peerSignatureVerified());assertEquals(1,calls[0]);
            assertArrayEquals(bytes("sessionToken"),copied[0]);
            assertArrayEquals(new byte[64],borrowed[0]);
            assertFalse(Arrays.equals(transport,copied[0]));
        }
        calls[0]=0;
        try(var exchange=exchange()) {
            exchange.response(initial());
            var proof=exchange.finish(frame(session,9,new AppleKeychainWire().number(1,2).number(4,215).bytes()),key->calls[0]++);
            assertFalse(proof.peerSignatureVerified());assertEquals(0,calls[0]);
        }
        byte[] wrong=bytes("previousSecret");wrong[0]^=1;
        try(var exchange=exchange(wrong)) {
            exchange.response(initial());
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last(),key->calls[0]++));
            assertEquals(0,calls[0]);
        }
    }
    @Test public void failingRadioConsumerStillWipesTheEphemeralKeyAndConsumesTheAuthentication() {
        byte[][] borrowed={null};
        try(var exchange=exchange()) {
            exchange.response(initial());
            assertThrows(IllegalStateException.class,()->exchange.finish(last(),key->{borrowed[0]=key;throw new IllegalStateException();}));
            assertArrayEquals(new byte[64],borrowed[0]);
            assertThrows(IllegalArgumentException.class,()->exchange.finish(last()));
        }
    }
}
