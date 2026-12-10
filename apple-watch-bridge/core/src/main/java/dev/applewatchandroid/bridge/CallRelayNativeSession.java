package dev.applewatchandroid.bridge;

import java.util.*;

/** Epoch-scoped Phone Continuity IDSSession envelopes, separate from call-state observations. */
final class CallRelayNativeSession {
    record Frame(int command, byte[] payload, int nativeType) { }
    record Media(UUID call,UUID session,long localSsrc,long remoteSsrc) { }
    private static final class Binding {
        final UUID session, participant=UUID.randomUUID();
        final boolean initiator;
        UUID remoteParticipant;
        boolean accepted,watchRequestedAudio;
        long localSsrc=-1,remoteSsrc=-1;
        Binding() { session=UUID.randomUUID();initiator=true; }
        Binding(UUID session,UUID remoteParticipant) { this.session=session;this.remoteParticipant=remoteParticipant;initiator=false; }
    }
    private final Map<UUID,Binding> calls=new HashMap<>();
    private final Map<UUID,Binding> mediaCalls=new HashMap<>();
    private final Map<UUID,Long> preparedMedia=new HashMap<>();
    private final Set<UUID> liveCalls=new HashSet<>();
    private final List<Frame> mediaReplies=new ArrayList<>();

    void retainLiveCalls(Set<UUID> live) { liveCalls.clear();liveCalls.addAll(live); }
    void prepareMedia(UUID call,long ssrc) {
        if(call==null || ssrc<0 || ssrc>0xffff_ffffL || !preparedMedia.containsKey(call) && preparedMedia.size()>=16)throw invalid();
        preparedMedia.put(call,ssrc);
    }
    void clearPreparedMedia() {
        preparedMedia.clear();
        for(var frame:mediaReplies)Arrays.fill(frame.payload(),(byte)0);mediaReplies.clear();
    }
    Set<UUID> mediaSessionIds() {
        var result=new HashSet<UUID>();
        var current=new HashMap<>(calls);current.putAll(mediaCalls);
        for(var entry:current.entrySet())
            if(preparedMedia.containsKey(entry.getKey()) && entry.getValue().localSsrc>=0)result.add(entry.getValue().session);
        return Set.copyOf(result);
    }
    List<Media> media() {
        var result=new ArrayList<Media>();
        var current=new HashMap<>(calls);current.putAll(mediaCalls);
        for(var entry:current.entrySet()) {
            var binding=entry.getValue();
            if(preparedMedia.containsKey(entry.getKey()) && binding.localSsrc>=0 && binding.remoteSsrc>=0)
                result.add(new Media(entry.getKey(),binding.session,binding.localSsrc,binding.remoteSsrc));
        }
        return result;
    }
    boolean watchRequestedAudio(UUID call) {
        Binding binding=mediaCalls.containsKey(call)?mediaCalls.get(call):calls.get(call);
        return binding!=null && binding.watchRequestedAudio;
    }
    List<Frame> drainMediaReplies() { var result=new ArrayList<>(mediaReplies);mediaReplies.clear();return result; }

    Frame acceptDial(byte[] context,long ssrc,long now) {
        var dial=CallRelayCodec.dial(context,now);Binding binding=calls.get(dial.call());
        if(dial.phoneAudio() || binding==null || binding.initiator || binding.accepted)throw invalid();
        var offer=CallMediaNegotiationCodec.fromRelay(context);if(!offer.supportsOpus())throw invalid();
        prepareMedia(dial.call(),ssrc);binding.localSsrc=ssrc;binding.remoteSsrc=offer.ssrc();binding.accepted=true;binding.watchRequestedAudio=true;
        byte[] answer=CallMediaNegotiationCodec.answer(ssrc,now);
        try { return new Frame(IdsSocketPairCodec.COMMAND_SESSION_ACCEPT,encode(binding,answer,9),0); }
        finally { Arrays.fill(answer,(byte)0); }
    }

