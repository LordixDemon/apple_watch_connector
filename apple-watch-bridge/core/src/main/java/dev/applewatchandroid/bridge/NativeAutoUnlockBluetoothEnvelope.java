package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;

/** Native nearby-pipe protection, separate from IDS Class A. Never an unlock authorization. */
final class NativeAutoUnlockBluetoothEnvelope {
    static final String ENDPOINT="com.apple.sharing.pautounlock";
    static final int FRAME_TYPE=3;
    private static final int MAX=NativeAutoUnlockEnvelope.MAX_PAYLOAD+128;
    private static final byte[] SALT="AutoUnlockSalt\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO="AutoUnlockInfo\0".getBytes(StandardCharsets.US_ASCII);

    private NativeAutoUnlockBluetoothEnvelope() { }

    static byte[] seal(UUID session,int type,byte[] payload,byte[] rangingToken,SecureRandom random) {
        return seal(session,type,payload,rangingToken,random,null);
    }

    /** Initial iPhone request adds the paired sender UUID as wrapper field 5, inside encryption. */
    static byte[] seal(UUID session,int type,byte[] payload,byte[] rangingToken,SecureRandom random,UUID sender) {
        byte[] plain=null,key=null,sealed=null,nonce=new byte[12],encrypted=null,tag=null;
        try {
            plain=NativeAutoUnlockEnvelope.encode(session,type,payload);
            if(sender!=null) {
                if(sender.version()!=4 || sender.variant()!=2)throw invalid();
                byte[] identity=java.nio.ByteBuffer.allocate(16).putLong(sender.getMostSignificantBits()).putLong(sender.getLeastSignificantBits()).array();
                byte[] extended=Arrays.copyOf(plain,plain.length+18);extended[plain.length]=42;extended[plain.length+1]=16;
                System.arraycopy(identity,0,extended,plain.length+2,16);wipe(identity);wipe(plain);plain=extended;
            }
            key=key(rangingToken);random.nextBytes(nonce);
            var cipher=Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"ChaCha20"),new IvParameterSpec(nonce));sealed=cipher.doFinal(plain);
            encrypted=Arrays.copyOf(sealed,sealed.length-16);tag=Arrays.copyOfRange(sealed,sealed.length-16,sealed.length);
            // Watch 21S71 SDAutoUnlockAuthSession uses outer version 2; its encrypted inner wrapper is v1.
            return new AppleKeychainWire().number(1,2).data(9,encrypted).data(10,tag).data(11,nonce).bytes();
        }catch(GeneralSecurityException | RuntimeException rejected) { throw invalid(); }
        finally { for(byte[] b:new byte[][]{plain,key,sealed,nonce,encrypted,tag})wipe(b); }
    }

    /** Authenticate the complete ciphertext before parsing its exact outstanding native session. */
    static NativeAutoUnlockEnvelope.Message open(byte[] wire,UUID session,byte[] rangingToken) {
        if(wire==null || wire.length>MAX)throw invalid();
        var fields=AppleKeychainWire.fields(wire);byte[] key=null,sealed=null,plain=null;
        try {
            if(!fields.keySet().equals(Set.of(1,9,10,11)) || AppleKeychainWire.number(fields,1)!=2)throw invalid();
            byte[] encrypted=AppleKeychainWire.data(fields,9),tag=AppleKeychainWire.data(fields,10),nonce=AppleKeychainWire.data(fields,11);
            if(encrypted.length==0 || encrypted.length>NativeAutoUnlockEnvelope.MAX_PAYLOAD+64 || tag.length!=16 || nonce.length!=12)throw invalid();
            key=key(rangingToken);sealed=Arrays.copyOf(encrypted,encrypted.length+16);System.arraycopy(tag,0,sealed,encrypted.length,16);
            var cipher=Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"ChaCha20"),new IvParameterSpec(nonce));plain=cipher.doFinal(sealed);
            return NativeAutoUnlockEnvelope.decode(plain,session);
        }catch(GeneralSecurityException | RuntimeException rejected) { throw invalid(); }
        finally { IdsMessageProtectionIdentity.wipeValues(fields);wipe(key);wipe(sealed);wipe(plain); }
    }

    /** SFBLEPipe uses a one-byte type and three-byte big-endian payload length. */
    static byte[] frame(byte[] protectedEnvelope) {
        if(protectedEnvelope==null || protectedEnvelope.length==0 || protectedEnvelope.length>MAX)throw invalid();
        byte[] frame=new byte[protectedEnvelope.length+4];frame[0]=FRAME_TYPE;
        frame[1]=(byte)(protectedEnvelope.length>>>16);frame[2]=(byte)(protectedEnvelope.length>>>8);frame[3]=(byte)protectedEnvelope.length;
        System.arraycopy(protectedEnvelope,0,frame,4,protectedEnvelope.length);return frame;
    }

    private static byte[] key(byte[] rangingToken) {
        if(rangingToken==null || rangingToken.length!=64)throw invalid();
        var hkdf=new HKDFBytesGenerator(new SHA512Digest());hkdf.init(new HKDFParameters(rangingToken,SALT,INFO));
        byte[] key=new byte[32];hkdf.generateBytes(key,0,key.length);return key;
    }
    private static void wipe(byte[] bytes) { if(bytes!=null)Arrays.fill(bytes,(byte)0); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native Watch Bluetooth envelope"); }
}
