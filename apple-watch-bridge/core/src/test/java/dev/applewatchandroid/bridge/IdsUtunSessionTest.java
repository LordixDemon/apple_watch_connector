package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end offline tests simulating a watchOS 3–5 Apple Watch Series 3 speaking the real
 * {@code IDSUTunController} protocol over {@code IDSBTLink} ({@code 0x20} TCP {@code 1024 <-> 1024},
 * {@code Hello}, {@code SetupChannel}, {@code IDSSocketPair}, NanoRegistry Class-D &amp; Class-C).
 */
public final class IdsUtunSessionTest {

    @Test
    public void fullWatchOs4Series3ControlSetupAndNanoRegistryFlowOverUtunTcp() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        UUID phoneIdsUuid = UUID.randomUUID();

        try (IdsUtunSession session = IdsUtunSession.create(rng, phoneIdsUuid, phoneBtAddr, false, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 5000L);
             IdsControlChannelCodec.StreamDecoder watchControlDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            // 1. Watch sends an IDSLinkManager LMCommand (0x41) before TCP SYN -> ignored cleanly!
            try (IdsUtunSession.StepResult lmStep = session.acceptIdsBtLinkPayload(new byte[]{0x41, 0x00, 0x01, 0x02}, 1050L)) {
                assertTrue(lmStep.outboundPayloads().isEmpty());
                assertEquals(1, lmStep.events().size());
                assertEquals(IdsUtunSession.EventKind.LM_COMMAND_IGNORED, lmStep.events().get(0).kind());
            }

            // 2. Watch initiates TCP SYN 1024 -> 1024 over UTun (0x20 header + zero-IPv6 tcp6checksum).
            byte[] watchSynWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> phoneReplies;
            try (IdsUtunSession.StepResult synStep = session.acceptIdsBtLinkPayload(watchSynWire, 1100L)) {
                phoneReplies = synStep.outboundPayloads();
                assertEquals(1, phoneReplies.size());
                assertTrue(synStep.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_SYN_ACCEPTED));
            }

