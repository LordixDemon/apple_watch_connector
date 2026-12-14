package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.UUID;
import org.junit.Test;

public final class IdsServiceMapAndPortsTest {

    // --- IdsApplicationMessageAllocatorTest ---

    @Test public void durableHealthUuidUsesGlobalCounterAndNeverReusesAnIssuedUuid() {
            var allocator=new IdsApplicationMessageAllocator(new SecureRandom());UUID id=UUID.randomUUID();
            assertEquals(0,allocator.nextOneWay().sequence);
            var health=allocator.nextHealthRequest(id);assertEquals(1,health.sequence);
            assertEquals(id.toString().toUpperCase(java.util.Locale.ROOT),health.messageUuid);
            assertEquals(5,health.flagsWithoutTopic&5);assertNull(health.peerResponseIdentifier);
            assertThrows(IllegalArgumentException.class,()->allocator.nextHealthRequest(id));
            assertThrows(IllegalArgumentException.class,()->allocator.nextHealthRequest(null));
            assertThrows(IllegalArgumentException.class,()->allocator.nextHealthRequest(UUID.fromString("00000000-0000-1000-8000-000000000000")));
            assertEquals(2,allocator.nextOneWay().sequence);
            allocator.close();assertThrows(IllegalStateException.class,()->allocator.nextHealthRequest(UUID.randomUUID()));
        }

    @Test public void durableHealthUuidLedgerIsBoundedWithoutAdvancingCounterOnRefusal() {
            try(var allocator=new IdsApplicationMessageAllocator(new SecureRandom())) {
                for(int i=0;i<256;i++)assertEquals(i,allocator.nextHealthRequest(UUID.randomUUID()).sequence);
                assertThrows(IllegalArgumentException.class,()->allocator.nextHealthRequest(UUID.randomUUID()));
                assertEquals(256,allocator.nextOneWay().sequence);
            }
        }

    @Test
        public void startsAtZeroAndFormatsExactUppercaseUuidV4() {
            SecureRandom random =
                    DeterministicSecureRandom.scripted(
                            bytesFromZero());
            try (IdsApplicationMessageAllocator allocator =
                         new IdsApplicationMessageAllocator(
                                 random)) {
                IdsModernSessionCoordinator.MessageMetadata metadata =
                        allocator.nextOneWay();

                assertEquals(
                        0,
                        metadata.sequence);
                assertEquals(
                        "00010203-0405-4607-8809-0A0B0C0D0E0F",
                        metadata.messageUuid);
                assertEquals(
                        4,
                        UUID.fromString(
                                metadata.messageUuid).version());
                assertEquals(
                        2,
                        UUID.fromString(
                                metadata.messageUuid).variant());
                assertEquals(
                        0,
                        metadata.flagsWithoutTopic);
                assertNull(
                        metadata.peerResponseIdentifier);
                assertNull(
                        metadata.expirySeconds);
                assertNull(
                        metadata.fragmentedMessageId);

                IdsApplicationMessageAllocator.Snapshot snapshot =
                        allocator.snapshot();
                assertEquals(
                        1,
                        snapshot.nextSequence);
                assertFalse(
                        snapshot.exhausted);
            }
        }

    @Test
        public void oneCounterSpansAllMessageKindsAndRestartBeginsAtZero() {
            SecureRandom random =
                    DeterministicSecureRandom.scripted(
                            filled((byte) 0x11),
                            filled((byte) 0x22),
                            filled((byte) 0x33));
            String requestIdentifier =
                    "AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE";
            try (IdsApplicationMessageAllocator allocator =
                         new IdsApplicationMessageAllocator(
                                 random)) {
                IdsModernSessionCoordinator.MessageMetadata oneWay =
                        allocator.nextOneWay();
                IdsModernSessionCoordinator.MessageMetadata request =
                        allocator.nextRequestExpectingPeerResponse();
                IdsModernSessionCoordinator.MessageMetadata response =
                        allocator.nextResponseToIdentifier(
                                requestIdentifier);

                assertEquals(
                        0,
                        oneWay.sequence);
                assertEquals(
                        1,
                        request.sequence);
                assertEquals(
                        2,
                        response.sequence);
                assertEquals(
                        IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                        request.flagsWithoutTopic);
                assertEquals(
                        requestIdentifier,
                        response.peerResponseIdentifier);
            }

            try (IdsApplicationMessageAllocator restarted =
                         new IdsApplicationMessageAllocator(
                                 DeterministicSecureRandom.scripted(
                                         filled((byte) 0x44)))) {
                assertEquals(
                        0,
                        restarted.nextOneWay().sequence);
            }
        }

