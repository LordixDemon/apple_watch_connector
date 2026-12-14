package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

/**
 * Offline transport-composition tests for the Class-D IDS control-channel entry and the
 * production Watch7,5 Class-C modern data path over NWSC + IPv6 TCP Fast Open.
 */
public final class IdsTransportIntegrationTest {

    // --- IdsControlChannelTransportIntegrationTest ---

    private static final byte[] CONTROL_PHONE_ADDRESS =
            BridgeTestBytes.hex("fd 74 65 72 6d 6e 75 73 00 0c 10 11 12 13 14 15");
    private static final byte[] CONTROL_WATCH_ADDRESS =
            BridgeTestBytes.hex("fd 74 65 72 6d 6e 75 73 00 0c 20 21 22 23 24 25");

    @Test
    public void fastOpenCarriesNwscThenAcceptedStreamCarriesIdsHello() {
        try (IdsTransportTestRig.TcpPair controlConnection = IdsTransportTestRig.openAcceptedConnection(
                CONTROL_PHONE_ADDRESS,
                CONTROL_WATCH_ADDRESS,
                49160,
                IdsControlChannelCodec.CONTROL_PORT,
                "ids-control-channel")) {
            UUID instance = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
            UUID device = UUID.fromString("10213243-5465-7687-98a9-bacbdcedfe0f");
            IdsControlChannelCodec.HelloMessage localHello =
                    IosCompanionProfile26_6.hello(instance, device, true, false, true);
            byte[] helloFrame = IdsControlChannelCodec.encodeFramed(localHello);
            localHello.destroy();
            try {
                IdsTransportTestRig.exchange(
                        controlConnection.phone,
                        controlConnection.watch,
                        helloFrame,
                        bytes -> {
                            try (IdsControlChannelCodec.StreamDecoder decoder =
                                         new IdsControlChannelCodec.StreamDecoder()) {
                                List<IdsControlChannelCodec.Message> messages = decoder.push(bytes);
                                try {
                                    assertEquals(1, messages.size());
                                    IdsControlChannelCodec.HelloMessage hello =
                                            (IdsControlChannelCodec.HelloMessage) messages.get(0);
                                    assertEquals("iPhone18,1", hello.model);
                                    assertEquals(26, hello.pairingProtocolVersion);
                                    assertEquals(device, hello.deviceUniqueId);
                                    assertEquals(instance, hello.instanceId);
                                    assertEquals(0, decoder.bufferedLength());
                                } finally {
                                    IdsTransportTestRig.destroyMessages(messages);
                                }
                            }
                        });
            } finally {
                BridgeTestBytes.wipe(helloFrame);
            }
        }
    }

    // --- IdsModernDataChannelTransportIntegrationTest ---

    private static final byte[] DATA_PHONE_ADDRESS =
            BridgeTestBytes.hex("fd 74 65 72 6d 6e 75 73 00 0c 31 32 33 34 35 36");
    private static final byte[] DATA_WATCH_ADDRESS =
            BridgeTestBytes.hex("fd 74 65 72 6d 6e 75 73 00 0c 41 42 43 44 45 46");

