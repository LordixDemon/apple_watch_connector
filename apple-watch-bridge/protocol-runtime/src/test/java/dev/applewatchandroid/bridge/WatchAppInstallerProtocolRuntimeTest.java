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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * End-to-end runtime integration tests for Phase M4:
 * command routing/validation/timeouts, Watch UDID capture without leaking to logs,
 * full two-stage AppConduit raw-stream install over ERTM+ESP+TCP+IDS loopback,
 * validation failure / cancel / cleanup behavior, and AppSyncConduit T=6/7, 8/9, 12/13
 * provisioning profile routing before AppConduitCatalogSession.
 */
public final class WatchAppInstallerProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";
    private static final String WATCH_UDID = "00008310-001A2B3C4D5E6F78";
    private static final String PROFILE_UUID = "11223344-5566-4777-8888-9900aabbccdd";

    @Test
    public void desktopCommandsValidateAndRouteAllFiveM4CommandsWithExpectedTimeouts() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        try {
            String tokenUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
            String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

            long before = BridgeClock.elapsedRealtime();
            UUID r1 = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + r1 + ":"
                            + WatchAppInstallCodec.installAppCommand(tokenUuid, sha),
                    queue));
            ProtocolHost.OutboundAppMessage m1 = queue.remove();
            assertEquals(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, m1.topic);
            assertEquals(r1, m1.request.id());
            long installTimeout = m1.request.deadlineMs() - before;
            assertTrue("Expected ~20s HAL_CONSUMED timeout for install, got " + installTimeout,
                    installTimeout >= 15_000L && installTimeout <= 25_000L);

            UUID r2 = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + r2 + ":" + WatchAppInstallCodec.COMMAND_CANCEL_INSTALL,
                    queue));
            ProtocolHost.OutboundAppMessage m2 = queue.remove();
            assertEquals(IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE, m2.topic);
            assertEquals(WatchAppInstallCodec.COMMAND_CANCEL_INSTALL, m2.request.command());

            before = BridgeClock.elapsedRealtime();
            UUID r3 = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + r3 + ":" + WatchAppInstallCodec.COMMAND_REQUEST_PROFILES,
                    queue));
            ProtocolHost.OutboundAppMessage m3 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m3.topic);
            long profTimeout = m3.request.deadlineMs() - before;
            assertTrue("Expected ~60s timeout for profile fetch, got " + profTimeout,
                    profTimeout >= 55_000L && profTimeout <= 65_000L);

            UUID r4 = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + r4 + ":"
                            + WatchAppInstallCodec.installProfileCommand(tokenUuid, sha),
                    queue));
            ProtocolHost.OutboundAppMessage m4 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m4.topic);

            UUID r5 = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + r5 + ":"
                            + WatchAppInstallCodec.removeProfileCommand(PROFILE_UUID),
                    queue));
            ProtocolHost.OutboundAppMessage m5 = queue.remove();
            assertEquals(AppSyncConduitCodec.TOPIC, m5.topic);

            // Malformed inputs MUST be rejected eagerly without queuing.
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID()
                            + ":INSTALL_WATCH_APP_FILE:../escape:" + sha,
                    queue));
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID()
                            + ":INSTALL_WATCH_PROFILE_FILE:" + tokenUuid + ":NOTHEX",
                    queue));
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID()
                            + ":REMOVE_WATCH_PROFILE:not-a-uuid",
                    queue));
            assertTrue(queue.isEmpty());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void fullTwoStageInstallThroughModernIdsLoopbackCapturesUdidAndCleansUpStagedFile() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m4-install-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        try (FullLoopback loop = FullLoopback.create();
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatchWithRunner(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames));

            // 1. Deliver PropertiesChanged with UDID + serial on Class C -> runner.observedWatchUdid populated!
            deliverWatchPropertiesChanged(loop, session, runner, WATCH_UDID, "FHL123456789");
            assertEquals(WATCH_UDID, runner.observedWatchUdid);
            // Verify raw UDID is NOT printed in any non-WATCH_DEVICE_PROPERTIES_V1 log line.
            for (String line : captured.toString(StandardCharsets.UTF_8).split("\\R")) {
                if (!line.startsWith(WatchHardwareProperties.PREFIX)) {
                    assertFalse("UDID must never leak into logs: " + line, line.contains(WATCH_UDID));
                }
            }

            // 2. Stage a valid signed WatchKit .ipa whose embedded.mobileprovision includes WATCH_UDID.
            Path stagingDir = filesRoot.resolve("app-install-staging");
            Files.createDirectories(stagingDir);
            String installId = "11111111-2222-4333-8444-aaaaaaaaaaaa";
            Path stagedIpa = stagingDir.resolve(installId + ".ipa");
            writeStandaloneIpa(stagedIpa, buildMobileProvision(WATCH_UDID, false, "2099-01-01T00:00:00Z"));
            String sha = sha256Hex(Files.readAllBytes(stagedIpa));

            // 3. Dispatch INSTALL_WATCH_APP_FILE -> immediate HAL_CONSUMED + OPENING_CHANNEL -> raw stream opens!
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

            assertTrue("Install request must reach HAL_CONSUMED immediately",
                    hasStatus(captured.toString(StandardCharsets.UTF_8), installReqId, BridgeCommandCodec.Stage.HAL_CONSUMED));
            assertNotNull("Install session must be active", runner.appConduitInstall);

            // Pump until Watch receives Stage 1 T=1 (P=true).
            for (int i = 0; i < 32 && findAcxDictType(watchAcxFrames, 1) < 0; i++) {
                runner.appServices.pollAppConduitInstall(0x41);
                flushPendingNormalFrames(session);
            }
            int stage1T1 = findAcxDictType(watchAcxFrames, 1);
            assertTrue("Watch must receive Stage 1 T=1", stage1T1 >= 0);
            Map<?, ?> t1Dict = decodeAcxDict(watchAcxFrames.get(stage1T1));
            assertEquals(Boolean.TRUE, t1Dict.get("P"));
            assertEquals("com.example.standalone.watch", t1Dict.get("WI"));

            // Watch replies T=2 (ER=0) -> Phone streams Stage 1 DATA chunks ending with 50 4B 01 02!
            closeFrames(watchAcxFrames);
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)));
            for (int i = 0; i < 64 && !hasAcxDataSentinel(watchAcxFrames); i++) {
                runner.appServices.pollAppConduitInstall(0x41);
                flushPendingNormalFrames(session);
            }
            assertTrue("Watch must receive Stage 1 Streamable ZIP sentinel", hasAcxDataSentinel(watchAcxFrames));

            // Watch replies T=3 (ER=0) -> Phone sends Stage 1 T=4 InstallMetadata!
            closeFrames(watchAcxFrames);
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)));
            assertTrue("Watch must receive Stage 1 T=4", findAcxDictType(watchAcxFrames, 4) >= 0);

            // Watch replies T=6 (ER=0) for Stage 1 -> Phone immediately sends Stage 2 T=1 (P=false)!
            closeFrames(watchAcxFrames);
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)));
            int stage2T1 = findAcxDictType(watchAcxFrames, 1);
            assertTrue("Watch must receive Stage 2 T=1", stage2T1 >= 0);
            Map<?, ?> t1Stage2Dict = decodeAcxDict(watchAcxFrames.get(stage2T1));
            assertEquals(Boolean.FALSE, t1Stage2Dict.get("P"));

            // Watch replies T=2 (ER=0) -> Phone streams Stage 2 DATA chunks ending with 50 4B 01 02!
            closeFrames(watchAcxFrames);
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)));
            for (int i = 0; i < 128 && !hasAcxDataSentinel(watchAcxFrames); i++) {
                runner.appServices.pollAppConduitInstall(0x41);
                flushPendingNormalFrames(session);
            }
            assertTrue("Watch must receive Stage 2 Streamable ZIP sentinel", hasAcxDataSentinel(watchAcxFrames));

            // Watch replies T=3 (ER=0) -> Phone sends Stage 2 T=4 (with embedded PD profile)!
            closeFrames(watchAcxFrames);
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)));
            int stage2T4 = findAcxDictType(watchAcxFrames, 4);
            assertTrue("Watch must receive Stage 2 T=4", stage2T4 >= 0);
            Map<?, ?> t4Dict = decodeAcxDict(watchAcxFrames.get(stage2T4));
            assertTrue("Stage 2 T=4 must include embedded provisioning profile PD map",
                    t4Dict.get("PD") instanceof Map<?, ?> pdMap
                            && pdMap.get("embedded.mobileprovision") instanceof byte[] pd
                            && pd.length > 0);

            // Watch sends T=5 (PG=0.50) and T=6 (ER=0) -> COMPLETED!
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 5L, "PG", 0.50)));
            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)));
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);

            String stdout = captured.toString(StandardCharsets.UTF_8);
            WatchAppInstallCodec.InstallSnapshot finalSnap = lastPublishedInstall(stdout);
            assertNotNull("Expected BRIDGE_APP_INSTALL_V1 snapshot", finalSnap);
            assertEquals(WatchAppInstallCodec.State.COMPLETED, finalSnap.state());
            assertEquals(WatchAppPackageValidator.ProfileUdidStatus.MATCHED, finalSnap.profileUdidStatus());
            assertEquals("com.example.standalone.watch", finalSnap.bundleId());
            assertEquals(1.0, finalSnap.progress(), 0.001);
            assertFalse("Staged .ipa MUST be deleted upon completion", Files.exists(stagedIpa));
            closeFrames(watchAcxFrames);
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void cancelAndValidationFailureAndCleanupHandleStagedFilesSafely() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m4-cancel-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        try (FullLoopback loop = FullLoopback.create();
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatchWithRunner(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames));

            Path stagingDir = filesRoot.resolve("app-install-staging");
            Files.createDirectories(stagingDir);

            // 1. Mismatched SHA-256 -> emits FAILED snapshot, deletes staged file, does NOT poison session!
            String badId = "11111111-2222-4333-8444-bbbbbbbbbbbb";
            Path badIpa = stagingDir.resolve(badId + ".ipa");
            writeStandaloneIpa(badIpa, null);
            UUID badReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            badReqId, epoch, BridgeClock.elapsedRealtime() + 20_000L,
                            WatchAppInstallCodec.installAppCommand(
                                    badId, "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertFalse("Invalid staged .ipa must be deleted", Files.exists(badIpa));
            assertTrue("Bad install request must reach FAILED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8), badReqId, BridgeCommandCodec.Stage.FAILED));
            WatchAppInstallCodec.InstallSnapshot failSnap =
                    lastPublishedInstall(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(failSnap);
            assertEquals(WatchAppInstallCodec.State.FAILED, failSnap.state());
            assertEquals("SHA256_MISMATCH", failSnap.errorDomain());
            assertTrue("Session must NOT be poisoned after validation failure",
                    loop.phoneBridge.ids().dataLanesReadyForApplication());

            // 2. Start valid install, then cancel mid-install (CANCEL_WATCH_APP_INSTALL -> T=7 -> Watch T=8 -> CANCELLED).
            String cancelId = "11111111-2222-4333-8444-cccccccccccc";
            Path cancelIpa = stagingDir.resolve(cancelId + ".ipa");
            writeStandaloneIpa(cancelIpa, null);
            String sha = sha256Hex(Files.readAllBytes(cancelIpa));
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            UUID.randomUUID(), epoch, BridgeClock.elapsedRealtime() + 20_000L,
                            WatchAppInstallCodec.installAppCommand(cancelId, sha)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);

            UUID cancelReqId = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            cancelReqId, epoch, BridgeClock.elapsedRealtime() + 20_000L,
                            WatchAppInstallCodec.COMMAND_CANCEL_INSTALL),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertTrue("Cancel request must reach HAL_CONSUMED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8), cancelReqId, BridgeCommandCodec.Stage.HAL_CONSUMED));
            assertTrue("Watch must receive T=7 Cancel", findAcxDictType(watchAcxFrames, 7) >= 0);

            deliverWatchRawStreamFromWatch(loop, session, runner,
                    AcxSocketFramer.encodePlist(Map.of("T", 8L)));
            runner.appServices.pollAppConduitInstall(0x41);
            flushPendingNormalFrames(session);
            WatchAppInstallCodec.InstallSnapshot cancelledSnap =
                    lastPublishedInstall(captured.toString(StandardCharsets.UTF_8));
            assertEquals(WatchAppInstallCodec.State.CANCELLED, cancelledSnap.state());
            assertFalse("Cancelled staged .ipa must be deleted", Files.exists(cancelIpa));
            assertTrue("Revision must advance monotonically across back-to-back installs",
                    cancelledSnap.revision() > failSnap.revision());

            // 3. Cleanup clears observedWatchUdid, appConduitInstall, and appConduitProfiles.
            runner.observedWatchUdid = WATCH_UDID;
            runner.cleanup();
            assertNull(runner.appConduitInstall);
            assertNull(runner.appConduitProfiles);
            assertNull(runner.observedWatchUdid);
            closeFrames(watchAcxFrames);
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void provisioningProfilesT6T8T12RouteBeforeCatalogAndPublishBridgeProfilesV1() throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m4-profiles-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        try (FullLoopback loop = FullLoopback.create();
             AcxSocketFramer.Decoder unusedDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> unusedFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatchWithRunner(session, runner, loop, watchEvents, unusedDecoder, unusedFrames));

            // 1. REQUEST_WATCH_PROFILES -> sends urgent T=8 -> Watch replies T=9 -> publishes BRIDGE_PROFILES_V1!
            UUID fetchReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            fetchReq, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAppInstallCodec.COMMAND_REQUEST_PROFILES),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t8 = findWatchAppSyncEvent(watchEvents, 8);
            assertNotNull("Expected T=8 FetchProfiles on appsyncconduit.v2", t8);

            byte[] profileData = buildMobileProvision(WATCH_UDID, false, "2099-01-01T00:00:00Z");
            byte[] t9 = AppleBinaryPropertyList.encode(Map.of(
                    "T", 9L,
                    "PX", Map.of(PROFILE_UUID, profileData)));
            deliverAppSyncFromWatch(loop, session, runner, t9, t8.messageUuid);

            String outAfterFetch = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Fetch profiles must complete with APP_RESPONSE_RECEIVED",
                    hasStatus(outAfterFetch, fetchReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            WatchAppInstallCodec.ProfilesSnapshot snap1 = lastPublishedProfiles(outAfterFetch);
            assertNotNull("Expected BRIDGE_PROFILES_V1 snapshot", snap1);
            assertEquals(1, snap1.profiles().size());
            assertEquals(PROFILE_UUID, snap1.profiles().get(0).uuid());
            assertEquals("Test Watch Profile", snap1.profiles().get(0).name());
            // Profile name/UUID MUST NOT leak in non-BRIDGE_PROFILES_V1 log lines!
            for (String line : outAfterFetch.split("\\R")) {
                if (!line.startsWith(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX)) {
                    assertFalse("Profile name must not leak to logs: " + line, line.contains("Test Watch Profile"));
                    assertFalse("Profile UUID must not leak to logs: " + line, line.contains(PROFILE_UUID));
                }
            }

            // 2. INSTALL_WATCH_PROFILE_FILE -> sends T=6, deletes staged file -> Watch replies T=7 -> auto-sends T=8!
            watchEvents.clear();
            Path stagingDir = filesRoot.resolve("app-install-staging");
            Files.createDirectories(stagingDir);
            String profToken = "11111111-2222-4333-8444-dddddddddddd";
            Path stagedProf = stagingDir.resolve(profToken + ".mobileprovision");
            Files.write(stagedProf, profileData);
            String profSha = sha256Hex(profileData);

            UUID installProfReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            installProfReq, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAppInstallCodec.installProfileCommand(profToken, profSha)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            assertFalse("Staged .mobileprovision must be deleted after queuing T=6", Files.exists(stagedProf));
            IdsModernSessionCoordinator.SessionEvent t6 = findWatchAppSyncEvent(watchEvents, 6);
            assertNotNull("Expected T=6 InstallProfile", t6);

            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 7L)), t6.messageUuid);
            assertTrue("Install profile must complete with APP_RESPONSE_RECEIVED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8),
                            installProfReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertNotNull("Successful T=7 must trigger automatic T=8 refresh", findWatchAppSyncEvent(watchEvents, 8));

            // 3. REMOVE_WATCH_PROFILE -> sends T=12 -> Watch replies T=13 -> auto-sends T=8!
            watchEvents.clear();
            UUID removeProfReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            removeProfReq, epoch, BridgeClock.elapsedRealtime() + 60_000L,
                            WatchAppInstallCodec.removeProfileCommand(PROFILE_UUID)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);
            IdsModernSessionCoordinator.SessionEvent t12 = findWatchAppSyncEvent(watchEvents, 12);
            assertNotNull("Expected T=12 RemoveProfile", t12);

            watchEvents.clear();
            deliverAppSyncFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 13L)), t12.messageUuid);
            assertTrue("Remove profile must complete with APP_RESPONSE_RECEIVED",
                    hasStatus(captured.toString(StandardCharsets.UTF_8),
                            removeProfReq, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            IdsModernSessionCoordinator.SessionEvent followUpT8 = findWatchAppSyncEvent(watchEvents, 8);
            assertNotNull("Successful T=13 must trigger automatic T=8 refresh", followUpT8);

            // Empty T=9 confirms profile list is now empty.
            deliverAppSyncFromWatch(loop, session, runner,
                    AppleBinaryPropertyList.encode(Map.of("T", 9L, "PX", Map.of())), followUpT8.messageUuid);
            WatchAppInstallCodec.ProfilesSnapshot snapAfterRemove =
                    lastPublishedProfiles(captured.toString(StandardCharsets.UTF_8));
            assertNotNull(snapAfterRemove);
            assertTrue(snapAfterRemove.profiles().isEmpty());
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            deleteTempTree(filesRoot);
        }
    }

    @Test
    public void openDedicatedRawStreamFailureRollsBackInstallSessionSoSubsequentInstallSucceedsImmediately()
            throws Exception {
        Path filesRoot = Files.createTempDirectory("watch-m4-rollback-");
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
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

        try (FullLoopback loop = FullLoopback.create();
             FullLoopback brokenLoop = FullLoopback.create();
             AcxSocketFramer.Decoder watchAcxDecoder = new AcxSocketFramer.Decoder()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            // Close brokenLoop.phoneBridge so BOTH openDedicatedRawStream and the best-effort rollback
            // closeDedicatedRawStream throw IllegalStateException after runner.appConduitInstall is assigned.
            brokenLoop.phoneBridge.close();
            runner.activeIdsBridge = brokenLoop.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;

            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            List<AcxSocketFramer.Frame> watchAcxFrames = new ArrayList<>();
            hci.addPeer(forwardPhoneAclToWatchWithRunner(session, runner, loop, watchEvents, watchAcxDecoder, watchAcxFrames));

            Path stagingDir = filesRoot.resolve("app-install-staging");
            Files.createDirectories(stagingDir);

            // 1. First install fails AFTER runner.appConduitInstall = installSession when openDedicatedRawStream throws!
            // Rollback closeDedicatedRawStream also throws, proving a secondary throw cannot mask FAILED snapshot.
            String failId = "11111111-2222-4333-8444-eeeeeeeeeee1";
            Path failIpa = stagingDir.resolve(failId + ".ipa");
            writeStandaloneIpa(failIpa, null);
            String failSha = sha256Hex(Files.readAllBytes(failIpa));

            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            UUID.randomUUID(), epoch, BridgeClock.elapsedRealtime() + 20_000L,
                            WatchAppInstallCodec.installAppCommand(failId, failSha)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);

            assertNull("Rollback must clear runner.appConduitInstall so next install is not wedged",
                    runner.appConduitInstall);
            assertFalse("Rollback must delete staged .ipa", Files.exists(failIpa));
            WatchAppInstallCodec.InstallSnapshot failSnap =
                    lastPublishedInstall(captured.toString(StandardCharsets.UTF_8));
            assertNotNull("FAILED snapshot must still be published even when rollback closeDedicatedRawStream throws",
                    failSnap);
            assertEquals(WatchAppInstallCodec.State.FAILED, failSnap.state());
            assertEquals(failId, failSnap.installId());
            assertTrue("FAILED snapshot revision must advance beyond initial OPENING_CHANNEL revision",
                    failSnap.revision() >= 2L);

            // 2. Attach live healthy bridge: subsequent install MUST succeed immediately without 130s wedge!
            runner.activeIdsBridge = loop.phoneBridge;
            String okId = "11111111-2222-4333-8444-eeeeeeeeeee2";
            Path okIpa = stagingDir.resolve(okId + ".ipa");
            writeStandaloneIpa(okIpa, null);
            String okSha = sha256Hex(Files.readAllBytes(okIpa));

            UUID okReq = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            okReq, epoch, BridgeClock.elapsedRealtime() + 20_000L,
                            WatchAppInstallCodec.installAppCommand(okId, okSha)),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            assertTrue("Subsequent install request must reach HAL_CONSUMED immediately",
                    hasStatus(captured.toString(StandardCharsets.UTF_8), okReq, BridgeCommandCodec.Stage.HAL_CONSUMED));
            assertNotNull("Subsequent install session must be active", runner.appConduitInstall);
            for (int i = 0; i < 32 && findAcxDictType(watchAcxFrames, 1) < 0; i++) {
                runner.appServices.pollAppConduitInstall(0x41);
                flushPendingNormalFrames(session);
            }
            assertTrue("Subsequent install must join fresh raw stream and deliver Stage 1 T=1",
                    findAcxDictType(watchAcxFrames, 1) >= 0);
            closeFrames(watchAcxFrames);
        } finally {
            System.setOut(savedOut);
            restoreProperty("watch.files", prevFiles);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            session.cleanup();
            for (PairingSessionRecord r : trackedRecords) r.destroy();
            deleteTempTree(filesRoot);
        }
    }

    // --- Helpers ---

    private static FakeBluetoothController.PeerHandler forwardPhoneAclToWatchWithRunner(
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            FullLoopback loop,
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents,
            AcxSocketFramer.Decoder watchAcxDecoder,
            List<AcxSocketFramer.Frame> watchAcxFrames) {
        return new FakeBluetoothController.PeerHandler() {
            @Override
            public void onAclFromCompanion(FakeBluetoothController controller, int handle, int cid, byte[] payload) {
                session.aclCredits.complete(handle, 1);
                record Frame(boolean toWatch, byte[] bytes) {}
                ArrayDeque<Frame> queue = new ArrayDeque<>();
                queue.addLast(new Frame(true, payload.clone()));
                int steps = 0;
                while (!queue.isEmpty()) {
                    if (++steps > 400) throw new AssertionError("ERTM loopback pump did not converge");
                    Frame frame = queue.removeFirst();
                    try {
                        if (frame.toWatch) {
                            try (NormalLinkIdsSessionBridge.Output out = loop.watchBridge.acceptErtmFrame(frame.bytes)) {
                                for (IdsModernSessionCoordinator.SessionEvent ev : out.idsEvents()) {
                                    if (ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED) {
                                        watchEvents.add(ev.copy());
                                    } else if (ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED) {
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
                            }
                        } else {
                            NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(frame.bytes);
                            List<byte[]> replies = phoneOut.ertmFrames();
                            try {
                                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "LOOPBACK WATCH->PHONE");
                            } catch (Exception err) {
                                throw new AssertionError("Runner failed processing Watch->Phone IDS output", err);
                            }
                            for (byte[] next : replies) {
                                queue.addLast(new Frame(true, next));
                            }
                        }
                    } finally {
                        Arrays.fill(frame.bytes, (byte) 0);
                    }
                }
            }
        };
    }

    private static void deliverWatchRawStreamFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] rawBytes) throws Exception {
        try (NormalLinkIdsSessionBridge.Output fromWatch =
                     loop.watchBridge.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, rawBytes)) {
            for (byte[] ertm : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertm);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH RAW RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverAppSyncFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            byte[] payload,
            String responseTo) throws Exception {
        try (NormalLinkIdsSessionBridge.Output fromWatch =
                     loop.watchBridge.sendAppSyncConduit(true, payload, 0L, false, responseTo)) {
            for (byte[] ertm : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertm);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH APPSYNC RX");
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void deliverWatchPropertiesChanged(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String udid,
            String serial) throws Exception {
        List<NanoRegistryPropertyCodec.Property> props = List.of(
                new NanoRegistryPropertyCodec.Property(
                        "UDID",
                        NanoRegistryPropertyCodec.PropertyValue.string(udid)),
                new NanoRegistryPropertyCodec.Property(
                        "serialNumber",
                        NanoRegistryPropertyCodec.PropertyValue.string(serial)));
        NanoRegistryPropertyCodec.PropertiesChanged msg =
                new NanoRegistryPropertyCodec.PropertiesChanged(true, props, null);
        try (NormalLinkIdsSessionBridge.Output fromWatch = loop.watchBridge.sendClassC(msg)) {
            for (byte[] ertm : fromWatch.ertmFrames()) {
                NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertm);
                runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, "TEST WATCH PROPS RX");
            }
        } finally {
            msg.destroy();
        }
        flushPendingNormalFrames(session);
    }

    private static IdsModernSessionCoordinator.SessionEvent findWatchAppSyncEvent(
            List<IdsModernSessionCoordinator.SessionEvent> events, int expectedType) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (AppSyncConduitCodec.TOPIC.equals(ev.topic)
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

    private static boolean hasAcxDataSentinel(List<AcxSocketFramer.Frame> frames) {
        ByteArrayOutputStream combined = new ByteArrayOutputStream();
        for (AcxSocketFramer.Frame f : frames) {
            if (f.type == AcxSocketFramer.TYPE_DATA) {
                byte[] chunk = f.payload();
                try {
                    combined.write(chunk, 0, chunk.length);
                } finally {
                    Arrays.fill(chunk, (byte) 0);
                }
            }
        }
        byte[] all = combined.toByteArray();
        return all.length >= 4
                && all[all.length - 4] == 0x50
                && all[all.length - 3] == 0x4B
                && all[all.length - 2] == 0x01
                && all[all.length - 1] == 0x02;
    }

    private static int findAcxDictType(List<AcxSocketFramer.Frame> frames, int expectedType) {
        for (int i = 0; i < frames.size(); i++) {
            AcxSocketFramer.Frame f = frames.get(i);
            if (f.type == AcxSocketFramer.TYPE_PLIST) {
                Map<?, ?> dict = decodeAcxDict(f);
                Object t = dict.get("T");
                if (t instanceof Number n && n.intValue() == expectedType) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static Map<?, ?> decodeAcxDict(AcxSocketFramer.Frame frame) {
        byte[] payload = frame.payload();
        try {
            return (Map<?, ?>) AppleBinaryPropertyList.decode(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    private static void closeFrames(List<AcxSocketFramer.Frame> frames) {
        for (AcxSocketFramer.Frame f : frames) {
            f.close();
        }
        frames.clear();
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

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static void writeStandaloneIpa(Path path, byte[] profileBytes) throws IOException {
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
        // MH_MAGIC_64 (0xFEEDFACF LE), CPU_TYPE_ARM64 (0x0100000C LE)
        machO[0] = (byte) 0xCF; machO[1] = (byte) 0xFA; machO[2] = (byte) 0xED; machO[3] = (byte) 0xFE;
        machO[4] = 0x0C; machO[5] = 0x00; machO[6] = 0x00; machO[7] = 0x01;
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            putEntry(zos, "Payload/StandaloneWatch.app/Info.plist", infoXml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/StandaloneWatch.app/StandaloneWatch", machO);
            putEntry(zos, "Payload/StandaloneWatch.app/_CodeSignature/CodeResources", "<plist/>".getBytes(StandardCharsets.UTF_8));
            if (profileBytes != null) {
                putEntry(zos, "Payload/StandaloneWatch.app/embedded.mobileprovision", profileBytes);
            }
        }
    }

    private static byte[] buildMobileProvision(String udid, boolean allDevices, String expIso) {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n")
                .append("<plist version=\"1.0\"><dict>\n")
                .append("<key>UUID</key><string>").append(PROFILE_UUID).append("</string>\n")
                .append("<key>Name</key><string>Test Watch Profile</string>\n")
                .append("<key>TeamName</key><string>Example Dev Team</string>\n")
                .append("<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n")
                .append("<key>Entitlements</key><dict><key>application-identifier</key><string>ABCDE12345.com.example.standalone.watch</string></dict>\n")
                .append("<key>ExpirationDate</key><date>").append(expIso).append("</date>\n");
        if (allDevices) {
            xml.append("<key>ProvisionsAllDevices</key><true/>\n");
        } else if (udid != null) {
            xml.append("<key>ProvisionedDevices</key><array><string>").append(udid).append("</string></array>\n");
        }
        xml.append("</dict></plist>");
        byte[] prefix = new byte[] {0x30, (byte) 0x82, 0x01, 0x00};
        byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
        byte[] suffix = new byte[] {0x00, 0x00, 0x31, 0x00};
        byte[] out = new byte[prefix.length + body.length + suffix.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(body, 0, out, prefix.length, body.length);
        System.arraycopy(suffix, 0, out, prefix.length + body.length, suffix.length);
        return out;
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static void deleteTempTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            List<Path> paths = new ArrayList<>();
            walk.forEach(paths::add);
            for (int i = paths.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(paths.get(i));
            }
        }
    }

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId,
            List<PairingSessionRecord> track) {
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

    private static final class FullLoopback implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final NormalLinkIdsSessionBridge watchBridge;

        private FullLoopback(NormalLinkIdsSessionBridge phoneBridge, NormalLinkIdsSessionBridge watchBridge) {
            this.phoneBridge = phoneBridge;
            this.watchBridge = watchBridge;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchBridge.close();
        }

        static FullLoopback create() {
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
                        addresses, remotePrelude, "Apple Watch", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID, 1, true, true);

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
                IdsModernSessionCoordinator phoneIds = new IdsModernSessionCoordinator(
                        random, 100L, localD, remoteD, localC, remoteC, IdsRuntimeTestPair.LOCAL_IDS_UUID, true);
                IdsModernSessionCoordinator watchIds = new IdsModernSessionCoordinator(
                        random, 300L, remoteD, localD, remoteC, localC, IdsRuntimeTestPair.PEER_IDS_UUID, true);
                phoneIds.useProfile(CompanionProtocolProfile.IOS_26_6);
                watchIds.useProfile(CompanionProtocolProfile.IOS_26_6);

                phone = new NormalLinkIdsSessionBridge(phonePipe, phoneIds);
                watch = new NormalLinkIdsSessionBridge(watchPipe, watchIds);
                phone.enableAppConduitChannel(null);
                watch.enableAppConduitChannel(null);

                pumpErtm(phone, watch, phone.startControl());
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                assertTrue(phoneIds.dataLanesReadyForApplication());

                FullLoopback result = new FullLoopback(phone, watch);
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
