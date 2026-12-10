package dev.applewatchandroid.bridge;

import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SmsRelayOutboundQueueTest {
    @Test public void carrierResultsUseWatchDictionaryAndKeepOperationForAppReceipt() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(2);
        try {
            for (boolean sent : new boolean[]{true, false}) {
                String command = NativeSmsOutgoingCodec.resultCommand(UUID.randomUUID(), sent);
                var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                        BridgeClock.elapsedRealtime() + 60000, command);
                ProtocolHost.queueStructuredRequest(request, queue);
                var outbound = queue.remove();
                try {
                    assertEquals(request, outbound.request);
                    assertEquals(IdsApplicationRoute.WATCH_SMS_SERVICE, outbound.topic);
                    assertEquals(-1, outbound.protobufType);
                    assertTrue(outbound.dataFrame);
                    assertArrayEquals(NativeSmsOutgoingCodec.resultPayload(command), outbound.payload);
                } finally { java.util.Arrays.fill(outbound.payload, (byte) 0); }
            }
        } finally { ProtocolHost.OPERATIONAL_REQUESTS.disconnect(); }
    }

    @Test public void typedSmsRequestKeepsReceiptIdentityAndUsesDictionaryService() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            var sms = new NativeSmsRelayCodec.Incoming(UUID.randomUUID(), "5550100", "5550199",
                    1793750400125L, "ca", "Synthetic SMS fixture");
            var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, BridgeClock.elapsedRealtime() + 60000,
                    NativeSmsRelayCodec.command(sms));
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            assertEquals(request, outbound.request);
            assertEquals(IdsApplicationRoute.WATCH_SMS_SERVICE, outbound.topic);
            assertEquals(-1, outbound.protobufType);
            assertTrue(outbound.dataFrame);
            assertArrayEquals(NativeSmsRelayCodec.incoming(sms), outbound.payload);
            assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime()));
            java.util.Arrays.fill(outbound.payload, (byte) 0);
        } finally { ProtocolHost.OPERATIONAL_REQUESTS.disconnect(); }
    }
}
