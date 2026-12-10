package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

public final class NativeTimerOutboundQueueTest {
    @Test
    public void typedTimerRequestsUseNearbyExecuteAndPreserveTheOperationalRequestIdentity() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            String command =
                    NativeTimerIntentCodec.command(
                            new NativeTimerIntentCodec.Request(
                                    NativeTimerIntentCodec.Action.SEARCH, null, 0, null));
            var request =
                    new BridgeCommandCodec.Request(
                            UUID.randomUUID(),
                            epoch,
                            BridgeClock.elapsedRealtime() + 60000,
                            command);
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(IdsApplicationRoute.SIRI_DEVICE_SERVICE, outbound.topic);
                assertEquals(4, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                var value = (Map<?, ?>) ClockIntentEnvelope.decode(outbound.payload);
                assertEquals("HandleIntent", value.get("$class"));
                assertEquals(request.id(), UUID.fromString((String) value.get("aceId")));
            } finally {
                java.util.Arrays.fill(outbound.payload, (byte) 0);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }
}
