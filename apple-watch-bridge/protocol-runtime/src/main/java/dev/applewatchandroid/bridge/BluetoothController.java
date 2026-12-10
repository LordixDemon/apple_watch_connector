package dev.applewatchandroid.bridge;

import java.io.IOException;

/** Portable packet-level controller lease; platforms own initialization and cleanup. */
public interface BluetoothController extends AutoCloseable {
    int SUCCESS = 0;
    int ALREADY_INITIALIZED = 1;
    interface Callbacks {
        void aclDataReceived(byte[] bytes);
        void hciEventReceived(byte[] bytes);
        void initializationComplete(int status);
        void isoDataReceived(byte[] bytes);
        void scoDataReceived(byte[] bytes);
        default void transportFailed(IOException failure) { initializationComplete(-1); }
    }
    void initialize(Callbacks callbacks) throws IOException;
    void sendHciCommand(byte[] bytes) throws IOException;
    void sendAclData(byte[] bytes) throws IOException;
    default void sendScoData(byte[] bytes) throws IOException { throw new IOException("SCO transport unavailable"); }
    default void sendIsoData(byte[] bytes) throws IOException { throw new IOException("ISO transport unavailable"); }
    void close() throws IOException;
    /**
     * True when this lease is one logical client of a controller that Android's
     * own Bluetooth stack keeps using (root shared-HCI broker). Such a client
     * must not reset, scan or advertise on the physical controller.
     */
    default boolean sharesController() { return false; }
}