    List<Frame> outgoing(byte[] context) {
        int type=(int)CallProtoWire.Proto.parse(context).integer(1,-1);
        var frames=new ArrayList<Frame>();
        if(type==1) {
            UUID call=CallRelayCodec.control(context).call();
            Binding binding=calls.get(call);
            if(binding==null) {
                if(calls.size()>=16)throw invalid();
                binding=new Binding();calls.put(call,binding);
                byte[] offered=context;
                try {
                    if(preparedMedia.containsKey(call)) {
                        binding.localSsrc=preparedMedia.get(call);offered=CallMediaNegotiationCodec.incoming(context,binding.localSsrc);
                    }
                    frames.add(new Frame(IdsSocketPairCodec.COMMAND_SESSION_INVITATION,encode(binding,offered,8),type));
                } finally { if(offered!=context)Arrays.fill(offered,(byte)0); }
            }
        } else {
            Binding current=type==3?calls.get(CallRelayCodec.control(context).call()):null;
            byte[] state=current!=null && current.accepted && current.localSsrc>=0
                    ?CallMediaNegotiationCodec.dialed(context):context;
            frames.add(new Frame(IdsSocketPairCodec.COMMAND_DATA,state,type));
            if(type==18) {
                Binding binding=calls.remove(CallRelayCodec.control(context).call());
                if(binding!=null)frames.add(new Frame(IdsSocketPairCodec.COMMAND_SESSION_DECLINE,encode(binding,context,10),type));
            }
            if(type==6) {
                UUID call=CallRelayCodec.control(context).call();
                Binding binding=calls.remove(call),media=mediaCalls.remove(call);preparedMedia.remove(call);
                if(binding!=null) {
                    int command=binding.accepted?IdsSocketPairCodec.COMMAND_SESSION_MESSAGE
                            :binding.initiator?IdsSocketPairCodec.COMMAND_SESSION_CANCEL:IdsSocketPairCodec.COMMAND_SESSION_DECLINE;
                    frames.add(new Frame(command,encode(binding,context,command),type));
                }
                if(media!=null)frames.add(new Frame(IdsSocketPairCodec.COMMAND_SESSION_MESSAGE,encode(media,context,12),type));
            }
        }
        return frames;
    }

