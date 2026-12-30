package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * CompanionSync V2 reset/delta session on {@code com.apple.private.alloy.eventkitsync}.
 *
 * <p>Frames share the 23S303 SYMessageHeader/SYPeer/SYVectorClock header schema with the
 * clock-face service, but EventKitSync uses message IDs 0x66 start, 0x67 batch and 0x69 end,
 * an ICS-only start metadata archive, an end frame without rollback fields, and EventKit
 * change envelopes inside SYSyncBatch field 4.</p>
 */
final class EventKitSyncProtocol {
    static final int START = 0x66;
    static final int BATCH = 0x67;
    static final int END = 0x69;
    static final int MAX_BATCH_BYTES = 512 * 1024;
    static final int MAX_RESPONSE_BYTES = 16 * 1024;
    static final int MAX_CHANGES = 256;
    static final double MIN_TIMEOUT = 90.0;
    static final double MAX_TIMEOUT = 1800.0;

    /** One CompanionSync SYChange wrapper around a NativeEventKitSyncCodec payload. */
    record ChangeEnvelope(int type, UUID objectId, long version, byte[] changeData, String sequencer) {
        ChangeEnvelope(int type, UUID objectId, long version, byte[] changeData) {
            this(type, objectId, version, changeData, null);
        }
    }

    record Frame(int messageId, byte[] header, String session, boolean reset, double deadline,
                 long batchIndex, List<ChangeEnvelope> changes, byte[] metadata) implements AutoCloseable {
        @Override public void close() {
            if (header != null) Arrays.fill(header, (byte) 0);
            if (metadata != null) Arrays.fill(metadata, (byte) 0);
            if (changes != null) {
                for (ChangeEnvelope change : changes) {
                    if (change != null && change.changeData() != null) {
                        Arrays.fill(change.changeData(), (byte) 0);
                    }
                }
            }
        }
    }

    record Response(int type, ClockFaceSyncHeaderCodec.Header header, String session,
                    long index, boolean accepted, boolean hasError, boolean didRollback) { }

    private EventKitSyncProtocol() { }

    static byte[] start(byte[] header, String session, boolean reset, double timeout) {
        var value = ClockFaceSyncHeaderCodec.decode(header);
        validateSession(session);
        if (!Double.isFinite(timeout) || timeout < MIN_TIMEOUT || timeout > MAX_TIMEOUT) throw invalid("timeout");
        byte[] sessionData = null;
        byte[] metadata = null;
        try (WipeableByteArrayOutputStream out = prefix(START)) {
            sessionData = sessionBytes(session);
            metadata = senderMetadata();
            writeBytes(out, 1, header);
            writeVarint(out, 2, reset ? 1 : 0);
            writeBytes(out, 3, sessionData);
            writeVarint(out, 4, 0);
            writeVarint(out, 5, 0);
            writeFixed64(out, 6, Double.doubleToRawLongBits(value.timestamp() + timeout));
            writeBytes(out, 7, metadata);
            if (out.size() > MAX_BATCH_BYTES) throw invalid("start size");
            return out.toByteArray();
        } finally {
            if (sessionData != null) Arrays.fill(sessionData, (byte) 0);
            if (metadata != null) Arrays.fill(metadata, (byte) 0);
        }
    }

    static byte[] batch(byte[] header, String session, int index, List<ChangeEnvelope> changes) {
        ClockFaceSyncHeaderCodec.decode(header);
        validateSession(session);
        if (index < 0 || index > 128) throw invalid("batch index");
        if (changes == null || changes.isEmpty() || changes.size() > MAX_CHANGES) throw invalid("change count");
        byte[] sessionData = null;
        try (WipeableByteArrayOutputStream out = prefix(BATCH)) {
            sessionData = sessionBytes(session);
            writeBytes(out, 1, header);
            writeBytes(out, 2, sessionData);
            writeVarint(out, 3, index);
            int size = out.size() + 8;
            for (ChangeEnvelope change : changes) {
                byte[] encoded = encodeChange(change);
                int encodedLength = encoded.length;
                try {
                    if (encodedLength > MAX_BATCH_BYTES - size) throw invalid("batch size");
                    writeBytes(out, 4, encoded);
                } finally {
                    Arrays.fill(encoded, (byte) 0);
                }
                size += encodedLength + 8;
            }
            if (out.size() > MAX_BATCH_BYTES) throw invalid("batch size");
            return out.toByteArray();
        } finally {
            if (sessionData != null) Arrays.fill(sessionData, (byte) 0);
        }
    }

