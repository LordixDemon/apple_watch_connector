package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Multi-session Strategy 3 {@code terminusLink} responder and key/ESP state machine.
 *
 * <p>Multiplexes the initial OOBK pairing SA (PSK auth + legacy private notifies
 * {@code 0xC4EB..0xC67C}), the Watch's {@code INFORMATIONAL id=2} private-notify
 * response, subsequent ordinary Class-D/Class-C IKEv2 SAs (no {@code IKE_INTERMEDIATE},
 * {@code msgId=1}), and ESP decryption over one persistent ERTM L2CAP pipe.</p>
 */
final class LegacyS3PipeSession implements AutoCloseable {
    static final class StepOutcome {
        final String summary;
        final String authMatchLabel;
        final byte[] relayResponseFrame;
        final boolean pairingKeysReady;
        final boolean classDEstablished;
        final boolean classCEstablished;

        StepOutcome(
                String summary,
                String authMatchLabel,
                byte[] relayResponseFrame,
                boolean pairingKeysReady,
                boolean classDEstablished,
                boolean classCEstablished) {
            this.summary = summary;
            this.authMatchLabel = authMatchLabel;
            this.relayResponseFrame = relayResponseFrame;
            this.pairingKeysReady = pairingKeysReady;
            this.classDEstablished = classDEstablished;
            this.classCEstablished = classCEstablished;
        }

        void wipeResponse() {
            if (relayResponseFrame != null) {
                Arrays.fill(relayResponseFrame, (byte) 0);
            }
        }
    }

    private final SecureRandom random;
    private final AppleNetworkRelayPairingMaterial localMaterial;
    private final AppleNetworkRelayInnerAddresses addresses;
    private final byte[] localPrelude;
    private final String deviceName;
    private final String buildVersion;
    private final String idsDeviceId;
    private final OrdinaryIkeAuth.ResponderProfile responderProfile;
    private final NetworkRelayPacketCodec.StreamDecoder relayDecoder;

    private record DeferredOrdinaryAuth(
            long spiKey,
            LegacyTerminusIkeCodec.DecryptedPacket packet) {}

    private static final int MAX_ORDINARY_SESSIONS_BY_SPI = 16;
    private static final int MAX_DEFERRED_ORDINARY_AUTH = 4;
    private static final int MAX_UNKNOWN_NOTIFY_LOGS = 16;

    private final LinkedHashMap<Long, LegacyTerminusIkeCodec.ResponderSession> sessionsBySpi = new LinkedHashMap<>();
    private final LinkedHashMap<Long, LegacyTerminusIkeCodec.DecryptedPacket> deferredOrdinaryAuthBySpi = new LinkedHashMap<>();
    private long pairingSpiKey = Long.MIN_VALUE;
    private LegacyTerminusIkeCodec.ResponderSession pairingSession;
    private OrdinaryIkeAuth.PeerMaterial peerMaterial;
    private byte[] remotePrelude;
    private byte[] remoteIdentity48;
    private byte[] remoteClassD64;
    private byte[] remoteClassC64;
    private byte[] remoteClassD70;
    private byte[] remoteClassC70;
    private byte[] remoteClassA64;
    private String watchDeviceName;
    private String watchBuildVersion;
    private String watchIdsDeviceId;
    private int watchTerminusVersion = -1;
    private long classDSpiKey = Long.MIN_VALUE;
    private long classCSpiKey = Long.MIN_VALUE;
    private IkeV2SessionCrypto.IkeSaKeys classDIkeKeys;
    private IkeV2SessionCrypto.IkeSaKeys classCIkeKeys;
    private byte[] classDInitSpi;
    private byte[] classDRespSpi;
    private byte[] classCInitSpi;
    private byte[] classCRespSpi;
    private int classDNextRemoteMsgId = 2;
    private int classCNextRemoteMsgId = 2;
    private boolean classAIdentityAnswered;
    private OrdinaryChildSaCrypto.ChildSaKeys classDKeys;
    private OrdinaryChildSaCrypto.ChildSaKeys classCKeys;
    private OrdinaryChildSaCrypto.EspSession classDEsp;
    private OrdinaryChildSaCrypto.EspSession classCEsp;
    private int classDEspEncryptionId = OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV;
    private int classCEspEncryptionId = OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV;
    private final boolean skipPairingSa;
    private boolean handoffTaken;
    private boolean closed;

    LegacyS3PipeSession(
            SecureRandom random,
            byte[] localPrelude,
            String deviceName,
            String buildVersion,
            String idsDeviceId) {
        this(random, localPrelude, null, deviceName, buildVersion, idsDeviceId);
    }

