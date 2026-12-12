package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.strategy.UiPromptPort;
import dev.applewatchandroid.bridge.strategy.legacy.LegacyPairingSupport;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Phase 1 Legacy S2 operational outbound flow-control, backpressure gating,
 * and full {@link UiPromptPort.OperationalAppEnvelope} metadata forwarding in
 * {@link LegacyPairingSupport}.
 */
public final class LegacyOperationalOutboundBackpressureTest {

    @Test
    public void operationalOutboundDrainRespectsBackpressureAndPerTickCap() throws Exception {
        try (UtunFixture fx = openReadyDefaultLaneFixture()) {
            ArrayDeque<UiPromptPort.OperationalAppEnvelope> uiQueue = new ArrayDeque<>();
            for (int i = 0; i < 20; i++) {
                uiQueue.addLast(new UiPromptPort.OperationalAppEnvelope(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                        false,
                        1006,
                        false,
                        null,
                        false,
                        false,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        "UTunDelivery-Default-Default",
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        new byte[]{(byte) i, 1, 2, 3}));
            }
            UiPromptPort ui = queueUiPort(uiQueue);
            ArrayDeque<byte[]> pendingOutbound = new ArrayDeque<>();
            AtomicBoolean linkBlocked = new AtomicBoolean(false);

            // 1. txBackpressured == true -> polls zero envelopes and marks deferred.
            LegacyPairingSupport.OperationalOutboundDrainResult rTx =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, true, linkBlocked::get,
                            q -> drainAll(q, fx), events -> { }, 2000L);
            assertEquals(0, rTx.envelopesSent());
            assertTrue(rTx.deferred());
            assertFalse(rTx.linkLost());
            assertEquals(20, uiQueue.size());

            // 2. linkTransmitBlocked == true -> polls zero envelopes and marks deferred.
            linkBlocked.set(true);
            LegacyPairingSupport.OperationalOutboundDrainResult rLink =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, linkBlocked::get,
                            q -> drainAll(q, fx), events -> { }, 2010L);
            assertEquals(0, rLink.envelopesSent());
            assertTrue(rLink.deferred());
            assertEquals(20, uiQueue.size());
            linkBlocked.set(false);

