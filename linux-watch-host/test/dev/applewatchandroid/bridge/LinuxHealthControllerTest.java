package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone regression test for Desktop Health cache persistence, workouts, and tombstones. */
public final class LinuxHealthControllerTest {
    public static void main(String[] args) throws Exception {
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

            long todayCacheIndex = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
                    .atStartOfDay(java.time.ZoneOffset.UTC).toEpochSecond()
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

            if (!Files.exists(snapshotFile) || !Files.exists(cacheFile)) {
                throw new AssertionError("Missing snapshot or sample cache");
            }
            if (Files.getFileStore(snapshotFile).supportsFileAttributeView("posix")) {
                String snapMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(snapshotFile));
                String cacheMode = PosixFilePermissions.toString(Files.getPosixFilePermissions(cacheFile));
                if (!"rw-------".equals(snapMode) || !"rw-------".equals(cacheMode)) {
                    throw new AssertionError("Expected 0600 permissions, got snap=" + snapMode + " cache=" + cacheMode);
                }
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
            if (loaded == null || loaded.quantities().size() != 3 || loaded.workouts().size() != 1
                    || loaded.categories().size() != 2 || loaded.activityCaches().size() != 1
                    || loaded.ecgSamples().size() != 1 || loaded.routes().size() != 1
                    || loaded.tombstones().size() != 1
                    || !Double.valueOf(320.0).equals(loaded.workouts().get(0).totalSwimmingStrokeCount())
                    || !Double.valueOf(14.0).equals(loaded.workouts().get(0).totalFlightsClimbed())) {
                throw new AssertionError("Cached state mismatch: " + (loaded == null ? "null" : loaded.quantities().size()));
            }
            if (HealthDesktopSampleCache.load(cacheFile, otherPairId) != null) {
                throw new AssertionError("Cross-pair cache load must fail");
            }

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
            if (HealthDesktopSampleCache.load(cacheFile, pairId) != null) {
                throw new AssertionError("Tampered cache must be rejected");
            }

            // 5. Verify Legacy S2 watchOS 5.3 (Watch3,4 / 16U569) end-to-end Health Restore (protoVer=10)
            //    -> Changes pull -> timestamped Heart Rate sample ingestion into health-latest.json
            verifyLegacyWatchOs53EndToEndHeartRateSync();

            // 6. Verify Restore 60s deadline expiry transitions state to EXPIRED and unblocks manual Sync retry
            verifyRestoreDeadlineExpiryAndManualRetry();

            // 7. Verify speculative msgId=7 never advances durable anchors and onTransportDown transitions pending Restore
            verifySpeculativeAnchorGuardAndTransportDownDisconnect();

            // 8. Verify onTransportDown with null epoch or missing pairing.sealed completes cleanly without throwing
            verifyTransportDownWithNullEpochAndMissingPairing();

            // 9. Verify historical anchor backfill (PENDING -> history Changes without corrupting live anchors -> STATUS_ONLY -> COMPLETE)
            verifyHistoryBackfillFlow();

            // 10. Verify Live Heart Rate mode (urgent pulls, speculative msgId=7 without advancing anchors, stop & transport down)
            verifyLiveHeartRateMode();

            // 11. Verify remote Watch PPG workout wakeup (msgId=8 StartWorkoutApp -> SENT -> STARTED / FAILED -> IDLE)
            verifyRemoteWatchWorkoutWakeup();

            // 12. Verify future-timestamped (+10 min) and non-positive HR samples are rejected and never freeze liveHeartRateTimestampMs
            verifyFutureAndNonPositiveHeartRateRejected();

            // 13. Verify stale/mismatched msgId=8 responses (wrong responseTo/requestIdentifier/epoch/pair/post-disconnect) are ignored
            verifyWorkoutWakeupCorrelationAndEpochPairGuards();

            // 14. Verify rapid triggerHeartRateMeasurement() calls are rate-limited within cooldown
            verifyWorkoutWakeupRateLimit();

            // 15. Verify history STATUS_ONLY preserves active live continuation and post-close entry points never throw RejectedExecutionException
            verifyHistoryStatusOnlyPreservesLiveContinuationAndShutdownSafety();
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        System.out.println("Linux health controller: PASS");
    }

