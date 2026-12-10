package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.util.*;
import static org.junit.Assert.*;

public class CallMediaPacketCodecTest {
    @Test public void encodesAndDecodesSyntheticFramesAtAllLengthBoundaries() {
        int[] sizes = {2, 3, 152, 255, 256, 511, 767};
        byte[][] headers = {{2}, {3}, {(byte) 152}, {(byte) 255}, {0, 0}, {1, 127}, {1, (byte) 255}};
        var random = new Random(93471);
        for (int index = 0; index < sizes.length; index++) {
            byte[] frame = new byte[sizes[index]];
            random.nextBytes(frame);
            byte[] header = headers[index];
            byte[] expected = Arrays.copyOf(header, header.length + frame.length);
            System.arraycopy(frame, 0, expected, header.length, frame.length);
            assertArrayEquals(expected, CallMediaPacketCodec.encode(frame));
            var decoded = CallMediaPacketCodec.decode(expected);
            assertEquals(1, decoded.size());
            assertArrayEquals(frame, decoded.get(0));
        }
    }
    @Test public void preservesEveryFrameInOneNativeBundle() {
        byte[] a={(byte)0xf8,(byte)0xff,(byte)0xfe},b=new byte[300];
        var bytes=new ByteArrayOutputStream();bytes.writeBytes(CallMediaPacketCodec.encode(a));bytes.writeBytes(CallMediaPacketCodec.encode(b));
        var decoded=CallMediaPacketCodec.decode(bytes.toByteArray());assertEquals(2,decoded.size());
        assertArrayEquals(a,decoded.get(0));assertArrayEquals(b,decoded.get(1));
    }
    @Test public void truncationAndUnboundedFrameCountsAreRejected() {
        for(byte[] bytes:List.of(new byte[0],new byte[]{0},new byte[]{1},new byte[]{3,1,2},new byte[]{0,0,1,2}))
            assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.decode(bytes));
        assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.encode(new byte[1]));
        assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.encode(new byte[768]));
        var many=new ByteArrayOutputStream();for(int i=0;i<11;i++)many.writeBytes(new byte[]{2,1,2});
        assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.decode(many.toByteArray()));
    }
    @Test public void opusDurationsUseFrameConfigurationAndFrameCount() {
        assertEquals(20_000,CallMediaPacketCodec.durationUs(new byte[]{(byte)0xf8,(byte)0xff,(byte)0xfe}));
        assertEquals(2500,CallMediaPacketCodec.durationUs(new byte[]{(byte)0xe0,0}));
        assertEquals(60_000,CallMediaPacketCodec.durationUs(new byte[]{0x18,0}));
        assertEquals(120_000,CallMediaPacketCodec.durationUs(new byte[]{0x19,0}));
        assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.durationUs(new byte[]{0x1b,3}));
        assertThrows(IllegalArgumentException.class,()->CallMediaPacketCodec.durationUs(new byte[]{(byte)0xfb,0}));
    }
}
