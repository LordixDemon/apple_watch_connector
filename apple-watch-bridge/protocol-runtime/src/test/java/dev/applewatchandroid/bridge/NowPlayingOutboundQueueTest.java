package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import static org.junit.Assert.*;

public class NowPlayingOutboundQueueTest {
    @Test public void aMediaBurstLeavesRoomForUnrelatedCommands() {
        var tracker = new OperationalRequestTracker(1, ignored -> {});
        UUID epoch = tracker.newEpoch();
        var snapshot = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 61_000,
                NowPlayingCodec.SNAPSHOT + java.util.Base64.getEncoder().encodeToString(NowPlayingCodec.State.empty().encode()));
        assertTrue(tracker.accept(snapshot, 1000, () -> true));
        tracker.mediaConsumed(snapshot);
        var ping = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 61_000, "PING_WATCH");
        assertTrue(tracker.accept(ping, 1001, () -> true));
    }

    @Test public void aBlockedTransportRetainsOnlyNewestSnapshotWithoutDroppingAControlReply() {
        var epoch=ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue=new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            long deadline=BridgeClock.elapsedRealtime()+60000;
            var reply=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,deadline,
                    NowPlayingCodec.RESULT+java.util.Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(java.util.Map.of("success",true))));
            ProtocolHost.queueStructuredRequest(reply,queue);
            ProtocolHost.OutboundAppMessage previous=null;
            for(int i=0;i<1000;i++) {
                var state=new NowPlayingCodec.State("40000000-0000-0000-0000-000000000004","test.player","Test player",
                        "Fixture track "+i,"Fixture artist","Fixture album",180000,0,1,700000000+i,List.of(1L,2L,5L),0,0,.5,new byte[]{1,2,3});
                var request=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,deadline,
                        NowPlayingCodec.SNAPSHOT+java.util.Base64.getEncoder().encodeToString(state.encode()));
                ProtocolHost.queueStructuredRequest(request,queue);
                assertEquals(2,queue.size());
                if(previous!=null) {
                    assertFalse(ProtocolHost.OPERATIONAL_REQUESTS.canSend(previous.request,BridgeClock.elapsedRealtime()));
                    assertArrayEquals(new byte[previous.payload.length],previous.payload);
                }
                previous=queue.stream().filter(m->m.request.command().startsWith(NowPlayingCodec.SNAPSHOT)).findFirst().orElseThrow();
                assertEquals("Fixture track "+i,NowPlayingCodec.State.decode(previous.payload).title());
            }
            assertEquals(reply,queue.remove().request);
            assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.canSend(reply,BridgeClock.elapsedRealtime()));
            assertEquals("Fixture track 999",NowPlayingCodec.State.decode(queue.remove().payload).title());
        } finally { ProtocolHost.OPERATIONAL_REQUESTS.disconnect(); }
    }
}
