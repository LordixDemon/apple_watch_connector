package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Unit and IDS-coordinator loopback tests for Phase M6:
 * numeric watchOS version thresholds, legacy V1 Class-D routing, AppConduit V1+V2 policy,
 * fail-closed pre-10.3 removability degradation, 120s T=34 timeout anti-loop, T=35/T=33
 * auto-latch anti-clobber, and V1 AppConduit raw-stream two-stage install.
 */
public final class WatchAppsLegacyAndCoexistenceM6Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String TEST_UDID = "00008310-001A2B3C4D5E6F78";

    @Test
    public void numericVersionComparisonAndWatchOsThresholds() {
        assertTrue(AppSyncConduitCodec.compareNumericVersion("7.6.2", "8.0") < 0);
        assertTrue(AppSyncConduitCodec.compareNumericVersion("7.10", "8.0") < 0);
        assertEquals(Integer.valueOf(0), AppSyncConduitCodec.compareNumericVersion("8.0", "8.0.0"));
        assertEquals(Integer.valueOf(0), AppSyncConduitCodec.compareNumericVersion("8", "8.0"));
        assertTrue(AppSyncConduitCodec.compareNumericVersion("10.2.9", "10.3") < 0);
        assertEquals(Integer.valueOf(0), AppSyncConduitCodec.compareNumericVersion("10.3", "10.3"));
        assertTrue(AppSyncConduitCodec.compareNumericVersion("10.3.1", "10.3") > 0);
        assertEquals(Integer.valueOf(0), AppSyncConduitCodec.compareNumericVersion("10.3 (21S651)", "10.3"));
        assertEquals(Integer.valueOf(0), AppSyncConduitCodec.compareNumericVersion("10.3-beta1", "10.3"));
        assertTrue(AppSyncConduitCodec.compareNumericVersion("10.10", "10.3") > 0);
        assertTrue(AppSyncConduitCodec.compareNumericVersion("26.2", "10.3") > 0);

        // Malformed / null / blank / control inputs return null.
        assertNull(AppSyncConduitCodec.compareNumericVersion(null, "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("8.0", null));
        assertNull(AppSyncConduitCodec.compareNumericVersion("", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("   ", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("7.", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("7..6", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("7.a", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("-7.0", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("v8.0", "8.0"));
        assertNull(AppSyncConduitCodec.compareNumericVersion("10.3\n", "10.3"));

        // Service selection (< 8.0 or IOS_LEGACY_S3_PRE_8 fallback).
        assertTrue(AppSyncConduitCodec.usesLegacyService("6.3", CompanionProtocolProfile.IOS_26_6));
        assertTrue(AppSyncConduitCodec.usesLegacyService("7.6.2", CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8));
        assertFalse(AppSyncConduitCodec.usesLegacyService("8.0", CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8));
        assertFalse(AppSyncConduitCodec.usesLegacyService("10.2", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertFalse(AppSyncConduitCodec.usesLegacyService("26.2", CompanionProtocolProfile.IOS_26_6));
        assertTrue(AppSyncConduitCodec.usesLegacyService(null, CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8));
        assertFalse(AppSyncConduitCodec.usesLegacyService(null, CompanionProtocolProfile.IOS_LEGACY_S3));
        assertFalse(AppSyncConduitCodec.usesLegacyService("invalid", CompanionProtocolProfile.IOS_26_2));

        // Removability support (>= 10.3; fail-closed on IOS_LEGACY_S3[_PRE_8] when unobserved).
        assertFalse(AppSyncConduitCodec.supportsRemovability("7.6.2", CompanionProtocolProfile.IOS_26_6));
        assertFalse(AppSyncConduitCodec.supportsRemovability("8.0", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertFalse(AppSyncConduitCodec.supportsRemovability("10.2", CompanionProtocolProfile.IOS_26_6));
        assertFalse(AppSyncConduitCodec.supportsRemovability("10.2.9", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertTrue(AppSyncConduitCodec.supportsRemovability("10.3", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertTrue(AppSyncConduitCodec.supportsRemovability("10.3.1", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertTrue(AppSyncConduitCodec.supportsRemovability("26.2", CompanionProtocolProfile.IOS_26_2));
        assertFalse(AppSyncConduitCodec.supportsRemovability(null, CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8));
        assertFalse(AppSyncConduitCodec.supportsRemovability(null, CompanionProtocolProfile.IOS_LEGACY_S3));
        assertFalse(AppSyncConduitCodec.supportsRemovability("", CompanionProtocolProfile.IOS_LEGACY_S3));
        assertTrue(AppSyncConduitCodec.supportsRemovability(null, CompanionProtocolProfile.IOS_26_2));
        assertTrue(AppSyncConduitCodec.supportsRemovability(null, CompanionProtocolProfile.IOS_26_6));
        assertTrue(AppSyncConduitCodec.supportsRemovability(null, CompanionProtocolProfile.IOS_27_0_1));
    }

    @Test
    public void legacyV1RoutesChannelPolicyAndRequestTrackerSupportBothV1AndV2() {
        assertTrue(IdsApplicationRoute.isAppSyncConduitTopic(AppSyncConduitCodec.TOPIC));
        assertTrue(IdsApplicationRoute.isAppSyncConduitTopic(AppSyncConduitCodec.LEGACY_TOPIC));
        assertTrue(AppSyncConduitCodec.isTopic(AppSyncConduitCodec.TOPIC));
        assertTrue(AppSyncConduitCodec.isTopic(AppSyncConduitCodec.LEGACY_TOPIC));
        assertFalse(AppSyncConduitCodec.isTopic(null));
        assertFalse(AppSyncConduitCodec.isTopic("com.apple.private.alloy.other"));

        // V1 Class-D routes: Urgent-D via forTopic(), Default-D via counterpartCatalog(LEGACY_TOPIC).
        IdsApplicationRoute legacyUrgent = IdsApplicationRoute.forTopic(AppSyncConduitCodec.LEGACY_TOPIC);
        assertEquals(AppSyncConduitCodec.LEGACY_TOPIC, legacyUrgent.topic);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, legacyUrgent.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, legacyUrgent.idsPriority);

        IdsApplicationRoute legacyDefault = IdsApplicationRoute.counterpartCatalog(AppSyncConduitCodec.LEGACY_TOPIC);
        assertEquals(AppSyncConduitCodec.LEGACY_TOPIC, legacyDefault.topic);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, legacyDefault.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, legacyDefault.idsPriority);

        IdsApplicationRoute modernDefault = IdsApplicationRoute.counterpartCatalog(AppSyncConduitCodec.TOPIC);
        assertEquals(AppSyncConduitCodec.TOPIC, modernDefault.topic);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, modernDefault.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_DEFAULT, modernDefault.idsPriority);

        // Unknown topic MUST fail closed and never silently default to V2.
        assertThrows(IllegalArgumentException.class,
                () -> IdsApplicationRoute.counterpartCatalog("com.apple.private.alloy.unknown"));
        assertThrows(IllegalArgumentException.class, () -> IdsApplicationRoute.counterpartCatalog(null));

        // AppConduit raw-stream policy admits both V1 and V2 with Class D default & Class C/D allowed.
        assertTrue(IdsEncryptedChannelPolicy.isAppConduitService(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE));
        assertTrue(IdsEncryptedChannelPolicy.isAppConduitService(IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE));
        assertFalse(IdsEncryptedChannelPolicy.isAppConduitService(IdsEncryptedChannelPolicy.AIRTRAFFIC_SERVICE));
        assertFalse(IdsEncryptedChannelPolicy.isAppConduitService(null));

        IdsEncryptedChannelPolicy policy = IdsEncryptedChannelPolicy.appConduit();
        for (IdsServiceConnectorName name : new IdsServiceConnectorName[] {
                AppConduitInstallSession.CONNECTOR_NAME,
                AppConduitInstallSession.LEGACY_CONNECTOR_NAME}) {
            IdsEncryptedChannelPolicy.ChannelSpec spec = policy.match(name);
            assertNotNull("Expected ChannelSpec for " + name.service, spec);
            assertEquals(IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D, spec.route().networkRelayDataClass);
            assertTrue(spec.admitsDataClass(OrdinaryIkeAuth.DataClass.CLASS_D));
            assertTrue(spec.admitsDataClass(OrdinaryIkeAuth.DataClass.CLASS_C));
            assertEquals(IdsEncryptedChannelPolicy.FramingMode.RAW_STREAM, spec.framingMode());
            assertEquals(IdsEncryptedChannelPolicy.ConnectorDirection.ACTIVE_OR_PASSIVE, spec.direction());
            assertTrue(spec.allowSupersedeOnReSetup());
            assertTrue(spec.requireControlReady());
        }

        // Connector name helper validates service and maps V1/V2 cleanly.
        assertEquals(AppConduitInstallSession.LEGACY_CONNECTOR_NAME,
                AppConduitInstallSession.connectorNameForService(IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE));
        assertEquals(AppConduitInstallSession.CONNECTOR_NAME,
                AppConduitInstallSession.connectorNameForService(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE));
        assertThrows(IllegalArgumentException.class,
                () -> AppConduitInstallSession.connectorNameForService("com.apple.private.alloy.other"));

        // OperationalRequestTracker completes AppSync requests tracked on LEGACY_TOPIC too.
        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(8, statuses::add);
        UUID epoch = tracker.newEpoch();
        UUID reqId = UUID.randomUUID();
        BridgeCommandCodec.Request req = new BridgeCommandCodec.Request(
                reqId, epoch, 10_000L, WatchAppCatalogCodec.COMMAND_REFRESH);
        assertTrue(tracker.accept(req, 1_000L, () -> true));
        tracker.idsQueued(req, AppSyncConduitCodec.LEGACY_TOPIC, UUID.randomUUID().toString(), 2);
        tracker.completeAppSyncRequest(reqId, true, 2_000L);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(statuses.size() - 1).stage());
    }

    @Test
    public void catalogSessionPre10_3FailClosedOmitsRuRsNeverEmitsT34AcrossAllFourSitesAndRejectsUninstall() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        session.setRemovabilitySupported(false);
        assertFalse(session.isRemovabilitySupported());

        String phoneDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);
        long now = 10_000L;

        // 1. beginRefresh -> T=1 (without RU/RS) + T=30, ZERO T=34.
        AppConduitCatalogSession.RefreshPlan plan = session.beginRefresh(phoneDbu, 0L, UUID.randomUUID(), now);
        try {
            assertFalse("Pre-10.3 beginRefresh must not emit T=34", hasKind(plan.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
            assertTrue("Expected T=1", hasKind(plan.frames(), AppConduitCatalogSession.RpcKind.REUNION_SYNC));
            assertTrue("Expected T=30", hasKind(plan.frames(), AppConduitCatalogSession.RpcKind.FETCH_AVAILABLE_SYSTEM_APPS));
            AppConduitCatalogSession.OutboundFrame t1 = findKind(plan.frames(), AppConduitCatalogSession.RpcKind.REUNION_SYNC);
            Map<?, ?> t1Dict = (Map<?, ?>) AppleBinaryPropertyList.decode(t1.payload());
            assertFalse("Pre-10.3 T=1 must omit RU", t1Dict.containsKey("RU"));
            assertFalse("Pre-10.3 T=1 must omit RS", t1Dict.containsKey("RS"));
            session.registerSent(t1, UUID.randomUUID().toString(), now);
        } finally {
            plan.destroy();
        }

        // 2. recordExternalReunionSync -> ZERO T=34.
        List<AppConduitCatalogSession.OutboundFrame> extFollowUps =
                session.recordExternalReunionSync(UUID.randomUUID().toString(), now + 100L);
        try {
            assertFalse("Pre-10.3 recordExternalReunionSync must not emit T=34",
                    hasKind(extFollowUps, AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            for (AppConduitCatalogSession.OutboundFrame f : extFollowUps) f.destroy();
        }

        // 3. handleReunionSyncResponse (T=2 carrying RU/RS) -> ignores RU/RS, ZERO T=34.
        byte[] t2 = AppleBinaryPropertyList.encode(Map.of(
                "T", 2L,
                "DBU", UUID.randomUUID().toString().toUpperCase(),
                "DBS", 5L,
                "RU", UUID.randomUUID().toString().toUpperCase(),
                "RS", 9L,
                "IA", List.of(Map.of("B", "com.example.legacy", "V", "1", "RI", "1.0", "K", 2L, "W", 2L))));
        AppConduitCatalogSession.ReceiveResult r2 = session.receive(t2, null, now + 200L);
        try {
            assertFalse("Pre-10.3 T=2 must not emit T=34",
                    hasKind(r2.followUps(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            r2.destroy();
        }

        // Subsequent beginRefresh still omits RU/RS because T=2 RU/RS were ignored while !removabilitySupported.
        AppConduitCatalogSession.RefreshPlan plan2 = session.beginRefresh(phoneDbu, 0L, null, now + 200_000L);
        try {
            AppConduitCatalogSession.OutboundFrame t1 = findKind(plan2.frames(), AppConduitCatalogSession.RpcKind.REUNION_SYNC);
            assertNotNull(t1);
            Map<?, ?> t1Dict = (Map<?, ?>) AppleBinaryPropertyList.decode(t1.payload());
            assertFalse("RU from T=2 must not be stored when !removabilitySupported", t1Dict.containsKey("RU"));
            assertFalse("RS from T=2 must not be stored when !removabilitySupported", t1Dict.containsKey("RS"));
            assertFalse(hasKind(plan2.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            plan2.destroy();
        }

        // 4. handleInstallUpdate (T=4) -> ZERO T=34.
        byte[] t4 = AppleBinaryPropertyList.encode(Map.of(
                "T", 4L,
                "IA", List.of(Map.of("B", "com.example.legacy2", "V", "1", "RI", "1.0", "K", 2L, "W", 2L))));
        AppConduitCatalogSession.ReceiveResult r4 = session.receive(t4, null, now + 201_000L);
        try {
            assertFalse("Pre-10.3 T=4 must not emit T=34",
                    hasKind(r4.followUps(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            r4.destroy();
        }

        // Snapshot is fail-closed: removabilityObserved=false, canUninstall=false, prepareUninstall rejected!
        WatchAppCatalogCodec.Snapshot snap = session.snapshot();
        assertFalse(snap.removabilityObserved());
        assertFalse(snap.canUninstall("com.example.legacy"));
        assertFalse(snap.canUninstall("com.example.legacy2"));
        assertThrows(IllegalArgumentException.class,
                () -> session.prepareUninstall("com.example.legacy", UUID.randomUUID(), now + 202_000L));
    }

    @Test
    public void catalogSession120sRemovabilityTimeoutPreventsLoopsAndAutoLatchesWithAntiClobber() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        String phoneDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);
        long t0 = 50_000L;

        // Initial refresh emits T=34 when removabilitySupported defaults to true.
        AppConduitCatalogSession.RefreshPlan p1 = session.beginRefresh(phoneDbu, 0L, null, t0);
        try {
            AppConduitCatalogSession.OutboundFrame t34 = findKind(p1.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY);
            assertNotNull(t34);
            session.registerSent(t34, UUID.randomUUID().toString(), t0);
        } finally {
            p1.destroy();
        }

        // Before 120s TTL: not timed out yet.
        assertFalse(session.poll(t0 + AppConduitCatalogSession.REMOVABILITY_RPC_TTL_MS - 1L));
        assertFalse(session.isRemovabilityTimedOut());

        // At 120s TTL: expired, pruned, and removabilityTimedOut latches true.
        assertTrue(session.poll(t0 + AppConduitCatalogSession.REMOVABILITY_RPC_TTL_MS));
        assertTrue(session.isRemovabilityTimedOut());

        // Calling setRemovabilitySupported(true) while already true MUST NOT reset removabilityTimedOut!
        session.setRemovabilitySupported(true);
        assertTrue(session.isRemovabilityTimedOut());

        // No further T=34 retry loops on beginRefresh, recordExternalReunionSync, T=2, or T=4!
        long t1 = t0 + 200_000L;
        AppConduitCatalogSession.RefreshPlan p2 = session.beginRefresh(phoneDbu, 0L, null, t1);
        try {
            assertFalse(hasKind(p2.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            p2.destroy();
        }
        List<AppConduitCatalogSession.OutboundFrame> ext = session.recordExternalReunionSync(UUID.randomUUID().toString(), t1 + 10L);
        try {
            assertFalse(hasKind(ext, AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            for (AppConduitCatalogSession.OutboundFrame f : ext) f.destroy();
        }
        AppConduitCatalogSession.ReceiveResult r2 = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 2L,
                        "IA", List.of(Map.of("B", "com.example.app", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                null, t1 + 20L);
        try {
            assertFalse(hasKind(r2.followUps(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            r2.destroy();
        }
        AppConduitCatalogSession.ReceiveResult r4 = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 4L,
                        "IA", List.of(Map.of("B", "com.example.app2", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                null, t1 + 30L);
        try {
            assertFalse(hasKind(r4.followUps(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            r4.destroy();
        }
        assertFalse(session.snapshot().canUninstall("com.example.app"));

        // Malformed T=33 (missing BI/R) MUST NOT auto-latch removability!
        session.setRemovabilitySupported(false);
        assertFalse(session.isRemovabilitySupported());
        AppConduitCatalogSession.ReceiveResult badT33 = session.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 33L, "RU", UUID.randomUUID().toString().toUpperCase(), "RS", 1L)),
                null, t1 + 40L);
        try {
            assertFalse(badT33.snapshotChanged());
            assertFalse(session.isRemovabilitySupported());
        } finally {
            badT33.destroy();
        }

        // Valid unsolicited T=33 (with BI + R) auto-latches removabilitySupported=true & clears removabilityTimedOut!
        String confirmedRu = UUID.randomUUID().toString().toUpperCase();
        AppConduitCatalogSession.ReceiveResult goodT33 = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 33L,
                        "BI", "com.example.app",
                        "R", 1L,
                        "RU", confirmedRu,
                        "RS", 7L)),
                null, t1 + 50L);
        try {
            assertTrue(goodT33.snapshotChanged());
            assertTrue(session.isRemovabilitySupported());
            assertFalse(session.isRemovabilityTimedOut());
            assertTrue(session.snapshot().removabilityObserved());
            assertTrue(session.snapshot().canUninstall("com.example.app"));
        } finally {
            goodT33.destroy();
        }

        // Anti-clobber: setRemovabilitySupported(false) MUST NOT downgrade once removabilityObserved == true!
        session.setRemovabilitySupported(false);
        assertTrue(session.isRemovabilitySupported());
        assertTrue(session.snapshot().canUninstall("com.example.app"));

        // Transient T=34 timeout AFTER removabilityObserved == true prunes RPC WITHOUT latching removabilityTimedOut!
        AppConduitCatalogSession.ReceiveResult r4After = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 4L,
                        "IA", List.of(Map.of("B", "com.example.app3", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                null, t1 + 60L);
        try {
            AppConduitCatalogSession.OutboundFrame t34 = findKind(r4After.followUps(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY);
            assertNotNull("Expected T=34 once removability is confirmed", t34);
            session.registerSent(t34, UUID.randomUUID().toString(), t1 + 60L);
        } finally {
            r4After.destroy();
        }
        assertTrue(session.poll(t1 + 60L + AppConduitCatalogSession.REMOVABILITY_RPC_TTL_MS));
        assertFalse("Transient T=34 timeout after removabilityObserved must not permanently disable removability",
                session.isRemovabilityTimedOut());

        // Confirmed RU/RS are included on subsequent T=1.
        AppConduitCatalogSession.RefreshPlan p3 = session.beginRefresh(phoneDbu, 0L, null, t1 + 300_000L);
        try {
            AppConduitCatalogSession.OutboundFrame t1Frame = findKind(p3.frames(), AppConduitCatalogSession.RpcKind.REUNION_SYNC);
            assertNotNull(t1Frame);
            Map<?, ?> t1Dict = (Map<?, ?>) AppleBinaryPropertyList.decode(t1Frame.payload());
            assertEquals(confirmedRu, t1Dict.get("RU"));
            assertEquals(7L, t1Dict.get("RS"));
        } finally {
            p3.destroy();
        }
    }

    @Test
    public void catalogSessionDowngradeAndUpgradeLifecycleBeforeObservation() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        String phoneDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);
        long t0 = 1_000L;

        // Register an in-flight T=34 while supported=true, then downgrade to false before observation.
        AppConduitCatalogSession.RefreshPlan p1 = session.beginRefresh(phoneDbu, 0L, null, t0);
        try {
            AppConduitCatalogSession.OutboundFrame t34 = findKind(p1.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY);
            assertNotNull(t34);
            session.registerSent(t34, UUID.randomUUID().toString(), t0);
        } finally {
            p1.destroy();
        }
        // Downgrade clears pending T=34 so poll() at 120s finds nothing to expire.
        session.setRemovabilitySupported(false);
        assertFalse(session.poll(t0 + AppConduitCatalogSession.REMOVABILITY_RPC_TTL_MS + 10L));
        assertFalse(session.isRemovabilityTimedOut());

        // Upgrade false -> true re-enables T=34 cleanly.
        session.setRemovabilitySupported(true);
        AppConduitCatalogSession.RefreshPlan p2 = session.beginRefresh(phoneDbu, 0L, null, t0 + 200_000L);
        try {
            assertTrue("Upgrading false->true must resume emitting T=34",
                    hasKind(p2.frames(), AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        } finally {
            p2.destroy();
        }
    }

    @Test
    public void legacyV1AppConduitRawStreamAndV1ClassDAppSyncFullTwoStageInstallLoopback() throws Exception {
        Path tmp = Files.createTempDirectory("watch-m6-v1-");
        try {
            Path ipa = tmp.resolve("legacy-v1.ipa");
            writeStandaloneIpa(ipa, buildMobileProvision(TEST_UDID));
            WatchAppPackageValidator.InspectionResult inspection =
                    WatchAppPackageValidator.inspect(ipa, TEST_UDID, System.currentTimeMillis());

            AppConduitInstallSession install = new AppConduitInstallSession(
                    PAIR,
                    EPOCH,
                    "11111111-2222-4333-8444-bbbbbbbbbbbb",
                    ipa,
                    inspection,
                    1L,
                    1_000L,
                    1_700_000_000_000L,
                    AppConduitInstallSession.LEGACY_CONNECTOR_NAME);
            assertEquals(AppConduitInstallSession.LEGACY_CONNECTOR_NAME, install.connectorName());
            assertEquals(AppConduitInstallSession.LEGACY_CONNECTOR_SERVICE, install.connectorService());

            SecureRandom random = new SecureRandom();
            AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
            byte[] localD = addresses.initiatorClassD();
            byte[] remoteD = addresses.responderClassD();
            byte[] localC = addresses.initiatorClassC();
            byte[] remoteC = addresses.responderClassC();
            try (IdsModernSessionCoordinator phone = new IdsModernSessionCoordinator(
                         random, 100L, localD, remoteD, localC, remoteC,
                         "11111111-1111-4111-8111-111111111111", true);
                 IdsModernSessionCoordinator watch = new IdsModernSessionCoordinator(
                         random, 200L, remoteD, localD, remoteC, localC,
                         "22222222-2222-4222-8222-222222222222", true);
                 AcxSocketFramer.Decoder watchAcx = new AcxSocketFramer.Decoder()) {
                phone.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8);
                watch.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8);
                phone.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());
                watch.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());

                pumpIds(phone, watch, phone.startControl());
                pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                assertTrue(phone.dataLanesReadyForApplication());

                // 1. Verify V1 AppSyncConduit sends over Class D (Default-D and Urgent-D) cleanly!
                List<IdsModernSessionCoordinator.SessionEvent> phoneEvents = new ArrayList<>();
                List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
                byte[] t30 = AppSyncConduitCodec.encodeFetchAvailableSystemApps(List.of("com.apple.NanoHome"));
                pumpIdsCollect(phone, watch,
                        phone.sendAppSyncConduit(AppSyncConduitCodec.LEGACY_TOPIC, false, t30,
                                AppSyncConduitCodec.expiryForUnixMillis(System.currentTimeMillis(), 120L), true, null),
                        phoneEvents, watchEvents);
                IdsModernSessionCoordinator.SessionEvent rxT30 = watchEvents.stream()
                        .filter(e -> e.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED
                                && AppSyncConduitCodec.LEGACY_TOPIC.equals(e.topic))
                        .findFirst()
                        .orElse(null);
                assertNotNull("Watch must receive V1 appsyncconduit T=30", rxT30);
                assertTrue("V1 appsyncconduit must travel on Class-D connector, got " + rxT30.service,
                        IdsUtunConnectionName.isClassDIdentifier(rxT30.service));

                // 2. Open legacy V1 raw stream (account/com.apple.private.alloy.appconduit/domain) & run full 2-stage install!
                phoneEvents.clear();
                watchEvents.clear();
                pumpIdsCollect(phone, watch,
                        phone.openDedicatedRawStream(install.connectorName()),
                        phoneEvents, watchEvents);
                assertTrue("Phone V1 raw stream must join", phone.isRawStreamJoined(install.connectorService()));
                assertTrue("Watch V1 raw stream must join", watch.isRawStreamJoined(install.connectorService()));

                List<AcxSocketFramer.Frame> rxFrames = new ArrayList<>();
                long mono = 2_000L;
                long wall = 1_700_000_001_000L;

                // Stage 1: onChannelJoined -> T=1 (P=true)
                sendInstallStep(phone, watch, install.connectorService(), install.onChannelJoined(mono, wall), watchAcx, rxFrames);
                assertEquals(1, rxFrames.size());
                assertEquals(Boolean.TRUE, ((Map<?, ?>) AppleBinaryPropertyList.decode(rxFrames.get(0).payload())).get("P"));
                closeAcxFrames(rxFrames);

                // Watch T=2 (ER=0) -> Phone streams Stage 1 data chunks -> T=3 -> T=4 -> T=6 -> Stage 2 T=1 (P=false)!
                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                for (int i = 0; i < 64 && install.isActivelyStreaming(); i++) {
                    sendInstallStep(phone, watch, install.connectorService(),
                            install.poll(mono += 10, wall += 10, true, 0L), watchAcx, rxFrames);
                }
                assertTrue("Expected Stage 1 DATA frames", rxFrames.stream().anyMatch(f -> f.type == AcxSocketFramer.TYPE_DATA));
                closeAcxFrames(rxFrames);

                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                assertTrue("Expected Stage 1 T=4", rxFrames.stream().anyMatch(f -> isAcxPlistType(f, 4)));
                closeAcxFrames(rxFrames);

                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                assertTrue("Expected Stage 2 T=1 (P=false)", rxFrames.stream().anyMatch(f ->
                        isAcxPlistType(f, 1) && Boolean.FALSE.equals(((Map<?, ?>) AppleBinaryPropertyList.decode(f.payload())).get("P"))));
                closeAcxFrames(rxFrames);

                // Stage 2: T=2 -> stream -> T=3 -> T=4 -> T=6 -> COMPLETED!
                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                for (int i = 0; i < 64 && install.isActivelyStreaming(); i++) {
                    sendInstallStep(phone, watch, install.connectorService(),
                            install.poll(mono += 10, wall += 10, true, 0L), watchAcx, rxFrames);
                }
                assertTrue("Expected Stage 2 DATA frames", rxFrames.stream().anyMatch(f -> f.type == AcxSocketFramer.TYPE_DATA));
                closeAcxFrames(rxFrames);

                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                assertTrue("Expected Stage 2 T=4", rxFrames.stream().anyMatch(f -> isAcxPlistType(f, 4)));
                closeAcxFrames(rxFrames);

                deliverWatchAcxToInstall(phone, watch, install, AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)),
                        mono += 50, wall += 50, watchAcx, rxFrames);
                assertEquals(WatchAppInstallCodec.State.COMPLETED, install.snapshot().state());
                assertTrue("Expected ACX shutdown frame", rxFrames.stream().anyMatch(f -> f.type == AcxSocketFramer.TYPE_SHUTDOWN));
                closeAcxFrames(rxFrames);

                // Drain close -> closes V1 raw stream cleanly.
                sendInstallStep(phone, watch, install.connectorService(),
                        install.poll(mono + 100, wall + 100, true, 0L), watchAcx, rxFrames);
                assertTrue(install.isTerminal());
                assertFalse(phone.isRawStreamJoined(install.connectorService()));
                assertFalse("Staged IPA must be deleted after completion", Files.exists(ipa));
            } finally {
                install.destroy();
                addresses.destroy();
                Arrays.fill(localD, (byte) 0);
                Arrays.fill(remoteD, (byte) 0);
                Arrays.fill(localC, (byte) 0);
                Arrays.fill(remoteC, (byte) 0);
            }
        } finally {
            deleteTree(tmp);
        }
    }

    private static boolean hasKind(List<AppConduitCatalogSession.OutboundFrame> frames, AppConduitCatalogSession.RpcKind kind) {
        return findKind(frames, kind) != null;
    }

    private static AppConduitCatalogSession.OutboundFrame findKind(
            List<AppConduitCatalogSession.OutboundFrame> frames,
            AppConduitCatalogSession.RpcKind kind) {
        for (AppConduitCatalogSession.OutboundFrame f : frames) {
            if (f.kind() == kind) {
                return f;
            }
        }
        return null;
    }

    private static void sendInstallStep(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            String connectorService,
            AppConduitInstallSession.StepOutput step,
            AcxSocketFramer.Decoder watchAcx,
            List<AcxSocketFramer.Frame> rxFrames) {
        List<IdsModernSessionCoordinator.SessionEvent> phoneEvs = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchEvs = new ArrayList<>();
        try (step) {
            for (byte[] frame : step.rawFramesToSend()) {
                pumpIdsCollect(phone, watch, phone.sendRawStreamBytes(connectorService, frame), phoneEvs, watchEvs);
            }
            if (step.closeChannel || step.abortChannel) {
                pumpIdsCollect(phone, watch, phone.closeDedicatedRawStream(connectorService, step.abortChannel), phoneEvs, watchEvs);
            }
        }
        for (IdsModernSessionCoordinator.SessionEvent ev : watchEvs) {
            if (ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED
                    && IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE.equals(ev.topic)) {
                rxFrames.addAll(watchAcx.push(ev.payload()));
            }
        }
    }

    private static void deliverWatchAcxToInstall(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            AppConduitInstallSession install,
            byte[] watchAcxBytes,
            long mono,
            long wall,
            AcxSocketFramer.Decoder watchAcx,
            List<AcxSocketFramer.Frame> rxFrames) {
        List<IdsModernSessionCoordinator.SessionEvent> phoneEvs = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchEvs = new ArrayList<>();
        pumpIdsCollect(watch, phone, watch.sendRawStreamBytes(install.connectorService(), watchAcxBytes), watchEvs, phoneEvs);
        for (IdsModernSessionCoordinator.SessionEvent ev : phoneEvs) {
            if (ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED
                    && IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE.equals(ev.topic)) {
                sendInstallStep(phone, watch, install.connectorService(),
                        install.onRawBytes(ev.payload(), mono, wall), watchAcx, rxFrames);
            }
        }
    }

    private static boolean isAcxPlistType(AcxSocketFramer.Frame f, long expectedT) {
        if (f.type != AcxSocketFramer.TYPE_PLIST) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) AppleBinaryPropertyList.decode(f.payload());
        return Long.valueOf(expectedT).equals(map.get("T"));
    }

    private static void closeAcxFrames(List<AcxSocketFramer.Frame> frames) {
        for (AcxSocketFramer.Frame f : frames) {
            f.close();
        }
        frames.clear();
    }

    private record Packet(boolean toWatch, OrdinaryIkeAuth.DataClass dataClass, byte[] bytes) {}

    private static void pumpIds(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initial) {
        pumpIdsCollect(phone, watch, initial, new ArrayList<>(), new ArrayList<>());
    }

    private static void pumpIdsCollect(
            IdsModernSessionCoordinator firstSender,
            IdsModernSessionCoordinator firstReceiver,
            IdsModernSessionCoordinator.Output initial,
            List<IdsModernSessionCoordinator.SessionEvent> senderEvents,
            List<IdsModernSessionCoordinator.SessionEvent> receiverEvents) {
        ArrayDeque<Packet> queue = new ArrayDeque<>();
        try (initial) {
            for (IdsModernSessionCoordinator.SessionEvent ev : initial.events()) {
                senderEvents.add(ev.copy());
            }
            for (IdsModernSessionCoordinator.RoutedPacket pkt : initial.packets()) {
                queue.addLast(new Packet(true, pkt.dataClass, pkt.clearIpv6Packet()));
            }
        }
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 600) {
                throw new AssertionError("IDS loopback did not converge");
            }
            Packet pkt = queue.removeFirst();
            IdsModernSessionCoordinator target = pkt.toWatch ? firstReceiver : firstSender;
            List<IdsModernSessionCoordinator.SessionEvent> targetEvents = pkt.toWatch ? receiverEvents : senderEvents;
            try (IdsModernSessionCoordinator.Output out = target.accept(pkt.dataClass, pkt.bytes)) {
                for (IdsModernSessionCoordinator.SessionEvent ev : out.events()) {
                    targetEvents.add(ev.copy());
                }
                for (IdsModernSessionCoordinator.RoutedPacket next : out.packets()) {
                    queue.addLast(new Packet(!pkt.toWatch, next.dataClass, next.clearIpv6Packet()));
                }
            } finally {
                Arrays.fill(pkt.bytes, (byte) 0);
            }
        }
    }

    private static byte[] buildMobileProvision(String udid) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>Name</key><string>Legacy Dev Profile</string>\n"
                + "<key>UUID</key><string>11223344-5566-4777-8888-9900aabbccdd</string>\n"
                + "<key>TeamName</key><string>Legacy Team</string>\n"
                + "<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n"
                + "<key>Entitlements</key><dict><key>application-identifier</key><string>ABCDE12345.com.example.legacy.watch</string></dict>\n"
                + "<key>ExpirationDate</key><date>2099-01-01T00:00:00Z</date>\n"
                + "<key>ProvisionedDevices</key><array><string>" + udid + "</string></array>\n"
                + "</dict></plist>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0x30, (byte) 0x82, 0x01, 0x00});
        out.writeBytes(xml.getBytes(StandardCharsets.UTF_8));
        out.writeBytes(new byte[] {0x00, 0x00, 0x31, 0x00});
        return out.toByteArray();
    }

    private static void writeStandaloneIpa(Path dest, byte[] mobileProvision) throws IOException {
        String infoXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>CFBundleIdentifier</key><string>com.example.legacy.watch</string>\n"
                + "<key>CFBundleDisplayName</key><string>Legacy Watch</string>\n"
                + "<key>CFBundleShortVersionString</key><string>1.0</string>\n"
                + "<key>CFBundleExecutable</key><string>LegacyWatch</string>\n"
                + "<key>WKApplication</key><true/>\n"
                + "</dict></plist>";
        byte[] machO = new byte[64];
        machO[0] = (byte) 0xCF;
        machO[1] = (byte) 0xFA;
        machO[2] = (byte) 0xED;
        machO[3] = (byte) 0xFE;
        machO[4] = 0x0C;
        machO[5] = 0x00;
        machO[6] = 0x00;
        machO[7] = 0x01;

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(dest))) {
            zos.putNextEntry(new ZipEntry("Payload/LegacyWatch.app/Info.plist"));
            zos.write(infoXml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/LegacyWatch.app/LegacyWatch"));
            zos.write(machO);
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/LegacyWatch.app/_CodeSignature/CodeResources"));
            zos.write("<plist/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/LegacyWatch.app/embedded.mobileprovision"));
            zos.write(mobileProvision);
            zos.closeEntry();
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walk(root)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }
}
