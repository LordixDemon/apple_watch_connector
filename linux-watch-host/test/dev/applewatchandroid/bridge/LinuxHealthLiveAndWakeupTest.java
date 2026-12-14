package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;
import static dev.applewatchandroid.bridge.DesktopTestSupport.Health.*;

/** Standalone regressions for Desktop Health live HR streaming, remote workout wakeup, and shutdown safety. */
public final class LinuxHealthLiveAndWakeupTest {
    public static void main(String[] args) throws Exception {
        testLiveHeartRateMode();
        testRemoteWatchWorkoutWakeup();
        testFutureAndNonPositiveHeartRateRejected();
        testWorkoutWakeupCorrelationAndEpochPairGuards();
        testWorkoutWakeupRateLimit();
        testHistoryStatusOnlyPreservesLiveContinuationAndShutdownSafety();
        System.out.println("Linux health live and wakeup: PASS");
    }

    private static void testLiveHeartRateMode() throws Exception {
        try (var fx = createPairedFixture("watch-health-live-hr-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                controller.setLiveHeartRateTimingsForTest(80L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Start Live HR via ProtocolHost -> immediate urgent Changes pull + liveHeartRateActive=true
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();

                ProtocolHost.OutboundAppMessage urgentOut = drainLastHealthOutbound(outbound);
                assertNotNull(urgentOut, "startLiveHeartRate must queue urgent Changes pull");
                byte[] urgentPlain = fx.watchId().decryptClassA(urgentOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(urgentPlain, false)) {
                    assertTrue(frame.messageId == 2
                            && Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_URGENT).equals(frame.priority),
                            "Expected msgId=2 PRIORITY_URGENT, got id=" + frame.messageId + " prio=" + frame.priority);
                }
                String activeSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(activeSnap, "\"liveHeartRateActive\":true");

                // Deliver speculative msgId=7 HR (89 bpm) -> updates liveHeartRateBpm & speculative=true WITHOUT advancing anchors
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] specHrCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 10, nowRef - 5, 89.0 / 60.0);
                byte[] specChange = concat(
                        fieldVarint(1, 2L),
                        fieldVarint(2, 0L),
                        fieldVarint(3, 55L),
                        fieldBytes(4, specHrCol),
                        fieldVarint(8, 1L));
                byte[] specChangeSet = concat(
                        fieldBytes(1, specChange),
                        fieldBytes(2, uuidBytes(UUID.randomUUID())),
                        fieldVarint(5, 2L));
                byte[] specPlain = concat(
                        new byte[]{7, 0, 2},
                        fieldVarint(2, identity.version()),
                        fieldBytes(3, uuidBytes(identity.persistent())),
                        fieldBytes(4, uuidBytes(identity.health())),
                        fieldBytes(7, specChangeSet));
                deliverWatchHealthFrame(fx, controller, null, specPlain);

