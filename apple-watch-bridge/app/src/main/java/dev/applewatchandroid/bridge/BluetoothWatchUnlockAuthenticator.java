package dev.applewatchandroid.bridge;

import android.os.Bundle;
import android.os.SystemClock;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

/** Native Watch authentication with explicitly selected Bluetooth signal-strength proximity. Main-thread owned. */
final class BluetoothWatchUnlockAuthenticator implements WatchUnlockAuthenticator {
    private final OperationalSessionAccess host;
    private final WatchUnlockSession.Connection connection;
    private final WatchUnlockKeyStore store;
    private final UUID localDevice,peerDevice;
    private final WatchUnlockStatusRead statusRead;
    private volatile WatchUnlockSession.Request request;
    private UUID enrollment;
    private Consumer<WatchUnlockSession.Authorization> authorization;
    private NativeAutoUnlockAuthenticationExchange exchange;
    private BluetoothUnlockProximity proximity;
    private byte[] token,matchedSecret,nextSecret;
    private int sequence;
    private boolean responseSent,proofVerified,conversation,confirming,checking;
    private Consumer<UUID> relock;
    private UUID relockToken;
    private long relockUntil;
    private UUID authorizationCatalogCommand;
    private boolean passcodeReady,catalogReady,authenticationStarted;

