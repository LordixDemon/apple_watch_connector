package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class CallDialTest {
    private final UUID id=UUID.fromString("abc00000-0000-4000-a000-000000000001");
    private final String nativeId="ABC00000-0000-4000-A000-000000000001";
    private final long now=1_800_000_000_000L;
    private byte[] dial(String number,String raw,String provider,long sent) {
        return new CallProtoWire.Pb().integer(1,2).text(2,nativeId).text(3,raw).integer(39,0).integer(24,1)
                .bytes(33,new CallProtoWire.Pb().integer(1,2).text(2,number).data())
                .bytes(38,new CallProtoWire.Pb().text(1,provider).data()).decimal(22,sent/1000.0).data();
    }
    private byte[] dial(long sent) { return dial("5550100","5550100",CallRelayCodec.TELEPHONY_PROVIDER,sent); }
    private byte[] end() { return new CallProtoWire.Pb().integer(1,9).text(2,id.toString()).data(); }
    private CallRelayCodec.Call call(int state) {
        return new CallRelayCodec.Call(id,state,"","5550100",CallRelayCodec.TELEPHONY_PROVIDER,"Android",true,now,0,false,true,false);
    }
    private long type(byte[] p) { return CallProtoWire.Proto.parse(p).integer(1,-1); }
    @Test public void onlyFreshNativePhoneNumbersCanBecomeDialRequests() {
        assertEquals(new CallRelayCodec.Dial(id,"5550100",now,true,nativeId),CallRelayCodec.dial(dial(now),now));
        for(long sent:new long[]{now-30_001,now+5_001})assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial(sent),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("5550100","5550101",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("https://example.invalid","https://example.invalid",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("*#06#","*#06#",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("*21*5550100#","*21*5550100#",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("5550100","5550100","example.voip",now),now));
        // watchOS 11+ control types up to 64 parse cleanly without throwing.
        byte[] watchOs11Control=new CallProtoWire.Pb().integer(1,56).text(2,id.toString()).data();
        assertEquals(56,CallRelayCodec.control(watchOs11Control).type());
    }
    @Test public void unavailablePhoneRejectsWithoutProducingAndroidAction() {
        var s=new CallRelaySession();var result=s.receive(dial(now),"dial",now);
        assertNull(result.control());assertEquals(18,type(result.messages().get(0)));
        assertEquals(nativeId,CallProtoWire.Proto.parse(result.messages().get(0)).text(2,""));
        s.update(new CallRelayCodec.Snapshot(true,List.of()),now+1);
        assertNull(s.receive(dial(now),"late-retransmission",now+2).control());
    }
    @Test public void retransmittedDialCannotPlaceTwiceAndPendingHangupIsScoped() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        assertArrayEquals(dial(now),s.receive(dial(now),"first",now).control());
        assertNull(s.receive(dial(now),"different-message-id",now+1).control());
        assertArrayEquals(end(),s.receive(end(),"cancel",now+2).control());
        assertNull(s.receive(end(),"cancel",now+3).control());
    }
    @Test public void androidObservationConfirmsDialWithPhoneAudioEndpoint() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        s.receive(dial(now),"dial",now);
        var update=s.update(new CallRelayCodec.Snapshot(true,List.of(call(3))),now+1);
        var p=CallProtoWire.Proto.parse(update.messages().stream().filter(m->type(m)==3).findFirst().orElseThrow());
        assertEquals(nativeId,p.text(2,""));assertEquals(1,p.integer(24,-1));assertEquals(1,p.integer(25,-1));
        assertTrue(s.update(new CallRelayCodec.Snapshot(true,List.of(call(1))),now+2).messages().stream().anyMatch(m->type(m)==8));
    }
    @Test public void androidPlacementFailureReturnsNativeDialFailure() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        s.receive(dial(now),"dial",now);
        var failure=message(s.update(new CallRelayCodec.Snapshot(true,List.of(call(6))),now+1),18);
        assertEquals(nativeId,failure.text(2,""));
        assertEquals(nativeId,CallProtoWire.Proto.parse(s.dialFailed(id,now+1)).text(2,""));
    }
    @Test public void watchAudioDialKeepsItsIdentifierThroughAndroidCallUpdates() {
        var session=new CallRelaySession();
        session.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        assertArrayEquals(watchDial(),session.receive(watchDial(),"dial",now,true).control());

        var dialing=new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.DIALING)));
        var first=session.update(dialing,now+1);
        assertEquals(nativeId,message(first,3).text(2,""));
        var reported=CallProtoWire.Proto.parse(message(first,26).bytes(14));
        assertEquals(nativeId,reported.text(1,""));
        assertEquals(CallRelayCodec.DIALING,reported.integer(2,-1));
        assertEquals(1,reported.integer(12,-1));
        assertTrue(session.update(dialing,now+2).messages().isEmpty());

        byte[] readContext=new CallProtoWire.Pb().integer(1,28).data();
        var reset=session.receive(readContext,"read-context",now+3);
        assertEquals(nativeId,CallProtoWire.Proto.parse(message(reset,23).bytes(14)).text(1,""));
        var active=session.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.ACTIVE))),now+4);
        assertEquals(nativeId,message(active,8).text(2,""));
        assertArrayEquals(end(),session.receive(end(),"end",now+5).control());
        var removed=session.update(new CallRelayCodec.Snapshot(true,List.of()),now+6);
        assertEquals(nativeId,message(removed,6).text(2,""));
    }
    private CallProtoWire.Proto message(CallRelaySession.Output output,int nativeType) {
        return CallProtoWire.Proto.parse(output.messages().stream().filter(m->type(m)==nativeType).findFirst().orElseThrow());
    }
    @Test public void watchAudioDialCannotPlaceBeforeMediaNegotiationExists() {
        var p=new CallProtoWire.Pb().integer(1,2).text(2,id.toString()).text(3,"5550100")
                .bytes(33,new CallProtoWire.Pb().integer(1,2).text(2,"5550100").data())
                .bytes(38,new CallProtoWire.Pb().text(1,CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22,now/1000.0).data();
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        var result=s.receive(p,"watch-audio-dial",now);
        assertNull(result.control());assertEquals(18,type(result.messages().get(0)));
    }
    @Test public void nativeWatchAudioDialStillRequiresAvailableIdlePhoneAndCannotReplay() {
        byte[] request=watchDial();var s=new CallRelaySession();
        assertNull(s.receive(request,"unavailable",now,true).control());
        s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        assertNull(s.receive(request,"retransmitted-after-error",now,true).control());
        s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        assertArrayEquals(request,s.receive(request,"native-invitation",now,true).control());
        assertNull(s.receive(request,"different-message-id",now+1,true).control());
        assertArrayEquals(end(),s.receive(end(),"pending-cancel",now+2).control());
        assertNull(s.receive(end(),"pending-cancel",now+3).control());
        s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of(call(CallRelayCodec.INCOMING))),now);
        assertNull(s.receive(request,"busy",now,true).control());
    }
    private byte[] watchDial() {
        return new CallProtoWire.Pb().integer(1,2).text(2,nativeId).text(3,"5550100")
                .bytes(33,new CallProtoWire.Pb().integer(1,2).text(2,"5550100").data())
                .bytes(38,new CallProtoWire.Pb().text(1,CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22,now/1000.0).data();
    }

}
