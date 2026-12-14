package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class OrdinaryIkeHandshakeTest {

    // --- OrdinaryIkeSaInitTest ---

    @Test
        public void emitsRecoveredOrdinaryRequestWireImage() {
            byte[] spi = sequence(1, 8);
            byte[] nonce = sequence(0x20, 32);
            byte[] publicKey = sequence(0x40, 56);

            byte[] request =
                    OrdinaryIkeSaInit.buildRequest(
                            spi,
                            nonce,
                            publicKey);

            assertEquals(274, request.length);
            assertArrayEquals(spi, Arrays.copyOfRange(request, 0, 8));
            assertArrayEquals(new byte[8], Arrays.copyOfRange(request, 8, 16));
            assertArrayEquals(
                    hex("21 20 22 08 00 00 00 00 00 00 01 12"),
                    Arrays.copyOfRange(request, 16, 28));
            assertArrayEquals(
                    hex("22 00 00 40 "
                            + "00 00 00 3c 01 01 00 06 "
                            + "03 00 00 0c 01 00 00 14 80 0e 01 00 "
                            + "03 00 00 08 01 00 00 1c "
                            + "03 00 00 08 02 00 00 07 "
                            + "03 00 00 08 06 00 00 24 "
                            + "03 00 00 08 04 00 00 20 "
                            + "00 00 00 08 04 00 00 1f"),
                    Arrays.copyOfRange(request, 28, 92));

            OrdinaryIkeSaInit.Request parsed =
                    OrdinaryIkeSaInit.parseRequest(request);
            assertArrayEquals(spi, parsed.initiatorSpi);
            assertArrayEquals(nonce, parsed.nonce);
            assertArrayEquals(publicKey, parsed.x448PublicKey);
        }

    @Test
        public void emitsRecoveredOrdinaryResponseWireImage() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] responderSpi = sequence(9, 8);
            byte[] nonce = sequence(0x30, 32);
            byte[] publicKey = sequence(0x60, 56);

            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            responderSpi,
                            nonce,
                            publicKey);

            assertEquals(266, response.length);
            assertArrayEquals(
                    hex("21 20 22 20 00 00 00 00 00 00 01 0a"),
                    Arrays.copyOfRange(response, 16, 28));
            assertArrayEquals(
                    hex("22 00 00 30 "
                            + "00 00 00 2c 01 01 00 04 "
                            + "03 00 00 0c 01 00 00 14 80 0e 01 00 "
                            + "03 00 00 08 02 00 00 07 "
                            + "03 00 00 08 06 00 00 24 "
                            + "00 00 00 08 04 00 00 20"),
                    Arrays.copyOfRange(response, 28, 76));

            OrdinaryIkeSaInit.Response parsed =
                    OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi);
            assertArrayEquals(responderSpi, parsed.responderSpi);
            assertArrayEquals(nonce, parsed.nonce);
            assertArrayEquals(publicKey, parsed.x448PublicKey);
            assertEquals(
                    OrdinaryIkeSaInit.CAPABILITY_CHILDLESS,
                    parsed.capabilityFlags);
        }

    @Test
        public void classifiesUsePpkWithoutApplyingPairingPpk() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            sequence(9, 8),
                            sequence(0x30, 32),
                            sequence(0x60, 56));

            // The single target-profile optional Notify begins at byte 250;
            // only its public status type changes from Childless to USE_PPK.
            response[256] = 0x40;
            response[257] = 0x33;

            OrdinaryIkeSaInit.Response parsed =
                    OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi);
            assertEquals(
                    OrdinaryIkeSaInit.CAPABILITY_USE_PPK,
                    parsed.capabilityFlags);
            assertFalse((parsed.capabilityFlags
                    & OrdinaryIkeSaInit.CAPABILITY_CHILDLESS) != 0);
            assertTrue((parsed.capabilityFlags
                    & OrdinaryIkeSaInit.CAPABILITY_USE_PPK) != 0);
        }

    @Test
        public void acceptsPhysicalWatchChildlessIkeProtocolId() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            sequence(9, 8),
                            sequence(0x30, 32),
                            sequence(0x60, 56));

            // Physical Watch7,5/watchOS 26.2 marks the otherwise empty
            // CHILDLESS status Notify as IKE-level protocol ID 1.
            response[254] = 1;

            OrdinaryIkeSaInit.Response parsed =
                    OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi);
            assertEquals(
                    OrdinaryIkeSaInit.CAPABILITY_CHILDLESS,
                    parsed.capabilityFlags);
        }

    @Test
        public void rejectsIkeProtocolIdForUsePpk() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            sequence(9, 8),
                            sequence(0x30, 32),
                            sequence(0x60, 56));
            response[254] = 1;
            response[256] = 0x40;
            response[257] = 0x33;

            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi));
            assertTrue(failure.getMessage().contains("index 4"));
            assertTrue(failure.getMessage().contains("actual=0x4033"));
            assertTrue(failure.getMessage().contains("protocolId=1"));
        }

    @Test
        public void rejectsUnknownOptionalNotifyWithSafeMetadata() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            sequence(9, 8),
                            sequence(0x30, 32),
                            sequence(0x60, 56));
            response[256] = 0x7f;
            response[257] = 0x01;

            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi));
            assertTrue(failure.getMessage().contains("index 4"));
            assertTrue(failure.getMessage().contains("actual=0x7F01"));
            assertTrue(failure.getMessage().contains("bodyLength=4"));
            assertTrue(failure.getMessage().contains("data bytes logged=false"));
        }

    @Test
        public void derivesIdenticalKeysForBothPreludeElectedRoles() {
            SecureRandom random = new SecureRandom();
            OrdinaryIkeSaInit.InitiatorState initiator =
                    OrdinaryIkeSaInit.createInitiator(random);
            OrdinaryIkeSaInit.Request request =
                    OrdinaryIkeSaInit.parseRequest(
                            initiator.packet);
            OrdinaryIkeSaInit.ResponderState responder =
                    OrdinaryIkeSaInit.createResponder(
                            random,
                            request);
            OrdinaryIkeSaInit.Response response =
                    OrdinaryIkeSaInit.parseResponse(
                            responder.packet,
                            initiator.initiatorSpi);
            try {
                IkeV2SessionCrypto.IkeSaKeys initiatorKeys =
                        OrdinaryIkeSaInit
                                .deriveInitiatorKeys(
                                        initiator,
                                        response);
                IkeV2SessionCrypto.IkeSaKeys responderKeys =
                        OrdinaryIkeSaInit
                                .deriveResponderKeys(
                                        request,
                                        responder);
                assertArrayEquals(initiatorKeys.skD, responderKeys.skD);
                assertArrayEquals(initiatorKeys.skEi, responderKeys.skEi);
                assertArrayEquals(initiatorKeys.skEr, responderKeys.skEr);
                assertArrayEquals(initiatorKeys.skPi, responderKeys.skPi);
                assertArrayEquals(initiatorKeys.skPr, responderKeys.skPr);
            } finally {
                initiator.destroy();
                responder.destroy();
            }
        }

    @Test
        public void acceptsEndpointDerivedNatDetectionHashes() {
            byte[] initiatorSpi = sequence(1, 8);
            byte[] response =
                    OrdinaryIkeSaInit.buildResponse(
                            initiatorSpi,
                            sequence(9, 8),
                            sequence(0x30, 32),
                            sequence(0x60, 56));

            System.arraycopy(
                    sequence(0x70, 20),
                    0,
                    response,
                    184,
                    20);
            System.arraycopy(
                    sequence(0x90, 20),
                    0,
                    response,
                    212,
                    20);

            OrdinaryIkeSaInit.Response parsed =
                    OrdinaryIkeSaInit.parseResponse(
                            response,
                            initiatorSpi);
            assertArrayEquals(
                    sequence(9, 8),
                    parsed.responderSpi);
        }

    @Test
        public void rejectsProposalNotifyTypeOrHeaderMutation() {
            byte[] request =
                    OrdinaryIkeSaInit.buildRequest(
                            sequence(1, 8),
                            sequence(0x20, 32),
                            sequence(0x40, 56));

            byte[] wrongKem = request.clone();
            wrongKem[75] = 0x25;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeSaInit.parseRequest(
                            wrongKem));

            byte[] wrongNotifyType = request.clone();
            wrongNotifyType[199] = 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeSaInit.parseRequest(
                            wrongNotifyType));

            byte[] wrongFlags = request.clone();
            wrongFlags[19] = 0x20;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OrdinaryIkeSaInit.parseRequest(
                            wrongFlags));
        }

    private static byte[] sequence(
                int first,
                int length) {
            byte[] result = new byte[length];
            for (int index = 0; index < length; index++) {
                result[index] = (byte) (first + index);
            }
            return result;
        }

    private static byte[] hex(String text) {
            String compact = text.replaceAll("\\s+", "");
            byte[] output = new byte[compact.length() / 2];
            for (int index = 0; index < output.length; index++) {
                output[index] = (byte) Integer.parseInt(
                        compact.substring(
                                index * 2,
                                index * 2 + 2),
                        16);
            }
            return output;
        }

    // --- OrdinaryIkeIntermediateTest ---

    @Test
        public void completesExactMlKem768RoundTrip() {
            SecureRandom random = new SecureRandom();
            Fixture fixture = createFixture(random);
            OrdinaryIkeIntermediate.InitiatorRequest request = null;
            OrdinaryIkeIntermediate.ResponderResult responder = null;
            OrdinaryIkeIntermediate.InitiatorResult initiator = null;
            try {
                request =
                        OrdinaryIkeIntermediate
                                .createInitiatorRequest(
                                        random,
                                        fixture.initialKeys);
                assertEquals(
                        OrdinaryIkeIntermediate.PUBLIC_KEY_LENGTH,
                        request.publicKey.length);
                assertEquals(
                        8 + OrdinaryIkeIntermediate.PUBLIC_KEY_LENGTH,
                        request.plaintext.length);
                assertEquals(
                        OrdinaryIkeIntermediate.REQUEST_PACKET_LENGTH,
                        request.packet.length);
                assertEquals(64, request.intAuthI.length);
                assertEquals(
                        OrdinaryIkeIntermediate.REQUEST_CANONICAL_LENGTH,
                        IkeV2SessionCrypto
                                .buildIntermediateIntAuthInput(
                                        fixture.initialKeys.initiatorSpi,
                                        fixture.initialKeys.responderSpi,
                                        false,
                                        IkeV2Codec.PAYLOAD_KE,
                                        0,
                                        request.plaintext)
                                .length);

                responder =
                        OrdinaryIkeIntermediate.respond(
                                random,
                                fixture.initialKeys,
                                request.packet);
                assertEquals(
                        OrdinaryIkeIntermediate.RESPONSE_PACKET_LENGTH,
                        responder.packet.length);
                assertEquals(
                        8 + OrdinaryIkeIntermediate.CIPHERTEXT_LENGTH,
                        responder.plaintext.length);
                assertEquals(
                        OrdinaryIkeIntermediate.RESPONSE_CANONICAL_LENGTH,
                        IkeV2SessionCrypto
                                .buildIntermediateIntAuthInput(
                                        fixture.initialKeys.initiatorSpi,
                                        fixture.initialKeys.responderSpi,
                                        true,
                                        IkeV2Codec.PAYLOAD_KE,
                                        0,
                                        responder.plaintext)
                                .length);

                initiator =
                        OrdinaryIkeIntermediate
                                .completeInitiator(
                                        request,
                                        fixture.initialKeys,
                                        responder.packet);
                assertArrayEquals(
                        request.intAuthI,
                        responder.intAuthI);
                assertArrayEquals(
                        responder.intAuthI,
                        initiator.intAuthI);
                assertArrayEquals(
                        responder.intAuthR,
                        initiator.intAuthR);
                assertArrayEquals(
                        responder.updatedKeys.skD,
                        initiator.updatedKeys.skD);
                assertArrayEquals(
                        responder.updatedKeys.skEi,
                        initiator.updatedKeys.skEi);
                assertArrayEquals(
                        responder.updatedKeys.skEr,
                        initiator.updatedKeys.skEr);
                assertArrayEquals(
                        responder.updatedKeys.skPi,
                        initiator.updatedKeys.skPi);
                assertArrayEquals(
                        responder.updatedKeys.skPr,
                        initiator.updatedKeys.skPr);
            } finally {
                if (initiator != null) {
                    initiator.destroy();
                }
                if (responder != null) {
                    responder.destroy();
                }
                if (request != null) {
                    request.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void rejectsAuthenticatedMutationOrWrongKemMethod() {
            SecureRandom random = new SecureRandom();
            Fixture fixture = createFixture(random);
            OrdinaryIkeIntermediate.InitiatorRequest request =
                    OrdinaryIkeIntermediate
                            .createInitiatorRequest(
                                    random,
                                    fixture.initialKeys);
            try {
                byte[] badTag = request.packet.clone();
                badTag[badTag.length - 1] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeIntermediate.respond(
                                random,
                                fixture.initialKeys,
                                badTag));

                byte[] wrongMethod =
                        OrdinaryIkeIntermediate.buildKePayload(
                                new byte[
                                        OrdinaryIkeIntermediate
                                                .PUBLIC_KEY_LENGTH]);
                wrongMethod[5] = 0x25;
                byte[] wrongMethodPacket =
                        IkeV2SessionCrypto
                                .encryptIntermediatePayload(
                                        random,
                                        fixture.initialKeys.initiatorSpi,
                                        fixture.initialKeys.responderSpi,
                                        fixture.initialKeys.skEi,
                                        false,
                                        wrongMethod,
                                        IkeV2Codec.PAYLOAD_KE,
                                        1280)
                                .get(0);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeIntermediate.respond(
                                random,
                                fixture.initialKeys,
                                wrongMethodPacket));
            } finally {
                request.destroy();
                fixture.destroy();
            }
        }

    private static Fixture createFixture(
                SecureRandom random) {
            OrdinaryIkeSaInit.InitiatorState initiator =
                    OrdinaryIkeSaInit.createInitiator(random);
            OrdinaryIkeSaInit.Request request =
                    OrdinaryIkeSaInit.parseRequest(
                            initiator.packet);
            OrdinaryIkeSaInit.ResponderState responder =
                    OrdinaryIkeSaInit.createResponder(
                            random,
                            request);
            OrdinaryIkeSaInit.Response response =
                    OrdinaryIkeSaInit.parseResponse(
                            responder.packet,
                            initiator.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys initialKeys =
                    OrdinaryIkeSaInit
                            .deriveInitiatorKeys(
                                    initiator,
                                    response);
            return new Fixture(
                    initiator,
                    responder,
                    initialKeys);
        }

    private static final class Fixture {
            final OrdinaryIkeSaInit.InitiatorState initiator;
            final OrdinaryIkeSaInit.ResponderState responder;
            final IkeV2SessionCrypto.IkeSaKeys initialKeys;

            Fixture(
                    OrdinaryIkeSaInit.InitiatorState initiator,
                    OrdinaryIkeSaInit.ResponderState responder,
                    IkeV2SessionCrypto.IkeSaKeys initialKeys) {
                this.initiator = initiator;
                this.responder = responder;
                this.initialKeys = initialKeys;
            }

            void destroy() {
                initialKeys.destroy();
                initiator.destroy();
                responder.destroy();
            }
        }

    // --- OrdinaryIkeAuthTest ---

    @Test
        public void completesExactRoundTripWithAndroidInEitherRole() {
            runRoundTrip(true, true);
            runRoundTrip(false, false);
        }

    @Test
        public void encryptedInitiatorIdentifierNamesRecipientIdentity() {
            SecureRandom random = new SecureRandom();
            AuthFixture fixture = AuthFixture.create(random, true);
            OrdinaryIkeAuth.InitiatorRequest request = null;
            byte[] idBody = null;
            byte[] encryptedIdentifier = null;
            byte[] opened = null;
            byte[] expectedRecipientUuid = null;
            byte[] actualRecipientUuid = null;
            try {
                request = fixture.createRequest(random);
                idBody = Arrays.copyOfRange(
                        request.plaintext,
                        4,
                        4 + AppleIkeEncryptedKeyId
                                .ID_PAYLOAD_BODY_LENGTH);
                encryptedIdentifier =
                        AppleIkeEncryptedKeyId
                                .parseIdPayloadBody(idBody);
                opened = fixture.responderMaterial
                        .openEncryptedIdentity(
                                OrdinaryIkeAuth.DataClass.CLASS_D
                                        .serviceKeyId,
                                fixture.intermediateResult
                                        .updatedKeys.initiatorNonce,
                                fixture.intermediateResult
                                        .updatedKeys.responderNonce,
                                fixture.intermediateResult
                                        .updatedKeys.initiatorSpi,
                                fixture.intermediateResult
                                        .updatedKeys.responderSpi,
                                encryptedIdentifier);
                expectedRecipientUuid =
                        fixture.responderMaterial.identityUuid();
                actualRecipientUuid =
                        AppleIkeEncryptedKeyId
                                .extractAndValidateIdentityUuid(
                                        opened,
                                        expectedRecipientUuid);
                assertArrayEquals(
                        expectedRecipientUuid,
                        actualRecipientUuid);
            } finally {
                wipe(idBody);
                wipe(encryptedIdentifier);
                wipe(opened);
                wipe(expectedRecipientUuid);
                wipe(actualRecipientUuid);
                if (request != null) {
                    request.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void rejectsWrongPreludePeerKeyAndAeadMutation() {
            SecureRandom random = new SecureRandom();
            AuthFixture fixture =
                    AuthFixture.create(
                            random,
                            true);
            OrdinaryIkeAuth.InitiatorRequest request = null;
            OrdinaryIkeAuth.ResponderResult response = null;
            OrdinaryIkeAuth.PeerMaterial wrongPeer = null;
            AppleNetworkRelayPairingMaterial unrelated = null;
            try {
                request = fixture.createRequest(random);

                byte[] mutatedRequest =
                        request.packet.clone();
                mutatedRequest[
                        mutatedRequest.length - 1] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.respond(
                                random,
                                mutatedRequest));

                response =
                        fixture.respond(
                                random,
                                request.packet);
                OrdinaryIkeAuth.InitiatorRequest finalRequest =
                        request;
                OrdinaryIkeAuth.ResponderResult finalResponse =
                        response;
                byte[] wrongPreludeUuid =
                        fixture.responderPreludeUuid.clone();
                wrongPreludeUuid[14] ^= 1;
                byte[] wrongPrelude =
                        NrLinkBluetoothPrelude.encodeFreshModern(
                                wrongPreludeUuid,
                                false,
                                false);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> fixture.authenticate(
                                    finalRequest,
                                    finalResponse.packet,
                                    wrongPrelude,
                                    fixture.responderPeer));
                } finally {
                    wipe(wrongPreludeUuid);
                    wipe(wrongPrelude);
                }

                unrelated =
                        AppleNetworkRelayPairingMaterial
                                .generate(random);
                wrongPeer =
                        peerFrom(unrelated);
                OrdinaryIkeAuth.PeerMaterial finalWrongPeer =
                        wrongPeer;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.authenticate(
                                finalRequest,
                                finalResponse.packet,
                                fixture.responderPrelude,
                                finalWrongPeer));

                byte[] mutatedResponse =
                        response.packet.clone();
                mutatedResponse[
                        mutatedResponse.length - 1] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.authenticate(
                                finalRequest,
                                mutatedResponse,
                                fixture.responderPrelude,
                                fixture.responderPeer));
            } finally {
                if (wrongPeer != null) {
                    wrongPeer.destroy();
                }
                if (unrelated != null) {
                    unrelated.destroy();
                }
                if (response != null) {
                    response.destroy();
                }
                if (request != null) {
                    request.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void keepsClassCServiceAndSigningKeysSeparateFromClassD() {
            SecureRandom random = new SecureRandom();
            AuthFixture fixture =
                    AuthFixture.create(
                            random,
                            true);
            OrdinaryIkeAuth.InitiatorRequest request = null;
            OrdinaryIkeAuth.ResponderResult response = null;
            OrdinaryIkeAuth.InitiatorResult result = null;
            OrdinaryIkeAuth.PeerMaterial classDOnlyPeer = null;
            try {
                request = fixture.createRequest(
                        random,
                        OrdinaryIkeAuth.DataClass.CLASS_C);
                OrdinaryIkeAuth.InitiatorRequest finalRequest =
                        request;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.respond(
                                random,
                                finalRequest.packet,
                                OrdinaryIkeAuth.DataClass.CLASS_D));

                response = fixture.respond(
                        random,
                        request.packet,
                        OrdinaryIkeAuth.DataClass.CLASS_C);
                assertEquals(
                        OrdinaryIkeAuth.REQUEST_PACKET_LENGTH,
                        request.packet.length);
                assertEquals(
                        712,
                        response.packet.length);

                OrdinaryIkeAuth.ResponderResult finalResponse =
                        response;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.authenticate(
                                finalRequest,
                                finalResponse.packet,
                                fixture.responderPrelude,
                                fixture.responderPeer,
                                OrdinaryIkeAuth.DataClass.CLASS_D));

                byte[] identity =
                        fixture.responderMaterial.identityPayload();
                byte[] classD =
                        fixture.responderMaterial
                                .classDPublicKeysPayload();
                try {
                    classDOnlyPeer =
                            OrdinaryIkeAuth.PeerMaterial
                                    .fromPairingPayloads(
                                            identity,
                                            classD);
                } finally {
                    wipe(identity);
                    wipe(classD);
                }
                OrdinaryIkeAuth.PeerMaterial finalClassDOnlyPeer =
                        classDOnlyPeer;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> fixture.authenticate(
                                finalRequest,
                                finalResponse.packet,
                                fixture.responderPrelude,
                                finalClassDOnlyPeer,
                                OrdinaryIkeAuth.DataClass.CLASS_C));

                result = fixture.authenticate(
                        request,
                        response.packet,
                        fixture.responderPrelude,
                        fixture.responderPeer,
                        OrdinaryIkeAuth.DataClass.CLASS_C);
                assertAddressesEqual(
                        fixture.addresses,
                        result.addresses);
            } finally {
                if (classDOnlyPeer != null) {
                    classDOnlyPeer.destroy();
                }
                if (result != null) {
                    result.destroy();
                }
                if (response != null) {
                    response.destroy();
                }
                if (request != null) {
                    request.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void acceptsWatchOs27ResponderMetadataFlagsAndRejectsShortFlags() {
            SecureRandom random = new SecureRandom();
            AuthFixture fixture = AuthFixture.create(random, true);
            try {
                // Live Watch8,2 / watchOS 27.2.0 responder metadata:
                // ver=24, devType=2, unlock=0x80, flags=[2, 0, 0, 0, 0, 0, 0, 0], wifi=1.
                List<OrdinaryIkeAuthWireCodec.TypedBody> validBodies = new ArrayList<>();
                OrdinaryIkeAuthWireCodec.addPrivateResponderBodies(validBodies, fixture.profile);
                validBodies.set(5, new OrdinaryIkeAuthWireCodec.TypedBody(
                        IkeV2Codec.PAYLOAD_NOTIFY,
                        OrdinaryIkeAuthWireCodec.notifyBody(
                                OrdinaryIkeAuth.NOTIFY_LOCAL_FLAGS,
                                new byte[]{2, 0, 0, 0, 0, 0, 0, 0})));
                byte[] encoded = OrdinaryIkeAuthWireCodec.encodePayloadChain(validBodies);
                List<OrdinaryIkeAuthWireCodec.Payload> parsed =
                        OrdinaryIkeAuthWireCodec.parsePayloadChain(IkeV2Codec.PAYLOAD_NOTIFY, encoded);
                OrdinaryIkeAuthWireCodec.ParsedPrivateBatch batch =
                        OrdinaryIkeAuthWireCodec.parsePrivateBatch(parsed, fixture.responderPrelude);
                try {
                    assertEquals(2, batch.metadata.deviceType);
                    assertTrue(batch.metadata.keysAfterFirstUnlock);
                    assertTrue(batch.metadata.alwaysOnWifi);
                    assertAddressesEqual(fixture.addresses, batch.addresses);
                } finally {
                    batch.addresses.destroy();
                    batch.metadata.destroy();
                    for (OrdinaryIkeAuthWireCodec.Payload payload : parsed) {
                        payload.destroy();
                    }
                    wipe(encoded);
                }

                List<OrdinaryIkeAuthWireCodec.TypedBody> shortFlagsBodies = new ArrayList<>();
                OrdinaryIkeAuthWireCodec.addPrivateResponderBodies(shortFlagsBodies, fixture.profile);
                shortFlagsBodies.set(5, new OrdinaryIkeAuthWireCodec.TypedBody(
                        IkeV2Codec.PAYLOAD_NOTIFY,
                        OrdinaryIkeAuthWireCodec.notifyBody(
                                OrdinaryIkeAuth.NOTIFY_LOCAL_FLAGS,
                                new byte[7])));
                byte[] badEncoded = OrdinaryIkeAuthWireCodec.encodePayloadChain(shortFlagsBodies);
                List<OrdinaryIkeAuthWireCodec.Payload> badParsed =
                        OrdinaryIkeAuthWireCodec.parsePayloadChain(IkeV2Codec.PAYLOAD_NOTIFY, badEncoded);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeAuthWireCodec.parsePrivateBatch(badParsed, fixture.responderPrelude));
                } finally {
                    for (OrdinaryIkeAuthWireCodec.Payload payload : badParsed) {
                        payload.destroy();
                    }
                    wipe(badEncoded);
                }
            } finally {
                fixture.destroy();
            }
        }

    private static void runRoundTrip(
                boolean androidIsInitiator,
                boolean exactUltraLengthFixture) {
            SecureRandom random = new SecureRandom();
            AuthFixture fixture =
                    AuthFixture.create(
                            random,
                            exactUltraLengthFixture);
            OrdinaryIkeAuth.InitiatorRequest request = null;
            OrdinaryIkeAuth.ResponderResult response = null;
            OrdinaryIkeAuth.InitiatorResult result = null;
            try {
                byte[] androidUuid = androidIsInitiator
                        ? fixture.initiatorPreludeUuid
                        : fixture.responderPreludeUuid;
                byte[] watchUuid = androidIsInitiator
                        ? fixture.responderPreludeUuid
                        : fixture.initiatorPreludeUuid;
                assertEquals(
                        androidIsInitiator
                                ? NrLinkBluetoothPrelude.LocalRole.INITIATOR
                                : NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        NrLinkBluetoothPrelude.electLocalRole(
                                androidUuid,
                                watchUuid));

                request = fixture.createRequest(random);
                assertEquals(
                        OrdinaryIkeAuth.REQUEST_INNER_LENGTH,
                        request.plaintext.length);
                assertEquals(
                        OrdinaryIkeAuth.REQUEST_PACKET_LENGTH,
                        request.packet.length);
                assertEquals(
                        IkeV2SessionCrypto.PAYLOAD_SK,
                        request.packet[16] & 0xff);
                assertEquals(
                        IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                        request.packet[18] & 0xff);
                assertEquals(
                        IkeV2Codec.IKE_FLAG_INITIATOR,
                        request.packet[19] & 0xff);
                assertEquals(
                        OrdinaryIkeAuth.MESSAGE_ID,
                        be32(request.packet, 20));

                response =
                        fixture.respond(
                                random,
                                request.packet);
                String payloadStructure =
                        OrdinaryIkeAuth
                                .describeResponderPayloadStructure(
                                        response.plaintext);
                assertTrue(payloadStructure.contains(
                        exactUltraLengthFixture
                                ? "count=24"
                                : "count=23"));
                assertTrue(payloadStructure.contains(
                        "payloadTypes=[0x29,0x24,0x27,0x2F"));
                assertTrue(payloadStructure.contains("type=0xBDDA"));
                assertEquals(
                        exactUltraLengthFixture,
                        payloadStructure.contains("type=0xBDDF"));
                assertTrue(payloadStructure.contains(
                        "bodies logged=false"));
                assertArrayEquals(
                        request.initiatorChildSpi,
                        response.initiatorChildSpi);
                assertEquals(
                        IkeV2Codec.IKE_FLAG_RESPONSE,
                        response.packet[19] & 0xff);
                if (exactUltraLengthFixture) {
                    assertEquals(
                            655,
                            response.plaintext.length);
                    assertEquals(
                            712,
                            response.packet.length);
                }

                result =
                        fixture.authenticate(
                                request,
                                response.packet,
                                fixture.responderPrelude,
                                fixture.responderPeer);
                assertArrayEquals(
                        request.initiatorChildSpi,
                        result.initiatorChildSpi);
                assertArrayEquals(
                        response.responderChildSpi,
                        result.responderChildSpi);
                assertEquals(
                        exactUltraLengthFixture ? 2 : 1,
                        result.metadata.deviceType);
                assertFalse(
                        result.metadata.deviceName.isEmpty());

                assertAddressesEqual(
                        fixture.addresses,
                        result.addresses);
            } finally {
                if (result != null) {
                    result.destroy();
                }
                if (response != null) {
                    response.destroy();
                }
                if (request != null) {
                    request.destroy();
                }
                fixture.destroy();
            }
        }

    private static void assertAddressesEqual(
                AppleNetworkRelayInnerAddresses expected,
                AppleNetworkRelayInnerAddresses actual) {
            byte[] expectedInitiatorD =
                    expected.initiatorClassD();
            byte[] expectedResponderD =
                    expected.responderClassD();
            byte[] expectedInitiatorC =
                    expected.initiatorClassC();
            byte[] expectedResponderC =
                    expected.responderClassC();
            byte[] actualInitiatorD =
                    actual.initiatorClassD();
            byte[] actualResponderD =
                    actual.responderClassD();
            byte[] actualInitiatorC =
                    actual.initiatorClassC();
            byte[] actualResponderC =
                    actual.responderClassC();
            try {
                assertArrayEquals(
                        expectedInitiatorD,
                        actualInitiatorD);
                assertArrayEquals(
                        expectedResponderD,
                        actualResponderD);
                assertArrayEquals(
                        expectedInitiatorC,
                        actualInitiatorC);
                assertArrayEquals(
                        expectedResponderC,
                        actualResponderC);
            } finally {
                wipe(expectedInitiatorD);
                wipe(expectedResponderD);
                wipe(expectedInitiatorC);
                wipe(expectedResponderC);
                wipe(actualInitiatorD);
                wipe(actualResponderD);
                wipe(actualInitiatorC);
                wipe(actualResponderC);
            }
        }

    private static OrdinaryIkeAuth.PeerMaterial peerFrom(
                AppleNetworkRelayPairingMaterial material) {
            byte[] identity = material.identityPayload();
            byte[] classD =
                    material.classDPublicKeysPayload();
            byte[] classC =
                    material.classCPublicKeysPayload();
            try {
                return OrdinaryIkeAuth.PeerMaterial
                        .fromPairingPayloads(
                                identity,
                                classD,
                                classC);
            } finally {
                wipe(identity);
                wipe(classD);
                wipe(classC);
            }
        }

    private static int be32(
                byte[] value,
                int offset) {
            return ((value[offset] & 0xff) << 24)
                    | ((value[offset + 1] & 0xff) << 16)
                    | ((value[offset + 2] & 0xff) << 8)
                    | (value[offset + 3] & 0xff);
        }

    private static void wipe(
                byte[] value) {
            if (value != null) {
                Arrays.fill(value, (byte) 0);
            }
        }

    private static final class AuthFixture {
            final OrdinaryIkeSaInit.InitiatorState saInitiator;
            final OrdinaryIkeSaInit.ResponderState saResponder;
            final IkeV2SessionCrypto.IkeSaKeys initialInitiatorKeys;
            final IkeV2SessionCrypto.IkeSaKeys initialResponderKeys;
            final OrdinaryIkeIntermediate.InitiatorRequest
                    intermediateRequest;
            final OrdinaryIkeIntermediate.ResponderResult
                    intermediateResponse;
            final OrdinaryIkeIntermediate.InitiatorResult
                    intermediateResult;
            final AppleNetworkRelayPairingMaterial initiatorMaterial;
            final AppleNetworkRelayPairingMaterial responderMaterial;
            final OrdinaryIkeAuth.PeerMaterial initiatorPeer;
            final OrdinaryIkeAuth.PeerMaterial responderPeer;
            final AppleNetworkRelayInnerAddresses addresses;
            final OrdinaryIkeAuth.ResponderProfile profile;
            final byte[] initiatorPreludeUuid;
            final byte[] responderPreludeUuid;
            final byte[] responderPrelude;

            private AuthFixture(
                    OrdinaryIkeSaInit.InitiatorState saInitiator,
                    OrdinaryIkeSaInit.ResponderState saResponder,
                    IkeV2SessionCrypto.IkeSaKeys initialInitiatorKeys,
                    IkeV2SessionCrypto.IkeSaKeys initialResponderKeys,
                    OrdinaryIkeIntermediate.InitiatorRequest
                            intermediateRequest,
                    OrdinaryIkeIntermediate.ResponderResult
                            intermediateResponse,
                    OrdinaryIkeIntermediate.InitiatorResult
                            intermediateResult,
                    AppleNetworkRelayPairingMaterial initiatorMaterial,
                    AppleNetworkRelayPairingMaterial responderMaterial,
                    OrdinaryIkeAuth.PeerMaterial initiatorPeer,
                    OrdinaryIkeAuth.PeerMaterial responderPeer,
                    AppleNetworkRelayInnerAddresses addresses,
                    OrdinaryIkeAuth.ResponderProfile profile,
                    byte[] initiatorPreludeUuid,
                    byte[] responderPreludeUuid,
                    byte[] responderPrelude) {
                this.saInitiator = saInitiator;
                this.saResponder = saResponder;
                this.initialInitiatorKeys =
                        initialInitiatorKeys;
                this.initialResponderKeys =
                        initialResponderKeys;
                this.intermediateRequest =
                        intermediateRequest;
                this.intermediateResponse =
                        intermediateResponse;
                this.intermediateResult =
                        intermediateResult;
                this.initiatorMaterial =
                        initiatorMaterial;
                this.responderMaterial =
                        responderMaterial;
                this.initiatorPeer = initiatorPeer;
                this.responderPeer = responderPeer;
                this.addresses = addresses;
                this.profile = profile;
                this.initiatorPreludeUuid =
                        initiatorPreludeUuid.clone();
                this.responderPreludeUuid =
                        responderPreludeUuid.clone();
                this.responderPrelude =
                        responderPrelude.clone();
            }

            static AuthFixture create(
                    SecureRandom random,
                    boolean ultraResponder) {
                OrdinaryIkeSaInit.InitiatorState saInitiator =
                        OrdinaryIkeSaInit.createInitiator(
                                random);
                OrdinaryIkeSaInit.Request parsedRequest =
                        OrdinaryIkeSaInit.parseRequest(
                                saInitiator.packet);
                OrdinaryIkeSaInit.ResponderState saResponder =
                        OrdinaryIkeSaInit.createResponder(
                                random,
                                parsedRequest);
                OrdinaryIkeSaInit.Response parsedResponse =
                        OrdinaryIkeSaInit.parseResponse(
                                saResponder.packet,
                                saInitiator.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys initiatorInitial =
                        OrdinaryIkeSaInit.deriveInitiatorKeys(
                                saInitiator,
                                parsedResponse);
                IkeV2SessionCrypto.IkeSaKeys responderInitial =
                        OrdinaryIkeSaInit.deriveResponderKeys(
                                parsedRequest,
                                saResponder);
                assertArrayEquals(
                        initiatorInitial.skD,
                        responderInitial.skD);

                OrdinaryIkeIntermediate.InitiatorRequest
                        intermediateRequest =
                        OrdinaryIkeIntermediate
                                .createInitiatorRequest(
                                        random,
                                        initiatorInitial);
                OrdinaryIkeIntermediate.ResponderResult
                        intermediateResponse =
                        OrdinaryIkeIntermediate.respond(
                                random,
                                responderInitial,
                                intermediateRequest.packet);
                OrdinaryIkeIntermediate.InitiatorResult
                        intermediateResult =
                        OrdinaryIkeIntermediate
                                .completeInitiator(
                                        intermediateRequest,
                                        initiatorInitial,
                                        intermediateResponse.packet);

                AppleNetworkRelayPairingMaterial initiatorMaterial =
                        AppleNetworkRelayPairingMaterial
                                .generate(random);
                AppleNetworkRelayPairingMaterial responderMaterial =
                        AppleNetworkRelayPairingMaterial
                                .generate(random);
                OrdinaryIkeAuth.PeerMaterial initiatorPeer =
                        peerFrom(initiatorMaterial);
                OrdinaryIkeAuth.PeerMaterial responderPeer =
                        peerFrom(responderMaterial);
                AppleNetworkRelayInnerAddresses addresses =
                        AppleNetworkRelayInnerAddresses
                                .generate(random);
                byte[] initiatorUuid = new byte[16];
                byte[] responderUuid = new byte[16];
                initiatorUuid[15] = 1;
                responderUuid[15] = 2;
                byte[] responderPrelude =
                        NrLinkBluetoothPrelude.encodeFreshModern(
                                responderUuid,
                                false,
                                false);
                OrdinaryIkeAuth.ResponderProfile profile =
                        new OrdinaryIkeAuth.ResponderProfile(
                                addresses,
                                responderPrelude,
                                ultraResponder
                                        ? "Apple Watch"
                                        : "OnePlus 13",
                                ultraResponder
                                        ? "23U67x"
                                        : "CPH2655",
                                ultraResponder
                                        ? "12345678-1234-1234-1234-123456789012"
                                        : null,
                                ultraResponder ? 2 : 1,
                                true,
                                true);
                return new AuthFixture(
                        saInitiator,
                        saResponder,
                        initiatorInitial,
                        responderInitial,
                        intermediateRequest,
                        intermediateResponse,
                        intermediateResult,
                        initiatorMaterial,
                        responderMaterial,
                        initiatorPeer,
                        responderPeer,
                        addresses,
                        profile,
                        initiatorUuid,
                        responderUuid,
                        responderPrelude);
            }

            OrdinaryIkeAuth.InitiatorRequest createRequest(
                    SecureRandom random) {
                return createRequest(
                        random,
                        OrdinaryIkeAuth.DataClass.CLASS_D);
            }

            OrdinaryIkeAuth.InitiatorRequest createRequest(
                    SecureRandom random,
                    OrdinaryIkeAuth.DataClass dataClass) {
                return OrdinaryIkeAuth.createInitiatorRequest(
                        dataClass,
                        random,
                        initiatorMaterial,
                        responderPeer,
                        saInitiator.packet,
                        intermediateResult.updatedKeys,
                        intermediateRequest.intAuthI,
                        intermediateResult.intAuthR);
            }

            OrdinaryIkeAuth.ResponderResult respond(
                    SecureRandom random,
                    byte[] requestPacket) {
                return respond(
                        random,
                        requestPacket,
                        OrdinaryIkeAuth.DataClass.CLASS_D);
            }

            OrdinaryIkeAuth.ResponderResult respond(
                    SecureRandom random,
                    byte[] requestPacket,
                    OrdinaryIkeAuth.DataClass dataClass) {
                return OrdinaryIkeAuth
                        .authenticateAndRespond(
                                dataClass,
                                random,
                                responderMaterial,
                                initiatorPeer,
                                profile,
                                saInitiator.packet,
                                saResponder.packet,
                                intermediateResponse.updatedKeys,
                                intermediateResponse.intAuthI,
                                intermediateResponse.intAuthR,
                                requestPacket);
            }

            OrdinaryIkeAuth.InitiatorResult authenticate(
                    OrdinaryIkeAuth.InitiatorRequest request,
                    byte[] responsePacket,
                    byte[] expectedPrelude,
                    OrdinaryIkeAuth.PeerMaterial peer) {
                return authenticate(
                        request,
                        responsePacket,
                        expectedPrelude,
                        peer,
                        OrdinaryIkeAuth.DataClass.CLASS_D);
            }

            OrdinaryIkeAuth.InitiatorResult authenticate(
                    OrdinaryIkeAuth.InitiatorRequest request,
                    byte[] responsePacket,
                    byte[] expectedPrelude,
                    OrdinaryIkeAuth.PeerMaterial peer,
                    OrdinaryIkeAuth.DataClass dataClass) {
                return OrdinaryIkeAuth.authenticateResponder(
                        dataClass,
                        initiatorMaterial,
                        peer,
                        expectedPrelude,
                        saInitiator.packet,
                        saResponder.packet,
                        intermediateResult.updatedKeys,
                        intermediateRequest.intAuthI,
                        intermediateResult.intAuthR,
                        request,
                        responsePacket);
            }

            void destroy() {
                wipe(initiatorPreludeUuid);
                wipe(responderPreludeUuid);
                wipe(responderPrelude);
                profile.destroy();
                addresses.destroy();
                initiatorPeer.destroy();
                responderPeer.destroy();
                initiatorMaterial.destroy();
                responderMaterial.destroy();
                intermediateResult.destroy();
                intermediateResponse.destroy();
                intermediateRequest.destroy();
                initialInitiatorKeys.destroy();
                initialResponderKeys.destroy();
                saInitiator.destroy();
                saResponder.destroy();
            }
        }
}
