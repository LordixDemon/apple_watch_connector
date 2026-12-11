package dev.applewatchandroid.bridge;

import android.os.HwBinder;
import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.IHwInterface;
import android.os.RemoteException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.NoSuchElementException;

/**
 * HIDL {@code android.hardware.bluetooth@1.0::IBluetoothHci} adapter for devices
 * that do not declare the AIDL HAL (for example Qualcomm vendor images that
 * still ship {@code android.hardware.bluetooth@1.1-service-qti}).
 *
 * <p>Contributed by Muggles001. Transactions are encoded by hand because the
 * generated HIDL Java classes are not on the app_process classpath. Transaction
 * codes follow the method order of the 1.0 .hal files; a 1.1 service still
 * serves the 1.0 methods.</p>
 *
 * <p>{@link #openSharedOrNull()} binds the same service through its
 * {@code @1.1} interface. The root shared-HCI server uses that lease because
 * it re-exports the controller to Android's own stack as a 1.1 service, so it
 * must forward {@code initialize_1_1}, SCO and ISO traffic. Its callback binder
 * then answers the IBase metadata queries for the 1.1 callback interface (see
 * {@link HidlBluetoothBase}) so the vendor HAL's {@code castFrom} to 1.1
 * succeeds.</p>
 */
final class HidlBluetoothController implements BluetoothController {
    static final String HCI_DESCRIPTOR = "android.hardware.bluetooth@1.0::IBluetoothHci";
    static final String HCI_11_DESCRIPTOR = "android.hardware.bluetooth@1.1::IBluetoothHci";
    static final String CALLBACKS_DESCRIPTOR =
            "android.hardware.bluetooth@1.0::IBluetoothHciCallbacks";
    static final String CALLBACKS_11_DESCRIPTOR =
            "android.hardware.bluetooth@1.1::IBluetoothHciCallbacks";

    static final int HCI_INITIALIZE = 1;
    static final int HCI_SEND_COMMAND = 2;
    static final int HCI_SEND_ACL = 3;
    static final int HCI_SEND_SCO = 4;
    static final int HCI_CLOSE = 5;
    /** {@code @1.1::IBluetoothHci.initialize_1_1} and {@code sendIsoData}. */
    static final int HCI_INITIALIZE_1_1 = 6;
    static final int HCI_SEND_ISO = 7;

    static final int CB_INITIALIZATION_COMPLETE = 1;
    static final int CB_HCI_EVENT = 2;
    static final int CB_ACL_DATA = 3;
    static final int CB_SCO_DATA = 4;
    /** {@code @1.1::IBluetoothHciCallbacks.isoDataReceived}. */
    static final int CB_ISO_DATA = 5;

    private static final int FLAG_ONEWAY = 1;

    private static final Object THREADPOOL_LOCK = new Object();
    private static boolean threadpoolStarted;

    private final IHwBinder hci;
    private final boolean version11;
    private CallbackBinder callbackBinder;

    private HidlBluetoothController(IHwBinder hci, boolean version11) {
        this.hci = hci;
        this.version11 = version11;
    }

    /** Returns null when the device does not register the HIDL HCI service. */
    static HidlBluetoothController openOrNull() throws IOException {
        IHwBinder binder = lookup(HCI_DESCRIPTOR);
        return binder == null ? null : new HidlBluetoothController(binder, false);
    }

    /**
     * Returns the {@code @1.1} lease used by the shared-HCI server, or null
     * when only a 1.0 (or no) HIDL service is registered.
     */
    static HidlBluetoothController openSharedOrNull() throws IOException {
        IHwBinder binder = lookup(HCI_11_DESCRIPTOR);
        return binder == null ? null : new HidlBluetoothController(binder, true);
    }

