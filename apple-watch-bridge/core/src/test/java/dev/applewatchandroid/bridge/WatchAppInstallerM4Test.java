package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

/**
 * Comprehensive unit & transport-isolation tests for Phase M4 (:core):
 * AcxSocketFramer, StreamableZipReader, WatchAppPackageValidator, AppConduitInstallSession,
 * AppConduitProfileSession, AppSyncConduitCodec T=6/7/8/9/12/13, WatchHardwareProperties UDID,
 * and dedicated raw-stream cross-lane isolation / teardown safety.
 */
public final class WatchAppInstallerM4Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String TEST_UDID = "00008310-001A2B3C4D5E6F78";
    private static final String OTHER_UDID = "00008310-9999888877776666";

    @Test
    public void acxSocketFramerRoundTripsAndDiscardsPingsAndEnforces256KiBCap() {
        byte[] plistFrame = AcxSocketFramer.encodePlist(Map.of("T", 1L, "WI", "com.example.watch", "P", Boolean.TRUE));
        assertEquals(AcxSocketFramer.TYPE_PLIST, plistFrame[0] & 0xFF);
        int declaredLen = WatchAppPackageValidator.readU32Le(plistFrame, 1);
        assertEquals(plistFrame.length - 5, declaredLen);

        byte[] dataChunk = new byte[1024];
        Arrays.fill(dataChunk, (byte) 0x5A);
        byte[] dataFrame = AcxSocketFramer.encodeData(dataChunk, 0, dataChunk.length);
        assertEquals(0, AcxSocketFramer.encodeData(dataChunk, 0, 0).length);
        byte[] ping = AcxSocketFramer.encodePing();
        assertArrayEquals(new byte[] {0x03, 0, 0, 0, 0}, ping);
        byte[] shutdown = AcxSocketFramer.encodeShutdown();
        assertArrayEquals(new byte[] {0x04, 0, 0, 0, 0}, shutdown);

        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.writeBytes(ping);
        wire.writeBytes(plistFrame);
        wire.writeBytes(ping);
        wire.writeBytes(dataFrame);
        wire.writeBytes(shutdown);
        byte[] combined = wire.toByteArray();

        try (AcxSocketFramer.Decoder decoder = new AcxSocketFramer.Decoder()) {
            List<AcxSocketFramer.Frame> decoded = new ArrayList<>();
            // Feed byte-by-byte / small slices to verify incremental buffering.
            for (int i = 0; i < combined.length; i += 7) {
                int end = Math.min(combined.length, i + 7);
                decoded.addAll(decoder.push(Arrays.copyOfRange(combined, i, end)));
            }
            assertEquals("Ping must be discarded silently", 3, decoded.size());
            assertEquals(AcxSocketFramer.TYPE_PLIST, decoded.get(0).type);
            Map<?, ?> dict = (Map<?, ?>) AppleBinaryPropertyList.decode(decoded.get(0).payload());
            assertEquals(1L, dict.get("T"));
            assertEquals("com.example.watch", dict.get("WI"));
            assertEquals(AcxSocketFramer.TYPE_DATA, decoded.get(1).type);
            assertArrayEquals(dataChunk, decoded.get(1).payload());
            assertEquals(AcxSocketFramer.TYPE_SHUTDOWN, decoded.get(2).type);
            assertEquals(0, decoded.get(2).payloadLength());
            for (AcxSocketFramer.Frame f : decoded) f.close();
        }

        // Oversized > 256 KiB and non-zero ping length must fail closed.
        assertThrows(IllegalArgumentException.class,
                () -> AcxSocketFramer.encodeData(new byte[AcxSocketFramer.MAX_PAYLOAD_BYTES + 1], 0,
                        AcxSocketFramer.MAX_PAYLOAD_BYTES + 1));
        try (AcxSocketFramer.Decoder badDecoder = new AcxSocketFramer.Decoder()) {
            assertThrows(IllegalArgumentException.class,
                    () -> badDecoder.push(new byte[] {0x03, 1, 0, 0, 0, 0x00}));
        }
        try (AcxSocketFramer.Decoder overDecoder = new AcxSocketFramer.Decoder()) {
            int tooBig = AcxSocketFramer.MAX_PAYLOAD_BYTES + 1;
            byte[] badHeader = new byte[] {
                    0x02,
                    (byte) (tooBig & 0xFF),
                    (byte) ((tooBig >>> 8) & 0xFF),
                    (byte) ((tooBig >>> 16) & 0xFF),
                    (byte) ((tooBig >>> 24) & 0xFF)
            };
            assertThrows(IllegalArgumentException.class, () -> overDecoder.push(badHeader));
        }
    }

    @Test
    public void streamableZipReaderEmitsExactAppleSzFormatWithMetaInfPermsSzExtraClearedBit3AndSentinel()
            throws Exception {
        Path tmp = Files.createTempDirectory("watch-sz-");
        try {
            // Create a nested WatchKit 2 IPA using Java ZipOutputStream (which sets LFH bit 3 and omits dir entries!).
            Path ipa = tmp.resolve("nested_wk2.ipa");
            writeNestedWatchKit2Ipa(ipa, true, TEST_UDID, "2099-01-01T00:00:00Z");

            WatchAppPackageValidator.InspectionResult inspection =
                    WatchAppPackageValidator.inspect(ipa, TEST_UDID);
            assertEquals("com.example.nested.watchkitapp", inspection.bundleId());
            assertEquals("Nested Watch", inspection.displayName());
            assertEquals("2.4", inspection.shortVersion());
            assertTrue(inspection.watchKit2());
            assertEquals(WatchAppPackageValidator.ProfileUdidStatus.MATCHED, inspection.profileUdidStatus());
            assertTrue(inspection.hasEmbeddedProfile());

            // Verify Stage 2 full Streamable ZIP layout down to individual bytes!
            byte[] fullStream;
            long declaredPayloadRecords;
            long declaredUncompressed;
            try (StreamableZipReader reader = StreamableZipReader.forFullApp(ipa, inspection)) {
                declaredPayloadRecords = reader.payloadRecordCount();
                declaredUncompressed = reader.totalUncompressedBytes();
                fullStream = drainReader(reader, 16 * 1024);
                assertEquals(reader.totalStreamBytes(), fullStream.length);
            }

            // Must end with exact 4-byte sentinel 50 4B 01 02.
            assertArrayEquals(new byte[] {0x50, 0x4B, 0x01, 0x02},
                    Arrays.copyOfRange(fullStream, fullStream.length - 4, fullStream.length));

            // Parse every emitted LFH sequentially from offset 0 until sentinel!
            List<String> emittedPaths = new ArrayList<>();
            Map<String, byte[]> extrasByPath = new LinkedHashMap<>();
            Map<String, Integer> flagsByPath = new LinkedHashMap<>();
            Map<?, ?> zipMetadata = null;
            int pos = 0;
            int end = fullStream.length - 4;
            while (pos < end) {
                assertEquals("Expected LFH signature at offset " + pos,
                        0x04034B50, WatchAppPackageValidator.readU32Le(fullStream, pos));
                int flags = WatchAppPackageValidator.readU16Le(fullStream, pos + 6);
                assertEquals("LFH bit 3 (data descriptor) MUST be cleared", 0, flags & 0x0008);
                int method = WatchAppPackageValidator.readU16Le(fullStream, pos + 8);
                assertTrue("Only method 0 or 8 permitted", method == 0 || method == 8);
                long compSize = WatchAppPackageValidator.readU32LeUnsigned(fullStream, pos + 18);
                int nameLen = WatchAppPackageValidator.readU16Le(fullStream, pos + 26);
                int extraLen = WatchAppPackageValidator.readU16Le(fullStream, pos + 28);
                String name = new String(fullStream, pos + 30, nameLen, StandardCharsets.UTF_8);
                byte[] extra = Arrays.copyOfRange(fullStream, pos + 30 + nameLen, pos + 30 + nameLen + extraLen);
                int dataStart = pos + 30 + nameLen + extraLen;
                byte[] body = Arrays.copyOfRange(fullStream, dataStart, dataStart + (int) compSize);
                emittedPaths.add(name);
                extrasByPath.put(name, extra);
                flagsByPath.put(name, flags);
                if ("META-INF/com.apple.ZipMetadata.plist".equals(name)) {
                    assertEquals("ZipMetadata.plist must be stored uncompressed (method 0)", 0, method);
                    zipMetadata = (Map<?, ?>) AppleBinaryPropertyList.decode(body);
                }
                pos = dataStart + (int) compSize;
            }
            assertEquals("Records must land cleanly at 4-byte sentinel", end, pos);

            // Verify Record 0 & Record 1
            assertEquals("META-INF/", emittedPaths.get(0));
            assertEquals("META-INF/com.apple.ZipMetadata.plist", emittedPaths.get(1));
            assertNotNull(zipMetadata);
            assertEquals(2L, zipMetadata.get("Version"));
            assertEquals(declaredPayloadRecords, zipMetadata.get("RecordCount"));
            assertEquals((long) (emittedPaths.size() - 2), zipMetadata.get("RecordCount"));
            assertEquals(declaredUncompressed, zipMetadata.get("TotalUncompressedBytes"));
            assertEquals(0x81A4L, zipMetadata.get("StandardFilePerms"));
            assertEquals(0x41EDL, zipMetadata.get("StandardDirectoryPerms"));
            assertEquals(Boolean.FALSE, zipMetadata.get("IncludesAppleDouble"));

            // Verify synthesized parent dirs in strict parent-before-child order & re-rooting from Watch/
            int idxPayload = emittedPaths.indexOf("Payload/");
            int idxApp = emittedPaths.indexOf("Payload/NestedWatch.app/");
            int idxPlugins = emittedPaths.indexOf("Payload/NestedWatch.app/PlugIns/");
            int idxAppex = emittedPaths.indexOf("Payload/NestedWatch.app/PlugIns/Ext.appex/");
            int idxMainExec = emittedPaths.indexOf("Payload/NestedWatch.app/NestedWatch");
            int idxExtExec = emittedPaths.indexOf("Payload/NestedWatch.app/PlugIns/Ext.appex/Ext");
            assertEquals(2, idxPayload);
            assertTrue(idxPayload < idxApp && idxApp < idxPlugins && idxPlugins < idxAppex);
            assertTrue(idxApp < idxMainExec && idxAppex < idxExtExec);

            // Verify Apple 6-byte "SZ" extra field for 0x81ED Mach-O executables!
            byte[] expectedExecSz = new byte[] {0x53, 0x5A, 0x02, 0x00, (byte) 0xED, (byte) 0x81};
            assertArrayEquals("Main executable must carry SZ 0x81ED extra field",
                    expectedExecSz, extrasByPath.get("Payload/NestedWatch.app/NestedWatch"));
            assertArrayEquals("Extension executable must carry SZ 0x81ED extra field",
                    expectedExecSz, extrasByPath.get("Payload/NestedWatch.app/PlugIns/Ext.appex/Ext"));
            assertEquals("Standard 0644 Info.plist should omit SZ extra field",
                    0, extrasByPath.get("Payload/NestedWatch.app/Info.plist").length);

            // Verify Stage 1 placeholder omits executables and stays tiny.
            try (StreamableZipReader placeholder = StreamableZipReader.forPlaceholder(ipa, inspection)) {
                byte[] phBytes = drainReader(placeholder, 4096);
                assertArrayEquals(new byte[] {0x50, 0x4B, 0x01, 0x02},
                        Arrays.copyOfRange(phBytes, phBytes.length - 4, phBytes.length));
                String phAscii = new String(phBytes, StandardCharsets.ISO_8859_1);
                assertTrue(phAscii.contains("Payload/NestedWatch.app/Info.plist"));
                assertFalse("Placeholder must not include main Mach-O executable",
                        phAscii.contains("Payload/NestedWatch.app/NestedWatch"));
            }
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    public void packageValidatorChecksMachOXmlDoctypeUdidAndRejectsSymlinksTraversalAndUnsigned() throws Exception {
        Path tmp = Files.createTempDirectory("watch-val-");
        try {
            // Standalone arm64 + XML DOCTYPE plist + UDID mismatch vs enterprise.
            Path standalone = tmp.resolve("standalone.ipa");
            writeStandaloneXmlIpa(standalone, machO64Arm64(), buildMobileProvision(OTHER_UDID, false, "2099-01-01T00:00:00Z"));
            WatchAppPackageValidator.InspectionResult mismatch =
                    WatchAppPackageValidator.inspect(standalone, TEST_UDID);
            assertEquals(WatchAppPackageValidator.ProfileUdidStatus.MISMATCH, mismatch.profileUdidStatus());
            assertFalse(mismatch.watchKit2());

            // arm64_32 32-bit Mach-O + Enterprise profile.
            Path arm6432Ipa = tmp.resolve("arm64_32.ipa");
            writeStandaloneXmlIpa(arm6432Ipa, machO32Arm64_32(), buildMobileProvision(null, true, "2099-01-01T00:00:00Z"));
            WatchAppPackageValidator.InspectionResult enterprise =
                    WatchAppPackageValidator.inspect(arm6432Ipa, TEST_UDID);
            assertEquals(WatchAppPackageValidator.ProfileUdidStatus.ENTERPRISE, enterprise.profileUdidStatus());

            // Universal FAT_MAGIC containing arm64_32 slice.
            Path fatIpa = tmp.resolve("fat.ipa");
            writeStandaloneXmlIpa(fatIpa, machOFatArm64And32(), null);
            WatchAppPackageValidator.InspectionResult noProfile =
                    WatchAppPackageValidator.inspect(fatIpa, TEST_UDID);
            assertEquals(WatchAppPackageValidator.ProfileUdidStatus.NONE, noProfile.profileUdidStatus());

            // Reject x86_64 simulator binary!
            Path x86Ipa = tmp.resolve("x86.ipa");
            writeStandaloneXmlIpa(x86Ipa, machO64X86_64(), null);
            WatchAppPackageValidator.ValidationException badArch = assertThrows(
                    WatchAppPackageValidator.ValidationException.class,
                    () -> WatchAppPackageValidator.inspect(x86Ipa, TEST_UDID));
            assertEquals("INVALID_ARCHITECTURE", badArch.errorCode);

            // Reject expired embedded provisioning profile!
            Path expiredIpa = tmp.resolve("expired.ipa");
            writeStandaloneXmlIpa(expiredIpa, machO64Arm64(),
                    buildMobileProvision(TEST_UDID, false, "2020-01-01T00:00:00Z"));
            WatchAppPackageValidator.ValidationException expEx = assertThrows(
                    WatchAppPackageValidator.ValidationException.class,
                    () -> WatchAppPackageValidator.inspect(expiredIpa, TEST_UDID));
            assertEquals("PROFILE_EXPIRED", expEx.errorCode);

            // Reject XML plist with internal DTD subset (XXE defense).
            Path xxeIpa = tmp.resolve("xxe.ipa");
            writeCustomInfoPlistIpa(xxeIpa,
                    "<?xml version=\"1.0\"?>\n<!DOCTYPE plist [ <!ENTITY xxe SYSTEM \"file:///etc/passwd\"> ]>\n<plist version=\"1.0\"><dict/></plist>");
            assertThrows(IOException.class, () -> WatchAppPackageValidator.inspect(xxeIpa, TEST_UDID));

            // Reject path traversal (`..`).
            Path traversal = tmp.resolve("traversal.ipa");
            writeRawZipWithCustomEntry(traversal, "Payload/../evil.txt", 0100644, new byte[] {1, 2, 3});
            WatchAppPackageValidator.ValidationException travEx = assertThrows(
                    WatchAppPackageValidator.ValidationException.class,
                    () -> WatchAppPackageValidator.inspect(traversal, TEST_UDID));
            assertEquals("PATH_TRAVERSAL", travEx.errorCode);

            // Reject Unix symlink entry (0120777).
            Path symlinkZip = tmp.resolve("symlink.ipa");
            writeRawZipWithCustomEntry(symlinkZip, "Payload/App.app/link", 0120777, "/etc/passwd".getBytes(StandardCharsets.UTF_8));
            WatchAppPackageValidator.ValidationException symEx = assertThrows(
                    WatchAppPackageValidator.ValidationException.class,
                    () -> WatchAppPackageValidator.inspect(symlinkZip, TEST_UDID));
            assertEquals("SYMLINK_NOT_ALLOWED", symEx.errorCode);
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    public void installSessionDrivesFullTwoStageFlowCancelResetAndChannelClose() throws Exception {
        Path tmp = Files.createTempDirectory("watch-inst-");
        try {
            // 1. Full two-stage P=true -> P=false -> COMPLETED flow!
            Path ipa = tmp.resolve("app1.ipa");
            writeStandaloneXmlIpa(ipa, machO64Arm64(), buildMobileProvision(TEST_UDID, false, "2099-01-01T00:00:00Z"));
            WatchAppPackageValidator.InspectionResult insp = WatchAppPackageValidator.inspect(ipa, TEST_UDID);
            String installId = UUID.randomUUID().toString();
            AppConduitInstallSession session = new AppConduitInstallSession(
                    PAIR, EPOCH, installId, ipa, insp, 1L, 1_000L, 1_750_000_000_000L);
            try {
                assertEquals(WatchAppInstallCodec.State.OPENING_CHANNEL, session.snapshot().state());

                // Join -> Stage 1 T=1 (P=true)
                try (AppConduitInstallSession.StepOutput step = session.onChannelJoined(1_100L, 1_750_000_000_100L)) {
                    assertTrue(step.snapshotChanged);
                    assertEquals(1, step.rawFramesToSend().size());
                    Map<?, ?> t1 = decodeSingleAcxPlist(step.rawFramesToSend().get(0));
                    assertEquals(1L, t1.get("T"));
                    assertEquals(Boolean.TRUE, t1.get("P"));
                    assertEquals(Boolean.TRUE, t1.get("UI"));
                    assertEquals("com.example.standalone.watch", t1.get("WI"));
                }
                assertEquals(WatchAppInstallCodec.State.STAGE1_PLACEHOLDER, session.snapshot().state());

                // Watch T=2 (ER=0) -> pump Stage 1 chunks until EOF
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)), 1_200L, 1_750_000_000_200L)) {
                    assertTrue(session.isActivelyStreaming());
                }
                int stage1Chunks = 0;
                while (session.isActivelyStreaming()) {
                    try (AppConduitInstallSession.StepOutput p = session.poll(1_300L, 1_750_000_000_300L, true, 0L)) {
                        stage1Chunks += p.rawFramesToSend().size();
                    }
                }
                assertTrue("Must emit Stage 1 StreamingZip chunks", stage1Chunks > 0);

                // Watch T=3 (ER=0) -> Phone sends Stage 1 T=4 (SE={}, PD={})
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)), 1_400L, 1_750_000_000_400L)) {
                    assertEquals(1, s.rawFramesToSend().size());
                    Map<?, ?> t4 = decodeSingleAcxPlist(s.rawFramesToSend().get(0));
                    assertEquals(4L, t4.get("T"));
                    assertEquals(Map.of(), t4.get("PD"));
                }

                // Watch T=6 (ER=0) -> Stage 1 complete -> Phone immediately sends Stage 2 T=1 (P=false)!
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)), 1_500L, 1_750_000_000_500L)) {
                    assertTrue(s.snapshotChanged);
                    assertEquals(1, s.rawFramesToSend().size());
                    Map<?, ?> t1Stage2 = decodeSingleAcxPlist(s.rawFramesToSend().get(0));
                    assertEquals(1L, t1Stage2.get("T"));
                    assertEquals(Boolean.FALSE, t1Stage2.get("P"));
                }
                assertEquals(WatchAppInstallCodec.State.STAGE2_TRANSFERRING, session.snapshot().state());

                // Watch T=2 (ER=0) -> pump Stage 2 chunks
                session.onRawBytes(AcxSocketFramer.encodePlist(Map.of("T", 2L, "ER", 0L)),
                        1_600L, 1_750_000_000_600L).close();
                int stage2Chunks = 0;
                while (session.isActivelyStreaming()) {
                    try (AppConduitInstallSession.StepOutput p = session.poll(1_700L, 1_750_000_000_700L, true, 0L)) {
                        stage2Chunks += p.rawFramesToSend().size();
                    }
                }
                assertTrue(stage2Chunks > 0);

                // Watch T=3 (ER=0) -> Phone sends Stage 2 T=4 containing embedded.mobileprovision in PD!
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 3L, "ER", 0L)), 1_800L, 1_750_000_000_800L)) {
                    assertEquals(1, s.rawFramesToSend().size());
                    Map<?, ?> t4Stage2 = decodeSingleAcxPlist(s.rawFramesToSend().get(0));
                    assertEquals(4L, t4Stage2.get("T"));
                    Map<?, ?> pd = (Map<?, ?>) t4Stage2.get("PD");
                    assertTrue("Stage 2 T=4 must include embedded.mobileprovision",
                            pd.containsKey("embedded.mobileprovision"));
                    assertEquals(WatchAppInstallCodec.State.STAGE2_INSTALLING, session.snapshot().state());
                }

                // Watch T=5 progress -> progress advances
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 5L, "PG", 0.5)), 2_200L, 1_750_000_001_200L)) {
                    assertTrue(session.snapshot().progress() >= 0.70);
                }

                // Watch T=6 (ER=0) -> COMPLETED + 0x04 Shutdown + staged .ipa deleted!
                try (AppConduitInstallSession.StepOutput s = session.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 0L)), 2_500L, 1_750_000_001_500L)) {
                    assertEquals(WatchAppInstallCodec.State.COMPLETED, session.snapshot().state());
                    assertEquals(1.0, session.snapshot().progress(), 0.001);
                    assertEquals(1, s.rawFramesToSend().size());
                    assertArrayEquals(AcxSocketFramer.encodeShutdown(), s.rawFramesToSend().get(0));
                    assertFalse("Staged .ipa must be deleted on completion", Files.exists(ipa));
                }

                // Poll with 0 unacked bytes -> triggers clean raw stream close!
                try (AppConduitInstallSession.StepOutput drain = session.poll(2_600L, 1_750_000_001_600L, true, 0L)) {
                    assertTrue(drain.closeChannel);
                    assertTrue(session.isTerminal());
                }
            } finally {
                session.destroy();
            }

            // 2. Cancel T=7 -> T=8 flow!
            Path ipa2 = tmp.resolve("app2.ipa");
            writeStandaloneXmlIpa(ipa2, machO64Arm64(), null);
            AppConduitInstallSession cancelSess = new AppConduitInstallSession(
                    PAIR, EPOCH, UUID.randomUUID().toString(), ipa2,
                    WatchAppPackageValidator.inspect(ipa2, null), 10L, 5_000L, 1_750_000_005_000L);
            try {
                cancelSess.onChannelJoined(5_100L, 1_750_000_005_100L).close();
                try (AppConduitInstallSession.StepOutput c = cancelSess.requestCancel(5_200L, 1_750_000_005_200L)) {
                    assertEquals(WatchAppInstallCodec.State.CANCELLING, cancelSess.snapshot().state());
                    Map<?, ?> t7 = decodeSingleAcxPlist(c.rawFramesToSend().get(0));
                    assertEquals(7L, t7.get("T"));
                }
                try (AppConduitInstallSession.StepOutput ack = cancelSess.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 8L, "ER", 6L)), 5_300L, 1_750_000_005_300L)) {
                    assertEquals(WatchAppInstallCodec.State.CANCELLED, cancelSess.snapshot().state());
                    assertFalse(Files.exists(ipa2));
                }
            } finally {
                cancelSess.destroy();
            }

            // 3. T=9 Reset + RAW_STREAM_CLOSED handling!
            Path ipa3 = tmp.resolve("app3.ipa");
            writeStandaloneXmlIpa(ipa3, machO64Arm64(), null);
            AppConduitInstallSession resetSess = new AppConduitInstallSession(
                    PAIR, EPOCH, UUID.randomUUID().toString(), ipa3,
                    WatchAppPackageValidator.inspect(ipa3, null), 20L, 6_000L, 1_750_000_006_000L);
            try {
                resetSess.onChannelJoined(6_100L, 1_750_000_006_100L).close();
                try (AppConduitInstallSession.StepOutput r = resetSess.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 9L, "ER", 17L)), 6_200L, 1_750_000_006_200L)) {
                    assertTrue(r.abortChannel);
                    assertEquals(WatchAppInstallCodec.State.FAILED, resetSess.snapshot().state());
                    assertEquals(Long.valueOf(17L), resetSess.snapshot().errorCode());
                    assertFalse(Files.exists(ipa3));
                }
            } finally {
                resetSess.destroy();
            }

            Path ipa4 = tmp.resolve("app4.ipa");
            writeStandaloneXmlIpa(ipa4, machO64Arm64(), null);
            AppConduitInstallSession closedSess = new AppConduitInstallSession(
                    PAIR, EPOCH, UUID.randomUUID().toString(), ipa4,
                    WatchAppPackageValidator.inspect(ipa4, null), 30L, 7_000L, 1_750_000_007_000L);
            try {
                closedSess.onChannelJoined(7_100L, 1_750_000_007_100L).close();
                try (AppConduitInstallSession.StepOutput c = closedSess.onChannelClosed(7_200L, 1_750_000_007_200L)) {
                    assertTrue(c.snapshotChanged);
                    assertEquals(WatchAppInstallCodec.State.FAILED, closedSess.snapshot().state());
                    assertFalse(Files.exists(ipa4));
                }
            } finally {
                closedSess.destroy();
            }
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    public void appSyncProfileCodecAndHardwarePropertiesUdidRedaction() {
        // WatchHardwareProperties 3-arg backward compat + 4-arg UDID + redaction.
        WatchHardwareProperties.Properties legacy =
                new WatchHardwareProperties.Properties("G99SERIAL1", "aa:bb:cc:dd:ee:01", "11:22:33:44:55:02");
        assertNull(legacy.udid());
        WatchHardwareProperties.Properties withUdid =
                new WatchHardwareProperties.Properties(null, null, null, TEST_UDID);
        WatchHardwareProperties.Properties merged = legacy.merge(withUdid);
        assertEquals(TEST_UDID, merged.udid());
        assertEquals("G99SERIAL1", merged.serialNumber());
        assertFalse(merged.toString().contains(TEST_UDID));
        WatchHardwareProperties.Properties roundTripped =
                WatchHardwareProperties.decodeJson(WatchHardwareProperties.encodeJson(merged));
        assertEquals(merged, roundTripped);

        // AppSyncConduitCodec T=6/7, 8/9, 12/13 + metadata-only describeInbound (zero PX keys/values!).
        byte[] profileBytes = buildMobileProvision(TEST_UDID, false, "2099-01-01T00:00:00Z");
        byte[] t6 = AppSyncConduitCodec.encodeInstallProfile(profileBytes);
        assertEquals(6, AppSyncConduitCodec.peekMessageType(t6));

        byte[] t7Ok = AppleBinaryPropertyList.encode(Map.of("T", 7L));
        assertTrue(AppSyncConduitCodec.decodeInstallProfileResponse(t7Ok).isSuccess());
        byte[] t7Err = AppleBinaryPropertyList.encode(Map.of("T", 7L, "E", 17L, "MISE", -402620395L));
        AppSyncConduitCodec.InstallProfileResponse r7 = AppSyncConduitCodec.decodeInstallProfileResponse(t7Err);
        assertFalse(r7.isSuccess());
        assertEquals(Long.valueOf(-402620395L), r7.misErrorCode());

        byte[] t8 = AppSyncConduitCodec.encodeFetchProfiles(null);
        assertEquals(8, AppSyncConduitCodec.peekMessageType(t8));

        String profUuid = "99999999-8888-4777-8666-555555555555";
        byte[] t9 = AppleBinaryPropertyList.encode(Map.of(
                "T", 9L,
                "PX", Map.of(profUuid, profileBytes)));
        String described = AppSyncConduitCodec.describeInbound(t9);
        assertTrue("Expected PXCount=1 in describeInbound: " + described, described.contains("PXCount=1"));
        assertFalse("describeInbound must NEVER leak profile UUID", described.contains(profUuid));
        assertFalse("describeInbound must NEVER leak UDID", described.contains(TEST_UDID));

        AppSyncConduitCodec.FetchProfilesResponse r9 =
                AppSyncConduitCodec.decodeFetchProfilesResponse(t9, 1_750_000_000_000L);
        assertTrue(r9.isSuccess());
        assertEquals(1, r9.profiles().size());
        assertEquals("Test Watch Profile", r9.profiles().get(0).name());
        assertEquals("Test Team", r9.profiles().get(0).teamName());
        assertFalse(r9.profiles().get(0).expired());

        byte[] t12 = AppSyncConduitCodec.encodeRemoveProfile(profUuid);
        assertEquals(12, AppSyncConduitCodec.peekMessageType(t12));
        byte[] t13 = AppleBinaryPropertyList.encode(Map.of("T", 13L));
        assertTrue(AppSyncConduitCodec.decodeRemoveProfileResponse(t13).isSuccess());
    }

    @Test
    public void dedicatedRawStreamCrossLaneIsolationSafeCloseWaitAbortAndNoPoisoning() {
        SecureRandom random = new SecureRandom(new byte[] {1, 2, 3, 4});
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        try (IdsModernSessionCoordinator phone = new IdsModernSessionCoordinator(
                random, 100L, localD, remoteD, localC, remoteC,
                "11111111-1111-4111-8111-111111111111", true);
             IdsModernSessionCoordinator watch = new IdsModernSessionCoordinator(
                     random, 200L, remoteD, localD, remoteC, localC,
                     "22222222-2222-4222-8222-222222222222", true)) {
            phone.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());
            watch.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());

            pumpIds(phone, watch, phone.startControl());
            pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
            pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
            assertTrue(phone.dataLanesReadyForApplication());

            // Sending on an unopened raw stream MUST NOT poison the session!
            try (IdsModernSessionCoordinator.Output unopened =
                         phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, new byte[] {1, 2, 3})) {
                assertTrue(unopened.events().stream()
                        .anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));
            }
            assertTrue("Session must remain healthy after recoverable raw-stream send error",
                    phone.dataLanesReadyForApplication());

            // Open dedicated appconduit.v2 raw stream via SetupChannel (0x02) -> joins without double-receiveSetup!
            List<IdsModernSessionCoordinator.SessionEvent> phoneEvents = new ArrayList<>();
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
            pumpIdsCollect(phone, watch, phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME),
                    phoneEvents, watchEvents);
            assertTrue("Phone raw stream must join", phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertTrue("Watch raw stream must join", watch.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertTrue(phoneEvents.stream().anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_JOINED));

            // Stale/duplicate SetupChannel reply must be ignored without poisoning or reopening.
            IdsControlChannelCodec.SetupChannelMessage staleReply = new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    61314,
                    1026,
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), // wrong forLocalGuid!
                    "account",
                    IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE,
                    "domain",
                    null);
            pumpIds(watch, phone, watch.sendControlMessage(staleReply));
            assertTrue(phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));

            // Bidirectional raw bytes flow isolated from localdelivery.
            byte[] marker = "ACX-ISOLATED-BYTES".getBytes(StandardCharsets.US_ASCII);
            watchEvents.clear();
            pumpIdsCollect(phone, watch,
                    phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, marker),
                    phoneEvents, watchEvents);
            boolean receivedMarker = false;
            for (IdsModernSessionCoordinator.SessionEvent ev : watchEvents) {
                if (ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED
                        && IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE.equals(ev.topic)
                        && Arrays.equals(marker, ev.payload())) {
                    receivedMarker = true;
                }
            }
            assertTrue("Watch must receive raw stream bytes on appconduit.v2", receivedMarker);

            // Close dedicated raw stream cleanly -> Watch observes RAW_STREAM_CLOSED, and Phone can reopen!
            watchEvents.clear();
            pumpIdsCollect(phone, watch,
                    phone.closeDedicatedRawStream(AppConduitInstallSession.CONNECTOR_SERVICE, false),
                    phoneEvents, watchEvents);
            assertFalse(phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertTrue(watchEvents.stream().anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));

            // Verify abortDedicatedService clears outgoingByService when aborted mid-handshake!
            // Deliver SetupChannel request + reply to trigger Phone's outgoing NWSC SYN, then abort BEFORE TCP completes.
            try (IdsModernSessionCoordinator.Output openReq =
                         phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME)) {
                assertFalse(openReq.packets().isEmpty());
                // Deliver SetupChannel request to Watch -> Watch sends SetupChannel reply (and may start TCP).
                for (IdsModernSessionCoordinator.RoutedPacket pkt : openReq.packets()) {
                    try (IdsModernSessionCoordinator.Output watchReply = watch.accept(pkt.dataClass, pkt.clearIpv6Packet())) {
                        // Feed ONLY the Control TCP packets back to Phone (skipping any Watch SYN to 61314)
                        // so Phone enters outgoingByService for appconduit.v2 without completing TCP!
                        for (IdsModernSessionCoordinator.RoutedPacket wp : watchReply.packets()) {
                            byte[] ip = wp.clearIpv6Packet();
                            int dstPort = ((ip[42] & 0xFF) << 8) | (ip[43] & 0xFF);
                            int srcPort = ((ip[40] & 0xFF) << 8) | (ip[41] & 0xFF);
                            boolean isTcpSynOnly = ((ip[53] & 0x12) == 0x02);
                            if (isTcpSynOnly && (dstPort == 61314 || srcPort == 61314)) {
                                continue;
                            }
                            try (IdsModernSessionCoordinator.Output phoneStep = phone.accept(wp.dataClass, ip)) {
                                // Phone has now opened an outgoing NWSC connection (in outgoingByService) but it isn't joined yet.
                                assertFalse(phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
                                // Deliver Control ACK back to Watch so Control TCP seq stays in sync.
                                for (IdsModernSessionCoordinator.RoutedPacket pp : phoneStep.packets()) {
                                    byte[] pip = pp.clearIpv6Packet();
                                    boolean pSynOnly = ((pip[53] & 0x12) == 0x02);
                                    if (!pSynOnly) {
                                        watch.accept(pp.dataClass, pip).close();
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // Abort on Phone (clears outgoingByService + sends CloseChannel to Watch) and pump teardown.
            phoneEvents.clear();
            pumpIdsCollect(phone, watch,
                    phone.closeDedicatedRawStream(AppConduitInstallSession.CONNECTOR_SERVICE, true),
                    phoneEvents, watchEvents);
            assertTrue(phoneEvents.stream()
                    .anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));
            // Second full open must join cleanly (no "IDS service already has an outgoing or active connection")!
            pumpIds(phone, watch, phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME));
            assertTrue("Reopen after abort must join cleanly",
                    phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));

            // Verify sendDedicatedApplication rejects non-dedicated connectionId and sendApplication never
            // falls back to a dedicated raw-stream connection!
            assertThrows(IllegalStateException.class,
                    () -> phone.transport.sendDedicatedApplication(999_999L, new byte[] {1}));
            // Verify safe CLOSE_WAIT / hasPendingSend teardown never throws!
            Ipv6TcpStream stream = Ipv6TcpStream.passiveEstablished(localD, remoteD, 40000, 61314, 100L, 200L);
            try {
                // Send large payload to populate pendingSend (window is 65535 -> 70000 leaves queued pending bytes).
                List<byte[]> segs = stream.send(new byte[70_000]);
                assertTrue("Expected pending send bytes when > peerWindow", stream.hasPendingSend());
                stream.abortOutput();
                assertFalse(stream.hasPendingSend());
                byte[] fin = stream.closeOutput();
                assertNotNull(fin);
                for (byte[] s : segs) Arrays.fill(s, (byte) 0);
            } finally {
                stream.close();
            }
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
        }
    }

    // -------------------------------------------------------------------------
    // Stage 5b regression tests (Fixes 1, 2, 3b, 4, 6)
    // -------------------------------------------------------------------------

    @Test
    public void unsigned32BitMisErrorCodesNormalizeToSignedInt32AndRejectOutOfRange() throws Exception {
        long unsignedMise = 0xE8008015L; // 3892346901L -> -402620395L
        long expectedSigned = -402620395L;
        byte[] expectedFourByteMarker = new byte[] {0x12, (byte) 0xE8, 0x00, (byte) 0x80, 0x15};

        // 1. Raw bplist T=7 / T=9 / T=13 carrying 4-byte unsigned integer 0x12 E8 00 80 15 for MISE.
        byte[] t7Raw = AppleBinaryPropertyList.encode(Map.of("T", 7L, "E", 17L, "MISE", unsignedMise));
        assertTrue("Encoded T=7 bplist must contain exact 4-byte unsigned marker 12 E8 00 80 15",
                containsSubarray(t7Raw, expectedFourByteMarker));
        AppSyncConduitCodec.InstallProfileResponse r7 = AppSyncConduitCodec.decodeInstallProfileResponse(t7Raw);
        assertFalse(r7.isSuccess());
        assertEquals(Long.valueOf(expectedSigned), r7.misErrorCode());

        byte[] t9Raw = AppleBinaryPropertyList.encode(Map.of("T", 9L, "MISE", unsignedMise));
        assertTrue("Encoded T=9 bplist must contain exact 4-byte unsigned marker 12 E8 00 80 15",
                containsSubarray(t9Raw, expectedFourByteMarker));
        AppSyncConduitCodec.FetchProfilesResponse r9 =
                AppSyncConduitCodec.decodeFetchProfilesResponse(t9Raw, 1_750_000_000_000L);
        assertFalse(r9.isSuccess());
        assertEquals(Long.valueOf(expectedSigned), r9.misErrorCode());

        byte[] t13Raw = AppleBinaryPropertyList.encode(Map.of("T", 13L, "E", 17L, "MISE", unsignedMise));
        assertTrue("Encoded T=13 bplist must contain exact 4-byte unsigned marker 12 E8 00 80 15",
                containsSubarray(t13Raw, expectedFourByteMarker));
        AppSyncConduitCodec.RemoveProfileResponse r13 = AppSyncConduitCodec.decodeRemoveProfileResponse(t13Raw);
        assertFalse(r13.isSuccess());
        assertEquals(Long.valueOf(expectedSigned), r13.misErrorCode());

        // ProfilesError round-trips normalized signed int32 cleanly and rejects out-of-int32 bounds.
        WatchAppInstallCodec.ProfilesSnapshot profSnap = new WatchAppInstallCodec.ProfilesSnapshot(
                WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, 1_750_000_000_000L, true, List.of(),
                new WatchAppInstallCodec.ProfilesError("install", 17L, r7.misErrorCode()));
        assertEquals(profSnap, WatchAppInstallCodec.decodeProfilesJson(
                WatchAppInstallCodec.encodeProfilesJson(profSnap)));
        assertThrows(IllegalArgumentException.class,
                () -> new WatchAppInstallCodec.ProfilesError("install", 17L, unsignedMise));
        assertThrows(IllegalArgumentException.class,
                () -> new WatchAppInstallCodec.ProfilesError("install", 17L, (long) Integer.MIN_VALUE - 1L));
        assertThrows(IllegalArgumentException.class,
                () -> new WatchAppInstallCodec.ProfilesError("install", 17L, (long) Integer.MAX_VALUE + 1L));

        // Values outside int32 and outside uint32 are omitted (null) by AppSyncConduitCodec.
        byte[] t7Overflow = AppleBinaryPropertyList.encode(Map.of("T", 7L, "E", 17L, "MISE", 0x1_0000_0000L));
        assertNull(AppSyncConduitCodec.decodeInstallProfileResponse(t7Overflow).misErrorCode());
        byte[] t13Underflow = AppleBinaryPropertyList.encode(
                Map.of("T", 13L, "E", 17L, "MISE", (long) Integer.MIN_VALUE - 1L));
        assertNull(AppSyncConduitCodec.decodeRemoveProfileResponse(t13Underflow).misErrorCode());

        // 2. AppConduitInstallSession T=6 IE NSKeyedArchiver with 4-byte unsigned NSCode (top-level & underlying).
        Path tmp = Files.createTempDirectory("watch-mise-");
        try {
            // 2a. Top-level MIInstallerErrorDomain NSCode = 0xE8008015 (4-byte unsigned bplist int).
            Path ipa1 = tmp.resolve("app_top_mise.ipa");
            writeStandaloneXmlIpa(ipa1, machO64Arm64(), null);
            byte[] ieTop = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver",
                    "$version", 100000L,
                    "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)),
                    "$objects", List.of(
                            "$null",
                            Map.of(
                                    "NSDomain", new AppleBinaryPropertyList.Uid(2),
                                    "NSCode", unsignedMise,
                                    "NSUserInfo", new AppleBinaryPropertyList.Uid(3)),
                            "MIInstallerErrorDomain",
                            Map.of(
                                    "NS.keys", List.of(new AppleBinaryPropertyList.Uid(4)),
                                    "NS.objects", List.of(new AppleBinaryPropertyList.Uid(5))),
                            "NSLocalizedDescription",
                            "A valid provisioning profile for this executable was not found.")));
            assertTrue("Encoded IE archive must contain exact 4-byte unsigned marker 12 E8 00 80 15",
                    containsSubarray(ieTop, expectedFourByteMarker));

            AppConduitInstallSession sess1 = new AppConduitInstallSession(
                    PAIR, EPOCH, UUID.randomUUID().toString(), ipa1,
                    WatchAppPackageValidator.inspect(ipa1, null), 1L, 1_000L, 1_750_000_000_000L);
            try {
                sess1.onChannelJoined(1_100L, 1_750_000_000_100L).close();
                sess1.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 17L, "IE", ieTop)),
                        1_200L, 1_750_000_000_200L).close();
                WatchAppInstallCodec.InstallSnapshot snap1 = sess1.snapshot();
                assertEquals(WatchAppInstallCodec.State.FAILED, snap1.state());
                assertEquals(Long.valueOf(expectedSigned), snap1.misErrorCode());
                assertEquals(snap1, WatchAppInstallCodec.decodeInstallJson(
                        WatchAppInstallCodec.encodeInstallJson(snap1)));
            } finally {
                sess1.destroy();
            }

            // 2b. NSUnderlyingError MISDomain NSCode = 0xE8008015 (4-byte unsigned bplist int).
            Path ipa2 = tmp.resolve("app_under_mise.ipa");
            writeStandaloneXmlIpa(ipa2, machO64Arm64(), null);
            byte[] ieUnder = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver",
                    "$version", 100000L,
                    "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)),
                    "$objects", List.of(
                            "$null",
                            Map.of(
                                    "NSDomain", new AppleBinaryPropertyList.Uid(2),
                                    "NSCode", 13L,
                                    "NSUserInfo", new AppleBinaryPropertyList.Uid(3)),
                            "ACXErrorDomain",
                            Map.of(
                                    "NS.keys", List.of(new AppleBinaryPropertyList.Uid(4)),
                                    "NS.objects", List.of(new AppleBinaryPropertyList.Uid(5))),
                            "NSUnderlyingError",
                            Map.of(
                                    "NSDomain", new AppleBinaryPropertyList.Uid(6),
                                    "NSCode", unsignedMise),
                            "MISDomain")));
            assertTrue(containsSubarray(ieUnder, expectedFourByteMarker));

            AppConduitInstallSession sess2 = new AppConduitInstallSession(
                    PAIR, EPOCH, UUID.randomUUID().toString(), ipa2,
                    WatchAppPackageValidator.inspect(ipa2, null), 1L, 2_000L, 1_750_000_000_000L);
            try {
                sess2.onChannelJoined(2_100L, 1_750_000_000_100L).close();
                sess2.onRawBytes(
                        AcxSocketFramer.encodePlist(Map.of("T", 6L, "ER", 17L, "IE", ieUnder)),
                        2_200L, 1_750_000_000_200L).close();
                WatchAppInstallCodec.InstallSnapshot snap2 = sess2.snapshot();
                assertEquals(Long.valueOf(expectedSigned), snap2.misErrorCode());
                assertEquals(snap2, WatchAppInstallCodec.decodeInstallJson(
                        WatchAppInstallCodec.encodeInstallJson(snap2)));
            } finally {
                sess2.destroy();
            }

            // 2c. InstallSnapshot enforces [Integer.MIN_VALUE, Integer.MAX_VALUE] for misErrorCode.
            String validInstallId = UUID.randomUUID().toString();
            assertThrows(IllegalArgumentException.class, () -> new WatchAppInstallCodec.InstallSnapshot(
                    WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, 1_750_000_000_000L,
                    validInstallId, "com.example.app", "App", "1.0",
                    WatchAppInstallCodec.State.FAILED, 0.0, 0L, 0L,
                    WatchAppPackageValidator.ProfileUdidStatus.NONE,
                    17L, "MIInstallerErrorDomain", unsignedMise, "Failed"));
            assertThrows(IllegalArgumentException.class, () -> new WatchAppInstallCodec.InstallSnapshot(
                    WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, 1_750_000_000_000L,
                    validInstallId, "com.example.app", "App", "1.0",
                    WatchAppInstallCodec.State.FAILED, 0.0, 0L, 0L,
                    WatchAppPackageValidator.ProfileUdidStatus.NONE,
                    17L, "MIInstallerErrorDomain", (long) Integer.MIN_VALUE - 1L, "Failed"));
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    public void profileSessionPrepareInstallUsesMonotonicClockAndDoesNotEvictInFlightRpcs() {
        AppConduitProfileSession session = new AppConduitProfileSession(PAIR, EPOCH);
        UUID fetchReq = UUID.randomUUID();
        UUID removeReq = UUID.randomUUID();
        UUID installReq = UUID.randomUUID();
        String fetchMsgUuid = "11111111-AAAA-4BBB-8CCC-000000000001";
        String removeMsgUuid = "11111111-AAAA-4BBB-8CCC-000000000002";
        String profileUuidUpper = "AABBCCDD-8888-4777-8666-555555555555";
        String profileUuidLower = "aabbccdd-8888-4777-8666-555555555555";
        byte[] profileBytes = buildMobileProvisionWithUuid(profileUuidUpper, TEST_UDID, false, "2099-01-01T00:00:00Z");

        AppConduitProfileSession.OutboundFrame fetchFrame = session.prepareFetch(fetchReq, 5_000L);
        AppConduitProfileSession.OutboundFrame removeFrame = session.prepareRemove(profileUuidLower, removeReq, 5_000L);
        AppConduitProfileSession.OutboundFrame installFrame = null;
        try {
            session.registerSent(fetchFrame, fetchMsgUuid, 5_000L);
            session.registerSent(removeFrame, removeMsgUuid, 5_000L);

            // Calling prepareInstall with monotonic=10_000L and wall=1_766_710_000_000L MUST NOT evict
            // RPCs registered at monotonic=5_000L!
            installFrame = session.prepareInstall(profileBytes, installReq, 10_000L, 1_766_710_000_000L);
            assertEquals(profileUuidUpper, installFrame.targetProfileUuid);

            // Deliver T=9 response for fetch -> fetchReq MUST still be tracked & completed, AND uppercase UUID stored.
            byte[] t9 = AppleBinaryPropertyList.encode(Map.of("T", 9L, "PX", Map.of(profileUuidUpper, profileBytes)));
            AppConduitProfileSession.ReceiveResult fetchRes =
                    session.receive(t9, fetchMsgUuid, 11_000L, 1_766_710_001_000L);
            try {
                assertEquals(List.of(new AppConduitProfileSession.CompletedRequest(fetchReq, true)),
                        fetchRes.completedRequests());
                assertEquals(1, session.snapshot().profiles().size());
                assertEquals(profileUuidUpper, session.snapshot().profiles().get(0).uuid());
            } finally {
                fetchRes.destroy();
            }

            // Deliver T=13 response for remove (sent with lowercase UUID!) -> removeReq completes AND removes profile!
            byte[] t13 = AppleBinaryPropertyList.encode(Map.of("T", 13L));
            AppConduitProfileSession.ReceiveResult removeRes =
                    session.receive(t13, removeMsgUuid, 12_000L, 1_766_710_002_000L);
            try {
                assertEquals(List.of(new AppConduitProfileSession.CompletedRequest(removeReq, true)),
                        removeRes.completedRequests());
                assertTrue("Case-insensitive profile map key must remove uppercase entry using lowercase target UUID",
                        session.snapshot().profiles().isEmpty());
            } finally {
                removeRes.destroy();
            }
        } finally {
            fetchFrame.destroy();
            removeFrame.destroy();
            if (installFrame != null) {
                installFrame.destroy();
            }
        }
    }

    @Test
    public void rawStreamOverflowAndStreamUnavailableRetireBrokenStateForImmediateReopen() {
        SecureRandom random = new SecureRandom(new byte[] {9, 8, 7, 6});
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        try (IdsModernSessionCoordinator phone = new IdsModernSessionCoordinator(
                random, 100L, localD, remoteD, localC, remoteC,
                "11111111-1111-4111-8111-111111111111", true);
             IdsModernSessionCoordinator watch = new IdsModernSessionCoordinator(
                     random, 200L, remoteD, localD, remoteC, localC,
                     "22222222-2222-4222-8222-222222222222", true)) {
            phone.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());
            watch.setEncryptedChannelPolicy(IdsEncryptedChannelPolicy.appConduit());

            pumpIds(phone, watch, phone.startControl());
            pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
            pumpIds(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
            assertTrue(phone.dataLanesReadyForApplication());

            // 1. Pending-queue overflow (> 4 MiB) before join retires broken DataState so reopen succeeds immediately!
            // Deliver SetupChannel on Control TCP to Watch (keeping Control TCP in sync), while withholding
            // Watch's data-connector SYN on 61314 so Phone's raw stream stays unjoined while bytes queue.
            try (IdsModernSessionCoordinator.Output openReq =
                         phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME)) {
                assertFalse(openReq.packets().isEmpty());
                for (IdsModernSessionCoordinator.RoutedPacket pkt : openReq.packets()) {
                    try (IdsModernSessionCoordinator.Output watchReply =
                                 watch.accept(pkt.dataClass, pkt.clearIpv6Packet())) {
                        for (IdsModernSessionCoordinator.RoutedPacket wp : watchReply.packets()) {
                            byte[] ip = wp.clearIpv6Packet();
                            int dstPort = ((ip[42] & 0xFF) << 8) | (ip[43] & 0xFF);
                            int srcPort = ((ip[40] & 0xFF) << 8) | (ip[41] & 0xFF);
                            boolean isTcpSynOnly = ((ip[53] & 0x12) == 0x02);
                            if (isTcpSynOnly && (dstPort == 61314 || srcPort == 61314)) {
                                continue;
                            }
                            try (IdsModernSessionCoordinator.Output phoneStep = phone.accept(wp.dataClass, ip)) {
                                for (IdsModernSessionCoordinator.RoutedPacket pp : phoneStep.packets()) {
                                    byte[] pip = pp.clearIpv6Packet();
                                    boolean pSynOnly = ((pip[53] & 0x12) == 0x02);
                                    if (!pSynOnly) {
                                        watch.accept(pp.dataClass, pip).close();
                                    }
                                }
                            }
                        }
                    }
                }
            }
            assertNotNull(phone.dataByService.get(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertFalse(phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            byte[] chunk256k = new byte[256 * 1024];
            Arrays.fill(chunk256k, (byte) 0x33);
            for (int i = 0; i < 16; i++) {
                try (IdsModernSessionCoordinator.Output queued =
                             phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, chunk256k)) {
                    assertTrue(queued.events().isEmpty());
                }
            }
            // 17th chunk overflows 4 MiB cap -> emits RAW_STREAM_CLOSED and retires broken DataState!
            List<IdsModernSessionCoordinator.SessionEvent> overflowEvents = new ArrayList<>();
            pumpIdsCollect(phone, watch,
                    phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, chunk256k),
                    overflowEvents, new ArrayList<>());
            assertTrue(overflowEvents.stream()
                    .anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));
            assertNull("Overflow must retire broken DataState from dataByService",
                    phone.dataByService.get(AppConduitInstallSession.CONNECTOR_SERVICE));

            // Next openDedicatedRawStream MUST immediately open and join a fresh raw stream!
            pumpIds(phone, watch, phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME));
            assertTrue("Reopen after pending-queue overflow must join cleanly",
                    phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertTrue(watch.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));

            // 2. streamUnavailable (IllegalStateException) in sendRawStreamBytes retires broken DataState!
            byte[] overTcpCap = new byte[4 * 1024 * 1024 + 1];
            List<IdsModernSessionCoordinator.SessionEvent> unavailEvents = new ArrayList<>();
            pumpIdsCollect(phone, watch,
                    phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, overTcpCap),
                    unavailEvents, new ArrayList<>());
            assertTrue(unavailEvents.stream()
                    .anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));
            assertNull("sendRawStreamBytes streamUnavailable must retire broken DataState",
                    phone.dataByService.get(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertFalse(phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));

            // Immediately reopen after sendRawStreamBytes failure -> joins cleanly!
            pumpIds(phone, watch, phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME));
            assertTrue("Reopen after sendRawStreamBytes streamUnavailable must join cleanly",
                    phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));

            // 3. streamUnavailable (IllegalStateException) in flushPendingRawStream retires broken DataState!
            IdsModernSessionCoordinator.DataState joinedState =
                    phone.dataByService.get(AppConduitInstallSession.CONNECTOR_SERVICE);
            assertNotNull(joinedState);
            joinedState.pendingFrames.add(new IdsModernSessionCoordinator.PendingFrame(overTcpCap, null));
            joinedState.pendingFrames.add(new IdsModernSessionCoordinator.PendingFrame(new byte[] {1, 2, 3}, null));
            IdsModernSessionCoordinator.Output flushOut;
            try (IdsModernSessionCoordinator.OutputBuilder builder =
                         new IdsModernSessionCoordinator.OutputBuilder()) {
                phone.dataChannelEngine.flushPendingRawStream(joinedState, builder);
                phone.drainDeferredPackets(builder);
                flushOut = builder.build();
            }
            List<IdsModernSessionCoordinator.SessionEvent> flushEvents = new ArrayList<>();
            pumpIdsCollect(phone, watch, flushOut, flushEvents, new ArrayList<>());
            assertTrue(flushEvents.stream()
                    .anyMatch(e -> e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_CLOSED));
            assertNull("flushPendingRawStream streamUnavailable must retire broken DataState",
                    phone.dataByService.get(AppConduitInstallSession.CONNECTOR_SERVICE));
            assertTrue(joinedState.stateClosed);

            // Immediately reopen after flushPendingRawStream failure -> joins and transfers data cleanly!
            pumpIds(phone, watch, phone.openDedicatedRawStream(AppConduitInstallSession.CONNECTOR_NAME));
            assertTrue("Reopen after flushPendingRawStream streamUnavailable must join cleanly",
                    phone.isRawStreamJoined(AppConduitInstallSession.CONNECTOR_SERVICE));
            List<IdsModernSessionCoordinator.SessionEvent> watchRx = new ArrayList<>();
            byte[] marker = "POST-RECOVERY-OK".getBytes(StandardCharsets.US_ASCII);
            pumpIdsCollect(phone, watch,
                    phone.sendRawStreamBytes(AppConduitInstallSession.CONNECTOR_SERVICE, marker),
                    new ArrayList<>(), watchRx);
            assertTrue(watchRx.stream().anyMatch(ev ->
                    ev.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_RECEIVED
                            && Arrays.equals(marker, ev.payload())));
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
        }
    }

    @Test
    public void streamableZipPlaceholderPrioritizesInfoPlistAndStringsBeforeLargeAssetsCar() throws Exception {
        Path tmp = Files.createTempDirectory("watch-ph-prio-");
        try {
            Path ipa = tmp.resolve("big_assets_before_info.ipa");
            int assetsCarSize = 4_173_332; // ~3.98 MiB (so 3.98 MiB + 32 KiB Info.plist > 4 MiB)
            byte[] bigAssetsCar = new byte[assetsCarSize];
            StringBuilder paddedInfo = new StringBuilder();
            paddedInfo.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                    .append("<plist version=\"1.0\"><dict>\n")
                    .append("<key>CFBundleIdentifier</key><string>com.example.bigasset.watch</string>\n")
                    .append("<key>CFBundleDisplayName</key><string>Big Asset Watch</string>\n")
                    .append("<key>CFBundleShortVersionString</key><string>1.0</string>\n")
                    .append("<key>CFBundleExecutable</key><string>BigAssetWatch</string>\n")
                    .append("<key>WKApplication</key><true/>\n")
                    .append("<key>Padding</key><string>");
            for (int i = 0; i < 32 * 1024; i++) {
                paddedInfo.append('A');
            }
            paddedInfo.append("</string>\n</dict></plist>");
            byte[] infoBytes = paddedInfo.toString().getBytes(StandardCharsets.UTF_8);
            byte[] stringsBytes = "\"CFBundleDisplayName\" = \"Big Asset Watch\";\n".getBytes(StandardCharsets.UTF_8);

            // Place 3.98 MiB Assets.car FIRST in the ZIP Central Directory, BEFORE Info.plist and .strings!
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(ipa))) {
                putEntry(zos, "Payload/BigAssetWatch.app/Assets.car", bigAssetsCar);
                putEntry(zos, "Payload/BigAssetWatch.app/Info.plist", infoBytes);
                putEntry(zos, "Payload/BigAssetWatch.app/en.lproj/InfoPlist.strings", stringsBytes);
                putEntry(zos, "Payload/BigAssetWatch.app/BigAssetWatch", machO64Arm64());
                putEntry(zos, "Payload/BigAssetWatch.app/_CodeSignature/CodeResources",
                        "<plist/>".getBytes(StandardCharsets.UTF_8));
            }

            WatchAppPackageValidator.InspectionResult inspection = WatchAppPackageValidator.inspect(ipa, null);
            int cdAssetsIdx = -1;
            int cdInfoIdx = -1;
            for (int i = 0; i < inspection.entries().size(); i++) {
                String p = inspection.entries().get(i).normalizedPath();
                if (p.endsWith("/Assets.car")) cdAssetsIdx = i;
                if (p.endsWith("/Info.plist")) cdInfoIdx = i;
            }
            assertTrue("Test precondition: Assets.car must precede Info.plist in ZIP Central Directory",
                    cdAssetsIdx >= 0 && cdInfoIdx > cdAssetsIdx);

            // Stage 1 placeholder MUST still include Info.plist and en.lproj/InfoPlist.strings,
            // dropping the 3.98 MiB Assets.car that would overflow the 4 MiB placeholder cap!
            List<String> placeholderPaths = new ArrayList<>();
            try (StreamableZipReader placeholder = StreamableZipReader.forPlaceholder(ipa, inspection)) {
                assertTrue(placeholder.totalUncompressedBytes()
                        <= WatchAppPackageValidator.MAX_PLACEHOLDER_UNCOMPRESSED_BYTES);
                byte[] stream = drainReader(placeholder, 8192);
                int pos = 0;
                int end = stream.length - 4;
                while (pos < end) {
                    assertEquals(0x04034B50, WatchAppPackageValidator.readU32Le(stream, pos));
                    long compSize = WatchAppPackageValidator.readU32LeUnsigned(stream, pos + 18);
                    int nameLen = WatchAppPackageValidator.readU16Le(stream, pos + 26);
                    int extraLen = WatchAppPackageValidator.readU16Le(stream, pos + 28);
                    placeholderPaths.add(new String(stream, pos + 30, nameLen, StandardCharsets.UTF_8));
                    pos = pos + 30 + nameLen + extraLen + (int) compSize;
                }
                assertEquals(end, pos);
            }
            assertTrue("Info.plist MUST be present in Stage 1 placeholder Streamable ZIP",
                    placeholderPaths.contains("Payload/BigAssetWatch.app/Info.plist"));
            assertTrue("Localized .strings MUST be prioritized before optional Assets.car",
                    placeholderPaths.contains("Payload/BigAssetWatch.app/en.lproj/InfoPlist.strings"));
            assertFalse("Oversized 3.98 MiB Assets.car must be omitted once Info.plist consumes budget",
                    placeholderPaths.contains("Payload/BigAssetWatch.app/Assets.car"));

            // Stage 2 full app still includes both Assets.car and Info.plist.
            try (StreamableZipReader full = StreamableZipReader.forFullApp(ipa, inspection)) {
                assertTrue(full.totalUncompressedBytes() >= assetsCarSize + infoBytes.length);
            }
        } finally {
            deleteRecursively(tmp);
        }
    }

    @Test
    public void crossTrackEpochBoundsAndNonFiniteXmlRealAreEnforced() throws Exception {
        long maxEpoch = WatchAppInstallCodec.MAX_EPOCH_MS;
        assertEquals(8_640_000_000_000_000L, maxEpoch);
        String id = UUID.randomUUID().toString();

        // InstallSnapshot, ProvisioningProfileSummary, and ProfilesSnapshot accept MAX_EPOCH_MS and reject MAX_EPOCH_MS + 1.
        WatchAppInstallCodec.InstallSnapshot okInstall = new WatchAppInstallCodec.InstallSnapshot(
                WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, maxEpoch, id,
                "com.example.watch", "Watch", "1.0", WatchAppInstallCodec.State.OPENING_CHANNEL,
                0.0, 0L, 0L, WatchAppPackageValidator.ProfileUdidStatus.NONE, null, null, null, null);
        assertEquals(okInstall, WatchAppInstallCodec.decodeInstallJson(
                WatchAppInstallCodec.encodeInstallJson(okInstall)));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppInstallCodec.InstallSnapshot(
                WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, maxEpoch + 1L, id,
                "com.example.watch", "Watch", "1.0", WatchAppInstallCodec.State.OPENING_CHANNEL,
                0.0, 0L, 0L, WatchAppPackageValidator.ProfileUdidStatus.NONE, null, null, null, null));

        WatchAppInstallCodec.ProvisioningProfileSummary okSummary = new WatchAppInstallCodec.ProvisioningProfileSummary(
                "99999999-8888-4777-8666-555555555555", "Prof", null, null, null, maxEpoch, false, false);
        WatchAppInstallCodec.ProfilesSnapshot okProfiles = new WatchAppInstallCodec.ProfilesSnapshot(
                WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, maxEpoch, true, List.of(okSummary), null);
        assertEquals(okProfiles, WatchAppInstallCodec.decodeProfilesJson(
                WatchAppInstallCodec.encodeProfilesJson(okProfiles)));

        assertThrows(IllegalArgumentException.class, () -> new WatchAppInstallCodec.ProvisioningProfileSummary(
                "99999999-8888-4777-8666-555555555555", "Prof", null, null, null, maxEpoch + 1L, false, false));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppInstallCodec.ProfilesSnapshot(
                WatchAppInstallCodec.VERSION, PAIR, EPOCH, 1L, maxEpoch + 1L, true, List.of(), null));

        // WatchAppPackageValidator XML plist parser rejects NaN / Infinity / -Infinity <real> values.
        for (String nonFinite : List.of("NaN", "Infinity", "-Infinity")) {
            byte[] xml = ("<?xml version=\"1.0\"?><plist version=\"1.0\"><dict>"
                    + "<key>val</key><real>" + nonFinite + "</real></dict></plist>")
                    .getBytes(StandardCharsets.UTF_8);
            assertThrows("Expected IOException for non-finite <real>" + nonFinite,
                    IOException.class, () -> WatchAppPackageValidator.parseXmlPlist(xml, 4096));
        }
        byte[] finiteXml = ("<?xml version=\"1.0\"?><plist version=\"1.0\"><dict>"
                + "<key>a</key><real>1.5</real><key>b</key><real/></dict></plist>")
                .getBytes(StandardCharsets.UTF_8);
        Map<?, ?> parsed = (Map<?, ?>) WatchAppPackageValidator.parseXmlPlist(finiteXml, 4096);
        assertEquals(1.5, (Double) parsed.get("a"), 1e-9);
        assertEquals(0.0, (Double) parsed.get("b"), 1e-9);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static boolean containsSubarray(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    static byte[] buildMobileProvisionWithUuid(String uuid, String udid, boolean enterprise, String expirationIso) {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        xml.append("<plist version=\"1.0\"><dict>\n");
        xml.append("<key>UUID</key><string>").append(uuid).append("</string>\n");
        xml.append("<key>Name</key><string>Test Watch Profile</string>\n");
        xml.append("<key>TeamName</key><string>Test Team</string>\n");
        xml.append("<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n");
        xml.append("<key>AppIDName</key><string>TestWatch</string>\n");
        xml.append("<key>ExpirationDate</key><date>").append(expirationIso).append("</date>\n");
        if (enterprise) {
            xml.append("<key>ProvisionsAllDevices</key><true/>\n");
        }
        if (udid != null) {
            xml.append("<key>ProvisionedDevices</key><array><string>").append(udid).append("</string></array>\n");
        }
        xml.append("</dict></plist>");
        ByteArrayOutputStream cms = new ByteArrayOutputStream();
        cms.writeBytes(new byte[] {0x30, (byte) 0x82, 0x01, 0x20, 0x06, 0x09});
        cms.writeBytes(xml.toString().getBytes(StandardCharsets.UTF_8));
        cms.writeBytes(new byte[] {0x31, 0x00, 0x30, 0x00});
        return cms.toByteArray();
    }

    private static void pumpIds(
            IdsModernSessionCoordinator from,
            IdsModernSessionCoordinator to,
            IdsModernSessionCoordinator.Output initial) {
        pumpIdsCollect(from, to, initial, new ArrayList<>(), new ArrayList<>());
    }

    private static void pumpIdsCollect(
            IdsModernSessionCoordinator from,
            IdsModernSessionCoordinator to,
            IdsModernSessionCoordinator.Output initial,
            List<IdsModernSessionCoordinator.SessionEvent> fromEvents,
            List<IdsModernSessionCoordinator.SessionEvent> toEvents) {
        record Pkt(boolean toPeer, OrdinaryIkeAuth.DataClass dc, byte[] bytes) {}
        ArrayDeque<Pkt> queue = new ArrayDeque<>();
        try (initial) {
            for (IdsModernSessionCoordinator.SessionEvent ev : initial.events()) {
                fromEvents.add(ev.copy());
            }
            for (IdsModernSessionCoordinator.RoutedPacket p : initial.packets()) {
                queue.addLast(new Pkt(true, p.dataClass, p.clearIpv6Packet()));
            }
        }
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 400) throw new AssertionError("IDS packet pump did not converge");
            Pkt pkt = queue.removeFirst();
            IdsModernSessionCoordinator receiver = pkt.toPeer ? to : from;
            List<IdsModernSessionCoordinator.SessionEvent> sink = pkt.toPeer ? toEvents : fromEvents;
            try (IdsModernSessionCoordinator.Output reply = receiver.accept(pkt.dc, pkt.bytes)) {
                for (IdsModernSessionCoordinator.SessionEvent ev : reply.events()) {
                    sink.add(ev.copy());
                }
                for (IdsModernSessionCoordinator.RoutedPacket next : reply.packets()) {
                    queue.addLast(new Pkt(!pkt.toPeer, next.dataClass, next.clearIpv6Packet()));
                }
            } finally {
                Arrays.fill(pkt.bytes, (byte) 0);
            }
        }
    }

    private static Map<?, ?> decodeSingleAcxPlist(byte[] framed) {
        try (AcxSocketFramer.Decoder dec = new AcxSocketFramer.Decoder()) {
            List<AcxSocketFramer.Frame> frames = dec.push(framed);
            assertEquals(1, frames.size());
            assertEquals(AcxSocketFramer.TYPE_PLIST, frames.get(0).type);
            byte[] payload = frames.get(0).payload();
            frames.get(0).close();
            return (Map<?, ?>) AppleBinaryPropertyList.decode(payload);
        }
    }

    private static byte[] drainReader(StreamableZipReader reader, int chunkSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[chunkSize];
        int n;
        while ((n = reader.read(buf, 0, buf.length)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static byte[] machO64Arm64() {
        byte[] b = new byte[64];
        writeU32Le(b, 0, 0xFEEDFACF);
        writeU32Le(b, 4, 0x0100000C);
        return b;
    }

    static byte[] machO32Arm64_32() {
        byte[] b = new byte[64];
        writeU32Le(b, 0, 0xFEEDFACE);
        writeU32Le(b, 4, 0x0200000C);
        return b;
    }

    static byte[] machOFatArm64And32() {
        byte[] b = new byte[64];
        writeU32Be(b, 0, 0xCAFEBABE);
        writeU32Be(b, 4, 2); // nfat_arch = 2
        writeU32Be(b, 8, 0x0100000C); // arm64
        writeU32Be(b, 28, 0x0200000C); // arm64_32
        return b;
    }

    static byte[] machO64X86_64() {
        byte[] b = new byte[64];
        writeU32Le(b, 0, 0xFEEDFACF);
        writeU32Le(b, 4, 0x01000007); // CPU_TYPE_X86_64
        return b;
    }

    static byte[] buildMobileProvision(String udid, boolean enterprise, String expirationIso) {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        xml.append("<plist version=\"1.0\"><dict>\n");
        xml.append("<key>UUID</key><string>99999999-8888-4777-8666-555555555555</string>\n");
        xml.append("<key>Name</key><string>Test Watch Profile</string>\n");
        xml.append("<key>TeamName</key><string>Test Team</string>\n");
        xml.append("<key>TeamIdentifier</key><array><string>ABCDE12345</string></array>\n");
        xml.append("<key>AppIDName</key><string>TestWatch</string>\n");
        xml.append("<key>ExpirationDate</key><date>").append(expirationIso).append("</date>\n");
        if (enterprise) {
            xml.append("<key>ProvisionsAllDevices</key><true/>\n");
        }
        if (udid != null) {
            xml.append("<key>ProvisionedDevices</key><array><string>").append(udid).append("</string></array>\n");
        }
        xml.append("</dict></plist>");
        // Wrap in synthetic CMS DER prefix/suffix bytes to verify CMS slicing.
        ByteArrayOutputStream cms = new ByteArrayOutputStream();
        cms.writeBytes(new byte[] {0x30, (byte) 0x82, 0x01, 0x20, 0x06, 0x09});
        cms.writeBytes(xml.toString().getBytes(StandardCharsets.UTF_8));
        cms.writeBytes(new byte[] {0x31, 0x00, 0x30, 0x00});
        return cms.toByteArray();
    }

    static void writeStandaloneXmlIpa(Path path, byte[] execBytes, byte[] profileBytes) throws IOException {
        String infoXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>CFBundleIdentifier</key><string>com.example.standalone.watch</string>\n"
                + "<key>CFBundleDisplayName</key><string>Standalone Watch</string>\n"
                + "<key>CFBundleShortVersionString</key><string>1.0</string>\n"
                + "<key>CFBundleExecutable</key><string>StandaloneWatch</string>\n"
                + "<key>WKApplication</key><true/>\n"
                + "</dict></plist>";
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            putEntry(zos, "Payload/StandaloneWatch.app/Info.plist", infoXml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/StandaloneWatch.app/StandaloneWatch", execBytes);
            putEntry(zos, "Payload/StandaloneWatch.app/_CodeSignature/CodeResources", "<plist/>".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/StandaloneWatch.app/en.lproj/InfoPlist.strings", new byte[] {1, 2, 3, 4});
            if (profileBytes != null) {
                putEntry(zos, "Payload/StandaloneWatch.app/embedded.mobileprovision", profileBytes);
            }
        }
    }

    private static void writeCustomInfoPlistIpa(Path path, String infoXml) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            putEntry(zos, "Payload/BadApp.app/Info.plist", infoXml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/BadApp.app/BadApp", machO64Arm64());
            putEntry(zos, "Payload/BadApp.app/_CodeSignature/CodeResources", "<plist/>".getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writeNestedWatchKit2Ipa(Path path, boolean includeProfile, String udid, String expIso)
            throws IOException {
        byte[] watchInfo = AppleBinaryPropertyList.encode(Map.of(
                "CFBundleIdentifier", "com.example.nested.watchkitapp",
                "CFBundleDisplayName", "Nested Watch",
                "CFBundleShortVersionString", "2.4",
                "CFBundleExecutable", "NestedWatch",
                "WKWatchKitApp", Boolean.TRUE,
                "UIRequiredDeviceCapabilities", List.of("watch-companion")));
        byte[] extInfo = AppleBinaryPropertyList.encode(Map.of(
                "CFBundleIdentifier", "com.example.nested.watchkitapp.ext",
                "CFBundleExecutable", "Ext"));
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            putEntry(zos, "Payload/HostIos.app/Info.plist", "<plist><dict/></plist>".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/Info.plist", watchInfo);
            putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/NestedWatch", machO64Arm64());
            putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/_CodeSignature/CodeResources",
                    "<plist><dict/></plist>".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/PlugIns/Ext.appex/Info.plist", extInfo);
            putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/PlugIns/Ext.appex/Ext", machO32Arm64_32());
            if (includeProfile) {
                putEntry(zos, "Payload/HostIos.app/Watch/NestedWatch.app/embedded.mobileprovision",
                        buildMobileProvision(udid, false, expIso));
            }
        }
    }

    private static void writeRawZipWithCustomEntry(Path path, String entryName, int posixMode, byte[] data)
            throws IOException {
        byte[] nameBytes = entryName.getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        crc.update(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // LFH
        byte[] lfh = new byte[30];
        writeU32Le(lfh, 0, 0x04034B50);
        writeU16Le(lfh, 4, 20);
        writeU32Le(lfh, 14, (int) crc.getValue());
        writeU32Le(lfh, 18, data.length);
        writeU32Le(lfh, 22, data.length);
        writeU16Le(lfh, 26, nameBytes.length);
        out.writeBytes(lfh);
        out.writeBytes(nameBytes);
        out.writeBytes(data);
        int cdOffset = out.size();
        // CDH with versionMadeBy = (3 << 8) | 20 (Unix) and externalFileAttributes = posixMode << 16
        byte[] cdh = new byte[46];
        writeU32Le(cdh, 0, 0x02014B50);
        writeU16Le(cdh, 4, (3 << 8) | 20);
        writeU16Le(cdh, 6, 20);
        writeU32Le(cdh, 16, (int) crc.getValue());
        writeU32Le(cdh, 20, data.length);
        writeU32Le(cdh, 24, data.length);
        writeU16Le(cdh, 28, nameBytes.length);
        writeU32Le(cdh, 38, posixMode << 16);
        out.writeBytes(cdh);
        out.writeBytes(nameBytes);
        int cdSize = out.size() - cdOffset;
        // EOCD
        byte[] eocd = new byte[22];
        writeU32Le(eocd, 0, 0x06054B50);
        writeU16Le(eocd, 8, 1);
        writeU16Le(eocd, 10, 1);
        writeU32Le(eocd, 12, cdSize);
        writeU32Le(eocd, 16, cdOffset);
        out.writeBytes(eocd);
        Files.write(path, out.toByteArray());
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static void writeU16Le(byte[] dst, int off, int value) {
        dst[off] = (byte) (value & 0xFF);
        dst[off + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void writeU32Le(byte[] dst, int off, int value) {
        dst[off] = (byte) (value & 0xFF);
        dst[off + 1] = (byte) ((value >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((value >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    private static void writeU32Be(byte[] dst, int off, int value) {
        dst[off] = (byte) ((value >>> 24) & 0xFF);
        dst[off + 1] = (byte) ((value >>> 16) & 0xFF);
        dst[off + 2] = (byte) ((value >>> 8) & 0xFF);
        dst[off + 3] = (byte) (value & 0xFF);
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            List<Path> paths = new ArrayList<>();
            walk.forEach(paths::add);
            for (int i = paths.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(paths.get(i));
            }
        }
    }
}
