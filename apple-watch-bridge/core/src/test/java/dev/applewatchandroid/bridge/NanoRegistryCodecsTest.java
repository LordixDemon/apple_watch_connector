package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class NanoRegistryCodecsTest {

    // --- NanoRegistryClassDCodecTest ---

    @Test
        public void ultra2ModernPairingModeMatchesIndependentWireVector() {
            NanoRegistryClassDCodec.PairingModeRequest request =
                    NanoRegistryClassDCodec.PairingModeRequest
                            .modernIos26_6(
                                    NanoRegistryClassDCodec
                                            .COMPATIBILITY_STATE_CONFIGURE);
            byte[] encoded =
                    NanoRegistryClassDCodec.encode(
                            request);
            NanoRegistryClassDCodec.PairingModeRequest decoded =
                    NanoRegistryClassDCodec.decodePairingModeRequest(
                            encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 03 10 1a 18 1a 20 19"),
                        encoded);
                assertEquals(
                        NanoRegistryClassDCodec
                                .COMPATIBILITY_STATE_CONFIGURE,
                        decoded.pairingMode);
                assertEquals(
                        Integer.valueOf(
                                26),
                        decoded.phonePairingProtocolVersionMax);
                assertEquals(
                        Integer.valueOf(
                                26),
                        decoded.watchPairingProtocolVersion);
                assertEquals(
                        Integer.valueOf(
                                25),
                        decoded.phonePairingProtocolVersionMin);
                assertTrue(
                        decoded.hasAllVersionMetadata());
                assertTrue(
                        decoded.matchesIos26_6VersionTuple());
                assertFalse(
                        decoded.response());
            } finally {
                BridgeTestBytes.wipe(
                        encoded);
            }
        }

    @Test
        public void ultra2FreshSetupStateVectorsCoverOptionalCheckAndNormal() {
            NanoRegistryClassDCodec.PairingModeRequest check =
                    NanoRegistryClassDCodec.PairingModeRequest
                            .modernIos26_6(
                                    NanoRegistryClassDCodec
                                            .COMPATIBILITY_STATE_CHECK);
            NanoRegistryClassDCodec.PairingModeRequest normal =
                    NanoRegistryClassDCodec.PairingModeRequest
                            .modernIos26_6(
                                    NanoRegistryClassDCodec
                                            .COMPATIBILITY_STATE_NORMAL);
            byte[] checkBytes =
                    NanoRegistryClassDCodec.encode(
                            check);
            byte[] normalBytes =
                    NanoRegistryClassDCodec.encode(
                            normal);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 01 10 1a 18 1a 20 19"),
                        checkBytes);
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 04 10 1a 18 1a 20 19"),
                        normalBytes);
            } finally {
                BridgeTestBytes.wipe(
                        checkBytes);
                BridgeTestBytes.wipe(
                        normalBytes);
            }
        }

    @Test
        public void legacyPairingModeAndGeneratedResponsePreservePresence() {
            NanoRegistryClassDCodec.PairingModeRequest legacy =
                    new NanoRegistryClassDCodec.PairingModeRequest(
                            4,
                            null,
                            null,
                            null);
            byte[] legacyBytes =
                    NanoRegistryClassDCodec.encode(
                            legacy);
            NanoRegistryClassDCodec.PairingModeRequest decodedLegacy =
                    NanoRegistryClassDCodec.decodePairingModeRequest(
                            legacyBytes);
            NanoRegistryClassDCodec.PairingModeResponse response =
                    new NanoRegistryClassDCodec.PairingModeResponse(
                            false);
            byte[] responseBytes =
                    NanoRegistryClassDCodec.encode(
                            response);
            NanoRegistryClassDCodec.PairingModeResponse decodedResponse =
                    NanoRegistryClassDCodec.decodePairingModeResponse(
                            responseBytes);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 04"),
                        legacyBytes);
                assertFalse(
                        decodedLegacy.hasAllVersionMetadata());
                assertNull(
                        decodedLegacy.phonePairingProtocolVersionMax);
                assertNull(
                        decodedLegacy.watchPairingProtocolVersion);
                assertNull(
                        decodedLegacy.phonePairingProtocolVersionMin);

                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 00"),
                        responseBytes);
                assertFalse(
                        decodedResponse.success);
                assertTrue(
                        decodedResponse.response());
            } finally {
                BridgeTestBytes.wipe(
                        legacyBytes);
                BridgeTestBytes.wipe(
                        responseBytes);
            }
        }

    @Test
        public void unpairSchemaRoundTripsAllOptionalFields() {
            NanoRegistryClassDCodec.DeviceWillUnpairRequest request =
                    new NanoRegistryClassDCodec.DeviceWillUnpairRequest(
                            "Apple Watch",
                            true,
                            -1,
                            "abort",
                            false,
                            true);
            byte[] encoded =
                    NanoRegistryClassDCodec.encode(
                            request);
            NanoRegistryClassDCodec.DeviceWillUnpairRequest decoded =
                    NanoRegistryClassDCodec
                            .decodeDeviceWillUnpairRequest(
                                    encoded);
            NanoRegistryClassDCodec.DeviceWillUnpairResponse response =
                    new NanoRegistryClassDCodec.DeviceWillUnpairResponse();
            byte[] responseBytes =
                    NanoRegistryClassDCodec.encode(
                            response);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "0a 0b "
                                        + "41 70 70 6c 65 20 "
                                        + "57 61 74 63 68 "
                                        + "10 01 "
                                        + "18 ff ff ff ff ff ff ff ff ff 01 "
                                        + "22 05 61 62 6f 72 74 "
                                        + "28 00 "
                                        + "30 01"),
                        encoded);
                assertEquals(
                        "Apple Watch",
                        decoded.advertisedName);
                assertEquals(
                        Boolean.TRUE,
                        decoded.shouldObliterate);
                assertEquals(
                        Integer.valueOf(
                                -1),
                        decoded.pairingFailureCode);
                assertEquals(
                        "abort",
                        decoded.abortReason);
                assertEquals(
                        Boolean.FALSE,
                        decoded.shouldBrick);
                assertEquals(
                        Boolean.TRUE,
                        decoded.shouldPreserveEsim);
                assertArrayEquals(
                        new byte[0],
                        responseBytes);
                assertTrue(
                        response.response());
            } finally {
                BridgeTestBytes.wipe(
                        encoded);
                BridgeTestBytes.wipe(
                        responseBytes);
            }
        }

    @Test
        public void pingRequestAndResponseMatchIndependentWireVectors() {
            byte[] requestPayload =
                    BridgeTestBytes.hex(
                            "de ad");
            NanoRegistryClassDCodec.PingRequest request =
                    new NanoRegistryClassDCodec.PingRequest(
                            300,
                            1.5,
                            2,
                            requestPayload);
            byte[] requestBytes =
                    NanoRegistryClassDCodec.encode(
                            request);
            NanoRegistryClassDCodec.PingRequest decodedRequest =
                    NanoRegistryClassDCodec.decodePingRequest(
                            requestBytes);

            byte[] responsePayload =
                    BridgeTestBytes.hex(
                            "ff");
            NanoRegistryClassDCodec.PingResponse response =
                    new NanoRegistryClassDCodec.PingResponse(
                            2.0,
                            responsePayload);
            byte[] responseBytes =
                    NanoRegistryClassDCodec.encode(
                            response);
            NanoRegistryClassDCodec.PingResponse decodedResponse =
                    NanoRegistryClassDCodec.decodePingResponse(
                            responseBytes);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 ac 02 "
                                        + "11 00 00 00 00 00 00 f8 3f "
                                        + "18 02 "
                                        + "22 02 de ad"),
                        requestBytes);
                assertEquals(
                        300,
                        decodedRequest.responseIdsPriority);
                assertEquals(
                        1.5,
                        decodedRequest.timeout,
                        0);
                assertEquals(
                        2,
                        decodedRequest.pingType);
                assertArrayEquals(
                        requestPayload,
                        decodedRequest.payload);

                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "09 00 00 00 00 00 00 00 40 "
                                        + "12 01 ff"),
                        responseBytes);
                assertEquals(
                        2.0,
                        decodedResponse.responseDate,
                        0);
                assertArrayEquals(
                        responsePayload,
                        decodedResponse.payload);
            } finally {
                request.destroy();
                decodedRequest.destroy();
                response.destroy();
                decodedResponse.destroy();
                BridgeTestBytes.wipe(
                        requestPayload);
                BridgeTestBytes.wipe(
                        responsePayload);
                BridgeTestBytes.wipe(
                        requestBytes);
                BridgeTestBytes.wipe(
                        responseBytes);
            }
        }

    @Test
        public void remainingProvenRequestSchemasRoundTrip() {
            NanoRegistryClassDCodec.WatchMigrationCompletionRequest migration =
                    new NanoRegistryClassDCodec
                            .WatchMigrationCompletionRequest(
                            7);
            byte[] migrationBytes =
                    NanoRegistryClassDCodec.encode(
                            migration);
            NanoRegistryClassDCodec.WatchMigrationCompletionRequest
                    decodedMigration =
                    NanoRegistryClassDCodec
                            .decodeWatchMigrationCompletionRequest(
                                    migrationBytes);

            NanoRegistryClassDCodec.RtcMigrationMetricSessionId rtc =
                    new NanoRegistryClassDCodec
                            .RtcMigrationMetricSessionId(
                            "rtc");
            byte[] rtcBytes =
                    NanoRegistryClassDCodec.encode(
                            rtc);
            NanoRegistryClassDCodec.RtcMigrationMetricSessionId decodedRtc =
                    NanoRegistryClassDCodec
                            .decodeRtcMigrationMetricSessionId(
                                    rtcBytes);

            String fixedSessionId =
                    "123e4567-e89b-12d3-a456-426614174000";
            NanoRegistryClassDCodec.PairingSessionId session =
                    new NanoRegistryClassDCodec.PairingSessionId(
                            fixedSessionId);
            byte[] sessionBytes =
                    NanoRegistryClassDCodec.encode(
                            session);
            NanoRegistryClassDCodec.PairingSessionId decodedSession =
                    NanoRegistryClassDCodec.decodePairingSessionId(
                            sessionBytes);

            NanoRegistryClassDCodec.GraduationRequest graduation =
                    new NanoRegistryClassDCodec.GraduationRequest();
            byte[] graduationBytes =
                    NanoRegistryClassDCodec.encode(
                            graduation);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 07"),
                        migrationBytes);
                assertEquals(
                        Integer.valueOf(
                                7),
                        decodedMigration.status);

                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "0a 03 72 74 63"),
                        rtcBytes);
                assertEquals(
                        "rtc",
                        decodedRtc.sessionId);

                assertArrayEquals(
                        concat(
                                BridgeTestBytes.hex(
                                        "0a 24"),
                                fixedSessionId.getBytes(
                                        StandardCharsets.UTF_8)),
                        sessionBytes);
                assertEquals(
                        fixedSessionId,
                        decodedSession.pairingSessionId);

                assertArrayEquals(
                        new byte[0],
                        graduationBytes);
            } finally {
                BridgeTestBytes.wipe(
                        migrationBytes);
                BridgeTestBytes.wipe(
                        rtcBytes);
                BridgeTestBytes.wipe(
                        sessionBytes);
                BridgeTestBytes.wipe(
                        graduationBytes);
            }
        }

    @Test
        public void idsEnvelopePreservesTypeDirectionAndRuntimeFields() {
            NanoRegistryClassDCodec.PairingModeRequest request =
                    NanoRegistryClassDCodec.PairingModeRequest
                            .modernIos26_6(
                                    3);
            IdsSocketPairCodec.ProtobufMessage envelope =
                    NanoRegistryClassDCodec.envelope(
                            9,
                            0x2345,
                            IdsSocketPairCodec.FLAG_HAS_TOPIC,
                            null,
                            "00112233-4455-6677-8899-AABBCCDDEEFF",
                            NanoRegistryClassDCodec.SERVICE,
                            request,
                            null);
            byte[] frame =
                    IdsSocketPairCodec.encodeProtobuf(
                            envelope);
            IdsSocketPairCodec.ProtobufMessage decodedEnvelope =
                    (IdsSocketPairCodec.ProtobufMessage)
                            IdsSocketPairCodec.decode(
                                    frame);
            NanoRegistryClassDCodec.ApplicationMessage decoded =
                    NanoRegistryClassDCodec.decode(
                            decodedEnvelope);
            try {
                assertEquals(
                        9,
                        decodedEnvelope.sequence);
                assertEquals(
                        0x2345,
                        decodedEnvelope.streamId);
                assertEquals(
                        NanoRegistryClassDCodec.SERVICE,
                        decodedEnvelope.topic);
                assertEquals(
                        NanoRegistryClassDCodec.TYPE_PAIRING_MODE,
                        decodedEnvelope.protobufType);
                assertFalse(
                        decodedEnvelope.response);
                assertTrue(
                        decoded instanceof NanoRegistryClassDCodec
                                .PairingModeRequest);
                assertEquals(
                        3,
                        ((NanoRegistryClassDCodec.PairingModeRequest)
                                decoded).pairingMode);
            } finally {
                envelope.destroy();
                decodedEnvelope.destroy();
                BridgeTestBytes.wipe(
                        frame);
            }
        }

    @Test
        public void unsupportedDirectionsAndTypesFailClosed() {
            int[] requestOnlyTypes = {
                    NanoRegistryClassDCodec.TYPE_WATCH_MIGRATION_COMPLETION,
                    NanoRegistryClassDCodec
                            .TYPE_RTC_MIGRATION_METRIC_SESSION_ID,
                    NanoRegistryClassDCodec.TYPE_PAIRING_SESSION_ID,
                    NanoRegistryClassDCodec.TYPE_GRADUATION
            };
            for (int type : requestOnlyTypes) {
                IdsSocketPairCodec.ProtobufMessage envelope =
                        classDProtobufEnvelope(
                                type,
                                true,
                                new byte[0]);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> NanoRegistryClassDCodec.decode(
                                    envelope));
                } finally {
                    envelope.destroy();
                }
            }

            IdsSocketPairCodec.ProtobufMessage unknown =
                    classDProtobufEnvelope(
                            2,
                            false,
                            new byte[0]);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> NanoRegistryClassDCodec.decode(
                                unknown));
            } finally {
                unknown.destroy();
            }
        }

    @Test
        public void malformedPayloadsFailClosedAndUnknownFieldsAreSkipped() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingModeRequest(
                                    new byte[0]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingModeRequest(
                                    BridgeTestBytes.hex(
                                            "08 01 08 02")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingModeRequest(
                                    BridgeTestBytes.hex(
                                            "0a 00")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingModeRequest(
                                    BridgeTestBytes.hex(
                                            "08 06")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingModeResponse(
                                    BridgeTestBytes.hex(
                                            "08 02")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodeDeviceWillUnpairRequest(
                                    new byte[0]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePingRequest(
                                    BridgeTestBytes.hex(
                                            "08 01")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingSessionId(
                                    BridgeTestBytes.hex(
                                            "0a 02 00")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryClassDCodec
                            .decodePairingSessionId(
                                    BridgeTestBytes.hex(
                                            "0a 08 6e 6f 74 2d 75 75 69 64")));

            NanoRegistryClassDCodec.PairingModeRequest withUnknown =
                    NanoRegistryClassDCodec.decodePairingModeRequest(
                            BridgeTestBytes.hex(
                                    "08 05 10 1a 18 1a 20 19 78 01"));
            assertEquals(
                    5,
                    withUnknown.pairingMode);
            assertTrue(
                    withUnknown.matchesIos26_6VersionTuple());

            NanoRegistryClassDCodec.GraduationRequest graduation =
                    NanoRegistryClassDCodec.decodeGraduationRequest(
                            BridgeTestBytes.hex(
                                    "78 01"));
            assertEquals(
                    NanoRegistryClassDCodec.TYPE_GRADUATION,
                    graduation.protobufType());
        }

    @Test
        public void pairingSessionIdRequiresCanonicalCallerSuppliedUuid() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new NanoRegistryClassDCodec.PairingSessionId(
                            "not-a-uuid"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new NanoRegistryClassDCodec.PairingSessionId(
                            ""));

            UUID fixed =
                    UUID.fromString(
                            "123e4567-e89b-12d3-a456-426614174000");
            NanoRegistryClassDCodec.PairingSessionId fromUuid =
                    NanoRegistryClassDCodec.PairingSessionId.fromUuid(
                            fixed);
            assertEquals(
                    fixed.toString(),
                    fromUuid.pairingSessionId);

            NanoRegistryClassDCodec.PairingSessionId absent =
                    new NanoRegistryClassDCodec.PairingSessionId(
                            null);
            byte[] absentBytes =
                    NanoRegistryClassDCodec.encode(
                            absent);
            try {
                assertArrayEquals(
                        new byte[0],
                        absentBytes);
            } finally {
                BridgeTestBytes.wipe(
                        absentBytes);
            }
        }

    private static IdsSocketPairCodec.ProtobufMessage classDProtobufEnvelope(
                int type,
                boolean response,
                byte[] payload) {
            return new IdsSocketPairCodec.ProtobufMessage(
                    1,
                    2,
                    0,
                    response
                            ? "request-id"
                            : null,
                    "00112233-4455-6677-8899-AABBCCDDEEFF",
                    null,
                    type,
                    response,
                    payload,
                    null);
        }

    private static byte[] concat(
                byte[] first,
                byte[] second) {
            byte[] output =
                    Arrays.copyOf(
                            first,
                            first.length + second.length);
            System.arraycopy(
                    second,
                    0,
                    output,
                    first.length,
                    second.length);
            BridgeTestBytes.wipe(
                    first);
            return output;
        }

    // --- NanoRegistryPropertyCodecTest ---

    @Test
        public void fullStringSnapshotMatchesIndependentWireVector() {
            NanoRegistryPropertyCodec.PropertiesChanged message =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            true,
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            "productType",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .string(
                                                            "iPhone18,1"))),
                            1.5);
            byte[] encoded =
                    NanoRegistryPropertyCodec
                            .encodePropertiesChanged(
                                    message);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 01 "
                                        + "12 1b "
                                        + "0a 0b "
                                        + "70 72 6f 64 75 63 74 54 79 70 65 "
                                        + "12 0c "
                                        + "0a 0a "
                                        + "69 50 68 6f 6e 65 31 38 2c 31 "
                                        + "19 00 00 00 00 00 00 f8 3f"),
                        encoded);
                assertTrue(
                        decoded.thisIsAllOfThem);
                assertEquals(
                        1.5,
                        decoded.bornOn,
                        0);
                assertEquals(
                        1,
                        decoded.properties.size());
                assertEquals(
                        "productType",
                        decoded.properties.get(
                                0).name);
                assertEquals(
                        "iPhone18,1",
                        decoded.properties.get(
                                0).value.stringValue);
            } finally {
                message.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(
                        encoded);
            }
        }

    @Test
        public void negativeInt32UsesTenByteProtobufVarint() {
            NanoRegistryPropertyCodec.PropertiesChanged message =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            false,
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            "N",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .number(
                                                            NanoRegistryPropertyCodec
                                                                    .NumberValue
                                                                    .ofInt32(
                                                                            -1,
                                                                            false,
                                                                            true)))),
                            null);
            byte[] encoded =
                    NanoRegistryPropertyCodec.encode(
                            message);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 00 "
                                        + "12 14 "
                                        + "0a 01 4e "
                                        + "12 0f "
                                        + "12 0d "
                                        + "08 ff ff ff ff ff ff ff ff ff 01 "
                                        + "38 01"),
                        encoded);
                NanoRegistryPropertyCodec.NumberValue number =
                        decoded.properties.get(
                                0).value.numberValue;
                assertEquals(
                        Integer.valueOf(
                                -1),
                        number.int32Value);
                assertFalse(
                        number.isUnsigned);
                assertFalse(
                        number.hasIsUnsigned);
                assertTrue(
                        number.isShortOrChar);
                assertTrue(
                        number.hasIsShortOrChar);
            } finally {
                message.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(
                        encoded);
            }
        }

    @Test
        public void allSupportedPropertyShapesRoundTrip() {
            byte[] uuid =
                    sequence(
                            0x10,
                            16);
            byte[] data =
                    BridgeTestBytes.hex(
                            "de ad be ef");
            NanoRegistryPropertyCodec.PropertyValue dictionary =
                    NanoRegistryPropertyCodec.PropertyValue.dictionary(
                            List.of(
                                    new NanoRegistryPropertyCodec
                                            .DictionaryEntry(
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .string(
                                                            "key"),
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .number(
                                                            NanoRegistryPropertyCodec
                                                                    .NumberValue
                                                                    .ofInt64(
                                                                            -1L,
                                                                            true)))));
            NanoRegistryPropertyCodec.PropertiesChanged message =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            true,
                            List.of(
                                    property(
                                            "UUID",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .uuid(
                                                            uuid)),
                                    property(
                                            "Data",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .data(
                                                            data)),
                                    property(
                                            "Size",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .size(
                                                            410,
                                                            502)),
                                    property(
                                            "Array",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .array(
                                                            List.of(
                                                                    NanoRegistryPropertyCodec
                                                                            .PropertyValue
                                                                            .string(
                                                                                    "x"),
                                                                    NanoRegistryPropertyCodec
                                                                            .PropertyValue
                                                                            .number(
                                                                                    NanoRegistryPropertyCodec
                                                                                            .NumberValue
                                                                                            .ofBoolean(
                                                                                                    true))))),
                                    property(
                                            "Set",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .set(
                                                            List.of(
                                                                    NanoRegistryPropertyCodec
                                                                            .PropertyValue
                                                                            .number(
                                                                                    NanoRegistryPropertyCodec
                                                                                            .NumberValue
                                                                                            .ofFloat(
                                                                                                    2.5f))))),
                                    property(
                                            "Dictionary",
                                            dictionary),
                                    property(
                                            "Double",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .number(
                                                            NanoRegistryPropertyCodec
                                                                    .NumberValue
                                                                    .ofDouble(
                                                                            123.25)))),
                            900_000_000.5);
            byte[] encoded =
                    NanoRegistryPropertyCodec.encode(
                            message);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertArrayEquals(
                        uuid,
                        decoded.properties.get(
                                0).value.uuidValue);
                assertArrayEquals(
                        data,
                        decoded.properties.get(
                                1).value.dataValue);
                assertEquals(
                        410,
                        decoded.properties.get(
                                2).value.sizeValue.width,
                        0);
                assertEquals(
                        502,
                        decoded.properties.get(
                                2).value.sizeValue.height,
                        0);
                assertEquals(
                        2,
                        decoded.properties.get(
                                3).value.arrayValues.size());
                assertTrue(
                        decoded.properties.get(
                                3).value.arrayValues.get(
                                        1).numberValue.boolValue);
                assertFalse(
                        decoded.properties.get(
                                3).value.hasIsSet);
                assertTrue(
                        decoded.properties.get(
                                4).value.hasIsSet);
                assertTrue(
                        decoded.properties.get(
                                4).value.isSet);
                NanoRegistryPropertyCodec.PropertyValue dictionaryValue =
                        decoded.properties.get(
                                5).value.arrayValues.get(
                                        0);
                assertEquals(
                        "key",
                        dictionaryValue.dictionaryKey.stringValue);
                assertEquals(
                        Long.valueOf(
                                -1L),
                        dictionaryValue.numberValue.int64Value);
                assertTrue(
                        dictionaryValue.numberValue.isUnsigned);
                assertFalse(
                        decoded.properties.get(
                                5).value.hasIsSet);
                assertFalse(
                        decoded.properties.get(
                                6).value.hasIsDate);
                assertEquals(
                        123.25,
                        decoded.properties.get(
                                6).value.numberValue.doubleValue,
                        0);

                decoded.destroy();
                assertArrayEquals(
                        new byte[16],
                        decoded.properties.get(
                                0).value.uuidValue);
                assertArrayEquals(
                        new byte[4],
                        decoded.properties.get(
                                1).value.dataValue);
            } finally {
                message.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(
                        uuid);
                BridgeTestBytes.wipe(
                        data);
                BridgeTestBytes.wipe(
                        encoded);
            }
        }

    @Test
        public void explicitFalseShortOrCharFlagMeansCharAndStaysOnWire() {
            NanoRegistryPropertyCodec.PropertiesChanged message =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            false,
                            List.of(
                                    property(
                                            "C",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .number(
                                                            NanoRegistryPropertyCodec
                                                                    .NumberValue
                                                                    .ofInt32(
                                                                            65,
                                                                            false,
                                                                            false)))),
                            null);
            byte[] encoded =
                    NanoRegistryPropertyCodec.encode(
                            message);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "08 00 "
                                        + "12 0b "
                                        + "0a 01 43 "
                                        + "12 06 "
                                        + "12 04 "
                                        + "08 41 38 00"),
                        encoded);
                NanoRegistryPropertyCodec.NumberValue number =
                        decoded.properties.get(
                                0).value.numberValue;
                assertEquals(
                        Integer.valueOf(
                                65),
                        number.int32Value);
                assertFalse(
                        number.hasIsUnsigned);
                assertTrue(
                        number.hasIsShortOrChar);
                assertFalse(
                        number.isShortOrChar);
            } finally {
                message.destroy();
                decoded.destroy();
                BridgeTestBytes.wipe(
                        encoded);
            }
        }

    @Test
        public void propertyValueIsNotAProtobufOneof() {
            byte[] payload =
                    BridgeTestBytes.hex(
                            "08 01 "
                                    + "12 0b "
                                    + "0a 01 58 "
                                    + "12 06 "
                                    + "0a 01 61 "
                                    + "22 01 62");
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    payload);
            try {
                NanoRegistryPropertyCodec.PropertyValue value =
                        decoded.properties.get(
                                0).value;
                assertEquals(
                        "a",
                        value.stringValue);
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "62"),
                        value.dataValue);
            } finally {
                decoded.destroy();
                BridgeTestBytes.wipe(
                        payload);
            }
        }

    @Test
        public void emptyRequestAndNullValueResponseHaveExactForms() {
            NanoRegistryPropertyCodec.PropertyRequest request =
                    new NanoRegistryPropertyCodec.PropertyRequest();
            byte[] requestBytes =
                    NanoRegistryPropertyCodec.encode(
                            request);
            NanoRegistryPropertyCodec.PropertyRequest decodedRequest =
                    NanoRegistryPropertyCodec
                            .decodePropertyRequest(
                                    BridgeTestBytes.hex(
                                            "08 01 12 01 00"));
            NanoRegistryPropertyCodec.PropertyResponse response =
                    new NanoRegistryPropertyCodec.PropertyResponse(
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            "IMEI",
                                            null)));
            byte[] responseBytes =
                    NanoRegistryPropertyCodec.encode(
                            response);
            NanoRegistryPropertyCodec.PropertyResponse decodedResponse =
                    NanoRegistryPropertyCodec
                            .decodePropertyResponse(
                                    responseBytes);
            try {
                assertArrayEquals(
                        new byte[0],
                        requestBytes);
                assertEquals(
                        NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST,
                        decodedRequest.protobufType());
                assertArrayEquals(
                        BridgeTestBytes.hex(
                                "0a 06 0a 04 49 4d 45 49"),
                        responseBytes);
                assertEquals(
                        1,
                        decodedResponse.properties.size());
                assertEquals(
                        "IMEI",
                        decodedResponse.properties.get(
                                0).name);
                assertNull(
                        decodedResponse.properties.get(
                                0).value);
            } finally {
                decodedResponse.destroy();
                BridgeTestBytes.wipe(
                        requestBytes);
                BridgeTestBytes.wipe(
                        responseBytes);
            }
        }

    @Test
        public void idsEnvelopePreservesRuntimeFieldsAndClassifiesPayload() {
            NanoRegistryPropertyCodec.PropertiesChanged change =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            true,
                            List.of(),
                            42.0);
            IdsSocketPairCodec.ProtobufMessage envelope =
                    NanoRegistryPropertyCodec.envelope(
                            7,
                            0x2345,
                            IdsSocketPairCodec.FLAG_HAS_TOPIC,
                            null,
                            "00112233-4455-6677-8899-AABBCCDDEEFF",
                            NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                            change,
                            null);
            byte[] frame =
                    IdsSocketPairCodec.encodeProtobuf(
                            envelope);
            IdsSocketPairCodec.ProtobufMessage decodedEnvelope =
                    (IdsSocketPairCodec.ProtobufMessage)
                            IdsSocketPairCodec.decode(
                                    frame);
            NanoRegistryPropertyCodec.ApplicationMessage decoded =
                    NanoRegistryPropertyCodec.decode(
                            decodedEnvelope);
            try {
                assertEquals(
                        7,
                        decodedEnvelope.sequence);
                assertEquals(
                        0x2345,
                        decodedEnvelope.streamId);
                assertEquals(
                        NanoRegistryPropertyCodec.CLASS_C_SERVICE,
                        decodedEnvelope.topic);
                assertEquals(
                        NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED,
                        decodedEnvelope.protobufType);
                assertFalse(
                        decodedEnvelope.response);
                assertTrue(
                        ((NanoRegistryPropertyCodec.PropertiesChanged)
                                decoded).thisIsAllOfThem);

                IdsSocketPairCodec.ProtobufMessage responseEnvelope =
                        NanoRegistryPropertyCodec.envelope(
                                8,
                                0x2345,
                                0,
                                "request-id",
                                "11112222-3333-4444-5555-666677778888",
                                null,
                                new NanoRegistryPropertyCodec
                                        .PropertyResponse(
                                        List.of()),
                                null);
                try {
                    assertEquals(
                            NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST,
                            responseEnvelope.protobufType);
                    assertTrue(
                            responseEnvelope.response);
                    assertTrue(
                            NanoRegistryPropertyCodec.decode(
                                    responseEnvelope)
                                    instanceof NanoRegistryPropertyCodec
                                    .PropertyResponse);
                } finally {
                    responseEnvelope.destroy();
                }
            } finally {
                change.destroy();
                decoded.destroy();
                envelope.destroy();
                decodedEnvelope.destroy();
                BridgeTestBytes.wipe(
                        frame);
            }
        }

    @Test
        public void malformedPayloadsFailClosed() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    BridgeTestBytes.hex(
                                            "08 02")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    BridgeTestBytes.hex(
                                            "08 01 12 04 0a 02 c3 28")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    BridgeTestBytes.hex(
                                            "08 01 "
                                                    + "12 16 "
                                                    + "0a 01 55 "
                                                    + "12 11 "
                                                    + "1a 0f "
                                                    + "00 01 02 03 04 "
                                                    + "05 06 07 08 09 "
                                                    + "0a 0b 0c 0d 0e")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    BridgeTestBytes.hex(
                                            "08 01 "
                                                    + "12 06 "
                                                    + "0a 01 58 "
                                                    + "0a 01 59")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .decodePropertyResponse(
                                    BridgeTestBytes.hex(
                                            "0a 05 0a 04 49 4d")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new NanoRegistryPropertyCodec.Property(
                            "",
                            null));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NanoRegistryPropertyCodec
                            .PropertyValue
                            .uuid(
                                    new byte[15]));
        }

    @Test
        public void envelopeAcceptsType2SnapshotMarkedAsResponse() {
            IdsSocketPairCodec.ProtobufMessage asResponse =
                    propertyProtobufEnvelope(
                            NanoRegistryPropertyCodec.TYPE_PROPERTIES_CHANGED,
                            true,
                            BridgeTestBytes.hex(
                                    "08 01"));
            IdsSocketPairCodec.ProtobufMessage unknown =
                    propertyProtobufEnvelope(
                            99,
                            false,
                            new byte[0]);
            try {
                NanoRegistryPropertyCodec.ApplicationMessage decoded =
                        NanoRegistryPropertyCodec.decode(
                                asResponse);
                try {
                    assertTrue(
                            decoded instanceof NanoRegistryPropertyCodec
                                    .PropertiesChanged);
                    assertTrue(
                            ((NanoRegistryPropertyCodec.PropertiesChanged)
                                    decoded).thisIsAllOfThem);
                } finally {
                    decoded.destroy();
                }
                assertThrows(
                        IllegalArgumentException.class,
                        () -> NanoRegistryPropertyCodec.decode(
                                unknown));
            } finally {
                asResponse.destroy();
                unknown.destroy();
            }
        }

    private static IdsSocketPairCodec.ProtobufMessage propertyProtobufEnvelope(
                int type,
                boolean response,
                byte[] payload) {
            try {
                return new IdsSocketPairCodec.ProtobufMessage(
                        1,
                        1,
                        0,
                        null,
                        "00112233-4455-6677-8899-AABBCCDDEEFF",
                        null,
                        type,
                        response,
                        payload,
                        null);
            } finally {
                BridgeTestBytes.wipe(
                        payload);
            }
        }

    private static NanoRegistryPropertyCodec.Property property(
                String name,
                NanoRegistryPropertyCodec.PropertyValue value) {
            return new NanoRegistryPropertyCodec.Property(
                    name,
                    value);
        }

    private static byte[] sequence(
                int first,
                int length) {
            byte[] output =
                    new byte[length];
            for (int index = 0; index < length; index++) {
                output[index] =
                        (byte) (first + index);
            }
            return output;
        }
}
