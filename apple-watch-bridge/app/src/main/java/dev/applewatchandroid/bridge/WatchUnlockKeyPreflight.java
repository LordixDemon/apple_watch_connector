package dev.applewatchandroid.bridge;

import android.os.Bundle;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

/** Native enrollment preflight, with an explicit opt-in companion key response. Never grants trust. */
final class WatchUnlockKeyPreflight {
    private final OperationalSessionAccess host;
    private Consumer<Bundle> completion;
    private UUID pair, epoch, request;
    private long startedAt;
    private String stage;
    private boolean keyRequestObserved;
    private boolean keyReplyQueued;
    private UUID localDevice, peerDevice;
    private String localDeviceLabel;
    private NativeAutoUnlockLocalKey localKey;
    private UUID keyReplyId;
    private String keyReplyStage;
    private int keyRequestCount;
    private boolean preflightQueued;
    private byte[] peerKey;
    private NativeAutoUnlockEnrollmentExchange pairingExchange;
    private WatchUnlockKeyStore keyStore;

    WatchUnlockKeyPreflight(OperationalSessionAccess host) { this.host = host; }

    synchronized void start(Consumer<Bundle> callback) {
        if (completion != null) { callback.accept(result("BUSY")); return; }
        completion = callback;
        stage = "NOT_QUEUED"; keyRequestObserved = false; keyReplyQueued = false;
        keyReplyId=null;keyReplyStage="NOT_QUEUED";keyRequestCount=0;
        preflightQueued=false;
        try {
            if (!host.connected() || host.stopping() || host.epoch() == null || host.pairing() == null) {
                finish("WATCH_DISCONNECTED", null); return;
            }
            pair = UUID.fromString(host.pairing()); epoch = host.epoch(); request = UUID.randomUUID();
            var record=host.identities().readRecord();
            try {
                OperationalSessionPolicy.requireMatchingActivatedPair(record,host.pairing());
                localDevice=UUID.fromString(record.localIdsDeviceUuid());peerDevice=UUID.fromString(record.peerIdsDeviceId());
                // IDSDevice.uniqueID is Apple's UUIDString spelling, not Java's lowercase UUID.
                localDeviceLabel=localDevice.toString().toUpperCase(java.util.Locale.ROOT);
            } finally { record.destroy(); }
            keyStore = new WatchUnlockKeyStore(host.context(), pair, localDevice, peerDevice);
            keyStore.requireNewOrPendingEnrollment();
            localKey = keyStore.loadOrCreate();
            startedAt = SystemClock.elapsedRealtime();
            queueKeyReply(localDeviceLabel);
            if(completion==null)return;
            UUID token = request;
            host.handler().postDelayed(() -> {
                synchronized (WatchUnlockKeyPreflight.this) {
                    if (completion != null && token.equals(request)) finish("WATCH_ENROLLMENT_NO_REPLY", null);
                }
            }, timeout());
        } catch (Exception invalid) { finish("WATCH_REQUEST_FAILED", null); }
    }

    synchronized void receipt(BridgeCommandCodec.Status status) {
        if(completion!=null && status.id().equals(keyReplyId) && status.epoch().equals(epoch)) {
            keyReplyStage=status.stage().name();
            if(!preflightQueued && status.stage()==BridgeCommandCodec.Stage.APP_ACK_RECEIVED) {
                try { queuePreflight(); }catch(Exception invalid) { finish("WATCH_REQUEST_FAILED",null); }
            } else if(status.stage()==BridgeCommandCodec.Stage.REJECTED || status.stage()==BridgeCommandCodec.Stage.FAILED
                    || status.stage()==BridgeCommandCodec.Stage.EXPIRED || status.stage()==BridgeCommandCodec.Stage.UNKNOWN) {
                finish("WATCH_KEY_TRANSPORT_UNAVAILABLE",null);
            }
            return;
        }
        if (completion == null || !status.id().equals(request) || !status.epoch().equals(epoch)) return;
        stage = status.stage().name();
        switch (status.stage()) {
            case REJECTED, EXPIRED, FAILED, UNKNOWN -> finish("WATCH_ENROLLMENT_TRANSPORT_UNAVAILABLE", null);
            default -> { }
        }
    }

