package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client;

/** Packet broker for an initialized HAL. All state changes run on one supplied serial executor. */
final class SharedHciBroker implements BluetoothController.Callbacks,AutoCloseable {
    private record Request(long epoch,Consumer<byte[]> internal) { }
    private record Peer(int type,long address) { }
    private record Held(byte[] bytes,Request request) { }
    private enum InitiatorPhase { NORMAL, PAUSING_ANDROID, WATCH, YIELDING_WATCH }
    private final BluetoothController physical;
    private final Executor executor;
    private final SharedHciAclBudget budget;
    private final SharedHciEventRouter events;
    private final SharedHciCommandQueue commands=new SharedHciCommandQueue();
    private final SharedHciRadioState radio=new SharedHciRadioState();
    private final BluetoothController.Callbacks[] clients=new BluetoothController.Callbacks[2];
    private final boolean[] initialized=new boolean[2];
    private final Object[] owners=new Object[2];
    private final long[] epochs=new long[2];
    private final Map<SharedHciCommandQueue.Command,Request> requests=new HashMap<>();
    private final Map<Peer,byte[]> androidResolvingList=new HashMap<>();
    private final Map<Integer,Integer> physicalHostFeatures=new HashMap<>();
    private final SharedHciPeerIdentity watchIdentity;
    private boolean addressResolutionEnabled;
    private InitiatorPhase initiatorPhase=InitiatorPhase.NORMAL;
    private byte[] androidCreate,suspendedAndroidCreate;
    private Held heldAndroidCommand,heldAndroidCancel;
    private int watchPreemptionError;
    private long watchStartedMs;
    private long pausedWatchEpoch;
    private boolean watchCancelSent;
    private SharedHciCommandQueue.Command initiatingCommand;
    private volatile boolean closed;
    private Runnable failureListener=()->{};
    static final long WATCH_INITIATION_MS=3000;
    /** One-shot deadline scheduler, armed only while a Watch connection attempt holds the initiator. */
    private volatile java.util.function.LongConsumer initiationTimer=delayMs->{};

