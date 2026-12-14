package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Watch 21S71 ABSPBSyncObject/ABSPBContactWrapper vCard representation. */
final class NativeAddressBookSyncCodec {
    static final String TOPIC = "com.apple.private.alloy.addressbooksync";
    static final int MAX_VCARD_BYTES = 256 * 1024;
    static final int MAX_BATCH_BYTES = 96 * 1024;
    static final int MAX_PHOTO_JPEG_BYTES = 16 * 1024;
    static final int MAX_VCARD_WITH_PHOTO_BYTES = 64 * 1024;
    static final String COMMAND = "CONTACTS_SYNC_V1:";

    private NativeAddressBookSyncCodec() { }

    /** CompanionSync V2 delta session, with native absolute expiry and vCard defaults. */
    static byte[] start(byte[] header, String session) {
        var value = ClockFaceSyncHeaderCodec.decode(header);
        if (session == null || !session.matches("P[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}")) throw invalid();
        byte[] body = new PhoneSyncProtobuf().data(1, header).number(2, 0).text(3, session)
                .number(4, 0).number(5, 0).bytes();
        byte[] result = ByteBuffer.allocate(3 + body.length + 9).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 102).put((byte) 0).put(body).put((byte) 0x31)
                .putDouble(value.timestamp() + 1800).array();
        Arrays.fill(body, (byte) 0);
        validateRequest(result);
        return result;
    }

    static void validateRequest(byte[] packet) {
        if (packet == null || packet.length > MAX_BATCH_BYTES) throw invalid();
        try (var frame = ClockFaceSyncFrame.parse(packet)) {
            var header = ClockFaceSyncHeaderCodec.decode(frame.header);
            if (header.version() != 2 || header.sequence() < 1
                    || !Long.valueOf(1).equals(header.clocks().get(header.peer()))
                    || !frame.sessionText().matches("P[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}")
                    || frame.resetSync || frame.rollback || frame.endHasError) throw invalid();
            if (frame.messageId == 103) {
                if (frame.batchIndex < 0 || frame.changes.isEmpty() || frame.changes.size() > 8) throw invalid();
                for (byte[] change : frame.changes) validateChange(change);
            }
        }
    }

    static byte[] upsert(UUID identifier, byte[] vcard, int sequence, long modifiedAtMs, boolean existing) {
        if (modifiedAtMs < 0) throw invalid();
        byte[] object = contact(identifier, vcard, sequence,
                (modifiedAtMs - ClockFaceSyncHeaderCodec.APPLE_EPOCH_MS) / 1000.0);
        try { return new PhoneSyncProtobuf().number(1, existing ? 1 : 0).text(2, identifier.toString())
                .number(3, Math.max(1, modifiedAtMs)).data(4, object).bytes(); }
        finally { Arrays.fill(object, (byte) 0); }
    }

    static byte[] delete(UUID identifier, long revision) {
        if (identifier == null || revision < 1) throw invalid();
        byte[] wrapper = new PhoneSyncProtobuf().text(1, identifier.toString()).bytes();
        byte[] object = new PhoneSyncProtobuf().data(2, wrapper).bytes();
        try { return new PhoneSyncProtobuf().number(1, 2).text(2, identifier.toString())
                .number(3, revision).data(4, object).bytes(); }
        finally { Arrays.fill(wrapper, (byte) 0); Arrays.fill(object, (byte) 0); }
    }

    static byte[] batch(byte[] header, String session, int index, java.util.List<byte[]> changes) {
        if (index < 0 || changes == null || changes.isEmpty() || changes.size() > 8) throw invalid();
        var body = new PhoneSyncProtobuf().data(1, header).text(2, session).number(3, index);
        int length = header.length + session.length() + 64;
        for (byte[] change : changes) {
            if (change == null || (length += change.length + 8) > MAX_BATCH_BYTES) throw invalid();
            validateChange(change); body.data(4, change);
        }
        byte[] bytes = body.bytes();
        try {
            byte[] result = ByteBuffer.allocate(bytes.length + 3).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort((short) 103).put((byte) 0).put(bytes).array();
            validateRequest(result); return result;
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    static String command(byte[] request) {
        validateRequest(request);
        return COMMAND + java.util.Base64.getEncoder().encodeToString(request);
    }

    static byte[] commandPayload(String command) {
        if (command == null || !command.startsWith(COMMAND)
                || command.length() > COMMAND.length() + (MAX_BATCH_BYTES + 2) / 3 * 4) throw invalid();
        byte[] bytes = java.util.Base64.getDecoder().decode(command.substring(COMMAND.length()));
        try { validateRequest(bytes); return bytes; }
        catch (RuntimeException failure) { Arrays.fill(bytes, (byte) 0); throw failure; }
    }

    private static void validateChange(byte[] bytes) {
        var fields = PhoneSyncProtobuf.fields(bytes);
        java.util.Map<Integer, java.util.List<Object>> object = null, wrapper = null;
        try {
            long type = PhoneSyncProtobuf.number(fields, 1);
            UUID id = UUID.fromString(new String(PhoneSyncProtobuf.data(fields, 2), StandardCharsets.UTF_8));
            if (type < 0 || type > 2 || PhoneSyncProtobuf.number(fields, 3) < 1) throw invalid();
            object = PhoneSyncProtobuf.fields(PhoneSyncProtobuf.data(fields, 4));
            wrapper = PhoneSyncProtobuf.fields(PhoneSyncProtobuf.data(object, type == 2 ? 2 : 1));
            UUID guid = UUID.fromString(new String(PhoneSyncProtobuf.data(wrapper, type == 2 ? 1 : 4), StandardCharsets.UTF_8));
            if (!id.equals(guid)) throw invalid();
            if (type != 2) {
                byte[] vcard = PhoneSyncProtobuf.data(wrapper, 3);
                if (vcard.length == 0 || vcard.length > MAX_VCARD_BYTES) throw invalid();
            }
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
            IdsMessageProtectionIdentity.wipeValues(object);
            IdsMessageProtectionIdentity.wipeValues(wrapper);
        }
    }

    static UUID contactIdentifier(String lookupKey) {
        if (lookupKey == null || lookupKey.isEmpty() || lookupKey.length() > 4096) throw invalid();
        byte[] input = ("dev.applewatchandroid.bridge/contact/" + lookupKey).getBytes(StandardCharsets.UTF_8);
        try { return UUID.nameUUIDFromBytes(input); }
        finally { Arrays.fill(input, (byte) 0); }
    }

    /** Returns one contact change object, not a reset or full-store replacement. */
    static byte[] contact(UUID identifier, byte[] vcard, int sequence, double modifiedCocoaSeconds) {
        if (identifier == null || vcard == null || vcard.length == 0 || vcard.length > MAX_VCARD_BYTES
                || sequence < 0 || !Double.isFinite(modifiedCocoaSeconds)) throw invalid();
        byte[] wrapper = new PhoneSyncProtobuf().data(3, vcard).text(4, identifier.toString()).bytes();
        byte[] datedWrapper = ByteBuffer.allocate(wrapper.length + 9).order(ByteOrder.LITTLE_ENDIAN)
                .put(wrapper).put((byte) 0x31).putDouble(modifiedCocoaSeconds).array();
        try {
            return new PhoneSyncProtobuf().data(1, datedWrapper).number(5, sequence).bytes();
        } finally { Arrays.fill(wrapper, (byte) 0); Arrays.fill(datedWrapper, (byte) 0); }
    }

    /**
     * Injects a bounded JPEG contact photo into a vCard 2.1 or 3.0 payload right before the final
     * {@code END:VCARD}, RFC-folded at 75 characters. Fails open (returns {@code vcard} unchanged)
     * when inputs are missing, invalid, non-JPEG, already have a photo, or would exceed 64 KB.
     */
    static byte[] injectJpegPhoto(byte[] vcard, byte[] jpeg) {
        if (vcard == null || vcard.length == 0 || vcard.length > MAX_VCARD_WITH_PHOTO_BYTES
                || jpeg == null || jpeg.length < 2 || jpeg.length > MAX_PHOTO_JPEG_BYTES
                || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
            return vcard;
        }
        boolean hasCrlf = false;
        boolean v3 = false;
        boolean v21 = false;
        int lastEndOffset = -1;
        int lineStart = 0;
        while (lineStart < vcard.length) {
            int lineEnd = lineStart;
            while (lineEnd < vcard.length && vcard[lineEnd] != '\n') lineEnd++;
            int contentEnd = lineEnd;
            if (contentEnd > lineStart && vcard[contentEnd - 1] == '\r') {
                hasCrlf = true;
                contentEnd--;
            }
            int trimmedEnd = contentEnd;
            while (trimmedEnd > lineStart && (vcard[trimmedEnd - 1] == ' ' || vcard[trimmedEnd - 1] == '\t')) {
                trimmedEnd--;
            }
            if (asciiEqualsIgnoreCase(vcard, lineStart, trimmedEnd, "VERSION:3.0")) {
                v3 = true;
            } else if (asciiEqualsIgnoreCase(vcard, lineStart, trimmedEnd, "VERSION:2.1")) {
                v21 = true;
            } else if (asciiStartsWithIgnoreCase(vcard, lineStart, contentEnd, "PHOTO:")
                    || asciiStartsWithIgnoreCase(vcard, lineStart, contentEnd, "PHOTO;")) {
                return vcard;
            } else if (asciiEqualsIgnoreCase(vcard, lineStart, trimmedEnd, "END:VCARD")) {
                lastEndOffset = lineStart;
            }
            lineStart = lineEnd < vcard.length ? lineEnd + 1 : vcard.length;
        }
        if (lastEndOffset < 0 || (!v3 && !v21)) {
            return vcard;
        }
        byte[] header = (v3 ? "PHOTO;ENCODING=b;TYPE=JPEG:" : "PHOTO;ENCODING=BASE64;JPEG:")
                .getBytes(StandardCharsets.US_ASCII);
        byte[] sep = (hasCrlf ? "\r\n" : "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] b64 = java.util.Base64.getEncoder().encode(jpeg);
        try {
            int firstTake = Math.min(b64.length, 75 - header.length);
            int remaining = b64.length - firstTake;
            int contLines = (remaining + 73) / 74;
            int prefixBreak = (lastEndOffset > 0 && vcard[lastEndOffset - 1] != '\n') ? sep.length : 0;
            int photoLen = prefixBreak + header.length + firstTake + remaining + contLines * (sep.length + 1) + sep.length;
            if (vcard.length + photoLen > MAX_VCARD_WITH_PHOTO_BYTES) {
                return vcard;
            }
            byte[] out = new byte[vcard.length + photoLen];
            int pos = 0;
            System.arraycopy(vcard, 0, out, pos, lastEndOffset);
            pos += lastEndOffset;
            if (prefixBreak > 0) {
                System.arraycopy(sep, 0, out, pos, sep.length);
                pos += sep.length;
            }
            System.arraycopy(header, 0, out, pos, header.length);
            pos += header.length;
            System.arraycopy(b64, 0, out, pos, firstTake);
            pos += firstTake;
            int b64Pos = firstTake;
            while (b64Pos < b64.length) {
                System.arraycopy(sep, 0, out, pos, sep.length);
                pos += sep.length;
                out[pos++] = ' ';
                int chunk = Math.min(74, b64.length - b64Pos);
                System.arraycopy(b64, b64Pos, out, pos, chunk);
                pos += chunk;
                b64Pos += chunk;
            }
            System.arraycopy(sep, 0, out, pos, sep.length);
            pos += sep.length;
            System.arraycopy(vcard, lastEndOffset, out, pos, vcard.length - lastEndOffset);
            return out;
        } finally {
            Arrays.fill(b64, (byte) 0);
        }
    }

    private static boolean asciiEqualsIgnoreCase(byte[] data, int start, int end, String literal) {
        int len = literal.length();
        if (end - start != len) return false;
        for (int i = 0; i < len; i++) {
            int b = data[start + i] & 0xFF;
            char expected = literal.charAt(i);
            if (b >= 'a' && b <= 'z') b -= 32;
            char upper = (expected >= 'a' && expected <= 'z') ? (char) (expected - 32) : expected;
            if (b != upper) return false;
        }
        return true;
    }

    private static boolean asciiStartsWithIgnoreCase(byte[] data, int start, int end, String prefix) {
        int len = prefix.length();
        if (end - start < len) return false;
        return asciiEqualsIgnoreCase(data, start, start + len, prefix);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Android contact sync record");
    }
}
