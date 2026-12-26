package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Consolidated Phase M6 `:protocol-runtime` loopback tests:
 * (1) Legacy watchOS 7.6 (V1 Class-D appsyncconduit, WeatherCompanionCatalog V1, profiles T=8/9 V1,
 *     appconduit V1 raw-stream install, zero T=34, fail-closed canUninstall=false),
 * (2) Pre-10.3 watchOS 10.2 (V2 Class-C, zero T=34, fail-closed canUninstall=false),
 * (3) Consolidated M1 + M2 + M3 + M4 + M5 coexistence on one watchOS 26.2 ModernIdsSessionRunner
 *     session (Catalog + Storage + Preferences/Layout + Profiles + Installer RAW_STREAM +
 *     WatchConnectivity subService + 0x16 resource transfer).
 */
public final class WatchAppsCoexistenceProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";
    private static final String WATCH_UDID = "00008310-001A2B3C4D5E6F78";
    private static final String PROFILE_UUID = "11223344-5566-4777-8888-9900aabbccdd";
    private static final String WC_COEXIST_APP = "com.example.CoexistWcApp";

    @Test
    public void legacyWatchOs7_6UsesV1ClassDAppSyncWeatherCatalogProfilesAndV1AppConduitWithZeroT34()
            throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m6-wos76-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create(
                     CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, 16, "7.6.2", "18U80", "Watch5,1");
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            runner.observedWatchUdid = WATCH_UDID;

            assertEquals(AppSyncConduitCodec.LEGACY_TOPIC, runner.resolveAppSyncTopic());
            assertEquals(IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE, runner.resolveAppConduitSocketService());
            assertFalse(runner.peerSupportsAppRemovability());

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames,
                    IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE));

            // 1. WeatherCompanionCatalog announce -> V1 Class D appsyncconduit, T=30 follow-up, ZERO T=34!
            UUID weatherReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(weatherReq, epoch,
                            BridgeClock.elapsedRealtime() + 20_000L, WeatherCompanionCatalog.COMMAND),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            IdsModernSessionCoordinator.SessionEvent weatherT1 =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 1);
            assertNotNull("Weather counterpart catalog must announce on V1 appsyncconduit", weatherT1);
            assertTrue("V1 appsyncconduit must route over Class D", IdsUtunConnectionName.isClassDIdentifier(weatherT1.service));
            assertNotNull("Expected V1 T=30 follow-up", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 30));
            assertNull("watchOS 7.6 must NEVER emit T=34", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 34));

            // Watch queries phone catalog on V1 -> Phone replies on V1 Class D!
            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC,
                    AppSyncConduitCodec.encodeFetchBundleIdList(), true, null);
            IdsModernSessionCoordinator.SessionEvent weatherReply29 =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 29);
            assertNotNull("Expected Weather counterpart T=29 reply on V1 appsyncconduit", weatherReply29);
            assertEquals(AppSyncConduitCodec.LEGACY_TOPIC, runner.observedAppSyncTopic);

            // Complete the Weather T=1 reunion sync so the subsequent explicit REQUEST_WATCH_APPS sends a fresh V1 T=1.
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC,
                    AppleBinaryPropertyList.encode(Map.of("T", 2L, "IA", List.of())),
                    false, weatherT1.messageUuid);

            // 2. Catalog refresh -> V1 Class D T=1 (no RU/RS), ZERO T=34 -> T=2/T=24/T=31 -> fail-closed canUninstall=false!
            watchEvents.clear();
            UUID refreshReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(refreshReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppCatalogCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            IdsModernSessionCoordinator.SessionEvent t1Event =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 1);
            assertNotNull("Expected V1 T=1 Reunion Sync", t1Event);
            assertTrue(IdsUtunConnectionName.isClassDIdentifier(t1Event.service));
            Map<?, ?> t1Map = (Map<?, ?>) AppleBinaryPropertyList.decode(t1Event.payload());
            assertFalse("V1 T=1 must omit RU", t1Map.containsKey("RU"));
            assertFalse("V1 T=1 must omit RS", t1Map.containsKey("RS"));
            assertNull("V1 refresh must NEVER emit T=34", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 34));

            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 2L,
                            "IA", List.of(Map.of("B", "com.example.wos7app", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                    false, t1Event.messageUuid);
            IdsModernSessionCoordinator.SessionEvent t23Event =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 23);
            assertNotNull("Expected V1 T=23 fetchAppInfo", t23Event);
            assertNull("V1 T=2 must NEVER trigger T=34", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 34));

            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 24L,
                            "IL", List.of(Map.of("CFBundleIdentifier", "com.example.wos7app", "n", "Legacy App", "applicationType", 2L)))),
                    false, t23Event.messageUuid);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC,
                    AppleBinaryPropertyList.encode(Map.of("T", 31L, "IL", List.of())), false, null);

            String outAfterCatalog = captured.toString(StandardCharsets.UTF_8);
            WatchAppCatalogCodec.Snapshot snap = lastPublishedCatalog(outAfterCatalog);
            assertNotNull(snap);
            assertFalse(snap.removabilityObserved());
            assertFalse("watchOS 7.6 must stay fail-closed canUninstall=false", snap.canUninstall("com.example.wos7app"));
            assertTrue("V1 catalog refresh must reach APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterCatalog, refreshReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // Uninstall must fail closed without emitting T=3.
            watchEvents.clear();
            UUID badUninstall = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(badUninstall, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, "UNINSTALL_WATCH_APP:com.example.wos7app"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNull("Unconfirmed watchOS 7.6 app must never emit T=3",
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 3));
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), badUninstall, BridgeCommandCodec.Stage.FAILED));

            // 3. Provisioning profiles T=8/9 on V1 Class D!
            watchEvents.clear();
            UUID profReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(profReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppInstallCodec.COMMAND_REQUEST_PROFILES),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t8Event =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.LEGACY_TOPIC, 8);
            assertNotNull("Expected V1 T=8 fetchProfiles on Class D", t8Event);
            assertTrue(IdsUtunConnectionName.isClassDIdentifier(t8Event.service));

            byte[] t9 = AppleBinaryPropertyList.encode(Map.of(
                    "T", 9L,
                    "PX", Map.of(PROFILE_UUID, buildMobileProvision(WATCH_UDID, PROFILE_UUID))));
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.LEGACY_TOPIC, t9, false, t8Event.messageUuid);
            String outAfterProfiles = captured.toString(StandardCharsets.UTF_8);
            assertTrue("V1 profile fetch must reach APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterProfiles, profReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertNotNull("Expected BRIDGE_PROFILES_V1", lastPublishedProfiles(outAfterProfiles));

            // 4. Two-stage app install over V1 raw stream (com.apple.private.alloy.appconduit)!
            runFullTwoStageInstall(
                    filesRoot, session, runner, loop, outbound, epoch,
                    watchAcxFrames, AppConduitInstallSession.LEGACY_CONNECTOR_SERVICE,
                    IdsEncryptedChannelPolicy.APPCONDUIT_LEGACY_SERVICE, captured);
            assertEquals(WatchAppInstallCodec.State.COMPLETED,
                    lastPublishedInstall(captured.toString(StandardCharsets.UTF_8)).state());

            runner.cleanup();
            assertNull(runner.observedAppSyncTopic);
            assertNull(runner.appConduitCatalog);
            assertNull(runner.appConduitInstall);
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord rec : trackedRecords) rec.destroy();
            deleteTree(filesRoot);
        }
    }

    @Test
    public void watchOs10_2UsesV2ClassCWithZeroT34AndFailClosedRemovability() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create(
                     CompanionProtocolProfile.IOS_LEGACY_S3, 21, "10.2", "21S364", "Watch5,11");
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            assertEquals(AppSyncConduitCodec.TOPIC, runner.resolveAppSyncTopic());
            assertEquals(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, runner.resolveAppConduitSocketService());
            assertFalse(runner.peerSupportsAppRemovability());

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames,
                    IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE));

            UUID refreshReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(refreshReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppCatalogCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            IdsModernSessionCoordinator.SessionEvent t1Event =
                    findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 1);
            assertNotNull("watchOS 10.2 must use V2 appsyncconduit.v2", t1Event);
            assertFalse("V2 appsyncconduit.v2 must use Class C", IdsUtunConnectionName.isClassDIdentifier(t1Event.service));
            Map<?, ?> t1Map = (Map<?, ?>) AppleBinaryPropertyList.decode(t1Event.payload());
            assertFalse("Pre-10.3 T=1 must omit RU", t1Map.containsKey("RU"));
            assertFalse("Pre-10.3 T=1 must omit RS", t1Map.containsKey("RS"));
            assertNull("watchOS 10.2 must NEVER emit T=34", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 34));

            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 2L,
                            "RU", UUID.randomUUID().toString().toUpperCase(),
                            "RS", 3L,
                            "IA", List.of(Map.of("B", "com.example.wos102app", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                    false, t1Event.messageUuid);
            assertNull("watchOS 10.2 T=2 must NEVER emit T=34", findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 34));
            IdsModernSessionCoordinator.SessionEvent t23 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 23);
            assertNotNull(t23);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 24L,
                            "IL", List.of(Map.of("CFBundleIdentifier", "com.example.wos102app", "n", "WOS102 App", "applicationType", 2L)))),
                    false, t23.messageUuid);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of("T", 31L, "IL", List.of())), false, null);

            String stdout = captured.toString(StandardCharsets.UTF_8);
            WatchAppCatalogCodec.Snapshot snap = lastPublishedCatalog(stdout);
            assertNotNull(snap);
            assertFalse(snap.removabilityObserved());
            assertFalse(snap.canUninstall("com.example.wos102app"));
            assertTrue(hasStatus(stdout, refreshReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // Uninstall must reject fail-closed without sending T=3.
            watchEvents.clear();
            UUID uninstallReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(uninstallReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, "UNINSTALL_WATCH_APP:com.example.wos102app"),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertNull(findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 3));
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), uninstallReq, BridgeCommandCodec.Stage.FAILED));
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
        }
    }

    @Test
    public void consolidatedM1ToM5CoexistenceOnSingleWatchOs26_2Session() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m6-coexist-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        List<Path> preparedWcFiles = new ArrayList<>();
        WatchConnectivityResourceAccess.installPlatformPreparer((appFiles, pairId, file) -> {
            assertEquals(PAIR.toString(), pairId);
            preparedWcFiles.add(file);
        });

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.wcOutboundCommands = new LinkedBlockingQueue<>(64);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        try (FullLoopback loop = FullLoopback.create(
                     CompanionProtocolProfile.IOS_26_6, 25, "26.2", "23S303", "Watch7,5");
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            runner.observedWatchUdid = WATCH_UDID;

            assertEquals(AppSyncConduitCodec.TOPIC, runner.resolveAppSyncTopic());
            assertEquals(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, runner.resolveAppConduitSocketService());
            assertTrue(runner.peerSupportsAppRemovability());

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatch(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames,
                    IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE));

            // ── M1: Catalog sync + Removability (T=1/30/34 -> T=2/23/24/31/35) ──
            UUID m1Req = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(m1Req, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppCatalogCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t1 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 1);
            IdsModernSessionCoordinator.SessionEvent t30 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 30);
            IdsModernSessionCoordinator.SessionEvent t34 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 34);
            assertNotNull("M1 T=1 missing", t1);
            assertNotNull("M1 T=30 missing", t30);
            assertNotNull("M1 T=34 missing on watchOS 26.2", t34);

            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 2L,
                            "IA", List.of(Map.of("B", "com.example.timer", "V", "1", "RI", "1.0", "K", 2L, "W", 2L)))),
                    false, t1.messageUuid);
            IdsModernSessionCoordinator.SessionEvent t23 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 23);
            assertNotNull(t23);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 24L,
                            "IL", List.of(Map.of("CFBundleIdentifier", "com.example.timer", "n", "Timer", "applicationType", 2L)))),
                    false, t23.messageUuid);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of("T", 31L, "IL", List.of())), false, t30.messageUuid);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of("T", 35L, "RA", Map.of("com.example.timer", 1L))),
                    false, t34.messageUuid);

            WatchAppCatalogCodec.Snapshot m1Snap = lastPublishedCatalog(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(m1Snap);
            assertTrue(m1Snap.complete());
            assertTrue(m1Snap.canUninstall("com.example.timer"));
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), m1Req, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // ── M2: Storage usage refresh (NSS type 1 -> type 2) ──
            watchEvents.clear();
            UUID m2Req = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(m2Req, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchStorageCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent nssReq = findWatchProtobuf(
                    watchEvents, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.USAGE_REQUEST);
            assertNotNull("M2 NSS USAGE_REQUEST missing", nssReq);
            byte[] usageResp = encodeUsageProto(32_000_000_000L, 12_000_000_000L, 20_000_000_000L);
            deliverProtobufFromWatch(loop, session, runner, NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.USAGE_RESPONSE, true, usageResp, nssReq.messageUuid);
            assertTrue("M2 storage refresh must publish BRIDGE_STORAGE_V1",
                    captured.toString(StandardCharsets.UTF_8).contains(WatchStorageCodec.BRIDGE_PREFIX));
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), m2Req, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // ── M3: Preferences/Layout (inbound NPS backup + outbound staged write) ──
            watchEvents.clear();
            byte[] backupDock = encodeNpsBackupProto(
                    WatchAppPreferencesCodec.DOMAIN_CAROUSEL,
                    WatchAppPreferencesCodec.KEY_FAVORITE_APPLICATIONS,
                    AppleBinaryPropertyList.encode(List.of("com.apple.NanoClock")));
            deliverProtobufFromWatch(loop, session, runner, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULT_BACKUP, false, backupDock, null);
            UUID m3Req = UUID.randomUUID();
            String prefCmd = WatchAppPreferencesCodec.encodeUpdateCommand(
                    "{\"kind\":\"favoriteApplications\",\"bundleIds\":[\"com.apple.NanoClock\",\"com.example.timer\"]}");
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(m3Req, epoch, BridgeClock.elapsedRealtime() + 20_000L, prefCmd),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent npsWrite = findWatchProtobuf(
                    watchEvents, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
            assertNotNull("M3 NPS write missing", npsWrite);
            assertTrue("M3 must publish BRIDGE_APP_PREFS_V1",
                    captured.toString(StandardCharsets.UTF_8).contains(WatchAppPreferencesCodec.BRIDGE_PREFIX));

            // ── M4: Profiles (T=8/9) + Two-Stage Installer over dedicated RAW_STREAM ──
            watchEvents.clear();
            UUID m4ProfReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(m4ProfReq, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAppInstallCodec.COMMAND_REQUEST_PROFILES),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t8 = findWatchAppSyncEvent(watchEvents, AppSyncConduitCodec.TOPIC, 8);
            assertNotNull("M4 T=8 missing", t8);
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 9L,
                            "PX", Map.of(PROFILE_UUID, buildMobileProvision(WATCH_UDID, PROFILE_UUID)))),
                    false, t8.messageUuid);
            assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), m4ProfReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            runFullTwoStageInstall(
                    filesRoot, session, runner, loop, outbound, epoch,
                    watchAcxFrames, AppConduitInstallSession.CONNECTOR_SERVICE,
                    IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, captured);
            assertEquals(WatchAppInstallCodec.State.COMPLETED,
                    lastPublishedInstall(captured.toString(StandardCharsets.UTF_8)).state());

            // ── M5: WatchConnectivity subService message + 0x16 transferFile alongside M1 live update ──
            session.wcOutboundCommands.offer("WC_SET_ALLOWLIST:" + WC_COEXIST_APP);
            runner.appServices.drainWatchConnectivityCommands(0x41);
            flushPendingNormalFrames(session);
            assertTrue(session.wcOutboundCommands.isEmpty());

            // Inbound WC sendMessage (type 1) on subService
            byte[] pizPayload = PizBufCodec.encodeJsonDictionary("{\"ping\":\"coexist\"}", 1024);
            byte[] wcMsgPayload = null;
            try (WatchConnectivityProtoCodec.MessageRequest wcReq = new WatchConnectivityProtoCodec.MessageRequest(
                    WatchConnectivityProtoCodec.PROTOCOL_VERSION, pizPayload, true, true, true, null)) {
                wcMsgPayload = wcReq.encode();
                deliverWatchConnectivityProtobufFromWatch(loop, session, runner, WC_COEXIST_APP,
                        WatchConnectivityProtoCodec.TYPE_REQUEST, wcMsgPayload);
            } finally {
                Arrays.fill(pizPayload, (byte) 0);
                if (wcMsgPayload != null) Arrays.fill(wcMsgPayload, (byte) 0);
            }

            // Inbound WC 0x16 transferFile on subService
            byte[] fileBody = "coexistence-file-content".getBytes(StandardCharsets.UTF_8);
            byte[] headerBplist = AppleBinaryPropertyList.encode(Map.of(
                    "ids-message-resource-transfer-url", "file:///coexist.bin",
                    "ids-message-resource-transfer-total-bytes", (long) fileBody.length,
                    "ids-message-resource-transfer-data", fileBody,
                    "ids-message-resource-transfer-metadata", Map.of(
                            "t", 1L,
                            "u", PizBufCodec.encodeJsonDictionary("{\"phase\":\"M6\"}", 1024))));
            byte[] payload01 = new byte[1 + headerBplist.length];
            payload01[0] = 0x01;
            System.arraycopy(headerBplist, 0, payload01, 1, headerBplist.length);

            IdsModernSessionCoordinator phoneIds = loop.phoneBridge.ids();
            IdsModernSessionCoordinator.DataState phoneClassC = phoneIds.requireJoinedDataState(
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE)
                            .serviceConnectorName.encode());
            IdsSocketPairCodec.DataMessage resMsg = new IdsSocketPairCodec.DataMessage(
                    IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                    901, 7, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), WC_COEXIST_APP, payload01, null);
            IdsModernSessionCoordinator.OutputBuilder outBuilder = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneIds.dataChannelEngine.processSocketPairMessage(phoneClassC, resMsg, outBuilder);
                try (IdsModernSessionCoordinator.Output coordOut = outBuilder.build()) {
                    boolean handled = false;
                    for (IdsModernSessionCoordinator.SessionEvent ev : coordOut.events()) {
                        if (runner.outputProcessor.handleWatchConnectivityInboundEvent(ev, 0x41)) {
                            handled = true;
                        }
                    }
                    assertTrue("Expected M5 0x16 RESOURCE_RECEIVED handled", handled);
                }
            } finally {
                resMsg.destroy();
            }

            // Verify M1 catalog still receives a live T=4 install update cleanly after M2/M3/M4/M5 traffic!
            deliverAppSyncFromWatch(loop, session, runner, AppSyncConduitCodec.TOPIC,
                    AppleBinaryPropertyList.encode(Map.of(
                            "T", 4L,
                            "IL", List.of(Map.of(
                                    "CFBundleIdentifier", "com.example.standalone.watch",
                                    "n", "Standalone Watch",
                                    "applicationType", 2L)))),
                    false, null);

            String allStdout = captured.toString(StandardCharsets.UTF_8);
            assertEquals("WatchConnectivityResourceAccess must prepare inbound 0x16 file", 1, preparedWcFiles.size());
            assertTrue(Files.isRegularFile(preparedWcFiles.get(0)));
            assertTrue("Expected M5 BRIDGE_WC_V1:", allStdout.contains(WatchConnectivityCodec.BRIDGE_STATE_PREFIX));
            assertTrue("Expected M5 BRIDGE_WC_EVENT_V1: message", allStdout.contains("\"channel\":\"message\""));
            assertTrue("Expected M5 BRIDGE_WC_EVENT_V1: file", allStdout.contains("\"fileName\":\"coexist.bin\""));
            WatchAppCatalogCodec.Snapshot finalCatalog = lastPublishedCatalog(allStdout);
            assertNotNull(finalCatalog);
            assertTrue("M1 catalog must stay responsive after M2-M5 activity",
                    finalCatalog.installed().stream().anyMatch(a -> "com.example.standalone.watch".equals(a.bundleId())));

            // Full session teardown clears every M1-M6 runtime state holder cleanly.
            runner.cleanup();
            assertNull(runner.appConduitCatalog);
            assertNull(runner.appConduitInstall);
            assertNull(runner.appConduitProfiles);
            assertNull(runner.observedAppSyncTopic);
            assertNull(runner.watchStorageSession);
            assertNull(runner.appPreferencesMirror);
            assertNull(runner.watchConnectivity);
        } finally {
            System.setOut(savedOut);
            WatchConnectivityResourceAccess.installPlatformPreparer((a, p, f) -> { });
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord rec : trackedRecords) rec.destroy();
            WatchAppPreferencesMirror.clearAll(filesRoot);
            deleteTree(filesRoot);
        }
    }

    private static void runFullTwoStageInstall(
            Path filesRoot,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            FullLoopback loop,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            UUID epoch,
            List<AcxSocketFramer.Frame> watchAcxFrames,
            String expectedConnectorService,
            String expectedTopic,
            ByteArrayOutputStream captured) throws Exception {
        Path stagingDir = filesRoot.resolve("app-install-staging");
        Files.createDirectories(stagingDir);
        String installId = "11111111-2222-4333-8444-aaaaaaaaaaaa";
        Path stagedIpa = stagingDir.resolve(installId + ".ipa");
        writeStandaloneIpa(stagedIpa, buildMobileProvision(WATCH_UDID, PROFILE_UUID));
        String sha = sha256Hex(Files.readAllBytes(stagedIpa));

        closeFrames(watchAcxFrames);
        UUID installReqId = UUID.randomUUID();
        ProtocolHost.queueStructuredRequest(
                new BridgeCommandCodec.Request(
                        installReqId,
                        epoch,
                        BridgeClock.elapsedRealtime() + 20_000L,
                        WatchAppInstallCodec.installAppCommand(installId, sha)),
                outbound);
        runner.drainOutboundAppMessages(0x41);
        flushPendingNormalFrames(session);

        assertTrue(hasStatus(captured.toString(StandardCharsets.UTF_8), installReqId, BridgeCommandCodec.Stage.HAL_CONSUMED));
        assertNotNull(runner.appConduitInstall);
        assertEquals(expectedConnectorService, runner.appConduitInstall.connectorService());
        assertEquals(expectedTopic, runner.appConduitInstall.connectorName().service);

        for (int i = 0; i < 32 && findAcxDictType(watchAcxFrames, 1) < 0; i++) {
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);
        }
        int s1t1 = findAcxDictType(watchAcxFrames, 1);
        assertTrue("Expected Stage 1 T=1 on " + expectedTopic, s1t1 >= 0);
        assertEquals(Boolean.TRUE, decodeAcxDict(watchAcxFrames.get(s1t1)).get("P"));

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)));
        for (int i = 0; i < 64 && !hasAcxDataSentinel(watchAcxFrames); i++) {
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);
        }
        assertTrue("Expected Stage 1 Streamable ZIP sentinel", hasAcxDataSentinel(watchAcxFrames));

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)));
        assertTrue("Expected Stage 1 T=4", findAcxDictType(watchAcxFrames, 4) >= 0);

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)));
        int s2t1 = findAcxDictType(watchAcxFrames, 1);
        assertTrue("Expected Stage 2 T=1", s2t1 >= 0);
        assertEquals(Boolean.FALSE, decodeAcxDict(watchAcxFrames.get(s2t1)).get("P"));

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)));
        for (int i = 0; i < 128 && !hasAcxDataSentinel(watchAcxFrames); i++) {
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);
        }
        assertTrue("Expected Stage 2 Streamable ZIP sentinel", hasAcxDataSentinel(watchAcxFrames));

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)));
        assertTrue("Expected Stage 2 T=4", findAcxDictType(watchAcxFrames, 4) >= 0);

        closeFrames(watchAcxFrames);
        deliverWatchRawStreamFromWatch(loop, session, runner, expectedConnectorService,
                AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)));
        runner.appServices.pollAppConduitInstall(0x41);
        flushPendingNormalFrames(session);
    }

    private static HalTransportSession newSession(
            FakeBluetoothController hci,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            String operationalPairingId) {
        return new HalTransportSession(
                hci,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                outbound,
                false,
                operationalPairingId);
    }

    private static FakeBluetoothController.PeerHandler forwardPhoneAclToWatch(
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            FullLoopback loop,
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents,
            AcxSocketFramer.Decoder watchAcxDecoder,
            List<AcxSocketFramer.Frame> watchAcxFrames,
            String expectedInstallTopic) {
        return new FakeBluetoothController.PeerHandler() {
            @Override
            public void onAclFromCompanion(FakeBluetoothController controller, int handle, int cid, byte[] payload) {
                session.aclCredits.complete(handle, 1);
                record Frame(boolean toWatch, byte[] bytes) {}
                ArrayDeque<Frame> queue = new ArrayDeque<>();
                queue.addLast(new Frame(true, payload.clone()));
                int steps = 0;
                while (!queue.isEmpty()) {
                    if (++steps > 400) throw new AssertionError("ERTM pump did not converge");
                    Frame frame = queue.removeFirst();
                    NormalLinkIdsSessionBridge receiver = frame.toWatch ? loop.watchBridge : loop.phoneBridge;
                    NormalLinkIdsSessionBridge.Output out = receiver.acceptErtmFrame(frame.bytes);
                    try {
                        if (frame.toWatch) {
                            for (IdsModernSessionCoordinator.SessionEvent ev : out.idsEvents()) {
                                watchEvents.add(ev.copy());
                                if (ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED
                                        && expectedInstallTopic.equals(ev.topic)) {
                                    byte[] raw = ev.payload();
                                    try {
                                        watchAcxFrames.addAll(watchAcxDecoder.push(raw));
                                    } finally {
                                        Arrays.fill(raw, (byte) 0);
                                    }
                                }
                            }
                            for (byte[] next : out.ertmFrames()) {
                                queue.addLast(new Frame(false, next.clone()));
                            }
                            out.close();
                        } else {
                            for (byte[] next : out.ertmFrames()) {
                                queue.addLast(new Frame(true, next.clone()));
                            }
                            try {
                                runner.outputProcessor.processModernIdsOutput(out, 0x41, "LOOPBACK PHONE RX");
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            }
                        }
                    } finally {
                        Arrays.fill(frame.bytes, (byte) 0);
                    }
                }
            }
        };
    }

    private static void deliverAppSyncFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String wireTopic,
            byte[] payload,
            boolean expectReply,
            String responseTo) throws Exception {
        long expiry = expectReply ? AppSyncConduitCodec.expiryForUnixMillis(System.currentTimeMillis(), 120L) : 0L;
        try (NormalLinkIdsSessionBridge.Output fromWatch =
                     loop.watchBridge.sendAppSyncConduit(wireTopic, false, payload, expiry, expectReply, responseTo)) {
            for (byte[] ertmFrame : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "WATCH APPSYNC RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverWatchRawStreamFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String connectorService,
            byte[] rawFrame) throws Exception {
        try (NormalLinkIdsSessionBridge.Output fromWatch =
                     loop.watchBridge.sendRawStreamBytes(connectorService, rawFrame)) {
            for (byte[] ertmFrame : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "WATCH APPCONDUIT RAW RX");
            }
        } finally {
            Arrays.fill(rawFrame, (byte) 0);
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String topic,
            int protobufType,
            boolean response,
            byte[] payload,
            String responseTo) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        IdsModernSessionCoordinator.MessageMetadata meta = response
                ? watchIds.applicationMessages.nextResponseToIdentifier(responseTo)
                : watchIds.applicationMessages.nextOneWay();
        try (IdsModernSessionCoordinator.Output coordOut =
                     watchIds.appSender.sendApplicationProtobuf(topic, meta, protobufType, response, payload)) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
                byte[] ipv6 = pkt.clearIpv6Packet();
                byte[] ertmFrame = null;
                try {
                    ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                    if (ertmFrame != null) {
                        NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                        runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "WATCH PROTO RX");
                    }
                } finally {
                    Arrays.fill(ipv6, (byte) 0);
                    if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
                }
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverWatchConnectivityProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String subService,
            int protobufType,
            byte[] payload) throws Exception {
        try (NormalLinkIdsSessionBridge.Output fromWatch = loop.watchBridge.sendWatchConnectivityProtobuf(
                subService, protobufType, payload, true, true, null, 15L, System.currentTimeMillis())) {
            for (byte[] ertmFrame : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "WATCH WC RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static IdsModernSessionCoordinator.SessionEvent findWatchAppSyncEvent(
            List<IdsModernSessionCoordinator.SessionEvent> events, String expectedTopic, int expectedType) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED
                    && expectedTopic.equals(ev.topic)
                    && ev.command == IdsSocketPairCodec.COMMAND_DICTIONARY) {
                byte[] payload = ev.payload();
                try {
                    if (AppSyncConduitCodec.peekMessageType(payload) == expectedType) {
                        return ev;
                    }
                } catch (IllegalArgumentException ignored) {
                } finally {
                    Arrays.fill(payload, (byte) 0);
                }
            }
        }
        return null;
    }

    private static IdsModernSessionCoordinator.SessionEvent findWatchProtobuf(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic, int protobufType) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                    && topic.equals(ev.topic)
                    && ev.protobufType == protobufType) {
                return ev;
            }
        }
        return null;
    }

    private static int findAcxDictType(List<AcxSocketFramer.Frame> frames, long expectedT) {
        for (int i = 0; i < frames.size(); i++) {
            AcxSocketFramer.Frame f = frames.get(i);
            if (f.type == AcxSocketFramer.TYPE_PLIST) {
                Map<?, ?> dict = decodeAcxDict(f);
                if (Long.valueOf(expectedT).equals(dict.get("T"))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static Map<?, ?> decodeAcxDict(AcxSocketFramer.Frame frame) {
        byte[] bytes = frame.payload();
        try {
            return (Map<?, ?>) AppleBinaryPropertyList.decode(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static boolean hasAcxDataSentinel(List<AcxSocketFramer.Frame> frames) {
        ByteArrayOutputStream combined = new ByteArrayOutputStream();
        for (AcxSocketFramer.Frame f : frames) {
            if (f.type == AcxSocketFramer.TYPE_DATA) {
                byte[] b = f.payload();
                combined.writeBytes(b);
                Arrays.fill(b, (byte) 0);
            }
        }
        byte[] all = combined.toByteArray();
        return all.length >= 4
                && all[all.length - 4] == 0x50
                && all[all.length - 3] == 0x4B
                && all[all.length - 2] == 0x01
                && all[all.length - 1] == 0x02;
    }

    private static void closeFrames(List<AcxSocketFramer.Frame> frames) {
        for (AcxSocketFramer.Frame f : frames) {
            f.close();
        }
        frames.clear();
    }

    private static WatchAppCatalogCodec.Snapshot lastPublishedCatalog(String stdout) {
        WatchAppCatalogCodec.Snapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAppCatalogCodec.BRIDGE_PREFIX)) {
                latest = WatchAppCatalogCodec.decodeJson(line.substring(WatchAppCatalogCodec.BRIDGE_PREFIX.length()));
            }
        }
        return latest;
    }

    private static WatchAppInstallCodec.ProfilesSnapshot lastPublishedProfiles(String stdout) {
        WatchAppInstallCodec.ProfilesSnapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX)) {
                latest = WatchAppInstallCodec.decodeProfilesJson(
                        line.substring(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX.length()));
            }
        }
        return latest;
    }

    private static WatchAppInstallCodec.InstallSnapshot lastPublishedInstall(String stdout) {
        WatchAppInstallCodec.InstallSnapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX)) {
                latest = WatchAppInstallCodec.decodeInstallJson(
                        line.substring(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX.length()));
            }
        }
        return latest;
    }

    private static boolean hasStatus(String stdout, UUID requestId, BridgeCommandCodec.Stage expected) {
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] frame = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                BridgeCommandCodec.Status status = BridgeCommandCodec.decodeStatus(frame);
                if (requestId.equals(status.id()) && expected == status.stage()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static byte[] encodeUsageProto(long capacity, long used, long available) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarintField(out, 1, used);
        writeVarintField(out, 2, available);
        writeVarintField(out, 5, 1L);
        writeVarintField(out, 6, 0L);

        ByteArrayOutputStream appSize = new ByteArrayOutputStream();
        writeVarintField(appSize, 1, 5_000_000L);
        writeVarintField(appSize, 2, 100_000_000L);
        writeVarintField(appSize, 3, 25_000_000L);
        ByteArrayOutputStream app = new ByteArrayOutputStream();
        writeStringField(app, 1, "Timer");
        writeStringField(app, 2, "com.example.timer");
        writeStringField(app, 3, "1.0");
        writeStringField(app, 4, "Example");
        writeVarintField(app, 5, 1L);
        writeBytesField(app, 6, appSize.toByteArray());
        writeBytesField(out, 26, app.toByteArray());

        ByteArrayOutputStream catSize = new ByteArrayOutputStream();
        writeVarintField(catSize, 1, 5_000_000L);
        writeVarintField(catSize, 2, 100_000_000L);
        writeVarintField(catSize, 3, 25_000_000L);
        ByteArrayOutputStream cat = new ByteArrayOutputStream();
        writeStringField(cat, 1, "Apps");
        writeStringField(cat, 2, "CAT_APPS");
        writeBytesField(cat, 3, catSize.toByteArray());
        writeBytesField(out, 27, cat.toByteArray());

        writeVarintField(out, 28, capacity);
        return out.toByteArray();
    }

    private static byte[] encodeNpsBackupProto(String domain, String key, byte[] bplistValue) {
        ByteArrayOutputStream keyMsg = new ByteArrayOutputStream();
        writeStringField(keyMsg, 1, key);
        writeBytesField(keyMsg, 3, bplistValue);

        ByteArrayOutputStream backup = new ByteArrayOutputStream();
        writeStringField(backup, 1, domain);
        writeBytesField(backup, 2, keyMsg.toByteArray());
        return backup.toByteArray();
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeStringField(ByteArrayOutputStream out, int field, String value) {
        writeBytesField(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.writeBytes(value);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static byte[] buildMobileProvision(String udid, String uuid) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>Name</key><string>Coexistence Dev Profile</string>\n"
                + "<key>UUID</key><string>" + uuid + "</string>\n"
                + "<key>TeamName</key><string>Coexistence Team</string>\n"
                + "<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n"
                + "<key>Entitlements</key><dict><key>application-identifier</key><string>ABCDE12345.com.example.standalone.watch</string></dict>\n"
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
                + "<key>CFBundleIdentifier</key><string>com.example.standalone.watch</string>\n"
                + "<key>CFBundleDisplayName</key><string>Standalone Watch</string>\n"
                + "<key>CFBundleShortVersionString</key><string>1.0</string>\n"
                + "<key>CFBundleExecutable</key><string>StandaloneWatch</string>\n"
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
            zos.putNextEntry(new ZipEntry("Payload/StandaloneWatch.app/Info.plist"));
            zos.write(infoXml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/StandaloneWatch.app/StandaloneWatch"));
            zos.write(machO);
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/StandaloneWatch.app/_CodeSignature/CodeResources"));
            zos.write("<plist/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Payload/StandaloneWatch.app/embedded.mobileprovision"));
            zos.write(mobileProvision);
            zos.closeEntry();
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId, List<PairingSessionRecord> track) {
        SecureRandom random = new SecureRandom();
        byte[] generation = ByteBuffer.allocate(16)
                .putLong(pairId.getMostSignificantBits())
                .putLong(pairId.getLeastSignificantBits())
                .array();
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, new byte[]{1, 2, 3, 4, 5, 6},
                1, new byte[]{6, 5, 4, 3, 2, 1},
                0, new byte[]{1, 2, 3, 4, 5, 6},
                new byte[16], new byte[16], new byte[16], 16);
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
                    "Apple Watch Ultra", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID);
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
                    "Watch7,5",
                    "n218ap",
                    CB_UUID,
                    NR_UUID,
                    IdsRuntimeTestPair.LOCAL_IDS_UUID);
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
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED);
            track.add(current);
            current = current.prepareIsPairedCommit(true);
            track.add(current);
            current = current.confirmIsPairedCommit(true);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
            track.add(current);
            return current;
        } finally {
            if (peer != null) peer.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : peerNotifies) notify.destroy();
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

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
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

    /** Full bidirectional Phone <-> Watch NormalLinkIdsSessionBridge with configurable peer Hello version. */
    private static final class FullLoopback implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final NormalLinkIdsSessionBridge watchBridge;
        final NormalLinkPipeSession watchPipe;

        private FullLoopback(
                NormalLinkIdsSessionBridge phoneBridge,
                NormalLinkIdsSessionBridge watchBridge,
                NormalLinkPipeSession watchPipe) {
            this.phoneBridge = phoneBridge;
            this.watchBridge = watchBridge;
            this.watchPipe = watchPipe;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchBridge.close();
        }

        static FullLoopback create(
                CompanionProtocolProfile profile,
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
            AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial peerMat = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] localSnapshot = localMat.privateSnapshot();
            byte[] peerSnapshot = peerMat.privateSnapshot();
            byte[] localIdentity = localMat.identityPayload();
            byte[] localClassDPub = localMat.classDPublicKeysPayload();
            byte[] localClassCPub = localMat.classCPublicKeysPayload();
            byte[] peerIdentity = peerMat.identityPayload();
            byte[] peerClassDPub = peerMat.classDPublicKeysPayload();
            byte[] peerClassCPub = peerMat.classCPublicKeysPayload();
            byte[] localUuid = IdsRuntimeTestPair.sequence(40, 16);
            byte[] remoteUuid = IdsRuntimeTestPair.sequence(60, 16);
            byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
            byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
            OrdinaryIkeAuth.PeerMaterial peerForInit =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassDPub, peerClassCPub);
            OrdinaryIkeAuth.PeerMaterial peerForResp =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(localIdentity, localClassDPub, localClassCPub);
            NormalLinkIdsSessionBridge phone = null;
            NormalLinkIdsSessionBridge watch = null;
            try {
                OrdinaryIkeAuth.ResponderProfile initProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, localPrelude, "iPhone", "23C54", IdsRuntimeTestPair.LOCAL_IDS_UUID, 1, true, true);
                OrdinaryIkeAuth.ResponderProfile respProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, remotePrelude, "Apple Watch", peerBuild, IdsRuntimeTestPair.PEER_IDS_UUID, 1, true, true);

                OrdinaryClassDSession classDInit = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classDResp = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                OrdinaryClassDSession classCInit = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classCResp = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                NormalLinkPipeSession phonePipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x40, 0x41, false),
                        NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        localPrelude, remotePrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDInit, classCInit);
                NormalLinkPipeSession watchPipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x41, 0x40, false),
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        remotePrelude, localPrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDResp, classCResp);

                pumpPipes(phonePipe, watchPipe);
                assertEquals(NormalLinkPipeSession.Phase.READY, phonePipe.phase());
                assertEquals(NormalLinkPipeSession.Phase.READY, watchPipe.phase());

                IdsModernSessionCoordinator phoneIds = new IdsModernSessionCoordinator(
                        random, 100L, localD, remoteD, localC, remoteC, IdsRuntimeTestPair.LOCAL_IDS_UUID, true);
                IdsModernSessionCoordinator watchIds = new IdsModernSessionCoordinator(
                        random, 300L, remoteD, localD, remoteC, localC, IdsRuntimeTestPair.PEER_IDS_UUID, true);
                phoneIds.useProfile(profile);
                watchIds.useProfile(profile);

                phone = new NormalLinkIdsSessionBridge(phonePipe, phoneIds);
                watch = new NormalLinkIdsSessionBridge(watchPipe, watchIds);
                phone.enableAppConduitChannel(null);
                watch.enableAppConduitChannel(null);

                pumpErtm(phone, watch, phone.startControl());
                // Inject the target watchOS productVersion/build into Phone's observed peer Hello!
                IdsRuntimeTestPair.injectObservedPeerHello(
                        phoneIds, peerMaxVersion, peerProductVersion, peerBuild, peerModel);
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                assertTrue(phoneIds.dataLanesReadyForApplication());

                FullLoopback result = new FullLoopback(phone, watch, watchPipe);
                phone = null;
                watch = null;
                return result;
            } finally {
                if (phone != null) phone.close();
                if (watch != null) watch.close();
                addresses.destroy();
                peerForInit.destroy();
                peerForResp.destroy();
                localMat.destroy();
                peerMat.destroy();
                Arrays.fill(localD, (byte) 0);
                Arrays.fill(remoteD, (byte) 0);
                Arrays.fill(localC, (byte) 0);
                Arrays.fill(remoteC, (byte) 0);
                Arrays.fill(localSnapshot, (byte) 0);
                Arrays.fill(peerSnapshot, (byte) 0);
            }
        }

        private static void pumpPipes(NormalLinkPipeSession phonePipe, NormalLinkPipeSession watchPipe) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            queue.addLast(new Frame(true, phonePipe.start()));
            queue.addLast(new Frame(false, watchPipe.start()));
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 200) throw new AssertionError("Normal-link pipes did not reach NORMAL");
                Frame f = queue.removeFirst();
                NormalLinkPipeSession receiver = f.toWatch ? watchPipe : phonePipe;
                try (NormalLinkPipeSession.InboundResult res = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : res.immediateErtmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }

        private static void pumpErtm(
                NormalLinkIdsSessionBridge phone,
                NormalLinkIdsSessionBridge watch,
                NormalLinkIdsSessionBridge.Output initial) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            try (initial) {
                for (byte[] f : initial.ertmFrames()) queue.addLast(new Frame(true, f.clone()));
            }
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 500) throw new AssertionError("ERTM IDS loopback did not converge");
                Frame f = queue.removeFirst();
                NormalLinkIdsSessionBridge receiver = f.toWatch ? watch : phone;
                try (NormalLinkIdsSessionBridge.Output reply = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : reply.ertmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }
    }
}
