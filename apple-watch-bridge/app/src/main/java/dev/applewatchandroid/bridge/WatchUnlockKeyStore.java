package dev.applewatchandroid.bridge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Backup-excluded, pair-bound signing identity. Corrupt/unavailable keys are never replaced. */
final class WatchUnlockKeyStore {
    private static final Object LOCK=new Object();
    private final AtomicFile file;
    private final String alias;
    private final byte[] scope;
    private static final byte[] ENROLLMENT_TAG="NativeEnrollment/v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SECRETS_TAG="NativeUnlockSecrets/v1".getBytes(StandardCharsets.US_ASCII);

    WatchUnlockKeyStore(Context context,UUID pair,UUID local,UUID peer) {
        if(pair==null || local==null || peer==null)throw new IllegalArgumentException();
        file=new AtomicFile(new File(context.getNoBackupFilesDir(),"watch-unlock/"+pair+".key.v1.aesgcm"));
        alias="apple-watch-bridge.watch-unlock.v1."+pair;
        scope=("AppleWatchBridge/WatchUnlock/v1/"+pair+"/"+local+"/"+peer).getBytes(StandardCharsets.US_ASCII);
    }

    NativeAutoUnlockLocalKey loadOrCreate() throws Exception {
        synchronized(LOCK) {
            try { return load(); }
            catch(FileNotFoundException absent) { if(file.getBaseFile().exists())throw absent; }
            try(var generated=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
                byte[] plain=generated.encode(),sealed=null;FileOutputStream output=null;
                try {
                    var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(true));cipher.updateAAD(scope);
                    if(cipher.getIV().length!=12)throw new GeneralSecurityException("Invalid unlock-key nonce");
                    sealed=cipher.doFinal(plain);File parent=file.getBaseFile().getParentFile();
                    if(!parent.isDirectory() && !parent.mkdirs())throw new IOException("Unlock-key directory unavailable");
                    output=file.startWrite();android.system.Os.fchmod(output.getFD(),0600);output.write(cipher.getIV());output.write(sealed);
                    file.finishWrite(output);output=null;
                    return load();
                } finally { if(output!=null)file.failWrite(output);wipe(plain);wipe(sealed); }
            }
        }
    }
    NativeAutoUnlockLocalKey load() throws Exception {
        synchronized(LOCK) {
            byte[] sealed=null,plain=null;
            try {
                try(var input=file.openRead()){sealed=input.readNBytes(135);}
                if(sealed.length!=134)throw new GeneralSecurityException("Invalid unlock-key container");
                var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,sealed,0,12));
                cipher.updateAAD(scope);plain=cipher.doFinal(sealed,12,sealed.length-12);return NativeAutoUnlockLocalKey.decode(plain);
            } finally { wipe(sealed);wipe(plain); }
        }
    }
    /** Never creates a signing/sealing key or promotes an unfinished enrollment. */
    NativeAutoUnlockCredentials loadEnrollment() throws Exception {
        synchronized(LOCK) {
            byte[] plain=null,record=null;
            try(var local=load()) {
                plain=readEnrollment();
                record=local.record();
                try(var saved=NativeAutoUnlockCredentials.decode(plain,record)) { return loadRotated(saved); }
            } finally { wipe(plain);wipe(record); }
        }
    }
    private AtomicFile enrollmentFile() {
        return new AtomicFile(new File(file.getBaseFile().getParentFile(),
                file.getBaseFile().getName().replace(".key.", ".enrollment.")));
    }

    private byte[] readEnrollment() throws Exception {
        byte[] sealed = null;
        try {
            try (var input = enrollmentFile().openRead()) { sealed = input.readNBytes(4097); }
            if (sealed.length < 28 || sealed.length > 4096)
                throw new GeneralSecurityException("Invalid enrollment container");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, sealed, 0, 12));
            cipher.updateAAD(scope);
            cipher.updateAAD(ENROLLMENT_TAG);
            return cipher.doFinal(sealed, 12, sealed.length - 12);
        } finally { wipe(sealed); }
    }

    // The owner may retry an interrupted enrollment. Never overwrite a complete or unreadable one.
    void requireNewOrPendingEnrollment() throws Exception {
        synchronized (LOCK) {
            byte[] plain = null;
            Object decoded = null;
            try {
                try { plain = readEnrollment(); }
                catch (FileNotFoundException absent) {
                    if (enrollmentFile().getBaseFile().exists() || secretsFile().getBaseFile().exists()) throw absent;
                    return;
                }
                decoded = AppleBinaryPropertyList.decodeBounded(plain, 4096);
                if (!(decoded instanceof java.util.Map<?, ?> values) || !"PENDING".equals(values.get("state")))
                    throw new GeneralSecurityException("Existing Watch enrollment");
                try (var existing = load()) { /* Require the original sealing and signing keys. */ }
            } finally { wipe(plain); IdsMessageProtectionIdentity.wipeValues(decoded); }
        }
    }

    private AtomicFile secretsFile() {
        return new AtomicFile(new File(file.getBaseFile().getParentFile(),file.getBaseFile().getName().replace(".key.",".secrets.")));
    }
    private NativeAutoUnlockCredentials loadRotated(NativeAutoUnlockCredentials saved) throws Exception {
        byte[] sealed=null,plain=null,secret=null;Object decoded=null;
        try {
            try(var input=secretsFile().openRead()) { sealed=input.readNBytes(1025); }
            catch(FileNotFoundException absent) {
                if (secretsFile().getBaseFile().exists()) throw absent;
                secret=saved.secret();return saved.rotated(secret,secret);
            }
            if(sealed.length<28 || sealed.length>1024)throw new GeneralSecurityException("Invalid unlock-secret container");
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,sealed,0,12));
            cipher.updateAAD(scope);cipher.updateAAD(SECRETS_TAG);plain=cipher.doFinal(sealed,12,sealed.length-12);
            decoded=AppleBinaryPropertyList.decodeBounded(plain,1024);
            if(!(decoded instanceof java.util.Map<?,?> values)
                    || !values.keySet().equals(java.util.Set.of("version","enrollment","current","previous"))
                    || !Long.valueOf(1).equals(values.get("version")) || !saved.session().toString().equals(values.get("enrollment"))
                    || !(values.get("current") instanceof byte[] current) || current.length!=32
                    || !(values.get("previous") instanceof byte[] previous) || previous.length!=32)
                throw new GeneralSecurityException("Invalid unlock-secret record");
            return saved.rotated(current,previous);
        }finally {
            for(byte[] value:new byte[][]{sealed,plain,secret})wipe(value);IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }
    /** Persist before native success. Keep only the proved old secret for a lost-confirmation retry. */
    void saveRotatedSecrets(UUID enrollment,byte[] matched,byte[] next) throws Exception {
        if(enrollment==null || matched==null || matched.length!=32 || next==null || next.length!=32
                || MessageDigest.isEqual(matched,next))throw new IllegalArgumentException();
        synchronized(LOCK) {
            try(var saved=loadEnrollment()) {
                byte[] current=saved.secret(),previous=saved.previousSecret();
                try {
                    boolean primary=MessageDigest.isEqual(current,matched),fallback=MessageDigest.isEqual(previous,matched);
                    if(!enrollment.equals(saved.session()) || !(primary|fallback))throw new GeneralSecurityException("Unlock secret changed");
                }finally { wipe(current);wipe(previous); }
            }
            byte[] plain=null,sealed=null,readback=null;FileOutputStream output=null;var target=secretsFile();
            try {
                plain=AppleBinaryPropertyList.encode(java.util.Map.of("version",1L,"enrollment",enrollment.toString(),"current",next,"previous",matched));
                var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(false));
                cipher.updateAAD(scope);cipher.updateAAD(SECRETS_TAG);
                if(cipher.getIV().length!=12)throw new GeneralSecurityException("Invalid unlock-secret nonce");
                sealed=cipher.doFinal(plain);output=target.startWrite();android.system.Os.fchmod(output.getFD(),0600);
                output.write(cipher.getIV());output.write(sealed);target.finishWrite(output);output=null;
                try(var saved=loadEnrollment()) {
                    readback=saved.secret();if(!MessageDigest.isEqual(next,readback))throw new GeneralSecurityException("Unlock-secret readback mismatch");
                }
            }finally {
                if(output!=null)target.failWrite(output);for(byte[] value:new byte[][]{plain,sealed,readback})wipe(value);
            }
        }
    }
    /** Pending material is persisted before Watch receives its secret; only verified final sets PAIRED. */
    void saveEnrollment(UUID session,byte[] peerRecord,byte[] secret,byte[] rangingToken,byte[] localRecord) throws Exception {
        if(session==null || session.version()!=4 || session.variant()!=2 || secret==null || secret.length!=32
                || rangingToken!=null && rangingToken.length!=64)throw new IllegalArgumentException();
        byte[] peerPublic=NativeAutoUnlockKeyCodec.publicKey(peerRecord),localPublic=NativeAutoUnlockKeyCodec.publicKey(localRecord);
        byte[] plain=null,sealed=null,readback=null,decoded=null;FileOutputStream output=null;
        var target=enrollmentFile();
        try {
            var values=new java.util.LinkedHashMap<String,Object>();
            values.put("version",1L);values.put("state",rangingToken==null?"PENDING":"PAIRED");values.put("session",session.toString());
            values.put("peerRecord",peerRecord);values.put("secret",secret);
            values.put("localKeyHash",MessageDigest.getInstance("SHA-256").digest(localRecord));
            if(rangingToken!=null)values.put("rangingToken",rangingToken);
            plain=AppleBinaryPropertyList.encode(values);
            synchronized(LOCK) {
                var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(false));cipher.updateAAD(scope);cipher.updateAAD(ENROLLMENT_TAG);
                if(cipher.getIV().length!=12)throw new GeneralSecurityException("Invalid enrollment nonce");sealed=cipher.doFinal(plain);
                output=target.startWrite();android.system.Os.fchmod(output.getFD(),0600);output.write(cipher.getIV());output.write(sealed);
                target.finishWrite(output);output=null;
                try(var input=target.openRead()){readback=input.readNBytes(4097);}
                if(readback.length<28 || readback.length>4096)throw new GeneralSecurityException("Invalid enrollment container");
                cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,readback,0,12));cipher.updateAAD(scope);cipher.updateAAD(ENROLLMENT_TAG);
                decoded=cipher.doFinal(readback,12,readback.length-12);
                if(!MessageDigest.isEqual(plain,decoded))throw new GeneralSecurityException("Enrollment readback mismatch");
                if(rangingToken!=null)secretsFile().delete();
            }
        } finally {
            if(output!=null)target.failWrite(output);
            for(byte[] bytes:new byte[][]{peerPublic,localPublic,plain,sealed,readback,decoded})wipe(bytes);
        }
    }
    static void forget(Context context, UUID pair) throws Exception {
        synchronized (LOCK) {
            try {
                var keys = KeyStore.getInstance("AndroidKeyStore");
                keys.load(null);
                String alias = "apple-watch-bridge.watch-unlock.v1." + pair;
                if (keys.containsAlias(alias)) keys.deleteEntry(alias);
            } finally {
                var directory = new File(context.getNoBackupFilesDir(), "watch-unlock");
                for (String kind : new String[]{"key", "enrollment", "secrets"})
                    new AtomicFile(new File(directory, pair + "." + kind + ".v1.aesgcm")).delete();
            }
        }
    }

    private SecretKey key(boolean create) throws Exception {
        var keys=KeyStore.getInstance("AndroidKeyStore");keys.load(null);
        if(keys.getKey(alias,null) instanceof SecretKey existing)return existing;
        if(!create || keys.containsAlias(alias))throw new GeneralSecurityException("Unlock-key sealing key unavailable");
        var generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());return generator.generateKey();
    }
    private static void wipe(byte[] bytes) { if(bytes!=null)Arrays.fill(bytes,(byte)0); }
}
