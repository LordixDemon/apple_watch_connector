package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class CallRelaySessionTest {
    private final UUID id=UUID.randomUUID();
    private CallRelayCodec.Call call(int state) {
        return new CallRelayCodec.Call(id,state,"Synthetic caller","5550100","com.apple.coretelephony","Android",
                false,1_700_000_000_000L,state==1?1_700_000_001_000L:0,true,true,false);
    }
    private static byte[] control(int type,UUID id) {
        var p=new CallProtoWire.Pb().integer(1,type);
        if(id!=null)p.text(2,id.toString());return p.data();
    }
    private static long type(byte[] message) { return CallProtoWire.Proto.parse(message).integer(1,-1); }
    @Test public void nativeRingingStateMustNotBeReplacedWithDisconnecting() {
        // 21S71 CSDRelayCall initializes incoming calls to 4; TUStringForCallStatus names 5 Disconnecting.
        var output=new CallRelaySession().update(new CallRelayCodec.Snapshot(true,List.of(call(4))),1);
        assertTrue(output.messages().stream().anyMatch(m->type(m)==1));
        byte[] reset=output.messages().stream().filter(m->type(m)==23).findFirst().orElseThrow();
        var state=CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(reset).bytes(14));
        assertEquals(4,state.integer(2,-1));
        assertEquals(4,CallRelayCodec.INCOMING);
    }
    @Test public void repeatedPhoneContextReadsDuringCallRemovalDoNotRecreateEndedCall() {
        var session = new CallRelaySession();
        session.update(new CallRelayCodec.Snapshot(true, List.of(call(CallRelayCodec.INCOMING))), 1);
        var ended = session.update(new CallRelayCodec.Snapshot(true, List.of(call(CallRelayCodec.ENDED))), 2);
        assertTrue(ended.messages().stream().anyMatch(message -> type(message) == 6));
        for (int i = 0; i < 5; i++) {
            var reply = session.receive(control(28, null), "open-" + i, 3 + i);
            assertEquals(List.of(33L, 23L), reply.messages().stream().map(CallRelaySessionTest::type).toList());
            assertNull(CallProtoWire.Proto.parse(reply.messages().get(1)).field(14));
            assertNull(reply.control());
        }
    }

    @Test public void contextAdvertisesTheNativeSystemTelephonyProvider() {
        // 21S71 -[TUCallProvider isTelephonyProvider] compares this exact identifier.
        var context=CallProtoWire.Proto.parse(CallRelayCodec.context(new CallRelayCodec.Snapshot(true,List.of()),1));
        var provider=CallProtoWire.Proto.parse(context.bytes(35));
        assertEquals("com.apple.coretelephony",provider.text(1,""));
    }
    @Test public void connectedDateUsesAppleReferenceDateButEnvelopeTimeRemainsUnix() {
        var active=call(CallRelayCodec.ACTIVE);
        var state=CallProtoWire.Proto.parse(CallRelayCodec.state(new CallRelayCodec.Snapshot(true,List.of(active)),false,1_700_000_005_000L,UUID::toString));
        var model=CallProtoWire.Proto.parse(state.bytes(14));
        assertEquals(721_692_801.0,model.decimal(11,-1),0);
        assertEquals(1_700_000_005.0,state.decimal(22,-1),0);
        var ringing=CallProtoWire.Proto.parse(CallRelayCodec.incoming(call(CallRelayCodec.INCOMING),1_700_000_005_000L));
        assertEquals(1_700_000_000.0,ringing.decimal(21,-1),0);
    }
    @Test public void omittedNativeMuteBooleanMeansUnmute() {
        byte[] message=new CallProtoWire.Pb().integer(1,38).text(2,id.toString()).data();
        assertEquals(Boolean.FALSE,CallRelayCodec.control(message).muted());
    }
    @Test public void androidCallingAppsUseThePhoneRelayAdapterAndKeepTheirLabel() {
        var appCall=new CallRelayCodec.Call(id,4,"Synthetic caller","5550100","example.calling.app","Calling app",
                false,1,0,false,false,false);
        var incoming=CallProtoWire.Proto.parse(CallRelayCodec.incoming(appCall,1));
        var provider=CallProtoWire.Proto.parse(incoming.bytes(38));
        assertEquals("com.apple.coretelephony",provider.text(1,""));
        assertEquals("Calling app",provider.text(2,""));
        var state=CallProtoWire.Proto.parse(CallRelayCodec.state(new CallRelayCodec.Snapshot(true,List.of(appCall)),true,1,UUID::toString));
        var call=CallProtoWire.Proto.parse(state.bytes(14));
        assertEquals("com.apple.coretelephony",CallProtoWire.Proto.parse(call.bytes(20)).text(1,""));
        assertEquals(id.toString(),call.text(1,""));
    }
    @Test public void nativeIncomingUsesPhoneContinuityDataSchemaAndExplicitAudioLimit() {
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D,IdsApplicationRoute.forTopic(CallRelayCodec.TOPIC).idsProtectionClass);
        var p=CallProtoWire.Proto.parse(CallRelayCodec.incoming(call(CallRelayCodec.INCOMING),1_700_000_002_000L));
        assertEquals(1,p.integer(1,-1));assertEquals(id.toString(),p.text(2,""));
        assertEquals(3,p.integer(18,-1));assertEquals(1,p.integer(24,-1));
        assertEquals("5550100",CallProtoWire.Proto.parse(p.bytes(33)).text(2,""));
        assertEquals(1_700_000_000.0,p.decimal(21,0),0.0);
        assertEquals(1_700_000_002.0,p.decimal(22,0),0.0);
    }
    @Test public void snapshotRoundTripRejectsForeignShapeAndDuplicateCallIdentity() {
        var snapshot=new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING)));
        assertEquals(snapshot,CallRelayCodec.Snapshot.decode(snapshot.encode()));
        assertThrows(IllegalArgumentException.class,()->new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING),call(1))));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.Snapshot.decode(AppleBinaryPropertyList.encode(Map.of("calls",List.of()))));
    }
    @Test public void genuineAndroidTransitionsRingOnceThenConnectAndEnd() {
        var s=new CallRelaySession();var ring=new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING)));
        assertTrue(s.update(ring,1).messages().stream().anyMatch(m->type(m)==1));
        assertTrue(s.update(ring,2).messages().isEmpty());
        assertTrue(s.update(new CallRelayCodec.Snapshot(true,List.of(call(1))),3).messages().stream().anyMatch(m->type(m)==8));
        assertTrue(s.update(new CallRelayCodec.Snapshot(true,List.of()),4).messages().stream().anyMatch(m->type(m)==6));
        assertNull(s.receive(control(9,id),"late-control",5).control());
    }
    @Test public void firstObservedActiveCallUsesNativeResetToCreateMissingWatchCall() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),1);
        var active=new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.ACTIVE)));
        var output=s.update(active,2);
        assertTrue(output.messages().stream().anyMatch(m->type(m)==23));
        assertFalse(output.messages().stream().anyMatch(m->type(m)==1 || type(m)==3));
        byte[] reset=output.messages().stream().filter(m->type(m)==23).findFirst().orElseThrow();
        assertEquals(CallRelayCodec.ACTIVE,CallProtoWire.Proto.parse(
                CallProtoWire.Proto.parse(reset).bytes(14)).integer(2,-1));
        assertTrue(s.update(active,3).messages().isEmpty());
        assertArrayEquals(control(9,id),s.receive(control(9,id),"end-observed-call",4).control());
    }
    @Test public void firstObservedHeldCallAlsoCreatesMissingWatchCall() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),1);
        var output=s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.HELD))),2);
        assertTrue(output.messages().stream().anyMatch(m->type(m)==23));
        assertFalse(output.messages().stream().anyMatch(m->type(m)==1 || type(m)==3));
    }
    @Test public void normallyAnnouncedCallDoesNotResetWhenAnswered() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING))),1);
        var output=s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.ACTIVE))),2);
        assertTrue(output.messages().stream().anyMatch(m->type(m)==8));
        assertTrue(output.messages().stream().anyMatch(m->type(m)==26));
        assertFalse(output.messages().stream().anyMatch(m->type(m)==23));
    }
    @Test public void controlsRequireCurrentCallAndCannotReplayWithinEpoch() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING))),1);
        byte[] message=control(9,id);
        assertArrayEquals(message,s.receive(message,"message-1",2).control());
        assertNull(s.receive(message,"message-1",3).control());
        assertNull(s.receive(control(9,UUID.randomUUID()),"message-2",4).control());
        assertEquals(2,s.receive(control(28,null),"context-request",5).messages().size());
    }
    @Test public void malformedOrAmbiguousControlNeverBecomesAndroidAction() {
        byte[] repeated=new CallProtoWire.Pb().integer(1,9).integer(1,4).text(2,id.toString()).data();
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.control(repeated));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.control(control(9,null)));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.control(new byte[]{8,(byte)128}));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.control(new CallProtoWire.Pb().integer(1,Long.MAX_VALUE).data()));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.control(new CallProtoWire.Pb().integer(1,38).text(2,id.toString()).integer(40,2).data()));
    }
    @Test public void repeatedContextReadsAndCompletedCallsCannotExhaustCallControlStorage() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING))),1);
        for(int i=0;i<1000;i++)assertEquals(2,s.receive(control(28,null),"context-"+i,2).messages().size());
        assertNotNull(s.receive(control(9,id),"reject",3).control());
        s.update(new CallRelayCodec.Snapshot(true,List.of()),4);
        assertNull(s.receive(control(9,id),"reject",5).control());
        for(int i=0;i<1000;i++) {
            UUID next=UUID.randomUUID();var c=new CallRelayCodec.Call(next,CallRelayCodec.INCOMING,"Test","5550100","com.apple.coretelephony","Android",false,1,0,false,false,false);
            s.update(new CallRelayCodec.Snapshot(true,List.of(c)),6);
            assertNotNull(s.receive(control(9,next),"new-call-control-"+i,7).control());
        }
    }
    @Test public void callObservationsDoNotFillSideEffectLedgerOrEvictOutstandingOperations() {
        var tracker=new OperationalRequestTracker(3,ignored->{ });UUID epoch=tracker.newEpoch();
        var pending=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,60_000,"PING_WATCH");
        assertTrue(tracker.accept(pending,1,()->true));
        String command=CallRelayCodec.SNAPSHOT+Base64.getEncoder().encodeToString(new CallRelayCodec.Snapshot(true,List.of()).encode());
        for(int i=0;i<1000;i++) {
            var request=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,60_000,command);
            assertTrue(tracker.accept(request,2,()->true));tracker.callStateConsumed(request);
        }
        assertTrue(tracker.canSend(pending,3));
    }
}
