package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class NativeHealthPhase2CodecsTest {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final Instant NOW = Instant.parse("2026-12-01T15:00:00Z");
    private static final double TODAY_START_REF =
            Instant.parse("2026-12-01T00:00:00Z").getEpochSecond()
                    - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;

    @Test
    public void supportsUltraAndWatchOs26ModelsWhileKeepingStrictInvalidRejections() {
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,5", "23S303"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,4", "23S303"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,5", "23S620"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch6,18", "23S620"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,12", "23S620"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,13", "23S620"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,14", "23R350"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,16", "23U67"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,17", "23U95"));
        assertTrue(HealthSyncStateStore.isSupportedProfile("Watch7,20", "23V100"));

        // Unverified trains, malformed builds, and impossible hardware/OS combinations must fail.
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", "24R365"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", "20R361"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch3,4", "17S84"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", "23S303 "));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", "23S1"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch3,4", "23S620"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch5,1", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "16U569"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch9,9", "23S620"));
    }

    @Test
    public void syncAnchorStoreAdvancesMonotonicallyAndEncodesIntoChangesStatus() throws Exception {
        Path dir = Files.createTempDirectory("health-anchors-test-");
        HealthSyncAnchorStore store = new HealthSyncAnchorStore(dir);
        UUID pair = UUID.randomUUID();
        UUID local = UUID.randomUUID();
        UUID peer = UUID.randomUUID();

        // Build CHANGE_SET with completed non-speculative Quantity change [0..42] and speculative [0..999]
        byte[] entityId4 = encodeVarintField(2, 4L);
        byte[] nonSpecChange = concat(
                encodeVarintField(2, 0L),
                encodeVarintField(3, 42L),
                encodeVarintField(8, 1L),
                encodeBytesField(9, entityId4)
        );
        byte[] specChange = concat(
                encodeVarintField(2, 0L),
                encodeVarintField(3, 999L),
                encodeVarintField(6, 1L),
                encodeBytesField(9, entityId4)
        );
        byte[] changeSetWire = concat(encodeBytesField(1, nonSpecChange), encodeBytesField(1, specChange));
        try (var cs = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE_SET, changeSetWire)) {
            assertTrue(store.advanceFromChangeSet(pair, local, peer, cs));
            assertFalse(store.advanceFromChangeSet(pair, local, peer, cs)); // No further advance
        }
        Map<Long, Long> anchors = store.read(pair, local, peer);
        assertEquals(Long.valueOf(42L), anchors.get(4L));
        assertTrue(store.read(UUID.randomUUID(), local, peer).isEmpty());

        // Encode incremental Changes pull carrying anchor map
        var state = new HealthChangesSessionStore.State(
                pair, local, peer,
                new NativeHealthSyncCodec.Identity(17, UUID.randomUUID(), UUID.randomUUID()),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                TODAY_START_REF, 60_000L, HealthChangesSessionStore.Phase.PREPARED, null, 0);
        byte[] frameWire = NativeHealthInitialChangesCodec.encodeWithAnchors(
                state, anchors, NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED);
        try (var frame = NativeHealthSyncCodec.decodePlaintext(frameWire, false);
             var env = frame.envelope();
             var status = env.status()) {
            assertEquals(Integer.valueOf(4), status.int32(1));
            assertEquals(1, status.children(2).size());
            var anchorNode = status.children(2).get(0);
            assertEquals(Long.valueOf(42L), anchorNode.int64(2));
            assertEquals(Long.valueOf(4L), anchorNode.children(3).get(0).int64(2));
        }
    }

    @Test
    public void decodesActivityCacheEcg512HzAndWorkoutRouteEndToEnd() {
        // 1. Official Apple ActivityCache for 2026-12-01 (cacheIndex = 817776000 verified from _HKCacheIndexFromDateComponents)
        UUID cacheUuid = UUID.randomUUID();
        byte[] cacheWire = concat(
                encodeBytesField(1, encodeSample(cacheUuid, NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE, TODAY_START_REF, TODAY_START_REF + 36000)),
                encodeVarintField(2, 817_776_000L),
                encodeDoubleField(3, 540.0),   // energyBurned
                encodeDoubleField(4, 42.0),    // briskMinutes
                encodeDoubleField(5, 11.0),    // activeHours
                encodeVarintField(6, 9850L),   // stepCount
                encodeDoubleField(7, 650.0),   // energyBurnedGoal
                encodeDoubleField(8, 7200.0),  // distance
                encodeVarintField(22, 14L),    // flightsClimbed
                encodeDoubleField(34, 30.0),   // briskMinutesGoal
                encodeDoubleField(35, 12.0),   // activeHoursGoal
                encodeVarintField(44, 0L)      // paused=false
        );
        var ac = NativeHealthActivityCacheCodec.decode(cacheWire);
        assertNotNull(ac);
        assertEquals("2026-12-01", ac.dateIso());
        assertEquals(650.0, ac.energyBurnedGoalKcal(), 1e-6);
        assertEquals(30.0, ac.briskMinutesGoal(), 1e-6);
        assertEquals(12.0, ac.activeHoursGoal(), 1e-6);
        assertFalse(ac.paused());

        // 2. Real Apple BinaryElectrocardiogram 28-byte payload verified from HKElectrocardiogramBuilder
        //    values = [125.5, -42.25, 300.0] uV @ 512.0 Hz
        byte[] appleEcgPayload = HexFormat.of().parseHex("0a1108011d0000fb421d000029c21d00009643110000000000008040");
        UUID ecgUuid = UUID.randomUUID();
        byte[] ecgWire = concat(
                encodeBytesField(1, encodeSample(ecgUuid, NativeHealthTypeCatalog.CODE_ECG, TODAY_START_REF + 5000, TODAY_START_REF + 5030)),
                encodeVarintField(2, 3L),      // Sinus Rhythm
                encodeDoubleField(3, 68.0),    // averageHeartRateInBPM
                encodeBytesField(4, appleEcgPayload),
                encodeVarintField(5, 1L)
        );
        var ecg = NativeHealthEcgCodec.decode(ecgWire);
        assertNotNull(ecg);
        assertEquals(3, ecg.classificationCode());
        assertEquals("Sinus Rhythm", ecg.classificationLabel());
        assertEquals(68.0, ecg.averageHeartRateBpm(), 1e-6);
        assertEquals(512.0, ecg.samplingFrequencyHz(), 1e-6);
        assertEquals(3, ecg.totalVoltageSamples());
        assertEquals(125.5f, ecg.waveformPreviewUv()[0], 1e-4f);
        assertEquals(-42.25f, ecg.waveformPreviewUv()[1], 1e-4f);
        assertEquals(300.0f, ecg.waveformPreviewUv()[2], 1e-4f);

        // 3. GPS LocationSeries (WorkoutRoute) correlated with Running workout
        UUID routeUuid = UUID.randomUUID();
        double wStart = TODAY_START_REF + 28800;
        double wEnd = wStart + 1800;
        byte[] d1 = concat(encodeDoubleField(1, wStart + 10), encodeDoubleField(2, 37.3318), encodeDoubleField(3, -122.0312), encodeDoubleField(4, 10.0));
        byte[] d2 = concat(encodeDoubleField(1, wStart + 600), encodeDoubleField(2, 37.3350), encodeDoubleField(3, -122.0280), encodeDoubleField(4, 45.5));
        byte[] d3 = concat(encodeDoubleField(1, wStart + 1200), encodeDoubleField(2, 37.3390), encodeDoubleField(3, -122.0250), encodeDoubleField(4, 62.0));
        byte[] routeWire = concat(
                encodeBytesField(1, encodeSample(routeUuid, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, wStart, wEnd)),
                encodeVarintField(2, 1L),
                encodeVarintField(4, 1L),
                encodeBytesField(10, d1),
                encodeBytesField(10, d2),
                encodeBytesField(10, d3)
        );
        var route = NativeHealthLocationSeriesCodec.decode(routeWire);
        assertNotNull(route);
        assertEquals(3, route.totalPoints());
        assertEquals(52.0, route.elevationGainMeters(), 1e-6);

        // 4. Full Dashboard projection via HealthObservationRecord + Ultra metrics
        byte[] collection = concat(
                encodeBytesField(7, cacheWire),
                encodeBytesField(10, routeWire),
                encodeBytesField(22, ecgWire)
        );
        HealthDashboardProjector.Builder builder = new HealthDashboardProjector.Builder("23S620", UTC, NOW);
        try (var acRec = HealthObservationRecord.decode("ACTIVITY_CACHE", cell(7, 0, collection));
             var routeRec = HealthObservationRecord.decode("ROUTE", cell(10, 0, collection));
             var ecgRec = HealthObservationRecord.decode("ECG", cell(22, 0, collection))) {
            builder.accept(acRec);
            builder.accept(routeRec);
            builder.accept(ecgRec);
        }
        builder.addWorkout(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WORKOUT, wStart, wEnd,
                37L, "Running", 1800.0, 340.0, 5100.0, null);
        // Ultra Running & Depth metrics
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_POWER, wStart, wEnd, 285.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_RUNNING_SPEED, wStart, wEnd, 3.4, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_UNDERWATER_DEPTH, TODAY_START_REF + 40000, TODAY_START_REF + 40600, 18.4, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WATER_TEMPERATURE, TODAY_START_REF + 40000, TODAY_START_REF + 40600, 21.5, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_CYCLING_POWER, TODAY_START_REF + 20000, TODAY_START_REF + 20600, 215.0, null, null);
        builder.addQuantity(UUID.randomUUID(), NativeHealthTypeCatalog.CODE_WALKING_STEADINESS, TODAY_START_REF + 10000, TODAY_START_REF + 10000, 0.94, null, null);

        HealthDashboardProjector.Snapshot snap = builder.build();
        assertEquals(540.0, snap.activity().activeEnergyKcal(), 1e-6);
        assertEquals(650.0, snap.activity().activeEnergyGoalKcal(), 1e-6);
        assertEquals(30.0, snap.activity().exerciseGoalMinutes(), 1e-6);
        assertEquals(Integer.valueOf(12), snap.activity().standHourGoal());
        assertEquals(30, snap.activity().thirtyDayTrend().size());
        assertEquals(285.0, snap.performance().runningPowerW().value(), 1e-6);
        assertEquals(18.4, snap.performance().underwaterDepthM().value(), 1e-6);
        assertEquals(21.5, snap.performance().waterTemperatureC().value(), 1e-6);
        assertEquals(94.0, snap.performance().walkingSteadinessPct().value(), 1e-6);
        assertEquals(1, snap.ecgRecords().size());
        assertEquals("Sinus Rhythm", snap.ecgRecords().get(0).classificationLabel());
        assertNotNull(snap.workouts().get(0).route());
        assertEquals(52.0, snap.workouts().get(0).route().elevationGainMeters(), 1e-6);

        String json = HealthDashboardJsonCodec.encode(snap);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= HealthDashboardJsonCodec.MAX_JSON_BYTES);
        assertTrue(json.contains("\"Sinus Rhythm\""));
        assertTrue(json.contains("\"runningPowerW\""));
        assertTrue(json.contains("\"underwaterDepthM\""));
        assertTrue(json.contains("\"elevationGainMeters\":52"));
        assertTrue(json.contains("\"thirtyDayTrend\":["));
        assertFalse(json.contains(ecgUuid.toString()));
        assertFalse(json.contains(routeUuid.toString()));
    }

    private static byte[] cell(int field, int item, byte[] collection) {
        return ByteBuffer.allocate(8 + collection.length).putInt(field).putInt(item).put(collection).array();
    }

    private static byte[] encodeSample(UUID uuid, long code, double startRef, double endRef) {
        byte[] uuidBytes = ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits()).array();
        byte[] healthObj = encodeBytesField(1, uuidBytes);
        return concat(
                encodeBytesField(1, healthObj),
                encodeVarintField(2, code),
                encodeDoubleField(3, startRef),
                encodeDoubleField(4, endRef)
        );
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
        while ((v & ~0x7FL) != 0) { tmp[pos++] = (byte) ((v & 0x7F) | 0x80); v >>>= 7; }
        tmp[pos++] = (byte) v;
        return Arrays.copyOf(tmp, pos);
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, pos, p.length); pos += p.length; }
        return out;
    }
}