    @Test
    public void typeSixThenNwscCarriesDirectClassCPropertySnapshot() {
        IdsPortMap phonePorts = new IdsPortMap();
        IdsSsrcMap phoneSsrcs = new IdsSsrcMap();
        IdsSsrcMap watchSsrcs = new IdsSsrcMap();
        IdsEncryptedDataChannelSession phone = IdsEncryptedDataChannelSession.openOutgoing(
                phonePorts,
                phoneSsrcs,
                new SecureRandom(),
                NanoRegistryInitialIdsRoute.classCProperties().serviceConnectorName);
        IdsControlChannelCodec.SetupEncryptedChannelMessage request = phone.startSetup();
        byte[] requestFrame = null;
        IdsControlChannelCodec.Message decodedRequestBase = null;
        try {
            requestFrame = IdsControlChannelCodec.encodeFramed(request);
            decodedRequestBase = IdsControlChannelCodec.decodeFramed(requestFrame);
            assertTrue(decodedRequestBase instanceof IdsControlChannelCodec.SetupEncryptedChannelMessage);
            IdsControlChannelCodec.SetupEncryptedChannelMessage decodedRequest =
                    (IdsControlChannelCodec.SetupEncryptedChannelMessage) decodedRequestBase;
            assertEquals(IdsControlChannelCodec.TYPE_SETUP_ENCRYPTED_CHANNEL, decodedRequest.type);
            assertEquals(
                    phone.connectorService(),
                    IdsServiceConnectorName.of(
                            decodedRequest.account,
                            decodedRequest.service,
                            decodedRequest.name).encode());

            IdsIpsecServiceRoute route = IdsIpsecServiceRoute.localDelivery(
                    NanoRegistryInitialIdsRoute.classCProperties().serviceConnectorName);
            assertEquals(IdsIpsecServiceRoute.Connector.NORMAL, route.connector);
            assertEquals(IdsControlChannelCodec.DATA_PORT, route.listenerPort);
            assertEquals(IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C, route.networkRelayDataClass);
            assertFalse(route.allowsQuickRelay);

            try (IdsEncryptedDataChannelSession.ResponderStart watch =
                         IdsEncryptedDataChannelSession.respondToInitialRequest(
                                 watchSsrcs, new SecureRandom(), decodedRequest);
                 IdsDataChannelJoinState<Ipv6TcpStream> watchJoin =
                         new IdsDataChannelJoinState<>(Ipv6TcpStream::close)) {
                IdsDataChannelJoinState.Result<Ipv6TcpStream> setupResult =
                        watchJoin.receiveSetup(decodedRequest);
                assertEquals(IdsDataChannelJoinState.Action.START_OUTGOING_CONNECTOR, setupResult.action);
                assertEquals(phone.connectorService(), setupResult.connectorService);

                byte[] replyFrame = null;
                IdsControlChannelCodec.Message decodedReplyBase = null;
                try {
                    replyFrame = IdsControlChannelCodec.encodeFramed(watch.reply);
                    decodedReplyBase = IdsControlChannelCodec.decodeFramed(replyFrame);
                    assertTrue(decodedReplyBase instanceof IdsControlChannelCodec.SetupEncryptedChannelMessage);
                    assertEquals(
                            IdsEncryptedDataChannelSession.EstablishAction.LOCAL_INITIATED_REPLY,
                            phone.acceptPeerSetup(
                                    (IdsControlChannelCodec.SetupEncryptedChannelMessage) decodedReplyBase));
                    assertTrue(phone.established());
                    assertTrue(watch.session.established());
                } finally {
                    if (decodedReplyBase != null) {
                        decodedReplyBase.destroy();
                    }
                    BridgeTestBytes.wipe(replyFrame);
                }

                try (IdsTransportTestRig.TcpPair dataConnection = IdsTransportTestRig.openAcceptedConnection(
                        DATA_PHONE_ADDRESS,
                        DATA_WATCH_ADDRESS,
                        49170,
                        IdsControlChannelCodec.DATA_PORT,
                        phone.connectorService())) {
                    assertFalse(phone.localPort() == 49170);
                    IdsDataChannelJoinState.Result<Ipv6TcpStream> joined =
                            watchJoin.receiveServiceConnection(
                                    phone.connectorService(), dataConnection.watch);
                    assertEquals(IdsDataChannelJoinState.Action.JOINED, joined.action);
                    assertSame(dataConnection.watch, joined.connection);
                    assertEquals(0, watchJoin.pendingSetupCount());

                    sendAndVerifyDirectPropertySnapshot(dataConnection);
                }
            }
        } finally {
            if (decodedRequestBase != null) {
                decodedRequestBase.destroy();
            }
            request.destroy();
            BridgeTestBytes.wipe(requestFrame);
            phone.close();
            assertEquals(0, phonePorts.dynamicAllocatedCount());
            assertEquals(0, phoneSsrcs.allocatedCount());
            assertEquals(0, watchSsrcs.allocatedCount());
            phonePorts.close();
            phoneSsrcs.close();
            watchSsrcs.close();
        }
    }

    private static void sendAndVerifyDirectPropertySnapshot(IdsTransportTestRig.TcpPair connection) {
        NanoRegistryPropertyCodec.PropertiesChanged snapshot =
                new NanoRegistryPropertyCodec.PropertiesChanged(
                        true,
                        List.of(new NanoRegistryPropertyCodec.Property(
                                "productType",
                                NanoRegistryPropertyCodec.PropertyValue.string("iPhone18,1"))),
                        42.0);
        IdsSocketPairCodec.ProtobufMessage envelope = NanoRegistryPropertyCodec.envelope(
                1,
                0x2345,
                IdsSocketPairCodec.FLAG_HAS_TOPIC,
                null,
                "00112233-4455-6677-8899-AABBCCDDEEFF",
                NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                snapshot,
                null);
        byte[] socketPairFrame = null;
        try {
            socketPairFrame = IdsSocketPairCodec.encodeProtobuf(envelope);
            assertEquals(IdsSocketPairCodec.COMMAND_PROTOBUF, socketPairFrame[0] & 0xff);
            assertFalse((socketPairFrame[0] & 0xff) == 0xe0);

            IdsTransportTestRig.exchange(
                    connection.phone,
                    connection.watch,
                    socketPairFrame,
                    bytes -> {
                        IdsSocketPairCodec.Message decodedBase = IdsSocketPairCodec.decode(bytes);
                        assertTrue(decodedBase instanceof IdsSocketPairCodec.ProtobufMessage);
                        IdsSocketPairCodec.ProtobufMessage decodedEnvelope =
                                (IdsSocketPairCodec.ProtobufMessage) decodedBase;
                        NanoRegistryPropertyCodec.ApplicationMessage decodedApplication = null;
                        try {
                            assertEquals(NanoRegistryPropertyCodec.CLASS_C_SERVICE, decodedEnvelope.topic);
                            assertEquals(
                                    NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED,
                                    decodedEnvelope.protobufType);
                            decodedApplication = NanoRegistryPropertyCodec.decode(decodedEnvelope);
                            assertTrue(decodedApplication instanceof NanoRegistryPropertyCodec.PropertiesChanged);
                            NanoRegistryPropertyCodec.PropertiesChanged changed =
                                    (NanoRegistryPropertyCodec.PropertiesChanged) decodedApplication;
                            assertTrue(changed.thisIsAllOfThem);
                            assertEquals("productType", changed.properties.get(0).name);
                            assertEquals("iPhone18,1", changed.properties.get(0).value.stringValue);
                        } finally {
                            if (decodedApplication != null) {
                                decodedApplication.destroy();
                            }
                            decodedBase.destroy();
                        }
                    });
        } finally {
            snapshot.destroy();
            envelope.destroy();
            BridgeTestBytes.wipe(socketPairFrame);
        }
    }
}
