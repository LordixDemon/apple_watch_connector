package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import org.junit.Test;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/**
 * Runtime tests for watchOS 11.6.2 (22U95, pairingVersion=24) profile resolution,
 * bulletin compatibility decoupling over S3, and fail-closed pre-commit version validation.
 */
public final class WatchOs11ProtocolProfileRuntimeTest {
    private static final String LOCAL_IDS_UUID = "20314253-6475-8697-a8b9-cadbecfd0e1f";
    private static final String PEER_IDS_UUID = "11111111-2222-4333-8444-555555555555";
    private static final String CB_UUID = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String NR_UUID = "10213243-5465-7687-98a9-bacbdcedfe0f";
    private static final String CLASS_D_SERVICE_ID =
            "idstest/localdelivery/UTunDelivery-Default-Urgent-D";

    private static HalTransportSession newSession(boolean commitAuthorized) {
        BluetoothController noop = new BluetoothController() {
            @Override public void initialize(Callbacks callbacks) {}
            @Override public void sendHciCommand(byte[] command) {}
            @Override public void sendAclData(byte[] packet) {}
            @Override public void close() throws IOException {}
        };
        return new HalTransportSession(
                noop,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                commitAuthorized,
                null);
    }

    @Test
    public void companionProfileResolvesS3AndS4WatchOs11Correctly() {
        List<PairingSessionRecord> records = new ArrayList<>();
        try {
            HalTransportSession s3Session = newSession(false);
            PairingSessionRecord s3Record = createS3Record(records, "22U95", 24);
            s3Session.activePairingSessionRecord = s3Record;
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Session.companionProfile());

            HalTransportSession s4ObservedSession = newSession(false);
            PairingSessionRecord s4Observed = createS4Record(records, "22U95", 24, false);
            s4ObservedSession.activePairingSessionRecord = s4Observed;
            assertEquals(CompanionProtocolProfile.IOS_26_2, s4ObservedSession.companionProfile());

            HalTransportSession s4AdSession = newSession(false);
            s4AdSession.activeWatchSetupMetadata =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    24, 6, 18, false, 0x000b_0602L, null));
            assertEquals(CompanionProtocolProfile.IOS_26_2, s4AdSession.companionProfile());

            HalTransportSession s4Build22Session = newSession(false);
            PairingSessionRecord s4Build22 = createS4Record(records, "22U95", null, false);
            s4Build22Session.activePairingSessionRecord = s4Build22;
            assertEquals(CompanionProtocolProfile.IOS_26_2, s4Build22Session.companionProfile());

            HalTransportSession s4Build24Session = newSession(false);
            PairingSessionRecord s4Build24 = createS4Record(records, "24R365", null, false);
            s4Build24Session.activePairingSessionRecord = s4Build24;
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, s4Build24Session.companionProfile());

            HalTransportSession s4Build23Session = newSession(false);
            PairingSessionRecord s4Build23 = createS4Record(records, "23S55", null, false);
            s4Build23Session.activePairingSessionRecord = s4Build23;
            assertEquals(CompanionProtocolProfile.IOS_26_6, s4Build23Session.companionProfile());
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }
    }

    @Test
    public void compatibility21BulletinsDecouplesFromS3WhenPeerMaxIsObserved() {
        List<PairingSessionRecord> records = new ArrayList<>();
        try {
            // Persisted observedPeerMaximum on S3: ppv=24 -> false, ppv=21 -> true, unknown -> fallback true.
            HalTransportSession s3Persisted24 = newSession(false);
            s3Persisted24.activePairingSessionRecord = createS3Record(records, "22U95", 24);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Persisted24.companionProfile());
            assertFalse(s3Persisted24.idsSession.appServices.usesCompatibility21Bulletins());

            HalTransportSession s3Persisted21 = newSession(false);
            s3Persisted21.activePairingSessionRecord = createS3Record(records, "21S364", 21);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Persisted21.companionProfile());
            assertTrue(s3Persisted21.idsSession.appServices.usesCompatibility21Bulletins());

            HalTransportSession s3Unknown = newSession(false);
            s3Unknown.activePairingSessionRecord = createS3Record(records, "21S364", null);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Unknown.companionProfile());
            assertTrue(s3Unknown.idsSession.appServices.usesCompatibility21Bulletins());

            // Live activeIdsBridge observed peer max takes precedence over S3 profile & persisted record.
            try (NormalLinkIdsSessionBridge bridge24 = createBridgeWithObservedHello(
                    CompanionProtocolProfile.IOS_LEGACY_S3, 24, "11.6.2", "22U95", "Watch6,18")) {
                HalTransportSession liveS3v24 = newSession(false);
                liveS3v24.activePairingSessionRecord = createS3Record(records, "21S364", 21);
                liveS3v24.idsSession.activeIdsBridge = bridge24;
                assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, liveS3v24.companionProfile());
                assertFalse(liveS3v24.idsSession.appServices.usesCompatibility21Bulletins());
            }

            try (NormalLinkIdsSessionBridge bridge21 = createBridgeWithObservedHello(
                    CompanionProtocolProfile.IOS_LEGACY_S3, 21, "10.6.1", "21U580", "Watch5,11")) {
                HalTransportSession liveS3v21 = newSession(false);
                liveS3v21.activePairingSessionRecord = createS3Record(records, "22U95", 24);
                liveS3v21.idsSession.activeIdsBridge = bridge21;
                assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, liveS3v21.companionProfile());
                assertTrue(liveS3v21.idsSession.appServices.usesCompatibility21Bulletins());
            }
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }
    }

    @Test
    public void startPostCommitFailsClosedBeforeDurableCommitOnUnsupportedVersion() throws Exception {
        List<PairingSessionRecord> records = new ArrayList<>();
        try (IdsPair pair = createReadyIdsPair(CompanionProtocolProfile.IOS_LEGACY_S3);
             IdsDeviceInfoExchange readyDeviceInfo = createReadyDeviceInfoExchange()) {
            HalTransportSession session = newSession(true);
            PairingSessionRecord readyToCommit = createS4Record(records, "22U95", null, true);
            session.activePairingSessionRecord = readyToCommit;
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            session.idsSession.idsDeviceInfoExchange = readyDeviceInfo;
            session.idsSession.idsControlReadyObserved = true;
            session.idsSession.idsBootstrapBarrierPassed = true;
            session.postCommit.initialPropertiesReceived = true;

            // Unsupported watchPairingVersion from setup advertisement (23): must fail BEFORE commit.
            session.activeWatchSetupMetadata =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    23, 6, 18, false, 0x000b_0602L, null));

            assertThrows(
                    IllegalArgumentException.class,
                    () -> session.postCommit.startPostCommitIfAuthorized(0x41));
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertFalse(session.activePairingSessionRecord.isPairedCommitIntentPersisted());
            assertNull(session.postCommit.activePostCommitCoordinator);

            // Unsupported watchPairingVersion from live peer Hello (23, no setup ad): must also fail BEFORE commit.
            session.activeWatchSetupMetadata = null;
            injectObservedPeerHello(pair.phoneBridge.ids(), 23, "11.0", "22R349", "Watch6,18");
            assertEquals(Integer.valueOf(23), pair.phoneBridge.observedPeerMaxPairingVersion());

            assertThrows(
                    IllegalArgumentException.class,
                    () -> session.postCommit.startPostCommitIfAuthorized(0x41));
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertFalse(session.activePairingSessionRecord.isPairedCommitIntentPersisted());
            assertNull(session.postCommit.activePostCommitCoordinator);

            // Missing watchPairingVersion (null): returns cleanly without throwing or committing.
            pair.phoneBridge.ids().control.resetConnection();
            assertNull(pair.phoneBridge.observedPeerMaxPairingVersion());
            session.postCommit.startPostCommitIfAuthorized(0x41);
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertFalse(session.activePairingSessionRecord.isPairedCommitIntentPersisted());
            assertNull(session.postCommit.activePostCommitCoordinator);
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }
    }

    private static PairingSessionRecord createS3Record(
            List<PairingSessionRecord> track,
            String build,
            Integer observedMax) {
        byte[] generation = sequence(1, 16);
        byte[] bond = bondRecord();
        try {
            PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                    generation,
                    PairingStrategyId.DIRECT_IPSEC_S3,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    bond,
                    true,
                    0,
                    new byte[8],
                    "Apple Watch",
                    build,
                    "Watch6,18",
                    CB_UUID,
                    NR_UUID,
                    LOCAL_IDS_UUID,
                    null);
            track.add(base);
            PairingSessionRecord controlReady = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.IDS_CONTROL_READY,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    "Watch6,18",
                    build,
                    PEER_IDS_UUID,
                    null);
            track.add(controlReady);
            if (observedMax == null) {
                return controlReady;
            }
            PairingSessionRecord observed =
                    controlReady.withObservedPeerSystem(PEER_IDS_UUID, observedMax, build);
            track.add(observed);
            return observed;
        } finally {
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static PairingSessionRecord createS4Record(
            List<PairingSessionRecord> track,
            String build,
            Integer observedMax,
            boolean advanceToReadyToCommit) {
        SecureRandom random = new SecureRandom();
        byte[] generation = sequence(20, 16);
        byte[] bond = bondRecord();
        BleSecureConnectionsCrypto.LocalOobMaterial localOob = null;
        AppleNetworkRelayPairingMaterial localMaterial = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        BleSecureConnectionsCrypto.LocalOobMaterial peerOob = null;
        AppleNetworkRelayPairingMaterial peerMaterial = null;
        AppleNetworkRelayInnerAddresses peerAddresses = null;
        ApplePairingNotifyPayloads.LocalBatch peerSource = null;
        List<ApplePairingNotifyPayloads.PrivateNotify> peerNotifies = List.of();
        ApplePairingNotifyPayloads.PeerBatch peer = null;
        try {
            localOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            localMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            peerMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            peerAddresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerSource = ApplePairingNotifyPayloads.createLocalBatch(
                    peerOob, peerMaterial, peerAddresses,
                    "Apple Watch Ultra", build, PEER_IDS_UUID);
            List<ApplePairingNotifyPayloads.PrivateNotify> all = peerSource.notifies();
            peerNotifies = new ArrayList<>(all.subList(0, 10));
            for (int i = 10; i < all.size(); i++) {
                all.get(i).destroy();
            }
            peer = ApplePairingNotifyPayloads.parsePeerBatch(peerNotifies);

            PairingSessionRecord current = PairingSessionRecord.createPreSmp(
                    generation,
                    new byte[]{0, 1, 2, 3},
                    localOob,
                    localMaterial,
                    addresses,
                    peer,
                    "Watch6,18",
                    "n199ap",
                    CB_UUID,
                    NR_UUID,
                    LOCAL_IDS_UUID);
            track.add(current);
            current = current.withBluetoothBond(bond);
            track.add(current);
            current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            track.add(current);
            current = current.withClassDEstablished(null);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED);
            track.add(current);
            current = current.markIdsAuthenticationAccepted();
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
            track.add(current);
            if (observedMax != null) {
                current = current.withObservedPeerSystem(current.peerIdsDeviceId(), observedMax, build);
                track.add(current);
            }
            if (advanceToReadyToCommit) {
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY);
                track.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED);
                track.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED);
                track.add(current);
            }
            return current;
        } finally {
            if (peer != null) peer.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : peerNotifies) {
                notify.destroy();
            }
            if (peerSource != null) peerSource.destroy();
            if (peerAddresses != null) peerAddresses.destroy();
            if (peerMaterial != null) peerMaterial.destroy();
            if (peerOob != null) peerOob.destroy();
            if (addresses != null) addresses.destroy();
            if (localMaterial != null) localMaterial.destroy();
            if (localOob != null) localOob.destroy();
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static IdsDeviceInfoExchange createReadyDeviceInfoExchange() {
        SecureRandom random = new SecureRandom();
        byte[] phoneKeys = null;
        byte[] watchKeys = null;
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random)) {
            phoneKeys = phoneId.publicBundle();
            watchKeys = watchId.publicBundle();
            IdsDeviceInfoExchange phone = new IdsDeviceInfoExchange(phoneKeys, LOCAL_IDS_UUID, PEER_IDS_UUID, false);
            try (IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, PEER_IDS_UUID, LOCAL_IDS_UUID, false)) {
                byte[] phoneReq = phone.begin();
                byte[] watchReq = watch.begin();
                byte[] phoneReply = phone.accept(watchReq);
                byte[] watchReply = watch.accept(phoneReq);
                phone.onResponseQueued(1L);
                phone.accept(watchReply);
                phone.onAcknowledgement(CLASS_D_SERVICE_ID, 1L);
                Arrays.fill(phoneReq, (byte) 0);
                Arrays.fill(watchReq, (byte) 0);
                Arrays.fill(phoneReply, (byte) 0);
                Arrays.fill(watchReply, (byte) 0);
            }
            assertTrue(phone.ready());
            return phone;
        } finally {
            if (phoneKeys != null) Arrays.fill(phoneKeys, (byte) 0);
            if (watchKeys != null) Arrays.fill(watchKeys, (byte) 0);
        }
    }

    private static NormalLinkIdsSessionBridge createBridgeWithObservedHello(
            CompanionProtocolProfile localProfile,
            int peerMaxVersion,
            String peerProductVersion,
            String peerBuild,
            String peerModel) {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator ids = null;
        try {
            pipe = createDummyPipe(random, addresses);
            ids = new IdsModernSessionCoordinator(
                    random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
            ids.useProfile(localProfile);
            injectObservedPeerHello(ids, peerMaxVersion, peerProductVersion, peerBuild, peerModel);
            NormalLinkIdsSessionBridge bridge = new NormalLinkIdsSessionBridge(pipe, ids);
            pipe = null;
            ids = null;
            return bridge;
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
            if (pipe != null) pipe.close();
            if (ids != null) ids.close();
        }
    }

    private static void injectObservedPeerHello(
            IdsModernSessionCoordinator ids,
            int peerMaxVersion,
            String peerProductVersion,
            String peerBuild,
            String peerModel) {
        if (ids.control == null) {
            ids.control = ids.newControlSession();
        } else {
            ids.control.resetConnection();
        }
        byte[] localHello = ids.control.startHello();
        Arrays.fill(localHello, (byte) 0);
        IdsControlChannelCodec.HelloMessage peerHello = new IdsControlChannelCodec.HelloMessage(
                "5",
                "Watch OS",
                peerProductVersion,
                peerBuild,
                peerModel,
                peerMaxVersion,
                peerMaxVersion,
                peerMaxVersion,
                UUID.randomUUID(),
                UUID.fromString(PEER_IDS_UUID),
                0x3ffL,
                17);
        byte[] framed = null;
        try {
            framed = IdsControlChannelCodec.encodeFramed(peerHello);
            List<IdsControlChannelCodec.Message> decoded = ids.control.acceptTcpBytes(framed);
            for (IdsControlChannelCodec.Message msg : decoded) {
                msg.destroy();
            }
        } finally {
            peerHello.destroy();
            if (framed != null) Arrays.fill(framed, (byte) 0);
        }
    }

    private static final class IdsPair implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final IdsModernSessionCoordinator watchIds;

        IdsPair(NormalLinkIdsSessionBridge phoneBridge, IdsModernSessionCoordinator watchIds) {
            this.phoneBridge = phoneBridge;
            this.watchIds = watchIds;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchIds.close();
        }
    }

    private static IdsPair createReadyIdsPair(CompanionProtocolProfile profile) {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator phoneIds = null;
        IdsModernSessionCoordinator watchIds = null;
        try {
            pipe = createDummyPipe(random, addresses);
            phoneIds = new IdsModernSessionCoordinator(
                    random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
            phoneIds.useProfile(profile);
            watchIds = new IdsModernSessionCoordinator(
                    random, 300L, remoteD, localD, remoteC, localC, PEER_IDS_UUID, true);
            watchIds.useProfile(profile);

            try (IdsModernSessionCoordinator.Output start = phoneIds.startControl()) {
                pumpIds(phoneIds, watchIds, start);
            }
            try (IdsModernSessionCoordinator.Output classD = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_D_SERVICE)) {
                pumpIds(phoneIds, watchIds, classD);
            }
            try (IdsModernSessionCoordinator.Output classC = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE)) {
                pumpIds(phoneIds, watchIds, classC);
            }
            assertTrue(phoneIds.dataLanesReadyForApplication());
            NormalLinkIdsSessionBridge bridge = new NormalLinkIdsSessionBridge(pipe, phoneIds);
            pipe = null;
            phoneIds = null;
            IdsModernSessionCoordinator watch = watchIds;
            watchIds = null;
            return new IdsPair(bridge, watch);
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
            if (pipe != null) pipe.close();
            if (phoneIds != null) phoneIds.close();
            if (watchIds != null) watchIds.close();
        }
    }

    private static void pumpIds(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initial) {
        ArrayDeque<Packet> queue = new ArrayDeque<>();
        enqueue(queue, true, initial);
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 500) {
                throw new AssertionError("IDS loopback did not converge");
            }
            Packet next = queue.removeFirst();
            IdsModernSessionCoordinator receiver = next.toWatch ? watch : phone;
            try (IdsModernSessionCoordinator.Output reply = receiver.accept(next.dataClass, next.packet)) {
                enqueue(queue, !next.toWatch, reply);
            } finally {
                Arrays.fill(next.packet, (byte) 0);
            }
        }
    }

    private static void enqueue(
            ArrayDeque<Packet> queue,
            boolean toWatch,
            IdsModernSessionCoordinator.Output output) {
        for (IdsModernSessionCoordinator.RoutedPacket routed : output.packets()) {
            queue.addLast(new Packet(toWatch, routed.dataClass, routed.clearIpv6Packet()));
        }
    }

    private static final class Packet {
        final boolean toWatch;
        final OrdinaryIkeAuth.DataClass dataClass;
        final byte[] packet;

        Packet(boolean toWatch, OrdinaryIkeAuth.DataClass dataClass, byte[] packet) {
            this.toWatch = toWatch;
            this.dataClass = dataClass;
            this.packet = packet;
        }
    }

    private static NormalLinkPipeSession createDummyPipe(
            SecureRandom random,
            AppleNetworkRelayInnerAddresses addresses) {
        AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
        AppleNetworkRelayPairingMaterial peerMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] localSnapshot = localMat.privateSnapshot();
        byte[] peerIdentity = peerMat.identityPayload();
        byte[] peerClassD = peerMat.classDPublicKeysPayload();
        byte[] peerClassC = peerMat.classCPublicKeysPayload();
        byte[] localUuid = sequence(40, 16);
        byte[] remoteUuid = sequence(60, 16);
        byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
        byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
        OrdinaryIkeAuth.PeerMaterial peer =
                OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassD, peerClassC);
        AppleNetworkRelayPairingMaterial classDMat = null;
        AppleNetworkRelayPairingMaterial classCMat = null;
        OrdinaryClassDSession classD = null;
        OrdinaryClassDSession classC = null;
        AppleNetworkRelayInnerAddresses copy = null;
        try {
            classDMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classCMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            OrdinaryIkeAuth.ResponderProfile responderProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "iPhone", "23C54", LOCAL_IDS_UUID, 1, true, true);
            classD = OrdinaryClassDSession.create(
                    random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classDMat, peer.copy(), localPrelude, remotePrelude, responderProfile);
            classDMat = null;
            classC = OrdinaryClassDSession.createClassC(
                    random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classCMat, peer.copy(), localPrelude, remotePrelude, responderProfile);
            classCMat = null;
            byte[] id = addresses.initiatorClassD();
            byte[] rd = addresses.responderClassD();
            byte[] ic = addresses.initiatorClassC();
            byte[] rc = addresses.responderClassC();
            try {
                copy = AppleNetworkRelayInnerAddresses.fromAuthoritative(id, rd, ic, rc);
            } finally {
                Arrays.fill(id, (byte) 0);
                Arrays.fill(rd, (byte) 0);
                Arrays.fill(ic, (byte) 0);
                Arrays.fill(rc, (byte) 0);
            }
            NormalLinkPipeSession pipe = new NormalLinkPipeSession(
                    new L2capErtmSession(0x40, 0x41, false),
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    localPrelude,
                    remotePrelude,
                    copy,
                    classD,
                    classC);
            copy = null;
            classD = null;
            classC = null;
            return pipe;
        } finally {
            peer.destroy();
            localMat.destroy();
            peerMat.destroy();
            Arrays.fill(localSnapshot, (byte) 0);
            Arrays.fill(peerIdentity, (byte) 0);
            Arrays.fill(peerClassD, (byte) 0);
            Arrays.fill(peerClassC, (byte) 0);
            Arrays.fill(localUuid, (byte) 0);
            Arrays.fill(remoteUuid, (byte) 0);
            Arrays.fill(localPrelude, (byte) 0);
            Arrays.fill(remotePrelude, (byte) 0);
            if (classDMat != null) classDMat.destroy();
            if (classCMat != null) classCMat.destroy();
            if (copy != null) copy.destroy();
            if (classD != null) classD.close();
            if (classC != null) classC.close();
        }
    }

    private static byte[] bondRecord() {
        return BluetoothBondSecretRecord.encode(
                0,
                sequence(1, 6),
                1,
                sequence(11, 6),
                0,
                sequence(21, 6),
                sequence(31, 16),
                sequence(51, 16),
                sequence(71, 16),
                16);
    }

    private static byte[] sequence(int first, int length) {
        byte[] output = new byte[length];
        for (int i = 0; i < output.length; i++) {
            output[i] = (byte) (first + i);
        }
        return output;
    }
}
