package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class IdsControlChannelTest {

    // --- IdsControlChannelCloseTest ---

    private static final String REMOTE = "11111111-2222-3333-4444-555555555555";

    private static final String LOCAL = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";

    @Test
        public void closeChannelRoundTripsThroughTheStrictDecoder() {
            var close = new IdsControlChannelCodec.CloseChannelMessage(REMOTE, LOCAL,
                    "localdelivery", "idstest", "UTunDelivery-Default-Urgent-C");
            byte[] payload = IdsControlChannelWireCodec.encodePayload(close);
            assertEquals(IdsControlChannelCodec.TYPE_CLOSE_CHANNEL, payload[0] & 0xff);
            var decoded = IdsControlChannelWireCodec.decodePayload(payload);
            assertTrue(decoded instanceof IdsControlChannelCodec.CloseChannelMessage);
            var parsed = (IdsControlChannelCodec.CloseChannelMessage) decoded;
            assertEquals(REMOTE, parsed.remoteConnectionGuid);
            assertEquals(LOCAL, parsed.forLocalGuid);
            assertEquals("idstest", parsed.service);
            assertEquals("UTunDelivery-Default-Urgent-C", parsed.name);
        }

    @Test
        public void malformedCloseChannelStaysGenericInsteadOfPoisoningControl() {
            var decoded = IdsControlChannelWireCodec.decodePayload(new byte[]{
                    (byte) IdsControlChannelCodec.TYPE_CLOSE_CHANNEL, 0, 9});
            assertTrue(decoded instanceof IdsControlChannelCodec.GenericControlMessage);
        }

    @Test
        public void controlResetKeepsTheSessionAndAllowsAFreshHello() {
            var session = IdsControlChannelSession.createDefaultPaired(new SecureRandom(),
                    "01234567-89ab-cdef-0123-456789abcdef", true, IdsServiceMapState.APPLE_FIRST_STREAM_ID)
                    .useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
            session.startHello();
            assertTrue(session.localHelloSent());
            session.resetConnection();
            assertFalse(session.localHelloSent());
            assertFalse(session.remoteHelloReceived());
            byte[] hello = session.startHello();
            assertTrue(hello.length > 0);
            session.close();
        }

    @Test
        public void controlResetAllowsChangedRemoteInstanceIdToRebuildServiceMap() {
            var session = IdsControlChannelSession.createDefaultPaired(new SecureRandom(),
                    "01234567-89ab-cdef-0123-456789abcdef", true, IdsServiceMapState.APPLE_FIRST_STREAM_ID);
            try {
                var firstInstance = java.util.UUID.fromString("11111111-1111-4111-8111-111111111111");
                var secondInstance = java.util.UUID.fromString("22222222-2222-4222-8222-222222222222");
                var deviceId = java.util.UUID.fromString("33333333-3333-4333-8333-333333333333");
                byte[] firstHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                        "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, firstInstance, deviceId, 0x7ff, 32));
                session.acceptTcpBytes(firstHello).forEach(IdsControlChannelCodec.Message::destroy);
                assertEquals(firstInstance, session.serviceMap().remoteInstanceId());

                session.resetConnection();
                byte[] secondHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                        "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, secondInstance, deviceId, 0x7ff, 32));
                session.acceptTcpBytes(secondHello).forEach(IdsControlChannelCodec.Message::destroy);
                assertTrue(session.remoteHelloReceived());
                assertEquals(secondInstance, session.serviceMap().remoteInstanceId());

                // Same-connection duplicate Hello with different instance still poisons/rejects.
                byte[] thirdHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                        "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, firstInstance, deviceId, 0x7ff, 32));
                org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> session.acceptTcpBytes(thirdHello));
            } finally {
                session.close();
            }
        }

    @Test
        public void plaintextSetupReplyRecordsRemoteGuidSoCloseChannelMatches() {
            var connector = IdsServiceConnectorName.localDelivery("UTunDelivery-Default-Urgent-C");
            var session = IdsEncryptedDataChannelSession.openOutgoing(
                    new IdsPortMap(), new IdsSsrcMap(), new SecureRandom(), connector);
            try {
                assertFalse(session.established());
                var close = new IdsControlChannelCodec.CloseChannelMessage(
                        REMOTE, session.localGuid(), "idstest", "localdelivery", "UTunDelivery-Default-Urgent-C");
                assertFalse(session.matchesClose(close));
                session.markPlaintextEstablished(REMOTE);
                assertTrue(session.established());
                assertTrue(session.matchesClose(close));
                var stale = new IdsControlChannelCodec.CloseChannelMessage(
                        "99999999-2222-3333-4444-555555555555", session.localGuid(),
                        "idstest", "localdelivery", "UTunDelivery-Default-Urgent-C");
                assertFalse(session.matchesClose(stale));
            } finally {
                session.close();
            }
        }

    // --- IdsControlChannelCodecTest ---

    private static final UUID INSTANCE_ID =
                UUID.fromString(
                        "00112233-4455-6677-8899-aabbccddeeff");

    private static final UUID DEVICE_ID =
                UUID.fromString(
                        "ffeeddcc-bbaa-9988-7766-554433221100");

    private static final String REMOTE_GUID =
                "00112233-4455-6677-8899-aabbccddeeff";

    private static final String LOCAL_GUID =
                "ffeeddcc-bbaa-9988-7766-554433221100";

    @Test
        public void helloMatchesExactCurrentWireVectorAndTlvOrder() {
            IdsControlChannelCodec.HelloMessage source =
                    hello();
            byte[] encoded =
                    IdsControlChannelCodec.encodeFramed(
                            source);
            IdsControlChannelCodec.HelloMessage decoded =
                    (IdsControlChannelCodec.HelloMessage)
                            IdsControlChannelCodec.decodeFramed(
                                    encoded);
            try {
                assertArrayEquals(
                        hex(
                                "00 58 "
                                        + "01 "
                                        + "00 01 35 "
                                        + "00 01 50 "
                                        + "00 01 56 "
                                        + "00 01 42 "
                                        + "00 01 4d "
                                        + "01 02 03 04 "
                                        + "00 00 04 11 12 13 14 "
                                        + "01 00 04 21 22 23 24 "
                                        + "02 00 10 "
                                        + "00 11 22 33 44 55 66 77 "
                                        + "88 99 aa bb cc dd ee ff "
                                        + "05 00 10 "
                                        + "ff ee dd cc bb aa 99 88 "
                                        + "77 66 55 44 33 22 11 00 "
                                        + "03 00 08 "
                                        + "01 02 03 04 05 06 07 08 "
                                        + "04 00 02 00 20"),
                        encoded);
                assertEquals("5", decoded.controlChannelVersion);
                assertEquals("P", decoded.productName);
                assertEquals("V", decoded.productVersion);
                assertEquals("B", decoded.productBuildVersion);
                assertEquals("M", decoded.model);
                assertEquals(
                        0x01020304L,
                        decoded.pairingProtocolVersion);
                assertEquals(
                        0x11121314L,
                        decoded.minCompatibilityVersion);
                assertEquals(
                        0x21222324L,
                        decoded.maxCompatibilityVersion);
                assertEquals(INSTANCE_ID, decoded.instanceId);
                assertEquals(DEVICE_ID, decoded.deviceUniqueId);
                assertEquals(
                        0x0102030405060708L,
                        decoded.capabilityFlags);
                assertEquals(
                        32,
                        decoded.serviceMinCompatibilityVersion);
            } finally {
                source.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(encoded);
            }
        }

    @Test
        public void setupChannelHasExact16ByteHeaderAndFieldOrder() {
            IdsControlChannelCodec.SetupChannelMessage source =
                    new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            0x1234,
                            IdsControlChannelCodec.DATA_PORT,
                            REMOTE_GUID,
                            null,
                            "a",
                            "s",
                            "n",
                            null);
            byte[] encoded =
                    IdsControlChannelCodec.encodeFramed(
                            source);
            byte[] expected =
                    concatenate(
                            hex(
                                    "00 37 "
                                            + "02 06 12 34 ef 82 "
                                            + "00 24 00 00 "
                                            + "00 01 00 01 00 01"),
                            ascii(
                                    REMOTE_GUID),
                            ascii("asn"));
            IdsControlChannelCodec.SetupChannelMessage decoded =
                    (IdsControlChannelCodec.SetupChannelMessage)
                            IdsControlChannelCodec.decodeFramed(
                                    encoded);
            try {
                assertArrayEquals(expected, encoded);
                assertEquals(
                        IdsControlChannelCodec.PROTOCOL_TCP,
                        decoded.protocol);
                assertEquals(0x1234, decoded.localPort);
                assertEquals(
                        IdsControlChannelCodec.DATA_PORT,
                        decoded.remotePort);
                assertEquals(
                        REMOTE_GUID,
                        decoded.remoteConnectionGuid);
                assertNull(decoded.forLocalGuid);
                assertEquals("a", decoded.account);
                assertEquals("s", decoded.service);
                assertEquals("n", decoded.name);
                assertNull(decoded.directFlags);
            } finally {
                source.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(encoded);
                BridgeTestBytes.wipe(expected);
            }
        }

    @Test
        public void directSetupCarriesExactlyEightOpaqueFlagBytes() {
            byte[] flags =
                    hex("01 02 03 04 05 06 07 08");
            IdsControlChannelCodec.SetupChannelMessage source =
                    new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec
                                    .TYPE_SETUP_CHANNEL_FOR_DIRECT_MESSAGE,
                            IdsControlChannelCodec.PROTOCOL_UDP,
                            0x1234,
                            IdsControlChannelCodec.DATA_PORT,
                            REMOTE_GUID,
                            null,
                            "a",
                            "s",
                            "n",
                            flags);
            byte[] encoded =
                    IdsControlChannelCodec.encodeFramed(
                            source);
            IdsControlChannelCodec.SetupChannelMessage decoded =
                    (IdsControlChannelCodec.SetupChannelMessage)
                            IdsControlChannelCodec.decodeFramed(
                                    encoded);
            try {
                assertEquals(0x003f, be16(encoded, 0));
                assertEquals(
                        IdsControlChannelCodec
                                .TYPE_SETUP_CHANNEL_FOR_DIRECT_MESSAGE,
                        encoded[2] & 0xff);
                assertArrayEquals(
                        flags,
                        Arrays.copyOfRange(
                                encoded,
                                encoded.length - flags.length,
                                encoded.length));
                assertArrayEquals(flags, decoded.directFlags);
            } finally {
                source.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(flags);
                BridgeTestBytes.wipe(encoded);
            }
        }

    @Test
        public void encryptedSetupMatches24ByteHeaderAndMixesContributions() {
            byte[] remoteContribution =
                    range(
                            0,
                            IdsControlChannelCodec
                                    .CURRENT_KEY_MATERIAL_LENGTH);
            byte[] localContribution =
                    new byte[
                            IdsControlChannelCodec
                                    .CURRENT_KEY_MATERIAL_LENGTH];
            Arrays.fill(
                    localContribution,
                    (byte) 0xaa);
            IdsControlChannelCodec.SetupEncryptedChannelMessage source =
                    new IdsControlChannelCodec
                            .SetupEncryptedChannelMessage(
                                    IdsControlChannelCodec.PROTOCOL_UDP,
                                    0x2345,
                                    IdsControlChannelCodec.DATA_PORT,
                                    REMOTE_GUID,
                                    LOCAL_GUID,
                                    "a",
                                    "s",
                                    "n",
                                    0x11223344L,
                                    0x5566,
                                    remoteContribution);
            byte[] encoded =
                    IdsControlChannelCodec.encodeFramed(
                            source);
            IdsControlChannelCodec.SetupEncryptedChannelMessage decoded =
                    (IdsControlChannelCodec
                            .SetupEncryptedChannelMessage)
                            IdsControlChannelCodec.decodeFramed(
                                    encoded);
            byte[] combined =
                    IdsControlChannelCodec.combineContributions(
                            localContribution,
                            decoded);
            try {
                assertEquals(0x009f, be16(encoded, 0));
                assertArrayEquals(
                        hex(
                                "00 9f "
                                        + "06 11 23 45 ef 82 "
                                        + "00 24 00 24 "
                                        + "00 01 00 01 00 01 "
                                        + "11 22 33 44 "
                                        + "55 66 00 3c"),
                        Arrays.copyOfRange(
                                encoded,
                                0,
                                26));
                assertEquals(
                        REMOTE_GUID,
                        decoded.remoteConnectionGuid);
                assertEquals(LOCAL_GUID, decoded.forLocalGuid);
                assertEquals(0x11223344L, decoded.ssrc);
                assertEquals(0x5566, decoded.startSequence);
                assertArrayEquals(
                        remoteContribution,
                        decoded.keyMaterial);
                for (int index = 0;
                        index < combined.length;
                        index++) {
                    assertEquals(
                            (byte) (0xaa ^ index),
                            combined[index]);
                }

                byte[] retained =
                        decoded.keyMaterial;
                decoded.destroy();
                assertArrayEquals(
                        new byte[
                                IdsControlChannelCodec
                                        .CURRENT_KEY_MATERIAL_LENGTH],
                        retained);
            } finally {
                source.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(remoteContribution);
                BridgeTestBytes.wipe(localContribution);
                BridgeTestBytes.wipe(encoded);
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void streamDecoderHandlesSplitAndCoalescedControlFrames() {
            IdsControlChannelCodec.HelloMessage hello =
                    hello();
            IdsControlChannelCodec.SetupChannelMessage setup =
                    setup();
            byte[] helloFrame =
                    IdsControlChannelCodec.encodeFramed(
                            hello);
            byte[] setupFrame =
                    IdsControlChannelCodec.encodeFramed(
                            setup);
            byte[] combined =
                    concatenate(
                            helloFrame,
                            setupFrame);
            try (IdsControlChannelCodec.StreamDecoder decoder =
                    new IdsControlChannelCodec.StreamDecoder()) {
                assertTrue(
                        decoder.push(
                                Arrays.copyOfRange(
                                        combined,
                                        0,
                                        1))
                                .isEmpty());
                assertEquals(1, decoder.bufferedLength());
                List<IdsControlChannelCodec.Message> decoded =
                        decoder.push(
                                Arrays.copyOfRange(
                                        combined,
                                        1,
                                        combined.length));
                try {
                    assertEquals(2, decoded.size());
                    assertEquals(
                            IdsControlChannelCodec.TYPE_HELLO,
                            decoded.get(0).type);
                    assertEquals(
                            IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                            decoded.get(1).type);
                    assertEquals(0, decoder.bufferedLength());
                } finally {
                    destroyAll(decoded);
                }

                assertThrows(
                        IllegalArgumentException.class,
                        () -> decoder.push(
                                hex("00 00")));
                assertThrows(
                        IllegalStateException.class,
                        () -> decoder.push(
                                new byte[0]));
            } finally {
                hello.destroy();
                setup.destroy();
                BridgeTestBytes.wipe(helloFrame);
                BridgeTestBytes.wipe(setupFrame);
                BridgeTestBytes.wipe(combined);
            }
        }

    @Test
        public void rejectsMalformedLengthsUnsupportedModesAndShortKeys() {
            byte[] helloFrame =
                    IdsControlChannelCodec.encodeFramed(
                            hello());
            helloFrame[1]--;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsControlChannelCodec.decodeFramed(
                            helloFrame));
            BridgeTestBytes.wipe(helloFrame);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                            99,
                            1,
                            2,
                            REMOTE_GUID,
                            null,
                            "a",
                            "s",
                            "n",
                            null));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec
                                    .TYPE_SETUP_CHANNEL_FOR_DIRECT_MESSAGE,
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            1,
                            2,
                            REMOTE_GUID,
                            null,
                            "a",
                            "s",
                            "n",
                            new byte[7]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new IdsControlChannelCodec
                            .SetupEncryptedChannelMessage(
                                    IdsControlChannelCodec.PROTOCOL_TCP,
                                    1,
                                    2,
                                    REMOTE_GUID,
                                    null,
                                    "a",
                                    "s",
                                    "n",
                                    1,
                                    2,
                                    new byte[59]));
            IdsControlChannelCodec.Message close =
                    IdsControlChannelCodec.decodePayload(
                            hex("03"));
            try {
                assertTrue(
                        close instanceof IdsControlChannelCodec
                                .GenericControlMessage);
                assertEquals(
                        IdsControlChannelCodec.TYPE_CLOSE_CHANNEL,
                        close.type);
            } finally {
                close.destroy();
            }
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsControlChannelCodec.decodePayload(
                            hex("06")));
        }

    private static IdsControlChannelCodec.HelloMessage hello() {
            return new IdsControlChannelCodec.HelloMessage(
                    "5",
                    "P",
                    "V",
                    "B",
                    "M",
                    0x01020304L,
                    0x11121314L,
                    0x21222324L,
                    INSTANCE_ID,
                    DEVICE_ID,
                    0x0102030405060708L,
                    32);
        }

    private static IdsControlChannelCodec.SetupChannelMessage setup() {
            return new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    0x1234,
                    IdsControlChannelCodec.DATA_PORT,
                    REMOTE_GUID,
                    null,
                    "a",
                    "s",
                    "n",
                    null);
        }

    private static void destroyAll(
                List<IdsControlChannelCodec.Message> messages) {
            for (IdsControlChannelCodec.Message message : messages) {
                message.destroy();
            }
        }

    private static int be16(
                byte[] bytes,
                int offset) {
            return ((bytes[offset] & 0xff) << 8)
                    | (bytes[offset + 1] & 0xff);
        }

    private static byte[] ascii(
                String value) {
            return value.getBytes(
                    StandardCharsets.US_ASCII);
        }

    private static byte[] concatenate(
                byte[]... values) {
            ByteArrayOutputStream output =
                    new ByteArrayOutputStream();
            for (byte[] value : values) {
                output.writeBytes(
                        value);
            }
            return output.toByteArray();
        }

    private static byte[] range(
                int start,
                int length) {
            byte[] output =
                    new byte[length];
            for (int index = 0;
                    index < length;
                    index++) {
                output[index] =
                        (byte) (start + index);
            }
            return output;
        }

    private static byte[] hex(
                String value) {
            String normalized =
                    value.replaceAll(
                            "\\s+",
                            "");
            byte[] output =
                    new byte[normalized.length() / 2];
            for (int index = 0;
                    index < output.length;
                    index++) {
                output[index] =
                        (byte) Integer.parseInt(
                                normalized.substring(
                                        index * 2,
                                        index * 2 + 2),
                                16);
            }
            return output;
        }

    @Test
        public void directMsgInfoIsOpaqueAndIsNotParsedAsSetupAck() {
            byte[] encoded =
                    hex("00 08 0e 01 02 03 04 05 06 07");
            IdsControlChannelCodec.Message decoded =
                    IdsControlChannelCodec.decodeFramed(
                            encoded);
            try {
                assertTrue(
                        decoded instanceof IdsControlChannelCodec
                                .DirectMsgInfoMessage);
                IdsControlChannelCodec.DirectMsgInfoMessage info =
                        (IdsControlChannelCodec.DirectMsgInfoMessage)
                                decoded;
                assertEquals(
                        IdsControlChannelCodec.TYPE_DIRECT_MSG_INFO,
                        info.type);
                assertArrayEquals(
                        hex("01 02 03 04 05 06 07"),
                        info.info);
                assertEquals(
                        "DirectMsgInfo",
                        IdsControlChannelCodec.typeName(
                                info.type));
                assertTrue(
                        IdsControlChannelCodec.isKnownTypeName(
                                "DirectMsgInfo"));
                assertTrue(
                        IdsControlChannelCodec.isKnownTypeName(
                                "Hello"));
                assertFalse(
                        IdsControlChannelCodec.isKnownTypeName(
                                "idstest/localdelivery"));
            } finally {
                decoded.destroy();
                BridgeTestBytes.wipe(encoded);
            }
        }

    @Test
        public void basicDirectMessagingAnnouncementHasNativeLayoutWithoutUnsupportedFeatures() {
            var info = IdsControlChannelCodec.DirectMsgInfoMessage.basicVersionOne();
            byte[] framed = IdsControlChannelCodec.encodeFramed(info);
            try {
                assertArrayEquals(hex("00 11 0e 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"), framed);
                assertEquals("version=1,features=0x0", info.capabilitySummary());
                var parsed = (IdsControlChannelCodec.DirectMsgInfoMessage) IdsControlChannelCodec.decodeFramed(framed);
                try { assertEquals(info.capabilitySummary(), parsed.capabilitySummary()); }
                finally { parsed.destroy(); }
            } finally { info.destroy(); BridgeTestBytes.wipe(framed); }
        }

    @Test
        public void closeChannelTypeIsNotASetupAck() {
            byte[] encoded =
                    hex("00 01 03");
            IdsControlChannelCodec.Message decoded =
                    IdsControlChannelCodec.decodeFramed(
                            encoded);
            try {
                assertTrue(
                        decoded instanceof IdsControlChannelCodec
                                .GenericControlMessage);
                assertEquals(
                        IdsControlChannelCodec.TYPE_CLOSE_CHANNEL,
                        decoded.type);
            } finally {
                decoded.destroy();
                BridgeTestBytes.wipe(encoded);
            }
        }

    // --- IdsControlChannelSessionTest ---

    @Test
        public void defaultPairedSessionEmitsOrdinaryRatherThanTinkerHello() {
            try (var session = IdsControlChannelSession.createDefaultPaired(new java.security.SecureRandom(),
                    "00112233-4455-4677-8899-aabbccddeeff", true, 1)) {
                var hello = (IdsControlChannelCodec.HelloMessage) IdsControlChannelCodec.decodeFramed(session.startHello());
                try {
                    org.junit.Assert.assertEquals(0xbffL, hello.capabilityFlags);
                    org.junit.Assert.assertEquals(0L, hello.capabilityFlags & 0x400L);
                    org.junit.Assert.assertEquals(0x100L, hello.capabilityFlags & 0x100L);
                    org.junit.Assert.assertEquals(0x800L, hello.capabilityFlags & 0x800L);
                } finally { hello.destroy(); }
            }
        }

    private static final String LOCAL_DEVICE =
                "10213243-5465-7687-98a9-bacbdcedfe0f";

    @Test
        public void emitsOneExactLocalHelloAndAcceptsFragmentedPeerHello() {
            SecureRandom random =
                    DeterministicSecureRandom.incrementing();
            try (IdsControlChannelSession session =
                         IdsControlChannelSession
                                 .createDefaultPaired(
                                         random,
                                         LOCAL_DEVICE,
                                         false,
                                         100)) {
                byte[] local =
                        session.startHello();
                IdsControlChannelCodec.HelloMessage localHello =
                        (IdsControlChannelCodec.HelloMessage)
                                IdsControlChannelCodec.decodeFramed(
                                        local);
                try {
                    assertEquals(
                            "iPhone18,1",
                            localHello.model);
                    assertEquals(
                            UUID.fromString(
                                    LOCAL_DEVICE),
                            localHello.deviceUniqueId);
                    assertEquals(
                            0x3ff,
                            localHello.capabilityFlags);
                    assertEquals(
                            4,
                            localHello.instanceId.version());
                    assertEquals(
                            2,
                            localHello.instanceId.variant());
                    assertThrows(
                            IllegalStateException.class,
                            session::startHello);
                } finally {
                    localHello.destroy();
                    BridgeTestBytes.wipe(
                            local);
                }

                UUID remoteInstance =
                        UUID.fromString(
                                "00112233-4455-6677-8899-aabbccddeeff");
                IdsControlChannelCodec.HelloMessage watchHello =
                        new IdsControlChannelCodec.HelloMessage(
                                "5",
                                "watchOS",
                                "26.2",
                                "23S303",
                                "Watch7,5",
                                26,
                                25,
                                26,
                                remoteInstance,
                                UUID.fromString(
                                        "20314253-6475-8697-a8b9-cadbecfd0e1f"),
                                0x7ff,
                                32);
                byte[] framed =
                        IdsControlChannelCodec.encodeFramed(
                                watchHello);
                watchHello.destroy();
                List<IdsControlChannelCodec.Message> first =
                        session.acceptTcpBytes(
                                Arrays.copyOfRange(
                                        framed,
                                        0,
                                        7));
                List<IdsControlChannelCodec.Message> second =
                        session.acceptTcpBytes(
                                Arrays.copyOfRange(
                                        framed,
                                        7,
                                        framed.length));
                try {
                    assertTrue(
                            first.isEmpty());
                    assertEquals(
                            1,
                            second.size());
                    assertTrue(
                            session.remoteHelloReceived());
                    assertEquals(
                            remoteInstance,
                            session.remoteHello()
                                    .instanceId);
                    assertEquals(
                            "Watch7,5",
                            session.remoteHello()
                                    .model);
                    assertEquals(
                            IdsControlChannelSession
                                    .Compatibility.MATCHED,
                            session.compatibility());
                    assertEquals(
                            100,
                            session.serviceMap()
                                    .routeOutgoing(
                                            "service")
                                    .streamId);
                } finally {
                    destroy(
                            first);
                    destroy(
                            second);
                    BridgeTestBytes.wipe(
                            framed);
                }
            }
        }

    @Test
        public void setupBeforeHelloAndDuplicateHelloPoisonTheSession() {
            IdsControlChannelCodec.SetupChannelMessage setup =
                    new IdsControlChannelCodec.SetupChannelMessage(
                            IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            49152,
                            IdsControlChannelCodec.DATA_PORT,
                            "00112233-4455-6677-8899-aabbccddeeff",
                            null,
                            "account",
                            "service",
                            "name",
                            null);
            byte[] setupFrame =
                    IdsControlChannelCodec.encodeFramed(
                            setup);
            setup.destroy();
            try (IdsControlChannelSession session =
                         IdsControlChannelSession
                                 .createDefaultPaired(
                                         DeterministicSecureRandom.incrementing(),
                                         LOCAL_DEVICE,
                                         false,
                                         1)) {
                assertFalse(
                        session.remoteHelloReceived());
                List<IdsControlChannelCodec.Message> msgs =
                        session.acceptTcpBytes(
                                setupFrame);
                try {
                    assertEquals(
                            1,
                            msgs.size());
                    assertFalse(
                            session.remoteHelloReceived());
                } finally {
                    destroy(
                            msgs);
                }
            } finally {
                BridgeTestBytes.wipe(
                        setupFrame);
            }

            IdsControlChannelCodec.HelloMessage hello =
                    peerHello(
                            26,
                            25,
                            26);
            byte[] helloFrame =
                    IdsControlChannelCodec.encodeFramed(
                            hello);
            hello.destroy();
            try (IdsControlChannelSession session =
                         IdsControlChannelSession
                                 .createDefaultPaired(
                                         DeterministicSecureRandom.incrementing(),
                                         LOCAL_DEVICE,
                                         false,
                                         1)) {
                List<IdsControlChannelCodec.Message> first =
                        session.acceptTcpBytes(
                                helloFrame);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> session.acceptTcpBytes(
                                    helloFrame));
                } finally {
                    destroy(
                            first);
                }
            } finally {
                BridgeTestBytes.wipe(
                        helloFrame);
            }
        }

    @Test
        public void reportsNoOverlapWithoutInventingAProtocolFallback() {
            IdsControlChannelCodec.HelloMessage hello =
                    peerHello(
                            30,
                            30,
                            31);
            byte[] frame =
                    IdsControlChannelCodec.encodeFramed(
                            hello);
            hello.destroy();
            try (IdsControlChannelSession session =
                         IdsControlChannelSession
                                 .createDefaultPaired(
                                         DeterministicSecureRandom.incrementing(),
                                         LOCAL_DEVICE,
                                         false,
                                         1)) {
                List<IdsControlChannelCodec.Message> messages =
                        session.acceptTcpBytes(
                                frame);
                try {
                    assertEquals(
                            IdsControlChannelSession
                                    .Compatibility.NO_OVERLAP,
                            session.compatibility());
                } finally {
                    destroy(
                            messages);
                }
            } finally {
                BridgeTestBytes.wipe(
                        frame);
            }
        }

    private static IdsControlChannelCodec.HelloMessage peerHello(
                long pairing,
                long minimum,
                long maximum) {
            return new IdsControlChannelCodec.HelloMessage(
                    "5",
                    "watchOS",
                    "26.2",
                    "23S303",
                    "Watch7,5",
                    pairing,
                    minimum,
                    maximum,
                    UUID.fromString(
                            "00112233-4455-6677-8899-aabbccddeeff"),
                    UUID.fromString(
                            "20314253-6475-8697-a8b9-cadbecfd0e1f"),
                    0x7ff,
                    32);
        }

    private static void destroy(
                List<IdsControlChannelCodec.Message> messages) {
            for (IdsControlChannelCodec.Message message : messages) {
                message.destroy();
            }
        }
}
