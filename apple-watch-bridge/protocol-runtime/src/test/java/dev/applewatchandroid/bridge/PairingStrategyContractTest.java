package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import dev.applewatchandroid.bridge.strategy.PersistencePort;
import dev.applewatchandroid.bridge.strategy.ReconnectOutcome;
import dev.applewatchandroid.bridge.strategy.SessionConfig;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.strategy.UiPromptPort;
import dev.applewatchandroid.bridge.strategy.legacy.LegacyOobkIkeHandshake;
import dev.applewatchandroid.bridge.strategy.legacy.LegacyReconnectSupport;
import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import dev.applewatchandroid.bridge.testing.VirtualWatchPeer;
import dev.applewatchandroid.bridge.transport.BtClControlPlane;
import dev.applewatchandroid.bridge.transport.HciTransport;
import dev.applewatchandroid.bridge.transport.L2capChannelMux;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end contract tests driving the real {@link HalTransportSession},
 * {@link BluetoothFixedChannelRouter}, {@link HalHciTransportAdapter}, and modular S1–S4
 * strategy plugins through {@link FakeBluetoothController} + {@link VirtualWatchPeer}
 * with zero reflection.
 */
public final class PairingStrategyContractTest {
    private static final byte[] LOCAL_ADDR = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
    private PrintStream previousOut;

    @Before
    public void setUp() {
        ProtocolHost.resetSessionControls();
        previousOut = System.out;
    }

    @After
    public void tearDown() {
        ProtocolHost.resetSessionControls();
        System.setOut(previousOut);
    }

