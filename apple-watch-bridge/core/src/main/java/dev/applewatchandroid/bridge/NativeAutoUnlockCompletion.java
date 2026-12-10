package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/** Native success is sent only after Android reports that this attempt unlocked its keyguard. */
final class NativeAutoUnlockCompletion {
    static final int RELOCK=110;
    private NativeAutoUnlockCompletion() { }

    static byte[] confirmation(UUID session,byte[] token,SecureRandom random) {
        byte[] body=new AppleKeychainWire().number(1,1).number(3,1).number(4,1).number(5,0).bytes(),sealed=null;
        try {
            sealed=NativeAutoUnlockBluetoothEnvelope.seal(session,10,body,token,random);
            byte[] nearby=new byte[sealed.length+1];nearby[0]=7;System.arraycopy(sealed,0,nearby,1,sealed.length);return nearby;
        }finally { Arrays.fill(body,(byte)0);if(sealed!=null)Arrays.fill(sealed,(byte)0); }
    }
    static boolean acknowledgement(byte[] nearby,UUID session,byte[] token) {
        if(nearby==null || nearby.length<2 || nearby.length>4096 || nearby[0]!=7)throw new IllegalArgumentException();
        byte[] wire=Arrays.copyOfRange(nearby,1,nearby.length),body=null;
        try(var message=NativeAutoUnlockBluetoothEnvelope.open(wire,session,token)) {
            if(message.type()!=11)throw new IllegalArgumentException();
            body=message.payload();var fields=AppleKeychainWire.fields(body);
            try {
                if(!fields.keySet().equals(Set.of(1,2)) || AppleKeychainWire.number(fields,1)!=1
                        || AppleKeychainWire.number(fields,2)>1)throw new IllegalArgumentException();
                return AppleKeychainWire.number(fields,2)==1;
            }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        }finally { Arrays.fill(wire,(byte)0);if(body!=null)Arrays.fill(body,(byte)0); }
    }
    static boolean relockRoute(String topic,int type,boolean response) {
        return NativePairedUnlockStatus.TOPIC.equals(topic) && type==RELOCK && !response;
    }
    static boolean relock(byte[] payload) { return Arrays.equals(payload,new byte[]{8,1}); }
}