    private static void verifyLegacyWatchOs53EndToEndHeartRateSync() throws Exception {
        Path root = Files.createTempDirectory("watch-health-s3-16u569-");
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng)) {
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, rng);
            byte[] localBundle = idStore.idsPublicBundle();
            String localIdsUuid = IdsMessageProtectionIdentity.publicBundleIdentifier(localBundle);
            byte[] localClassAKey = IdsMessageProtectionIdentity.parsePublicBundle(localBundle).get("A");
            UUID peerIdsUuid = UUID.randomUUID();
            UUID nrUuid = UUID.randomUUID();
            UUID epoch = UUID.randomUUID();
            byte[] localAddr = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
            byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
            byte[] ltk = new byte[16], irk = new byte[16], csrk = new byte[16], genUuid = new byte[16];
            rng.nextBytes(ltk);
            rng.nextBytes(irk);
            rng.nextBytes(csrk);
            rng.nextBytes(genUuid);
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, localAddr, 1, peerAddr, 1, peerAddr, ltk, irk, csrk, 16);
            byte[] ext = LegacyIdsPeerKeysCodec.encode(
                    watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid.toString());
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
                    UUID.randomUUID().toString(), // bluetoothCbUuid (peerIdsDeviceId is null on legacy records -> AWK1 fallback)
                    nrUuid.toString(),
                    localIdsUuid,
                    ext);
            PairingSessionRecord rec = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.IDS_BT_LINK,
                    "Watch3,4",
                    "16U569",
                    ext);
            UUID pairUuid = UUID.fromString(OperationalSessionPolicy.pairingId(rec));
            try {
                secrets.store("pairing.sealed", rec.serialize());
            } finally {
                base.destroy();
                rec.destroy();
                Arrays.fill(ltk, (byte) 0);
                Arrays.fill(irk, (byte) 0);
                Arrays.fill(csrk, (byte) 0);
                Arrays.fill(bond, (byte) 0);
                Arrays.fill(ext, (byte) 0);
            }

            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                // Feed BRIDGE_HEALTH_PEER_V1 and BRIDGE_HEALTH_REGISTRY_V1 exactly as HalHciTransportAdapter emits them
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, watchId.publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                byte[] regFrame = HealthRegistryObservationCodec.encode(new HealthRegistryObservationCodec.Observation(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, "Watch3,4", "16U569", null));

                if (!controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP))) {
                    throw new AssertionError("BRIDGE_HEALTH_PEER_V1 must be consumed by LinuxHealthController");
                }
                if (!controller.handleLine(HealthRegistryObservationCodec.PREFIX
                        + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP))) {
                    throw new AssertionError("BRIDGE_HEALTH_REGISTRY_V1 must be consumed by LinuxHealthController");
                }
                controller.awaitIdleForTest();

                // Poll outbound Health Restore request (skipping the NSS battery query)
                ProtocolHost.OutboundAppMessage restoreOut = null;
                ProtocolHost.OutboundAppMessage polled;
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) {
                        restoreOut = polled;
                    }
                }
                if (restoreOut == null) {
                    throw new AssertionError("Legacy S2 Watch3,4/16U569 must queue Health Restore request");
                }
                byte[] restorePlain = watchId.decryptClassA(restoreOut.payload, localClassAKey);
                NativeHealthSyncCodec.Identity restoreIdentity;
                UUID restoreSessionId;
                try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
                     var env = frame.envelope();
                     var restore = env.restore()) {
                    if (frame.messageId != 1) {
                        throw new AssertionError("Expected Restore messageId=1, got " + frame.messageId);
                    }
                    restoreIdentity = env.requireIdentity();
                    if (restoreIdentity.version() != 10) {
                        throw new AssertionError("Expected watchOS 5.3 protoVer=10, got " + restoreIdentity.version());
                    }
                    restoreSessionId = NativeHealthRestoreCodec.requireHeader(restore).identifier();
                }

                // Watch replies with Restore FINISHED (protoVer=10)
                byte[] restoreRespNode = concat(
                        encodeBytesField(1, uuidBytes(restoreSessionId)),
                        encodeVarintField(2, 1L),
                        encodeVarintField(3, 2L));
                byte[] restoreRespPlain = concat(
                        new byte[]{1, 0},
                        encodeVarintField(2, 10L),
                        encodeBytesField(3, uuidBytes(restoreIdentity.persistent())),
                        encodeBytesField(4, uuidBytes(restoreIdentity.health())),
                        encodeBytesField(9, restoreRespNode));
                byte[] restoreRespEnc = watchId.encryptClassA(restoreRespPlain, localClassAKey, rng);
                byte[] restoreEventFrame;
                try (var ev = new HealthDataEventCodec.Event(
                        pairUuid, epoch, UUID.randomUUID(), restoreOut.health.message(), 4, 0,
                        watchId.publicClassA(), restoreRespEnc)) {
                    restoreEventFrame = HealthDataEventCodec.encode(ev);
                }
                controller.handleLine(HealthDataEventCodec.PREFIX
                        + BridgeBase64.encodeToString(restoreEventFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                // Controller must now automatically queue Changes pull (protoVer=10)
                ProtocolHost.OutboundAppMessage changesOut = null;
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) {
                        changesOut = polled;
                    }
                }
                if (changesOut == null) {
                    throw new AssertionError("Completed Restore must immediately queue Changes pull");
                }
                byte[] changesReqPlain = watchId.decryptClassA(changesOut.payload, localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(changesReqPlain, false);
                     var env = frame.envelope()) {
                    if (frame.messageId != 2 || env.requireIdentity().version() != 10) {
                        throw new AssertionError("Expected Changes pull messageId=2 protoVer=10");
                    }
                }

                // Watch responds with a legacy objectType=2 (QuantitySamples) batch containing a 78 bpm Heart Rate sample
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                UUID hrUuid = UUID.randomUUID();
                byte[] hrCollection = encodeQuantityInCollection(hrUuid, 5L, nowRef - 300, nowRef - 295, 1.30); // 78 bpm
                byte[] legacyQtyChange = concat(
                        encodeVarintField(1, 2L), // legacy objectType=2 (QuantitySamples)
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 10L),
                        encodeBytesField(4, hrCollection),
                        encodeVarintField(8, 1L));
                byte[] changeSet = concat(
                        encodeBytesField(1, legacyQtyChange),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] changesRespPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, 10L),
                        encodeBytesField(3, uuidBytes(restoreIdentity.persistent())),
                        encodeBytesField(4, uuidBytes(restoreIdentity.health())),
                        encodeBytesField(7, changeSet));
                byte[] changesRespEnc = watchId.encryptClassA(changesRespPlain, localClassAKey, rng);
                byte[] changesEventFrame;
                try (var ev = new HealthDataEventCodec.Event(
                        pairUuid, epoch, UUID.randomUUID(), changesOut.health.message(), 4, 0,
                        watchId.publicClassA(), changesRespEnc)) {
                    changesEventFrame = HealthDataEventCodec.encode(ev);
                }
                controller.handleLine(HealthDataEventCodec.PREFIX
                        + BridgeBase64.encodeToString(changesEventFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                String snapJson = Files.readString(root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(snapJson, "\"build\":\"16U569\"");
                assertContains(snapJson, "\"product\":\"Watch3,4\"");
                assertContains(snapJson, "\"restorePhase\":\"REMOTE_FINISHED\"");
                assertContains(snapJson, "\"quantitySamples\":1");
                assertContains(snapJson, "\"heartRate\":{\"tsMs\":");
                assertContains(snapJson, ",\"v\":78}");
                assertContains(snapJson, "\"HKQuantityTypeIdentifierHeartRate\":{\"value\":78.00,\"unit\":\"bpm\",\"timestampMs\":");
                assertNotContains(snapJson, hrUuid.toString());
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static void verifyRestoreDeadlineExpiryAndManualRetry() throws Exception {
        Path root = Files.createTempDirectory("watch-health-restore-expiry-");
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng)) {
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, rng);
            byte[] localBundle = idStore.idsPublicBundle();
            String localIdsUuid = IdsMessageProtectionIdentity.publicBundleIdentifier(localBundle);
            UUID peerIdsUuid = UUID.randomUUID();
            UUID nrUuid = UUID.randomUUID();
            UUID epoch = UUID.randomUUID();
            byte[] localAddr = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
            byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
            byte[] ltk = new byte[16], irk = new byte[16], csrk = new byte[16], genUuid = new byte[16];
            rng.nextBytes(ltk);
            rng.nextBytes(irk);
            rng.nextBytes(csrk);
            rng.nextBytes(genUuid);
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, localAddr, 1, peerAddr, 1, peerAddr, ltk, irk, csrk, 16);
            byte[] ext = LegacyIdsPeerKeysCodec.encode(
                    watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid.toString());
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
                    nrUuid.toString(),
                    localIdsUuid,
                    ext);
            PairingSessionRecord rec = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.IDS_BT_LINK,
                    "Watch3,4",
                    "16U569",
                    ext);
            UUID pairUuid = UUID.fromString(OperationalSessionPolicy.pairingId(rec));
            try {
                secrets.store("pairing.sealed", rec.serialize());
            } finally {
                base.destroy();
                rec.destroy();
                Arrays.fill(ltk, (byte) 0);
                Arrays.fill(irk, (byte) 0);
                Arrays.fill(csrk, (byte) 0);
                Arrays.fill(bond, (byte) 0);
                Arrays.fill(ext, (byte) 0);
            }

            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                controller.setRestoreTimeoutMsForTest(120L);
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, watchId.publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                byte[] regFrame = HealthRegistryObservationCodec.encode(new HealthRegistryObservationCodec.Observation(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, "Watch3,4", "16U569", null));

                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.handleLine(HealthRegistryObservationCodec.PREFIX
                        + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                // 1. First Restore queued
                UUID firstRestoreMsg = null;
                ProtocolHost.OutboundAppMessage polled;
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) firstRestoreMsg = polled.health.message();
                }
                if (firstRestoreMsg == null) {
                    throw new AssertionError("Initial Restore must be queued");
                }

                // 2. Immediate manual Sync BEFORE deadline must NOT send duplicate Restore
                controller.triggerPull();
                controller.awaitIdleForTest();
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) {
                        throw new AssertionError("Manual Sync before deadline must NOT duplicate pending Restore");
                    }
                }

                // 3. Wait past the 120ms test deadline so the scheduled expiry fires -> restorePhase == EXPIRED
                long waitStart = System.nanoTime();
                String expiredSnap = "";
                while ((System.nanoTime() - waitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    expiredSnap = Files.readString(root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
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
                UUID retryRestoreMsg = null;
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) retryRestoreMsg = polled.health.message();
                }
                if (retryRestoreMsg == null) {
                    throw new AssertionError("Manual Sync after Restore expiry must queue a retry Restore");
                }
                if (retryRestoreMsg.equals(firstRestoreMsg)) {
                    throw new AssertionError("Retry Restore must use a fresh message UUID");
                }
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static void verifyCacheFormatV1BackwardCompatibility(Path root, String pairId,
                                                               UUID workoutUuid, double nowRef) throws Exception {
        Path v1File = root.resolve("health/sample-cache-v1.bin");
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(baos)) {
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
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(body);
        byte[] full = Arrays.copyOf(body, body.length + hash.length);
        System.arraycopy(hash, 0, full, body.length, hash.length);
        Files.write(v1File, full);

        HealthDesktopSampleCache.State loaded = HealthDesktopSampleCache.load(v1File, pairId);
        if (loaded == null || loaded.workouts().size() != 1) {
            throw new AssertionError("FORMAT_VERSION=1 cache must load seamlessly");
        }
        var w = loaded.workouts().get(0);
        if (!"Running".equals(w.activityLabel())
                || w.totalSwimmingStrokeCount() != null
                || w.totalFlightsClimbed() != null) {
            throw new AssertionError("v1 cached workout must default swimmingStrokes & flightsClimbed to null");
        }
    }

    private static void writeUtf(java.io.DataOutputStream out, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void verifySpeculativeAnchorGuardAndTransportDownDisconnect() throws Exception {
        Path root = Files.createTempDirectory("watch-health-phase1-");
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng)) {
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, rng);
            byte[] localBundle = idStore.idsPublicBundle();
            String localIdsUuid = IdsMessageProtectionIdentity.publicBundleIdentifier(localBundle);
            byte[] localClassAKey = IdsMessageProtectionIdentity.parsePublicBundle(localBundle).get("A");
            UUID peerIdsUuid = UUID.randomUUID();
            UUID nrUuid = UUID.randomUUID();
            UUID epoch = UUID.randomUUID();
            byte[] localAddr = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
            byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
            byte[] ltk = new byte[16], irk = new byte[16], csrk = new byte[16], genUuid = new byte[16];
            rng.nextBytes(ltk); rng.nextBytes(irk); rng.nextBytes(csrk); rng.nextBytes(genUuid);
            byte[] bond = BluetoothBondSecretRecord.encode(1, localAddr, 1, peerAddr, 1, peerAddr, ltk, irk, csrk, 16);
            byte[] ext = LegacyIdsPeerKeysCodec.encode(
                    watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid.toString());
            PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                    genUuid, PairingStrategyId.SEQUENTIAL_S2, IdsLinkKind.IDS_BT_LINK, bond, true, 0, new byte[8],
                    "Apple Watch", "16U569", "Watch3,4", UUID.randomUUID().toString(), nrUuid.toString(), localIdsUuid, ext);
            PairingSessionRecord rec = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED, IdsLinkKind.IDS_BT_LINK, "Watch3,4", "16U569", ext);
            UUID pairUuid = UUID.fromString(OperationalSessionPolicy.pairingId(rec));
            try {
                secrets.store("pairing.sealed", rec.serialize());
            } finally {
                base.destroy(); rec.destroy();
            }

            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(root, secrets, idStore, outbound, stop)) {
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, watchId.publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                byte[] regFrame = HealthRegistryObservationCodec.encode(new HealthRegistryObservationCodec.Observation(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, "Watch3,4", "16U569", null));
                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.handleLine(HealthRegistryObservationCodec.PREFIX
                        + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                // Pull Restore outbound to learn persistent/health UUIDs while Restore is still PREPARED
                ProtocolHost.OutboundAppMessage restoreOut = null;
                ProtocolHost.OutboundAppMessage polled;
                while ((polled = outbound.poll()) != null) {
                    if (polled.health != null) restoreOut = polled;
                }
                if (restoreOut == null) throw new AssertionError("Expected initial Restore request");
                byte[] restorePlain = watchId.decryptClassA(restoreOut.payload, localClassAKey);
                NativeHealthSyncCodec.Identity restoreIdentity;
                try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
                     var env = frame.envelope()) {
                    restoreIdentity = env.requireIdentity();
                }

                // 1. Send speculative frame (messageId=7) carrying a change WITHOUT bool(6) speculative flag -> anchors MUST NOT advance!
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] hrCollection = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 100, nowRef - 95, 1.25);
                byte[] changeWithoutSpecFlag = concat(
                        encodeVarintField(1, 2L), // QuantitySamples (entity 4)
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 777L),
                        encodeBytesField(4, hrCollection),
                        encodeVarintField(8, 1L));
                byte[] changeSet = concat(
                        encodeBytesField(1, changeWithoutSpecFlag),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] specPlain = concat(
                        new byte[]{7, 0, 2}, // messageId = 7 (speculative push, non-response 3-byte header)
                        encodeVarintField(2, 10L),
                        encodeBytesField(3, uuidBytes(restoreIdentity.persistent())),
                        encodeBytesField(4, uuidBytes(restoreIdentity.health())),
                        encodeBytesField(7, changeSet));
                byte[] specEnc = watchId.encryptClassA(specPlain, localClassAKey, rng);
                byte[] specEventFrame;
                try (var ev = new HealthDataEventCodec.Event(
                        pairUuid, epoch, UUID.randomUUID(), null, 4, 0,
                        watchId.publicClassA(), specEnc)) {
                    specEventFrame = HealthDataEventCodec.encode(ev);
                }
                controller.handleLine(HealthDataEventCodec.PREFIX
                        + BridgeBase64.encodeToString(specEventFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                String afterSpecJson = Files.readString(root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(afterSpecJson, "\"quantitySamples\":1");
                assertContains(afterSpecJson, ",\"v\":75}");
                var anchorStore = new HealthSyncAnchorStore(root.resolve("health/sync-anchors"));
                if (!anchorStore.read(pairUuid, UUID.fromString(localIdsUuid), peerIdsUuid).isEmpty()) {
                    throw new AssertionError("Speculative frame (messageId=7) MUST NEVER advance durable anchors");
                }

                // 2. Drop transport while Restore is still PREPARED -> syncStore.disconnected must transition phase to UNKNOWN
                controller.onTransportDown();
                controller.awaitIdleForTest();

                var syncStore = new HealthSyncStateStore(root.resolve("health/sync-state"));
                var stored = syncStore.read(pairUuid, UUID.fromString(localIdsUuid), peerIdsUuid);
                if (stored == null || stored.phase() != HealthSyncStateStore.Phase.UNKNOWN) {
                    throw new AssertionError("onTransportDown must transition pending Restore to UNKNOWN, got "
                            + (stored == null ? "null" : stored.phase()));
                }
                String snapJson = Files.readString(root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(snapJson, "\"restorePhase\":\"UNKNOWN\"");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static void verifyTransportDownWithNullEpochAndMissingPairing() throws Exception {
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
            try (var paths = Files.walk(rootNull)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }

        // Case B: active epoch present, then pairing.sealed deleted before onTransportDown()
        Path rootMissing = Files.createTempDirectory("watch-health-down-missing-pair-");
        SecureRandom rng = new SecureRandom();
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng)) {
            LinuxSecretStore secrets = new LinuxSecretStore(rootMissing.resolve("identity"));
            LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, rng);
            byte[] localBundle = idStore.idsPublicBundle();
            String localIdsUuid = IdsMessageProtectionIdentity.publicBundleIdentifier(localBundle);
            UUID peerIdsUuid = UUID.randomUUID();
            UUID nrUuid = UUID.randomUUID();
            UUID epoch = UUID.randomUUID();
            byte[] localAddr = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
            byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
            byte[] ltk = new byte[16], irk = new byte[16], csrk = new byte[16], genUuid = new byte[16];
            rng.nextBytes(ltk); rng.nextBytes(irk); rng.nextBytes(csrk); rng.nextBytes(genUuid);
            byte[] bond = BluetoothBondSecretRecord.encode(1, localAddr, 1, peerAddr, 1, peerAddr, ltk, irk, csrk, 16);
            byte[] ext = LegacyIdsPeerKeysCodec.encode(
                    watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid.toString());
            PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                    genUuid, PairingStrategyId.SEQUENTIAL_S2, IdsLinkKind.IDS_BT_LINK, bond, true, 0, new byte[8],
                    "Apple Watch", "16U569", "Watch3,4", UUID.randomUUID().toString(), nrUuid.toString(), localIdsUuid, ext);
            PairingSessionRecord rec = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED, IdsLinkKind.IDS_BT_LINK, "Watch3,4", "16U569", ext);
            UUID pairUuid = UUID.fromString(OperationalSessionPolicy.pairingId(rec));
            try {
                secrets.store("pairing.sealed", rec.serialize());
            } finally {
                base.destroy(); rec.destroy();
            }

            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(rootMissing, secrets, idStore, outbound, stop)) {
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        pairUuid, epoch, UUID.fromString(localIdsUuid), peerIdsUuid, watchId.publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();

                // Delete pairing.sealed so readContext() fails inside onTransportDown()
                Files.deleteIfExists(rootMissing.resolve("identity/pairing.sealed"));
                controller.onTransportDown();
                controller.awaitIdleForTest();
            }
            String snapJson = Files.readString(rootMissing.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
            assertContains(snapJson, "\"lastEvent\":\"TRANSPORT_DOWN\"");
            assertContains(snapJson, "\"live\":false");
        } finally {
            try (var paths = Files.walk(rootMissing)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private record PairedTestFixture(
            Path root,
            SecureRandom rng,
            IdsMessageProtectionIdentity watchId,
            LinuxSecretStore secrets,
            LinuxIdentityStore idStore,
            byte[] localClassAKey,
            UUID pairUuid,
            UUID localIdsUuid,
            UUID peerIdsUuid,
            UUID epoch) implements AutoCloseable {
        @Override public void close() throws Exception {
            watchId.close();
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static PairedTestFixture createPairedFixture(String prefix) throws Exception {
        Path root = Files.createTempDirectory(prefix);
        SecureRandom rng = new SecureRandom();
        IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng);
        LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));
        LinuxIdentityStore idStore = new LinuxIdentityStore(secrets, rng);
        byte[] localBundle = idStore.idsPublicBundle();
        String localIdsUuidStr = IdsMessageProtectionIdentity.publicBundleIdentifier(localBundle);
        byte[] localClassAKey = IdsMessageProtectionIdentity.parsePublicBundle(localBundle).get("A");
        UUID peerIdsUuid = UUID.randomUUID();
        UUID nrUuid = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        byte[] localAddr = new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC1};
        byte[] peerAddr = new byte[]{0x12, 0x23, 0x34, 0x45, 0x56, (byte) 0xC9};
        byte[] ltk = new byte[16], irk = new byte[16], csrk = new byte[16], genUuid = new byte[16];
        rng.nextBytes(ltk); rng.nextBytes(irk); rng.nextBytes(csrk); rng.nextBytes(genUuid);
        byte[] bond = BluetoothBondSecretRecord.encode(1, localAddr, 1, peerAddr, 1, peerAddr, ltk, irk, csrk, 16);
        byte[] ext = LegacyIdsPeerKeysCodec.encode(
                watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid.toString());
        PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                genUuid, PairingStrategyId.SEQUENTIAL_S2, IdsLinkKind.IDS_BT_LINK, bond, true, 0, new byte[8],
                "Apple Watch", "23S620", "Watch7,5", UUID.randomUUID().toString(), nrUuid.toString(), localIdsUuidStr, ext);
        PairingSessionRecord rec = base.withLegacyProgress(
                PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED, IdsLinkKind.IDS_BT_LINK, "Watch7,5", "23S620", ext);
        UUID pairUuid = UUID.fromString(OperationalSessionPolicy.pairingId(rec));
        try {
            secrets.store("pairing.sealed", rec.serialize());
        } finally {
            base.destroy(); rec.destroy();
            Arrays.fill(ltk, (byte) 0); Arrays.fill(irk, (byte) 0); Arrays.fill(csrk, (byte) 0);
            Arrays.fill(bond, (byte) 0); Arrays.fill(ext, (byte) 0);
        }
        return new PairedTestFixture(
                root, rng, watchId, secrets, idStore, localClassAKey,
                pairUuid, UUID.fromString(localIdsUuidStr), peerIdsUuid, epoch);
    }

    private static NativeHealthSyncCodec.Identity bindAndCompleteRestore(
            PairedTestFixture fx,
            LinuxHealthController controller,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) throws Exception {
        byte[] peerFrame;
        try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                fx.pairUuid, fx.epoch, fx.localIdsUuid, fx.peerIdsUuid, fx.watchId.publicClassA())) {
            peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
        }
        byte[] regFrame = HealthRegistryObservationCodec.encode(new HealthRegistryObservationCodec.Observation(
                fx.pairUuid, fx.epoch, fx.localIdsUuid, fx.peerIdsUuid, "Watch7,5", "23S620", null));
        controller.handleLine(HealthPeerIdentityCodec.PREFIX
                + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
        controller.handleLine(HealthRegistryObservationCodec.PREFIX
                + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP));
        controller.awaitIdleForTest();

        ProtocolHost.OutboundAppMessage restoreOut = drainLastHealthOutbound(outbound);
        if (restoreOut == null) throw new AssertionError("Expected initial Restore outbound message");
        byte[] restorePlain = fx.watchId.decryptClassA(restoreOut.payload, fx.localClassAKey);
        NativeHealthSyncCodec.Identity identity;
        UUID restoreSessionId;
        try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
             var env = frame.envelope();
             var restore = env.restore()) {
            identity = env.requireIdentity();
            restoreSessionId = NativeHealthRestoreCodec.requireHeader(restore).identifier();
        }
        byte[] restoreRespNode = concat(
                encodeBytesField(1, uuidBytes(restoreSessionId)),
                encodeVarintField(2, 1L),
                encodeVarintField(3, 2L));
        byte[] restoreRespPlain = concat(
                new byte[]{1, 0},
                encodeVarintField(2, identity.version()),
                encodeBytesField(3, uuidBytes(identity.persistent())),
                encodeBytesField(4, uuidBytes(identity.health())),
                encodeBytesField(9, restoreRespNode));
        deliverWatchHealthFrame(fx, controller, restoreOut.health.message(), restoreRespPlain);
        return identity;
    }

    private static void deliverWatchHealthFrame(
            PairedTestFixture fx,
            LinuxHealthController controller,
            UUID responseTo,
            byte[] plaintext) throws Exception {
        deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, fx.epoch, responseTo, plaintext);
    }

    private static void deliverWatchHealthFrameWithContext(
            PairedTestFixture fx,
            LinuxHealthController controller,
            UUID pairUuid,
            UUID epoch,
            UUID responseTo,
            byte[] plaintext) throws Exception {
        byte[] enc = fx.watchId.encryptClassA(plaintext, fx.localClassAKey, fx.rng);
        byte[] eventFrame;
        try (var ev = new HealthDataEventCodec.Event(
                pairUuid, epoch, UUID.randomUUID(), responseTo, 4, 0,
                fx.watchId.publicClassA(), enc)) {
            eventFrame = HealthDataEventCodec.encode(ev);
        }
        controller.handleLine(HealthDataEventCodec.PREFIX
                + BridgeBase64.encodeToString(eventFrame, BridgeBase64.NO_WRAP));
        controller.awaitIdleForTest();
    }

    private static ProtocolHost.OutboundAppMessage drainLastHealthOutbound(
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        ProtocolHost.OutboundAppMessage last = null;
        ProtocolHost.OutboundAppMessage polled;
        while ((polled = outbound.poll()) != null) {
            if (polled.health != null) last = polled;
        }
        return last;
    }

    private static void verifyHistoryBackfillFlow() throws Exception {
        try (var fx = createPairedFixture("watch-health-backfill-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                controller.setHistoryContinuationDelayMsForTest(30L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);

                // Initial Changes pull after Restore finishes
                ProtocolHost.OutboundAppMessage initialChanges = drainLastHealthOutbound(outbound);
                if (initialChanges == null) throw new AssertionError("Expected initial Changes pull");

                // Backfill with empty live anchors falls back cleanly without entering PENDING
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String fallbackSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(fallbackSnap, "\"healthHistoryStatus\":\"IDLE\"");
                drainLastHealthOutbound(outbound);

                // Seed live anchors to {4: 100} by delivering a live Changes response
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] liveCollection = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 300, nowRef - 295, 1.20); // 72 bpm
                byte[] liveChange = concat(
                        encodeVarintField(1, 2L), // Quantity -> entity 4
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 100L),
                        encodeBytesField(4, liveCollection),
                        encodeVarintField(8, 1L));
                byte[] liveChangeSet = concat(
                        encodeBytesField(1, liveChange),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] liveRespPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(7, liveChangeSet));
                deliverWatchHealthFrame(fx, controller, initialChanges.health.message(), liveRespPlain);
                drainLastHealthOutbound(outbound);

                var anchorStore = new HealthSyncAnchorStore(fx.root.resolve("health/sync-anchors"));
                var liveBefore = anchorStore.read(fx.pairUuid, fx.localIdsUuid, fx.peerIdsUuid);
                if (!java.util.Map.of(4L, 100L).equals(liveBefore)) {
                    throw new AssertionError("Expected live anchors {4=100}, got " + liveBefore);
                }

                // Trigger History Backfill -> PENDING and queues history Changes pull with anchor 0
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String pendingSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(pendingSnap, "\"healthHistoryStatus\":\"PENDING\"");

                ProtocolHost.OutboundAppMessage histOut = drainLastHealthOutbound(outbound);
                if (histOut == null) throw new AssertionError("Expected history backfill Changes pull");
                byte[] histReqPlain = fx.watchId.decryptClassA(histOut.payload, fx.localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(histReqPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    if (frame.messageId != 2 || Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_DEFAULT).equals(frame.priority) == false) {
                        throw new AssertionError("Expected msgId=2 PRIORITY_DEFAULT history pull");
                    }
                    if (status == null || status.children(2).size() != 1 || !Long.valueOf(0L).equals(status.children(2).get(0).int64(2))) {
                        throw new AssertionError("Expected history anchor reset to 0");
                    }
                }

                // Deliver partial history batch (0..50 for entity 4 + extra entity 5 with anchor 999 to verify live anchor isolation!)
                byte[] histQtyCol = encodeQuantityInCollection(UUID.randomUUID(), 7L, nowRef - 86400, nowRef - 86300, 1200.0);
                byte[] histChange4 = concat(
                        encodeVarintField(1, 2L),
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 50L),
                        encodeBytesField(4, histQtyCol),
                        encodeVarintField(8, 1L));
                byte[] histChange5 = concat(
                        encodeVarintField(1, 3L), // Workout -> entity 5
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 999L),
                        encodeVarintField(8, 1L));
                byte[] histChangeSet = concat(
                        encodeBytesField(1, histChange4),
                        encodeBytesField(1, histChange5),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] histBatchPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(7, histChangeSet));
                deliverWatchHealthFrame(fx, controller, histOut.health.message(), histBatchPlain);

                // Live anchors MUST remain untouched ({4=100}, NO entity 5 leak)!
                var liveDuring = anchorStore.read(fx.pairUuid, fx.localIdsUuid, fx.peerIdsUuid);
                if (!java.util.Map.of(4L, 100L).equals(liveDuring)) {
                    throw new AssertionError("History backfill MUST NOT corrupt live anchors; got " + liveDuring);
                }

                // Wait for history continuation pull (anchor 50, STATUS_CONTINUE)
                ProtocolHost.OutboundAppMessage histContOut = null;
                long waitStart = System.nanoTime();
                while ((System.nanoTime() - waitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    histContOut = drainLastHealthOutbound(outbound);
                    if (histContOut != null) break;
                    Thread.sleep(15L);
                }
                if (histContOut == null) throw new AssertionError("Expected history continuation pull");
                byte[] contReqPlain = fx.watchId.decryptClassA(histContOut.payload, fx.localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(contReqPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    if (status == null || !Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CONTINUE).equals(status.int32(1))
                            || !Long.valueOf(50L).equals(status.children(2).get(0).int64(2))) {
                        throw new AssertionError("Expected STATUS_CONTINUE at history anchor 50");
                    }
                }

                // Watch answers STATUS_ONLY -> history backfill completes -> COMPLETE in health-latest.json!
                byte[] statusOnlyNode = encodeVarintField(1, 2L);
                byte[] statusOnlyPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(8, statusOnlyNode));
                deliverWatchHealthFrame(fx, controller, histContOut.health.message(), statusOnlyPlain);

                String completeSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(completeSnap, "\"healthHistoryStatus\":\"COMPLETE\"");
                assertNotContains(completeSnap, "\"healthSyncCompletedAtMs\":0");
                var liveAfter = anchorStore.read(fx.pairUuid, fx.localIdsUuid, fx.peerIdsUuid);
                if (!java.util.Map.of(4L, 100L).equals(liveAfter)) {
                    throw new AssertionError("Live anchors changed after backfill completion: " + liveAfter);
                }
            }
        }
    }

    private static void verifyLiveHeartRateMode() throws Exception {
        try (var fx = createPairedFixture("watch-health-live-hr-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                controller.setLiveHeartRateTimingsForTest(80L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Start Live HR via ProtocolHost -> immediate urgent Changes pull + liveHeartRateActive=true
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();

                ProtocolHost.OutboundAppMessage urgentOut = drainLastHealthOutbound(outbound);
                if (urgentOut == null) throw new AssertionError("startLiveHeartRate must queue urgent Changes pull");
                byte[] urgentPlain = fx.watchId.decryptClassA(urgentOut.payload, fx.localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(urgentPlain, false)) {
                    if (frame.messageId != 2
                            || !Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_URGENT).equals(frame.priority)) {
                        throw new AssertionError("Expected msgId=2 PRIORITY_URGENT, got id=" + frame.messageId + " prio=" + frame.priority);
                    }
                }
                String activeSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(activeSnap, "\"liveHeartRateActive\":true");

                // Deliver speculative msgId=7 HR (89 bpm) -> updates liveHeartRateBpm & speculative=true WITHOUT advancing anchors
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] specHrCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 10, nowRef - 5, 89.0 / 60.0);
                byte[] specChange = concat(
                        encodeVarintField(1, 2L),
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 55L),
                        encodeBytesField(4, specHrCol),
                        encodeVarintField(8, 1L));
                byte[] specChangeSet = concat(
                        encodeBytesField(1, specChange),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] specPlain = concat(
                        new byte[]{7, 0, 2},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(7, specChangeSet));
                deliverWatchHealthFrame(fx, controller, null, specPlain);

                String specSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(specSnap, "\"liveHeartRateActive\":true");
                assertContains(specSnap, "\"liveHeartRateBpm\":89");
                assertContains(specSnap, "\"liveHeartRateSpeculative\":true");
                assertNotContains(specSnap, "\"liveHeartRateTimestampMs\":null");
                assertNotContains(specSnap, "\"liveHeartRateReceivedAtMs\":null");
                var anchorStore = new HealthSyncAnchorStore(fx.root.resolve("health/sync-anchors"));
                if (!anchorStore.read(fx.pairUuid, fx.localIdsUuid, fx.peerIdsUuid).isEmpty()) {
                    throw new AssertionError("Speculative msgId=7 MUST NOT advance live anchors");
                }

                // Deliver regular msgId=2 fresher HR (94 bpm) -> updates liveHeartRateBpm=94 & speculative=false
                byte[] regHrCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 3, nowRef - 1, 94.0 / 60.0);
                byte[] regChange = concat(
                        encodeVarintField(1, 2L),
                        encodeVarintField(2, 0L),
                        encodeVarintField(3, 60L),
                        encodeBytesField(4, regHrCol),
                        encodeVarintField(8, 1L));
                byte[] regChangeSet = concat(
                        encodeBytesField(1, regChange),
                        encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                        encodeVarintField(5, 2L));
                byte[] regPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(7, regChangeSet));
                deliverWatchHealthFrame(fx, controller, urgentOut.health.message(), regPlain);

                String regSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(regSnap, "\"liveHeartRateBpm\":94");
                assertContains(regSnap, "\"liveHeartRateSpeculative\":false");

                // While liveHeartRateActive=true, history backfill marks PENDING and yields without sending a history pull
                drainLastHealthOutbound(outbound);
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                String yieldingSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(yieldingSnap, "\"healthHistoryStatus\":\"PENDING\"");
                ProtocolHost.OutboundAppMessage maybeHist;
                while ((maybeHist = outbound.poll()) != null) {
                    if (maybeHist.health != null) {
                        byte[] p = fx.watchId.decryptClassA(maybeHist.payload, fx.localClassAKey);
                        try (var f = NativeHealthSyncCodec.decodePlaintext(p, false)) {
                            if (Integer.valueOf(NativeHealthInitialChangesCodec.PRIORITY_DEFAULT).equals(f.priority)) {
                                throw new AssertionError("History backfill must yield while liveHeartRateActive=true");
                            }
                        }
                    }
                }

                // Stop Live HR -> liveHeartRateActive=false
                ProtocolHost.triggerStopLiveHeartRate();
                controller.awaitIdleForTest();
                String stoppedSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(stoppedSnap, "\"liveHeartRateActive\":false");

                // Verify live HR auto-stops cleanly when max duration window expires
                controller.setLiveHeartRateTimingsForTest(30L, 90L);
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                long expWaitStart = System.nanoTime();
                String expiredLiveSnap = "";
                while ((System.nanoTime() - expWaitStart) < 2_000_000_000L) {
                    controller.awaitIdleForTest();
                    expiredLiveSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                    if (expiredLiveSnap.contains("\"liveHeartRateActive\":false")) break;
                    Thread.sleep(20L);
                }
                assertContains(expiredLiveSnap, "\"liveHeartRateActive\":false");

                // Restart Live HR then drop transport -> resets live HR cleanly
                controller.setLiveHeartRateTimingsForTest(80L, 60_000L);
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                controller.onTransportDown();
                controller.awaitIdleForTest();
                String downSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(downSnap, "\"liveHeartRateActive\":false");
                assertContains(downSnap, "\"liveHeartRateBpm\":null");
                assertContains(downSnap, "\"liveHeartRateTimestampMs\":null");
                assertContains(downSnap, "\"liveHeartRateReceivedAtMs\":null");
                assertContains(downSnap, "\"liveHeartRateSpeculative\":false");
                assertContains(downSnap, "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void verifyRemoteWatchWorkoutWakeup() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Trigger remote Watch PPG wakeup -> encrypted msgId=8 StartWorkoutApp + status SENT
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();

                String sentSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(sentSnap, "\"watchWorkoutTriggerStatus\":\"SENT\"");

                ProtocolHost.OutboundAppMessage wakeupOut = drainLastHealthOutbound(outbound);
                if (wakeupOut == null) throw new AssertionError("Expected StartWorkoutApp msgId=8 outbound frame");
                if (!IdsApplicationRoute.HEALTH_SYNC_SERVICE.equals(wakeupOut.topic)) {
                    throw new AssertionError("Expected HEALTH_SYNC_SERVICE topic, got " + wakeupOut.topic);
                }
                UUID requestId = wakeupOut.health.message();
                byte[] wakeupPlain = fx.watchId.decryptClassA(wakeupOut.payload, fx.localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(wakeupPlain, false)) {
                    if (frame.messageId != NativeHealthStartWorkoutCodec.MESSAGE_ID_START_WORKOUT_APP
                            || frame.response
                            || !Integer.valueOf(NativeHealthStartWorkoutCodec.PRIORITY_DEFAULT).equals(frame.priority)) {
                        throw new AssertionError("Expected msgId=8 non-response prio=1 frame");
                    }
                    String reqText = new String(frame.protobuf(), StandardCharsets.ISO_8859_1);
                    if (!reqText.contains(requestId.toString().toUpperCase(java.util.Locale.ROOT))) {
                        throw new AssertionError("StartWorkoutApp protobuf missing requestIdentifier");
                    }
                }
                assertNotContains(sentSnap, requestId.toString());

                // Watch responds msgId=8 response=true success=true -> watchWorkoutTriggerStatus == STARTED
                byte[] okRespPb = concat(
                        encodeBytesField(1, requestId.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8)),
                        encodeVarintField(2, 1L));
                byte[] okRespPlain = concat(new byte[]{8, 0}, okRespPb);
                deliverWatchHealthFrame(fx, controller, requestId, okRespPlain);

                String startedSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(startedSnap, "\"watchWorkoutTriggerStatus\":\"STARTED\"");
                assertNotContains(startedSnap, requestId.toString());

                // Watch error response -> watchWorkoutTriggerStatus == FAILED:550
                byte[] errSub = concat(
                        encodeBytesField(1, "com.apple.healthkit".getBytes(StandardCharsets.UTF_8)),
                        encodeVarintField(2, 550L));
                byte[] errRespPb = concat(
                        encodeBytesField(1, requestId.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8)),
                        encodeVarintField(2, 0L),
                        encodeBytesField(3, errSub));
                byte[] errRespPlain = concat(new byte[]{8, 0}, errRespPb);
                deliverWatchHealthFrame(fx, controller, requestId, errRespPlain);

                String failedSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(failedSnap, "\"watchWorkoutTriggerStatus\":\"FAILED:550\"");

                // Transport down resets status cleanly back to IDLE
                controller.onTransportDown();
                controller.awaitIdleForTest();
                String downSnap = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(downSnap, "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void verifyFutureAndNonPositiveHeartRateRejected() throws Exception {
        try (var fx = createPairedFixture("watch-health-hr-bounds-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                controller.setLiveHeartRateTimingsForTest(60_000L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                ProtocolHost.OutboundAppMessage changesOut = drainLastHealthOutbound(outbound);
                if (changesOut == null) throw new AssertionError("Expected initial Changes pull");
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage liveOut = drainLastHealthOutbound(outbound);
                UUID replyTo = liveOut != null ? liveOut.health.message() : changesOut.health.message();

                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                Path snapPath = fx.root.resolve("health/health-latest.json");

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
                byte[] validDatum = concat(encodeDoubleField(1, nowRef - 30.0), encodeDoubleField(2, 76.0 / 60.0));
                byte[] futureDatum = concat(encodeDoubleField(1, nowRef + 600.0), encodeDoubleField(2, 165.0 / 60.0));
                byte[] seriesQty = concat(
                        encodeBytesField(1, seriesSample),
                        encodeBytesField(12, validDatum),
                        encodeBytesField(12, futureDatum));
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 30L, encodeBytesField(4, seriesQty)));
                String afterSeries = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterSeries, "\"liveHeartRateBpm\":76");
                assertNotContains(afterSeries, "\"liveHeartRateBpm\":165");
                assertNotContains(afterSeries, "\"liveHeartRateTimestampMs\":null");

                // 4. Subsequent valid HR sample updates cleanly (never frozen by earlier future samples)
                byte[] validCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef - 10.0, nowRef - 5.0, 84.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 40L, validCol));
                String afterValid = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterValid, "\"liveHeartRateBpm\":84");

                // 5. Future sample arriving AFTER a valid sample must not overwrite or freeze subsequent valid HR
                byte[] futureAfterCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef + 595.0, nowRef + 600.0, 155.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 50L, futureAfterCol));
                String stillValid = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(stillValid, "\"liveHeartRateBpm\":84");

                byte[] newerValidCol = encodeQuantityInCollection(
                        UUID.randomUUID(), 5L, nowRef - 3.0, nowRef - 1.0, 88.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, replyTo, encodeChangesResponse(identity, 60L, newerValidCol));
                String afterNewerValid = Files.readString(snapPath, StandardCharsets.UTF_8);
                assertContains(afterNewerValid, "\"liveHeartRateBpm\":88");
            }
        }
    }

    private static void verifyWorkoutWakeupCorrelationAndEpochPairGuards() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-guard-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage wakeupOut = drainLastHealthOutbound(outbound);
                if (wakeupOut == null) throw new AssertionError("Expected StartWorkoutApp msgId=8 outbound frame");
                UUID requestId = wakeupOut.health.message();
                Path snapPath = fx.root.resolve("health/health-latest.json");
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                byte[] matchingOkResp = concat(
                        new byte[]{8, 0},
                        encodeBytesField(1, requestId.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8)),
                        encodeVarintField(2, 1L));

                // 1. Wrong responseTo must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, fx.epoch, UUID.randomUUID(), matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 2. Matching responseTo but wrong protobuf requestIdentifier must be ignored
                byte[] wrongPbReqIdResp = concat(
                        new byte[]{8, 0},
                        encodeBytesField(1, UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8)),
                        encodeVarintField(2, 1L));
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, fx.epoch, requestId, wrongPbReqIdResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 3. Wrong epoch must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, UUID.randomUUID(), requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 4. Wrong pair UUID must be ignored
                deliverWatchHealthFrameWithContext(fx, controller, UUID.randomUUID(), fx.epoch, requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"SENT\"");

                // 5. Valid correlated same-epoch response transitions SENT -> STARTED
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, fx.epoch, requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"STARTED\"");

                // 6. Post-disconnect stale msgId=8 response must be ignored and leave status IDLE
                controller.onTransportDown();
                controller.awaitIdleForTest();
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"IDLE\"");
                deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid, fx.epoch, requestId, matchingOkResp);
                assertContains(Files.readString(snapPath, StandardCharsets.UTF_8), "\"watchWorkoutTriggerStatus\":\"IDLE\"");
            }
        }
    }

    private static void verifyWorkoutWakeupRateLimit() throws Exception {
        try (var fx = createPairedFixture("watch-health-wakeup-ratelimit-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
            var stop = new AtomicBoolean(false);
            try (var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop)) {
                bindAndCompleteRestore(fx, controller, outbound);
                drainLastHealthOutbound(outbound);

                // Rapid back-to-back triggers within default 5s cooldown must queue only 1 msgId=8 request
                ProtocolHost.triggerHeartRateMeasurement();
                ProtocolHost.triggerHeartRateMeasurement();
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();

                List<ProtocolHost.OutboundAppMessage> firstBurst = drainAllHealthOutbound(outbound);
                if (firstBurst.size() != 1) {
                    throw new AssertionError("Expected exactly 1 msgId=8 frame during cooldown, got " + firstBurst.size());
                }
                UUID firstId = firstBurst.get(0).health.message();

                // After cooldown elapses, a subsequent trigger queues cleanly with a new requestId
                controller.setWorkoutWakeupGapMsForTest(40L);
                Thread.sleep(60L);
                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                List<ProtocolHost.OutboundAppMessage> afterCooldown = drainAllHealthOutbound(outbound);
                if (afterCooldown.size() != 1 || firstId.equals(afterCooldown.get(0).health.message())) {
                    throw new AssertionError("Expected 1 fresh msgId=8 frame after cooldown elapsed");
                }

                // onTransportDown resets cooldown so reconnecting immediately permits a new wakeup
                controller.setWorkoutWakeupGapMsForTest(60_000L);
                controller.onTransportDown();
                controller.awaitIdleForTest();
                UUID newEpoch = UUID.randomUUID();
                byte[] peerFrame;
                try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                        fx.pairUuid, newEpoch, fx.localIdsUuid, fx.peerIdsUuid, fx.watchId.publicClassA())) {
                    peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
                }
                controller.handleLine(HealthPeerIdentityCodec.PREFIX
                        + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP));
                controller.awaitIdleForTest();
                drainAllHealthOutbound(outbound);

                ProtocolHost.triggerHeartRateMeasurement();
                controller.awaitIdleForTest();
                List<ProtocolHost.OutboundAppMessage> afterReconnect = drainAllHealthOutbound(outbound);
                if (afterReconnect.size() != 1) {
                    throw new AssertionError("Expected cooldown reset after onTransportDown, got " + afterReconnect.size());
                }
            }
        }
    }

    private static void verifyHistoryStatusOnlyPreservesLiveContinuationAndShutdownSafety() throws Exception {
        try (var fx = createPairedFixture("watch-health-cont-shutdown-")) {
            var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(32);
            var stop = new AtomicBoolean(false);
            var controller = new LinuxHealthController(fx.root, fx.secrets, fx.idStore, outbound, stop);
            try {
                controller.setLiveHeartRateTimingsForTest(60_000L, 60_000L);
                NativeHealthSyncCodec.Identity identity = bindAndCompleteRestore(fx, controller, outbound);
                ProtocolHost.OutboundAppMessage initialChanges = drainLastHealthOutbound(outbound);
                if (initialChanges == null) throw new AssertionError("Expected initial Changes pull");

                // Seed live anchor {4=100}
                double nowRef = Instant.now().getEpochSecond() - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
                byte[] seedCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 120.0, nowRef - 115.0, 72.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, initialChanges.health.message(), encodeChangesResponse(identity, 100L, seedCol));
                drainAllHealthOutbound(outbound);

                // Start history backfill so histOut is tracked in inFlightHistoryMessages
                ProtocolHost.triggerHealthHistoryBackfill();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage histOut = drainLastHealthOutbound(outbound);
                if (histOut == null) throw new AssertionError("Expected history backfill outbound pull");

                // Start live HR (urgent live pull with continuation hops active; historyEpoch cleared while histOut stays in-flight)
                ProtocolHost.triggerStartLiveHeartRate();
                controller.awaitIdleForTest();
                ProtocolHost.OutboundAppMessage liveOut = drainLastHealthOutbound(outbound);
                if (liveOut == null) throw new AssertionError("Expected live HR urgent Changes pull");

                // Deliver live Changes advancing anchor 100 -> 150 -> schedules live continuationTask (500ms)
                byte[] liveCol = encodeQuantityInCollection(UUID.randomUUID(), 5L, nowRef - 20.0, nowRef - 15.0, 82.0 / 60.0);
                deliverWatchHealthFrame(fx, controller, liveOut.health.message(), encodeChangesResponse(identity, 150L, liveCol));
                drainAllHealthOutbound(outbound);

                // Immediately deliver STATUS_ONLY for the earlier history pull -> must complete history WITHOUT cancelling live continuation
                byte[] statusOnlyPlain = concat(
                        new byte[]{2, 0},
                        encodeVarintField(2, identity.version()),
                        encodeBytesField(3, uuidBytes(identity.persistent())),
                        encodeBytesField(4, uuidBytes(identity.health())),
                        encodeBytesField(8, encodeVarintField(1, 2L)));
                deliverWatchHealthFrame(fx, controller, histOut.health.message(), statusOnlyPlain);
                String afterHistStatus = Files.readString(fx.root.resolve("health/health-latest.json"), StandardCharsets.UTF_8);
                assertContains(afterHistStatus, "\"healthHistoryStatus\":\"COMPLETE\"");

                // Wait for the live continuationTask to fire and verify STATUS_CONTINUE at anchor 150
                ProtocolHost.OutboundAppMessage liveContOut = null;
                long waitStart = System.nanoTime();
                while ((System.nanoTime() - waitStart) < 2_500_000_000L) {
                    controller.awaitIdleForTest();
                    liveContOut = drainLastHealthOutbound(outbound);
                    if (liveContOut != null) break;
                    Thread.sleep(20L);
                }
                if (liveContOut == null) {
                    throw new AssertionError("History STATUS_ONLY must NOT abort active live continuationTask");
                }
                byte[] contPlain = fx.watchId.decryptClassA(liveContOut.payload, fx.localClassAKey);
                try (var frame = NativeHealthSyncCodec.decodePlaintext(contPlain, false);
                     var env = frame.envelope();
                     var status = env.status()) {
                    if (frame.messageId != 2
                            || status == null
                            || !Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CONTINUE).equals(status.int32(1))
                            || status.children(2).isEmpty()
                            || !Long.valueOf(150L).equals(status.children(2).get(0).int64(2))) {
                        throw new AssertionError("Expected live STATUS_CONTINUE continuation at anchor 150");
                    }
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

    private static List<ProtocolHost.OutboundAppMessage> drainAllHealthOutbound(
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        List<ProtocolHost.OutboundAppMessage> list = new java.util.ArrayList<>();
        ProtocolHost.OutboundAppMessage polled;
        while ((polled = outbound.poll()) != null) {
            if (polled.health != null) list.add(polled);
        }
        return list;
    }

    private static byte[] encodeChangesResponse(
            NativeHealthSyncCodec.Identity identity,
            long endAnchor,
            byte[] objectCollection) {
        byte[] change = concat(
                encodeVarintField(1, 2L), // Quantity -> entity 4
                encodeVarintField(2, 0L),
                encodeVarintField(3, endAnchor),
                encodeBytesField(4, objectCollection),
                encodeVarintField(8, 1L));
        byte[] changeSet = concat(
                encodeBytesField(1, change),
                encodeBytesField(2, uuidBytes(UUID.randomUUID())),
                encodeVarintField(5, 2L));
        return concat(
                new byte[]{2, 0},
                encodeVarintField(2, identity.version()),
                encodeBytesField(3, uuidBytes(identity.persistent())),
                encodeBytesField(4, uuidBytes(identity.health())),
                encodeBytesField(7, changeSet));
    }

    private static void assertContains(String haystack, String needle) {
        if (!haystack.contains(needle)) {
            throw new AssertionError("Expected JSON to contain: " + needle);
        }
    }

    private static void assertNotContains(String haystack, String needle) {
        if (haystack.contains(needle)) {
            throw new AssertionError("Expected JSON NOT to contain: " + needle);
        }
    }

    private static byte[] encodeQuantityInCollection(UUID uuid, long code, double startRef, double endRef, double val) {
        byte[] sample = encodeSample(uuid, code, startRef, endRef, null);
        byte[] qty = concat(encodeBytesField(1, sample), encodeDoubleField(2, val));
        return encodeBytesField(4, qty);
    }

    private static byte[] encodeCategoryInCollection(UUID uuid, long code, double startRef, double endRef, long val) {
        byte[] sample = encodeSample(uuid, code, startRef, endRef, null);
        byte[] cat = concat(encodeBytesField(1, sample), encodeVarintField(2, val));
        return encodeBytesField(3, cat);
    }

    private static byte[] encodeWorkoutInCollection(UUID uuid, long activityType, double startRef, double endRef,
                                                    double durSec, double kcal, double distM, boolean indoor,
                                                    Double swimStrokes, Double flightsClimbed) {
        byte[] pair = concat(
                encodeBytesField(1, "HKIndoorWorkout".getBytes(StandardCharsets.UTF_8)),
                encodeVarintField(4, indoor ? 1L : 0L)
        );
        byte[] metaDict = encodeBytesField(1, pair);
        byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_WORKOUT, startRef, endRef, metaDict);
        byte[] workout = concat(
                encodeBytesField(1, sample),
                encodeVarintField(2, activityType),
                encodeDoubleField(4, durSec),
                encodeDoubleField(5, kcal),
                encodeDoubleField(6, distM)
        );
        if (swimStrokes != null) workout = concat(workout, encodeDoubleField(10, swimStrokes));
        if (flightsClimbed != null) workout = concat(workout, encodeDoubleField(11, flightsClimbed));
        return encodeBytesField(5, workout);
    }

    private static byte[] encodeActivityCacheInCollection(UUID uuid, long cacheIndex, double startRef, double endRef,
                                                          double kcal, double kcalGoal, double exMin, double exGoal,
                                                          double standHr, double standGoal) {
        byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE, startRef, endRef, null);
        byte[] ac = concat(
                encodeBytesField(1, sample),
                encodeVarintField(2, cacheIndex),
                encodeDoubleField(3, kcal),
                encodeDoubleField(4, exMin),
                encodeDoubleField(5, standHr),
                encodeDoubleField(7, kcalGoal),
                encodeDoubleField(34, exGoal),
                encodeDoubleField(35, standGoal)
        );
        return encodeBytesField(7, ac);
    }

    private static byte[] encodeRouteInCollection(UUID uuid, double startRef, double endRef) {
        byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, startRef, endRef, null);
        byte[] d1 = concat(encodeDoubleField(1, startRef + 10), encodeDoubleField(2, 37.3318),
                encodeDoubleField(3, -122.0312), encodeDoubleField(4, 25.0));
        byte[] d2 = concat(encodeDoubleField(1, startRef + 500), encodeDoubleField(2, 37.3340),
                encodeDoubleField(3, -122.0290), encodeDoubleField(4, 42.0));
        byte[] d3 = concat(encodeDoubleField(1, endRef - 10), encodeDoubleField(2, 37.3365),
                encodeDoubleField(3, -122.0265), encodeDoubleField(4, 38.0));
        byte[] route = concat(
                encodeBytesField(1, sample),
                encodeVarintField(2, 1L),
                encodeVarintField(4, 1L),
                encodeBytesField(10, d1),
                encodeBytesField(10, d2),
                encodeBytesField(10, d3)
        );
        return encodeBytesField(10, route);
    }

    private static byte[] encodeEcgInCollection(UUID uuid, double startRef, double endRef, int classification, double avgHr) {
        byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_ECG, startRef, endRef, null);
        // Real 28-byte Apple BinaryElectrocardiogram: Lead I, 3 float uV samples, 512 Hz.
        byte[] binaryEcg = new byte[] {
                0x0a, 0x11, 0x08, 0x01,
                0x1d, 0x00, 0x00, (byte) 0xfb, 0x42,
                0x1d, 0x00, 0x00, 0x29, (byte) 0xc2,
                0x1d, 0x00, 0x00, (byte) 0x96, 0x43,
                0x11, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, (byte) 0x80, 0x40
        };
        byte[] ecg = concat(
                encodeBytesField(1, sample),
                encodeVarintField(2, classification),
                encodeDoubleField(3, avgHr),
                encodeBytesField(4, binaryEcg),
                encodeVarintField(5, 1L)
        );
        return encodeBytesField(22, ecg);
    }

    private static byte[] encodeDeletedInCollection(UUID uuid, long code) {
        byte[] uuidBytes = uuidBytes(uuid);
        byte[] healthObj = encodeBytesField(1, uuidBytes);
        byte[] sample = concat(encodeBytesField(1, healthObj), encodeVarintField(2, code));
        byte[] deleted = encodeBytesField(1, sample);
        return encodeBytesField(9, deleted);
    }

    private static byte[] encodeSample(UUID uuid, long code, double startRef, double endRef, byte[] metaDict) {
        byte[] healthObj = metaDict == null
                ? encodeBytesField(1, uuidBytes(uuid))
                : concat(encodeBytesField(1, uuidBytes(uuid)), encodeBytesField(2, metaDict));
        return concat(
                encodeBytesField(1, healthObj),
                encodeVarintField(2, code),
                encodeDoubleField(3, startRef),
                encodeDoubleField(4, endRef)
        );
    }

    private static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    private static byte[] encodeVarintField(int field, long value) {
        return concat(encodeVarint((long) field << 3), encodeVarint(value));
    }

    private static byte[] encodeBytesField(int field, byte[] bytes) {
        return concat(encodeVarint(((long) field << 3) | 2), encodeVarint(bytes.length), bytes);
    }

    private static byte[] encodeDoubleField(int field, double value) {
        byte[] raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array();
        return concat(encodeVarint(((long) field << 3) | 1), raw);
    }

    private static byte[] encodeVarint(long value) {
        byte[] tmp = new byte[10];
        int pos = 0;
        long v = value;
        while ((v & ~0x7FL) != 0) {
            tmp[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        tmp[pos++] = (byte) v;
        return Arrays.copyOf(tmp, pos);
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
