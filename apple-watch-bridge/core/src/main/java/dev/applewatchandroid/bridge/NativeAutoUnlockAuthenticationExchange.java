package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/** Fresh native authentication. Secret updates are borrowed only after the final proof verifies. */
final class NativeAutoUnlockAuthenticationExchange implements AutoCloseable {
    record Proof(boolean peerSignatureVerified,long nativeError) { }
    private final UUID session;
    private final NativeAutoUnlockStsSession sts;
    private final SecureRandom random;
    private byte[] secret,previousSecret,nextSecret,transportToken;
    private int state;

    NativeAutoUnlockAuthenticationExchange(UUID session,byte[] seed,byte[] peer,byte[] secret,byte[] transportToken,SecureRandom random) {
        this(session,seed,peer,secret,null,transportToken,random);
    }
    NativeAutoUnlockAuthenticationExchange(UUID session,byte[] seed,byte[] peer,byte[] secret,byte[] previousSecret,
            byte[] transportToken,SecureRandom random) {
        if(session==null || session.version()!=4 || session.variant()!=2 || secret==null || secret.length!=32
                || previousSecret!=null && previousSecret.length!=32
                || transportToken==null || transportToken.length!=64 || random==null)throw invalid();
        sts=new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,seed,peer,random);
        this.session=session;this.secret=secret.clone();this.transportToken=transportToken.clone();this.random=random;
        this.previousSecret=previousSecret==null?null:previousSecret.clone();
    }

    byte[] response(byte[] initial) {
        byte[] payload=null,packet=null,body=null,sealed=null;
        try {
            if(state!=0)throw invalid();
            try(var message=open(initial)) {
                if(message.type()!=301)throw invalid();
                payload=message.payload();var fields=AppleKeychainWire.fields(payload);
                try {
                    if(!Set.of(1,2,3,4,5,6,7,8,9,10,11).containsAll(fields.keySet())
                            || AppleKeychainWire.number(fields,1)!=3
                            || fields.containsKey(3) && AppleKeychainWire.number(fields,3)!=0
                            || fields.containsKey(6) && AppleKeychainWire.number(fields,6)!=0
                            || fields.containsKey(5) && AppleKeychainWire.number(fields,5)!=0)throw invalid();
                    nextSecret=new byte[32];random.nextBytes(nextSecret);
                    packet=sts.respond(AppleKeychainWire.data(fields,4),nextSecret);
                }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }
            // Native SDUnlockSessionKeyExchangeResponse v2; outer UUID supplies session identity.
            body=new AppleKeychainWire().number(1,2).data(3,packet).bytes();
            sealed=NativeAutoUnlockBluetoothEnvelope.seal(session,8,body,transportToken,random);
            byte[] nearby=new byte[sealed.length+1];nearby[0]=7;System.arraycopy(sealed,0,nearby,1,sealed.length);
            state=1;return nearby;
        }catch(RuntimeException rejected) { close();throw invalid(); }
        finally { for(byte[] bytes:new byte[][]{payload,packet,body,sealed})wipe(bytes); }
    }

    Proof finish(byte[] nearby) {
        return finish(nearby,key->{ });
    }

    /** Borrowed per-attempt radio key, delivered only after proof; wiped before returning. */
    Proof finish(byte[] nearby,java.util.function.Consumer<byte[]> verifiedRadioKey) {
        return finish(nearby,verifiedRadioKey,(previous,next)->{ });
    }
    /** Caller persists both secrets before confirming a real Android unlock; this method never commits them. */
    Proof finish(byte[] nearby,java.util.function.Consumer<byte[]> verifiedRadioKey,
            java.util.function.BiConsumer<byte[],byte[]> verifiedSecrets) {
        byte[] payload=null,token=null;byte[][] matched={null};
        try {
            if(state!=1 || verifiedRadioKey==null || verifiedSecrets==null)throw invalid();
            try(var message=open(nearby)) {
                if(message.type()!=9)throw invalid();
                payload=message.payload();var fields=AppleKeychainWire.fields(payload);
                try {
                    if(!Set.of(1,3,4).containsAll(fields.keySet()) || AppleKeychainWire.number(fields,1)!=2)throw invalid();
                    long error=fields.containsKey(4)?AppleKeychainWire.number(fields,4):0;
                    if(error<0 || error>65535)throw invalid();
                    if(error!=0)return new Proof(false,error);
                    token=sts.finishAuthentication(AppleKeychainWire.data(fields,3),secret,previousSecret,
                            value->matched[0]=value.clone());
                    verifiedRadioKey.accept(token);
                    verifiedSecrets.accept(matched[0],nextSecret);
                    return new Proof(true,0);
                }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }
        }finally { wipe(payload);wipe(token);wipe(matched[0]);close(); }
    }

    private NativeAutoUnlockEnvelope.Message open(byte[] nearby) {
        if(nearby==null || nearby.length<2 || nearby.length>4096 || nearby[0]!=7)throw invalid();
        byte[] wire=Arrays.copyOfRange(nearby,1,nearby.length);
        try { return NativeAutoUnlockBluetoothEnvelope.open(wire,session,transportToken); }
        finally { wipe(wire); }
    }
    @Override public void close() {
        sts.close();for(byte[] value:new byte[][]{secret,previousSecret,nextSecret,transportToken})wipe(value);
        secret=null;previousSecret=null;nextSecret=null;transportToken=null;state=2;
    }
    @Override public String toString() { return "NativeAuthenticationExchange[valuesRedacted=true]"; }
    private static void wipe(byte[] bytes) { if(bytes!=null)Arrays.fill(bytes,(byte)0); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native authentication exchange"); }
}
