package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.HwBinder;
import android.os.HwParcel;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class HidlBluetoothControllerTest {
    @Test public void packetsAreDeliveredBeforeReplyReleasesTheNextCallback() throws Exception {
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

    private static HwParcel packet(byte value) {
        HwParcel request = mock(HwParcel.class);
        when(request.readInt8Vector()).thenReturn(new ArrayList<>(List.of(value)));
        return request;
    }
}
