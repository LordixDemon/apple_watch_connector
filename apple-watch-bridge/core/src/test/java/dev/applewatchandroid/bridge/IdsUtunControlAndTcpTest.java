package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.IdsUtunTestSupport.*;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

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
import org.junit.Test;

/** UTun control-channel TCP handshake, Hello negotiation, encryption reconnect, and backpressure tests. */
public final class IdsUtunControlAndTcpTest {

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
}