    @Test
        public void appAckRequestAndReceiptUseFreshControllerSequences() {
            String originalIdentifier =
                    "AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE";
            try (IdsApplicationMessageAllocator allocator =
                         new IdsApplicationMessageAllocator(
                                 DeterministicSecureRandom.scripted(
                                         filled((byte) 0x45),
                                         filled((byte) 0x46)))) {
                IdsModernSessionCoordinator.MessageMetadata request =
                        allocator.nextOneWayRequestingAppAck();
                IdsModernSessionCoordinator.MessageMetadata receipt =
                        allocator.nextAppAckForIdentifier(
                                originalIdentifier);

                assertEquals(
                        0,
                        request.sequence);
                assertEquals(
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        request.flagsWithoutTopic);
                assertNull(
                        request.peerResponseIdentifier);
                assertEquals(
                        1,
                        receipt.sequence);
                assertEquals(
                        0,
                        receipt.flagsWithoutTopic);
                assertEquals(
                        originalIdentifier,
                        receipt.peerResponseIdentifier);
            }
        }

    @Test
        public void propertyRequestUsesPeerResponseAndAppAckFlags() {
            try (IdsApplicationMessageAllocator allocator =
                         new IdsApplicationMessageAllocator(
                                 DeterministicSecureRandom.scripted(
                                         filled((byte) 0x47)))) {
                IdsModernSessionCoordinator.MessageMetadata request =
                        allocator.nextRequestExpectingPeerResponseAndAppAck();
                assertEquals(
                        IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE
                                | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        request.flagsWithoutTopic);
                assertNull(
                        request.peerResponseIdentifier);
            }
        }

