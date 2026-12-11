package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import org.junit.Test;

public class NativeAutoUnlockLocalKeyTest {
    @Test public void persistedKeyRestoresSameSigningIdentityAndPublicRecord() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom());var restored=NativeAutoUnlockLocalKey.decode(key.encode())) {
            assertArrayEquals(key.seed(),restored.seed());assertArrayEquals(key.record(),restored.record());
            assertEquals(10,key.record()[38]);assertEquals(73,key.record().length);assertEquals(106,key.encode().length);
        }
    }
    @Test public void corruptedSeedRecordVersionAndLengthAreRejected() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(int offset:new int[]{0,1,35,74}) {
                byte[] bytes=key.encode();bytes[offset]^=1;
                assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockLocalKey.decode(bytes));
            }
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockLocalKey.decode(new byte[105]));
        }
    }
    @Test public void callerCannotMutateStoredKeyAndCloseRemovesAccess() {
        var key=NativeAutoUnlockLocalKey.generate(new SecureRandom());byte[] expected=key.record();
        Arrays.fill(key.record(),(byte)0);Arrays.fill(key.encode(),(byte)0);assertArrayEquals(expected,key.record());
        key.close();key.close();assertThrows(IllegalStateException.class,key::seed);assertThrows(IllegalStateException.class,key::encode);
    }
}
