package dev.applewatchandroid.bridge;

import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class CallHistoryDigestTest {
    @Test public void unchangedCallHistoryHasAStableDigest() {
        byte[] a = {1, 2, 3}, b = {4, 5};
        String first = CallHistoryDigest.of(List.of(a, b), Set.of("x", "y"));
        assertEquals(first, CallHistoryDigest.of(List.of(a.clone(), b.clone()), Set.of("y", "x")));
        assertNotEquals(first, CallHistoryDigest.of(List.of(b, a), Set.of("x", "y")));
        assertNotEquals(first, CallHistoryDigest.of(List.of(a, b), Set.of("x")));
        assertNotEquals(CallHistoryDigest.of(List.of(new byte[]{1, 2}, new byte[]{3}), Set.of()),
                CallHistoryDigest.of(List.of(new byte[]{1}, new byte[]{2, 3}), Set.of()));
    }
}