    byte[] receive(int command,byte[] payload) {
        if(!IdsSocketPairCodec.isSessionCommand(command) || payload==null || payload.length>512*1024
                || !(AppleBinaryPropertyList.decode(payload) instanceof Map<?,?> map)
                || !(map.get("v") instanceof Long version) || version!=5
                || !(map.get("s") instanceof String session) || !(map.get("p") instanceof String participant)
                || !(map.get(command==IdsSocketPairCodec.COMMAND_SESSION_MESSAGE?"i":"c") instanceof byte[] context)
                || map.containsKey("c") && map.containsKey("i") || context.length>CallRelayCodec.MAX_BYTES)throw invalid();
        UUID sessionId=uuid(session),participantId=uuid(participant);
        for(var bindings:List.of(calls,mediaCalls))for(var entry:new ArrayList<>(bindings.entrySet())) {
            var current=entry.getValue();
            if(!current.session.equals(sessionId))continue;
            if(current.remoteParticipant!=null && !current.remoteParticipant.equals(participantId))return null;
            if(context.length==0) {
                if(command==IdsSocketPairCodec.COMMAND_SESSION_DECLINE || command==IdsSocketPairCodec.COMMAND_SESSION_CANCEL
                        || command==IdsSocketPairCodec.COMMAND_SESSION_END)bindings.remove(entry.getKey());
                return null;
            }
            if(CallProtoWire.Proto.parse(context).integer(1,-1)==0) {
                if(command!=IdsSocketPairCodec.COMMAND_SESSION_ACCEPT || !current.initiator || current.localSsrc<0)return null;
                var offer=CallMediaNegotiationCodec.fromRelay(context);if(!offer.supportsOpus())throw invalid();
                current.remoteParticipant=participantId;current.remoteSsrc=offer.ssrc();current.accepted=true;return null;
            }
        }
        var control=CallRelayCodec.control(context);
        Binding binding=calls.get(control.call());
        if(command==IdsSocketPairCodec.COMMAND_SESSION_INVITATION && control.type()==31) {
            UUID call=control.call();
            if(!preparedMedia.containsKey(call) || !liveCalls.contains(call) && !calls.containsKey(call))return null;
            if(mediaReplies.size()>=16)throw invalid();
            var offer=CallMediaNegotiationCodec.fromRelay(context);if(!offer.supportsOpus())throw invalid();
            Binding media=mediaCalls.get(call);
            if(media!=null && (!media.session.equals(sessionId) || !participantId.equals(media.remoteParticipant)))return null;
            if(media==null) { media=new Binding(sessionId,participantId);mediaCalls.put(call,media); }
            media.localSsrc=preparedMedia.get(call);media.remoteSsrc=offer.ssrc();media.accepted=true;media.watchRequestedAudio=true;
            byte[] answer=CallMediaNegotiationCodec.answer(media.localSsrc,System.currentTimeMillis());
            try { mediaReplies.add(new Frame(IdsSocketPairCodec.COMMAND_SESSION_ACCEPT,encode(media,answer,9),0)); }
            finally { Arrays.fill(answer,(byte)0); }
            return null;
        }
        if(command==IdsSocketPairCodec.COMMAND_SESSION_INVITATION && control.type()==2) {
            if(binding==null) {
                if(calls.size()>=16)throw invalid();
                calls.put(control.call(),new Binding(sessionId,participantId));return context.clone();
            }
            return binding.session.equals(sessionId) && binding.remoteParticipant!=null
                    && binding.remoteParticipant.equals(participantId)?context.clone():null;
        }
        if(binding==null || !binding.session.equals(sessionId))binding=mediaCalls.get(control.call());
        if(binding==null || !binding.session.equals(sessionId))return null;
        if(binding.remoteParticipant!=null && !binding.remoteParticipant.equals(participantId))return null;
        if(command!=IdsSocketPairCodec.COMMAND_SESSION_ACCEPT && command!=IdsSocketPairCodec.COMMAND_SESSION_DECLINE
                && command!=IdsSocketPairCodec.COMMAND_SESSION_CANCEL && command!=IdsSocketPairCodec.COMMAND_SESSION_MESSAGE
                && command!=IdsSocketPairCodec.COMMAND_SESSION_END)return null;
        binding.remoteParticipant=participantId;
        // Native sendAnswerCallMessageToHostForCall accepts with type 4 plus inviteData,
        // whereas a separate pull-audio invitation is accepted with type 0 and no call UUID.
        if(binding.localSsrc>=0 && control.type()==4 && CallProtoWire.Proto.parse(context).field(37)!=null) {
            var offer=CallMediaNegotiationCodec.fromRelay(context);if(!offer.supportsOpus())throw invalid();
            binding.remoteSsrc=offer.ssrc();
        }
        if(control.type()==4)binding.watchRequestedAudio=true;
        if(command==IdsSocketPairCodec.COMMAND_SESSION_ACCEPT)binding.accepted=true;
        if(command==IdsSocketPairCodec.COMMAND_SESSION_DECLINE || command==IdsSocketPairCodec.COMMAND_SESSION_CANCEL
                || command==IdsSocketPairCodec.COMMAND_SESSION_END) {
            if(calls.get(control.call())==binding)calls.remove(control.call());
            if(mediaCalls.get(control.call())==binding)mediaCalls.remove(control.call());
        }
        return context.clone();
    }

    private static byte[] encode(Binding binding,byte[] context,int command) {
        var map=new LinkedHashMap<String,Object>();
        map.put("v",5L);map.put("s",binding.session.toString().toUpperCase(Locale.ROOT));
        map.put("p",binding.participant.toString().toUpperCase(Locale.ROOT));
        map.put(command==IdsSocketPairCodec.COMMAND_SESSION_MESSAGE?"i":"c",context);
        if(command==IdsSocketPairCodec.COMMAND_SESSION_INVITATION || command==IdsSocketPairCodec.COMMAND_SESSION_ACCEPT) {
            // Native paired-session accepts also negotiate these transport capabilities.
            map.put("b",new byte[0]);map.put("mi",true);map.put("sqr",true);map.put("cc",true);
        }
        if(command==IdsSocketPairCodec.COMMAND_SESSION_INVITATION) {
            // Native 21S71 paired-phone transport: its existing encrypted IDS lane carries control.
            map.put("t",0L);map.put("ch",1L);map.put("rt",true);
            map.put("d",true);map.put("pcd",false);map.put("sd",false);map.put("de",false);
            map.put("pclm",true);
        }
        return AppleBinaryPropertyList.encode(map);
    }
    private static UUID uuid(String value) {
        UUID id=UUID.fromString(value);
        if(!id.toString().equalsIgnoreCase(value))throw invalid();return id;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native call session"); }
}
