package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.Base64;
import java.util.UUID;
import org.junit.Test;

public class NativeNearbyGattProbeWireTest {
    @Test public void opaqueCommandAndEventRequireTheExactRequestAndEpoch() {
        UUID id=UUID.randomUUID(),epoch=UUID.randomUUID();byte[] payload={7,1,2};
        try(var request=new NativeNearbyGattProbeWire.Request(id,epoch,10000,payload);
                var parsed=NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(request))) {
            payload[1]=9;assertArrayEquals(new byte[]{7,1,2},parsed.data());
            assertEquals(id,parsed.id);assertEquals(epoch,parsed.epoch);assertEquals(10000,parsed.deadline);
            String event=NativeNearbyGattProbeWire.event(request,"NATIVE_NEARBY_RESPONSE_RECEIVED",new byte[]{7,8});
            try(var result=NativeNearbyGattProbeWire.result(event,id,epoch)) { assertArrayEquals(new byte[]{7,8},result.data()); }
            assertThrows(IllegalArgumentException.class,()->NativeNearbyGattProbeWire.result(event,UUID.randomUUID(),epoch));
            assertThrows(IllegalArgumentException.class,()->NativeNearbyGattProbeWire.result(event,id,UUID.randomUUID()));
            assertFalse(parsed.toString().contains(id.toString()));
        }
    }
    @Test public void malformedBoundsIdentitiesAndEventLengthsAreRejected() {
        UUID id=UUID.randomUUID(),epoch=UUID.randomUUID();
        for(byte[] data:new byte[][]{new byte[0],new byte[]{7},new byte[]{2,1},new byte[4097]})
            assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattProbeWire.Request(id,epoch,10000,data));
        assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattProbeWire.Request(id,epoch,-1,new byte[]{7,1}));
        assertThrows(IllegalArgumentException.class,()->NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.COMMAND+"a:b:c:d"));
        for(int size:new int[]{0,34,4097+115}) {
            String event=NativeNearbyGattProbeWire.EVENT+Base64.getEncoder().encodeToString(new byte[size]);
            assertThrows(IllegalArgumentException.class,()->NativeNearbyGattProbeWire.result(event,id,epoch));
        }
    }
    @Test public void conversationCommandsAndSequencedContinuationsAreSeparateFromSingleReplies() {
        UUID id=UUID.randomUUID(),epoch=UUID.randomUUID();byte[] data={7,1};
        try(var conversation=new NativeNearbyGattProbeWire.Request(id,epoch,10000,data,true);
                var request=NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(conversation))) {
            assertTrue(request.conversation);
            assertTrue(NativeNearbyGattProbeWire.command(request).startsWith(NativeNearbyGattProbeWire.CONVERSATION));
            String event=NativeNearbyGattProbeWire.event(request,"NATIVE_NEARBY_MESSAGE_RECEIVED",data);
            try(var message=NativeNearbyGattProbeWire.result(event,id,epoch)) { assertArrayEquals(data,message.data()); }
        }
        try(var single=new NativeNearbyGattProbeWire.Request(id,epoch,10000,data);
                var request=NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(single))) {
            assertFalse(request.conversation);
        }
        for(byte[] payload:new byte[][]{{7,2},new byte[0]})
            try(var next=new NativeNearbyGattProbeWire.Continuation(id,epoch,1,payload);
                    var parsed=NativeNearbyGattProbeWire.continuation(NativeNearbyGattProbeWire.next(next))) {
                assertEquals(id,parsed.id);assertEquals(epoch,parsed.epoch);assertEquals(1,parsed.sequence);
                assertArrayEquals(payload,parsed.data());assertFalse(parsed.toString().contains(id.toString()));
                assertThrows(IllegalArgumentException.class,()->NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.next(next)));
            }
        for(int sequence:new int[]{0,5})
            assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattProbeWire.Continuation(id,epoch,sequence,data));
        for(byte[] payload:new byte[][]{null,new byte[]{7},new byte[]{2,1},new byte[4097]})
            assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattProbeWire.Continuation(id,epoch,1,payload));
        assertFalse(NativeNearbyGattProbeWire.isRequest(null));
        assertFalse(NativeNearbyGattProbeWire.isRequest(NativeNearbyGattProbeWire.NEXT));
    }
}
