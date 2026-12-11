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

    @Test public void activeFlowCannotStarveRetransmitTimerOfStalledPeerFlow() {
        byte[] phoneD = new byte[16], watchD = new byte[16], phoneC = new byte[16], watchC = new byte[16];
        phoneD[0] = (byte) 0xfd; phoneD[15] = 1;
        watchD[0] = (byte) 0xfd; watchD[15] = 2;
        phoneC[0] = (byte) 0xfd; phoneC[15] = 3;
        watchC[0] = (byte) 0xfd; watchC[15] = 4;
        var random = new java.security.SecureRandom();
        try (var phone = new IdsIpv6TcpRouter(random, phoneD, watchD, phoneC, watchC);
             var watch = new IdsIpv6TcpRouter(random, watchD, phoneD, watchC, phoneC)) {
            watch.listen(OrdinaryIkeAuth.DataClass.CLASS_C, 61314);
            watch.listen(OrdinaryIkeAuth.DataClass.CLASS_D, 61314);
            long stalledId = establishFlow(phone, watch, OrdinaryIkeAuth.DataClass.CLASS_C, 50001, 61314);
            long activeId = establishFlow(phone, watch, OrdinaryIkeAuth.DataClass.CLASS_D, 50002, 61314);

            // Send unacknowledged data on stalledId at t=0 (drop packets in transit).
            try (var ignored = phone.send(stalledId, new byte[200])) { }
            phone.observeRetransmitTimers(0L);
            long initialToken = phone.acknowledgementProgress();

            // Exchange acknowledged traffic on activeId at t=300, 600, 900 (advancing SND.UNA each time).
            for (long t : new long[]{300L, 600L, 900L}) {
                try (var sent = phone.send(activeId, new byte[40])) {
                    for (byte[] pkt : sent.packets()) {
                        try (var rx = watch.accept(OrdinaryIkeAuth.DataClass.CLASS_D, pkt)) {
                            for (byte[] ack : rx.outboundPackets()) {
                                try (var ignored = phone.accept(OrdinaryIkeAuth.DataClass.CLASS_D, ack)) { }
                            }
                        }
                    }
                }
                assertTrue(phone.retransmitDueOutstanding(t).isEmpty());
            }
            assertNotEquals(initialToken, phone.acknowledgementProgress());

            // At t=1000ms, stalledId has waited a full RTO and MUST retransmit its CLASS_C segment
            // despite activeId advancing SND.UNA repeatedly during the same second.
            var due = phone.retransmitDueOutstanding(1_000L);
            try {
                assertEquals(1, due.size());
                assertEquals(OrdinaryIkeAuth.DataClass.CLASS_C, due.get(0).dataClass);
            } finally {
                for (var batch : due) batch.close();
            }
        }
    }

    private static long establishFlow(
            IdsIpv6TcpRouter phone, IdsIpv6TcpRouter watch,
            OrdinaryIkeAuth.DataClass dataClass, int localPort, int remotePort) {
        try (var open = phone.openActive(dataClass, localPort, remotePort, new byte[0]);
             var atWatch = watch.accept(dataClass, open.packet());
             var atPhone = phone.accept(dataClass, atWatch.outboundPackets().get(0));
             var finalAtWatch = watch.accept(dataClass, atPhone.outboundPackets().get(0))) {
            return open.connectionId;
        }
    }
}