    synchronized void receive(BridgeApplicationEventCodec.Event event) {
        if (completion == null) return;
        if (!host.connected() || host.stopping() || !epoch.equals(host.epoch())
                || !pair.toString().equals(host.pairing()) || SystemClock.elapsedRealtime() - startedAt >= timeout()) {
            finish("WATCH_CONNECTION_CHANGED", null); return;
        }
        if (NativeAutoUnlockWire.KEY_TOPIC.equals(event.topic) && event.protobufType == NativeAutoUnlockWire.KEY_REQUEST && !event.response) {
            byte[] payload=event.payload();
            try(var keys=NativeAutoUnlockKeyTransfer.request(payload,localDevice)) {
                keyRequestObserved = true;
                keyRequestCount++;
                if(!keys.targetMatches()) { finish("WATCH_KEY_TARGET_MISMATCH",null);return; }
                {
                    if(!keys.peer().equals(peerDevice)) { finish("WATCH_KEY_PEER_MISMATCH",null);return; }
                    byte[] received=keys.key();
                    try {
                        if(peerKey!=null && !java.security.MessageDigest.isEqual(peerKey,received)) {
                            finish("WATCH_KEY_PEER_CHANGED",null);return;
                        }
                        if(peerKey==null)peerKey=received.clone();
                    }finally { wipe(received); }
                }
                if(preflightQueued && keyRequestCount<=4) {
                    queueKeyReply(keys.target()==null?localDeviceLabel:keys.target());
                }
            }catch(Exception invalid) { finish("WATCH_KEY_REQUEST_REJECTED",null); }
            finally { wipe(payload); }
            return;
        }
        boolean companionResponse = NativeAutoUnlockWire.KEY_TOPIC.equals(event.topic)
                && (event.protobufType == 102 || event.protobufType == 104 || event.protobufType == 105);
        if (!companionResponse && (!NativeAutoUnlockEnvelope.TOPIC.equals(event.topic)
                || event.protobufType != NativeAutoUnlockEnvelope.PROTOBUF_TYPE)) return;
        byte[] payload = null, inner = null;
        try {
            payload = event.payload();
            int nativeType;
            if(companionResponse) { nativeType=event.protobufType;inner=NativeAutoUnlockKeyTransfer.sessionPayload(payload,request); }
            else try(var envelope=NativeAutoUnlockEnvelope.decode(payload,request)) { nativeType=envelope.type();inner=envelope.payload(); }
            var fields = AppleKeychainWire.fields(inner);
            try {
                if(companionResponse && nativeType==102 && fields.containsKey(3)
                        && (!fields.containsKey(5) || AppleKeychainWire.number(fields,5)==0)) {
                    startPairingExchange(payload);return;
                }
                if(companionResponse && nativeType==104 && pairingExchange!=null) {
                    finishPairingExchange(payload);return;
                }
                var metadata = new Bundle();
                metadata.putInt("nativeType", nativeType);
                finish(nativeType==105?"WATCH_LOCKED":"WATCH_ENROLLMENT_REPLY_RECEIVED", metadata);
            } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        } catch (IllegalArgumentException unrelatedOrMalformed) {
            // An unrelated or malformed session cannot complete this request.
        } finally { wipe(payload); wipe(inner); }
    }

    synchronized void disconnected() { finish("WATCH_DISCONNECTED", null); }
    private void startPairingExchange(byte[] setup) {
        byte[] seed=null,secret=new byte[32],step=null,record=null;
        try {
            if(pairingExchange!=null || peerKey==null)throw new IllegalArgumentException();
            new java.security.SecureRandom().nextBytes(secret);seed=localKey.seed();record=localKey.record();
            pairingExchange=new NativeAutoUnlockEnrollmentExchange(request,seed,peerKey,secret,new java.security.SecureRandom());
            step=pairingExchange.response(setup);
            keyStore.saveEnrollment(request,peerKey,secret,null,record);
            if(!OperationalWatchService.sendCommand(NativeAutoUnlockWire.pairingStep(request,step),UUID.randomUUID(),epoch))throw new IllegalStateException();
            host.log("WATCH UNLOCK STS response queued=true pendingMaterialSealed=true; authorizationGranted=false; valuesLogged=false.");
        }catch(Exception rejected) { finish("WATCH_PAIRING_STEP_REJECTED",null); }
        finally { wipe(seed);wipe(secret);wipe(step);wipe(record); }
    }

