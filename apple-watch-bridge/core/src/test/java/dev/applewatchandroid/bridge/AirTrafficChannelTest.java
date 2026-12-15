package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import static dev.applewatchandroid.bridge.IdsModernTestRig.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class AirTrafficChannelTest {
    // Deliberately ends in "-d" to verify raw-stream isolation against the "-d" UTun suffix trap.
    private static final String AIRTRAFFIC_ACCOUNT = "acct-airtraffic";
    private static final String AIRTRAFFIC_SERVICE = IdsEncryptedChannelPolicy.AIRTRAFFIC_SERVICE;
    private static final String AIRTRAFFIC_DOMAIN = "media-d";
    private static final String AIRTRAFFIC_CONNECTOR =
            AIRTRAFFIC_ACCOUNT + "/" + AIRTRAFFIC_SERVICE + "/" + AIRTRAFFIC_DOMAIN;

    @Test
    public void wireCodecMatchesLiveWatch61ProtobufFieldsAndFailsClosedOnMalformed() throws Exception {
        byte[] params = AppleBinaryPropertyList.encode(Map.of("HostInfo", "AndroidCompanion", "LibraryID", "lib-1"));
        byte[] framedPing;
        byte[] framedBegin;
        byte[] framedErr;
        try (var ping = AirTrafficWireCodec.ATMessage.ping(1, 0);
             var begin = AirTrafficWireCodec.ATMessage.beginSyncSession(2, 42, AirTrafficWireCodec.DATA_CLASS_MEDIA, params);
             var errResp = AirTrafficWireCodec.ATMessage.errorResponse(
                     3, 42,
                     new AirTrafficWireCodec.ATError(
                             AirTrafficWireCodec.ERROR_DOMAIN,
                             AirTrafficWireCodec.ERROR_REQUEST_NOT_VALID,
                             "request not valid"))) {
            assertTrue(ping.isRequest());
            assertTrue(ping.isPing());
            assertEquals(0, ping.kind.wireValue);
            assertTrue(begin.isBeginSyncSession());
            assertTrue(errResp.isResponse());
            assertTrue(errResp.hasError());
            assertTrue(begin.toString().contains("paramsWithheld=true"));

            // Verify exact Watch6,1 / 23U95 field tags from docs/WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md §2:
            // Ping = {1: 0, 2: 1, 20: {1: "Ping"}} -> tags 0x08 (f1), 0x10 (f2), 0xa2 0x01 (f20)
            byte[] rawPing = AirTrafficWireCodec.encodePayload(ping);
            assertArrayEquals(
                    new byte[]{
                            0x08, 0x00,             // field 1 = 0 (REQUEST)
                            0x10, 0x01,             // field 2 = 1 (messageId)
                            (byte) 0xa2, 0x01, 0x06, // field 20 (request submessage, len 6)
                            0x0a, 0x04, 'P', 'i', 'n', 'g' // sub-field 1 = "Ping"
                    },
                    rawPing);

            // Response error = {1: 1, 2: 3, 3: 42, 21: {1: {1: "ATError", 3: 23, 4: "request not valid"}}}
            byte[] rawErr = AirTrafficWireCodec.encodePayload(errResp);
            // Field 21 wire tag is (21 << 3) | 2 = 0xaa 0x01
            assertEquals(0x08, rawErr[0] & 0xff);
            assertEquals(0x01, rawErr[1] & 0xff);
            assertTrue(containsSubsequence(rawErr, new byte[]{(byte) 0xaa, 0x01}));
            assertArrayEquals("wakeup".getBytes(StandardCharsets.US_ASCII), AirTrafficWireCodec.wakeupPayload());

            framedPing = AirTrafficWireCodec.encodeFramed(ping);
            framedBegin = AirTrafficWireCodec.encodeFramed(begin);
            framedErr = AirTrafficWireCodec.encodeFramed(errResp);
        }

        // Coalesced + 1-byte split push into StreamDecoder.
        byte[] combined = new byte[framedPing.length + framedBegin.length + framedErr.length];
        System.arraycopy(framedPing, 0, combined, 0, framedPing.length);
        System.arraycopy(framedBegin, 0, combined, framedPing.length, framedBegin.length);
        System.arraycopy(framedErr, 0, combined, framedPing.length + framedBegin.length, framedErr.length);

        List<AirTrafficWireCodec.ATMessage> decoded = new ArrayList<>();
        try (var decoder = new AirTrafficWireCodec.StreamDecoder()) {
            for (int i = 0; i < combined.length; i++) {
                decoded.addAll(decoder.push(new byte[]{combined[i]}));
            }
            assertEquals(3, decoded.size());
            assertTrue(decoded.get(0).isPing());
            assertEquals(1, decoded.get(0).messageId);
            assertTrue(decoded.get(1).isBeginSyncSession());
            assertEquals(42, decoded.get(1).sessionId);
            assertEquals("Media", decoded.get(1).dataClass);
            assertArrayEquals(params, decoded.get(1).parameters());
            assertTrue(decoded.get(2).isResponse());
            assertTrue(decoded.get(2).hasError());
            assertEquals("ATError", decoded.get(2).error.domain());
            assertEquals(23L, decoded.get(2).error.code());
            assertEquals("request not valid", decoded.get(2).error.localizedDescription());
        } finally {
            for (var m : decoded) m.close();
        }

        // Malformed lengths fail closed and poison the decoder.
        try (var decoder = new AirTrafficWireCodec.StreamDecoder()) {
            assertThrows(IllegalArgumentException.class, () -> decoder.push(new byte[]{0x00}));
            assertThrows(IllegalStateException.class, () -> decoder.push(framedPing));
        }
        try (var decoder = new AirTrafficWireCodec.StreamDecoder()) {
            // 5-byte varint with high bits set (overflows int32 / MAX_FRAME_LENGTH).
            assertThrows(IllegalArgumentException.class,
                    () -> decoder.push(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x10}));
        }
    }

    @Test
    public void defaultProductionPolicyRemainsFailClosedForAirTraffic() {
        IdsServiceConnectorName airTrafficName = IdsServiceConnectorName.of(
                AIRTRAFFIC_ACCOUNT, AIRTRAFFIC_SERVICE, AIRTRAFFIC_DOMAIN);

        // Existing fail-closed contracts must remain 100% unchanged.
        assertThrows(IllegalArgumentException.class, () -> IdsIpsecServiceRoute.localDelivery(airTrafficName));
        assertThrows(IllegalArgumentException.class, () -> IdsApplicationRoute.forTopic(AIRTRAFFIC_SERVICE));
        assertNull(IdsEncryptedChannelPolicy.PRODUCTION_DEFAULT.match(airTrafficName));

        SecureRandom random = new SecureRandom();
        IdsControlChannelCodec.SetupEncryptedChannelMessage setup =
                makeAirTrafficSetup(random, 2100, 1001);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> IdsEncryptedDataChannelSession.respondToInitialRequest(new IdsSsrcMap(), random, setup));

            try (IdsModernSessionCoordinator phone = modernCoordinator(100, PHONE_D, WATCH_D, PHONE_C, WATCH_C,
                    "00000000-0000-4000-8000-000000000001");
                 IdsModernSessionCoordinator watch = modernCoordinator(300, WATCH_D, PHONE_D, WATCH_C, PHONE_C,
                         "00000000-0000-4000-8000-000000000002")) {
                establishControl(phone, watch);

                // Send Type-6 AirTraffic Setup over Watch control channel while phone is on PRODUCTION_DEFAULT.
                byte[] setupFrame = IdsControlChannelCodec.encodeFramed(setup);
                try (var sent = sendControlFrame(watch, setupFrame);
                     var pumped = pumpByIpv6(phone, watch, sent)) {
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED));
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED));
                    assertFalse(phone.dataByService.containsKey(AIRTRAFFIC_CONNECTOR));
                }
            }
        } finally {
            setup.destroy();
        }
    }

    @Test
    public void optedInAirTrafficRunsRawStreamAndCleanlySupersedesSecondSetupWithoutSpoofingNanoRegistry()
            throws Exception {
        SecureRandom random = new SecureRandom();
        try (IdsModernSessionCoordinator phone = modernCoordinator(100, PHONE_D, WATCH_D, PHONE_C, WATCH_C,
                "00000000-0000-4000-8000-000000000001");
             IdsModernSessionCoordinator watch = modernCoordinator(300, WATCH_D, PHONE_D, WATCH_C, PHONE_C,
                     "00000000-0000-4000-8000-000000000002");
             AirTrafficSessionController phoneAt = new AirTrafficSessionController()) {

            phone.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.airTraffic());
            watch.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.airTraffic());

            // Wrong connector (CLOUD/61315) or null data class must fail closed (never alias to CONTROL_SERVICE!).
            assertNull(IdsServiceConnectorCoordinator.routeForIncoming(
                    AIRTRAFFIC_CONNECTOR, phone.transport.cloud, OrdinaryIkeAuth.DataClass.CLASS_C,
                    IdsEncryptedChannelPolicy.airTraffic()));
            assertNull(IdsServiceConnectorCoordinator.routeForIncoming(
                    AIRTRAFFIC_CONNECTOR, phone.transport.cloud, OrdinaryIkeAuth.DataClass.CLASS_D,
                    IdsEncryptedChannelPolicy.airTraffic()));
            assertNull(IdsServiceConnectorCoordinator.routeForIncoming(
                    AIRTRAFFIC_CONNECTOR, phone.transport.normal, null,
                    IdsEncryptedChannelPolicy.airTraffic()));

            // Single-class opt-in policies must still fail closed when traffic arrives on a disallowed class.
            IdsEncryptedChannelPolicy classCOnlyPolicy = name -> {
                if (name == null || !AIRTRAFFIC_SERVICE.equals(name.service)) return null;
                return new IdsEncryptedChannelPolicy.ChannelSpec(
                        IdsIpsecServiceRoute.dedicatedService(
                                name,
                                IdsIpsecServiceRoute.Connector.NORMAL,
                                IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C),
                        IdsEncryptedChannelPolicy.FramingMode.RAW_STREAM,
                        IdsEncryptedChannelPolicy.ConnectorDirection.PASSIVE_AWAIT_PEER,
                        true,
                        true);
            };
            assertNull(IdsServiceConnectorCoordinator.routeForIncoming(
                    AIRTRAFFIC_CONNECTOR, phone.transport.normal, OrdinaryIkeAuth.DataClass.CLASS_D,
                    classCOnlyPolicy));
            assertThrows(IllegalArgumentException.class, () ->
                    IdsServiceConnectorCoordinator.requireCanonicalRoute(
                            IdsIpsecServiceRoute.dedicatedService(
                                    IdsServiceConnectorName.parseCanonical(AIRTRAFFIC_CONNECTOR),
                                    IdsIpsecServiceRoute.Connector.NORMAL,
                                    IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D),
                            classCOnlyPolicy));

            establishControl(phone, watch);

            // --- Channel #1: Watch opens SetupEncryptedChannel + NWSC Class-C on 61314 ---
            IdsControlChannelCodec.SetupEncryptedChannelMessage setup1 = makeAirTrafficSetup(random, 2201, 2001);
            try {
                byte[] frame1 = IdsControlChannelCodec.encodeFramed(setup1);
                try (var sent = sendControlFrame(watch, frame1);
                     var pumped = pumpByIpv6(phone, watch, sent)) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED));
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_ESTABLISHED));
                }
            } finally {
                setup1.destroy();
            }

            IdsIpsecServiceRoute watchRoute = IdsIpsecServiceRoute.dedicatedService(
                    IdsServiceConnectorName.parseCanonical(AIRTRAFFIC_CONNECTOR),
                    IdsIpsecServiceRoute.Connector.NORMAL,
                    IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C);

            long watchConn1;
            try (var opened = watch.transport.openService(watchRoute)) {
                watchConn1 = opened.connectionId;
                try (var pumped = pumpTransportPacket(phone, watch, opened.packet())) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED));
                    // Raw-stream channel must NEVER emit socket-pair Handshake or DATA_CHANNEL_JOINED!
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.HANDSHAKE_SENT));
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED));
                }
            }
            phoneAt.onChannelJoined(AIRTRAFFIC_CONNECTOR);
            // Host-speaks-first probe: createHostPing encodes a live Ping request and never loops on Watch OK response.
            byte[] hostPing = phoneAt.createHostPing(AIRTRAFFIC_CONNECTOR);
            assertNotNull(hostPing);
            try (var watchPingDecoder = new AirTrafficWireCodec.StreamDecoder()) {
                List<AirTrafficWireCodec.ATMessage> probed = watchPingDecoder.push(hostPing);
                try {
                    assertEquals(1, probed.size());
                    assertTrue(probed.get(0).isPing());
                    assertEquals(1, probed.get(0).messageId);
                } finally {
                    for (var m : probed) m.close();
                }
            }
            byte[] watchOkForHostPing;
            try (var ok = AirTrafficWireCodec.ATMessage.okResponse(1, 0, null)) {
                watchOkForHostPing = AirTrafficWireCodec.encodeFramed(ok);
            }
            assertTrue(phoneAt.onRawBytes(AIRTRAFFIC_CONNECTOR, watchOkForHostPing).isEmpty());
            assertEquals(1, phoneAt.responsesReceived());
            assertEquals(0, phoneAt.errorResponsesReceived());

            // Even with "-d" suffix domain, AirTraffic must NEVER satisfy NanoRegistry lane readiness!
            assertFalse(phone.dataLanesReadyForApplication());
            assertFalse(phone.classDLaneStableForApplication());
            assertFalse(phone.classCLaneStableForApplication());
            assertEquals(0, phone.snapshot().dataSessionCount);

            // Watch sends Ping + BeginSyncSession over raw TCP stream; phone decodes and replies cleanly.
            byte[] pingBytes;
            byte[] beginBytes;
            try (var ping = AirTrafficWireCodec.ATMessage.ping(10, 0);
                 var begin = AirTrafficWireCodec.ATMessage.beginSyncSession(11, 77, "Media", null)) {
                pingBytes = AirTrafficWireCodec.encodeFramed(ping);
                beginBytes = AirTrafficWireCodec.encodeFramed(begin);
            }
            byte[] burst1 = new byte[pingBytes.length + beginBytes.length];
            System.arraycopy(pingBytes, 0, burst1, 0, pingBytes.length);
            System.arraycopy(beginBytes, 0, burst1, pingBytes.length, beginBytes.length);

            List<byte[]> phoneReplies = new ArrayList<>();
            try (var sent = watch.transport.sendApplication(watchConn1, burst1);
                 var pumped = pumpTransportBatch(phone, watch, sent)) {
                assertTrue(pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) >= 1);
                for (ModernObservedEvent ev : pumped.events) {
                    if ("phone".equals(ev.owner)
                            && ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) {
                        phoneReplies.addAll(phoneAt.onRawBytes(ev.service, ev.payload));
                    }
                }
            }
            assertEquals(2, phoneReplies.size());

            // Send phone's AirTraffic replies back and verify Watch receives exact Pong + BeginSyncSession ATError.
            try (var watchDecoder = new AirTrafficWireCodec.StreamDecoder()) {
                List<AirTrafficWireCodec.ATMessage> receivedByWatch = new ArrayList<>();
                for (byte[] reply : phoneReplies) {
                    try (var out = phone.sendRawStreamBytes(AIRTRAFFIC_CONNECTOR, reply);
                         var pumped = pumpByIpv6(phone, watch, out)) {
                        assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_SENT));
                    }
                }
                // Verify via direct decode of what phone queued that frames are well-formed.
                for (byte[] reply : phoneReplies) {
                    receivedByWatch.addAll(watchDecoder.push(reply));
                }
                try {
                    assertEquals(2, receivedByWatch.size());
                    assertTrue(receivedByWatch.get(0).isOkResponse());
                    assertEquals(10, receivedByWatch.get(0).messageId);
                    assertTrue(receivedByWatch.get(1).isResponse());
                    assertEquals(11, receivedByWatch.get(1).messageId);
                    assertTrue(receivedByWatch.get(1).hasError());
                    assertEquals(AirTrafficWireCodec.ERROR_NO_HANDLER, receivedByWatch.get(1).error.code());
                } finally {
                    for (var msg : receivedByWatch) msg.close();
                }
            }

            // --- Channel #2: Watch sends a SECOND SetupEncryptedChannel for the SAME connector ---
            // Before our fix this threw IllegalStateException("IDS encrypted data channel is already established").
            int ssrcsBefore = phone.snapshot().setupSsrcCount;
            IdsControlChannelCodec.SetupEncryptedChannelMessage setup2 = makeAirTrafficSetup(random, 2202, 2002);
            try {
                byte[] frame2 = IdsControlChannelCodec.encodeFramed(setup2);
                try (var sent = sendControlFrame(watch, frame2);
                     var pumped = pumpByIpv6(phone, watch, sent)) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_SUPERSEDED));
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED));
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_ESTABLISHED));
                }
            } finally {
                setup2.destroy();
            }
            phoneAt.onChannelSuperseded(AIRTRAFFIC_CONNECTOR);
            // Old SSRC was released before allocating the new one — zero SSRC leak!
            assertEquals(ssrcsBefore, phone.snapshot().setupSsrcCount);

            // Watch opens second NWSC connection on channel #2 and sends EndSyncSession.
            long watchConn2;
            try (var opened2 = watch.transport.openService(watchRoute)) {
                watchConn2 = opened2.connectionId;
                try (var pumped = pumpTransportPacket(phone, watch, opened2.packet())) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED));
                }
            }
            phoneAt.onChannelJoined(AIRTRAFFIC_CONNECTOR);

            byte[] endBytes;
            try (var end = AirTrafficWireCodec.ATMessage.endSyncSession(12, 77, "Media", null)) {
                endBytes = AirTrafficWireCodec.encodeFramed(end);
            }
            List<byte[]> endReplies = new ArrayList<>();
            try (var sent = watch.transport.sendApplication(watchConn2, endBytes);
                 var pumped = pumpTransportBatch(phone, watch, sent)) {
                for (ModernObservedEvent ev : pumped.events) {
                    if ("phone".equals(ev.owner)
                            && ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) {
                        endReplies.addAll(phoneAt.onRawBytes(ev.service, ev.payload));
                    }
                }
            }
            assertEquals(1, endReplies.size());
            assertEquals(1, phoneAt.channelsSuperseded());
            assertEquals(2, phoneAt.channelsJoined());
            assertEquals(4, phoneAt.framesDecoded());
            assertEquals(4, phoneAt.framesSent());
            assertEquals(1, phoneAt.responsesReceived());
            assertFalse(phoneAt.summary().contains(AIRTRAFFIC_ACCOUNT));
            assertFalse(phoneAt.summary().contains(AIRTRAFFIC_DOMAIN));
        }
    }

    @Test
    public void optedInAirTrafficAdmitsClassDAccountHandoffWithoutAffectingProductionDefault()
            throws Exception {
        SecureRandom random = new SecureRandom();
        IdsServiceConnectorName parsed = IdsServiceConnectorName.parseCanonical(AIRTRAFFIC_CONNECTOR);
        IdsIpsecServiceRoute classDRoute = IdsIpsecServiceRoute.dedicatedService(
                parsed,
                IdsIpsecServiceRoute.Connector.NORMAL,
                IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D);
        IdsIpsecServiceRoute wrongCloudRoute = IdsIpsecServiceRoute.dedicatedService(
                parsed,
                IdsIpsecServiceRoute.Connector.CLOUD,
                IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D);

        // PRODUCTION_DEFAULT must still reject Class-D AirTraffic (both incoming and canonical checks).
        assertThrows(IllegalArgumentException.class,
                () -> IdsServiceConnectorCoordinator.requireCanonicalRoute(
                        classDRoute, IdsEncryptedChannelPolicy.PRODUCTION_DEFAULT));

        // Opt-in airTraffic() accepts Class-D on NORMAL (61314) and rejects CLOUD (61315).
        assertEquals(classDRoute.networkRelayDataClass,
                IdsServiceConnectorCoordinator.requireCanonicalRoute(
                        classDRoute, IdsEncryptedChannelPolicy.airTraffic()).networkRelayDataClass);
        assertThrows(IllegalArgumentException.class,
                () -> IdsServiceConnectorCoordinator.requireCanonicalRoute(
                        wrongCloudRoute, IdsEncryptedChannelPolicy.airTraffic()));

        try (IdsModernSessionCoordinator phone = modernCoordinator(100, PHONE_D, WATCH_D, PHONE_C, WATCH_C,
                "00000000-0000-4000-8000-000000000011");
             IdsModernSessionCoordinator watch = modernCoordinator(300, WATCH_D, PHONE_D, WATCH_C, PHONE_C,
                     "00000000-0000-4000-8000-000000000012");
             AirTrafficSessionController phoneAt = new AirTrafficSessionController()) {

            phone.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.airTraffic());
            watch.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.airTraffic());

            IdsIpsecServiceRoute routed = IdsServiceConnectorCoordinator.routeForIncoming(
                    AIRTRAFFIC_CONNECTOR, phone.transport.normal, OrdinaryIkeAuth.DataClass.CLASS_D,
                    IdsEncryptedChannelPolicy.airTraffic());
            assertNotNull(routed);
            assertTrue(routed.dedicatedService);
            assertEquals(IdsIpsecServiceRoute.Connector.NORMAL, routed.connector);
            assertEquals(IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D, routed.networkRelayDataClass);

            establishControl(phone, watch);

            IdsControlChannelCodec.SetupEncryptedChannelMessage setup = makeAirTrafficSetup(random, 2301, 3001);
            try {
                byte[] frame = IdsControlChannelCodec.encodeFramed(setup);
                try (var sent = sendControlFrame(watch, frame);
                     var pumped = pumpByIpv6(phone, watch, sent)) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_REPLIED));
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_SETUP_ESTABLISHED));
                }
            } finally {
                setup.destroy();
            }

            // Watch opens AirTraffic account-handoff connector on Class-D (port 61314).
            long watchConn;
            try (var opened = watch.transport.openService(classDRoute)) {
                watchConn = opened.connectionId;
                try (var pumped = pumpTransportPacket(phone, watch, opened.packet())) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED));
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.HANDSHAKE_SENT));
                    assertEquals(0, pumped.count("phone", IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED));
                }
            }
            phoneAt.onChannelJoined(AIRTRAFFIC_CONNECTOR);
            assertFalse(phone.dataLanesReadyForApplication());
            assertFalse(phone.classDLaneStableForApplication());

            // Watch sends SyncKeybag / AirFair2 request over Class-D raw stream; phone decodes cleanly.
            byte[] syncKeybagFrame;
            try (var req = AirTrafficWireCodec.ATMessage.request(
                    5, 0, "SyncKeybag", "AirFair2",
                    AppleBinaryPropertyList.encode(Map.of("KeyTypeVersion", 1L)))) {
                syncKeybagFrame = AirTrafficWireCodec.encodeFramed(req);
            }
            List<byte[]> replies = new ArrayList<>();
            try (var sent = watch.transport.sendApplication(watchConn, syncKeybagFrame);
                 var pumped = pumpTransportBatch(phone, watch, sent)) {
                assertTrue(pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) >= 1);
                for (ModernObservedEvent ev : pumped.events) {
                    if ("phone".equals(ev.owner)
                            && ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) {
                        replies.addAll(phoneAt.onRawBytes(ev.service, ev.payload));
                    }
                }
            }
            assertEquals(1, replies.size());
            assertEquals(1, phoneAt.framesDecoded());

            // Verify phone's outbound reply stays on Class-D (no accidental Class-C downgrade).
            try (var out = phone.sendRawStreamBytes(AIRTRAFFIC_CONNECTOR, replies.get(0))) {
                assertFalse(out.packets().isEmpty());
                for (var pkt : out.packets()) {
                    assertEquals(OrdinaryIkeAuth.DataClass.CLASS_D, pkt.dataClass);
                }
                try (var pumped = pumpByIpv6(phone, watch, out)) {
                    assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.RAW_STREAM_SENT));
                }
            }
        }
    }

    private static boolean containsSubsequence(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    // --- Test harness helpers ---

    private static IdsControlChannelCodec.SetupEncryptedChannelMessage makeAirTrafficSetup(
            SecureRandom random, int localPort, int ssrc) {
        byte[] keyMaterial = new byte[60];
        random.nextBytes(keyMaterial);
        try {
            return new IdsControlChannelCodec.SetupEncryptedChannelMessage(
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    localPort,
                    IdsControlChannelCodec.DATA_PORT,
                    UUID.randomUUID().toString(),
                    null,
                    AIRTRAFFIC_ACCOUNT,
                    AIRTRAFFIC_SERVICE,
                    AIRTRAFFIC_DOMAIN,
                    ssrc,
                    1,
                    keyMaterial);
        } finally {
            Arrays.fill(keyMaterial, (byte) 0);
        }
    }
}
