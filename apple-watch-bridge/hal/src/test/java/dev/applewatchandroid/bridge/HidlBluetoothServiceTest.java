package dev.applewatchandroid.bridge;

import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class HidlBluetoothServiceTest {
    @Test public void allFourPacketTypesReachTheirAndroidPortBeforeAcknowledgement() throws Exception {
        for(int code:new int[]{2,3,4,7}) {
            var port=mock(BluetoothController.class);var request=mock(HwParcel.class);var reply=mock(HwParcel.class);
            when(request.readInt8Vector()).thenReturn(new ArrayList<>(List.of((byte)1,(byte)2)));
            new HidlBluetoothService(port).onTransact(code,request,reply,0);
            verify(request).enforceInterface(code==7?HidlBluetoothService.HCI_11:HidlBluetoothController.HCI_DESCRIPTOR);
            var order=inOrder(port,reply);
            switch(code) {
                case 2 -> order.verify(port).sendHciCommand(new byte[]{1,2});
                case 3 -> order.verify(port).sendAclData(new byte[]{1,2});
                case 4 -> order.verify(port).sendScoData(new byte[]{1,2});
                case 7 -> order.verify(port).sendIsoData(new byte[]{1,2});
            }
            order.verify(reply).send();
        }
    }
    @Test public void initializationAndIsoCallbackUseTheCorrectVersionTokens() throws Exception {
        var port=mock(BluetoothController.class);var remote=mock(IHwBinder.class);var request=mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);when(remote.linkToDeath(any(),eq(0L))).thenReturn(true);
        var service=new HidlBluetoothService(port);service.onTransact(6,request,mock(HwParcel.class),0);
        verify(request).enforceInterface(HidlBluetoothService.HCI_11);
        var capture=ArgumentCaptor.forClass(BluetoothController.Callbacks.class);verify(port).initialize(capture.capture());
        try(var parcels=mockConstruction(HwParcel.class)) {
            capture.getValue().initializationComplete(0);capture.getValue().isoDataReceived(new byte[]{7});
            verify(parcels.constructed().get(0)).writeInterfaceToken(HidlBluetoothController.CALLBACKS_DESCRIPTOR);
            verify(parcels.constructed().get(0)).writeInt32(0);
            verify(parcels.constructed().get(2)).writeInterfaceToken(HidlBluetoothService.CALLBACKS_11);
            verify(parcels.constructed().get(2)).writeInt8Vector(new ArrayList<>(List.of((byte)7)));
            verify(remote).transact(eq(1),any(),any(),eq(0));verify(remote).transact(eq(5),any(),any(),eq(0));
        }
    }
    @Test public void closeAndLateBinderDeathDetachTheAndroidClientOnlyOnce() throws Exception {
        var port=mock(BluetoothController.class);var remote=mock(IHwBinder.class);var request=mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);when(remote.linkToDeath(any(),eq(0L))).thenReturn(true);
        var service=new HidlBluetoothService(port);service.onTransact(1,request,mock(HwParcel.class),0);
        var death=ArgumentCaptor.forClass(IHwBinder.DeathRecipient.class);verify(remote).linkToDeath(death.capture(),eq(0L));
        service.onTransact(5,mock(HwParcel.class),mock(HwParcel.class),0);death.getValue().serviceDied(0);
        verify(port,times(1)).close();verify(remote).unlinkToDeath(death.getValue());
    }
    @Test public void deadCallbackAndUnexpectedOnewayCallsCannotKeepOrMutateAClient() throws Exception {
        var port=mock(BluetoothController.class);var remote=mock(IHwBinder.class);var request=mock(HwParcel.class);
        when(request.readStrongBinder()).thenReturn(remote);
        var service=new HidlBluetoothService(port);
        assertThrows(RemoteException.class,()->service.onTransact(1,request,mock(HwParcel.class),0));
        verify(port,never()).initialize(any());
        service.onTransact(2,mock(HwParcel.class),mock(HwParcel.class),1);verifyNoInteractions(port);
    }
}
