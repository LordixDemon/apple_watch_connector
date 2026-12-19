package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.security.auth.DestroyFailedException;

/**
 * Local encrypted observations, separate from IDS/pairing keys and native acceptance.
 *
 * <p>Format 1 rows are sealed directly with the hardware-backed key, so every open is a KeyMint
 * round trip. Format 2 rows are sealed with a software data key that is itself stored wrapped by
 * the hardware-backed key, so reading thousands of rows costs one KeyMint operation in total.
 */
final class HealthObservationCipher {
    static final byte LEGACY=1,ENVELOPE=2;
    static final int DATA_KEY_LENGTH=32;
    static final int WRAPPED_DATA_KEY_LENGTH=1+12+DATA_KEY_LENGTH+16;
    private static final byte[] DATA_KEY_AAD="AWHealthDataKey1".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM=new SecureRandom();
    private final SecretKey encryption,index,data;

    private static final class DestroyableAesKey implements SecretKey {
        private final byte[] key;
        private boolean destroyed;

        DestroyableAesKey(byte[] raw) {
            if(raw==null || raw.length!=DATA_KEY_LENGTH)
                throw new IllegalArgumentException("Health data key size");
            this.key=raw.clone();
        }

        @Override public String getAlgorithm() { return "AES"; }
        @Override public String getFormat() { return "RAW"; }
        @Override public synchronized byte[] getEncoded() { return destroyed?null:key.clone(); }
        @Override public synchronized void destroy() {
            if(!destroyed) {
                Arrays.fill(key,(byte)0);
                destroyed=true;
            }
        }
        @Override public synchronized boolean isDestroyed() { return destroyed; }
    }

    HealthObservationCipher(SecretKey encryption,SecretKey index) { this(encryption,index,null); }
    HealthObservationCipher(SecretKey encryption,SecretKey index,SecretKey data) {
        if(encryption==null || index==null)throw new IllegalArgumentException("Missing Health storage keys");
        if(data!=null) {
            if(!"AES".equalsIgnoreCase(data.getAlgorithm()))
                throw new IllegalArgumentException("Invalid Health data key algorithm");
            if(data.isDestroyed())
                throw new IllegalStateException("Health data key destroyed");
            byte[] encoded=data.getEncoded();
            if(encoded!=null) {
                try {
                    if(encoded.length!=DATA_KEY_LENGTH)
                        throw new IllegalArgumentException("Health data key size");
                } finally { wipe(encoded); }
            }
        }
        this.encryption=encryption;this.index=index;this.data=data;
    }
    /** True when this row is still sealed with the hardware key and should be re-sealed under the data key. */
    boolean needsReseal(byte[] sealed) {
        return data!=null && !data.isDestroyed() && sealed!=null && sealed.length>0 && sealed[0]==LEGACY;
    }

    /** Same storage and index keys, sealing new rows with {@code data}. */
    HealthObservationCipher withDataKey(SecretKey data) {
        if(data==null)throw new IllegalArgumentException("Missing Health data key");
        return new HealthObservationCipher(encryption,index,data);
    }

    /** Same storage and index keys, sealing new rows with a destroyable copy of {@code raw}. */
    HealthObservationCipher withRawDataKey(byte[] raw) {
        if(raw==null || raw.length!=DATA_KEY_LENGTH)
            throw new IllegalArgumentException("Health data key size");
        return new HealthObservationCipher(encryption,index,new DestroyableAesKey(raw));
    }

    void destroyDataKey() {
        if(data==null)return;
        try { data.destroy(); }
        catch(DestroyFailedException ignored) { }
    }

