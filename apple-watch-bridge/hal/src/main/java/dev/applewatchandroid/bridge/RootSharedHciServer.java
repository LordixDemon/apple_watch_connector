package dev.applewatchandroid.bridge;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.HwBinder;
import android.os.HwParcel;
import android.os.IHwBinder;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Persistent physical HAL owner for the rooted shared-HCI backend. It opens the
 * vendor {@code android.hardware.bluetooth@1.1::IBluetoothHci/default}, then
 * registers {@link HidlBluetoothService} under the same name so Android's stack
 * binds a logical port of {@link SharedHciBroker}; the Watch helper attaches
 * over a root-only abstract socket. Watch clients may come and go without
 * closing Android's controller. On exit the vendor registration is restored.
 */
public final class RootSharedHciServer {
    private final CountDownLatch stopped=new CountDownLatch(1);
    private final CountDownLatch cleaned=new CountDownLatch(1);
    private final AtomicBoolean closing=new AtomicBoolean();
    private final AtomicReference<Session> watch=new AtomicReference<>();
    private final Set<Session> sessions=ConcurrentHashMap.newKeySet();
    private final Semaphore connections=new Semaphore(4);
    private final ScheduledExecutorService actor=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,"shared-hci-broker"));
    private LocalServerSocket socket;
    private SharedHciBroker broker;
    private HidlBluetoothService androidService;
    private byte[] fingerprint;
    private String stage="STARTUP";
    private final String vendorService;

    private RootSharedHciServer(String vendorService) { this.vendorService=vendorService; }
    public static void main(String[] args) {
        String service=args.length==2 && "--vendor-service".equals(args[0])?args[1]:args.length==0?HciBackendProbe.vendorHalInitService():null;
        if(android.os.Process.myUid()!=0 || (args.length!=0 && args.length!=2) || (service!=null && !VendorHalServiceResolver.isValidServiceName(service)))
            throw new IllegalArgumentException("Root shared-HCI invocation required");
        var facts=HciBackendProbe.facts();
        String refusal=HciBackendProbe.sharedRefusal(facts,service);
        if(refusal!=null) { System.out.println("SHARED_HCI_UNAVAILABLE: "+refusal+"; "+facts.describe());System.out.flush();System.exit(4); }
        System.out.println("SHARED_HCI_BACKEND: HIDL 1.1 proxy; "+facts.describe()+" vendorService="+(service==null?"unresolved":service)+".");
        byte[] bond=new byte[BluetoothBondSecretRecord.SERIALIZED_LENGTH];
        int result=0;
        var server=new RootSharedHciServer(service);
        try { new DataInputStream(System.in).readFully(bond);server.run(bond); }
        catch(Throwable failed) { result=1;System.out.println("SHARED_HCI_SERVER_FAILED="+failed.getClass().getSimpleName()+" stage="+server.stage+" reason="+failed.getMessage());System.out.flush(); }
        finally { Arrays.fill(bond,(byte)0); }
        System.exit(result);
    }
    private void run(byte[] bond) throws Exception {
        SharedHciPeerIdentity identity=new SharedHciPeerIdentity(bond);fingerprint=identity.fingerprint();Arrays.fill(bond,(byte)0);
        HidlBluetoothController physical=null;IHwBinder original=null,manager=null;boolean initialized=false,registered=false,radioChanged=false;
        Thread shutdown=new Thread(()-> {
            stopped.countDown();
            try { cleaned.await(45,TimeUnit.SECONDS); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        },"shared-hci-shutdown");
        try(var ownership=new RandomAccessFile("/data/local/tmp/apple-watch-bridge-hal.lock","rw")) {
            var lock=ownership.getChannel().tryLock();
            if(lock==null)throw new IOException("Another process owns the physical Bluetooth controller");
            try(lock) {
                Runtime.getRuntime().addShutdownHook(shutdown);
                stage="SOCKET_BIND";
                socket=new LocalServerSocket(SharedHciWire.SOCKET);
                stage="ANDROID_STOP";
                radioChanged=true;bluetooth(false);
                stage="HAL_LOOKUP";
                original=findVendor(vendorService);
                manager=HwBinder.getService("android.hidl.manager@1.0::IServiceManager","default");
                physical=HidlBluetoothController.openSharedOrNull();if(physical==null)throw new IOException("Bluetooth HIDL 1.1 required");
                stage="HAL_INITIALIZE";
                Bootstrap boot=null;
                for(int attempt=0;attempt<5;attempt++) {
                    boot=new Bootstrap();physical.initialize(boot);
                    if(!boot.initialized.await(8,TimeUnit.SECONDS))throw new IOException("Physical Bluetooth controller initialization timed out");
                    if(boot.status==BluetoothController.SUCCESS)break;
                    if(boot.status!=BluetoothController.ALREADY_INITIALIZED || attempt==4)
                        throw new IOException("Physical Bluetooth controller initialization status="+boot.status);
                    Thread.sleep(400);
                }
                initialized=true;
                stage="HAL_BOOTSTRAP";
                boot.command(physical,HciCodec.buildCommand(0x0c03,new byte[0]));
                var classic=boot.command(physical,HciCodec.buildCommand(0x1005,new byte[0]));
                var le=boot.command(physical,HciCodec.buildCommand(0x2002,new byte[0]));
                boot.command(physical,identity.resolvingListCommand());
                boot.command(physical,HciCodec.buildCommand(0x202d,new byte[]{1}));
                stage="PROXY_REGISTER";
                broker=new SharedHciBroker(physical,actor,HciCodec.parseAclDataPacketCount(classic),HciCodec.parseLeAclDataPacketCount(le),identity);
                broker.failureListener(stopped::countDown);
                // No periodic wakeups: a deadline is armed only while a Watch connection attempt is pending.
                SharedHciBroker armed=broker;
                broker.initiationTimer(delayMs-> {
                    try { actor.schedule(()->armed.tick(BridgeClock.elapsedRealtime()),delayMs,TimeUnit.MILLISECONDS); }
                    catch(java.util.concurrent.RejectedExecutionException shuttingDown) { }
                });
                boot.delegate.set(broker);
                androidService=new HidlBluetoothService(broker.port(SharedHciAclBudget.Client.ANDROID));androidService.registerService("default");registered=true;
                stage="ANDROID_START";
                bluetooth(true);
                Thread acceptor=new Thread(this::accept,"shared-hci-accept");acceptor.setDaemon(true);acceptor.start();
                System.out.println("SHARED_HCI_SERVER_READY: Android enabled; packet contents logged=false.");System.out.flush();
                stage="RUNNING";
                stopped.await();
                // Exclusive mode may have asked us to stop after the owner turned Android Bluetooth off.
                boolean androidWasOn=bluetoothOn();
                closing.set(true);socket.close();for(Session session:sessions)session.close();
                restoreVendorRegistration(manager,original,vendorService);registered=false;
                broker.close();actor.shutdown();actor.awaitTermination(5,TimeUnit.SECONDS);
                initialized=false;if(androidWasOn) { try { bluetooth(true); } catch(Exception ignored) { } }
                radioChanged=false;
                try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch(IllegalStateException alreadyStopping) { }
            } finally {
                closing.set(true);if(socket!=null)try { socket.close(); } catch(IOException ignored) { }
                for(Session session:sessions)session.close();
                if(registered) { restoreVendorRegistration(manager,original,vendorService);registered=false; }
                if(broker!=null && !actor.isShutdown()) {
                    try { broker.close();actor.shutdown();actor.awaitTermination(5,TimeUnit.SECONDS); } catch(Exception ignored) { }
                } else if(broker==null) { actor.shutdown();identity.close(); }
                if(initialized && physical!=null) { try { physical.close(); } catch(Exception ignored) { } }
                if(radioChanged) { try { bluetooth(true); } catch(Exception ignored) { } }
                Arrays.fill(fingerprint,(byte)0);
            }
        } finally { cleaned.countDown(); }
    }
    private void accept() {
        try {
            while(!closing.get()) {
                LocalSocket peer=socket.accept();
                if(peer.getPeerCredentials().getUid()!=0 || !connections.tryAcquire()) { peer.close();continue; }
                var session=new Session(peer);sessions.add(session);
                Thread reader=new Thread(()-> {
                    try { session.run(); } catch(IOException | RuntimeException ignored) { }
                    finally { session.close();sessions.remove(session);connections.release(); }
                },"shared-hci-client");reader.setDaemon(true);reader.start();
            }
        } catch(IOException | RuntimeException failure) { if(!closing.get())stopped.countDown(); }
    }
    private final class Session implements BluetoothController.Callbacks {
        private final LocalSocket peer;
        private final AtomicBoolean ended=new AtomicBoolean();
        private final ArrayBlockingQueue<SharedHciWire.Frame> output=new ArrayBlockingQueue<>(128);
        private BluetoothController port;
        private Thread writer;
        Session(LocalSocket peer) { this.peer=peer; }
        void run() throws IOException {
            peer.setSoTimeout(5000);var input=new DataInputStream(peer.getInputStream());var out=new DataOutputStream(peer.getOutputStream());
            var hello=SharedHciWire.read(input);
            if(hello==null || hello.type()!=SharedHciWire.HELLO || hello.bytes().length!=40)throw new IOException("Missing shared-HCI hello");
            ByteBuffer metadata=ByteBuffer.wrap(hello.bytes());int version=metadata.getInt(),role=metadata.getInt();byte[] claimed=new byte[32];metadata.get(claimed);
            // ADMIN is root-only by SO_PEERCRED and can stop an obsolete daemon without retaining old pairing keys.
            boolean valid=version==SharedHciWire.VERSION && (role==SharedHciWire.ADMIN || MessageDigest.isEqual(fingerprint,claimed));Arrays.fill(claimed,(byte)0);Arrays.fill(hello.bytes(),(byte)0);
            if(!valid) { SharedHciWire.write(out,SharedHciWire.READY,ready(2));return; }
            if(role==SharedHciWire.CONTROL || role==SharedHciWire.ADMIN) {
                SharedHciWire.write(out,SharedHciWire.READY,ready(0));var command=SharedHciWire.read(input);
                if(command!=null && command.type()==SharedHciWire.SHUTDOWN && command.bytes().length==0)stopped.countDown();
                return;
            }
            if(role!=SharedHciWire.WATCH || !watch.compareAndSet(null,this)) { SharedHciWire.write(out,SharedHciWire.READY,ready(1));return; }
            port=broker.port(SharedHciAclBudget.Client.WATCH);
            writer=new Thread(()-> {
                try {
                    while(!ended.get()) {
                        var packet=output.take();
                        try { SharedHciWire.write(out,packet.type(),packet.bytes()); }
                        finally { Arrays.fill(packet.bytes(),(byte)0); }
                    }
                } catch(IOException | InterruptedException | RuntimeException failed) { close(); }
            },"shared-hci-watch-writer");writer.setDaemon(true);writer.start();
            port.initialize(this);peer.setSoTimeout(0);
            SharedHciWire.Frame packet;
            while(!ended.get() && (packet=SharedHciWire.read(input))!=null) {
                try {
                    if(packet.type()==SharedHciWire.COMMAND)port.sendHciCommand(packet.bytes());
                    else if(packet.type()==SharedHciWire.ACL)port.sendAclData(packet.bytes());
                    else if(packet.type()==SharedHciWire.CLOSE && packet.bytes().length==0)return;
                    else throw new IOException("Unsupported Watch HCI packet");
                } finally { Arrays.fill(packet.bytes(),(byte)0); }
            }
        }
        private void send(int type,byte[] bytes) {
            if(ended.get())return;byte[] copy=bytes.clone();
            if(!output.offer(new SharedHciWire.Frame(type,copy))) { Arrays.fill(copy,(byte)0);close(); }
        }
        @Override public void initializationComplete(int status) { send(SharedHciWire.READY,ready(status)); }
        @Override public void hciEventReceived(byte[] bytes) { send(SharedHciWire.EVENT,bytes); }
        @Override public void aclDataReceived(byte[] bytes) { send(SharedHciWire.ACL,bytes); }
        @Override public void scoDataReceived(byte[] bytes) { }
        @Override public void isoDataReceived(byte[] bytes) { }
        @Override public void transportFailed(IOException failed) { close(); }
        void close() {
            if(!ended.compareAndSet(false,true))return;
            try { peer.shutdownInput(); } catch(IOException | RuntimeException ignored) { }
            try { peer.shutdownOutput(); } catch(IOException | RuntimeException ignored) { }
            try { peer.close(); } catch(IOException ignored) { }
            if(writer!=null)writer.interrupt();if(port!=null)try { port.close(); } catch(IOException ignored) { }
            watch.compareAndSet(this,null);
            SharedHciWire.Frame frame;while((frame=output.poll())!=null)Arrays.fill(frame.bytes(),(byte)0);
        }
    }
    private static byte[] ready(int status) { return ByteBuffer.allocate(12).putInt(SharedHciWire.VERSION).putInt(status).putInt(SharedHciWire.IMPLEMENTATION).array(); }
    private static IHwBinder findVendor(String vendorService) throws Exception {
        try { return HwBinder.getService(HidlBluetoothService.HCI_11,"default"); }
        catch(java.util.NoSuchElementException missing) {
            // An externally killed proxy cannot restore its registration. Restart only the
            // init service resolved for this device's vendor HCI HAL; never guess a name.
            if(vendorService==null)throw new IOException("Vendor Bluetooth HAL is not registered and its init service is unresolved");
            command("/system/bin/setprop","ctl.restart",vendorService);
            for(int attempt=0;attempt<30;attempt++) {
                Thread.sleep(100);
                try { return HwBinder.getService(HidlBluetoothService.HCI_11,"default"); }
                catch(java.util.NoSuchElementException starting) { }
            }
            throw new IOException("Vendor Bluetooth HAL did not register after recovery");
        }
    }
    private static boolean bluetoothOn() {
        try {
            Process process=new ProcessBuilder("/system/bin/settings","get","global","bluetooth_on").redirectErrorStream(true).start();
            String value;
            try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(),java.nio.charset.StandardCharsets.UTF_8))) { value=reader.readLine(); }
            if(!process.waitFor(5,TimeUnit.SECONDS)) { process.destroyForcibly();return true; }
            return !"0".equals(value==null?"":value.trim());
        } catch(Exception unknown) { return true; }
    }
    static void bluetooth(boolean enable) throws Exception {
        command("/system/bin/cmd","bluetooth_manager",enable?"enable":"disable");
        command("/system/bin/cmd","bluetooth_manager",enable?"wait-for-state:STATE_ON":"wait-for-state:STATE_OFF");
    }
    private static void command(String... args) throws Exception {
        Process process=new ProcessBuilder(args).redirectErrorStream(true).start();
        if(!process.waitFor(15,TimeUnit.SECONDS)) { process.destroyForcibly();throw new IOException("Bluetooth state command timeout"); }
        if(process.exitValue()!=0)throw new IOException("Bluetooth state command failed");
    }
    private static void restoreVendorRegistration(IHwBinder manager,IHwBinder original,String vendorService) {
        try { bluetooth(false); } catch(Exception ignored) { }
        boolean restored=false;
        if(manager!=null && original!=null) {
            try { restore(manager,original);restored=true; } catch(Exception ignored) { }
        }
        if(!restored && vendorService!=null) {
            try { command("/system/bin/setprop","ctl.restart",vendorService);Thread.sleep(1000); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            catch(Exception ignored) { }
        }
    }
    private static void restore(IHwBinder manager,IHwBinder original) throws Exception {
        HwParcel request=new HwParcel(),reply=new HwParcel();
        try {
            request.writeInterfaceToken("android.hidl.manager@1.0::IServiceManager");request.writeString("default");request.writeStrongBinder(original);
            manager.transact(2,request,reply,0);reply.verifySuccess();if(!reply.readBool())throw new IOException("Vendor HAL restoration refused");
        } finally { request.release();reply.release(); }
    }
    private static final class Bootstrap implements BluetoothController.Callbacks {
        final AtomicReference<BluetoothController.Callbacks> delegate=new AtomicReference<>();
        final CountDownLatch initialized=new CountDownLatch(1);
        final ArrayBlockingQueue<byte[]> events=new ArrayBlockingQueue<>(128);
        volatile int status=-1;
        @Override public void initializationComplete(int status) { this.status=status;initialized.countDown(); }
        @Override public void hciEventReceived(byte[] bytes) { var target=delegate.get();if(target!=null)target.hciEventReceived(bytes);else events.offer(bytes.clone()); }
        @Override public void aclDataReceived(byte[] bytes) { var target=delegate.get();if(target!=null)target.aclDataReceived(bytes); }
        @Override public void scoDataReceived(byte[] bytes) { var target=delegate.get();if(target!=null)target.scoDataReceived(bytes); }
        @Override public void isoDataReceived(byte[] bytes) { var target=delegate.get();if(target!=null)target.isoDataReceived(bytes); }
        HciCodec.CommandComplete command(BluetoothController physical,byte[] bytes) throws Exception {
            int opcode=(bytes[0]&255)|((bytes[1]&255)<<8);
            try { physical.sendHciCommand(bytes); } finally { Arrays.fill(bytes,(byte)0); }
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(System.nanoTime()<deadline) {
                byte[] event=events.poll(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
                if(event==null)break;
                try {
                    var result=HciCodec.parseCommandComplete(event);
                    if(result!=null && result.opcode==opcode) { if(result.status!=0)throw new IOException("Shared HCI bootstrap opcode="+opcode+" status="+result.status);return result; }
                } finally { Arrays.fill(event,(byte)0); }
            }
            throw new IOException("Shared HCI bootstrap response timeout");
        }
    }
}
