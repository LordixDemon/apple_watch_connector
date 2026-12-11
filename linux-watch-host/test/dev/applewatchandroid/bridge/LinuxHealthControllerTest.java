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
            assertNotContains(snapJson, "192");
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
