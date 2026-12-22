package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;

/**
 * Exact first ordinary Class-D/Class-C IKE_AUTH exchange used by watchOS 26.6.
 *
 * <p>The NRLinkBluetooth prelude elects the IKE role for every pipe. This
 * codec is therefore endpoint-neutral: Android can create the initiator
 * request or authenticate one from the Watch, and can likewise create or
 * authenticate the responder reply. Long-lived identity and data-class
 * private keys stay inside {@link AppleNetworkRelayPairingMaterial}.</p>
 */
final class OrdinaryIkeAuth {
    static final String CLASS_D_SERVICE_KEY_ID =
            "com.apple.networkrelay.companionlink.classD";
    static final String CLASS_C_SERVICE_KEY_ID =
            "com.apple.networkrelay.companionlink.classC";
    static final String CLASS_A_SERVICE_KEY_ID =
            "com.apple.networkrelay.companionlink.classA";
    private static final byte[] CLASS_A_SERVICE_KEY_ID_BYTES =
            CLASS_A_SERVICE_KEY_ID.getBytes(StandardCharsets.UTF_8);

    enum DataClass {
        CLASS_D(CLASS_D_SERVICE_KEY_ID),
        CLASS_C(CLASS_C_SERVICE_KEY_ID),
        CLASS_A(CLASS_A_SERVICE_KEY_ID);

        final String serviceKeyId;
        final byte[] serviceKeyIdBytes;

        DataClass(
                String serviceKeyId) {
            this.serviceKeyId = serviceKeyId;
            this.serviceKeyIdBytes =
                    serviceKeyId.getBytes(
                            StandardCharsets.UTF_8);
        }
    }

    static final int MESSAGE_ID = 2;
    static final int MAXIMUM_PACKET_SIZE = 1280;
    static final int REQUEST_INNER_LENGTH = 543;
    static final int REQUEST_PACKET_LENGTH = 600;

    static final int PAYLOAD_ID_INITIATOR = 35;
    static final int PAYLOAD_ID_RESPONDER = 36;
    static final int PAYLOAD_AUTH = 39;
    static final int PAYLOAD_TRAFFIC_SELECTOR_INITIATOR = 44;
    static final int PAYLOAD_TRAFFIC_SELECTOR_RESPONDER = 45;
    static final int PAYLOAD_CONFIGURATION = 47;

    static final int NOTIFY_INITIAL_CONTACT = 0x4000;
    static final int NOTIFY_USE_TRANSPORT_MODE = 0x4007;
    static final int NOTIFY_ESP_TFC_PADDING_NOT_SUPPORTED = 0x400a;
    static final int NOTIFY_NON_FIRST_FRAGMENTS_ALSO = 0x400b;
    static final int NOTIFY_SEQUENCE_PER_TRAFFIC_CLASS = 0xc350;
    static final int NOTIFY_SUSPEND_WHEN_READY = 0xc6d5;

    static final int NOTIFY_TERMINUS_VERSION = 0xbdda;
    static final int NOTIFY_DEVICE_NAME = 0xbddb;
    static final int NOTIFY_BUILD_VERSION = 0xbddc;
    static final int NOTIFY_LOCAL_FLAGS = 0xbddd;
    static final int NOTIFY_DEVICE_TYPE = 0xbdde;
    static final int NOTIFY_IDS_DEVICE_ID = 0xbddf;
    static final int NOTIFY_KEYS_AFTER_FIRST_UNLOCK = 0xbe3d;
    static final int NOTIFY_LOCAL_PRELUDE = 0xbdd9;

    static final int CURRENT_TERMINUS_VERSION = 24;
    /**
     * First Terminus inner-link version where iOS {@code terminusd} switches
     * Ed25519 {@code AUTH} from Apple's 5-byte non-standard AlgorithmIdentifier
     * ({@code initWithNonStandardDigitalSignature:3}) to RFC 7427/8420
     * ({@code initWithDigitalSignature:3}).
     */
    static final int STANDARD_ED25519_MIN_TERMINUS_VERSION = 20;
    static final int NOTIFY_ALWAYS_ON_WIFI = 0xc8c9;
    static final int CONFIG_ATTRIBUTE_INITIATOR_IPV6 = 0x6566;
    static final int CONFIG_ATTRIBUTE_RESPONDER_IPV6 = 0x6567;
    static final int CHILD_SPI_LENGTH = 4;
    static final int INTERMEDIATE_AUTH_LENGTH = 64;

    static final byte[] TRAFFIC_SELECTORS_BODY =
            new byte[]{
                    0x02, 0x00, 0x00, 0x00,
                    0x08, 0x00, 0x00, 0x28,
                    0x00, 0x00, (byte) 0xff, (byte) 0xff,
                    0x00, 0x00, 0x00, 0x00,
                    0x00, 0x00, 0x00, 0x00,
                    0x00, 0x00, 0x00, 0x00,
                    0x00, 0x00, 0x00, 0x00,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff,
                    0x07, 0x00, 0x00, 0x10,
                    0x00, 0x00, (byte) 0xff, (byte) 0xff,
                    0x00, 0x00, 0x00, 0x00,
                    (byte) 0xff, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff
            };

    private OrdinaryIkeAuth() {
    }

