package dev.applewatchandroid.bridge;

import android.provider.CallLog;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Android call-log read-flag normalization and stable call-history digests.
 */
public final class CallHistorySyncTest {

    @Test
    public void missingReadFlagIsOnlyUnreadForMissedCalls() {
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.INCOMING_TYPE, null));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.OUTGOING_TYPE, null));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.REJECTED_TYPE, null));
        assertFalse(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, null));
        assertFalse(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, 0));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, 1));
    }

    @Test
    public void unchangedCallHistoryHasAStableDigest() {
        byte[] a = {1, 2, 3};
        byte[] b = {4, 5};
        String first = CallHistoryDigest.of(List.of(a, b), Set.of("x", "y"));
        assertEquals(first, CallHistoryDigest.of(List.of(a.clone(), b.clone()), Set.of("y", "x")));
        assertNotEquals(first, CallHistoryDigest.of(List.of(b, a), Set.of("x", "y")));
        assertNotEquals(first, CallHistoryDigest.of(List.of(a, b), Set.of("x")));
        assertNotEquals(
                CallHistoryDigest.of(List.of(new byte[]{1, 2}, new byte[]{3}), Set.of()),
                CallHistoryDigest.of(List.of(new byte[]{1}, new byte[]{2, 3}), Set.of()));
    }
}
