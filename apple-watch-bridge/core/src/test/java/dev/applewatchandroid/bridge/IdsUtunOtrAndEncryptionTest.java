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

/** UTun SecOTR framing, fragmentation, AKE negotiation, renegotiation, and Class-D key capture tests. */
public final class IdsUtunOtrAndEncryptionTest {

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
                byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationCodecsTest.FOUNDATION_REQUEST_ARCHIVE);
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
}