    static InitiatorRequest createInitiatorRequest(
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] initiatorSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth) {
        return createInitiatorRequest(
                DataClass.CLASS_D,
                random,
                localMaterial,
                peerMaterial,
                initiatorSaInitPacket,
                keys,
                initiatorIntAuth,
                responderIntAuth);
    }

    static InitiatorRequest createInitiatorRequest(
            DataClass dataClass,
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] initiatorSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth) {
        if (dataClass == DataClass.CLASS_A) {
            throw new IllegalArgumentException(
                    "Modern ordinary IKE_AUTH does not support Class A");
        }
        OrdinaryIkeAuthWireCodec.requireCommonState(
                dataClass,
                random,
                localMaterial,
                peerMaterial,
                keys,
                initiatorIntAuth,
                responderIntAuth);
        OrdinaryIkeAuthWireCodec.validateInitiatorSaInit(
                initiatorSaInitPacket,
                keys);

        byte[] identityUuid = null;
        byte[] identifierPlaintext = null;
        byte[] encryptedIdentifier = null;
        byte[] idiBody = null;
        byte[] signedOctets = null;
        byte[] signature = null;
        byte[] authBody = null;
        byte[] childSpi = null;
        byte[] plaintext = null;
        try {
            // The encrypted Key ID names the recipient's local identity.
            // terminusd stores that UUID from the peer C4AF payload and the
            // recipient uses it to select its local pairing record after
            // HPKE open. It is not the sender's identity UUID.
            identityUuid = peerMaterial.identityUuid();
            identifierPlaintext =
                    AppleIkeEncryptedKeyId.createPlaintext(
                            identityUuid,
                            random);
            encryptedIdentifier =
                    AppleIkeEncryptedKeyId.seal(
                            peerMaterial.identityPublicX25519,
                            dataClass.serviceKeyId,
                            keys.initiatorNonce,
                            keys.responderNonce,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            identifierPlaintext,
                            random);
            idiBody =
                    AppleIkeEncryptedKeyId.buildIdPayloadBody(
                            encryptedIdentifier);
            signedOctets =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            initiatorSaInitPacket,
                            keys.responderNonce,
                            keys.skPi,
                            idiBody,
                            initiatorIntAuth,
                            responderIntAuth,
                            MESSAGE_ID);
            signature = OrdinaryIkeAuthWireCodec.sign(
                    localMaterial,
                    dataClass,
                    signedOctets);
            authBody =
                    AppleIkeEd25519Auth.buildAuthBody(
                            signature);
            childSpi = OrdinaryIkeAuthWireCodec.randomNonzeroChildSpi(random);
            plaintext =
                    OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                            idiBody,
                            authBody,
                            childSpi,
                            dataClass);
            if (plaintext.length != REQUEST_INNER_LENGTH) {
                throw new IllegalStateException(
                        "Ordinary IKE_AUTH request inner length is "
                                + plaintext.length
                                + ", expected "
                                + REQUEST_INNER_LENGTH);
            }
            List<byte[]> packets =
                    IkeV2SessionCrypto.encryptProtectedPayload(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEi,
                            false,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                            MESSAGE_ID,
                            plaintext,
                            PAYLOAD_ID_INITIATOR,
                            MAXIMUM_PACKET_SIZE);
            if (packets.size() != 1
                    || packets.get(0).length
                    != REQUEST_PACKET_LENGTH) {
                throw new IllegalStateException(
                        "Ordinary IKE_AUTH request unexpectedly "
                                + "fragmented or changed length");
            }
            return new InitiatorRequest(
                    packets.get(0),
                    plaintext,
                    childSpi);
        } finally {
            OrdinaryIkeAuthWireCodec.wipe(identityUuid);
            OrdinaryIkeAuthWireCodec.wipe(identifierPlaintext);
            OrdinaryIkeAuthWireCodec.wipe(encryptedIdentifier);
            OrdinaryIkeAuthWireCodec.wipe(idiBody);
            OrdinaryIkeAuthWireCodec.wipe(signedOctets);
            OrdinaryIkeAuthWireCodec.wipe(signature);
            OrdinaryIkeAuthWireCodec.wipe(authBody);
            OrdinaryIkeAuthWireCodec.wipe(childSpi);
            OrdinaryIkeAuthWireCodec.wipe(plaintext);
        }
    }

    static ResponderResult authenticateAndRespond(
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            ResponderProfile profile,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            byte[] requestPacket) {
        return authenticateAndRespond(
                DataClass.CLASS_D,
                random,
                localMaterial,
                peerMaterial,
                profile,
                initiatorSaInitPacket,
                responderSaInitPacket,
                keys,
                initiatorIntAuth,
                responderIntAuth,
                requestPacket);
    }

    static ResponderResult authenticateAndRespond(
            DataClass dataClass,
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            ResponderProfile profile,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            byte[] requestPacket) {
        if (dataClass == DataClass.CLASS_A) {
            throw new IllegalArgumentException(
                    "Modern ordinary IKE_AUTH does not support Class A");
        }
        OrdinaryIkeAuthWireCodec.requireCommonState(
                dataClass,
                random,
                localMaterial,
                peerMaterial,
                keys,
                initiatorIntAuth,
                responderIntAuth);
        if (!peerMaterial.hasIdentity()) {
            throw new IllegalArgumentException(
                    "Ordinary peer identity is required");
        }
        if (profile == null) {
            throw new IllegalArgumentException(
                    "Ordinary responder profile is required");
        }
        OrdinaryIkeAuthWireCodec.validateSaInitTranscript(
                initiatorSaInitPacket,
                responderSaInitPacket,
                keys);

        ParsedRequest request =
                parseAndAuthenticateRequest(
                        dataClass,
                        localMaterial,
                        peerMaterial,
                        initiatorSaInitPacket,
                        keys,
                        initiatorIntAuth,
                        responderIntAuth,
                        requestPacket);
        byte[] responderChildSpi = null;
        byte[] idrBody = null;
        byte[] signedOctets = null;
        byte[] signature = null;
        byte[] authBody = null;
        byte[] plaintext = null;
        try {
            responderChildSpi =
                    OrdinaryIkeAuthWireCodec.randomNonzeroChildSpi(random);
            idrBody = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                    dataClass);
            signedOctets =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            responderSaInitPacket,
                            keys.initiatorNonce,
                            keys.skPr,
                            idrBody,
                            initiatorIntAuth,
                            responderIntAuth,
                            MESSAGE_ID);
            signature = OrdinaryIkeAuthWireCodec.sign(
                    localMaterial,
                    dataClass,
                    signedOctets);
            authBody =
                    AppleIkeEd25519Auth.buildAuthBody(
                            signature);
            plaintext =
                    OrdinaryIkeAuthWireCodec.buildResponderPlaintext(
                            idrBody,
                            authBody,
                            responderChildSpi,
                            profile,
                            dataClass);
            List<byte[]> packets =
                    IkeV2SessionCrypto.encryptProtectedPayload(
                            random,
                            keys.initiatorSpi,
                            keys.responderSpi,
                            keys.skEr,
                            true,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                            MESSAGE_ID,
                            plaintext,
                            IkeV2Codec.PAYLOAD_NOTIFY,
                            MAXIMUM_PACKET_SIZE);
            if (packets.size() != 1) {
                throw new IllegalStateException(
                        "Target ordinary IKE_AUTH response "
                                + "must remain unfragmented");
            }
            return new ResponderResult(
                    packets.get(0),
                    plaintext,
                    request.initiatorChildSpi,
                    responderChildSpi);
        } finally {
            request.destroy();
            OrdinaryIkeAuthWireCodec.wipe(responderChildSpi);
            OrdinaryIkeAuthWireCodec.wipe(idrBody);
            OrdinaryIkeAuthWireCodec.wipe(signedOctets);
            OrdinaryIkeAuthWireCodec.wipe(signature);
            OrdinaryIkeAuthWireCodec.wipe(authBody);
            OrdinaryIkeAuthWireCodec.wipe(plaintext);
        }
    }

    /**
     * Authenticates a decrypted Strategy 3 Ordinary {@code IKE_AUTH} plaintext (msgId=1, no IKE_INTERMEDIATE)
     * and returns the responder plaintext + Child SPI pair without imposing modern X448-only cipher framing.
     */
    static ResponderResult authenticateDecryptedLegacyS3Request(
            DataClass dataClass,
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            ResponderProfile profile,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            int firstInnerPayload,
            byte[] requestPlaintext) {
        return authenticateDecryptedLegacyS3Request(
                dataClass,
                random,
                localMaterial,
                peerMaterial,
                profile,
                initiatorSaInitPacket,
                responderSaInitPacket,
                keys,
                firstInnerPayload,
                requestPlaintext,
                false);
    }

    /**
     * Authenticates a decrypted Strategy 3 Ordinary {@code IKE_AUTH} plaintext
     * (msgId=1, no IKE_INTERMEDIATE) and returns the responder plaintext + Child
     * SPI pair without imposing modern X448-only cipher framing. When
     * {@code allowNonStandardEd25519Auth} is {@code true}, also accepts Apple's
     * legacy 73-byte non-standard Ed25519 {@code AUTH} body and echoes that
     * format in the responder reply.
     */
    static ResponderResult authenticateDecryptedLegacyS3Request(
            DataClass dataClass,
            SecureRandom random,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            ResponderProfile profile,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            int firstInnerPayload,
            byte[] requestPlaintext,
            boolean allowNonStandardEd25519Auth) {
        if (dataClass == null
                || random == null
                || localMaterial == null
                || peerMaterial == null
                || profile == null
                || initiatorSaInitPacket == null
                || responderSaInitPacket == null
                || keys == null
                || requestPlaintext == null) {
            throw new IllegalArgumentException(
                    "Complete Legacy S3 ordinary responder inputs are required");
        }
        List<OrdinaryIkeAuthWireCodec.Payload> payloads =
                OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        firstInnerPayload,
                        requestPlaintext);
        byte[] responderChildSpi = null;
        byte[] idrBody = null;
        byte[] signedOctets = null;
        byte[] signature = null;
        byte[] authBody = null;
        byte[] plaintext = null;
        ParsedRequest request = null;
        try {
            request = authenticateRequestPayloads(
                    dataClass,
                    localMaterial,
                    peerMaterial,
                    initiatorSaInitPacket,
                    keys,
                    null,
                    null,
                    0,
                    payloads,
                    true,
                    allowNonStandardEd25519Auth);
            responderChildSpi =
                    OrdinaryIkeAuthWireCodec.randomNonzeroChildSpi(random);
            idrBody = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                    dataClass);
            signedOctets =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            responderSaInitPacket,
                            keys.initiatorNonce,
                            keys.skPr,
                            idrBody);
            signature = OrdinaryIkeAuthWireCodec.sign(
                    localMaterial,
                    dataClass,
                    signedOctets);
            authBody =
                    AppleIkeEd25519Auth.buildAuthBody(
                            signature,
                            request.nonStandardEd25519Auth);
            plaintext =
                    OrdinaryIkeAuthWireCodec.buildResponderPlaintext(
                            idrBody,
                            authBody,
                            responderChildSpi,
                            profile,
                            dataClass,
                            request.espEncryptionId);
            return new ResponderResult(
                    new byte[0],
                    plaintext,
                    request.initiatorChildSpi,
                    responderChildSpi,
                    request.espEncryptionId,
                    request.nonStandardEd25519Auth);
        } finally {
            if (request != null) {
                request.destroy();
            }
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
            OrdinaryIkeAuthWireCodec.wipe(responderChildSpi);
            OrdinaryIkeAuthWireCodec.wipe(idrBody);
            OrdinaryIkeAuthWireCodec.wipe(signedOctets);
            OrdinaryIkeAuthWireCodec.wipe(signature);
            OrdinaryIkeAuthWireCodec.wipe(authBody);
            OrdinaryIkeAuthWireCodec.wipe(plaintext);
        }
    }

    /** Detects whether decrypted Ordinary {@code IKE_AUTH} payloads name Class D or Class C in IDr. */
    static DataClass detectRequestedDataClass(
            int firstInnerPayload,
            byte[] requestPlaintext) {
        List<OrdinaryIkeAuthWireCodec.Payload> payloads =
                OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        firstInnerPayload,
                        requestPlaintext);
        try {
            if (payloads.size() >= 3 && payloads.get(2).type == PAYLOAD_ID_RESPONDER) {
                byte[] idrBody = payloads.get(2).body;
                if (Arrays.equals(idrBody, OrdinaryIkeAuthWireCodec.serviceIdentifierBody(DataClass.CLASS_C))) {
                    return DataClass.CLASS_C;
                }
                if (Arrays.equals(idrBody, OrdinaryIkeAuthWireCodec.serviceIdentifierBody(DataClass.CLASS_D))) {
                    return DataClass.CLASS_D;
                }
            }
            return null;
        } finally {
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
        }
    }

    /** Returns true iff the decrypted {@code IKE_AUTH} payload chain names Class A in any {@code IDr}. */
    static boolean isClassARequest(
            int firstInnerPayload,
            byte[] requestPlaintext) {
        List<OrdinaryIkeAuthWireCodec.Payload> payloads;
        try {
            payloads = OrdinaryIkeAuthWireCodec.parsePayloadChain(
                    firstInnerPayload,
                    requestPlaintext);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        byte[] expected = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                CLASS_A_SERVICE_KEY_ID_BYTES);
        try {
            for (OrdinaryIkeAuthWireCodec.Payload payload : payloads) {
                if (payload.type == PAYLOAD_ID_RESPONDER
                        && Arrays.equals(payload.body, expected)) {
                    return true;
                }
            }
            return false;
        } finally {
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
            OrdinaryIkeAuthWireCodec.wipe(expected);
        }
    }

    static InitiatorResult authenticateResponder(
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] expectedRemotePrelude,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            InitiatorRequest request,
            byte[] responsePacket) {
        return authenticateResponder(
                DataClass.CLASS_D,
                localMaterial,
                peerMaterial,
                expectedRemotePrelude,
                initiatorSaInitPacket,
                responderSaInitPacket,
                keys,
                initiatorIntAuth,
                responderIntAuth,
                request,
                responsePacket);
    }

    static InitiatorResult authenticateResponder(
            DataClass dataClass,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] expectedRemotePrelude,
            byte[] initiatorSaInitPacket,
            byte[] responderSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            InitiatorRequest request,
            byte[] responsePacket) {
        if (localMaterial == null
                || peerMaterial == null
                || request == null
                || dataClass == null) {
            throw new IllegalArgumentException(
                    "Complete ordinary initiator state is required");
        }
        if (dataClass == DataClass.CLASS_A) {
            throw new IllegalArgumentException(
                    "Modern ordinary IKE_AUTH does not support Class A");
        }
        if (!peerMaterial.hasIdentity()) {
            throw new IllegalArgumentException(
                    "Ordinary peer identity is required");
        }
        OrdinaryIkeAuthWireCodec.requireLength(
                "expected remote prelude",
                expectedRemotePrelude,
                NrLinkBluetoothPrelude.EXACT_ENCODED_LENGTH);
        NrLinkBluetoothPrelude.parse(expectedRemotePrelude);
        OrdinaryIkeAuthWireCodec.validateSaInitTranscript(
                initiatorSaInitPacket,
                responderSaInitPacket,
                keys);
        OrdinaryIkeAuthWireCodec.requireIntermediateAuth(
                initiatorIntAuth,
                responderIntAuth);

        IkeV2SessionCrypto.DecryptedIntermediatePart decrypted =
                IkeV2SessionCrypto.decryptProtectedPacket(
                        responsePacket,
                        keys.initiatorSpi,
                        keys.responderSpi,
                        keys.skEr,
                        true,
                        IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                        MESSAGE_ID);
        OrdinaryIkeAuthWireCodec.requireUnfragmented(
                decrypted,
                IkeV2Codec.PAYLOAD_NOTIFY,
                "response");
        List<OrdinaryIkeAuthWireCodec.Payload> payloads =
                OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        decrypted.firstInnerPayload,
                        decrypted.plaintext);
        OrdinaryIkeAuthWireCodec.validateResponderPayloadTypes(payloads);

        byte[] idrBody = payloads.get(1).body.clone();
        byte[] signedOctets = null;
        byte[] responderChildSpi = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        ResponderMetadata metadata = null;
        try {
            OrdinaryIkeAuthWireCodec.validateServiceIdentifier(
                    idrBody,
                    dataClass);
            signedOctets =
                    AppleIkeEd25519Auth.buildSignedOctets(
                            responderSaInitPacket,
                            keys.initiatorNonce,
                            keys.skPr,
                            idrBody,
                            initiatorIntAuth,
                            responderIntAuth,
                            MESSAGE_ID);
            if (!AppleIkeEd25519Auth.verifyAuthBody(
                    peerMaterial.publicEd25519(
                            dataClass),
                    signedOctets,
                    payloads.get(2).body)) {
                throw new IllegalArgumentException(
                        "Ordinary responder Ed25519 AUTH failed");
            }

            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(0),
                    NOTIFY_INITIAL_CONTACT);
            byte[][] cpAddresses =
                    OrdinaryIkeAuthWireCodec.parseConfigurationReply(
                            payloads.get(3).body);
            try {
                OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                        payloads.get(4),
                        NOTIFY_USE_TRANSPORT_MODE);
                OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                        payloads.get(5),
                        NOTIFY_ESP_TFC_PADDING_NOT_SUPPORTED);
                OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                        payloads.get(6),
                        NOTIFY_NON_FIRST_FRAGMENTS_ALSO);
                responderChildSpi =
                        OrdinaryIkeAuthWireCodec.parseResponderSa(
                                payloads.get(7).body);
                OrdinaryIkeAuthWireCodec.validateTrafficSelectors(
                        payloads.get(8));
                OrdinaryIkeAuthWireCodec.validateTrafficSelectors(
                        payloads.get(9));
                OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                        payloads.get(10),
                        NOTIFY_SEQUENCE_PER_TRAFFIC_CLASS);

                OrdinaryIkeAuthWireCodec.ParsedPrivateBatch privateBatch =
                        OrdinaryIkeAuthWireCodec.parsePrivateBatch(
                                payloads.subList(
                                        11,
                                        payloads.size()),
                                expectedRemotePrelude);
                addresses =
                        privateBatch.addresses;
                metadata =
                        privateBatch.metadata;
                privateBatch.releaseOwnership();

                byte[] initiatorAddress =
                        OrdinaryIkeAuthWireCodec.addressFor(
                                addresses,
                                dataClass,
                                true);
                byte[] responderAddress =
                        OrdinaryIkeAuthWireCodec.addressFor(
                                addresses,
                                dataClass,
                                false);
                try {
                    if (!Arrays.equals(
                            cpAddresses[0],
                            initiatorAddress)
                            || !Arrays.equals(
                            cpAddresses[1],
                            responderAddress)) {
                        throw new IllegalArgumentException(
                                "Ordinary CP reply and private "
                                        + "address notifies disagree");
                    }
                } finally {
                    OrdinaryIkeAuthWireCodec.wipe(initiatorAddress);
                    OrdinaryIkeAuthWireCodec.wipe(responderAddress);
                }
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(cpAddresses[0]);
                OrdinaryIkeAuthWireCodec.wipe(cpAddresses[1]);
            }
            InitiatorResult result =
                    new InitiatorResult(
                            request.initiatorChildSpi,
                            responderChildSpi,
                            addresses,
                            metadata);
            addresses = null;
            metadata = null;
            return result;
        } finally {
            OrdinaryIkeAuthWireCodec.wipe(idrBody);
            OrdinaryIkeAuthWireCodec.wipe(signedOctets);
            OrdinaryIkeAuthWireCodec.wipe(responderChildSpi);
            if (addresses != null) {
                addresses.destroy();
            }
            if (metadata != null) {
                metadata.destroy();
            }
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
        }
    }

    private static ParsedRequest parseAndAuthenticateRequest(
            DataClass dataClass,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] initiatorSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            byte[] requestPacket) {
        IkeV2SessionCrypto.DecryptedIntermediatePart decrypted =
                IkeV2SessionCrypto.decryptProtectedPacket(
                        requestPacket,
                        keys.initiatorSpi,
                        keys.responderSpi,
                        keys.skEi,
                        false,
                        IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                        MESSAGE_ID);
        OrdinaryIkeAuthWireCodec.requireUnfragmented(
                decrypted,
                PAYLOAD_ID_INITIATOR,
                "request");
        if (decrypted.plaintext.length
                != REQUEST_INNER_LENGTH) {
            throw new IllegalArgumentException(
                    "Ordinary IKE_AUTH request length is invalid");
        }
        List<OrdinaryIkeAuthWireCodec.Payload> payloads =
                OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        decrypted.firstInnerPayload,
                        decrypted.plaintext);
        try {
            return authenticateRequestPayloads(
                    dataClass,
                    localMaterial,
                    peerMaterial,
                    initiatorSaInitPacket,
                    keys,
                    initiatorIntAuth,
                    responderIntAuth,
                    MESSAGE_ID,
                    payloads,
                    false,
                    false);
        } finally {
            OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
        }
    }

    private static ParsedRequest authenticateRequestPayloads(
            DataClass dataClass,
            AppleNetworkRelayPairingMaterial localMaterial,
            PeerMaterial peerMaterial,
            byte[] initiatorSaInitPacket,
            IkeV2SessionCrypto.IkeSaKeys keys,
            byte[] initiatorIntAuth,
            byte[] responderIntAuth,
            long authMessageId,
            List<OrdinaryIkeAuthWireCodec.Payload> payloads,
            boolean legacyS3,
            boolean allowNonStandardEd25519Auth) {
        if (legacyS3) {
            OrdinaryIkeAuthWireCodec.validateLegacyS3InitiatorPayloadTypes(dataClass, payloads);
        } else {
            OrdinaryIkeAuthWireCodec.validateInitiatorPayloadTypes(payloads);
        }
        boolean allowPlainServiceId = legacyS3 && !peerMaterial.hasIdentity();
        boolean permitNonStandardAuth = legacyS3 && allowNonStandardEd25519Auth;

        byte[] expectedPlainInitiatorId = null;
        byte[] encryptedIdentifier = null;
        byte[] identifierPlaintext = null;
        byte[] expectedLocalIdentityUuid = null;
        byte[] identityUuid = null;
        byte[] signedOctets = null;
        byte[] initiatorChildSpi = null;
        OrdinaryIkeAuthWireCodec.SelectedChildProposal selectedProposal = null;
        try {
            if (allowPlainServiceId) {
                expectedPlainInitiatorId =
                        OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                                dataClass);
                if (!Arrays.equals(payloads.get(0).body, expectedPlainInitiatorId)) {
                    throw new IllegalArgumentException(
                            "Legacy initiator IDi does not match expected service ID");
                }
            } else {
                encryptedIdentifier =
                        AppleIkeEncryptedKeyId.parseIdPayloadBody(
                                payloads.get(0).body);
                identifierPlaintext =
                        localMaterial.openEncryptedIdentity(
                                dataClass.serviceKeyId,
                                keys.initiatorNonce,
                                keys.responderNonce,
                                keys.initiatorSpi,
                                keys.responderSpi,
                                encryptedIdentifier);
                expectedLocalIdentityUuid =
                        localMaterial.identityUuid();
                identityUuid =
                        AppleIkeEncryptedKeyId
                                .extractAndValidateIdentityUuid(
                                        identifierPlaintext,
                                        expectedLocalIdentityUuid);
            }
            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(1),
                    NOTIFY_INITIAL_CONTACT);
            OrdinaryIkeAuthWireCodec.validateServiceIdentifier(
                    payloads.get(2).body,
                    dataClass);
            signedOctets =
                    initiatorIntAuth != null && responderIntAuth != null
                            ? AppleIkeEd25519Auth.buildSignedOctets(
                                    initiatorSaInitPacket,
                                    keys.responderNonce,
                                    keys.skPi,
                                    payloads.get(0).body,
                                    initiatorIntAuth,
                                    responderIntAuth,
                                    authMessageId)
                            : AppleIkeEd25519Auth.buildSignedOctets(
                                    initiatorSaInitPacket,
                                    keys.responderNonce,
                                    keys.skPi,
                                    payloads.get(0).body);
            AppleIkeEd25519Auth.AuthFormat authFormat =
                    AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                            peerMaterial.publicEd25519(
                                    dataClass),
                            signedOctets,
                            payloads.get(3).body,
                            permitNonStandardAuth);
            if (authFormat == null) {
                throw new IllegalArgumentException(
                        "Ordinary initiator Ed25519 AUTH failed");
            }
            boolean nonStandardEd25519Auth =
                    authFormat == AppleIkeEd25519Auth.AuthFormat.NON_STANDARD;
            // The Class-A identity request omits the CFG payload; every
            // later payload shifts down by one index.
            boolean identityRequest = dataClass == DataClass.CLASS_A
                    && payloads.size() == 11;
            int base = identityRequest ? 3 : 4;
            if (!identityRequest) {
                OrdinaryIkeAuthWireCodec.validateConfigurationRequest(
                        payloads.get(4).body);
            }
            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(base + 1),
                    NOTIFY_USE_TRANSPORT_MODE);
            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(base + 2),
                    NOTIFY_ESP_TFC_PADDING_NOT_SUPPORTED);
            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(base + 3),
                    NOTIFY_NON_FIRST_FRAGMENTS_ALSO);
            int espEncryptionId = OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV;
            if (legacyS3) {
                selectedProposal =
                        OrdinaryIkeAuthWireCodec
                                .selectLegacyS3InitiatorChildProposal(
                                        payloads.get(base + 4).body);
                initiatorChildSpi = selectedProposal.childSpi.clone();
                espEncryptionId = selectedProposal.encryptionId;
            } else {
                initiatorChildSpi =
                        OrdinaryIkeAuthWireCodec.parseInitiatorSa(
                                payloads.get(base + 4).body);
            }
            OrdinaryIkeAuthWireCodec.validateTrafficSelectors(
                    payloads.get(base + 5));
            OrdinaryIkeAuthWireCodec.validateTrafficSelectors(
                    payloads.get(base + 6));
            OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                    payloads.get(base + 7),
                    NOTIFY_SEQUENCE_PER_TRAFFIC_CLASS);
            if (legacyS3 && payloads.size() == 13) {
                OrdinaryIkeAuthWireCodec.validateEmptyNotify(
                        payloads.get(12),
                        NOTIFY_SUSPEND_WHEN_READY);
            }
            return new ParsedRequest(
                    initiatorChildSpi,
                    espEncryptionId,
                    nonStandardEd25519Auth);
        } finally {
            OrdinaryIkeAuthWireCodec.wipe(expectedPlainInitiatorId);
            OrdinaryIkeAuthWireCodec.wipe(encryptedIdentifier);
            OrdinaryIkeAuthWireCodec.wipe(identifierPlaintext);
            OrdinaryIkeAuthWireCodec.wipe(expectedLocalIdentityUuid);
            OrdinaryIkeAuthWireCodec.wipe(identityUuid);
            OrdinaryIkeAuthWireCodec.wipe(signedOctets);
            OrdinaryIkeAuthWireCodec.wipe(initiatorChildSpi);
            if (selectedProposal != null) {
                selectedProposal.destroy();
            }
        }
    }

    static String describeResponderPayloadStructure(byte[] plaintext) {
        return OrdinaryIkeAuthWireCodec.describeResponderPayloadStructure(plaintext);
    }













































    static final class PeerMaterial {
        private final byte[] identityUuid;
        private final byte[] identityPublicX25519;
        private final byte[] classDPublicEd25519;
        private final byte[] classDPublicX25519;
        private final byte[] classCPublicEd25519;
        private final byte[] classCPublicX25519;
        private final byte[] classAPublicEd25519;
        private final byte[] classAPublicX25519;
        private boolean destroyed;

        PeerMaterial(
                byte[] identityUuid,
                byte[] identityPublicX25519,
                byte[] classDPublicEd25519,
                byte[] classDPublicX25519,
                byte[] classCPublicEd25519,
                byte[] classCPublicX25519) {
            this(identityUuid, identityPublicX25519,
                    classDPublicEd25519, classDPublicX25519,
                    classCPublicEd25519, classCPublicX25519,
                    null, null);
        }

        PeerMaterial(
                byte[] identityUuid,
                byte[] identityPublicX25519,
                byte[] classDPublicEd25519,
                byte[] classDPublicX25519,
                byte[] classCPublicEd25519,
                byte[] classCPublicX25519,
                byte[] classAPublicEd25519,
                byte[] classAPublicX25519) {
            if ((identityUuid == null) != (identityPublicX25519 == null)) {
                throw new IllegalArgumentException(
                        "Peer identity UUID and X25519 public key must "
                                + "both be present or both be null");
            }
            this.identityUuid =
                    identityUuid == null
                            ? null
                            : identityUuid.clone();
            this.identityPublicX25519 =
                    identityPublicX25519 == null
                            ? null
                            : identityPublicX25519.clone();
            this.classDPublicEd25519 =
                    classDPublicEd25519.clone();
            this.classDPublicX25519 =
                    classDPublicX25519.clone();
            this.classCPublicEd25519 =
                    classCPublicEd25519 == null
                            ? null
                            : classCPublicEd25519.clone();
            this.classCPublicX25519 =
                    classCPublicX25519 == null
                            ? null
                            : classCPublicX25519.clone();
            if ((classAPublicEd25519 == null) != (classAPublicX25519 == null)) {
                throw new IllegalArgumentException(
                        "Peer Class-A Ed25519 and X25519 public keys must "
                                + "both be present or both be null");
            }
            if (classAPublicEd25519 != null) {
                OrdinaryIkeAuthWireCodec.requireLength(
                        "peer Class-A Ed25519 public key",
                        classAPublicEd25519,
                        AppleNetworkRelayPairingMaterial.RAW_KEY_LENGTH);
                OrdinaryIkeAuthWireCodec.requireLength(
                        "peer Class-A X25519 public key",
                        classAPublicX25519,
                        AppleNetworkRelayPairingMaterial.RAW_KEY_LENGTH);
            }
            this.classAPublicEd25519 =
                    classAPublicEd25519 == null
                            ? null
                            : classAPublicEd25519.clone();
            this.classAPublicX25519 =
                    classAPublicX25519 == null
                            ? null
                            : classAPublicX25519.clone();
        }

        static PeerMaterial fromPairingPayloads(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload) {
            return fromPairingPayloads(
                    identityPayload,
                    classDPublicKeysPayload,
                    null);
        }

        static PeerMaterial fromPairingPayloads(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload,
                byte[] classCPublicKeysPayload) {
            return fromPairingPayloads(
                    identityPayload,
                    classDPublicKeysPayload,
                    classCPublicKeysPayload,
                    null);
        }

        static PeerMaterial fromPairingPayloads(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload,
                byte[] classCPublicKeysPayload,
                byte[] classAPublicKeysPayload) {
            OrdinaryIkeAuthWireCodec.requireLength(
                    "peer identity pairing payload",
                    identityPayload,
                    AppleNetworkRelayPairingMaterial
                            .IDENTITY_PAYLOAD_LENGTH);
            byte[][] classD = parsePublicKeysPayload(
                    "Class-D",
                    classDPublicKeysPayload);
            byte[][] classC =
                    classCPublicKeysPayload == null
                            ? null
                            : parsePublicKeysPayload(
                                    "Class-C",
                                    classCPublicKeysPayload);
            byte[][] classA =
                    classAPublicKeysPayload == null
                            ? null
                            : parsePublicKeysPayload(
                                    "Class-A",
                                    classAPublicKeysPayload);
            byte[] identityUuid = Arrays.copyOfRange(
                    identityPayload,
                    0,
                    16);
            byte[] identityPublic = Arrays.copyOfRange(
                    identityPayload,
                    16,
                    48);
            try {
                return new PeerMaterial(
                        identityUuid,
                        identityPublic,
                        classD[0],
                        classD[1],
                        classC == null ? null : classC[0],
                        classC == null ? null : classC[1],
                        classA == null ? null : classA[0],
                        classA == null ? null : classA[1]);
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(identityUuid);
                OrdinaryIkeAuthWireCodec.wipe(identityPublic);
                OrdinaryIkeAuthWireCodec.wipe(classD[0]);
                OrdinaryIkeAuthWireCodec.wipe(classD[1]);
                if (classC != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classC[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classC[1]);
                }
                if (classA != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classA[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classA[1]);
                }
            }
        }

        static PeerMaterial fromPairingPayloadsOptionalIdentity(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload,
                byte[] classCPublicKeysPayload) {
            return fromPairingPayloadsOptionalIdentity(
                    identityPayload,
                    classDPublicKeysPayload,
                    classCPublicKeysPayload,
                    null);
        }

        static PeerMaterial fromPairingPayloadsOptionalIdentity(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload,
                byte[] classCPublicKeysPayload,
                byte[] classAPublicKeysPayload) {
            if (identityPayload != null) {
                return fromPairingPayloads(
                        identityPayload,
                        classDPublicKeysPayload,
                        classCPublicKeysPayload,
                        classAPublicKeysPayload);
            }
            byte[][] classD = parsePublicKeysPayload(
                    "Class-D",
                    classDPublicKeysPayload);
            byte[][] classC =
                    classCPublicKeysPayload == null
                            ? null
                            : parsePublicKeysPayload(
                                    "Class-C",
                                    classCPublicKeysPayload);
            byte[][] classA =
                    classAPublicKeysPayload == null
                            ? null
                            : parsePublicKeysPayload(
                                    "Class-A",
                                    classAPublicKeysPayload);
            try {
                return new PeerMaterial(
                        null,
                        null,
                        classD[0],
                        classD[1],
                        classC == null ? null : classC[0],
                        classC == null ? null : classC[1],
                        classA == null ? null : classA[0],
                        classA == null ? null : classA[1]);
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(classD[0]);
                OrdinaryIkeAuthWireCodec.wipe(classD[1]);
                if (classC != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classC[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classC[1]);
                }
                if (classA != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classA[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classA[1]);
                }
            }
        }

        boolean hasIdentity() {
            requireLive();
            return identityUuid != null && identityPublicX25519 != null;
        }

        PeerMaterial copy() {
            requireLive();
            return new PeerMaterial(
                    identityUuid,
                    identityPublicX25519,
                    classDPublicEd25519,
                    classDPublicX25519,
                    classCPublicEd25519,
                    classCPublicX25519,
                    classAPublicEd25519,
                    classAPublicX25519);
        }

        byte[] identityUuid() {
            requireLive();
            if (identityUuid == null) {
                throw new IllegalStateException(
                        "Peer identity is unavailable");
            }
            return identityUuid.clone();
        }

        byte[] publicEd25519(
                DataClass dataClass) {
            requireLive();
            if (dataClass == DataClass.CLASS_D) {
                return classDPublicEd25519;
            }
            if (dataClass == DataClass.CLASS_A) {
                if (classAPublicEd25519 == null) {
                    throw new IllegalArgumentException(
                            "Peer Class-A public keys are unavailable");
                }
                return classAPublicEd25519;
            }
            if (classCPublicEd25519 == null) {
                throw new IllegalArgumentException(
                        "Peer Class-C public keys are unavailable");
            }
            return classCPublicEd25519;
        }

        static PeerMaterial fromLegacyPairingPayloads(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload64,
                byte[] classCPublicKeysPayload64) {
            return fromLegacyPairingPayloads(
                    identityPayload,
                    classDPublicKeysPayload64,
                    classCPublicKeysPayload64,
                    null);
        }

        static PeerMaterial fromLegacyPairingPayloads(
                byte[] identityPayload,
                byte[] classDPublicKeysPayload64,
                byte[] classCPublicKeysPayload64,
                byte[] classAPublicKeysPayload64) {
            if (identityPayload != null) {
                OrdinaryIkeAuthWireCodec.requireLength(
                        "peer legacy identity pairing payload",
                        identityPayload,
                        AppleNetworkRelayPairingMaterial.IDENTITY_PAYLOAD_LENGTH);
            }
            byte[][] classD = parseLegacyPublicKeysPayload("Class-D", classDPublicKeysPayload64);
            byte[][] classC = classCPublicKeysPayload64 == null
                    ? null
                    : parseLegacyPublicKeysPayload("Class-C", classCPublicKeysPayload64);
            byte[][] classA = classAPublicKeysPayload64 == null
                    ? null
                    : parseLegacyPublicKeysPayload("Class-A", classAPublicKeysPayload64);
            byte[] identityUuid = identityPayload == null
                    ? null
                    : Arrays.copyOfRange(identityPayload, 0, 16);
            byte[] identityPublic = identityPayload == null
                    ? null
                    : Arrays.copyOfRange(identityPayload, 16, 48);
            try {
                return new PeerMaterial(
                        identityUuid,
                        identityPublic,
                        classD[0],
                        classD[1],
                        classC == null ? null : classC[0],
                        classC == null ? null : classC[1],
                        classA == null ? null : classA[0],
                        classA == null ? null : classA[1]);
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(identityUuid);
                OrdinaryIkeAuthWireCodec.wipe(identityPublic);
                OrdinaryIkeAuthWireCodec.wipe(classD[0]);
                OrdinaryIkeAuthWireCodec.wipe(classD[1]);
                if (classC != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classC[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classC[1]);
                }
                if (classA != null) {
                    OrdinaryIkeAuthWireCodec.wipe(classA[0]);
                    OrdinaryIkeAuthWireCodec.wipe(classA[1]);
                }
            }
        }

        private static byte[][] parseLegacyPublicKeysPayload(String label, byte[] payload) {
            int expected = AppleNetworkRelayPairingMaterial.RAW_KEY_LENGTH * 2;
            OrdinaryIkeAuthWireCodec.requireLength("peer legacy " + label + " public-key payload", payload, expected);
            return new byte[][]{
                    Arrays.copyOfRange(payload, 0, 32),
                    Arrays.copyOfRange(payload, 32, 64)
            };
        }

        private static byte[][] parsePublicKeysPayload(
                String label,
                byte[] payload) {
            OrdinaryIkeAuthWireCodec.requireLength(
                    "peer " + label + " public-key payload",
                    payload,
                    AppleNetworkRelayPairingMaterial
                            .MODERN_PUBLIC_KEYS_PAYLOAD_LENGTH);
            if (payload[0] != 1
                    || OrdinaryIkeAuthWireCodec.be16(payload, 1) != 32
                    || payload[35] != 2
                    || OrdinaryIkeAuthWireCodec.be16(payload, 36) != 32) {
                throw new IllegalArgumentException(
                        "Peer "
                                + label
                                + " public-key NRTLV layout is invalid");
            }
            return new byte[][]{
                    Arrays.copyOfRange(payload, 3, 35),
                    Arrays.copyOfRange(payload, 38, 70)
            };
        }

        void destroy() {
            if (destroyed) {
                return;
            }
            OrdinaryIkeAuthWireCodec.wipe(identityUuid);
            OrdinaryIkeAuthWireCodec.wipe(identityPublicX25519);
            OrdinaryIkeAuthWireCodec.wipe(classDPublicEd25519);
            OrdinaryIkeAuthWireCodec.wipe(classDPublicX25519);
            OrdinaryIkeAuthWireCodec.wipe(classCPublicEd25519);
            OrdinaryIkeAuthWireCodec.wipe(classCPublicX25519);
            OrdinaryIkeAuthWireCodec.wipe(classAPublicEd25519);
            OrdinaryIkeAuthWireCodec.wipe(classAPublicX25519);
            destroyed = true;
        }

        private void requireLive() {
            if (destroyed) {
                throw new IllegalStateException(
                        "Ordinary peer material has been destroyed");
            }
        }
    }

    static final class ResponderProfile {
        final AppleNetworkRelayInnerAddresses addresses;
        final byte[] localPrelude;
        final byte[] deviceName;
        final byte[] buildVersion;
        final byte[] idsDeviceId;
        final int deviceType;
        final boolean keysAfterFirstUnlock;
        final boolean alwaysOnWifi;
        private boolean destroyed;

        ResponderProfile(
                AppleNetworkRelayInnerAddresses addresses,
                byte[] localPrelude,
                String deviceName,
                String buildVersion,
                String idsDeviceId,
                int deviceType,
                boolean keysAfterFirstUnlock,
                boolean alwaysOnWifi) {
            this(addresses, localPrelude, deviceName, buildVersion, idsDeviceId,
                    deviceType, keysAfterFirstUnlock, alwaysOnWifi, false);
        }

        static ResponderProfile createLegacyS3(
                AppleNetworkRelayInnerAddresses addresses,
                byte[] localPrelude,
                String deviceName,
                String buildVersion,
                String idsDeviceId,
                int deviceType,
                boolean keysAfterFirstUnlock,
                boolean alwaysOnWifi) {
            return new ResponderProfile(
                    addresses, localPrelude, deviceName, buildVersion, idsDeviceId,
                    deviceType, keysAfterFirstUnlock, alwaysOnWifi, true);
        }

        private ResponderProfile(
                AppleNetworkRelayInnerAddresses addresses,
                byte[] localPrelude,
                String deviceName,
                String buildVersion,
                String idsDeviceId,
                int deviceType,
                boolean keysAfterFirstUnlock,
                boolean alwaysOnWifi,
                boolean allowLegacyOobPrelude) {
            if (addresses == null
                    || deviceType < 0
                    || deviceType > 0xff) {
                throw new IllegalArgumentException(
                        "Complete ordinary responder profile "
                                + "is required");
            }
            OrdinaryIkeAuthWireCodec.requireLength(
                    "local responder prelude",
                    localPrelude,
                    NrLinkBluetoothPrelude.EXACT_ENCODED_LENGTH);
            NrLinkBluetoothPrelude.Parsed parsed =
                    NrLinkBluetoothPrelude.parse(localPrelude);
            boolean stateOk = parsed.state
                    == NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION
                    || parsed.state
                    == NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING
                    || (allowLegacyOobPrelude && (
                            parsed.state == NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY
                            || parsed.state == NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS));
            if (!stateOk || parsed.usesTls()) {
                throw new IllegalArgumentException(
                        "Responder prelude does not select "
                                + "ordinary IPsec");
            }
            byte[] initiatorD =
                    addresses.initiatorClassD();
            byte[] responderD =
                    addresses.responderClassD();
            byte[] initiatorC =
                    addresses.initiatorClassC();
            byte[] responderC =
                    addresses.responderClassC();
            try {
                this.addresses =
                        AppleNetworkRelayInnerAddresses
                                .fromAuthoritative(
                                        initiatorD,
                                        responderD,
                                        initiatorC,
                                        responderC);
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(initiatorD);
                OrdinaryIkeAuthWireCodec.wipe(responderD);
                OrdinaryIkeAuthWireCodec.wipe(initiatorC);
                OrdinaryIkeAuthWireCodec.wipe(responderC);
            }
            this.localPrelude = localPrelude.clone();
            this.deviceName =
                    OrdinaryIkeAuthWireCodec.encodeRequiredUtf8(
                            "responder device name",
                            deviceName);
            this.buildVersion =
                    OrdinaryIkeAuthWireCodec.encodeRequiredUtf8(
                            "responder build version",
                            buildVersion);
            this.idsDeviceId = idsDeviceId == null
                    || idsDeviceId.isEmpty()
                    ? null
                    : OrdinaryIkeAuthWireCodec.encodeRequiredUtf8(
                            "responder IDS device ID",
                            idsDeviceId);
            this.deviceType = deviceType;
            this.keysAfterFirstUnlock =
                    keysAfterFirstUnlock;
            this.alwaysOnWifi = alwaysOnWifi;
        }

        byte[] localPrelude() {
            requireLive();
            return localPrelude.clone();
        }

        byte[] deviceNameData() {
            requireLive();
            return deviceName.clone();
        }

        byte[] buildVersionData() {
            requireLive();
            return buildVersion.clone();
        }

        byte[] idsDeviceIdData() {
            requireLive();
            return idsDeviceId == null
                    ? null
                    : idsDeviceId.clone();
        }

        int deviceType() {
            requireLive();
            return deviceType;
        }

        boolean keysAfterFirstUnlock() {
            requireLive();
            return keysAfterFirstUnlock;
        }

        boolean alwaysOnWifi() {
            requireLive();
            return alwaysOnWifi;
        }

        AppleNetworkRelayInnerAddresses copyAddresses() {
            requireLive();
            byte[] initiatorD = addresses.initiatorClassD();
            byte[] responderD = addresses.responderClassD();
            byte[] initiatorC = addresses.initiatorClassC();
            byte[] responderC = addresses.responderClassC();
            try {
                return AppleNetworkRelayInnerAddresses
                        .fromAuthoritative(
                                initiatorD,
                                responderD,
                                initiatorC,
                                responderC);
            } finally {
                OrdinaryIkeAuthWireCodec.wipe(initiatorD);
                OrdinaryIkeAuthWireCodec.wipe(responderD);
                OrdinaryIkeAuthWireCodec.wipe(initiatorC);
                OrdinaryIkeAuthWireCodec.wipe(responderC);
            }
        }

        void destroy() {
            if (destroyed) {
                return;
            }
            addresses.destroy();
            OrdinaryIkeAuthWireCodec.wipe(localPrelude);
            OrdinaryIkeAuthWireCodec.wipe(deviceName);
            OrdinaryIkeAuthWireCodec.wipe(buildVersion);
            OrdinaryIkeAuthWireCodec.wipe(idsDeviceId);
            destroyed = true;
        }

        private void requireLive() {
            if (destroyed) {
                throw new IllegalStateException(
                        "Ordinary responder profile "
                                + "has been destroyed");
            }
        }
    }

    static final class InitiatorRequest {
        final byte[] packet;
        final byte[] plaintext;
        final byte[] initiatorChildSpi;
        private boolean destroyed;

        InitiatorRequest(
                byte[] packet,
                byte[] plaintext,
                byte[] initiatorChildSpi) {
            this.packet = packet.clone();
            this.plaintext = plaintext.clone();
            this.initiatorChildSpi =
                    initiatorChildSpi.clone();
        }

        void destroy() {
            if (destroyed) {
                return;
            }
            OrdinaryIkeAuthWireCodec.wipe(packet);
            OrdinaryIkeAuthWireCodec.wipe(plaintext);
            OrdinaryIkeAuthWireCodec.wipe(initiatorChildSpi);
            destroyed = true;
        }
    }

    static final class ResponderResult {
        final byte[] packet;
        final byte[] plaintext;
        final byte[] initiatorChildSpi;
        final byte[] responderChildSpi;
        final int espEncryptionId;
        final boolean nonStandardEd25519Auth;
        private boolean destroyed;

        ResponderResult(
                byte[] packet,
                byte[] plaintext,
                byte[] initiatorChildSpi,
                byte[] responderChildSpi) {
            this(
                    packet,
                    plaintext,
                    initiatorChildSpi,
                    responderChildSpi,
                    OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV);
        }

        ResponderResult(
                byte[] packet,
                byte[] plaintext,
                byte[] initiatorChildSpi,
                byte[] responderChildSpi,
                int espEncryptionId) {
            this(
                    packet,
                    plaintext,
                    initiatorChildSpi,
                    responderChildSpi,
                    espEncryptionId,
                    false);
        }

        ResponderResult(
                byte[] packet,
                byte[] plaintext,
                byte[] initiatorChildSpi,
                byte[] responderChildSpi,
                int espEncryptionId,
                boolean nonStandardEd25519Auth) {
            OrdinaryChildSaCrypto.validateEncryptionId(espEncryptionId);
            this.packet = packet.clone();
            this.plaintext = plaintext.clone();
            this.initiatorChildSpi =
                    initiatorChildSpi.clone();
            this.responderChildSpi =
                    responderChildSpi.clone();
            this.espEncryptionId = espEncryptionId;
            this.nonStandardEd25519Auth = nonStandardEd25519Auth;
        }

        void destroy() {
            if (destroyed) {
                return;
            }
            OrdinaryIkeAuthWireCodec.wipe(packet);
            OrdinaryIkeAuthWireCodec.wipe(plaintext);
            OrdinaryIkeAuthWireCodec.wipe(initiatorChildSpi);
            OrdinaryIkeAuthWireCodec.wipe(responderChildSpi);
            destroyed = true;
        }
    }

    static final class InitiatorResult {
        final byte[] initiatorChildSpi;
        final byte[] responderChildSpi;
        final AppleNetworkRelayInnerAddresses addresses;
        final ResponderMetadata metadata;
        private boolean destroyed;

        InitiatorResult(
                byte[] initiatorChildSpi,
                byte[] responderChildSpi,
                AppleNetworkRelayInnerAddresses addresses,
                ResponderMetadata metadata) {
            this.initiatorChildSpi =
                    initiatorChildSpi.clone();
            this.responderChildSpi =
                    responderChildSpi.clone();
            this.addresses = addresses;
            this.metadata = metadata;
        }

        void destroy() {
            if (destroyed) {
                return;
            }
            OrdinaryIkeAuthWireCodec.wipe(initiatorChildSpi);
            OrdinaryIkeAuthWireCodec.wipe(responderChildSpi);
            addresses.destroy();
            metadata.destroy();
            destroyed = true;
        }
    }

    static final class ResponderMetadata {
        final String deviceName;
        final String buildVersion;
        final String idsDeviceId;
        final int deviceType;
        final boolean keysAfterFirstUnlock;
        final boolean alwaysOnWifi;
        private boolean destroyed;

        ResponderMetadata(
                String deviceName,
                String buildVersion,
                String idsDeviceId,
                int deviceType,
                boolean keysAfterFirstUnlock,
                boolean alwaysOnWifi) {
            this.deviceName = deviceName;
            this.buildVersion = buildVersion;
            this.idsDeviceId = idsDeviceId;
            this.deviceType = deviceType;
            this.keysAfterFirstUnlock =
                    keysAfterFirstUnlock;
            this.alwaysOnWifi = alwaysOnWifi;
        }

        void destroy() {
            destroyed = true;
        }
    }

    private static final class ParsedRequest {
        final byte[] initiatorChildSpi;
        final int espEncryptionId;
        final boolean nonStandardEd25519Auth;

        ParsedRequest(
                byte[] initiatorChildSpi,
                int espEncryptionId,
                boolean nonStandardEd25519Auth) {
            OrdinaryChildSaCrypto.validateEncryptionId(espEncryptionId);
            this.initiatorChildSpi =
                    initiatorChildSpi.clone();
            this.espEncryptionId = espEncryptionId;
            this.nonStandardEd25519Auth = nonStandardEd25519Auth;
        }

        void destroy() {
            OrdinaryIkeAuthWireCodec.wipe(initiatorChildSpi);
        }
    }




}
