package dev.applewatchandroid.bridge;

import android.os.HwBinder;
import android.os.HwBlob;
import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.RemoteException;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for HIDL Bluetooth binder transactions covering {@link HidlBluetoothBase}
 * {@code IBase} dispatch, {@link HidlBluetoothController} callback delivery ordering, and
 * {@link HidlBluetoothService} HCI 1.0/1.1 service routing and death-recipient lifecycle.
 */
public final class HidlBluetoothBinderTest {

    @Test
    public void nativeIBaseTransactionsReturnTheCallbackDescriptorChain() {
        var request = mock(HwParcel.class);
        var reply = mock(HwParcel.class);
        assertTrue(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10, 256067662, request, reply));
        verify(request).enforceInterface("android.hidl.base@1.0::IBase");
        verify(reply).writeStringVector(new ArrayList<>(List.of(
                "android.hardware.bluetooth@1.0::IBluetoothHciCallbacks",
                "android.hidl.base@1.0::IBase")));
        verify(reply).send();
        assertFalse(HidlBluetoothBase.dispatch(HidlBluetoothBase.Endpoint.CALLBACKS_10, 0x0f0f0f01, request, reply));
    }

    @Test
    public void oneWayIBaseCallsNeverWriteToAReplyParcel() {
        for (int code : new int[]{256462420, 257120595}) {
            var reply = mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(
                    HidlBluetoothBase.Endpoint.CALLBACKS_10, code, mock(HwParcel.class), reply));
            verifyNoInteractions(reply);
        }
    }

    @Test
    public void nativeHashVectorContainsBothPublishedInterfaceHashes() {
        try (var blobs = mockConstruction(HwBlob.class)) {
            var reply = mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(
                    HidlBluetoothBase.Endpoint.CALLBACKS_10, 256398152, mock(HwParcel.class), reply));
            assertEquals(2, blobs.constructed().size());
            var header = blobs.constructed().get(0);
            var hashes = blobs.constructed().get(1);
            verify(header).putInt32(8, 2);
            verify(header).putBool(12, false);
            verify(header).putBlob(0, hashes);
            verify(hashes).putInt8Array(eq(0L), aryEq(HexFormat.of().parseHex(
                    "835f41be2281bfb22f3e33c6fa870bde7bc21e37e5cfbaf9a36fff170632f754")));
            verify(hashes).putInt8Array(eq(32L), aryEq(HexFormat.of().parseHex(
                    "ec7fd79ed02dfa85bc499426adae3ebe23ef0524f3cd6957139324b83b18ca4c")));
            verify(reply).writeBuffer(header);
            verify(reply).send();
        }
    }

    @Test
    public void getDebugInfoEncodesA24ByteHidlDebugInfoStructBlob() {
        try (var blobs = mockConstruction(HwBlob.class)) {
            var reply = mock(HwParcel.class);
            assertTrue(HidlBluetoothBase.dispatch(
                    HidlBluetoothBase.Endpoint.HCI_11, 257049926, mock(HwParcel.class), reply));
            assertEquals(1, blobs.constructed().size());
            var info = blobs.constructed().get(0);
            verify(info).putInt32(0, -1);
            verify(info).putInt64(8, 0L);
            verify(info).putInt32(16, 0);
            verify(reply).writeBuffer(info);
            verify(reply).send();
        }
    }

    @Test
    public void packetsAreDeliveredBeforeReplyReleasesTheNextCallback() throws Exception {
        for (int transaction : new int[]{2, 3, 4}) {
            List<Byte> received = new ArrayList<>();
            BluetoothController.Callbacks target = new BluetoothController.Callbacks() {
                public void aclDataReceived(byte[] bytes) { received.add(bytes[0]); }
                public void hciEventReceived(byte[] bytes) { received.add(bytes[0]); }
                public void scoDataReceived(byte[] bytes) { received.add(bytes[0]); }
                public void isoDataReceived(byte[] bytes) { throw new AssertionError(); }
                public void initializationComplete(int status) { throw new AssertionError(); }
            };
            var constructor = Class.forName(
                            "dev.applewatchandroid.bridge.HidlBluetoothController$CallbackBinder")
                    .getDeclaredConstructor(BluetoothController.Callbacks.class, boolean.class);
            constructor.setAccessible(true);
            HwBinder server = (HwBinder) constructor.newInstance(target, false);
            HwParcel firstReply = mock(HwParcel.class);
            HwParcel nextRequest = packet((byte) 2);
            // A synchronous HAL caller may submit its next packet immediately
            // after the reply, while the first binder thread is still running.
            doAnswer(call -> {
                server.onTransact(transaction, nextRequest, mock(HwParcel.class), 0);
                return null;
            }).when(firstReply).send();

            server.onTransact(transaction, packet((byte) 1), firstReply, 0);

            assertEquals("HIDL callback transaction " + transaction,
                    List.of((byte) 1, (byte) 2), received);
        }
    }

    @Test
    public void allFourPacketTypesReachTheirAndroidPortBeforeAcknowledgement() throws Exception {
        for (int code : new int[]{2, 3, 4, 7}) {
            var port = mock(BluetoothController.class);
            var request = mock(HwParcel.class);
            var reply = mock(HwParcel.class);
            when(request.readInt8Vector()).thenReturn(new ArrayList<>(List.of((byte) 1, (byte) 2)));
            new HidlBluetoothService(port).onTransact(code, request, reply, 0);
            verify(request).enforceInterface(
                    code == 7 ? HidlBluetoothService.HCI_11 : HidlBluetoothController.HCI_DESCRIPTOR);
            var order = inOrder(port, reply);
            switch (code) {
                case 2 -> order.verify(port).sendHciCommand(new byte[]{1, 2});
                case 3 -> order.verify(port).sendAclData(new byte[]{1, 2});
                case 4 -> order.verify(port).sendScoData(new byte[]{1, 2});
                case 7 -> order.verify(port).sendIsoData(new byte[]{1, 2});
            }
            order.verify(reply).send();
        }
    }

    @Test
    public void initializationAndIsoCallbackUseTheCorrectVersionTokens() throws Exception {
        var port = mock(BluetoothController.class);
        var remote = mock(IHwBinder.class);
        var request = mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);
        when(remote.linkToDeath(any(), eq(0L))).thenReturn(true);
        var service = new HidlBluetoothService(port);
        service.onTransact(6, request, mock(HwParcel.class), 0);
        verify(request).enforceInterface(HidlBluetoothService.HCI_11);
        var capture = ArgumentCaptor.forClass(BluetoothController.Callbacks.class);
        verify(port).initialize(capture.capture());
        try (var parcels = mockConstruction(HwParcel.class)) {
            capture.getValue().initializationComplete(0);
            capture.getValue().isoDataReceived(new byte[]{7});
            verify(parcels.constructed().get(0)).writeInterfaceToken(HidlBluetoothController.CALLBACKS_DESCRIPTOR);
            verify(parcels.constructed().get(0)).writeInt32(0);
            verify(parcels.constructed().get(2)).writeInterfaceToken(HidlBluetoothService.CALLBACKS_11);
            verify(parcels.constructed().get(2)).writeInt8Vector(new ArrayList<>(List.of((byte) 7)));
            verify(remote).transact(eq(1), any(), any(), eq(0));
            verify(remote).transact(eq(5), any(), any(), eq(0));
        }
    }

    @Test
    public void closeAndLateBinderDeathDetachTheAndroidClientOnlyOnce() throws Exception {
        var port = mock(BluetoothController.class);
        var remote = mock(IHwBinder.class);
        var request = mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);
        when(remote.linkToDeath(any(), eq(0L))).thenReturn(true);
        var service = new HidlBluetoothService(port);
        service.onTransact(1, request, mock(HwParcel.class), 0);
        var death = ArgumentCaptor.forClass(IHwBinder.DeathRecipient.class);
        verify(remote).linkToDeath(death.capture(), eq(0L));
        service.onTransact(5, mock(HwParcel.class), mock(HwParcel.class), 0);
        death.getValue().serviceDied(0);
        verify(port, times(1)).close();
        verify(remote).unlinkToDeath(death.getValue());
    }

    @Test
    public void deadCallbackAndUnexpectedOnewayCallsCannotKeepOrMutateAClient() throws Exception {
        var port = mock(BluetoothController.class);
        var remote = mock(IHwBinder.class);
        var request = mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);
        var service = new HidlBluetoothService(port);
        assertThrows(RemoteException.class, () -> service.onTransact(1, request, mock(HwParcel.class), 0));
        verify(port, never()).initialize(any());
        service.onTransact(2, mock(HwParcel.class), mock(HwParcel.class), 1);
        verifyNoInteractions(port);
    }

    private static HwParcel packet(byte value) {
        HwParcel request = mock(HwParcel.class);
        when(request.readInt8Vector()).thenReturn(new ArrayList<>(List.of(value)));
        return request;
    }
}
