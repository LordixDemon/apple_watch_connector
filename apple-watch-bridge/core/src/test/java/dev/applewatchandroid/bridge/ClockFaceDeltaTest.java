package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.APPLIED;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.BATCH_READY;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.BATCH_WAIT;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.END_READY;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.READBACK_WAIT;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.REJECTED;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.START_WAIT;
import static dev.applewatchandroid.bridge.ClockFaceDeltaSession.Stage.UNKNOWN;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public final class ClockFaceDeltaTest {

    static final String FACE = "3122508d-c08f-536e-bc37-d7f82cb8675d";
    static final String NEW_FACE = "12345678-1234-1234-1234-123456789012";
    static final String SESSION = "P2026-10-06T04:30:00.000";
    static final long NOW = 1791261000000L;
    static final UUID PHONE = UUID.fromString("12345678-1111-1111-1111-123456789012");
    static final UUID WATCH = UUID.fromString("12345678-2222-2222-2222-123456789012");
    static final UUID GENERATION = UUID.fromString("12345678-3333-3333-3333-123456789012");

    private static final UUID PAIR = UUID.fromString("5e111a6b-a56a-5b3a-b795-1c9799c1d92a");
    private static final UUID SESSION_EPOCH = UUID.fromString("12345678-4444-4444-4444-123456789012");
    private static final UUID OBS_EPOCH = UUID.fromString("12345678-1234-1234-1234-123456789012");
    private static final String TOPIC = IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE;

    static byte[] header(UUID sender, long sequence) {
        return ClockFaceSyncHeaderCodec.header(sender, GENERATION, sequence, NOW, Map.of(PHONE, 1L, WATCH, 1L));
    }

    static byte[] actualConfiguration() throws Exception {
        try (var frame = ClockFaceSyncFrame.parse(BridgeTestResources.readBytes("clockface-352-config.bin"));
             var message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(1, message.type());
            return message.payload();
        }
    }

    static byte[] reply(int type, String session, UUID sender, boolean accepted, boolean error, boolean rollback, long index) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(type);
        out.write(0);
        ClockFaceSyncHeaderCodec.field(out, 1, header(sender, 17));
        ClockFaceSyncHeaderCodec.field(out, 2, session.getBytes(StandardCharsets.US_ASCII));
        if (type == 0x66) {
            ClockFaceSyncHeaderCodec.integer(out, 3, accepted ? 1 : 0);
        }
        if (type == 0x67) {
            ClockFaceSyncHeaderCodec.integer(out, 3, index);
        }
        if (error) {
            ClockFaceSyncHeaderCodec.field(out, type == 0x69 ? 3 : 4, new byte[0]);
        }
        if (rollback) {
            ClockFaceSyncHeaderCodec.integer(out, 4, 1);
        }
        return out.toByteArray();
    }

    static ClockFaceCollection baseline() {
        ClockFaceCollection value = new ClockFaceCollection();
        value.configurations.put(FACE, ("{\"bundle id\":\"com.apple.NTKLeghornFaceBundle\",\"customization\":{\"style\":\"digital\"}}")
                .getBytes(StandardCharsets.UTF_8));
        value.ordered.add(FACE);
        value.selected = FACE;
        value.selectionKnown = true;
        value.orderKnown = true;
        value.hasResetBaseline = true;
        value.observedAt = NOW - 1000;
        try {
            byte[] bytes = NtkFaceChangeEncoder.addConfiguration(FACE, value.configurations.get(FACE));
            try (var message = ClockFaceSyncFrame.decodeChange(bytes)) {
                value.archives.put(FACE, message.payload());
            }
        } catch (Exception invalid) {
            throw new AssertionError(invalid);
        }
        return value;
    }

    static ClockFaceCollection apply(ClockFaceDeltaPlan plan, ClockFaceCollection base, long time) throws Exception {
        ClockFaceCollection result = ClockFaceCollection.decode(base.encode());
        var changes = plan.copyChanges();
        try {
            for (byte[] bytes : changes) {
                try (var change = ClockFaceSyncFrame.decodeChange(bytes)) {
                    result.apply(change);
                }
            }
            result.observedAt = time;
            return result;
        } finally {
            BridgeTestBytes.wipeAll(changes);
        }
    }

    private static byte[] resourcePackage(byte[] configuration, byte photo, byte manifest) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("face.json"));
            zip.write(configuration);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Resources/photo.jpg"));
            zip.write(new byte[]{1, photo, 3});
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Resources/Images.plist"));
            zip.write(new byte[]{manifest});
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    // --- ClockFaceDeltaPlanTest ---

    @Test
    public void addRequiresActualResourceReadbackNotJustMatchingConfiguration() throws Exception {
        var base = baseline();
        byte[] config = base.configurations.get(FACE);
        byte[] archive = resourcePackage(config, (byte) 2, (byte) 1);
        try (var plan = ClockFaceDeltaPlan.add(base, NEW_FACE, archive)) {
            var observed = apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            observed.archives.remove(NEW_FACE);
            assertFalse(plan.matches(observed));
            observed.archives.put(NEW_FACE, resourcePackage(config, (byte) 9, (byte) 1));
            assertFalse(plan.matches(observed));
            observed.archives.put(NEW_FACE, resourcePackage(config, (byte) 2, (byte) 9));
            assertFalse(plan.matches(observed)); // a missing/changed manifest can make the same JPEG unusable
        }
        base.archives.put(FACE, archive);
        try (var plan = ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE)) {
            var observed = apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            observed.archives.remove(NEW_FACE);
            assertFalse(plan.matches(observed));
        }
    }

    @Test
    public void duplicateIsAddThenAppendThenSelectAndNeverChangesSourceConfiguration() throws Exception {
        var base = baseline();
        byte[] original = base.configurations.get(FACE).clone();
        try (var plan = ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE)) {
            var changes = plan.copyChanges();
            assertEquals(3, changes.size());
            try {
                List<Integer> types = new ArrayList<>();
                for (byte[] bytes : changes) {
                    try (var message = ClockFaceSyncFrame.decodeChange(bytes)) {
                        types.add(message.type());
                    }
                }
                assertEquals(List.of(0, 5, 4), types);
            } finally {
                BridgeTestBytes.wipeAll(changes);
            }
            var observed = apply(plan, base, NOW + 1);
            assertEquals(2, observed.configurations.size());
            assertEquals(List.of(FACE, NEW_FACE), observed.ordered);
            assertEquals(NEW_FACE, observed.selected);
            assertTrue(plan.matches(observed));
            assertArrayEquals(original, base.configurations.get(FACE));
            assertEquals(FACE, base.selected);
            observed.selected = FACE;
            assertFalse(plan.matches(observed));
            observed.selected = NEW_FACE;
            observed.configurations.put(NEW_FACE, "{\"bundle id\":\"different\"}".getBytes(StandardCharsets.UTF_8));
            assertFalse(plan.matches(observed));
        }
    }

    @Test
    public void unknownOrIncompleteFacesResourcesCollisionsAndFinalFaceRemovalAreRefused() {
        var base = baseline();
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.select(base, NEW_FACE));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.remove(base, FACE));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.duplicate(base, FACE, FACE));
        base.hasResetBaseline = false;
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.select(base, FACE));
        base.hasResetBaseline = true;
        base.observedAt = 0;
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.select(base, FACE));
        base.observedAt = NOW;
        base.configurations.put(FACE, "{\"bundle id\":\"com.apple.NTKPhotoFaceBundle\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE));
    }

    @Test
    public void configurationUpdateRequiresSameNativeBundleAndFreshStructuralReadback() throws Exception {
        var base = baseline();
        byte[] configuration = "{\"customization\":{\"style\":\"analog\"},\"bundle id\":\"com.apple.NTKLeghornFaceBundle\"}".getBytes(StandardCharsets.UTF_8);
        try (var plan = ClockFaceDeltaPlan.update(base, FACE, configuration)) {
            assertFalse(plan.matches(base));
            var observed = apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            observed.configurations.put(FACE, base.configurations.get(FACE));
            assertFalse(plan.matches(observed));
        }
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.update(base, FACE,
                "{\"bundle id\":\"com.apple.Other\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.update(base, FACE, new byte[131073]));
    }

    @Test
    public void configurationEditMustPreservePhotoAndManifestInNativeReadback() throws Exception {
        var base = baseline();
        byte[] original = base.configurations.get(FACE);
        byte[] changed = new String(original, StandardCharsets.UTF_8).replace("digital", "analog")
                .getBytes(StandardCharsets.UTF_8);
        base.archives.put(FACE, resourcePackage(original, (byte) 2, (byte) 1));
        try (var plan = ClockFaceDeltaPlan.update(base, FACE, changed)) {
            var observed = apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            observed.archives.put(FACE, resourcePackage(changed, (byte) 2, (byte) 9));
            assertFalse(plan.matches(observed));
            observed.archives.put(FACE, resourcePackage(changed, (byte) 9, (byte) 1));
            assertFalse(plan.matches(observed));
            observed.archives.remove(FACE);
            assertFalse(plan.matches(observed));
        }
        base.archives.remove(FACE);
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.update(base, FACE, changed));
    }

    @Test
    public void removalSelectsRetainedFaceBeforeDeleteAndOrderUsesExactPermutation() throws Exception {
        var base = baseline();
        base.configurations.put(NEW_FACE, base.configurations.get(FACE).clone());
        base.ordered.add(NEW_FACE);
        try (var plan = ClockFaceDeltaPlan.remove(base, FACE)) {
            var observed = apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            assertEquals(NEW_FACE, observed.selected);
            assertFalse(observed.configurations.containsKey(FACE));
            observed.configurations.put(FACE, base.configurations.get(FACE));
            assertFalse(plan.matches(observed));
        }
        try (var plan = ClockFaceDeltaPlan.reorder(base, List.of(NEW_FACE, FACE))) {
            assertTrue(plan.matches(apply(plan, base, NOW + 1)));
            assertFalse(plan.matches(base));
        }
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.reorder(base, List.of(FACE)));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.reorder(base, List.of(NEW_FACE, NEW_FACE)));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.reorder(base, List.of(FACE, UUID.randomUUID().toString())));
    }

    @Test
    public void plansAreImmutableDoNotPublishLocalApplicationAndCannotBeReusedAfterClose() throws Exception {
        var base = baseline();
        var plan = ClockFaceDeltaPlan.select(base, FACE);
        byte[] first = plan.copyChanges().get(0);
        BridgeTestBytes.wipe(first);
        try (var decoded = ClockFaceSyncFrame.decodeChange(plan.copyChanges().get(0))) {
            assertEquals(4, decoded.type());
        }
        base.observedAt = NOW + 1;
        base.selectionKnown = false;
        assertFalse(plan.matches(base));
        plan.close();
        assertFalse(plan.matches(baseline()));
        assertThrows(IllegalStateException.class, plan::copyChanges);
        assertEquals(FACE, base.selected);
        assertEquals(1, base.configurations.size());
    }

    // --- ClockFaceDeltaProtocolTest ---

    @Test
    public void selectAndReorderUseExactNativePayloadAndSymmetricChangeKinds() throws Exception {
        try (var select = ClockFaceSyncFrame.decodeChange(NtkFaceChangeEncoder.select(FACE))) {
            assertEquals(4, select.type());
            assertNull(select.faceUuid());
            assertFalse(select.multipart());
            assertEquals(FACE.toUpperCase(Locale.ROOT), new String(select.payload(), StandardCharsets.US_ASCII));
        }
        try (var order = ClockFaceSyncFrame.decodeChange(NtkFaceChangeEncoder.order(List.of(FACE, NEW_FACE)))) {
            assertEquals(5, order.type());
            assertNull(order.faceUuid());
            assertEquals(List.of(FACE, NEW_FACE), NtkFacePayloadCodec.ordered(order.payload()));
        }
        assertThrows(IllegalArgumentException.class, () -> NtkFaceChangeEncoder.select("wayfinder"));
        assertThrows(IllegalArgumentException.class, () -> NtkFaceChangeEncoder.order(List.of(FACE, FACE.toUpperCase(Locale.ROOT))));
        assertThrows(IllegalArgumentException.class, () -> NtkFaceChangeEncoder.order(Collections.nCopies(257, FACE)));
    }

    @Test
    public void actualNativeConfigurationIsKeptByteForByteInUpdateAndRootOnlyZipAdd() throws Exception {
        byte[] config = actualConfiguration();
        try (var update = ClockFaceSyncFrame.decodeChange(NtkFaceChangeEncoder.update(FACE, config));
             var add = ClockFaceSyncFrame.decodeChange(NtkFaceChangeEncoder.addConfiguration(NEW_FACE, config));
             var remove = ClockFaceSyncFrame.decodeChange(NtkFaceChangeEncoder.remove(NEW_FACE))) {
            assertEquals(1, update.type());
            assertEquals(UUID.fromString(FACE), update.faceUuid());
            assertArrayEquals(config, update.payload());
            assertEquals(0, add.type());
            assertEquals(UUID.fromString(NEW_FACE), add.faceUuid());
            assertArrayEquals(config, NtkFacePayloadCodec.configurationFromZip(add.payload()));
            try (var zip = new ZipInputStream(new ByteArrayInputStream(add.payload()))) {
                assertEquals("face.json", zip.getNextEntry().getName());
                zip.readAllBytes();
                assertNull(zip.getNextEntry());
            }
            assertEquals(3, remove.type());
            assertEquals(UUID.fromString(NEW_FACE), remove.faceUuid());
            assertNull(remove.payload());
            assertFalse(remove.multipart());
        }
    }

    @Test
    public void metadataIsAKeyedNSDictionaryWithNativeSenderSyncVersionTwo() {
        Map<?, ?> archive = (Map<?, ?>) AppleBinaryPropertyList.decode(NtkFaceChangeEncoder.senderMetadata());
        assertEquals("NSKeyedArchiver", archive.get("$archiver"));
        assertEquals(100000L, archive.get("$version"));
        List<?> objects = (List<?>) archive.get("$objects");
        Map<?, ?> top = (Map<?, ?>) archive.get("$top");
        Map<?, ?> root = (Map<?, ?>) objects.get(((AppleBinaryPropertyList.Uid) top.get("root")).value());
        List<?> keys = (List<?>) root.get("NS.keys");
        List<?> values = (List<?>) root.get("NS.objects");
        assertEquals(1, keys.size());
        assertEquals(1, values.size());
        assertEquals("senderSyncVersion", objects.get(((AppleBinaryPropertyList.Uid) keys.get(0)).value()));
        assertEquals(2L, objects.get(((AppleBinaryPropertyList.Uid) values.get(0)).value()));
        Map<?, ?> descriptor = (Map<?, ?>) objects.get(((AppleBinaryPropertyList.Uid) root.get("$class")).value());
        assertEquals(List.of("NSDictionary", "NSObject"), descriptor.get("$classes"));
    }

    @Test
    public void nativeStartReplyAdvertisesReceiverVersionAndPreservesSenderVersionInsteadOfEchoing() {
        byte[] request = ClockFaceDeltaProtocol.start(header(PHONE, 1), "W2026-10-06T04:30:00.000");
        byte[] reply = ClockFaceSyncAccept.reply(request, header(WATCH, 2));
        assertNotNull(reply);
        ClockFaceDeltaProtocol.response(reply);
        // Metadata is the last length-delimited response field; find the binary plist and decode it independently.
        int offset = -1;
        for (int i = 0; i <= reply.length - 8; i++) {
            if (new String(reply, i, 8, StandardCharsets.US_ASCII).equals("bplist00")) {
                offset = i;
                break;
            }
        }
        assertTrue(offset >= 0);
        Map<?, ?> archive = (Map<?, ?>) AppleBinaryPropertyList.decode(Arrays.copyOfRange(reply, offset, reply.length));
        List<?> objects = (List<?>) archive.get("$objects");
        Map<?, ?> root = (Map<?, ?>) objects.get(((AppleBinaryPropertyList.Uid) ((Map<?, ?>) archive.get("$top")).get("root")).value());
        List<?> keys = (List<?>) root.get("NS.keys");
        List<?> values = (List<?>) root.get("NS.objects");
        Map<String, Object> versions = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            versions.put((String) objects.get(((AppleBinaryPropertyList.Uid) keys.get(i)).value()),
                    objects.get(((AppleBinaryPropertyList.Uid) values.get(i)).value()));
        }
        assertEquals(Map.of("senderSyncVersion", 2L, "receiverSyncVersion", 2L), versions);
        try (var frame = ClockFaceSyncFrame.parse(request)) {
            assertFalse(Arrays.equals(frame.metadata, Arrays.copyOfRange(reply, offset, reply.length)));
        }
    }

    @Test
    public void requestStartIsDeltaSingleBatchIsZeroAndEndDoesNotRollback() {
        byte[] header = header(PHONE, 10);
        byte[] start = ClockFaceDeltaProtocol.start(header, SESSION);
        byte[] batch = ClockFaceDeltaProtocol.batch(header, SESSION, List.of(NtkFaceChangeEncoder.select(FACE)));
        byte[] end = ClockFaceDeltaProtocol.end(header, SESSION);
        try (var s = ClockFaceSyncFrame.parse(start);
             var b = ClockFaceSyncFrame.parse(batch);
             var e = ClockFaceSyncFrame.parse(end)) {
            assertFalse(s.resetSync);
            assertNotNull(s.metadata);
            assertEquals(SESSION, s.sessionText());
            assertArrayEquals(header, s.header);
            assertEquals(0, b.batchIndex);
            assertEquals(1, b.changes.size());
            assertFalse(e.rollback);
            assertFalse(e.endHasError);
        }
        for (byte[] request : List.of(start, batch, end)) {
            ClockFaceDeltaProtocol.validateRequest(request);
            assertEquals(0, request[2]);
            assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(request));
        }
    }

    @Test
    public void operationalCommandsAreFixedCanonicalReferencesAndNeverRawPacketsOrSetup() throws Exception {
        String select = ClockFaceDeltaCommand.SELECT + FACE;
        String duplicate = ClockFaceDeltaCommand.DUPLICATE + FACE + ":" + NEW_FACE;
        assertTrue(OperationalCommandPolicy.isAllowed(select));
        assertTrue(OperationalCommandPolicy.isAllowed(duplicate));
        assertEquals(FACE, ClockFaceDeltaCommand.parse(select).target());
        assertTrue(ClockFaceDeltaCommand.parse(duplicate).duplicate());
        for (String invalid : List.of(ClockFaceDeltaCommand.SELECT + "wayfinder", select + ":RESET", select + "\nSETUP",
                ClockFaceDeltaCommand.SELECT + FACE.toUpperCase(Locale.ROOT),
                ClockFaceDeltaCommand.DUPLICATE + FACE + ":" + FACE, duplicate + ":payload")) {
            assertFalse(OperationalCommandPolicy.isAllowed(invalid));
        }
        byte[] reset = BridgeTestResources.readBytes("clockface-353-start.bin");
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.validateRequest(reset));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.validateRequest(
                ClockFaceSyncHeaderCodec.fullRequest(header(PHONE, 1))));
    }

    @Test
    public void startDeadlineIsAbsoluteAppleTimeAndDurationOrMissingDeadlineIsRefused() {
        byte[] packet = ClockFaceDeltaProtocol.start(header(PHONE, 1), SESSION);
        // Independently walk request fields; deadline precedes the metadata dictionary.
        ByteBuffer reader = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        reader.position(3);
        int deadlineOffset = -1;
        while (reader.hasRemaining()) {
            long tag = testVarint(reader);
            if (tag == 49) {
                deadlineOffset = reader.position();
                break;
            }
            if ((tag & 7) == 0) {
                testVarint(reader);
            } else if ((tag & 7) == 2) {
                int length = Math.toIntExact(testVarint(reader));
                reader.position(reader.position() + length);
            } else {
                fail("unexpected request field");
            }
        }
        assertTrue(deadlineOffset > 3);
        double deadline = reader.getDouble();
        assertEquals((NOW - 978307200000L) / 1000.0 + 90.0, deadline, 0.000001);
        assertTrue(deadline > 800000000.0); // the old 90.0 was a date in January 2001
        for (double bad : List.of(90.0, Double.NaN, Double.POSITIVE_INFINITY, deadline + 1801)) {
            byte[] changed = packet.clone();
            ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN).putDouble(deadlineOffset, bad);
            assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.validateRequest(changed));
        }
        byte[] missing = new byte[packet.length - 9];
        System.arraycopy(packet, 0, missing, 0, deadlineOffset - 1);
        System.arraycopy(packet, deadlineOffset + 8, missing, deadlineOffset - 1, packet.length - deadlineOffset - 8);
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.validateRequest(missing));
        ClockFaceDeltaProtocol.validateRequest(packet);
    }

    private static long testVarint(ByteBuffer reader) {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int value = reader.get() & 255;
            result |= (long) (value & 127) << shift;
            if ((value & 128) == 0) {
                return result;
            }
        }
        throw new AssertionError("test varint overflow");
    }

    @Test
    public void deltaRequestEnforcesHeaderVersionSelfClockAndBatchBounds() {
        byte[] header = header(PHONE, 1);
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.batch(header, SESSION, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.batch(header, SESSION,
                Collections.nCopies(9, NtkFaceChangeEncoder.select(FACE))));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.batch(header, SESSION, List.of(new byte[524289])));
        byte[] noOwnClock = ClockFaceSyncHeaderCodec.header(PHONE, GENERATION, 1, NOW, Map.of(WATCH, 1L));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.start(noOwnClock, SESSION));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.start(header, "RESET"));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.end(header, SESSION + "\n"));
    }

    @Test
    public void repliesHaveNoPriorityAndExplicitErrorEvenIfEmptyIsFailure() {
        for (int type : List.of(0x66, 0x67, 0x69)) {
            var response = ClockFaceDeltaProtocol.response(reply(type, SESSION, WATCH, true, false, false, 0));
            assertEquals(type, response.type());
            assertEquals(SESSION, response.session());
            assertEquals(WATCH, response.header().peer());
            assertTrue(response.accepted());
            assertFalse(response.hasError());
            assertFalse(response.didRollback());
            assertEquals(type == 0x67 ? 0 : -1, response.index());
            assertTrue(ClockFaceDeltaProtocol.response(reply(type, SESSION, WATCH, true, true, false, 0)).hasError());
        }
        assertFalse(ClockFaceDeltaProtocol.response(reply(0x66, SESSION, WATCH, false, false, false, 0)).accepted());
        assertTrue(ClockFaceDeltaProtocol.response(reply(0x69, SESSION, WATCH, true, false, true, 0)).didRollback());
    }

    @Test
    public void truncationDuplicatesMissingFieldsInvalidBooleanIndexWireAndSizeAreRefused() {
        byte[] valid = reply(0x66, SESSION, WATCH, true, false, false, 0);
        // START required accepted is the final field; every truncation is invalid.
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(truncated));
        }
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(BridgeTestBytes.concat(valid, new byte[]{24, 1})));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(BridgeTestBytes.concat(valid, new byte[]{64, 0})));
        valid[valid.length - 1] = 2;
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(valid));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(reply(0x67, SESSION, WATCH, true, false, false, -1)));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(new byte[16385]));
        byte[] end = reply(0x69, SESSION, WATCH, true, false, false, 0);
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaProtocol.response(BridgeTestBytes.concat(end, new byte[]{24, 0})));
    }

    // --- ClockFaceDeltaSessionTest ---

    private ClockFaceDeltaSession session(ClockFaceDeltaPlan plan) {
        return new ClockFaceDeltaSession(PAIR, SESSION_EPOCH, WATCH, SESSION, plan, 0);
    }

    private UUID send(ClockFaceDeltaSession session, int type, long sequence, long elapsed) {
        byte[] packet = session.prepare(header(PHONE, sequence), elapsed);
        try (var frame = ClockFaceSyncFrame.parse(packet)) {
            assertEquals(type, frame.messageId);
            assertEquals(SESSION, frame.sessionText());
            assertFalse(frame.resetSync);
        }
        UUID id = UUID.randomUUID();
        session.sent(id, elapsed + 1);
        return id;
    }

    private boolean respond(ClockFaceDeltaSession session, UUID id, int type, long elapsed) {
        return session.response(TOPIC, 4, id, reply(type, SESSION, WATCH, true, false, false, 0), NOW, elapsed);
    }

    private void completeWire(ClockFaceDeltaSession session) {
        assertTrue(respond(session, send(session, 0x66, 1, 1), 0x66, 3));
        assertEquals(BATCH_READY, session.stage());
        assertTrue(respond(session, send(session, 0x67, 2, 4), 0x67, 6));
        assertEquals(END_READY, session.stage());
        assertTrue(respond(session, send(session, 0x69, 3, 7), 0x69, 9));
        assertEquals(READBACK_WAIT, session.stage());
    }

    @Test
    public void endResponseDoesNotApplyAndOnlyFreshActualMatchingCollectionCanApply() throws Exception {
        var base = baseline();
        var plan = ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE);
        var expected = apply(plan, base, NOW + 1);
        try (var session = session(plan)) {
            completeWire(session);
            assertFalse(session.terminal());
            assertFalse(session.observe(PAIR, SESSION_EPOCH, base, 10));
            assertEquals(READBACK_WAIT, session.stage());
            assertFalse(session.observe(UUID.randomUUID(), SESSION_EPOCH, expected, 11));
            assertFalse(session.observe(PAIR, UUID.randomUUID(), expected, 12));
            expected.observedAt = NOW;
            assertFalse(session.observe(PAIR, SESSION_EPOCH, expected, 13));
            expected.observedAt = NOW + 1;
            expected.hasResetBaseline = false;
            assertFalse(session.observe(PAIR, SESSION_EPOCH, expected, 14));
            expected.hasResetBaseline = true;
            assertTrue(session.observe(PAIR, SESSION_EPOCH, expected, 15));
            assertEquals(APPLIED, session.stage());
            assertTrue(session.terminal());
            assertEquals(FACE, base.selected);
            assertEquals(1, base.configurations.size());
            assertThrows(IllegalStateException.class, plan::copyChanges);
        }
    }

    @Test
    public void nativeReadbackMismatchLeavesUnknownAndNeverRetriesMutation() throws Exception {
        var base = baseline();
        try (var session = session(ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE))) {
            completeWire(session);
            base.observedAt = NOW + 1;
            assertTrue(session.observe(PAIR, SESSION_EPOCH, base, 10));
            assertEquals(UNKNOWN, session.stage());
            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 4), 11));
        }
    }

    @Test
    public void transportQueueAndAppAckCannotAdvanceTheWriteState() {
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            UUID id = send(session, 0x66, 1, 1);
            assertEquals(START_WAIT, session.stage());
            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 2), 3));
            session.tick(4);
            assertEquals(START_WAIT, session.stage());
            assertFalse(session.response(TOPIC, 4, UUID.randomUUID(), new byte[0], NOW, 5));
            assertEquals(START_WAIT, session.stage());
            assertTrue(respond(session, id, 0x66, 6));
            assertEquals(BATCH_READY, session.stage());
        }
    }

    @Test
    public void wrongIdsIdentifierTopicSessionPeerTypeAndIndexDoNotAdvance() {
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            UUID id = send(session, 0x66, 1, 1);
            byte[] good = reply(0x66, SESSION, WATCH, true, false, false, 0);
            assertFalse(session.response(TOPIC, 4, UUID.randomUUID(), good, NOW, 3));
            assertFalse(session.response("clockface.other", 4, id, good, NOW, 4));
            assertFalse(session.response(TOPIC, 0xd, id, good, NOW, 5));
            assertFalse(session.response(TOPIC, 4, id, reply(0x66, "P2026-10-06T04:30:00.001", WATCH, true, false, false, 0), NOW, 6));
            assertFalse(session.response(TOPIC, 4, id, reply(0x66, SESSION, PHONE, true, false, false, 0), NOW, 7));
            assertFalse(respond(session, id, 0x69, 8));
            assertEquals(START_WAIT, session.stage());
            assertTrue(respond(session, id, 0x66, 9));
            UUID batch = send(session, 0x67, 2, 10);
            assertFalse(session.response(TOPIC, 4, batch, reply(0x67, SESSION, WATCH, true, false, false, 1), NOW, 12));
            assertEquals(BATCH_WAIT, session.stage());
            assertTrue(respond(session, batch, 0x67, 13));
            assertEquals(END_READY, session.stage());
        }
    }

    @Test
    public void startRejectionAndBatchErrorStopBeforeFurtherPackets() {
        for (boolean error : List.of(false, true)) {
            try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
                UUID id = send(session, 0x66, 1, 1);
                assertTrue(session.response(TOPIC, 4, id, reply(0x66, SESSION, WATCH, error, error, false, 0), NOW, 3));
                assertEquals(REJECTED, session.stage());
                assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 2), 4));
            }
        }
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            assertTrue(respond(session, send(session, 0x66, 1, 1), 0x66, 3));
            UUID id = send(session, 0x67, 2, 4);
            assertTrue(session.response(TOPIC, 4, id, reply(0x67, SESSION, WATCH, true, true, false, 0), NOW, 6));
            assertEquals(UNKNOWN, session.stage());
        }
    }

    @Test
    public void endErrorRollbackAndMalformedCorrelatedResponseNeverApply() {
        for (boolean error : List.of(false, true)) {
            try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
                assertTrue(respond(session, send(session, 0x66, 1, 1), 0x66, 3));
                assertTrue(respond(session, send(session, 0x67, 2, 4), 0x67, 6));
                UUID id = send(session, 0x69, 3, 7);
                assertTrue(session.response(TOPIC, 4, id, reply(0x69, SESSION, WATCH, true, error, !error, 0), NOW, 9));
                assertEquals(UNKNOWN, session.stage());
            }
        }
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            UUID id = send(session, 0x66, 1, 1);
            assertTrue(session.response(TOPIC, 4, id, new byte[0], NOW, 3));
            assertEquals(UNKNOWN, session.stage());
        }
    }

    @Test
    public void timeoutAtDeadlineDisconnectClockRegressionAndLatePacketsLeaveUnknown() throws Exception {
        for (int mode = 0; mode < 3; mode++) {
            try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
                UUID id = send(session, 0x66, 1, 100);
                if (mode == 0) {
                    session.tick(90_000);
                }
                if (mode == 1) {
                    session.disconnected();
                }
                if (mode == 2) {
                    session.tick(99);
                }
                assertEquals(UNKNOWN, session.stage());
                assertFalse(respond(session, id, 0x66, 90_001));
            }
        }
        try (var session = session(ClockFaceDeltaPlan.duplicate(baseline(), FACE, NEW_FACE))) {
            completeWire(session);
            session.tick(180_009);
            assertEquals(UNKNOWN, session.stage());
        }
    }

    @Test
    public void fastStructuralSelectReorderRemoveApplyImmediatelyOnCleanEndResponse() {
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            assertTrue(session.fastStructuralCommit());
            assertTrue(respond(session, send(session, 0x66, 1, 1), 0x66, 3));
            assertEquals(BATCH_READY, session.stage());
            assertTrue(respond(session, send(session, 0x67, 2, 4), 0x67, 6));
            assertEquals(END_READY, session.stage());
            assertTrue(respond(session, send(session, 0x69, 3, 7), 0x69, 9));
            assertEquals(APPLIED, session.stage());
            assertTrue(session.terminal());
            assertEquals(FACE, session.expectedSelected());
            assertEquals(NOW, session.endUnixMs());
        }
    }

    @Test
    public void reservedHeadersMustKeepIdentityAndIncreaseSequenceAndCannotBePreparedTwice() {
        try (var session = session(ClockFaceDeltaPlan.select(baseline(), FACE))) {
            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(WATCH, 1), 1));
            session.prepare(header(PHONE, 1), 2);
            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 2), 3));
            UUID id = UUID.randomUUID();
            session.sent(id, 4);
            assertTrue(respond(session, id, 0x66, 5));
            assertThrows(IllegalArgumentException.class, () -> session.prepare(header(PHONE, 1), 6));
            byte[] changed = ClockFaceSyncHeaderCodec.header(UUID.randomUUID(), GENERATION, 2, NOW, Map.of(PHONE, 1L));
            assertThrows(IllegalArgumentException.class, () -> session.prepare(changed, 7));
            assertEquals(BATCH_READY, session.stage());
            session.prepare(header(PHONE, 2), 8);
        }
        var closed = session(ClockFaceDeltaPlan.select(baseline(), FACE));
        closed.close();
        assertEquals(UNKNOWN, closed.stage());
        assertThrows(IllegalArgumentException.class, () -> closed.prepare(header(PHONE, 1), 1));
    }

    // --- ClockFaceObservationCodecTest ---

    private ClockFaceCollection observationCollection() {
        ClockFaceCollection value = new ClockFaceCollection();
        value.configurations.put(FACE, "{\"bundle id\":\"com.apple.NTKLeghornFaceBundle\"}".getBytes(StandardCharsets.UTF_8));
        value.ordered.add(FACE);
        value.selected = FACE;
        value.selectionKnown = true;
        value.orderKnown = true;
        value.hasResetBaseline = true;
        value.observedAt = 1791258842520L;
        return value;
    }

    @Test
    public void projectionRetainsNativeIdentitiesTimeCompletenessAndExactConfiguration() throws Exception {
        var original = ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, observationCollection());
        byte[] frame = ClockFaceObservationCodec.encode(original);
        var decoded = ClockFaceObservationCodec.decode(frame);
        assertEquals(original, decoded);
        assertTrue(decoded.complete());
        assertEquals(FACE, decoded.selected());
        assertEquals(1791258842520L, decoded.observedAt());
        assertTrue(new String(frame, StandardCharsets.UTF_8).contains("bundle id"));
        assertArrayEquals(observationCollection().configurations.get(FACE), decoded.faces().get(0).configuration().getBytes(StandardCharsets.UTF_8));
        assertThrows(UnsupportedOperationException.class, () -> decoded.ordered().clear());
        assertThrows(UnsupportedOperationException.class, () -> decoded.faces().clear());
    }

    @Test
    public void incompletePrefixAndUnknownSelectionNeverBecomeComplete() {
        var value = observationCollection();
        value.hasResetBaseline = false;
        assertFalse(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, value).complete());
        value.hasResetBaseline = true;
        value.selectionKnown = false;
        assertFalse(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, value).complete());
        value.selectionKnown = true;
        value.configurations.clear();
        assertFalse(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, value).complete());
    }

    @Test
    public void emptyCompleteCollectionIsDistinctFromUnknown() {
        var value = new ClockFaceCollection();
        value.hasResetBaseline = true;
        value.orderKnown = true;
        value.observedAt = 1;
        assertTrue(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, value).complete());
        value.observedAt = 0;
        assertThrows(IllegalArgumentException.class, () -> ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, value));
    }

    @Test
    public void everyTruncationTrailingDataAndInvalidBooleanAreRefused() throws Exception {
        byte[] frame = ClockFaceObservationCodec.encode(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, observationCollection()));
        for (int i = 0; i < frame.length; i++) {
            byte[] truncated = Arrays.copyOf(frame, i);
            assertThrows(IOException.class, () -> ClockFaceObservationCodec.decode(truncated));
        }
        assertThrows(IOException.class, () -> ClockFaceObservationCodec.decode(Arrays.copyOf(frame, frame.length + 1)));
        frame[4 + 38 + 38 + 8] = 2;
        assertThrows(IOException.class, () -> ClockFaceObservationCodec.decode(frame));
        assertThrows(IOException.class, () -> ClockFaceObservationCodec.decode(new byte[ClockFaceObservationCodec.MAX_FRAME + 1]));
    }

    @Test
    public void duplicatesOversizedConfigurationsAndNoncanonicalFaceIdsAreRefused() {
        var face = new ClockFaceObservationCodec.Face(FACE, "", 1);
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceObservationCodec.Observation(PAIR, OBS_EPOCH,
                1, true, true, true, FACE, List.of(FACE, FACE), List.of(face)));
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceObservationCodec.Observation(PAIR, OBS_EPOCH,
                1, true, true, true, FACE, List.of(FACE), List.of(face, face)));
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceObservationCodec.Face(FACE.toUpperCase(Locale.ROOT), "", 1));
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceObservationCodec.Face(FACE, "", 131073));
    }

    @Test
    public void disconnectedAndOlderObservationsCannotChangeNativeFaceState() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "Watch");
        var first = ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, observationCollection());
        dispatcher.observeClockFaces(first);
        assertNull(dispatcher.clockFaces());
        dispatcher.updateConnectionState(true, "Watch");
        try {
            dispatcher.observeClockFaces(first);
            assertEquals(FACE, dispatcher.getCurrentFaceId());
            var old = observationCollection();
            old.observedAt--;
            dispatcher.observeClockFaces(ClockFaceObservationCodec.fromCollection(PAIR, OBS_EPOCH, old));
            assertEquals(first, dispatcher.clockFaces());
        } finally {
            dispatcher.updateConnectionState(false, "Watch");
        }
        assertNull(dispatcher.clockFaces());
        assertNull(dispatcher.getCurrentFaceId());
    }
}