    BluetoothWatchUnlockAuthenticator(OperationalSessionAccess host,int user) throws Exception {
        this.host=host;connection=new WatchUnlockSession.Connection(UUID.fromString(host.pairing()),host.epoch(),user);
        var identity=host.identities().readRecord();
        try {
            OperationalSessionPolicy.requireMatchingActivatedPair(identity,host.pairing());
            localDevice=UUID.fromString(identity.localIdsDeviceUuid());
            peerDevice=UUID.fromString(identity.peerIdsDeviceId());
            store=new WatchUnlockKeyStore(host.context(),connection.pair(),localDevice,peerDevice);
            try(var saved=store.loadEnrollment()) { enrollment=saved.session(); }
        }finally { identity.destroy(); }
        statusRead=new WatchUnlockStatusRead(host);
        publishKeyCatalog(null);
    }
    @Override public WatchUnlockSession.Connection connection() {
        return host.connected() && !host.stopping() && connection.epoch().equals(host.epoch())
                && connection.pair().toString().equals(host.pairing())?connection:null;
    }
    @Override public void authorize(WatchUnlockSession.Request value,Consumer<WatchUnlockSession.Authorization> callback) {
        cancelAuthorization();clearPhoneUnlocked();
        if(value==null || callback==null || !value.connection().equals(connection())
                || WatchUnlockPhonePolicy.credentialTime(host.context())==0) { if(callback!=null)callback.accept(null);return; }
        request=value;authorization=callback;proximity=new BluetoothUnlockProximity(value.startedAt());sequence=1;
        authorizationCatalogCommand=publishKeyCatalog(null);
        if(authorizationCatalogCommand==null) { fail("WATCH_KEY_CATALOG_UNAVAILABLE");return; }
        statusRead.start(result->{
            if(request!=value)return;
            if(!current() || !"PAIRED_STATE_RECEIVED".equals(result.getString("code")) || !result.getBoolean("passcodeEnabled")) {
                fail("WATCH_PASSCODE_OR_CONNECTION_UNAVAILABLE");return;
            }
            passcodeReady=true;beginWhenReady();
        });
        host.handler().postDelayed(()-> { if(request==value && authorization!=null)fail("WATCH_AUTHORIZATION_TIMEOUT"); },
                Math.max(1,WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS-(SystemClock.elapsedRealtime()-value.startedAt())));
    }
    void check(Consumer<Bundle> callback) {
        var current=connection();
        if(current==null) { var result=new Bundle();result.putString("code","WATCH_DISCONNECTED");callback.accept(result);return; }
        authorize(new WatchUnlockSession.Request(UUID.randomUUID(),current,SystemClock.elapsedRealtime()),proof->{
            var result=new Bundle();result.putString("code",proof!=null?"WATCH_BLUETOOTH_AUTHENTICATION_VERIFIED":"WATCH_BLUETOOTH_CHECK_FAILED");
            result.putBoolean("verified",proof!=null);result.putBoolean("phoneUnlockRequested",false);
            host.log("WATCH UNLOCK dry check verified="+(proof!=null)+"; phoneUnlockRequested=false; valuesLogged=false.");
            cancelAuthorization();callback.accept(result);
        });
        checking=request!=null;
    }
    void cancelCheck() { if(checking)cancelAuthorization(); }
    private void beginWhenReady() {
        if(!authenticationStarted && passcodeReady && catalogReady && current()) {
            authenticationStarted=true;begin();
        }
    }
    private void begin() {
        byte[] seed=null,peer=null,secret=null,previous=null,payload=null;
        try(var local=store.load();var saved=store.loadEnrollment()) {
            if(!current())throw new IllegalStateException();
            enrollment=saved.session();seed=local.seed();peer=saved.peerRecord();secret=saved.secret();previous=saved.previousSecret();token=saved.rangingToken();
            exchange=new NativeAutoUnlockAuthenticationExchange(request.challenge(),seed,peer,secret,previous,token,new SecureRandom());
            payload=NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(request.challenge(),localDevice,
                    WatchUnlockPhonePolicy.credentialTime(host.context()),token,new SecureRandom());
            try(var command=new NativeNearbyGattProbeWire.Request(request.challenge(),connection.epoch(),
                    request.startedAt()+WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS+3000,payload,true,true)) {
                conversation=true;write(NativeNearbyGattProbeWire.command(command),false);
            }
        }catch(Exception unavailable) { fail("WATCH_AUTHENTICATION_UNAVAILABLE"); }
        finally { for(byte[] value:new byte[][]{seed,peer,secret,previous,payload})wipe(value); }
    }
    void receive(String line) {
        if(request==null)return;
        NativeNearbyGattProbeWire.Result event;
        try { event=NativeNearbyGattProbeWire.result(line,request.challenge(),connection.epoch()); }
        catch(IllegalArgumentException otherRequest) { return; }
        try(event) {
            if(connection()==null) { fail("WATCH_CONNECTION_CHANGED");return; }
            if("NATIVE_NEARBY_RSSI".equals(event.status())) {
                if(!confirming) { proximity.receive(event.data(),SystemClock.elapsedRealtime());publishProof(); }return;
            }
            if(!"NATIVE_NEARBY_MESSAGE_RECEIVED".equals(event.status())) { fail(event.status());return; }
            if(confirming) {
                var metadata=NativeAutoUnlockDiagnosticReply.inspect(event.data(),request.challenge(),token);
                if(metadata.envelopeAuthenticated() && metadata.type()==301)return;
                if(!NativeAutoUnlockCompletion.acknowledgement(event.data(),request.challenge(),token)) {
                    fail("WATCH_CONFIRMATION_REJECTED");return;
                }
                host.log("WATCH UNLOCK native success acknowledged; bluetoothProximity=true; valuesLogged=false.");
                cancelAuthorization();return;
            }
            if(!current()) { fail("WATCH_AUTHORIZATION_EXPIRED");return; }
            var metadata=NativeAutoUnlockDiagnosticReply.inspect(event.data(),request.challenge(),token);
            if(!metadata.envelopeAuthenticated() || metadata.error()>0) {
                host.log("WATCH UNLOCK native rejection: envelopeAuthenticated="+metadata.envelopeAuthenticated()
                        +" nativeType="+metadata.type()+" nativeError="+metadata.error()+"; valuesLogged=false.");
                fail("WATCH_NATIVE_POLICY_REJECTED");return;
            }
            if(metadata.type()==301 && metadata.keyBytes()<1)return;
            byte[] response=null;
            try {
                if(!responseSent) { response=exchange.response(event.data());responseSent=true;send(response); }
                else if(!proofVerified) {
                    var proof=exchange.finish(event.data(),key->{ },(matched,next)-> {
                        matchedSecret=matched.clone();nextSecret=next.clone();
                    });
                    exchange=null;
                    if(!proof.peerSignatureVerified()) { fail("WATCH_NATIVE_PROOF_REJECTED");return; }
                    proofVerified=true;publishProof();
                }
            }finally { wipe(response); }
        }catch(RuntimeException rejected) { fail("WATCH_NATIVE_RESPONSE_REJECTED"); }
    }
    private void publishProof() {
        if(authorization==null || !proofVerified || !current() || !proximity.verified(SystemClock.elapsedRealtime()))return;
        try (var saved = store.loadEnrollment()) {
            byte[] current = saved.secret(), previous = saved.previousSecret();
            try {
                if (!enrollment.equals(saved.session()) || matchedSecret == null
                        || !(java.security.MessageDigest.isEqual(current, matchedSecret)
                        | java.security.MessageDigest.isEqual(previous, matchedSecret))
                        || WatchUnlockPhonePolicy.credentialTime(host.context()) == 0) {
                    fail("WATCH_ENROLLMENT_CHANGED"); return;
                }
            } finally { wipe(current); wipe(previous); }
        } catch (Exception invalid) { fail("WATCH_ENROLLMENT_UNAVAILABLE"); return; }
        var callback=authorization;authorization=null;
        host.log("WATCH UNLOCK fresh authorization verified; bluetoothProximity=true; elapsedMs="
                +(SystemClock.elapsedRealtime()-request.startedAt())+"; valuesLogged=false.");
        // Watch 21S71 gates this escrow proof on unlocked/on-wrist/not-asleep state. Disabling
        // wrist detection invalidates its escrow secrets; passcode was checked on this live IDS link.
        callback.accept(new WatchUnlockSession.Authorization(request.challenge(),connection,true,true,true,true,true,true));
    }
    @Override public void phoneUnlocked(WatchUnlockSession.Request value,UUID card,Consumer<UUID> callback) {
        byte[] confirmation=null;
        try {
            if(request!=value || !proofVerified || !current() || card==null || callback==null)throw new IllegalStateException();
            store.saveRotatedSecrets(enrollment,matchedSecret,nextSecret);
            relockToken=card;relock=callback;relockUntil=SystemClock.elapsedRealtime()+WatchUnlockSession.RELOCK_TIMEOUT_MS;
            confirming=true;confirmation=NativeAutoUnlockCompletion.confirmation(request.challenge(),token,new SecureRandom());send(confirmation);
            UUID id=request.challenge();
            host.handler().postDelayed(()-> { if(request!=null && request.challenge().equals(id))fail("WATCH_CONFIRMATION_TIMEOUT"); },2500);
        }catch(Exception unavailable) { fail("WATCH_CONFIRMATION_UNAVAILABLE"); }
        finally { wipe(confirmation);wipe(matchedSecret);matchedSecret=null;wipe(nextSecret);nextSecret=null; }
    }
    void application(BridgeApplicationEventCodec.Event event) {
        if(!NativeAutoUnlockCompletion.relockRoute(event.topic,event.protobufType,event.response)
                && !(NativePairedUnlockStatus.TOPIC.equals(event.topic) && event.protobufType==NativePairedUnlockStatus.RESPONSE)
                && !(NativeAutoUnlockWire.KEY_TOPIC.equals(event.topic) && event.protobufType==NativeAutoUnlockWire.KEY_REQUEST && !event.response))return;
        if(android.os.Looper.myLooper()!=host.handler().getLooper()) {
            byte[] body=event.payload();
            var queued=new BridgeApplicationEventCodec.Event(event.topic,event.protobufType,event.response,body);wipe(body);
            host.handler().post(()-> { try(queued) { application(queued); } });return;
        }
        statusRead.receive(event);
        if(connection()!=null && NativeAutoUnlockWire.KEY_TOPIC.equals(event.topic)
                && event.protobufType==NativeAutoUnlockWire.KEY_REQUEST && !event.response) {
            byte[] body=event.payload();
            try { publishKeyCatalog(body); }finally { wipe(body); }
        }
        if(relock==null || connection()==null || SystemClock.elapsedRealtime()>=relockUntil
                || !NativeAutoUnlockCompletion.relockRoute(event.topic,event.protobufType,event.response))return;
        byte[] body=event.payload();
        try {
            if(!NativeAutoUnlockCompletion.relock(body))return;
            host.log("WATCH UNLOCK native relock accepted; oneUse=true; valuesLogged=false.");
            var callback=relock;UUID card=relockToken;clearPhoneUnlocked();callback.accept(card);
        }finally { wipe(body); }
    }
    private UUID publishKeyCatalog(byte[] requested) {
        if(connection()==null)return null;
        byte[] record=null,peer=null,reply=null;
        try(var local=store.load();var saved=store.loadEnrollment()) {
            record=local.record();peer=saved.peerRecord();
            reply=requested==null?NativeAutoUnlockKeyTransfer.response(localDevice,record)
                    :NativeAutoUnlockKeyTransfer.responseToRequest(requested,localDevice,peerDevice,peer,record);
            UUID keyCatalogCommand=UUID.randomUUID();
            boolean queued=OperationalWatchService.sendCommand(NativeAutoUnlockWire.keyReply(reply),keyCatalogCommand,connection.epoch());
            host.log("WATCH UNLOCK public key catalog queued="+queued+" responseToWatchRequest="+(requested!=null)+"; valuesLogged=false.");
            return queued?keyCatalogCommand:null;
        }catch(Exception unavailable) { host.log("WATCH UNLOCK public key catalog unavailable; identityUnchanged=true; valuesLogged=false."); }
        finally { wipe(record);wipe(peer);wipe(reply); }
        return null;
    }
    void receipt(BridgeCommandCodec.Status status) {
        if(android.os.Looper.myLooper()!=host.handler().getLooper()) { host.handler().post(()->receipt(status));return; }
        if(authorizationCatalogCommand!=null && authorizationCatalogCommand.equals(status.id())
                && connection.epoch().equals(status.epoch())) {
            if(status.stage()==BridgeCommandCodec.Stage.APP_ACK_RECEIVED) { catalogReady=true;beginWhenReady(); }
            else if(status.stage()==BridgeCommandCodec.Stage.REJECTED || status.stage()==BridgeCommandCodec.Stage.FAILED
                    || status.stage()==BridgeCommandCodec.Stage.EXPIRED || status.stage()==BridgeCommandCodec.Stage.UNKNOWN)
                fail("WATCH_KEY_CATALOG_UNAVAILABLE");
        }
    }
    private boolean current() {
        return request!=null && connection()!=null && SystemClock.elapsedRealtime()>=request.startedAt()
                && SystemClock.elapsedRealtime()-request.startedAt()<WatchUnlockSession.AUTHORIZATION_TIMEOUT_MS;
    }
    private void send(byte[] payload) {
        try(var next=new NativeNearbyGattProbeWire.Continuation(request.challenge(),connection.epoch(),sequence++,payload)) {
            write(NativeNearbyGattProbeWire.next(next),false);
        }
    }
    private void write(String line,boolean closing) {
        UUID id=request.challenge();
        host.commands().execute(()-> {
            var pending=request;
            if(connection()==null || !closing && (pending==null || !id.equals(pending.challenge())))return;
            try {
                var input=host.input();if(input==null)throw new IllegalStateException();
                synchronized(input) { input.write(line);input.newLine();input.flush(); }
            }catch(Exception unavailable) { host.handler().post(()-> { if(request!=null && id.equals(request.challenge()))fail("WATCH_TRANSPORT_UNAVAILABLE"); }); }
        });
    }
    private void fail(String code) {
        host.log("WATCH UNLOCK result="+code+"; valuesLogged=false.");
        var callback=authorization;authorization=null;cancelAuthorization();if(callback!=null)callback.accept(null);
    }
    @Override public void cancelAuthorization() {
        authorization=null;
        if(conversation && request!=null && connection()!=null)try {
            try(var next=new NativeNearbyGattProbeWire.Continuation(request.challenge(),connection.epoch(),sequence++,new byte[0])) {
                write(NativeNearbyGattProbeWire.next(next),true);
            }
        }catch(RuntimeException ignored) { }
        conversation=false;request=null;statusRead.disconnected();responseSent=false;proofVerified=false;confirming=false;checking=false;
        authorizationCatalogCommand=null;passcodeReady=false;catalogReady=false;authenticationStarted=false;
        if(exchange!=null)exchange.close();exchange=null;
        for(byte[] value:new byte[][]{token,matchedSecret,nextSecret})wipe(value);token=null;matchedSecret=null;nextSecret=null;
    }
    @Override public void clearPhoneUnlocked() { relock=null;relockToken=null;relockUntil=0; }
    private static void wipe(byte[] value) { if(value!=null)Arrays.fill(value,(byte)0); }
}