    @Test
        public void invalidResponseIdentifierDoesNotConsumeSequence() {
            try (IdsApplicationMessageAllocator allocator =
                         new IdsApplicationMessageAllocator(
                                 DeterministicSecureRandom.scripted(
                                         filled((byte) 0x55)))) {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> allocator.nextResponseToIdentifier(
                                "not-a-uuid"));
                assertEquals(
                        0,
                        allocator.nextOneWay().sequence);
            }
        }

    @Test
        public void maximumUint32IsIssuedOnceThenFailsClosed() {
            try (IdsApplicationMessageAllocator allocator =
                         IdsApplicationMessageAllocator.testingAtSequence(
                                 DeterministicSecureRandom.scripted(
                                         filled((byte) 0x66)),
                                 0xffff_ffffL)) {
                assertEquals(
                        0xffff_ffffL,
                        allocator.nextOneWay().sequence);
                assertTrue(
                        allocator.snapshot().exhausted);
                assertThrows(
                        IllegalStateException.class,
                        allocator::nextOneWay);
            }
        }

    @Test
        public void closedAllocatorCannotIssueOrExposeState() {
            IdsApplicationMessageAllocator allocator =
                    new IdsApplicationMessageAllocator(
                            DeterministicSecureRandom.scripted(
                                    filled((byte) 0x77)));
            allocator.close();
            assertThrows(
                    IllegalStateException.class,
                    allocator::nextOneWay);
            assertThrows(
                    IllegalStateException.class,
                    allocator::snapshot);
        }

    private static byte[] bytesFromZero() {
            byte[] value =
                    new byte[16];
            for (int index = 0;
                 index < value.length;
                 index++) {
                value[index] =
                        (byte) index;
            }
            return value;
        }

    private static byte[] filled(
                byte value) {
            byte[] output =
                    new byte[16];
            Arrays.fill(
                    output,
                    value);
            return output;
        }

    // --- IdsPortMapTest ---

    @Test
        public void reservesZeroThrough1025AndStartsAt1026() {
            try (IdsPortMap ports =
                         new IdsPortMap()) {
                assertTrue(
                        ports.isAllocated(
                                0));
                assertTrue(
                        ports.isAllocated(
                                IdsPortMap
                                        .LEGACY_CONTROL_PORT));
                assertTrue(
                        ports.isAllocated(
                                IdsPortMap
                                        .LEGACY_DATA_PORT));
                assertFalse(
                        ports.isAllocated(
                                IdsPortMap
                                        .FIRST_DYNAMIC_PORT));

                assertEquals(
                        1026,
                        ports.allocate());
                assertEquals(
                        1027,
                        ports.allocate());
                assertEquals(
                        2,
                        ports.dynamicAllocatedCount());
            }
        }

    @Test
        public void releaseIsFailClosedAndReuseFollowsCircularCursor() {
            try (IdsPortMap ports =
                         new IdsPortMap()) {
                int first =
                        ports.allocate();
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ports.release(
                                IdsPortMap
                                        .LEGACY_CONTROL_PORT));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ports.release(
                                IdsPortMap
                                        .LEGACY_DATA_PORT));

                ports.release(
                        first);
                assertFalse(
                        ports.isAllocated(
                                first));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ports.release(
                                first));

                for (int count = 1;
                        count < IdsPortMap
                                .DYNAMIC_PORT_COUNT;
                        count++) {
                    ports.allocate();
                }
                assertEquals(
                        first,
                        ports.allocate());
                assertEquals(
                        IdsPortMap
                                .DYNAMIC_PORT_COUNT,
                        ports.dynamicAllocatedCount());
            }
        }

    @Test
        public void completeDynamicSpaceExhaustionDoesNotUseReservedPorts() {
            try (IdsPortMap ports =
                         new IdsPortMap()) {
                for (int count = 0;
                        count < IdsPortMap
                                .DYNAMIC_PORT_COUNT;
                        count++) {
                    int port =
                            ports.allocate();
                    assertTrue(
                            port
                                    >= IdsPortMap
                                    .FIRST_DYNAMIC_PORT);
                }
                assertThrows(
                        IllegalStateException.class,
                        ports::allocate);
                assertTrue(
                        ports.isAllocated(
                                IdsPortMap
                                        .LEGACY_CONTROL_PORT));
                assertTrue(
                        ports.isAllocated(
                                IdsPortMap
                                        .LEGACY_DATA_PORT));
            }
        }

    @Test
        public void randomSeededCursorBreaksTupleReuseAcrossRestarts() {
            // Live 0.2.163: with the cursor always at 1024 the first control SYN
            // reused source 1026, the Watch matched it to a stale ESTABLISHED
            // session and answered REJECTED_BY_POLICY. randomizeCursor must move
            // the first allocation reproducibly off the default.
            java.security.SecureRandom fixed =
                    new java.security.SecureRandom() {
                        @Override
                        public int nextInt(int bound) {
                            return bound / 2;
                        }
                    };
            int expectedCursor =
                    IdsPortMap.FIRST_DYNAMIC_PORT
                            + IdsPortMap.DYNAMIC_PORT_COUNT / 2;
            int first;
            try (IdsPortMap ports =
                         new IdsPortMap()
                                 .randomizeCursor(
                                         fixed)) {
                first = ports.allocate();
                assertEquals(
                        expectedCursor + 1,
                        first);
                assertTrue(
                        first != 1026);
            }
            try (IdsPortMap replayed =
                         new IdsPortMap()
                                 .randomizeCursor(
                                         fixed)) {
                assertEquals(
                        first,
                        replayed.allocate());
            }
            try (IdsPortMap allocated =
                         new IdsPortMap()) {
                allocated.allocate();
                assertThrows(
                        IllegalStateException.class,
                        () -> allocated.randomizeCursor(
                                fixed));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new IdsPortMap()
                                .randomizeCursor(
                                        null));
            }
        }

    @Test
        public void closedMapCannotLeakOrAllocateState() {        IdsPortMap ports =
                    new IdsPortMap();
            ports.allocate();
            ports.close();

            assertThrows(
                    IllegalStateException.class,
                    ports::allocate);
            assertThrows(
                    IllegalStateException.class,
                    ports::dynamicAllocatedCount);
            assertThrows(
                    IllegalStateException.class,
                    () -> ports.isAllocated(
                            IdsPortMap
                                    .FIRST_DYNAMIC_PORT));
        }

    // --- IdsServiceConnectorNameTest ---

    private static final String RUNTIME_NAME =
                "UTunDelivery-Default-Default-C";

    @Test
        public void localDeliveryMatchesRecoveredIdsComposite() {
            IdsServiceConnectorName value =
                    IdsServiceConnectorName.localDelivery(
                            RUNTIME_NAME);

            assertEquals(
                    "idstest/localdelivery/"
                            + "UTunDelivery-Default-Default-C",
                    value.encode());
            assertTrue(
                    value.isLocalDelivery());
            assertEquals(
                    value,
                    IdsServiceConnectorName.parseCanonical(
                            value.encode()));
        }

    @Test
        public void appleReceiverUsesFirstThreeComponents() {
            IdsServiceConnectorName value =
                    IdsServiceConnectorName
                            .parseAppleCompatiblePrefix(
                                    "idstest/localdelivery/"
                                            + RUNTIME_NAME
                                            + "/ignored");

            assertEquals(
                    RUNTIME_NAME,
                    value.name);
            assertEquals(
                    "idstest/localdelivery/"
                            + "UTunDelivery-Default-Default-C",
                    value.encode());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName
                            .parseCanonical(
                                    "idstest/localdelivery/"
                                            + RUNTIME_NAME
                                            + "/ignored"));
        }

    @Test
        public void registryTopicCannotBeMistakenForCompositeServiceName() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName
                            .parseCanonical(
                                    NanoRegistryPropertyCodec
                                            .CLASS_D_SERVICE));
            assertFalse(
                    IdsServiceConnectorName.of(
                                    "com.apple.private.alloy",
                                    "bluetoothregistry",
                                    "stream")
                            .isLocalDelivery());
        }

    @Test
        public void malformedOrAmbiguousOutboundNamesAreRejected() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName.of(
                            "idstest",
                            "local/delivery",
                            RUNTIME_NAME));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName
                            .parseAppleCompatiblePrefix(
                                    "idstest/localdelivery"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName
                            .parseCanonical(
                                    "idstest//"
                                            + RUNTIME_NAME));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsServiceConnectorName
                            .parseCanonical(
                                    "idstest/localdelivery/"
                                            + RUNTIME_NAME
                                            + "\0"));
        }

    // --- IdsServiceMapStateTest ---

    private static final String SERVICE =
                "com.apple.private.alloy.preferencessync.pairedsync";

    private static final String OTHER_SERVICE =
                "com.apple.private.alloy.preferencessync";

    private static final String MESSAGE_UUID =
                "00112233-4455-6677-8899-aabbccddeeff";

    @Test
        public void firstMessageIsInlineThenThirdAdvertisesRuntimeMap() {
            try (IdsServiceMapState sender =
                            new IdsServiceMapState(
                                    0x0100);
                    IdsServiceMapState receiver =
                            new IdsServiceMapState(
                                    0x0200)) {
                IdsServiceMapState.OutgoingRoute initial =
                        sender.routeOutgoing(
                                SERVICE);
                assertEquals(0x0100, initial.streamId);
                assertTrue(initial.includeTopic);
                assertEquals(SERVICE, initial.wireTopic());

                IdsSocketPairCodec.ProtobufMessage inline =
                        protobuf(
                                initial.streamId,
                                initial.wireTopic());
                IdsServiceMapState.IncomingRoute first =
                        receiver.acceptIncoming(
                                inline);
                IdsServiceMapState.IncomingRoute second =
                        receiver.acceptIncoming(
                                inline);
                IdsServiceMapState.IncomingRoute third =
                        receiver.acceptIncoming(
                                inline);
                try {
                    assertEquals(SERVICE, first.serviceName);
                    assertNull(first.advertisement);
                    assertNull(second.advertisement);
                    assertEquals(SERVICE, third.serviceName);
                    assertEquals(
                            IdsServiceMapState.ADVERTISEMENT_REASON,
                            third.advertisement.reason);
                    assertEquals(0x0200, third.advertisement.streamId);
                    assertEquals(SERVICE, third.advertisement.serviceName);

                    sender.acceptServiceMap(
                            third.advertisement);
                    IdsServiceMapState.OutgoingRoute optimized =
                            sender.routeOutgoing(
                                    SERVICE);
                    assertEquals(0x0200, optimized.streamId);
                    assertFalse(optimized.includeTopic);
                    assertNull(optimized.wireTopic());

                    IdsSocketPairCodec.ProtobufMessage mapped =
                            protobuf(
                                    optimized.streamId,
                                    null);
                    try {
                        IdsServiceMapState.IncomingRoute accepted =
                                receiver.acceptIncoming(
                                        mapped);
                        assertEquals(SERVICE, accepted.serviceName);
                        assertNull(accepted.advertisement);
                    } finally {
                        mapped.destroy();
                    }
                } finally {
                    if (third.advertisement != null) {
                        third.advertisement.destroy();
                    }
                    inline.destroy();
                }
            }
        }

    @Test
        public void inlineTopicDoesNotSuppressOutgoingTopicUntilServiceMapAdvertised() {
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            100)) {
                IdsSocketPairCodec.DataMessage incoming =
                        data(
                                77,
                                SERVICE);
                IdsSocketPairCodec.ServiceMapMessage peerMap =
                        serviceMap(
                                77,
                                SERVICE);
                try {
                    IdsServiceMapState.IncomingRoute route =
                            state.acceptIncoming(
                                    incoming);
                    assertEquals(SERVICE, route.serviceName);
                    // Inbound inline-topic streamId belongs to peer's outgoing namespace, NOT peer's
                    // incoming namespace: outbound frames MUST keep FLAG_HAS_TOPIC until 0x27 ServiceMap RX.
                    IdsServiceMapState.OutgoingRoute beforeAdv =
                            state.routeOutgoing(
                                    SERVICE);
                    assertEquals(100, beforeAdv.streamId);
                    assertTrue(beforeAdv.includeTopic);
                    assertEquals(SERVICE, beforeAdv.wireTopic());
                    assertEquals(1, state.localMappingCount());
                    assertEquals(0, state.peerMappingCount());

                    // Once peer explicitly advertises 0x27 ServiceMap, outbound may omit topic on peer's ID.
                    state.acceptServiceMap(peerMap);
                    IdsServiceMapState.OutgoingRoute afterAdv =
                            state.routeOutgoing(
                                    SERVICE);
                    assertEquals(77, afterAdv.streamId);
                    assertFalse(afterAdv.includeTopic);
                    assertNull(afterAdv.wireTopic());
                    assertEquals(1, state.peerMappingCount());
                } finally {
                    incoming.destroy();
                    peerMap.destroy();
                }
            }
        }

    @Test
        public void allocatorWrapsAndMayReuseOutgoingMapId() {
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            0xffff)) {
                IdsSocketPairCodec.ServiceMapMessage peer =
                        new IdsSocketPairCodec.ServiceMapMessage(
                                1,
                                0xffff,
                                SERVICE);
                try {
                    state.acceptServiceMap(
                            peer);
                    IdsServiceMapState.OutgoingRoute other =
                            state.routeOutgoing(
                                    OTHER_SERVICE);
                    assertEquals(0xffff, other.streamId);
                    assertTrue(other.includeTopic);
                } finally {
                    peer.destroy();
                }
            }
        }

    @Test
        public void unknownTopiclessStreamPoisonsConnectionState() {
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            1)) {
                IdsSocketPairCodec.DataMessage unknown =
                        data(
                                99,
                                null);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> state.acceptIncoming(
                                    unknown));
                    assertThrows(
                            IllegalStateException.class,
                            () -> state.routeOutgoing(
                                    SERVICE));
                } finally {
                    unknown.destroy();
                }
            }
        }

    @Test
        public void rejectsConflictsInsideOneMapButAllowsCrossMapReuse() {
            try (IdsServiceMapState changedId =
                    new IdsServiceMapState(
                            100)) {
                IdsSocketPairCodec.ServiceMapMessage first =
                        serviceMap(
                                10,
                                SERVICE);
                IdsSocketPairCodec.ServiceMapMessage changed =
                        serviceMap(
                                11,
                                SERVICE);
                try {
                    changedId.acceptServiceMap(
                            first);
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> changedId.acceptServiceMap(
                                    changed));
                } finally {
                    first.destroy();
                    changed.destroy();
                }
            }

            try (IdsServiceMapState reusedId =
                    new IdsServiceMapState(
                            100)) {
                IdsSocketPairCodec.ServiceMapMessage first =
                        serviceMap(
                                10,
                                SERVICE);
                IdsSocketPairCodec.ServiceMapMessage reused =
                        serviceMap(
                                10,
                                OTHER_SERVICE);
                try {
                    reusedId.acceptServiceMap(
                            first);
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> reusedId.acceptServiceMap(
                                    reused));
                } finally {
                    first.destroy();
                    reused.destroy();
                }
            }

            try (IdsServiceMapState crossMap =
                    new IdsServiceMapState(
                            20)) {
                assertEquals(
                        20,
                        crossMap.routeOutgoing(
                                SERVICE).streamId);
                IdsSocketPairCodec.ServiceMapMessage conflict =
                        serviceMap(
                                20,
                                OTHER_SERVICE);
                try {
                    crossMap.acceptServiceMap(
                            conflict);
                    assertEquals(
                            20,
                            crossMap.routeOutgoing(
                                    OTHER_SERVICE).streamId);
                    assertFalse(
                            crossMap.routeOutgoing(
                                    OTHER_SERVICE).includeTopic);
                } finally {
                    conflict.destroy();
                }
            }
        }

    @Test
        public void topiclessIncomingUsesOnlyIncomingMap() {
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            1)) {
                IdsSocketPairCodec.ServiceMapMessage outgoingOnly =
                        serviceMap(
                                44,
                                SERVICE);
                IdsSocketPairCodec.DataMessage topicless =
                        data(
                                44,
                                null);
                try {
                    state.acceptServiceMap(
                            outgoingOnly);
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> state.acceptIncoming(
                                    topicless));
                } finally {
                    outgoingOnly.destroy();
                    topicless.destroy();
                }
            }
        }

    @Test
        public void remoteInstanceChangeRequiresReconnect() {
            UUID first =
                    UUID.fromString(
                            "00000000-0000-0000-0000-000000000001");
            UUID changed =
                    UUID.fromString(
                            "00000000-0000-0000-0000-000000000002");
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            1)) {
                state.observeRemoteInstance(
                        first);
                state.observeRemoteInstance(
                        first);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> state.observeRemoteInstance(
                                changed));
                assertThrows(
                        IllegalStateException.class,
                        () -> state.routeOutgoing(
                                SERVICE));
            }
        }

    @Test
        public void onlyCurrentAdvertisementReasonIsAccepted() {
            try (IdsServiceMapState state =
                    new IdsServiceMapState(
                            1)) {
                IdsSocketPairCodec.ServiceMapMessage unsupported =
                        new IdsSocketPairCodec.ServiceMapMessage(
                                2,
                                3,
                                SERVICE);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> state.acceptServiceMap(
                                    unsupported));
                } finally {
                    unsupported.destroy();
                }
            }
        }

    @Test
        public void fallbackServiceAdoptsUnknownStreamWhenTopicOmitted() {
            try (IdsServiceMapState stateWithoutFallback = new IdsServiceMapState(1);
                    IdsServiceMapState stateWithFallback = new IdsServiceMapState(1)) {
                IdsSocketPairCodec.ProtobufMessage mapped = protobuf(1, null);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> stateWithoutFallback.acceptIncoming(mapped));

                    IdsServiceMapState.IncomingRoute accepted =
                            stateWithFallback.acceptIncoming(mapped, SERVICE);
                    assertEquals(SERVICE, accepted.serviceName);

                    IdsServiceMapState.IncomingRoute subsequent =
                            stateWithFallback.acceptIncoming(mapped);
                    assertEquals(SERVICE, subsequent.serviceName);
                } finally {
                    mapped.destroy();
                }
            }
        }

    private static IdsSocketPairCodec.ProtobufMessage protobuf(
                int streamId,
                String topic) {
            return new IdsSocketPairCodec.ProtobufMessage(
                    1,
                    streamId,
                    topic == null
                            ? 0
                            : IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    MESSAGE_UUID,
                    topic,
                    0,
                    false,
                    new byte[]{
                            1
                    },
                    null);
        }

    private static IdsSocketPairCodec.DataMessage data(
                int streamId,
                String topic) {
            return new IdsSocketPairCodec.DataMessage(
                    1,
                    streamId,
                    topic == null
                            ? 0
                            : IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    MESSAGE_UUID,
                    topic,
                    new byte[]{
                            1
                    },
                    null);
        }

    private static IdsSocketPairCodec.ServiceMapMessage serviceMap(
                int streamId,
                String service) {
            return new IdsSocketPairCodec.ServiceMapMessage(
                    1,
                    streamId,
                    service);
        }

    // --- IdsSsrcMapTest ---

    @Test
        public void randomCollisionRetriesAndReleaseRestoresAvailability() {
            SecureRandom random =
                    DeterministicSecureRandom.ints(
                            0x11223344,
                            0x11223344,
                            0x55667788,
                            0x11223344);
            try (IdsSsrcMap map =
                         new IdsSsrcMap()) {
                int first =
                        map.allocate(
                                random);
                int second =
                        map.allocate(
                                random);

                assertEquals(
                        0x11223344,
                        first);
                assertEquals(
                        0x55667788,
                        second);
                assertEquals(
                        2,
                        map.allocatedCount());
                assertTrue(
                        map.isAllocated(
                                first));

                map.release(
                        first);
                assertFalse(
                        map.isAllocated(
                                first));
                assertEquals(
                        first,
                        map.allocate(
                                random));
            }
        }

    @Test
        public void unknownReleaseAndClosedUseFailClosed() {
            IdsSsrcMap map =
                    new IdsSsrcMap();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> map.release(
                            1));
            map.close();
            assertThrows(
                    IllegalStateException.class,
                    map::allocatedCount);
            assertThrows(
                    IllegalStateException.class,
                    () -> map.allocate(
                            new SecureRandom()));
        }

    // --- IdsUtunConnectionNameTest ---

    @Test
        public void defaultPairedIpsecSetMatchesWatchOs262CreationOrder() {
            assertEquals(
                    "UTunDelivery-Default-Urgent-C",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C));
            assertEquals(
                    "UTunDelivery-Default-Urgent-D",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_D));
            assertEquals(
                    "UTunDelivery-Default-Urgent-D-Relay",
                    IdsUtunConnectionName.defaultPairedRelay());
            assertEquals(
                    "UTunDelivery-Default-Default-C",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C));
            assertEquals(
                    "UTunDelivery-Default-Default-D",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName.PROTECTION_CLASS_D));
            assertEquals(
                    "UTunDelivery-Default-Sync-C",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_SYNC,
                            IdsUtunConnectionName.PROTECTION_CLASS_C));
            assertEquals(
                    "UTunDelivery-Default-Sync-D",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_SYNC,
                            IdsUtunConnectionName.PROTECTION_CLASS_D));

            assertTrue(
                    IdsUtunConnectionName
                            .isDefaultPairedIpsecIdentifier(
                                    "UTunDelivery-Default-Default-C"));
            assertFalse(
                    IdsUtunConnectionName
                            .isDefaultPairedIpsecIdentifier(
                                    "UTunDelivery_Default_C"));
            String defaultC =
                    "idstest/localdelivery/UTunDelivery-Default-Default-C";
            assertTrue(
                    defaultC.toLowerCase().contains("default-d"));
            assertTrue(
                    IdsUtunConnectionName.isClassCIdentifier(defaultC));
            assertFalse(
                    IdsUtunConnectionName.isClassDIdentifier(defaultC));
            assertTrue(
                    IdsUtunConnectionName.isClassDIdentifier(
                            "idstest/localdelivery/UTunDelivery-Default-Urgent-D"));
            assertFalse(
                    IdsUtunConnectionName.isClassCIdentifier(
                            "idstest/localdelivery/UTunDelivery-Default-Urgent-D"));
        }

    @Test
        public void cloudMarkerPrecedesProtectionSuffix() {
            assertEquals(
                    "UTunDelivery-Default-UrgentCloud-C",
                    IdsUtunConnectionName.defaultPairedCloud(
                            IdsUtunConnectionName.PRIORITY_URGENT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C));
            assertEquals(
                    "UTunDelivery-Default-DefaultCloud-D",
                    IdsUtunConnectionName.defaultPairedCloud(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName.PROTECTION_CLASS_D));
            assertTrue(
                    IdsUtunConnectionName
                            .isDefaultPairedCloudIdentifier(
                                    "UTunDelivery-Default-UrgentCloud-C"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsUtunConnectionName
                            .defaultPairedCloud(
                                    IdsUtunConnectionName.PRIORITY_SYNC,
                                    IdsUtunConnectionName
                                            .PROTECTION_CLASS_C));
        }

    @Test
        public void protectionClassOneSharesTheAppleClassCSuffix() {
            assertEquals(
                    "UTunDelivery-Default-Default-C",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName
                                    .PROTECTION_CLASS_C_ALTERNATE));
            assertEquals(
                    "UTunDelivery-Default-Default",
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName
                                    .PROTECTION_CLASS_UNSUFFIXED));
        }

    @Test
        public void unsupportedInputsFailClosed() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsUtunConnectionName.defaultPaired(
                            999,
                            IdsUtunConnectionName.PROTECTION_CLASS_C));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            999));
        }

    // --- IdsUtunPacketCodecTest ---

    @Test
        public void tcpEncodeDecodeRoundTripMatchesZeroAddressIpv6Checksum() {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            byte[] syn = Ipv6TcpPacketCodec.encode(
                    zero,
                    zero,
                    IdsUtunPacketCodec.CONTROL_PORT,
                    IdsUtunPacketCodec.CONTROL_PORT,
                    0x11223344L,
                    0L,
                    Ipv6TcpPacketCodec.FLAG_SYN,
                    0xFFFF,
                    0,
                    Ipv6TcpPacketCodec.encodeMssOption(1200),
                    new byte[0]);

            byte[] wire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(syn);
            assertEquals(IdsUtunPacketCodec.HEADER_TCP_UNCOMPRESSED, wire[0]);
            assertEquals(1 + (syn.length - 40), wire.length);

            // Wire TCP checksum must match Ipv6TcpPacketCodec's zero-address IPv6 checksum bit-for-bit.
            int ipv6Csum = ((syn[40 + 16] & 0xFF) << 8) | (syn[40 + 17] & 0xFF);
            int wireCsum = ((wire[1 + 16] & 0xFF) << 8) | (wire[1 + 17] & 0xFF);
            assertEquals(ipv6Csum, wireCsum);

            try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
                assertEquals(IdsUtunPacketCodec.Kind.TCP, decoded.kind);
                assertEquals(IdsUtunPacketCodec.CONTROL_PORT, decoded.sourcePort);
                assertEquals(IdsUtunPacketCodec.CONTROL_PORT, decoded.destinationPort);
                assertEquals(Ipv6TcpPacketCodec.FLAG_SYN, decoded.tcpFlags);
                assertTrue("Zero-address tcp6checksum must validate", decoded.checksumValid);
                assertArrayEquals(syn, decoded.syntheticIpv6Packet());
            }
        }

    @Test
        public void tcpDecodeFlagsBadChecksumWithoutCrashing() {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            byte[] syn = Ipv6TcpPacketCodec.encode(
                    zero, zero, 1024, 1024, 1L, 0L, Ipv6TcpPacketCodec.FLAG_SYN, 65535, 0, new byte[0], new byte[0]);
            byte[] wire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(syn);
            wire[1 + 16] ^= (byte) 0xFF;

            try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
                assertEquals(IdsUtunPacketCodec.Kind.TCP, decoded.kind);
                assertFalse("Corrupted checksum must be flagged", decoded.checksumValid);
            }
        }

    @Test
        public void udpEncodeDecodeRoundTripVerifiesZeroAddressChecksum() {
            byte[] payload = "utun-udp-check".getBytes(StandardCharsets.US_ASCII);
            byte[] wire = IdsUtunPacketCodec.encodeUdp(1025, 1026, payload);
            assertEquals(IdsUtunPacketCodec.HEADER_UDP_UNCOMPRESSED, wire[0]);

            try (IdsUtunPacketCodec.DecodedPacket decoded = IdsUtunPacketCodec.decode(wire)) {
                assertEquals(IdsUtunPacketCodec.Kind.UDP, decoded.kind);
                assertEquals(1025, decoded.sourcePort);
                assertEquals(1026, decoded.destinationPort);
                assertTrue(decoded.checksumValid);
                assertArrayEquals(payload, decoded.rawBody());
            }
        }

    @Test
        public void classifiesLmCommandCompressedEncryptedAndBareLegacyHelloSeparately() {
            try (IdsUtunPacketCodec.DecodedPacket lm = IdsUtunPacketCodec.decode(new byte[]{0x41, 0x01, 0x02, 0x03})) {
                assertEquals(IdsUtunPacketCodec.Kind.LM_COMMAND, lm.kind);
                assertEquals(0x41, lm.headerByte);
                assertEquals(3, lm.bodyLength());
            }
            try (IdsUtunPacketCodec.DecodedPacket comp = IdsUtunPacketCodec.decode(new byte[]{(byte) 0xA1, 0x10, 0x20})) {
                assertEquals(IdsUtunPacketCodec.Kind.COMPRESSED, comp.kind);
            }
            try (IdsUtunPacketCodec.DecodedPacket enc = IdsUtunPacketCodec.decode(new byte[]{(byte) 0xE0, 0x00, 0x01, 0x02})) {
                assertEquals(IdsUtunPacketCodec.Kind.ENCRYPTED_LINK, enc.kind);
            }
            // Bare legacy Hello starts with 0x01 (same top 3 bits as 0x00 UDP), must NOT misclassify as UDP!
            byte[] bareHello = new byte[]{0x01, 0x00, 0x01, '1', 0x00, 0x08, 'W', 'a', 't', 'c', 'h', ' ', 'O', 'S'};
            try (IdsUtunPacketCodec.DecodedPacket bare = IdsUtunPacketCodec.decode(bareHello)) {
                assertEquals(IdsUtunPacketCodec.Kind.UNKNOWN, bare.kind);
                assertNotNull(bare.rawBody());
            }
        }
}
