package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Runtime tests for watchOS 11.6.2 (22U95, pairingVersion=24) profile resolution,
 * bulletin compatibility decoupling over S3, and fail-closed pre-commit version validation.
 */
public final class WatchOs11ProtocolProfileRuntimeTest {
    private static final String LOCAL_IDS_UUID = IdsRuntimeTestPair.LOCAL_IDS_UUID;
    private static final String PEER_IDS_UUID = IdsRuntimeTestPair.PEER_IDS_UUID;
    private static final String CB_UUID = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String NR_UUID = "10213243-5465-7687-98a9-bacbdcedfe0f";
    private static final String CLASS_D_SERVICE_ID =
            "idstest/localdelivery/UTunDelivery-Default-Urgent-D";

    private static HalTransportSession newSession(boolean commitAuthorized) {
        return IdsRuntimeTestPair.newSession(null, commitAuthorized);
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
    public void companionProfileResolvesLegacyS3Pre8AndStandardByBuildAndObservedMaximum() {
        List<PairingSessionRecord> records = new ArrayList<>();
        try {
            HalTransportSession build18 = newSession(false);
            build18.activePairingSessionRecord = createS3Record(records, "18U80", null);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, build18.companionProfile());

            HalTransportSession build17 = newSession(false);
            build17.activePairingSessionRecord = createS3Record(records, "17R575", null);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, build17.companionProfile());

            HalTransportSession build21 = newSession(false);
            build21.activePairingSessionRecord = createS3Record(records, "21S651", null);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, build21.companionProfile());

