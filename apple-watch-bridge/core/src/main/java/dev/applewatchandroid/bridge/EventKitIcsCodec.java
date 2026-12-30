package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * ICS payload framing used inside {@code NEKPBICSWrapper.field12}.
 *
 * <p>Native EventKitSync produces an Apple LZFSE/LZVN stream ({@code bvxn ... bvx$}).
 * The container also accepts a raw uncompressed LZFSE block ({@code bvx- + LE32 + bytes + bvx$}),
 * which avoids needing a compressor on Android while remaining decodable by the same native
 * {@code libcompression} path.</p>
 */
final class EventKitIcsCodec {
    static final int MAX_ICS_BYTES = 4 * 1024 * 1024;
    private static final byte[] UNCOMPRESSED_MAGIC = {'b', 'v', 'x', '-'};
    private static final byte[] END_MAGIC = {'b', 'v', 'x', '$'};

    private EventKitIcsCodec() { }

    static byte[] encodeUncompressed(byte[] ics) {
        if (ics == null || ics.length < 2 || ics.length > MAX_ICS_BYTES || !looksLikeCalendar(ics)) throw invalid();
        return ByteBuffer.allocate(ics.length + 12).order(ByteOrder.LITTLE_ENDIAN)
                .put(UNCOMPRESSED_MAGIC).putInt(ics.length).put(ics).put(END_MAGIC).array();
    }

    /** Decodes only the uncompressed block form emitted by {@link #encodeUncompressed(byte[])}. */
    static byte[] decodeUncompressed(byte[] block) {
        if (block == null || block.length < 12 || block.length > MAX_ICS_BYTES + 12) throw invalid();
        if (!startsWith(block, UNCOMPRESSED_MAGIC) || !endsWith(block, END_MAGIC)) throw invalid();
        long length = Integer.toUnsignedLong(ByteBuffer.wrap(block, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        if (length < 2 || length > MAX_ICS_BYTES || length + 12 != block.length) throw invalid();
        byte[] ics = Arrays.copyOfRange(block, 8, 8 + (int) length);
        if (!looksLikeCalendar(ics)) {
            Arrays.fill(ics, (byte) 0);
            throw invalid();
        }
        return ics;
    }

    static boolean isCompressedLzvn(byte[] block) {
        return block != null && block.length >= 12
                && block[0] == 'b' && block[1] == 'v' && block[2] == 'x' && block[3] == 'n';
    }

    static boolean isUncompressed(byte[] block) {
        return startsWith(block, UNCOMPRESSED_MAGIC) && endsWith(block, END_MAGIC);
    }

    private static boolean looksLikeCalendar(byte[] ics) {
        return startsWith(ics, "BEGIN:VCALENDAR".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static boolean startsWith(byte[] value, byte[] prefix) {
        if (value == null || value.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (value[i] != prefix[i]) return false;
        return true;
    }

    private static boolean endsWith(byte[] value, byte[] suffix) {
        if (value == null || value.length < suffix.length) return false;
        int start = value.length - suffix.length;
        for (int i = 0; i < suffix.length; i++) if (value[start + i] != suffix[i]) return false;
        return true;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid EventKit ICS payload");
    }
}
