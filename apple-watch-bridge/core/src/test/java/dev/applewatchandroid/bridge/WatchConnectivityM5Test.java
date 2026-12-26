package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Comprehensive Phase M5 (:core) unit tests:
 * IDS WatchConnectivity routing & com.apple.* rejection, Lz4BlockCodec, PizBufCodec
 * (all tags 0x00..0x60, overflow guards, exact 2-key $wcType sentinels), all 13 WCDProto*
 * schemas + WCContentIndex + WCErrorCode, WatchConnectivityCodec JSON/command schemas,
 * IdsResourceTransferStore + IdsResourceTransferSender (compressed/uncompressed 0x01,
 * empty/absent data, metadata preservation, Resume 0x02, Cancel 0x03, .meta retention),
 * cross-class lane enforcement, single-AppAck guarantee, zero-disk-write unapproved 0x16,
 * and full 6-channel WatchConnectivitySession state machine.
 */
public final class WatchConnectivityM5Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String DEMO_APP = "com.example.WatchDemo";
    private static final String OTHER_APP = "org.thirdparty.Fitness-1";

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void routeValidationEnforcesClassCAndClassDAndHardRejectsComAppleSubServices() {
        IdsApplicationRoute classC = IdsApplicationRoute.forTopic(IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, classC.idsProtectionClass);
        IdsApplicationRoute classD = IdsApplicationRoute.forTopic(IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, classD.idsProtectionClass);
        assertTrue(IdsApplicationRoute.isWatchConnectivityService(IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE));
        assertTrue(IdsApplicationRoute.isWatchConnectivityService(IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE));
        assertFalse(IdsApplicationRoute.isWatchConnectivityService(DEMO_APP));

        assertTrue(IdsApplicationRoute.isValidWatchConnectivitySubService(DEMO_APP));
        assertTrue(IdsApplicationRoute.isValidWatchConnectivitySubService(OTHER_APP));

        // Hard-reject com.apple, com.apple.* (case-insensitive), static routes, >180 chars, bad syntax
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("com.apple"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("com.apple.NanoHealth"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("COM.APPLE.WatchApp"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService(IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService(IdsApplicationRoute.PB_BRIDGE_SERVICE));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("singlelabel"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("com..example"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("com.example/evil"));
        assertFalse(IdsApplicationRoute.isValidWatchConnectivitySubService("a." + "b".repeat(180)));

        // forTopic(subService) must still throw!
        assertThrows(IllegalArgumentException.class, () -> IdsApplicationRoute.forTopic(DEMO_APP));
    }

    @Test
    public void lz4BlockCodecRoundTripsEdgeCasesAndRejectsMaliciousInputs() {
        assertArrayEquals(new byte[0], Lz4BlockCodec.decompress(Lz4BlockCodec.compress(new byte[0]), 0, 0, 64));

        byte[] shortBuf = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] shortComp = Lz4BlockCodec.compress(shortBuf);
        assertArrayEquals(shortBuf, Lz4BlockCodec.decompress(shortComp, 0, shortComp.length, 64));

        // Highly repetitive RLE overlapping match
        byte[] rle = new byte[12_000];
        Arrays.fill(rle, (byte) 'Z');
        byte[] rleComp = Lz4BlockCodec.compress(rle);
        assertTrue("Expected high compression on repetitive buffer", rleComp.length < 200);
        assertArrayEquals(rle, Lz4BlockCodec.decompress(rleComp, 0, rleComp.length, rle.length));

        // Realistic JSON with repeats
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            sb.append("{\"key\":\"value_").append(i % 7).append("\",\"count\":").append(i).append("},");
        }
        byte[] jsonBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] jsonComp = Lz4BlockCodec.compress(jsonBytes);
        assertTrue(jsonComp.length < jsonBytes.length);
        assertArrayEquals(jsonBytes, Lz4BlockCodec.decompress(jsonComp, 0, jsonComp.length, jsonBytes.length));

        // Incompressible pseudo-random bytes
        byte[] rnd = new byte[2048];
        new SecureRandom().nextBytes(rnd);
        byte[] rndComp = Lz4BlockCodec.compress(rnd);
        assertArrayEquals(rnd, Lz4BlockCodec.decompress(rndComp, 0, rndComp.length, rnd.length));

        // Reject invalid match offset 0 and output cap overflow
        assertThrows(IllegalArgumentException.class,
                () -> Lz4BlockCodec.decompress(new byte[] {0x10, 'A', 0x00, 0x00}, 0, 4, 64));
        assertThrows(IllegalArgumentException.class,
                () -> Lz4BlockCodec.decompress(rleComp, 0, rleComp.length, 100));
    }

    @Test
    public void pizBufCodecVerifiesAllTagsWireLayoutOverflowGuardsAndExactTwoKeySentinels() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("bFalse", false);
        root.put("bTrue", true);
        root.put("smallNeg", -1L);
        root.put("smallPos", 8L);
        root.put("i8Neg", -128L);
        root.put("i8Pos", 127L);
        root.put("i16Neg", -32_768L);
        root.put("i16Pos", 32_767L);
        root.put("i32Neg", (long) Integer.MIN_VALUE);
        root.put("i64Max", Long.MAX_VALUE);
        root.put("i64Min", Long.MIN_VALUE);
        root.put("flt", 3.5);
        root.put("ascii", "hello_ascii");
        root.put("asciiRepeat", "hello_ascii"); // exercises string backref!
        root.put("unicode", "Привет 世界 ⌚");
        root.put("unicodeRepeat", "Привет 世界 ⌚");
        root.put("blob", new byte[] {1, 2, 3, (byte) 0xff});
        root.put("when", new PizBufCodec.DateValue(1_766_720_000_000L));
        root.put("arr", List.of("hello_ascii", 42L, true));

        // Verify raw PizBuf layout has all keys first, then all values
        byte[] raw = PizBufCodec.encodeRaw(root);
        assertEquals(0x5e, raw[0] & 0xff); // 19 entries -> u8 dictionary tag 0x5e
        assertEquals(19, raw[1] & 0xff);

        byte[] framed = PizBufCodec.encode(root);
        @SuppressWarnings("unchecked")
        Map<String, Object> decoded = (Map<String, Object>) PizBufCodec.decode(framed);
        assertEquals(Boolean.FALSE, decoded.get("bFalse"));
        assertEquals(Boolean.TRUE, decoded.get("bTrue"));
        assertEquals(-1L, decoded.get("smallNeg"));
        assertEquals(8L, decoded.get("smallPos"));
        assertEquals(-128L, decoded.get("i8Neg"));
        assertEquals(127L, decoded.get("i8Pos"));
        assertEquals(-32_768L, decoded.get("i16Neg"));
        assertEquals(32_767L, decoded.get("i16Pos"));
        assertEquals((long) Integer.MIN_VALUE, decoded.get("i32Neg"));
        assertEquals(Long.MAX_VALUE, decoded.get("i64Max"));
        assertEquals(Long.MIN_VALUE, decoded.get("i64Min"));
        assertEquals(3.5, (Double) decoded.get("flt"), 0.0);
        assertEquals("hello_ascii", decoded.get("ascii"));
        assertEquals("hello_ascii", decoded.get("asciiRepeat"));
        assertEquals("Привет 世界 ⌚", decoded.get("unicode"));
        assertEquals("Привет 世界 ⌚", decoded.get("unicodeRepeat"));
        assertArrayEquals(new byte[] {1, 2, 3, (byte) 0xff}, (byte[]) decoded.get("blob"));
        assertEquals(new PizBufCodec.DateValue(1_766_720_000_000L), decoded.get("when"));
        assertEquals(List.of("hello_ascii", 42L, true), decoded.get("arr"));

        // Verify int128 (0x10): exact signed 64-bit sign extension & BigInteger without truncation
        ByteArrayOutputStream int128Neg = new ByteArrayOutputStream();
        int128Neg.write(0x00); // uncompressed frame
        int128Neg.write(0x10); // int128 tag
        ByteBuffer le = ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        le.putLong(-42L).putLong(-1L);
        int128Neg.writeBytes(le.array());
        assertEquals(-42L, PizBufCodec.decode(int128Neg.toByteArray()));

        ByteArrayOutputStream int128Big = new ByteArrayOutputStream();
        int128Big.write(0x00);
        int128Big.write(0x10);
        ByteBuffer leBig = ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        leBig.putLong(5L).putLong(1L); // 2^64 + 5
        int128Big.writeBytes(leBig.array());
        Object bigDecoded = PizBufCodec.decode(int128Big.toByteArray());
        assertEquals(BigInteger.ONE.shiftLeft(64).add(BigInteger.valueOf(5L)), bigDecoded);
        // Must fail closed on JSON conversion instead of silently truncating!
        assertThrows(IllegalArgumentException.class, () -> PizBufCodec.decodeToJson(int128Big.toByteArray()));

        // Verify extended-ratio (0x0f, r) compression round-trip AND fallback to 0x00 when rawLen > 256 * compLen
        // or when (r + 1) * compLen > MAX_DECOMPRESSED_BYTES!
        byte[] hugeZeros = new byte[120_000];
        byte[] zeroFrame = PizBufCodec.encode(Map.of("z", hugeZeros));
        assertEquals("Expected extended-ratio 0x0f header for 120KB zeros", 0x0f, zeroFrame[0] & 0xff);
        @SuppressWarnings("unchecked")
        Map<String, Object> zeroDecoded = (Map<String, Object>) PizBufCodec.decode(zeroFrame);
        assertArrayEquals(hugeZeros, (byte[]) zeroDecoded.get("z"));

        byte[] fallbackRatio = PizBufCodec.framePayload(new byte[2570], new byte[10]);
        assertEquals("Expected fallback to uncompressed 0x00 when rawLen > 256 * compLen",
                0x00, fallbackRatio[0] & 0xff);
        assertEquals(2571, fallbackRatio.length);

        byte[] nearCapZeros = new byte[524_000];
        byte[] nearCapFrame = PizBufCodec.encode(Map.of("z", nearCapZeros));
        assertEquals("Expected fallback to uncompressed 0x00 when projectedMax > MAX_DECOMPRESSED_BYTES",
                0x00, nearCapFrame[0] & 0xff);
        @SuppressWarnings("unchecked")
        Map<String, Object> nearCapDecoded = (Map<String, Object>) PizBufCodec.decode(nearCapFrame);
        assertArrayEquals(nearCapZeros, (byte[]) nearCapDecoded.get("z"));

        // Verify decode projection overflow guard (projectedMax > 512 KiB rejected!)
        byte[] bomb = new byte[3000];
        bomb[0] = 0x0f;
        bomb[1] = (byte) 255; // (255 + 1) * 2998 = 767,488 > 512 KiB
        assertThrows(IllegalArgumentException.class, () -> PizBufCodec.decode(bomb));

        // Verify UTF-16LE codeUnits overflow guard (codeUnits > remaining / 2 rejected!)
        byte[] badUtf16 = new byte[] {0x00, 0x39, 0x00, 0x00, 0x00, 0x40, 0x00, 0x00, 0x41, 0x00};
        assertThrows(IllegalArgumentException.class, () -> PizBufCodec.decode(badUtf16));

        // Exact 2-key $wcType sentinels vs normal 3-key dictionary containing "$wcType"
        String json = "{\"d\":{\"$wcType\":\"data\",\"b64\":\"AQID\"},"
                + "\"t\":{\"$wcType\":\"date\",\"epochMs\":1766720000000},"
                + "\"ordinary\":{\"$wcType\":\"data\",\"b64\":\"AQID\",\"extra\":1}}";
        byte[] jsonPiz = PizBufCodec.encodeJsonDictionary(json, 16 * 1024);
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = (Map<String, Object>) PizBufCodec.decode(jsonPiz);
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) parsed.get("d"));
        assertEquals(new PizBufCodec.DateValue(1_766_720_000_000L), parsed.get("t"));
        assertTrue("3-key dict must NOT be treated as $wcType sentinel", parsed.get("ordinary") instanceof Map);
        String roundTrippedJson = PizBufCodec.decodeDictionaryToJson(jsonPiz);
        assertTrue(roundTrippedJson.contains("\"$wcType\":\"data\",\"b64\":\"AQID\""));
        assertTrue(roundTrippedJson.contains("\"$wcType\":\"date\",\"epochMs\":1766720000000"));
        assertTrue(roundTrippedJson.contains("\"extra\":1"));
    }

    @Test
    public void allThirteenWcdProtoSchemasAndContentIndexRoundTrip() {
        try (var req = new WatchConnectivityProtoCodec.MessageRequest(
                1, new byte[] {10, 20}, true, true, false, new byte[] {9});
             var decReq = WatchConnectivityProtoCodec.MessageRequest.decode(req.encode())) {
            assertEquals(1, decReq.version);
            assertArrayEquals(new byte[] {10, 20}, decReq.clientData());
            assertTrue(decReq.expectsResponse);
            assertTrue(decReq.dictionaryMessage);
            assertFalse(decReq.isInUse);
            assertArrayEquals(new byte[] {9}, decReq.coreLocationData());
        }
        // Omitted field 5 defaults isInUse to true
        try (var emptyReq = WatchConnectivityProtoCodec.MessageRequest.decode(new byte[] {0x08, 0x01})) {
            assertTrue(emptyReq.isInUse);
        }
        try (var resp = new WatchConnectivityProtoCodec.MessageResponse(
                1, new byte[] {3, 4}, WatchConnectivityProtoCodec.WC_ERROR_COMPANION_APP_NOT_INSTALLED, true);
             var decResp = WatchConnectivityProtoCodec.MessageResponse.decode(resp.encode())) {
            assertEquals(7018, decResp.errorCode);
            assertTrue(decResp.dictionaryMessage);
            assertArrayEquals(new byte[] {3, 4}, decResp.clientData());
        }
        try (var ctx = new WatchConnectivityProtoCodec.ApplicationContext(1, new byte[] {5, 6});
             var decCtx = WatchConnectivityProtoCodec.ApplicationContext.decode(ctx.encode())) {
            assertArrayEquals(new byte[] {5, 6}, decCtx.clientData());
        }
        assertEquals(1, WatchConnectivityProtoCodec.DaemonStartedUp.decode(
                new WatchConnectivityProtoCodec.DaemonStartedUp(1).encode()).version());
        try (var info = WatchConnectivityProtoCodec.DaemonClientsInformation.forClients(
                1, List.of(DEMO_APP, OTHER_APP));
             var decInfo = WatchConnectivityProtoCodec.DaemonClientsInformation.decode(info.encode())) {
            assertEquals(List.of(DEMO_APP, OTHER_APP), decInfo.clientIds());
        }
        try (var ui = new WatchConnectivityProtoCodec.UserInfoTransfer(1, new byte[] {7, 8}, "xfer-1");
             var decUi = WatchConnectivityProtoCodec.UserInfoTransfer.decode(ui.encode())) {
            assertArrayEquals(new byte[] {7, 8}, decUi.clientData());
            assertEquals("xfer-1", decUi.transferIdentifier);
        }
        assertTrue(WatchConnectivityProtoCodec.FirstUnlockState.decode(
                new WatchConnectivityProtoCodec.FirstUnlockState(1, true).encode()).firstUnlocked());
        assertEquals(1, WatchConnectivityProtoCodec.FirstUnlockRequest.decode(
                new WatchConnectivityProtoCodec.FirstUnlockRequest(1).encode()).version());
        assertTrue(WatchConnectivityProtoCodec.FirstUnlockAck.decode(
                new WatchConnectivityProtoCodec.FirstUnlockAck(1, true).encode()).acknowledgedState());
        assertEquals(1, WatchConnectivityProtoCodec.PairedSyncComplicationsStarted.decode(
                new WatchConnectivityProtoCodec.PairedSyncComplicationsStarted(1).encode()).version());
        assertTrue(WatchConnectivityProtoCodec.PairedSyncComplicationsStartedAck.decode(
                new WatchConnectivityProtoCodec.PairedSyncComplicationsStartedAck(1, true).encode()).success());
        assertEquals(1, WatchConnectivityProtoCodec.InstalledAppsChanged.decode(
                new WatchConnectivityProtoCodec.InstalledAppsChanged(1).encode()).version());
        assertEquals(DEMO_APP, WatchConnectivityProtoCodec.ComplicationPing.decode(
                new WatchConnectivityProtoCodec.ComplicationPing(1, DEMO_APP).encode()).communicationID());

        // WCContentIndex 7000 cap
        List<String> tooMany = new ArrayList<>(7001);
        for (int i = 0; i < 7001; i++) {
            tooMany.add("a" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> WatchConnectivityProtoCodec.encodeContentIndex(tooMany));
        assertEquals(WatchConnectivityProtoCodec.WC_ERROR_MESSAGE_REPLY_TIMED_OUT,
                WatchConnectivityProtoCodec.wcErrorForIdsError(23, true));
        assertEquals(WatchConnectivityProtoCodec.WC_ERROR_TRANSFER_TIMED_OUT,
                WatchConnectivityProtoCodec.wcErrorForIdsError(23, false));
    }

    @Test
    public void resourceTransferSenderAndStoreSupportUncompressedEmptyDataMetadataResumeAndCancel() throws Exception {
        Path storeRoot = temporary.newFolder("wc-res-store").toPath();
        IdsApplicationMessageAllocator allocator = new IdsApplicationMessageAllocator(new SecureRandom());

        // 1. Multi-chunk file transfer with metadata, exact same (sequence, messageUuid), .meta retained on completion
        Path srcFile = temporary.newFile("sample.bin").toPath();
        byte[] fileData = new byte[9_500]; // 3 chunks: 4000 + 4000 + 1500
        for (int i = 0; i < fileData.length; i++) {
            fileData[i] = (byte) ((i * 31) ^ (i >>> 5));
        }
        Files.write(srcFile, fileData);
        byte[] metaPiz = PizBufCodec.encodeJsonDictionary("{\"note\":\"hello\"}", 4096);
        Map<String, Object> headerMeta = new LinkedHashMap<>();
        headerMeta.put("t", 1L);
        headerMeta.put("u", metaPiz);

        IdsApplicationMessageAllocator.ResourceTransferAllocation alloc = allocator.allocateResourceTransfer();
        String savedPath = null;
        byte[] receivedMetaBplist = null;
        try (IdsResourceTransferSender sender = IdsResourceTransferSender.openFile(
                DEMO_APP, alloc, srcFile, "photo.jpg", headerMeta, null, WatchConnectivitySession.MAX_FILE_BYTES)) {
            int frameCount = 0;
            IdsResourceTransferSender.OutboundFrame frame;
            while ((frame = sender.nextFrame()) != null) {
                try (IdsResourceTransferSender.OutboundFrame cur = frame) {
                    frameCount++;
                    assertEquals(alloc.sequence, cur.sequence);
                    assertEquals(alloc.messageUuid, cur.messageUuid);
                    IdsSocketPairCodec.DataMessage rawOut = new IdsSocketPairCodec.DataMessage(
                            IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                            cur.sequence, 7, cur.flagsWithoutTopic | IdsSocketPairCodec.FLAG_HAS_TOPIC,
                            null, cur.messageUuid, DEMO_APP, cur.payload(), null);
                    byte[] wire;
                    try {
                        wire = IdsSocketPairCodec.encodeData(rawOut);
                    } finally {
                        rawOut.destroy();
                    }
                    IdsSocketPairCodec.DataMessage decoded =
                            (IdsSocketPairCodec.DataMessage) IdsSocketPairCodec.decode(wire);
                    try (IdsResourceTransferStore.AppendResult res =
                                 IdsResourceTransferStore.appendResource(decoded, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES)) {
                        assertNotNull(res);
                        if (cur.finalChunk) {
                            savedPath = res.savedName;
                            receivedMetaBplist = res.metadataBplist();
                            // Final-chunk retry must stay idempotent because .meta is retained!
                            try (IdsResourceTransferStore.AppendResult retry =
                                         IdsResourceTransferStore.appendResource(decoded, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES)) {
                                assertEquals(0, retry.chunkBytes);
                                assertEquals(savedPath, retry.savedName);
                            }
                        } else {
                            assertNull(res.savedName);
                        }
                    } finally {
                        decoded.destroy();
                        Arrays.fill(wire, (byte) 0);
                    }
                }
            }
            assertEquals(3, frameCount);
        }
        assertNotNull(savedPath);
        assertArrayEquals(fileData, Files.readAllBytes(storeRoot.resolve(savedPath)));
        assertTrue("Expected .meta retained after completion",
                Files.exists(storeRoot.resolve("native/" + alloc.messageUuid + ".meta")));
        assertNotNull(receivedMetaBplist);
        @SuppressWarnings("unchecked")
        Map<String, Object> decodedMeta = (Map<String, Object>) AppleBinaryPropertyList.decode(receivedMetaBplist);
        assertEquals(1L, ((Number) decodedMeta.get("t")).longValue());
        assertEquals("{\"note\":\"hello\"}", PizBufCodec.decodeDictionaryToJson((byte[]) decodedMeta.get("u")));

        // 2. Uncompressed [0x01]["bplist00"...] with absent data + 0-byte total -> immediate completion!
        String zeroUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
        byte[] zeroBplist = AppleBinaryPropertyList.encode(Map.of(
                "ids-message-resource-transfer-url", "file:///empty.txt",
                "ids-message-resource-transfer-total-bytes", 0L));
        byte[] zeroPayload = new byte[1 + zeroBplist.length];
        zeroPayload[0] = 0x01;
        System.arraycopy(zeroBplist, 0, zeroPayload, 1, zeroBplist.length);
        var zeroMsg = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER, 99, 7, 0, null, zeroUuid, null, zeroPayload, null);
        try (IdsResourceTransferStore.AppendResult zeroRes =
                     IdsResourceTransferStore.appendResource(zeroMsg, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES)) {
            assertNotNull(zeroRes.savedName);
            assertEquals(0L, Files.size(storeRoot.resolve(zeroRes.savedName)));
        } finally {
            zeroMsg.destroy();
        }

        // 3. Uncompressed [0x01]["bplist00"...] header-only (total > 0, absent data) + continuation at offset 0!
        String splitUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
        byte[] splitBplist = AppleBinaryPropertyList.encode(Map.of(
                "ids-message-resource-transfer-url", "file:///split.txt",
                "ids-message-resource-transfer-total-bytes", 5L));
        byte[] splitHdr = new byte[1 + splitBplist.length];
        splitHdr[0] = 0x01;
        System.arraycopy(splitBplist, 0, splitHdr, 1, splitBplist.length);
        var splitMsg0 = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER, 100, 7, 0, null, splitUuid, null, splitHdr, null);
        byte[] chunkAtZero = ByteBuffer.allocate(8 + 5).putLong(0L).put("HELLO".getBytes(StandardCharsets.US_ASCII)).array();
        var splitMsg1 = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER, 100, 7, 0, null, splitUuid, null, chunkAtZero, null);
        try (IdsResourceTransferStore.AppendResult r0 =
                     IdsResourceTransferStore.appendResource(splitMsg0, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES);
             IdsResourceTransferStore.AppendResult r1 =
                     IdsResourceTransferStore.appendResource(splitMsg1, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES)) {
            assertNull(r0.savedName);
            assertNotNull(r1.savedName);
            assertEquals("HELLO", new String(Files.readAllBytes(storeRoot.resolve(r1.savedName)), StandardCharsets.US_ASCII));
        } finally {
            splitMsg0.destroy();
            splitMsg1.destroy();
        }

        // 4. Resume 0x02 & Cancel 0x03 delete .partial and .meta cleanly
        IdsApplicationMessageAllocator.ResourceTransferAllocation cancelAlloc = allocator.allocateResourceTransfer();
        try (IdsResourceTransferSender sender = IdsResourceTransferSender.fromBytes(
                DEMO_APP, cancelAlloc, fileData, "resume.bin", Map.of("t", 1L), null)) {
            try (var f0 = sender.nextFrame()) {
                assertEquals(4000L, f0.bytesSentAfterFrame);
                var msg0 = new IdsSocketPairCodec.DataMessage(
                        IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                        f0.sequence, 7, 0, null, f0.messageUuid, null, f0.payload(), null);
                try (var r = IdsResourceTransferStore.appendResource(msg0, storeRoot, WatchConnectivitySession.MAX_FILE_BYTES)) {
                    assertNull(r.savedName);
                } finally {
                    msg0.destroy();
                }
            }
            assertTrue(sender.handleResume(0L));
            assertEquals(0L, sender.bytesSent());
            assertTrue(sender.handleResume(4000L));
            assertEquals(4000L, sender.bytesSent());
            try (var cancelFrame = sender.buildCancelFrame(3)) {
                assertArrayEquals(new byte[] {0x03, 0x03}, cancelFrame.payload());
                assertEquals(cancelAlloc.sequence, cancelFrame.sequence);
                assertEquals(cancelAlloc.messageUuid, cancelFrame.messageUuid);
            }
            assertTrue(IdsResourceTransferStore.cancel(cancelAlloc.messageUuid, storeRoot));
            assertFalse(Files.exists(storeRoot.resolve("native/" + cancelAlloc.messageUuid + ".partial")));
            assertFalse(Files.exists(storeRoot.resolve("native/" + cancelAlloc.messageUuid + ".meta")));
        }
        allocator.close();
    }

    @Test
    public void coordinatorEnforcesLaneClassSingleAppAckAndZeroDiskWriteForUnapprovedWcResource() throws Exception {
        Path filesRoot = temporary.newFolder("wc-coord-files").toPath();
        Path pairedSyncDir = temporary.newFolder("wc-paired-sync").toPath();
        java.io.File prevPairedDir = PairedSyncResourceStore.directory;
        PairedSyncResourceStore.setDirectoryForTesting(pairedSyncDir.toFile());
        IdsModernTestRig.ModernSide phoneSide = IdsModernTestRig.phone();
        IdsModernTestRig.ModernSide watchSide = IdsModernTestRig.watch();
        try {
            try (var start = phoneSide.coordinator.startControl();
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, start)) {
                assertTrue(p.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY) >= 1);
            }
            try (var classD = phoneSide.coordinator.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE);
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, classD)) {
                assertFalse(p.events.isEmpty());
            }
            try (var classC = phoneSide.coordinator.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE);
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, classC)) {
                assertFalse(p.events.isEmpty());
            }
            assertTrue(phoneSide.coordinator.dataLanesReadyForApplication());

            Path wcResRoot = filesRoot.resolve("wc-resources").resolve(PAIR.toString());
            phoneSide.coordinator.enableWatchConnectivity(wcResRoot, Set.of(DEMO_APP));

            // 1. Cross-class spoofing on 0x03: Class-C WC subService arriving on Class-D lane must be DROPPED!
            IdsModernSessionCoordinator.DataState phoneClassD =
                    phoneSide.coordinator.requireJoinedDataState(IdsApplicationRoute.forTopic(
                            IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE).serviceConnectorName.encode());
            IdsSocketPairCodec.ProtobufMessage spoofedSubOnD = new IdsSocketPairCodec.ProtobufMessage(
                    501, 1, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT),
                    DEMO_APP, WatchConnectivityProtoCodec.TYPE_REQUEST, false, new byte[] {0x08, 0x01}, null);
            IdsModernSessionCoordinator.OutputBuilder spoofOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassD, spoofedSubOnD, spoofOut);
                try (IdsModernSessionCoordinator.Output res = spoofOut.build()) {
                    assertTrue("Spoofed Class-C WC subService on Class-D lane must emit no PROTOBUF_RECEIVED",
                            res.events().stream().noneMatch(e -> e.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED));
                    assertTrue("Spoofed WC frame must not emit APP_ACK_SENT",
                            res.events().stream().noneMatch(e -> e.type == IdsModernSessionCoordinator.EventType.APP_ACK_SENT));
                }
            } finally {
                spoofedSubOnD.destroy();
            }

            // 2. Single-AppAck guarantee: WC protobuf with FLAG_WANTS_APP_ACK emits transport ACK_SENT ONLY (NO auto APP_ACK_SENT)!
            IdsModernSessionCoordinator.DataState phoneClassC =
                    phoneSide.coordinator.requireJoinedDataState(IdsApplicationRoute.forTopic(
                            IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE).serviceConnectorName.encode());
            String reqUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            IdsSocketPairCodec.ProtobufMessage wcMsg = new IdsSocketPairCodec.ProtobufMessage(
                    502, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, reqUuid, DEMO_APP, WatchConnectivityProtoCodec.TYPE_REQUEST, false,
                    new byte[] {0x08, 0x01}, null);
            IdsModernSessionCoordinator.OutputBuilder wcOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassC, wcMsg, wcOut);
                try (IdsModernSessionCoordinator.Output res = wcOut.build()) {
                    assertTrue("Expected transport ACK_SENT",
                            res.events().stream().anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.ACK_SENT));
                    assertTrue("Automatic APP_ACK_SENT MUST be suppressed for WC topics",
                            res.events().stream().noneMatch(e -> e.type == IdsModernSessionCoordinator.EventType.APP_ACK_SENT));
                    IdsModernSessionCoordinator.SessionEvent protoEvent = res.events().stream()
                            .filter(e -> e.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED)
                            .findFirst().orElseThrow();
                    assertEquals(IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                            protoEvent.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK);
                }
            } finally {
                wcMsg.destroy();
            }

            // Explicit sendWatchConnectivityAppAck routes subService directly to Class C without forTopic(subService)!
            try (IdsModernSessionCoordinator.Output ackOut =
                         phoneSide.coordinator.sendWatchConnectivityAppAck(DEMO_APP, reqUuid)) {
                assertTrue(ackOut.events().stream().anyMatch(e ->
                        e.type == IdsModernSessionCoordinator.EventType.APP_ACK_SENT
                                && DEMO_APP.equals(e.topic)
                                && reqUuid.equalsIgnoreCase(e.peerResponseIdentifier)));
            }

            // 3. Unapproved WC subService 0x16 MUST NOT touch disk (neither wc-resources nor wire-samples)!
            String unapprovedUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            byte[] unapprovedHeader = AppleBinaryPropertyList.encode(Map.of(
                    "ids-message-resource-transfer-url", "file:///secret.bin",
                    "ids-message-resource-transfer-total-bytes", 4L,
                    "ids-message-resource-transfer-data", new byte[] {1, 2, 3, 4}));
            byte[] unapprovedPayload = new byte[1 + unapprovedHeader.length];
            unapprovedPayload[0] = 0x01;
            System.arraycopy(unapprovedHeader, 0, unapprovedPayload, 1, unapprovedHeader.length);
            IdsSocketPairCodec.DataMessage unapprovedRes = new IdsSocketPairCodec.DataMessage(
                    IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                    503, 3, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    null, unapprovedUuid, OTHER_APP, unapprovedPayload, null);
            IdsModernSessionCoordinator.OutputBuilder unapprovedOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassC, unapprovedRes, unapprovedOut);
                try (IdsModernSessionCoordinator.Output res = unapprovedOut.build()) {
                    assertTrue("Expected WC_UNAPPROVED_RESOURCE event",
                            res.events().stream().anyMatch(e ->
                                    e.type == IdsModernSessionCoordinator.EventType.WC_UNAPPROVED_RESOURCE
                                            && OTHER_APP.equals(e.topic)
                                            && e.payloadLength() == 0));
                }
            } finally {
                unapprovedRes.destroy();
            }
            assertFalse("Unapproved WC 0x16 must NEVER create wc-resources files", Files.exists(wcResRoot));
            assertFalse("WC 0x16 must NEVER leak into wire-samples/",
                    Files.exists(pairedSyncDir.resolve("wire-samples")));
        } finally {
            phoneSide.coordinator.close();
            watchSide.coordinator.close();
            PairedSyncResourceStore.setDirectoryForTesting(prevPairedDir);
        }
    }

    @Test
    public void watchConnectivitySessionDrivesAllSixChannelsLifecycleTimeoutsAndLargeContext() throws Exception {
        Path filesRoot = temporary.newFolder("wc-session-files").toPath();
        IdsApplicationMessageAllocator allocator = new IdsApplicationMessageAllocator(new SecureRandom());
        long nowMono = 10_000L;
        long nowWall = 1_766_720_000_000L;

        try (WatchConnectivitySession session = new WatchConnectivitySession(PAIR, EPOCH, filesRoot)) {
            // 1. Set allowlist -> emits type=17 + type=5 (DaemonsClientsInformation)
            try (var step = session.setAllowlist(Set.of(DEMO_APP), true, nowWall)) {
                assertTrue(step.stateChanged);
                assertEquals(2, step.protobufs.size());
                assertEquals(WatchConnectivityProtoCodec.TYPE_INSTALLED_APPS_UPDATED, step.protobufs.get(0).protobufType);
                assertEquals(WatchConnectivityProtoCodec.TYPE_DAEMONS_CLIENTS_INFORMATION, step.protobufs.get(1).protobufType);
            }

            // 2. Class D FirstUnlockRequest -> FirstUnlockState(true); PairedSyncComplicationsStarted -> Ack(true)
            var unlockReqEvent = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 1, "nano-class-d",
                    IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE, null, null, 1, 1,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_REQUEST, false,
                    UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null,
                    new WatchConnectivityProtoCodec.FirstUnlockRequest(1).encode());
            try (unlockReqEvent; var step = session.onProtobufReceived(unlockReqEvent, nowMono, nowWall)) {
                assertEquals(1, step.appAcks.size());
                assertEquals(1, step.protobufs.size());
                assertEquals(WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE, step.protobufs.get(0).protobufType);
            }

            // 3. Watch DaemonsClientsInformation -> updates reachableApps and emits reachability event
            try (var info = WatchConnectivityProtoCodec.DaemonClientsInformation.forClients(
                    1, List.of(DEMO_APP, "com.apple.SystemApp"))) {
                var infoEvent = new IdsModernSessionCoordinator.SessionEvent(
                        IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 2, "nano-class-c",
                        IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE, null, null, 2, 1,
                        IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                        WatchConnectivityProtoCodec.TYPE_DAEMONS_CLIENTS_INFORMATION, false,
                        UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null, info.encode());
                try (infoEvent; var step = session.onProtobufReceived(infoEvent, nowMono, nowWall)) {
                    assertTrue(step.appAcks.isEmpty()); // FLAG_WANTS_APP_ACK == 0 -> ZERO AppAck!
                    assertEquals(1, step.events.size());
                    assertEquals("reachability", step.events.get(0).channel());
                    assertEquals(Boolean.TRUE, step.events.get(0).reachable());
                    assertEquals(List.of(DEMO_APP), session.snapshot(nowWall).reachableApps());
                }
            }

            // 4. Unapproved Watch app sends Request expecting reply -> 7018 CompanionAppNotInstalled + discoveredApps
            String unapprovedReqUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            try (var req = new WatchConnectivityProtoCodec.MessageRequest(
                    1, PizBufCodec.encodeJsonDictionary("{\"hi\":1}", 1024), true, true, true, null)) {
                var ev = new IdsModernSessionCoordinator.SessionEvent(
                        IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 2, "nano-class-c",
                        OTHER_APP, null, null, 3, 2, IdsSocketPairCodec.COMMAND_PROTOBUF,
                        IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                        WatchConnectivityProtoCodec.TYPE_REQUEST, false, unapprovedReqUuid, null, req.encode());
                try (ev; var step = session.onProtobufReceived(ev, nowMono, nowWall)) {
                    assertTrue(step.events.isEmpty());
                    assertEquals(1, step.protobufs.size());
                    assertEquals(WatchConnectivityProtoCodec.TYPE_RESPONSE, step.protobufs.get(0).protobufType);
                    assertEquals(unapprovedReqUuid, step.protobufs.get(0).peerResponseIdentifier);
                    try (var resp = WatchConnectivityProtoCodec.MessageResponse.decode(step.protobufs.get(0).payload())) {
                        assertEquals(WatchConnectivityProtoCodec.WC_ERROR_COMPANION_APP_NOT_INSTALLED, resp.errorCode);
                    }
                    assertEquals(List.of(OTHER_APP), session.snapshot(nowWall).discoveredApps());
                }
            }

            // 5. Outbound staged sendMessage with 15s reply timeout -> messageReply errorCode=7012
            Path stagingDir = filesRoot.resolve("wc-staging");
            Files.createDirectories(stagingDir);
            String tokenUuid = UUID.randomUUID().toString();
            String msgJsonB64 = java.util.Base64.getEncoder().encodeToString(
                    "{\"ping\":true}".getBytes(StandardCharsets.UTF_8));
            WatchConnectivityCodec.StagedCommand stagedMsg = new WatchConnectivityCodec.StagedCommand(
                    1, "sendMessage", DEMO_APP, "req-42", Boolean.TRUE, Boolean.TRUE,
                    msgJsonB64, null, null, null, null, null);
            byte[] stagedBytes = WatchConnectivityCodec.encodeStagedCommandUtf8(stagedMsg);
            Path stagedPath = stagingDir.resolve(tokenUuid + ".wc.json");
            Files.write(stagedPath, stagedBytes);
            String sha = WatchConnectivitySession.computeBytesSha256(stagedBytes);

            try (var step = session.handleSendStagedCommand(
                    new WatchConnectivityCodec.StagedRef(tokenUuid, sha),
                    allocator::allocateResourceTransfer, nowMono, nowWall)) {
                assertFalse("Staged .wc.json must be deleted after consumption", Files.exists(stagedPath));
                assertEquals(1, step.protobufs.size());
                session.registerOutboundMessageUuid(step.protobufs.get(0),
                        "AAAAAAAA-1111-4222-8333-444444444444", nowMono);
            }
            try (var timeoutStep = session.poll(nowMono + 15_001L, nowWall + 15_001L, true)) {
                assertEquals(1, timeoutStep.events.size());
                assertEquals("messageReply", timeoutStep.events.get(0).channel());
                assertEquals("req-42", timeoutStep.events.get(0).requestId());
                assertEquals(Integer.valueOf(WatchConnectivityProtoCodec.WC_ERROR_MESSAGE_REPLY_TIMED_OUT),
                        timeoutStep.events.get(0).errorCode());
            }

            // 6. Inbound > 64 KiB ApplicationContext stages privately under wc-resources/<pairId>/*.ctx.json
            String bigJson = "{\"blob\":\"" + "X".repeat(70_000) + "\"}";
            byte[] bigPiz = PizBufCodec.encodeJsonDictionary(bigJson, WatchConnectivityCodec.MAX_CONTEXT_BYTES);
            try (var ctx = new WatchConnectivityProtoCodec.ApplicationContext(1, bigPiz)) {
                var ctxEvent = new IdsModernSessionCoordinator.SessionEvent(
                        IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 2, "nano-class-c",
                        DEMO_APP, null, null, 4, 2, IdsSocketPairCodec.COMMAND_PROTOBUF,
                        IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                        WatchConnectivityProtoCodec.TYPE_APPLICATION_CONTEXT, false,
                        UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null, ctx.encode());
                try (ctxEvent; var step = session.onProtobufReceived(ctxEvent, nowMono, nowWall)) {
                    assertEquals(1, step.filesToPrepareAccess.size());
                    assertEquals(1, step.events.size());
                    WatchConnectivityCodec.Event ev = step.events.get(0);
                    assertEquals("applicationContext", ev.channel());
                    assertNull(ev.payloadB64());
                    assertNotNull(ev.stagedFilePath());
                    assertTrue(ev.stagedFilePath().endsWith(".ctx.json"));
                    assertEquals(bigJson, new String(
                            Files.readAllBytes(step.filesToPrepareAccess.get(0)), StandardCharsets.UTF_8));
                }
            }
        } finally {
            allocator.close();
        }
    }

    @Test
    public void combinedStateCodecMatchesFrozenSchemaOnlineAndOffline() {
        WatchConnectivityCodec.CombinedState offline = new WatchConnectivityCodec.CombinedState(
                1, PAIR, null, 0L, 1_766_720_000_000L, false, false,
                List.of(), List.of(), List.of(),
                List.of(new WatchConnectivityCodec.BindingInfo(
                        UUID.randomUUID().toString(), DEMO_APP, "Demo",
                        "com.example.androiddemo", "a".repeat(64), null, 1_766_720_000_000L, 0)),
                List.of(new WatchConnectivityCodec.PendingCallerInfo(
                        "com.example.newplugin", "b".repeat(64), DEMO_APP,
                        1_766_720_000_000L, 1_766_720_005_000L)),
                null);
        byte[] utf8 = WatchConnectivityCodec.encodeCombinedStateUtf8(offline);
        String json = new String(utf8, StandardCharsets.UTF_8);
        assertFalse("Offline state must omit epoch", json.contains("\"epoch\""));
        assertFalse("Android state must omit endpoint when null", json.contains("\"endpoint\""));
        WatchConnectivityCodec.CombinedState roundTripped = WatchConnectivityCodec.decodeCombinedStateUtf8(utf8);
        assertEquals(offline, roundTripped);
        assertTrue(roundTripped.toString().contains("bindings=1"));
        assertFalse("toString must redact bundle IDs", roundTripped.toString().contains(DEMO_APP));

        // Fix 2: displayName & pluginName aligned to <= 120 characters (matching Flutter 1:1)
        String ok120 = "Ж".repeat(120);
        WatchConnectivityCodec.BindingInfo maxLenBinding = new WatchConnectivityCodec.BindingInfo(
                UUID.randomUUID().toString(), DEMO_APP, ok120,
                "com.example.androiddemo", "a".repeat(64), ok120, 1_766_720_000_000L, 0);
        assertEquals(ok120, maxLenBinding.displayName());
        assertEquals(ok120, maxLenBinding.pluginName());
        assertThrows(IllegalArgumentException.class, () -> new WatchConnectivityCodec.BindingInfo(
                UUID.randomUUID().toString(), DEMO_APP, "a".repeat(121),
                "com.example.androiddemo", "a".repeat(64), null, 1_766_720_000_000L, 0));
        assertThrows(IllegalArgumentException.class, () -> new WatchConnectivityCodec.BindingInfo(
                UUID.randomUUID().toString(), DEMO_APP, null,
                "com.example.androiddemo", "a".repeat(64), "b".repeat(121), 1_766_720_000_000L, 0));
        assertThrows(IllegalArgumentException.class, () -> new WatchConnectivityCodec.BindingInfo(
                UUID.randomUUID().toString(), DEMO_APP, "\nhello",
                "com.example.androiddemo", "a".repeat(64), null, 1_766_720_000_000L, 0));
    }

    @Test
    public void transferIdentifierNormalizedAndCorruptedOrUnapprovedResourceEmitsZeroAppAcks() throws Exception {
        Path filesRoot = temporary.newFolder("wc-fix3-files").toPath();
        long nowMono = 20_000L;
        long nowWall = 1_766_720_100_000L;

        try (WatchConnectivitySession session = new WatchConnectivitySession(PAIR, EPOCH, filesRoot)) {
            try (var allowStep = session.setAllowlist(Set.of(DEMO_APP), false, nowWall)) {
                assertTrue(allowStep.stateChanged);
            }

            // 1. transferUserInfo (0x16 t=2) with empty "" transferIdentifier -> normalized to null + 1 AppAck
            String msgUuidEmpty = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            byte[] emptyIdProto = encodeUserInfoWithExplicitEmptyTransferId(
                    PizBufCodec.encodeJsonDictionary("{\"k\":\"empty\"}", 4096));
            String savedEmpty = writeStagedResourceFile(session.resourceDir(), msgUuidEmpty, "ui-empty.bin", emptyIdProto);
            byte[] t2Meta = AppleBinaryPropertyList.encode(Map.of("t", 2L));
            var emptyEv = resourceReceivedEvent(DEMO_APP, savedEmpty, "ui-empty.bin", 10, msgUuidEmpty, t2Meta);
            try (emptyEv; var step = session.onResourceReceived(emptyEv, nowWall)) {
                assertEquals(1, step.events.size());
                assertEquals("userInfo", step.events.get(0).channel());
                assertNull("Empty transferIdentifier must normalize to null", step.events.get(0).requestId());
                assertEquals(1, step.appAcks.size());
            }

            // 2. transferUserInfo (0x16 t=2) with 200-char transferIdentifier -> falls back to canonical messageUuid + 1 AppAck
            String msgUuidLong = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            String longId = "X".repeat(200);
            byte[] longIdProto;
            try (var ui = new WatchConnectivityProtoCodec.UserInfoTransfer(
                    1, PizBufCodec.encodeJsonDictionary("{\"k\":\"long\"}", 4096), longId)) {
                longIdProto = ui.encode();
            }
            String savedLong = writeStagedResourceFile(session.resourceDir(), msgUuidLong, "ui-long.bin", longIdProto);
            var longEv = resourceReceivedEvent(DEMO_APP, savedLong, "ui-long.bin", 11, msgUuidLong, t2Meta);
            try (longEv; var step = session.onResourceReceived(longEv, nowWall)) {
                assertEquals(1, step.events.size());
                assertEquals("userInfo", step.events.get(0).channel());
                assertEquals(msgUuidLong, step.events.get(0).requestId());
                assertEquals(1, step.appAcks.size());
            }

            // 3. transferCurrentComplicationUserInfo (type=9) with "" and 200-char transferIdentifier
            String compUuidEmpty = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            var compEmptyEv = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 2, "nano-class-c",
                    DEMO_APP, null, null, 12, 2,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                    WatchConnectivityProtoCodec.TYPE_USER_INFO_COMPLICATION, false,
                    compUuidEmpty, null, emptyIdProto);
            try (compEmptyEv; var step = session.onProtobufReceived(compEmptyEv, nowMono, nowWall)) {
                assertEquals(1, step.events.size());
                assertEquals("complicationUserInfo", step.events.get(0).channel());
                assertNull(step.events.get(0).requestId());
            }

            String compUuidLong = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            var compLongEv = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 2, "nano-class-c",
                    DEMO_APP, null, null, 13, 2,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                    WatchConnectivityProtoCodec.TYPE_USER_INFO_COMPLICATION, false,
                    compUuidLong, null, longIdProto);
            try (compLongEv; var step = session.onProtobufReceived(compLongEv, nowMono, nowWall)) {
                assertEquals(1, step.events.size());
                assertEquals("complicationUserInfo", step.events.get(0).channel());
                assertEquals(compUuidLong, step.events.get(0).requestId());
            }

            // 4. Control-char transferIdentifier without canonical fallback truncates & strips safely
            String sanitized = WatchConnectivitySession.normalizeTransferIdentifier("ab\ncd\0ef" + "z".repeat(200), null);
            assertNotNull(sanitized);
            assertEquals(128, sanitized.length());
            assertTrue(WatchConnectivityCodec.isSafeToken(sanitized, 128));

            // 5. Corrupted onResourceReceived MUST emit 0 events AND 0 appAcks!
            String corruptUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            String savedCorrupt = writeStagedResourceFile(
                    session.resourceDir(), corruptUuid, "corrupt.bin", new byte[] {(byte) 0xff, (byte) 0xfe, 0x01});
            var corruptEv = resourceReceivedEvent(DEMO_APP, savedCorrupt, "corrupt.bin", 14, corruptUuid, t2Meta);
            try (corruptEv; var step = session.onResourceReceived(corruptEv, nowWall)) {
                assertTrue("Corrupted resource must emit 0 events", step.events.isEmpty());
                assertTrue("Corrupted resource must emit 0 appAcks", step.appAcks.isEmpty());
            }

            // 6. Unapproved onResourceReceived MUST emit 0 events AND 0 appAcks!
            String unapprovedUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
            var unapprovedEv = resourceReceivedEvent(
                    OTHER_APP, "native/" + unapprovedUuid + "-x.bin", "x.bin", 15, unapprovedUuid, t2Meta);
            try (unapprovedEv; var step = session.onResourceReceived(unapprovedEv, nowWall)) {
                assertTrue("Unapproved resource must emit 0 events", step.events.isEmpty());
                assertTrue("Unapproved resource must emit 0 appAcks", step.appAcks.isEmpty());
            }
        }
    }

    @Test
    public void snapshotReportsWatchFirstUnlockedStateTransitions() throws Exception {
        Path filesRoot = temporary.newFolder("wc-fix4-files").toPath();
        long nowMono = 30_000L;
        long nowWall = 1_766_720_200_000L;

        try (WatchConnectivitySession session = new WatchConnectivitySession(PAIR, EPOCH, filesRoot)) {
            assertFalse("watchFirstUnlocked should start false before Watch reports",
                    session.snapshot(nowWall).firstUnlocked());

            // Watch reports FirstUnlockState(true) -> snapshot().firstUnlocked() == true
            var unlockTrueEv = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 1, "nano-class-d",
                    IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE, null, null, 20, 1,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                    WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE, false,
                    UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null,
                    new WatchConnectivityProtoCodec.FirstUnlockState(1, true).encode());
            try (unlockTrueEv; var step = session.onProtobufReceived(unlockTrueEv, nowMono, nowWall)) {
                assertTrue(step.stateChanged);
                assertTrue(session.snapshot(nowWall).firstUnlocked());
            }

            // Watch reports FirstUnlockState(false) -> snapshot().firstUnlocked() changes to false
            var unlockFalseEv = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 1, "nano-class-d",
                    IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE, null, null, 21, 1,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                    WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE, false,
                    UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null,
                    new WatchConnectivityProtoCodec.FirstUnlockState(1, false).encode());
            try (unlockFalseEv; var step = session.onProtobufReceived(unlockFalseEv, nowMono + 100L, nowWall + 100L)) {
                assertTrue(step.stateChanged);
                assertFalse(session.snapshot(nowWall + 100L).firstUnlocked());
            }

            // Watch reports FirstUnlockState(true) again -> snapshot().firstUnlocked() returns true
            var unlockTrueAgainEv = new IdsModernSessionCoordinator.SessionEvent(
                    IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED, 1, "nano-class-d",
                    IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE, null, null, 22, 1,
                    IdsSocketPairCodec.COMMAND_PROTOBUF, 0,
                    WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE, false,
                    UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), null,
                    new WatchConnectivityProtoCodec.FirstUnlockState(1, true).encode());
            try (unlockTrueAgainEv; var step = session.onProtobufReceived(unlockTrueAgainEv, nowMono + 200L, nowWall + 200L)) {
                assertTrue(step.stateChanged);
                assertTrue(session.snapshot(nowWall + 200L).firstUnlocked());
            }
        }
    }

    @Test
    public void revocationCleansAwaitingAppAckAndRepliesAndStaleAwaitingAppAckExpiresAndCountsTowardCap()
            throws Exception {
        Path filesRoot = temporary.newFolder("wc-fix5-files").toPath();
        IdsApplicationMessageAllocator allocator = new IdsApplicationMessageAllocator(new SecureRandom());
        long nowMono = 40_000L;
        long nowWall = 1_766_720_300_000L;

        try (WatchConnectivitySession session = new WatchConnectivitySession(PAIR, EPOCH, filesRoot)) {
            try (var allowStep = session.setAllowlist(Set.of(DEMO_APP, OTHER_APP), false, nowWall)) {
                assertTrue(allowStep.stateChanged);
            }

            // (a) Queue an outbound transferFile, pump its final chunk into awaitingAppAckTransfers,
            //     then revoke DEMO_APP -> staged .wc.bin deleted, 0x03 cancel emitted, 0x02 Resume CANNOT resurrect!
            Path stagedBinA = stageOutboundTransferFile(session, DEMO_APP, "hello-a".getBytes(StandardCharsets.UTF_8),
                    allocator, nowMono, nowWall);
            assertTrue(Files.exists(stagedBinA));
            String transferIdA;
            try (var pumpStep = session.poll(nowMono, nowWall, true)) {
                assertEquals(1, pumpStep.resourceFrames.size());
                assertTrue(pumpStep.resourceFrames.get(0).finalChunk);
                transferIdA = pumpStep.resourceFrames.get(0).messageUuid;
            }
            assertEquals(1, session.snapshot(nowWall).activeTransfers().size());

            // (b) Also register an outbound reply-expecting sendMessage for DEMO_APP
            stageOutboundSendMessage(session, DEMO_APP, "req-revoked",
                    "BBBBBBBB-1111-4222-8333-444444444444", allocator, nowMono, nowWall);

            // Revoke DEMO_APP (keep OTHER_APP)
            try (var revokeStep = session.setAllowlist(Set.of(OTHER_APP), true, nowWall + 500L)) {
                assertTrue(revokeStep.stateChanged);
                assertEquals("Revoking app with transfer in awaitingAppAckTransfers must emit 0x03 cancel",
                        1, revokeStep.resourceFrames.size());
                assertArrayEquals(new byte[] {0x03, 0x03}, revokeStep.resourceFrames.get(0).payload());
                assertEquals(transferIdA, revokeStep.resourceFrames.get(0).messageUuid);
            }
            assertFalse("Staged .wc.bin must be deleted on revocation", Files.exists(stagedBinA));
            assertTrue(session.snapshot(nowWall + 500L).activeTransfers().isEmpty());

            // 0x02 Resume MUST NOT resurrect the revoked transfer!
            try (var resumeStep = session.onResourceResumeRequested(transferIdA, 0L, nowWall + 600L)) {
                assertTrue(resumeStep.resourceFrames.isEmpty());
                assertTrue(resumeStep.events.isEmpty());
            }
            assertFalse("Revoked transfer must not resume into activeOutboundTransfers",
                    session.hasActiveFileStreaming());

            // Poll past 15s -> revoked pendingOutboundReplies MUST NOT fire 7012 timeout!
            try (var pollAfterRevoke = session.poll(nowMono + 20_000L, nowWall + 20_000L, true)) {
                assertTrue("Revoked pendingOutboundReplies must not emit 7012 timeout",
                        pollAfterRevoke.events.isEmpty());
            }

            // (c) Combined cap: fill all 8 slots in awaitingAppAckTransfers -> 9th transfer MUST fail!
            List<Path> eightBins = new ArrayList<>();
            long capMono = nowMono + 25_000L;
            long capWall = nowWall + 25_000L;
            for (int i = 0; i < WatchConnectivitySession.MAX_CONCURRENT_OUTBOUND_TRANSFERS; i++) {
                Path bin = stageOutboundTransferFile(session, OTHER_APP,
                        ("payload-" + i).getBytes(StandardCharsets.UTF_8), allocator, capMono, capWall);
                eightBins.add(bin);
                try (var p = session.poll(capMono, capWall, true)) {
                    assertEquals(1, p.resourceFrames.size());
                    assertTrue(p.resourceFrames.get(0).finalChunk);
                }
            }
            assertFalse("All 8 transfers moved to awaitingAppAckTransfers", session.hasActiveFileStreaming());
            assertEquals(8, session.snapshot(capWall).activeTransfers().size());

            // 9th transfer must be rejected with IllegalStateException!
            assertThrows(IllegalStateException.class, () -> stageOutboundTransferFile(
                    session, OTHER_APP, "ninth".getBytes(StandardCharsets.UTF_8), allocator, capMono, capWall));

            // (d) Poll after 120_000 ms -> all 8 stale awaitingAppAckTransfers expire, emit 0x03 cancel +
            //     transferFinished(7017), close senders, and delete staged .wc.bin files!
            try (var expireStep = session.poll(
                    capMono + WatchConnectivitySession.AWAITING_APP_ACK_TIMEOUT_MS,
                    capWall + WatchConnectivitySession.AWAITING_APP_ACK_TIMEOUT_MS,
                    true)) {
                assertTrue(expireStep.stateChanged);
                assertEquals(8, expireStep.resourceFrames.size());
                assertEquals(8, expireStep.events.size());
                for (int i = 0; i < 8; i++) {
                    assertArrayEquals(new byte[] {0x03, 0x03}, expireStep.resourceFrames.get(i).payload());
                    assertEquals("transferFinished", expireStep.events.get(i).channel());
                    assertEquals(Integer.valueOf(WatchConnectivityProtoCodec.WC_ERROR_TRANSFER_TIMED_OUT),
                            expireStep.events.get(i).errorCode());
                }
            }
            for (Path bin : eightBins) {
                assertFalse("Expired awaitingAppAckTransfer must delete staged .wc.bin", Files.exists(bin));
            }
            assertTrue(session.snapshot(capWall + 120_000L).activeTransfers().isEmpty());
        } finally {
            allocator.close();
        }
    }

    @Test
    public void dotFilenameEmptyPathSegmentsRejectedAndResourceParentDirsAre0700() throws Exception {
        // Fix 6a: "." rejected in WatchConnectivityCodec.isSafeFileName and IdsResourceTransferStore
        assertFalse(WatchConnectivityCodec.isSafeFileName("."));
        assertFalse(WatchConnectivityCodec.isSafeFileName(".."));
        assertTrue(WatchConnectivityCodec.isSafeFileName("a.txt"));

        // Fix 6b: isSafeRelativeResourcePath rejects empty segments, ".", "..", leading/trailing "/"
        assertTrue(WatchConnectivityCodec.isSafeRelativeResourcePath("native/11111111-photo.jpg"));
        assertTrue(WatchConnectivityCodec.isSafeRelativeResourcePath("11111111.ctx.json"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("native//a"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("/native/a"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("native/a/"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("."));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("./a"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("native/."));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("native/./a"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath("native/../a"));
        assertFalse(WatchConnectivityCodec.isSafeRelativeResourcePath(".."));

        Path filesRoot = temporary.newFolder("wc-fix6-files").toPath();
        Path pairResDir = filesRoot.resolve("wc-resources").resolve(PAIR.toString());

        // Reject "." filename in IdsResourceTransferStore
        String dotUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
        byte[] dotBplist = AppleBinaryPropertyList.encode(Map.of(
                "ids-message-resource-transfer-url", "file:///.",
                "ids-message-resource-transfer-total-bytes", 1L,
                "ids-message-resource-transfer-data", new byte[] {42}));
        byte[] dotPayload = new byte[1 + dotBplist.length];
        dotPayload[0] = 0x01;
        System.arraycopy(dotBplist, 0, dotPayload, 1, dotBplist.length);
        var dotMsg = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER, 88, 7, 0, null, dotUuid, null, dotPayload, null);
        try {
            assertThrows(IllegalArgumentException.class, () -> IdsResourceTransferStore.appendResource(
                    dotMsg, pairResDir, WatchConnectivitySession.MAX_FILE_BYTES));
        } finally {
            dotMsg.destroy();
        }

        // Fix 6c: Valid resource creates wc-resources, <pairId>, and native with 0700 on POSIX!
        String okUuid = UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT);
        byte[] okBplist = AppleBinaryPropertyList.encode(Map.of(
                "ids-message-resource-transfer-url", "file:///ok.txt",
                "ids-message-resource-transfer-total-bytes", 2L,
                "ids-message-resource-transfer-data", new byte[] {'O', 'K'}));
        byte[] okPayload = new byte[1 + okBplist.length];
        okPayload[0] = 0x01;
        System.arraycopy(okBplist, 0, okPayload, 1, okBplist.length);
        var okMsg = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER, 89, 7, 0, null, okUuid, null, okPayload, null);
        try (IdsResourceTransferStore.AppendResult res =
                     IdsResourceTransferStore.appendResource(okMsg, pairResDir, WatchConnectivitySession.MAX_FILE_BYTES)) {
            assertNotNull(res.savedName);
        } finally {
            okMsg.destroy();
        }
        if (DurableFileIo.supportsPosix(pairResDir)) {
            Set<java.nio.file.attribute.PosixFilePermission> mode0700 =
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
            assertEquals("wc-resources must be 0700", mode0700,
                    Files.getPosixFilePermissions(filesRoot.resolve("wc-resources")));
            assertEquals("wc-resources/<pairId> must be 0700", mode0700,
                    Files.getPosixFilePermissions(pairResDir));
            assertEquals("wc-resources/<pairId>/native must be 0700", mode0700,
                    Files.getPosixFilePermissions(pairResDir.resolve("native")));
        }
    }

    @Test
    public void outboundWcResourceRegistersActiveTopicForTopiclessResumeCancelAndAppAck() throws Exception {
        Path filesRoot = temporary.newFolder("wc-fix7-files").toPath();
        IdsModernTestRig.ModernSide phoneSide = IdsModernTestRig.phone();
        IdsModernTestRig.ModernSide watchSide = IdsModernTestRig.watch();
        IdsApplicationMessageAllocator allocator = new IdsApplicationMessageAllocator(new SecureRandom());
        try {
            try (var start = phoneSide.coordinator.startControl();
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, start)) {
                assertTrue(p.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY) >= 1);
            }
            try (var classD = phoneSide.coordinator.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE);
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, classD)) {
                assertFalse(p.events.isEmpty());
            }
            try (var classC = phoneSide.coordinator.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE);
                 var p = IdsModernTestRig.pump(phoneSide, watchSide, classC)) {
                assertFalse(p.events.isEmpty());
            }

            Path wcResRoot = filesRoot.resolve("wc-resources").resolve(PAIR.toString());
            phoneSide.coordinator.enableWatchConnectivity(wcResRoot, Set.of(DEMO_APP));

            IdsModernSessionCoordinator.DataState phoneClassC =
                    phoneSide.coordinator.requireJoinedDataState(IdsApplicationRoute.forTopic(
                            IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE).serviceConnectorName.encode());

            // Send outbound WC 0x16 frame BEFORE any Watch ServiceMap 0x27 for DEMO_APP
            IdsApplicationMessageAllocator.ResourceTransferAllocation alloc1 = allocator.allocateResourceTransfer();
            try (IdsResourceTransferSender sender = IdsResourceTransferSender.fromBytes(
                    DEMO_APP, alloc1, new byte[8500], "outbound.bin", Map.of("t", 1L), null);
                 IdsResourceTransferSender.OutboundFrame firstFrame = sender.nextFrame();
                 IdsModernSessionCoordinator.Output sentOut =
                         phoneSide.coordinator.sendWatchConnectivityResourceFrame(firstFrame)) {
                assertFalse(sentOut.events().isEmpty());
                assertEquals(DEMO_APP, phoneSide.coordinator.activeWcResourceTopics.get(alloc1.messageUuid));
            }

            // Inbound Watch 0x02 Resume WITHOUT inline topic and with unmapped streamId=99 -> resolves to DEMO_APP!
            IdsSocketPairCodec.DataMessage resumeMsg = new IdsSocketPairCodec.DataMessage(
                    IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                    alloc1.sequence, 99, 0, null, alloc1.messageUuid, null,
                    IdsResourceTransferSender.buildResumePayload(4000L), null);
            IdsModernSessionCoordinator.OutputBuilder resumeOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassC, resumeMsg, resumeOut);
                try (IdsModernSessionCoordinator.Output res = resumeOut.build()) {
                    IdsModernSessionCoordinator.SessionEvent ev = res.events().stream()
                            .filter(e -> e.type == IdsModernSessionCoordinator.EventType.RESOURCE_RESUME_REQUESTED)
                            .findFirst().orElseThrow();
                    assertEquals(DEMO_APP, ev.topic);
                    assertEquals(4000L, ev.resourceOffset);
                    assertEquals(DEMO_APP, phoneSide.coordinator.activeWcResourceTopics.get(alloc1.messageUuid));
                }
            } finally {
                resumeMsg.destroy();
            }

            // Inbound Watch 0x03 Cancel WITHOUT inline topic -> resolves to DEMO_APP AND removes map entry!
            IdsSocketPairCodec.DataMessage cancelMsg = new IdsSocketPairCodec.DataMessage(
                    IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                    alloc1.sequence, 99, 0, null, alloc1.messageUuid, null,
                    IdsResourceTransferSender.buildCancelPayload(3), null);
            IdsModernSessionCoordinator.OutputBuilder cancelOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassC, cancelMsg, cancelOut);
                try (IdsModernSessionCoordinator.Output res = cancelOut.build()) {
                    IdsModernSessionCoordinator.SessionEvent ev = res.events().stream()
                            .filter(e -> e.type == IdsModernSessionCoordinator.EventType.RESOURCE_CANCELLED)
                            .findFirst().orElseThrow();
                    assertEquals(DEMO_APP, ev.topic);
                    assertFalse("0x03 Cancel must remove activeWcResourceTopics entry",
                            phoneSide.coordinator.activeWcResourceTopics.containsKey(alloc1.messageUuid));
                }
            } finally {
                cancelMsg.destroy();
            }

            // Second outbound WC 0x16 -> inbound topicless AppAck removes activeWcResourceTopics entry & resolves DEMO_APP!
            IdsApplicationMessageAllocator.ResourceTransferAllocation alloc2 = allocator.allocateResourceTransfer();
            try (IdsResourceTransferSender sender2 = IdsResourceTransferSender.fromBytes(
                    DEMO_APP, alloc2, new byte[] {1, 2, 3}, "ack.bin", Map.of("t", 1L), null);
                 IdsResourceTransferSender.OutboundFrame frame2 = sender2.nextFrame();
                 IdsModernSessionCoordinator.Output sentOut2 =
                         phoneSide.coordinator.sendWatchConnectivityResourceFrame(frame2)) {
                assertEquals(DEMO_APP, phoneSide.coordinator.activeWcResourceTopics.get(alloc2.messageUuid));
            }
            IdsSocketPairCodec.AppAckMessage ackMsg = new IdsSocketPairCodec.AppAckMessage(
                    702, 99, alloc2.messageUuid, null);
            IdsModernSessionCoordinator.OutputBuilder ackOut = new IdsModernSessionCoordinator.OutputBuilder();
            try {
                phoneSide.coordinator.dataChannelEngine.processSocketPairMessage(phoneClassC, ackMsg, ackOut);
                try (IdsModernSessionCoordinator.Output res = ackOut.build()) {
                    IdsModernSessionCoordinator.SessionEvent ev = res.events().stream()
                            .filter(e -> e.type == IdsModernSessionCoordinator.EventType.APP_ACK_RECEIVED)
                            .findFirst().orElseThrow();
                    assertEquals(DEMO_APP, ev.topic);
                    assertEquals(alloc2.messageUuid, ev.peerResponseIdentifier);
                    assertFalse("AppAck must remove activeWcResourceTopics entry",
                            phoneSide.coordinator.activeWcResourceTopics.containsKey(alloc2.messageUuid));
                }
            } finally {
                ackMsg.destroy();
            }
        } finally {
            allocator.close();
            phoneSide.coordinator.close();
            watchSide.coordinator.close();
        }
    }

    private static IdsModernSessionCoordinator.SessionEvent resourceReceivedEvent(
            String topic,
            String savedName,
            String fileName,
            long sequence,
            String msgUuid,
            byte[] metaBplist) {
        IdsSocketPairCodec.DataMessage msg = new IdsSocketPairCodec.DataMessage(
                IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                sequence, 2, IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                null, msgUuid, topic, new byte[0], null);
        try {
            return IdsModernSessionCoordinator.SessionEvent.resourceReceived(
                    2, "nano-class-c", topic, msg, savedName, fileName, 0L, metaBplist);
        } finally {
            msg.destroy();
        }
    }

    private static byte[] encodeUserInfoWithExplicitEmptyTransferId(byte[] clientPiz) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x08); // field 1 varint: version = 1
        out.write(0x01);
        out.write(0x12); // field 2 bytes: clientData
        writeVarint(out, clientPiz.length);
        out.writeBytes(clientPiz);
        out.write(0x1a); // field 3 string: transferIdentifier = "" (length 0)
        out.write(0x00);
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7f) != 0) {
            out.write((v & 0x7f) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    private static String writeStagedResourceFile(Path resourceDir, String msgUuid, String fileName, byte[] data)
            throws Exception {
        Path nativeDir = resourceDir.resolve("native");
        Files.createDirectories(nativeDir);
        String name = msgUuid + "-" + fileName;
        Files.write(nativeDir.resolve(name), data);
        return "native/" + name;
    }

    private static Path stageOutboundTransferFile(
            WatchConnectivitySession session,
            String commId,
            byte[] fileBytes,
            IdsApplicationMessageAllocator allocator,
            long nowMono,
            long nowWall) throws Exception {
        Path stagingDir = session.stagingDir();
        Files.createDirectories(stagingDir);
        String fileToken = UUID.randomUUID().toString();
        Path binPath = stagingDir.resolve(fileToken + ".wc.bin");
        Files.write(binPath, fileBytes);
        String fileSha = WatchConnectivitySession.computeBytesSha256(fileBytes);
        String cmdToken = UUID.randomUUID().toString();
        WatchConnectivityCodec.StagedCommand cmd = new WatchConnectivityCodec.StagedCommand(
                1, "transferFile", commId, null, null, null, null,
                null, fileToken, fileSha, "item.bin", null);
        byte[] cmdBytes = WatchConnectivityCodec.encodeStagedCommandUtf8(cmd);
        Path cmdPath = stagingDir.resolve(cmdToken + ".wc.json");
        Files.write(cmdPath, cmdBytes);
        String cmdSha = WatchConnectivitySession.computeBytesSha256(cmdBytes);
        try (var step = session.handleSendStagedCommand(
                new WatchConnectivityCodec.StagedRef(cmdToken, cmdSha),
                allocator::allocateResourceTransfer,
                nowMono,
                nowWall)) {
            assertTrue(step.stateChanged);
        }
        return binPath;
    }

    private static void stageOutboundSendMessage(
            WatchConnectivitySession session,
            String commId,
            String clientReqId,
            String idsMsgUuid,
            IdsApplicationMessageAllocator allocator,
            long nowMono,
            long nowWall) throws Exception {
        Path stagingDir = session.stagingDir();
        Files.createDirectories(stagingDir);
        String cmdToken = UUID.randomUUID().toString();
        String b64 = java.util.Base64.getEncoder().encodeToString("{\"q\":1}".getBytes(StandardCharsets.UTF_8));
        WatchConnectivityCodec.StagedCommand cmd = new WatchConnectivityCodec.StagedCommand(
                1, "sendMessage", commId, clientReqId, Boolean.TRUE, Boolean.TRUE,
                b64, null, null, null, null, null);
        byte[] cmdBytes = WatchConnectivityCodec.encodeStagedCommandUtf8(cmd);
        Files.write(stagingDir.resolve(cmdToken + ".wc.json"), cmdBytes);
        String cmdSha = WatchConnectivitySession.computeBytesSha256(cmdBytes);
        try (var step = session.handleSendStagedCommand(
                new WatchConnectivityCodec.StagedRef(cmdToken, cmdSha),
                allocator::allocateResourceTransfer,
                nowMono,
                nowWall)) {
            assertEquals(1, step.protobufs.size());
            session.registerOutboundMessageUuid(step.protobufs.get(0), idsMsgUuid, nowMono);
        }
    }
}
