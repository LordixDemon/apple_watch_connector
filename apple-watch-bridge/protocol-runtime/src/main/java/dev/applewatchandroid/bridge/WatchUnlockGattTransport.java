package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;
import static dev.applewatchandroid.bridge.HalTransportSession.wipe;

/** Request-scoped ATT and RSSI on the authenticated Watch ACL. */
final class WatchUnlockGattTransport {
    static final String TX_LABEL = "NATIVE NEARBY GATT control";
    private NativeNearbyGattExchange nativeNearbyProbe;
    private NativeNearbyGattProbeWire.Request nativeNearbyProbeRequest;
    private int nativeNearbyNextSequence;
    private NativeNearbyGattProbeWire.Request nativeNearbyRssiRequest;
    private long nativeNearbyRssiAt;
    private int nativeNearbyRssiHandle=-1,nativeNearbyRssiCount;
    private final HalTransportSession session;
    private volatile int encryptedHandle = -1;

    WatchUnlockGattTransport(HalTransportSession session) { this.session = session; }

    boolean encrypted() {
        return encryptedHandle >= 0 && session.connectionHandle == encryptedHandle;
    }

    void encryptionStarted(int handle) { encryptedHandle = handle; }

    boolean encryptionLost(byte[] event) {
        if (event.length == 0 || (event[0] != 8 && event[0] != 0x59 && event[0] != 0x30)) return false;
        var change = HciCodec.parseEncryptionChange(event);
        if (change == null) change = HciCodec.parseEncryptionKeyRefreshComplete(event);
        return change != null && change.connectionHandle == encryptedHandle
                && (change.status != 0 || change.encryptionEnabled == 0);
    }

    void onEvent(byte[] event) throws Exception {
        if (!encrypted()) return;
        var disconnected = HciCodec.parseDisconnectionComplete(event);
        boolean lost = encryptionLost(event);
        if ((disconnected != null && disconnected.connectionHandle == encryptedHandle) || lost) {
            reset();
            if (lost && session.idsSession.operationalSnapshotPublished)
                throw new IllegalStateException("Watch link encryption lost");
            return;
        }
        if (nativeNearbyRssiRequest != null && event.length >= 5 && event[0] == 14
                && event[3] == 5 && event[4] == 20) {
            byte[] sample = BluetoothUnlockProximity.sample(event, nativeNearbyRssiHandle, BridgeClock.elapsedRealtime());
            try {
                if (sample != null && nativeNearbyRssiRequest == nativeNearbyProbeRequest)
                    System.out.println(NativeNearbyGattProbeWire.event(nativeNearbyRssiRequest, "NATIVE_NEARBY_RSSI", sample));
            } finally {
                wipe(sample);
                nativeNearbyRssiRequest = null;
            }
        }
    }
    void reset() {
        encryptedHandle = -1;
        closeNativeNearbyProbe();
        nativeNearbyRssiRequest = null;
        var request = PENDING_NATIVE_NEARBY_PROBE.getAndSet(null);
        if (request != null) request.close();
        var next = PENDING_NATIVE_NEARBY_CONTINUATION.getAndSet(null);
        if (next != null) next.close();
    }

    boolean active() {
        return nativeNearbyProbe != null || PENDING_NATIVE_NEARBY_PROBE.get() != null
                || PENDING_NATIVE_NEARBY_CONTINUATION.get() != null;
    }

    boolean receive(HciCodec.L2capPdu l2cap) throws Exception {
        if (!encrypted() || l2cap.connectionHandle != encryptedHandle) return false;
        if(nativeNearbyProbe!=null && nativeNearbyProbeRequest!=null
                && nativeNearbyProbeRequest.epoch.equals(session.idsSession.clockFaceObservationEpoch)) {
            boolean mtuKnown=session.normalLink.normalAttServer.mtuExchanged(session.connectionHandle);
            if(mtuKnown)nativeNearbyProbe.limitMtu(session.normalLink.normalAttServer.mtu(session.connectionHandle));
            var result=nativeNearbyProbe.accept(l2cap.destinationCid,l2cap.payload,BridgeClock.elapsedRealtime());
            if(result!=null) {
                if(nativeNearbyProbe.mtuExchanged()) {
                    session.normalLink.normalAttServer.clientMtu(session.connectionHandle,nativeNearbyProbe.mtu());
                }
                sendNativeNearbyDiscoveryRequest(result.request());return true;
            }
        }
        return false;
    }

    private void sendNativeNearbyDiscoveryRequest(byte[] request) throws Exception {
        if(request!=null)try { session.sendL2cap(BluetoothLinkMaintenance.ATT_CID,request,TX_LABEL); }
        finally { wipe(request); }
    }

