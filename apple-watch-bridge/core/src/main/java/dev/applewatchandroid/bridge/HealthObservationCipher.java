package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Local encrypted observations, separate from IDS/pairing keys and native acceptance. */
final class HealthObservationCipher {
    private final SecretKey encryption,index;
    HealthObservationCipher(SecretKey encryption,SecretKey index) {
        if(encryption==null || index==null)throw new IllegalArgumentException("Missing Health storage keys");
        this.encryption=encryption;this.index=index;
    }
    String token(byte[] domain,byte[] content) throws GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(index);
        mac.update(ByteBuffer.allocate(4).putInt(domain.length).array());mac.update(domain);mac.update(content);
        byte[] hash=mac.doFinal();
        try {
            StringBuilder out=new StringBuilder(64);
            for(byte b:hash)out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
            return out.toString();
        } finally { Arrays.fill(hash,(byte)0); }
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
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,encryption);
        cipher.updateAAD(aad);byte[] ciphertext=cipher.doFinal(plaintext),iv=cipher.getIV();
        try {
            if(iv.length!=12)throw new GeneralSecurityException("Health storage nonce size");
            return ByteBuffer.allocate(1+12+ciphertext.length).put((byte)1).put(iv).put(ciphertext).array();
        } finally { Arrays.fill(ciphertext,(byte)0);Arrays.fill(iv,(byte)0); }
    }
    byte[] open(byte[] sealed,byte[] aad) throws GeneralSecurityException {
        if(sealed==null || sealed.length<29 || sealed.length>NativeHealthSyncCodec.MAX_BYTES+37 || sealed[0]!=1)
            throw new GeneralSecurityException("Invalid Health observation ciphertext");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,encryption,new GCMParameterSpec(128,sealed,1,12));cipher.updateAAD(aad);
        return cipher.doFinal(sealed,13,sealed.length-13);
    }
}