            // Watch receives Phone SYN+ACK -> sends ACK -> Control TCP ESTABLISHED.
            List<byte[]> watchToPhone = feedWireToPeerTcp(watchControl, phoneReplies);
            assertEquals(Ipv6TcpStream.State.ESTABLISHED, watchControl.state());
            for (byte[] pkt : watchToPhone) {
                try (IdsUtunSession.StepResult ackStep = session.acceptIdsBtLinkPayload(pkt, 1120L)) {
                    assertTrue(ackStep.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_ESTABLISHED));
                }
            }
            assertTrue(session.controlTcpEstablished());

            // 3. Watch sends minimal watchOS 4.3.1 Hello (TLVs 3/4/5 omitted) over TCP 1024.
            byte[] watchHelloPayload = buildMinimalWatchOsHello("4.3.1", "15T567", "Watch3,1", 6);
            byte[] watchHelloFrame = frameControlPayload(watchHelloPayload);
            List<byte[]> helloOut = new ArrayList<>();
            for (byte[] ipv6Seg : watchControl.send(watchHelloFrame)) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6Seg), 1150L)) {
                    helloOut.addAll(step.outboundPayloads());
                }
            }

            assertNotNull(session.peerHello());
            assertEquals("Watch3,1", session.observedWatchProductType());
            assertEquals("15T567", session.observedWatchBuildVersion());
            assertTrue("Phone must send peer-compatible local Hello immediately", session.localHelloSent());

            // Watch decodes Phone's Hello and verifies compatibility range spans Watch's pairingProto=6!
            List<IdsControlChannelCodec.Message> watchRxControl = new ArrayList<>();
            feedWireAndDecodeControl(watchControl, watchControlDecoder, helloOut, watchRxControl);
            IdsControlChannelCodec.HelloMessage phoneHello = watchRxControl.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.HelloMessage)
                    .map(m -> (IdsControlChannelCodec.HelloMessage) m)
                    .findFirst()
                    .orElse(null);
            assertNotNull("Watch must receive Phone Hello", phoneHello);
            assertEquals("1", phoneHello.controlChannelVersion);
            assertEquals("11.4.1", phoneHello.productVersion);
            assertTrue(phoneHello.minCompatibilityVersion <= 6 && phoneHello.maxCompatibilityVersion >= 6);
            watchRxControl.forEach(IdsControlChannelCodec.Message::destroy);
            watchRxControl.clear();

            // 4. Watch sends SetupChannel (0x02) for Urgent-D (port 4100) and Urgent-C (port 4101).
            String watchGuidD = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            String watchGuidC = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            IdsControlChannelCodec.SetupChannelMessage setupD = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4100, 0, watchGuidD, null,
                    "localdelivery", "localdelivery", "UTunDelivery-Default-Urgent-D", null);
            IdsControlChannelCodec.SetupChannelMessage setupC = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4101, 0, watchGuidC, null,
                    "localdelivery", "localdelivery", "UTunDelivery-Default-Urgent-C", null);
            List<byte[]> setupRepliesWire = new ArrayList<>();
            for (IdsControlChannelCodec.SetupChannelMessage req : List.of(setupD, setupC)) {
                byte[] framed = IdsControlChannelCodec.encodeFramed(req);
                for (byte[] ipv6Seg : watchControl.send(framed)) {
                    try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6Seg), 1200L)) {
                        setupRepliesWire.addAll(step.outboundPayloads());
                    }
                }
                req.destroy();
            }

            feedWireAndDecodeControl(watchControl, watchControlDecoder, setupRepliesWire, watchRxControl);
            List<IdsControlChannelCodec.SetupChannelMessage> setupReplies = watchRxControl.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.SetupChannelMessage)
                    .map(m -> (IdsControlChannelCodec.SetupChannelMessage) m)
                    .toList();
            assertEquals("Phone must reply to both Class-D and Class-C SetupChannel", 2, setupReplies.size());
            IdsControlChannelCodec.SetupChannelMessage replyD = setupReplies.get(0);
            IdsControlChannelCodec.SetupChannelMessage replyC = setupReplies.get(1);
            assertEquals(4100, replyD.remotePort);
            assertEquals(watchGuidD, replyD.forLocalGuid);
            assertEquals(4101, replyC.remotePort);
            assertEquals(watchGuidC, replyC.forLocalGuid);

            // 5. Watch connects Data TCP for Class-D and exchanges IDSSocketPair Handshake + PingResponse!
            try (Ipv6TcpStream watchDataD = Ipv6TcpStream.active(zero, zero, 4100, replyD.localPort, 9000L);
                 Ipv6TcpStream watchDataC = Ipv6TcpStream.active(zero, zero, 4101, replyC.localPort, 12000L);
                 IdsSocketPairCodec.StreamDecoder watchSpD = new IdsSocketPairCodec.StreamDecoder();
                 IdsSocketPairCodec.StreamDecoder watchSpC = new IdsSocketPairCodec.StreamDecoder()) {

                // Connect Class-D TCP
                List<byte[]> dOut = establishDataTcpAndSendWatchHandshake(session, watchDataD, 1250L);
                List<IdsSocketPairCodec.Message> dRx = decodeSocketPairFromWire(watchDataD, watchSpD, dOut);
                assertTrue("Phone must send IDSSocketPair Handshake on Class-D",
                        dRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.HandshakeMessage));
                IdsSocketPairCodec.ProtobufMessage phonePing = dRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .filter(pb -> pb.protobufType == NanoRegistryClassDCodec.TYPE_PING && !pb.response)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must start NanoRegistry Class-D Ping probe!", phonePing);
                assertTrue(session.classDReady());
                assertEquals("QUEUED", session.reachabilityProbeStatus());

                // Watch sends ACK + PingResponse
                byte[] pingAck = IdsSocketPairCodec.encodeAck(phonePing.sequence, false);
                NanoRegistryClassDCodec.PingResponse pong = new NanoRegistryClassDCodec.PingResponse(700_000_000.0, null);
                IdsSocketPairCodec.ProtobufMessage pongEnv = NanoRegistryClassDCodec.envelope(
                        1L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, phonePing.messageUuid,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryClassDCodec.SERVICE, pong, null);
                byte[] pongWire = IdsSocketPairCodec.encodeProtobuf(pongEnv);
                for (byte[] raw : List.of(pingAck, pongWire)) {
                    for (byte[] seg : watchDataD.send(raw)) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                            // processed
                        }
                    }
                }
                assertEquals("NanoRegistry reachability probe must reach REPLIED!",
                        "REPLIED", session.reachabilityProbeStatus());
                pongEnv.destroy();
                pong.destroy();
                dRx.forEach(IdsSocketPairCodec.Message::destroy);

                // Connect Class-C TCP -> Phone sends PropertyRequest + Phone PropertiesChanged snapshot!
                List<byte[]> cOut = establishDataTcpAndSendWatchHandshake(session, watchDataC, 1350L);
                List<IdsSocketPairCodec.Message> cRx = decodeSocketPairFromWire(watchDataC, watchSpC, cOut);
                assertTrue(session.classCReady());
                assertTrue("Phone must send Class-C PropertyRequest",
                        cRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && !pb.response));
                assertTrue("Phone must send Class-C Phone PropertiesChanged full snapshot",
                        cRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED));

                // Watch sends its PropertiesChanged snapshot -> Phone extracts productType + sends CONFIGURE!
                NanoRegistryPropertyCodec.PropertiesChanged watchSnap = new NanoRegistryPropertyCodec.PropertiesChanged(
                        true,
                        List.of(
                                new NanoRegistryPropertyCodec.Property("productType",
                                        NanoRegistryPropertyCodec.PropertyValue.string("Watch3,3")),
                                new NanoRegistryPropertyCodec.Property("systemBuildVersion",
                                        NanoRegistryPropertyCodec.PropertyValue.string("15R654"))),
                        700_000_001.0);
                IdsSocketPairCodec.ProtobufMessage watchSnapEnv = NanoRegistryPropertyCodec.envelope(
                        2L, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchSnap, null);
                List<byte[]> afterWatchSnapOut = new ArrayList<>();
                for (byte[] seg : watchDataC.send(IdsSocketPairCodec.encodeProtobuf(watchSnapEnv))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                        afterWatchSnapOut.addAll(s.outboundPayloads());
                    }
                }
                assertTrue(session.watchPropertiesReceived());
                assertEquals("Watch3,3", session.observedWatchProductType());
                assertEquals("15R654", session.observedWatchBuildVersion());
                watchSnapEnv.destroy();
                watchSnap.destroy();
                cRx.forEach(IdsSocketPairCodec.Message::destroy);
            }
            watchRxControl.forEach(IdsControlChannelCodec.Message::destroy);
        }
    }

    @Test
    public void activeOpenTimerSendsControlSynAndHandlesSimultaneousOpen() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 7777L)) {
            // Before 350ms: waits passively
            try (IdsUtunSession.StepResult early = session.pollTimers(1200L)) {
                assertTrue(early.outboundPayloads().isEmpty());
            }
            // At 1400ms: Phone sends active SYN 1024->1024
            List<byte[]> phoneSyn;
            try (IdsUtunSession.StepResult kick = session.pollTimers(1400L)) {
                phoneSyn = kick.outboundPayloads();
                assertEquals(1, phoneSyn.size());
                assertTrue(kick.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_SYN_SENT));
            }
            // Simultaneous open: Watch ALSO sends SYN 1024->1024 before seeing Phone's SYN!
            byte[] watchSyn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult sim = session.acceptIdsBtLinkPayload(watchSyn, 1410L)) {
                phoneSynAck = sim.outboundPayloads();
                assertEquals(1, phoneSynAck.size());
            }
            // Watch receives Phone's SYN then Phone's SYN+ACK -> Watch transitions to ESTABLISHED and replies SYN+ACK / ACK
            List<byte[]> watchReplies = new ArrayList<>();
            watchReplies.addAll(feedWireToPeerTcp(watchControl, phoneSyn));
            watchReplies.addAll(feedWireToPeerTcp(watchControl, phoneSynAck));
            assertEquals(Ipv6TcpStream.State.ESTABLISHED, watchControl.state());
            for (byte[] w : watchReplies) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(w, 1430L)) {
                    // complete handshake
                }
            }
            assertTrue("Simultaneous open on 1024<->1024 must establish!", session.controlTcpEstablished());
        }
    }

    @Test
    public void controlSynRetriesSurviveRepeatedInitialResetsUpToEightAttempts() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        long now = 1_000L;
        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, now)) {
            // Simulate Series 3 identityservicesd sending TCP RST to the first 5 SYNs while booting.
            for (int attempt = 1; attempt <= 5; attempt++) {
                now += 1_500L;
                List<byte[]> synOut;
                try (IdsUtunSession.StepResult kick = session.pollTimers(now)) {
                    synOut = kick.outboundPayloads();
                    assertEquals("Expected active SYN on attempt " + attempt, 1, synOut.size());
                }
                try (IdsUtunPacketCodec.DecodedPacket synPkt = IdsUtunPacketCodec.decode(synOut.get(0))) {
                    assertEquals(IdsUtunPacketCodec.Kind.TCP, synPkt.kind);
                    byte[] ipv6 = synPkt.syntheticIpv6Packet();
                    long synSeq = ((ipv6[44] & 0xFFL) << 24)
                            | ((ipv6[45] & 0xFFL) << 16)
                            | ((ipv6[46] & 0xFFL) << 8)
                            | (ipv6[47] & 0xFFL);
                    // Watch replies RST+ACK matching our SYN seq+1
                    byte[] rst = new byte[1 + 20];
                    rst[0] = IdsUtunPacketCodec.HEADER_TCP_UNCOMPRESSED;
                    rst[1] = 0x04; rst[2] = 0x00; // src=1024
                    rst[3] = 0x04; rst[4] = 0x00; // dst=1024
                    long ack = (synSeq + 1L) & 0xFFFF_FFFFL;
                    rst[9] = (byte) ((ack >>> 24) & 0xFF);
                    rst[10] = (byte) ((ack >>> 16) & 0xFF);
                    rst[11] = (byte) ((ack >>> 8) & 0xFF);
                    rst[12] = (byte) (ack & 0xFF);
                    rst[13] = 0x50;
                    rst[14] = 0x14; // RST|ACK
                    int csum = IdsUtunPacketCodec.computeTcp6ZeroPseudoChecksum(rst, 1, 20);
                    rst[17] = (byte) ((csum >>> 8) & 0xFF);
                    rst[18] = (byte) (csum & 0xFF);
                    now += 50L;
                    try (IdsUtunSession.StepResult resetStep = session.acceptIdsBtLinkPayload(rst, now)) {
                        assertTrue(resetStep.events().stream()
                                .anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_RESET));
                    }
                }
            }
            // 6th attempt succeeds when identityservicesd finally starts listening on 1024!
            now += 1_500L;
            List<byte[]> sixthSyn;
            try (IdsUtunSession.StepResult kick6 = session.pollTimers(now)) {
                sixthSyn = kick6.outboundPayloads();
                assertEquals("6th active SYN retry must still fire (MAX_CONTROL_SYN_RETRIES=8)", 1, sixthSyn.size());
            }
            try (IdsUtunPacketCodec.DecodedPacket syn6 = IdsUtunPacketCodec.decode(sixthSyn.get(0));
                 Ipv6TcpStream.PassiveOpen watchPassive =
                         Ipv6TcpStream.acceptPassive(syn6.syntheticIpv6Packet(), zero, zero, 9999L)) {
                byte[] watchSynAck = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchPassive.synAcknowledgement());
                try (IdsUtunSession.StepResult established = session.acceptIdsBtLinkPayload(watchSynAck, now + 20L)) {
                    assertTrue(established.events().stream()
                            .anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_ESTABLISHED));
                }
                assertTrue("Control TCP 1024 must establish on 6th retry after initial RSTs",
                        session.controlTcpEstablished());
            }
        }
    }

    @Test
    public void toleratesBareLegacyHelloFrameWithoutMisclassifyingAsUtun() {
        try (IdsUtunSession session = IdsUtunSession.create(new SecureRandom(), UUID.randomUUID(), null, false, 1000L)) {
            byte[] bare = buildMinimalWatchOsHello("2.2", "13V420", "Watch1,2", 2);
            try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(bare, 1050L)) {
                assertTrue(step.outboundPayloads().isEmpty());
                assertTrue(session.bareLegacyHelloOnly());
                assertFalse(session.sawUtunFraming());
                assertNotNull(session.peerHello());
                assertEquals("2.2", session.peerHello().productVersion);
                assertEquals("Watch1,2", session.observedWatchProductType());
            }
        }
    }

    private static List<byte[]> establishDataTcpAndSendWatchHandshake(
            IdsUtunSession session, Ipv6TcpStream watchData, long nowMs) {
        byte[] synWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchData.startActiveOpen());
        List<byte[]> phoneSynAck;
        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(synWire, nowMs)) {
            phoneSynAck = s.outboundPayloads();
        }
        List<byte[]> watchAck = feedWireToPeerTcp(watchData, phoneSynAck);
        List<byte[]> out = new ArrayList<>();
        for (byte[] p : watchAck) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, nowMs + 10)) {
                out.addAll(s.outboundPayloads());
            }
        }
        byte[] watchHs = IdsSocketPairCodec.encodeHandshake(1L);
        for (byte[] seg : watchData.send(watchHs)) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 20)) {
                out.addAll(s.outboundPayloads());
            }
        }
        return out;
    }

    private static List<byte[]> feedWireToPeerTcp(Ipv6TcpStream peer, List<byte[]> wirePackets) {
        List<byte[]> replies = new ArrayList<>();
        for (byte[] wire : wirePackets) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                assertEquals(IdsUtunPacketCodec.Kind.TCP, pkt.kind);
                assertTrue(pkt.checksumValid);
                try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                    for (byte[] ipv6 : res.outboundPackets()) {
                        replies.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6));
                    }
                }
            }
        }
        return replies;
    }

    private static void feedWireAndDecodeControl(
            Ipv6TcpStream peer,
            IdsControlChannelCodec.StreamDecoder decoder,
            List<byte[]> wirePackets,
            List<IdsControlChannelCodec.Message> outMessages) {
        for (byte[] wire : wirePackets) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                assertEquals(IdsUtunPacketCodec.Kind.TCP, pkt.kind);
                assertTrue(pkt.checksumValid);
                try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                    for (byte[] chunk : res.deliveredBytes()) {
                        outMessages.addAll(decoder.push(chunk));
                    }
                }
            }
        }
    }

    private static List<IdsSocketPairCodec.Message> decodeSocketPairFromWire(
            Ipv6TcpStream peer,
            IdsSocketPairCodec.StreamDecoder decoder,
            List<byte[]> wirePackets) {
        List<IdsSocketPairCodec.Message> messages = new ArrayList<>();
        for (byte[] wire : wirePackets) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                if (pkt.kind != IdsUtunPacketCodec.Kind.TCP) {
                    continue;
                }
                if (pkt.destinationPort != peer.remotePort() && pkt.sourcePort != peer.remotePort()) {
                    continue;
                }
                try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                    for (byte[] chunk : res.deliveredBytes()) {
                        messages.addAll(decoder.push(chunk));
                    }
                }
            }
        }
        return messages;
    }

    private static byte[] frameControlPayload(byte[] payload) {
        byte[] framed = new byte[2 + payload.length];
        framed[0] = (byte) ((payload.length >>> 8) & 0xFF);
        framed[1] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, framed, 2, payload.length);
        return framed;
    }

    private static byte[] buildMinimalWatchOsHello(
            String productVersion, String buildVersion, String model, int pairingProto) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(IdsControlChannelCodec.TYPE_HELLO);
        writeU16String(out, "1");
        writeU16String(out, "Watch OS");
        writeU16String(out, productVersion);
        writeU16String(out, buildVersion);
        writeU16String(out, model);
        out.write(0); out.write(0); out.write(0); out.write(pairingProto);
        out.write(0); out.write(0); out.write(4); out.write(0); out.write(0); out.write(0); out.write(1);
        out.write(1); out.write(0); out.write(4); out.write(0); out.write(0); out.write(0); out.write(pairingProto);
        UUID inst = UUID.randomUUID();
        out.write(2); out.write(0); out.write(16);
        long msb = inst.getMostSignificantBits();
        long lsb = inst.getLeastSignificantBits();
        for (int i = 56; i >= 0; i -= 8) out.write((int) (msb >>> i));
        for (int i = 56; i >= 0; i -= 8) out.write((int) (lsb >>> i));
        return out.toByteArray();
    }

    private static void writeU16String(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.writeBytes(b);
    }
}
