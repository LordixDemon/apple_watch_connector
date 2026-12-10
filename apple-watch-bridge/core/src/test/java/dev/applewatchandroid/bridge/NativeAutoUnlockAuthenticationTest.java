package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import org.junit.Test;

/** Native escrow-mode transcript uses discarded synthetic keys, never the Watch's vault. */
public class NativeAutoUnlockAuthenticationTest {
    private final Map<String, byte[]> vector = SyntheticUnlockFixtures.authentication();
    private byte[] bytes(String key) { return vector.get(key).clone(); }
    private NativeAutoUnlockStsSession exchange() {
        return new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,bytes("signingSeed"),bytes("peerRecord"),new SecureRandom() {
            @Override public void nextBytes(byte[] out) { byte[] fixed=bytes("ephemeralPrivate");assertEquals(32,out.length);System.arraycopy(fixed,0,out,0,32); }
        });
    }
    private void respond(NativeAutoUnlockStsSession exchange) {
        assertArrayEquals(bytes("response"),exchange.respond(bytes("firstPacket"),bytes("secret")));
    }
    @Test public void verifiesTheNativeWatchRoleSignatureAndSavedSecretBeforeReleasingTheSessionToken() {
        try(var exchange=exchange()) {
            respond(exchange);byte[] token=exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret"));
            try { assertArrayEquals(bytes("sessionToken"),token); }finally { Arrays.fill(token,(byte)0); }
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret")));
        }
    }
    @Test public void validSignatureWithoutTheCorrectSavedSecretCannotCompleteAuthentication() {
        try(var exchange=exchange()) {
            respond(exchange);byte[] wrong=bytes("previousSecret");wrong[0]^=1;
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),wrong));
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret")));
        }
    }
    @Test public void changedSignatureSecretCiphertextAndTruncatedPacketsConsumeTheAttempt() {
        for(int offset:new int[]{0,1,2,3,4,67,68,69,70,101})try(var exchange=exchange()) {
            respond(exchange);byte[] packet=bytes("finalPacket");packet[offset]^=1;
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(packet,bytes("previousSecret")));
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret")));
        }
        for(int length:new int[]{0,68,101,103})try(var exchange=exchange()) {
            respond(exchange);byte[] packet=Arrays.copyOf(bytes("finalPacket"),length);
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(packet,bytes("previousSecret")));
        }
    }
    @Test public void pairingAndAuthenticationPacketsCannotSubstituteForEachOther() {
        try(var exchange=exchange()) {
            respond(exchange);assertThrows(IllegalArgumentException.class,()->exchange.finishResponder(bytes("finalPacket")));
        }
        byte[] pairing=Arrays.copyOf(bytes("finalPacket"),68);pairing[1]=0x42;
        try(var exchange=exchange()) {
            respond(exchange);assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(pairing,bytes("previousSecret")));
        }
        for(byte[] secret:new byte[][]{null,new byte[31],new byte[33]})try(var exchange=exchange()) {
            respond(exchange);assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),secret));
        }
    }
    @Test public void aPreviousSessionsProofCannotCompleteANewEphemeralExchange() {
        try(var exchange=new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                bytes("signingSeed"),bytes("peerRecord"),new SecureRandom())) {
            exchange.respond(bytes("firstPacket"),bytes("secret"));
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret")));
        }
        try(var exchange=exchange()) {
            assertThrows(IllegalArgumentException.class,()->exchange.finishAuthentication(bytes("finalPacket"),bytes("previousSecret")));
        }
    }
}