    LegacyS3PipeSession(
            SecureRandom random,
            byte[] localPrelude,
            byte[] remotePrelude,
            String deviceName,
            String buildVersion,
            String idsDeviceId) {
        if (random == null || localPrelude == null || deviceName == null || buildVersion == null) {
            throw new IllegalArgumentException("Legacy S3 pipe configuration is incomplete");
        }
        this.random = random;
        this.localMaterial = AppleNetworkRelayPairingMaterial.generateWithClassA(random);
        this.addresses = AppleNetworkRelayInnerAddresses.generate(random);
        this.localPrelude = localPrelude.clone();
        if (remotePrelude != null) {
            NrLinkBluetoothPrelude.parse(remotePrelude);
            this.remotePrelude = remotePrelude.clone();
        } else {
            this.remotePrelude = null;
        }
        this.deviceName = deviceName;
        this.buildVersion = buildVersion;
        this.idsDeviceId = idsDeviceId;
        this.skipPairingSa = false;
        this.responderProfile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                addresses, this.localPrelude, deviceName, buildVersion, idsDeviceId,
                ApplePairingNotifyPayloads.COMPANION_DEVICE_TYPE, true, true);
        byte[] initD = addresses.initiatorClassD();
        byte[] respD = addresses.responderClassD();
        try {
            this.relayDecoder = new NetworkRelayPacketCodec.StreamDecoder(initD, respD);
        } finally {
            Arrays.fill(initD, (byte) 0);
            Arrays.fill(respD, (byte) 0);
        }
    }

    private LegacyS3PipeSession(
            SecureRandom random,
            byte[] localPrelude,
            byte[] remotePrelude,
            AppleNetworkRelayPairingMaterial localMaterial,
            OrdinaryIkeAuth.PeerMaterial peerMaterial,
            AppleNetworkRelayInnerAddresses addresses,
            OrdinaryIkeAuth.ResponderProfile responderProfile) {
        if (random == null
                || localPrelude == null
                || remotePrelude == null
                || localMaterial == null
                || peerMaterial == null
                || addresses == null
                || responderProfile == null) {
            throw new IllegalArgumentException("Legacy S3 reconnect pipe configuration is incomplete");
        }
        NrLinkBluetoothPrelude.parse(localPrelude);
        NrLinkBluetoothPrelude.parse(remotePrelude);
        this.random = random;
        this.localMaterial = localMaterial;
        this.addresses = addresses;
        this.localPrelude = localPrelude.clone();
        this.remotePrelude = remotePrelude.clone();
        this.deviceName = null;
        this.buildVersion = null;
        this.idsDeviceId = null;
        this.skipPairingSa = true;
        this.responderProfile = responderProfile;
        this.peerMaterial = peerMaterial;
        byte[] initD = addresses.initiatorClassD();
        byte[] respD = addresses.responderClassD();
        try {
            this.relayDecoder = new NetworkRelayPacketCodec.StreamDecoder(initD, respD);
        } finally {
            Arrays.fill(initD, (byte) 0);
            Arrays.fill(respD, (byte) 0);
        }
    }

    static LegacyS3PipeSession forReconnect(
            SecureRandom random,
            byte[] localPrelude,
            byte[] remotePrelude,
            AppleNetworkRelayPairingMaterial localMaterial,
            OrdinaryIkeAuth.PeerMaterial peerMaterial,
            AppleNetworkRelayInnerAddresses addresses,
            OrdinaryIkeAuth.ResponderProfile responderProfile) {
        return new LegacyS3PipeSession(
                random,
                localPrelude,
                remotePrelude,
                localMaterial,
                peerMaterial,
                addresses,
                responderProfile);
    }

    synchronized boolean pairingKeysReady() {
        return peerMaterial != null;
    }

    synchronized boolean classDEstablished() {
        return classDEsp != null;
    }

    synchronized boolean classCEstablished() {
        return classCEsp != null;
    }

    /** True once the Watch's Identity (Class A) IKE_AUTH has been answered. */
    synchronized boolean classAIdentityAnswered() {
        return classAIdentityAnswered;
    }

    /** True when this session holds local Class-A keys to answer the identity SA. */
    synchronized boolean supportsClassAIdentity() {
        return localMaterial.hasClassA();
    }

    synchronized StepOutcome acceptInboundSdu(byte[] relaySdu, LegacyTerminusPskAuth.Material authMaterial) {
        return acceptInboundSdu(relaySdu, authMaterial, null, null);
    }

    synchronized List<StepOutcome> drainDeferredOrdinaryAuth() {
        return drainDeferredOrdinaryAuth(null, null);
    }

    synchronized List<StepOutcome> drainDeferredOrdinaryAuth(
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        if (closed) {
            throw new IllegalStateException("LegacyS3PipeSession is closed");
        }
        if (peerMaterial == null || deferredOrdinaryAuthBySpi.isEmpty()) {
            return List.of();
        }
        List<DeferredOrdinaryAuth> pending = new ArrayList<>(deferredOrdinaryAuthBySpi.size());
        for (Map.Entry<Long, LegacyTerminusIkeCodec.DecryptedPacket> entry : deferredOrdinaryAuthBySpi.entrySet()) {
            pending.add(new DeferredOrdinaryAuth(entry.getKey(), entry.getValue()));
        }
        List<StepOutcome> outcomes = new ArrayList<>(pending.size());
        deferredOrdinaryAuthBySpi.clear();
        try {
            for (DeferredOrdinaryAuth item : pending) {
                LegacyTerminusIkeCodec.ResponderSession session = sessionsBySpi.get(item.spiKey());
                if (session == null || item.packet() == null) {
                    continue;
                }
                try {
                    StepOutcome outcome = processDecryptedOrdinaryAuth(
                            item.spiKey(), session, item.packet(), liveClassD, liveClassC);
                    if (outcome != null) {
                        outcomes.add(outcome);
                    }
                } catch (IllegalArgumentException e) {
                    outcomes.add(new StepOutcome(
                            "ORDINARY IKE_AUTH rejected: " + e.getMessage(),
                            null, null,
                            peerMaterial != null, classDEsp != null, classCEsp != null));
                }
            }
            return outcomes;
        } catch (Throwable t) {
            for (StepOutcome outcome : outcomes) {
                outcome.wipeResponse();
            }
            throw t;
        } finally {
            for (DeferredOrdinaryAuth item : pending) {
                wipeNullable(item.packet());
            }
        }
    }

    synchronized StepOutcome acceptPostHandoffIke(
            byte[] ikePacket,
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        if (closed) {
            throw new IllegalStateException("LegacyS3PipeSession is closed");
        }
        if (ikePacket == null || ikePacket.length < 28 || ikePacket.length > 0xffff) {
            return null;
        }
        byte[] relaySdu = NetworkRelayPacketCodec.encodeIke(ikePacket);
        try {
            return acceptInboundSdu(relaySdu, null, liveClassD, liveClassC);
        } finally {
            Arrays.fill(relaySdu, (byte) 0);
        }
    }

    private StepOutcome acceptInboundSdu(
            byte[] relaySdu,
            LegacyTerminusPskAuth.Material authMaterial,
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        if (closed) {
            throw new IllegalStateException("LegacyS3PipeSession is closed");
        }
        if (relaySdu == null || relaySdu.length < 3) {
            return null;
        }
        int relayType = relaySdu[0] & 0xff;
        if (relayType == 4 && relaySdu.length >= 3 + 28) {
            int exchange = relaySdu[3 + 18] & 0xff;
            int flags = relaySdu[3 + 19] & 0xff;
            if (exchange == 34 && (flags & 0x08) != 0) {
                return handleSaInitRequest(relaySdu);
            }
            return handleProtectedIkeSdu(relaySdu, authMaterial, liveClassD, liveClassC);
        }
        return handleDataSdu(relaySdu);
    }

    private StepOutcome handleSaInitRequest(byte[] relaySdu) {
        try {
            long spiKey = LegacyTerminusIkeCodec.extractInitiatorSpiKey(relaySdu);
            LegacyTerminusIkeCodec.ResponderSession existing = sessionsBySpi.get(spiKey);
            if (existing != null && !existing.ikeAuthResponded()) {
                String roleLabel = (existing == pairingSession) ? "PAIRING" : "ORDINARY";
                return new StepOutcome(
                        "IKE_SA_INIT RSP (" + roleLabel + " retransmit) " + existing.summary(),
                        null,
                        existing.relayResponseFrame(),
                        peerMaterial != null,
                        classDEsp != null,
                        classCEsp != null);
            }
            LegacyTerminusIkeCodec.ResponderSession session =
                    LegacyTerminusIkeCodec.respondToSaInit(random, relaySdu);
            boolean replacingPairing = (pairingSession != null && spiKey == pairingSpiKey);
            while (!sessionsBySpi.containsKey(spiKey) && sessionsBySpi.size() >= MAX_ORDINARY_SESSIONS_BY_SPI) {
                var eldest = sessionsBySpi.entrySet().iterator();
                boolean evicted = false;
                while (eldest.hasNext()) {
                    Map.Entry<Long, LegacyTerminusIkeCodec.ResponderSession> candidate = eldest.next();
                    if (candidate.getValue() == pairingSession) {
                        continue;
                    }
                    wipeNullable(deferredOrdinaryAuthBySpi.remove(candidate.getKey()));
                    candidate.getValue().close();
                    eldest.remove();
                    evicted = true;
                    break;
                }
                if (!evicted) {
                    break;
                }
            }
            LegacyTerminusIkeCodec.ResponderSession old = sessionsBySpi.put(spiKey, session);
            if (old != null) {
                old.close();
            }
            wipeNullable(deferredOrdinaryAuthBySpi.remove(spiKey));
            boolean isPairing = !skipPairingSa && (pairingSession == null || replacingPairing);
            if (isPairing) {
                pairingSession = session;
                pairingSpiKey = spiKey;
            }
            String roleLabel = isPairing ? "PAIRING" : "ORDINARY";
            return new StepOutcome(
                    "IKE_SA_INIT RSP (" + roleLabel + ") " + session.summary(),
                    null,
                    session.relayResponseFrame(),
                    peerMaterial != null,
                    classDEsp != null,
                    classCEsp != null);
        } catch (Exception e) {
            return new StepOutcome(
                    "IKE_SA_INIT SKIPPED: " + e.getMessage(),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        }
    }

    private StepOutcome handleProtectedIkeSdu(
            byte[] relaySdu,
            LegacyTerminusPskAuth.Material authMaterial,
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        long spiKey = LegacyTerminusIkeCodec.extractInitiatorSpiKey(relaySdu);
        LegacyTerminusIkeCodec.ResponderSession session = sessionsBySpi.get(spiKey);
        if (session == null) {
            return new StepOutcome(
                    "IKE_PROTECTED unknown SPI",
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        }
        if (session == pairingSession) {
            return handlePairingProtectedSdu(session, relaySdu, authMaterial);
        }
        return handleOrdinaryProtectedSdu(spiKey, session, relaySdu, liveClassD, liveClassC);
    }

    private StepOutcome handlePairingProtectedSdu(
            LegacyTerminusIkeCodec.ResponderSession session,
            byte[] relaySdu,
            LegacyTerminusPskAuth.Material authMaterial) {
        if (!session.ikeAuthResponded()) {
            List<LegacyTerminusIkeCodec.NotifyItem> extras = buildCompanionLegacyPrivateNotifies();
            try {
                LegacyTerminusIkeCodec.ProtectedSduOutcome outcome =
                        session.acceptProtectedInitiatorSdu(random, relaySdu, authMaterial, extras);
                if (outcome == null) {
                    return null;
                }
                return new StepOutcome(
                        "PAIRING " + outcome.summary(),
                        outcome.authMatchLabel(),
                        outcome.relayResponseFrame(),
                        peerMaterial != null,
                        classDEsp != null,
                        classCEsp != null);
            } finally {
                for (LegacyTerminusIkeCodec.NotifyItem item : extras) {
                    item.wipe();
                }
            }
        }

        LegacyTerminusIkeCodec.DecryptedPacket dec = session.decryptProtectedInitiatorPacket(relaySdu);
        if (dec == null) {
            return null;
        }
        try {
            if (dec.exchange() == 37 && (dec.flags() & 0x08) != 0) {
                List<LegacyTerminusIkeCodec.NotifyItem> notifies =
                        LegacyTerminusIkeCodec.parseNotifyPayloads(dec.firstInnerPayload(), dec.plaintext());
                try {
                    String watchSummary = processWatchPairingNotifies(notifies);
                    byte[] ackFrame = session.encryptProtectedResponderRelaySdu(
                            random, 37, dec.msgId(), 0, new byte[0]);
                    return new StepOutcome(
                            "PAIRING_NOTIFIES_RX " + watchSummary,
                            null,
                            ackFrame,
                            peerMaterial != null,
                            classDEsp != null,
                            classCEsp != null);
                } finally {
                    for (LegacyTerminusIkeCodec.NotifyItem item : notifies) {
                        item.wipe();
                    }
                }
            }
            return new StepOutcome(
                    "PAIRING " + LegacyTerminusIkeCodec.formatProtectedSummaryPublic(
                            dec.exchange(), dec.flags(), dec.msgId(), dec.firstInnerPayload(), dec.plaintext()),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        } finally {
            dec.wipe();
        }
    }

    private void bufferDeferredOrdinaryAuth(long spiKey, LegacyTerminusIkeCodec.DecryptedPacket packet) {
        wipeNullable(deferredOrdinaryAuthBySpi.remove(spiKey));
        while (deferredOrdinaryAuthBySpi.size() >= MAX_DEFERRED_ORDINARY_AUTH) {
            var eldest = deferredOrdinaryAuthBySpi.entrySet().iterator();
            if (!eldest.hasNext()) {
                break;
            }
            wipeNullable(eldest.next().getValue());
            eldest.remove();
        }
        deferredOrdinaryAuthBySpi.put(spiKey, packet);
    }

    private StepOutcome processDecryptedOrdinaryAuth(
            long spiKey,
            LegacyTerminusIkeCodec.ResponderSession session,
            LegacyTerminusIkeCodec.DecryptedPacket dec,
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        if (OrdinaryIkeAuth.isClassARequest(dec.firstInnerPayload(), dec.plaintext())) {
            if (!localMaterial.hasClassA()) {
                // Records persisted before Class-A existed cannot answer the
                // optional Class-A identity SA; ignore it as the pre-patch
                // session did and keep the routed D/C lanes alive.
                return new StepOutcome(
                        "ORDINARY IKE_AUTH ignoring optional ClassA session",
                        null, null, true, classDEsp != null, classCEsp != null);
            }
            return processClassAIdentityAuth(spiKey, session, dec);
        }
        try {
            OrdinaryIkeAuth.DataClass dataClass =
                    OrdinaryIkeAuth.detectRequestedDataClass(dec.firstInnerPayload(), dec.plaintext());
            if (dataClass == null) {
                return new StepOutcome(
                        "ORDINARY IKE_AUTH unknown IDr service class",
                        null, null, true, classDEsp != null, classCEsp != null);
            }
            IkeV2SessionCrypto.IkeSaKeys keys = session.toIkeSaKeys();
            byte[] initSaInit = session.initiatorSaInitRaw();
            byte[] respSaInit = session.responderSaInitRaw();
            OrdinaryIkeAuth.ResponderResult result = null;
            try {
                boolean allowNonStandardAuth = watchTerminusVersion > 0
                        ? watchTerminusVersion < OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION
                        : !peerMaterial.hasIdentity();
                result = OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                        dataClass, random, localMaterial, peerMaterial, responderProfile,
                        initSaInit, respSaInit, keys,
                        dec.firstInnerPayload(), dec.plaintext(),
                        allowNonStandardAuth);
                installChildSa(
                        spiKey,
                        dataClass, session, result.initiatorChildSpi, result.responderChildSpi,
                        result.espEncryptionId);
                OrdinaryClassDSession targetLive =
                        dataClass == OrdinaryIkeAuth.DataClass.CLASS_D ? liveClassD : liveClassC;
                if (targetLive != null) {
                    targetLive.replaceLegacyS3Sa(
                            session.toIkeSaKeys(),
                            result.initiatorChildSpi,
                            result.responderChildSpi,
                            result.espEncryptionId);
                }
                byte[] respFrame = session.encryptProtectedResponderRelaySdu(
                        random, 35, dec.msgId(), IkeV2Codec.PAYLOAD_NOTIFY, result.plaintext);
                return new StepOutcome(
                        "ORDINARY_IKE_AUTH PASS class=" + dataClass
                                + " encr=" + result.espEncryptionId
                                + " auth=" + (result.nonStandardEd25519Auth ? "nonstd" : "std")
                                + " rspBytes=" + respFrame.length
                                + (targetLive != null ? " replacedLiveSa=true" : ""),
                        null,
                        respFrame,
                        true,
                        classDEsp != null,
                        classCEsp != null);
            } finally {
                if (result != null) {
                    result.destroy();
                }
                keys.destroy();
                Arrays.fill(initSaInit, (byte) 0);
                Arrays.fill(respSaInit, (byte) 0);
            }
        } catch (IllegalArgumentException e) {
            return new StepOutcome(
                    "ORDINARY IKE_AUTH rejected: " + e.getMessage(),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        }
    }

    private StepOutcome handleOrdinaryProtectedSdu(
            long spiKey,
            LegacyTerminusIkeCodec.ResponderSession session,
            byte[] relaySdu,
            OrdinaryClassDSession liveClassD,
            OrdinaryClassDSession liveClassC) {
        LegacyTerminusIkeCodec.DecryptedPacket dec = null;
        try {
            dec = session.decryptProtectedInitiatorPacket(relaySdu);
            if (dec == null) {
                return null;
            }
            if (dec.exchange() == 35 && (dec.flags() & 0x08) != 0) {
                if (peerMaterial == null) {
                    if (dec.msgId() == 1) {
                        bufferDeferredOrdinaryAuth(spiKey, dec);
                        dec = null;
                        return new StepOutcome(
                                "ORDINARY IKE_AUTH deferred (awaiting pairing keys)",
                                null, null, false, classDEsp != null, classCEsp != null);
                    }
                    return new StepOutcome(
                            "ORDINARY IKE_AUTH rejected: unexpected msgId=" + dec.msgId() + " (awaiting pairing keys)",
                            null, null, false, classDEsp != null, classCEsp != null);
                }
                return processDecryptedOrdinaryAuth(spiKey, session, dec, liveClassD, liveClassC);
            }
            if (dec.exchange() == 37 && (dec.flags() & 0x08) != 0) {
                if (spiKey == classDSpiKey) {
                    classDNextRemoteMsgId = Math.max(classDNextRemoteMsgId, dec.msgId() + 1);
                } else if (spiKey == classCSpiKey) {
                    classCNextRemoteMsgId = Math.max(classCNextRemoteMsgId, dec.msgId() + 1);
                }
                String infoSummary = LegacyTerminusIkeCodec.formatProtectedSummaryPublic(
                        dec.exchange(), dec.flags(), dec.msgId(), dec.firstInnerPayload(), dec.plaintext());
                byte[] ackFrame = session.encryptProtectedResponderRelaySdu(
                        random, 37, dec.msgId(), 0, new byte[0]);
                return new StepOutcome(
                        "ORDINARY_INFORMATIONAL_RX " + infoSummary,
                        null,
                        ackFrame,
                        peerMaterial != null,
                        classDEsp != null,
                        classCEsp != null);
            }
            return new StepOutcome(
                    "ORDINARY " + LegacyTerminusIkeCodec.formatProtectedSummaryPublic(
                            dec.exchange(), dec.flags(), dec.msgId(), dec.firstInnerPayload(), dec.plaintext()),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        } catch (Exception e) {
            return new StepOutcome(
                    "ORDINARY_IKE_ERR " + e.getClass().getSimpleName() + ": " + e.getMessage(),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        } finally {
            if (dec != null) {
                dec.wipe();
            }
        }
    }

    private StepOutcome handleDataSdu(byte[] relaySdu) {
        int relayType = relaySdu[0] & 0xff;
        int relayLen = ((relaySdu[1] & 0xff) << 8) | (relaySdu[2] & 0xff);
        int end = Math.min(relaySdu.length, 3 + relayLen);
        byte[] body = Arrays.copyOfRange(relaySdu, 3, end);
        try {
            List<NetworkRelayPacketCodec.DecodedFrame> decodedFrames = List.of();
            if (relayType != NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP
                    && relayType != NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_ECT0
                    && relayType != NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C
                    && relayType != NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C_ECT0) {
                decodedFrames = relayDecoder.push(relaySdu);
            }
            try {
                for (NetworkRelayPacketCodec.DecodedFrame frame : decodedFrames) {
                    byte[] ip = frame.ipPacket;
                    if (ip != null && ip.length >= 48 && ((ip[0] & 0xf0) >>> 4) == 6 && (ip[6] & 0xff) == 50) {
                        OrdinaryIkeAuth.DataClass matchedClass = null;
                        OrdinaryChildSaCrypto.EspSession matchedEsp = null;
                        if (classDEsp != null && classDEsp.matchesInboundSpi(ip, 40)) {
                            matchedClass = OrdinaryIkeAuth.DataClass.CLASS_D;
                            matchedEsp = classDEsp;
                        } else if (classCEsp != null && classCEsp.matchesInboundSpi(ip, 40)) {
                            matchedClass = OrdinaryIkeAuth.DataClass.CLASS_C;
                            matchedEsp = classCEsp;
                        }
                        if (matchedEsp != null) {
                            byte[] clearIp = matchedEsp.decryptIpv6Transport(ip);
                            try {
                                String summary = describeDecryptedIpv6(matchedClass, frame.type, clearIp);
                                return new StepOutcome(
                                        summary, null, null,
                                        peerMaterial != null, classDEsp != null, classCEsp != null);
                            } finally {
                                Arrays.fill(clearIp, (byte) 0);
                            }
                        }
                    }
                }
            } finally {
                for (NetworkRelayPacketCodec.DecodedFrame frame : decodedFrames) {
                    frame.destroy();
                }
            }

            byte[] espPacket = null;
            if (relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP
                    || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_ECT0
                    || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C
                    || relayType == NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP_CLASS_C_ECT0) {
                espPacket = body;
            } else if (relayType == NetworkRelayPacketCodec.TYPE_UNCOMPRESSED_IP
                    && body.length >= 48 && ((body[0] & 0xf0) >>> 4) == 6 && (body[6] & 0xff) == 50) {
                espPacket = Arrays.copyOfRange(body, 40, body.length);
            }
            if (espPacket != null && espPacket.length >= 8 + 16) {
                OrdinaryIkeAuth.DataClass matchedClass = null;
                OrdinaryChildSaCrypto.EspSession matchedEsp = null;
                if (classDEsp != null && classDEsp.matchesInboundSpi(espPacket, 0)) {
                    matchedClass = OrdinaryIkeAuth.DataClass.CLASS_D;
                    matchedEsp = classDEsp;
                } else if (classCEsp != null && classCEsp.matchesInboundSpi(espPacket, 0)) {
                    matchedClass = OrdinaryIkeAuth.DataClass.CLASS_C;
                    matchedEsp = classCEsp;
                }
                if (matchedEsp != null) {
                    OrdinaryChildSaCrypto.DecryptedEsp plain = matchedEsp.decrypt(espPacket);
                    try {
                        String summary = describeDecryptedEsp(matchedClass, relayType, plain);
                        return new StepOutcome(
                                summary, null, null,
                                peerMaterial != null, classDEsp != null, classCEsp != null);
                    } finally {
                        plain.destroy();
                    }
                }
            }
            return new StepOutcome(
                    "DATA_SDU relayType=" + relayType + " len=" + body.length + " (unmatched ESP/control)",
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        } catch (Exception e) {
            return new StepOutcome(
                    "DATA_SDU relayType=" + relayType + " decryptErr=" + e.getMessage(),
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    private static String describeDecryptedIpv6(
            OrdinaryIkeAuth.DataClass dataClass,
            int relayType,
            byte[] clearIp) {
        if (clearIp.length < 40) {
            return "ESP_DECRYPTED class=" + dataClass + " relayType=" + relayType + " ipLen=" + clearIp.length;
        }
        int nextHdr = clearIp[6] & 0xff;
        byte[] upper = Arrays.copyOfRange(clearIp, 40, clearIp.length);
        try {
            if (nextHdr == 6 && upper.length >= 20) {
                int srcPort = ((upper[0] & 0xff) << 8) | (upper[1] & 0xff);
                int dstPort = ((upper[2] & 0xff) << 8) | (upper[3] & 0xff);
                int flags = upper[13] & 0xff;
                return String.format(
                        Locale.US,
                        "ESP_DECRYPTED class=%s relayType=%d next=TCP(%d->%d flags=0x%02X len=%d)",
                        dataClass, relayType, srcPort, dstPort, flags, upper.length);
            }
            if (nextHdr == 58 && upper.length >= 4) {
                int icmpType = upper[0] & 0xff;
                return String.format(
                        Locale.US,
                        "ESP_DECRYPTED class=%s relayType=%d next=ICMPv6(type=%d len=%d)",
                        dataClass, relayType, icmpType, upper.length);
            }
            return String.format(
                    Locale.US,
                    "ESP_DECRYPTED class=%s relayType=%d nextHdr=%d payloadLen=%d",
                    dataClass, relayType, nextHdr, upper.length);
        } finally {
            Arrays.fill(upper, (byte) 0);
        }
    }

    private static String describeDecryptedEsp(
            OrdinaryIkeAuth.DataClass dataClass,
            int relayType,
            OrdinaryChildSaCrypto.DecryptedEsp esp) {
        byte[] p = esp.payload;
        int nextHdr = esp.nextHeader;
        if (nextHdr == 6 && p.length >= 20) {
            int srcPort = ((p[0] & 0xff) << 8) | (p[1] & 0xff);
            int dstPort = ((p[2] & 0xff) << 8) | (p[3] & 0xff);
            int flags = p[13] & 0xff;
            return String.format(
                    Locale.US,
                    "ESP_DECRYPTED class=%s relayType=%d next=TCP(%d->%d flags=0x%02X len=%d)",
                    dataClass, relayType, srcPort, dstPort, flags, p.length);
        }
        return String.format(
                Locale.US,
                "ESP_DECRYPTED class=%s relayType=%d nextHdr=%d payloadLen=%d",
                dataClass, relayType, nextHdr, p.length);
    }

    private void installChildSa(
            long spiKey,
            OrdinaryIkeAuth.DataClass dataClass,
            LegacyTerminusIkeCodec.ResponderSession ikeSession,
            byte[] initiatorChildSpi,
            byte[] responderChildSpi,
            int espEncryptionId) {
        IkeV2SessionCrypto.IkeSaKeys ikeKeysSnapshot = ikeSession.toIkeSaKeys();
        OrdinaryChildSaCrypto.ChildSaKeys derived =
                OrdinaryChildSaCrypto.derive(
                        ikeKeysSnapshot, initiatorChildSpi, responderChildSpi, espEncryptionId);
        OrdinaryChildSaCrypto.EspSession esp = derived.newSession(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
        if (dataClass == OrdinaryIkeAuth.DataClass.CLASS_D) {
            if (classDKeys != null) {
                classDKeys.destroy();
            }
            if (classDEsp != null) {
                classDEsp.destroy();
            }
            if (classDIkeKeys != null) {
                classDIkeKeys.destroy();
            }
            wipeNullable(classDInitSpi);
            wipeNullable(classDRespSpi);
            classDKeys = derived;
            classDEsp = esp;
            classDEspEncryptionId = espEncryptionId;
            classDSpiKey = spiKey;
            classDIkeKeys = ikeKeysSnapshot;
            classDInitSpi = initiatorChildSpi.clone();
            classDRespSpi = responderChildSpi.clone();
        } else {
            if (classCKeys != null) {
                classCKeys.destroy();
            }
            if (classCEsp != null) {
                classCEsp.destroy();
            }
            if (classCIkeKeys != null) {
                classCIkeKeys.destroy();
            }
            wipeNullable(classCInitSpi);
            wipeNullable(classCRespSpi);
            classCKeys = derived;
            classCEsp = esp;
            classCEspEncryptionId = espEncryptionId;
            classCSpiKey = spiKey;
            classCIkeKeys = ikeKeysSnapshot;
            classCInitSpi = initiatorChildSpi.clone();
            classCRespSpi = responderChildSpi.clone();
        }
    }

    /**
     * Answers the Watch's Identity (Class A) {@code IKE_AUTH}. Live watchOS 8
     * (19U512) retries this request every few seconds until the companion
     * responds; while it is pending the Watch never plumbs its IDS keys
     * ("Plumbed classA keys with IDS keys") and its control listener stays
     * down, so control-channel SYNs to :61315 are answered with TCP RST.
     *
     * <p>The reply mirrors the Class D/C responder shape (live capture:
     * Identity SA response SK(729) is byte-count identical to the C/D ones)
     * with {@code IDr = com.apple.networkrelay.companionlink.classA}, the
     * Class-D inner addresses in the CFG reply, and a throwaway Child-SA
     * proposal — the Watch invalidates this SA as soon as its real Class-D
     * session connects (capture: {@code IKEv2Session[3]} invalidated after
     * {@code [5]}), so the derived ESP keys are installed but never routed.</p>
     */
    private StepOutcome processClassAIdentityAuth(
            long spiKey,
            LegacyTerminusIkeCodec.ResponderSession session,
            LegacyTerminusIkeCodec.DecryptedPacket dec) {
        if (dec.msgId() != 1) {
            throw new IllegalArgumentException(
                    "Class-A identity IKE_AUTH Message ID must be 1");
        }
        try {
            boolean allowNonStandardAuth = watchTerminusVersion > 0
                    ? watchTerminusVersion < OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION
                    : !peerMaterial.hasIdentity();
            IkeV2SessionCrypto.IkeSaKeys keys = session.toIkeSaKeys();
            byte[] initSaInit = session.initiatorSaInitRaw();
            byte[] respSaInit = session.responderSaInitRaw();
            OrdinaryIkeAuth.ResponderResult result = null;
            try {
                result = OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                        OrdinaryIkeAuth.DataClass.CLASS_A, random, localMaterial, peerMaterial,
                        responderProfile, initSaInit, respSaInit, keys,
                        dec.firstInnerPayload(), dec.plaintext(),
                        allowNonStandardAuth);
                // Keep the SA bookkeeping without touching the routed D/C lanes:
                // installChildSa only supports D/C, and the Watch discards the
                // identity SA right after its Class-D session supersedes it.
                byte[] respFrame = session.encryptProtectedResponderRelaySdu(
                        random, 35, dec.msgId(), IkeV2Codec.PAYLOAD_NOTIFY, result.plaintext);
                classAIdentityAnswered = true;
                return new StepOutcome(
                        "ORDINARY_IKE_AUTH PASS class=CLASS_A"
                                + " encr=" + result.espEncryptionId
                                + " auth=" + (result.nonStandardEd25519Auth ? "nonstd" : "std")
                                + " rspBytes=" + respFrame.length,
                        null,
                        respFrame,
                        true,
                        classDEsp != null,
                        classCEsp != null);
            } finally {
                if (result != null) {
                    result.destroy();
                }
                keys.destroy();
                Arrays.fill(initSaInit, (byte) 0);
                Arrays.fill(respSaInit, (byte) 0);
            }
        } catch (IllegalArgumentException e) {
            // Dump the payload-type sequence so a shape mismatch with the
            // watch's identity request can be attributed precisely.
            String structure;
            List<OrdinaryIkeAuthWireCodec.Payload> parsedPayloads = null;
            try {
                parsedPayloads = OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        dec.firstInnerPayload(), dec.plaintext());
                StringBuilder types = new StringBuilder();
                for (OrdinaryIkeAuthWireCodec.Payload p : parsedPayloads) {
                    if (types.length() > 0) {
                        types.append(',');
                    }
                    types.append("0x").append(Integer.toHexString(p.type));
                }
                structure = " payloadTypes=[" + types + "]";
            } catch (RuntimeException ignored) {
                structure = " payloadTypes=<unparseable>";
            } finally {
                if (parsedPayloads != null) {
                    OrdinaryIkeAuthWireCodec.destroyPayloads(parsedPayloads);
                }
            }
            return new StepOutcome(
                    "ORDINARY IKE_AUTH ClassA rejected: " + e.getMessage()
                            + structure,
                    null, null,
                    peerMaterial != null, classDEsp != null, classCEsp != null);
        }
    }

    private String processWatchPairingNotifies(List<LegacyTerminusIkeCodec.NotifyItem> notifies) {
        byte[] idPayload = null;
        byte[] classD64 = null;
        byte[] classC64 = null;
        byte[] classA64 = null;
        byte[] parsedRemotePrelude = null;
        boolean hasClassA = false;
        List<String> unknownNotifies = new ArrayList<>();
        int unknownOverflowCount = 0;
        int ver = -1;
        String parsedDeviceName = null;
        String parsedBuildVersion = null;
        String parsedIdsDeviceId = null;
        int be3d = -1;
        int wifi = -1;
        int preludeLen = -1;
        boolean strictVersionEstablished =
                this.watchTerminusVersion >= OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION
                        || (this.watchTerminusVersion <= 0 && this.remoteIdentity48 != null);
        try {
            for (LegacyTerminusIkeCodec.NotifyItem item : notifies) {
                int t = item.type();
                byte[] d = item.data();
                switch (t) {
                    case LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS -> {
                        wipeNullable(classD64);
                        classD64 = d.clone();
                    }
                    case LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS -> {
                        wipeNullable(classC64);
                        classC64 = d.clone();
                    }
                    case LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS -> {
                        if (d.length == AppleNetworkRelayPairingMaterial.RAW_KEY_LENGTH * 2) {
                            hasClassA = true;
                            wipeNullable(classA64);
                            classA64 = d.clone();
                        } else if (unknownNotifies.size() < MAX_UNKNOWN_NOTIFY_LOGS) {
                            unknownNotifies.add("0x" + String.format(Locale.ROOT, "%04X(%d)", t, d.length));
                        } else {
                            unknownOverflowCount++;
                        }
                    }
                    case LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY -> {
                        if (d.length != AppleNetworkRelayPairingMaterial.IDENTITY_PAYLOAD_LENGTH) {
                            throw new IllegalArgumentException("Legacy pairing notify 0xC4AF must be 48 bytes");
                        }
                        wipeNullable(idPayload);
                        idPayload = d.clone();
                    }
                    case ApplePairingNotifyPayloads.TERMINUS_VERSION -> {
                        if (d.length == 2) {
                            int parsedVer = ((d[0] & 0xff) << 8) | (d[1] & 0xff);
                            if (parsedVer < OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION) {
                                if (this.watchTerminusVersion >= OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION) {
                                    throw new IllegalArgumentException(
                                            "Cannot downgrade established Terminus version from "
                                                    + this.watchTerminusVersion
                                                    + " to "
                                                    + parsedVer);
                                }
                                if (strictVersionEstablished) {
                                    throw new IllegalArgumentException(
                                            "Cannot downgrade Terminus version to "
                                                    + parsedVer
                                                    + " after peer identity (0xC4AF) was established");
                                }
                                if (ver >= OrdinaryIkeAuth.STANDARD_ED25519_MIN_TERMINUS_VERSION) {
                                    throw new IllegalArgumentException(
                                            "Cannot downgrade Terminus version within pairing notifies");
                                }
                            }
                            ver = parsedVer;
                        } else if (unknownNotifies.size() < MAX_UNKNOWN_NOTIFY_LOGS) {
                            unknownNotifies.add("0x" + String.format(Locale.ROOT, "%04X(%d)", t, d.length));
                        } else {
                            unknownOverflowCount++;
                        }
                    }
                    case ApplePairingNotifyPayloads.DEVICE_NAME ->
                            parsedDeviceName = new String(d, StandardCharsets.UTF_8);
                    case ApplePairingNotifyPayloads.BUILD_VERSION ->
                            parsedBuildVersion = new String(d, StandardCharsets.UTF_8);
                    case ApplePairingNotifyPayloads.IDS_DEVICE_ID ->
                            parsedIdsDeviceId = new String(d, StandardCharsets.UTF_8);
                    case OrdinaryIkeAuth.NOTIFY_KEYS_AFTER_FIRST_UNLOCK -> be3d = d.length > 0 ? (d[0] & 0xff) : -1;
                    case ApplePairingNotifyPayloads.ALWAYS_ON_WIFI -> wifi = d.length > 0 ? (d[0] & 0xff) : -1;
                    case OrdinaryIkeAuth.NOTIFY_LOCAL_PRELUDE -> {
                        preludeLen = d.length;
                        if (this.remotePrelude == null
                                && parsedRemotePrelude == null
                                && d.length == NrLinkBluetoothPrelude.EXACT_ENCODED_LENGTH) {
                            parsedRemotePrelude = d.clone();
                        }
                    }
                    default -> {
                        if (unknownNotifies.size() < MAX_UNKNOWN_NOTIFY_LOGS) {
                            unknownNotifies.add("0x" + String.format(Locale.ROOT, "%04X(%d)", t, d.length));
                        } else {
                            unknownOverflowCount++;
                        }
                    }
                }
            }
            if (classD64 != null) {
                if (this.remoteIdentity48 != null && idPayload == null) {
                    throw new IllegalArgumentException(
                            "Cannot drop established peer identity (0xC4AF) in subsequent pairing notifies");
                }
                // 0xC4ED (Class-A keys) may arrive in the same batch as
                // 0xC4EB/0xC4EC — live 19U512 sends all three together. Keep
                // whatever this batch captured so the identity IKE_AUTH can
                // be verified against the peer's Class-A Ed25519 key.
                // Do not wipe effectiveClassA64: when classA64 is null it aliases remoteClassA64.
                byte[] effectiveClassA64 = classA64 != null ? classA64 : remoteClassA64;
                OrdinaryIkeAuth.PeerMaterial parsed =
                        OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                                idPayload, classD64, classC64, effectiveClassA64);
                if (peerMaterial != null) {
                    peerMaterial.destroy();
                }
                peerMaterial = parsed;
                if (classA64 != null) {
                    wipeNullable(remoteClassA64);
                    remoteClassA64 = classA64.clone();
                }
                wipeNullable(remoteIdentity48);
                wipeNullable(remoteClassD64);
                wipeNullable(remoteClassC64);
                wipeNullable(remoteClassD70);
                wipeNullable(remoteClassC70);
                remoteIdentity48 = idPayload == null ? null : idPayload.clone();
                remoteClassD64 = classD64.clone();
                remoteClassC64 = (classC64 != null ? classC64 : classD64).clone();
                remoteClassD70 = toModernPublicKeys70(remoteClassD64);
                remoteClassC70 = toModernPublicKeys70(remoteClassC64);
            } else if (classA64 != null) {
                // Class-A keys can arrive in their own notify batch (0xC4ED
                // separate from 0xC4EB/0xC4EC). Only commit and rebuild the
                // peer material when this batch actually carried them, rather
                // than on every subsequent batch.
                if (peerMaterial != null) {
                    if (remoteClassD64 != null) {
                        OrdinaryIkeAuth.PeerMaterial parsed =
                                OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                                        remoteIdentity48, remoteClassD64, remoteClassC64, classA64);
                        peerMaterial.destroy();
                        peerMaterial = parsed;
                        wipeNullable(remoteClassA64);
                        remoteClassA64 = classA64.clone();
                    }
                } else {
                    wipeNullable(remoteClassA64);
                    remoteClassA64 = classA64.clone();
                }
            }
            if (parsedDeviceName != null) {
                watchDeviceName = parsedDeviceName;
            }
            if (parsedBuildVersion != null) {
                watchBuildVersion = parsedBuildVersion;
            }
            if (parsedIdsDeviceId != null) {
                watchIdsDeviceId = parsedIdsDeviceId;
            }
            if (ver > 0) {
                watchTerminusVersion = ver;
            }
            if (parsedRemotePrelude != null) {
                this.remotePrelude = parsedRemotePrelude;
                parsedRemotePrelude = null;
            }
            StringBuilder summary = new StringBuilder(String.format(
                    Locale.US,
                    "ver=%d nameChars=%d build=%s be3d=0x%02X wifi=%d preludeLen=%d hasId=%s hasClassA=%s peerKeysReady=%s",
                    ver, parsedDeviceName == null ? 0 : parsedDeviceName.length(),
                    parsedBuildVersion == null ? "?" : parsedBuildVersion,
                    be3d, wifi, preludeLen, idPayload != null, hasClassA, peerMaterial != null));
            if (!unknownNotifies.isEmpty()) {
                summary.append(" unknown=").append(unknownNotifies);
                if (unknownOverflowCount > 0) {
                    summary.append("(+").append(unknownOverflowCount).append(" more)");
                }
            }
            return summary.toString();
        } finally {
            wipeNullable(idPayload);
            wipeNullable(classD64);
            wipeNullable(classC64);
            wipeNullable(classA64);
            wipeNullable(parsedRemotePrelude);
        }
    }

    private List<LegacyTerminusIkeCodec.NotifyItem> buildCompanionLegacyPrivateNotifies() {
        List<LegacyTerminusIkeCodec.NotifyItem> items = new ArrayList<>(16);
        byte[] d64 = localMaterial.classDPublicKeysLegacyPayload();
        byte[] c64 = localMaterial.classCPublicKeysLegacyPayload();
        byte[] a64 = localMaterial.classAPublicKeysLegacyPayload();
        byte[] id48 = localMaterial.identityPayload();
        byte[] dAddrI = addresses.initiatorClassD();
        byte[] dAddrR = addresses.responderClassD();
        byte[] cAddrI = addresses.initiatorClassC();
        byte[] cAddrR = addresses.responderClassC();
        items.add(new LegacyTerminusIkeCodec.NotifyItem(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, d64));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, c64));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS, a64));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, id48));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0, 20}));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.DEVICE_NAME, deviceName.getBytes(StandardCharsets.UTF_8)));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.BUILD_VERSION, buildVersion.getBytes(StandardCharsets.UTF_8)));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.DEVICE_TYPE, new byte[]{ApplePairingNotifyPayloads.COMPANION_DEVICE_TYPE}));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(OrdinaryIkeAuth.NOTIFY_KEYS_AFTER_FIRST_UNLOCK, new byte[]{(byte) 0x80}));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.ALWAYS_ON_WIFI, new byte[]{1}));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(OrdinaryIkeAuth.NOTIFY_LOCAL_PRELUDE, localPrelude.clone()));
        if (idsDeviceId != null && !idsDeviceId.isEmpty()) {
            items.add(new LegacyTerminusIkeCodec.NotifyItem(
                    ApplePairingNotifyPayloads.IDS_DEVICE_ID, idsDeviceId.getBytes(StandardCharsets.UTF_8)));
        }
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.INNER_INITIATOR_CLASS_D, dAddrI));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.INNER_RESPONDER_CLASS_D, dAddrR));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.INNER_INITIATOR_CLASS_C, cAddrI));
        items.add(new LegacyTerminusIkeCodec.NotifyItem(ApplePairingNotifyPayloads.INNER_RESPONDER_CLASS_C, cAddrR));
        return items;
    }

    synchronized NormalLinkPipeSession detachToNormalLinkPipe(L2capErtmSession ertm) {
        if (closed || handoffTaken) {
            throw new IllegalStateException("Legacy S3 pipe handoff is unavailable");
        }
        if (ertm == null
                || peerMaterial == null
                || remotePrelude == null
                || classDIkeKeys == null
                || classCIkeKeys == null
                || classDInitSpi == null
                || classDRespSpi == null
                || classCInitSpi == null
                || classCRespSpi == null) {
            throw new IllegalStateException(
                    "Legacy S3 pipe has not completed pairing keys and Class D/C setup");
        }
        byte[] localSnapshot = localMaterial.privateSnapshot();
        AppleNetworkRelayPairingMaterial classDLocal = null;
        AppleNetworkRelayPairingMaterial classCLocal = null;
        OrdinaryIkeAuth.PeerMaterial classDPeer = null;
        OrdinaryIkeAuth.PeerMaterial classCPeer = null;
        AppleNetworkRelayInnerAddresses classDAddrs = null;
        AppleNetworkRelayInnerAddresses classCAddrs = null;
        AppleNetworkRelayInnerAddresses pipeAddrs = null;
        OrdinaryIkeAuth.ResponderProfile classDProfile = null;
        OrdinaryIkeAuth.ResponderProfile classCProfile = null;
        OrdinaryClassDSession classD = null;
        OrdinaryClassDSession classC = null;
        try {
            classDLocal = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classCLocal = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classDPeer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    remoteIdentity48, remoteClassD64, remoteClassC64);
            classCPeer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    remoteIdentity48, remoteClassD64, remoteClassC64);
            classDAddrs = copyAddresses();
            classCAddrs = copyAddresses();
            pipeAddrs = copyAddresses();
            classDProfile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, deviceName, buildVersion, idsDeviceId,
                    ApplePairingNotifyPayloads.COMPANION_DEVICE_TYPE, true, true);
            classCProfile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, deviceName, buildVersion, idsDeviceId,
                    ApplePairingNotifyPayloads.COMPANION_DEVICE_TYPE, true, true);

            classD = OrdinaryClassDSession.createPreEstablishedLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_D,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    classDLocal,
                    classDPeer,
                    localPrelude,
                    remotePrelude,
                    classDProfile,
                    classDIkeKeys,
                    classDInitSpi,
                    classDRespSpi,
                    classDAddrs,
                    classDNextRemoteMsgId,
                    classDEspEncryptionId);
            classDLocal = null;
            classDPeer = null;
            classDProfile = null;
            classDAddrs = null;
            classDIkeKeys = null;

            classC = OrdinaryClassDSession.createPreEstablishedLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_C,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    classCLocal,
                    classCPeer,
                    localPrelude,
                    remotePrelude,
                    classCProfile,
                    classCIkeKeys,
                    classCInitSpi,
                    classCRespSpi,
                    classCAddrs,
                    classCNextRemoteMsgId,
                    classCEspEncryptionId);
            classCLocal = null;
            classCPeer = null;
            classCProfile = null;
            classCAddrs = null;
            classCIkeKeys = null;

            NormalLinkPipeSession pipe = NormalLinkPipeSession.resumePreEstablishedLegacyS3(
                    ertm,
                    localPrelude,
                    remotePrelude,
                    pipeAddrs,
                    classD,
                    classC,
                    this);
            classD = null;
            classC = null;
            pipeAddrs = null;
            handoffTaken = true;
            return pipe;
        } finally {
            Arrays.fill(localSnapshot, (byte) 0);
            if (classD != null) classD.close();
            if (classC != null) classC.close();
            if (classDLocal != null) classDLocal.destroy();
            if (classCLocal != null) classCLocal.destroy();
            if (classDPeer != null) classDPeer.destroy();
            if (classCPeer != null) classCPeer.destroy();
            if (classDProfile != null) classDProfile.destroy();
            if (classCProfile != null) classCProfile.destroy();
            if (classDAddrs != null) classDAddrs.destroy();
            if (classCAddrs != null) classCAddrs.destroy();
            if (pipeAddrs != null) pipeAddrs.destroy();
        }
    }

    synchronized PairingSessionRecord promotePairingRecord(PairingSessionRecord current) {
        if (closed || peerMaterial == null) {
            throw new IllegalStateException("Legacy S3 pairing material is unavailable for record promotion");
        }
        byte[] localSnapshot = localMaterial.privateSnapshot();
        byte[] remoteClassA70 = null;
        try {
            remoteClassA70 = toModernPublicKeys70(remoteClassA64);
            return current.withLegacyS3ClassCEstablished(
                    localSnapshot,
                    remoteIdentity48,
                    remoteClassD70,
                    remoteClassC70,
                    remoteClassA70,
                    addresses,
                    watchDeviceName,
                    watchBuildVersion,
                    watchIdsDeviceId);
        } finally {
            Arrays.fill(localSnapshot, (byte) 0);
            wipeNullable(remoteClassA70);
        }
    }

    private AppleNetworkRelayInnerAddresses copyAddresses() {
        byte[] initD = addresses.initiatorClassD();
        byte[] respD = addresses.responderClassD();
        byte[] initC = addresses.initiatorClassC();
        byte[] respC = addresses.responderClassC();
        try {
            return AppleNetworkRelayInnerAddresses.fromAuthoritative(initD, respD, initC, respC);
        } finally {
            Arrays.fill(initD, (byte) 0);
            Arrays.fill(respD, (byte) 0);
            Arrays.fill(initC, (byte) 0);
            Arrays.fill(respC, (byte) 0);
        }
    }

    private static byte[] toModernPublicKeys70(byte[] legacy64) {
        if (legacy64 == null || legacy64.length != 64) {
            return null;
        }
        byte[] ed = Arrays.copyOfRange(legacy64, 0, 32);
        byte[] x = Arrays.copyOfRange(legacy64, 32, 64);
        try {
            return AppleNetworkRelayPairingMaterial.buildModernPublicKeysPayload(ed, x);
        } finally {
            Arrays.fill(ed, (byte) 0);
            Arrays.fill(x, (byte) 0);
        }
    }

    private static void wipeNullable(byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }

    private static void wipeNullable(LegacyTerminusIkeCodec.DecryptedPacket packet) {
        if (packet != null) {
            packet.wipe();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        relayDecoder.close();
        for (LegacyTerminusIkeCodec.DecryptedPacket deferred : deferredOrdinaryAuthBySpi.values()) {
            wipeNullable(deferred);
        }
        deferredOrdinaryAuthBySpi.clear();
        for (LegacyTerminusIkeCodec.ResponderSession session : sessionsBySpi.values()) {
            session.close();
        }
        sessionsBySpi.clear();
        pairingSession = null;
        Arrays.fill(localPrelude, (byte) 0);
        wipeNullable(remotePrelude);
        wipeNullable(remoteIdentity48);
        wipeNullable(remoteClassD64);
        wipeNullable(remoteClassC64);
        wipeNullable(remoteClassD70);
        wipeNullable(remoteClassC70);
        wipeNullable(remoteClassA64);
        wipeNullable(classDInitSpi);
        wipeNullable(classDRespSpi);
        wipeNullable(classCInitSpi);
        wipeNullable(classCRespSpi);
        if (classDIkeKeys != null) {
            classDIkeKeys.destroy();
            classDIkeKeys = null;
        }
        if (classCIkeKeys != null) {
            classCIkeKeys.destroy();
            classCIkeKeys = null;
        }
        localMaterial.destroy();
        addresses.destroy();
        responderProfile.destroy();
        if (peerMaterial != null) {
            peerMaterial.destroy();
            peerMaterial = null;
        }
        if (classDKeys != null) {
            classDKeys.destroy();
            classDKeys = null;
        }
        if (classCKeys != null) {
            classCKeys.destroy();
            classCKeys = null;
        }
        if (classDEsp != null) {
            classDEsp.destroy();
            classDEsp = null;
        }
        if (classCEsp != null) {
            classCEsp.destroy();
            classCEsp = null;
        }
    }
}