    SharedHciBroker(BluetoothController physical,Executor executor,int classicPackets,int lePackets) {
        this(physical,executor,classicPackets,lePackets,null);
    }
    /** The supplied Watch entry must already be installed in the controller by bootstrap. */
    SharedHciBroker(BluetoothController physical,Executor executor,int classicPackets,int lePackets,SharedHciPeerIdentity watchIdentity) {
        this.physical=physical;this.executor=executor;
        budget=new SharedHciAclBudget(classicPackets,lePackets);events=new SharedHciEventRouter(budget);
        this.watchIdentity=watchIdentity;addressResolutionEnabled=watchIdentity!=null;
    }
    BluetoothController port(Client client) {
        Object owner=new Object();
        return new BluetoothController() {
            @Override public void initialize(Callbacks callbacks) throws IOException {
                requireOpen();post(()-> {
                    if(clients[client.ordinal()]!=null) { callbacks.initializationComplete(ALREADY_INITIALIZED);return; }
                    clients[client.ordinal()]=callbacks;owners[client.ordinal()]=owner;epochs[client.ordinal()]++;
                    System.out.println("SHARED LOGICAL HCI INITIALIZE: client="+client+" drainingLinks="+events.handles(client).size()+" initiating="+(events.initiatingClient()==client)+".");
                    completeInitializations();
                });
            }
            @Override public void sendHciCommand(byte[] bytes) throws IOException { submit(client,owner,bytes,0); }
            @Override public void sendAclData(byte[] bytes) throws IOException { submit(client,owner,bytes,1); }
            @Override public void sendScoData(byte[] bytes) throws IOException { submit(client,owner,bytes,2); }
            @Override public void sendIsoData(byte[] bytes) throws IOException { submit(client,owner,bytes,3); }
            @Override public void close() { post(()-> { if(owners[client.ordinal()]==owner)detach(client,new IOException("Logical HCI client closed")); }); }
            @Override public boolean sharesController() { return true; }
        };
    }
    void failureListener(Runnable listener) { failureListener=listener; }
    private void completeInitializations() {
        for(Client client:Client.values()) {
            int index=client.ordinal();
            // A fast off/on must not expose old handles or reject the new stack's first Reset.
            if(clients[index]!=null && !initialized[index] && events.handles(client).isEmpty()
                    && events.initiatingClient()!=client) {
                initialized[index]=true;
                System.out.println("SHARED LOGICAL HCI READY: client="+client+".");
                clients[index].initializationComplete(BluetoothController.SUCCESS);
            }
        }
    }
    private void submit(Client client,Object owner,byte[] bytes,int kind) throws IOException {
        requireOpen();if(bytes==null)throw new IOException("Missing HCI packet");byte[] copy=bytes.clone();
        post(()-> {
            try {
                if(clients[client.ordinal()]==null || !initialized[client.ordinal()] || owners[client.ordinal()]!=owner)return;
                if(kind==0) {
                    var command=commands.offer(client,copy);requests.put(command,new Request(epochs[client.ordinal()],null));pump();
                } else if(kind==1) {
                    if(budget.isRecentlyDisconnected(client,copy))return; // Drop in-flight ACL after Disconnection_Complete.
                    if(!budget.claim(client,copy))throw new IllegalStateException("Logical HCI ACL quota exceeded");
                    physical.sendAclData(copy);
                } else {
                    if(client!=Client.ANDROID)throw new IllegalArgumentException("Watch audio packets unsupported");
                    if(kind==2)physical.sendScoData(copy);else physical.sendIsoData(copy);
                }
            } catch(IllegalArgumentException | IllegalStateException invalid) { detach(client,new IOException("Invalid logical HCI packet",invalid)); }
            catch(IOException failure) { fail(failure); }
            finally { Arrays.fill(copy,(byte)0); }
        });
    }
    private void pump() throws IOException {
        completeInitializations();
        if(initiatorPhase==InitiatorPhase.WATCH && events.initiatingClient()!=Client.WATCH) {
            initiatorPhase=InitiatorPhase.NORMAL;resumeAndroid();
        }
        var candidate=commands.peek(this::eligible);
        if(candidate!=null && candidate.client()==Client.WATCH && candidate.opcode()==0x200d && watchPreemptionError==0 &&
                initiatorPhase==InitiatorPhase.NORMAL && events.initiatingClient()==Client.ANDROID && isBackgroundCreate(androidCreate)) {
            suspendedAndroidCreate=androidCreate.clone();initiatorPhase=InitiatorPhase.PAUSING_ANDROID;pausedWatchEpoch=epochs[Client.WATCH.ordinal()];
            internal(HciCodec.buildCommand(0x200e,new byte[0]),response-> {
                if(responseStatus(response)!=0 && initiatorPhase==InitiatorPhase.PAUSING_ANDROID) {
                    initiatorPhase=InitiatorPhase.NORMAL;wipe(suspendedAndroidCreate);suspendedAndroidCreate=null;watchPreemptionError=0x0c;
                }
            });
        }
        SharedHciCommandQueue.Command command;
        while((command=commands.next(this::eligible))!=null) {
            Client client=command.client();int opcode=command.opcode();byte[] bytes=command.bytes();
            if(client==Client.ANDROID && opcode==0x200e && suspendedAndroidCreate!=null &&
                    (initiatorPhase==InitiatorPhase.PAUSING_ANDROID || events.initiatingClient()==Client.WATCH)) {
                heldAndroidCancel=hold(command,complete(opcode,0));wipe(suspendedAndroidCreate);suspendedAndroidCreate=null;
                if(initiatorPhase==InitiatorPhase.PAUSING_ANDROID)watchPreemptionError=0x0c;
                else { initiatorPhase=InitiatorPhase.YIELDING_WATCH;cancelWatch(); }
                continue;
            }
            if(client==Client.ANDROID && events.initiatingClient()==Client.WATCH && suspendedAndroidCreate==null &&
                    (isCreate(opcode) || needsIdleInitiator(opcode))) {
                heldAndroidCommand=hold(command,isStatus(opcode)?status(opcode,0):complete(opcode,0));
                initiatorPhase=InitiatorPhase.YIELDING_WATCH;cancelWatch();continue;
            }
            if(client==Client.ANDROID && opcode==0x0406 && bytes.length>=5) {
                int handle=((bytes[3]&255)|((bytes[4]&255)<<8))&0xfff;
                System.out.println("SHARED ANDROID DISCONNECT: owned="+(events.client(handle)==client)+" acl="+(budget.client(handle)!=null)+".");
            }
            if(client!=null && (opcode==0x0406 || opcode==0x2019) &&
                    (bytes.length<5 || events.client(((bytes[3]&255)|((bytes[4]&255)<<8))&0xfff)!=client)) {
                finish(status(opcode,2));continue;
            }
            if(client==Client.ANDROID && watchIdentity!=null && (opcode==0x2027 || opcode==0x2028) &&
                    bytes.length>=10 && watchIdentity.matchesPeer(bytes[3]&255,Arrays.copyOfRange(bytes,4,10))) {
                finish(complete(opcode,0));continue;
            }
            if(client==Client.ANDROID && watchIdentity!=null && opcode==0x2029) {
                Request held=requests.remove(command);commands.response(complete(opcode,0));
                clearAndroidResolvingList(new ArrayList<>(androidResolvingList.values()),0,status->reply(client,held,complete(opcode,status)));
                continue;
            }
            if(client==Client.ANDROID && watchIdentity!=null && opcode==0x202d && bytes.length==4 && bytes[3]==0) {
                // Keep controller address resolution active for the reserved Watch resolving-list entry.
                Request held=requests.remove(command);commands.response(complete(opcode,0));
                reply(client,held,complete(opcode,0));
                continue;
            }
            if(client!=null && opcode==HciCodec.OPCODE_RESET) {
                // A client cannot reset the physical controller out from under the other client.
                if(!budget.handles(client).isEmpty() || events.initiatingClient()==client) {
                    finish(complete(opcode,0x0c));continue;
                }
                radio.reset(client);
                finish(complete(opcode,0));continue;
            }
            if(client!=null && (opcode==0x0c01 || opcode==0x0c63 || opcode==0x2001)) {
                byte[] combined=radio.eventMask(client,opcode==0x0c01?0:opcode==0x0c63?2:1,Arrays.copyOfRange(bytes,3,bytes.length));
                byte[] merged=HciCodec.buildCommand(opcode,combined);
                try { physical.sendHciCommand(merged); } finally { Arrays.fill(merged,(byte)0); }
                return;
            }
            // Core 5.4 Vol 4 E 7.8.115 forbids LE Set Host Feature while any connection exists.
            // A logical Android Reset did not clear an already successful physical feature write.
            if(opcode==0x2074 && bytes.length==5 && Integer.valueOf(bytes[4]&255).equals(physicalHostFeatures.get(bytes[3]&255))) {
                finish(complete(opcode,0));continue;
            }
            if(client==Client.WATCH && (opcode==HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT
                    || opcode==HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH
                    || opcode==HciCodec.OPCODE_LE_SET_DEFAULT_PHY)) {
                finish(complete(opcode,0));continue;
            }
            if(client==Client.WATCH && globalWatchCommand(opcode)) {
                if(opcode==0x200d)System.out.println("SHARED WATCH CONNECT DISPATCH: identity="+(watchIdentity!=null)+" addressResolution="+addressResolutionEnabled+" initiating="+events.initiatingClient()+".");
                if(opcode==0x2005 && watchIdentity!=null && watchIdentity.matchesLocalAddress(Arrays.copyOfRange(bytes,3,bytes.length))) {
                    finish(complete(opcode,0));continue;
                }
                if(opcode==0x200b && bytes.length==10) {
                    radio.scanParameters(client,Arrays.copyOfRange(bytes,3,bytes.length),false);finish(complete(opcode,0));continue;
                }
                if(opcode==0x200c && bytes.length==5 && bytes[3]==0) { finish(complete(opcode,0));continue; }
                if(opcode==0x200d && watchIdentity!=null && addressResolutionEnabled) {
                    if(watchPreemptionError!=0) {
                        int error=watchPreemptionError;watchPreemptionError=0;
                        if(pausedWatchEpoch==epochs[Client.WATCH.ordinal()]) { finish(status(opcode,error));continue; }
                    }
                    if(events.initiating()) { finish(status(opcode,0x0c));continue; }
                    byte[] rewritten=watchIdentity.createConnection(bytes);
                    events.initiating(client,bytes[8]&255,Arrays.copyOfRange(bytes,9,15));
                    initiatingCommand=command;
                    initiatorPhase=InitiatorPhase.WATCH;watchStartedMs=BridgeClock.elapsedRealtime();watchCancelSent=false;initiationTimer.accept(WATCH_INITIATION_MS);
                    try { physical.sendHciCommand(rewritten); } finally { Arrays.fill(rewritten,(byte)0); }
                    return;
                }
                if(opcode==0x200e && events.initiatingClient()==client) { physical.sendHciCommand(bytes);return; }
                // Discovery is performed by the controller's bonded-peer initiator, not a second global scanner.
                finish(isStatus(opcode)?status(opcode,0x0c):complete(opcode,0x0c));continue;
            }
            if(client==Client.ANDROID && opcode==0x200e && events.initiatingClient()==Client.WATCH) {
                finish(complete(opcode,0x0c));continue;
            }
            if(client!=null && isCreate(opcode)) {
                if(events.initiating()) { finish(status(opcode,0x0c));continue; }
                if(bytes.length<(opcode==0x200d?28:29)) { finish(status(opcode,0x12));continue; }
                int type=opcode==0x200d?bytes[8]&255:bytes[5]&255;
                int address=opcode==0x200d?9:6;
                if(watchIdentity!=null && watchIdentity.matchesPeer(type,Arrays.copyOfRange(bytes,address,address+6))) {
                    finish(status(opcode,0x0c));continue;
                }
                events.initiating(client,type,Arrays.copyOfRange(bytes,address,address+6));
                initiatingCommand=command;
                if(client==Client.ANDROID) { wipe(androidCreate);androidCreate=bytes.clone(); }
                if(client==Client.ANDROID)System.out.println("SHARED ANDROID LE INITIATION: background="+isBackgroundCreate(bytes)+".");
            }
            physical.sendHciCommand(bytes);return;
        }
    }
    private void finish(byte[] event) throws IOException {
        var pending=commands.pending();
        if(pending!=null && pending==initiatingCommand && pending.client()==Client.WATCH && pending.opcode()==0x200d &&
                event.length>=6 && event[0]==0x0f && event[4]==0x43 && event[5]==0x20) {
            event=event.clone();event[4]=0x0d; // Watch's logical controller continues to expose the legacy command.
        }
        int expected=pending==null?0:pending.opcode();
        byte[] resolving=pending!=null && pending.client()==Client.ANDROID && (expected==0x2027 || expected==0x2028) && pending.bytes().length>=10
                ?Arrays.copyOfRange(pending.bytes(),3,10):null;
        boolean resolutionEnabled=pending!=null && expected==0x202d && pending.bytes().length==4 && pending.bytes()[3]!=0;
        int hostFeature=pending!=null && expected==0x2074 && pending.bytes().length==5 ? pending.bytes()[3]&255 : -1;
        int hostFeatureValue=hostFeature>=0 ? pending.bytes()[4]&255 : -1;
        Client client=commands.response(event);
        if(pending==commands.pending())return; // An unsolicited opcode-zero credit update consumed no command.
        Request request=requests.remove(pending);
        boolean startedInitiation=pending==initiatingCommand;
        if(startedInitiation)initiatingCommand=null;
        // response() wipes the key-bearing request, so the opcode is read from the response instead.
        int opcode=event[0]==0x0e?(event[3]&255)|((event[4]&255)<<8):(event[4]&255)|((event[5]&255)<<8);
        if(client==Client.ANDROID && responseStatus(event)!=0)
            System.out.println("SHARED ANDROID COMMAND FAILED: opcode="+String.format(java.util.Locale.ROOT,"0x%04x",opcode)+" status="+responseStatus(event)+"; payloadLogged=false.");
        if(request!=null && request.internal()!=null) { request.internal().accept(event);return; }
        if(startedInitiation && isCreate(opcode) && event[0]==0x0f && event[2]!=0) {
            events.initiationFailed();if(client==Client.ANDROID) { wipe(androidCreate);androidCreate=null; }
        }
        if(client==null || request==null || request.epoch()!=epochs[client.ordinal()])return;
        if(client==Client.WATCH && isCreate(opcode) && event[0]==0x0f)System.out.println("SHARED WATCH CONNECT RESULT: status="+(event[2]&255)+".");
        byte[] delivered=event.clone();delivered[event[0]==0x0e?2:3]=1;
        if(event[0]==0x0e && event.length>=6 && event[5]==0) {
            if(hostFeature>=0 && hostFeature<64 && hostFeatureValue<=1)physicalHostFeatures.put(hostFeature,hostFeatureValue);
            if(client==Client.ANDROID && resolving!=null) {
                Peer peer=peer(resolving);
                boolean reserved=watchIdentity!=null && watchIdentity.matchesPeer(resolving[0]&255,Arrays.copyOfRange(resolving,1,7));
                if(!reserved) {
                    if(opcode==0x2027)androidResolvingList.put(peer,resolving);else androidResolvingList.remove(peer);
                }
            }
            if(opcode==0x202d) { addressResolutionEnabled=resolutionEnabled;System.out.println("SHARED ANDROID ADDRESS RESOLUTION: enabled="+addressResolutionEnabled+"."); }
            if(opcode==0x1005 && event.length>=13)put16(delivered,9,budget.advertisedPackets(client,false));
            if((opcode==0x2002 || opcode==0x2060) && event.length>=9)delivered[8]=(byte)budget.advertisedPackets(client,true);
            if(watchIdentity!=null && opcode==0x202a && event.length>=7)delivered[6]=(byte)Math.max(0,(event[6]&255)-1);
        }
        deliver(client,0,delivered);
    }
    private void clearAndroidResolvingList(List<byte[]> entries,int index,java.util.function.IntConsumer done) {
        if(index==entries.size()) { done.accept(0);return; }
        byte[] entry=entries.get(index);
        internal(HciCodec.buildCommand(0x2028,entry),response-> {
            int status=response.length>=6?response[5]&255:0x1f;
            if(status!=0) { done.accept(status);return; }
            androidResolvingList.remove(peer(entry));clearAndroidResolvingList(entries,index+1,done);
        });
    }
    private void reply(Client client,Request request,byte[] event) {
        if(request!=null && request.epoch()==epochs[client.ordinal()])deliver(client,0,event);
    }
    @Override public void hciEventReceived(byte[] bytes) {
        byte[] copy=bytes.clone();post(()-> {
            try {
                if(copy.length>0 && (copy[0]==0x0e || copy[0]==0x0f))finish(copy);
                else {
                    Client previous=events.initiatingClient();
                    boolean ended=isInitiationEnd(copy);
                    boolean paused=ended && previous==Client.ANDROID && initiatorPhase==InitiatorPhase.PAUSING_ANDROID;
                    boolean scoEnd=copy.length>=6 && copy[0]==5
                            && events.client(((copy[3]&255)|((copy[4]&255)<<8))&0xfff)==Client.ANDROID
                            && budget.client(((copy[3]&255)|((copy[4]&255)<<8))&0xfff)==null;
                    var deliveries=events.event(copy);
                    int connected=connectedHandle(copy);
                    if(connected>=0) {
                        Client owner=events.client(connected);
                        if(owner!=null && !initialized[owner.ordinal()])
                            internal(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(connected)),ignored->{});
                    }
                    if(copy.length>=3 && (copy[0]==0x2c || scoEnd))
                        System.out.println("SHARED ANDROID SCO EVENT: code="+(copy[0]&255)+" status="+(copy[2]&255)+".");
                    if(ended && previous==Client.ANDROID) { wipe(androidCreate);androidCreate=null; }
                    if(paused) {
                        initiatorPhase=InitiatorPhase.NORMAL;
                        if(copy[3]==0) { wipe(suspendedAndroidCreate);suspendedAndroidCreate=null; }
                        if(heldAndroidCancel!=null) {
                            reply(Client.ANDROID,heldAndroidCancel.request(),complete(0x200e,copy[3]==0?0x0c:0));
                            wipe(heldAndroidCancel.bytes());heldAndroidCancel=null;
                        } else if(copy[3]!=0)deliveries=List.of(); // Preserve Android's logical background initiation while the Watch gets a turn.
                        if(!commands.hasQueued(Client.WATCH,0x200d))resumeAndroid();
                    }
                    for(var delivery:deliveries) {
                        boolean advertisement=copy.length>=3 && copy[0]==0x3e && (copy[2]==2 || copy[2]==0x0d);
                        if(delivery.client()==Client.WATCH && advertisement)continue;
                        deliver(delivery.client(),0,delivery.bytes());
                    }
                    if(ended && previous==Client.WATCH && initiatorPhase==InitiatorPhase.YIELDING_WATCH) {
                        initiatorPhase=InitiatorPhase.NORMAL;
                        if(heldAndroidCancel!=null) {
                            reply(Client.ANDROID,heldAndroidCancel.request(),complete(0x200e,0));
                            reply(Client.ANDROID,heldAndroidCancel.request(),leFailure(2));wipe(heldAndroidCancel.bytes());heldAndroidCancel=null;
                        }
                        if(heldAndroidCommand!=null) { requeueAndroid(heldAndroidCommand);heldAndroidCommand=null; }
                        else resumeAndroid();
                    }
                }
                pump();
            } catch(IOException | RuntimeException failure) { fail(new IOException("Shared HCI event processing failed",failure)); }
            finally { Arrays.fill(copy,(byte)0); }
        });
    }
    @Override public void aclDataReceived(byte[] bytes) {
        byte[] copy=bytes.clone();post(()-> {
            try { for(var delivery:events.acl(copy))deliver(delivery.client(),1,delivery.bytes()); }
            catch(RuntimeException failure) { fail(new IOException("Shared HCI ACL processing failed",failure)); }
            finally { Arrays.fill(copy,(byte)0); }
        });
    }
    @Override public void scoDataReceived(byte[] bytes) { byte[] copy=bytes.clone();post(()->deliver(Client.ANDROID,2,copy)); }
    @Override public void isoDataReceived(byte[] bytes) { byte[] copy=bytes.clone();post(()->deliver(Client.ANDROID,3,copy)); }
    @Override public void initializationComplete(int status) { if(status!=0)transportFailed(new IOException("Physical HCI initialization failed")); }
    @Override public void transportFailed(IOException failure) { post(()->fail(failure)); }
    private void deliver(Client client,int kind,byte[] bytes) {
        var callbacks=clients[client.ordinal()];if(callbacks==null || !initialized[client.ordinal()])return;
        switch(kind) {
            case 0 -> callbacks.hciEventReceived(bytes);
            case 1 -> callbacks.aclDataReceived(bytes);
            case 2 -> callbacks.scoDataReceived(bytes);
            case 3 -> callbacks.isoDataReceived(bytes);
            default -> throw new IllegalArgumentException("Unknown HCI packet type");
        }
    }
    private void detach(Client client,IOException failure) {
        var callbacks=clients[client.ordinal()];clients[client.ordinal()]=null;initialized[client.ordinal()]=false;owners[client.ordinal()]=null;epochs[client.ordinal()]++;
        commands.removeQueued(client);
        requests.entrySet().removeIf(entry->entry.getKey().client()==client && entry.getKey()!=commands.pending());
        if(client==Client.ANDROID) {
            wipe(suspendedAndroidCreate);suspendedAndroidCreate=null;
            if(heldAndroidCommand!=null)wipe(heldAndroidCommand.bytes());heldAndroidCommand=null;
            if(heldAndroidCancel!=null)wipe(heldAndroidCancel.bytes());heldAndroidCancel=null;
        }
        if(!closed) {
            if(events.initiatingClient()==client) {
                if(client==Client.WATCH)cancelWatch();
                else if(initiatorPhase!=InitiatorPhase.PAUSING_ANDROID)internal(HciCodec.buildCommand(0x200e,new byte[0]),ignored->{});
            }
            for(int handle:events.handles(client))internal(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(handle)),ignored->{});
            try { pump(); } catch(IOException failed) { fail(failed); }
        }
        if(callbacks!=null)callbacks.transportFailed(failure);
    }
    private void internal(byte[] bytes,Consumer<byte[]> response) {
        try { requests.put(commands.offerInternal(bytes),new Request(0,response)); }
        finally { Arrays.fill(bytes,(byte)0); }
    }
    private boolean eligible(SharedHciCommandQueue.Command command) {
        return !(command.client()==Client.WATCH && command.opcode()==0x200d && initiatorPhase==InitiatorPhase.PAUSING_ANDROID);
    }
    private Held hold(SharedHciCommandQueue.Command command,byte[] response) {
        var held=new Held(command.bytes().clone(),requests.remove(command));commands.response(response);return held;
    }
    private void requeueAndroid(Held held) {
        try {
            if(held.request()!=null && held.request().epoch()==epochs[Client.ANDROID.ordinal()] && clients[Client.ANDROID.ordinal()]!=null)
                requests.put(commands.offer(Client.ANDROID,held.bytes()),held.request());
        } finally { wipe(held.bytes()); }
    }
    private void cancelWatch() {
        if(watchCancelSent || events.initiatingClient()!=Client.WATCH)return;watchCancelSent=true;
        internal(HciCodec.buildCommand(0x200e,new byte[0]),ignored->{});
    }
    /** Replaces a periodic tick: the server schedules {@link #tick} once per pending Watch initiation. */
    void initiationTimer(java.util.function.LongConsumer timer) { initiationTimer=timer==null?delayMs->{}:timer; }
    void tick(long nowMs) {
        post(()-> {
            if(initiatorPhase!=InitiatorPhase.WATCH)return;
            long elapsed=nowMs-watchStartedMs;
            if(elapsed>=WATCH_INITIATION_MS) {
                cancelWatch();try { pump(); } catch(IOException failed) { fail(failed); }
            } else initiationTimer.accept(WATCH_INITIATION_MS-elapsed); // Early wakeup: re-arm for the remainder.
        });
    }
    private void resumeAndroid() {
        if(suspendedAndroidCreate==null)return;
        byte[] resume=suspendedAndroidCreate;suspendedAndroidCreate=null;
        if(clients[Client.ANDROID.ordinal()]==null) { wipe(resume);return; }
        int type=resume[1]==0x20 && resume[0]==0x0d?resume[8]&255:resume[5]&255;
        int address=resume[0]==0x0d?9:6;
        events.initiating(Client.ANDROID,type,Arrays.copyOfRange(resume,address,address+6));
        wipe(androidCreate);androidCreate=resume.clone();
        internal(resume,response-> {
            int result=responseStatus(response);
            if(result!=0) { events.initiationFailed();wipe(androidCreate);androidCreate=null;deliver(Client.ANDROID,0,leFailure(result)); }
        });
    }
    private static boolean isInitiationEnd(byte[] bytes) {
        return bytes.length>=4 && bytes[0]==0x3e && (bytes[2]==1 || bytes[2]==0x0a || bytes[2]==0x29) &&
                (bytes[3]!=0 || bytes.length>=7 && bytes[6]==0);
    }
    private static int connectedHandle(byte[] event) {
        if(event.length>=5 && (event[0]==3 || event[0]==0x2c) && event[2]==0)
            return ((event[3]&255)|((event[4]&255)<<8))&0xfff;
        if(event.length>=6 && event[0]==0x3e && (event[2]==1 || event[2]==0x0a || event[2]==0x29) && event[3]==0)
            return ((event[4]&255)|((event[5]&255)<<8))&0xfff;
        return -1;
    }
    private static boolean needsIdleInitiator(int opcode) { return opcode==0x2005 || opcode==0x2027 || opcode==0x2028 || opcode==0x2029 || opcode==0x202d || opcode==0x204e; }
    private static int responseStatus(byte[] response) { return response[0]==0x0f?response[2]&255:response.length>=6?response[5]&255:0x1f; }
    private static byte[] leFailure(int status) { byte[] event=new byte[33];event[0]=0x3e;event[1]=31;event[2]=0x0a;event[3]=(byte)status;return event; }
    private static void wipe(byte[] bytes) { if(bytes!=null)Arrays.fill(bytes,(byte)0); }
    private void fail(IOException failure) {
        if(closed)return;closed=true;
        detach(Client.ANDROID,failure);detach(Client.WATCH,failure);commands.close();requests.clear();events.initiationFailed();
        if(watchIdentity!=null)watchIdentity.close();androidResolvingList.clear();physicalHostFeatures.clear();
        wipe(androidCreate);wipe(suspendedAndroidCreate);if(heldAndroidCommand!=null)wipe(heldAndroidCommand.bytes());
        if(heldAndroidCancel!=null)wipe(heldAndroidCancel.bytes());
        try { physical.close(); } catch(IOException ignored) { }
        failureListener.run();
    }
    @Override public void close() { post(()->fail(new IOException("Shared HCI broker closed"))); }
    private void requireOpen() throws IOException { if(closed)throw new IOException("Shared HCI broker closed"); }
    private void post(Runnable action) {
        executor.execute(()-> {
            try { if(!closed)action.run(); }
            catch(RuntimeException failed) { fail(new IOException("Shared HCI actor failed",failed)); }
        });
    }
    private static boolean isCreate(int opcode) { return opcode==0x200d || opcode==0x2043; }
    private static boolean isBackgroundCreate(byte[] command) {
        if(command==null || command.length<3)return false;
        int opcode=(command[0]&255)|((command[1]&255)<<8);
        int filterPolicyIndex=opcode==0x200d?7:3;
        return command.length>filterPolicyIndex && command[filterPolicyIndex]==1;
    }
    private static boolean isStatus(int opcode) { return isCreate(opcode) || opcode==0x0406 || opcode==0x2019; }
    private static boolean globalWatchCommand(int opcode) {
        return opcode==0x2005 || opcode==0x2006 || opcode==0x2008 || opcode==0x2009 || opcode==0x200a ||
                opcode==0x200b || opcode==0x200c || opcode==0x200d || opcode==0x200e || opcode==0x2041 || opcode==0x2042;
    }
    private static byte[] complete(int opcode,int status) { return new byte[]{0x0e,4,1,(byte)opcode,(byte)(opcode>>8),(byte)status}; }
    private static byte[] status(int opcode,int status) { return new byte[]{0x0f,4,(byte)status,1,(byte)opcode,(byte)(opcode>>8)}; }
    private static void put16(byte[] bytes,int offset,int value) { bytes[offset]=(byte)value;bytes[offset+1]=(byte)(value>>8); }
    private static Peer peer(byte[] parameters) {
        long address=0;for(int i=0;i<6;i++)address|=(parameters[i+1]&255L)<<(i*8);
        return new Peer(parameters[0]&255,address);
    }
}
