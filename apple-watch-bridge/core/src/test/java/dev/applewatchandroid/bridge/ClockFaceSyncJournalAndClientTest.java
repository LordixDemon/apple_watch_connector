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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ClockFaceSyncJournalAndClientTest {

    private static final String PAIR = "5e111a6b-a56a-5b3a-b795-1c9799c1d92a";
    private static final long NOW = 1791257108000L;

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // --- ClockFaceSyncClientTest ---

    @Test
    public void actualNativeHeaderDecodesAppleTimeVersionGenerationAndVector() throws Exception {
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(startFixture())) {
            var header = ClockFaceSyncHeaderCodec.decode(frame.header);
            assertEquals(2, header.version());
            assertEquals(224, header.sequence());
            assertEquals(812937151.028073, header.timestamp(), .000001);
            assertNotNull(header.peer());
            assertNotNull(header.generation());
            assertEquals(1, header.clocks().size());
            assertTrue(header.clocks().containsKey(header.peer()));
        }
    }

    @Test
    public void reservationsPersistIdentitySequenceCooldownAndCommittedVectorAcrossInstances() throws Exception {
        Path root = temporary.newFolder().toPath();
        var first = ClockFaceSyncHeaderCodec.decode(new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW, true));
        assertEquals(1, first.sequence());
        assertEquals(Map.of(first.peer(), 1L), first.clocks());
        assertThrows(IllegalStateException.class, () -> new ClockFaceSyncClient(root, PAIR).remotePeerForDelta());
        assertEquals(NOW + ClockFaceSyncClient.FULL_REQUEST_COOLDOWN_MS, new ClockFaceSyncClient(root, PAIR).earliestFullRequestMs());
        assertEquals((NOW - ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS) / 1000.0, first.timestamp(), 0);
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + 1, true));
        var second = ClockFaceSyncHeaderCodec.decode(new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + 2, false));
        assertEquals(first.peer(), second.peer());
        assertEquals(first.generation(), second.generation());
        assertEquals(2, second.sequence());
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(startFixture())) {
            var remote = ClockFaceSyncHeaderCodec.decode(frame.header);
            new ClockFaceSyncClient(root, PAIR).noteCommittedHeader(frame.header);
            assertEquals(remote.peer(), new ClockFaceSyncClient(root, PAIR).remotePeerForDelta());
            var next = ClockFaceSyncHeaderCodec.decode(new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + ClockFaceSyncClient.FULL_REQUEST_COOLDOWN_MS, true));
            assertEquals(3, next.sequence());
            assertEquals(first.peer(), next.peer());
            assertEquals(remote.clocks().get(remote.peer()), next.clocks().get(remote.peer()));
        }
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW, true));
    }

    @Test
    public void fullRequestOmitsCancellationAndResponseRequiresHeaderAcceptedBooleanAndNoPriority() throws Exception {
        byte[] header = new ClockFaceSyncClient(temporary.newFolder().toPath(), PAIR).reserveHeader(NOW, true);
        byte[] request = ClockFaceSyncHeaderCodec.fullRequest(header);
        assertEquals(0x65, request[0]);
        assertEquals(0, request[1]);
        assertEquals(0, request[2]);
        assertEquals(1, ClockFaceSyncHeaderCodec.decodeFullRequest(request).sequence());
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        response.write(0x65);
        response.write(0);
        ClockFaceSyncHeaderCodec.field(response, 1, header);
        ClockFaceSyncHeaderCodec.integer(response, 2, 0);
        assertFalse(ClockFaceSyncHeaderCodec.fullResponse(response.toByteArray()).accepted());
        byte[] malformed = Arrays.copyOf(request, request.length + 2);
        malformed[request.length] = 18;
        malformed[request.length + 1] = 0; // empty cancellation identifier forbidden
        assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncHeaderCodec.decodeFullRequest(malformed));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncHeaderCodec.fullResponse(request));
        response.reset();
        response.write(0x65);
        response.write(0);
        ClockFaceSyncHeaderCodec.field(response, 1, header);
        ClockFaceSyncHeaderCodec.integer(response, 2, 1);
        ClockFaceSyncHeaderCodec.field(response, 3, new byte[0]);
        assertTrue(ClockFaceSyncHeaderCodec.fullResponse(response.toByteArray()).hasError());
        byte[] duplicate = Arrays.copyOf(header, header.length + 2);
        duplicate[header.length] = 32;
        duplicate[header.length + 1] = 2;
        assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncHeaderCodec.decode(duplicate));
    }

    @Test
    public void corruptOrUnavailableStateNeverFallsBackToNewSenderAndPairsAreSeparated() throws Exception {
        Path root = temporary.newFolder().toPath();
        var first = ClockFaceSyncHeaderCodec.decode(new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW, true));
        String other = UUID.randomUUID().toString();
        var second = ClockFaceSyncHeaderCodec.decode(new ClockFaceSyncClient(root, other).reserveHeader(NOW, true));
        assertNotEquals(first.peer(), second.peer());
        Path state = root.resolve(PAIR).resolve("client-state.bplist");
        Files.write(state, new byte[]{1, 2, 3});
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + 60000, true));
        Path unavailable = temporary.newFile().toPath();
        assertThrows(IOException.class, () -> new ClockFaceSyncClient(unavailable, PAIR).reserveHeader(NOW, true));
    }

    @Test
    public void exactKnownSessionCancellationUsesNativeOptionalFieldAndRejectsArbitraryIdentifiers() throws Exception {
        byte[] header = new ClockFaceSyncClient(temporary.newFolder().toPath(), PAIR).reserveHeader(NOW, true);
        String session = "W2026-10-06T03:33:11.407";
        byte[] request = ClockFaceSyncHeaderCodec.fullRequest(header, session);
        assertEquals(session, ClockFaceSyncHeaderCodec.recoverySession(request));
        assertEquals(1, ClockFaceSyncHeaderCodec.decodeFullRequest(request).sequence());
        assertNull(ClockFaceSyncHeaderCodec.recoverySession(ClockFaceSyncHeaderCodec.fullRequest(header)));
        ByteArrayOutputStream independent = new ByteArrayOutputStream();
        independent.write(0x65);
        independent.write(0);
        independent.write(0);
        ClockFaceSyncHeaderCodec.field(independent, 1, header);
        ClockFaceSyncHeaderCodec.field(independent, 2, session.getBytes(StandardCharsets.US_ASCII));
        assertArrayEquals(independent.toByteArray(), request);
        for (String invalid : List.of("", "RESET", session + "\n", "W" + "1".repeat(200), session + "я")) {
            assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncHeaderCodec.fullRequest(header, invalid));
            independent.reset();
            independent.write(0x65);
            independent.write(0);
            independent.write(0);
            ClockFaceSyncHeaderCodec.field(independent, 1, header);
            ClockFaceSyncHeaderCodec.field(independent, 2, invalid.getBytes(StandardCharsets.UTF_8));
            byte[] malformed = independent.toByteArray();
            assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncHeaderCodec.decodeFullRequest(malformed));
        }
    }

    @Test
    public void nativeReplyUsesReservedLocalHeaderRatherThanEchoingRemoteSender() throws Exception {
        byte[] request = startFixture();
        byte[] local = new ClockFaceSyncClient(temporary.newFolder().toPath(), PAIR).reserveHeader(NOW, false);
        byte[] reply = ClockFaceSyncAccept.reply(request, local);
        ByteArrayOutputStream prefix = new ByteArrayOutputStream();
        prefix.write(0x66);
        prefix.write(0);
        ClockFaceSyncHeaderCodec.field(prefix, 1, local);
        assertArrayEquals(prefix.toByteArray(), Arrays.copyOf(reply, prefix.size()));
        assertTrue(OperationalCommandPolicy.isAllowed("REQUEST_FACE_COLLECTION"));
        assertFalse(OperationalCommandPolicy.isAllowed("REQUEST_FACE_COLLECTION\nRESET"));
    }

    @Test
    public void mutationReadbackBypassesFullRequestCooldownExactlyOnceAndPreservesManualCooldown() throws Exception {
        Path root = temporary.newFolder().toPath();
        ClockFaceSyncClient client = new ClockFaceSyncClient(root, PAIR);
        var initial = ClockFaceSyncHeaderCodec.decode(client.reserveHeader(NOW, true));
        assertEquals(1, initial.sequence());
        // Manual full request within cooldown must still be blocked.
        assertThrows(IllegalArgumentException.class, () -> client.reserveHeader(NOW + 1_000, true));

        UUID watch = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var plan = ClockFaceDeltaPlan.duplicate(ClockFaceDeltaTest.baseline(),
                ClockFaceDeltaTest.FACE, ClockFaceDeltaTest.NEW_FACE);
        try (var delta = new ClockFaceDeltaSession(UUID.fromString(PAIR), epoch, watch, "P2026-10-06T04:30:00.000", plan, 0)) {
            // Cannot reserve readback before wire phases reach READBACK_WAIT.
            assertThrows(IllegalStateException.class, () -> client.reserveMutationReadbackHeader(NOW + 1_000, delta, 0));

            // Advance delta through 0x66 -> 0x67 -> 0x69 to READBACK_WAIT.
            byte[] hStart = client.reserveHeader(NOW + 1_000, false);
            delta.prepare(hStart, 1);
            UUID idStart = UUID.randomUUID();
            delta.sent(idStart, 2);
            assertTrue(delta.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 4, idStart,
                    ClockFaceDeltaTest.reply(0x66, "P2026-10-06T04:30:00.000", watch, true, false, false, 0), NOW + 1_000, 3));

            byte[] hBatch = client.reserveHeader(NOW + 2_000, false);
            delta.prepare(hBatch, 4);
            UUID idBatch = UUID.randomUUID();
            delta.sent(idBatch, 5);
            assertTrue(delta.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 4, idBatch,
                    ClockFaceDeltaTest.reply(0x67, "P2026-10-06T04:30:00.000", watch, true, false, false, 0), NOW + 2_000, 6));

            byte[] hEnd = client.reserveHeader(NOW + 3_000, false);
            delta.prepare(hEnd, 7);
            UUID idEnd = UUID.randomUUID();
            delta.sent(idEnd, 8);
            assertTrue(delta.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 4, idEnd,
                    ClockFaceDeltaTest.reply(0x69, "P2026-10-06T04:30:00.000", watch, true, false, false, 0), NOW + 3_000, 9));
            assertEquals(ClockFaceDeltaSession.Stage.READBACK_WAIT, delta.stage());

            // Foreign pair client must be rejected.
            ClockFaceSyncClient foreignClient = new ClockFaceSyncClient(root, UUID.randomUUID().toString());
            assertThrows(IllegalStateException.class, () -> foreignClient.reserveMutationReadbackHeader(NOW + 3_500, delta, 10));

            // Single post-mutation confirmation readback succeeds inside the cooldown window!
            var readback = ClockFaceSyncHeaderCodec.decode(
                    new ClockFaceSyncClient(root, PAIR).reserveMutationReadbackHeader(NOW + 3_500, delta, 10));
            assertEquals(5, readback.sequence());
            assertEquals(initial.peer(), readback.peer());
            assertEquals(NOW + 3_500 + ClockFaceSyncClient.FULL_REQUEST_COOLDOWN_MS,
                    new ClockFaceSyncClient(root, PAIR).earliestFullRequestMs());

            // Second readback reservation for the same delta session is refused (strictly single-shot).
            assertThrows(IllegalStateException.class,
                    () -> new ClockFaceSyncClient(root, PAIR).reserveMutationReadbackHeader(NOW + 4_000, delta, 11));

            // Subsequent manual full request must wait full cooldown from the readback timestamp.
            assertThrows(IllegalArgumentException.class,
                    () -> new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + 3_500 + ClockFaceSyncClient.FULL_REQUEST_COOLDOWN_MS - 1, true));
            var manualAfterCooldown = ClockFaceSyncHeaderCodec.decode(
                    new ClockFaceSyncClient(root, PAIR).reserveHeader(NOW + 3_500 + ClockFaceSyncClient.FULL_REQUEST_COOLDOWN_MS, true));
            assertEquals(6, manualAfterCooldown.sequence());
        }
    }

    private static byte[] startFixture() throws IOException {
        return BridgeTestResources.readBytes("clockface-353-start.bin");
    }

    // --- ClockFaceSyncDiagnosticsTest ---

    @Test
    public void summaryNamesKeysWithoutStringValues() {
        LinkedHashMap<String, Object> face = new LinkedHashMap<>();
        face.put("bundleId", "com.apple.private.face");
        face.put("edited", Boolean.TRUE);
        byte[] encoded = BinaryPropertyListCodec.encodeDictionary(face);
        String summary = ClockFaceSyncDiagnostics.summarize(encoded);
        assertTrue(summary.contains("bundleId=string("));
        assertTrue(summary.contains("edited=bool"));
        assertFalse(summary.contains("com.apple.private.face"));
    }

    @Test
    public void liveFrameIsASyncOfferNotAFaceArchive() throws Exception {
        byte[] payload = BridgeTestResources.readBytes("clockface-sync.bin");
        String summary = ClockFaceSyncDiagnostics.summarize(payload);
        assertTrue(summary.contains("type=0x66"));
        assertTrue(summary.contains("uuids=3"));
        assertTrue(summary.contains("key=senderSyncVersion"));
        assertTrue(summary.contains("plistBytes="));
        assertFalse(summary.contains("74CE40C0"));
        byte[] accept = ClockFaceSyncAccept.accept(payload);
        assertNotNull(accept);
        assertEquals(0x66, accept[0] & 0xff);
        assertEquals(0, accept[1]);
        assertEquals(0x0a, accept[2] & 0xff);
        assertTrue(indexOf(accept, "W1970-01-01T04:40:01.776".getBytes(StandardCharsets.US_ASCII)) > 0);
        assertTrue(indexOf(accept, new byte[]{0x18, 0x01}) > 0);
        assertNull(ClockFaceSyncAccept.accept(new byte[]{0x69, 0, 0, 0x0a}));
        byte[] batch = new byte[]{
                0x67, 0x00, 0x00,
                0x0a, 0x02, 0x01, 0x02,
                0x12, 0x01, 0x41,
                0x18, 0x05
        };
        byte[] batchReply = ClockFaceSyncAccept.reply(batch);
        assertNotNull(batchReply);
        assertEquals(0x67, batchReply[0] & 0xff);
        assertEquals(0, batchReply[1]);
        assertEquals(0x18, batchReply[batchReply.length - 2] & 0xff);
        assertEquals(0x05, batchReply[batchReply.length - 1] & 0xff);
        assertEquals(0L, ErtmRetransmitPace.delayMs(4));
        assertEquals(5_000L, ErtmRetransmitPace.delayMs(5));
        assertEquals(30_000L, ErtmRetransmitPace.delayMs(13));
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int index = 0; index + needle.length <= haystack.length; index++) {
            for (int match = 0; match < needle.length; match++) {
                if (haystack[index + match] != needle[match]) {
                    continue outer;
                }
            }
            return index;
        }
        return -1;
    }

    // --- ClockFaceSyncJournalTest ---

    @Test
    public void decodesActualWatchFaceConfiguration() throws Exception {
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(fixture("config"));
             NtkSyncMessageCodec.Message message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(1, message.type());
            assertEquals("UpdateFaceConfiguration", message.typeName());
            assertEquals(UUID.fromString("3122508d-c08f-536e-bc37-d7f82cb8675d"), message.faceUuid());
            assertTrue(new String(message.payload(), StandardCharsets.UTF_8).contains("com.apple.NTKLeghornFaceBundle"));
            assertFalse(message.multipart());
            assertTrue(message.progress() > 0 && message.progress() < 1);
            assertNotNull(ClockFaceSyncAccept.reply(fixture("config")));
        }
    }

    @Test
    public void decodesNativeMutableDataAndColorPayloadWithoutInventingFaces() throws Exception {
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(fixture("descriptors"));
             NtkSyncMessageCodec.Message message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(10, message.type());
            assertNull(message.faceUuid());
            assertEquals("WidgetComplications", message.complicationCollectionIdentifier());
            assertEquals("com.apple.weather.watchapp", message.complicationClientId());
            byte[] payload = message.payload();
            assertEquals("bplist00", new String(payload, 0, 8, StandardCharsets.US_ASCII));
            payload[0] = 0;
            assertEquals('b', message.payload()[0]);
        }
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(fixture("colors"));
             NtkSyncMessageCodec.Message message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(11, message.type());
            assertEquals("ColorSync", message.typeName());
            assertNull(message.faceUuid());
            assertTrue(message.payload().length > 0);
        }
    }

    @Test
    public void rejectsTruncatedOverflowAndDuplicateProtobufFields() {
        byte[][] malformed = {
                {0x67, 0, 0, 0x18, (byte) 0x80},
                {0x67, 0, 0, 0x18, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                        (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                        (byte) 0x80, (byte) 0x80, 2},
                {0x67, 0, 0, 0x0a, 1, 1, 0x0a, 1, 2, 0x12, 1, 65, 0x18, 0},
                {0x67, 0, 0, 0x0a, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 7},
                {0x67, 0, 0, 0x0a, 1, 1, 0x12, 1, (byte) 0xff, 0x18, 0}
        };
        for (byte[] bytes : malformed) {
            assertThrows(IllegalArgumentException.class, () -> ClockFaceSyncFrame.parse(bytes));
            assertNull(ClockFaceSyncAccept.reply(bytes));
        }
    }

    @Test
    public void rejectsForgedArchiveClassUidTypeAndProgress() throws Exception {
        byte[] archive = archiveFrom(fixture("config"));
        Map<String, Object> root = decoded(archive);
        List<Object> objects = objects(root);
        Map<String, Object> message = message(root);
        Map<String, Object> clazz = castMap(objects.get(((AppleBinaryPropertyList.Uid) message.get("$class")).value()));
        clazz.put("$classname", "UnexpectedExecutableClass");
        byte[] invalidClass = AppleBinaryPropertyList.encode(root);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(invalidClass));
        root = decoded(archive);
        message = message(root);
        message.put("faceUUID", new AppleBinaryPropertyList.Uid(8191));
        byte[] invalidUid = AppleBinaryPropertyList.encode(root);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(invalidUid));
        root = decoded(archive);
        message(root).put("messageType", 12L);
        byte[] invalidType = AppleBinaryPropertyList.encode(root);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(invalidType));
        root = decoded(archive);
        int progress = ((AppleBinaryPropertyList.Uid) message(root).get("progress")).value();
        objects(root).set(progress, 2.0d);
        byte[] invalidProgress = AppleBinaryPropertyList.encode(root);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(invalidProgress));
    }

    @Test
    public void duplicateSurvivesNewJournalInstanceAndPairsRemainSeparate() throws Exception {
        Path root = temporary.newFolder().toPath();
        byte[] packet = fixture("config");
        ClockFaceSyncJournal.Receipt first = new ClockFaceSyncJournal(root, PAIR).commit(packet);
        assertFalse(first.duplicate());
        assertEquals(1, first.changes());
        assertTrue(new ClockFaceSyncJournal(root, PAIR).commit(packet).duplicate());
        try (var files = Files.list(root.resolve(PAIR))) {
            List<Path> saved = files.toList();
            assertEquals(1, saved.size());
            assertArrayEquals(packet, Files.readAllBytes(saved.get(0)));
        }
        String otherPair = "11111111-1111-4111-8111-111111111111";
        assertFalse(new ClockFaceSyncJournal(root, otherPair).commit(packet).duplicate());
        assertThrows(IllegalArgumentException.class, () -> new ClockFaceSyncJournal(root, "../escape"));
    }

    @Test
    public void failedStorageOrValidationNeverReturnsReceipt() throws Exception {
        Path root = temporary.newFolder().toPath();
        ClockFaceSyncJournal journal = new ClockFaceSyncJournal(root, PAIR);
        assertThrows(IllegalArgumentException.class, () -> journal.commit(new byte[]{0x67, 0, 0, 0}));
        assertFalse(Files.exists(root.resolve(PAIR)));
        Files.write(root.resolve(PAIR), new byte[]{1});
        assertThrows(IOException.class, () -> journal.commit(fixture("config")));
    }

    @Test
    public void corruptedExistingRecordIsNotAcceptedAsDuplicate() throws Exception {
        Path root = temporary.newFolder().toPath();
        ClockFaceSyncJournal journal = new ClockFaceSyncJournal(root, PAIR);
        byte[] packet = fixture("config");
        journal.commit(packet);
        Path saved;
        try (var files = Files.list(root.resolve(PAIR))) {
            saved = files.findFirst().orElseThrow();
        }
        byte[] corrupt = packet.clone();
        corrupt[corrupt.length - 1] ^= 1;
        Files.write(saved, corrupt);
        assertThrows(IOException.class, () -> journal.commit(packet));
    }

    private static byte[] fixture(String name) throws IOException {
        return BridgeTestResources.readBytes("clockface-352-" + name + ".bin");
    }

    private static byte[] archiveFrom(byte[] packet) {
        for (int offset = 0; offset + 8 <= packet.length; offset++) {
            if (new String(packet, offset, 8, StandardCharsets.US_ASCII).equals("bplist00")) {
                return Arrays.copyOfRange(packet, offset, packet.length);
            }
        }
        throw new AssertionError("Fixture has no archive");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> decoded(byte[] bytes) {
        return castMap(mutable(AppleBinaryPropertyList.decode(bytes)));
    }

    private static Object mutable(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet()) {
                result.put(entry.getKey(), mutable(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(mutable(item));
            }
            return result;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> objects(Map<String, Object> root) {
        return (List<Object>) root.get("$objects");
    }

    private static Map<String, Object> message(Map<String, Object> root) {
        AppleBinaryPropertyList.Uid uid = (AppleBinaryPropertyList.Uid) castMap(root.get("$top")).get("root");
        return castMap(objects(root).get(uid.value()));
    }
}
