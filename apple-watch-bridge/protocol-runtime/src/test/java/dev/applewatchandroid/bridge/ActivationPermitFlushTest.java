package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Verifies activation permit flush/ACK tracking and cleanup resets in
 * {@link PostCommitActivationRunner} and {@link ModernIdsMaintenanceController}.
 */
public final class ActivationPermitFlushTest {
    private static HalTransportSession newSession() {
        BluetoothController noop = new BluetoothController() {
            @Override public void initialize(Callbacks callbacks) {}
            @Override public void sendHciCommand(byte[] command) {}
            @Override public void sendAclData(byte[] packet) {}
            @Override public void close() throws IOException {}
        };
        return new HalTransportSession(
                noop,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                true,
                null);
    }

    @Test
    public void peerReceiptMarksActivationPermitOnWireEvenWithoutFrameFlush() {
        HalTransportSession session = newSession();
        session.postCommit.activationPermitQueuedAtMs = 100L;
        session.postCommit.activationPermitL2capFrames = 0;
        session.postCommit.activationPermitBridgeFramesBaseline = 7L;
        session.postCommit.activationPermitAwaitingFlush = true;
        session.postCommit.activationPermitSentAtMs = -1L;

        session.idsSession.markActivationPermitAcknowledgedByPeer();

        assertFalse(session.postCommit.activationPermitAwaitingFlush);
        assertEquals(-1L, session.postCommit.activationPermitBridgeFramesBaseline);
        assertTrue(session.postCommit.activationPermitSentAtMs >= 0L);

        // Second receipt call is idempotent and must not reset the grace timer.
        long latched = session.postCommit.activationPermitSentAtMs;
        session.idsSession.markActivationPermitAcknowledgedByPeer();
        assertEquals(latched, session.postCommit.activationPermitSentAtMs);
    }

    @Test
    public void cleanupResetsAllActivationPermitAndEarlyType4State() {
        HalTransportSession session = newSession();
        session.postCommit.activationPermitSentAtMs = 1234L;
        session.postCommit.activationPermitQueuedAtMs = 1000L;
        session.postCommit.activationPermitL2capFrames = 3;
        session.postCommit.activationPermitBridgeFramesBaseline = 9L;
        session.postCommit.activationPermitAwaitingFlush = true;
        session.postCommit.activationPermitResendCount = 2;
        session.postCommit.watchDrivenActivationObserved = true;
        session.postCommit.watchProxyActivationObserved = true;
        session.postCommit.pendingWatchActivationSucceeded =
                IdsModernSessionCoordinator.SessionEvent.ack(
                        1,
                        IdsApplicationRoute.PB_BRIDGE_SERVICE,
                        new IdsSocketPairCodec.AckMessage(IdsSocketPairCodec.COMMAND_ACK, 42));

        session.postCommit.cleanup();

        assertEquals(-1L, session.postCommit.activationPermitSentAtMs);
        assertEquals(-1L, session.postCommit.activationPermitQueuedAtMs);
        assertEquals(0, session.postCommit.activationPermitL2capFrames);
        assertEquals(-1L, session.postCommit.activationPermitBridgeFramesBaseline);
        assertFalse(session.postCommit.activationPermitAwaitingFlush);
        assertEquals(0, session.postCommit.activationPermitResendCount);
        assertFalse(session.postCommit.watchDrivenActivationObserved);
        assertFalse(session.postCommit.watchProxyActivationObserved);
        assertNull(session.postCommit.pendingWatchActivationSucceeded);
    }
}
