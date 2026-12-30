package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import org.junit.Test;

public final class EventKitCalendarRuntimeTest {
    private static final long START = 1_798_070_400_000L;

    private static String command() {
        var calendar = new EventKitCalendarCommand.Calendar(1L, "Personal", 0xff0088ff, true);
        var event = new EventKitCalendarCommand.Event(1L, 1L, "Standup", "Notes", "Room",
                false, START, START + 3_600_000L, "", 0, 0);
        return EventKitCalendarCommand.command(
                new EventKitCalendarCommand.Snapshot(List.of(calendar), List.of(event)));
    }

    @Test
    public void hostRoutesCalendarRequestWithExtendedTrackerDeadlineAndRejectsProbe() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(2);
        long now = BridgeClock.elapsedRealtime();
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                now + EventKitCalendarCommand.REQUEST_TIMEOUT_MS, command());
        try {
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(NativeEventKitSyncCodec.TOPIC, outbound.topic);
                assertEquals(EventKitSyncProtocol.START, outbound.protobufType);
                assertTrue(outbound.dataFrame);
                assertEquals(0, outbound.payload.length);
                assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.isPending(request, now));
            } finally {
                outbound.destroy();
            }
            assertFalse(OperationalCommandPolicy.isAllowed("EVENTKIT_SYNC_PROBE"));
            assertThrows(IllegalArgumentException.class, () -> new BridgeCommandCodec.Request(
                    UUID.randomUUID(), epoch, now + 60_000L, "EVENTKIT_SYNC_PROBE"));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void sessionTimeoutAlwaysFitsInsideRequestBudget() {
        long now = 1_000_000L;
        var epoch = UUID.randomUUID();
        var command = command();
        assertEquals(100.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + EventKitCalendarCommand.REQUEST_TIMEOUT_MS), now), 0.0);
        assertEquals(98.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 100_000L), now), 0.0);
        assertEquals(90.0, ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 92_000L), now), 0.0);
        assertThrows(IllegalStateException.class, () -> ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now + 91_999L), now));
        assertThrows(IllegalStateException.class, () -> ModernIdsAppServiceBridge.eventKitSessionTimeoutSeconds(
                request(epoch, command, now), now));
    }

    private static BridgeCommandCodec.Request request(UUID epoch, String command, long deadline) {
        return new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, command);
    }
}
