package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static dev.applewatchandroid.bridge.HalTransportSession.wipe;
import static dev.applewatchandroid.bridge.ProtocolHost.log;

/** Session-scoped Phone Continuity calls and real-time media on the modern IDS runner. */
final class ModernCallRelay {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;
    private final SecureRandom callMediaRandom = new SecureRandom();
    private CallRelaySession calls = new CallRelaySession();
    private CallRelayNativeSession callSessions = new CallRelayNativeSession();
    private final Set<UUID> unavailableCallAudio = new HashSet<>();
    private CallMediaAudioBackend callAudio;
    private UUID callAudioCall;
    private CallRelayNativeSession.Media callAudioMedia;
    private CallMediaRtpCodec callRtp;
    private boolean callAudioActive, callAudioStarted, callAudioClockLogged;
    private long callAudioStartWait, callAudioReceived, callAudioSent, callAudioDialDeadline, callAudioDatagrams;

    ModernCallRelay(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void reset() {
        closeCallAudio();
        calls = new CallRelaySession();
        callSessions = new CallRelayNativeSession();
        unavailableCallAudio.clear();
    }

    boolean audioPending() { return callAudio != null; }

    void snapshot(BridgeCommandCodec.Request request, byte[] payload, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished || !request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Call state outside active transport");
        }
        var snapshot = CallRelayCodec.Snapshot.decode(payload);
        prepareCallAudio(snapshot);
        processCalls(calls.update(snapshot, System.currentTimeMillis()), remoteCid);
        ProtocolHost.OPERATIONAL_REQUESTS.callStateConsumed(request);
    }

    void receive(IdsModernSessionCoordinator.SessionEvent event, int remoteCid) {
        if (!runner.operationalSnapshotPublished || runner.activeIdsBridge == null) return;
        if (event.type != IdsModernSessionCoordinator.EventType.DATA_RECEIVED) return;
        boolean callTopic = CallRelayCodec.TOPIC.equals(event.topic);
        boolean sessionCommand = IdsSocketPairCodec.isSessionCommand(event.command);
        if (sessionCommand && callTopic) {
            byte[] payload = event.payload();
            try {
                byte[] context = callSessions.receive(event.command, payload);
                try {
                    if (context != null) processCalls(calls.receive(context, event.messageUuid,
                            System.currentTimeMillis(), event.command == IdsSocketPairCodec.COMMAND_SESSION_INVITATION),
                            remoteCid);
                    runner.activeIdsBridge.ids().callMedia.retain(callSessions.mediaSessionIds());
                    var replies = callSessions.drainMediaReplies();
                    try {
                        for (var reply : replies) sendCallFrame(reply, remoteCid);
                    } finally { replies.forEach(reply -> wipe(reply.payload())); }
                } finally { wipe(context); }
            } catch (Exception unavailable) {
                log("CALL RELAY native: session unavailable or rejected; contents logged=false.");
            } finally { wipe(payload); }
        } else if (callTopic && event.command == IdsSocketPairCodec.COMMAND_DATA) {
            byte[] payload = event.payload();
            try {
                processCalls(calls.receive(payload, event.messageUuid, System.currentTimeMillis()), remoteCid);
            } catch (Exception unavailable) {
                log("CALL RELAY native message unavailable or rejected; contents logged=false.");
            } finally { wipe(payload); }
        }
    }

    private void prepareCallAudio(CallRelayCodec.Snapshot snapshot) {
        var live=new HashSet<UUID>();
        for(var call:snapshot.calls())if(call.state()!=CallRelayCodec.ENDED)live.add(call.id());
        callSessions.retainLiveCalls(live);unavailableCallAudio.retainAll(live);
        if(callAudioDialDeadline>0 && snapshot.calls().stream().anyMatch(c->c.id().equals(callAudioCall)))callAudioDialDeadline=0;
        if(callAudio!=null && snapshot.available() && snapshot.calls().isEmpty()
                && callAudioDialDeadline>BridgeClock.elapsedRealtime())return;
        if(callAudio!=null && (!live.contains(callAudioCall) || live.size()!=1))closeCallAudio();
        if(live.size()!=1)return; // A separate call-waiting audio route has not been negotiated.
        for(var call:snapshot.calls())if(live.contains(call.id())) {
            // Outgoing ringback/media must start while dialing, before the remote party answers.
            callAudioActive=call.state()==CallRelayCodec.ACTIVE || (call.outgoing() && call.state()==CallRelayCodec.DIALING);
            if(callAudio==null && !unavailableCallAudio.contains(call.id())
                    && (call.state()==CallRelayCodec.INCOMING || call.state()==CallRelayCodec.ACTIVE)) {
                try {
                    callAudio=(CallMediaAudioBackend)Class.forName("dev.applewatchandroid.bridge.RootCallAudio")
                            .getMethod("open").invoke(null);
                    callAudioCall=call.id();
                    callSessions.prepareMedia(call.id(),Integer.toUnsignedLong(callMediaRandom.nextInt()));
                    log("CALL MEDIA: Android Opus prepared; callAudioCaptureStarted=false; audioVerified=false.");
                } catch(Exception unavailable) {
                    unavailableCallAudio.add(call.id());closeCallAudio();
                    Throwable cause=unavailable instanceof java.lang.reflect.InvocationTargetException invocation
                            ?invocation.getCause():unavailable;
                    log("CALL MEDIA: Android redirection unavailable; error="+cause.getClass().getSimpleName()
                            +"; phone audio retained; contents logged=false.");
                }
            }
            if(callAudio!=null)callAudio.setMuted(call.muted());
        }
    }

