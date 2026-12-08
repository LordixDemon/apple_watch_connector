package dev.applewatchandroid.bridge;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Objects;

/**
 * Portable Bluetooth UART H4 {@link BluetoothController} over a bidirectional
 * byte stream (such as Android's DualSpace shared HCI {@code SOCK_STREAM}
 * socketpair).
 *
 * <p>Wire framing: 1-byte H4 packet indicator ({@code 0x01} Command,
 * {@code 0x02} ACL, {@code 0x03} SCO, {@code 0x04} Event, {@code 0x05} ISO)
 * immediately followed by the HCI packet bytes.</p>
 */
public class H4StreamBluetoothController implements BluetoothController {
    public static final int H4_COMMAND = 0x01;
    public static final int H4_ACL = 0x02;
    public static final int H4_SCO = 0x03;
    public static final int H4_EVENT = 0x04;
    public static final int H4_ISO = 0x05;

    private static final int MAX_H4_PAYLOAD_BYTES = 16 * 1024;

    private final InputStream inputStream;
    private final OutputStream outputStream;
    private final AutoCloseable resource;
    private final String readerThreadName;
    private final Object writeLock = new Object();

    private Thread reader;
    private boolean initialized;
    private volatile boolean closing;
    private volatile IOException transportFailure;

    public H4StreamBluetoothController(
            InputStream inputStream,
            OutputStream outputStream,
            AutoCloseable resource,
            String readerThreadName) {
        this.inputStream = Objects.requireNonNull(inputStream, "inputStream");
        this.outputStream = Objects.requireNonNull(outputStream, "outputStream");
        this.resource = resource;
        this.readerThreadName = readerThreadName == null || readerThreadName.isBlank()
                ? "h4-hci-read" : readerThreadName;
    }

    @Override
    public synchronized void initialize(Callbacks callbacks) throws IOException {
        Objects.requireNonNull(callbacks, "callbacks");
        if (closing) {
            throw new IOException("H4 HCI controller is closed");
        }
        if (initialized) {
            callbacks.initializationComplete(ALREADY_INITIALIZED);
            return;
        }
        initialized = true;
        transportFailure = null;
        reader = new Thread(() -> readLoop(callbacks), readerThreadName);
        reader.setDaemon(true);
        reader.start();
        callbacks.initializationComplete(SUCCESS);
    }

    @Override
    public void sendHciCommand(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 3) {
            throw new IOException("Malformed HCI command packet");
        }
        sendH4Packet(H4_COMMAND, bytes);
    }

    @Override
    public void sendAclData(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 4) {
            throw new IOException("Malformed HCI ACL packet");
        }
        sendH4Packet(H4_ACL, bytes);
    }

    private void sendH4Packet(int indicator, byte[] payload) throws IOException {
        if (transportFailure != null) throw transportFailure;
        if (closing) throw new IOException("H4 HCI channel is closed");
        synchronized (writeLock) {
            if (closing) throw new IOException("H4 HCI channel is closed");
            writeH4Frame(outputStream, indicator, payload);
        }
    }

    static void writeH4Frame(OutputStream out, int indicator, byte[] payload) throws IOException {
        byte[] frame = new byte[1 + payload.length];
        frame[0] = (byte) indicator;
        System.arraycopy(payload, 0, frame, 1, payload.length);
        out.write(frame);
        out.flush();
    }

    private void readLoop(Callbacks callbacks) {
        DataInputStream dataIn = new DataInputStream(new BufferedInputStream(inputStream, 8192));
        try {
            while (!closing) {
                if (!readAndDispatchNextFrame(dataIn, callbacks)) {
                    break;
                }
            }
            if (!closing) {
                IOException eof = new EOFException("Shared HCI channel closed by peer");
                transportFailure = eof;
                callbacks.transportFailed(eof);
            }
        } catch (IOException failure) {
            if (!closing) {
                transportFailure = failure;
                callbacks.transportFailed(failure);
            }
        }
    }

    /**
     * Reads one H4-framed packet from {@code dataIn} and dispatches it to {@code callbacks}.
     * Returns {@code false} on clean EOF at a packet boundary.
     */
    static boolean readAndDispatchNextFrame(DataInputStream dataIn, Callbacks callbacks)
            throws IOException {
        int type = dataIn.read();
        if (type == -1) {
            return false;
        }
        switch (type) {
            case H4_EVENT -> {
                byte[] header = new byte[2];
                dataIn.readFully(header);
                callbacks.hciEventReceived(readPacket(dataIn, header, header[1] & 0xFF));
                return true;
            }
            case H4_ACL -> {
                byte[] header = new byte[4];
                dataIn.readFully(header);
                int dataLen = (header[2] & 0xFF) | ((header[3] & 0xFF) << 8);
                if (dataLen > MAX_H4_PAYLOAD_BYTES) {
                    throw new IOException("Oversized H4 ACL packet: " + dataLen);
                }
                callbacks.aclDataReceived(readPacket(dataIn, header, dataLen));
                return true;
            }
            case H4_SCO -> {
                byte[] header = new byte[3];
                dataIn.readFully(header);
                callbacks.scoDataReceived(readPacket(dataIn, header, header[2] & 0xFF));
                return true;
            }
            case H4_ISO -> {
                byte[] header = new byte[4];
                dataIn.readFully(header);
                int dataLen = (header[2] & 0xFF) | ((header[3] & 0x3F) << 8);
                if (dataLen > MAX_H4_PAYLOAD_BYTES) {
                    throw new IOException("Oversized H4 ISO packet: " + dataLen);
                }
                callbacks.isoDataReceived(readPacket(dataIn, header, dataLen));
                return true;
            }
            default -> throw new IOException(
                    String.format(Locale.US, "Unexpected H4 packet indicator 0x%02X", type));
        }
    }

    private static byte[] readPacket(DataInputStream dataIn, byte[] header, int payloadLen)
            throws IOException {
        byte[] packet = new byte[header.length + payloadLen];
        System.arraycopy(header, 0, packet, 0, header.length);
        if (payloadLen > 0) {
            dataIn.readFully(packet, header.length, payloadLen);
        }
        return packet;
    }

    @Override
    public synchronized void close() {
        closing = true;
        if (resource != null) {
            try { resource.close(); } catch (Exception ignored) { }
        }
        try { inputStream.close(); } catch (IOException ignored) { }
        try { outputStream.close(); } catch (IOException ignored) { }
        Thread currentReader = reader;
        reader = null;
        if (currentReader != null && currentReader != Thread.currentThread()) {
            currentReader.interrupt();
            try { currentReader.join(1_000); } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
