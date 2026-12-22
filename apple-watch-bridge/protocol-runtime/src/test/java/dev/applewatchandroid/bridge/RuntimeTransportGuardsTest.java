package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Runtime transport safety guards covering ACL diagnostic privacy, activation permit flush/ACK
 * resets, operational TCP retransmission gating, and {@link HalGattServer} ATT request handling.
 */
public final class RuntimeTransportGuardsTest {

    private static HalTransportSession newSession() {
        return new HalTransportSession(
                new FakeBluetoothController(),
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
    public void applicationChannelsStayPrivateEvenWithVerboseLogging() {
        assertFalse(HalTransportSession.allowAclBytes(5, false));
        assertTrue(HalTransportSession.allowAclBytes(1, true));
        assertTrue(HalTransportSession.allowAclBytes(5, true));
        assertFalse(HalTransportSession.allowAclBytes(6, true));
        assertFalse(HalTransportSession.allowAclBytes(0x40, true));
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

    @Test
    public void lostRequestRecoversWhileBackgroundFramesKeepTheLinkBusy() {
        byte[] phone = new byte[16];
        byte[] watch = new byte[16];
        phone[15] = 1;
        watch[15] = 2;
        try (var pipe = new L2capErtmSession(0x40, 0x41, false);
             var sender = Ipv6TcpStream.passiveEstablished(phone, watch, 49152, 61314, 1000, 7000);
             var receiver = Ipv6TcpStream.passiveEstablished(watch, phone, 61314, 49152, 7000, 1000)) {
            byte[] request = {8, 1};
            // TCP was not acknowledged even though the lower transport kept progressing.
            for (byte[] packet : sender.send(request)) {
                Arrays.fill(packet, (byte) 0);
            }
            for (int i = 0; i < 6; i++) {
                pipe.sendInformation(new byte[]{1});
            }
            for (int i = 1; i <= 8; i++) {
                try (var ignored = pipe.accept(L2capErtmCodec.encodeSupervisoryFrame(
                        0x40, L2capErtmCodec.SUPERVISORY_RR, i, false, false, false))) {
                }
                pipe.sendInformation(new byte[]{1});
                assertEquals(6, pipe.outstandingCount());
            }
            assertTrue("Busy background traffic must not suppress the operational TCP timer",
                    ModernIdsSessionRunner.canRetryTcp(
                            true, false, pipe.outstandingCount(), sender.unacknowledgedSendBytes()));
            var retry = sender.retransmitOutstanding();
            assertEquals(1, retry.size());
            byte[] framed = pipe.sendInformation(retry.get(0));
            var frame = L2capErtmCodec.decode(0x41, framed, false);
            try (var delivered = receiver.accept(frame.information)) {
                assertEquals(1, delivered.deliveredBytes().size());
                assertArrayEquals(request, delivered.deliveredBytes().get(0));
                for (byte[] ack : delivered.outboundPackets()) {
                    try (var ignored = sender.accept(ack)) {
                    }
                }
                assertEquals(0, sender.unacknowledgedSendBytes());
            } finally {
                Arrays.fill(framed, (byte) 0);
                Arrays.fill(frame.information, (byte) 0);
                for (byte[] packet : retry) {
                    Arrays.fill(packet, (byte) 0);
                }
            }
        }
    }

    @Test
    public void setupAndBackpressureKeepTheirOriginalGates() {
        for (int outstanding = 5; outstanding <= 15; outstanding++) {
            assertFalse(ModernIdsSessionRunner.canRetryTcp(false, false, outstanding, 413));
        }
        assertTrue(ModernIdsSessionRunner.canRetryTcp(false, false, 1, 413));
        assertFalse(ModernIdsSessionRunner.canRetryTcp(true, true, 6, 413));
        assertFalse(ModernIdsSessionRunner.canRetryTcp(true, false, 6, 0));
    }

    @Test
    public void handshakeRetryBackpressureGateAndRunnerCleanupResetLegacyFields() throws Exception {
        assertFalse(ModernIdsSessionRunner.canRetryHandshake(false, false, true, 0));
        assertFalse(ModernIdsSessionRunner.canRetryHandshake(true, true, true, 0));
        assertFalse(ModernIdsSessionRunner.canRetryHandshake(true, true, false, 0));
        for (int outstanding = 5; outstanding <= 15; outstanding++) {
            assertFalse(ModernIdsSessionRunner.canRetryHandshake(true, false, false, outstanding));
        }
        assertTrue(ModernIdsSessionRunner.canRetryHandshake(true, false, false, 1));
        assertTrue(ModernIdsSessionRunner.canRetryHandshake(true, false, true, 12));

        HalTransportSession session = newSession();
        ModernIdsSessionRunner runner = new ModernIdsSessionRunner(session);
        runner.observedLegacySaGeneration = 7;
        runner.legacyDeferredControlGraceLogged = true;
        var ackRecordedField = ModernIdsSessionRunner.class.getDeclaredField("legacyLinkDirectorAckRecorded");
        var ackAtMsField = ModernIdsSessionRunner.class.getDeclaredField("legacyLinkDirectorAckAtMs");
        ackRecordedField.setAccessible(true);
        ackAtMsField.setAccessible(true);
        ackRecordedField.setBoolean(runner, true);
        ackAtMsField.setLong(runner, 98765L);

        runner.cleanup();

        assertEquals(0, runner.observedLegacySaGeneration);
        assertFalse(runner.legacyDeferredControlGraceLogged);
        assertFalse(ackRecordedField.getBoolean(runner));
        assertEquals(0L, ackAtMsField.getLong(runner));
    }

    @Test
    public void respondsToWatchGattDiscoveryAndReads() {
        byte[] mtuRsp = HalGattServer.handleRequest(new byte[]{0x02, (byte) 0xFB, 0x00});
        assertArrayEquals(new byte[]{0x03, (byte) 0xFB, 0x00}, mtuRsp);

        byte[] groupRsp = HalGattServer.handleRequest(
                new byte[]{0x10, 0x01, 0x00, (byte) 0xFF, (byte) 0xFF, 0x00, 0x28});
        assertNotNull(groupRsp);
        assertEquals(0x11, groupRsp[0] & 0xff);

        byte[] readName = HalGattServer.handleRequest(new byte[]{0x0A, 0x03, 0x00});
        assertArrayEquals(new byte[]{0x0B, 'i', 'P', 'h', 'o', 'n', 'e'}, readName);

        byte[] writeRsp = HalGattServer.handleRequest(new byte[]{0x12, 0x14, 0x00, 0x01, 0x00});
        assertArrayEquals(new byte[]{0x13}, writeRsp);

        byte[] indCfm = HalGattServer.handleRequest(new byte[]{0x1D, 0x08, 0x00, 0x01});
        assertArrayEquals(new byte[]{0x1E}, indCfm);
    }

    @Test
    public void ignoresUnsolicitedClientAttResponsesAndReportsErrorForUnknownRequests() {
        for (int rspOpcode : new int[]{0x01, 0x03, 0x05, 0x07, 0x09, 0x0B, 0x11, 0x13, 0x1E}) {
            assertNull(
                    "Client ATT response opcode 0x" + Integer.toHexString(rspOpcode) + " must be ignored",
                    HalGattServer.handleRequest(new byte[]{(byte) rspOpcode, 0x01, 0x00, 0x01, 0x00}));
        }

        byte[] errRsp = HalGattServer.handleRequest(new byte[]{0x16, 0x10, 0x00, 0x00, 0x00});
        assertArrayEquals(new byte[]{0x01, 0x16, 0x10, 0x00, 0x0A}, errRsp);
    }
}
