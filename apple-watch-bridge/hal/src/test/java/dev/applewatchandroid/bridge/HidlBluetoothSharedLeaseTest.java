package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.os.HwBinder;
import android.os.HwParcel;
import android.os.IHwBinder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.Test;

public final class HidlBluetoothSharedLeaseTest {
    @Test public void sharedLeaseBindsThe11InterfaceAndSendsIsoWithIts11Token() throws Exception {
        IHwBinder remote = mock(IHwBinder.class);
        try (var hw = mockStatic(HwBinder.class); var parcels = mockConstruction(HwParcel.class)) {
            hw.when(() -> HwBinder.getService(HidlBluetoothController.HCI_11_DESCRIPTOR, "default")).thenReturn(remote);
            HidlBluetoothController lease = HidlBluetoothController.openSharedOrNull();
            assertNotNull(lease);
            lease.sendIsoData(new byte[]{9});
            verify(remote).transact(eq(HidlBluetoothController.HCI_SEND_ISO), any(), any(), eq(0));
            verify(parcels.constructed().get(0)).writeInterfaceToken(HidlBluetoothController.HCI_11_DESCRIPTOR);
            lease.sendScoData(new byte[]{1});
            verify(remote).transact(eq(HidlBluetoothController.HCI_SEND_SCO), any(), any(), eq(0));
        }
    }

    @Test public void exclusive10LeaseRefusesIsoAndAbsentServicesAreReportedAsMissing() throws Exception {
        IHwBinder remote = mock(IHwBinder.class);
        try (var hw = mockStatic(HwBinder.class)) {
            hw.when(() -> HwBinder.getService(HidlBluetoothController.HCI_DESCRIPTOR, "default")).thenReturn(remote);
            hw.when(() -> HwBinder.getService(HidlBluetoothController.HCI_11_DESCRIPTOR, "default"))
                    .thenThrow(new NoSuchElementException());
            assertThrows(IOException.class, () -> HidlBluetoothController.openOrNull().sendIsoData(new byte[]{1}));
            assertNull(HidlBluetoothController.openSharedOrNull());
            assertTrue(HidlBluetoothController.isRegistered(HidlBluetoothController.HCI_DESCRIPTOR));
            assertFalse(HidlBluetoothController.isRegistered(HidlBluetoothController.HCI_11_DESCRIPTOR));
        }
    }

    @Test public void isoCallbackReachesOnlyA11Lease() throws Exception {
        for (boolean version11 : new boolean[]{false, true}) {
            List<Byte> iso = new ArrayList<>();
            BluetoothController.Callbacks target = new BluetoothController.Callbacks() {
                public void aclDataReceived(byte[] bytes) { }
                public void hciEventReceived(byte[] bytes) { }
                public void scoDataReceived(byte[] bytes) { }
                public void isoDataReceived(byte[] bytes) { iso.add(bytes[0]); }
                public void initializationComplete(int status) { }
            };
            var constructor = Class.forName("dev.applewatchandroid.bridge.HidlBluetoothController$CallbackBinder")
                    .getDeclaredConstructor(BluetoothController.Callbacks.class, boolean.class);
            constructor.setAccessible(true);
            HwBinder binder = (HwBinder) constructor.newInstance(target, version11);
            HwParcel request = mock(HwParcel.class);
            when(request.readInt8Vector()).thenReturn(new ArrayList<>(List.of((byte) 4)));
            binder.onTransact(HidlBluetoothController.CB_ISO_DATA, request, mock(HwParcel.class), 0);
            assertEquals(version11 ? List.of((byte) 4) : List.of(), iso);
        }
    }

    @Test public void supervisorPassesTheVendorServiceAsAnInertArgument() {
        List<String> command = RootBluetoothSharedHost.supervisorCommand("vendor.bluetooth-1-1-qti");
        assertEquals("/system/bin/setsid", command.get(0));
        assertEquals("vendor.bluetooth-1-1-qti", command.get(command.size() - 1));
        assertFalse(command.get(3).contains("vendor.bluetooth-1-1-qti"));
        assertTrue(command.get(3).contains("ctl.restart \"$1\""));
        assertTrue(command.get(3).contains("\"$awc_status\" -ne 0"));
        assertTrue(command.get(3).contains("\"$awc_status\" -ne 4"));
        assertEquals(5, RootBluetoothSharedHost.supervisorCommand(null).size());
        assertThrows(IllegalArgumentException.class, () -> RootBluetoothSharedHost.supervisorCommand("x;reboot"));
    }

    @Test public void sharedProbeRefusesHidl10OnlyAndUnresolvedVendorServiceButAllowsHidl11Recovery() {
        var hidl10Only = new HciBackendPolicy.Facts(false, true, false, true, HciBackendPolicy.Override.AUTO, false);
        assertNotNull(HciBackendProbe.sharedRefusal(hidl10Only, "bt-1-0", true));
        assertTrue(HciBackendProbe.sharedRefusal(hidl10Only, "bt-1-0", false).contains("@1.1"));

        var hidl11Live = new HciBackendPolicy.Facts(false, true, true, true, HciBackendPolicy.Override.AUTO, false);
        assertNull(HciBackendProbe.sharedRefusal(hidl11Live, "vendor.bluetooth-1-1-qti", false));
        assertNotNull(HciBackendProbe.sharedRefusal(hidl11Live, null, true));

        var crashedProxy = new HciBackendPolicy.Facts(false, false, false, true, HciBackendPolicy.Override.AUTO, false);
        assertNull(HciBackendProbe.sharedRefusal(crashedProxy, "vendor.bluetooth-1-1-qti", true));
        assertNotNull(HciBackendProbe.sharedRefusal(crashedProxy, "vendor.bluetooth-1-1-qti", false));

        var aidlDevice = new HciBackendPolicy.Facts(true, false, false, true, HciBackendPolicy.Override.AUTO, false);
        assertNotNull(HciBackendProbe.sharedRefusal(aidlDevice, "vendor.bluetooth-aidl", true));
    }
}
