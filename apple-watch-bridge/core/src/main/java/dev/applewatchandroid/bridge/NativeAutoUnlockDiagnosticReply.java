package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/** Metadata only; the native plaintext decryption error is explicitly unauthenticated and never a proof. */
final class NativeAutoUnlockDiagnosticReply {
    record Metadata(boolean envelopeAuthenticated,int type,long version,int keyBytes,long error) { }
    private NativeAutoUnlockDiagnosticReply() { }
    static Metadata inspect(byte[] nearby,UUID session,byte[] token) {
        if(nearby==null || nearby.length<2 || nearby.length>4096 || nearby[0]!=7)throw new IllegalArgumentException();
        byte[] wire=Arrays.copyOfRange(nearby,1,nearby.length),inner=null;
        try {
            try(var message=NativeAutoUnlockBluetoothEnvelope.open(wire,session,token)) {
                inner=message.payload();var fields=AppleKeychainWire.fields(inner);
                try {
                    long version=fields.containsKey(1)?AppleKeychainWire.number(fields,1):-1;
                    int key=-1;long error=-1;
                    if(message.type()==301 || message.type()==302 || message.type()==7) {
                        if(fields.containsKey(4))key=AppleKeychainWire.data(fields,4).length;
                        if(fields.containsKey(5))error=AppleKeychainWire.number(fields,5);
                    }
                    return new Metadata(true,message.type(),version,key,error);
                }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }catch(IllegalArgumentException unverified) {
                // Watch emits only version/payload/type on native decryption failure (309).
                var outer=AppleKeychainWire.fields(wire);
                try {
                    if(!outer.keySet().equals(Set.of(1,3,4)) || AppleKeychainWire.number(outer,1)!=1
                            || AppleKeychainWire.number(outer,4)!=309)throw new IllegalArgumentException();
                    byte[] payload=AppleKeychainWire.data(outer,3);
                    if(payload.length>32)throw new IllegalArgumentException();
                    var fields=AppleKeychainWire.fields(payload);
                    try {
                        if(!fields.keySet().equals(Set.of(1,2)) || AppleKeychainWire.number(fields,1)!=1)throw new IllegalArgumentException();
                        long error=AppleKeychainWire.number(fields,2);
                        if(error<0 || error>65535)throw new IllegalArgumentException();
                        return new Metadata(false,309,1,-1,error);
                    }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
                }finally { IdsMessageProtectionIdentity.wipeValues(outer); }
            }
        }finally { Arrays.fill(wire,(byte)0);if(inner!=null)Arrays.fill(inner,(byte)0); }
    }
}
