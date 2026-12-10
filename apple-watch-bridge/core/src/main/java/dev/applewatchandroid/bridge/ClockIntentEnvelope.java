package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Siri nearby execution wraps the ACE command plist in one protobuf bytes field. */
final class ClockIntentEnvelope {
    static byte[] encode(byte[] plist) {
        var output = new ByteArrayOutputStream();
        NanoRegistryProtobufWire.writeBytesField(output, 1, plist);
        return output.toByteArray();
    }

    static Object decode(byte[] payload) {
        var input = new NanoRegistryProtobufWire.Reader(payload, 0, payload.length);
        if (!input.hasRemaining() || input.readTag() != 0x0a) {
            throw new IllegalArgumentException("Missing clock intent envelope");
        }
        byte[] plist = input.readBytes(NativeTimerIntentCodec.MAX_BYTES, "Clock intent plist");
        try {
            if (input.hasRemaining())
                throw new IllegalArgumentException("Unexpected clock intent fields");
            return AppleBinaryPropertyList.decode(plist);
        } finally {
            Arrays.fill(plist, (byte) 0);
        }
    }
}
