package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class CallDialTest {
    private final UUID id=UUID.randomUUID();
    private final long now=1_800_000_000_000L;
    private byte[] dial(String number,String raw,String provider,long sent) {
        return new CallProtoWire.Pb().integer(1,2).text(2,id.toString()).text(3,raw).integer(39,0).integer(24,1)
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
        assertEquals(new CallRelayCodec.Dial(id,"5550100",now,true),CallRelayCodec.dial(dial(now),now));
        for(long sent:new long[]{now-30_001,now+5_001})assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial(sent),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("5550100","5550101",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("https://example.invalid","https://example.invalid",CallRelayCodec.TELEPHONY_PROVIDER,now),now));
        assertThrows(IllegalArgumentException.class,()->CallRelayCodec.dial(dial("5550100","5550100","example.voip",now),now));
    }
    @Test public void unavailablePhoneRejectsWithoutProducingAndroidAction() {
        var s=new CallRelaySession();var result=s.receive(dial(now),"dial",now);
        assertNull(result.control());assertEquals(18,type(result.messages().get(0)));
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
        assertEquals(id.toString(),p.text(2,""));assertEquals(1,p.integer(24,-1));assertEquals(1,p.integer(25,-1));
        assertTrue(s.update(new CallRelayCodec.Snapshot(true,List.of(call(1))),now+2).messages().stream().anyMatch(m->type(m)==8));
    }
    @Test public void androidPlacementFailureReturnsNativeDialFailure() {
        var s=new CallRelaySession();s.update(new CallRelayCodec.Snapshot(true,List.of()),now);
        s.receive(dial(now),"dial",now);
        assertTrue(s.update(new CallRelayCodec.Snapshot(true,List.of(call(6))),now+1).messages().stream().anyMatch(m->type(m)==18));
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
        return new CallProtoWire.Pb().integer(1,2).text(2,id.toString()).text(3,"5550100")
                .bytes(33,new CallProtoWire.Pb().integer(1,2).text(2,"5550100").data())
                .bytes(38,new CallProtoWire.Pb().text(1,CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22,now/1000.0).data();
    }

}
