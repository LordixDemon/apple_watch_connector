package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * End-to-end `:protocol-runtime` integration tests for Phase M5 WatchConnectivity:
 * isolated `WC_OUTBOUND_COMMANDS` queue (never touching 32-slot `outboundAppMessages` or
 * `OperationalCommandPolicy`), `HalCommandReader` validation & saturation handling,
 * `ModernIdsAppServiceBridge` max-4-per-tick fairness, `WatchConnectivityResourceAccess`
 * invocation strictly from `:protocol-runtime` BEFORE emitting `BRIDGE_WC_EVENT_V1:`,
 * and end-to-end `BRIDGE_WC_V1:` / `BRIDGE_WC_EVENT_V1:` emission over IDS loopback.
 */
public final class WatchConnectivityProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String DEMO_APP = "com.example.RuntimeWcApp";

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void halCommandReaderIsolatesWcQueueAndOperationalCommandPolicyStillRejectsRawWc() {
        var wcQueue = new LinkedBlockingQueue<String>(64);
        String token = UUID.randomUUID().toString();
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

        // Raw WC_* commands MUST remain rejected by OperationalCommandPolicy!
        assertFalse(OperationalCommandPolicy.isAllowed("WC_SET_ALLOWLIST:" + DEMO_APP));
        assertFalse(OperationalCommandPolicy.isAllowed("WC_SEND_STAGED:" + token + ":" + sha));
        assertFalse(OperationalCommandPolicy.isAllowed("WC_CANCEL_TRANSFER:" + token));

        // Valid commands accepted into isolated wcQueue
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:" + DEMO_APP, wcQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:", wcQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SEND_STAGED:" + token + ":" + sha, wcQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_CANCEL_TRANSFER:" + token, wcQueue));
        assertEquals(4, wcQueue.size());

        // Malformed / com.apple.* / control char commands rejected eagerly
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:com.apple.SystemApp", wcQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SEND_STAGED:../evil:" + sha, wcQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_CANCEL_TRANSFER:not-a-uuid", wcQueue));
        assertEquals(4, wcQueue.size());

        // Non-WC line returns false
        assertFalse(HalCommandReader.handleWatchConnectivityCommand("PING_WATCH", wcQueue));

        // Saturation does not block or throw
        var smallQueue = new LinkedBlockingQueue<String>(2);
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:" + DEMO_APP, smallQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:", smallQueue));
        assertTrue(HalCommandReader.handleWatchConnectivityCommand("WC_SET_ALLOWLIST:" + DEMO_APP, smallQueue));
        assertEquals(2, smallQueue.size());
    }

    @Test
    public void runtimeDrainsWcCommandsEnforcesMax4PerTickInvokesResourceAccessAndEmitsBridgeWcLines() throws Exception {
        Path filesRoot = temporary.newFolder("wc-rt-files").toPath();
        String prevFiles = System.getProperty("watch.files");
        System.setProperty("watch.files", filesRoot.toString());

        List<Path> preparedFiles = new ArrayList<>();
        WatchConnectivityResourceAccess.installPlatformPreparer((appFiles, pair, file) -> {
            assertEquals(PAIR.toString(), pair);
            preparedFiles.add(file);
        });

        FakeBluetoothController hci = new FakeBluetoothController();
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
        HalTransportSession session = new HalTransportSession(
                hci,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(1),
                new LinkedBlockingQueue<>(1),
                new LinkedBlockingQueue<>(1),
                new LinkedBlockingQueue<>(1),
                new LinkedBlockingQueue<>(1),
                new LinkedBlockingQueue<>(1),
                outbound,
                false,
                PAIR.toString());
        session.wcOutboundCommands = new LinkedBlockingQueue<>(64);
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);

        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();

        try (IdsRuntimeTestPair pair = IdsRuntimeTestPair.createReady(CompanionProtocolProfile.IOS_26_6, true)) {
            ModernIdsSessionRunner runner = session.idsSession;
            runner.activeIdsBridge = pair.phoneBridge;
            runner.idsControlReadyObserved = true;
            runner.clockFaceObservationEpoch = EPOCH;
            runner.operationalSnapshotPublished = true;

            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));

            // Queue 6 WC_SET_ALLOWLIST commands -> verify max 4 drained per tick!
            for (int i = 0; i < 6; i++) {
                session.wcOutboundCommands.offer("WC_SET_ALLOWLIST:" + DEMO_APP);
            }
            runner.appServices.drainWatchConnectivityCommands(0x0041);
            assertEquals("Expected max 4 WC commands drained per tick", 2, session.wcOutboundCommands.size());
            runner.appServices.drainWatchConnectivityCommands(0x0041);
            assertTrue(session.wcOutboundCommands.isEmpty());
            assertTrue("outboundAppMessages must remain completely untouched", outbound.isEmpty());

            // Simulate inbound approved WC 0x16 transferFile arriving on Class C ->
            // Verify WatchConnectivityResourceAccess.prepareWcResource runs AND BRIDGE_WC_EVENT_V1: is emitted!
            byte[] fileBody = "watch-file-bytes".getBytes(StandardCharsets.UTF_8);
            byte[] headerBplist = AppleBinaryPropertyList.encode(Map.of(
                    "ids-message-resource-transfer-url", "file:///notes.txt",
                    "ids-message-resource-transfer-total-bytes", (long) fileBody.length,
                    "ids-message-resource-transfer-data", fileBody,
                    "ids-message-resource-transfer-metadata", Map.of(
                            "t", 1L,
                            "u", PizBufCodec.encodeJsonDictionary("{\"src\":\"watch\"}", 1024))));
            byte[] payload01 = new byte[1 + headerBplist.length];
            payload01[0] = 0x01;
            System.arraycopy(headerBplist, 0, payload01, 1, headerBplist.length);

            IdsModernSessionCoordinator phoneIds = pair.phoneBridge.ids();
            IdsModernSessionCoordinator.DataState phoneClassC =
                    phoneIds.requireJoinedDataState(IdsApplicationRoute.forTopic(
                            IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE).serviceConnectorName.encode());
            String xferUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            IdsSocketPairCodec.DataMessage resMsg = new IdsSocketPairCodec.DataMessage(
                    IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                    701, 5, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, xferUuid, DEMO_APP, payload01, null);
            IdsModernSessionCoordinator.OutputBuilder outBuilder = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneIds.dataChannelEngine.processSocketPairMessage(phoneClassC, resMsg, outBuilder);
                try (IdsModernSessionCoordinator.Output coordOut = outBuilder.build()) {
                    boolean handled = false;
                    for (IdsModernSessionCoordinator.SessionEvent event : coordOut.events()) {
                        if (runner.outputProcessor.handleWatchConnectivityInboundEvent(event, 0x0041)) {
                            handled = true;
                        }
                    }
                    assertTrue("Expected RESOURCE_RECEIVED handled by ModernIdsOutputProcessor", handled);
                }
            } finally {
                resMsg.destroy();
            }

            assertEquals("Expected WatchConnectivityResourceAccess.prepareWcResource called for inbound file",
                    1, preparedFiles.size());
            assertTrue(Files.isRegularFile(preparedFiles.get(0)));

            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertTrue("Expected BRIDGE_WC_V1: emitted", stdout.contains(WatchConnectivityCodec.BRIDGE_STATE_PREFIX));
            assertTrue("Expected BRIDGE_WC_EVENT_V1: emitted", stdout.contains(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX));
            assertTrue("Expected file event in stdout", stdout.contains("\"channel\":\"file\""));
            assertTrue("Expected notes.txt fileName in stdout", stdout.contains("\"fileName\":\"notes.txt\""));

            // Cleanup destroys watchConnectivity cleanly
            runner.cleanup();
            assertNull(runner.watchConnectivity);
        } finally {
            System.setOut(savedOut);
            WatchConnectivityResourceAccess.installPlatformPreparer((a, p, f) -> { });
            ProtocolHost.resetSessionControls();
            if (prevFiles == null) {
                System.clearProperty("watch.files");
            } else {
                System.setProperty("watch.files", prevFiles);
            }
        }
    }
}