                String specSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(specSnap, "\"liveHeartRateActive\":true");
                assertContains(specSnap, "\"liveHeartRateBpm\":89");
                assertContains(specSnap, "\"liveHeartRateSpeculative\":true");
                assertNotContains(specSnap, "\"liveHeartRateTimestampMs\":null");
                assertNotContains(specSnap, "\"liveHeartRateReceivedAtMs\":null");
                var anchorStore = new HealthSyncAnchorStore(fx.root().resolve("health/sync-anchors"));
                assertTrue(anchorStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid()).isEmpty(),
                        "Speculative msgId=7 MUST NOT advance live anchors");

                // Deliver regular msgId=2 fresher HR (94 bpm) -> updates liveHeartRateBpm=94 & speculative=false
                byte[] regHrCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 3, nowRef - 1, 94.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, urgentOut.health.message(),
                        encodeChangesResponse(identity, 60L, regHrCol));

                String regSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(regSnap, "\"liveHeartRateBpm\":94");
                assertContains(regSnap, "\"liveHeartRateSpeculative\":false");

                // While liveHeartRateActive=true, history backfill marks PENDING and yields without sending a history pull
                drainLastHealthOutbound(outbound);
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String yieldingSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(yieldingSnap, "\"healthHistoryStatus\":\"PENDING\"");
                ProtocolHost.OutboundAppMessage maybeHist;
                while ((maybeHist = outbound.poll()) != null) {
                    if (maybeHist.health != null) {
                        byte[] p = fx.watchId().decryptClassA(maybeHist.payload, fx.localClassAKey());
                        try (var f = NativeHealthSyncCodec.decodePlaintext(p, false)) {
                            assertFalse(Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_DEFAULT).equals(f.priority),
                                    "History backfill must yield while liveHeartRateActive=true");
                        }
                    }
                }

                // Stop Live HR -> liveHeartRateActive=false
                ProtocolHost.triggerStopLiveHeartRate();
                controller.awaitIdleForTest();
                String stoppedSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(stoppedSnap, "\"liveHeartRateActive\":false");

                // Verify live HR auto-stops cleanly when max duration window expires
                controller.setLiveHeartRateTimingsForTest(30L, 90L);
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                long expWaitStart = System.nanoTime();
                String expiredLiveSnap = "";
                while ((System.nanoTime() - expWaitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    expiredLiveSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                    if (expiredLiveSnap.contains("\"liveHeartRateActive\":false")) {
                        break;
                    }
                    Thread.sleep(20L);
                }
                assertContains(expiredLiveSnap, "\"liveHeartRateActive\":false");

                // Restart Live HR then drop transport -> resets live HR cleanly
                controller.setLiveHeartRateTimingsForTest(80L, 60_000L);
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                controller.onTransportDown();
                controller.awaitIdleForTest();
                String downSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(downSnap, "\"liveHeartRateActive\":false");
                assertContains(downSnap, "\"liveHeartRateBpm\":null");
                assertContains(downSnap, "\"liveHeartRateTimestampMs\":null");
                assertContains(downSnap, "\"liveHeartRateReceivedAtMs\":null");
                assertContains(downSnap, "\"liveHeartRateSpeculative\":false");
                assertContains(downSnap, "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void testRemoteWatchWorkoutWakeup() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Trigger remote Watch PPG wakeup -> encrypted msgId=8 StartWorkoutApp + status SENT
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();

                String sentSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(sentSnap, "\"watchWorkoutTriggerStatus\":\"SENT\"");

                ProtocolHost.OutboundAppMessage wakeupOut = drainLastHealthOutbound(outbound);
                assertNotNull(wakeupOut, "Expected StartWorkoutApp msgId=8 outbound frame");
                assertEquals(IdsApplicationRoute.HEALTH_SYNC_SERVICE, wakeupOut.topic,
                        "Expected HEALTH_SYNC_SERVICE topic, got " + wakeupOut.topic);
                UUID requestId = wakeupOut.health.message();
                byte[] wakeupPlain = fx.watchId().decryptClassA(wakeupOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(wakeupPlain, false)) {
                    assertTrue(frame.messageId == NativeHealthStartWorkoutCodec.MESSAGE_ID_START_WORKOUT_APP
                            && !frame.response
                            && Integer.valueOf(NativeHealthStartWorkoutCodec.PRIORITY_DEFAULT).equals(frame.priority),
                            "Expected msgId=8 non-response prio=1 frame");
                    String reqText = new String(frame.protobuf(), StandardCharsets.ISO_8859_1);
                    assertContains(reqText, requestId.toString().toUpperCase(Locale.ROOT),
                            "StartWorkoutApp protobuf missing requestIdentifier");
                }
                assertNotContains(sentSnap, requestId.toString());

                // Watch responds msgId=8 response=true success=true -> watchWorkoutTriggerStatus == STARTED
                byte[] okRespPb = concat(
                        fieldString(1, requestId.toString().toUpperCase(Locale.ROOT)),
                        fieldVarint(2, 1L));
                deliverWatchHealthFrame(fx, controller, requestId, concat(new byte[]{8, 0}, okRespPb));

                String startedSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(startedSnap, "\"watchWorkoutTriggerStatus\":\"STARTED\"");
                assertNotContains(startedSnap, requestId.toString());

                // Watch error response -> watchWorkoutTriggerStatus == FAILED:550
                byte[] errSub = concat(fieldString(1, "com.apple.healthkit"), fieldVarint(2, 550L));
                byte[] errRespPb = concat(
                        fieldString(1, requestId.toString().toUpperCase(Locale.ROOT)),
                        fieldVarint(2, 0L),
                        fieldBytes(3, errSub));
                deliverWatchHealthFrame(fx, controller, requestId, concat(new byte[]{8, 0}, errRespPb));

                String failedSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(failedSnap, "\"watchWorkoutTriggerStatus\":\"FAILED:550\"");

                // Transport down resets status cleanly back to IDLE
                controller.onTransportDown();
                controller.awaitIdleForTest();
                String downSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(downSnap, "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void testFutureAndNonPositiveHeartRateRejected() throws Exception {
        try (var fx = createPairedFixture("watch-health-hr-bounds-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                controller.setLiveHeartRateTimingsForTest(60_000L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                ProtocolHost.OutboundAppMessage changesOut = drainLastHealthOutbound(outbound);
                assertNotNull(changesOut, "Expected initial Changes pull");
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage liveOut = drainLastHealthOutbound(outbound);
                UUID replyTo = liveOut != null ? liveOut.health.message() : changesOut.health.message();

                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                Path snapPath = fx.root().resolve("health/health-latest.json");

                // 1. Future (+10 min) HR sample must be rejected
                byte[] futureCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef + 595.0, nowRef + 600.0, 145.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 10L, futureCol));
                String afterFuture = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterFuture, "\"liveHeartRateBpm\":null");
                assertContains(afterFuture, "\"liveHeartRateTimestampMs\":null");

                // 2. Non-positive (negative and zero unix ms) HR samples must be rejected
                double zeroUnixRef = -NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] nonPosCol = concat(
                        encodeQuantityInCollection(UUID.randomUUID(), 5L, zeroUnixRef - 15.0, zeroUnixRef - 10.0, 132.0 / 60.0),
                        encodeQuantityInCollection(UUID.randomUUID(), 5L, zeroUnixRef - 5.0, zeroUnixRef, 128.0 / 60.0));
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 20L, nonPosCol));
                String afterNonPos = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterNonPos, "\"liveHeartRateBpm\":null");
                assertContains(afterNonPos, "\"liveHeartRateTimestampMs\":null");

                // 3. Series quantity sample with a valid datum + a future (+10 min) datum must ignore the future datum
                byte[] seriesSample = encodeSample(UUID.randomUUID(), 5L, nowRef - 40.0, nowRef + 600.0, null);
                byte[] validDatum = concat(fieldDouble(1, nowRef - 30.0), fieldDouble(2, 76.0 / 60.0));
                byte[] futureDatum = concat(fieldDouble(1, nowRef + 600.0), fieldDouble(2, 165.0 / 60.0));
                byte[] seriesQty = concat(
                        fieldBytes(1, seriesSample),
                        fieldBytes(12, validDatum),
                        fieldBytes(12, futureDatum));
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 30L, fieldBytes(4, seriesQty)));
                String afterSeries = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterSeries, "\"liveHeartRateBpm\":76");
                assertNotContains(afterSeries, "\"liveHeartRateBpm\":165");
                assertNotContains(afterSeries, "\"liveHeartRateTimestampMs\":null");

                // 4. Subsequent valid HR sample updates cleanly (never frozen by earlier future samples)
                byte[] validCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef - 10.0, nowRef - 5.0, 84.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 40L, validCol));
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"liveHeartRateBpm\":84");

                // 5. Future sample arriving AFTER a valid sample must not overwrite or freeze subsequent valid HR
                byte[] futureAfterCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef + 595.0, nowRef + 600.0, 155.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 50L, futureAfterCol));
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"liveHeartRateBpm\":84");

                byte[] newerValidCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef - 3.0, nowRef - 1.0, 88.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 60L, newerValidCol));
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"liveHeartRateBpm\":88");
            }
        }
    }

    private static void testWorkoutWakeupCorrelationAndEpochPairGuards() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-guard-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage wakeupOut = drainLastHealthOutbound(outbound);
                assertNotNull(wakeupOut, "Expected StartWorkoutApp msgId=8 outbound frame");
                UUID requestId = wakeupOut.health.message();
                Path snapPath = fx.root().resolve("health/health-latest.json");
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                byte[] matchingOkResp = concat(
                        new byte[]{8, 0},
                        fieldString(1, requestId.toString().toUpperCase(Locale.ROOT)),
                        fieldVarint(2, 1L));

                // 1. Wrong responseTo must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), fx.epoch(), UUID.randomUUID(), matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 2. Matching responseTo but wrong protobuf requestIdentifier must be ignored
                byte[] wrongPbReqIdResp = concat(
                        new byte[]{8, 0},
                        fieldString(1, UUID.randomUUID().toString().toUpperCase(Locale.ROOT)),
                        fieldVarint(2, 1L));
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), fx.epoch(), requestId, wrongPbReqIdResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 3. Wrong epoch must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), UUID.randomUUID(), requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 4. Wrong pair UUID must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, UUID.randomUUID(), fx.epoch(), requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 5. Valid correlated same-epoch response transitions SENT -> STARTED
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), fx.epoch(), requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"STARTED\"");

                // 6. Post-disconnect stale msgId=8 response must be ignored and leave status IDLE
                controller.onTransportDown();
                controller.awaitIdleForTest();
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"IDLE\"");
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), fx.epoch(), requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void testWorkoutWakeupRateLimit() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-ratelimit-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Rapid back-to-back triggers within default 5s cooldown must queue only 1 msgId=8 request
                ProtocolHost.triggerHeartRateMeasurement();
                ProtocolHost.triggerHeartRateMeasurement();
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();

                List<ProtocolHost.OutboundAppMessage> firstBurst = drainAllHealthOutbound(outbound);
                assertEquals(1, firstBurst.size(),
                        "Expected exactly 1 msgId=8 frame during cooldown, got " + firstBurst.size());
                UUID firstId = firstBurst.get(0).health.message();

                // After cooldown elapses, a subsequent trigger queues cleanly with a new requestId
                controller.setWorkoutWakeupGapMsForTest(40L);
                Thread.sleep(60L);
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                List<ProtocolHost.OutboundAppMessage> afterCooldown = drainAllHealthOutbound(outbound);
                assertTrue(afterCooldown.size() == 1 && !firstId.equals(afterCooldown.get(0).health.message()),
                        "Expected 1 fresh msgId=8 frame after cooldown elapsed");

                // onTransportDown resets cooldown so reconnecting immediately permits a new wakeup
                controller.setWorkoutWakeupGapMsForTest(60_000L);
                controller.onTransportDown();
                controller.awaitIdleForTest();
                UUID newEpoch = UUID.randomUUID();
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        fx.pairUuid(), newEpoch, fx.localIdsUuid(), fx.peerIdsUuid(), fx.watchId().publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();
                drainAllHealthOutbound(outbound);

                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                List<ProtocolHost.OutboundAppMessage> afterReconnect = drainAllHealthOutbound(outbound);
                assertEquals(1, afterReconnect.size(),
                        "Expected cooldown reset after onTransportDown, got " + afterReconnect.size());
            }
        }
    }

    private static void testHistoryStatusOnlyPreservesLiveContinuationAndShutdownSafety() throws Exception {
        try (var fx = createPairedFixture("watch-health-cont-shutdown-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop);
            try {
                controller.setLiveHeartRateTimingsForTest(60_000L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                ProtocolHost.OutboundAppMessage initialChanges = drainLastHealthOutbound(outbound);
                assertNotNull(initialChanges, "Expected initial Changes pull");

                // Seed live anchor {4=100}
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] seedCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 120.0, nowRef - 115.0, 72.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, initialChanges.health.message(), encodeChangesResponse(identity, 100L, seedCol));
                drainAllHealthOutbound(outbound);

                // Start history backfill so histOut is tracked in inFlightHistoryMessages
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage histOut = drainLastHealthOutbound(outbound);
                assertNotNull(histOut, "Expected history backfill outbound pull");

                // Start live HR (urgent live pull with continuation hops active; historyEpoch cleared while histOut stays in-flight)
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage liveOut = drainLastHealthOutbound(outbound);
                assertNotNull(liveOut, "Expected live HR urgent Changes pull");

                // Deliver live Changes advancing anchor 100 -> 150 -> schedules live continuationTask (500ms)
                byte[] liveCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 20.0, nowRef - 15.0, 82.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, liveOut.health.message(), encodeChangesResponse(identity, 150L, liveCol));
                drainAllHealthOutbound(outbound);

                // Immediately deliver STATUS_ONLY for the earlier history pull -> must complete history WITHOUT cancelling live continuation
                byte[] statusOnlyPlain = concat(
                        new byte[]{2, 0},
                        fieldVarint(2, identity.version()),
                        fieldBytes(3, uuidBytes(identity.persistent())),
                        fieldBytes(4, uuidBytes(identity.health())),
                        fieldBytes(8, fieldVarint(1, 2L)));
                deliverWatchHealthFrame(fx, controller, histOut.health.message(), statusOnlyPlain);
                String afterHistStatus = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(afterHistStatus, "\"healthHistoryStatus\":\"COMPLETE\"");

                // Wait for the live continuationTask to fire and verify STATUS_CONTINUE at anchor 150
                ProtocolHost.OutboundAppMessage liveContOut = null;
                long waitStart = System.nanoTime();
                while ((System.nanoTime() - waitStart) < 2_500_000_000L) {
                    controller.awaitIdleForTest();
                    liveContOut = drainLastHealthOutbound(outbound);
                    if (liveContOut != null) {
                        break;
                    }
                    Thread.sleep(20L);
                }
                assertNotNull(liveContOut, "History STATUS_ONLY must NOT abort active live continuationTask");
                byte[] contPlain = fx.watchId().decryptClassA(liveContOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(contPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    assertTrue(frame.messageId == 2
                            && status != null
                            && Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CONTINUE).equals(status.int32(1))
                            && !status.children(2).isEmpty()
                            && Long.valueOf(150L).equals(status.children(2).get(0).int64(2)),
                            "Expected live STATUS_CONTINUE continuation at anchor 150");
                }
            } finally {
                controller.close();
            }

            // Post-close calls to ALL external entry points must NEVER throw RejectedExecutionException
            controller.triggerPull();
            controller.triggerHistoryBackfill();
            controller.startLiveHeartRate();
            controller.stopLiveHeartRate();
            controller.triggerHeartRateMeasurement();
            controller.onTransportDown();
            controller.handleLine(HealthPeerIdentityCodec.PREFIX + "AAAA");
            controller.handleLine(HealthRegistryObservationCodec.PREFIX + "AAAA");
            controller.handleLine(HealthDataEventCodec.PREFIX + "AAAA");
            controller.handleLine(HealthOutboundIpcCodec.STATUS_PREFIX + "AAAA");
            controller.handleLine(BridgeApplicationEventCodec.PREFIX + "AAAA");
            controller.close();
        }
    }
}
