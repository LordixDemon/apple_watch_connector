package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

public final class TcpRetransmitTimerTest {
    @Test public void freshSegmentIsNotRetransmittedBeforeOneRto() {
        var timer = new TcpRetransmitTimer();
        timer.observe(10_000, 741, 7);
        // The fixed 1 s pass could re-send this request 54 ms after the original.
        assertFalse(timer.due(10_054));
        assertFalse(timer.due(10_999));
        assertTrue(timer.due(11_000));
    }

    @Test public void acknowledgedDataDisarms() {
        var timer = new TcpRetransmitTimer();
        timer.observe(0, 741, 1);
        timer.observe(200, 0, 2);
        assertFalse(timer.due(5_000));
        timer.observe(5_000, 741, 2);
        assertFalse(timer.due(5_500));
        assertTrue(timer.due(6_000));
    }

    @Test public void requestSentAfterAnUnobservedAcknowledgementIsTreatedAsNew() {
        // The loop may not run between the Watch's ACK and the next 5 s request: same byte count,
        // but SND.UNA advanced, so the deadline restarts.
        var timer = new TcpRetransmitTimer();
        timer.observe(0, 741, 100);
        timer.observe(4_900, 741, 841);
        assertFalse(timer.due(5_000));
        assertTrue(timer.due(5_900));
    }

    @Test public void newDataBehindOlderBytesKeepsTheOldDeadline() {
        var timer = new TcpRetransmitTimer();
        timer.observe(0, 741, 5);
        timer.observe(800, 1577, 5);
        assertTrue(timer.due(1_000));
    }

    @Test public void silentPeerBacksOffToTheCapAndProgressResets() {
        var timer = new TcpRetransmitTimer();
        timer.observe(0, 741, 9);
        assertTrue(timer.due(1_000));
        timer.retransmitted(1_000);
        timer.observe(1_000, 741, 9);
        assertFalse(timer.due(2_500));
        assertTrue(timer.due(3_000));
        timer.retransmitted(3_000);
        assertTrue(timer.due(7_000));
        timer.retransmitted(7_000);
        assertEquals(TcpRetransmitTimer.MAX_RTO_MS, timer.rtoMs());
        assertFalse(timer.due(10_999));
        assertTrue(timer.due(11_000));
        timer.observe(11_100, 100, 650);
        assertEquals(TcpRetransmitTimer.INITIAL_RTO_MS, timer.rtoMs());
        assertFalse(timer.due(12_000));
        assertTrue(timer.due(12_100));
    }

    @Test public void routerProgressTokenMovesWhenTheWatchAcknowledges() {
        byte[] phone = new byte[16], watch = new byte[16];
        phone[15] = 1; watch[15] = 2;
        try (var sender = Ipv6TcpStream.passiveEstablished(phone, watch, 61314, 50281, 1000, 7000);
             var receiver = Ipv6TcpStream.passiveEstablished(watch, phone, 50281, 61314, 7000, 1000)) {
            long before = sender.sendUnacknowledged();
            for (byte[] packet : sender.send(new byte[741])) {
                try (var delivered = receiver.accept(packet)) {
                    for (byte[] ack : delivered.outboundPackets()) try (var ignored = sender.accept(ack)) { }
                }
            }
            assertNotEquals(before, sender.sendUnacknowledged());
            assertEquals(0L, sender.unacknowledgedSendBytes());
        }
    }
}