    static byte[] newDataKey() { byte[] raw=new byte[DATA_KEY_LENGTH];RANDOM.nextBytes(raw);return raw; }
    /** Wraps a raw 32-byte data key with the hardware-backed storage key. */
    byte[] wrapDataKey(byte[] raw) throws GeneralSecurityException {
        if(raw==null || raw.length!=DATA_KEY_LENGTH)throw new IllegalArgumentException("Health data key size");
        byte[] ciphertext=null,iv=null;
        try {
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,encryption);
            cipher.updateAAD(DATA_KEY_AAD);ciphertext=cipher.doFinal(raw);iv=cipher.getIV();
            if(iv==null || iv.length!=12)throw new GeneralSecurityException("Health storage nonce size");
            if(ciphertext.length!=DATA_KEY_LENGTH+16)throw new GeneralSecurityException("Invalid Health data key");
            return ByteBuffer.allocate(WRAPPED_DATA_KEY_LENGTH).put(LEGACY).put(iv).put(ciphertext).array();
        } finally { wipe(ciphertext);wipe(iv); }
    }
    byte[] unwrapDataKey(byte[] wrapped) throws GeneralSecurityException {
        if(wrapped==null || wrapped.length!=WRAPPED_DATA_KEY_LENGTH || wrapped[0]!=LEGACY)
            throw new GeneralSecurityException("Invalid Health data key");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,encryption,new GCMParameterSpec(128,wrapped,1,12));cipher.updateAAD(DATA_KEY_AAD);
        byte[] raw=cipher.doFinal(wrapped,13,wrapped.length-13);
        if(raw.length!=DATA_KEY_LENGTH){wipe(raw);throw new GeneralSecurityException("Invalid Health data key");}
        return raw;
    }
    String token(byte[] domain,byte[] content) throws GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(index);
        mac.update(ByteBuffer.allocate(4).putInt(domain.length).array());mac.update(domain);mac.update(content);
        byte[] hash=mac.doFinal();
        try {
            StringBuilder out=new StringBuilder(64);
            for(byte b:hash)out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
            return out.toString();
        } finally { wipe(hash); }
    }
    private static final java.util.Set<String> KINDS=java.util.Set.of("SOURCE","DEVICE","DEFAULTS","PROTECTED_DEFAULTS",
            "CATEGORY","QUANTITY","WORKOUT","ACTIVITY_CACHE","ROUTE","ECG","DELETED");
    /**
     * Exactly 64 lowercase hex characters, equivalent to {@code token.matches("[0-9a-f]{64}")}.
     * Hot path: called for every row sealed, opened or read, so it must not compile a regex per call.
     */
    static boolean isIndexToken(String token) {
        if(token==null || token.length()!=64)return false;
        for(int i=0;i<64;i++) {
            char c=token.charAt(i);
            if((c<'0' || c>'9') && (c<'a' || c>'f'))return false;
        }
        return true;
    }
    static byte[] aad(String scope,String kind,String object,String variant) {
        if(!isIndexToken(scope) || !isIndexToken(object) || !isIndexToken(variant))
            throw new IllegalArgumentException("Invalid Health observation index");
        if(kind==null || !KINDS.contains(kind))
            throw new IllegalArgumentException("Invalid Health observation kind");
        return ("AWHealthObserved1\n"+scope+"\n"+kind+"\n"+object+"\n"+variant).getBytes(StandardCharsets.US_ASCII);
    }
    byte[] seal(byte[] plaintext,byte[] aad) throws GeneralSecurityException {
        if(plaintext==null || plaintext.length>NativeHealthSyncCodec.MAX_BYTES+8)throw new IllegalArgumentException("Health observation size");
        if(aad==null)throw new IllegalArgumentException("Missing Health observation AAD");
        if(data!=null && data.isDestroyed())throw new GeneralSecurityException("Health data key destroyed");
        byte[] nonce=null,ciphertext=null,iv=null;
        try {
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            if(data!=null){nonce=new byte[12];RANDOM.nextBytes(nonce);cipher.init(Cipher.ENCRYPT_MODE,data,new GCMParameterSpec(128,nonce));}
            else cipher.init(Cipher.ENCRYPT_MODE,encryption);
            cipher.updateAAD(aad);ciphertext=cipher.doFinal(plaintext);iv=cipher.getIV();
            if(iv==null || iv.length!=12)throw new GeneralSecurityException("Health storage nonce size");
            return ByteBuffer.allocate(1+12+ciphertext.length).put(data!=null?ENVELOPE:LEGACY).put(iv).put(ciphertext).array();
        } finally { wipe(nonce);wipe(ciphertext);wipe(iv); }
    }
    byte[] open(byte[] sealed,byte[] aad) throws GeneralSecurityException {
        if(aad==null)throw new IllegalArgumentException("Missing Health observation AAD");
        if(sealed==null || sealed.length<29 || sealed.length>NativeHealthSyncCodec.MAX_BYTES+37
                || !(sealed[0]==LEGACY || (sealed[0]==ENVELOPE && data!=null)))
            throw new GeneralSecurityException("Invalid Health observation ciphertext");
        if(sealed[0]==ENVELOPE && data.isDestroyed())
            throw new GeneralSecurityException("Health data key destroyed");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,sealed[0]==ENVELOPE?data:encryption,new GCMParameterSpec(128,sealed,1,12));cipher.updateAAD(aad);
        return cipher.doFinal(sealed,13,sealed.length-13);
    }

    private static void wipe(byte[] bytes) { if(bytes!=null)Arrays.fill(bytes,(byte)0); }
}
