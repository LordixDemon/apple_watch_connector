package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.Assume;
import org.junit.Test;

public final class BinaryPropertyListCodecTest {
    @Test public void independentPlistlibNullValuesSurviveSnapshotsWithoutLooseningWireDictionary() throws Exception {
        byte[] independent = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(
                "src/test/resources/plist-399-null-values.bin"));
        var expected = new LinkedHashMap<String, Object>();
        expected.put("nullable", null);
        expected.put("items", java.util.Arrays.asList(null, 3L, Map.of("enabled", true)));
        assertEquals(expected, AppleBinaryPropertyList.decode(independent));
        assertEquals(expected, AppleBinaryPropertyList.decode(AppleBinaryPropertyList.encode(expected)));
        assertArrayEquals(new byte[] {0x00}, java.util.Arrays.copyOfRange(
                AppleBinaryPropertyList.encode(null), 8, 9));
        org.junit.Assert.assertNull(AppleBinaryPropertyList.decode(AppleBinaryPropertyList.encode(null)));
        // Setup/sync wire dictionaries have their own narrower contract.
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDictionary(expected));
        var cycle = new java.util.ArrayList<Object>();
        cycle.add(null);
        cycle.add(cycle);
        assertThrows(IllegalArgumentException.class, () -> AppleBinaryPropertyList.encode(cycle));
    }
    @Test public void independentPlistlibUnsignedWidthsAndSignedEightByteIntegersRoundTrip() throws Exception {
        List<Long> expected = List.of(0L, 127L, 128L, 255L, 256L, 32768L, 65535L, 65536L,
                2147483648L, 4294967295L, -1L, Long.MIN_VALUE, Long.MAX_VALUE);
        byte[] independent = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(
                "src/test/resources/plist-355-integer-widths.bin"));
        assertEquals(expected, AppleBinaryPropertyList.decode(independent));
        assertArrayEquals(independent, AppleBinaryPropertyList.encode(expected));
        assertEquals(expected, AppleBinaryPropertyList.decode(AppleBinaryPropertyList.encode(expected)));
    }
    @Test
    public void stringArraysUseExtendedCountsAndWideObjectReferences() {
        List<String> labels = java.util.stream.IntStream.range(0, 260)
                .mapToObj(index -> "activity-" + index).toList();
        Map<String, Object> values = Map.of("activeActivityLabels", labels,
                "completedActivityLabels", List.of());
        assertEquals(values, BinaryPropertyListCodec.decodeDictionary(
                BinaryPropertyListCodec.encodeDictionary(values)));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDictionary(
                Map.of("activeActivityLabels", List.of(1L))));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDictionary(
                Map.of("activeActivityLabels", java.util.Collections.nCopies(1024, "activity"))));
    }

    @Test
    public void deterministicDictionaryRoundTripsSupportedScalars() {
        LinkedHashMap<String, Object> source =
                new LinkedHashMap<>();
        source.put(
                "version",
                1L);
        source.put(
                "enabled",
                Boolean.FALSE);
        source.put(
                "label",
                "Ultra 2");

        byte[] encoded =
                BinaryPropertyListCodec.encodeDictionary(
                        source);
        Map<String, Object> decoded =
                BinaryPropertyListCodec.decodeDictionary(
                        encoded);

        assertArrayEquals(
                "bplist00".getBytes(
                        StandardCharsets.US_ASCII),
                java.util.Arrays.copyOf(
                        encoded,
                        8));
        assertEquals(
                source,
                decoded);
    }

    @Test
    public void decodesIndependentPythonPlistlibCompletionVectors() {
        byte[] watchState =
                hex(
                        "62706c6973743030d30102030405065776657273696f6e"
                                + "5f101173796e6350726f677265737353746174655e676c"
                                + "6f62616c50726f6772657373100110031064080f172b3a"
                                + "3c3e000000000000010100000000000000070000000000"
                                + "0000000000000000000040");
        byte[] clientState =
                hex(
                        "62706c6973743030d401020304050607085776657273696f"
                                + "6e5f101173796e6350726f677265737353746174655f10"
                                + "0f73796e6353657373696f6e547970655d6d6967726174"
                                + "696f6e53796e63100110031000080811192d3f4d4f5153"
                                + "0000000000000101000000000000000900000000000000"
                                + "000000000000000054");

        assertEquals(
                Map.of(
                        "version",
                        1L,
                        "syncProgressState",
                        3L,
                        "globalProgress",
                        100L),
                BinaryPropertyListCodec.decodeDictionary(
                        watchState));
        assertEquals(
                Map.of(
                        "version",
                        1L,
                        "syncProgressState",
                        3L,
                        "syncSessionType",
                        0L,
                        "migrationSync",
                        Boolean.FALSE),
                BinaryPropertyListCodec.decodeDictionary(
                        clientState));
    }

    @Test
    public void malformedOrUnsupportedPlistsFailClosed() {
        byte[] invalidHeader =
                new byte[40];
        assertThrows(
                IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeDictionary(
                        invalidHeader));
        assertThrows(
                IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.encodeDictionary(
                        Map.of(
                                "unsupported",
                                1.5)));

        LinkedHashMap<String, Object> emptyKey =
                new LinkedHashMap<>();
        emptyKey.put(
                "",
                1L);
        assertThrows(
                IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.encodeDictionary(
                        emptyKey));
        assertTrue(
                BinaryPropertyListCodec.decodeDictionary(
                        BinaryPropertyListCodec.encodeDictionary(
                                Map.of()))
                        .isEmpty());
    }

    @Test
    public void negativeIntegersAlwaysEncodeAsEightByteSignedAndShortWidthsDecodeUnsigned() {
        // Negative values must ALWAYS use 0x13 (8-byte signed BE), matching Apple CFBinaryPList.c.
        for (long negative : new long[]{-1L, -128L, -32768L, Integer.MIN_VALUE, Long.MIN_VALUE}) {
            byte[] encoded = BinaryPropertyListCodec.encodeIntegerRoot(negative);
            assertEquals("Negative " + negative + " must use 0x13 marker", 0x13, encoded[8] & 0xff);
            assertEquals(50, encoded.length);
            assertEquals(negative, BinaryPropertyListCodec.decodeIntegerRoot(encoded));
        }
        // Exact wire check for -1 (critical for OnWakeTimeoutSeconds = -1).
        byte[] minusOne = BinaryPropertyListCodec.encodeIntegerRoot(-1L);
        assertArrayEquals(
                new byte[]{0x13, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff,
                        (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff},
                java.util.Arrays.copyOfRange(minusOne, 8, 17));

        // Non-negative widths must be unsigned power-of-two (1, 2, 4, 8) without sign extension.
        record WidthCase(long value, int expectedMarker) { }
        for (WidthCase tc : List.of(
                new WidthCase(0L, 0x10),
                new WidthCase(127L, 0x10),
                new WidthCase(128L, 0x10),
                new WidthCase(255L, 0x10),
                new WidthCase(256L, 0x11),
                new WidthCase(32768L, 0x11),
                new WidthCase(65535L, 0x11),
                new WidthCase(65536L, 0x12),
                new WidthCase(2147483648L, 0x12),
                new WidthCase(0xFFFF_FFFFL, 0x12),
                new WidthCase(0x1_0000_0000L, 0x13),
                new WidthCase(Long.MAX_VALUE, 0x13))) {
            byte[] encoded = BinaryPropertyListCodec.encodeIntegerRoot(tc.value);
            assertEquals("Wrong marker for " + tc.value, tc.expectedMarker, encoded[8] & 0xff);
            assertEquals(tc.value, BinaryPropertyListCodec.decodeIntegerRoot(encoded));
        }

        // Dictionary scalars must also preserve unsigned 1/2/4-byte and signed 8-byte integers.
        LinkedHashMap<String, Object> dict = new LinkedHashMap<>();
        dict.put("neg", -1L);
        dict.put("u8", 255L);
        dict.put("u16", 65535L);
        dict.put("u32", 0xFFFF_FFFFL);
        dict.put("min", Long.MIN_VALUE);
        assertEquals(dict, BinaryPropertyListCodec.decodeDictionary(BinaryPropertyListCodec.encodeDictionary(dict)));

        // Non-integer roots must fail closed in decodeIntegerRoot.
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeIntegerRoot(BinaryPropertyListCodec.encodeBoolean(true)));
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeIntegerRoot(BinaryPropertyListCodec.encodeStringRoot("1")));
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeIntegerRoot(BinaryPropertyListCodec.encodeFloatRoot(1.0f)));
    }

    @Test
    public void floatAndDoubleRootsRoundTripWidenIntegersAndRejectNonFinite() {
        byte[] f075 = BinaryPropertyListCodec.encodeFloatRoot(0.75f);
        assertEquals(0x22, f075[8] & 0xff);
        assertArrayEquals(new byte[]{0x22, 0x3f, 0x40, 0x00, 0x00},
                java.util.Arrays.copyOfRange(f075, 8, 13));
        assertEquals(0.75, BinaryPropertyListCodec.decodeRealRoot(f075), 0.0);

        byte[] d05 = BinaryPropertyListCodec.encodeDoubleRoot(0.5);
        assertEquals(0x23, d05[8] & 0xff);
        assertEquals(0.5, BinaryPropertyListCodec.decodeRealRoot(d05), 0.0);

        byte[] dNeg = BinaryPropertyListCodec.encodeDoubleRoot(-123.625);
        assertEquals(-123.625, BinaryPropertyListCodec.decodeRealRoot(dNeg), 0.0);

        // CFNumber may serialize integral floats (0 or 1) as bplist integers; decodeRealRoot widens them.
        assertEquals(0.0, BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(0L)), 0.0);
        assertEquals(1.0, BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(1L)), 0.0);
        assertEquals(-1.0, BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(-1L)), 0.0);
        // Exact IEEE-754 double integer bounds: +/- 2^53 succeed, +/- (2^53 + 1) fail closed.
        long maxExactDoubleInt = 1L << 53;
        assertEquals((double) maxExactDoubleInt,
                BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(maxExactDoubleInt)), 0.0);
        assertEquals((double) -maxExactDoubleInt,
                BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(-maxExactDoubleInt)), 0.0);
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(maxExactDoubleInt + 1L)));
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeIntegerRoot(-maxExactDoubleInt - 1L)));

        // Reject NaN/Infinity on encode.
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeFloatRoot(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeFloatRoot(Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeFloatRoot(Float.NEGATIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDoubleRoot(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDoubleRoot(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.encodeDoubleRoot(Double.NEGATIVE_INFINITY));

        // Reject NaN/Infinity on decode (crafted valid bplist00 with IEEE-754 float NaN 0x7FC00000).
        byte[] craftedNan = f075.clone();
        craftedNan[9] = 0x7f;
        craftedNan[10] = (byte) 0xc0;
        craftedNan[11] = 0x00;
        craftedNan[12] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.decodeRealRoot(craftedNan));

        // Reject non-numeric roots on decodeRealRoot.
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeBoolean(false)));
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeRealRoot(BinaryPropertyListCodec.encodeStringRoot("0.5")));
    }

    @Test
    public void liveMacOsPropertyListSerializationVerifiesAllTypedRoots() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Assume.assumeTrue("Live Apple PropertyListSerialization verification runs on macOS", os.contains("mac"));
        Assume.assumeTrue("Swift toolchain required for live PropertyListSerialization check",
                new File("/usr/bin/swift").canExecute());

        Base64.Encoder b64 = Base64.getEncoder();
        String swiftScript = """
                import Foundation
                import CoreFoundation

                func require(_ cond: Bool, _ msg: String) {
                    if !cond {
                        fputs("FAIL: \\(msg)\\n", stderr)
                        exit(1)
                    }
                }

                func decodeRoot(_ b64: String) -> Any {
                    let data = Data(base64Encoded: b64)!
                    var format = PropertyListSerialization.PropertyListFormat.xml
                    let obj = try! PropertyListSerialization.propertyList(from: data, options: [], format: &format)
                    require(format == .binary, "Expected binary plist format")
                    return obj
                }

                func checkBool(_ b64: String, _ expected: Bool) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFBooleanGetTypeID(), "Expected CFBoolean for \\(expected)")
                    require((obj as! Bool) == expected, "Bool mismatch for \\(expected)")
                }

                func checkInt(_ b64: String, _ expected: Int64) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber for \\(expected)")
                    require(!CFNumberIsFloatType(obj as! CFNumber), "Expected integer CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.int64Value == expected, "Int64 mismatch: got \\(num.int64Value) expected \\(expected)")
                }

                func checkFloat(_ b64: String, _ expected: Float) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber float for \\(expected)")
                    require(CFNumberIsFloatType(obj as! CFNumber), "Expected float CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.floatValue == expected, "Float mismatch: got \\(num.floatValue) expected \\(expected)")
                }

                func checkDouble(_ b64: String, _ expected: Double) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber double for \\(expected)")
                    require(CFNumberIsFloatType(obj as! CFNumber), "Expected double CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.doubleValue == expected, "Double mismatch: got \\(num.doubleValue) expected \\(expected)")
                }

                func checkString(_ b64: String, _ expected: String) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFStringGetTypeID(), "Expected CFString for \\(expected)")
                    require((obj as! String) == expected, "String mismatch: got \\(obj) expected \\(expected)")
                }

                checkBool("%s", true)
                checkBool("%s", false)
                checkInt("%s", -1)
                checkInt("%s", -128)
                checkInt("%s", -32768)
                checkInt("%s", Int64.min)
                checkInt("%s", 0)
                checkInt("%s", 128)
                checkInt("%s", 255)
                checkInt("%s", 3600)
                checkInt("%s", 65535)
                checkInt("%s", 4294967295)
                checkInt("%s", Int64.max)
                checkFloat("%s", 0.75)
                checkDouble("%s", 0.5)
                checkString("%s", "UICTContentSizeCategoryXL")
                checkString("%s", "Celsius")
                checkString("%s", "Привет")

                func emitApple(_ name: String, _ value: Any) {
                    let data = try! PropertyListSerialization.data(fromPropertyList: value, format: .binary, options: 0)
                    print("APPLE_BPLIST:\\(name):\\(data.base64EncodedString())")
                }

                emitApple("boolTrue", true)
                emitApple("negOne", NSNumber(value: Int64(-1)))
                emitApple("u255", NSNumber(value: Int64(255)))
                emitApple("u3600", NSNumber(value: Int64(3600)))
                emitApple("float075", NSNumber(value: Float(0.75)))
                emitApple("double05", NSNumber(value: Double(0.5)))
                emitApple("stringSize", "UICTContentSizeCategoryXXL")
                print("PLIST_LIVE_MACOS_ALL_PASS")
                """.formatted(
                b64.encodeToString(BinaryPropertyListCodec.encodeBoolean(true)),
                b64.encodeToString(BinaryPropertyListCodec.encodeBoolean(false)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-1L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-128L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-32768L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(Long.MIN_VALUE)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(0L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(128L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(255L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(3600L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(65535L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(0xFFFF_FFFFL)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(Long.MAX_VALUE)),
                b64.encodeToString(BinaryPropertyListCodec.encodeFloatRoot(0.75f)),
                b64.encodeToString(BinaryPropertyListCodec.encodeDoubleRoot(0.5)),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("UICTContentSizeCategoryXL")),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("Celsius")),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("Привет")));

        Process process = new ProcessBuilder("/usr/bin/swift", "-")
                .redirectErrorStream(true)
                .start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(swiftScript.getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue("Swift PropertyListSerialization verifier timed out", process.waitFor(30, TimeUnit.SECONDS));
        assertEquals("Swift PropertyListSerialization verifier failed: " + output, 0, process.exitValue());
        assertTrue("Missing pass sentinel: " + output, output.contains("PLIST_LIVE_MACOS_ALL_PASS"));

        Map<String, byte[]> applePlists = new LinkedHashMap<>();
        for (String line : output.split("\\R")) {
            if (line.startsWith("APPLE_BPLIST:")) {
                String[] parts = line.split(":", 3);
                applePlists.put(parts[1], Base64.getDecoder().decode(parts[2]));
            }
        }
        assertEquals(7, applePlists.size());
        assertTrue(BinaryPropertyListCodec.decodeBoolean(applePlists.get("boolTrue")));
        assertEquals(-1L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("negOne")));
        assertEquals(255L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("u255")));
        assertEquals(3600L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("u3600")));
        assertEquals(0.75, BinaryPropertyListCodec.decodeRealRoot(applePlists.get("float075")), 0.0);
        assertEquals(0.5, BinaryPropertyListCodec.decodeRealRoot(applePlists.get("double05")), 0.0);
        assertEquals("UICTContentSizeCategoryXXL",
                BinaryPropertyListCodec.decodeStringRoot(applePlists.get("stringSize")));
    }

    private static byte[] hex(
            String value) {
        byte[] result =
                new byte[value.length() / 2];
        for (int index = 0;
                index < result.length;
                index++) {
            result[index] =
                    (byte) Integer.parseInt(
                            value.substring(
                                    index * 2,
                                    index * 2 + 2),
                            16);
        }
        return result;
    }
}
