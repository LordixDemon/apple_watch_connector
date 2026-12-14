package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

public final class OpticalWatermarkDspTest {

    // --- OpticalAffinePatchTest ---

    @Test public void matchesNativeRotatedScaledPatchWithExactRounding() throws Exception {
        byte[] source = new byte[64 * 68];
        for (int y = 0; y < 64; y++) for (int x = 0; x < 68; x++) {
            source[y * 68 + x] = (byte) (x < 64 ? x * 17 + y * 31 + x * y * 7 : 255);
        }
        byte[] patch = OpticalAffinePatch.sample(source, 64, 64, 68,
                new int[]{991231, 183201, -183201, 991231},
                (12 << 20) + (1 << 18), (14 << 20) + (3 << 18));
        // SHA256 of all 1296 pixels and stride padding from original native
        // 23G71 InvertLTBilinear36x36Stride48_G, 0x29acbf8f8. Synthetic input.
        assertEquals("0754363a4ca4b16678f96df0fc70e6260cc82d27d01649da525a08ea9c3a63e3",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(patch)));
        assertEquals(36 * 48, patch.length);
        assertEquals(36 * 36, OpticalLocalContrast.convert(patch, 36, 36, 48).length);
    }

    @Test public void refusesIncompletePatchesAndInvalidShapes() {
        byte[] image = new byte[64 * 64];
        int[] identity = {1 << 20, 0, 0, 1 << 20};
        assertNull(OpticalAffinePatch.sample(image, 64, 64, 64, identity, -1 << 20, 0));
        assertNull(OpticalAffinePatch.sample(image, 64, 64, 64, identity, 28 << 20, 0));
        assertNotNull(OpticalAffinePatch.sample(image, 64, 64, 64, identity, 27 << 20, 0));
        assertThrows(IllegalArgumentException.class, () -> OpticalAffinePatch.sample(
                image, 64, 64, 64, new int[]{0, 0, 0, Integer.MIN_VALUE}, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> OpticalAffinePatch.sample(
                image, 64, 64, 63, identity, 0, 0));
    }

    // --- OpticalChromaSignalTest ---

    @Test public void matchesNativeFixedPointRoundingAndSaturation() throws Exception {
        String json = BridgeTestResources.readString("optical/chroma-oracle.json");
        byte[] uv = hexField(json, "uv");
        byte[] expected = hexField(json, "signal");
        assertArrayEquals(expected, OpticalChromaSignal.convert(uv, 16, 16));
        assertThrows(IllegalArgumentException.class, () -> OpticalChromaSignal.convert(uv, 15, 16));
        assertThrows(IllegalArgumentException.class, () -> OpticalChromaSignal.convert(uv, Integer.MAX_VALUE, 16));
    }

    // --- OpticalConvolutionTest ---

    @Test public void decodesOriginalEncoderIncludingTailBitingAndRepeatedSymbols() throws Exception {
        String json = BridgeTestResources.readString("optical/convolution-oracle.json");
        byte[] coded = hexField(json, "codedBits");
        byte[] packetBits = hexField(json, "packetBits");
        int[] soft = new int[coded.length];
        for (int i = 0; i < coded.length; i++) soft[i] = coded[i] == 1 ? 200 : -200;
        assertArrayEquals(packetBits, OpticalConvolution.decode(soft));
        for (int i = 0; i < soft.length; i += 41) soft[i] *= -1;
        assertArrayEquals(packetBits, OpticalConvolution.decode(soft));
    }

    @Test public void rejectsUnrecognizableAndMalformedSignals() {
        int[] signal = new int[924];
        assertNull(OpticalConvolution.decode(signal));
        Random random = new Random(71823);
        for (int i = 0; i < signal.length; i++) signal[i] = random.nextBoolean() ? 200 : -200;
        assertNull(OpticalConvolution.decode(signal));
        signal[0] = Integer.MIN_VALUE;
        assertNull(OpticalConvolution.decode(signal));
        assertThrows(IllegalArgumentException.class, () -> OpticalConvolution.decode(new int[923]));
    }

    // --- OpticalLocalContrastTest ---

    @Test public void matchesOriginalNativeFilterIncludingTiesEdgesAndStridePadding() {
        // Synthetic 7x6, stride 11, native 23G71 octaxis_O at 0x29acc1054.
        // Padding is 255: incorrectly treating it as image pixels changes the result.
        byte[] input = BridgeTestBytes.hex(
                "5a5a5a5a5a5a5affffffff5a00141446dc5affffffff5a2814dc46dc5affffffff"
                + "5a28282846465affffffff5a00ffffff005affffffff5a5a5a5a5a5a5affffffff");
        byte[] expected = BridgeTestBytes.hex(
                "010203030100ff02f8fcfafb07fe0300fc08ff07ff03fefffbfefc0102f8070607f8020100fffdff0001");
        assertArrayEquals(expected, OpticalLocalContrast.convert(input, 7, 6, 11));
        assertThrows(IllegalArgumentException.class, () -> OpticalLocalContrast.convert(input, 7, 6, 6));
        assertThrows(IllegalArgumentException.class, () -> OpticalLocalContrast.convert(input, 7, 7, 11));
        assertThrows(IllegalArgumentException.class, () -> OpticalLocalContrast.convert(input, Integer.MAX_VALUE, 6, 11));
    }

    // --- OpticalWatermarkPacketsTest ---

    private static final String PACKET_FIXTURE;
    static {
        try {
            PACKET_FIXTURE = BridgeTestResources.readString("optical/packet-oracle.json");
        } catch (Exception error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @Test public void verifiesNativeCrcAndRejectsEverySingleBitCorruption() {
        byte[] encoded = hexField(PACKET_FIXTURE, "encoded");
        assertTrue(OpticalWatermarkPackets.validCrc(encoded));
        for (int i = 0; i < encoded.length * 8; i++) {
            encoded[i / 8] ^= (byte) (1 << (i % 8));
            assertFalse(OpticalWatermarkPackets.validCrc(encoded));
            encoded[i / 8] ^= (byte) (1 << (i % 8));
        }
    }

    @Test public void recoversNativeOraclePayloadFromEightFramesDespiteLossAndReordering() {
        List<byte[]> packets = oraclePackets();
        for (int[] ids : new int[][]{{0, 1, 2, 3, 4, 5, 6, 7}, {31, 7, 15, 0, 23, 3, 11, 27}}) {
            try (OpticalWatermarkPackets decoder = new OpticalWatermarkPackets()) {
                for (int i = 0; i < ids.length; i++) {
                    assertEquals(i < 7 ? OpticalWatermarkPackets.Status.PROGRESS : OpticalWatermarkPackets.Status.COMPLETE,
                            decoder.accept(ids[i], packets.get(ids[i])));
                }
                assertEquals(114, decoder.rank());
                assertArrayEquals(hexField(PACKET_FIXTURE, "payload"), decoder.takePayload());
                assertEquals(0, decoder.rank());
                assertNull(decoder.takePayload());
            }
        }
    }

    @Test public void duplicateFramesDoNotAdvanceProgressAndConflictsClearSecretState() {
        List<byte[]> packets = oraclePackets();
        try (OpticalWatermarkPackets decoder = new OpticalWatermarkPackets()) {
            decoder.accept(2, packets.get(2));
            int rank = decoder.rank();
            for (int i = 0; i < 20; i++) {
                assertEquals(OpticalWatermarkPackets.Status.PROGRESS, decoder.accept(2, packets.get(2)));
                assertEquals(rank, decoder.rank());
            }
            byte[] corrupt = packets.get(2).clone();
            corrupt[0] ^= 1;
            assertEquals(OpticalWatermarkPackets.Status.INVALID, decoder.accept(2, corrupt));
            assertEquals(0, decoder.rank());
            assertNull(decoder.takePayload());
            assertThrows(IllegalArgumentException.class, () -> decoder.accept(32, packets.get(0)));
            assertThrows(IllegalArgumentException.class, () -> decoder.accept(0, new byte[16]));
        }
    }

    @Test public void corruptButWellShapedPacketCannotProducePayload() {
        List<byte[]> packets = oraclePackets();
        packets.get(0)[0] ^= 1;
        try (OpticalWatermarkPackets decoder = new OpticalWatermarkPackets()) {
            for (int i = 0; i < 7; i++) decoder.accept(i, packets.get(i));
            assertEquals(OpticalWatermarkPackets.Status.INVALID, decoder.accept(7, packets.get(7)));
            assertNull(decoder.takePayload());
            assertEquals(0, decoder.rank());
        }
    }

    private static byte[] hexField(String json, String field) {
        Matcher match = Pattern.compile("\"" + field + "\": \"([0-9a-f]+)\"").matcher(json);
        assertTrue(match.find());
        return HexFormat.of().parseHex(match.group(1));
    }

    private static List<byte[]> oraclePackets() {
        Matcher match = Pattern.compile("\"bytes\": \"([0-9a-f]+)\"").matcher(PACKET_FIXTURE);
        List<byte[]> packets = new ArrayList<>();
        while (match.find()) packets.add(HexFormat.of().parseHex(match.group(1)));
        assertEquals(32, packets.size());
        return packets;
    }
}
