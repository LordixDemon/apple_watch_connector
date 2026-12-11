package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

/** Native initial request. The production Bluetooth profile sends an empty Wi-Fi descriptor. */
final class NativeAutoUnlockInitialRequest {
    static final int TYPE = 301;
    private NativeAutoUnlockInitialRequest() { }

    static byte[] payload(long credentialWallTime) {
        return payload(credentialWallTime,4);
    }

    /** Watch's supported non-attested automatic protocol; not the interactive approval protocol. */
    static byte[] automaticCompatibilityPayload(long credentialWallTime) {
        return payload(credentialWallTime,3);
    }

    private static byte[] payload(long credentialWallTime,int version) {
        return payload(credentialWallTime,version,new byte[0]);
    }

    private static byte[] payload(long credentialWallTime,int version,byte[] radio) {
        double appleTime = (credentialWallTime - 978307200000L) / 1000.0;
        if (credentialWallTime < 978307200000L || !Double.isFinite(appleTime)) throw new IllegalArgumentException();
        var out = new AppleKeychainWire().number(1,version).data(2,radio).number(3,0).number(6,0);
        out.out.write(73); // SDAutoUnlockAWDLInfo.phoneUnlockDate: fixed64, seconds since 2001.
        out.out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(appleTime).array());
        return out.number(10,0).number(11,0).bytes(); // Preserve motion checks; no Siri or approval impersonation.
    }

    static byte[] nearby(UUID session, UUID sender, long credentialWallTime, byte[] rangingToken, SecureRandom random) {
        return nearby(session,sender,payload(credentialWallTime),rangingToken,random);
    }

    static byte[] automaticCompatibilityNearby(UUID session,UUID sender,long credentialWallTime,byte[] rangingToken,SecureRandom random) {
        return nearby(session,sender,automaticCompatibilityPayload(credentialWallTime),rangingToken,random);
    }

    static byte[] automaticRadioNearby(UUID session,UUID sender,long credentialWallTime,byte[] rangingToken,
            byte[] localAddress,SecureRandom random) {
        return nearby(session,sender,automaticRadioPayload(credentialWallTime,localAddress),rangingToken,random);
    }

    static byte[] automaticRadioPayload(long credentialWallTime,byte[] localAddress) {
        if(localAddress==null || localAddress.length!=6 || (localAddress[0]&1)!=0)throw new IllegalArgumentException();
        int any=0;for(byte value:localAddress)any|=value;if(any==0)throw new IllegalArgumentException();
        byte[] radio=new AppleKeychainWire().data(1,localAddress).bytes();
        try { return payload(credentialWallTime,3,radio); }
        finally { Arrays.fill(radio,(byte)0); }
    }

    static byte[] automaticAwdlNearby(UUID session,UUID sender,long credentialWallTime,byte[] rangingToken,
            byte[] localAwdl,SecureRandom random) {
        return nearby(session,sender,automaticAwdlPayload(credentialWallTime,localAwdl),rangingToken,random);
    }

    static byte[] automaticAwdlPayload(long credentialWallTime,byte[] localAwdl) {
        validateAwdl(localAwdl);
        return payload(credentialWallTime,3,localAwdl);
    }

    static void validateAwdl(byte[] awdl) {
        if(awdl==null || awdl.length==0 || awdl.length>1024)throw new IllegalArgumentException("Invalid AWDL descriptor");
        var values=AppleKeychainWire.fields(awdl);
        try {
            if(!java.util.Set.of(1,2,3,4,5,6).containsAll(values.keySet()))throw new IllegalArgumentException("Invalid AWDL descriptor");
            byte[] mac=AppleKeychainWire.data(values,1);
            long master=AppleKeychainWire.number(values,3),preferred=AppleKeychainWire.number(values,4);
            if(mac.length!=6 || (mac[0]&1)!=0 || master<1 || master>233 || preferred<1 || preferred>233)throw new IllegalArgumentException("Invalid AWDL descriptor");
            int any=0;for(byte value:mac)any|=value;if(any==0)throw new IllegalArgumentException("Invalid AWDL descriptor");
            for(int field:new int[]{2,5})if(values.containsKey(field)) {
                long value=AppleKeychainWire.number(values,field);if(value<0 || value>0xffffffffL)throw new IllegalArgumentException("Invalid AWDL descriptor");
            }
            if(values.containsKey(6) && AppleKeychainWire.data(values,6).length>512)throw new IllegalArgumentException("Invalid AWDL descriptor");
        }finally { IdsMessageProtectionIdentity.wipeValues(values); }
    }

    private static byte[] nearby(UUID session,UUID sender,byte[] payload,byte[] rangingToken,SecureRandom random) {
        byte[] sealed = null;
        try {
            if(sender==null)throw new IllegalArgumentException();
            sealed = NativeAutoUnlockBluetoothEnvelope.seal(session,TYPE,payload,rangingToken,random,sender);
            byte[] nearby = new byte[sealed.length+1]; nearby[0] = 7;
            System.arraycopy(sealed,0,nearby,1,sealed.length); return nearby;
        } finally { Arrays.fill(payload,(byte)0); if(sealed!=null)Arrays.fill(sealed,(byte)0); }
    }
}
