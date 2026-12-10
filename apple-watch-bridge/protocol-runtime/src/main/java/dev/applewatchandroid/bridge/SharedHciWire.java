package dev.applewatchandroid.bridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Root-only local socket framing. Packet bodies are never formatted or logged. */
final class SharedHciWire {
    static final String SOCKET="dev.applewatchandroid.bridge.shared-hci.v1";
    static final int VERSION=1,IMPLEMENTATION=8,COMMAND=1,ACL=2,SCO=3,EVENT=4,ISO=5,HELLO=16,READY=17,CLOSE=18,ERROR=19,SHUTDOWN=20;
    static final int WATCH=0,CONTROL=1,ADMIN=2;
    static final int MAX_PACKET=65539;
    record Frame(int type,byte[] bytes) { }
    private SharedHciWire() { }
    static Frame read(DataInputStream input) throws IOException {
        int type=input.read();if(type<0)return null;
        int length=input.readInt();
        if(length<0 || length>MAX_PACKET)throw new IOException("Shared HCI frame length refused");
        byte[] bytes=new byte[length];
        try { input.readFully(bytes);return new Frame(type,bytes); }
        catch(IOException failed) { java.util.Arrays.fill(bytes,(byte)0);throw failed; }
    }
    static void write(DataOutputStream output,int type,byte[] bytes) throws IOException {
        if(type<0 || type>255 || bytes==null || bytes.length>MAX_PACKET)throw new IOException("Invalid shared HCI frame");
        output.writeByte(type);output.writeInt(bytes.length);output.write(bytes);output.flush();
    }
}
