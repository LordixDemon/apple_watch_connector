package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** iOS 17 NMMessage/NMReply service-request failure; never supplies Maps or Weather data. */
final class NativeMapsCompanionCodec {
    static final String TOPIC = "com.apple.private.alloy.maps.proxy";
    static final int SERVICE_REQUEST = 502;
    private static final int MAX_BYTES = 128 * 1024;

    private NativeMapsCompanionCodec() { }

    static int requestType(byte[] payload) {
        if (payload == null || payload.length > MAX_BYTES) throw malformed();
        ByteBuffer input = ByteBuffer.wrap(payload);
        Integer type = null;
        int fields = 0;
        while (input.hasRemaining()) {
            long tag = varint(input);
            if (++fields > 128 || tag < 8 || tag > 0xffff_ffffL) throw malformed();
            if (tag >>> 3 == 1) {
                if (tag != 8 || type != null) throw malformed();
                long value = varint(input);
                if (value < 0 || value > Integer.MAX_VALUE) throw malformed();
                type = (int) value;
            } else {
                long length;
                switch ((int) tag & 7) {
                    case 0 -> { varint(input); continue; }
                    case 1 -> length = 8;
                    case 2 -> length = varint(input);
                    case 5 -> length = 4;
                    default -> throw malformed();
                }
                if (length < 0 || length > input.remaining()) throw malformed();
                input.position(input.position() + (int) length);
            }
        }
        if (type == null) throw malformed();
        return type;
    }

    static byte[] networkUnavailableReply(UUID sender) {
        // NMArgument._nm_initWithErrorValue:tag: archives NSError under "d".
        // Native NMCServer's service callback uses argument tag 3 for errors.
        // 21S71 geod's GEOCompanionPlaceDataRequester only falls back from
        // a companion operation for GEOErrorDomain/-6, not NSURL errors.
        byte[] archive = AppleBinaryPropertyList.encode(Map.of(
                "$version", 100000L, "$archiver", "NSKeyedArchiver",
                "$top", Map.of("d", new AppleBinaryPropertyList.Uid(1)),
                "$objects", List.of("$null", Map.of(
                        "NSCode", -6L, "NSUserInfo", new AppleBinaryPropertyList.Uid(0),
                        "NSDomain", new AppleBinaryPropertyList.Uid(2),
                        "$class", new AppleBinaryPropertyList.Uid(3)),
                        "GEOErrorDomain", Map.of("$classname", "NSError",
                                "$classes", List.of("NSError", "NSObject")))));
        ByteArrayOutputStream argument = new ByteArrayOutputStream();
        argument.write(8); argument.write(3); // NMArgument.tag, field 1
        bytes(argument, 5, archive); // NMArgument.dataValue
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        bytes(reply, 1, argument.toByteArray()); // NMReply.arguments
        bytes(reply, 3, sender.toString().toUpperCase(java.util.Locale.ROOT)
                .getBytes(StandardCharsets.US_ASCII)); // process-local senderUUID
        return reply.toByteArray();
    }

    private static void bytes(ByteArrayOutputStream output, int field, byte[] value) {
        output.write((field << 3) | 2);
        int length = value.length;
        while (length > 127) { output.write((length & 127) | 128); length >>>= 7; }
        output.write(length); output.writeBytes(value);
    }

    private static long varint(ByteBuffer input) {
        long value = 0;
        for (int i = 0; i < 10; i++) {
            if (!input.hasRemaining()) throw malformed();
            int next = input.get() & 255;
            if (i == 9 && (next & 254) != 0) throw malformed();
            value |= (long) (next & 127) << (i * 7);
            if ((next & 128) == 0) return value;
        }
        throw malformed();
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Malformed native Maps message");
    }
}
