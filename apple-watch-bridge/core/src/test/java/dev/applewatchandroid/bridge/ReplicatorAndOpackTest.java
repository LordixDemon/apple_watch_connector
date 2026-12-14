package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class ReplicatorAndOpackTest {
    private static final UUID SESSION = UUID.fromString("33445566-7788-9900-1122-aabbccddeeff");

    private static Map<?, ?> initialRequest(ReplicatorReadSession session) {
        return mapPath(
                (Map<?, ?>) OpackDecoder.decode((byte[]) envelope(session.initialFrame()).get("encodedBody")),
                "handshake",
                "_0",
                "request",
                "_0");
    }

    private static Map<?, ?> envelope(byte[] frame) {
        assertNotNull(frame);
        return (Map<?, ?>) OpackDecoder.decode(Arrays.copyOfRange(frame, 72, frame.length));
    }

    private static UUID accept(ReplicatorReadSession session, Map<String, Object> body) {
        UUID id = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        byte[] payload = OpackEncoder.encode(Map.of(
                "id", id.toString(),
                "senderDeviceID", sender.toString(),
                "messageType", ReplicatorReadSession.MESSAGE_TYPE,
                "encodedBody", OpackEncoder.encode(body)));
        session.accept(
                new ReplicatorNetworkHeader(
                        id,
                        sender,
                        payload.length,
                        ReplicatorNetworkHeader.MessageType.DATA,
                        1,
                        0,
                        ReplicatorNetworkHeader.Priority.HIGH),
                payload);
        return id;
    }

    private static Map<?, ?> mapPath(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            map = (Map<?, ?>) map.get(key);
        }
        return map;
    }

    private static Map<Object, Object> zonePairs(List<?> alternating) {
        assertEquals(4, alternating.size());
        return Map.of(alternating.get(0), alternating.get(1), alternating.get(2), alternating.get(3));
    }

    private static byte[] frame(int length, byte[] payload) {
        byte[] header = new ReplicatorNetworkHeader(
                        SESSION,
                        SESSION,
                        length,
                        ReplicatorNetworkHeader.MessageType.DATA,
                        1,
                        0,
                        ReplicatorNetworkHeader.Priority.HIGH)
                .encode();
        return BridgeTestBytes.concat(header, payload);
    }

    private static byte[] chunk(long id, boolean finished, byte[] data) {
        return ByteBuffer.allocate(9 + data.length).putLong(id).put((byte) (finished ? 1 : 0)).put(data).array();
    }

    private byte[] nativeHeader() throws Exception {
        try (var in = getClass().getResourceAsStream("replicator-39-native-header.bin")) {
            assertNotNull(in);
            return in.readAllBytes();
        }
    }

    private Map<?, ?> nativeMap(String name) throws Exception {
        try (var stream = getClass().getResourceAsStream("opack-39-" + name + ".bin")) {
            assertNotNull(stream);
            return (Map<?, ?>) OpackDecoder.decode(stream.readAllBytes());
        }
    }

    // --- ReplicatorApplication ---

    @Test
    public void respondsToWatchInitiatedSessionAndAcknowledgesItsCompletion() {
        try (var session = new ReplicatorReadSession(SESSION.toString(), "Phone", line -> { })) {
            initialRequest(session);
            UUID peerSession = UUID.randomUUID();
            Map<?, ?> request = mapPath(
                    ReplicatorReadSession.requestBody(peerSession, UUID.randomUUID().toString(), "Watch"),
                    "handshake",
                    "_0",
                    "request",
                    "_0");
            var introduced = new LinkedHashMap<Object, Object>(request);
            introduced.put("relationshipState", Map.of("introduced", Map.of()));
            var watchDevice = new LinkedHashMap<Object, Object>((Map<?, ?>) request.get("device"));
            watchDevice.put("protocolVersion", Map.of("current", 16L, "minimum", 4L));
            introduced.put("device", watchDevice);
            UUID requestId = accept(
                    session, Map.of("handshake", Map.of("_0", Map.of("request", Map.of("_0", introduced)))));
            assertEquals(requestId, UUID.fromString((String) envelope(session.pollOutbound()).get("responseToID")));
            Map<?, ?> reply = mapPath(
                    (Map<?, ?>) OpackDecoder.decode((byte[]) envelope(session.pollOutbound()).get("encodedBody")),
                    "handshake",
                    "_0",
                    "response",
                    "_0");
            assertEquals(peerSession, UUID.fromString((String) reply.get("sessionID")));
            assertEquals(SESSION.toString().toUpperCase(Locale.ROOT), mapPath(reply, "device").get("id"));
            assertEquals(List.of(), mapPath(reply, "recordManifest").get("recordVersions"));
            Map<?, ?> nativeComplete = mapPath(
                    ReplicatorReadSession.completeBody(peerSession), "handshake", "_0", "complete", "_0");
            var complete = new LinkedHashMap<Object, Object>(nativeComplete);
            complete.put("relationshipState", Map.of("introduced", Map.of()));
            complete.put("mismatchedZones", List.of("another-client/unsupported-zone"));
            UUID completeId = accept(
                    session, Map.of("handshake", Map.of("_0", Map.of("complete", Map.of("_0", complete)))));
            assertEquals(completeId, UUID.fromString((String) envelope(session.pollOutbound()).get("responseToID")));
            assertNull(session.pollOutbound());
            complete.put("mismatchedZones", List.of("com.apple.nanotimekit.replicator.library/library_snapshots"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> accept(
                            session, Map.of("handshake", Map.of("_0", Map.of("complete", Map.of("_0", complete))))));
            assertNull(session.pollOutbound());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> accept(
                            session,
                            ReplicatorReadSession.requestBody(
                                    UUID.randomUUID(), UUID.randomUUID().toString(), "Watch")));
            assertNull(session.pollOutbound());
        }
    }

    @Test
    public void completesOnlyMatchingCompatibleResponseAndDoesNotAckAnAck() {
        try (var session = new ReplicatorReadSession(SESSION.toString(), "Phone", line -> { })) {
            Map<?, ?> request = initialRequest(session);
            Map<String, Object> response = Map.of(
                    "sessionID", request.get("sessionID"),
                    "relationshipState", Map.of("paired", Map.of()),
                    "device", request.get("device"),
                    "zoneVersions", Map.of(),
                    "recordManifest", Map.of("recordVersions", List.of()));
            UUID messageId =
                    accept(session, Map.of("handshake", Map.of("_0", Map.of("response", Map.of("_0", response)))));
            Map<?, ?> ack = envelope(session.pollOutbound());
            assertEquals(messageId, UUID.fromString((String) ack.get("responseToID")));
            assertTrue(((Map<?, ?>) OpackDecoder.decode((byte[]) ack.get("encodedBody"))).containsKey("ack"));
            Map<?, ?> complete = mapPath(
                    (Map<?, ?>) OpackDecoder.decode((byte[]) envelope(session.pollOutbound()).get("encodedBody")),
                    "handshake",
                    "_0",
                    "complete",
                    "_0");
            assertEquals(request.get("sessionID"), complete.get("sessionID"));
            assertEquals(List.of(), mapPath(complete, "recordManifest").get("recordVersions"));
            assertNull(session.pollOutbound());
            accept(session, Map.of("ack", Map.of("_0", Map.of())));
            assertNull(session.pollOutbound());
            accept(session, Map.of("handshake", Map.of("_0", Map.of("response", Map.of("_0", response)))));
            assertNotNull(session.pollOutbound());
            assertNull(session.pollOutbound());
        }
    }

    @Test
    public void rejectsWrongSessionOrMissingSnapshotZonesBeforeReplying() {
        try (var session = new ReplicatorReadSession(SESSION.toString(), "Phone", line -> { })) {
            Map<?, ?> request = initialRequest(session);
            var response = new LinkedHashMap<String, Object>();
            response.put("sessionID", SESSION.toString());
            response.put("relationshipState", Map.of("paired", Map.of()));
            response.put("device", request.get("device"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> accept(
                            session, Map.of("handshake", Map.of("_0", Map.of("response", Map.of("_0", response))))));
            response.put("sessionID", request.get("sessionID"));
            var device = new LinkedHashMap<Object, Object>((Map<?, ?>) request.get("device"));
            device.put("zones", List.of());
            response.put("device", device);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> accept(
                            session, Map.of("handshake", Map.of("_0", Map.of("response", Map.of("_0", response))))));
            assertNull(session.pollOutbound());
        }
    }

    @Test
    public void usesSameCanonicalPhoneIdentityInHeaderEnvelopeAndDescriptor() {
        var session = new ReplicatorReadSession(SESSION.toString(), "Current phone", line -> { });
        byte[] frame = session.initialFrame();
        var header = ReplicatorNetworkHeader.decode(Arrays.copyOf(frame, 72));
        Map<?, ?> envelope = (Map<?, ?>) OpackDecoder.decode(Arrays.copyOfRange(frame, 72, frame.length));
        assertEquals(SESSION, header.senderId);
        assertEquals(SESSION.toString().toUpperCase(Locale.ROOT), envelope.get("senderDeviceID"));
        assertEquals(header.messageId, UUID.fromString((String) envelope.get("id")));
        assertEquals(frame.length - 72, header.payloadBytes);
        Map<?, ?> body = (Map<?, ?>) OpackDecoder.decode((byte[]) envelope.get("encodedBody"));
        assertEquals(
                envelope.get("senderDeviceID"),
                mapPath(body, "handshake", "_0", "request", "_0", "device").get("id"));
    }

    @Test
    public void matchesGenuineNativePhoneHandshakeWithSnapshotZones() throws Exception {
        Map<?, ?> nativeRequest;
        try (var in = getClass().getResourceAsStream("opack-40-handshake-readonly.bin")) {
            assertNotNull(in);
            nativeRequest = mapPath((Map<?, ?>) OpackDecoder.decode(in.readAllBytes()), "handshake", "_0", "request", "_0");
        }
        Map<?, ?> ours = mapPath(
                (Map<?, ?>) OpackDecoder.decode(OpackEncoder.encode(
                        ReplicatorReadSession.requestBody(SESSION, "controlled-simulator", "Controlled codec probe"))),
                "handshake",
                "_0",
                "request",
                "_0");
        for (String key : List.of("sessionID", "relationshipState")) {
            assertEquals(nativeRequest.get(key), ours.get(key));
        }
        assertEquals(
                Map.of(
                        "library_snapshots::com.apple.nanotimekit.replicator.library", Map.of("empty", Map.of()),
                        "gallery_snapshots::com.apple.nanotimekit.replicator.library", Map.of("empty", Map.of())),
                ours.get("zoneVersions"));
        Map<?, ?> nativeDevice = mapPath(nativeRequest, "device");
        Map<?, ?> device = mapPath(ours, "device");
        for (String key : List.of("id", "name", "protocolVersion", "deviceType", "isSource", "messageTypes")) {
            assertEquals(nativeDevice.get(key), device.get(key));
        }
        // Swift dictionary iteration order differs, but key/value pairs must match.
        assertEquals(zonePairs((List<?>) nativeDevice.get("zones")), zonePairs((List<?>) device.get("zones")));
    }

    @Test
    public void handlesSplitHeadersBodiesCoalescedFramesAndWipesOwnedPayload() {
        byte[] payload = {1, 2, 3, 4, 5};
        byte[] frame = frame(payload.length, payload);
        for (int split = 0; split <= frame.length; split++) {
            List<byte[]> delivered = new ArrayList<>();
            List<byte[]> borrowed = new ArrayList<>();
            try (var reader = new ReplicatorStreamReader((header, bytes) -> {
                delivered.add(bytes.clone());
                borrowed.add(bytes);
            })) {
                reader.accept(chunk(0, false, Arrays.copyOfRange(frame, 0, split)));
                reader.accept(chunk(0, true, Arrays.copyOfRange(frame, split, frame.length)));
                assertEquals(1, delivered.size());
                assertArrayEquals(payload, delivered.get(0));
                assertArrayEquals(new byte[5], borrowed.get(0));
            }
        }
        List<Integer> sizes = new ArrayList<>();
        try (var reader = new ReplicatorStreamReader((h, p) -> sizes.add(p.length))) {
            byte[] empty = frame(0, new byte[0]);
            byte[] combined = BridgeTestBytes.concat(frame, empty, frame);
            reader.accept(chunk(5, true, combined));
            assertEquals(List.of(5, 0, 5), sizes);
        }
    }

    @Test
    public void rejectsTruncationMalformedPreambleAndAggregateAllocation() {
        try (var reader = new ReplicatorStreamReader((h, p) -> fail("Partial payload delivered"))) {
            assertThrows(IllegalArgumentException.class, () -> reader.accept(chunk(0, true, new byte[1])));
        }
        try (var reader = new ReplicatorStreamReader((h, p) -> fail("Invalid payload delivered"))) {
            assertThrows(IllegalArgumentException.class, () -> reader.accept(chunk(0, false, new byte[72])));
        }
        try (var reader = new ReplicatorStreamReader((h, p) -> fail("Partial payload delivered"))) {
            byte[] header = frame(ReplicatorNetworkHeader.MAX_PAYLOAD_BYTES, new byte[0]);
            reader.accept(chunk(0, false, header));
            reader.accept(chunk(4, false, header));
            assertThrows(IllegalStateException.class, () -> reader.accept(chunk(8, false, header)));
        }
        try (var reader = new ReplicatorStreamReader((h, p) -> { })) {
            for (int i = 0; i < 16; i++) {
                reader.accept(chunk(i, false, new byte[0]));
            }
            assertThrows(IllegalStateException.class, () -> reader.accept(chunk(16, false, new byte[0])));
        }
    }

    @Test
    public void boundsEncoderAndPreservesLengthsIntegersAndUtf8() {
        for (int n : new int[]{0, 32, 33, 255, 256, 65535, 65536}) {
            byte[] bytes = BridgeTestBytes.repeated(0x5a, n);
            assertArrayEquals(bytes, (byte[]) OpackDecoder.decode(OpackEncoder.encode(bytes)));
        }
        List<Long> numbers = List.of(
                -1L, -2L, Long.MIN_VALUE, 0L, 39L, 40L, 255L, 256L, 65535L, 65536L, 0xffffffffL, 0x100000000L);
        assertEquals(numbers, OpackDecoder.decode(OpackEncoder.encode(numbers)));
        assertEquals("Preview 🌍", OpackDecoder.decode(OpackEncoder.encode("Preview 🌍")));
        assertThrows(IllegalArgumentException.class, () -> OpackEncoder.encode(new byte[OpackDecoder.MAX_BYTES]));
        assertThrows(IllegalArgumentException.class, () -> OpackEncoder.encode(Map.of(1, "invalid")));
    }

    // --- ReplicatorNetworkHeader ---

    @Test
    public void readsAndReproducesActualNativeBinaryGetter() throws Exception {
        // Native NetworkSyncHeader.data getter, not our encoder or OPACKCoder.
        byte[] bytes = nativeHeader();
        var header = ReplicatorNetworkHeader.decode(bytes);
        assertEquals(UUID.fromString("11223344-5566-7788-9900-aabbccddeeff"), header.messageId);
        assertEquals(UUID.fromString("22334455-6677-8899-0011-aabbccddeeff"), header.senderId);
        assertEquals(432, header.payloadBytes);
        assertEquals(ReplicatorNetworkHeader.MessageType.DATA, header.messageType);
        assertEquals(1, header.sequenceCount);
        assertEquals(0, header.sequenceIndex);
        assertEquals(ReplicatorNetworkHeader.Priority.HIGH, header.priority);
        assertArrayEquals(bytes, header.encode());
    }

    @Test
    public void matchesEveryNativeMessageTypeAndPriority() throws Exception {
        byte[] all;
        try (var in = getClass().getResourceAsStream("replicator-39-native-header-enums.bin")) {
            assertNotNull(in);
            all = in.readAllBytes();
        }
        assertEquals(15 * 72, all.length);
        int offset = 0;
        for (var type : ReplicatorNetworkHeader.MessageType.values()) {
            for (var priority : ReplicatorNetworkHeader.Priority.values()) {
                byte[] encoded = Arrays.copyOfRange(all, offset, offset + 72);
                var decoded = ReplicatorNetworkHeader.decode(encoded);
                assertEquals(type, decoded.messageType);
                assertEquals(priority, decoded.priority);
                assertArrayEquals(encoded, decoded.encode());
                offset += 72;
            }
        }
    }

    @Test
    public void rejectsInvalidPreambleAndBoundsBeforePayloadAllocation() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> ReplicatorNetworkHeader.decode(null));
        for (int size : new int[]{0, 20, 71, 73}) {
            assertThrows(IllegalArgumentException.class, () -> ReplicatorNetworkHeader.decode(new byte[size]));
        }
        byte[] prefix = nativeHeader();
        prefix[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> ReplicatorNetworkHeader.decode(prefix));
        for (int[] change : new int[][]{
            {16, 71},
            {16, -1},
            {52, -1},
            {52, ReplicatorNetworkHeader.MAX_PAYLOAD_BYTES + 1},
            {56, 5},
            {56, -1},
            {60, 0},
            {60, ReplicatorNetworkHeader.MAX_SEQUENCE_COUNT + 1},
            {64, -1},
            {64, 1},
            {68, 3},
            {68, -1}
        }) {
            byte[] changed = nativeHeader();
            ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN).putInt(change[0], change[1]);
            assertThrows(IllegalArgumentException.class, () -> ReplicatorNetworkHeader.decode(changed));
        }
    }

    @Test
    public void acceptsNativeEmptyFailureAndBoundedSequence() throws Exception {
        byte[] bytes = nativeHeader();
        ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(52, 0).putInt(56, 3).putInt(60, 2).putInt(64, 1).putInt(68, 2);
        var header = ReplicatorNetworkHeader.decode(bytes);
        assertEquals(ReplicatorNetworkHeader.MessageType.FAILURE, header.messageType);
        assertEquals(ReplicatorNetworkHeader.Priority.LOW, header.priority);
        assertEquals(1, header.sequenceIndex);
        assertEquals(0, header.payloadBytes);
        assertArrayEquals(bytes, header.encode());
    }

    // --- OpackDecoder ---

    @Test
    public void decodesActualNativeReplicatorEncodableWitnesses() throws Exception {
        // Actual watchOS26.2 native types encoded by ReplicatorEngine.OPACKCoder.
        // These are controlled codec samples, not paired-device wire captures.
        Map<?, ?> header = nativeMap("network-header");
        assertEquals(9, header.size());
        assertEquals("00112233-4455-6677-8899-AABBCCDDEEFF", header.get("prefix"));
        assertEquals("11223344-5566-7788-9900-AABBCCDDEEFF", header.get("messageID"));
        assertEquals("22334455-6677-8899-0011-AABBCCDDEEFF", header.get("senderID"));
        assertEquals(100L, header.get("headerLength"));
        assertEquals(432L, header.get("length"));
        assertEquals(0L, header.get("messageType"));
        assertEquals(1L, header.get("sequenceCount"));
        assertEquals(0L, header.get("sequenceIndex"));
        assertEquals(0L, header.get("priority"));

        Map<?, ?> message = nativeMap("message");
        assertEquals(6, message.size());
        assertEquals(header.get("messageID"), message.get("id"));
        assertNull(message.get("responseToID"));
        assertEquals("controlled.codec.probe", message.get("messageType"));
        assertEquals("controlled-simulator", message.get("senderDeviceID"));
        assertEquals(8L, message.get("protocolVersion"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, (byte[]) message.get("encodedBody"));
        assertEquals(Map.of("ack", Map.of("_0", Map.of())), nativeMap("ack"));

        Map<?, ?> advertisement = nativeMap("advertisement");
        assertEquals(Map.of(), advertisement.get("zoneVersions"));
        Map<?, ?> device = (Map<?, ?>) advertisement.get("remoteDevice");
        assertEquals("controlled-simulator", device.get("id"));
        assertEquals(4L, device.get("deviceType"));
        assertEquals(Map.of("current", 8L, "minimum", 8L), device.get("protocolVersion"));
        assertEquals(false, device.get("isSource"));
        assertEquals(List.of(), device.get("zones"));
        assertEquals(List.of(), device.get("messageTypes"));
        assertNull(device.get("idsIdentityBlob"));

        Map<?, ?> handshake = mapPath(nativeMap("handshake"), "handshake", "_0", "request", "_0");
        assertEquals("33445566-7788-9900-1122-AABBCCDDEEFF", handshake.get("sessionID"));
        assertEquals(Map.of("paired", Map.of()), handshake.get("relationshipState"));
        assertEquals(Map.of("controlled-zone", Map.of("empty", Map.of())), handshake.get("zoneVersions"));
        assertEquals(device.get("id"), mapPath(handshake, "device").get("id"));

        Map<?, ?> modern = mapPath(nativeMap("sync"), "sync", "_0");
        Map<?, ?> legacy = mapPath(nativeMap("sync-explicit-v0"), "sync", "_0");
        assertEquals(handshake.get("sessionID"), modern.get("sessionID"));
        assertEquals(modern.get("sessionID"), legacy.get("sessionID"));
        Map<?, ?> record = mapPath(modern, "record");
        assertEquals(6L, record.get("protocolVersion"));
        assertEquals(
                Map.of(
                        "identifier", "controlled-snapshot",
                        "ownership", Map.of("local", Map.of()),
                        "zoneIdentifier", Map.of("id", "controlled-zone", "clientID", "controlled-client")),
                record.get("id"));
        Map<?, ?> data = mapPath(record, "value", "data");
        Map<?, ?> metadata = mapPath(data, "_0");
        assertEquals(record.get("id"), metadata.get("id"));
        assertEquals("44556677-8899-0011-2233-AABBCCDDEEFF", metadata.get("version"));
        assertEquals(Map.of("all", Map.of()), metadata.get("destination"));
        assertEquals(0L, metadata.get("options"));
        assertNull(metadata.get("expiration"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, (byte[]) data.get("_1"));

        Map<?, ?> oldRecord = mapPath(legacy, "record");
        assertFalse(oldRecord.containsKey("protocolVersion"));
        assertEquals(
                Map.of(
                        "identifier", "controlled-snapshot",
                        "ownership", Map.of("local", Map.of()),
                        "zone", "controlled-zone"),
                oldRecord.get("id"));
        assertEquals(oldRecord.get("id"), mapPath(oldRecord, "value", "data", "_0").get("id"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, (byte[]) mapPath(oldRecord, "value", "data").get("_1"));
    }

    @Test
    public void decodesActualWatchOsCoreUtilsScalarEncoding() throws Exception {
        byte[] payload;
        try (var stream = getClass().getResourceAsStream("opack-39-scalars.bin")) {
            assertNotNull(stream);
            payload = stream.readAllBytes();
        }
        // Produced by watchOS26.2 CoreUtils, not our own encoder or a wire record.
        List<?> values = (List<?>) OpackDecoder.decode(payload);
        assertEquals(27, values.size());
        assertEquals(true, values.get(0));
        assertEquals(false, values.get(1));
        assertNull(values.get(2));
        assertEquals(0L, values.get(3));
        assertEquals(39L, values.get(4));
        assertEquals(40L, values.get(5));
        assertEquals(300L, values.get(6));
        assertEquals(70000L, values.get(7));
        assertEquals(1099511627776L, values.get(8));
        assertEquals(-1L, values.get(9));
        assertEquals(1.5, (Double) values.get(10), 0);
        assertEquals(-12.25, (Double) values.get(11), 0);
        assertEquals(750000000.25, (Double) values.get(12), 0);
        assertEquals("00112233-4455-6677-8899-aabbccddeeff", values.get(13));
        assertEquals("", values.get(14));
        assertEquals("a", values.get(15));
        assertEquals("a", values.get(16));
        assertEquals("native snapshot", values.get(17));
        assertEquals("native snapshot", values.get(18));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, (byte[]) values.get(19));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, (byte[]) values.get(20));
        assertEquals("x".repeat(300), values.get(21));
        assertEquals(List.of("nested", "native snapshot"), values.get(22));
        assertEquals(Map.of("id", "native snapshot", "flags", true), values.get(23));
        assertArrayEquals(new byte[0], (byte[]) values.get(24));
        assertEquals("after empty", values.get(25));
        assertEquals("after empty", values.get(26));
    }

    @Test
    public void equalInlineValuesRetainDistinctReferenceIndices() {
        // Independently accepted by the watchOS26.2 native OPACK decoder.
        assertEquals(
                List.of("a", "a", "a"),
                OpackDecoder.decode(new byte[]{(byte) 0xd3, 0x41, 'a', 0x41, 'a', (byte) 0xa1}));
        assertEquals(
                List.of("a", "a"),
                OpackDecoder.decode(new byte[]{(byte) 0xd2, 0x41, 'a', (byte) 0xc3, 0, 0, 0, 0}));
        assertEquals(
                List.of("a", "a"),
                OpackDecoder.decode(new byte[]{(byte) 0xd2, 0x41, 'a', (byte) 0xc4, 0, 0, 0, 0, 0, 0, 0, 0}));
    }

    @Test
    public void decodesNativeUtf8AndFourByteLengthAtStringBound() throws Exception {
        byte[] payload;
        try (var stream = getClass().getResourceAsStream("opack-39-boundary-strings.bin")) {
            assertNotNull(stream);
            payload = stream.readAllBytes();
        }
        List<?> values = (List<?>) OpackDecoder.decode(payload);
        assertEquals(List.of("x".repeat(65535), "x".repeat(65536), "Превью 🌍", "Превью 🌍"), values);
    }

    @Test
    public void refusesAmbiguousKeysInvalidTextAndNonFiniteNumbers() {
        for (byte[] malformed : List.of(
                new byte[]{(byte) 0xe2, 0x41, 'a', 0x08, (byte) 0xa0, 0x09},
                new byte[]{(byte) 0xe1, 0x09, 0x08},
                new byte[]{0x42, (byte) 0xc3, 0x28},
                new byte[]{0x35, 0, 0, (byte) 0x80, 0x7f},
                new byte[]{0x36, 0, 0, 0, 0, 0, 0, (byte) 0xf8, 0x7f},
                new byte[]{0x06, 0, 0, 0, 0, 0, 0, (byte) 0xf0, 0x7f})) {
            assertThrows(IllegalArgumentException.class, () -> OpackDecoder.decode(malformed));
        }
    }

    @Test
    public void rejectsOverflowingWideLengthsBeforeAllocating() {
        for (byte[] malformed : List.of(
                new byte[]{0x64, 1, 0, 0, 0, 0, 0, 0, (byte) 0x80, 'a'},
                new byte[]{(byte) 0x94, 1, 0, 0, 0, 0, 0, 0, (byte) 0x80, 1},
                new byte[]{0x63, 1, 0, 1, 0},
                new byte[]{(byte) 0xd2, 0x41, 'a', (byte) 0xc3, 0, 0, 0})) {
            assertThrows(IllegalArgumentException.class, () -> OpackDecoder.decode(malformed));
        }
    }

    @Test
    public void decodesStateUpdateDictionary() {
        // {"wristState": 1, "charging": true, "lockState": 0} as OPACK:
        // E3 (dict of 3) ; key strings 0x40+len ; small ints 0x08+n ; bool 0x01.
        byte[] opack = new byte[]{
            (byte) 0xE3,
            0x4A, 'w', 'r', 'i', 's', 't', 'S', 't', 'a', 't', 'e',
            0x09, // int 1
            0x48, 'c', 'h', 'a', 'r', 'g', 'i', 'n', 'g',
            0x01, // true
            0x49, 'l', 'o', 'c', 'k', 'S', 't', 'a', 't', 'e',
            0x08, // int 0
        };
        Object decoded = OpackDecoder.decode(opack);
        assertTrue(decoded instanceof Map);
        Map<?, ?> map = (Map<?, ?>) decoded;
        assertEquals(3, map.size());
        assertEquals(1L, map.get("wristState"));
        assertEquals(Boolean.TRUE, map.get("charging"));
        assertEquals(0L, map.get("lockState"));
    }

    @Test
    public void decodesUuidAndSizedInts() {
        // {"id": UUID(00112233-4455-6677-8899-aabbccddeeff), "n": 300 as u16}
        byte[] opack = new byte[]{
            (byte) 0xE2,
            0x42, 'i', 'd',
            0x05, 0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
            (byte) 0x88, (byte) 0x99, (byte) 0xaa, (byte) 0xbb, (byte) 0xcc, (byte) 0xdd, (byte) 0xee, (byte) 0xff,
            0x41, 'n',
            0x31, 0x2C, 0x01, // u16 300 little-endian
        };
        Map<?, ?> map = (Map<?, ?>) OpackDecoder.decode(opack);
        assertEquals("00112233-4455-6677-8899-aabbccddeeff", map.get("id"));
        assertEquals(300L, map.get("n"));
    }

    @Test
    public void decodesListAndObjectReferences() {
        // ["a", "a"] with the second string encoded as object reference 0xA0.
        byte[] opack = new byte[]{
            (byte) 0xD2,
            0x41, 'a',
            (byte) 0xA0,
        };
        Object decoded = OpackDecoder.decode(opack);
        assertTrue(decoded instanceof List);
        List<?> list = (List<?>) decoded;
        assertEquals(List.of("a", "a"), list);
    }

    @Test
    public void rejectsTruncatedInput() {
        assertThrows(IllegalArgumentException.class, () -> OpackDecoder.decode(new byte[]{0x4A, 'w', 'r'}));
    }

    @Test
    public void rejectsTrailingBytes() {
        assertThrows(IllegalArgumentException.class, () -> OpackDecoder.decode(new byte[]{0x01, 0x01}));
    }

    @Test
    public void rejectsOversized() {
        assertThrows(
                IllegalArgumentException.class, () -> OpackDecoder.decode(new byte[OpackDecoder.MAX_BYTES + 1]));
    }

    @Test
    public void summarizeBoundsBytes() {
        byte[] opack = new byte[]{(byte) 0xE1, 0x41, 'b', 0x73, 1, 2, 3}; // {"b": 010203}
        Map<?, ?> map = (Map<?, ?>) OpackDecoder.decode(opack);
        assertEquals("{\"b\"=bytes(3)}", OpackDecoder.summarize(map));
    }
}
