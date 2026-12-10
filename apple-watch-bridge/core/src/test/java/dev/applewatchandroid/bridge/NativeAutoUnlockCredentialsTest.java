package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockCredentialsTest {
    private final UUID session=UUID.fromString("00112233-4455-4677-8899-aabbccddeeff");
    private final byte[] local,peer;
    public NativeAutoUnlockCredentialsTest() {
        try(var a=NativeAutoUnlockLocalKey.generate(new SecureRandom());var b=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            local=a.record();peer=b.record();
        }
    }
    private Map<String,Object> values() throws Exception {
        var values=new LinkedHashMap<String,Object>();values.put("version",1L);values.put("state","PAIRED");
        values.put("session",session.toString());values.put("peerRecord",peer.clone());values.put("secret",new byte[32]);
        values.put("localKeyHash",MessageDigest.getInstance("SHA-256").digest(local));values.put("rangingToken",new byte[64]);return values;
    }
    private NativeAutoUnlockCredentials read(Map<String,Object> values) {
        return NativeAutoUnlockCredentials.decode(AppleBinaryPropertyList.encode(values),local);
    }

    @Test public void readsCompletedEnrollmentWithoutReturningMutableInternalState() throws Exception {
        try(var saved=read(values())) {
            assertEquals(session,saved.session());assertArrayEquals(peer,saved.peerRecord());
            byte[] secret=saved.secret(),ranging=saved.rangingToken(),key=saved.peerRecord();secret[0]=1;ranging[0]=1;key[0]=1;
            assertArrayEquals(new byte[32],saved.secret());assertArrayEquals(new byte[64],saved.rangingToken());assertArrayEquals(peer,saved.peerRecord());
            assertEquals("NativeAutoUnlockCredentials[valuesRedacted=true]",saved.toString());
        }
    }
    @Test public void pendingOrPartialMaterialIsNeverTreatedAsAnEnrollment() throws Exception {
        var pending=values();pending.put("state","PENDING");pending.remove("rangingToken");
        assertThrows(IllegalArgumentException.class,()->read(pending));
        for(String field:values().keySet()) {
            var partial=values();partial.remove(field);assertThrows(IllegalArgumentException.class,()->read(partial));
        }
    }
    @Test public void enrollmentIsBoundToThePersistedLocalSigningRecord() throws Exception {
        byte[] bytes=AppleBinaryPropertyList.encode(values());
        try(var other=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockCredentials.decode(bytes,other.record()));
        }
        var reflected=values();reflected.put("peerRecord",local.clone());assertThrows(IllegalArgumentException.class,()->read(reflected));
    }
    @Test public void rejectsWrongShapesVersionsAndSessionIdentifiers() throws Exception {
        for(var invalid:Map.<String,Object>of("version",2L,"state","PENDING","session","not-a-uuid",
                "secret",new byte[31],"rangingToken",new byte[63],"localKeyHash",new byte[31],"peerRecord",new byte[73]).entrySet()) {
            var values=values();values.put(invalid.getKey(),invalid.getValue());assertThrows(IllegalArgumentException.class,()->read(values));
        }
        for(String id:new String[]{"00000000-0000-0000-0000-000000000000","112233-4455-4677-8899-aabbccddeeff"}) {
            var values=values();values.put("session",id);assertThrows(IllegalArgumentException.class,()->read(values));
        }
        var extra=values();extra.put("authorizationAvailable",true);assertThrows(IllegalArgumentException.class,()->read(extra));
    }
    @Test public void boundsUntrustedInputAndErasesClosedCredentials() throws Exception {
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockCredentials.decode(new byte[4097],local));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockCredentials.decode(new byte[0],local));
        var saved=read(values());saved.close();saved.close();
        assertThrows(IllegalArgumentException.class,saved::secret);assertThrows(IllegalArgumentException.class,saved::rangingToken);
        assertThrows(IllegalArgumentException.class,saved::peerRecord);assertThrows(IllegalArgumentException.class,saved::session);
    }
}
