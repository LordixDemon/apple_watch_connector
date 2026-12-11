package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

public final class WorldClockOutboundQueueTest {
    @Test
    public void citiesUseNativePreferencesAndKeepDeliveryReceiptIdentity() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            String command =
                    NativeWorldClockCodec.command(
                            List.of(
                                    new NativeWorldClockCodec.City(
                                            "Test City", "UTC", "ZZ", "Test Region")));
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
                assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, outbound.topic);
                assertEquals(0, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                var message = PairedSyncCodec.decodeInbound(outbound.payload);
                try {
                    assertEquals(NativeWorldClockCodec.DOMAIN, message.domain);
                } finally {
                    message.destroy();
                }
            } finally {
                java.util.Arrays.fill(outbound.payload, (byte) 0);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }
}
