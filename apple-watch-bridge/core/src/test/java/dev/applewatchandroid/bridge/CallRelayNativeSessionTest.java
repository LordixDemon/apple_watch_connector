package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class CallRelayNativeSessionTest {
    private final UUID call=UUID.randomUUID(),peer=UUID.randomUUID();
    private byte[] incoming() {
        return CallRelayCodec.incoming(new CallRelayCodec.Call(call,4,"Test","5550100",
                CallRelayCodec.TELEPHONY_PROVIDER,"Android",false,1,0,false,false,false),2);
    }
    private byte[] control(int type,UUID id) { return new CallProtoWire.Pb().integer(1,type).text(2,id.toString()).data(); }
    private Map<?,?> dictionary(CallRelayNativeSession.Frame frame) {
        return (Map<?,?>)AppleBinaryPropertyList.decode(frame.payload());
    }
    private void assertPairedSessionAccept(Map<?,?> map) {
        // Native watchOS 10 accepts advertise these independently of their CSD context.
        assertArrayEquals(new byte[0],(byte[])map.get("b"));
        assertEquals(true,map.get("mi"));assertEquals(true,map.get("sqr"));assertEquals(true,map.get("cc"));
    }
    private byte[] response(Map<?,?> invite,UUID participant,byte[] context) {
        return AppleBinaryPropertyList.encode(Map.of("v",5L,"s",invite.get("s"),"p",participant.toString(),"c",context));
    }
    @Test public void incomingUsesNativeSessionInvitationRatherThanOrdinaryData() {
        var sessions=new CallRelayNativeSession();byte[] incoming=incoming();
        var frames=sessions.outgoing(incoming);assertEquals(1,frames.size());
        assertEquals(8,frames.get(0).command());var map=dictionary(frames.get(0));
        assertEquals(5L,map.get("v"));assertEquals(0L,map.get("t"));assertEquals(1L,map.get("ch"));
        assertEquals(true,map.get("cc"));assertEquals(true,map.get("pclm"));assertEquals(false,map.get("de"));
        assertArrayEquals(incoming,(byte[])map.get("c"));assertEquals(0,((byte[])map.get("b")).length);
        assertNotEquals(map.get("s"),map.get("p"));assertTrue(sessions.outgoing(incoming).isEmpty());
    }
    @Test public void nativeRejectRoutesToOriginalAndroidCallOnlyOnce() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        var state=new CallRelaySession();
        state.update(new CallRelayCodec.Snapshot(true,List.of(new CallRelayCodec.Call(call,4,"Test","5550100",
                CallRelayCodec.TELEPHONY_PROVIDER,"Android",false,1,0,false,false,false))),2);
        byte[] reject=control(9,call),envelope=response(invite,peer,reject);
        byte[] context=sessions.receive(10,envelope);assertArrayEquals(reject,context);
        assertArrayEquals(reject,state.receive(context,"native-reject",3).control());
        assertNull(sessions.receive(10,envelope));
        assertNull(state.receive(context,"native-reject",4).control());
    }
    @Test public void sessionCallAndParticipantMustAllMatchAndCannotSurviveReconnect() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        byte[] answer=control(4,call);
        assertNull(sessions.receive(9,response(invite,peer,control(4,UUID.randomUUID()))));
        var foreign=new HashMap<Object,Object>(invite);foreign.put("s",UUID.randomUUID().toString());
        assertNull(sessions.receive(9,response(foreign,peer,answer)));
        assertArrayEquals(answer,sessions.receive(9,response(invite,peer,answer)));
        var foreignParticipant=(Map<?,?>)AppleBinaryPropertyList.decode(response(invite,UUID.randomUUID(),control(9,call)));
        var data=new HashMap<Object,Object>(foreignParticipant);data.put("i",data.remove("c"));
        assertNull(sessions.receive(12,AppleBinaryPropertyList.encode(data)));
        assertNull(new CallRelayNativeSession().receive(9,response(invite,peer,answer)));
    }
    @Test public void phoneHangupCancelsPendingInvitationAndKeepsOrdinaryStateMessage() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        var frames=sessions.outgoing(control(6,call));assertEquals(2,frames.size());
        assertEquals(0,frames.get(0).command());assertEquals(11,frames.get(1).command());
        var cancel=dictionary(frames.get(1));assertEquals(invite.get("s"),cancel.get("s"));assertEquals(invite.get("p"),cancel.get("p"));
        assertNull(sessions.receive(9,response(invite,peer,control(4,call))));
    }
    @Test public void acceptedSessionCarriesEndAsSessionData() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        sessions.receive(9,response(invite,peer,control(4,call)));
        var end=sessions.outgoing(control(6,call)).get(1);assertEquals(12,end.command());
        assertArrayEquals(control(6,call),(byte[])dictionary(end).get("i"));assertFalse(dictionary(end).containsKey("c"));
    }
    @Test public void malformedEnvelopesCannotBecomeControls() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        assertThrows(IllegalArgumentException.class,()->sessions.receive(9,new byte[512*1024+1]));
        assertThrows(IllegalArgumentException.class,()->sessions.receive(9,AppleBinaryPropertyList.encode(
                Map.of("v",5L,"s","1-1-1-1-1","p",peer.toString(),"c",control(4,call)))));
        assertThrows(IllegalArgumentException.class,()->sessions.receive(9,AppleBinaryPropertyList.encode(
                Map.of("v",5L,"s",invite.get("s"),"p",peer.toString(),"c",new byte[]{8,(byte)128}))));
    }
    @Test public void dialedStateDoesNotPretendMediaNegotiationAccepted() {
        var sessions=new CallRelayNativeSession();UUID session=UUID.randomUUID();
        byte[] dial=control(2,call);
        assertArrayEquals(dial,sessions.receive(8,AppleBinaryPropertyList.encode(
                Map.of("v",5L,"s",session.toString(),"p",peer.toString(),"c",dial))));
        var frames=sessions.outgoing(control(3,call));assertEquals(1,frames.size());assertEquals(0,frames.get(0).command());
        assertEquals(10,sessions.outgoing(control(6,call)).get(1).command());
    }
    @Test public void androidPlacementFailureDeclinesWatchDialSession() {
        var sessions=new CallRelayNativeSession();var invite=Map.of("s",UUID.randomUUID().toString());
        sessions.receive(8,response(invite,peer,control(2,call)));
        var frames=sessions.outgoing(CallRelayCodec.dialFailed(call.toString(),1));
        assertEquals(10,frames.get(1).command());
        assertEquals(invite.get("s").toUpperCase(Locale.ROOT),dictionary(frames.get(1)).get("s"));
    }
    @Test public void nativeMediaAnswerWithoutCallUuidRemainsBoundToIncomingCallSession() {
        var sessions=new CallRelayNativeSession();sessions.prepareMedia(call,0x10203040L);
        var invite=dictionary(sessions.outgoing(incoming()).get(0));byte[] offered=(byte[])invite.get("c");
        assertEquals(0,CallProtoWire.Proto.parse(offered).integer(24,-1));
        assertTrue(CallMediaNegotiationCodec.fromRelay(offered).supportsOpus());
        UUID session=UUID.fromString((String)invite.get("s"));assertEquals(Set.of(session),sessions.mediaSessionIds());
        assertNull(sessions.receive(9,response(invite,peer,CallMediaNegotiationCodec.answer(42,1))));
        assertEquals(new CallRelayNativeSession.Media(call,session,0x10203040L,42),sessions.media().get(0));
        assertNull(sessions.receive(9,response(invite,UUID.randomUUID(),CallMediaNegotiationCodec.answer(43,1))));
        assertEquals(42,sessions.media().get(0).remoteSsrc());
        sessions.outgoing(control(6,call));assertTrue(sessions.mediaSessionIds().isEmpty());
    }
    @Test public void pullAudioAcceptsWithTypeZeroOnlyForLivePreparedCall() {
        UUID session=UUID.randomUUID();var invitation=Map.of("s",session.toString());
        byte[] offer=new CallProtoWire.Pb().integer(1,31).text(2,call.toString()).bytes(37,
                new CallProtoWire.Pb().bytes(2,CallMediaNegotiationCodec.opusBlob(42)).data()).data();
        var sessions=new CallRelayNativeSession();sessions.prepareMedia(call,0x10203040L);
        assertNull(sessions.receive(8,response(invitation,peer,offer)));assertTrue(sessions.drainMediaReplies().isEmpty());
        sessions.retainLiveCalls(Set.of(call));assertNull(sessions.receive(8,response(invitation,peer,offer)));
        var reply=sessions.drainMediaReplies().get(0);assertEquals(9,reply.command());assertEquals(0,reply.nativeType());
        var dictionary=dictionary(reply);assertEquals(session.toString().toUpperCase(Locale.ROOT),dictionary.get("s"));
        assertPairedSessionAccept(dictionary);
        assertNull(CallProtoWire.Proto.parse((byte[])dictionary.get("c")).bytes(2));
        assertEquals(new CallRelayNativeSession.Media(call,session,0x10203040L,42),sessions.media().get(0));
        assertTrue(sessions.watchRequestedAudio(call));
        assertNull(sessions.receive(11,response(invitation,peer,new byte[0])));assertTrue(sessions.mediaSessionIds().isEmpty());
    }
    @Test public void watchAnswerCarriesNativeMediaOfferAlongsideAndroidAnswerControl() {
        var sessions=new CallRelayNativeSession();sessions.prepareMedia(call,0x10203040L);
        var invite=dictionary(sessions.outgoing(incoming()).get(0));
        byte[] answer=new CallProtoWire.Pb().integer(1,4).text(2,call.toString()).bytes(37,
                new CallProtoWire.Pb().bytes(2,CallMediaNegotiationCodec.opusBlob(42)).data()).data();
        assertArrayEquals(answer,sessions.receive(9,response(invite,peer,answer)));
        assertEquals(new CallRelayNativeSession.Media(call,UUID.fromString((String)invite.get("s")),0x10203040L,42),sessions.media().get(0));
        assertEquals(12,sessions.outgoing(control(6,call)).get(1).command());
    }
    @Test public void subsequentSessionInfoCarriesHangupAndMuteControls() {
        var sessions=new CallRelayNativeSession();var invite=dictionary(sessions.outgoing(incoming()).get(0));
        sessions.receive(9,response(invite,peer,control(4,call)));
        var state=new CallRelaySession();state.update(new CallRelayCodec.Snapshot(true,List.of(
                new CallRelayCodec.Call(call,CallRelayCodec.ACTIVE,"Test","5550100",CallRelayCodec.TELEPHONY_PROVIDER,
                        "Android",false,1,1,false,false,false))),2);
        var data=new HashMap<Object,Object>((Map<?,?>)AppleBinaryPropertyList.decode(response(invite,peer,control(9,call))));
        data.put("i",data.remove("c"));byte[] end=sessions.receive(12,AppleBinaryPropertyList.encode(data));
        assertArrayEquals(control(9,call),end);assertArrayEquals(end,state.receive(end,"watch-end",3).control());
        assertNull(state.receive(end,"watch-end",4).control());
        data.put("c",end);assertThrows(IllegalArgumentException.class,()->sessions.receive(12,AppleBinaryPropertyList.encode(data)));
    }
    private byte[] mediaDial(long now,boolean offer) {
        return mediaDial(now,offer?CallMediaNegotiationCodec.opusBlob(42):null);
    }
    private byte[] mediaDial(long now,byte[] offer) {
        var dial=new CallProtoWire.Pb().integer(1,2).text(2,call.toString()).text(3,"5550100")
                .bytes(33,new CallProtoWire.Pb().integer(1,2).text(2,"5550100").data())
                .bytes(38,new CallProtoWire.Pb().text(1,CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22,now/1000.0);
        if(offer!=null)dial.bytes(37,new CallProtoWire.Pb().bytes(2,offer).data());
        return dial.data();
    }
    @Test public void dialAndPullAudioRepliesAdvertiseLocalAudioUnitModel() throws Exception {
        byte[] offer = CallMediaNegotiationCodecTest.syntheticOpusOffer();
        long localSsrc = 0x34df82b7L;
        long now=1_800_000_000_000L;
        for(boolean dial:List.of(true,false)) {
            var sessions=new CallRelayNativeSession();var invitation=Map.of("s",UUID.randomUUID().toString());
            byte[] context=dial?mediaDial(now,offer):new CallProtoWire.Pb().integer(1,31)
                    .text(2,call.toString()).bytes(37,new CallProtoWire.Pb().bytes(2,offer).data()).data();
            if(!dial) { sessions.prepareMedia(call,localSsrc);sessions.retainLiveCalls(Set.of(call)); }
            sessions.receive(8,response(invitation,peer,context));
            var reply=dial?sessions.acceptDial(context,localSsrc,now):sessions.drainMediaReplies().get(0);
            var body=CallProtoWire.Proto.parse((byte[])dictionary(reply).get("c"));
            byte[] compressed=CallProtoWire.Proto.parse(body.bytes(37)).bytes(2);
            try(var input=new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(compressed))) {
                var audio=CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(input.readAllBytes()).bytes(3));
                assertEquals("Native callee advertises its local audio-unit model independently of the caller",
                        0,audio.integer(2,-1));
                assertEquals(localSsrc,audio.integer(1,-1));assertEquals(64,audio.integer(4,-1));
            }
        }
    }
    @Test public void watchDialAcceptsNativeTypeZeroBeforeAndroidDialedAndUsesWatchEndpoint() {
        long now=1_800_000_000_000L;UUID session=UUID.randomUUID();var sessions=new CallRelayNativeSession();
        byte[] dial=mediaDial(now,true);var invitation=Map.of("s",session.toString());
        assertArrayEquals(dial,sessions.receive(8,response(invitation,peer,dial)));
        assertThrows(IllegalArgumentException.class,()->new CallRelayNativeSession().acceptDial(dial,1,now));
        var answer=sessions.acceptDial(dial,0x10203040L,now);assertEquals(9,answer.command());assertEquals(0,answer.nativeType());
        var accepted=dictionary(answer);assertEquals(session.toString().toUpperCase(Locale.ROOT),accepted.get("s"));
        assertPairedSessionAccept(accepted);
        var body=CallProtoWire.Proto.parse((byte[])accepted.get("c"));assertEquals(0,body.integer(1,-1));assertNull(body.bytes(2));
        assertEquals(0x10203040L,CallMediaNegotiationCodec.fromRelay((byte[])accepted.get("c")).ssrc());
        assertEquals(new CallRelayNativeSession.Media(call,session,0x10203040L,42),sessions.media().get(0));
        assertTrue(sessions.watchRequestedAudio(call));
        assertThrows(IllegalArgumentException.class,()->sessions.acceptDial(dial,2,now));
        var observed=new CallRelayCodec.Call(call,3,"","5550100",CallRelayCodec.TELEPHONY_PROVIDER,"Android",true,now,0,false,true,false);
        var frames=sessions.outgoing(CallRelayCodec.dialed(observed,call.toString(),now));assertEquals(1,frames.size());assertEquals(0,frames.get(0).command());
        var state=CallProtoWire.Proto.parse(frames.get(0).payload());assertEquals(3,state.integer(1,-1));
        assertEquals(0,state.integer(24,-1));assertEquals(0,state.integer(25,-1));assertEquals(call.toString(),state.text(2,""));
        var end=sessions.outgoing(control(6,call));assertEquals(12,end.get(1).command());assertTrue(sessions.mediaSessionIds().isEmpty());
    }
    @Test public void invalidOrStaleWatchDialCannotAcceptMedia() {
        long now=1_800_000_000_000L;var sessions=new CallRelayNativeSession();var invitation=Map.of("s",UUID.randomUUID().toString());
        byte[] missing=mediaDial(now,false);sessions.receive(8,response(invitation,peer,missing));
        assertThrows(IllegalArgumentException.class,()->sessions.acceptDial(missing,1,now));assertTrue(sessions.mediaSessionIds().isEmpty());
        assertThrows(IllegalArgumentException.class,()->sessions.acceptDial(mediaDial(now,true),1,now+30_001));
        assertTrue(sessions.mediaSessionIds().isEmpty());
    }
    @Test public void acceptedWatchDialCancellationRemainsParticipantAndSessionScoped() {
        long now=1_800_000_000_000L;var sessions=new CallRelayNativeSession();var invitation=Map.of("s",UUID.randomUUID().toString());
        byte[] dial=mediaDial(now,true);sessions.receive(8,response(invitation,peer,dial));sessions.acceptDial(dial,1,now);
        byte[] end=control(9,call);
        assertNull(sessions.receive(12,AppleBinaryPropertyList.encode(Map.of("v",5L,"s",invitation.get("s"),"p",UUID.randomUUID().toString(),"i",end))));
        assertArrayEquals(end,sessions.receive(12,AppleBinaryPropertyList.encode(Map.of("v",5L,"s",invitation.get("s"),"p",peer.toString(),"i",end))));
    }

    @Test public void mediaReadinessAloneCannotTakePhoneOrHeadphoneAudio() {
        var sessions=new CallRelayNativeSession();sessions.prepareMedia(call,1);
        var invite=dictionary(sessions.outgoing(incoming()).get(0));
        sessions.receive(9,response(invite,peer,CallMediaNegotiationCodec.answer(42,1)));
        assertEquals(1,sessions.media().size());assertFalse(sessions.watchRequestedAudio(call));
        sessions.receive(9,response(invite,peer,control(4,call)));assertTrue(sessions.watchRequestedAudio(call));
        sessions.outgoing(control(6,call));assertFalse(sessions.watchRequestedAudio(call));
    }

}
