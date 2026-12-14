package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

/** Shared assertions, filesystem cleanup, protobuf wire builders, and Health fixtures for Linux host tests. */
final class DesktopTestSupport {
    private DesktopTestSupport() {}

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }

    static void assertTrue(boolean condition) {
        assertTrue(condition, "Expected condition to be true");
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void assertFalse(boolean condition) {
        assertFalse(condition, "Expected condition to be false");
    }

    static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError(message);
        }
    }

    static void assertEquals(Object expected, Object actual) {
        assertEquals(expected, actual, "Expected " + expected + " but got " + actual);
    }

    static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    static void assertArrayEquals(byte[] expected, byte[] actual) {
        assertArrayEquals(expected, actual, "Byte array mismatch");
    }

    static void assertArrayEquals(byte[] expected, byte[] actual, String message) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    static void assertNotNull(Object value) {
        assertNotNull(value, "Expected non-null value");
    }

    static void assertNotNull(Object value, String message) {
        if (value == null) {
            throw new AssertionError(message);
        }
    }

    static void assertNull(Object value) {
        assertNull(value, "Expected null value, got " + value);
    }

    static void assertNull(Object value, String message) {
        if (value != null) {
            throw new AssertionError(message);
        }
    }

    static void assertContains(String haystack, String needle) {
        assertContains(haystack, needle, "Expected text to contain: " + needle);
    }

    static void assertContains(String haystack, String needle, String message) {
        if (haystack == null || !haystack.contains(needle)) {
            throw new AssertionError(message);
        }
    }

    static void assertNotContains(String haystack, String needle) {
        assertNotContains(haystack, needle, "Expected text NOT to contain: " + needle);
    }

    static void assertNotContains(String haystack, String needle, String message) {
        if (haystack != null && haystack.contains(needle)) {
            throw new AssertionError(message);
        }
    }

    static <T extends Throwable> T assertThrows(Class<T> expectedType, ThrowingRunnable action) {
        return assertThrows(expectedType, action, "Expected " + expectedType.getSimpleName());
    }

    static <T extends Throwable> T assertThrows(Class<T> expectedType, ThrowingRunnable action, String message) {
        try {
            action.run();
        } catch (Throwable thrown) {
            if (expectedType.isInstance(thrown)) {
                return expectedType.cast(thrown);
            }
            throw new AssertionError(
                    "Expected " + expectedType.getSimpleName() + " but caught " + thrown, thrown);
        }
        throw new AssertionError(message);
    }

    static void assertThrowsAny(ThrowingRunnable action, String message) {
        try {
            action.run();
        } catch (Exception expected) {
            return;
        }
        throw new AssertionError(message);
    }

    static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    static byte[] varint(long value) {
        byte[] tmp = new byte[10];
        int pos = 0;
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            tmp[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        tmp[pos++] = (byte) v;
        return Arrays.copyOf(tmp, pos);
    }

    static byte[] fieldVarint(int field, long value) {
        return concat(varint((long) field << 3), varint(value));
    }

    static byte[] fieldVarint(int field, Long value) {
        return value == null ? new byte[0] : fieldVarint(field, value.longValue());
    }

    static byte[] fieldBytes(int field, byte[] bytes) {
        if (bytes == null) {
            return new byte[0];
        }
        return concat(varint(((long) field << 3) | 2), varint(bytes.length), bytes);
    }

    static byte[] fieldString(int field, String value) {
        if (value == null) {
            return new byte[0];
        }
        return fieldBytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] fieldDouble(int field, double value) {
        byte[] raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array();
        return concat(varint(((long) field << 3) | 1), raw);
    }

    static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) {
            len += p.length;
        }
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    /** Shared paired-watch fixtures and Health protobuf builders for LinuxHealth*Test suites. */
    static final class Health {
        private Health() {}

        record PairedFixture(
                Path root,
                SecureRandom rng,
                IdsMessageProtectionIdentity watchId,
                LinuxSecretStore secrets,
                LinuxIdentityStore idStore,
                byte[] localClassAKey,
                UUID pairUuid,
                UUID localIdsUuid,
                UUID peerIdsUuid,
                UUID epoch,
                String product,
                String build) implements AutoCloseable {
            @Override
            public void close() throws Exception {
                watchId.close();
                deleteRecursively(root);
            }
        }

        static PairedFixture createPairedFixture(String prefix) throws Exception {
            return createPairedFixture(prefix, "Watch7,5", "23S620");
        }

        static PairedFixture createPairedFixture(String prefix, String product, String build) throws Exception {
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
            byte[] ltk = new byte[16];
            byte[] irk = new byte[16];
            byte[] csrk = new byte[16];
            byte[] genUuid = new byte[16];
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
                    build,
                    product,
                    UUID.randomUUID().toString(),
                    nrUuid.toString(),
                    localIdsUuidStr,
                    ext);
            PairingSessionRecord rec = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.IDS_BT_LINK,
                    product,
                    build,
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
            return new PairedFixture(
                    root, rng, watchId, secrets, idStore, localClassAKey,
                    pairUuid, UUID.fromString(localIdsUuidStr), peerIdsUuid, epoch, product, build);
        }

        static void bindPeerAndRegistry(PairedFixture fx, LinuxHealthController controller) throws Exception {
            byte[] peerFrame;
            try (var peerIdent = new HealthPeerIdentityCodec.Identity(
                    fx.pairUuid(), fx.epoch(), fx.localIdsUuid(), fx.peerIdsUuid(), fx.watchId().publicClassA())) {
                peerFrame = HealthPeerIdentityCodec.encode(peerIdent);
            }
            byte[] regFrame = HealthRegistryObservationCodec.encode(new HealthRegistryObservationCodec.Observation(
                    fx.pairUuid(), fx.epoch(), fx.localIdsUuid(), fx.peerIdsUuid(), fx.product(), fx.build(), null));
            assertTrue(
                    controller.handleLine(HealthPeerIdentityCodec.PREFIX
                            + BridgeBase64.encodeToString(peerFrame, BridgeBase64.NO_WRAP)),
                    "BRIDGE_HEALTH_PEER_V1 must be consumed by LinuxHealthController");
            assertTrue(
                    controller.handleLine(HealthRegistryObservationCodec.PREFIX
                            + BridgeBase64.encodeToString(regFrame, BridgeBase64.NO_WRAP)),
                    "BRIDGE_HEALTH_REGISTRY_V1 must be consumed by LinuxHealthController");
            controller.awaitIdleForTest();
        }

        static NativeHealthSyncCodec.Identity bindAndCompleteRestore(
                PairedFixture fx,
                LinuxHealthController controller,
                LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) throws Exception {
            bindPeerAndRegistry(fx, controller);

            ProtocolHost.OutboundAppMessage restoreOut = drainLastHealthOutbound(outbound);
            assertNotNull(restoreOut, "Expected initial Restore outbound message");
            byte[] restorePlain = fx.watchId().decryptClassA(restoreOut.payload, fx.localClassAKey());
            NativeHealthSyncCodec.Identity identity;
            UUID restoreSessionId;
            try (var frame = NativeHealthSyncCodec.decodePlaintext(restorePlain, false);
                 var env = frame.envelope();
                 var restore = env.restore()) {
                identity = env.requireIdentity();
                restoreSessionId = NativeHealthRestoreCodec.requireHeader(restore).identifier();
            }
            byte[] restoreRespNode = concat(
                    fieldBytes(1, uuidBytes(restoreSessionId)),
                    fieldVarint(2, 1L),
                    fieldVarint(3, 2L));
            byte[] restoreRespPlain = concat(
                    new byte[]{1, 0},
                    fieldVarint(2, identity.version()),
                    fieldBytes(3, uuidBytes(identity.persistent())),
                    fieldBytes(4, uuidBytes(identity.health())),
                    fieldBytes(9, restoreRespNode));
            deliverWatchHealthFrame(fx, controller, restoreOut.health.message(), restoreRespPlain);
            return identity;
        }

        static void deliverWatchHealthFrame(
                PairedFixture fx,
                LinuxHealthController controller,
                UUID responseTo,
                byte[] plaintext) throws Exception {
            deliverWatchHealthFrameWithContext(fx, controller, fx.pairUuid(), fx.epoch(), responseTo, plaintext);
        }

        static void deliverWatchHealthFrameWithContext(
                PairedFixture fx,
                LinuxHealthController controller,
                UUID pairUuid,
                UUID epoch,
                UUID responseTo,
                byte[] plaintext) throws Exception {
            byte[] enc = fx.watchId().encryptClassA(plaintext, fx.localClassAKey(), fx.rng());
            byte[] eventFrame;
            try (var ev = new HealthDataEventCodec.Event(
                    pairUuid, epoch, UUID.randomUUID(), responseTo, 4, 0,
                    fx.watchId().publicClassA(), enc)) {
                eventFrame = HealthDataEventCodec.encode(ev);
            }
            controller.handleLine(HealthDataEventCodec.PREFIX
                    + BridgeBase64.encodeToString(eventFrame, BridgeBase64.NO_WRAP));
            controller.awaitIdleForTest();
        }

        static ProtocolHost.OutboundAppMessage drainLastHealthOutbound(
                LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
            ProtocolHost.OutboundAppMessage last = null;
            ProtocolHost.OutboundAppMessage polled;
            while ((polled = outbound.poll()) != null) {
                if (polled.health != null) {
                    last = polled;
                }
            }
            return last;
        }

        static List<ProtocolHost.OutboundAppMessage> drainAllHealthOutbound(
                LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
            List<ProtocolHost.OutboundAppMessage> list = new ArrayList<>();
            ProtocolHost.OutboundAppMessage polled;
            while ((polled = outbound.poll()) != null) {
                if (polled.health != null) {
                    list.add(polled);
                }
            }
            return list;
        }

        static byte[] encodeChangesResponse(
                NativeHealthSyncCodec.Identity identity,
                long endAnchor,
                byte[] objectCollection) {
            byte[] change = concat(
                    fieldVarint(1, 2L), // Quantity -> entity 4
                    fieldVarint(2, 0L),
                    fieldVarint(3, endAnchor),
                    fieldBytes(4, objectCollection),
                    fieldVarint(8, 1L));
            byte[] changeSet = concat(
                    fieldBytes(1, change),
                    fieldBytes(2, uuidBytes(UUID.randomUUID())),
                    fieldVarint(5, 2L));
            return concat(
                    new byte[]{2, 0},
                    fieldVarint(2, identity.version()),
                    fieldBytes(3, uuidBytes(identity.persistent())),
                    fieldBytes(4, uuidBytes(identity.health())),
                    fieldBytes(7, changeSet));
        }

        static byte[] encodeSample(UUID uuid, long code, double startRef, double endRef, byte[] metaDict) {
            byte[] healthObj = metaDict == null
                    ? fieldBytes(1, uuidBytes(uuid))
                    : concat(fieldBytes(1, uuidBytes(uuid)), fieldBytes(2, metaDict));
            return concat(
                    fieldBytes(1, healthObj),
                    fieldVarint(2, code),
                    fieldDouble(3, startRef),
                    fieldDouble(4, endRef));
        }

        static byte[] encodeQuantityInCollection(UUID uuid, long code, double startRef, double endRef, double val) {
            byte[] sample = encodeSample(uuid, code, startRef, endRef, null);
            byte[] qty = concat(fieldBytes(1, sample), fieldDouble(2, val));
            return fieldBytes(4, qty);
        }

        static byte[] encodeCategoryInCollection(UUID uuid, long code, double startRef, double endRef, long val) {
            byte[] sample = encodeSample(uuid, code, startRef, endRef, null);
            byte[] cat = concat(fieldBytes(1, sample), fieldVarint(2, val));
            return fieldBytes(3, cat);
        }

        static byte[] encodeWorkoutInCollection(
                UUID uuid, long activityType, double startRef, double endRef,
                double durSec, double kcal, double distM, boolean indoor,
                Double swimStrokes, Double flightsClimbed) {
            byte[] pair = concat(
                    fieldString(1, "HKIndoorWorkout"),
                    fieldVarint(4, indoor ? 1L : 0L));
            byte[] metaDict = fieldBytes(1, pair);
            byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_WORKOUT, startRef, endRef, metaDict);
            byte[] workout = concat(
                    fieldBytes(1, sample),
                    fieldVarint(2, activityType),
                    fieldDouble(4, durSec),
                    fieldDouble(5, kcal),
                    fieldDouble(6, distM));
            if (swimStrokes != null) {
                workout = concat(workout, fieldDouble(10, swimStrokes));
            }
            if (flightsClimbed != null) {
                workout = concat(workout, fieldDouble(11, flightsClimbed));
            }
            return fieldBytes(5, workout);
        }

        static byte[] encodeActivityCacheInCollection(
                UUID uuid, long cacheIndex, double startRef, double endRef,
                double kcal, double kcalGoal, double exMin, double exGoal,
                double standHr, double standGoal) {
            byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE, startRef, endRef, null);
            byte[] ac = concat(
                    fieldBytes(1, sample),
                    fieldVarint(2, cacheIndex),
                    fieldDouble(3, kcal),
                    fieldDouble(4, exMin),
                    fieldDouble(5, standHr),
                    fieldDouble(7, kcalGoal),
                    fieldDouble(34, exGoal),
                    fieldDouble(35, standGoal));
            return fieldBytes(7, ac);
        }

        static byte[] encodeRouteInCollection(UUID uuid, double startRef, double endRef) {
            byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, startRef, endRef, null);
            byte[] d1 = concat(fieldDouble(1, startRef + 10), fieldDouble(2, 37.3318),
                    fieldDouble(3, -122.0312), fieldDouble(4, 25.0));
            byte[] d2 = concat(fieldDouble(1, startRef + 500), fieldDouble(2, 37.3340),
                    fieldDouble(3, -122.0290), fieldDouble(4, 42.0));
            byte[] d3 = concat(fieldDouble(1, endRef - 10), fieldDouble(2, 37.3365),
                    fieldDouble(3, -122.0265), fieldDouble(4, 38.0));
            byte[] route = concat(
                    fieldBytes(1, sample),
                    fieldVarint(2, 1L),
                    fieldVarint(4, 1L),
                    fieldBytes(10, d1),
                    fieldBytes(10, d2),
                    fieldBytes(10, d3));
            return fieldBytes(10, route);
        }

        static byte[] encodeEcgInCollection(UUID uuid, double startRef, double endRef, int classification, double avgHr) {
            byte[] sample = encodeSample(uuid, NativeHealthTypeCatalog.CODE_ECG, startRef, endRef, null);
            // Real 28-byte Apple BinaryElectrocardiogram: Lead I, 3 float uV samples, 512 Hz.
            byte[] binaryEcg = new byte[]{
                    0x0a, 0x11, 0x08, 0x01,
                    0x1d, 0x00, 0x00, (byte) 0xfb, 0x42,
                    0x1d, 0x00, 0x00, 0x29, (byte) 0xc2,
                    0x1d, 0x00, 0x00, (byte) 0x96, 0x43,
                    0x11, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, (byte) 0x80, 0x40
            };
            byte[] ecg = concat(
                    fieldBytes(1, sample),
                    fieldVarint(2, classification),
                    fieldDouble(3, avgHr),
                    fieldBytes(4, binaryEcg),
                    fieldVarint(5, 1L));
            return fieldBytes(22, ecg);
        }

        static byte[] encodeDeletedInCollection(UUID uuid, long code) {
            byte[] healthObj = fieldBytes(1, uuidBytes(uuid));
            byte[] sample = concat(fieldBytes(1, healthObj), fieldVarint(2, code));
            byte[] deleted = fieldBytes(1, sample);
            return fieldBytes(9, deleted);
        }
    }
}
