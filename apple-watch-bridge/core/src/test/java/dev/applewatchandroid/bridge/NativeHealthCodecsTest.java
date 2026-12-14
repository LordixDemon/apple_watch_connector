package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class NativeHealthCodecsTest {

    private static final String SAMPLE = "0a12 0a10 000102030405060708090a0b0c0d0e0f 1000"
            + " 190000000000000000 21000000000000f03f";
    private static final String RESTORE_ID = "00112233445566778899aabbccddeeff";
    private static final UUID RESTORE_UUID = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final Instant NOW = Instant.parse("2026-12-01T15:00:00Z");
    private static final double TODAY_START_REF =
            Instant.parse("2026-12-01T00:00:00Z").getEpochSecond()
                    - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;

    private static NativeHealthChangesCodec.Node read(NativeHealthChangesCodec.Schema schema, String wire) {
        return NativeHealthChangesCodec.decode(schema, BridgeTestBytes.hex(wire));
    }

    private static NativeHealthChangesCodec.Node authRequest(String text) {
        return read(NativeHealthChangesCodec.Schema.AUTHORIZATION_REQUEST, text);
    }

    private static NativeHealthChangesCodec.Node restoreNode(String value) {
        return read(NativeHealthChangesCodec.Schema.ACTIVATION_RESTORE, value);
    }

    // --- NativeHealthAuthorizationCodecTest ---

    @Test
    public void requestHasApplicationCorrelationAndFullWidthTypeCodes() {
        // Exact native tags:1 app,2 request UUID bytes,10 read int64s,11 write int64s.
        try (var node = authRequest("0a056e65742e78 12020001 508080808010 50ffffffffffffffffff01 5800")) {
            assertEquals("net.x", node.string(1));
            assertArrayEquals(BridgeTestBytes.hex("0001"), node.bytes(2));
            assertEquals(List.of(4294967296L, -1L), node.int64s(10));
            assertEquals(List.of(0L), node.int64s(11));
            assertThrows(UnsupportedOperationException.class, () -> node.int64s(10).clear());
            assertThrows(IllegalArgumentException.class, () -> node.int32(10));
        }
    }

    @Test
    public void nativeReaderAcceptsPackedUnpackedAndMixedOrder() {
        try (var node = authRequest("5001 5206808080801002 5003 5a020004 5805")) {
            assertEquals(List.of(1L, 4294967296L, 2L, 3L), node.int64s(10));
            assertEquals(List.of(0L, 4L, 5L), node.int64s(11));
        }
        try (var node = authRequest("5200")) {
            assertTrue(node.int64s(10).isEmpty());
        }
    }

    @Test
    public void responsePromptIsNotAHealthPermissionGrant() {
        try (var node = read(NativeHealthChangesCodec.Schema.AUTHORIZATION_RESPONSE,
                "0a056e65742e78 120100 5000 5a04486f7374 6200")) {
            assertEquals(Boolean.FALSE, node.bool(10));
            assertEquals("Host", node.string(11));
            assertEquals("", node.string(12));
        }
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.AUTHORIZATION_RESPONSE, new byte[0])) {
            assertNull(node.bool(10));
            assertNull(node.string(11));
            assertNull(node.string(12));
        }
    }

    @Test
    public void idsHeaderAndResponseContextSelectDistinctAuthorizationSchemas() {
        try (var incoming = NativeHealthSyncCodec.decodePlaintext(BridgeTestBytes.hex("0300020a056e65742e785001"), false);
             var request = incoming.authorization();
             var reply = NativeHealthSyncCodec.decodePlaintext(BridgeTestBytes.hex("03005001"), true);
             var response = reply.authorization();
             var done = NativeHealthSyncCodec.decodePlaintext(BridgeTestBytes.hex("0400005200"), false);
             var complete = done.authorization()) {
            assertEquals(NativeHealthChangesCodec.Schema.AUTHORIZATION_REQUEST, request.schema);
            assertEquals(List.of(1L), request.int64s(10));
            assertEquals(Boolean.TRUE, response.bool(10));
            assertEquals(NativeHealthChangesCodec.Schema.AUTHORIZATION_COMPLETE, complete.schema);
            assertEquals("", complete.string(10));
        }
        try (var unsupported = NativeHealthSyncCodec.decodePlaintext(BridgeTestBytes.hex("0400"), true)) {
            assertThrows(IllegalArgumentException.class, unsupported::authorization);
        }
    }

    @Test
    public void invalidPackedIntegersAndKnownFieldsFailWithoutPartialRecords() {
        for (String text : new String[]{"520180", "520affffffffffffffffff02", "510000000000000000",
                "52050102", "0a01ff", "0a000a00", "12001200", "00"}) {
            assertThrows(text, IllegalArgumentException.class, () -> authRequest(text));
        }
        for (String text : new String[]{"5002", "50015000", "5a01ff"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> read(NativeHealthChangesCodec.Schema.AUTHORIZATION_RESPONSE, text));
        }
    }

    @Test
    public void repeatedPackedCountsAndGlobalBudgetCannotBeEvaded() {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.writeBytes(BridgeTestBytes.hex("52ff1f"));
        for (int i = 0; i < 4095; i++) {
            wire.write(1);
        }
        wire.writeBytes(BridgeTestBytes.hex("5aff1f"));
        for (int i = 0; i < 4095; i++) {
            wire.write(1);
        }
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.AUTHORIZATION_REQUEST, wire.toByteArray())) {
            assertEquals(4095, node.int64s(10).size());
            assertEquals(4095, node.int64s(11).size());
        }
        for (int i = 8192; i <= NativeHealthSyncCodec.MAX_FIELDS; i++) {
            wire.writeBytes(BridgeTestBytes.hex("a00101"));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.AUTHORIZATION_REQUEST, wire.toByteArray()));
        wire.reset();
        wire.writeBytes(BridgeTestBytes.hex("528120"));
        for (int i = 0; i < 4097; i++) {
            wire.write(1);
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.AUTHORIZATION_REQUEST, wire.toByteArray()));
    }

    @Test
    public void closeRevokesApplicationAndTypeAccessWithoutChangingCallerCopies() {
        var node = authRequest("0a056e65742e78 120101 5001");
        byte[] id = node.bytes(2);
        var types = node.int64s(10);
        node.close();
        node.close();
        assertArrayEquals(BridgeTestBytes.hex("01"), id);
        assertEquals(List.of(1L), types);
        assertThrows(IllegalStateException.class, () -> node.string(1));
        assertThrows(IllegalStateException.class, () -> node.int64s(10));
    }

    // --- NativeHealthChangesCodecTest ---

    @Test
    public void nativeChangeKeepsFullWidthAnchorsAndOpaqueObjectData() {
        // Tags/types from HealthDaemon23S303 writeTo/readFrom, independent literal wire fixture.
        try (var node = read(NativeHealthChangesCodec.Schema.CHANGE,
                "0807 108080808010 18ffffffffffffffffff01 220300ff80 2200 3000 388180808010 4001")) {
            assertEquals(Integer.valueOf(7), node.int32(1));
            assertEquals(Long.valueOf(4294967296L), node.int64(2));
            assertEquals(Long.valueOf(-1L), node.int64(3));
            assertEquals(Long.valueOf(4294967297L), node.int64(7));
            assertEquals(Boolean.FALSE, node.bool(6));
            assertEquals(Boolean.TRUE, node.bool(8));
            assertEquals(2, node.byteCount(4));
            assertArrayEquals(BridgeTestBytes.hex("00ff80"), node.bytesAt(4, 0));
            assertArrayEquals(new byte[0], node.bytesAt(4, 1));
            byte[] copy = node.bytesAt(4, 0);
            copy[0] = 99;
            assertEquals(0, node.bytesAt(4, 0)[0]);
        }
    }

    @Test
    public void changeSetAndStatusParseNativeEntityAndAnchorHierarchy() {
        try (var set = read(NativeHealthChangesCodec.Schema.CHANGE_SET,
                "0a0f 2a0d 0807 1000 1a07 0a03e29883 1000 12020001 19000000000000f83f 2200 2800")) {
            var change = set.children(1).get(0);
            var anchor = change.children(5).get(0);
            var entity = anchor.children(3).get(0);
            assertEquals(Integer.valueOf(7), anchor.int32(1));
            assertEquals(Long.valueOf(0), anchor.int64(2));
            assertEquals("☃", entity.string(1));
            assertEquals(Long.valueOf(0), entity.int64(2));
            assertArrayEquals(BridgeTestBytes.hex("0001"), set.bytes(2));
            assertEquals(1.5, set.doubleValue(3), 0);
            assertArrayEquals(new byte[0], set.bytes(4));
            assertEquals(Integer.valueOf(0), set.int32(5));
        }
        try (var status = read(NativeHealthChangesCodec.Schema.STATUS, "0802 1208 0807 108080808010")) {
            assertEquals(Integer.valueOf(2), status.int32(1));
            assertEquals(Long.valueOf(4294967296L), status.children(2).get(0).int64(2));
        }
    }

    @Test
    public void absentValuesStayAbsentAndPresentZeroStaysPresent() {
        try (var empty = read(NativeHealthChangesCodec.Schema.CHANGE, "");
             var zero = read(NativeHealthChangesCodec.Schema.CHANGE, "0800 1000 3000 4000 4a00 5200")) {
            assertNull(empty.int32(1));
            assertNull(empty.int64(2));
            assertNull(empty.bool(6));
            assertTrue(empty.children(9).isEmpty());
            assertNull(empty.bytes(10));
            assertEquals(Integer.valueOf(0), zero.int32(1));
            assertEquals(Long.valueOf(0), zero.int64(2));
            assertEquals(Boolean.FALSE, zero.bool(6));
            assertEquals(1, zero.children(9).size());
            assertArrayEquals(new byte[0], zero.bytes(10));
        }
        try (var signed = read(NativeHealthChangesCodec.Schema.STATUS, "08ffffffffffffffffff01")) {
            assertEquals(Integer.valueOf(-1), signed.int32(1));
        }
    }

    @Test
    public void unknownFieldsRemainInOriginalWithoutInventingSemantics() {
        byte[] original = BridgeTestBytes.hex("a00101 a9010102030405060708 b201020001 bd0101020304");
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE, original)) {
            assertEquals(4, node.unknownFields());
            assertArrayEquals(original, node.original());
            original[0] = 0;
            assertNotEquals(0, node.original()[0]);
            assertThrows(IllegalArgumentException.class, () -> node.int64(1));
        }
    }

    @Test
    public void invalidKnownFieldsRejectTheWholeTree() {
        for (String value : new String[]{"08010802", "0a00", "1080", "088080808010", "3002", "2a0100",
                "220500", "4a0100", "40014000", "00", "0b", "18ffffffffffffffffff02"}) {
            assertThrows(value, IllegalArgumentException.class,
                    () -> read(NativeHealthChangesCodec.Schema.CHANGE, value));
        }
        for (String value : new String[]{"0a02c328", "0a03eda080", "0a017f0a017f", "10001001"}) {
            assertThrows(value, IllegalArgumentException.class,
                    () -> read(NativeHealthChangesCodec.Schema.ENTITY_IDENTIFIER, value));
        }
        assertThrows(IllegalArgumentException.class, () -> read(NativeHealthChangesCodec.Schema.CHANGE_SET, "190001"));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.CHANGE_SET, new byte[NativeHealthSyncCodec.MAX_BYTES + 1]));
    }

    @Test
    public void aggregateNestedBudgetAndRepeatedItemLimitAreIndependent() {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        // Independent per-list and shared nested limits: 4096 * (1 outer + 15 inner).
        for (int i = 0; i < 4096; i++) {
            wire.writeBytes(BridgeTestBytes.hex("0a2d"));
            for (int j = 0; j < 15; j++) {
                wire.writeBytes(BridgeTestBytes.hex("a00101"));
            }
        }
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE_SET, wire.toByteArray())) {
            assertEquals(4096, node.children(1).size());
        }
        wire.reset();
        for (int i = 0; i < 4096; i++) {
            wire.writeBytes(BridgeTestBytes.hex("0a30"));
            for (int j = 0; j < 16; j++) {
                wire.writeBytes(BridgeTestBytes.hex("a00101"));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.CHANGE_SET, wire.toByteArray()));
        wire.reset();
        for (int i = 0; i < 4097; i++) {
            wire.writeBytes(BridgeTestBytes.hex("0a00"));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.CHANGE_SET, wire.toByteArray()));
    }

    @Test
    public void parentCloseInvalidatesChildrenAndOwnedCopiesRemainIndependent() {
        var parent = read(NativeHealthChangesCodec.Schema.CHANGE_SET, "0a022200");
        var child = parent.children(1).get(0);
        byte[] copy = child.original();
        assertThrows(UnsupportedOperationException.class, () -> parent.children(1).clear());
        parent.close();
        parent.close();
        assertArrayEquals(BridgeTestBytes.hex("2200"), copy);
        assertThrows(IllegalStateException.class, child::original);
        assertThrows(IllegalStateException.class, () -> parent.children(1));
    }

    @Test
    public void envelopeIntegrationPreservesAbsenceAndRawDoubleBits() {
        try (var envelope = NativeHealthSyncCodec.decodeEnvelope(BridgeTestBytes.hex("3a022800 42020800"));
             var changes = envelope.changeSet();
             var status = envelope.status()) {
            assertEquals(Integer.valueOf(0), changes.int32(5));
            assertEquals(Integer.valueOf(0), status.int32(1));
        }
        try (var envelope = NativeHealthSyncCodec.decodeEnvelope(new byte[0])) {
            assertNull(envelope.changeSet());
            assertNull(envelope.status());
        }
        try (var node = read(NativeHealthChangesCodec.Schema.CHANGE_SET, "190000000000000080")) {
            assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(node.doubleValue(3)));
        }
    }

    // --- NativeHealthObjectCodecTest ---

    @Test
    public void entityNamespaceOverridesLegacyObjectType() {
        for (String fixture : new String[]{"0802 4a02100b", "080a 4a02100d", "080a 4a021004", "0802 4a021010"}) {
            try (var change = read(NativeHealthChangesCodec.Schema.CHANGE, fixture)) {
                var expected = switch (change.children(9).get(0).int64(2).intValue()) {
                    case 11 -> NativeHealthChangesCodec.Schema.SOURCE;
                    case 13 -> NativeHealthChangesCodec.Schema.DEVICE;
                    case 4 -> NativeHealthChangesCodec.Schema.OBJECT_COLLECTION;
                    default -> NativeHealthChangesCodec.Schema.DOMAIN_DICTIONARY;
                };
                assertEquals(expected, NativeHealthObjectCodec.schemaFor(change));
            }
        }
    }

    @Test
    public void presentUnknownOrEmptySchemaNeverFallsBack() {
        for (String fixture : new String[]{"080a 4a00", "080a 4a040a00100b", "080a 4a021063",
                "080a 4a06108b80808010", "080a 4a04100b1800", "080a 4a070a0378797a100b"}) {
            try (var change = read(NativeHealthChangesCodec.Schema.CHANGE, fixture)) {
                assertNull(NativeHealthObjectCodec.schemaFor(change));
            }
        }
    }

    @Test
    public void absentIdentifierUsesNativeLegacyTypes() {
        try (var source = read(NativeHealthChangesCodec.Schema.CHANGE, "080a");
             var samples = read(NativeHealthChangesCodec.Schema.CHANGE, "0801");
             var missing = read(NativeHealthChangesCodec.Schema.CHANGE, "")) {
            assertEquals(NativeHealthChangesCodec.Schema.SOURCE, NativeHealthObjectCodec.schemaFor(source));
            assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, NativeHealthObjectCodec.schemaFor(samples));
            assertNull(NativeHealthObjectCodec.schemaFor(missing));
        }
    }

    @Test
    public void nestedCollectionsAreNotIndividualObjectDataSamples() {
        try (var collection = read(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION,
                "1a2c 0a28 " + SAMPLE + " 1000 2233 0a28 " + SAMPLE + " 110000000000000000")) {
            var counts = NativeHealthObjectCodec.counts(collection);
            assertEquals(1, counts.categorySamples());
            assertEquals(1, counts.quantitySamples());
            assertEquals(2, counts.completeSampleHeaders());
            assertEquals(0, counts.opaqueChildren());
            var sample = collection.children(4).get(0).children(1).get(0);
            var header = NativeHealthObjectCodec.header(sample);
            assertEquals(UUID.fromString("00010203-0405-0607-0809-0a0b0c0d0e0f"), header.uuid());
            assertEquals(Long.valueOf(0), header.dataType());
            assertTrue(header.structurallyComplete());
            assertEquals(Double.valueOf(0), collection.children(4).get(0).doubleValue(2));
            assertNull(collection.children(4).get(0).doubleValue(3));
            assertNull(collection.children(4).get(0).string(4));
            assertFalse(header.toString().contains(header.uuid().toString()));
        }
    }

    @Test
    public void incompleteUuidAndNonfiniteOrInvertedDatesStayUnusable() {
        for (String fixture : new String[]{"", "0a030a0100 1000 190000000000000000 210000000000000000",
                SAMPLE.replace("21000000000000f03f", "21000000000000f0bf"),
                SAMPLE.replace("190000000000000000", "19000000000000f87f")}) {
            try (var sample = read(NativeHealthChangesCodec.Schema.SAMPLE, fixture)) {
                assertFalse(NativeHealthObjectCodec.header(sample).structurallyComplete());
            }
        }
    }

    @Test
    public void nativeFullWidthFieldsAndDatesPreservePresence() {
        try (var source = read(NativeHealthChangesCodec.Schema.SOURCE, "208080808010 310000000000000000 3800");
             var sample = read(NativeHealthChangesCodec.Schema.SAMPLE, "108180808010");
             var quantity = read(NativeHealthChangesCodec.Schema.QUANTITY_SAMPLE, "308080808010 51000000000000f83f")) {
            assertEquals(Long.valueOf(4294967296L), source.int64(4));
            assertEquals(Double.valueOf(0), source.doubleValue(6));
            assertEquals(Boolean.FALSE, source.bool(7));
            assertNull(source.string(1));
            assertEquals(Long.valueOf(4294967297L), sample.int64(2));
            assertEquals(Long.valueOf(4294967296L), quantity.int64(6));
            assertEquals(Double.valueOf(1.5), quantity.doubleValue(10));
        }
    }

    @Test
    public void opaqueCollectionsAndNestedUnknownsAreCountedSeparately() {
        byte[] original = BridgeTestBytes.hex("320300ff80 920100 a2010410016001 c2010100");
        try (var collection = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, original)) {
            var counts = NativeHealthObjectCodec.counts(collection);
            assertEquals(2, counts.opaqueChildren());
            assertEquals(3, counts.unknownFields());
            assertArrayEquals(original, collection.original());
        }
    }

    @Test
    public void decodesWorkoutCollectionAndActivityLabelsWithIndoorWalkMetadata() {
        try (var entityFive = read(NativeHealthChangesCodec.Schema.CHANGE, "4a021005");
             var legacyThree = read(NativeHealthChangesCodec.Schema.CHANGE, "0803")) {
            assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, NativeHealthObjectCodec.schemaFor(entityFive));
            assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, NativeHealthObjectCodec.schemaFor(legacyThree));
        }
        // METADATA_PAIR: key="HKIndoorWorkout" (15B), int64(4)=1
        byte[] indoorPair = BridgeTestBytes.hex("0a0f 484b496e646f6f72576f726b6f7574 2001");
        byte[] metadataDict = BridgeTestProto.fieldBytes(1, indoorPair);
        byte[] healthObject = BridgeTestBytes.concat(BridgeTestBytes.hex("0a10 000102030405060708090a0b0c0d0e0f"), BridgeTestProto.fieldBytes(2, metadataDict));
        byte[] sample = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, healthObject), BridgeTestBytes.hex("104f 190000000000000000 21000000000000f03f"));
        // HDCodableWorkout: sample(1), type=52 Walking(2), duration=120.0(4), energy=100.0(5), distance=500.0(6), basal=25.0(9)
        byte[] workout = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, sample),
                BridgeTestBytes.hex("1034 210000000000005e40 290000000000005940 310000000000407f40 490000000000003940"));
        byte[] collectionWire = BridgeTestProto.fieldBytes(5, workout);
        try (var collection = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, collectionWire)) {
            var counts = NativeHealthObjectCodec.counts(collection);
            assertEquals(1, counts.workoutSamples());
            assertEquals(1, counts.completeSampleHeaders());
            assertEquals(0, counts.opaqueChildren());
            assertEquals(0, counts.unknownFields());
            var summary = NativeHealthWorkoutCatalog.summarize(collection.children(5).get(0));
            assertEquals(Long.valueOf(52L), summary.activityType());
            assertEquals("Indoor Walk", summary.activityLabel());
            assertEquals(Double.valueOf(120.0), summary.durationSeconds());
            assertEquals(Double.valueOf(100.0), summary.totalEnergyBurnedKcal());
            assertEquals(Double.valueOf(500.0), summary.totalDistanceMeters());
            assertEquals(Double.valueOf(25.0), summary.totalBasalEnergyBurnedKcal());
            assertEquals("Health workout summary (values withheld)", summary.toString());
        }
        // Outdoor Walk (HKIndoorWorkout=0) and other standard/unknown activity labels
        byte[] outdoorDict = BridgeTestProto.fieldBytes(1, BridgeTestBytes.hex("0a0f 484b496e646f6f72576f726b6f7574 2000"));
        try (var dict = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.METADATA_DICTIONARY, outdoorDict)) {
            assertEquals("Outdoor Walk", NativeHealthWorkoutCatalog.label(52L, dict));
            assertEquals("Running", NativeHealthWorkoutCatalog.label(37L, dict));
            assertEquals("Other", NativeHealthWorkoutCatalog.label(3000L, null));
            assertEquals("Type 999", NativeHealthWorkoutCatalog.label(999L, null));
            assertEquals("Not reported", NativeHealthWorkoutCatalog.label(null, null));
        }
        // Negative workout duration rejected
        try (var bad = read(NativeHealthChangesCodec.Schema.WORKOUT, "1025 21000000000000f0bf")) {
            assertThrows(IllegalArgumentException.class, () -> NativeHealthWorkoutCatalog.summarize(bad));
        }
    }

    @Test
    public void wrongWireAndDuplicateMetadataRejectWithoutCoercion() {
        for (String fixture : new String[]{"0a00 0a00", "1900", "1202c328", "2200"}) {
            assertThrows(IllegalArgumentException.class, () -> read(NativeHealthChangesCodec.Schema.METADATA_PAIR, fixture));
        }
    }

    @Test
    public void objectCollectionChildrenShareBudgetAndLifetime() {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        for (int i = 0; i < 4096; i++) {
            wire.writeBytes(BridgeTestBytes.hex("1a2f0a2d"));
            for (int j = 0; j < 15; j++) {
                wire.writeBytes(BridgeTestBytes.hex("a00101"));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, wire.toByteArray()));
        var collection = read(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, "1a020a00");
        var child = collection.children(3).get(0);
        collection.close();
        assertThrows(IllegalStateException.class, () -> child.children(1));
    }

    @Test
    public void metadataRetainsNativeAlternativesWithoutInventedPrecedence() {
        try (var pair = read(NativeHealthChangesCodec.Schema.METADATA_PAIR,
                "0a016b 120176 190000000000000000 208080808010 29000000000000f83f"
                        + " 320c09000000000000004012016d 3a0200ff")) {
            assertEquals("k", pair.string(1));
            assertEquals("v", pair.string(2));
            assertEquals(Double.valueOf(0), pair.doubleValue(3));
            assertEquals(Long.valueOf(4294967296L), pair.int64(4));
            assertEquals(Double.valueOf(1.5), pair.doubleValue(5));
            assertEquals(Double.valueOf(2), pair.children(6).get(0).doubleValue(1));
            assertEquals("m", pair.children(6).get(0).string(2));
            assertArrayEquals(BridgeTestBytes.hex("00ff"), pair.bytes(7));
        }
    }

    @Test
    public void nativeDeviceProvenanceAndDefaultsHaveSeparateSchemas() {
        try (var device = read(NativeHealthChangesCodec.Schema.DEVICE, "0a016e 4a0100 510000000000000000 5a020a00 620162");
             var provenance = read(NativeHealthChangesCodec.Schema.PROVENANCE, "0a0131 1a0100 220101 2a0132 320133 3a0134 4000 4801 5002 5a0102");
             var defaults = read(NativeHealthChangesCodec.Schema.DOMAIN_DICTIONARY, "088080808010 120164 1a030a016b")) {
            assertEquals("n", device.string(1));
            assertEquals("b", device.string(12));
            assertEquals(Double.valueOf(0), device.doubleValue(10));
            assertArrayEquals(new byte[0], device.children(11).get(0).bytes(1));
            assertEquals("1", provenance.string(1));
            assertEquals(Integer.valueOf(0), provenance.int32(8));
            assertEquals(Integer.valueOf(2), provenance.int32(10));
            assertArrayEquals(BridgeTestBytes.hex("02"), provenance.bytes(11));
            assertEquals(Long.valueOf(4294967296L), defaults.int64(1));
            assertEquals("k", defaults.children(3).get(0).string(1));
            assertNull(defaults.children(3).get(0).doubleValue(2));
        }
    }

    @Test
    public void deletionAndSeriesAreNativeChildrenWithOptionalFields() {
        try (var collection = read(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, "4a2a0a28" + SAMPLE);
             var quantity = read(NativeHealthChangesCodec.Schema.QUANTITY_SAMPLE,
                     "621b09000000000000f03f110000000000000040190000000000000000")) {
            assertEquals(1, NativeHealthObjectCodec.counts(collection).deletedSamples());
            assertEquals(1, NativeHealthObjectCodec.counts(collection).completeSampleHeaders());
            var datum = quantity.children(12).get(0);
            assertEquals(Double.valueOf(1), datum.doubleValue(1));
            assertEquals(Double.valueOf(2), datum.doubleValue(2));
            assertEquals(Double.valueOf(0), datum.doubleValue(3));
            assertNull(quantity.doubleValue(2));
        }
    }

    @Test
    public void observedDefaultsAbsentZeroEmptyAndFullWidthAreDifferentKeys() {
        assertArrayEquals(BridgeTestBytes.hex("0000"), NativeHealthObjectCodec.defaultsObservationKey(null, null));
        assertArrayEquals(BridgeTestBytes.hex("01000000000000000000"), NativeHealthObjectCodec.defaultsObservationKey(0L, null));
        assertArrayEquals(BridgeTestBytes.hex("000100000000"), NativeHealthObjectCodec.defaultsObservationKey(null, ""));
        assertArrayEquals(BridgeTestBytes.hex("0100000001000000000100000003e29883"),
                NativeHealthObjectCodec.defaultsObservationKey(4294967296L, "☃"));
        assertFalse(Arrays.equals(NativeHealthObjectCodec.defaultsObservationKey(null, ""),
                NativeHealthObjectCodec.defaultsObservationKey(0L, "")));
    }

    // --- ActivityCache / ECG / WorkoutRoute / Anchor codecs ---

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
        byte[] entityId4 = BridgeTestProto.fieldVarint(2, 4L);
        byte[] nonSpecChange = BridgeTestBytes.concat(
                BridgeTestProto.fieldVarint(2, 0L),
                BridgeTestProto.fieldVarint(3, 42L),
                BridgeTestProto.fieldVarint(8, 1L),
                BridgeTestProto.fieldBytes(9, entityId4)
        );
        byte[] specChange = BridgeTestBytes.concat(
                BridgeTestProto.fieldVarint(2, 0L),
                BridgeTestProto.fieldVarint(3, 999L),
                BridgeTestProto.fieldVarint(6, 1L),
                BridgeTestProto.fieldBytes(9, entityId4)
        );
        byte[] changeSetWire = BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, nonSpecChange), BridgeTestProto.fieldBytes(1, specChange));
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
        byte[] cacheWire = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, encodeSample(cacheUuid, NativeHealthTypeCatalog.CODE_ACTIVITY_CACHE, TODAY_START_REF, TODAY_START_REF + 36000)),
                BridgeTestProto.fieldVarint(2, 817_776_000L),
                BridgeTestProto.fieldDouble(3, 540.0),   // energyBurned
                BridgeTestProto.fieldDouble(4, 42.0),    // briskMinutes
                BridgeTestProto.fieldDouble(5, 11.0),    // activeHours
                BridgeTestProto.fieldVarint(6, 9850L),   // stepCount
                BridgeTestProto.fieldDouble(7, 650.0),   // energyBurnedGoal
                BridgeTestProto.fieldDouble(8, 7200.0),  // distance
                BridgeTestProto.fieldVarint(22, 14L),    // flightsClimbed
                BridgeTestProto.fieldDouble(34, 30.0),   // briskMinutesGoal
                BridgeTestProto.fieldDouble(35, 12.0),   // activeHoursGoal
                BridgeTestProto.fieldVarint(44, 0L)      // paused=false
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
        byte[] appleEcgPayload = BridgeTestBytes.hex("0a1108011d0000fb421d000029c21d00009643110000000000008040");
        UUID ecgUuid = UUID.randomUUID();
        byte[] ecgWire = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, encodeSample(ecgUuid, NativeHealthTypeCatalog.CODE_ECG, TODAY_START_REF + 5000, TODAY_START_REF + 5030)),
                BridgeTestProto.fieldVarint(2, 3L),      // Sinus Rhythm
                BridgeTestProto.fieldDouble(3, 68.0),    // averageHeartRateInBPM
                BridgeTestProto.fieldBytes(4, appleEcgPayload),
                BridgeTestProto.fieldVarint(5, 1L)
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
        byte[] d1 = BridgeTestBytes.concat(BridgeTestProto.fieldDouble(1, wStart + 10), BridgeTestProto.fieldDouble(2, 37.3318), BridgeTestProto.fieldDouble(3, -122.0312), BridgeTestProto.fieldDouble(4, 10.0));
        byte[] d2 = BridgeTestBytes.concat(BridgeTestProto.fieldDouble(1, wStart + 600), BridgeTestProto.fieldDouble(2, 37.3350), BridgeTestProto.fieldDouble(3, -122.0280), BridgeTestProto.fieldDouble(4, 45.5));
        byte[] d3 = BridgeTestBytes.concat(BridgeTestProto.fieldDouble(1, wStart + 1200), BridgeTestProto.fieldDouble(2, 37.3390), BridgeTestProto.fieldDouble(3, -122.0250), BridgeTestProto.fieldDouble(4, 62.0));
        byte[] routeWire = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, encodeSample(routeUuid, NativeHealthTypeCatalog.CODE_WORKOUT_ROUTE, wStart, wEnd)),
                BridgeTestProto.fieldVarint(2, 1L),
                BridgeTestProto.fieldVarint(4, 1L),
                BridgeTestProto.fieldBytes(10, d1),
                BridgeTestProto.fieldBytes(10, d2),
                BridgeTestProto.fieldBytes(10, d3)
        );
        var route = NativeHealthLocationSeriesCodec.decode(routeWire);
        assertNotNull(route);
        assertEquals(3, route.totalPoints());
        assertEquals(52.0, route.elevationGainMeters(), 1e-6);

        // 4. Full Dashboard projection via HealthObservationRecord + Ultra metrics
        byte[] collection = BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(7, cacheWire),
                BridgeTestProto.fieldBytes(10, routeWire),
                BridgeTestProto.fieldBytes(22, ecgWire)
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
        byte[] healthObj = BridgeTestProto.fieldBytes(1, uuidBytes);
        return BridgeTestBytes.concat(
                BridgeTestProto.fieldBytes(1, healthObj),
                BridgeTestProto.fieldVarint(2, code),
                BridgeTestProto.fieldDouble(3, startRef),
                BridgeTestProto.fieldDouble(4, endRef)
        );
    }

    // --- NativeHealthRestoreCodecTest ---

    @Test
    public void nativeTagsRetainFullWidthSequenceSourceAndObliteratedOrder() {
        // Exact native writer tags, not a Watch capture. Sequence 2^32 must not become zero.
        try (var node = restoreNode("0a10" + RESTORE_ID + "108080808010180122056e65742e783210" + RESTORE_ID + "321000000000000000000000000000000000")) {
            var header = NativeHealthRestoreCodec.requireHeader(node);
            assertEquals(RESTORE_UUID, header.identifier());
            assertEquals(4294967296L, header.sequence());
            assertEquals(1, header.statusCode());
            assertEquals(NativeHealthRestoreCodec.Status.START, header.status());
            assertEquals("net.x", node.string(4));
            assertEquals(List.of(RESTORE_UUID, new UUID(0, 0)), header.obliterated());
            assertThrows(UnsupportedOperationException.class, () -> header.obliterated().clear());
        }
    }

    @Test
    public void requiredPresenceDiffersFromNativeDefaultStartAndZeroSequence() {
        for (String value : new String[]{"", "0a10" + RESTORE_ID + "1000", "0a10" + RESTORE_ID + "1801", "10001801"}) {
            try (var node = restoreNode(value)) {
                assertThrows(IllegalArgumentException.class, () -> NativeHealthRestoreCodec.requireHeader(node));
            }
        }
        try (var node = restoreNode("0a10" + RESTORE_ID + "10001800")) {
            var header = NativeHealthRestoreCodec.requireHeader(node);
            assertEquals(0L, header.sequence());
            assertEquals(NativeHealthRestoreCodec.Status.UNKNOWN, header.status());
        }
    }

    @Test
    public void statusesRemainDistinctAndUnknownIsNotFinished() {
        var meanings = List.of(NativeHealthRestoreCodec.Status.START, NativeHealthRestoreCodec.Status.FINISHED,
                NativeHealthRestoreCodec.Status.ABORT, NativeHealthRestoreCodec.Status.UNKNOWN);
        int[] codes = {1, 2, 3, 99};
        for (int i = 0; i < codes.length; i++) {
            try (var node = restoreNode("0a10" + RESTORE_ID + "100018" + String.format("%02x", codes[i]))) {
                var header = NativeHealthRestoreCodec.requireHeader(node);
                assertEquals(codes[i], header.statusCode());
                assertEquals(meanings.get(i), header.status());
            }
        }
        try (var node = restoreNode("0a10" + RESTORE_ID + "10ffffffffffffffffff0118ffffffffffffffffff01")) {
            var header = NativeHealthRestoreCodec.requireHeader(node);
            assertEquals(-1L, header.sequence());
            assertEquals(-1, header.statusCode());
            assertEquals(NativeHealthRestoreCodec.Status.UNKNOWN, header.status());
        }
    }

    @Test
    public void malformedRequiredAndObliteratedUuidsAreRejected() {
        for (String value : new String[]{"0a0010001801", "0a010010001801", "0a10" + RESTORE_ID + "100018013200",
                "0a10" + RESTORE_ID + "10001801320100"}) {
            try (var node = restoreNode(value)) {
                assertThrows(IllegalArgumentException.class, () -> NativeHealthRestoreCodec.requireHeader(node));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.uuid(new byte[17]));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.uuid(null));
    }

    @Test
    public void knownDuplicateWireUtf8AndOverflowFailuresAreAtomic() {
        for (String value : new String[]{"0a000a00", "10001001", "18011802", "22002200", "0801", "1200",
                "1a00", "2001", "3001", "2201ff", "1080", "188080808010"}) {
            assertThrows(value, IllegalArgumentException.class, () -> restoreNode(value));
        }
    }

    @Test
    public void unknownFieldIsRetainedWithoutInventingRestoreMeaning() {
        byte[] input = BridgeTestBytes.hex("0a10" + RESTORE_ID + "100018022a020001");
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.ACTIVATION_RESTORE, input)) {
            assertEquals(1, node.unknownFields());
            assertArrayEquals(input, node.original());
            assertEquals(NativeHealthRestoreCodec.Status.FINISHED, NativeHealthRestoreCodec.requireHeader(node).status());
        }
    }

    @Test
    public void identityRequiresTwoNativeHealthUuidsAndExplicitVersion() {
        try (var envelope = NativeHealthSyncCodec.decodeEnvelope(BridgeTestBytes.hex("10121a10" + RESTORE_ID + "221000000000000000000000000000000000"))) {
            var identity = envelope.requireIdentity();
            assertEquals(18, identity.version());
            assertEquals(RESTORE_UUID, identity.persistent());
            assertEquals(new UUID(0, 0), identity.health());
        }
        for (String value : new String[]{"1a10" + RESTORE_ID + "2210" + RESTORE_ID, "10121a10" + RESTORE_ID, "10121a002210" + RESTORE_ID}) {
            try (var envelope = NativeHealthSyncCodec.decodeEnvelope(BridgeTestBytes.hex(value))) {
                assertThrows(IllegalArgumentException.class, envelope::requireIdentity);
            }
        }
    }

    @Test
    public void envelopeOwnsRecordAndClosingRevokesDecodeWithoutMutatingCopies() {
        String record = "0a10" + RESTORE_ID + "10001801";
        var envelope = NativeHealthSyncCodec.decodeEnvelope(BridgeTestBytes.hex("10121a10" + RESTORE_ID + "2210" + RESTORE_ID + "4a16" + record));
        byte[] copy = envelope.bytes(9);
        var node = envelope.restore();
        var header = NativeHealthRestoreCodec.requireHeader(node);
        envelope.close();
        envelope.close();
        assertArrayEquals(BridgeTestBytes.hex(record), copy);
        assertThrows(IllegalStateException.class, envelope::restore);
        assertThrows(IllegalStateException.class, envelope::requireIdentity);
        assertEquals(RESTORE_UUID, header.identifier());
        node.close();
        assertThrows(IllegalStateException.class, () -> NativeHealthRestoreCodec.requireHeader(node));
        try (var wrong = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.STATUS, new byte[0])) {
            assertThrows(IllegalArgumentException.class, () -> NativeHealthRestoreCodec.requireHeader(wrong));
        }
    }

    @Test
    public void repeatedObliteratedIdentitiesHaveBoundedWork() {
        var wire = new ByteArrayOutputStream();
        wire.writeBytes(BridgeTestBytes.hex("0a10" + RESTORE_ID + "10001801"));
        for (int i = 0; i < 4096; i++) {
            wire.writeBytes(BridgeTestBytes.hex("3210" + RESTORE_ID));
        }
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.ACTIVATION_RESTORE, wire.toByteArray())) {
            assertEquals(4096, NativeHealthRestoreCodec.requireHeader(node).obliterated().size());
        }
        wire.writeBytes(BridgeTestBytes.hex("3210" + RESTORE_ID));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(
                NativeHealthChangesCodec.Schema.ACTIVATION_RESTORE, wire.toByteArray()));
    }

    // --- NativeHealthStartWorkoutCodecTest ---

    @Test
    public void encodesMessageId8DefaultPriorityWorkoutPlanAndMirroredStart() throws Exception {
        UUID reqId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        UUID workoutId = UUID.fromString("6e65df0b-a6b3-44b6-9920-cad14e008ced");

        // Primary compact wakeup uses Field 4 (55-byte WorkoutPlan) with priority=1 matching iOS 26.2 HDNanoSyncManager
        byte[] planFrame = NativeHealthStartWorkoutCodec.encodeWorkoutPlanHeartRateRequest(reqId, workoutId);
        assertEquals(8, planFrame[0] & 0xff);
        assertEquals(0, planFrame[1] & 0xff);
        assertEquals(1, planFrame[2] & 0xff);
        assertTrue(planFrame.length < 120);
        try (var decoded = NativeHealthSyncCodec.decodePlaintext(planFrame, false)) {
            assertEquals(8, decoded.messageId);
            assertFalse(decoded.response);
            var reader = new NativeHealthSyncCodec.Reader(decoded.protobuf());
            String seenReq = null;
            byte[] seenPlan = null;
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == 2) {
                    seenReq = new String(reader.bytes(), StandardCharsets.UTF_8);
                } else if (field == 4 && wire == 2) {
                    seenPlan = reader.bytes();
                } else {
                    reader.skip(tag);
                }
            }
            assertEquals("AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE", seenReq);
            assertNotNull(seenPlan);
            assertEquals(55, seenPlan.length);
            assertEquals(0x4a, seenPlan[0] & 0xff);
            assertEquals(0x24, seenPlan[1] & 0xff);
        }

        byte[] frame = NativeHealthStartWorkoutCodec.encodeMirroredStartHeartRateRequest(reqId, workoutId, 818457512.125);
        assertTrue(frame.length > 500);
        // Header: msgId=8 (little-endian), priority=1 (default)
        assertEquals(8, frame[0] & 0xff);
        assertEquals(0, frame[1] & 0xff);
        assertEquals(1, frame[2] & 0xff);

        try (var decoded = NativeHealthSyncCodec.decodePlaintext(frame, false)) {
            assertEquals(8, decoded.messageId);
            assertFalse(decoded.response);
            byte[] pb = decoded.protobuf();
            var reader = new NativeHealthSyncCodec.Reader(pb);
            String seenReq = null;
            String seenApp = null;
            byte[] seenMirrored = null;
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == 2) {
                    seenReq = new String(reader.bytes(), StandardCharsets.UTF_8);
                } else if (field == 2 && wire == 2) {
                    seenApp = new String(reader.bytes(), StandardCharsets.UTF_8);
                } else if (field == 5 && wire == 2) {
                    seenMirrored = reader.bytes();
                } else {
                    reader.skip(tag);
                }
            }
            assertEquals("AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE", seenReq);
            // Must NOT set field 2 (applicationIdentifier) so watchOS routes to WorkoutKitXPCService!
            assertNull(seenApp);
            assertNotNull(seenMirrored);
            String mirroredJson = new String(seenMirrored, StandardCharsets.UTF_8);
            assertTrue(mirroredJson.contains("\"contentType\":0"));
            assertTrue(mirroredJson.contains("\"startSource\":19"));
            assertTrue(mirroredJson.contains("\"contentData\":\""));
            int start = mirroredJson.indexOf("\"contentData\":\"") + 15;
            int end = mirroredJson.indexOf('"', start);
            byte[] persistenceBytes = Base64.getDecoder().decode(mirroredJson.substring(start, end));
            assertTrue(persistenceBytes.length > 1500);
            // Verify WOHealthBridgeProtoPersistence header: field 1 (version=1) & field 2 (type=2)
            assertEquals(0x08, persistenceBytes[0] & 0xff);
            assertEquals(0x01, persistenceBytes[1] & 0xff);
            assertEquals(0x10, persistenceBytes[2] & 0xff);
            assertEquals(0x02, persistenceBytes[3] & 0xff);
        }

        // Verify exact 55-byte WorkoutPlan binary layout matches Apple iOS 26.2 WorkoutKit
        byte[] plan = NativeHealthStartWorkoutCodec.encodeWorkoutPlanBinary(workoutId);
        assertEquals(55, plan.length);
        assertEquals(0x4a, plan[0] & 0xff);
        assertEquals(0x24, plan[1] & 0xff);
    }

    @Test
    public void decodesSuccessAndErrorStartWorkoutAppResponses() {
        byte[] successPb = new byte[]{
                0x0a, 0x04, 'A', 'B', 'C', 'D',
                0x10, 0x01
        };
        var ok = NativeHealthStartWorkoutCodec.decodeResponse(successPb);
        assertEquals("ABCD", ok.requestIdentifier());
        assertTrue(ok.success());
        assertNull(ok.errorCode());

        byte[] errPb = new byte[]{
                0x0a, 0x04, 'W', 'X', 'Y', 'Z',
                0x10, 0x00,
                0x1a, 0x0b, 0x0a, 0x07, 'H', 'K', 'E', 'r', 'r', 'o', 'r', 0x10, 0x05
        };
        var err = NativeHealthStartWorkoutCodec.decodeResponse(errPb);
        assertEquals("WXYZ", err.requestIdentifier());
        assertFalse(err.success());
        assertEquals("HKError", err.errorDomain());
        assertEquals(Long.valueOf(5L), err.errorCode());
    }

    @Test
    public void rollingHealthAllocatorExceeds256RequestsWithoutExhaustingSession() {
        var alloc = new IdsApplicationMessageAllocator(DeterministicSecureRandom.incrementing(1));
        long prev = -1L;
        for (int i = 0; i < 400; i++) {
            UUID msg = UUID.randomUUID();
            var meta = alloc.nextRollingHealthRequest(msg);
            assertTrue(msg.toString().equalsIgnoreCase(meta.messageUuid));
            assertTrue(meta.sequence > prev);
            prev = meta.sequence;
        }
    }

    @Test
    public void inboundJournalEvictProcessedFreesSlotsWithoutTouchingPeers() throws Exception {
        var tmp = Files.createTempDirectory("health-inbox-evict");
        UUID pair = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var journal = new HealthInboundJournal(tmp, pair);

        UUID msg1 = UUID.randomUUID();
        UUID msg2 = UUID.randomUUID();
        byte[] sed1 = new byte[16];
        sed1[0] = 1;
        byte[] sed2 = new byte[16];
        sed2[0] = 2;
        byte[] enc1 = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", sed1));
        byte[] enc2 = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", sed2));
        try (var e1 = new HealthDataEventCodec.Event(pair, epoch, msg1, null, 2, 5, null, enc1);
             var e2 = new HealthDataEventCodec.Event(pair, epoch, msg2, null, 2, 5, null, enc2)) {
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, journal.stage(e1, epoch));
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, journal.stage(e2, epoch));
        }

        assertTrue(journal.evictProcessed(msg1));
        assertFalse(journal.evictProcessed(msg1));

        int[] seen = {0};
        assertEquals(1, journal.replay(ev -> {
            seen[0]++;
            assertEquals(msg2, ev.messageId);
        }));
        assertEquals(1, seen[0]);
    }

    // --- NativeHealthSyncCodecTest ---

    @Test
    public void idsDataHeaderUsesLittleEndianIdAndContextSpecificOffset() {
        byte[] pb = {16, 12, 58, 0};
        try (var request = NativeHealthSyncCodec.decodePlaintext(new byte[]{2, 0, 2, 16, 12, 58, 0}, false);
             var response = NativeHealthSyncCodec.decodePlaintext(new byte[]{2, 0, 16, 12, 58, 0}, true);
             var envelope = request.envelope()) {
            assertEquals(2, request.messageId);
            assertEquals(Integer.valueOf(2), request.priority);
            assertNull(response.priority);
            assertTrue(response.response);
            assertArrayEquals(pb, request.protobuf());
            assertArrayEquals(pb, response.protobuf());
            assertEquals(Integer.valueOf(12), envelope.version);
            assertTrue(envelope.has(7));
            assertEquals(0, envelope.size(7));
            assertFalse(envelope.has(8));
            assertNull(envelope.bytes(8));
        }
    }

    @Test
    public void missingVersionAndIdentityAreAbsentAndDoNotCreateMeasurements() {
        try (var envelope = NativeHealthSyncCodec.decodeEnvelope(new byte[0])) {
            assertNull(envelope.version);
            assertNull(envelope.bytes(3));
            assertEquals(-1, envelope.size(4));
        }
        assertEquals("Tinker Pairing", NativeHealthSyncCodec.messageName(10));
        assertEquals("Tinker Opt In", NativeHealthSyncCodec.messageName(11));
        try (var frame = NativeHealthSyncCodec.decodePlaintext(new byte[]{10, 0, 0}, false)) {
            assertThrows(IllegalArgumentException.class, frame::envelope);
        }
    }

    @Test
    public void nativeEnvelopePreservesEveryKnownOpaqueFieldAndSkipsExtensions() {
        byte[] pb = {26, 2, 1, 2, 34, 1, 3, 58, 1, 4, 66, 1, 5, 74, 1, 6, 82, 1, 7, 90, 1, 8,
                (byte) 160, 6, 1, (byte) 169, 6, 1, 2, 3, 4, 5, 6, 7, 8, (byte) 178, 6, 2, 9, 10,
                (byte) 189, 6, 1, 2, 3, 4};
        try (var envelope = NativeHealthSyncCodec.decodeEnvelope(pb)) {
            assertArrayEquals(new byte[]{1, 2}, envelope.bytes(3));
            for (int field = 7; field <= 11; field++) {
                assertArrayEquals(new byte[]{(byte) (field - 3)}, envelope.bytes(field));
            }
            byte[] copy = envelope.bytes(3);
            copy[0] = 99;
            assertEquals(1, envelope.bytes(3)[0]);
        }
    }

    @Test
    public void malformedDuplicateAndOversizedFramesFailWithoutPartialEnvelope() {
        for (byte[] pb : new byte[][]{{16, 1, 16, 2}, {26, 0, 26, 0}, {17, 0}, {0}, {8, (byte) 128},
                {26, 100, 1}, {26, (byte) 255, (byte) 255, (byte) 255, (byte) 255, 15},
                {26, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, 2},
                {13, 1, 2}, {11}}) {
            assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.decodeEnvelope(pb));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.decodePlaintext(new byte[]{2, 0}, false));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.decodeEnvelope(new byte[NativeHealthSyncCodec.MAX_BYTES + 1]));
    }

    @Test
    public void fieldBudgetAndClosedOwnershipAreEnforced() {
        byte[] fields = new byte[(NativeHealthSyncCodec.MAX_FIELDS + 1) * 2];
        Arrays.fill(fields, (byte) 1);
        for (int i = 0; i < fields.length; i += 2) {
            fields[i] = 8;
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthSyncCodec.decodeEnvelope(fields));
        var frame = NativeHealthSyncCodec.decodePlaintext(new byte[]{2, 0}, true);
        frame.close();
        assertThrows(IllegalStateException.class, frame::protobuf);
        var envelope = NativeHealthSyncCodec.decodeEnvelope(new byte[]{26, 1, 3});
        envelope.close();
        assertThrows(IllegalStateException.class, () -> envelope.bytes(3));
    }

    // --- NativeHealthTypeCatalogTest ---

    @Test
    public void exactNativeTableHas267DefinedAnd75ReservedSlots() {
        int defined = 0;
        int quantity = 0;
        int category = 0;
        var identifiers = new HashSet<String>();
        for (long code = 0; code < 342; code++) {
            var type = NativeHealthTypeCatalog.lookup("23S303", code);
            if (type == null) {
                continue;
            }
            assertEquals(code, type.code());
            assertTrue(identifiers.add(type.identifier()));
            defined++;
            if (type.quantity()) {
                quantity++;
            }
            if (type.category()) {
                category++;
            }
        }
        assertEquals(267, defined);
        assertEquals(126, quantity);
        assertEquals(77, category);
    }

    @Test
    public void nativeCanonicalUnitsAreNotDisplayUnitGuesses() {
        assertEquals("count/s", NativeHealthTypeCatalog.lookup("23S303", 5L).canonicalUnit());
        assertEquals("m", NativeHealthTypeCatalog.lookup("23S303", 8L).canonicalUnit());
        assertEquals("kcal", NativeHealthTypeCatalog.lookup("23S303", 10L).canonicalUnit());
        assertEquals("%", NativeHealthTypeCatalog.lookup("23S303", 14L).canonicalUnit());
        assertEquals("min", NativeHealthTypeCatalog.lookup("23S303", 75L).canonicalUnit());
        assertEquals("HKCategoryTypeIdentifierSleepAnalysis", NativeHealthTypeCatalog.lookup("23S303", 63L).identifier());
        assertNull(NativeHealthTypeCatalog.lookup("23S303", 63L).canonicalUnit());
        // Native UVExposure definition has a nil canonicalUnit. Never manufacture "count".
        assertTrue(NativeHealthTypeCatalog.lookup("23S303", 89L).quantity());
        assertNull(NativeHealthTypeCatalog.lookup("23S303", 89L).canonicalUnit());
        assertEquals("HKDataTypeAppleSleepScore", NativeHealthTypeCatalog.lookup("23S303", 341L).identifier());
    }

    @Test
    public void foreignBuildNilNegativeReservedOutOfRangeAndOverflowNeverNarrow() {
        for (Long code : new Long[]{null, -1L, 6L, 11L, 340L, 342L, Long.MAX_VALUE, Long.MIN_VALUE, 4294967301L}) {
            assertNull(NativeHealthTypeCatalog.lookup("23S303", code));
        }
        for (String build : new String[]{
                null, "", "23S303 ", " 23S303", "23S303\n", "23S", "23S1", "99Z999", "21S000", "21S071", "16U0569", "23S303A",
                "16R500", "17S84", "18R382", "19R346", "20R361", "21V100", "22W100", "23W100", "24R365"
        }) {
            assertNull("Expected null generation for " + build, NativeHealthTypeCatalog.generationForBuild(build));
            assertFalse("Expected unsupported build for " + build, NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNull("Expected null lookup for " + build, NativeHealthTypeCatalog.lookup(build, 5L));
        }
    }

    @Test
    public void verifiedGenerationsEnforceExactProtocolVersionsAndSlotBounds() {
        // watchOS 5.3 (16U*): protocol v10, valid code <= 156, blocks watchOS 6+ >= 157
        for (String build : new String[]{"16U569", "16U569a", "16U1000"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_5_3, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(10, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isLegacyWatchOs53Build(build));
            assertTrue(NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_HEART_RATE));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_ECG));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_LOW_HR_EVENT));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_IRREGULAR_RHYTHM_EVENT));
            assertNull(NativeHealthTypeCatalog.lookup(build, 157L));
            assertNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_ENV_AUDIO_EXPOSURE));
            assertNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_WALKING_SPEED));
        }

        // watchOS 10.0–10.1.x (21R*, 21S<300): protocol v15, code < 294, reserved {254, 275, 276, 285, 292, 293}
        for (String build : new String[]{"21R356", "21R360", "21R362", "21S67", "21S71", "21S299", "21S299a"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_10_EARLY, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(15, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs10Build(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 5L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 291L));
            for (long reserved : new long[]{254, 275, 276, 285, 292, 293, 294}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 10.2–10.6.x (21S>=300, 21T*, 21U*): protocol v15, code < 294, 292/293 active, reserved {254, 275, 276, 285}
        for (String build : new String[]{"21S300", "21S364", "21S644", "21S651", "21T216", "21T576", "21U577", "21U580"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_10_LATE, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(15, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs10Build(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 292L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 293L));
            for (long reserved : new long[]{254, 275, 276, 285, 294}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 11.x (22[RSTUV]*): protocol v16, code < 317 (316 allowed by range, 314 highest defined), reserved {254, 285}
        for (String build : new String[]{"22R349", "22S560", "22T572", "22U90", "22V100", "22V100a"}) {
            var gen = NativeHealthTypeCatalog.generationForBuild(build);
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_11, gen);
            assertEquals(16, gen.protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs11Build(build));
            assertTrue(gen.supportsCode(316L));
            assertFalse(gen.supportsCode(317L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 275L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 276L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 294L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 314L));
            for (long reserved : new long[]{254, 285, 317, 341}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 26.x (23[RSTUV]*): protocol v17, full code < 342
        for (String build : new String[]{"23R350", "23S303", "23S620", "23T100", "23U67", "23U95", "23V100", "23V100a"}) {
            var gen = NativeHealthTypeCatalog.generationForBuild(build);
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_26, gen);
            assertEquals(17, gen.protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs26UniversalBuild(build));
            assertTrue(NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 254L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 285L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 341L));
            assertNull(NativeHealthTypeCatalog.lookup(build, 342L));
        }
    }

    @Test
    public void watchOs10CatalogHidesSlotsThatWereStillReserved() {
        assertNotNull(NativeHealthTypeCatalog.lookup("21S71", 5L));
        for (long reserved : new long[]{254, 275, 276, 285, 292, 293, 294}) {
            assertNull(NativeHealthTypeCatalog.lookup("21S71", reserved));
        }
    }

    // --- HealthOutboundIpcCodecTest ---

    private static HealthOutboundIpcCodec.Header outboundHeader() {
        return new HealthOutboundIpcCodec.Header(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 60001);
    }

    private static byte[] outboundCipher() {
        return AppleBinaryPropertyList.encode(Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", new byte[16]));
    }

    @Test
    public void ciphertextIsOwnedAndContextRemainsBoundThroughPrivateIpc() {
        var header = outboundHeader();
        byte[] original = outboundCipher();
        byte[] input = original.clone();
        try (var request = new HealthOutboundIpcCodec.Request(header, input)) {
            input[0] = 0;
            assertArrayEquals(original, request.encrypted());
            try (var decoded = HealthOutboundIpcCodec.decode(HealthOutboundIpcCodec.encode(request))) {
                assertEquals(header, decoded.header);
                assertArrayEquals(original, decoded.encrypted());
                byte[] copy = decoded.encrypted();
                copy[0] = 0;
                assertArrayEquals(original, decoded.encrypted());
                decoded.header.requireContext(header.pair(), header.local(), header.peer(), header.epoch(), 1);
            }
            request.close();
            assertThrows(IllegalStateException.class, request::encrypted);
            assertThrows(IllegalStateException.class, () -> HealthOutboundIpcCodec.encode(request));
        }
    }

    @Test
    public void foreignIdentitiesStaleEpochAndOverlongDeadlineFailAtActualSend() {
        var h = outboundHeader();
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(UUID.randomUUID(), h.local(), h.peer(), h.epoch(), 1));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), UUID.randomUUID(), h.peer(), h.epoch(), 1));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), h.local(), UUID.randomUUID(), h.epoch(), 1));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), h.local(), h.peer(), UUID.randomUUID(), 1));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), h.local(), h.peer(), h.epoch(), 60001));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), h.local(), h.peer(), h.epoch(), 0));
        assertThrows(IllegalArgumentException.class, () -> h.requireContext(h.pair(), h.local(), h.peer(), h.epoch(), Long.MIN_VALUE));
        assertThrows(IllegalArgumentException.class, () -> new HealthOutboundIpcCodec.Header(h.pair(), h.local(), h.peer(), h.epoch(), UUID.fromString("00000000-0000-1000-8000-000000000000"), 100));
    }

    @Test
    public void plaintextMalformedCiphertextAndAdditionalIpcFieldsAreRefused() {
        var h = outboundHeader();
        for (byte[] bytes : new byte[][]{new byte[]{1, 0, 0}, AppleBinaryPropertyList.encode(Map.of("sed", new byte[16])),
                AppleBinaryPropertyList.encode(Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", new byte[15]))}) {
            assertThrows(IllegalArgumentException.class, () -> new HealthOutboundIpcCodec.Request(h, bytes));
        }
        Map<String, Object> map = new LinkedHashMap<>(Map.of("v", 1L, "pair", h.pair().toString(), "local", h.local().toString(),
                "peer", h.peer().toString(), "epoch", h.epoch().toString(), "id", h.message().toString(), "deadline", h.deadline(), "encrypted", outboundCipher()));
        map.put("plaintext", new byte[]{1, 0, 0});
        assertThrows(IllegalArgumentException.class, () -> HealthOutboundIpcCodec.decode(AppleBinaryPropertyList.encode(map)));
        map.remove("plaintext");
        map.remove("epoch");
        assertThrows(IllegalArgumentException.class, () -> HealthOutboundIpcCodec.decode(AppleBinaryPropertyList.encode(map)));
        assertThrows(IllegalArgumentException.class, () -> HealthOutboundIpcCodec.decode(new byte[HealthOutboundIpcCodec.MAX_FRAME + 1]));
    }

    @Test
    public void registryObservationKeepsMissingIdentityAbsentAndRejectsForeignContext() {
        UUID pair = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        UUID local = UUID.randomUUID();
        UUID peer = UUID.randomUUID();
        for (UUID nativeId : Arrays.asList(null, UUID.randomUUID())) {
            var original = new HealthRegistryObservationCodec.Observation(pair, epoch, local, peer, "Watch7,5", "23S303", nativeId);
            var decoded = HealthRegistryObservationCodec.decode(HealthRegistryObservationCodec.encode(original));
            assertEquals(original, decoded);
            decoded.requireContext(pair, epoch, local, peer);
            assertThrows(IllegalArgumentException.class, () -> decoded.requireContext(pair, UUID.randomUUID(), local, peer));
            assertThrows(IllegalArgumentException.class, () -> decoded.requireContext(UUID.randomUUID(), epoch, local, peer));
            assertThrows(IllegalArgumentException.class, () -> decoded.requireContext(pair, epoch, UUID.randomUUID(), peer));
            assertThrows(IllegalArgumentException.class, () -> decoded.requireContext(pair, epoch, local, UUID.randomUUID()));
        }
        assertThrows(IllegalArgumentException.class, () -> new HealthRegistryObservationCodec.Observation(pair, epoch, local, local, "Watch7,5", "23S303", null));
        assertThrows(IllegalArgumentException.class, () -> HealthRegistryObservationCodec.decode(new byte[2049]));
    }
}
