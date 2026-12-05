package dev.applewatchandroid.bridge.transport;

import dev.applewatchandroid.bridge.BluetoothLocalIdentity;

import java.util.Optional;

/**
 * Clean LE HCI transport interface decoupled from controller/HAL specifics and
 * strategy orchestration.
 */
public interface HciTransport {
    enum PacketKind {
        EVENT,
        ACL
    }

    record Packet(PacketKind kind, byte[] bytes) {}

    int connectionHandle();

    int peerAddressType();

    byte[] peerAddress();

    default String watchAdvertisingName() {
        return null;
    }

    default int watchAdvertisingId() {
        return -1;
    }

    default byte[] watchRawAdvertisement() {
        return null;
    }

    default byte[] watchSetupData() {
        return null;
    }

    BluetoothLocalIdentity localIdentity();

    void checkStop() throws Exception;

    void sendL2cap(int cid, byte[] payload, String label) throws Exception;

    /**
     * Waits for the next controller packet up to monotonic {@code deadlineMs}
     * (measured on {@link dev.applewatchandroid.bridge.BridgeClock#elapsedRealtime()}),
     * throwing {@link java.util.concurrent.TimeoutException} if the deadline elapses.
     */
    Packet nextPacket(long deadlineMs) throws Exception;

    void startLeEncryption(byte[] rand, int ediv, byte[] longTermKey) throws Exception;

    /** Best-effort LE 2M PHY and Data Length Extension negotiation after connect/encryption. */
    default void negotiateLeLinkParameters() throws Exception {
    }

    /**
     * Enables Server-to-Client ATT response pass-through on the fixed-channel router
     * until the returned scope is closed.
     */
    AutoCloseable openAttClientScope();

    byte[] handlePeerAttRequest(byte[] request) throws Exception;

    void log(String message);

    default Optional<ClassicBredrExtension> classicBredr() {
        return Optional.empty();
    }
}
