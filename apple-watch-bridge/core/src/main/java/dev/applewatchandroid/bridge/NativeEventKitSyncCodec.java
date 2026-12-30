package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/**
 * EventKitSync change payloads transported as CompanionSync {@code SYChange.changeData}
 * over {@code com.apple.private.alloy.eventkitsync}.
 *
 * <p>Field layouts below match watchOS 26.2 {@code eventkitsyncd} and 26.5 simulator captures.
 * Each payload contains one of four wrapper messages plus outer fixed32 field 20
 * ({@code NEKPBProtoBuffMessage._packetNumber}: low 31 bits monotonic counter, bit 31 set by
 * the native serializer).</p>
 */
final class NativeEventKitSyncCodec {
    static final String TOPIC = "com.apple.private.alloy.eventkitsync";
    static final String MUTATION_TOPIC = "com.apple.private.alloy.eventkitmutation";
    static final int MAX_CHANGE_BYTES = 1024 * 1024;
    static final long NO_TRAILER = -1L;
    static final long MAX_TRAILER = 0xffff_ffffL;
    private static final int MAX_TEXT_BYTES = 4096;
    private static final int MAX_ICS_BYTES = EventKitIcsCodec.MAX_ICS_BYTES + 16;

    sealed interface Change permits SourceChange, CalendarChange, EventChange, DeletionChange { }

    /** NEKSourceWrapper: phone-local event source. Captured kinds: 0 Default (local), 5 Other. */
    record SourceChange(UUID persistentId, String title, int sourceKind) implements Change { }

    /**
     * NEKCalendarWrapper. {@code title == null} is the minimal default-calendar wrapper;
     * otherwise the full {@code NEKPBCalendarAttributes} message is present, where field 20
     * ({@code calendarType} here) is {@code int32 _displayOrder}.
     */
    record CalendarChange(UUID calendarId, String title, String symbolicColor, String colorHex,
                          int calendarType, boolean defaultCalendar, boolean taskList) implements Change { }

    /**
     * NEKPBICSWrapper carrying a compressed ICS document. Field 11 ({@code hasField11}) is
     * {@code fixed64 _displayOrder}, field 13 ({@code revision}) is {@code uint32 _nekChangeType}
     * (1=Add, 2=Update, 4=Delete), and field 14 is {@code uint32 _nekStoreType} (0=Event, 1=Reminder).
     */
    record EventChange(UUID calendarId, UUID eventId, double startCocoaSeconds,
                       byte[] compressedIcs, boolean update, int revision, boolean hasField11) implements Change { }

    /** NEKDeletionWrapper for an event identified by calendar UUID + event UUID. */
    record DeletionChange(UUID calendarId, UUID eventId) implements Change { }

    /**
     * One decoded change plus outer field 20 ({@code NEKPBProtoBuffMessage._packetNumber}:
     * fixed32 with a monotonic counter in bits 0..30 and bit 31 set by the native serializer).
     */
    record Message(Change change, long trailer) { }

    private NativeEventKitSyncCodec() { }

    static Message source(UUID persistentId, String title, long trailer) {
        return source(persistentId, title, 0, trailer);
    }

    static Message source(UUID persistentId, String title, int sourceKind, long trailer) {
        if (sourceKind != 0 && sourceKind != 5) throw invalid();
        return new Message(new SourceChange(requireUuid(persistentId), requireText(title, MAX_TEXT_BYTES), sourceKind),
                trailer(trailer));
    }

    static Message calendar(UUID calendarId, String title, String symbolicColor, String colorHex, long trailer) {
        return calendar(calendarId, title, symbolicColor, colorHex, 3, false, false, trailer);
    }

    static Message calendar(UUID calendarId, String title, String symbolicColor, String colorHex,
                            int calendarType, boolean defaultCalendar, boolean taskList, long trailer) {
        return new Message(new CalendarChange(requireUuid(calendarId), requireText(title, MAX_TEXT_BYTES),
                symbolicColor == null ? null : requireText(symbolicColor, 64),
                requireText(colorHex, 32), calendarType, defaultCalendar, taskList), trailer(trailer));
    }