    static byte[] end(byte[] header, String session) {
        ClockFaceSyncHeaderCodec.decode(header);
        validateSession(session);
        byte[] sessionData = null;
        try (WipeableByteArrayOutputStream out = prefix(END)) {
            sessionData = sessionBytes(session);
            writeBytes(out, 1, header);
            writeBytes(out, 2, sessionData);
            return out.toByteArray();
        } finally {
            if (sessionData != null) Arrays.fill(sessionData, (byte) 0);
        }
    }

    static byte[] encodeChange(ChangeEnvelope change) {
        if (change == null || change.objectId() == null || change.changeData() == null
                || change.changeData().length == 0 || change.changeData().length > NativeEventKitSyncCodec.MAX_CHANGE_BYTES
                || change.type() < 0 || change.type() > 0x7fff_ffff || change.version() < 0
                || change.version() > 0x7fff_ffff) throw invalid("change");
        byte[] idBytes = null;
        try (WipeableByteArrayOutputStream out = new WipeableByteArrayOutputStream()) {
            idBytes = uuidBytes(change.objectId());
            writeVarint(out, 1, change.type());
            writeBytes(out, 2, idBytes);
            writeVarint(out, 3, change.version());
            writeBytes(out, 4, change.changeData());
            if (change.sequencer() != null) {
                byte[] sequencer = change.sequencer().getBytes(StandardCharsets.UTF_8);
                try {
                    if (sequencer.length == 0 || sequencer.length > 256) throw invalid("sequencer");
                    for (byte b : sequencer) if ((b & 255) < 0x20 || (b & 255) > 0x7e) throw invalid("sequencer");
                    writeBytes(out, 5, sequencer);
                } finally {
                    Arrays.fill(sequencer, (byte) 0);
                }
            }
            return out.toByteArray();
        } finally {
            if (idBytes != null) Arrays.fill(idBytes, (byte) 0);
        }
    }