    void pump() throws Exception {
        if(nativeNearbyProbeRequest!=null && !nativeNearbyProbeRequest.epoch.equals(session.idsSession.clockFaceObservationEpoch))closeNativeNearbyProbe();
        var pending=PENDING_NATIVE_NEARBY_PROBE.getAndSet(null);
        if(pending!=null) {
            long now=BridgeClock.elapsedRealtime();
            if(nativeNearbyProbe==null && encrypted() && !session.normalLink.fixedChannelRouter.isAttClientActive()
                    && session.idsSession.activeIdsBridge!=null && session.idsSession.operationalSnapshotPublished && pending.epoch.equals(session.idsSession.clockFaceObservationEpoch)
                    && pending.deadline>now && pending.deadline-now<=15_000) {
                byte[] payload=pending.data();
                try {
                    nativeNearbyProbe=new NativeNearbyGattExchange(true,payload,pending.deadline,pending.conversation,
                            session.normalLink.normalAttServer.mtu(session.connectionHandle),!session.normalLink.normalAttServer.mtuExchanged(session.connectionHandle));
                    nativeNearbyProbeRequest=pending;
                    nativeNearbyNextSequence=1;
                    nativeNearbyRssiCount=0;
                    sendNativeNearbyDiscoveryRequest(nativeNearbyProbe.start());
                }finally { wipe(payload); }
            }else {
                System.out.println(NativeNearbyGattProbeWire.event(pending,"NATIVE_NEARBY_UNAVAILABLE",new byte[0]));pending.close();
            }
        }
        var next=PENDING_NATIVE_NEARBY_CONTINUATION.getAndSet(null);
        if(next!=null)try {
            if(nativeNearbyProbeRequest!=null && nativeNearbyProbeRequest.conversation
                    && nativeNearbyProbeRequest.id.equals(next.id) && nativeNearbyProbeRequest.epoch.equals(next.epoch)
                    && nativeNearbyNextSequence==next.sequence) {
                byte[] payload=next.data();
                try {
                    if(payload.length==0)sendNativeNearbyDiscoveryRequest(nativeNearbyProbe.finishConversation(BridgeClock.elapsedRealtime()));
                    else sendNativeNearbyDiscoveryRequest(nativeNearbyProbe.sendNext(payload,BridgeClock.elapsedRealtime()));
                    nativeNearbyNextSequence++;
                }catch(IllegalStateException rejected) {
                    sendNativeNearbyDiscoveryRequest(nativeNearbyProbe.finishConversation(BridgeClock.elapsedRealtime()));
                }finally { wipe(payload); }
            }
        }finally { next.close(); }
        if(nativeNearbyProbe==null)return;
        long sampleAt=BridgeClock.elapsedRealtime();
        if(nativeNearbyRssiRequest!=null && sampleAt-nativeNearbyRssiAt>=2_000L) {
            nativeNearbyRssiRequest=null;
        }
        // Keep samples fresh through the bounded (at most 15s) GATT exchange. Stopping
        // after four seconds leaves a slow discovery with only expired proximity evidence.
        // Serialize READ_RSSI behind any pending LE connection parameter update command.
        if(nativeNearbyProbeRequest.proximity && nativeNearbyRssiRequest==null
                && session.hciCommandInFlightDepth==0
                && !session.leLinkScheduler.hasPendingUpdate(sampleAt)
                && nativeNearbyRssiCount<60 && sampleAt-nativeNearbyRssiAt>=250
                && session.connectionHandle>=0 && sampleAt<nativeNearbyProbeRequest.deadline) {
            nativeNearbyRssiRequest=nativeNearbyProbeRequest;nativeNearbyRssiAt=sampleAt;
            nativeNearbyRssiHandle=session.connectionHandle;nativeNearbyRssiCount++;
            byte[] command=HciCodec.buildCommand(BluetoothUnlockProximity.READ_RSSI,
                    new byte[]{(byte)session.connectionHandle,(byte)(session.connectionHandle>>>8)});
            try { session.hci.sendHciCommand(command); }
            catch(Exception failed) { nativeNearbyRssiRequest=null; }
            finally { wipe(command); }
        }
        sendNativeNearbyDiscoveryRequest(nativeNearbyProbe.poll(BridgeClock.elapsedRealtime()));
        byte[] message;
        while((message=nativeNearbyProbe.takeReply())!=null) {
            try { System.out.println(NativeNearbyGattProbeWire.event(nativeNearbyProbeRequest,"NATIVE_NEARBY_MESSAGE_RECEIVED",message)); }
            finally { wipe(message); }
        }
        String status=nativeNearbyProbe.status();

        if(status.startsWith("NATIVE_") && !"NATIVE_NEARBY_GATT_FOUND".equals(status)) {
            byte[] reply="NATIVE_NEARBY_RESPONSE_RECEIVED".equals(status)?nativeNearbyProbe.reply():new byte[0];
            try { System.out.println(NativeNearbyGattProbeWire.event(nativeNearbyProbeRequest,status,reply)); }
            finally { wipe(reply);closeNativeNearbyProbe(); }
        }
    }

    private void closeNativeNearbyProbe() {
        if(nativeNearbyProbe!=null)nativeNearbyProbe.close();nativeNearbyProbe=null;
        if(nativeNearbyProbeRequest!=null)nativeNearbyProbeRequest.close();nativeNearbyProbeRequest=null;
    }

}