    static Message minimalCalendar(UUID calendarId, long trailer) {
        return new Message(new CalendarChange(requireUuid(calendarId), null, null, null, 0, true, false), trailer(trailer));
    }

    static Message eventInsert(UUID calendarId, UUID eventId, double startCocoaSeconds, byte[] icsUtf8, long trailer) {
        return eventInsert(calendarId, eventId, startCocoaSeconds, icsUtf8, true, trailer);
    }

    static Message eventInsert(UUID calendarId, UUID eventId, double startCocoaSeconds, byte[] icsUtf8,
                               boolean hasField11, long trailer) {
        return new Message(new EventChange(requireUuid(calendarId), requireUuid(eventId),
                requireStart(startCocoaSeconds), EventKitIcsCodec.encodeUncompressed(icsUtf8), false, 1, hasField11),
                trailer(trailer));
    }

    static Message eventUpdate(UUID calendarId, UUID eventId, double startCocoaSeconds, byte[] icsUtf8, long trailer) {
        return new Message(new EventChange(requireUuid(calendarId), requireUuid(eventId),
                requireStart(startCocoaSeconds), EventKitIcsCodec.encodeUncompressed(icsUtf8), true, 2, true),
                trailer(trailer));
    }

    static Message eventDelete(UUID calendarId, UUID eventId, long trailer) {
        return new Message(new DeletionChange(requireUuid(calendarId), requireUuid(eventId)), trailer(trailer));
    }

    static byte[] encode(Message message) {
        if (message == null || message.change() == null) throw invalid();
        Change change = message.change();
        try (var out = new WipeableByteArrayOutputStream()) {
            if (change instanceof SourceChange source) {
                writeWipeableBytes(out, 1, sourceBody(source));
            } else if (change instanceof CalendarChange calendar) {
                writeWipeableBytes(out, 2, calendarBody(calendar));
            } else if (change instanceof EventChange event) {
                writeWipeableBytes(out, 3, eventBody(event));
            } else if (change instanceof DeletionChange deletion) {
                writeWipeableBytes(out, 4, deletionBody(deletion));
            } else {
                throw invalid();
            }
            if (message.trailer() != NO_TRAILER) writeFixed32(out, 20, trailer(message.trailer()));
            byte[] result = out.toByteArray();
            if (result.length > MAX_CHANGE_BYTES) {
                Arrays.fill(result, (byte) 0);
                throw invalid();
            }
            return result;
        }
    }

