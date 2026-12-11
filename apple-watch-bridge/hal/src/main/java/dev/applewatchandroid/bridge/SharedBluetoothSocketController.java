package dev.applewatchandroid.bridge;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Watch's logical controller; closing this socket leaves Android's HAL client alive. */
final class SharedBluetoothSocketController implements BluetoothController {
    private final byte[] fingerprint;
    private final AtomicBoolean closed=new AtomicBoolean();
    private LocalSocket socket;
    private DataOutputStream output;
    SharedBluetoothSocketController(byte[] fingerprint) { this.fingerprint=fingerprint.clone(); }
    @Override public boolean sharesController() { return true; }
    @Override public void initialize(Callbacks callbacks) throws IOException {
        if(closed.get() || socket!=null)throw new IOException("Shared Watch controller already initialized or closed");
        socket=new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(SharedHciWire.SOCKET,LocalSocketAddress.Namespace.ABSTRACT));
            if(socket.getPeerCredentials().getUid()!=0)throw new IOException("Shared HCI server is not root");
            socket.setSoTimeout(10000);var input=new DataInputStream(socket.getInputStream());output=new DataOutputStream(socket.getOutputStream());
            byte[] hello=ByteBuffer.allocate(40).putInt(SharedHciWire.VERSION).putInt(SharedHciWire.WATCH).put(fingerprint).array();
            try { send(SharedHciWire.HELLO,hello); } finally { Arrays.fill(hello,(byte)0);Arrays.fill(fingerprint,(byte)0); }
            var ready=SharedHciWire.read(input);
            if(ready==null || ready.type()!=SharedHciWire.READY || ready.bytes().length!=12 || ByteBuffer.wrap(ready.bytes()).getInt()!=SharedHciWire.VERSION)
                throw new IOException("Shared HCI handshake refused");
            int status=ByteBuffer.wrap(ready.bytes()).getInt(4);Arrays.fill(ready.bytes(),(byte)0);
            if(status!=0)throw new IOException("Shared Watch controller is busy or belongs to another pair");
            socket.setSoTimeout(0);callbacks.initializationComplete(SUCCESS);
            Thread reader=new Thread(()->read(input,callbacks),"shared-watch-hci-events");reader.setDaemon(true);reader.start();
        } catch(IOException failure) { close();throw failure; }
    }
    private void read(DataInputStream input,Callbacks callbacks) {
        try {
            SharedHciWire.Frame frame;
            while(!closed.get() && (frame=SharedHciWire.read(input))!=null) {
                switch(frame.type()) {
                    case SharedHciWire.EVENT -> callbacks.hciEventReceived(frame.bytes());
                    case SharedHciWire.ACL -> callbacks.aclDataReceived(frame.bytes());
                    case SharedHciWire.ERROR -> throw new IOException("Shared Watch HCI port failed");
                    default -> throw new IOException("Unexpected shared Watch HCI packet");
                }
            }
            if(!closed.get())throw new IOException("Shared Watch HCI socket ended");
        } catch(IOException | RuntimeException failure) { if(!closed.get()) { callbacks.transportFailed(new IOException("Shared Watch socket failed",failure));try { close(); } catch(IOException ignored) { } } }
    }
    @Override public void sendHciCommand(byte[] bytes) throws IOException { send(SharedHciWire.COMMAND,bytes); }
    @Override public void sendAclData(byte[] bytes) throws IOException { send(SharedHciWire.ACL,bytes); }
    private synchronized void send(int type,byte[] bytes) throws IOException {
        if(closed.get() || output==null)throw new IOException("Shared Watch controller closed");SharedHciWire.write(output,type,bytes);
    }
    @Override public void close() throws IOException {
        if(!closed.compareAndSet(false,true))return;Arrays.fill(fingerprint,(byte)0);
        if(socket!=null) {
            try { socket.shutdownInput(); } catch(IOException | RuntimeException ignored) { }
            try { socket.shutdownOutput(); } catch(IOException | RuntimeException ignored) { }
            socket.close();
        }
    }
}
