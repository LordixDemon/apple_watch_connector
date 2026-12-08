package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class H4StreamBluetoothControllerTest {

    @Test
    public void sendCommandAndAclFrameStandardH4Packets() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream inWriter = new PipedOutputStream(in);
        H4StreamBluetoothController controller =
                new H4StreamBluetoothController(in, out, null, "test-h4-read");
        CountDownLatch initLatch = new CountDownLatch(1);
        AtomicInteger initStatus = new AtomicInteger(-1);
        controller.initialize(new RecordingCallbacks() {
            @Override public void initializationComplete(int status) {
                initStatus.set(status);
                initLatch.countDown();
            }
        });
        assertTrue(initLatch.await(2, TimeUnit.SECONDS));
        assertEquals(BluetoothController.SUCCESS, initStatus.get());

        byte[] resetCmd = new byte[]{0x03, 0x0C, 0x00};
        byte[] aclPkt = new byte[]{0x40, 0x00, 0x02, 0x00, (byte) 0xAA, (byte) 0xBB};
        controller.sendHciCommand(resetCmd);
        controller.sendAclData(aclPkt);

        assertArrayEquals(new byte[]{
                0x01, 0x03, 0x0C, 0x00,
                0x02, 0x40, 0x00, 0x02, 0x00, (byte) 0xAA, (byte) 0xBB
        }, out.toByteArray());

        controller.close();
        inWriter.close();
    }

    @Test
    public void readDispatchesEventAclScoIsoAndCleanEof() throws Exception {
        byte[] stream = new byte[]{
                0x04, 0x0E, 0x04, 0x01, 0x03, 0x0C, 0x00,
                0x02, 0x40, 0x00, 0x03, 0x00, 0x11, 0x22, 0x33,
                0x03, 0x01, 0x00, 0x01, 0x7F,
                0x05, 0x02, 0x00, 0x02, 0x00, 0x55, 0x66
        };
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(stream));
        RecordingCallbacks callbacks = new RecordingCallbacks();

        assertTrue(H4StreamBluetoothController.readAndDispatchNextFrame(in, callbacks));
        assertTrue(H4StreamBluetoothController.readAndDispatchNextFrame(in, callbacks));
        assertTrue(H4StreamBluetoothController.readAndDispatchNextFrame(in, callbacks));
        assertTrue(H4StreamBluetoothController.readAndDispatchNextFrame(in, callbacks));
        assertFalse(H4StreamBluetoothController.readAndDispatchNextFrame(in, callbacks));

        assertEquals(1, callbacks.events.size());
        assertArrayEquals(new byte[]{0x0E, 0x04, 0x01, 0x03, 0x0C, 0x00}, callbacks.events.get(0));
        assertEquals(1, callbacks.acls.size());
        assertArrayEquals(new byte[]{0x40, 0x00, 0x03, 0x00, 0x11, 0x22, 0x33}, callbacks.acls.get(0));
        assertEquals(1, callbacks.scos.size());
        assertArrayEquals(new byte[]{0x01, 0x00, 0x01, 0x7F}, callbacks.scos.get(0));
        assertEquals(1, callbacks.isos.size());
        assertArrayEquals(new byte[]{0x02, 0x00, 0x02, 0x00, 0x55, 0x66}, callbacks.isos.get(0));
    }

    @Test
    public void unexpectedIndicatorReportsTransportFailure() throws Exception {
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream inWriter = new PipedOutputStream(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        H4StreamBluetoothController controller =
                new H4StreamBluetoothController(in, out, null, "test-h4-fail");
        CountDownLatch failedLatch = new CountDownLatch(1);
        AtomicReference<IOException> failureRef = new AtomicReference<>();

        controller.initialize(new RecordingCallbacks() {
            @Override public void transportFailed(IOException failure) {
                failureRef.set(failure);
                failedLatch.countDown();
            }
        });
        inWriter.write(0x7E);
        inWriter.flush();

        assertTrue(failedLatch.await(2, TimeUnit.SECONDS));
        assertNotNull(failureRef.get());
        assertTrue(failureRef.get().getMessage().contains("0x7E"));

        controller.close();
        inWriter.close();
    }

    private static class RecordingCallbacks implements BluetoothController.Callbacks {
        final List<byte[]> events = new ArrayList<>();
        final List<byte[]> acls = new ArrayList<>();
        final List<byte[]> scos = new ArrayList<>();
        final List<byte[]> isos = new ArrayList<>();

        @Override public void aclDataReceived(byte[] bytes) { acls.add(bytes); }
        @Override public void hciEventReceived(byte[] bytes) { events.add(bytes); }
        @Override public void initializationComplete(int status) { }
        @Override public void isoDataReceived(byte[] bytes) { isos.add(bytes); }
        @Override public void scoDataReceived(byte[] bytes) { scos.add(bytes); }
    }
}