    private boolean prepareOutgoingCallAudio(byte[] payload,int remoteCid) {
        if(callAudio!=null)return false;
        try {
            var dial=CallRelayCodec.dial(payload,System.currentTimeMillis());
            callAudio=(CallMediaAudioBackend)Class.forName("dev.applewatchandroid.bridge.RootCallAudio")
                    .getMethod("open").invoke(null);
            callAudioCall=dial.call();callAudioDialDeadline=BridgeClock.elapsedRealtime()+15_000;
            var answer=callSessions.acceptDial(payload,Integer.toUnsignedLong(callMediaRandom.nextInt()),System.currentTimeMillis());
            try { sendCallFrame(answer,remoteCid); } finally { wipe(answer.payload()); }
            log("CALL MEDIA: outgoing native offer accepted; Android placement not yet dispatched; captureStarted=false.");
            return true;
        } catch(Exception unavailable) {
            closeCallAudio();log("CALL MEDIA: outgoing preflight failed; Android placement blocked; contents logged=false.");
            return false;
        }
    }

    private void closeCallAudio() {
        if(callAudio!=null) {
            try { callAudio.close(); } catch(RuntimeException ignored) { }
            log("CALL MEDIA: closed; watchOpusPackets="+callAudioReceived+" phoneOpusPackets="+callAudioSent
                    +" acceptedWatchDatagrams="+callAudioDatagrams+"; audibleAudioVerified=false; contents logged=false.");
        }
        callAudio=null;callAudioCall=null;callAudioMedia=null;callRtp=null;
        callAudioActive=false;callAudioStarted=false;callAudioClockLogged=false;
        callAudioStartWait=0;callAudioReceived=0;callAudioSent=0;callAudioDialDeadline=0;callAudioDatagrams=0;
        if(callSessions!=null)callSessions.clearPreparedMedia();
    }

