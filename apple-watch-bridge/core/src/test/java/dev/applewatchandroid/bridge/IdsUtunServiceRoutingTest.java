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

/** UTun Stage-3 activation, PairedSync, OTA, HealthSync, NSURLSessionProxy, and service-map routing tests. */
public final class IdsUtunServiceRoutingTest {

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
                    byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationCodecsTest.FOUNDATION_REQUEST_ARCHIVE);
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
                byte[] archivedReq = Base64.getMimeDecoder().decode(ActivationCodecsTest.FOUNDATION_REQUEST_ARCHIVE);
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
}
