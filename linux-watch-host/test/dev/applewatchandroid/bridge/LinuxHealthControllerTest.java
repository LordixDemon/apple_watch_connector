package dev.applewatchandroid.bridge;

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
                    encodeWorkoutInCollection(workoutUuid, 52L, nowRef - 2000, nowRef - 1000, 1000.0, 185.0, 1900.0, true),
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
                    || loaded.tombstones().size() != 1) {
                throw new AssertionError("Cached state mismatch: " + (loaded == null ? "null" : loaded.quantities().size()));
            }
            if (HealthDesktopSampleCache.load(cacheFile, otherPairId) != null) {
                throw new AssertionError("Cross-pair cache load must fail");
            }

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
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        System.out.println("Linux health controller: PASS");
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
                                                    double durSec, double kcal, double distM, boolean indoor) {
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