            HalTransportSession obs15 = newSession(false);
            obs15.activePairingSessionRecord = createS3Record(records, "21S651", 15);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, obs15.companionProfile());

            HalTransportSession obs22 = newSession(false);
            obs22.activePairingSessionRecord = createS3Record(records, "18U80", 22);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, obs22.companionProfile());

            // pairingVersion=0 in setup metadata must NOT shadow observedPeerMaximum or build.
            WatchSetupMetadataCodec.ExtendedMetadata zeroVersionMeta =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    0, 6, 18, false, 0x0007_0602L, null));
            assertEquals(0, zeroVersionMeta.pairingVersion);
            obs15.activeWatchSetupMetadata = zeroVersionMeta;
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, obs15.companionProfile());
            obs22.activeWatchSetupMetadata = zeroVersionMeta;
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, obs22.companionProfile());
            build18.activeWatchSetupMetadata = zeroVersionMeta;
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, build18.companionProfile());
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
            try (NormalLinkIdsSessionBridge bridge24 = IdsRuntimeTestPair.createBridgeWithObservedHello(
                    CompanionProtocolProfile.IOS_LEGACY_S3, 24, "11.6.2", "22U95", "Watch6,18")) {
                HalTransportSession liveS3v24 = newSession(false);
                liveS3v24.activePairingSessionRecord = createS3Record(records, "21S364", 21);
                liveS3v24.idsSession.activeIdsBridge = bridge24;
                assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, liveS3v24.companionProfile());
                assertFalse(liveS3v24.idsSession.appServices.usesCompatibility21Bulletins());
            }

            try (NormalLinkIdsSessionBridge bridge21 = IdsRuntimeTestPair.createBridgeWithObservedHello(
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
        try (IdsRuntimeTestPair pair = IdsRuntimeTestPair.createReady(CompanionProtocolProfile.IOS_LEGACY_S3, false);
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
            IdsRuntimeTestPair.injectObservedPeerHello(pair.phoneBridge.ids(), 23, "11.0", "22R349", "Watch6,18");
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

    @Test
    public void startPostCommitFallsBackToObservedHelloWhenMetadataVersionIsZero() throws Exception {
        WatchSetupMetadataCodec.ExtendedMetadata zeroVersionMeta =
                WatchSetupMetadataCodec.decodeExtendedMetadata(
                        WatchSetupMetadataCodec.encodeExtendedMetadata(
                                0, 6, 18, false, 0x0007_0602L, null));
        assertEquals(0, zeroVersionMeta.pairingVersion);
        WatchSetupMetadataCodec.ExtendedMetadata validVersion24Meta =
                WatchSetupMetadataCodec.decodeExtendedMetadata(
                        WatchSetupMetadataCodec.encodeExtendedMetadata(
                                24, 6, 18, false, 0x000b_0602L, null));

        // Case 1: pairingVersion=0 and no observed peer Hello -> returns cleanly without committing.
        List<PairingSessionRecord> records = new ArrayList<>();
        try (IdsRuntimeTestPair pair = IdsRuntimeTestPair.createReady(CompanionProtocolProfile.IOS_LEGACY_S3, false);
             IdsDeviceInfoExchange readyDeviceInfo = createReadyDeviceInfoExchange()) {
            HalTransportSession session = newSession(true);
            session.activePairingSessionRecord = createS4Record(records, "18U80", null, true);
            session.activeWatchSetupMetadata = zeroVersionMeta;
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            session.idsSession.idsDeviceInfoExchange = readyDeviceInfo;
            session.idsSession.idsControlReadyObserved = true;
            session.idsSession.idsBootstrapBarrierPassed = true;
            session.postCommit.initialPropertiesReceived = true;

            pair.phoneBridge.ids().control.resetConnection();
            assertNull(pair.phoneBridge.observedPeerMaxPairingVersion());
            session.postCommit.startPostCommitIfAuthorized(0x41);
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertNull(session.postCommit.activePostCommitCoordinator);

            // Case 2: pairingVersion=0 and unsupported observed Hello (23) -> fails closed before commit.
            IdsRuntimeTestPair.injectObservedPeerHello(pair.phoneBridge.ids(), 23, "11.0", "22R349", "Watch6,18");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> session.postCommit.startPostCommitIfAuthorized(0x41));
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertNull(session.postCommit.activePostCommitCoordinator);
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }

        // Case 3: pairingVersion=0 and valid observed Hello (17) -> falls back to 17 and starts post-commit.
        runStartPostCommitSuccessCase(zeroVersionMeta, 17, "8.0", "19R346", "Watch5,4");

        // Case 4: valid non-zero pairingVersion=24 -> still accepted directly without falling back.
        runStartPostCommitSuccessCase(validVersion24Meta, 23, "11.0", "22R349", "Watch6,18");
    }

    private static void runStartPostCommitSuccessCase(
            WatchSetupMetadataCodec.ExtendedMetadata setupMetadata,
            int observedHelloMax,
            String productVersion,
            String buildVersion,
            String model) throws Exception {
        List<PairingSessionRecord> records = new ArrayList<>();
        java.io.PrintStream previousOut = System.out;
        MobileActivationHttpProxy.WireTap previousWireTap = MobileActivationHttpProxy.wireTap;
        HalTransportSession session = null;
        int expectedPairingVersion =
                setupMetadata.pairingVersion > 0 ? setupMetadata.pairingVersion : observedHelloMax;
        try (IdsRuntimeTestPair pair = IdsRuntimeTestPair.createReady(CompanionProtocolProfile.IOS_LEGACY_S3, true);
             IdsDeviceInfoExchange readyDeviceInfo = createReadyDeviceInfoExchange()) {
            IdsRuntimeTestPair.injectObservedPeerHello(
                    pair.phoneBridge.ids(), observedHelloMax, productVersion, buildVersion, model);
            session = newSession(true);
            session.connectionHandle = 0x0042;
            session.aclCredits.configure(16);
            session.aclCredits.connected(0x0042);
            session.activePairingSessionRecord = createS4Record(records, buildVersion, null, true);
            session.activeWatchSetupMetadata = setupMetadata;
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            session.idsSession.idsDeviceInfoExchange = readyDeviceInfo;
            session.idsSession.idsControlReadyObserved = true;
            session.idsSession.idsBootstrapBarrierPassed = true;
            session.postCommit.activeInitialSetup = createValidatedInitialSetup(expectedPairingVersion);
            session.postCommit.initialPropertiesReceived = true;
            HalTransportSession liveSession = session;

            System.setOut(new java.io.PrintStream(
                    new PairingStrategyContractTest.LineDispatchOutputStream(line -> {
                        if (line.startsWith(ProtocolHost.PAIRING_SESSION_PREFIX)) {
                            liveSession.pairingSessionStoreResults.offer(true);
                        }
                    }),
                    true,
                    java.nio.charset.StandardCharsets.UTF_8));
            session.postCommit.startPostCommitIfAuthorized(0x41);
            assertEquals(
                    PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED,
                    session.activePairingSessionRecord.state());
            assertNotNull(session.postCommit.activePostCommitCoordinator);
            assertTrue(session.idsSession.modernIdsReady);
        } finally {
            System.setOut(previousOut);
            MobileActivationHttpProxy.wireTap = previousWireTap;
            if (session != null) {
                session.postCommit.cleanup();
                if (session.activePairingSessionRecord != null) {
                    session.activePairingSessionRecord.destroy();
                }
            }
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

    private static AppleWatchInitialSetupIdsAdapter createValidatedInitialSetup(int pairingVersion) {
        AppleWatchInitialSetupIdsAdapter adapter =
                new AppleWatchInitialSetupIdsAdapter(1L, "Watch6,18", pairingVersion);
        UUID capability = UUID.fromString(AppleWatchSetupCoordinator.PAIRING_SESSION_ID_CAPABILITY);
        byte[] capabilityBytes = ByteBuffer.allocate(16)
                .putLong(capability.getMostSignificantBits())
                .putLong(capability.getLeastSignificantBits())
                .array();
        NanoRegistryPropertyCodec.PropertiesChanged snapshot = null;
        try {
            adapter.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
            adapter.startAfterIdsDataReady();
            snapshot = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property(
                                    "productType",
                                    NanoRegistryPropertyCodec.PropertyValue.string("Watch6,18")),
                            new NanoRegistryPropertyCodec.Property(
                                    "modelNumber",
                                    NanoRegistryPropertyCodec.PropertyValue.string("TEST-MODEL")),
                            new NanoRegistryPropertyCodec.Property(
                                    "chipID",
                                    NanoRegistryPropertyCodec.PropertyValue.number(
                                            NanoRegistryPropertyCodec.NumberValue.ofInt64(0x8301L, true))),
                            new NanoRegistryPropertyCodec.Property(
                                    "capabilities",
                                    NanoRegistryPropertyCodec.PropertyValue.set(
                                            List.of(NanoRegistryPropertyCodec.PropertyValue.uuid(capabilityBytes)))),
                            new NanoRegistryPropertyCodec.Property(
                                    "preferredLanguages",
                                    NanoRegistryPropertyCodec.PropertyValue.array(
                                            List.of(NanoRegistryPropertyCodec.PropertyValue.string("en-US")))),
                            new NanoRegistryPropertyCodec.Property(
                                    "currentUserLocale",
                                    NanoRegistryPropertyCodec.PropertyValue.string("en_US"))),
                    42.0);
            adapter.acceptClassC(snapshot);
            assertTrue(adapter.snapshot().identityValidated);
            AppleWatchInitialSetupIdsAdapter ready = adapter;
            adapter = null;
            return ready;
        } finally {
            if (snapshot != null) snapshot.destroy();
            Arrays.fill(capabilityBytes, (byte) 0);
            if (adapter != null) adapter.close();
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

    private static byte[] bondRecord() {
        return BluetoothBondSecretRecord.encode(
                0,
                IdsRuntimeTestPair.sequence(1, 6),
                1,
                IdsRuntimeTestPair.sequence(11, 6),
                0,
                IdsRuntimeTestPair.sequence(21, 6),
                IdsRuntimeTestPair.sequence(31, 16),
                IdsRuntimeTestPair.sequence(51, 16),
                IdsRuntimeTestPair.sequence(71, 16),
                16);
    }

    private static byte[] sequence(int first, int length) {
        return IdsRuntimeTestPair.sequence(first, length);
    }
}