    /** True when {@code descriptor/default} is registered with hwservicemanager. */
    static boolean isRegistered(String descriptor) {
        try {
            return lookup(descriptor) != null;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private static IHwBinder lookup(String descriptor) throws IOException {
        try {
            return HwBinder.getService(descriptor, "default");
        } catch (NoSuchElementException | LinkageError absent) {
            return null;
        } catch (RemoteException failure) {
            throw new IOException("Cannot query hwservicemanager", failure);
        }
    }

    @Override
    public void initialize(Callbacks callbacks) throws IOException {
        startThreadpool();
        callbackBinder = new CallbackBinder(callbacks, version11);
        HwParcel request = new HwParcel();
        request.writeInterfaceToken(version11 ? HCI_11_DESCRIPTOR : HCI_DESCRIPTOR);
        request.writeStrongBinder(callbackBinder);
        call(version11 ? HCI_INITIALIZE_1_1 : HCI_INITIALIZE, request, "HCI initialization failed");
    }

    @Override
    public void sendHciCommand(byte[] bytes) throws IOException {
        call(HCI_SEND_COMMAND, packet(HCI_DESCRIPTOR, bytes), "HCI command failed");
    }

    @Override
    public void sendAclData(byte[] bytes) throws IOException {
        call(HCI_SEND_ACL, packet(HCI_DESCRIPTOR, bytes), "ACL send failed");
    }

    @Override
    public void sendScoData(byte[] bytes) throws IOException {
        call(HCI_SEND_SCO, packet(HCI_DESCRIPTOR, bytes), "SCO send failed");
    }

    @Override
    public void sendIsoData(byte[] bytes) throws IOException {
        if (!version11) throw new IOException("ISO requires Bluetooth HAL 1.1");
        call(HCI_SEND_ISO, packet(HCI_11_DESCRIPTOR, bytes), "ISO send failed");
    }

    @Override
    public void close() throws IOException {
        HwParcel request = new HwParcel();
        request.writeInterfaceToken(HCI_DESCRIPTOR);
        call(HCI_CLOSE, request, "HCI close failed");
    }

    private static HwParcel packet(String descriptor, byte[] bytes) {
        HwParcel request = new HwParcel();
        request.writeInterfaceToken(descriptor);
        request.writeInt8Vector(box(bytes));
        return request;
    }

    private void call(int code, HwParcel request, String failure) throws IOException {
        HwParcel reply = new HwParcel();
        try {
            hci.transact(code, request, reply, 0);
            reply.verifySuccess();
            request.releaseTemporaryStorage();
        } catch (RemoteException | RuntimeException error) {
            throw new IOException(failure, error);
        } finally {
            reply.release();
        }
    }

    // Callbacks arrive on hwbinder threads, which app_process does not start
    // on its own; one joined daemon thread lets the driver spawn the rest.
    static void startThreadpool() {
        synchronized (THREADPOOL_LOCK) {
            if (threadpoolStarted) return;
            HwBinder.configureRpcThreadpool(4, true);
            Thread joiner = new Thread(HwBinder::joinRpcThreadpool, "apple-watch-hwbinder");
            joiner.setDaemon(true);
            joiner.start();
            threadpoolStarted = true;
        }
    }

    static ArrayList<Byte> box(byte[] data) {
        ArrayList<Byte> vector = new ArrayList<>(data.length);
        for (byte value : data) vector.add(value);
        return vector;
    }

    static byte[] bytes(ArrayList<Byte> vector) {
        if (vector == null) return new byte[0];
        byte[] out = new byte[vector.size()];
        for (int i = 0; i < out.length; i++) out[i] = vector.get(i);
        return out;
    }

    private static final class CallbackBinder extends HwBinder implements IHwInterface {
        private final Callbacks callbacks;
        private final boolean version11;

        CallbackBinder(Callbacks callbacks, boolean version11) {
            this.callbacks = callbacks;
            this.version11 = version11;
        }

        @Override
        public IHwBinder asBinder() {
            return this;
        }

        @Override
        public IHwInterface queryLocalInterface(String descriptor) {
            return CALLBACKS_DESCRIPTOR.equals(descriptor)
                    || (version11 && CALLBACKS_11_DESCRIPTOR.equals(descriptor)) ? this : null;
        }

        @Override
        public void onTransact(int code, HwParcel request, HwParcel reply, int flags)
                throws RemoteException {
            if (HidlBluetoothBase.dispatch(version11
                    ? HidlBluetoothBase.Endpoint.CALLBACKS_11
                    : HidlBluetoothBase.Endpoint.CALLBACKS_10, code, request, reply)) {
                return;
            }
            // Each packet is handed to the target before the reply releases the
            // HAL's next callback, so binder threads cannot reorder fragments.
            switch (code) {
                case CB_INITIALIZATION_COMPLETE -> {
                    request.enforceInterface(CALLBACKS_DESCRIPTOR);
                    callbacks.initializationComplete(request.readInt32());
                }
                case CB_HCI_EVENT -> {
                    request.enforceInterface(CALLBACKS_DESCRIPTOR);
                    callbacks.hciEventReceived(bytes(request.readInt8Vector()));
                }
                case CB_ACL_DATA -> {
                    request.enforceInterface(CALLBACKS_DESCRIPTOR);
                    callbacks.aclDataReceived(bytes(request.readInt8Vector()));
                }
                case CB_SCO_DATA -> {
                    request.enforceInterface(CALLBACKS_DESCRIPTOR);
                    callbacks.scoDataReceived(bytes(request.readInt8Vector()));
                }
                case CB_ISO_DATA -> {
                    if (!version11) return;
                    request.enforceInterface(CALLBACKS_11_DESCRIPTOR);
                    callbacks.isoDataReceived(bytes(request.readInt8Vector()));
                }
                default -> {
                    return;
                }
            }
            if ((flags & FLAG_ONEWAY) == 0) {
                reply.writeStatus(HwParcel.STATUS_SUCCESS);
                reply.send();
            }
        }
    }
}
