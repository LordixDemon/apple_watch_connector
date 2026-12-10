package dev.applewatchandroid.bridge;

import java.util.*;

/** One saved-pair transport epoch. Android observations are the only call-state authority. */
final class CallRelaySession {
    record Output(List<byte[]> messages, byte[] control) { }
    private CallRelayCodec.Snapshot snapshot=new CallRelayCodec.Snapshot(false,List.of());
    private boolean initialized;
    private final Map<UUID,Set<String>> received=new HashMap<>();
    private final Map<UUID,Long> dials=new HashMap<>();

    Output update(CallRelayCodec.Snapshot next,long now) {
        var messages=new ArrayList<byte[]>();
        if(initialized && snapshot.equals(next))return new Output(messages,null);
        messages.add(CallRelayCodec.context(next,now));
        boolean reset=!initialized;
        var previous=new HashMap<UUID,CallRelayCodec.Call>();
        for(var c:snapshot.calls())previous.put(c.id(),c);
        for(var c:next.calls()) {
            var old=previous.remove(c.id());
            // Native connected/state updates only update existing Watch calls. A call first
            // observed after answer needs ResetState to create it without a false ring/dial.
            if(old==null && (c.state()==CallRelayCodec.HELD
                    || c.state()==CallRelayCodec.ACTIVE && !c.outgoing()))reset=true;
            if(c.outgoing() && old==null && (c.state()==CallRelayCodec.DIALING || c.state()==CallRelayCodec.ACTIVE))messages.add(CallRelayCodec.dialed(c,now));
            if(c.outgoing() && old==null && c.state()==CallRelayCodec.ENDED && dials.containsKey(c.id()))messages.add(CallRelayCodec.dialFailed(c.id(),now));
            if(c.state()==CallRelayCodec.INCOMING && (old==null || old.state()!=c.state()))messages.add(CallRelayCodec.incoming(c,now));
            if(c.state()==CallRelayCodec.ACTIVE && (old==null || old.state()!=c.state()))messages.add(CallRelayCodec.change(8,c,now));
            if(c.state()==CallRelayCodec.ENDED && old!=null && old.state()!=c.state())messages.add(CallRelayCodec.change(6,c,now));
            if(old!=null && old.muted()!=c.muted())messages.add(CallRelayCodec.change(39,c,now));
        }
        for(var c:previous.values())if(c.state()!=CallRelayCodec.ENDED)messages.add(CallRelayCodec.change(6,c,now));
        messages.add(CallRelayCodec.state(next,reset,now));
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
        if(control.type()==28)return new Output(List.of(CallRelayCodec.context(snapshot,now),CallRelayCodec.state(snapshot,true,now)),null);
        if(control.type()==2) {
            var dial=CallRelayCodec.dial(payload,now);
            dials.values().removeIf(sent->sent<now-120_000);
            if(dials.containsKey(dial.call()))return new Output(List.of(),null);
            if(dials.size()>=256)return new Output(List.of(CallRelayCodec.dialFailed(dial.call(),now)),null);
            dials.put(dial.call(),dial.sent());
            // The native-session path must prepare and accept media before forwarding a Watch-audio dial.
            if((!dial.phoneAudio() && !nativeWatchAudioDial) || !snapshot.available() || snapshot.calls().stream().anyMatch(c->c.state()!=CallRelayCodec.ENDED))
                return new Output(List.of(CallRelayCodec.dialFailed(dial.call(),now)),null);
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
}