    void poll(int remoteCid) {
        if (runner.activeIdsBridge == null) return;
        var transport = runner.activeIdsBridge.ids().callMedia;
        if (callAudio == null && !transport.hasLanes()) return;
        transport.retain(callSessions.mediaSessionIds());
        String stage="session-state";
        try {
            if(callAudioDialDeadline>0 && BridgeClock.elapsedRealtime()>=callAudioDialDeadline) {
                UUID expired=callAudioCall;closeCallAudio();
                processCalls(new CallRelaySession.Output(List.of(CallRelayCodec.dialFailed(expired,System.currentTimeMillis())),
                        CallRelayCodec.cancelDial(expired,System.currentTimeMillis())),remoteCid);
                log("CALL MEDIA: outgoing Android observation timed out; pending placement cancelled.");
            }
            for(var media:callSessions.media())if(media.call().equals(callAudioCall) && !media.equals(callAudioMedia)) {
                callAudioMedia=media;callRtp=new CallMediaRtpCodec(media.localSsrc(),media.remoteSsrc(),
                        callMediaRandom.nextInt(65536),Integer.toUnsignedLong(callMediaRandom.nextInt()));
                log("CALL MEDIA: native Opus offer accepted; currentCall=true; audibleAudioVerified=false.");
            }
            if(callAudio!=null && callAudioMedia!=null && callAudioActive && callSessions.watchRequestedAudio(callAudioCall)
                    && transport.established(callAudioMedia.session())
                    && !callAudioStarted) {
                if(callAudioStartWait==0)callAudioStartWait=BridgeClock.elapsedRealtime();
                callAudioStarted=callAudio.start();
                if(callAudioStarted)log("CALL MEDIA: Android call redirection started; audibleAudioVerified=false.");
                else if(BridgeClock.elapsedRealtime()-callAudioStartWait>10_000)throw new IllegalStateException("Call audio mode did not start");
            }
            var packets=transport.drain();
            try { for(var packet:packets) {
                if(callAudio==null || callRtp==null || !packet.session().equals(callAudioMedia.session()))continue;
                callAudioDatagrams++;
                if(!callAudioStarted)continue;
                try {
                    var frames=callRtp.decode(packet.bytes());
                    try { for(var audio:frames) {
                        callAudio.receive(audio);callAudioReceived++;
                    } } finally { frames.forEach(CallMediaRtpCodec.Audio::close); }
                    if(!callAudioClockLogged && callRtp.observedClockRate()>0) {
                        callAudioClockLogged=true;log("CALL MEDIA: observed Watch RTP clock="+callRtp.observedClockRate()
                                +"; audioPayloadLogged=false.");
                    }
                } catch(IllegalArgumentException unsupported) {
                    // The peer also sends control/RTCP on its datagram socket; these are not PCM input.
                }
            } } finally { packets.forEach(CallMediaTransportSession.Datagram::close); }
            if(callAudio==null || !callAudioStarted || callRtp==null)return;
            stage="poll-android-audio";
            var outgoing=callAudio.poll();
            try { for(var audio:outgoing) {
                if(callAudio==null || callAudioMedia==null || !transport.established(callAudioMedia.session()))break;
                stage="encode-phone-rtp";
                byte[] rtp=callRtp.encode(audio.bytes(),audio.presentationUs());
                try {
                    stage="send-phone-media";
                    var frames=runner.activeIdsBridge.sendCallMedia(callAudioMedia.session(),rtp);
                    if (!frames.isEmpty() && ++callAudioSent == 1) {
                        log("CALL MEDIA: first phone Opus packet queued for Watch.");
                    }
                    stage="write-phone-media";
                    session.normalLink.sendNormalFrames(remoteCid,frames,"NORMAL CALL MEDIA UDP");
                } finally { wipe(rtp); }
            } } finally { outgoing.forEach(CallMediaRtpCodec.Audio::close); }
        } catch(Exception unavailable) {
            String category=unavailable.getClass().getSimpleName();
            if(unavailable.getMessage()!=null && unavailable.getMessage().startsWith("Call audio "))
                category=unavailable.getMessage();
            if(callAudioCall!=null)unavailableCallAudio.add(callAudioCall);
            closeCallAudio();transport.retain(Set.of());
            String origin=Arrays.stream(unavailable.getStackTrace())
                    .filter(frame->frame.getClassName().startsWith("dev.applewatchandroid.bridge."))
                    .findFirst().map(frame->frame.getClassName().substring(frame.getClassName().lastIndexOf('.')+1)
                            +"."+frame.getMethodName()+":"+frame.getLineNumber()).orElse("framework");
            log("CALL MEDIA: audio route stopped; error="+category+" stage="+stage+" origin="+origin
                    +"; Android call state unchanged; audioPayloadLogged=false.");
        }
    }

    private void sendCallFrame(CallRelayNativeSession.Frame frame,int remoteCid) throws Exception {
        runner.activeIdsBridge.ids().callMedia.retain(callSessions.mediaSessionIds());
        try(var sent=frame.command()==IdsSocketPairCodec.COMMAND_DATA
                ?runner.activeIdsBridge.sendApplicationData(CallRelayCodec.TOPIC,frame.payload())
                :runner.activeIdsBridge.sendCallSessionData(frame.command(),frame.payload())) {
            runner.processModernIdsOutput(sent,remoteCid,"NORMAL CALL RELAY STATE");
        }
    }

    private void processCalls(CallRelaySession.Output output, int remoteCid) throws Exception {
        try {
            for (byte[] message : output.messages()) {
                var frames = callSessions.outgoing(message);
                try {
                    for (var frame : frames) sendCallFrame(frame, remoteCid);
                } finally { frames.forEach(frame -> wipe(frame.payload())); }
            }
            if (output.control() != null) {
                var control = CallRelayCodec.control(output.control());
                int eventType = 0;
                if (control.type() == 2 && !CallRelayCodec.dial(output.control(), System.currentTimeMillis()).phoneAudio()) {
                    if (!prepareOutgoingCallAudio(output.control(), remoteCid)) {
                        processCalls(new CallRelaySession.Output(
                                List.of(CallRelayCodec.dialFailed(control.call(), System.currentTimeMillis())), null), remoteCid);
                        return;
                    }
                    eventType = CallRelayCodec.MEDIA_PREPARED_DIAL;
                } else if (control.type() == 9 && control.call().equals(callAudioCall)) closeCallAudio();
                runner.appServices.publishApplicationEvent(CallRelayCodec.TOPIC, eventType, false, output.control());
            }
            runner.flushPendingIdsFrames(remoteCid);
        } finally {
            output.messages().forEach(HalTransportSession::wipe);
            wipe(output.control());
        }
    }
}
