package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Per authenticated transport epoch. All methods run on the HAL event loop. */
final class NowPlayingSession {
    record Output(List<byte[]> dictionaries, List<byte[]> controls, List<Integer> receivedTypes) { }
    private record Channel(String type, String destination, String session) { }
    private record Pending(Channel channel, String identifier, String commandId, long deadline, boolean volume) { }
    private final String uid;
    private final UUID epoch;
    private final CompanionProtocolProfile profile;
    private long nextId;
    private String lastMessageSummary = "none";
    private final java.util.Set<String> handshakes = new java.util.HashSet<>();
    private NowPlayingCodec.State state = NowPlayingCodec.State.empty();
    private final Map<Channel, byte[]> buffers = new LinkedHashMap<>();
    private final java.util.Set<Channel> initialized = new java.util.HashSet<>();
    private final java.util.Set<Channel> systemEndpointSubscribers = new java.util.HashSet<>();
    private final Map<Channel,String> endpointRequests = new LinkedHashMap<>();
    private final java.util.Set<String> advertisedClients = new java.util.LinkedHashSet<>();
    private final Map<UUID, Pending> pending = new LinkedHashMap<>();
    private final List<byte[]> outgoing = new ArrayList<>();
    private final List<byte[]> controls = new ArrayList<>();
    private final List<Integer> receivedTypes = new ArrayList<>();
    private final Channel discovery = new Channel("Discovery", "", "");

