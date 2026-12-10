package dev.applewatchandroid.bridge;

import android.provider.CallLog;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AndroidCallHistorySourceTest {
    @Test public void missingReadFlagIsOnlyUnreadForMissedCalls() {
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.INCOMING_TYPE, null));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.OUTGOING_TYPE, null));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.REJECTED_TYPE, null));
        assertFalse(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, null));
        assertFalse(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, 0));
        assertTrue(AndroidCallHistorySource.isRead(CallLog.Calls.MISSED_TYPE, 1));
    }
}
