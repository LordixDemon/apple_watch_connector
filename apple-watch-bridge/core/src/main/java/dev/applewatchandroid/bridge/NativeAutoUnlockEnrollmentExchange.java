package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/** Native setup 102 -> 103 -> 104, bound to one paired Watch and enrollment UUID. */
final class NativeAutoUnlockEnrollmentExchange implements AutoCloseable {
    private final UUID session;
    private final NativeAutoUnlockStsSession sts;
    private byte[] peer,secret;
    private int state;

    NativeAutoUnlockEnrollmentExchange(UUID session,byte[] seed,byte[] peer,byte[] secret,SecureRandom random) {
        if(session==null || session.version()!=4 || session.variant()!=2 || secret==null || secret.length!=32)throw invalid();
        this.session=session;this.peer=peer.clone();this.secret=secret.clone();
        sts=new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,seed,peer,random);
    }

    byte[] response(byte[] setup) {
        byte[] inner=null,packet=null,body=null;
        try {
            if(state!=0)throw invalid();
            inner=NativeAutoUnlockKeyTransfer.sessionPayload(setup,session);
            var fields=AppleKeychainWire.fields(inner);
            try {
                if(!Set.of(1,2,3,4,5,6,7,8,9,10).containsAll(fields.keySet()))throw invalid();
                long version=AppleKeychainWire.number(fields,1);
                if(version!=1 && version!=3)throw invalid();
                for(int f:new int[]{5,6})if(fields.containsKey(f) && AppleKeychainWire.number(fields,f)!=0)throw invalid();
                if(fields.containsKey(4) && !java.security.MessageDigest.isEqual(peer,AppleKeychainWire.data(fields,4)))throw invalid();
                if(fields.containsKey(8) && AppleKeychainWire.number(fields,8)!=3)throw invalid();
                long id=fields.containsKey(2)?AppleKeychainWire.number(fields,2):0;
                if(id<0 || id>0xffffffffL)throw invalid();
                packet=sts.respond(AppleKeychainWire.data(fields,3),secret);
                body=new AppleKeychainWire().number(2,id).data(3,packet).bytes();
                state=1;return NativeAutoUnlockKeyTransfer.sessionPacket(session,body);
            } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        } catch(RuntimeException rejected) { close();throw invalid(); }
        finally { wipe(inner);wipe(packet);wipe(body); }
    }

    /** Only the verified native final signature releases the matching ranging token. */
    byte[] finish(byte[] wire) {
        byte[] inner=null;
        try {
            if(state!=1)throw invalid();
            inner=NativeAutoUnlockKeyTransfer.sessionPayload(wire,session);
            var fields=AppleKeychainWire.fields(inner);
            try {
                if(!Set.of(1,2,3,4,5).containsAll(fields.keySet()))throw invalid();
                if(fields.containsKey(3) && AppleKeychainWire.number(fields,3)!=0)throw invalid();
                byte[] token=sts.finishResponder(AppleKeychainWire.data(fields,4));state=2;return token;
            } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        } catch(RuntimeException rejected) { close();throw invalid(); }
        finally { wipe(inner); }
    }

    byte[] secret() { if(secret==null)throw invalid();return secret.clone(); }

    /** Root command gate: only a bounded native setup-secret packet, never an unlock request. */
    static void requireStep(UUID session,byte[] wire) {
        byte[] inner=NativeAutoUnlockKeyTransfer.sessionPayload(wire,session);
        var fields=AppleKeychainWire.fields(inner);
        try {
            if(!fields.keySet().equals(Set.of(2,3)))throw invalid();
            long id=AppleKeychainWire.number(fields,2);if(id<0 || id>0xffffffffL)throw invalid();
            byte[] p=AppleKeychainWire.data(fields,3);
            if(p.length!=137 || p[0]!=0x30 || p[1]!=(byte)0x81 || p[2]!=(byte)0x86 || p[3]!=(byte)0x80
                    || p[4]!=32 || p[37]!=(byte)0x81 || p[38]!=64 || p[103]!=(byte)0x82 || p[104]!=32)throw invalid();
        } finally { wipe(inner);IdsMessageProtectionIdentity.wipeValues(fields); }
    }

    @Override public void close() { sts.close();wipe(peer);wipe(secret);peer=null;secret=null;state=3; }
    @Override public String toString() { return "NativeAutoUnlockEnrollment[valuesRedacted=true]"; }
    private static void wipe(byte[] b) { if(b!=null)Arrays.fill(b,(byte)0); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native Watch enrollment exchange"); }
}
