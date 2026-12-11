package dev.applewatchandroid.bridge;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Verified enrollment material only. Possession never authorizes an Android unlock. */
final class NativeAutoUnlockCredentials implements AutoCloseable {
    private final UUID session;
    private byte[] peer,secret,previous,ranging;

    private NativeAutoUnlockCredentials(UUID session,byte[] peer,byte[] secret,byte[] ranging) {
        this.session=session;this.peer=peer.clone();this.secret=secret.clone();this.ranging=ranging.clone();
    }

    /** Called only after the pair/IDS-bound Keystore container has authenticated. */
    static NativeAutoUnlockCredentials decode(byte[] plain,byte[] localRecord) {
        Object decoded=null;byte[] localPublic=null,peerPublic=null,hash=null;
        try {
            decoded=AppleBinaryPropertyList.decodeBounded(plain,4096);
            if(!(decoded instanceof Map<?,?> values)
                    || !values.keySet().equals(Set.of("version","state","session","peerRecord","secret","localKeyHash","rangingToken"))
                    || !Long.valueOf(1).equals(values.get("version")) || !"PAIRED".equals(values.get("state"))
                    || !(values.get("session") instanceof String id))throw invalid();
            UUID session=UUID.fromString(id);
            if(session.version()!=4 || session.variant()!=2 || !session.toString().equalsIgnoreCase(id))throw invalid();
            byte[] peer=bytes(values,"peerRecord",73),secret=bytes(values,"secret",32),ranging=bytes(values,"rangingToken",64);
            localPublic=NativeAutoUnlockKeyCodec.publicKey(localRecord);peerPublic=NativeAutoUnlockKeyCodec.publicKey(peer);
            hash=MessageDigest.getInstance("SHA-256").digest(localRecord);
            if(!MessageDigest.isEqual(hash,bytes(values,"localKeyHash",32)) || MessageDigest.isEqual(localPublic,peerPublic))throw invalid();
            return new NativeAutoUnlockCredentials(session,peer,secret,ranging);
        }catch(NoSuchAlgorithmException | RuntimeException rejected) { throw invalid(); }
        finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            for(byte[] bytes:new byte[][]{localPublic,peerPublic,hash})if(bytes!=null)Arrays.fill(bytes,(byte)0);
        }
    }

    UUID session() { requireOpen();return session; }
    byte[] peerRecord() { requireOpen();return peer.clone(); }
    byte[] secret() { requireOpen();return secret.clone(); }
    byte[] previousSecret() { requireOpen();return previous==null?null:previous.clone(); }
    NativeAutoUnlockCredentials rotated(byte[] current,byte[] previous) {
        requireOpen();
        if(current==null || current.length!=32 || previous==null || previous.length!=32)throw invalid();
        var result=new NativeAutoUnlockCredentials(session,peer,current,ranging);result.previous=previous.clone();return result;
    }
    byte[] rangingToken() { requireOpen();return ranging.clone(); }
    private void requireOpen() { if(secret==null)throw invalid(); }
    private static byte[] bytes(Map<?,?> values,String key,int size) {
        if(!(values.get(key) instanceof byte[] bytes) || bytes.length!=size)throw invalid();return bytes;
    }
    @Override public void close() {
        for(byte[] bytes:new byte[][]{peer,secret,previous,ranging})if(bytes!=null)Arrays.fill(bytes,(byte)0);
        peer=null;secret=null;previous=null;ranging=null;
    }
    @Override public String toString() { return "NativeAutoUnlockCredentials[valuesRedacted=true]"; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid saved native Watch enrollment"); }
}
