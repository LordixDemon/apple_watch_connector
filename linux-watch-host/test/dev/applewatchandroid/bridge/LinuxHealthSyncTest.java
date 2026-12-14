package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;
import static dev.applewatchandroid.bridge.DesktopTestSupport.Health.*;

/** Standalone regressions for Desktop Health sync batches, cache serialization, restore expiry, and history backfill. */
public final class LinuxHealthSyncTest {
    public static void main(String[] args) throws Exception {
        testSampleCollectionCachePersistenceAndTamperRejection();
        testLegacyWatchOs53EndToEndHeartRateSync();
        testRestoreDeadlineExpiryAndManualRetry();
        testSpeculativeAnchorGuardAndTransportDownDisconnect();
        testTransportDownWithNullEpochAndMissingPairing();
        testHistoryBackfillFlow();
        System.out.println("Linux health sync: PASS");
    }

    private static void testSampleCollectionCachePersistenceAndTamperRejection() throws Exception {
        Path root = Files.createTempDirectory("watch-health-ctrl-");
        try {
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, new SecureRandom());
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
            var stop = new AtomicBoolean(false);
            String pairId = UUID.randomUUID().toString();
            String otherPairId = UUID.randomUUID().toString();

            double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
            UUID liveHrUuid = UUID.randomUUID();
            UUID retiredHrUuid = UUID.randomUUID();
            UUID stepsUuid = UUID.randomUUID();
            UUID runningPowerUuid = UUID.randomUUID();
            UUID workoutUuid = UUID.randomUUID();
            UUID routeUuid = UUID.randomUUID();
            UUID ecgUuid = UUID.randomUUID();
            UUID cacheUuid = UUID.randomUUID();
            UUID sleepCoreUuid = UUID.randomUUID();
            UUID sleepRemUuid = UUID.randomUUID();

            long todayCacheIndex = LocalDate.now(ZoneId.systemDefault())
                    .atStartOfDay(ZoneOffset.UTC).toEpochSecond()
                    - (long) NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;

            byte[] collection = concat(
                    encodeQuantityInCollection(liveHrUuid, 5L, nowRef - 1800, nowRef - 1795, 1.35), // 81 bpm
                    encodeQuantityInCollection(retiredHrUuid, 5L, nowRef - 600, nowRef - 595, 3.2), // 192 bpm -> retired!
                    encodeQuantityInCollection(stepsUuid, 7L, nowRef - 1200, nowRef - 1000, 2450.0),
                    encodeQuantityInCollection(runningPowerUuid, NativeHealthTypeCatalog.CODE_RUNNING_POWER, nowRef - 1500, nowRef - 1495, 295.0),
                    encodeCategoryInCollection(sleepCoreUuid, 63L, nowRef - 7200, nowRef - 5400, 3L),
                    encodeCategoryInCollection(sleepRemUuid, 63L, nowRef - 5400, nowRef - 4200, 5L),
                    encodeWorkoutInCollection(workoutUuid, 52L, nowRef - 2000, nowRef - 1000, 1000.0, 185.0, 1900.0, true, 320.0, 14.0),
                    encodeActivityCacheInCollection(cacheUuid, todayCacheIndex, nowRef - 3600, nowRef - 60, 540.0, 650.0, 42.0, 30.0, 11.0, 12.0),
                    encodeRouteInCollection(routeUuid, nowRef - 2000, nowRef - 1000),
                    encodeEcgInCollection(ecgUuid, nowRef - 900, nowRef - 870, 3, 68.0),
                    encodeDeletedInCollection(retiredHrUuid, 5L)
            );

            Path snapshotFile = root.resolve("health/health-latest.json");
            Path cacheFile = root.resolve("health/sample-cache.bin");

            // 1. Ingest full sample collection (HR, retired HR, steps, sleep, workout)
            try (var controller = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                controller.ingestObjectCollectionForTest(pairId, "23S620", collection);
                controller.onTransportDown();
                controller.awaitIdleForTest();
            }

            assertTrue(Files.exists(snapshotFile) && Files.exists(cacheFile), "Missing snapshot or sample cache");
            if (Files.getFileStore(snapshotFile).supportsFileAttributeView("posix")) {
                String snapMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(snapshotFile));
                String cacheMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(cacheFile));
                assertTrue("rw-------".equals(snapMode) && "rw-------".equals(cacheMode),
                        "Expected 0600 permissions, got snap=" + snapMode + " cache=" + cacheMode);
            }

            String snapJson = Files.readString(snapshotFile, StandardCharsets.UTF_8);
            assertContains(snapJson, "\"schemaVersion\":2");
            assertContains(snapJson, "\"pairId\":\"" + pairId + "\"");
            assertContains(snapJson, "\"live\":false");
            assertContains(snapJson, "\"dashboard\":{");
            assertContains(snapJson, "\"activityLabel\":\"Indoor Walk\"");
            assertContains(snapJson, "\"totalSwimmingStrokeCount\":320");
            assertContains(snapJson, "\"totalFlightsClimbed\":14");
            assertContains(snapJson, "\"avgHeartRateBpm\":81");
            assertContains(snapJson, "\"segments\":[");
            assertContains(snapJson, "\"activeEnergyGoalKcal\":650");
            assertContains(snapJson, "\"runningPowerW\":{\"tsMs\":");
            assertContains(snapJson, ",\"v\":295}");
            assertContains(snapJson, "\"classificationLabel\":\"Sinus Rhythm\"");
            assertContains(snapJson, "\"route\":{\"totalPoints\":3");
            assertContains(snapJson, "\"activityCacheSamples\":1");
            assertContains(snapJson, "\"ecgSamples\":1");
            assertContains(snapJson, "\"routeSamples\":1");
            assertNotContains(snapJson, ":192");
            assertNotContains(snapJson, liveHrUuid.toString());
            assertNotContains(snapJson, workoutUuid.toString());
            assertNotContains(snapJson, ecgUuid.toString());
            assertNotContains(snapJson, routeUuid.toString());

            // 2. Verify cache v2 integrity & pair isolation
            HealthDesktopSampleCache.State loaded = HealthDesktopSampleCache.load(cacheFile, pairId);
            assertNotNull(loaded, "Cached state mismatch: null");
            assertTrue(loaded.quantities().size() == 3 && loaded.workouts().size() == 1
                    && loaded.categories().size() == 2 && loaded.activityCaches().size() == 1
                    && loaded.ecgSamples().size() == 1 && loaded.routes().size() == 1
                    && loaded.tombstones().size() == 1
                    && Double.valueOf(320.0).equals(loaded.workouts().get(0).totalSwimmingStrokeCount())
                    && Double.valueOf(14.0).equals(loaded.workouts().get(0).totalFlightsClimbed()),
                    "Cached state mismatch: " + loaded.quantities().size());
            assertNull(HealthDesktopSampleCache.load(cacheFile, otherPairId), "Cross-pair cache load must fail");

            // 2b. Verify FORMAT_VERSION=1 backward compatibility (seamlessly reads v1 without new workout fields)
            verifyCacheFormatV1BackwardCompatibility(root, pairId, workoutUuid, nowRef);

            // 3. Verify reconnect/restart without pairing.sealed does NOT wipe existing health-latest.json
            try (var restarted = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                restarted.awaitIdleForTest();
            }
            String afterRestart = Files.readString(snapshotFile, StandardCharsets.UTF_8);
            assertContains(afterRestart, "\"activityLabel\":\"Indoor Walk\"");
            assertContains(afterRestart, "\"pairId\":\"" + pairId + "\"");

            // 4. Verify corrupted cache checksum is rejected cleanly
            byte[] tampered = Files.readAllBytes(cacheFile);
            tampered[tampered.length / 2] ^= 0x01;
            Files.write(cacheFile, tampered);
            assertNull(HealthDesktopSampleCache.load(cacheFile, pairId), "Tampered cache must be rejected");
        } finally {
            deleteRecursively(root);
        }
    }

    private static void verifyCacheFormatV1BackwardCompatibility(
            Path root, String pairId, UUID workoutUuid, double nowRef) throws Exception {
        Path v1File = root.resolve("health/sample-cache-v1.bin");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(0x41574843); // MAGIC "AWHC"
            out.writeInt(1);          // FORMAT_VERSION = 1
            writeUtf(out, pairId);
            writeUtf(out, "Watch7,5");
            writeUtf(out, "23S620");
            writeUtf(out, "REMOTE_FINISHED");
            writeUtf(out, "NONE");
            out.writeLong(System.currentTimeMillis());
            out.writeBoolean(false); // batteryPercentage
            out.writeBoolean(false); // batteryCharging
            out.writeLong(0L);       // batteryUpdatedAtMs
            out.writeInt(1); // inboundFrames
            out.writeInt(1); // decodedObjects
            out.writeInt(0); // quantitySamples
            out.writeInt(0); // categorySamples
            out.writeInt(1); // workoutSamples
            out.writeInt(0); // deletedSamples
            out.writeInt(0); // unknownFields
            out.writeInt(0); // quantities count
            out.writeInt(0); // categories count
            out.writeInt(1); // workouts count (v1 layout: no swimmingStrokes/flightsClimbed)
            out.writeLong(workoutUuid.getMostSignificantBits());
            out.writeLong(workoutUuid.getLeastSignificantBits());
            out.writeLong(NativeHealthTypeCatalog.CODE_WORKOUT);
            out.writeDouble(nowRef - 2000);
            out.writeDouble(nowRef - 1000);
            out.writeBoolean(true); out.writeLong(37L);
            writeUtf(out, "Running");
            out.writeBoolean(true); out.writeDouble(1000.0);
            out.writeBoolean(true); out.writeDouble(220.0);
            out.writeBoolean(true); out.writeDouble(3000.0);
            out.writeBoolean(false); // basal
            out.writeInt(0); // tombstones count
            out.writeInt(0); // activityCacheSamples
            out.writeInt(0); // ecgSamplesCount
            out.writeInt(0); // routeSamplesCount
            out.writeInt(0); // activityCaches count
            out.writeInt(0); // ecgSamples count
            out.writeInt(0); // routes count
            out.flush();
        }
        byte[] body = baos.toByteArray();
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(body);
        byte[] full = Arrays.copyOf(body, body.length + hash.length);
        System.arraycopy(hash, 0, full, body.length, hash.length);
        Files.write(v1File, full);

        HealthDesktopSampleCache.State loaded = HealthDesktopSampleCache.load(v1File, pairId);
        assertTrue(loaded != null && loaded.workouts().size() == 1,
                "FORMAT_VERSION=1 cache must load seamlessly");
        var w = loaded.workouts().get(0);
        assertEquals("Running", w.activityLabel(),
                "v1 cached workout must default swimmingStrokes & flightsClimbed to null");
        assertNull(w.totalSwimmingStrokeCount(),
                "v1 cached workout must default swimmingStrokes & flightsClimbed to null");
        assertNull(w.totalFlightsClimbed(),
                "v1 cached workout must default swimmingStrokes & flightsClimbed to null");
    }

    private static void writeUtf(DataOutputStream out, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void testLegacyWatchOs53EndToEndHeartRateSync() throws Exception {
        try (var fx = createPairedFixture("watch-health-s3-16u569-", "Watch3,4", "16U569")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                bindPeerAndRegistry(fx, controller);

                ProtocolHost.OutboundAppMessage restoreOut = drainLastHealthOutbound(outbound);
                assertNotNull(restoreOut, "Legacy S2 Watch3,4/16U569 must queue Health Restore request");
                byte[] restorePlain = fx.watchId().decryptClassA(restoreOut.payload, fx.localClassAKey());
                NativeHealthSyncCodec.Identity restoreIdentity;
                UUID restoreSessionId;
                try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
                     var env = frame.envelope();
                     var restore = env.restore()) {
                    assertEquals(1, frame.messageId, "Expected Restore messageId=1, got " + frame.messageId);
                    restoreIdentity = env.requireIdentity();
                    assertEquals(10, restoreIdentity.version(),
                            "Expected watchOS 5.3 protoVer=10, got " + restoreIdentity.version());
                    restoreSessionId = NativeHealthRestoreCodec.requireHeader(restore).identifier();
                }

                // Watch replies with Restore FINISHED (protoVer=10)
                byte[] restoreRespNode = concat(
                        fieldBytes(1, uuidBytes(restoreSessionId)),
                        fieldVarint(2, 1L),
                        fieldVarint(3, 2L));
                byte[] restoreRespPlain = concat(
                        new byte[]{1, 0},
                        fieldVarint(2, 10L),
                        fieldBytes(3, uuidBytes(restoreIdentity.persistent())),
                        fieldBytes(4, uuidBytes(restoreIdentity.health())),
                        fieldBytes(9, restoreRespNode));
                deliverWatchHealthFrame(fx, controller, restoreOut.health.message(), restoreRespPlain);

                // Controller must now automatically queue Changes pull (protoVer=10)
                ProtocolHost.OutboundAppMessage changesOut = drainLastHealthOutbound(outbound);
                assertNotNull(changesOut, "Completed Restore must immediately queue Changes pull");
                byte[] changesReqPlain = fx.watchId().decryptClassA(changesOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(changesReqPlain, false);
                     var env = frame.envelope()) {
                    assertTrue(frame.messageId == 2 && env.requireIdentity().version() == 10,
                            "Expected Changes pull messageId=2 protoVer=10");
                }

                // Watch responds with a legacy objectType=2 (QuantitySamples) batch containing a 78 bpm Heart Rate sample
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                UUID hrUuid = UUID.randomUUID();
                byte[] hrCollection = encodeQuantityInCollection(hrUuid, 5L, nowRef - 300, nowRef - 295, 1.30); // 78 bpm
                deliverWatchHealthFrame(fx, controller, changesOut.health.message(),
                        encodeChangesResponse(restoreIdentity, 10L, hrCollection));

                String snapJson = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(snapJson, "\"build\":\"16U569\"");
                assertContains(snapJson, "\"product\":\"Watch3,4\"");
                assertContains(snapJson, "\"restorePhase\":\"REMOTE_FINISHED\"");
                assertContains(snapJson, "\"quantitySamples\":1");
                assertContains(snapJson, "\"heartRate\":{\"tsMs\":");
                assertContains(snapJson, ",\"v\":78}");
                assertContains(snapJson, "\"HKQuantityTypeIdentifierHeartRate\":{\"value\":78.00,\"unit\":\"bpm\",\"timestampMs\":");
                assertNotContains(snapJson, hrUuid.toString());
            }
        }
    }

    private static void testRestoreDeadlineExpiryAndManualRetry() throws Exception {
        try (var fx = createPairedFixture("watch-health-restore-expiry-", "Watch3,4", "16U569")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                controller.setRestoreTimeoutMsForTest(120L);
                bindPeerAndRegistry(fx, controller);

                // 1. First Restore queued
                ProtocolHost.OutboundAppMessage initialOut = drainLastHealthOutbound(outbound);
                assertNotNull(initialOut, "Initial Restore must be queued");
                UUID firstRestoreMsg = initialOut.health.message();

                // 2. Immediate manual Sync BEFORE deadline must NOT send duplicate Restore
                controller.triggerPull();
                controller.awaitIdleForTest();
                assertNull(drainLastHealthOutbound(outbound),
                        "Manual Sync before deadline must NOT duplicate pending Restore");

                // 3. Wait past the 120ms test deadline so the scheduled expiry fires -> restorePhase == EXPIRED
                long waitStart = System.nanoTime();
                String expiredSnap = "";
                while ((System.nanoTime() - waitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    expiredSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                    if (expiredSnap.contains("\"restorePhase\":\"EXPIRED\"")) {
                        break;
                    }
                    Thread.sleep(25L);
                }
                assertContains(expiredSnap, "\"restorePhase\":\"EXPIRED\"");
                assertContains(expiredSnap, "\"lastEvent\":\"RESTORE_EXPIRED\"");

                // 4. Manual Sync AFTER expiry MUST prepareRetry and queue a brand-new Restore message
                controller.triggerPull();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage retryOut = drainLastHealthOutbound(outbound);
                assertNotNull(retryOut, "Manual Sync after Restore expiry must queue a retry Restore");
                assertFalse(retryOut.health.message().equals(firstRestoreMsg),
                        "Retry Restore must use a fresh message UUID");
            }
        }
    }

    private static void testSpeculativeAnchorGuardAndTransportDownDisconnect() throws Exception {
        try (var fx = createPairedFixture("watch-health-phase1-", "Watch3,4", "16U569")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                bindPeerAndRegistry(fx, controller);

                // Pull Restore outbound to learn persistent/health UUIDs while Restore is still PREPARED
                ProtocolHost.OutboundAppMessage restoreOut = drainLastHealthOutbound(outbound);
                assertNotNull(restoreOut, "Expected initial Restore request");
                byte[] restorePlain = fx.watchId().decryptClassA(restoreOut.payload, fx.localClassAKey());
                NativeHealthSyncCodec.Identity restoreIdentity;
                try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
                     var env = frame.envelope()) {
                    restoreIdentity = env.requireIdentity();
                }

                // 1. Send speculative frame (messageId=7) carrying a change WITHOUT bool(6) speculative flag -> anchors MUST NOT advance!
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] hrCollection = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 100, nowRef - 95, 1.25);
                byte[] changeWithoutSpecFlag = concat(
                        fieldVarint(1, 2L), // QuantitySamples (entity 4)
                        fieldVarint(2, 0L),
                        fieldVarint(3, 777L),
                        fieldBytes(4, hrCollection),
                        fieldVarint(8, 1L));
                byte[] changeSet = concat(
                        fieldBytes(1, changeWithoutSpecFlag),
                        fieldBytes(2, uuidBytes(UUID.randomUUID())),
                        fieldVarint(5, 2L));
                byte[] specPlain = concat(
                        new byte[]{7, 0, 2}, // messageId = 7 (speculative push, non-response 3-byte header)
                        fieldVarint(2, 10L),
                        fieldBytes(3, uuidBytes(restoreIdentity.persistent())),
                        fieldBytes(4, uuidBytes(restoreIdentity.health())),
                        fieldBytes(7, changeSet));
                deliverWatchHealthFrame(fx, controller, null, specPlain);

                String afterSpecJson = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(afterSpecJson, "\"quantitySamples\":1");
                assertContains(afterSpecJson, ",\"v\":75}");
                var anchorStore = new HealthSyncAnchorStore(fx.root().resolve("health/sync-anchors"));
                assertTrue(anchorStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid()).isEmpty(),
                        "Speculative frame (messageId=7) MUST NEVER advance durable anchors");

                // 2. Drop transport while Restore is still PREPARED -> syncStore.disconnected must transition phase to UNKNOWN
                controller.onTransportDown();
                controller.awaitIdleForTest();

                var syncStore = new HealthSyncStateStore(fx.root().resolve("health/sync-state"));
                var stored = syncStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid());
                assertTrue(stored != null && stored.phase() == HealthSyncStateStore.Phase.UNKNOWN,
                        "onTransportDown must transition pending Restore to UNKNOWN, got "
                                + (stored == null ? "null" : stored.phase()));
                String snapJson = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(snapJson, "\"restorePhase\":\"UNKNOWN\"");
            }
        }
    }

    private static void testTransportDownWithNullEpochAndMissingPairing() throws Exception {
        // Case A: null epoch and missing pairing.sealed on a fresh controller
        Path rootNull = Files.createTempDirectory("watch-health-down-null-");
        try {
            LinuxSecretStore secrets = new LinuxSecretStore(rootNull.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, new SecureRandom());
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(rootNull, secrets, idStore, outbound, stop)) {
                controller.onTransportDown();
                controller.awaitIdleForTest();
            }
            String snapJson = Files.readString(rootNull.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
            assertContains(snapJson, "\"lastEvent\":\"TRANSPORT_DOWN\"");
            assertContains(snapJson, "\"restorePhase\":\"NONE\"");
            assertContains(snapJson, "\"live\":false");
        } finally {
            deleteRecursively(rootNull);
        }

        // Case B: active epoch present, then pairing.sealed deleted before onTransportDown()
        try (var fx = createPairedFixture("watch-health-down-missing-pair-", "Watch3,4", "16U569")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        fx.pairUuid(), fx.epoch(), fx.localIdsUuid(), fx.peerIdsUuid(), fx.watchId().publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                // Delete pairing.sealed so readContext() fails inside onTransportDown()
                Files.deleteIfExists(fx.root().resolve("identity/pairing.sealed"));
                controller.onTransportDown();
                controller.awaitIdleForTest();
            }
            String snapJson = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
            assertContains(snapJson, "\"lastEvent\":\"TRANSPORT_DOWN\"");
            assertContains(snapJson, "\"live\":false");
        }
    }

    private static void testHistoryBackfillFlow() throws Exception {
        try (var fx = createPairedFixture("watch-health-backfill-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root(), fx.secrets(), fx.idStore(), outbound, stop)) {
                controller.setHistoryContinuationDelayMsForTest(30L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);

                // Initial Changes pull after Restore finishes
                ProtocolHost.OutboundAppMessage initialChanges = drainLastHealthOutbound(outbound);
                assertNotNull(initialChanges, "Expected initial Changes pull");

                // Backfill with empty live anchors falls back cleanly without entering PENDING
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String fallbackSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(fallbackSnap, "\"healthHistoryStatus\":\"IDLE\"");
                drainLastHealthOutbound(outbound);

                // Seed live anchors to {4: 100} by delivering a live Changes response
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] liveCollection = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 300, nowRef - 295, 1.20); // 72 bpm
                deliverWatchHealthFrame(fx, controller, initialChanges.health.message(),
                        encodeChangesResponse(identity, 100L, liveCollection));
                drainLastHealthOutbound(outbound);

                var anchorStore = new HealthSyncAnchorStore(fx.root().resolve("health/sync-anchors"));
                var liveBefore = anchorStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid());
                assertEquals(Map.of(4L, 100L), liveBefore, "Expected live anchors {4=100}, got " + liveBefore);

                // Trigger History Backfill -> PENDING and queues history Changes pull with anchor 0
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String pendingSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(pendingSnap, "\"healthHistoryStatus\":\"PENDING\"");

                ProtocolHost.OutboundAppMessage histOut = drainLastHealthOutbound(outbound);
                assertNotNull(histOut, "Expected history backfill Changes pull");
                byte[] histReqPlain = fx.watchId().decryptClassA(histOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(histReqPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    assertTrue(frame.messageId == 2
                            && Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_DEFAULT).equals(frame.priority),
                            "Expected msgId=2 PRIORITY_DEFAULT history pull");
                    assertTrue(status != null && status.children(2).size() == 1
                            && Long.valueOf(0L).equals(status.children(2).get(0).int64(2)),
                            "Expected history anchor reset to 0");
                }

                // Deliver partial history batch (0..50 for entity 4 + extra entity 5 with anchor 999 to verify live anchor isolation!)
                byte[] histQtyCol = encodeQuantityInCollection(UUID.randomUUID(), 7L, nowRef - 86400, nowRef - 86300, 1200.0);
                byte[] histChange4 = concat(
                        fieldVarint(1, 2L),
                        fieldVarint(2, 0L),
                        fieldVarint(3, 50L),
                        fieldBytes(4, histQtyCol),
                        fieldVarint(8, 1L));
                byte[] histChange5 = concat(
                        fieldVarint(1, 3L), // Workout -> entity 5
                        fieldVarint(2, 0L),
                        fieldVarint(3, 999L),
                        fieldVarint(8, 1L));
                byte[] histChangeSet = concat(
                        fieldBytes(1, histChange4),
                        fieldBytes(1, histChange5),
                        fieldBytes(2, uuidBytes(UUID.randomUUID())),
                        fieldVarint(5, 2L));
                byte[] histBatchPlain = concat(
                        new byte[]{2, 0},
                        fieldVarint(2, identity.version()),
                        fieldBytes(3, uuidBytes(identity.persistent())),
                        fieldBytes(4, uuidBytes(identity.health())),
                        fieldBytes(7, histChangeSet));
                deliverWatchHealthFrame(fx, controller, histOut.health.message(), histBatchPlain);

                // Live anchors MUST remain untouched ({4=100}, NO entity 5 leak)!
                var liveDuring = anchorStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid());
                assertEquals(Map.of(4L, 100L), liveDuring,
                        "History backfill MUST NOT corrupt live anchors; got " + liveDuring);

                // Wait for history continuation pull (anchor 50, STATUS_CONTINUE)
                ProtocolHost.OutboundAppMessage histContOut = null;
                long waitStart = System.nanoTime();
                while ((System.nanoTime() - waitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    histContOut = drainLastHealthOutbound(outbound);
                    if (histContOut != null) {
                        break;
                    }
                    Thread.sleep(15L);
                }
                assertNotNull(histContOut, "Expected history continuation pull");
                byte[] contReqPlain = fx.watchId().decryptClassA(histContOut.payload, fx.localClassAKey());
                try (var frame = NativeHealthSyncCodec.decodePlaintext(contReqPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    assertTrue(status != null
                            && Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CONTINUE).equals(status.int32(1))
                            && Long.valueOf(50L).equals(status.children(2).get(0).int64(2)),
                            "Expected STATUS_CONTINUE at history anchor 50");
                }

                // Watch answers STATUS_ONLY -> history backfill completes -> COMPLETE in health-latest.json!
                byte[] statusOnlyPlain = concat(
                        new byte[]{2, 0},
                        fieldVarint(2, identity.version()),
                        fieldBytes(3, uuidBytes(identity.persistent())),
                        fieldBytes(4, uuidBytes(identity.health())),
                        fieldBytes(8, fieldVarint(1, 2L)));
                deliverWatchHealthFrame(fx, controller, histContOut.health.message(), statusOnlyPlain);

                String completeSnap = Files.readString(fx.root().resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(completeSnap, "\"healthHistoryStatus\":\"COMPLETE\"");
                assertNotContains(completeSnap, "\"healthSyncCompletedAtMs\":0");
                var liveAfter = anchorStore.read(fx.pairUuid(), fx.localIdsUuid(), fx.peerIdsUuid());
                assertEquals(Map.of(4L, 100L), liveAfter,
                        "Live anchors changed after backfill completion: " + liveAfter);
            }
        }
    }
}
