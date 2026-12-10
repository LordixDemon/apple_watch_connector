package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockBluetoothEnvelopeTest {
    private final UUID session = UUID.randomUUID();
    private final byte[] token = SyntheticUnlockFixtures.randomBytes(64);
    private final byte[] nonce = SyntheticUnlockFixtures.randomBytes(12);
    private final byte[] plaintext = SyntheticUnlockFixtures.envelope(session, 12, new byte[]{8, 1});
    private final byte[] expectedWire = SyntheticUnlockFixtures.bluetoothWire(plaintext, token, nonce);

    private SecureRandom fixedNonce() { return SyntheticUnlockFixtures.fixedRandom(nonce); }

    @Test public void matchesNativeSha512HkdfAndChaCha20Poly1305Exactly() {
        byte[] wire=NativeAutoUnlockBluetoothEnvelope.seal(session,12,new byte[]{8,1},token,fixedNonce());
        assertArrayEquals(expectedWire,wire);
        try(var message=NativeAutoUnlockBluetoothEnvelope.open(wire,session,token)) {
            assertEquals(12,message.type());assertArrayEquals(new byte[]{8,1},message.payload());
        }
        assertArrayEquals(plaintext,NativeAutoUnlockEnvelope.encode(session,12,new byte[]{8,1}));
    }
    @Test public void alteredNonceTagOrCiphertextCannotExposeAPlaintextMessage() {
        for(int field:new int[]{9,10,11}) {
            var fields=AppleKeychainWire.fields(expectedWire);AppleKeychainWire.data(fields,field)[0]^=1;
            byte[] wire=new AppleKeychainWire().number(1,2).data(9,AppleKeychainWire.data(fields,9))
                    .data(10,AppleKeychainWire.data(fields,10)).data(11,AppleKeychainWire.data(fields,11)).bytes();
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.open(wire,session,token));
        }
    }
    @Test public void anotherPairOrSessionCannotReadTheEnvelope() {
        byte[] key=token.clone();key[0]^=1;
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.open(expectedWire,session,key));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.open(expectedWire,UUID.randomUUID(),token));
    }
    @Test public void rejectsPlaintextDuplicateFieldsUnknownVariantsAndInvalidBounds() {
        byte[] wire=expectedWire;
        byte[] wrongVersion=wire.clone();wrongVersion[1]=1;
        for(byte[] rejected:new byte[][]{plaintext,new byte[0],new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD+129],
                wrongVersion,append(wire,new byte[]{8,1}),append(wire,new byte[]{0x30,1}),Arrays.copyOf(wire,wire.length-1)}) {
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.open(rejected,session,token));
        }
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.seal(session,12,new byte[0],new byte[63],fixedNonce()));
    }
    @Test public void framesUseTheNativeTypeAnd24BitLengthWithBoundedPayloads() {
        byte[] wire=expectedWire,frame=NativeAutoUnlockBluetoothEnvelope.frame(wire);
        assertEquals(3,frame[0]);assertEquals(wire.length,((frame[1]&255)<<16)|((frame[2]&255)<<8)|(frame[3]&255));
        assertArrayEquals(wire,Arrays.copyOfRange(frame,4,frame.length));
        byte[] large=NativeAutoUnlockBluetoothEnvelope.frame(new byte[65536]);assertEquals(1,large[1]);assertEquals(0,large[2]);assertEquals(0,large[3]);
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.frame(new byte[0]));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockBluetoothEnvelope.frame(new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD+129]));
    }
    private static byte[] append(byte[] a,byte[] b) { byte[] out=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,out,a.length,b.length);return out; }
}