    NowPlayingSession(UUID uid, UUID epoch, CompanionProtocolProfile profile) { this.profile = profile; this.uid=uid.toString().toUpperCase(java.util.Locale.ROOT);this.epoch=epoch; }
    Output start() {
        send(new Channel("Reset", "", ""),null,null);
        beginHandshake(discovery);
        message(discovery,109,91,NowPlayingCodec.outputDevices(profile, uid, null),null);
        return take();
    }
    Output update(NowPlayingCodec.State value) {
        if(NowPlayingCodec.samePlayback(state,value))return take();
        boolean selectPhone=value.present() && (!value.playerId().equals(state.playerId()) || state.rate()==0 && value.rate()!=0);
        NowPlayingCodec.State previous=state;
        state=value;
        if(value.present()) {
            advertisedClients.add(value.bundle());
            if(advertisedClients.size()>32)advertisedClients.remove(advertisedClients.iterator().next());
        }
        for (Channel channel : List.copyOf(buffers.keySet())) if (initialized.contains(channel)) {
            if(previous.present() && (!previous.bundle().equals(value.bundle())
                    || previous.processIdentifier()!=value.processIdentifier()))
                message(channel,53,57,NowPlayingCodec.setClient(previous),null);
            publish(channel,null,null,previous);
            if(selectPhone && systemEndpointSubscribers.contains(channel))selectPhone(channel);
        }
        return take();
    }
    String describeEnvelope(byte[] payload) {
        Map<?,?> map=NowPlayingCodec.dictionary(payload);
        Object t=map.get("type");
        String type=t instanceof String value && List.of("Reset","Discovery","ConnectRemoteControl","Protobuf","RemoteControl","DisconnectRemoteControl").contains(value)?(String)t:"other-or-absent";
        Object destination=map.get("destination"), session=map.get("session"), data=map.get("data");
        return "type="+type+" reply="+map.containsKey("replyid")+" id="+(map.get("messageid") instanceof Long)
                +" destination="+(destination==null?"absent":uid.equalsIgnoreCase(String.valueOf(destination))?"local":"other")
                +" session="+(session!=null)+" dataBytes="+(data instanceof byte[] b?b.length:0)
                +" channels="+buffers.size();
    }
    String describeLastMessage() { return lastMessageSummary; }
    Output receive(byte[] payload, long now) {
        java.util.Set<UUID> existingPending = new java.util.HashSet<>(pending.keySet());
        try { return receiveValidated(payload, now); }
        catch (RuntimeException malformed) {
            outgoing.clear(); controls.clear(); receivedTypes.clear();
            pending.keySet().retainAll(existingPending);
            throw malformed;
        }
    }
    private Output receiveValidated(byte[] payload, long now) {
        Map<?,?> map=NowPlayingCodec.dictionary(payload);
        long id=NowPlayingCodec.integer(map,"messageid");
        if (id < 0) throw NowPlayingCodec.malformed();
        if (map.containsKey("replyid")) {
            if (NowPlayingCodec.integer(map,"replyid") < 0) throw NowPlayingCodec.malformed();
            return take();
        }
        String type=NowPlayingCodec.string(map,"type");
        String destination=optionalString(map,"destination"), session=optionalString(map,"session");
        if (id < 0 || (!destination.isEmpty() && !destination.equalsIgnoreCase(uid))) throw NowPlayingCodec.malformed();
        Channel channel=new Channel(type,destination,session);
        switch(type) {
            case "Reset" -> {
                buffers.clear();initialized.clear();systemEndpointSubscribers.clear();endpointRequests.clear();pending.clear();handshakes.clear();
                beginHandshake(discovery);
                message(discovery,109,91,NowPlayingCodec.outputDevices(profile, uid, null),null);
            }
            case "ConnectRemoteControl" -> {
                // Native session is an opaque token, not necessarily an NSUUID string.
                if (session.isEmpty() || session.indexOf('\0') >= 0) throw NowPlayingCodec.malformed();
                if (destination.isEmpty()) throw NowPlayingCodec.malformed();
                Channel control=new Channel("RemoteControl",destination,session);
                if(!buffers.containsKey(control) && buffers.keySet().stream().filter(c->c.type.equals("RemoteControl")).count()>=32) {
                    // Watch can replay a burst of obsolete connects after transport recovery.
                    // Evict only a session that never completed its device-info handshake.
                    Channel stale=buffers.keySet().stream().filter(c->c.type.equals("RemoteControl") && !initialized.contains(c)
                            && pending.values().stream().noneMatch(p->p.channel.equals(c))).findFirst().orElse(null);
                    if(stale==null)throw NowPlayingCodec.malformed();
                    buffers.remove(stale);systemEndpointSubscribers.remove(stale);endpointRequests.remove(stale);
                }
                buffers.putIfAbsent(control,new byte[0]);
                send(channel,null,id); // Native createConnection callback treats no data as success.
            }
            case "DisconnectRemoteControl" -> {
                Channel control=new Channel("RemoteControl",destination,session);
                buffers.remove(control);initialized.remove(control);systemEndpointSubscribers.remove(control);endpointRequests.remove(control);
                pending.values().removeIf(p -> p.channel.equals(control));
            }
            case "Discovery", "RemoteControl" -> {
                if (type.equals("Discovery") && (!destination.isEmpty() || !session.isEmpty())) throw NowPlayingCodec.malformed();
                // IDS may deliver data from a previous transport epoch before its stale connect.
                // Never execute it, and do not cancel pending controls on other live sessions.
                if (type.equals("RemoteControl") && !buffers.containsKey(channel)) return take();
                ingest(channel,NowPlayingCodec.bytes(map,"data"),now);
            }
            default -> throw NowPlayingCodec.malformed();
        }
        return take();
    }
    private void ingest(Channel channel, byte[] data,long now) {
        byte[] old=buffers.getOrDefault(channel,new byte[0]);
        if(data.length > NowPlayingCodec.MAX_BYTES-old.length)throw NowPlayingCodec.malformed();
        byte[] all=Arrays.copyOf(old,old.length+data.length);System.arraycopy(data,0,all,old.length,data.length);
        ByteBuffer input=ByteBuffer.wrap(all);int used=0, frames=0;
        while(input.hasRemaining()) {
            int begin=input.position(),length=0,shift=0;boolean complete=false;
            while(input.hasRemaining()) {
                int b=input.get()&255;
                if(shift>=21)throw NowPlayingCodec.malformed();
                length|=(b&127)<<shift;shift+=7;
                if((b&128)==0) { complete=true;break; }
            }
            if (complete && (length<1 || length>NowPlayingCodec.MAX_BYTES)) throw NowPlayingCodec.malformed();
            if(!complete || input.remaining()<length) { input.position(begin);break; }
            if(++frames>64)throw NowPlayingCodec.malformed();
            byte[] protobuf=new byte[length];input.get(protobuf);handle(channel,NowPlayingCodec.Proto.parse(protobuf),now);used=input.position();
        }
        buffers.put(channel,Arrays.copyOfRange(all,used,all.length));
    }
    private void handle(Channel channel,NowPlayingCodec.Proto p,long now) {
        int type=Math.toIntExact(p.integer(1,0));String identifier=p.text(2,"");receivedTypes.add(type);
        lastMessageSummary="type="+type+" replyRequested="+!identifier.isEmpty()+" unique="+(p.bytes(85)!=null)
                +" error="+p.integer(4,0)+" channelSlot="+new ArrayList<>(buffers.keySet()).indexOf(channel);
        if(type==16 && p.bytes(21)!=null) {
            var config=NowPlayingCodec.Proto.parse(p.bytes(21));int flags=0;
            for(int i=1;i<=6;i++)if(config.integer(i,0)!=0)flags|=1<<(i-1);
            lastMessageSummary+=" updateFlags="+flags;
        }
        switch(type) {
            case 0 -> {
                if(identifier.equals(endpointRequests.get(channel))) {
                    endpointRequests.remove(channel);
                    lastMessageSummary+=" endpointApplied="+(p.integer(4,0)==0 && p.bytes(93)==null);
                }
                // Generic completion replies must never generate another reply.
            }
            case 15 -> {
                if(p.bytes(20)!=null)lastMessageSummary+=" peerDeviceClass="+NowPlayingCodec.Proto.parse(p.bytes(20)).integer(21,0);
                if(channel.type.equals("RemoteControl"))initialized.add(channel);
                if (!handshakes.remove(identifier)) message(channel,15,20,NowPlayingCodec.deviceInfo(profile, uid),identifier);
                if(channel.type.equals("Discovery"))message(channel,109,91,NowPlayingCodec.outputDevices(profile, uid, null),null);
                else publish(channel,null,null);
            }
            case 101 -> {
                byte[] request=p.bytes(82);
                byte[] configuration=request==null?null:NowPlayingCodec.Proto.parse(request).bytes(3);
                message(channel,109,91,NowPlayingCodec.outputDevices(profile, uid,configuration),identifier);
            }
            case 16 -> {
                // Native MRCompositeMessage sends state updates without the reply identifier,
                // followed by a type-0 completion. Replies bypass Watch's state handlers.
                if(p.bytes(21)!=null && NowPlayingCodec.Proto.parse(p.bytes(21)).integer(5,0)!=0)
                    message(channel,65,69,NowPlayingCodec.syncOutputDevices(profile, uid),null);
                publish(channel,null,null);
                if(p.bytes(21)!=null && NowPlayingCodec.Proto.parse(p.bytes(21)).integer(6,0)!=0) {
                    systemEndpointSubscribers.add(channel);selectPhone(channel);
                } else systemEndpointSubscribers.remove(channel);
                if(!identifier.isEmpty())message(channel,0,0,null,identifier);
            }
            case 3, 32 -> publish(channel,identifier,type==32?p.bytes(37):null);
            case 38, 120 -> {
                if(!identifier.isEmpty())message(channel,type,type==38?42:94,new byte[0],identifier);
                if(channel.type.equals("RemoteControl"))publish(channel,null,null);
            }
            case 62 -> message(channel,63,67,new NowPlayingCodec.Pb().bytes(1,volumeCapabilities()).data(),identifier);
            case 49 -> message(channel,50,54,new NowPlayingCodec.Pb().floating(1,(float)Math.max(0,state.volume())).data(),identifier);
            case 1, 51 -> {
                if(!channel.type.equals("RemoteControl") || !state.present()) {
                    lastMessageSummary+=" rejected=inactive-player";error(channel,type,identifier,2);break;
                }
                int command;double argument=0;String commandId="";
                if(type==51) {
                    command=NowPlayingCodec.VOLUME;
                    argument=NowPlayingCodec.Proto.parse(required(p.bytes(55))).decimal(1,Double.NaN);
                    if(argument<0 || argument>1 || !Double.isFinite(argument))throw NowPlayingCodec.malformed();
                } else {
                    var request=NowPlayingCodec.Proto.parse(required(p.bytes(6)));
                    command=Math.toIntExact(request.integer(1,0));
                    lastMessageSummary+=" command="+command;
                    byte[] path=request.bytes(3);
                    if(path!=null) {
                        byte[] client=NowPlayingCodec.Proto.parse(path).bytes(2);
                        if(client!=null) {
                            String target=NowPlayingCodec.Proto.parse(client).text(2,state.bundle());
                            lastMessageSummary+=" targetEmpty="+target.isEmpty()+" targetMatches="+target.equals(state.bundle())
                                    +" targetKnownClient="+advertisedClients.contains(target)
                                    +" targetPhoneMusic="+target.equals("com.apple.Music")
                                    +" targetBridge="+target.equals("dev.applewatchandroid.bridge");
                            if(!target.equals(state.bundle())) {
                                lastMessageSummary+=" rejected=target-player";error(channel,type,identifier,4);break;
                            }
                        }
                    }
                    byte[] options=request.bytes(2);
                    if(options!=null) {
                        var option=NowPlayingCodec.Proto.parse(options);
                        commandId=option.text(32,""); // kMRMediaRemoteOptionCommandID, distinct from MRP field2/85.
                        argument=command==45?option.decimal(9,Double.NaN):command==46?option.integer(10,0)
                                :command==47?option.integer(11,0):option.decimal(5,15);
                    } else if(command==18 || command==19)argument=15;
                }
                if(!state.commands().contains((long)command)) {
                    lastMessageSummary+=" rejected=unsupported-command";commandResult(channel,identifier,commandId,false,type==51);break;
                }
                if(!Double.isFinite(argument) || argument<0 || (command==45 && argument>Long.MAX_VALUE/1000.0)
                        || ((command==46 || command==47) && (argument<1 || argument>3)))throw NowPlayingCodec.malformed();
                pending.values().removeIf(pendingRequest -> pendingRequest.deadline<=now);
                if(pending.size()>=16) {
                    lastMessageSummary+=" rejected=pending-limit";commandResult(channel,identifier,commandId,false,type==51);break;
                }
                lastMessageSummary+=" dispatch=true";
                UUID request=UUID.randomUUID();pending.put(request,new Pending(channel,identifier,commandId,now+10_000,type==51));
                controls.add(AppleBinaryPropertyList.encode(Map.of("epoch",epoch.toString(),"request",request.toString(),
                        "player",state.playerId(),"command",(long)command,"argument",argument,"deadline",now+10_000,
                        "volume",type==51)));
            }
            default -> { if(!identifier.isEmpty())error(channel,type,identifier,6); }
        }
    }
    Output result(byte[] data,long now) {
        Map<?,?> map=NowPlayingCodec.dictionary(data);
        if(!epoch.toString().equals(NowPlayingCodec.string(map,"epoch")))throw NowPlayingCodec.malformed();
        UUID request=UUID.fromString(NowPlayingCodec.string(map,"request"));
        if(!(map.get("success") instanceof Boolean success) || !(map.get("volume") instanceof Boolean volume))throw NowPlayingCodec.malformed();
        Pending p=pending.remove(request);
        if(p!=null && p.deadline>now && buffers.containsKey(p.channel))commandResult(p.channel,p.identifier,p.commandId,success,p.volume);
        return take();
    }
    private void publish(Channel channel,String identifier,byte[] queueRequest) {
        publish(channel,identifier,queueRequest,null);
    }
    private void publish(Channel channel,String identifier,byte[] queueRequest,NowPlayingCodec.State previous) {
        boolean player=previous==null || !previous.playerId().equals(state.playerId())
                || !previous.bundle().equals(state.bundle()) || !previous.appName().equals(state.appName());
        boolean artwork=previous==null || !NowPlayingCodec.sameItem(previous,state)
                || !Arrays.equals(previous.artwork(),state.artwork());
        if(player) {
            message(channel,46,50,NowPlayingCodec.setClient(state),null);
            message(channel,47,51,new NowPlayingCodec.Pb().bytes(1,NowPlayingCodec.playerPath(state)).data(),null);
        }
        // Apply changed artwork with the queue, without waiting for a later Watch image fetch.
        boolean inlineArtwork=queueRequest!=null || artwork;
        message(channel,4,9,NowPlayingCodec.setState(state,queueRequest,inlineArtwork),identifier);
        boolean volume=state.commands().contains((long)NowPlayingCodec.VOLUME);
        if(player || previous.commands().contains((long)NowPlayingCodec.VOLUME)!=volume) {
            message(channel,17,22,volumeCapabilities(),null);
            message(channel,64,68,new NowPlayingCodec.Pb().bytes(1,volumeCapabilities()).text(4,uid).data(),null);
        }
        if(volume && (player || previous.volume()!=state.volume()))
            message(channel,52,56,new NowPlayingCodec.Pb().floating(1,(float)state.volume()).text(3,uid).data(),null);
    }
    private byte[] volumeCapabilities() {
        boolean volume=state.commands().contains((long)NowPlayingCodec.VOLUME);
        return new NowPlayingCodec.Pb().integer(1,volume?1:0).integer(2,volume?3:0).data();
    }
    private void commandResult(Channel channel,String identifier,String commandId,boolean success,boolean volume) {
        if(volume) { error(channel,51,identifier,success?0:6);return; }
        message(channel,2,7,NowPlayingCodec.commandResult(state,commandId,success),identifier);
    }
    private void error(Channel channel,int type,String identifier,int code) {
        NowPlayingCodec.Pb p=new NowPlayingCodec.Pb().integer(1,type).integer(4,code).text(85,UUID.randomUUID().toString());
        if(!identifier.isEmpty())p.text(2,identifier);send(channel,NowPlayingCodec.frame(p.data()),null);
    }
    private void beginHandshake(Channel channel) {
        String identifier=UUID.randomUUID().toString();handshakes.add(identifier);
        message(channel,15,20,NowPlayingCodec.deviceInfo(profile, uid),identifier);
    }
    private void selectPhone(Channel channel) {
        String identifier=UUID.randomUUID().toString();endpointRequests.put(channel,identifier);
        message(channel,77,81,NowPlayingCodec.activePhoneEndpoint(uid),identifier);
    }
    private void message(Channel channel,int type,int field,byte[] payload,String identifier) {
        byte[] frame=NowPlayingCodec.frame(NowPlayingCodec.protocol(type,field,payload,identifier));
        // Native MSVMessageParser consumes a stream. Keep each IDS dictionary below its 8 KB fragment threshold.
        for(int start=0;start<frame.length;start+=4096)
            send(channel,Arrays.copyOfRange(frame,start,Math.min(frame.length,start+4096)),null);
    }
    private void send(Channel channel,byte[] data,Long replyId) {
        Map<String,Object> map=new LinkedHashMap<>();map.put("messageid",++nextId);
        if (replyId == null) {
            map.put("type",channel.type);
            if(!channel.destination.isEmpty())map.put("destination",channel.destination);
            if(!channel.session.isEmpty())map.put("session",channel.session);
        }
        if(data!=null)map.put("data",data);
        if(replyId!=null)map.put("replyid",replyId);
        outgoing.add(AppleBinaryPropertyList.encode(map));
    }
    private Output take() {
        Output result=new Output(List.copyOf(outgoing),List.copyOf(controls),List.copyOf(receivedTypes));
        outgoing.clear();controls.clear();receivedTypes.clear();return result;
    }
    private static String optionalString(Map<?,?> map,String key) { return map.containsKey(key)?NowPlayingCodec.string(map,key):""; }
    private static byte[] required(byte[] data) { if(data==null)throw NowPlayingCodec.malformed();return data; }
}
