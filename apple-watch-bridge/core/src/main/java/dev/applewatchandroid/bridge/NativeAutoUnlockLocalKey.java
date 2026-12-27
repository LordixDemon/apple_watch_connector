package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.Arrays;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

/** Persist before sharing the public record; never transmit the signing seed. */
final class NativeAutoUnlockLocalKey implements AutoCloseable {
    private byte[] seed, record;
    private NativeAutoUnlockLocalKey(byte[] seed, byte[] record) { this.seed=seed.clone(); this.record=record.clone(); }
    static NativeAutoUnlockLocalKey generate(SecureRandom random) {
        return generate(random, 10);
    }

    static NativeAutoUnlockLocalKey generate(SecureRandom random, int keyClass) {
        if (random == null || keyClass < 9 || keyClass > 11) {
            throw new IllegalArgumentException("Invalid local unlock key parameters");
        }
        byte[] seed = new byte[32], opaque = new byte[32], pub = new byte[32], record = null;
        try {
            random.nextBytes(seed);
            random.nextBytes(opaque);
            Ed25519.generatePublicKey(seed, 0, pub, 0);
            record = NativeAutoUnlockKeyCodec.unsignedRecord(opaque, keyClass, pub);
            return new NativeAutoUnlockLocalKey(seed, record);
        } finally {
            for (byte[] bytes : new byte[][]{seed, opaque, pub, record}) {
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
        }
    }
    static NativeAutoUnlockLocalKey decode(byte[] bytes) {
        if(bytes==null || bytes.length!=106 || bytes[0]!=1)throw new IllegalArgumentException("Invalid local unlock key");
        byte[] seed=Arrays.copyOfRange(bytes,1,33),record=Arrays.copyOfRange(bytes,33,106),pub=new byte[32],expected=null;
        try {
            expected=NativeAutoUnlockKeyCodec.publicKey(record);Ed25519.generatePublicKey(seed,0,pub,0);
            if(!java.security.MessageDigest.isEqual(pub,expected))throw new IllegalArgumentException("Mismatched local unlock key");
            return new NativeAutoUnlockLocalKey(seed,record);
        } finally { for(byte[] value:new byte[][]{seed,record,pub,expected})if(value!=null)Arrays.fill(value,(byte)0); }
    }
    byte[] encode() {
        requireOpen();byte[] out=new byte[106];out[0]=1;System.arraycopy(seed,0,out,1,32);System.arraycopy(record,0,out,33,73);return out;
    }
    byte[] seed() { requireOpen();return seed.clone(); }
    byte[] record() { requireOpen();return record.clone(); }
    private void requireOpen() { if(seed==null)throw new IllegalStateException("Local unlock key closed"); }
    @Override public String toString() { return "AutoUnlockLocalKey[valuesRedacted=true]"; }
    @Override public void close() { if(seed!=null)Arrays.fill(seed,(byte)0);if(record!=null)Arrays.fill(record,(byte)0);seed=null;record=null; }
}