    static ChangeEnvelope parseChange(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > NativeEventKitSyncCodec.MAX_CHANGE_BYTES + 256) {
            throw invalid("change");
        }
        ProtoReader reader = new ProtoReader(bytes);
        Integer type = null;
        UUID objectId = null;
        Long version = null;
        byte[] data = null;
        String sequencer = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        require(wire == 0);
                        if (type != null) throw invalid("change type");
                        type = checkedInt(reader.varint(), 0x7fff_ffff);
                    }
                    case 2 -> {
                        require(wire == 2);
                        if (objectId != null) throw invalid("change object");
                        byte[] rawId = reader.bytes();
                        try {
                            objectId = readUuid(rawId);
                        } finally {
                            Arrays.fill(rawId, (byte) 0);
                        }
                    }
                    case 3 -> {
                        require(wire == 0);
                        if (version != null) throw invalid("change version");
                        version = reader.varint();
                        if (version < 0 || version > 0x7fff_ffffL) throw invalid("change version");
                    }
                    case 4 -> {
                        require(wire == 2);
                        if (data != null) throw invalid("change data");
                        data = reader.bytes();
                    }
                    case 5 -> {
                        require(wire == 2);
                        if (sequencer != null) throw invalid("sequencer");
                        byte[] raw = reader.bytes();
                        try {
                            if (raw.length == 0 || raw.length > 256) throw invalid("sequencer");
                            for (byte b : raw) if ((b & 255) < 0x20 || (b & 255) > 0x7e) throw invalid("sequencer");
                            sequencer = new String(raw, StandardCharsets.US_ASCII);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                    }
                    default -> throw invalid("change field");
                }
            }
            if (type == null || objectId == null || version == null || data == null
                    || data.length == 0 || data.length > NativeEventKitSyncCodec.MAX_CHANGE_BYTES) throw invalid("change");
            ChangeEnvelope envelope = new ChangeEnvelope(type, objectId, version, data, sequencer);
            ok = true;
            return envelope;
        } finally {
            if (!ok && data != null) Arrays.fill(data, (byte) 0);
        }
    }

    static void validateRequest(byte[] packet) {
        try (Frame ignored = parseRequest(packet)) {
            // Validation side effect only; close() wipes all parsed copies.
        }
    }

    static Frame parseRequest(byte[] packet) {
        if (packet == null || packet.length < 4 || packet.length > MAX_BATCH_BYTES + 3
                || packet[1] != 0 || (packet[2] & 255) > 3) throw invalid("frame");
        int messageId = packet[0] & 255;
        if (messageId != START && messageId != BATCH && messageId != END) throw invalid("message id");
        ProtoReader reader = new ProtoReader(packet, 3);
        byte[] header = null, metadata = null;
        String session = null;
        boolean reset = false;
        double deadline = 0.0;
        long batchIndex = -1L;
        List<ChangeEnvelope> changes = new ArrayList<>();
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 1) {
                    require(wire == 2);
                    if (header != null) throw invalid("header");
                    header = reader.bytes();
                } else if (messageId == START) {
                    switch (field) {
                        case 2 -> {
                            require(wire == 0);
                            reset = bool(reader.varint());
                        }
                        case 3 -> {
                            require(wire == 2);
                            if (session != null) throw invalid("session");
                            byte[] rawSession = reader.bytes();
                            try {
                                session = readAscii(rawSession);
                            } finally {
                                Arrays.fill(rawSession, (byte) 0);
                            }
                        }
                        case 4, 5 -> {
                            require(wire == 0);
                            reader.varint();
                        }
                        case 6 -> {
                            require(wire == 1);
                            deadline = Double.longBitsToDouble(reader.fixed64());
                        }
                        case 7 -> {
                            require(wire == 2);
                            if (metadata != null) throw invalid("metadata");
                            metadata = reader.bytes();
                        }
                        default -> throw invalid("start field");
                    }
                } else if (messageId == BATCH) {
                    switch (field) {
                        case 2 -> {
                            require(wire == 2);
                            if (session != null) throw invalid("session");
                            byte[] rawSession = reader.bytes();
                            try {
                                session = readAscii(rawSession);
                            } finally {
                                Arrays.fill(rawSession, (byte) 0);
                            }
                        }
                        case 3 -> {
                            require(wire == 0);
                            if (batchIndex != -1L) throw invalid("batch index");
                            batchIndex = reader.varint();
                        }
                        case 4 -> {
                            require(wire == 2);
                            if (changes.size() >= MAX_CHANGES) throw invalid("change count");
                            byte[] rawChange = reader.bytes();
                            ChangeEnvelope change = null;
                            boolean added = false;
                            try {
                                change = parseChange(rawChange);
                                changes.add(change);
                                added = true;
                            } finally {
                                Arrays.fill(rawChange, (byte) 0);
                                if (!added && change != null && change.changeData() != null) {
                                    Arrays.fill(change.changeData(), (byte) 0);
                                }
                            }
                        }
                        default -> throw invalid("batch field");
                    }
                } else {
                    if (field == 2) {
                        require(wire == 2);
                        if (session != null) throw invalid("session");
                        byte[] rawSession = reader.bytes();
                        try {
                            session = readAscii(rawSession);
                        } finally {
                            Arrays.fill(rawSession, (byte) 0);
                        }
                    } else {
                        throw invalid("end field");
                    }
                }
            }
            if (header == null || session == null) throw invalid("required field");
            validateSession(session);
            ClockFaceSyncHeaderCodec.Header decodedHeader = ClockFaceSyncHeaderCodec.decode(header);
            if (decodedHeader.version() != 2 || decodedHeader.sequence() < 1
                    || !Long.valueOf(1).equals(decodedHeader.clocks().get(decodedHeader.peer()))) {
                throw invalid("header");
            }
            if (messageId == START) {
                if (metadata == null || !Double.isFinite(deadline) || deadline <= 0) throw invalid("start");
            } else if (messageId == BATCH) {
                if (batchIndex < 0 || batchIndex > 128 || changes.isEmpty()) throw invalid("batch");
            }
            Frame frame = new Frame(messageId, header, session, reset, deadline, batchIndex, List.copyOf(changes), metadata);
            ok = true;
            return frame;
        } finally {
            if (!ok) {
                if (header != null) Arrays.fill(header, (byte) 0);
                if (metadata != null) Arrays.fill(metadata, (byte) 0);
                EventKitCalendarCommand.wipeChanges(changes);
            }
        }
    }

    /** Parses a Watch reply using the shared CompanionSync response envelope schema. */
    static Response parseResponse(byte[] packet) {
        if (packet == null || packet.length < 4 || packet.length > MAX_RESPONSE_BYTES || packet[1] != 0) {
            throw invalid("response");
        }
        int type = packet[0] & 255;
        if (type != START && type != BATCH && type != END) throw invalid("response type");
        ProtoReader reader = new ProtoReader(packet, 2);
        ClockFaceSyncHeaderCodec.Header header = null;
        String session = null;
        boolean accepted = true;
        boolean hasAccepted = false;
        boolean hasError = false;
        boolean didRollback = false;
        long index = -1L;
        int seenMask = 0;
        while (reader.hasNext()) {
            int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
            if (field < 1 || field > 7) throw invalid("response field");
            int bit = 1 << field;
            if ((seenMask & bit) != 0) throw invalid("response duplicate field");
            seenMask |= bit;
            if (field == 1) {
                require(wire == 2);
                byte[] rawHeader = reader.bytes();
                try {
                    header = ClockFaceSyncHeaderCodec.decode(rawHeader);
                } finally {
                    Arrays.fill(rawHeader, (byte) 0);
                }
                if (header.version() != 2 || header.sequence() < 1) throw invalid("response header");
            } else if (field == 2) {
                require(wire == 2);
                byte[] rawSession = reader.bytes();
                try {
                    session = readAscii(rawSession);
                } finally {
                    Arrays.fill(rawSession, (byte) 0);
                }
            } else if (type == START) {
                switch (field) {
                    case 3 -> {
                        require(wire == 0);
                        accepted = bool(reader.varint());
                        hasAccepted = true;
                    }
                    case 4 -> {
                        require(wire == 2);
                        byte[] rawError = reader.bytes();
                        try {
                            hasError = true;
                        } finally {
                            Arrays.fill(rawError, (byte) 0);
                        }
                    }
                    case 5, 6 -> {
                        require(wire == 0);
                        bool(reader.varint());
                    }
                    case 7 -> {
                        require(wire == 2);
                        byte[] rawMetadata = reader.bytes();
                        Arrays.fill(rawMetadata, (byte) 0);
                    }
                    default -> throw invalid("response field");
                }
            } else if (type == BATCH) {
                switch (field) {
                    case 3 -> {
                        require(wire == 0);
                        index = reader.varint();
                        if (index < 0) throw invalid("response index");
                    }
                    case 4 -> {
                        require(wire == 2);
                        byte[] rawError = reader.bytes();
                        try {
                            hasError = true;
                        } finally {
                            Arrays.fill(rawError, (byte) 0);
                        }
                    }
                    default -> throw invalid("response field");
                }
            } else {
                switch (field) {
                    case 3 -> {
                        require(wire == 2);
                        byte[] rawError = reader.bytes();
                        try {
                            hasError = true;
                        } finally {
                            Arrays.fill(rawError, (byte) 0);
                        }
                    }
                    case 4 -> {
                        require(wire == 0);
                        didRollback = bool(reader.varint());
                    }
                    default -> throw invalid("response field");
                }
            }
        }
        if (header == null || session == null) throw invalid("response");
        validateSession(session);
        if (type == START && !hasAccepted) throw invalid("response");
        if (type == BATCH && index < 0) throw invalid("response");
        return new Response(type, header, session, index, accepted, hasError, didRollback);
    }

    /** NSKeyedArchiver metadata observed in EventKitSync start frames: {"encoding": ["ICS"]}. */
    static byte[] senderMetadata() {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        Map<String, Object> root = new LinkedHashMap<>();
        objects.add(root);
        root.put("NS.keys", List.of(new AppleBinaryPropertyList.Uid(2)));
        root.put("NS.objects", List.of(new AppleBinaryPropertyList.Uid(3)));
        root.put("$class", new AppleBinaryPropertyList.Uid(6));
        objects.add("encoding");
        Map<String, Object> array = new LinkedHashMap<>();
        objects.add(array);
        array.put("NS.objects", List.of(new AppleBinaryPropertyList.Uid(4)));
        array.put("$class", new AppleBinaryPropertyList.Uid(5));
        objects.add("ICS");
        Map<String, Object> arrayClass = new LinkedHashMap<>();
        arrayClass.put("$classname", "NSArray");
        arrayClass.put("$classes", List.of("NSArray", "NSObject"));
        objects.add(arrayClass);
        Map<String, Object> dictionaryClass = new LinkedHashMap<>();
        dictionaryClass.put("$classname", "NSDictionary");
        dictionaryClass.put("$classes", List.of("NSDictionary", "NSObject"));
        objects.add(dictionaryClass);
        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("$version", 100000L);
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", objects);
        return AppleBinaryPropertyList.encode(archive);
    }

    // --- Low-level writers/readers ---

    private static WipeableByteArrayOutputStream prefix(int messageId) {
        WipeableByteArrayOutputStream out = new WipeableByteArrayOutputStream();
        out.write(messageId);
        out.write(0);
        out.write(0);
        return out;
    }

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] value) {
        ClockFaceSyncHeaderCodec.field(out, field, value);
    }

    private static void writeVarint(ByteArrayOutputStream out, int field, long value) {
        ClockFaceSyncHeaderCodec.integer(out, field, value);
    }

    private static void writeFixed64(ByteArrayOutputStream out, int field, long bits) {
        rawVarint(out, (field << 3) | 1);
        for (int i = 0; i < 8; i++) out.write((int) (bits >>> (8 * i)) & 255);
    }

    private static void rawVarint(ByteArrayOutputStream out, long value) {
        do {
            int next = (int) (value & 127);
            value >>>= 7;
            out.write(value == 0 ? next : next | 128);
        } while (value != 0);
    }

    private static void validateSession(String session) {
        if (session == null || !session.matches("[WP][0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}")) {
            throw invalid("session");
        }
    }

    private static byte[] sessionBytes(String session) {
        validateSession(session);
        return session.getBytes(StandardCharsets.US_ASCII);
    }

    private static String readAscii(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 128) throw invalid("text");
        for (byte b : bytes) if ((b & 255) < 0x20 || (b & 255) > 0x7e) throw invalid("text");
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static byte[] uuidBytes(UUID id) {
        if (id == null) throw invalid("uuid");
        return id.toString().toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
    }

    private static UUID readUuid(byte[] bytes) {
        if (bytes == null || bytes.length != 36) throw invalid("uuid");
        try {
            return UUID.fromString(new String(bytes, StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException failure) {
            throw invalid("uuid");
        }
    }

    private static boolean bool(long value) {
        if (value != 0 && value != 1) throw invalid("boolean");
        return value == 1;
    }

    private static int checkedInt(long value, int max) {
        if (value < 0 || value > max) throw invalid("integer");
        return (int) value;
    }

    private static void require(boolean condition) {
        if (!condition) throw invalid("field");
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid EventKit sync session " + reason);
    }

    private static final class ProtoReader {
        private final byte[] bytes;
        private int offset;

        ProtoReader(byte[] bytes) {
            this(bytes, 0);
        }

        ProtoReader(byte[] bytes, int offset) {
            if (bytes == null) throw invalid("reader");
            this.bytes = bytes;
            this.offset = offset;
        }

        boolean hasNext() {
            return offset < bytes.length;
        }

        int tag() {
            long value = varint();
            if (value < 8 || value > 0xffff_ffffL || (value >>> 3) > 0x1fff_ffffL) throw invalid("tag");
            return (int) value;
        }

        long varint() {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (offset >= bytes.length) throw invalid("varint");
                int next = bytes[offset++] & 0xff;
                if (shift == 63 && next > 1) throw invalid("varint");
                value |= (long) (next & 127) << shift;
                if ((next & 128) == 0) return value;
            }
            throw invalid("varint");
        }

        byte[] bytes() {
            long length = varint();
            if (length < 0 || length > bytes.length - offset) throw invalid("bytes");
            byte[] value = Arrays.copyOfRange(bytes, offset, offset + (int) length);
            offset += (int) length;
            return value;
        }

        long fixed64() {
            if (bytes.length - offset < 8) throw invalid("fixed64");
            long value = 0;
            for (int i = 0; i < 8; i++) value |= (long) (bytes[offset++] & 255) << (8 * i);
            return value;
        }
    }
}
