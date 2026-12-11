package dev.applewatchandroid.bridge;

import android.os.HwBlob;
import android.os.HwParcel;
import java.util.ArrayList;
import java.util.List;

/** Standard IBase wire metadata for the Bluetooth HIDL endpoints used by the shared transport. */
final class HidlBluetoothBase {
    private static final String BASE="android.hidl.base@1.0::IBase";
    // Published Android hardware/interfaces/current.txt and libhidl/transport/current.txt hashes.
    private static final String BASE_HASH="ec7fd79ed02dfa85bc499426adae3ebe23ef0524f3cd6957139324b83b18ca4c";
    private static final String CALLBACK_10="835f41be2281bfb22f3e33c6fa870bde7bc21e37e5cfbaf9a36fff170632f754";
    private static final String HCI_10="347ce746815607567f5f3b53e4800998ca5ab9355141f0880fc0cf0c1fc5c355";
    enum Endpoint {
        CALLBACKS_10(List.of("android.hardware.bluetooth@1.0::IBluetoothHciCallbacks",BASE),List.of(CALLBACK_10,BASE_HASH)),
        CALLBACKS_11(List.of("android.hardware.bluetooth@1.1::IBluetoothHciCallbacks","android.hardware.bluetooth@1.0::IBluetoothHciCallbacks",BASE),
                List.of("40ab2c6866c18d32baf6e49e3053949e79601f56963a791e93e68b9ee18f718d",CALLBACK_10,BASE_HASH)),
        HCI_11(List.of("android.hardware.bluetooth@1.1::IBluetoothHci","android.hardware.bluetooth@1.0::IBluetoothHci",BASE),
                List.of("362fd1c21641c2224f3b80c30d9797b988fa3f344243d531ba73c553779a5763",HCI_10,BASE_HASH));
        final List<String> chain,hashes;
        Endpoint(List<String> chain,List<String> hashes) { this.chain=chain;this.hashes=hashes; }
    }
    private HidlBluetoothBase() { }
    static boolean dispatch(Endpoint endpoint,int code,HwParcel request,HwParcel reply) {
        switch(code) {
            case 256067662,256131655,256136003,256398152,256462420,256921159,257049926,257120595 -> request.enforceInterface(BASE);
            default -> { return false; }
        }
        // These two IBase methods are oneway and have no reply parcel.
        if(code==256462420 || code==257120595)return true;
        reply.writeStatus(0);
        switch(code) {
            case 256067662 -> reply.writeStringVector(new ArrayList<>(endpoint.chain));
            case 256136003 -> reply.writeString(endpoint.chain.get(0));
            case 256398152 -> {
                HwBlob header=new HwBlob(16),hashes=new HwBlob(endpoint.hashes.size()*32);
                header.putInt32(8,endpoint.hashes.size());header.putBool(12,false);
                for(int i=0;i<endpoint.hashes.size();i++)hashes.putInt8Array(i*32L,hex(endpoint.hashes.get(i)));
                header.putBlob(0,hashes);reply.writeBuffer(header);
            }
            case 257049926 -> {
                HwBlob info=new HwBlob(24);
                info.putInt32(0,-1);info.putInt64(8,0L);info.putInt32(16,0);
                reply.writeBuffer(info);
            }
            default -> { } // debug and ping have no return values.
        }
        reply.send();return true;
    }
    private static byte[] hex(String value) {
        byte[] bytes=new byte[value.length()/2];
        for(int i=0;i<bytes.length;i++)bytes[i]=(byte)Integer.parseInt(value.substring(i*2,i*2+2),16);
        return bytes;
    }
}
