package dev.applewatchandroid.bridge;

import java.util.*;

/** One saved-pair transport epoch. Android observations are the only call-state authority. */
final class CallRelaySession {
    record Output(List<byte[]> messages, byte[] control) { }
    private record DialReceipt(String nativeId,long sent) { }
    private CallRelayCodec.Snapshot snapshot=new CallRelayCodec.Snapshot(false,List.of());
    private boolean initialized;
    private final Map<UUID,Set<String>> received=new HashMap<>();
    private final Map<UUID,DialReceipt> dials=new HashMap<>();

    Output update(CallRelayCodec.Snapshot next,long now) {
        var messages=new ArrayList<byte[]>();
        if(initialized && snapshot.equals(next))return new Output(messages,null);
        messages.add(CallRelayCodec.context(next,now));
        boolean reset=!initialized;
        var previous=new HashMap<UUID,CallRelayCodec.Call>();
        for(var c:snapshot.calls())previous.put(c.id(),c);
        for(var c:next.calls()) {
            var old=previous.remove(c.id());
            String nativeId=nativeId(c.id());
            // Native connected/state updates only update existing Watch calls. A call first
            // observed after answer needs ResetState to create it without a false ring/dial.
            if(old==null && (c.state()==CallRelayCodec.HELD
                    || c.state()==CallRelayCodec.ACTIVE && !c.outgoing()))reset=true;
            if(c.outgoing() && old==null && (c.state()==CallRelayCodec.DIALING || c.state()==CallRelayCodec.ACTIVE))messages.add(CallRelayCodec.dialed(c,nativeId,now));
            if(c.outgoing() && old==null && c.state()==CallRelayCodec.ENDED && dials.containsKey(c.id()))messages.add(dialFailed(c.id(),now));
            if(c.state()==CallRelayCodec.INCOMING && (old==null || old.state()!=c.state()))messages.add(CallRelayCodec.incoming(c,now));
            if(c.state()==CallRelayCodec.ACTIVE && (old==null || old.state()!=c.state()))messages.add(CallRelayCodec.change(8,c,nativeId,now));
            if(c.state()==CallRelayCodec.ENDED && old!=null && old.state()!=c.state())messages.add(CallRelayCodec.change(6,c,nativeId,now));
            if(old!=null && old.muted()!=c.muted())messages.add(CallRelayCodec.change(39,c,nativeId,now));
        }
        for(var c:previous.values())if(c.state()!=CallRelayCodec.ENDED)messages.add(CallRelayCodec.change(6,c,nativeId(c.id()),now));
        messages.add(CallRelayCodec.state(next,reset,now,this::nativeId));
        var live=new HashSet<UUID>();
        for(var c:next.calls())if(c.state()!=CallRelayCodec.ENDED)live.add(c.id());
        received.keySet().retainAll(live);
        initialized=true;snapshot=next;return new Output(messages,null);
    }
    Output receive(byte[] payload,String messageId,long now) { return receive(payload,messageId,now,false); }
    Output receive(byte[] payload,String messageId,long now,boolean nativeWatchAudioDial) {
        var control=CallRelayCodec.control(payload);
        if(messageId==null || messageId.isEmpty() || messageId.length()>128)throw new IllegalArgumentException("Missing native call message identity");
        // Context reads have no Android effect and cannot consume the action replay budget.
        if(control.type()==28)return new Output(List.of(CallRelayCodec.context(snapshot,now),CallRelayCodec.state(snapshot,true,now,this::nativeId)),null);
        if(control.type()==2) {
            var dial=CallRelayCodec.dial(payload,now);
            dials.entrySet().removeIf(entry->entry.getValue().sent()<now-120_000
                    && snapshot.calls().stream().noneMatch(c->c.id().equals(entry.getKey())));
            if(dials.containsKey(dial.call()))return new Output(List.of(),null);
            if(dials.size()>=256)return new Output(List.of(CallRelayCodec.dialFailed(dial.nativeId(),now)),null);
            dials.put(dial.call(),new DialReceipt(dial.nativeId(),dial.sent()));
            // The native-session path must prepare and accept media before forwarding a Watch-audio dial.
            if((!dial.phoneAudio() && !nativeWatchAudioDial) || !snapshot.available() || snapshot.calls().stream().anyMatch(c->c.state()!=CallRelayCodec.ENDED))
                return new Output(List.of(dialFailed(dial.call(),now)),null);
            return new Output(List.of(),payload.clone());
        }
        boolean current=snapshot.calls().stream().anyMatch(c->c.id().equals(control.call()) && c.state()!=CallRelayCodec.ENDED);
        if(!current && !(control.type()==9 && dials.containsKey(control.call())))return new Output(List.of(),null);
        Set<String> seen=received.computeIfAbsent(control.call(),ignored->new LinkedHashSet<>());
        if(seen.contains(messageId))return new Output(List.of(),null);
        // Never forget an executable control while its call remains live. Ended call IDs cannot act again.
        if(seen.size()>=256)throw new IllegalArgumentException("Call action limit reached");
        seen.add(messageId);
        return new Output(List.of(),payload.clone());
    }

    byte[] dialFailed(UUID call,long now) {
        return CallRelayCodec.dialFailed(nativeId(call),now);
    }

    private String nativeId(UUID call) {
        // The Watch looks up its original proxy identifier as a case-sensitive string.
        var dial=dials.get(call);
        return dial==null?call.toString():dial.nativeId();
    }
}