    @Test
    public void defaultModeIgnoresLegacyAdvertisementsAndSelectsModernStrategy4() throws Exception {
        assertFalse(ProtocolHost.EXPERIMENTAL_LEGACY_PAIRING.get());
        assertFalse(ProtocolHost.effectiveStrategyPolicy().includesExperimental());

        FakeBluetoothController controller = new FakeBluetoothController();
        HalTransportSession session = new HalTransportSession(
                controller, new AtomicBoolean(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), false, null);
        session.useFastTestTimings();
        try {
            session.initialize();
            byte[] legacyAd = new byte[]{
                    17, 0x06,
                    (byte) 0x96, (byte) 0xC1, (byte) 0x9F, (byte) 0x55,
                    0x31, (byte) 0xC9, 0x21, (byte) 0xB8,
                    (byte) 0xC3, 0x4C, 0x5C, (byte) 0xB2,
                    0x0F, 0x73, (byte) 0xA4, (byte) 0x9A,
                    9, 0x09, '1', '2', '3', '4', '5', 'D', 'A', 'B'
            };
            byte[] modernId = WatchSetupMetadataCodec.encodeIdentifier(4, 12345, 1, 0);
            byte[] modernMeta = WatchSetupMetadataCodec.encodeExtendedMetadata(25, 7, 5, false, 0x001A0200L, new byte[0]);
            byte[] modernFullAd = buildFe25SetupAd(modernId, modernMeta);

            byte[] legacyMac = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, 0x41};
            byte[] modernMac = new byte[]{0x09, 0x08, 0x07, 0x06, 0x05, 0x42};
            controller.emitAdvertisingReport(0, 1, legacyMac, -40, legacyAd);
            controller.emitAdvertisingReport(0, 1, modernMac, -55, modernFullAd);

            HciCodec.AdvertisingReport selected = session.awaitTarget();
            assertNotNull(selected);
            assertTrue(selected.isExpectedTarget());
            assertArrayEquals(modernMac, selected.address);
        } finally {
            session.cleanup();
        }
    }

    @Test
    public void strategy3PasskeyEndToEndWithTerminusLinkPreludeAndZeroSecretLogs() throws Exception {
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xC6};
        byte[] peerIrk = randomBytes(16);
        int passkey = 482913;
        byte[] id3 = WatchSetupMetadataCodec.encodeIdentifier(3, 12345, 1, 0);
        byte[] fe25Ad = buildFe25SetupAd(id3, new byte[7]);
        VirtualWatchPeer watch = VirtualWatchPeer.s3Passkey(peerAddr, fe25Ad, passkey, peerIrk);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,3"));
        SessionHarness fresh = new SessionHarness(watch, "482913", true, false);
        byte[] persistedAwp2 = null;
        try {
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue(fresh.session.legacyPairingCompleted());
            assertArrayEquals("Strategy 3 passkey must write NANO 0x03 0x02",
                    new byte[]{'N', 'A', 'N', 'O', 0x03, 0x02}, watch.writtenNanoPayload);
            assertEquals(1, watch.terminusPreludeRepliedCount);
            assertEquals(BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY_OR_IDS_KEYS,
                    watch.lastTerminusPreludeRemoteState);

            String logs = fresh.logs();
            assertTrue("Must emit unified PIN_REQUIRED marker", logs.contains("PIN_REQUIRED:"));
            assertTrue("Must emit PAIRING_STRATEGY_V1:3", logs.contains("PAIRING_STRATEGY_V1:3"));
            assertTrue("Must log terminusLink prelude pass",
                    logs.contains("[EXPERIMENTAL LEGACY] TERMINUS PRELUDE PASS"));
            assertTrue("Must reconcile to PAIR_WITH_IDS_KEYS", logs.contains("reconciled=PAIR_WITH_IDS_KEYS"));
            assertNoSecretsLeaked(logs, "482913", watch.expectedLtk(), peerIrk, peerAddr, null, null);

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
            PairingSessionRecord parsed = PairingSessionRecord.parse(persistedAwp2);
            try {
                assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, parsed.pairingStrategy());
                assertEquals(IdsLinkKind.DIRECT_IPSEC_OOBK, parsed.idsLinkKind());
                assertTrue(parsed.smpSecureConnections());
                assertTrue(parsed.isLegacyStrategy());
            } finally {
                parsed.destroy();
            }
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
            if (persistedAwp2 != null) Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void strategy1FullPairPersistAndReconnectPreservingSc0EdivAndRandWithoutLegacyFlag() throws Exception {
        byte[] peerAddr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC6};
        byte[] peerIrk = randomBytes(16);
        byte[] distLtk = randomBytes(16);
        byte[] expectedRand = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, (byte) 0x80};
        int expectedEdiv = 0x4A2B;
        int passkey = 120394;

        VirtualWatchPeer watch = VirtualWatchPeer.s1(peerAddr, passkey, expectedEdiv, expectedRand, peerIrk, distLtk);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        // Phase 1: Fresh Strategy 1 pairing (opt-in --strategies=4,1)
        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,1"));
        SessionHarness fresh = new SessionHarness(watch, "120394", true, false);
        byte[] persistedAwp2;
        try {
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue("Strategy 1 fresh pairing must complete milestone", fresh.session.legacyPairingCompleted());
            assertNull("Strategy 1 must skip GATT NANO write", watch.writtenNanoPayload);
            assertEquals(1, watch.idsHelloSentCount);

            String logs = fresh.logs();
            assertTrue("Must emit unified PIN_REQUIRED marker", logs.contains("PIN_REQUIRED:"));
            assertTrue("Must emit PAIRING_STRATEGY_V1:1", logs.contains("PAIRING_STRATEGY_V1:1"));
            assertTrue("Must decode minimal watchOS 2.2 Hello", logs.contains("IDSBTLink HELLO RX: product=Watch OS version=2.2"));
            assertNoSecretsLeaked(logs, "120394", distLtk, peerIrk, peerAddr, expectedRand, null);

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull("AWP2 pairing session record must be persisted", persistedAwp2);
            PairingSessionRecord parsed = PairingSessionRecord.parse(persistedAwp2);
            try {
                assertEquals(PairingStrategyId.SIMULTANEOUS_S1, parsed.pairingStrategy());
                assertEquals(IdsLinkKind.IDS_BT_LINK, parsed.idsLinkKind());
                assertFalse("SC=0 must be persisted", parsed.smpSecureConnections());
                assertEquals(expectedEdiv, parsed.smpEdiv());
                assertArrayEquals(expectedRand, parsed.smpRand());
                assertTrue(parsed.isLegacyStrategy());
            } finally {
                parsed.destroy();
            }
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
        }

        // Phase 2: Reset policy to PRODUCTION_DEFAULT (NO legacy CLI flag!) and reconnect from AWP2!
        ProtocolHost.resetSessionControls();
        assertFalse(ProtocolHost.effectiveStrategyPolicy().includesExperimental());
        watch.setPairedReconnectMode(true);

        SessionHarness reconnect = new SessionHarness(watch, null, true, false);
        try {
            reconnect.localIdentityRecords.offer(localIdentityBytes.clone());
            reconnect.restoredPairingSessionRecords.offer(persistedAwp2.clone());
            reconnect.session.initialize();
            reconnect.session.runTransportHandshake(false);

            assertTrue("Strategy 1 reconnect must succeed without legacy CLI flag",
                    reconnect.session.legacyPairingCompleted());
            assertTrue("Virtual S1 Watch must verify exact EDIV/Rand/LTK", watch.reconnectEncryptionVerified);
            assertEquals(expectedEdiv, reconnect.controller.lastStartEncEdiv());
            assertArrayEquals(expectedRand, reconnect.controller.lastStartEncRand());
            assertArrayEquals(distLtk, reconnect.controller.lastStartEncLtk());
            assertEquals(2, watch.idsHelloSentCount);
            assertTrue(reconnect.logs().contains("PAIRING_STRATEGY_V1:1"));
            assertTrue(reconnect.logs().contains("PAIRED RECONNECT PASS: strategy=S1"));
        } finally {
            reconnect.session.cleanup();
            reconnect.restoreOut();
            Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void strategy2LiveAttRouterPassThroughWithConcurrentWatchAttAndReconnect() throws Exception {
        byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC7};
        byte[] peerIrk = randomBytes(16);
        int passkey = 739204;

        VirtualWatchPeer watch = VirtualWatchPeer.s2(peerAddr, passkey, peerIrk);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,2"));
        SessionHarness fresh = new SessionHarness(watch, "739204", true, false);
        // Force multi-fragment ACL packets on CID 0x0004 to prove live BluetoothFixedChannelRouter
        // passes through fragmented ATT client responses while concurrently answering Watch ATT requests!
        fresh.controller.setMaxWatchAclLength(11);
        byte[] persistedAwp2;
        try {
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue(fresh.session.legacyPairingCompleted());
            assertTrue("Watch-initiated concurrent ATT_READ_REQ(0x0003) must be answered with 'iPhone'",
                    watch.watchAttReadAnsweredWithIphone);
            assertTrue("GATT READ_BY_GROUP_TYPE fallback must succeed through live fixed router",
                    watch.usedReadByGroupTypeFallback);
            assertArrayEquals(new byte[]{'N', 'A', 'N', 'O', 0x02, 0x02}, watch.writtenNanoPayload);
            assertFalse("ATT client scope must be closed after GATT finishes",
                    fresh.session.normalLink.fixedChannelRouter.isAttClientActive());
            assertTrue(fresh.logs().contains("PAIRING_STRATEGY_V1:2"));
            assertTrue(fresh.logs().contains("IDSBTLink HELLO RX: product=Watch OS version=4.3.1"));
            assertNoSecretsLeaked(fresh.logs(), "739204", watch.expectedLtk(), peerIrk, peerAddr, null, null);

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
        }

        // Reconnect under PRODUCTION_DEFAULT policy
        ProtocolHost.resetSessionControls();
        watch.setPairedReconnectMode(true);
        SessionHarness reconnect = new SessionHarness(watch, null, true, false);
        try {
            reconnect.localIdentityRecords.offer(localIdentityBytes.clone());
            reconnect.restoredPairingSessionRecords.offer(persistedAwp2.clone());
            reconnect.session.initialize();
            reconnect.session.runTransportHandshake(false);

            assertTrue(reconnect.session.legacyPairingCompleted());
            assertTrue(watch.reconnectEncryptionVerified);
            assertEquals(0, reconnect.controller.lastStartEncEdiv());
            assertArrayEquals(new byte[8], reconnect.controller.lastStartEncRand());
            assertTrue(reconnect.logs().contains("PAIRED RECONNECT PASS: strategy=S2"));
        } finally {
            reconnect.session.cleanup();
            reconnect.restoreOut();
            Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void strategy2UtunTcpControlAndReconnectWithStaleAddressRecovery() throws Exception {
        byte[] peerAddr = new byte[]{0x16, 0x27, 0x38, 0x49, 0x5A, (byte) 0xCB};
        byte[] peerIrk = randomBytes(16);
        int passkey = 482910;

        VirtualWatchPeer watch = VirtualWatchPeer.s2(peerAddr, passkey, peerIrk);
        watch.setUtunTcpMode(true);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        // Phase 1: Fresh S2 pairing through live UTun 0x20 TCP 1024<->1024 + Watch Hello + Phone Hello!
        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,2"));
        SessionHarness fresh = new SessionHarness(watch, "482910", true, false);
        byte[] persistedAwp2;
        try {
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue(fresh.session.legacyPairingCompleted());
            assertEquals("Watch must send Hello over UTun TCP 1024", 1, watch.idsHelloSentCount);
            assertEquals("Watch must receive Phone compatible Hello over UTun TCP 1024",
                    1, watch.phoneHelloReceivedOnUtunCount);
            String logs = fresh.logs();
            assertTrue("Must establish UTun TCP 1024", logs.contains("IDSBTLink UTUN TCP 1024 ESTABLISHED"));
            assertTrue("Must decode Watch Hello on UTun TCP",
                    logs.contains("IDSBTLink HELLO RX: product=Watch OS version=4.3.1 build=15T567 model=Watch3,1"));
            assertTrue("Must emit CONFIGURING setup phase at column 0 for Rust/Android parsers",
                    logs.contains("\nWATCH_SETUP_PHASE_V1:CONFIGURING\n")
                            || logs.startsWith("WATCH_SETUP_PHASE_V1:CONFIGURING\n"));
            assertTrue("Must log IDSBTLink CONTROL READY", logs.contains("IDSBTLink CONTROL READY"));
            assertNoSecretsLeaked(logs, "482910", watch.expectedLtk(), peerIrk, peerAddr, null, null);

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
            PairingSessionRecord parsed = PairingSessionRecord.parse(persistedAwp2);
            try {
                assertEquals("Persisted S2 record must advance to IDS_CONTROL_READY",
                        PairingSessionRecord.DurableState.IDS_CONTROL_READY, parsed.state());
                assertEquals("Persisted S2 record must capture Watch3,1 from Hello",
                        "Watch3,1", parsed.peerProductType());
                assertEquals("15T567", parsed.peerBuildVersion());
            } finally {
                parsed.destroy();
            }
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
        }

        // Phase 2: Reconnect where first direct-address encryption fails -> must clear stale address,
        // scan, reconnect, encrypt, and complete UTun TCP 1024 Hello!
        ProtocolHost.resetSessionControls();
        watch.setPairedReconnectMode(true);
        watch.setFailNextReconnectEncryptionCount(1);
        SessionHarness reconnect = new SessionHarness(watch, null, true, false);
        try {
            reconnect.localIdentityRecords.offer(localIdentityBytes.clone());
            reconnect.restoredPairingSessionRecords.offer(persistedAwp2.clone());
            reconnect.session.initialize();
            reconnect.session.runTransportHandshake(false);

            assertTrue("S2 reconnect must recover after stale-address encryption failure",
                    reconnect.session.legacyPairingCompleted());
            assertTrue("Watch must verify reconnect encryption on scanned retry",
                    watch.reconnectEncryptionVerified);
            assertEquals("Watch must receive Phone Hello again over reopened UTun TCP 1024",
                    2, watch.phoneHelloReceivedOnUtunCount);
            String logs = reconnect.logs();
            assertTrue("Must log stale-address encryption recovery",
                    logs.contains("clearing stale peer address and retrying scan"));
            assertTrue("Must reopen IDSBTLink", logs.contains("IDSBTLink REOPENED: strategy=S2"));
            assertTrue("Must complete paired reconnect", logs.contains("PAIRED RECONNECT PASS: strategy=S2"));
        } finally {
            reconnect.session.cleanup();
            reconnect.restoreOut();
            Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void strategy3OneWayOpticalOobWithFe25NameSynthesisTerminusPreludeAndReconnect() throws Exception {
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xC8};
        byte[] peerIrk = randomBytes(16);
        byte[] oobKey = randomBytes(16);
        StringBuilder oobHex = new StringBuilder(32);
        for (byte b : oobKey) {
            oobHex.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        byte[] opticalPayload = Arrays.copyOf(
                ("3--1--12345DAA--" + oobHex + "--0--0&&7.5").getBytes(StandardCharsets.US_ASCII),
                110);

        // FE25 strategy-3 advertisement WITHOUT AD local name -> relies on synthesized optical name "12345DAA"
        byte[] id3 = WatchSetupMetadataCodec.encodeIdentifier(3, 12345, 0, 0);
        byte[] fe25Ad = buildFe25SetupAd(id3, new byte[7]);
        VirtualWatchPeer watch = VirtualWatchPeer.s3Optical(peerAddr, fe25Ad, oobKey, peerIrk);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,3"));
        SessionHarness fresh = new SessionHarness(watch, null, true, false);
        byte[] persistedAwp2;
        try {
            fresh.session.configureOpticalPairing(opticalPayload.clone());
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue(fresh.session.legacyPairingCompleted());
            assertArrayEquals("Strategy 3 optical must write NANO 0x03 0x01",
                    new byte[]{'N', 'A', 'N', 'O', 0x03, 0x01}, watch.writtenNanoPayload);
            assertEquals(1, watch.terminusPreludeRepliedCount);
            assertEquals(BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY, watch.lastTerminusPreludeRemoteState);
            assertTrue(fresh.logs().contains("PAIRING_STRATEGY_V1:3"));
            assertTrue(fresh.logs().contains("TERMINUS PRELUDE PASS"));
            assertNoSecretsLeaked(fresh.logs(), null, watch.expectedLtk(), peerIrk, peerAddr, null, oobKey);

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
            PairingSessionRecord parsed = PairingSessionRecord.parse(persistedAwp2);
            try {
                assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, parsed.pairingStrategy());
                assertEquals(IdsLinkKind.DIRECT_IPSEC_OOBK, parsed.idsLinkKind());
                assertEquals(PairingSessionRecord.DurableState.SMP_BONDED_RAW, parsed.state());
                assertFalse(parsed.addressesConfirmed());
                assertTrue(parsed.smpSecureConnections());
            } finally {
                parsed.destroy();
            }
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
        }

        // Reconnect under PRODUCTION_DEFAULT policy: VirtualWatchPeer.s3Optical only runs PRELUDE
        // (never Class D/C IKE), so the persisted record is incomplete (SMP_BONDED_RAW,
        // addressesConfirmed=false) and LegacyReconnectSupport must refuse to send prelude state=20.
        ProtocolHost.resetSessionControls();
        watch.setPairedReconnectMode(true);
        SessionHarness reconnect = new SessionHarness(watch, null, true, false);
        try {
            reconnect.localIdentityRecords.offer(localIdentityBytes.clone());
            reconnect.restoredPairingSessionRecords.offer(persistedAwp2.clone());
            reconnect.session.initialize();
            assertThrows(HostException.class, () -> reconnect.session.runTransportHandshake(false));

            assertFalse(reconnect.session.legacyPairingCompleted());
            assertTrue(watch.reconnectEncryptionVerified);
            assertEquals(1, watch.terminusPreludeRepliedCount);
            assertEquals(BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY, watch.lastTerminusPreludeRemoteState);
            String reconnectLogs = reconnect.logs();
            assertTrue("Expected RECONNECT GUARD log, got:\n" + reconnectLogs,
                    reconnectLogs.contains("RECONNECT GUARD"));
            assertTrue("Expected PAIRED RECONNECT INCOMPLETE: strategy=S3 log, got:\n" + reconnectLogs,
                    reconnectLogs.contains("PAIRED RECONNECT INCOMPLETE: strategy=S3"));
        } finally {
            reconnect.session.cleanup();
            reconnect.restoreOut();
            Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
            Arrays.fill(oobKey, (byte) 0);
        }
    }

    @Test
    public void strategy3FreshPairingRecoversToTerminusAfterZeroFrameIdsServiceRemoval() throws Exception {
        byte[] peerAddr = new byte[]{0x18, 0x29, 0x3A, 0x4B, 0x5C, (byte) 0xCD};
        byte[] peerIrk = randomBytes(16);
        byte[] oobKey = randomBytes(16);
        StringBuilder oobHex = new StringBuilder(32);
        for (byte b : oobKey) {
            oobHex.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        byte[] opticalPayload = Arrays.copyOf(
                ("3--1--23456DAA--" + oobHex + "--0--0&&7.6").getBytes(StandardCharsets.US_ASCII),
                110);
        byte[] id3 = WatchSetupMetadataCodec.encodeIdentifier(3, 23456, 0, 0);
        byte[] fe25Ad = buildFe25SetupAd(id3, new byte[7]);
        VirtualWatchPeer watch = VirtualWatchPeer.s3Optical(peerAddr, fe25Ad, oobKey, peerIrk);
        watch.setRemoveIdsAndOfferTerminusOnFreshS3(true);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,3"));
        SessionHarness fresh = new SessionHarness(watch, null, true, false);
        byte[] persistedAwp2 = null;
        try {
            fresh.session.configureOpticalPairing(opticalPayload.clone());
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);

            assertTrue(fresh.session.legacyPairingCompleted());
            assertEquals(1, watch.s3ServiceRemovedSentCount);
            assertTrue("Expected BT_CL SERVICE_ADDED attempt before REMOTE_SERVICES fallback",
                    watch.btClServiceAddedReceivedCount >= 1);
            assertEquals(0, watch.idsHelloSentCount);
            assertEquals(1, watch.terminusPreludeRepliedCount);
            assertEquals(BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_OOB_KEY, watch.lastTerminusPreludeRemoteState);
            String logs = fresh.logs();
            assertTrue(logs, logs.contains("IDSBTLink (0x0003) removed with 0 frames"));
            assertTrue(logs, logs.contains("TERMINUS PRELUDE PASS"));

            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
            PairingSessionRecord parsed = PairingSessionRecord.parse(persistedAwp2);
            try {
                assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, parsed.pairingStrategy());
                assertEquals(IdsLinkKind.DIRECT_IPSEC_OOBK, parsed.idsLinkKind());
            } finally {
                parsed.destroy();
            }
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
            if (persistedAwp2 != null) Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
            Arrays.fill(oobKey, (byte) 0);
        }
    }

    @Test
    public void failClosedBondStoreRejectionAbortsBeforeLocalKeysAndNeverPersistsSession() throws Exception {
        byte[] peerAddr = new byte[]{0x14, 0x25, 0x36, 0x47, 0x58, (byte) 0xC9};
        VirtualWatchPeer watch = VirtualWatchPeer.s1(
                peerAddr, 654321, 0x2233, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, randomBytes(16), randomBytes(16));
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,1"));
        SessionHarness harness = new SessionHarness(watch, "654321", false, false);
        try {
            harness.localIdentityRecords.offer(localIdentityBytes.clone());
            harness.session.initialize();
            HostException err = assertThrows(HostException.class, () -> harness.session.runTransportHandshake(false));
            assertTrue(err.getMessage().contains("bond-store"));
            assertFalse(harness.session.legacyPairingCompleted());
            assertEquals(BluetoothSmpCodec.FAILURE_UNSPECIFIED_REASON, watch.pairingFailedReason);
            assertEquals("Local keys must NOT be distributed after rejected bond store",
                    0, watch.localKeysReceivedCount);
            assertNull("AWP2 session must NOT be persisted if bond store failed",
                    harness.lastPairingSessionRecordBytes.get());
        } finally {
            harness.session.cleanup();
            harness.restoreOut();
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void silentZeroFrameLegacyReconnectFailsInsteadOfFakeSuccessAndCleanupReportsLegacyProbe() throws Exception {
        byte[] peerAddr = new byte[]{0x17, 0x28, 0x39, 0x4A, 0x5B, (byte) 0xCC};
        byte[] peerIrk = randomBytes(16);
        int passkey = 246810;

        VirtualWatchPeer watch = VirtualWatchPeer.s2(peerAddr, passkey, peerIrk);
        watch.setUtunTcpMode(true);
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,2"));
        SessionHarness fresh = new SessionHarness(watch, "246810", true, false);
        byte[] persistedAwp2;
        try {
            fresh.localIdentityRecords.offer(localIdentityBytes.clone());
            fresh.session.initialize();
            fresh.session.runTransportHandshake(false);
            // Simulate legacy UTun NanoRegistry probe/property milestone reported on HalTransportSession
            fresh.session.legacyNanoRegistryProbeStatus = "REPLIED";
            fresh.session.legacyWatchPropertiesObserved = true;
            persistedAwp2 = fresh.lastPairingSessionRecordBytes.get();
            assertNotNull(persistedAwp2);
            fresh.session.cleanup();
            String finalLogs = fresh.logs();
            assertTrue("Cleanup must report real legacy NanoRegistry probe status instead of NOT_STARTED",
                    finalLogs.contains("NANOREGISTRY PROBE FINAL: REPLIED; initial Watch properties observed=true"));
        } finally {
            fresh.session.cleanup();
            fresh.restoreOut();
        }

        // Reconnect where Watch opens com.apple.ids and immediately drops ACL with 0 frames:
        // LegacyReconnectSupport must NOT return fake success -> HalTransportSession retries and fails cleanly!
        ProtocolHost.resetSessionControls();
        watch.setPairedReconnectMode(true);
        watch.setSilentIdsDisconnectMode(true);
        SessionHarness silentReconnect = new SessionHarness(watch, null, true, false);
        try {
            silentReconnect.localIdentityRecords.offer(localIdentityBytes.clone());
            silentReconnect.restoredPairingSessionRecords.offer(persistedAwp2.clone());
            silentReconnect.session.initialize();
            HostException err = assertThrows(
                    HostException.class,
                    () -> silentReconnect.session.runTransportHandshake(false));
            assertTrue(err.getMessage().contains("Failed to reconnect"));
            assertFalse("Zero-frame silent reconnect must not mark legacyPairingCompleted",
                    silentReconnect.session.legacyPairingCompleted());
            assertTrue("Must log PAIRED RECONNECT INCOMPLETE for silent 0-frame channel",
                    silentReconnect.logs().contains("PAIRED RECONNECT INCOMPLETE: strategy=S2"));
        } finally {
            silentReconnect.session.cleanup();
            silentReconnect.restoreOut();
            Arrays.fill(persistedAwp2, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void stopRequestedDuringPinPromptTriggersCleanHciDisconnectAndRouterReset() throws Exception {
        byte[] peerAddr = new byte[]{0x15, 0x26, 0x37, 0x48, 0x59, (byte) 0xCA};
        VirtualWatchPeer watch = VirtualWatchPeer.s1(
                peerAddr, 555666, 0x1111, new byte[]{1, 1, 1, 1, 1, 1, 1, 1}, randomBytes(16), randomBytes(16));
        byte[] localIdentityBytes = createLocalIdentityBytes();

        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,1"));
        SessionHarness harness = new SessionHarness(watch, null, true, true);
        try {
            harness.localIdentityRecords.offer(localIdentityBytes.clone());
            harness.session.initialize();
            assertThrows(HalTransportSession.StopRequested.class, () -> harness.session.runTransportHandshake(false));
            harness.session.cleanup();
            assertTrue("Cleanup must send HCI Disconnect on STOP", harness.controller.disconnectCount() >= 1);
            assertFalse(harness.session.normalLink.fixedChannelRouter.isAttClientActive());
            assertFalse(harness.session.legacyPairingCompleted());
        } finally {
            harness.session.cleanup();
            harness.restoreOut();
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    @Test
    public void legacyOperationalUiPortPublishesReadySoftwareUpdateAndDown() throws Exception {
        java.nio.file.Path tempFiles = java.nio.file.Files.createTempDirectory("legacy-s2-op-test");
        String previousFilesProp = System.getProperty("watch.files");
        System.setProperty("watch.files", tempFiles.toString());
        byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC7};
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, peerAddr, 1, peerAddr, randomBytes(16), randomBytes(16), randomBytes(16), 16);
        byte[] genUuid = randomBytes(16);
        PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                genUuid,
                PairingStrategyId.SEQUENTIAL_S2,
                IdsLinkKind.IDS_BT_LINK,
                bond,
                true,
                0,
                new byte[8],
                "Apple Watch",
                "16U569",
                "Watch3,4",
                java.util.UUID.randomUUID().toString(),
                java.util.UUID.randomUUID().toString(),
                java.util.UUID.randomUUID().toString(),
                null);
        PairingSessionRecord activated = base.withLegacyProgress(
                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                IdsLinkKind.IDS_BT_LINK,
                "Watch3,4",
                "16U569",
                null);
        String pairId = OperationalSessionPolicy.pairingId(activated);
        FakeBluetoothController controller = new FakeBluetoothController();
        BlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(32);
        StringBuilder captured = new StringBuilder();
        try {
            HalTransportSession session = new HalTransportSession(
                    controller,
                    new AtomicBoolean(),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    outbound,
                    false,
                    pairId);
            System.setOut(new PrintStream(new LineDispatchOutputStream(line -> {
                synchronized (captured) {
                    captured.append(line).append('\n');
                }
            }), true, StandardCharsets.UTF_8));
            dev.applewatchandroid.bridge.strategy.UiPromptPort port = HalHciTransportAdapter.uiPromptPort(session);
            assertTrue("Operational legacy S2 must publish ready",
                    port.publishOperationalIdsReady(activated, "5.3", "16U569"));
            String afterReady;
            synchronized (captured) {
                afterReady = captured.toString();
            }
            assertTrue(afterReady.contains("BRIDGE_TRANSPORT_V1:READY:"));
            assertTrue(afterReady.contains("OPERATIONAL IDS READY: same activated pair; Setup/Albert/Buddy replay disabled."));
            assertTrue(afterReady.contains("WATCH_UPDATE_V1:"));
            assertTrue(afterReady.contains("\"installedBuild\":\"16U569\""));

            // Initial UPDATE_ADD_CLIENT must be queued immediately before UPDATE_QUERY
            try (dev.applewatchandroid.bridge.strategy.UiPromptPort.OperationalAppEnvelope addClientEnv =
                         port.pollOperationalOutboundMessage()) {
                assertNotNull("Initial UPDATE_ADD_CLIENT must be polled first", addClientEnv);
                assertTrue(addClientEnv.isDataMessage());
                assertFalse(addClientEnv.expectsPeerResponse());
                assertEquals(SoftwareUpdateCodec.TOPIC, addClientEnv.topic());
                assertEquals("AddClient", SoftwareUpdateCodec.message(addClientEnv.copyPayload()).get("MessageType"));
            }
            String queryUuid;
            try (dev.applewatchandroid.bridge.strategy.UiPromptPort.OperationalAppEnvelope env =
                         port.pollOperationalOutboundMessage()) {
                assertNotNull("Initial UPDATE_QUERY must be polled", env);
                assertTrue(env.isDataMessage());
                assertTrue(env.expectsPeerResponse());
                assertEquals(SoftwareUpdateCodec.TOPIC, env.topic());
                assertNotNull(env.messageUuid());
                queryUuid = env.messageUuid();
            }

            // Deliver Watch ManagerState=1 (IDLE) reply correlated to queryUuid
            byte[] reply = AppleBinaryPropertyList.encode(java.util.Map.of("ManagerState", 1L));
            port.deliverOperationalInboundMessage(SoftwareUpdateCodec.TOPIC, true, 0, queryUuid, reply);
            port.publishOperationalIdsDown();

            String allLogs;
            synchronized (captured) {
                allLogs = captured.toString();
            }
            assertTrue("Software Update reply must publish IDLE observation",
                    allLogs.contains("\"phase\":\"IDLE\"") && allLogs.contains("\"known\":true"));
            assertTrue("Teardown must emit BRIDGE_TRANSPORT_V1:DOWN",
                    allLogs.contains("BRIDGE_TRANSPORT_V1:DOWN"));
        } finally {
            System.setOut(previousOut);
            base.destroy();
            activated.destroy();
            Arrays.fill(bond, (byte) 0);
            if (previousFilesProp == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", previousFilesProp);
            }
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(tempFiles)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    public void legacyOperationalUiPortBootstrapsHealthSendsAddClientAndLogsScanTxAndAppAcks() throws Exception {
        String previousFilesProp = System.getProperty("watch.files");
        java.nio.file.Path tempFiles = java.nio.file.Files.createTempDirectory("legacy-op-health-ota-");
        System.setProperty("watch.files", tempFiles.toString());
        SecureRandom rng = new SecureRandom();
        byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC8};
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, peerAddr, 1, peerAddr, randomBytes(16), randomBytes(16), randomBytes(16), 16);
        byte[] genUuid = randomBytes(16);
        String localIdsUuid = UUID.randomUUID().toString();
        String peerIdsUuid = UUID.randomUUID().toString();
        String nrUuid = UUID.randomUUID().toString();
        IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
        IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(rng);
        byte[] peerKeysExt = LegacyIdsPeerKeysCodec.encode(
                watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid);
        PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                genUuid,
                PairingStrategyId.SEQUENTIAL_S2,
                IdsLinkKind.IDS_BT_LINK,
                bond,
                true,
                0,
                new byte[8],
                "Apple Watch",
                "16U569",
                "Watch3,4",
                UUID.randomUUID().toString(), // bluetoothCbUuid
                nrUuid,
                localIdsUuid,
                peerKeysExt);
        PairingSessionRecord activated = base.withLegacyProgress(
                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                IdsLinkKind.IDS_BT_LINK,
                "Watch3,4",
                "16U569",
                peerKeysExt);
        String pairId = OperationalSessionPolicy.pairingId(activated);
        try {
            FakeBluetoothController controller = new FakeBluetoothController();
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(16);
            StringBuilder captured = new StringBuilder();
            HalTransportSession session = new HalTransportSession(
                    controller,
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
            System.setOut(new PrintStream(new LineDispatchOutputStream(line -> {
                synchronized (captured) {
                    captured.append(line).append('\n');
                }
            }), true, StandardCharsets.UTF_8));

            dev.applewatchandroid.bridge.strategy.UiPromptPort port = HalHciTransportAdapter.uiPromptPort(session);
            assertTrue(port.publishOperationalIdsReady(activated, "Watch3,4", "5.3", "16U569", null));

            String afterReady;
            synchronized (captured) {
                afterReady = captured.toString();
            }
            assertTrue("Must emit BRIDGE_HEALTH_PEER_V1 for legacy S2 Health bootstrap",
                    afterReady.contains(HealthPeerIdentityCodec.PREFIX));
            assertTrue("Must emit BRIDGE_HEALTH_REGISTRY_V1 for Watch3,4/16U569",
                    afterReady.contains(HealthRegistryObservationCodec.PREFIX));
            assertTrue("Must log legacy Health bootstrap with protoVer=10",
                    afterReady.contains("HEALTH bootstrap published: product=Watch3,4 build=16U569 protoVer=10"));

            // Extract operational epoch from emitted BRIDGE_HEALTH_PEER_V1
            UUID epoch = null;
            for (String line : afterReady.split("\n")) {
                if (line.startsWith(HealthPeerIdentityCodec.PREFIX)) {
                    byte[] peerBytes = BridgeBase64.decode(
                            line.substring(HealthPeerIdentityCodec.PREFIX.length()), BridgeBase64.NO_WRAP);
                    try (var decodedPeer = HealthPeerIdentityCodec.decode(peerBytes)) {
                        epoch = decodedPeer.epoch;
                    }
                    break;
                }
            }
            assertNotNull("Epoch must be decoded from BRIDGE_HEALTH_PEER_V1", epoch);

            // 1. Poll initial UPDATE_ADD_CLIENT, UPDATE_QUERY, and NsurlSessionProxy StartedUp
            try (var addClientEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("Operational ready must enqueue AddClient before QueryManagerState", addClientEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, addClientEnv.topic());
                assertTrue(addClientEnv.isDataMessage());
                assertFalse(addClientEnv.expectsPeerResponse());
                assertEquals("AddClient", SoftwareUpdateCodec.message(addClientEnv.copyPayload()).get("MessageType"));
            }
            try (var queryEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(queryEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, queryEnv.topic());
                assertTrue(queryEnv.isDataMessage());
                assertTrue(queryEnv.expectsPeerResponse());
                assertEquals("QueryManagerState", SoftwareUpdateCodec.message(queryEnv.copyPayload()).get("MessageType"));
            }
            try (var startedUpEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("Operational ready must enqueue NsurlSessionProxy StartedUp", startedUpEnv);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, startedUpEnv.topic());
                assertFalse(startedUpEnv.isDataMessage());
                assertEquals(NsurlSessionProxyCodec.TYPE_STARTED_UP, startedUpEnv.protobufType());
                assertFalse(startedUpEnv.isResponse());
                assertFalse(startedUpEnv.wantsAppAck());
                assertFalse(startedUpEnv.expectsPeerResponse());
                assertEquals(Integer.valueOf(IdsControlChannelCrypto.PROTECTION_CLASS_D),
                        startedUpEnv.protectionClass());
                assertEquals(200, startedUpEnv.idsPriority());
            }
            assertNull("No extra operational startup messages expected",
                    port.pollOperationalOutboundMessage());

            // 2. Queue UPDATE_SCAN, verify TX log, deliver AppAck, deliver correlated empty scan reply
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    SoftwareUpdateCodec.TOPIC,
                    0,
                    "UPDATE_SCAN".getBytes(StandardCharsets.US_ASCII),
                    true));
            String scanUuid;
            try (var scanEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(scanEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, scanEnv.topic());
                assertEquals("ScanForUpdates", SoftwareUpdateCodec.message(scanEnv.copyPayload()).get("MessageType"));
                scanUuid = scanEnv.messageUuid();
            }
            port.deliverOperationalAppAck(SoftwareUpdateCodec.TOPIC, scanUuid);
            byte[] nilArchive = AppleBinaryPropertyList.encode(java.util.Map.of(
                    "$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", java.util.List.of("$null",
                            java.util.Map.of("$class", new AppleBinaryPropertyList.Uid(2)),
                            java.util.Map.of("$classname", "NSNull", "$classes", java.util.List.of("NSNull", "NSObject"))),
                    "$top", java.util.Map.of("root", new AppleBinaryPropertyList.Uid(1))));
            byte[] scanReply = AppleBinaryPropertyList.encode(java.util.Map.of(
                    "Descriptor", nilArchive, "Error", nilArchive));
            port.deliverOperationalInboundMessage(SoftwareUpdateCodec.TOPIC, true, 0, scanUuid, scanReply);

            // 3. Queue encrypted Health outbound message, verify IDS_QUEUED + APP_ACK_RECEIVED + inbound BRIDGE_HEALTH_DATA_V1
            UUID healthMsgId = UUID.randomUUID();
            byte[] encryptedReq = phoneId.encryptClassA(new byte[]{1, 0, 0}, watchId.publicClassA(), rng);
            var healthHeader = new HealthOutboundIpcCodec.Header(
                    UUID.fromString(pairId),
                    UUID.fromString(localIdsUuid),
                    UUID.fromString(peerIdsUuid),
                    epoch,
                    healthMsgId,
                    BridgeClock.elapsedRealtime() + 60_000L);
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, encryptedReq, true, null, healthHeader));
            String healthWireUuid;
            try (var healthEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("Health outbound frame must be polled for legacy S2", healthEnv);
                assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, healthEnv.topic());
                assertTrue(healthEnv.isDataMessage());
                assertArrayEquals(encryptedReq, healthEnv.copyPayload());
                healthWireUuid = healthEnv.messageUuid();
            }
            port.deliverOperationalAppAck(IdsApplicationRoute.HEALTH_SYNC_SERVICE, healthWireUuid);

            byte[] encryptedReply = watchId.encryptClassA(new byte[]{1, 0}, phoneId.publicClassA(), rng);
            port.deliverOperationalInboundMessage(
                    IdsApplicationRoute.HEALTH_SYNC_SERVICE,
                    true,
                    0,
                    true,
                    healthWireUuid,
                    UUID.randomUUID().toString(),
                    4,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    encryptedReply);

            // 4. Queue manual Watch setting (preferencessync) and About (systemsettings) -> both routed on Legacy S2
            byte[] settingPayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RIGHT_WRIST, true),
                    System.currentTimeMillis());
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, settingPayload, false));
            String settingUuid;
            try (var settingEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("Manual preferencessync setting must be routed on legacy S2", settingEnv);
                assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, settingEnv.topic());
                assertFalse(settingEnv.isDataMessage());
                assertEquals(0, settingEnv.protobufType());
                assertFalse(settingEnv.expectsPeerResponse());
                assertArrayEquals(settingPayload, settingEnv.copyPayload());
                settingUuid = settingEnv.messageUuid();
            }
            port.deliverOperationalAppAck(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, settingUuid);
            port.deliverOperationalInboundMessage(
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    false,
                    0,
                    false,
                    null,
                    UUID.randomUUID().toString(),
                    5,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    settingPayload);

            // 4b. Verify PAIRED_SYNC_SERVICE (preferencessync.pairedsync) also routes outbound, AppAck, and inbound on Legacy S2.
            long pairedSyncNow = System.currentTimeMillis();
            byte[] pairedSyncSettingPayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL, 2L),
                    pairedSyncNow);
            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, pairedSyncSettingPayload, false));
            String pairedSyncSettingUuid;
            try (var pairedSyncEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("PAIRED_SYNC_SERVICE setting must be routed on legacy S2", pairedSyncEnv);
                assertEquals(IdsApplicationRoute.PAIRED_SYNC_SERVICE, pairedSyncEnv.topic());
                assertArrayEquals(pairedSyncSettingPayload, pairedSyncEnv.copyPayload());
                pairedSyncSettingUuid = pairedSyncEnv.messageUuid();
            }
            int capturedBeforePairedSync = captured.length();
            port.deliverOperationalAppAck(IdsApplicationRoute.PAIRED_SYNC_SERVICE, pairedSyncSettingUuid);
            port.deliverOperationalInboundMessage(
                    IdsApplicationRoute.PAIRED_SYNC_SERVICE,
                    false,
                    0,
                    false,
                    null,
                    UUID.randomUUID().toString(),
                    6,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    pairedSyncSettingPayload);
            String pairedSyncOutput;
            synchronized (captured) {
                pairedSyncOutput = captured.substring(capturedBeforePairedSync);
            }
            boolean sawPairedSyncAppEvent = false;
            for (String line : pairedSyncOutput.split("\\R")) {
                if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
                    byte[] frame = BridgeBase64.decode(
                            line.substring(BridgeApplicationEventCodec.PREFIX.length()), BridgeBase64.NO_WRAP);
                    try (var ev = BridgeApplicationEventCodec.decode(frame)) {
                        if (IdsApplicationRoute.PAIRED_SYNC_SERVICE.equals(ev.topic)
                                && ev.protobufType == 0 && !ev.response) {
                            var decoded = WatchSettingsCodec.decodeObserved(ev.payload(), pairedSyncNow);
                            assertEquals(1, decoded.size());
                            assertEquals(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL, decoded.get(0).setting());
                            assertEquals(Long.valueOf(2L), decoded.get(0).integerValue());
                            sawPairedSyncAppEvent = true;
                        }
                    }
                }
            }
            assertTrue("Expected BRIDGE_APPLICATION_V1 event for PAIRED_SYNC_SERVICE on legacy S2",
                    sawPairedSyncAppEvent);
            assertTrue("Expected WATCH SETTINGS APP ACK RX log for PAIRED_SYNC_SERVICE on legacy S2",
                    pairedSyncOutput.contains("WATCH SETTINGS APP ACK RX (legacy S2)"));

            outbound.offer(new ProtocolHost.OutboundAppMessage(
                    NanoSystemSettingsDiagnostics.TOPIC,
                    NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                    new byte[0],
                    false));
            String aboutUuid;
            try (var aboutEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("Device About request must be routed on legacy S2", aboutEnv);
                assertEquals(NanoSystemSettingsDiagnostics.TOPIC, aboutEnv.topic());
                assertEquals(NanoSystemSettingsDiagnostics.ABOUT_REQUEST, aboutEnv.protobufType());
                aboutUuid = aboutEnv.messageUuid();
            }
            port.deliverOperationalAppAck(NanoSystemSettingsDiagnostics.TOPIC, aboutUuid);
            String proxyMsgUuid = "11223344-5566-7788-99AA-BBCCDDEEFF00";
            byte[] proxySecretPayload = "SECRET-PROXY-BODY-TOKEN".getBytes(StandardCharsets.UTF_8);
            port.deliverOperationalInboundMessage(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    false,
                    1,
                    false,
                    null,
                    proxyMsgUuid,
                    10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    proxySecretPayload);
            port.publishOperationalIdsDown();

            String allLogs;
            synchronized (captured) {
                allLogs = captured.toString();
            }
            assertTrue("Must log SOFTWARE UPDATE TX for UPDATE_SCAN",
                    allLogs.contains("SOFTWARE UPDATE TX (legacy S2): command=UPDATE_SCAN"));
            assertTrue("Must log SOFTWARE UPDATE APP ACK RX",
                    allLogs.contains("SOFTWARE UPDATE APP ACK RX (legacy S2):"));
            assertTrue("Correlated scan reply must mark scanCompleted=true",
                    allLogs.contains("\"scanCompleted\":true"));
            assertTrue("Health outbound must emit HEALTH SEND IDS queued (legacy S2)",
                    allLogs.contains("HEALTH SEND IDS queued (legacy S2):"));
            assertTrue("Health outbound must emit status IPC receipt",
                    allLogs.contains(HealthOutboundIpcCodec.STATUS_PREFIX));
            assertTrue("Watch setting outbound must log WATCH SETTINGS TX (legacy S2)",
                    allLogs.contains("WATCH SETTINGS TX (legacy S2):"));
            assertTrue("Watch setting AppAck must log WATCH SETTINGS APP ACK RX (legacy S2)",
                    allLogs.contains("WATCH SETTINGS APP ACK RX (legacy S2):"));
            assertTrue("Inbound Watch setting must emit BRIDGE_APPLICATION_V1",
                    allLogs.contains(BridgeApplicationEventCodec.PREFIX));
            assertTrue("About outbound must log NSS ABOUT TX (legacy S2)",
                    allLogs.contains("NSS ABOUT TX (legacy S2):"));
            assertTrue("About AppAck must log NSS APP ACK RX (legacy S2)",
                    allLogs.contains("NSS APP ACK RX (legacy S2):"));
            assertTrue("Health AppAck must emit HEALTH SEND APP ACK RX (legacy S2)",
                    allLogs.contains("HEALTH SEND APP ACK RX (legacy S2):"));
            assertTrue("Inbound Health frame must emit BRIDGE_HEALTH_DATA_V1",
                    allLogs.contains(HealthDataEventCodec.PREFIX));
            assertTrue("Inbound Health frame must log HEALTH DATA RX (legacy S2)",
                    allLogs.contains("HEALTH DATA RX (legacy S2):"));
            assertTrue("Inbound nsurlsessionproxy must log content-free metadata",
                    allLogs.contains("[EXPERIMENTAL LEGACY] NSURLSESSIONPROXY RX: pbType=1 resp=false lane=UTunDelivery-Default-Default prio=200 protClass=2 corr=11223344 peerResp=none bytes=23; payload logged=false."));
            assertFalse("Inbound nsurlsessionproxy must never log raw UUID",
                    allLogs.contains(proxyMsgUuid));
            assertFalse("Inbound nsurlsessionproxy must never log payload content",
                    allLogs.contains("SECRET-PROXY-BODY-TOKEN"));
        } finally {
            System.setOut(previousOut);
            watchId.close();
            phoneId.close();
            base.destroy();
            activated.destroy();
            Arrays.fill(bond, (byte) 0);
            Arrays.fill(peerKeysExt, (byte) 0);
            if (previousFilesProp == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", previousFilesProp);
            }
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(tempFiles)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    public void legacyOperationalUiPortRunsNsurlSessionProxyLifecycleAndClosesOnDown() throws Exception {
        java.nio.file.Path tempFiles = java.nio.file.Files.createTempDirectory("legacy-s2-proxy-test");
        String previousFilesProp = System.getProperty("watch.files");
        System.setProperty("watch.files", tempFiles.toString());
        byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, peerAddr, 1, peerAddr, randomBytes(16), randomBytes(16), randomBytes(16), 16);
        byte[] genUuid = randomBytes(16);
        PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                genUuid,
                PairingStrategyId.SEQUENTIAL_S2,
                IdsLinkKind.IDS_BT_LINK,
                bond,
                true,
                0,
                new byte[8],
                "Apple Watch",
                "16U569",
                "Watch3,4",
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                null);
        PairingSessionRecord activated = base.withLegacyProgress(
                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                IdsLinkKind.IDS_BT_LINK,
                "Watch3,4",
                "16U569",
                null);
        String pairId = OperationalSessionPolicy.pairingId(activated);
        FakeBluetoothController controller = new FakeBluetoothController();
        BlockingQueue<ProtocolHost.OutboundAppMessage> outbound = new LinkedBlockingQueue<>(32);
        StringBuilder captured = new StringBuilder();
        try {
            HalTransportSession session = new HalTransportSession(
                    controller,
                    new AtomicBoolean(),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    outbound,
                    false,
                    pairId);
            System.setOut(new PrintStream(new LineDispatchOutputStream(line -> {
                synchronized (captured) {
                    captured.append(line).append('\n');
                }
            }), true, StandardCharsets.UTF_8));

            dev.applewatchandroid.bridge.strategy.UiPromptPort port = HalHciTransportAdapter.uiPromptPort(session);
            assertTrue(port.publishOperationalIdsReady(activated, "Watch3,4", "5.3", "16U569", null));

            // 1. Drain initial UPDATE_ADD_CLIENT and UPDATE_QUERY and verify StartedUp (10000) is emitted
            try (var addClientEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(addClientEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, addClientEnv.topic());
                assertFalse(addClientEnv.expectsPeerResponse());
                assertEquals("AddClient", SoftwareUpdateCodec.message(addClientEnv.copyPayload()).get("MessageType"));
            }
            try (var queryEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull(queryEnv);
                assertEquals(SoftwareUpdateCodec.TOPIC, queryEnv.topic());
                assertTrue(queryEnv.expectsPeerResponse());
            }
            String localLaunchUuid;
            try (var startedUpEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("publishOperationalIdsReady must emit StartedUp (10000)", startedUpEnv);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, startedUpEnv.topic());
                assertFalse(startedUpEnv.isDataMessage());
                assertEquals(NsurlSessionProxyCodec.TYPE_STARTED_UP, startedUpEnv.protobufType());
                assertFalse(startedUpEnv.isResponse());
                assertNull(startedUpEnv.peerResponseIdentifier());
                assertFalse(startedUpEnv.wantsAppAck());
                assertFalse(startedUpEnv.expectsPeerResponse());
                assertEquals(Integer.valueOf(IdsControlChannelCrypto.PROTECTION_CLASS_D),
                        startedUpEnv.protectionClass());
                assertEquals(200, startedUpEnv.idsPriority());
                NsurlSessionProxyCodec.StartedUp su =
                        NsurlSessionProxyCodec.decodeStartedUp(startedUpEnv.copyPayload());
                assertNotNull(su.launchUUID());
                assertEquals(su.launchUUID().toUpperCase(Locale.ROOT), su.launchUUID());
                localLaunchUuid = su.launchUUID();
            }

            // 2. Deliver inbound CreateSession (1) on UTunDelivery-Default-Default Class D
            String watchLaunch = "CAFEBABE-1111-2222-3333-444455556666";
            String incomingUuid = "ABCDEF01-2345-6789-ABCD-EF0123456789";
            byte[] createPayload = NsurlSessionProxyCodec.encodeCreateSession(
                    new NsurlSessionProxyCodec.CreateSession(
                            new NsurlSessionProxyCodec.SessionMessage(
                                    "com.apple.mobileassetd.ota",
                                    "77777777-8888-9999-AAAA-BBBBBBBBBBBB",
                                    1L,
                                    200L,
                                    watchLaunch),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
            port.deliverOperationalInboundMessage(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    false,
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false,
                    null,
                    incomingUuid,
                    10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    createPayload);

            // 3. Poll exact echoed CreateSession reply preserving lane, class, response & peerResponseIdentifier
            try (var echoEnv = port.pollOperationalOutboundMessage()) {
                assertNotNull("CreateSession must enqueue echoed reply", echoEnv);
                assertEquals(IdsUtunSession.NSURL_SESSION_PROXY_TOPIC, echoEnv.topic());
                assertFalse(echoEnv.isDataMessage());
                assertEquals(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, echoEnv.protobufType());
                assertTrue(echoEnv.isResponse());
                assertEquals(incomingUuid, echoEnv.peerResponseIdentifier());
                assertFalse(echoEnv.wantsAppAck());
                assertFalse(echoEnv.expectsPeerResponse());
                assertEquals("UTunDelivery-Default-Default", echoEnv.laneName());
                assertEquals(Integer.valueOf(IdsControlChannelCrypto.PROTECTION_CLASS_D),
                        echoEnv.protectionClass());
                assertEquals(200, echoEnv.idsPriority());
                assertArrayEquals(createPayload, echoEnv.copyPayload());
            }

            // 4. publishOperationalIdsDown cleanly closes session & rejects further outbound/inbound
            port.publishOperationalIdsDown();
            port.deliverOperationalInboundMessage(
                    IdsUtunSession.NSURL_SESSION_PROXY_TOPIC,
                    false,
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false,
                    null,
                    "AFTER-DOWN-UUID",
                    10,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    createPayload);
            assertNull("Closed proxy must emit no outbound messages after publishOperationalIdsDown",
                    port.pollOperationalOutboundMessage());

            String logs;
            synchronized (captured) {
                logs = captured.toString();
            }
            assertTrue("NSURLSESSIONPROXY TX must include prio= and 8-char corr=/peerResp=",
                    logs.contains("NSURLSESSIONPROXY TX: pbType=1 resp=true expectReply=false lane=UTunDelivery-Default-Default prio=200 protClass=2")
                            && logs.contains("peerResp=ABCDEF01"));
            assertEquals("AAFAKE", HalHciTransportAdapter.corrPrefix("AA\nFAKE"));
            assertEquals("ABCD-123", HalHciTransportAdapter.corrPrefix("ab\r\ncd-123456"));
            assertEquals("none", HalHciTransportAdapter.corrPrefix("\r\n\t"));
            assertFalse("Local launchUUID must never appear in logs", logs.contains(localLaunchUuid));
            assertFalse("Peer launchUUID must never appear in logs", logs.contains(watchLaunch));
            assertFalse("Inbound UUID must never appear in logs", logs.contains(incomingUuid));
        } finally {
            System.setOut(previousOut);
            base.destroy();
            activated.destroy();
            Arrays.fill(bond, (byte) 0);
            if (previousFilesProp == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", previousFilesProp);
            }
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(tempFiles)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    public void legacyOobkPostPreludePropagatesStopRequestedAndInterruptedException() throws Exception {
        // (a) Direct StopRequested thrown while polling inside observePostPreludeFrames.
        runPostPreludeInterruptionCase(true);

        // (b) Direct InterruptedException thrown while polling inside observePostPreludeFrames
        //     must propagate with the thread interrupt flag preserved.
        runPostPreludeInterruptionCase(false);

        // (c) End-to-end S3 passkey session: setting stopRequested right when the Watch replies to
        //     the terminusLink prelude must propagate StopRequested (NOT legacyPairingCompleted=true).
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xCE};
        byte[] peerIrk = randomBytes(16);
        byte[] id3 = WatchSetupMetadataCodec.encodeIdentifier(3, 34567, 1, 0);
        VirtualWatchPeer watch = VirtualWatchPeer.s3Passkey(
                peerAddr, buildFe25SetupAd(id3, new byte[7]), 192837, peerIrk);
        byte[] localIdentityBytes = createLocalIdentityBytes();
        ProtocolHost.setStrategyPolicy(StrategyPolicy.parseCsv("4,3"));
        SessionHarness harness = new SessionHarness(watch, "192837", true, false);
        try {
            harness.session.terminusPostPreludeWindowMs = 2_000L;
            harness.onLogLine = line -> {
                if (line.contains("TERMINUS PRELUDE PASS")) {
                    harness.stopRequested.set(true);
                }
            };
            harness.localIdentityRecords.offer(localIdentityBytes.clone());
            harness.session.initialize();
            assertThrows(HalTransportSession.StopRequested.class,
                    () -> harness.session.runTransportHandshake(false));
            assertEquals(1, watch.terminusPreludeRepliedCount);
            assertFalse("StopRequested during post-prelude must NOT mark legacyPairingCompleted",
                    harness.session.legacyPairingCompleted());
        } finally {
            harness.session.cleanup();
            harness.restoreOut();
            Arrays.fill(localIdentityBytes, (byte) 0);
        }
    }

    private static void runPostPreludeInterruptionCase(boolean stopCase) throws Exception {
        int handle = 0x0042;
        int localCid = BridgeCoreCodecs.TERMINUS_LINK_LOCAL_CID;
        int remoteCid = 0x0041;
        AtomicBoolean stopFlag = new AtomicBoolean();
        AtomicBoolean preludeReplied = new AtomicBoolean();
        BlockingQueue<HciTransport.Packet> inbound = new LinkedBlockingQueue<>();
        StringBuilder logs = new StringBuilder();
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xCF};

        try (BluetoothLocalIdentity localId = BluetoothLocalIdentity.create(LOCAL_ADDR.clone(), randomBytes(16))) {
            HciTransport transport = new HciTransport() {
                @Override public int connectionHandle() { return handle; }
                @Override public int peerAddressType() { return 1; }
                @Override public byte[] peerAddress() { return peerAddr.clone(); }
                @Override public BluetoothLocalIdentity localIdentity() { return localId; }
                @Override public void checkStop() throws Exception {
                    if (stopFlag.get()) {
                        throw new HalTransportSession.StopRequested();
                    }
                }
                @Override public void sendL2cap(int cid, byte[] payload, String label) {
                    if (cid == remoteCid && label != null && label.contains("TERMINUS PRELUDE state=")) {
                        byte[] watchUuid = new byte[16];
                        Arrays.fill(watchUuid, (byte) 0x55);
                        byte[] reply = BridgeCoreCodecs.encodePrelude(
                                BridgeCoreCodecs.PRELUDE_STATE_PAIR_WITH_IDS_KEYS,
                                watchUuid, BridgeCoreCodecs.PRELUDE_FLAG_COMPANION_APL);
                        byte[] ertm = BridgeCoreCodecs.encodeErtmInformationFrame(localCid, 0, 1, reply, false);
                        for (byte[] frag : BridgeCoreCodecs.buildLeAclL2capFragments(handle, localCid, ertm, 251)) {
                            inbound.offer(new Packet(PacketKind.ACL, frag));
                        }
                        preludeReplied.set(true);
                    }
                }
                @Override public Packet nextPacket(long deadlineMs) throws Exception {
                    Packet pkt = inbound.poll();
                    if (pkt != null) {
                        return pkt;
                    }
                    if (preludeReplied.get()) {
                        if (stopCase) {
                            stopFlag.set(true);
                            throw new HalTransportSession.StopRequested();
                        }
                        throw new InterruptedException("simulated-post-prelude-interrupt");
                    }
                    throw new TimeoutException("no packet");
                }
                @Override public void startLeEncryption(byte[] rand, int ediv, byte[] ltk) {}
                @Override public AutoCloseable openAttClientScope() { return () -> {}; }
                @Override public byte[] handlePeerAttRequest(byte[] request) { return null; }
                @Override public void log(String message) { logs.append(message).append('\n'); }
            };
            BtClControlPlane.OpenedChannel channel = new BtClControlPlane.OpenedChannel(
                    BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID, localCid, remoteCid, true, false, 11, 0x1533L);
            try (L2capChannelMux mux = new L2capChannelMux(transport);
                 StrategySessionContext ctx = createStubStrategyContext(
                         PairingStrategyId.DIRECT_IPSEC_S3, transport, mux, logs)) {
                if (stopCase) {
                    assertThrows(HalTransportSession.StopRequested.class,
                            () -> LegacyOobkIkeHandshake.runFreshPrelude(ctx, channel));
                } else {
                    Thread.interrupted();
                    try {
                        assertThrows(InterruptedException.class,
                                () -> LegacyOobkIkeHandshake.runFreshPrelude(ctx, channel));
                        assertTrue("Interrupt flag must be restored after InterruptedException",
                                Thread.currentThread().isInterrupted());
                    } finally {
                        Thread.interrupted();
                    }
                }
            }
            assertTrue("Expected TERMINUS PRELUDE PASS before post-prelude poll, logs:\n" + logs,
                    logs.toString().contains("TERMINUS PRELUDE PASS"));
        }
    }

    @Test
    public void legacyS3IncompleteReconnectFallsBackToIdsBtLinkAndFailsForDirectIpsecOobk() throws Exception {
        // (a) Incomplete S3 record with idsLinkKind=IDS_BT_LINK falls back to com.apple.ids (0x0003).
        IncompleteS3ReconnectResult idsFallback = runIncompleteS3Reconnect(IdsLinkKind.IDS_BT_LINK);
        assertTrue("Expected IDS_BT_LINK fallback to succeed: " + idsFallback.outcome.detail(),
                idsFallback.outcome.reconnected());
        assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, idsFallback.outcome.strategyId());
        assertEquals(IdsLinkKind.IDS_BT_LINK, idsFallback.outcome.idsLinkKind());
        assertEquals(List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID), idsFallback.openedServices);
        assertEquals(0, idsFallback.terminusFramesSent);
        assertTrue("Expected fallback guard log, got:\n" + idsFallback.logs,
                idsFallback.logs.contains(
                        "skipping terminusLink state=20 prelude for incomplete S3 record; falling back to com.apple.ids (0x0003)"));

        // (b) Incomplete S3 record with idsLinkKind=DIRECT_IPSEC_OOBK returns failed without opening 0x0002.
        IncompleteS3ReconnectResult oobkBlocked = runIncompleteS3Reconnect(IdsLinkKind.DIRECT_IPSEC_OOBK);
        assertFalse(oobkBlocked.outcome.reconnected());
        assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, oobkBlocked.outcome.strategyId());
        assertEquals(IdsLinkKind.DIRECT_IPSEC_OOBK, oobkBlocked.outcome.idsLinkKind());
        assertTrue("Must not open 0x0002 or 0x0003 when idsLinkKind=DIRECT_IPSEC_OOBK, opened="
                + oobkBlocked.openedServices, oobkBlocked.openedServices.isEmpty());
        assertEquals(0, oobkBlocked.terminusFramesSent);
        assertTrue("Expected RECONNECT GUARD log, got:\n" + oobkBlocked.logs,
                oobkBlocked.logs.contains("skipping terminusLink state=20 prelude for incomplete S3 record"));
    }

    @Test
    public void completedDirectIpsecS3ReconnectUsesPairedWatchReconnectFlowInsteadOfLegacyGuard() throws Exception {
        ProtocolHost.resetSessionControls();
        assertFalse(ProtocolHost.effectiveStrategyPolicy().includesExperimental());

        SecureRandom rng = new SecureRandom();
        int terminusRemoteCid = 0x0041;
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xD2};
        byte[] ltk = randomBytes(16);
        byte[] peerIrk = randomBytes(16);
        byte[] localIrk = randomBytes(16);
        byte[] localIdentityBytes = createLocalIdentityBytes();
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, LOCAL_ADDR, 0, peerAddr, 0, peerAddr, ltk, localIrk, peerIrk, 16);
        byte[] genUuid = randomBytes(16);

        AppleNetworkRelayPairingMaterial localMaterial = null;
        AppleNetworkRelayPairingMaterial peerMaterial = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        byte[] localSnapshot = null;
        byte[] remoteIdentity48 = null;
        byte[] remoteClassD70 = null;
        byte[] remoteClassC70 = null;
        PairingSessionRecord base = null;
        PairingSessionRecord completed = null;
        byte[] completedBytes = null;
        HalTransportSession session = null;
        try {
            localMaterial = AppleNetworkRelayPairingMaterial.generate(rng);
            peerMaterial = AppleNetworkRelayPairingMaterial.generate(rng);
            addresses = AppleNetworkRelayInnerAddresses.generate(rng);
            localSnapshot = localMaterial.privateSnapshot();
            remoteIdentity48 = peerMaterial.identityPayload();
            remoteClassD70 = peerMaterial.classDPublicKeysPayload();
            remoteClassC70 = peerMaterial.classCPublicKeysPayload();

            base = PairingSessionRecord.createLegacyBonded(
                    genUuid,
                    PairingStrategyId.DIRECT_IPSEC_S3,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    bond,
                    true,
                    0,
                    new byte[8],
                    "Apple Watch",
                    "21S364",
                    "Watch5,11",
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    null);
            completed = base.withLegacyS3ClassCEstablished(
                    localSnapshot,
                    remoteIdentity48,
                    remoteClassD70,
                    remoteClassC70,
                    addresses,
                    "Apple Watch",
                    "21S364",
                    UUID.randomUUID().toString());
            assertTrue(completed.isLegacyStrategy());
            assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, completed.pairingStrategy());
            assertEquals(IdsLinkKind.DIRECT_IPSEC_OOBK, completed.idsLinkKind());
            assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, completed.state());
            assertTrue(completed.addressesConfirmed());
            completedBytes = completed.serialize();

            AtomicBoolean encryptionVerified = new AtomicBoolean();
            AtomicBoolean pipeCapabilitySeen = new AtomicBoolean();
            AtomicBoolean terminusServiceAddedSeen = new AtomicBoolean();
            AtomicInteger serviceAddedCount = new AtomicInteger();
            List<Integer> openedServiceIds = new ArrayList<>();
            AtomicReference<NrLinkBluetoothPrelude.PairingState> receivedPreludeState = new AtomicReference<>();
            AtomicBoolean addressProjectionProvisionalLogged = new AtomicBoolean();
            AtomicBoolean stopRequested = new AtomicBoolean();
            BlockingQueue<Boolean> pairingSessionStoreResults = new LinkedBlockingQueue<>(4);
            BlockingQueue<byte[]> localIdentityRecords = new LinkedBlockingQueue<>(1);
            BlockingQueue<byte[]> restoredPairingSessionRecords = new LinkedBlockingQueue<>(1);
            StringBuilder capturedLogs = new StringBuilder();

            FakeBluetoothController controller = new FakeBluetoothController();
            controller.addPeer(new FakeBluetoothController.PeerHandler() {
                @Override
                public boolean onLeStartEncryption(
                        FakeBluetoothController ctrl, int handle, byte[] rand, int ediv, byte[] candidateLtk) {
                    boolean ok = ediv == 0
                            && Arrays.equals(new byte[8], rand)
                            && Arrays.equals(ltk, candidateLtk);
                    encryptionVerified.set(ok);
                    return ok;
                }

                @Override
                public void onAclFromCompanion(
                        FakeBluetoothController ctrl, int handle, int cid, byte[] payload) {
                    if (cid == HciCodec.BT_CL_SIGNALING_CID) {
                        HciCodec.BtClPdu pdu = HciCodec.parseBtCl(11, HciCodec.APPLE_IOS_BT_CL_FEATURES, payload);
                        if (pdu.opcode == HciCodec.BT_CL_VERSION_INFO) {
                            ctrl.sendAclToCompanion(
                                    handle,
                                    HciCodec.BT_CL_SIGNALING_CID,
                                    HciCodec.buildBtClVersionPdu());
                        } else if (pdu.opcode == HciCodec.BT_CL_PIPE_CAPABILITY_EXCHANGE) {
                            pipeCapabilitySeen.set(true);
                        } else if (pdu.opcode == HciCodec.BT_CL_SERVICE_ADDED) {
                            serviceAddedCount.incrementAndGet();
                            HciCodec.BtClServiceRecord rec = BtClCodec.parseServiceAdded(pdu);
                            if (rec.serviceId == HciCodec.TERMINUS_LINK_SERVICE_ID) {
                                terminusServiceAddedSeen.set(true);
                                ctrl.sendAclToCompanion(
                                        handle,
                                        HciCodec.BT_CL_SIGNALING_CID,
                                        BtClCodec.buildCommonServicesPdu(
                                                11,
                                                HciCodec.APPLE_IOS_BT_CL_FEATURES,
                                                List.of(HciCodec.TERMINUS_LINK_SERVICE_ID)));
                            }
                        } else if (pdu.opcode == HciCodec.BT_CL_CREATE_CHANNEL) {
                            HciCodec.CreateChannel cc = BtClCodec.parseCreateChannel(pdu);
                            synchronized (openedServiceIds) {
                                openedServiceIds.add(cc.serviceId);
                            }
                            ctrl.sendAclToCompanion(
                                    handle,
                                    HciCodec.BT_CL_SIGNALING_CID,
                                    BtClCodec.buildAcceptChannelPdu(
                                            11,
                                            HciCodec.APPLE_IOS_BT_CL_FEATURES,
                                            0,
                                            cc.serviceId,
                                            terminusRemoteCid));
                        }
                    } else if (cid == terminusRemoteCid) {
                        boolean terminusFcs = HciCodec.terminusLinkService().fcs();
                        L2capErtmCodec.Frame frame = L2capErtmCodec.decode(terminusRemoteCid, payload, terminusFcs);
                        if (!frame.supervisory && frame.information != null && frame.information.length > 0) {
                            NrLinkBluetoothPrelude.Parsed req = NrLinkBluetoothPrelude.parse(frame.information);
                            receivedPreludeState.set(req.state);
                            byte[] watchUuid = new byte[16];
                            Arrays.fill(watchUuid, (byte) 0x55);
                            byte[] replyPrelude = NrLinkBluetoothPrelude.encodeUuidOnly(
                                    NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING,
                                    watchUuid);
                            byte[] ertmReply = L2capErtmCodec.encodeInformationFrame(
                                    HciCodec.TERMINUS_LOCAL_CID,
                                    0,
                                    1,
                                    replyPrelude,
                                    terminusFcs);
                            ctrl.sendAclToCompanion(handle, HciCodec.TERMINUS_LOCAL_CID, ertmReply);
                        }
                    }
                }
            });

            session = new HalTransportSession(
                    controller,
                    stopRequested,
                    new LinkedBlockingQueue<>(1),
                    new LinkedBlockingQueue<>(1),
                    pairingSessionStoreResults,
                    localIdentityRecords,
                    new LinkedBlockingQueue<>(1),
                    restoredPairingSessionRecords,
                    new LinkedBlockingQueue<>(16),
                    true,
                    null);
            session.useFastTestTimings();
            System.setOut(new PrintStream(new LineDispatchOutputStream(line -> {
                synchronized (capturedLogs) {
                    capturedLogs.append(line).append('\n');
                }
                if (line.startsWith(ProtocolHost.PAIRING_SESSION_PREFIX)) {
                    pairingSessionStoreResults.offer(true);
                } else if (line.contains("ADDRESS PROJECTION provisional")) {
                    addressProjectionProvisionalLogged.set(true);
                    stopRequested.set(true);
                }
            }), true, StandardCharsets.UTF_8));

            localIdentityRecords.offer(localIdentityBytes.clone());
            restoredPairingSessionRecords.offer(completedBytes.clone());
            session.initialize();
            HalTransportSession liveSession = session;
            assertThrows(HalTransportSession.StopRequested.class,
                    () -> liveSession.runTransportHandshake(false));

            assertTrue("Stored LTK must authenticate on completed S3 reconnect", encryptionVerified.get());
            assertTrue("Completed S3 reconnect must send BT_CL PIPE_CAPABILITY_EXCHANGE (0x90)",
                    pipeCapabilitySeen.get());
            assertTrue("Completed S3 reconnect must advertise terminusLink via SERVICE_ADDED",
                    terminusServiceAddedSeen.get());
            assertTrue("Expected companion + terminusLink SERVICE_ADDED PDUs, got " + serviceAddedCount.get(),
                    serviceAddedCount.get() >= 9);
            assertEquals(List.of(HciCodec.TERMINUS_LINK_SERVICE_ID), openedServiceIds);
            assertEquals(NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING, receivedPreludeState.get());
            assertTrue("Expected NormalLinkPipeSession.resumeFromPairingRecord provisional address projection",
                    addressProjectionProvisionalLogged.get());

            String logs;
            synchronized (capturedLogs) {
                logs = capturedLogs.toString();
            }
            assertTrue("Expected PairedWatchReconnectFlow BT_CL VERSION log, got:\n" + logs,
                    logs.contains("[WatchHal] PAIRED BT_CL VERSION RX:"));
            assertTrue("Expected PAIRED TERMINUS PIPE REOPENED log, got:\n" + logs,
                    logs.contains("[WatchHal] PAIRED TERMINUS PIPE REOPENED:"));
            assertTrue("Expected NORMAL PRELUDE: role=RESPONDER log, got:\n" + logs,
                    logs.contains("NORMAL PRELUDE: role=RESPONDER"));
            assertFalse("Completed S3 record must NOT hit LegacyReconnectSupport RECONNECT GUARD",
                    logs.contains("RECONNECT GUARD"));
            assertFalse("Completed S3 record must NOT route through reconnectLegacyWatch",
                    logs.contains("PAIRING_STRATEGY_V1:3"));
            assertFalse("Completed S3 record must NOT log PAIRED RECONNECT INCOMPLETE",
                    logs.contains("PAIRED RECONNECT INCOMPLETE"));
        } finally {
            System.setOut(previousOut);
            if (session != null) {
                session.cleanup();
            }
            if (completed != null) completed.destroy();
            if (base != null) base.destroy();
            if (addresses != null) addresses.destroy();
            if (peerMaterial != null) peerMaterial.destroy();
            if (localMaterial != null) localMaterial.destroy();
            if (completedBytes != null) Arrays.fill(completedBytes, (byte) 0);
            if (localSnapshot != null) Arrays.fill(localSnapshot, (byte) 0);
            if (remoteIdentity48 != null) Arrays.fill(remoteIdentity48, (byte) 0);
            if (remoteClassD70 != null) Arrays.fill(remoteClassD70, (byte) 0);
            if (remoteClassC70 != null) Arrays.fill(remoteClassC70, (byte) 0);
            Arrays.fill(localIdentityBytes, (byte) 0);
            Arrays.fill(bond, (byte) 0);
            Arrays.fill(ltk, (byte) 0);
            Arrays.fill(peerIrk, (byte) 0);
            Arrays.fill(localIrk, (byte) 0);
            Arrays.fill(genUuid, (byte) 0);
        }
    }

    private record IncompleteS3ReconnectResult(
            ReconnectOutcome outcome, List<Integer> openedServices, int terminusFramesSent, String logs) {}

    private static IncompleteS3ReconnectResult runIncompleteS3Reconnect(IdsLinkKind recordedKind) throws Exception {
        int handle = 0x0043;
        int terminusRemoteCid = 0x0041;
        int idsRemoteCid = 0x0042;
        byte[] peerAddr = new byte[]{0x13, 0x24, 0x35, 0x46, 0x57, (byte) 0xD0};
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, LOCAL_ADDR, 1, peerAddr, 1, peerAddr, randomBytes(16), randomBytes(16), randomBytes(16), 16);
        PairingSessionRecord restored = PairingSessionRecord.createLegacyBonded(
                randomBytes(16),
                PairingStrategyId.DIRECT_IPSEC_S3,
                recordedKind,
                bond,
                true,
                0,
                new byte[8],
                "Apple Watch",
                "18U80",
                "Watch5,4",
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                null);
        List<Integer> openedServices = new ArrayList<>();
        AtomicInteger terminusFramesSent = new AtomicInteger();
        BlockingQueue<HciTransport.Packet> inbound = new LinkedBlockingQueue<>();
        StringBuilder logs = new StringBuilder();
        try (BluetoothLocalIdentity localId = BluetoothLocalIdentity.create(LOCAL_ADDR.clone(), randomBytes(16))) {
            assertEquals(PairingSessionRecord.DurableState.SMP_BONDED_RAW, restored.state());
            assertFalse(restored.addressesConfirmed());
            HciTransport transport = new HciTransport() {
                @Override public int connectionHandle() { return handle; }
                @Override public int peerAddressType() { return 1; }
                @Override public byte[] peerAddress() { return peerAddr.clone(); }
                @Override public BluetoothLocalIdentity localIdentity() { return localId; }
                @Override public void checkStop() {}
                @Override public void sendL2cap(int cid, byte[] payload, String label) {
                    if (cid == terminusRemoteCid || (label != null && label.contains("TERMINUS"))) {
                        terminusFramesSent.incrementAndGet();
                    }
                    if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                        return;
                    }
                    BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0x1533L, payload);
                    if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                        enqueueAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                                (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                                0x0B, 0x33, 0x15, 0x00, 0x00
                        });
                    } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                        enqueueAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                                BridgeCoreCodecs.buildBtClCommonServicesPdu(11, 0x1533L, List.of(
                                        BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID,
                                        BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)));
                    } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                        BridgeCoreCodecs.BtClCreateChannel cc = BridgeCoreCodecs.parseBtClCreateChannel(frame);
                        openedServices.add(cc.serviceId());
                        int rspCid = cc.serviceId() == BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID
                                ? terminusRemoteCid : idsRemoteCid;
                        enqueueAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                                BridgeCoreCodecs.buildBtClAcceptChannelPdu(11, 0x1533L, 0, cc.serviceId(), rspCid));
                        if (cc.serviceId() == BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID) {
                            byte[] hello = VirtualWatchPeer.buildMinimalWatchOsHello("7.6.2", "18U80", "Watch5,4");
                            byte[] idsPacket = BridgeCoreCodecs.encodeIdsBtLinkPacket(hello);
                            enqueueAcl(cc.requesterLocalCid(),
                                    BridgeCoreCodecs.encodeErtmInformationFrame(
                                            cc.requesterLocalCid(), 0, 0, idsPacket, false));
                            inbound.offer(new Packet(PacketKind.EVENT, new byte[]{
                                    0x05, 0x04, 0x00,
                                    (byte) (handle & 0xFF), (byte) ((handle >>> 8) & 0xFF),
                                    0x13
                            }));
                        }
                    }
                }
                private void enqueueAcl(int cid, byte[] payload) {
                    for (byte[] frag : BridgeCoreCodecs.buildLeAclL2capFragments(handle, cid, payload, 251)) {
                        inbound.offer(new Packet(PacketKind.ACL, frag));
                    }
                }
                @Override public Packet nextPacket(long deadlineMs) throws Exception {
                    long rem = deadlineMs - BridgeClock.elapsedRealtime();
                    if (rem <= 0L) {
                        throw new TimeoutException("elapsed");
                    }
                    Packet pkt = inbound.poll(rem, TimeUnit.MILLISECONDS);
                    if (pkt == null) {
                        throw new TimeoutException("timed out");
                    }
                    return pkt;
                }
                @Override public void startLeEncryption(byte[] rand, int ediv, byte[] ltk) {}
                @Override public AutoCloseable openAttClientScope() { return () -> {}; }
                @Override public byte[] handlePeerAttRequest(byte[] request) { return null; }
                @Override public void log(String message) { logs.append(message).append('\n'); }
            };
            try (L2capChannelMux mux = new L2capChannelMux(transport);
                 StrategySessionContext ctx = createStubStrategyContext(
                         PairingStrategyId.DIRECT_IPSEC_S3, transport, mux, logs)) {
                ReconnectOutcome outcome = LegacyReconnectSupport.reconnect(ctx, restored);
                return new IncompleteS3ReconnectResult(
                        outcome, List.copyOf(openedServices), terminusFramesSent.get(), logs.toString());
            }
        } finally {
            restored.destroy();
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static StrategySessionContext createStubStrategyContext(
            PairingStrategyId strategyId, HciTransport transport, L2capChannelMux mux, StringBuilder logs) {
        PersistencePort persistence = new PersistencePort() {
            @Override public void persistBondSecretOrFail(byte[] bondSecretRecord) {}
            @Override public void persistPairingSessionOrFail(PairingSessionRecord record) {}
            @Override public void persistAndReplaceActivePairingSession(PairingSessionRecord replacement) {}
        };
        UiPromptPort ui = new UiPromptPort() {
            @Override public char[] awaitSixDigitPin(long timeoutMs) {
                throw new UnsupportedOperationException("unexpected PIN prompt");
            }
            @Override public void log(String message) {
                logs.append(message).append('\n');
            }
        };
        return new StrategySessionContext(
                strategyId,
                transport,
                mux,
                persistence,
                ui,
                new SessionConfig(StrategyPolicy.PRODUCTION_DEFAULT, false, false, null),
                new SecureRandom(),
                null,
                "Watch5,4",
                "18U80",
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                1_000L,
                1_000L,
                1_000L,
                1_000L,
                1_000L).withTimings(0L, 0L, 0L, 1_000L);
    }

    private static byte[] createLocalIdentityBytes() {
        byte[] irk = randomBytes(16);
        try (BluetoothLocalIdentity id = BluetoothLocalIdentity.create(LOCAL_ADDR, irk)) {
            return id.serialize();
        } finally {
            Arrays.fill(irk, (byte) 0);
        }
    }

    private static byte[] randomBytes(int len) {
        byte[] b = new byte[len];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static byte[] buildFe25SetupAd(byte[] id, byte[] meta) {
        byte[] ad = new byte[10 + meta.length];
        ad[0] = (byte) (ad.length - 1);
        ad[1] = 0x16;
        ad[2] = 0x25;
        ad[3] = (byte) 0xFE;
        ad[4] = 0x06;
        ad[5] = 0x20;
        System.arraycopy(id, 0, ad, 6, 4);
        System.arraycopy(meta, 0, ad, 10, meta.length);
        return ad;
    }

    private static void assertNoSecretsLeaked(
            String logs,
            String pin,
            byte[] ltk,
            byte[] peerIrk,
            byte[] peerAddr,
            byte[] rand,
            byte[] oobKey) {
        String lower = logs.toLowerCase(Locale.US);
        if (pin != null) {
            assertFalse("PIN must never appear in logs", lower.contains(pin));
        }
        for (byte[] secret : new byte[][]{ltk, peerIrk, peerAddr, rand, oobKey}) {
            if (secret == null) continue;
            String hex = HciCodec.toHex(secret).toLowerCase(Locale.US);
            assertFalse("Secret hex must never appear in logs", lower.contains(hex));
        }
    }

    /** Captures System.out lines in real time and drives stdin-equivalent queues cleanly. */
    private final class SessionHarness {
        final FakeBluetoothController controller = new FakeBluetoothController();
        final AtomicBoolean stopRequested = new AtomicBoolean();
        final BlockingQueue<char[]> pinInputs = new LinkedBlockingQueue<>(1);
        final BlockingQueue<Boolean> bondStoreResults = new LinkedBlockingQueue<>(1);
        final BlockingQueue<Boolean> pairingSessionStoreResults = new LinkedBlockingQueue<>(1);
        final BlockingQueue<byte[]> localIdentityRecords = new LinkedBlockingQueue<>(1);
        final BlockingQueue<byte[]> localIdsPublicRecords = new LinkedBlockingQueue<>(1);
        final BlockingQueue<byte[]> restoredPairingSessionRecords = new LinkedBlockingQueue<>(1);
        final BlockingQueue<ProtocolHost.OutboundAppMessage> outboundAppMessages = new LinkedBlockingQueue<>(32);
        final HalTransportSession session;
        final AtomicReference<byte[]> lastPairingSessionRecordBytes = new AtomicReference<>();
        final StringBuilder capturedLogs = new StringBuilder();
        volatile java.util.function.Consumer<String> onLogLine;

        SessionHarness(
                VirtualWatchPeer peer,
                String pinToReply,
                boolean acceptBondStore,
                boolean stopOnPinPrompt) {
            controller.addPeer(peer);
            session = new HalTransportSession(
                    controller,
                    stopRequested,
                    pinInputs,
                    bondStoreResults,
                    pairingSessionStoreResults,
                    localIdentityRecords,
                    localIdsPublicRecords,
                    restoredPairingSessionRecords,
                    outboundAppMessages,
                    true,
                    null);
            session.useFastTestTimings();
            System.setOut(new PrintStream(new LineDispatchOutputStream(line -> {
                synchronized (capturedLogs) {
                    capturedLogs.append(line).append('\n');
                }
                java.util.function.Consumer<String> listener = onLogLine;
                if (listener != null) {
                    listener.accept(line);
                }
                if (line.startsWith(ProtocolHost.BOND_SECRET_PREFIX)) {
                    bondStoreResults.offer(acceptBondStore);
                } else if (line.startsWith(ProtocolHost.PAIRING_SESSION_PREFIX)) {
                    String b64 = line.substring(ProtocolHost.PAIRING_SESSION_PREFIX.length()).trim();
                    lastPairingSessionRecordBytes.set(BridgeBase64.decode(b64, BridgeBase64.NO_WRAP));
                    pairingSessionStoreResults.offer(true);
                } else if (line.contains("PIN_REQUIRED:")) {
                    if (stopOnPinPrompt) {
                        stopRequested.set(true);
                    } else if (pinToReply != null) {
                        pinInputs.offer(pinToReply.toCharArray());
                    }
                }
            }), true, StandardCharsets.UTF_8));
        }

        String logs() {
            synchronized (capturedLogs) {
                return capturedLogs.toString();
            }
        }

        void restoreOut() {
            System.setOut(previousOut);
        }
    }

    static final class LineDispatchOutputStream extends OutputStream {
        private final ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
        private final java.util.function.Consumer<String> onLine;

        LineDispatchOutputStream(java.util.function.Consumer<String> onLine) {
            this.onLine = onLine;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                String line = lineBuf.toString(StandardCharsets.UTF_8);
                if (line.endsWith("\r")) {
                    line = line.substring(0, line.length() - 1);
                }
                lineBuf.reset();
                onLine.accept(line);
            } else {
                lineBuf.write(b);
            }
        }
    }
}
