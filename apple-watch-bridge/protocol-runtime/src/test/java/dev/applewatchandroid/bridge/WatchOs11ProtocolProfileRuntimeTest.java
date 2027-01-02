package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.discovery.CompositeDiscoveryEngine;
import dev.applewatchandroid.bridge.spi.AuthStyle;
import dev.applewatchandroid.bridge.spi.DiscoveredWatch;
import dev.applewatchandroid.bridge.spi.DiscoveryEventCodec;
import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import dev.applewatchandroid.bridge.spi.WatchAdvertisedProfile;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    public void companionProfileGuardsZeroPairingVersionOnS4AndWatchOs27OnS3() {
        List<PairingSessionRecord> records = new ArrayList<>();
        try {
            WatchSetupMetadataCodec.ExtendedMetadata zeroVersionMeta =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    0, 6, 18, false, 0x000b_0602L, null));
            assertEquals(0, zeroVersionMeta.pairingVersion);

            // S4 with pairingVersion=0 must fall back to observedPeerMaximum / build / default (never forPeerMaximum(0)).
            HalTransportSession s4ZeroObserved = newSession(false);
            s4ZeroObserved.activeWatchSetupMetadata = zeroVersionMeta;
            s4ZeroObserved.activePairingSessionRecord = createS4Record(records, "22U95", 24, false);
            assertEquals(CompanionProtocolProfile.IOS_26_2, s4ZeroObserved.companionProfile());

            HalTransportSession s4ZeroBuild24 = newSession(false);
            s4ZeroBuild24.activeWatchSetupMetadata = zeroVersionMeta;
            s4ZeroBuild24.activePairingSessionRecord = createS4Record(records, "24R365", null, false);
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, s4ZeroBuild24.companionProfile());

            HalTransportSession s4ZeroDefault = newSession(false);
            s4ZeroDefault.activeWatchSetupMetadata = zeroVersionMeta;
            assertEquals(CompanionProtocolProfile.IOS_26_6, s4ZeroDefault.companionProfile());

            // S3 watchOS 27 (maximum==27, or build "24*" with maximum null or >= 26) maps to IOS_27_0_1.
            HalTransportSession s3Max27 = newSession(false);
            s3Max27.activePairingSessionRecord = createS3Record(records, "24R365", 27);
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, s3Max27.companionProfile());
            assertTrue(s3Max27.companionProfile().accepts(27));

            HalTransportSession s3Build24NoMax = newSession(false);
            s3Build24NoMax.activePairingSessionRecord = createS3Record(records, "24R365", null);
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, s3Build24NoMax.companionProfile());

            HalTransportSession s3Build24Max26 = newSession(false);
            s3Build24Max26.activePairingSessionRecord = createS3Record(records, "24R365", 26);
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, s3Build24Max26.companionProfile());

            // S3 observed maximum==24 must NOT be overridden to IOS_27_0_1 even if build starts with "24".
            HalTransportSession s3Max24Build24 = newSession(false);
            s3Max24Build24.activePairingSessionRecord = createS3Record(records, "24A100", 24);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Max24Build24.companionProfile());

            // Existing watchOS 11 S3 records (24, "22U95") remain on IOS_LEGACY_S3.
            HalTransportSession s3WatchOs11 = newSession(false);
            s3WatchOs11.activePairingSessionRecord = createS3Record(records, "22U95", 24);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3WatchOs11.companionProfile());
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }
    }

    @Test
    public void announceDiscoveredWatchPublishesS3ToS4UpgradeImmediatelyAndSuppressesRejectedDowngrade() {
        CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
        Map<String, NormalLinkLifecycleManager.AnnouncedWatch> announced = new HashMap<>();
        List<String> emitted = new ArrayList<>();
        byte[] rpaA = new byte[]{0x41, 0x42, 0x43, 0x44, 0x45, 0x61};
        byte[] rpaB = new byte[]{0x41, 0x42, 0x43, 0x44, 0x45, 0x62};
        byte[] rpaC = new byte[]{0x41, 0x42, 0x43, 0x44, 0x45, 0x63};
        try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3Initial =
                     new WatchAdvertisedProfile<>(
                             PairingStrategyId.DIRECT_IPSEC_S3,
                             true,
                             1,
                             rpaA,
                             -50,
                             null,
                             "Apple Watch (Legacy S3)",
                             PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(),
                             -1,
                             Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                             null,
                             null,
                             12345);
             WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4Upgrade =
                     new WatchAdvertisedProfile<>(
                             PairingStrategyId.NETWORK_RELAY_S4,
                             false,
                             1,
                             rpaB,
                             -47,
                             "Watch7,1",
                             "Watch7,1",
                             "11.6.2",
                             24,
                             Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                             new byte[12],
                             null,
                             12345);
             WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4ThrottledRefresh =
                     new WatchAdvertisedProfile<>(
                             PairingStrategyId.NETWORK_RELAY_S4,
                             false,
                             1,
                             rpaB,
                             -46,
                             "Watch7,1",
                             "Watch7,1",
                             "11.6.2",
                             24,
                             Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                             new byte[12],
                             null,
                             12345);
             WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3Downgrade =
                     new WatchAdvertisedProfile<>(
                             PairingStrategyId.DIRECT_IPSEC_S3,
                             false,
                             1,
                             rpaC,
                             -49,
                             null,
                             "Apple Watch (Legacy S3)",
                             PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(),
                             -1,
                             Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                             null,
                             null,
                             12345)) {
            assertTrue(NormalLinkLifecycleManager.announceDiscoveredWatch(
                    s3Initial, engine, announced, 1_000L, emitted::add));
            assertEquals(1, emitted.size());
            DiscoveredWatch firstObs = DiscoveryEventCodec.decodeV2(emitted.get(0));
            assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, firstObs.strategy());

            // S3 -> S4 upgrade within < 1,000 ms must bypass throttle and emit V2 + V1 immediately.
            emitted.clear();
            assertTrue(NormalLinkLifecycleManager.announceDiscoveredWatch(
                    s4Upgrade, engine, announced, 1_200L, emitted::add));
            assertEquals(2, emitted.size());
            DiscoveredWatch upgradedObs = DiscoveryEventCodec.decodeV2(emitted.get(0));
            assertEquals(firstObs.token(), upgradedObs.token());
            assertEquals(PairingStrategyId.NETWORK_RELAY_S4, upgradedObs.strategy());
            assertTrue(emitted.get(1).startsWith("WATCH_DISCOVERED_V1:" + firstObs.token() + ":"));
            assertArrayEquals(new byte[6], s3Initial.addressCopy());

            // Same-strategy refresh within < 1,000 ms is accepted (returns true) without re-emitting.
            emitted.clear();
            assertTrue(NormalLinkLifecycleManager.announceDiscoveredWatch(
                    s4ThrottledRefresh, engine, announced, 1_400L, emitted::add));
            assertTrue(emitted.isEmpty());
            assertSame(s4ThrottledRefresh, engine.select(firstObs.token(), 1_400L));
            assertArrayEquals(rpaB, s4ThrottledRefresh.addressCopy());

            // Rejected S4 -> S3 downgrade returns false and emits zero log lines.
            emitted.clear();
            assertFalse(NormalLinkLifecycleManager.announceDiscoveredWatch(
                    s3Downgrade, engine, announced, 1_500L, emitted::add));
            assertTrue(emitted.isEmpty());
            assertSame(s4ThrottledRefresh, engine.select(firstObs.token(), 1_500L));
            assertArrayEquals(rpaC, s3Downgrade.addressCopy());
        } finally {
            engine.reset();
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

            // Unsupported watchPairingVersion from setup advertisement (28): must fail BEFORE commit.
            session.activeWatchSetupMetadata =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    28, 6, 18, false, 0x001c_0000L, null));

            assertThrows(
                    IllegalArgumentException.class,
                    () -> session.postCommit.startPostCommitIfAuthorized(0x41));
            assertEquals(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED,
                    session.activePairingSessionRecord.state());
            assertFalse(session.activePairingSessionRecord.isPairedCommitIntentPersisted());
            assertNull(session.postCommit.activePostCommitCoordinator);

            // Unsupported watchPairingVersion from live peer Hello (28, no setup ad): must also fail BEFORE commit.
            session.activeWatchSetupMetadata = null;
            IdsRuntimeTestPair.injectObservedPeerHello(pair.phoneBridge.ids(), 28, "28.0", "25R100", "Watch6,18");
            assertEquals(Integer.valueOf(28), pair.phoneBridge.observedPeerMaxPairingVersion());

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

            // Case 2: pairingVersion=0 and unsupported observed Hello (28) -> fails closed before commit.
            IdsRuntimeTestPair.injectObservedPeerHello(pair.phoneBridge.ids(), 28, "28.0", "25R100", "Watch6,18");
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
        runStartPostCommitSuccessCase(validVersion24Meta, 28, "28.0", "25R100", "Watch6,18");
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

    @Test
    public void legacyS3OperationalHealthRecoversPeerIdentityReplaysDeferredRegistryAndSendsHealth() throws Exception {
        SecureRandom random = new SecureRandom();
        List<PairingSessionRecord> records = new ArrayList<>();
        java.io.PrintStream previousOut = System.out;
        List<String> lines = new ArrayList<>();
        byte[] phoneKeys = null;
        byte[] watchKeys = null;
        byte[] reqFromPhone = null;
        byte[] reqFromWatch = null;
        byte[] replyFromWatch = null;
        byte[] replyFromPhone = null;
        byte[] pairingIdBytes = null;
        byte[] encryptedHealth = null;
        NanoRegistryPropertyCodec.PropertiesChanged fullSnapshot = null;
        NanoRegistryPropertyCodec.PropertiesChanged partialDelta = null;
        HalTransportSession session = null;
        IdsDeviceInfoExchange phoneDevInfo = null;
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random);
             IdsDeviceInfoExchange watchDevInfo = new IdsDeviceInfoExchange(
                     watchId.publicBundle(), PEER_IDS_UUID, LOCAL_IDS_UUID, false);
             IdsRuntimeTestPair pair = IdsRuntimeTestPair.createReady(CompanionProtocolProfile.IOS_LEGACY_S3, true)) {
            phoneKeys = phoneId.publicBundle();
            watchKeys = watchId.publicBundle();
            IdsRuntimeTestPair.injectObservedPeerHello(
                    pair.phoneBridge.ids(), 24, "11.6.2", "22U95", "Watch6,18");

            PairingSessionRecord s3Record = createS3OperationalRecordWithoutPeerIds(records);
            String pairId = OperationalSessionPolicy.pairingId(s3Record);
            session = new HalTransportSession(
                    new dev.applewatchandroid.bridge.testing.FakeBluetoothController(),
                    new java.util.concurrent.atomic.AtomicBoolean(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(),
                    new java.util.concurrent.LinkedBlockingQueue<>(16),
                    false,
                    pairId);
            session.connectionHandle = 0x0042;
            session.aclCredits.configure(64);
            session.aclCredits.connected(0x0042);
            session.activePairingSessionRecord = s3Record;
            session.idsSession.activeIdsBridge = pair.phoneBridge;
            session.idsSession.idsControlReadyObserved = true;
            session.idsSession.operationalSnapshotPublished = true;
            UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
            session.idsSession.clockFaceObservationEpoch = epoch;
            phoneDevInfo = new IdsDeviceInfoExchange(phoneKeys, LOCAL_IDS_UUID, null, false, true);
            session.idsSession.idsDeviceInfoExchange = phoneDevInfo;

            HalTransportSession liveSession = session;
            liveSession.pairingSessionStoreResults.clear();
            System.setOut(new java.io.PrintStream(
                    new PairingStrategyContractTest.LineDispatchOutputStream(line -> {
                        synchronized (lines) {
                            lines.add(line);
                        }
                        if (line.startsWith(ProtocolHost.PAIRING_SESSION_PREFIX)) {
                            liveSession.pairingSessionStoreResults.offer(true);
                        }
                    }),
                    true,
                    java.nio.charset.StandardCharsets.UTF_8));

            // 1. Full Class-C PropertiesChanged arrives BEFORE command 12 -> deferred, not emitted.
            UUID nativePairing = UUID.fromString("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb");
            pairingIdBytes = ByteBuffer.allocate(16)
                    .putLong(nativePairing.getMostSignificantBits())
                    .putLong(nativePairing.getLeastSignificantBits())
                    .array();
            fullSnapshot = new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            new NanoRegistryPropertyCodec.Property(
                                    "productType",
                                    NanoRegistryPropertyCodec.PropertyValue.string("Watch6,18")),
                            new NanoRegistryPropertyCodec.Property(
                                    "systemBuildVersion",
                                    NanoRegistryPropertyCodec.PropertyValue.string("22U95")),
                            new NanoRegistryPropertyCodec.Property(
                                    "pairingID",
                                    NanoRegistryPropertyCodec.PropertyValue.uuid(pairingIdBytes))),
                    42.0);
            deliverWatchClassCToRunner(pair, session, fullSnapshot);
            assertNull(findPrefixedLine(lines, HealthRegistryObservationCodec.PREFIX));
            assertNull(findPrefixedLine(lines, HealthPeerIdentityCodec.PREFIX));
            assertNotNull(session.idsSession.pendingHealthRegistryObservation);
            assertEquals(epoch, session.idsSession.pendingHealthRegistryEpoch);
            assertEquals("Watch6,18", session.idsSession.pendingHealthRegistryObservation.product());
            assertEquals("22U95", session.idsSession.pendingHealthRegistryObservation.build());

            // 2. Partial Class-C delta arrives -> throws inside extractUnbound, MUST NOT clobber deferred full observation!
            partialDelta = new NanoRegistryPropertyCodec.PropertiesChanged(
                    false,
                    List.of(new NanoRegistryPropertyCodec.Property(
                            "productType",
                            NanoRegistryPropertyCodec.PropertyValue.string("Watch6,18"))),
                    43.0);
            deliverWatchClassCToRunner(pair, session, partialDelta);
            assertNull(findPrefixedLine(lines, HealthRegistryObservationCodec.PREFIX));
            assertNotNull(session.idsSession.pendingHealthRegistryObservation);
            assertEquals(epoch, session.idsSession.pendingHealthRegistryEpoch);
            assertEquals("Watch6,18", session.idsSession.pendingHealthRegistryObservation.product());

            // 3. Command 11/12 exchange completes over Class-D -> persists peerIdsDeviceId + observedPeerSystem,
            //    emits BRIDGE_HEALTH_PEER_V1:, and replays deferred BRIDGE_HEALTH_REGISTRY_V1:.
            reqFromPhone = phoneDevInfo.begin();
            reqFromWatch = watchDevInfo.begin();
            replyFromWatch = watchDevInfo.accept(reqFromPhone);
            replyFromPhone = phoneDevInfo.accept(reqFromWatch);
            phoneDevInfo.onResponseQueued(77L);
            assertTrue(phoneDevInfo.onAcknowledgement(CLASS_D_SERVICE_ID, 77L));

            deliverWatchApplicationDataToRunner(pair, session, IdsDeviceInfoExchange.TOPIC, replyFromWatch);

            assertEquals(PEER_IDS_UUID, session.activePairingSessionRecord.peerIdsDeviceId());
            assertEquals(Integer.valueOf(24), session.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("22U95", session.activePairingSessionRecord.peerBuildVersion());
            assertNull(session.idsSession.pendingHealthRegistryObservation);
            assertNull(session.idsSession.pendingHealthRegistryEpoch);

            String peerLine = findPrefixedLine(lines, HealthPeerIdentityCodec.PREFIX);
            assertNotNull("Expected BRIDGE_HEALTH_PEER_V1 after command 12", peerLine);
            byte[] peerFrame = BridgeBase64.decode(
                    peerLine.substring(HealthPeerIdentityCodec.PREFIX.length()), BridgeBase64.NO_WRAP);
            try (HealthPeerIdentityCodec.Identity decodedPeer = HealthPeerIdentityCodec.decode(peerFrame)) {
                assertEquals(UUID.fromString(pairId), decodedPeer.pair);
                assertEquals(epoch, decodedPeer.epoch);
                assertEquals(UUID.fromString(LOCAL_IDS_UUID), decodedPeer.local);
                assertEquals(UUID.fromString(PEER_IDS_UUID), decodedPeer.peer);
                assertArrayEquals(watchId.publicClassA(), decodedPeer.key());
            } finally {
                Arrays.fill(peerFrame, (byte) 0);
            }

            String registryLine = findPrefixedLine(lines, HealthRegistryObservationCodec.PREFIX);
            assertNotNull("Expected replayed BRIDGE_HEALTH_REGISTRY_V1 after command 12", registryLine);
            byte[] regFrame = BridgeBase64.decode(
                    registryLine.substring(HealthRegistryObservationCodec.PREFIX.length()), BridgeBase64.NO_WRAP);
            try {
                HealthRegistryObservationCodec.Observation obs = HealthRegistryObservationCodec.decode(regFrame);
                assertEquals(UUID.fromString(pairId), obs.pair());
                assertEquals(epoch, obs.epoch());
                assertEquals(UUID.fromString(LOCAL_IDS_UUID), obs.local());
                assertEquals(UUID.fromString(PEER_IDS_UUID), obs.peer());
                assertEquals("Watch6,18", obs.product());
                assertEquals("22U95", obs.build());
                assertEquals(nativePairing, obs.nativePairing());
            } finally {
                Arrays.fill(regFrame, (byte) 0);
            }

            // 4. Outbound BRIDGE_HEALTH_SEND_V1 succeeds now that peerIdsDeviceId is persisted and devInfo is ready.
            assertTrue(phoneDevInfo.ready());
            UUID healthMsgId = UUID.randomUUID();
            HealthOutboundIpcCodec.Header header = new HealthOutboundIpcCodec.Header(
                    UUID.fromString(pairId),
                    UUID.fromString(LOCAL_IDS_UUID),
                    UUID.fromString(PEER_IDS_UUID),
                    epoch,
                    healthMsgId,
                    BridgeClock.elapsedRealtime() + 60_000L);
            byte[] watchClassA = watchId.publicClassA();
            try {
                encryptedHealth = phoneId.encryptClassA(new byte[]{0x01, 0x02, 0x03, 0x04}, watchClassA, random);
            } finally {
                Arrays.fill(watchClassA, (byte) 0);
            }
            assertTrue(session.outboundAppMessages.offer(new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encryptedHealth, true, null, header)));
            session.idsSession.appServices.drainOutboundAppMessages(0x41);

            boolean queuedFound = false;
            synchronized (lines) {
                for (String line : lines) {
                    if (line.startsWith(HealthOutboundIpcCodec.STATUS_PREFIX)) {
                        byte[] statusBytes = BridgeBase64.decode(
                                line.substring(HealthOutboundIpcCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                        try {
                            BridgeCommandCodec.Status status = BridgeCommandCodec.decodeStatus(statusBytes);
                            if (healthMsgId.equals(status.id())
                                    && status.stage() == BridgeCommandCodec.Stage.IDS_QUEUED) {
                                queuedFound = true;
                            }
                        } finally {
                            Arrays.fill(statusBytes, (byte) 0);
                        }
                    }
                }
            }
            assertTrue("Expected IDS_QUEUED status for outbound Legacy S3 Health request", queuedFound);

            // 5. Stale-epoch guard clears pending observation without emitting when epoch rotates before command 12.
            synchronized (lines) {
                lines.clear();
            }
            UUID oldEpoch = UUID.randomUUID();
            UUID newEpoch = UUID.randomUUID();
            session.idsSession.pendingHealthRegistryObservation =
                    HealthRegistryObservationCodec.extractUnbound(fullSnapshot);
            session.idsSession.pendingHealthRegistryEpoch = oldEpoch;
            session.idsSession.clockFaceObservationEpoch = newEpoch;
            session.idsSession.appServices.publishPendingHealthRegistryObservation();
            assertNull(session.idsSession.pendingHealthRegistryObservation);
            assertNull(session.idsSession.pendingHealthRegistryEpoch);
            assertNull(findPrefixedLine(lines, HealthRegistryObservationCodec.PREFIX));

            // 6. cleanup() also clears any pending deferred observation.
            session.idsSession.pendingHealthRegistryObservation =
                    HealthRegistryObservationCodec.extractUnbound(fullSnapshot);
            session.idsSession.pendingHealthRegistryEpoch = newEpoch;
            session.idsSession.cleanup();
            assertNull(session.idsSession.pendingHealthRegistryObservation);
            assertNull(session.idsSession.pendingHealthRegistryEpoch);
            // cleanup() already closed phoneBridge and phoneDevInfo.
            phoneDevInfo = null;
        } finally {
            System.setOut(previousOut);
            if (phoneDevInfo != null) phoneDevInfo.close();
            if (fullSnapshot != null) fullSnapshot.destroy();
            if (partialDelta != null) partialDelta.destroy();
            if (session != null && session.activePairingSessionRecord != null) {
                session.activePairingSessionRecord.destroy();
            }
            records.forEach(PairingSessionRecord::destroy);
            if (phoneKeys != null) Arrays.fill(phoneKeys, (byte) 0);
            if (watchKeys != null) Arrays.fill(watchKeys, (byte) 0);
            if (reqFromPhone != null) Arrays.fill(reqFromPhone, (byte) 0);
            if (reqFromWatch != null) Arrays.fill(reqFromWatch, (byte) 0);
            if (replyFromWatch != null) Arrays.fill(replyFromWatch, (byte) 0);
            if (replyFromPhone != null) Arrays.fill(replyFromPhone, (byte) 0);
            if (pairingIdBytes != null) Arrays.fill(pairingIdBytes, (byte) 0);
            if (encryptedHealth != null) Arrays.fill(encryptedHealth, (byte) 0);
        }
    }

    private static PairingSessionRecord createS3OperationalRecordWithoutPeerIds(List<PairingSessionRecord> track) {
        byte[] generation = sequence(90, 16);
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
                    "watchOS 6-11",
                    "Watch6,18",
                    CB_UUID,
                    NR_UUID,
                    LOCAL_IDS_UUID,
                    null);
            track.add(base);
            PairingSessionRecord activated = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    "Watch6,18",
                    "watchOS 6-11",
                    null,
                    null);
            track.add(activated);
            return activated;
        } finally {
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static void deliverWatchClassCToRunner(
            IdsRuntimeTestPair pair,
            HalTransportSession session,
            NanoRegistryPropertyCodec.PropertiesChanged message) throws Exception {
        try (IdsModernSessionCoordinator.Output watchOut = pair.watchIds.sendClassC(message)) {
            deliverWatchPacketsToRunner(pair, session, watchOut, "TEST CLASS-C RX");
        }
    }

    private static void deliverWatchApplicationDataToRunner(
            IdsRuntimeTestPair pair,
            HalTransportSession session,
            String topic,
            byte[] payload) throws Exception {
        try (IdsModernSessionCoordinator.Output watchOut = pair.watchIds.sendApplicationData(topic, payload)) {
            deliverWatchPacketsToRunner(pair, session, watchOut, "TEST DATA RX");
        }
    }

    private static void deliverWatchPacketsToRunner(
            IdsRuntimeTestPair pair,
            HalTransportSession session,
            IdsModernSessionCoordinator.Output watchOut,
            String label) throws Exception {
        List<NormalLinkPipeSession.DeliveredIp> delivered = new ArrayList<>();
        try {
            for (IdsModernSessionCoordinator.RoutedPacket routed : watchOut.packets()) {
                byte[] ip = routed.clearIpv6Packet();
                try {
                    delivered.add(new NormalLinkPipeSession.DeliveredIp(routed.dataClass, true, ip));
                } finally {
                    Arrays.fill(ip, (byte) 0);
                }
            }
            NormalLinkIdsSessionBridge.Output phoneOut = pair.phoneBridge.acceptDeliveredIp(delivered);
            session.idsSession.processModernIdsOutput(phoneOut, 0x41, label);
        } finally {
            for (NormalLinkPipeSession.DeliveredIp packet : delivered) {
                packet.destroy();
            }
        }
    }

    private static String findPrefixedLine(List<String> lines, String prefix) {
        synchronized (lines) {
            for (String line : lines) {
                if (line.startsWith(prefix)) {
                    return line;
                }
            }
            return null;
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
