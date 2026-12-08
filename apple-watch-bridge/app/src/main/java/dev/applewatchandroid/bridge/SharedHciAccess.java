package dev.applewatchandroid.bridge;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.AttributionSource;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;
import android.os.ParcelUuid;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Opens an unprivileged shared H4 HCI channel when the Android system
 * Bluetooth stack exposes a native Watch HCI mux ({@code DualSpaceHciMuxBackend})
 * through {@code IBluetoothSocketManager.createSocketChannel}.
 *
 * <p>Unlike the root HAL path, this transport requires stock Android Bluetooth
 * to remain {@link BluetoothAdapter#STATE_ON} so earphones, CarPlay, and the
 * Watch share the built-in controller concurrently without root.</p>
 */
final class SharedHciAccess {
    /** System Bluetooth mux UUID ({@code DUALSPACE_SHARED_HCI_UUID}, ASCII "WATCHHCI"). */
    static final UUID SHARED_HCI_UUID =
            UUID.fromString("d5a10001-5741-5443-4848-434900000001");
    private static final int TYPE_RFCOMM = 1;
    private static final int UNSOLICITED_CHECK_TIMEOUT_MS = 25;
    private static final int RESET_PROBE_TIMEOUT_MS = 500;
    private static final byte[] HCI_RESET_H4 = new byte[]{0x01, 0x03, 0x0C, 0x00};

    private SharedHciAccess() { }

    /**
     * Attempts to open and verify a live native shared H4 HCI socketpair.
     *
     * <p>Returns {@code null} (and closes any non-HCI RFCOMM socket) on stock
     * Android ROMs or whenever Bluetooth is OFF or permissions are missing, so
     * callers can cleanly fall back to USB-OTG or root HAL paths.</p>
     */
    static ParcelFileDescriptor tryOpen(Context context, Consumer<String> log) {
        if (context == null) return null;
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return null;
        if (adapter.getState() != BluetoothAdapter.STATE_ON) {
            return null;
        }
        ParcelFileDescriptor pfd = null;
        boolean verified = false;
        try {
            Object bluetoothService = getBluetoothService(adapter);
            if (bluetoothService == null) {
                // Touch adapter state once more in case sService registration just completed.
                adapter.isEnabled();
                bluetoothService = getBluetoothService(adapter);
            }
            if (bluetoothService == null) {
                log(log, "SHARED HCI PROBE: IBluetooth proxy unavailable; falling back.");
                return null;
            }
            Method getSocketManager = bluetoothService.getClass().getMethod("getSocketManager");
            Object socketManager = getSocketManager.invoke(bluetoothService);
            if (socketManager == null) {
                log(log, "SHARED HCI PROBE: IBluetoothSocketManager unavailable; falling back.");
                return null;
            }
            Method createSocketChannel = socketManager.getClass().getMethod(
                    "createSocketChannel",
                    int.class,
                    String.class,
                    ParcelUuid.class,
                    int.class,
                    int.class,
                    AttributionSource.class);
            Object result = createSocketChannel.invoke(
                    socketManager,
                    TYPE_RFCOMM,
                    "watch-hci",
                    new ParcelUuid(SHARED_HCI_UUID),
                    -1,
                    0,
                    context.getAttributionSource());
            if (!(result instanceof ParcelFileDescriptor)) {
                log(log, "SHARED HCI PROBE: system Bluetooth did not return a shared HCI fd.");
                return null;
            }
            pfd = (ParcelFileDescriptor) result;
            if (!verifyH4MuxChannel(pfd.getFileDescriptor(), log)) {
                return null;
            }
            verified = true;
            log(log, "SHARED HCI MUX READY: native system Bluetooth HCI channel verified; "
                    + "no root, stock Bluetooth remains ON.");
            return pfd;
        } catch (Throwable failure) {
            Throwable cause = failure instanceof InvocationTargetException wrapped && wrapped.getCause() != null
                    ? wrapped.getCause() : failure;
            log(log, "SHARED HCI PROBE unavailable (" + cause.getClass().getSimpleName()
                    + ": " + safeMessage(cause) + "); falling back.");
            return null;
        } finally {
            if (!verified) {
                closeQuietly(pfd);
            }
        }
    }

    private static Object getBluetoothService(BluetoothAdapter adapter)
            throws ReflectiveOperationException {
        Method method = BluetoothAdapter.class.getDeclaredMethod("getBluetoothService");
        method.setAccessible(true);
        return method.invoke(adapter);
    }

    /**
     * Distinguishes a real DualSpace H4 {@code SOCK_STREAM} channel from a stock
     * Android RFCOMM listener socket (which immediately queues a 4-byte channel
     * integer and does not answer H4 {@code HCI_Reset}).
     */
    private static boolean verifyH4MuxChannel(FileDescriptor fd, Consumer<String> log)
            throws IOException, ErrnoException {
        StructPollfd pollfd = new StructPollfd();
        pollfd.fd = fd;
        pollfd.events = (short) OsConstants.POLLIN;
        StructPollfd[] fds = new StructPollfd[]{pollfd};
        int readyBeforeWrite = pollWithRetry(fds, UNSOLICITED_CHECK_TIMEOUT_MS);
        if (readyBeforeWrite > 0 && (pollfd.revents & OsConstants.POLLIN) != 0) {
            log(log, "SHARED HCI PROBE: socket queued unsolicited RFCOMM header; "
                    + "stock Android Bluetooth stack detected (no native HCI mux).");
            return false;
        }
        int written = 0;
        while (written < HCI_RESET_H4.length) {
            int count = Os.write(fd, HCI_RESET_H4, written, HCI_RESET_H4.length - written);
            if (count <= 0) {
                throw new IOException("Short write during shared HCI probe");
            }
            written += count;
        }
        byte[] reply = new byte[7];
        int received = 0;
        long deadlineMs = System.nanoTime() / 1_000_000L + RESET_PROBE_TIMEOUT_MS;
        while (received < reply.length) {
            long remaining = deadlineMs - (System.nanoTime() / 1_000_000L);
            if (remaining <= 0) {
                log(log, "SHARED HCI PROBE: no HCI_Reset response within "
                        + RESET_PROBE_TIMEOUT_MS + "ms; not a native HCI mux.");
                return false;
            }
            pollfd.revents = 0;
            int ready = pollWithRetry(fds, (int) remaining);
            if (ready <= 0) {
                log(log, "SHARED HCI PROBE: timed out awaiting HCI_Reset response.");
                return false;
            }
            if ((pollfd.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0
                    && (pollfd.revents & OsConstants.POLLIN) == 0) {
                log(log, "SHARED HCI PROBE: socket closed before HCI_Reset response.");
                return false;
            }
            int count = Os.read(fd, reply, received, reply.length - received);
            if (count <= 0) {
                log(log, "SHARED HCI PROBE: EOF during HCI_Reset verification.");
                return false;
            }
            received += count;
        }
        boolean validResetComplete =
                (reply[0] & 0xFF) == H4StreamBluetoothController.H4_EVENT
                        && (reply[1] & 0xFF) == 0x0E
                        && (reply[2] & 0xFF) == 0x04
                        && (reply[4] & 0xFF) == 0x03
                        && (reply[5] & 0xFF) == 0x0C
                        && (reply[6] & 0xFF) == 0x00;
        if (!validResetComplete) {
            log(log, "SHARED HCI PROBE: unexpected probe reply; not a native HCI mux.");
        }
        return validResetComplete;
    }

    private static int pollWithRetry(StructPollfd[] fds, int timeoutMs) throws ErrnoException {
        while (true) {
            try {
                return Os.poll(fds, timeoutMs);
            } catch (ErrnoException error) {
                if (error.errno != OsConstants.EINTR) throw error;
            }
        }
    }

    static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (IOException | RuntimeException ignored) { }
        }
    }

    private static void log(Consumer<String> sink, String message) {
        if (sink != null) sink.accept(message);
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? "(no message)" : message;
    }
}
