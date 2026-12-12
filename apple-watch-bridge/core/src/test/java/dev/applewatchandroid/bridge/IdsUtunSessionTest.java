package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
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
    public void watchOs6Series3UnsuffixedLanesSharedPort1025CloseChannelAndNanoRegistry() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), phoneBtAddr, false, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 5000L);
             IdsControlChannelCodec.StreamDecoder watchControlDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            // 1. Establish control TCP 1024 <-> 1024
            byte[] synWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(synWire, 1050L)) {
                phoneSynAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, phoneSynAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            assertTrue(session.controlTcpEstablished());

            // 2. Watch3,3 running watchOS 6.1 (17S84) sends Hello -> Phone must answer iOS 13.7 (17H35)!
            byte[] watchHello = buildMinimalWatchOsHello("6.1", "17S84", "Watch3,3", 11);
            List<byte[]> helloReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    helloReplies.addAll(step.outboundPayloads());
                }
            }
            List<IdsControlChannelCodec.Message> ctrlRx = new ArrayList<>();
            feedWireAndDecodeControl(watchControl, watchControlDecoder, helloReplies, ctrlRx);
            IdsControlChannelCodec.HelloMessage phoneHello = ctrlRx.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.HelloMessage)
                    .map(m -> (IdsControlChannelCodec.HelloMessage) m)
                    .findFirst()
                    .orElse(null);
            assertNotNull(phoneHello);
            assertEquals("watchOS 6.1 must receive compatible iOS 13.7 Hello", "13.7", phoneHello.productVersion);
            assertEquals("17H35", phoneHello.productBuildVersion);
            assertEquals("iPhone11,8", phoneHello.model);
            ctrlRx.forEach(IdsControlChannelCodec.Message::destroy);
            ctrlRx.clear();

            // 3. Watch opens 3 UNSUFFIXED non-IPsec lanes where Urgent (24580->1025) AND Sync (24582->1025)
            // share localPort 1025 (exact Series 3 watchOS 6.1 wire pattern from Issue #24!).
            String guidUrgent = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            String guidDefault = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            String guidSync1 = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            IdsControlChannelCodec.SetupChannelMessage reqUrgent = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    24580, 0, guidUrgent, null, "localdelivery", "localdelivery", "UTunDelivery-Default-Urgent", null);
            IdsControlChannelCodec.SetupChannelMessage reqDefault = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    24581, 0, guidDefault, null, "localdelivery", "localdelivery", "UTunDelivery-Default-Default", null);
            IdsControlChannelCodec.SetupChannelMessage reqSync1 = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    24582, 1025, guidSync1, null, "localdelivery", "localdelivery", "UTunDelivery-Default-Sync", null);

            List<byte[]> setupWire = new ArrayList<>();
            for (IdsControlChannelCodec.SetupChannelMessage req : List.of(reqUrgent, reqDefault, reqSync1)) {
                for (byte[] seg : watchControl.send(IdsControlChannelCodec.encodeFramed(req))) {
                    try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                        setupWire.addAll(step.outboundPayloads());
                    }
                }
                req.destroy();
            }
            feedWireAndDecodeControl(watchControl, watchControlDecoder, setupWire, ctrlRx);
            List<IdsControlChannelCodec.SetupChannelMessage> replies = ctrlRx.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.SetupChannelMessage)
                    .map(m -> (IdsControlChannelCodec.SetupChannelMessage) m)
                    .toList();
            assertEquals(3, replies.size());
            assertEquals("Urgent gets 1025", 1025, replies.get(0).localPort);
            assertEquals("Default gets 1026", 1026, replies.get(1).localPort);
            assertEquals("Sync must honor Watch requested remotePort=1025", 1025, replies.get(2).localPort);

            // 4. Connect all 3 lanes concurrently (including BOTH 24580->1025 and 24582->1025!)
            try (Ipv6TcpStream tcpUrgent = Ipv6TcpStream.active(zero, zero, 24580, 1025, 10000L);
                 Ipv6TcpStream tcpDefault = Ipv6TcpStream.active(zero, zero, 24581, 1026, 20000L);
                 Ipv6TcpStream tcpSync1 = Ipv6TcpStream.active(zero, zero, 24582, 1025, 30000L);
                 IdsSocketPairCodec.StreamDecoder spUrgent = new IdsSocketPairCodec.StreamDecoder()) {

                List<byte[]> urgentOut = establishDataTcpAndSendWatchHandshake(session, tcpUrgent, 1250L);
                establishDataTcpAndSendWatchHandshake(session, tcpDefault, 1300L);
                establishDataTcpAndSendWatchHandshake(session, tcpSync1, 1350L);

                assertEquals("All 3 lanes including shared-port-1025 Sync must reach READY",
                        3, session.readyDataLaneCount());
                assertTrue("Unsuffixed Urgent lane must activate Class-D NanoRegistry", session.classDReady());
                assertTrue("Unsuffixed Urgent lane must activate Class-C NanoRegistry", session.classCReady());
                assertEquals("NanoRegistry reachability probe must start immediately on unsuffixed Urgent lane",
                        "QUEUED", session.reachabilityProbeStatus());

                List<IdsSocketPairCodec.Message> urgentRx = decodeSocketPairFromWire(tcpUrgent, spUrgent, urgentOut);
                assertTrue("Phone must send Class-D Ping on unsuffixed Urgent lane",
                        urgentRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PING && !pb.response));
                IdsSocketPairCodec.ProtobufMessage phoneCheck = urgentRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && !pb.response)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must send PairingModeRequest(CHECK) on unsuffixed Urgent lane", phoneCheck);
                assertFalse("Phone must NOT burst Class-C PropertiesChanged before CHECK is acknowledged",
                        urgentRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED));

                // Watch ACKs CHECK -> Phone paces Class-C PropertiesChanged + idscredentials cmd=11.
                List<byte[]> afterCheckAckWire = new ArrayList<>();
                for (byte[] seg : tcpUrgent.send(IdsSocketPairCodec.encodeAck(phoneCheck.sequence, false))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1360L)) {
                        afterCheckAckWire.addAll(s.outboundPayloads());
                    }
                }
                List<IdsSocketPairCodec.Message> afterCheckRx =
                        decodeSocketPairFromWire(tcpUrgent, spUrgent, afterCheckAckWire);
                IdsSocketPairCodec.ProtobufMessage phoneSnap = afterCheckRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must send Class-C PropertiesChanged after CHECK ACK", phoneSnap);

                // Watch ACKs PropertiesChanged -> Phone sends Class-C PropertyRequest.
                List<byte[]> afterSnapAckWire = new ArrayList<>();
                for (byte[] seg : tcpUrgent.send(IdsSocketPairCodec.encodeAck(phoneSnap.sequence, false))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1370L)) {
                        afterSnapAckWire.addAll(s.outboundPayloads());
                    }
                }
                List<IdsSocketPairCodec.Message> afterSnapRx =
                        decodeSocketPairFromWire(tcpUrgent, spUrgent, afterSnapAckWire);
                assertTrue("Phone must send Class-C PropertyRequest after snapshot ACK",
                        afterSnapRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST && !pb.response));

                afterSnapRx.forEach(IdsSocketPairCodec.Message::destroy);
                afterCheckRx.forEach(IdsSocketPairCodec.Message::destroy);
                urgentRx.forEach(IdsSocketPairCodec.Message::destroy);
            }

            // 5. Watch sends CloseChannel(0x03) referencing Sync GUID, then reopens Sync on 60700:1025!
            byte[] closePayload = ("\u0003" + guidSync1).getBytes(StandardCharsets.ISO_8859_1);
            for (byte[] seg : watchControl.send(frameControlPayload(closePayload))) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                    assertTrue(step.events().stream()
                            .anyMatch(e -> e.summary().contains("closedLanes=1")));
                }
            }
            assertEquals("Closing Sync must drop readyDataLaneCount from 3 to 2", 2, session.readyDataLaneCount());

            String guidSync2 = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            IdsControlChannelCodec.SetupChannelMessage reqSync2 = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    60700, 1025, guidSync2, null, "localdelivery", "localdelivery", "UTunDelivery-Default-Sync", null);
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.encodeFramed(reqSync2))) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1450L)) {
                }
            }
            reqSync2.destroy();
            try (Ipv6TcpStream tcpSync2 = Ipv6TcpStream.active(zero, zero, 60700, 1025, 40000L)) {
                establishDataTcpAndSendWatchHandshake(session, tcpSync2, 1500L);
                assertEquals("Reopened Sync on 60700->1025 must reach READY", 3, session.readyDataLaneCount());
            }
            ctrlRx.forEach(IdsControlChannelCodec.Message::destroy);
        }
    }

    @Test
    public void dataLaneSynRetransmitsAreCappedAtSix() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 5000L)) {
            byte[] synWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(synWire, 1050L)) {
                phoneSynAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, phoneSynAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            IdsControlChannelCodec.SetupChannelMessage req = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    24582, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "localdelivery", "localdelivery", "UTunDelivery-Default-Sync", null);
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.encodeFramed(req))) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                }
            }
            req.destroy();

            // Trigger initial SYN at t=1450ms, then poll every 1100ms for 20 ticks: must emit 1 initial + 6 retransmits = 7 max!
            int totalDataSyns = 0;
            long now = 1450L;
            for (int tick = 0; tick < 20; tick++) {
                try (IdsUtunSession.StepResult step = session.pollTimers(now)) {
                    for (byte[] pkt : step.outboundPayloads()) {
                        try (IdsUtunPacketCodec.DecodedPacket d = IdsUtunPacketCodec.decode(pkt)) {
                            if (d.kind == IdsUtunPacketCodec.Kind.TCP && d.destinationPort == 24582) {
                                totalDataSyns++;
                            }
                        }
                    }
                }
                now += 1100L;
            }
            assertEquals("Unanswered data lane must emit 1 initial SYN + at most 6 retransmits", 7, totalDataSyns);
        }
    }

    @Test
    public void watchOs6Series3FullStage3DeviceInfoTimeSyncAlbertActivationAndPairedSync() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        UUID phoneIdsUuid = UUID.randomUUID();
        byte[] realBundle;
        try (IdsMessageProtectionIdentity mp = IdsMessageProtectionIdentity.generate(rng)) {
            realBundle = IdsMessageProtectionIdentity.bindPublicBundle(mp.publicBundle(), phoneIdsUuid.toString());
        }

        MobileActivationHttpProxy mockAlbert = new MobileActivationHttpProxy(request ->
                new MobileActivationHttpProxy.HttpResponse(
                        200,
                        Map.of("Content-Type", "application/x-apple-plist"),
                        "<plist><dict><key>ActivationRecord</key><string>OK</string></dict></plist>"
                                .getBytes(StandardCharsets.UTF_8)));

        try (IdsUtunSession session = IdsUtunSession.create(
                     rng, phoneIdsUuid, phoneBtAddr, realBundle, false, true, 1000L);
             LegacyActivationProxy activationProxy = new LegacyActivationProxy(mockAlbert);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 5000L);
             IdsControlChannelCodec.StreamDecoder watchControlDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            // 1. Control TCP + watchOS 6.1 Hello + unsuffixed UTunDelivery-Default-Urgent lane
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen()), 1050L)) {
                phoneSynAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, phoneSynAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            byte[] watchHello = buildMinimalWatchOsHello("6.1", "17S84", "Watch3,3", 11);
            List<byte[]> helloWire = new ArrayList<>();
            for (byte[] seg : watchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    helloWire.addAll(s.outboundPayloads());
                }
            }
            List<IdsControlChannelCodec.Message> ctrlRx = new ArrayList<>();
            feedWireAndDecodeControl(watchControl, watchControlDecoder, helloWire, ctrlRx);
            ctrlRx.forEach(IdsControlChannelCodec.Message::destroy);
            ctrlRx.clear();

            IdsControlChannelCodec.SetupChannelMessage reqUrgent = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    24580, 0, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "localdelivery", "localdelivery", "UTunDelivery-Default-Urgent", null);
            List<byte[]> setupWire = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.encodeFramed(reqUrgent))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1150L)) {
                    setupWire.addAll(s.outboundPayloads());
                }
            }
            reqUrgent.destroy();
            feedWireAndDecodeControl(watchControl, watchControlDecoder, setupWire, ctrlRx);
            int phoneUrgentPort = ((IdsControlChannelCodec.SetupChannelMessage) ctrlRx.get(0)).localPort;
            ctrlRx.forEach(IdsControlChannelCodec.Message::destroy);

            try (Ipv6TcpStream tcpUrgent = Ipv6TcpStream.active(zero, zero, 24580, phoneUrgentPort, 10000L);
                 IdsSocketPairCodec.StreamDecoder spUrgent = new IdsSocketPairCodec.StreamDecoder()) {

                List<byte[]> urgentOut = establishDataTcpAndSendWatchHandshake(session, tcpUrgent, 1200L);
                List<IdsSocketPairCodec.Message> initialRx = decodeSocketPairFromWire(tcpUrgent, spUrgent, urgentOut);
                IdsSocketPairCodec.ProtobufMessage checkMsg = initialRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && !pb.response)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull(checkMsg);

                // 2. Watch sends idscredentials cmd=11 -> Phone answers cmd=12 with watchOS 6.1-compatible iOS 13.7 data!
                String devInfoReqId = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                byte[] devInfoReq = AppleBinaryPropertyList.encode(Map.of(
                        "command", IdsDeviceInfoExchange.REQUEST_DEVICE_INFO,
                        "unique-id", devInfoReqId));
                IdsSocketPairCodec.DataMessage devInfoEnv = new IdsSocketPairCodec.DataMessage(
                        10L, 10, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        IdsDeviceInfoExchange.TOPIC, devInfoReq, null);
                List<IdsSocketPairCodec.Message> devInfoReplies = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeData(devInfoEnv), 1250L);
                devInfoEnv.destroy();
                IdsSocketPairCodec.DataMessage devInfoRespMsg = devInfoReplies.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.DataMessage)
                        .map(m -> (IdsSocketPairCodec.DataMessage) m)
                        .filter(d -> {
                            Object decoded = AppleBinaryPropertyList.decode(d.payload);
                            return decoded instanceof Map<?, ?> map
                                    && Long.valueOf(IdsDeviceInfoExchange.RESPONSE_DEVICE_INFO).equals(map.get("command"));
                        })
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must answer idscredentials cmd=11 with cmd=12", devInfoRespMsg);
                Map<?, ?> devInfoMap = (Map<?, ?>) AppleBinaryPropertyList.decode(devInfoRespMsg.payload);
                assertEquals(Boolean.TRUE, devInfoMap.get("success"));
                assertEquals("iPhone11,8", devInfoMap.get("hardware-version"));
                assertEquals("13.7", ((Map<?, ?>) devInfoMap.get("private-device-data")).get("pv"));
                devInfoReplies.forEach(IdsSocketPairCodec.Message::destroy);

                // 3. Watch sends timesync kTMLSLinkMsgKey=6 -> Phone answers msg=12, 7, 4!
                byte[] tsReq = AppleBinaryPropertyList.encode(Map.of("kTMLSLinkMsgKey", 6L));
                IdsSocketPairCodec.DataMessage tsEnv = new IdsSocketPairCodec.DataMessage(
                        11L, 11, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        IdsApplicationRoute.TIMESYNC_SERVICE, tsReq, null);
                List<IdsSocketPairCodec.Message> tsReplies = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeData(tsEnv), 1260L);
                tsEnv.destroy();
                long tsDataReplies = tsReplies.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.DataMessage)
                        .count();
                assertEquals("Phone must send 3 TimeSync replies (msg 12, 7, 4)", 3, tsDataReplies);
                tsReplies.forEach(IdsSocketPairCodec.Message::destroy);

                // 4. Watch sends PairingModeResponse(success=true) + Class-C PropertiesChanged in a 2-byte prefixed DataMessage!
                NanoRegistryClassDCodec.PairingModeResponse checkResp = new NanoRegistryClassDCodec.PairingModeResponse(true);
                IdsSocketPairCodec.ProtobufMessage checkRespEnv = NanoRegistryClassDCodec.envelope(
                        12L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, checkMsg.messageUuid,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryClassDCodec.SERVICE, checkResp, null);
                List<IdsSocketPairCodec.Message> afterCheckRespRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(checkRespEnv), 1300L);
                checkRespEnv.destroy();
                checkResp.destroy();
                assertTrue("Phone must send PropertiesChanged snapshot after PairingModeResponse(CHECK)",
                        afterCheckRespRx.stream().anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED));
                afterCheckRespRx.forEach(IdsSocketPairCodec.Message::destroy);

                NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                        true,
                        List.of(
                                new NanoRegistryPropertyCodec.Property("productType",
                                        NanoRegistryPropertyCodec.PropertyValue.string("Watch3,3")),
                                new NanoRegistryPropertyCodec.Property("systemBuildVersion",
                                        NanoRegistryPropertyCodec.PropertyValue.string("17S84")),
                                new NanoRegistryPropertyCodec.Property("preferredLanguages",
                                        NanoRegistryPropertyCodec.PropertyValue.array(
                                                List.of(NanoRegistryPropertyCodec.PropertyValue.string("de-DE")))),
                                new NanoRegistryPropertyCodec.Property("currentUserLocale",
                                        NanoRegistryPropertyCodec.PropertyValue.string("de_DE"))),
                        700_000_000.0);
                byte[] encodedProps = NanoRegistryPropertyCodec.encode(watchProps);
                byte[] prefixedProps = new byte[2 + encodedProps.length];
                prefixedProps[0] = 0x00;
                prefixedProps[1] = 0x02;
                System.arraycopy(encodedProps, 0, prefixedProps, 2, encodedProps.length);
                IdsSocketPairCodec.DataMessage watchPropsData = new IdsSocketPairCodec.DataMessage(
                        13L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE, prefixedProps, null);
                List<IdsSocketPairCodec.Message> afterPropsRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeData(watchPropsData), 1350L);
                watchPropsData.destroy();
                watchProps.destroy();
                assertTrue("DataMessage Class-C Watch properties must be decoded", session.watchPropertiesReceived());

                // Extract CONFIGURE PairingModeRequest and ACK it -> Stage 3 enters and sends NORMAL!
                IdsSocketPairCodec.ProtobufMessage configureMsg = afterPropsRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && !pb.response)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must send PairingModeRequest(CONFIGURE)", configureMsg);

                List<IdsSocketPairCodec.Message> normalRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeAck(configureMsg.sequence, false), 1400L);
                assertTrue("Stage 3 must start once CONFIGURE is acknowledged", session.stage3Started());
                IdsSocketPairCodec.ProtobufMessage normalMsg = normalRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && !pb.response)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Stage 3 must send PairingModeRequest(NORMAL)", normalMsg);
                NanoRegistryClassDCodec.PairingModeRequest decodedNormal =
                        NanoRegistryClassDCodec.decodePairingModeRequest(normalMsg.payload);
                assertEquals(NanoRegistryClassDCodec.COMPATIBILITY_STATE_NORMAL, decodedNormal.pairingMode);
                decodedNormal.destroy();

                // 5. Watch ACKs NORMAL -> Phone sends ComputedTimeZone(111) + LanguageAndLocale(25, de_DE) + CanBeginActivation(11)!
                List<IdsSocketPairCodec.Message> stage3InitRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeAck(normalMsg.sequence, false), 1450L);
                assertTrue("Must send PBBridge ComputedTimeZone (111)", stage3InitRx.stream()
                        .anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_COMPUTED_TIME_ZONE));
                IdsSocketPairCodec.ProtobufMessage langMsg = stage3InitRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_LANGUAGE_AND_LOCALE)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Must send PBBridge LanguageAndLocale (25)", langMsg);
                PbBridgeCodec.LanguageAndLocale decodedLang = PbBridgeCodec.decodeLanguageAndLocale(langMsg.payload);
                assertEquals("de_DE", decodedLang.appleLocale());
                assertEquals(List.of("de-DE"), decodedLang.appleLanguages());
                decodedLang.destroy();
                assertTrue("Must send PBBridge CanBeginActivation (11)", stage3InitRx.stream()
                        .anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_CAN_BEGIN_ACTIVATION));

                // 6. Watch sends ProxyActivation(2) -> LegacyActivationProxy -> ActivationData(2) reply!
                String fetchUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationArchiveCodecTest.FOUNDATION_REQUEST_ARCHIVE);
                PbBridgeCodec.ActivationFetchRequest fetch = new PbBridgeCodec.ActivationFetchRequest(archivedReq);
                IdsSocketPairCodec.ProtobufMessage fetchEnv = PbBridgeCodec.envelope(
                        14L, 13, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                        null, fetchUuid, PbBridgeCodec.SERVICE, fetch, null);
                List<IdsSocketPairCodec.Message> fetchAcks = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(fetchEnv), 1500L);
                fetchAcks.forEach(IdsSocketPairCodec.Message::destroy);
                fetchEnv.destroy();
                fetch.destroy();

                IdsUtunSession.PendingActivationRequest pendingAct = session.pollPendingActivationRequest();
                assertNotNull("ProxyActivation must enqueue PendingActivationRequest", pendingAct);
                assertEquals(IdsUtunSession.ActivationLeg.ACTIVATION, pendingAct.leg());
                assertEquals(fetchUuid, pendingAct.watchMessageUuid());

                try (pendingAct) {
                    activationProxy.start(
                            pendingAct.generation(), pendingAct.attempt(), pendingAct.leg(), pendingAct.copyArchivedRequest());
                    LegacyActivationProxy.CompletedResult completed = null;
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while (completed == null && System.nanoTime() < deadline) {
                        completed = activationProxy.poll();
                        if (completed == null) {
                            Thread.sleep(5);
                        }
                    }
                    assertNotNull("Async LegacyActivationProxy must complete", completed);
                    try (LegacyActivationProxy.CompletedResult c = completed) {
                        assertTrue(c.isSuccess());
                        assertEquals(200, c.statusCode());
                        long actDataSeq;
                        try (IdsUtunSession.StepResult deliverStep = session.deliverActivationProxyResponse(
                                c.attempt(), c.leg(),
                                c.copyBody(), c.copyArchivedHeaders(), 1600L)) {
                            List<IdsSocketPairCodec.Message> actDataRx =
                                    decodeSocketPairFromWire(tcpUrgent, spUrgent, deliverStep.outboundPayloads());
                            IdsSocketPairCodec.ProtobufMessage actDataMsg = actDataRx.stream()
                                    .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                            && pb.protobufType == PbBridgeCodec.TYPE_PROXY_ACTIVATION && !pb.response)
                                    .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                                    .findFirst()
                                    .orElse(null);
                            assertNotNull("Must send PBBridge ActivationData (type=2, isResponse=false)", actDataMsg);
                            assertEquals("ActivationData must correlate to Watch fetch UUID",
                                    fetchUuid, actDataMsg.peerResponseIdentifier);
                            actDataSeq = actDataMsg.sequence;
                            assertTrue("ActivationData TX event must include seq/otr/fragments diagnostics",
                                    deliverStep.events().stream().anyMatch(e ->
                                            e.kind() == IdsUtunSession.EventKind.STAGE3_PBBRIDGE_TX
                                                    && e.summary().contains("seq=" + actDataSeq)
                                                    && e.summary().contains("otr=false")
                                                    && e.summary().contains("fragments=1")));
                            actDataRx.forEach(IdsSocketPairCodec.Message::destroy);
                        }
                        List<IdsUtunSession.Event> actAckEvents = new ArrayList<>();
                        for (byte[] seg : tcpUrgent.send(IdsSocketPairCodec.encodeAck(actDataSeq, false))) {
                            try (IdsUtunSession.StepResult ackStep = session.acceptIdsBtLinkPayload(
                                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1650L)) {
                                actAckEvents.addAll(ackStep.events());
                            }
                        }
                        assertTrue("Watch AckMessage for ActivationData must emit STAGE3_PBBRIDGE_RX diagnostic",
                                actAckEvents.stream().anyMatch(e ->
                                        e.kind() == IdsUtunSession.EventKind.STAGE3_PBBRIDGE_RX
                                                && e.summary().contains("Watch ACKed ActivationData leg=ACTIVATION seq=" + actDataSeq)));
                    }
                }

                // 7. Watch sends ActivationSucceeded(4) + LanguageAndLocaleStatus(20, status=1) -> UpdateNanoRegistryNormal(36)!
                PbBridgeCodec.ActivationSucceeded actOk = new PbBridgeCodec.ActivationSucceeded();
                IdsSocketPairCodec.ProtobufMessage actOkEnv = PbBridgeCodec.envelope(
                        15L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        null, actOk, null);
                List<IdsSocketPairCodec.Message> actOkAcks = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(actOkEnv), 1700L);
                actOkAcks.forEach(IdsSocketPairCodec.Message::destroy);
                actOkEnv.destroy();
                assertTrue("Activation must be confirmed after ProxyActivation + type=4", session.activationConfirmed());

                PbBridgeCodec.LanguageAndLocaleStatus langOk = new PbBridgeCodec.LanguageAndLocaleStatus(1);
                IdsSocketPairCodec.ProtobufMessage langOkEnv = PbBridgeCodec.envelope(
                        16L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        null, langOk, null);
                List<IdsSocketPairCodec.Message> afterLangOkRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(langOkEnv), 1750L);
                langOkEnv.destroy();
                IdsSocketPairCodec.ProtobufMessage nrNormalMsg = afterLangOkRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_UPDATE_NANO_REGISTRY_NORMAL)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Must send PBBridge UpdateNanoRegistryNormal (36) after activation+locale", nrNormalMsg);

                // 8. Watch ACKs type=36 -> Phone sends PushBuddyFinished(3) + PairedSync started + PrepareInitialSync(21)!
                List<IdsSocketPairCodec.Message> prepSyncRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeAck(nrNormalMsg.sequence, false), 1800L);
                assertTrue("Must send PushBuddyFinished (3)", prepSyncRx.stream()
                        .anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_PUSH_CONTROLLER));
                assertTrue("Must send PairedSync initialSyncStarted (type=0)", prepSyncRx.stream()
                        .anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS));
                IdsSocketPairCodec.ProtobufMessage prepReqMsg = prepSyncRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC)
                        .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Must send PrepareInitialSync (21)", prepReqMsg);

                // 9. Watch replies PrepareInitialSyncResponse(18) -> UpdateSyncProgress(19) + PairedSync completion!
                PbBridgeCodec.PrepareInitialSyncResponse prepResp = new PbBridgeCodec.PrepareInitialSyncResponse();
                IdsSocketPairCodec.ProtobufMessage prepRespEnv = PbBridgeCodec.envelope(
                        17L, 13, 0, prepReqMsg.messageUuid,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, prepResp, null);
                List<IdsSocketPairCodec.Message> syncDoneRx = sendWatchAndDecode(
                        session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(prepRespEnv), 1850L);
                prepRespEnv.destroy();
                assertTrue(session.initialSyncPrepared());
                assertTrue(session.pairedSyncSent());
                assertTrue("Must send UpdateSyncProgress (19)", syncDoneRx.stream()
                        .anyMatch(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PbBridgeCodec.TYPE_UPDATE_SYNC_PROGRESS));
                long psyCompletionMsgs = syncDoneRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS)
                        .count();
                assertEquals("Must publish both PSY completion and nanoprefsyncd past-initial-sync", 2, psyCompletionMsgs);

                // 10. Watch sends PairedSync completion + isSetup=true -> both observed cleanly!
                PairedSyncCodec.UserDefaultsMessage watchPsy = PairedSyncCodec.initialSyncCompletion(700_000_005.0);
                IdsSocketPairCodec.ProtobufMessage watchPsyEnv = new IdsSocketPairCodec.ProtobufMessage(
                        18L, 14, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        PairedSyncCodec.PREFERRED_SERVICE,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS, false,
                        PairedSyncCodec.encode(watchPsy), null);
                sendWatchAndDecode(session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(watchPsyEnv), 1900L)
                        .forEach(IdsSocketPairCodec.Message::destroy);
                watchPsyEnv.destroy();
                watchPsy.destroy();
                assertTrue("Watch PairedSync completion must be observed", session.peerPairedSyncComplete());

                NanoRegistryPropertyCodec.PropertiesChanged isSetupChanged =
                        new NanoRegistryPropertyCodec.PropertiesChanged(
                                false,
                                List.of(new NanoRegistryPropertyCodec.Property(
                                        "isSetup",
                                        NanoRegistryPropertyCodec.PropertyValue.number(
                                                NanoRegistryPropertyCodec.NumberValue.ofBoolean(true)))),
                                700_000_006.0);
                IdsSocketPairCodec.ProtobufMessage isSetupEnv = NanoRegistryPropertyCodec.envelope(
                        19L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE, isSetupChanged, null);
                sendWatchAndDecode(session, tcpUrgent, spUrgent, IdsSocketPairCodec.encodeProtobuf(isSetupEnv), 1950L)
                        .forEach(IdsSocketPairCodec.Message::destroy);
                isSetupEnv.destroy();
                isSetupChanged.destroy();
                assertTrue("Watch NanoRegistry isSetup=true must be observed", session.watchIsSetupObserved());

                syncDoneRx.forEach(IdsSocketPairCodec.Message::destroy);
                prepSyncRx.forEach(IdsSocketPairCodec.Message::destroy);
                afterLangOkRx.forEach(IdsSocketPairCodec.Message::destroy);
                stage3InitRx.forEach(IdsSocketPairCodec.Message::destroy);
                normalRx.forEach(IdsSocketPairCodec.Message::destroy);
                afterPropsRx.forEach(IdsSocketPairCodec.Message::destroy);
                initialRx.forEach(IdsSocketPairCodec.Message::destroy);
            }
        }
    }

    @Test
    public void legacyActivationProxyDetectsBuddymlChallengeWithoutForwardingToWatch() throws Exception {
        byte[] buddyml = ("<xmlui style=\"setupAssistant\">"
                + "<page name=\"FMIPLockChallenge\">"
                + "<navigationBar title=\"Apple Watch Locked to Owner\">"
                + "<linkBarItem id=\"next\" url=\"/deviceservices/deviceActivation\" httpMethod=\"POST\"/>"
                + "</navigationBar>"
                + "<tableView><section>"
                + "<editableTextRow id=\"login\" keyboardType=\"email\" value=\"\"/>"
                + "<editableTextRow id=\"password\" secure=\"true\"/>"
                + "</section></tableView></page>"
                + "<serverInfo activation-info-base64=\"QUJDREVGRw==\"/>"
                + "</xmlui>").getBytes(StandardCharsets.UTF_8);
        MobileActivationHttpProxy mockAlbert = new MobileActivationHttpProxy(req ->
                new MobileActivationHttpProxy.HttpResponse(
                        200, Map.of("Content-Type", "application/x-buddyml"), buddyml));
        try (LegacyActivationProxy proxy = new LegacyActivationProxy(mockAlbert)) {
            byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationArchiveCodecTest.FOUNDATION_REQUEST_ARCHIVE);
            proxy.start(1L, 1, IdsUtunSession.ActivationLeg.ACTIVATION, archivedReq);
            LegacyActivationProxy.CompletedResult res = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (res == null && System.nanoTime() < deadline) {
                res = proxy.poll();
                if (res == null) {
                    Thread.sleep(5);
                }
            }
            assertNotNull(res);
            try (LegacyActivationProxy.CompletedResult r = res) {
                assertTrue("Albert buddyml challenge page must be intercepted, never sent raw to Watch",
                        r.isChallengePage());
                assertFalse(r.isSuccess());
            }
        }
    }

    @Test
    public void watchOs6HelloNegotiatesCapabilitiesNonZeroMinCompatHandshakeV4AndLogsCompressionRequest() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        UUID phoneIdsUuid = UUID.randomUUID();
        UUID watchInst = UUID.randomUUID();
        UUID watchDev = UUID.randomUUID();

        try (IdsUtunSession session = IdsUtunSession.create(rng, phoneIdsUuid, null, false, 1000L);
             Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 15000L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            // Establish control TCP 1024<->1024
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1060L)) {
                    // established
                }
            }

            // Watch3,3 / watchOS 6.1 Hello with ctrlVer=5, compat=0..13, capFlags=0x3FF (including IPsec+OTR+DynSvc)
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "6.1", "17S84", "Watch3,3",
                    13L, 0L, 13L, watchInst, watchDev, 0x3FFL, 3);
            List<byte[]> helloOut = new ArrayList<>();
            List<IdsUtunSession.Event> helloEvents = new ArrayList<>();
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    helloOut.addAll(s.outboundPayloads());
                    helloEvents.addAll(s.events());
                }
            }
            watchHello.destroy();

            assertTrue("PEER_HELLO_RECEIVED must log capFlags=0x3FF",
                    helloEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.PEER_HELLO_RECEIVED
                            && e.summary().contains("capFlags=0x3FF") && e.summary().contains("svcMin=3")));
            assertTrue("LOCAL_HELLO_SENT must log non-zero capFlags",
                    helloEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.LOCAL_HELLO_SENT
                            && e.summary().contains("capFlags=0x2FF")));

            List<IdsControlChannelCodec.Message> watchCtrlRx = new ArrayList<>();
            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, helloOut, watchCtrlRx);
            IdsControlChannelCodec.HelloMessage localHello = watchCtrlRx.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.HelloMessage)
                    .map(m -> (IdsControlChannelCodec.HelloMessage) m)
                    .findFirst()
                    .orElse(null);
            assertNotNull("Watch must receive Phone Hello", localHello);
            assertEquals("5", localHello.controlChannelVersion);
            assertEquals("13.7", localHello.productVersion);
            assertEquals("minCompat must never be 0", 1L, localHello.minCompatibilityVersion);
            assertTrue(localHello.maxCompatibilityVersion >= 13L);
            assertEquals("Must advertise non-IPsec non-Tinker dynamic-services caps", 0x2FFL, localHello.capabilityFlags);
            assertEquals(3, localHello.serviceMinCompatibilityVersion);
            watchCtrlRx.forEach(IdsControlChannelCodec.Message::destroy);
            watchCtrlRx.clear();

            // Setup unsuffixed UTunDelivery-Default-Urgent on Watch port 13221 -> local port 1025
            String watchGuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    13221, 1025, watchGuid, null,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
            List<byte[]> setupOut = new ArrayList<>();
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1150L)) {
                    setupOut.addAll(s.outboundPayloads());
                }
            }
            setupUrg.destroy();
            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, setupOut, watchCtrlRx);
            IdsControlChannelCodec.SetupChannelMessage setupReply = watchCtrlRx.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.SetupChannelMessage)
                    .map(m -> (IdsControlChannelCodec.SetupChannelMessage) m)
                    .findFirst()
                    .orElse(null);
            assertNotNull(setupReply);

            // Watch sends CompressionRequest (0x04) for UTunDelivery-Default-Urgent -> parsed cleanly, no 0x05 sent
            byte[] compReq = buildCompressionRequest(
                    0, 1, 0x11223344L, 0x55667788L,
                    watchGuid, setupReply.remoteConnectionGuid,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent");
            assertEquals("Exact watchOS 6.1 CompressionRequest byte length", 142, compReq.length);
            List<IdsUtunSession.Event> compEvents = new ArrayList<>();
            List<byte[]> compOut = new ArrayList<>();
            for (byte[] seg : watchCtrl.send(frameControlPayload(compReq))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1160L)) {
                    compEvents.addAll(s.events());
                    compOut.addAll(s.outboundPayloads());
                }
            }
            assertTrue("CompressionRequest must log unk, remoteCid, seq, ack, and channel name",
                    compEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.CONTROL_MESSAGE_RX
                            && e.summary().contains("CompressionRequest(0x04)")
                            && e.summary().contains("remoteCid=1")
                            && e.summary().contains("seq=0x11223344")
                            && e.summary().contains("name=UTunDelivery-Default-Urgent")));
            watchCtrlRx.forEach(IdsControlChannelCodec.Message::destroy);
            watchCtrlRx.clear();
            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, compOut, watchCtrlRx);
            assertTrue("Must NOT emit guessed CompressionResponse (0x05)", watchCtrlRx.isEmpty());

            // Connect Urgent TCP and exchange Handshake(4) -> verify Phone sends Handshake(4) and CHECK phoneMin=1!
            try (Ipv6TcpStream watchUrg = Ipv6TcpStream.active(zero, zero, 13221, 1025, 25000L);
                 IdsSocketPairCodec.StreamDecoder watchSp = new IdsSocketPairCodec.StreamDecoder()) {
                List<byte[]> synAckUrg;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1200L)) {
                    synAckUrg = s.outboundPayloads();
                }
                List<byte[]> urgOut = new ArrayList<>();
                for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1210L)) {
                        urgOut.addAll(s.outboundPayloads());
                    }
                }
                for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1220L)) {
                        urgOut.addAll(s.outboundPayloads());
                    }
                }
                List<IdsSocketPairCodec.Message> urgRx = decodeSocketPairFromWire(watchUrg, watchSp, urgOut);
                IdsSocketPairCodec.HandshakeMessage phoneHs = urgRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.HandshakeMessage)
                        .map(m -> (IdsSocketPairCodec.HandshakeMessage) m)
                        .findFirst()
                        .orElse(null);
                assertNotNull("Phone must send Handshake on Urgent lane", phoneHs);
                assertEquals("Phone must send Handshake(4) for ctrlVer=5 watchOS 6.1", 4L, phoneHs.version);

                // With ctrlVer=5 + sharedOTR (0x02), Ping and CHECK must be proactively wrapped in plaintext 0x18!
                List<IdsSocketPairCodec.UnknownMessage> otrEnvelopes = urgRx.stream()
                        .filter(m -> m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18)
                        .map(m -> (IdsSocketPairCodec.UnknownMessage) m)
                        .toList();
                assertTrue("Ping + CHECK must be proactively wrapped in plaintext 0x18 for watchOS 6.1",
                        otrEnvelopes.size() >= 2);
                IdsSocketPairCodec.ProtobufMessage checkMsg = null;
                for (IdsSocketPairCodec.UnknownMessage env : otrEnvelopes) {
                    IdsSocketPairCodec.Message inner = unwrapPlaintextOtr(env);
                    try {
                        if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE && !pb.response) {
                            checkMsg = pb;
                            break;
                        }
                    } finally {
                        if (inner != null && inner != checkMsg) {
                            inner.destroy();
                        }
                    }
                }
                assertNotNull("Phone must send PairingModeRequest(CHECK) inside plaintext 0x18", checkMsg);
                NanoRegistryClassDCodec.PairingModeRequest decodedCheck =
                        NanoRegistryClassDCodec.decodePairingModeRequest(checkMsg.payload);
                assertEquals("PairingModeRequest phoneMin must be >= 1",
                        Integer.valueOf(1), decodedCheck.phonePairingProtocolVersionMin);
                decodedCheck.destroy();
                checkMsg.destroy();
                urgRx.forEach(IdsSocketPairCodec.Message::destroy);
            }
        }
    }

    @Test
    public void plaintextOtrMessage0x18UnwrapsInnerProtobufAcksOuterAndWrapsRepliesInOtr() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();

        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
             Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 35000L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1060L)) {
                    // established
                }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "6.1", "17S84", "Watch3,3",
                    13L, 0L, 13L, UUID.randomUUID(), UUID.randomUUID(), 0x2FFL, 0);
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            watchHello.destroy();

            IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    13221, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            setupUrg.destroy();

            try (Ipv6TcpStream watchUrg = Ipv6TcpStream.active(zero, zero, 13221, 1025, 45000L);
                 IdsSocketPairCodec.StreamDecoder watchSp = new IdsSocketPairCodec.StreamDecoder()) {
                List<byte[]> synAckUrg;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                    synAckUrg = s.outboundPayloads();
                }
                List<byte[]> initOut = new ArrayList<>();
                for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                List<IdsSocketPairCodec.Message> initRx = decodeSocketPairFromWire(watchUrg, watchSp, initOut);
                IdsSocketPairCodec.ProtobufMessage phonePing = null;
                for (IdsSocketPairCodec.Message m : initRx) {
                    IdsSocketPairCodec.Message candidate = unwrapPlaintextOtrIfWrapped(m);
                    if (candidate instanceof IdsSocketPairCodec.ProtobufMessage pb
                            && pb.protobufType == NanoRegistryClassDCodec.TYPE_PING && !pb.response) {
                        phonePing = pb;
                        break;
                    }
                    if (candidate != m && candidate != null) {
                        candidate.destroy();
                    }
                }
                assertNotNull("Phone must send Ping (wrapped in plaintext 0x18)", phonePing);

                // Watch wraps PingResponse inside plaintext 0x18 OTRMessage (ver=1, enc=false, protClass=2(D), prio=300)
                NanoRegistryClassDCodec.PingResponse pong = new NanoRegistryClassDCodec.PingResponse(700_000_000.0, null);
                IdsSocketPairCodec.ProtobufMessage pongEnv = NanoRegistryClassDCodec.envelope(
                        77L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, phonePing.messageUuid,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryClassDCodec.SERVICE, pong, null);
                byte[] otrPong = buildOtrMessageFrame(1, false, false, 2, 3, 1, 77L,
                        IdsSocketPairCodec.encodeProtobuf(pongEnv));
                pongEnv.destroy();
                pong.destroy();

                List<IdsUtunSession.Event> pongEvents = new ArrayList<>();
                List<byte[]> pongOut = new ArrayList<>();
                for (byte[] seg : watchUrg.send(otrPong)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                        pongEvents.addAll(s.events());
                        pongOut.addAll(s.outboundPayloads());
                    }
                }
                assertEquals("Redundant pure TCP ACK must be coalesced when AckMessage data follows", 1, pongOut.size());
                assertTrue("Must emit SOCKETPAIR_OTR_RX for 0x18",
                        pongEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.SOCKETPAIR_OTR_RX
                                && e.summary().contains("cmd=0x18(OTRMessage)")
                                && e.summary().contains("enc=false")
                                && e.summary().contains("protClass=D(2)")));
                assertEquals("Unwrapped PingResponse must mark probe REPLIED",
                        "REPLIED", session.reachabilityProbeStatus());
                List<IdsSocketPairCodec.Message> pongReplies = decodeSocketPairFromWire(watchUrg, watchSp, pongOut);
                assertTrue("Phone must ACK outer OTR sequence 77 inside plaintext 0x18",
                        pongReplies.stream().anyMatch(m -> {
                            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                            try {
                                return m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18
                                        && inner instanceof IdsSocketPairCodec.AckMessage ack && ack.sequence == 77L;
                            } finally {
                                if (inner != m && inner != null) {
                                    inner.destroy();
                                }
                            }
                        }));
                pongReplies.forEach(IdsSocketPairCodec.Message::destroy);

                // Watch sends 0x18(seq=0) wrapping AckMessage & ServiceMapMessage -> Phone MUST NOT send bogus AckMessage(0)!
                byte[] watchOtrAck = buildOtrMessageFrame(1, false, false, 0, 3, 43258, 0L,
                        IdsSocketPairCodec.encodeAck(phonePing.sequence, false));
                List<IdsSocketPairCodec.Message> ackOnAckReplies =
                        sendWatchAndDecode(session, watchUrg, watchSp, watchOtrAck, 1220L);
                assertTrue("0x18(seq=0) wrapping AckMessage must NEVER elicit AckMessage(0)",
                        ackOnAckReplies.isEmpty());

                // Duplicate TimeSync kTMLSLinkMsgKey=6 within 1000ms must be ACK'd without re-blasting 3 replies
                byte[] tsReqPayload = AppleBinaryPropertyList.encode(Map.of("kTMLSLinkMsgKey", 6L));
                IdsSocketPairCodec.DataMessage ts1 = new IdsSocketPairCodec.DataMessage(
                        81L, 5, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        IdsApplicationRoute.TIMESYNC_SERVICE, tsReqPayload, null);
                List<IdsSocketPairCodec.Message> ts1Replies = sendWatchAndDecode(
                        session, watchUrg, watchSp,
                        buildOtrMessageFrame(1, false, false, 2, 3, 5, 81L, IdsSocketPairCodec.encodeData(ts1)),
                        1230L);
                ts1.destroy();
                long ts1DataCount = ts1Replies.stream()
                        .filter(m -> {
                            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                            try {
                                return inner instanceof IdsSocketPairCodec.DataMessage;
                            } finally {
                                if (inner != m && inner != null) inner.destroy();
                            }
                        }).count();
                assertEquals("First TimeSync kTMLSLinkMsgKey=6 must send 3 DataMessage replies", 3, ts1DataCount);
                ts1Replies.forEach(IdsSocketPairCodec.Message::destroy);

                IdsSocketPairCodec.DataMessage ts2 = new IdsSocketPairCodec.DataMessage(
                        82L, 5, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        IdsApplicationRoute.TIMESYNC_SERVICE, tsReqPayload, null);
                List<IdsSocketPairCodec.Message> ts2Replies = sendWatchAndDecode(
                        session, watchUrg, watchSp,
                        buildOtrMessageFrame(1, false, false, 2, 3, 5, 82L, IdsSocketPairCodec.encodeData(ts2)),
                        1400L);
                ts2.destroy();
                long ts2DataCount = ts2Replies.stream()
                        .filter(m -> {
                            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                            try {
                                return inner instanceof IdsSocketPairCodec.DataMessage;
                            } finally {
                                if (inner != m && inner != null) inner.destroy();
                            }
                        }).count();
                assertEquals("Duplicate TimeSync kTMLSLinkMsgKey=6 within 1000ms must be debounced", 0, ts2DataCount);
                ts2Replies.forEach(IdsSocketPairCodec.Message::destroy);

                // Watch sends Class-C PropertiesChanged wrapped in plaintext 0x18 -> Phone replies CONFIGURE wrapped in 0x18!
                NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                        true,
                        List.of(new NanoRegistryPropertyCodec.Property(
                                "productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch3,3"))),
                        700_000_001.0);
                IdsSocketPairCodec.ProtobufMessage watchPropsEnv = NanoRegistryPropertyCodec.envelope(
                        78L, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
                byte[] otrProps = buildOtrMessageFrame(1, false, false, 1, 3, 2, 78L,
                        IdsSocketPairCodec.encodeProtobuf(watchPropsEnv));
                watchPropsEnv.destroy();
                watchProps.destroy();

                List<IdsSocketPairCodec.Message> afterOtrProps =
                        sendWatchAndDecode(session, watchUrg, watchSp, otrProps, 1500L);
                assertTrue("Unwrapped Watch properties must be recorded", session.watchPropertiesReceived());
                boolean sawConfigureInOtr = false;
                for (IdsSocketPairCodec.Message m : afterOtrProps) {
                    if (m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
                        byte[] body = unk.copyBody();
                        assertEquals("Plaintext OTR version=1 encrypted=0", 0x01, body[0] & 0xFF);
                        IdsSocketPairCodec.Message inner = unwrapPlaintextOtr(unk);
                        try {
                            if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb
                                    && pb.protobufType == NanoRegistryClassDCodec.TYPE_PAIRING_MODE) {
                                sawConfigureInOtr = true;
                            }
                        } finally {
                            if (inner != null) inner.destroy();
                        }
                    }
                }
                assertTrue("Phone must wrap outbound CONFIGURE reply in plaintext 0x18 OTR envelope", sawConfigureInOtr);
                afterOtrProps.forEach(IdsSocketPairCodec.Message::destroy);
                phonePing.destroy();
                initRx.forEach(IdsSocketPairCodec.Message::destroy);
            }
        }
    }

    @Test
    public void encryptedOtrAndUnknownSocketPairFramesEmitSafeDiagnosticsWithoutLeakingSecrets() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();

        try (IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
             Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 55000L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1060L)) {
                    // established
                }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "6.1", "17S84", "Watch3,3",
                    13L, 0L, 13L, UUID.randomUUID(), UUID.randomUUID(), 0x2FFL, 0);
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            watchHello.destroy();

            IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    13221, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
            for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            setupUrg.destroy();

            try (Ipv6TcpStream watchUrg = Ipv6TcpStream.active(zero, zero, 13221, 1025, 65000L);
                 IdsSocketPairCodec.StreamDecoder watchSp = new IdsSocketPairCodec.StreamDecoder()) {
                List<byte[]> synAckUrg;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                    synAckUrg = s.outboundPayloads();
                }
                List<byte[]> initOut = new ArrayList<>();
                for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                decodeSocketPairFromWire(watchUrg, watchSp, initOut)
                        .forEach(IdsSocketPairCodec.Message::destroy);
                sendWatchAndDecode(session, watchUrg, watchSp, IdsSocketPairCodec.encodeHandshake(4L), 1170L)
                        .forEach(IdsSocketPairCodec.Message::destroy);

                byte[] secretPayload = "TOP_SECRET_WATCH_KEY_12345".getBytes(StandardCharsets.UTF_8);
                byte[] encOtr18 = buildOtrMessageFrame(1, true, true, 1, 3, 1, 91L, secretPayload);
                byte[] encOtr17 = buildOtrEncryptedMessageFrame(1, true, false, 1, 300, 92L, secretPayload);
                byte[] enc05 = buildRawSocketPairFrame(0x05, concatU32(93L, secretPayload));

                // ErrorMessage (0x26) carrying common header + topic + secret payload
                IdsSocketPairCodec.DataMessage errLike = new IdsSocketPairCodec.DataMessage(
                        94L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                        NanoRegistryClassDCodec.SERVICE, secretPayload, null);
                byte[] errFrame = IdsSocketPairCodec.encodeData(errLike);
                errFrame[0] = 0x26; // ErrorMessage opcode
                errLike.destroy();

                List<IdsUtunSession.Event> allEvents = new ArrayList<>();
                List<byte[]> allOut = new ArrayList<>();
                for (byte[] frame : List.of(encOtr18, encOtr17, enc05, errFrame)) {
                    for (byte[] seg : watchUrg.send(frame)) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                            allEvents.addAll(s.events());
                            allOut.addAll(s.outboundPayloads());
                        }
                    }
                }

                assertEquals(2, allEvents.stream()
                        .filter(e -> e.kind() == IdsUtunSession.EventKind.SOCKETPAIR_OTR_RX).count());
                assertEquals(2, allEvents.stream()
                        .filter(e -> e.kind() == IdsUtunSession.EventKind.SOCKETPAIR_UNKNOWN_RX).count());
                assertTrue("ErrorMessage (0x26) must log topic safely",
                        allEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.SOCKETPAIR_UNKNOWN_RX
                                && e.summary().contains("0x26(ErrorMessage)")
                                && e.summary().contains("topic=" + NanoRegistryClassDCodec.SERVICE)));
                for (IdsUtunSession.Event e : allEvents) {
                    assertFalse("Must never leak secret plaintext in event logs",
                            e.summary().contains("TOP_SECRET"));
                    assertFalse("Must never leak secret hex in event logs",
                            e.summary().toUpperCase(Locale.ROOT).contains("544F50"));
                }
                List<IdsSocketPairCodec.Message> replies = decodeSocketPairFromWire(watchUrg, watchSp, allOut);
                assertTrue("ErrorMessage (0x26) must ACK seq=94",
                        replies.stream().anyMatch(m -> {
                            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                            try {
                                return inner instanceof IdsSocketPairCodec.AckMessage ack && ack.sequence == 94L;
                            } finally {
                                if (inner != m && inner != null) inner.destroy();
                            }
                        }));
                replies.forEach(IdsSocketPairCodec.Message::destroy);
                assertTrue("diagnosticSummary must report otrRx=2 unkSpRx=2",
                        session.diagnosticSummary().contains("otrRx=2 unkSpRx=2"));
            }
        }
    }

    @Test
    public void fragmentedOtrActivationDataWrapsEach0x15FragmentInside0x18OtrEnvelope() {
        // Watch3,4 running watchOS 5.3 (16U569): ctrlVer=5, capFlags=0xFF, svcMin=7 (Issue #24 profile).
        try (LegacyOtrUrgentFixture fixture = openWatchOs53UrgentFixture(14221, 71000L, 81000L);
             IdsSocketPairCodec.FragmentReassembler watchFragReassembler =
                     new IdsSocketPairCodec.FragmentReassembler()) {
            // Watch sends ProxyActivation (leg=ACTIVATION) wrapped in plaintext 0x18.
            byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationArchiveCodecTest.FOUNDATION_REQUEST_ARCHIVE);
            PbBridgeCodec.ActivationFetchRequest fetch = new PbBridgeCodec.ActivationFetchRequest(archivedReq);
            IdsSocketPairCodec.ProtobufMessage fetchEnv = PbBridgeCodec.envelope(
                    120L, 13, IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    PbBridgeCodec.SERVICE, fetch, null);
            byte[] watchOtrFetch = buildOtrMessageFrame(
                    1, false, false, 1, 3, 13, 120L, IdsSocketPairCodec.encodeProtobuf(fetchEnv));
            fetchEnv.destroy();
            fetch.destroy();
            sendWatchAndDecode(fixture.session, fixture.watchUrg, fixture.watchSp, watchOtrFetch, 1300L)
                    .forEach(IdsSocketPairCodec.Message::destroy);

            IdsUtunSession.PendingActivationRequest pending = fixture.session.pollPendingActivationRequest();
            assertNotNull("ProxyActivation inside 0x18 must enqueue PendingActivationRequest", pending);
            assertEquals(IdsUtunSession.ActivationLeg.ACTIVATION, pending.leg());

            // Exact payload sizes from Issue #24 watchOS 5.3 ACTIVATION response (9164B body + 944B headers).
            byte[] activationBody = new byte[9164];
            byte[] archivedHeaders = new byte[944];
            for (int i = 0; i < activationBody.length; i++) {
                activationBody[i] = (byte) ((i * 31 + 7) & 0xFF);
            }
            for (int i = 0; i < archivedHeaders.length; i++) {
                archivedHeaders[i] = (byte) ((i * 17 + 3) & 0xFF);
            }

            long expectedSeq;
            try (pending;
                 IdsUtunSession.StepResult deliverStep = fixture.session.deliverActivationProxyResponse(
                         pending.attempt(), pending.leg(), activationBody, archivedHeaders, 1400L)) {
                assertTrue("ActivationData TX must log otr=true fragments=2",
                        deliverStep.events().stream().anyMatch(e ->
                                e.kind() == IdsUtunSession.EventKind.STAGE3_PBBRIDGE_TX
                                        && e.summary().contains("leg=ACTIVATION")
                                        && e.summary().contains("otr=true")
                                        && e.summary().contains("fragments=2")));

                List<IdsSocketPairCodec.Message> wireFrames =
                        decodeSocketPairFromWire(fixture.watchUrg, fixture.watchSp, deliverStep.outboundPayloads());
                assertEquals("Oversized OTR ActivationData must emit exactly 2 outer 0x18 frames", 2, wireFrames.size());

                long fragId = -1L;
                int otrStreamId = -1;
                long otrSeq = -1L;
                IdsSocketPairCodec.Message reassembled = null;

                // Simulate Apple's exact IDSSocketPairConnection _processIncomingMessage: order:
                // 1) unwrap outer 0x18 OTRMessage FIRST,
                // 2) reassemble inner 0x15 FragmentedMessage SECOND.
                for (int i = 0; i < wireFrames.size(); i++) {
                    IdsSocketPairCodec.Message frame = wireFrames.get(i);
                    assertTrue("Fragment " + i + " MUST be wrapped inside outer 0x18 OTRMessage (never bare 0x15)",
                            frame instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18);
                    IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) frame;
                    byte[] body = otr.copyBody();
                    assertEquals("Plaintext OTR header ver=1 enc=0 shouldEnc=0", 0x01, body[0] & 0xFF);
                    assertEquals("PBBridge on Urgent lane must be prio=300 (3<<6) | protClass=0 (Class C)",
                            0xC0, body[1] & 0xFF);
                    int sid = ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
                    long seq = ((body[4] & 0xFFL) << 24)
                            | ((body[5] & 0xFFL) << 16)
                            | ((body[6] & 0xFFL) << 8)
                            | (body[7] & 0xFFL);
                    if (i == 0) {
                        otrStreamId = sid;
                        otrSeq = seq;
                        assertEquals("First 0x15 fragment wire frame must be exactly FRAGMENT_FRAME_LIMIT (8000B)",
                                IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT, body.length - 8);
                    } else {
                        assertEquals("All OTR fragments must carry the same streamId", otrStreamId, sid);
                        assertEquals("All OTR fragments must carry the same sequenceNumber", otrSeq, seq);
                    }

                    IdsSocketPairCodec.Message inner = unwrapPlaintextOtr(otr);
                    assertTrue("Outer 0x18 must wrap inner 0x15 FragmentMessage",
                            inner instanceof IdsSocketPairCodec.FragmentMessage);
                    IdsSocketPairCodec.FragmentMessage frag = (IdsSocketPairCodec.FragmentMessage) inner;
                    try {
                        assertEquals(i, frag.fragmentIndex);
                        assertEquals(2, frag.totalFragmentCount);
                        if (i == 0) {
                            fragId = frag.fragmentedMessageId;
                        } else {
                            assertEquals(fragId, frag.fragmentedMessageId);
                        }
                        IdsSocketPairCodec.Message maybeDone = watchFragReassembler.accept(frag);
                        if (i == 0) {
                            assertEquals(null, maybeDone);
                        } else {
                            reassembled = maybeDone;
                        }
                    } finally {
                        frag.destroy();
                    }
                }
                wireFrames.forEach(IdsSocketPairCodec.Message::destroy);

                assertNotNull("Watch must reassemble complete ProtobufMessage from 0x18(0x15) fragments", reassembled);
                try {
                    assertTrue("Reassembled inner message must be ProtobufMessage (not nested 0x18!)",
                            reassembled instanceof IdsSocketPairCodec.ProtobufMessage);
                    IdsSocketPairCodec.ProtobufMessage pb = (IdsSocketPairCodec.ProtobufMessage) reassembled;
                    assertEquals(PbBridgeCodec.TYPE_PROXY_ACTIVATION, pb.protobufType);
                    assertFalse(pb.response);
                    assertEquals(otrSeq, pb.sequence);
                    expectedSeq = pb.sequence;
                    PbBridgeCodec.ActivationData decoded = PbBridgeCodec.decodeActivationData(pb.payload);
                    try {
                        assertArrayEquals("Reassembled activation body must match byte-for-byte",
                                activationBody, decoded.activationData());
                        assertArrayEquals("Reassembled activation headers must match byte-for-byte",
                                archivedHeaders, decoded.archivedResponseHeaders());
                    } finally {
                        decoded.destroy();
                    }
                } finally {
                    reassembled.destroy();
                }
            }

            // Watch ACKs the reassembled ActivationData sequence inside plaintext 0x18.
            byte[] watchAck = buildOtrMessageFrame(
                    1, false, false, 0, 3, 0, 0L, IdsSocketPairCodec.encodeAck(expectedSeq, false));
            List<IdsUtunSession.Event> ackEvents = new ArrayList<>();
            for (byte[] seg : fixture.watchUrg.send(watchAck)) {
                try (IdsUtunSession.StepResult ackStep = fixture.session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1450L)) {
                    ackEvents.addAll(ackStep.events());
                }
            }
            assertTrue("Watch OTR AckMessage must confirm ActivationData leg=ACTIVATION",
                    ackEvents.stream().anyMatch(e ->
                            e.kind() == IdsUtunSession.EventKind.STAGE3_PBBRIDGE_RX
                                    && e.summary().contains("Watch ACKed ActivationData leg=ACTIVATION seq=" + expectedSeq)));
        }
    }

    @Test
    public void inboundFragmentedOtr0x18ReassemblesAndAcksOnlyOnceOnCompletion() {
        try (LegacyOtrUrgentFixture fixture = openWatchOs53UrgentFixture(14222, 72000L, 82000L)) {
            // Build an oversized (> 8000B) Watch PropertiesChanged ProtobufMessage, fragment into 0x15,
            // and wrap each 0x15 inside 0x18(seq=250) exactly like Apple's IDSSocketPairConnection.
            byte[] bigBlob = new byte[9000];
            Arrays.fill(bigBlob, (byte) 0x5A);
            NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property(
                                    "productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch3,4")),
                            new NanoRegistryPropertyCodec.Property(
                                    "largeBlob", NanoRegistryPropertyCodec.PropertyValue.data(bigBlob))),
                    700_000_002.0);
            IdsSocketPairCodec.ProtobufMessage watchPropsEnv = NanoRegistryPropertyCodec.envelope(
                    250L, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
            byte[] encodedProps = IdsSocketPairCodec.encodeProtobuf(watchPropsEnv);
            watchPropsEnv.destroy();
            watchProps.destroy();

            List<byte[]> frags = IdsSocketPairCodec.fragment(9L, encodedProps);
            assertEquals(2, frags.size());

            // Fragment 0/2: must NOT send premature AckMessage(250) and must NOT mark properties received yet.
            byte[] otrFrag0 = buildOtrMessageFrame(1, false, false, 1, 3, 2, 250L, frags.get(0));
            List<IdsSocketPairCodec.Message> afterFrag0 =
                    sendWatchAndDecode(fixture.session, fixture.watchUrg, fixture.watchSp, otrFrag0, 1400L);
            assertFalse("Incomplete fragment 0/2 must not mark watch properties received",
                    fixture.session.watchPropertiesReceived());
            assertEquals("Incomplete OTR fragment 0/2 must NOT send premature AckMessage(250)",
                    0L, countOtrAcks(afterFrag0, 250L, false));
            afterFrag0.forEach(IdsSocketPairCodec.Message::destroy);

            // Fragment 1/2: must reassemble, record watch properties, and send EXACTLY ONE AckMessage(250) in 0x18.
            byte[] otrFrag1 = buildOtrMessageFrame(1, false, false, 1, 3, 2, 250L, frags.get(1));
            List<IdsSocketPairCodec.Message> afterFrag1 =
                    sendWatchAndDecode(fixture.session, fixture.watchUrg, fixture.watchSp, otrFrag1, 1450L);
            assertTrue("Completed 0x18(0x15) fragments must deliver reassembled PropertiesChanged",
                    fixture.session.watchPropertiesReceived());
            assertEquals("Completed OTR fragmented message must send exactly ONE AckMessage(250)",
                    1L, countOtrAcks(afterFrag1, 250L, true));
            afterFrag1.forEach(IdsSocketPairCodec.Message::destroy);
        }
    }

    private static LegacyOtrUrgentFixture openWatchOs53UrgentFixture(
            int urgentLocalPort, long ctrlIsn, long urgentIsn) {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
        Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, ctrlIsn);
        IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
        Ipv6TcpStream watchUrg = null;
        IdsSocketPairCodec.StreamDecoder watchSp = null;
        try {
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(p, 1060L)) { }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            try {
                for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                        feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                    }
                }
            } finally {
                watchHello.destroy();
            }

            IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    urgentLocalPort, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
            try {
                for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                        feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                    }
                }
            } finally {
                setupUrg.destroy();
            }

            watchUrg = Ipv6TcpStream.active(zero, zero, urgentLocalPort, 1025, urgentIsn);
            watchSp = new IdsSocketPairCodec.StreamDecoder();
            List<byte[]> synAckUrg;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                synAckUrg = s.outboundPayloads();
            }
            List<byte[]> initOut = new ArrayList<>();
            for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                    initOut.addAll(s.outboundPayloads());
                }
            }
            for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                    initOut.addAll(s.outboundPayloads());
                }
            }
            decodeSocketPairFromWire(watchUrg, watchSp, initOut)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            return new LegacyOtrUrgentFixture(session, watchCtrl, watchCtrlDec, watchUrg, watchSp);
        } catch (RuntimeException failure) {
            if (watchSp != null) watchSp.close();
            if (watchUrg != null) watchUrg.close();
            watchCtrlDec.close();
            watchCtrl.close();
            session.close();
            throw failure;
        }
    }

    @Test
    public void watchOs53PairedSyncUsesPreferencessyncWithClassDOtrAndLogsAppAcks() {
        SecureRandom rng = new SecureRandom();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        UUID phoneIdsUuid = UUID.randomUUID();
        byte[] realBundle;
        try (IdsMessageProtectionIdentity mp = IdsMessageProtectionIdentity.generate(rng)) {
            realBundle = IdsMessageProtectionIdentity.bindPublicBundle(mp.publicBundle(), phoneIdsUuid.toString());
        }
        try (LegacyOtrUrgentFixture fx = openWatchOs53OtrFixture(
                rng, phoneIdsUuid, phoneBtAddr, realBundle, false, true, false)) {
            // 1. Watch3,4 (16U569) sends legacy PropertiesChanged with NRMiniUUIDSet lacking 36A0EB23.
            NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property("productType",
                                    NanoRegistryPropertyCodec.PropertyValue.string("Watch3,4")),
                            new NanoRegistryPropertyCodec.Property("systemBuildVersion",
                                    NanoRegistryPropertyCodec.PropertyValue.string("16U569")),
                            new NanoRegistryPropertyCodec.Property("capabilities",
                                    new NanoRegistryPropertyCodec.PropertyValue(
                                            null, null, null, new byte[]{0x01, 0x02, 0x03, 0x04},
                                            null, null, null, null, null, null, null, Boolean.TRUE)),
                            new NanoRegistryPropertyCodec.Property("preferredLanguages",
                                    NanoRegistryPropertyCodec.PropertyValue.array(
                                            List.of(NanoRegistryPropertyCodec.PropertyValue.string("en-US")))),
                            new NanoRegistryPropertyCodec.Property("currentUserLocale",
                                    NanoRegistryPropertyCodec.PropertyValue.string("en_US"))),
                    700_000_000.0);
            IdsSocketPairCodec.ProtobufMessage propsEnv = NanoRegistryPropertyCodec.envelope(
                    10L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
            List<IdsSocketPairCodec.Message> afterProps = sendWatchOtrAndDecode(
                    fx, 1, 12, 10L, IdsSocketPairCodec.encodeProtobuf(propsEnv), 1300L);
            propsEnv.destroy();
            watchProps.destroy();

            assertEquals("ABSENT", fx.session.pairedSyncCapabilityStatus());
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, fx.session.resolvedPairedSyncTopic());

            // 2. ACK CONFIGURE -> NORMAL -> ACK NORMAL -> ActivationSucceeded -> LanguageAndLocaleStatus -> ACK Normal(36).
            IdsSocketPairCodec.ProtobufMessage configureMsg = findOtrInnerProtobuf(
                    afterProps, NanoRegistryClassDCodec.TYPE_PAIRING_MODE, false);
            assertNotNull("Expected CONFIGURE in OTR", configureMsg);
            long configureSeq = configureMsg.sequence;
            afterProps.forEach(IdsSocketPairCodec.Message::destroy);

            List<IdsSocketPairCodec.Message> normalFrames = sendWatchOtrAndDecode(
                    fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(configureSeq, false), 1350L);
            IdsSocketPairCodec.ProtobufMessage normalMsg = findOtrInnerProtobuf(
                    normalFrames, NanoRegistryClassDCodec.TYPE_PAIRING_MODE, false);
            assertNotNull("Expected NORMAL in OTR", normalMsg);
            long normalSeq = normalMsg.sequence;
            normalFrames.forEach(IdsSocketPairCodec.Message::destroy);

            sendWatchOtrAndDecode(fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(normalSeq, false), 1400L)
                    .forEach(IdsSocketPairCodec.Message::destroy);

            // Watch reports BeganActivating(3) + ActivationSucceeded(4) + LanguageAndLocaleStatus(20, 1).
            PbBridgeCodec.BeganActivating began = new PbBridgeCodec.BeganActivating();
            IdsSocketPairCodec.ProtobufMessage beganEnv = PbBridgeCodec.envelope(
                    11L, 13, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT), PbBridgeCodec.SERVICE, began, null);
            sendWatchOtrAndDecode(fx, 1, 13, 11L, IdsSocketPairCodec.encodeProtobuf(beganEnv), 1450L)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            beganEnv.destroy();

            PbBridgeCodec.ActivationSucceeded actOk = new PbBridgeCodec.ActivationSucceeded();
            IdsSocketPairCodec.ProtobufMessage actOkEnv = PbBridgeCodec.envelope(
                    12L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, actOk, null);
            sendWatchOtrAndDecode(fx, 1, 13, 12L, IdsSocketPairCodec.encodeProtobuf(actOkEnv), 1500L)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            actOkEnv.destroy();
            assertTrue(fx.session.activationConfirmed());

            PbBridgeCodec.LanguageAndLocaleStatus langOk = new PbBridgeCodec.LanguageAndLocaleStatus(1);
            IdsSocketPairCodec.ProtobufMessage langOkEnv = PbBridgeCodec.envelope(
                    13L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, langOk, null);
            List<IdsSocketPairCodec.Message> afterLang = sendWatchOtrAndDecode(
                    fx, 1, 13, 13L, IdsSocketPairCodec.encodeProtobuf(langOkEnv), 1550L);
            langOkEnv.destroy();
            IdsSocketPairCodec.ProtobufMessage nrNormal = findOtrInnerProtobuf(
                    afterLang, PbBridgeCodec.TYPE_UPDATE_NANO_REGISTRY_NORMAL, false);
            assertNotNull("Expected UpdateNanoRegistryNormal(36)", nrNormal);
            long nrNormalSeq = nrNormal.sequence;
            afterLang.forEach(IdsSocketPairCodec.Message::destroy);

            // 3. ACK UpdateNanoRegistryNormal(36) -> verify initialSyncStarted uses preferencessync + Class D(2)!
            List<IdsSocketPairCodec.Message> prepFrames = sendWatchOtrAndDecode(
                    fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(nrNormalSeq, false), 1600L);
            OtrWrappedProtobuf buddyFinished = findOtrWrappedProtobuf(prepFrames, PbBridgeCodec.TYPE_PUSH_CONTROLLER);
            OtrWrappedProtobuf prepSync = findOtrWrappedProtobuf(prepFrames, PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC);
            OtrWrappedProtobuf psyStarted = findOtrWrappedProtobuf(prepFrames, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertNotNull("Must send PushBuddyFinished(3)", buddyFinished);
            assertEquals("PBBridge PushBuddyFinished must stay Class C(0)", 0, buddyFinished.protectionClass);
            assertNotNull("Must send PrepareInitialSync(21)", prepSync);
            assertEquals("PBBridge PrepareInitialSync must stay Class C(0)", 0, prepSync.protectionClass);
            assertNotNull("Must send PairedSync initialSyncStarted(0)", psyStarted);
            assertEquals("watchOS 5.3 initialSyncStarted must route to com.apple.private.alloy.preferencessync",
                    PairedSyncCodec.FALLBACK_SERVICE, psyStarted.pb.topic);
            assertEquals("com.apple.private.alloy.preferencessync must use OTR protectionClass=D(2)",
                    2, psyStarted.protectionClass);
            String prepUuid = prepSync.pb.messageUuid;
            prepFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 4. Watch replies PrepareInitialSyncResponse(18) -> BOTH PSY completion and past-initial-sync MUST use preferencessync + Class D(2)!
            PbBridgeCodec.PrepareInitialSyncResponse prepResp = new PbBridgeCodec.PrepareInitialSyncResponse();
            IdsSocketPairCodec.ProtobufMessage prepRespEnv = PbBridgeCodec.envelope(
                    14L, 13, 0, prepUuid, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, prepResp, null);
            List<IdsSocketPairCodec.Message> completionFrames = sendWatchOtrAndDecode(
                    fx, 1, 13, 14L, IdsSocketPairCodec.encodeProtobuf(prepRespEnv), 1650L);
            prepRespEnv.destroy();

            OtrWrappedProtobuf syncProgress = findOtrWrappedProtobuf(completionFrames, PbBridgeCodec.TYPE_UPDATE_SYNC_PROGRESS);
            assertNotNull("Must send UpdateSyncProgress(19)", syncProgress);
            assertEquals("PBBridge UpdateSyncProgress must stay Class C(0)", 0, syncProgress.protectionClass);

            List<OtrWrappedProtobuf> completionDefaults = findAllOtrWrappedProtobufs(
                    completionFrames, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals("Must publish both PSYWatchSyncState/ClientState and nanoprefsyncd past-initial-sync",
                    2, completionDefaults.size());
            OtrWrappedProtobuf psyDone = completionDefaults.get(0);
            OtrWrappedProtobuf npsDone = completionDefaults.get(1);
            assertEquals("watchOS 5.3 PSY completion must route to com.apple.private.alloy.preferencessync",
                    PairedSyncCodec.FALLBACK_SERVICE, psyDone.pb.topic);
            assertEquals("watchOS 5.3 PSY completion must use OTR protectionClass=D(2)", 2, psyDone.protectionClass);
            assertEquals("nanoprefsyncd past-initial-sync must route to com.apple.private.alloy.preferencessync",
                    PairedSyncCodec.FALLBACK_SERVICE, npsDone.pb.topic);
            assertEquals("nanoprefsyncd past-initial-sync must use OTR protectionClass=D(2)", 2, npsDone.protectionClass);

            PairedSyncCodec.UserDefaultsMessage decodedPsy = PairedSyncCodec.decodeInbound(psyDone.pb.payload);
            PairedSyncCodec.UserDefaultsMessage decodedNps = PairedSyncCodec.decodeInbound(npsDone.pb.payload);
            assertEquals(PairedSyncCodec.DOMAIN, decodedPsy.domain);
            assertEquals(PairedSyncCodec.NANOPREFSYNCD_DOMAIN, decodedNps.domain);
            decodedPsy.destroy();
            decodedNps.destroy();

            long psyDoneSeq = psyDone.pb.sequence;
            String psyDoneUuid = psyDone.pb.messageUuid;
            long npsDoneSeq = npsDone.pb.sequence;
            String npsDoneUuid = npsDone.pb.messageUuid;
            int psyStreamId = psyDone.pb.streamId;
            completionFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 5. Watch sends transport AckMessage + application AppAckMessage(0x07) for both -> logged & tracked!
            List<IdsUtunSession.Event> ackEvents = new ArrayList<>();
            for (long seq : new long[]{psyDoneSeq, npsDoneSeq}) {
                byte[] otrAck = buildOtrMessageFrame(1, false, false, 0, 3, 0, 0L, IdsSocketPairCodec.encodeAck(seq, false));
                for (byte[] seg : fx.watchUrg.send(otrAck)) {
                    try (IdsUtunSession.StepResult s = fx.session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1700L)) {
                        ackEvents.addAll(s.events());
                    }
                }
            }
            assertTrue("Must log Watch ACK for PairedSync initialSyncCompletion",
                    ackEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.STAGE3_PAIRED_SYNC_RX
                            && e.summary().contains("Watch ACKed PairedSync initialSyncCompletion seq=" + psyDoneSeq)));
            assertTrue("Must log Watch ACK for nanoprefsyncd past-initial-sync",
                    ackEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.STAGE3_PAIRED_SYNC_RX
                            && e.summary().contains("Watch ACKed nanoprefsyncd past-initial-sync seq=" + npsDoneSeq)));

            IdsSocketPairCodec.AppAckMessage psyAppAck = new IdsSocketPairCodec.AppAckMessage(
                    15L, psyStreamId, psyDoneUuid, PairedSyncCodec.FALLBACK_SERVICE);
            IdsSocketPairCodec.AppAckMessage npsAppAck = new IdsSocketPairCodec.AppAckMessage(
                    16L, psyStreamId, npsDoneUuid, PairedSyncCodec.FALLBACK_SERVICE);
            List<IdsUtunSession.Event> appAckEvents = new ArrayList<>();
            List<byte[]> appAckReplies = new ArrayList<>();
            for (IdsSocketPairCodec.AppAckMessage aa : List.of(psyAppAck, npsAppAck)) {
                byte[] raw = IdsSocketPairCodec.encodeAppAck(aa);
                byte[] otr = buildOtrMessageFrame(1, false, false, 2, 3, psyStreamId, aa.sequence, raw);
                for (byte[] seg : fx.watchUrg.send(otr)) {
                    try (IdsUtunSession.StepResult s = fx.session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1750L)) {
                        appAckEvents.addAll(s.events());
                        appAckReplies.addAll(s.outboundPayloads());
                    }
                }
                aa.destroy();
            }
            assertTrue(fx.session.pairedSyncCompletionAppAcked());
            assertTrue(fx.session.nanoPrefSyncCompletionAppAcked());
            assertTrue("Must log Watch AppAck for PairedSync initialSyncCompletion",
                    appAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.STAGE3_PAIRED_SYNC_RX
                            && e.summary().contains("Watch AppACKed PairedSync initialSyncCompletion")));
            assertTrue("Must log Watch AppAck for nanoprefsyncd past-initial-sync",
                    appAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.STAGE3_PAIRED_SYNC_RX
                            && e.summary().contains("Watch AppACKed nanoprefsyncd past-initial-sync")));
            List<IdsSocketPairCodec.Message> phoneAckForAppAcks =
                    decodeSocketPairFromWire(fx.watchUrg, fx.watchSp, appAckReplies);
            assertEquals("Phone must transport-ACK Watch AppAck(15)",
                    1L, countOtrAcks(phoneAckForAppAcks, 15L, true));
            assertEquals("Phone must transport-ACK Watch AppAck(16)",
                    1L, countOtrAcks(phoneAckForAppAcks, 16L, true));
            phoneAckForAppAcks.forEach(IdsSocketPairCodec.Message::destroy);
        }
    }

    @Test
    public void watchAdvertisingPairedSyncCapabilityRoutesPsyToPreferredClassCAndPastInitialSyncToClassD() {
        SecureRandom rng = new SecureRandom();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        UUID phoneIdsUuid = UUID.randomUUID();
        byte[] realBundle;
        try (IdsMessageProtectionIdentity mp = IdsMessageProtectionIdentity.generate(rng)) {
            realBundle = IdsMessageProtectionIdentity.bindPublicBundle(mp.publicBundle(), phoneIdsUuid.toString());
        }
        try (LegacyOtrUrgentFixture fx = openWatchOs53OtrFixture(
                rng, phoneIdsUuid, phoneBtAddr, realBundle, false, true, false)) {
            // Watch advertises capability 36a0eb23-e045-4e99-9d71-8fb9a853ada7 -> PREFERRED_SERVICE (Class C) for PSY!
            NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property("productType",
                                    NanoRegistryPropertyCodec.PropertyValue.string("Watch5,4")),
                            new NanoRegistryPropertyCodec.Property("systemBuildVersion",
                                    NanoRegistryPropertyCodec.PropertyValue.string("17S84")),
                            new NanoRegistryPropertyCodec.Property("capabilities",
                                    NanoRegistryUuidSetCodec.encode(List.of("36a0eb23-e045-4e99-9d71-8fb9a853ada7")))),
                    700_000_000.0);
            IdsSocketPairCodec.ProtobufMessage propsEnv = NanoRegistryPropertyCodec.envelope(
                    10L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
            List<IdsSocketPairCodec.Message> afterProps = sendWatchOtrAndDecode(
                    fx, 1, 12, 10L, IdsSocketPairCodec.encodeProtobuf(propsEnv), 1300L);
            propsEnv.destroy();
            watchProps.destroy();

            assertEquals("PRESENT", fx.session.pairedSyncCapabilityStatus());
            assertEquals(PairedSyncCodec.PREFERRED_SERVICE, fx.session.resolvedPairedSyncTopic());

            IdsSocketPairCodec.ProtobufMessage configureMsg = findOtrInnerProtobuf(
                    afterProps, NanoRegistryClassDCodec.TYPE_PAIRING_MODE, false);
            assertNotNull(configureMsg);
            long configureSeq = configureMsg.sequence;
            afterProps.forEach(IdsSocketPairCodec.Message::destroy);

            List<IdsSocketPairCodec.Message> normalFrames = sendWatchOtrAndDecode(
                    fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(configureSeq, false), 1350L);
            long normalSeq = findOtrInnerProtobuf(normalFrames, NanoRegistryClassDCodec.TYPE_PAIRING_MODE, false).sequence;
            normalFrames.forEach(IdsSocketPairCodec.Message::destroy);
            sendWatchOtrAndDecode(fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(normalSeq, false), 1400L)
                    .forEach(IdsSocketPairCodec.Message::destroy);

            PbBridgeCodec.BeganActivating began = new PbBridgeCodec.BeganActivating();
            IdsSocketPairCodec.ProtobufMessage beganEnv = PbBridgeCodec.envelope(
                    11L, 13, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT), PbBridgeCodec.SERVICE, began, null);
            sendWatchOtrAndDecode(fx, 1, 13, 11L, IdsSocketPairCodec.encodeProtobuf(beganEnv), 1450L)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            beganEnv.destroy();

            PbBridgeCodec.ActivationSucceeded actOk = new PbBridgeCodec.ActivationSucceeded();
            IdsSocketPairCodec.ProtobufMessage actOkEnv = PbBridgeCodec.envelope(
                    12L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, actOk, null);
            sendWatchOtrAndDecode(fx, 1, 13, 12L, IdsSocketPairCodec.encodeProtobuf(actOkEnv), 1500L)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            actOkEnv.destroy();

            PbBridgeCodec.LanguageAndLocaleStatus langOk = new PbBridgeCodec.LanguageAndLocaleStatus(1);
            IdsSocketPairCodec.ProtobufMessage langOkEnv = PbBridgeCodec.envelope(
                    13L, 13, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, langOk, null);
            List<IdsSocketPairCodec.Message> afterLang = sendWatchOtrAndDecode(
                    fx, 1, 13, 13L, IdsSocketPairCodec.encodeProtobuf(langOkEnv), 1550L);
            langOkEnv.destroy();
            long nrNormalSeq = findOtrInnerProtobuf(afterLang, PbBridgeCodec.TYPE_UPDATE_NANO_REGISTRY_NORMAL, false).sequence;
            afterLang.forEach(IdsSocketPairCodec.Message::destroy);

            List<IdsSocketPairCodec.Message> prepFrames = sendWatchOtrAndDecode(
                    fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(nrNormalSeq, false), 1600L);
            OtrWrappedProtobuf psyStarted = findOtrWrappedProtobuf(prepFrames, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            OtrWrappedProtobuf prepSync = findOtrWrappedProtobuf(prepFrames, PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC);
            assertNotNull(psyStarted);
            assertEquals(PairedSyncCodec.PREFERRED_SERVICE, psyStarted.pb.topic);
            assertEquals("preferencessync.pairedsync must use Class C(0)", 0, psyStarted.protectionClass);
            String prepUuid = prepSync.pb.messageUuid;
            prepFrames.forEach(IdsSocketPairCodec.Message::destroy);

            PbBridgeCodec.PrepareInitialSyncResponse prepResp = new PbBridgeCodec.PrepareInitialSyncResponse();
            IdsSocketPairCodec.ProtobufMessage prepRespEnv = PbBridgeCodec.envelope(
                    14L, 13, 0, prepUuid, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, prepResp, null);
            List<IdsSocketPairCodec.Message> completionFrames = sendWatchOtrAndDecode(
                    fx, 1, 13, 14L, IdsSocketPairCodec.encodeProtobuf(prepRespEnv), 1650L);
            prepRespEnv.destroy();

            List<OtrWrappedProtobuf> completionDefaults = findAllOtrWrappedProtobufs(
                    completionFrames, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals(2, completionDefaults.size());
            assertEquals(PairedSyncCodec.PREFERRED_SERVICE, completionDefaults.get(0).pb.topic);
            assertEquals("PSY completion on .pairedsync must use Class C(0)", 0, completionDefaults.get(0).protectionClass);
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, completionDefaults.get(1).pb.topic);
            assertEquals("nanoprefsyncd past-initial-sync must ALWAYS use Class D(2)", 2, completionDefaults.get(1).protectionClass);
            completionFrames.forEach(IdsSocketPairCodec.Message::destroy);
        }
    }

    @Test
    public void legacyReconnectResumesPostActivationPairedSyncWhenSessionStoppedBeforeSyncComplete() {
        SecureRandom rng = new SecureRandom();
        byte[] phoneBtAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        UUID phoneIdsUuid = UUID.randomUUID();

        // 1. Reconnect with resumePostActivationSync=true (e.g. saved durable state == ACTIVATION_CONFIRMED).
        try (LegacyOtrUrgentFixture fx = openWatchOs53OtrFixture(
                rng, phoneIdsUuid, phoneBtAddr, null, true, false, true)) {
            NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property("productType",
                                    NanoRegistryPropertyCodec.PropertyValue.string("Watch3,4")),
                            new NanoRegistryPropertyCodec.Property("systemBuildVersion",
                                    NanoRegistryPropertyCodec.PropertyValue.string("16U569"))),
                    700_000_000.0);
            IdsSocketPairCodec.ProtobufMessage propsEnv = NanoRegistryPropertyCodec.envelope(
                    10L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
            List<IdsSocketPairCodec.Message> afterProps = sendWatchOtrAndDecode(
                    fx, 1, 12, 10L, IdsSocketPairCodec.encodeProtobuf(propsEnv), 1300L);
            propsEnv.destroy();
            watchProps.destroy();

            assertTrue("Must NOT send PairingMode CONFIGURE/NORMAL on reconnect",
                    findOtrWrappedProtobuf(afterProps, NanoRegistryClassDCodec.TYPE_PAIRING_MODE) == null);
            assertTrue("Must NOT re-push PushBuddyFinished on reconnect",
                    findOtrWrappedProtobuf(afterProps, PbBridgeCodec.TYPE_PUSH_CONTROLLER) == null);
            OtrWrappedProtobuf psyStarted = findOtrWrappedProtobuf(afterProps, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertNotNull("Resume-sync reconnect must publish initialSyncStarted first", psyStarted);
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, psyStarted.pb.topic);
            assertEquals(2, psyStarted.protectionClass);
            long startedSeq = psyStarted.pb.sequence;
            afterProps.forEach(IdsSocketPairCodec.Message::destroy);

            // Watch ACKs initialSyncStarted -> Phone immediately publishes UpdateSyncProgress(1.0,3) + completion + past-initial-sync on Class D(2)!
            List<IdsSocketPairCodec.Message> completionFrames = sendWatchOtrAndDecode(
                    fx, 0, 0, 0L, IdsSocketPairCodec.encodeAck(startedSeq, false), 1350L);
            assertTrue(fx.session.pairedSyncSent());
            assertNotNull("Resume-sync reconnect must send UpdateSyncProgress(1.0,3)",
                    findOtrWrappedProtobuf(completionFrames, PbBridgeCodec.TYPE_UPDATE_SYNC_PROGRESS));
            List<OtrWrappedProtobuf> completionDefaults = findAllOtrWrappedProtobufs(
                    completionFrames, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertEquals(2, completionDefaults.size());
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, completionDefaults.get(0).pb.topic);
            assertEquals(2, completionDefaults.get(0).protectionClass);
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, completionDefaults.get(1).pb.topic);
            assertEquals(2, completionDefaults.get(1).protectionClass);
            completionFrames.forEach(IdsSocketPairCodec.Message::destroy);
        }

        // 2. Normal operational reconnect (resumePostActivationSync=false) must NOT emit PairedSync!
        try (LegacyOtrUrgentFixture fx = openWatchOs53OtrFixture(
                rng, phoneIdsUuid, phoneBtAddr, null, true, false, false)) {
            NanoRegistryPropertyCodec.PropertiesChanged watchProps = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(new NanoRegistryPropertyCodec.Property("productType",
                            NanoRegistryPropertyCodec.PropertyValue.string("Watch3,4"))),
                    700_000_000.0);
            IdsSocketPairCodec.ProtobufMessage propsEnv = NanoRegistryPropertyCodec.envelope(
                    10L, 12, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE, watchProps, null);
            List<IdsSocketPairCodec.Message> afterProps = sendWatchOtrAndDecode(
                    fx, 1, 12, 10L, IdsSocketPairCodec.encodeProtobuf(propsEnv), 1300L);
            propsEnv.destroy();
            watchProps.destroy();
            assertFalse("Normal reconnect must not re-publish PairedSync", fx.session.pairedSyncSent());
            assertTrue(findAllOtrWrappedProtobufs(afterProps, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS).isEmpty());
            afterProps.forEach(IdsSocketPairCodec.Message::destroy);
        }
    }

    private record OtrWrappedProtobuf(int protectionClass, int priorityCode, IdsSocketPairCodec.ProtobufMessage pb) {}

    private static LegacyOtrUrgentFixture openWatchOs53OtrFixture(
            SecureRandom rng,
            UUID phoneIdsUuid,
            byte[] phoneBtAddr,
            byte[] realBundle,
            boolean reconnectMode,
            boolean commitAuthorized,
            boolean resumePostActivationSync) {
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        IdsUtunSession session = IdsUtunSession.create(
                rng, phoneIdsUuid, phoneBtAddr, realBundle,
                reconnectMode, commitAuthorized, resumePostActivationSync, 1000L);
        Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 51000L);
        IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
        Ipv6TcpStream watchUrg = null;
        IdsSocketPairCodec.StreamDecoder watchSp = null;
        try {
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(p, 1060L)) {
                }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            try {
                for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                        feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                    }
                }
            } finally {
                watchHello.destroy();
            }
            IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    14221, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
            try {
                for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                        feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                    }
                }
            } finally {
                setupUrg.destroy();
            }
            watchUrg = Ipv6TcpStream.active(zero, zero, 14221, 1025, 61000L);
            watchSp = new IdsSocketPairCodec.StreamDecoder();
            List<byte[]> synAckUrg;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                synAckUrg = s.outboundPayloads();
            }
            List<byte[]> initOut = new ArrayList<>();
            for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                    initOut.addAll(s.outboundPayloads());
                }
            }
            for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                    initOut.addAll(s.outboundPayloads());
                }
            }
            decodeSocketPairFromWire(watchUrg, watchSp, initOut)
                    .forEach(IdsSocketPairCodec.Message::destroy);
            return new LegacyOtrUrgentFixture(session, watchCtrl, watchCtrlDec, watchUrg, watchSp);
        } catch (RuntimeException failure) {
            if (watchSp != null) watchSp.close();
            if (watchUrg != null) watchUrg.close();
            watchCtrlDec.close();
            watchCtrl.close();
            session.close();
            throw failure;
        }
    }

    private static List<IdsSocketPairCodec.Message> sendWatchOtrAndDecode(
            LegacyOtrUrgentFixture fx,
            int protClass,
            int streamId,
            long seq,
            byte[] innerSocketPairFrame,
            long nowMs) {
        byte[] otr = buildOtrMessageFrame(1, false, false, protClass, 3, streamId, seq, innerSocketPairFrame);
        return sendWatchAndDecode(fx.session, fx.watchUrg, fx.watchSp, otr, nowMs);
    }

    private static List<OtrWrappedProtobuf> findAllOtrWrappedProtobufs(
            List<IdsSocketPairCodec.Message> frames, int protobufType) {
        List<OtrWrappedProtobuf> found = new ArrayList<>();
        for (IdsSocketPairCodec.Message m : frames) {
            if (m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
                byte[] body = unk.copyBody();
                if (body.length > 8 && (body[0] & 0x80) == 0) {
                    int protClass = body[1] & 0x03;
                    int prioCode = (body[1] >>> 6) & 0x03;
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(Arrays.copyOfRange(body, 8, body.length));
                    if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb && pb.protobufType == protobufType) {
                        found.add(new OtrWrappedProtobuf(protClass, prioCode, pb));
                    } else if (inner != null) {
                        inner.destroy();
                    }
                }
            }
        }
        return found;
    }

    private static OtrWrappedProtobuf findOtrWrappedProtobuf(
            List<IdsSocketPairCodec.Message> frames, int protobufType) {
        List<OtrWrappedProtobuf> all = findAllOtrWrappedProtobufs(frames, protobufType);
        if (all.isEmpty()) {
            return null;
        }
        for (int i = 1; i < all.size(); i++) {
            all.get(i).pb.destroy();
        }
        return all.get(0);
    }

    private static IdsSocketPairCodec.ProtobufMessage findOtrInnerProtobuf(
            List<IdsSocketPairCodec.Message> frames, int protobufType, boolean response) {
        for (IdsSocketPairCodec.Message m : frames) {
            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
            if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb
                    && pb.protobufType == protobufType
                    && pb.response == response) {
                return pb;
            }
            if (inner != null && inner != m) {
                inner.destroy();
            }
        }
        return null;
    }

    private static long countOtrAcks(
            List<IdsSocketPairCodec.Message> frames, long expectedSeq, boolean requireOtr0x18) {
        return frames.stream().filter(m -> {
            if (requireOtr0x18 && !(m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18)) {
                return false;
            }
            IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
            try {
                return inner instanceof IdsSocketPairCodec.AckMessage ack && ack.sequence == expectedSeq;
            } finally {
                if (inner != m && inner != null) inner.destroy();
            }
        }).count();
    }

    private static final class LegacyOtrUrgentFixture implements AutoCloseable {
        final IdsUtunSession session;
        final Ipv6TcpStream watchCtrl;
        final IdsControlChannelCodec.StreamDecoder watchCtrlDec;
        final Ipv6TcpStream watchUrg;
        final IdsSocketPairCodec.StreamDecoder watchSp;

        LegacyOtrUrgentFixture(
                IdsUtunSession session,
                Ipv6TcpStream watchCtrl,
                IdsControlChannelCodec.StreamDecoder watchCtrlDec,
                Ipv6TcpStream watchUrg,
                IdsSocketPairCodec.StreamDecoder watchSp) {
            this.session = session;
            this.watchCtrl = watchCtrl;
            this.watchCtrlDec = watchCtrlDec;
            this.watchUrg = watchUrg;
            this.watchSp = watchSp;
        }

        @Override
        public void close() {
            watchSp.close();
            watchUrg.close();
            watchCtrlDec.close();
            watchCtrl.close();
            session.close();
        }
    }

    private static IdsSocketPairCodec.Message unwrapPlaintextOtr(IdsSocketPairCodec.UnknownMessage unk) {
        if (unk == null || unk.command != 0x18) {
            return null;
        }
        byte[] body = unk.copyBody();
        if (body.length <= 8 || (body[0] & 0x80) != 0) {
            return null;
        }
        return IdsSocketPairCodec.decode(java.util.Arrays.copyOfRange(body, 8, body.length));
    }

    private static IdsSocketPairCodec.Message unwrapPlaintextOtrIfWrapped(IdsSocketPairCodec.Message msg) {
        if (msg instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
            return unwrapPlaintextOtr(unk);
        }
        return msg;
    }

    private static byte[] buildCompressionRequest(
            int unk, int remoteCid, long seq, long ack,
            String remoteGuid, String localGuid, String account, String service, String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(IdsControlChannelCodec.TYPE_COMPRESSION_REQUEST);
        byte[] r = remoteGuid.getBytes(StandardCharsets.UTF_8);
        byte[] l = localGuid.getBytes(StandardCharsets.UTF_8);
        byte[] a = account.getBytes(StandardCharsets.UTF_8);
        byte[] s = service.getBytes(StandardCharsets.UTF_8);
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        writeU16(out, r.length);
        writeU16(out, l.length);
        writeU16(out, a.length);
        writeU16(out, s.length);
        writeU16(out, n.length);
        writeU16(out, unk);
        writeU16(out, remoteCid);
        writeU32(out, seq);
        writeU32(out, ack);
        out.writeBytes(r);
        out.writeBytes(l);
        out.writeBytes(a);
        out.writeBytes(s);
        out.writeBytes(n);
        return out.toByteArray();
    }

    private static byte[] buildOtrMessageFrame(
            int version, boolean encrypted, boolean shouldEncrypt,
            int protectionClass, int priorityCode, int streamId, long sequence, byte[] payload) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(8 + payload.length);
        int v = (version & 0x0F) | (shouldEncrypt ? 0x40 : 0) | (encrypted ? 0x80 : 0);
        int p = (protectionClass & 0x03) | ((priorityCode & 0x03) << 6);
        body.write(v);
        body.write(p);
        writeU16(body, streamId);
        writeU32(body, sequence);
        body.writeBytes(payload);
        return buildRawSocketPairFrame(0x18, body.toByteArray());
    }

    private static byte[] buildOtrEncryptedMessageFrame(
            int version, boolean encrypted, boolean fileTransfer,
            int streamId, int priority, long sequence, byte[] payload) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(10 + payload.length);
        body.write((version & 0x7F) | (encrypted ? 0x80 : 0));
        body.write(fileTransfer ? 1 : 0);
        writeU16(body, streamId);
        writeU16(body, priority);
        writeU32(body, sequence);
        body.writeBytes(payload);
        return buildRawSocketPairFrame(0x17, body.toByteArray());
    }

    private static byte[] buildRawSocketPairFrame(int cmd, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(5 + body.length);
        out.write(cmd & 0xFF);
        writeU32(out, body.length);
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static byte[] concatU32(long v, byte[] tail) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + tail.length);
        writeU32(out, v);
        out.writeBytes(tail);
        return out.toByteArray();
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, long v) {
        out.write((int) ((v >>> 24) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) (v & 0xFF));
    }

    private static List<IdsSocketPairCodec.Message> sendWatchAndDecode(
            IdsUtunSession session,
            Ipv6TcpStream watchTcp,
            IdsSocketPairCodec.StreamDecoder watchDecoder,
            byte[] socketPairFrame,
            long nowMs) {
        List<byte[]> out = new ArrayList<>();
        for (byte[] seg : watchTcp.send(socketPairFrame)) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs)) {
                out.addAll(s.outboundPayloads());
            }
        }
        return decodeSocketPairFromWire(watchTcp, watchDecoder, out);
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

    @Test
    public void reconnectStaleControlAndDataAcksSendRstInsteadOfAdoptingAndAcceptFreshSyn() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
             Ipv6TcpStream freshWatchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9001L);
             IdsControlChannelCodec.StreamDecoder watchDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            // 1. Stale previous-session TCP 1024 ACK arriving right after IDSBTLink REOPENED (~90ms)
            byte[] staleControlAckIpv6 = Ipv6TcpPacketCodec.encode(
                    zero, zero, 1024, 1024, 0x11112222L, 0x12345678L,
                    Ipv6TcpPacketCodec.FLAG_ACK, 65535, 0, new byte[0], new byte[0]);
            byte[] staleControlWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(staleControlAckIpv6);
            try (IdsUtunSession.StepResult staleCtrlStep = session.acceptIdsBtLinkPayload(staleControlWire, 1090L)) {
                assertFalse("Reconnect mode must NOT adopt stale TCP 1024 ACK",
                        session.controlTcpEstablished());
                assertTrue("Must emit CONTROL_TCP_RESET for stale reconnect ACK",
                        staleCtrlStep.events().stream().anyMatch(e ->
                                e.kind() == IdsUtunSession.EventKind.CONTROL_TCP_RESET
                                        && e.summary().contains("stale reconnect control ACK")));
                assertEquals(1, staleCtrlStep.outboundPayloads().size());
                try (IdsUtunPacketCodec.DecodedPacket rstPkt =
                             IdsUtunPacketCodec.decode(staleCtrlStep.outboundPayloads().get(0))) {
                    assertEquals(IdsUtunPacketCodec.Kind.TCP, rstPkt.kind);
                    assertEquals(1024, rstPkt.sourcePort);
                    assertEquals(1024, rstPkt.destinationPort);
                    assertEquals(Ipv6TcpPacketCodec.FLAG_RST, rstPkt.tcpFlags);
                    Ipv6TcpPacketCodec.Packet tcp = Ipv6TcpPacketCodec.decode(rstPkt.syntheticIpv6Packet(), false);
                    assertEquals("RFC 5961 RST seq must equal peer ACK", 0x12345678L, tcp.sequence);
                }
            }

            // 2. Stale unmatched data-lane ACK arriving on reconnect must also receive a valid TCP RST
            byte[] staleDataAckIpv6 = Ipv6TcpPacketCodec.encode(
                    zero, zero, 49152, 1025, 0x22223333L, 0xCAFEBABEL,
                    Ipv6TcpPacketCodec.FLAG_ACK, 65535, 0, new byte[0], new byte[0]);
            byte[] staleDataWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(staleDataAckIpv6);
            try (IdsUtunSession.StepResult staleDataStep = session.acceptIdsBtLinkPayload(staleDataWire, 1110L)) {
                assertEquals(1, staleDataStep.outboundPayloads().size());
                try (IdsUtunPacketCodec.DecodedPacket rstPkt =
                             IdsUtunPacketCodec.decode(staleDataStep.outboundPayloads().get(0))) {
                    assertEquals(1025, rstPkt.sourcePort);
                    assertEquals(49152, rstPkt.destinationPort);
                    assertEquals(Ipv6TcpPacketCodec.FLAG_RST, rstPkt.tcpFlags);
                    Ipv6TcpPacketCodec.Packet tcp = Ipv6TcpPacketCodec.decode(rstPkt.syntheticIpv6Packet(), false);
                    assertEquals(0xCAFEBABEL, tcp.sequence);
                }
            }

            // 3. Watch tears down stale TCB and opens fresh SYN 1024->1024 -> establishes & completes Hello!
            byte[] watchSyn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(freshWatchControl.startActiveOpen());
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult synStep = session.acceptIdsBtLinkPayload(watchSyn, 1150L)) {
                phoneSynAck = synStep.outboundPayloads();
                assertEquals(1, phoneSynAck.size());
            }
            for (byte[] ack : feedWireToPeerTcp(freshWatchControl, phoneSynAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1160L)) {
                }
            }
            assertTrue("Fresh SYN after stale RST must establish TCP 1024", session.controlTcpEstablished());

            byte[] watchHello = buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12);
            List<byte[]> helloReplies = new ArrayList<>();
            for (byte[] seg : freshWatchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                    helloReplies.addAll(step.outboundPayloads());
                }
            }
            assertNotNull(session.peerHello());
            assertEquals("Watch3,4", session.observedWatchProductType());
            assertEquals("16U569", session.observedWatchBuildVersion());
            List<IdsControlChannelCodec.Message> decoded = new ArrayList<>();
            feedWireAndDecodeControl(freshWatchControl, watchDecoder, helloReplies, decoded);
            assertTrue(decoded.stream().anyMatch(m -> m instanceof IdsControlChannelCodec.HelloMessage));
        }
    }

    @Test
    public void proactiveHelloUsesWatchOs53BuildDefaultsAndReSyncsWhenPeerHelloDiffers() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 4242L);
             IdsControlChannelCodec.StreamDecoder watchDecoder = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            byte[] watchSyn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(watchSyn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            assertTrue(session.controlTcpEstablished());

            // At +500ms (previously 400ms), proactive Hello must NOT fire yet.
            try (IdsUtunSession.StepResult early = session.pollTimers(1560L)) {
                assertFalse("Proactive Hello must wait >=1000ms for Watch to speak first", session.localHelloSent());
                assertTrue(early.outboundPayloads().isEmpty());
            }

            // At +1050ms, proactive Hello fires with watchOS 5.3 (16U569) matched ctrlVer=5, pairingProto=12, svcMin=7!
            List<byte[]> proactiveOut;
            try (IdsUtunSession.StepResult proactive = session.pollTimers(2110L)) {
                assertTrue(session.localHelloSent());
                proactiveOut = proactive.outboundPayloads();
            }
            List<IdsControlChannelCodec.Message> ctrlRx = new ArrayList<>();
            feedWireAndDecodeControl(watchControl, watchDecoder, proactiveOut, ctrlRx);
            assertEquals(1, ctrlRx.size());
            IdsControlChannelCodec.HelloMessage firstHello = (IdsControlChannelCodec.HelloMessage) ctrlRx.get(0);
            assertEquals("5", firstHello.controlChannelVersion);
            assertEquals("12.4", firstHello.productVersion);
            assertEquals("16G77", firstHello.productBuildVersion);
            assertEquals(12L, firstHello.pairingProtocolVersion);
            assertEquals(12L, firstHello.maxCompatibilityVersion);
            assertEquals(7, firstHello.serviceMinCompatibilityVersion);
            assertEquals(0x2FFL, firstHello.capabilityFlags);

            // If Watch later sends a watchOS 6.1 Hello (pairingProto=13), Phone must re-send a peer-matched Hello!
            byte[] watch61Hello = buildMinimalWatchOsHello("6.1", "17S84", "Watch3,4", 13);
            List<byte[]> resyncOut = new ArrayList<>();
            for (byte[] seg : watchControl.send(frameControlPayload(watch61Hello))) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 2200L)) {
                    resyncOut.addAll(step.outboundPayloads());
                }
            }
            ctrlRx.clear();
            feedWireAndDecodeControl(watchControl, watchDecoder, resyncOut, ctrlRx);
            IdsControlChannelCodec.HelloMessage matchedHello = ctrlRx.stream()
                    .filter(m -> m instanceof IdsControlChannelCodec.HelloMessage)
                    .map(m -> (IdsControlChannelCodec.HelloMessage) m)
                    .findFirst()
                    .orElse(null);
            assertNotNull("Phone must send peer-matched Hello after late Watch Hello", matchedHello);
            assertEquals("13.7", matchedHello.productVersion);
            assertEquals("17H35", matchedHello.productBuildVersion);
            assertEquals(13L, matchedHello.pairingProtocolVersion);
        }
    }

    @Test
    public void encryptControlChannelAndMalformedEncryptedControlChunkLogDiagnosticsWithoutCrashing() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 5151L)) {

            byte[] watchSyn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(watchSyn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }

            // 1. Watch sends UTCMType_EncryptControlChannel (0x0B, flags=0x01)
            byte[] encCtrl = frameControlPayload(new byte[]{IdsControlChannelCodec.TYPE_ENCRYPT_CONTROL_CHANNEL, 0x01});
            List<IdsUtunSession.Event> encEvents = new ArrayList<>();
            for (byte[] seg : watchControl.send(encCtrl)) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    encEvents.addAll(step.events());
                }
            }
            assertTrue(encEvents.stream().anyMatch(e ->
                    e.kind() == IdsUtunSession.EventKind.CONTROL_MESSAGE_RX
                            && e.summary().contains("flags=0x01")
                            && e.summary().contains("peerPairedLocally=true")
                            && e.summary().contains("peerPairedRemotely=false")));

            // 2. Watch sends a bplist00-prefixed encrypted envelope with invalid control type -> must NOT crash
            byte[] bogusEncrypted = new byte[]{0x00, 0x00, 'b', 'p', 'l', 'i', 's', 't', '0', '0', 0x01};
            List<IdsUtunSession.Event> errEvents = new ArrayList<>();
            for (byte[] seg : watchControl.send(bogusEncrypted)) {
                try (IdsUtunSession.StepResult step = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                    errEvents.addAll(step.events());
                }
            }
            assertTrue("Must flag encryptedEnvelopeSuspected without crashing",
                    errEvents.stream().anyMatch(e ->
                            e.kind() == IdsUtunSession.EventKind.UNKNOWN_FRAME_OBSERVED
                                    && e.summary().contains("encryptedEnvelopeSuspected=true")));

            // 3. After >3s with no Watch Hello, pollTimers emits stall diagnostic summary
            try (IdsUtunSession.StepResult stall = session.pollTimers(4200L)) {
                assertTrue("Must emit control Hello stall telemetry",
                        stall.events().stream().anyMatch(e ->
                                e.kind() == IdsUtunSession.EventKind.CONTROL_MESSAGE_RX
                                        && e.summary().contains("no Watch Hello")
                                        && e.summary().contains("encryptCtrlFlags=0x01")));
            }
        }
    }

    @Test
    public void operationalSoftwareUpdateDataMessageRoundTripOverReadyLegacyLane() {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 6100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4100, 1025, 6200L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder()) {

            // Establish TCP 1024 + Watch Hello + SetupChannel Urgent Class-C lane
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            byte[] watchHello = buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12);
            for (byte[] seg : watchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4100,
                    0,
                    UUID.randomUUID().toString(),
                    null,
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C),
                    null);
            byte[] setupFramed = IdsControlChannelCodec.encodeFramed(setup);
            setup.destroy();
            for (byte[] seg : watchControl.send(setupFramed)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            List<byte[]> dataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, dataOut);
            assertTrue(session.readyDataLaneCount() > 0);

            // Send SoftwareUpdate query through IdsUtunSession
            byte[] queryPayload = SoftwareUpdateCodec.request(SoftwareUpdateCodec.QUERY, null);
            String queryUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> otaTxWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationData(
                    SoftwareUpdateCodec.TOPIC, queryPayload, queryUuid, true, 1200L)) {
                otaTxWire = tx.outboundPayloads();
                assertFalse("SoftwareUpdate query must emit UTun TCP frames", otaTxWire.isEmpty());
            }
            List<IdsSocketPairCodec.Message> watchRx = decodeSocketPairFromWire(watchUrgent, watchDataDec, otaTxWire);
            IdsSocketPairCodec.DataMessage receivedQuery = watchRx.stream()
                    .filter(m -> m instanceof IdsSocketPairCodec.DataMessage)
                    .map(m -> (IdsSocketPairCodec.DataMessage) m)
                    .filter(d -> queryUuid.equals(d.messageUuid))
                    .findFirst()
                    .orElse(null);
            assertNotNull("Watch must receive SoftwareUpdate DataMessage with matching UUID", receivedQuery);
            assertEquals(SoftwareUpdateCodec.TOPIC, receivedQuery.topic);
            assertTrue((receivedQuery.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0);

            // Watch replies with ManagerState=1 (IDLE) correlated to queryUuid
            byte[] stateReply = AppleBinaryPropertyList.encode(java.util.Map.of("ManagerState", 1L));
            IdsSocketPairCodec.DataMessage watchReplyMsg = new IdsSocketPairCodec.DataMessage(
                    99L,
                    receivedQuery.streamId,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    queryUuid,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    SoftwareUpdateCodec.TOPIC,
                    stateReply,
                    null);
            byte[] watchReplyFrame = IdsSocketPairCodec.encodeData(watchReplyMsg);
            watchReplyMsg.destroy();
            for (byte[] seg : watchUrgent.send(watchReplyFrame)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    assertNotNull(rxStep);
                }
            }
            try (IdsUtunSession.InboundAppMessage inbound = session.pollInboundAppMessage()) {
                assertNotNull("Inbound SoftwareUpdate reply must be buffered for host", inbound);
                assertTrue(inbound.isDataMessage());
                assertEquals(SoftwareUpdateCodec.TOPIC, inbound.topic());
                assertEquals(queryUuid, inbound.peerResponseIdentifier());
                assertArrayEquals(stateReply, inbound.copyPayload());
            }
        }
    }

    @Test
    public void capturesWatchClassDKeysFromIdsCredentialsResponseDeviceInfo() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), false, true, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng), null, false, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 7100L);
             Ipv6TcpStream watchSyncDefault = Ipv6TcpStream.active(zero, zero, 4120, 1025, 7200L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder()) {

            // Establish plaintext TCP 1024 + Hello + SetupChannel syncdefault lane (initial pairing).
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            byte[] watchHello = buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12);
            for (byte[] seg : watchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4120,
                    0,
                    UUID.randomUUID().toString(),
                    null,
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_SYNC,
                            IdsUtunConnectionName.PROTECTION_CLASS_D),
                    null);
            byte[] setupFramed = IdsControlChannelCodec.encodeFramed(setup);
            setup.destroy();
            for (byte[] seg : watchControl.send(setupFramed)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            List<byte[]> dataOut = establishDataTcpAndSendWatchHandshake(session, watchSyncDefault, 1150L);
            decodeSocketPairFromWire(watchSyncDefault, watchDataDec, dataOut);
            assertFalse(session.hasPeerClassDPublicKey());

            // Watch sends idscredentials RESPONSE_DEVICE_INFO (cmd=12) containing Watch's Class-D/C/A public keys.
            String watchIdsUuid = UUID.randomUUID().toString().toLowerCase(Locale.ROOT);
            java.util.Map<String, Object> credsBody = new java.util.LinkedHashMap<>();
            credsBody.put("command", IdsDeviceInfoExchange.RESPONSE_DEVICE_INFO);
            credsBody.put("unique-id", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
            credsBody.put("success", true);
            credsBody.put("encryption-key", watchId.publicClassD());
            credsBody.put("encryption-class-c-key", watchId.publicClassC());
            credsBody.put("encryption-class-a-key", watchId.publicClassA());
            credsBody.put("identifier", watchIdsUuid.toUpperCase(Locale.ROOT));
            byte[] credsPlist = AppleBinaryPropertyList.encode(credsBody);
            IdsSocketPairCodec.DataMessage credsMsg = new IdsSocketPairCodec.DataMessage(
                    1L,
                    500,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    "com.apple.private.alloy.idscredentials",
                    credsPlist,
                    null);
            byte[] credsFrame = IdsSocketPairCodec.encodeData(credsMsg);
            credsMsg.destroy();

            for (byte[] seg : watchSyncDefault.send(credsFrame)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                    assertNotNull(s);
                }
            }

            assertTrue("Session must capture Watch Class-D key from idscredentials cmd=12",
                    session.hasPeerClassDPublicKey());
            assertEquals(watchIdsUuid, session.observedPeerIdsDeviceId());
            byte[] ext = session.copyPeerIdsKeysExtension();
            assertNotNull(ext);
            try (LegacyIdsPeerKeysCodec.PeerKeys keys = LegacyIdsPeerKeysCodec.decodeOrNull(ext)) {
                assertNotNull(keys);
                assertArrayEquals(watchId.publicClassD(), keys.copyClassDPublicKey());
                assertArrayEquals(watchId.publicClassC(), keys.copyClassCPublicKey());
                assertArrayEquals(watchId.publicClassA(), keys.copyClassAPublicKey());
                assertEquals(watchIdsUuid, keys.peerIdsDeviceId());
            }
        }
    }

    @Test
    public void encryptedControlChannelReconnectOnWatchOs53CompletesHelloAndSetupChannel() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng), watchId.publicClassD(), true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 8100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4200, 1025, 8200L);
             IdsControlChannelCodec.StreamDecoder watchRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder()) {

            // 1. Watch opens TCP 1024 after reconnect.
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }

            // 2. Watch immediately sends SecMP v2-encrypted Hello + SetupChannel (reproducing watchOS 5.3 reconnect).
            byte[] watchHelloPlain = buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12);
            byte[] watchHelloEnc = watchId.encryptClassD(watchHelloPlain, phoneId.publicClassD(), rng);
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4200,
                    0,
                    UUID.randomUUID().toString(),
                    null,
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C),
                    null);
            byte[] setupPlain = IdsControlChannelCodec.encodePayload(setup);
            setup.destroy();
            byte[] setupEnc = watchId.encryptClassD(setupPlain, phoneId.publicClassD(), rng);

            ByteArrayOutputStream combined = new ByteArrayOutputStream();
            combined.write(IdsControlChannelCodec.framePayload(watchHelloEnc));
            combined.write(IdsControlChannelCodec.framePayload(setupEnc));

            List<byte[]> phoneControlReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(combined.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    phoneControlReplies.addAll(s.outboundPayloads());
                }
            }

            assertTrue("Control channel encryption must be active", session.controlChannelEncrypted());
            assertFalse(session.controlChannelMissingPeerKey());
            assertNotNull("Phone must decrypt Watch's SecMP v2 Hello", session.peerHello());
            assertEquals("16U569", session.peerHello().productBuildVersion);
            assertTrue("Phone must send encrypted local Hello", session.localHelloSent());

            // 3. Watch decrypts & verifies Phone's SecMP v2 control replies (Hello + SetupChannel reply).
            List<byte[]> watchRawFrames = new ArrayList<>();
            for (byte[] utunPkt : phoneControlReplies) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult in = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : in.deliveredBytes()) {
                                watchRawFrames.addAll(watchRawDec.pushRawFrames(bytes));
                            }
                        }
                    }
                }
            }
            assertEquals("Watch must receive encrypted Hello + encrypted SetupChannel reply", 2, watchRawFrames.size());
            boolean sawHelloReply = false;
            boolean sawSetupReply = false;
            for (byte[] encFrame : watchRawFrames) {
                assertTrue("Phone reply must be SecMP v2 encrypted", IdsSecMpV2Codec.looksLikeCapsule(encFrame));
                byte[] plain = watchId.decryptClassD(encFrame, phoneId.publicClassD());
                IdsControlChannelCodec.Message decoded = IdsControlChannelWireCodec.decodePayloadLegacyLenient(plain);
                if (decoded instanceof IdsControlChannelCodec.HelloMessage h) {
                    sawHelloReply = true;
                    assertEquals("12.4", h.productVersion);
                    assertEquals(12L, h.pairingProtocolVersion);
                } else if (decoded instanceof IdsControlChannelCodec.SetupChannelMessage s) {
                    sawSetupReply = true;
                    assertEquals(4200, s.remotePort);
                    assertEquals(1025, s.localPort);
                }
                decoded.destroy();
            }
            assertTrue("Watch must verify Phone's encrypted Hello", sawHelloReply);
            assertTrue("Watch must verify Phone's encrypted SetupChannel reply", sawSetupReply);

            // 4. Watch connects the data lane and reaches ready state.
            List<byte[]> dataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1200L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, dataOut);
            assertEquals(1, session.readyDataLaneCount());
        }
    }

    @Test
    public void preFixPairMissingWatchClassDKeyDecryptsDiagnosticallyAndSuppressesPlaintextReplies() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng), null, true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9100L);
             IdsControlChannelCodec.StreamDecoder watchRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }

            // Watch sends encrypted Hello + SetupChannel, but Phone has no saved Watch Class-D public key.
            byte[] watchHelloEnc = watchId.encryptClassD(
                    buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12), phoneId.publicClassD(), rng);
            List<IdsUtunSession.Event> events = new ArrayList<>();
            List<byte[]> outboundWire = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(watchHelloEnc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    events.addAll(s.events());
                    outboundWire.addAll(s.outboundPayloads());
                }
            }
            // Advance past proactive Hello timer too — Phone must NOT emit plaintext Hello!
            try (IdsUtunSession.StepResult timerStep = session.pollTimers(3000L)) {
                events.addAll(timerStep.events());
                outboundWire.addAll(timerStep.outboundPayloads());
            }

            assertTrue("Session must flag missing Watch Class-D peer key", session.controlChannelMissingPeerKey());
            assertNotNull("Diagnostic decryption must still recover Watch Hello metadata", session.peerHello());
            assertEquals("16U569", session.peerHello().productBuildVersion);
            assertFalse("Plaintext local Hello must be suppressed when Watch is encrypting", session.localHelloSent());
            assertTrue("Must emit clear CONTROL_CHANNEL_PEER_KEY_MISSING diagnostic",
                    events.stream().anyMatch(e -> e.summary().contains("CONTROL_CHANNEL_PEER_KEY_MISSING")));

            // Verify zero control-channel payload bytes were sent to Watch (only pure TCP ACKs allowed).
            List<byte[]> receivedByWatch = new ArrayList<>();
            for (byte[] utunPkt : outboundWire) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult in = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : in.deliveredBytes()) {
                                receivedByWatch.addAll(watchRawDec.pushRawFrames(bytes));
                            }
                        }
                    }
                }
            }
            assertTrue("Phone must not transmit plaintext control frames when Watch requires SecMP v2",
                    receivedByWatch.isEmpty());
        }
    }

    @Test
    public void provisionalEncryptedReconnectFallsBackToPlaintextWhenWatchSendsPlaintextHello() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng), watchId.publicClassD(), true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9400L);
             IdsControlChannelCodec.StreamDecoder watchPlainDec = IdsControlChannelCodec.StreamDecoder.legacyLenient()) {

            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }

            // Trigger proactive encrypted Hello first (>1000ms after TCP established).
            try (IdsUtunSession.StepResult proactive = session.pollTimers(2200L)) {
                assertTrue("Proactive Hello should provisionally enable SecMP v2 encryption",
                        session.controlChannelEncrypted());
                feedWireToPeerTcp(watchControl, proactive.outboundPayloads());
            }

            // Now an older/unpaired Watch replies with a valid plaintext Hello -> must fall back cleanly!
            byte[] watchPlainHello = buildMinimalWatchOsHello("4.3.2", "15U70", "Watch2,4", 10);
            List<byte[]> phoneFallbackReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(frameControlPayload(watchPlainHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 2300L)) {
                    phoneFallbackReplies.addAll(s.outboundPayloads());
                }
            }

            assertFalse("Control channel must fall back to plaintext after plaintext Watch Hello",
                    session.controlChannelEncrypted());
            assertNotNull(session.peerHello());
            assertEquals("15U70", session.peerHello().productBuildVersion);

            List<IdsControlChannelCodec.Message> watchRx = new ArrayList<>();
            feedWireAndDecodeControl(watchControl, watchPlainDec, phoneFallbackReplies, watchRx);
            assertTrue("Phone must re-send peer-matched plaintext Hello after fallback",
                    watchRx.stream().anyMatch(m -> m instanceof IdsControlChannelCodec.HelloMessage));
        }
    }

    @Test
    public void routesLegacyHealthSyncAndOtaWithTxLogsAppAcksAndInboundFrames() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsUtunSession session = IdsUtunSession.create(
                rng, UUID.randomUUID(), null, null, true, false, false, "16U569", 2, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9600L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4150, 1025, 9700L);
             IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder()) {

            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) {
                }
            }
            byte[] watchHello = buildMinimalWatchOsHello("5.3", "16U569", "Watch3,4", 12);
            for (byte[] seg : watchControl.send(frameControlPayload(watchHello))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4150,
                    0,
                    UUID.randomUUID().toString(),
                    null,
                    "localdelivery",
                    "localdelivery",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C),
                    null);
            byte[] setupFramed = IdsControlChannelCodec.encodeFramed(setup);
            setup.destroy();
            for (byte[] seg : watchControl.send(setupFramed)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                    feedWireAndDecodeControl(watchControl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                }
            }
            List<byte[]> dataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, dataOut);
            assertTrue(session.classCReady());

            // 1. Send Health Restore DataMessage on com.apple.private.alloy.health.sync.classc
            byte[] healthReqPayload = AppleBinaryPropertyList.encode(java.util.Map.of(
                    "ekd", new byte[]{1, 2, 3}, "sed", new byte[]{4, 5, 6}));
            String healthUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> healthTxWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationData(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, healthReqPayload, healthUuid, true, 1200L)) {
                healthTxWire = tx.outboundPayloads();
                assertFalse(healthTxWire.isEmpty());
                assertTrue("Health TX must emit ALLOY_MESSAGE_TX on Class-C",
                        tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                                && e.summary().contains("topic=" + IdsApplicationRoute.HEALTH_SYNC_SERVICE)
                                && e.summary().contains("protClass=C")));
            }
            List<IdsSocketPairCodec.Message> watchRxHealth = decodeSocketPairFromWire(watchUrgent, watchDataDec, healthTxWire);
            IdsSocketPairCodec.DataMessage receivedHealth = watchRxHealth.stream()
                    .filter(m -> m instanceof IdsSocketPairCodec.DataMessage)
                    .map(m -> (IdsSocketPairCodec.DataMessage) m)
                    .filter(d -> healthUuid.equals(d.messageUuid))
                    .findFirst()
                    .orElse(null);
            assertNotNull(receivedHealth);
            assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, receivedHealth.topic);
            assertTrue((receivedHealth.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0);

            // 2. Watch sends AppAck even without inline topic and on an arbitrary streamId -> correlated by UUID!
            IdsSocketPairCodec.AppAckMessage healthAck = new IdsSocketPairCodec.AppAckMessage(
                    77L, 99, healthUuid, null);
            byte[] healthAckWire = IdsSocketPairCodec.encodeAppAck(healthAck);
            healthAck.destroy();
            List<IdsUtunSession.Event> ackEvents = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(healthAckWire)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1220L)) {
                    ackEvents.addAll(rxStep.events());
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            assertTrue("Health AppAck must emit ALLOY_APP_ACK_RX",
                    ackEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_APP_ACK_RX
                            && e.summary().contains(IdsApplicationRoute.HEALTH_SYNC_SERVICE)));
            IdsUtunSession.InboundAppAck polledAck = session.pollInboundAppAck();
            assertNotNull(polledAck);
            assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, polledAck.topic());
            assertEquals(healthUuid, polledAck.peerResponseIdentifier());

            // 3. Watch sends encrypted Health reply -> buffered via pollInboundAppMessage
            byte[] healthReplyPayload = AppleBinaryPropertyList.encode(java.util.Map.of(
                    "ekd", new byte[]{7, 8, 9}, "sed", new byte[]{10, 11, 12}));
            String watchMsgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            IdsSocketPairCodec.DataMessage healthReply = new IdsSocketPairCodec.DataMessage(
                    78L,
                    receivedHealth.streamId,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    healthUuid,
                    watchMsgUuid,
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE,
                    healthReplyPayload,
                    null);
            byte[] healthReplyWire = IdsSocketPairCodec.encodeData(healthReply);
            healthReply.destroy();
            for (byte[] seg : watchUrgent.send(healthReplyWire)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            try (IdsUtunSession.InboundAppMessage inHealth = session.pollInboundAppMessage()) {
                assertNotNull(inHealth);
                assertTrue(inHealth.isDataMessage());
                assertTrue(inHealth.isResponse());
                assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, inHealth.topic());
                assertEquals(healthUuid, inHealth.peerResponseIdentifier());
                assertEquals(watchMsgUuid, inHealth.messageUuid());
                assertArrayEquals(healthReplyPayload, inHealth.copyPayload());
            }

            // 4. Send one-way SoftwareUpdate AddClient -> still sets FLAG_WANTS_APP_ACK and logs ALLOY_MESSAGE_TX
            byte[] addClientPayload = SoftwareUpdateCodec.request(SoftwareUpdateCodec.ADD_CLIENT, null);
            String addClientUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> addClientTxWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationData(
                    SoftwareUpdateCodec.TOPIC, addClientPayload, addClientUuid, false, 1300L)) {
                addClientTxWire = tx.outboundPayloads();
                assertTrue(tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                        && e.summary().contains("topic=" + SoftwareUpdateCodec.TOPIC)));
            }
            List<IdsSocketPairCodec.Message> watchRxOta = decodeSocketPairFromWire(watchUrgent, watchDataDec, addClientTxWire);
            IdsSocketPairCodec.DataMessage rxAddClient = watchRxOta.stream()
                    .filter(m -> m instanceof IdsSocketPairCodec.DataMessage)
                    .map(m -> (IdsSocketPairCodec.DataMessage) m)
                    .filter(d -> addClientUuid.equals(d.messageUuid))
                    .findFirst()
                    .orElse(null);
            assertNotNull(rxAddClient);
            assertTrue((rxAddClient.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0);
            assertEquals(0, rxAddClient.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);

            // 5. Send systemsettings About request (pbType=5) -> Watch plaintext OTR AckMessage logs seq and emits ALLOY_TRANSPORT_ACK_RX
            String aboutUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> aboutTxWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                    false,
                    new byte[0],
                    aboutUuid,
                    true,
                    1320L)) {
                aboutTxWire = tx.outboundPayloads();
                assertTrue(tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                        && e.summary().contains("topic=" + NanoSystemSettingsDiagnostics.TOPIC)
                        && e.summary().contains("corr=" + aboutUuid.substring(0, 8))));
            }
            List<IdsSocketPairCodec.Message> watchRxAbout = decodeSocketPairFromWire(watchUrgent, watchDataDec, aboutTxWire);
            IdsSocketPairCodec.ProtobufMessage rxAbout = watchRxAbout.stream()
                    .filter(m -> m instanceof IdsSocketPairCodec.ProtobufMessage)
                    .map(m -> (IdsSocketPairCodec.ProtobufMessage) m)
                    .filter(p -> aboutUuid.equals(p.messageUuid))
                    .findFirst()
                    .orElse(null);
            assertNotNull(rxAbout);
            byte[] ackInner = IdsSocketPairCodec.encodeAck(rxAbout.sequence, false);
            byte[] otrAck = new byte[5 + 8 + ackInner.length];
            int otrBodyLen = 8 + ackInner.length;
            otrAck[0] = 0x18;
            otrAck[1] = (byte) ((otrBodyLen >>> 24) & 0xFF);
            otrAck[2] = (byte) ((otrBodyLen >>> 16) & 0xFF);
            otrAck[3] = (byte) ((otrBodyLen >>> 8) & 0xFF);
            otrAck[4] = (byte) (otrBodyLen & 0xFF);
            otrAck[5] = 0x01; // version=1, enc=false
            otrAck[6] = (byte) (0x00 | (3 << 6)); // Class A, prio=300
            System.arraycopy(ackInner, 0, otrAck, 13, ackInner.length);
            List<IdsUtunSession.Event> transportAckEvents = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(otrAck)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1340L)) {
                    transportAckEvents.addAll(rxStep.events());
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            assertTrue("SOCKETPAIR_OTR_RX must include acknowledged sequence number",
                    transportAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.SOCKETPAIR_OTR_RX
                            && e.summary().contains("SocketPair(0x01/AckMessage seq=" + rxAbout.sequence + ")")));
            assertTrue("Operational AckMessage must emit correlated ALLOY_TRANSPORT_ACK_RX",
                    transportAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_TRANSPORT_ACK_RX
                            && e.summary().contains("seq=" + rxAbout.sequence)
                            && e.summary().contains("topic=" + NanoSystemSettingsDiagnostics.TOPIC)
                            && e.summary().contains("corr=" + aboutUuid.substring(0, 8))));

            // 6. Send one-way preferencessync Watch setting -> requests AppAck, correlates AppAck cleanly, and forwards inbound preferencessync
            byte[] settingsPayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RIGHT_WRIST, true),
                    1_760_000_000_000L);
            String settingsUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> settingsTxWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    0,
                    false,
                    settingsPayload,
                    settingsUuid,
                    false,
                    1360L)) {
                settingsTxWire = tx.outboundPayloads();
                assertTrue(tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                        && e.summary().contains("topic=" + IdsApplicationRoute.PREFERENCE_SYNC_SERVICE)
                        && e.summary().contains("protClass=D")));
            }
            List<IdsSocketPairCodec.Message> watchRxSettings = decodeSocketPairFromWire(watchUrgent, watchDataDec, settingsTxWire);
            IdsSocketPairCodec.ProtobufMessage rxSettings = null;
            for (IdsSocketPairCodec.Message m : watchRxSettings) {
                if (m instanceof IdsSocketPairCodec.ProtobufMessage pb && settingsUuid.equals(pb.messageUuid)) {
                    rxSettings = pb;
                    break;
                }
                if (m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
                    byte[] body = unk.copyBody();
                    if (body.length > 8) {
                        assertEquals("preferencessync OTR envelope must carry protClass=D(2)", 2, body[1] & 0x03);
                        IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(
                                Arrays.copyOfRange(body, 8, body.length));
                        if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb
                                && settingsUuid.equals(pb.messageUuid)) {
                            rxSettings = pb;
                            break;
                        }
                    }
                }
            }
            assertNotNull(rxSettings);
            assertTrue("One-way preferencessync must set FLAG_WANTS_APP_ACK",
                    (rxSettings.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0);
            assertEquals(0, rxSettings.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);

            IdsSocketPairCodec.AppAckMessage settingsAck = new IdsSocketPairCodec.AppAckMessage(
                    85L, rxSettings.streamId, settingsUuid, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE);
            byte[] settingsAckWire = IdsSocketPairCodec.encodeAppAck(settingsAck);
            settingsAck.destroy();
            List<IdsUtunSession.Event> settingsAckEvents = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(settingsAckWire)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1380L)) {
                    settingsAckEvents.addAll(rxStep.events());
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            assertTrue("preferencessync AppAck must emit ALLOY_APP_ACK_RX",
                    settingsAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_APP_ACK_RX
                            && e.summary().contains(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE)
                            && e.summary().contains("corr=" + settingsUuid.substring(0, 8))));
            assertFalse("Operational preferencessync AppAck must not emit spurious STAGE3_PAIRED_SYNC_RX",
                    settingsAckEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.STAGE3_PAIRED_SYNC_RX));
            IdsUtunSession.InboundAppAck polledSettingsAck = session.pollInboundAppAck();
            assertNotNull(polledSettingsAck);
            assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, polledSettingsAck.topic());
            assertEquals(settingsUuid, polledSettingsAck.peerResponseIdentifier());

            IdsSocketPairCodec.ProtobufMessage watchSettingsReport = new IdsSocketPairCodec.ProtobufMessage(
                    86L,
                    rxSettings.streamId,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    0,
                    false,
                    settingsPayload,
                    null);
            byte[] watchSettingsWire = IdsSocketPairCodec.encodeProtobuf(watchSettingsReport);
            watchSettingsReport.destroy();
            for (byte[] seg : watchUrgent.send(watchSettingsWire)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            try (IdsUtunSession.InboundAppMessage inSettings = session.pollInboundAppMessage()) {
                assertNotNull("Inbound preferencessync report must be forwarded to operational host", inSettings);
                assertFalse(inSettings.isDataMessage());
                assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, inSettings.topic());
                assertEquals(0, inSettings.protobufType());
                assertFalse(inSettings.isResponse());
                assertArrayEquals(settingsPayload, inSettings.copyPayload());
            }

            // 7. Inbound preferencessync.pairedsync Watch setting report must also forward to operational host.
            byte[] pairedSyncSettingPayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L),
                    1_760_000_000_000L);
            IdsSocketPairCodec.ProtobufMessage pairedSyncReport = new IdsSocketPairCodec.ProtobufMessage(
                    87L,
                    rxSettings.streamId,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsApplicationRoute.PAIRED_SYNC_SERVICE,
                    0,
                    false,
                    pairedSyncSettingPayload,
                    null);
            byte[] pairedSyncWire = IdsSocketPairCodec.encodeProtobuf(pairedSyncReport);
            pairedSyncReport.destroy();
            for (byte[] seg : watchUrgent.send(pairedSyncWire)) {
                try (IdsUtunSession.StepResult rxStep = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1420L)) {
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, rxStep.outboundPayloads());
                }
            }
            try (IdsUtunSession.InboundAppMessage inPairedSync = session.pollInboundAppMessage()) {
                assertNotNull("Inbound preferencessync.pairedsync report must be forwarded to operational host",
                        inPairedSync);
                assertFalse(inPairedSync.isDataMessage());
                assertEquals(IdsApplicationRoute.PAIRED_SYNC_SERVICE, inPairedSync.topic());
                assertEquals(0, inPairedSync.protobufType());
                assertFalse(inPairedSync.isResponse());
                assertArrayEquals(pairedSyncSettingPayload, inPairedSync.copyPayload());
            }
        }
    }

    @Test
    public void watchInitiatedOtrNegotiationAndEncryptedOperationalReplyOnWatchOs53() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4300, 1025, 9200L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrClassC = new IdsSecOtrSession(
                     rng,
                     new IdsSecOtrSession.LocalIdentitySigner() {
                         @Override public byte[] copyLocalSigningPoint65() {
                             return watchId.copyOtrSigningPoint65(IdsControlChannelCrypto.PROTECTION_CLASS_C);
                         }
                         @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                             return watchId.signOtrAkeHash(IdsControlChannelCrypto.PROTECTION_CLASS_C, mbHash32, rng);
                         }
                     },
                     IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneId.publicClassC()),
                     true)) {

            // 1. Establish TCP 1024 + SecMP v2 encrypted Hello + SetupChannel for Unified Urgent lane
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) { }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            byte[] watchHelloEnc = watchId.encryptClassD(
                    IdsControlChannelCodec.encodePayload(watchHello), phoneId.publicClassD(), rng);
            watchHello.destroy();
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4300, 0, UUID.randomUUID().toString(), null,
                    "localdelivery", "localdelivery",
                    "UTunDelivery-Default-Urgent", null);
            byte[] setupEnc = watchId.encryptClassD(IdsControlChannelCodec.encodePayload(setup), phoneId.publicClassD(), rng);
            setup.destroy();
            ByteArrayOutputStream initCtrl = new ByteArrayOutputStream();
            initCtrl.write(IdsControlChannelCodec.framePayload(watchHelloEnc));
            initCtrl.write(IdsControlChannelCodec.framePayload(setupEnc));
            List<byte[]> initReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(initCtrl.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    initReplies.addAll(s.outboundPayloads());
                }
            }
            for (byte[] utunPkt : initReplies) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : inRes.deliveredBytes()) {
                                watchCtrlRawDec.pushRawFrames(bytes);
                            }
                        }
                    }
                }
            }

            // 2. Open Urgent data lane + SocketPair Handshake
            List<byte[]> initDataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, initDataOut);
            assertEquals(1, session.readyDataLaneCount());

            // 3. Watch (_enableOTR=YES) initiates TYPE_OTR_NEGOTIATION (0x0A) for Class C over encrypted TCP 1024!
            String otrToken = "idsotr-300-0-UTunDelivery_Default_Urgent";
            byte[] watchStart = watchOtrClassC.createStartPacket();
            byte[] neg1Wire = IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, 1L, watchStart);
            byte[] neg1Enc = watchId.encryptClassD(neg1Wire, phoneId.publicClassD(), rng);

            List<byte[]> phoneNegReplies = new ArrayList<>();
            List<IdsUtunSession.Event> neg1Events = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg1Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    phoneNegReplies.addAll(s.outboundPayloads());
                    neg1Events.addAll(s.events());
                }
            }
            assertTrue("Must emit OTR_NEGOTIATION_RX",
                    neg1Events.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_RX
                            && e.summary().contains("protClass=C(0)")));
            assertTrue("Must emit OTR_NEGOTIATION_TX (DHKey)",
                    neg1Events.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX
                            && e.summary().contains("sent=true")));

            // Extract Phone's encrypted 0x0A (DHKey), feed to Watch -> Watch emits RevealSignature
            byte[] phoneDhKeyAke = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), phoneNegReplies, otrToken);
            byte[] watchRevealSig = watchOtrClassC.processNegotiationPacket(phoneDhKeyAke);
            byte[] neg3Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, 1L, watchRevealSig),
                    phoneId.publicClassD(), rng);

            List<byte[]> phoneSigReplies = new ArrayList<>();
            List<IdsUtunSession.Event> neg3Events = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg3Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    phoneSigReplies.addAll(s.outboundPayloads());
                    neg3Events.addAll(s.events());
                }
            }
            assertTrue("Companion must emit OTR_SESSION_READY after RevealSignature",
                    neg3Events.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_SESSION_READY
                            && e.summary().contains(otrToken)));

            byte[] phoneSigAke = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), phoneSigReplies, otrToken);
            byte[] done = watchOtrClassC.processNegotiationPacket(phoneSigAke);
            assertEquals(0, done.length);
            assertTrue("Watch SecOTR session must be ready", watchOtrClassC.isReady());

            // 4. Companion sends Health Restore -> immediately encrypted under the ready Class C SecOTR session!
            String queryUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] queryPayload = "health-restore".getBytes(StandardCharsets.UTF_8);
            try (IdsUtunSession.StepResult tx = session.sendApplicationData(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, queryPayload, queryUuid, true, 1320L)) {
                List<IdsSocketPairCodec.Message> frames = decodeSocketPairFromWire(
                        watchUrgent, watchDataDec, tx.outboundPayloads());
                assertEquals(1, frames.size());
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) frames.get(0);
                byte[] body = otr.copyBody();
                assertEquals("Ready-OTR 0x18 must have enc=1 shouldEnc=1 ver=1 (0xC1)", 0xC1, body[0] & 0xFF);
                assertEquals("Class C on Urgent lane must encode prio=300 | protClass=0 (Class C)",
                        0xC0, body[1] & 0xFF);
                byte[] dec = watchOtrClassC.verifyAndExposeMessage(Arrays.copyOfRange(body, 8, body.length));
                IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(dec);
                assertTrue(inner instanceof IdsSocketPairCodec.DataMessage);
                assertArrayEquals(queryPayload, ((IdsSocketPairCodec.DataMessage) inner).payload);
                inner.destroy();
            }

            // 5. Watch now sends ENCRYPTED 0x18 AppAck + ENCRYPTED 0x18 DataMessage reply!
            IdsSocketPairCodec.AppAckMessage watchAppAck = new IdsSocketPairCodec.AppAckMessage(
                    50L, 1, queryUuid, IdsApplicationRoute.HEALTH_SYNC_SERVICE);
            byte[] encAppAck = watchOtrClassC.signAndProtectMessage(IdsSocketPairCodec.encodeAppAck(watchAppAck));
            watchAppAck.destroy();
            byte[] otrAppAckWire = wrapEncryptedOtr0x18(1, 0, 3, 1, 50L, encAppAck);

            byte[] replyBody = "RestoreFinished".getBytes(StandardCharsets.UTF_8);
            IdsSocketPairCodec.DataMessage watchReply = new IdsSocketPairCodec.DataMessage(
                    51L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    queryUuid, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, replyBody, null);
            byte[] encReply = watchOtrClassC.signAndProtectMessage(IdsSocketPairCodec.encodeData(watchReply));
            watchReply.destroy();
            byte[] otrReplyWire = wrapEncryptedOtr0x18(1, 0, 3, 1, 51L, encReply);

            ByteArrayOutputStream watchEncryptedBurst = new ByteArrayOutputStream();
            watchEncryptedBurst.write(otrAppAckWire);
            watchEncryptedBurst.write(otrReplyWire);

            List<byte[]> phoneDataReplies = new ArrayList<>();
            List<IdsUtunSession.Event> rxEvents = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(watchEncryptedBurst.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1350L)) {
                    phoneDataReplies.addAll(s.outboundPayloads());
                    rxEvents.addAll(s.events());
                }
            }
            assertTrue("Must decrypt encrypted AppAck and emit ALLOY_APP_ACK_RX",
                    rxEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_APP_ACK_RX));
            IdsUtunSession.InboundAppAck ack = session.pollInboundAppAck();
            assertNotNull("Encrypted Watch AppAck must be delivered", ack);
            assertEquals(queryUuid, ack.peerResponseIdentifier());
            try (IdsUtunSession.InboundAppMessage reply = session.pollInboundAppMessage()) {
                assertNotNull("Encrypted Watch DataMessage reply must be delivered", reply);
                assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, reply.topic());
                assertArrayEquals(replyBody, reply.copyPayload());
            }

            // Verify Phone's outbound frames: transport ACKs (0x01) are enc=false, while AppAck (0x07) is enc=true and decrypts on Watch!
            List<IdsSocketPairCodec.Message> phoneOutFrames =
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, phoneDataReplies);
            int plainAckCount = 0;
            int encAppAckCount = 0;
            for (IdsSocketPairCodec.Message m : phoneOutFrames) {
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                byte[] body = otr.copyBody();
                boolean enc = ((body[0] & 0x80) != 0);
                byte[] pay = Arrays.copyOfRange(body, 8, body.length);
                if (!enc) {
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(pay);
                    assertTrue("Plaintext outbound frame after OTR ready must only be transport Ack",
                            inner instanceof IdsSocketPairCodec.AckMessage);
                    plainAckCount++;
                    inner.destroy();
                } else {
                    byte[] dec = watchOtrClassC.verifyAndExposeMessage(pay);
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(dec);
                    assertTrue("Encrypted outbound AppAck must decrypt on Watch",
                            inner instanceof IdsSocketPairCodec.AppAckMessage);
                    encAppAckCount++;
                    inner.destroy();
                }
            }
            assertTrue("Must send plaintext transport ACKs", plainAckCount >= 2);
            assertEquals("Must send encrypted AppAck back to Watch", 1, encAppAckCount);

            // 6. Subsequent Companion outbound operational send is also encrypted under SecOTR and decrypts cleanly on Watch!
            byte[] scanPayload = "health-changes-pull".getBytes(StandardCharsets.UTF_8);
            try (IdsUtunSession.StepResult tx2 = session.sendApplicationData(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, scanPayload, null, true, 1400L)) {
                List<IdsSocketPairCodec.Message> tx2Frames =
                        decodeSocketPairFromWire(watchUrgent, watchDataDec, tx2.outboundPayloads());
                assertEquals(1, tx2Frames.size());
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) tx2Frames.get(0);
                byte[] body = otr.copyBody();
                assertEquals("Post-OTR outbound 0x18 must have enc=1 shouldEnc=1 ver=1 (0xC1)", 0xC1, body[0] & 0xFF);
                assertEquals("Class C Urgent prio=300 | protClass=0", 0xC0, body[1] & 0xFF);
                byte[] dec = watchOtrClassC.verifyAndExposeMessage(Arrays.copyOfRange(body, 8, body.length));
                IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(dec);
                assertTrue(inner instanceof IdsSocketPairCodec.DataMessage);
                assertArrayEquals(scanPayload, ((IdsSocketPairCodec.DataMessage) inner).payload);
                inner.destroy();
            }
        }
    }

    @Test
    public void staleWatchEncryptedOtrFrameTriggersCompanionInitiatedRenegotiation() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9300L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4400, 1025, 9400L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchStaleOtrD = new IdsSecOtrSession(
                     rng,
                     new IdsSecOtrSession.LocalIdentitySigner() {
                         @Override public byte[] copyLocalSigningPoint65() {
                             return watchId.copyOtrSigningPoint65(IdsControlChannelCrypto.PROTECTION_CLASS_D);
                         }
                         @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                             return watchId.signOtrAkeHash(IdsControlChannelCrypto.PROTECTION_CLASS_D, mbHash32, rng);
                         }
                     },
                     IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneId.publicClassD()),
                     true);
             IdsSecOtrSession discardedPhoneOtrD = new IdsSecOtrSession(
                     rng,
                     new IdsSecOtrSession.LocalIdentitySigner() {
                         @Override public byte[] copyLocalSigningPoint65() {
                             return phoneId.copyOtrSigningPoint65(IdsControlChannelCrypto.PROTECTION_CLASS_D);
                         }
                         @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                             return phoneId.signOtrAkeHash(IdsControlChannelCrypto.PROTECTION_CLASS_D, mbHash32, rng);
                         }
                     },
                     IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(watchId.publicClassD()),
                     true)) {

            // Pre-establish a stale Watch Class-D OTR session (simulating persisted IDSOTRKeyStorage)
            byte[] a1 = watchStaleOtrD.createStartPacket();
            byte[] a2 = discardedPhoneOtrD.processNegotiationPacket(a1);
            byte[] a3 = watchStaleOtrD.processNegotiationPacket(a2);
            byte[] a4 = discardedPhoneOtrD.processNegotiationPacket(a3);
            watchStaleOtrD.processNegotiationPacket(a4);
            assertTrue(watchStaleOtrD.isReady());

            // Bring up encrypted TCP 1024 + Urgent data lane
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, 1050L)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1060L)) { }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            byte[] watchHelloEnc = watchId.encryptClassD(
                    IdsControlChannelCodec.encodePayload(watchHello), phoneId.publicClassD(), rng);
            watchHello.destroy();
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    4400, 0, UUID.randomUUID().toString(), null,
                    "localdelivery", "localdelivery",
                    "UTunDelivery-Default-Urgent", null);
            byte[] setupEnc = watchId.encryptClassD(IdsControlChannelCodec.encodePayload(setup), phoneId.publicClassD(), rng);
            setup.destroy();
            ByteArrayOutputStream initCtrl = new ByteArrayOutputStream();
            initCtrl.write(IdsControlChannelCodec.framePayload(watchHelloEnc));
            initCtrl.write(IdsControlChannelCodec.framePayload(setupEnc));
            List<byte[]> initReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(initCtrl.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                    initReplies.addAll(s.outboundPayloads());
                }
            }
            for (byte[] utunPkt : initReplies) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : inRes.deliveredBytes()) {
                                watchCtrlRawDec.pushRawFrames(bytes);
                            }
                        }
                    }
                }
            }
            List<byte[]> initDataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, initDataOut);
            assertEquals(1, session.readyDataLaneCount());

            // Watch sends stale encrypted 0x18 Class-D frame -> Companion must initiate 0x0A DHCommit!
            byte[] staleWire = wrapEncryptedOtr0x18(1, 2, 3, 1, 70L,
                    watchStaleOtrD.signAndProtectMessage(IdsSocketPairCodec.encodeKeepAlive()));
            List<byte[]> renegStartPkts = new ArrayList<>();
            List<IdsUtunSession.Event> staleEvents = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(staleWire)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    renegStartPkts.addAll(s.outboundPayloads());
                    staleEvents.addAll(s.events());
                }
            }
            assertTrue("Companion must initiate OTR_NEGOTIATION_TX on unknown encrypted 0x18",
                    staleEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX
                            && e.summary().contains("idsotr-300-2-UTunDelivery_Default_Urgent")));

            String expectedToken = "idsotr-300-2-UTunDelivery_Default_Urgent";
            byte[] compStartAke = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), renegStartPkts, expectedToken);
            // Watch feeds Companion's DHCommit into its existing kDone session -> resets & sends DHKey!
            byte[] watchDhKey = watchStaleOtrD.processNegotiationPacket(compStartAke);
            byte[] encDhKey = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(expectedToken, 1L, watchDhKey),
                    phoneId.publicClassD(), rng);
            List<byte[]> compRevealPkts = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(encDhKey))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    compRevealPkts.addAll(s.outboundPayloads());
                }
            }
            byte[] compRevealAke = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), compRevealPkts, expectedToken);
            byte[] watchSig = watchStaleOtrD.processNegotiationPacket(compRevealAke);
            assertTrue(watchStaleOtrD.isReady());

            byte[] encSig = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(expectedToken, 1L, watchSig),
                    phoneId.publicClassD(), rng);
            List<IdsUtunSession.Event> finalEvents = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(encSig))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1350L)) {
                    finalEvents.addAll(s.events());
                }
            }
            assertTrue("Companion must finish initiator AKE and emit OTR_SESSION_READY",
                    finalEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_SESSION_READY));

            // Watch sends encrypted NSS Device About reply (pbType=6) -> Companion decrypts and delivers!
            byte[] aboutBytes = "about-watch34".getBytes(StandardCharsets.UTF_8);
            IdsSocketPairCodec.ProtobufMessage aboutPb = new IdsSocketPairCodec.ProtobufMessage(
                    71L, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    "com.apple.private.alloy.systemsettings", 6, true, aboutBytes, null);
            byte[] encAbout = watchStaleOtrD.signAndProtectMessage(IdsSocketPairCodec.encodeProtobuf(aboutPb));
            aboutPb.destroy();
            for (byte[] seg : watchUrgent.send(wrapEncryptedOtr0x18(1, 2, 3, 1, 71L, encAbout))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                    decodeSocketPairFromWire(watchUrgent, watchDataDec, s.outboundPayloads());
                }
            }
            try (IdsUtunSession.InboundAppMessage about = session.pollInboundAppMessage()) {
                assertNotNull("Encrypted NSS Device About reply must be delivered after re-negotiation", about);
                assertEquals("com.apple.private.alloy.systemsettings", about.topic());
                assertEquals(6, about.protobufType());
                assertArrayEquals(aboutBytes, about.copyPayload());
            }
        }
    }

    private static byte[] wrapEncryptedOtr0x18(
            int version, int protectionClass, int priorityCode, int streamId, long seq, byte[] encryptedPayload) {
        int bodyLen = 8 + encryptedPayload.length;
        byte[] out = new byte[5 + bodyLen];
        out[0] = 0x18;
        out[1] = (byte) ((bodyLen >>> 24) & 0xFF);
        out[2] = (byte) ((bodyLen >>> 16) & 0xFF);
        out[3] = (byte) ((bodyLen >>> 8) & 0xFF);
        out[4] = (byte) (bodyLen & 0xFF);
        out[5] = (byte) ((version & 0x0F) | 0xC0);
        out[6] = (byte) ((protectionClass & 0x03) | ((priorityCode & 0x03) << 6));
        out[7] = (byte) ((streamId >>> 8) & 0xFF);
        out[8] = (byte) (streamId & 0xFF);
        out[9] = (byte) ((seq >>> 24) & 0xFF);
        out[10] = (byte) ((seq >>> 16) & 0xFF);
        out[11] = (byte) ((seq >>> 8) & 0xFF);
        out[12] = (byte) (seq & 0xFF);
        System.arraycopy(encryptedPayload, 0, out, 13, encryptedPayload.length);
        return out;
    }

    private static byte[] extractDecryptedOtrNegotiationData(
            Ipv6TcpStream watchControl,
            IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
            IdsMessageProtectionIdentity watchId,
            byte[] phoneClassDPub,
            List<byte[]> phoneUtunPkts,
            String expectedToken) throws Exception {
        for (byte[] utunPkt : phoneUtunPkts) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                    try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] bytes : inRes.deliveredBytes()) {
                            for (byte[] encFrame : watchCtrlRawDec.pushRawFrames(bytes)) {
                                byte[] plain = watchId.decryptClassD(encFrame, phoneClassDPub);
                                if (plain.length >= 10 && (plain[0] & 0xFF) == IdsControlChannelCodec.TYPE_OTR_NEGOTIATION) {
                                    assertEquals(1, plain[1] & 0xFF);
                                    int tokLen = ((plain[2] & 0xFF) << 8) | (plain[3] & 0xFF);
                                    String tok = new String(plain, 4, tokLen, StandardCharsets.UTF_8);
                                    assertEquals(expectedToken, tok);
                                    int dataLen = ((plain[4 + tokLen + 4] & 0xFF) << 8) | (plain[4 + tokLen + 5] & 0xFF);
                                    return Arrays.copyOfRange(plain, 4 + tokLen + 6, 4 + tokLen + 6 + dataLen);
                                }
                            }
                        }
                    }
                }
            }
        }
        throw new AssertionError("No encrypted TYPE_OTR_NEGOTIATION (0x0A) frame found for token=" + expectedToken);
    }

    @Test
    public void companionOperationalSendBeforeOtrReadyQueuesInitiatesNegotiationAndFlushesEncrypted() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 9500L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4500, 1025, 9600L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchDataDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrClassC = new IdsSecOtrSession(
                     rng,
                     new IdsSecOtrSession.LocalIdentitySigner() {
                         @Override public byte[] copyLocalSigningPoint65() {
                             return watchId.copyOtrSigningPoint65(IdsControlChannelCrypto.PROTECTION_CLASS_C);
                         }
                         @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                             return watchId.signOtrAkeHash(IdsControlChannelCrypto.PROTECTION_CLASS_C, mbHash32, rng);
                         }
                     },
                     IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneId.publicClassC()),
                     true)) {

            // 1. Encrypted watchOS 5.3 control channel + unified Urgent lane
            byte[] syn = watchControl.startActiveOpen();
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(syn), 1010L)) {
                for (byte[] p : s.outboundPayloads()) {
                    try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(p);
                         Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] ack : inRes.outboundPackets()) {
                            session.acceptIdsBtLinkPayload(
                                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ack), 1020L).close();
                        }
                    }
                }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            byte[] helloEnc = watchId.encryptClassD(IdsControlChannelCodec.encodePayload(watchHello), phoneId.publicClassD(), rng);
            watchHello.destroy();
            IdsControlChannelCodec.SetupChannelMessage setupUrgent = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                    4500, 0, UUID.randomUUID().toString(), null,
                    "localdelivery", "localdelivery",
                    "UTunDelivery-Default-Urgent", null);
            byte[] setupEnc = watchId.encryptClassD(IdsControlChannelCodec.encodePayload(setupUrgent), phoneId.publicClassD(), rng);
            setupUrgent.destroy();
            List<byte[]> initCtrlOut = new ArrayList<>();
            for (byte[] frame : new byte[][]{
                    IdsControlChannelCodec.framePayload(helloEnc),
                    IdsControlChannelCodec.framePayload(setupEnc)}) {
                for (byte[] seg : watchControl.send(frame)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                        initCtrlOut.addAll(s.outboundPayloads());
                    }
                }
            }
            for (byte[] utunPkt : initCtrlOut) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : inRes.deliveredBytes()) {
                                watchCtrlRawDec.pushRawFrames(bytes);
                            }
                        }
                    }
                }
            }
            List<byte[]> initDataOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            decodeSocketPairFromWire(watchUrgent, watchDataDec, initDataOut);

            // 2. Companion sends two Class C messages (Health Restore DataMessage + SockPuppet ProtobufMessage) BEFORE Watch initiates OTR!
            String otrToken = "idsotr-300-0-UTunDelivery_Default_Urgent";
            byte[] healthBody = "health-restore-payload".getBytes(StandardCharsets.UTF_8);
            byte[] spBody = "sockpuppet-ping".getBytes(StandardCharsets.UTF_8);
            List<byte[]> ctrlInitBurst = new ArrayList<>();
            List<IdsUtunSession.Event> sendEvents = new ArrayList<>();
            try (IdsUtunSession.StepResult tx1 = session.sendApplicationData(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, healthBody,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT), true, 1200L)) {
                ctrlInitBurst.addAll(tx1.outboundPayloads());
                sendEvents.addAll(tx1.events());
            }
            try (IdsUtunSession.StepResult tx2 = session.sendApplicationProtobuf(
                    "com.apple.private.alloy.sockpuppet", 1,
                    false, spBody, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), true, 1210L)) {
                ctrlInitBurst.addAll(tx2.outboundPayloads());
                sendEvents.addAll(tx2.events());
            }

            // ZERO plaintext operational data frames may leak onto watchUrgent before AKE completes!
            List<IdsSocketPairCodec.Message> prematureData = decodeSocketPairFromWire(watchUrgent, watchDataDec, ctrlInitBurst);
            assertTrue("Operational sends must queue until SecOTR is ready instead of leaking enc=false",
                    prematureData.isEmpty());
            assertTrue("Must mark ALLOY_MESSAGE_TX as otrQueued=true",
                    sendEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                            && e.summary().contains("otrQueued=true")));
            assertEquals("Must send exactly one initial 0x0A DH-Commit (rate-limited across back-to-back sends)",
                    1L, sendEvents.stream().filter(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX).count());

            // 3. Watch completes Companion-initiated 4-message AKE over encrypted TCP 1024!
            byte[] phoneDhCommit = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), ctrlInitBurst, otrToken);
            assertEquals(IdsSecOtrSession.MSG_DH_COMMIT, phoneDhCommit[2] & 0xFF);
            byte[] watchDhKey = watchOtrClassC.processNegotiationPacket(phoneDhCommit);
            byte[] neg2Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, 1L, watchDhKey),
                    phoneId.publicClassD(), rng);
            List<byte[]> phoneRevealBurst = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg2Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    phoneRevealBurst.addAll(s.outboundPayloads());
                }
            }
            byte[] phoneRevealSig = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), phoneRevealBurst, otrToken);
            assertEquals(IdsSecOtrSession.MSG_REVEAL_SIGNATURE, phoneRevealSig[2] & 0xFF);
            byte[] watchSig = watchOtrClassC.processNegotiationPacket(phoneRevealSig);
            assertTrue("Watch SecOTR must be ready after sending Signature", watchOtrClassC.isReady());

            byte[] neg4Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, 1L, watchSig),
                    phoneId.publicClassD(), rng);
            List<byte[]> flushBurst = new ArrayList<>();
            List<IdsUtunSession.Event> readyEvents = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg4Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    flushBurst.addAll(s.outboundPayloads());
                    readyEvents.addAll(s.events());
                }
            }
            assertTrue("Companion must emit OTR_SESSION_READY with flushedQueued=2",
                    readyEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_SESSION_READY
                            && e.summary().contains("flushedQueued=2")));

            // 4. Both queued frames MUST flush immediately as encrypted 0x18 (0xC1, protClass=0 Class C) and decrypt on Watch!
            List<IdsSocketPairCodec.Message> flushedFrames = decodeSocketPairFromWire(watchUrgent, watchDataDec, flushBurst);
            assertEquals("Both queued operational frames must flush immediately on OTR_SESSION_READY",
                    2, flushedFrames.size());
            IdsSocketPairCodec.UnknownMessage otr0 = (IdsSocketPairCodec.UnknownMessage) flushedFrames.get(0);
            byte[] body0 = otr0.copyBody();
            assertEquals(0xC1, body0[0] & 0xFF);
            assertEquals(0xC0, body0[1] & 0xFF);
            IdsSocketPairCodec.Message inner0 = IdsSocketPairCodec.decode(
                    watchOtrClassC.verifyAndExposeMessage(Arrays.copyOfRange(body0, 8, body0.length)));
            assertTrue(inner0 instanceof IdsSocketPairCodec.DataMessage);
            assertArrayEquals(healthBody, ((IdsSocketPairCodec.DataMessage) inner0).payload);
            inner0.destroy();

            IdsSocketPairCodec.UnknownMessage otr1 = (IdsSocketPairCodec.UnknownMessage) flushedFrames.get(1);
            byte[] body1 = otr1.copyBody();
            assertEquals(0xC1, body1[0] & 0xFF);
            assertEquals(0xC0, body1[1] & 0xFF);
            IdsSocketPairCodec.Message inner1 = IdsSocketPairCodec.decode(
                    watchOtrClassC.verifyAndExposeMessage(Arrays.copyOfRange(body1, 8, body1.length)));
            assertTrue(inner1 instanceof IdsSocketPairCodec.ProtobufMessage);
            assertArrayEquals(spBody, ((IdsSocketPairCodec.ProtobufMessage) inner1).payload);
            inner1.destroy();
        }
    }

    @Test
    public void nsurlSessionProxyEncryptedClassCAndClassDAppAckMatchesInboundOtrClassAndRoutesMetadata() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 11100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4600, 1025, 11200L);
             Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4601, 1026, 11300L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrDefaultC = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassC(), IdsControlChannelCrypto.PROTECTION_CLASS_C);
             IdsSecOtrSession watchOtrDefaultD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D)) {

            // 1. Bring up encrypted watchOS 5.3 control channel + BOTH Urgent and Default unified lanes.
            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent", "UTunDelivery-Default-Default"},
                    new int[]{4600, 4601},
                    1050L);
            decodeSocketPairFromWire(watchUrgent, watchUrgentDec,
                    establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L));
            decodeSocketPairFromWire(watchDefault, watchDefaultDec,
                    establishDataTcpAndSendWatchHandshake(session, watchDefault, 1170L));
            assertEquals(2, session.readyDataLaneCount());

            // 2. Negotiate ONLY Class C SecOTR on UTunDelivery-Default-Default (Class D NOT ready yet!).
            String tokenDefaultC = "idsotr-200-0-UTunDelivery_Default_Default";
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultC, tokenDefaultC, 1L, 1200L);
            assertTrue(watchOtrDefaultC.isReady());

            // 3. Watch sends nsurlsessionproxy CreateSession (pbType=1) encrypted under Class C (protClass=0)!
            //    Note: nsurlsessionproxy defaults to Class D in protectionClassForTopic, so AppAck MUST still
            //    be encrypted under inbound Class C (NOT unencrypted Class D!).
            String classCReqUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] createSessionBytes = new byte[]{0x0A, 0x04, 't', 'e', 's', 't'};
            IdsSocketPairCodec.ProtobufMessage watchCreatePb = new IdsSocketPairCodec.ProtobufMessage(
                    200L, 10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC
                            | IdsSocketPairCodec.FLAG_WANTS_APP_ACK
                            | IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                    null, classCReqUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1, false, createSessionBytes, null);
            byte[] encCreate = watchOtrDefaultC.signAndProtectMessage(
                    IdsSocketPairCodec.encodeProtobuf(watchCreatePb));
            watchCreatePb.destroy();
            List<byte[]> classCReplies = new ArrayList<>();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 0, 2, 10, 200L, encCreate))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1250L)) {
                    classCReplies.addAll(s.outboundPayloads());
                }
            }

            // Verify InboundAppMessage metadata for Class C inbound message.
            try (IdsUtunSession.InboundAppMessage inC = session.pollInboundAppMessage()) {
                assertNotNull("Inbound nsurlsessionproxy protobuf must be queued", inC);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, inC.topic());
                assertFalse(inC.isDataMessage());
                assertEquals(1, inC.protobufType());
                assertFalse(inC.isResponse());
                assertEquals(classCReqUuid, inC.messageUuid());
                assertEquals("UTunDelivery-Default-Default", inC.laneName());
                assertEquals(200, inC.priority());
                assertEquals(IdsControlChannelCrypto.PROTECTION_CLASS_C, inC.otrProtectionClass());
                assertArrayEquals(createSessionBytes, inC.copyPayload());
            }

            // Verify Phone sent plaintext transport ACK + ENCRYPTED Class C AppAck (NOT unencrypted Class D!).
            List<IdsSocketPairCodec.Message> classCOutFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, classCReplies);
            int classCPlainAcks = 0;
            int classCEncAppAcks = 0;
            for (IdsSocketPairCodec.Message m : classCOutFrames) {
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                byte[] body = otr.copyBody();
                boolean enc = (body[0] & 0x80) != 0;
                int protClass = body[1] & 0x03;
                int prioCode = (body[1] >>> 6) & 0x03;
                byte[] pay = Arrays.copyOfRange(body, 8, body.length);
                if (!enc) {
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(pay);
                    assertTrue("Only transport Ack may be plaintext", inner instanceof IdsSocketPairCodec.AckMessage);
                    classCPlainAcks++;
                    inner.destroy();
                } else {
                    assertEquals("AppAck for Class C inbound must use exact Class C (0)",
                            IdsControlChannelCrypto.PROTECTION_CLASS_C, protClass);
                    assertEquals("AppAck must use Default priority code (2)", 2, prioCode);
                    byte[] dec = watchOtrDefaultC.verifyAndExposeMessage(pay);
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(dec);
                    assertTrue("Encrypted frame must decode to AppAckMessage",
                            inner instanceof IdsSocketPairCodec.AppAckMessage);
                    assertEquals(classCReqUuid, ((IdsSocketPairCodec.AppAckMessage) inner).peerResponseIdentifier);
                    classCEncAppAcks++;
                    inner.destroy();
                }
            }
            assertEquals("Must send transport ACK for inbound Class C frame", 1, classCPlainAcks);
            assertEquals("Must send encrypted Class C AppAck back to Watch", 1, classCEncAppAcks);
            classCOutFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 4. Negotiate Class D SecOTR on UTunDelivery-Default-Default and send Class D nsurlsessionproxy message.
            String tokenDefaultD = "idsotr-200-2-UTunDelivery_Default_Default";
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultD, tokenDefaultD, 1L, 1300L);
            assertTrue(watchOtrDefaultD.isReady());

            String classDReqUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] dataTaskBytes = new byte[]{0x12, 0x03, 0x01, 0x02, 0x03};
            IdsSocketPairCodec.ProtobufMessage watchTaskPb = new IdsSocketPairCodec.ProtobufMessage(
                    201L, 10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, classDReqUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    2, false, dataTaskBytes, null);
            byte[] encTask = watchOtrDefaultD.signAndProtectMessage(IdsSocketPairCodec.encodeProtobuf(watchTaskPb));
            watchTaskPb.destroy();
            List<byte[]> classDReplies = new ArrayList<>();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 2, 2, 10, 201L, encTask))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1350L)) {
                    classDReplies.addAll(s.outboundPayloads());
                }
            }

            try (IdsUtunSession.InboundAppMessage inD = session.pollInboundAppMessage()) {
                assertNotNull("Inbound Class D nsurlsessionproxy protobuf must be queued", inD);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, inD.topic());
                assertEquals(2, inD.protobufType());
                assertEquals(classDReqUuid, inD.messageUuid());
                assertEquals("UTunDelivery-Default-Default", inD.laneName());
                assertEquals(200, inD.priority());
                assertEquals(IdsControlChannelCrypto.PROTECTION_CLASS_D, inD.otrProtectionClass());
                assertArrayEquals(dataTaskBytes, inD.copyPayload());
            }

            List<IdsSocketPairCodec.Message> classDOutFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, classDReplies);
            int classDEncAppAcks = 0;
            for (IdsSocketPairCodec.Message m : classDOutFrames) {
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                byte[] body = otr.copyBody();
                if ((body[0] & 0x80) != 0) {
                    assertEquals("AppAck for Class D inbound must use exact Class D (2)",
                            IdsControlChannelCrypto.PROTECTION_CLASS_D, body[1] & 0x03);
                    byte[] dec = watchOtrDefaultD.verifyAndExposeMessage(Arrays.copyOfRange(body, 8, body.length));
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(dec);
                    assertTrue(inner instanceof IdsSocketPairCodec.AppAckMessage);
                    assertEquals(classDReqUuid, ((IdsSocketPairCodec.AppAckMessage) inner).peerResponseIdentifier);
                    classDEncAppAcks++;
                    inner.destroy();
                }
            }
            assertEquals("Must send encrypted Class D AppAck back to Watch", 1, classDEncAppAcks);
            classDOutFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 5. Outbound full-featured sendApplicationProtobuf with isResponse=true, peerResponseIdentifier,
            //    wantsAppAck=false, expectsPeerResponse=false, preferredLaneName=Default, preferredProtectionClass=C.
            String replyUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] replyPayload = "create-session-echo".getBytes(StandardCharsets.UTF_8);
            List<byte[]> replyWire;
            try (IdsUtunSession.StepResult txReply = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1,
                    true,
                    replyPayload,
                    replyUuid,
                    classCReqUuid,
                    false,
                    false,
                    "UTunDelivery-Default-Default",
                    IdsControlChannelCrypto.PROTECTION_CLASS_C,
                    1400L)) {
                replyWire = txReply.outboundPayloads();
                assertTrue(txReply.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                        && e.summary().contains("lane=UTunDelivery-Default-Default")
                        && e.summary().contains("protClass=C")
                        && e.summary().contains("resp=true")));
            }
            // Must NOT be sent on Urgent lane!
            assertTrue("Preferred Default lane send must not hit Urgent lane",
                    decodeSocketPairFromWire(watchUrgent, watchUrgentDec, replyWire).isEmpty());
            List<IdsSocketPairCodec.Message> defaultReplyFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, replyWire);
            assertEquals(1, defaultReplyFrames.size());
            IdsSocketPairCodec.UnknownMessage replyOtr = (IdsSocketPairCodec.UnknownMessage) defaultReplyFrames.get(0);
            byte[] replyBody = replyOtr.copyBody();
            assertEquals(0xC1, replyBody[0] & 0xFF);
            assertEquals("Default prio (2<<6) | Class C (0) == 0x80", 0x80, replyBody[1] & 0xFF);
            IdsSocketPairCodec.Message decodedReply = IdsSocketPairCodec.decode(
                    watchOtrDefaultC.verifyAndExposeMessage(Arrays.copyOfRange(replyBody, 8, replyBody.length)));
            assertTrue(decodedReply instanceof IdsSocketPairCodec.ProtobufMessage);
            IdsSocketPairCodec.ProtobufMessage pbReply = (IdsSocketPairCodec.ProtobufMessage) decodedReply;
            assertEquals(1, pbReply.protobufType);
            assertTrue(pbReply.response);
            assertEquals(replyUuid, pbReply.messageUuid);
            assertEquals(classCReqUuid, pbReply.peerResponseIdentifier);
            assertEquals("wantsAppAck=false must clear FLAG_WANTS_APP_ACK",
                    0, pbReply.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK);
            assertEquals("expectsPeerResponse=false must clear FLAG_EXPECTS_PEER_RESPONSE",
                    0, pbReply.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
            assertArrayEquals(replyPayload, pbReply.payload);
            decodedReply.destroy();
            defaultReplyFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 6. Outbound non-response Class D event with wantsAppAck=true & expectsPeerResponse=true,
            //    verifying Class D encryption + ALLOY_TRANSPORT_ACK_RX & ALLOY_APP_ACK_RX correlation.
            String eventUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] eventPayload = "did-receive-response".getBytes(StandardCharsets.UTF_8);
            List<byte[]> eventWire;
            try (IdsUtunSession.StepResult txEvent = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1003,
                    false,
                    eventPayload,
                    eventUuid,
                    null,
                    true,
                    true,
                    "UTunDelivery-Default-Default",
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    1420L)) {
                eventWire = txEvent.outboundPayloads();
            }
            List<IdsSocketPairCodec.Message> eventFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, eventWire);
            assertEquals(1, eventFrames.size());
            byte[] eventOtrBody = ((IdsSocketPairCodec.UnknownMessage) eventFrames.get(0)).copyBody();
            assertEquals(0xC1, eventOtrBody[0] & 0xFF);
            assertEquals("Default prio (2<<6) | Class D (2) == 0x82", 0x82, eventOtrBody[1] & 0xFF);
            IdsSocketPairCodec.ProtobufMessage pbEvent = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(
                    watchOtrDefaultD.verifyAndExposeMessage(Arrays.copyOfRange(eventOtrBody, 8, eventOtrBody.length)));
            assertEquals(1003, pbEvent.protobufType);
            assertFalse(pbEvent.response);
            assertNull(pbEvent.peerResponseIdentifier);
            assertTrue((pbEvent.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0);
            assertTrue((pbEvent.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0);
            long eventSeq = pbEvent.sequence;
            pbEvent.destroy();
            eventFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // Watch replies with transport ACK + encrypted Class D AppAck -> correlated for nsurlsessionproxy!
            byte[] ackRaw = buildOtrMessageFrame(1, false, false, 0, 2, 0, 0L, IdsSocketPairCodec.encodeAck(eventSeq, false));
            IdsSocketPairCodec.AppAckMessage watchEventAppAck = new IdsSocketPairCodec.AppAckMessage(
                    202L, 10, eventUuid, null);
            byte[] encEventAppAck = watchOtrDefaultD.signAndProtectMessage(
                    IdsSocketPairCodec.encodeAppAck(watchEventAppAck));
            watchEventAppAck.destroy();
            ByteArrayOutputStream watchAckBurst = new ByteArrayOutputStream();
            watchAckBurst.write(ackRaw);
            watchAckBurst.write(wrapEncryptedOtr0x18(1, 2, 2, 10, 202L, encEventAppAck));
            List<IdsUtunSession.Event> corrEvents = new ArrayList<>();
            for (byte[] seg : watchDefault.send(watchAckBurst.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1440L)) {
                    corrEvents.addAll(s.events());
                }
            }
            assertTrue("Must correlate ALLOY_TRANSPORT_ACK_RX for nsurlsessionproxy",
                    corrEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_TRANSPORT_ACK_RX
                            && e.summary().contains("topic=" + IdsUtunSession.NSURL_SESSION_PROXY_TOPIC)));
            assertTrue("Must correlate ALLOY_APP_ACK_RX for nsurlsessionproxy",
                    corrEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_APP_ACK_RX
                            && e.summary().contains("topic=" + IdsUtunSession.NSURL_SESSION_PROXY_TOPIC)));
            IdsUtunSession.InboundAppAck polledAppAck = session.pollInboundAppAck();
            assertNotNull(polledAppAck);
            assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, polledAppAck.topic());
            assertEquals(eventUuid, polledAppAck.peerResponseIdentifier());

            // 7. Unknown preferredLaneName falls back cleanly to ready lane; invalid protectionClass throws.
            try (IdsUtunSession.StepResult fallbackTx = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 10000, false, new byte[]{1, 2},
                    null, null, false, false, "UTunDelivery-Default-NonExistent", null, 1460L)) {
                assertTrue(fallbackTx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                        && !e.summary().contains("dropped=noReadyLane")));
            }
            assertThrows(IllegalArgumentException.class, () -> session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1, false, new byte[0],
                    null, null, false, false, null, 3, 1470L));
            assertThrows(IllegalArgumentException.class, () -> session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1, false, new byte[0],
                    null, null, false, false, null, -1, 1470L));
        }
    }

    @Test
    public void outboundBackpressureDetectsUnackedTcpBytesAndPendingOtrQueueUntilDrained() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 12100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4700, 1025, 12200L);
             Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4701, 1026, 12300L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrDefaultD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D)) {

            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent", "UTunDelivery-Default-Default"},
                    new int[]{4700, 4701},
                    1050L);
            List<byte[]> urgentInitOut = establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L);
            for (byte[] ack : feedWireToPeerTcpForPort(watchUrgent, urgentInitOut, 4700)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1155L)) { }
            }
            List<byte[]> defaultInitOut = establishDataTcpAndSendWatchHandshake(session, watchDefault, 1170L);
            for (byte[] ack : feedWireToPeerTcpForPort(watchDefault, defaultInitOut, 4701)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1175L)) { }
            }

            assertEquals("Initial lanes must have 0 unacked bytes after handshake ACKs",
                    0, session.maxUnacknowledgedSendBytes());
            assertFalse("Freshly ready lanes must not report backpressure", session.hasOutboundBackpressure());

            // 1. Pending OTR queue backpressure: queue 32 frames before Class D OTR AKE finishes.
            List<byte[]> initOtrCtrlPkts = new ArrayList<>();
            for (int i = 0; i < IdsUtunSession.PENDING_OTR_BACKPRESSURE_FRAMES - 1; i++) {
                try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, new byte[]{1, 2, 3},
                        null, null, false, false,
                        "UTunDelivery-Default-Default", IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        1200L + i)) {
                    initOtrCtrlPkts.addAll(tx.outboundPayloads());
                }
            }
            assertFalse("31 pending OTR frames must remain below 32-frame backpressure threshold",
                    session.hasOutboundBackpressure());
            assertFalse(session.hasOutboundBackpressure("UTunDelivery-Default-Default"));

            try (IdsUtunSession.StepResult tx32 = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, new byte[]{1, 2, 3},
                    null, null, false, false,
                    "UTunDelivery-Default-Default", IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    1240L)) {
                initOtrCtrlPkts.addAll(tx32.outboundPayloads());
            }
            assertTrue("32 pending OTR frames must trigger hasOutboundBackpressure()",
                    session.hasOutboundBackpressure());
            assertTrue("Default lane must report OTR queue backpressure",
                    session.hasOutboundBackpressure("UTunDelivery-Default-Default"));
            assertFalse("Unrelated Urgent lane must not report Default lane's OTR queue backpressure",
                    session.hasOutboundBackpressure("UTunDelivery-Default-Urgent"));

            // Complete Companion-initiated Class D OTR AKE -> flushes all 32 queued frames.
            String tokenDefaultD = "idsotr-200-2-UTunDelivery_Default_Default";
            byte[] dhCommit = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), initOtrCtrlPkts, tokenDefaultD);
            byte[] watchDhKey = watchOtrDefaultD.processNegotiationPacket(dhCommit);
            byte[] neg2Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(tokenDefaultD, 1L, watchDhKey),
                    phoneId.publicClassD(), rng);
            List<byte[]> revealPkts = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg2Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    revealPkts.addAll(s.outboundPayloads());
                }
            }
            byte[] phoneReveal = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), revealPkts, tokenDefaultD);
            byte[] watchSig = watchOtrDefaultD.processNegotiationPacket(phoneReveal);
            byte[] neg4Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(tokenDefaultD, 1L, watchSig),
                    phoneId.publicClassD(), rng);
            List<byte[]> flushedWire = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg4Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1350L)) {
                    flushedWire.addAll(s.outboundPayloads());
                }
            }
            // Watch receives flushed Default-lane data segments and sends TCP ACKs back to Companion.
            for (byte[] ack : feedWireToPeerTcpForPort(watchDefault, flushedWire, 4701)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1360L)) { }
            }
            assertFalse("Backpressure must clear once OTR queue flushes and Watch ACKs TCP",
                    session.hasOutboundBackpressure());

            // 2. TCP unacknowledged send bytes >= 32 KiB backpressure.
            byte[] chunk6k = new byte[6 * 1024];
            Arrays.fill(chunk6k, (byte) 0x5A);
            List<byte[]> burstWire = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, chunk6k,
                        null, null, false, false,
                        "UTunDelivery-Default-Default", IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        1400L + i)) {
                    burstWire.addAll(tx.outboundPayloads());
                }
            }
            assertTrue("Unacked TCP send bytes must exceed 32 KiB threshold",
                    session.maxUnacknowledgedSendBytes() >= IdsUtunSession.OUTBOUND_TCP_BACKPRESSURE_BYTES);
            assertTrue("hasOutboundBackpressure() must be true when TCP unacked >= 32 KiB",
                    session.hasOutboundBackpressure());
            assertTrue("Default lane must report TCP backpressure",
                    session.hasOutboundBackpressure("UTunDelivery-Default-Default"));
            assertFalse("Urgent lane has 0 unacked bytes and must not report backpressure",
                    session.hasOutboundBackpressure("UTunDelivery-Default-Urgent"));

            // Feed Watch TCP ACKs back to Companion -> drains TCP send buffer and clears backpressure!
            for (byte[] ack : feedWireToPeerTcpForPort(watchDefault, burstWire, 4701)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, 1500L)) { }
            }
            assertEquals("All Default-lane bytes should be ACKed", 0, session.maxUnacknowledgedSendBytes());
            assertFalse("hasOutboundBackpressure() must clear after Watch TCP ACKs",
                    session.hasOutboundBackpressure());
            assertFalse(session.hasOutboundBackpressure("UTunDelivery-Default-Default"));
        }
    }

    @Test
    public void plaintextOtr0x18WithWantsAppAckKeepsUnencryptedMetadataAndAppAckBeforeAndAfterSecOtrReady() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 13100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4800, 1025, 13200L);
             Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4801, 1026, 13300L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrDefaultD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D);
             IdsSecOtrSession watchOtrDefaultC = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassC(), IdsControlChannelCrypto.PROTECTION_CLASS_C)) {

            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent", "UTunDelivery-Default-Default"},
                    new int[]{4800, 4801},
                    1050L);
            decodeSocketPairFromWire(watchUrgent, watchUrgentDec,
                    establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L));
            decodeSocketPairFromWire(watchDefault, watchDefaultDec,
                    establishDataTcpAndSendWatchHandshake(session, watchDefault, 1170L));
            assertEquals(2, session.readyDataLaneCount());

            // (a) BEFORE SecOTR is established: plaintext 0x18 (enc=false, protClass=2, prio=2) with FLAG_WANTS_APP_ACK.
            String beforeUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] beforePayload = "plain-before-otr".getBytes(StandardCharsets.UTF_8);
            IdsSocketPairCodec.ProtobufMessage beforePb = new IdsSocketPairCodec.ProtobufMessage(
                    300L, 10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, beforeUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1, false, beforePayload, null);
            byte[] beforeWire = buildOtrMessageFrame(
                    1, false, false, IdsControlChannelCrypto.PROTECTION_CLASS_D, 2, 10, 300L,
                    IdsSocketPairCodec.encodeProtobuf(beforePb));
            beforePb.destroy();

            List<byte[]> beforeOut = new ArrayList<>();
            List<IdsUtunSession.Event> beforeEvents = new ArrayList<>();
            for (byte[] seg : watchDefault.send(beforeWire)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1200L)) {
                    beforeOut.addAll(s.outboundPayloads());
                    beforeEvents.addAll(s.events());
                }
            }

            try (IdsUtunSession.InboundAppMessage inBefore = session.pollInboundAppMessage()) {
                assertNotNull("Plaintext 0x18 message must be delivered before SecOTR", inBefore);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, inBefore.topic());
                assertEquals(beforeUuid, inBefore.messageUuid());
                assertEquals("UTunDelivery-Default-Default", inBefore.laneName());
                assertEquals(200, inBefore.priority());
                assertEquals("Plaintext 0x18 (enc=false) must report otrProtectionClass == -1",
                        -1, inBefore.otrProtectionClass());
                assertArrayEquals(beforePayload, inBefore.copyPayload());
            }

            assertFalse("Plaintext 0x18 AppAck must NEVER initiate 0x0A SecOTR AKE",
                    beforeEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX));
            assertEquals("No control-channel 0x0A packets may be emitted for plaintext 0x18 AppAck",
                    0, countControlChannelTcpDataPackets(beforeOut));

            List<IdsSocketPairCodec.Message> beforeOutFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, beforeOut);
            int beforeTransportAcks = 0;
            int beforePlainAppAcks = 0;
            for (IdsSocketPairCodec.Message m : beforeOutFrames) {
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                byte[] body = otr.copyBody();
                assertEquals("All outbound frames for plaintext 0x18 must be unencrypted (enc=false, shouldEnc=false)",
                        0, body[0] & 0xC0);
                IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(Arrays.copyOfRange(body, 8, body.length));
                if (inner instanceof IdsSocketPairCodec.AckMessage ack) {
                    assertEquals(300L, ack.sequence);
                    beforeTransportAcks++;
                } else if (inner instanceof IdsSocketPairCodec.AppAckMessage appAck) {
                    assertEquals(beforeUuid, appAck.peerResponseIdentifier);
                    assertEquals(IdsControlChannelCrypto.PROTECTION_CLASS_D, body[1] & 0x03);
                    assertEquals(2, (body[1] >>> 6) & 0x03);
                    beforePlainAppAcks++;
                }
                inner.destroy();
            }
            assertEquals(1, beforeTransportAcks);
            assertEquals("Must immediately emit plaintext AppAck before SecOTR", 1, beforePlainAppAcks);
            beforeOutFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // Verify decoupled 0x18 header topic-fallback class hint still resolves Class-C when FLAG_HAS_TOPIC is absent.
            NanoRegistryPropertyCodec.PropertiesChanged watchSnap = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(new NanoRegistryPropertyCodec.Property(
                            "productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch3,4"))),
                    700_000_005.0);
            IdsSocketPairCodec.ProtobufMessage noTopicClassC = NanoRegistryPropertyCodec.envelope(
                    305L, 99, 0, null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    null, watchSnap, null);
            byte[] noTopicWire = buildOtrMessageFrame(
                    1, false, false, IdsControlChannelCrypto.PROTECTION_CLASS_C, 3, 99, 305L,
                    IdsSocketPairCodec.encodeProtobuf(noTopicClassC));
            noTopicClassC.destroy();
            watchSnap.destroy();
            for (byte[] seg : watchUrgent.send(noTopicWire)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1220L)) { }
            }
            assertTrue("Plaintext 0x18 without FLAG_HAS_TOPIC must still resolve Class-C topic via header class hint",
                    session.watchPropertiesReceived());

            // Establish BOTH Class D and Class C SecOTR on UTunDelivery-Default-Default.
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultD, "idsotr-200-2-UTunDelivery_Default_Default", 1L, 1250L);
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultC, "idsotr-200-0-UTunDelivery_Default_Default", 1L, 1300L);
            assertTrue(watchOtrDefaultD.isReady());
            assertTrue(watchOtrDefaultC.isReady());

            // (b) AFTER SecOTR is ready: plaintext 0x18 (enc=false) with FLAG_WANTS_APP_ACK MUST stay strictly plaintext!
            for (int protClass : new int[]{IdsControlChannelCrypto.PROTECTION_CLASS_D, IdsControlChannelCrypto.PROTECTION_CLASS_C}) {
                long seq = protClass == IdsControlChannelCrypto.PROTECTION_CLASS_D ? 301L : 302L;
                String afterUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
                byte[] afterPayload = ("plain-after-otr-" + protClass).getBytes(StandardCharsets.UTF_8);
                IdsSocketPairCodec.ProtobufMessage afterPb = new IdsSocketPairCodec.ProtobufMessage(
                        seq, 10,
                        IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        null, afterUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                        2, false, afterPayload, null);
                byte[] afterWire = buildOtrMessageFrame(
                        1, false, false, protClass, 2, 10, seq,
                        IdsSocketPairCodec.encodeProtobuf(afterPb));
                afterPb.destroy();

                List<byte[]> afterOut = new ArrayList<>();
                List<IdsUtunSession.Event> afterEvents = new ArrayList<>();
                for (byte[] seg : watchDefault.send(afterWire)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1350L + seq)) {
                        afterOut.addAll(s.outboundPayloads());
                        afterEvents.addAll(s.events());
                    }
                }

                try (IdsUtunSession.InboundAppMessage inAfter = session.pollInboundAppMessage()) {
                    assertNotNull("Plaintext 0x18 message must be delivered after SecOTR", inAfter);
                    assertEquals(afterUuid, inAfter.messageUuid());
                    assertEquals(200, inAfter.priority());
                    assertEquals("Plaintext 0x18 (enc=false) must STILL report otrProtectionClass == -1 after SecOTR ready",
                            -1, inAfter.otrProtectionClass());
                    assertArrayEquals(afterPayload, inAfter.copyPayload());
                }
                assertFalse(afterEvents.stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX));

                List<IdsSocketPairCodec.Message> afterOutFrames =
                        decodeSocketPairFromWire(watchDefault, watchDefaultDec, afterOut);
                int afterTransportAcks = 0;
                int afterPlainAppAcks = 0;
                for (IdsSocketPairCodec.Message m : afterOutFrames) {
                    IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                    byte[] body = otr.copyBody();
                    assertEquals("AppAck for plaintext 0x18 MUST remain strictly plaintext (enc=false) even when SecOTR is ready",
                            0, body[0] & 0xC0);
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(Arrays.copyOfRange(body, 8, body.length));
                    if (inner instanceof IdsSocketPairCodec.AckMessage ack) {
                        assertEquals(seq, ack.sequence);
                        afterTransportAcks++;
                    } else if (inner instanceof IdsSocketPairCodec.AppAckMessage appAck) {
                        assertEquals(afterUuid, appAck.peerResponseIdentifier);
                        assertEquals(protClass, body[1] & 0x03);
                        assertEquals(2, (body[1] >>> 6) & 0x03);
                        afterPlainAppAcks++;
                    }
                    inner.destroy();
                }
                assertEquals(1, afterTransportAcks);
                assertEquals(1, afterPlainAppAcks);
                afterOutFrames.forEach(IdsSocketPairCodec.Message::destroy);
            }
        }
    }

    @Test
    public void encryptedMultiFragmentNsurlSessionProxyPreservesMetadataAndIsolatesInterleavedFragments() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 14100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4900, 1025, 14200L);
             Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4901, 1026, 14300L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrDefaultC = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassC(), IdsControlChannelCrypto.PROTECTION_CLASS_C);
             IdsSecOtrSession watchOtrDefaultD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D)) {

            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent", "UTunDelivery-Default-Default"},
                    new int[]{4900, 4901},
                    1050L);
            decodeSocketPairFromWire(watchUrgent, watchUrgentDec,
                    establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L));
            decodeSocketPairFromWire(watchDefault, watchDefaultDec,
                    establishDataTcpAndSendWatchHandshake(session, watchDefault, 1170L));

            // Establish BOTH Class C and Class D SecOTR on UTunDelivery-Default-Default.
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultC, "idsotr-200-0-UTunDelivery_Default_Default", 1L, 1200L);
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultD, "idsotr-200-2-UTunDelivery_Default_Default", 1L, 1250L);

            // Build >8,000 B (17,000 B -> 3 fragments) nsurlsessionproxy ProtobufMessage encrypted under Class C (0).
            // Using Class C proves otrProtectionClass survives reassembly instead of defaulting to Class D!
            String encFragUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] largePayload = new byte[17_000];
            for (int i = 0; i < largePayload.length; i++) {
                largePayload[i] = (byte) ((i * 31 + 7) & 0xFF);
            }
            IdsSocketPairCodec.ProtobufMessage largePb = new IdsSocketPairCodec.ProtobufMessage(
                    500L, 10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, encFragUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1006, false, largePayload, null);
            List<byte[]> encFrags = IdsSocketPairCodec.fragment(42L, IdsSocketPairCodec.encodeProtobuf(largePb));
            largePb.destroy();
            assertEquals("17,000 B payload must split into 3 SocketPair fragments", 3, encFrags.size());

            // Build bogus 3-fragment and 2-fragment payloads reusing the EXACT same fragmentedMessageId=42L
            // to attempt splicing and bucket poisoning across plaintext, Class D, and raw SocketPair contexts.
            byte[] bogus3Payload = new byte[17_000];
            Arrays.fill(bogus3Payload, (byte) 0xEE);
            IdsSocketPairCodec.ProtobufMessage bogus3Pb = new IdsSocketPairCodec.ProtobufMessage(
                    590L, 10, IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, bogus3Payload, null);
            List<byte[]> bogus3Frags = IdsSocketPairCodec.fragment(42L, IdsSocketPairCodec.encodeProtobuf(bogus3Pb));
            bogus3Pb.destroy();

            byte[] bogus2Payload = new byte[9_000];
            Arrays.fill(bogus2Payload, (byte) 0xDD);
            IdsSocketPairCodec.ProtobufMessage bogus2Pb = new IdsSocketPairCodec.ProtobufMessage(
                    591L, 10, IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, bogus2Payload, null);
            List<byte[]> bogus2Frags = IdsSocketPairCodec.fragment(42L, IdsSocketPairCodec.encodeProtobuf(bogus2Pb));
            bogus2Pb.destroy();
            assertEquals(2, bogus2Frags.size());

            // 1. Send encrypted Class C fragment 0/3.
            byte[] encFrag0 = wrapEncryptedOtr0x18(
                    1, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 500L,
                    watchOtrDefaultC.signAndProtectMessage(encFrags.get(0)));
            List<byte[]> out0 = new ArrayList<>();
            for (byte[] seg : watchDefault.send(encFrag0)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    out0.addAll(s.outboundPayloads());
                }
            }
            assertNull("Incomplete 0/3 encrypted fragment must not deliver yet", session.pollInboundAppMessage());
            assertTrue("Incomplete 0/3 encrypted fragment must not emit SocketPair ACKs yet",
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, out0).isEmpty());

            // 2. Interleave mismatched fragments with the EXACT same fragId=42L across other contexts:
            //    (a) Plaintext 0x18(0x15) splice (frag 1/3) + poisoning conflict (frag 0/2) in (false, 0, 200)
            //    (b) Encrypted Class D 0x18(0x15) splice (frag 1/3) + poisoning conflict (frag 0/2) in (true, 2, 200)
            //    (c) Raw SocketPair 0x15 splice (frag 1/3) + poisoning conflict (frag 0/2) in (false, -1, -1)
            List<byte[]> hostileFrames = List.of(
                    buildOtrMessageFrame(1, false, false, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 590L, bogus3Frags.get(1)),
                    buildOtrMessageFrame(1, false, false, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 591L, bogus2Frags.get(0)),
                    wrapEncryptedOtr0x18(1, IdsControlChannelCrypto.PROTECTION_CLASS_D, 2, 10, 590L,
                            watchOtrDefaultD.signAndProtectMessage(bogus3Frags.get(1))),
                    wrapEncryptedOtr0x18(1, IdsControlChannelCrypto.PROTECTION_CLASS_D, 2, 10, 591L,
                            watchOtrDefaultD.signAndProtectMessage(bogus2Frags.get(0))),
                    bogus3Frags.get(1),
                    bogus2Frags.get(0));
            List<IdsUtunSession.Event> hostileEvents = new ArrayList<>();
            long hostileTime = 1320L;
            for (byte[] hostile : hostileFrames) {
                for (byte[] seg : watchDefault.send(hostile)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), hostileTime)) {
                        hostileEvents.addAll(s.events());
                    }
                }
                hostileTime += 5L;
            }
            assertNull("Interleaved hostile fragments must not complete or splice encrypted assembly",
                    session.pollInboundAppMessage());
            long resetWarnings = hostileEvents.stream()
                    .filter(e -> e.kind() == IdsUtunSession.EventKind.UNKNOWN_FRAME_OBSERVED
                            && e.summary().contains("fragment bucket reset")
                            && e.summary().contains("payload bytes logged=false"))
                    .count();
            assertEquals("All 3 conflicting non-Class-C buckets must log content-free bucket resets without crashing",
                    3L, resetWarnings);

            // 3. Send encrypted Class C fragments 1/3 and 2/3 -> completes intact!
            byte[] encFrag1 = wrapEncryptedOtr0x18(
                    1, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 500L,
                    watchOtrDefaultC.signAndProtectMessage(encFrags.get(1)));
            for (byte[] seg : watchDefault.send(encFrag1)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1360L)) { }
            }
            assertNull("Incomplete 1/3 encrypted fragment must not deliver yet", session.pollInboundAppMessage());

            byte[] encFrag2 = wrapEncryptedOtr0x18(
                    1, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 500L,
                    watchOtrDefaultC.signAndProtectMessage(encFrags.get(2)));
            List<byte[]> out2 = new ArrayList<>();
            for (byte[] seg : watchDefault.send(encFrag2)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1370L)) {
                    out2.addAll(s.outboundPayloads());
                }
            }

            try (IdsUtunSession.InboundAppMessage reassembled = session.pollInboundAppMessage()) {
                assertNotNull("Encrypted 3-fragment nsurlsessionproxy message must reassemble intact", reassembled);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, reassembled.topic());
                assertEquals(1006, reassembled.protobufType());
                assertEquals(encFragUuid, reassembled.messageUuid());
                assertEquals("UTunDelivery-Default-Default", reassembled.laneName());
                assertEquals("Inbound priority must survive multi-fragment reassembly", 200, reassembled.priority());
                assertEquals("Inbound Class C otrProtectionClass must survive multi-fragment reassembly",
                        IdsControlChannelCrypto.PROTECTION_CLASS_C, reassembled.otrProtectionClass());
                assertArrayEquals("Reassembled payload must match exact original bytes without splicing",
                        largePayload, reassembled.copyPayload());
            }

            List<IdsSocketPairCodec.Message> out2Frames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, out2);
            int transportAcks = 0;
            int encClassCAppAcks = 0;
            for (IdsSocketPairCodec.Message m : out2Frames) {
                IdsSocketPairCodec.UnknownMessage otr = (IdsSocketPairCodec.UnknownMessage) m;
                byte[] body = otr.copyBody();
                boolean enc = (body[0] & 0x80) != 0;
                byte[] pay = Arrays.copyOfRange(body, 8, body.length);
                if (!enc) {
                    IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(pay);
                    assertTrue("Only transport ACK may be plaintext for encrypted multi-fragment message",
                            inner instanceof IdsSocketPairCodec.AckMessage);
                    assertEquals(500L, ((IdsSocketPairCodec.AckMessage) inner).sequence);
                    transportAcks++;
                    inner.destroy();
                } else {
                    assertEquals("Encrypted AppAck after reassembly must preserve Class C (0)",
                            IdsControlChannelCrypto.PROTECTION_CLASS_C, body[1] & 0x03);
                    assertEquals("Encrypted AppAck after reassembly must preserve Default priority code (2)",
                            2, (body[1] >>> 6) & 0x03);
                    IdsSocketPairCodec.Message inner =
                            IdsSocketPairCodec.decode(watchOtrDefaultC.verifyAndExposeMessage(pay));
                    assertTrue(inner instanceof IdsSocketPairCodec.AppAckMessage);
                    assertEquals(encFragUuid, ((IdsSocketPairCodec.AppAckMessage) inner).peerResponseIdentifier);
                    encClassCAppAcks++;
                    inner.destroy();
                }
            }
            assertEquals("Must emit exactly one transport ACK upon fragment completion", 1, transportAcks);
            assertEquals("Must emit encrypted Class C AppAck upon fragment completion", 1, encClassCAppAcks);
            out2Frames.forEach(IdsSocketPairCodec.Message::destroy);

            // 4. Verify the reset plaintext bucket (false, 0, 200) cleanly reassembles a subsequent valid 2-fragment
            //    message without throwing IllegalStateException!
            String recoveryUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            byte[] recoveryPayload = new byte[9_000];
            Arrays.fill(recoveryPayload, (byte) 0x42);
            IdsSocketPairCodec.ProtobufMessage recoveryPb = new IdsSocketPairCodec.ProtobufMessage(
                    505L, 10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, recoveryUuid, IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1006, false, recoveryPayload, null);
            List<byte[]> recoveryFrags = IdsSocketPairCodec.fragment(43L, IdsSocketPairCodec.encodeProtobuf(recoveryPb));
            recoveryPb.destroy();
            assertEquals(2, recoveryFrags.size());
            List<byte[]> recoveryOut = new ArrayList<>();
            for (byte[] frag : recoveryFrags) {
                byte[] plainOtr = buildOtrMessageFrame(
                        1, false, false, IdsControlChannelCrypto.PROTECTION_CLASS_C, 2, 10, 505L, frag);
                for (byte[] seg : watchDefault.send(plainOtr)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                        recoveryOut.addAll(s.outboundPayloads());
                    }
                }
            }
            try (IdsUtunSession.InboundAppMessage recovered = session.pollInboundAppMessage()) {
                assertNotNull("Previously reset plaintext bucket must cleanly reassemble future fragments", recovered);
                assertEquals(recoveryUuid, recovered.messageUuid());
                assertEquals(-1, recovered.otrProtectionClass());
                assertArrayEquals(recoveryPayload, recovered.copyPayload());
            }
            List<IdsSocketPairCodec.Message> recoveryOutFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, recoveryOut);
            assertTrue("Recovered plaintext fragmented message must emit plaintext AppAck",
                    recoveryOutFrames.stream().anyMatch(m -> {
                        byte[] b = ((IdsSocketPairCodec.UnknownMessage) m).copyBody();
                        if ((b[0] & 0xC0) != 0) {
                            return false;
                        }
                        IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(Arrays.copyOfRange(b, 8, b.length));
                        try {
                            return inner instanceof IdsSocketPairCodec.AppAckMessage aa
                                    && recoveryUuid.equals(aa.peerResponseIdentifier);
                        } finally {
                            inner.destroy();
                        }
                    }));
            recoveryOutFrames.forEach(IdsSocketPairCodec.Message::destroy);
        }
    }

    private static int countControlChannelTcpDataPackets(List<byte[]> wirePackets) {
        int count = 0;
        for (byte[] wire : wirePackets) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                if (pkt.kind == IdsUtunPacketCodec.Kind.TCP
                        && pkt.sourcePort == 1024
                        && pkt.destinationPort == 1024) {
                    Ipv6TcpPacketCodec.Packet seg = Ipv6TcpPacketCodec.decode(pkt.syntheticIpv6Packet(), false);
                    if (seg.payload.length > 0) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static List<byte[]> feedWireToPeerTcpForPort(
            Ipv6TcpStream peer, List<byte[]> wirePackets, int destinationPort) {
        List<byte[]> replies = new ArrayList<>();
        for (byte[] wire : wirePackets) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.destinationPort == destinationPort) {
                    assertTrue(pkt.checksumValid);
                    try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] ipv6 : res.outboundPackets()) {
                            replies.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6));
                        }
                    }
                }
            }
        }
        return replies;
    }

    private static IdsSecOtrSession createWatchOtrSession(
            SecureRandom rng,
            IdsMessageProtectionIdentity watchId,
            byte[] phoneClassPublicKey,
            int protectionClass) throws Exception {
        return new IdsSecOtrSession(
                rng,
                new IdsSecOtrSession.LocalIdentitySigner() {
                    @Override public byte[] copyLocalSigningPoint65() {
                        return watchId.copyOtrSigningPoint65(protectionClass);
                    }
                    @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                        return watchId.signOtrAkeHash(protectionClass, mbHash32, rng);
                    }
                },
                IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneClassPublicKey),
                true);
    }

    private static void establishEncryptedWatchOs53Lanes(
            IdsUtunSession session,
            Ipv6TcpStream watchControl,
            IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
            IdsMessageProtectionIdentity watchId,
            IdsMessageProtectionIdentity phoneId,
            SecureRandom rng,
            String[] laneNames,
            int[] watchPorts,
            long nowMs) throws Exception {
        byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
        List<byte[]> synAck;
        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, nowMs)) {
            synAck = s.outboundPayloads();
        }
        for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
            try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, nowMs + 10L)) { }
        }
        IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
        byte[] helloEnc = watchId.encryptClassD(
                IdsControlChannelCodec.encodePayload(watchHello), phoneId.publicClassD(), rng);
        watchHello.destroy();

        ByteArrayOutputStream initCtrl = new ByteArrayOutputStream();
        initCtrl.write(IdsControlChannelCodec.framePayload(helloEnc));
        for (int i = 0; i < laneNames.length; i++) {
            IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    watchPorts[i], 0, UUID.randomUUID().toString(), null,
                    "localdelivery", "localdelivery", laneNames[i], null);
            byte[] setupEnc = watchId.encryptClassD(
                    IdsControlChannelCodec.encodePayload(setup), phoneId.publicClassD(), rng);
            setup.destroy();
            initCtrl.write(IdsControlChannelCodec.framePayload(setupEnc));
        }
        List<byte[]> initReplies = new ArrayList<>();
        for (byte[] seg : watchControl.send(initCtrl.toByteArray())) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 50L)) {
                initReplies.addAll(s.outboundPayloads());
            }
        }
        for (byte[] utunPkt : initReplies) {
            try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                    try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] bytes : inRes.deliveredBytes()) {
                            watchCtrlRawDec.pushRawFrames(bytes);
                        }
                    }
                }
            }
        }
    }

    private static void completeWatchInitiatedOtrAke(
            IdsUtunSession session,
            Ipv6TcpStream watchControl,
            IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
            IdsMessageProtectionIdentity watchId,
            IdsMessageProtectionIdentity phoneId,
            SecureRandom rng,
            IdsSecOtrSession watchOtr,
            String otrToken,
            long count,
            long nowMs) throws Exception {
        byte[] watchStart = watchOtr.createStartPacket();
        byte[] neg1Enc = watchId.encryptClassD(
                IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, count, watchStart),
                phoneId.publicClassD(), rng);
        List<byte[]> neg1Replies = new ArrayList<>();
        for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg1Enc))) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs)) {
                neg1Replies.addAll(s.outboundPayloads());
            }
        }
        byte[] phoneDhKey = extractDecryptedOtrNegotiationData(
                watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), neg1Replies, otrToken);
        byte[] watchReveal = watchOtr.processNegotiationPacket(phoneDhKey);
        byte[] neg3Enc = watchId.encryptClassD(
                IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, count, watchReveal),
                phoneId.publicClassD(), rng);
        List<byte[]> neg3Replies = new ArrayList<>();
        for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg3Enc))) {
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                    IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 20L)) {
                neg3Replies.addAll(s.outboundPayloads());
            }
        }
        byte[] phoneSig = extractDecryptedOtrNegotiationData(
                watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), neg3Replies, otrToken);
        byte[] done = watchOtr.processNegotiationPacket(phoneSig);
        assertEquals(0, done.length);
    }

    private static IdsControlChannelCrypto controlCryptoFor(
            IdsMessageProtectionIdentity identity, SecureRandom rng) {
        return new IdsControlChannelCrypto() {
            @Override
            public byte[] encryptControlMessage(byte[] plaintext, byte[] peerClassDPublicKey) throws Exception {
                return identity.encryptClassD(plaintext, peerClassDPublicKey, rng);
            }

            @Override
            public byte[] decryptControlMessage(byte[] encrypted, byte[] peerClassDPublicKey) throws Exception {
                return identity.decryptClassD(encrypted, peerClassDPublicKey);
            }

            @Override
            public byte[] decryptControlMessageUnverified(byte[] encrypted) throws Exception {
                return identity.decryptClassDWithoutPeerKey(encrypted);
            }

            @Override
            public byte[] copyLocalOtrSigningPoint(int wireProtectionClass) {
                return identity.copyOtrSigningPoint65(wireProtectionClass);
            }

            @Override
            public byte[] signOtrAkeHash(int wireProtectionClass, byte[] mbHash32) throws Exception {
                return identity.signOtrAkeHash(wireProtectionClass, mbHash32, rng);
            }
        };
    }

    @Test
    public void serviceMapIsolationUuidCorrelatedTopiclessReplyAndPriorityMatchedLaneSelection() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 15100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4800, 1025, 15200L);
             Ipv6TcpStream watchDefault = Ipv6TcpStream.active(zero, zero, 4801, 1026, 15300L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSocketPairCodec.StreamDecoder watchDefaultDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrDefaultD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D);
             IdsSecOtrSession watchOtrUrgentD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D)) {

            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent", "UTunDelivery-Default-Default"},
                    new int[]{4800, 4801},
                    1050L);
            decodeSocketPairFromWire(watchUrgent, watchUrgentDec,
                    establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L));
            decodeSocketPairFromWire(watchDefault, watchDefaultDec,
                    establishDataTcpAndSendWatchHandshake(session, watchDefault, 1170L));
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrDefaultD, "idsotr-200-2-UTunDelivery_Default_Default", 1L, 1200L);
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrUrgentD, "idsotr-300-2-UTunDelivery_Default_Urgent", 1L, 1250L);

            // 1. Watch sends inbound nsurlsessionproxy with FLAG_HAS_TOPIC on streamId=10.
            //    This MUST NOT suppress FLAG_HAS_TOPIC on Phone's outbound nsurlsessionproxy frames!
            IdsSocketPairCodec.ProtobufMessage watchIn = new IdsSocketPairCodec.ProtobufMessage(
                    300L, 10, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1, false, new byte[]{0x0A, 0x01, 0x01}, null);
            byte[] encWatchIn = watchOtrDefaultD.signAndProtectMessage(IdsSocketPairCodec.encodeProtobuf(watchIn));
            watchIn.destroy();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 2, 2, 10, 300L, encWatchIn))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1300L)) {
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, s.outboundPayloads());
                }
            }
            try (IdsUtunSession.InboundAppMessage m = session.pollInboundAppMessage()) {
                assertNotNull(m);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, m.topic());
            }

            // 2. Outbound nsurlsessionproxy with preferredLaneName=null and preferredPriority=200:
            //    - MUST select UTunDelivery-Default-Default (prio 200), NOT blindly Urgent-300!
            //    - MUST still include FLAG_HAS_TOPIC because Watch has NOT sent 0x27 ServiceMap yet!
            String callbackUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> callbackWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1003,
                    false,
                    "did-receive-resp".getBytes(StandardCharsets.UTF_8),
                    callbackUuid,
                    null,
                    false,
                    true,
                    null,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    IdsUtunConnectionName.PRIORITY_DEFAULT,
                    1320L)) {
                callbackWire = tx.outboundPayloads();
                assertTrue("preferredPriority=200 must pick Default lane",
                        tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                                && e.summary().contains("lane=UTunDelivery-Default-Default")
                                && e.summary().contains("prio=200")));
            }
            assertTrue("preferredPriority=200 must not hit Urgent lane",
                    decodeSocketPairFromWire(watchUrgent, watchUrgentDec, callbackWire).isEmpty());
            List<IdsSocketPairCodec.Message> cbFrames =
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, callbackWire);
            assertEquals(1, cbFrames.size());
            byte[] cbOtrBody = ((IdsSocketPairCodec.UnknownMessage) cbFrames.get(0)).copyBody();
            assertEquals("0x18 header must carry prio=200 (2<<6) | Class D (2) == 0x82", 0x82, cbOtrBody[1] & 0xFF);
            IdsSocketPairCodec.ProtobufMessage cbPb = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(
                    watchOtrDefaultD.verifyAndExposeMessage(Arrays.copyOfRange(cbOtrBody, 8, cbOtrBody.length)));
            assertTrue("Outbound MUST retain FLAG_HAS_TOPIC until 0x27 ServiceMap RX",
                    (cbPb.flags & IdsSocketPairCodec.FLAG_HAS_TOPIC) != 0);
            assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, cbPb.topic);
            cbPb.destroy();
            cbFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 3. Outbound with preferredLaneName=null and preferredPriority=300 picks Urgent lane & 0x18 prio=300.
            List<byte[]> urgentWire;
            try (IdsUtunSession.StepResult txUrg = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1006,
                    false,
                    "urgent-chunk".getBytes(StandardCharsets.UTF_8),
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    null,
                    false,
                    true,
                    null,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    IdsUtunConnectionName.PRIORITY_URGENT,
                    1330L)) {
                urgentWire = txUrg.outboundPayloads();
                assertTrue("preferredPriority=300 must pick Urgent lane",
                        txUrg.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                                && e.summary().contains("lane=UTunDelivery-Default-Urgent")
                                && e.summary().contains("prio=300")));
            }
            List<IdsSocketPairCodec.Message> urgFrames =
                    decodeSocketPairFromWire(watchUrgent, watchUrgentDec, urgentWire);
            assertEquals(1, urgFrames.size());
            byte[] urgOtrBody = ((IdsSocketPairCodec.UnknownMessage) urgFrames.get(0)).copyBody();
            assertEquals("0x18 header must carry prio=300 (3<<6) | Class D (2) == 0xC2", 0xC2, urgOtrBody[1] & 0xFF);
            urgFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // 4. Send 80 more operational messages (> old 64 cap) to verify callbackUuid is NOT evicted (cap=512).
            for (int i = 0; i < 80; i++) {
                try (IdsUtunSession.StepResult filler = session.sendApplicationProtobuf(
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, 1006, false, new byte[]{1},
                        UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null, false, true,
                        "UTunDelivery-Default-Default", IdsControlChannelCrypto.PROTECTION_CLASS_D, 200, 1340L + i)) {
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, filler.outboundPayloads())
                            .forEach(IdsSocketPairCodec.Message::destroy);
                }
            }

            // 5. Watch advertises 0x27 ServiceMap(streamId=10, service=otaupdate) (Watch's INCOMING map!).
            //    This MUST NOT pollute observedPeerStreamTopics (Watch's OUTGOING map) AND MUST cause
            //    a topic-less Watch frame on streamId=10 to keep resolving to nsurlsessionproxy!
            byte[] smFrame = buildOtrMessageFrame(1, false, false, 0, 2, 0, 0L,
                    IdsSocketPairCodec.encodeServiceMap(
                            new IdsSocketPairCodec.ServiceMapMessage(1, 10, SoftwareUpdateCodec.TOPIC)));
            for (byte[] seg : watchDefault.send(smFrame)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1450L)) {
                    assertTrue(s.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.SERVICE_MAP_RX
                            && e.summary().contains("service=" + SoftwareUpdateCodec.TOPIC)));
                }
            }
            // Also map local incoming streamId=2 to otaupdate via an inbound inline otaupdate frame,
            // then send a topic-less nsurlsessionproxy REPLY (isResponse=true, peerResponseIdentifier=callbackUuid)
            // on streamId=2 -> MUST still resolve to nsurlsessionproxy via outboundOperationalTopicByUuid!
            IdsSocketPairCodec.DataMessage otaInline = new IdsSocketPairCodec.DataMessage(
                    301L, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    SoftwareUpdateCodec.TOPIC, new byte[]{1, 2}, null);
            byte[] encOta = watchOtrDefaultD.signAndProtectMessage(IdsSocketPairCodec.encodeData(otaInline));
            otaInline.destroy();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 2, 2, 2, 301L, encOta))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1460L)) {
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, s.outboundPayloads())
                            .forEach(IdsSocketPairCodec.Message::destroy);
                }
            }
            try (IdsUtunSession.InboundAppMessage otaIn = session.pollInboundAppMessage()) {
                assertNotNull(otaIn);
                assertEquals(SoftwareUpdateCodec.TOPIC, otaIn.topic());
            }

            // Now Watch sends topic-less isResponse=true reply for callbackUuid on streamId=2 (mapped to otaupdate!):
            IdsSocketPairCodec.ProtobufMessage topiclessReply = new IdsSocketPairCodec.ProtobufMessage(
                    302L, 2, 0, callbackUuid,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    null, 1003, true, "disp-allow".getBytes(StandardCharsets.UTF_8), null);
            byte[] encReply = watchOtrDefaultD.signAndProtectMessage(
                    IdsSocketPairCodec.encodeProtobuf(topiclessReply));
            topiclessReply.destroy();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 2, 2, 2, 302L, encReply))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1470L)) {
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, s.outboundPayloads())
                            .forEach(IdsSocketPairCodec.Message::destroy);
                }
            }
            try (IdsUtunSession.InboundAppMessage routedReply = session.pollInboundAppMessage()) {
                assertNotNull("Topic-less reply must be delivered", routedReply);
                assertEquals("UUID-correlated reply must route to nsurlsessionproxy despite streamId collision with otaupdate",
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, routedReply.topic());
                assertTrue(routedReply.isResponse());
                assertEquals(callbackUuid, routedReply.peerResponseIdentifier());
                assertEquals(1003, routedReply.protobufType());
            }

            // 6. Verify 0x27 ServiceMap(10, otaupdate) did NOT overwrite observedPeerStreamTopics[10] (still nsurlsessionproxy!):
            IdsSocketPairCodec.ProtobufMessage topiclessStream10 = new IdsSocketPairCodec.ProtobufMessage(
                    303L, 10, 0, null,
                    UUID.randomUUID().toString().toUpperCase(Locale.ROOT),
                    null, 5, false, new byte[]{0x08, 0x01}, null);
            byte[] encStream10 = watchOtrDefaultD.signAndProtectMessage(
                    IdsSocketPairCodec.encodeProtobuf(topiclessStream10));
            topiclessStream10.destroy();
            for (byte[] seg : watchDefault.send(wrapEncryptedOtr0x18(1, 2, 2, 10, 303L, encStream10))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1480L)) {
                    decodeSocketPairFromWire(watchDefault, watchDefaultDec, s.outboundPayloads())
                            .forEach(IdsSocketPairCodec.Message::destroy);
                }
            }
            try (IdsUtunSession.InboundAppMessage routed10 = session.pollInboundAppMessage()) {
                assertNotNull(routed10);
                assertEquals("0x27 ServiceMap RX must not pollute observedPeerStreamTopics for streamId=10",
                        IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, routed10.topic());
            }
        }
    }

    @Test
    public void sendApplicationProtobufFallbackToUrgentBindsHeaderAndOtrTokenToSelectedLane() throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
             IdsUtunSession session = IdsUtunSession.create(
                     rng, UUID.randomUUID(), null, phoneId.publicBundle(), true, false, false, "16U569", 2,
                     controlCryptoFor(phoneId, rng),
                     watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(),
                     true, 1000L);
             Ipv6TcpStream watchControl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 16100L);
             Ipv6TcpStream watchUrgent = Ipv6TcpStream.active(zero, zero, 4900, 1025, 16200L);
             IdsControlChannelCodec.StreamDecoder watchCtrlRawDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
             IdsSocketPairCodec.StreamDecoder watchUrgentDec = new IdsSocketPairCodec.StreamDecoder();
             IdsSecOtrSession watchOtrUrgentD = createWatchOtrSession(
                     rng, watchId, phoneId.publicClassD(), IdsControlChannelCrypto.PROTECTION_CLASS_D)) {

            // Open ONLY UTunDelivery-Default-Urgent (Default lane not yet open).
            establishEncryptedWatchOs53Lanes(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    new String[]{"UTunDelivery-Default-Urgent"},
                    new int[]{4900},
                    1050L);
            decodeSocketPairFromWire(watchUrgent, watchUrgentDec,
                    establishDataTcpAndSendWatchHandshake(session, watchUrgent, 1150L));
            completeWatchInitiatedOtrAke(
                    session, watchControl, watchCtrlRawDec, watchId, phoneId, rng,
                    watchOtrUrgentD, "idsotr-300-2-UTunDelivery_Default_Urgent", 1L, 1200L);

            // Request sendApplicationProtobuf with preferredLaneName=null and preferredPriority=200 (Default):
            // Must fall back to UTunDelivery-Default-Urgent with 0x18 prio=300 (0xC2) and encrypt directly
            // under idsotr-300-2-UTunDelivery_Default_Urgent (NEVER initiating AKE for bogus cross-priority token!).
            byte[] payload = "fallback-to-urgent".getBytes(StandardCharsets.UTF_8);
            String msgUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
            List<byte[]> fallbackWire;
            try (IdsUtunSession.StepResult tx = session.sendApplicationProtobuf(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    1003,
                    false,
                    payload,
                    msgUuid,
                    null,
                    false,
                    true,
                    null,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    IdsUtunConnectionName.PRIORITY_DEFAULT,
                    1300L)) {
                fallbackWire = tx.outboundPayloads();
                assertTrue("Fallback must log selected Urgent lane with prio=300 and not otrQueued",
                        tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.ALLOY_MESSAGE_TX
                                && e.summary().contains("lane=UTunDelivery-Default-Urgent")
                                && e.summary().contains("prio=300")
                                && !e.summary().contains("otrQueued=true")));
                assertFalse("Fallback must NEVER initiate SecOTR AKE on control channel",
                        tx.events().stream().anyMatch(e -> e.kind() == IdsUtunSession.EventKind.OTR_NEGOTIATION_TX));
                assertFalse("Must NEVER synthesize cross-priority token idsotr-200-2-UTunDelivery_Default_Urgent",
                        tx.events().stream().anyMatch(e -> e.summary().contains("idsotr-200-2-UTunDelivery_Default_Urgent")));
            }
            List<IdsSocketPairCodec.Message> urgentFrames =
                    decodeSocketPairFromWire(watchUrgent, watchUrgentDec, fallbackWire);
            assertEquals("Expected 1 encrypted 0x18 frame on Urgent lane", 1, urgentFrames.size());
            byte[] otrBody = ((IdsSocketPairCodec.UnknownMessage) urgentFrames.get(0)).copyBody();
            assertEquals("0x18 header must bind to selected Urgent lane prio=300 (3<<6) | Class D (2) == 0xC2",
                    0xC2, otrBody[1] & 0xFF);
            IdsSocketPairCodec.ProtobufMessage decrypted = (IdsSocketPairCodec.ProtobufMessage) IdsSocketPairCodec.decode(
                    watchOtrUrgentD.verifyAndExposeMessage(Arrays.copyOfRange(otrBody, 8, otrBody.length)));
            assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, decrypted.topic);
            assertEquals(1003, decrypted.protobufType);
            assertEquals(msgUuid, decrypted.messageUuid);
            assertArrayEquals(payload, decrypted.payload);
            decrypted.destroy();
            urgentFrames.forEach(IdsSocketPairCodec.Message::destroy);

            // Defense-in-depth: even if an inbound encrypted 0x18 frame claims prio=200 on Urgent lane
            // with no ready prio=200 session, canonicalOtrToken must derive UTunDelivery_Default_Default
            // (NEVER idsotr-200-2-UTunDelivery_Default_Urgent).
            byte[] bogusCrossPrioFrame = wrapEncryptedOtr0x18(1, 2, 2, 10, 777L, new byte[]{1, 2, 3, 4});
            List<String> rxEventSummaries = new ArrayList<>();
            for (byte[] seg : watchUrgent.send(bogusCrossPrioFrame)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1400L)) {
                    for (IdsUtunSession.Event e : s.events()) {
                        rxEventSummaries.add(e.summary());
                    }
                }
            }
            assertTrue("Defense-in-depth canonicalOtrToken must derive idsotr-200-2-UTunDelivery_Default_Default",
                    rxEventSummaries.stream().anyMatch(s -> s.contains("idsotr-200-2-UTunDelivery_Default_Default")));
            assertFalse("canonicalOtrToken must NEVER synthesize idsotr-200-2-UTunDelivery_Default_Urgent",
                    rxEventSummaries.stream().anyMatch(s -> s.contains("idsotr-200-2-UTunDelivery_Default_Urgent")));
        }
    }

    private static void writeU16String(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.writeBytes(b);
    }
}
