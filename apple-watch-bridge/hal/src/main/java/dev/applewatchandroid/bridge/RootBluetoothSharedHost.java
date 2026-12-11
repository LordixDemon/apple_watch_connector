package dev.applewatchandroid.bridge;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * Operational entry point of the rooted shared-HCI backend (Android Bluetooth
 * stays ON). Starts the persistent {@link RootSharedHciServer} once, then runs
 * only the saved Watch protocol on its logical port.
 *
 * <p>When the capability probe rules shared mode out (AIDL HAL, HIDL 1.0 only,
 * owner override) it prints {@code SHARED_HCI_UNAVAILABLE: <reason>} and exits
 * with {@link #EXIT_SHARED_UNAVAILABLE} before reading any pairing material, so
 * the app can fall back to the exclusive backend.</p>
 */
public final class RootBluetoothSharedHost {
    static final int EXIT_SHARED_UNAVAILABLE=4;
    private RootBluetoothSharedHost() { }
    public static void main(String[] args) {
        int result=1;byte[] prefix=new byte[4*1024*1024],bond=null,fingerprint=null;InputStream original=System.in;
        try {
            var invocation=HalHostArguments.parse(args);
            if(android.os.Process.myUid()!=0 || invocation.operationalPairing==null)
                throw new IOException("Root operational pairing required");
            String vendorService=HciBackendProbe.vendorHalInitService();
            var facts=HciBackendProbe.facts();
            String refusal=HciBackendProbe.sharedRefusal(facts,vendorService);
            if(refusal!=null) {
                System.out.println("SHARED_HCI_UNAVAILABLE: "+refusal+"; "+facts.describe());System.out.flush();
                System.exit(EXIT_SHARED_UNAVAILABLE);
            }
            System.out.println("SHARED_HCI_BACKEND: HIDL 1.1 proxy; "+facts.describe()+" vendorService="+(vendorService==null?"unresolved":vendorService)+".");
            int length=0,start=0;
            byte[] marker="RESTORED_PAIRING_SESSION_V2:".getBytes(StandardCharsets.US_ASCII);
            while(bond==null) {
                if(length==prefix.length)throw new IOException("Shared-HCI startup input exceeds bound");
                int next=original.read();if(next<0)throw new IOException("Saved pairing startup input ended");prefix[length++]=(byte)next;
                if(next!='\n')continue;
                boolean restored=length-start>marker.length;
                for(int i=0;restored && i<marker.length;i++)restored=prefix[start+i]==marker[i];
                if(restored) {
                    byte[] encoded=Arrays.copyOfRange(prefix,start+marker.length,length-1),plaintext=null;
                    try {
                        plaintext=Base64.getDecoder().decode(encoded);var record=PairingSessionRecord.parse(plaintext);
                        try { OperationalSessionPolicy.requireMatchingActivatedPair(record,invocation.operationalPairing);bond=record.bluetoothBond();if(bond==null)throw new IOException("Saved Bluetooth bond required"); }
                        finally { record.destroy(); }
                    } finally { Arrays.fill(encoded,(byte)0);if(plaintext!=null)Arrays.fill(plaintext,(byte)0); }
                }
                start=length;
            }
            try(var identity=new SharedHciPeerIdentity(bond)) { fingerprint=identity.fingerprint(); }
            ensureServer(bond,fingerprint,vendorService);
            byte[] savedPrefix=prefix;
            InputStream replay=new ByteArrayInputStream(prefix,0,length) {
                @Override public synchronized int read(byte[] destination,int offset,int count) {
                    int from=pos,n=super.read(destination,offset,count);if(n>0)Arrays.fill(buf,from,from+n,(byte)0);return n;
                }
                @Override public synchronized int read() { int from=pos,value=super.read();if(value>=0)buf[from]=0;return value; }
                @Override public void close() { Arrays.fill(savedPrefix,(byte)0); }
            };
            System.setIn(new SequenceInputStream(replay,original));
            result=RootBluetoothHalHost.runForCoordinator(args,new SharedBluetoothSocketController(fingerprint));
        } catch(Throwable failed) { System.out.println("SHARED WATCH START FAILED: "+failed.getClass().getSimpleName()+"; saved pair retained.");System.out.flush(); }
        finally {
            System.setIn(original);Arrays.fill(prefix,(byte)0);if(bond!=null)Arrays.fill(bond,(byte)0);if(fingerprint!=null)Arrays.fill(fingerprint,(byte)0);
        }
        // Framework audio listeners can outlive a successful HAL session in this standalone process.
        System.exit(result);
    }
    private static void ensureServer(byte[] bond,byte[] fingerprint,String vendorService) throws Exception {
        if(serverReady(fingerprint))return;
        File directory=new File("/data/adb/apple_watch_bridge");
        if(!directory.isDirectory() && !directory.mkdirs())throw new IOException("Cannot create shared-HCI runtime directory");
        File log=new File(directory,"shared-hci-server.log");
        rotate(log,SHARED_LOG_LIMIT);
        if(!log.exists() && !log.createNewFile())throw new IOException("Cannot create shared-HCI journal");
        if(!log.setReadable(false,false) || !log.setWritable(false,false) || !log.setReadable(true,true) || !log.setWritable(true,true))
            throw new IOException("Cannot protect shared-HCI journal");
        // ART does not guarantee Java shutdown hooks on external termination. A detached shell repairs the
        // vendor registration after abnormal death; normal shutdown uses the authenticated local control socket.
        // The vendor init service name is resolved at runtime and passed as a validated positional argument.
        var builder=new ProcessBuilder(supervisorCommand(vendorService))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        Process server=builder.start();
        try(var input=server.getOutputStream()) { input.write(bond);input.flush(); }
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<deadline) {
            if(serverReady(fingerprint))return;
            if(!server.isAlive())throw new IOException("Shared controller bootstrap failed; inspect private shared-HCI journal");
            Thread.sleep(200);
        }
        // The detached, bounded bootstrap may still finish; later reconnects attach to it.
        // Killing its supervisor here could strand a live proxy without its recovery process.
        throw new IOException("Shared controller bootstrap is still starting");
    }
    /** {@code sh -c script awc-shared-hci [service]}; the script never interpolates the name. */
    static java.util.List<String> supervisorCommand(String vendorService) {
        if(vendorService!=null && !VendorHalServiceResolver.isValidServiceName(vendorService))
            throw new IllegalArgumentException("Invalid vendor HAL init service");
        String server="/system/bin/app_process /system/bin "+RootSharedHciServer.class.getName();
        String script="if [ -n \"$1\" ]; then "+server+" --vendor-service \"$1\"; else "+server+"; fi\n"
                +"awc_status=$?\nif [ \"$awc_status\" -ne 0 ] && [ \"$awc_status\" -ne "+EXIT_SHARED_UNAVAILABLE+" ]; then\n"
                +"/system/bin/timeout 15 /system/bin/cmd bluetooth_manager disable\n"
                +"/system/bin/timeout 15 /system/bin/cmd bluetooth_manager wait-for-state:STATE_OFF\n"
                +"if [ -n \"$1\" ]; then /system/bin/setprop ctl.restart \"$1\"; fi\n"
                +"/system/bin/sleep 1\n/system/bin/timeout 15 /system/bin/cmd bluetooth_manager enable\nfi\nexit \"$awc_status\"\n";
        var command=new java.util.ArrayList<>(java.util.List.of("/system/bin/setsid","/system/bin/sh","-c",script,"awc-shared-hci"));
        if(vendorService!=null)command.add(vendorService);
        return command;
    }
    static final long SHARED_LOG_LIMIT=512L*1024;
    /** Keeps one previous generation (".1") so the persistent server journal cannot grow without bound. */
    static void rotate(File log,long limit) {
        if(!log.isFile() || log.length()<=limit)return;
        File previous=new File(log.getParentFile(),log.getName()+".1");
        if(previous.exists() && !previous.delete())return;
        if(!log.renameTo(previous))return;
        previous.setReadable(false,false);previous.setWritable(false,false);previous.setReadable(true,true);previous.setWritable(true,true);
    }
    private static boolean serverReady(byte[] fingerprint) throws IOException {
        try(var socket=new LocalSocket()) {
            try { socket.connect(new LocalSocketAddress(SharedHciWire.SOCKET,LocalSocketAddress.Namespace.ABSTRACT)); }
            catch(IOException absent) { return false; }
            if(socket.getPeerCredentials().getUid()!=0)throw new IOException("Shared-HCI endpoint is not root");
            socket.setSoTimeout(1000);var output=new DataOutputStream(socket.getOutputStream());
            byte[] hello=ByteBuffer.allocate(40).putInt(SharedHciWire.VERSION).putInt(SharedHciWire.CONTROL).put(fingerprint).array();
            try { SharedHciWire.write(output,SharedHciWire.HELLO,hello); } finally { Arrays.fill(hello,(byte)0); }
            SharedHciWire.Frame ready;
            try { ready=SharedHciWire.read(new DataInputStream(socket.getInputStream())); }
            catch(java.net.SocketTimeoutException starting) { return false; }
            if(ready==null)return false;
            if(ready.type()!=SharedHciWire.READY || ready.bytes().length!=12)throw new IOException("Shared-HCI server protocol mismatch");
            ByteBuffer metadata=ByteBuffer.wrap(ready.bytes());
            int version=metadata.getInt(),status=metadata.getInt(),implementation=metadata.getInt();
            if(version!=SharedHciWire.VERSION)throw new IOException("Shared-HCI server version mismatch");
            if(status==2) {
                requestAdminShutdown();
                if(waitForServerExit(10_000L))return false;
                throw new IOException("Shared-HCI server belongs to another saved pair and did not stop");
            }
            if(status!=0)throw new IOException("Shared-HCI server rejected control session status="+status);
            if(implementation!=SharedHciWire.IMPLEMENTATION) {
                SharedHciWire.write(output,SharedHciWire.SHUTDOWN,new byte[0]);
                if(waitForServerExit(10_000L))return false;
                throw new IOException("Shared-HCI backend restart requested for new implementation");
            }
            return true;
        }
    }
    private static void requestAdminShutdown() {
        try(var socket=new LocalSocket()) {
            socket.connect(new LocalSocketAddress(SharedHciWire.SOCKET,LocalSocketAddress.Namespace.ABSTRACT));
            if(socket.getPeerCredentials().getUid()!=0)return;
            socket.setSoTimeout(2000);
            var output=new DataOutputStream(socket.getOutputStream());
            byte[] hello=ByteBuffer.allocate(40).putInt(SharedHciWire.VERSION).putInt(SharedHciWire.ADMIN).array();
            SharedHciWire.write(output,SharedHciWire.HELLO,hello);
            var ready=SharedHciWire.read(new DataInputStream(socket.getInputStream()));
            if(ready!=null && ready.type()==SharedHciWire.READY)SharedHciWire.write(output,SharedHciWire.SHUTDOWN,new byte[0]);
        } catch(IOException ignored) { }
    }
    private static boolean waitForServerExit(long timeoutMs) {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while(System.nanoTime()<deadline) {
            try(var probe=new LocalSocket()) {
                probe.connect(new LocalSocketAddress(SharedHciWire.SOCKET,LocalSocketAddress.Namespace.ABSTRACT));
            } catch(IOException stopped) { return true; }
            try { Thread.sleep(200); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt();return false; }
        }
        return false;
    }
}