            // 3. pendingOutbound.size() >= 64 -> polls zero envelopes and marks deferred.
            for (int i = 0; i < LegacyPairingSupport.OPERATIONAL_OUTBOUND_QUEUE_HIGH_WATER; i++) {
                pendingOutbound.addLast(new byte[]{0x01});
            }
            LegacyPairingSupport.OperationalOutboundDrainResult rQueue =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, linkBlocked::get,
                            q -> drainAll(q, fx), events -> { }, 2020L);
            assertEquals(0, rQueue.envelopesSent());
            assertTrue(rQueue.deferred());
            assertEquals(20, uiQueue.size());
            pendingOutbound.clear();

            // 4. Backpressure clear -> drains capped to MAX_OPERATIONAL_OUTBOUND_PER_TICK (8) per tick!
            LegacyPairingSupport.OperationalOutboundDrainResult tick1 =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, linkBlocked::get,
                            q -> drainAllAndAck(q, fx, 2030L), events -> { }, 2030L);
            assertEquals(LegacyPairingSupport.MAX_OPERATIONAL_OUTBOUND_PER_TICK, tick1.envelopesSent());
            assertTrue("Hitting 8-envelope cap must keep deferred=true for prompt 25ms follow-up", tick1.deferred());
            assertEquals(12, uiQueue.size());

            LegacyPairingSupport.OperationalOutboundDrainResult tick2 =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, linkBlocked::get,
                            q -> drainAllAndAck(q, fx, 2055L), events -> { }, 2055L);
            assertEquals(LegacyPairingSupport.MAX_OPERATIONAL_OUTBOUND_PER_TICK, tick2.envelopesSent());
            assertTrue(tick2.deferred());
            assertEquals(4, uiQueue.size());

            LegacyPairingSupport.OperationalOutboundDrainResult tick3 =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, linkBlocked::get,
                            q -> drainAllAndAck(q, fx, 2080L), events -> { }, 2080L);
            assertEquals(4, tick3.envelopesSent());
            assertFalse("Draining below cap until queue empty must clear deferred", tick3.deferred());
            assertEquals(0, uiQueue.size());
        }
    }

    @Test
    public void operationalOutboundDrainStopsMidTickWhenUtunTcpBackpressureEngagesAndResumesAfterAck() throws Exception {
        try (UtunFixture fx = openReadyDefaultLaneFixture()) {
            ArrayDeque<UiPromptPort.OperationalAppEnvelope> uiQueue = new ArrayDeque<>();
            byte[] chunk10k = new byte[10 * 1024];
            Arrays.fill(chunk10k, (byte) 0x33);
            for (int i = 0; i < 10; i++) {
                uiQueue.addLast(new UiPromptPort.OperationalAppEnvelope(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                        false,
                        1006,
                        false,
                        null,
                        false,
                        false,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        "UTunDelivery-Default-Default",
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        chunk10k));
            }
            UiPromptPort ui = queueUiPort(uiQueue);
            ArrayDeque<byte[]> pendingOutbound = new ArrayDeque<>();
            List<byte[]> inFlightWire = new ArrayList<>();

            // Drain frames onto the simulated wire WITHOUT feeding Watch TCP ACKs back ->
            // after 4 x 10 KiB envelopes (> 32 KiB), utun.hasOutboundBackpressure() stops the loop mid-tick!
            LegacyPairingSupport.OperationalOutboundDrainResult burst =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, () -> false,
                            q -> {
                                int n = 0;
                                byte[] p;
                                while ((p = q.pollFirst()) != null) {
                                    inFlightWire.add(p.clone());
                                    Arrays.fill(p, (byte) 0);
                                    n++;
                                }
                                return n;
                            },
                            events -> { },
                            2100L);
            assertTrue("Must halt well before the 8-envelope cap once TCP unacked >= 32 KiB",
                    burst.envelopesSent() > 0 && burst.envelopesSent() < LegacyPairingSupport.MAX_OPERATIONAL_OUTBOUND_PER_TICK);
            assertTrue(burst.deferred());
            assertTrue(fx.session.hasOutboundBackpressure());
            int remainingAfterBurst = uiQueue.size();
            assertEquals(10 - burst.envelopesSent(), remainingAfterBurst);

            // While still unacked, another tick must send ZERO envelopes.
            LegacyPairingSupport.OperationalOutboundDrainResult stalled =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, () -> false,
                            q -> 0, events -> { }, 2125L);
            assertEquals(0, stalled.envelopesSent());
            assertTrue(stalled.deferred());
            assertEquals(remainingAfterBurst, uiQueue.size());

            // Watch ACKs the in-flight TCP segments -> backpressure clears and draining resumes immediately!
            fx.deliverToWatchAndAck(inFlightWire, 2150L);
            assertFalse(fx.session.hasOutboundBackpressure());

            LegacyPairingSupport.OperationalOutboundDrainResult resumed =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui, fx.session, pendingOutbound, false, () -> false,
                            q -> drainAllAndAck(q, fx, 2175L), events -> { }, 2175L);
            assertEquals(remainingAfterBurst, resumed.envelopesSent());
            assertFalse(resumed.deferred());
            assertEquals(0, uiQueue.size());
        }
    }

    @Test
    public void operationalOutboundDrainForwardsFullEnvelopeMetadataAndBackwardCompatibleDefaults() throws Exception {
        // Verify 6-arg backward-compatible constructor defaults and invalid protectionClass rejection.
        try (UiPromptPort.OperationalAppEnvelope legacyEnv = new UiPromptPort.OperationalAppEnvelope(
                SoftwareUpdateCodec.TOPIC, true, 0, true, "UUID-1", new byte[]{1, 2})) {
            assertFalse(legacyEnv.isResponse());
            assertNull(legacyEnv.peerResponseIdentifier());
            assertTrue("Legacy 6-arg constructor must default wantsAppAck=true", legacyEnv.wantsAppAck());
            assertNull(legacyEnv.laneName());
            assertNull(legacyEnv.protectionClass());
        }
        assertThrows(IllegalArgumentException.class, () -> new UiPromptPort.OperationalAppEnvelope(
                IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, false, 1, true, "REQ", false, false,
                "MSG", "UTunDelivery-Default-Default", 3, new byte[0]));

        try (UtunFixture fx = openReadyDefaultLaneFixture()) {
            String reqUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            String respUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] respPayload = "proxy-reply-payload".getBytes(StandardCharsets.UTF_8);
            ArrayDeque<UiPromptPort.OperationalAppEnvelope> uiQueue = new ArrayDeque<>();
            uiQueue.addLast(new UiPromptPort.OperationalAppEnvelope(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    false,
                    2,
                    true,
                    reqUuid,
                    false,
                    false,
                    respUuid,
                    "UTunDelivery-Default-Default",
                    IdsControlChannelCrypto.PROTECTION_CLASS_C,
                    respPayload));
            ArrayDeque<byte[]> pendingOutbound = new ArrayDeque<>();
            List<byte[]> capturedWire = new ArrayList<>();

            LegacyPairingSupport.OperationalOutboundDrainResult res =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            queueUiPort(uiQueue), fx.session, pendingOutbound, false, () -> false,
                            q -> {
                                int n = 0;
                                byte[] p;
                                while ((p = q.pollFirst()) != null) {
                                    capturedWire.add(p.clone());
                                    Arrays.fill(p, (byte) 0);
                                    n++;
                                }
                                return n;
                            },
                            events -> { },
                            2200L);
            assertEquals(1, res.envelopesSent());
            assertFalse(res.deferred());

            List<IdsSocketPairCodec.Message> decoded = fx.decodeWatchDefaultFrames(capturedWire);
            assertEquals(1, decoded.size());
            IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) decoded.get(0);
            byte[] otrBody = otr.copyBody();
            assertEquals("Default lane (2<<6) | preferredProtectionClass=C(0) must encode 0x80",
                    0x80, otrBody[1] & 0xFF);
            IdsSocketPairCodec.ProtobufMessage pb = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(
                    Arrays.copyOfRange(otrBody, 8, otrBody.length));
            otr.destroy();
            assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, pb.topic);
            assertEquals(2, pb.protobufType);
            assertTrue("isResponse must be forwarded as true", pb.response);
            assertEquals(respUuid, pb.messageUuid);
            assertEquals(reqUuid, pb.peerResponseIdentifier);
            assertEquals(0, pb.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK);
            assertEquals(0, pb.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
            assertArrayEquals(respPayload, pb.payload);
            pb.destroy();
        }
    }

    @Test
    public void operationalOutboundDrainStopsMidTickWhenHeadOfLineErtmFrameCannotBeSent() throws Exception {
        try (UtunFixture fx = openReadyDefaultLaneFixture()) {
            ArrayDeque<UiPromptPort.OperationalAppEnvelope> uiQueue = new ArrayDeque<>();
            for (int i = 0; i < 5; i++) {
                uiQueue.addLast(new UiPromptPort.OperationalAppEnvelope(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                        false,
                        1006,
                        false,
                        null,
                        false,
                        false,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        "UTunDelivery-Default-Default",
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        new byte[]{(byte) i, 1, 2, 3}));
            }
            UiPromptPort ui = queueUiPort(uiQueue);
            ArrayDeque<byte[]> pendingOutbound = new ArrayDeque<>();
            AtomicBoolean ertmAcceptsHeadFrame = new AtomicBoolean(false);

            // Simulate ERTM where link.isTransmitBlocked() is still false, yet the queued head-of-line
            // frame cannot be sent (matching LegacyPairingSupport's mid-tick head-of-line predicate).
            LegacyPairingSupport.OperationalOutboundDrainResult res =
                    LegacyPairingSupport.drainOperationalOutboundTick(
                            ui,
                            fx.session,
                            pendingOutbound,
                            false,
                            () -> !pendingOutbound.isEmpty() && !ertmAcceptsHeadFrame.get(),
                            q -> ertmAcceptsHeadFrame.get() ? drainAllAndAck(q, fx, 2300L) : 0,
                            events -> { },
                            2300L);

            assertEquals("Must stop immediately after 1st envelope leaves an unsent head frame",
                    1, res.envelopesSent());
            assertEquals(0, res.framesDrained());
            assertTrue("Must mark deferred when head-of-line ERTM frame cannot be sent", res.deferred());
            assertFalse(res.linkLost());
            assertFalse("Head frame must remain buffered in pendingOutbound", pendingOutbound.isEmpty());
            assertEquals("Remaining 4 envelopes must stay queued in UI port", 4, uiQueue.size());
        }
    }

    private static int drainAll(ArrayDeque<byte[]> queue, UtunFixture fx) {
        int n = 0;
        byte[] p;
        while ((p = queue.pollFirst()) != null) {
            Arrays.fill(p, (byte) 0);
            n++;
        }
        return n;
    }

    private static int drainAllAndAck(ArrayDeque<byte[]> queue, UtunFixture fx, long nowMs) {
        List<byte[]> sent = new ArrayList<>();
        byte[] p;
        while ((p = queue.pollFirst()) != null) {
            sent.add(p.clone());
            Arrays.fill(p, (byte) 0);
        }
        fx.deliverToWatchAndAck(sent, nowMs);
        return sent.size();
    }

    private static UiPromptPort queueUiPort(ArrayDeque<UiPromptPort.OperationalAppEnvelope> queue) {
        return new UiPromptPort() {
            @Override
            public char[] awaitSixDigitPin(long timeoutMs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void log(String message) {
            }

            @Override
            public OperationalAppEnvelope pollOperationalOutboundMessage() {
                return queue.pollFirst();
            }
        };
    }

    private static final class UtunFixture implements AutoCloseable {
        final IdsUtunSession session;
        final Ipv6TcpStream watchControl;
        final Ipv6TcpStream watchDefault;
        final IdsControlChannelCodec.StreamDecoder watchCtrlDec;
        final IdsSocketPairCodec.StreamDecoder watchDefaultDec;

        UtunFixture(
                IdsUtunSession session,
                Ipv6TcpStream watchControl,
                Ipv6TcpStream watchDefault,
                IdsControlChannelCodec.StreamDecoder watchCtrlDec,
                IdsSocketPairCodec.StreamDecoder watchDefaultDec) {
            this.session = session;
            this.watchControl = watchControl;
            this.watchDefault = watchDefault;
            this.watchCtrlDec = watchCtrlDec;
            this.watchDefaultDec = watchDefaultDec;
        }

        void deliverToWatchAndAck(List<byte[]> wirePackets, long nowMs) {
            List<byte[]> acks = new ArrayList<>();
            for (byte[] utunPkt : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.destinationPort == 4800) {
                        try (Ipv6TcpStream.InboundResult res = watchDefault.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] out : res.outboundPackets()) {
                                acks.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(out));
                            }
                            for (byte[] chunk : res.deliveredBytes()) {
                                for (IdsSocketPairCodec.Message m : watchDefaultDec.push(chunk)) {
                                    m.destroy();
                                }
                            }
                        }
                    }
                }
            }
            for (byte[] ack : acks) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, nowMs)) { }
            }
        }

        List<IdsSocketPairCodec.Message> decodeWatchDefaultFrames(List<byte[]> wirePackets) {
            List<IdsSocketPairCodec.Message> out = new ArrayList<>();
            for (byte[] utunPkt : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.destinationPort == 4800) {
                        try (Ipv6TcpStream.InboundResult res = watchDefault.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] chunk : res.deliveredBytes()) {
                                out.addAll(watchDefaultDec.push(chunk));
                            }
                        }
                    }
                }
            }
            return out;
        }

        @Override
        public void close() {
            watchDefaultDec.close();
            watchCtrlDec.close();
            watchDefault.close();
            watchControl.close();
            session.close();
        }
    }

    private static UtunFixture openReadyDefaultLaneFixture() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
        Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 15000L);
        Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4800, 1025, 16000L);
        IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
        IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();

        byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
        List<byte[]> synAck;
        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
            synAck = s.outboundPayloads();
        }
        for (byte[] utunPkt : synAck) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt);
                 Ipv6TcpStream.InboundResult res = watchControl.accept(pkt.syntheticIpv6Packet())) {
                for (byte[] ack : res.outboundPackets()) {
                    session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ack), 1060L).close();
                }
            }
        }

        IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
        byte[] helloFramed = IdsControlChannelCodec.encodeFramed(watchHello);
        watchHello.destroy();
        IdsControlChannelCodec.SetupChannelMessage setupDefault = new IdsControlChannelCodec.SetupChannelMessage(
                IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                IdsControlChannelCodec.PROTOCOL_TCP,
                4800, 0, UUID.randomUUID().toString(), null,
                "localdelivery", "localdelivery", "UTunDelivery-Default-Default", null);
        byte[] setupFramed = IdsControlChannelCodec.encodeFramed(setupDefault);
        setupDefault.destroy();
        ByteArrayOutputStream ctrlInit = new ByteArrayOutputStream();
        ctrlInit.write(helloFramed);
        ctrlInit.write(setupFramed);
        for (byte[] seg : watchControl.send(ctrlInit.toByteArray())) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                for (byte[] utunPkt : s.outboundPayloads()) {
                    try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                        if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024) {
                            try (Ipv6TcpStream.InboundResult res = watchControl.accept(pkt.syntheticIpv6Packet())) {
                                for (byte[] b : res.deliveredBytes()) {
                                    for (IdsControlChannelCodec.Message m : watchCtrlDec.push(b)) {
                                        m.destroy();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Establish TCP and SocketPair Handshake on UTunDelivery-Default-Default (4800 <-> 1025)
        byte[] dataSyn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchDefault.startActiveOpen());
        List<byte[]> dataSynAck;
        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(dataSyn, 1150L)) {
            dataSynAck = s.outboundPayloads();
        }
        List<byte[]> phoneHandshakePkts = new ArrayList<>();
        for (byte[] utunPkt : dataSynAck) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt);
                 Ipv6TcpStream.InboundResult res = watchDefault.accept(pkt.syntheticIpv6Packet())) {
                for (byte[] ack : res.outboundPackets()) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ack), 1160L)) {
                        phoneHandshakePkts.addAll(s.outboundPayloads());
                    }
                }
            }
        }
        byte[] watchHs = IdsSocketPairCodec.encodeHandshake(4L);
        for (byte[] seg : watchDefault.send(watchHs)) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                phoneHandshakePkts.addAll(s.outboundPayloads());
            }
        }
        UtunFixture fx = new UtunFixture(session, watchControl, watchDefault, watchCtrlDec, watchDefaultDec);
        fx.deliverToWatchAndAck(phoneHandshakePkts, 1180L);
        assertEquals(1, session.readyDataLaneCount());
        assertFalse(session.hasOutboundBackpressure());
        return fx;
    }
}
