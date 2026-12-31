package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class NativeWeatherLocationsCodecTest {
    private static final long NOW_MS = 1793750400125L;
    private static final String ONE_CITY_UUIDS =
            "00000000000000000000000000000000"
                    + "0000000000030fe51b9af50888cf19b5"
                    + "1b03483192504990b24a6392700b5e16"
                    + "01a2a857f9d47ab78a71b2e39b22ff5a"
                    + "00000000000309951a3e1a05b9402e87"
                    + "01a2a857f9d47aa3952eb9e76ef3c2c6"
                    + "01a2a857f9d47caf9914ed1bae2965dc";
    private static final String TWO_CITY_UUIDS =
            "00000000000000000000000000000000"
                    + "00000000003d0a170161c99a8f6d5225"
                    + "1b034831926e4c62a8b15f0077a91586"
                    + "01a2a857fadd7d469e21ff7187372a09"
                    + "00000000003d083e1c2eaea5ceba3845"
                    + "01a2a857fadd7d3288667587b19e4f2b"
                    + "01a2a857fadd7f539e6459abdb1baf67";
    private static final byte[] MINIMAL_EMPTY_WATCH_DATA =
            fromHex("63726474050000000a022200");

    private static NativeWeatherLocationsCodec.City chicago() {
        return new NativeWeatherLocationsCodec.City("Chicago", 41.8781, -87.6298, "America/Chicago");
    }

    private static NativeWeatherLocationsCodec.City cupertino() {
        return new NativeWeatherLocationsCodec.City("Cupertino", 37.323, -122.0, "America/Los_Angeles");
    }

    private static NativeWeatherLocationsCodec.City dallas() {
        return new NativeWeatherLocationsCodec.City("Dallas", 32.7767, -96.797, "America/Chicago");
    }

    private static NativeWeatherLocationsCodec.City chingford() {
        return new NativeWeatherLocationsCodec.City("Chingford", 51.6301, 0.00051, "Europe/London");
    }

    @Test
    public void matchesExactVerifiedSingleAndTwoCitySha256Vectors() throws Exception {
        NativeWeatherLocationsCodec.CrdtState state1 =
                NativeWeatherLocationsCodec.CrdtState.freshWithUuidTable(fromHex(ONE_CITY_UUIDS));
        byte[] one = NativeWeatherLocationsCodec.encodeStatefulBlob(state1, List.of(chicago()));
        assertEquals(397, one.length);
        assertEquals("dd7f7b1197122d39fcc7efa1c57e268b2526416d7186320e4f93a34864dd10ff", sha256Hex(one));
        assertEquals(1L, state1.setClock);
        assertEquals(1L, state1.regClock);
        assertEquals(0L, state1.orderGen);
        assertEquals(1L, state1.seqCharClock);
        assertEquals(1L, state1.seqAddedByClock);

        NativeWeatherLocationsCodec.CrdtState state2 =
                NativeWeatherLocationsCodec.CrdtState.freshWithUuidTable(fromHex(TWO_CITY_UUIDS));
        byte[] two = NativeWeatherLocationsCodec.encodeStatefulBlob(state2, List.of(chicago(), cupertino()));
        assertEquals(563, two.length);
        assertEquals("0a20d7bbebc0b7cd652f78023b5163509f71b465b9b280d6ad33396b6f42e2aa", sha256Hex(two));
        assertEquals(2L, state2.setClock);
        assertEquals(2L, state2.regClock);
        assertEquals(0L, state2.orderGen);
        assertEquals(2L, state2.seqCharClock);
        assertEquals(2L, state2.seqAddedByClock);
    }

    @Test
    public void formatsCoordinatesWithoutScientificNotationIncludingChingford() {
        assertEquals("0.00051", NativeWeatherLocationsCodec.coordinateText(0.00051));
        assertEquals("LocationID:51.6301:0.00051", chingford().identifier());
        assertEquals("0.0", NativeWeatherLocationsCodec.coordinateText(-0.0));
        assertEquals("0.0", NativeWeatherLocationsCodec.coordinateText(0.0));
        assertEquals("51.0", NativeWeatherLocationsCodec.coordinateText(51.0));
        assertEquals("100.0", NativeWeatherLocationsCodec.coordinateText(100.0));
        assertEquals("-122.0", NativeWeatherLocationsCodec.coordinateText(-122.0));
        assertEquals("41.8781", NativeWeatherLocationsCodec.coordinateText(41.8781));
    }

    @Test
    public void rleVarintsAbove127RoundTripWithoutByteTruncation() {
        NativeWeatherLocationsCodec.IndexSet set = new NativeWeatherLocationsCodec.IndexSet();
        set.addRange(0L, 130L);
        set.addRange(200L, 350L);
        set.addRange(10_000L, 10_512L);
        byte[] runs = set.encodeRleRuns();
        NativeWeatherLocationsCodec.IndexSet decoded = NativeWeatherLocationsCodec.IndexSet.decodeRleRuns(runs);
        assertEquals(set, decoded);
        assertTrue(decoded.contains(129L));
        assertFalse(decoded.contains(130L));
        assertTrue(decoded.contains(349L));
        assertTrue(decoded.contains(10_511L));

        // Publish >130 cities across multiple stateful publishes so RLE lengths & deltas exceed 127.
        NativeWeatherLocationsCodec.CrdtState state = NativeWeatherLocationsCodec.CrdtState.freshRandom();
        byte[] lastBlob = null;
        for (int round = 0; round < 70; round++) {
            lastBlob = NativeWeatherLocationsCodec.encodeStatefulBlob(state, List.of(chicago(), cupertino()));
        }
        assertEquals(140L, state.setClock);
        assertEquals(140L, state.regClock);
        assertEquals(69L, state.orderGen);
        NativeWeatherLocationsCodec.DecodedWatchData parsed =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(lastBlob);
        assertEquals(140L, parsed.maxRegCounter);
        assertEquals(69L, parsed.maxOrderCounter);
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 140L)),
                parsed.observedSetVersion.get(state.setVersionUuid).ranges());
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 140L)),
                parsed.observedSeqVersion.get(state.seqUuid).ranges());
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 140L)),
                parsed.observedSeqAddedByVersion.get(state.seqAddedByUuid).ranges());
    }

    @Test
    public void sharedTimezonesInternSavedLocationsAtActualStringIndex() {
        NativeWeatherLocationsCodec.CrdtState state = NativeWeatherLocationsCodec.CrdtState.freshRandom();
        // Chicago and Dallas both share "America/Chicago" -> 5 unique city strings + "savedLocations" at index 5 (NOT 6!).
        byte[] blob = NativeWeatherLocationsCodec.encodeStatefulBlob(state, List.of(chicago(), dallas()));
        NativeWeatherLocationsCodec.DecodedWatchData decoded =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(blob);
        assertEquals(2L, decoded.maxRegCounter);
        assertEquals(0L, decoded.maxOrderCounter);
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 2L)),
                decoded.observedSetVersion.get(state.setVersionUuid).ranges());
    }

    @Test
    public void statefulAddEditReorderDeleteClearAndSimulatedWatchDeleteReadd() {
        NativeWeatherLocationsCodec.CrdtState phone = NativeWeatherLocationsCodec.CrdtState.freshRandom();

        // 1. Add Chicago + Cupertino.
        byte[] b1 = NativeWeatherLocationsCodec.encodeStatefulBlob(phone, List.of(chicago(), cupertino()));
        assertEquals(2L, phone.setClock);
        assertEquals(2L, phone.regClock);
        assertEquals(0L, phone.orderGen);
        assertEquals(2L, phone.seqCharClock);
        assertEquals(2L, phone.seqAddedByClock);

        // 2. Reorder (Cupertino, Chicago) + edit Chicago display name -> fresh dots [2, 4), orderGen = 1.
        NativeWeatherLocationsCodec.City editedChicago =
                new NativeWeatherLocationsCodec.City("Windy City", 41.8781, -87.6298, "America/Chicago");
        byte[] b2 = NativeWeatherLocationsCodec.encodeStatefulBlob(phone, List.of(cupertino(), editedChicago));
        assertEquals(4L, phone.setClock);
        assertEquals(4L, phone.regClock);
        assertEquals(1L, phone.orderGen);
        assertEquals(4L, phone.seqCharClock);
        assertEquals(4L, phone.seqAddedByClock);

        // 3. Simulate Watch observing phone's publish and deleting Cupertino with Watch's own replica UUIDs.
        NativeWeatherLocationsCodec.CrdtState watch = NativeWeatherLocationsCodec.CrdtState.freshRandom();
        watch.mergeObserved(NativeWeatherLocationsCodec.decodeWatchDataBlob(b2));
        byte[] watchBlob = NativeWeatherLocationsCodec.encodeStatefulBlob(watch, List.of(editedChicago));
        NativeWeatherLocationsCodec.DecodedWatchData fromWatch =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(watchBlob);
        assertEquals(2L, fromWatch.maxOrderCounter);
        assertTrue(phone.mergeObserved(fromWatch));
        assertEquals(2L, phone.orderGen);
        assertTrue(phone.observedSetVersion.containsKey(watch.setVersionUuid));
        assertTrue(phone.observedSeqVersion.containsKey(watch.seqUuid));
        assertTrue(phone.observedSeqAddedByVersion.containsKey(watch.seqAddedByUuid));

        // 4. Phone re-adds Cupertino + Chingford -> allocates brand-new dots strictly beyond prior dots & orderGen = 3.
        long setClockBeforeReadd = phone.setClock;
        byte[] b3 = NativeWeatherLocationsCodec.encodeStatefulBlob(phone, List.of(cupertino(), chingford()));
        assertEquals(setClockBeforeReadd + 2L, phone.setClock);
        assertEquals(3L, phone.orderGen);
        NativeWeatherLocationsCodec.DecodedWatchData decodedReadd =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(b3);
        assertEquals(3L, decodedReadd.maxOrderCounter);
        assertTrue(decodedReadd.observedSetVersion.containsKey(watch.setVersionUuid));
        assertEquals(setClockBeforeReadd + 2L,
                decodedReadd.observedSetVersion.get(phone.setVersionUuid).maxEnd());

        // 5. Clear all (n == 0) -> NEVER emits broken EMPTY_BLOB, advances setClock/regClock/seqAddedByClock!
        long setBeforeClear = phone.setClock;
        long regBeforeClear = phone.regClock;
        long seqAddedBeforeClear = phone.seqAddedByClock;
        byte[] cleared = NativeWeatherLocationsCodec.encodeStatefulBlob(phone, List.of());
        assertFalse("Clear must never emit minimal EMPTY_BLOB",
                Arrays.equals(MINIMAL_EMPTY_WATCH_DATA, cleared));
        assertEquals(setBeforeClear + 1L, phone.setClock);
        assertEquals(regBeforeClear + 1L, phone.regClock);
        assertEquals(seqAddedBeforeClear + 1L, phone.seqAddedByClock);
        assertEquals(4L, phone.orderGen);
        NativeWeatherLocationsCodec.DecodedWatchData decodedClear =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(cleared);
        assertEquals(regBeforeClear + 1L, decodedClear.maxRegCounter);
        assertEquals(-1L, decodedClear.maxOrderCounter);
        assertEquals(setBeforeClear + 1L,
                decodedClear.observedSetVersion.get(phone.setVersionUuid).maxEnd());
        assertTrue(decodedClear.observedSetVersion.containsKey(watch.setVersionUuid));
    }

    @Test
    public void decodeWatchDataHandlesMinimalEmptyBlobNonZeroStructIndexAndUnknownFields() {
        // Minimal empty watchData blob (0a022200) returns empty without throwing.
        NativeWeatherLocationsCodec.DecodedWatchData empty =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(MINIMAL_EMPTY_WATCH_DATA);
        assertTrue(empty.isEmpty());
        assertEquals(0L, empty.maxRegCounter);
        assertEquals(-1L, empty.maxOrderCounter);

        // Synthetic watchData where "savedLocations" is at struct index 1 (NOT 0) and unknown fields exist.
        UUID watchSetUuid = UUID.fromString("aaaaaaaa-1111-4222-8333-444444444444");
        UUID watchSeqUuid = UUID.fromString("bbbbbbbb-1111-4222-8333-555555555555");
        UUID watchAddedUuid = UUID.fromString("cccccccc-1111-4222-8333-666666666666");
        byte[] synthetic = buildSyntheticWatchBlobAtIndex1(watchSetUuid, watchSeqUuid, watchAddedUuid);
        NativeWeatherLocationsCodec.DecodedWatchData parsed =
                NativeWeatherLocationsCodec.decodeWatchDataBlob(synthetic);
        assertFalse(parsed.isEmpty());
        assertEquals(9L, parsed.maxRegCounter);
        assertEquals(0L, parsed.maxOrderCounter);
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 2L),
                new NativeWeatherLocationsCodec.Range(5L, 6L)),
                parsed.observedSetVersion.get(watchSetUuid).ranges());
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 3L)),
                parsed.observedSeqVersion.get(watchSeqUuid).ranges());
        assertEquals(List.of(new NativeWeatherLocationsCodec.Range(0L, 3L)),
                parsed.observedSeqAddedByVersion.get(watchAddedUuid).ranges());

        // Malformed blobs fail closed.
        assertThrows(IllegalArgumentException.class, () -> NativeWeatherLocationsCodec.decodeWatchDataBlob(null));
        assertThrows(IllegalArgumentException.class,
                () -> NativeWeatherLocationsCodec.decodeWatchDataBlob(new byte[8]));
        assertThrows(IllegalArgumentException.class,
                () -> NativeWeatherLocationsCodec.decodeWatchDataBlob(fromHex("63726474040000000a022200")));
        assertThrows(IllegalArgumentException.class,
                () -> NativeWeatherLocationsCodec.decodeWatchDataBlob(fromHex("63726474050000000b")));
    }

    @Test
    public void userDefaultsPayloadAndCommandPolicyAndPreferenceStoreExclusion() throws Exception {
        String command = NativeWeatherLocationsCodec.commandForCities(List.of(chicago(), cupertino()));
        assertTrue(NativeWeatherLocationsCodec.matchesCommand(command));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertEquals(List.of(chicago(), cupertino()), NativeWeatherLocationsCodec.parseCommandCities(command));

        String emptyCmd = NativeWeatherLocationsCodec.commandForCities(List.of());
        assertTrue(OperationalCommandPolicy.isAllowed(emptyCmd));
        assertEquals(List.of(), NativeWeatherLocationsCodec.parseCommandCities(emptyCmd));

        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeWeatherLocationsCodec.COMMAND_PREFIX));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeWeatherLocationsCodec.COMMAND_PREFIX + "!!!"));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeWeatherLocationsCodec.COMMAND_PREFIX
                + Base64.getEncoder().encodeToString("{}".getBytes(StandardCharsets.UTF_8))));

        assertTrue(NativeWeatherLocationsCodec.isPairedPreference("group.com.apple.weather", "phoneData"));
        assertTrue(NativeWeatherLocationsCodec.isPairedPreference("group.com.apple.weather", "watchData"));
        assertTrue(NativeWeatherLocationsCodec.isPairedPreference("com.apple.nanoweatherprefs", "UserSelected"));
        assertFalse(NativeWeatherLocationsCodec.isPairedPreference("group.com.apple.weather", "other"));

        // Verify one-way NPS wire parity: twoWaySync=null, timestamp=null, bplist data root.
        NativeWeatherLocationsCodec.CrdtState state = NativeWeatherLocationsCodec.CrdtState.freshRandom();
        byte[] blob = NativeWeatherLocationsCodec.encodeStatefulBlob(state, List.of(chicago()));
        double ts = NOW_MS / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        byte[] nps = NativeWeatherLocationsCodec.encodeUserDefaultsPayload(blob, ts);
        PairedSyncCodec.UserDefaultsMessage decoded = PairedSyncCodec.decodeInbound(nps);
        var keys = decoded.keys();
        try {
            assertEquals(NativeWeatherLocationsCodec.DOMAIN, decoded.domain);
            assertEquals(ts, decoded.timestamp, 0.0);
            assertEquals(1, keys.size());
            assertEquals(NativeWeatherLocationsCodec.KEY_PHONE_DATA, keys.get(0).key);
            assertNull(keys.get(0).twoWaySync);
            assertNull(keys.get(0).timestamp);
            assertArrayEquals(blob, BinaryPropertyListCodec.decodeDataRoot(keys.get(0).value()));
        } finally {
            decoded.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }

        // Verify PairedSyncPreferenceStore excludes group.com.apple.weather/phoneData, watchData, and legacy key.
        var dir = Files.createTempDirectory("weather-pref-store-excl-");
        var file = dir.resolve("prefs.v1");
        PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
        byte[] bplist = BinaryPropertyListCodec.encodeDataRoot(blob);
        byte[] legacyPlist = BinaryPropertyListCodec.encodeStringRoot("DEFAULT_CITY_CURRENT_LOCATION");
        PairedSyncCodec.UserDefaultsMessage weatherMsg = new PairedSyncCodec.UserDefaultsMessage(
                ts,
                NativeWeatherLocationsCodec.DOMAIN,
                List.of(
                        new PairedSyncCodec.UserDefaultsKey(
                                NativeWeatherLocationsCodec.KEY_PHONE_DATA, bplist, Boolean.TRUE, ts),
                        new PairedSyncCodec.UserDefaultsKey(
                                NativeWeatherLocationsCodec.KEY_WATCH_DATA, bplist, Boolean.TRUE, ts)),
                false);
        PairedSyncCodec.UserDefaultsMessage legacyMsg = new PairedSyncCodec.UserDefaultsMessage(
                ts,
                NativeWeatherLocationsCodec.LEGACY_DOMAIN,
                List.of(new PairedSyncCodec.UserDefaultsKey(
                        NativeWeatherLocationsCodec.LEGACY_KEY, legacyPlist, Boolean.TRUE, ts)),
                false);
        try {
            PairedSyncPreferenceStore.merge(weatherMsg);
            PairedSyncPreferenceStore.merge(legacyMsg);
            PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
            assertTrue("Weather paired preferences must be excluded from unscoped twoWayPayloads",
                    PairedSyncPreferenceStore.twoWayPayloads().isEmpty());
        } finally {
            weatherMsg.destroy();
            legacyMsg.destroy();
            PairedSyncPreferenceStore.setStoreFileForTesting(null);
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static byte[] buildSyntheticWatchBlobAtIndex1(
            UUID watchSetUuid, UUID watchSeqUuid, UUID watchAddedUuid) {
        // Constants UUIDs: [0]=ZERO, [1]=watchSetUuid, [2]=watchSeqUuid, [3]=watchAddedUuid.
        ByteBuffer uuidBuf = ByteBuffer.allocate(4 * 16).order(ByteOrder.BIG_ENDIAN);
        for (UUID u : List.of(NativeWeatherLocationsCodec.ZERO_UUID, watchSetUuid, watchSeqUuid, watchAddedUuid)) {
            uuidBuf.putLong(u.getMostSignificantBits());
            uuidBuf.putLong(u.getLeastSignificantBits());
        }
        ByteArrayOutputStream constants = new ByteArrayOutputStream();
        writeFieldBytes(constants, 1, uuidBuf.array());
        writeFieldString(constants, 2, "otherSettings"); // index 0
        writeFieldString(constants, 2, "savedLocations"); // index 1
        writeFieldVarint(constants, 99, 12345L); // unknown varint field

        // Proto_Set: version has watchSetUuid -> [0, 2); timestamp counter=4; insertion has register.ts=9 and addedBy=[5, 6).
        ByteArrayOutputStream set = new ByteArrayOutputStream();
        writeFieldVarint(set, 1, 1L);
        writeFieldBytes(set, 2, singleVersion(1, 0, 2));
        ByteArrayOutputStream setTs = new ByteArrayOutputStream();
        writeFieldVarint(setTs, 1, 1L);
        writeFieldVarint(setTs, 2, 4L);
        writeFieldBytes(set, 3, setTs.toByteArray());
        // insertion element
        ByteArrayOutputStream regTs = new ByteArrayOutputStream();
        writeFieldVarint(regTs, 1, 1L);
        writeFieldVarint(regTs, 2, 9L);
        ByteArrayOutputStream reg = new ByteArrayOutputStream();
        writeFieldBytes(reg, 1, regTs.toByteArray());
        ByteArrayOutputStream val = new ByteArrayOutputStream();
        writeFieldBytes(val, 1, reg.toByteArray());
        ByteArrayOutputStream elem = new ByteArrayOutputStream();
        writeFieldBytes(elem, 2, val.toByteArray());
        writeFieldBytes(elem, 3, singleVersion(1, 5, 1));
        writeFieldBytes(set, 4, elem.toByteArray());
        writeFieldFixed64(set, 77, 0x0102030405060708L); // unknown fixed64

        // Proto_Sequence: version=[0,3) for watchSeqUuid(2), addedByVersion=[0,3) for watchAddedUuid(3).
        ByteArrayOutputStream seq = new ByteArrayOutputStream();
        writeFieldBytes(seq, 4, singleVersion(2, 0, 3));
        writeFieldBytes(seq, 5, singleVersion(3, 0, 3));
        writeFieldFixed32(seq, 88, 0x11223344); // unknown fixed32

        // Proto_OrderedSet: timestamp with counter omitted (0!).
        ByteArrayOutputStream orderTs = new ByteArrayOutputStream();
        writeFieldVarint(orderTs, 1, 1L);
        ByteArrayOutputStream orderedSet = new ByteArrayOutputStream();
        writeFieldBytes(orderedSet, 1, set.toByteArray());
        writeFieldBytes(orderedSet, 2, seq.toByteArray());
        writeFieldBytes(orderedSet, 3, orderTs.toByteArray());
        writeFieldVarint(orderedSet, 4, 1L);

        ByteArrayOutputStream savedCrdt = new ByteArrayOutputStream();
        writeFieldBytes(savedCrdt, 9, orderedSet.toByteArray());

        // Proto_Struct: field 1 = [0, 1], field 2 = [dummy, savedCrdt].
        ByteArrayOutputStream struct = new ByteArrayOutputStream();
        writeFieldBytes(struct, 1, new byte[] {0, 1});
        writeFieldBytes(struct, 2, new byte[] {0x08, 0x01});
        writeFieldBytes(struct, 2, savedCrdt.toByteArray());

        ByteArrayOutputStream crdt = new ByteArrayOutputStream();
        writeFieldBytes(crdt, 4, struct.toByteArray());

        ByteArrayOutputStream doc = new ByteArrayOutputStream();
        doc.writeBytes(new byte[] {'c', 'r', 'd', 't', 5, 0, 0, 0});
        writeFieldBytes(doc, 1, crdt.toByteArray());
        writeFieldBytes(doc, 6, constants.toByteArray());
        writeFieldBytes(doc, 55, new byte[] {1, 2, 3}); // unknown bytes field
        return doc.toByteArray();
    }

    private static byte[] singleVersion(int uuidIdx, long delta, long len) {
        ByteArrayOutputStream runs = new ByteArrayOutputStream();
        NativeWeatherLocationsCodec.writeVarint(runs, delta);
        NativeWeatherLocationsCodec.writeVarint(runs, len);
        ByteArrayOutputStream rle = new ByteArrayOutputStream();
        writeFieldBytes(rle, 2, runs.toByteArray());
        ByteArrayOutputStream ver = new ByteArrayOutputStream();
        ByteArrayOutputStream u = new ByteArrayOutputStream();
        NativeWeatherLocationsCodec.writeVarint(u, uuidIdx);
        writeFieldBytes(ver, 1, u.toByteArray());
        writeFieldBytes(ver, 2, rle.toByteArray());
        return ver.toByteArray();
    }

    private static void writeFieldVarint(ByteArrayOutputStream out, int field, long value) {
        NativeWeatherLocationsCodec.writeVarint(out, ((long) field << 3));
        NativeWeatherLocationsCodec.writeVarint(out, value);
    }

    private static void writeFieldBytes(ByteArrayOutputStream out, int field, byte[] value) {
        NativeWeatherLocationsCodec.writeVarint(out, ((long) field << 3) | 2L);
        NativeWeatherLocationsCodec.writeVarint(out, value.length);
        out.writeBytes(value);
    }

    private static void writeFieldString(ByteArrayOutputStream out, int field, String value) {
        writeFieldBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeFieldFixed64(ByteArrayOutputStream out, int field, long value) {
        NativeWeatherLocationsCodec.writeVarint(out, ((long) field << 3) | 1L);
        for (int i = 0; i < 8; i++) {
            out.write((int) ((value >>> (8 * i)) & 0xff));
        }
    }

    private static void writeFieldFixed32(ByteArrayOutputStream out, int field, int value) {
        NativeWeatherLocationsCodec.writeVarint(out, ((long) field << 3) | 5L);
        for (int i = 0; i < 4; i++) {
            out.write((value >>> (8 * i)) & 0xff);
        }
    }

    private static byte[] fromHex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        return DurableFileIo.toLowerHex(digest);
    }
}