    static Message parse(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_CHANGE_BYTES) throw invalid();
        ProtoReader reader = new ProtoReader(payload);
        Change change = null;
        long trailer = NO_TRAILER;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 20) {
                    require(wire == 5);
                    if (trailer != NO_TRAILER) throw invalid();
                    trailer = reader.fixed32();
                } else if (field >= 1 && field <= 4) {
                    require(wire == 2);
                    if (change != null) throw invalid();
                    byte[] body = reader.bytes();
                    try {
                        change = switch (field) {
                            case 1 -> parseSource(body);
                            case 2 -> parseCalendar(body);
                            case 3 -> parseEvent(body);
                            case 4 -> parseDeletion(body);
                            default -> throw invalid();
                        };
                    } finally {
                        Arrays.fill(body, (byte) 0);
                    }
                } else {
                    throw invalid();
                }
            }
            if (change == null) throw invalid();
            Message message = new Message(change, trailer);
            ok = true;
            return message;
        } finally {
            if (!ok && change instanceof EventChange ec && ec.compressedIcs() != null) {
                Arrays.fill(ec.compressedIcs(), (byte) 0);
            }
        }
    }

    // --- Source wrapper ---

    private static byte[] sourceBody(SourceChange source) {
        UUID id = requireUuid(source.persistentId());
        String title = requireText(source.title(), MAX_TEXT_BYTES);
        int flag14, flag15, flag16, flag20, flag21;
        if (source.sourceKind() == 0) {
            flag14 = 1; flag15 = 1; flag16 = 1; flag20 = 1; flag21 = 0;
        } else if (source.sourceKind() == 5) {
            flag14 = 0; flag15 = 0; flag16 = 0; flag20 = 0; flag21 = 1;
        } else {
            throw invalid();
        }
        try (var attributes = new WipeableByteArrayOutputStream();
             var inner = new WipeableByteArrayOutputStream()) {
            writeWipeableBytes(attributes, 1, utf8(title));
            writeVarint(attributes, 3, source.sourceKind());
            writeVarint(attributes, 4, 1);
            writeVarint(attributes, 5, 0);
            writeVarint(attributes, 6, 1);
            writeWipeableBytes(attributes, 12, uuidBytes(id));
            writeVarint(attributes, 13, 0);
            writeVarint(attributes, 14, flag14);
            writeVarint(attributes, 15, flag15);
            writeVarint(attributes, 16, flag16);
            writeVarint(attributes, 17, 0);
            writeVarint(attributes, 18, 0);
            writeVarint(attributes, 19, 0);
            writeVarint(attributes, 20, flag20);
            writeVarint(attributes, 21, flag21);
            writeWipeableBytes(inner, 1, attributes.toByteArray());
            writeVarint(inner, 2, 1);
            writeVarint(inner, 3, 0);
            return inner.toByteArray();
        }
    }

    private static SourceChange parseSource(byte[] body) {
        ProtoReader reader = new ProtoReader(body);
        byte[] attributes = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 1) {
                    require(wire == 2);
                    if (attributes != null) throw invalid();
                    attributes = reader.bytes();
                } else if (field == 2 || field == 3) {
                    require(wire == 0);
                    reader.varint();
                } else {
                    throw invalid();
                }
            }
            if (attributes == null) throw invalid();
            ProtoReader ar = new ProtoReader(attributes);
            UUID id = null;
            String title = null;
            Integer kind = null;
            while (ar.hasNext()) {
                int tag = ar.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 1) {
                    require(wire == 2);
                    if (title != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        title = readText(raw, MAX_TEXT_BYTES);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 3) {
                    require(wire == 0);
                    if (kind != null) throw invalid();
                    kind = checkedInt(ar.varint(), 0x7fff_ffff);
                } else if (field == 12) {
                    require(wire == 2);
                    if (id != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        id = readUuid(raw);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field >= 4 && field <= 21) {
                    require(wire == 0);
                    ar.varint();
                } else {
                    throw invalid();
                }
            }
            if (id == null || title == null || kind == null || (kind != 0 && kind != 5)) throw invalid();
            return new SourceChange(id, title, kind);
        } finally {
            if (attributes != null) Arrays.fill(attributes, (byte) 0);
        }
    }

    // --- Calendar wrapper ---

    private static byte[] calendarBody(CalendarChange calendar) {
        UUID id = requireUuid(calendar.calendarId());
        try (var inner = new WipeableByteArrayOutputStream();
             var sourceRef = new WipeableByteArrayOutputStream()) {
            writeVarint(sourceRef, 2, 1);
            writeWipeableBytes(inner, 1, sourceRef.toByteArray());
            writeWipeableBytes(inner, 2, uuidBytes(id));
            boolean full = calendar.title() != null;
            if (full) {
                String title = requireText(calendar.title(), MAX_TEXT_BYTES);
                String symbolic = calendar.symbolicColor() == null ? null : requireText(calendar.symbolicColor(), 64);
                String hex = requireText(calendar.colorHex(), 32);
                if (calendar.calendarType() < 0 || calendar.calendarType() > 0xffff) throw invalid();
                try (var attributes = new WipeableByteArrayOutputStream()) {
                    writeWipeableBytes(attributes, 1, uuidBytes(id));
                    writeWipeableBytes(attributes, 2, utf8(title));
                    for (int field = 3; field <= 15; field++) writeVarint(attributes, field, 0);
                    if (symbolic != null) writeWipeableBytes(attributes, 18, utf8(symbolic));
                    writeWipeableBytes(attributes, 19, utf8(hex));
                    writeVarint(attributes, 20, calendar.calendarType());
                    writeVarint(attributes, 21, 0);
                    writeVarint(attributes, 24, 0);
                    writeVarint(attributes, 26, 0);
                    writeVarint(attributes, 27, 0);
                    writeVarint(attributes, 28, 0);
                    writeVarint(attributes, 34, calendar.taskList() ? 2 : 1);
                    writeVarint(attributes, 35, 0);
                    writeVarint(attributes, 36, 0);
                    writeWipeableBytes(inner, 3, attributes.toByteArray());
                }
            } else if (calendar.symbolicColor() != null || calendar.colorHex() != null || calendar.calendarType() != 0
                    || calendar.taskList() || !calendar.defaultCalendar()) {
                throw invalid();
            }
            writeVarint(inner, 4, 0);
            // Captured full event calendar: field5=1, field7=1, field8=0. Other calendars:
            // field5=0, field7=1. Default pointer wrapper: field5=1, field7=0. Task lists: field8=1.
            writeVarint(inner, 5, calendar.defaultCalendar() ? 1 : 0);
            writeVarint(inner, 7, full ? 1 : 0);
            writeVarint(inner, 8, calendar.taskList() ? 1 : 0);
            return inner.toByteArray();
        }
    }

    private static CalendarChange parseCalendar(byte[] body) {
        ProtoReader reader = new ProtoReader(body);
        UUID id = null;
        byte[] attributes = null;
        boolean defaultCalendar = false, taskList = false;
        Boolean fullFlag = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 1) {
                    require(wire == 2);
                    byte[] sourceRef = reader.bytes();
                    try {
                        if (sourceRef.length == 0 || sourceRef.length > 64) throw invalid();
                    } finally {
                        Arrays.fill(sourceRef, (byte) 0);
                    }
                } else if (field == 2) {
                    require(wire == 2);
                    if (id != null) throw invalid();
                    byte[] raw = reader.bytes();
                    try {
                        id = readUuid(raw);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 3) {
                    require(wire == 2);
                    if (attributes != null) throw invalid();
                    attributes = reader.bytes();
                } else if (field == 5) {
                    require(wire == 0);
                    defaultCalendar = checkedInt(reader.varint(), 1) == 1;
                } else if (field == 7) {
                    require(wire == 0);
                    fullFlag = checkedInt(reader.varint(), 1) == 1;
                } else if (field == 8) {
                    require(wire == 0);
                    taskList = checkedInt(reader.varint(), 1) == 1;
                } else if (field == 4) {
                    require(wire == 0);
                    reader.varint();
                } else {
                    throw invalid();
                }
            }
            if (id == null) throw invalid();
            if (attributes == null) {
                if (fullFlag != null && fullFlag) throw invalid();
                return new CalendarChange(id, null, null, null, 0, defaultCalendar, taskList);
            }
            if (fullFlag != null && !fullFlag) throw invalid();
            ProtoReader ar = new ProtoReader(attributes);
            UUID attributeId = null;
            String title = null, symbolic = null, hex = null;
            int calendarType = 0;
            while (ar.hasNext()) {
                int tag = ar.tag(), field = tag >>> 3, wire = tag & 7;
                if (field == 1) {
                    require(wire == 2);
                    if (attributeId != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        attributeId = readUuid(raw);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 2) {
                    require(wire == 2);
                    if (title != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        title = readText(raw, MAX_TEXT_BYTES);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 18) {
                    require(wire == 2);
                    if (symbolic != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        symbolic = readText(raw, 64);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 19) {
                    require(wire == 2);
                    if (hex != null) throw invalid();
                    byte[] raw = ar.bytes();
                    try {
                        hex = readText(raw, 32);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                } else if (field == 20) {
                    require(wire == 0);
                    calendarType = checkedInt(ar.varint(), 0xffff);
                } else if (field == 16 || field == 17 || field == 22 || field == 23 || field == 25
                        || (field >= 29 && field <= 33)) {
                    require(wire == 2);
                    byte[] skipped = ar.bytes();
                    try {
                        if (skipped.length > MAX_TEXT_BYTES) throw invalid();
                    } finally {
                        Arrays.fill(skipped, (byte) 0);
                    }
                } else if ((field >= 3 && field <= 15) || field == 21 || field == 24
                        || (field >= 26 && field <= 28) || (field >= 34 && field <= 36)) {
                    require(wire == 0);
                    ar.varint();
                } else {
                    throw invalid();
                }
            }
            if (attributeId != null && !attributeId.equals(id)) throw invalid();
            if (title == null || hex == null) throw invalid();
            return new CalendarChange(id, title, symbolic, hex, calendarType, defaultCalendar, taskList);
        } finally {
            if (attributes != null) Arrays.fill(attributes, (byte) 0);
        }
    }

    // --- Event ICS wrapper ---

    private static byte[] eventBody(EventChange event) {
        UUID calendarId = requireUuid(event.calendarId());
        UUID eventId = requireUuid(event.eventId());
        double start = requireStart(event.startCocoaSeconds());
        if (event.revision() < 0 || event.revision() > 0x7fff_ffff) throw invalid();
        byte[] ics = event.compressedIcs();
        if (ics == null || ics.length < 12 || ics.length > MAX_ICS_BYTES) throw invalid();
        try (var inner = new WipeableByteArrayOutputStream();
             var calendarRef = new WipeableByteArrayOutputStream();
             var metadata = new WipeableByteArrayOutputStream()) {
            writeWipeableBytes(calendarRef, 1, uuidBytes(calendarId));
            writeVarint(calendarRef, 2, 0);
            writeWipeableBytes(inner, 2, calendarRef.toByteArray());
            writeVarint(inner, 3, 1);
            writeWipeableBytes(inner, 4, uuidBytes(eventId));
            writeVarint(metadata, 2, 0);
            writeVarint(metadata, 3, 2);
            for (int field = 4; field <= 9; field++) writeVarint(metadata, field, 0);
            writeVarint(metadata, 15, 0);
            writeVarint(metadata, 16, 0);
            writeFixed64(metadata, 17, Double.doubleToRawLongBits(start));
            writeWipeableBytes(inner, 5, metadata.toByteArray());
            writeWipeableBytes(inner, 6, uuidBytes(eventId));
            writeWipeableBytes(inner, 7, uuidBytes(calendarId));
            if (event.update()) {
                writeWipeableBytes(inner, 9, uuidBytes(eventId));
                writeWipeableBytes(inner, 10, uuidBytes(eventId));
            }
            if (event.hasField11()) writeFixed64(inner, 11, 0L);
            writeBytes(inner, 12, ics);
            writeVarint(inner, 13, event.revision());
            writeVarint(inner, 14, 0);
            return inner.toByteArray();
        }
    }

    private static EventChange parseEvent(byte[] body) {
        ProtoReader reader = new ProtoReader(body);
        UUID calendarId = null, eventId = null, field6Id = null, field7Id = null;
        byte[] metadata = null, ics = null;
        boolean update = false;
        boolean hasField9 = false, hasField10 = false, hasField11 = false;
        int revision = -1;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
                switch (field) {
                    case 2 -> {
                        require(wire == 2);
                        if (calendarId != null) throw invalid();
                        byte[] raw = reader.bytes();
                        try {
                            calendarId = parseCalendarReference(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                    }
                    case 3 -> {
                        require(wire == 0);
                        reader.varint();
                    }
                    case 4 -> {
                        require(wire == 2);
                        if (eventId != null) throw invalid();
                        byte[] raw = reader.bytes();
                        try {
                            eventId = readUuid(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                    }
                    case 5 -> {
                        require(wire == 2);
                        if (metadata != null) throw invalid();
                        metadata = reader.bytes();
                    }
                    case 6 -> {
                        require(wire == 2);
                        byte[] raw = reader.bytes();
                        try {
                            field6Id = readUuid(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                    }
                    case 7 -> {
                        require(wire == 2);
                        byte[] raw = reader.bytes();
                        try {
                            field7Id = readUuid(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                    }
                    case 9 -> {
                        require(wire == 2);
                        byte[] raw = reader.bytes();
                        try {
                            readUuid(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                        hasField9 = true;
                    }
                    case 10 -> {
                        require(wire == 2);
                        byte[] raw = reader.bytes();
                        try {
                            readUuid(raw);
                        } finally {
                            Arrays.fill(raw, (byte) 0);
                        }
                        hasField10 = true;
                    }
                    case 11 -> {
                        require(wire == 1);
                        reader.fixed64();
                        hasField11 = true;
                    }
                    case 12 -> {
                        require(wire == 2);
                        if (ics != null) throw invalid();
                        ics = reader.bytes();
                        if (ics.length < 12 || ics.length > MAX_ICS_BYTES) throw invalid();
                    }
                    case 13 -> {
                        require(wire == 0);
                        revision = checkedInt(reader.varint(), 0x7fff_ffff);
                    }
                    case 14 -> {
                        require(wire == 0);
                        reader.varint();
                    }
                    default -> throw invalid();
                }
            }
            if (calendarId == null || eventId == null || metadata == null || ics == null || revision < 0) throw invalid();
            if (!eventId.equals(field6Id) || !calendarId.equals(field7Id)) throw invalid();
            if (hasField9 != hasField10) throw invalid();
            update = hasField9;
            double start = parseEventMetadata(metadata);
            EventChange parsed = new EventChange(calendarId, eventId, start, ics, update, revision, hasField11);
            ok = true;
            return parsed;
        } finally {
            if (metadata != null) Arrays.fill(metadata, (byte) 0);
            if (!ok && ics != null) Arrays.fill(ics, (byte) 0);
        }
    }

    private static UUID parseCalendarReference(byte[] bytes) {
        ProtoReader reader = new ProtoReader(bytes);
        UUID id = null;
        while (reader.hasNext()) {
            int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
            if (field == 1) {
                require(wire == 2);
                if (id != null) throw invalid();
                byte[] raw = reader.bytes();
                try {
                    id = readUuid(raw);
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            } else if (field == 2) {
                require(wire == 0);
                reader.varint();
            } else {
                throw invalid();
            }
        }
        if (id == null) throw invalid();
        return id;
    }

    private static double parseEventMetadata(byte[] metadata) {
        ProtoReader reader = new ProtoReader(metadata);
        Double start = null;
        while (reader.hasNext()) {
            int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
            if (field == 17) {
                require(wire == 1);
                if (start != null) throw invalid();
                start = Double.longBitsToDouble(reader.fixed64());
            } else if (field >= 1 && field <= 16) {
                require(wire == 0);
                reader.varint();
            } else {
                throw invalid();
            }
        }
        if (start == null) throw invalid();
        return requireStart(start);
    }

    // --- Deletion wrapper ---

    private static byte[] deletionBody(DeletionChange deletion) {
        UUID calendarId = requireUuid(deletion.calendarId());
        UUID eventId = requireUuid(deletion.eventId());
        try (var inner = new WipeableByteArrayOutputStream()) {
            writeWipeableBytes(inner, 1, uuidBytes(eventId));
            writeVarint(inner, 2, 4);
            writeWipeableBytes(inner, 3, uuidBytes(calendarId));
            writeVarint(inner, 4, 4);
            writeVarint(inner, 5, 0);
            return inner.toByteArray();
        }
    }

    private static DeletionChange parseDeletion(byte[] body) {
        ProtoReader reader = new ProtoReader(body);
        UUID eventId = null, calendarId = null;
        while (reader.hasNext()) {
            int tag = reader.tag(), field = tag >>> 3, wire = tag & 7;
            if (field == 1) {
                require(wire == 2);
                if (eventId != null) throw invalid();
                byte[] raw = reader.bytes();
                try {
                    eventId = readUuid(raw);
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            } else if (field == 3) {
                require(wire == 2);
                if (calendarId != null) throw invalid();
                byte[] raw = reader.bytes();
                try {
                    calendarId = readUuid(raw);
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            } else if (field == 2 || field == 4 || field == 5) {
                require(wire == 0);
                reader.varint();
            } else {
                throw invalid();
            }
        }
        if (eventId == null || calendarId == null) throw invalid();
        return new DeletionChange(calendarId, eventId);
    }

    // --- Low-level writer/reader ---

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] value) {
        ClockFaceSyncHeaderCodec.field(out, field, value);
    }

    private static void writeWipeableBytes(ByteArrayOutputStream out, int field, byte[] value) {
        try {
            ClockFaceSyncHeaderCodec.field(out, field, value);
        } finally {
            if (value != null) Arrays.fill(value, (byte) 0);
        }
    }

    private static void writeVarint(ByteArrayOutputStream out, int field, long value) {
        ClockFaceSyncHeaderCodec.integer(out, field, value);
    }

    private static void writeFixed32(ByteArrayOutputStream out, int field, long value) {
        rawVarint(out, (field << 3) | 5);
        for (int i = 0; i < 4; i++) out.write((int) (value >>> (8 * i)) & 255);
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

    private static byte[] uuidBytes(UUID id) {
        return requireUuid(id).toString().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] utf8(String value) {
        return requireText(value, MAX_TEXT_BYTES).getBytes(StandardCharsets.UTF_8);
    }

    private static UUID requireUuid(UUID id) {
        if (id == null) throw invalid();
        return id;
    }

    private static UUID readUuid(byte[] bytes) {
        if (bytes == null || bytes.length != 36) throw invalid();
        String text = new String(bytes, StandardCharsets.US_ASCII);
        if (text.length() != 36) throw invalid();
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static String requireText(String value, int maxBytes) {
        if (value == null || value.isEmpty() || value.indexOf('\0') >= 0) throw invalid();
        if (EventKitCalendarCommand.utf8Length(value) > maxBytes) throw invalid();
        return value;
    }

    private static String readText(byte[] bytes, int maxBytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > maxBytes) throw invalid();
        String value = new String(bytes, StandardCharsets.UTF_8);
        byte[] roundTrip = value.getBytes(StandardCharsets.UTF_8);
        try {
            if (!Arrays.equals(bytes, roundTrip) || value.indexOf('\0') >= 0) throw invalid();
        } finally {
            Arrays.fill(roundTrip, (byte) 0);
        }
        return value;
    }

    private static double requireStart(double value) {
        if (!Double.isFinite(value) || value <= 0) throw invalid();
        return value;
    }

    private static long trailer(long value) {
        if (value < NO_TRAILER || value > MAX_TRAILER) throw invalid();
        return value;
    }

    private static int checkedInt(long value, int max) {
        if (value < 0 || value > max) throw invalid();
        return (int) value;
    }

    private static void require(boolean condition) {
        if (!condition) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid EventKit sync change payload");
    }

    private static final class ProtoReader {
        private final byte[] bytes;
        private int offset;

        ProtoReader(byte[] bytes) {
            if (bytes == null) throw invalid();
            this.bytes = bytes;
        }

        boolean hasNext() {
            return offset < bytes.length;
        }

        int tag() {
            long value = varint();
            if (value < 8 || value > 0xffff_ffffL || (value >>> 3) > 0x1fff_ffffL) throw invalid();
            return (int) value;
        }

        long varint() {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (offset >= bytes.length) throw invalid();
                int next = bytes[offset++] & 0xff;
                if (shift == 63 && next > 1) throw invalid();
                value |= (long) (next & 127) << shift;
                if ((next & 128) == 0) return value;
            }
            throw invalid();
        }

        byte[] bytes() {
            long length = varint();
            if (length < 0 || length > bytes.length - offset) throw invalid();
            byte[] value = Arrays.copyOfRange(bytes, offset, offset + (int) length);
            offset += (int) length;
            return value;
        }

        long fixed32() {
            if (bytes.length - offset < 4) throw invalid();
            long value = 0;
            for (int i = 0; i < 4; i++) value |= (long) (bytes[offset++] & 255) << (8 * i);
            return value;
        }

        long fixed64() {
            if (bytes.length - offset < 8) throw invalid();
            long value = 0;
            for (int i = 0; i < 8; i++) value |= (long) (bytes[offset++] & 255) << (8 * i);
            return value;
        }
    }
}
