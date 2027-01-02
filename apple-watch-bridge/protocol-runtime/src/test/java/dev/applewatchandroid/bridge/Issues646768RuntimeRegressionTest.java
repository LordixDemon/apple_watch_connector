package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * Protocol-runtime regression tests for Issues #68 (ScanDiagnostics &amp; awaitPairedTarget rssi=127),
 * #67 / #64 (S3 max=26 -> IOS_27_0_1 step-up, CONTROL_PROFILE_MISMATCH identity/state-verified
 * persistence, and Legacy S2 UPDATE_RESET_CHECKPOINT handling).
 */
public final class Issues646768RuntimeRegressionTest {
    private static final String LOCAL_IDS_UUID = IdsRuntimeTestPair.LOCAL_IDS_UUID;
    private static final String PEER_IDS_UUID = IdsRuntimeTestPair.PEER_IDS_UUID;
    private static final String CB_UUID = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String NR_UUID = "10213243-5465-7687-98a9-bacbdcedfe0f";
    private static final byte[] LOCAL_ADDR = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1};

    @Test
    public void scanDiagnosticsExcludesInvalidRssi127AndUpgradesFe25SampleWhenFull() {
        PrintStream previousOut = System.out;
        List<String> lines = new ArrayList<>();
        try {
            System.setOut(new PrintStream(new PairingStrategyContractTest.LineDispatchOutputStream(lines::add),
                    true, StandardCharsets.UTF_8));
            NormalLinkLifecycleManager.ScanDiagnostics diag = new NormalLinkLifecycleManager.ScanDiagnostics(0L);
            byte[] leEvent = new byte[]{0x3E, 0x02, 0x02, 0x01};
            byte[] addr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
            byte[] meta = new byte[]{0x6C, 0x40, 0x30, 0x00, (byte) 0xD8, 0x18, 0x0C};

            // Add 4 distinct FE25 setup samples with invalid RSSI=127 (filling fe25Samples to cap 4)
            byte[] firstAd = null;
            for (int i = 0; i < 4; i++) {
                byte[] ad = buildFe25SetupAd(WatchSetupMetadataCodec.encodeIdentifier(4, 10000 + i, 19, 14), meta);
                if (i == 0) firstAd = ad;
                HciCodec.AdvertisingReport r = new HciCodec.AdvertisingReport(
                        0, 1, addr, 127, ad, HciCodec.parseWatchSetupPayload(ad));
                diag.observe(leEvent, List.of(r));
            }
            diag.write("SCAN SUMMARY");
            String firstSummary = String.join("\n", lines);
            assertTrue("Expected bestSetupRssi=unavailable, got: " + firstSummary,
                    firstSummary.contains("bestSetupRssi=unavailable"));
            assertTrue("Expected unavailableSetupRssi=4, got: " + firstSummary,
                    firstSummary.contains("unavailableSetupRssi=4"));
            assertFalse("Must never report bestSetupRssi=127", firstSummary.contains("bestSetupRssi=127"));

            // Now observe the first FE25 field again with a valid RSSI=-62 (while fe25Samples already has size 4)
            lines.clear();
            HciCodec.AdvertisingReport valid = new HciCodec.AdvertisingReport(
                    0, 1, addr, -62, firstAd, HciCodec.parseWatchSetupPayload(firstAd));
            diag.observe(leEvent, List.of(valid));
            diag.write("SCAN SUMMARY FINAL");
            String finalOut = String.join("\n", lines);
            assertTrue("Expected bestSetupRssi=-62, got: " + finalOut, finalOut.contains("bestSetupRssi=-62"));
            assertTrue("Expected unavailableSetupRssi=4, got: " + finalOut, finalOut.contains("unavailableSetupRssi=4"));
            assertTrue("Expected upgraded sample rssi=-62 even at map cap 4, got: " + finalOut,
                    finalOut.contains("SCAN FE25 SAMPLE: field=" + HciCodec.toHex(firstAd) + " rssi=-62"));
        } finally {
            System.setOut(previousOut);
        }
    }

    @Test
    public void awaitPairedTargetRejectsInvalidRssi127OnAppleAndLegacyBeacons() throws Exception {
        // 1. Apple 0x004C proximity fallback skips rssi=127 and matches valid -45
        HalTransportSession appleSession = IdsRuntimeTestPair.newSession(null, false);
        byte[] appleBeacon = new byte[]{0x05, (byte) 0xFF, 0x4C, 0x00, 0x10, 0x01};
        byte[] addrBad = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1};
        byte[] addrGood = new byte[]{0x06, 0x07, 0x08, 0x09, 0x0A, (byte) 0xC2};
        appleSession.packets.offer(new HalTransportSession.Packet(
                HalTransportSession.PacketKind.EVENT, leAdvReportEvent(0, 1, addrBad, appleBeacon, 127)));
        appleSession.packets.offer(new HalTransportSession.Packet(
                HalTransportSession.PacketKind.EVENT, leAdvReportEvent(0, 1, addrGood, appleBeacon, -45)));
        HciCodec.AdvertisingReport matchedApple = appleSession.normalLink.awaitPairedTarget(2_000L);
        assertNotNull(matchedApple);
        assertEquals(-45, matchedApple.rssi);
        assertArrayEquals(addrGood, matchedApple.address);

        // 2. Legacy S2 proximity fallback skips rssi=127 and matches valid -60
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, new byte[]{0x77, 0x66, 0x55, 0x44, 0x33, (byte) 0xC9},
                1, new byte[]{0x77, 0x66, 0x55, 0x44, 0x33, (byte) 0xC9},
                randomBytes(16), randomBytes(16), randomBytes(16), 16);
        PairingSessionRecord s2 = PairingSessionRecord.createLegacyBonded(
                randomBytes(16),
                PairingStrategyId.SEQUENTIAL_S2,
                IdsLinkKind.IDS_BT_LINK,
                bond,
                true, 0, new byte[8], "Apple Watch", "16U569", "Watch3,4",
                CB_UUID, NR_UUID, LOCAL_IDS_UUID, null);
        try {
            HalTransportSession legacySession = IdsRuntimeTestPair.newSession(null, false);
            legacySession.activePairingSessionRecord = s2;
            byte[] s2NameAd = completeNameAd("22222CAA");
            legacySession.packets.offer(new HalTransportSession.Packet(
                    HalTransportSession.PacketKind.EVENT, leAdvReportEvent(0, 1, addrBad, s2NameAd, 127)));
            legacySession.packets.offer(new HalTransportSession.Packet(
                    HalTransportSession.PacketKind.EVENT, leAdvReportEvent(0, 1, addrGood, s2NameAd, -60)));
            HciCodec.AdvertisingReport matchedLegacy = legacySession.normalLink.awaitPairedTarget(2_000L);
            assertNotNull(matchedLegacy);
            assertEquals(-60, matchedLegacy.rssi);
            assertArrayEquals(addrGood, matchedLegacy.address);
        } finally {
            s2.destroy();
            Arrays.fill(bond, (byte) 0);
        }
    }

    @Test
    public void directIpsecS3StepsUpMax26ToIos27WhilePreservingWatchOs11Contracts() {
        List<PairingSessionRecord> records = new ArrayList<>();
        try {
            HalTransportSession s3Max26OldBuild = IdsRuntimeTestPair.newSession(null, false);
            s3Max26OldBuild.activePairingSessionRecord = createS3Record(records, "23S303", 26);
            assertEquals("S3 Watch on watchOS 26.6 (max=26) must advertise IOS_27_0_1 to discover watchOS 27 OTA",
                    CompanionProtocolProfile.IOS_27_0_1, s3Max26OldBuild.companionProfile());

            HalTransportSession s3Max24 = IdsRuntimeTestPair.newSession(null, false);
            s3Max24.activePairingSessionRecord = createS3Record(records, "22U95", 24);
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, s3Max24.companionProfile());
        } finally {
            records.forEach(PairingSessionRecord::destroy);
        }
    }

    @Test
    public void controlProfileMismatchPersistsOnlyWhenStateIdentityAndBuildAreVerified() throws Exception {
        PrintStream previousOut = System.out;
        List<PairingSessionRecord> toDestroy = new ArrayList<>();
        IdsMessageProtectionIdentity localId = IdsMessageProtectionIdentity.generate(new SecureRandom());
        byte[] pubBundle = localId.publicBundle();
        HalTransportSession session = null;
        IdsDeviceInfoExchange devInfo = null;
        try {
            // 1. Valid verified event: state >= IDS_CONTROL_READY, matching peerIdsDeviceId, valid build & max
            session = IdsRuntimeTestPair.newSession(null, false);
            PairingSessionRecord verifiedRecord = createS4Record(
                    toDestroy, PairingSessionRecord.DurableState.IDS_CONTROL_READY, "22U95", 24);
            session.activePairingSessionRecord = verifiedRecord;
            devInfo = new IdsDeviceInfoExchange(
                    pubBundle, LOCAL_IDS_UUID, PEER_IDS_UUID, false);
            devInfo.useProfile(CompanionProtocolProfile.IOS_26_2);
            session.idsSession.idsDeviceInfoExchange = devInfo;

            session.pairingSessionStoreResults.clear();
            final HalTransportSession activeSession = session;
            List<String> capturedLines = java.util.Collections.synchronizedList(new ArrayList<>());
            System.setOut(new PrintStream(new PairingStrategyContractTest.LineDispatchOutputStream(line -> {
                capturedLines.add(line);
                if (line.startsWith(ProtocolHost.PAIRING_SESSION_PREFIX)) {
                    activeSession.pairingSessionStoreResults.offer(true);
                }
            }), true, StandardCharsets.UTF_8));

            try (var mismatchEvent = IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                    1L,
                    CompanionProtocolProfile.IOS_26_2,
                    CompanionProtocolProfile.IOS_27_0_1,
                    27L,
                    "24R365",
                    "27.0.1",
                    UUID.fromString(PEER_IDS_UUID))) {
                session.idsSession.outputProcessor.handleControlProfileMismatch(mismatchEvent);
            }
            assertEquals(Integer.valueOf(27), session.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("24R365", session.activePairingSessionRecord.peerBuildVersion());
            // Verify idsDeviceInfoExchange actually adapted its profile to IOS_27_0_1.
            byte[] peerDevInfoReq = AppleBinaryPropertyList.encode(Map.of(
                    "command", IdsDeviceInfoExchange.REQUEST_DEVICE_INFO,
                    "unique-id", UUID.randomUUID().toString()));
            byte[] devInfoReply = devInfo.accept(peerDevInfoReq);
            Object decodedReply = null;
            try {
                assertNotNull(devInfoReply);
                decodedReply = AppleBinaryPropertyList.decode(devInfoReply);
                assertTrue(decodedReply instanceof Map<?, ?>);
                Map<?, ?> pdd = (Map<?, ?>) ((Map<?, ?>) decodedReply).get("private-device-data");
                assertNotNull(pdd);
                assertEquals(CompanionProtocolProfile.IOS_27_0_1.version, pdd.get("pv"));
                assertEquals(CompanionProtocolProfile.IOS_27_0_1.build, pdd.get("pb"));
            } finally {
                IdsMessageProtectionIdentity.wipeValues(decodedReply);
                if (devInfoReply != null) {
                    Arrays.fill(devInfoReply, (byte) 0);
                }
                Arrays.fill(peerDevInfoReq, (byte) 0);
            }

            // 2. Spoofed peerDeviceUniqueId -> MUST NOT persist
            HalTransportSession spoofSession = IdsRuntimeTestPair.newSession(null, false);
            PairingSessionRecord spoofRec = createS4Record(
                    toDestroy, PairingSessionRecord.DurableState.IDS_CONTROL_READY, "22U95", 24);
            spoofSession.activePairingSessionRecord = spoofRec;
            try (var spoofEvent = IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                    1L,
                    CompanionProtocolProfile.IOS_26_2,
                    CompanionProtocolProfile.IOS_27_0_1,
                    27L,
                    "24R365",
                    "27.0.1",
                    UUID.randomUUID())) {
                spoofSession.idsSession.outputProcessor.handleControlProfileMismatch(spoofEvent);
            }
            assertEquals(Integer.valueOf(24), spoofSession.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("22U95", spoofSession.activePairingSessionRecord.peerBuildVersion());

            // 3. State < IDS_CONTROL_READY -> MUST NOT persist
            HalTransportSession preAuthSession = IdsRuntimeTestPair.newSession(null, false);
            PairingSessionRecord preAuthRec = createS4Record(
                    toDestroy, PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, "22U95", null);
            preAuthSession.activePairingSessionRecord = preAuthRec;
            try (var preAuthEvent = IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                    1L,
                    CompanionProtocolProfile.IOS_26_2,
                    CompanionProtocolProfile.IOS_27_0_1,
                    27L,
                    "24R365",
                    "27.0.1",
                    UUID.fromString(PEER_IDS_UUID))) {
                preAuthSession.idsSession.outputProcessor.handleControlProfileMismatch(preAuthEvent);
            }
            assertNull(preAuthSession.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("22U95", preAuthSession.activePairingSessionRecord.peerBuildVersion());

            // 4. Malformed build or out-of-range version -> MUST NOT persist
            HalTransportSession badBuildSession = IdsRuntimeTestPair.newSession(null, false);
            PairingSessionRecord badBuildRec = createS4Record(
                    toDestroy, PairingSessionRecord.DurableState.IDS_CONTROL_READY, "22U95", 24);
            badBuildSession.activePairingSessionRecord = badBuildRec;
            try (var badBuildEvent = IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                    1L,
                    CompanionProtocolProfile.IOS_26_2,
                    CompanionProtocolProfile.IOS_27_0_1,
                    27L,
                    "invalid-build!",
                    "27.0.1",
                    UUID.fromString(PEER_IDS_UUID))) {
                badBuildSession.idsSession.outputProcessor.handleControlProfileMismatch(badBuildEvent);
            }
            assertEquals(Integer.valueOf(24), badBuildSession.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("22U95", badBuildSession.activePairingSessionRecord.peerBuildVersion());

            // 5. Newline-containing peerBuildVersion -> MUST NOT persist AND MUST NOT inject IPC line onto stdout
            HalTransportSession injectionSession = IdsRuntimeTestPair.newSession(null, false);
            PairingSessionRecord injectionRec = createS4Record(
                    toDestroy, PairingSessionRecord.DurableState.IDS_CONTROL_READY, "22U95", 24);
            injectionSession.activePairingSessionRecord = injectionRec;
            capturedLines.clear();
            try (var injectionEvent = IdsModernSessionCoordinator.SessionEvent.controlProfileMismatch(
                    1L,
                    CompanionProtocolProfile.IOS_26_2,
                    CompanionProtocolProfile.IOS_27_0_1,
                    27L,
                    "24R365\nFIND_MY_PHONE_V1:forged",
                    "27.0.1",
                    UUID.fromString(PEER_IDS_UUID))) {
                injectionSession.idsSession.outputProcessor.handleControlProfileMismatch(injectionEvent);
            }
            assertEquals(Integer.valueOf(24), injectionSession.activePairingSessionRecord.observedPeerMaximum());
            assertEquals("22U95", injectionSession.activePairingSessionRecord.peerBuildVersion());
            assertEquals("Must emit exactly one log line without injecting a second line, got: " + capturedLines,
                    1, capturedLines.size());
            String injectionOutput = String.join("\n", capturedLines);
            assertTrue("Expected peerBuild=invalid in stdout log, got: " + injectionOutput,
                    injectionOutput.contains("peerBuild=invalid"));
            assertFalse("Must never emit forged IPC payload onto stdout, got: " + injectionOutput,
                    injectionOutput.contains("FIND_MY_PHONE_V1:forged"));
            assertFalse("Must never emit raw untrusted peerBuildVersion onto stdout, got: " + injectionOutput,
                    injectionOutput.contains("peerBuild=24R365"));
        } finally {
            System.setOut(previousOut);
            if (devInfo != null) {
                devInfo.close();
            }
            if (session != null && session.activePairingSessionRecord != null) {
                toDestroy.add(session.activePairingSessionRecord);
            }
            Arrays.fill(pubBundle, (byte) 0);
            localId.close();
            for (PairingSessionRecord rec : toDestroy) {
                if (rec != null) {
                    rec.destroy();
                }
            }
        }
    }

    @Test
    public void legacyOperationalAdapterResetsUnconfirmedCheckpointAndQueuesQuery() throws Exception {
        String previousFilesProp = System.getProperty("watch.files");
        Path tempFiles = Files.createTempDirectory("legacy-reset-checkpoint-");
        PrintStream previousOut = System.out;
        byte[] bond = null;
        PairingSessionRecord base = null;
        PairingSessionRecord activated = null;
        dev.applewatchandroid.bridge.strategy.UiPromptPort port = null;
        boolean operationalReadyPublished = false;
        try {
            System.setProperty("watch.files", tempFiles.toString());
            bond = BluetoothBondSecretRecord.encode(
                    1, LOCAL_ADDR, 1, new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC8},
                    1, new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC8},
                    randomBytes(16), randomBytes(16), randomBytes(16), 16);
            base = PairingSessionRecord.createLegacyBonded(
                    randomBytes(16),
                    PairingStrategyId.SEQUENTIAL_S2,
                    IdsLinkKind.IDS_BT_LINK,
                    bond,
                    true, 0, new byte[8], "Apple Watch", "16U569", "Watch3,4",
                    CB_UUID, NR_UUID, LOCAL_IDS_UUID, null);
            activated = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.IDS_BT_LINK,
                    "Watch3,4",
                    "16U569",
                    null);
            String pairId = OperationalSessionPolicy.pairingId(activated);
            // Seed an unconfirmed checkpoint for build 17R604 while watch is still on 16U569
            Path checkpoint = tempFiles.resolve("watch-update-checkpoint.json");
            Files.write(checkpoint,
                    ("{\"schema\":1,\"pairId\":\"" + pairId + "\",\"targetVersion\":\"6.0.1\",\"targetBuild\":\"17R604\"}")
                            .getBytes(StandardCharsets.US_ASCII));

            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
            StringBuilder captured = new StringBuilder();
            HalTransportSession session = new HalTransportSession(
                    new FakeBluetoothController(),
                    new AtomicBoolean(false),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    outbound,
                    false,
                    pairId);
            System.setOut(new PrintStream(new PairingStrategyContractTest.LineDispatchOutputStream(line -> {
                synchronized (captured) {
                    captured.append(line).append('\n');
                }
            }), true, StandardCharsets.UTF_8));

            port = HalHciTransportAdapter.uiPromptPort(session);
            operationalReadyPublished = port.publishOperationalIdsReady(activated, "Watch3,4", "5.3", "16U569", null);
            assertTrue(operationalReadyPublished);

            // Drain startup AddClient, QueryManagerState, StartedUp
            try (var addClient = port.pollOperationalOutboundMessage()) {
                assertNotNull(addClient);
                assertEquals("AddClient", SoftwareUpdateCodec.message(addClient.copyPayload()).get("MessageType"));
            }
            String initialQueryUuid;
            try (var queryEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(queryEnv);
                initialQueryUuid = queryEnv.messageUuid();
            }
            try (var startedUp = port.pollOperationalOutboundMessage()) {
                assertNotNull(startedUp);
            }

            // Deliver Watch ManagerState=1 (IDLE) so phase moves from VERIFYING_RESTART to IDLE while installAttempted stays true
            port.deliverOperationalInboundMessage(
                    SoftwareUpdateCodec.TOPIC, true, 0, initialQueryUuid,
                    AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L)));
            assertTrue(Files.exists(checkpoint));

            // Enqueue UPDATE_RESET_CHECKPOINT -> clears disk checkpoint & emits QueryManagerState
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    SoftwareUpdateCodec.TOPIC,
                    0,
                    SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND.getBytes(StandardCharsets.US_ASCII),
                    true));
            try (var resetEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(resetEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, resetEnv.topic());
                assertTrue(resetEnv.expectsPeerResponse());
                assertEquals("QueryManagerState", SoftwareUpdateCodec.message(resetEnv.copyPayload()).get("MessageType"));
            }
            assertFalse("UPDATE_RESET_CHECKPOINT must delete checkpoint on disk", Files.exists(checkpoint));
        } finally {
            if (port != null && operationalReadyPublished) {
                port.publishOperationalIdsDown();
            }
            System.setOut(previousOut);
            if (base != null) {
                base.destroy();
            }
            if (activated != null) {
                activated.destroy();
            }
            if (bond != null) {
                Arrays.fill(bond, (byte) 0);
            }
            if (previousFilesProp == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", previousFilesProp);
            }
            try (var walk = Files.walk(tempFiles)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static byte[] buildFe25SetupAd(byte[] id4, byte[] meta7) {
        byte[] setupData = new byte[1 + id4.length + meta7.length];
        setupData[0] = 0x20;
        System.arraycopy(id4, 0, setupData, 1, id4.length);
        System.arraycopy(meta7, 0, setupData, 5, meta7.length);
        byte[] ad = new byte[5 + setupData.length];
        ad[0] = (byte) (4 + setupData.length);
        ad[1] = 0x16;
        ad[2] = 0x25;
        ad[3] = (byte) 0xFE;
        ad[4] = 0x06;
        System.arraycopy(setupData, 0, ad, 5, setupData.length);
        return ad;
    }

    private static byte[] completeNameAd(String name) {
        byte[] utf8 = name.getBytes(StandardCharsets.UTF_8);
        byte[] ad = new byte[2 + utf8.length];
        ad[0] = (byte) (1 + utf8.length);
        ad[1] = 0x09;
        System.arraycopy(utf8, 0, ad, 2, utf8.length);
        return ad;
    }

    private static byte[] leAdvReportEvent(int eventType, int addressType, byte[] address, byte[] data, int rssi) {
        byte[] ev = new byte[3 + 1 + 1 + 1 + 6 + 1 + data.length + 1];
        ev[0] = 0x3E;
        ev[1] = (byte) (ev.length - 2);
        ev[2] = 0x02; // LE Advertising Report subevent
        ev[3] = 1;    // 1 report
        ev[4] = (byte) eventType;
        ev[5] = (byte) addressType;
        System.arraycopy(address, 0, ev, 6, 6);
        ev[12] = (byte) data.length;
        System.arraycopy(data, 0, ev, 13, data.length);
        ev[13 + data.length] = (byte) rssi;
        return ev;
    }

    private static byte[] randomBytes(int len) {
        byte[] b = new byte[len];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static PairingSessionRecord createS3Record(
            List<PairingSessionRecord> tracker, String build, Integer observedMax) {
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC8},
                1, new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC8},
                randomBytes(16), randomBytes(16), randomBytes(16), 16);
        PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                randomBytes(16),
                PairingStrategyId.DIRECT_IPSEC_S3,
                IdsLinkKind.DIRECT_IPSEC_OOBK,
                bond,
                true, 0, new byte[8], "Apple Watch", build, "Watch6,18",
                CB_UUID, NR_UUID, LOCAL_IDS_UUID, null);
        Arrays.fill(bond, (byte) 0);
        tracker.add(base);
        PairingSessionRecord ready = base.withLegacyProgress(
                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                IdsLinkKind.DIRECT_IPSEC_OOBK,
                "Watch6,18",
                build,
                PEER_IDS_UUID,
                null);
        tracker.add(ready);
        if (observedMax != null) {
            PairingSessionRecord withObs = ready.withObservedPeerSystem(PEER_IDS_UUID, observedMax, build);
            tracker.add(withObs);
            return withObs;
        }
        return ready;
    }

    private static PairingSessionRecord createS4Record(
            List<PairingSessionRecord> tracker,
            PairingSessionRecord.DurableState state,
            String build,
            Integer observedMax) {
        SecureRandom rng = new SecureRandom();
        byte[] generation = randomBytes(16);
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, new byte[]{0x22, 0x33, 0x44, 0x55, 0x66, (byte) 0xC7},
                1, new byte[]{0x22, 0x33, 0x44, 0x55, 0x66, (byte) 0xC7},
                randomBytes(16), randomBytes(16), randomBytes(16), 16);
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
            localOob = BleSecureConnectionsCrypto.generateLocalOob(rng);
            localMaterial = AppleNetworkRelayPairingMaterial.generate(rng);
            addresses = AppleNetworkRelayInnerAddresses.generate(rng);
            peerOob = BleSecureConnectionsCrypto.generateLocalOob(rng);
            peerMaterial = AppleNetworkRelayPairingMaterial.generate(rng);
            peerAddresses = AppleNetworkRelayInnerAddresses.generate(rng);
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
            tracker.add(current);
            current = current.withBluetoothBond(bond);
            tracker.add(current);
            current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            tracker.add(current);
            current = current.withClassDEstablished(null);
            tracker.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED);
            tracker.add(current);
            if (state.wireValue() >= PairingSessionRecord.DurableState.IDS_CONTROL_READY.wireValue()) {
                current = current.markIdsAuthenticationAccepted();
                tracker.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
                tracker.add(current);
                if (observedMax != null) {
                    current = current.withObservedPeerSystem(current.peerIdsDeviceId(), observedMax, build);
                    tracker.add(current);
                }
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
}
