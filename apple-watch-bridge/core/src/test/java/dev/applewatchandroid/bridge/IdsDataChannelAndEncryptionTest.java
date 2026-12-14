package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class IdsDataChannelAndEncryptionTest {

    // --- IdsDataChannelJoinStateTest ---

    private static final String DEFAULT_NAME =
                "UTunDelivery-Default-Default-C";

    private static final String DEFAULT_SERVICE =
                "idstest/localdelivery/"
                        + DEFAULT_NAME;

    @Test
        public void setupFirstStartsConnectorThenJoinsItsCompletion() {
            List<Object> released =
                    new ArrayList<>();
            Object connection =
                    new Object();
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 released::add)) {
                IdsDataChannelJoinState.Result<Object> first =
                        state.receiveSetup(
                                setup(
                                        DEFAULT_NAME));

                assertEquals(
                        IdsDataChannelJoinState.Action
                                .START_OUTGOING_CONNECTOR,
                        first.action);
                assertEquals(
                        DEFAULT_SERVICE,
                        first.connectorService);
                assertNull(
                        first.connection);
                assertEquals(
                        1,
                        state.pendingSetupCount());

                IdsDataChannelJoinState.Result<Object> joined =
                        state.receiveServiceConnection(
                                DEFAULT_SERVICE,
                                connection);

                assertEquals(
                        IdsDataChannelJoinState.Action.JOINED,
                        joined.action);
                assertSame(
                        connection,
                        joined.connection);
                assertEquals(
                        0,
                        state.pendingSetupCount());
                assertEquals(
                        0,
                        state.cachedConnectionCount());
            }
            assertEquals(
                    List.of(),
                    released);
        }

    @Test
        public void connectionFirstIsCachedThenConsumedBySetup() {
            List<Object> released =
                    new ArrayList<>();
            Object connection =
                    new Object();
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 released::add)) {
                IdsDataChannelJoinState.Result<Object> first =
                        state.receiveServiceConnection(
                                DEFAULT_SERVICE,
                                connection);

                assertEquals(
                        IdsDataChannelJoinState.Action
                                .CACHED_FOR_LATER_SETUP,
                        first.action);
                assertNull(
                        first.connection);
                assertEquals(
                        1,
                        state.cachedConnectionCount());

                IdsDataChannelJoinState.Result<Object> joined =
                        state.receiveSetup(
                                setup(
                                        DEFAULT_NAME));

                assertEquals(
                        IdsDataChannelJoinState.Action.JOINED,
                        joined.action);
                assertSame(
                        connection,
                        joined.connection);
                assertEquals(
                        0,
                        state.cachedConnectionCount());
            }
            assertEquals(
                    List.of(),
                    released);
        }

    @Test
        public void fullCompositeKeyKeepsRuntimeConnectionsSeparate() {
            String urgentName =
                    "UTunDelivery-Default-Urgent-C";
            String urgentService =
                    "idstest/localdelivery/"
                            + urgentName;
            Object defaultConnection =
                    new Object();
            Object urgentConnection =
                    new Object();
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 ignored -> {
                                 })) {
                state.receiveServiceConnection(
                        DEFAULT_SERVICE,
                        defaultConnection);

                IdsDataChannelJoinState.Result<Object> urgentSetup =
                        state.receiveSetup(
                                setup(
                                        urgentName));
                assertEquals(
                        IdsDataChannelJoinState.Action
                                .START_OUTGOING_CONNECTOR,
                        urgentSetup.action);
                assertEquals(
                        1,
                        state.cachedConnectionCount());
                assertEquals(
                        1,
                        state.pendingSetupCount());

                IdsDataChannelJoinState.Result<Object> urgentJoin =
                        state.receiveServiceConnection(
                                urgentService,
                                urgentConnection);
                IdsDataChannelJoinState.Result<Object> defaultJoin =
                        state.receiveSetup(
                                setup(
                                        DEFAULT_NAME));

                assertSame(
                        urgentConnection,
                        urgentJoin.connection);
                assertSame(
                        defaultConnection,
                        defaultJoin.connection);
            }
        }

    @Test
        public void aNewEarlyConnectionReplacesAndReleasesTheOldCacheEntry() {
            List<Object> released =
                    new ArrayList<>();
            Object oldConnection =
                    new Object();
            Object newConnection =
                    new Object();
            IdsDataChannelJoinState<Object> state =
                    new IdsDataChannelJoinState<>(
                            released::add);

            state.receiveServiceConnection(
                    DEFAULT_SERVICE,
                    oldConnection);
            state.receiveServiceConnection(
                    DEFAULT_SERVICE,
                    newConnection);

            assertEquals(
                    List.of(
                            oldConnection),
                    released);
            state.close();
            assertEquals(
                    List.of(
                            oldConnection,
                            newConnection),
                    released);
            assertThrows(
                    IllegalStateException.class,
                    state::cachedConnectionCount);
        }

    @Test
        public void duplicateSetupDoesNotStartASecondConnector() {
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 ignored -> {
                                 })) {
                assertEquals(
                        IdsDataChannelJoinState.Action
                                .START_OUTGOING_CONNECTOR,
                        state.receiveSetup(
                                        setup(
                                                DEFAULT_NAME))
                                .action);
                assertEquals(
                        IdsDataChannelJoinState.Action
                                .WAITING_FOR_SERVICE_CONNECTION,
                        state.receiveSetup(
                                        setup(
                                                DEFAULT_NAME))
                                .action);
                assertEquals(
                        1,
                        state.pendingSetupCount());
            }
        }

    @Test
        public void encryptedSetupUsesTheSameRecoveredCompositeKey() {
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 ignored -> {
                                 })) {
                IdsDataChannelJoinState.Result<Object> result =
                        state.receiveSetup(
                                encryptedSetup(
                                        DEFAULT_NAME));

                assertEquals(
                        IdsDataChannelJoinState.Action
                                .START_OUTGOING_CONNECTOR,
                        result.action);
                assertEquals(
                        DEFAULT_SERVICE,
                        result.connectorService);
            }
        }

    @Test
        public void malformedOrTopicOnlyServiceCannotEnterTheCache() {
            try (IdsDataChannelJoinState<Object> state =
                         new IdsDataChannelJoinState<>(
                                 ignored -> {
                                 })) {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> state.receiveServiceConnection(
                                NanoRegistryPropertyCodec
                                        .CLASS_D_SERVICE,
                                new Object()));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> state.receiveServiceConnection(
                                "idstest/localdelivery/"
                                        + DEFAULT_NAME
                                        + "/ambiguous",
                                new Object()));
                assertEquals(
                        0,
                        state.cachedConnectionCount());
            }
        }

    private static IdsControlChannelCodec.SetupChannelMessage
                setup(
                        String name) {
            return new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    49152,
                    IdsControlChannelCodec.DATA_PORT,
                    "00112233-4455-6677-8899-aabbccddeeff",
                    null,
                    IdsServiceConnectorName.LOCAL_ACCOUNT,
                    IdsServiceConnectorName.LOCAL_DELIVERY_SERVICE,
                    name,
                    null);
        }

    private static IdsControlChannelCodec
                .SetupEncryptedChannelMessage encryptedSetup(
                        String name) {
            return new IdsControlChannelCodec
                    .SetupEncryptedChannelMessage(
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            49152,
                            IdsControlChannelCodec.DATA_PORT,
                            "00112233-4455-6677-8899-aabbccddeeff",
                            null,
                            IdsServiceConnectorName.LOCAL_ACCOUNT,
                            IdsServiceConnectorName
                                    .LOCAL_DELIVERY_SERVICE,
                            name,
                            1,
                            2,
                            new byte[60]);
        }

    // --- IdsEncryptedDataChannelSessionTest ---

    @Test
        public void outgoingSetupUsesProductionTypeSixAndDynamicPort() {
            IdsPortMap ports =
                    new IdsPortMap();
            IdsSsrcMap ssrcs =
                    new IdsSsrcMap();
            IdsEncryptedDataChannelSession session =
                    IdsEncryptedDataChannelSession
                            .openOutgoing(
                                    ports,
                                    ssrcs,
                                    new SecureRandom(),
                                    classDRoute());
            IdsControlChannelCodec.SetupEncryptedChannelMessage setup =
                    session.startSetup();
            try {
                assertEquals(
                        IdsControlChannelCodec
                                .TYPE_SETUP_ENCRYPTED_CHANNEL,
                        setup.type);
                assertEquals(
                        IdsControlChannelCodec.PROTOCOL_TCP,
                        setup.protocol);
                assertEquals(
                        IdsPortMap.FIRST_DYNAMIC_PORT,
                        setup.localPort);
                assertEquals(
                        IdsControlChannelCodec.DATA_PORT,
                        setup.remotePort);
                assertNull(
                        setup.forLocalGuid);
                assertEquals(
                        IdsStreamEncryption.CONTRIBUTION_LENGTH,
                        setup.keyMaterial.length);
                assertEquals(
                        classDRoute().encode(),
                        session.connectorService());
                assertFalse(
                        session.established());
                assertThrows(
                        IllegalStateException.class,
                        session::startSetup);
                assertEquals(
                        1,
                        ports.dynamicAllocatedCount());
                assertEquals(
                        1,
                        ssrcs.allocatedCount());
            } finally {
                setup.destroy();
                session.close();
                assertEquals(
                        0,
                        ports.dynamicAllocatedCount());
                assertEquals(
                        0,
                        ssrcs.allocatedCount());
                ports.close();
                ssrcs.close();
            }
        }

    @Test
        public void incomingResponderCompletesReciprocalEncryptedStream() {
            IdsPortMap phonePorts =
                    new IdsPortMap();
            IdsSsrcMap phoneSsrcs =
                    new IdsSsrcMap();
            IdsSsrcMap watchSsrcs =
                    new IdsSsrcMap();
            IdsEncryptedDataChannelSession phone =
                    IdsEncryptedDataChannelSession
                            .openOutgoing(
                                    phonePorts,
                                    phoneSsrcs,
                                    new SecureRandom(),
                                    classCRoute());
            IdsControlChannelCodec.SetupEncryptedChannelMessage request =
                    phone.startSetup();
            try (IdsEncryptedDataChannelSession.ResponderStart watch =
                         IdsEncryptedDataChannelSession
                                 .respondToInitialRequest(
                                         watchSsrcs,
                                         new SecureRandom(),
                                         request)) {
                assertEquals(
                        request.remoteConnectionGuid,
                        watch.reply.forLocalGuid);
                assertEquals(
                        request.remotePort,
                        watch.reply.localPort);
                assertEquals(
                        request.localPort,
                        watch.reply.remotePort);
                assertTrue(
                        watch.session.established());
                assertEquals(
                        IdsEncryptedDataChannelSession
                                .EstablishAction
                                .INCOMING_REQUEST_REPLIED,
                        watch.session.establishAction());

                assertEquals(
                        IdsEncryptedDataChannelSession
                                .EstablishAction
                                .LOCAL_INITIATED_REPLY,
                        phone.acceptPeerSetup(
                                watch.reply));
                assertTrue(
                        phone.established());
                assertEquals(
                        request.localPort,
                        phone.localPort());
                assertEquals(
                        IdsControlChannelCodec.DATA_PORT,
                        watch.session.localPort());

                assertBidirectionalCrypto(
                        phone,
                        watch.session);
            } finally {
                request.destroy();
                phone.close();
                assertEquals(
                        0,
                        phonePorts.dynamicAllocatedCount());
                assertEquals(
                        0,
                        phoneSsrcs.allocatedCount());
                assertEquals(
                        0,
                        watchSsrcs.allocatedCount());
                phonePorts.close();
                phoneSsrcs.close();
                watchSsrcs.close();
            }
        }

    @Test
        public void plainSetupChannelResponderIsEstablishedWithoutSrtpKeys() {
            IdsControlChannelCodec.SetupChannelMessage request =
                    new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            20001,
                            IdsControlChannelCodec.DATA_PORT,
                            "11111111-1111-4111-8111-111111111111",
                            null,
                            IdsServiceConnectorName.LOCAL_ACCOUNT,
                            IdsServiceConnectorName.LOCAL_DELIVERY_SERVICE,
                            classDRoute().name,
                            null);
            IdsEncryptedDataChannelSession session =
                    IdsEncryptedDataChannelSession.openPlainEstablished(
                            new SecureRandom(),
                            request);
            try {
                assertTrue(
                        session.established());
                assertEquals(
                        IdsEncryptedDataChannelSession
                                .EstablishAction
                                .INCOMING_REQUEST_REPLIED,
                        session.establishAction());
                assertEquals(
                        20001,
                        session.localPort());
                assertFalse(
                        session.localGuid().isEmpty());
            } finally {
                request.destroy();
                session.close();
            }
        }

    @Test
        public void simultaneousOpenKeepsOnlyTheSmallerGuidAddressPair() {
            IdsPortMap leftPorts =
                    new IdsPortMap();
            IdsPortMap rightPorts =
                    new IdsPortMap();
            IdsSsrcMap leftSsrcs =
                    new IdsSsrcMap();
            IdsSsrcMap rightSsrcs =
                    new IdsSsrcMap();
            IdsEncryptedDataChannelSession left =
                    IdsEncryptedDataChannelSession
                            .openOutgoing(
                                    leftPorts,
                                    leftSsrcs,
                                    new SecureRandom(),
                                    classDRoute());
            IdsEncryptedDataChannelSession right =
                    IdsEncryptedDataChannelSession
                            .openOutgoing(
                                    rightPorts,
                                    rightSsrcs,
                                    new SecureRandom(),
                                    classDRoute());
            IdsControlChannelCodec.SetupEncryptedChannelMessage fromLeft =
                    left.startSetup();
            IdsControlChannelCodec.SetupEncryptedChannelMessage fromRight =
                    right.startSetup();
            try {
                IdsEncryptedDataChannelSession.EstablishAction leftAction =
                        left.acceptPeerSetup(
                                fromRight);
                IdsEncryptedDataChannelSession.EstablishAction rightAction =
                        right.acceptPeerSetup(
                                fromLeft);

                boolean leftGuidIsLower =
                        fromLeft.remoteConnectionGuid.compareTo(
                                fromRight.remoteConnectionGuid)
                                < 0;
                assertEquals(
                        leftGuidIsLower
                                ? IdsEncryptedDataChannelSession
                                .EstablishAction
                                .SIMULTANEOUS_LOCAL_WINS
                                : IdsEncryptedDataChannelSession
                                .EstablishAction
                                .SIMULTANEOUS_REMOTE_WINS,
                        leftAction);
                assertEquals(
                        leftGuidIsLower
                                ? IdsEncryptedDataChannelSession
                                .EstablishAction
                                .SIMULTANEOUS_REMOTE_WINS
                                : IdsEncryptedDataChannelSession
                                .EstablishAction
                                .SIMULTANEOUS_LOCAL_WINS,
                        rightAction);

                IdsEncryptedDataChannelSession winner =
                        leftGuidIsLower
                                ? left
                                : right;
                IdsEncryptedDataChannelSession follower =
                        leftGuidIsLower
                                ? right
                                : left;
                IdsPortMap winnerPorts =
                        leftGuidIsLower
                                ? leftPorts
                                : rightPorts;
                IdsPortMap followerPorts =
                        leftGuidIsLower
                                ? rightPorts
                                : leftPorts;
                assertEquals(
                        IdsPortMap.FIRST_DYNAMIC_PORT,
                        winner.localPort());
                assertEquals(
                        IdsControlChannelCodec.DATA_PORT,
                        follower.localPort());
                assertEquals(
                        1,
                        winnerPorts.dynamicAllocatedCount());
                assertEquals(
                        0,
                        followerPorts.dynamicAllocatedCount());
                assertEquals(
                        winner.localPort(),
                        follower.remotePort());
                assertEquals(
                        winner.remotePort(),
                        follower.localPort());
                assertBidirectionalCrypto(
                        left,
                        right);
            } finally {
                fromLeft.destroy();
                fromRight.destroy();
                left.close();
                right.close();
                assertEquals(
                        0,
                        leftPorts.dynamicAllocatedCount());
                assertEquals(
                        0,
                        rightPorts.dynamicAllocatedCount());
                leftPorts.close();
                rightPorts.close();
                leftSsrcs.close();
                rightSsrcs.close();
            }
        }

    @Test
        public void malformedReciprocalPortsDoNotMutatePendingSession() {
            IdsPortMap ports =
                    new IdsPortMap();
            IdsSsrcMap ssrcs =
                    new IdsSsrcMap();
            IdsEncryptedDataChannelSession session =
                    IdsEncryptedDataChannelSession
                            .openOutgoing(
                                    ports,
                                    ssrcs,
                                    new SecureRandom(),
                                    classDRoute());
            IdsControlChannelCodec.SetupEncryptedChannelMessage request =
                    session.startSetup();
            byte[] remoteContribution =
                    new byte[
                            IdsStreamEncryption
                                    .CONTRIBUTION_LENGTH];
            new SecureRandom().nextBytes(
                    remoteContribution);
            IdsControlChannelCodec.SetupEncryptedChannelMessage malformed =
                    new IdsControlChannelCodec
                            .SetupEncryptedChannelMessage(
                                    IdsControlChannelCodec.PROTOCOL_TCP,
                                    IdsControlChannelCodec.DATA_PORT,
                                    request.localPort + 1,
                                    "f0112233-4455-4677-8899-aabbccddeeff",
                                    request.remoteConnectionGuid,
                                    request.account,
                                    request.service,
                                    request.name,
                                    7,
                                    8,
                                    remoteContribution);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> session.acceptPeerSetup(
                                malformed));
                assertFalse(
                        session.established());
                assertEquals(
                        1,
                        ports.dynamicAllocatedCount());
                assertThrows(
                        IllegalStateException.class,
                        () -> session.encryptLegacyUtunTcp(
                                new byte[] {1}));
            } finally {
                BridgeTestBytes.wipe(
                        remoteContribution);
                malformed.destroy();
                request.destroy();
                session.close();
                assertEquals(
                        0,
                        ports.dynamicAllocatedCount());
                assertEquals(
                        0,
                        ssrcs.allocatedCount());
                ports.close();
                ssrcs.close();
            }
        }

    private static void assertBidirectionalCrypto(
                IdsEncryptedDataChannelSession first,
                IdsEncryptedDataChannelSession second) {
            byte[] firstPayload =
                    new byte[] {
                            1,
                            2,
                            3,
                            4
                    };
            byte[] firstFrame =
                    first.encryptLegacyUtunTcp(
                            firstPayload);
            IdsStreamEncryption.DecryptedPacket atSecond =
                    second.decryptLegacyUtun(
                            firstFrame);
            try {
                assertTrue(
                        atSecond.tcp);
                assertArrayEquals(
                        firstPayload,
                        atSecond.payload);
            } finally {
                atSecond.destroy();
                BridgeTestBytes.wipe(
                        firstFrame);
                BridgeTestBytes.wipe(
                        firstPayload);
            }

            byte[] secondPayload =
                    new byte[] {
                            9,
                            8,
                            7
                    };
            byte[] secondFrame =
                    second.encryptLegacyUtunTcp(
                            secondPayload);
            IdsStreamEncryption.DecryptedPacket atFirst =
                    first.decryptLegacyUtun(
                            secondFrame);
            try {
                assertTrue(
                        atFirst.tcp);
                assertArrayEquals(
                        secondPayload,
                        atFirst.payload);
            } finally {
                atFirst.destroy();
                BridgeTestBytes.wipe(
                        secondFrame);
                BridgeTestBytes.wipe(
                        secondPayload);
            }
        }

    private static IdsServiceConnectorName classDRoute() {
            return NanoRegistryInitialIdsRoute
                    .classDSetup()
                    .serviceConnectorName;
        }

    private static IdsServiceConnectorName classCRoute() {
            return NanoRegistryInitialIdsRoute
                    .classCProperties()
                    .serviceConnectorName;
        }

    // --- IdsStreamEncryptionTest ---

    private static final UUID HIGH_GUID =
                UUID.fromString(
                        "ffffffff-ffff-ffff-ffff-ffffffffffff");

    private static final UUID LOW_GUID =
                UUID.fromString(
                        "00000000-0000-0000-0000-000000000001");

    @Test
        public void matchesIndependentIos26KnownAnswerAndFirstSequence() {
            byte[] combined =
                    range(
                            0,
                            IdsStreamEncryption.CONTRIBUTION_LENGTH);
            try (IdsStreamEncryption sender =
                    IdsStreamEncryption.create(
                            combined,
                            HIGH_GUID,
                            LOW_GUID,
                            0x11223344,
                            0x5566,
                            0x01020304,
                            0x7788)) {
                byte[] frame =
                        sender.encryptTcp(
                                hex("de ad be ef"));
                try {
                    // Independently calculated with AES-128-ECB for the
                    // master KDF and AES-256-ECB for the packet counter.
                    assertArrayEquals(
                            hex(
                                    "e0 00 55 66 11 22 33 44 "
                                            + "3d ce 9f b8 8b"),
                            frame);
                    assertEquals(
                            0x5567,
                            sender.nextSendSequence());
                    assertEquals(
                            0,
                            sender.sendRolloverCounter());
                } finally {
                    BridgeTestBytes.wipe(frame);
                }
            } finally {
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void guidOrderMakesTwoEndpointsBidirectional() {
            byte[] combined =
                    range(
                            0,
                            IdsStreamEncryption.CONTRIBUTION_LENGTH);
            try (IdsStreamEncryption high =
                            IdsStreamEncryption.create(
                                    combined,
                                    HIGH_GUID,
                                    LOW_GUID,
                                    0x11223344,
                                    0x5566,
                                    0x01020304,
                                    0x7788);
                    IdsStreamEncryption low =
                            IdsStreamEncryption.create(
                                    combined,
                                    LOW_GUID,
                                    HIGH_GUID,
                                    0x01020304,
                                    0x7788,
                                    0x11223344,
                                    0x5566)) {
                byte[] tcp =
                        high.encryptTcp(
                                hex("01 02 03 04"));
                IdsStreamEncryption.DecryptedPacket decodedTcp =
                        low.decrypt(
                                tcp);
                try {
                    assertEquals(0x5566, decodedTcp.sequence);
                    assertEquals(0x11223344, decodedTcp.ssrc);
                    assertTrue(decodedTcp.tcp);
                    assertFalse(decodedTcp.compressed);
                    assertEquals(-1, decodedTcp.compressionContextId);
                    assertArrayEquals(
                            hex("01 02 03 04"),
                            decodedTcp.payload);
                } finally {
                    decodedTcp.destroy();
                    BridgeTestBytes.wipe(tcp);
                }

                byte[] udp =
                        low.encryptUdp(
                                hex("aa bb cc"));
                IdsStreamEncryption.DecryptedPacket decodedUdp =
                        high.decrypt(
                                udp);
                try {
                    assertEquals(0x7788, decodedUdp.sequence);
                    assertEquals(0x01020304, decodedUdp.ssrc);
                    assertFalse(decodedUdp.tcp);
                    assertFalse(decodedUdp.compressed);
                    assertArrayEquals(
                            hex("aa bb cc"),
                            decodedUdp.payload);
                } finally {
                    decodedUdp.destroy();
                    BridgeTestBytes.wipe(udp);
                }
            } finally {
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void handlesSequenceWrapOutOfOrderAndReplayWindow() {
            byte[] combined =
                    range(
                            0x20,
                            IdsStreamEncryption.CONTRIBUTION_LENGTH);
            try (IdsStreamEncryption sender =
                            IdsStreamEncryption.create(
                                    combined,
                                    HIGH_GUID,
                                    LOW_GUID,
                                    0x10203040,
                                    0xffff,
                                    0x50607080,
                                    10);
                    IdsStreamEncryption receiver =
                            IdsStreamEncryption.create(
                                    combined,
                                    LOW_GUID,
                                    HIGH_GUID,
                                    0x50607080,
                                    10,
                                    0x10203040,
                                    0xffff)) {
                byte[] lastBeforeWrap =
                        sender.encryptTcp(
                                hex("01"));
                byte[] firstAfterWrap =
                        sender.encryptTcp(
                                hex("02"));
                try {
                    assertEquals(
                            0xffff,
                            be16(
                                    lastBeforeWrap,
                                    2));
                    assertEquals(
                            0,
                            be16(
                                    firstAfterWrap,
                                    2));
                    assertEquals(
                            1,
                            sender.sendRolloverCounter());

                    IdsStreamEncryption.DecryptedPacket after =
                            receiver.decrypt(
                                    firstAfterWrap);
                    IdsStreamEncryption.DecryptedPacket before =
                            receiver.decrypt(
                                    lastBeforeWrap);
                    try {
                        assertArrayEquals(
                                hex("02"),
                                after.payload);
                        assertArrayEquals(
                                hex("01"),
                                before.payload);
                    } finally {
                        after.destroy();
                        before.destroy();
                    }
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> receiver.decrypt(
                                    lastBeforeWrap));
                } finally {
                    BridgeTestBytes.wipe(lastBeforeWrap);
                    BridgeTestBytes.wipe(firstAfterWrap);
                }
            } finally {
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void parsesCompressedMarkersAndContext() {
            byte[] combined =
                    range(
                            0x40,
                            IdsStreamEncryption.CONTRIBUTION_LENGTH);
            try (IdsStreamEncryption high =
                            IdsStreamEncryption.create(
                                    combined,
                                    HIGH_GUID,
                                    LOW_GUID,
                                    1,
                                    2,
                                    3,
                                    4);
                    IdsStreamEncryption low =
                            IdsStreamEncryption.create(
                                    combined,
                                    LOW_GUID,
                                    HIGH_GUID,
                                    3,
                                    4,
                                    1,
                                    2)) {
                byte[] frame =
                        high.encryptCompressedTcp(
                                0xabcd,
                                hex("10 20 30"));
                IdsStreamEncryption.DecryptedPacket decoded =
                        low.decrypt(
                                frame);
                try {
                    assertTrue(decoded.tcp);
                    assertTrue(decoded.compressed);
                    assertEquals(
                            0xabcd,
                            decoded.compressionContextId);
                    assertArrayEquals(
                            hex("10 20 30"),
                            decoded.payload);
                } finally {
                    decoded.destroy();
                    BridgeTestBytes.wipe(frame);
                }
            } finally {
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void hasNoInnerTagSoOuterEspMustAuthenticatePayload() {
            byte[] combined =
                    range(
                            0x60,
                            IdsStreamEncryption.CONTRIBUTION_LENGTH);
            try (IdsStreamEncryption sender =
                            IdsStreamEncryption.create(
                                    combined,
                                    HIGH_GUID,
                                    LOW_GUID,
                                    11,
                                    12,
                                    13,
                                    14);
                    IdsStreamEncryption receiver =
                            IdsStreamEncryption.create(
                                    combined,
                                    LOW_GUID,
                                    HIGH_GUID,
                                    13,
                                    14,
                                    11,
                                    12)) {
                byte[] frame =
                        sender.encryptTcp(
                                hex("de ad be ef"));
                frame[frame.length - 1] ^= 1;
                IdsStreamEncryption.DecryptedPacket decoded =
                        receiver.decrypt(
                                frame);
                try {
                    assertArrayEquals(
                            hex("de ad be ee"),
                            decoded.payload);
                } finally {
                    decoded.destroy();
                    BridgeTestBytes.wipe(frame);
                }
            } finally {
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void combinesContributionsAndRejectsInvalidFramesOrLimits() {
            byte[] first =
                    new byte[IdsStreamEncryption.CONTRIBUTION_LENGTH];
            byte[] second =
                    new byte[IdsStreamEncryption.CONTRIBUTION_LENGTH];
            Arrays.fill(
                    first,
                    (byte) 0x55);
            Arrays.fill(
                    second,
                    (byte) 0xaa);
            byte[] combined =
                    IdsStreamEncryption.combineContributions(
                            first,
                            second);
            try {
                byte[] expected =
                        new byte[combined.length];
                Arrays.fill(
                        expected,
                        (byte) 0xff);
                assertArrayEquals(
                        expected,
                        combined);
                BridgeTestBytes.wipe(expected);

                try (IdsStreamEncryption encryption =
                        IdsStreamEncryption.create(
                                combined,
                                HIGH_GUID,
                                LOW_GUID,
                                1,
                                2,
                                3,
                                4)) {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> encryption.encryptTcp(
                                    new byte[
                                            IdsStreamEncryption
                                                    .MAX_PLAINTEXT_LENGTH]));
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> encryption.decrypt(
                                    hex("e0 01 00 04 00 00 00 03 00")));
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> encryption.decrypt(
                                    hex("e0 00 00 04 00 00 00 04 00")));
                }
            } finally {
                BridgeTestBytes.wipe(first);
                BridgeTestBytes.wipe(second);
                BridgeTestBytes.wipe(combined);
            }
        }

    private static int be16(
                byte[] value,
                int offset) {
            return ((value[offset] & 0xff) << 8)
                    | (value[offset + 1] & 0xff);
        }

    private static byte[] range(
                int first,
                int length) {
            byte[] output =
                    new byte[length];
            for (int index = 0;
                    index < length;
                    index++) {
                output[index] =
                        (byte) (first + index);
            }
            return output;
        }

    private static byte[] hex(
                String value) {
            String compact =
                    value.replaceAll(
                            "\\s",
                            "");
            byte[] output =
                    new byte[compact.length() / 2];
            for (int index = 0;
                    index < output.length;
                    index++) {
                output[index] =
                        (byte) Integer.parseInt(
                                compact.substring(
                                        index * 2,
                                        index * 2 + 2),
                                16);
            }
            return output;
        }

    // --- IdsResourceTransferStoreTest ---

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void nativeSameSequenceChunksReassembleExactlyAndRetriesAreIdempotent() throws Exception {
            Path parent = temporary.getRoot().toPath();
            long sequence = -1;
            String name = null;
            for (int i = 0; i < 5; i++) {
                var message = (IdsSocketPairCodec.DataMessage) IdsSocketPairCodec.decode(fixture("chunk-" + i + ".bin"));
                try {
                    if (i == 0) sequence = message.sequence;
                    assertEquals(sequence, message.sequence);
                    var result = IdsResourceTransferStore.append(message, parent);
                    assertEquals(1000, result.chunkBytes);
                    assertEquals((i + 1) * 1000, result.totalBytes);
                    if (i < 4) assertNull(result.savedName); else name = result.savedName;
                    assertEquals(0, IdsResourceTransferStore.append(message, parent).chunkBytes);
                } finally { message.destroy(); }
            }
            assertNotNull(name);
            Path file = parent.resolve(name);
            assertArrayEquals(fixture("input.bin"), Files.readAllBytes(file));
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file));
            assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(file.getParent()));
            assertFalse(Files.exists(parent.resolve("native/7C48B838-FE90-4B21-839D-1A93B1A5C111.partial")));
        }

    @Test public void missingAndConflictingChunksCannotCompleteAFile() throws Exception {
            Path parent = temporary.getRoot().toPath();
            var first = (IdsSocketPairCodec.DataMessage) IdsSocketPairCodec.decode(fixture("chunk-0.bin"));
            var third = (IdsSocketPairCodec.DataMessage) IdsSocketPairCodec.decode(fixture("chunk-2.bin"));
            try {
                IdsResourceTransferStore.append(first, parent);
                assertThrows(IllegalArgumentException.class, () -> IdsResourceTransferStore.append(third, parent));
                byte[] changed = third.payload.clone();
                Arrays.fill(changed, 0, 8, (byte) 0);
                var duplicate = new IdsSocketPairCodec.DataMessage(third.command, third.sequence,
                        third.streamId, third.flags, null, third.messageUuid, null, changed, null);
                try {
                    assertThrows(IllegalArgumentException.class, () -> IdsResourceTransferStore.append(duplicate, parent));
                } finally { duplicate.destroy(); }
                assertEquals(0, IdsResourceTransferStore.append(first, parent).chunkBytes);
            } finally { first.destroy(); third.destroy(); }
        }

    @Test public void watchRawJwHeaderAndOffsetContinuationsReassembleExactly() throws Exception {
            // Live 326 and 23S303 readNextBytes: raw JW initial data, followed
            // by BE64 offset + bytes. The initial header format alone does not
            // determine whether the continuation has an offset.
            byte[] input = fixture("input.bin");
            byte[] header = AppleBinaryPropertyList.encode(java.util.Map.of(
                    "ids-message-resource-transfer-total-bytes", input.length,
                    "ids-message-resource-transfer-url", "/private/sysdiagnose_1970.01.01_12-42-01+0200_Watch-OS_Watch_23S303.tar.gz",
                    "ids-message-resource-transfer-data", Arrays.copyOf(input, 1000)));
            var packed = new java.io.ByteArrayOutputStream();
            packed.write(1);
            try (var gzip = new java.util.zip.GZIPOutputStream(packed)) { gzip.write(header); }
            String uuid = "7C48B838-FE90-4B21-839D-1A93B1A5C222";
            String saved = null;
            for (int i = 0; i < 5; i++) {
                byte[] continuation = java.nio.ByteBuffer.allocate(1008)
                        .putLong(i * 1000L).put(input, i * 1000, 1000).array();
                var message = new IdsSocketPairCodec.DataMessage(IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                        12, 1, 0, null, uuid, null,
                        i == 0 ? packed.toByteArray() : continuation, null);
                try {
                    var result = IdsResourceTransferStore.append(message, temporary.getRoot().toPath());
                    assertEquals(1000, result.chunkBytes);
                    assertEquals((i + 1) * 1000, result.totalBytes);
                    saved = result.savedName;
                    if (i > 0) assertEquals(0, IdsResourceTransferStore.append(message,
                            temporary.getRoot().toPath()).chunkBytes);
                } finally { message.destroy(); }
            }
            assertTrue(saved.endsWith("12-42-01+0200_Watch-OS_Watch_23S303.tar.gz"));
            assertArrayEquals(input, Files.readAllBytes(temporary.getRoot().toPath().resolve(saved)));
        }

    private byte[] fixture(String name) throws Exception {
            try (var input = getClass().getResourceAsStream("/ids/resource-chunks/" + name)) {
                assertNotNull(input);
                return input.readAllBytes();
            }
        }
}
