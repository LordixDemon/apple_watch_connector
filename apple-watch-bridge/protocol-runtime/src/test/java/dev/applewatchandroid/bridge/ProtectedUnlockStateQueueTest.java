package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import org.junit.Test;

public final class ProtectedUnlockStateQueueTest {
    @Test public void enrollmentQueuesOnlyAnAlreadySealedClassAProtobuf() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(1);
        byte[] sealed = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[4], "sed", new byte[16]));
        String command = NativeAutoUnlockWire.SEALED_PREFLIGHT + Base64.getEncoder().encodeToString(sealed);
        try {
            var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                    BridgeClock.elapsedRealtime() + 60_000, command);
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(NativeAutoUnlockEnvelope.TOPIC, outbound.topic);
                assertEquals(NativeAutoUnlockEnvelope.PROTOBUF_TYPE, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                assertArrayEquals(sealed, outbound.payload);
            } finally { Arrays.fill(outbound.payload, (byte) 0); }
            assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.SEALED_PREFLIGHT
                    + Base64.getEncoder().encodeToString(NativeAutoUnlockWire.preflight(UUID.randomUUID()))));
        } finally { ProtocolHost.OPERATIONAL_REQUESTS.disconnect(); Arrays.fill(sealed, (byte) 0); }
    }
}
