package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockDiagnosticReplyTest {
    private final UUID session=UUID.randomUUID();
    private final byte[] token=new byte[64];
    private byte[] nearby(byte[] data) { byte[] wire=new byte[data.length+1];wire[0]=7;System.arraycopy(data,0,wire,1,data.length);return wire; }
    private byte[] error(byte[] payload) { return nearby(new AppleKeychainWire().number(1,1).data(3,payload).number(4,309).bytes()); }
    @Test public void authenticatesTheEnvelopeAndReportsOnlyNativeMetadata() {
        byte[] payload=new AppleKeychainWire().number(1,4).data(4,new byte[36]).bytes();
        byte[] wire=nearby(NativeAutoUnlockBluetoothEnvelope.seal(session,302,payload,token,new SecureRandom()));
        var metadata=NativeAutoUnlockDiagnosticReply.inspect(wire,session,token);
        assertTrue(metadata.envelopeAuthenticated());assertEquals(302,metadata.type());assertEquals(4,metadata.version());
        assertEquals(36,metadata.keyBytes());assertEquals(-1,metadata.error());
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockDiagnosticReply.inspect(wire,UUID.randomUUID(),token));
    }
    @Test public void nativeClearDecryptionErrorIsNeverAnAuthenticatedReply() {
        byte[] wire=error(new AppleKeychainWire().number(1,1).number(2,120).bytes());
        var metadata=NativeAutoUnlockDiagnosticReply.inspect(wire,session,token);
        assertFalse(metadata.envelopeAuthenticated());assertEquals(309,metadata.type());assertEquals(120,metadata.error());
        // Unbound error diagnostics are deliberately distinguishable from an exact-session cryptographic proof.
        assertFalse(NativeAutoUnlockDiagnosticReply.inspect(wire,UUID.randomUUID(),token).envelopeAuthenticated());
    }
    @Test public void watchInitialReplyUsesType301ForBothKeyDataAndNativeRejection() {
        byte[] rejected=nearby(NativeAutoUnlockBluetoothEnvelope.seal(session,301,
                new AppleKeychainWire().number(1,4).number(5,114).bytes(),token,new SecureRandom()));
        var error=NativeAutoUnlockDiagnosticReply.inspect(rejected,session,token);
        assertTrue(error.envelopeAuthenticated());assertEquals(301,error.type());assertEquals(114,error.error());
        assertEquals(-1,error.keyBytes());
        byte[] accepted=nearby(NativeAutoUnlockBluetoothEnvelope.seal(session,301,
                new AppleKeychainWire().number(1,4).data(4,new byte[36]).bytes(),token,new SecureRandom()));
        var key=NativeAutoUnlockDiagnosticReply.inspect(accepted,session,token);
        assertEquals(36,key.keyBytes());assertEquals(-1,key.error());
    }
    @Test public void noPlainAuthenticationFallbackForTamperedCiphertextOrMalformedErrors() {
        byte[] wire=nearby(NativeAutoUnlockBluetoothEnvelope.seal(session,302,new byte[]{8,4},token,new SecureRandom()));
        wire[8]^=1;
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockDiagnosticReply.inspect(wire,session,token));
        for(byte[] invalid:new byte[][]{
                nearby(NativeAutoUnlockEnvelope.encode(session,302,new byte[]{8,4})),
                error(new AppleKeychainWire().number(1,1).number(2,120).number(2,120).bytes()),
                error(new AppleKeychainWire().number(1,1).number(2,65536).bytes()),
                error(new AppleKeychainWire().number(1,2).number(2,120).bytes()),
                new byte[]{2,1},new byte[4097]}) {
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockDiagnosticReply.inspect(invalid,session,token));
        }
    }
}
