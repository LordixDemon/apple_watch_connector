package dev.applewatchandroid.bridge;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ReconnectSyncGateTest {
    @Test public void reconnectGateCoalescesPerPairAndInterval() {
        var gate = new ReconnectSyncGate();
        assertTrue(gate.due("device-about", "pair-a", 1_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertFalse(gate.due("device-about", "pair-a", 60_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue(gate.due("other", "pair-a", 60_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue(gate.due("device-about", "pair-a", 1_000 + ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue("A different pair is never rate-limited by the previous one",
                gate.due("device-about", "pair-b", 2_000 + ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
    }
}
