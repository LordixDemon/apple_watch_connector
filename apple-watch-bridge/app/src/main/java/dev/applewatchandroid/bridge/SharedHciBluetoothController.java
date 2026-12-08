package dev.applewatchandroid.bridge;

import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Objects;

/**
 * Android {@link H4StreamBluetoothController} wrapping a system-provided
 * shared HCI {@code ParcelFileDescriptor}.
 */
final class SharedHciBluetoothController extends H4StreamBluetoothController {
    SharedHciBluetoothController(ParcelFileDescriptor pfd) {
        super(
                new FileInputStream(Objects.requireNonNull(pfd, "pfd").getFileDescriptor()),
                new FileOutputStream(pfd.getFileDescriptor()),
                pfd,
                "shared-hci-read");
    }
}
