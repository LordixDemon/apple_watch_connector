package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/** Native GATT must progress even when there is no ordinary IDS/network traffic. */
public final class NativeNearbyIdlePumpTest {
    private static final int HANDLE=0x42;
    private final AtomicBoolean stopped=new AtomicBoolean();
    private final FakeController controller=new FakeController();
    private final UUID id=UUID.randomUUID(),epoch=UUID.randomUUID();
    private final ByteArrayOutputStream output=new ByteArrayOutputStream();
    private PrintStream previous;
    private HalTransportSession session;
    private NativeNearbyGattExchange exchange;
    private NativeNearbyGattProbeWire.Request request;

    @Before public void setup() throws Exception {
        previous=System.out;System.setOut(new PrintStream(output,true,StandardCharsets.UTF_8));
        session=new HalTransportSession(controller,stopped,new LinkedBlockingQueue<>(),new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),new LinkedBlockingQueue<>(),new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),new LinkedBlockingQueue<>(),false,null);
        field("connectionHandle").setInt(session,HANDLE);session.idsSession.clockFaceObservationEpoch = epoch;
        session.watchUnlock.encryptionStarted(HANDLE);
        var credits=(HciAclCreditWindow)field("aclCredits").get(session);credits.configure(16);credits.connected(HANDLE);
        controller.callbacks=(BluetoothController.Callbacks)field("callbacks").get(session);
        long deadline=BridgeClock.elapsedRealtime()+10_000;
        exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},deadline,true);
        exchange.start();receive("0720003000");receive("09152100182200cce349c57ba77a91cd43995bb1ad0baf");
        receive("050123000229");receive("0b0100");receive("13");assertEquals("OPEN",exchange.status());
        request=new NativeNearbyGattProbeWire.Request(id,epoch,deadline,new byte[]{7,1},true);
        field(WatchUnlockGattTransport.class,"nativeNearbyProbe").set(session.watchUnlock,exchange);field(WatchUnlockGattTransport.class,"nativeNearbyProbeRequest").set(session.watchUnlock,request);
        field(WatchUnlockGattTransport.class,"nativeNearbyNextSequence").setInt(session.watchUnlock,1);
        ProtocolHost.PENDING_NATIVE_NEARBY_PROBE.set(null);ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.set(null);
    }
    @After public void cleanup() {
        stopped.set(true);ProtocolHost.PENDING_NATIVE_NEARBY_PROBE.set(null);
        var pending=ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.getAndSet(null);if(pending!=null)pending.close();
        if(exchange!=null)exchange.close();if(request!=null)request.close();System.setOut(previous);
    }
    private static Field field(String name) throws Exception {
        return field(HalTransportSession.class,name);
    }
    private static Field field(Class<?> owner,String name) throws Exception {
        var field=owner.getDeclaredField(name);field.setAccessible(true);return field;
    }
    private void receive(String hex) { exchange.accept(4,HexFormat.of().parseHex(hex),BridgeClock.elapsedRealtime()); }
    private void nextPacket() throws Exception {
        var method=HalTransportSession.class.getDeclaredMethod("nextPacket",long.class);method.setAccessible(true);
        try { method.invoke(session,BridgeClock.elapsedRealtime()+500); }
        catch(InvocationTargetException failure) { if(failure.getCause() instanceof Exception e)throw e;throw failure; }
    }
    @Test public void appContinuationIsSentWhileWaitingForAnUnrelatedControllerPacket() throws Exception {
        ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.set(new NativeNearbyGattProbeWire.Continuation(id,epoch,1,new byte[]{7,2}));
        nextPacket(); // Fake controller completion wakes the real wait after the continuation is sent.
        assertEquals(1,controller.sent.size());
        var packet=new HciCodec.AclReassembler().accept(controller.sent.get(0));
        assertEquals(4,packet.destinationCid);assertEquals(18,packet.payload[0]);
        assertArrayEquals(new byte[]{18,0x22,0,2,0,7,2},packet.payload);
        assertFalse(output.toString(StandardCharsets.UTF_8).contains("acl="));
    }
    @Test public void attOnlyReplyReachesAppWithoutWaitingForNetworkTraffic() throws Exception {
        for(byte[] fragment:HciCodec.buildLeAclL2capFragments(HANDLE,4,new byte[]{0x1b,0x22,0,2,0,7,1},251))
            controller.callbacks.aclDataReceived(fragment);
        assertThrows(TimeoutException.class,this::nextPacket); // There is deliberately no normal/network packet.
        String event=output.toString(StandardCharsets.UTF_8).lines().filter(l->l.startsWith(NativeNearbyGattProbeWire.EVENT))
                .findFirst().orElseThrow(()->new AssertionError("Native reply remained buffered until ordinary IDS traffic"));
        try(var result=NativeNearbyGattProbeWire.result(event,id,epoch)) {
            assertEquals("NATIVE_NEARBY_MESSAGE_RECEIVED",result.status());assertArrayEquals(new byte[]{7,1},result.data());
        }
    }
    @Test public void reconnectDiscardsOldContinuationBeforeAnyWrite() throws Exception {
        ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.set(new NativeNearbyGattProbeWire.Continuation(id,epoch,1,new byte[]{7,2}));
        session.idsSession.clockFaceObservationEpoch = UUID.randomUUID();
        assertThrows(TimeoutException.class,this::nextPacket);
        assertTrue(controller.sent.isEmpty());assertNull(field(WatchUnlockGattTransport.class,"nativeNearbyProbe").get(session.watchUnlock));
    }
    @Test public void losingEncryptionDiscardsProofAndRejectsFurtherWrites() throws Exception {
        session.idsSession.operationalSnapshotPublished = true;
        byte[] off = {8, 4, 0, (byte) HANDLE, 0, 0};
        controller.callbacks.hciEventReceived(off);
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("BRIDGE_TRANSPORT_V1:DOWN"));
        assertThrows(IllegalStateException.class, this::nextPacket);
        assertFalse(session.watchUnlock.encrypted());
        assertFalse(session.watchUnlock.active());
        assertTrue(controller.sent.isEmpty());
    }
    @Test public void outOfOrderContinuationDoesNotWriteWhileIdle() throws Exception {
        ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.set(new NativeNearbyGattProbeWire.Continuation(id,epoch,2,new byte[]{7,2}));
        assertThrows(TimeoutException.class,this::nextPacket);
        assertTrue(controller.sent.isEmpty());assertEquals("OPEN",exchange.status());
    }
    @Test public void bulkIdsOutputYieldsBeforeAllFramesSoNativeReplyCanProgress() throws Exception {
        field("operationalPairingId").set(session,UUID.randomUUID().toString());
        session.idsSession.operationalSnapshotPublished = true;
        var frames=new ArrayList<byte[]>();
        for(int i=0;i<64;i++)frames.add(new byte[]{(byte)i,1});
        for(byte[] fragment:HciCodec.buildLeAclL2capFragments(HANDLE,4,new byte[]{0x1b,0x22,0,2,0,7,1},251))
            controller.callbacks.aclDataReceived(fragment);
        var send=NormalLinkLifecycleManager.class.getDeclaredMethod("sendNormalFrames",int.class,java.util.List.class,String.class);
        send.setAccessible(true);send.invoke(session.normalLink,0x40,frames,"NORMAL synthetic bulk");
        assertTrue("A complete background batch must not monopolize the receive loop",controller.sent.size()<64);
        nextPacket();
        assertTrue(output.toString(StandardCharsets.UTF_8).contains(NativeNearbyGattProbeWire.EVENT));
        assertTrue("Native reply must reach app before the bulk batch finishes",controller.sent.size()<64);
        for(int n=0;n<64 && controller.sent.size()<64;n++)nextPacket();
        assertEquals(64,controller.sent.size());
        var reassembler=new HciCodec.AclReassembler();
        for(int i=0;i<64;i++) {
            var packet=reassembler.accept(controller.sent.get(i));
            assertEquals(0x40,packet.destinationCid);assertArrayEquals(new byte[]{(byte)i,1},packet.payload);
            assertArrayEquals(new byte[2],frames.get(i));
        }
    }
    @Test public void queuedBulkIsWipedOnControllerDisconnectBeforeAnotherSend() throws Exception {
        field("operationalPairingId").set(session,UUID.randomUUID().toString());
        session.idsSession.operationalSnapshotPublished = true;
        var frames=new ArrayList<byte[]>();frames.add(new byte[]{1,2});
        var send=NormalLinkLifecycleManager.class.getDeclaredMethod("sendNormalFrames",int.class,java.util.List.class,String.class);
        send.setAccessible(true);send.invoke(session.normalLink,0x40,frames,"NORMAL synthetic bulk");
        var queue=(java.util.ArrayDeque<?>)field(NormalLinkLifecycleManager.class,"pendingNormalFrames").get(session.normalLink);
        var bytes=queue.peekFirst().getClass().getDeclaredField("bytes");bytes.setAccessible(true);
        byte[] retained=(byte[])bytes.get(queue.peekFirst());
        controller.callbacks.hciEventReceived(new byte[]{5,4,0,(byte)HANDLE,0,0x13});
        nextPacket();
        assertTrue(controller.sent.isEmpty());assertTrue(queue.isEmpty());assertArrayEquals(new byte[2],retained);
    }
    @Test public void setupOutputRemainsSynchronous() throws Exception {
        var frames=new ArrayList<byte[]>();for(int i=0;i<8;i++)frames.add(new byte[]{(byte)i,1});
        var send=NormalLinkLifecycleManager.class.getDeclaredMethod("sendNormalFrames",int.class,java.util.List.class,String.class);
        send.setAccessible(true);send.invoke(session.normalLink,0x40,frames,"NORMAL synthetic setup");
        assertEquals(8,controller.sent.size());
        assertTrue(((java.util.ArrayDeque<?>)field(NormalLinkLifecycleManager.class,"pendingNormalFrames").get(session.normalLink)).isEmpty());
    }
    @Test public void nativeAndBulkFragmentTrainsRemainWholeAndOrdered() throws Exception {
        field("operationalPairingId").set(session,UUID.randomUUID().toString());
        session.idsSession.operationalSnapshotPublished = true;field("maximumAclDataLength").setInt(session,7);
        var frames=new ArrayList<byte[]>();for(int i=0;i<8;i++){byte[] p=new byte[20];p[0]=(byte)i;frames.add(p);}
        var send=NormalLinkLifecycleManager.class.getDeclaredMethod("sendNormalFrames",int.class,java.util.List.class,String.class);
        send.setAccessible(true);send.invoke(session.normalLink,0x40,frames,"NORMAL synthetic bulk");
        ProtocolHost.PENDING_NATIVE_NEARBY_CONTINUATION.set(new NativeNearbyGattProbeWire.Continuation(id,epoch,1,new byte[]{7,2}));
        nextPacket();
        var reassembler=new HciCodec.AclReassembler();int completed=0;
        for(byte[] fragment:controller.sent) {
            var packet=reassembler.accept(fragment);
            if(packet!=null) {
                assertEquals(completed==0?4:0x40,packet.destinationCid);
                if(completed>0)assertEquals(completed-1,packet.payload[0]);
                completed++;
            }
        }
        assertEquals(5,completed);
    }
    private static final class FakeController implements BluetoothController {
        final ArrayList<byte[]> sent=new ArrayList<>();
        Callbacks callbacks;
        public void initialize(Callbacks callbacks) { this.callbacks=callbacks; }
        public void sendHciCommand(byte[] bytes) { }
        public void sendAclData(byte[] bytes) {
            sent.add(bytes.clone());callbacks.hciEventReceived(new byte[]{0x13,5,1,(byte)HANDLE,0,1,0});
        }
        public void close() { }
    }
}
