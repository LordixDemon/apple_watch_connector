package dev.applewatchandroid.bridge;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Root-only maintenance shutdown; no pairing material is read or supplied on argv. */
public final class RootSharedHciControl {
    private RootSharedHciControl() { }
    public static void main(String[] args) {
        int result=0;
        try {
            if(android.os.Process.myUid()!=0 || args.length!=1 || !args[0].equals("--stop"))throw new IOException("Root stop invocation required");
            stop();
            System.out.println("SHARED_HCI_STOP_REQUESTED");
        } catch(Exception failed) { result=1;System.out.println("SHARED_HCI_STOP_FAILED="+failed.getClass().getSimpleName()); }
        System.out.flush();System.exit(result);
    }
    /** True when a running shared-HCI server accepted a root ADMIN shutdown request. */
    static boolean requestStop() {
        try { stop();return true; }
        catch(IOException | RuntimeException absent) { return false; }
    }
    private static void stop() throws IOException {
        try(var socket=new LocalSocket()) {
            socket.connect(new LocalSocketAddress(SharedHciWire.SOCKET,LocalSocketAddress.Namespace.ABSTRACT));socket.setSoTimeout(3000);
            if(socket.getPeerCredentials().getUid()!=0)throw new IOException("Shared HCI endpoint is not root");
            var output=new DataOutputStream(socket.getOutputStream());
            SharedHciWire.write(output,SharedHciWire.HELLO,ByteBuffer.allocate(40).putInt(SharedHciWire.VERSION).putInt(SharedHciWire.ADMIN).array());
            var ready=SharedHciWire.read(new DataInputStream(socket.getInputStream()));
            if(ready==null || ready.type()!=SharedHciWire.READY || ready.bytes().length!=12 || ByteBuffer.wrap(ready.bytes()).getInt(4)!=0)
                throw new IOException("Shared HCI admin handshake refused");
            SharedHciWire.write(output,SharedHciWire.SHUTDOWN,new byte[0]);
        }
    }
}
