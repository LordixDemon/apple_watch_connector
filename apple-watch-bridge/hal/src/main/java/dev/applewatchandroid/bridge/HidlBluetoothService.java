package dev.applewatchandroid.bridge;

import android.os.HwBinder;
import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.RemoteException;
import java.io.IOException;
import java.util.ArrayList;

/** Android-facing HIDL endpoint. Its controller port closes only Android's logical client. */
final class HidlBluetoothService extends HwBinder {
    static final String HCI_11=HidlBluetoothController.HCI_11_DESCRIPTOR;
    static final String CALLBACKS_11=HidlBluetoothController.CALLBACKS_11_DESCRIPTOR;
    private final BluetoothController android;
    private Client callbacks;
    HidlBluetoothService(BluetoothController android) { this.android=android; }

    @Override public synchronized void onTransact(int code,HwParcel request,HwParcel reply,int flags) throws RemoteException {
        if(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.HCI_11,code,request,reply))return;
        if((flags&1)!=0)return;
        request.enforceInterface(code==6 || code==7?HCI_11:HidlBluetoothController.HCI_DESCRIPTOR);
        try {
            switch(code) {
                case 1,6 -> {
                    Client next=new Client(request.readStrongBinder(),code==6);
                    // A second initialize must not replace an active callback's death recipient.
                    if(callbacks!=null) { next.initializationComplete(BluetoothController.ALREADY_INITIALIZED);break; }
                    callbacks=next;
                    if(!next.remote.linkToDeath(next,0)) { callbacks=null;throw new IOException("Android callback already died"); }
                    android.initialize(next);
                }
                case 2 -> android.sendHciCommand(unbox(request.readInt8Vector()));
                case 3 -> android.sendAclData(unbox(request.readInt8Vector()));
                case 4 -> android.sendScoData(unbox(request.readInt8Vector()));
                case 5 -> detach(callbacks);
                case 7 -> android.sendIsoData(unbox(request.readInt8Vector()));
                default -> throw new RemoteException("Unknown Bluetooth HIDL transaction");
            }
        } catch(IOException failure) {
            detach(callbacks);throw new RemoteException("Shared Android HCI port failed");
        }
        reply.writeStatus(0);reply.send();
    }
    private synchronized void detach(Client client) {
        if(client==null || client!=callbacks)return;
        callbacks=null;client.remote.unlinkToDeath(client);
        try { android.close(); } catch(IOException ignored) { }
    }
    private final class Client implements BluetoothController.Callbacks,IHwBinder.DeathRecipient {
        final IHwBinder remote;
        final boolean version11;
        Client(IHwBinder remote,boolean version11) throws IOException {
            if(remote==null)throw new IOException("Missing Android callback");this.remote=remote;this.version11=version11;
        }
        @Override public void serviceDied(long cookie) { detach(this); }
        @Override public void initializationComplete(int status) { send(1,null,status); }
        @Override public void hciEventReceived(byte[] bytes) { send(2,bytes,0); }
        @Override public void aclDataReceived(byte[] bytes) { send(3,bytes,0); }
        @Override public void scoDataReceived(byte[] bytes) { send(4,bytes,0); }
        @Override public void isoDataReceived(byte[] bytes) { if(version11)send(5,bytes,0); }
        @Override public void transportFailed(IOException failure) { detach(this); }
        private void send(int code,byte[] bytes,int status) {
            HwParcel request=new HwParcel(),reply=new HwParcel();
            try {
                request.writeInterfaceToken(code==5?CALLBACKS_11:HidlBluetoothController.CALLBACKS_DESCRIPTOR);
                if(code==1)request.writeInt32(status);else request.writeInt8Vector(box(bytes));
                remote.transact(code,request,reply,0);reply.verifySuccess();
            } catch(RemoteException | RuntimeException failure) { detach(this); }
            finally { request.release();reply.release(); }
        }
    }
    private static ArrayList<Byte> box(byte[] bytes) { var result=new ArrayList<Byte>(bytes.length);for(byte value:bytes)result.add(value);return result; }
    private static byte[] unbox(ArrayList<Byte> bytes) { byte[] result=new byte[bytes.size()];for(int i=0;i<result.length;i++)result[i]=bytes.get(i);return result; }
}
