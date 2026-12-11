package dev.applewatchandroid.bridge;

import android.os.HwBlob;
import android.os.HwParcel;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalMatchers.aryEq;

public class HidlBluetoothBaseTest {
    @Test public void nativeIBaseTransactionsReturnTheCallbackDescriptorChain() {
        var request=mock(HwParcel.class);var reply=mock(HwParcel.class);
        assertTrue(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10,256067662,request,reply));
        verify(request).enforceInterface("android.hidl.base@1.0::IBase");
        verify(reply).writeStringVector(new ArrayList<>(List.of("android.hardware.bluetooth@1.0::IBluetoothHciCallbacks","android.hidl.base@1.0::IBase")));
        verify(reply).send();
        assertFalse(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10,0x0f0f0f01,request,reply));
    }
    @Test public void oneWayIBaseCallsNeverWriteToAReplyParcel() {
        for(int code:new int[]{256462420,257120595}) {
            var reply=mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10,code,mock(HwParcel.class),reply));
            verifyNoInteractions(reply);
        }
    }
    @Test public void nativeHashVectorContainsBothPublishedInterfaceHashes() {
        try(var blobs=mockConstruction(HwBlob.class)) {
            var reply=mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10,256398152,mock(HwParcel.class),reply));
            assertEquals(2,blobs.constructed().size());var header=blobs.constructed().get(0);var hashes=blobs.constructed().get(1);
            verify(header).putInt32(8,2);verify(header).putBool(12,false);verify(header).putBlob(0,hashes);
            verify(hashes).putInt8Array(eq(0L),aryEq(java.util.HexFormat.of().parseHex("835f41be2281bfb22f3e33c6fa870bde7bc21e37e5cfbaf9a36fff170632f754")));
            verify(hashes).putInt8Array(eq(32L),aryEq(java.util.HexFormat.of().parseHex("ec7fd79ed02dfa85bc499426adae3ebe23ef0524f3cd6957139324b83b18ca4c")));
            verify(reply).writeBuffer(header);verify(reply).send();
        }
    }
    @Test public void getDebugInfoEncodesA24ByteHidlDebugInfoStructBlob() {
        try(var blobs=mockConstruction(HwBlob.class)) {
            var reply=mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.HCI_11,257049926,mock(HwParcel.class),reply));
            assertEquals(1,blobs.constructed().size());
            var info=blobs.constructed().get(0);
            verify(info).putInt32(0,-1);verify(info).putInt64(8,0L);verify(info).putInt32(16,0);
            verify(reply).writeBuffer(info);verify(reply).send();
        }
    }
}