    private void finishPairingExchange(byte[] wire) {
        byte[] token=null,secret=null,record=null;
        try {
            token=pairingExchange.finish(wire);secret=pairingExchange.secret();record=localKey.record();
            keyStore.saveEnrollment(request,peerKey,secret,token,record);
            var metadata=new Bundle();metadata.putBoolean("nativePairingSaved",true);metadata.putInt("nativeType",104);
            finish("WATCH_NATIVE_PAIRING_SAVED",metadata);
        }catch(Exception rejected) { finish("WATCH_PAIRING_FINAL_REJECTED",null); }
        finally { wipe(token);wipe(secret);wipe(record); }
    }

    private void queueKeyReply(String label) {
        byte[] record=localKey.record(),reply=null;
        try {
            reply=NativeAutoUnlockKeyTransfer.response(label,record);keyReplyId=UUID.randomUUID();keyReplyStage="NOT_QUEUED";
            keyReplyQueued=OperationalWatchService.sendCommand(NativeAutoUnlockWire.keyReply(reply),keyReplyId,epoch);
            if(!keyReplyQueued)finish("WATCH_KEY_REPLY_NOT_QUEUED",null);
        } finally { wipe(record);wipe(reply); }
    }

    private void queuePreflight() {
        if(SystemClock.elapsedRealtime()-startedAt>=timeout()) { finish("WATCH_ENROLLMENT_NO_REPLY",null);return; }
        byte[] record = localKey.record(), plain = null, peer = null, sealed = null;
        try {
            plain = NativeAutoUnlockWire.preflight(request, NativeAutoUnlockWire.preflightCommand(record));
            peer = new HealthPeerIdentityStore(new java.io.File(host.context().getFilesDir(), "health-peer-identity").toPath())
                    .read(pair, localDevice, peerDevice);
            sealed = host.identities().encryptHealthData(plain, peer);
            String command = NativeAutoUnlockWire.SEALED_PREFLIGHT + java.util.Base64.getEncoder().encodeToString(sealed);
            preflightQueued = OperationalWatchService.sendCommand(command, request, epoch);
        } catch (Exception unavailable) {
            finish("WATCH_PROTECTION_UNAVAILABLE", null);
            return;
        } finally { wipe(record); wipe(plain); wipe(peer); wipe(sealed); }
        host.log("WATCH UNLOCK setup queued="+preflightQueued+" keyReplyStage="+keyReplyStage+"; valuesLogged=false.");
        if(!preflightQueued)finish("WATCH_REQUEST_NOT_QUEUED",null);
    }

    private void finish(String code, Bundle metadata) {
        Consumer<Bundle> callback = completion; completion = null;
        if(localKey!=null)localKey.close();localKey=null;
        if(pairingExchange!=null)pairingExchange.close();pairingExchange=null;wipe(peerKey);peerKey=null;keyStore=null;
        if (callback == null) return;
        Bundle result = result(code);
        result.putString("transportStage", stage);
        result.putBoolean("keyRequestObserved", keyRequestObserved);
        result.putBoolean("keyReplyQueued", keyReplyQueued);
        result.putString("keyReplyStage",keyReplyStage);result.putInt("keyRequestCount",keyRequestCount);
        if (metadata != null) result.putAll(metadata);
        host.log("WATCH UNLOCK enrollment preflight=" + code + " stage=" + stage
                + "; authorizationGranted=false; valuesLogged=false.");
        callback.accept(result);
    }

    private static Bundle result(String code) {
        var result = new Bundle(); result.putString("code", code); result.putBoolean("authorizationAvailable", false);
        return result;
    }
    private long timeout() { return 40_000; }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
